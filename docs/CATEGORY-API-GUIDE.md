# Categories — Code-Level Guide

> Open in VS Code: `Ctrl+Shift+V`.
> Package: `backend/src/main/java/com/sm/spendly/category/`
> Migration: `backend/src/main/resources/db/migration/V6__create_categories.sql`
> Tests: `backend/src/test/java/com/sm/spendly/category/CategoryIntegrationTest.java`

---

## 1. What a category is and why it exists

A category answers **"what was this money for?"** (Food, Rent) or **"where did it come from?"** (Salary).

Every report in the app depends on it:

- "You spent ₹8,200 on Food this month" → `SUM(amount) WHERE category = Food AND kind = EXPENSE`
- Pie chart of spending → `GROUP BY category_id`
- Budgets (later) → "Food budget ₹10,000" = a budget scoped to the Food category

Only **income** and **expense** transactions have a category. A transfer (bank → wallet), a lend or a borrow has **no** category, because it is not spending or earning (AGENTS.md section 7, money movement rule). That is why `CategoryKind` has only two values.

---

## 2. Files in the folder

| File | Layer | What it holds |
|---|---|---|
| `entity/Category.java` | Entity | One row of `categories`. Fields + small mutator methods (`rename`, `archive`, …). |
| `entity/CategoryKind.java` | Enum | `INCOME`, `EXPENSE`. |
| `repository/CategoryRepository.java` | Repository | Spring Data queries. Every method takes `userId`. |
| `service/CategoryService.java` | Service | All rules: defaults, create, edit, archive, reorder, delete, and `requireActiveCategory` for step 011. Owns `@Transactional`. |
| `service/DefaultCategories.java` | Service (package-private) | The 19 starter templates. |
| `dto/CreateCategoryRequest.java` | DTO | POST body + validation. |
| `dto/UpdateCategoryRequest.java` | DTO | PATCH body (all fields optional). |
| `dto/ReorderCategoriesRequest.java` | DTO | PUT `/order` body. |
| `dto/CategoryResponse.java` | DTO | What the app receives. |
| `mapper/CategoryMapper.java` | Mapper | **First MapStruct mapper** in the project. Interface only; the code is generated. |
| `controller/CategoryController.java` | Controller | 8 endpoints under `/api/v1/categories`. |

Outside the folder, used by it:

| File | Why |
|---|---|
| `user/service/UserService.java` | Calls `categoryService.createDefaults(userId)` during registration. |
| `common/security/CurrentUser.java` | `currentUser.id()` = the `sub` claim of the JWT. |
| `common/exception/ErrorCode.java` | The 7 `CATEGORY_*` codes and their HTTP status. |
| `common/persistence/BaseEntity.java` | `id` (UUIDv7), `createdAt`, `updatedAt`, equals/hashCode. |
| `common/persistence/ConstraintNames.java` | Reads the violated constraint name out of a `DataIntegrityViolationException`. |

---

## 3. The table (`V6__create_categories.sql`)

```sql
CREATE TABLE categories (
    id           UUID        PRIMARY KEY,
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name         TEXT        NOT NULL,
    kind         TEXT        NOT NULL,
    icon         TEXT        NOT NULL,
    color        TEXT        NOT NULL,
    archived_at  TIMESTAMPTZ,
    sort_order   INTEGER     NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL,
    CONSTRAINT categories_name_length  CHECK (length(name) BETWEEN 1 AND 50),
    CONSTRAINT categories_kind_valid   CHECK (kind IN ('INCOME', 'EXPENSE')),
    CONSTRAINT categories_icon_format  CHECK (icon ~ '^[a-z0-9-]{1,50}$'),
    CONSTRAINT categories_color_format CHECK (color ~ '^#[0-9A-F]{6}$')
);
```

