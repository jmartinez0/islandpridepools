package com.islandpridepools.customer;

import java.util.ArrayList;
import java.util.List;

public record CustomerForm(String firstName, String lastName, String company, String address, String city,
		String state, String zip, String phone, String email, String notes, String deliveryPreference,
		Boolean taxable, Boolean active) {
	public CustomerForm {
		phone = Phone.normalize(phone);
		if (!"PAPER".equals(deliveryPreference)) deliveryPreference = "EMAIL";
	}

	public static CustomerForm blank() {
		return new CustomerForm(null, null, null, null, null, "NY", null, null, null, null, "EMAIL", true, true);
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
