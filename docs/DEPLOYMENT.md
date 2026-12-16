# Deploying Spendly to AWS EC2 (free tier)

> Short tick-box version: [DEPLOY-STEPS.md](DEPLOY-STEPS.md). This file has the reasons and troubleshooting.
>
> Open in VS Code: `Ctrl+Shift+V`. Do the steps **in order**. Commands in `PowerShell` blocks run on
> your Windows PC; `server` blocks run on the EC2 server after you SSH in.
> Replace everything in `<angle brackets>`.

**Result:** `https://<name>.duckdns.org/api/v1/...` over HTTPS. Every merge to `main` tests and
redeploys automatically.

```
Flutter app ─HTTPS─▶ EC2 (Ubuntu, 1 GB + 2 GB swap) ─▶ caddy :443 ─▶ app :8080 ─TLS─▶ Neon "production"
GitHub push to main ─▶ Actions: tests ▶ docker build ▶ copy to EC2 ▶ deploy.sh ▶ public health check
                                                     deploy.sh: restart ▶ wait healthy ▶ else roll back
```

| You will create | Where | Cost |
|---|---|---|
| Budget alert | AWS Billing | free |
| `dev` branch (production emptied) | Neon | free plan |
| `<name>.duckdns.org` | DuckDNS | free |
| 1 instance, 30 GB disk, 1 Elastic IP | AWS EC2, Ohio us-east-2 | free tier (see step 1) |
| 5 secrets | GitHub repo | free |

---

## 1. AWS: account, region, a $0 budget alarm (do this first)

1. Sign in at https://console.aws.amazon.com.
2. Top right region menu → **US East (Ohio) us-east-2** (same region as Neon: every DB query stays inside the region).
3. Search **Billing and Cost Management** → **Budgets** → **Create budget** → template
   **Zero spend budget** → your email → **Create**. AWS now emails you the moment anything costs money.
4. Open **Billing → Free tier** (or "Credits") and read what your account includes. Accounts differ:
   older accounts have the 12-month free tier (750 h/month of a t2/t3.micro, 30 GB disk, 750 h of
   public IPv4); newer accounts get free credits instead. Either covers this setup. If the page says
   neither applies, stop and tell me.

> Rule for staying free: **one** instance, disk ≤ 30 GB, **one** Elastic IP that stays attached to a
> **running** instance. Don't create load balancers, NAT gateways or RDS.

---

## 2. Neon: `dev` for your PC, `production` for the server

Your project's default branch is `production`, and until now it held your **test** data.
Copy that to a new `dev` branch for your PC, then empty `production` for real users.

1. https://console.neon.tech → your project → **Branches** → **New branch**: name `dev`, parent `production`.
2. **Connect** → branch **dev** → put its pooled and direct strings into `backend/.env` on your PC
   (`DB_URL`, `DB_MIGRATION_URL`, `DB_USERNAME`, `DB_PASSWORD`; format in step 6.1).
   Run the app locally and log in with your test user. Don't continue until that works.
3. **SQL Editor** → branch dropdown → **production** (double-check). Run:

   ```sql
   DROP SCHEMA public CASCADE;
   CREATE SCHEMA public;
   ```

   > ⚠ Only on **production**, and only after step 2 works: until then it's the only copy of your test data.

4. **Connect** → branch **production** → copy two connection strings for the server (step 6):
   - **Pooled connection** ON → host contains `-pooler` → `DB_URL`
   - **Pooled connection** OFF → direct host → `DB_MIGRATION_URL`

---

## 3. DuckDNS: a free domain name

1. https://www.duckdns.org → sign in (GitHub or Google).
2. Type a sub domain, e.g. `spendly-api` → **add domain**. You now own `spendly-api.duckdns.org`.
3. Leave the page open; you'll paste the server IP in step 4.

---

## 4. EC2: launch the server

1. AWS console → **EC2** → **Launch instance**.
   - **Name:** `spendly-api`
   - **AMI:** *Ubuntu Server 24.04 LTS* (shows "Free tier eligible")
   - **Instance type:** the one labeled **Free tier eligible** (t3.micro or t2.micro)
   - **Key pair:** **Create new key pair** → name `spendly-admin`, type ED25519, format `.pem` →
     it downloads `spendly-admin.pem`. Move it to `C:\Users\<you>\.ssh\`. This is **your** admin key.
   - **Network settings → Edit → Create security group** `spendly-sg`, inbound rules:

     | Type | Port | Source |
     |---|---|---|
     | SSH | 22 | Anywhere 0.0.0.0/0 |
     | HTTP | 80 | Anywhere |
     | HTTPS | 443 | Anywhere |

     SSH must be open because GitHub's deploy machines change IP. It's safe because login is
     **key-only** (no passwords on EC2 Ubuntu) and step 5 adds fail2ban. **Never** add port 8080.
   - **Storage:** 30 GiB, **gp3**.
   - **Launch instance**.
2. **Fixed IP:** EC2 → **Elastic IPs** → **Allocate Elastic IP address** → Allocate → select it →
   **Actions → Associate** → instance `spendly-api` → Associate. Note the IP: `<ELASTIC_IP>`.
3. DuckDNS page → your domain → **current ip** = `<ELASTIC_IP>` → **update ip**.

---

## 5. Prepare the server

### 5.1 Connect from your PC

```powershell
cd $HOME\.ssh
# Windows OpenSSH refuses keys that other users can read: restrict the file to you.
icacls .\spendly-admin.pem /inheritance:r
icacls .\spendly-admin.pem /grant:r "$($env:USERNAME):(R)"
ssh -i .\spendly-admin.pem ubuntu@<ELASTIC_IP>
```

Type `yes` to the fingerprint question. The prompt becomes `ubuntu@ip-...:~$`.

### 5.2 Updates, Docker, swap, fail2ban (server)

```bash
# server
sudo apt update && sudo apt -y upgrade

