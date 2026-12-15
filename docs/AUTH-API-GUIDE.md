# Auth API: every file and endpoint explained

Open in VS Code, press `Ctrl+Shift+V`. Same format as `ACCOUNTS-API-GUIDE.md`.

---

## 0. Files

### `auth/` folder

| File | Type | Job |
|---|---|---|
| `controller/AuthController.java` | `@RestController` | 7 endpoints under `/api/v1/auth`. HTTP only |
| `service/AuthService.java` | `@Service`, **no** `@Transactional` | Orchestrates every flow: password checks, BCrypt, calls the other services |
| `service/TokenService.java` | `@Service` | Builds and signs the **access token** (JWT) |
| `service/RefreshTokenService.java` | `@Service`, `@Transactional` methods | Issues, rotates and revokes **refresh tokens** |
| `entity/RefreshToken.java` | `@Entity` | One row of `refresh_tokens` |
| `repository/RefreshTokenRepository.java` | Spring Data interface | Lookup by hash + 3 bulk "revoke" updates |
| `dto/RegisterRequest.java` | record | `{name, email, password}` |
| `dto/LoginRequest.java` | record | `{email, password, deviceLabel?}` |
| `dto/RefreshTokenRequest.java` | record | `{refreshToken}` (refresh and logout) |
| `dto/ChangePasswordRequest.java` | record | `{currentPassword, newPassword, deviceLabel?}` |
| `dto/DeleteAccountRequest.java` | record | `{password}` |
| `dto/TokenResponse.java` | record | What login / refresh / change-password return |

`auth/` has **no User entity and no UserRepository**. Everything about the user row goes through
`UserService` (`user/` feature). `auth/` owns only `refresh_tokens`.

### Pieces outside `auth/` that auth depends on

| File | Job |
|---|---|
| `common/security/SecurityConfig` | Which URLs are public; installs the JWT filter |
| `common/security/JwtConfig` | Creates the `JwtEncoder` (sign) and `JwtDecoder` (verify) beans |
| `common/security/JwtKeys` | Loads the RSA private key from `JWT_PRIVATE_KEY`, derives the public key |
| `common/security/CurrentUser` | Gives controllers the user id from the verified token |
| `common/security/ProblemDetailsAuthenticationEntryPoint` | Makes 401s look like every other error |
| `common/config/PasswordConfig` | `BCryptPasswordEncoder(12)` bean |
| `common/config/JwtProperties` | `spendly.jwt.issuer`, `access-token-ttl` (15m), `key-id`, `private-key` |
| `common/config/RefreshTokenProperties` | `spendly.refresh-token.ttl` (30d) |
| `user/service/UserService` | `createUser`, `findLoginCredentials`, `getLoginCredentials`, `changePasswordHash`, `deleteUser` |
| `user/dto/LoginCredentials` | `record(id, passwordHash)`: the only user data auth ever receives |

---

## 1. Two tokens, two jobs

| | Access token | Refresh token |
|---|---|---|
| Format | JWT, signed RS256 | Random 32 bytes, base64url (43 chars). Opaque: no meaning inside |
| Made by | `TokenService.issueAccessToken` | `RefreshTokenService.issue` |
| Lifetime | 15 minutes | 30 days, renewed on every use |
| Sent on | **every** API call: `Authorization: Bearer <jwt>` | **only** to `/auth/refresh` and `/auth/logout`, in the JSON body |
| Server stores it? | No. Verified by signature alone | Only its SHA-256 hash, in `refresh_tokens` |
| Can be revoked instantly? | No (lives until `exp`) | Yes (`revoked_at`) |
| App keeps it in | memory + secure storage | secure storage (`flutter_secure_storage`) |

Why two: verifying a JWT needs no database (fast, every request), but a JWT can't be cancelled. So it's kept
short-lived, and the long-lived, revocable refresh token is used to get new ones. Stealing an access token gives
≤ 15 minutes; stealing a refresh token is caught by rotation (section 4).

---

## 2. `TokenResponse` (returned by login, refresh, change-password)

```json
{
  "accessToken": "eyJraWQiOiJzcGVuZGx5LWRldi0xIiwiYWxnIjoiUlMyNTYifQ.eyJpc3MiOiJzcGVuZGx5Iiwic3ViIjoiMDE5M2E2ZjIt...",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "refreshToken": "q3Jw9mH0bS2xA7eK1vZt5Lr8Np4Yc6Ud0Wf3Gi9Oj2E",
  "refreshTokenExpiresAt": "2027-01-14T08:15:00Z"
}
```

