package com.islandpridepools;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class InvoiceTests {
	@Autowired MockMvc mvc;
	@Autowired JdbcClient jdbc;

	private String version(int id) {
		return jdbc.sql("SELECT updated_at FROM invoices WHERE id = ?").param(id)
				.query(OffsetDateTime.class).single().toInstant().toString();
	}

	private String edit(int id, String draft) {
		return "{\"updatedAt\":\"" + version(id) + "\"," + draft.stripLeading().substring(1);
	}

	@Test
	void directory() throws Exception {
		var today = LocalDate.now(ZoneId.of("America/New_York"));
		int customer = jdbc.sql("INSERT INTO customers (first_name) VALUES ('Test') RETURNING id").query(Integer.class).single();
		int id = invoice(customer, "Past due test", today.minusDays(1), today.minusDays(1));
		invoice(customer, "Due today test", today, today);
		invoice(customer, "At boundary", today, today.minusDays(60));
		invoice(customer, "After boundary", today, today.minusDays(61));
		invoice(customer, "Old test", today.minusMonths(3), today);
		mvc.perform(get("/invoices"))
				.andExpect(status().isOk()).andExpect(content().string(containsString("No. ↓")))
				.andExpect(content().string(containsString("Overdue 1 day")))
				.andExpect(content().string(containsString("Due in 0 days")))
				.andExpect(content().string(not(containsString("Draft"))))
				.andExpect(content().string(containsString("Overdue 60 days")))
				.andExpect(content().string(containsString("Overdue on " + today.minusDays(61).format(DateTimeFormatter.ofPattern("M/d/yy")))))
				.andExpect(content().string(not(containsString("Old test"))));
		mvc.perform(get("/invoices").param("status", "overdue").param("sort", "status"))
				.andExpect(content().string(containsString("Past due test")))
				.andExpect(content().string(not(containsString("Due today test"))));
		mvc.perform(get("/invoices").param("date", "all").param("status", "open"))
				.andExpect(content().string(containsString("Old test")))
				.andExpect(content().string(not(containsString("Past due test"))));
		mvc.perform(get("/invoices").param("date", "custom").param("start", today.toString()).param("end", today.toString()))
				.andExpect(content().string(containsString("Due today test")))
				.andExpect(content().string(not(containsString("Past due test"))));
		mvc.perform(get("/invoices/{id}", id)).andExpect(content().string(containsString("Past due test")));
		mvc.perform(get("/invoices/new")).andExpect(content().string(containsString("← Invoices")));
		mvc.perform(get("/invoices/new").param("customer", Integer.toString(customer)))
				.andExpect(content().string(containsString("← Test")));
	}

	@Test
	void createInvoice() throws Exception {
		int customer = jdbc.sql("""
				INSERT INTO customers(first_name, address, zip) VALUES ('Casey','10 Example Lane','11746') RETURNING id
				""").query(Integer.class).single();
		int product = jdbc.sql("INSERT INTO products(name, price) VALUES ('Pool opening', 350) RETURNING id")
				.query(Integer.class).single();
		mvc.perform(get("/invoices/customers").param("q", "10 example lane"))
				.andExpect(content().string(containsString("data-county=\"SUFFOLK\"")));
		mvc.perform(get("/invoices/products").param("q", "pool opening"))
				.andExpect(content().string(containsString("data-price=\"350.00\"")));
		String draft = """
				{"customerId":%d,"invoiceDate":"2026-05-31","dueDate":"2026-06-30","notes":"Internal",
				 "lines":[{"productId":%d,"name":"Incorrect","quantity":"1.50","price":"10.01","taxable":true},
				          {"name":"Special","quantity":1,"price":5,"serviceDate":"2026-05-30","taxable":false}]}
				""".formatted(customer, product);
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content(draft.replace("10.01", "-1")))
				.andExpect(status().isBadRequest());
		var session = new MockHttpSession();
		mvc.perform(post("/invoices").session(session).contentType(MediaType.APPLICATION_JSON).content(draft))
				.andExpect(status().isOk());
		mvc.perform(get("/invoices").session(session)).andExpect(content().string(containsString("Invoice saved")));
		mvc.perform(get("/invoices").session(session)).andExpect(content().string(not(containsString("Invoice saved"))));
		int id = jdbc.sql("SELECT id FROM invoices WHERE customer_id = ?").param(customer).query(Integer.class).single();
		assertEquals("Casey|SUFFOLK|20.02|1.31|21.33|Internal", jdbc.sql("""
				SELECT concat_ws('|',customer_name,county,subtotal,tax_amount,total,notes) FROM invoices
				WHERE id = ? AND delivered_at IS NULL
				""").param(id).query(String.class).single());
		mvc.perform(get("/invoices/{id}", id)).andExpect(status().isOk())
				.andExpect(content().string(containsString("value=\"05/31/2026\"")))
				.andExpect(content().string(containsString("value=\"05/30/2026\"")))
				.andExpect(content().string(containsString("Pool opening")))
				.andExpect(content().string(containsString("Special")))
				.andExpect(content().string(containsString(">Internal</textarea>")));
		jdbc.sql("UPDATE customers SET taxable = false WHERE id = ?").param(customer).update();
		mvc.perform(get("/invoices/{id}", id)).andExpect(content().string(containsString("data-taxable=\"true\" data-county=\"SUFFOLK\"")));
		mvc.perform(post("/invoices/{id}", id).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft.replace("Internal", "Updated"))))
				.andExpect(status().isOk());
		assertEquals("1.31|21.33|Updated", jdbc.sql("SELECT concat_ws('|', tax_amount, total, notes) FROM invoices WHERE id = ?")
				.param(id).query(String.class).single());
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content(draft)).andExpect(status().isOk());
		assertEquals(1, jdbc.sql("SELECT count(*) FROM invoices WHERE customer_id = ? AND tax_amount = 0 AND tax_rate = 0.0875")
				.param(customer).query(Integer.class).single());
	}

	@Test
	void editInvoice() throws Exception {
		int first = jdbc.sql("INSERT INTO customers(first_name) VALUES ('First') RETURNING id").query(Integer.class).single();
		int second = jdbc.sql("INSERT INTO customers(first_name) VALUES ('Second') RETURNING id").query(Integer.class).single();
		int id = invoice(first, "First", LocalDate.now(), LocalDate.now());
		String url = "/invoices/" + id;
		String draft = """
				{"customerId":%d,"invoiceDate":"2026-01-01","dueDate":"2026-02-01",
				 "lines":[{"name":"Custom","quantity":2,"price":25,"taxable":false}]}
				""";
		String original = version(id);
		String stale = edit(id, draft.formatted(first));
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(draft.formatted(second)))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.error").isNotEmpty());
		mvc.perform(get(url)).andExpect(content().string(containsString("data-updated-at=\"" + original + "\"")));
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft.formatted(second))))
				.andExpect(status().isOk());
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(stale))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.error").isNotEmpty());
		mvc.perform(post(url + "/void").param("updatedAt", original)).andExpect(status().isConflict());
		mvc.perform(get(url)).andExpect(content().string(containsString("value=\"Second\"")))
				.andExpect(content().string(containsString("data-id=\"custom\"")))
				.andExpect(content().string(not(containsString("readonly"))));
		int payment = jdbc.sql("INSERT INTO payments(customer_id, amount, method, payment_date) VALUES (?, 12.34, 'CASH', '2026-01-12') RETURNING id")
				.param(second).query(Integer.class).single();
		jdbc.sql("INSERT INTO payment_allocations(payment_id, invoice_id, amount) VALUES (?, ?, 12.34)").params(payment, id).update();
		mvc.perform(get(url)).andExpect(content().string(containsString("readonly")))
				.andExpect(content().string(containsString("href=\"/payments/" + payment + "?invoice=" + id + "\"")))
				.andExpect(content().string(containsString("Payment on 01/12/2026")))
				.andExpect(content().string(containsString("-$12.34")))
				.andExpect(content().string(containsString("$37.66")));
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft.formatted(second).replace("\"price\":25", "\"price\":5"))))
				.andExpect(status().isBadRequest());
		String change = edit(id, draft.formatted(second).replace("\"price\":25", "\"price\":20"));
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(change))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.warning").value(containsString("$27.66")));
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft.formatted(second))))
				.andExpect(status().isOk());
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content("{\"confirmed\":true," + change.substring(1)))
				.andExpect(status().isConflict()).andExpect(jsonPath("$.error").isNotEmpty())
				.andExpect(jsonPath("$.warning").doesNotExist());
		mvc.perform(get("/invoices").param("date", "all").param("status", "partial"))
				.andExpect(content().string(containsString("Partially paid, $37.66 due")));
		mvc.perform(post(url + "/void").param("updatedAt", version(id))).andExpect(status().isConflict());
		String paymentVersion = jdbc.sql("SELECT extract(epoch FROM updated_at)::text FROM payments WHERE id = ?")
				.param(payment).query(String.class).single();
		mvc.perform(post("/payments/{id}/void", payment).param("updatedAt", paymentVersion)).andExpect(status().is3xxRedirection());
		mvc.perform(get("/invoices").param("date", "all").param("status", "partial"))
				.andExpect(content().string(containsString("No matching invoices.")));
		mvc.perform(get(url)).andExpect(content().string(not(containsString("readonly"))));
		jdbc.sql("UPDATE invoices SET delivered_at = now(), delivery_method = 'PAPER' WHERE id = ?").param(id).update();
		mvc.perform(get(url)).andExpect(content().string(containsString("readonly")));
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft.formatted(second))))
				.andExpect(status().isOk());
		assertEquals(1, jdbc.sql("SELECT count(*) FROM invoice_items WHERE invoice_id = ? AND line_total = 50")
				.param(id).query(Integer.class).single());
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft.formatted(first))))
				.andExpect(status().isBadRequest());
	}

	@Test
	void duplicateSearchAndVoid() throws Exception {
		int customer = jdbc.sql("INSERT INTO customers(first_name, company) VALUES ('Pat', 'Island Works') RETURNING id")
				.query(Integer.class).single();
		LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
		int id = invoice(customer, "Pat", today, today);
		String url = "/invoices/" + id;
		jdbc.sql("UPDATE invoices SET customer_address = '9 Main St', notes = 'Private', delivered_at = now(), delivery_method = 'PAPER' WHERE id = ?").param(id).update();
		jdbc.sql("INSERT INTO invoice_items(invoice_id, position, name, unit_price) VALUES (?, 1, 'Opening', 100)").param(id).update();
		for (String query : new String[]{String.valueOf(id), "PAT", "island works", "9 main"}) {
			mvc.perform(get("/invoices").param("q", query)).andExpect(content().string(containsString("href=\"" + url + "\"")));
		}
		mvc.perform(get("/invoices").param("q", "unmatched")).andExpect(content().string(containsString("No matching invoices.")));
		mvc.perform(get(url)).andExpect(content().string(containsString("Duplicate invoice")))
				.andExpect(content().string(containsString("Invoice " + id)));
		mvc.perform(get("/invoices/new").param("duplicate", String.valueOf(id)))
				.andExpect(content().string(containsString("← Invoice " + id)))
								.andExpect(content().string(containsString("Invoice duplicated")))
				.andExpect(content().string(containsString("data-duplicate=\"" + id + "\"")))
				.andExpect(content().string(containsString("value=\"Opening\"")))
				.andExpect(content().string(containsString("value=\"Pat\"")))
				.andExpect(content().string(not(containsString("Private"))))
				.andExpect(content().string(not(containsString("readonly"))));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM invoices WHERE customer_id = ?").param(customer).query(Integer.class).single());
		mvc.perform(post(url + "/void").param("updatedAt", version(id))).andExpect(status().is3xxRedirection());
		mvc.perform(get("/invoices")).andExpect(content().string(containsString("class=\"voided\"")));
		mvc.perform(get("/invoices").param("status", "open")).andExpect(content().string(not(containsString("href=\"" + url + "\""))));
		mvc.perform(get(url)).andExpect(content().string(containsString("Duplicate invoice")))
				.andExpect(content().string(not(containsString("Void invoice"))));
		String draft = """
				{"customerId":%d,"invoiceDate":"2026-01-01","dueDate":"2026-02-01",
				 "lines":[{"name":"Changed","quantity":1,"price":10,"taxable":false}]}
				""".formatted(customer);
		mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(edit(id, draft))).andExpect(status().isBadRequest());
	}

	private int invoice(int customer, String name, LocalDate date, LocalDate due) {
		return jdbc.sql("""
				INSERT INTO invoices (customer_id, customer_name, invoice_date, due_date, subtotal, tax_rate, tax_amount)
				VALUES (?, ?, ?, ?, 100, 0.08625, 8.63) RETURNING id
				""").params(customer, name, date, due).query(Integer.class).single();
	}
}
