package com.cardesk.launcher.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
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
        private const val PANEL_W = 860
        private const val PANEL_MAX_H = 780
        private const val LIST_H = 470
        private const val ITEM_H = 112
        private const val THUMB = 96
        private const val HEADER_TEXT = 22f
        private const val ITEM_TEXT = 20f
        private const val META_TEXT = 15f
        private const val STATUS_TEXT = 16f
        private const val BUTTON_TEXT = 17f

        private val PANEL_BG = 0xEB161E2C.toInt()
        private val PANEL_STROKE = 0x29FFFFFF.toInt()
        private val HEADER_COLOR = 0xFFE6EEFA.toInt()
        private val ITEM_COLOR = 0xFFEEF3FA.toInt()
        private val META_COLOR = 0xFF9AA7B8.toInt()
        private val ACCENT = 0xFF17BEBB.toInt()
        private val ACCENT_SOFT = 0x2B17BEBB.toInt()
        private val ACCENT_INK = 0xFF071A1D.toInt()
        private val DANGER = 0xFFEF4444.toInt()
    }

    /** 单图回调（兼容旧调用方）。 */
    var onPick: ((ImageLibrary.Item) -> Unit)? = null

    /** 多图批量导入回调。 */
    var onPickMultiple: ((List<ImageLibrary.Item>) -> Unit)? = null

    /** 点了「用系统选择器」。 */
    var onUseSystemPicker: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val scrim = View(context)
    private val panel = LinearLayout(context)
    private val statusText = Ui.text(context, "正在扫描…", STATUS_TEXT, META_COLOR)
    private val selectAllBtn: TextView
    private val confirmBtn: TextView
    private val listBox = LinearLayout(context)
    private var opened = false
    private var scanning = false

    private var scannedItems: List<ImageLibrary.Item> = emptyList()
    private val selectedPaths = LinkedHashSet<String>()
    private val rowRefs = LinkedHashMap<String, Pair<LinearLayout, TextView>>()

    init {
        scrim.setBackgroundColor(0x66000000)
        scrim.isClickable = true
        Motion.press(scrim)
        scrim.setOnClickListener { hide() }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        panel.orientation = LinearLayout.VERTICAL
        panel.setPadding(24, 20, 24, 20)
        panel.background = Ui.round(PANEL_BG, 26f, 1f, PANEL_STROKE)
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
            HEADER_COLOR,
            bold = true,
        )
        header.setPadding(6, 0, 0, 0)
        headerRow.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        selectAllBtn = Ui.text(context, "全选", 15f, ACCENT, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(16, 6, 16, 6)
            background = Ui.round(0x22FFFFFF, 12f, 1f, 0x33FFFFFF)
            isClickable = true
            visibility = if (multiSelect) View.VISIBLE else View.GONE
            Motion.press(this)
            setOnClickListener { toggleSelectAll() }
        }
        headerRow.addView(selectAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 40))
        panel.addView(headerRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        statusText.setPadding(6, 6, 0, 10)
        panel.addView(statusText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        panel.addView(scroll, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LIST_H))

        listBox.orientation = LinearLayout.VERTICAL
        scroll.addView(listBox, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        confirmBtn = Ui.text(context, "导入已选", BUTTON_TEXT, ACCENT_INK, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.round(ACCENT, 14f)
            isClickable = true
            Motion.press(this)
            setOnClickListener { commitSelection() }
        }

        val footer = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        if (multiSelect) {
            footer.addView(
                confirmBtn,
                LinearLayout.LayoutParams(0, 56, 1.35f).apply { rightMargin = 10 },
            )
        }
        footer.addView(
            button("重新扫描", ACCENT) { startScan() },
            LinearLayout.LayoutParams(0, 56, 0.9f).apply { rightMargin = 10 },
        )
        footer.addView(
            button("系统选择器", META_COLOR) {
                hide()
                onUseSystemPicker?.invoke()
            },
            LinearLayout.LayoutParams(0, 56, 0.95f).apply { rightMargin = 10 },
        )
        footer.addView(
            button("取消", DANGER) { hide() },
            LinearLayout.LayoutParams(0, 56, 0.75f),
        )
        footer.setPadding(0, 14, 0, 0)
        panel.addView(footer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        updateSelectionUi()
        visibility = View.GONE
    }

    private fun button(label: String, color: Int, onClick: () -> Unit): TextView {
        val tv = Ui.text(context, label, BUTTON_TEXT, color)
        tv.gravity = Gravity.CENTER
        tv.background = Ui.round(0x22FFFFFF, 14f, 1f, 0x33FFFFFF)
        tv.isClickable = true
        Motion.press(tv)
        tv.setOnClickListener { onClick() }
        return tv
    }

    /** 打开面板并开始扫描。 */
    fun show() {
        opened = true
        selectedPaths.clear()
        visibility = View.VISIBLE
        Motion.enterSheet(panel, null)
        startScan()
        Logx.event(LogTags.SETTING, "图片库：打开选择器", "multi" to multiSelect)
    }

    fun hide() {
        if (!opened) return
        opened = false
        panel.animate().cancel()
        panel.animate().withEndAction(null)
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
            }
            .start()
        Logx.event(LogTags.SETTING, "图片库：关闭选择器")
    }

    val isOpen: Boolean get() = opened

    /** 扫描 + 解缩略图（后台线程）。 */
    fun startScan() {
        if (scanning) return
        scanning = true
        scannedItems = emptyList()
        selectedPaths.clear()
        rowRefs.clear()
        statusText.text = "正在扫描…"
        listBox.removeAllViews()
        updateSelectionUi()
        val ctx = context.applicationContext
        Thread {
            val items = ImageLibrary.scanLibrary(ctx)
            val thumbs = HashMap<String, Bitmap>(items.size)
            for (item in items) {
                thumbs[item.path] = decodeThumb(item.path) ?: continue
            }
            main.post {
                scanning = false
                if (!opened) return@post
                showItems(items, thumbs)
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

    private fun showItems(items: List<ImageLibrary.Item>, thumbs: Map<String, Bitmap>) {
        scannedItems = items
        selectedPaths.clear()
        rowRefs.clear()
        listBox.removeAllViews()
        if (items.isEmpty()) {
            statusText.text = "没找到图片"
            val tip = Ui.text(
                context,
                "把图片放进这台车的 ${ImageLibrary.SHARE_DIR_NAME} 目录就能在这里看到：\n" +
                    "设置 → 局域网传输 → 手机扫码上传，传完回来点「重新扫描」。\n" +
                    "也可以点「系统选择器」走系统那条路。",
                META_TEXT,
                META_COLOR,
            )
            tip.setPadding(6, 4, 0, 0)
            listBox.addView(tip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            updateSelectionUi()
            return
        }
        for (item in items) {
            listBox.addView(
                row(item, thumbs[item.path]),
                LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ITEM_H).apply { bottomMargin = 8 },
            )
        }
        updateSelectionUi()
    }

    private fun row(item: ImageLibrary.Item, thumb: Bitmap?): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        box.setPadding(12, 8, 14, 8)
        box.background = Ui.round(0x14FFFFFF, 12f)
        box.isClickable = true
        Motion.press(box)

        val image = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (thumb != null) setImageBitmap(thumb) else setBackgroundColor(0x22FFFFFF)
            background = if (thumb != null) Ui.round(0x22FFFFFF, 12f) else background
            clipToOutline = true
        }
        box.addView(image, LinearLayout.LayoutParams(THUMB, THUMB).apply { rightMargin = 16 })

        val textBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val name = Ui.text(context, item.name, ITEM_TEXT, ITEM_COLOR)
        name.maxLines = 1
        name.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        textBox.addView(name, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val meta = buildList {
            add(ImageLibrary.formatSize(item.sizeBytes))
            if (item.modifiedAt > 0L) add(formatDate(item.modifiedAt))
            if (item.path.isNotEmpty()) add(item.path)
        }.joinToString("  ·  ")
        val metaText = Ui.text(context, meta, META_TEXT, META_COLOR)
        metaText.maxLines = 1
        metaText.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        metaText.setPadding(0, 4, 0, 0)
        textBox.addView(metaText, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        box.addView(textBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val checkBadge = Ui.text(context, "", 18f, ACCENT_INK, bold = true).apply {
            gravity = Gravity.CENTER
            visibility = if (multiSelect) View.VISIBLE else View.GONE
        }
        box.addView(checkBadge, LinearLayout.LayoutParams(34, 34).apply { leftMargin = 14 })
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
                hide()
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
        pair.first.background = if (selected) {
            Ui.round(ACCENT_SOFT, 12f, 2f, ACCENT)
        } else {
            Ui.round(0x14FFFFFF, 12f, 1f, 0x18FFFFFF)
        }
        pair.second.text = if (selected) "✓" else ""
        pair.second.background = if (selected) {
            Ui.round(ACCENT, 17f)
        } else {
            Ui.round(0x14FFFFFF, 17f, 1.5f, 0x55FFFFFF)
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
        hide()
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
        val maxH = minOf(PANEL_MAX_H, height - 80)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(PANEL_W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST),
        )
        panel.layout(
            (width - PANEL_W) / 2,
            (height - panel.measuredHeight) / 2,
            (width + PANEL_W) / 2,
            (height + panel.measuredHeight) / 2,
        )
    }
}
