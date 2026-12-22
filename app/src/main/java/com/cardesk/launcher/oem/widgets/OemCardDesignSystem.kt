package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 增强桌面双 UI 风格（与 4 套主题色正交解耦）。
 *
 * - [MUSE_FLOW]（显示名「灵动」，默认）：1px 顶部高光边、22dp 连续大圆角、
 *   滑动水银导航胶囊、0.96x 弹簧触感回弹；-2 车况屏与「极简」共享同一套无界骨架。
 * - [TESLA]（显示名「极简」）：哑光直觉平面、14dp 利落圆角、水平分段控制条、零多余光效。
 */
enum class OemUiStyle(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    MUSE_FLOW(
        id = "muse",
        label = "灵动",
        subtitle = "流体水银导航 · 顶部 1px 高光 · 弹性触感",
    ),
    TESLA(
        id = "tesla",
        label = "极简",
        subtitle = "哑光无界卡片 · 水平分段条 · 克制直觉反馈",
    ),
    ;

    companion object {
        fun fromId(id: String?): OemUiStyle =
            if (id == TESLA.id) TESLA else MUSE_FLOW
    }
}

/**
 * 5 套四字统一命名主题色（全套日夜自适应，零刺眼荧光、符合车规防眩光标准）。
 */
enum class OemColorTheme(
    val id: String,
    val label: String,
    val subtitle: String,
    val swatchNight: Int,
    val swatchDay: Int,
    val previewBgNight: Int,
    val previewBgDay: Int,
) {
    COBALT(
        id = "cobalt",
        label = "石墨钴蓝",
        subtitle = "理性深灰 · 钴蓝强调",
        swatchNight = 0xFF3E6AE1.toInt(),
        swatchDay = 0xFF2D58CC.toInt(),
        previewBgNight = 0xFF14171D.toInt(),
        previewBgDay = 0xFFF2F4F7.toInt(),
    ),
    EMBER(
        id = "ember",
        label = "玄碳炽橙",
        subtitle = "运动玄碳 · 领克燃橙",
        swatchNight = 0xFFFF6B2B.toInt(),
        swatchDay = 0xFFEA580C.toInt(),
        previewBgNight = 0xFF0E1116.toInt(),
        previewBgDay = 0xFFECEFF3.toInt(),
    ),
    WARM(
        id = "warm",
        label = "黑曜暖炭",
        subtitle = "暖黑曜石 · 琥珀柔光",
        swatchNight = 0xFFF2B84B.toInt(),
        swatchDay = 0xFFC27816.toInt(),
        previewBgNight = 0xFF171614.toInt(),
        previewBgDay = 0xFFF6F4EE.toInt(),
    ),
    MUSE(
        id = "muse",
        label = "缪斯霜紫",
        subtitle = "雾紫暗调 · 霜紫高光",
        swatchNight = 0xFF9B87F5.toInt(),
        swatchDay = 0xFF6D54D8.toInt(),
        previewBgNight = 0xFF16141F.toInt(),
        previewBgDay = 0xFFF6F5FA.toInt(),
    ),
    VOLT(
        id = "volt",
        label = "极夜萤绿",
        subtitle = "矿石深炭 · 萤绿高对比",
        swatchNight = 0xFF2EF26E.toInt(),
        swatchDay = 0xFF00B84C.toInt(),
        previewBgNight = 0xFF111614.toInt(),
        previewBgDay = 0xFFF3F8F5.toInt(),
    ),
    ;

    companion object {
        fun fromId(id: String?): OemColorTheme =
            values().firstOrNull { it.id == id } ?: COBALT
    }
}

/**
 * 进程级主题/风格状态中心（零 I/O 热点：首次加载后全内存读取，切换时递增 [version] 通知全部卡片即时重绘）。
 */
object OemThemeConfig {
    @Volatile
    var style: OemUiStyle = OemUiStyle.MUSE_FLOW
        private set

    @Volatile
    var theme: OemColorTheme = OemColorTheme.COBALT
        private set

    @Volatile
    var version: Int = 1
        private set

    @Volatile
    private var loaded: Boolean = false

    val isMuse: Boolean get() = style == OemUiStyle.MUSE_FLOW
    val isTesla: Boolean get() = style == OemUiStyle.TESLA

    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runCatching {
                val p = Prefs(ctx.applicationContext)
                style = OemUiStyle.fromId(p.oemUiStyle)
                theme = OemColorTheme.fromId(p.oemColorTheme)
            }
            loaded = true
        }
    }

    fun reload(ctx: Context) {
        synchronized(this) {
            val p = Prefs(ctx.applicationContext)
            val nextStyle = OemUiStyle.fromId(p.oemUiStyle)
            val nextTheme = OemColorTheme.fromId(p.oemColorTheme)
            loaded = true
            if (nextStyle != style || nextTheme != theme) {
                style = nextStyle
                theme = nextTheme
                version++
            }
        }
    }

    fun setStyle(ctx: Context, next: OemUiStyle): Boolean {
        ensureLoaded(ctx)
        val p = Prefs(ctx.applicationContext)
        p.oemUiStyle = next.id
        if (style == next) return false
        style = next
        version++
        return true
    }

    fun setTheme(ctx: Context, next: OemColorTheme): Boolean {
        ensureLoaded(ctx)
        val p = Prefs(ctx.applicationContext)
        p.oemColorTheme = next.id
        if (p.accentColor != 0) p.accentColor = 0
        if (theme == next) return false
        theme = next
        version++
        return true
    }
}

/** 供 [com.cardesk.launcher.oem.OemCardEnhancer.refreshWallpaperAndCards] 统一触发风格/主题即时重绘。 */
interface OemThemeRefreshable {
    fun refreshTheme(force: Boolean = false)
}

/**
 * 全套桌面卡片 + 增强设置统一视觉 Token 矩阵（支持 2 套 UI 风格 × 4 套主题色 × 日夜双态）。
 *
 * 严格遵守 4GB 内存 E03 性能纪律：零昂贵实时模糊，通过分层纯色/半透明表面 + 1px 顶部高光达成通透质感。
 */
