package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.net.TransferFormat
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.core.update.R2Release
import com.cardesk.launcher.oem.widgets.OemPillProgressBar
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.ui.Ui

/**
 * 在线更新：拉 R2 上的更新清单 → 有新版本就下载并安装（重写，换源）。
 *
 * ## 更新源
 *
 * 读取 HTTPS 更新源（`ota.jdoer.com/oem-enhancer/e03/latest.json`），
 * 读出版本和安装包地址（强制 HTTPS + 64 位 SHA-256 校验）并与车机当前版本比对。
 *
 * 车机在国内访问 `api.github.com` 又慢又不稳，R2 走 Cloudflare 自己的 CDN。
 * 清单格式见 `core/update/R2Release.kt`。
 *
 * ## 检测时机：启动自动检测一次 + 手动
 *
 * 仅在用户主动打开本弹窗时检查更新（不在开机进桌面时自动请求或弹窗）；
 * 打开弹窗后自动发起检查，省去再手动点一次「检查更新」的多余操作。下载始终由用户确认后开始。
 *
 * ## 下载与安装
 *
 * 下载 → 校验长度和 SHA-256（清单给了才校验）→ 优先**静默安装**
 * （system 变体有 `INSTALL_PACKAGES`）；静默不行就退到系统安装器
 * （普通安装包唯一能走的路）。
 */
class UpdateDialog(
    context: Context,
    pal: Palette,
    private val autoDownload: R2Release? = null,
    private val autoCheckOnOpen: Boolean = true,
) :
    DialogSheet(context, pal, 880, 620, "在线更新") {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile
    private var alive = true
    private var checking = false
    private var downloading = false

    private val status = Ui.text(
        context,
        if (autoDownload == null && autoCheckOnOpen) "状态：正在检查更新…" else "状态：尚未检查",
        22f,
        glassPal.textMain,
        bold = true,
    ).apply {
        fontFeatureSettings = "tnum"
        includeFontPadding = false
    }
    private val detail = Ui.text(
        context,
        if (autoDownload == null && autoCheckOnOpen) "正在获取最新版本清单，请稍候…" else "",
        20f,
        glassPal.textMain,
    ).apply { setLineSpacing(8f, 1f) }
    private val bar = OemPillProgressBar(context).apply {
        max = 100
        progress = 0
        setColors(glassPal.divider, glassPal.accent)
        visibility = View.INVISIBLE
    }
    private val footer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    private val checkBtn: TextView = chip("重新检查", active = false, sizePx = 22f, padH = 30, padV = 14) { check() }
    private val downloadBtn: TextView = primaryButton("下载并更新", 22f) {
        pendingRelease?.let { rel -> download(rel) }
    }.apply { visibility = View.GONE }
    private var pendingRelease: R2Release? = null

    init {
        val content = flowContent()
        content.addView(section("版本信息"))
        content.addView(
            line("当前版本：${AppUpdate.versionLabel(context)}"),
            Ui.linear(-1, -2).apply { topMargin = 4 },
        )
        content.addView(status, Ui.linear(-1, -2).apply { topMargin = 10 })

        val detailScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.tileRadiusDp))
            setPadding(22, 18, 22, 18)
            addView(detail, FrameLayout.LayoutParams(-1, -2))
        }
        content.addView(detailScroll, Ui.linear(-1, 0, 1f, 0, 14))
        content.addView(bar, Ui.linear(-1, 14, 0f, 0, 14))
        content.addView(footer, Ui.linear(-1, 62, 0f, 0, 16))
        footer.addView(checkBtn, Ui.linear(-2, 60))
        footer.addView(downloadBtn, Ui.linear(-2, 60).apply { leftMargin = 14 })

        if (autoDownload != null) {
            handler.post {
                if (!alive) return@post
                onChecked(AppUpdate.CheckResult.Available(autoDownload, AppUpdate.versionLabel(context)))
                download(autoDownload)
            }
        } else if (autoCheckOnOpen) {
            setCheckEnabled(false)
            handler.post {
                if (!alive) return@post
                check()
            }
        }
    }

    private fun line(text: String): TextView =
        Ui.text(context, text, 20f, glassPal.textSub).apply { setLineSpacing(6f, 1f) }

    private fun setStatus(text: String) {
        if (status.text == text) return
        status.text = text
    }

    private fun setCheckEnabled(enabled: Boolean) {
        checkBtn.isEnabled = enabled
        checkBtn.alpha = if (enabled) 1f else 0.5f
    }

    private fun check() {
        if (checking || downloading) return
        checking = true
        setCheckEnabled(false)
        setStatus("状态：正在检查更新…")
        detail.text = "正在获取最新版本清单，请稍候…"
        bar.progress = 0
        bar.visibility = View.INVISIBLE
        pendingRelease = null
        downloadBtn.visibility = View.GONE
        Logx.event(
            LogTags.SETTING, "检查更新（手动触发）",
            "url" to AppUpdate.MANIFEST_URL,
        )
        Thread {
            val result = AppUpdate.check(context)
            handler.post {
                if (!alive) return@post
                checking = false
                setCheckEnabled(true)
                onChecked(result)
            }
        }.start()
    }

    private fun onChecked(result: AppUpdate.CheckResult) {
        when (result) {
            is AppUpdate.CheckResult.UpToDate -> {
                setStatus("状态：已是最新版本（${result.current}）")
                detail.text = "当前已安装最新版本：${result.latestVersion}，无需升级。"
            }
            is AppUpdate.CheckResult.Available -> {
                val r = result.release
                val asset = r.apk
                setStatus("状态：发现新版本 ${r.version}")
                val notes = r.notes.trim()
                detail.text = buildString {
                    append(r.name.ifBlank { r.tag.ifBlank { r.version } })
                    if (asset != null && asset.size > 0) {
                        append("  ·  ").append(TransferFormat.bytes(asset.size))
                    }
                    if (notes.isNotEmpty()) append("\n\n$notes")
                }
                pendingRelease = r
                downloadBtn.text = "下载并更新"
                downloadBtn.visibility = View.VISIBLE
            }
            is AppUpdate.CheckResult.Failed -> {
                setStatus("状态：检查失败")
                detail.text = "${result.reason}\n\n请确认车机网络已连接后重试。"
            }
        }
    }

    private fun download(release: R2Release, allowDowngrade: Boolean = false) {
        if (downloading) return
        downloading = true
        dismissOnBackdropTap = false
        setCheckEnabled(false)
        setStatus("状态：正在下载更新包…")
        bar.visibility = View.VISIBLE
        bar.progress = 0
        downloadBtn.visibility = View.GONE
        Thread {
            val file = AppUpdate.download(context, release) { p ->
                handler.post {
                    if (!alive) return@post
                    bar.progress = p
                    setStatus("状态：正在下载更新包（$p%）")
                }
            }
            if (file == null) {
                handler.post {
                    if (!alive) return@post
                    downloading = false
                    dismissOnBackdropTap = true
                    setCheckEnabled(true)
                    setStatus("状态：下载失败")
                    detail.text = "安装包未能下载完成，请检查车机网络后点击重试。"
                    downloadBtn.text = "重试下载"
                    downloadBtn.visibility = View.VISIBLE
                }
                return@Thread
            }
            handler.post {
                if (!alive) return@post
                bar.progress = 100
                setStatus("状态：下载完成，正在安装…")
            }
            val result = AppUpdate.install(context, file, allowDowngrade)
            handler.post {
                if (!alive) return@post
                downloading = false
                dismissOnBackdropTap = true
                setCheckEnabled(true)
                onInstalled(result)
            }
        }.start()
    }

    private fun onInstalled(result: AppUpdate.InstallResult) {
        when (result) {
            AppUpdate.InstallResult.Silent -> {
                setStatus("状态：已提交静默安装")
                detail.text = "新版本正在后台静默安装，桌面将自动刷新生效。"
            }
            is AppUpdate.InstallResult.Installer -> {
                setStatus("状态：已转交系统安装器")
                detail.text = "安装包已准备就绪，请在弹出的系统安装界面确认即可。"
            }
            is AppUpdate.InstallResult.Fail -> {
                setStatus("状态：安装未完成")
                detail.text = result.reason
                downloadBtn.text = "重试下载"
                downloadBtn.visibility = View.VISIBLE
            }
        }
    }

    override fun onDetachedFromWindow() {
        alive = false
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}

