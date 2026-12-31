package com.islandpridepools.customer;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class CustomerRepository {
	private static final int PAGE_SIZE = 100;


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

	record Entry(int id, String name, String address, String phone, String email, BigDecimal balance) {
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
			default -> "lower(name)";
		};
		String sql = """
				SELECT id, name, address, phone, email, 0.00::numeric AS balance FROM (
				    SELECT id, coalesce(nullif(trim(concat_ws(' ', first_name, last_name)), ''), company) AS name,
				           concat_ws(', ', nullif(address, ''), nullif(city, ''),
				               nullif(trim(concat_ws(' ', state, zip)), '')) AS address, phone, email
				    """ + MATCHING + """
				) directory
				ORDER BY %s %s NULLS LAST, lower(name), id
				LIMIT :limit OFFSET :offset
				""".formatted(column, descending ? "DESC" : "ASC");
		var rows = jdbc.sql(sql).params(params).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages, total);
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
