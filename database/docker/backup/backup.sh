#!/usr/bin/env bash
# =============================================================================
# One backup of the SASI database: a compressed pg_dump (custom format) that is verified, checksummed,
# rotated (daily / weekly / monthly) and optionally copied off the machine.
#
# Works inside the backup container (defaults below) and on a plain host:
#   PGHOST=localhost PGPORT=5440 DB_NAME=sasi_milk_service DB_BACKUP_USER=sasi_backup \
#   DB_BACKUP_PASSWORD=... BACKUP_DIR=./backups ./backup.sh
#
# pg_dump takes a consistent snapshot while the application keeps running; no downtime is needed.
# =============================================================================
set -euo pipefail

export PGHOST="${PGHOST:-db}"
export PGPORT="${PGPORT:-5432}"
DB_NAME="${DB_NAME:?DB_NAME is required}"
export PGUSER="${DB_BACKUP_USER:?DB_BACKUP_USER is required}"
export PGPASSWORD="${DB_BACKUP_PASSWORD:?DB_BACKUP_PASSWORD is required}"
BACKUP_DIR="${BACKUP_DIR:-/backups}"
RETAIN_DAILY="${BACKUP_RETAIN_DAILY:-14}"
RETAIN_WEEKLY="${BACKUP_RETAIN_WEEKLY:-8}"
RETAIN_MONTHLY="${BACKUP_RETAIN_MONTHLY:-12}"

stamp="$(date +%Y%m%d-%H%M%S)"
name="${DB_NAME}-${stamp}.dump"
tmp="${BACKUP_DIR}/.in-progress-${name}"
mkdir -p "${BACKUP_DIR}"/{daily,weekly,monthly}

log() { echo "[backup $(date '+%F %T')] $*"; }
fail() {
  log "FAILED: $*"
  rm -f "$tmp"
  date -u +%FT%TZ > "${BACKUP_DIR}/last_failure"
  echo "$*" >> "${BACKUP_DIR}/last_failure"
  exit 1
}

log "dumping ${DB_NAME} from ${PGHOST}:${PGPORT} as ${PGUSER}"
pg_dump --dbname="$DB_NAME" --format=custom --compress=6 --no-owner --no-privileges --file="$tmp" \
  || fail "pg_dump returned an error"

# 1) the file must be readable by pg_restore and contain the data we expect
[ -s "$tmp" ] || fail "dump file is empty"
toc="$(pg_restore --list "$tmp")" || fail "pg_restore cannot read the dump"
echo "$toc" | grep -q "TABLE DATA public milk_collections" || fail "dump has no milk_collections data section"
echo "$toc" | grep -q "TABLE DATA public settlements"     || fail "dump has no settlements data section"

# 2) keep it
dest="${BACKUP_DIR}/daily/${name}"
mv "$tmp" "$dest"
( cd "${BACKUP_DIR}/daily" && sha256sum "$name" > "${name}.sha256" )
size="$(du -h "$dest" | cut -f1)"
log "saved ${dest} (${size})"

# 3) weekly (Sunday) and monthly (1st) copies live longer
[ "$(date +%u)" = "7" ]  && { cp "$dest" "${BACKUP_DIR}/weekly/${name}";  log "weekly copy kept"; }
[ "$(date +%d)" = "01" ] && { cp "$dest" "${BACKUP_DIR}/monthly/${name}"; log "monthly copy kept"; }

# 4) rotate
find "${BACKUP_DIR}/daily"   -type f -mtime "+${RETAIN_DAILY}"                    -delete
find "${BACKUP_DIR}/weekly"  -type f -mtime "+$(( RETAIN_WEEKLY * 7 ))"           -delete
find "${BACKUP_DIR}/monthly" -type f -mtime "+$(( RETAIN_MONTHLY * 31 ))"         -delete

# 5) record success, point "latest" at it
ln -sf "daily/${name}" "${BACKUP_DIR}/latest.dump"
date -u +%FT%TZ > "${BACKUP_DIR}/last_success"
rm -f "${BACKUP_DIR}/last_failure"

# 6) optional off-machine copy; a failure here is reported but the local backup stands
if [ -n "${BACKUP_UPLOAD_CMD:-}" ]; then
  log "running upload command"
  if ! BACKUP_FILE="$dest" bash -c "$BACKUP_UPLOAD_CMD"; then
    log "WARNING: upload command failed — the local backup is safe, but it is NOT off this machine"
    echo "upload failed for ${name}" >> "${BACKUP_DIR}/last_failure"
    exit 2
  fi
fi
log "done"
