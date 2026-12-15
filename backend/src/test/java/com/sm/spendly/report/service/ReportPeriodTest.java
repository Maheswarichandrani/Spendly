package com.sm.spendly.report.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import org.junit.jupiter.api.Test;

import com.sm.spendly.common.exception.ApiException;
import com.sm.spendly.common.exception.ErrorCode;
import com.sm.spendly.report.dto.PeriodType;

/** Date math for report periods. Plain unit tests: "today" is passed in. */
class ReportPeriodTest {

	// A Wednesday.
	private static final LocalDate TODAY = LocalDate.of(2026, 12, 16);

	@Test
	void today_andYesterday() {
		ReportPeriod p = resolve(PeriodType.TODAY);
		assertThat(p.from()).isEqualTo(TODAY);
		assertThat(p.to()).isEqualTo(TODAY);
		assertThat(p.previous().from()).isEqualTo(TODAY.minusDays(1));
	}

	@Test
	void thisWeek_followsTheUsersWeekStart() {
		ReportPeriod monday = ReportPeriod.resolve(PeriodType.THIS_WEEK, null, null, TODAY, DayOfWeek.MONDAY);
		assertThat(monday.from()).isEqualTo(LocalDate.of(2026, 12, 14));
		assertThat(monday.to()).isEqualTo(LocalDate.of(2026, 12, 20));
		assertThat(monday.previous().from()).isEqualTo(LocalDate.of(2026, 12, 7));

		ReportPeriod sunday = ReportPeriod.resolve(PeriodType.THIS_WEEK, null, null, TODAY, DayOfWeek.SUNDAY);
		assertThat(sunday.from()).isEqualTo(LocalDate.of(2026, 12, 13));

		ReportPeriod saturday = ReportPeriod.resolve(PeriodType.THIS_WEEK, null, null, TODAY, DayOfWeek.SATURDAY);
		assertThat(saturday.from()).isEqualTo(LocalDate.of(2026, 12, 12));
		assertThat(saturday.to()).isEqualTo(LocalDate.of(2026, 12, 18));
	}

	@Test
	void thisMonth_isTheWholeMonth_previousIsTheWholeMonthBefore() {
		ReportPeriod p = resolve(PeriodType.THIS_MONTH);
		assertThat(p.from()).isEqualTo(LocalDate.of(2026, 12, 1));
		assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 31));
		assertThat(p.previous().from()).isEqualTo(LocalDate.of(2026, 11, 1));
		assertThat(p.previous().to()).isEqualTo(LocalDate.of(2026, 11, 30));
	}

	@Test
	void lastMonth_inJanuary_rollsBackAYear_andLeapFebruary() {
		ReportPeriod p = ReportPeriod.resolve(PeriodType.LAST_MONTH, null, null, LocalDate.of(2028, 1, 10),
				DayOfWeek.MONDAY);
		assertThat(p.from()).isEqualTo(LocalDate.of(2027, 12, 1));
		assertThat(p.to()).isEqualTo(LocalDate.of(2027, 12, 31));

		ReportPeriod march = ReportPeriod.resolve(PeriodType.THIS_MONTH, null, null, LocalDate.of(2028, 3, 31),
				DayOfWeek.MONDAY);
		assertThat(march.previous().to()).isEqualTo(LocalDate.of(2028, 2, 29));
	}

	@Test
	void thisYear_andLastYear() {
		ReportPeriod p = resolve(PeriodType.THIS_YEAR);
		assertThat(p.from()).isEqualTo(LocalDate.of(2026, 1, 1));
		assertThat(p.to()).isEqualTo(LocalDate.of(2026, 12, 31));
		assertThat(p.previous().from()).isEqualTo(LocalDate.of(2025, 1, 1));
		assertThat(p.previous().to()).isEqualTo(LocalDate.of(2025, 12, 31));
	}

	@Test
	void custom_previousIsTheSameLengthRightBefore() {
		ReportPeriod p = ReportPeriod.resolve(PeriodType.CUSTOM, LocalDate.of(2026, 12, 11), LocalDate.of(2026, 12, 20),
				TODAY, DayOfWeek.MONDAY);
		assertThat(p.days()).isEqualTo(10);
		assertThat(p.previous().from()).isEqualTo(LocalDate.of(2026, 12, 1));
		assertThat(p.previous().to()).isEqualTo(LocalDate.of(2026, 12, 10));
	}

	@Test
	void custom_validation() {
		LocalDate d = TODAY;
		assertInvalid(PeriodType.CUSTOM, null, d);
		assertInvalid(PeriodType.CUSTOM, d, null);
		assertInvalid(PeriodType.CUSTOM, d, d.minusDays(1));
		assertInvalid(PeriodType.CUSTOM, d, d.plusDays(366));
		assertInvalid(PeriodType.THIS_MONTH, d, d);
		// 366 days exactly is fine.
		assertThat(ReportPeriod.resolve(PeriodType.CUSTOM, d, d.plusDays(365), TODAY, DayOfWeek.MONDAY).days())
			.isEqualTo(366);
	}

	@Test
	void instants_areHalfOpenDaysInTheUsersZone() {
		ReportPeriod p = ReportPeriod.resolve(PeriodType.CUSTOM, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1),
				TODAY, DayOfWeek.MONDAY);
		ZoneId india = ZoneId.of("Asia/Kolkata");
		assertThat(p.startInstant(india)).isEqualTo(Instant.parse("2026-11-30T18:30:00Z"));
		assertThat(p.endInstant(india)).isEqualTo(Instant.parse("2026-12-01T18:30:00Z"));
	}

	@Test
	void percentChange() {
		assertThat(ReportService.percentChange(new BigDecimal("115"), new BigDecimal("100"))).isEqualTo(15.0);
		assertThat(ReportService.percentChange(new BigDecimal("50"), new BigDecimal("150"))).isEqualTo(-66.7);
		assertThat(ReportService.percentChange(new BigDecimal("10"), BigDecimal.ZERO)).isNull();
		// Net from -1000 to -500 is better: +50%.
		assertThat(ReportService.percentChange(new BigDecimal("-500"), new BigDecimal("-1000"))).isEqualTo(50.0);
	}

	private static ReportPeriod resolve(PeriodType type) {
		return ReportPeriod.resolve(type, null, null, TODAY, DayOfWeek.MONDAY);
	}

	private static void assertInvalid(PeriodType type, LocalDate from, LocalDate to) {
		assertThatThrownBy(() -> ReportPeriod.resolve(type, from, to, TODAY, DayOfWeek.MONDAY))
			.isInstanceOfSatisfying(ApiException.class,
					ex -> assertThat(ex.getErrorCode()).isEqualTo(ErrorCode.INVALID_PERIOD));
	}

}