| Field | Use in the app |
|---|---|
| `accessToken` | Put in the `Authorization` header of every call |
| `tokenType` | Always `Bearer` (the header prefix) |
| `expiresIn` | 900 s. The app may refresh a bit before this, or just wait for a 401 |
| `refreshToken` | Save in secure storage, **replacing** the old one. Single use |
| `refreshTokenExpiresAt` | After this, the user must log in again |

Built by `TokenResponse.bearer(...)`. `toString()` is overridden to print `***` for both tokens, so a log line can
never contain them.

What's inside the access token (decode the middle part at jwt.io to see it):
```json
{ "iss": "spendly", "sub": "0193a6f2-8c41-7b2e-9d10-5f6a7b8c9d0e",
  "iat": 1765786500, "exp": 1765787400, "jti": "5b1e...uuid" }
```
Only the user id. No email or name, because anyone holding the token can read the payload.

---

## 3. Endpoints

### 3.1 `POST /api/v1/auth/register`: create an account

**Public.** **User:** sign-up screen.

**Body**
```json
{ "name": "Ravi Kumar", "email": " Ravi@Mail.com ", "password": "correct-horse-42" }
```

**Validation** (`RegisterRequest`): the compact constructor strips name and email (the password is never touched:
spaces can be part of it). `@NotBlank`, `@Email`, email ≤ 254, name ≤ 100, password 8–72 characters.

**Flow**
```
AuthController.register(@Valid RegisterRequest)
 └─ AuthService.register                          no transaction
     1. email = " Ravi@Mail.com ".strip().toLowerCase(Locale.ROOT) → "ravi@mail.com"
     2. requireBcryptSafeLength(password)          > 72 UTF-8 bytes → 400 PASSWORD_TOO_LONG
     3. hash = passwordEncoder.encode(password)    BCrypt cost 12, ~250 ms, "$2a$12$..." (60 chars)
     4. userService.createUser(email, hash, name)  ── @Transactional starts here
          a. existsByEmail → 409 EMAIL_ALREADY_REGISTERED
          b. saveAndFlush(new User(...))           INSERT INTO users ...
          c. categoryService.createDefaults(id)    INSERT 19 categories (same transaction)
          d. COMMIT
```

**Response 201:** `UserResponse` (id, name, email, emailVerified=false, currency=null, timezone="UTC",
weekStart="MONDAY", theme="SYSTEM", onboardingCompleted=false, createdAt).

**No tokens are returned.** The app calls `/login` next. That keeps one code path for issuing tokens, and later,
when email verification exists, register won't have to change.

**Errors**
| Case | Status | code |
|---|---|---|
| Missing field, bad email, password < 8 | 400 | `VALIDATION_FAILED` (+ `errors[]`) |
| 72 chars but > 72 bytes (emoji, Telugu/Hindi letters are 3–4 bytes) | 400 | `PASSWORD_TOO_LONG` |
| Email already used (any case) | 409 | `EMAIL_ALREADY_REGISTERED` |

**Why these choices**
- **BCrypt before the transaction:** a DB connection is a scarce pooled resource (5 in dev). Holding one during
  250 ms of hashing would block other requests.
- **72-byte check:** BCrypt silently ignores bytes after 72. Without the check, two different long passwords with the
  same first 72 bytes would both work.
- **Two-layer duplicate check:** `existsByEmail` handles the normal case; the DB unique constraint
  `users_email_key` catches two registrations arriving at the same instant (caught in `UserService`, same 409).
- **DB CHECK on the hash:** `password_hash` must match the BCrypt pattern, so a bug can never store a plain password.
- Register does reveal "this email exists" (409). That's an accepted trade-off for a usable sign-up form; rate
  limiting (Redis step) is the real defence against people scanning for emails.

---

### 3.2 `POST /api/v1/auth/login`: get tokens

**Public.** **User:** login screen.

**Body**
```json
{ "email": "ravi@mail.com", "password": "correct-horse-42", "deviceLabel": "Pixel 8" }
```
`deviceLabel` is optional, ≤ 100 chars, stored with the session (a future "your devices" screen).
The password has **no** `@Size` rule here: a length rule on login would only hint at the password policy.

