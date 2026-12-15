# Spendly backend: code walkthrough (steps 001 to 010)

State of `feature/categories`, commit `9d4ba82`. Spring Boot 4.1.2, Spring Security 7, Hibernate 7, Java 17.

How to read this: open in VS Code and press `Ctrl+Shift+V` (Markdown preview). Use the outline
(`Ctrl+Shift+O`) to jump between sections.

## Contents

1. [Startup: what happens before the first request](#1-startup-what-happens-before-the-first-request)
2. [The request pipeline, class by class](#2-the-request-pipeline-class-by-class)
3. [JWT: issuing, validating, failing](#3-jwt-issuing-validating-failing)
4. [Refresh tokens: rotation and reuse detection](#4-refresh-tokens-rotation-and-reuse-detection)
5. [Auth flows in code](#5-auth-flows-in-code)
6. [User and profile](#6-user-and-profile)
7. [Accounts](#7-accounts)
8. [Categories](#8-categories)
9. [Cross-cutting code (`common/`)](#9-cross-cutting-code-common)
10. [Transaction boundaries map](#10-transaction-boundaries-map)
11. [Database schema](#11-database-schema)
12. [Endpoint reference](#12-endpoint-reference)
13. [Tests and why Docker](#13-tests-and-why-docker)
14. [File map](#14-file-map)
15. [Known gaps and production notes](#15-known-gaps-and-production-notes)

---

## 1. Startup: what happens before the first request

`SpendlyApplication.main` → `SpringApplication.run`. In order:

1. **Environment built.** `application.properties` is loaded, then `application-dev.properties` (profile `dev`).
   The dev file does `spring.config.import=optional:file:.env[.properties]`, so `backend/.env` is read
   as a properties file. `${DB_URL}`, `${JWT_PRIVATE_KEY}`... resolve from there or from OS env vars.
2. **Auto-configuration.** Starters on the classpath trigger `@AutoConfiguration` classes:
   - `spring-boot-starter-webmvc` → embedded Tomcat, `DispatcherServlet`, Jackson 3 `JsonMapper`.
   - `spring-boot-starter-data-jpa` → `HikariDataSource`, `LocalContainerEntityManagerFactoryBean` (Hibernate),
     `JpaTransactionManager`, Spring Data repository proxies.
   - `spring-boot-starter-flyway` → `Flyway` bean, run **before** the `EntityManagerFactory` is built.
   - `spring-boot-starter-security-oauth2-resource-server` → Spring Security filter infrastructure.
3. **`@ConfigurationProperties` bound and validated.** `JwtProperties` (`spendly.jwt.*`) and
   `RefreshTokenProperties` (`spendly.refresh-token.*`) are registered by `@EnableConfigurationProperties` on
   `JwtConfig`. Both are `@Validated`: a missing `JWT_PRIVATE_KEY` fails startup with the property name,
   not at the first login.
4. **Our `@Configuration` beans created:**
   | Bean | Where | What |
   |---|---|---|
   | `JwtKeys` | `JwtConfig.jwtKeys` | Parses base64 PKCS#8 private key, derives the public key from modulus + public exponent, rejects < 2048 bits |
   | `JwtEncoder` | `JwtConfig.jwtEncoder` | `NimbusJwtEncoder` over a one-key `JWKSet` (RSA key with `kid`) |
   | `JwtDecoder` | `JwtConfig.jwtDecoder` | `NimbusJwtDecoder.withPublicKey(...)`, pinned to RS256, validators = default (exp/nbf, 60 s skew) + issuer |
   | `PasswordEncoder` | `PasswordConfig` | `BCryptPasswordEncoder(12)` |
   | `SecurityFilterChain` | `SecurityConfig.apiSecurity` | The rules in section 2 |
   | `AuthenticationEntryPoint` | `SecurityConfig.problemDetailsEntryPoint` | Routes 401s into `GlobalExceptionHandler` |
   | `JsonMapperBuilderCustomizer` | `JacksonConfig.moneyAsString` | Every `BigDecimal` serialized as JSON string, plain notation |
   | `OpenAPI` + customizer | `OpenApiConfig` | Bearer scheme, `ApiProblem` schema, BigDecimal as `string/decimal` |
5. **Flyway migrates** using `spring.flyway.url` = `DB_MIGRATION_URL` (Neon **direct** host; PgBouncer in
   transaction mode breaks Flyway's session-level locking). It reads `db/migration/V*.sql`, compares with
   `flyway_schema_history`, applies the missing ones, each in its own transaction.
6. **Hibernate boots** with `ddl-auto=validate`: for every `@Entity` it checks the table and columns exist with
   compatible types (that's why `@Column(precision = 19, scale = 4)` matters). Mismatch → startup fails.
   Flyway owns the schema; Hibernate never changes it.
7. **Repository proxies.** For each `interface X extends JpaRepository<E, ID>` Spring Data builds a JDK proxy
   backed by `SimpleJpaRepository`; derived query methods (`findByIdAndUserId`) are parsed from the method name
   **at startup**: a typo in a property name fails boot.
8. **`@Transactional` proxies.** Every `@Service` with `@Transactional` methods is wrapped in a CGLIB subclass
   proxy holding a `TransactionInterceptor`. Other beans receive the **proxy**, not the raw object.
9. **MapStruct**: nothing at runtime. `CategoryMapperImpl` was generated at compile time
   (`target/generated-sources/annotations`) and is a plain `@Component`.
10. Tomcat starts on 8080. `spring.jpa.open-in-view=false`: no EntityManager stays open during view rendering,
    so lazy loading outside a service transaction fails loudly instead of firing hidden queries.

---

## 2. The request pipeline, class by class

Example: `PATCH /api/v1/accounts/{id}` with `Authorization: Bearer eyJ...` and a JSON body.

```
Tomcat (NIO thread from pool)
 └─ ApplicationFilterChain  (servlet filters, sorted by @Order)
     ├─ RequestIdFilter                          @Order(HIGHEST_PRECEDENCE)  ← ours
     │     MDC.put("requestId", ...), sets X-Request-Id header, times the request
     ├─ (Boot's CharacterEncodingFilter, FormContentFilter, ...)
     └─ DelegatingFilterProxy "springSecurityFilterChain"
         └─ FilterChainProxy → picks our SecurityFilterChain (it matches any request)
             ├─ DisableEncodeUrlFilter
             ├─ WebAsyncManagerIntegrationFilter
             ├─ SecurityContextHolderFilter        clears SecurityContext after the request
             ├─ HeaderWriterFilter                 X-Content-Type-Options, X-Frame-Options, Cache-Control...
             ├─ BearerTokenAuthenticationFilter    ← JWT validated here (section 3)
             ├─ RequestCacheAwareFilter
             ├─ SecurityContextHolderAwareRequestFilter
             ├─ AnonymousAuthenticationFilter      if nothing authenticated: AnonymousAuthenticationToken
             ├─ ExceptionTranslationFilter         turns AccessDenied/Authentication exceptions into 401
             └─ AuthorizationFilter                applies authorizeHttpRequests rules
 └─ DispatcherServlet
     ├─ RequestMappingHandlerMapping   → AccountController#update(UUID, UpdateAccountRequest)
     ├─ RequestMappingHandlerAdapter
     │   ├─ PathVariableMethodArgumentResolver → "{id}" → UUID (bad UUID → TypeMismatchException → 400 INVALID_PARAMETER)
     │   └─ RequestResponseBodyMethodProcessor
     │        ├─ JacksonJsonHttpMessageConverter: body → UpdateAccountRequest record
     │        │     (compact constructor runs here: strip name, uppercase color)
     │        └─ @Valid → Hibernate Validator → MethodArgumentNotValidException → 400 VALIDATION_FAILED
     ├─ AccountController.update(...)
     │     currentUser.id()  ← reads SecurityContextHolder (set by the bearer filter)
     │     accountService.update(userId, id, request)
     │        └─ CGLIB proxy → TransactionInterceptor
     │             begin: Hikari connection, autocommit=false, EntityManager bound to thread
     │             └─ AccountService.update (real object)
     │                  AccountRepository proxy → SimpleJpaRepository / JPQL → SQL → Neon
     │             commit: Hibernate flush (dirty checking → UPDATE), COMMIT, connection back to pool
     │             (RuntimeException → ROLLBACK)
     └─ return AccountResponse → Jackson → JSON (BigDecimal as "1250.50")
 ← back up through filters; RequestIdFilter logs "PATCH /api/v1/accounts/… -> 200 in 41 ms", MDC.remove
```

Any exception thrown in the controller/service path is caught by `DispatcherServlet` →
`HandlerExceptionResolver` chain → `ExceptionHandlerExceptionResolver` → `GlobalExceptionHandler`.
Exceptions thrown in **filters** never reach `DispatcherServlet`; that's why `ProblemDetailsAuthenticationEntryPoint`
manually calls the resolver (section 3.5).

### 2.1 `SecurityConfig.apiSecurity`: the rules

```java
.sessionManagement(STATELESS)       // no HttpSession, no JSESSIONID: SecurityContext is per request only
.csrf(disable)                      // no cookies carry credentials; token is in a header the attacker's page can't set
.formLogin(disable) .httpBasic(disable) .logout(disable)   // removes UsernamePasswordAuthenticationFilter, BasicAuthenticationFilter, LogoutFilter
.authorizeHttpRequests(
    POST /api/v1/auth/{register,login,refresh,logout} → permitAll
    GET  /actuator/health/**                          → permitAll
    GET  /v3/api-docs/**, /swagger-ui/**              → permitAll  (only if springdoc.api-docs.enabled=true, i.e. dev)
    anyRequest()                                      → authenticated()
)
.oauth2ResourceServer(jwt(defaults) + our entryPoint)   // installs BearerTokenAuthenticationFilter using our JwtDecoder bean
.exceptionHandling(our entryPoint)                      // ExceptionTranslationFilter uses it for "no token at all"
```

Rule order matters: first match wins. Unknown URLs fall into `anyRequest().authenticated()`, so without a
token you get 401 for `/api/v1/does-not-exist`, not 404: the URL map isn't discoverable anonymously.

CORS is not configured → no `CorsFilter` → browsers on other origins are blocked. A native mobile app
doesn't use CORS.

---

## 3. JWT: issuing, validating, failing

### 3.1 Anatomy of our access token

```
eyJraWQiOiJzcGVuZGx5LWRldi0xIiwiYWxnIjoiUlMyNTYifQ . eyJpc3MiOiJzcGVuZGx5Iiwic3ViIjoi... . <256-byte RSA signature, base64url>
        header (base64url JSON)                              payload (base64url JSON)               signature
```

Header: `{"kid":"spendly-dev-1","alg":"RS256"}`
Payload (claims), built in `TokenService.issueAccessToken`:

| Claim | Value | Purpose |
|---|---|---|
| `iss` | `spendly` (`spendly.jwt.issuer`) | Decoder rejects tokens from any other issuer |
| `sub` | user UUID | Identity. `CurrentUser.id()` parses this |
| `iat` | now | Issued at |
| `exp` | now + 15m (`spendly.jwt.access-token-ttl`) | Hard expiry |
| `jti` | random UUID | Unique token id: hook for a future deny-list, appears in DEBUG logs |

No email, no name, no roles. The payload is only base64: anyone holding the token can read it. The signature
proves integrity and origin, not secrecy.

### 3.2 Signing: `TokenService` + `JwtConfig.jwtEncoder`

```java
JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(properties.keyId()).build();
JwtClaimsSet claims = JwtClaimsSet.builder().issuer(..).subject(userId.toString())
        .issuedAt(now).expiresAt(now.plus(ttl)).id(UUID.randomUUID().toString()).build();
jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
```

`NimbusJwtEncoder` looks up a JWK in its `JWKSet` matching `kid` + `alg`, computes
`RSASSA-PKCS1-v1_5(SHA-256(base64url(header) + "." + base64url(payload)), privateKey)`, appends it.

**Why RS256 (asymmetric) and not HS256 (shared secret):**
- Only the server that holds the private key can **mint** tokens; anything with the public key can **verify**.
  In real systems the auth service signs, and N other services (or an API gateway) verify with the public key
  published at a JWKS endpoint (`/.well-known/jwks.json`). With HS256 every verifier holds the signing secret,
  so any compromised service can forge tokens for anyone.
- `kid` lets you rotate keys: publish new + old public keys, sign with new, keep verifying old until all old
  tokens expire (≤ 15 min), then drop it.

**Key handling (`JwtKeys`)**: one env var `JWT_PRIVATE_KEY` (PKCS#8, base64, one line). The public key is
rebuilt from `RSAPrivateCrtKey.getModulus()` + `getPublicExponent()`: one secret, can't mismatch.
`toString()` overridden on `JwtKeys`, `JwtProperties`, `IssuedRefreshToken`, `RegisterRequest` so secrets never
land in logs via accidental `log.info("{}", obj)`. The exception message never includes the input.

### 3.3 Validating: what `BearerTokenAuthenticationFilter` actually does

```
BearerTokenAuthenticationFilter.doFilterInternal
 1. DefaultBearerTokenResolver.resolve(request)
      reads "Authorization" header, regex ^Bearer (?<token>[a-zA-Z0-9-._~+/]+=*)$
      - no header        → returns null → filter does nothing, chain continues (request is anonymous)
      - malformed header → throws OAuth2AuthenticationException → 401
 2. new BearerTokenAuthenticationToken(token)
 3. AuthenticationManager (ProviderManager) → JwtAuthenticationProvider.authenticate
      3a. jwtDecoder.decode(token)                         ← our NimbusJwtDecoder
            - parse 3 parts; JSON-decode header
            - header alg must be RS256 (pinned) → blocks "alg":"none" and RS→HS key-confusion attacks
            - verify signature with the RSA public key
            - run validators: JwtTimestampValidator (exp, nbf, 60 s clock skew) + JwtIssuerValidator("spendly")
            any failure → BadJwtException / JwtValidationException → wrapped as InvalidBearerTokenException
      3b. JwtAuthenticationConverter.convert(jwt)
            authorities from "scope"/"scp" claims → we have none → empty list
            → new JwtAuthenticationToken(jwt, authorities, name = sub)
 4. success: SecurityContext ctx = createEmptyContext(); ctx.setAuthentication(jwtAuthToken);
             SecurityContextHolder.setContext(ctx)   // ThreadLocal for this request thread
    failure: SecurityContextHolder.clearContext();
             AuthenticationEntryPointFailureHandler → our entryPoint.commence(...) → 401, chain STOPS
 5. chain.doFilter(...)
```

Then `AuthorizationFilter` evaluates the rules from 2.1 against `SecurityContextHolder.getContext().getAuthentication()`:
- `JwtAuthenticationToken` (authenticated = true) → `authenticated()` passes.
- `AnonymousAuthenticationToken` (no header) on a protected path → `AccessDeniedException` →
  `ExceptionTranslationFilter` sees the user is anonymous → `entryPoint.commence(InsufficientAuthenticationException)` → 401.

Afterwards `SecurityContextHolderFilter` clears the ThreadLocal so the next request on this pooled Tomcat
thread starts empty (same reason `RequestIdFilter` does `MDC.remove`).

**Subtle point:** step 1–4 run for **every** request that carries a Bearer header, including public ones.
`POST /auth/login` with an expired `Authorization: Bearer ...` header → 401, before `permitAll` is even
consulted. The app must not attach the access token to login/register/refresh calls.

### 3.4 `CurrentUser`: the only source of the user id

```java
Authentication a = SecurityContextHolder.getContext().getAuthentication();
if (a instanceof JwtAuthenticationToken jwt) return UUID.fromString(jwt.getToken().getSubject());
throw new IllegalStateException(...);   // a public endpoint called it: programming bug → 500
```

Controllers call `currentUser.id()` and pass it as the **first argument** of every service method. Services
pass it into every repository query (`findByIdAndUserId`). No endpoint accepts a user id in path, query or
body. That's the ownership rule.

### 3.5 Making 401 look like every other error

Problem: the security filters run **before** `DispatcherServlet`, so `@RestControllerAdvice` can't see their
exceptions.

`ProblemDetailsAuthenticationEntryPoint.commence` calls
`handlerExceptionResolver.resolveException(request, response, null, authException)`, the same resolver
`DispatcherServlet` uses. It finds `GlobalExceptionHandler.handleAuthentication`:

```json
HTTP/1.1 401
WWW-Authenticate: Bearer
Content-Type: application/problem+json

{ "type":"about:blank", "title":"Unauthenticated", "status":401,
  "detail":"Authentication is required.", "instance":"/api/v1/accounts",
  "code":"UNAUTHENTICATED", "requestId":"5e0c..." }
```

The detail is identical for missing, expired, forged and wrong-issuer tokens. The reason is logged at DEBUG only.

### 3.6 401 decision table

| Request | Who rejects | Result |
|---|---|---|
| No `Authorization` header, protected path | `AuthorizationFilter` → `ExceptionTranslationFilter` → entryPoint | 401 `UNAUTHENTICATED` |
| `Authorization: Basic xyz` | resolver ignores non-Bearer → anonymous → as above | 401 |
| `Bearer abc` (not a JWT) | decoder parse error | 401 |
| Valid structure, signature by another key | signature check | 401 |
| `alg: none` / `alg: HS256` | algorithm pin | 401 |
| Expired more than 60 s ago | `JwtTimestampValidator` | 401 |
| `iss` ≠ `spendly` | `JwtIssuerValidator` | 401 |
| Valid token, user deleted since | passes security; service `load()` fails | 404 `USER_NOT_FOUND` (or empty lists) |
| Valid token, another user's account id | passes; `findByIdAndUserId` empty | 404 `ACCOUNT_NOT_FOUND` |

### 3.7 Stateless JWT: the trade-off, and what bigger systems do

- **No DB lookup per request.** Verification is CPU only (one RSA verify, ~0.05 ms). Scales horizontally:
  any instance with the public key can serve any request.
- **Cost: an access token can't be revoked before `exp`.** Logout-all, password change and account delete revoke
  refresh tokens immediately, but an already issued access token works up to 15 more minutes. The short TTL
  bounds the damage. Real-world mitigations when 15 min is too long: a Redis deny-list keyed by `jti` (checked in a
  custom `OAuth2TokenValidator`), a per-user `tokens_valid_after` timestamp compared with `iat`, or opaque
  tokens + introspection (RFC 7662) at the cost of a lookup per request.
- **No roles today.** When admin/roles exist, add a `roles` claim and map it in a custom
  `JwtAuthenticationConverter`, then use `hasRole(...)` rules or `@PreAuthorize`.

---

## 4. Refresh tokens: rotation and reuse detection

Files: `auth/service/RefreshTokenService.java`, `auth/repository/RefreshTokenRepository.java`,
`auth/entity/RefreshToken.java`, `V3__create_refresh_tokens.sql`.

### 4.1 Design

- **Opaque**, not a JWT: 32 bytes from `SecureRandom`, base64url without padding (43 chars).
  Opaque because it must be revocable, and every use hits the DB anyway.
- **Stored as SHA-256 hex** (`token_hash`, `UNIQUE`, CHECK `^[0-9a-f]{64}$`). A DB leak gives no usable tokens.
  SHA-256 not BCrypt: a 256-bit random value can't be brute-forced, so slowness buys nothing, and BCrypt's
  random salt would make lookup-by-hash impossible.
- **Family** (`family_id`): one per login (= one device session). Each rotation inserts a new row with the same
  family and revokes the old row.
- TTL 30 days (`spendly.refresh-token.ttl`), fixed per row (`expires_at`). Each rotation issues a fresh 30 days
  (sliding session).

### 4.2 `rotate(rawToken)`, one `@Transactional` method

```java
Optional<RefreshToken> found = repository.findByTokenHash(hash(rawToken));
if (found.isEmpty()) return Rejected(UNKNOWN);

RefreshToken current = found.get();
if (current.isRevoked() || repository.revokeIfActive(current.getId(), now) == 0) {
    repository.revokeFamily(current.getFamilyId(), now);    // kill the whole device session
    log.warn("Refresh token reuse detected ...");
    return Rejected(REUSED);
}
if (current.isExpiredAt(now)) return Rejected(EXPIRED);
IssuedRefreshToken next = issue(current.getUserId(), current.getFamilyId(), current.getDeviceLabel());
return Rotated(current.getUserId(), next);
```

`revokeIfActive` is the **atomic claim**:

```sql
UPDATE refresh_tokens SET revoked_at = :now, updated_at = :now
WHERE id = :id AND revoked_at IS NULL
```

Postgres takes a row lock for the UPDATE. Two concurrent refreshes with the same token: the first gets 1 row,
the second blocks on the lock, re-evaluates `revoked_at IS NULL` after the first commits, gets 0 rows, and is
treated as reuse. No "read, check, write" race.

### 4.3 Why `rotate` returns a sealed result instead of throwing

`@Transactional` rolls back on `RuntimeException`. If `rotate` threw `UnauthorizedException` after
`revokeFamily`, the rollback would **undo the revocation** and the thief stays logged in. So `rotate` commits
normally and returns `RotationResult.Rejected`; `AuthService.refresh` (no transaction) throws the 401
afterwards.

`RotationResult` is a `sealed interface` with records `Rotated` / `Rejected`, so the compiler knows every case.

### 4.4 Theft scenario

```
t0  login on phone            → family F: T1 (active)
t1  attacker copies T1
t2  attacker refreshes with T1 → T1 revoked, T2 issued to attacker (attacker is in)
t3  phone refreshes with T1    → T1 already revoked → REUSED → revokeFamily(F) kills T2
                                → phone gets 401 → shows login; attacker's T2 now dead too
```

Whichever party uses the stale token second triggers the kill. The attacker keeps at most one 15-minute access token.

### 4.5 Bulk updates (`@Modifying`)

`revokeIfActive`, `revokeFamily`, `revokeAllForUser` are JPQL `update` statements. They go **straight to SQL**,
bypassing the persistence context, so:
- `@UpdateTimestamp` doesn't fire → each query sets `updatedAt = :now` itself.
- Any `RefreshToken` already loaded in the same transaction keeps stale values in memory (that's why `rotate`
  checks `current.isRevoked()` from the loaded entity *before* the claim, and never re-reads it after).

---

## 5. Auth flows in code

### 5.1 Register: `POST /api/v1/auth/register`

```
AuthController.register(@Valid RegisterRequest)
 └─ AuthService.register                               NOT @Transactional
     ├─ email.toLowerCase(Locale.ROOT)                 (Locale.ROOT: avoids Turkish dotless-i)
     ├─ requireBcryptSafeLength(password)              > 72 UTF-8 bytes → 400 PASSWORD_TOO_LONG
     ├─ passwordEncoder.encode(password)               ~250 ms, done OUTSIDE any DB transaction
     └─ userService.createUser(email, hash, name)      → proxy → @Transactional begins
         ├─ existsByEmail(email) → true → 409 EMAIL_ALREADY_REGISTERED
         ├─ saveAndFlush(new User(...))                INSERT runs now, not at commit
         │    catch DataIntegrityViolationException:
         │      ConstraintNames.of(ex) == "users_email_key" → 409 (two registrations raced)
         ├─ categoryService.createDefaults(userId)     propagation REQUIRED → joins this transaction
         │    saveAll(19 Category rows)
         └─ commit: users row + 19 categories, atomically
 ← 201 UserResponse
```

Points:
- **Hash before the transaction.** A transaction holds a pooled connection (pool size 5 in dev). Holding it
  during 250 ms of CPU work would starve the pool under load.
- **`saveAndFlush`, not `save`.** `save` only queues the INSERT in the persistence context; the SQL would run at
  commit, after the `try` block, and the unique violation would surface as a generic 409 from the global handler.
- **Check then catch.** `existsByEmail` gives the normal-case answer; the unique constraint is the real guard
  against a race between two requests.
- **Self-invocation trap avoided.** `AuthService` → `UserService` is a call to another bean, so it goes through
  the proxy and `@Transactional` applies. A call from one method to another `@Transactional` method of the same
  class would bypass the proxy.

### 5.2 Login: `POST /api/v1/auth/login`

```java
Optional<LoginCredentials> credentials = userService.findLoginCredentials(email);  // readOnly tx, closed before BCrypt
String storedHash = credentials.map(LoginCredentials::passwordHash).orElse(null);
boolean tooLong = password.getBytes(UTF_8).length > 72;
if (storedHash == null || tooLong) {
    passwordEncoder.matches("timing-equalizer", dummyHash);   // burn the same ~250 ms
    throw loginFailed(reason);                                 // 401 INVALID_CREDENTIALS
}
if (!passwordEncoder.matches(password, storedHash)) throw loginFailed("bad_password");
IssuedRefreshToken rt = refreshTokenService.issueForLogin(userId, deviceLabel);   // new family
return tokens(userId, rt);                                     // access JWT + refresh token
```

- **User enumeration defence:** same status, same body and **same timing** for unknown email vs wrong password.
  Without `dummyHash`, an unknown email returns in ~5 ms and a real one in ~250 ms, which reveals which emails exist.
  `dummyHash` is a real BCrypt hash made in the constructor with the same cost factor.
- `LoginCredentials` (record: id + hash) is what leaves `UserService`, never the `User` entity.
- The failure reason is logged at DEBUG only; the INFO line is the same for every failure, and the email is never logged.

Response `TokenResponse`: `accessToken`, `tokenType: "Bearer"`, `expiresIn: 900`, `refreshToken`, `refreshTokenExpiresAt`.

### 5.3 Refresh, logout, logout-all

| Endpoint | Auth | Code path | Effect |
|---|---|---|---|
| `POST /auth/refresh` `{refreshToken}` | public | `AuthService.refresh` → `RefreshTokenService.rotate` | New pair, or 401 `INVALID_REFRESH_TOKEN` for unknown/expired/reused |
| `POST /auth/logout` `{refreshToken}` | public (token is the proof) | `revokeFamilyOf` | Revokes the device's family; unknown token silently ignored (idempotent) → 204 |
| `POST /auth/logout-all` | JWT | `revokeAllForUser(currentUser.id())` | Revokes every family of the user → 204 |

### 5.4 Change password: `POST /auth/change-password`

```
requireCurrentPassword(userId, current)    BCrypt check; wrong → 400 CURRENT_PASSWORD_INCORRECT
requireBcryptSafeLength(new)
userService.changePasswordHash(userId, encode(new))   tx 1
refreshTokenService.revokeAllForUser(userId)          tx 2   (logs out leaked sessions)
issueForLogin(userId, deviceLabel)                    tx 3   (fresh session for this device)
← TokenResponse
```

400 not 401 for a wrong current password: the app treats every 401 as "session dead, go to login". A typo in the
current-password field must not log the user out.

Not atomic across tx 1–3 on purpose (no connection held during two BCrypt ops). If tx 2 failed, the user has the
new password but old sessions remain; logout-all fixes it. Documented trade-off.

### 5.5 Delete account: `POST /auth/delete-account` `{password}`

`requireCurrentPassword` → `userService.deleteUser` → `userRepository.delete(user)` → `DELETE FROM users WHERE id=?`.
Postgres `ON DELETE CASCADE` on `refresh_tokens.user_id`, `accounts.user_id` and `categories.user_id` removes
everything. POST rather than DELETE because it carries a body (password confirmation), which many HTTP clients
and proxies drop on DELETE.

---

## 6. User and profile

### 6.1 `User` entity (`user/entity/User.java`)

- Extends `BaseEntity` (id, createdAt, updatedAt). `@Getter` only; no setters, no `@Data`.
- Enums stored with `@Enumerated(EnumType.STRING)`. `ORDINAL` would store 0/1/2 and silently change meaning if
  someone reorders the enum.
- Constructor sets defaults explicitly (`timezone="UTC"`, `MONDAY`, `SYSTEM`): Hibernate inserts every column,
  so DB `DEFAULT`s never apply to JPA inserts. They only back up raw SQL inserts.
- Intention-revealing mutators: `rename`, `changeCurrency`, `changeTimezone`, `changeWeekStart`, `changeTheme`,
  `changePasswordHash`, `completeOnboarding(now)` (idempotent: keeps the first timestamp).

### 6.2 `UserService.updateProfile`: dirty checking

```java
@Transactional
public UserResponse updateProfile(UUID id, UpdateProfileRequest request) {
    User user = load(id);                  // SELECT; entity becomes MANAGED; Hibernate snapshots its state
    if (request.name() != null) user.rename(request.name());
    ...                                    // only non-null fields change (PATCH semantics)
    return UserMapper.toResponse(user);    // no save() call
}                                          // commit → flush → compare with snapshot → UPDATE users SET ... WHERE id=?
```

No changes → no UPDATE. `@UpdateTimestamp` sets `updated_at` during flush.

`UpdateProfileRequest` validation: `@ValidCurrency` (custom, checks `java.util.Currency.getAvailableCurrencies()`),
`@ValidTimezone` (checks `ZoneId.of`), `@Size` name. Unknown `weekStart`/`theme` strings fail during Jackson
enum deserialization → 400 `MALFORMED_REQUEST`.

### 6.3 Onboarding

`POST /users/me/onboarding/complete` → `UserService.completeOnboarding`: currency null → 422 `CURRENCY_REQUIRED`
(`BusinessRuleException`), else sets `onboarded_at`. `UserResponse.onboardingCompleted` drives the app router.

Expected app sequence: login → `GET /users/me` → if `!onboardingCompleted`: `PATCH /users/me` (currency,
timezone, weekStart) → `POST /accounts` × n → `POST /users/me/onboarding/complete`.

### 6.4 `UserMapper`

Hand-written static mapper (before MapStruct was introduced). `User` → `UserResponse(id, name, email,
emailVerified, currency, timezone, weekStart, theme, onboardingCompleted, createdAt)`. `passwordHash` never leaves.

---

## 7. Accounts

Files: `account/**`, `V5__create_accounts.sql`.

### 7.1 The balance trap and `updatable = false`

Hibernate's default UPDATE writes **all** columns of the entity, not just the changed ones. Race:

```
A: load account (balance 100)     — user renames it
B: UPDATE balance = balance - 10  — an expense, commits → 90
A: commit → UPDATE accounts SET name=?, ..., current_balance=100 ...   ← B's expense is lost
```

Fix in `Account`:

```java
@Column(name = "current_balance", nullable = false, precision = 19, scale = 4, updatable = false)
private BigDecimal currentBalance;
```

Hibernate never includes it in an UPDATE. The only writer is:

```java
@Modifying(flushAutomatically = true, clearAutomatically = true)
@Query("update Account a set a.currentBalance = a.currentBalance + :delta, a.updatedAt = :now "
     + "where a.id = :id and a.userId = :userId")
int adjustBalance(UUID id, UUID userId, BigDecimal delta, Instant now);
```

`balance = balance + delta` is computed inside Postgres under the row lock, so concurrent movements serialize and
none are lost. `AccountBalanceConcurrencyTest` fires parallel adjustments and asserts the final sum.

- `flushAutomatically`: pending dirty changes (e.g. the new opening balance) are flushed **before** the bulk update.
- `clearAutomatically`: persistence context cleared **after**, so the next `load()` re-reads the fresh balance
  instead of the stale managed object.

Used today by `AccountService.update` when `openingBalance` changes (delta = new − old shifts the whole history).
Step 011 transactions will call it for every money movement.

### 7.2 `AccountService` methods

| Method | Tx | Logic |
|---|---|---|
| `list(userId, includeArchived)` | readOnly | Derived query ordered by `sortOrder, createdAt` |
| `get(userId, id)` | readOnly | `load()` = `findByIdAndUserId` → 404 `ACCOUNT_NOT_FOUND` |
| `summary(userId)` | readOnly | One aggregate JPQL → `AccountTotals` projection; net worth = assets − liabilities; adds user currency |
| `requireActiveAccount(userId, id)` | readOnly | For other features (transactions): 404 / 422 `ACCOUNT_ARCHIVED` |
| `create` | rw | limit 100 active → 422; credit fields only on CREDIT_CARD → 422; name pre-check → 409; defaults (icon from `AccountType.defaultIcon()`, color `#2563EB`, opening 0, include true); `sortOrder = max+1`; `saveAndFlush` catching the unique index |
| `update` | rw | Archived → 422; PATCH fields; rename uniqueness check excluding self; `flush` catching the clash; opening-balance delta via `adjustBalance`, then reload |
| `archive` / `unarchive` | rw | Sets/clears `archivedAt`; unarchive re-checks limit and name clash |
| `delete` | rw | Hard delete (OK while no transactions exist; step 011 will forbid it when history exists) |
| `reorder(ids)` | rw | `LinkedHashSet` dedupes keeping order; all ids must belong to the user (else 404); listed ones get 0..n, the rest follow; `moveTo` + dirty checking |

### 7.3 Net worth query

```java
select new com.sm.spendly.account.repository.AccountTotals(
  coalesce(sum(case when a.type <> :liability then a.currentBalance end), 0),
  coalesce(sum(case when a.type =  :liability then -a.currentBalance end), 0),
  count(a))
from Account a
where a.userId = :userId and a.archivedAt is null and a.includeInTotal = true
```

A constructor-expression **DTO projection**: no entities loaded, one row back, sums done by Postgres.
Credit card balances are negative when owed (−5000 = owe 5000), so `-balance` gives a positive liability.

### 7.4 Name uniqueness: two layers

1. Friendly pre-check: `activeNameExists` (JPQL, `lower(name)`, `archivedAt is null`) → 409 `ACCOUNT_NAME_TAKEN`.
2. Real guard: partial unique index `accounts_user_name_active_key ON (user_id, lower(name)) WHERE archived_at IS NULL`.
   `saveCatchingNameClash` / `flushCatchingNameClash` catch `DataIntegrityViolationException`, read the
   constraint name with `ConstraintNames.of(ex)`, and map it to the same 409. Any other constraint is rethrown.

### 7.5 `AccountMapper`: derived fields

```java
amountOwed      = liability ? max(-balance, 0) : null
availableCredit = liability && creditLimit != null ? creditLimit + balance : null
```

All money goes through `Money.forDisplay` (DB returns `1250.5000` → JSON `"1250.50"`). The app never computes these.

### 7.6 Request DTOs

`CreateAccountRequest` record: `@NotBlank @Size(max=50) name`, `@NotNull type`, `@Pattern` icon/color,
`@Digits(integer=15, fraction=4)` money (mirrors `NUMERIC(19,4)`), `@Min(1) @Max(31)` days. The compact
constructor strips the name and uppercases the color **before** `@Valid` runs. `type` is not updatable
(`updatable = false` on the entity and absent from `UpdateAccountRequest`): switching an asset to a liability
would flip the meaning of its balance.

---

## 8. Categories

Files: `category/**`, `V6__create_categories.sql`.

- **Default seeding:** `DefaultCategories.ALL` (13 EXPENSE + 6 INCOME templates). `createDefaults(userId)` assigns
  `sortOrder` per kind using `int[] nextPosition` indexed by `kind.ordinal()`, then `saveAll`. Called inside
  `UserService.createUser`'s transaction (**propagation REQUIRED**: joins the existing transaction, so a failure
  rolls back the user too). V6 backfills the same list in SQL for users created before V6; the two must stay in sync.
- **MapStruct** `CategoryMapper`: interface only; the generated `CategoryMapperImpl` is a Spring bean
  (`componentModel = SPRING`), injected into `CategoryService`. `unmappedTargetPolicy = ERROR`: a new response
  field with no source fails the **build**.
- **Uniqueness:** per user **per kind**: `categories_user_kind_name_active_key ON (user_id, kind, lower(name)) WHERE archived_at IS NULL`.
  "Gifts" can be both INCOME and EXPENSE.
- **`kind` is immutable** (`updatable = false`): moving Salary to expenses would corrupt every report.
- **`list(userId, kind?, includeArchived)`**: 4 derived queries (kind or not × archived or not), ordered by
  `kind, sortOrder, createdAt` (EXPENSE before INCOME by enum constant order).
- **`requireActiveCategory(userId, id, kind)`**: the API step 011 will call: exists + active + kind matches → else
  404 / 422 `CATEGORY_ARCHIVED` / 422 `CATEGORY_KIND_MISMATCH`.
- **`delete(userId, id, replaceWith?)`**: validates the replacement (not itself, exists for this user, active,
  same kind → else 422 `INVALID_REPLACEMENT_CATEGORY`). Today it deletes directly; step 011 adds
  "in use + no replacement → 409 `CATEGORY_IN_USE`" and "move transactions, then delete" in the same transaction.
- **`reorder(kind, ids)`**: like accounts but scoped to one kind (`findByUserIdAndKindAndIdIn`).
- Limit: 200 active categories.

---

## 9. Cross-cutting code (`common/`)

### 9.1 `BaseEntity` (`common/persistence`)

```java
@MappedSuperclass
@Id @GeneratedValue @UuidGenerator(style = VERSION_7) UUID id;
@CreationTimestamp Instant createdAt;   @UpdateTimestamp Instant updatedAt;
```

- **UUIDv7**: the first 48 bits are a millisecond timestamp, so inserts append to the right of the B-tree
  primary key index (v4 random UUIDs scatter inserts, splitting pages and bloating the index). Generated in Java.
- **equals**: same Hibernate class (via `Hibernate.getClass`, which unwraps lazy proxies) **and** non-null equal id.
- **hashCode**: class hash only, constant across the entity's lifecycle. If it used the id, an entity added to a
  `HashSet` before persist (id null) would be unfindable after persist.

### 9.2 Exceptions (`common/exception`)

```
RuntimeException
 └─ ApiException(ErrorCode, detail)      unchecked → rolls back @Transactional by default
     ├─ BadRequestException       400
     ├─ UnauthorizedException     401
     ├─ NotFoundException         404
     ├─ ConflictException         409
     └─ BusinessRuleException     422
```

`ErrorCode` enum: each constant has an `HttpStatus` and a title. The `code` field in responses is `name()`,
the stable contract the app switches on.

`GlobalExceptionHandler extends ResponseEntityExceptionHandler`:
- `@ExceptionHandler(ApiException)` → status from the code, `detail` = our message.
- `@ExceptionHandler(AuthenticationException)` → 401 + `WWW-Authenticate: Bearer` (reached via the entry point).
- `@ExceptionHandler(DataIntegrityViolationException)` → 409 `CONFLICT`, logs the constraint name, never the SQL.
- `@ExceptionHandler(Exception)` → 500 `INTERNAL_ERROR`, logs the stack at ERROR, returns a generic detail.
- Override `handleExceptionInternal`: every Spring MVC exception (bad JSON, 404 route, 405, 415, validation)
  passes through here. We map it to our code (`codeFor`), replace Spring's detail with hand-written safe text
  (`detailFor`; Spring's text can echo user input or class names), and add `errors: [{field, message}]` for validation.
- Every problem gets `code`, `instance` (path) and `requestId` (from the MDC).

Plus `server.error.include-stacktrace=never`, `include-message=never`, and Hikari
`logServerErrorDetail=false` (keeps parameter values out of PSQLException messages).

### 9.3 `RequestIdFilter` (`common/logging`)

`OncePerRequestFilter`, `@Order(HIGHEST_PRECEDENCE)`: runs before security, so even rejected requests have an id.
- Accepts the incoming `X-Request-Id` only if it matches `^[A-Za-z0-9-]{8,64}$` (blocks log injection via newlines),
  else generates a UUID.
- `MDC.put("requestId")`, so `logging.pattern.level=%5p [%X{requestId:-}]` prints it on every line of the request.
- Sets the response header before `chain.doFilter` (headers can't be added once the body is committed).
- `finally`: logs `METHOD path -> status in ms` (path without the query string; actuator at DEBUG), then
  `MDC.remove` because Tomcat threads are pooled.

### 9.4 Money

- Java `BigDecimal`, DB `NUMERIC(19,4)`, JSON string. `JacksonConfig` sets a config override for
  `BigDecimal.class` → `JsonFormat.Shape.STRING` + `WRITE_BIGDECIMAL_AS_PLAIN` (no `1E+3`). Reading accepts
  number or string.
- `Money.forDisplay`: strip trailing zeros, minimum scale 2. `Money.isZero` uses `compareTo`
  (`2.0.equals(2.00)` is false).
- `OpenApiConfig` replaces the BigDecimal schema with `type: string, format: decimal` so Swagger matches the wire format.

### 9.5 Validation (`common/validation`)

Custom constraints: `@ValidCurrency` → `CurrencyCodeValidator` (set built once from `Currency.getAvailableCurrencies()`),
`@ValidTimezone` → `TimezoneValidator` (`ZoneId.of`). Both treat `null` as valid ("not sent"); requiredness is
`@NotNull`'s job. Annotation members `message/groups/payload` are mandated by the Bean Validation spec.

### 9.6 Config properties

`JwtProperties` (`issuer`, `accessTokenTtl`, `keyId`, `privateKey`) and `RefreshTokenProperties` (`ttl`) are
records with `@ConfigurationProperties` + `@Validated`. `Duration` binds from `15m` / `30d`.

### 9.7 OpenAPI (`common/config/OpenApiConfig`, `common/web/ApiProblem`)

springdoc generates the spec from controllers + `@Operation/@ApiResponse/@Schema`. A global `bearerAuth` HTTP
scheme; `@SecurityRequirements` (empty) on public endpoints removes the lock icon. `ApiProblem` is a
documentation-only record describing the Problem Details shape. Disabled by default, enabled in `dev`.

---

## 10. Transaction boundaries map

| Class.method | `@Transactional` | Notes |
|---|---|---|
| `AuthService.*` | **none** | BCrypt (~250 ms) must not hold a connection; calls into transactional services |
| `UserService.createUser` | rw | `saveAndFlush` + `createDefaults` joins (REQUIRED) |
| `UserService.findLoginCredentials`, `getById`, `getLoginCredentials` | readOnly | |
| `UserService.updateProfile`, `completeOnboarding`, `changePasswordHash`, `deleteUser` | rw | dirty checking |
| `RefreshTokenService.issueForLogin`, `rotate`, `revokeFamilyOf`, `revokeAllForUser` | rw | `rotate` returns a result instead of throwing (4.3) |
| `AccountService` reads (`list`, `get`, `summary`, `requireActiveAccount`) | readOnly | `summary` calls `UserService.getById` (joins) |
| `AccountService` writes | rw | `adjustBalance` flush/clear |
| `CategoryService.createDefaults` | rw, REQUIRED | always joins `createUser`'s tx in practice |
| `CategoryService` reads / writes | readOnly / rw | |

What `readOnly = true` does: Spring sets the JDBC connection read-only hint and Hibernate's session to
`FlushMode.MANUAL`. No dirty-checking flush at commit, and Hibernate skips keeping snapshots for loaded entities.
Cheaper and safer.

Rollback rule: unchecked exceptions (`RuntimeException`, so all `ApiException`s) roll back; checked ones commit
unless `rollbackFor` is set. We only throw unchecked.

Proxy rules: only **public** methods called **from another bean** get the interceptor. Private methods and
`this.method()` calls skip it.

---

## 11. Database schema

All PKs `UUID` (v7 from Java), all timestamps `TIMESTAMPTZ` in UTC (`hibernate.jdbc.time_zone=UTC`).
User-owned tables: `user_id UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE`.

### `users` (V2, V4)

| Column | Type | Constraint |
|---|---|---|
| id | uuid | PK |
| email | text | NOT NULL, `UNIQUE users_email_key`, CHECK `email = lower(email)`, ≤ 254 |
| password_hash | text | nullable (future OAuth-only users), CHECK BCrypt regex `^\$2[aby]\$\d{2}\$.{53}$` |
| name | text | 1–100 |
| email_verified | boolean | default false |
| currency | text | nullable until onboarding, CHECK `^[A-Z]{3}$` |
| timezone | text | default `UTC` |
| week_start | text | IN (MONDAY, SATURDAY, SUNDAY) |
| theme | text | IN (SYSTEM, LIGHT, DARK) |
| onboarded_at | timestamptz | nullable (V4) |
| created_at, updated_at | timestamptz | NOT NULL |

Index: the unique index on `email` serves `findByEmail` / `existsByEmail`.

### `refresh_tokens` (V3)

| Column | Type | Constraint |
|---|---|---|
| user_id | uuid | FK cascade |
| family_id | uuid | NOT NULL |
| token_hash | text | `UNIQUE`, CHECK `^[0-9a-f]{64}$` |
| device_label | text | ≤ 100 |
| expires_at | timestamptz | NOT NULL |
| revoked_at | timestamptz | null = active |

Indexes: unique `token_hash` (every refresh/logout lookup), `(user_id)` (logout-all + FK cascade),
`(family_id)` (family revoke).

### `accounts` (V5)

| Column | Type | Constraint |
|---|---|---|
| user_id | uuid | FK cascade |
| name | text | 1–50 |
| type | text | IN 8 types |
| icon | text | `^[a-z0-9-]{1,50}$` |
| color | text | `^#[0-9A-F]{6}$` |
| opening_balance, current_balance | numeric(19,4) | default 0 |
| include_in_total | boolean | default true |
| archived_at | timestamptz | null = active |
| sort_order | int | NOT NULL |
| credit_limit | numeric(19,4) | ≥ 0 |
| statement_day, due_day | int | 1–31 |

CHECK `accounts_credit_fields_only`: non-credit-card rows must have all three credit fields NULL.
Indexes: partial unique `(user_id, lower(name)) WHERE archived_at IS NULL`; `(user_id, sort_order)` for the list screen.

### `categories` (V6)

| Column | Type | Constraint |
|---|---|---|
| user_id | uuid | FK cascade |
| name | text | 1–50 |
| kind | text | IN (INCOME, EXPENSE) |
| icon, color | text | same formats as accounts |
| archived_at | timestamptz | |
| sort_order | int | |

Indexes: partial unique `(user_id, kind, lower(name)) WHERE archived_at IS NULL`; `(user_id, kind, sort_order)` for the picker.
V6 also inserts the 19 defaults for existing users (`CROSS JOIN (VALUES ...)`, `gen_random_uuid()`).

### Why constraints duplicate Java validation

Defence in depth: DTO validation gives a friendly 400, the service gives a business 409/422, and the DB CHECK/UNIQUE
is the last line that holds even against a future bug, a raw SQL script or a race. The BCrypt CHECK makes storing a
plaintext password impossible.

---

## 12. Endpoint reference

Base `/api/v1`. Errors are always `application/problem+json` with `code`.

### Auth: `AuthController` → `AuthService`

| Method | Path | Auth | Body | Success | Errors |
|---|---|---|---|---|---|
| POST | `/auth/register` | public | `{name, email, password}` | 201 `UserResponse` | 400 `VALIDATION_FAILED`, `PASSWORD_TOO_LONG`; 409 `EMAIL_ALREADY_REGISTERED` |
| POST | `/auth/login` | public | `{email, password, deviceLabel?}` | 200 `TokenResponse` | 400; 401 `INVALID_CREDENTIALS` |
| POST | `/auth/refresh` | public | `{refreshToken}` | 200 `TokenResponse` | 401 `INVALID_REFRESH_TOKEN` |
| POST | `/auth/logout` | public | `{refreshToken}` | 204 | 400 |
| POST | `/auth/logout-all` | JWT | none | 204 | 401 |
| POST | `/auth/change-password` | JWT | `{currentPassword, newPassword, deviceLabel?}` | 200 `TokenResponse` | 400 `CURRENT_PASSWORD_INCORRECT`, `PASSWORD_TOO_LONG` |
| POST | `/auth/delete-account` | JWT | `{password}` | 204 | 400 `CURRENT_PASSWORD_INCORRECT` |

### Users: `UserController` → `UserService`

| Method | Path | Body | Success | Errors |
|---|---|---|---|---|
| GET | `/users/me` | none | 200 `UserResponse` | 404 `USER_NOT_FOUND` |
| PATCH | `/users/me` | `{name?, currency?, timezone?, weekStart?, theme?}` | 200 | 400 |
| POST | `/users/me/onboarding/complete` | none | 200 | 422 `CURRENCY_REQUIRED` |

### Accounts: `AccountController` → `AccountService`

| Method | Path | Success | Errors |
|---|---|---|---|
| GET | `/accounts?includeArchived=false` | 200 `[AccountResponse]` | |
| GET | `/accounts/summary` | 200 `{totalAssets, totalLiabilities, netWorth, accountCount, currency}` | |
| GET | `/accounts/{id}` | 200 | 404 `ACCOUNT_NOT_FOUND` |
| POST | `/accounts` | 201 | 400; 409 `ACCOUNT_NAME_TAKEN`; 422 `ACCOUNT_LIMIT_REACHED`, `CREDIT_CARD_FIELDS_ONLY` |
| PATCH | `/accounts/{id}` | 200 | 404; 409; 422 `ACCOUNT_ARCHIVED`, `CREDIT_CARD_FIELDS_ONLY` |
| POST | `/accounts/{id}/archive` | 200 | 404 |
| POST | `/accounts/{id}/unarchive` | 200 | 404; 409; 422 limit |
| PUT | `/accounts/order` `{accountIds:[...]}` | 200 list | 404 |
| DELETE | `/accounts/{id}` | 204 | 404 |

### Categories: `CategoryController` → `CategoryService`

| Method | Path | Success | Errors |
|---|---|---|---|
| GET | `/categories?kind=&includeArchived=false` | 200 list | 400 bad kind |
| GET | `/categories/{id}` | 200 | 404 `CATEGORY_NOT_FOUND` |
| POST | `/categories` `{name, kind, icon?, color?}` | 201 | 409 `CATEGORY_NAME_TAKEN`; 422 `CATEGORY_LIMIT_REACHED` |
| PATCH | `/categories/{id}` `{name?, icon?, color?}` | 200 | 404; 409; 422 `CATEGORY_ARCHIVED` |
| POST | `/categories/{id}/archive` / `unarchive` | 200 | 404; 409; 422 |
| PUT | `/categories/order` `{kind, categoryIds}` | 200 | 404 |
| DELETE | `/categories/{id}?replaceWith=` | 204 | 404; 409 `CATEGORY_IN_USE` (from 011); 422 `INVALID_REPLACEMENT_CATEGORY` |

### Infra

`GET /actuator/health` (public; details only in dev). `/swagger-ui.html`, `/v3/api-docs` (dev only).

---

## 13. Tests and why Docker

`./mvnw verify` runs everything. Integration tests import `TestcontainersConfiguration`:

```java
@Bean @ServiceConnection
PostgreSQLContainer postgresContainer() { return new PostgreSQLContainer("postgres:18-alpine"); }
```

`@ServiceConnection` makes Spring Boot point `spring.datasource.*` (and Flyway) at the container's random port.
The container is reused across test classes in one JVM run and removed by Testcontainers' Ryuk sidecar at the end.

**Why a real Postgres in Docker instead of H2:** our schema relies on Postgres-specific behaviour that H2
doesn't implement or implements differently: regex CHECKs (`~`), partial unique indexes with expressions
(`lower(name) WHERE archived_at IS NULL`), `TIMESTAMPTZ` semantics, `gen_random_uuid()`, row locking for the atomic
`revokeIfActive` claim, and the concurrency test on `adjustBalance`. A green H2 run would prove nothing about Neon.
**Why not Neon for tests:** shared state between runs and developers, network latency, cost, cold starts.
Docker gives an identical, isolated, disposable database per run. The app itself (dev) runs against Neon; there is
no docker-compose.

| Test class | Kind | Covers |
|---|---|---|
| `FlywayBaselineTest` | integration | All migrations apply, Hibernate validate passes |
| `UserRepositoryTest` | `@DataJpaTest` + container | Constraints (lowercase email, BCrypt CHECK), derived queries |
| `RegistrationIntegrationTest` | full context | Register end to end, duplicate email, default categories |
| `SecurityIntegrationTest` | full context | 401 cases from section 3.6, public endpoints |
| `RefreshTokenIntegrationTest` | full context | Rotation, reuse revokes family, logout, logout-all |
| `AuthControllerTest` | `@WebMvcTest` slice | HTTP mapping, validation → 400, service mocked |
| `AuthServiceTest`, `TokenServiceTest` | unit (Mockito) | Login timing path, claims content |
| `ProfileIntegrationTest`, `UserServiceTest` | integration / unit | PATCH, onboarding rule, change password, delete cascade |
| `AccountIntegrationTest` | full context | CRUD, net worth, credit rules, A-vs-B ownership 404 |
| `AccountBalanceConcurrencyTest` | integration | Parallel `adjustBalance` loses nothing |
| `CategoryIntegrationTest` | full context | Defaults, kind uniqueness, replacement rules, A-vs-B |
| `GlobalExceptionHandlerTest` | slice | Problem Details shape and codes |
| `RequestIdFilterTest` | unit | Header acceptance/rejection, MDC cleanup |
| `OpenApiDocsIntegrationTest` | integration | Spec served in dev, hidden otherwise |
| `JwtKeysTest`, `MoneyTest`, `ValidatorsTest` | unit | Key parsing, money formatting, custom validators |

---

## 14. File map

```
com.sm.spendly
├── SpendlyApplication                    @SpringBootApplication entry point
├── common/
│   ├── config/
│   │   ├── JacksonConfig                 BigDecimal → JSON string
│   │   ├── JwtProperties                 spendly.jwt.* (validated record)
│   │   ├── RefreshTokenProperties        spendly.refresh-token.ttl
│   │   ├── PasswordConfig                BCryptPasswordEncoder(12) bean
│   │   └── OpenApiConfig                 springdoc: bearer scheme, ApiProblem, decimal schema
│   ├── security/
│   │   ├── SecurityConfig                SecurityFilterChain rules
│   │   ├── JwtConfig                     JwtKeys, JwtEncoder, JwtDecoder beans
│   │   ├── JwtKeys                       parse private key, derive public key
│   │   ├── CurrentUser                   SecurityContext → user UUID (sub)
│   │   └── ProblemDetailsAuthenticationEntryPoint   401 → GlobalExceptionHandler
│   ├── exception/
│   │   ├── ErrorCode                     stable codes + status + title
│   │   ├── ApiException (+ BadRequest/Unauthorized/NotFound/Conflict/BusinessRule)
│   │   ├── GlobalExceptionHandler        everything → Problem Details
│   │   └── ValidationError               {field, message}
│   ├── logging/RequestIdFilter           request id, MDC, access log line
│   ├── persistence/
│   │   ├── BaseEntity                    UUIDv7 id, timestamps, equals/hashCode
│   │   └── ConstraintNames               constraint name from DataIntegrityViolationException
│   ├── money/Money                       forDisplay, isZero
│   ├── validation/                       @ValidCurrency, @ValidTimezone + validators
│   └── web/ApiProblem                    Swagger-only schema of an error body
├── auth/
│   ├── controller/AuthController         7 endpoints
│   ├── service/AuthService               register, login, refresh, logout(s), change password, delete
│   ├── service/TokenService              sign access JWT
│   ├── service/RefreshTokenService       issue, rotate, revoke
│   ├── entity/RefreshToken               refresh_tokens row
│   ├── repository/RefreshTokenRepository findByTokenHash + 3 bulk revokes
│   └── dto/                              RegisterRequest, LoginRequest, RefreshTokenRequest,
│                                         ChangePasswordRequest, DeleteAccountRequest, TokenResponse
├── user/
│   ├── controller/UserController         /users/me (3 endpoints)
│   ├── service/UserService               owns users table; createUser seeds categories
│   ├── entity/User, WeekStart, ThemePreference
│   ├── repository/UserRepository         existsByEmail, findByEmail
│   ├── mapper/UserMapper                 hand-written
│   └── dto/UserResponse, UpdateProfileRequest, LoginCredentials
├── account/
│   ├── controller/AccountController      9 endpoints
│   ├── service/AccountService            rules, limits, net worth, reorder
│   ├── entity/Account, AccountType       balance updatable=false; type → defaultIcon, isLiability
│   ├── repository/AccountRepository      ownership-scoped queries, adjustBalance, totals
│   ├── repository/AccountTotals          projection record
│   ├── mapper/AccountMapper              + amountOwed, availableCredit
│   └── dto/Create/Update/Reorder requests, AccountResponse, AccountSummaryResponse
└── category/
    ├── controller/CategoryController     9 endpoints
    ├── service/CategoryService           defaults, CRUD, replacement rules
    ├── service/DefaultCategories         19 templates
    ├── entity/Category, CategoryKind
    ├── repository/CategoryRepository
    ├── mapper/CategoryMapper             MapStruct interface
    └── dto/...
resources/
├── application.properties                prod-safe defaults (docs off, no stack traces)
├── application-dev.properties            .env import, Neon URLs, docs on
└── db/migration/V1..V6
```

---

## 15. Known gaps and production notes

Things deliberately not done yet. Deployment planning should account for them.

| Gap | Risk | Planned |
|---|---|---|
| No rate limiting on login/register/refresh | Credential stuffing; BCrypt cost is CPU DoS amplification | Redis step (bucket per IP + per email) |
| No email verification or password reset | Fake emails; locked-out users | Needs an email provider |
| Access token valid ≤ 15 min after logout/password change | Small window | Accept, or `jti` deny-list in Redis |
| No `application-prod.properties` yet | Prod needs pooled URL with `prepareThreshold=0`, Hikari sizing, `server.forward-headers-strategy` behind a proxy, health probes | Deployment step |
| Account hard delete ignores history | Fine today; wrong after transactions exist | Step 011 adds a "has transactions → archive only" rule |
| Category `CATEGORY_IN_USE` not enforced | Same | Step 011 |
| Single JWT key, no JWKS endpoint | Rotation needs a redeploy | Fine for a monolith; add a second `kid` when rotating |
| Expired refresh tokens never purged | Table grows | Scheduled cleanup job later |
