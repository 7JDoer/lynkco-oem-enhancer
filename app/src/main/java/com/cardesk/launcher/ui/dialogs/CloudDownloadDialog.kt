package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.apkstore.ApkEntry
import com.cardesk.launcher.core.apkstore.ApkStore
import com.cardesk.launcher.core.net.TransferFormat
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.oem.widgets.OemPillProgressBar
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.anim.Motion
import java.io.File

/**
 * 云端应用「下载 + 安装」进度弹窗。
 */
class CloudDownloadDialog(
    context: Context,
    pal: Palette,
    private val entry: ApkEntry,
    private val downloader: (ApkEntry, (Int) -> Unit, (Long, Long, Long) -> Unit) -> File? =
        { e, onPercent, onDetail ->
            ApkStore.download(context.applicationContext, e, onPercent, onDetail)
        },
    private val installer: (File) -> AppUpdate.InstallResult =
        { f -> ApkStore.install(context.applicationContext, f) },
    private val onInstalled: ((String?) -> Unit)? = null,
) : DialogSheet(context, pal, 780, 640, "下载安装") {

    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var alive = true

    private val title = Ui.text(context, entry.name.ifBlank { entry.file }, 32f, glassPal.textMain, bold = true)
    private val percentText = Ui.text(context, "0%", 52f, glassPal.accent, bold = true).apply {
        fontFeatureSettings = "tnum"
    }
    private val bar = OemPillProgressBar(context).apply {
        max = 100
        progress = 0
        setColors(glassPal.divider, glassPal.accent)
    }
    private val speedText = Ui.text(context, "速度：—", 21f, glassPal.textSub).apply {
        fontFeatureSettings = "tnum"
    }
    private val bytesText = Ui.text(context, "", 20f, glassPal.textSub).apply {
        fontFeatureSettings = "tnum"
    }
    private val statusText = Ui.text(context, "准备下载…", 22f, glassPal.textMain, bold = true)
    private val resultText = Ui.text(context, "", 20f, glassPal.textSub).apply { setLineSpacing(8f, 1f) }
    private val footer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }

    private var retryBtn: TextView? = null
    private var busy = false

    val isRunning: Boolean get() = busy

    private var lastRead = 0L
    private var lastDetailAt = 0L
    private var lastUiAt = 0L

    init {
        val content = flowContent()
        content.addView(title, Ui.linear(-1, -2))
        if (entry.size > 0) {
            content.addView(
                Ui.text(context, "安装包大小：${TransferFormat.bytes(entry.size)}", 20f, glassPal.textSub),
                Ui.linear(-1, -2).also { it.topMargin = 6 },
            )
        }
        content.addView(section("下载进度"), Ui.linear(-1, -2).also { it.topMargin = 18 })
        content.addView(percentText, Ui.linear(-1, -2).also { it.topMargin = 6 })
        content.addView(bar, Ui.linear(-1, 14, 0f, 0, 12))
        content.addView(speedText, Ui.linear(-1, -2).also { it.topMargin = 14 })
        content.addView(bytesText, Ui.linear(-1, -2).also { it.topMargin = 6 })
        content.addView(statusText, Ui.linear(-1, -2).also { it.topMargin = 18 })
        content.addView(resultText, Ui.linear(-1, -2).also { it.topMargin = 8 })
        content.addView(footer, Ui.linear(-1, 64, 0f, 0, 18))

        main.post { if (alive) startDownload() }
    }

    override fun onDetachedFromWindow() {
        alive = false
        main.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }

    private fun setPercent(text: String) {
        if (percentText.text == text) return
        Motion.nudge(percentText)
        percentText.text = text
    }

    fun startDownload() {
        if (busy) return
        busy = true
        dismissOnBackdropTap = false
        retryBtn?.let { footer.removeView(it) }
        retryBtn = null
        setPercent("0%")
        bar.progress = 0
        speedText.text = "速度：—"
        bytesText.text = ""
        resultText.text = ""
        statusText.text = "正在下载…"
        statusText.setTextColor(glassPal.textMain)
        lastRead = 0L
        lastDetailAt = 0L
        lastUiAt = 0L

        Thread({
            val file = downloader(
                entry,
                { p -> main.post { if (alive) onPercent(p) } },
                { read, total, elapsed -> main.post { if (alive) onDetail(read, total, elapsed) } },
            )
            if (file == null) {
                main.post { if (alive) onFailed("下载失败：请检查车机网络后重试") }
                return@Thread
            }
            main.post {
                if (!alive) return@post
                setPercent("100%")
                bar.progress = 100
                statusText.text = "下载完成，正在安装…"
                bytesText.text = if (entry.size > 0) {
                    "已下载 ${TransferFormat.bytes(entry.size)} / 共 ${TransferFormat.bytes(entry.size)}"
                } else {
                    "已下载 ${TransferFormat.bytes(file.length())}"
                }
            }
            val parsedPkg = runCatching {
                context.applicationContext.packageManager.getPackageArchiveInfo(file.absolutePath, 0)?.packageName
            }.getOrNull()
            val result = runCatching { installer(file) }.getOrElse {
                AppUpdate.InstallResult.Fail(it.message ?: "安装异常")
            }
            main.post { if (alive) onInstalledResult(result, parsedPkg) }
        }, "cloud-download-${entry.file}").start()
    }

    private fun onPercent(p: Int) {
        if (!busy) return
        setPercent(TransferFormat.percent(p))
        bar.progress = p.coerceIn(0, 100)
    }

    private fun onDetail(read: Long, total: Long, elapsed: Long) {
        if (!busy) return
        val now = System.currentTimeMillis()
        if (lastDetailAt > 0L) {
            val speed = TransferFormat.speedOf(read - lastRead, elapsed - lastDetailAt)
            if (speed > 0.0) speedText.text = "速度：${TransferFormat.speed(speed)}"
        }
        lastRead = read
        lastDetailAt = elapsed
        if (now - lastUiAt < 200L) return
        lastUiAt = now
        bytesText.text = if (total > 0) {
            "已下载 ${TransferFormat.bytes(read)} / 共 ${TransferFormat.bytes(total)} · 已用 ${elapsed / 1000}s"
        } else {
            "已下载 ${TransferFormat.bytes(read)} · 已用 ${elapsed / 1000}s"
        }
    }

    private fun onInstalledResult(result: AppUpdate.InstallResult, parsedPkg: String?) {
        busy = false
        dismissOnBackdropTap = true
        statusText.setTextColor(glassPal.textMain)
        when (result) {
            AppUpdate.InstallResult.Silent -> {
                statusText.text = "安装完成"
                resultText.text = "已提交静默安装，完成后即可生效。"
                setPercent("100%")
                bar.progress = 100
                onInstalled?.invoke(parsedPkg)
                Toast.makeText(context, "${entry.name}：已提交静默安装", Toast.LENGTH_LONG).show()
            }
            is AppUpdate.InstallResult.Installer -> {
                statusText.text = "已转交系统安装器"
                resultText.text = "安装包已准备就绪，请在弹出的系统安装界面确认即可。"
                setPercent("100%")
                bar.progress = 100
                onInstalled?.invoke(parsedPkg)
                Toast.makeText(context, "${entry.name}：请在系统安装界面确认", Toast.LENGTH_LONG).show()
            }
            is AppUpdate.InstallResult.Fail -> onFailed("安装失败：${result.reason}")
        }
    }

    private fun onFailed(reason: String) {
        busy = false
        dismissOnBackdropTap = true
        statusText.text = "操作失败"
        statusText.setTextColor(glassPal.danger)
        resultText.text = reason
        if (retryBtn == null) {
            retryBtn = primaryButton("重试", 22f) { startDownload() }
            footer.addView(retryBtn, Ui.linear(-2, 58))
        }
        Toast.makeText(context, "${entry.name}：$reason", Toast.LENGTH_LONG).show()
    }
}
