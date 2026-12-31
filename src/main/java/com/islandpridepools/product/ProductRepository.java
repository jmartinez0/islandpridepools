package com.islandpridepools.product;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ProductRepository {
	private static final int PAGE_SIZE = 100;
	private static final String MATCHING = """
			FROM products
			WHERE (:status = 'all' OR active = (:status = 'active'))
			  AND (:q = '' OR strpos(lower(concat_ws(' ', name, description)), lower(:q)) > 0)
			""";

	private final JdbcClient jdbc;

	ProductRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record Entry(int id, String name, String description, BigDecimal price, boolean taxable, boolean active) {}
	record Page(List<Entry> rows, int number, int pages) {}

	Page find(String query, String status, String sort, boolean descending, int page) {
		var params = Map.of("q", query, "status", status);
		int total = jdbc.sql("SELECT count(*) " + MATCHING).params(params).query(Integer.class).single();
		int pages = Math.max(1, Math.ceilDiv(total, PAGE_SIZE));
		int number = Math.clamp(page, 1, pages);
		String column = switch (sort) {
			case "description" -> "lower(description)";
			case "price" -> "price";
			case "taxable" -> "taxable";
			case "active" -> "active";
			default -> "lower(name)";
		};
		String sql = "SELECT id, name, description, price, taxable, active " + MATCHING + """
				ORDER BY %s %s NULLS LAST, lower(name), id
				LIMIT :limit OFFSET :offset
				""".formatted(column, descending ? "DESC" : "ASC");
		var rows = jdbc.sql(sql).params(params).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages);
	}

	boolean needsNameConfirmation(String name, Integer id) {
		return jdbc.sql("""
				SELECT EXISTS (SELECT FROM products WHERE lower(trim(name)) = lower(:name))
				   AND NOT EXISTS (SELECT FROM products WHERE id = :id AND lower(trim(name)) = lower(:name))
				""").param("name", name).param("id", id).query(Boolean.class).single();
	}

	private static final String INSERT = """
				INSERT INTO products (name, description, price, taxable, active)
				VALUES (:name, :description, :price, :taxable, :active)
				""";

	int insert(ProductForm product) {
		return jdbc.sql(INSERT + "RETURNING id").paramSource(product).query(Integer.class).single();
	}

	boolean save(ProductForm product) {
		String sql = product.id() == null ? INSERT : """
				UPDATE products SET name = :name, description = :description, price = :price,
				    taxable = :taxable, active = :active, updated_at = current_timestamp
				WHERE id = :id
				""";
		return jdbc.sql(sql).paramSource(product).update() == 1;
	}
}
