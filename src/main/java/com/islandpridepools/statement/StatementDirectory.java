package com.islandpridepools.statement;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import com.islandpridepools.invoice.InvoiceRange;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
class StatementDirectory {
	private static final List<String> COLUMNS = List.of("id", "statement date", "customer", "start date", "end date", "type", "amount due");
	private final StatementRepository statements;

	StatementDirectory(StatementRepository statements) {
		this.statements = statements;
	}

	@GetMapping("/statements")
	String directory(@RequestParam(defaultValue = "all") String type, @RequestParam(defaultValue = "") String q,
			@RequestParam(defaultValue = "3m") String date, @RequestParam(required = false) LocalDate start,
			@RequestParam(required = false) LocalDate end, @RequestParam(defaultValue = "id") String sort,
			@RequestParam(defaultValue = "desc") String dir, @RequestParam(defaultValue = "1") int page, Model model) {
		LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
		var range = InvoiceRange.resolve(date, today, start, end);
		if (!COLUMNS.contains(sort)) sort = "id";
		boolean descending = dir.equals("desc");
		model.addAttribute("columns", COLUMNS);
		model.addAttribute("sort", sort);
		model.addAttribute("dir", descending ? "desc" : "asc");
		model.addAttribute("types", StatementRepository.Type.values());
		model.addAttribute("type", type);
		model.addAttribute("q", q);
		model.addAttribute("date", date);
		model.addAttribute("start", start);
		model.addAttribute("end", end);
		model.addAttribute("currentYear", today.getYear());
		model.addAttribute("result", statements.find(range.start(), range.end(), type, q, sort, descending, page));
		return "statements";
	}
}
