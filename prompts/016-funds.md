# 016: Funds API (release 1)

Release 1 scope (user decision 2026-12-15): **transactions + funds**. The Flutter app already
has Funds screens and offline sync built against a draft contract (the app's `009-funds.md`
section 6, pasted by the user on 2026-12-20). The live server has no `/funds` endpoints, so
every fund change fails to sync with 404. This step builds that contract on the backend.

## Goal
A user runs **funds**: a pot of money collected from people (contributors, identified by
phone) and spent on things (spends, with a reason). Examples: a festival collection, a
building maintenance pot, a trip kitty. The server stores contributors, contributions and
spends, and computes every total (collected, spent, balance, top contributors, spend by
reason). The app only shows them.

Funds are a **separate ledger**. A contribution or spend does not move any account and does
not appear in reports, budgets or AI insights (section 7 counts only INCOME and EXPENSE
transactions). The contract has no account field, so nothing to link today.

## Skills read
`java-springboot`, `spring-data-jpa`, `postgresql-table-design`, `postgresql-optimization`
(aggregates per page), `security-review` before finishing.

## Code inspected
- `transaction/`: `TransactionService` (idempotency by key + request hash, `saveAndFlush` + unique
  index race guard, soft delete/restore, `findForUpdate`, `checkedOccurredAt` bounds),
  `TransactionCursor` (keyset cursor, base64url), `TransactionController` (`Idempotency-Key`
  header with `@Pattern`, Swagger annotations), `UpdateTransactionRequest` (null = unchanged,
  `""` clears note).
- `account/AccountService`: `MAX_ACTIVE_ACCOUNTS` limit pattern → `*_LIMIT_REACHED` (422).
- `common/`: `ErrorCode`, `BusinessRuleException`, `ConflictException`, `NotFoundException`,
  `ConstraintNames`, `CursorPage`, `Money.forDisplay`, `JacksonConfig` (BigDecimal as string),
  `BaseEntity` (id **generated** as UUIDv7 by `@GeneratedValue`), `CurrentUser`.
- Migrations V1–V7.

## Answers to the app's questions
| # | Question | Decision |
|---|---|---|
| a | Client UUID `id` on create, idempotent by id | **Yes.** The body `id` is the primary key. Same id + same owner + same fields → 200 with the stored row. Same id + different fields → 422 `IDEMPOTENCY_KEY_REUSED`. Id that belongs to another user (or another fund for children) → 409 `ID_CONFLICT`, saying nothing about the owner. |
| b | `updatedSince` on lists | **Not in v1.** Lists are cheap (indexed, capped); the app refetches a fund's lists after its outbox drains. Can be added later without breaking the contract. |
| c | Hard caps | **100 funds** per user (open + closed, not deleted) → 422 `FUND_LIMIT_REACHED`. **500 contributors** per fund → 422 `CONTRIBUTOR_LIMIT_REACHED`. **10 000 entries** (contributions + spends, not deleted) per fund → 422 `ENTRY_LIMIT_REACHED`. Two new codes the app must know. |
| d | Soft-delete visibility | Deleted funds, contributions and spends never appear in lists, `GET /{id}`, or any sum. `GET` of a deleted row → 404. Restore brings it back into every sum. |

`Idempotency-Key` header: **accepted and validated** (same 8–64 pattern) on every write, but
not stored. Ids make creates idempotent; PATCH, close, reopen, delete, restore are idempotent by
nature (applying them twice gives the same state). No extra table.

## Decisions

### Model
- `funds`: user-owned. `name` 1–60, `target` optional (> 0), `note` ≤ 500, `status` OPEN | CLOSED,
  `deleted_at`.
- `fund_contributors`: belongs to a fund. `phone` (normalized), `name` optional 1–60. Unique on
  `(fund_id, phone)`. Hard-deleted (archive not offered in v1).
- `fund_contributions`: belongs to a fund and a contributor. `amount` > 0, `occurred_at`, `note` ≤ 500,
  `deleted_at`.
- `fund_spends`: belongs to a fund. `amount` > 0, `reason` 1–60, `occurred_at`, `note` ≤ 500, `deleted_at`.
- Every child table also stores `user_id` (denormalized) so each query is scoped by user directly
  and every table has its `user_id`-first index (section 8).

