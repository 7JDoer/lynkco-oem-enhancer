#!/usr/bin/env bash
# 从源码可复现构建 E03 纯实心座舱融合底栏 RRO（~8 KB，无代码、无透明、无模糊）：
#   targetPackage = com.ecarx.systemui.plugin
#   package       = com.cardesk.oemdock.cockpit.overlay
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$REPO_DIR/.." && pwd)"

TOOLCHAIN="${CARDESK_TOOLCHAIN:-$ROOT_DIR/toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk-17.0.20.1+1/Contents/Home}"
ANDROID_JAR="${ANDROID_HOME:-$TOOLCHAIN/sdk}/platforms/android-29/android.jar"
BUILD_TOOLS="${ANDROID_HOME:-$TOOLCHAIN/sdk}/build-tools/34.0.0"

SRC_DIR="$SCRIPT_DIR/dock-cockpit-overlay"
OUT_ASSET="$REPO_DIR/app/src/main/assets/oem-dock-cockpit-overlay.apk"
WORK_DIR="$(mktemp -d)"
trap 'rm -rf "$WORK_DIR"' EXIT

"$BUILD_TOOLS/aapt2" compile --dir "$SRC_DIR/res" -o "$WORK_DIR/res.zip"
"$BUILD_TOOLS/aapt2" link \
  --auto-add-overlay \
  -I "$ANDROID_JAR" \
  --manifest "$SRC_DIR/AndroidManifest.xml" \
  --min-sdk-version 28 \
  --target-sdk-version 29 \
  -R "$WORK_DIR/res.zip" \
  -o "$WORK_DIR/unsigned.apk"

"$BUILD_TOOLS/zipalign" -f 4 "$WORK_DIR/unsigned.apk" "$WORK_DIR/aligned.apk"
mkdir -p "$(dirname "$OUT_ASSET")"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$REPO_DIR/platform-key/cardesk-platform.jks" \
  --ks-pass pass:cardesk \
  --ks-key-alias cardesk \
  --key-pass pass:cardesk \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --out "$OUT_ASSET" \
  "$WORK_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify "$OUT_ASSET"
ls -lh "$OUT_ASSET"
