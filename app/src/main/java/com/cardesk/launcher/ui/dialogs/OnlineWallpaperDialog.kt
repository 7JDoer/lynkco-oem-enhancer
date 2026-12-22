package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.net.TransferFormat
import com.cardesk.launcher.core.wallpaperstore.OnlineWallpaperEntry
import com.cardesk.launcher.core.wallpaperstore.WallpaperKind
import com.cardesk.launcher.core.wallpaperstore.WallpaperStore
import com.cardesk.launcher.oem.widgets.OemPillProgressBar
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemSurfaceBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.anim.Motion
import java.io.File
import java.util.concurrent.Executors

/**
 * 在线壁纸资源浏览弹窗（Cloudflare R2：`cardesk/wallpapers.json`）。
 *
 * 支持按「全部 / 静态壁纸 / 动态壁纸」筛选，异步拉取清单与预览缩略图，
 * 点选后通过内嵌 [WallpaperDownloadDialog] 显示实时进度并下载应用到桌面。
 */
class OnlineWallpaperDialog(
    context: Context,
    pal: Palette,
    private val fetcher: () -> WallpaperStore.FetchResult = {
        WallpaperStore.fetchIndex(context.applicationContext)
    },
    private val onApplied: (WallpaperKind, Boolean) -> Unit = { _, _ -> },
) : DialogSheet(context, pal, 1380, 760, "在线壁纸资源") {

    private val main = Handler(Looper.getMainLooper())
    private val thumbExecutor = Executors.newFixedThreadPool(2)

    @Volatile
    private var alive = true
    private var loading = false
    private var allItems: List<OnlineWallpaperEntry> = emptyList()
    private var downloadDialog: WallpaperDownloadDialog? = null

    private val subtitleView = Ui.text(context, "自建云端静态壁纸库 · ota.jdoer.com", 20f, glassPal.textSub)
    private val statusText = Ui.text(context, "正在加载在线壁纸清单…", 20f, glassPal.textSub)
    private val gridBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val refreshBtn: TextView

    init {
        addTitle(sizePx = 34f)
        addClose()

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBar.addView(subtitleView, LinearLayout.LayoutParams(0, -2, 1f))
        refreshBtn = primaryButton("刷新列表", 20f) { refresh() }
        topBar.addView(refreshBtn, LinearLayout.LayoutParams(-2, 54).also { it.leftMargin = 14 })
        place(topBar, 36, 114, panelWidth - 72, 60)

        place(statusText, 36, 182, panelWidth - 72, 34)

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(gridBox, FrameLayout.LayoutParams(-1, -2))
        }
        place(scroll, 36, 224, panelWidth - 72, panelHeight - 224 - 28)

        main.post { if (alive) refresh() }
    }

    fun handleBackPress(): Boolean {
        if (downloadDialog != null) {
            dismissDownload(animate = true)
            return true
        }
        return false
    }

    override fun onDetachedFromWindow() {
        alive = false
        main.removeCallbacksAndMessages(null)
        thumbExecutor.shutdownNow()
        super.onDetachedFromWindow()
    }

    private fun refresh() {
        if (loading) return
        loading = true
        refreshBtn.isEnabled = false
        refreshBtn.alpha = 0.55f
        statusText.text = "正在加载在线壁纸清单…"
        Thread({
            val res = fetcher()
            main.post {
                if (!alive) return@post
                loading = false
                refreshBtn.isEnabled = true
                refreshBtn.alpha = 1f
                when (res) {
                    is WallpaperStore.FetchResult.Ok -> {
                        allItems = res.index.items.filter { it.kind == WallpaperKind.STATIC }
                        val date = res.index.updatedAt.take(10)
                        statusText.text = if (allItems.isEmpty()) {
                            "暂无在线壁纸，请稍后点刷新重试"
                        } else {
                            "共 ${allItems.size} 张高清静态壁纸" +
                                if (date.isNotEmpty()) " · 更新于 $date" else ""
                        }
                        renderGrid()
                    }
                    is WallpaperStore.FetchResult.Failed -> {
                        statusText.text = "加载壁纸清单失败：${res.reason}"
                    }
                }
            }
        }, "online-wallpaper-index").start()
    }

    private fun renderGrid() {
        gridBox.removeAllViews()
        val visible = allItems
        if (visible.isEmpty()) {
            gridBox.addView(
                Ui.text(context, "云端暂无在线壁纸资源，请稍后点刷新重试。", 22f, glassPal.textSub).apply {
                    setLineSpacing(8f, 1f)
                    setPadding(8, 24, 8, 24)
                },
                LinearLayout.LayoutParams(-1, -2),
            )
            return
        }
        for (pair in visible.chunked(2)) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { idx, entry ->
                val card = buildCard(entry)
                row.addView(
                    card,
                    LinearLayout.LayoutParams(0, -2, 1f).also {
                        if (idx > 0) it.leftMargin = 18
                    },
                )
            }
            if (pair.size == 1) {
                row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).also { it.leftMargin = 18 })
            }
            gridBox.addView(row, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 18 })
        }
    }

    private fun buildCard(entry: OnlineWallpaperEntry): View {
        val gp = glassPal
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = oemSurfaceBg(context, gp, radiusDp = gp.tileRadiusDp, fillOverride = gp.softBg, strokeOverride = gp.border)
            setPadding(16, 16, 16, 16)
        }

        val previewBox = FrameLayout(context).apply {
            background = oemCardBg(context, gp.cardBg, gp.border, oemDp(context, gp.buttonRadiusDp))
            clipToOutline = true
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        previewBox.addView(iv, FrameLayout.LayoutParams(-1, -1))

        val placeholder = Ui.text(context, "加载预览中…", 20f, gp.textSub).apply { gravity = Gravity.CENTER }
        previewBox.addView(placeholder, FrameLayout.LayoutParams(-1, -1))
        card.addView(previewBox, LinearLayout.LayoutParams(-1, 210))

        if (entry.thumbUrl.isNotBlank()) {
            loadThumbInto(entry.thumbUrl, iv, placeholder)
        }

        card.addView(
            Ui.text(context, entry.name, 24f, gp.textMain, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 },
        )
        val meta = buildList {
            if (entry.size > 0) add(TransferFormat.bytes(entry.size))
            if (entry.addedAt.length >= 10) add(entry.addedAt.take(10))
        }.joinToString("  ·  ")
        if (meta.isNotEmpty()) {
            card.addView(
                Ui.text(context, meta, 18f, gp.textSub).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
            )
        }

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (entry.kind == WallpaperKind.STATIC) {
            btnRow.addView(
                actionPill("设为日间静态", primary = true) { openDownload(entry, asNightVideo = false) },
                LinearLayout.LayoutParams(0, 54, 1f),
            )
            btnRow.addView(
                actionPill("设为夜间静态", primary = false) { openDownload(entry, asNightVideo = true) },
                LinearLayout.LayoutParams(0, 54, 1f).also { it.leftMargin = 10 },
            )
        } else {
            btnRow.addView(
                actionPill("设为日间动态", primary = true) { openDownload(entry, asNightVideo = false) },
                LinearLayout.LayoutParams(0, 54, 1f),
            )
            btnRow.addView(
                actionPill("设为夜间动态", primary = false) { openDownload(entry, asNightVideo = true) },
                LinearLayout.LayoutParams(0, 54, 1f).also { it.leftMargin = 10 },
            )
        }
        card.addView(btnRow, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 14 })
        return card
    }

    private fun actionPill(label: String, primary: Boolean, onClick: () -> Unit): TextView {
        val gp = glassPal
        val r = oemDp(context, gp.buttonRadiusDp)
        return Ui.text(
            context,
            label,
            20f,
            if (primary) gp.accentInk else gp.textMain,
            bold = primary,
        ).apply {
            gravity = Gravity.CENTER
            background = if (primary) oemPillBg(gp.accent, r) else oemCardBg(context, gp.elevatedBg, gp.border, r)
            setPadding(18, 10, 18, 10)
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
        }
    }

    private fun loadThumbInto(url: String, iv: ImageView, placeholder: View) {
        runCatching {
            thumbExecutor.execute {
                val bmp: Bitmap? = WallpaperStore.loadThumbnail(context.applicationContext, url)
                if (bmp != null) {
                    main.post {
                        if (!alive) return@post
                        iv.setImageBitmap(bmp)
                        placeholder.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun openDownload(entry: OnlineWallpaperEntry, asNightVideo: Boolean) {
        dismissDownload(animate = false)
        val dlg = WallpaperDownloadDialog(
            context = context,
            pal = pal,
            entry = entry,
            asNightVideo = asNightVideo,
            onApplied = { kind, night ->
                onApplied(kind, night)
            },
        )
        dlg.onClose = { dismissDownload(animate = true) }
        downloadDialog = dlg
        addView(dlg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun dismissDownload(animate: Boolean) {
        val dlg = downloadDialog ?: return
        downloadDialog = null
        if (animate) {
            dlg.dismissAnimated { removeView(dlg) }
        } else {
            removeView(dlg)
        }
    }
}

/**
 * 在线壁纸下载与导入进度弹窗（对齐 [CloudDownloadDialog] 的视觉与交互）。
 */
class WallpaperDownloadDialog(
    context: Context,
    pal: Palette,
    private val entry: OnlineWallpaperEntry,
    private val asNightVideo: Boolean = false,
    private val downloader: (OnlineWallpaperEntry, (Int) -> Unit, (Long, Long, Long) -> Unit) -> File? =
        { e, onPercent, onDetail ->
            WallpaperStore.download(context.applicationContext, e, onPercent, onDetail)
        },
    private val applier: (OnlineWallpaperEntry, File, Boolean) -> WallpaperStore.ApplyResult =
        { e, f, night ->
            WallpaperStore.applyDownloaded(context.applicationContext, e, f, night)
        },
    private val onApplied: (WallpaperKind, Boolean) -> Unit = { _, _ -> },
) : DialogSheet(context, pal, 780, 620, "下载壁纸") {

    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var alive = true
    private val title = Ui.text(context, entry.name, 32f, glassPal.textMain, bold = true)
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
    private var lastRead = 0L
    private var lastDetailAt = 0L
    private var lastUiAt = 0L

    init {
        val content = flowContent()
        content.addView(title, Ui.linear(-1, -2))
        val targetLabel = when {
            entry.kind == WallpaperKind.STATIC && asNightVideo -> "夜间静态壁纸"
            entry.kind == WallpaperKind.STATIC -> "日间静态壁纸"
            asNightVideo -> "夜间动态壁纸"
            else -> "日间动态壁纸"
        }
        val sizeStr = if (entry.size > 0) " · ${TransferFormat.bytes(entry.size)}" else ""
        content.addView(
            Ui.text(context, "$targetLabel$sizeStr", 20f, glassPal.textSub),
            Ui.linear(-1, -2).also { it.topMargin = 6 },
        )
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
                statusText.text = "下载完成，正在导入壁纸…"
                bytesText.text = "已下载 ${TransferFormat.bytes(file.length())}"
            }
            val result = runCatching { applier(entry, file, asNightVideo) }.getOrElse {
                WallpaperStore.ApplyResult.Failed(it.message ?: "壁纸导入异常")
            }
            main.post { if (alive) onApplyResult(result) }
        }, "wallpaper-download-${entry.file}").start()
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

    private fun onApplyResult(result: WallpaperStore.ApplyResult) {
        busy = false
        dismissOnBackdropTap = true
        statusText.setTextColor(glassPal.textMain)
        when (result) {
            is WallpaperStore.ApplyResult.StaticApplied -> {
                statusText.text = if (result.night) "已设为夜间静态壁纸" else "已设为日间静态壁纸"
                resultText.text = "「${entry.name}」已裁切适配车机分辨率并生效。"
                setPercent("100%")
                bar.progress = 100
                onApplied(WallpaperKind.STATIC, result.night)
                Toast.makeText(
                    context,
                    if (result.night) "已设为夜间静态壁纸：${entry.name}" else "已设为日间静态壁纸：${entry.name}",
                    Toast.LENGTH_SHORT,
                ).show()
            }
            is WallpaperStore.ApplyResult.VideoApplied -> {
                statusText.text = if (result.night) "已设为夜间动态壁纸" else "已应用为动态壁纸"
                resultText.text = result.warning ?: "「${entry.name}」已导入并启用。"
                setPercent("100%")
                bar.progress = 100
                onApplied(WallpaperKind.VIDEO, result.night)
                Toast.makeText(context, "已应用动态壁纸：${entry.name}", Toast.LENGTH_SHORT).show()
            }
            is WallpaperStore.ApplyResult.Failed -> onFailed(result.reason)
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
