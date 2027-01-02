package com.islandpridepools.payment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.web.server.ResponseStatusException;

@Repository
class PaymentRepository {
	private static final int PAGE_SIZE = 100;
	private final JdbcClient jdbc;

	PaymentRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record Entry(int id, LocalDate paymentDate, String customerName, BigDecimal amount, String method, String reference, boolean voided) {}
	record Page(List<Entry> rows, int number, int pages) {}
	record Payment(int id, int customerId, BigDecimal amount, String method, LocalDate paymentDate, String reference, String memo, boolean voided, String updatedAt) {}
	record Invoice(int id, LocalDate dueDate, BigDecimal total, BigDecimal openBalance, BigDecimal applied) {}
	record Account(BigDecimal balance, List<Invoice> rows) {}

	Page find(LocalDate start, LocalDate end, String status, String method, String q, String sort, boolean descending, int page) {
		var params = new HashMap<String, Object>();
		String source = """
				SELECT p.id, p.payment_date, coalesce(nullif(trim(concat_ws(' ', c.first_name, c.last_name)), ''),
				       nullif(trim(c.company), ''), 'Unnamed customer') AS customer_name,
				       p.amount, p.method, p.reference, p.voided_at IS NOT NULL AS voided
				FROM payments p JOIN customers c ON c.id = p.customer_id WHERE true
				""";
		source += switch (status) {
			case "all" -> "";
			case "closed" -> " AND p.voided_at IS NULL";
			case "void" -> " AND p.voided_at IS NOT NULL";
			default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		};
		if (!method.equals("all")) {
			source += " AND p.method = :method";
			params.put("method", method);
		}
		if (start != null) {
			source += " AND p.payment_date BETWEEN :start AND :end";
			params.put("start", start);
			params.put("end", end);
		}
		if (!q.isBlank()) {
			source += """
					 AND (strpos(p.id::text, :q) > 0 OR strpos(lower(p.reference), lower(:q)) > 0
					      OR strpos(lower(concat_ws(' ', c.first_name, c.last_name, c.company)), lower(:q)) > 0)
					""";
			params.put("q", q.strip());
		}
		int count = jdbc.sql("SELECT count(*) FROM (" + source + ") summaries").params(params).query(Integer.class).single();
		int pages = Math.max(1, Math.ceilDiv(count, PAGE_SIZE));
		int number = Math.clamp(page, 1, pages);
		String column = switch (sort) {
			case "date" -> "payment_date";
			case "customer" -> "lower(customer_name)";
			case "amount" -> "amount";
			case "type" -> "method";
			case "reference" -> "lower(reference)";
			case "status" -> "voided";
			default -> "id";
		};
		String sql = "SELECT * FROM (" + source + ") summaries ORDER BY " + column
				+ (descending ? " DESC" : " ASC") + ", id DESC LIMIT :limit OFFSET :offset";
		var rows = jdbc.sql(sql).params(params).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages);
	}

	Payment detail(int id) {
		return jdbc.sql("""
				SELECT id, customer_id, amount, method, payment_date, reference, memo, voided_at IS NOT NULL AS voided,
				       extract(epoch FROM updated_at)::text AS updated_at
				FROM payments WHERE id = :id
				""").param("id", id).query(Payment.class).optional()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Payment not found."));
	}

	int nextNumber() {
		return jdbc.sql("SELECT CASE WHEN is_called THEN last_value + 1 ELSE last_value END FROM payments_id_seq")
				.query(Integer.class).single();
	}

	Integer invoiceCustomer(int invoiceId) {
		return jdbc.sql("SELECT customer_id FROM invoices WHERE id = :id AND voided_at IS NULL")
				.param("id", invoiceId).query(Integer.class).optional()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found."));
	}

	Account account(int customerId, Integer paymentId) {
		// A void reversal preserves the last allocation for display, but no longer reduces today's balance.
		var rows = jdbc.sql("""
				WITH balances AS (
				    SELECT i.id, i.due_date, i.total,
				           i.total - coalesce(sum(a.amount) FILTER (WHERE a.reversed_at IS NULL AND p.voided_at IS NULL), 0) AS balance,
				           coalesce(sum(a.amount) FILTER (WHERE p.id = :paymentId AND p.voided_at IS NULL AND a.reversed_at IS NULL), 0) AS add_back,
				           coalesce(sum(a.amount) FILTER (WHERE p.id = :paymentId AND a.reversed_at IS NOT DISTINCT FROM p.voided_at), 0) AS applied
				    FROM invoices i LEFT JOIN payment_allocations a ON a.invoice_id = i.id
				    LEFT JOIN payments p ON p.id = a.payment_id
				    WHERE i.customer_id = :customerId AND i.voided_at IS NULL
				    GROUP BY i.id, i.due_date, i.total
				)
				SELECT id, due_date, total, balance + add_back AS open_balance, applied, sum(balance) OVER () AS account_balance
				FROM balances WHERE balance > 0 OR applied > 0 ORDER BY due_date, id
				""").param("customerId", customerId).param("paymentId", paymentId).query(BalanceRow.class).list();
		return new Account(rows.isEmpty() ? BigDecimal.ZERO : rows.getFirst().accountBalance(),
				rows.stream().map(r -> new Invoice(r.id(), r.dueDate(), r.total(), r.openBalance(), r.applied())).toList());
	}

	private record BalanceRow(int id, LocalDate dueDate, BigDecimal total, BigDecimal openBalance, BigDecimal applied, BigDecimal accountBalance) {}
}
