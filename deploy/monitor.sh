#!/usr/bin/env bash
# =============================================================================
# Checks the server every 5 minutes (systemd timer). Sends an alert when a problem appears, repeats it
# every 6 hours while it lasts, and says when it is over. Everything goes to logs/monitor.log too.
# An outside uptime check on https://<ip>/healthz is still needed: a dead server cannot report itself.
# =============================================================================
set -uo pipefail
SMS_HOME="${SMS_HOME:-$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd -P)}"
ENV_FILE="$SMS_HOME/.env"
SMS="$SMS_HOME/sms"
STATE="$SMS_HOME/logs/monitor.state"
LOG="$SMS_HOME/logs/monitor.log"
mkdir -p "$SMS_HOME/logs"

setting() { sed -n "s/^$1=//p" "$ENV_FILE" 2>/dev/null | tail -1; }
problems=()
bad() { problems+=("$1"); }
older_than_hours() { [ ! -f "$1" ] || [ -n "$(find "$1" -mmin "+$(( $2 * 60 ))" 2>/dev/null)" ]; }

# containers, application and database
for svc in db backend web backup; do
  id="$("$SMS" compose ps -q "$svc" 2>/dev/null)"
  state="$(docker inspect -f '{{.State.Status}}{{if .State.Health}} {{.State.Health.Status}}{{end}}' "$id" 2>/dev/null || echo missing)"
  case "$state" in
    "running healthy"|"running starting"|running) ;;
    *) bad "$svc is $state" ;;
  esac
done
port="$(setting HTTPS_PORT)"; port="${port:-443}"
curl -fsSk -m 15 "https://127.0.0.1:$port/healthz" >/dev/null 2>&1 || bad "application is not answering on HTTPS (database down or app unavailable)"

# certificate: they live about 6 days and renew with about 3 left, so under 2 days means renewal is failing
cert="$("$SMS" compose exec -T web cat /etc/nginx/tls/fullchain.pem </dev/null 2>/dev/null)"
if [ -z "$cert" ]; then bad "no HTTPS certificate installed"
elif ! printf '%s\n' "$cert" | openssl x509 -noout -checkend 172800 >/dev/null 2>&1; then
  bad "HTTPS certificate expires within 48 hours: renewal is failing"
fi

# disk and memory
backups="$(setting BACKUP_PATH)"; backups="${backups:-./backups}"
case "$backups" in /*) ;; *) backups="$SMS_HOME/${backups#./}" ;; esac
for path in / "$backups"; do
  used="$(df -P "$path" 2>/dev/null | awk 'NR==2{gsub("%","",$5); print $5}')"
  [ -n "$used" ] && [ "$used" -ge 85 ] && bad "disk ${used}% full at $path"
done
if [ -r /proc/meminfo ]; then
  free="$(awk '/MemTotal/{t=$2}/MemAvailable/{a=$2}END{printf "%d", a*100/t}' /proc/meminfo)"
  [ "$free" -lt 10 ] && bad "only ${free}% memory available"
  load="$(awk '{print int($2)}' /proc/loadavg)"
  [ "$load" -gt $(( $(nproc) * 2 )) ] && bad "CPU overloaded (5 min load $load)"
fi

# backups
older_than_hours "$backups/last_success" 26 && bad "no successful database backup in the last 26 hours"
[ -f "$backups/last_failure" ] && bad "the last database backup reported a failure"
if [ -z "$(setting OFFSITE_REMOTE)" ]; then bad "off-server backup is not configured"
elif older_than_hours "$SMS_HOME/logs/offsite.last_success" 26; then bad "off-server backup copy is out of date"
fi

# last deployment
grep -qE "FAILED|failed" <<<"$(tail -1 "$SMS_HOME/logs/deployments.log" 2>/dev/null)" && bad "the last deployment failed"

# ---- report
notify() {
  local url; url="$(setting ALERT_WEBHOOK_URL)"
  echo "$(date '+%F %T') $1" >> "$LOG"
  [ -n "$url" ] && curl -fsS -m 10 -H 'Content-Type: application/json' -d "{\"text\":\"SMS server: $1\"}" "$url" >/dev/null 2>&1
}
now="$(printf '%s; ' ${problems[@]+"${problems[@]}"})"
# numbers change all the time; ignore them when deciding whether this is a new problem
key="$(printf '%s' "$now" | tr -d '0-9')"
last_key="$(sed -n 1p "$STATE" 2>/dev/null)"
if [ -z "$key" ]; then
  [ -n "$last_key" ] && notify "all checks are passing again"
  : > "$STATE"
  echo "all checks passed"
else
  if [ "$key" != "$last_key" ] || older_than_hours "$STATE" 6; then
    notify "$now"
    printf '%s\n' "$key" > "$STATE"
  fi
  printf 'PROBLEM: %s\n' "${problems[@]}"
fi
