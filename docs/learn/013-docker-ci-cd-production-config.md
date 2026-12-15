# 013 — Docker, CI/CD and production configuration

> `Ctrl+Shift+V`. The runbook with every command is `docs/DEPLOYMENT.md`; this note explains *why*.

## 1. The concept

"Works on my machine" becomes "works on a server" in three moves:

1. **Package** the app with exactly the Java it needs → a Docker **image** (`backend/Dockerfile`).
2. **Configure** it from the outside → Spring **profile** `prod` + environment variables (no secrets in code or image).
3. **Automate** test → build → ship → verify → **GitHub Actions** (`.github/workflows/`).

## 2. Under the hood

### 2.1 Spring profiles and externalized configuration

Spring merges property sources in a fixed order; later ones win:
`application.properties` → `application-prod.properties` (when `SPRING_PROFILES_ACTIVE=prod`) → **environment variables**.

- `application.properties`: safe defaults for everywhere (docs off, UTC, no stack traces).
- `application-prod.properties`: production wiring with `${DB_URL}` placeholders, graceful shutdown, proxy headers, Swagger on (decision).
- `/opt/spendly/.env` → `env_file` in compose → environment variables in the container → fill the placeholders.

Relaxed binding: env var `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=8` overrides
`spring.datasource.hikari.maximum-pool-size` without rebuilding. Same image, different config per environment
(the "12-factor" rule).

### 2.2 The Dockerfile, line by line

| Part | Why |
|---|---|
| `FROM eclipse-temurin:17-jdk AS build` | Build needs a JDK + Maven; this stage is thrown away |
| `COPY mvnw pom.xml` → `dependency:go-offline` → then `COPY src` | Docker caches layers: dependencies download again only when `pom.xml` changes |
| `-DskipTests package` | Tests already ran in CI on the same commit |
| `extract --layers --launcher` | Splits the fat jar: dependencies (big, rarely change) / loader / snapshots / application (small, changes every commit). A redeploy ships only the changed layer to a registry; locally it builds faster |
| `FROM eclipse-temurin:17-jre` | Runtime only: smaller, fewer tools for an attacker |
| `useradd spendly` + `USER spendly` | A bug in the app can't act as root in the container |
| `JAVA_TOOL_OPTIONS` | See 2.3 |
| `HEALTHCHECK` | Docker marks the container unhealthy if `/actuator/health` stops saying UP |
| `JarLauncher` entrypoint | Starts the app from the extracted layers |

### 2.3 The JVM in a 1 GB container

- The JVM reads the **container's** memory limit (`mem_limit: 700m`), not the server's.
- `-XX:MaxRAMPercentage=60` → heap ≤ ~420 MB; the rest is metaspace, threads, JIT code, buffers.
- `-XX:+UseSerialGC`: one GC thread, least memory overhead: right for 1–2 vCPUs.
- `-XX:TieredStopAtLevel=1`: only the fast C1 compiler → quicker start, a bit less peak speed (fine at this traffic).
- Measured locally: **~290 MB** in use after start.
- 2 GB **swap** on the server: a safety net for the startup spike so the kernel's OOM killer doesn't stop the container.

### 2.4 Reverse proxy and TLS

Caddy listens on 80/443, gets a Let's Encrypt certificate for the DuckDNS name (HTTP-01 challenge on port 80),
renews it, and forwards to `app:8080` on Docker's internal network. The app never handles TLS and 8080 is never public.

Behind a proxy the app sees plain HTTP from Caddy. `server.forward-headers-strategy=framework` makes Spring
trust `X-Forwarded-Proto/Host`, so Swagger's "servers" URL is `https://<domain>`, not `http://app:8080`.

### 2.5 Graceful shutdown

`server.shutdown=graceful`: on `docker compose up -d` with a new image, Docker sends SIGTERM; Spring stops
accepting new requests and lets in-flight ones finish (≤ 20 s) before exiting. No half-written transactions:
they either commit or roll back.

### 2.6 CI vs CD

- **CI** (`ci.yml`, on pull requests): `./mvnw verify`, so main only gets green code. Testcontainers works because GitHub's Ubuntu runners have Docker.
- **CD** (`deploy.yml`, on push to main): `test` job → `deploy` job (`needs: test`).
  `docker save | gzip` → `scp` → `docker load` → `docker compose up -d` → `curl` the health URL until UP.
  `concurrency` prevents two deploys at once; the old image is kept as `:previous` for rollback.
- No container registry: nothing to log in to, nothing stored that could cost money.
- **Secrets split**: GitHub only knows how to *reach* the server (SSH key, host). DB password and JWT key live
  only on the server. A leaked GitHub secret can't read your database.

## 3. Walk-through: what happens when you merge a PR

1. GitHub starts `Deploy` on the merge commit.
2. `test`: fresh Ubuntu VM, JDK 17, Maven cache, `./mvnw -B verify` (Testcontainers Postgres).
3. `deploy`: `docker build` (layers), `docker save | gzip` (~200 MB), SSH key written from the secret, `scp` to `/opt/spendly/`.
4. On the server: tag current image `:previous`, `docker load`, `docker compose up -d` → compose sees a new image id → stops the old container (graceful) → starts the new one.
5. Spring Boot starts with profile `prod`: Flyway checks/migrates Neon prod (direct URL), Hikari opens the pooled connections.
6. Caddy keeps serving; requests during the ~40 s restart get a 502 (one container, no zero-downtime; acceptable for release 1).
7. `curl https://<domain>/actuator/health` → UP → job green.

## 4. Why this design

| Rejected | Why |
|---|---|
| Render/Railway | User chose EC2 (learning + control), free tier |
| `java -jar` with systemd, no Docker | Different Java per server, manual installs, no identical artifact between CI and prod |
| Build on the server | 1 GB is too small for Maven + JDK compile |
| GHCR / ECR registry | Login and storage on the server side; `docker save` over SSH is enough at this scale |
| Nginx + certbot | More config and a renewal cron; Caddy does TLS automatically |
| Secrets in GitHub env passed at deploy | Every secret in one more place; the server `.env` is the single source |
| Load balancer for HTTPS | ~$16/month; Caddy does it for free |

## 5. Common mistakes

- Committing `.env` or baking secrets into the image (`ENV DB_PASSWORD=...`): visible in `docker history`.
- Publishing 8080 (`ports: "8080:8080"`): bypasses HTTPS.
- No memory limit: the JVM sizes itself for the whole server and the OS starts killing processes.
- Flyway on the pooled URL: migration locks break under PgBouncer transaction mode.
- `mvnw` without the executable bit: CI fails with "Permission denied" (fixed: `git update-index --chmod=+x`).
- Running `DROP SCHEMA` on the wrong Neon branch.

## 6. Try it

1. `docker build -t spendly-backend:latest backend/` then `docker history spendly-backend:latest`: find the small application layer at the top.
2. `docker run --rm -p 8081:8080 --env-file backend/.env -m 700m spendly-backend:latest`, then `docker stats`.
3. After deploying: change a log message, merge, and watch Actions do everything; `docker compose logs -f app` on the server shows the graceful stop and the new start.
4. Roll back once on purpose with the command in `DEPLOYMENT.md`.
