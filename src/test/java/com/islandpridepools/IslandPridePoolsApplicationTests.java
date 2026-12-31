package com.islandpridepools;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
class IslandPridePoolsApplicationTests {

	@Test
	void customerDirectoryRenders(@Autowired MockMvc mvc) throws Exception {
			mvc.perform(get("/customers"))
					.andExpect(status().isOk())
					.andExpect(content().string(containsString("Name ↑")))
					.andExpect(content().string(containsString("data-sort=\"balance\"")))
					.andExpect(content().string(containsString("commandfor=\"new-customer\"")));
	}

	@Test
	@Transactional
	void createCustomer(@Autowired MockMvc mvc) throws Exception {
		var result = mvc.perform(post("/customers").param("company", "Robin").param("deliveryPreference", "PAPER"))
				.andExpect(status().is3xxRedirection())
				.andExpect(flash().attribute("toast", "Customer saved"))
				.andReturn();
		mvc.perform(get(result.getResponse().getRedirectedUrl()))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("<h1>Robin</h1>")));
	}

	@ParameterizedTest
	@ValueSource(strings = {"5168593129", "516-859-3129", "(516) 859-3129"})
	@Transactional
	void phoneFormats(String phone, @Autowired MockMvc mvc, @Autowired JdbcClient jdbc) throws Exception {
		var response = mvc.perform(post("/customers").param("firstName", "Robin").param("phone", phone)
				.param("deliveryPreference", "PAPER")).andExpect(status().is3xxRedirection()).andReturn().getResponse();
		String url = response.getRedirectedUrl();
		int id = Integer.parseInt(url.substring(url.lastIndexOf('/') + 1));
		org.junit.jupiter.api.Assertions.assertEquals("5168593129",
				jdbc.sql("SELECT phone FROM customers WHERE id = ?").param(id).query(String.class).single());
		mvc.perform(get(url)).andExpect(content().string(containsString("<dd>(516) 859-3129</dd>")));
	}

	@ParameterizedTest
	@ValueSource(strings = {"+15168593129", "(516)8593129", "(516)859-3129", "516859312"})
	@Transactional
	void rejectUnsupportedPhone(String phone, @Autowired MockMvc mvc) throws Exception {
		mvc.perform(post("/customers").param("firstName", "Robin").param("phone", phone)
				.param("deliveryPreference", "PAPER"))
				.andExpect(flash().attribute("errors", hasItem("Enter a 10-digit phone number.")));
	}

	@Test
	@Transactional
	void editCustomer(@Autowired MockMvc mvc, @Autowired JdbcClient jdbc) throws Exception {
		int id = jdbc.sql("""
				INSERT INTO customers (first_name, delivery_preference, notes, phone)
				VALUES ('Robin', 'PAPER', 'Gate code', '5165550101') RETURNING id
				""").query(Integer.class).single();
		mvc.perform(get("/customers").param("sort", "balance").param("dir", "desc").param("q", "Robin"))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("Balance ↓")))
				.andExpect(content().string(containsString("$0.00")))
				.andExpect(content().string(containsString("href=\"/customers/" + id + "\"")));
		mvc.perform(get("/customers/{id}", id))
				.andExpect(status().isOk())
				.andExpect(content().string(containsString("href=\"/customers\">← Customers</a>")))
				.andExpect(content().string(containsString("<h1>Robin</h1>")))
				.andExpect(content().string(containsString("commandfor=\"edit-customer\"")))
				.andExpect(content().string(containsString("popovertarget=\"transactions\"")))
				.andExpect(content().string(containsString("Edit customer")))
				.andExpect(content().string(containsString("value=\"Robin\"")))
				.andExpect(content().string(containsString("Gate code")))
								.andExpect(content().string(containsString("value=\"(516) 555-0101\"")))
				.andExpect(content().string(containsString("value=\"PAPER\" selected")));
		for (String type : new String[] {"invoices", "payments", "estimates", "statements"}) {
			mvc.perform(get("/" + type + "/new").param("customer", Integer.toString(id)))
					.andExpect(status().isOk())
					.andExpect(content().string(containsString("href=\"/customers/" + id + "\">← Robin</a>")));
		}
		mvc.perform(post("/customers/{id}", id).param("firstName", "Casey").param("active", "true")
				.param("email", "casey@example.com").param("_taxable", "on").param("deliveryPreference", "EMAIL").param("phone", "(631) 555-0102"))
				.andExpect(redirectedUrl("/customers/" + id))
								.andExpect(flash().attribute("toast", "Customer saved"));
		org.junit.jupiter.api.Assertions.assertTrue(jdbc.sql("""
				SELECT first_name = 'Casey' AND phone = '6315550102' AND active AND NOT taxable AND delivery_preference = 'EMAIL'
				FROM customers WHERE id = ?
				""").param(id).query(Boolean.class).single());
	}

	@Test
	@Transactional
	void missingNameAndEmail(@Autowired MockMvc mvc) throws Exception {
		mvc.perform(post("/customers").param("firstName", " ").param("lastName", "Doe").param("email", " "))
				.andExpect(flash().attribute("errors", hasItem("Enter a first name or company name.")))
				.andExpect(flash().attribute("errors", hasItem("Enter an email address for email delivery.")));
	}

	@Test
	@Transactional
	void duplicateCompanyAndStreet(@Autowired MockMvc mvc, @Autowired JdbcClient jdbc) throws Exception {
		int id = jdbc.sql("""
				INSERT INTO customers (company, address, active)
				VALUES ('TEST CO', '23 TEST ST', false) RETURNING id
				""").query(Integer.class).single();
		String warning = "There's already a company named Test Co at 23 Test St. Are you sure?";
		mvc.perform(post("/customers").param("company", "Test Co").param("address", "23 Test St")
				.param("deliveryPreference", "PAPER"))
				.andExpect(flash().attribute("warning", warning));
		mvc.perform(post("/customers/{id}", id).param("company", "Test Co").param("address", "23 Test St")
				.param("deliveryPreference", "PAPER"))
				.andExpect(flash().attribute("toast", "Customer saved"));
	}

	@Test
	@Transactional
	void duplicateWarnings(@Autowired MockMvc mvc, @Autowired JdbcClient jdbc) throws Exception {
		int id = jdbc.sql("""
				INSERT INTO customers (first_name, address, city, zip, active)
				VALUES ('Robin', '23 TEST ST', 'Town', '12345', false) RETURNING id
				""").query(Integer.class).single();
		String nameWarning = "There's already a customer named ROBIN at 23 Test St. Are you sure?";
		mvc.perform(post("/customers").param("firstName", "ROBIN").param("lastName", "")
				.param("address", "23 Test St").param("city", "TOWN").param("zip", "12345")
				.param("deliveryPreference", "PAPER"))
				.andExpect(flash().attribute("warning", nameWarning));
		mvc.perform(post("/customers").param("company", "Test Co").param("address", "23 Test St")
				.param("city", "TOWN").param("zip", "12345").param("deliveryPreference", "PAPER"))
				.andExpect(flash().attribute("warning", "There's already a customer at 23 Test St, TOWN, 12345 (Robin). Are you sure?"));
		mvc.perform(post("/customers/{id}", id).param("firstName", "Robin").param("address", "23 Test St")
				.param("deliveryPreference", "PAPER"))
				.andExpect(flash().attribute("toast", "Customer saved"));
		mvc.perform(post("/customers").param("firstName", "ROBIN").param("address", "23 Test St")
				.param("deliveryPreference", "PAPER").param("confirmation", nameWarning))
				.andExpect(flash().attribute("toast", "Customer saved"));
	}
}
