# 011 — The ledger: atomic balances, locks, idempotency, cursor pagination

> Open in VS Code: `Ctrl+Shift+V`. Builds on note 009 (atomic `adjustBalance`, `updatable = false`)
> and note 010 (MapStruct, propagation REQUIRED).

## 1. The concept

A **transaction row is the truth**; `accounts.current_balance` is a cache of
`opening_balance + Σ effect(live transactions)`. Every write changes the row **and** the
balances inside **one database transaction**, so they can never disagree.

Five problems this step solves:

| Problem | What goes wrong | Fix |
|---|---|---|
| Row saved, balance not (or reverse) | Numbers drift forever | One `@Transactional`; `AccountService.applyBalanceChanges` **joins** it (REQUIRED) |
| Two writers on one balance | Lost update | Atomic `SET current_balance = current_balance + :delta` (note 009) |
| Transfers A→B and B→A at once | **Deadlock** | Apply deltas in **sorted account-id order** (`TreeMap`) |
| Two edits/deletes of one transaction | Reversal applied twice | `SELECT … FOR UPDATE` on the transaction row (`@Lock(PESSIMISTIC_WRITE)`) |
| Phone retries "Save" after a timeout | Expense posted twice | **Idempotency-Key** header + unique index |

## 2. Under the hood

### 2.1 The effect rule — `BalanceEffects`

```java
INCOME   -> { account: +amount }
EXPENSE  -> { account: -amount }
TRANSFER -> { account: -amount, destination: +amount }
```

- create → apply `effect`
- edit → apply `difference(before, after)` (after − before; zeros dropped)
- delete → apply `negate(effect)`; restore → apply `effect`

One function = one place where the money rule lives. Credit cards need no special case:
an expense makes the card more negative (owe more), a transfer into it pays it down.

### 2.2 Why a deadlock could happen, and the fix

`UPDATE accounts … WHERE id = A` takes a **row lock on A until commit**.

```
T1 (A→B): lock A ........ wants B (held by T2) → waits
T2 (B→A): lock B ........ wants A (held by T1) → waits     ← cycle = deadlock
```

Postgres detects it after ~1 s and kills one (`deadlock detected`, a 500). With both
transactions locking in the **same order** (sorted ids), T2 waits for A *before* taking B,
so there is no cycle. `BalanceEffects` returns a `TreeMap`; `applyBalanceChanges` iterates it
in order. `TransactionConcurrencyAndLedgerTest.parallelTransfersBothWays_noDeadlock_balancesExact`
proves it with 30 threads.

### 2.3 Pessimistic lock on the transaction row

```java
@Lock(LockModeType.PESSIMISTIC_WRITE)
@Query("select t from Transaction t where t.id = :id and t.userId = :userId")
Optional<Transaction> findForUpdate(UUID id, UUID userId);
```

Hibernate appends `FOR UPDATE`. A second edit/delete of the same row **blocks** at this
SELECT until the first commits, then reads the fresh row. Without it: two parallel deletes
both see `deleted_at = null`, both reverse → the balance moves twice.

Why pessimistic and not `@Version` (optimistic)? Optimistic makes the loser fail with a
conflict and the app must retry. Here waits are milliseconds and correctness is simple, so
waiting is friendlier.

Lock order everywhere: **transaction row first, then account rows in id order** → still no cycles.

### 2.4 The `clearAutomatically` detail

`adjustBalance` is `@Modifying(flushAutomatically = true, clearAutomatically = true)`:
before the UPDATE it **flushes** pending entity changes, after it **clears** the
persistence context. So the service always:

1. changes the `Transaction` entity,
2. `repository.flush()` (or lets `adjustBalance` flush),
3. applies balance deltas (context cleared → our object is now *detached*),
4. maps the detached object to the response. Safe: only plain columns, nothing lazy.

That is also why `Transaction` stores `accountId`/`categoryId` as UUIDs, not `@ManyToOne`.

### 2.5 Idempotency

```
POST /transactions   Idempotency-Key: 3f2c…   body B
```

1. `findByUserIdAndIdempotencyKey` → found? compare `request_hash` (SHA-256 of a canonical
   text of B: `"250"` and `"250.00"` hash the same) → same: return the stored row; different: 422.