| Column | Type | Meaning | Why this way |
|---|---|---|---|
| `id` | UUID | Primary key, generated in Java (UUIDv7, time-ordered). | Ids are not guessable; v7 keeps B-tree inserts at the end of the index. |
| `user_id` | UUID FK | Owner. | `ON DELETE CASCADE`: deleting a user removes their categories, no cleanup code. |
| `name` | TEXT 1–50 | "Food & Dining". | `TEXT` + CHECK instead of `VARCHAR(50)`: same storage in Postgres, and the rule is a named constraint. |
| `kind` | TEXT | `INCOME` / `EXPENSE`. | Stored as the enum **name** (`@Enumerated(STRING)`), never the ordinal: reordering the Java enum can't corrupt data. |
| `icon` | TEXT | Phosphor icon name, e.g. `fork-knife`. | The app maps the name to an icon; the DB stores no images. |
| `color` | TEXT | `#F97316`, always uppercase. | Uppercase is enforced so `#f97316` and `#F97316` are never two different values. |
| `archived_at` | TIMESTAMPTZ null | `null` = active; a time = archived at that moment. | A timestamp gives "archived" **and** "when", in one column. |
| `sort_order` | INTEGER | Position inside its kind, 0 = top. | Income and expense lists are ordered separately. |
| `created_at`, `updated_at` | TIMESTAMPTZ | Set by `BaseEntity`. | Every table has them (AGENTS.md section 8). |

The CHECK constraints copy the DTO validation. Why validate twice? The DTO gives a nice 400 message; the CHECK guarantees that **nothing** (a bug, a manual SQL, a future migration) can write a bad row.

### Indexes

```sql
CREATE UNIQUE INDEX categories_user_kind_name_active_key
    ON categories (user_id, kind, lower(name)) WHERE archived_at IS NULL;

CREATE INDEX categories_user_kind_sort_idx ON categories (user_id, kind, sort_order);
```

1. **`categories_user_kind_name_active_key`** — partial, expression, unique index:
   - `lower(name)` → "food" and "FOOD" clash.
   - `kind` in the key → "Gifts" may exist once as INCOME and once as EXPENSE (the defaults do exactly that).
   - `WHERE archived_at IS NULL` → only **active** names must be unique. Archive "Pets", create a new "Pets": allowed. This is a Postgres feature H2 does not have, one reason tests use Testcontainers.
2. **`categories_user_kind_sort_idx`** — serves the category picker query `WHERE user_id = ? AND kind = ? ORDER BY sort_order`. Postgres reads the rows already sorted from the index, no sort step.

### Backfill

The bottom of V6 inserts the 19 defaults for **every user who already existed** before this migration ran (`FROM users u CROSS JOIN (VALUES …)`). New users get them from Java (`createDefaults`). The two lists must match; the comment in `DefaultCategories.java` warns about that.

`gen_random_uuid()` here makes v4 UUIDs (random), unlike the v7 ones Java makes. Fine for a one-time backfill.

---

## 4. The entity (`Category.java`)

```java
@Entity @Table(name = "categories") @Getter
public class Category extends BaseEntity {
    @Column(name = "user_id", nullable = false, updatable = false) private UUID userId;
    @Column(name = "name", nullable = false)                        private String name;
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false)     private CategoryKind kind;
    ...
    @Column(name = "archived_at")                                   private Instant archivedAt;
    @Column(name = "sort_order", nullable = false)                  private int sortOrder;
```

Points that matter:

- **`updatable = false` on `userId` and `kind`.** Hibernate leaves these columns out of every UPDATE statement. Even if code called a setter by mistake, the DB value would not change.
  - `kind` is fixed on purpose: moving "Salary" from INCOME to EXPENSE would flip every past report it appears in (income goes down, expenses go up, for months already closed).
- **No setters.** Only `@Getter` from Lombok. Changes go through named methods: `rename`, `changeIcon`, `changeColor`, `moveTo`, `archive`, `unarchive`. A reader sees *what* can change, nothing else can.
- **`archive(Instant now)` is idempotent:** `if (archivedAt == null) archivedAt = now;` Archiving twice keeps the first time.
- **`protected Category() {}`** — JPA needs a no-arg constructor to build objects from rows; `protected` stops our code from using it.

