package com.islandpridepools.invoice;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import com.islandpridepools.estimate.EstimateRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class InvoiceCreation {
	private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999.99");
	private final JdbcClient jdbc;
	private final InvoiceOptions options;

	private final InvoiceRepository invoices;

	private final EstimateRepository estimates;

	InvoiceCreation(JdbcClient jdbc, InvoiceOptions options, InvoiceRepository invoices, EstimateRepository estimates) {
		this.estimates = estimates;
		this.invoices = invoices;
		this.options = options;
		this.jdbc = jdbc;
	}

	record Draft(Integer customerId, LocalDate invoiceDate, LocalDate dueDate, String notes, List<Line> lines, Boolean confirmed, Integer estimateId, String estimateUpdatedAt, String updatedAt) {}

	static class BalanceWarning extends ResponseStatusException {
		BalanceWarning(String message) {
			super(HttpStatus.CONFLICT, message);
		}
	}
	record Line(Integer productId, String name, String description, LocalDate serviceDate,
			BigDecimal quantity, BigDecimal price, boolean taxable) {}

	@Transactional
	public int save(Integer invoiceId, Draft draft) {
		if (draft == null || draft.customerId() == null) throw invalid("Select a customer.");
		if (draft.invoiceDate() == null) throw invalid("Enter an invoice date.");
		if (draft.dueDate() == null) throw invalid("Enter a due date.");
		if (draft.lines() == null || draft.lines().isEmpty()) throw invalid("Add at least one invoice item.");

		var existing = invoiceId == null ? null : invoices.detail(invoiceId, true);
		if (existing != null) existing.requireCurrent(draft.updatedAt());
		if (existing != null && existing.voided()) throw invalid("A voided invoice cannot be edited.");
		if (existing != null && draft.estimateId() != null) throw invalid("Only new invoices can convert an estimate.");
		var quote = draft.estimateId() == null ? null : estimates.convertible(draft.estimateId(), true);
		if (quote != null && !quote.updatedAt().toInstant().toString().equals(draft.estimateUpdatedAt())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "The estimate has changed. Reopen it and restart conversion.");
		}
		if (quote != null && quote.customerId() != draft.customerId()) throw invalid("Use the estimate customer.");
		var original = existing == null ? null : invoices.customer(invoiceId);
		if (quote != null) original = estimates.customer(quote.id());
		boolean sameCustomer = original != null && original.id() == draft.customerId();
		if (!sameCustomer && existing != null && existing.isCustomerLocked()) {
			throw invalid("The customer cannot be changed after delivery or payment.");
		}
		var customer = sameCustomer ? original : options.customer(draft.customerId())
				.orElseThrow(() -> invalid("Select an active customer."));
		String county = quote != null ? quote.county() : sameCustomer ? existing.county() : customer.getCounty();
		BigDecimal rate = SalesTax.rate(county, draft.invoiceDate());
		if (quote != null) rate = quote.taxRate();
		if (existing != null && existing.estimateId() != null) rate = existing.taxRate();
		BigDecimal subtotal = BigDecimal.ZERO;
		BigDecimal taxableSubtotal = BigDecimal.ZERO;
		var products = new HashMap<Integer, String>();
		if (quote != null) {
			for (var item : estimates.items(quote.id())) {
				if (item.productId() != null) products.put(item.productId(), item.name());
			}
		}
		if (existing != null) {
			for (var item : invoices.items(invoiceId)) {
				if (item.productId() != null) products.put(item.productId(), item.name());
			}
		}
		var items = new ArrayList<Line>();
		for (Line line : draft.lines()) {
			String prefix = "Item " + (items.size() + 1) + ": ";
			if (line == null) throw invalid(prefix + "Missing item details.");
			String name = line.name();
			if (line.productId() != null) {
				name = products.computeIfAbsent(line.productId(), id -> jdbc.sql(
						"SELECT name FROM products WHERE id = :id AND active")
						.param("id", id).query(String.class).optional()
						.orElseThrow(() -> invalid(prefix + "Select an active product.")));
			} else if (name == null || name.isBlank()) {
				throw invalid(prefix + "Enter a custom item name.");
			} else {
				name = name.strip();
			}
			if (line.quantity() == null || line.quantity().signum() <= 0) {
				throw invalid(prefix + "Quantity must be positive.");
			}
			if (line.price() == null || line.price().signum() < 0) {
				throw invalid(prefix + "Price must be zero or greater.");
			}
			BigDecimal quantity = amount(line.quantity(), prefix + "Quantity");
			BigDecimal price = amount(line.price(), prefix + "Price");
			boolean taxable = customer.taxable() && line.taxable();
			// Match the generated invoice_items.line_total before summing.
			BigDecimal total = quantity.multiply(price).setScale(2, RoundingMode.HALF_UP);
			subtotal = subtotal.add(total);
			if (taxable) taxableSubtotal = taxableSubtotal.add(total);
			items.add(new Line(line.productId(), name, line.description(), line.serviceDate(), quantity, price, taxable));
		}
		BigDecimal tax = taxableSubtotal.multiply(rate).setScale(2, RoundingMode.HALF_UP);
		if (subtotal.add(tax).compareTo(MAX_AMOUNT) > 0) throw invalid("Invoice total exceeds " + MAX_AMOUNT + ".");

		if (existing != null && existing.applied().signum() > 0) {
			BigDecimal total = subtotal.add(tax);
			String message = "This invoice has $" + existing.applied() + " in applied payments. ";
			if (total.compareTo(existing.applied()) < 0) {
				throw invalid(message + "Adjust the payments before reducing the invoice total to $" + total + ".");
			}
			if (total.compareTo(existing.total()) != 0 && !Boolean.TRUE.equals(draft.confirmed())) {
				throw new BalanceWarning(message + "Changing the total from $" + existing.total()
						+ " to $" + total + " will change the balance due from $" + existing.getBalance() + " to $"
						+ total.subtract(existing.applied()) + ". Payments will not change. Continue?");
			}
		}

		String sql = existing == null ? """
				INSERT INTO invoices (customer_id, customer_name, customer_address, customer_city,
				    customer_state, customer_zip, county, invoice_date, due_date, subtotal, tax_rate, tax_amount, notes, estimate_id)
				VALUES (:customerId, :name, :address, :city, :state, :zip, :county, :invoiceDate, :dueDate,
				    :subtotal, :rate, :tax, :notes, :estimateId)
				RETURNING id
				""" : """
				UPDATE invoices SET customer_id = :customerId, customer_name = :name, customer_address = :address,
				    customer_city = :city, customer_state = :state, customer_zip = :zip, county = :county,
				    invoice_date = :invoiceDate, due_date = :dueDate, subtotal = :subtotal, tax_rate = :rate,
				    tax_amount = :tax, notes = :notes, updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond')
				WHERE id = :id RETURNING id
				""";
		int id = jdbc.sql(sql).param("estimateId", draft.estimateId()).param("id", invoiceId).param("customerId", draft.customerId()).param("name", customer.name())
				.param("address", customer.address()).param("city", customer.city())
				.param("state", customer.state()).param("zip", customer.zip()).param("county", county)
				.param("invoiceDate", draft.invoiceDate()).param("dueDate", draft.dueDate())
				.param("subtotal", subtotal).param("rate", rate).param("tax", tax).param("notes", draft.notes())
				.query(Integer.class).single();
		if (existing != null) {
			jdbc.sql("DELETE FROM invoice_items WHERE invoice_id = :id").param("id", id).update();
		}
		int position = 1;
		for (Line item : items) {
			jdbc.sql("""
					INSERT INTO invoice_items (invoice_id, product_id, position, name, description, service_date,
					    quantity, unit_price, taxable)
					VALUES (:invoiceId, :productId, :position, :name, :description, :serviceDate,
					    :quantity, :price, :taxable)
					""").param("invoiceId", id).param("position", position++).param("productId", item.productId())
						.param("name", item.name()).param("description", item.description())
						.param("serviceDate", item.serviceDate()).param("quantity", item.quantity())
						.param("price", item.price()).param("taxable", item.taxable()).update();
		}
		return id;
	}

	private static BigDecimal amount(BigDecimal value, String field) {
		if (value.scale() > 2) throw invalid(field + " must have at most two decimal places.");
		if (value.compareTo(MAX_AMOUNT) > 0) throw invalid(field + " exceeds " + MAX_AMOUNT + ".");
		return value.setScale(2);
	}

	private static ResponseStatusException invalid(String reason) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
	}
}
