package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.View
import android.view.animation.OvershootInterpolator
import java.util.Calendar
import java.util.TimeZone

/**
 * Neon 3.0 第 1 屏主封面右上角统一节日微彩蛋槽位（[OemCoverEasterEggView]）：
 * - **架构约定**：后续所有节日限定彩蛋统一收敛挂载于第 1 屏 `156×156dp` 封面右上角无裁剪挂件层，保持座舱其余区域 100% 克制纯净；
 * - **零常驻功耗**：纯静态硬件加速矢量 `Canvas` 单次绘制，无后台定时器或持续 `invalidate()` 循环；点击封面角落可触发一次轻盈回弹微动；
 * - **自动限时自愈**：按本地日历窗口自动显隐，窗口期结束后自动 `View.GONE` 无痕隐退，无需专门发 OTA 下线。
 */
object OemCoverEasterEgg {

    enum class EggKind(val id: String, val label: String) {
        /** 2026 圣诞周限定（12 月 24 日 ~ 12 月 27 日）：北欧勃艮第丝绒立体圣诞帽。 */
        CHRISTMAS_SANTA_HAT("christmas_santa_hat", "圣诞限定丝绒圣诞帽"),
    }

    /**
     * 纯函数日期判定（支持 JVM 单元测试）：
     * @param month1Based 1..12（12 代表十二月）
     * @param dayOfMonth 1..31
     */
    fun resolveActiveEgg(month1Based: Int, dayOfMonth: Int): EggKind? {
        if (month1Based == 12 && dayOfMonth in 24..27) {
            return EggKind.CHRISTMAS_SANTA_HAT
        }
        return null
    }

    /** 按当前系统本地时区判定生效中的封面角落彩蛋。 */
    fun resolveActiveEggNow(
        nowMillis: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault(),
    ): EggKind? = runCatching {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        val month1Based = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        resolveActiveEgg(month1Based, day)
    }.getOrNull()
}

/**
 * 挂载于 `156×156dp`（`radius = 28dp`）封面容器右上角的无裁剪节日彩蛋视图。
 *
 * 布局锚点约定（以封面左上角 `(0, 0)`、右下角 `(156, 156)` 为基准坐标系）：
 * - 本视图尺寸为 `128dp × 120dp`，在 `156×156dp` 父容器中以 `Gravity.TOP or Gravity.END` 挂载，
 *   `topMargin = -40dp`、`rightMargin = -36dp`；
 * - 因此本视图本地坐标覆盖封面坐标系 `cx ∈ [64, 192]`、`cy ∈ [-40, 80]`，
 *   帽顶弧线、贴合圆角的云朵白绒帽檐、右侧自然垂落的毛绒白球及投影均 100% 落在视图边界内，零裁剪。
 */
class OemCoverEasterEggView(context: Context) : View(context) {

    companion object {
        const val VIEW_WIDTH_DP = 128
        const val VIEW_HEIGHT_DP = 120
        const val TOP_OFFSET_DP = -40
        const val RIGHT_OFFSET_DP = -36

        private const val ORIGIN_CX = 64f // 156 - (-36) - 128 = 64
        private const val ORIGIN_CY = -40f
    }

    private var activeEgg: OemCoverEasterEgg.EggKind? = null

    val hasActiveEgg: Boolean
        get() = activeEgg != null

