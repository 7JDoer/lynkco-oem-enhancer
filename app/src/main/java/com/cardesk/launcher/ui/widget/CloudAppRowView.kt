package com.cardesk.launcher.ui.widget

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.apkstore.ApkEntry
import com.cardesk.launcher.core.apkstore.ApkStore
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemSurfaceBg
import com.cardesk.launcher.ui.Ui

/**
 * 云端应用列表的一行（双风格卡片 + 清晰来源标签 + 大字号易点击）。
 */
object CloudAppRowView {

    fun build(
        context: Context,
        pal: Palette,
        entry: ApkEntry,
        index: Int,
        installed: Boolean,
        canUninstall: Boolean = false,
        isSystemUpdate: Boolean = false,
        onDownload: (ApkEntry) -> Unit,
        onUninstall: ((ApkEntry) -> Unit)? = null,
    ): View {
        val gp = OemGlassPalette.of(pal.night)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = oemSurfaceBg(context, gp, radiusDp = gp.tileRadiusDp, fillOverride = gp.softBg, specular = false)
            setPadding(20, 18, 20, 18)
        }

        val number = Ui.text(
            context,
            (index + 1).toString().padStart(2, '0'),
            26f, pal.accentInk, bold = true,
        ).apply {
            gravity = Gravity.CENTER
            background = oemCardBg(context, gp.accent, 0, oemDp(context, gp.buttonRadiusDp))
        }
        card.addView(number, LinearLayout.LayoutParams(68, 68))

        val mid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        card.addView(mid, LinearLayout.LayoutParams(0, -2, 1f).also {
            it.leftMargin = 18
            it.rightMargin = 16
        })

        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleText = Ui.text(
            context,
            entry.name.ifBlank { entry.file.substringAfterLast('/') },
            26f,
            gp.textMain,
            bold = true,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleRow.addView(titleText, LinearLayout.LayoutParams(0, -2, 1f))
        if (entry.sourceLabel == ApkStore.SOURCE_SELF) {
            val badge = Ui.text(context, "自建", 17f, gp.accent, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(12, 3, 12, 3)
                background = oemCardBg(context, gp.accentSoft, gp.accentBorder, oemDp(context, gp.pillRadiusDp))
            }
            titleRow.addView(badge, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 })
        }
        mid.addView(titleRow, LinearLayout.LayoutParams(-1, -2))

        val line1 = buildString {
            append(entry.file)
            if (entry.size > 0) append("  ·  ").append(size(entry.size))
        }
        mid.addView(
            Ui.text(context, line1, 20f, gp.textSub).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.MIDDLE
            },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 },
        )
        val line2 = buildString {
            if (entry.sourceLabel.isNotBlank()) {
                append(entry.sourceLabel).append("  ·  ")
            }
            append("更新于 ").append(if (entry.addedAt.length >= 10) entry.addedAt.take(10) else "未知")
        }
        mid.addView(
            Ui.text(context, line2, 18f, gp.textMuted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
        )

        val right = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        card.addView(right, LinearLayout.LayoutParams(-2, -2))
        val stateLabel = when {
            isSystemUpdate -> "已覆盖系统版"
            installed -> "已安装"
            else -> "可下载"
        }
        val state = Ui.text(
            context,
            stateLabel,
            19f,
            if (installed) gp.ok else gp.textMuted,
            bold = installed,
        ).apply { gravity = Gravity.END }
        right.addView(state, LinearLayout.LayoutParams(-2, -2))

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val btn: TextView = Ui.text(
            context,
            if (installed) "重新安装" else "下载",
            20f,
            if (installed) gp.textMain else pal.accentInk,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            minHeight = 54
            minWidth = 122
            background = if (installed) {
                oemCardBg(context, gp.cardBg, gp.border, oemDp(context, gp.buttonRadiusDp))
            } else {
                oemCardBg(context, gp.accent, 0, oemDp(context, gp.buttonRadiusDp))
            }
            setPadding(22, 12, 22, 12)
            oemAttachTactilePress(this)
            setOnClickListener { onDownload(entry) }
        }
        btnRow.addView(btn, LinearLayout.LayoutParams(-2, -2))

        if (canUninstall && onUninstall != null) {
            val uninstallBtn = Ui.text(
                context,
                if (isSystemUpdate) "退回原厂" else "卸载",
                20f,
                gp.danger,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                minHeight = 54
                minWidth = 110
                background = oemCardBg(context, gp.dangerSoft, gp.dangerBorder, oemDp(context, gp.buttonRadiusDp))
                setPadding(20, 12, 20, 12)
                oemAttachTactilePress(this)
                setOnClickListener { onUninstall(entry) }
            }
            btnRow.addView(uninstallBtn, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 })
        }
        right.addView(btnRow, LinearLayout.LayoutParams(-2, -2).also { it.topMargin = 10 })
        return card
    }

    private fun size(bytes: Long): String = when {
        bytes >= 1L shl 20 -> String.format("%.1f MB", bytes / 1048576f)
        bytes >= 1L shl 10 -> String.format("%.0f KB", bytes / 1024f)
        else -> "$bytes B"
    }
}
