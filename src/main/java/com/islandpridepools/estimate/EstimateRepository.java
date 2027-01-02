package com.islandpridepools.estimate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import com.islandpridepools.invoice.InvoiceOptions;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Repository
public class EstimateRepository {
	static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	private final JdbcClient jdbc;

	EstimateRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public record Detail(int id, int customerId, LocalDate invoiceDate, LocalDate dueDate, String notes, String county,
			BigDecimal taxRate, BigDecimal total, boolean delivered, OffsetDateTime acceptedAt, OffsetDateTime rejectedAt, Integer convertedInvoiceId, OffsetDateTime updatedAt) {
		public String status() {
			if (convertedInvoiceId != null) return "converted";
			if (rejectedAt != null) return "rejected";
			if (acceptedAt != null) return "accepted";
			return dueDate.isBefore(LocalDate.now(NEW_YORK)) ? "expired" : "pending";
		}

		public boolean isLocked() {
			return convertedInvoiceId != null || acceptedAt != null || rejectedAt != null;
		}

		public boolean isCustomerLocked() {
			return delivered || isLocked();
		}

		void requireCurrent(String expected) {
			if (!updatedAt.toInstant().toString().equals(expected)) {
				throw new ResponseStatusException(HttpStatus.CONFLICT, "The estimate has changed. Reload it before continuing.");
			}
		}

		void requireEditable() {
			if (convertedInvoiceId != null) throw invalid("Converted estimates cannot be changed.");
			if (isLocked()) throw invalid("Return this estimate to pending first.");
		}
	}

	public Detail detail(int id, boolean lock) {
		// Read the invoice link in a fresh statement after waiting for a concurrent conversion.
		if (lock) jdbc.sql("SELECT id FROM estimates WHERE id = ? FOR UPDATE").param(id).query(Integer.class).optional()
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Estimate not found."));
		return jdbc.sql("""
				SELECT e.id, e.customer_id, e.estimate_date AS invoice_date, e.expiration_date AS due_date,
				       e.notes, e.county, e.tax_rate, e.total, e.delivered_at IS NOT NULL AS delivered,
				       e.accepted_at, e.rejected_at, i.id AS converted_invoice_id, e.updated_at
				FROM estimates e LEFT JOIN invoices i ON i.estimate_id = e.id WHERE e.id = ?
				""").param(id).query(Detail.class).optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Estimate not found."));
	}

	public Detail convertible(int id, boolean lock) {
		var estimate = detail(id, lock);
		if (estimate.convertedInvoiceId() != null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "This estimate has already been converted.");
		}
		if (estimate.rejectedAt() != null) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Return this rejected estimate to pending before converting it.");
		}
		return estimate;
	}

	int nextNumber() {
		return jdbc.sql("SELECT CASE WHEN is_called THEN last_value + 1 ELSE last_value END FROM estimates_id_seq")
				.query(Integer.class).single();
	}

	public record Item(Integer productId, String name, String description, LocalDate serviceDate, BigDecimal quantity,
			BigDecimal unitPrice, BigDecimal lineTotal, boolean taxable) {}

	public List<Item> items(int id) {
		return jdbc.sql("""
				SELECT product_id, name, description, service_date, quantity, unit_price, line_total, taxable
				FROM estimate_items WHERE estimate_id = ? ORDER BY position
				""").param(id).query(Item.class).list();
	}

	public InvoiceOptions.Customer customer(int id) {
		return jdbc.sql("""
				SELECT c.id, e.customer_name AS name, c.company, e.customer_address AS address,
				       e.customer_city AS city, e.customer_state AS state, e.customer_zip AS zip,
				       c.phone, c.email, c.delivery_preference,
				       c.taxable OR EXISTS (SELECT 1 FROM estimate_items i WHERE i.estimate_id = e.id AND i.taxable) AS taxable
				FROM estimates e JOIN customers c ON c.id = e.customer_id WHERE e.id = ?
				""").param(id).query(InvoiceOptions.Customer.class).single();
	}

	@Transactional
	public int act(int id, String action, String updatedAt) {
		var current = detail(id, true);
		current.requireCurrent(updatedAt);
		if (!action.equals("pending") || current.convertedInvoiceId() != null) current.requireEditable();
		switch (action) {
			case "pending" -> jdbc.sql("UPDATE estimates SET accepted_at = NULL, rejected_at = NULL, updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond') WHERE id = ?").param(id).update();
			case "accept" -> jdbc.sql("UPDATE estimates SET accepted_at = now(), updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond') WHERE id = ?").param(id).update();
			case "reject" -> jdbc.sql("UPDATE estimates SET rejected_at = now(), updated_at = greatest(clock_timestamp(), updated_at + interval '1 microsecond') WHERE id = ?").param(id).update();
			case "delete" -> {
				if (current.delivered()) throw invalid("Sent estimates cannot be deleted.");
				jdbc.sql("DELETE FROM estimate_items WHERE estimate_id = ?").param(id).update();
				jdbc.sql("DELETE FROM estimates WHERE id = ?").param(id).update();
			}
			default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		return current.customerId();
	}

	private static ResponseStatusException invalid(String message) {
		return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
	}
}
