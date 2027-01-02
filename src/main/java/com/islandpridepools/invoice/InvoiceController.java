package com.islandpridepools.invoice;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import com.islandpridepools.customer.CustomerForm;
import com.islandpridepools.estimate.EstimateRepository;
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
class InvoiceController {
	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	private static final List<String> COLUMNS = List.of("id", "date", "customer", "amount", "status");
	private final InvoiceRepository invoices;
	private final InvoiceOptions options;
	private final InvoiceCreation creation;

	private final EstimateRepository estimates;

	InvoiceController(InvoiceRepository invoices, InvoiceOptions options, InvoiceCreation creation, EstimateRepository estimates) {
		this.estimates = estimates;
		this.options = options;
		this.creation = creation;
		this.invoices = invoices;
	}

	@GetMapping("/invoices")
	String directory(@RequestParam(defaultValue = "all") String status, @RequestParam(defaultValue = "") String q,
			@RequestParam(defaultValue = "3m") String date,
			@RequestParam(required = false) LocalDate start, @RequestParam(required = false) LocalDate end,
			@RequestParam(defaultValue = "id") String sort, @RequestParam(defaultValue = "desc") String dir,
			@RequestParam(defaultValue = "1") int page, Model model) {
		LocalDate today = LocalDate.now(NEW_YORK);
		var range = InvoiceRange.resolve(date, today, start, end);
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
		model.addAttribute("result", invoices.find(range, today, status, q, sort, descending, page));
		return "invoices";
	}

	@GetMapping("/invoices/new")
	String newInvoice(@RequestParam(required = false) Integer customer,
			@RequestParam(required = false) Integer duplicate, @RequestParam(required = false) Integer estimate, Model model) {
		LocalDate today = LocalDate.now(NEW_YORK);
		if (estimate != null && duplicate != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
		if (duplicate != null) {
			invoices.detail(duplicate, false);
			customer = invoices.customer(duplicate).id();
			model.addAttribute("duplicate", duplicate);
			model.addAttribute("toast", "Invoice duplicated");
			model.addAttribute("items", invoices.items(duplicate));
		}
		if (estimate != null) {
			var quote = estimates.convertible(estimate, false);
			model.addAttribute("initial", estimates.customer(estimate));
			model.addAttribute("sourceEstimateId", estimate);
			model.addAttribute("conversionEstimateId", estimate);
			model.addAttribute("estimateUpdatedAt", quote.updatedAt().toInstant().toString());
			model.addAttribute("quotedRate", quote.taxRate());
			model.addAttribute("quotedNotes", quote.notes());
			model.addAttribute("items", estimates.items(estimate));
		} else {
			model.addAttribute("initial", customer == null ? null : options.customer(customer)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Active customer not found")));
		}
		model.addAttribute("number", invoices.nextNumber());
		model.addAttribute("invoiceDate", today);
		model.addAttribute("dueDate", today.plusMonths(1));
		return editor(model);
	}

	private String editor(Model model) {
		model.addAttribute("baseRate", SalesTax.BASE_RATE);
		model.addAttribute("suffolkRate", SalesTax.SUFFOLK_RATE);
		model.addAttribute("rateChange", SalesTax.SUFFOLK_INCREASE);
		model.addAttribute("customers", options.customers("", 1));
		model.addAttribute("products", options.products("", 1, null));
		model.addAttribute("form", CustomerForm.blank());
		model.addAttribute("inline", true);
		return "invoice-create";
	}

	@GetMapping("/invoices/customers")
	String customerOptions(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "1") int page,
			@RequestParam(required = false) Integer id, Model model) {
		model.addAttribute("customers", id == null ? options.customers(q.strip(), Math.max(1, page))
				: new InvoiceOptions.Options(options.customer(id).stream().toList(), null));
		return "invoice-options :: customers";
	}

	@GetMapping("/invoices/products")
	String productOptions(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "1") int page,
			@RequestParam(required = false) Integer id, Model model) {
		model.addAttribute("products", options.products(q.strip(), Math.max(1, page), id));
		return "invoice-options :: products";
	}

	@PostMapping({"/invoices", "/invoices/{id:[0-9]+}"})
	ResponseEntity<?> save(@PathVariable(required = false) Integer id, @RequestBody InvoiceCreation.Draft draft,
			HttpServletRequest request, HttpServletResponse response) {
		try {
			int savedId = creation.save(id, draft);
			// The editor navigates after the JSON response, rather than a Spring redirect.
			RequestContextUtils.getOutputFlashMap(request).put("toast", "Invoice saved");
			RequestContextUtils.saveOutputFlashMap("/invoices", request, response);
			return ResponseEntity.ok(Map.of("id", savedId));
		} catch (ResponseStatusException ex) {
			return ResponseEntity.status(ex.getStatusCode()).body(Map.of(ex instanceof InvoiceCreation.BalanceWarning ? "warning" : "error", ex.getReason()));
		}
	}

	@PostMapping("/invoices/{id:[0-9]+}/void")
	String voidInvoice(@PathVariable int id, @RequestParam(required = false) String updatedAt, RedirectAttributes redirect) {
		invoices.voidInvoice(id, updatedAt);
		redirect.addFlashAttribute("toast", "Invoice voided");
		return "redirect:/invoices";
	}

	@GetMapping("/invoices/{id:[0-9]+}")
	String detail(@PathVariable int id, @RequestParam(required = false) Integer customer, Model model) {
		var detail = invoices.detail(id, false);
		model.addAttribute("existing", detail);
		model.addAttribute("updatedAt", detail.updatedAt().toInstant().toString());
		model.addAttribute("sourceEstimateId", detail.estimateId());
		if (detail.estimateId() != null) model.addAttribute("quotedRate", detail.taxRate());
		var initial = invoices.customer(id);
		model.addAttribute("initial", initial);
		model.addAttribute("fromCustomer", customer != null && customer == initial.id());
		model.addAttribute("payments", invoices.payments(id));
		model.addAttribute("number", id);
		model.addAttribute("invoiceDate", detail.invoiceDate());
		model.addAttribute("dueDate", detail.dueDate());
		model.addAttribute("items", invoices.items(id));
		return editor(model);
	}
}
