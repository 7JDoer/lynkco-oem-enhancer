#!/usr/bin/env bash
# 从服务器（app-updater:/srv/diag-logs/）列出或拉取车机上传的诊断包
# 用法：
#   bash tools/pull_diag_logs.sh           # 拉取最新一份到 ../diag-logs/
#   bash tools/pull_diag_logs.sh --list    # 列出服务器上的所有诊断包
#   bash tools/pull_diag_logs.sh --all     # 拉取全部诊断包到 ../diag-logs/

set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
OUT_DIR="$(cd "$SCRIPT_DIR/../.." && pwd)/diag-logs"
SSH_HOST="${APP_UPDATER_SSH:-app-updater}"
MODE="${1:-latest}"

mkdir -p "$OUT_DIR"

if [[ "$MODE" == "--list" ]]; then
  ssh "$SSH_HOST" "sudo sh -c 'ls -lh --time-style=long-iso /srv/diag-logs/*.zip 2>/dev/null' || echo '(暂无诊断包)'"
  exit 0
fi

if [[ "$MODE" == "--all" ]]; then
  FILES="$(ssh "$SSH_HOST" "sudo sh -c 'ls -1t /srv/diag-logs/*.zip 2>/dev/null' || true")"
else
  FILES="$(ssh "$SSH_HOST" "sudo sh -c 'ls -1t /srv/diag-logs/*.zip 2>/dev/null | head -n 1' || true")"
fi

if [[ -z "$FILES" ]]; then
  echo "服务器上暂无诊断包 (/srv/diag-logs/)"
  exit 0
fi

while IFS= read -r remote_path; do
  [[ -n "$remote_path" ]] || continue
  fname="$(basename "$remote_path")"
  echo "==> 拉取 ${fname} -> ${OUT_DIR}/${fname}"
  ssh "$SSH_HOST" "sudo cat '${remote_path}'" > "${OUT_DIR}/${fname}"
  ls -lh "${OUT_DIR}/${fname}"
done <<< "$FILES"
