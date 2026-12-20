#!/usr/bin/env bash
# 方案 A：原车桌面（ecarx.launcher3）定点增强打包脚本。
#
# 架构：
#   - 保留 100% 原厂领克桌面 UI、原车底部空调 Dock 栏、原厂 :appsvr（AppPane / AppPaneService）
#     与全部系统广播（EAS_LAUNCH_BAT_*）；
#   - 注入 CarDesk 引擎为 classes2.dex（仅复用 PipSurface 画中画引擎与 VehicleController / 360 / 启停 / 方控模块）；
#   - 仅插 2 处极薄 Smali 钩子：
#       1) LauncherImpl$32.run() 末尾 -> OemCardEnhancer.onBindAppWidget()（将导航卡叠加为真·高德画中画，日历卡叠加为车控增强卡）；
#       2) Launcher.onResume / onPause / onDestroy -> OemCardEnhancer 生命周期回调（护航画中画与日夜重建）；
#   - 提升 versionCode (>999) 并用同把 AOSP platform 证书签名，免刷 /system 直接覆盖安装。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
CARDESK_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$CARDESK_DIR/.." && pwd)"

TOOLCHAIN="${CARDESK_TOOLCHAIN:-$ROOT_DIR/toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk-17.0.20.1+1/Contents/Home}"
export ANDROID_HOME="${ANDROID_HOME:-$TOOLCHAIN/sdk}"
export GRADLE_USER_HOME="${GRADLE_USER_HOME:-$ROOT_DIR/.gradle-home}"
GRADLE="${CARDESK_GRADLE:-$TOOLCHAIN/gradle-8.7/bin/gradle}"
BUILD_TOOLS="$TOOLCHAIN/sdk/build-tools/34.0.0"

TARGET="820a"
OEM_APK_ARG=""
CARDESK_APK=""
OUT_APK=""
CHANNEL="stable"
SKIP_BUILD=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --target) TARGET="$2"; shift 2 ;;
    --oem-apk) OEM_APK_ARG="$2"; shift 2 ;;
    --cardesk-apk) CARDESK_APK="$2"; SKIP_BUILD=1; shift 2 ;;
    --out) OUT_APK="$2"; shift 2 ;;
    --channel) CHANNEL="$2"; shift 2 ;;
    --preview) CHANNEL="preview"; shift ;;
    --stable) CHANNEL="stable"; shift ;;
    --skip-build) SKIP_BUILD=1; shift ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

TARGET_ENV="$CARDESK_DIR/targets/${TARGET}.env"
[[ -f "$TARGET_ENV" ]] || { echo "ERROR: target profile not found: $TARGET_ENV" >&2; exit 1; }
# shellcheck source=/dev/null
source "$TARGET_ENV"

OEM_APK="${OEM_APK_ARG:-${OEM_APK:-$OEM_APK_DEFAULT}}"
OEM_PACKAGE="${OEM_PACKAGE:-ecarx.launcher3}"
OEM_HOOK_PROFILE="${OEM_HOOK_PROFILE:-820a_launcher3}"
OEM_UPDATE_PREFIX="${OEM_UPDATE_PREFIX:-oem-enhancer}"
OEM_DOCK_HEIGHT_DP="${OEM_DOCK_HEIGHT_DP:-112}"
OEM_DOCK_RRO_ASSET="${OEM_DOCK_RRO_ASSET:-}"
OEM_DOCK_RRO_PKG="${OEM_DOCK_RRO_PKG:-}"
OEM_DOCK_RRO_VERSION="${OEM_DOCK_RRO_VERSION:-0}"
OEM_SYSTEMUI_PLUGIN_ASSET="${OEM_SYSTEMUI_PLUGIN_ASSET:-}"
OEM_SYSTEMUI_PLUGIN_PKG="${OEM_SYSTEMUI_PLUGIN_PKG:-}"
OEM_SYSTEMUI_PLUGIN_VERSION="${OEM_SYSTEMUI_PLUGIN_VERSION:-0}"
OEM_MEDIACENTER_ASSET="${OEM_MEDIACENTER_ASSET:-}"
OEM_MEDIACENTER_PKG="${OEM_MEDIACENTER_PKG:-}"
OEM_MEDIACENTER_VERSION="${OEM_MEDIACENTER_VERSION:-0}"
if [[ -z "$OUT_APK" ]]; then
  if [[ "$TARGET" == "820a" ]]; then
    OUT_APK="$CARDESK_DIR/dist/ecarx.launcher3-oem-enhanced.apk"
  else
    OUT_APK="$CARDESK_DIR/dist/${OEM_PACKAGE}-${TARGET}-oem-enhanced.apk"
  fi
fi

[[ -f "$OEM_APK" ]] || { echo "ERROR: OEM APK not found for target '$TARGET': $OEM_APK (pass --oem-apk <path> or place it at OEM_APK_DEFAULT)" >&2; exit 1; }
command -v apktool >/dev/null || { echo "ERROR: apktool not found" >&2; exit 1; }

PLATFORM_KEY="$CARDESK_DIR/platform-key/platform.pk8"
PLATFORM_CERT="$CARDESK_DIR/platform-key/platform.x509.pem"

if [[ "$SKIP_BUILD" -eq 0 ]]; then
  echo "==> [1/6] Building engine classes (target=$TARGET, package=$OEM_PACKAGE, r2=$OEM_UPDATE_PREFIX)..."
  (cd "$CARDESK_DIR" && "$GRADLE" assembleSystem \
    -PoemPackage="$OEM_PACKAGE" \
    -PoemTarget="$TARGET" \
    -PoemUpdatePrefix="$OEM_UPDATE_PREFIX" \
    -PoemDockHeightDp="$OEM_DOCK_HEIGHT_DP" \
    -PoemDockRroAsset="$OEM_DOCK_RRO_ASSET" \
    -PoemDockRroPkg="$OEM_DOCK_RRO_PKG" \
    -PoemDockRroVersion="$OEM_DOCK_RRO_VERSION" \
    -PoemSystemUiPluginAsset="$OEM_SYSTEMUI_PLUGIN_ASSET" \
    -PoemSystemUiPluginPkg="$OEM_SYSTEMUI_PLUGIN_PKG" \
    -PoemSystemUiPluginVersion="$OEM_SYSTEMUI_PLUGIN_VERSION" \
    -PoemMediaCenterAsset="$OEM_MEDIACENTER_ASSET" \
    -PoemMediaCenterPkg="$OEM_MEDIACENTER_PKG" \
    -PoemMediaCenterVersion="$OEM_MEDIACENTER_VERSION" \
    --offline)
