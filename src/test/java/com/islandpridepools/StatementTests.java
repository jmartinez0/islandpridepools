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
import java.util.List;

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
class StatementTests {
	@Autowired MockMvc mvc;
	@Autowired JdbcClient jdbc;
	private static final LocalDate END = LocalDate.of(2025, 6, 30);
	private static final LocalDate START = END.minusDays(120);
	private static final LocalDate DATE = END.plusDays(10);

	@Test
	void previewAndDirectory() throws Exception {
		int customer = customer("StatementTestCasey");
		invoice(customer, START, END, 125);
		mvc.perform(get("/statements/new").param("customer", String.valueOf(customer)))
				.andExpect(status().isOk()).andExpect(content().string(containsString("StatementTestCasey")));
		mvc.perform(get("/statements/preview").param("customerId", String.valueOf(customer))
				.param("statementDate", DATE.toString()).param("type", "BALANCE_FORWARD")
				.param("startDate", START.toString()).param("endDate", END.toString()))
				.andExpect(status().isOk()).andExpect(content().string(containsString("125.00")));
		assertEquals(0, count(customer));
		int id = create(customer, "BALANCE_FORWARD");
		for (var page : List.of(get("/statements").param("date", "all"), get("/customers/{id}", customer).param("tab", "statements"))) {
			mvc.perform(page).andExpect(status().isOk()).andExpect(content().string(containsString("/statements/" + id)));
		}
	}

	@Test
	void balanceForwardSeparatesOpeningBalanceFromInclusiveActivity() throws Exception {
		int customer = customer("StatementTestSam");
		int old = invoice(customer, START.minusDays(5), START, 100);
		payment(customer, old, START.minusDays(1), 25);
		int first = invoice(customer, START, END, 60);
		int payment = payment(customer, old, END, 15);
		invoice(customer, END.plusDays(1), DATE, 300);
		invoice(customer("StatementTestOther"), START, END, 500);
		int id = create(customer, "BALANCE_FORWARD");
		assertEquals(1, jdbc.sql("""
				SELECT count(*) FROM statements WHERE id = ? AND start_date = ? AND end_date = ?
				AND statement_date = ? AND balance_forward = 75 AND amount_due = 120
				""").params(id, START, END, DATE).query(Integer.class).single());
		assertEquals(List.of(new Item(first, null, START), new Item(null, payment, END)), items(id));
		assertEquals(2, jdbc.sql("""
				SELECT count(*) FROM statement_items WHERE statement_id = ?
				AND ((invoice_id = ? AND amount = 60 AND due_date = ?) OR (payment_id = ? AND amount = -15))
				""").params(id, first, END, payment).query(Integer.class).single());
	}

	@Test
	void splitPaymentAppearsOnceForOnlyTheInvoicesInScope() throws Exception {
		int customer = customer("Split payment");
		int first = invoice(customer, START, END, 100);
		int second = invoice(customer, START, END, 50);
		int later = invoice(customer, END.plusDays(1), DATE, 80);
		int payment = payment(customer, first, END, 30);
		jdbc.sql("UPDATE payments SET amount = 90 WHERE id = ?").param(payment).update();
		jdbc.sql("INSERT INTO payment_allocations(payment_id, invoice_id, amount) VALUES (?, ?, 40), (?, ?, 20)")
				.params(payment, second, payment, later).update();
		int id = create(customer, "BALANCE_FORWARD");
		assertEquals(80, amountDue(id));
		assertEquals(-70, jdbc.sql("SELECT amount FROM statement_items WHERE statement_id = ? AND payment_id = ?")
				.params(id, payment).query(Integer.class).single());
	}

	@Test
	void openItemsIncludeOlderOutstandingInvoicesButNotSettledOnes() throws Exception {
		int customer = customer("StatementTestTaylor");
		int old = invoice(customer, START.minusDays(5), START, 100);
		payment(customer, old, START, 30);
		int paid = invoice(customer, START, END, 40);
		payment(customer, paid, END, 40);
		int id = create(customer, "OPEN_ITEM");
		assertEquals(List.of(new Item(old, null, START.minusDays(5))), items(id));
		assertEquals(1, jdbc.sql("SELECT count(*) FROM statements WHERE id = ? AND start_date IS NULL AND amount_due = 70")
				.param(id).query(Integer.class).single());
	}

	@Test
	void transactionsIncludeFullyPaidInvoicesAndReceiptsThroughCutoff() throws Exception {
		int customer = customer("StatementTestMorgan");
		invoice(customer, START.minusDays(1), START, 80);
		int paid = invoice(customer, START, START, 100);
		payment(customer, paid, START, 60);
		payment(customer, paid, END, 40);
		int partial = invoice(customer, END, END, 70);
		payment(customer, partial, END, 20);
		payment(customer, partial, END.plusDays(1), 50);
		invoice(customer, END.plusDays(1), DATE, 200);
		int id = create(customer, "TRANSACTION");
		assertEquals(List.of(new Item(paid, null, START), new Item(partial, null, END)), items(id));
		assertEquals(2, jdbc.sql("""
				SELECT count(*) FROM statement_items WHERE statement_id = ?
				AND ((invoice_id = ? AND amount = 100 AND amount_received = 100)
				OR (invoice_id = ? AND amount = 70 AND amount_received = 20))
				""").params(id, paid, partial).query(Integer.class).single());
	}

