package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemSurfaceBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import com.cardesk.launcher.ui.pressFeedback
import com.cardesk.launcher.ui.widget.OverlayBackdrop

/**
 * 各类对话框的公共外壳：全屏遮罩 + 浮屿面板 + **面板坐标系**。
 *
 * 面板按~ 的**绝对坐标**排版：
 * 面板本体 = ：`Skin.flat(Shape.CARD)`（`--surface` 纯色面 + 1px 描边 + 圆角 28，
 *   零投影、零玻璃；
 * [body] 的左上角就是面板左上角，子视图用 [place] / [placeEnd] 按像素摆放；
 * - 面板在 1920×1080 设计坐标系里的位置由构造参数 `panelLeft` / `panelTop` 决定。
 *
 * 所有尺寸都是**设计坐标像素**（1920×1080），由上层 `content` 统一等比缩放。
 */
abstract class DialogSheet(
    context: Context,
    protected val pal: Palette,
    width: Int,
    height: Int,
    protected val panelTitle: String,
    panelLeft: Int? = null,
    panelTop: Int? = null,
) : FrameLayout(context) {

    var onClose: (() -> Unit)? = null

    /** 点击面板外半透明遮罩是否关闭弹窗（阻塞式下载中可由子类置为 false）。 */
    var dismissOnBackdropTap: Boolean = true

    /** 底部安全留白（适配 E03 原厂底栏 / 增强导航栏，避免弹窗底部被遮挡）。 */
    var bottomReservePx: Int = defaultBottomReservePx

    /** 当前生效的双风格 × 4 主题调色板。 */
    protected val glassPal: OemGlassPalette
        get() = OemGlassPalette.of(pal.night)

    private val hasExplicitTop: Boolean = panelTop != null

    /** 面板本体。 */
    protected val sheet: FrameLayout

    /**
     * 背景板（`.bgwash` + `.scrim`）。
     */
    protected val backdrop: OverlayBackdrop

    /** 面板坐标系：(0,0) = 面板左上角。 */
    protected val body: FrameLayout

    /** 面板宽 / 高（设计 px）。 */
    protected val panelWidth: Int = width
    protected val panelHeight: Int = height

    /** [flowContent] 创建的可滚动内容容器，用于窄高视口收缩面板时同步更新高度。 */
    private var flowScroll: ScrollView? = null

    /** 正在退场（连点两下「关闭」只退场一次）。 */
    private var dismissing = false

    init {
        Logx.event(LogTags.SETTING, "打开对话框", "dialog" to panelTitle, "type" to this.javaClass.simpleName)
        isClickable = true
        backdrop = OverlayBackdrop(context).apply {
            palette = pal
            withScrim = true
            isClickable = true
            setOnClickListener {
                if (dismissOnBackdropTap) onClose?.invoke()
            }
        }
        addView(backdrop, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val gp = glassPal
        val opaqueFill = (gp.cardBg and 0x00FFFFFF) or 0xF6000000.toInt()
        sheet = FrameLayout(context).apply {
            background = oemSurfaceBg(
                ctx = context,
                p = gp,
                radiusDp = gp.cardRadiusDp,
                fillOverride = opaqueFill,
                strokeOverride = gp.border,
                specular = gp.isMuse,
            )
            isClickable = true
            setOnClickListener { }
        }
        val lp = LayoutParams(panelWidth, panelHeight, Gravity.TOP or Gravity.START)
        if (panelLeft != null && panelTop != null) {
            lp.leftMargin = panelLeft
            lp.topMargin = panelTop
        } else {
            lp.gravity = Gravity.CENTER
        }
        addView(sheet, lp)
        body = FrameLayout(context)
        sheet.addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheet.alpha = 0f
        backdrop.alpha = 0f
    }

    /** 兼容保留接口（原独立版增强导航栏已下线，OEM 模式底栏避让统一由 [bottomReservePx] 承载）。 */
    protected fun dockClearancePx(): Int = 0

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post {
            if (isAttachedToWindow && !dismissing) {
                Motion.enterSheet(sheet, backdrop)
            }
        }
        val clearance = maxOf(dockClearancePx(), bottomReservePx)
        if (clearance <= 0) return
        val availH = (Design.H.toInt() - clearance).coerceAtLeast(480)
        val lp = layoutParams as? FrameLayout.LayoutParams
        if (lp != null) {
            if (lp.height == LayoutParams.MATCH_PARENT) {
                if (lp.bottomMargin < clearance) {
                    lp.bottomMargin = clearance
                    layoutParams = lp
                }
            } else if (lp.height > availH) {
                // 宿主以固定设计坐标高度（如 1920×1080）挂载时，仅设 bottomMargin 不会收缩 View 高度，
                // 必须将自身高度收缩到可见区 availH，内部 Gravity.CENTER 才会落在底栏之上的视觉正中。
                lp.height = availH
                layoutParams = lp
            }
        }
        // 同时校准固定 topMargin 或超高面板，确保 E03 原厂底栏永不遮挡弹窗底边
        val sheetLp = sheet.layoutParams as? LayoutParams ?: return
        val safeTop = 44
        val maxPanelH = (availH - safeTop - 16).coerceAtLeast(320)
        var changed = false
        if (sheetLp.height > maxPanelH) {
            sheetLp.height = maxPanelH
            changed = true
            flowScroll?.let { scroll ->
                val slp = scroll.layoutParams as? LayoutParams
                if (slp != null) {
                    slp.height = (maxPanelH - 118 - 28).coerceAtLeast(180)
                    scroll.layoutParams = slp
                }
            }
        }
        if (hasExplicitTop) {
            val effH = sheetLp.height.coerceAtLeast(panelHeight)
            val maxTop = (availH - effH - 16).coerceAtLeast(safeTop)
            if (sheetLp.topMargin > maxTop) {
                sheetLp.topMargin = maxTop
                changed = true
            }
        }
        if (changed) {
            sheet.layoutParams = sheetLp
        }
    }

    /**
     * 关闭：先播退场动画，**动画结束后**才真正把这一层摘掉。
     *
     * 之前宿主是直接 `content.removeView(dialog)` —— 同步摘掉，
     * 任何退场动画都没机会播（视图已经不在树上了）。
     *
     * ## 谁负责播动画
     *
     * **宿主负责**。宿主调一次 [dismissAnimated]，弹窗自己不要再播一遍 ——
     * 两边都播的话，第二遍会在第一遍的「复位」之后重新淡出，
     * 看起来像是**闪了一下又消失**。
     *
     * @param onRemoved 退场动画结束后的收尾（宿主在这里摘层）
     */
    fun dismissAnimated(onRemoved: () -> Unit) {
        // 连点两下「关闭」只退场一次。
        if (dismissing) return
        dismissing = true
        // resetOnEnd = false：这一层马上就要被摘掉了，
        // 复位会让面板先「闪回可见」再被摘掉。
        Motion.exitSheet(sheet, backdrop, resetOnEnd = false) { onRemoved() }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // 排障场景：对话框关掉了但改动没生效 —— 看这条确认它确实被移除过
        Logx.event(LogTags.SETTING, "关闭对话框", "dialog" to panelTitle, "type" to this.javaClass.simpleName)
    }

    // --------------------------------------------------------- 面板坐标系摆放

    /** 按坐标（左上角）摆放一个子视图。 */
    protected fun <T : View> place(view: T, left: Int, top: Int, width: Int = -2, height: Int = -2): T {
        body.addView(
            view,
            FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.START).apply {
                leftMargin = left
                topMargin = top
            },
        )
        return view
    }

    /** 按的 `right:` 摆放一个子视图（右对齐）。 */
    protected fun <T : View> placeEnd(view: T, right: Int, top: Int, width: Int = -2, height: Int = -2): T {
        body.addView(
            view,
            FrameLayout.LayoutParams(width, height, Gravity.TOP or Gravity.END).apply {
                rightMargin = right
                topMargin = top
            },
        )
        return view
    }

    /** 标题。 */
    protected fun addTitle(
        text: String = panelTitle,
        sizePx: Float = 38f,
        left: Int = 40,
        top: Int = 34,
    ): TextView = place(Ui.text(context, text, sizePx, pal.text, bold = true), left, top)

    /**
     * 「关闭」胶囊。
     *
     * ~s12 的标题行没有画关闭键，但**关闭是必须保留的功能**，
     * 所以统一放在面板右上角，用设计语言里的胶囊形态。
     *
     * [sizePx]：默认 24；车辆相关弹窗改成 28（字太小看不清）。
     */
    protected fun addClose(right: Int = 36, top: Int = 36, sizePx: Float = 24f): TextView =
        placeEnd(closePill(sizePx), right, top, 150, 66)

    /** 「关闭」胶囊本体（不自动摆放，方便放到面板的其它位置）。 */
    protected fun closePill(sizePx: Float = 22f): TextView {
        val gp = glassPal
        return Ui.text(context, "关闭", sizePx, gp.textMain, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = 54
            background = oemCardBg(context, gp.softBg, gp.border, oemDp(context, gp.pillRadiusDp))
            oemAttachTactilePress(this)
            setOnClickListener { onClose?.invoke() }
        }
    }

    /** 1px 分割线。 */
    protected fun addHairline(left: Int, top: Int, width: Int): View =
        place(View(context).apply { setBackgroundColor(glassPal.divider) }, left, top, width, 1)

    /**
     * 分段控件（跟随 灵动 / 极简 双风格与 4 套主题色）。
     */
    protected fun segmented(
        items: List<Pair<String, Boolean>>,
        sizePx: Float = 20f,
        onPick: ((Int) -> Unit)? = null,
    ): LinearLayout {
        val gp = glassPal
        val trackR = oemDp(context, if (gp.isMuse) 999 else 12)
        val itemR = oemDp(context, if (gp.isMuse) 999 else 9)
        val seg = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = oemCardBg(context, gp.softBg, gp.border, trackR)
            setPadding(5, 5, 5, 5)
        }
        items.forEachIndexed { index, entry ->
            val label = entry.first
            val selected = entry.second
            val item = Ui.text(context, label, sizePx, if (selected) gp.accentInk else gp.textSub, bold = selected).apply {
                gravity = Gravity.CENTER
                minHeight = 46
                if (selected) background = oemPillBg(gp.accent, itemR)
                setPadding(24, 10, 24, 10)
                if (onPick != null) {
                    oemAttachTactilePress(this)
                    setOnClickListener { onPick(index) }
                }
            }
            seg.addView(item, LinearLayout.LayoutParams(-2, -2).apply { if (index > 0) leftMargin = 6 })
        }
        return seg
    }

    /** 胶囊按钮（双风格圆角 + 车载热区 >= 52px + 触感反馈）。 */
    protected fun chip(
        label: String,
        active: Boolean = false,
        sizePx: Float = 20f,
        padH: Int = 22,
        padV: Int = 13,
        onClick: () -> Unit,
    ): TextView {
        val gp = glassPal
        val r = oemDp(context, gp.pillRadiusDp)
        return Ui.text(context, label, sizePx, if (active) gp.accentInk else gp.textMain, bold = active).apply {
            background = if (active) {
                oemPillBg(gp.accent, r)
            } else {
                oemCardBg(context, gp.softBg, gp.border, r)
            }
            gravity = Gravity.CENTER
            minHeight = 52
            setPadding(padH, padV, padH, padV)
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
        }
    }

    /** 主按钮（accent 实底 + 白色粗字，双风格圆角）。 */
    protected fun primaryButton(label: String, sizePx: Float = 22f, onClick: () -> Unit): TextView {
        val gp = glassPal
        return Ui.text(context, label, sizePx, gp.accentInk, bold = true).apply {
            background = oemPillBg(gp.accent, oemDp(context, gp.pillRadiusDp))
            gravity = Gravity.CENTER
            minHeight = 56
            setPadding(36, 14, 36, 14)
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
        }
    }

    /** 危险确认按钮（danger 实底 + 白色粗字，用于重启/清除/卸载等不可逆操作）。 */
    protected fun dangerButton(label: String, sizePx: Float = 22f, onClick: () -> Unit): TextView {
        val gp = glassPal
        return Ui.text(context, label, sizePx, 0xFFFFFFFF.toInt(), bold = true).apply {
            background = oemPillBg(gp.danger, oemDp(context, gp.pillRadiusDp))
            gravity = Gravity.CENTER
            minHeight = 56
            setPadding(36, 14, 36, 14)
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
        }
    }

    /** 分组小标题（自动撑高不裁切）。 */
    protected fun section(label: String): View = Ui.text(context, label, 22f, glassPal.textSub, bold = true).apply {
        minimumHeight = 32
        layoutParams = Ui.linear(-1, -2)
    }

    /** 说明文字（20px 自动换行不裁切）。 */
    protected fun note(label: String): View = Ui.text(context, label, 20f, glassPal.textSub).apply {
        setLineSpacing(5f, 1f)
        layoutParams = Ui.linear(-1, -2)
    }

    /**
     * 纵向流式容器：标题 + 关闭键 + 真·可滚动内容区（超长内容自动滚动，绝不裁切底边）。
     */
    protected fun flowContent(): LinearLayout {
        addTitle(sizePx = 34f)
        addClose()
        val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(column, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        flowScroll = scroll
        place(scroll, 40, 118, panelWidth - 80, (panelHeight - 118 - 28).coerceAtLeast(180))
        return column
    }

    protected fun skinAccentSoft(): Int = glassPal.accentSoft

    companion object {
        /** E03 宿主写入的默认底部安全留白（px），供全站弹窗自动避让原厂空调 Dock。 */
        @Volatile
        var defaultBottomReservePx: Int = 0

        /** 对话框遮罩统一色（动态读取，日夜切换即时生效）。 */
        val OVERLAY_SCRIM_COLOR: Int
            get() = Skin.SCRIM
    }
}

