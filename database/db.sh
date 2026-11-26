#!/usr/bin/env bash
# Everyday commands for the SASI database stack.   ./db.sh help
set -euo pipefail
cd "$(dirname "$0")"

[ -f .env ] || { echo "No .env yet:  cp .env.example .env   and set the passwords." >&2; exit 1; }
set -a; . ./.env; set +a
DC=(docker compose)
DB_NAME="${DB_NAME:-sasi_milk_service}"

usage() {
cat <<TXT
./db.sh up              start everything: server, roles + database (first start), tables + indexes, daily backups
./db.sh down            stop the stack (data and backups are kept)
./db.sh migrate         apply new migrations from ./migrations (safe to repeat)
./db.sh status          migration history, containers, backup health
./db.sh verify          schema / index / privilege report
./db.sh psql            open a psql shell as the owner     (./db.sh psql admin  = as superuser)
./db.sh backup          take a backup now
./db.sh backups         list backups
./db.sh restore FILE [DB]       restore a dump into a NEW database (default ${DB_NAME}_restore_<date>)
./db.sh restore FILE --replace-live   replace the live database (stop the application first!)
./db.sh restore-test    restore the latest backup into a scratch database, check it, drop it
./db.sh logs [service]  follow logs
TXT
}

cmd="${1:-help}"; shift || true
case "$cmd" in
  up)       "${DC[@]}" up -d --build; "${DC[@]}" ps ;;
  down)     "${DC[@]}" down ;;
  migrate)  "${DC[@]}" run --rm migrate migrate ;;
  status)
    "${DC[@]}" ps
    echo; "${DC[@]}" run --rm migrate info
    echo; "${DC[@]}" exec backup status.sh ;;
  verify)
    "${DC[@]}" exec -T db psql -U "$POSTGRES_USER" -d "$DB_NAME" -v app="$DB_APP_USER" -v bak="$DB_BACKUP_USER" < scripts/verify.sql ;;
  psql)
    if [ "${1:-}" = "admin" ]; then
      "${DC[@]}" exec db psql -U "$POSTGRES_USER" -d "$DB_NAME"
    else
      "${DC[@]}" exec -e PGPASSWORD="$DB_OWNER_PASSWORD" db psql -U "$DB_OWNER_USER" -d "$DB_NAME"
    fi ;;
  backup)   "${DC[@]}" exec backup backup.sh ;;
  backups)  "${DC[@]}" exec backup status.sh ;;
  restore)
    [ -n "${1:-}" ] || { usage; exit 1; }
    file="$1"; shift
    # accept a path on this machine; the tools container sees ./backups as /backups
    case "$file" in /backups/*) ;; *) file="/backups/${file#*backups/}" ;; esac
    "${DC[@]}" --profile tools run --rm tools restore.sh "$file" "$@" ;;
  restore-test)
    scratch="${DB_NAME}_restoretest"
    "${DC[@]}" --profile tools run --rm tools restore.sh /backups/latest.dump "$scratch"
    "${DC[@]}" exec -T db psql -U "$POSTGRES_USER" -d postgres -c "drop database \"$scratch\"" ;;
  logs)     "${DC[@]}" logs -f --tail=100 "$@" ;;
  help|*)   usage ;;
esac
