# SASI MILK SERVICE — database

The database as its own small project: a PostgreSQL server in Docker, an automatic **first-time setup** (roles, database,
tables, indexes, reference data) and a **verified daily backup**. It has no dependency on the application code, so it can
be run, backed up and upgraded on its own — and moved to its own repository if you want (`scripts/sync-migrations.sh` is the
only file that looks outside this folder).

```
database/
├─ docker-compose.yml        the stack: db · migrate · backup · tools
├─ .env.example              all settings (copy to .env)
├─ db.sh                     everyday commands:  ./db.sh help
├─ docker/
│  ├─ bootstrap/             runs once on an empty server: roles, database, extensions, privileges
│  └─ backup/                backup image: daily dump, rotation, restore, status
├─ migrations/               V1…V31 SQL — creates every table, index and the reference data (Flyway)
├─ scripts/                  verify.sql · grant-app-privileges.sql · sync-migrations.sh
└─ backups/                  dumps land here (git-ignored)
```

## First-time setup

```bash
cd database
cp .env.example .env          # then set the four passwords (openssl rand -base64 24)
docker compose up -d --build  # or ./db.sh up
./db.sh verify                # schema / index / privilege report
```

What happens, in order:

| Step | Service | What it does |
|---|---|---|
| 1 | `db` | Starts PostgreSQL. On the **first** start only, `docker/bootstrap/00-bootstrap.sh` creates three roles, the `sasi_milk_service` database, the `pgcrypto` + `btree_gist` extensions and the privileges. |
| 2 | `migrate` | Flyway applies `migrations/` as the owner role: **52 tables, 165 indexes**, constraints, sequences and the reference data (roles, shifts, admin user). Then exits. |
| 3 | `backup` | Starts the daily backup schedule. |

The three roles keep the application away from anything dangerous:

| Role | Used by | Can |
|---|---|---|
| `sasi_owner` | the migration step | create / change tables and indexes |
| `sasi_app` | **the application** | select, insert, update, delete, use sequences — nothing else |
| `sasi_backup` | the backup job | read everything, change nothing |

The superuser (`postgres`) is used only by the bootstrap, restores and maintenance — never by the application.

## Connecting the application

```
DB_URL=jdbc:postgresql://<host>:5440/sasi_milk_service
DB_USERNAME=sasi_app
DB_PASSWORD=<DB_APP_PASSWORD from .env>
SPRING_FLYWAY_ENABLED=false
FIELD_ENCRYPTION_KEY=<see "Keep this key" below>
```

`SPRING_FLYWAY_ENABLED=false` because this project now owns the schema: tables change by running `./db.sh migrate`,
not when the application starts. (The application still has Flyway on by default for local development.)

The port is published on **127.0.0.1 only**. If the application runs on the same machine, that is all you need. If it runs
in Docker too, attach it to this stack's network (`sasi-db_default`) and use host `db`, port `5432`.

## Daily backups

* **When:** every day at 02:00 (`BACKUP_CRON`, in the `TZ` time zone). `./db.sh backup` takes one immediately.
* **How:** `pg_dump` (compressed, custom format) while the application keeps running — no downtime.
* **Checked every time:** the dump must be readable by `pg_restore` and contain the `milk_collections` and `settlements`
  data. A SHA-256 checksum is stored next to it. A failed backup leaves a `last_failure` note and no half-written file.
* **Kept:** 14 daily dumps, 8 weekly (Sundays), 12 monthly (the 1st) — `BACKUP_RETAIN_*`.
* **Health:** the backup container turns *unhealthy* if the newest good backup is older than 26 hours
  (`docker compose ps`). `./db.sh backups` shows the last success, any problem and the newest files.

```
backups/daily/sasi_milk_service-20261126-020000.dump      (+ .sha256)
backups/weekly/…   backups/monthly/…   backups/latest.dump → newest daily
```

**Copy backups off this machine.** A backup on the same disk as the database does not survive a dead disk or a stolen
laptop. Either copy `backups/` with your normal tool (rsync, cloud sync), or set `BACKUP_UPLOAD_CMD` in `.env` to a command
that runs after each good backup — for example `rclone copy "$BACKUP_FILE" remote:sasi-backups/` (the tool must be present
in the backup image). If the command fails the backup is still kept, but the job reports it.