### Client-generated ids (the new concept)
`BaseEntity` generates ids. Fund entities need the **client's** id. New `common/persistence/
ClientIdEntity`: `@Id` assigned in the constructor (no `@GeneratedValue`), same equals/hashCode and
timestamps as `BaseEntity`, and implements Spring Data's `Persistable<UUID>` with a transient
`isNew` flag (true when built, false after `@PostLoad`/`@PostPersist`). Why: with an assigned id,
`save()` cannot tell new from existing, so it calls `merge()`, which runs an extra SELECT and, if a
row with that id exists, **silently overwrites it**. `Persistable.isNew()` makes `save()` call
`persist()`, so a duplicate id hits the primary key and fails loudly.

Create flow: `findById(id)` → exists: compare (owner, parent, fields) → 200 replay / 422 / 409.
Missing → `saveAndFlush`; a PK violation (two identical retries racing) → 409
`IDEMPOTENCY_REQUEST_IN_PROGRESS` (existing code, same as transactions). The app retries; the retry
takes the `findById` replay path.
The controller returns **201** for a fresh create and **200** for a replay (`ResponseEntity`).

### Totals (computed, not stored)
- `collected` = Σ live contributions, `spent` = Σ live spends, `balance` = collected − spent.
  **Balance may go negative** (organizer spent before collecting; with offline sync the order of
  arrival can't be enforced). No cached columns, so no lost-update risk.
- Fund list: one page of funds, then **one grouped query** for that page's ids
  (`... WHERE fund_id IN (:ids) GROUP BY fund_id`) for collected, spent, contributorCount and
  lastActivityAt. No N+1.
- `lastActivityAt` = latest `occurred_at` of a live contribution or spend; `null` when none.
- Summary: `targetProgress` = collected / target (scale 4, HALF_UP), `null` without a target, may
  exceed 1. `contributionCount`, `largestContribution` (`null` when none), `topContributors` (max 5,
  total desc, then name), `spendByReason` grouped by `lower(trim(reason))` showing the most recent
  spelling, `share` = total / spent (scale 4), sorted total desc.

### Phone
Strip spaces, dashes, dots, brackets. Must then match `^\+?[0-9]{7,15}$`, else 400 `INVALID_PHONE`.
Stored normalized. No country guessing (the app sends what the user typed or picked from contacts).
Phone is personal data: never logged.

### Closed funds
CLOSED funds are read-only: PATCH fund, and add/edit/delete/restore of contributors,
contributions and spends → 422 `FUND_CLOSED`. Close, reopen, delete, restore of the fund itself
still work. Close/reopen twice is a no-op (200).

### Delete and restore
- Fund delete: soft (`deleted_at`), children untouched; all child endpoints then 404
  `FUND_NOT_FOUND`. Restore re-enables everything. Purge is out of scope.
- Contribution and spend delete: soft, restore brings it back. Delete twice / restore live = no-op.
- Contributor delete: blocked by **live** contributions (409 `CONTRIBUTOR_HAS_CONTRIBUTIONS`).
  Their soft-deleted contributions are hard-deleted with them (undo of those is gone).

### Lists
- Funds: `?status=OPEN|CLOSED` optional, newest created first `(created_at DESC, id DESC)`.
- Contributors: `(created_at ASC, id ASC)` (stable; the app sorts by name or total locally).
  Each row carries `total`, `contributionCount`, `lastContributionAt` from one grouped query.
- Contributions: `?contributorId=` optional, `(occurred_at DESC, id DESC)`.
- Spends: `(occurred_at DESC, id DESC)`.
- All: `?limit=` 1–100 (default 50), `?cursor=`, response `{items, nextCursor}`.
- The keyset cursor moves from `transaction/service/TransactionCursor` to
  `common/web/InstantIdCursor` (public) so both features share it. Behaviour unchanged.

### Dates
`occurredAt` required on create, UTC instant, same bounds as transactions (2000-01-01 to now + 1 day),
truncated to microseconds. Bounds move to a shared `common/time/OccurredAtRules`.

## Files (all CLAUDE WRITES)
- `db/migration/V8__create_funds.sql`
- `common/persistence/ClientIdEntity.java`
- `common/web/InstantIdCursor.java` (moved from `TransactionCursor`), `common/time/OccurredAtRules.java`
- `common/validation/PhoneNumbers.java`
- `common/exception/ErrorCode.java` (+ codes below)
- `transaction/service/TransactionService.java`, `TransactionHelpersTest.java` (use the moved helpers only)
- `fund/entity/`: `Fund`, `FundStatus`, `FundContributor`, `FundContribution`, `FundSpend`
- `fund/repository/`: `FundRepository`, `FundContributorRepository`, `FundContributionRepository`,
  `FundSpendRepository`, projections `FundTotalsRow`, `ContributorTotalsRow`, `ReasonTotalRow`
- `fund/dto/`: `CreateFundRequest`, `UpdateFundRequest`, `FundResponse`, `FundSummaryResponse`
  (+ `TopContributor`, `ReasonTotal`), `CreateContributorRequest`, `UpdateContributorRequest`,
  `ContributorResponse`, `CreateContributionRequest`, `UpdateContributionRequest`,
  `ContributionResponse`, `CreateSpendRequest`, `UpdateSpendRequest`, `SpendResponse`
- `fund/mapper/FundMapper.java` (MapStruct)
- `fund/service/`: `FundService`, `FundContributorService`, `FundEntryService` (contributions + spends),
  `CreateResult<T>` (body + `created` flag)
- `fund/controller/`: `FundController`, `FundContributorController`, `FundContributionController`,
  `FundSpendController`
- Tests: `fund/FundIntegrationTest`, `fund/FundEntriesIntegrationTest`, `fund/FundOwnershipTest`,
  `common/validation/PhoneNumbersTest`, `common/persistence/ClientIdEntityTest`
- `docs/learn/016-client-ids-and-idempotent-creates.md`

## API contract
Base `/api/v1`, bearer token, `Idempotency-Key` on every write (validated, not stored), money as
decimal string, instants UTC ISO-8601, errors Problem Details with `code`.

### Funds `/funds`
| Action | Request | Success | Errors |
|---|---|---|---|
| List | `GET ?status=&limit=&cursor=` | 200 `CursorPage<FundResponse>` | 400, 401 |
| Create | `POST {id, name, target?, note?}` | 201, 200 on replay | 400 `VALIDATION_FAILED`, 409 `ID_CONFLICT` / `IDEMPOTENCY_REQUEST_IN_PROGRESS`, 422 `FUND_LIMIT_REACHED` / `IDEMPOTENCY_KEY_REUSED` |
| One | `GET /{id}` | 200 `FundResponse` | 404 `FUND_NOT_FOUND` |
| Edit | `PATCH /{id}` `{name?, target?, note?}`; `target: null` = unchanged, `clearTarget: true` removes it; `note: ""` clears | 200 | 400, 404, 422 `FUND_CLOSED` |
| Close / reopen | `POST /{id}/close`, `/{id}/reopen` | 200 | 404 |
| Delete / restore | `DELETE /{id}`, `POST /{id}/restore` | 204 / 200 | 404 |
| Summary | `GET /{id}/summary` | 200 `FundSummaryResponse` | 404 |

`FundResponse`: `id, name, target|null, note|null, status, collected, spent, balance,
contributorCount, lastActivityAt|null, createdAt, updatedAt`.
`FundSummaryResponse`: `fundId, collected, spent, balance, target|null, targetProgress|null,
contributorCount, contributionCount, largestContribution|null,
topContributors[{contributorId, name|null, phone, total}] (≤5),
spendByReason[{reason, total, share}]`.

### Contributors `/funds/{fundId}/contributors`
| Action | Request | Success | Errors |
|---|---|---|---|
| List | `GET ?limit=&cursor=` | 200 `CursorPage<ContributorResponse>` | 404 `FUND_NOT_FOUND` |
| Add | `POST {id, phone, name?}` | 201, 200 on replay | 400 `INVALID_PHONE` / `VALIDATION_FAILED`, 409 `CONTRIBUTOR_PHONE_TAKEN` / `ID_CONFLICT`, 422 `FUND_CLOSED` / `CONTRIBUTOR_LIMIT_REACHED` / `IDEMPOTENCY_KEY_REUSED` |
| Edit | `PATCH /{id} {name}` (`""` clears) | 200 | 404 `CONTRIBUTOR_NOT_FOUND`, 422 `FUND_CLOSED` |
| Remove | `DELETE /{id}` | 204 | 404, 409 `CONTRIBUTOR_HAS_CONTRIBUTIONS`, 422 `FUND_CLOSED` |

`ContributorResponse`: `id, fundId, phone, name|null, total, contributionCount,
lastContributionAt|null, createdAt, updatedAt`.

### Contributions `/funds/{fundId}/contributions`
| Action | Request | Success | Errors |
|---|---|---|---|
| List | `GET ?contributorId=&limit=&cursor=` newest first | 200 page | 404 |
| Add | `POST {id, contributorId, amount, occurredAt, note?}` | 201, 200 on replay | 400 `AMOUNT_INVALID` / `VALIDATION_FAILED`, 404 `CONTRIBUTOR_NOT_FOUND`, 409 `ID_CONFLICT`, 422 `FUND_CLOSED` / `ENTRY_LIMIT_REACHED` / `IDEMPOTENCY_KEY_REUSED` |
| Edit | `PATCH /{id} {amount?, occurredAt?, note?}` | 200 | 400, 404 `CONTRIBUTION_NOT_FOUND`, 422 `FUND_CLOSED` |
| Delete / restore | `DELETE /{id}`, `POST /{id}/restore` | 204 / 200 | 404, 422 `FUND_CLOSED` |

`ContributionResponse`: `id, fundId, contributorId, amount, occurredAt, note|null, createdAt, updatedAt`.
`AMOUNT_INVALID` (400) replaces `VALIDATION_FAILED` when only the amount is wrong (≤ 0, > 4 decimals,
> 15 digits), as the contract asks.

### Spends `/funds/{fundId}/spends`
Same shape as contributions. Body `{id, amount, reason (1-60), occurredAt, note?}`; edit `amount,
reason, occurredAt, note`. 404 `SPEND_NOT_FOUND`. `SpendResponse`: `id, fundId, amount, reason,
occurredAt, note|null, createdAt, updatedAt`.

### New error codes
`FUND_NOT_FOUND` 404, `FUND_CLOSED` 422, `FUND_LIMIT_REACHED` 422, `CONTRIBUTOR_NOT_FOUND` 404,
`CONTRIBUTOR_PHONE_TAKEN` 409, `CONTRIBUTOR_HAS_CONTRIBUTIONS` 409, `CONTRIBUTOR_LIMIT_REACHED` 422,
`CONTRIBUTION_NOT_FOUND` 404, `SPEND_NOT_FOUND` 404, `ENTRY_LIMIT_REACHED` 422, `INVALID_PHONE` 400,
`AMOUNT_INVALID` 400, `ID_CONFLICT` 409.

## Database: `V8__create_funds.sql`
```sql
CREATE TABLE funds (
    id          UUID PRIMARY KEY,                -- client generated
    user_id     UUID NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name        TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 60),
    target      NUMERIC(19,4) CHECK (target > 0),
    note        TEXT CHECK (length(note) BETWEEN 1 AND 500),
    status      TEXT NOT NULL CHECK (status IN ('OPEN','CLOSED')),
    deleted_at  TIMESTAMPTZ,
    created_at  TIMESTAMPTZ NOT NULL,
    updated_at  TIMESTAMPTZ NOT NULL
);
CREATE TABLE fund_contributors (
    id, user_id (CASCADE), fund_id REFERENCES funds ON DELETE CASCADE,
    phone TEXT NOT NULL CHECK (phone ~ '^\+?[0-9]{7,15}$'), name TEXT (1-60), created_at, updated_at,
    CONSTRAINT fund_contributors_fund_phone UNIQUE (fund_id, phone)
);
CREATE TABLE fund_contributions (
    id, user_id (CASCADE), fund_id (CASCADE), contributor_id REFERENCES fund_contributors (NO ACTION),
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0), occurred_at TIMESTAMPTZ NOT NULL,
    note TEXT (1-500), deleted_at, created_at, updated_at
);
CREATE TABLE fund_spends (
    id, user_id (CASCADE), fund_id (CASCADE), amount (> 0), reason TEXT NOT NULL (1-60),
    occurred_at, note (1-500), deleted_at, created_at, updated_at
);
```
Indexes (each for a real query):
- `funds_user_created_idx (user_id, created_at DESC, id DESC) WHERE deleted_at IS NULL`: fund list + cursor.
- `fund_contributors_user_idx (user_id)`: ownership-first rule, user delete cascade.
- `fund_contributors_fund_phone` unique: duplicate phone guard, also serves the contributor list by fund.
- `fund_contributions_fund_occurred_idx (fund_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL`:
  list, cursor, and sums per fund.
- `fund_contributions_contributor_idx (contributor_id)`: filter by contributor, per-contributor totals,
  FK check on contributor delete.
- `fund_contributions_user_idx (user_id)`, `fund_spends_user_idx (user_id)`: ownership rule, cascade.
- `fund_spends_fund_occurred_idx (fund_id, occurred_at DESC, id DESC) WHERE deleted_at IS NULL`: list,
  cursor, sums, spend by reason.
`contributor_id` uses `NO ACTION` (not RESTRICT) for the same user-delete cascade reason as V7.

## Spring concepts this step teaches
- **Assigned (client-generated) ids**: why `save()` merges when the id is set, and `Persistable<UUID>`
  with a transient `isNew` flag plus `@PostLoad` / `@PostPersist` lifecycle callbacks.
- **Idempotent create by id**: replay detection, 201 vs 200 with `ResponseEntity`, PK race guard.
- **Nested resources and ownership through a parent**: every child query checks the fund belongs to
  the user (`findByIdAndUserIdAndDeletedAtIsNull`) before touching children; a child of another fund
  is 404 even for the same user.
- **Grouped aggregate per page** (`GROUP BY ... WHERE fund_id IN (:ids)`) into interface projections,
  instead of N+1 or cached totals. Links to learning note 012 for aggregates basics.

## Transactions (`@Transactional`)
- Every write is one read-write transaction. Fund state (exists, OPEN) is checked with a plain read,
  no lock: close racing an add is acceptable (a contribution landing a millisecond before close is
  valid). Limits use `COUNT` and may overshoot by one under a race, which is harmless (caps protect
  size, not money).
- Contributor delete: lock the contributor row (`PESSIMISTIC_WRITE`), count live contributions,
  hard-delete soft-deleted ones, delete the contributor, in one transaction. A contribution added
  concurrently hits the FK (`NO ACTION`) → 409 `CONTRIBUTOR_HAS_CONTRIBUTIONS`.
- Reads (`list`, `get`, `summary`): `readOnly = true`.
- Create race: `saveAndFlush` inside the transaction; a PK violation marks the transaction
  rollback-only, so the service does **not** try to read and return 200 in it (that would end in
  `UnexpectedRollbackException` at commit). It throws 409 and the app's retry replays cleanly. The note
  explains why.
- No cross-feature calls: funds use only their own repositories and `common`.

## Security
- Every query scoped by `user_id` from the token; another user's fund, contributor, contribution or
  spend → 404. Child ids are also checked against the path `fundId`.
- A client id already used by another user → 409 `ID_CONFLICT`, generic message, no owner details.
- Input bounds: name/reason 60, note 500, phone 7–15 digits, amounts 15+4 digits and > 0, dates
  bounded, limit ≤ 100, cursor ≤ 200 chars, caps above.
- Logs: ids and status only. **Never** phone, contributor name, note, reason, or amounts.
- `security-review` skill run before finishing.

## Logging
- INFO: fund created/replayed/updated/closed/reopened/deleted/restored (`userId`, `fundId`);
  contributor added/removed (`fundId`, `contributorId`); contribution/spend created/updated/deleted/
  restored (`fundId`, entry id).
- WARN: create race caught by the primary key; `ID_CONFLICT` (`userId`, the conflicting id).
- DEBUG: page aggregate query size (`fundCount`).

## Tests (Claude writes all; Testcontainers Postgres)
`FundIntegrationTest`:
- `createFund_returns201_withZeroTotals`
- `createFund_sameIdSameBody_returns200_noDuplicate`
- `createFund_sameIdDifferentBody_returns422`
- `createFund_overLimit_returns422`
- `patchFund_changesFields_clearTargetAndNote`
- `closedFund_rejectsPatchAndChildWrites_422`, `closeTwice_isNoOp`, `reopen_allowsWritesAgain`
- `deleteFund_hidesFromListAndGet_childEndpoints404`, `restoreFund_bringsBackTotals`
- `listFunds_filtersByStatus_paginatesWithoutGaps`
- `listFunds_totalsComputedInOneQueryPerPage` (Hibernate statistics: fixed query count for 30 funds)
- `summary_totalsTopContributorsSpendByReason_targetProgress`
- `summary_noTarget_progressNull_negativeBalanceAllowed`

`FundEntriesIntegrationTest`:
- `addContributor_normalizesPhone_201`, `addContributor_invalidPhone_400`, `duplicatePhone_409`
- `addContributor_replay_200`, `contributorOverLimit_422`
- `removeContributor_withLiveContributions_409`, `removeContributor_withOnlyDeleted_204_andPurgesThem`
- `addContribution_updatesFundAndContributorTotals`, `amountZeroOrFiveDecimals_400_AMOUNT_INVALID`
- `addContribution_unknownContributor_404`, `contributorOfOtherFund_404`
- `editContribution_changesTotals`, `deleteContribution_excludedFromSums`, `restoreContribution`
- `listContributions_byContributor_newestFirst_cursor`
- `spends_crudAndSpendByReasonGroupsCaseInsensitive`
- `occurredAtOutOfBounds_400`, `missingIdempotencyKey_400`

`FundOwnershipTest` (user A vs B): B cannot list, get, summary, patch, close, delete, restore A's fund;
cannot add/list/edit/delete A's contributors, contributions, spends; creating with A's fund id →
409 `ID_CONFLICT`.

Unit: `PhoneNumbersTest` (spaces, dashes, brackets, `+`, too short/long, letters),
`ClientIdEntityTest` (`isNew` true when built, false after persist and after load).
Existing `TransactionHelpersTest` keeps passing after the cursor move.

## Checks
1. `./mvnw -q verify` (Docker running).
2. `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`: Flyway applies V8 on the Neon dev branch,
   `/actuator/health` UP, `/funds` endpoints in Swagger.

## Manual test
1. Register, Authorize in Swagger.
2. `POST /funds` with `Idempotency-Key: fund-create-0001`, body
   `{"id":"0193f000-0000-7000-8000-000000000001","name":"Diwali collection","target":"10000"}` → 201.
3. Send step 2 again → 200, same body. Change name, same id → 422 `IDEMPOTENCY_KEY_REUSED`.
4. `POST /funds/{id}/contributors` `{"id":"...0011","phone":"+91 98765-43210","name":"Ravi"}` → 201,
   phone `+919876543210`. Same phone, new id → 409 `CONTRIBUTOR_PHONE_TAKEN`. `"phone":"12ab"` → 400 `INVALID_PHONE`.
5. `POST /funds/{id}/contributions` `{"id":"...0021","contributorId":"...0011","amount":"2500","occurredAt":"<now>"}` → 201.
6. `POST /funds/{id}/spends` `{"id":"...0031","amount":"800","reason":"Lamps","occurredAt":"<now>"}` → 201.
7. `GET /funds/{id}` → collected 2500.00, spent 800.00, balance 1700.00, contributorCount 1.
   `GET /funds/{id}/summary` → targetProgress 0.25, Ravi top contributor, Lamps share 1.00.
8. `DELETE /funds/{id}/contributors/...0011` → 409 `CONTRIBUTOR_HAS_CONTRIBUTIONS`.
9. `DELETE` the contribution → 204, collected 0.00; `restore` → 2500.00.
10. `POST /funds/{id}/close`, then add a spend → 422 `FUND_CLOSED`. `reopen` → spend works.
11. Login as a second user, `GET /funds/{id}` → 404 `FUND_NOT_FOUND`.

## Git
Branch `feature/funds` from `main` (deploy branches merge first or stay separate; this step touches no
deploy files). One commit, pushed, PR description on the clipboard. The uncommitted
`prompts/013-deployment-ec2.md` edit and `prompts/015-deploy-to-server.md` stay on
`feature/deploy-rollback`; they are not part of this step.

## After deploy
Tell the app side: the new codes `ID_CONFLICT`, `CONTRIBUTOR_LIMIT_REACHED`, `ENTRY_LIMIT_REACHED`;
`clearTarget` on fund PATCH; `fundId` in summary; contributor list sorted by creation (sort locally).
