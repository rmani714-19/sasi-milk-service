#!/usr/bin/env bash
# =============================================================================
# SASI MILK SERVICE — database bootstrap
#
# Runs ONCE, when the PostgreSQL container starts with an empty data volume (the official image runs every
# script in /docker-entrypoint-initdb.d). It is also safe to run again by hand — every step is idempotent —
# so it can set up an existing server too:
#
#   PGHOST=... PGPORT=... POSTGRES_USER=... PGPASSWORD=... ./00-bootstrap.sh
#
# It creates:   3 login roles  ·  the database  ·  the extensions the schema needs  ·  the privileges.
# It does NOT create tables or indexes — that is the migration step (Flyway), which keeps a history of what
# was applied and can be re-run safely at any time.
#
#   sasi_owner   owns the database and every table; used only by the migration step
#   sasi_app     the application: select / insert / update / delete + sequences, nothing else
#   sasi_backup  read-only (pg_read_all_data); used by the backup job
# =============================================================================
set -euo pipefail

: "${DB_NAME:?DB_NAME is required}"
: "${DB_OWNER_USER:?}"  ; : "${DB_OWNER_PASSWORD:?}"
: "${DB_APP_USER:?}"    ; : "${DB_APP_PASSWORD:?}"
: "${DB_BACKUP_USER:?}" ; : "${DB_BACKUP_PASSWORD:?}"
ADMIN="${POSTGRES_USER:-postgres}"

psql_admin() { psql -X -v ON_ERROR_STOP=1 --username "$ADMIN" "$@"; }

echo "[bootstrap] roles"
psql_admin --dbname postgres \
  -v owner="$DB_OWNER_USER" -v ownerpw="$DB_OWNER_PASSWORD" \
  -v app="$DB_APP_USER"     -v apppw="$DB_APP_PASSWORD" \
  -v bak="$DB_BACKUP_USER"  -v bakpw="$DB_BACKUP_PASSWORD" <<'SQL'
-- create each role if missing, and always (re)set its password so .env is the single source of truth
select format('create role %I login', :'owner') where not exists (select 1 from pg_roles where rolname = :'owner') \gexec
select format('create role %I login', :'app')   where not exists (select 1 from pg_roles where rolname = :'app')   \gexec
select format('create role %I login', :'bak')   where not exists (select 1 from pg_roles where rolname = :'bak')   \gexec
select format('alter role %I with login password %L nosuperuser nocreatedb nocreaterole', :'owner', :'ownerpw') \gexec
select format('alter role %I with login password %L nosuperuser nocreatedb nocreaterole', :'app',   :'apppw')   \gexec
select format('alter role %I with login password %L nosuperuser nocreatedb nocreaterole', :'bak',   :'bakpw')   \gexec
-- a runaway or abandoned transaction must not hold locks for ever
select format('alter role %I set idle_in_transaction_session_timeout = %L', :'app', '60s') \gexec
-- the backup role reads everything, and nothing else
select format('grant pg_read_all_data to %I', :'bak') \gexec
SQL

echo "[bootstrap] database ${DB_NAME}"
psql_admin --dbname postgres -v db="$DB_NAME" -v owner="$DB_OWNER_USER" <<'SQL'
select format('create database %I owner %I encoding %L template template0', :'db', :'owner', 'UTF8')
 where not exists (select 1 from pg_database where datname = :'db') \gexec
select format('alter database %I owner to %I', :'db', :'owner') \gexec
select format('alter database %I set timezone = %L', :'db', 'UTC') \gexec
-- nobody connects by default; only the three roles below
select format('revoke all on database %I from public', :'db') \gexec
SQL

echo "[bootstrap] extensions, schema privileges"
psql_admin --dbname "$DB_NAME" \
  -v db="$DB_NAME" -v owner="$DB_OWNER_USER" -v app="$DB_APP_USER" -v bak="$DB_BACKUP_USER" <<'SQL'
-- Extensions need a superuser, so they are created here. The migrations still say
-- "create extension if not exists", which then does nothing for the (non-super) owner role.
create extension if not exists pgcrypto;    -- gen_random_uuid()
create extension if not exists btree_gist;  -- GiST exclusion constraints (no overlapping payment periods)

select format('grant connect on database %I to %I, %I, %I', :'db', :'owner', :'app', :'bak') \gexec

-- the public schema: owner builds, the others only use
revoke all on schema public from public;
select format('alter schema public owner to %I', :'owner') \gexec
select format('grant usage on schema public to %I, %I', :'app', :'bak') \gexec

-- Every table / sequence the owner creates later (the migrations) is automatically usable by the app.
select format('alter default privileges for role %I in schema public grant select, insert, update, delete on tables to %I', :'owner', :'app') \gexec
select format('alter default privileges for role %I in schema public grant usage, select, update on sequences to %I', :'owner', :'app') \gexec
SQL

echo "[bootstrap] done"
