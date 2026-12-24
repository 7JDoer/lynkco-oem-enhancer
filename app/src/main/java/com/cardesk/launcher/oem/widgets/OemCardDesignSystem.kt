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
 * Neon 统一视觉风格（融合原「灵动」的 1px 顶部微高光、连续柔和圆角与弹性触感，以及原「极简」的克制哑光矿石实底）。
 */
enum class OemUiStyle(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    MUSE_FLOW(
        id = "neon",
        label = "Neon",
        subtitle = "哑光矿石实底 · 顶部 1px 微高光 · 柔和胶囊与弹性触感",
    ),
    ;

    companion object {
        @Suppress("UNUSED_PARAMETER")
        fun fromId(id: String?): OemUiStyle = MUSE_FLOW
    }
}

/**
 * Neon 3.0 纯夜座舱精选 3 套激光点缀主题色（严格遵循 ≤ 2% 强调面积纪律，全套纯夜防眩光）。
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
    VOLT(
        id = "volt",
        label = "极夜萤绿",
        subtitle = "默认 · 夜视高识别荧光绿",
        swatchNight = 0xFF2EE66B.toInt(),
        swatchDay = 0xFF2EE66B.toInt(),
        previewBgNight = 0xFF0E1414.toInt(),
        previewBgDay = 0xFF0E1414.toInt(),
    ),
    AMBER(
        id = "amber",
        label = "琥珀流金",
        subtitle = "暖色系 · 领克赛道流金黄",
        swatchNight = 0xFFF5B731.toInt(),
        swatchDay = 0xFFF5B731.toInt(),
        previewBgNight = 0xFF141312.toInt(),
        previewBgDay = 0xFF141312.toInt(),
    ),
    GLACIER(
        id = "glacier",
        label = "冰川冷青",
        subtitle = "冷色系 · 北欧极夜冰川青",
        swatchNight = 0xFF38BDF8.toInt(),
        swatchDay = 0xFF38BDF8.toInt(),
        previewBgNight = 0xFF0E131B.toInt(),
        previewBgDay = 0xFF0E131B.toInt(),
    ),
    ;

    companion object {
        fun fromId(id: String?): OemColorTheme = when (id?.trim()?.lowercase()) {
            "volt" -> VOLT
            "amber", "warm", "ember" -> AMBER
            "glacier", "cobalt", "muse", "cyan" -> GLACIER
            else -> VOLT
        }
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
    var theme: OemColorTheme = OemColorTheme.VOLT
        private set

    @Volatile
    var version: Int = 1
        private set

    @Volatile
    private var loaded: Boolean = false

    val isMuse: Boolean get() = true
    val isTesla: Boolean get() = false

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
    val accentInk: Int = 0xFF04150B.toInt(),
    val cardBgEnd: Int = 0xF70D1017.toInt(),
    val vehicleBg: Int = 0xF711151D.toInt(),
    val titaniumTop: Int = 0xFF242C3C.toInt(),
    val titaniumBottom: Int = 0xFF19202D.toInt(),
    val titaniumRim: Int = 0x2BFFFFFF,
    val keycapTop: Int = 0xFF161B25.toInt(),
    val keycapBottom: Int = 0xFF10141C.toInt(),
    val selectedNeutralBg: Int = 0xFF1D2432.toInt(),
    val unselectedRowBg: Int = 0xFF12161F.toInt(),
    val uiStyle: OemUiStyle = OemUiStyle.MUSE_FLOW,
    val colorTheme: OemColorTheme = OemColorTheme.VOLT,
    val night: Boolean = true,
) {
    val isMuse: Boolean get() = true
    val isTesla: Boolean get() = false
    val cardRadiusDp: Int get() = 20
    val tileRadiusDp: Int get() = 16
    val buttonRadiusDp: Int get() = 14
    val pillRadiusDp: Int get() = 999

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
        val DAY: OemGlassPalette get() = of(night = true)

        /**
         * Neon 3.0 方案 D V4 纯夜曜石钛灰调色板：
         * - 统一 `#080A0F` 深空背景、`#141922 → #0D1017` L1 光学曜石面板、`#11151D` 车况微中枢、
         *   `#242C3C → #19202D` 拉丝石墨钛灰主琴键、`#1D2432` 无干扰高辨识选中面；
         * - 切换主题仅切换 ≤ 2% 的激光点缀色（萤绿 `#2EE66B` / 流金 `#F5B731` / 冰青 `#38BDF8`）。
         */
        @Suppress("UNUSED_PARAMETER")
        fun of(
            night: Boolean = true,
            theme: OemColorTheme = OemThemeConfig.theme,
            style: OemUiStyle = OemThemeConfig.style,
        ): OemGlassPalette {
            val accent: Int
            val accentSoft: Int
            val accentBorder: Int
            val accentInk: Int
            when (theme) {
                OemColorTheme.VOLT -> {
                    accent = 0xFF2EE66B.toInt()
                    accentSoft = 0x242EE66B
                    accentBorder = 0x8F2EE66B.toInt()
                    accentInk = 0xFF04160A.toInt()
                }
                OemColorTheme.AMBER -> {
                    accent = 0xFFF5B731.toInt()
                    accentSoft = 0x24F5B731
                    accentBorder = 0x94F5B731.toInt()
                    accentInk = 0xFF1A1102.toInt()
                }
                OemColorTheme.GLACIER -> {
                    accent = 0xFF38BDF8.toInt()
                    accentSoft = 0x2438BDF8
                    accentBorder = 0x9438BDF8.toInt()
                    accentInk = 0xFF04141F.toInt()
                }
            }
            return OemGlassPalette(
                cardBg = 0xF5131821.toInt(),
                cardBgEnd = 0xF70D1017.toInt(),
                vehicleBg = 0xF711151D.toInt(),
                softBg = 0xF4151A24.toInt(),
                elevatedBg = 0xF81D2432.toInt(),
                canvasBg = 0xFF080A0F.toInt(),
                canvasBgEnd = 0xFF0A0D14.toInt(),
                border = 0x10FFFFFF,
                divider = 0x12FFFFFF,
                specularRim = 0x1BFFFFFF,
                textMain = 0xFFF8FAFC.toInt(),
                textSub = 0xFF94A3B8.toInt(),
                textMuted = 0xFF64748B.toInt(),
                accent = accent,
                accentSoft = accentSoft,
                accentBorder = accentBorder,
                accentInk = accentInk,
                warm = 0xFFF59E0B.toInt(),
                warmSoft = 0x26F59E0B,
                warmBorder = 0xA6F59E0B.toInt(),
                cool = 0xFF38BDF8.toInt(),
                coolSoft = 0x2438BDF8,
                coolBorder = 0xA038BDF8.toInt(),
                danger = 0xFFF43F5E.toInt(),
                dangerSoft = 0x28F43F5E,
                dangerBorder = 0xB8F43F5E.toInt(),
                ok = accent,
                okSoft = accentSoft,
                okBorder = accentBorder,
                carBody = 0xFF282F3B.toInt(),
                carGlass = 0xFF0F131B.toInt(),
                carStroke = 0x2EFFFFFF,
                uiStyle = style,
                colorTheme = theme,
                night = true,
            )
        }
    }
}

