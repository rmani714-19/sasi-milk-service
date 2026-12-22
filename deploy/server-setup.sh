#!/usr/bin/env bash
# =============================================================================
# One-time preparation of the Linux server (Ubuntu or Debian). Safe to run again. ../install.sh runs it for you.
#
#   sudo bash deploy/server-setup.sh --check                  look only: OS, size, public IP, NAT
#   sudo bash deploy/server-setup.sh --no-sleep               prepare the server (never sleeps)
#        [--tailscale]                    private access: install Tailscale, open NO web port (only SSH over the tailnet)
#        [--deploy-key ci.pub]            only for automatic deployment from GitHub
#        [--ssh-from 203.0.113.7/32]      allow SSH only from this range (CI must be able to reach it)
#        [--disable-ssh-passwords]        only once you have logged in with a key yourself
# =============================================================================
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/.." && pwd -P)"
check_only=false; deploy_key=""; ssh_from=""; no_passwords=false; no_sleep=false; use_tailscale=false
while [ $# -gt 0 ]; do
  case "$1" in
    --check) check_only=true ;;
    --no-sleep) no_sleep=true ;;
    --tailscale) use_tailscale=true ;;
    --deploy-key) deploy_key="$2"; shift ;;
    --ssh-from) ssh_from="$2"; shift ;;
    --disable-ssh-passwords) no_passwords=true ;;
    *) echo "unknown option $1" >&2; exit 1 ;;
  esac
  shift
done

say()  { echo; echo "== $*"; }
warn() { echo "!! $*"; }
[ "$(id -u)" = "0" ] || { echo "run with sudo" >&2; exit 1; }

say "Operating system and size"
. /etc/os-release
echo "$PRETTY_NAME, $(uname -m), $(nproc) CPU, $(awk '/MemTotal/{printf "%.1f GB RAM", $2/1048576}' /proc/meminfo), $(df -h --output=avail / | tail -1 | tr -d ' ') free disk"
case "$ID" in ubuntu|debian) ;; *) echo "this script supports Ubuntu and Debian only" >&2; exit 1 ;; esac
[ "$(nproc)" -ge 2 ] || warn "2 CPUs or more recommended"
[ "$(awk '/MemTotal/{print int($2/1048576+0.5)}' /proc/meminfo)" -ge 4 ] || warn "4 GB RAM or more recommended"

say "Network"
public_ip="$(curl -4 -fsS -m 10 https://api.ipify.org || true)"
local_ips="$(ip -4 -o addr show scope global | awk '{print $4}' | cut -d/ -f1 | grep -vE '^172\.(1[6-9]|2[0-9]|3[01])\.' || true)"
echo "public address seen from outside: ${public_ip:-unknown (no internet?)}"
echo "addresses on this machine      : $(echo $local_ips)"
if [ -n "$public_ip" ] && ! grep -qx "$public_ip" <<<"$local_ips"; then
  warn "the public address is not on this machine: it is behind NAT."
  warn "Ports 80 and 443 must be forwarded to it. If the address on your router's WAN side differs from"
  warn "$public_ip, or starts with 100.64-100.127, you are behind CGNAT and a public URL will not work."
fi
grep -qE '^100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.' <<<"$local_ips" && warn "CGNAT address on this machine"
echo "(confirm with your provider that $public_ip is STATIC)"
$check_only && exit 0

if [ -n "$deploy_key" ] && [ ! -f "$deploy_key" ]; then echo "no such file: $deploy_key" >&2; exit 1; fi

say "Packages"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y -qq ca-certificates curl openssl ufw fail2ban unattended-upgrades age rclone >/dev/null

if $use_tailscale && ! command -v tailscale >/dev/null; then
  say "Tailscale (from Tailscale's own package repository)"
  install -d -m 0755 /usr/share/keyrings
  curl -fsSL "https://pkgs.tailscale.com/stable/$ID/$VERSION_CODENAME.noarmor.gpg" -o /usr/share/keyrings/tailscale-archive-keyring.gpg
  curl -fsSL "https://pkgs.tailscale.com/stable/$ID/$VERSION_CODENAME.tailscale-keyring.list" -o /etc/apt/sources.list.d/tailscale.list
  apt-get update -qq
  apt-get install -y -qq tailscale >/dev/null
  systemctl enable --now tailscaled >/dev/null
fi

say "Docker Engine and Compose"
if ! command -v docker >/dev/null || ! docker compose version >/dev/null 2>&1; then
  install -m 0755 -d /etc/apt/keyrings
  curl -fsSL "https://download.docker.com/linux/$ID/gpg" -o /etc/apt/keyrings/docker.asc
  echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] https://download.docker.com/linux/$ID $VERSION_CODENAME stable" \
    > /etc/apt/sources.list.d/docker.list
  apt-get update -qq
  apt-get install -y -qq docker-ce docker-ce-cli containerd.io docker-buildx-plugin docker-compose-plugin >/dev/null
