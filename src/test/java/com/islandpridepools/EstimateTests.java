package com.islandpridepools;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.stringContainsInOrder;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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
class EstimateTests {
	@Autowired MockMvc mvc;
	@Autowired JdbcClient jdbc;

	private final LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
	private int customer;
	private int other;
	private int product;

	@BeforeEach
	void fixtures() {
		customer = jdbc.sql("""
				INSERT INTO customers(first_name, company, address, zip)
				VALUES ('Casey', 'Bayside Spa', '10 Example Lane', '11746') RETURNING id
				""").query(Integer.class).single();
		other = jdbc.sql("INSERT INTO customers(first_name) VALUES ('Morgan') RETURNING id").query(Integer.class).single();
		product = jdbc.sql("INSERT INTO products(name, price) VALUES ('Pool opening', 10.01) RETURNING id")
				.query(Integer.class).single();
	}

	private String draft(int owner, LocalDate date, LocalDate expiration) {
		return """
				{"customerId":%d,"invoiceDate":"%s","dueDate":"%s","notes":"Gate code",
				 "lines":[{"productId":%d,"name":"Pool opening","description":"Remove cover",
				           "quantity":1.5,"price":10.01,"taxable":true,"serviceDate":"%s"},
				          {"name":"Travel","quantity":1,"price":5,"taxable":false}]}
				""".formatted(owner, date, expiration, product, today);
	}

	private String draft() {
		return draft(customer, today, today.plusYears(1));
	}

