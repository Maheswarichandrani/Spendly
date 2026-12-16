# 014: Safer deploys: automatic rollback and a pinned server key

Step 013 built the pipeline (tests → image → copy to EC2 → restart → health check). Two gaps remain:

1. A new version that fails to start **stays running broken**. The job fails, but users get errors
   until someone rolls back by hand.
2. The workflow runs `ssh-keyscan` on every deploy, so it **trusts whatever machine answers** at
   `EC2_HOST`. Anyone who could redirect that IP would receive the image and run our commands.

This step closes both. No Java, no Spring, no database change.

## Best way to deploy Spendly (decision)

Keep the step 013 design. It is the best fit for "free, learning, mobile-only, one server":

| Option | Cost | Verdict |
|---|---|---|
| **EC2 free tier + Docker + Caddy + Actions over SSH** (current) | $0 in free tier | **Keep.** Real server skills, HTTPS, auto deploy |
| Same, but t3.small (pasted guide) | ~$15/month | No: free tier was the requirement; 1 GB + 2 GB swap is enough for one user base this size |
| GHCR registry instead of `docker save` + `scp` | free | Not worth it now: adds a login and token on the server, same result |
| Render / Railway / Fly | free tiers sleep or are tiny | No: cold starts on top of Neon's cold starts |
| ECS, Elastic Beanstalk, ALB | paid | No: costs money, more moving parts |
| OIDC + SSM instead of open SSH | free | Later (pasted guide's "before real users"); needs IAM work, not needed to launch |

What we take from the pasted guide: **automatic rollback** and **pinned host key**. Everything else
we already have or do better (HTTPS via Caddy is already in place; theirs is plain HTTP).

## Skills read
None of the listed skills cover CI or shell. Followed AGENTS.md §11 (secrets) and §13 (checks).

## Code inspected
- `.github/workflows/deploy.yml`: deploy logic lives inline in a heredoc; `ssh-keyscan -H "$EC2_HOST"`;
  tags old image `:previous` but never uses it; health check via `https://$DEPLOY_DOMAIN`.
- `deploy/docker-compose.yml`: `app` uses `spendly-backend:latest`, `caddy` in front.
- `backend/Dockerfile`: `HEALTHCHECK` every 30 s, `start-period=120s`, checks `/actuator/health` is UP.
  Docker therefore already knows when the app is `healthy` or `unhealthy`; the script reads that.
- `docs/DEPLOYMENT.md`: step 7 has 4 secrets, operations table has a manual rollback line.

## Decisions
- **Move the server-side logic into `deploy/deploy.sh`** (versioned, reviewable, runnable by hand),
  copied with the compose file and called by the workflow. No more logic in a heredoc.
- **Rollback signal = Docker's own health status** of the `app` container (from the Dockerfile
  `HEALTHCHECK`), checked on the server. Wait up to **300 s** (1 GB server + Neon wake-up can take
  ~2 min). `healthy` → success. `unhealthy` or timeout → roll back.
- **Rollback = retag `:previous` → `:latest`, `docker compose up -d`, wait for healthy again**, exit 1
  so the job is red and you get GitHub's failure email. First deploy has no `:previous`: report and exit 1.
- Record the deployed commit in `/opt/spendly/.deployed-sha` (and tag the image `spendly-backend:<sha>`)
  so `cat .deployed-sha` answers "what's running?". Keep at most the current + previous images
  (`docker image prune -f` removes untagged ones; old `<sha>` tags are removed by the script, keeping the last 2).
