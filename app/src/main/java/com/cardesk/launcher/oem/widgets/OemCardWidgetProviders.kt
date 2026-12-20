package com.cardesk.launcher.oem.widgets

import android.appwidget.AppWidgetProvider
import android.content.ComponentName

/**
 * 原车「+ 添加卡片」卡片库中的 8 张独立增强卡片定义。
 *
 * 命名规则（严格适配原厂 `Utils.compareWidgetIsSameTeam` 与 `LauncherModel.containWidget` 末 3 位前缀匹配）：
 * - 普通 7 张卡片均成对注册 `...1x2` 与 `...1x1` 两个 Provider：
 *   1. 编辑态右上角自动显示原厂 `↗↙` 缩放按钮，支持 `1×1` ↔ `1×2` 原生切换；
 *   2. 任意尺寸添加后，`containWidget()` 自动将同组两个尺寸一并从「+ 添加卡片」中隐藏，严格限制只能添加一次。
 * - 高德画中画注册 `OemAmapPipWidgetProvider1x2`（通过原厂 `spanX==1` 过滤、严格单实例），
 *   并在卡片顶栏提供 `1×2` ↔ `2×2` 尺寸切换。
 */
enum class OemWidgetKind(
    val providerPrefix: String,
    val viewTag: String,
    val label: String,
) {
    QUICK_CONTROL(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemQuickControlWidgetProvider",
        viewTag = "cardesk_oem_widget_quick_control",
        label = "快捷车控",
    ),
    MUSIC_LYRIC(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemMusicLyricWidgetProvider",
        viewTag = "cardesk_oem_widget_music_lyric",
        label = "音乐歌词",
    ),
    VEHICLE_STATUS(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemVehicleStatusWidgetProvider",
        viewTag = "cardesk_oem_widget_vehicle_status",
        label = "车辆状态",
    ),
    CLIMATE(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemClimateWidgetProvider",
        viewTag = "cardesk_oem_widget_climate",
        label = "车内环境与车控",
    ),
    QUICK_APPS(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemQuickAppsWidgetProvider",
        viewTag = "cardesk_oem_widget_quick_apps",
        label = "快捷应用",
    ),
    CLOCK_WEATHER(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemClockWeatherWidgetProvider",
        viewTag = "cardesk_oem_widget_clock_weather",
        label = "时钟天气",
    ),
    TRIP_ENERGY(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemTripEnergyWidgetProvider",
        viewTag = "cardesk_oem_widget_trip_energy",
        label = "续航与能耗",
    ),
    AMAP_PIP(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemAmapPipWidgetProvider",
        viewTag = "cardesk_oem_widget_amap_pip",
        label = "高德画中画",
    ),
    CARLINK_FUSION(
        providerPrefix = "com.cardesk.launcher.oem.widgets.OemCarLinkFusionWidgetProvider",
        viewTag = "cardesk_oem_widget_carlink_fusion",
        label = "手机融合",
    ),
    ;

    companion object {
        fun fromComponent(component: ComponentName?): OemWidgetKind? {
            val cls = component?.className ?: return null
            return values().firstOrNull { kind ->
                cls == kind.providerPrefix ||
                    cls == "${kind.providerPrefix}1x2" ||
                    cls == "${kind.providerPrefix}1x1" ||
                    cls == "${kind.providerPrefix}2x2"
            }
        }

        fun isCompact1x1(component: ComponentName?): Boolean =
            component?.className?.endsWith("1x1") == true
    }
}

abstract class BaseOemCardWidgetProvider : AppWidgetProvider()

// 兼容旧版本数据库中已保存的无后缀类名
class OemQuickControlWidgetProvider : BaseOemCardWidgetProvider()
class OemMusicLyricWidgetProvider : BaseOemCardWidgetProvider()
class OemVehicleStatusWidgetProvider : BaseOemCardWidgetProvider()
class OemClimateWidgetProvider : BaseOemCardWidgetProvider()
class OemQuickAppsWidgetProvider : BaseOemCardWidgetProvider()
class OemClockWeatherWidgetProvider : BaseOemCardWidgetProvider()
class OemTripEnergyWidgetProvider : BaseOemCardWidgetProvider()
class OemAmapPipWidgetProvider : BaseOemCardWidgetProvider()
class OemCarLinkFusionWidgetProvider : BaseOemCardWidgetProvider()

// 成对注册的 1×2 与 1×1 Provider（原厂 compareWidgetIsSameTeam + containWidget 原生识别）
class OemQuickControlWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemQuickControlWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemMusicLyricWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemMusicLyricWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemVehicleStatusWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemVehicleStatusWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemClimateWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemClimateWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemQuickAppsWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemQuickAppsWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemClockWeatherWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemClockWeatherWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemTripEnergyWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemTripEnergyWidgetProvider1x1 : BaseOemCardWidgetProvider()

class OemAmapPipWidgetProvider1x2 : BaseOemCardWidgetProvider()

class OemCarLinkFusionWidgetProvider1x2 : BaseOemCardWidgetProvider()
class OemCarLinkFusionWidgetProvider1x1 : BaseOemCardWidgetProvider()