	private ResultActions save(String url, String body) throws Exception {
		return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private String version(int id) {
		return jdbc.sql("SELECT updated_at FROM estimates WHERE id = ?").param(id)
				.query(OffsetDateTime.class).single().toInstant().toString();
	}

	private ResultActions edit(int id, String body) throws Exception {
		return save("/estimates/" + id, "{\"updatedAt\":\"" + version(id) + "\"," + body.substring(1));
	}

	private int create(String body) throws Exception {
		var response = save("/estimates", body).andExpect(status().isOk()).andExpect(jsonPath("$.id").isNumber())
				.andReturn().getResponse();
		return JsonPath.read(response.getContentAsString(), "$.id");
	}

	private ResultActions detail(int id, String state) throws Exception {
		return mvc.perform(get("/estimates/{id}", id)).andExpect(status().isOk()).andExpect(model().attribute("status", state));
	}

	private void action(int id, String action) throws Exception {
		mvc.perform(post("/estimates/{id}/{action}", id, action).param("updatedAt", version(id))).andExpect(status().is3xxRedirection())
				.andExpect(redirectedUrl("/estimates/" + id));
	}

	private String link(int id) {
		return "href=\"/estimates/" + id + "\"";
	}

	@Test
	void createsPendingEstimateWithRoundedLinesAndTaxOnTaxableItemsOnly() throws Exception {
		mvc.perform(get("/estimates/new")).andExpect(status().isOk()).andExpect(model().attribute("estimate", true))
				.andExpect(model().attribute("invoiceDate", today)).andExpect(model().attribute("dueDate", today.plusYears(1)));
		int id = create(draft().replace("Pool opening", "Untrusted name"));
		assertEquals("Casey|10 Example Lane|SUFFOLK|20.02|0.08750|1.31|21.33|Gate code", jdbc.sql("""
				SELECT concat_ws('|', customer_name, customer_address, county, subtotal, tax_rate, tax_amount, total, notes)
				FROM estimates WHERE id = ? AND delivered_at IS NULL AND accepted_at IS NULL AND rejected_at IS NULL
				""").param(id).query(String.class).single());
		assertEquals(List.of("Pool opening|15.02|t", "Travel|5.00|f"), jdbc.sql("""
				SELECT concat_ws('|', name, line_total, taxable) FROM estimate_items WHERE estimate_id = ? ORDER BY position
				""").param(id).query(String.class).list());
		detail(id, "pending").andExpect(content().string(containsString("/invoices/new?estimate=" + id)))
				.andExpect(content().string(containsString(">Gate code</textarea>")));
	}

	@Test
	void validatesDraftsWithoutSavingPartialEstimates() throws Exception {
		for (String body : List.of("{}", draft(customer, today, today.minusDays(1)), draft().replace("1.5,", "0,"), draft().replace("10.01", "-1"),
				draft().replace("10.01", "10.001"), draft().replace("Travel", "  "),
				draft().replace("\"dueDate\":\"" + today.plusYears(1) + "\"", "\"dueDate\":null"))) {
			save("/estimates", body).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").isNotEmpty());
		}
		jdbc.sql("UPDATE customers SET active = false WHERE id = ?").param(customer).update();
		mvc.perform(get("/estimates/new?customer={id}", customer)).andExpect(status().isNotFound());
		save("/estimates", draft()).andExpect(status().isBadRequest());
		assertEquals(0, jdbc.sql("SELECT count(*) FROM estimates WHERE customer_id = ?").param(customer).query(Integer.class).single());
	}

	@Test
	void directoryFiltersSearchesAndSorts() throws Exception {
		int old = create(draft(customer, today.minusYears(1), today.plusDays(1)));
		int current = create(draft());
		int second = create(draft(other, today, today));
		mvc.perform(get("/estimates")).andExpect(status().isOk()).andExpect(content().string(not(containsString(link(old)))))
				.andExpect(content().string(stringContainsInOrder(link(second), link(current))));
		for (String query : List.of("  CASEY ", "example lane", "bayside")) {
			mvc.perform(get("/estimates").param("date", "all").param("q", query).param("dir", "asc"))
					.andExpect(content().string(stringContainsInOrder(link(old), link(current))))
					.andExpect(content().string(not(containsString(link(second)))));
		}
		mvc.perform(get("/estimates").param("date", "custom").param("start", today.toString()).param("end", today.toString())
				.param("sort", "customer").param("dir", "asc"))
				.andExpect(content().string(stringContainsInOrder(link(current), link(second))))
				.andExpect(content().string(not(containsString(link(old)))));
		mvc.perform(get("/estimates?q=unmatched")).andExpect(content().string(containsString("No matching estimates.")));
		mvc.perform(get("/estimates?status=bogus")).andExpect(status().isBadRequest());
	}

	@Test
	void customerHistoryAndNavigationFollowOwnerAndDeletionRemovesLines() throws Exception {
		mvc.perform(get("/estimates/new?customer={id}", customer)).andExpect(model().attribute("fromCustomer", true))
				.andExpect(content().string(containsString("← Casey")));
		int id = create(draft());
		String path = "/estimates/" + id + "?customer=" + customer;
		mvc.perform(post("/estimates/{id}/accept?customer={owner}", id, customer).param("updatedAt", version(id))).andExpect(redirectedUrl(path));
		mvc.perform(get("/customers/{id}", customer)).andExpect(status().isOk())
				.andExpect(content().string(containsString("/estimates/new?customer=" + customer)))
				.andExpect(content().string(containsString(path))).andExpect(content().string(containsString(">Accepted<")));
		mvc.perform(get("/customers/{id}", other)).andExpect(content().string(not(containsString("/estimates/" + id + "?"))));
		mvc.perform(get(path)).andExpect(model().attribute("fromCustomer", true));
		mvc.perform(get("/estimates/{id}?customer={owner}", id, other)).andExpect(model().attribute("fromCustomer", false));
		action(id, "pending");
		mvc.perform(post("/estimates/{id}/delete?customer={owner}", id, customer).param("updatedAt", version(id))).andExpect(redirectedUrl("/customers/" + customer));
		mvc.perform(get(path)).andExpect(status().isNotFound());
		assertEquals(0, jdbc.sql("SELECT count(*) FROM estimate_items WHERE estimate_id = ?").param(id).query(Integer.class).single());
	}

	private void assertLocked(int id) throws Exception {
		edit(id, draft().replace("Gate code", "Changed")).andExpect(status().isBadRequest());
		for (String action : List.of("accept", "reject", "send", "delete")) {
			mvc.perform(post("/estimates/{id}/{action}", id, action).param("updatedAt", version(id)).param("method", "EMAIL").param("email", "casey@example.com"))
					.andExpect(status().isBadRequest());
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"accept", "reject"})
	void decisionsLockUntilReturnedToPending(String decision) throws Exception {
		int id = create(draft());
		action(id, decision);
		assertLocked(id);
		String state = decision + "ed";
		detail(id, state).andExpect(model().attributeExists(state + "At"))
				.andExpect(content().string(not(containsString("id=\"delete-estimate\""))));
		mvc.perform(get("/estimates?status={state}", state)).andExpect(content().string(containsString(link(id))));
		mvc.perform(get("/estimates?status=pending")).andExpect(content().string(not(containsString(link(id)))));
		action(id, "pending");
		detail(id, "pending").andExpect(model().attributeDoesNotExist("acceptedAt", "rejectedAt"));
		edit(id, draft().replace("Gate code", "Changed")).andExpect(status().isOk());
		detail(id, "pending").andExpect(content().string(containsString(">Changed</textarea>")));
	}

	@Test
	void simulatedEmailDoesNotMarkEstimateDelivered() throws Exception {
		int id = create(draft());
		mvc.perform(post("/estimates/{id}/send", id).param("method", "EMAIL").param("email", "casey@example.com"))
				.andExpect(redirectedUrl("/estimates/" + id));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM estimates WHERE id = ? AND delivery_method IS NULL AND delivered_at IS NULL")
				.param(id).query(Integer.class).single());
		mvc.perform(post("/estimates/{id}/delete", id).param("updatedAt", version(id))).andExpect(redirectedUrl("/estimates"));
	}

