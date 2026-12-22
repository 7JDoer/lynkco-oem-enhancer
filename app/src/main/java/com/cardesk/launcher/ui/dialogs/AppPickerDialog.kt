package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.OemDockPolicy
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.anim.Motion
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * 应用选择网格。
 *
 * ## 两种用法
 *
 * 1. **「Dock / 状态栏生效应用」多选**
 *    - 标题随用途变化：「指定隐藏原车 Dock 的应用」/「指定隐藏状态栏的应用」；
 *    - 预勾选规则：**存储集合为空 → 默认全勾**；存储集合只含哨兵 `__dockbar_no_apps__`
 *      一个都不勾（哨兵会被剔除）；
 *    - 底部只有「全选 / 清空」按钮 + 「已选择 N/M」计数，**没有确认按钮**——
 *      每次勾选都立刻写回并生效
 *    - 一个都不勾时写回哨兵 `__dockbar_no_apps__`（= 一个都不隐藏）。
 * 2. **画中画应用单选**：点一下即切换，没有确认按钮。
 *
 * 重绘：面板 1080×740 摆在 (420,130)，
 * 搜索框 (40,92) 1000×68（放大镜 24 + 提示 22px，间距 14），
 * 网格 **4 列**：单元格 left = 40 + c*220、top = 190 + r*190，图标 96×96 圆角 26，名称 18px。
 */