fi

if [[ -z "$CARDESK_APK" ]]; then
  CARDESK_APK="$(find "$CARDESK_DIR/app/build/outputs/apk/system" -name "*.apk" | head -n 1)"
fi
[[ -f "$CARDESK_APK" ]] || { echo "ERROR: CarDesk APK not found: $CARDESK_APK" >&2; exit 1; }

VER_CODE="$(grep -E '^versionCode=' "$CARDESK_DIR/version.properties" | cut -d= -f2 | tr -d '[:space:]')"
VER_NAME="$(grep -E '^versionName=' "$CARDESK_DIR/version.properties" | cut -d= -f2 | tr -d '[:space:]')"
[[ -n "$VER_CODE" && "$VER_CODE" -gt 999 ]] || VER_CODE=4400
if [[ "$CHANNEL" == "preview" ]]; then
  ENHANCED_VER_NAME="${VER_NAME:-2.0.5}-preview"
else
  ENHANCED_VER_NAME="${VER_NAME:-2.0.5}-oem"
fi

WORK="$(mktemp -d "${TMPDIR:-/tmp}/oem-enhanced.XXXXXX")"
trap 'rm -rf "$WORK"' EXIT

echo "==> [2/6] Decoding OEM ecarx.launcher3..."
apktool d -f -o "$WORK/oem" "$OEM_APK" >/dev/null

echo "==> [3/6] Merging minimal resources, Manifest & injecting OemCardEnhancer hooks..."
mkdir -p "$WORK/oem/assets" "$WORK/oem/res/drawable" "$WORK/oem/res/drawable-nodpi" "$WORK/oem/res/values" "$WORK/oem/res/layout" "$WORK/oem/res/xml"

if [[ -d "$CARDESK_DIR/app/src/main/assets" ]]; then
  (cd "$CARDESK_DIR/app/src/main/assets" && tar --exclude='.gitignore' -cf - .) | (cd "$WORK/oem/assets" && tar -xf -)
fi
if [[ -z "$OEM_DOCK_RRO_ASSET" ]]; then
  rm -f "$WORK/oem/assets/oem-dock-glass-overlay.apk" "$WORK/oem/assets/oem-dock-glass-overlay-820a.apk"
elif [[ "$OEM_DOCK_RRO_ASSET" == "oem-dock-glass-overlay.apk" ]]; then
  rm -f "$WORK/oem/assets/oem-dock-glass-overlay-820a.apk"
fi
if [[ -n "$OEM_SYSTEMUI_PLUGIN_ASSET" && "$TARGET" == "820a" ]]; then
  echo "==> [3b/6] Building native 820A XCSystemUIPlugin (versionCode=$OEM_SYSTEMUI_PLUGIN_VERSION)..."
  bash "$SCRIPT_DIR/build-820a-systemui-plugin.sh" \
    --version-code "$OEM_SYSTEMUI_PLUGIN_VERSION" \
    --out "$WORK/oem/assets/$OEM_SYSTEMUI_PLUGIN_ASSET"
fi
if [[ -n "$OEM_MEDIACENTER_ASSET" ]]; then
  MC_SRC="$CARDESK_DIR/oem-base/$OEM_MEDIACENTER_ASSET"
  if [[ -f "$MC_SRC" ]]; then
    echo "==> [3c/6] Bundling target mediacenter plugin ($OEM_MEDIACENTER_ASSET, versionCode=$OEM_MEDIACENTER_VERSION)..."
    cp -f "$MC_SRC" "$WORK/oem/assets/$OEM_MEDIACENTER_ASSET"
  else
    echo "WARN: mediacenter plugin asset not found: $MC_SRC" >&2
  fi
fi

cp "$CARDESK_DIR/app/src/main/res/drawable/ic_cardesk.xml" "$WORK/oem/res/drawable/ic_cardesk.xml"
cp "$CARDESK_DIR/app/src/main/res/drawable/launch_background.xml" "$WORK/oem/res/drawable/launch_background.xml"
cp "$CARDESK_DIR/app/src/main/res/drawable-nodpi/qq_group_qr.webp" "$WORK/oem/res/drawable-nodpi/qq_group_qr.webp"
cp "$CARDESK_DIR/app/src/main/res/mipmap-xxhdpi/ic_launcher.png" "$WORK/oem/res/drawable-nodpi/ic_cardesk_launcher.png"
cp "$CARDESK_DIR/app/src/main/res/drawable-nodpi"/oem_widget_preview_*.webp "$WORK/oem/res/drawable-nodpi/"

cat > "$WORK/oem/res/layout/oem_card_widget_placeholder.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<FrameLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent" />
EOF

OEM_TARGET="$OEM_TARGET" OEM_DOCK_HEIGHT_DP="$OEM_DOCK_HEIGHT_DP" python3 - "$WORK/oem/res" <<'PYEOF'
import os, re, sys

res_dir = sys.argv[1]
w_re = re.compile(r'name="workspace_cell_width">\s*([0-9.]+)dp\s*</dimen>')
h_re = re.compile(r'name="workspace_cell_height">\s*([0-9.]+)dp\s*</dimen>')

