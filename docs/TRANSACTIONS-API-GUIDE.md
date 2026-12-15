# Transactions — Code-Level Guide

> Open in VS Code: `Ctrl+Shift+V`. Concepts in depth: `docs/learn/011-ledger-locks-idempotency-pagination.md`.
> Package: `backend/src/main/java/com/sm/spendly/transaction/`
> Migration: `V7__create_transactions.sql`

---

## 1. What a transaction is

One money movement. Release 1 has three kinds:

| Kind | Example | Balance effect | Category | Counts in reports |
|---|---|---|---|---|
| `INCOME` | Salary into HDFC | account **+** amount | required, INCOME | yes, income |
| `EXPENSE` | Lunch paid by cash | account **−** amount | required, EXPENSE | yes, expense |
| `TRANSFER` | HDFC → Cash, or paying the card bill | source **−**, destination **+** | none | **no** |

`amount` is always positive; the kind gives the direction. `TransactionKind.REPORTABLE = {INCOME, EXPENSE}`
is the single rule the dashboard (step 012) uses.

Credit card, no special code: an expense on the card makes its balance more negative
(owe more); a transfer bank → card brings it back towards 0.

---

## 2. Files

| File | Role |
|---|---|
| `entity/Transaction.java` | Row of `transactions`. `kind`, `userId`, `idempotencyKey`, `requestHash` are `updatable = false`. Accounts/category are plain UUIDs. |
| `entity/TransactionKind.java` | `INCOME`, `EXPENSE`, `TRANSFER`; `REPORTABLE`; `categoryKind()` (INCOME→INCOME, EXPENSE→EXPENSE, TRANSFER→null). |
| `repository/TransactionRepository.java` | `findByIdAndUserId`, `findForUpdate` (`FOR UPDATE`), `findByUserIdAndIdempotencyKey`, `reassignCategory` (bulk UPDATE). Extends `JpaSpecificationExecutor`. |
| `repository/TransactionSpecs.java` | One `Specification` per list filter + the cursor condition. |
| `service/TransactionService.java` | create / get / list / update / delete / restore. Owns `@Transactional`. |
| `service/BalanceEffects.java` | The money rule as code: `of`, `negate`, `difference`. Sorted maps (lock order). |
| `service/IdempotencyHash.java` | SHA-256 of the canonical request. |
| `service/TransactionCursor.java` | `(occurredAt, id)` ⇄ base64url text. |
| `service/TransactionCategoryListener.java` | Listens to `CategoryReplacedEvent`, moves transactions to the replacement. |
| `dto/*` | `CreateTransactionRequest`, `UpdateTransactionRequest`, `TransactionResponse`, `TransactionFilter`. |
| `mapper/TransactionMapper.java` | MapStruct; `amount` through `Money.forDisplay`. |
| `controller/TransactionController.java` | 6 endpoints. |

Changed elsewhere:

| File | Change |
|---|---|
| `account/service/AccountService.java` | `applyBalanceChanges(userId, SortedMap)`; `delete` → 409 `ACCOUNT_HAS_TRANSACTIONS` via the FK. |
| `category/service/CategoryService.java` | `delete` publishes `CategoryReplacedEvent`; 409 `CATEGORY_IN_USE` via the FK. |
| `category/event/CategoryReplacedEvent.java` | The event record. |
| `common/web/CursorPage.java` | `{ items, nextCursor }`. |
| `common/exception/ErrorCode.java` | 7 new codes. |
| `common/exception/GlobalExceptionHandler.java` | Missing header → `INVALID_PARAMETER`; body field names kept when method validation runs. |

Dependency direction: `transaction → account, category, user`. Never the reverse (the
category → transaction direction goes through the event).

---

## 3. Table `transactions`

| Column | Type | Notes |
|---|---|---|
| `id` | UUID | v7 from Java |
| `user_id` | UUID FK users **CASCADE** | owner |
| `kind` | TEXT | CHECK in (INCOME, EXPENSE, TRANSFER) |
| `amount` | NUMERIC(19,4) | CHECK > 0 |
| `account_id` | UUID FK accounts (NO ACTION) | source / the account |
| `destination_account_id` | UUID FK accounts (NO ACTION) | transfers only |
| `category_id` | UUID FK categories (NO ACTION) | income/expense only |
| `occurred_at` | TIMESTAMPTZ | when it happened (UTC instant) |
| `note` | TEXT | 1–500 or NULL |
| `idempotency_key` | TEXT | `^[A-Za-z0-9_-]{8,64}$` |
| `request_hash` | TEXT | 64 hex chars |
| `deleted_at` | TIMESTAMPTZ | NULL = live |
| `created_at`, `updated_at` | TIMESTAMPTZ | |