class AppPickerDialog(
    context: Context,
    pal: Palette,
    private val multiSelect: Boolean,
    preselected: Set<String> = emptySet(),
    panelWidth: Int = 1080,
    panelHeight: Int = 740,
    title: String? = null,
    /** 底部说明文案（默认按用途给；给「选择快捷应用」用）。 */
    hintText: String? = null,
) : DialogSheet(
    context,
    pal,
    panelWidth,
    panelHeight,
    title ?: if (multiSelect) "指定隐藏原车 Dock 的应用" else "选择画中画应用",
    420,
    130,
) {

    /** 多选模式：每次勾选立刻回调（集合为空表示「一个都不隐藏」，由调用方转成哨兵）。 */
    var onChanged: ((Set<String>) -> Unit)? = null

    /** 兼容旧调用：关闭时回调一次最终集合。 */
    var onPicked: ((Set<String>) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val iconExec = Executors.newSingleThreadExecutor()
    private val iconCache = ConcurrentHashMap<String, Drawable>()
    @Volatile
    private var alive = true

    private val grid = FrameLayout(context).apply {
        layoutParams = FrameLayout.LayoutParams(CELL_PITCH_X * COLUMNS, FrameLayout.LayoutParams.WRAP_CONTENT)
    }
    private val allApps: List<Pair<String, String>> = loadApps()
    private val selected: MutableSet<String> = LinkedHashSet()

    /** 搜索关键词。 */
    private var query: String = ""

    private lateinit var toggleAll: TextView
    private lateinit var counter: TextView

    init {
        val rawEmpty = preselected.isEmpty()
        preselected.forEach { if (it != OemDockPolicy.NO_APPS) selected.add(it) }
        if (rawEmpty && multiSelect) allApps.forEach { selected.add(it.first) }
        Logx.i(
            LogTags.SETTING,
            "应用选择器初始状态",
            "multiSelect" to multiSelect,
            "total" to allApps.size,
            "preselected" to selected.size,
            "preselectedEmpty" to rawEmpty,
            "noAppsSentinel" to (OemDockPolicy.NO_APPS in preselected),
        )

        addTitle(sizePx = 34f)
        addClose()

        val gp = glassPal
        val searchBox = FrameLayout(context).apply {
            background = oemCardBg(context, gp.softBg, gp.border, oemDp(context, gp.tileRadiusDp))
        }
        val searchIcon = IconView(context, IconView.Glyph.SEARCH, 24f).apply { iconColor = gp.textSub }
        searchBox.addView(searchIcon, FrameLayout.LayoutParams(24, 24, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = 20 })
        val search = EditText(context).apply {
            setHint("搜索应用")
            setHintTextColor(gp.textMuted)
            setTextColor(gp.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            background = null
            setPadding(0, 0, 20, 0)
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    render()
                }
            })
        }
        searchBox.addView(search, FrameLayout.LayoutParams(-1, -1, Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = 58 })
        place(searchBox, 40, 96, panelWidth - 80, 66)

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(grid)
        }
        val footerTop = panelHeight - 112
        val gridW = CELL_PITCH_X * COLUMNS
        val gridLeft = ((panelWidth - gridW) / 2).coerceAtLeast(40)
        place(scroll, gridLeft, 184, gridW, footerTop - 184 - 8)

        place(
            Ui.text(
                context,
                hintText ?: if (multiSelect) {
                    "勾选后立即生效：命中的应用在前台时隐藏原车 Dock / 状态栏"
                } else {
                    "点一下即选定该应用"
                },
                19f,
                gp.textSub,
            ),
            40,
            footerTop,
        )
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        toggleAll = chip(if (multiSelect) "全选" else "") {
            if (multiSelect) {
                val clearing = selected.size >= allApps.size
                if (clearing) selected.clear() else allApps.forEach { selected.add(it.first) }
                Logx.event(
                    LogTags.SETTING,
                    if (clearing) "应用选择器：清空" else "应用选择器：全选",
                    "total" to allApps.size,
                    "selected" to selected.size,
                )
                render()
                emit()
            }
        }
        footer.addView(toggleAll, LinearLayout.LayoutParams(-2, 54).apply { rightMargin = 16 })
        counter = Ui.text(context, "", 20f, gp.textSub)
        footer.addView(counter, LinearLayout.LayoutParams(0, -2, 1f))
        if (!multiSelect) {
            footer.addView(
                chip("取消", sizePx = 20f, padH = 26, padV = 12) { onClose?.invoke() },
                LinearLayout.LayoutParams(-2, 54),
            )
        }
        place(footer, 40, footerTop + 34, panelWidth - 80, 56)

        render()
    }

    override fun onDetachedFromWindow() {
        alive = false
        main.removeCallbacksAndMessages(null)
        iconExec.shutdownNow()
        super.onDetachedFromWindow()
    }

    /** 把当前选择回调出去（多选 = 即时生效；单选 = 点一下即切换）。 */
    private fun emit() {
        val snapshot = selected.toSet()
        // 排障场景：Dock / 状态栏「生效应用」名单没生效 —— 记下每次勾选后的完整名单
        if (multiSelect) {
            Logx.i(
                LogTags.SETTING,
                "应用选择器变更",
                "selectedCount" to snapshot.size,
                "total" to allApps.size,
                "apps" to snapshot.joinToString(","),
                "emptyMeansAll" to snapshot.isEmpty(),
            )
            onChanged?.invoke(snapshot)
        } else {
            Logx.i(
                LogTags.SETTING,
                "画中画应用变更",
                "pkg" to snapshot.joinToString(","),
            )
            onPicked?.invoke(snapshot)
        }
    }

    /**
     * 重建网格。
     *
     * ## 为什么这里**不做**错峰入场
     *
     * 搜索框每敲一个字都会重建整个网格 ——
     * 如果给单元格加错峰入场，每敲一个字所有格子就重新淡入一次，
     * 屏幕上一片格子在闪，比不做还难看。
     *
     * 单元格自己的按压反馈（[pressFeedback]）不受影响：
     * 它跟着这一次「按下去」走，不是跟着重建走。
     */
    private fun render() {
        grid.removeAllViews()
        val visible = if (query.isBlank()) {
            allApps
        } else {
            allApps.filter { it.second.contains(query, ignoreCase = true) || it.first.contains(query, ignoreCase = true) }
        }
        if (visible.isEmpty()) {
            grid.addView(
                Ui.text(context, "没有找到匹配的应用", 22f, glassPal.textSub).apply {
                    gravity = Gravity.CENTER
                },
                FrameLayout.LayoutParams(CELL_PITCH_X * COLUMNS, 180, Gravity.TOP or Gravity.START),
            )
        } else {
            visible.forEachIndexed { index, app ->
                val row = index / COLUMNS
                val col = index % COLUMNS
                grid.addView(
                    cell(app),
                    FrameLayout.LayoutParams(CELL_PITCH_X, CELL_PITCH_Y, Gravity.TOP or Gravity.START).apply {
                        leftMargin = col * CELL_PITCH_X
                        topMargin = row * CELL_PITCH_Y
                    },
                )
            }
        }
        if (multiSelect) {
            val label = if (selected.size >= allApps.size) "清空" else "全选"
            if (toggleAll.text != label) Motion.nudge(toggleAll)
            toggleAll.text = label
            val count = "已选择 ${selected.size}/${allApps.size}"
            if (counter.text != count) Motion.nudge(counter)
            counter.text = count
        } else {
            toggleAll.visibility = View.GONE
            val count = "共 ${visible.size} 个可用应用 · 点击即选"
            if (counter.text != count) Motion.nudge(counter)
            counter.text = count
        }
    }

    private fun cell(app: Pair<String, String>): View {
        val (pkg, label) = app
        val active = pkg in selected
        val gp = glassPal
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener {
                if (multiSelect) {
                    if (active) selected.remove(pkg) else selected.add(pkg)
                    Logx.event(
                        LogTags.SETTING,
                        if (active) "取消勾选应用" else "勾选应用",
                        "pkg" to pkg,
                        "label" to label,
                        "selectedCount" to selected.size,
                    )
                    render()
                    emit()
                } else {
                    selected.clear()
                    selected.add(pkg)
                    Logx.event(LogTags.SETTING, "选择应用", "pkg" to pkg, "label" to label)
                    render()
                    emit()
                }
            }
        }

        val iconBox = FrameLayout(context).apply {
            background = oemCardBg(
                context,
                gp.softBg,
                if (active) gp.accent else gp.border,
                oemDp(context, gp.cardRadiusDp),
                strokeDp = if (active) 2 else 1,
            )
        }
        val iv = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        val placeholder = Ui.text(context, label.take(1), 30f, gp.textSub, bold = true).apply {
            gravity = Gravity.CENTER
        }
        iconBox.addView(placeholder, FrameLayout.LayoutParams(-1, -1))
        iconBox.addView(iv, FrameLayout.LayoutParams(84, 84, Gravity.CENTER))

        val cached = iconCache[pkg]
        if (cached != null) {
            iv.setImageDrawable(cached)
            placeholder.visibility = View.GONE
        } else {
            runCatching {
                iconExec.execute {
                    if (!alive) return@execute
                    val drawable = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
                    if (drawable != null) {
                        iconCache[pkg] = drawable
                        main.post {
                            if (!alive) return@post
                            iv.setImageDrawable(drawable)
                            placeholder.visibility = View.GONE
                        }
                    }
                }
            }
        }
        if (active) {
            iconBox.addView(
                Ui.text(context, "✓", 22f, 0xFFFFFFFF.toInt(), bold = true).apply {
                    gravity = Gravity.CENTER
                    background = oemPillBg(gp.accent, Shape.PILL)
                },
                FrameLayout.LayoutParams(34, 34, Gravity.BOTTOM or Gravity.END),
            )
        }
        column.addView(iconBox, LinearLayout.LayoutParams(98, 98))

        column.addView(
            Ui.text(context, label, 20f, if (active) gp.accent else gp.textMain, bold = active).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(CELL_PITCH_X - 24, -2).apply { topMargin = 12 },
        )
        return column
    }

    companion object {
        const val COLUMNS = 4
        const val CELL_PITCH_X = 250
        const val CELL_PITCH_Y = 186
        const val ICON = 98
    }

    private fun loadApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, PackageManager.MATCH_ALL)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                pkg to info.loadLabel(pm).toString()
            }
            .distinctBy { it.first }
            .sortedBy { it.second }
    }
}
