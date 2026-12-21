#!/usr/bin/env bash
# 一键发布 E03 增强版 APK 与 latest.json 到自建 HTTPS 更新服务器（app-updater-vm）
# 用法：
#   bash tools/publish_self_hosted.sh \
#     --apk dist/LynkScape-OEM-E03-521-4412-preview.apk \
#     --channel preview \
#     --notes "更新说明..."

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
CARDESK_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$CARDESK_DIR/.." && pwd)"

TARGET="e03"
CHANNEL="preview"
APK_PATH=""
NOTES=""
NOTES_FILE=""
SSH_HOST="${APP_UPDATER_SSH:-app-updater}"
REMOTE_ROOT="${APP_UPDATER_ROOT:-/srv/app-updater}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --target) TARGET="$2"; shift 2 ;;
    --channel) CHANNEL="$2"; shift 2 ;;
    --apk) APK_PATH="$2"; shift 2 ;;
    --notes) NOTES="$2"; shift 2 ;;
    --notes-file) NOTES_FILE="$2"; shift 2 ;;
    --ssh-host) SSH_HOST="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

if [[ -n "$NOTES_FILE" ]]; then
  [[ -f "$NOTES_FILE" ]] || { echo "ERROR: --notes-file not found: $NOTES_FILE" >&2; exit 1; }
  NOTES="$(cat "$NOTES_FILE")"
fi

[[ -n "$APK_PATH" && -f "$APK_PATH" ]] || { echo "ERROR: --apk file not found: $APK_PATH" >&2; exit 1; }
[[ "$CHANNEL" == "stable" || "$CHANNEL" == "preview" ]] || { echo "ERROR: --channel must be stable or preview" >&2; exit 1; }

# shellcheck source=/dev/null
source "$CARDESK_DIR/targets/${TARGET}.env"
HOST="${OEM_UPDATE_HOST:-ota.jdoer.com}"
PREFIX="${OEM_UPDATE_PREFIX:-oem-enhancer/${TARGET}}"
PREFIX="${PREFIX#/}"
PREFIX="${PREFIX%/}"

AAPT="${ANDROID_HOME:-$ROOT_DIR/toolchain/sdk}/build-tools/34.0.0/aapt"
[[ -x "$AAPT" ]] || AAPT="$(command -v aapt)"

BADGING="$("$AAPT" dump badging "$APK_PATH")"
VER_CODE="$(echo "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -n 1)"
VER_NAME="$(echo "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
APK_TARGET="$("$AAPT" dump xmltree "$APK_PATH" AndroidManifest.xml | awk '/com\.cardesk\.oem\.target/{getline; if (match($0, /"[^"]+"/)) {print substr($0, RSTART+1, RLENGTH-2); exit}}')"

[[ -n "$VER_CODE" && -n "$VER_NAME" ]] || { echo "ERROR: failed to parse versionCode/versionName from $APK_PATH" >&2; exit 1; }
if [[ -n "$APK_TARGET" && "$APK_TARGET" != "$OEM_TARGET" ]]; then
  echo "ERROR: APK target '$APK_TARGET' != expected '$OEM_TARGET'" >&2
  exit 1
fi

APK_NAME="$(basename "$APK_PATH")"
APK_SIZE="$(stat -f%z "$APK_PATH")"
APK_SHA256="$(shasum -a 256 "$APK_PATH" | awk '{print $1}')"
PUBLISHED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
VER_CLEAN="${VER_NAME%-preview}"
VER_CLEAN="${VER_CLEAN%-oem}"

if [[ "$CHANNEL" == "preview" ]]; then
  SUB_PATH="${PREFIX}/preview"
else
  SUB_PATH="${PREFIX}"
fi
APK_KEY="${SUB_PATH}/${APK_NAME}"
MANIFEST_KEY="${SUB_PATH}/latest.json"

TMP_JSON="$(mktemp /tmp/latest.XXXXXX)"
trap 'rm -f "$TMP_JSON"' EXIT

python3 - "$TMP_JSON" "$VER_NAME" "$VER_CLEAN" "$VER_CODE" "$OEM_TARGET" "$NOTES" "$PUBLISHED_AT" "$APK_NAME" "$APK_KEY" "$APK_SIZE" "$APK_SHA256" <<'PY'
import json, sys
out, ver_name, ver_clean, ver_code, target, notes, published_at, apk_name, apk_key, apk_size, apk_sha = sys.argv[1:]
# 允许命令行传入字面量 "\n"，统一展开为真实换行，确保车机更新弹窗逐条分行展示
notes_formatted = notes.replace("\\n", "\n").strip()
manifest = {
    "schema": 1,
    "target": target.lower(),
    "version": ver_name,
    "versionCode": int(ver_code),
    "tag": f"v{ver_name}",
    "name": f"LynkScape E03 {ver_name} ({ver_code})",
    "notes": notes_formatted or f"LynkScape E03 自建更新源版本 {ver_name} ({ver_code})",
    "publishedAt": published_at,
    "apk": {
        "name": apk_name,
        "url": apk_key,
        "size": int(apk_size),
        "sha256": apk_sha,
    },
}
with open(out, "w", encoding="utf-8") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY

SSH_OPTS=(-o ServerAliveInterval=15 -o ServerAliveCountMax=4 -o ConnectTimeout=20)

echo "==> [1/3] Uploading APK (${APK_NAME}, ${APK_SIZE} bytes) to ${SSH_HOST}:${REMOTE_ROOT}/${APK_KEY}"
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "mkdir -p '${REMOTE_ROOT}/${SUB_PATH}'"
if command -v rsync >/dev/null 2>&1; then
  rsync -a --partial -e "ssh ${SSH_OPTS[*]}" "$APK_PATH" "${SSH_HOST}:${REMOTE_ROOT}/${APK_KEY}.tmp"
else
  scp -O "${SSH_OPTS[@]}" "$APK_PATH" "${SSH_HOST}:${REMOTE_ROOT}/${APK_KEY}.tmp"
fi
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "mv -f '${REMOTE_ROOT}/${APK_KEY}.tmp' '${REMOTE_ROOT}/${APK_KEY}' && chmod 644 '${REMOTE_ROOT}/${APK_KEY}'"

echo "==> [2/3] Publishing manifest to ${SSH_HOST}:${REMOTE_ROOT}/${MANIFEST_KEY}"
scp -O "${SSH_OPTS[@]}" "$TMP_JSON" "${SSH_HOST}:${REMOTE_ROOT}/${MANIFEST_KEY}.tmp"
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "mv -f '${REMOTE_ROOT}/${MANIFEST_KEY}.tmp' '${REMOTE_ROOT}/${MANIFEST_KEY}' && chmod 644 '${REMOTE_ROOT}/${MANIFEST_KEY}'"

echo "==> [3/3] Verifying live HTTPS endpoints"
MANIFEST_URL="https://${HOST}/${MANIFEST_KEY}"
APK_URL="https://${HOST}/${APK_KEY}"
echo "    Manifest: ${MANIFEST_URL}"
curl -fsSL "$MANIFEST_URL"
echo "    APK HEAD: ${APK_URL}"
curl -fsSI "$APK_URL" | grep -iE "HTTP/|content-type|content-length|cache-control"
echo "DONE: published ${VER_NAME} (${VER_CODE}) to ${MANIFEST_URL}"
