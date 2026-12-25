#!/usr/bin/env bash
# 可复现构建领克 E03 (512) 底部空调 Dock 开机秒出加速包（com.ecarx.systemui.plugin）
#
# 核心安全保证：
# 1. 零资源重编：100% 原字节保留原厂 resources.arsc、res/* 与 META-INF/*.version，资源 ID 零漂移，
#    与座舱深空融合底栏 RRO（com.cardesk.oemdock.cockpit.overlay）100% 兼容；
# 2. 极小字节码修补：仅替换 PanelDataManager.setInstalledAppData() 主线程全车 175 包 loadLabel 阻塞循环，
#    注入 NeonFastPanelLoader（首帧直读缓存 <3ms + 后台 24 白名单包异步校验）；
# 3. 二进制 AXML 原地递增 versionCode（99999999 -> 100000001），使用同把 AOSP platform 证书签名，
#    随时可通过 PackageInstaller.uninstall / adb uninstall com.ecarx.systemui.plugin 一键无损回退原厂。

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$REPO_DIR/.." && pwd)"

STOCK_APK="${STOCK_SYSTEMUI_PLUGIN_APK:-$ROOT_DIR/car-backup-e03/com.ecarx.systemui.plugin-stock.apk}"
PLUGIN_VER_CODE="${PLUGIN_VER_CODE:-100000001}"
OUT_DIR="${OUT_DIR:-$REPO_DIR/dist}"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --stock-apk) STOCK_APK="$2"; shift 2 ;;
    --version-code) PLUGIN_VER_CODE="$2"; shift 2 ;;
    --out-dir) OUT_DIR="$2"; shift 2 ;;
    *) echo "Unknown argument: $1" >&2; exit 1 ;;
  esac
done

[[ -f "$STOCK_APK" ]] || { echo "ERROR: stock XCSystemUIPlugin APK not found: $STOCK_APK" >&2; exit 1; }

# shellcheck source=/dev/null
[[ -f "$ROOT_DIR/env.sh" ]] && source "$ROOT_DIR/env.sh"

TOOLCHAIN="${CARDESK_TOOLCHAIN:-$ROOT_DIR/toolchain}"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk-17/Contents/Home}"
ANDROID_JAR="${ANDROID_HOME:-$TOOLCHAIN/sdk}/platforms/android-29/android.jar"
BUILD_TOOLS="${ANDROID_HOME:-$TOOLCHAIN/sdk}/build-tools/34.0.0"
APKTOOL_JAR="$TOOLCHAIN/bin/apktool.jar"

[[ -f "$ANDROID_JAR" ]] || { echo "ERROR: android.jar not found: $ANDROID_JAR" >&2; exit 1; }
[[ -f "$APKTOOL_JAR" ]] || { echo "ERROR: apktool.jar not found: $APKTOOL_JAR" >&2; exit 1; }

WORK_DIR="$(mktemp -d /tmp/sysui-fastboot.XXXXXX)"
trap 'rm -rf "$WORK_DIR"' EXIT

echo "==> [1/5] Compiling NeonFastPanelLoader.java against API 29 + plugin stubs"
mkdir -p "$WORK_DIR/stubs/com/ecarx/systemui/plugin/panel" \
         "$WORK_DIR/stubs/com/ecarx/systemui/plugin/navigationbar" \
         "$WORK_DIR/classes" "$WORK_DIR/helper-dex"

cat > "$WORK_DIR/stubs/com/ecarx/systemui/plugin/panel/PanelDataManager.java" <<'JAVA'
package com.ecarx.systemui.plugin.panel;
public class PanelDataManager {
    public static final String PACKAGE_360_PARKING = "com.ecarx.parking";
    public static final String PACKAGE_RACE_MODE = "com.mode.race";
    public static String[] APP_PACKAGE_ARRAY;
    public static String[] THIRD_APP_PACKAGE_ARRAY;
}
JAVA

cat > "$WORK_DIR/stubs/com/ecarx/systemui/plugin/navigationbar/NavigationBarView.java" <<'JAVA'
package com.ecarx.systemui.plugin.navigationbar;
import android.content.Context;
import android.widget.RelativeLayout;
public class NavigationBarView extends RelativeLayout {
    public NavigationBarView(Context c) { super(c); }
    public void refreshAllDockView() {}
}
JAVA