### Restore

Restoring into a **new** database is the normal, safe way — look at the data, or prove the backup works:

```bash
./db.sh restore backups/latest.dump            # → database sasi_milk_service_restore_<date>
./db.sh restore-test                           # restore the latest backup into a scratch database, check, drop it
```

To **replace the live database** (disaster recovery) — stop the application first; the live database is dropped:

```bash
./db.sh restore backups/daily/sasi_milk_service-20261126-020000.dump --replace-live   # asks you to type the name
```

A restore checks the checksum first, refuses a damaged file, creates the extensions, loads the data as the owner role and
re-applies the application's privileges. **Do a `restore-test` once a month** — a backup nobody has restored is only a hope.

### Keep this key: `FIELD_ENCRYPTION_KEY`

Aadhaar numbers are stored encrypted by the application with `FIELD_ENCRYPTION_KEY`. The database dump contains the
encrypted values but **not the key**. Without the key a restored database cannot show them. Store the key somewhere safe and
separate from the backups (password manager / secrets store).

## Changing the schema

Tables and indexes are created by the SQL files in `migrations/`.

1. Add `migrations/V32__what_it_does.sql`. **Never edit a file that has already been applied** — Flyway stores a checksum and
   will refuse to run.
2. `./db.sh migrate` — applies only what is new, as the owner role. Safe to repeat.
3. `./db.sh verify` — counts tables / indexes and checks the application role can reach everything.

While the application repo still carries its own copy of the migrations, `scripts/sync-migrations.sh` copies new files across
and `scripts/sync-migrations.sh --check` fails if the two folders differ (use it in CI). Decide which copy is the source of
truth and keep to it; once this project is separate, the application should stop shipping migrations.

## Everyday commands

```
./db.sh up | down            start / stop the stack (data and backups are kept)
./db.sh status               containers, migration history, backup health
./db.sh verify               schema / index / privilege report
./db.sh psql [admin]         shell as the owner (or the superuser)
./db.sh backup | backups     backup now / list backups
./db.sh restore FILE [DB]    restore into a new database
./db.sh restore-test         prove the latest backup restores
./db.sh logs [service]
```

## Security checklist

* Set strong, different passwords in `.env` (it is git-ignored). Never commit it.
* The database port is bound to `127.0.0.1`. Do not publish it on the internet; put the application and database on a private
  network, or use a VPN / SSH tunnel for remote access.
* **Change the seeded admin password at once.** The migrations create user `admin` (`admin123`), flagged *must change password*
  — the application forces the change at the first login. Do this before the system holds real data.
* Backups contain personal data (names, phone numbers, addresses, encrypted Aadhaar). Restrict who can read `backups/` and use
  an encrypted disk or encrypt before uploading off-site.

## Using this with a database that already exists

For a database created some other way (for example the current local development one): create the three roles with
`docker/bootstrap/00-bootstrap.sh` (it is safe to re-run), then give the application role access to the existing tables:

```bash
psql -d sasi_milk_service -v app=sasi_app -v bak=sasi_backup -f scripts/grant-app-privileges.sql
```

## Upgrading PostgreSQL

Major upgrades (18 → 19) are done with a dump and restore: take a backup, start a new stack with the new `POSTGRES_VERSION` on
an empty volume, `./db.sh restore … --replace-live`, then `./db.sh verify`. The backup image uses the same major version as
the server so `pg_dump` and `pg_restore` always match.

## What has been tested

On PostgreSQL 18 (scripts run directly against a scratch database): the bootstrap (including running it twice), all 31
migrations as the non-superuser owner, `verify.sql`, the real application started as `sasi_app` with Flyway off (schema
validation passes, login, inserts and sequences work, schema changes are refused), backup, checksum, failure handling,
rotation, restore into a new database, tamper detection and `--replace-live` after deleting data. `docker compose config`
validates the stack file. The container build and the Flyway image (`flyway/flyway:11` against PostgreSQL 18) are run for the
first time when you start the stack — check `./db.sh status` after the first `up`.
