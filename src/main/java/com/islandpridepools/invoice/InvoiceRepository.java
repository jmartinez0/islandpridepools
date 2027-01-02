package com.islandpridepools.invoice;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
class InvoiceRepository {
	private static final int PAGE_SIZE = 100;
	private static final String SUMMARY = """
			SELECT id, invoice_date, due_date, customer_name, total, total - %s AS balance, voided_at IS NOT NULL AS voided
			FROM invoices i WHERE true
			""";
	private final JdbcClient jdbc;

	InvoiceRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record Entry(int id, LocalDate invoiceDate, LocalDate dueDate, String customerName, BigDecimal total, BigDecimal balance, boolean voided) {
		public boolean isPartial() {
			return !voided && balance.signum() > 0 && balance.compareTo(total) < 0;
		}

		public String status(LocalDate today) {
			if (voided) return "Void";
			if (total.signum() == 0) return "No balance due";
			if (balance.signum() <= 0) return "Paid";
			long days = ChronoUnit.DAYS.between(today, dueDate);
			if (days < -60) return "Overdue on " + dueDate.format(DateTimeFormatter.ofPattern("M/d/yy"));

			return (days < 0 ? "Overdue " : "Due in ") + Math.abs(days) + (Math.abs(days) == 1 ? " day" : " days");
		}
	}

	record Page(List<Entry> rows, int number, int pages, LocalDate today) {}

	int nextNumber() {
		return jdbc.sql("SELECT CASE WHEN is_called THEN last_value + 1 ELSE last_value END FROM invoices_id_seq")
				.query(Integer.class).single();
	}

	record Item(Integer productId, String name, String description, LocalDate serviceDate, BigDecimal quantity, BigDecimal unitPrice,
			BigDecimal lineTotal, boolean taxable) {}

	List<Item> items(int id) {
		return jdbc.sql("""
				SELECT product_id, name, description, service_date, quantity, unit_price, line_total, taxable
				FROM invoice_items WHERE invoice_id = :id ORDER BY position
				""").param("id", id).query(Item.class).list();
	}

	record Detail(int id, LocalDate invoiceDate, LocalDate dueDate, String notes, String county, boolean delivered,
			BigDecimal total, BigDecimal applied, boolean voided, Integer estimateId, BigDecimal taxRate, OffsetDateTime updatedAt) {
		void requireCurrent(String expected) {
			if (!updatedAt.toInstant().toString().equals(expected)) {
				throw new ResponseStatusException(HttpStatus.CONFLICT, "The invoice has changed. Reload it before continuing.");
			}
		}
		public boolean isCustomerLocked() {
			return estimateId != null || voided || delivered || applied.signum() > 0;
		}

		public BigDecimal getBalance() {
			return total.subtract(applied);
		}
	}

	record AppliedPayment(int id, LocalDate paymentDate, BigDecimal amount) {}

	List<AppliedPayment> payments(int id) {
		return jdbc.sql("""
				SELECT p.id, p.payment_date, a.amount FROM payment_allocations a JOIN payments p ON p.id = a.payment_id
				WHERE a.invoice_id = ? AND a.reversed_at IS NULL AND p.voided_at IS NULL ORDER BY p.payment_date, p.id
				""").param(id).query(AppliedPayment.class).list();
	}

	private static final String APPLIED = """
			(SELECT coalesce(sum(a.amount), 0) FROM payment_allocations a JOIN payments p ON p.id = a.payment_id
			 WHERE a.invoice_id = i.id AND a.reversed_at IS NULL AND p.voided_at IS NULL)
			""";

	Detail detail(int id, boolean lock) {
		// Read allocations in a fresh statement after any concurrent payment has released the invoice lock.
		if (lock) jdbc.sql("SELECT id FROM invoices WHERE id = ? FOR UPDATE").param(id).query(Integer.class).optional();
		return jdbc.sql("""
				SELECT id, invoice_date, due_date, notes, county, delivered_at IS NOT NULL AS delivered,
				       total, %s AS applied, voided_at IS NOT NULL AS voided, estimate_id, tax_rate, updated_at FROM invoices i WHERE id = :id
				""".formatted(APPLIED)).param("id", id).query(Detail.class).optional()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found."));
	}

	@Transactional
	public void voidInvoice(int id, String updatedAt) {
		var invoice = detail(id, true);
		invoice.requireCurrent(updatedAt);
		if (invoice.voided() || invoice.applied().signum() > 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Invoice cannot be voided.");
		}
		jdbc.sql("UPDATE invoices SET voided_at = current_timestamp, updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond') WHERE id = ?")
				.param(id).update();
	}

	InvoiceOptions.Customer customer(int id) {
		return jdbc.sql("""
				SELECT c.id, i.customer_name AS name, c.company, i.customer_address AS address,
				       i.customer_city AS city, i.customer_state AS state, i.customer_zip AS zip,
				       c.phone, c.email, c.delivery_preference, c.taxable OR EXISTS (
				           SELECT 1 FROM invoice_items WHERE invoice_id = i.id AND taxable) AS taxable
				FROM invoices i JOIN customers c ON c.id = i.customer_id WHERE i.id = :id
				""").param("id", id).query(InvoiceOptions.Customer.class).single();
	}

	Page find(InvoiceRange range, LocalDate today, String status, String query, String sort, boolean descending, int page) {
		var params = new HashMap<String, Object>();
		params.put("today", today);
		String source = SUMMARY.formatted(APPLIED);
		if (!query.isBlank()) {
			source += """
					 AND (strpos(i.id::text, :q) > 0
					      OR strpos(lower(concat_ws(' ', customer_name, customer_address, customer_city, customer_state, customer_zip)), lower(:q)) > 0
					      OR customer_id IN (SELECT id FROM customers WHERE strpos(lower(company), lower(:q)) > 0))
					""";
			params.put("q", query.strip());
		}
		if (range.start() != null) {
			source += " AND invoice_date BETWEEN :start AND :end";
			params.put("start", range.start());
			params.put("end", range.end());
		}
		if (!status.equals("all")) source += " AND voided_at IS NULL";
		source = "SELECT * FROM (" + source + ") balances WHERE true";
		source += switch (status) {
			case "all" -> "";
			case "overdue" -> " AND balance > 0 AND due_date < :today";
			case "open" -> " AND balance > 0 AND due_date >= :today";
			case "paid" -> " AND total > 0 AND balance <= 0";
			case "partial" -> " AND balance > 0 AND balance < total";
			default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		};
		int count = jdbc.sql("SELECT count(*) FROM (" + source + ") summaries").params(params).query(Integer.class).single();
		int pages = Math.max(1, Math.ceilDiv(count, PAGE_SIZE));
		int number = Math.clamp(page, 1, pages);
		String column = switch (sort) {
			case "date" -> "invoice_date";
			case "customer" -> "lower(customer_name)";
			case "amount" -> "total";
			case "status" -> "(balance <= 0, due_date)";
			default -> "id";
		};
		String sql = "SELECT * FROM (" + source + ") summaries ORDER BY " + column
				+ (descending ? " DESC" : " ASC") + ", id DESC LIMIT :limit OFFSET :offset";
		var rows = jdbc.sql(sql).params(params).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages, today);
	}
}
