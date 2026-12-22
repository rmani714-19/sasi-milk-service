# SASI MILK SERVICE: database

PostgreSQL 18 runs as the `db` service of the project's single [`docker-compose.yml`](../docker-compose.yml). This folder
holds what it needs. Everyday commands are in `./sms` at the project root (`./sms help`).

```
database/
├─ init/        00-bootstrap.sh: runs once on an empty server: roles, database, extensions, privileges
├─ migrations/  V1…V32 SQL: every table, index and the reference data (Flyway, applied by the `migrate` service)
├─ backup/      Dockerfile + scripts of the backup image: daily dump, rotation, restore, status
├─ scripts/     verify.sql · grant-app-privileges.sql · sync-migrations.sh
└─ backups/     dumps taken by hand earlier (git-ignored). Server backups go to ../backups
```

## What happens on the first start

| Step | Service | What it does |
|---|---|---|
| 1 | `db` | Starts PostgreSQL. On the **first** start only, `init/00-bootstrap.sh` creates three roles, the `sasi_milk_service` database, the `pgcrypto` + `btree_gist` extensions and the privileges. |
| 2 | `migrate` | Flyway applies `migrations/` as the owner role, then exits. Safe to run again: it only applies what is new. |
| 3 | `backend`, `web` | Start only after step 2 succeeded. |
| 4 | `backup` | Starts the daily backup schedule. |

The three roles keep the application away from anything dangerous:

| Role | Used by | Can |
|---|---|---|
| `sasi_owner` | the `migrate` step | create / change tables and indexes |
| `sasi_app` | **the application** | select, insert, update, delete, use sequences, nothing else |
| `sasi_backup` | the backup job | read everything, change nothing |

The superuser (`postgres`) is used only by the bootstrap, restores and maintenance, never by the application.

## Daily backups

* **When:** every day at 02:00 (`BACKUP_CRON` in `.env`). `./sms backup` takes one immediately.
* **How:** `pg_dump` (compressed, custom format) while the application keeps running, so no downtime.
* **Checked every time:** the dump must be readable by `pg_restore` and contain the `milk_collections` and `settlements`
  data. A SHA-256 checksum is stored next to it. A failed backup leaves a `last_failure` note and no half-written file.
* **Kept:** 7 daily, 4 weekly (Sundays), 3 monthly (the 1st).
* **Restore:** `./sms restore daily/<file>.dump` loads into a new database for inspection; add `--replace-live` to replace
  the real one (it asks you to type `REPLACE`, and backs up first). `./sms restore-test` proves the newest backup restores.
  Do a restore test once a month: a backup nobody has restored is only a hope.

### Keep this key: `FIELD_ENCRYPTION_KEY`

Aadhaar numbers are stored encrypted by the application with `FIELD_ENCRYPTION_KEY` (in `.env`). The database dump
contains the encrypted values but **not the key**. Without the key a restored database cannot show them. Store the key
somewhere safe and separate from the backups (password manager).

## Changing the schema

1. Add `migrations/V33__what_it_does.sql`. **Never edit a file that has already been applied**: Flyway stores a checksum
   and will refuse to run.
2. `./sms update` applies it (or `./sms migrate` on its own). Safe to repeat.
3. `./sms verify` counts tables / indexes and checks the application role can reach everything.

The application also carries a copy of the migrations for its tests. `scripts/sync-migrations.sh` copies new files across and
`scripts/sync-migrations.sh --check` fails if the two folders differ (use it in CI).

## Security checklist

* Strong, different passwords in `.env` (it is git-ignored; `./sms init` generates them). Never commit it.
* The database has no published port and its network has no internet access.
* The seeded `admin` login (a public factory password) is switched off automatically at the first start. Set a real
  password with `./sms user password admin`.
* Backups contain personal data (names, phone numbers, addresses, encrypted Aadhaar). Restrict who can read `backups/`
  and encrypt before copying off the computer (`docs/DEPLOYMENT.md`).

## Using an existing database

For a database created some other way (for example the local development one): create the three roles with
`init/00-bootstrap.sh` (safe to re-run), then give the application role access to the existing tables:

```bash
psql -d sasi_milk_service -v app=sasi_app -v bak=sasi_backup -f scripts/grant-app-privileges.sql
```

## Upgrading PostgreSQL

Major upgrades (18 → 19) are done with a dump and restore: take a backup, start a new stack with the new
`POSTGRES_IMAGE_TAG` on an empty volume, `./sms restore … --replace-live`, then `./sms verify`. The backup image uses the
same major version as the server so `pg_dump` and `pg_restore` always match.