/**
 * 84×48 胶囊轨 + 38 圆点。
 *
 * 不用 `widget` 包的 ToggleSwitch（那是 76×44），这里按尺寸自绘
 * 关闭态 = surfaceStrong 轨 + 1px 描边，开关态 = accent 轨 + accent 描边，
 * 圆点 38（关闭态用 surface 色，开启态用纯白）。
 *
 * ## 动效
 *
 * 圆点从一头滑到另一头（[MotionSpec.KNOB_DURATION] = 200ms），
 * 不是「啪」地瞬移过去 —— 瞬移的话用户会以为是两张不同的图，
 * 滑过去才知道「这是个开关」。
 */
internal class FlatSwitch(context: Context) : View(context) {

    var on: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            animateKnob(value)
        }

    var accent: Int = Skin.ACCENT

    /** 圆点当前的横坐标（动画中间态也用它）。 */
    private var knobCx = OFF_CX

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        isClickable = true
        oemAttachTactilePress(this)
    }

    /**
     * 圆点滑到新位置。
     */
    private fun animateKnob(target: Boolean) {
        val from = knobCx
        val to = if (target) ON_CX else OFF_CX
        Motion.animateProgress(this, MotionSpec.KNOB_DURATION) { t ->
            knobCx = from + (to - from) * t
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(SWITCH_W, SWITCH_H)
    }

    override fun onDraw(canvas: Canvas) {
        val gp = OemGlassPalette.of(Skin.isNight)
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = if (gp.isMuse) h / 2f else 12f

        paint.style = Paint.Style.FILL
        paint.color = if (on) accent else gp.softBg
        canvas.drawRoundRect(0f, 0f, w, h, radius, radius, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = if (on) accent else gp.border
        canvas.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, radius, radius, paint)

        paint.style = Paint.Style.FILL
        paint.color = if (on) 0xFFFFFFFF.toInt() else gp.textSub
        val knob = KNOB
        canvas.drawCircle(knobCx, h / 2f, knob / 2f, paint)
    }

    companion object {
        const val SWITCH_W = 88
        const val SWITCH_H = 52
        private const val KNOB = 42f
        private const val OFF_CX = 5f + KNOB / 2f
        private const val ON_CX = 41f + KNOB / 2f
    }
}