`transactions_shape` CHECK: TRANSFER ⇒ destination set, ≠ account, no category; else no
destination, category set. The service checks the same first to give nice 422s; the CHECK
guarantees it even for bugs.

Indexes and the query each serves:

| Index | Serves |
|---|---|
| `UNIQUE (user_id, idempotency_key)` | idempotency lookup + race guard |
| `(user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL` | the list + cursor |
| `(account_id, occurred_at DESC)` | account filter, FK check on account delete |
| `(destination_account_id) WHERE NOT NULL` | transfers in, FK check |
| `(category_id) WHERE NOT NULL` | category filter, FK check, bulk reassign |

---

## 4. Endpoints

All need `Authorization: Bearer …`. All scoped to the token's user; anybody else's id → 404.

### 4.1 `POST /api/v1/transactions` — record

Header `Idempotency-Key` (required). Body:

```json
{ "kind": "EXPENSE", "amount": "250", "accountId": "…", "categoryId": "…",
  "occurredAt": "2026-12-15T07:30:00Z", "note": "Lunch" }
```

Flow: idempotency check → shape rules → date bounds (2000-01-01 … now + 1 day, cut to µs) →
account(s) active and mine → category active, mine, right kind → `INSERT` (flush now) →
`applyBalanceChanges` → 201.

Response:

```json
{ "id": "…", "kind": "EXPENSE", "amount": "250.00", "accountId": "…",
  "destinationAccountId": null, "categoryId": "…", "occurredAt": "2026-12-15T07:30:00Z",
  "note": "Lunch", "createdAt": "…", "updatedAt": "…" }
```

**Idempotency for the app:** generate a UUID when the user taps Save; reuse it for every retry
of *that* save; new tap = new UUID. A retry returns the original (201, same id).

Errors: 400 `VALIDATION_FAILED` / `INVALID_PARAMETER` (no header) · 404 `ACCOUNT_NOT_FOUND`,
`CATEGORY_NOT_FOUND` · 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` (retry) · 422 `CATEGORY_REQUIRED`,
`TRANSFER_FIELDS_INVALID`, `TRANSFER_SAME_ACCOUNT`, `CATEGORY_KIND_MISMATCH`, `ACCOUNT_ARCHIVED`,
`CATEGORY_ARCHIVED`, `IDEMPOTENCY_KEY_REUSED`.

### 4.2 `GET /api/v1/transactions` — list

| Param | Meaning |
|---|---|
| `from`, `to` | `YYYY-MM-DD`, inclusive days **in the user's timezone** |
| `accountId` | money out of **or into** that account |
| `categoryId`, `kind` | exact match |
| `q` | note contains (any case), ≤ 100 chars, `%`/`_` literal |
| `limit` | 1–100, default 50 |
| `cursor` | `nextCursor` from the previous page |

```json
{ "items": [ … newest first … ], "nextCursor": "MjAyNi0xMi0xNVQwNzozMDowMFp8MDE5…" }
```

`nextCursor: null` = last page. Errors: 400 `INVALID_PARAMETER` (bad cursor, `from > to`, bad
kind/date), 400 `VALIDATION_FAILED` (limit out of range, q too long).

**User value:** the transactions screen, account history (`accountId`), category drill-down
(`categoryId` + month), search (`q`). Infinite scroll = follow `nextCursor`.

### 4.3 `GET /api/v1/transactions/{id}`

200 or 404 `TRANSACTION_NOT_FOUND` (also when deleted).

### 4.4 `PATCH /api/v1/transactions/{id}` — edit

```json
{ "amount": "300", "accountId": "…", "destinationAccountId": "…", "categoryId": "…",
  "occurredAt": "…", "note": "" }