# Docker Engine + the compose plugin (Docker's official install script)
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker ubuntu

# 2 GB swap: Spring Boot's startup spike must never get killed for lack of memory on a 1 GB server
sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab

# Ban IPs that keep failing SSH logins
sudo apt -y install fail2ban
sudo systemctl enable --now fail2ban

# The app's folder
sudo mkdir -p /opt/spendly
sudo chown ubuntu:ubuntu /opt/spendly

exit
```

Reconnect (so the `docker` group applies), then check:

```bash
# server
docker --version            # Docker version 2x.x
docker compose version      # Docker Compose version v2.x
free -h                     # Swap: 2.0Gi
sudo fail2ban-client status sshd
```

---

## 6. Production secrets: `/opt/spendly/.env` (server)

### 6.1 Turn the Neon strings into JDBC values

From `postgresql://USER:PASSWORD@HOST/DB?sslmode=require&channel_binding=require`:

| Variable | Value |
|---|---|
| `DB_URL` | `jdbc:postgresql://<POOLED_HOST>/<DB>?sslmode=require&prepareThreshold=0` |
| `DB_MIGRATION_URL` | `jdbc:postgresql://<DIRECT_HOST>/<DB>?sslmode=require` |
| `DB_USERNAME` | `USER` |
| `DB_PASSWORD` | `PASSWORD` |

### 6.2 Write the file

```bash
# server
cd /opt/spendly
nano .env
```

Paste this, fill in the values, save with `Ctrl+O` `Enter`, exit with `Ctrl+X`:

```properties
DOMAIN=<name>.duckdns.org
SPRING_PROFILES_ACTIVE=prod
DB_URL=jdbc:postgresql://<POOLED_HOST>/<DB>?sslmode=require&prepareThreshold=0
DB_MIGRATION_URL=jdbc:postgresql://<DIRECT_HOST>/<DB>?sslmode=require
DB_USERNAME=<USER>
DB_PASSWORD=<PASSWORD>
JWT_KEY_ID=spendly-prod-1
```

### 6.3 A new JWT signing key, made on the server

```bash
# server
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out /tmp/jwt.pem
echo "JWT_PRIVATE_KEY=$(grep -v -- '-----' /tmp/jwt.pem | tr -d '\n')" >> .env
shred -u /tmp/jwt.pem
chmod 600 .env
grep -c '=' .env          # 8
```

This key never leaves the server. Tokens from your dev machine won't work in prod (different key), which is correct.

---

## 7. Deploy key + GitHub secrets

GitHub Actions needs its **own** SSH key (not your `spendly-admin.pem`), so you can revoke it alone.

### 7.1 Make the key (your PC)

```powershell
cd $HOME\.ssh
ssh-keygen -t ed25519 -f spendly-deploy -N '""' -C "github-actions-deploy"
Get-Content .\spendly-deploy.pub
```

Copy the one line it prints (`ssh-ed25519 AAAA... github-actions-deploy`).

### 7.2 Allow it on the server

```bash
# server
echo '<PASTE THE .pub LINE HERE>' >> ~/.ssh/authorized_keys
```

Test from your PC: `ssh -i $HOME\.ssh\spendly-deploy ubuntu@<ELASTIC_IP> "echo ok"` → `ok`.

### 7.3 Pin the server's identity (server)

