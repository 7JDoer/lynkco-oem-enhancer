package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.net.TransferFormat
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.core.update.R2Release
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.ui.Ui

/**
 * 「启动时查到新版本」的询问弹窗。
 */
class UpdateAvailableDialog(
    context: Context,
    pal: Palette,
    private val release: R2Release,
) : DialogSheet(context, pal, 880, 640, "发现新版本") {

    var onUpdate: (() -> Unit)? = null
    var onLater: (() -> Unit)? = null

    private val apk = release.apk

    init {
        val content = flowContent()
        content.addView(section("新版本信息"))
        val sizePart = if (apk != null && apk.size > 0) " · ${TransferFormat.bytes(apk.size)}" else ""
        content.addView(
            line("当前版本：${AppUpdate.versionLabel(context)}  →  最新：${release.version}$sizePart"),
            Ui.linear(-1, -2).apply { topMargin = 6 },
        )
        val notes = release.notes.trim().ifBlank { release.name.ifBlank { "本次更新包含体验优化与问题修复。" } }
        val notesView = Ui.text(context, notes, 21f, glassPal.textMain).apply {
            setLineSpacing(8f, 1f)
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.tileRadiusDp))
            setPadding(22, 18, 22, 18)
            addView(notesView, FrameLayout.LayoutParams(-1, -2))
        }
        content.addView(scroll, Ui.linear(-1, 0, 1f, 0, 14))

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        content.addView(footer, Ui.linear(-1, 68, 0f, 0, 16))
        val later = chip("忽略此版本", sizePx = 22f, padH = 28, padV = 14) { onLater?.invoke() }
        footer.addView(later, Ui.linear(-2, 60).also { it.rightMargin = 16 })
        footer.addView(primaryButton("立即更新", 22f) { onUpdate?.invoke() }, Ui.linear(-2, 60))
        onClose = { onLater?.invoke() }
    }

    private fun line(text: String): TextView =
        Ui.text(context, text, 20f, glassPal.textSub).apply { setLineSpacing(6f, 1f) }
}