generated = 0
for entry in sorted(os.listdir(res_dir)):
    if not (entry == "values" or entry.startswith("values-")):
        continue
    dimens = os.path.join(res_dir, entry, "dimens.xml")
    if not os.path.isfile(dimens):
        continue
    txt = open(dimens, encoding="utf-8").read()
    mw = w_re.search(txt)
    mh = h_re.search(txt)
    if not (mw and mh):
        continue
    w = float(mw.group(1))
    h = float(mh.group(1))
    # +2dp / +4dp 余量防止 1.5x/2x 密度取整后整数除法掉 1 格
    w1 = int(round(w)) + 2
    h1 = int(round(h)) + 2
    w2 = int(round(w * 2)) + 4
    h2 = int(round(h * 2)) + 4
    out = os.path.join(res_dir, entry, "oem_widget_dimens.xml")
    with open(out, "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources>\n'
            f'    <dimen name="oem_widget_1x_w">{w1}dp</dimen>\n'
            f'    <dimen name="oem_widget_1y_h">{h1}dp</dimen>\n'
            f'    <dimen name="oem_widget_2x_w">{w2}dp</dimen>\n'
            f'    <dimen name="oem_widget_2y_h">{h2}dp</dimen>\n'
            '</resources>\n'
        )
    print(f"  [widget-dimens] {entry}: cell={w}x{h}dp -> 1x1={w1}x{h1}dp, 1x2={w1}x{h2}dp, 2x2={w2}x{h2}dp")
    generated += 1

if generated == 0:
    out = os.path.join(res_dir, "values", "oem_widget_dimens.xml")
    with open(out, "w", encoding="utf-8") as f:
        f.write(
            '<?xml version="1.0" encoding="utf-8"?>\n'
            '<resources>\n'
            '    <dimen name="oem_widget_1x_w">182dp</dimen>\n'
            '    <dimen name="oem_widget_1y_h">122dp</dimen>\n'
            '    <dimen name="oem_widget_2x_w">364dp</dimen>\n'
            '    <dimen name="oem_widget_2y_h">244dp</dimen>\n'
            '</resources>\n'
        )

# 原厂页面指示器按底栏高度贴底定位：
# - 820A 将 112dp 收窄到 96dp 时下移 16dp；
# - E03 原厂 sw720dp 为 96dp，指示点位于 y=914..924px 与卡片底边（y=913px）紧贴叠加，
#   下移 10dp（15px@240dpi）至 y=929..939px，与卡片底边留出 16px 间距且仍在 Dock 顶边（943px）之上。
oem_target = os.environ.get("OEM_TARGET", "820a")
dock_dp = float(os.environ.get("OEM_DOCK_HEIGHT_DP", "112"))
if oem_target == "820a":
    delta = 112.0 - dock_dp
elif oem_target == "e03":
    delta = 10.0
else:
    delta = 0.0
if abs(delta) > 1e-6:
    pi_re = re.compile(r'(<dimen name="page_indicator_margin_bottom">)([0-9.]+)dp(</dimen>)')
    for entry in sorted(os.listdir(res_dir)):
        if not (entry == "values" or entry.startswith("values-")):
            continue
        dimens = os.path.join(res_dir, entry, "dimens.xml")
        if not os.path.isfile(dimens):
            continue
        txt = open(dimens, encoding="utf-8").read()
        if not pi_re.search(txt):
            continue
        new_txt = pi_re.sub(
            lambda m: f"{m.group(1)}{float(m.group(2)) - delta:g}dp{m.group(3)}", txt
        )
        with open(dimens, "w", encoding="utf-8") as f:
            f.write(new_txt)
        print(f"  [page-indicator] {entry}: margin_bottom 下移 {delta:g}dp (dock={dock_dp:g}dp)")
PYEOF

for key in quick_control music_lyric vehicle_status climate quick_apps clock_weather trip_energy carlink_fusion; do
  cat > "$WORK/oem/res/xml/oem_widget_${key}_1x2.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"
    android:initialLayout="@layout/oem_card_widget_placeholder"
    android:minHeight="@dimen/oem_widget_2y_h"
    android:minResizeHeight="@dimen/oem_widget_2y_h"
    android:minResizeWidth="@dimen/oem_widget_1x_w"
    android:minWidth="@dimen/oem_widget_1x_w"
    android:previewImage="@drawable/oem_widget_preview_${key}"
    android:resizeMode="none"
    android:updatePeriodMillis="0"
    android:widgetCategory="home_screen" />
EOF
  cat > "$WORK/oem/res/xml/oem_widget_${key}_1x1.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"
    android:initialLayout="@layout/oem_card_widget_placeholder"
    android:minHeight="@dimen/oem_widget_1y_h"
    android:minResizeHeight="@dimen/oem_widget_1y_h"
    android:minResizeWidth="@dimen/oem_widget_1x_w"
    android:minWidth="@dimen/oem_widget_1x_w"
    android:previewImage="@drawable/oem_widget_preview_${key}"
    android:resizeMode="none"
    android:updatePeriodMillis="0"
    android:widgetCategory="home_screen" />
EOF
done

cat > "$WORK/oem/res/xml/oem_widget_amap_pip_1x2.xml" <<EOF
<?xml version="1.0" encoding="utf-8"?>
<appwidget-provider xmlns:android="http://schemas.android.com/apk/res/android"
    android:initialLayout="@layout/oem_card_widget_placeholder"
    android:minHeight="@dimen/oem_widget_2y_h"
    android:minResizeHeight="@dimen/oem_widget_2y_h"
    android:minResizeWidth="@dimen/oem_widget_1x_w"
    android:minWidth="@dimen/oem_widget_1x_w"
    android:previewImage="@drawable/oem_widget_preview_amap_pip"
    android:resizeMode="none"
    android:updatePeriodMillis="0"
    android:widgetCategory="home_screen" />
EOF

cat > "$WORK/oem/res/values/cardesk_themes.xml" <<'EOF'
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="CardeskAppTheme" parent="@android:style/Theme.Material.NoActionBar">
        <item name="android:windowBackground">@drawable/launch_background</item>
        <item name="android:windowFullscreen">false</item>
        <item name="android:windowContentOverlay">@null</item>
        <item name="android:statusBarColor">#00000000</item>
        <item name="android:navigationBarColor">#00000000</item>
        <item name="android:windowLayoutInDisplayCutoutMode">shortEdges</item>
    </style>
</resources>
EOF

python3 - "$WORK/oem" "$VER_CODE" "$ENHANCED_VER_NAME" "$OEM_HOOK_PROFILE" "$OEM_TARGET" <<'PY'
import os
import re
import sys
import xml.etree.ElementTree as ET

oem_dir, ver_code, ver_name, hook_profile, oem_target = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], sys.argv[5]
if hook_profile not in ("820a_launcher3", "e03_launcher"):
    raise SystemExit(f"Unsupported OEM_HOOK_PROFILE: {hook_profile}")

