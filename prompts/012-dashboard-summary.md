# 012: Dashboard summary (release 1)

Part of the approved roadmap. Release 1 = transactions + funds; this is the screen that shows
what the transactions mean. Next: 013 deployment.

## Goal
One call gives the home screen everything it draws for a period: income, expense, net, the
same numbers for the previous period, spending by category (ready to chart), a trend series,
and the latest transactions. Computed by the database, in the user's timezone, counting
**only INCOME and EXPENSE** (`TransactionKind.REPORTABLE`).

## Skills read
`java-springboot`, `spring-data-jpa`, `postgresql-optimization`, `dataviz` (response shape: labels, values, totals; the app only draws).

## Code inspected
- `transaction/`: `TransactionRepository`, `TransactionService.list`, `TransactionKind.REPORTABLE`, index `(user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL`.
- `category/CategoryService.list` (names, icons, colors, includes archived).
- `user/UserService.getById` → `timezone`, `weekStart` (MONDAY / SATURDAY / SUNDAY), `currency`.
- `common/money/Money.forDisplay`, `JacksonConfig` (money as strings).

## Decisions
- **Endpoint**: `GET /api/v1/reports/summary?period=THIS_MONTH` (default). Periods:
  `TODAY`, `THIS_WEEK`, `THIS_MONTH`, `LAST_MONTH`, `THIS_YEAR`, `CUSTOM` (`from`, `to` dates, inclusive, max 366 days).
- **Period math in the user's timezone** (`ReportPeriod` value object): "today" = `LocalDate.now(zone)`;
  week starts on the user's `weekStart`. Range is half-open `[startInstant, endInstant)`.
- **Previous period** = the previous period of the same type, in full:
  TODAY → yesterday, THIS_WEEK → last week, THIS_MONTH / LAST_MONTH → the month before,
  THIS_YEAR → last year, CUSTOM → the same number of days right before `from`.
  (Simple rule, documented; "month to date vs same days last month" can come later.)
- **Change %**: `(current − previous) / previous × 100`, 1 decimal; `null` when previous is 0 (no infinite %).
- **Category breakdown**: expenses by category, largest first, with name, icon, color and the
  share of total expense (1 decimal). Income breakdown too (smaller list). Top 8 kept, the rest
  summed into one "Other" row (`categoryId: null`) so a donut stays readable (dataviz).
  Names come from `CategoryService.list` (includes archived, so old spending keeps its label).
- **Trend**: one bucket per **day** when the range is ≤ 62 days, per **month** otherwise. Every bucket
  is present, even empty ones (0), so the chart has no gaps. Bucketing is done by Postgres
  `date_trunc(unit, occurred_at AT TIME ZONE :tz)`: a native query, because JPQL can't do
  time-zone truncation.
- **Recent**: the 5 latest live transactions of any kind (reuses `TransactionService.list`).
- **Layer rule**: aggregates live in `TransactionRepository` and are exposed by
  `TransactionService` (`totals`, `byCategory`, `trend`); the new `report/` feature never reads
  another feature's repository. Deleted transactions and transfers are excluded in **one**
  place: the shared WHERE of those queries (`deleted_at IS NULL AND kind IN ('INCOME','EXPENSE')`).
- **Caching (Redis)**: deferred, as in the roadmap. Queries are indexed; fine without it for release 1.
- No new table, no migration.

## Files (all CLAUDE WRITES)
- `report/controller/ReportController.java`
- `report/service/ReportService.java`, `report/service/ReportPeriod.java`
- `report/dto/PeriodType.java`, `SummaryResponse.java` (+ nested records `Totals`, `CategorySlice`, `TrendPoint`)
- `transaction/repository/TransactionRepository.java` (+3 aggregate queries), `transaction/repository/KindTotal.java`, `CategoryTotal.java`, `TrendRow.java` (projections)
- `transaction/service/TransactionService.java` (+3 read methods)
- `common/exception/ErrorCode.java` (+`INVALID_PERIOD`)
- Tests: `ReportIntegrationTest`, `ReportPeriodTest` (unit)
- `docs/learn/012-aggregates-native-queries-time-zones.md`, `docs/REPORTS-API-GUIDE.md`

## API contract
`GET /api/v1/reports/summary?period=THIS_MONTH` (`&from=2026-12-01&to=2026-12-10` for CUSTOM)

