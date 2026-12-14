#!/usr/bin/env bash
set -euo pipefail

# 构建领克 820A 修改版 XCSystemUIPlugin.apk：
# 解除原厂底部 Dock 栏快捷应用编辑面板的 10 个合作第三方白名单限制，
# 允许添加车机上已安装的任意可启动第三方应用（QQ 音乐、高德、汽水音乐等），
# 并自动加载应用真实图标（圆角裁剪适配底栏与编辑面板）。

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PROJ_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
ROOT_DIR="$(cd "$PROJ_DIR/.." && pwd)"
TOOLCHAIN="$ROOT_DIR/toolchain"
export JAVA_HOME="${JAVA_HOME:-$TOOLCHAIN/jdk-17.0.20.1+1/Contents/Home}"
export PATH="$JAVA_HOME/bin:$PATH"
BUILD_TOOLS="$TOOLCHAIN/sdk/build-tools/34.0.0"
ANDROID_JAR="$TOOLCHAIN/sdk/platforms/android-29/android.jar"
PLATFORM_KEY="$ROOT_DIR/cardesk/platform-key/platform.pk8"
PLATFORM_CERT="$ROOT_DIR/cardesk/platform-key/platform.x509.pem"

BASE_APK="$PROJ_DIR/oem-base/XCSystemUIPlugin-820a.apk"
OUT_APK="$PROJ_DIR/dist/XCSystemUIPlugin-820A-thirdparty-dock.apk"
TARGET_VERSION_CODE="20261214"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --base) BASE_APK="$2"; shift 2 ;;
    --out)  OUT_APK="$2"; shift 2 ;;
    --version-code) TARGET_VERSION_CODE="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 2 ;;
  esac
done

[[ -f "$BASE_APK" ]] || { echo "ERROR: base APK not found: $BASE_APK" >&2; exit 1; }
[[ -f "$ANDROID_JAR" ]] || { echo "ERROR: android.jar not found: $ANDROID_JAR" >&2; exit 1; }
[[ -f "$PLATFORM_KEY" ]] || { echo "ERROR: platform key not found: $PLATFORM_KEY" >&2; exit 1; }

WORK="$(mktemp -d /tmp/xc-plugin-820a.XXXXXX)"
trap 'rm -rf "$WORK"' EXIT

echo "==> [1/5] Compiling ThirdPartyDockHelper -> classes2.dex..."
mkdir -p "$WORK/java/com/ecarx/systemui/plugin/panel" "$WORK/classes" "$WORK/dex"
cat > "$WORK/java/com/ecarx/systemui/plugin/panel/ThirdPartyDockHelper.java" <<'JAVAEOF'
package com.ecarx.systemui.plugin.panel;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 解除 820A 原厂 XCSystemUIPlugin 底部 Dock 栏第三方应用白名单限制的辅助类。
 */
public final class ThirdPartyDockHelper {

    private static final int ICON_PX = 64;
    private static final float ICON_RADIUS = 14f;

    private ThirdPartyDockHelper() {}

    private static boolean isExcluded(String pkg, String[] defaultApps) {
        if (TextUtils.isEmpty(pkg)) return true;
        if ("ecarx.launcher3".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.ecarx.systemui.plugin".equals(pkg)) {
            return true;
        }
        if (defaultApps != null) {
            for (String d : defaultApps) {
                if (pkg.equals(d)) return true;
            }
        }
        return false;
    }