# --- 1. Manifest 追加车控增强所需权限与方控广播 ---
ANDROID_NS = "http://schemas.android.com/apk/res/android"
ET.register_namespace("android", ANDROID_NS)
A = f"{{{ANDROID_NS}}}"

manifest_path = os.path.join(oem_dir, "AndroidManifest.xml")
tree = ET.parse(manifest_path)
root = tree.getroot()

existing_perms = {
    el.get(A + "name")
    for el in root.findall("uses-permission")
    if el.get(A + "name")
}

extra_perms = [
    "android.permission.QUERY_ALL_PACKAGES",
    "android.permission.MEDIA_CONTENT_CONTROL",
    "android.permission.BLUETOOTH",
    "android.permission.ACCESS_COARSE_LOCATION",
    "android.permission.ACCESS_FINE_LOCATION",
    "android.permission.RECORD_AUDIO",
    "android.permission.MODIFY_AUDIO_SETTINGS",
    "android.permission.WAKE_LOCK",
    "android.permission.CHANGE_WIFI_STATE",
    "android.permission.FOREGROUND_SERVICE",
    "android.permission.INTERNAL_SYSTEM_WINDOW",
    "android.permission.SYSTEM_ALERT_WINDOW",
    "android.permission.CHANGE_OVERLAY_PACKAGES",
    "android.permission.INSTALL_PACKAGES",
    "android.permission.DELETE_PACKAGES",
    "android.permission.WRITE_SECURE_SETTINGS",
    "android.permission.WRITE_SETTINGS",
    "android.permission.MODIFY_DAY_NIGHT_MODE",
    "android.permission.TETHER_PRIVILEGED",
    "android.permission.NETWORK_SETTINGS",
    "android.permission.CHANGE_NETWORK_STATE",
    "android.permission.MANAGE_USB",
    "android.permission.REBOOT",
    "android.permission.INJECT_EVENTS",
    "android.permission.DEVICE_POWER",
    "android.permission.MOUNT_UNMOUNT_FILESYSTEMS",
    "android.permission.SET_APPOP",
]

app_el = root.find("application")
assert app_el is not None
app_idx = list(root).index(app_el)
for perm in extra_perms:
    if perm not in existing_perms:
        root.insert(app_idx, ET.Element("uses-permission", {A + "name": perm}))
        app_idx += 1

app_el.set(A + "usesCleartextTraffic", "true")
# E03-521 原厂 Manifest 关闭了硬件加速（android:hardwareAccelerated="false"），
# 会导致整屏 1920x1080 壁纸/卡片/毛玻璃全部退化为 CPU 纯软件渲染而严重卡顿，统一强制开启 GPU 加速。
app_el.set(A + "hardwareAccelerated", "true")

extra_components_xml = """
<components xmlns:android="http://schemas.android.com/apk/res/android">
    <activity
        android:name="com.cardesk.launcher.oem.OemSettingsActivity"
        android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden|uiMode|density"
        android:exported="true"
        android:icon="@drawable/ic_cardesk_launcher"
        android:label="LynkScape增强设置"
        android:launchMode="singleTask"
        android:resizeableActivity="false"
        android:screenOrientation="landscape"
        android:theme="@style/CardeskAppTheme">
        <intent-filter>
            <action android:name="android.intent.action.MAIN" />
            <category android:name="android.intent.category.LAUNCHER" />
        </intent-filter>
    </activity>

    <service
        android:name="com.cardesk.launcher.oem.OemKeepAliveService"
        android:exported="false" />

    <service
        android:name="com.cardesk.launcher.core.media.MediaNotificationListener"
        android:exported="true"
        android:label="LynkScape增强设置"
        android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
        <intent-filter>
            <action android:name="android.service.notification.NotificationListenerService" />
        </intent-filter>
    </service>

    <service
        android:name="com.ecarx.qq.tool.service.MusicBridgeService"
        android:exported="true"
        android:label="LynkScape增强设置"
        android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE">
        <intent-filter>
            <action android:name="android.service.notification.NotificationListenerService" />
        </intent-filter>
    </service>

    <service
        android:name="com.cardesk.launcher.cluster.ClusterLyricsService"
        android:exported="false"
        android:label="LynkScape增强设置" />

    <provider
        android:name="com.cardesk.launcher.core.media.ArtworkProvider"
        android:authorities="ecarx.launcher3.artwork"
        android:exported="true"
        android:grantUriPermissions="true"
        android:label="LynkScape增强设置" />

    <provider
        android:name="com.cardesk.launcher.core.update.ApkFileProvider"
        android:authorities="ecarx.launcher3.apkprovider"
        android:exported="false"
        android:grantUriPermissions="true" />

    <receiver
        android:name="com.cardesk.launcher.core.SystemOps$InstallResultReceiver"
        android:exported="false">
        <intent-filter>
            <action android:name="com.cardesk.launcher.action.INSTALL_COMMIT" />
        </intent-filter>
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.core.TaskReceiver"
        android:exported="false" />

    <receiver
        android:name="com.cardesk.launcher.BootReceiver"
        android:enabled="true"
        android:exported="true">
        <intent-filter>
            <action android:name="android.intent.action.BOOT_COMPLETED" />
            <action android:name="android.intent.action.LOCKED_BOOT_COMPLETED" />
        </intent-filter>
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.ui.OemKeyReceiver"
        android:enabled="true"
        android:exported="true">
        <intent-filter android:priority="2147483647">
            <category android:name="android.intent.category.DEFAULT" />
            <action android:name="android.intent.action.MEDIA_BUTTON" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RVOICEASSIST_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_CUSTOM_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RSRC_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RCALL_EVENT" />
            <action android:name="ecarx.intent.action.ECARX_KEY_RMULTIFUNCTION_EVENT" />
        </intent-filter>
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemQuickControlWidgetProvider1x2"
        android:exported="true"
        android:label="快捷车控">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_quick_control_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemQuickControlWidgetProvider1x1"
        android:exported="true"
        android:label="快捷车控">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_quick_control_1x1" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemMusicLyricWidgetProvider1x2"
        android:exported="true"
        android:label="音乐歌词">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_music_lyric_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemMusicLyricWidgetProvider1x1"
        android:exported="true"
        android:label="音乐歌词">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_music_lyric_1x1" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemVehicleStatusWidgetProvider1x2"
        android:exported="true"
        android:label="车辆状态">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_vehicle_status_1x2" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemClimateWidgetProvider1x2"
        android:exported="true"
        android:label="车内环境与车控">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_climate_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemClimateWidgetProvider1x1"
        android:exported="true"
        android:label="车内环境与车控">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_climate_1x1" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemQuickAppsWidgetProvider1x2"
        android:exported="true"
        android:label="快捷应用">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_quick_apps_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemQuickAppsWidgetProvider1x1"
        android:exported="true"
        android:label="快捷应用">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_quick_apps_1x1" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemClockWeatherWidgetProvider1x2"
        android:exported="true"
        android:label="时钟天气">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_clock_weather_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemClockWeatherWidgetProvider1x1"
        android:exported="true"
        android:label="时钟天气">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_clock_weather_1x1" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemTripEnergyWidgetProvider1x2"
        android:exported="true"
        android:label="续航与能耗">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_trip_energy_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemTripEnergyWidgetProvider1x1"
        android:exported="true"
        android:label="续航与能耗">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_trip_energy_1x1" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemAmapPipWidgetProvider1x2"
        android:exported="true"
        android:label="高德画中画">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_amap_pip_1x2" />
    </receiver>

    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemCarLinkFusionWidgetProvider1x2"
        android:exported="true"
        android:label="手机融合">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_carlink_fusion_1x2" />
    </receiver>
    <receiver
        android:name="com.cardesk.launcher.oem.widgets.OemCarLinkFusionWidgetProvider1x1"
        android:exported="true"
        android:label="手机融合">
        <intent-filter>
            <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
        </intent-filter>
        <meta-data
            android:name="android.appwidget.provider"
            android:resource="@xml/oem_widget_carlink_fusion_1x1" />
    </receiver>
</components>
"""
existing_names = {el.get(A + "name") for el in app_el if el.get(A + "name")}
comp_root = ET.fromstring(extra_components_xml)
for child in comp_root:
    if child.get(A + "name") not in existing_names:
        app_el.append(child)

