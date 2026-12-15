# 011: Transactions (release 1 core)

Part of the approved roadmap `prompts/ROADMAP-2026-11-26.md`. Release 1 scope (user decision
2026-12-15): **transactions + funds (accounts)**, basic and clean. Credit-card statements, tags,
attachments, lend/borrow, recurring stay out.

Release 1 plan for today: **011 transactions** → **012 dashboard summary** → **013 deployment**
(each its own prompt and approval).

## Goal
A user records money movements: **income**, **expense**, **transfer**. Every movement updates
account balances in the same database transaction, can be edited, deleted (with undo), and
listed with filters and cursor pagination. A retried create never posts twice. Accounts and
categories that have transactions can no longer be hard-deleted without a plan.

## Skills read
`java-springboot`, `spring-data-jpa`, `postgresql-table-design` (+ `security-review` before finishing: it touches money).

## Code inspected
- `account/`: `AccountService` (`requireActiveAccount`, hard `delete`), `AccountRepository.adjustBalance`
  (`@Modifying(flushAutomatically, clearAutomatically)`, atomic `+ :delta`), `Account` (`current_balance updatable=false`).
- `category/`: `CategoryService.requireActiveCategory`, `delete(..., replaceWith)` (in-use check left for this step).
- `user/UserService.getById` → `UserResponse.timezone` (IANA).
- `common/`: `ErrorCode`, `GlobalExceptionHandler.codeFor` (no case for a missing **header** yet),
  `ConstraintNames`, `Money.forDisplay`, `JacksonConfig` (BigDecimal as JSON string), `BaseEntity` (UUIDv7).
- Migrations V1–V6. `users` → `accounts`/`categories` are `ON DELETE CASCADE`.

## Decisions

### Model
- **Kinds in release 1**: `INCOME`, `EXPENSE`, `TRANSFER`. DB CHECK allows only these; later
  steps add kinds with a new migration. `TransactionKind.REPORTABLE = {INCOME, EXPENSE}` is the
  one shared rule step 012 uses (transfers never count as income/expense).
- **Amount always positive**; the kind decides the sign. `> 0`, max 15 integer + 4 fraction digits.
- **Balance effect** (one function, `BalanceEffects.of(tx)` → `Map<accountId, delta>`):

  | Kind | account | destination |
  |---|---|---|
  | INCOME | + amount | – |
  | EXPENSE | − amount | – |
  | TRANSFER | − amount | + amount |

  Works for credit cards unchanged: spending on a card = expense → balance more negative (owe
  more); paying the bill = transfer bank → card.
- **Field rules by kind**:
  - INCOME / EXPENSE: `categoryId` required, category kind must match (`CATEGORY_KIND_MISMATCH`),
    `destinationAccountId` must be absent.
  - TRANSFER: `destinationAccountId` required and ≠ `accountId`, `categoryId` must be absent.
- **Kind is immutable** after create (same reasoning as category kind: flipping it rewrites
  reports). To change it, delete and re-create.
- **Accounts/category referenced by plain UUID columns** (like `userId` everywhere), no
  `@ManyToOne`: no lazy loading, no N+1, and the response carries ids only. The app already
  holds the account and category lists to draw names/icons.
- **occurredAt**: ISO-8601 instant, optional on create (default now). Bounded:
  not before `2000-01-01T00:00:00Z`, not more than 1 day in the future (scheduled future
  items belong to recurring, later). Truncated to microseconds (Postgres precision) so the
  pagination cursor is exact.
- **Note**: optional, max 500 chars, stripped; blank → null. **Never logged.**
- **Tags, attachments**: deferred (not release 1).

### Balance updates (the ledger)
- `current_balance` stays a cache changed only by `AccountService.applyBalanceChanges(userId, Map<UUID, BigDecimal>)`
  → `AccountRepository.adjustBalance`, inside the caller's transaction (propagation REQUIRED).
- **Create** applies the effect; **edit** applies `newEffect − oldEffect` per account;
  **delete** applies `−effect`; **restore** applies `+effect`. Zero deltas are skipped.
- **Deadlock rule**: deltas are applied in **sorted account-id order**. Two transfers A→B and B→A
  at the same moment then lock rows in the same order and can't deadlock.