    /**
     * 将本机全部可启动的第三方应用（ACTION_MAIN + CATEGORY_LAUNCHER）补入
     * PanelDataManager 的 mInstallThirdAppPackage 与 appPackageNameMap。
     */
    public static void populateThirdPartyApps(
            Context ctx,
            List<String> installedThirdApps,
            HashMap<String, String> appNames,
            String[] defaultApps) {
        if (ctx == null || installedThirdApps == null) return;
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent query = new Intent(Intent.ACTION_MAIN);
            query.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(query, 0);
            if (list == null) return;
            Set<String> seen = new HashSet<String>(installedThirdApps);
            for (ResolveInfo ri : list) {
                if (ri == null || ri.activityInfo == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (isExcluded(pkg, defaultApps) || seen.contains(pkg)) continue;
                seen.add(pkg);
                installedThirdApps.add(pkg);
                if (appNames != null && !appNames.containsKey(pkg)) {
                    CharSequence label = ri.loadLabel(pm);
                    appNames.put(pkg, label != null ? label.toString() : pkg);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 任意非默认/非系统桌面的可启动包均视为支持的第三方应用（供 AppReceiver 实时刷新）。 */
    public static boolean isSupportedThirdApp(Context ctx, String pkg, String[] defaultApps) {
        return !isExcluded(pkg, defaultApps);
    }

    /**
     * 加载 Dock / 编辑面板图标：
     * - 原厂内置资源（iconId > 0）沿用原厂矢量/位图，视觉零变化；
     * - 任意第三方应用（iconId <= 0）动态读取 PackageManager 应用图标并做圆角裁剪。
     */
    public static Drawable loadIconDrawable(Context ctx, int iconId, String pkg) {
        if (ctx == null) return null;
        if (iconId > 0) {
            try {
                return ctx.getDrawable(iconId);
            } catch (Throwable ignored) {
            }
        }
        if (TextUtils.isEmpty(pkg)) return null;
        try {
            PackageManager pm = ctx.getPackageManager();
            Drawable raw = pm.getApplicationIcon(pkg);
            if (raw == null) return null;
            Bitmap out = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(out);
            Path clip = new Path();
            clip.addRoundRect(new RectF(0f, 0f, ICON_PX, ICON_PX), ICON_RADIUS, ICON_RADIUS, Path.Direction.CW);
            c.clipPath(clip);
            raw.setBounds(0, 0, ICON_PX, ICON_PX);
            raw.draw(c);
            return new BitmapDrawable(ctx.getResources(), out);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 仅在模拟器环境返回 true，用于在 820A AVD 上强制显示底栏 360 图标，不影响实车原厂硬件配置判定。 */
    public static boolean isEmulator() {
        try {
            String hw = android.os.Build.HARDWARE;
            if (hw != null && (hw.contains("ranchu") || hw.contains("goldfish"))) {
                return true;
            }
            String fp = android.os.Build.FINGERPRINT;
            if (fp != null && (fp.contains("generic") || fp.contains("emulator"))) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /**
     * 对齐 112px 底栏中的空调中区（温度/风量）与两侧分割线，使其与座椅/内外循环/吹风等 DockIconView
     * 处于同一条水平中轴线（cy=1032px），消除原厂 136px 布局在 112px 底栏里上下错位的问题。
     */
    public static void alignCenterClimateBar(android.view.View navBar) {
        if (navBar == null) return;
        try {
            android.view.View center = navBar.findViewById(0x7f07000a); // id/ac_container_center
            if (center != null) {
                center.setTranslationY(9.0f);
            }
            android.view.View divL = navBar.findViewById(0x7f070077);
            if (divL != null) {
                divL.setTranslationY(-8.0f);
            }
            android.view.View divR = navBar.findViewById(0x7f0700a1);
            if (divR != null) {
                divR.setTranslationY(-8.0f);
            }
            android.view.View dockApp1 = navBar.findViewById(0x7f07004d); // id/dock_app_1 (360)
            if (dockApp1 != null) {
                dockApp1.setTranslationY(6.0f);
            }
        } catch (Throwable ignored) {
        }
    }
}
JAVAEOF

javac -source 8 -target 8 -cp "$ANDROID_JAR" -d "$WORK/classes" \
  "$WORK/java/com/ecarx/systemui/plugin/panel/ThirdPartyDockHelper.java"
"$BUILD_TOOLS/d8" --min-api 28 --lib "$ANDROID_JAR" --output "$WORK/dex" \
  "$WORK/classes/com/ecarx/systemui/plugin/panel/ThirdPartyDockHelper.class"
[[ -f "$WORK/dex/classes.dex" ]] || { echo "ERROR: d8 failed" >&2; exit 1; }

echo "==> [2/5] Decoding stock XCSystemUIPlugin.apk (smali only, preserving OEM resources)..."
apktool d -r -f "$BASE_APK" -o "$WORK/dec" >/dev/null

echo "==> [3/5] Patching PanelDataManager, PanelItemHolder, DockIconView..."
python3 - "$WORK/dec" <<'PYEOF'
import os, re, sys

dec = sys.argv[1]

# 1) PanelDataManager.smali
pdm_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/panel/PanelDataManager.smali")
pdm = open(pdm_path, "r", encoding="utf-8").read()

# 1a) setInstalledAppData(): 在 :cond_4 日志打印前追加扫描全部第三方应用
anchor_cond4 = """    .line 203
    :cond_4
    sget-object v0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->TAG:Ljava/lang/String;"""
assert anchor_cond4 in pdm, "Anchor :cond_4 not found in PanelDataManager.smali"
inject_cond4 = """    .line 203
    :cond_4
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mInstallThirdAppPackage:Ljava/util/List;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->appPackageNameMap:Ljava/util/HashMap;

    sget-object v3, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->APP_PACKAGE_ARRAY:[Ljava/lang/String;

    invoke-static {v0, v1, v2, v3}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->populateThirdPartyApps(Landroid/content/Context;Ljava/util/List;Ljava/util/HashMap;[Ljava/lang/String;)V

    sget-object v0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->TAG:Ljava/lang/String;"""
pdm = pdm.replace(anchor_cond4, inject_cond4, 1)

# 1b) 修复原厂 isInstalledThirdApp 里 v0.equals(v0) 的 bug -> v0.equals(p1)
buggy_equals = "    invoke-virtual {v0, v0}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z"
assert buggy_equals in pdm, "Anchor buggy equals not found in PanelDataManager.smali"
pdm = pdm.replace(buggy_equals, "    invoke-virtual {v0, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z", 1)

# 1c) isSupportThirdApp(String): 放开任意第三方应用
m_support = re.search(
    r"\.method public isSupportThirdApp\(Ljava/lang/String;\)Z.*?\.end method",
    pdm,
    flags=re.S,
)
assert m_support, "isSupportThirdApp method not found in PanelDataManager.smali"
new_support = """.method public isSupportThirdApp(Ljava/lang/String;)Z
    .locals 2

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->mContext:Landroid/content/Context;

    sget-object v1, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->APP_PACKAGE_ARRAY:[Ljava/lang/String;

    invoke-static {v0, p1, v1}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isSupportedThirdApp(Landroid/content/Context;Ljava/lang/String;[Ljava/lang/String;)Z

    move-result v0

    return v0
.end method"""
pdm = pdm[:m_support.start()] + new_support + pdm[m_support.end():]

# 1d) isAvmSupport(): 模拟器环境强制返回 true 以便在 820A AVD 调试底栏 360 图标，实车保持原厂 AdaptAPI 判定
m_avm = re.search(
    r"\.method public isAvmSupport\(\)Z.*?\.end method",
    pdm,
    flags=re.S,
)
assert m_avm, "isAvmSupport method not found in PanelDataManager.smali"
new_avm = """.method public isAvmSupport()Z
    .locals 1

    invoke-static {}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z

    move-result v0

    if-eqz v0, :cond_real_avm

    const/4 v0, 0x1

    return v0

    :cond_real_avm
    iget-boolean v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->isAvmSupport:Z

    return v0
.end method"""
pdm = pdm[:m_avm.start()] + new_avm + pdm[m_avm.end():]

open(pdm_path, "w", encoding="utf-8").write(pdm)
print("  [patch] PanelDataManager.smali OK")

# 2) PanelItemHolder.smali: iconId <= 0 时动态加载第三方图标
pih_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/panel/PanelItemHolder.smali")
pih = open(pih_path, "r", encoding="utf-8").read()
anchor_pih = """    .line 49
    :goto_1
    invoke-virtual {p1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v0

    if-gtz v0, :cond_2

    .line 50
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelItemHolder;->mImgIcon:Landroid/widget/ImageView;

    const/4 v1, 0x0

    invoke-virtual {v0, v1}, Landroid/widget/ImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert anchor_pih in pih, "Anchor not found in PanelItemHolder.smali"
pih_fixed = """    .line 49
    :goto_1
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/panel/PanelItemHolder;->mImgIcon:Landroid/widget/ImageView;

    invoke-static {}, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->getInstance()Lcom/ecarx/systemui/plugin/panel/PanelDataManager;

    move-result-object v1

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/panel/PanelDataManager;->getContext()Landroid/content/Context;

    move-result-object v1

    invoke-virtual {p1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v2

    invoke-virtual {p1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getFunction()Ljava/lang/String;

    move-result-object v5

    invoke-static {v1, v2, v5}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->loadIconDrawable(Landroid/content/Context;ILjava/lang/String;)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/widget/ImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
# 先把 bind 方法的 .locals 5 改成 .locals 6
assert ".locals 5" in pih, ".locals 5 not found in PanelItemHolder.smali"
pih = pih.replace(".locals 5", ".locals 6", 1)
pih = pih.replace(anchor_pih, pih_fixed, 1)
open(pih_path, "w", encoding="utf-8").write(pih)
print("  [patch] PanelItemHolder.smali OK")

# 3) DockIconView.smali: drawEditStatus & drawNormalStatus 均通过 ThirdPartyDockHelper.loadIconDrawable 加载
div_path = os.path.join(dec, "smali/com/ecarx/systemui/plugin/navigationbar/DockIconView.smali")
div = open(div_path, "r", encoding="utf-8").read()

# 3a) drawEditStatus() (.locals 5, v0/v1/v2 free at line 351, v3=0, v4=8)
anchor_div_edit = """    .line 214
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v2

    invoke-virtual {v1, v2}, Landroid/content/Context;->getDrawable(I)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert anchor_div_edit in div, "Anchor drawEditStatus not found in DockIconView.smali"
replace_div_edit = """    .line 214
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v1

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getFunction()Ljava/lang/String;

    move-result-object v2

    invoke-static {v0, v1, v2}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->loadIconDrawable(Landroid/content/Context;ILjava/lang/String;)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
div = div.replace(anchor_div_edit, replace_div_edit, 1)

# 3b) drawNormalStatus(): 无论 iconId > 0 还是 <= 0，统一走 ThirdPartyDockHelper.loadIconDrawable
anchor_div_norm = """    .line 233
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v0}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v0

    if-lez v0, :cond_1

    .line 234
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v2

    invoke-virtual {v1, v2}, Landroid/content/Context;->getDrawable(I)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
assert anchor_div_norm in div, "Anchor drawNormalStatus not found in DockIconView.smali"
replace_div_norm = """    .line 233
    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v1}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getIconId()I

    move-result v1

    iget-object v2, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->panelIconData:Lcom/ecarx/systemui/plugin/panel/PanelIconData;

    invoke-virtual {v2}, Lcom/ecarx/systemui/plugin/panel/PanelIconData;->getFunction()Ljava/lang/String;

    move-result-object v2

    invoke-static {v0, v1, v2}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->loadIconDrawable(Landroid/content/Context;ILjava/lang/String;)Landroid/graphics/drawable/Drawable;

    move-result-object v1

    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/DockIconView;->mImgIcon:Landroid/support/v7/widget/AppCompatImageView;

    invoke-virtual {v0, v1}, Landroid/support/v7/widget/AppCompatImageView;->setImageDrawable(Landroid/graphics/drawable/Drawable;)V"""
div = div.replace(anchor_div_norm, replace_div_norm, 1)

open(div_path, "w", encoding="utf-8").write(div)
print("  [patch] DockIconView.smali OK")

# 4) NavigationBarView.smali: onFinishInflate 末尾对齐中间空调区与分割线垂直中轴
nbv_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "navigationbar", "NavigationBarView.smali")
nbv = open(nbv_path, "r", encoding="utf-8").read()
import re as _re
m_nbv = _re.search(r"(\.method protected onFinishInflate\(\)V[\s\S]*?)(\n\s+return-void\n\.end method)", nbv)
assert m_nbv, "onFinishInflate not found in NavigationBarView.smali"
nbv = nbv[:m_nbv.start(2)] + "\n    invoke-static {p0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->alignCenterClimateBar(Landroid/view/View;)V" + nbv[m_nbv.start(2):]
open(nbv_path, "w", encoding="utf-8").write(nbv)
print("  [patch] NavigationBarView.smali OK")

# 5) HvacController.smali: 模拟器环境强制返回支持主副驾座椅加热/通风与全部空调项，实车保持原厂 AdaptAPI 硬件判定
hc_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "manager", "HvacController.smali")
hc = open(hc_path, "r", encoding="utf-8").read()
emu_support_methods = [
    "getAVMSupport",
    "isSupportDriverSeatHeating",
    "isSupportDriverSeatVentilation",
    "isSupportPassengerSeatHeating",
    "isSupportPassengerSeatVentilation",
    "isSupportAc",
    "isSupportAuto",
    "isSupportBlowingMode",
    "isSupportCirculation",
    "isSupportDriverTemp",
    "isSupportPassengerTemp",
    "isSupportDual",
    "isSupportEco",
    "isSupportFan",
    "isSupportFrontDefrost",
    "isSupportFrontDefrostMax",
    "isSupportMaxAc",
    "isSupportPower",
    "isSupportRearDefrost",
]
patched_hc = 0
for mname in emu_support_methods:
    pat = _re.compile(rf"(\.method public {mname}\(\)Z\s+\.locals \d+\s*\n)")
    m_hc = pat.search(hc)
    if not m_hc:
        continue
    inject = (
        f"    invoke-static {{}}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z\n\n"
        f"    move-result v0\n\n"
        f"    if-eqz v0, :cond_emu_skip_{mname}\n\n"
        f"    const/4 v0, 0x1\n\n"
        f"    return v0\n\n"
        f"    :cond_emu_skip_{mname}\n"
    )
    hc = hc[:m_hc.end(1)] + inject + hc[m_hc.end(1):]
    patched_hc += 1
assert patched_hc >= 10, f"Too few HvacController methods patched: {patched_hc}"

# 5b) HvacController.smali: 模拟器环境将座椅加热/通风状态返回 FunctionStatus.active
emu_status_methods = [
    "getDriverSeatHeatStatus",
    "getDriverSeatVentilationStatus",
    "getPassengerSeatHeatStatus",
    "getPassengerSeatVentilationStatus",
]
patched_status = 0
for mname in emu_status_methods:
    pat = _re.compile(rf"(\.method public {mname}\(\)Lcom/ecarx/xui/adaptapi/FunctionStatus;\s+\.locals \d+\s*\n)")
    m_st = pat.search(hc)
    if not m_st:
        continue
    inject = (
        f"    invoke-static {{}}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z\n\n"
        f"    move-result v0\n\n"
        f"    if-eqz v0, :cond_emu_st_{mname}\n\n"
        f"    sget-object v0, Lcom/ecarx/xui/adaptapi/FunctionStatus;->active:Lcom/ecarx/xui/adaptapi/FunctionStatus;\n\n"
        f"    return-object v0\n\n"
        f"    :cond_emu_st_{mname}\n"
    )
    hc = hc[:m_st.end(1)] + inject + hc[m_st.end(1):]
    patched_status += 1
assert patched_status == 4, f"Expected 4 seat status methods, patched {patched_status}"
open(hc_path, "w", encoding="utf-8").write(hc)
print(f"  [patch] HvacController.smali OK ({patched_hc} bool + {patched_status} status emulator-gated)")

# 6) SharedPreferencesManager.smali: 模拟器环境放行 isDriverSeatSupport / isPassengerSeatSupport
spm_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "panel", "SharedPreferencesManager.smali")
spm = open(spm_path, "r", encoding="utf-8").read()
patched_spm = 0
for mname in ("isDriverSeatSupport", "isPassengerSeatSupport"):
    pat = _re.compile(rf"(\.method public {mname}\(Landroid/content/Context;\)Z\s+\.locals \d+\s*\n)")
    m_sp = pat.search(spm)
    if not m_sp:
        continue
    inject = (
        f"    invoke-static {{}}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->isEmulator()Z\n\n"
        f"    move-result v0\n\n"
        f"    if-eqz v0, :cond_emu_sp_{mname}\n\n"
        f"    const/4 v0, 0x1\n\n"
        f"    return v0\n\n"
        f"    :cond_emu_sp_{mname}\n"
    )
    spm = spm[:m_sp.end(1)] + inject + spm[m_sp.end(1):]
    patched_spm += 1
assert patched_spm == 2, f"Expected 2 SharedPreferencesManager seat methods, patched {patched_spm}"
open(spm_path, "w", encoding="utf-8").write(spm)
print(f"  [patch] SharedPreferencesManager.smali OK ({patched_spm} emulator-gated)")
PYEOF

echo "==> [4/5] Patching manifest versionCode=$TARGET_VERSION_CODE, rebuilding APK and injecting classes2.dex..."
python3 - "$WORK/dec/AndroidManifest.xml" "$TARGET_VERSION_CODE" <<'PYEOF'
import struct, sys

manifest_path = sys.argv[1]
new_vc = int(sys.argv[2])
data = bytearray(open(manifest_path, "rb").read())

# Android binary XML (AXML) parser: locate resource-id 0x0101021b (android:versionCode)
# in RES_XML_RESOURCE_MAP_TYPE (0x0180), then patch its int32 attribute value in <manifest>.
pos = 8
res_ids = []
patched = 0
while pos + 8 <= len(data):
    ctype, hsize, csize = struct.unpack_from("<HHI", data, pos)
    if csize <= 0 or pos + csize > len(data):
        break
    if ctype == 0x0180:  # RES_XML_RESOURCE_MAP_TYPE
        cnt = (csize - hsize) // 4
        res_ids = list(struct.unpack_from(f"<{cnt}I", data, pos + hsize))
    elif ctype == 0x0102:  # RES_XML_START_ELEMENT_TYPE
        attr_start, attr_size, attr_count = struct.unpack_from("<HHH", data, pos + hsize + 8)
        attr_base = pos + hsize + attr_start
        for i in range(attr_count):
            off = attr_base + i * attr_size
            name_idx = struct.unpack_from("<I", data, off + 4)[0]
            val_type = data[off + 15]
            if name_idx < len(res_ids) and res_ids[name_idx] == 0x0101021B and val_type in (0x10, 0x11):
                old_vc = struct.unpack_from("<i", data, off + 16)[0]
                struct.pack_into("<i", data, off + 16, new_vc)
                patched += 1
                print(f"  [manifest] android:versionCode {old_vc} -> {new_vc}")
                break
        if patched:
            break
    pos += csize

assert patched == 1, f"Failed to patch android:versionCode in binary AndroidManifest.xml (patched={patched})"
open(manifest_path, "wb").write(data)
PYEOF

apktool b "$WORK/dec" -o "$WORK/unsigned.apk" >/dev/null
python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" <<'PYEOF'
import sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a", compression=zipfile.ZIP_STORED) as zf:
    zf.write(dex, "classes2.dex")
print("  [dex] injected classes2.dex")
PYEOF

echo "==> [5/5] Zipaligning and signing with AOSP platform key..."
mkdir -p "$(dirname "$OUT_APK")"
"$BUILD_TOOLS/zipalign" -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
  --key "$PLATFORM_KEY" \
  --cert "$PLATFORM_CERT" \
  --out "$OUT_APK" \
  "$WORK/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_APK" | grep -E "Signer #1 certificate (DN|SHA-1)"
BADGING="$("$BUILD_TOOLS/aapt2" dump badging "$OUT_APK" | awk 'NR==1{print}')"
echo "  [badging] $BADGING"
echo "$BADGING" | grep -q "versionCode='$TARGET_VERSION_CODE'" || { echo "ERROR: versionCode verification failed!" >&2; exit 1; }
ls -lh "$OUT_APK"
echo "DONE: $OUT_APK"
