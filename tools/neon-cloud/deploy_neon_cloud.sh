#!/usr/bin/env bash
# 部署 Neon Cloud 驻车哨兵后端服务与黑曜石手机寻车页到 ota.jdoer.com (app-updater)
# 用法：
#   bash tools/neon-cloud/deploy_neon_cloud.sh

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
CARDESK_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)"

# shellcheck source=/dev/null
source "$CARDESK_DIR/targets/e03.env"
HOST="${OEM_UPDATE_HOST:-ota.jdoer.com}"
SSH_HOST="${APP_UPDATER_SSH:-app-updater}"
WEB_ROOT="${APP_UPDATER_ROOT:-/srv/app-updater}"

SSH_OPTS=(-o ServerAliveInterval=15 -o ServerAliveCountMax=4 -o ConnectTimeout=20)

echo "==> [1/4] Uploading neon_cloud_server.py and H5 Find-My-Car page to ${SSH_HOST}..."
scp -O "${SSH_OPTS[@]}" "$SCRIPT_DIR/neon_cloud_server.py" "${SSH_HOST}:/tmp/neon_cloud_server.py"
scp -O "${SSH_OPTS[@]}" "$SCRIPT_DIR/web/index.html" "${SSH_HOST}:/tmp/neon_car_index.html"

echo "==> [2/4] Installing systemd service neon-cloud.service & static /car/ console..."
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "sudo bash -s" -- "$HOST" "$WEB_ROOT" <<'REMOTE_SH'
set -euo pipefail
PUBLIC_HOST="$1"
WEB_ROOT="$2"

install -m 0755 /tmp/neon_cloud_server.py /usr/local/bin/neon_cloud_server.py
rm -f /tmp/neon_cloud_server.py

mkdir -p /srv/neon-cloud/vehicles
chmod 0700 /srv/neon-cloud /srv/neon-cloud/vehicles

mkdir -p "${WEB_ROOT}/car"
install -m 0644 /tmp/neon_car_index.html "${WEB_ROOT}/car/index.html"
rm -f /tmp/neon_car_index.html

cat >/etc/systemd/system/neon-cloud.service <<EOF
[Unit]
Description=Neon Cloud E03 Parking Sentinel Service
After=network.target

[Service]
Type=simple
Environment=NEON_CLOUD_BIND=127.0.0.1
Environment=NEON_CLOUD_PORT=18082
Environment=NEON_CLOUD_DATA_DIR=/srv/neon-cloud/vehicles
Environment=NEON_CLOUD_PUBLIC_BASE=https://${PUBLIC_HOST}
ExecStart=/usr/bin/python3 /usr/local/bin/neon_cloud_server.py
Restart=always
RestartSec=2
MemoryMax=48M
NoNewPrivileges=true

[Install]
WantedBy=multi-user.target
EOF

systemctl daemon-reload
systemctl enable --now neon-cloud.service
systemctl restart neon-cloud.service
REMOTE_SH

echo "==> [3/4] Ensuring Caddyfile routes /api/v1/sentinel/* -> 127.0.0.1:18082..."
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "sudo python3 - <<'PY'
import pathlib, subprocess

caddy_path = pathlib.Path('/etc/caddy/Caddyfile')
text = caddy_path.read_text(encoding='utf-8')
if '/api/v1/sentinel/*' not in text:
    needle = 'handle /api/diag-upload {'
    block = '''handle /api/v1/sentinel/* {
        reverse_proxy 127.0.0.1:18082
    }

    handle /api/diag-upload {'''
    if needle not in text:
        raise SystemExit('ERROR: Could not locate insertion anchor in /etc/caddy/Caddyfile')
    caddy_path.write_text(text.replace(needle, block, 1), encoding='utf-8')
    subprocess.run(['caddy', 'validate', '--config', '/etc/caddy/Caddyfile'], check=True)
    subprocess.run(['systemctl', 'reload', 'caddy'], check=True)
    print('Updated Caddyfile and reloaded Caddy.')
else:
    print('Caddyfile already has /api/v1/sentinel/* route.')
PY"

echo "==> [4/4] Verifying live HTTPS endpoints on https://${HOST}..."
curl -fsSL "https://${HOST}/api/v1/sentinel/health"
echo ""
curl -fsSI "https://${HOST}/car/" | grep -iE "HTTP/|content-type"
echo "DONE: Neon Cloud Parking Sentinel is live at https://${HOST}/car/"
