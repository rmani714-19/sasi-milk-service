#!/usr/bin/env bash
# Schedules the daily backup with cron and keeps the container running.
set -euo pipefail

BACKUP_CRON="${BACKUP_CRON:-0 2 * * *}"
BACKUP_DIR="${BACKUP_DIR:-/backups}"
mkdir -p "$BACKUP_DIR"/{daily,weekly,monthly}

# Cron starts jobs with an almost empty environment, so hand it the settings the backup needs.
{
  for v in PGHOST PGPORT PGDATABASE PGUSER PGPASSWORD DB_NAME DB_BACKUP_USER DB_BACKUP_PASSWORD BACKUP_DIR \
           BACKUP_RETAIN_DAILY BACKUP_RETAIN_WEEKLY BACKUP_RETAIN_MONTHLY BACKUP_UPLOAD_CMD TZ; do
    [ -n "${!v-}" ] && printf 'export %s=%q\n' "$v" "${!v}"
  done
} > /etc/backup.env
chmod 600 /etc/backup.env

echo "${BACKUP_CRON} . /etc/backup.env; /usr/local/bin/backup.sh >> /proc/1/fd/1 2>&1" > /etc/crontabs/root
echo "[backup] scheduled: '${BACKUP_CRON}' (time zone ${TZ:-UTC}) -> ${BACKUP_DIR}"

if [ "${BACKUP_ON_START:-false}" = "true" ]; then
  /usr/local/bin/backup.sh || echo "[backup] start-up backup failed (will retry on schedule)"
fi

exec crond -f -l 8
