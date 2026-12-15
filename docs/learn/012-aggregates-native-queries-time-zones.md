# 012 — Aggregates, native queries and time zones

> `Ctrl+Shift+V`. Builds on note 011 (ledger, Specifications) and 009 (DTO projections, money as strings).

## 1. The concept

A dashboard is **sums over a date range**. Two rules make it correct:

1. **The database adds**, Java never loops over rows (AGENTS.md section 9). 10 000 transactions → one row per group comes back.
2. **Days are the user's days.** "December" for a user in India starts at `2026-11-30T18:30Z`, not `2026-12-01T00:00Z`.

And one product rule: only `INCOME` and `EXPENSE` count (`TransactionKind.REPORTABLE`). A transfer
moves your own money; counting it would double your "spending".

## 2. Under the hood

### 2.1 Aggregate JPQL + constructor projection

```java
@Query("""
    select new com.sm.spendly.transaction.dto.KindTotal(t.kind, sum(t.amount))
    from Transaction t
    where t.userId = :userId and t.deletedAt is null and t.kind in :kinds
      and t.occurredAt >= :from and t.occurredAt < :to
    group by t.kind""")
List<KindTotal> totalsByKind(...);
```

Hibernate sends `SELECT kind, SUM(amount) … GROUP BY kind` and calls `new KindTotal(...)` per
result row. No entities are loaded, nothing enters the persistence context. A kind with no rows
is simply missing, so `TransactionService.reportTotals` starts both kinds at 0.

`kinds` is passed as `TransactionKind.REPORTABLE`: the "income and expense only" rule exists once.

### 2.2 Native query + interface projection

JPQL can't say "convert this instant to Asia/Kolkata, then cut to the day". Postgres can:

```sql
select cast(date_trunc(:unit, t.occurred_at at time zone :zone) as date) as bucket,
       t.kind as kind, sum(t.amount) as total
from transactions t
where … group by 1, 2
```

- `occurred_at AT TIME ZONE 'Asia/Kolkata'`: `timestamptz` → the local wall-clock timestamp there.
- `date_trunc('day' | 'month', …)`: cut to the bucket start.
- `nativeQuery = true`: table and column names, not entity names. Lost: portability and
  compile-time checks of names (a typo fails at runtime → a test must run it).
- Result read through an **interface projection** `TrendRow { getBucket(); getKind(); getTotal(); }`:
  Spring Data creates an implementation at runtime that maps each getter to the column alias.

Rule of thumb: JPQL first; native only for features JPQL lacks (time zones, window functions,
`generate_series`), and keep the native query tiny.

### 2.3 Time-zone-correct periods — `ReportPeriod`

```java
LocalDate today = clock.instant().atZone(userZone).toLocalDate();   // the user's today
ReportPeriod p = ReportPeriod.resolve(THIS_MONTH, …, today, weekStart);
Instant start = p.from().atStartOfDay(zone).toInstant();           // >=
Instant end   = p.to().plusDays(1).atStartOfDay(zone).toInstant(); // <  (half-open)
```

- `LocalDate` = a calendar day with no zone. `Instant` = a point on the UTC time line.
  Convert **only** with an explicit `ZoneId`.
- Half-open `[start, end)`: no `23:59:59.999`; DST days (23/25 hours) are handled by
  `atStartOfDay(zone)` for free.
- Week start: `today.with(TemporalAdjusters.previousOrSame(weekStart))`.
- `Clock` is a bean (`ClockConfig`): code never calls `LocalDate.now()`; tests can pass a fixed clock.

### 2.4 Chart-ready shape

- **Every bucket present** (zeros included) up to today: no holes, and the rest of the month is not drawn as "spent nothing".
- **Top 8 + Other**: a readable donut.
- **`percent: null`** when the previous value is 0, never `Infinity`.
- Percent change divides by `|previous|`, so a net going from −1000 to −500 shows +50% (better).

### 2.5 Snapshots (a subtle one)

`@Transactional(readOnly = true)` does not freeze the data. Under Postgres **READ COMMITTED**
each SELECT sees what was committed when *that statement* started. A transaction saved between
the totals query and the category query could appear in one and not the other, in that single
response. `REPEATABLE READ` would give one snapshot for all queries; not worth it for a dashboard
that refreshes anyway. Know the trade-off.

## 3. Walk-through: `GET /api/v1/reports/summary?period=THIS_MONTH`

1. JWT filter → `ReportController.summary` → `ReportService.summary` (readOnly tx).
2. `UserService.getById` → zone `Asia/Kolkata`, weekStart, currency.
3. `ReportPeriod.resolve` → Dec 1–31; `previous()` → Nov 1–30.
4. `TransactionService.reportTotals` ×2 → 2 `GROUP BY kind` queries.
5. `CategoryService.list(includeArchived=true)` + `reportByCategory` → names + `GROUP BY kind, category_id`.
6. `reportTrend` → native `date_trunc` query; gaps filled in Java (31 tiny objects, not rows).
7. `TransactionService.list(limit 5)` → recent.
8. Jackson: money as strings, percents as numbers.

Six small indexed queries, no matter how many transactions exist.

## 4. Why this design

| Rejected | Why |
|---|---|
| Load all transactions and sum in Java | Memory and time grow with history |
| Report feature querying `transactions` itself | Breaks the layer rule; the transaction feature owns its table |
| App computes totals from the list | Two sources of truth; different rounding; misses paging |
| Bucketing in UTC | Wrong day for every user not in UTC |
| Cache in Redis now | Not needed yet; deferred to the Redis step |

## 5. Common mistakes

- `LocalDate.now()` (server zone) instead of the user's zone.
- `BETWEEN start AND end-of-day 23:59:59` → misses `23:59:59.5`.
- Forgetting `deleted_at IS NULL` or the kind filter in one of the queries → numbers disagree between widgets.
- `BigDecimal.divide` without scale → `ArithmeticException` on 1/3.
- Native query with entity field names (`occurredAt`) instead of columns (`occurred_at`).

## 6. Try it

1. Change your timezone (`PATCH /users/me {"timezone":"America/New_York"}`), add an expense at
   `…T03:00:00Z`, and see which day it lands on in `trend.points`.
2. `EXPLAIN ANALYZE` the totals query in Neon for your user; find `transactions_user_occurred_idx`.
3. Set `period=CUSTOM&from=2026-01-01&to=2026-12-31` and watch `trend.unit` switch to `MONTH`.