**Flow** (`AuthService.login`)
```
1. email lowercased
2. credentials = userService.findLoginCredentials(email)     readOnly tx: SELECT ... WHERE email = ?
                                                             returns Optional<LoginCredentials(id, hash)>
3. if no user, or no hash, or password > 72 bytes:
       passwordEncoder.matches("timing-equalizer", dummyHash)   ← spend the same ~250 ms anyway
       throw 401 INVALID_CREDENTIALS
4. if !passwordEncoder.matches(password, storedHash):  throw 401 INVALID_CREDENTIALS
5. refreshTokenService.issueForLogin(userId, deviceLabel)    tx: INSERT refresh_tokens (new family)
6. tokenService.issueAccessToken(userId)                     sign JWT (CPU only, no DB)
7. return TokenResponse
```

**Response 200:** `TokenResponse`.

**Errors**
| Case | Status | code | detail |
|---|---|---|---|
| Blank email/password, bad email format | 400 | `VALIDATION_FAILED` | |
| Unknown email | 401 | `INVALID_CREDENTIALS` | "Email or password is incorrect." |
| Wrong password | 401 | `INVALID_CREDENTIALS` | same |
| Password > 72 bytes | 401 | `INVALID_CREDENTIALS` | same |

**Why: stopping attackers from learning which emails are registered**
- Same status, same body for every failure.
- **Same time.** BCrypt takes ~250 ms. Without step 3's dummy check, an unknown email would answer in ~5 ms and a known
  one in ~250 ms, so a script could find valid emails by timing. `dummyHash` is a real BCrypt hash of a random value,
  made once in the `AuthService` constructor with the same cost factor, so both paths take equally long.
- Logs: INFO says only "Login failed"; the reason (`unknown_email`, `bad_password`...) is DEBUG and never includes the email.

**Why `LoginCredentials` and not `User`:** `AuthService` gets just id + hash. It can't accidentally serialize or
log the whole user, and `auth/` doesn't depend on the `User` entity.

---

### 3.3 `POST /api/v1/auth/refresh`: new token pair

**Public** (the refresh token itself proves who you are). **User:** invisible; the app does it automatically
when the access token expires.

**Body:** `{ "refreshToken": "q3Jw9mH0..." }`, at most 200 chars (ours are 43; the cap stops someone making the
server hash megabytes).

**Flow** (`AuthService.refresh` → `RefreshTokenService.rotate`, one transaction)
```
1. hash = SHA-256(rawToken) as hex
2. findByTokenHash(hash)                       not found → Rejected(UNKNOWN)
3. already revoked?                            → REUSED: revokeFamily(familyId) → Rejected(REUSED)
4. revokeIfActive(id, now) == 0 ?              (someone else claimed it this instant) → same as 3
5. expired?                                    → Rejected(EXPIRED)
6. issue(userId, SAME familyId, deviceLabel)   INSERT new row, new 30 days
7. COMMIT → back in AuthService: Rotated → sign new JWT → TokenResponse
            Rejected → throw 401 INVALID_REFRESH_TOKEN
```

**Response 200:** new `TokenResponse`. The old refresh token is dead from now on.

**Errors:** 400 `VALIDATION_FAILED` (blank); 401 `INVALID_REFRESH_TOKEN` for unknown, expired, revoked or
reused. All four get the same answer, because the app's only move is the same: clear tokens, show login.

Details of rotation, the atomic claim, and why `rotate` returns a result instead of throwing are in section 4.

---

### 3.4 `POST /api/v1/auth/logout`: log out this device

**Public.** **User:** "Log out" button.

**Body:** `{ "refreshToken": "..." }`

**Flow:** `RefreshTokenService.revokeFamilyOf(raw)` → find by hash → if found,
`UPDATE refresh_tokens SET revoked_at = now WHERE family_id = ? AND revoked_at IS NULL`.

**Response:** always **204**, even for an unknown or already-revoked token. Logout is idempotent: the app can retry
safely, and the response doesn't reveal whether a token was valid.

**Why public:** the user may press logout after the access token has expired. Requiring a JWT would force a
refresh just to log out.

**Why revoke the whole family, not one row:** the family is the device session. After rotations there are many
rows for it (all but one already revoked). Revoking the family guarantees nothing from this device survives.

The access token still works until it expires (≤ 15 min); the app deletes it from storage, so in practice it's gone.

---

### 3.5 `POST /api/v1/auth/logout-all`: log out everywhere

