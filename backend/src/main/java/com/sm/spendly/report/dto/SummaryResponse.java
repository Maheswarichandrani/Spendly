package com.sm.spendly.report.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

import com.sm.spendly.transaction.dto.TransactionResponse;

/**
 * Everything the home screen draws for one period. Ready to chart: the app only draws, it
 * never adds numbers itself (the server is the source of truth for every number).
 *
 * <p>Money is a string ("85000.00"); percentages are plain numbers (14.8).
 */
public record SummaryResponse(
		Period period,
		@Schema(description = "The period before, used for the comparison.") DateRange previous,
		@Schema(example = "INR", nullable = true) String currency,
		Totals totals,
		Totals previousTotals,
		Change change,
		@Schema(description = "Largest first. At most 8 categories, then one 'Other' row (categoryId null).")
		List<CategorySlice> expenseByCategory,
		List<CategorySlice> incomeByCategory,
		Trend trend,
		@Schema(description = "The 5 newest transactions of any kind, any date.") List<TransactionResponse> recent) {

	public record Period(PeriodType type, LocalDate from, LocalDate to) {
	}

	public record DateRange(LocalDate from, LocalDate to) {
	}

	/** Only INCOME and EXPENSE count; transfers move your own money and are in neither. */
	public record Totals(
			@Schema(example = "85000.00") BigDecimal income,
			@Schema(example = "32150.50") BigDecimal expense,
			@Schema(description = "income - expense", example = "52849.50") BigDecimal net) {
	}

	/** Percent change vs the previous period; null when the previous value was 0. */
	public record Change(
			@Schema(nullable = true, example = "0.0") Double incomePercent,
			@Schema(nullable = true, example = "14.8") Double expensePercent,
			@Schema(nullable = true, example = "-7.3") Double netPercent) {
	}

	public record CategorySlice(
			@Schema(nullable = true, description = "null for the 'Other' row.") UUID categoryId,
			@Schema(example = "Rent") String name,
			@Schema(example = "house") String icon,
			@Schema(example = "#8B5CF6") String color,
			@Schema(example = "15000.00") BigDecimal amount,
			@Schema(description = "Share of this kind's total, 1 decimal.", example = "46.7") double percent) {
	}

	public enum TrendUnit {
		DAY,
		MONTH
	}

	/** One point per day (ranges up to 62 days) or per month, with no gaps, up to today. */
	public record Trend(TrendUnit unit, List<TrendPoint> points) {
	}

	public record TrendPoint(
			@Schema(description = "The day, or the first day of the month.") LocalDate date,
			@Schema(example = "0.00") BigDecimal income,
			@Schema(example = "450.00") BigDecimal expense) {
	}

}