/**
 * 用的 lucide 线性图标（24×24 视框，1.8 描边）自绘。
 * 只画对话框真正用到的那几个：chevron / search / trash / cast。
 */
internal class IconView(
    context: Context,
    private val glyph: Glyph,
    private val iconSize: Float,
) : View(context) {

    enum class Glyph { CHEVRON_RIGHT, SEARCH, TRASH, CAST }

    var iconColor: Int = Skin.TEXT_DIM

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        isClickable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(iconSize.toInt(), iconSize.toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val scale = iconSize / 24f
        canvas.save()
        canvas.scale(scale, scale)
        paint.color = iconColor
        paint.strokeWidth = 1.8f
        canvas.drawPath(buildPath(glyph), paint)
        canvas.restore()
    }

    private fun buildPath(glyph: Glyph): Path {
        val p = Path()
        when (glyph) {
            Glyph.CHEVRON_RIGHT -> {
                p.moveTo(9f, 6f)
                p.lineTo(15f, 12f)
                p.lineTo(9f, 18f)
            }

            Glyph.SEARCH -> {
                p.addCircle(11f, 11f, 7f, Path.Direction.CW)
                p.moveTo(20f, 20f)
                p.lineTo(16.5f, 16.5f)
            }

            Glyph.TRASH -> {
                p.moveTo(3f, 6f)
                p.lineTo(21f, 6f)
                p.moveTo(8f, 6f)
                p.lineTo(8f, 4f)
                p.lineTo(16f, 4f)
                p.lineTo(16f, 6f)
                p.moveTo(6f, 6f)
                p.lineTo(7f, 20f)
                p.lineTo(17f, 20f)
                p.lineTo(18f, 6f)
            }

            Glyph.CAST -> {
                p.addRoundRect(RectF(2f, 4f, 22f, 18f), 2f, 2f, Path.Direction.CW)
                p.addArc(RectF(-3.1f, 15.9f, 7.1f, 26.1f), -90f, 90f)
                p.addArc(RectF(-7.95f, 12.05f, 11.95f, 31.95f), -90f, 90f)
                p.moveTo(2f, 20f)
                p.lineTo(4f, 20f)
            }
        }
        return p
    }
}

/**
 * 的虚线占位框：surfaceSoft 底 + 1px **虚线**描边 + 圆角 22。
 */
internal class DashBox(context: Context) : FrameLayout(context) {

    var fill: Int = OemGlassPalette.of(Skin.isNight).softBg
    var stroke: Int = OemGlassPalette.of(Skin.isNight).border
    var corner: Float = OemGlassPalette.of(Skin.isNight).tileRadiusDp.toFloat()

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        // ViewGroup 默认 WILL_NOT_DRAW，不主动关掉的话 onDraw 不会被调用。
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.style = Paint.Style.FILL
        paint.pathEffect = null
        paint.color = fill
        canvas.drawRoundRect(0f, 0f, w, h, corner, corner, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
        paint.color = stroke
        canvas.drawRoundRect(0.5f, 0.5f, w - 0.5f, h - 0.5f, corner, corner, paint)
        paint.pathEffect = null
    }
}
