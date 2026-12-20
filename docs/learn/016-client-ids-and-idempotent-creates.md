# 016 — Client-generated ids and idempotent creates (Funds)

Prompt: `prompts/016-funds.md`. Builds on note 011 (idempotency keys, cursors, locks) and
note 012 (aggregate queries, projections).

## 1. The concept

The app works offline. When you add a contribution with no signal, the app saves it in a
local **outbox** and sends it later. Two things follow:

1. The app needs the row's id **before** the server has seen it. A later edit in the same
   outbox ("change amount to 300") must point at that row. So the app makes the UUID itself
   and sends it in the body: `{ "id": "0193f0…", ... }`.
2. The app **retries**. If the response is lost (tunnel, timeout), it sends the same request
   again. The server must answer "already done" instead of making a second row.

So the id does two jobs: it is the primary key, and it is the idempotency key. Same id +
same body → 200 with the stored row. Same id + different body → 422. Id owned by someone
else → 409 `ID_CONFLICT`.

## 2. Under the hood

### 2.1 Why `save()` is dangerous with an id you chose

`JpaRepository.save(entity)` in Spring Data does this (`SimpleJpaRepository.save`):

```java
if (entityInformation.isNew(entity)) {
    entityManager.persist(entity);   // INSERT
    return entity;
} else {
    return entityManager.merge(entity); // SELECT, then UPDATE or INSERT
}
```

`isNew` by default means "the `@Id` field is null". `BaseEntity` gets its id from
`@GeneratedValue`, so a fresh object has `id == null` → persist. Fine.

A fund arrives with its id already set. Default `isNew` → false → **merge**. merge loads the
row with that id; if it exists, it copies our fields onto it and Hibernate UPDATEs it at
flush. No error. A buggy client (or someone guessing ids) could overwrite a row silently.

### 2.2 The fix: `Persistable<UUID>` (`common/persistence/ClientIdEntity`)

If an entity implements Spring Data's `Persistable`, Spring asks the entity itself:
`entity.isNew()`. We keep a `@Transient boolean newEntity = true`:

- `new Fund(...)` → `true` → `save` calls `persist` → INSERT. A duplicate id hits the primary
  key → `DataIntegrityViolationException`. Loud, not silent.
- After Hibernate inserts it, it calls our `@PostPersist` method → `false`.
- When Hibernate builds an entity from a SELECT, it calls the no-arg constructor (flag `true`)
  and then our `@PostLoad` method → `false`. So a loaded entity is never "new".

`@PostPersist` / `@PostLoad` are **JPA lifecycle callbacks**: methods Hibernate calls at fixed
moments of an entity's life. `@Transient` means "not a column": Hibernate ignores the field.

Why it matters beyond `save`: `SimpleJpaRepository.delete(entity)` also checks `isNew` and
**does nothing** for a new entity. Without `@PostLoad`, `repository.delete(contributor)` on a
loaded contributor would silently not delete. `ClientIdEntityTest` proves both behaviours.

### 2.3 The create flow (`FundService.create`, same in every fund service)

```
findById(id)
├─ found, other user (or other fund)  → 409 ID_CONFLICT
├─ found, same content                → 200 replay (CreateResult.replayed)
├─ found, different content           → 422 IDEMPOTENCY_KEY_REUSED
└─ not found → checks (closed? limit? amount?) → saveAndFlush → 201
                         └─ PK clash (identical retry racing us) → 409 IDEMPOTENCY_REQUEST_IN_PROGRESS
```

Two details:

- **Replay before the "fund closed" check.** If a create succeeded and the fund was closed
  before the retry arrived, the retry must still get 200, or the app's outbox gets stuck.
- **Compare like the database stores.** Amounts with `compareTo` ("10" = "10.00"), instants
  truncated to microseconds (Postgres precision), texts after the same trimming.

### 2.4 Why the race gives 409, not 200

Two identical retries can both see "not found" and both INSERT. The second fails on the
primary key. Tempting: catch it, re-read the row, return 200. But a failed statement inside
a Spring `@Transactional` method marks the transaction **rollback-only** (the exception passed
through the repository proxy). Even if we catch it and return normally, the commit at the end
of the method throws `UnexpectedRollbackException` → 500. So we answer 409 "in progress"; the
app's next retry takes the `findById` path and gets a clean 200. Same choice as transactions
(note 011).

### 2.5 201 or 200: `ResponseEntity`

`@ResponseStatus(CREATED)` fixes one status for a method. Here it depends on the call, so the
service returns `CreateResult<T>(body, created)` and the controller builds
`ResponseEntity.status(created ? 201 : 200).body(body)`.

### 2.6 Ownership through a parent