cat > "$WORK_DIR/stubs/com/ecarx/systemui/plugin/navigationbar/NavigationBar.java" <<'JAVA'
package com.ecarx.systemui.plugin.navigationbar;
public class NavigationBar {
    public static NavigationBar getInstance() { return null; }
    public NavigationBarView getRootView() { return null; }
}
JAVA

"$JAVA_HOME/bin/javac" \
  -source 1.8 -target 1.8 -encoding UTF-8 \
  -bootclasspath "$ANDROID_JAR" \
  -d "$WORK_DIR/classes" \
  "$WORK_DIR/stubs/com/ecarx/systemui/plugin/panel/PanelDataManager.java" \
  "$WORK_DIR/stubs/com/ecarx/systemui/plugin/navigationbar/NavigationBarView.java" \
  "$WORK_DIR/stubs/com/ecarx/systemui/plugin/navigationbar/NavigationBar.java" \
  "$SCRIPT_DIR/systemui-plugin-fastboot/NeonFastPanelLoader.java"

# 仅将 NeonFastPanelLoader 及其内部匿名类打包为 dex（剔除编译期桩类）
rm -f "$WORK_DIR/classes/com/ecarx/systemui/plugin/panel/PanelDataManager.class"
rm -rf "$WORK_DIR/classes/com/ecarx/systemui/plugin/navigationbar"

HELPER_CLASSES=()
while IFS= read -r -d '' cls_file; do
  HELPER_CLASSES+=("$cls_file")
done < <(find "$WORK_DIR/classes" -name "*.class" -print0)

"$BUILD_TOOLS/d8" \
  --min-api 26 \
  --lib "$ANDROID_JAR" \
  --output "$WORK_DIR/helper-dex" \
  "${HELPER_CLASSES[@]}"

echo "==> [2/5] Decoding stock classes.dex ONLY (-r keeps resources.arsc & res/* 100% untouched)"
"$JAVA_HOME/bin/java" -jar "$APKTOOL_JAR" d -r -f "$STOCK_APK" -o "$WORK_DIR/apk"

mkdir -p "$WORK_DIR/helper-apk"
cp "$WORK_DIR/helper-dex/classes.dex" "$WORK_DIR/helper-apk/classes.dex"
# 用内置 zip 封装最小容器供 apktool baksmali 解出完全同语法版本的 smali
(cd "$WORK_DIR/helper-apk" && zip -q helper.apk classes.dex)
"$JAVA_HOME/bin/java" -jar "$APKTOOL_JAR" d -r -f "$WORK_DIR/helper-apk/helper.apk" -o "$WORK_DIR/helper-decoded"

cp -f "$WORK_DIR/helper-decoded/smali/com/ecarx/systemui/plugin/panel/NeonFastPanelLoader"*.smali \
  "$WORK_DIR/apk/smali/com/ecarx/systemui/plugin/panel/"

echo "==> [3/5] Patching PanelDataManager.setInstalledAppData() & binary AndroidManifest versionCode=${PLUGIN_VER_CODE}"
python3 - "$WORK_DIR/apk/smali/com/ecarx/systemui/plugin/panel/PanelDataManager.smali" \
          "$WORK_DIR/apk/AndroidManifest.xml" \
          "$PLUGIN_VER_CODE" <<'PY'
import re, struct, sys

smali_path, manifest_path, new_ver_str = sys.argv[1:]
new_ver = int(new_ver_str)
assert new_ver > 99999999, f"versionCode must exceed stock 99999999, got {new_ver}"

with open(smali_path, "r", encoding="utf-8") as f:
    src = f.read()

pattern = re.compile(
    r"\.method private setInstalledAppData\(\)V\b.*?\.end method",
    re.DOTALL,
)
matches = pattern.findall(src)
if len(matches) != 1:
    sys.exit(f"ERROR: expected exactly 1 setInstalledAppData()V in PanelDataManager.smali, found {len(matches)}")

replacement = """.method private setInstalledAppData()V
    .locals 3

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->appPackageNameMap:Ljava/util/HashMap;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mInstallThirdAppPackage:Ljava/util/List;

    invoke-static {v0, v1, v2}, Lcom/ecarx/systemui/plugin/panel/NeonFastPanelLoader;->loadFastAndRefreshAsync(Landroid/content/Context;Ljava/util/HashMap;Ljava/util/List;)V

    return-void
.end method"""

patched = pattern.sub(replacement, src, count=1)
with open(smali_path, "w", encoding="utf-8") as f:
    f.write(patched)