**Needs JWT.** **User:** "Log out of all devices" in settings (lost phone, suspicious activity).

**Flow:** `currentUser.id()` → `revokeAllForUser(id)` →
`UPDATE refresh_tokens SET revoked_at = now WHERE user_id = ? AND revoked_at IS NULL`.

**Response 204.** Every device fails its next refresh with 401 and goes to login. Includes the current device,
so the app should also clear its tokens.

Index used: `refresh_tokens_user_id_idx`.

---

### 3.6 `POST /api/v1/auth/change-password`

**Needs JWT.** **User:** Settings → Change password.

**Body**
```json
{ "currentPassword": "correct-horse-42", "newPassword": "battery-staple-77", "deviceLabel": "Pixel 8" }
```
New password: same rules as register (8–72 chars, ≤ 72 bytes).

**Flow** (`AuthService.changePassword`)
```
1. requireCurrentPassword(me, currentPassword)
      userService.getLoginCredentials(me) → BCrypt matches → else 400 CURRENT_PASSWORD_INCORRECT
2. requireBcryptSafeLength(newPassword)               → 400 PASSWORD_TOO_LONG
3. userService.changePasswordHash(me, encode(new))    tx: UPDATE users SET password_hash
4. refreshTokenService.revokeAllForUser(me)           tx: every device logged out
5. refreshTokenService.issueForLogin(me, deviceLabel) tx: fresh session for THIS device
6. return TokenResponse                               app replaces both stored tokens
```

**Why log out every device:** people change passwords because they think it leaked. Whoever had it must lose access
immediately, not keep a 30-day refresh token.

**Why 400 and not 401 for a wrong current password:** the app's network layer treats every 401 as "access token
expired → refresh → retry, or log out". A typo in the current-password field must just show an error under the field.

**Why three small transactions instead of one:** two BCrypt operations (~500 ms) would otherwise hold a DB
connection. Trade-off: if step 4 failed after step 3, old sessions would survive with the new password; the user can
run logout-all. Accepted and documented.

---

### 3.7 `POST /api/v1/auth/delete-account`

**Needs JWT.** **User:** Settings → Delete account (with a confirmation dialog asking for the password).

**Body:** `{ "password": "correct-horse-42" }`

**Flow:** `requireCurrentPassword` (wrong → 400 `CURRENT_PASSWORD_INCORRECT`) → `userService.deleteUser(me)` →
`DELETE FROM users WHERE id = ?` → Postgres `ON DELETE CASCADE` removes refresh_tokens, accounts and categories
(and every future user-owned table).

**Response 204.** App clears tokens and goes to the welcome screen.

**Why POST and not DELETE:** it carries a body (the password). Bodies on DELETE requests are dropped or rejected by some
HTTP clients and proxies.

**Why ask for the password if there's already a JWT:** an unlocked phone in someone else's hand, or a stolen access
token, must not be enough to destroy all data.

After deletion, an access token issued earlier still passes the JWT filter for ≤ 15 min, but every service call does
`load(userId)` → 404 `USER_NOT_FOUND`, and the user's data rows no longer exist.

---

## 4. Refresh token lifecycle: rows in `refresh_tokens`

Ravi logs in on his phone, refreshes twice, then a thief replays an old token.

**After login** (family F1 created by `issueForLogin`)
| id | family | token_hash | revoked_at |
|---|---|---|---|
| r1 | F1 | sha(T1) | null |

**After refresh with T1** (`rotate`: claim r1, insert r2)
| id | family | revoked_at |
|---|---|---|
| r1 | F1 | 10:15 |
| r2 | F1 | null |

**After refresh with T2**
| r1 | F1 | 10:15 |
|---|---|---|
| r2 | F1 | 10:30 |
| r3 | F1 | null |

**Thief sends T1** (copied earlier): r1 is already revoked → **reuse** → `revokeFamily(F1)`:
| r1 | F1 | 10:15 |
|---|---|---|
| r2 | F1 | 10:30 |
| r3 | F1 | **10:41** |

Thief gets 401. Ravi's next refresh with T3 also gets 401 → login screen. Both parties are out. Ravi logs in again
(new family F2); the thief can't. WARN log: `Refresh token reuse detected userId=… familyId=F1 revokedTokens=1`.

Ravi's laptop (family F7) is untouched: families isolate devices.

### 4.1 The atomic claim (`revokeIfActive`)