```json
{
  "period":   { "type": "THIS_MONTH", "from": "2026-12-01", "to": "2026-12-31" },
  "previous": { "from": "2026-11-01", "to": "2026-11-30" },
  "currency": "INR",
  "totals":   { "income": "85000.00", "expense": "32150.50", "net": "52849.50" },
  "previousTotals": { "income": "85000.00", "expense": "28000.00", "net": "57000.00" },
  "change":   { "incomePercent": 0.0, "expensePercent": 14.8, "netPercent": -7.3 },
  "expenseByCategory": [
    { "categoryId": "…", "name": "Rent", "icon": "house", "color": "#8B5CF6", "amount": "15000.00", "percent": 46.7 },
    { "categoryId": null, "name": "Other", "icon": "dots-three-circle", "color": "#6B7280", "amount": "1200.00", "percent": 3.7 }
  ],
  "incomeByCategory": [ … same shape … ],
  "trend": { "unit": "DAY", "points": [ { "date": "2026-12-01", "income": "0.00", "expense": "450.00" } ] },
  "recent": [ TransactionResponse × ≤5 ]
}
```

| Status | Code | When |
|---|---|---|
| 200 | | |
| 400 | `INVALID_PARAMETER` | unknown period, bad date |
| 400 | `INVALID_PERIOD` | CUSTOM without from/to, from > to, range > 366 days, from/to given for a non-CUSTOM period |
| 401 | | no token |

## Database queries (all `user_id = ? AND deleted_at IS NULL AND kind IN ('INCOME','EXPENSE') AND occurred_at >= ? AND occurred_at < ?`)
1. Totals: `SELECT kind, SUM(amount) … GROUP BY kind` (JPQL, DTO projection) — run for current and previous.
2. By category: `SELECT kind, category_id, SUM(amount) … GROUP BY kind, category_id ORDER BY 3 DESC` (JPQL).
3. Trend (native): `SELECT date_trunc(:unit, occurred_at AT TIME ZONE :tz)::date AS bucket, kind, SUM(amount) … GROUP BY 1, 2`.
All use the existing partial index `(user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL`
for the range; `EXPLAIN` checked in the manual steps. No in-memory summing of rows.

## Spring concepts this step teaches
- **Aggregate JPQL with DTO projections** (`select new …(kind, sum(amount))`, `GROUP BY`).
- **Native queries** (`nativeQuery = true`) and interface projections; when and why to drop to SQL.
- **Time zones done right**: `ZoneId`, `LocalDate` → `Instant` half-open ranges, `AT TIME ZONE` in Postgres, week start.
- `java.time.Clock` injected as a bean so tests can fix "now".
- Report response design for charts (complete buckets, "Other" slice, null % instead of infinity).

## Transactions
`ReportService.summary` is one `@Transactional(readOnly = true)`. Its queries do **not** share one
snapshot: Postgres READ COMMITTED gives each statement its own. A
transaction added between queries could make totals and the breakdown differ by one row for that
one response. Acceptable for a dashboard; noted in the learning note (REPEATABLE READ would fix it
at a cost). `readOnly` lets Hibernate skip dirty checking.

## Security
- Every query scoped by `user_id` from the token. A vs B test: B's summary never includes A's money.
- Range capped at 366 days; `period` is an enum; timezone comes from the stored, validated profile, never from the request.
- Logging: DEBUG `userId`, `period` only. No amounts.

## Logging
DEBUG: summary computed (`userId`, `period`, query time ms). No INFO (read endpoint, frequent).

## Tests
`ReportIntegrationTest` (Testcontainers):
- `summary_countsOnlyIncomeAndExpense_notTransfers`
- `summary_ignoresDeletedTransactions`
- `summary_previousPeriod_andChangePercent` (and `null` when previous is 0)
- `summary_usesUserTimezone_forMonthBoundaries` (Asia/Kolkata, transaction at 18:45Z on the last day of the month)
- `summary_weekStartsOnUsersPreference` (SUNDAY vs MONDAY)
- `expenseByCategory_sortedWithPercent_andOtherBucketAfterEight`
- `expenseByCategory_keepsArchivedCategoryNames`
- `trend_daily_hasEveryDay_includingEmpty`, `trend_yearly_isMonthly`
- `recent_isFiveNewest`
- `custom_validation_returns400` (missing dates, from > to, > 366 days, from on THIS_MONTH)
- `emptyUser_allZeros_noNullPointer`
- `otherUser_seesOnlyOwnNumbers`

`ReportPeriodTest` (unit, fixed `Clock`): every period type, previous periods, Dec→Jan year roll, leap
February, week start variants.

## Checks
1. `./mvnw -q verify` (Docker running).
2. `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`, health UP (no migration this step).
3. Manual steps.

## Manual test
1. Use the user from step 011 (or register and add Cash 1000, a few expenses in 2 categories, an income, a transfer).
2. `GET /reports/summary` → totals exclude the transfer; categories sorted; `trend.points` has every day of the month.
3. `GET /reports/summary?period=CUSTOM&from=2026-12-01&to=2026-12-15` → 200; `from=2026-12-20&to=2026-12-01` → 400 `INVALID_PERIOD`.
4. Delete one expense → its amount leaves the totals; restore → back.

## Git
Branch `feature/dashboard` from `main` (2a0a4c0). Commit as the user, no attribution. Push; PR text to clipboard.
