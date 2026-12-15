package com.sm.spendly.report.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.sm.spendly.category.dto.CategoryResponse;
import com.sm.spendly.category.service.CategoryService;
import com.sm.spendly.common.money.Money;
import com.sm.spendly.report.dto.PeriodType;
import com.sm.spendly.report.dto.SummaryResponse;
import com.sm.spendly.report.dto.SummaryResponse.CategorySlice;
import com.sm.spendly.report.dto.SummaryResponse.Change;
import com.sm.spendly.report.dto.SummaryResponse.Totals;
import com.sm.spendly.report.dto.SummaryResponse.Trend;
import com.sm.spendly.report.dto.SummaryResponse.TrendPoint;
import com.sm.spendly.report.dto.SummaryResponse.TrendUnit;
import com.sm.spendly.transaction.dto.CategoryTotal;
import com.sm.spendly.transaction.dto.TransactionFilter;
import com.sm.spendly.transaction.dto.TrendTotal;
import com.sm.spendly.transaction.entity.TransactionKind;
import com.sm.spendly.transaction.service.TransactionService;
import com.sm.spendly.user.dto.UserResponse;
import com.sm.spendly.user.service.UserService;

/**
 * The dashboard summary. This class does no SQL of its own: the database sums are done by
 * the transaction feature (TransactionService.report*), names come from the category
 * feature. Here we only work out the dates and shape the numbers for charts.
 */
@Service
public class ReportService {

	private static final Logger log = LoggerFactory.getLogger(ReportService.class);

	static final int MAX_SLICES = 8;

	static final int DAILY_TREND_MAX_DAYS = 62;

	static final int RECENT_COUNT = 5;

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	private final TransactionService transactionService;

	private final CategoryService categoryService;

	private final UserService userService;

	private final Clock clock;

	public ReportService(TransactionService transactionService, CategoryService categoryService,
			UserService userService, Clock clock) {
		this.transactionService = transactionService;
		this.categoryService = categoryService;
		this.userService = userService;
		this.clock = clock;
	}

	/**
	 * One read-only transaction. Note: under Postgres READ COMMITTED each query sees the data
	 * as of its own start, so a transaction saved between two of these queries could appear
	 * in one number and not another, for this one response. Fine for a dashboard.
	 */
	@Transactional(readOnly = true)
	public SummaryResponse summary(UUID userId, PeriodType type, LocalDate from, LocalDate to) {
		long started = System.nanoTime();
		UserResponse user = userService.getById(userId);
		ZoneId zone = user.timezone() != null ? ZoneId.of(user.timezone()) : ZoneId.of("UTC");
		LocalDate today = clock.instant().atZone(zone).toLocalDate();

		ReportPeriod period = ReportPeriod.resolve(type, from, to, today, user.weekStart().toDayOfWeek());
		ReportPeriod previous = period.previous();
		Instant start = period.startInstant(zone);
		Instant end = period.endInstant(zone);

		Totals totals = totals(transactionService.reportTotals(userId, start, end));
		Totals previousTotals = totals(
				transactionService.reportTotals(userId, previous.startInstant(zone), previous.endInstant(zone)));

		Map<UUID, CategoryResponse> categories = categoryService.list(userId, null, true).stream()
			.collect(Collectors.toMap(CategoryResponse::id, Function.identity()));
		List<CategoryTotal> byCategory = transactionService.reportByCategory(userId, start, end);

		SummaryResponse response = new SummaryResponse(
				new SummaryResponse.Period(type, period.from(), period.to()),
				new SummaryResponse.DateRange(previous.from(), previous.to()),
				user.currency(),
				display(totals),
				display(previousTotals),
				new Change(percentChange(totals.income(), previousTotals.income()),
						percentChange(totals.expense(), previousTotals.expense()),
						percentChange(totals.net(), previousTotals.net())),
				slices(byCategory, TransactionKind.EXPENSE, categories),
				slices(byCategory, TransactionKind.INCOME, categories),
				trend(userId, period, today, zone),
				transactionService.list(userId, new TransactionFilter(null, null, null, null, null, null,
						RECENT_COUNT, null)).items());
		log.debug("Summary computed userId={} period={} ms={}", userId, type, (System.nanoTime() - started) / 1_000_000);
		return response;
	}

	// ------------------------------------------------------------------ totals