data class OemGlassPalette(
    val cardBg: Int,
    val softBg: Int,
    val border: Int,
    val divider: Int,
    val textMain: Int,
    val textSub: Int,
    val accent: Int,
    val accentSoft: Int,
    val accentBorder: Int,
    val warm: Int,
    val warmSoft: Int,
    val warmBorder: Int,
    val cool: Int,
    val coolSoft: Int,
    val coolBorder: Int,
    val danger: Int,
    val carBody: Int,
    val carGlass: Int,
    val carStroke: Int,
    val canvasBg: Int = cardBg,
    val canvasBgEnd: Int = cardBg,
    val elevatedBg: Int = softBg,
    val specularRim: Int = 0,
    val textMuted: Int = textSub,
    val dangerSoft: Int = 0x2AEF4444,
    val dangerBorder: Int = 0xB8EF4444.toInt(),
    val ok: Int = accent,
    val okSoft: Int = accentSoft,
    val okBorder: Int = accentBorder,
    val accentInk: Int = 0xFFFFFFFF.toInt(),
    val uiStyle: OemUiStyle = OemUiStyle.MUSE_FLOW,
    val colorTheme: OemColorTheme = OemColorTheme.COBALT,
    val night: Boolean = true,
) {
    val isMuse: Boolean get() = uiStyle == OemUiStyle.MUSE_FLOW
    val isTesla: Boolean get() = uiStyle == OemUiStyle.TESLA
    val cardRadiusDp: Int get() = if (isMuse) 22 else 14
    val tileRadiusDp: Int get() = if (isMuse) 16 else 10
    val buttonRadiusDp: Int get() = if (isMuse) 14 else 10
    val pillRadiusDp: Int get() = if (isMuse) 999 else 10

    /**
     * 映射为 CarDesk 核心 [Palette]：供全屏 `VehiclePage`、`DoorAlertDialog`、`UpdateDialog`、
     * `RestartDialog`、`SceneQuickAppsDialog`、`SceneQuickControlsDialog`、`-1` 屏与默认壁纸共用，
     * 彻底杜绝二级页面/弹窗切回旧青色造成风格穿帮。
     */
    fun toCorePalette(): Palette {
        val base = if (night) Palettes.night else Palettes.day
        return base.copy(
            night = night,
            bgTop = canvasBg,
            bgBottom = canvasBgEnd,
            bgGlow = canvasBgEnd,
            surface = cardBg,
            surfaceStrong = cardBg,
            surfaceSoft = softBg,
            stroke = border,
            text = textMain,
            textDim = textSub,
            textFaint = textMuted,
            accent = accent,
            accentSoft = accentSoft,
            accentLight = accent,
            accentInk = accentInk,
            ok = ok,
            warn = warm,
            danger = danger,
            carBody = carBody,
        )
    }

    companion object {
        val NIGHT: OemGlassPalette get() = of(night = true)
        val DAY: OemGlassPalette get() = of(night = false)

        fun of(
            night: Boolean,
            theme: OemColorTheme = OemThemeConfig.theme,
            style: OemUiStyle = OemThemeConfig.style,
        ): OemGlassPalette {
            val isMuse = style == OemUiStyle.MUSE_FLOW
            // Muse-Flow 稍微通透以承托 1px 顶部高光；特斯拉极简采用克制哑光实底
            val cardAlpha = if (night) {
                if (isMuse) 0xE8 else 0xF5
            } else {
                if (isMuse) 0xF0 else 0xFA
            }
            val softAlpha = if (night) {
                if (isMuse) 0xE6 else 0xF5
            } else {
                if (isMuse) 0xF2 else 0xFA
            }
            fun a(alpha: Int, rgb: Int): Int = ((alpha and 0xFF) shl 24) or (rgb and 0x00FFFFFF)

            return when (theme) {
                // ① 石墨钴蓝（默认 · 特斯拉理性冷灰 + 钴蓝）
                OemColorTheme.COBALT -> if (night) {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0x1A1D23),
                        softBg = a(softAlpha, 0x232730),
                        elevatedBg = a(0xF2, 0x2B303B),
                        canvasBg = 0xFF111317.toInt(),
                        canvasBgEnd = 0xFF151922.toInt(),
                        border = if (isMuse) 0x1EFFFFFF else 0x18FFFFFF,
                        divider = 0x14FFFFFF,
                        specularRim = if (isMuse) 0x2EFFFFFF else 0,
                        textMain = 0xFFF3F5F8.toInt(),
                        textSub = 0xFF9BA3B0.toInt(),
                        textMuted = 0xFF6F7785.toInt(),
                        accent = 0xFF3E6AE1.toInt(),
                        accentSoft = 0x2B3E6AE1,
                        accentBorder = 0xA83E6AE1.toInt(),
                        warm = 0xFFF59E0B.toInt(),
                        warmSoft = 0x26F59E0B,
                        warmBorder = 0xA6F59E0B.toInt(),
                        cool = 0xFF38BDF8.toInt(),
                        coolSoft = 0x2638BDF8,
                        coolBorder = 0xA638BDF8.toInt(),
                        danger = 0xFFEF4444.toInt(),
                        dangerSoft = 0x2AEF4444,
                        dangerBorder = 0xB8EF4444.toInt(),
                        ok = 0xFF34D399.toInt(),
                        okSoft = 0x2434D399,
                        okBorder = 0x9934D399.toInt(),
                        carBody = 0xFF2B313C.toInt(),
                        carGlass = 0xFF13171F.toInt(),
                        carStroke = 0x33FFFFFF,
                        uiStyle = style,
                        colorTheme = theme,
                        night = true,
                    )
                } else {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0xFFFFFF),
                        softBg = a(softAlpha, 0xECEFF5),
                        elevatedBg = 0xFFFFFFFF.toInt(),
                        canvasBg = 0xFFF2F4F7.toInt(),
                        canvasBgEnd = 0xFFE6EBF3.toInt(),
                        border = if (isMuse) 0x180F172A else 0x140F172A,
                        divider = 0x120F172A,
                        specularRim = if (isMuse) 0xCCFFFFFF.toInt() else 0,
                        textMain = 0xFF171A20.toInt(),
                        textSub = 0xFF5C626E.toInt(),
                        textMuted = 0xFF88909E.toInt(),
                        accent = 0xFF2D58CC.toInt(),
                        accentSoft = 0x1F2D58CC,
                        accentBorder = 0x992D58CC.toInt(),
                        warm = 0xFFD97706.toInt(),
                        warmSoft = 0x1FD97706,
                        warmBorder = 0x99D97706.toInt(),
                        cool = 0xFF0284C7.toInt(),
                        coolSoft = 0x1E0284C7,
                        coolBorder = 0x960284C7.toInt(),
                        danger = 0xFFDC2626.toInt(),
                        dangerSoft = 0x1FDC2626,
                        dangerBorder = 0xA6DC2626.toInt(),
                        ok = 0xFF059669.toInt(),
                        okSoft = 0x1E059669,
                        okBorder = 0x8C059669.toInt(),
                        carBody = 0xFFDCE3EC.toInt(),
                        carGlass = 0xFF64748B.toInt(),
                        carStroke = 0x300F172A,
                        uiStyle = style,
                        colorTheme = theme,
                        night = false,
                    )
                }

                // ② 玄碳炽橙（领克运动玄碳 + 燃橙强调）
                OemColorTheme.EMBER -> if (night) {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0x13161C),
                        softBg = a(softAlpha, 0x1B1F27),
                        elevatedBg = a(0xF2, 0x242A34),
                        canvasBg = 0xFF090B0E.toInt(),
                        canvasBgEnd = 0xFF141114.toInt(),
                        border = if (isMuse) 0x20FFFFFF else 0x18FFFFFF,
                        divider = 0x14FFFFFF,
                        specularRim = if (isMuse) 0x2EFFFFFF else 0,
                        textMain = 0xFFF7F8FA.toInt(),
                        textSub = 0xFF9AA3B2.toInt(),
                        textMuted = 0xFF6B7382.toInt(),
                        accent = 0xFFFF6B2B.toInt(),
                        accentSoft = 0x2BFF6B2B,
                        accentBorder = 0xB0FF6B2B.toInt(),
                        warm = 0xFFF59E0B.toInt(),
                        warmSoft = 0x26F59E0B,
                        warmBorder = 0xA6F59E0B.toInt(),
                        cool = 0xFF38BDF8.toInt(),
                        coolSoft = 0x2438BDF8,
                        coolBorder = 0xA038BDF8.toInt(),
                        danger = 0xFFEF4444.toInt(),
                        dangerSoft = 0x2AEF4444,
                        dangerBorder = 0xB8EF4444.toInt(),
                        ok = 0xFF34D399.toInt(),
                        okSoft = 0x2434D399,
                        okBorder = 0x9934D399.toInt(),
                        carBody = 0xFF282E38.toInt(),
                        carGlass = 0xFF0F131A.toInt(),
                        carStroke = 0x33FFFFFF,
                        uiStyle = style,
                        colorTheme = theme,
                        night = true,
                    )
                } else {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0xF9FAFB),
                        softBg = a(softAlpha, 0xE8EDF3),
                        elevatedBg = 0xFFFFFFFF.toInt(),
                        canvasBg = 0xFFECEFF3.toInt(),
                        canvasBgEnd = 0xFFE8E4E0.toInt(),
                        border = if (isMuse) 0x18111827 else 0x14111827,
                        divider = 0x12111827,
                        specularRim = if (isMuse) 0xCCFFFFFF.toInt() else 0,
                        textMain = 0xFF111827.toInt(),
                        textSub = 0xFF566070.toInt(),
                        textMuted = 0xFF838C9B.toInt(),
                        accent = 0xFFEA580C.toInt(),
                        accentSoft = 0x1FEA580C,
                        accentBorder = 0x9EEA580C.toInt(),
                        warm = 0xFFD97706.toInt(),
                        warmSoft = 0x1FD97706,
                        warmBorder = 0x99D97706.toInt(),
                        cool = 0xFF0284C7.toInt(),
                        coolSoft = 0x1E0284C7,
                        coolBorder = 0x960284C7.toInt(),
                        danger = 0xFFDC2626.toInt(),
                        dangerSoft = 0x1FDC2626,
                        dangerBorder = 0xA6DC2626.toInt(),
                        ok = 0xFF059669.toInt(),
                        okSoft = 0x1E059669,
                        okBorder = 0x8C059669.toInt(),
                        carBody = 0xFFD8DFE8.toInt(),
                        carGlass = 0xFF64748B.toInt(),
                        carStroke = 0x30111827,
                        uiStyle = style,
                        colorTheme = theme,
                        night = false,
                    )
                }

                // ③ 黑曜暖炭（Obsidian Prism Warm + Alabaster + Amber 灵感）
                OemColorTheme.WARM -> if (night) {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0x1B1A18),
                        softBg = a(softAlpha, 0x22201D),
                        elevatedBg = a(0xF2, 0x2B2824),
                        canvasBg = 0xFF141413.toInt(),
                        canvasBgEnd = 0xFF1C1915.toInt(),
                        border = if (isMuse) 0x20F2EFE9 else 0x16F2EFE9,
                        divider = 0x14F2EFE9,
                        specularRim = if (isMuse) 0x2CF5EBD6 else 0,
                        textMain = 0xFFF2EFE9.toInt(),
                        textSub = 0xFFA39E93.toInt(),
                        textMuted = 0xFF787368.toInt(),
                        accent = 0xFFF2B84B.toInt(),
                        accentSoft = 0x28F2B84B,
                        accentBorder = 0xABF2B84B.toInt(),
                        warm = 0xFFF59E0B.toInt(),
                        warmSoft = 0x26F59E0B,
                        warmBorder = 0xA6F59E0B.toInt(),
                        cool = 0xFF60A5FA.toInt(),
                        coolSoft = 0x2460A5FA,
                        coolBorder = 0x9960A5FA.toInt(),
                        danger = 0xFFEF5350.toInt(),
                        dangerSoft = 0x2AEF5350,
                        dangerBorder = 0xB8EF5350.toInt(),
                        ok = 0xFF4ADE80.toInt(),
                        okSoft = 0x224ADE80,
                        okBorder = 0x964ADE80.toInt(),
                        carBody = 0xFF312E29.toInt(),
                        carGlass = 0xFF171614.toInt(),
                        carStroke = 0x33F2EFE9,
                        uiStyle = style,
                        colorTheme = theme,
                        night = true,
                    )
                } else {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0xFFFFFF),
                        softBg = a(softAlpha, 0xEFECE3),
                        elevatedBg = 0xFFFFFDF8.toInt(),
                        canvasBg = 0xFFF6F4EE.toInt(),
                        canvasBgEnd = 0xFFECE6D9.toInt(),
                        border = if (isMuse) 0x1A1C1814 else 0x141C1814,
                        divider = 0x121C1814,
                        specularRim = if (isMuse) 0xD8FFFFFF.toInt() else 0,
                        textMain = 0xFF1C1814.toInt(),
                        textSub = 0xFF574F45.toInt(),
                        textMuted = 0xFF8A8073.toInt(),
                        accent = 0xFFC27816.toInt(),
                        accentSoft = 0x1FC27816,
                        accentBorder = 0x9EC27816.toInt(),
                        warm = 0xFFD97706.toInt(),
                        warmSoft = 0x1FD97706,
                        warmBorder = 0x99D97706.toInt(),
                        cool = 0xFF0284C7.toInt(),
                        coolSoft = 0x1E0284C7,
                        coolBorder = 0x960284C7.toInt(),
                        danger = 0xFFDC2626.toInt(),
                        dangerSoft = 0x1FDC2626,
                        dangerBorder = 0xA6DC2626.toInt(),
                        ok = 0xFF15803D.toInt(),
                        okSoft = 0x1E15803D,
                        okBorder = 0x8C15803D.toInt(),
                        carBody = 0xFFE5DFD3.toInt(),
                        carGlass = 0xFF6B6256.toInt(),
                        carStroke = 0x301C1814,
                        uiStyle = style,
                        colorTheme = theme,
                        night = false,
                    )
                }

                // ④ 缪斯霜紫（Meta Muse 灵感 · 雾紫玻璃暗调 + 柔薰衣草高光）
                OemColorTheme.MUSE -> if (night) {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0x1B1924),
                        softBg = a(softAlpha, 0x252231),
                        elevatedBg = a(0xF2, 0x2F2B3F),
                        canvasBg = 0xFF121118.toInt(),
                        canvasBgEnd = 0xFF1A1626.toInt(),
                        border = if (isMuse) 0x24F5F3FA else 0x18F5F3FA,
                        divider = 0x15F5F3FA,
                        specularRim = if (isMuse) 0x34EAE4FF else 0,
                        textMain = 0xFFF5F3FA.toInt(),
                        textSub = 0xFFA7A1BA.toInt(),
                        textMuted = 0xFF7B7490.toInt(),
                        accent = 0xFF9B87F5.toInt(),
                        accentSoft = 0x2D9B87F5,
                        accentBorder = 0xB29B87F5.toInt(),
                        warm = 0xFFF5B041.toInt(),
                        warmSoft = 0x26F5B041,
                        warmBorder = 0xA6F5B041.toInt(),
                        cool = 0xFF67C6F7.toInt(),
                        coolSoft = 0x2467C6F7,
                        coolBorder = 0xA067C6F7.toInt(),
                        danger = 0xFFF25F6E.toInt(),
                        dangerSoft = 0x2AF25F6E,
                        dangerBorder = 0xB8F25F6E.toInt(),
                        ok = 0xFF4ADEA8.toInt(),
                        okSoft = 0x224ADEA8,
                        okBorder = 0x994ADEA8.toInt(),
                        carBody = 0xFF2D293B.toInt(),
                        carGlass = 0xFF161320.toInt(),
                        carStroke = 0x36F5F3FA,
                        uiStyle = style,
                        colorTheme = theme,
                        night = true,
                    )
                } else {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0xFFFFFF),
                        softBg = a(softAlpha, 0xECEAF4),
                        elevatedBg = 0xFFFFFFFF.toInt(),
                        canvasBg = 0xFFF6F5FA.toInt(),
                        canvasBgEnd = 0xFFEAE6F7.toInt(),
                        border = if (isMuse) 0x1A1B1826 else 0x141B1826,
                        divider = 0x121B1826,
                        specularRim = if (isMuse) 0xD8FFFFFF.toInt() else 0,
                        textMain = 0xFF1B1826.toInt(),
                        textSub = 0xFF5C5670.toInt(),
                        textMuted = 0xFF8A83A0.toInt(),
                        accent = 0xFF6D54D8.toInt(),
                        accentSoft = 0x1E6D54D8,
                        accentBorder = 0x9E6D54D8.toInt(),
                        warm = 0xFFD97706.toInt(),
                        warmSoft = 0x1FD97706,
                        warmBorder = 0x99D97706.toInt(),
                        cool = 0xFF0284C7.toInt(),
                        coolSoft = 0x1E0284C7,
                        coolBorder = 0x960284C7.toInt(),
                        danger = 0xFFDC2626.toInt(),
                        dangerSoft = 0x1FDC2626,
                        dangerBorder = 0xA6DC2626.toInt(),
                        ok = 0xFF059669.toInt(),
                        okSoft = 0x1E059669,
                        okBorder = 0x8C059669.toInt(),
                        carBody = 0xFFE1DDF0.toInt(),
                        carGlass = 0xFF655D7E.toInt(),
                        carStroke = 0x301B1826,
                        uiStyle = style,
                        colorTheme = theme,
                        night = false,
                    )
                }

                // ⑤ 极夜萤绿（暗矿炭黑哑光底 + 高识别萤绿强调 + 深墨反色字）
                OemColorTheme.VOLT -> if (night) {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0x111614),
                        softBg = a(softAlpha, 0x19201D),
                        elevatedBg = a(0xF2, 0x212B27),
                        canvasBg = 0xFF0A0E0C.toInt(),
                        canvasBgEnd = 0xFF111815.toInt(),
                        border = if (isMuse) 0x20DCFFE8 else 0x17DCFFE8,
                        divider = 0x14DCFFE8,
                        specularRim = if (isMuse) 0x2EBEFFD7 else 0,
                        textMain = 0xFFF2F7F4.toInt(),
                        textSub = 0xFF98A8A0.toInt(),
                        textMuted = 0xFF697971.toInt(),
                        accent = 0xFF2EF26E.toInt(),
                        accentSoft = 0x292EF26E,
                        accentBorder = 0xA62EF26E.toInt(),
                        accentInk = 0xFF05190C.toInt(),
                        warm = 0xFFF59E0B.toInt(),
                        warmSoft = 0x26F59E0B,
                        warmBorder = 0xA6F59E0B.toInt(),
                        cool = 0xFF38BDF8.toInt(),
                        coolSoft = 0x2438BDF8,
                        coolBorder = 0xA038BDF8.toInt(),
                        danger = 0xFFEF4444.toInt(),
                        dangerSoft = 0x2AEF4444,
                        dangerBorder = 0xB8EF4444.toInt(),
                        ok = 0xFF2EF26E.toInt(),
                        okSoft = 0x242EF26E,
                        okBorder = 0x992EF26E.toInt(),
                        carBody = 0xFF242E29.toInt(),
                        carGlass = 0xFF0F1512.toInt(),
                        carStroke = 0x33DCFFE8,
                        uiStyle = style,
                        colorTheme = theme,
                        night = true,
                    )
                } else {
                    OemGlassPalette(
                        cardBg = a(cardAlpha, 0xFAFDFB),
                        softBg = a(softAlpha, 0xEBF3EE),
                        elevatedBg = 0xFFFFFFFF.toInt(),
                        canvasBg = 0xFFF2F7F4.toInt(),
                        canvasBgEnd = 0xFFE5EFE9.toInt(),
                        border = if (isMuse) 0x180C2418 else 0x140C2418,
                        divider = 0x120C2418,
                        specularRim = if (isMuse) 0xD8FFFFFF.toInt() else 0,
                        textMain = 0xFF121C16.toInt(),
                        textSub = 0xFF52635A.toInt(),
                        textMuted = 0xFF7E9086.toInt(),
                        accent = 0xFF00B84C.toInt(),
                        accentSoft = 0x1F00B84C,
                        accentBorder = 0x9900B84C.toInt(),
                        accentInk = 0xFFFFFFFF.toInt(),
                        warm = 0xFFD97706.toInt(),
                        warmSoft = 0x1FD97706,
                        warmBorder = 0x99D97706.toInt(),
                        cool = 0xFF0284C7.toInt(),
                        coolSoft = 0x1E0284C7,
                        coolBorder = 0x960284C7.toInt(),
                        danger = 0xFFDC2626.toInt(),
                        dangerSoft = 0x1FDC2626,
                        dangerBorder = 0xA6DC2626.toInt(),
                        ok = 0xFF00A846.toInt(),
                        okSoft = 0x1E00A846,
                        okBorder = 0x8C00A846.toInt(),
                        carBody = 0xFFD8E5DD.toInt(),
                        carGlass = 0xFF536B5E.toInt(),
                        carStroke = 0x300C2418,
                        uiStyle = style,
                        colorTheme = theme,
                        night = false,
                    )
                }
            }
        }
    }
}

