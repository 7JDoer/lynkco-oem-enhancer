#!/usr/bin/env bash
# 管理并发布自建云端应用库到 ota.jdoer.com（https://ota.jdoer.com/apks/apks.json）
#
# 用法：
#   1) 初始化空清单：
#      bash tools/publish_self_apks.sh --init
#   2) 上传/更新一个 APK（按文件名去重并置顶到列表最前）：
#      bash tools/publish_self_apks.sh --apk /path/to/GKAIServiceUI_e03_ai.apk --name "小咔 AI 语音（E03 自研版）"
#   3) 从清单移除某个 APK：
#      bash tools/publish_self_apks.sh --remove GKAIServiceUI_e03_ai.apk

set -euo pipefail

SSH_HOST="${APP_UPDATER_SSH:-app-updater}"
REMOTE_ROOT="${APP_UPDATER_ROOT:-/srv/app-updater}"
HOST="${OEM_UPDATE_HOST:-ota.jdoer.com}"
SUB_PATH="apks"
MANIFEST_KEY="${SUB_PATH}/apks.json"

MODE=""
APK_PATH=""
DISPLAY_NAME=""
REMOVE_FILE=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --init) MODE="init"; shift ;;
    --apk) MODE="add"; APK_PATH="$2"; shift 2 ;;
    --name) DISPLAY_NAME="$2"; shift 2 ;;
    --remove) MODE="remove"; REMOVE_FILE="$2"; shift 2 ;;
    --ssh-host) SSH_HOST="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

[[ -n "$MODE" ]] || { echo "Usage: $0 --init | --apk <file.apk> [--name <label>] | --remove <file.apk>" >&2; exit 1; }

SSH_OPTS=(-o ServerAliveInterval=15 -o ServerAliveCountMax=4 -o ConnectTimeout=20)
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "mkdir -p '${REMOTE_ROOT}/${SUB_PATH}'"

TMP_CUR="$(mktemp /tmp/self-apks-cur.XXXXXX)"
TMP_NEW="$(mktemp /tmp/self-apks-new.XXXXXX)"
trap 'rm -f "$TMP_CUR" "$TMP_NEW"' EXIT

# 拉取当前线上清单（不存在则初始化为空）
if ssh "${SSH_OPTS[@]}" "$SSH_HOST" "test -f '${REMOTE_ROOT}/${MANIFEST_KEY}'"; then
  ssh "${SSH_OPTS[@]}" "$SSH_HOST" "cat '${REMOTE_ROOT}/${MANIFEST_KEY}'" > "$TMP_CUR"
else
  echo '{"schema":1,"updatedAt":"","items":[]}' > "$TMP_CUR"
fi

NOW_ISO="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

if [[ "$MODE" == "add" ]]; then
  [[ -f "$APK_PATH" ]] || { echo "ERROR: APK not found: $APK_PATH" >&2; exit 1; }
  APK_FILE="$(basename "$APK_PATH")"
  APK_SIZE="$(stat -f%z "$APK_PATH")"
  APK_SHA="$(shasum -a 256 "$APK_PATH" | awk '{print $1}')"
  APK_KEY="${SUB_PATH}/${APK_FILE}"
  [[ -n "$DISPLAY_NAME" ]] || DISPLAY_NAME="${APK_FILE%.apk}"

  echo "==> [1/3] Uploading ${APK_FILE} (${APK_SIZE} bytes) to ${SSH_HOST}:${REMOTE_ROOT}/${APK_KEY}"
  if command -v rsync >/dev/null 2>&1; then
    rsync -a --partial -e "ssh ${SSH_OPTS[*]}" "$APK_PATH" "${SSH_HOST}:${REMOTE_ROOT}/${APK_KEY}.tmp"
  else
    scp -O "${SSH_OPTS[@]}" "$APK_PATH" "${SSH_HOST}:${REMOTE_ROOT}/${APK_KEY}.tmp"
  fi
  ssh "${SSH_OPTS[@]}" "$SSH_HOST" "mv -f '${REMOTE_ROOT}/${APK_KEY}.tmp' '${REMOTE_ROOT}/${APK_KEY}' && chmod 644 '${REMOTE_ROOT}/${APK_KEY}'"

  python3 - "$TMP_CUR" "$TMP_NEW" "$NOW_ISO" "$DISPLAY_NAME" "$APK_FILE" "$APK_KEY" "$APK_SIZE" "$APK_SHA" <<'PY'
import json, sys
cur_p, out_p, now_iso, name, fname, key, size, sha = sys.argv[1:]
try:
    data = json.load(open(cur_p, encoding="utf-8"))
except Exception:
    data = {}
items = [it for it in data.get("items", []) if isinstance(it, dict) and it.get("file") != fname]
items.insert(0, {
    "name": name,
    "file": fname,
    "key": key,
    "size": int(size),
    "sha256": sha,
    "addedAt": now_iso,
})
out = {"schema": 1, "updatedAt": now_iso, "items": items}
with open(out_p, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY

elif [[ "$MODE" == "remove" ]]; then
  [[ -n "$REMOVE_FILE" ]] || { echo "ERROR: --remove requires filename" >&2; exit 1; }
  python3 - "$TMP_CUR" "$TMP_NEW" "$NOW_ISO" "$REMOVE_FILE" <<'PY'
import json, sys
cur_p, out_p, now_iso, fname = sys.argv[1:]
data = json.load(open(cur_p, encoding="utf-8"))
items = [it for it in data.get("items", []) if isinstance(it, dict) and it.get("file") != fname]
out = {"schema": 1, "updatedAt": now_iso, "items": items}
with open(out_p, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
  ssh "${SSH_OPTS[@]}" "$SSH_HOST" "rm -f '${REMOTE_ROOT}/${SUB_PATH}/${REMOVE_FILE}'"

else
  # --init: 若已有条目则保留，仅规范化结构
  python3 - "$TMP_CUR" "$TMP_NEW" "$NOW_ISO" <<'PY'
import json, sys
cur_p, out_p, now_iso = sys.argv[1:]
try:
    data = json.load(open(cur_p, encoding="utf-8"))
except Exception:
    data = {}
items = data.get("items", []) if isinstance(data.get("items"), list) else []
out = {"schema": 1, "updatedAt": data.get("updatedAt") or now_iso, "items": items}
with open(out_p, "w", encoding="utf-8") as f:
    json.dump(out, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY
fi

echo "==> [2/3] Publishing manifest to ${SSH_HOST}:${REMOTE_ROOT}/${MANIFEST_KEY}"
scp -O "${SSH_OPTS[@]}" "$TMP_NEW" "${SSH_HOST}:${REMOTE_ROOT}/${MANIFEST_KEY}.tmp"
ssh "${SSH_OPTS[@]}" "$SSH_HOST" "mv -f '${REMOTE_ROOT}/${MANIFEST_KEY}.tmp' '${REMOTE_ROOT}/${MANIFEST_KEY}' && chmod 644 '${REMOTE_ROOT}/${MANIFEST_KEY}'"

echo "==> [3/3] Verifying https://${HOST}/${MANIFEST_KEY}"
curl -fsSL "https://${HOST}/${MANIFEST_KEY}"
