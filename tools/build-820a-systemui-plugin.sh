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
TARGET_VERSION_CODE="20261215"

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

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Display;
import android.view.MotionEvent;
import android.view.SoundEffectConstants;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 领克 820A 修改版 XCSystemUIPlugin 辅助类：
 * 1. 解除原厂底部 Dock 栏第三方应用白名单限制并加载圆角图标；
 * 2. 原生接管 NavigationBarView 左侧区域为 [Home | 应用抽屉] 双键（像素级对齐原厂 360/空调中轴）；
 * 3. 原生控制 NavigationBarView 背景：桌面在前台时全透明透出壁纸毛玻璃，应用在前台时自动切为日夜磨砂底色，
 *    彻底替代 RRO 与悬浮窗方案，无层级冲突、无重启依赖。
 */
public final class ThirdPartyDockHelper {

    private static final int ICON_PX = 64;
    private static final float ICON_RADIUS = 14f;

    private static final int ID_APP_PANE = 0x7f070025;
    private static final int ID_AC_CENTER = 0x7f07000a;
    private static final int ID_LEFT_LINE = 0x7f070077;
    private static final int ID_RIGHT_LINE = 0x7f0700a1;
    private static final int ID_DOCK_APP_1 = 0x7f07004d;

    private static final String ACTION_DOCK_BG_STATE = "com.cardesk.oemdock.DOCK_BG_STATE";
    private static final String EXTRA_HOME_FOREGROUND = "home_foreground";
    private static final String EXTRA_CARDESK_DOCK_HOME = "cardesk_dock_home";
    private static final String TAG_LEFT_KEYS = "cardesk_dock_left_keys";

    private static final int DAY_ICON_COLOR = 0xE614181F;
    private static final int NIGHT_ICON_COLOR = 0xF2F2F5FA;
    private static final int DAY_APP_BG_COLOR = 0xF0F2F4F8;
    private static final int NIGHT_APP_BG_COLOR = 0xF0141820;

    private static final float WINDOW_LEFT_DESIGN_PX = 14f;
    private static final float WINDOW_WIDTH_DESIGN_PX = 156f;
    private static final float HOME_CENTER_X_DESIGN_PX = 48f;
    private static final float DRAWER_CENTER_X_DESIGN_PX = 130f;
    private static final float SLOT_SPLIT_X_DESIGN_PX = 89f;

    private static final Map<View, DockNavState> sNavStates = new WeakHashMap<View, DockNavState>();

    private ThirdPartyDockHelper() {}

