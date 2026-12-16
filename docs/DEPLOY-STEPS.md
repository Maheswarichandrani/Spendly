# Spendly: your manual deploy steps (checklist)

> Open in VS Code: `Ctrl+Shift+V`. Tick each box as you go (`[ ]` → `[x]`).
> **PowerShell** blocks run on your Windows PC. **server** blocks run on EC2 after you SSH in.
> Replace everything in `<angle brackets>`. Never paste passwords or keys into a chat.
> If something fails, copy the exact error message and send it to Claude.

**Total time:** about 1 hour. **Cost:** $0 (free tier).

| You will have at the end | |
|---|---|
| API | `https://<name>.duckdns.org/api/v1` |
| Swagger | `https://<name>.duckdns.org/swagger-ui.html` |
| Auto deploy | every merge to `main` |

---

## Part 1. AWS budget (5 min)

- [ ] Sign in at https://console.aws.amazon.com
- [ ] Region menu (top right) → **US East (Ohio) us-east-2** (same region as Neon: every DB query stays inside the region)
- [ ] Search **Billing and Cost Management** → **Budgets** → **Create budget**
- [ ] Template **Zero spend budget** → your email → **Create**
- [ ] **Billing → Free tier**: check your account has free tier or credits. If neither, stop and tell Claude.

---

## Part 2. Neon: separate dev data from live data (10 min)

Your project has one branch, **`production`**, and it holds your **test** data (your PC uses it).
We copy that test data to a new **`dev`** branch for your PC, then empty `production` for real users.

### 2.1 Create `dev` (a copy of your test data)

- [ ] https://console.neon.tech → your project → **Branches** → **New branch**
- [ ] Name: `dev` · Parent: `production` · **Create**

### 2.2 Point your PC at `dev`

- [ ] Neon dashboard → **Connect** → branch **dev**
- [ ] **Connection pooling ON** → copy the string (host contains `-pooler`)
- [ ] **Connection pooling OFF** → copy the string (direct host)

Each string looks like `postgresql://USER:PASSWORD@HOST/DB?sslmode=require&...`

- [ ] Open `backend/.env` on your PC and change these 4 lines (keep everything else):

```properties
DB_URL=jdbc:postgresql://<DEV_POOLER_HOST>/<DB>?sslmode=require&prepareThreshold=0
DB_MIGRATION_URL=jdbc:postgresql://<DEV_DIRECT_HOST>/<DB>?sslmode=require
DB_USERNAME=<USER>
DB_PASSWORD=<PASSWORD>
```

- [ ] Test it:

```powershell
cd F:\PROJECTS\expense-tracker\backend
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.profiles=dev"
```

- [ ] Open http://localhost:8080/swagger-ui.html → **log in with your existing test user** → works.
  This proves `dev` has your data. Stop the app (`Ctrl+C`).

> ⚠ Do **not** go to 2.3 until this login works. Until then `production` is the only copy of your test data.

### 2.3 Empty `production`

- [ ] Neon → **SQL Editor** → branch dropdown at the top → select **production** (read it twice)
- [ ] Run:

```sql
DROP SCHEMA public CASCADE;
CREATE SCHEMA public;
```

Flyway will build fresh tables here on the first deploy.

### 2.4 Copy the `production` strings (for the server, Part 6)