2. Not found → insert with `saveAndFlush`.
3. Two identical requests at the same instant both pass step 1. The **unique index**
   `(user_id, idempotency_key)` makes the second INSERT wait for the first, then fail →
   `ConstraintNames.of(ex)` → 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS`. The app retries and hits step 1.

The pattern again: **pre-check for the friendly path, unique index for the race** (same as
account/category names).

### 2.6 Specifications (dynamic WHERE)

```java
List<Specification<Transaction>> where = [ownedBy(user), notDeleted(), …only filters sent…];
repository.findBy(Specification.allOf(where), q -> q.sortBy(NEWEST_FIRST).limit(limit + 1).all());
```

A `Specification` is a lambda `(root, query, cb) -> Predicate`. Hibernate's Criteria API
turns the combined predicates into one SQL statement. Spring Data JPA **4** API:
`Specification.allOf(...)`, `findBy(spec, fluentQuery)` (`where(...)` is deprecated).

Why not `(:accountId is null or t.accountId = :accountId)` in JPQL? Postgres can't infer the
type of a null parameter ("could not determine data type of parameter $1") and the planner
can't use indexes well for "maybe" conditions.

### 2.7 Keyset (cursor) pagination

Order `occurred_at DESC, id DESC`. Next page = rows **after** the last one seen:

```sql
WHERE … AND (occurred_at < :at OR (occurred_at = :at AND id < :id))
ORDER BY occurred_at DESC, id DESC LIMIT 51
```

- The index `(user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL` serves it directly:
  page 500 costs the same as page 1. `OFFSET 25000` reads and discards 25 000 rows.
- New rows inserted between page loads don't shift anything (no duplicates/gaps).
- `id` breaks ties for equal times.
- `limit + 1` rows: if the extra exists → `nextCursor`. No `COUNT(*)`.
- `occurredAt` is truncated to **microseconds** on save (Postgres precision), so the cursor's
  instant matches the stored one exactly.

### 2.8 Dates in the user's timezone

`?from=2026-12-01&to=2026-12-01` for a user in `Asia/Kolkata`:

```java
from.atStartOfDay(zone).toInstant()          // 2026-11-30T18:30:00Z  (>=)
to.plusDays(1).atStartOfDay(zone).toInstant() // 2026-12-01T18:30:00Z  (<)
```

Half-open interval `[start, nextStart)`: no `23:59:59.999` edge cases.

### 2.9 Application events (breaking a dependency cycle)

`TransactionService → CategoryService` (to validate categories). Category delete with
replacement needs transactions moved — `CategoryService → TransactionService` would be a
**cycle**, which Spring Boot refuses at startup (`spring.main.allow-circular-references=false`).

```java
// CategoryService
events.publishEvent(new CategoryReplacedEvent(userId, oldId, newId));
// transaction/service/TransactionCategoryListener
@EventListener @Transactional(propagation = MANDATORY)
void onCategoryReplaced(CategoryReplacedEvent e) { repository.reassignCategory(...); }
```

`publishEvent` calls listeners **synchronously, same thread**, so the listener runs inside the
delete's transaction; a failure rolls everything back. `MANDATORY` = "must already be in a
transaction, else throw". (`@TransactionalEventListener` would run *after commit* — wrong here.)

### 2.10 FK `NO ACTION` as the "in use" guard

`transactions.account_id → accounts` with the default `ON DELETE NO ACTION`. `AccountService.delete`
just deletes and `flush()`es; an FK violation → constraint name → 409 `ACCOUNT_HAS_TRANSACTIONS`.
Same for categories (`CATEGORY_IN_USE`). No cross-feature query, no race.

`NO ACTION` vs `RESTRICT`: both refuse, but `NO ACTION` checks at **end of statement**.
Deleting a user cascades to accounts **and** transactions in one statement; by the end nothing
references the accounts → passes. `RESTRICT` checks immediately → user deletion would fail.
Test: `deletingTheUser_withTransactions_works`.

## 3. Request walk-through: `POST /api/v1/transactions`

1. `RequestIdFilter` → `BearerTokenAuthenticationFilter` (JWT, note 005).
2. `TransactionController.create`: method validation checks `@Pattern` on the header and
   `@Valid` on the body (`@DecimalMin`, `@Digits`, `@Size`).
3. `TransactionService.create` — proxy opens **T1**:
   - `findByUserIdAndIdempotencyKey` (SELECT)
   - `requireShape`, `checkedOccurredAt`
   - `AccountService.requireActiveAccount` (joins T1, SELECT accounts)
   - `CategoryService.requireActiveCategory` (joins T1, SELECT categories)
   - `saveAndFlush` → `INSERT INTO transactions …`
   - `AccountService.applyBalanceChanges` (joins T1) → `UPDATE accounts SET current_balance = current_balance - 250 …`
   - map → `TransactionResponse`
4. Proxy commits T1: row + balance together.
5. Jackson writes `amount` as `"250.00"` (note 009).

## 4. Why this design (rejected alternatives)

| Rejected | Why |
|---|---|
| Compute balance with `SUM` on every read | Slow at scale; the cache + ledger check gives both speed and correctness |
| `@ManyToOne Account account` | Lazy loading, N+1 in lists, detached-proxy errors after `clearAutomatically` |
| `@Version` on Transaction | Loser must retry; pessimistic wait is simpler here |
| OFFSET pagination | Slow deep pages, duplicates/gaps when data changes |
| Idempotency table separate from transactions | Extra table and cleanup; the key belongs to the row it created |
| `@Lazy` injection to break the cycle | Hides the cycle; events make the direction explicit |
| Hard delete of transactions | No undo |

## 5. Common mistakes

- Calling `adjustBalance` **before** changing the entity → the clear detaches it and the change is lost (or written late).
- Iterating a `HashMap` of deltas → random lock order → occasional deadlocks under load.
- Forgetting `FOR UPDATE` on edit/delete → double reversal under concurrent taps.
- Comparing amounts with `equals` (`250` vs `250.00`) → use `compareTo`/`signum`.
- `LocalDate.now()` or UTC midnight for "today" → wrong day for Indian users before 05:30.
- Building LIKE patterns without escaping `%` and `_`.
- `RESTRICT` FKs → can't delete a user anymore.

## 6. Try it

1. In `BalanceEffects.of`, replace `new TreeMap<>()` with `new HashMap<>()` and run
   `TransactionConcurrencyAndLedgerTest` a few times. Watch for `deadlock detected`. Revert.
2. Remove `@Lock(PESSIMISTIC_WRITE)` from `findForUpdate`, run
   `parallelDeletesOfOneTransaction_reverseItOnce`. The wallet ends above 1000. Revert.
3. In Neon:
   ```sql
   EXPLAIN ANALYZE SELECT * FROM transactions
   WHERE user_id = '<id>' AND deleted_at IS NULL
   ORDER BY occurred_at DESC, id DESC LIMIT 51;
   ```
   Look for `Index Scan using transactions_user_occurred_idx` and no `Sort` node.
4. Run the ledger query from `TransactionConcurrencyAndLedgerTest.LEDGER_MISMATCHES` for your
   user: it must return no rows.