	@Test
	void deliveryLocksCustomerAndDeletionButNotItems() throws Exception {
		int id = create(draft(other, today, today));
		edit(id, draft()).andExpect(status().isOk());
		mvc.perform(post("/estimates/{id}/send", id).param("method", "SMS")).andExpect(status().isBadRequest());
		jdbc.sql("UPDATE estimates SET delivery_method = 'PAPER', delivered_at = now() WHERE id = ?").param(id).update();
		edit(id, draft(other, today, today)).andExpect(status().isBadRequest());
		mvc.perform(post("/estimates/{id}/delete", id).param("updatedAt", version(id))).andExpect(status().isBadRequest());
		edit(id, draft().replace("Travel", "Mileage")).andExpect(status().isOk());
		assertEquals("PAPER", jdbc.sql("SELECT delivery_method FROM estimates WHERE id = ? AND customer_id = ? AND delivered_at IS NOT NULL")
				.param(id).param(customer).query(String.class).single());
		detail(id, "pending").andExpect(content().string(containsString("value=\"Mileage\"")));
	}

	@Test
	void expirationStartsDayAfterDueDateAndDecisionsTakePrecedence() throws Exception {
		int expired = create(draft(customer, today.minusDays(2), today.minusDays(1)));
		int current = create(draft(customer, today.minusDays(2), today));
		detail(expired, "expired");
		detail(current, "pending");
		mvc.perform(get("/estimates?status=expired")).andExpect(content().string(containsString(link(expired))))
				.andExpect(content().string(not(containsString(link(current)))));
		mvc.perform(get("/customers/{id}", customer)).andExpect(content().string(containsString(">Expired<")));
		action(expired, "accept");
		detail(expired, "accepted");
		action(expired, "pending");
		detail(expired, "expired");
		edit(expired, draft()).andExpect(status().isOk());
		detail(expired, "pending");
	}

