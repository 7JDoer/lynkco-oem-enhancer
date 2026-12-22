package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.ui.Ui

/**
 * 统一双风格车载二次确认弹窗（替代生硬的系统原生 `AlertDialog.Builder`）。
 *
 * 自动继承 [DialogSheet] 的 灵动/极简 双风格、4 套主题色、E03 底栏留白避让与背景轻点关闭。
 */
class OemConfirmDialog(
    context: Context,
    pal: Palette,
    title: String,
    message: String,
    confirmLabel: String = "确认",
    cancelLabel: String = "取消",
    danger: Boolean = false,
    onConfirm: () -> Unit,
) : DialogSheet(
    context = context,
    pal = pal,
    width = 860,
    height = estimateHeight(message),
    panelTitle = title,
) {
    init {
        addTitle(title, sizePx = 32f, left = 36, top = 30)
        addHairline(36, 92, panelWidth - 72)

        val msgView = Ui.text(context, message, 21f, glassPal.textMain).apply {
            setLineSpacing(8f, 1f)
        }
        val msgBox = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.tileRadiusDp))
            setPadding(24, 20, 24, 20)
            addView(msgView, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        val footerH = 64
        val msgTop = 112
        val msgH = (panelHeight - msgTop - footerH - 48).coerceAtLeast(110)
        place(msgBox, 36, msgTop, panelWidth - 72, msgH)

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val cancelBtn = chip(cancelLabel, active = false, sizePx = 22f, padH = 34, padV = 14) {
            onClose?.invoke()
        }.apply { minHeight = 58 }
        val okBtn = if (danger) {
            dangerButton(confirmLabel, sizePx = 22f) {
                onClose?.invoke()
                onConfirm()
            }
        } else {
            primaryButton(confirmLabel, sizePx = 22f) {
                onClose?.invoke()
                onConfirm()
            }
        }.apply { minHeight = 58 }
        footer.addView(cancelBtn, LinearLayout.LayoutParams(-2, 58).apply { rightMargin = 16 })
        footer.addView(okBtn, LinearLayout.LayoutParams(-2, 58))
        place(footer, 36, panelHeight - footerH - 24, panelWidth - 72, footerH)
    }

    companion object {
        private fun estimateHeight(message: String): Int {
            val lines = message.split('\n').sumOf { ((it.length / 28) + 1).coerceAtLeast(1) }
            return (250 + lines * 32).coerceIn(360, 620)
        }
    }
}