```sql
UPDATE refresh_tokens SET revoked_at = :now, updated_at = :now
WHERE id = :id AND revoked_at IS NULL
```
Two requests with the same token at the same moment: Postgres row-locks for the first; the second waits, then sees
`revoked_at` no longer NULL → 0 rows → treated as reuse. A "SELECT, check in Java, then UPDATE" version would let both
succeed and issue two valid tokens from one.

Consequence for the app: **only one refresh at a time.** If two API calls get 401 together, the app must refresh once
and make the other wait for the result (single in-flight refresh in the Dio interceptor), or the second refresh is seen
as reuse and logs the device out.

### 4.2 Why `rotate` returns `RotationResult` instead of throwing

`@Transactional` rolls back when a `RuntimeException` leaves the method. On reuse, `rotate` has just run
`revokeFamily`. If it then threw, the rollback would **undo the revocation**, leaving the thief logged in. So it
returns `Rejected(REUSED)`, the transaction **commits**, and `AuthService.refresh` (no transaction) throws the 401
after that.

`RotationResult` is a `sealed interface` (`Rotated` | `Rejected`), so the compiler knows those are the only two cases.

### 4.3 Hashing: SHA-256, not BCrypt

- **Stored as a hash:** a database leak doesn't give anyone working tokens.
- **SHA-256 not BCrypt:** BCrypt is slow to resist guessing *weak* passwords. A token is 256 random bits, which can't be
  guessed, so slowness buys nothing. BCrypt also adds a random salt, so the same token hashes differently each time and
  `WHERE token_hash = ?` lookup would be impossible.
- CHECK `^[0-9a-f]{64}$` makes it impossible to store a raw token by mistake.

### 4.4 Bulk updates skip the entity layer

The three revoke methods are `@Modifying` JPQL updates: one SQL statement, no entities loaded. They bypass
Hibernate's persistence context, so `@UpdateTimestamp` doesn't run (each sets `updatedAt` itself), and an already
loaded `RefreshToken` object keeps its old values in memory.

---

## 5. Every request after login: how the JWT is checked

Full internals are in `CODEBASE-WALKTHROUGH.md` section 3. Short version:

```
Request: GET /api/v1/accounts   Authorization: Bearer eyJ...
 RequestIdFilter                     request id into logs
 BearerTokenAuthenticationFilter     (installed by .oauth2ResourceServer in SecurityConfig)
   DefaultBearerTokenResolver        pulls the token out of the header
   JwtAuthenticationProvider
     NimbusJwtDecoder.decode         ← JwtConfig.jwtDecoder bean
       algorithm must be RS256       (blocks "alg":"none" and algorithm-swap attacks)
       RSA signature verified with the public key
       exp / nbf checked (60 s clock skew), iss must be "spendly"
     → JwtAuthenticationToken(sub = user id)
   SecurityContextHolder.setContext(...)       per-thread, for this request only
 AuthorizationFilter                 path needs authenticated() → passes
 DispatcherServlet → AccountController
   currentUser.id()                  reads sub from SecurityContextHolder
 SecurityContextHolderFilter         clears the context at the end
```

Any failure → `ProblemDetailsAuthenticationEntryPoint` → `GlobalExceptionHandler.handleAuthentication` →
401 `UNAUTHENTICATED` with `WWW-Authenticate: Bearer`. Missing, expired and forged tokens all get the same answer.

No database query is made to authenticate a request. That's the point of a signed token, and why it can't be
revoked before `exp`.

### Public vs protected (`SecurityConfig`)

| Path | Access |
|---|---|
| `POST /auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout` | public |
| `GET /actuator/health` | public |
| Swagger (`/swagger-ui.html`, `/v3/api-docs`) | public in dev only |
| everything else, including unknown URLs | valid JWT required (401 otherwise) |

Gotcha: if the app sends an expired `Authorization` header **to a public endpoint** (e.g. `/auth/login`), the bearer
filter still checks it and answers 401. The app must send no Authorization header to register/login/refresh/logout.

---

## 6. The app side (what the Flutter client must do)

