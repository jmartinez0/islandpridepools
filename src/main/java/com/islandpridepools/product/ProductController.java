package com.islandpridepools.product;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

record ProductForm(Integer id, String name, String description, BigDecimal price, Boolean taxable, Boolean active) {
	ProductForm {
		name = name == null ? "" : name.strip();
		if (taxable == null) taxable = true;
		if (active == null) active = true;
	}

	boolean valid() {
		return !name.isEmpty() && price != null && price.signum() > 0
				&& price.compareTo(new BigDecimal("9999999999.99")) <= 0 && price.stripTrailingZeros().scale() <= 2;
	}
}

@Controller
class ProductController {
	private static final List<String> COLUMNS = List.of("name", "description", "price", "taxable", "active");
	private final ProductRepository products;

	ProductController(ProductRepository products) {
		this.products = products;
	}

	@GetMapping("/products")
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
		model.addAttribute("result", products.find(q.strip(), status, sort, descending, page));
		model.addAttribute("form", model.asMap().getOrDefault("draft", new ProductForm(null, "", null, null, true, true)));
		return "products";
	}

	private static final String INVALID_PRODUCT = "Enter a product name and a positive price with at most two decimal places.";

	private static String duplicateWarning(String name) {
		return "There's already a product named " + name + ". Are you sure?";
	}

	@PostMapping("/products/inline")
	@ResponseBody
	Map<String, Object> createInline(ProductForm product, BindingResult binding,
			@RequestParam(required = false) String confirmation) {
		if (binding.hasErrors() || !product.valid()) return Map.of("error", INVALID_PRODUCT);
		if (products.needsNameConfirmation(product.name(), null)) {
			String warning = duplicateWarning(product.name());
			if (!warning.equals(confirmation)) return Map.of("warning", warning);
		}
		return Map.of("id", products.insert(product));
	}

	@PostMapping("/products")
	String save(ProductForm product, BindingResult binding, @RequestParam(required = false) String confirmation,
			RedirectAttributes redirect) {
		if (binding.hasErrors() || !product.valid()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, INVALID_PRODUCT);
		}
		if (!product.name().equals(confirmation) && products.needsNameConfirmation(product.name(), product.id())) {
			redirect.addFlashAttribute("draft", product);
			redirect.addFlashAttribute("warning", duplicateWarning(product.name()));
		} else {
			if (!products.save(product)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
			redirect.addFlashAttribute("toast", "Product saved");
		}
		return "redirect:/products";
	}
}