@Suppress("UNUSED_PARAMETER")
fun oemIsNight(ctx: Context): Boolean = true

fun oemScale(ctx: Context): Float {
    val w = ctx.resources.displayMetrics.widthPixels
    return if (w > 0) (w / Design.W).coerceIn(0.6f, 1.5f) else 1f
}

fun oemDp(ctx: Context, v: Int): Float = v * oemScale(ctx)
fun oemDp(ctx: Context, v: Float): Float = v * oemScale(ctx)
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
 * 方案 D V4 L1 光学曜石渐变面板（`#141922 → #0D1017` + 顶部 1px 受光边，零灰白实线描边，60fps 零模糊开销）。
 */
fun oemObsidianPanelBg(
    ctx: Context,
    p: OemGlassPalette,
    radiusDp: Int = 20,
    topColor: Int = p.cardBg,
    bottomColor: Int = p.cardBgEnd,
    rimColor: Int = p.specularRim,
): Drawable {
    val radius = oemDp(ctx, radiusDp)
    val base = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(topColor, bottomColor),
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setStroke(oemDpInt(ctx, 1).coerceAtLeast(1), p.border)
    }
    if (rimColor == 0) return base
    val rim = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(0x00000000, rimColor, 0x00000000),
    )
    val layer = LayerDrawable(arrayOf(base, rim))
    val insetX = oemDpInt(ctx, (radiusDp * 0.75f).toInt().coerceAtLeast(12))
    val strokePx = oemDpInt(ctx, 1).coerceAtLeast(1)
    layer.setLayerInset(1, insetX, strokePx, insetX, 0)
    layer.setLayerGravity(1, Gravity.TOP)
    layer.setLayerHeight(1, strokePx)
    return layer
}