fun oemIsNight(ctx: Context): Boolean =
    (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

fun oemScale(ctx: Context): Float {
    val w = ctx.resources.displayMetrics.widthPixels
    return if (w > 0) (w / Design.W).coerceIn(0.6f, 1.5f) else 1f
}

fun oemDp(ctx: Context, v: Int): Float = v * oemScale(ctx)
fun oemDpInt(ctx: Context, v: Int): Int = (oemDp(ctx, v) + 0.5f).toInt()
fun oemSp(ctx: Context, v: Float): Float = v * oemScale(ctx)

fun oemCardBg(ctx: Context, fill: Int, stroke: Int, radius: Float, strokeDp: Int = 1): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radius
        if (stroke != 0) setStroke(oemDpInt(ctx, strokeDp).coerceAtLeast(1), stroke)
    }

/**
 * 双风格感知主卡片 / 子块背景：
 * - **Muse-Flow**：圆角底面 + 1px 细腻描边 + 顶部 1px 水平渐变高光边（零实时模糊，60fps 零负担）；
 * - **特斯拉极简**：克制哑光纯色圆角面 + 细腻 1px 描边。
 */
fun oemSurfaceBg(
    ctx: Context,
    p: OemGlassPalette,
    radiusDp: Int = p.cardRadiusDp,
    elevated: Boolean = false,
    fillOverride: Int = 0,
    strokeOverride: Int = 0,
    specular: Boolean = p.isMuse,
): Drawable {
    val radius = oemDp(ctx, radiusDp)
    val fill = if (fillOverride != 0) fillOverride else if (elevated) p.elevatedBg else p.cardBg
    val stroke = if (strokeOverride != 0) strokeOverride else p.border
    val base = oemCardBg(ctx, fill, stroke, radius)
    if (!specular || p.specularRim == 0) return base
    val rim = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(0x00000000, p.specularRim, 0x00000000),
    )
    val layer = LayerDrawable(arrayOf(base, rim))
    val insetX = oemDpInt(ctx, (radiusDp * 0.72f).toInt().coerceAtLeast(10))
    val strokePx = oemDpInt(ctx, 1).coerceAtLeast(1)
    layer.setLayerInset(1, insetX, strokePx, insetX, 0)
    layer.setLayerGravity(1, Gravity.TOP)
    layer.setLayerHeight(1, strokePx)
    return layer
}