fi
if [ ! -f /etc/docker/daemon.json ]; then
  printf '{ "log-driver": "json-file", "log-opts": { "max-size": "10m", "max-file": "5" } }\n' > /etc/docker/daemon.json
  systemctl restart docker
fi
systemctl enable --now docker >/dev/null

say "Time zone and automatic security updates"
timedatectl set-timezone Asia/Kolkata
printf 'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";\n' > /etc/apt/apt.conf.d/20auto-upgrades

if $no_sleep; then
  say "Never sleep: this computer is a server"
  systemctl mask sleep.target suspend.target hibernate.target hybrid-sleep.target >/dev/null 2>&1
fi

say "Folders and the sms command"
install -d -m 700 "$root/backups"
install -d -m 755 "$root/logs"
chmod +x "$root/sms" "$here/monitor.sh" "$here/offsite.sh"
# the containers read these folders as other users
chmod -R a+rX "$root/database/init" "$root/database/migrations"
ln -sfn "$root/sms" /usr/local/bin/sms
if [ -n "$deploy_key" ]; then
  # automatic deployment from GitHub: a user that can do nothing but run the gate below
  id sms-deploy >/dev/null 2>&1 || useradd --system --create-home --shell /bin/bash --groups docker sms-deploy
  usermod -aG docker sms-deploy
  sed "s|@SMS@|$root|g" "$here/deploy-gate" > /usr/local/sbin/sms-deploy-gate
  chmod 755 /usr/local/sbin/sms-deploy-gate
  install -d -m 700 -o sms-deploy -g sms-deploy /home/sms-deploy/.ssh
  printf 'restrict,command="/usr/local/sbin/sms-deploy-gate" %s\n' "$(cat "$deploy_key")" > /home/sms-deploy/.ssh/authorized_keys
  chown sms-deploy:sms-deploy /home/sms-deploy/.ssh/authorized_keys
  chmod 600 /home/sms-deploy/.ssh/authorized_keys
  chown -R sms-deploy:sms-deploy "$root"
  [ -f "$root/.env" ] && chown root:sms-deploy "$root/.env" && chmod 640 "$root/.env"
fi

if $use_tailscale; then say "Firewall (no web port at all: the app is reachable only through Tailscale)"
else say "Firewall (only 80, 443 and SSH; the database and backend are never published)"; fi
ufw default deny incoming >/dev/null
ufw default allow outgoing >/dev/null
ssh_port="$(sshd -T 2>/dev/null | awk '/^port /{print $2; exit}')"; ssh_port="${ssh_port:-22}"
if [ -n "$ssh_from" ]; then ufw allow from "$ssh_from" to any port "$ssh_port" proto tcp >/dev/null
else ufw limit "$ssh_port"/tcp >/dev/null; fi
if $use_tailscale; then
  # SSH from other devices in the tailnet (the CI runner joins it for a deployment)
  ufw allow in on tailscale0 to any port "$ssh_port" proto tcp >/dev/null
else
  ufw allow 80/tcp >/dev/null
  ufw allow 443/tcp >/dev/null
fi
ufw --force enable >/dev/null
ufw status | sed 's/^/   /'
printf '[sshd]\nenabled = true\nmaxretry = 5\nbantime = 1h\n' > /etc/fail2ban/jail.d/sms.local
systemctl enable --now fail2ban >/dev/null && systemctl restart fail2ban

if $no_passwords; then
  say "SSH: keys only"
  if grep -qs . /root/.ssh/authorized_keys /home/*/.ssh/authorized_keys; then
    printf 'PasswordAuthentication no\nKbdInteractiveAuthentication no\nPermitRootLogin prohibit-password\n' > /etc/ssh/sshd_config.d/00-sms.conf
    sshd -t && systemctl reload ssh
    echo "password login is off. Keep this session open and test a new key login now."
  else
    warn "no SSH key found for any user; passwords left on so that you are not locked out"
  fi
fi

say "Scheduled jobs"
for f in "$here"/systemd/*.service "$here"/systemd/*.timer; do
  sed "s|@SMS@|$root|g" "$f" > "/etc/systemd/system/$(basename "$f")"
done
systemctl daemon-reload
for t in sms-cert-renew sms-monitor sms-offsite sms-restore-test; do systemctl enable --now "$t.timer" >/dev/null; done

say "Done"
if $use_tailscale; then
  echo "Next: 1) sudo tailscale up --hostname=<name, e.g. sms-prod>   (opens a sign-in link; use your own Tailscale account)"
  echo "      2) in the Tailscale admin console: DNS -> enable MagicDNS and HTTPS certificates"
  echo "      3) sudo $root/sms init --tailscale   (../install.sh --tailscale does 3 and 4 for you), then: sudo $root/sms tailscale serve"
  echo "Optional, once you can SSH in through Tailscale: sudo ufw delete limit ${ssh_port}/tcp   (closes SSH on the LAN/internet)"
else
  echo "Next: sudo $root/sms init --ip ${public_ip:-<static ip>}   (../install.sh does this for you)"
fi
