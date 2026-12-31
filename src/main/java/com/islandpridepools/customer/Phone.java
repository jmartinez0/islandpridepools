package com.islandpridepools.customer;

import java.util.regex.Pattern;

public final class Phone {
	static final Pattern INPUT = Pattern.compile("[0-9]{10}|[0-9]{3}-[0-9]{3}-[0-9]{4}|\\([0-9]{3}\\) [0-9]{3}-[0-9]{4}");

	private Phone() {}

	static String normalize(String value) {
		if (value == null || value.isBlank()) return null;
		if (!INPUT.matcher(value).matches()) return value;
		return value.replaceAll("[^0-9]", "");
	}

	public static String display(String value) {
		if (value == null || !value.matches("[0-9]{10}")) return value;
		return "(" + value.substring(0, 3) + ") " + value.substring(3, 6) + "-" + value.substring(6);
	}
}