- **Pinned host key:** new secret `EC2_KNOWN_HOSTS`, one line `<ELASTIC_IP> ssh-ed25519 AAAA...`,
  produced **on the server itself** (trusted, you're already logged in with your admin key), not by
  scanning from your PC. Workflow writes it to `~/.ssh/known_hosts` and uses `StrictHostKeyChecking=yes`.
  Missing secret → job fails early with a clear message (same pattern as #12).
- The public `https://$DEPLOY_DOMAIN/actuator/health` check stays as the final step: it proves Caddy,
  the certificate and DNS work too (the server-side check only proves the container).
- Downtime during a deploy stays ~1–2 min (one small server, one container). Zero-downtime would
  need two containers in 1 GB: not possible. Accepted.

## Files

| File | Who | Change |
|---|---|---|
| `deploy/deploy.sh` | CLAUDE WRITES | New. Load image, tag, restart, wait for healthy, roll back on failure |
| `.github/workflows/deploy.yml` | CLAUDE WRITES | Pinned known_hosts, copy + run `deploy.sh`, pass the commit SHA |
| `docs/DEPLOYMENT.md` | CLAUDE WRITES | Step 7: 5th secret; ops table: rollback/what's running; troubleshooting rows |
| `docs/learn/014-health-gated-deploys.md` | CLAUDE WRITES | Learning note |

All CLAUDE WRITES: new concepts (health-gated deploy, SSH host keys), not a repeated pattern.

## Requirements

### `deploy/deploy.sh` (runs on the server in `/opt/spendly`)
- `set -euo pipefail`; usage `./deploy.sh <git-sha>`; expects `spendly-backend.tar.gz` next to it.
- Fails clearly if `.env` is missing.
- The workflow builds and saves the image as `spendly-backend:<sha>` (not `:latest`), so loading it
  never overwrites the running tag.
- Steps: tag running `:latest` as `:previous` (if present) → `gunzip | docker load` (gives `:<sha>`) →
  delete tarball → tag `:<sha>` as `:latest` → `docker compose up -d --remove-orphans` → poll
  `docker inspect -f '{{.State.Health.Status}}' <app container>` every 5 s up to 300 s.
- On `healthy`: write `.deployed-sha`, remove `<sha>` tags older than the last 2, `docker image prune -f`, exit 0.
- On `unhealthy`/timeout: print `docker compose logs --tail=100 app`, roll back to `:previous`, wait for
  healthy again (report if the rollback is also unhealthy), exit 1.
- Every message starts with `[deploy]` so it's easy to find in the Actions log.
- Also usable by hand for a manual rollback: `./deploy.sh --rollback`.

### Workflow
- New secret `EC2_KNOWN_HOSTS`; empty → `::error::` with a pointer to the runbook step.
- Remove `ssh-keyscan`; `ssh`/`scp` use `-o StrictHostKeyChecking=yes`.
- Copy `deploy.sh` with the tarball, compose file and Caddyfile; run `bash deploy.sh "$GITHUB_SHA"`.
- Final public HTTPS check unchanged (shorter wait: the server already confirmed healthy).

## Security considerations
- Host key pinning stops a man-in-the-middle from receiving the image or the SSH session.
- `EC2_KNOWN_HOSTS` holds a **public** key; not secret, but a secret is the simplest place to store it.
- No app secrets move: they stay only in `/opt/spendly/.env`.
- `deploy.sh` never prints `.env`; logs printed on failure are the app's own logs (AGENTS §11 already
  keeps tokens/passwords out of them).
- If the server is rebuilt (new instance → new host key), deploys fail until `EC2_KNOWN_HOSTS` is updated:
  that's the intended behaviour. Documented in troubleshooting.

## Spring concepts this step teaches
None new. Uses the Actuator health endpoint from step 013 as the readiness signal.

## Tests / checks (no Java changes)
- `bash -n deploy/deploy.sh` (syntax).
- `shellcheck deploy/deploy.sh` if available (via Docker `koalaman/shellcheck` otherwise).
- `./mvnw -q verify` not required (backend untouched); CI runs it anyway.
- Real test happens on the server after your setup (below).

## Acceptance criteria
- A good commit on `main` deploys and the job is green; `cat /opt/spendly/.deployed-sha` = that commit.
- A commit that can't start (test below) is rolled back automatically; the job is red; the API keeps
  answering on the previous version.
- Deploy fails fast with a clear message if `EC2_KNOWN_HOSTS` is empty or wrong.

## Your steps (from your end), in order
Full detail in `docs/DEPLOYMENT.md`. Times are rough.

1. **AWS budget** (5 min): Mumbai region, Zero spend budget. (Runbook 1)
2. **Neon prod branch** (5 min): create `prod`, run the `DROP SCHEMA` on prod only, copy pooled + direct strings. (Runbook 2)
3. **DuckDNS** (2 min): create `<name>.duckdns.org`. (Runbook 3)
4. **EC2** (10 min): Ubuntu 24.04, free-tier type, ED25519 key `spendly-admin.pem`, ports 22/80/443, 30 GB gp3, Elastic IP, put the IP in DuckDNS. (Runbook 4)
5. **Server setup** (10 min): SSH in, Docker, swap, fail2ban, `/opt/spendly`. (Runbook 5)
6. **`.env` + JWT key** on the server (5 min). (Runbook 6)
7. **Deploy key + 5 GitHub secrets** (10 min): `EC2_HOST`, `EC2_USER`, `EC2_SSH_KEY`, `DEPLOY_DOMAIN`, **`EC2_KNOWN_HOSTS`** (new). (Runbook 7)
8. **Merge this step's PR** → the Deploy workflow runs → green. (Runbook 8)
9. **Check**: `curl.exe https://<name>.duckdns.org/actuator/health` → UP; Swagger register/login. (Runbook 9)
10. **Test the rollback** once (manual test steps 3–5 below).

## Manual test steps
1. After setup, Actions → Deploy → Run workflow. Log shows `[deploy] healthy after N s`; job green.
2. Server: `cat /opt/spendly/.deployed-sha` matches the commit; `docker images spendly-backend` shows `latest`, `previous`, `<sha>`.
3. Rollback drill (server, `/opt/spendly`): build an image that can't start and deploy it by hand:
   ```bash
   printf 'FROM spendly-backend:latest\nENTRYPOINT ["false"]\n' | docker build -t spendly-backend:drill -
   docker save spendly-backend:drill | gzip > spendly-backend.tar.gz
   bash deploy.sh drill
   ```
   Expected: `[deploy] not healthy` → `[deploy] rolling back to previous` → `[deploy] rollback healthy`,
   exit code 1. `curl` the health URL meanwhile: back to UP after ~1–2 min. `docker rmi spendly-backend:drill`.
4. Host key check: temporarily edit the `EC2_KNOWN_HOSTS` secret to a wrong key → Run workflow →
   fails at SSH with `Host key verification failed`. Put the right value back.
5. `curl.exe https://<name>.duckdns.org/actuator/health` → `UP` at the end.