/**
 * 轻量触感微动效（只动 scale / alpha，返回 false 不吞点击事件）：
 * - Muse-Flow：`0.96x` 下压 + 轻微弹性回弹（OvershootInterpolator）
 * - 特斯拉极简：`0.98x` 利落按压 + 线性减速回位
 */
fun oemAttachTactilePress(view: View, styleProvider: () -> OemUiStyle = { OemThemeConfig.style }) {
    view.setOnTouchListener { v, event ->
        val isMuse = styleProvider() == OemUiStyle.MUSE_FLOW
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val s = if (isMuse) 0.96f else 0.98f
                v.animate().cancel()
                v.animate()
                    .scaleX(s)
                    .scaleY(s)
                    .alpha(if (isMuse) 0.90f else 0.88f)
                    .setDuration(if (isMuse) 95L else 70L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.animate().cancel()
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setDuration(if (isMuse) 240L else 140L)
                    .setInterpolator(if (isMuse) OvershootInterpolator(1.15f) else DecelerateInterpolator())
                    .start()
            }
        }
        false
    }
}

fun oemPillBg(fill: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radius
    }

fun oemText(
    ctx: Context,
    label: String,
    sp: Float,
    bold: Boolean = false,
    tabularNums: Boolean = false,
): TextView =
    TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_PX, oemSp(ctx, sp))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        if (tabularNums) fontFeatureSettings = "tnum"
    }

