package com.sm.spendly.report.service;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;

import com.sm.spendly.common.exception.BadRequestException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.report.dto.PeriodType;

/**
 * A report period as calendar days, {@code from} to {@code to}, both inclusive. Days are the
 * user's days: "today" is computed in their timezone by the caller.
 *
 * <p>Turned into database instants as a <b>half-open</b> range [start of from, start of the
 * day after to). No "23:59:59.999" edge: a transaction at exactly midnight belongs to exactly
 * one day.
 */
record ReportPeriod(PeriodType type, LocalDate from, LocalDate to) {

	static final int MAX_CUSTOM_DAYS = 366;

	/**
	 * @param today the user's current date (in their timezone)
	 * @param weekStart the user's first day of the week
	 */
	static ReportPeriod resolve(PeriodType type, LocalDate customFrom, LocalDate customTo, LocalDate today,
			DayOfWeek weekStart) {
		if (type != PeriodType.CUSTOM && (customFrom != null || customTo != null)) {
			throw invalid("'from' and 'to' are only for period=CUSTOM.");
		}
		return switch (type) {
			case TODAY -> new ReportPeriod(type, today, today);
			case THIS_WEEK -> {
				LocalDate start = today.with(TemporalAdjusters.previousOrSame(weekStart));
				yield new ReportPeriod(type, start, start.plusDays(6));
			}
			case THIS_MONTH -> month(type, today);
			case LAST_MONTH -> month(type, today.minusMonths(1));
			case THIS_YEAR -> new ReportPeriod(type, today.withDayOfYear(1), today.withDayOfYear(today.lengthOfYear()));
			case CUSTOM -> custom(customFrom, customTo);
		};
	}

	/**
	 * The period just before, of the same kind: yesterday, last week, the month before, last
	 * year, or for CUSTOM the same number of days ending the day before {@code from}.
	 */
	ReportPeriod previous() {
		return switch (type) {
			case TODAY -> new ReportPeriod(type, from.minusDays(1), from.minusDays(1));
			case THIS_WEEK -> new ReportPeriod(type, from.minusWeeks(1), to.minusWeeks(1));
			case THIS_MONTH, LAST_MONTH -> month(type, from.minusMonths(1));
			case THIS_YEAR -> new ReportPeriod(type, from.minusYears(1), from.minusDays(1));
			case CUSTOM -> new ReportPeriod(type, from.minusDays(days()), from.minusDays(1));
		};
	}

	long days() {
		return ChronoUnit.DAYS.between(from, to) + 1;
	}

	Instant startInstant(ZoneId zone) {
		return from.atStartOfDay(zone).toInstant();
	}

	/** Exclusive end: midnight at the start of the day after {@code to}. */
	Instant endInstant(ZoneId zone) {
		return to.plusDays(1).atStartOfDay(zone).toInstant();
	}

	private static ReportPeriod month(PeriodType type, LocalDate anyDayInMonth) {
		LocalDate first = anyDayInMonth.withDayOfMonth(1);
		return new ReportPeriod(type, first, first.withDayOfMonth(first.lengthOfMonth()));
	}

	private static ReportPeriod custom(LocalDate from, LocalDate to) {
		if (from == null || to == null) {
			throw invalid("period=CUSTOM needs both 'from' and 'to'.");
		}
		if (from.isAfter(to)) {
			throw invalid("'from' must not be after 'to'.");
		}
		ReportPeriod period = new ReportPeriod(PeriodType.CUSTOM, from, to);
		if (period.days() > MAX_CUSTOM_DAYS) {
			throw invalid("A custom period can be at most " + MAX_CUSTOM_DAYS + " days.");
		}
		return period;
	}

	private static BadRequestException invalid(String detail) {
		return new BadRequestException(ErrorCode.INVALID_PERIOD, detail);
	}

}
