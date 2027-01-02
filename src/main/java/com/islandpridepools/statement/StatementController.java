package com.islandpridepools.statement;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import com.islandpridepools.invoice.InvoiceOptions;
import com.islandpridepools.statement.StatementService.Draft;
import com.islandpridepools.statement.StatementService.Snapshot;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.RequestContextUtils;

@Controller
class StatementController {
	private final StatementService statements;
	private final InvoiceOptions options;

	StatementController(StatementService statements, InvoiceOptions options) {
		this.statements = statements;
		this.options = options;
	}

	@GetMapping({"/statements/new", "/statements/{id:[0-9]+}"})
	String editor(@PathVariable(required = false) Integer id, @RequestParam(required = false) Integer customer, Model model) {
		LocalDate today = LocalDate.now(ZoneId.of("America/New_York"));
		LocalDate end = today.withDayOfMonth(1);
		LocalDate start = end.minusMonths(1);
		Snapshot snapshot = null;
		if (id != null) snapshot = statements.load(id);
		else if (customer != null) {
			snapshot = statements.preview(null, new Draft(customer, today, "BALANCE_FORWARD", start, end, false, null, null, null));
		}
		var header = snapshot == null ? null : snapshot.header();
		var contact = header == null ? null : options.accountCustomer(header.customerId()).orElseThrow();
		boolean fromCustomer = customer != null && contact != null && customer == contact.id();
		model.addAttribute("backUrl", fromCustomer ? "/customers/" + customer + (id == null ? "" : "?tab=statements") : "/statements");
		model.addAttribute("backLabel", fromCustomer ? contact.name() : "Statements");
		model.addAttribute("id", id);
		model.addAttribute("number", id == null ? statements.nextNumber() : id);
		model.addAttribute("snapshot", snapshot);
		model.addAttribute("locked", snapshot != null && snapshot.locked());
		model.addAttribute("customerId", header == null ? null : header.customerId());
		model.addAttribute("customerName", header == null ? null : header.customerName());
		model.addAttribute("email", contact == null ? null : contact.email());
		model.addAttribute("customers", options.customers("", 1));
		model.addAttribute("type", header == null ? "BALANCE_FORWARD" : header.type());
		model.addAttribute("statementDate", snapshot == null ? today : snapshot.statementDate());
		model.addAttribute("startDate", header == null || header.startDate() == null ? start : header.startDate());
		model.addAttribute("endDate", header == null ? end : header.endDate());
		return "statement";
	}

	@GetMapping("/statements/preview")
	Object preview(@RequestParam(required = false) Integer id, @RequestParam int customerId,
			@RequestParam LocalDate statementDate, @RequestParam String type, @RequestParam(required = false) LocalDate startDate,
			@RequestParam LocalDate endDate, Model model) {
		try {
			var draft = new Draft(customerId, statementDate, type, startDate, endDate, false, null, null, null);
			model.addAttribute("snapshot", statements.preview(id, draft));
			model.addAttribute("number", id == null ? statements.nextNumber() : id);
			return "statement-paper :: paper";
		} catch (ResponseStatusException ex) {
			return ResponseEntity.status(ex.getStatusCode()).body(Map.of("error", ex.getReason()));
		}
	}

	@PostMapping({"/statements", "/statements/{id:[0-9]+}"})
	ResponseEntity<?> save(@PathVariable(required = false) Integer id, @RequestBody Draft draft,
			HttpServletRequest request, HttpServletResponse response) {
		try {
			int saved = statements.save(id, draft);
			String url = directory(draft.originCustomer());
			String toast = "Statement saved";
			if (draft.send()) {
				url = "/statements/" + saved + (draft.originCustomer() == null ? "" : "?customer=" + draft.originCustomer());
				toast = "Would send to " + draft.email();
			}
			RequestContextUtils.getOutputFlashMap(request).put("toast", toast);
			RequestContextUtils.saveOutputFlashMap(url, request, response);
			return ResponseEntity.ok(Map.of("id", saved, "url", url));
		} catch (ResponseStatusException ex) {
			return ResponseEntity.status(ex.getStatusCode()).body(Map.of("error", ex.getReason()));
		}
	}

	@PostMapping("/statements/{id:[0-9]+}/delete")
	String delete(@PathVariable int id, @RequestParam(required = false) Integer originCustomer,
			@RequestParam(required = false) String updatedAt, RedirectAttributes redirect) {
		statements.delete(id, updatedAt);
		redirect.addFlashAttribute("toast", "Statement deleted");
		return "redirect:" + directory(originCustomer);
	}

	private static String directory(Integer customer) {
		return customer == null ? "/statements" : "/customers/" + customer + "?tab=statements";
	}
}
