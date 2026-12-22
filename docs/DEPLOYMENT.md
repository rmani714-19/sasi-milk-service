# Deployment: one Linux computer, public IP, HTTPS

One permanent address, `https://<static public IP>`, for two users. No domain, no tunnels, no Kubernetes.

```
internet ─ 80/443 ─ web ──┬─ the web app (inside the web image)
                          └─ backend ─ db ─ (daily backup)
```

Only `web` publishes ports. PostgreSQL is on a Docker network with no internet access and no published port.

## What is where

```
docker-compose.yml     the application: db, migrate, backend, web, backup (+ certbot, tools on request)
docker-compose.dev.yml extra for a DEV computer only (SMS_ENV=dev): opens the database and API on 127.0.0.1
.env.example           every setting; .env is the real one (secrets, never committed)
sms                    one command for everything: ./sms help
install.sh             one command to install or update on Ubuntu
backend/Dockerfile     the API image
frontend/Dockerfile    the web image: React app + nginx (HTTPS, /api proxy). nginx files are in frontend/nginx/
database/backup/       backup and restore tools (its own small image)
database/init/         creates the roles and the database on the very first start
database/migrations/   the tables (Flyway)
deploy/                server preparation, monitoring, scheduled jobs, GitHub deploy entry point
.github/workflows/     CI, image build, deploy to dev and to production (docs/CICD.md)
```

## Your own Ubuntu computer (no GitHub, no cloud)

Needs: Ubuntu 24.04 LTS or newer, 2 CPU, 4 GB RAM, 40 GB free, left switched on.

**Internet side, needed before anyone outside can open it**
1. Ask your internet provider for a **static public IPv4 address** (not CGNAT). Without it this cannot work.
2. In the router: give this computer a fixed local address, and forward ports **80** and **443** to it.

**On the Ubuntu computer**, after copying `sms-install.tar.gz` there:

```bash
mkdir -p ~/sms && tar -xzf sms-install.tar.gz -C ~/sms
```

```bash
cd ~/sms && sudo ./install.sh --ip <static public IP>
```

```bash
sudo sms user password admin
```

```bash
sudo sms cert test && sudo sms cert issue
```

Then open `https://<static public IP>` from a phone on mobile data. Until the public IP is ready, use
`sudo sms cert self-signed <local IP>` and open `https://<local IP>` on your own network (the browser warns once).

`install.sh` installs Docker, the firewall (80, 443, SSH), fail2ban, automatic security updates and the scheduled jobs
(certificate renewal, monitoring, backup copy, weekly restore test), creates `.env` with random secrets, builds the images
and starts everything. **Copy `FIELD_ENCRYPTION_KEY` from `.env` into a password manager.** Without it a restored backup
cannot show Aadhaar numbers.

**To update:** unpack the newer archive over the same folder and run `sudo ./install.sh` again. `.env`, backups and the
database are kept. It backs up, migrates, replaces and checks; if the check fails the previous version returns by itself.
Go back by hand with `sudo sms rollback`.

Everything lives in that one folder: the settings (`.env`), `backups/`, `logs/`. The database is in the Docker volume
`sms_pgdata`: **never** run `docker compose down -v` or `docker volume rm`.

## Private access with Tailscale (no public IP, no open port)

The app is then reachable only by devices signed in to **your** Tailscale network. The web server listens on
`127.0.0.1` only; Tailscale publishes it with a real HTTPS certificate for `https://<name>.<tailnet>.ts.net`, issues
and renews that certificate itself, and nothing on your LAN or the internet can open the app. No router settings,
no static IP, no Let's Encrypt.

