package com.islandpridepools.estimate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;

import com.islandpridepools.invoice.InvoiceRange;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class EstimateDirectory {
	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	private static final int PAGE_SIZE = 100;
	private static final List<String> COLUMNS = List.of("id", "date", "customer", "expiration", "amount", "status");
	private static final List<String> STATUSES = List.of("all", "pending", "accepted", "rejected", "expired", "converted");

	public static final String STATUS_SQL = """
			CASE WHEN EXISTS (SELECT 1 FROM invoices i WHERE i.estimate_id = e.id) THEN 'Converted'
			     WHEN e.rejected_at IS NOT NULL THEN 'Rejected'
			     WHEN e.accepted_at IS NOT NULL THEN 'Accepted'
			     WHEN e.expiration_date < :today THEN 'Expired'
			     ELSE 'Pending' END
			""";
	private static final String SUMMARY = """
			SELECT id, estimate_date, customer_name, expiration_date, total, %s AS status
			FROM estimates e WHERE true
			""";
	private final JdbcClient jdbc;

	EstimateDirectory(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	record Entry(int id, LocalDate estimateDate, String customerName, LocalDate expirationDate, BigDecimal total, String status) {}
	record Page(List<Entry> rows, int number, int pages) {}

	@GetMapping("/estimates")
	String directory(@RequestParam(defaultValue = "all") String status, @RequestParam(defaultValue = "") String q,
			@RequestParam(defaultValue = "3m") String date,
			@RequestParam(required = false) LocalDate start, @RequestParam(required = false) LocalDate end,
			@RequestParam(defaultValue = "id") String sort, @RequestParam(defaultValue = "desc") String dir,
			@RequestParam(defaultValue = "1") int page, Model model) {
		LocalDate today = LocalDate.now(NEW_YORK);
		var range = InvoiceRange.resolve(date, today, start, end);
		if (!STATUSES.contains(status)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		model.addAttribute("statuses", STATUSES);
		if (!COLUMNS.contains(sort)) sort = "id";
		boolean descending = dir.equals("desc");
		model.addAttribute("columns", COLUMNS);
		model.addAttribute("sort", sort);
		model.addAttribute("dir", descending ? "desc" : "asc");
		model.addAttribute("status", status);
		model.addAttribute("q", q);
		model.addAttribute("date", date);
		model.addAttribute("start", start);
		model.addAttribute("end", end);
		model.addAttribute("currentYear", today.getYear());
		model.addAttribute("result", find(range, today, status, q, sort, descending, page));
		return "estimates";
	}

	private Page find(InvoiceRange range, LocalDate today, String status, String query, String sort, boolean descending, int page) {
		var params = new HashMap<String, Object>();
		params.put("today", today);
		String source = SUMMARY.formatted(STATUS_SQL);
		if (!query.isBlank()) {
			source += """
					 AND (strpos(e.id::text, :q) > 0
					      OR strpos(lower(concat_ws(' ', customer_name, customer_address, customer_city, customer_state, customer_zip)), lower(:q)) > 0
					      OR customer_id IN (SELECT id FROM customers WHERE strpos(lower(company), lower(:q)) > 0))
					""";
			params.put("q", query.strip());
		}
		if (range.start() != null) {
			source += " AND estimate_date BETWEEN :start AND :end";
			params.put("start", range.start());
			params.put("end", range.end());
		}
		source = " FROM (" + source + ") summaries";
		if (!status.equals("all")) {
			source += " WHERE lower(status) = :status";
			params.put("status", status);
		}
		int count = jdbc.sql("SELECT count(*)" + source).params(params).query(Integer.class).single();
		int pages = Math.max(1, Math.ceilDiv(count, PAGE_SIZE));
		int number = Math.clamp(page, 1, pages);
		String column = switch (sort) {
			case "date" -> "estimate_date";
						case "expiration" -> "expiration_date";
			case "customer" -> "lower(customer_name)";
			case "amount" -> "total";
			case "status" -> "status";
			default -> "id";
		};
		String sql = "SELECT *" + source + " ORDER BY " + column
				+ (descending ? " DESC" : " ASC") + ", id DESC LIMIT :limit OFFSET :offset";
		var rows = jdbc.sql(sql).params(params).param("limit", PAGE_SIZE)
				.param("offset", (number - 1) * PAGE_SIZE).query(Entry.class).list();
		return new Page(rows, number, pages);
	}
}