    // ---- 复用绘制画笔与几何路径（onDraw 零对象分配） ----
    private val contactShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val backFoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF6B0F22.toInt()
    }
    private val capVelvetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val capHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0x42FFF1F2
    }
    private val capCreasePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0x664C0519
    }
    private val brimFurPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val brimRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = 0xB8FFFFFF.toInt()
    }
    private val pomShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pomFurPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val contactShadowPath = Path()
    private val backFoldPath = Path()
    private val capBodyPath = Path()
    private val capHighlightPath = Path()
    private val capCreasePath = Path()
    private val brimPath = Path()
    private val brimRimPath = Path()
    private val pomPath = Path()

    private var cachedW = 0
    private var cachedH = 0

    init {
        isClickable = false
        isFocusable = false
        syncHolidayState()
    }

    /** 检查当前日期并刷新彩蛋显隐状态；返回值代表可见性是否发生变化。 */
    fun syncHolidayState(): Boolean {
        val resolved = OemCoverEasterEgg.resolveActiveEggNow()
        val targetVis = if (resolved != null) VISIBLE else GONE
        val changed = resolved != activeEgg || visibility != targetVis
        activeEgg = resolved
        if (visibility != targetVis) {
            visibility = targetVis
        }
        if (changed) {
            invalidate()
        }
        return changed
    }

    /** 轻点封面时赋予一次克制的弹性微点头反馈（620ms 后完全静止，0 常驻开销）。 */
    fun playGentleNodIfActive() {
        if (activeEgg == null || visibility != VISIBLE) return
        runCatching {
            val u = if (width > 0) width / VIEW_WIDTH_DP.toFloat() else oemDp(context, 1)
            pivotX = (136f - ORIGIN_CX) * u
            pivotY = (10f - ORIGIN_CY) * u
            animate().cancel()
            rotation = 0f
            animate()
                .rotation(5.2f)
                .setDuration(190L)
                .withEndAction {
                    runCatching {
                        animate()
                            .rotation(0f)
                            .setDuration(420L)
                            .setInterpolator(OvershootInterpolator(1.8f))
                            .start()
                    }
                }
                .start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && (w != cachedW || h != cachedH)) {
            cachedW = w
            cachedH = h
            rebuildSantaHatGeometry(w.toFloat())
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val egg = activeEgg ?: return
        if (width <= 0 || height <= 0) return
        if (cachedW != width || cachedH != height) {
            cachedW = width
            cachedH = height
            rebuildSantaHatGeometry(width.toFloat())
        }
        when (egg) {
            OemCoverEasterEgg.EggKind.CHRISTMAS_SANTA_HAT -> drawChristmasSantaHat(canvas)
        }
    }

    private fun rebuildSantaHatGeometry(viewW: Float) {
        val u = viewW / VIEW_WIDTH_DP.toFloat()
        fun lx(cx: Float): Float = (cx - ORIGIN_CX) * u
        fun ly(cy: Float): Float = (cy - ORIGIN_CY) * u

        // 1) 封面右上圆角贴合环境投影（让帽子真实压在封面上，而非悬浮贴纸）
        contactShadowPath.reset()
        contactShadowPath.moveTo(lx(88f), ly(4f))
        contactShadowPath.cubicTo(lx(124f), ly(-1f), lx(149f), ly(17f), lx(157f), ly(47f))
        contactShadowPath.cubicTo(lx(150f), ly(51f), lx(142f), ly(30f), lx(131f), ly(19f))
        contactShadowPath.cubicTo(lx(118f), ly(9f), lx(98f), ly(10f), lx(88f), ly(4f))
        contactShadowPath.close()
        contactShadowPaint.shader = LinearGradient(
            lx(120f), ly(0f), lx(146f), ly(34f),
            intArrayOf(0x78000000, 0x36000000, 0x00000000),
            floatArrayOf(0f, 0.58f, 1f),
            Shader.TileMode.CLAMP,
        )

        // 2) 帽尾后折暗部丝绒层
        backFoldPath.reset()
        backFoldPath.moveTo(lx(147f), ly(-2f))
        backFoldPath.cubicTo(lx(166f), ly(-4f), lx(179f), ly(9f), lx(180f), ly(28f))
        backFoldPath.cubicTo(lx(171f), ly(25f), lx(164f), ly(27f), lx(158f), ly(36f))
        backFoldPath.close()

        // 3) 饱满大号勃艮第丝绒红帽身（较初版放大 ~32%，跨度 cx: 92..181, cy: -29..36）
        capBodyPath.reset()
        capBodyPath.moveTo(lx(95f), ly(-6f))
        capBodyPath.cubicTo(lx(111f), ly(-31f), lx(148f), ly(-33f), lx(168f), ly(-15f))
        capBodyPath.cubicTo(lx(181f), ly(-3f), lx(185f), ly(13f), lx(179.5f), ly(29f))
        capBodyPath.cubicTo(lx(172f), ly(23f), lx(165f), ly(24f), lx(160f), ly(35f))
        capBodyPath.lineTo(lx(95f), ly(-6f))
        capBodyPath.close()
        capVelvetPaint.shader = LinearGradient(
            lx(106f), ly(-28f), lx(178f), ly(28f),
            intArrayOf(
                0xFFF43F5E.toInt(), // 顶部丝绒受光暖绯红
                0xFFD9183B.toInt(), // 中段醇正圣诞丝绒红
                0xFF8F122B.toInt(), // 右侧垂褶勃艮第暗红
            ),
            floatArrayOf(0f, 0.54f, 1f),
            Shader.TileMode.CLAMP,
        )

        // 丝绒柔光弧与垂坠折痕
        capHighlightPaint.strokeWidth = 2.8f * u
        capHighlightPath.reset()
        capHighlightPath.moveTo(lx(109f), ly(-10f))
        capHighlightPath.cubicTo(lx(124f), ly(-24f), lx(147f), ly(-24f), lx(162f), ly(-11f))

        capCreasePaint.strokeWidth = 2.0f * u
        capCreasePath.reset()
        capCreasePath.moveTo(lx(149f), ly(7f))
        capCreasePath.quadTo(lx(163f), ly(10f), lx(173f), ly(22f))

        // 4) 贴合 28dp 封面右上圆角的丰盈云朵绒毛白帽檐（带柔和蓬松微弧与珍珠银立体明暗）
        brimPath.reset()
        brimPath.moveTo(lx(89f), ly(-8.5f))
        // 外侧三段微蓬松云朵弧线
        brimPath.cubicTo(lx(104f), ly(-12.5f), lx(119f), ly(-10.5f), lx(131f), ly(-5f))
        brimPath.cubicTo(lx(144f), ly(0.5f), lx(154f), ly(10.5f), lx(161f), ly(22.5f))
        brimPath.cubicTo(lx(166f), ly(31f), lx(168f), ly(38f), lx(165.5f), ly(43f))
        // 右下圆润收口
        brimPath.cubicTo(lx(162.5f), ly(47.5f), lx(155.5f), ly(46.5f), lx(153f), ly(40.5f))
        // 内侧紧贴 28dp 封面圆角弧线包覆回左端
        brimPath.cubicTo(lx(143.5f), ly(17f), lx(123f), ly(1.5f), lx(90f), ly(4.5f))
        // 左端圆润收口
        brimPath.cubicTo(lx(83.5f), ly(5f), lx(82.5f), ly(-7f), lx(89f), ly(-8.5f))
        brimPath.close()

        brimFurPaint.shader = LinearGradient(
            lx(92f), ly(-11f), lx(164f), ly(45f),
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFF1F5F9.toInt(),
                0xFFCBD5E1.toInt(),
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP,
        )

        brimRimPaint.strokeWidth = 1.15f * u
        brimRimPath.reset()
        brimRimPath.moveTo(lx(91f), ly(-7.5f))
        brimRimPath.cubicTo(lx(122f), ly(-11f), lx(149f), ly(4f), lx(163.5f), ly(35f))

        // 5) 右侧垂挂立体云朵毛绒白球（中心 cx=179, cy=32.5，半径 ~10.2dp，微花瓣蓬松轮廓）
        val px = lx(179f)
        val py = ly(32.5f)
        val pr = 10.2f * u
        buildFluffyPomPath(pomPath, px, py, pr, lobes = 10, puffRatio = 0.085f)
        pomFurPaint.shader = RadialGradient(
            px - pr * 0.30f,
            py - pr * 0.32f,
            pr * 1.38f,
            intArrayOf(
                0xFFFFFFFF.toInt(),
                0xFFEAF0F8.toInt(),
                0xFFB6C3D4.toInt(),
            ),
            floatArrayOf(0f, 0.60f, 1f),
            Shader.TileMode.CLAMP,
        )
        pomShadowPaint.shader = RadialGradient(
            px - pr * 0.15f,
            py + pr * 0.28f,
            pr * 1.32f,
            intArrayOf(0x62000000, 0x00000000),
            null,
            Shader.TileMode.CLAMP,
        )
    }

    private fun buildFluffyPomPath(
        out: Path,
        cx: Float,
        cy: Float,
        baseR: Float,
        lobes: Int,
        puffRatio: Float,
    ) {
        out.reset()
        val step = (Math.PI * 2.0) / lobes
        val valleyR = baseR * (1f - puffRatio)
        val crestR = baseR * (1f + puffRatio * 0.9f)
        for (i in 0 until lobes) {
            val a0 = i * step
            val aMid = a0 + step * 0.5
            val a1 = a0 + step
            val x0 = cx + (Math.cos(a0) * valleyR).toFloat()
            val y0 = cy + (Math.sin(a0) * valleyR).toFloat()
            val xm = cx + (Math.cos(aMid) * crestR).toFloat()
            val ym = cy + (Math.sin(aMid) * crestR).toFloat()
            val x1 = cx + (Math.cos(a1) * valleyR).toFloat()
            val y1 = cy + (Math.sin(a1) * valleyR).toFloat()
            if (i == 0) out.moveTo(x0, y0)
            out.quadTo(xm, ym, x1, y1)
        }
        out.close()
    }

    private fun drawChristmasSantaHat(canvas: Canvas) {
        val u = width / VIEW_WIDTH_DP.toFloat()
        val pomCx = (179f - ORIGIN_CX) * u
        val pomCy = (32.5f - ORIGIN_CY) * u
        val pomR = 10.2f * u

        // 1. 封面圆角贴合柔和阴影
        canvas.drawPath(contactShadowPath, contactShadowPaint)
        // 2. 丝绒后折层与主红帽身
        canvas.drawPath(backFoldPath, backFoldPaint)
        canvas.drawPath(capBodyPath, capVelvetPaint)
        canvas.drawPath(capHighlightPath, capHighlightPaint)
        canvas.drawPath(capCreasePath, capCreasePaint)
        // 3. 垂球柔和底影
        canvas.drawCircle(pomCx - pomR * 0.14f, pomCy + pomR * 0.24f, pomR * 1.28f, pomShadowPaint)
        // 4. 丰盈云朵白绒帽檐 + 顶部珍珠受光细边
        canvas.drawPath(brimPath, brimFurPaint)
        canvas.drawPath(brimRimPath, brimRimPaint)
        // 5. 右侧蓬松毛绒白球
        canvas.drawPath(pomPath, pomFurPaint)
    }
}