---

## 5. Defaults: how a new user gets 19 categories

`DefaultCategories.ALL` = 13 expense + 6 income templates:

| Kind | sortOrder → name |
|---|---|
| EXPENSE | 0 Food & Dining, 1 Groceries, 2 Transport, 3 Fuel, 4 Shopping, 5 Bills & Utilities, 6 Rent, 7 Health, 8 Entertainment, 9 Education, 10 Travel, 11 Gifts & Donations, 12 Other |
| INCOME | 0 Salary, 1 Business, 2 Interest, 3 Gifts, 4 Refunds, 5 Other |

`DefaultCategories` is **package-private** (`final class`, no `public`): only code in `category.service` can see it. The rest of the app can't depend on the template list.

### `createDefaults(userId)`

```java
@Transactional
public void createDefaults(UUID userId) {
    int[] nextPosition = new int[CategoryKind.values().length];   // one counter per kind
    for (Template t : DefaultCategories.ALL) {
        int position = nextPosition[t.kind().ordinal()]++;          // 0,1,2… separately per kind
        defaults.add(new Category(userId, t.name(), t.kind(), t.icon(), t.color(), position));
    }
    repository.saveAll(defaults);
}
```

The `int[]` indexed by `kind.ordinal()` gives each kind its own counter, so expense goes 0–12 and income 0–5.

### The transaction: why "user without categories" is impossible

```
AuthService.register
  └─ UserService.createUser          @Transactional  ← transaction T1 starts here
        ├─ userRepository.saveAndFlush(user)          INSERT users
        └─ categoryService.createDefaults(userId)     @Transactional (REQUIRED)
              └─ repository.saveAll(19 rows)          19 × INSERT categories
                                                      T1 commits: 1 + 19 rows together
```

`@Transactional` default propagation is **REQUIRED**: "join the transaction already running, else start one". The call goes through the Spring proxy of `CategoryService` (a different bean), so the annotation is honoured, and it **joins** T1. If any category insert fails, the whole T1 rolls back, including the user row. All or nothing.

> Self-invocation trap reminder: if `createDefaults` were a method on `UserService` and called as `this.createDefaults()`, the proxy would be skipped. Here it is on another bean, so no trap.

---

## 6. The response (`CategoryResponse`) and the mapper

```json
{
  "id": "01939c4e-8a2f-7b11-9a3e-2f6d0c1b7e40",
  "name": "Food & Dining",
  "kind": "EXPENSE",
  "icon": "fork-knife",
  "color": "#F97316",
  "archived": false,
  "sortOrder": 0,
  "createdAt": "2026-12-01T10:15:30Z"
}
```

| Field | From | App use |
|---|---|---|
| `id` | `BaseEntity.getId()` | Sent back as `categoryId` when creating a transaction (step 011). |
| `name`, `icon`, `color` | entity | Draw the picker tile / list row. |
| `kind` | entity | Which picker it belongs to (expense sheet vs income sheet). |
| `archived` | `Category.isArchived()` | Grey it out in settings; never offered in the picker. |
| `sortOrder` | entity | The app keeps server order; it does not sort itself. |
| `createdAt` | `BaseEntity` | Rarely shown; tie-breaker in ordering. |

Note: `archivedAt` (the timestamp) is not exposed, only the boolean. The app does not need the time.

### `CategoryMapper` — first MapStruct mapper

```java
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING,
        unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface CategoryMapper {
    CategoryResponse toResponse(Category category);
    List<CategoryResponse> toResponses(List<Category> categories);
}
```

How it works:

1. `mapstruct-processor` is an **annotation processor** in `pom.xml`. During `javac`, it reads this interface and writes `CategoryMapperImpl.java` into `target/generated-sources/annotations/`.
2. It matches by name: `getName()` → `name`, `isArchived()` → `archived`, `getId()` (inherited) → `id`. For the record it calls the canonical constructor with all 8 values.
3. `componentModel = SPRING` → the generated class has `@Component`, so `CategoryService` gets it by constructor injection.
4. `unmappedTargetPolicy = ERROR` → if someone adds a field to `CategoryResponse` that no getter fills, **the build fails**. Without this, the field would silently be `null` in every response.

