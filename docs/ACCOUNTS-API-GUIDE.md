# Accounts API: every endpoint explained

Open in VS Code, press `Ctrl+Shift+V`.

Code: `backend/src/main/java/com/sm/spendly/account/`
- `controller/AccountController.java`: 9 endpoints under `/api/v1/accounts`
- `service/AccountService.java`: the rules
- `repository/AccountRepository.java`: the queries
- `mapper/AccountMapper.java`: entity → JSON shape

All endpoints need `Authorization: Bearer <accessToken>`. The owner is always taken from the token
(`currentUser.id()`), never from the URL. The `{id}` in the URL only says *which* account; the service looks it
up with `findByIdAndUserId(id, me)`, so someone else's account id behaves exactly like an id that doesn't exist (404).

---

## 0. Example data used in this guide

Ravi (currency INR) has these accounts:

| # | name | type | openingBalance | currentBalance | includeInTotal | archived | sortOrder |
|---|---|---|---|---|---|---|---|
| A | Cash | CASH | 2000 | 2000 | true | no | 0 |
| B | HDFC Savings | BANK | 50000 | 50000 | true | no | 1 |
| C | HDFC Credit Card | CREDIT_CARD | -5000 | -5000 | true | no | 2 |
| D | Zerodha | INVESTMENT | 100000 | 100000 | **false** | no | 3 |
| E | Old Wallet | WALLET | 300 | 300 | true | **yes** | 4 |

Card C has `creditLimit 100000`, `statementDay 5`, `dueDay 25`.

**Credit card sign rule:** a card is a liability. Its balance is negative when money is owed:
`-5000` means "I owe 5000". Spending (step 011) makes it more negative; paying the bill (a transfer into the
card) brings it back towards 0.

---

## 1. The `AccountResponse` object (what most endpoints return)

Every endpoint except `summary` and `delete` returns this shape (one object or a list):

```json
{
  "id": "0193a6f2-8c41-7b2e-9d10-5f6a7b8c9d0e",
  "name": "HDFC Credit Card",
  "type": "CREDIT_CARD",
  "icon": "credit-card",
  "color": "#DC2626",
  "openingBalance": "-5000.00",
  "currentBalance": "-5000.00",
  "liability": true,
  "includeInTotal": true,
  "archived": false,
  "sortOrder": 2,
  "creditLimit": "100000.00",
  "availableCredit": "95000.00",
  "amountOwed": "5000.00",
  "statementDay": 5,
  "dueDay": 25,
  "createdAt": "2026-12-10T09:15:22.481Z"
}
```

| Field | Meaning | How the app uses it |
|---|---|---|
| `id` | UUIDv7 | Pass in URLs (`/accounts/{id}`) and later when adding transactions |
| `name` | 1–50 chars, unique among the user's active accounts (case ignored) | Row title |
| `type` | CASH, BANK, SAVINGS, DEBIT_CARD, CREDIT_CARD, WALLET, INVESTMENT, OTHER. Fixed forever | Grouping and default icon |
| `icon` | Phosphor icon name | App maps it to an icon |
| `color` | `#RRGGBB` uppercase | Icon tint |
| `openingBalance` | Money in the account when the user started tracking it | Shown in edit screen |
| `currentBalance` | Opening + every movement (transactions from step 011) | Main number on the row |
| `liability` | `true` only for CREDIT_CARD | App shows "owed" instead of "balance" |
| `includeInTotal` | Counts in net worth? | Toggle in edit screen |
| `archived` | Hidden but kept | Only appears with `?includeArchived=true` |
| `sortOrder` | 0 = top | List order |
| `creditLimit` | Cards only, else `null` | Card detail |
| `availableCredit` | `creditLimit + currentBalance` (100000 + (−5000) = 95000). Cards with a limit only | "₹95,000 available" |
| `amountOwed` | `max(−currentBalance, 0)`. Cards only. `0.00` if paid off or overpaid. **Total outstanding**, not the amount due on the next bill (see note below) | "₹5,000 outstanding" |
| `statementDay`, `dueDay` | 1–31, cards only | Reminders (later step) |
| `createdAt` | UTC instant | Rarely shown |

