package com.ecarx.systemui.plugin.panel;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.Log;
import com.ecarx.systemui.plugin.navigationbar.NavigationBar;
import com.ecarx.systemui.plugin.navigationbar.NavigationBarView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * E03 底部空调 Dock（XCSystemUIPlugin）冷启动秒出加速加载器：
 *
 * 原厂 PanelDataManager.setInstalledAppData() 在 CarSystemUI 主线程调用
 * getInstalledApplications(0) 遍历全车 ~175 个 APK 并逐个执行 loadLabel(pm)，
 * 冷启动 eMMC IO 高峰期阻塞主线程约 8,053ms（Skipped 483 frames），导致底栏晚出约 4 秒。
 *
 * 优化策略：
 * 1. 主线程首帧（< 3ms）：直读本地 SharedPreferences 缓存（仅覆盖底栏实际消费的 15+9=24 个白名单包），
 *    零跨 APK 资源解压，确保空调底栏与桌面同步秒出；
 * 2. 后台窄域刷新：在低优先级后台线程仅校验该 24 个候选包的安装状态与当前语言标签，
 *    完成后切回主线程无锁原子更新 HashMap/List 并持久化；若已装三方快捷应用列表有变化则无感刷新底栏。
 */
public final class NeonFastPanelLoader {

    private static final String TAG = "NeonFastDock";
    private static final String PREFS_NAME = "neon_panel_cache_v1";
    private static final String KEY_LOCALE = "locale";
    private static final String KEY_THIRD_CSV = "third_csv";
    private static final String KEY_LABEL_PREFIX = "lbl_";

    // 与原厂 PanelDataManager 保持 100% 一致的内置特殊文案资源 ID（resources.arsc 原字节未动）
    private static final int RES_STR_PARKING = 0x7f0a002e;
    private static final int RES_STR_RACE_MODE = 0x7f0a0030;

    private static final AtomicInteger GENERATION = new AtomicInteger(0);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private NeonFastPanelLoader() {}

