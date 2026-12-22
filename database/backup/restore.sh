#!/usr/bin/env bash
# =============================================================================
# Restore a dump made by backup.sh.
#
#   restore.sh <dump-file> [target-database] [--replace-live]
#
# By default the dump goes into a NEW database (sasi_milk_service_restore_<date>) so you can look at the data
# or test that backups really restore, without touching the live one. To replace the live database, stop the
# application first and pass --replace-live (the live database is DROPPED and recreated).
#
# Needs the superuser (POSTGRES_USER / POSTGRES_PASSWORD) because it creates and drops databases.
# Inside the stack:   docker compose --profile tools run --rm tools restore.sh /backups/latest.dump
# =============================================================================
set -euo pipefail

dump="${1:-}"; shift || true
target=""; live=false
for a in "$@"; do
  case "$a" in
    --replace-live) live=true ;;
    *) target="$a" ;;
  esac
done
[ -n "$dump" ] || { sed -n '2,13p' "$0"; exit 1; }
[ -s "$dump" ] || { echo "dump not found or empty: $dump" >&2; exit 1; }

export PGHOST="${PGHOST:-db}"
export PGPORT="${PGPORT:-5432}"
export PGUSER="${POSTGRES_USER:-postgres}"
export PGPASSWORD="${POSTGRES_PASSWORD:?POSTGRES_PASSWORD is required}"
DB_NAME="${DB_NAME:?DB_NAME is required}"
OWNER="${DB_OWNER_USER:?DB_OWNER_USER is required}"
APP="${DB_APP_USER:?DB_APP_USER is required}"
BAK="${DB_BACKUP_USER:?DB_BACKUP_USER is required}"

# checksum, when one was saved next to the dump
if [ -f "${dump}.sha256" ]; then
  ( cd "$(dirname "$dump")" && sha256sum -c "$(basename "$dump").sha256" ) || { echo "checksum mismatch — refusing to restore" >&2; exit 1; }
fi
pg_restore --list "$dump" > /dev/null || { echo "pg_restore cannot read this file" >&2; exit 1; }

if $live; then
  target="$DB_NAME"
  echo "!! REPLACING THE LIVE DATABASE '${target}' — the application must be stopped."
  if [ "${RESTORE_CONFIRM:-}" != "yes" ]; then
    read -r -p "Type the database name to confirm: " typed
    [ "$typed" = "$target" ] || { echo "not confirmed, nothing changed"; exit 1; }
  fi
else
  target="${target:-${DB_NAME}_restore_$(date +%Y%m%d)}"
  [ "$target" != "$DB_NAME" ] || { echo "to replace the live database use --replace-live" >&2; exit 1; }
fi

q() { psql -X -v ON_ERROR_STOP=1 -At --dbname postgres "$@"; }

echo "[restore] preparing database ${target}"
exists="$(q -c "select 1 from pg_database where datname = '${target}'")"
if grep -q 1 <<<"$exists"; then
  $live || { echo "database ${target} already exists — pick another name" >&2; exit 1; }
  q -c "select pg_terminate_backend(pid) from pg_stat_activity where datname = '${target}' and pid <> pg_backend_pid()" > /dev/null
  q -c "drop database \"${target}\""
fi
q -c "create database \"${target}\" owner \"${OWNER}\" encoding 'UTF8' template template0"
q -c "revoke all on database \"${target}\" from public"
q -c "grant connect on database \"${target}\" to \"${OWNER}\", \"${APP}\", \"${BAK}\""

psql -X -v ON_ERROR_STOP=1 --dbname "$target" > /dev/null <<'SQL'
create extension if not exists pgcrypto;
create extension if not exists btree_gist;
SQL

echo "[restore] loading ${dump}"
# --role makes the owner role the creator of every object, so the default privileges set up at bootstrap apply
# Extensions are left out of the restore: they were already created above by the superuser, and the owner role
# is not allowed to comment on them.
list="$(mktemp)"
pg_restore --list "$dump" | grep -v -E ' (EXTENSION|COMMENT) - (EXTENSION )?(pgcrypto|btree_gist)' > "$list"
pg_restore --dbname="$target" --no-owner --no-privileges --role="$OWNER" --exit-on-error --use-list="$list" "$dump"
rm -f "$list"

echo "[restore] privileges"
psql -X -v ON_ERROR_STOP=1 --dbname "$target" -v owner="$OWNER" -v app="$APP" -v bak="$BAK" > /dev/null <<'SQL'
select format('alter schema public owner to %I', :'owner') \gexec
revoke all on schema public from public;
select format('alter default privileges for role %I in schema public grant select, insert, update, delete on tables to %I', :'owner', :'app') \gexec
select format('alter default privileges for role %I in schema public grant usage, select, update on sequences to %I', :'owner', :'app') \gexec
SQL
GRANTS_SQL="${GRANTS_SQL:-/usr/local/bin/grant-app-privileges.sql}"
[ -f "$GRANTS_SQL" ] || GRANTS_SQL="$(dirname "$0")/../../scripts/grant-app-privileges.sql"
psql -X -v ON_ERROR_STOP=1 --dbname "$target" -v app="$APP" -v bak="$BAK" -f "$GRANTS_SQL" > /dev/null

echo "[restore] checking"
psql -X --dbname "$target" -At -c "select 'tables: ' || count(*) from information_schema.tables where table_schema = 'public' and table_type = 'BASE TABLE'"
psql -X --dbname "$target" -At -c "select 'producers: ' || count(*) from producers"
psql -X --dbname "$target" -At -c "select 'milk collections: ' || count(*) from milk_collections"
echo "[restore] done -> database ${target}"
$live && echo "Start the application again now."
exit 0