1. Tailscale admin console → **DNS**: turn on **MagicDNS** and **HTTPS Certificates**. Add the rules from
   [CICD.md](CICD.md#tailscale-rules) (tags `tag:server`, `tag:ci`).
2. On the Ubuntu computer (unpack the install package, then):

```bash
sudo ./install.sh --tailscale                                      # Docker, Tailscale, firewall with NO web port, the app
sudo tailscale up --hostname=sms-prod --advertise-tags=tag:server  # prints a sign-in link: open it with your Tailscale account
sudo sms tailscale serve                                           # prints https://sms-prod.<tailnet>.ts.net
sudo sms user password admin
```

3. Everyone who needs the app: invite them in the Tailscale admin console (Users), they install the Tailscale app on
   their phone or PC, sign in, and open the address above. The free plan has a small user limit; check
   tailscale.com/pricing.
4. Optional, once you can reach the server over Tailscale: `sudo ufw delete limit 22/tcp` closes SSH on the LAN and
   the internet. Do not do it before you have tested an SSH login through Tailscale.

`sudo sms status` shows `access: tailscale`; `sudo sms tailscale status` shows the address. In this mode
`sms cert issue` is not used (Tailscale does the certificate). To go back to a public address, change `ACCESS_MODE`
and `BIND_ADDR` in `.env` and use the sections below.

## The two users

```bash
sudo sms user password admin
sudo sms user add second --name "Second Person"
sudo sms user list
```

Passwords need 12 characters or more. A third active user is refused. There is no public registration. To replace a
person: `sudo sms user disable <name>`, then add the new one. A signed-in session ends within 30 minutes of disabling.
The factory `admin` login is switched off at the first start; setting its password switches it on again.

## HTTPS certificate

```bash
sudo sms cert test
sudo sms cert issue
```

`test` rehearses against Let's Encrypt's staging service; `issue` installs the real certificate. IP certificates last about
**6 days**; a timer renews them every few hours and reloads nginx, and the monitor alerts if less than 48 hours remain.
Port 80 must stay open.

## Bringing over data from another computer (only if it holds real data)

The server starts with an empty database. To copy the local one, on that computer:

```bash
pg_dump -h localhost -p 5433 -U sasi -Fc --no-owner --no-privileges sasi_milk_service -f sms-local.dump
```

Copy it to the server as `~/sms/backups/import/sms-local.dump`, then:

```bash
sudo sms restore import/sms-local.dump --replace-live
```

Do this **before** entering data on the server, because it replaces the server's database (a backup is taken first).
If Aadhaar numbers were entered locally, they were encrypted with the development key and will not be readable with the
server's new key: enter them again on the server.

## Backups and restore

Daily at 02:00 into `backups/` (checked and checksummed; kept 7 daily, 4 weekly, 3 monthly), plus one before every
update. Every Sunday the newest one is restored into a scratch database to prove it works.

```bash
sudo sms backup
sudo sms backups
sudo sms restore-test
sudo sms restore daily/<file>.dump
sudo sms restore daily/<file>.dump --replace-live
```

The first `restore` form loads into a separate database for inspection. `--replace-live` replaces the real one.

### Off-server backups (do this: a backup on the same disk is not enough)

1. On your own computer: `age-keygen -o sms-backup.key`. Keep that file **off the server**; note the `age1...` public key.
2. On the server: `sudo rclone config` and create a remote, for example `sms-remote`.
3. In `.env`: `OFFSITE_REMOTE=sms-remote:sms-backups` and `OFFSITE_AGE_RECIPIENT=age1...`
4. Test: `sudo ~/sms/deploy/offsite.sh`

To use one: `age -d -i sms-backup.key file.dump.age > file.dump`.

## Monitoring

Every 5 minutes: containers, HTTPS and database health, certificate lifetime, disk, memory, CPU load, backup age,
off-server copy and last update. Problems go to `ALERT_WEBHOOK_URL` in `.env` and `logs/monitor.log`.

A dead server cannot report itself: add a free outside uptime check on `https://<IP>/healthz`.

```bash
sudo sms status
sudo sms health
sudo sms logs backend
```

## Automatic deployment from GitHub (optional)

Not needed for your own computer. The full design (branches, dev and production, approvals, secrets) is in
**[CICD.md](CICD.md)**. In short: a push to `develop` deploys to dev, a tag `v1.4.0` on `main` deploys to production
after an approval. Both run the same checks, build the images once, and finish with `sms update --pull` on the
server, which backs up, migrates, replaces, checks the health and rolls back by itself on failure.

## Migration rule

Add new `V<n>__*.sql` files only; never edit an applied one. Keep them backward compatible (add, do not drop or rename)
so the previous version can still run after a rollback. Migrations are never reversed.

## Security decisions and limits

- Login is limited to 10 tries a minute per address; path `/actuator`, the API docs and the camera/GPS machine endpoints
  are not reachable from outside (nothing uses them yet).
- The application connects to the database as a role that cannot create or drop tables; only the `migrate` step can.
- Sessions use a 30-minute access token and a 14-day rotating refresh token kept by the browser app. Moving them to
  HTTP-only cookies would change the application's sign-in code and was **not** done.
- Browsers ignore HSTS on IP addresses; plain HTTP only redirects and answers certificate checks.
- Spring Boot 3.3 no longer receives free updates. Tomcat, Jackson, the PostgreSQL driver and Spring Security are pinned
  to patched versions in `backend/pom.xml`; plan an upgrade to a supported Spring Boot.

## Later: GPS, cameras, more users, another computer

- More users: set `SMS_MAX_USERS` when running `sms user add`.
- Live camera: add a `mediamtx` service on its own ports with `deploy/mediamtx/mediamtx.yml`, and remove the two `404`
  rules in `frontend/nginx/https.conf` as needed. See `docs/CAMERA_STREAMING.md`.
- Moving to another computer: install there, then restore the latest backup with the **same** `FIELD_ENCRYPTION_KEY`.

## Trying it on a laptop

```bash
./sms init --env dev --ip 127.0.0.1 --http-port 8080 --https-port 8443
./sms update
./sms cert self-signed 127.0.0.1
```

`--env dev` also opens the database on `127.0.0.1:5433` (for pgAdmin) and the API on `127.0.0.1:8080`; leave it out
to try the production layout.

Then open `https://localhost:8443`. (`install.sh` with `SKIP_SETUP=1` does the first two steps without touching the system.)