```
Startup:   refreshToken in secure storage?  no → login screen
                                           yes → POST /auth/refresh → ok: home / onboarding
                                                                   → 401: clear storage, login screen
Login:     POST /auth/login → store both tokens → GET /users/me → onboardingCompleted? home : onboarding
Any call:  add Authorization: Bearer <access>
   on 401 UNAUTHENTICATED:
       if no refresh in flight: start POST /auth/refresh (send no Authorization header)
       all other failed calls wait for that same refresh
       refresh ok   → store BOTH new tokens → retry the original calls once
       refresh 401  → clear tokens → login screen
Logout:    POST /auth/logout {refreshToken} → clear tokens (ignore network errors)
Password:  POST /auth/change-password → store BOTH returned tokens
Delete:    POST /auth/delete-account → clear tokens → welcome screen
```

The app switches on `code`, not on the message text:
| code | App reaction |
|---|---|
| `UNAUTHENTICATED` | refresh flow above |
| `INVALID_REFRESH_TOKEN` | log out locally |
| `INVALID_CREDENTIALS` | "Email or password is incorrect" on the login form |
| `EMAIL_ALREADY_REGISTERED` | error under the email field, offer login |
| `CURRENT_PASSWORD_INCORRECT` | error under the current-password field (no logout!) |
| `PASSWORD_TOO_LONG` | error under the password field |
| `VALIDATION_FAILED` | show `errors[].message` under each `errors[].field` |

---

## 7. Security decisions, and what real-world systems add

| Decision | Here | Common production additions |
|---|---|---|
| Password hashing | BCrypt cost 12 | Argon2id is the newer recommendation; BCrypt 12 is still acceptable |
| Token signing | RS256, key from env var, `kid` header | Key in a secrets manager / KMS; JWKS endpoint; scheduled key rotation |
| Access TTL | 15 min | 5–15 min typical |
| Refresh | Opaque, hashed, rotating, family reuse detection | Same pattern (OAuth 2.1 recommends rotation for mobile clients) |
| Session revocation | Refresh revoke; access lives ≤ 15 min | `jti` deny-list in Redis for instant cut-off |
| Brute force | **Not yet** | Rate limit per IP + per email (planned Redis step), lockout/backoff, CAPTCHA after N failures |
| Email ownership | **Not verified yet** | Verification link before sensitive actions; password reset by email (needs a mail provider) |
| Enumeration | Login: identical answer + timing. Register: 409 reveals existence | Register can answer "check your email" for both cases once email verification exists |
| Secrets in logs | `toString()` masked on every DTO/record holding a secret; only ids logged | Same, plus log scrubbing in the log pipeline |
| CSRF | Disabled: tokens in headers, no cookies | Must be on if tokens move to cookies (web clients) |
| Expired refresh rows | Kept forever | Scheduled purge job |

---

## 8. Quick reference

| Method | Path | Auth | Returns | Main errors |
|---|---|---|---|---|
| POST | `/auth/register` | public | 201 `UserResponse` | 400, 409 `EMAIL_ALREADY_REGISTERED` |
| POST | `/auth/login` | public | 200 `TokenResponse` | 400, 401 `INVALID_CREDENTIALS` |
| POST | `/auth/refresh` | public | 200 `TokenResponse` | 400, 401 `INVALID_REFRESH_TOKEN` |
| POST | `/auth/logout` | public | 204 | 400 |
| POST | `/auth/logout-all` | JWT | 204 | 401 |
| POST | `/auth/change-password` | JWT | 200 `TokenResponse` | 400 `CURRENT_PASSWORD_INCORRECT` / `PASSWORD_TOO_LONG` |
| POST | `/auth/delete-account` | JWT | 204 | 400 `CURRENT_PASSWORD_INCORRECT` |

## 9. Try it (Swagger, dev profile)

1. `POST /auth/register` → 201. Register the same email in capitals → 409.
2. `POST /auth/login` with a wrong password, then with an unknown email → identical 401 bodies.
3. Login correctly → copy `accessToken` → **Authorize**. `GET /users/me` → 200.
4. Paste the access token into jwt.io → see `iss`, `sub`, `exp`, `jti`, and nothing personal.
5. `POST /auth/refresh` with the refresh token → new pair. Send the **old** refresh token again → 401, then the **new**
   one → also 401 (family revoked by reuse detection).
6. Log in again; `POST /auth/logout-all`; refresh → 401.
7. Log in; `POST /auth/change-password` with a wrong current password → 400 (not 401). With the right one → new tokens;
   the old refresh token → 401.
8. In psql/Neon console: `SELECT family_id, revoked_at, expires_at FROM refresh_tokens ORDER BY created_at;` and match
   the rows to section 4.
