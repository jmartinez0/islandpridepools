package com.islandpridepools.invoice;

import java.math.BigDecimal;
import java.time.LocalDate;

public final class SalesTax {
	public static final BigDecimal BASE_RATE = new BigDecimal("0.08625");
	public static final BigDecimal SUFFOLK_RATE = new BigDecimal("0.08750");
	public static final LocalDate SUFFOLK_INCREASE = LocalDate.of(2025, 3, 1);

	private SalesTax() {}

	static String county(String state, String zip) {
		if (state == null || !"NY".equalsIgnoreCase(state.strip()) || zip == null) return null;
		String serviceZip = zip.strip();
		if (!serviceZip.matches("[0-9]{5}(-[0-9]{4})?")) return null;

		// Source: HUD-USPS ZIP-COUNTY (September 2026). Include only ZIPs listed
		// in one county with RES_RATIO = TOT_RATIO = 1. The crosswalk does not resolve ZIP+4.
		return switch (serviceZip.substring(0, 5)) {
		    case "11002", "11003", "11010", "11021", "11022", "11023", "11024", "11030", "11042",
		         "11050", "11096", "11501", "11507", "11509", "11510", "11514", "11516", "11518", "11520",
		         "11530", "11531", "11542", "11545", "11547", "11548", "11550", "11551", "11552",
		         "11553", "11554", "11557", "11558", "11560", "11561", "11563", "11565", "11566",
		         "11568", "11569", "11570", "11571", "11572", "11575", "11576", "11577", "11579",
		         "11581", "11582", "11590", "11596", "11598", "11709", "11710", "11714", "11732",
		         "11753", "11756", "11762", "11765", "11771", "11783", "11791", "11793", "11801",
		         "11802", "11803", "11804" -> "NASSAU";
		    case "11702", "11703", "11704", "11705", "11706", "11713", "11715", "11716", "11717", "11718",
		         "11719", "11720", "11721", "11722", "11725", "11726", "11727", "11729", "11730",
		         "11731", "11733", "11738", "11739", "11740", "11741", "11742", "11746", "11747",
		         "11749", "11751", "11752", "11754", "11755", "11757", "11763", "11764", "11766",
		         "11767", "11768", "11769", "11770", "11772", "11776", "11777", "11778", "11779",
		         "11780", "11782", "11784", "11786", "11787", "11788", "11789", "11790", "11792",
		         "11795", "11796", "11798", "11901", "11930", "11931", "11932", "11933", "11934",
		         "11935", "11937", "11939", "11940", "11941", "11942", "11944", "11946", "11947",
		         "11948", "11949", "11950", "11951", "11952", "11953", "11954", "11955", "11956",
		         "11957", "11958", "11959", "11960", "11961", "11962", "11963", "11964", "11965",
		         "11967", "11968", "11969", "11970", "11971", "11972", "11975", "11976", "11977",
		         "11978", "11980" -> "SUFFOLK";
		    default -> null;
		};
	}

	public static BigDecimal rate(String county, LocalDate date) {
		return "SUFFOLK".equals(county) && !date.isBefore(SUFFOLK_INCREASE) ? SUFFOLK_RATE : BASE_RATE;
	}
}
