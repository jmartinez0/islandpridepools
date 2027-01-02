package com.islandpridepools.payment;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import com.islandpridepools.invoice.InvoiceOptions;
import com.islandpridepools.invoice.InvoiceRange;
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
class PaymentController {
	private static final ZoneId NEW_YORK = ZoneId.of("America/New_York");
	private static final List<String> COLUMNS = List.of("id", "date", "customer", "amount", "type", "reference", "status");
	private final PaymentRepository payments;
	private final PaymentService service;
	private final InvoiceOptions options;

	PaymentController(PaymentRepository payments, PaymentService service, InvoiceOptions options) {
		this.payments = payments;
		this.service = service;
		this.options = options;
	}

	@GetMapping("/payments")
	String directory(@RequestParam(defaultValue = "all") String status, @RequestParam(defaultValue = "all") String method,
			@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "3m") String date,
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
		model.addAttribute("method", method);
		model.addAttribute("q", q);
		model.addAttribute("date", date);
		model.addAttribute("start", start);
		model.addAttribute("end", end);
		model.addAttribute("currentYear", today.getYear());
		model.addAttribute("result", payments.find(range.start(), range.end(), status, method, q, sort, descending, page));
		return "payments";
	}

	@GetMapping({"/payments/new", "/payments/{id:[0-9]+}"})
	String editor(@PathVariable(required = false) Integer id, @RequestParam(required = false) Integer customer,
			@RequestParam(required = false) Integer invoice, @RequestParam(required = false) Integer estimate, Model model) {
		var payment = id == null ? null : payments.detail(id);
		Integer customerId = customer;
		if (payment != null) customerId = payment.customerId();
		else if (invoice != null) customerId = payments.invoiceCustomer(invoice);
		var initial = customerId == null ? null : options.accountCustomer(customerId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found."));
		model.addAttribute("initial", initial);
		model.addAttribute("customers", options.customers("", 1));
		model.addAttribute("number", id == null ? payments.nextNumber() : id);
		model.addAttribute("payment", payment);
		model.addAttribute("paymentDate", payment == null ? LocalDate.now(NEW_YORK) : payment.paymentDate());
		model.addAttribute("selectedInvoice", payment == null ? invoice : null);
		if (customerId != null) model.addAttribute("account", payments.account(customerId, id));
		if (invoice != null) {
			var back = org.springframework.web.util.UriComponentsBuilder.fromPath("/invoices/" + invoice);
			if (estimate != null) back.queryParam("estimate", estimate);
			if (customer != null && customer.equals(customerId)) back.queryParam("customer", customer);
			model.addAttribute("backUrl", back.toUriString());
			model.addAttribute("backLabel", "Invoice " + invoice);
		} else if (customer != null && customer.equals(customerId)) {
			model.addAttribute("backUrl", "/customers/" + customer);
			model.addAttribute("backLabel", initial.name());
		} else {
			model.addAttribute("backUrl", "/payments");
			model.addAttribute("backLabel", "Payments");
		}
		return "payment";
	}

	@GetMapping("/payments/outstanding")
	String outstanding(@RequestParam int customer, @RequestParam(required = false) Integer payment, Model model) {
		model.addAttribute("account", payments.account(customer, payment));
		return "payment :: rows";
	}

	@PostMapping({"/payments", "/payments/{id:[0-9]+}"})
	ResponseEntity<?> save(@PathVariable(required = false) Integer id, @RequestBody PaymentService.Draft draft,
			HttpServletRequest request, HttpServletResponse response) {
		try {
			int saved = service.save(id, draft);
			RequestContextUtils.getOutputFlashMap(request).put("toast", "Payment saved");
			RequestContextUtils.saveOutputFlashMap("/payments", request, response);
			return ResponseEntity.ok(Map.of("id", saved));
		} catch (ResponseStatusException ex) {
			String key = ex.getStatusCode() == HttpStatus.CONFLICT ? "warning" : "error";
			return ResponseEntity.status(ex.getStatusCode()).body(Map.of(key, ex.getReason()));
		}
	}

	@PostMapping("/payments/{id:[0-9]+}/void")
	String voidPayment(@PathVariable int id, @RequestParam(required = false) String updatedAt, RedirectAttributes redirect) {
		service.voidPayment(id, updatedAt);
		redirect.addFlashAttribute("toast", "Payment voided");
		return "redirect:/payments";
	}
}