> **`amountOwed` is not "amount due".** It is everything owed on the card right now. Purchases made after the
> last statement date belong to the *next* bill, so the amount due by `dueDay` is usually smaller. A future
> credit-card statements step (after transactions exist) will add `statementBalance`, `amountDue` (statement
> balance minus payments since), `minimumAmountDue` and `paymentDueDate`. The app must not label `amountOwed`
> as "due".

Money fields are **strings** (`"5000.00"`) so no digits are lost in JavaScript/Dart float parsing. The app
parses them with a decimal type. `availableCredit` and `amountOwed` are computed in `AccountMapper.toResponse`
so the app never does money math itself.

---

## 2. `GET /api/v1/accounts`: list my accounts

**Use for the user:** the Accounts screen (all wallets, banks and cards in their chosen order) and the account picker
when adding a transaction.

**Query param:** `includeArchived` (default `false`). `true` is for the "Archived accounts" screen.

**Flow**
```
AccountController.list(includeArchived)
 └─ AccountService.list(me, includeArchived)                  @Transactional(readOnly = true)
     ├─ includeArchived=false → repository.findByUserIdAndArchivedAtIsNullOrderBySortOrderAscCreatedAtAsc(me)
     │     SQL: SELECT ... FROM accounts WHERE user_id = ? AND archived_at IS NULL ORDER BY sort_order, created_at
     ├─ includeArchived=true  → findByUserIdOrderBySortOrderAscCreatedAtAsc(me)   (no archived filter)
     └─ map each with AccountMapper.toResponse
```
Index used: `accounts_user_sort_idx (user_id, sort_order)`.

**Response 200** for Ravi: array of A, B, C, D (E is archived so it's left out). With `includeArchived=true`: A–E.

Note: D (Zerodha) **is** in the list even though `includeInTotal=false`. That flag only affects the summary.

No pagination: a user has at most 100 active accounts.

---

## 3. `GET /api/v1/accounts/summary`: net worth

**Use for the user:** the header of the Accounts screen / dashboard card. "What am I worth right now?":
everything I have minus everything I owe.

**Flow**
```
AccountController.summary()
 └─ AccountService.summary(me)                                @Transactional(readOnly = true)
     ├─ repository.totals(me, CREDIT_CARD)        one aggregate query, result → AccountTotals record
     ├─ netWorth = assets − liabilities
     ├─ userService.getById(me).currency()       for formatting on the app
     └─ new AccountSummaryResponse(...) with Money.forDisplay on each amount
```

The query (JPQL in `AccountRepository.totals`), as SQL:
```sql
SELECT
  COALESCE(SUM(CASE WHEN type <> 'CREDIT_CARD' THEN current_balance END), 0)   AS assets,
  COALESCE(SUM(CASE WHEN type =  'CREDIT_CARD' THEN -current_balance END), 0)  AS liabilities,
  COUNT(*)                                                                     AS account_count
FROM accounts
WHERE user_id = ? AND archived_at IS NULL AND include_in_total = true;
```

The database does the adding and returns a single row. No account objects are loaded into Java.
This is the pattern every report will follow (AGENTS.md section 9).

**Which accounts count:** active **and** `includeInTotal = true`. For Ravi:

| Account | Counted? | Why | Contributes |
|---|---|---|---|
| A Cash | yes | | assets +2000 |
| B HDFC | yes | | assets +50000 |
| C Card | yes | liability | liabilities +5000 (−(−5000)) |
| D Zerodha | **no** | `includeInTotal=false` | |
| E Old Wallet | **no** | archived | |

**Response 200**
```json
{
  "totalAssets": "52000.00",
  "totalLiabilities": "5000.00",
  "netWorth": "47000.00",
  "accountCount": 3,
  "currency": "INR"
}
```

- `totalLiabilities` is positive ("you owe 5000"), easier for the UI.
- If a card is overpaid (balance +200), `-balance` = −200 reduces liabilities. Net worth stays mathematically right.
- `currency` is `null` before onboarding. The app should format with it, not with the phone locale.
- New user with no accounts: all `"0.00"`, `accountCount: 0` (thanks to `COALESCE`).

Why "include in total" exists: people track accounts they don't want in their net worth, such as a business account,
money held for someone else, or a long-term investment they don't want inflating the daily picture.

Routing note: `/summary` and `/{id}` don't clash. Spring prefers the literal path `/summary` over the pattern
`/{id}`.

---

## 4. `GET /api/v1/accounts/{id}`: one account

**Use for the user:** the account detail screen. Later this screen also shows that account's transaction history.

**Flow:** `AccountService.get(me, id)` → `load(me, id)` → `findByIdAndUserId(id, me)` →
`SELECT ... WHERE id = ? AND user_id = ?` → empty → `NotFoundException(ACCOUNT_NOT_FOUND)`.

**Response 200:** one `AccountResponse`. Archived accounts **are** returned (detail of an archived account is allowed).

**Errors**
| Case | Status | code |
|---|---|---|
| id doesn't exist | 404 | `ACCOUNT_NOT_FOUND` |
| id is another user's | 404 | `ACCOUNT_NOT_FOUND` (same answer: ids can't be probed) |
| id isn't a UUID (`/accounts/abc`) | 400 | `INVALID_PARAMETER` |

