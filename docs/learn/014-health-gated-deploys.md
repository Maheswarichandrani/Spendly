# 014: Health-gated deploys and pinned SSH host keys

Files: `deploy/deploy.sh`, `.github/workflows/deploy.yml`, `docs/DEPLOYMENT.md` (7.3, 8, operations).
Builds on [013](013-docker-ci-cd-production-config.md) (Docker image, `HEALTHCHECK`, Actuator health).

## 1. The concept

**Health-gated deploy.** A deploy isn't "done" when the new container starts; it's done when the new
container proves it can serve. Until then, the old version must stay recoverable. If the proof never
comes, go back automatically instead of waiting for a human to notice errors.

**Host key pinning.** SSH authenticates *both* sides. You prove who you are with your key; the server
proves who *it* is with its host key. If the client accepts any host key, an attacker who answers at
that IP gets your connection, and here, our Docker image and our commands.

## 2. How it works under the hood

### Docker health status
`backend/Dockerfile` has:

```dockerfile
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 \
  CMD bash -c '... GET /actuator/health ... grep "status":"UP"'
```

Docker runs that command inside the container every 30 s and keeps a status on the container:

| Status | Meaning |
|---|---|
| `starting` | Within `start-period` (120 s), or no result yet. Failures here don't count |
| `healthy` | Last check passed |
| `unhealthy` | 3 checks in a row failed after the start period |

`/actuator/health` is Spring Boot Actuator's endpoint (013). It returns UP only when the app context
started *and* its health indicators pass, including the database one (`DataSourceHealthIndicator`
runs a validation query against Neon). So "healthy" means: JVM up, Spring context up, Flyway
migrations done, Neon reachable.

`deploy.sh` reads it with `docker inspect -f '{{.State.Health.Status}}' <container>` every 5 s.

### Image tags as pointers
A Docker tag is just a name pointing at an image ID, like a git branch pointing at a commit.
Retagging is instant and copies nothing.

```
before:  latest ──▶ img A                     (running)
step 1:  previous ──▶ img A                   docker tag latest previous
step 2:  <sha> ──▶ img B                      docker load (the tarball was saved as :<sha>)
step 3:  latest ──▶ img B                     docker tag <sha> latest; compose up -d recreates "app"
fail:    latest ──▶ img A                     docker tag previous latest; compose up -d
```

This is why CI now saves the image as `spendly-backend:<sha>` instead of `:latest`: if the tarball
carried `:latest`, `docker load` would move `latest` to B *before* we can decide, and a crash mid-way
would leave no clear "last good" name.

`docker compose up -d` compares the image ID the `app` service wants (`spendly-backend:latest`) with the
running container's; different → it stops the old container and creates a new one.

### Pinned known_hosts
`~/.ssh/known_hosts` lists `<host> <key-type> <public-key>`. With `StrictHostKeyChecking yes`, ssh
refuses any server whose key isn't listed. Before, the workflow did `ssh-keyscan $EC2_HOST >> known_hosts`
on every run, which means "trust whatever answers right now": it checks nothing. Now the line comes from
`/etc/ssh/ssh_host_ed25519_key.pub` *on the server*, read over a connection you already trusted.

## 3. The walk-through: one deploy

1. Push to `main` → job `test` runs `./mvnw -B verify`.
2. Job `deploy`: `docker build -t spendly-backend:<sha>` → `docker save | gzip`.
3. "Set up SSH" writes the deploy key, the pinned `known_hosts`, and an `~/.ssh/config` with
   `StrictHostKeyChecking yes`.
4. `scp` sends tarball + `deploy.sh` + compose file + Caddyfile to `/opt/spendly/`. ssh checks the host key first.
5. `ssh ... bash /opt/spendly/deploy.sh <sha>` on the server:
   `latest→previous` → `docker load` → `<sha>→latest` → `compose up -d` → poll health.
6. Container starts; JVM boots; Spring creates the context; Flyway checks `flyway_schema_history` on
   Neon (direct URL); Hikari opens pooled connections; Tomcat listens on 8080.
7. Docker's HEALTHCHECK hits `/actuator/health` → `{"status":"UP"}` → status `healthy`.
8. `deploy.sh` writes `.deployed-sha`, deletes old `<sha>` images (keeps 2), exits 0.
9. Workflow curls `https://<domain>/actuator/health` through Caddy: proves TLS and DNS.

Failure at step 7 (e.g. a bad migration): status goes `unhealthy` or the 300 s pass → `deploy.sh`
prints the last 100 log lines, retags `previous→latest`, `compose up -d`, waits for healthy, exits 1.

## 4. Why this design

| Alternative | Why not |
|---|---|
| Check health from GitHub over HTTPS and roll back from the workflow | Two round-trips over the internet; a DNS or Caddy hiccup would trigger a wrong rollback. The server checks the container directly |
| Blue/green (two app containers, switch Caddy) | Zero downtime, but two JVMs don't fit in 1 GB |
| Keep logic inline in the workflow heredoc | Can't run it by hand, can't read it as a file. `deploy.sh --rollback` is now one command |
| Registry (GHCR) with `<sha>` tags | Same rollback idea; adds a registry login on the server. Not needed at this size |
| `ssh-keyscan` at deploy time | Trust-on-every-use = no trust. Pin once from a trusted session |

## 5. Common mistakes

- **Rolling back to the same image.** If `previous` and `latest` point at the same ID, compose doesn't
  recreate the container and the "rollback" changes nothing. That's why `previous` is set from the
  *running* `latest` before loading.
- **Exiting 0 after a successful rollback.** Then nobody knows the new version failed. The script
  always exits 1 when the new version failed.
- **Calling it healthy because the container is "running".** A crash-looping or still-booting JVM is
  "running". Only the health status means the app serves.
- **A health check that ignores the database.** The app would pass with Neon unreachable. Actuator's
  default includes the DB indicator; don't disable it in prod.
- **Bad `.env` looks like bad code.** Rollback uses the same `.env`, so it fails too. The script says
  so: `rollback is ALSO unhealthy`.
- **Rebuilding the server and forgetting the secret.** New instance = new host key → `Host key
  verification failed`. That's the protection working: redo 7.3.

## 6. Try it

1. Rollback drill (prompt 014, manual test 3): build an image whose entrypoint is `false`, deploy it
   with `bash deploy.sh drill`, watch `docker ps` in a second SSH window: the old container stops, the new
   one restarts in a loop, then the old image comes back. How long did the API return errors?
2. While a deploy runs, run `watch -n2 "docker inspect -f '{{.State.Health.Status}}' \$(docker compose ps -q app)"`
   and see `starting` → `healthy`. Why doesn't it go `unhealthy` during the first 120 s?
3. On your PC: `ssh -o StrictHostKeyChecking=yes -o UserKnownHostsFile=NUL ubuntu@<ip>`. Why does it
   refuse? What does that tell you about what `ssh-keyscan` was doing before?
