package com.islandpridepools.estimate;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import com.islandpridepools.customer.CustomerForm;
import com.islandpridepools.invoice.InvoiceOptions;
import com.islandpridepools.invoice.SalesTax;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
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
class EstimateController {
	private final EstimateRepository estimates;
	private final InvoiceOptions options;
	private final EstimateCreation creation;

	EstimateController(EstimateRepository estimates, InvoiceOptions options, EstimateCreation creation) {
		this.options = options;
		this.creation = creation;
		this.estimates = estimates;
	}

	@GetMapping("/estimates/new")
	String newEstimate(@RequestParam(required = false) Integer customer,
			@RequestParam(required = false) Integer duplicate, Model model) {
		LocalDate today = LocalDate.now(EstimateRepository.NEW_YORK);
		Integer origin = customer;
		if (duplicate != null) {
			customer = estimates.detail(duplicate, false).customerId();
			model.addAttribute("duplicate", duplicate);
			model.addAttribute("toast", "Estimate duplicated");
			model.addAttribute("items", estimates.items(duplicate));
		}
		model.addAttribute("initial", customer == null ? null : options.customer(customer)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Active customer not found")));
		model.addAttribute("fromCustomer", origin != null && origin.equals(customer));
		model.addAttribute("status", "pending");
		model.addAttribute("number", estimates.nextNumber());
		model.addAttribute("invoiceDate", today);
		model.addAttribute("dueDate", today.plusYears(1));
		return editor(model);
	}

	private String editor(Model model) {
		model.addAttribute("estimate", true);
		model.addAttribute("baseRate", SalesTax.BASE_RATE);
		model.addAttribute("suffolkRate", SalesTax.SUFFOLK_RATE);
		model.addAttribute("rateChange", SalesTax.SUFFOLK_INCREASE);
		model.addAttribute("customers", options.customers("", 1));
		model.addAttribute("products", options.products("", 1, null));
		model.addAttribute("form", CustomerForm.blank());
		model.addAttribute("inline", true);
		return "invoice-create";
	}

	@PostMapping({"/estimates", "/estimates/{id:[0-9]+}"})
	ResponseEntity<?> save(@PathVariable(required = false) Integer id, @RequestBody EstimateCreation.Draft draft,
			HttpServletRequest request, HttpServletResponse response) {
		try {
			int savedId = creation.save(id, draft);
			// The editor navigates after the JSON response, rather than a Spring redirect.
			RequestContextUtils.getOutputFlashMap(request).put("toast", "Estimate saved");
			RequestContextUtils.saveOutputFlashMap("/estimates", request, response);
			return ResponseEntity.ok(Map.of("id", savedId));
		} catch (ResponseStatusException ex) {
			return ResponseEntity.status(ex.getStatusCode()).body(Map.of("error", ex.getReason()));
		}
	}

	@GetMapping("/estimates/{id:[0-9]+}")
	String detail(@PathVariable int id, @RequestParam(required = false) Integer customer, Model model) {
		var detail = estimates.detail(id, false);
		model.addAttribute("existing", detail);
		model.addAttribute("updatedAt", detail.updatedAt().toInstant().toString());
		model.addAttribute("status", detail.status());
		if (detail.isLocked()) model.addAttribute("quotedRate", detail.taxRate());
		model.addAttribute("acceptedAt", detail.acceptedAt());
		model.addAttribute("rejectedAt", detail.rejectedAt());
		model.addAttribute("convertedInvoiceId", detail.convertedInvoiceId());
		var initial = estimates.customer(id);
		model.addAttribute("initial", initial);
		model.addAttribute("fromCustomer", customer != null && customer == initial.id());
		model.addAttribute("payments", List.of());
		model.addAttribute("number", id);
		model.addAttribute("invoiceDate", detail.invoiceDate());
		model.addAttribute("dueDate", detail.dueDate());
		model.addAttribute("items", estimates.items(id));
		return editor(model);
	}

	@PostMapping("/estimates/{id:[0-9]+}/send")
	String send(@PathVariable int id, @RequestParam String method, @RequestParam(required = false) String email,
			@RequestParam(required = false) String to, @RequestParam(required = false) Integer customer, RedirectAttributes redirect) {
		if (!"EMAIL".equals(method)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Only email is supported.");
		String recipient = email != null ? email : to;
		if (recipient == null || recipient.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a recipient email.");
		var detail = estimates.detail(id, false);
		detail.requireEditable();
		redirect.addFlashAttribute("toast", "Would send to " + recipient.strip());
		return detailRedirect(id, customer, detail.customerId());
	}

	@PostMapping("/estimates/{id:[0-9]+}/{action:accept|reject|pending|delete}")
	String action(@PathVariable int id, @PathVariable String action, @RequestParam(required = false) String updatedAt,
			@RequestParam(required = false) Integer customer, RedirectAttributes redirect) {
		int owner = estimates.act(id, action, updatedAt);
		redirect.addFlashAttribute("toast", switch (action) {
			case "accept" -> "Estimate accepted";
			case "reject" -> "Estimate rejected";
			case "pending" -> "Estimate returned to pending";

			default -> "Estimate deleted";
		});
		if (action.equals("delete")) return customer != null && customer == owner ? "redirect:/customers/" + owner : "redirect:/estimates";
		return detailRedirect(id, customer, owner);
	}

	private String detailRedirect(int id, Integer customer, int owner) {
		return "redirect:/estimates/" + id + (customer != null && customer == owner ? "?customer=" + owner : "");
	}
}