tree.write(manifest_path, encoding="utf-8", xml_declaration=True)

# --- 2. 注入 Launcher.smali 生命周期钩子 (onResume / onPause / onDestroy / onNewIntent) ---
launcher_smali = os.path.join(oem_dir, "smali", "ecarx", "launcher3", "Launcher.smali")
with open(launcher_smali, "r", encoding="utf-8") as f:
    l_text = f.read()

destroy_pattern = r"(\.method protected onDestroy\(\)V[\s\S]*?)(\n\s+return-void\n\.end method)"
assert re.search(destroy_pattern, l_text), "onDestroy not found in Launcher.smali"
l_text = re.sub(
    destroy_pattern,
    r"\1\n\n    invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherDestroy(Landroid/app/Activity;)V\2",
    l_text,
    count=1,
)

resume_pattern = r"(\.method protected onResume\(\)V[\s\S]*?)(\n\s+return-void\n\.end method)"
if re.search(resume_pattern, l_text):
    l_text = re.sub(
        resume_pattern,
        r"\1\n\n    invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherResume(Landroid/app/Activity;)V\2",
        l_text,
        count=1,
    )
    resume_method = ""
else:
    resume_method = """
.method protected onResume()V
    .locals 0

    invoke-super {p0}, Lecarx/launcher3/BaseActivity;->onResume()V

    invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherResume(Landroid/app/Activity;)V

    return-void
.end method
"""

stop_pattern = r"(\.method protected onStop\(\)V[\s\S]*?)(\n\s+return-void\n\.end method)"
if re.search(stop_pattern, l_text):
    l_text = re.sub(
        stop_pattern,
        r"\1\n\n    invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherStop(Landroid/app/Activity;)V\2",
        l_text,
        count=1,
    )
    stop_method = ""
else:
    stop_method = """
.method protected onStop()V
    .locals 0

    invoke-super {p0}, Lecarx/launcher3/BaseActivity;->onStop()V

    invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherStop(Landroid/app/Activity;)V

    return-void
.end method
"""

extra_methods = resume_method + stop_method + """
.method protected onPause()V
    .locals 0

    invoke-super {p0}, Lecarx/launcher3/BaseActivity;->onPause()V

    invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherPause(Landroid/app/Activity;)V

    return-void
.end method

.method protected onNewIntent(Landroid/content/Intent;)V
    .locals 0

    invoke-super {p0, p1}, Lecarx/launcher3/BaseActivity;->onNewIntent(Landroid/content/Intent;)V

    invoke-static {p0, p1}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onLauncherNewIntent(Landroid/app/Activity;Landroid/content/Intent;)V

    return-void
.end method
"""
with open(launcher_smali, "w", encoding="utf-8") as f:
    f.write(l_text.rstrip() + "\n" + extra_methods)

# --- 3. 注入 bindAppWidget 回调 Runnable（820A: LauncherImpl$32.smali / E03: oO00OOo0.smali） ---
smali_dir = os.path.join(oem_dir, "smali", "ecarx", "launcher3")
target_runnable = None
for fname in os.listdir(smali_dir):
    if not fname.endswith(".smali"):
        continue
    if hook_profile == "820a_launcher3" and not fname.startswith("LauncherImpl$"):
        continue
    fpath = os.path.join(smali_dir, fname)
    with open(fpath, "r", encoding="utf-8") as f:
        txt = f.read()
    if "add widget id=" not in txt:
        continue
    if hook_profile == "820a_launcher3" and "val$item:Lecarx/launcher3/LauncherAppWidgetInfo;" in txt:
        target_runnable = (fpath, fname, txt, "this$0:Lecarx/launcher3/LauncherImpl;", "val$item:Lecarx/launcher3/LauncherAppWidgetInfo;")
        break
    if hook_profile == "e03_launcher":
        m_item = re.search(r"\.field final synthetic (OooO00o:Lecarx/launcher3/[^;]+;)", txt)
        m_impl = re.search(r"\.field final synthetic (OooO0Oo:Lecarx/launcher3/[^;]+;)", txt)
        if m_item and m_impl:
            target_runnable = (fpath, fname, txt, m_impl.group(1), m_item.group(1))
            break