/** 重启确认：后台异步下发重启指令，不阻塞主线程，危险确认按钮使用 danger 语义色。 */
class RestartDialog(context: Context, pal: Palette) : DialogSheet(context, pal, 740, 360, "重启车机") {

    init {
        val content = flowContent()
        content.addView(
            Ui.text(context, "重启将关闭当前全部应用并重新启动车机系统，约需 40 秒。行车中请勿操作，确认现在重启吗？", 22f, glassPal.textMain).apply {
                setLineSpacing(8f, 1f)
            },
            Ui.linear(-1, -2).apply { topMargin = 8 },
        )
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        content.addView(footer, Ui.linear(-1, 64, 0f, 0, 28))
        footer.addView(chip("取消", sizePx = 22f, padH = 30, padV = 14) { onClose?.invoke() }, Ui.linear(-2, 58, 0f, 14))
        footer.addView(dangerButton("立即重启", 22f) {
            Logx.event(LogTags.SETTING, "确认重启车机")
            val appCtx = context.applicationContext
            onClose?.invoke()
            Thread({
                val ok = com.cardesk.launcher.core.SystemOps.reboot(appCtx) || runCatching {
                    Runtime.getRuntime().exec(arrayOf("su", "-c", "reboot")).waitFor() == 0
                }.getOrDefault(false)
                if (ok) {
                    Logx.i(LogTags.SETTING, "重启命令已下发")
                } else {
                    Logx.w(LogTags.SETTING, "重启命令下发失败：无系统重启权限")
                }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(
                        appCtx,
                        if (ok) "已发送重启指令" else "当前系统不支持一键重启，请长按电源键重启车机",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }, "cardesk-reboot").start()
        }, Ui.linear(-2, 58))
    }
}
