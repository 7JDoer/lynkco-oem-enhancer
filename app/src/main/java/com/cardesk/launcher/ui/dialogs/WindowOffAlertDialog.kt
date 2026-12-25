package com.cardesk.launcher.ui.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.WindowOffAlert
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemObsidianPanelBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemTitaniumKeyBg
import com.cardesk.launcher.ui.Ui

/**
 * Neon 哑光「熄火未关窗提醒」弹窗（支持跨应用悬浮层与桌面内挂载，带「一键关窗」直控）。
 */
@SuppressLint("ViewConstructor")
class WindowOffAlertDialog(
    context: Context,
    night: Boolean,
    initialLabels: List<String>,
) : FrameLayout(context) {

    private val gp = OemGlassPalette.of(night)

    var onIgnore: (() -> Unit)? = null
    var onCloseWindows: (() -> Unit)? = null

    private val canvasBox: FrameLayout
    private val titleView: TextView
    private val detailView: TextView
    private val pillsRow: LinearLayout
    private val closeWinBtn: TextView

    private var closingInFlight: Boolean = false
    private var currentSignature: String = initialLabels.joinToString(",")

    val signature: String get() = currentSignature

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true

        // 全屏纯哑光半透明压暗遮罩（无毛玻璃）
        addView(
            View(context).apply {
                setBackgroundColor(if (gp.night) 0xBC05070B.toInt() else 0x860B1220.toInt())
                isClickable = true
                setOnClickListener { onIgnore?.invoke() }
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        canvasBox = FrameLayout(context)
        addView(canvasBox, LayoutParams(Design.W.toInt(), Design.H.toInt()))

        val panelW = 880
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { }
            setPadding(38, 32, 38, 32)
            background = oemObsidianPanelBg(
                ctx = context,
                p = gp,
                radiusDp = 26,
                topColor = 0xFA171D28.toInt(),
                bottomColor = 0xFC0E121A.toInt(),
                rimColor = 0x3DF59E0B,
            )
        }
        // 置于屏幕中上方（y=236），完全避开底部 137px 原厂实心 Dock 栏
        canvasBox.addView(
            panel,
            Ui.frame(panelW, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 236),
        )

        // 1. 顶栏：告警色呼吸圆点 + 标题 + 右上角 ×
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val alertDot = View(context).apply {
            background = oemPillBg(gp.warm, 999f)
        }
        header.addView(alertDot, Ui.linear(12, 12).apply { rightMargin = 14 })

        titleView = Ui.text(context, WindowOffAlert.title(initialLabels), 31f, gp.textMain, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(titleView, Ui.linear(0, -2, 1f))

        val closeVisual = Ui.text(context, "×", 30f, gp.textMain).apply {
            gravity = Gravity.CENTER
            background = oemCardBg(context, gp.softBg, gp.border, oemDp(context, gp.buttonRadiusDp))
            isClickable = false
            isFocusable = false
        }
        val closeHitBox = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            oemAttachTactilePress(this)
            setOnClickListener { onIgnore?.invoke() }
            addView(closeVisual, LayoutParams(54, 54, Gravity.CENTER_VERTICAL or Gravity.END))
        }
        header.addView(closeHitBox, Ui.linear(84, 62).apply { leftMargin = 8 })
        panel.addView(header, Ui.linear(-1, -2))

        // 2. 说明文案
        detailView = Ui.text(context, WindowOffAlert.detail(initialLabels), 20.5f, gp.textSub).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        panel.addView(detailView, Ui.linear(-1, -2).apply { topMargin = 16 })

        // 3. 未关车窗胶囊行
        pillsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        panel.addView(pillsRow, Ui.linear(-1, -2).apply { topMargin = 22 })

        panel.addView(
            View(context).apply { setBackgroundColor(gp.divider) },
            Ui.linear(-1, 1).apply {
                topMargin = 26
                bottomMargin = 22
            },
        )

        // 4. 底栏：左侧设置说明 + 右侧「忽略」与「一键关窗」双按钮
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hintTv = Ui.text(context, "可在「Neon 设置 → 音源与驾驶」关闭此提醒", 17f, gp.textMuted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        footer.addView(hintTv, Ui.linear(0, -2, 1f).apply { rightMargin = 16 })

        val ignoreBtn = Ui.text(context, "忽略", 20.5f, gp.textSub, bold = true).apply {
            gravity = Gravity.CENTER
            background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 16)
            oemAttachTactilePress(this)
            setOnClickListener { onIgnore?.invoke() }
        }
        footer.addView(ignoreBtn, Ui.linear(144, 58))

        closeWinBtn = Ui.text(context, "一键关窗", 21f, gp.textMain, bold = true).apply {
            gravity = Gravity.CENTER
            background = oemTitaniumKeyBg(context, gp, primary = true, radiusDp = 16)
            oemAttachTactilePress(this)
            setOnClickListener {
                if (closingInFlight) return@setOnClickListener
                setClosingFeedback(inFlight = true, statusText = "已下发四窗、天窗与遮光板全闭指令，正在关窗…")
                onCloseWindows?.invoke()
            }
        }
        footer.addView(closeWinBtn, Ui.linear(204, 58).apply { leftMargin = 14 })
        panel.addView(footer, Ui.linear(-1, -2))

        renderPills(initialLabels)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val s = minOf(w.toFloat() / Design.W, h.toFloat() / Design.H)
        canvasBox.pivotX = 0f
        canvasBox.pivotY = 0f
        canvasBox.scaleX = s
        canvasBox.scaleY = s
        canvasBox.translationX = (w - Design.W * s) / 2f
        canvasBox.translationY = (h - Design.H * s) / 2f
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onIgnore?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    fun update(openLabels: List<String>) {
        currentSignature = openLabels.joinToString(",")
        titleView.text = WindowOffAlert.title(openLabels)
        if (!closingInFlight) {
            detailView.text = WindowOffAlert.detail(openLabels)
            detailView.setTextColor(gp.textSub)
        }
        renderPills(openLabels)
    }

    fun setClosingFeedback(inFlight: Boolean, statusText: String, isError: Boolean = false) {
        closingInFlight = inFlight
        detailView.text = statusText
        detailView.setTextColor(
            when {
                isError -> gp.danger
                inFlight -> gp.accent
                else -> gp.textSub
            },
        )
        closeWinBtn.text = if (inFlight) "正在升窗…" else "一键关窗"
        closeWinBtn.alpha = if (inFlight) 0.78f else 1f
    }

    private fun renderPills(labels: List<String>) {
        pillsRow.removeAllViews()
        val pillR = oemDp(context, gp.pillRadiusDp)
        labels.forEachIndexed { idx, label ->
            val chip = Ui.text(context, label, 20f, gp.warm, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.round(gp.dangerSoft, pillR, 1f, gp.dangerBorder)
                setPadding(22, 0, 22, 0)
            }
            pillsRow.addView(
                chip,
                Ui.linear(-2, 46).apply {
                    if (idx > 0) leftMargin = 12
                },
            )
        }
    }
}