assert target_runnable is not None, f"Could not locate bindAppWidget Runnable smali for {hook_profile}"
r_path, r_name, r_text, impl_field, item_field = target_runnable
cls_desc = f"Lecarx/launcher3/{r_name[:-6]};"

run_idx = r_text.rfind(".method public run()V")
assert run_idx != -1, f"run() not found in {r_name}"
locals_match = re.search(r"\.locals\s+\d+\n", r_text[run_idx:])
assert locals_match is not None, f".locals not found in {r_name}.run()"
pre_insert_pos = run_idx + locals_match.end()
pre_hook = (
    f"\n    iget-object v0, p0, {cls_desc}->{item_field}\n\n"
    f"    invoke-static {{v0}}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->prepareWidgetLayout(Ljava/lang/Object;)V\n"
)
r_text = r_text[:pre_insert_pos] + pre_hook + r_text[pre_insert_pos:]

run_idx = r_text.rfind(".method public run()V")
ret_idx = r_text.rfind("return-void", run_idx)
assert ret_idx != -1, f"return-void not found in {r_name}"

hook_call = (
    f"    iget-object v0, p0, {cls_desc}->{impl_field}\n\n"
    f"    iget-object v1, p0, {cls_desc}->{item_field}\n\n"
    f"    invoke-static {{v0, v1}}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onBindAppWidget(Ljava/lang/Object;Ljava/lang/Object;)V\n\n    "
)
r_text = r_text[:ret_idx] + hook_call + r_text[ret_idx:]
with open(r_path, "w", encoding="utf-8") as f:
    f.write(r_text)

# --- 3b. 替换 AppPane.smali 的 moveTaskToBack(true) 为显式回到原车桌面，避免误露后台全屏高德 ---
apppane_smali = os.path.join(smali_dir, "AppPane.smali")
with open(apppane_smali, "r", encoding="utf-8") as f:
    ap_text = f.read()

move_back_re = re.compile(
    r"invoke-virtual \{p0, [vp]\d+\}, (?:Lecarx/launcher3/AppPane|Landroid/app/Activity);->moveTaskToBack\(Z\)Z"
)
assert move_back_re.search(ap_text), "moveTaskToBack not found in AppPane.smali"
ap_text = move_back_re.sub(
    "invoke-static {p0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->returnToOemHome(Landroid/app/Activity;)Z",
    ap_text,
    count=1,
)
with open(apppane_smali, "w", encoding="utf-8") as f:
    f.write(ap_text)

# --- 3c. 解除 EcarxAppFilter 对自身包名 ecarx.launcher3 的过滤，使「LynkScape增强设置」图标出现在原厂 AppPane ---
filter_smali = os.path.join(smali_dir, "EcarxAppFilter.smali")
with open(filter_smali, "r", encoding="utf-8") as f:
    filter_text = f.read()

target_skip = 'const-string v0, "ecarx.launcher3"'
assert target_skip in filter_text, "Expected self-package skip in EcarxAppFilter.smali"
filter_text = filter_text.replace(target_skip, 'const-string v0, "ecarx.launcher3.__unused_skip__"', 1)
with open(filter_smali, "w", encoding="utf-8") as f:
    f.write(filter_text)

# --- 3d. 保护 Workspace.updateEditMode()，跳过非 IAllItemsOperator 子视图（如 OemScenePageHost），防止长按原车卡片崩溃 ---
workspace_smali = os.path.join(smali_dir, "Workspace.smali")
with open(workspace_smali, "r", encoding="utf-8") as f:
    ws_text = f.read()

if hook_profile == "820a_launcher3":
    edit_iface = "Lecarx/launcher3/Workspace$IAllItemsOperator;"
    edit_method_re = re.compile(
        r"(\.method updateEditMode\(\)V\s+\.locals )6(.*?"
        r"invoke-virtual \{v2, v4\}, Lecarx/launcher3/ShortcutAndWidgetContainer;->getChildAt\(I\)Landroid/view/View;\s+"
        r"move-result-object v5\s+)"
        r"(check-cast v5, Lecarx/launcher3/Workspace\$IAllItemsOperator;\s+"
        r"invoke-interface \{v5, v0\}, Lecarx/launcher3/Workspace\$IAllItemsOperator;->setEditMode\(Z\)V)"
        r"(.*?:cond_1\s+)(return-void)",
        re.S,
    )
else:
    m_iface = re.search(r"invoke-interface \{v5, v0\}, (Lecarx/launcher3/[^;]+;)->setEditMode\(Z\)V", ws_text)
    assert m_iface, "setEditMode interface not found in E03 Workspace.smali"
    edit_iface = m_iface.group(1)
    edit_iface_esc = re.escape(edit_iface)
    edit_method_re = re.compile(
        r"(\.method [A-Za-z0-9_$]+\(\)V\s+\.locals )6(.*?"
        r"invoke-virtual \{v2, v4\}, Landroid/view/ViewGroup;->getChildAt\(I\)Landroid/view/View;\s+"
        r"move-result-object v5\s+)"
        rf"(check-cast v5, {edit_iface_esc}\s+"
        rf"invoke-interface \{{v5, v0\}}, {edit_iface_esc}->setEditMode\(Z\)V)"
        r"(.*?:cond_1\s+)(return-void)",
        re.S,
    )

assert edit_method_re.search(ws_text), f"updateEditMode cast not found in Workspace.smali ({hook_profile})"
ws_text = edit_method_re.sub(
    r"\g<1>7\g<2>"
    f"instance-of v6, v5, {edit_iface}\n\n"
    "    if-eqz v6, :cond_skip_edit\n\n"
    r"    \g<3>"
    "\n\n    :cond_skip_edit"
    r"\g<4>"
    "invoke-static {p0, v0}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onWorkspaceEditModeChanged(Landroid/view/ViewGroup;Z)V\n\n"
    r"    \g<5>",
    ws_text,
    count=1,
)
with open(workspace_smali, "w", encoding="utf-8") as f:
    f.write(ws_text)

