# Reports — Dashboard Summary Guide

> `Ctrl+Shift+V`. Concepts: `docs/learn/012-aggregates-native-queries-time-zones.md`.
> Package: `backend/src/main/java/com/sm/spendly/report/`. No migration (reads `transactions`).

## 1. Files

| File | Role |
|---|---|
| `report/controller/ReportController.java` | `GET /api/v1/reports/summary` |
| `report/service/ReportService.java` | Builds the response: dates, totals, % change, slices, trend, recent |
| `report/service/ReportPeriod.java` | Period → days → instants, in the user's timezone; previous period |
| `report/dto/PeriodType.java` | `TODAY, THIS_WEEK, THIS_MONTH, LAST_MONTH, THIS_YEAR, CUSTOM` |
| `report/dto/SummaryResponse.java` | Response + nested records |
| `transaction/repository/TransactionRepository.java` | `totalsByKind`, `totalsByCategory` (JPQL), `trend` (native) |
| `transaction/service/TransactionService.java` | `reportTotals`, `reportByCategory`, `reportTrend` |
| `transaction/dto/KindTotal, CategoryTotal, TrendTotal` | Projections |
| `common/config/ClockConfig.java` | `Clock` bean |

Dependency: `report → transaction, category, user`. The report feature never touches a repository of another feature.

## 2. The endpoint

`GET /api/v1/reports/summary?period=THIS_MONTH` (default)
`GET /api/v1/reports/summary?period=CUSTOM&from=2026-12-01&to=2026-12-15`

| Period | Range (user's days) | Previous |
|---|---|---|
| `TODAY` | today | yesterday |
| `THIS_WEEK` | week containing today, from the user's `weekStart` | the week before |
| `THIS_MONTH` | 1st – last day of this month | the whole month before |
| `LAST_MONTH` | the whole previous month | the month before that |
| `THIS_YEAR` | Jan 1 – Dec 31 | last year |
| `CUSTOM` | `from` – `to`, inclusive, ≤ 366 days | same number of days right before `from` |

## 3. Response (example)

User: Cash, HDFC. This month: Salary 85000 (income), Groceries 1200, Food 250 (expenses), transfer 5000 HDFC → Cash.

```json
{
  "period":   { "type": "THIS_MONTH", "from": "2026-12-01", "to": "2026-12-31" },
  "previous": { "from": "2026-11-01", "to": "2026-11-30" },
  "currency": "INR",
  "totals":         { "income": "85000.00", "expense": "1450.00", "net": "83550.00" },
  "previousTotals": { "income": "0.00", "expense": "0.00", "net": "0.00" },
  "change": { "incomePercent": null, "expensePercent": null, "netPercent": null },
  "expenseByCategory": [
    { "categoryId": "…", "name": "Groceries", "icon": "shopping-cart", "color": "#84CC16", "amount": "1200.00", "percent": 82.8 },
    { "categoryId": "…", "name": "Food & Dining", "icon": "fork-knife", "color": "#F97316", "amount": "250.00", "percent": 17.2 }
  ],
  "incomeByCategory": [ { "name": "Salary", "amount": "85000.00", "percent": 100.0, … } ],
  "trend": { "unit": "DAY", "points": [ { "date": "2026-12-01", "income": "0.00", "expense": "0.00" }, … up to today ] },
  "recent": [ … 4 TransactionResponse, newest first, transfer included … ]
}
```

The 5000 transfer is **not** in totals (it is in `recent`). `change` is `null` because last month had 0.

| Field | App use |
|---|---|
| `totals` | the three headline numbers |
| `change` | "▲ 14.8% vs last month" badges; hide when null |
| `expenseByCategory` | donut + legend (name, icon, color, %) |
| `trend` | bar/line chart, one bar per day (or month) |
| `recent` | "Recent transactions" list |

## 4. Rules

- Only `INCOME` and `EXPENSE`; deleted transactions excluded. Same WHERE in all three queries.
- Days and weeks in the user's timezone and week start (profile settings).
- Top 8 categories + one `Other` row (`categoryId: null`).
- Trend: daily when the range ≤ 62 days, else monthly; no gaps; stops at today.
- Percent change = (current − previous) / |previous| × 100, 1 decimal; `null` if previous is 0.
- Archived categories keep their name in the breakdown.

## 5. Errors

| Status | Code | When |
|---|---|---|
| 400 | `INVALID_PERIOD` | CUSTOM without both dates, `from > to`, > 366 days, dates on a non-CUSTOM period |
| 400 | `INVALID_PARAMETER` | unknown `period`, badly formatted date |
| 401 | `UNAUTHENTICATED` | no/expired token |

## 6. Tests

`ReportIntegrationTest` (14): transfers excluded, deleted excluded, previous period + %, timezone
boundaries (Asia/Kolkata), THIS_MONTH with a transaction made now, top-8 + Other, archived names,
daily trend with empty days, monthly trend, recent 5, bad periods, empty user, A vs B, 401.
`ReportPeriodTest` (9): every period type, week starts, Jan rollover, leap February, custom
previous, validation, instants, percent change.

## 7. Try it

1. Swagger → Reports → `GET /reports/summary` (default THIS_MONTH).
2. Add an expense, call again: `totals.expense` and today's trend point grow.
3. Add a transfer: totals unchanged, it appears in `recent`.
4. `period=CUSTOM&from=2026-12-20&to=2026-12-01` → 400 `INVALID_PERIOD`.