- [ ] **Connect** → branch **production** → copy the **pooled** string and the **direct** string.
  Keep them in Notepad for now (don't save the file anywhere in the project).

---

## Part 3. DuckDNS domain (2 min)

- [ ] https://www.duckdns.org → sign in (GitHub or Google)
- [ ] Sub domain, e.g. `spendly-api` → **add domain** → you own `spendly-api.duckdns.org`
- [ ] Keep the page open (you'll paste the IP in Part 4)

---

## Part 4. Launch the EC2 server (10 min)

- [ ] AWS → **EC2** → **Launch instance**

| Field | Value |
|---|---|
| Name | `spendly-api` |
| AMI | **Ubuntu Server 24.04 LTS** (Free tier eligible) |
| Instance type | the one marked **Free tier eligible** (t3.micro or t2.micro) |
| Key pair | **Create new key pair** → name `spendly-admin`, type **ED25519**, format **.pem** |
| Network → Edit → Create security group | name `spendly-sg` |
| Inbound rules | SSH 22 Anywhere · HTTP 80 Anywhere · HTTPS 443 Anywhere |
| Storage | **30 GiB, gp3** |

- [ ] Do **not** add port 8080
- [ ] **Launch instance**
- [ ] Move the downloaded `spendly-admin.pem` to `C:\Users\LENOVO\.ssh\`
- [ ] EC2 → **Elastic IPs** → **Allocate** → select it → **Actions → Associate** → instance `spendly-api`
- [ ] Write down the IP: `<ELASTIC_IP>` = ______________
- [ ] DuckDNS page → your domain → **current ip** = `<ELASTIC_IP>` → **update ip**

---

## Part 5. Prepare the server (10 min)

### 5.1 Connect

```powershell
cd $HOME\.ssh
icacls .\spendly-admin.pem /inheritance:r
icacls .\spendly-admin.pem /grant:r "$($env:USERNAME):(R)"
ssh -i .\spendly-admin.pem ubuntu@<ELASTIC_IP>
```

- [ ] Type `yes` to the fingerprint question → prompt becomes `ubuntu@ip-...:~$`

### 5.2 Install everything (copy the whole block)

```bash
# server
sudo apt update && sudo apt -y upgrade
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker ubuntu
sudo fallocate -l 2G /swapfile
sudo chmod 600 /swapfile
sudo mkswap /swapfile
sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab
sudo apt -y install fail2ban
sudo systemctl enable --now fail2ban
sudo mkdir -p /opt/spendly
sudo chown ubuntu:ubuntu /opt/spendly
exit
```

- [ ] If `apt upgrade` shows a purple screen about services/kernel: press `Enter` to accept the defaults.

### 5.3 Reconnect and check

```powershell
ssh -i $HOME\.ssh\spendly-admin.pem ubuntu@<ELASTIC_IP>
```

```bash
# server
docker compose version      # Docker Compose version v2.x
free -h                     # Swap line shows 2.0Gi
```

- [ ] Both look right

---

## Part 6. Server secrets (5 min)

### 6.1 Write `.env`

Turn the **production** strings from 2.4 into these values:

| From `postgresql://USER:PASSWORD@HOST/DB?...` | Put in |
|---|---|
| pooled HOST | `DB_URL` |
| direct HOST | `DB_MIGRATION_URL` |
| USER | `DB_USERNAME` |
| PASSWORD | `DB_PASSWORD` |

```bash
# server
cd /opt/spendly
nano .env
```

Paste, fill in, save `Ctrl+O` → `Enter`, exit `Ctrl+X`:

```properties
DOMAIN=<name>.duckdns.org
SPRING_PROFILES_ACTIVE=prod
DB_URL=jdbc:postgresql://<PROD_POOLER_HOST>/<DB>?sslmode=require&prepareThreshold=0
DB_MIGRATION_URL=jdbc:postgresql://<PROD_DIRECT_HOST>/<DB>?sslmode=require
DB_USERNAME=<USER>
DB_PASSWORD=<PASSWORD>
JWT_KEY_ID=spendly-prod-1
```

### 6.2 Make the JWT key (on the server, never copied anywhere)

```bash
# server
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out /tmp/jwt.pem
echo "JWT_PRIVATE_KEY=$(grep -v -- '-----' /tmp/jwt.pem | tr -d '\n')" >> .env
shred -u /tmp/jwt.pem
chmod 600 .env
grep -c '=' .env
```

- [ ] Last command prints `8`

---

## Part 7. Connect GitHub to the server (10 min)

### 7.1 Deploy key (your PC)

```powershell
cd $HOME\.ssh
ssh-keygen -t ed25519 -f spendly-deploy -N '""' -C "github-actions-deploy"
Get-Content .\spendly-deploy.pub
```

- [ ] Copy the one line it prints (`ssh-ed25519 AAAA... github-actions-deploy`)

### 7.2 Allow it on the server

```bash
# server
echo '<PASTE THE .pub LINE HERE>' >> ~/.ssh/authorized_keys
```

- [ ] Test from your PC: `ssh -i $HOME\.ssh\spendly-deploy ubuntu@<ELASTIC_IP> "echo ok"` → prints `ok`

### 7.3 The server's identity line

```bash
# server
echo "<ELASTIC_IP> $(cut -d' ' -f1,2 /etc/ssh/ssh_host_ed25519_key.pub)"
```

- [ ] Copy the line it prints (`13.x.x.x ssh-ed25519 AAAA...`)

### 7.4 GitHub secrets

GitHub → repo **Spendly** → **Settings → Secrets and variables → Actions → New repository secret**

| Name | Value |
|---|---|
| `EC2_HOST` | `<ELASTIC_IP>` |
| `EC2_USER` | `ubuntu` |
| `EC2_SSH_KEY` | the private key file `spendly-deploy` (no `.pub`). Copy it with: `Get-Content -Raw $HOME\.ssh\spendly-deploy \| Set-Clipboard` then `Ctrl+V` |
| `DEPLOY_DOMAIN` | `<name>.duckdns.org` |
| `EC2_KNOWN_HOSTS` | the line from 7.3 |

- [ ] Check from your PC:

```powershell
gh secret list
```

Shows 5 names.

- [ ] **Settings → Environments**: if `production` exists, fine. (Adding yourself as a *Required reviewer*
  there makes each deploy wait for your click; leave empty for automatic.)

---

## Part 8. Go live (10 min)

- [ ] Merge the PR **Roll back failed deploys automatically and pin the server's SSH key** into `main`
- [ ] GitHub → **Actions** → **Deploy** → it starts by itself (or **Run workflow** → `main`)
- [ ] Wait: `test` (~5 min) → `deploy` (~3–5 min) → both green
- [ ] Log of the `Deploy (rolls back on failure)` step shows `[deploy] deployed <sha>`

### Check

```powershell
curl.exe https://<name>.duckdns.org/actuator/health
```

- [ ] Shows `"status":"UP"`
- [ ] Browser: `https://<name>.duckdns.org/swagger-ui.html` → padlock is valid → **register** a new user → **login** works
- [ ] Give the Flutter app the base URL `https://<name>.duckdns.org/api/v1`

---

## Part 9. Rollback drill (optional, 10 min)

Proves a broken version is replaced automatically.

```bash
# server
cd /opt/spendly
printf 'FROM spendly-backend:latest\nENTRYPOINT ["false"]\n' | docker build -t spendly-backend:drill -
docker save spendly-backend:drill | gzip > spendly-backend.tar.gz
bash deploy.sh drill
```

- [ ] After ~5 min: `[deploy] rolling back to previous` → `[deploy] rollback healthy`
- [ ] `curl.exe https://<name>.duckdns.org/actuator/health` → UP again
- [ ] Clean up: `docker rmi spendly-backend:drill`

---

## Everyday commands (server, `cd /opt/spendly`)

| Task | Command |
|---|---|
| What's running | `cat .deployed-sha` |
| Live logs | `docker compose logs -f app` |
| Roll back | `bash deploy.sh --rollback` |
| After editing `.env` | `docker compose up -d` |
| Memory / disk | `free -h` · `df -h /` |

Problems: see the **Troubleshooting** table in `docs/DEPLOYMENT.md`.