# --- 3e. 注入 completeAddAppWidget() 钩子，使从原车「+ 添加卡片」新增的卡片立刻挂载实时视图 ---
if hook_profile == "820a_launcher3":
    launcher_impl_smali = os.path.join(smali_dir, "LauncherImpl.smali")
    with open(launcher_impl_smali, "r", encoding="utf-8") as f:
        li_text = f.read()

    add_widget_hook_re = re.compile(
        r"(\.method completeAddAppWidget\(IJJLandroid/appwidget/AppWidgetHostView;Lecarx/launcher3/LauncherAppWidgetProviderInfo;\)V[\s\S]*?"
        r"invoke-virtual \{v0, v1, v3\}, Lecarx/launcher3/LauncherImpl;->addWidgetToAutoAdvanceIfNeeded\(Landroid/view/View;Landroid/appwidget/AppWidgetProviderInfo;\)V\s+)"
        r"(\.line \d+\s+iget-object v1, v0, Lecarx/launcher3/LauncherImpl;->mWorkspace:Lecarx/launcher3/Workspace;\s+invoke-virtual \{v1\}, Lecarx/launcher3/Workspace;->addWidgetPlus\(\)V)",
    )
    assert add_widget_hook_re.search(li_text), "completeAddAppWidget addWidgetPlus anchor not found in LauncherImpl.smali"
    li_text = add_widget_hook_re.sub(
        r"\1invoke-static {v0, v13}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onBindAppWidget(Ljava/lang/Object;Ljava/lang/Object;)V\n\n    \2",
        li_text,
        count=1,
    )
    with open(launcher_impl_smali, "w", encoding="utf-8") as f:
        f.write(li_text)
else:
    impl_cls_name = impl_field.split(":", 1)[1].removeprefix("Lecarx/launcher3/").removesuffix(";")
    item_cls_desc = item_field.split(":", 1)[1]
    launcher_impl_smali = os.path.join(smali_dir, f"{impl_cls_name}.smali")
    with open(launcher_impl_smali, "r", encoding="utf-8") as f:
        li_text = f.read()

    e03_add_re = re.compile(
        r'(const-string v2, "desktop_widget_module_add_click"[\s\S]*?'
        r'invoke-virtual \{v2\}, Lecarx/launcher3/Workspace;->o0000O0\(\)V\s+)'
        rf'(\.line \d+\s+iget-object v1, v1, {re.escape(item_cls_desc)}->OooOo0O:Landroid/appwidget/AppWidgetHostView;)'
    )
    assert e03_add_re.search(li_text), f"completeAddAppWidget anchor not found in E03 {impl_cls_name}.smali"
    li_text = e03_add_re.sub(
        r"\1invoke-static {v0, v1}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->onBindAppWidget(Ljava/lang/Object;Ljava/lang/Object;)V\n\n    \2",
        li_text,
        count=1,
    )
    with open(launcher_impl_smali, "w", encoding="utf-8") as f:
        f.write(li_text)

# --- 3f. 若原厂存在 LauncherModel.WIDGET_PACKAGE_WHITE_LIST，则放行 ecarx.launcher3 自研卡片 ---
launcher_model_smali = os.path.join(smali_dir, "LauncherModel.smali")
with open(launcher_model_smali, "r", encoding="utf-8") as f:
    lm_text = f.read()

wl_anchor = (
    '    sget-object v0, Lecarx/launcher3/LauncherModel;->WIDGET_PACKAGE_WHITE_LIST:Ljava/util/HashSet;\n\n'
    '    const-string v1, "ecarx.autosecure"\n\n'
    '    invoke-virtual {v0, v1}, Ljava/util/HashSet;->add(Ljava/lang/Object;)Z'
)
if wl_anchor in lm_text:
    lm_text = lm_text.replace(
        wl_anchor,
        wl_anchor
        + '\n\n    sget-object v0, Lecarx/launcher3/LauncherModel;->WIDGET_PACKAGE_WHITE_LIST:Ljava/util/HashSet;\n\n'
        + '    const-string v1, "ecarx.launcher3"\n\n'
        + '    invoke-virtual {v0, v1}, Ljava/util/HashSet;->add(Ljava/lang/Object;)Z',
        1,
    )
    with open(launcher_model_smali, "w", encoding="utf-8") as f:
        f.write(lm_text)
elif hook_profile == "820a_launcher3":
    raise AssertionError("WIDGET_PACKAGE_WHITE_LIST anchor not found in LauncherModel.smali")

# --- 3g. 注入 updateWorkspaceScreenOrder() 过滤钩子 ---
# 原车每次写 `workspaceScreens` 表，都会把 `Workspace.mScreenOrder` 原样落库，
# 而我们的壁纸卡片页（9001）/ 独立分栏页（9002）是**运行时虚拟屏**。
# 一旦被落库，原车重建桌面（日夜切换 recreate）时就会把它恢复成一张空 CellLayout，
# 我们注入的场景页宿主不会随之恢复 —— 表现为「日夜切换后首页一片空白、画中画不显示」。
# 这里在写库前把虚拟屏号从屏序里摘掉，保持原车数据库干净。
screen_order_m = re.search(
    r"\.method public updateWorkspaceScreenOrder\([^)]*\)V(.*?)\.end method",
    lm_text,
    re.S,
)
screen_order_name = "updateWorkspaceScreenOrder"
if not screen_order_m:
    # E03（512/691）原厂 LauncherModel.smali 经过混淆（如 o00000O），通过明文日志锚点定位
    for m_cand in re.finditer(
        r"\.method public ([A-Za-z0-9_$]+)\(Landroid/content/Context;Ljava/util/ArrayList;[^\)]*\)V(.*?)\.end method",
        lm_text,
        re.S,
    ):
        if '"updateWorkspaceScreenOrder screens = "' in m_cand.group(2):
            screen_order_m = m_cand
            screen_order_name = m_cand.group(1)
            break
