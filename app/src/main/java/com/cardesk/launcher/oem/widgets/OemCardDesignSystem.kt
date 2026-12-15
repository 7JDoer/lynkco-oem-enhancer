package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Design
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 全套 7 张桌面卡片统一磨砂玻璃视觉规范 + 矢量图标绘制组件。
 *
 * 覆盖：
 * - 快捷车控 / 时钟天气 / 快捷应用 / 音乐歌词
 * - 车辆状态 / 续航与能耗 / 车内环境与车控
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
) {
    companion object {
        val NIGHT = OemGlassPalette(
            cardBg = 0xE41A1F29.toInt(),
            softBg = 0xEC262D3B.toInt(),
            border = 0x1EFFFFFF,
            divider = 0x18FFFFFF,
            textMain = 0xFFF5F7FA.toInt(),
            textSub = 0xFFB4BFCE.toInt(),
            accent = 0xFF00B8A0.toInt(),
            accentSoft = 0x2E00B8A0,
            accentBorder = 0xB800B8A0.toInt(),
            warm = 0xFFFBBF24.toInt(),
            warmSoft = 0x2EF59E0B,
            warmBorder = 0xB8F59E0B.toInt(),
            cool = 0xFF38BDF8.toInt(),
            coolSoft = 0x2E38BDF8,
            coolBorder = 0xB838BDF8.toInt(),
            danger = 0xFFEF4444.toInt(),
            carBody = 0xFF2C3748.toInt(),
            carGlass = 0xFF121A26.toInt(),
            carStroke = 0x3DFFFFFF,
        )

        val DAY = OemGlassPalette(
            cardBg = 0xEAFFFFFF.toInt(),
            softBg = 0xF5F1F5F9.toInt(),
            border = 0x180F172A,
            divider = 0x140F172A,
            textMain = 0xFF18202A.toInt(),
            textSub = 0xFF475569.toInt(),
            accent = 0xFF009B86.toInt(),
            accentSoft = 0x2200A892,
            accentBorder = 0xA600A892.toInt(),
            warm = 0xFFD97706.toInt(),
            warmSoft = 0x22D97706,
            warmBorder = 0x99D97706.toInt(),
            cool = 0xFF0284C7.toInt(),
            coolSoft = 0x200284C7,
            coolBorder = 0x960284C7.toInt(),
            danger = 0xFFDC2626.toInt(),
            carBody = 0xFFDCE5EF.toInt(),
            carGlass = 0xFF64748B.toInt(),
            carStroke = 0x380F172A,
        )

        fun of(night: Boolean): OemGlassPalette = if (night) NIGHT else DAY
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

fun oemPillBg(fill: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radius
    }

fun oemText(ctx: Context, label: String, sp: Float, bold: Boolean = false): TextView =
    TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_PX, oemSp(ctx, sp))
        if (bold) typeface = Typeface.DEFAULT_BOLD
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
        background = oemPillBg(p.accentSoft, oemDp(context, 10))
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

/** 简约领克青指针小表盘（时钟天气 1×2 右侧视觉锚点） */
class OemMiniClockDialView(ctx: Context) : View(ctx) {
    private var ringColor: Int = 0x30FFFFFF
    private var handColor: Int = 0xFFF5F7FA.toInt()
    private var accentColor: Int = 0xFF00B8A0.toInt()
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
    private var fillColor: Int = 0xFF00B8A0.toInt()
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
    private var barColor: Int = 0xFF00B8A0.toInt()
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