/**
 * 方案 D V4 雕塑石墨钛灰琴键 / 2×2 触感键帽材质：
 * - [primary] = `true`（主播放/暂停琴键、主行动按钮）：提亮一阶拉丝石墨钛灰 `#242C3C → #19202D` + 17% 顶受光亮边；
 * - [primary] = `false`（上/下曲辅键、2×2 快捷物理键帽）：内敛深钛 `#161B25 → #10141C` + 细腻顶受光边。
 */
fun oemTitaniumKeyBg(
    ctx: Context,
    p: OemGlassPalette,
    primary: Boolean = false,
    radiusDp: Int = 14,
): Drawable {
    val radius = oemDp(ctx, radiusDp)
    val top = if (primary) p.titaniumTop else p.keycapTop
    val bottom = if (primary) p.titaniumBottom else p.keycapBottom
    val stroke = if (primary) 0x22FFFFFF else 0x13FFFFFF
    val rimColor = if (primary) p.titaniumRim else 0x18FFFFFF
    val base = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(top, bottom),
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setStroke(oemDpInt(ctx, 1).coerceAtLeast(1), stroke)
    }
    val rim = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(0x00000000, rimColor, 0x00000000),
    )
    val layer = LayerDrawable(arrayOf(base, rim))
    val insetX = oemDpInt(ctx, (radiusDp * 0.7f).toInt().coerceAtLeast(10))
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
    FAST_REWIND,
    FAST_FORWARD,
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
            OemIcon.FAST_REWIND -> {
                // 播客模式快退双三角（⏪，不写死秒数，由手机端小宇宙/播客应用自行按步长后退）
                path.reset()
                path.moveTo(px(11.6f), py(6.2f))
                path.lineTo(px(3.8f), py(12f))
                path.lineTo(px(11.6f), py(17.8f))
                path.close()
                canvas.drawPath(path, fillPaint)
                path.reset()
                path.moveTo(px(19.8f), py(6.2f))
                path.lineTo(px(12.0f), py(12f))
                path.lineTo(px(19.8f), py(17.8f))
                path.close()
                canvas.drawPath(path, fillPaint)
            }
            OemIcon.FAST_FORWARD -> {
                // 播客模式快进双三角（⏩，不写死秒数，由手机端小宇宙/播客应用自行按步长前进）
                path.reset()
                path.moveTo(px(4.2f), py(6.2f))
                path.lineTo(px(12.0f), py(12f))
                path.lineTo(px(4.2f), py(17.8f))
                path.close()
                canvas.drawPath(path, fillPaint)
                path.reset()
                path.moveTo(px(12.4f), py(6.2f))
                path.lineTo(px(20.2f), py(12f))
                path.lineTo(px(12.4f), py(17.8f))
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

/**
 * 蓝牙 / 播客无封面时的专属黑胶声学同心波纹徽章（彻底替代旧版像关机键的单圆圈缺省图）。
 */
class OemVinylAcousticEmblemView(ctx: Context) : View(ctx) {
    private var accentColor: Int = 0xFF2EE66B.toInt()
    private var playing: Boolean = false
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val centerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF151B26.toInt()
    }
    private val arcRect = RectF()
    private val barRect = RectF()

    fun setState(accent: Int, isPlaying: Boolean) {
        if (accentColor != accent || playing != isPlaying) {
            accentColor = accent
            playing = isPlaying
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val cx = width * 0.5f
        val cy = height * 0.5f
        val u = size / 100f

        // 3 圈精密声学同心纹理
        ringPaint.strokeWidth = (1.1f * u).coerceAtLeast(1f)
        ringPaint.color = 0x18FFFFFF
        canvas.drawCircle(cx, cy, 41f * u, ringPaint)
        ringPaint.color = 0x13FFFFFF
        canvas.drawCircle(cx, cy, 32f * u, ringPaint)
        ringPaint.color = 0x1FFFFFFF
        canvas.drawCircle(cx, cy, 22.5f * u, ringPaint)

        // 顶部点缀色声学雷达掠弧
        ringPaint.strokeWidth = (1.7f * u).coerceAtLeast(1.4f)
        ringPaint.color = (accentColor and 0x00FFFFFF) or (if (playing) 0xA8000000.toInt() else 0x55000000)
        val rArc = 32f * u
        arcRect.set(cx - rArc, cy - rArc, cx + rArc, cy + rArc)
        canvas.drawArc(arcRect, -132f, 84f, false, ringPaint)

        // 中心深曜石圆芯 + 4 柱激光声波
        canvas.drawCircle(cx, cy, 15.5f * u, centerFill)
        ringPaint.strokeWidth = (1f * u).coerceAtLeast(1f)
        ringPaint.color = (accentColor and 0x00FFFFFF) or 0x45000000
        canvas.drawCircle(cx, cy, 15.5f * u, ringPaint)

        barPaint.color = accentColor
        val heights = if (playing) floatArrayOf(8f, 15f, 11.5f, 6.5f) else floatArrayOf(5.5f, 10f, 8f, 5f)
        val barW = (2.2f * u).coerceAtLeast(1.6f)
        val gap = (2.2f * u).coerceAtLeast(1.6f)
        val totalW = barW * 4f + gap * 3f
        var bx = cx - totalW * 0.5f
        for (i in 0 until 4) {
            val bh = heights[i] * u
            barRect.set(bx, cy - bh * 0.5f, bx + barW, cy + bh * 0.5f)
            canvas.drawRoundRect(barRect, barW * 0.5f, barW * 0.5f, barPaint)
            bx += barW + gap
        }
    }
}

/**
 * 方案 D V4 右下 `2×2` 统一双色（冷白外骨架 `#E6ECF5` + 主题点缀色核心笔画）车规线性图标。
 */
enum class OemDuotoneKind {
    CARPLAY_IPHONE,
    NEON_SLIDERS,
    WINDOW_VENT,
    WINDOW_CLOSE_ALL,
    FRONT_DEFROST,
}

class OemDuotoneShortcutIconView(
    ctx: Context,
    private var kind: OemDuotoneKind,
) : View(ctx) {
    private var structureColor: Int = 0xFFE6ECF5.toInt()
    private var accentColor: Int = 0xFF2EE66B.toInt()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val path = Path()
    private val rect = RectF()

    fun setColors(structure: Int, accent: Int) {
        if (structureColor != structure || accentColor != accent) {
            structureColor = structure
            accentColor = accent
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
        val sw = (1.85f * u).coerceAtLeast(1.6f)
        strokePaint.strokeWidth = sw
        fun px(v: Float) = ox + v * u
        fun py(v: Float) = oy + v * u

        when (kind) {
            OemDuotoneKind.CARPLAY_IPHONE -> {
                // 冷白 iPhone 圆角机身 + 顶部灵动岛
                strokePaint.color = structureColor
                rect.set(px(5.2f), py(2.3f), px(16.8f), py(21.7f))
                canvas.drawRoundRect(rect, 2.8f * u, 2.8f * u, strokePaint)
                canvas.drawLine(px(9.6f), py(5.0f), px(12.4f), py(5.0f), strokePaint)

                // 点缀色核心：CarPlay 投屏播放三角 + 右侧无线连接声波弧
                fillPaint.color = accentColor
                path.reset()
                path.moveTo(px(9.5f), py(10.0f))
                path.lineTo(px(13.6f), py(12.6f))
                path.lineTo(px(9.5f), py(15.2f))
                path.close()
                canvas.drawPath(path, fillPaint)

                strokePaint.color = accentColor
                rect.set(px(14.8f), py(8.5f), px(21.2f), py(15.5f))
                canvas.drawArc(rect, -42f, 84f, false, strokePaint)
            }

            OemDuotoneKind.NEON_SLIDERS -> {
                // 冷白双层调校滑轨
                strokePaint.color = structureColor
                canvas.drawLine(px(3.5f), py(8.2f), px(6.8f), py(8.2f), strokePaint)
                canvas.drawLine(px(13.2f), py(8.2f), px(20.5f), py(8.2f), strokePaint)
                canvas.drawLine(px(3.5f), py(15.8f), px(10.8f), py(15.8f), strokePaint)
                canvas.drawLine(px(17.2f), py(15.8f), px(20.5f), py(15.8f), strokePaint)

                // 点缀色双枚精调滑块圆环
                strokePaint.color = accentColor
                canvas.drawCircle(px(10.0f), py(8.2f), 2.5f * u, strokePaint)
                canvas.drawCircle(px(14.0f), py(15.8f), 2.5f * u, strokePaint)
            }

            OemDuotoneKind.WINDOW_VENT -> {
                // 冷白车门窗框梯形外轮廓
                strokePaint.color = structureColor
                path.reset()
                path.moveTo(px(3.8f), py(11.5f))
                path.lineTo(px(7.4f), py(5.5f))
                path.lineTo(px(18.6f), py(5.5f))
                path.lineTo(px(20.2f), py(11.5f))
                path.lineTo(px(20.2f), py(19.2f))
                path.lineTo(px(3.8f), py(19.2f))
                path.close()
                canvas.drawPath(path, strokePaint)

                // 点缀色微降玻璃上沿与柔和透气气流线
                strokePaint.color = accentColor
                canvas.drawLine(px(6.5f), py(12.2f), px(17.5f), py(12.2f), strokePaint)
                path.reset()
                path.moveTo(px(8.0f), py(8.8f))
                path.quadTo(px(10.6f), py(7.4f), px(12.8f), py(8.8f))
                path.quadTo(px(14.8f), py(10.0f), px(16.8f), py(8.6f))
                canvas.drawPath(path, strokePaint)
            }

            OemDuotoneKind.WINDOW_CLOSE_ALL -> {
                // 冷白车窗+顶棚闭合外轮廓
                strokePaint.color = structureColor
                path.reset()
                path.moveTo(px(3.8f), py(11.5f))
                path.lineTo(px(7.4f), py(5.5f))
                path.lineTo(px(18.6f), py(5.5f))
                path.lineTo(px(20.2f), py(11.5f))
                path.lineTo(px(20.2f), py(19.2f))
                path.lineTo(px(3.8f), py(19.2f))
                path.close()
                canvas.drawPath(path, strokePaint)

                // 点缀色核心：顶部天窗封顶亮线 + 向上升窗闭合箭头
                strokePaint.color = accentColor
                canvas.drawLine(px(8.2f), py(5.5f), px(17.6f), py(5.5f), strokePaint)
                canvas.drawLine(px(12.2f), py(16.4f), px(12.2f), py(9.2f), strokePaint)
                path.reset()
                path.moveTo(px(9.2f), py(12.2f))
                path.lineTo(px(12.2f), py(9.0f))
                path.lineTo(px(15.2f), py(12.2f))
                canvas.drawPath(path, strokePaint)
            }

            OemDuotoneKind.FRONT_DEFROST -> {
                // 冷白前挡风弧形扇面
                strokePaint.color = structureColor
                path.reset()
                path.moveTo(px(3.4f), py(14.5f))
                path.lineTo(px(6.0f), py(6.2f))
                path.quadTo(px(12.0f), py(4.2f), px(18.0f), py(6.2f))
                path.lineTo(px(20.6f), py(14.5f))
                path.quadTo(px(12.0f), py(12.8f), px(3.4f), py(14.5f))
                path.close()
                canvas.drawPath(path, strokePaint)

                // 点缀色三道上升除雾热气流
                strokePaint.color = accentColor
                for (wx in floatArrayOf(8.2f, 12.0f, 15.8f)) {
                    path.reset()
                    path.moveTo(px(wx), py(19.8f))
                    path.quadTo(px(wx + 1.1f), py(17.4f), px(wx), py(15.2f))
                    path.quadTo(px(wx - 1.1f), py(13.0f), px(wx), py(10.6f))
                    canvas.drawPath(path, strokePaint)
                }
            }
        }
    }
}

/**
 * 车况微中枢右上角极简 `1.75dp` 线性天气矢量图标（晴 / 多云 / 阴 / 雨 / 雪）。
 */
class OemMinimalWeatherGlyphView(ctx: Context) : View(ctx) {
    private var skyText: String = "多云"
    private var strokeColor: Int = 0xFFCBD5E1.toInt()
    private var accentColor: Int = 0xFF2EE66B.toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val rect = RectF()

    fun setState(sky: String, stroke: Int, accent: Int) {
        if (skyText != sky || strokeColor != stroke || accentColor != accent) {
            skyText = sky
            strokeColor = stroke
            accentColor = accent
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
        paint.strokeWidth = (1.75f * u).coerceAtLeast(1.4f)
        fun px(v: Float) = ox + v * u
        fun py(v: Float) = oy + v * u

        val isRain = skyText.contains("雨")
        val isSnow = skyText.contains("雪")
        val isClear = skyText.contains("晴") && !skyText.contains("云") && !skyText.contains("阴")

        if (isClear) {
            paint.color = accentColor
            canvas.drawCircle(px(12f), py(12f), 4.4f * u, paint)
            paint.color = strokeColor
            for (i in 0 until 8) {
                val a = Math.toRadians(i * 45.0)
                canvas.drawLine(
                    px(12f + (6.8 * cos(a)).toFloat()),
                    py(12f + (6.8 * sin(a)).toFloat()),
                    px(12f + (9.0 * cos(a)).toFloat()),
                    py(12f + (9.0 * sin(a)).toFloat()),
                    paint,
                )
            }
            return
        }

        // Cloud contour
        paint.color = strokeColor
        path.reset()
        path.moveTo(px(6.8f), py(16.8f))
        path.cubicTo(px(4.2f), py(16.8f), px(3.0f), py(14.8f), px(3.5f), py(12.6f))
        path.cubicTo(px(3.9f), py(10.8f), px(5.6f), py(9.8f), px(7.2f), py(10.0f))
        path.cubicTo(px(8.2f), py(7.2f), px(11.4f), py(6.2f), px(13.8f), py(7.8f))
        path.cubicTo(px(15.2f), py(8.7f), px(15.9f), py(10.2f), px(16.1f), py(11.3f))
        path.cubicTo(px(18.4f), py(11.3f), px(20.2f), py(12.9f), px(20.0f), py(15.0f))
        path.cubicTo(px(19.8f), py(16.2f), px(18.5f), py(16.8f), px(17.0f), py(16.8f))
        path.close()
        canvas.drawPath(path, paint)

        if (isRain) {
            paint.color = accentColor
            canvas.drawLine(px(8.5f), py(19.0f), px(7.3f), py(21.4f), paint)
            canvas.drawLine(px(12.5f), py(19.0f), px(11.3f), py(21.4f), paint)
            canvas.drawLine(px(16.3f), py(19.0f), px(15.1f), py(21.4f), paint)
        } else if (isSnow) {
            paint.color = accentColor
            canvas.drawPoint(px(8.5f), py(20.2f), paint)
            canvas.drawPoint(px(12.5f), py(20.8f), paint)
            canvas.drawPoint(px(16.3f), py(20.2f), paint)
        } else if (!skyText.contains("阴") && !skyText.contains("雾")) {
            // Subtle upper-right sun arc for partly cloudy
            paint.color = accentColor
            rect.set(px(13.0f), py(4.2f), px(19.6f), py(10.8f))
            canvas.drawArc(rect, -110f, 155f, false, paint)
        }
    }
}

/**
 * 方案 D V4 全宽激光进度条（细锐 3.5~4dp 轨道 + 主题点缀色激光填充 + 发光圆点定位头）。
 */
class OemLaserProgressBar(ctx: Context) : View(ctx) {
    var max: Int = 1000
    var progress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, max.coerceAtLeast(1))
            if (field != clamped) {
                field = clamped
                invalidate()
            }
        }
    private var trackColor: Int = 0x1AFFFFFF
    private var accentColor: Int = 0xFF2EE66B.toInt()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    fun setColors(track: Int, accent: Int) {
        if (trackColor != track || accentColor != accent) {
            trackColor = track
            accentColor = accent
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val barH = (oemDp(context, 4)).coerceAtMost(h * 0.42f).coerceAtLeast(2.5f)
        val cy = h * 0.5f
        val thumbR = (barH * 1.15f).coerceAtLeast(3.5f)
        val left = thumbR
        val right = (w - thumbR).coerceAtLeast(left + 1f)
        val span = right - left

        trackPaint.color = trackColor
        rect.set(left, cy - barH * 0.5f, right, cy + barH * 0.5f)
        canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, trackPaint)

        val frac = if (max > 0) (progress.toFloat() / max.toFloat()).coerceIn(0f, 1f) else 0f
        if (frac > 0.002f) {
            val fx = left + span * frac
            fillPaint.color = accentColor
            rect.set(left, cy - barH * 0.5f, fx.coerceAtLeast(left + barH), cy + barH * 0.5f)
            canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, fillPaint)

            haloPaint.color = (accentColor and 0x00FFFFFF) or 0x42000000
            canvas.drawCircle(fx, cy, thumbR * 1.65f, haloPaint)
            canvas.drawCircle(fx, cy, thumbR, fillPaint)
        }
    }
}