    public static void loadFastAndRefreshAsync(
            final Context context,
            final HashMap<String, String> appPackageNameMap,
            final List<String> installThirdAppList) {
        if (context == null || appPackageNameMap == null || installThirdAppList == null) {
            return;
        }
        final long t0 = SystemClock.uptimeMillis();
        final int gen = GENERATION.incrementAndGet();
        final String curLocale = currentLocaleTag();

        // 1. 先填充本插件内置固定名称（零跨包 IO）
        final String parkingLabel = safeGetString(context, RES_STR_PARKING, "360全景影像");
        final String raceLabel = safeGetString(context, RES_STR_RACE_MODE, "赛道模式");
        appPackageNameMap.put(PanelDataManager.PACKAGE_360_PARKING, parkingLabel);
        appPackageNameMap.put(PanelDataManager.PACKAGE_RACE_MODE, raceLabel);

        // 2. 主线程秒读持久化缓存（若首次运行尚无缓存，则填内置中文兜底名 + 轻量探测 9 个三方包存在性，不调 loadLabel）
        SharedPreferences sp = null;
        try {
            sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            Log.w(TAG, "SharedPreferences unavailable during early boot, using fallback", t);
        }

        final String[] defaultPkgs = PanelDataManager.APP_PACKAGE_ARRAY;
        final String[] thirdPkgs = PanelDataManager.THIRD_APP_PACKAGE_ARRAY;

        if (sp != null) {
            fillLabelsFromCache(sp, defaultPkgs, appPackageNameMap, parkingLabel, raceLabel);
            fillLabelsFromCache(sp, thirdPkgs, appPackageNameMap, parkingLabel, raceLabel);
        } else {
            fillFallbackLabels(defaultPkgs, appPackageNameMap, parkingLabel, raceLabel);
            fillFallbackLabels(thirdPkgs, appPackageNameMap, parkingLabel, raceLabel);
        }

        installThirdAppList.clear();
        final String cachedThirdCsv = (sp != null) ? sp.getString(KEY_THIRD_CSV, null) : null;
        if (cachedThirdCsv != null) {
            if (!cachedThirdCsv.isEmpty()) {
                final String[] parts = cachedThirdCsv.split(",");
                for (int i = 0; i < parts.length; i++) {
                    final String item = parts[i].trim();
                    if (!item.isEmpty() && !installThirdAppList.contains(item)) {
                        installThirdAppList.add(item);
                    }
                }
            }
        } else {
            // 首次无缓存：仅查 PMS 内存包表判断 9 个候选三方包是否已安装（不打开 APK / 不读 resources.arsc，< 3ms）
            final PackageManager pm = context.getPackageManager();
            if (pm != null && thirdPkgs != null) {
                for (int i = 0; i < thirdPkgs.length; i++) {
                    final String pkg = thirdPkgs[i];
                    if (isPackagePresentFast(pm, pkg)) {
                        installThirdAppList.add(pkg);
                    }
                }
            }
        }

        final long fastCostMs = SystemClock.uptimeMillis() - t0;
        Log.i(TAG, "fast dock data ready in " + fastCostMs + "ms (third=" + installThirdAppList.size() + ")");

        // 3. 后台低优线程窄域校验 24 个白名单包的真实标签与安装态
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final String cachedLocale = (sp != null) ? sp.getString(KEY_LOCALE, "") : "";
        final Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                refreshWhitelistInBackground(
                        appCtx,
                        gen,
                        curLocale,
                        cachedLocale,
                        parkingLabel,
                        raceLabel,
                        appPackageNameMap,
                        installThirdAppList);
            }
        }, "neon-sysui-dock-cache");
        worker.setDaemon(true);
        worker.start();
    }

    private static void refreshWhitelistInBackground(
            final Context context,
            final int gen,
            final String curLocale,
            final String cachedLocale,
            final String parkingLabel,
            final String raceLabel,
            final HashMap<String, String> targetNameMap,
            final List<String> targetThirdList) {
        try {
            if (gen != GENERATION.get()) return;
            final PackageManager pm = context.getPackageManager();
            if (pm == null) return;

            final HashMap<String, String> resolvedNames = new HashMap<String, String>(32);
            resolvedNames.put(PanelDataManager.PACKAGE_360_PARKING, parkingLabel);
            resolvedNames.put(PanelDataManager.PACKAGE_RACE_MODE, raceLabel);

            final String[] defaultPkgs = PanelDataManager.APP_PACKAGE_ARRAY;
            if (defaultPkgs != null) {
                for (int i = 0; i < defaultPkgs.length; i++) {
                    final String pkg = defaultPkgs[i];
                    if (TextUtils.isEmpty(pkg)) continue;
                    if (PanelDataManager.PACKAGE_360_PARKING.equalsIgnoreCase(pkg)) {
                        resolvedNames.put(pkg, parkingLabel);
                        continue;
                    }
                    if (PanelDataManager.PACKAGE_RACE_MODE.equalsIgnoreCase(pkg)) {
                        resolvedNames.put(pkg, raceLabel);
                        continue;
                    }
                    final String label = loadSingleAppLabelSafe(pm, pkg);
                    if (!TextUtils.isEmpty(label)) {
                        resolvedNames.put(pkg, label);
                    }
                }
            }

            final ArrayList<String> resolvedThird = new ArrayList<String>(9);
            final String[] thirdPkgs = PanelDataManager.THIRD_APP_PACKAGE_ARRAY;
            if (thirdPkgs != null) {
                for (int i = 0; i < thirdPkgs.length; i++) {
                    final String pkg = thirdPkgs[i];
                    if (TextUtils.isEmpty(pkg)) continue;
                    final ApplicationInfo ai = getAppInfoSafe(pm, pkg);
                    if (ai != null) {
                        resolvedThird.add(pkg);
                        final String label = loadLabelFromInfoSafe(pm, ai, pkg);
                        if (!TextUtils.isEmpty(label)) {
                            resolvedNames.put(pkg, label);
                        }
                    }
                }
            }

            if (gen != GENERATION.get()) return;

            // 持久化缓存（仅当语言或内容有变化时才落盘，避免每次开机无意义写闪存）
            persistCacheIfNeeded(context, curLocale, cachedLocale, resolvedNames, resolvedThird);

            MAIN_HANDLER.post(new Runnable() {
                @Override
                public void run() {
                    if (gen != GENERATION.get()) return;
                    final boolean thirdChanged = !targetThirdList.equals(resolvedThird);
                    final boolean localeChanged = !TextUtils.equals(curLocale, cachedLocale);
                    boolean labelChanged = false;
                    for (Map.Entry<String, String> entry : resolvedNames.entrySet()) {
                        final String k = entry.getKey();
                        final String v = entry.getValue();
                        if (!TextUtils.equals(targetNameMap.get(k), v)) {
                            targetNameMap.put(k, v);
                            labelChanged = true;
                        }
                    }
                    if (thirdChanged) {
                        targetThirdList.clear();
                        targetThirdList.addAll(resolvedThird);
                    }
                    if (thirdChanged || (localeChanged && labelChanged)) {
                        try {
                            final NavigationBar nav = NavigationBar.getInstance();
                            final NavigationBarView root = (nav != null) ? nav.getRootView() : null;
                            if (root != null) {
                                root.refreshAllDockView();
                            }
                        } catch (Throwable t) {
                            Log.w(TAG, "refreshAllDockView after async sync failed", t);
                        }
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG, "refreshWhitelistInBackground error", t);
        }
    }

    private static void persistCacheIfNeeded(
            final Context context,
            final String curLocale,
            final String cachedLocale,
            final HashMap<String, String> resolvedNames,
            final List<String> resolvedThird) {
        try {
            final SharedPreferences sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            final String newCsv = joinCsv(resolvedThird);
            final String oldCsv = sp.getString(KEY_THIRD_CSV, null);
            boolean dirty = !TextUtils.equals(curLocale, cachedLocale) || !TextUtils.equals(newCsv, oldCsv);
            if (!dirty) {
                for (Map.Entry<String, String> e : resolvedNames.entrySet()) {
                    if (!TextUtils.equals(sp.getString(KEY_LABEL_PREFIX + e.getKey(), null), e.getValue())) {
                        dirty = true;
                        break;
                    }
                }
            }
            if (!dirty) return;

            final SharedPreferences.Editor ed = sp.edit();
            ed.putString(KEY_LOCALE, curLocale);
            ed.putString(KEY_THIRD_CSV, newCsv);
            for (Map.Entry<String, String> e : resolvedNames.entrySet()) {
                ed.putString(KEY_LABEL_PREFIX + e.getKey(), e.getValue());
            }
            ed.apply();
        } catch (Throwable t) {
            Log.w(TAG, "persistCacheIfNeeded failed", t);
        }
    }

    private static void fillLabelsFromCache(
            final SharedPreferences sp,
            final String[] pkgs,
            final HashMap<String, String> out,
            final String parkingLabel,
            final String raceLabel) {
        if (pkgs == null) return;
        for (int i = 0; i < pkgs.length; i++) {
            final String pkg = pkgs[i];
            if (TextUtils.isEmpty(pkg) || out.containsKey(pkg)) continue;
            final String cached = sp.getString(KEY_LABEL_PREFIX + pkg, null);
            if (!TextUtils.isEmpty(cached)) {
                out.put(pkg, cached);
            } else {
                out.put(pkg, fallbackLabelFor(pkg, parkingLabel, raceLabel));
            }
        }
    }

    private static void fillFallbackLabels(
            final String[] pkgs,
            final HashMap<String, String> out,
            final String parkingLabel,
            final String raceLabel) {
        if (pkgs == null) return;
        for (int i = 0; i < pkgs.length; i++) {
            final String pkg = pkgs[i];
            if (TextUtils.isEmpty(pkg) || out.containsKey(pkg)) continue;
            out.put(pkg, fallbackLabelFor(pkg, parkingLabel, raceLabel));
        }
    }

    private static String fallbackLabelFor(final String pkg, final String parkingLabel, final String raceLabel) {
        if ("com.ecarx.parking".equals(pkg)) return parkingLabel;
        if ("com.mode.race".equals(pkg)) return raceLabel;
        if ("com.autonavi.amapauto".equals(pkg)) return "高德地图";
        if ("com.tencent.wecarflow".equals(pkg)) return "多媒体";
        if ("com.ecarx.btphone".equals(pkg)) return "蓝牙电话";
        if ("com.ecarx.settings".equals(pkg)) return "车辆设置";
        if ("ecarx.membercenter".equals(pkg)) return "个人中心";
        if ("com.ecarx.magicbook".equals(pkg)) return "绘本";
        if ("com.ecarx.smartcloud".equals(pkg)) return "天气";
        if ("com.ecarx.thememanager".equals(pkg)) return "主题商城";
        if ("ecarx.gallery".equals(pkg)) return "相册";
        if ("com.ecarx.mycar".equals(pkg)) return "我的汽车";
        if ("ecarx.autosecure".equals(pkg)) return "安全卫士";
        if ("com.ecarx.appstore".equals(pkg)) return "应用市场";
        if ("com.ecarx.hmi".equals(pkg)) return "HiCar";
        if ("com.bilibili.bilithings".equals(pkg)) return "哔哩哔哩";
        if ("com.ximalaya.ting.android.ecarx".equals(pkg)) return "喜马拉雅";
        if ("com.netease.cloudmusic.iot".equals(pkg)) return "网易云音乐";
        if ("com.tencent.qqlive.audiobox".equals(pkg)) return "腾讯视频";
        if ("cn.kuwo.kwmusiccar".equals(pkg)) return "酷我音乐";
        return pkg;
    }

    private static boolean isPackagePresentFast(final PackageManager pm, final String pkg) {
        return getAppInfoSafe(pm, pkg) != null;
    }

    private static ApplicationInfo getAppInfoSafe(final PackageManager pm, final String pkg) {
        if (pm == null || TextUtils.isEmpty(pkg)) return null;
        try {
            return pm.getApplicationInfo(pkg, 0);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String loadSingleAppLabelSafe(final PackageManager pm, final String pkg) {
        final ApplicationInfo ai = getAppInfoSafe(pm, pkg);
        if (ai == null) return null;
        return loadLabelFromInfoSafe(pm, ai, pkg);
    }

    private static String loadLabelFromInfoSafe(
            final PackageManager pm,
            final ApplicationInfo ai,
            final String fallback) {
        try {
            final CharSequence cs = ai.loadLabel(pm);
            if (cs != null) {
                final String s = cs.toString().trim();
                if (!s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static String safeGetString(final Context context, final int resId, final String fallback) {
        try {
            final String s = context.getString(resId);
            if (!TextUtils.isEmpty(s)) return s;
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static String currentLocaleTag() {
        try {
            final Locale loc = Locale.getDefault();
            return loc != null ? loc.toLanguageTag() : "zh-CN";
        } catch (Throwable ignored) {
            return "zh-CN";
        }
    }

    private static String joinCsv(final List<String> items) {
        if (items == null || items.isEmpty()) return "";
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(items.get(i));
        }
        return sb.toString();
    }
}