```

Any subset. `note: ""` removes the note. `kind` can't change (delete and re-create).
Balances move by **new effect − old effect**:

| Edit | Balance moves |
|---|---|
| expense 250 → 300 on Cash | Cash −50 |
| expense Cash → HDFC | Cash +250, HDFC −250 |
| transfer destination Cash → Wallet | Cash −1000, Wallet +1000 |
| note only | nothing |

A **newly chosen** account/category must be active; the existing one may be archived.
Row locked (`FOR UPDATE`) during the edit.

### 4.5 `DELETE /api/v1/transactions/{id}` — delete (undoable)

Sets `deleted_at`, reverses the effect. 204. Again → 204, nothing changes.

### 4.6 `POST /api/v1/transactions/{id}/restore` — undo

Clears `deleted_at`, re-applies the effect. 200 with the transaction. Works even if the
account/category was archived meanwhile.

**App pattern:** after delete, show a snackbar "Deleted · Undo" for ~5 s; Undo calls restore.

### 4.7 Changed: account and category delete

- `DELETE /accounts/{id}` with any transaction (even deleted ones) → 409 `ACCOUNT_HAS_TRANSACTIONS`. Archive instead.
- `DELETE /categories/{id}` in use → 409 `CATEGORY_IN_USE`; with `?replaceWith=` → transactions move, then delete (one DB transaction).

---

## 5. Example: balances through a day

Start: Cash 1000, HDFC 50000, Card 0.

| Step | Request | Cash | HDFC | Card |
|---|---|---|---|---|
| 1 | EXPENSE 250 Cash, Food | 750 | 50000 | 0 |
| 2 | same request, same key (retry) | 750 | 50000 | 0 |
| 3 | EXPENSE 3000 Card, Shopping | 750 | 50000 | −3000 (owe 3000) |
| 4 | TRANSFER 3000 HDFC → Card (pay bill) | 750 | 47000 | 0 |
| 5 | PATCH step 1 amount 300 | 700 | 47000 | 0 |
| 6 | DELETE step 1 | 1000 | 47000 | 0 |
| 7 | restore step 1 | 700 | 47000 | 0 |

Net worth after step 7: 700 + 47000 − 0 = 47700. Expense for reports: 300 + 3000 = 3300
(step 4 is a transfer, not counted).

---

## 6. Ledger check (rebuild query)

Every account must satisfy:

```sql
current_balance = opening_balance
  + Σ over live transactions touching it of
      INCOME: +amount | EXPENSE: −amount | TRANSFER: −amount if source, +amount if destination
```

The full SQL is `LEDGER_MISMATCHES` in `TransactionConcurrencyAndLedgerTest`; the test runs it
after every step of an 80-step random mix of create/edit/delete/restore.

---

## 7. Logging

| Event | Level | Fields |
|---|---|---|
| created | INFO | userId, transactionId, kind |
| replayed (idempotent) | INFO | userId, transactionId |
| updated / deleted / restored | INFO | userId, transactionId |
| category reassigned | INFO | userId, from, to, count |
| idempotency race | WARN | userId |
| balance deltas | DEBUG | userId, accountIds |

Never logged: amount, note, the idempotency key value.

---

## 8. Tests

| Class | Count | Covers |
|---|---|---|
| `TransactionIntegrationTest` | 24 | every endpoint, rules, idempotency, filters (incl. timezone boundary), cursor paging with ties, delete/restore, account/category delete, user delete, A vs B |
| `TransactionConcurrencyAndLedgerTest` | 6 | 20 parallel expenses; 30 two-way transfers (no deadlock); 10 parallel deletes; 10 parallel edits; 10 parallel same-key creates; 80-step random ledger check |
| `TransactionHelpersTest` | 6 | effects, difference, negate, hash, cursor round-trip and garbage |

---

## 9. Quick reference

| Method | Path | Success |
|---|---|---|
| POST | `/api/v1/transactions` (+ `Idempotency-Key`) | 201 |
| GET | `/api/v1/transactions?from&to&accountId&categoryId&kind&q&limit&cursor` | 200 page |
| GET | `/api/v1/transactions/{id}` | 200 |
| PATCH | `/api/v1/transactions/{id}` | 200 |
| DELETE | `/api/v1/transactions/{id}` | 204 |
| POST | `/api/v1/transactions/{id}/restore` | 200 |

---

## 10. Try it in Swagger

1. Start dev, register, Authorize. Create Cash (1000), HDFC (50000), Card (CREDIT_CARD).
2. `GET /categories?kind=EXPENSE` → copy Food id.
3. `POST /transactions`, header `test-key-0001`, expense 250 Cash Food → Cash 750.
4. Same again → same id, Cash still 750. Amount 300 with the same key → 422.
5. Transfer HDFC → Card 5000 (new key).
6. PATCH amount 300 → Cash 700; DELETE → 1000; restore → 700.
7. `GET /transactions?limit=1` → follow `nextCursor`.
8. `DELETE /accounts/{Cash}` → 409; `DELETE /categories/{Food}` → 409; with `?replaceWith={Groceries}` → 204.
