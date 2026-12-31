package com.islandpridepools;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class ProductTests {
	@Autowired MockMvc mvc;
	@Autowired JdbcClient jdbc;

	@Test
	void createAndEdit() throws Exception {
		mvc.perform(post("/products").param("name", "Test pool opening").param("price", "1234.50")
				.param("taxable", "true").param("active", "true"))
				.andExpect(redirectedUrl("/products")).andExpect(flash().attribute("toast", "Product saved"));
		int id = jdbc.sql("SELECT id FROM products WHERE name = 'Test pool opening'").query(Integer.class).single();
		mvc.perform(get("/products").param("q", "TEST POOL").param("sort", "price").param("dir", "desc"))
				.andExpect(status().isOk()).andExpect(content().string(containsString("Price ↓")))
				.andExpect(content().string(containsString("$1,234.50")));
		mvc.perform(post("/products").param("id", Integer.toString(id)).param("name", "Test pool opening")
				.param("description", "Spring cleanup").param("price", "125").param("_active", "on").param("_taxable", "on"))
				.andExpect(flash().attribute("toast", "Product saved"));
		mvc.perform(get("/products").param("q", "Spring cleanup"))
				.andExpect(content().string(not(containsString("Test pool opening"))));
		mvc.perform(get("/products").param("status", "inactive").param("q", "Spring cleanup"))
				.andExpect(content().string(containsString("Test pool opening")))
				.andExpect(content().string(containsString("data-taxable=\"false\"")));
	}

	@Test
	void onlyRenamingToAnotherProductNeedsConfirmation() throws Exception {
		int id = jdbc.sql("INSERT INTO products (name, price) VALUES ('Filter', 10) RETURNING id")
				.query(Integer.class).single();
		jdbc.sql("INSERT INTO products (name, price) VALUES ('Filter', 20), ('Pump', 30)").update();
		for (String name : new String[] {"Filter", "FILTER"}) {
			mvc.perform(post("/products").param("id", Integer.toString(id)).param("name", name).param("price", "15"))
					.andExpect(flash().attribute("toast", "Product saved"));
		}
		mvc.perform(post("/products").param("id", Integer.toString(id)).param("name", "pump").param("price", "15"))
				.andExpect(flash().attribute("warning", "There's already a product named pump. Are you sure?"));
		assertEquals("FILTER", jdbc.sql("SELECT name FROM products WHERE id = ?").param(id).query(String.class).single());
	}

	@Test
	void duplicateNeedsConfirmation() throws Exception {
		jdbc.sql("INSERT INTO products (name, price, active) VALUES ('Test Filter', 5, false)").update();
		mvc.perform(post("/products").param("name", "TEST FILTER").param("price", "12.50"))
				.andExpect(flash().attribute("warning", "There's already a product named TEST FILTER. Are you sure?"));
		mvc.perform(post("/products").param("name", "TEST FILTER").param("price", "12.50")
				.param("confirmation", "TEST FILTER")).andExpect(flash().attribute("toast", "Product saved"));
		assertEquals(2, jdbc.sql("SELECT count(*) FROM products WHERE lower(name) = 'test filter'").query(Integer.class).single());
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "0", "-1", "0.001", "10000000000", "abc", "NaN"})
	void invalidPrice(String price) throws Exception {
		mvc.perform(post("/products").param("name", "Filter").param("price", price)).andExpect(status().isBadRequest());
	}

	@Test
	void blankName() throws Exception {
		mvc.perform(post("/products").param("name", "  ").param("price", "1")).andExpect(status().isBadRequest());
	}
}
