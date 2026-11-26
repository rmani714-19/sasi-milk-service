#!/usr/bin/env bash
# Shows backup health. With --check it exits non-zero when the last successful backup is older than 26 hours
# (used by the container health check).
BACKUP_DIR="${BACKUP_DIR:-/backups}"
ok="${BACKUP_DIR}/last_success"

if [ "${1:-}" = "--check" ]; then
  [ -f "$ok" ] || exit 1
  [ -z "$(find "$ok" -mmin +1560 2>/dev/null)" ]   # 1560 min = 26 h
  exit $?
fi

echo "Backup folder : ${BACKUP_DIR}"
[ -f "$ok" ] && echo "Last success  : $(cat "$ok")" || echo "Last success  : never"
[ -f "${BACKUP_DIR}/last_failure" ] && { echo "Last problem  :"; sed 's/^/    /' "${BACKUP_DIR}/last_failure"; }
for d in daily weekly monthly; do
  n="$(find "${BACKUP_DIR}/${d}" -name '*.dump' 2>/dev/null | wc -l | tr -d ' ')"
  echo "${d}: ${n} dump(s)"
done
echo "Newest dumps:"
ls -1t "${BACKUP_DIR}"/daily/*.dump 2>/dev/null | head -5 | while read -r f; do echo "    $(basename "$f")  $(du -h "$f" | cut -f1)"; done
