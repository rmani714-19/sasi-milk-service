#!/usr/bin/env bash
# =============================================================================
# Copies database backups off the server, encrypted (daily systemd timer).
# Needs in .env:
#   OFFSITE_REMOTE=remote:folder          an rclone remote set up with `rclone config`
#   OFFSITE_AGE_RECIPIENT=age1...         public key; keep the private key OFF this server
# Nothing is ever mirrored: a wiped server cannot delete the copies it already sent.
# =============================================================================
set -euo pipefail
SMS_HOME="${SMS_HOME:-$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd -P)}"
ENV_FILE="$SMS_HOME/.env"
setting() { sed -n "s/^$1=//p" "$ENV_FILE" | tail -1; }

remote="$(setting OFFSITE_REMOTE)"; recipient="$(setting OFFSITE_AGE_RECIPIENT)"
[ -n "$remote" ] && [ -n "$recipient" ] || { echo "off-server backup is not configured (OFFSITE_REMOTE, OFFSITE_AGE_RECIPIENT)"; exit 0; }
backups="$(setting BACKUP_PATH)"; backups="${backups:-./backups}"
case "$backups" in /*) ;; *) backups="$SMS_HOME/${backups#./}" ;; esac
out="$SMS_HOME/offsite"
mkdir -p "$out" "$SMS_HOME/logs"

for kind in daily weekly monthly; do
  mkdir -p "$out/$kind"
  for dump in "$backups/$kind"/*.dump; do
    [ -f "$dump" ] || continue
    target="$out/$kind/$(basename "$dump").age"
    [ -f "$target" ] || age -r "$recipient" -o "$target" "$dump"
  done
  # local encrypted copies follow the local rotation
  find "$out/$kind" -type f -name '*.dump.age' -mtime +100 -delete
  rclone copy "$out/$kind" "$remote/$kind"
done

# remote retention: 7 daily, 4 weekly, 3 monthly
rclone delete "$remote/daily"   --min-age 8d
rclone delete "$remote/weekly"  --min-age 29d
rclone delete "$remote/monthly" --min-age 94d

date -u +%FT%TZ > "$SMS_HOME/logs/offsite.last_success"
echo "off-server copy done -> $remote"