	private static Totals totals(Map<TransactionKind, BigDecimal> sums) {
		BigDecimal income = sums.get(TransactionKind.INCOME);
		BigDecimal expense = sums.get(TransactionKind.EXPENSE);
		return new Totals(income, expense, income.subtract(expense));
	}

	private static Totals display(Totals totals) {
		return new Totals(Money.forDisplay(totals.income()), Money.forDisplay(totals.expense()),
				Money.forDisplay(totals.net()));
	}

	/**
	 * (current - previous) / |previous| x 100, one decimal. Dividing by |previous| keeps the
	 * sign meaningful for a negative net: -1000 → -500 is an improvement (+50%). null when
	 * previous is 0: "up from nothing" has no percentage.
	 */
	static Double percentChange(BigDecimal current, BigDecimal previous) {
		if (previous.signum() == 0) {
			return null;
		}
		return current.subtract(previous)
			.multiply(HUNDRED)
			.divide(previous.abs(), 1, RoundingMode.HALF_UP)
			.doubleValue();
	}

	// -------------------------------------------------------------- categories

	/**
	 * One kind's categories, largest first. After MAX_SLICES the rest are summed into one
	 * "Other" row: a donut with 20 thin slices can't be read.
	 */
	private static List<CategorySlice> slices(List<CategoryTotal> rows, TransactionKind kind,
			Map<UUID, CategoryResponse> categories) {
		List<CategoryTotal> ofKind = rows.stream().filter(row -> row.kind() == kind).toList();
		BigDecimal total = ofKind.stream().map(CategoryTotal::total).reduce(BigDecimal.ZERO, BigDecimal::add);
		if (total.signum() == 0) {
			return List.of();
		}
		List<CategorySlice> slices = new ArrayList<>();
		BigDecimal rest = BigDecimal.ZERO;
		for (int i = 0; i < ofKind.size(); i++) {
			CategoryTotal row = ofKind.get(i);
			if (i < MAX_SLICES) {
				CategoryResponse category = categories.get(row.categoryId());
				slices.add(new CategorySlice(row.categoryId(),
						category != null ? category.name() : "Unknown",
						category != null ? category.icon() : "tag",
						category != null ? category.color() : "#6B7280",
						Money.forDisplay(row.total()), percent(row.total(), total)));
			}
			else {
				rest = rest.add(row.total());
			}
		}
		if (rest.signum() > 0) {
			slices.add(new CategorySlice(null, "Other", "dots-three-circle", "#6B7280", Money.forDisplay(rest),
					percent(rest, total)));
		}
		return slices;
	}

	private static double percent(BigDecimal part, BigDecimal whole) {
		return part.multiply(HUNDRED).divide(whole, 1, RoundingMode.HALF_UP).doubleValue();
	}

	// ------------------------------------------------------------------- trend

	/**
	 * Every day (or month) from the start of the period up to today (or the period's end, if
	 * it already ended), zeros included, so the chart has no holes and doesn't show the rest of
	 * the month as "spent nothing".
	 */
	private Trend trend(UUID userId, ReportPeriod period, LocalDate today, ZoneId zone) {
		boolean monthly = period.days() > DAILY_TREND_MAX_DAYS;
		LocalDate last = period.to().isAfter(today) ? today : period.to();

		Map<LocalDate, Map<TransactionKind, BigDecimal>> sums = new HashMap<>();
		for (TrendTotal row : transactionService.reportTrend(userId, period.startInstant(zone),
				period.endInstant(zone), monthly, zone)) {
			sums.computeIfAbsent(row.bucket(), day -> new EnumMap<>(TransactionKind.class)).put(row.kind(), row.total());
		}

		Map<LocalDate, TrendPoint> points = new TreeMap<>();
		LocalDate bucket = monthly ? period.from().withDayOfMonth(1) : period.from();
		while (!bucket.isAfter(last)) {
			Map<TransactionKind, BigDecimal> day = sums.getOrDefault(bucket, Map.of());
			points.put(bucket, new TrendPoint(bucket,
					Money.forDisplay(day.getOrDefault(TransactionKind.INCOME, BigDecimal.ZERO)),
					Money.forDisplay(day.getOrDefault(TransactionKind.EXPENSE, BigDecimal.ZERO))));
			bucket = monthly ? bucket.plusMonths(1) : bucket.plusDays(1);
		}
		return new Trend(monthly ? TrendUnit.MONTH : TrendUnit.DAY, List.copyOf(points.values()));
	}

}