	@Test
	void duplicationPrefillsLinesButResetsDatesAndDecisionWithoutWriting() throws Exception {
		int id = create(draft(customer, today.minusDays(2), today));
		action(id, "reject");
		mvc.perform(get("/estimates/new?duplicate={id}", id)).andExpect(status().isOk())
				.andExpect(model().attribute("duplicate", id)).andExpect(model().attribute("status", "pending"))
				.andExpect(model().attribute("invoiceDate", today)).andExpect(model().attribute("dueDate", today.plusYears(1)))
				.andExpect(content().string(containsString("value=\"Casey\"")))
				.andExpect(content().string(stringContainsInOrder("value=\"Pool opening\"", "Remove cover", "value=\"10.01\"", "value=\"Travel\"")));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM estimates WHERE customer_id = ?").param(customer).query(Integer.class).single());
		assertNotEquals(id, create(draft()));
		detail(id, "rejected");
	}

	private void changeCatalog(boolean deactivate) {
		jdbc.sql("UPDATE products SET name = 'Repriced opening', price = 999, active = ? WHERE id = ?")
				.param(!deactivate).param(product).update();
	}

	@Test
	void editsKeepCustomerAndItemSnapshotsEvenAfterDeactivation() throws Exception {
		int id = create(draft());
		jdbc.sql("UPDATE customers SET first_name = 'Renamed', address = 'New address', zip = '11501' WHERE id = ?")
				.param(customer).update();
		changeCatalog(true);
		save("/estimates", draft()).andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Item 1: Select an active product."));
		edit(id, draft().replace("Pool opening", "Repriced opening").replace("Gate code", "Updated"))
				.andExpect(status().isOk());
		assertEquals("Casey|10 Example Lane|11746|SUFFOLK|21.33|Updated", jdbc.sql("""
				SELECT concat_ws('|', customer_name, customer_address, customer_zip, county, total, notes) FROM estimates WHERE id = ?
				""").param(id).query(String.class).single());
		detail(id, "pending").andExpect(content().string(containsString("value=\"Pool opening\"")))
				.andExpect(content().string(containsString("value=\"10.01\"")));
	}

	@Test
	void staleEditsAndActionsCannotReplaceANewerEstimate() throws Exception {
		int id = create(draft());
		String original = version(id);
		detail(id, "pending").andExpect(content().string(containsString("data-updated-at=\"" + original + "\"")));
		edit(id, draft().replace("Gate code", "Updated")).andExpect(status().isOk());
		String stale = "{\"updatedAt\":\"" + original + "\"," + draft().substring(1);
		for (String body : List.of(draft(), stale, "{\"confirmed\":true," + stale.substring(1))) {
			save("/estimates/" + id, body).andExpect(status().isConflict()).andExpect(jsonPath("$.error").isNotEmpty())
					.andExpect(jsonPath("$.warning").doesNotExist());
		}
		for (String action : List.of("accept", "reject", "delete")) {
			mvc.perform(post("/estimates/{id}/{action}", id, action).param("updatedAt", original)).andExpect(status().isConflict());
		}
		String pending = version(id);
		action(id, "accept");
		mvc.perform(post("/estimates/{id}/pending", id).param("updatedAt", pending)).andExpect(status().isConflict());
		detail(id, "accepted").andExpect(content().string(containsString("Updated")));
	}

	private String conversion(int id) {
		String version = version(id);
		String invoice = draft(customer, today, today.plusMonths(1));
		return "{\"estimateId\":" + id + ",\"estimateUpdatedAt\":\"" + version + "\"," + invoice.substring(1);
	}

	private ResultActions convert(int id) throws Exception {
		return save("/invoices", conversion(id));
	}

	@Test
	void staleConversionRequiresFreshPreviewButAllowsInvoiceEdits() throws Exception {
		int id = create(draft());

		String stale = conversion(id);
		String token = JsonPath.read(stale, "$.estimateUpdatedAt");
		mvc.perform(get("/invoices/new?estimate={id}", id)).andExpect(content().string(containsString("data-estimate-updated-at=\"" + token + "\"")));
		edit(id, draft().replace("10.01", "50.00")).andExpect(status().isOk());
		action(id, "accept");
		save("/invoices", stale).andExpect(status().isConflict()).andExpect(jsonPath("$.error").isNotEmpty());
		save("/invoices", "{\"estimateId\":" + id + "," + draft().substring(1)).andExpect(status().isConflict());
		detail(id, "accepted");
		save("/invoices", conversion(id).replace("10.01", "20.00").replace("Gate code", "Edited"))
				.andExpect(status().isOk());
		assertEquals("35.00|Edited", jdbc.sql("SELECT concat_ws('|', subtotal, notes) FROM invoices WHERE estimate_id = ?")
				.param(id).query(String.class).single());
	}

