#!/usr/bin/env bash
# =============================================================================
# Install or update SASI MILK SERVICE on your own Ubuntu computer, from this folder.
# No GitHub or cloud account needed. Run it again after copying a newer version over this folder:
# it backs up, updates, checks, and goes back to the previous version by itself if the check fails.
#
#   sudo ./install.sh --ip <static public IP, or this computer's network IP>
# =============================================================================
set -euo pipefail

root="$(cd "$(dirname "$0")" && pwd -P)"
cd "$root"
ip=""
while [ $# -gt 0 ]; do
  case "$1" in
    --ip) ip="${2:?--ip needs an address}"; shift ;;
    *) echo "unknown option $1" >&2; exit 1 ;;
  esac
  shift
done

# SKIP_SETUP=1 is for rehearsing on a computer that already has Docker (a laptop)
if [ "${SKIP_SETUP:-0}" != "1" ]; then
  [ "$(id -u)" = "0" ] || { echo "run with sudo" >&2; exit 1; }
  bash deploy/server-setup.sh --no-sleep
fi

# the containers read these as other users
chmod +x sms
chmod -R a+rX database/init database/migrations
mkdir -p backups logs
chmod 700 backups

if [ ! -f .env ]; then
  [ -n "$ip" ] || { echo "first install: add --ip <address>" >&2; exit 1; }
  ./sms init --ip "$ip"
fi

echo; echo "== Building and starting (the first time takes several minutes)"
./sms update

cat <<TXT

Installed. Next:
  sudo sms user password admin                set your password (nobody can sign in before this)
  sudo sms cert self-signed <network-ip>      temporary certificate, to try it on your own network
  sudo sms cert test && sudo sms cert issue   real certificate, once the public IP reaches this computer
TXT
