# 013: Deploy the backend to AWS EC2 (free tier)

Release 1 backend is complete (auth, profile, accounts, categories, transactions, dashboard).
This step puts it on the internet for the Flutter app, at **zero cost** on the AWS free tier.

## Goal
`https://<name>.duckdns.org/api/v1/...` serves the API from an EC2 instance, over HTTPS, using
the Neon **prod** branch. Every merge to `main` runs the tests and redeploys automatically.
Tests also run on every pull request.

## User decisions (2026-12-15)
- Host: **AWS EC2**, the way a friend did it: Claude writes the Docker and GitHub Actions files plus
  a runbook; the user runs the server commands one by one (Claude has no AWS access).
- **Free tier only, no money**: the instance type marked "Free tier eligible" in the console
  (t2.micro or t3.micro, 1 GB RAM), region Mumbai `ap-south-1`.
- Domain: free **DuckDNS** subdomain, HTTPS by Caddy (automatic Let's Encrypt).
- Database: new Neon branch **prod** (dev data stays separate).
- Swagger UI: **on** in prod for now.

## Code inspected
`pom.xml` (Spring Boot 4.1.2, Java 17, actuator), `application.properties` (no secrets, docs off by
default), `application-dev.properties` (env-driven Neon URLs, Hikari 5, `.env` import), `.env.example`,
`SecurityConfig` (Swagger paths public only when `springdoc.api-docs.enabled=true`; `/actuator/health` public).

## Architecture

```
Flutter app ──HTTPS──▶ EC2 (Ubuntu 24.04, 1 GB + 2 GB swap)
                        ├─ caddy:2   :80/:443  TLS for <name>.duckdns.org, reverse proxy
                        └─ spendly   :8080     (only reachable from caddy, not public)
                                         │
                                         └──TLS──▶ Neon prod (pooled for app, direct for Flyway)
```

Deploy flow (no container registry, so nothing to pay or log in to):

```
push to main ─▶ GitHub Actions: ./mvnw verify (Testcontainers) ─▶ docker build
             ─▶ docker save | gzip ─▶ scp to EC2 ─▶ ssh: docker load && docker compose up -d
             ─▶ curl https://<domain>/actuator/health until UP (fails the job if not)
```

Why not build on the server: Maven + JDK on a 1 GB instance is slow and can run out of memory.
Why not GHCR/ECR: needs registry login on the server and counts against storage limits; `docker save`
over SSH is free and simple at this size (~100 MB gzipped).

## Decisions

### Docker image (`backend/Dockerfile`, `backend/.dockerignore`)
- Multi-stage: `eclipse-temurin:17-jdk` builds with `./mvnw -DskipTests package` (tests already ran
  in CI); `eclipse-temurin:17-jre` runs it.
- Spring Boot **layered jar** extracted (`java -Djarmode=tools -jar app.jar extract --layers`) so
  dependencies are a separate, cached image layer.
- Runs as a **non-root** user; `EXPOSE 8080`; Docker `HEALTHCHECK` on `/actuator/health`.
- JVM for 1 GB: `-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:TieredStopAtLevel=1`
  (≈ 450 MB heap max, small GC footprint, faster start). Set via `JAVA_TOOL_OPTIONS` so it's tunable from `.env`.

### `application-prod.properties` (new, no secrets)
- Same env variables as dev (`DB_URL`, `DB_MIGRATION_URL`, `DB_USERNAME`, `DB_PASSWORD`,
  `JWT_PRIVATE_KEY`, `JWT_KEY_ID`). No `.env` file import: Docker passes the variables.
- Hikari: `maximum-pool-size=5`, `connection-timeout=30000` (Neon cold start), `max-lifetime` < Neon's idle cut.
- `server.forward-headers-strategy=framework` (behind Caddy: correct scheme/host in Swagger and redirects).
- `server.shutdown=graceful` + 20 s timeout (finish in-flight requests on redeploy).
- `management.endpoint.health.show-details=never`, probes enabled.
- Swagger on (`springdoc.*.enabled=true`), as decided.
- Logging: INFO, console only (Docker keeps logs; rotation configured in compose).

### Server files (`deploy/`)
- `deploy/docker-compose.yml`: `spendly` (image `spendly-backend:latest`, `env_file: .env`, `restart: unless-stopped`,
  memory limit 700 MB, log rotation 10 MB × 3, port **not** published) + `caddy` (ports 80/443, volumes for certificates).
- `deploy/Caddyfile`: `{$DOMAIN} { reverse_proxy spendly:8080 }` + security headers.
- `deploy/.env.example`: server variables (DOMAIN, DB_*, JWT_*, JAVA_TOOL_OPTIONS, SPRING_PROFILES_ACTIVE=prod).

### GitHub Actions (`.github/workflows/`)
- `ci.yml`: on pull request to `main` → JDK 17, Maven cache, `./mvnw -B verify`.
- `deploy.yml`: on push to `main` (and manual "Run workflow") → verify → build image → save/gzip →
  scp to EC2 → `docker load`, `docker compose up -d`, prune old images → health check over HTTPS.
  `concurrency` group so two deploys never overlap.
- GitHub **secrets** (repo Settings → Secrets → Actions): `EC2_HOST`, `EC2_USER` (`ubuntu`),
  `EC2_SSH_KEY` (private key of a deploy-only key pair), `DEPLOY_DOMAIN`. **App secrets are not in GitHub**:
  they live only in `/opt/spendly/.env` on the server.

### Free-tier guardrails (in the runbook)
- One instance, ≤ 30 GB gp3 disk, Elastic IP attached (free while attached to a running instance on the
  legacy free tier; public IPv4 is otherwise billed hourly: the runbook says to check the account's free-tier
  page and to set a **$1 billing alarm / Budget** before anything else).
- 2 GB swap file so the JVM never gets OOM-killed during startup spikes.
- Security group: 22, 80, 443 from anywhere; 8080 closed. (Changed during build: GitHub Actions runners
  connect from changing IPs, so SSH can't be limited to one IP. Mitigation: key-only SSH, password login
  off (EC2 Ubuntu default), fail2ban, separate deploy key.)
- Neon: prod branch on the free plan (scales to zero; first request after idle ~1–3 s).

### Secrets
- New **prod JWT key** generated on the server (never the dev key). Logging out all dev tokens is
  automatic: different key = dev tokens rejected in prod.
- `.env` on the server `chmod 600`, owned by the deploy user.
- Deploy SSH key is separate from the user's personal key; only GitHub has the private half.

## Files (all CLAUDE WRITES)
- `backend/Dockerfile`, `backend/.dockerignore`
- `backend/src/main/resources/application-prod.properties`
- `deploy/docker-compose.yml`, `deploy/Caddyfile`, `deploy/.env.example`
- `.github/workflows/ci.yml`, `.github/workflows/deploy.yml`
- `docs/DEPLOYMENT.md`: the runbook (every click and command, in order) + troubleshooting
- `docs/learn/013-docker-ci-cd-production-config.md`
- `backend/.env.example` (note on prod), `README` section if one exists

## Runbook outline (`docs/DEPLOYMENT.md`, user runs it)
1. AWS: create account/log in, region Mumbai, **Budget alarm $1** first.
2. Neon: create branch `prod` from main; copy pooled + direct URLs.
3. DuckDNS: log in, create `<name>`.
4. EC2: launch Ubuntu 24.04, free-tier type, 30 GB gp3, new key pair, security group (22, 80, 443).
   Allocate + associate Elastic IP. Put the IP in DuckDNS.
5. SSH in; install Docker + compose plugin; add swap; create `/opt/spendly`; copy `docker-compose.yml`, `Caddyfile`.
6. Generate the prod JWT key on the server; write `/opt/spendly/.env` from the template; `chmod 600`.
7. Create a deploy key pair; public half in `~/.ssh/authorized_keys`; private half into GitHub secret `EC2_SSH_KEY`. Add the other secrets.
8. GitHub → Actions → "Deploy" → Run workflow (first deploy). Flyway creates the schema on Neon prod.
9. Check: `https://<name>.duckdns.org/actuator/health` → UP; `/swagger-ui.html` loads; register + login works.
10. Share the base URL with the Flutter developer.
Troubleshooting: logs (`docker compose logs -f spendly`), memory (`free -h`), certificate (`docker compose logs caddy`), Neon cold start, rollback (`docker tag` previous image).

## Spring / ops concepts this step teaches
- Spring **profiles** for environments and **externalized configuration** (env vars override properties).
- Multi-stage Docker builds, layered jars, non-root containers, health checks.
- JVM memory in containers (`MaxRAMPercentage`, Serial GC).
- Reverse proxy + TLS termination; `forward-headers-strategy`.
- Graceful shutdown; zero-secret CI.
- CI vs CD with GitHub Actions; deploying without a registry.

## Security
- No secret in the repo or the image (checked: `docker history`, `.dockerignore` excludes `.env`).
- 8080 never public; only Caddy is exposed. SSH key-only + fail2ban (open port, see above).
- `security-review` skill run on the new config before finishing.
- Swagger public is a conscious, temporary choice (every data endpoint still requires a JWT).
- Known gaps carried forward: no rate limiting (needs Redis), no email verification.

## Checks (what Claude can run locally)
1. `./mvnw -q verify` still passes.
2. `docker build` of `backend/` succeeds; `docker run` with the dev `.env` and `SPRING_PROFILES_ACTIVE=prod`
   against the Neon **dev** branch → `/actuator/health` UP, Swagger reachable, image runs as non-root, memory capped.
3. `docker compose -f deploy/docker-compose.yml config` validates.
4. Workflow YAML validated (actionlint if available, else a YAML parse).
The real deploy is done by the user following the runbook; Claude reviews their output/errors.

## Git
Branch `feature/deployment` from `feature/dashboard` (its PR isn't merged yet). Merge order:
dashboard PR, then deployment PR. The deploy workflow first runs on the merge to `main`, so the
runbook's server setup (steps 1–7) must be done **before** merging the deployment PR.
