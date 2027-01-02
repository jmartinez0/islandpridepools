package com.islandpridepools.statement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import com.islandpridepools.invoice.InvoiceOptions;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class StatementService {
	private final JdbcClient jdbc;
	private final InvoiceOptions customers;

	StatementService(JdbcClient jdbc, InvoiceOptions customers) {
		this.jdbc = jdbc;
		this.customers = customers;
	}

	record Draft(Integer customerId, LocalDate statementDate, String type, LocalDate startDate, LocalDate endDate,
			boolean send, String email, Integer originCustomer, String updatedAt) {
		void validate() {
			if (customerId == null || statementDate == null || endDate == null || type == null
					|| !List.of("BALANCE_FORWARD", "OPEN_ITEM", "TRANSACTION").contains(type)) {
				throw invalid("Select a customer, statement type and dates.");
			}
			if (type.equals("OPEN_ITEM") != (startDate == null) || startDate != null && startDate.isAfter(endDate)) {
				throw invalid("Enter a valid statement date range. Start date cannot be after end date.");
			}
			if (send && (email == null || !email.matches("[^\\s@]+@[^\\s@]+"))) throw invalid("Enter a valid email address.");
		}
	}

	record Header(int customerId, String customerName, String customerCompany, String customerAddress, String customerCity,
			String customerState, String customerZip, String type, LocalDate startDate, LocalDate endDate,
			BigDecimal balanceForward, BigDecimal currentDue, BigDecimal overdue1To30, BigDecimal overdue31To60,
			BigDecimal overdue61To90, BigDecimal overdue91Plus) {
		public BigDecimal getAmountDue() {
			return currentDue.add(overdue1To30).add(overdue31To60).add(overdue61To90).add(overdue91Plus);
		}

		boolean matches(Draft draft) {
			return customerId == draft.customerId() && type.equals(draft.type())
					&& Objects.equals(startDate, draft.startDate()) && endDate.equals(draft.endDate());
		}
	}

	record Item(Integer invoiceId, Integer paymentId, LocalDate transactionDate, LocalDate dueDate,
			BigDecimal amount, BigDecimal amountReceived) {}
	record Row(Item item, BigDecimal balance) {}
	record Snapshot(Header header, LocalDate statementDate, boolean locked, List<Item> items, String updatedAt) {
		public List<Row> getRows() {
			var rows = new ArrayList<Row>();
			BigDecimal running = header.balanceForward();
			for (Item item : items) {
				if (running != null) running = running.add(item.amount());
				rows.add(new Row(item, running != null ? running : item.amount().subtract(item.amountReceived())));
			}
			return rows;
		}

		public BigDecimal getTotalAmount() {
			return items.stream().map(Item::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
		}

		public BigDecimal getTotalReceived() {
			return items.stream().map(Item::amountReceived).filter(Objects::nonNull).reduce(BigDecimal.ZERO, BigDecimal::add);
		}
	}

	int nextNumber() {
		return jdbc.sql("SELECT CASE WHEN is_called THEN last_value + 1 ELSE last_value END FROM statements_id_seq")
				.query(Integer.class).single();
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Snapshot load(int id) {
		var saved = jdbc.sql("SELECT *, extract(epoch FROM updated_at)::text AS version FROM statements WHERE id = ?")
				.param(id).query((rs, n) -> {
			var header = new Header(rs.getInt("customer_id"), rs.getString("customer_name"), rs.getString("customer_company"),
					rs.getString("customer_address"), rs.getString("customer_city"), rs.getString("customer_state"),
					rs.getString("customer_zip"), rs.getString("statement_type"), rs.getObject("start_date", LocalDate.class),
					rs.getObject("end_date", LocalDate.class), rs.getBigDecimal("balance_forward"), rs.getBigDecimal("current_due"),
					rs.getBigDecimal("overdue_1_30"), rs.getBigDecimal("overdue_31_60"), rs.getBigDecimal("overdue_61_90"),
					rs.getBigDecimal("overdue_91_plus"));
			return new Snapshot(header, rs.getObject("statement_date", LocalDate.class), rs.getObject("delivered_at") != null,
					List.of(), rs.getString("version"));
		}).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Statement not found."));
		var items = jdbc.sql("""
				SELECT invoice_id, payment_id, transaction_date, due_date, amount, amount_received
				FROM statement_items WHERE statement_id = ? ORDER BY position
				""").param(id).query(Item.class).list();
		return new Snapshot(saved.header(), saved.statementDate(), saved.locked(), items, saved.updatedAt());
	}

	@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
	public Snapshot preview(Integer id, Draft draft) {
		draft.validate();
		if (id != null) {
			var saved = load(id);
			if (saved.locked()) return saved;
			if (saved.header().matches(draft)) return new Snapshot(saved.header(), draft.statementDate(), false, saved.items(), saved.updatedAt());
		}
		return generate(draft);
	}

	private Snapshot generate(Draft d) {
		var customer = customers.accountCustomer(d.customerId()).orElseThrow(() -> invalid("Customer not found."));
		boolean forward = d.type().equals("BALANCE_FORWARD");
		boolean transactions = d.type().equals("TRANSACTION");
		// Restrict receipts to invoices in scope, even when one payment spans multiple periods.
		var activity = jdbc.sql("""
				WITH bills AS (
				    SELECT id, invoice_date, due_date, total FROM invoices
				    WHERE customer_id = :customer AND voided_at IS NULL AND invoice_date <= :cutoff
				), receipts AS (
				    SELECT a.invoice_id, p.id, p.payment_date, a.amount
				    FROM bills i JOIN payment_allocations a ON a.invoice_id = i.id JOIN payments p ON p.id = a.payment_id
				    WHERE a.reversed_at IS NULL AND p.voided_at IS NULL AND p.payment_date <= :cutoff
				)
				SELECT i.id AS invoice_id, NULL::integer AS payment_id, i.invoice_date AS transaction_date, i.due_date,
				       i.total AS amount, coalesce(sum(r.amount), 0) AS amount_received
				FROM bills i LEFT JOIN receipts r ON r.invoice_id = i.id GROUP BY i.id, i.invoice_date, i.due_date, i.total
				UNION ALL
				SELECT NULL, id, payment_date, NULL, -sum(amount), NULL FROM receipts WHERE :forward GROUP BY id, payment_date
				ORDER BY transaction_date, invoice_id NULLS LAST, payment_id
				""").param("customer", d.customerId()).param("cutoff", d.endDate()).param("forward", forward).query(Item.class).list();
		var items = new ArrayList<Item>();
		BigDecimal opening = BigDecimal.ZERO;
		BigDecimal[] aging = new BigDecimal[5];
		java.util.Arrays.fill(aging, BigDecimal.ZERO);
		for (Item item : activity) {
			boolean earlier = d.startDate() != null && item.transactionDate().isBefore(d.startDate());
			if (transactions && earlier) continue;
			if (item.invoiceId() != null) {
				var open = item.amount().subtract(item.amountReceived());
				if (!forward && !transactions && open.signum() <= 0) continue;
				long days = ChronoUnit.DAYS.between(item.dueDate(), d.endDate());
				int bucket = days <= 0 ? 0 : days <= 30 ? 1 : days <= 60 ? 2 : days <= 90 ? 3 : 4;
				aging[bucket] = aging[bucket].add(open);
			}
			if (earlier) opening = opening.add(item.amount());
			else items.add(forward ? new Item(item.invoiceId(), item.paymentId(), item.transactionDate(), item.dueDate(), item.amount(), null) : item);
		}
		var header = new Header(customer.id(), customer.name(), customer.company(), customer.address(), customer.city(),
				customer.state(), customer.zip(), d.type(), d.startDate(), d.endDate(), forward ? opening : null,
				aging[0], aging[1], aging[2], aging[3], aging[4]);
		BigDecimal limit = BigDecimal.TEN.pow(10);
		if (forward && opening.abs().compareTo(limit) >= 0) throw invalid("Balance forward exceeds the supported limit.");
		if (header.getAmountDue().compareTo(limit) >= 0) throw invalid("Statement amount exceeds the supported limit.");
		return new Snapshot(header, d.statementDate(), false, items, null);
	}

	@Transactional
	public int save(Integer id, Draft draft) {
		draft.validate();
		if (id != null) {
			lockDraft(id, draft.updatedAt());
			var saved = load(id);
			if (saved.header().matches(draft)) {
				jdbc.sql("""
						UPDATE statements SET statement_date = ?,
						    updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond') WHERE id = ?
						""")
						.params(draft.statementDate(), id).update();
				return id;
			}
		}
		var snapshot = generate(draft);
		String sql = id == null ? """
				INSERT INTO statements (customer_id, customer_name, customer_company, customer_address, customer_city,
				    customer_state, customer_zip, statement_type, statement_date, start_date, end_date, balance_forward,
				    current_due, overdue_1_30, overdue_31_60, overdue_61_90, overdue_91_plus)
				VALUES (:customerId, :customerName, :customerCompany, :customerAddress, :customerCity, :customerState,
				    :customerZip, :type, :statementDate, :startDate, :endDate, :balanceForward, :currentDue,
				    :overdue1To30, :overdue31To60, :overdue61To90, :overdue91Plus) RETURNING id
				""" : """
				UPDATE statements SET customer_id = :customerId, customer_name = :customerName, customer_company = :customerCompany,
				    customer_address = :customerAddress, customer_city = :customerCity, customer_state = :customerState,
				    customer_zip = :customerZip, statement_type = :type, statement_date = :statementDate, start_date = :startDate,
				    end_date = :endDate, balance_forward = :balanceForward, current_due = :currentDue, overdue_1_30 = :overdue1To30,
				    overdue_31_60 = :overdue31To60, overdue_61_90 = :overdue61To90, overdue_91_plus = :overdue91Plus,
				    updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond') WHERE id = :id RETURNING id
				""";
		var h = snapshot.header();
		int savedId = jdbc.sql(sql).param("id", id).param("statementDate", draft.statementDate())
				.param("customerId", h.customerId()).param("customerName", h.customerName()).param("customerCompany", h.customerCompany())
				.param("customerAddress", h.customerAddress()).param("customerCity", h.customerCity()).param("customerState", h.customerState())
				.param("customerZip", h.customerZip()).param("type", h.type()).param("startDate", h.startDate()).param("endDate", h.endDate())
				.param("balanceForward", h.balanceForward()).param("currentDue", h.currentDue()).param("overdue1To30", h.overdue1To30())
				.param("overdue31To60", h.overdue31To60()).param("overdue61To90", h.overdue61To90()).param("overdue91Plus", h.overdue91Plus())
				.query(Integer.class).single();
		if (id != null) jdbc.sql("DELETE FROM statement_items WHERE statement_id = ?").param(id).update();
		int position = 1;
		for (var item : snapshot.items()) {
			jdbc.sql("""
					INSERT INTO statement_items(statement_id, invoice_id, payment_id, position, transaction_date, due_date, amount, amount_received)
					VALUES (?, ?, ?, ?, ?, ?, ?, ?)
					""").params(savedId, item.invoiceId(), item.paymentId(), position++, item.transactionDate(), item.dueDate(),
						item.amount(), item.amountReceived()).update();
		}
		return savedId;
	}

	@Transactional
	public void delete(int id, String updatedAt) {
		lockDraft(id, updatedAt);
		jdbc.sql("DELETE FROM statements WHERE id = ?").param(id).update();
	}

	private void lockDraft(int id, String updatedAt) {
		record Version(boolean delivered, String updatedAt) {}
		var current = jdbc.sql("""
				SELECT delivered_at IS NOT NULL AS delivered, extract(epoch FROM updated_at)::text AS updated_at
				FROM statements WHERE id = ? FOR UPDATE
				""").param(id).query(Version.class).optional()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Statement not found."));
		if (current.delivered()) throw locked();
		if (!current.updatedAt().equals(updatedAt)) {
			throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "Statement changed. Reload before trying again.");
		}
	}

	private static ResponseStatusException invalid(String reason) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
	}

	private static ResponseStatusException locked() {
		return new ResponseStatusException(HttpStatus.CONFLICT, "Delivered statements cannot be changed or deleted.");
	}
}