The workflow only talks to a server whose host key it already knows, so nobody who hijacks the IP
can receive the image. Make the line **on the server** (you trust it: you're logged in with your own key):

```bash
# server
echo "<ELASTIC_IP> $(cut -d' ' -f1,2 /etc/ssh/ssh_host_ed25519_key.pub)"
```

Output looks like `13.234.x.x ssh-ed25519 AAAAC3Nza...`. Copy the whole line for `EC2_KNOWN_HOSTS` below.

### 7.4 Add the repository secrets

GitHub → repo **Spendly** → **Settings → Secrets and variables → Actions → New repository secret**:

| Name | Value |
|---|---|
| `EC2_HOST` | `<ELASTIC_IP>` |
| `EC2_USER` | `ubuntu` |
| `EC2_SSH_KEY` | whole content of `spendly-deploy` (the file **without** `.pub`): `Get-Content -Raw $HOME\.ssh\spendly-deploy \| Set-Clipboard`, then paste |
| `DEPLOY_DOMAIN` | `<name>.duckdns.org` |
| `EC2_KNOWN_HOSTS` | the line from 7.3 |

Check from your PC: `gh secret list` shows 5 names.

---

## 8. First deploy

1. GitHub → **Actions** → **Deploy** → **Run workflow** (branch `main`). After that, every merge to
   `main` starts it by itself.
2. `test` (~5 min, all tests) → `deploy` (build image, copy, `deploy.sh`, public health check).
3. When it's green, the log shows `[deploy] healthy after N s` and `[deploy] deployed <sha>`.

If the new version doesn't become healthy within 5 minutes, `deploy.sh` prints the app's last 100
log lines, switches back to the previous version, and the job ends red (GitHub emails you).

On the first start, Flyway creates every table in the Neon `production` branch (V1–V7).
Later deploys: every merge to `main`. Manual re-run: Actions → Deploy → **Run workflow**.

---

## 9. Check it works

```powershell
curl.exe https://<name>.duckdns.org/actuator/health
# {"groups":["liveness","readiness"],"status":"UP"}
```

- Swagger: `https://<name>.duckdns.org/swagger-ui.html` → register → login → **Authorize** → `GET /api/v1/users/me`.
- The padlock in the browser shows a valid Let's Encrypt certificate.

---

## 10. Give the Flutter app the URL

```
Base URL: https://<name>.duckdns.org/api/v1
API docs: https://<name>.duckdns.org/swagger-ui.html
OpenAPI:  https://<name>.duckdns.org/v3/api-docs
```

---

## Day-to-day operations (server, in `/opt/spendly`)

| Task | Command |
|---|---|
| Status | `docker compose ps` |
| Backend logs (live) | `docker compose logs -f app` |
| Last 200 lines | `docker compose logs --tail=200 app` |
| HTTPS / certificate logs | `docker compose logs caddy` |
| Restart backend | `docker compose restart app` |
| After editing `.env` | `docker compose up -d` (recreates the app with the new values) |
| What version is running? | `cat .deployed-sha` (the commit; compare on GitHub) |
| **Roll back** to the previous version | `bash deploy.sh --rollback` |
| Roll back further | Actions → Deploy → **Run workflow** from an older commit's branch/tag, or re-run an old successful run |
| Memory | `free -h` and `docker stats --no-stream` |
| Disk | `df -h /` and `docker system df` |
| OS security updates | Ubuntu installs them automatically (`unattended-upgrades`); reboot monthly: `sudo reboot` (containers restart by themselves) |

## Troubleshooting

| Symptom | Likely cause | Fix |
|---|---|---|
| Deploy job: `Permission denied (publickey)` | `EC2_SSH_KEY` incomplete, or .pub not in `authorized_keys` | Re-paste the whole private key (including the BEGIN/END lines); repeat 7.2 |
| Deploy job: `/opt/spendly/.env is missing` | Step 6 skipped | Do step 6 |
| Deploy job: `Host key verification failed` | `EC2_KNOWN_HOSTS` wrong, or the server was rebuilt (new host key) | Repeat step 7.3, update the secret |
| `[deploy] rolling back to previous`, then `rollback healthy` | New code can't start | Read the 100 log lines above it in the job; fix the code; merge again |
| `rollback is ALSO unhealthy` | `.env` or Neon problem, not the code | `docker compose logs --tail=200 app` on the server |
| `no previous image to roll back to` | First deploy failed | Fix the cause from the logs, re-run the workflow |
| `Not healthy after 5 minutes` | App failed to start | `docker compose logs --tail=200 app`: look for `APPLICATION FAILED TO START` and the line under it |
| Log: `password authentication failed` | Wrong `DB_USERNAME`/`DB_PASSWORD` | Fix `.env`, `docker compose up -d` |
| Log: `prepared statement "S_1" already exists` | `prepareThreshold=0` missing on `DB_URL` | Add it |
| Log: Flyway `Found non-empty schema(s) "public" but no schema history table` | Step 2.3 skipped (test data still there) | Run the `DROP SCHEMA` on **production**, redeploy |
| Browser: certificate error / Caddy log `challenge failed` | DuckDNS IP wrong, or 80/443 closed | Check step 4.3 and the security group |
| `curl` hangs | Security group missing 443 | Add it |
| Container restarts, `OOMKilled` in `docker inspect` | Memory | `free -h` (swap on?); lower heap: `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=50 ...` in `.env` |
| First request after a while is slow (2–5 s) | Neon woke up from scale-to-zero | Normal on the free plan |

## Security checklist

- [ ] Zero-spend budget exists
- [ ] Port 8080 is **not** in the security group
- [ ] `.env` is `-rw-------` (`ls -l /opt/spendly/.env`)
- [ ] Prod JWT key generated on the server, not copied from dev
- [ ] `EC2_KNOWN_HOSTS` was made on the server (7.3), not with `ssh-keyscan`
- [ ] `spendly-admin.pem` and `spendly-deploy` stay in `~/.ssh` on your PC; never in the repo
- [ ] Swagger is public by choice; to hide it, set `springdoc.api-docs.enabled=false` and `springdoc.swagger-ui.enabled=false` in `application-prod.properties`