Open `target/generated-sources/annotations/com/sm/spendly/category/mapper/CategoryMapperImpl.java` after a build. It is plain Java, no reflection at runtime, which is why MapStruct is fast.

---

## 7. The repository (`CategoryRepository`)

Every method takes `userId`. There is **no** `findById(id)` use anywhere in the service, so a category id from another user can never be loaded.

| Method | SQL it becomes (roughly) | Used by |
|---|---|---|
| `findByIdAndUserId(id, userId)` | `WHERE id = ? AND user_id = ?` | `load()` → every single-category endpoint |
| `findByUserIdOrderByKindAscSortOrderAscCreatedAtAsc` | all of the user's categories | list, both kinds, with archived |
| `findByUserIdAndArchivedAtIsNullOrderBy…` | `… AND archived_at IS NULL` | list, both kinds, active only (default) |
| `findByUserIdAndKindOrderBySortOrderAscCreatedAtAsc` | one kind, with archived | list with `kind`, reorder |
| `findByUserIdAndKindAndArchivedAtIsNullOrderBy…` | one kind, active | list with `kind` (the picker) |
| `findByUserIdAndKindAndIdIn(userId, kind, ids)` | `… AND id IN (…)` | reorder: one query for all ids |
| `countByUserIdAndArchivedAtIsNull` | `SELECT count(*) … archived_at IS NULL` | 200 limit check |
| `activeNameExists` (JPQL) | `count(c) > 0 … lower(name) = lower(:name) AND archived_at IS NULL` | create, unarchive |
| `activeNameExistsExcept` (JPQL) | same + `AND id <> :id` | update (so renaming "Food" → "food" doesn't clash with itself) |
| `maxSortOrder` (JPQL) | `coalesce(max(sort_order), -1)` | create: new category goes to the end |

Derived-query names: Spring Data parses the method name at startup (`findBy` + `UserId` + `And` + `ArchivedAtIsNull` + `OrderBy` + …) and builds the JPQL. A typo in a field name fails **at startup**, not at request time.

`OrderByKindAsc`: `kind` is stored as text, so the order is alphabetical: `EXPENSE` before `INCOME`. That is why the full list shows expense first.

`coalesce(max(...), -1)`: with no categories of that kind, `max` is `NULL`; coalesce turns it into `-1`, so `+ 1` gives position `0`.

---

## 8. Example data used below

User **Ravi** after registration, plus two custom actions:

| name | kind | sortOrder | archived |
|---|---|---|---|
| Food & Dining | EXPENSE | 0 | no |
| Groceries | EXPENSE | 1 | no |
| … (11 more defaults) | EXPENSE | 2–12 | no |
| **Pets** (created by Ravi) | EXPENSE | 13 | no |
| Salary | INCOME | 0 | no |
| Business | INCOME | 1 | **yes** (Ravi has no business) |
| Interest … Other | INCOME | 2–5 | no |

---

## 9. The 8 endpoints

All are under `/api/v1/categories` and require `Authorization: Bearer <access token>` (the JWT filter chain from AUTH-API-GUIDE runs first). The controller only does `currentUser.id()` + one service call.

### 9.1 `GET /api/v1/categories?kind=&includeArchived=false` — list

| Param | Default | Effect |
|---|---|---|
| `kind` | none (both) | `EXPENSE` or `INCOME`. Unknown value (`?kind=TRANSFER`) → 400 `INVALID_PARAMETER` (Spring can't convert the string to the enum and throws a `TypeMismatchException`; `GlobalExceptionHandler` maps it to "Parameter 'kind' is missing or invalid."). |
| `includeArchived` | `false` | `true` adds archived ones. |

Flow: `CategoryService.list` (`readOnly = true`) picks one of 4 repository methods (kind × archived) → `mapper.toResponses`.

**Response 200** for `?kind=INCOME`:

```json
[
  { "name": "Salary",   "kind": "INCOME", "sortOrder": 0, "archived": false, ... },
  { "name": "Interest", "kind": "INCOME", "sortOrder": 2, "archived": false, ... },
  { "name": "Gifts",    "kind": "INCOME", "sortOrder": 3, "archived": false, ... },
  { "name": "Refunds",  "kind": "INCOME", "sortOrder": 4, "archived": false, ... },
  { "name": "Other",    "kind": "INCOME", "sortOrder": 5, "archived": false, ... }
]
```

Business is missing (archived). Positions have a gap (1); the app doesn't care, it only uses the order.

**User value:** the category picker in quick add (`?kind=EXPENSE`), and the Settings → Categories screen (`includeArchived=true`).

No pagination: a user has at most 200 active, typically ~20. A whole list in one call is what the picker needs.

### 9.2 `GET /api/v1/categories/{id}` — one category

Flow: `load(userId, id)` → `findByIdAndUserId` → map.
Errors: 404 `CATEGORY_NOT_FOUND` if the id doesn't exist **or belongs to someone else** (same answer, so ids can't be probed).
**User value:** the edit screen.

### 9.3 `POST /api/v1/categories` — create

```json
{ "name": "  Pets ", "kind": "EXPENSE", "icon": "paw-print", "color": "#f59e0b" }
```

Step by step:

1. **Jackson** builds `CreateCategoryRequest`. Its compact constructor runs: `name.strip()` → `"Pets"`, `color.toUpperCase(Locale.ROOT)` → `"#F59E0B"`. Normalising here means validation and the DB see the clean value.
   - `Locale.ROOT`: in a Turkish locale `"i".toUpperCase()` is `"İ"`. ROOT avoids that class of bug.
2. **`@Valid`**: `@NotBlank`/`@Size(max=50)` name, `@NotNull` kind, icon `^[a-z0-9-]{1,50}$`, color `^#[0-9A-Fa-f]{6}$`. Failure → 400 `VALIDATION_FAILED` with field errors.
3. `CategoryService.create` (`@Transactional`):
   1. `countByUserIdAndArchivedAtIsNull >= 200` → 422 `CATEGORY_LIMIT_REACHED`. Bounds storage and the picker size (security rule: bound everything).
   2. `activeNameExists(userId, EXPENSE, "Pets")` → 409 `CATEGORY_NAME_TAKEN`. Fast, friendly path.
   3. `new Category(...)` with `icon ?? "tag"`, `color ?? "#6B7280"`, `sortOrder = maxSortOrder + 1` = 13.
   4. `saveCatchingNameClash` → `saveAndFlush`. `flush` sends the INSERT **now**, inside the try. If a parallel request inserted "pets" a millisecond earlier, the unique index rejects it here → `DataIntegrityViolationException` → `ConstraintNames.of(ex)` = `categories_user_kind_name_active_key` → 409 `CATEGORY_NAME_TAKEN`. Any other constraint is rethrown untouched (it's a real bug, should be a 500).
4. **201 Created** with the response.

**Why two layers for uniqueness?** The pre-check alone has a race (two requests both see "no Pets", both insert). The index alone works but every clash would go through an exception. Pre-check = nice common case; index = correctness under concurrency.

**Why `saveAndFlush` and not `save`?** With `save`, the INSERT waits until commit, which happens in the proxy **after** the method returns, outside our `try`. The exception would escape as a generic 500.

**Note on the 200 limit:** count + insert is not atomic, so two parallel creates at 199 could reach 201. It's a soft guard against abuse, not a money rule, so this is accepted.

### 9.4 `PATCH /api/v1/categories/{id}` — edit name / icon / color

```json
{ "color": "#22C55E" }
```

Only the sent fields change; `null` or missing = unchanged. `kind` isn't in the DTO at all, so it can't be changed.

Flow:
1. `load` → 404 if not yours.
2. Archived → 422 `CATEGORY_ARCHIVED` ("unarchive first"). Editing a hidden category is almost always a mistake in the app.
3. Name sent and different → `activeNameExistsExcept(…, id)` → 409 if another active one has it; then `rename`.
4. `changeIcon` / `changeColor` if sent.
5. `flushCatchingNameClash()` → `repository.flush()` sends the UPDATE now (same reason as `saveAndFlush`).
6. Return the entity mapped.

There is **no `save()` call**. The entity was loaded inside the transaction, so it is *managed*. Hibernate's **dirty checking** compares it with the snapshot taken at load time and writes an UPDATE for changed columns at flush. `BaseEntity` bumps `updated_at`.

Renaming "Food & Dining" to "food & dining": `equals` sees a change, `activeNameExistsExcept` excludes the row itself, so the case-only rename is allowed.

### 9.5 `POST /api/v1/categories/{id}/archive`

Flow: `load` → `category.archive(Instant.now())` → dirty checking writes `archived_at`. Idempotent; archiving twice returns 200 with the original time kept.

Effect:
- Gone from the default list and the picker.
- Old transactions keep pointing to it, so past reports stay correct ("Business: ₹40,000 in March" still shows).
- Its name is free: the partial index ignores archived rows.

**User value:** "I don't use this any more, but don't rewrite my history." This is the preferred way to remove a category (AGENTS.md section 7: things with history are archived, not deleted).

It is a `POST /{id}/archive` action, not `PATCH { archived: true }`: archiving has its own rules and a clear audit line in the logs.

### 9.6 `POST /api/v1/categories/{id}/unarchive`

Flow:
1. Already active → return it, no-op.
2. Active count ≥ 200 → 422 `CATEGORY_LIMIT_REACHED`.
3. `activeNameExists` → 409 `CATEGORY_NAME_TAKEN` ("An active category already uses this name. Rename one of them first."). Example: Ravi archived "Pets", made a new "Pets", now unarchives the old one.
4. `unarchive()` → `flushCatchingNameClash()` (index is the final guard here too).

### 9.7 `PUT /api/v1/categories/order` — reorder one kind

```json
{ "kind": "EXPENSE", "categoryIds": ["<Pets id>", "<Groceries id>"] }
```

Rules: `@NotEmpty`, `@Size(max = 300)`, no null ids. One kind per call, because the app shows two separate pickers.

Flow:
1. `LinkedHashSet` of the ids: removes duplicates, **keeps the order**.
2. One query: `findByUserIdAndKindAndIdIn(userId, kind, ids)`. If fewer rows come back than ids sent → 404 `CATEGORY_NOT_FOUND`. That covers: unknown id, someone else's id, an INCOME id in an EXPENSE reorder. One error for all, nothing to probe.
3. Build the new order: the listed ones first, in the sent order; then **every other category of that kind** (archived included) in their current order.
4. `moveTo(0), moveTo(1), …` on each. Dirty checking writes only rows whose position actually changed.
5. Return the **active** ones in the new order.

Result for the example: Pets 0, Groceries 1, Food & Dining 2, Transport 3, …

Why "listed first, rest after" instead of requiring all ids? The app can send just the dragged items, and an archived category the app doesn't show doesn't break the request.

**User value:** put the 5 categories you use daily at the top of the quick-add picker.

### 9.8 `DELETE /api/v1/categories/{id}?replaceWith={otherId}` — delete

Today (step 010):
1. `load` → 404 if not yours.
2. If `replaceWith` is given, `requireValidReplacement` → 422 `INVALID_REPLACEMENT_CATEGORY` when:
   - it is the same id ("A category can't replace itself."),
   - not found / not yours,
   - archived,
   - of the other kind (can't move expenses into "Salary").
3. `repository.delete(category)` → `DELETE FROM categories WHERE id = ?`.
4. **204 No Content**, no body.

Step 011 (transactions) completes it, in the same transaction:
- In use and no `replaceWith` → 409 `CATEGORY_IN_USE`.
- In use with a valid `replaceWith` → `UPDATE transactions SET category_id = :replacement WHERE category_id = :old AND user_id = :user`, then delete.

So a transaction is **never** left without a category (AGENTS.md: "never orphan"). The replacement is already validated today so the API contract doesn't change in step 011.

**User value:** merging. "Fuel" and "Transport" are the same for me → delete Fuel, replace with Transport; all fuel spending now appears under Transport.

---

## 10. `requireActiveCategory` — the method for step 011

```java
@Transactional(readOnly = true)
public void requireActiveCategory(UUID userId, UUID categoryId, CategoryKind kind)
```

When step 011 creates an expense with `categoryId = X`, `TransactionService` must not read `CategoryRepository` (layer rule: a feature never touches another feature's repository). It calls this instead:

| Check | Error |
|---|---|
| X not found / not yours | 404 `CATEGORY_NOT_FOUND` |
| X archived | 422 `CATEGORY_ARCHIVED` |
| X is INCOME but the transaction is EXPENSE (or reverse) | 422 `CATEGORY_KIND_MISMATCH` ("This is an income category; pick an expense one.") |

Transaction detail: called from `TransactionService.create` (`@Transactional`), it **joins** that read-write transaction (REQUIRED). The `readOnly = true` of a joining method is ignored; the outer transaction's settings win. It only takes effect when the method is called on its own.

---

## 11. Error codes

| Code | HTTP | When |
|---|---|---|
| `VALIDATION_FAILED` | 400 | Bad body (`@Valid` failed). |
| `INVALID_PARAMETER` | 400 | Bad query param, e.g. `?kind=TRANSFER`. |
| `CATEGORY_NOT_FOUND` | 404 | Missing or another user's id; reorder with a wrong id. |
| `CATEGORY_NAME_TAKEN` | 409 | Active name clash (same user, same kind, ignoring case). |
| `CATEGORY_IN_USE` | 409 | Step 011: delete without `replaceWith` while it has transactions. |
| `CATEGORY_LIMIT_REACHED` | 422 | 200 active already (create / unarchive). |
| `CATEGORY_ARCHIVED` | 422 | Edit an archived one; step 011: use one in a transaction. |
| `CATEGORY_KIND_MISMATCH` | 422 | Step 011: income category on an expense or reverse. |
| `INVALID_REPLACEMENT_CATEGORY` | 422 | Bad `replaceWith`. |

Why 409 vs 422: 409 = conflicts with **another row's** state (a name taken, rows depending on it). 422 = the request is well-formed but breaks a business rule.

All come back as Problem Details:

```json
{
  "title": "Category name taken",
  "status": 409,
  "detail": "You already have a category with this name.",
  "code": "CATEGORY_NAME_TAKEN",
  "requestId": "<from RequestIdFilter>"
}
```

---

## 12. Logging

| Event | Level | Fields |
|---|---|---|
| Defaults created | INFO | `userId`, `count` |
| Created | INFO | `userId`, `categoryId`, `kind` |
| Updated / archived / unarchived | INFO | `userId`, `categoryId` |
| Reordered | INFO | `userId`, `kind`, `count` |
| Deleted | INFO | `userId`, `categoryId`, `replacedBy` |
| Name clash caught by index | INFO | no ids (rare race, kept for visibility) |

Category **names are not logged**. A custom name like "Therapy" or "Loan to brother" can be personal data. Ids only (AGENTS.md section 11).

---

## 13. Accounts vs categories — same pattern, small differences

| | Account | Category |
|---|---|---|
| Ownership via `findByIdAndUserId` | yes | yes |
| Archive with `archived_at` + partial unique name index | yes | yes (key also includes `kind`) |
| Immutable after create | `type`, `current_balance` (balance only via atomic update) | `kind` |
| Ordering | one list | **per kind** |
| Defaults at registration | no | 19 |
| Mapper | `AccountMapper` | `CategoryMapper` (first MapStruct one) |
| Holds money | yes | no; it is a label for reports |

That is why categories were a **USER WRITES** slice in the learning plan: same patterns as accounts, plus three new ideas (MapStruct, defaults in a joined transaction, delete-with-replacement).

---

## 14. Tests (`CategoryIntegrationTest`, Testcontainers Postgres)

| Test | Proves |
|---|---|
| `newUser_getsDefaultCategories_inOrder` | Registration creates 19, expense first, positions 0..n per kind. |
| `list_unknownKind_returns400` | `?kind=TRANSFER` → 400 `INVALID_PARAMETER`. |
| `create_usesDefaults_andGoesToTheEndOfItsKind` | icon `tag`, color `#6B7280`, `sortOrder` = last + 1. |
| `names_areUniquePerKind_ignoringCase` | "pets" clashes with "Pets" in EXPENSE, but is allowed in INCOME. |
| `create_invalidInput_returns400` | Bad icon / color / blank name. |
| `patch_changesNameIconColor` | Partial update, kind unchanged. |
| `archive_hidesFromList_andBlocksEdits` | Hidden by default, 422 on PATCH, visible with `includeArchived`. |
| `reorder_movesListedToTheTop_onlyWithinTheKind` | Listed first, rest after, other kind untouched. |
| `reorder_idOfOtherKind_returns404` | Mixing kinds is rejected. |
| `delete_withBadReplacement_returns422_andKeepsTheCategory` | Validation runs before the delete; nothing deleted. |
| `delete_withValidReplacement_orNone_returns204` | Both forms work today. |
| `otherUsersCategory_looksLikeItDoesNotExist` | User A vs user B: 404 on get/patch/archive/delete. |

---

## 15. Quick reference

| Method | Path | Body / params | Success |
|---|---|---|---|
| GET | `/api/v1/categories` | `?kind=EXPENSE\|INCOME&includeArchived=false` | 200 list |
| GET | `/api/v1/categories/{id}` | — | 200 |
| POST | `/api/v1/categories` | `{name, kind, icon?, color?}` | 201 |
| PATCH | `/api/v1/categories/{id}` | `{name?, icon?, color?}` | 200 |
| POST | `/api/v1/categories/{id}/archive` | — | 200 |
| POST | `/api/v1/categories/{id}/unarchive` | — | 200 |
| PUT | `/api/v1/categories/order` | `{kind, categoryIds[]}` | 200 active list |
| DELETE | `/api/v1/categories/{id}` | `?replaceWith=uuid` | 204 |

---

## 16. Try it (Swagger, dev profile)

1. Start: `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`, open `http://localhost:8080/swagger-ui.html`, register, **Authorize** with the access token.
2. `GET /api/v1/categories` → 19 rows, expense first. Count them.
3. `POST` `{"name":"Pets","kind":"EXPENSE"}` → note `icon: "tag"`, `color: "#6B7280"`, `sortOrder: 13`.
4. `POST` `{"name":"PETS","kind":"EXPENSE"}` → 409. Same with `"kind":"INCOME"` → 201. Why? (Hint: index key.)
5. Archive the EXPENSE "Pets", then create "Pets" again → 201. Now unarchive the old one → 409.
6. `PUT /order` with `{"kind":"EXPENSE","categoryIds":["<Pets id>"]}` → Pets on top. Try putting an INCOME id there → 404.
7. `DELETE /{FuelId}?replaceWith={SalaryId}` → 422 (other kind). `?replaceWith={TransportId}` → 204.
8. In Neon SQL editor, watch the rows:
   ```sql
   SELECT name, kind, sort_order, archived_at
   FROM categories WHERE user_id = '<your id>'
   ORDER BY kind, sort_order;
   ```
9. Build once, then open `backend/target/generated-sources/annotations/com/sm/spendly/category/mapper/CategoryMapperImpl.java` and read what MapStruct wrote for you.
