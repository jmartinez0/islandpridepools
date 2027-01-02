package com.islandpridepools;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;

@SpringBootTest
@AutoConfigureMockMvc
@Transactional
class PaymentTests {
	@Autowired MockMvc mvc;
	@Autowired JdbcClient jdbc;
	private final LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));

	@Test
	void directoryAndEditor() throws Exception {
		int customer = customer("PaymentTestCasey");
		mvc.perform(get("/payments/new").param("customer", String.valueOf(customer)))
				.andExpect(content().string(containsString("This customer has no outstanding invoices.")))
				.andExpect(content().string(containsString("id=\"clear-payment\"")));
		int paid = invoice(customer);
		int partial = invoice(customer);
		int other = invoice(customer("PaymentTestMorgan"));
		int id = create(customer, draft(customer, "125.25", "CHECK", "PoolCheck-" + customer,
				allocation(paid, "100"), allocation(partial, "25.25")));
		String link = "href=\"/payments/" + id + "\"";
		mvc.perform(get("/payments").param("q", "poolcheck-" + customer).param("status", "closed"))
				.andExpect(status().isOk()).andExpect(content().string(containsString(link)))
				.andExpect(content().string(containsString("PaymentTestCasey")));
		mvc.perform(get("/payments").param("q", "PoolCheck-" + customer).param("status", "void"))
				.andExpect(status().isOk()).andExpect(content().string(not(containsString(link))));
		mvc.perform(get("/payments/new")).andExpect(status().isOk())
				.andExpect(content().string(containsString("Outstanding invoices")));
		mvc.perform(get("/payments/new").param("invoice", String.valueOf(partial)))
				.andExpect(status().isOk()).andExpect(content().string(containsString("data-selected=\"" + partial + "\"")))
				.andExpect(content().string(containsString("value=\"PaymentTestCasey\"")));
		mvc.perform(get("/payments/new").param("customer", String.valueOf(customer)))
				.andExpect(status().isOk()).andExpect(content().string(containsString("value=\"PaymentTestCasey\"")))
				.andExpect(content().string(containsString("data-balance=\"74.75\"")));
		mvc.perform(get("/payments/outstanding").param("customer", String.valueOf(customer)))
				.andExpect(status().isOk()).andExpect(content().string(containsString("data-open=\"74.75\"")))
				.andExpect(content().string(containsString("href=\"/invoices/" + partial + "\"")))
				.andExpect(content().string(not(containsString("href=\"/invoices/" + paid + "\""))))
				.andExpect(content().string(not(containsString("href=\"/invoices/" + other + "\""))));
		mvc.perform(get("/payments/{id}", id)).andExpect(status().isOk())
				.andExpect(content().string(containsString("value=\"PoolCheck-" + customer + "\"")))
				.andExpect(content().string(containsString("href=\"/invoices/" + paid + "\"")))
				.andExpect(content().string(containsString("value=\"25.25\"")));
	}

	@Test
	void requiresExactAllocationsAndMatchingCustomer() throws Exception {
		int customer = customer("PaymentTestTaylor");
		int invoice = invoice(customer);
		int other = invoice(customer("PaymentTestAlex"));
		for (String invalid : List.of(
				draft(customer, "20", "CASH", ""),
				draft(customer, "20", "CASH", "", allocation(invoice, "19.99")),
				draft(customer, "20", "CASH", "", allocation(invoice, "20.01")),
				draft(customer, "20", "CASH", "", allocation(invoice, "10"), allocation(invoice, "10")),
				draft(customer, "20", "CASH", "", allocation(other, "20")))) {
			save("/payments", invalid).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
		}
		assertEquals(0, count(customer));
		int id = create(customer, draft(customer, "20", "CASH", "", allocation(invoice, "20")));
		save("/payments/" + id, draft(customer, "20", "CASH", "", allocation(invoice, "19")))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
		save("/payments", draft(customer, "80.01", "CHECK", "", allocation(invoice, "80.01")))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(containsString("balance")));
		assertEquals(List.of(invoice + ":20.00:active"), history(id));
	}

	@Test
	void manualChangesPreserveAllocationHistory() throws Exception {
		int customer = customer("PaymentTestSam");
		int first = invoice(customer);
		int second = invoice(customer);
		int third = invoice(customer);
		int id = create(customer, draft(customer, "90", "CHECK", "Manual",
				allocation(first, "30"), allocation(second, "60")));
		String url = "/payments/" + id;
		save(url, edit(id, draft(customer, "90", "CHECK", "Manual", allocation(first, "30"), allocation(third, "60"))))
				.andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
		var moved = List.of(first + ":30.00:active", second + ":60.00:reversed", third + ":60.00:active");
		assertEquals(moved, history(id));
		String changed = edit(id, draft(customer, "110", "CHECK", "Manual", allocation(first, "30"), allocation(third, "80")));
		save(url, changed).andExpect(status().isConflict()).andExpect(jsonPath("$.warning").value(containsString("closed payment")));
		assertEquals(moved, history(id));
		save(url, confirm(changed)).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id));
		assertEquals(List.of(first + ":30.00:active", second + ":60.00:reversed", third + ":60.00:reversed",
				third + ":80.00:active"), history(id));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM payments WHERE id = ? AND amount = 110").param(id).query(Integer.class).single());
	}

	@Test
	void allocationOnlyEditInvalidatesOldFormAndConfirmation() throws Exception {
		int customer = customer("PaymentTestStale");
		int first = invoice(customer);
		int second = invoice(customer);
		String original = draft(customer, "50", "CASH", "", allocation(first, "50"));
		int id = create(customer, original);
		String url = "/payments/" + id;
		String stale = edit(id, original.replace("Synthetic payment", "New memo"));
		String changed = edit(id, draft(customer, "75", "CASH", "", allocation(first, "75")));
		save(url, changed).andExpect(status().isConflict()).andExpect(jsonPath("$.warning").isNotEmpty());
		save(url, edit(id, draft(customer, "50", "CASH", "", allocation(second, "50")))).andExpect(status().isOk());
		for (String rejected : List.of(original, stale, confirm(changed))) {
			save(url, rejected).andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.error").isNotEmpty())
					.andExpect(jsonPath("$.warning").doesNotExist());
		}
		assertEquals(List.of(first + ":50.00:reversed", second + ":50.00:active"), history(id));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM payments WHERE id = ? AND amount = 50 AND memo = 'Synthetic payment'")
				.param(id).query(Integer.class).single());
	}

	@Test
	void changingCustomerReversesOldAllocationsAndOnlyPaysNewCustomer() throws Exception {
		int first = customer("Taylor");
		int second = customer("Cameron");
		int original = invoice(first);
		int replacement = invoice(second);
		int id = create(first, draft(first, "100", "ZELLE", "", allocation(original, "100")));
		save("/payments/" + id, edit(id, draft(second, "100", "OTHER", "Transfer", allocation(replacement, "100"))))
				.andExpect(status().isOk());
		assertEquals(List.of(original + ":100.00:reversed", replacement + ":100.00:active"), history(id));
		mvc.perform(get("/customers/{id}", first)).andExpect(content().string(containsString("<dd>$100.00</dd>")));
		mvc.perform(get("/customers/{id}", second)).andExpect(content().string(containsString(">Paid</span>")));
		mvc.perform(get("/payments/{id}", id).param("customer", String.valueOf(second)))
				.andExpect(content().string(containsString("← Cameron")));
		mvc.perform(get("/invoices/{id}", replacement).param("customer", String.valueOf(second)))
				.andExpect(content().string(containsString("← Cameron")));
	}

	@Test
	void voidRestoresCustomerBalance() throws Exception {
		int customer = customer("PaymentTestJordan");
		int invoice = invoice(customer);
		String draft = draft(customer, "35", "CHECK", "VoidTest", allocation(invoice, "35"));
		int id = create(customer, draft);
		mvc.perform(get("/customers/{id}", customer)).andExpect(status().isOk())
				.andExpect(content().string(containsString("<dd>$65.00</dd>")));
		String stale = version(id);
		save("/payments/" + id, edit(id, draft)).andExpect(status().isOk());
		mvc.perform(post("/payments/{id}/void", id).param("updatedAt", stale)).andExpect(status().isPreconditionFailed());
		mvc.perform(post("/payments/{id}/void", id).param("updatedAt", version(id))).andExpect(status().is3xxRedirection());
		assertEquals(1, jdbc.sql("SELECT count(*) FROM payments WHERE id = ? AND voided_at IS NOT NULL")
				.param(id).query(Integer.class).single());
		assertEquals(List.of(invoice + ":35.00:reversed"), history(id));
		mvc.perform(get("/customers/{id}", customer)).andExpect(status().isOk())
				.andExpect(content().string(containsString("<dd>$100.00</dd>")))
				.andExpect(content().string(not(containsString("<dd>$65.00</dd>"))));
		save("/payments/" + id, draft).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
		save("/payments", draft).andExpect(status().isOk()).andExpect(jsonPath("$.id").isNumber());
	}

	@Test
	void duplicateReferenceRequiresConfirmation() throws Exception {
		int customer = customer("PaymentTestRobin");
		int invoice = invoice(customer);
		create(customer, draft(customer, "10", "CHECK", "Check-123", allocation(invoice, "10")));
		String duplicate = draft(customer, "15", "CHECK", " check-123 ", allocation(invoice, "15"));
		save("/payments", duplicate).andExpect(status().isConflict())
				.andExpect(jsonPath("$.warning").value(containsString("reference")));
		assertEquals(1, count(customer));
		save("/payments", confirm(duplicate)).andExpect(status().isOk()).andExpect(jsonPath("$.id").isNumber());
		assertEquals(2, count(customer));
	}

	@Test
	void zelleMethodLabelIsNotAReferenceButSameDateAndAmountStillWarn() throws Exception {
		int customer = customer("PaymentTestDrew");
		int invoice = invoice(customer);
		create(customer, draft(customer, "10", "ZELLE", "Zelle", allocation(invoice, "10")));
		String next = draft(customer, "15", "ZELLE", " zelle ", allocation(invoice, "15"));
		save("/payments", next).andExpect(status().isOk()).andExpect(jsonPath("$.id").isNumber());
		save("/payments", next).andExpect(status().isConflict())
				.andExpect(jsonPath("$.warning").value(containsString("date, amount")))
				.andExpect(jsonPath("$.warning").value(not(containsString("reference"))));
		assertEquals(2, count(customer));
	}

	private int customer(String name) {
		return jdbc.sql("INSERT INTO customers(first_name) VALUES (?) RETURNING id").param(name).query(Integer.class).single();
	}

	private int invoice(int customer) {
		return jdbc.sql("""
				INSERT INTO invoices(customer_id, customer_name, invoice_date, due_date, subtotal, tax_rate, tax_amount)
				SELECT id, first_name, ?, ?, 100, 0.08625, 0 FROM customers WHERE id = ? RETURNING id
				""").params(today, today, customer).query(Integer.class).single();
	}

	private String allocation(int invoice, String amount) {
		return "{\"invoiceId\":%d,\"amount\":%s}".formatted(invoice, amount);
	}

	private String draft(int customer, String amount, String method, String reference, String... allocations) {
		return """
				{"customerId":%d,"amount":%s,"method":"%s","paymentDate":"%s","reference":"%s",
				 "memo":"Synthetic payment","allocations":[%s],"confirmed":false}
				""".formatted(customer, amount, method, today, reference, String.join(",", allocations));
	}

	private String version(int id) {
		return jdbc.sql("SELECT extract(epoch FROM updated_at)::text FROM payments WHERE id = ?")
				.param(id).query(String.class).single();
	}

	private String edit(int id, String draft) throws Exception {
		String version = version(id);
		mvc.perform(get("/payments/{id}", id)).andExpect(content().string(containsString("data-updated-at=\"" + version + "\"")));
		return "{\"updatedAt\":\"" + version + "\"," + draft.substring(1);
	}

	private String confirm(String draft) {
		return draft.replace("\"confirmed\":false", "\"confirmed\":true");
	}

	private ResultActions save(String url, String draft) throws Exception {
		return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(draft));
	}

	private int create(int customer, String draft) throws Exception {
		var result = save("/payments", draft).andExpect(status().isOk());
		int id = jdbc.sql("SELECT id FROM payments WHERE customer_id = ?").param(customer).query(Integer.class).single();
		result.andExpect(jsonPath("$.id").value(id));
		return id;
	}

	private int count(int customer) {
		return jdbc.sql("SELECT count(*) FROM payments WHERE customer_id = ?").param(customer).query(Integer.class).single();
	}

	private List<String> history(int payment) {
		return jdbc.sql("""
				SELECT concat_ws(':', invoice_id, amount, CASE WHEN reversed_at IS NULL THEN 'active' ELSE 'reversed' END)
				FROM payment_allocations WHERE payment_id = ? ORDER BY invoice_id, id
				""").param(payment).query(String.class).list();
	}
}