- **Concurrent edits of one transaction**: write paths load it with
  `@Lock(PESSIMISTIC_WRITE)` (`SELECT … FOR UPDATE`). A second edit/delete waits, then sees the
  fresh row, so a reversal is never applied twice.
- A ledger check: integration test asserts `current_balance = opening_balance + Σ effects of
  non-deleted transactions` for every account after a mixed sequence (the "rebuild query").

### Soft delete + undo
- `DELETE /transactions/{id}` sets `deleted_at` and reverses the balance effect. 204.
  Deleting an already-deleted one → 204 no-op (idempotent).
- `POST /transactions/{id}/restore` clears `deleted_at` and re-applies the effect. 200.
  Restoring a live one → 200 no-op. Works even if the account/category was archived since (undo
  must not fail).
- Deleted transactions are invisible to `GET /{id}` (404) and the list. Purging old deleted
  rows is deferred (needs a scheduler).

### Idempotency
- `POST /transactions` **requires** header `Idempotency-Key` (8–64 chars `[A-Za-z0-9_-]`, the app
  sends a UUID per "Save" tap and reuses it on retry).
- Stored on the row: `idempotency_key` + `request_hash` (SHA-256 hex of the canonical request).
  Unique index `(user_id, idempotency_key)`.
- Same key + same body → returns the **stored** transaction, 201, no second post.
- Same key + different body → 422 `IDEMPOTENCY_KEY_REUSED`.
- Two identical requests racing: the unique index rejects the second → 409
  `IDEMPOTENCY_REQUEST_IN_PROGRESS`; the app retries and gets the stored one.
- Missing header → 400 `INVALID_PARAMETER` (handler gains a `MissingRequestValueException` case).

### Edit
- `PATCH /transactions/{id}`: `amount?`, `accountId?`, `destinationAccountId?` (transfers only),
  `categoryId?` (income/expense only), `occurredAt?`, `note?` (`""` clears it). Missing = unchanged.
- A **newly chosen** account/category must be active and the user's; ones already on the
  transaction may be archived (fixing a typo in an old transaction must work).

