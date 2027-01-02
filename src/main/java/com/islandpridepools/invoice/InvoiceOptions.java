package com.islandpridepools.invoice;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.islandpridepools.customer.Phone;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class InvoiceOptions {
	private static final int SIZE = 100;
	private static final String CUSTOMERS = """
			SELECT id, coalesce(nullif(trim(concat_ws(' ', first_name, last_name)), ''),
			                    nullif(trim(company), ''), 'Unnamed customer') AS name,
			       company, address, city, state, zip, phone, email, delivery_preference, taxable
			FROM customers WHERE true
			""";
	private static final String PRODUCTS = "SELECT id, name, description, price, taxable FROM products WHERE active ";
	private final JdbcClient jdbc;

	InvoiceOptions(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public record Customer(int id, String name, String company, String address, String city, String state, String zip,
			String phone, String email, String deliveryPreference, boolean taxable) {
		public String getCounty() {
			return SalesTax.county(state, zip);
		}

		public String getLocation() {
			return join(", ", address, city, join(" ", state, zip));
		}

		public String getInfo() {
			return info(true);
		}

		public String getPaymentInfo() {
			return info(false);
		}

		private String info(boolean includeDelivery) {
			return join("\n", name.equals(company) ? null : company, getLocation(), Phone.display(phone), email,
					includeDelivery ? "Invoice delivery: " + ("PAPER".equals(deliveryPreference) ? "Paper" : "Email") : null,
					taxable ? null : "Tax exempt (0%)");
		}

		private static String join(String separator, String... fields) {
			return Stream.of(fields).filter(s -> s != null && !s.isBlank()).collect(Collectors.joining(separator));
		}
	}

	record Product(int id, String name, String description, BigDecimal price, boolean taxable) {}
	public record Options(List<?> rows, Integer next) {}

	public Optional<Customer> customer(int id) {
		return jdbc.sql(CUSTOMERS + " AND active AND id = :id").param("id", id).query(Customer.class).optional();
	}

	public Optional<Customer> accountCustomer(int id) {
		return jdbc.sql(CUSTOMERS + " AND id = :id").param("id", id).query(Customer.class).optional();
	}

	public Options customers(String query, int page) {
		String digits = query.matches("[0-9()+. -]+") ? query.replaceAll("[^0-9]", "") : "";
		var rows = jdbc.sql("SELECT * FROM (" + CUSTOMERS + """
				AND active) c WHERE :q = '' OR strpos(lower(concat_ws(' ', name, company, address, city, state, zip, phone, email)), lower(:q)) > 0
				OR (:digits <> '' AND strpos(phone, :digits) > 0)
				ORDER BY lower(name), id LIMIT :size OFFSET :offset
				""").param("q", query).param("digits", digits).param("size", SIZE + 1)
				.param("offset", (long) (page - 1) * SIZE).query(Customer.class).list();
		return options(rows, page, SIZE);
	}

	public Options products(String query, int page, Integer id) {
		if (id != null) return new Options(jdbc.sql(PRODUCTS + "AND id = :id").param("id", id).query(Product.class).list(), null);
		int limit = page == 1 ? 2 * SIZE : SIZE;
		long offset = page == 1 ? 0 : (long) page * SIZE;
		var rows = jdbc.sql(PRODUCTS + """
				AND (:q = '' OR strpos(lower(concat_ws(' ', name, description)), lower(:q)) > 0)
				ORDER BY lower(name), id LIMIT :size OFFSET :offset
				""").param("q", query).param("size", limit + 1).param("offset", offset)
				.query(Product.class).list();
		return options(rows, page, limit);
	}

	private static Options options(List<?> rows, int page, int limit) {
		return rows.size() > limit ? new Options(rows.subList(0, limit), page + 1) : new Options(rows, null);
	}
}
