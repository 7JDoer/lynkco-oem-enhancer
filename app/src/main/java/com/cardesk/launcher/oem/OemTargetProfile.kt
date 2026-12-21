package com.cardesk.launcher.oem

import com.cardesk.launcher.BuildConfig

/**
 * 领克 E03 原厂桌面适配配置（编译期由 `targets/e03.env` 通过 Gradle `-Poem*` 注入 `BuildConfig`）。
 */
object OemTargetProfile {

    val targetId: String = BuildConfig.OEM_TARGET.trim().lowercase().ifEmpty { "e03" }
    val updatePrefix: String = BuildConfig.OEM_UPDATE_PREFIX.trim('/').ifEmpty { "oem-enhancer/e03" }
    val dockHeightDp: Float = BuildConfig.OEM_DOCK_HEIGHT_DP.coerceAtLeast(0).toFloat()
    val dockRroAsset: String = BuildConfig.OEM_DOCK_RRO_ASSET
    val dockRroPkg: String = BuildConfig.OEM_DOCK_RRO_PKG
    val dockRroVersion: Int = BuildConfig.OEM_DOCK_RRO_VERSION
    val mediaCenterAsset: String = BuildConfig.OEM_MEDIACENTER_ASSET
    val mediaCenterPkg: String = BuildConfig.OEM_MEDIACENTER_PKG
    val mediaCenterVersion: Int = BuildConfig.OEM_MEDIACENTER_VERSION

    val displayName: String
        get() = "领克 E03 (512)"

    val launcherActivityClass: String = "ecarx.launcher3.Launcher"

    val workspaceClassName: String = "ecarx.launcher3.Workspace"

    val cellLayoutParamsClassName: String = "ecarx.launcher3.CellLayout\$LayoutParams"

    fun isWeatherWidgetPackage(pkg: String): Boolean =
        pkg == "com.ecarx.smartcloud" || pkg.contains("weather", ignoreCase = true)

    fun isNavWidgetPackage(pkg: String): Boolean =
        pkg == "ecarx.naviservice" || pkg == "com.ecarx.naviwidget" || pkg.startsWith("com.autonavi.")

    fun isMediaSlotPackage(pkg: String): Boolean =
        pkg == "ecarx.xsf.widget" || pkg == "ecarx.calendar"

    fun isVehicleSlotPackage(pkg: String): Boolean =
        pkg == "ecarx.membercenter"
}