---

## 5. `POST /api/v1/accounts`: create

**Use for the user:** onboarding ("add your accounts with their current balances") and the "+ Add account" button.

**Body** (only `name` and `type` required):
```json
{
  "name": "HDFC Credit Card",
  "type": "CREDIT_CARD",
  "icon": "credit-card",
  "color": "#dc2626",
  "openingBalance": "-5000.00",
  "includeInTotal": true,
  "creditLimit": "100000.00",
  "statementDay": 5,
  "dueDay": 25
}
```

**What happens, in order** (`AccountService.create`, one `@Transactional`):

1. **Before the service:** Jackson builds `CreateAccountRequest`; its compact constructor strips the name
   (`"  Cash "` → `"Cash"`) and uppercases the color (`#dc2626` → `#DC2626`). Then `@Valid` checks: name not
   blank and ≤ 50, type present, icon/color format, money ≤ 15 digits + 4 decimals, credit limit ≥ 0, days 1–31.
   Failure → 400 `VALIDATION_FAILED` with `errors[]`.
2. **Limit:** `countByUserIdAndArchivedAtIsNull(me) >= 100` → 422 `ACCOUNT_LIMIT_REACHED`.
3. **Credit fields only on cards:** `creditLimit`/`statementDay`/`dueDay` sent with a non-card type → 422
   `CREDIT_CARD_FIELDS_ONLY`. (The DB CHECK `accounts_credit_fields_only` enforces the same.)
4. **Name clash pre-check:** `activeNameExists(me, name)` (case-insensitive, active only) → 409 `ACCOUNT_NAME_TAKEN`.
5. **Defaults filled in:** icon → `type.defaultIcon()` (CASH→`money`, BANK→`bank`, SAVINGS→`piggy-bank`,
   DEBIT_CARD/CREDIT_CARD→`credit-card`, WALLET→`wallet`, INVESTMENT→`chart-line-up`, OTHER→`circles-three`);
   color → `#2563EB`; openingBalance → 0; includeInTotal → true.
6. **Position:** `sortOrder = maxSortOrder(me) + 1`, so the account goes to the bottom of the list (first account gets 0).
7. **Entity:** `new Account(...)` sets `currentBalance = openingBalance`.
8. **Save:** `saveAndFlush` runs the INSERT now. If two requests raced past step 4 with the same name, the partial
   unique index `accounts_user_name_active_key` rejects the second one; it's caught and turned into the same 409.

**Response 201:** the new `AccountResponse`.