	@ParameterizedTest
	@ValueSource(strings = {"BALANCE_FORWARD", "OPEN_ITEM", "TRANSACTION"})
	void agingUsesDueDatesAndPaymentsAsOfEndDate(String type) throws Exception {
		int customer = customer("StatementTestJordan");
		invoice(customer, START, END, 10);
		invoice(customer, START, END.minusDays(30), 20);
		invoice(customer, START, END.minusDays(31), 30);
		invoice(customer, START, END.minusDays(90), 40);
		int oldest = invoice(customer, START, END.minusDays(91), 75);
		payment(customer, oldest, END, 25);
		payment(customer, oldest, END.plusDays(1), 50);
		int id = create(customer, type);
		assertEquals(1, jdbc.sql("""
				SELECT count(*) FROM statements WHERE id = ? AND statement_type = ? AND current_due = 10
				AND overdue_1_30 = 20 AND overdue_31_60 = 30 AND overdue_61_90 = 40 AND overdue_91_plus = 50
				AND amount_due = 150
				""").params(id, type).query(Integer.class).single());
	}

	@Test
	void reopeningAndSavingPreserveSnapshotUntilRangeChanges() throws Exception {
		int customer = customer("StatementTestRiley");
		int first = invoice(customer, START, END, 125);
		int id = create(customer, "BALANCE_FORWARD");
		String url = "/statements/" + id;
		int second = invoice(customer, END, END, 50);
		mvc.perform(get(url)).andExpect(status().isOk())
				.andExpect(content().string(containsString("125.00")))
				.andExpect(content().string(not(containsString("175.00"))));
		assertEquals(125, amountDue(id));
		var original = List.of(new Item(first, null, START));
		assertEquals(original, items(id));
		save(url, edit(version(id), draft(customer, "BALANCE_FORWARD", START, false))).andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(id));
		assertEquals(original, items(id));
		assertEquals(125, amountDue(id));
		save(url, edit(version(id), draft(customer, "BALANCE_FORWARD", START.minusDays(1), false))).andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(id));
		assertEquals(List.of(new Item(first, null, START), new Item(second, null, END)), items(id));
		assertEquals(175, amountDue(id));
	}

	@Test
	void bothSavePathsInvalidateOldEditsAndDeletes() throws Exception {
		int customer = customer("StatementTestStale");
		int first = invoice(customer, START, END, 100);
		int id = create(customer, "BALANCE_FORWARD");
		String url = "/statements/" + id;
		String original = version(id);
		mvc.perform(get(url)).andExpect(status().isOk())
				.andExpect(content().string(containsString("data-updated-at=\"" + original + "\"")))
				.andExpect(content().string(containsString("name=\"updatedAt\" value=\"" + original + "\"")));
		String unchanged = draft(customer, "BALANCE_FORWARD", START, false);
		String changed = draft(customer, "BALANCE_FORWARD", START.minusDays(1), false);
		int second = invoice(customer, END, END, 50);
		save(url, edit(original, unchanged)).andExpect(status().isOk());
		String next = version(id);
		for (String rejected : List.of(changed, edit(original, changed))) {
			save(url, rejected).andExpect(status().isPreconditionFailed()).andExpect(jsonPath("$.error").isNotEmpty());
		}
		assertEquals(List.of(new Item(first, null, START)), items(id));
		save(url, edit(next, changed)).andExpect(status().isOk());
		String latest = version(id);
		save(url, edit(next, changed)).andExpect(status().isPreconditionFailed());
		mvc.perform(post(url + "/delete")).andExpect(status().isPreconditionFailed());
		mvc.perform(post(url + "/delete").param("updatedAt", next)).andExpect(status().isPreconditionFailed());
		assertEquals(latest, version(id));
		assertEquals(150, amountDue(id));
		assertEquals(List.of(new Item(first, null, START), new Item(second, null, END)), items(id));
	}

	@Test
	void rejectsOversizedOpeningEvenWhenClosingBalanceFits() throws Exception {
		int customer = customer("StatementOverflow");
		int first = invoice(customer, START.minusDays(1), START, 6_000_000_000L);
		invoice(customer, START.minusDays(1), START, 6_000_000_000L);
		payment(customer, first, START, 3_000_000_000L);
		save("/statements", draft(customer, "BALANCE_FORWARD", START, false))
				.andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value(containsString("Balance forward")));
		assertEquals(0, count(customer));
	}

	@Test
	void invalidRangesDoNotCreateStatements() throws Exception {
		int customer = customer("StatementTestAlex");
		invoice(customer, START, END, 100);
		for (String type : List.of("BALANCE_FORWARD", "TRANSACTION")) {
			save("/statements", draft(customer, type, END.plusDays(1), false)).andExpect(status().isBadRequest());
		}
		assertEquals(0, count(customer));
	}

	@Test
	void simulatedSendLeavesDeletableDraft() throws Exception {
		int customer = customer("StatementTestCameron");
		invoice(customer, START, END, 100);
		int id = create(customer, "BALANCE_FORWARD");
		save("/statements/" + id, edit(version(id), draft(customer, "BALANCE_FORWARD", START, true))).andExpect(status().isOk());
		assertEquals(1, jdbc.sql("SELECT count(*) FROM statements WHERE id = ? AND delivered_at IS NULL AND delivery_method IS NULL")
				.param(id).query(Integer.class).single());
		assertEquals(1, items(id).size());
		mvc.perform(post("/statements/{id}/delete", id).param("updatedAt", version(id))).andExpect(status().is3xxRedirection());
		assertEquals(0, count(customer));
		assertEquals(List.of(), items(id));
	}

	@Test
	void deliveredStatementsCannotBeUpdatedOrDeleted() throws Exception {
		int customer = customer("StatementTestQuinn");
		invoice(customer, START, END, 100);
		int id = create(customer, "BALANCE_FORWARD");
		jdbc.sql("UPDATE statements SET delivered_at = now(), delivery_method = 'PAPER' WHERE id = ?").param(id).update();
		invoice(customer, END, END, 50);
		save("/statements/" + id, draft(customer, "BALANCE_FORWARD", START.minusDays(1), false)).andExpect(status().isConflict());
		mvc.perform(post("/statements/{id}/delete", id)).andExpect(status().isConflict());
		assertEquals(100, amountDue(id));
		assertEquals(1, items(id).size());
	}

	private int customer(String name) {
		return jdbc.sql("INSERT INTO customers(first_name) VALUES (?) RETURNING id").param(name).query(Integer.class).single();
	}

	private int invoice(int customer, LocalDate date, LocalDate due, long amount) {
		return jdbc.sql("""
				INSERT INTO invoices(customer_id, customer_name, invoice_date, due_date, subtotal, tax_rate, tax_amount)
				SELECT id, first_name, ?, ?, ?, 0.08625, 0 FROM customers WHERE id = ? RETURNING id
				""").params(date, due, amount, customer).query(Integer.class).single();
	}

	private int payment(int customer, int invoice, LocalDate date, long amount) {
		int id = jdbc.sql("INSERT INTO payments(customer_id, amount, method, payment_date) VALUES (?, ?, 'CASH', ?) RETURNING id")
				.params(customer, amount, date).query(Integer.class).single();
		jdbc.sql("INSERT INTO payment_allocations(payment_id, invoice_id, amount) VALUES (?, ?, ?)")
				.params(id, invoice, amount).update();
		return id;
	}

	private String draft(int customer, String type, LocalDate start, boolean send) {
		return """
				{"customerId":%d,"statementDate":"%s","type":"%s","startDate":%s,"endDate":"%s",
				 "send":%s,"email":"statement@example.com","originCustomer":null}
				""".formatted(customer, DATE, type, start == null ? "null" : "\"" + start + "\"", END, send);
	}

	private String version(int id) {
		return jdbc.sql("SELECT extract(epoch FROM updated_at)::text FROM statements WHERE id = ?")
				.param(id).query(String.class).single();
	}

	private String edit(String version, String draft) {
		return "{\"updatedAt\":\"" + version + "\"," + draft.substring(1);
	}

	private ResultActions save(String url, String draft) throws Exception {
		return mvc.perform(post(url).contentType(MediaType.APPLICATION_JSON).content(draft));
	}

	private int create(int customer, String type) throws Exception {
		LocalDate start = type.equals("OPEN_ITEM") ? null : START;
		var result = save("/statements", draft(customer, type, start, false)).andExpect(status().isOk());
		int id = jdbc.sql("SELECT id FROM statements WHERE customer_id = ?").param(customer).query(Integer.class).single();
		result.andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.url").isNotEmpty());
		return id;
	}

	private int count(int customer) {
		return jdbc.sql("SELECT count(*) FROM statements WHERE customer_id = ?").param(customer).query(Integer.class).single();
	}

	private int amountDue(int id) {
		return jdbc.sql("SELECT amount_due FROM statements WHERE id = ?").param(id).query(Integer.class).single();
	}

	private record Item(Integer invoice, Integer payment, LocalDate date) {}

	private List<Item> items(int id) {
		return jdbc.sql("""
				SELECT invoice_id, payment_id, transaction_date FROM statement_items WHERE statement_id = ? ORDER BY position
				""").param(id).query((rs, row) -> new Item(rs.getObject(1, Integer.class), rs.getObject(2, Integer.class),
						rs.getObject(3, LocalDate.class))).list();
	}
}