// ============================================================================
// 矢量线性图标集合（Canvas 自绘，零外部资源依赖，任意分辨率锐利）
// ============================================================================

enum class OemIcon {
    CAR,
    SEAT_HEAT,
    SEAT_VENT,
    WIND,
    DEFROST_FRONT,
    DEFROST_REAR,
    SNOWFLAKE,
    CIRCULATION,
    PIN,
    REFRESH,
    CALENDAR,
    THERMOMETER,
    DROPLET,
    APPS_GRID,
    TIRE,
    CHECK,
    BOLT,
    BATTERY,
    OIL,
    BRAKE,
    FUEL,
    WINDOW_DOWN,
    WINDOW_UP,
    GAUGE,
    WRENCH,
    MOUNTAIN,
    DISC,
    SETTINGS,
    PLAY,
    PAUSE,
    PREV,
    NEXT,
    HEART,
    HEART_FILLED,
    REPEAT,
    REPEAT_ONE,
    SHUFFLE,
    SUN_MOON,
}

class OemIconView(
    ctx: Context,
    private var icon: OemIcon,
    color: Int = 0xFFFFFFFF.toInt(),
    private val strokeWeight: Float = 2.1f,
) : View(ctx) {

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val path = Path()
    private val rect = RectF()

    fun setColor(color: Int) {
        if (strokePaint.color != color) {
            strokePaint.color = color
            fillPaint.color = color
            invalidate()
        }
    }

    fun setIcon(newIcon: OemIcon) {
        if (icon != newIcon) {
            icon = newIcon
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val ox = (width - size) * 0.5f
        val oy = (height - size) * 0.5f
        val u = size / 24f
        strokePaint.strokeWidth = (strokeWeight * u).coerceAtLeast(1.6f)

        fun px(v: Float) = ox + v * u
        fun py(v: Float) = oy + v * u

        when (icon) {
            OemIcon.CAR -> {
                path.reset()
                path.moveTo(px(5f), py(13f))
                path.lineTo(px(7.2f), py(7.5f))
                path.lineTo(px(16.8f), py(7.5f))
                path.lineTo(px(19f), py(13f))
                canvas.drawPath(path, strokePaint)
                rect.set(px(3.5f), py(13f), px(20.5f), py(17.5f))
                canvas.drawRoundRect(rect, 2f * u, 2f * u, strokePaint)
                canvas.drawLine(px(6.5f), py(17.5f), px(6.5f), py(19.5f), strokePaint)
                canvas.drawLine(px(17.5f), py(17.5f), px(17.5f), py(19.5f), strokePaint)
            }
            OemIcon.SEAT_HEAT -> {
                path.reset()
                path.moveTo(px(6.5f), py(6f))
                path.lineTo(px(9f), py(14f))
                path.lineTo(px(17.5f), py(14f))
                path.lineTo(px(18.5f), py(18.5f))
                path.lineTo(px(7f), py(18.5f))
                canvas.drawPath(path, strokePaint)
                // Heat waves
                for (wx in floatArrayOf(12.5f, 16f)) {
                    path.reset()
                    path.moveTo(px(wx), py(4.5f))
                    path.quadTo(px(wx + 1.4f), py(6.2f), px(wx), py(7.8f))
                    path.quadTo(px(wx - 1.2f), py(9.2f), px(wx), py(10.5f))
                    canvas.drawPath(path, strokePaint)
                }
            }
            OemIcon.SEAT_VENT -> {
                path.reset()
                path.moveTo(px(6.5f), py(6f))
                path.lineTo(px(9f), py(14f))
                path.lineTo(px(17.5f), py(14f))
                path.lineTo(px(18.5f), py(18.5f))
                path.lineTo(px(7f), py(18.5f))
                canvas.drawPath(path, strokePaint)
                // Cool airflow lines
                canvas.drawLine(px(12.5f), py(6.5f), px(18.5f), py(6.5f), strokePaint)
                canvas.drawLine(px(13.5f), py(10f), px(18.5f), py(10f), strokePaint)
            }
            OemIcon.WIND -> {
                path.reset()
                path.moveTo(px(3f), py(9f)); path.lineTo(px(13.5f), py(9f))
                path.quadTo(px(16f), py(9f), px(16f), py(6.8f))
                path.quadTo(px(16f), py(4.8f), px(13.8f), py(4.8f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(3f), py(13.5f)); path.lineTo(px(18.5f), py(13.5f))
                path.quadTo(px(21f), py(13.5f), px(21f), py(11f))
                path.quadTo(px(21f), py(8.8f), px(18.8f), py(8.8f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(3f), py(17.5f)); path.lineTo(px(14f), py(17.5f))
                path.quadTo(px(16.2f), py(17.5f), px(16.2f), py(19.5f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.DEFROST_FRONT -> {
                path.reset()
                path.moveTo(px(4f), py(14.5f))
                path.lineTo(px(6.5f), py(6.5f))
                path.lineTo(px(17.5f), py(6.5f))
                path.lineTo(px(20f), py(14.5f))
                path.close()
                canvas.drawPath(path, strokePaint)
                for (wx in floatArrayOf(8.5f, 12f, 15.5f)) {
                    canvas.drawLine(px(wx), py(17.5f), px(wx), py(20f), strokePaint)
                }
            }
            OemIcon.DEFROST_REAR -> {
                rect.set(px(4f), py(6f), px(20f), py(15.5f))
                canvas.drawRoundRect(rect, 2f * u, 2f * u, strokePaint)
                for (wx in floatArrayOf(8.5f, 12f, 15.5f)) {
                    canvas.drawLine(px(wx), py(18f), px(wx), py(20.5f), strokePaint)
                }
            }
            OemIcon.SNOWFLAKE -> {
                canvas.drawLine(px(12f), py(3.5f), px(12f), py(20.5f), strokePaint)
                canvas.drawLine(px(3.5f), py(12f), px(20.5f), py(12f), strokePaint)
                canvas.drawLine(px(6f), py(6f), px(18f), py(18f), strokePaint)
                canvas.drawLine(px(18f), py(6f), px(6f), py(18f), strokePaint)
            }
            OemIcon.CIRCULATION -> {
                rect.set(px(4f), py(9.5f), px(20f), py(18.5f))
                canvas.drawRoundRect(rect, 4.5f * u, 4.5f * u, strokePaint)
                path.reset()
                path.moveTo(px(13.5f), py(6.5f))
                path.lineTo(px(16.8f), py(9.5f))
                path.lineTo(px(13.5f), py(12.5f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.PIN -> {
                path.reset()
                path.moveTo(px(12f), py(21f))
                path.cubicTo(px(12f), py(21f), px(5.5f), py(15.2f), px(5.5f), py(10.2f))
                path.cubicTo(px(5.5f), py(6.2f), px(8.4f), py(3.5f), px(12f), py(3.5f))
                path.cubicTo(px(15.6f), py(3.5f), px(18.5f), py(6.2f), px(18.5f), py(10.2f))
                path.cubicTo(px(18.5f), py(15.2f), px(12f), py(21f), px(12f), py(21f))
                canvas.drawPath(path, strokePaint)
                canvas.drawCircle(px(12f), py(10.2f), 2.3f * u, strokePaint)
            }
            OemIcon.REFRESH -> {
                rect.set(px(4.5f), py(4.5f), px(19.5f), py(19.5f))
                canvas.drawArc(rect, -35f, 300f, false, strokePaint)
                path.reset()
                path.moveTo(px(19.5f), py(4f))
                path.lineTo(px(19.5f), py(9f))
                path.lineTo(px(14.5f), py(9f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.CALENDAR -> {
                rect.set(px(3.5f), py(5.5f), px(20.5f), py(20.5f))
                canvas.drawRoundRect(rect, 2.5f * u, 2.5f * u, strokePaint)
                canvas.drawLine(px(8f), py(3f), px(8f), py(7f), strokePaint)
                canvas.drawLine(px(16f), py(3f), px(16f), py(7f), strokePaint)
                canvas.drawLine(px(3.5f), py(10.5f), px(20.5f), py(10.5f), strokePaint)
            }
            OemIcon.THERMOMETER -> {
                canvas.drawCircle(px(12f), py(17f), 3.4f * u, strokePaint)
                path.reset()
                path.moveTo(px(10f), py(14.2f))
                path.lineTo(px(10f), py(5.5f))
                path.quadTo(px(10f), py(3.5f), px(12f), py(3.5f))
                path.quadTo(px(14f), py(3.5f), px(14f), py(5.5f))
                path.lineTo(px(14f), py(14.2f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.DROPLET, OemIcon.OIL -> {
                path.reset()
                path.moveTo(px(12f), py(3.5f))
                path.cubicTo(px(12f), py(3.5f), px(6f), py(11f), px(6f), py(14.8f))
                path.cubicTo(px(6f), py(18.3f), px(8.7f), py(20.5f), px(12f), py(20.5f))
                path.cubicTo(px(15.3f), py(20.5f), px(18f), py(18.3f), px(18f), py(14.8f))
                path.cubicTo(px(18f), py(11f), px(12f), py(3.5f), px(12f), py(3.5f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.APPS_GRID -> {
                val r = 1.8f * u
                rect.set(px(3.5f), py(3.5f), px(10.5f), py(10.5f)); canvas.drawRoundRect(rect, r, r, strokePaint)
                rect.set(px(13.5f), py(3.5f), px(20.5f), py(10.5f)); canvas.drawRoundRect(rect, r, r, strokePaint)
                rect.set(px(3.5f), py(13.5f), px(10.5f), py(20.5f)); canvas.drawRoundRect(rect, r, r, strokePaint)
                rect.set(px(13.5f), py(13.5f), px(20.5f), py(20.5f)); canvas.drawRoundRect(rect, r, r, strokePaint)
            }
            OemIcon.TIRE -> {
                canvas.drawCircle(px(12f), py(12f), 8f * u, strokePaint)
                canvas.drawCircle(px(12f), py(12f), 3.2f * u, strokePaint)
            }
            OemIcon.CHECK -> {
                path.reset()
                path.moveTo(px(4.5f), py(12.5f))
                path.lineTo(px(9.5f), py(17.5f))
                path.lineTo(px(19.5f), py(6.5f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.BOLT -> {
                path.reset()
                path.moveTo(px(13.5f), py(2.5f))
                path.lineTo(px(5.5f), py(13f))
                path.lineTo(px(11.8f), py(13f))
                path.lineTo(px(10.5f), py(21.5f))
                path.lineTo(px(18.5f), py(11f))
                path.lineTo(px(12.2f), py(11f))
                path.close()
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.BATTERY -> {
                rect.set(px(3f), py(7f), px(19f), py(17f))
                canvas.drawRoundRect(rect, 2f * u, 2f * u, strokePaint)
                canvas.drawLine(px(21.2f), py(10.2f), px(21.2f), py(13.8f), strokePaint)
                canvas.drawLine(px(7.5f), py(12f), px(10.5f), py(12f), strokePaint)
                canvas.drawLine(px(14f), py(10.5f), px(14f), py(13.5f), strokePaint)
                canvas.drawLine(px(12.5f), py(12f), px(15.5f), py(12f), strokePaint)
            }
            OemIcon.BRAKE -> {
                canvas.drawCircle(px(12f), py(12f), 8f * u, strokePaint)
                canvas.drawLine(px(12f), py(8f), px(12f), py(13f), strokePaint)
                canvas.drawCircle(px(12f), py(16.2f), 1.1f * u, fillPaint)
            }
            OemIcon.FUEL -> {
                rect.set(px(4f), py(4f), px(14.5f), py(20f))
                canvas.drawRoundRect(rect, 2f * u, 2f * u, strokePaint)
                canvas.drawLine(px(6.5f), py(9.5f), px(12f), py(9.5f), strokePaint)
                path.reset()
                path.moveTo(px(14.5f), py(8f))
                path.lineTo(px(18f), py(8f))
                path.lineTo(px(19.5f), py(10f))
                path.lineTo(px(19.5f), py(17f))
                path.quadTo(px(19.5f), py(19f), px(17.8f), py(19f))
                path.quadTo(px(16.2f), py(19f), px(16.2f), py(17f))
                path.lineTo(px(16.2f), py(13f))
                path.lineTo(px(14.5f), py(13f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.WINDOW_DOWN -> {
                rect.set(px(4f), py(4f), px(20f), py(20f))
                canvas.drawRoundRect(rect, 2.5f * u, 2.5f * u, strokePaint)
                canvas.drawLine(px(12f), py(8f), px(12f), py(16f), strokePaint)
                path.reset()
                path.moveTo(px(8.5f), py(12.8f)); path.lineTo(px(12f), py(16.3f)); path.lineTo(px(15.5f), py(12.8f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.WINDOW_UP -> {
                rect.set(px(4f), py(4f), px(20f), py(20f))
                canvas.drawRoundRect(rect, 2.5f * u, 2.5f * u, strokePaint)
                canvas.drawLine(px(12f), py(16f), px(12f), py(8f), strokePaint)
                path.reset()
                path.moveTo(px(8.5f), py(11.2f)); path.lineTo(px(12f), py(7.7f)); path.lineTo(px(15.5f), py(11.2f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.GAUGE -> {
                canvas.drawCircle(px(12f), py(12f), 8.5f * u, strokePaint)
                canvas.drawLine(px(12f), py(12f), px(16.5f), py(8.5f), strokePaint)
                canvas.drawCircle(px(12f), py(12f), 1.5f * u, fillPaint)
            }
            OemIcon.WRENCH -> {
                path.reset()
                path.moveTo(px(14.5f), py(6.5f))
                path.lineTo(px(6f), py(15f))
                path.quadTo(px(4.5f), py(16.5f), px(6f), py(18f))
                path.quadTo(px(7.5f), py(19.5f), px(9f), py(18f))
                path.lineTo(px(17.5f), py(9.5f))
                canvas.drawPath(path, strokePaint)
                canvas.drawCircle(px(16.8f), py(7.2f), 3.3f * u, strokePaint)
            }
            OemIcon.MOUNTAIN -> {
                path.reset()
                path.moveTo(px(3f), py(19f))
                path.lineTo(px(9.5f), py(7.5f))
                path.lineTo(px(13.5f), py(13.5f))
                path.lineTo(px(16.2f), py(10f))
                path.lineTo(px(21f), py(19f))
                path.close()
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.DISC -> {
                canvas.drawCircle(px(12f), py(12f), 8.5f * u, strokePaint)
                canvas.drawCircle(px(12f), py(12f), 2.8f * u, strokePaint)
                canvas.drawLine(px(12f), py(3.5f), px(12f), py(6.5f), strokePaint)
            }
            OemIcon.SETTINGS -> {
                canvas.drawCircle(px(12f), py(12f), 3.3f * u, strokePaint)
                canvas.drawCircle(px(12f), py(12f), 6.6f * u, strokePaint)
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    canvas.drawLine(
                        px(12f + (6.6 * cos(a)).toFloat()),
                        py(12f + (6.6 * sin(a)).toFloat()),
                        px(12f + (9.6 * cos(a)).toFloat()),
                        py(12f + (9.6 * sin(a)).toFloat()),
                        strokePaint,
                    )
                }
            }
            OemIcon.PLAY -> {
                path.reset()
                path.moveTo(px(7.5f), py(5f))
                path.lineTo(px(19.5f), py(12f))
                path.lineTo(px(7.5f), py(19f))
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            OemIcon.PAUSE -> {
                rect.set(px(6f), py(5f), px(10.2f), py(19f))
                canvas.drawRoundRect(rect, 1.3f * u, 1.3f * u, fillPaint)
                rect.set(px(13.8f), py(5f), px(18f), py(19f))
                canvas.drawRoundRect(rect, 1.3f * u, 1.3f * u, fillPaint)
            }
            OemIcon.PREV -> {
                rect.set(px(5f), py(6f), px(7.6f), py(18f))
                canvas.drawRoundRect(rect, 1f * u, 1f * u, fillPaint)
                path.reset()
                path.moveTo(px(19f), py(6f))
                path.lineTo(px(9.5f), py(12f))
                path.lineTo(px(19f), py(18f))
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            OemIcon.NEXT -> {
                rect.set(px(16.4f), py(6f), px(19f), py(18f))
                canvas.drawRoundRect(rect, 1f * u, 1f * u, fillPaint)
                path.reset()
                path.moveTo(px(5f), py(6f))
                path.lineTo(px(14.5f), py(12f))
                path.lineTo(px(5f), py(18f))
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            OemIcon.HEART, OemIcon.HEART_FILLED -> {
                path.reset()
                path.moveTo(px(12f), py(20f))
                path.cubicTo(px(12f), py(20f), px(4f), py(14.6f), px(4f), py(9.2f))
                path.cubicTo(px(4f), py(6.2f), px(6.4f), py(4.2f), px(9f), py(4.2f))
                path.cubicTo(px(10.6f), py(4.2f), px(11.6f), py(5.1f), px(12f), py(6.1f))
                path.cubicTo(px(12.4f), py(5.1f), px(13.4f), py(4.2f), px(15f), py(4.2f))
                path.cubicTo(px(17.6f), py(4.2f), px(20f), py(6.2f), px(20f), py(9.2f))
                path.cubicTo(px(20f), py(14.6f), px(12f), py(20f), px(12f), py(20f))
                path.close()
                canvas.drawPath(path, if (icon == OemIcon.HEART_FILLED) fillPaint else strokePaint)
            }
            OemIcon.REPEAT, OemIcon.REPEAT_ONE -> {
                path.reset()
                path.moveTo(px(4f), py(11f))
                path.lineTo(px(4f), py(9f))
                path.quadTo(px(4f), py(6.5f), px(6.5f), py(6.5f))
                path.lineTo(px(19f), py(6.5f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(16f), py(3.8f)); path.lineTo(px(19.2f), py(6.5f)); path.lineTo(px(16f), py(9.2f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(20f), py(13f))
                path.lineTo(px(20f), py(15f))
                path.quadTo(px(20f), py(17.5f), px(17.5f), py(17.5f))
                path.lineTo(px(5f), py(17.5f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(8f), py(14.8f)); path.lineTo(px(4.8f), py(17.5f)); path.lineTo(px(8f), py(20.2f))
                canvas.drawPath(path, strokePaint)
                if (icon == OemIcon.REPEAT_ONE) {
                    canvas.drawCircle(px(12f), py(12f), 1.8f * u, fillPaint)
                }
            }
            OemIcon.SHUFFLE -> {
                path.reset()
                path.moveTo(px(4f), py(7f)); path.lineTo(px(9f), py(7f)); path.lineTo(px(15f), py(17f)); path.lineTo(px(20f), py(17f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(4f), py(17f)); path.lineTo(px(9f), py(17f)); path.lineTo(px(15f), py(7f)); path.lineTo(px(20f), py(7f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(17.2f), py(4.5f)); path.lineTo(px(20f), py(7f)); path.lineTo(px(17.2f), py(9.5f))
                canvas.drawPath(path, strokePaint)
                path.reset()
                path.moveTo(px(17.2f), py(14.5f)); path.lineTo(px(20f), py(17f)); path.lineTo(px(17.2f), py(19.5f))
                canvas.drawPath(path, strokePaint)
            }
            OemIcon.SUN_MOON -> {
                // 简约日夜半圆对比图标（左半环 + 右半实心月弧）
                canvas.drawCircle(px(12f), py(12f), 7.8f * u, strokePaint)
                rect.set(px(4.2f), py(4.2f), px(19.8f), py(19.8f))
                canvas.drawArc(rect, -90f, 180f, true, fillPaint)
            }
        }
    }
}

/** 顶栏圆角图标徽章（所有卡片统一风格） */
class OemHeaderBadge(
    ctx: Context,
    icon: OemIcon,
    sizeDp: Int = 34,
    iconDp: Int = 20,
) : FrameLayout(ctx) {

    private val iconView = OemIconView(ctx, icon)

    init {
        val sz = oemDpInt(ctx, sizeDp)
        layoutParams = LinearLayout.LayoutParams(sz, sz)
        val isz = oemDpInt(ctx, iconDp)
        addView(iconView, LayoutParams(isz, isz, Gravity.CENTER))
    }

    fun applyPalette(p: OemGlassPalette) {
        background = oemPillBg(p.accentSoft, oemDp(context, if (p.isMuse) 12 else 8))
        iconView.setColor(p.accent)
    }

    fun setIcon(icon: OemIcon) {
        iconView.setIcon(icon)
    }
}

/** 3 颗 LED 档位指示点（座椅加热/通风专用） */
class OemSeatDotsView(ctx: Context) : View(ctx) {
    private var level: Int = 0
    private var activeColor: Int = 0xFFFBBF24.toInt()
    private var inactiveColor: Int = 0x40FFFFFF
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setState(level: Int, activeColor: Int, inactiveColor: Int) {
        this.level = level.coerceIn(0, 3)
        this.activeColor = activeColor
        this.inactiveColor = inactiveColor
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = (height * 0.36f).coerceAtLeast(3f)
        val gap = r * 1.4f
        val totalW = r * 6f + gap * 2f
        var cx = (width - totalW) * 0.5f + r
        val cy = height * 0.5f
        for (i in 0 until 3) {
            paint.color = if (i < level) activeColor else inactiveColor
            canvas.drawCircle(cx, cy, r, paint)
            cx += r * 2f + gap
        }
    }
}

/** 多态彩色矢量天气图标（晴 / 多云 / 阴 / 雨 / 雪 / 夜间星月） */
class OemWeatherGraphicView(ctx: Context) : View(ctx) {
    private var skyText: String = "多云"
    private var isNightTime: Boolean = false
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()

    fun setWeather(sky: String, night: Boolean) {
        skyText = sky
        isNightTime = night
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val ox = (width - size) * 0.5f
        val oy = (height - size) * 0.5f
        val u = size / 64f
        fun px(v: Float) = ox + v * u
        fun py(v: Float) = oy + v * u

        val isRain = skyText.contains("雨")
        val isSnow = skyText.contains("雪")
        val isClear = skyText.contains("晴") && !skyText.contains("云") && !skyText.contains("阴")
        val isOvercast = skyText.contains("阴") || skyText.contains("雾") || skyText.contains("霾")

        if (isRain || isSnow) {
            // Cloud
            fillPaint.color = 0xFF94A3B8.toInt()
            drawCloud(canvas, ox, oy, u, yOffset = -4f)
            if (isRain) {
                strokePaint.color = 0xFF38BDF8.toInt()
                strokePaint.strokeWidth = 3.2f * u
                canvas.drawLine(px(22f), py(44f), px(19f), py(53f), strokePaint)
                canvas.drawLine(px(33f), py(44f), px(30f), py(55f), strokePaint)
                canvas.drawLine(px(44f), py(44f), px(41f), py(53f), strokePaint)
            } else {
                fillPaint.color = 0xFFE0F2FE.toInt()
                canvas.drawCircle(px(22f), py(49f), 2.8f * u, fillPaint)
                canvas.drawCircle(px(33f), py(52f), 2.8f * u, fillPaint)
                canvas.drawCircle(px(44f), py(49f), 2.8f * u, fillPaint)
            }
            return
        }

        if (isClear) {
            if (isNightTime) {
                // True transparent crescent moon via Path.Op.DIFFERENCE (works cleanly in both Day & Night UI!)
                val outerMoon = Path().apply { addCircle(px(30f), py(33f), 15.5f * u, Path.Direction.CW) }
                val cutout = Path().apply { addCircle(px(38f), py(26f), 13.5f * u, Path.Direction.CW) }
                outerMoon.op(cutout, Path.Op.DIFFERENCE)
                val dayUi = !oemIsNight(context)
                fillPaint.color = if (dayUi) 0xFFF59E0B.toInt() else 0xFFFDE047.toInt()
                canvas.drawPath(outerMoon, fillPaint)
                fillPaint.color = if (dayUi) 0xFFF59E0B.toInt() else 0xFFE0F2FE.toInt()
                canvas.drawCircle(px(48f), py(18f), 2.6f * u, fillPaint)
                canvas.drawCircle(px(53f), py(31f), 2.0f * u, fillPaint)
            } else {
                // Bright sun + rays
                fillPaint.color = 0xFFF59E0B.toInt()
                canvas.drawCircle(px(32f), py(32f), 13.5f * u, fillPaint)
                strokePaint.color = 0xFFFBBF24.toInt()
                strokePaint.strokeWidth = 3.2f * u
                for (i in 0 until 8) {
                    val a = Math.toRadians(i * 45.0)
                    canvas.drawLine(
                        px(32f + (18.5 * cos(a)).toFloat()),
                        py(32f + (18.5 * sin(a)).toFloat()),
                        px(32f + (24.0 * cos(a)).toFloat()),
                        py(32f + (24.0 * sin(a)).toFloat()),
                        strokePaint,
                    )
                }
            }
            return
        }

        if (isOvercast) {
            fillPaint.color = 0xFF94A3B8.toInt()
            drawCloud(canvas, ox, oy, u, yOffset = 2f)
            return
        }

        // Default: Partly cloudy (Sun + Cloud)
        fillPaint.color = 0xFFFBBF24.toInt()
        canvas.drawCircle(px(42f), py(22f), 10.5f * u, fillPaint)
        strokePaint.color = 0xFFFBBF24.toInt()
        strokePaint.strokeWidth = 2.6f * u
        canvas.drawLine(px(42f), py(5f), px(42f), py(8.5f), strokePaint)
        canvas.drawLine(px(55.5f), py(22f), px(59f), py(22f), strokePaint)
        canvas.drawLine(px(51.5f), py(12.5f), px(54f), py(10f), strokePaint)
        fillPaint.color = 0xFFE2E8F0.toInt()
        drawCloud(canvas, ox, oy, u, yOffset = 4f)
    }

    private fun drawCloud(canvas: Canvas, ox: Float, oy: Float, u: Float, yOffset: Float) {
        fun px(v: Float) = ox + v * u
        fun py(v: Float) = oy + (v + yOffset) * u
        path.reset()
        canvas.drawCircle(px(23f), py(34f), 10.5f * u, fillPaint)
        canvas.drawCircle(px(35f), py(29f), 12.5f * u, fillPaint)
        canvas.drawCircle(px(46f), py(35f), 9.5f * u, fillPaint)
        canvas.drawRect(px(22f), py(34f), px(46f), py(44.5f), fillPaint)
    }
}

/** 简约主题色指针小表盘（时钟天气 1×2 右侧视觉锚点） */
class OemMiniClockDialView(ctx: Context) : View(ctx) {
    private var ringColor: Int = 0x30FFFFFF
    private var handColor: Int = 0xFFF5F7FA.toInt()
    private var accentColor: Int = 0xFF3E6AE1.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val oval = RectF()

    fun applyPalette(p: OemGlassPalette) {
        ringColor = p.border
        handColor = p.textMain
        accentColor = p.accent
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = size * 0.44f

        paint.color = ringColor
        paint.strokeWidth = (size * 0.045f).coerceAtLeast(2f)
        canvas.drawCircle(cx, cy, r, paint)

        val cal = Calendar.getInstance()
        val hour = cal.get(Calendar.HOUR)
        val min = cal.get(Calendar.MINUTE)

        oval.set(cx - r, cy - r, cx + r, cy + r)
        paint.color = accentColor
        paint.strokeWidth = (size * 0.055f).coerceAtLeast(2.5f)
        val sweep = (min / 60f) * 360f
        canvas.drawArc(oval, -90f, sweep.coerceAtLeast(25f), false, paint)

        // Hour hand
        val hAngle = Math.toRadians(((hour % 12) + min / 60.0) * 30.0 - 90.0)
        paint.color = handColor
        paint.strokeWidth = (size * 0.06f).coerceAtLeast(2.5f)
        canvas.drawLine(cx, cy, cx + (r * 0.50 * cos(hAngle)).toFloat(), cy + (r * 0.50 * sin(hAngle)).toFloat(), paint)

        // Minute hand
        val mAngle = Math.toRadians(min * 6.0 - 90.0)
        paint.color = accentColor
        paint.strokeWidth = (size * 0.045f).coerceAtLeast(2f)
        canvas.drawLine(cx, cy, cx + (r * 0.72 * cos(mAngle)).toFloat(), cy + (r * 0.72 * sin(mAngle)).toFloat(), paint)

        fill.color = accentColor
        canvas.drawCircle(cx, cy, (size * 0.065f).coerceAtLeast(3f), fill)
    }
}

/** 圆角胶囊进度条（替代系统默认 2px 细线 ProgressBar） */
class OemPillProgressBar(ctx: Context) : View(ctx) {
    var max: Int = 100
    var progress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, max.coerceAtLeast(1))
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    private var trackColor: Int = 0x24FFFFFF
    private var fillColor: Int = 0xFF3E6AE1.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setColors(track: Int, fill: Int) {
        trackColor = track
        fillColor = fill
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = h * 0.5f
        paint.color = trackColor
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, paint)

        val frac = if (max > 0) (progress.toFloat() / max.toFloat()).coerceIn(0f, 1f) else 0f
        if (frac > 0.005f) {
            val fw = (w * frac).coerceAtLeast(h)
            paint.color = fillColor
            rect.set(0f, 0f, fw.coerceAtMost(w), h)
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}

/** 3 柱音频律动均衡器（音乐卡片播放态视觉图标） */
class OemEqBarsView(ctx: Context) : View(ctx) {
    private var playing: Boolean = false
    private var barColor: Int = 0xFF3E6AE1.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setState(playing: Boolean, color: Int) {
        this.playing = playing
        this.barColor = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        paint.color = barColor
        val barW = w / 5f
        val heights = if (playing) floatArrayOf(0.68f, 1.0f, 0.52f) else floatArrayOf(0.32f, 0.45f, 0.32f)
        for (i in 0 until 3) {
            val left = i * (barW * 2f)
            val bh = h * heights[i]
            rect.set(left, h - bh, left + barW, h)
            canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, paint)
        }
    }
}
