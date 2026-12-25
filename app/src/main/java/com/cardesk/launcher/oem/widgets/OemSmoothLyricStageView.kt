package com.cardesk.launcher.oem.widgets

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.animation.PathInterpolator
import com.cardesk.launcher.core.media.LyricLine
import com.cardesk.launcher.core.media.LyricTimeline
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Neon 桌面双屏平滑阻尼纵向滚动歌词舞台（零闪烁、零重排、空闲态 0% CPU）：
 * - 全量歌词行按聚焦字号（[focusSp]）一次性构建并缓存 [StaticLayout]，滚动期间 0 对象分配、0 断词跳行；
 * - 换行时通过 `310ms` 阻尼缓出曲线（`CubicBezier(0.22, 1, 0.36, 1)`）连续插值 `animCenterIndex`：
 *   上一句平滑上移并退火至邻行字号/次级灰，新一句从下方平滑升入视觉中心并放大点亮为纯白；
 * - 左侧 `4dp` 激光聚焦短线随当前句行高自适应呼吸过渡，上下 `14%` 边缘自带光学柔化渐隐。
 */
class OemSmoothLyricStageView(
    context: Context,
    private val focusSp: Float,
    private val nearSp: Float,
    private val farSp: Float,
    indentDp: Float = 20f,
    lineGapDp: Float = 20f,
) : View(context) {

    private val unitScale: Float = oemScale(context)

    private val indentPx: Float = oemDp(context, indentDp)
    private val lineGapPx: Float = oemDp(context, lineGapDp)
    private val laserBarWidthPx: Float = oemDp(context, 4f)
    private val laserBarRadiusPx: Float = oemDp(context, 99f)
    private val laserBarInsetPx: Float = oemDp(context, 4f)
    private val lineSpacingExtraPx: Float = oemDp(context, 5f)

    private val nearScale: Float = (nearSp / focusSp).coerceIn(0.45f, 0.95f)
    private val farScale: Float = (farSp / focusSp).coerceIn(0.38f, nearScale)
    private val farFarScale: Float = ((farSp * 0.86f) / focusSp).coerceIn(0.32f, farScale)

    private val focusPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = Color.WHITE
        textSize = oemSp(context, focusSp)
        typeface = Typeface.DEFAULT_BOLD
    }

    private val laserPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF00E5FF.toInt()
    }
    private val laserRect = RectF()

    private var focusTextColor: Int = Color.WHITE
    private var subTextColor: Int = 0xFF94A3B8.toInt()
    private var accentColor: Int = 0xFF00E5FF.toInt()

    private var activeTimeline: LyricTimeline? = null
    private var targetIndex: Int = 0
    private var animCenterIndex: Float = 0f
    private var stageEntranceAlpha: Float = 1f

    private var layoutCacheTimeline: LyricTimeline? = null
    private var layoutCacheWidth: Int = -1
    private var cachedLayouts: List<StaticLayout> = emptyList()

    private var fallbackKey: String = ""
    private var fallbackTimeline: LyricTimeline? = null

    private var scrollAnimator: ValueAnimator? = null
    private var entranceAnimator: ValueAnimator? = null

    fun setPalette(focusColor: Int, subColor: Int, accent: Int) {
        var changed = false
        if (focusTextColor != focusColor) {
            focusTextColor = focusColor
            changed = true
        }
        if (subTextColor != subColor) {
            subTextColor = subColor
            changed = true
        }
        if (accentColor != accent) {
            accentColor = accent
            laserPaint.color = accent
            changed = true
        }
        if (changed) invalidate()
    }

    /** 绑定实时时间轴歌词与当前行号；连续推进时触发平滑阻尼纵向滚动，切歌或大幅拖动时瞬切柔显。 */
    fun bindTimeline(timeline: LyricTimeline?, index: Int, animate: Boolean = true) {
        fallbackKey = ""
        if (timeline == null || timeline.isEmpty) {
            cancelAnimators()
            activeTimeline = null
            cachedLayouts = emptyList()
            layoutCacheTimeline = null
            invalidate()
            return
        }
        val safeIdx = index.takeIf { it in timeline.lines.indices } ?: 0
        val timelineSwitched = activeTimeline !== timeline
        activeTimeline = timeline

        if (timelineSwitched) {
            scrollAnimator?.cancel()
            targetIndex = safeIdx
            animCenterIndex = safeIdx.toFloat()
            rebuildLayoutsIfNeeded()
            if (animate && isShown && width > 0) {
                startEntranceFade()
            } else {
                stageEntranceAlpha = 1f
            }
            invalidate()
            return
        }

        if (safeIdx == targetIndex && scrollAnimator?.isRunning != true) {
            return
        }
        targetIndex = safeIdx
        val targetFloat = safeIdx.toFloat()
        val delta = abs(targetFloat - animCenterIndex)
        if (!animate || !isShown || width <= 0 || height <= 0 || delta > 3.5f) {
            scrollAnimator?.cancel()
            animCenterIndex = targetFloat
            invalidate()
            return
        }

        scrollAnimator?.cancel()
        val startCenter = animCenterIndex
        scrollAnimator = ValueAnimator.ofFloat(startCenter, targetFloat).apply {
            duration = SCROLL_DURATION_MS
            interpolator = SMOOTH_EASE_OUT
            addUpdateListener { anim ->
                animCenterIndex = (anim.animatedValue as? Float) ?: targetFloat
                invalidate()
            }
            start()
        }
    }

    /** 待机或无词态展示 1~2 行静态文案（保持与正式歌词舞台一致的视觉层级与激光短线）。 */
    fun bindFallback(primaryText: String, secondaryText: String = "") {
        val key = "$primaryText\n$secondaryText"
        if (fallbackKey != key || fallbackTimeline == null) {
            fallbackKey = key
            val list = ArrayList<LyricLine>(2)
            list.add(LyricLine(0L, primaryText.ifBlank { " " }))
            if (secondaryText.isNotBlank()) {
                list.add(LyricLine(1_000L, secondaryText))
            }
            fallbackTimeline = LyricTimeline(list)
        }
        bindTimeline(fallbackTimeline, index = 0, animate = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != oldw && w > 0) {
            rebuildLayoutsIfNeeded()
        }
    }

    override fun onDetachedFromWindow() {
        cancelAnimators()
        super.onDetachedFromWindow()
    }

    private fun cancelAnimators() {
        scrollAnimator?.cancel()
        scrollAnimator = null
        entranceAnimator?.cancel()
        entranceAnimator = null
        stageEntranceAlpha = 1f
    }

    private fun startEntranceFade() {
        entranceAnimator?.cancel()
        stageEntranceAlpha = 0.42f
        entranceAnimator = ValueAnimator.ofFloat(0.42f, 1f).apply {
            duration = 170L
            interpolator = SMOOTH_EASE_OUT
            addUpdateListener { anim ->
                stageEntranceAlpha = (anim.animatedValue as? Float) ?: 1f
                invalidate()
            }
            start()
        }
    }

    private fun availableTextWidth(): Int =
        (width - paddingLeft - paddingRight - indentPx.toInt()).coerceAtLeast(1)

    private fun rebuildLayoutsIfNeeded() {
        val tl = activeTimeline ?: return
        val availW = availableTextWidth()
        if (availW <= 1) return
        if (layoutCacheTimeline === tl && layoutCacheWidth == availW && cachedLayouts.size == tl.lines.size) {
            return
        }
        val built = ArrayList<StaticLayout>(tl.lines.size)
        for (line in tl.lines) {
            val txt = line.text.trim()
            val layout = StaticLayout.Builder
                .obtain(txt, 0, txt.length, focusPaint, availW)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(lineSpacingExtraPx, 1f)
                .setIncludePad(false)
                .setMaxLines(3)
                .setEllipsize(TextUtils.TruncateAt.END)
                .build()
            built.add(layout)
        }
        layoutCacheTimeline = tl
        layoutCacheWidth = availW
        cachedLayouts = built
    }

    private fun scaleForDistance(dist: Float): Float = when {
        dist <= 0f -> 1f
        dist < 1f -> lerp(1f, nearScale, smoothStep(dist))
        dist < 2f -> lerp(nearScale, farScale, smoothStep(dist - 1f))
        dist < 3f -> lerp(farScale, farFarScale, smoothStep(dist - 2f))
        else -> farFarScale
    }

    private fun alphaForDistance(dist: Float): Float = when {
        dist <= 0f -> 1f
        dist < 1f -> lerp(1f, 0.58f, smoothStep(dist))
        dist < 2f -> lerp(0.58f, 0.34f, smoothStep(dist - 1f))
        dist < 3f -> lerp(0.34f, 0.18f, smoothStep(dist - 2f))
        dist < 3.9f -> lerp(0.18f, 0f, (dist - 3f) / 0.9f)
        else -> 0f
    }

    private fun scaledHeight(index: Int, centerIdx: Float): Float {
        val layout = cachedLayouts.getOrNull(index) ?: return 0f
        if (layout.text.isEmpty()) return 0f
        val s = scaleForDistance(abs(index - centerIdx))
        return layout.height * s
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val tl = activeTimeline ?: return
        if (tl.isEmpty || width <= 0 || height <= 0) return
        rebuildLayoutsIfNeeded()
        val layouts = cachedLayouts
        if (layouts.isEmpty()) return

        val lastIdx = layouts.lastIndex
        val centerIdx = animCenterIndex.coerceIn(0f, lastIdx.toFloat())
        val i0 = floor(centerIdx).toInt().coerceIn(0, lastIdx)
        val i1 = (i0 + 1).coerceAtMost(lastIdx)
        val frac = (centerIdx - i0).coerceIn(0f, 1f)

        val viewH = height.toFloat()
        val viewCenterY = viewH * 0.50f

        val h0 = scaledHeight(i0, centerIdx)
        val h1 = scaledHeight(i1, centerIdx)
        val step01 = if (i1 > i0) 0.5f * h0 + lineGapPx + 0.5f * h1 else 0f
        val anchorCenterY = viewCenterY - frac * step01

        // 绘制左侧 4dp 激光聚焦短线（高度随当前交接聚焦行平滑插值）
        val focusBarH = (lerp(h0, h1, smoothStep(frac)) - laserBarInsetPx * 2f)
            .coerceAtLeast(24f * unitScale)
        val barLeft = paddingLeft.toFloat()
        laserPaint.color = applyAlpha(accentColor, stageEntranceAlpha)
        laserRect.set(
            barLeft,
            viewCenterY - focusBarH * 0.5f,
            barLeft + laserBarWidthPx,
            viewCenterY + focusBarH * 0.5f,
        )
        canvas.drawRoundRect(laserRect, laserBarRadiusPx, laserBarRadiusPx, laserPaint)

        // 计算可见窗口 [lo..hi] 各行的连续纵向中心点坐标（严格 C1 连续，零跳变）
        val lo = (floor(centerIdx).toInt() - 3).coerceAtLeast(0)
        val hi = (ceil(centerIdx).toInt() + 3).coerceAtMost(lastIdx)
        val centers = FloatArray(hi - lo + 1)
        centers[i0 - lo] = anchorCenterY

        var curY = anchorCenterY
        var curH = h0
        for (idx in (i0 - 1) downTo lo) {
            val prevH = scaledHeight(idx, centerIdx)
            val gap = if (prevH > 0f && curH > 0f) lineGapPx else 0f
            curY -= (0.5f * curH + gap + 0.5f * prevH)
            centers[idx - lo] = curY
            curH = prevH
        }

        curY = anchorCenterY
        curH = h0
        for (idx in (i0 + 1)..hi) {
            val nextH = scaledHeight(idx, centerIdx)
            val gap = if (nextH > 0f && curH > 0f) lineGapPx else 0f
            curY += (0.5f * curH + gap + 0.5f * nextH)
            centers[idx - lo] = curY
            curH = nextH
        }

        val edgeFadeZone = (viewH * 0.13f).coerceAtLeast(20f * unitScale)
        val textStartX = paddingLeft + indentPx

        for (idx in lo..hi) {
            val layout = layouts[idx]
            if (layout.text.isEmpty()) continue
            val dist = abs(idx - centerIdx)
            val baseAlpha = alphaForDistance(dist) * stageEntranceAlpha
            if (baseAlpha <= 0.01f) continue

            val s = scaleForDistance(dist)
            val h = layout.height * s
            val cy = centers[idx - lo]
            val top = cy - h * 0.5f
            val bottom = cy + h * 0.5f
            if (bottom <= 0f || top >= viewH) continue

            // 上下 15% 光学边缘渐隐：滚入/滚出视窗边界时柔和消融，绝不生硬裁半行字
            val topEdgeFactor = if (cy < edgeFadeZone) smoothStep((cy / edgeFadeZone).coerceIn(0f, 1f)) else 1f
            val botDist = viewH - cy
            val botEdgeFactor = if (botDist < edgeFadeZone) smoothStep((botDist / edgeFadeZone).coerceIn(0f, 1f)) else 1f
            val finalAlpha = (baseAlpha * topEdgeFactor * botEdgeFactor).coerceIn(0f, 1f)
            if (finalAlpha <= 0.01f) continue

            val focusBlend = (1f - dist).coerceIn(0f, 1f)
            val blendedRgb = blendColor(subTextColor, focusTextColor, smoothStep(focusBlend))
            val prevPaintColor = layout.paint.color
            val prevFakeBold = layout.paint.isFakeBoldText
            layout.paint.color = applyAlpha(blendedRgb, finalAlpha)
            layout.paint.isFakeBoldText = dist < 0.45f

            canvas.save()
            canvas.translate(textStartX, top)
            canvas.scale(s, s)
            layout.draw(canvas)
            canvas.restore()

            layout.paint.color = prevPaintColor
            layout.paint.isFakeBoldText = prevFakeBold
        }
    }

    companion object {
        private const val SCROLL_DURATION_MS = 310L
        private val SMOOTH_EASE_OUT = PathInterpolator(0.22f, 1f, 0.36f, 1f)

        private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

        private fun smoothStep(x: Float): Float {
            val t = x.coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }

        private fun applyAlpha(color: Int, alphaFraction: Float): Int {
            val baseA = (color ushr 24) and 0xFF
            val outA = (baseA * alphaFraction.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (outA shl 24)
        }

        private fun blendColor(from: Int, to: Int, t: Float): Int {
            val f = t.coerceIn(0f, 1f)
            val inv = 1f - f
            val r = (((from shr 16) and 0xFF) * inv + ((to shr 16) and 0xFF) * f).toInt().coerceIn(0, 255)
            val g = (((from shr 8) and 0xFF) * inv + ((to shr 8) and 0xFF) * f).toInt().coerceIn(0, 255)
            val b = ((from and 0xFF) * inv + (to and 0xFF) * f).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
