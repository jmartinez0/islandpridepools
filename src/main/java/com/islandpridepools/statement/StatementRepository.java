package com.islandpridepools.statement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class StatementRepository {
	private static final int PAGE_SIZE = 100;
	private static final String SELECT = """
			SELECT id, statement_date, coalesce(nullif(trim(customer_name), ''),
			       nullif(trim(customer_company), ''), 'Unnamed customer') AS customer,
			       start_date, end_date, statement_type, amount_due FROM statements
			""";
	private final JdbcClient jdbc;

	StatementRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public enum Type {
		BALANCE_FORWARD("Balance Forward"), OPEN_ITEM("Open Item"), TRANSACTION("Transaction Statement");

		private final String label;

		Type(String label) {
			this.label = label;
		}

		public String getLabel() {
			return label;
		}
	}

	public record Entry(int id, LocalDate statementDate, String customer, LocalDate startDate,
			LocalDate endDate, Type statementType, BigDecimal amountDue) {}
	record Page(List<Entry> rows, int number, int pages) {}

	public List<Entry> forCustomer(int id) {
		return jdbc.sql(SELECT + " WHERE customer_id = :id ORDER BY statement_date DESC, id DESC")
				.param("id", id).query(Entry.class).list();
	}

	Page find(LocalDate start, LocalDate end, String type, String q, String sort, boolean descending, int page) {
		var params = new HashMap<String, Object>();
		String where = " WHERE true";
		if (!type.equals("all")) {
			where += " AND statement_type = :type";
			params.put("type", type);
		}
		if (start != null) {
			where += " AND statement_date BETWEEN :start AND :end";
			params.put("start", start);
			params.put("end", end);
		}
		if (!q.isBlank()) {
			where += """
					 AND (strpos(id::text, :q) > 0 OR strpos(lower(concat_ws(' ', customer_name, customer_company)), lower(:q)) > 0)
					""";
			params.put("q", q.strip());
		}
		int count = jdbc.sql("SELECT count(*) FROM statements" + where).params(params).query(Integer.class).single();
		int pages = Math.max(1, Math.ceilDiv(count, PAGE_SIZE));
		int number = Math.clamp(page, 1, pages);
		String column = switch (sort) {
			case "statement date" -> "statement_date";
			case "customer" -> "lower(customer)";
			case "start date" -> "start_date";
			case "end date" -> "end_date";
			case "type" -> "statement_type";
			case "amount due" -> "amount_due";
			default -> "id";
		};
		String sql = "SELECT * FROM (" + SELECT + where + ") summaries ORDER BY " + column
				+ (descending ? " DESC" : " ASC") + ", id DESC LIMIT :limit OFFSET :offset";
		var rows = jdbc.sql(sql).params(params).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages);
	}
}