    private static final class DockNavState {
        boolean homeForeground = true;
        boolean isNight = false;
        DockLeftKeysView leftKeys;
        BroadcastReceiver bgReceiver;
        Context receiverCtx;
    }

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
    public static void alignCenterClimateBar(View navBar) {
        if (navBar == null) return;
        try {
            View center = navBar.findViewById(ID_AC_CENTER);
            if (center != null) {
                center.setTranslationY(9.0f);
            }
            View divL = navBar.findViewById(ID_LEFT_LINE);
            if (divL != null) {
                divL.setTranslationY(-8.0f);
            }
            View divR = navBar.findViewById(ID_RIGHT_LINE);
            if (divR != null) {
                divR.setTranslationY(-8.0f);
            }
            View dockApp1 = navBar.findViewById(ID_DOCK_APP_1);
            if (dockApp1 != null) {
                dockApp1.setTranslationY(6.0f);
            }
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onFinishInflate() 末尾钩子：挂载原生 [Home | 抽屉] 双键并设置透明/磨砂背景。 */
    public static void onNavBarInflated(ViewGroup navBar, Context uiCtx) {
        if (navBar == null) return;
        try {
            alignCenterClimateBar(navBar);
            hideStockAppPane(navBar);
            DockNavState state = getOrCreateState(navBar);
            state.isNight = resolveNightMode(uiCtx, navBar.getContext());
            state.homeForeground = isLauncherTopOrUnknown(navBar.getContext());
            ensureLeftKeysView(navBar, state);
            applyNavBarState(navBar, state);
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onUIModeChanged() 末尾钩子：覆盖原厂 navibar_bg / ic_panel_app 刷新。 */
    public static void onNavBarUiModeChanged(ViewGroup navBar, Context uiCtx) {
        if (navBar == null) return;
        try {
            hideStockAppPane(navBar);
            DockNavState state = getOrCreateState(navBar);
            state.isNight = resolveNightMode(uiCtx, navBar.getContext());
            ensureLeftKeysView(navBar, state);
            applyNavBarState(navBar, state);
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onAttachedToWindow() 末尾钩子：注册桌面/应用前台切换广播接收器。 */
    public static void onNavBarAttached(final ViewGroup navBar) {
        if (navBar == null) return;
        try {
            final DockNavState state = getOrCreateState(navBar);
            state.homeForeground = isLauncherTopOrUnknown(navBar.getContext());
            applyNavBarState(navBar, state);
            if (state.bgReceiver == null) {
                Context regCtx = navBar.getContext();
                if (regCtx.getApplicationContext() != null) {
                    regCtx = regCtx.getApplicationContext();
                }
                BroadcastReceiver rx = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        if (intent == null || !ACTION_DOCK_BG_STATE.equals(intent.getAction())) {
                            return;
                        }
                        final boolean homeFg = intent.getBooleanExtra(EXTRA_HOME_FOREGROUND, true);
                        state.homeForeground = homeFg;
                        navBar.post(new Runnable() {
                            @Override
                            public void run() {
                                applyNavBarState(navBar, state);
                            }
                        });
                    }
                };
                IntentFilter filter = new IntentFilter(ACTION_DOCK_BG_STATE);
                regCtx.registerReceiver(rx, filter);
                state.bgReceiver = rx;
                state.receiverCtx = regCtx;
            }
        } catch (Throwable ignored) {
        }
    }

    /** NavigationBarView.onDetachedFromWindow() 末尾钩子：释放广播接收器，避免插件热重载泄漏。 */
    public static void onNavBarDetached(ViewGroup navBar) {
        if (navBar == null) return;
        try {
            DockNavState state;
            synchronized (sNavStates) {
                state = sNavStates.get(navBar);
            }
            if (state != null && state.bgReceiver != null && state.receiverCtx != null) {
                try {
                    state.receiverCtx.unregisterReceiver(state.bgReceiver);
                } catch (Throwable ignored) {
                }
                state.bgReceiver = null;
                state.receiverCtx = null;
            }
        } catch (Throwable ignored) {
        }
    }

    private static DockNavState getOrCreateState(View navBar) {
        synchronized (sNavStates) {
            DockNavState state = sNavStates.get(navBar);
            if (state == null) {
                state = new DockNavState();
                sNavStates.put(navBar, state);
            }
            return state;
        }
    }

    private static void hideStockAppPane(ViewGroup navBar) {
        View appPane = navBar.findViewById(ID_APP_PANE);
        if (appPane != null && appPane.getVisibility() != View.GONE) {
            appPane.setVisibility(View.GONE);
        }
    }

    private static void ensureLeftKeysView(ViewGroup navBar, DockNavState state) {
        View existing = navBar.findViewWithTag(TAG_LEFT_KEYS);
        if (existing instanceof DockLeftKeysView) {
            state.leftKeys = (DockLeftKeysView) existing;
            return;
        }
        Context ctx = navBar.getContext();
        DockLeftKeysView keys = new DockLeftKeysView(ctx, navBar, state);
        keys.setTag(TAG_LEFT_KEYS);
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        float wScale = (screenW > 0) ? Math.max(0.5f, Math.min(2f, screenW / 1920f)) : 1f;
        int leftMargin = Math.round(WINDOW_LEFT_DESIGN_PX * wScale);
        int widthPx = Math.max(120, Math.round(WINDOW_WIDTH_DESIGN_PX * wScale));
        if (navBar instanceof RelativeLayout) {
            RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                    widthPx, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.addRule(RelativeLayout.ALIGN_PARENT_START);
            lp.setMarginStart(leftMargin);
            navBar.addView(keys, lp);
        } else {
            ViewGroup.MarginLayoutParams lp = new ViewGroup.MarginLayoutParams(
                    widthPx, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.setMarginStart(leftMargin);
            navBar.addView(keys, lp);
        }
        state.leftKeys = keys;
    }

    private static void applyNavBarState(ViewGroup navBar, DockNavState state) {
        hideStockAppPane(navBar);
        int bgColor = state.homeForeground
                ? 0x00000000
                : (state.isNight ? NIGHT_APP_BG_COLOR : DAY_APP_BG_COLOR);
        navBar.setBackgroundColor(bgColor);
        if (state.leftKeys != null) {
            state.leftKeys.setNightMode(state.isNight);
        }
    }

    private static boolean resolveNightMode(Context uiCtx, Context fallbackCtx) {
        Context c = (uiCtx != null) ? uiCtx : fallbackCtx;
        if (c != null) {
            try {
                int nightMask = c.getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK;
                if (nightMask == Configuration.UI_MODE_NIGHT_YES) return true;
                if (nightMask == Configuration.UI_MODE_NIGHT_NO) return false;
            } catch (Throwable ignored) {
            }
            try {
                int sec = Settings.Secure.getInt(c.getContentResolver(), "ui_night_mode", -1);
                if (sec == 1) return false;
                if (sec == 2) return true;
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private static boolean isLauncherTopOrUnknown(Context ctx) {
        if (ctx == null) return true;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return true;
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty()) return true;
            ActivityManager.RunningTaskInfo top = tasks.get(0);
            if (top == null || top.topActivity == null) return true;
            String pkg = top.topActivity.getPackageName();
            String cls = top.topActivity.getClassName();
            if ("ecarx.launcher3".equals(pkg)) {
                return cls == null || !cls.endsWith("AppPane");
            }
            return false;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isDockEditing(ViewGroup navBar) {
        if (navBar == null) return false;
        try {
            Field f = navBar.getClass().getDeclaredField("dockIconManager");
            f.setAccessible(true);
            Object mgr = f.get(navBar);
            if (mgr == null) return false;
            Method m = mgr.getClass().getMethod("isEditing");
            Object res = m.invoke(mgr);
            return Boolean.TRUE.equals(res);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void closeHvacSafely(Context ctx) {
        if (ctx == null) return;
        try {
            Class<?> cls = Class.forName("com.ecarx.systemui.plugin.navigationbar.DockFunctionUtils");
            Method getInst = cls.getMethod("getInstance", Context.class);
            Object inst = getInst.invoke(null, ctx);
            if (inst != null) {
                Method close = cls.getMethod("closeHvac", boolean.class);
                close.invoke(inst, Boolean.TRUE);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void dispatchHomeClick(ViewGroup navBar) {
        if (navBar == null || isDockEditing(navBar)) return;
        Context ctx = navBar.getContext();
        try {
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_HOME);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            intent.putExtra(EXTRA_CARDESK_DOCK_HOME, true);
            Bundle opts = null;
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    opts = ActivityOptions.makeBasic()
                            .setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                            .toBundle();
                } catch (Throwable ignored) {
                }
            }
            if (opts != null) {
                ctx.startActivity(intent, opts);
            } else {
                ctx.startActivity(intent);
            }
            closeHvacSafely(ctx);
        } catch (Throwable ignored) {
        }
    }

    private static void dispatchDrawerClick(ViewGroup navBar) {
        if (navBar == null || isDockEditing(navBar)) return;
        try {
            View appPane = navBar.findViewById(ID_APP_PANE);
            if (appPane != null && appPane.performClick()) {
                return;
            }
        } catch (Throwable ignored) {
        }
        Context ctx = navBar.getContext();
        try {
            Intent intent = new Intent();
            intent.setComponent(new ComponentName("ecarx.launcher3", "ecarx.launcher3.AppPane"));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Bundle opts = null;
            if (Build.VERSION.SDK_INT >= 26) {
                try {
                    opts = ActivityOptions.makeBasic()
                            .setLaunchDisplayId(Display.DEFAULT_DISPLAY)
                            .toBundle();
                } catch (Throwable ignored) {
                }
            }
            if (opts != null) {
                ctx.startActivity(intent, opts);
            } else {
                ctx.startActivity(intent);
            }
            closeHvacSafely(ctx);
        } catch (Throwable ignored) {
        }
    }

    /** 原生内嵌于 NavigationBarView 的左侧按键组：[Home 返回桌面 | 应用抽屉]。 */
    private static final class DockLeftKeysView extends View {
        private static final int SLOT_NONE = 0;
        private static final int SLOT_HOME = 1;
        private static final int SLOT_DRAWER = 2;

        private final ViewGroup navBar;
        private final DockNavState state;
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path iconPath = new Path();
        private final RectF rectTmp = new RectF();
        private final Runnable longPressRunnable;
        private boolean nightMode;
        private int pressedSlot = SLOT_NONE;
        private boolean longPressed = false;

        DockLeftKeysView(Context ctx, final ViewGroup navBar, DockNavState state) {
            super(ctx);
            this.navBar = navBar;
            this.state = state;
            this.nightMode = state.isNight;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            setClickable(true);
            setLongClickable(true);
            setContentDescription("\u8fd4\u56de\u684c\u9762\u4e0e\u5e94\u7528\u62bd\u5c49");
            longPressRunnable = new Runnable() {
                @Override
                public void run() {
                    if (pressedSlot != SLOT_NONE) {
                        longPressed = true;
                        pressedSlot = SLOT_NONE;
                        invalidate();
                        try {
                            navBar.performLongClick();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            };
        }

        void setNightMode(boolean night) {
            if (this.nightMode != night) {
                this.nightMode = night;
                invalidate();
            }
        }

        @Override
        protected void onConfigurationChanged(Configuration newConfig) {
            super.onConfigurationChanged(newConfig);
            if (newConfig != null) {
                int mask = newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK;
                if (mask == Configuration.UI_MODE_NIGHT_YES || mask == Configuration.UI_MODE_NIGHT_NO) {
                    boolean night = (mask == Configuration.UI_MODE_NIGHT_YES);
                    state.isNight = night;
                    applyNavBarState(navBar, state);
                }
            }
            invalidate();
        }

        private int hitSlot(float x, float y) {
            float h = getHeight();
            float w = getWidth();
            if (y < 0f || y > h || w <= 0f) return SLOT_NONE;
            float splitX = w * ((SLOT_SPLIT_X_DESIGN_PX - WINDOW_LEFT_DESIGN_PX) / WINDOW_WIDTH_DESIGN_PX);
            if (x >= 0f && x <= splitX) return SLOT_HOME;
            if (x > splitX && x <= w) return SLOT_DRAWER;
            return SLOT_NONE;
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    int slot = hitSlot(event.getX(), event.getY());
                    if (slot == SLOT_NONE) return false;
                    pressedSlot = slot;
                    longPressed = false;
                    invalidate();
                    removeCallbacks(longPressRunnable);
                    postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout());
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (longPressed) return true;
                    int slot = hitSlot(event.getX(), event.getY());
                    if (slot != pressedSlot) {
                        pressedSlot = slot;
                        removeCallbacks(longPressRunnable);
                        invalidate();
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP: {
                    removeCallbacks(longPressRunnable);
                    int active = pressedSlot;
                    boolean wasLong = longPressed;
                    pressedSlot = SLOT_NONE;
                    longPressed = false;
                    invalidate();
                    if (!wasLong && active != SLOT_NONE) {
                        int slot = hitSlot(event.getX(), event.getY());
                        if (slot == active) {
                            playSoundEffect(SoundEffectConstants.CLICK);
                            if (slot == SLOT_HOME) {
                                dispatchHomeClick(navBar);
                            } else if (slot == SLOT_DRAWER) {
                                dispatchDrawerClick(navBar);
                            }
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_CANCEL: {
                    removeCallbacks(longPressRunnable);
                    pressedSlot = SLOT_NONE;
                    longPressed = false;
                    invalidate();
                    return true;
                }
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            int baseColor = nightMode ? NIGHT_ICON_COLOR : DAY_ICON_COLOR;
            float scale = Math.max(0.6f, Math.min(2f, h / 96f));
            float iconSize = 46f * scale;
            strokePaint.setStrokeWidth(3.6f * scale);

            // 实车 112px 底栏中轴 y=64px（h/2+8），模拟器 96px 底栏中轴 y=48px（h/2），136px 为 68px（h/2）
            float cy = (h > 100f && h < 124f) ? (h * 0.5f + 8f) : (h * 0.5f);
            float homeCx = w * ((HOME_CENTER_X_DESIGN_PX - WINDOW_LEFT_DESIGN_PX) / WINDOW_WIDTH_DESIGN_PX);
            float drawerCx = w * ((DRAWER_CENTER_X_DESIGN_PX - WINDOW_LEFT_DESIGN_PX) / WINDOW_WIDTH_DESIGN_PX);

            drawHomeIcon(canvas, homeCx, cy, iconSize, scale, baseColor, pressedSlot == SLOT_HOME);
            drawDrawerIcon(canvas, drawerCx, cy, iconSize, scale, baseColor, pressedSlot == SLOT_DRAWER);
        }

        private void applyPaintColor(int baseColor, boolean pressed) {
            float alphaMul = pressed ? 0.52f : 1f;
            int baseAlpha = (baseColor >>> 24) & 0xFF;
            int finalAlpha = Math.max(0, Math.min(255, Math.round(baseAlpha * alphaMul)));
            strokePaint.setColor((finalAlpha << 24) | (baseColor & 0x00FFFFFF));
        }

        private void drawHomeIcon(
                Canvas canvas, float cx, float cy, float iconSize, float scale, int baseColor, boolean pressed) {
            applyPaintColor(baseColor, pressed);
            float half = iconSize * 0.5f;

            canvas.save();
            if (pressed) canvas.scale(0.92f, 0.92f, cx, cy);

            float topY = cy - half + 1.5f * scale;
            float roofEaveY = cy - half * 0.08f;
            float botY = cy + half - 1.5f * scale;
            float leftX = cx - half + 2.5f * scale;
            float rightX = cx + half - 2.5f * scale;
            float wallLeftX = cx - half * 0.72f;
            float wallRightX = cx + half * 0.72f;
            float doorHalfW = half * 0.28f;
            float doorTopY = cy + half * 0.24f;

            iconPath.reset();
            iconPath.moveTo(leftX, roofEaveY);
            iconPath.lineTo(cx, topY);
            iconPath.lineTo(rightX, roofEaveY);
            iconPath.moveTo(wallLeftX, roofEaveY - 1.5f * scale);
            iconPath.lineTo(wallLeftX, botY);
            iconPath.lineTo(cx - doorHalfW, botY);
            iconPath.lineTo(cx - doorHalfW, doorTopY);
            iconPath.lineTo(cx + doorHalfW, doorTopY);
            iconPath.lineTo(cx + doorHalfW, botY);
            iconPath.lineTo(wallRightX, botY);
            iconPath.lineTo(wallRightX, roofEaveY - 1.5f * scale);

            canvas.drawPath(iconPath, strokePaint);
            canvas.restore();
        }

        private void drawDrawerIcon(
                Canvas canvas, float cx, float cy, float iconSize, float scale, int baseColor, boolean pressed) {
            applyPaintColor(baseColor, pressed);
            float half = iconSize * 0.5f;
            float gap = 6.5f * scale;
            float cell = (iconSize - gap) * 0.5f - 1.2f * scale;
            float corner = 3.5f * scale;

            canvas.save();
            if (pressed) canvas.scale(0.92f, 0.92f, cx, cy);

            float left0 = cx - half + 1.2f * scale;
            float top0 = cy - half + 1.2f * scale;
            float left1 = cx + gap * 0.5f;
            float top1 = cy + gap * 0.5f;

            rectTmp.set(left0, top0, left0 + cell, top0 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            rectTmp.set(left1, top0, left1 + cell, top0 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            rectTmp.set(left0, top1, left0 + cell, top1 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);
            rectTmp.set(left1, top1, left1 + cell, top1 + cell);
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint);

            canvas.restore();
        }
    }
}
JAVAEOF

javac -source 8 -target 8 -cp "$ANDROID_JAR" -d "$WORK/classes" \
  "$WORK/java/com/ecarx/systemui/plugin/panel/ThirdPartyDockHelper.java"
CLASS_FILES=()
while IFS= read -r f; do
  CLASS_FILES+=("$f")
done < <(find "$WORK/classes" -name '*.class' | sort)
"$BUILD_TOOLS/d8" --min-api 28 --lib "$ANDROID_JAR" --output "$WORK/dex" "${CLASS_FILES[@]}"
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

# 4) NavigationBarView.smali: 挂载原生 [Home | 抽屉] 双键、透明/磨砂底色与日夜同步钩子
nbv_path = os.path.join(dec, "smali", "com", "ecarx", "systemui", "plugin", "navigationbar", "NavigationBarView.smali")
nbv = open(nbv_path, "r", encoding="utf-8").read()
import re as _re

def hook_method_tail(src, sig_regex, inject_smali, label):
    m = _re.search(rf"({sig_regex}[\s\S]*?)(\n\s+return-void\n\.end method)", src)
    assert m, f"{label} not found in NavigationBarView.smali"
    return src[:m.start(2)] + "\n" + inject_smali + src[m.start(2):]

nbv = hook_method_tail(
    nbv,
    r"\.method protected onFinishInflate\(\)V",
    "    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;->mContext:Landroid/content/Context;\n\n"
    "    invoke-static {p0, v0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarInflated(Landroid/view/ViewGroup;Landroid/content/Context;)V",
    "onFinishInflate",
)
nbv = hook_method_tail(
    nbv,
    r"\.method private onUIModeChanged\(\)V",
    "    iget-object v0, p0, Lcom/ecarx/systemui/plugin/navigationbar/NavigationBarView;->mContext:Landroid/content/Context;\n\n"
    "    invoke-static {p0, v0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarUiModeChanged(Landroid/view/ViewGroup;Landroid/content/Context;)V",
    "onUIModeChanged",
)
nbv = hook_method_tail(
    nbv,
    r"\.method protected onAttachedToWindow\(\)V",
    "    invoke-static {p0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarAttached(Landroid/view/ViewGroup;)V",
    "onAttachedToWindow",
)
nbv = hook_method_tail(
    nbv,
    r"\.method protected onDetachedFromWindow\(\)V",
    "    invoke-static {p0}, Lcom/ecarx/systemui/plugin/panel/ThirdPartyDockHelper;->onNavBarDetached(Landroid/view/ViewGroup;)V",
    "onDetachedFromWindow",
)
open(nbv_path, "w", encoding="utf-8").write(nbv)
print("  [patch] NavigationBarView.smali OK (onFinishInflate + onUIModeChanged + onAttached + onDetached)")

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