if screen_order_m:
    body_idx = 2 if screen_order_m.lastindex and screen_order_m.lastindex >= 2 else 1
    body = screen_order_m.group(body_idx)
    arr_reg_m = re.search(r"invoke-virtual \{(p\d)\}, Ljava/util/ArrayList;->size\(\)I", body)
    if arr_reg_m:
        arr_reg = arr_reg_m.group(1)
        new_body = re.sub(
            r"(\s*\.locals\s+\d+\n)",
            r"\1\n    invoke-static {" + arr_reg + "}, Lcom/cardesk/launcher/oem/OemCardEnhancer;->filterVirtualScreenIds(Ljava/util/ArrayList;)V\n",
            body,
            count=1,
        )
        lm_text = lm_text[: screen_order_m.start(body_idx)] + new_body + lm_text[screen_order_m.end(body_idx) :]
        with open(launcher_model_smali, "w", encoding="utf-8") as f:
            f.write(lm_text)
        print(f"    Hooked LauncherModel.{screen_order_name} (virtual screen ids filtered, reg={arr_reg})")
    else:
        print(f"    WARN: {screen_order_name}: ArrayList register not found, virtual screen ids may leak into OEM DB")
else:
    print("    WARN: updateWorkspaceScreenOrder not found in LauncherModel.smali, virtual screen ids may leak into OEM DB")

# --- 4. 更新 apktool.yml 与 AndroidManifest.xml 的 versionCode / versionName ---
yml_path = os.path.join(oem_dir, "apktool.yml")
with open(yml_path, "r", encoding="utf-8") as f:
    yml = f.read()
yml = re.sub(r"versionCode:\s*'?\d+'?", f"versionCode: {ver_code}", yml)
yml = re.sub(r"versionName:\s*.*", f"versionName: {ver_name}", yml)
with open(yml_path, "w", encoding="utf-8") as f:
    f.write(yml)

manifest_path = os.path.join(oem_dir, "AndroidManifest.xml")
tree_v = ET.parse(manifest_path)
root_v = tree_v.getroot()
root_v.set(f"{{{ANDROID_NS}}}versionCode", str(ver_code))
root_v.set(f"{{{ANDROID_NS}}}versionName", str(ver_name))
app_v = root_v.find("application")
if app_v is not None:
    for md in list(app_v.findall("meta-data")):
        if md.get(f"{{{ANDROID_NS}}}name") == "com.cardesk.oem.target":
            app_v.remove(md)
    md_el = ET.SubElement(app_v, "meta-data")
    md_el.set(f"{{{ANDROID_NS}}}name", "com.cardesk.oem.target")
    md_el.set(f"{{{ANDROID_NS}}}value", oem_target.strip().lower())
tree_v.write(manifest_path, encoding="utf-8", xml_declaration=True)

print(f"    Hooked Launcher.smali + {r_name}, target={oem_target}, versionCode={ver_code} ({ver_name})")
PY

# 体积优化（梯度 1）：
# 1) 剔除非 arm64-v8a 冗余架构库（820A/E03 实车及验证机均为纯 arm64-v8a，设 KEEP_ALL_ABIS=1 可跳过）
if [[ -d "$WORK/oem/lib" && "${KEEP_ALL_ABIS:-0}" != "1" ]]; then
  for abi_dir in "$WORK/oem/lib"/*; do
    [[ -d "$abi_dir" ]] || continue
    abi_name="$(basename "$abi_dir")"
    if [[ "$abi_name" != "arm64-v8a" ]]; then
      rm -rf "$abi_dir"
    fi
  done
fi
# 2) 移除 apktool.yml doNotCompress 里的 dex/so（targetSdk=28 默认 extractNativeLibs=true，DEFLATE 压缩可为 E03 省 ~2.27MB）
if [[ -f "$WORK/oem/apktool.yml" ]]; then
  python3 - "$WORK/oem/apktool.yml" <<'PY_YML'
import sys, re
p = sys.argv[1]
lines = open(p, encoding="utf-8").read().splitlines(True)
out = []
in_dnc = False
removed = 0
for line in lines:
    if line.startswith("doNotCompress:"):
        in_dnc = True
        out.append(line)
        continue
    if in_dnc:
        if re.match(r"^\s*-\s+", line):
            val = line.strip()[2:].strip().strip("'\"")
            if val in ("dex", ".dex", "so", ".so") or val.endswith(".dex") or val.endswith(".so"):
                removed += 1
                continue
        elif line.strip() and not line.startswith(" "):
            in_dnc = False
    out.append(line)
open(p, "w", encoding="utf-8").writelines(out)
if removed:
    print(f"    Enabled DEFLATE for {removed} dex/so entries in apktool.yml")
PY_YML
fi

echo "==> [4/6] Rebuilding patched OEM APK with apktool..."
apktool b -o "$WORK/oem-patched.apk" "$WORK/oem" >/dev/null

echo "==> [5/6] Injecting CarDesk engine dex as classes2.dex..."
mkdir -p "$WORK/dex"
(cd "$WORK/dex" && unzip -q "$CARDESK_APK" 'classes*.dex')

NEXT_IDX=2
for f in $(ls "$WORK/dex"/classes*.dex | sort -V); do
  TARGET_NAME="classes${NEXT_IDX}.dex"
  cp "$f" "$WORK/$TARGET_NAME"
  (cd "$WORK" && zip -q -9 -u "$WORK/oem-patched.apk" "$TARGET_NAME")
  echo "    Added $TARGET_NAME ($(stat -f%z "$WORK/$TARGET_NAME") bytes)"
  NEXT_IDX=$((NEXT_IDX + 1))
done

echo "==> [6/6] Zipaligning and signing with AOSP platform key..."
mkdir -p "$(dirname "$OUT_APK")"
"$BUILD_TOOLS/zipalign" -f -p 4 "$WORK/oem-patched.apk" "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
  --key "$PLATFORM_KEY" \
  --cert "$PLATFORM_CERT" \
  --out "$OUT_APK" \
  "$WORK/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_APK" | grep -E "Signer #1 certificate (DN|SHA-1)"
TARGET_UPPER="$(echo "$OEM_TARGET" | tr '[:lower:]' '[:upper:]')"
FW_PART="${OEM_FIRMWARE_VER:+-${OEM_FIRMWARE_VER}}"
RELEASE_APK="$(dirname "$OUT_APK")/LynkScape-OEM-${TARGET_UPPER}${FW_PART}-${VER_CODE}-${CHANNEL}.apk"
cp -f "$OUT_APK" "$RELEASE_APK"
ls -lh "$OUT_APK" "$RELEASE_APK"
echo "DONE: $OUT_APK"
echo "RELEASE_APK: $RELEASE_APK"
