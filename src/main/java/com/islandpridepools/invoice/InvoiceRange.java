package com.islandpridepools.invoice;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public record InvoiceRange(LocalDate start, LocalDate end) {
	public static InvoiceRange resolve(String date, LocalDate today, LocalDate start, LocalDate end) {
		LocalDate month = today.withDayOfMonth(1);
		LocalDate quarter = month.minusMonths((month.getMonthValue() - 1) % 3);
		return switch (date) {
			case "all" -> new InvoiceRange(null, null);
			case "custom" -> {
				if (start == null || end == null || end.isBefore(start)) {
					throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid date range");
				}
				yield new InvoiceRange(start, end);
			}
			case "week" -> {
				LocalDate sunday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY));
				yield new InvoiceRange(sunday, sunday.plusDays(6));
			}
			case "month" -> new InvoiceRange(month, month.plusMonths(1).minusDays(1));
			case "quarter" -> new InvoiceRange(quarter, quarter.plusMonths(3).minusDays(1));
			case "last-quarter" -> new InvoiceRange(quarter.minusMonths(3), quarter.minusDays(1));
			case "30d" -> new InvoiceRange(today.minusDays(29), today);
			case "3m", "6m", "12m" -> new InvoiceRange(today.minusMonths(Integer.parseInt(date.substring(0, date.length() - 1))).plusDays(1), today);
			default -> {
				if (!date.matches("[0-9]{4}")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
				int year = Integer.parseInt(date);
				if (year < 2016 || year > today.getYear()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
				yield new InvoiceRange(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
			}
		};
	}
}