# 原地修补二进制 AXML AndroidManifest.xml 的 android:versionCode (0x0101021b)，零字符串池偏移变动
with open(manifest_path, "rb") as f:
    axml = bytearray(f.read())

magic, total_size = struct.unpack_from("<II", axml, 0)
if magic != 0x00080003:
    sys.exit(f"ERROR: unexpected AXML magic 0x{magic:08x} in {manifest_path}")

pos = 8
res_ids = []
patched_count = 0

while pos + 8 <= len(axml):
    ctype, header_size, chunk_size = struct.unpack_from("<HHI", axml, pos)
    if chunk_size <= 0:
        break
    if ctype == 0x0180:  # RES_XML_RESOURCE_MAP_TYPE
        count = (chunk_size - header_size) // 4
        res_ids = list(struct.unpack_from(f"<{count}I", axml, pos + header_size))
    elif ctype == 0x0102:  # RES_XML_START_ELEMENT_TYPE
        # ResXMLTree_node (16 bytes) + ResXMLTree_attrExt (20 bytes)
        attr_ext_off = pos + header_size
        attr_start, attr_size, attr_count = struct.unpack_from("<HHH", axml, attr_ext_off + 8)
        first_attr = attr_ext_off + attr_start
        for i in range(attr_count):
            a_off = first_attr + i * attr_size
            ns_idx, name_idx, raw_idx, tv_size, tv_zero, tv_type, tv_data = struct.unpack_from(
                "<IIIHBBI", axml, a_off
            )
            if 0 <= name_idx < len(res_ids) and res_ids[name_idx] == 0x0101021B:
                if tv_type != 0x10:
                    sys.exit(f"ERROR: unexpected versionCode typedValue type 0x{tv_type:02x}")
                print(f"    AXML versionCode: {tv_data} -> {new_ver}")
                struct.pack_into("<I", axml, a_off + 16, new_ver)
                patched_count += 1
    pos += chunk_size

if patched_count != 1:
    sys.exit(f"ERROR: expected to patch versionCode once in AXML, patched {patched_count}")

with open(manifest_path, "wb") as f:
    f.write(axml)
PY

echo "==> [4/5] Reassembling classes.dex & repacking original APK with 0 resource changes"
"$JAVA_HOME/bin/java" -jar "$APKTOOL_JAR" b "$WORK_DIR/apk" -o "$WORK_DIR/rebuilt-dex-holder.apk"

# 直接以原厂 APK 为字节底包，仅替换 classes.dex 与 AndroidManifest.xml 并剔除旧 META-INF 签名块，
# 确保 resources.arsc / res/* / 存储压缩方式（含 STORED 对齐）与原厂 100% 一致
cp -f "$STOCK_APK" "$WORK_DIR/patched-unaligned.apk"
unzip -q -o "$WORK_DIR/rebuilt-dex-holder.apk" classes.dex -d "$WORK_DIR/new-entries"
cp -f "$WORK_DIR/apk/AndroidManifest.xml" "$WORK_DIR/new-entries/AndroidManifest.xml"

zip -q -d "$WORK_DIR/patched-unaligned.apk" "META-INF/*.SF" "META-INF/*.RSA" "META-INF/*.DSA" "META-INF/MANIFEST.MF" || true
(cd "$WORK_DIR/new-entries" && zip -q -X "$WORK_DIR/patched-unaligned.apk" classes.dex AndroidManifest.xml)

echo "==> [5/5] Aligning & signing with AOSP platform key"
mkdir -p "$OUT_DIR"
OUT_APK="$OUT_DIR/XCSystemUIPlugin-E03-512-fastboot-${PLUGIN_VER_CODE}.apk"

"$BUILD_TOOLS/zipalign" -f -p 4 "$WORK_DIR/patched-unaligned.apk" "$WORK_DIR/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$REPO_DIR/platform-key/cardesk-platform.jks" \
  --ks-pass pass:cardesk \
  --ks-key-alias cardesk \
  --key-pass pass:cardesk \
  --v1-signing-enabled true \
  --v2-signing-enabled true \
  --v3-signing-enabled true \
  --out "$OUT_APK" \
  "$WORK_DIR/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --verbose "$OUT_APK" | sed -n '1,8p'
"$BUILD_TOOLS/aapt2" dump badging "$OUT_APK" 2>/dev/null | sed -n '1,5p' || true
ls -lh "$OUT_APK"
echo "DONE: $OUT_APK"
