package com.islandpridepools.payment;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentService {
	private static final Set<String> METHODS = Set.of("CARD", "CASH", "CHECK", "ZELLE", "OTHER");
	private final JdbcClient jdbc;

	public PaymentService(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public record Draft(Integer customerId, BigDecimal amount, String method, LocalDate paymentDate,
			String reference, String memo, List<Allocation> allocations, boolean confirmed, String updatedAt) {}

	public record Allocation(Integer invoiceId, BigDecimal amount) {}

	private record Payment(int customerId, BigDecimal amount, String method, LocalDate paymentDate, String reference, String updatedAt) {}
	private record Invoice(int customerId, BigDecimal total, boolean voided) {}

	@Transactional
	public int save(Integer id, Draft draft) {
		if (draft == null || draft.customerId() == null || draft.paymentDate() == null || draft.method() == null) {
			throw invalid("Customer, payment date and method are required.");
		}
		String method = draft.method().strip().toUpperCase(Locale.ROOT);
		if (!METHODS.contains(method)) throw invalid("Invalid payment method.");
		Payment next = new Payment(draft.customerId(), money(draft.amount()), method, draft.paymentDate(), clean(draft.reference()), draft.updatedAt());
		Map<Integer, BigDecimal> requested = new HashMap<>();
		if (draft.allocations() == null) throw invalid("An allocation list is required.");
		for (Allocation allocation : draft.allocations()) {
			if (allocation == null || allocation.invoiceId() == null) throw invalid("Invoice is required.");
			if (requested.put(allocation.invoiceId(), money(allocation.amount())) != null) {
				throw invalid("An invoice can only be allocated once.");
			}
		}
		if (sum(requested).compareTo(next.amount()) != 0) throw invalid("Allocate exactly the amount received. Credits are not supported.");

		Payment previous = id == null ? null : lockPayment(id, draft.updatedAt());
		Map<Integer, BigDecimal> current = id == null ? Map.of() : active(id);
		// Serialize duplicate checks even when two new payments have no invoices in common.
		jdbc.sql("SELECT id FROM customers WHERE id = ? FOR NO KEY UPDATE").param(next.customerId())
				.query(Integer.class).optional().orElseThrow(() -> invalid("Customer not found."));
		lockInvoices(current, requested, next.customerId());
		if (!draft.confirmed()) confirmChanges(id, previous, next);

		String memo = clean(draft.memo());
		if (id == null) {
			id = jdbc.sql("""
					INSERT INTO payments (customer_id, amount, method, payment_date, reference, memo)
					VALUES (?, ?, ?, ?, ?, ?) RETURNING id
					""").params(next.customerId(), next.amount(), method, next.paymentDate(), next.reference(), memo)
					.query(Integer.class).single();
		} else {
			jdbc.sql("""
					UPDATE payments SET customer_id = ?, amount = ?, method = ?, payment_date = ?,
					    reference = ?, memo = ?, updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond')
					WHERE id = ?
					""").params(next.customerId(), next.amount(), method, next.paymentDate(), next.reference(), memo, id).update();
		}
		reconcile(id, current, requested);
		return id;
	}

	@Transactional
	public void voidPayment(int id, String updatedAt) {
		Payment payment = lockPayment(id, updatedAt);
		Map<Integer, BigDecimal> current = active(id);
		lockInvoices(current, Map.of(), payment.customerId());
		reconcile(id, current, Map.of());
		jdbc.sql("UPDATE payments SET voided_at = current_timestamp, updated_at = current_timestamp WHERE id = ?")
				.param(id).update();
	}

	private Payment lockPayment(int id, String updatedAt) {
		Payment current = jdbc.sql("""
				SELECT customer_id, amount, method, payment_date, reference, extract(epoch FROM updated_at)::text AS updated_at
				FROM payments
				WHERE id = ? AND voided_at IS NULL FOR UPDATE
				""").param(id).query(Payment.class).optional().orElseThrow(() -> invalid("Payment not found or already voided."));
		if (!current.updatedAt().equals(updatedAt)) {
			throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "Payment changed. Reload before continuing.");
		}
		return current;
	}

	private Map<Integer, BigDecimal> active(int id) {
		Map<Integer, BigDecimal> current = new HashMap<>();
		jdbc.sql("SELECT invoice_id, amount FROM payment_allocations WHERE payment_id = ? AND reversed_at IS NULL")
				.param(id).query(Allocation.class).list().forEach(a -> current.put(a.invoiceId(), a.amount()));
		return current;
	}

	private void lockInvoices(Map<Integer, BigDecimal> current, Map<Integer, BigDecimal> requested, int customerId) {
		var affected = new TreeSet<>(current.keySet());
		affected.addAll(requested.keySet());
		for (int invoiceId : affected) {
			Invoice invoice = jdbc.sql("SELECT customer_id, total, voided_at IS NOT NULL AS voided FROM invoices WHERE id = ? FOR UPDATE")
					.param(invoiceId).query(Invoice.class).optional().orElseThrow(() -> invalid("Invoice not found: " + invoiceId));
			if (!requested.containsKey(invoiceId)) continue;
			if (invoice.voided() || invoice.customerId() != customerId) {
				throw invalid("Invoice " + invoiceId + " is voided or belongs to another customer.");
			}
			// A separate statement sees allocations committed while waiting for the invoice lock.
			BigDecimal applied = jdbc.sql("""
					SELECT coalesce(sum(a.amount), 0) FROM payment_allocations a JOIN payments p ON p.id = a.payment_id
					WHERE a.invoice_id = ? AND a.reversed_at IS NULL AND p.voided_at IS NULL
					""").param(invoiceId).query(BigDecimal.class).single();
			BigDecimal others = applied.subtract(current.getOrDefault(invoiceId, BigDecimal.ZERO));
			if (others.add(requested.get(invoiceId)).compareTo(invoice.total()) > 0) {
				throw invalid("Allocation exceeds the balance of invoice " + invoiceId + ".");
			}
		}
	}

	private void reconcile(int id, Map<Integer, BigDecimal> current, Map<Integer, BigDecimal> requested) {
		current.forEach((invoiceId, amount) -> {
			if (!amount.equals(requested.get(invoiceId))) {
				jdbc.sql("""
						UPDATE payment_allocations SET reversed_at = current_timestamp
						WHERE payment_id = ? AND invoice_id = ? AND reversed_at IS NULL
						""").params(id, invoiceId).update();
			}
		});
		requested.forEach((invoiceId, amount) -> {
			if (!amount.equals(current.get(invoiceId))) {
				jdbc.sql("INSERT INTO payment_allocations (payment_id, invoice_id, amount) VALUES (?, ?, ?)")
						.params(id, invoiceId, amount).update();
			}
		});
	}

	private void confirmChanges(Integer id, Payment old, Payment next) {
		List<String> warnings = new ArrayList<>();
		boolean customerChanged = old == null || old.customerId() != next.customerId();
		boolean amountChanged = old == null || old.amount().compareTo(next.amount()) != 0;
		boolean scopeChanged = customerChanged || !old.method().equals(next.method());
		if (old != null && amountChanged) {
			warnings.add("This changes a closed payment from $" + old.amount() + " to $" + next.amount() + ".");
		}
		String reference = next.reference();
		if (reference != null && !reference.equalsIgnoreCase(next.method())
				&& (scopeChanged || !reference.equalsIgnoreCase(clean(old.reference())))
				&& jdbc.sql("""
						SELECT EXISTS (SELECT 1 FROM payments WHERE customer_id = ? AND method = ?
						    AND voided_at IS NULL AND id IS DISTINCT FROM ? AND lower(trim(reference)) = lower(?))
						""").params(next.customerId(), next.method(), id, reference).query(Boolean.class).single()) {
			warnings.add("This customer already has a " + methodName(next.method()) + " payment with reference " + reference + ".");
		}
		if ((scopeChanged || amountChanged || !next.paymentDate().equals(old.paymentDate()))
				&& jdbc.sql("""
						SELECT EXISTS (SELECT 1 FROM payments WHERE customer_id = ? AND method = ?
						    AND voided_at IS NULL AND id IS DISTINCT FROM ? AND payment_date = ? AND amount = ?)
						""").params(next.customerId(), next.method(), id, next.paymentDate(), next.amount()).query(Boolean.class).single()) {
			warnings.add("Possible duplicate payment: same customer, date, amount and method ($" + next.amount() + " by " + methodName(next.method()) + ").");
		}
		if (!warnings.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, String.join("\n", warnings) + "\nAre you sure?");
	}

	private static String methodName(String method) {
		return method.equals("ZELLE") ? "Zelle" : method.toLowerCase(Locale.ROOT);
	}

	private static BigDecimal sum(Map<Integer, BigDecimal> allocations) {
		return allocations.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
	}

	private static BigDecimal money(BigDecimal amount) {
		if (amount == null || amount.signum() <= 0 || amount.compareTo(BigDecimal.TEN.pow(10)) >= 0) {
			throw invalid("Amounts must be positive and less than 10,000,000,000.");
		}
		try {
			return amount.setScale(2, RoundingMode.UNNECESSARY);
		} catch (ArithmeticException ex) {
			throw invalid("Amounts cannot include fractions of a cent.");
		}
	}

	private static String clean(String value) {
		return value == null || value.isBlank() ? null : value.strip();
	}

	private static ResponseStatusException invalid(String reason) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
	}
}
