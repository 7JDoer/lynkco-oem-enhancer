package com.cardesk.launcher.oem

import com.cardesk.launcher.BuildConfig

/**
 * 多车机原厂桌面适配配置（编译期由 `targets/<target>.env` 通过 Gradle `-Poem*` 注入 `BuildConfig`）。
 *
 * 后续新增 E03 或其他车机版本时，只需：
 * 1. 新增 `targets/<id>.env`（配置包名、R2 独立更新前缀、底栏高度、RRO 与钩子策略）；
 * 2. 在本类补充该车型的 Workspace 类名与原厂 Widget 槽位包名映射即可，无需改动核心增强逻辑。
 */
object OemTargetProfile {

    val targetId: String = BuildConfig.OEM_TARGET
    val updatePrefix: String = BuildConfig.OEM_UPDATE_PREFIX.trim('/').ifEmpty { "oem-enhancer" }
    val dockHeightDp: Float = BuildConfig.OEM_DOCK_HEIGHT_DP.coerceAtLeast(0).toFloat()
    val dockRroAsset: String = BuildConfig.OEM_DOCK_RRO_ASSET
    val dockRroPkg: String = BuildConfig.OEM_DOCK_RRO_PKG
    val dockRroVersion: Int = BuildConfig.OEM_DOCK_RRO_VERSION
    val systemUiPluginAsset: String = BuildConfig.OEM_SYSTEMUI_PLUGIN_ASSET
    val systemUiPluginPkg: String = BuildConfig.OEM_SYSTEMUI_PLUGIN_PKG
    val systemUiPluginVersion: Int = BuildConfig.OEM_SYSTEMUI_PLUGIN_VERSION
    val mediaCenterAsset: String = BuildConfig.OEM_MEDIACENTER_ASSET
    val mediaCenterPkg: String = BuildConfig.OEM_MEDIACENTER_PKG
    val mediaCenterVersion: Int = BuildConfig.OEM_MEDIACENTER_VERSION

    val displayName: String
        get() = when (targetId) {
            "e03" -> "领克 E03 (521)"
            "820a" -> "领克 820A (753)"
            else -> targetId
        }

    /** 是否通过修改版 SystemUI 插件（而非 RRO + 悬浮窗）原生接管底栏透明与左侧按键。 */
    val usesNativeSystemUiPlugin: Boolean
        get() = systemUiPluginPkg.isNotBlank() && systemUiPluginVersion > 0

    val launcherActivityClass: String
        get() = when (targetId) {
            "e03" -> "ecarx.launcher3.Launcher"
            else -> "ecarx.launcher3.Launcher"
        }

    val workspaceClassName: String
        get() = when (targetId) {
            "e03" -> "ecarx.launcher3.Workspace"
            else -> "ecarx.launcher3.Workspace"
        }

    val cellLayoutParamsClassName: String
        get() = when (targetId) {
            "e03" -> "ecarx.launcher3.CellLayout\$LayoutParams"
            else -> "ecarx.launcher3.CellLayout\$LayoutParams"
        }

    fun isWeatherWidgetPackage(pkg: String): Boolean = when (targetId) {
        "e03" -> pkg == "com.ecarx.smartcloud" || pkg.contains("weather", ignoreCase = true)
        else -> pkg == "com.ecarx.smartcloud"
    }

    fun isNavWidgetPackage(pkg: String): Boolean =
        pkg == "ecarx.naviservice" || pkg == "com.ecarx.naviwidget" || pkg.startsWith("com.autonavi.")

    fun isMediaSlotPackage(pkg: String): Boolean = when (targetId) {
        "e03" -> pkg == "ecarx.xsf.widget" || pkg == "ecarx.calendar"
        else -> pkg == "ecarx.calendar" || pkg == "ecarx.xsf.widget"
    }

    fun isVehicleSlotPackage(pkg: String): Boolean = when (targetId) {
        "e03" -> pkg == "ecarx.membercenter"
        else -> pkg == "ecarx.membercenter"
    }
}