**Errors**
| Case | Status | code |
|---|---|---|
| Missing name/type, bad color, too many decimals | 400 | `VALIDATION_FAILED` |
| Unknown type string (`"type":"CRYPTO"`) | 400 | `MALFORMED_REQUEST` |
| Active account "Cash" exists, sending "cash" | 409 | `ACCOUNT_NAME_TAKEN` |
| 100 active accounts already | 422 | `ACCOUNT_LIMIT_REACHED` |
| `creditLimit` on a BANK | 422 | `CREDIT_CARD_FIELDS_ONLY` |

A name used only by an **archived** account is free ("Old Wallet" archived → you can create a new "Old Wallet").

For a credit card that already has a bill, the opening balance is sent **negative** (owe 5000 → `-5000.00`).

---

## 6. `PATCH /api/v1/accounts/{id}`: edit

**Use for the user:** the edit-account screen: rename, change icon/color, toggle "include in net worth", fix the
opening balance, change card limit or dates.

**Body:** only the fields to change. Missing or `null` = unchanged. `type` can't be sent (not in
`UpdateAccountRequest`, and the column is `updatable = false`).
```json
{ "name": "HDFC Salary", "openingBalance": "55000.00" }
```

**What happens** (`AccountService.update`, one `@Transactional`):

1. `load(me, id)` → 404 if not mine.
2. Archived → 422 `ACCOUNT_ARCHIVED` (unarchive first).
3. Credit fields on a non-card → 422 `CREDIT_CARD_FIELDS_ONLY`.
4. Name changed? → `activeNameExistsExcept(me, name, id)` (ignores itself, so "Cash" → "CASH" is allowed) → 409
   if taken → `account.rename(...)`.
5. icon, color, includeInTotal, creditLimit, statementDay, dueDay: each applied if sent (entity methods
   `changeIcon`, `changeColor`...). No `save()`: **dirty checking** writes the UPDATE.
6. `flushCatchingNameClash()`: forces the UPDATE now so a unique-index race gives a clean 409.
7. **Opening balance changed?** (compared with `compareTo`, so `50000.0` vs `50000.00` is "no change")
   - `delta = new − old` (55000 − 50000 = +5000)
   - `account.changeOpeningBalance(55000)`
   - `repository.adjustBalance(id, me, +5000, now)`:
     `UPDATE accounts SET current_balance = current_balance + 5000 WHERE id = ? AND user_id = ?`
   - reload the account (the in-memory one is stale after the bulk update cleared the persistence context)

   Why the current balance moves too: current = opening + all movements. If the starting point was wrong by 5000,
   every later balance is wrong by 5000.

   Why not just set `currentBalance` on the entity: `currentBalance` is `updatable = false`. Hibernate's UPDATE
   writes every column, so a rename running at the same time as a new expense could overwrite the expense's balance
   change with an old value. The atomic `balance = balance + delta` can't lose updates.

**Response 200:** the updated `AccountResponse`. For the example: name "HDFC Salary", opening 55000, current 55000.

**Errors:** 400 validation, 404 not mine, 409 name taken, 422 archived / credit fields.

---

## 7. `POST /api/v1/accounts/{id}/archive`: hide but keep

**Use for the user:** "I closed this bank account / stopped using this wallet, but I want its history in reports."

**What happens:** `load` → `account.archive(now)` sets `archived_at` (only if not already set, so calling it twice
keeps the first date) → dirty checking writes it.

**Effects of being archived**
- Gone from `GET /accounts` (unless `includeArchived=true`)
- Not counted in `/summary`
- Can't be edited (PATCH → 422 `ACCOUNT_ARCHIVED`)
- Its name is free for a new active account
- From step 011: can't receive new transactions (`requireActiveAccount` → 422), but its old transactions stay in reports

**Response 200:** `AccountResponse` with `"archived": true`.

---

## 8. `POST /api/v1/accounts/{id}/unarchive`: bring back

**Use for the user:** undo an archive.

