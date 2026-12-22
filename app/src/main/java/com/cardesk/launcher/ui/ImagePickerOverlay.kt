package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.ImageLibrary
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemIsNight
import com.cardesk.launcher.oem.widgets.oemSurfaceBg
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec

/**
 * **应用内图片选择器**（不依赖系统相册，支持多图批量勾选同时导入）。
 *
 * - 扫描 `Pictures` / `DCIM` / `Download` / `Download/CarDesk` 等目录下的本地图片；
 * - 默认开启多选模式：点按列表行勾选/取消，支持「全选 / 取消全选」与「导入已选 (N)」；
 * - 兼容仅设置 [onPick] 的单图调用方（单选时自动触发 [onPick]）。
 */
class ImagePickerOverlay(
    context: Context,
    private val multiSelect: Boolean = true,
) : FrameLayout(context) {

    companion object {
        private const val PANEL_W = 920
        private const val PANEL_MAX_H = 820
        private const val LIST_H = 440
        private const val ITEM_H = 116
        private const val THUMB = 96
        private const val HEADER_TEXT = 30f
        private const val ITEM_TEXT = 22f
        private const val META_TEXT = 18f
        private const val STATUS_TEXT = 19f
        private const val BUTTON_TEXT = 20f
    }

    /** 单图回调（兼容旧调用方）。 */
    var onPick: ((ImageLibrary.Item) -> Unit)? = null

    /** 多图批量导入回调。 */
    var onPickMultiple: ((List<ImageLibrary.Item>) -> Unit)? = null

    /** 点了「用系统选择器」。 */
    var onUseSystemPicker: (() -> Unit)? = null

    /** 底部留白（E03 原厂底栏高度），保证弹窗垂直居中在安全区域内。 */
    var bottomReservePx: Int = 0

    /** 关闭退场完成后的回调（供宿主移除视图）。 */
    var onDismiss: (() -> Unit)? = null

    private val glassPal = OemGlassPalette.of(oemIsNight(context))
    private val corePal = glassPal.toCorePalette()
    private val main = Handler(Looper.getMainLooper())
    private val scrim = View(context)
    private val panel = LinearLayout(context)
    private val statusText = Ui.text(context, "正在扫描…", STATUS_TEXT, glassPal.textSub)
    private val selectAllBtn: TextView
    private val confirmBtn: TextView
    private val listBox = LinearLayout(context)
    private var opened = false
    private var scanning = false
    private var scanGen = 0

    private var scannedItems: List<ImageLibrary.Item> = emptyList()
    private val selectedPaths = LinkedHashSet<String>()
    private val rowRefs = LinkedHashMap<String, Pair<LinearLayout, TextView>>()
    private val thumbRefs = LinkedHashMap<String, ImageView>()

    init {
        scrim.setBackgroundColor(if (glassPal.night) 0xA8000000.toInt() else 0x7A0B1220)
        scrim.isClickable = true
        scrim.setOnClickListener { hide() }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(30, 26, 30, 26)
        panel.background = oemSurfaceBg(context, glassPal, radiusDp = glassPal.cardRadiusDp, elevated = true)
        panel.isClickable = true
        addView(panel, LayoutParams(PANEL_W, ViewGroup.LayoutParams.WRAP_CONTENT))

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val header = Ui.text(
            context,
            if (multiSelect) "选择壁纸图片（支持多选）" else "选择壁纸图片",
            HEADER_TEXT,
            glassPal.textMain,
            bold = true,
        )
        header.setPadding(4, 0, 0, 0)
        headerRow.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        selectAllBtn = Ui.text(context, "全选", 19f, glassPal.accent, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(22, 10, 22, 10)
            background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.buttonRadiusDp))
            isClickable = true
            visibility = if (multiSelect) View.VISIBLE else View.GONE
            oemAttachTactilePress(this)
            setOnClickListener { toggleSelectAll() }
        }
        headerRow.addView(selectAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 52))
        panel.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        statusText.setPadding(4, 10, 0, 14)
        panel.addView(statusText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LIST_H))

        listBox.orientation = LinearLayout.VERTICAL
        scroll.addView(listBox, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        confirmBtn = Ui.text(context, "导入已选", BUTTON_TEXT, corePal.accentInk, bold = true).apply {
            gravity = Gravity.CENTER
            background = oemCardBg(context, glassPal.accent, 0, oemDp(context, glassPal.buttonRadiusDp))
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { commitSelection() }
        }

        val footer = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        if (multiSelect) {
            footer.addView(
                confirmBtn,
                LinearLayout.LayoutParams(0, 58, 1.35f).apply { rightMargin = 12 },
            )
        }
        footer.addView(
            button("重新扫描", glassPal.accent) { startScan() },
            LinearLayout.LayoutParams(0, 58, 0.9f).apply { rightMargin = 12 },
        )
        footer.addView(
            button("系统选择器", glassPal.textMain) {
                hide(notifyDismiss = false)
                onUseSystemPicker?.invoke()
            },
            LinearLayout.LayoutParams(0, 58, 0.95f).apply { rightMargin = 12 },
        )
        footer.addView(
            button("取消", glassPal.textSub) { hide() },
            LinearLayout.LayoutParams(0, 58, 0.75f),
        )
        footer.setPadding(0, 18, 0, 0)
        panel.addView(footer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        updateSelectionUi()
        visibility = View.GONE
    }

    private fun button(label: String, color: Int, onClick: () -> Unit): TextView {
        val tv = Ui.text(context, label, BUTTON_TEXT, color, bold = true)
        tv.gravity = Gravity.CENTER
        tv.background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.buttonRadiusDp))
        tv.isClickable = true
        oemAttachTactilePress(tv)
        tv.setOnClickListener { onClick() }
        return tv
    }

    /** 打开面板并开始扫描。 */
    fun show() {
        opened = true
        selectedPaths.clear()
        visibility = View.VISIBLE
        Motion.enterSheet(panel, scrim)
        startScan()
        Logx.event(LogTags.SETTING, "图片库：打开选择器", "multi" to multiSelect)
    }

    fun hide(notifyDismiss: Boolean = true) {
        if (!opened) return
        opened = false
        scanGen++
        panel.animate().cancel()
        panel.animate().withEndAction(null)
        scrim.animate().cancel()
        scrim.animate().alpha(0f).setDuration(MotionSpec.SHEET_EXIT_DURATION).start()
        panel.animate()
            .alpha(0f)
            .scaleX(MotionSpec.SHEET_ENTER_SCALE)
            .scaleY(MotionSpec.SHEET_ENTER_SCALE)
            .translationY(MotionSpec.SHEET_SLIDE_PX)
            .setDuration(MotionSpec.SHEET_EXIT_DURATION)
            .setInterpolator(Motion.EMPHASIS)
            .withEndAction {
                panel.animate().withEndAction(null)
                visibility = View.GONE
                panel.alpha = 1f
                panel.scaleX = 1f
                panel.scaleY = 1f
                panel.translationY = 0f
                scrim.alpha = 1f
                if (notifyDismiss) onDismiss?.invoke()
            }
            .start()
        Logx.event(LogTags.SETTING, "图片库：关闭选择器")
    }

    val isOpen: Boolean get() = opened

    /** 扫描 + 渐进解缩略图（后台线程，先秒出列表再逐张填充缩略图）。 */
    fun startScan() {
        if (scanning) return
        scanning = true
        val gen = ++scanGen
        scannedItems = emptyList()
        selectedPaths.clear()
        rowRefs.clear()
        thumbRefs.clear()
        statusText.text = "正在扫描本地图片…"
        listBox.removeAllViews()
        updateSelectionUi()
        val ctx = context.applicationContext
        Thread {
            val items = ImageLibrary.scanLibrary(ctx)
            main.post {
                scanning = false
                if (!opened || gen != scanGen) return@post
                showItems(items)
            }
            for (item in items) {
                if (!opened || gen != scanGen) break
                val bmp = decodeThumb(item.path) ?: continue
                main.post {
                    if (!opened || gen != scanGen) return@post
                    thumbRefs[item.path]?.setImageBitmap(bmp)
                }
            }
        }.start()
    }

    private fun decodeThumb(path: String): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= THUMB && bounds.outHeight / (sample * 2) >= THUMB) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(path, opts)
    }.getOrNull()

    private fun showItems(items: List<ImageLibrary.Item>) {
        scannedItems = items
        selectedPaths.clear()
        rowRefs.clear()
        thumbRefs.clear()
        listBox.removeAllViews()
        if (items.isEmpty()) {
            statusText.text = "未找到本地图片"
            val tip = Ui.text(
                context,
                "把壁纸图片放入车机的 ${ImageLibrary.SHARE_DIR_NAME}、Pictures 或 DCIM 目录" +
                    "（可通过 U 盘拷贝，或直接使用「在线壁纸库」），放入后点「重新扫描」。\n" +
                    "也可以点「系统选择器」从系统文件管理器导入。",
                META_TEXT,
                glassPal.textSub,
            ).apply {
                setLineSpacing(8f, 1f)
                setPadding(6, 8, 6, 0)
            }
            listBox.addView(tip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            updateSelectionUi()
            return
        }
        for (item in items) {
            listBox.addView(
                row(item),
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ITEM_H).apply { bottomMargin = 10 },
            )
        }
        updateSelectionUi()
    }

    private fun row(item: ImageLibrary.Item): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(14, 10, 16, 10)
            isClickable = true
            oemAttachTactilePress(this)
        }

        val thumbRadius = oemDp(context, glassPal.buttonRadiusDp)
        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, thumbRadius)
            clipToOutline = true
        }
        thumbRefs[item.path] = image
        box.addView(image, LinearLayout.LayoutParams(THUMB, THUMB).apply { rightMargin = 16 })

        val textBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val name = Ui.text(context, item.name, ITEM_TEXT, glassPal.textMain, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }
        textBox.addView(name, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val meta = buildList {
            add(ImageLibrary.formatSize(item.sizeBytes))
            if (item.modifiedAt > 0L) add(formatDate(item.modifiedAt))
            if (item.path.isNotEmpty()) add(item.path)
        }.joinToString("  ·  ")
        val metaText = Ui.text(context, meta, META_TEXT, glassPal.textSub).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, 6, 0, 0)
        }
        textBox.addView(metaText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        box.addView(textBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val checkBadge = Ui.text(context, "", 20f, corePal.accentInk, bold = true).apply {
            gravity = Gravity.CENTER
            visibility = if (multiSelect) View.VISIBLE else View.GONE
        }
        box.addView(checkBadge, LinearLayout.LayoutParams(38, 38).apply { leftMargin = 14 })
        rowRefs[item.path] = box to checkBadge

        box.setOnClickListener {
            if (!multiSelect) {
                Logx.event(
                    LogTags.SETTING,
                    "图片库：选中图片",
                    "name" to item.name,
                    "size" to item.sizeBytes,
                    "path" to item.path,
                )
                hide(notifyDismiss = false)
                onPick?.invoke(item)
                return@setOnClickListener
            }
            if (!selectedPaths.add(item.path)) {
                selectedPaths.remove(item.path)
            }
            paintRowSelection(item.path)
            updateSelectionUi()
        }
        paintRowSelection(item.path)
        return box
    }

    private fun paintRowSelection(path: String) {
        val pair = rowRefs[path] ?: return
        val selected = path in selectedPaths
        val tileRadius = oemDp(context, glassPal.tileRadiusDp)
        pair.first.background = if (selected) {
            oemCardBg(context, glassPal.accentSoft, glassPal.accentBorder, tileRadius, strokeDp = 2)
        } else {
            oemCardBg(context, glassPal.softBg, glassPal.border, tileRadius)
        }
        pair.second.text = if (selected) "✓" else ""
        pair.second.background = if (selected) {
            Ui.round(glassPal.accent, 19f)
        } else {
            Ui.round(glassPal.cardBg, 19f, 1.5f, glassPal.border)
        }
    }

    private fun toggleSelectAll() {
        if (scannedItems.isEmpty()) return
        val allSelected = selectedPaths.size == scannedItems.size
        selectedPaths.clear()
        if (!allSelected) {
            scannedItems.forEach { selectedPaths.add(it.path) }
        }
        scannedItems.forEach { paintRowSelection(it.path) }
        updateSelectionUi()
    }

    private fun updateSelectionUi() {
        val total = scannedItems.size
        val sel = selectedPaths.size
        if (multiSelect) {
            if (total > 0) {
                statusText.text = if (sel > 0) {
                    "已选 $sel / $total 张图片，点「导入已选」批量导入"
                } else {
                    "找到 $total 张图片，可勾选多张同时导入"
                }
            }
            selectAllBtn.visibility = if (total > 0) View.VISIBLE else View.GONE
            selectAllBtn.text = if (total > 0 && sel == total) "取消全选" else "全选"
            confirmBtn.text = if (sel > 0) "导入已选 ($sel)" else "导入已选"
            confirmBtn.alpha = if (sel > 0) 1f else 0.45f
            confirmBtn.isEnabled = sel > 0
        } else if (total > 0) {
            statusText.text = "找到 $total 张图片，点一张即可导入"
        }
    }

    private fun commitSelection() {
        if (selectedPaths.isEmpty()) return
        val chosen = scannedItems.filter { it.path in selectedPaths }
        if (chosen.isEmpty()) return
        Logx.event(
            LogTags.SETTING,
            "图片库：批量选中图片",
            "count" to chosen.size,
            "first" to chosen.first().name,
        )
        hide(notifyDismiss = false)
        val multi = onPickMultiple
        if (multi != null) {
            multi.invoke(chosen)
        } else {
            onPick?.invoke(chosen.first())
        }
    }

    private fun formatDate(ms: Long): String {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = ms
        return String.format(
            "%04d-%02d-%02d",
            cal.get(java.util.Calendar.YEAR),
            cal.get(java.util.Calendar.MONTH) + 1,
            cal.get(java.util.Calendar.DAY_OF_MONTH),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!opened) return
        val availH = (height - bottomReservePx).coerceAtLeast(360)
        val maxH = minOf(PANEL_MAX_H, availH - 48)
        val pw = minOf(PANEL_W, width - 48).coerceAtLeast(480)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(pw, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST),
        )
        val top = ((availH - panel.measuredHeight) / 2).coerceAtLeast(24)
        panel.layout(
            (width - pw) / 2,
            top,
            (width + pw) / 2,
            top + panel.measuredHeight,
        )
    }
}