Child URLs carry the fund: `/funds/{fundId}/contributions/{id}`. Every child method starts with
`fundService.requireFund(userId, fundId)` (`findByIdAndUserIdAndDeletedAtIsNull`): another
user's fund, a deleted fund and a made-up id all give the same 404 `FUND_NOT_FOUND`. Then the
child is looked up by **id + fundId + userId**, so a contribution of fund A can't be edited
through fund B's URL, even by the same user. Child tables carry `user_id` too, so the check
never needs a join.

### 2.7 Totals without N+1 or cached columns

A fund's collected/spent are **not stored**. For a list page:

```sql
select c.fund_id, sum(c.amount), count(*), max(c.occurred_at)
from fund_contributions c
where c.fund_id in (:the 50 ids on this page) and c.deleted_at is null
group by c.fund_id
```

One query for contributions, one for spends, one for contributor counts: 3 queries for 1 fund
or 100 funds (`FundIntegrationTest.listFunds_totalsUseAFixedNumberOfQueries` counts SQL
statements with Hibernate statistics). The rows come back as `EntrySums` records through a
JPQL `select new ...` (note 012), are put in a `Map` by fund id, and joined in memory.

No cached `collected` column means no lost-update problem when two contributions arrive at once
(the problem accounts solved with atomic `UPDATE ... + :delta`, note 011).

## 3. Walk-through: `POST /api/v1/funds/{fundId}/contributions`

1. `RequestIdFilter` sets the request id; the security filter chain validates the JWT (note 005).
2. `FundContributionController.add`: `@RequestHeader Idempotency-Key` is checked against the
   pattern (method validation), `@Valid` checks the body (`id`, `contributorId`, `occurredAt`
   present; note ≤ 500). `currentUser.id()` comes from the token.
3. `FundEntryService.addContribution` (`@Transactional`, one DB transaction):
   1. `FundService.requireFund` → `SELECT ... FROM funds WHERE id=? AND user_id=? AND deleted_at IS NULL`.
   2. `contributionRepository.findById(id)` → empty for a first send.
   3. `FundService.requireOpen`, `FundRules.requireAmount` (400 `AMOUNT_INVALID`),
      `OccurredAtRules.checked`.
   4. Contributor lookup by id + fund + user → 404 `CONTRIBUTOR_NOT_FOUND` if missing.
   5. Two `COUNT`s for the 10 000-entry cap.
   6. `FundRules.insert` → `saveAndFlush` → `isNew()` is true → `persist` → `INSERT` now.
4. The mapper turns the entity into `ContributionResponse` ("2500.5000" → "2500.50").
5. Controller: `CreateResult.created()` is true → `201`.

Send the same request again: step 3.2 finds the row, the content matches → `200`, no INSERT.

## 4. Why this design

- **Server-generated ids + a mapping table** (client temp id → server id): the outbox would
  have to rewrite every queued edit after each create. More moving parts on both sides.
- **Storing the Idempotency-Key per write** (like transactions): needs a key column or table
  for every write type. The id already identifies a create; PATCH/close/delete are idempotent
  by nature (doing them twice ends in the same state). The header is still required and
  validated so the contract is uniform.
- **`merge` with a "does it exist?" check first**: works until two requests race; `persist` +
  primary key is the guard the database enforces for free.
- **Cached totals on `funds`**: faster reads, but every write must update them atomically and
  a soft delete/restore must reverse them. The grouped queries are indexed and capped
  (10 000 entries per fund), so computing is cheap enough.

## 5. Common mistakes

- Assigned id **without** `Persistable` → `save` merges → silent overwrite, plus an extra SELECT
  on every insert.
- `Persistable` **without** `@PostLoad` → loaded entities look new → `repository.delete()`
  silently does nothing, and `save()` on a loaded entity tries to INSERT again.
- Catching a constraint violation inside `@Transactional` and returning success →
  `UnexpectedRollbackException` at commit.
- Comparing `BigDecimal` with `equals` in the replay check → "10" vs "10.00" → false 422.
- Comparing an `Instant` with nanoseconds against the stored microseconds → false 422.
- Checking only `userId` on a child and not `fundId` → a child is reachable through any of the
  user's funds.
- Summing totals in a loop per fund (`for fund in page: sumFor(fund)`) → N+1 queries.

## 6. Try it

1. In `ClientIdEntity`, comment out `implements Persistable<UUID>` and the `isNew()` method. Run
   `ClientIdEntityTest`. The second test fails: the "Impostor" save **succeeds** and the name
   changes. That is merge overwriting a row.
2. Put it back, then remove only `@PostLoad`. Run
   `FundEntriesIntegrationTest.removeContributor_withOnlyDeleted_204_andPurgesThem`. The delete
   returns 204 but the contributor is still listed: `delete()` skipped a "new" entity.
3. Turn on SQL logging (`logging.level.org.hibernate.SQL=debug`) and call `GET /api/v1/funds`
   with 1 fund and then with 10. Count the statements: the same each time.
