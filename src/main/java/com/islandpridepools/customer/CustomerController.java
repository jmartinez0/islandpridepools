package com.islandpridepools.customer;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

record CustomerForm(String firstName, String lastName, String company, String address, String city,
		String state, String zip, String phone, String email, String notes, String deliveryPreference,
		Boolean taxable, Boolean active) {
	CustomerForm {
		phone = Phone.normalize(phone);
		if (!"PAPER".equals(deliveryPreference)) deliveryPreference = "EMAIL";
	}

	public String getDisplayPhone() {
		return Phone.display(phone);
	}

	public String getPhonePattern() {
		return Phone.INPUT.pattern();
	}

	List<String> errors() {
		var errors = new ArrayList<String>();
		if (phone != null && !Phone.INPUT.matcher(phone).matches()) errors.add("Enter a 10-digit phone number.");
		if (blank(firstName) && blank(company)) errors.add("Enter a first name or company name.");
		if (deliveryPreference.equals("EMAIL") && blank(email)) errors.add("Enter an email address for email delivery.");
		return errors;
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}
}

@Controller
class CustomerController {
	private static final List<String> COLUMNS = List.of("name", "address", "phone", "email", "balance");
	private final CustomerRepository customers;

	CustomerController(CustomerRepository customers) {
		this.customers = customers;
	}

	@GetMapping("/customers")
	String directory(@RequestParam(defaultValue = "") String q,
			@RequestParam(defaultValue = "active") String status,
			@RequestParam(defaultValue = "name") String sort,
			@RequestParam(defaultValue = "asc") String dir,
			@RequestParam(defaultValue = "1") int page, Model model) {
		if (!COLUMNS.contains(sort)) sort = "name";
		if (!List.of("active", "inactive", "all").contains(status)) status = "active";
		boolean descending = dir.equals("desc");
		model.addAttribute("columns", COLUMNS);
		model.addAttribute("q", q);
		model.addAttribute("status", status);
		model.addAttribute("sort", sort);
		model.addAttribute("dir", descending ? "desc" : "asc");
		model.addAttribute("result", customers.find(q.strip(), status, sort, descending, page));
		model.addAttribute("form", model.asMap().getOrDefault("draft", new CustomerForm(null, null, null, null, null, "NY", null,
				null, null, null, "EMAIL", true, true)));
		return "customers";
	}

	@GetMapping("/customers/{id}")
	String detail(@PathVariable int id, Model model) {
		var customer = requireCustomer(id);
		model.addAttribute("name", displayName(customer));
		model.addAttribute("address", join(", ", customer.address(), customer.city(),
				join(" ", customer.state(), customer.zip())));
		model.addAttribute("phone", customer.getDisplayPhone());
		model.addAttribute("editId", id);
		model.addAttribute("saved", customer);
		model.addAttribute("form", model.asMap().getOrDefault("draft", customer));
		return "customer";
	}

	@GetMapping("/{type:invoice|payment|estimate|statement}s/new")
	String newTransaction(@PathVariable String type, @RequestParam("customer") int customerId, Model model) {
		model.addAttribute("type", type);
		model.addAttribute("customerId", customerId);
		model.addAttribute("name", displayName(requireCustomer(customerId)));
		return "transaction";
	}

	private CustomerForm requireCustomer(int id) {
		return customers.findById(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
	}

	private static String displayName(CustomerForm customer) {
		String name = join(" ", customer.firstName(), customer.lastName());
		if (name.isEmpty()) name = join(" ", customer.company());
		return name.isEmpty() ? "Unnamed customer" : name;
	}

	private static String join(String separator, String... parts) {
		return Stream.of(parts).filter(part -> part != null && !part.isBlank())
				.collect(Collectors.joining(separator));
	}

	@PostMapping({"/customers", "/customers/{id}"})
	String save(@PathVariable(required = false) Integer id, CustomerForm customer,
			@RequestParam(required = false) String confirmation, RedirectAttributes redirect) {

		var errors = customer.errors();
		String warning = errors.isEmpty() ? duplicateWarning(id, customer) : null;
		if (!errors.isEmpty() || (warning != null && !warning.equals(confirmation))) {
			redirect.addFlashAttribute("draft", customer);
			redirect.addFlashAttribute("errors", errors);
			redirect.addFlashAttribute("warning", warning);
			return id == null ? "redirect:/customers" : "redirect:/customers/" + id;
		}
		if (id == null) {
			id = customers.insert(customer);
		} else if (!customers.update(id, customer)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND);
		}
		redirect.addFlashAttribute("toast", "Customer saved");
		return "redirect:/customers/" + id;
	}

	private String duplicateWarning(Integer id, CustomerForm customer) {
		if (customer.address() == null || customer.address().isBlank()) return null;
		var match = customers.duplicate(id, customer).orElse(null);
		if (match == null) return null;
		if (match.sameName()) {
			return "There's already a customer named %s at %s. Are you sure?"
					.formatted(displayName(customer), customer.address());
		}
		if (match.sameCompany()) {
			return "There's already a company named %s at %s. Are you sure?"
					.formatted(customer.company(), customer.address());
		}
		return "There's already a customer at %s (%s). Are you sure?"
				.formatted(join(", ", customer.address(), customer.city(), customer.zip()), match.name());
	}
}