**What happens**
1. `load` → 404 if not mine.
2. Already active → returns it unchanged (idempotent).
3. Active count ≥ 100 → 422 `ACCOUNT_LIMIT_REACHED`.
4. An active account took the same name while this one was archived → 409 `ACCOUNT_NAME_TAKEN`
   ("Rename one of them first").
5. `archived_at = null`, flush (catching an index race).

**Response 200:** `AccountResponse` with `"archived": false`. It keeps its old `sortOrder`.

---

## 9. `PUT /api/v1/accounts/order`: drag-and-drop reorder

**Use for the user:** long-press and drag accounts to put the most used ones on top.

**Body:** ids top to bottom (1–200 ids, none null):
```json
{ "accountIds": ["<C id>", "<A id>"] }
```

**What happens** (`AccountService.reorder`):
1. `LinkedHashSet`: removes duplicate ids, keeps the order sent.
2. `findByUserIdAndIdIn(me, ids)`. If fewer rows come back than ids sent (unknown or someone else's id) → 404, and
   nothing changes.
3. Builds the final order: the sent ids first, then **all other accounts of the user** in their current order.
   So the app may send just the moved ones or the full list.
4. Gives positions 0, 1, 2… via `account.moveTo(i)`; dirty checking writes only rows whose `sort_order` changed.

Example: current order A(0) B(1) C(2) D(3); send `[C, A]` → result C(0) A(1) B(2) D(3).

**Response 200:** the active accounts in the new order (same as `GET /accounts`), so the app can redraw directly.

**Errors:** 400 empty list / null id / > 200 ids, 404 unknown or foreign id.

---

## 10. `DELETE /api/v1/accounts/{id}`: permanent delete

**Use for the user:** remove an account added by mistake.

**What happens:** `load` → `repository.delete(account)` → `DELETE FROM accounts WHERE id = ?`.

**Response 204** No Content (empty body).

**Today vs later:** there are no transactions yet, so delete is always allowed. In step 011 an account **with
transactions** will refuse delete (409) and the user must archive it instead, so history and reports never break.

---

## 11. Quick reference

| Method | Path | Screen | Returns | Main errors |
|---|---|---|---|---|
| GET | `/accounts?includeArchived=` | Accounts list, picker | 200 `AccountResponse[]` | none |
| GET | `/accounts/summary` | Net worth header | 200 `AccountSummaryResponse` | none |
| GET | `/accounts/{id}` | Account detail | 200 `AccountResponse` | 404 |
| POST | `/accounts` | Add account, onboarding | 201 `AccountResponse` | 400, 409, 422 |
| PATCH | `/accounts/{id}` | Edit account | 200 `AccountResponse` | 400, 404, 409, 422 |
| POST | `/accounts/{id}/archive` | Archive action | 200 `AccountResponse` | 404 |
| POST | `/accounts/{id}/unarchive` | Archived list → restore | 200 `AccountResponse` | 404, 409, 422 |
| PUT | `/accounts/order` | Drag to reorder | 200 `AccountResponse[]` (active) | 400, 404 |
| DELETE | `/accounts/{id}` | Delete action | 204 | 404 |

## 12. Try it (Swagger)

1. `./mvnw spring-boot:run -Dspring-boot.run.profiles=dev`
2. Open `http://localhost:8080/swagger-ui.html`
3. `POST /auth/login` → copy `accessToken` → **Authorize** button → paste it
4. Create Cash (2000), a BANK (50000), a CREDIT_CARD (−5000, limit 100000), an INVESTMENT with `includeInTotal:false`
5. `GET /accounts/summary` → expect assets 52000, liabilities 5000, net worth 47000, count 3
6. Archive the bank → summary drops to assets 2000, net worth −3000
7. PATCH the cash opening balance to 2500 → `currentBalance` becomes 2500
8. Try creating "cash" again → 409 `ACCOUNT_NAME_TAKEN`
9. Log in as a second user and `GET /accounts/{first user's id}` → 404