### List
- `GET /transactions?from=&to=&accountId=&categoryId=&kind=&q=&limit=50&cursor=`
  - `from`/`to`: `LocalDate` (`2026-12-01`), **inclusive**, interpreted in the **user's timezone**
    (Asia/Kolkata "Dec 1" = `2026-11-30T18:30Z` … ). `from > to` → 400.
  - `accountId` matches source **or** destination (a transfer shows in both accounts' history).
  - `q`: case-insensitive "contains" on note, 1–100 chars, `%`/`_` escaped.
  - `limit` 1–100, default 50.
  - Order: `occurred_at DESC, id DESC`. **Keyset (cursor) pagination**: `nextCursor` = base64url of
    `occurredAt|id` of the last item; next page = `WHERE (occurred_at, id) < (cursor)`. Fetch
    `limit + 1` rows to know if there is a next page. No `OFFSET`, no `COUNT(*)`.
  - Bad cursor → 400 `INVALID_PARAMETER`.
  - Response: `{ "items": [...], "nextCursor": "…" | null }` (generic `common/web/CursorPage<T>`).
- Dynamic filters built with **Spring Data JPA Specifications** (Criteria API), one predicate
  per filter that's present. Check the Spring Data JPA version in the pom: 4.x changed the
  `Specification` API; follow its docs, not memory.

### Accounts and categories with history
- New FKs on `transactions`: `account_id`, `destination_account_id` → `accounts`,
  `category_id` → `categories`, all **`ON DELETE NO ACTION`** (default), not `RESTRICT`.
  Why: deleting a **user** cascades to accounts and transactions in one statement; `NO ACTION`
  is checked at the **end** of the statement (after the cascade removed the transactions),
  `RESTRICT` immediately (would block deleting a user). Test proves user delete still works.
- **Account delete** with any transaction (even soft-deleted) → the FK rejects it →
  `AccountService.delete` flushes, catches the constraint name → 409 `ACCOUNT_HAS_TRANSACTIONS`
  ("archive it instead"). The database is the guard; no cross-feature call needed.
- **Category delete**:
  - without `replaceWith`, in use → FK → 409 `CATEGORY_IN_USE` (same technique).
  - with a valid `replaceWith` → `CategoryService` publishes a `CategoryReplacedEvent(userId, oldId, newId)`;
    `TransactionCategoryListener` (in `transaction/`) handles it **synchronously, in the same
    transaction**, and runs one bulk `UPDATE transactions SET category_id = :new WHERE user_id = :u AND category_id = :old`
    (deleted rows too). Then the category row is deleted. All or nothing.
  - Why an event and not a call: `TransactionService` already depends on `CategoryService`
    (`requireActiveCategory`). `CategoryService` → `TransactionService` would be a **dependency cycle**,
    which Spring Boot refuses at startup. The event inverts the arrow: category announces,
    transaction reacts.

## Files (all CLAUDE WRITES)
New `transaction/` package:
- `entity/Transaction.java`, `entity/TransactionKind.java`
- `repository/TransactionRepository.java` (+ `JpaSpecificationExecutor`), `repository/TransactionSpecs.java`
- `service/TransactionService.java`, `service/BalanceEffects.java`, `service/IdempotencyHash.java`,
  `service/TransactionCursor.java`, `service/TransactionCategoryListener.java`
- `dto/CreateTransactionRequest`, `UpdateTransactionRequest`, `TransactionResponse`, `TransactionFilter`
- `mapper/TransactionMapper.java` (MapStruct, `amount` via `Money.forDisplay`)
- `controller/TransactionController.java`

Changed:
- `db/migration/V7__create_transactions.sql`
- `account/service/AccountService.java` (`applyBalanceChanges`, delete → 409), `account/controller/AccountController.java` (409 doc)
- `category/service/CategoryService.java` (publish event, in-use 409), `category/event/CategoryReplacedEvent.java`, `category/controller/CategoryController.java` (doc)
- `common/web/CursorPage.java`
- `common/exception/ErrorCode.java`, `GlobalExceptionHandler.java` (missing header → `INVALID_PARAMETER`)
- Tests (below), `FlywayBaselineTest` (V7)
- `docs/learn/011-ledger-locks-idempotency-pagination.md`
- `docs/TRANSACTIONS-API-GUIDE.md` (code-level guide, same style as the other guides)

## API contract
| Endpoint | Body / params | Success | Errors |
|---|---|---|---|
| `POST /api/v1/transactions` | header `Idempotency-Key`; `{ kind, amount, accountId, destinationAccountId?, categoryId?, occurredAt?, note? }` | 201 | 400 `VALIDATION_FAILED`/`INVALID_PARAMETER`, 404 `ACCOUNT_NOT_FOUND`/`CATEGORY_NOT_FOUND`, 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS`, 422 `ACCOUNT_ARCHIVED`, `CATEGORY_ARCHIVED`, `CATEGORY_KIND_MISMATCH`, `CATEGORY_REQUIRED`, `TRANSFER_FIELDS_INVALID`, `TRANSFER_SAME_ACCOUNT`, `IDEMPOTENCY_KEY_REUSED` |
| `GET /api/v1/transactions` | `from? to? accountId? categoryId? kind? q? limit? cursor?` | 200 `CursorPage<TransactionResponse>` | 400 `INVALID_PARAMETER` |
| `GET /api/v1/transactions/{id}` | | 200 | 404 `TRANSACTION_NOT_FOUND` |
| `PATCH /api/v1/transactions/{id}` | `{ amount?, accountId?, destinationAccountId?, categoryId?, occurredAt?, note? }` | 200 | 400, 404, 422 (same rule codes) |
| `DELETE /api/v1/transactions/{id}` | | 204 | 404 |
| `POST /api/v1/transactions/{id}/restore` | | 200 | 404 |
| `DELETE /api/v1/accounts/{id}` (changed) | | 204 | + 409 `ACCOUNT_HAS_TRANSACTIONS` |
| `DELETE /api/v1/categories/{id}?replaceWith=` (completed) | | 204 | + 409 `CATEGORY_IN_USE` |

```json
TransactionResponse = {
  "id": "…", "kind": "EXPENSE", "amount": "250.00",
  "accountId": "…", "destinationAccountId": null, "categoryId": "…",
  "occurredAt": "2026-12-15T07:30:00Z", "note": "Lunch",
  "createdAt": "…", "updatedAt": "…"
}
```

New `ErrorCode`s: `TRANSACTION_NOT_FOUND` 404, `CATEGORY_REQUIRED` 422, `TRANSFER_FIELDS_INVALID` 422,
`TRANSFER_SAME_ACCOUNT` 422, `IDEMPOTENCY_KEY_REUSED` 422, `IDEMPOTENCY_REQUEST_IN_PROGRESS` 409,
`ACCOUNT_HAS_TRANSACTIONS` 409. (`CATEGORY_IN_USE` exists.)

## Database: `V7__create_transactions.sql`
```
transactions (
  id UUID PK, user_id UUID NOT NULL FK users ON DELETE CASCADE,
  kind TEXT NOT NULL CHECK (kind IN ('INCOME','EXPENSE','TRANSFER')),
  amount NUMERIC(19,4) NOT NULL CHECK (amount > 0),
  account_id UUID NOT NULL FK accounts,             -- NO ACTION
  destination_account_id UUID NULL FK accounts,     -- NO ACTION
  category_id UUID NULL FK categories,              -- NO ACTION
  occurred_at TIMESTAMPTZ NOT NULL,
  note TEXT NULL CHECK (length(note) BETWEEN 1 AND 500),
  idempotency_key TEXT NOT NULL CHECK (idempotency_key ~ '^[A-Za-z0-9_-]{8,64}$'),
  request_hash TEXT NOT NULL,
  deleted_at TIMESTAMPTZ NULL,
  created_at, updated_at TIMESTAMPTZ NOT NULL,
  CHECK shape: TRANSFER  → destination NOT NULL, category NULL, destination <> account
               otherwise → destination NULL, category NOT NULL
)
```
Indexes (each for a real query):
- `UNIQUE (user_id, idempotency_key)`: idempotency lookup + race guard.
- `(user_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL`: the main list and its keyset
  cursor (partial: deleted rows aren't listed).
- `(account_id, occurred_at DESC)`: account history filter + FK check on account delete.
- `(destination_account_id) WHERE destination_account_id IS NOT NULL`: transfers into an account
  + FK check.
- `(category_id) WHERE category_id IS NOT NULL`: category filter, FK check, bulk reassign.

## Spring concepts this step teaches
- **Multi-row atomic ledger updates** and **lock ordering** to avoid deadlocks.
- **Pessimistic locking**: `@Lock(LockModeType.PESSIMISTIC_WRITE)` → `SELECT … FOR UPDATE`.
- **Idempotency keys**: request hashing + a unique index as the race guard.
- **Spring Data JPA Specifications**: dynamic WHERE clauses with the Criteria API.
- **Keyset (cursor) pagination** vs OFFSET.
- **Application events**: `ApplicationEventPublisher` + synchronous `@EventListener` joining the
  publisher's transaction, used to break a dependency cycle.
- **FK `NO ACTION` vs `RESTRICT`**, and turning an FK violation into a 409.
- `@RequestHeader` with validation.

## Transactions (`@Transactional`)
- `create`, `update`, `delete`, `restore`: one read-write transaction each; the row insert/update
  and every `adjustBalance` commit together or roll back together. `AccountService.applyBalanceChanges`
  joins (REQUIRED).
- `get`, `list`: `readOnly = true`.
- `adjustBalance` clears the persistence context (`clearAutomatically`): after it, the loaded
  `Transaction` is detached. So the service changes the entity **first**, then applies balance
  deltas (the `flushAutomatically` writes the entity change), then maps the detached object
  (plain columns only, nothing lazy).
- Listener `@EventListener` (not `@TransactionalEventListener`): runs immediately inside the
  category delete's transaction, so a failure rolls back the delete too.
- Self-invocation: none; helpers that need no proxy are private/static.

## Security
- Every query scoped by `user_id` from the token; other user's ids → 404 (transaction, account,
  category, replacement).
- Input bounds: amount digits, note 500, q 100, limit 100, key 8–64, date bounds.
- Logs: ids and kind only. **Never** amount, note, or the idempotency key value.
- `security-review` skill run before finishing.

## Logging
- INFO: created (`userId`, `transactionId`, `kind`), idempotent replay (`userId`, `transactionId`),
  updated, deleted, restored, categories reassigned (`count`), account/category delete blocked.
- DEBUG: balance deltas applied (`accountId` list only).
- WARN: idempotency race caught by the unique index.

## Tests (Claude writes all; Testcontainers Postgres)
`TransactionIntegrationTest`:
- `createExpense_lowersBalance_returns201`
- `createIncome_raisesBalance`
- `createTransfer_movesBetweenAccounts`
- `creditCardExpense_increasesOwed_andPaymentTransferReducesIt` (summary liabilities)
- `sameIdempotencyKey_sameBody_returnsSameTransaction_postsOnce`
- `sameIdempotencyKey_differentBody_returns422`
- `missingIdempotencyKey_returns400`
- `ruleViolations_return422` (no category, category on transfer, same-account transfer, wrong category kind, archived account/category)
- `invalidInput_returns400` (amount 0/negative/too many decimals, note > 500, future date)
- `update_amountAndAccount_movesBalancesCorrectly`
- `update_keepsArchivedAccount_butRejectsNewArchivedOne`
- `delete_reversesBalance_andHidesIt`, `delete_twice_isNoOp`
- `restore_reappliesBalance`, `restore_live_isNoOp`
- `list_filtersByDateInUserTimezone` (Asia/Kolkata boundary)
- `list_filtersByAccount_includesTransfersIn`, `list_filtersByCategoryKindAndText`
- `list_paginatesWithCursor_noDuplicatesNoGaps` (same `occurredAt` ties)
- `list_badCursor_returns400`
- `accountWithTransactions_cannotBeDeleted_409`
- `categoryInUse_withoutReplacement_409_withReplacement_movesTransactions`
- `deletingUser_withTransactions_works` (NO ACTION check)
- `otherUser_cannotSeeOrTouch` (A vs B: get, patch, delete, restore, list, and using B's account/category in a create)

`TransactionLedgerTest`: random mix of create/edit/delete/restore → every account equals
opening + Σ effects (the rebuild query).

`TransactionConcurrencyTest`: 20 parallel expenses on one account → exact balance; parallel
A→B / B→A transfers → no deadlock, balances exact; parallel delete of the same transaction →
reversed once.

`BalanceEffectsTest`, `TransactionCursorTest`, `IdempotencyHashTest` (unit).

## Checks
1. `./mvnw -q verify` (Docker running).
2. `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`: Flyway applies V7 on Neon, health UP.
3. Manual steps below in Swagger.

## Manual test
1. Register, Authorize. Create account "Cash" opening 1000, "HDFC" opening 50000, "Card" CREDIT_CARD.
2. `GET /categories?kind=EXPENSE` → copy Food id.
3. `POST /transactions` with `Idempotency-Key: test-key-0001`, `{ "kind":"EXPENSE","amount":"250","accountId":<Cash>,"categoryId":<Food>,"note":"Lunch" }` → 201. `GET /accounts/<Cash>` → 750.00.
4. Send step 3 again, same key → 201, same id; Cash still 750.00.
5. Same key, amount 300 → 422 `IDEMPOTENCY_KEY_REUSED`.
6. Transfer 5000 HDFC → Card (new key) → HDFC 45000, Card +5000.
7. `PATCH` the lunch to 300 → Cash 700.00. `DELETE` it → Cash 1000.00. `restore` → 700.00.
8. `GET /transactions?from=<today>&to=<today>` → both listed, newest first. `?limit=1` → follow `nextCursor`.
9. `DELETE /accounts/<Cash>` → 409 `ACCOUNT_HAS_TRANSACTIONS`. `DELETE /categories/<Food>` → 409 `CATEGORY_IN_USE`; with `?replaceWith=<Groceries>` → 204, the lunch now shows Groceries.

## Git
Branch `feature/transactions` from `feature/categories` (the categories PR is not merged into
`main` yet; this branch stacks on it). Commit as the user, no attribution. Uncommitted docs
(`docs/*-GUIDE.md`, `docs/CODEBASE-WALKTHROUGH.md`, `docs/FOLDER-GUIDE.md`, the ROADMAP edit)
go in a separate first commit "Add code guides" on this branch.
