package com.islandpridepools.customer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.islandpridepools.estimate.EstimateDirectory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class CustomerRepository {
	private static final int PAGE_SIZE = 100;
	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");

	private static final String MATCHING = """
			FROM customers
			WHERE (:status = 'all' OR active = (:status = 'active'))
			  AND (:q = '' OR strpos(lower(concat_ws(' ', first_name, last_name, company,
			      address, city, state, zip, phone, email)), lower(:q)) > 0
			      OR (:digits <> '' AND strpos(regexp_replace(phone, '[^0-9]', '', 'g'), :digits) > 0))
			""";

	private final JdbcClient jdbc;

	CustomerRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record Entry(int id, String name, String address, String phone, String email, BigDecimal balance, BigDecimal overdue) {
		Entry {
			phone = Phone.display(phone);
		}
	}
	record Page(List<Entry> rows, int number, int pages, int total) {}

	Page find(String query, String status, String sort, boolean descending, int page) {
		String digits = query.matches("[0-9()+. -]+") ? query.replaceAll("[^0-9]", "") : "";
		var params = Map.of("q", query, "status", status, "digits", digits);
		int total = jdbc.sql("SELECT count(*) " + MATCHING).params(params).query(Integer.class).single();
		int pages = Math.max(1, Math.ceilDiv(total, PAGE_SIZE));
		int number = Math.clamp(page, 1, pages);
		String column = switch (sort) {
			case "address" -> "lower(address)";
			case "phone" -> "lower(phone)";
			case "email" -> "lower(email)";
			case "balance" -> "balance";
			case "overdue" -> "overdue";
			default -> "lower(name)";
		};
		String sql = """
				SELECT directory.*, coalesce(b.balance, 0) AS balance, coalesce(b.overdue, 0) AS overdue FROM (
				    SELECT id, coalesce(nullif(trim(concat_ws(' ', first_name, last_name)), ''), company) AS name,
				           concat_ws(', ', nullif(address, ''), nullif(city, ''),
				               nullif(trim(concat_ws(' ', state, zip)), '')) AS address, phone, email
				    """ + MATCHING + """
				) directory
				LEFT JOIN (
				    SELECT customer_id, sum(balance) AS balance,
				           sum(balance) FILTER (WHERE due_date < :today) AS overdue
				    FROM (SELECT customer_id, due_date, %s AS balance FROM invoices i WHERE voided_at IS NULL) open_items
				    GROUP BY customer_id
				) b ON b.customer_id = directory.id
				ORDER BY %s %s NULLS LAST, lower(name), id
				LIMIT :limit OFFSET :offset
				""".formatted(invoiceBalance(), column, descending ? "DESC" : "ASC");
		var rows = jdbc.sql(sql).params(params).param("today", LocalDate.now(NEW_YORK)).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages, total);
	}

	private static String invoiceBalance() {
		return """
				greatest(0, i.total - (SELECT coalesce(sum(a.amount), 0)
				    FROM payment_allocations a JOIN payments p ON p.id = a.payment_id
				    WHERE a.invoice_id = i.id AND a.reversed_at IS NULL AND p.voided_at IS NULL))
				""";
	}

	record Transaction(int id, String type, LocalDate transactionDate, LocalDate dueDate,
			BigDecimal amount, BigDecimal balance, boolean voided, String estimateStatus) {
		public boolean isPartial() {
			return !voided && balance.signum() > 0 && balance.compareTo(amount) < 0;
		}

		public String status(LocalDate today) {
			if (estimateStatus != null) return estimateStatus;
			if (voided) return "Void";
			if (type.equals("Payment")) return "Closed";
			if (amount.signum() == 0) return "No balance due";
			if (balance.signum() == 0) return "Paid";
			long days = ChronoUnit.DAYS.between(today, dueDate);
			if (days < -60) return "Overdue on " + dueDate.format(DateTimeFormatter.ofPattern("M/d/yy"));
			return (days < 0 ? "Overdue " : "Due in ") + Math.abs(days) + (Math.abs(days) == 1 ? " day" : " days");
		}
	}

	record Account(List<Transaction> rows, LocalDate today, BigDecimal balance, BigDecimal overdue) {}

	Account account(int id) {
		LocalDate today = LocalDate.now(NEW_YORK);
		String sql = """
				SELECT id, 'Invoice' AS type, invoice_date AS transaction_date, due_date, total AS amount,
				       %s AS balance, voided_at IS NOT NULL AS voided, NULL AS estimate_status
				FROM invoices i WHERE customer_id = :id
				UNION ALL
				SELECT id, 'Payment', payment_date, NULL, amount, 0, voided_at IS NOT NULL, NULL
				FROM payments WHERE customer_id = :id
				UNION ALL
				SELECT id, 'Estimate', estimate_date, NULL, total, 0, false, %s
				FROM estimates e WHERE customer_id = :id
				""".formatted(invoiceBalance(), EstimateDirectory.STATUS_SQL);
		var rows = jdbc.sql(sql + " ORDER BY transaction_date DESC, id DESC, type")
				.param("id", id).param("today", today).query(Transaction.class).list();
		BigDecimal balance = BigDecimal.ZERO, overdue = BigDecimal.ZERO;
		for (var row : rows) {
			if (row.voided() || !row.type().equals("Invoice")) continue;
			balance = balance.add(row.balance());
			if (row.dueDate().isBefore(today)) overdue = overdue.add(row.balance());
		}
		return new Account(rows, today, balance, overdue);
	}

	Optional<CustomerForm> findById(int id) {
		return jdbc.sql("""
				SELECT first_name, last_name, company, address, city, state, zip, phone, email,
				       notes, delivery_preference, taxable, active
				FROM customers WHERE id = :id
				""").param("id", id).query(CustomerForm.class).optional();
	}

	record Duplicate(boolean sameName, boolean sameCompany, String name) {}

	Optional<Duplicate> duplicate(Integer id, CustomerForm customer) {
		return jdbc.sql("""
				SELECT same_name, same_company, name FROM (
				    SELECT id, coalesce(nullif(trim(concat_ws(' ', first_name, last_name)), ''),
				                        nullif(company, ''), 'Unnamed customer') AS name,
				           (trim(coalesce(:first, '')) <> ''
				            AND lower(trim(first_name)) = lower(trim(:first))
				            AND lower(trim(coalesce(last_name, ''))) = lower(trim(coalesce(:last, '')))) IS TRUE AS same_name,
				           (trim(coalesce(:company, '')) <> ''
								            AND lower(trim(company)) = lower(trim(:company))) IS TRUE AS same_company,
								           trim(coalesce(:city, '')) <> '' AND trim(coalesce(:zip, '')) <> ''
				            AND lower(trim(city)) = lower(trim(:city))
				            AND lower(trim(zip)) = lower(trim(:zip)) AS same_address
				    FROM customers
				    WHERE id IS DISTINCT FROM :id AND lower(trim(address)) = lower(trim(:address))
				) matches
				WHERE same_name OR same_company OR same_address
				ORDER BY same_name DESC, same_company DESC, id LIMIT 1
				""").param("id", id).param("first", customer.firstName()).param("last", customer.lastName())
				.param("company", customer.company()).param("address", customer.address())
								.param("city", customer.city()).param("zip", customer.zip())
				.query(Duplicate.class).optional();
	}

	boolean update(int id, CustomerForm customer) {
		return jdbc.sql("""
				UPDATE customers SET first_name = ?, last_name = ?, company = ?, address = ?, city = ?,
					state = ?, zip = ?, phone = ?, email = ?, notes = ?, delivery_preference = ?,
					taxable = ?, active = ?, updated_at = current_timestamp
				WHERE id = ?
				""").params(customer.firstName(), customer.lastName(), customer.company(), customer.address(),
						customer.city(), customer.state(), customer.zip(), customer.phone(), customer.email(),
						customer.notes(), customer.deliveryPreference(), Boolean.TRUE.equals(customer.taxable()),
						Boolean.TRUE.equals(customer.active()), id).update() == 1;
	}

	int insert(CustomerForm customer) {
		return jdbc.sql("""
				INSERT INTO customers (first_name, last_name, company, address, city, state, zip,
				    phone, email, notes, delivery_preference, taxable, active)
				VALUES (:firstName, :lastName, :company, :address, :city, coalesce(nullif(:state, ''), 'NY'),
				    :zip, :phone, :email, :notes, coalesce(:deliveryPreference, 'EMAIL'),
				    coalesce(:taxable, false), coalesce(:active, false))
				RETURNING id
				""").paramSource(customer).query(Integer.class).single();
	}
}