	@Test
	void deletedEstimateReturnsJsonNotFoundForEditAndConversion() throws Exception {
		int id = create(draft());
		String invoice = conversion(id);
		mvc.perform(post("/estimates/{id}/delete", id).param("updatedAt", version(id))).andExpect(redirectedUrl("/estimates"));
		save("/estimates/" + id, draft()).andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("Estimate not found."));
		save("/invoices", invoice).andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("Estimate not found."));
	}

	@Test
	void editorTracksStructuralChangesAndKeepsInvalidAmountUntilCorrected(@TempDir Path temp) throws Exception {
		String chrome = System.getProperty("chrome.binary", "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome");
		Assumptions.assumeTrue(Files.isExecutable(Path.of(chrome)), "Set chrome.binary to run the browser test");
		int id = create(draft());
		String html = detail(id, "pending").andReturn().getResponse().getContentAsString();
		for (String script : List.of("invoice-dates.js", "invoice-picker.js", "invoice.js")) {
			Files.copy(getClass().getResourceAsStream("/static/" + script), temp.resolve(script));
			html = html.replace("src=\"/" + script, "src=\"" + script);
		}
		String checks = """
				<script>
				window.addEventListener('DOMContentLoaded', () => {
				    const rows = document.querySelector('#invoice-lines tbody').rows;
				    const dirty = () => !window.dispatchEvent(new Event('beforeunload', {cancelable:true}));
				    function check(ok, step) {
				        if (!ok) { document.body.textContent = step; throw Error(step); }
				    }
				    check(!dirty(), 'initial state');
				    const first = rows[0], move = first.querySelector('.move');
				    move.dispatchEvent(new KeyboardEvent('keydown', {key:'ArrowDown', bubbles:true}));
				    check(rows[1] === first && dirty(), 'keyboard move');
				    window.removeEventListener('beforeunload', warnBeforeLeaving);
				    move.dispatchEvent(new DragEvent('dragstart', {bubbles:true}));
				    rows[0].dispatchEvent(new DragEvent('drop', {bubbles:true}));
				    check(rows[0] === first && dirty(), 'drag move');
				    window.removeEventListener('beforeunload', warnBeforeLeaving);
				    rows[1].querySelector('.delete-line').click();
				    check(rows.length === 1 && dirty(), 'delete');
				    function edit(selector, value) {
				        const field = first.querySelector(selector);
				        field.focus(); field.value = value;
				        field.dispatchEvent(new Event('input', {bubbles:true}));
				        field.blur();
				        return field;
				    }
				    edit('.quantity', '3');
				    const amount = edit('.amount', '10.00');
				    first.querySelector('.tax').click();
				    check(amount.value === '10.00' && !amount.form.checkValidity(), 'invalid amount lost');
				    edit('.price', '4');
				    check(amount.value === '12.00' && amount.form.checkValidity(), 'rate correction');
				    document.body.textContent = 'passed';
				});
				</script>
				""";
		Path page = Files.writeString(temp.resolve("editor.html"), html.replace("</body>", checks + "</body>"));
		Path output = temp.resolve("result.html");
		var browser = new ProcessBuilder(chrome, "--headless", "--disable-background-networking", "--no-first-run",
				"--user-data-dir=" + temp.resolve("profile"), "--dump-dom", page.toUri().toString())
				.redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
		if (!browser.waitFor(20, TimeUnit.SECONDS)) {
			browser.destroyForcibly();
			throw new AssertionError("Chrome timed out");
		}
		assertEquals(0, browser.exitValue());
		assertEquals("passed", Files.readString(output).split("<body[^>]*>")[1].split("</body>")[0].strip());
	}

	@Test
	void rejectedEstimateConflictsOnPreview() throws Exception {
		int id = create(draft());
		action(id, "reject");
		detail(id, "rejected").andExpect(content().string(not(containsString("id=\"convert-estimate\""))));
		mvc.perform(get("/invoices/new?estimate={id}", id)).andExpect(status().isConflict());
	}

	@Test
	void rejectedEstimateConflictsOnSave() throws Exception {
		int id = create(draft());
		action(id, "reject");
		convert(id).andExpect(status().isConflict());
		assertEquals(0, jdbc.sql("SELECT count(*) FROM invoices WHERE customer_id = ?").param(customer).query(Integer.class).single());
	}

	@Test
	void acceptedEstimateConvertsToLinkedInvoice() throws Exception {
		int id = create(draft());
		action(id, "accept");
		var response = convert(id).andExpect(status().isOk()).andReturn().getResponse();
		int invoice = JsonPath.read(response.getContentAsString(), "$.id");
		detail(id, "converted").andExpect(model().attribute("convertedInvoiceId", invoice));
	}

	@Test
	void conversionLinksPreserveCustomerNavigationInBothDirections() throws Exception {
		int id = create(draft());
		String estimate = "/estimates/" + id + "?customer=" + customer;
		String query = "?estimate=" + id + "&customer=" + customer;
		String htmlQuery = query.replace("&", "&amp;");
		String back = "href=\"" + estimate + "\">← Estimate " + id + "</a>";
		mvc.perform(get(estimate)).andExpect(status().isOk())
				.andExpect(content().string(containsString("href=\"/invoices/new" + htmlQuery + "\"")));
		mvc.perform(get("/invoices/new" + query)).andExpect(status().isOk()).andExpect(content().string(containsString(back)));
		var response = convert(id).andExpect(status().isOk()).andReturn().getResponse();
		int invoice = JsonPath.read(response.getContentAsString(), "$.id");
		mvc.perform(get(estimate)).andExpect(status().isOk())
				.andExpect(content().string(containsString("href=\"/invoices/" + invoice + htmlQuery + "\"")))
				.andExpect(content().string(containsString("href=\"/customers/" + customer + "\">← Casey</a>")));
		mvc.perform(get("/invoices/" + invoice + query)).andExpect(status().isOk()).andExpect(content().string(containsString(back)));
	}

	@Test
	void paymentReturnPreservesTheInvoiceEntryPath() throws Exception {
		int id = create(draft());
		var response = convert(id).andExpect(status().isOk()).andReturn().getResponse();
		int invoice = JsonPath.read(response.getContentAsString(), "$.id");
		for (String origin : List.of("", "estimate=" + id, "customer=" + customer, "estimate=" + id + "&customer=" + customer)) {
			String invoiceUrl = "/invoices/" + invoice + (origin.isEmpty() ? "" : "?" + origin);
			String paymentUrl = "/payments/new?invoice=" + invoice + (origin.isEmpty() ? "" : "&" + origin);
			mvc.perform(get(invoiceUrl)).andExpect(status().isOk())
					.andExpect(content().string(containsString("href=\"" + paymentUrl.replace("&", "&amp;") + "\"")));
			mvc.perform(get(paymentUrl)).andExpect(status().isOk())
					.andExpect(model().attribute("backUrl", invoiceUrl));
		}
	}

	@Test
	void voidingInvoiceKeepsPendingEstimateConvertedWithoutInventingAcceptance() throws Exception {
		int id = create(draft());
		var response = convert(id).andExpect(status().isOk()).andReturn().getResponse();
		int invoice = JsonPath.read(response.getContentAsString(), "$.id");
		detail(id, "converted").andExpect(model().attribute("convertedInvoiceId", invoice))
				.andExpect(model().attributeDoesNotExist("acceptedAt"));
		String invoiceVersion = jdbc.sql("SELECT updated_at FROM invoices WHERE id = ?").param(invoice)
				.query(OffsetDateTime.class).single().toInstant().toString();
		mvc.perform(post("/invoices/{id}/void", invoice).param("updatedAt", invoiceVersion)).andExpect(status().is3xxRedirection());
		assertEquals(1, jdbc.sql("""
				SELECT count(*) FROM invoices i JOIN estimates e ON e.id = i.estimate_id
				WHERE i.id = ? AND e.id = ? AND i.voided_at IS NOT NULL AND e.accepted_at IS NULL
				""").param(invoice).param(id).query(Integer.class).single());
		detail(id, "converted").andExpect(model().attribute("convertedInvoiceId", invoice));
		mvc.perform(get("/estimates?status=converted")).andExpect(content().string(containsString(link(id))));
		convert(id).andExpect(status().isConflict());
	}

	private int linkedInvoice(int id) throws Exception {
		var response = save("/invoices", draft()).andExpect(status().isOk()).andReturn().getResponse();
		int invoice = JsonPath.read(response.getContentAsString(), "$.id");
		jdbc.sql("UPDATE invoices SET estimate_id = ? WHERE id = ?").param(id).param(invoice).update();
		return invoice;
	}

	@Test
	void convertedEstimateIsPermanentlyLocked() throws Exception {
		int id = create(draft());
		int invoice = linkedInvoice(id);
		detail(id, "converted").andExpect(model().attribute("convertedInvoiceId", invoice))
				.andExpect(content().string(containsString("/invoices/" + invoice + "?estimate=" + id)));
		mvc.perform(get("/estimates?status=converted")).andExpect(content().string(containsString(link(id))));
		mvc.perform(get("/customers/{id}", customer)).andExpect(content().string(containsString(">Converted<")));
		assertLocked(id);
		mvc.perform(post("/estimates/{id}/pending", id).param("updatedAt", version(id))).andExpect(status().isBadRequest());
	}

	@Test
	void convertedEstimateConflictsOnPreview() throws Exception {
		int id = create(draft());
		linkedInvoice(id);
		mvc.perform(get("/invoices/new?estimate={id}", id)).andExpect(status().isConflict());
	}

	@Test
	void convertedEstimateConflictsOnSave() throws Exception {
		int id = create(draft());
		linkedInvoice(id);
		convert(id).andExpect(status().isConflict());
		assertEquals(1, jdbc.sql("SELECT count(*) FROM invoices WHERE customer_id = ?").param(customer).query(Integer.class).single());
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void conversionPreviewUsesQuotedLinesDespiteCatalogChanges(boolean deactivate) throws Exception {
		int id = create(draft());
		changeCatalog(deactivate);
		mvc.perform(get("/invoices/new?estimate={id}", id)).andExpect(status().isOk())
				.andExpect(content().string(containsString("data-conversion=\"" + id + "\"")))
				.andExpect(content().string(stringContainsInOrder("value=\"Pool opening\"", "Remove cover", "value=\"10.01\"", "value=\"Travel\"")));
		detail(id, "pending");
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	void conversionPreservesQuotedLinesDespiteCatalogChanges(boolean deactivate) throws Exception {
		int id = create(draft());
		changeCatalog(deactivate);
		convert(id).andExpect(status().isOk());
		assertEquals("Casey|20.02|1.31|21.33", jdbc.sql("""
				SELECT concat_ws('|', customer_name, subtotal, tax_amount, total) FROM invoices WHERE estimate_id = ? AND customer_id = ?
				""").param(id).param(customer).query(String.class).single());
		String fields = "position, product_id, name, description, service_date, quantity, unit_price, line_total, taxable";
		var quoted = jdbc.sql("SELECT " + fields + " FROM estimate_items WHERE estimate_id = ? ORDER BY position").param(id).query().listOfRows();
		assertEquals(2, quoted.size());
		assertEquals("Pool opening", quoted.getFirst().get("name"));
		assertEquals(quoted, jdbc.sql("SELECT " + fields + " FROM invoice_items WHERE invoice_id = (SELECT id FROM invoices WHERE estimate_id = ?) ORDER BY position")
				.param(id).query().listOfRows());
	}
}
