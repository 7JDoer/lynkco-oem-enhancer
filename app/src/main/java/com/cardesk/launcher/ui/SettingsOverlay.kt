package com.cardesk.launcher.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.cardesk.launcher.core.AdbOutcome
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Platforms
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.wallpaperstore.WallpaperKind
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemTitaniumKeyBg
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import com.cardesk.launcher.ui.dialogs.DialogSheet
import com.cardesk.launcher.ui.dialogs.OemConfirmDialog
import java.util.WeakHashMap

/**
 * Neon 3.0（领克 E03 纯夜双屏座舱版）极简设置浮层壳体与零眩光控件库：
 * - 已彻底剥离旧独立版桌面冗余导航、毛玻璃重度模糊与废弃页面，仅保留 E03 专属 3 组 5 页（及 `信号自检` 直达页）；
 * - 5 大功能域页面按模块拆分至同包独立文件：
 *   1. [SettingsAppearanceWallpaperPages.kt]：`外观与底栏` + `桌面壁纸`
 *   2. [SettingsDrivingMediaPages.kt]：`音源与驾驶`（默认播放器/音源 + 方控按键/熄火未关窗守护）
 *   3. [SettingsUpdatesAppsPages.kt]：`更新与应用`（在线更新 + 云端应用库）
 *   4. [SettingsMaintAboutPages.kt]：`维护与关于`（清理还原/重启/热点/ADB/日志/关于 + `信号自检`）
 */
@SuppressLint("ViewConstructor")
class SettingsOverlay(
    context: Context,
    internal val prefs: Prefs,
    internal var pal: Palette,
    internal val basePal: Palette = pal,
    internal val bottomReserve: Float = 0f,
    @Suppress("UNUSED_PARAMETER")
    oemEnhancedMode: Boolean = true,
) : FrameLayout(context) {

    var onClose: (() -> Unit)? = null
    var onApply: (() -> Unit)? = null
    var onDefaultMediaSource: ((String) -> Unit)? = null
    var onShowUpdate: (() -> Unit)? = null
    var onShowRestart: (() -> Unit)? = null
    var onThemeOrStyleChanged: (() -> Unit)? = null

    // ---- 壁纸设置回调 ----
    var onWallpaperChange: ((Int) -> Unit)? = null
    var onUseDefaultDayNightWallpaper: (() -> Unit)? = null
    var onImportWallpaper: (() -> Unit)? = null
    var onImportNightWallpaper: (() -> Unit)? = null
    var onPickWallpaper: (() -> Unit)? = null
    var onPickNightWallpaper: (() -> Unit)? = null
    var onUseCustomWallpaper: (() -> Unit)? = null
    var onDeleteCustomWallpaper: (() -> Unit)? = null
    var onDeleteCustomNightWallpaper: (() -> Unit)? = null
    var onSelectCustomGalleryWallpaper: ((String) -> Unit)? = null
    var onDeleteCustomGalleryWallpaper: ((String) -> Unit)? = null
    var onWallpaperCarouselChange: ((Boolean) -> Unit)? = null
    var onVideoWallpaperChange: ((Boolean) -> Unit)? = null
    var onImportVideoWallpaper: (() -> Unit)? = null
    var onPickVideoWallpaper: (() -> Unit)? = null
    var onDeleteVideoWallpaper: (() -> Unit)? = null
    var onPickNightVideoWallpaper: (() -> Unit)? = null
    var onImportNightVideoWallpaper: (() -> Unit)? = null
    var onDeleteNightVideoWallpaper: (() -> Unit)? = null
    var onOnlineWallpaperApplied: ((WallpaperKind, Boolean) -> Unit)? = null

    private data class NavItem(val key: String, val label: String)
    private data class NavGroup(val title: String, val items: List<NavItem>)

    internal var selectedKey: String = "appearance"
    internal val activeSubTabs = HashMap<String, Int>()

    private val oemGroups = listOf(
        NavGroup(
            "座舱视觉",
            listOf(
                NavItem("appearance", "外观与底栏"),
                NavItem("wallpaper", "桌面壁纸"),
            ),
        ),
        NavGroup(
            "音频与驾驶",
            listOf(
                NavItem("driving_media", "音源与驾驶"),
            ),
        ),
        NavGroup(
            "升级与维护",
            listOf(
                NavItem("updates_plugins", "版本更新"),
                NavItem("maint_about", "维护与关于"),
            ),
        ),
    )

    internal var pageTeardown: (() -> Unit)? = null

    private lateinit var navList: FrameLayout
    private lateinit var pageTitle: TextView
    internal lateinit var body: LinearLayout
    private lateinit var navScroll: ScrollView
    internal lateinit var bodyScroll: ScrollView

    internal var glassPal: OemGlassPalette = OemGlassPalette.of(night = true)
    internal var columnHost: LinearLayout? = null
    internal val hostCol: LinearLayout get() = columnHost ?: body

    private data class NavRowViews(
        val container: LinearLayout,
        val label: TextView,
    )

    private val navRows = LinkedHashMap<String, NavRowViews>()
    private val navRowY = LinkedHashMap<String, Float>()
    private var navMercuryIndicator: View? = null
    private var navMercuryPositioned: Boolean = false

    private class SegmentPaint(var text: Int, var fill: Int, var stroke: Int)
    private val segmentPaints = WeakHashMap<TextView, SegmentPaint>()

    // ---- ADB 跨页保留状态 ----
    internal var adbLastAction: String = "打开本页只检查状态；点下方按钮才会更改调试设置。"
    internal var adbDiagnostics: String = ""
    internal var adbDiagnosticsExpanded: Boolean = false
    internal var adbOnResult: ((AdbOutcome) -> Unit)? = null

    private var panelWidth = 1872
    private var panelHeight = 992
    private var leftWidth = NAV_W
    private var panelView: View? = null
    private var panesContainer: View? = null
    private var scrimView: View? = null

    internal var activeModal: View? = null
    internal var activeModalDismiss: (() -> Unit)? = null

    init {
        pal = withHighContrastText(pal)
        build()
    }

    fun playOpen() {
        OverlayAnim.open(panesContainer ?: panelView, scrimView)
    }

    fun playClose(onEnd: () -> Unit) {
        OverlayAnim.close(panesContainer ?: panelView, scrimView, resetOnEnd = false, onEnd = onEnd)
    }

    internal fun withHighContrastText(source: Palette): Palette {
        OemThemeConfig.ensureLoaded(context)
        glassPal = OemGlassPalette.of(night = true)
        return source.copy(
            text = glassPal.textMain,
            textDim = glassPal.textSub,
            textFaint = glassPal.textSub,
            accent = glassPal.accent,
            accentSoft = glassPal.accentSoft,
            accentInk = glassPal.accentInk,
            surfaceStrong = glassPal.cardBg,
            surfaceSoft = glassPal.softBg,
            danger = glassPal.danger,
            ok = glassPal.accent,
        )
    }

    internal fun stylePanelRadius(): Float = 24f
    internal fun styleRowRadius(): Float = 16f
    internal fun styleButtonRadius(): Float = 14f

    internal fun settingsSurfaceBg(
        fill: Int,
        stroke: Int,
        radius: Float,
        specular: Boolean = true,
        rimOverride: Int = 0,
    ): Drawable {
        val base = oemCardBg(context, fill, stroke, radius)
        val rimCol = if (rimOverride != 0) rimOverride else glassPal.specularRim
        if (!specular || rimCol == 0) return base
        val rim = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0x00000000, rimCol, 0x00000000),
        )
        val layer = LayerDrawable(arrayOf(base, rim))
        val insetX = (radius * 0.72f).toInt().coerceAtLeast(10)
        layer.setLayerInset(1, insetX, 1, insetX, 0)
        layer.setLayerGravity(1, Gravity.TOP)
        layer.setLayerHeight(1, 1)
        return layer
    }

    /** 方案 D V4 高辨识零眩光可选卡片底板（提亮中性石墨底 + 顶受光亮边，零绿底绿框污染）。 */
    internal fun settingsSelectableCardBg(selected: Boolean, radius: Float = styleRowRadius()): Drawable {
        return if (selected) {
            settingsSurfaceBg(
                fill = glassPal.selectedNeutralBg,
                stroke = 0x26FFFFFF,
                radius = radius,
                specular = true,
                rimOverride = 0x2EFFFFFF,
            )
        } else {
            oemCardBg(context, glassPal.unselectedRowBg, 0x12FFFFFF, radius)
        }
    }

    /** 方案 D V4 单点激光聚焦双环单选指示点。 */
    internal fun makeDoubleRingRadioView(selected: Boolean, ringColor: Int = glassPal.accent): View =
        object : View(context) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG)
            override fun onDraw(canvas: Canvas) {
                val cx = width * 0.5f
                val cy = height * 0.5f
                val outerR = (minOf(width, height) * 0.43f).coerceAtLeast(6f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = if (selected) 2.0f else 1.6f
                p.color = if (selected) ((ringColor and 0x00FFFFFF) or 0xCC000000.toInt()) else 0x33FFFFFF
                canvas.drawCircle(cx, cy, outerR, p)
                if (selected) {
                    p.style = Paint.Style.FILL
                    p.color = (ringColor and 0x00FFFFFF) or 0x33000000
                    canvas.drawCircle(cx, cy, outerR * 0.72f, p)
                    p.color = ringColor
                    canvas.drawCircle(cx, cy, outerR * 0.46f, p)
                }
            }
        }

    // ------------------------------------------------------------- 壳层骨架

    private fun build() {
        val scrim = View(context).apply {
            setBackgroundColor(TRANSPARENT)
            isClickable = true
            setOnClickListener { onClose?.invoke() }
        }
        scrimView = scrim
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        clipChildren = false

        val compact = Platforms.detect(context, prefs.platformOverride).compactUi
        val screenW = Design.W.toInt()
        val screenH = Design.H.toInt()
        val side = if (compact) 16 else SHELL_SIDE
        val top = if (compact) 16 else 24
        val bottom = if (compact) 16 else SHELL_BOTTOM
        val gap = if (compact) 16 else SHELL_GAP
        leftWidth = if (compact) 300 else NAV_W
        panelWidth = screenW - side * 2
        panelHeight = (screenH - top - bottom - bottomReserve.coerceIn(0f, screenH / 3f)).toInt()
        val contentX = side + leftWidth + gap
        val contentW = panelWidth - leftWidth - gap

        fun pane(): FrameLayout = FrameLayout(context).apply {
            background = settingsSurfaceBg(glassPal.cardBg, glassPal.border, stylePanelRadius())
            isClickable = true
            setOnClickListener { }
        }

        val navPanel = pane()
        val contentPanel = pane()
        panelView = contentPanel
        val panes = FrameLayout(context).apply { clipChildren = false }
        panesContainer = panes
        panes.addView(navPanel, LayoutParams(leftWidth, panelHeight).also {
            it.leftMargin = side; it.topMargin = top
        })
        panes.addView(contentPanel, LayoutParams(contentW, panelHeight).also {
            it.leftMargin = contentX; it.topMargin = top
        })
        addView(panes, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        navScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isVerticalFadingEdgeEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        navList = FrameLayout(context)
        navScroll.addView(navList, ViewGroup.LayoutParams(-1, -2))
        val navTreeH = panelHeight - TREE_TOP - SHELL_SIDE
        navPanel.addView(navScroll, abs(0, TREE_TOP, leftWidth, navTreeH))

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(CONTENT_PAD, 0, 0, 0)
        }
        pageTitle = Ui.text(context, "桌面设置", TITLE_SIZE, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        // 放大右上角关闭按钮点击热区（116×84 铺满顶栏右缘，内嵌 64×64 实体键帽），确保驾驶员一臂距离盲点即关
        val closeVisual = Ui.text(context, "×", 34f, glassPal.textMain).apply {
            gravity = Gravity.CENTER
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleButtonRadius())
            isClickable = false
            isFocusable = false
        }
        val closeHitBox = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            oemAttachTactilePress(this) { glassPal.uiStyle }
            setOnClickListener { onClose?.invoke() }
            addView(
                closeVisual,
                FrameLayout.LayoutParams(64, 64, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                    rightMargin = 24
                },
            )
        }
        headerRow.addView(pageTitle, LinearLayout.LayoutParams(0, -1, 1f))
        headerRow.addView(closeHitBox, LinearLayout.LayoutParams(116, 84))
        contentPanel.addView(headerRow, FrameLayout.LayoutParams(contentW, 84))
        contentPanel.addView(
            View(context).apply { setBackgroundColor(glassPal.divider) },
            FrameLayout.LayoutParams(contentW, 1).also { it.topMargin = 84 },
        )

        bodyScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = true
        }
        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CONTENT_PAD, 12, CONTENT_PAD, 28)
        }
        bodyScroll.addView(body, ViewGroup.LayoutParams(-1, -2))
        contentPanel.addView(
            bodyScroll,
            FrameLayout.LayoutParams(contentW, panelHeight - BODY_TOP - 12).also {
                it.topMargin = BODY_TOP
            },
        )

        buildNavTree()
    }

    private fun abs(x: Int, y: Int, w: Int, h: Int): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(w, h).apply {
            leftMargin = x
            topMargin = y
        }

    internal fun buildNavTree() {
        navList.removeAllViews()
        navRows.clear()
        navRowY.clear()
        navMercuryIndicator = null
        navMercuryPositioned = false

        val itemW = (leftWidth - NAV_PAD * 2).coerceAtLeast(180)
        val itemH = OEM_TREE_ITEM_H
        val itemStep = OEM_TREE_ITEM_STEP
        val groupStep = 38
        val groupEnd = 16

        val indicator = FrameLayout(context).apply {
            background = settingsSurfaceBg(
                fill = 0xFF1C2331.toInt(),
                stroke = 0x1EFFFFFF,
                radius = 16f,
                specular = true,
                rimOverride = 0x26FFFFFF,
            )
        }
        val accentBar = View(context).apply {
            background = oemPillBg(glassPal.accent, 999f)
        }
        indicator.addView(
            accentBar,
            FrameLayout.LayoutParams(4, 22).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                leftMargin = 8
            },
        )
        navList.addView(indicator, abs(TREE_ITEM_X, 0, itemW, itemH))
        navMercuryIndicator = indicator

        var y = TREE_TOP
        for (group in oemGroups) {
            val title = Ui.text(context, group.title, NAV_LABEL, glassPal.textMuted, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(16, 0, 10, 0)
                letterSpacing = 0.08f
            }
            navList.addView(title, abs(TREE_GROUP_X, y - TREE_TOP, itemW, 32))
            y += groupStep
            for (item in group.items) {
                val rowTop = y - TREE_TOP
                val labelView = Ui.text(context, item.label, NAV_ITEM, glassPal.textMain).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    maxLines = 1
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(24, 0, 14, 0)
                    addView(labelView, LinearLayout.LayoutParams(0, -2, 1f))
                    oemAttachTactilePress(this) { glassPal.uiStyle }
                    setOnClickListener { select(item.key) }
                }
                navList.addView(row, abs(TREE_ITEM_X, rowTop, itemW, itemH))
                navRows[item.key] = NavRowViews(row, labelView)
                navRowY[item.key] = rowTop.toFloat()
                y += itemStep
            }
            y += groupEnd
        }
        navList.layoutParams = (navList.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(-1, -2)).also {
            it.height = (y - TREE_TOP) + 20
        }
        navList.requestLayout()
        val resolvedInit = resolveCanonicalKey(selectedKey)
        select(
            resolvedInit.takeIf { key -> key == "diagnostics" || oemGroups.any { g -> g.items.any { it.key == key } } }
                ?: oemGroups.first().items.first().key,
        )
    }

    private fun resolveCanonicalKey(rawKey: String): String = when (rawKey) {
        "appearance", "daynight", "carinfo" -> "appearance"
        "wallpaper", "wallpaper_lyric", "lyric", "desktoplyric", "clusterlyric" -> "wallpaper"
        "media", "media_voice", "xiaoka_ai" -> { activeSubTabs["driving_media"] = 0; "driving_media" }
        "keys", "cluster" -> { activeSubTabs["driving_media"] = 1; "driving_media" }
        "driving_media" -> "driving_media"
        "update", "updates_plugins" -> "updates_plugins"
        "maintenance", "maint_restart" -> { activeSubTabs["maint_about"] = 0; "maint_about" }
        "restart" -> { activeSubTabs["maint_about"] = 1; "maint_about" }
        "hotspot" -> { activeSubTabs["maint_about"] = 2; "maint_about" }
        "adb" -> { activeSubTabs["maint_about"] = 3; "maint_about" }
        "logs" -> { activeSubTabs["maint_about"] = 4; "maint_about" }
        "about", "advanced_about" -> { activeSubTabs["maint_about"] = 5; "maint_about" }
        "maint_about" -> "maint_about"
        else -> rawKey
    }

    fun snapshotSubTabs(): Map<String, Int> = HashMap(activeSubTabs)

    fun restoreSubTabs(tabs: Map<String, Int>?) {
        if (tabs.isNullOrEmpty()) return
        activeSubTabs.clear()
        activeSubTabs.putAll(tabs)
    }

    fun handleBackPress(): Boolean {
        if (mediaPopupLayer()?.visibility == View.VISIBLE) {
            hidePopup()
            return true
        }
        val dismiss = activeModalDismiss
        if (dismiss != null && activeModal != null) {
            dismiss.invoke()
            return true
        }
        for (i in childCount - 1 downTo 0) {
            val c = getChildAt(i)
            if (c is DialogSheet) {
                val close = c.onClose
                if (close != null) close.invoke() else c.dismissAnimated { removeView(c) }
                return true
            }
        }
        return false
    }

    internal fun showConfirmDialog(
        title: String,
        message: String,
        confirmLabel: String = "确认",
        cancelLabel: String = "取消",
        danger: Boolean = false,
        onConfirm: () -> Unit,
    ) {
        activeModal?.let { prev ->
            removeView(prev)
            activeModal = null
            activeModalDismiss = null
        }
        val dlg = OemConfirmDialog(
            context = context,
            pal = pal,
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            cancelLabel = cancelLabel,
            danger = danger,
            onConfirm = onConfirm,
        ).apply {
            bottomReservePx = bottomReserve.toInt()
        }
        val dismiss: () -> Unit = {
            if (activeModal === dlg) {
                activeModal = null
                activeModalDismiss = null
            }
            dlg.dismissAnimated { removeView(dlg) }
        }
        dlg.onClose = dismiss
        activeModal = dlg
        activeModalDismiss = dismiss
        addView(dlg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    internal fun selectKeepingScroll(rawKey: String) {
        val prevY = bodyScroll.scrollY
        select(rawKey)
        if (prevY > 0) {
            bodyScroll.post { bodyScroll.scrollTo(0, prevY) }
        }
    }

    fun showPageKey(key: String) = select(key)

    fun currentPageKey(): String = selectedKey

    fun refreshWallpaperPage() {
        if (selectedKey == "wallpaper") {
            selectKeepingScroll(selectedKey)
        }
    }

    internal fun select(rawKey: String) {
        val key = resolveCanonicalKey(rawKey)
        selectedKey = key
        for ((k, row) in navRows) {
            val active = k == key
            row.label.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
            row.label.setTextColor(if (active) Color.WHITE else glassPal.textSub)
        }
        val indicator = navMercuryIndicator
        val targetY = navRowY[key]
        if (indicator != null && targetY != null) {
            indicator.visibility = View.VISIBLE
            indicator.animate().cancel()
            if (!navMercuryPositioned || !indicator.isAttachedToWindow) {
                indicator.translationY = targetY
                navMercuryPositioned = true
            } else {
                indicator.animate()
                    .translationY(targetY)
                    .setDuration(300L)
                    .setInterpolator(OvershootInterpolator(0.85f))
                    .start()
            }
        } else if (indicator != null) {
            indicator.visibility = View.INVISIBLE
        }

        val label = when (key) {
            "appearance" -> "外观与底栏"
            "wallpaper" -> "桌面壁纸"
            "driving_media" -> "音源与驾驶"
            "updates_plugins" -> "版本更新"
            "maint_about" -> "维护与关于"
            "diagnostics" -> "信号自检"
            else -> oemGroups.flatMap { it.items }.firstOrNull { it.key == key }?.label ?: ""
        }
        pageTitle.text = label
        pageTeardown?.invoke()
        pageTeardown = null
        body.removeAllViews()
        removeMediaPopupLayer()
        bodyScroll.scrollTo(0, 0)
        if (!(key == "maint_about" && (activeSubTabs["maint_about"] ?: 0) == 3)) {
            adbOnResult = null
        }
        Logx.event(LogTags.SETTING, "进入设置页", "page" to key, "name" to label)
        when (key) {
            "appearance" -> pageAppearance()
            "wallpaper" -> pageWallpaper()
            "driving_media" -> pageDrivingMedia()
            "updates_plugins" -> pageUpdatesPlugins()
            "maint_about" -> pageMaintAbout()
            "diagnostics" -> pageDiagnostics()
            else -> pageAppearance()
        }
    }

    // ------------------------------------------------------------- 共享零眩光控件库

    internal fun subTabBar(pageKey: String, tabs: List<String>, activeIndex: Int) {
        val track = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6, 6, 6, 6)
            background = oemCardBg(context, 0xFF0E121A.toInt(), 0x14FFFFFF, 999f)
        }
        tabs.forEachIndexed { idx, label ->
            val selected = idx == activeIndex
            val tabView = Ui.text(
                context,
                label,
                20.5f,
                if (selected) Color.WHITE else glassPal.textSub,
                bold = selected,
            ).apply {
                gravity = Gravity.CENTER
                setPadding(28, 0, 28, 0)
                background = if (selected) {
                    settingsSurfaceBg(
                        fill = glassPal.selectedNeutralBg,
                        stroke = 0x26FFFFFF,
                        radius = 999f,
                        specular = true,
                        rimOverride = 0x2EFFFFFF,
                    )
                } else {
                    null
                }
                oemAttachTactilePress(this) { glassPal.uiStyle }
                setOnClickListener {
                    if (activeIndex != idx) {
                        activeSubTabs[pageKey] = idx
                        select(pageKey)
                    }
                }
            }
            track.addView(
                tabView,
                LinearLayout.LayoutParams(-2, 52).also { if (idx > 0) it.leftMargin = 4 },
            )
        }
        hostCol.addView(
            track,
            LinearLayout.LayoutParams(-2, 64).also {
                it.topMargin = 2
                it.bottomMargin = 18
            },
        )
    }

    internal fun section(title: String, parent: LinearLayout = hostCol) {
        val tv = Ui.text(context, title, GROUP_LABEL, glassPal.textSub, bold = true).apply {
            letterSpacing = 0.06f
        }
        val topGap = if (parent.childCount == 0) 4 else GROUP_GAP
        parent.addView(
            tv,
            LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
                it.bottomMargin = 12
            },
        )
    }

    internal fun hairline(parent: LinearLayout = hostCol) {
        parent.addView(
            View(context).apply { setBackgroundColor(glassPal.divider) },
            LinearLayout.LayoutParams(-1, 1),
        )
    }

    internal fun note(text: String, parent: LinearLayout = hostCol): TextView {
        val tv = Ui.text(context, text, 20f, pal.textDim).apply {
            setLineSpacing(8f, 1f)
            tag = NOTE_MARK
        }
        parent.addView(tv, LinearLayout.LayoutParams(-1, -2).also {
            it.topMargin = 2
            it.bottomMargin = 12
        })
        return tv
    }

    internal fun noteRaw(text: String, parent: LinearLayout = hostCol): TextView {
        val tv = Ui.text(context, text, 20f, pal.textDim).apply {
            setLineSpacing(8f, 1f)
        }
        parent.addView(tv, LinearLayout.LayoutParams(-1, -2).also {
            it.topMargin = 2
            it.bottomMargin = 12
        })
        return tv
    }

    internal fun row(
        control: View,
        label: String,
        subtitle: String? = null,
        height: Int = ROW_H,
        onRowClick: (() -> Unit)? = null,
    ) {
        val effectiveH = if (subtitle.isNullOrEmpty()) height.coerceAtMost(92) else height.coerceAtLeast(104)
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = effectiveH
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 14, 20, 14)
        }
        if (onRowClick != null) {
            holder.isClickable = true
            oemAttachTactilePress(holder) { glassPal.uiStyle }
            holder.setOnClickListener { onRowClick() }
        }
        val textBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textBox.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        if (!subtitle.isNullOrEmpty()) {
            textBox.addView(
                Ui.text(context, subtitle, ROW_SUB, glassPal.textSub).apply {
                    tag = SUBTITLE_MARK
                    setLineSpacing(4f, 1f)
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
            )
        }
        holder.addView(
            textBox,
            LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = ROW_CONTROL_GAP },
        )
        holder.addView(control, LinearLayout.LayoutParams(-2, -2))
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })
    }

    internal fun rowTitleText(s: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView =
        Ui.text(context, s, size, color, bold).apply { gravity = Gravity.CENTER_VERTICAL }

    internal fun kvRow(
        label: String,
        value: String,
        ok: Boolean,
        valueColor: Int? = null,
        parent: LinearLayout = hostCol,
    ): TextView {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = KV_ROW_H
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(18, 12, 18, 12)
        }
        holder.addView(
            Ui.text(context, label, 22f, glassPal.textSub, bold = false).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = 16 },
        )
        val readout = Ui.text(context, value, 22f, valueColor ?: if (ok) glassPal.accent else glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            fontFeatureSettings = "tnum"
            setLineSpacing(4f, 1f)
        }
        holder.addView(readout, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })
        return readout
    }

    internal fun switchRow(
        label: String,
        initial: Boolean,
        subtitle: String? = null,
        height: Int = ROW_H,
        onChange: (Boolean) -> Unit,
    ) {
        val toggle = BoardSwitch(context)
        toggle.tint = pal.accent
        toggle.checked = initial
        toggle.setOnClickListener {
            toggle.toggle()
            Motion.bump(toggle)
            onChange(toggle.checked)
            onApply?.invoke()
        }
        row(toggle, label, subtitle, height, onRowClick = { toggle.performClick() })
    }

    internal fun chipRow(
        label: String,
        options: List<String>,
        selected: Int,
        compact: Boolean = false,
        height: Int = ROW_H,
        chipH: Int = 0,
        subtitle: String? = null,
        subtitleMarked: Boolean = true,
        onPick: (Int) -> Unit,
    ) {
        val holder = FrameLayout(context).apply {
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 0, 20, 0)
        }
        val labelBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelBox.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        if (!subtitle.isNullOrEmpty()) {
            labelBox.addView(
                Ui.text(context, subtitle, ROW_SUB, glassPal.textSub).apply {
                    if (subtitleMarked) tag = SUBTITLE_MARK
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
            )
        }
        val labelTaken = if (label.isEmpty() && subtitle.isNullOrEmpty()) 0 else CHIP_LABEL_W
        if (labelTaken > 0) {
            holder.addView(labelBox, FrameLayout.LayoutParams(labelTaken, -1, Gravity.CENTER_VERTICAL))
        }
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        val seg = buildSegment(options, selected, compact, chipH) { index ->
            onPick(index)
            onApply?.invoke()
        }
        val segBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        segBox.addView(seg, LinearLayout.LayoutParams(-2, -2))
        scroll.addView(segBox, ViewGroup.LayoutParams(-1, -2))
        if (selected > 0) {
            scroll.post {
                val child = seg.getChildAt(selected) ?: return@post
                val target = (child.left - scroll.width / 2 + child.width / 2).coerceAtLeast(0)
                scroll.scrollTo(target, 0)
            }
        }
        holder.addView(
            scroll,
            FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL or Gravity.END).also {
                it.leftMargin = labelTaken
            },
        )
        val effectiveH = if (subtitle.isNullOrEmpty()) height.coerceAtMost(92) else height.coerceAtLeast(104)
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, effectiveH).also { it.bottomMargin = 10 })
    }

    private fun buildSegment(
        options: List<String>,
        selectedIndex: Int,
        compact: Boolean = false,
        chipH: Int = 0,
        onPick: (Int) -> Unit,
    ): LinearLayout {
        val seg = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = Ui.round(TRANSPARENT, PILL, 0f, TRANSPARENT)
            tag = CHIP_SEG_MARK
        }
        val views = ArrayList<TextView>()
        options.forEachIndexed { index, text ->
            val padX = if (chipH > 0 || compact) 18 else 22
            val padY = if (chipH > 0) 10 else 12
            val item = Ui.text(context, text, 20f, glassPal.textMain).apply {
                gravity = Gravity.CENTER
                setPadding(padX, padY, padX, padY)
                background = Ui.round(glassPal.cardBg, PILL, 1f, glassPal.border)
                oemAttachTactilePress(this) { glassPal.uiStyle }
                setOnClickListener {
                    views.forEachIndexed { i, v -> paintSegment(v, i == index) }
                    Motion.bump(this)
                    onPick(index)
                }
            }
            views.add(item)
            seg.addView(
                item,
                LinearLayout.LayoutParams(-2, -2).also { if (index > 0) it.leftMargin = 8 },
            )
        }
        views.forEachIndexed { i, v -> paintSegment(v, i == selectedIndex, animate = false) }
        return seg
    }

    private fun paintSegment(seg: TextView, active: Boolean, animate: Boolean = true) {
        val targetText = if (active) Color.WHITE else glassPal.textSub
        val targetFill = if (active) glassPal.selectedNeutralBg else glassPal.unselectedRowBg
        val targetStroke = if (active) 0x2AFFFFFF else glassPal.border
        seg.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
        val state = segmentPaints[seg]
            ?: SegmentPaint(targetText, targetFill, targetStroke).also { segmentPaints[seg] = it }
        val bg = seg.background as? GradientDrawable
        if (bg == null) {
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            seg.setTextColor(targetText)
            seg.background = Ui.round(targetFill, BUTTON_RADIUS, 1f, targetStroke)
            return
        }
        val fromText = state.text
        val fromFill = state.fill
        val fromStroke = state.stroke
        if (!animate || (fromText == targetText && fromFill == targetFill && fromStroke == targetStroke)) {
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            seg.setTextColor(targetText)
            bg.setColor(targetFill)
            bg.setStroke(1, targetStroke)
            return
        }
        Motion.animateProgress(seg, MotionSpec.STATE_BUMP_DURATION) { t ->
            val text = MotionSpec.lerpColor(fromText, targetText, t)
            val fill = MotionSpec.lerpColor(fromFill, targetFill, t)
            val stroke = MotionSpec.lerpColor(fromStroke, targetStroke, t)
            state.text = text
            state.fill = fill
            state.stroke = stroke
            seg.setTextColor(text)
            bg.setColor(fill)
            bg.setStroke(1, stroke)
        }
    }

    internal fun makeChevronDownView(color: Int): View = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        private val path = android.graphics.Path()

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val dx = 5.5f
            val dy = 3.0f
            path.reset()
            path.moveTo(cx - dx, cy - dy * 0.5f)
            path.lineTo(cx, cy + dy * 0.5f + 2f)
            path.lineTo(cx + dx, cy - dy * 0.5f)
            canvas.drawPath(path, paint)
        }
    }

    internal fun mediaPopupRow(
        label: String,
        sources: List<MediaSources.Source>,
        selectedIndex: Int,
        height: Int,
        onPick: (Int) -> Unit,
    ) {
        val holder = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = height.coerceAtLeast(82)
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 12, 20, 12)
            isClickable = true
        }
        holder.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 16 },
        )

        val valueText = Ui.text(
            context,
            sources.getOrNull(selectedIndex)?.label ?: "未选择",
            20f,
            glassPal.textMain,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            includeFontPadding = false
            tag = DROPDOWN_VALUE_MARK
        }
        val chevron = makeChevronDownView(glassPal.textSub)
        val valueBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 52
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
            setPadding(22, 10, 18, 10)
            isClickable = true
        }
        valueBox.addView(valueText, LinearLayout.LayoutParams(-2, -2))
        valueBox.addView(chevron, LinearLayout.LayoutParams(20, 20).also { it.leftMargin = 10 })
        holder.addView(valueBox, LinearLayout.LayoutParams(-2, -2))
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = settingsSurfaceBg(glassPal.elevatedBg, glassPal.border, stylePanelRadius())
            isClickable = true
            setPadding(12, 12, 12, 12)
            tag = MEDIA_POPUP_TAG
        }
        val layer = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener { hidePopup() }
        }
        layer.addView(panel, LayoutParams(MEDIA_POPUP_W, MEDIA_POPUP_H))
        removeMediaPopupLayer()
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        var current = selectedIndex
        val rows = ArrayList<FrameLayout>()
        val labels = ArrayList<TextView>()
        val tags = ArrayList<TextView>()

        panel.addView(
            Ui.text(context, "切换音乐来源", 18f, glassPal.textSub, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14, 0, 0, 0)
            },
            LinearLayout.LayoutParams(-1, MEDIA_POPUP_HEADER_H),
        )
        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        scroll.addView(listBox, ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val itemRadius = styleButtonRadius()
        fun paint() {
            rows.forEachIndexed { i, row ->
                val active = i == current
                row.background = if (active) settingsSelectableCardBg(selected = true, radius = itemRadius) else null
                labels[i].typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
                labels[i].setTextColor(if (active) Color.WHITE else glassPal.textSub)
                tags[i].visibility = if (active) View.VISIBLE else View.GONE
            }
        }

        sources.forEachIndexed { index, src ->
            val row = FrameLayout(context).apply {
                isClickable = true
                oemAttachTactilePress(this) { glassPal.uiStyle }
            }
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(src.brandColor)
                setSize(22, 22)
            }
            val name = Ui.text(context, src.label, 21f, glassPal.textMain).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(18, 0, 80, 0)
                setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
                compoundDrawablePadding = 14
                tag = DROPDOWN_OPTION_MARK
                isClickable = true
            }
            row.addView(name, FrameLayout.LayoutParams(-1, -1))
            val tagView = Ui.text(context, "当前", 17f, glassPal.accent, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(tagView, FrameLayout.LayoutParams(-2, -1, Gravity.END).also { it.rightMargin = 16 })
            rows.add(row)
            labels.add(name)
            tags.add(tagView)
            row.setOnClickListener {
                current = index
                paint()
                valueText.text = src.label
                hidePopup()
                onPick(index)
                onApply?.invoke()
            }
            name.setOnClickListener { row.performClick() }
            listBox.addView(row, LinearLayout.LayoutParams(-1, MEDIA_POPUP_ROW_H))
        }

        paint()

        fun openAt(box: View) {
            layer.visibility = View.VISIBLE
            panel.post {
                val loc = IntArray(2)
                box.getLocationInWindow(loc)
                val self = IntArray(2)
                getLocationInWindow(self)
                val px = loc[0] - self[0]
                val py = loc[1] - self[1]
                val availBottom = (Design.H - bottomReserve).toInt() - 24
                val minTop = Design.STATUS_H.toInt() + 12
                val maxPopupH = (availBottom - minTop).coerceAtLeast(320)
                val popupH = minOf(MEDIA_POPUP_H, maxPopupH)
                val left = (px + box.width - MEDIA_POPUP_W)
                    .coerceIn(24, (width - 24 - MEDIA_POPUP_W).coerceAtLeast(24))
                val top = (py + box.height + 10)
                    .coerceAtMost(availBottom - popupH)
                    .coerceAtLeast(minTop)
                (panel.layoutParams as LayoutParams).also { lp ->
                    lp.height = popupH
                    lp.leftMargin = left
                    lp.topMargin = top
                }
                panel.requestLayout()
            }
        }

        oemAttachTactilePress(holder) { glassPal.uiStyle }
        holder.setOnClickListener { openAt(valueBox) }
        oemAttachTactilePress(valueBox) { glassPal.uiStyle }
        valueBox.setOnClickListener { openAt(valueBox) }
    }

    private fun hidePopup() {
        mediaPopupLayer()?.visibility = View.GONE
    }

    private fun mediaPopupLayer(): FrameLayout? {
        for (i in 0 until childCount) {
            val c = getChildAt(i) as? FrameLayout ?: continue
            if (c.childCount == 1 && c.getChildAt(0)?.tag == MEDIA_POPUP_TAG) return c
        }
        return null
    }

    private fun removeMediaPopupLayer() {
        while (true) {
            val layer = mediaPopupLayer() ?: return
            removeView(layer)
        }
    }

    internal fun dropdownRow(
        label: String,
        options: List<String>,
        selectedIndex: Int,
        height: Int = ROW_H,
        onPick: (Int) -> Unit,
    ) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = height.coerceAtMost(92)
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 12, 20, 12)
            isClickable = true
        }
        holder.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 16 },
        )

        val valueText = Ui.text(context, options.getOrNull(selectedIndex) ?: "未选择", 20f, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            includeFontPadding = false
            tag = DROPDOWN_VALUE_MARK
        }
        val chevron = makeChevronDownView(glassPal.textSub)
        val valueBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 52
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
            setPadding(22, 10, 18, 10)
            isClickable = true
        }
        valueBox.addView(valueText, LinearLayout.LayoutParams(-2, -2))
        valueBox.addView(chevron, LinearLayout.LayoutParams(20, 20).also { it.leftMargin = 10 })
        holder.addView(valueBox, LinearLayout.LayoutParams(-2, -2))
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = settingsSurfaceBg(glassPal.cardBg, glassPal.border, styleRowRadius())
            setPadding(8, 8, 8, 8)
        }
        hostCol.addView(panel, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })

        val optRadius = styleButtonRadius()
        fun paintOption(item: TextView, active: Boolean) {
            item.setTextColor(if (active) Color.WHITE else glassPal.textSub)
            item.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
            item.background = if (active) settingsSelectableCardBg(selected = true, radius = optRadius) else null
        }

        val optionViews = ArrayList<TextView>()
        options.forEach { text ->
            val item = Ui.text(context, text, 20f, glassPal.textMain).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 0, 20, 0)
                tag = DROPDOWN_OPTION_MARK
                isClickable = true
                oemAttachTactilePress(this) { glassPal.uiStyle }
            }
            optionViews.add(item)
            panel.addView(item, LinearLayout.LayoutParams(-1, 58))
        }

        var current = selectedIndex
        optionViews.forEachIndexed { i, v -> paintOption(v, i == current) }

        var expanded = false
        fun toggle() {
            expanded = !expanded
            panel.visibility = if (expanded) View.VISIBLE else View.GONE
            chevron.animate()
                .rotation(if (expanded) 180f else 0f)
                .setDuration(MotionSpec.KNOB_DURATION)
                .setInterpolator(Motion.STANDARD)
                .start()
            if (expanded) {
                panel.post {
                    var y = panel.top
                    var p: android.view.ViewParent? = panel.parent
                    while (p is View && p !== body) {
                        val pv = p as View
                        y += pv.top
                        p = pv.parent
                    }
                    val viewBottom = bodyScroll.scrollY + bodyScroll.height
                    if (y + panel.height > viewBottom) {
                        bodyScroll.smoothScrollTo(0, (y - bodyScroll.height / 3).coerceAtLeast(0))
                    }
                }
            }
        }

        oemAttachTactilePress(holder) { glassPal.uiStyle }
        holder.setOnClickListener { toggle() }
        oemAttachTactilePress(valueBox) { glassPal.uiStyle }
        valueBox.setOnClickListener { toggle() }

        optionViews.forEachIndexed { index, item ->
            item.setOnClickListener {
                current = index
                optionViews.forEachIndexed { i, v -> paintOption(v, i == index) }
                valueText.text = options.getOrNull(index) ?: "未选择"
                if (expanded) toggle()
                onPick(index)
                onApply?.invoke()
            }
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        requestDisallowInterceptTouchEvent(true)
        return handled
    }

    override fun onDetachedFromWindow() {
        pageTeardown?.invoke()
        pageTeardown = null
        requestDisallowInterceptTouchEvent(false)
        super.onDetachedFromWindow()
    }

    internal fun makeButton(text: String, primary: Boolean, danger: Boolean, full: Boolean): TextView =
        Ui.text(
            context,
            text,
            21f,
            if (danger) 0xFFFFFFFF.toInt() else glassPal.textMain,
            bold = true,
        ).apply {
            gravity = if (full) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
            setPadding(BUTTON_PAD, 12, BUTTON_PAD, 12)
            tag = ACTION_BUTTON_MARK
            val btnRadius = styleButtonRadius()
            background = when {
                danger -> oemCardBg(context, 0x36F43F5E, 0x99F43F5E.toInt(), btnRadius)
                primary -> oemTitaniumKeyBg(context, glassPal, primary = true, radiusDp = 14)
                else -> settingsSurfaceBg(glassPal.softBg, glassPal.border, btnRadius)
            }
            oemAttachTactilePress(this) { glassPal.uiStyle }
        }

    internal fun actionButton(
        text: String,
        primary: Boolean = false,
        danger: Boolean = false,
        full: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val tv = makeButton(text, primary, danger, full)
        tv.setOnClickListener { onClick() }
        hostCol.addView(tv, LinearLayout.LayoutParams(if (full) -1 else -2, 64).also {
            it.topMargin = 2
            it.bottomMargin = 10
        })
        return tv
    }

    internal fun actionPair(
        left: String,
        right: String,
        leftPrimary: Boolean = false,
        onLeft: () -> Unit,
        onRight: () -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val l = makeButton(left, leftPrimary, false, false).apply { setOnClickListener { onLeft() } }
        val r = makeButton(right, false, false, false).apply { setOnClickListener { onRight() } }
        row.addView(l, LinearLayout.LayoutParams(0, 64, 1f))
        row.addView(r, LinearLayout.LayoutParams(0, 64, 1f).also { it.leftMargin = 12 })
        hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also {
            it.topMargin = 2
            it.bottomMargin = 10
        })
    }

    internal fun twoColumns(leftW: Int, gap: Int = COLUMN_GAP, block: (LinearLayout, LinearLayout) -> Unit) {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(left, LinearLayout.LayoutParams(leftW, -2))
        wrap.addView(right, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = gap })
        body.addView(wrap, LinearLayout.LayoutParams(-1, -2))
        block(left, right)
    }

    internal fun <R> inColumn(col: LinearLayout, block: () -> R): R {
        val prev = columnHost
        columnHost = col
        try {
            return block()
        } finally {
            columnHost = prev
        }
    }

    internal fun pillTag(text: String, color: Int): TextView {
        val tv = Ui.text(context, text, PILL_TAG_TEXT, color, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(14, 0, 14, 0)
            background = Ui.round(
                pal.withAlpha(color, PILL_TAG_FILL_ALPHA),
                10f,
                1f,
                pal.withAlpha(color, PILL_TAG_STROKE_ALPHA),
            )
        }
        tv.layoutParams = LinearLayout.LayoutParams(-2, PILL_TAG_H)
        return tv
    }

    internal fun logSetting(
        key: String,
        name: String,
        from: Any?,
        to: Any?,
        tag: String = LogTags.SETTING,
        vararg extra: Pair<String, Any?>,
    ) {
        val fields = arrayOf<Pair<String, Any?>>(
            "key" to key,
            "name" to name,
            "from" to from,
            "to" to to,
        ) + extra
        Logx.i(tag, "设置变更", *fields)
    }

    companion object {
        const val SHELL_SIDE = 24
        const val SHELL_BOTTOM = 24
        const val SHELL_GAP = 24
        const val NAV_W = 320
        const val CARD_RADIUS = 16f
        const val BUTTON_RADIUS = 12f
        const val PILL = 999f
        const val CONTENT_PAD = 28
        const val BODY_TOP = 88
        const val TITLE_SIZE = 32f
        const val GROUP_LABEL = 20f
        const val GROUP_GAP = 22
        const val ROW_H = 96
        const val MEDIA_DEFAULT_ROW_H = 62
        const val MEDIA_POPUP_TAG = "settings_media_popup"
        const val MEDIA_POPUP_W = 361
        const val MEDIA_POPUP_H = 625
        const val MEDIA_POPUP_HEADER_H = 44
        const val MEDIA_POPUP_ROW_H = 64
        const val COLUMN_GAP = 34
        const val ADB_LEFT_W = 660
        const val ADB_COL_GAP = 24
        const val KEY_SWITCH_ROW_H = 96
        const val KEY_ROW_H = 104
        const val KEY_MODE_ROW_H = 110
        const val S23_CAP_ROW_H = 56
        const val WALLPAPER_COL_W = 598
        const val WALLPAPER_THUMB_LABEL_H = 34
        const val ROW_TITLE = 24f
        const val ROW_SUB = 19f
        const val ROW_CONTROL_GAP = 24
        const val KV_ROW_H = 68
        const val CHIP_LABEL_W = 300
        const val PILL_TAG_H = 38
        const val PILL_TAG_TEXT = 18f
        const val PILL_TAG_FILL_ALPHA = 0x1F
        const val PILL_TAG_STROKE_ALPHA = 0x33
        const val BUTTON_GAP = 16
        const val LOG_LEFT_W = 790
        const val LOG_BUTTON_H = 64
        const val LOG_PREVIEW_LINES = 40
        const val LOG_TIME_TEXT = 18f
        const val LOG_TIME_W = 100
        const val LOG_BADGE_TEXT = 17f
        const val BADGE_RADIUS = 6f
        const val LOG_BODY_TEXT = 18f
        const val LOG_LINE_H = 44
        const val NAV_PAD = 14
        const val TREE_TOP = 16
        const val NAV_LABEL = 17f
        const val NAV_ITEM = 24f
        const val TREE_GROUP_X = NAV_PAD
        const val TREE_ITEM_X = NAV_PAD
        const val OEM_TREE_ITEM_H = 62
        const val OEM_TREE_ITEM_STEP = 70
        const val BUTTON_PAD = 24

        val NOTE_MARK = Any()
        val SUBTITLE_MARK = Any()
        val DROPDOWN_VALUE_MARK = Any()
        val DROPDOWN_OPTION_MARK = Any()
        val CHIP_SEG_MARK = Any()
        val ACTION_BUTTON_MARK = Any()

        private const val TRANSPARENT = 0x00000000

        const val KEY_BRIDGE_ENABLED = "session_bridge_enabled"
        val KEY_ACTION_LABELS: List<String> = listOf("无", "切换驾驶模式", "打开 360", "唤起语音助手")
        val KEY_ACTION_VALUES: List<Int> = listOf(
            Prefs.ACTION_NONE,
            Prefs.ACTION_DRIVE_MODE,
            Prefs.ACTION_360_TOGGLE,
            Prefs.ACTION_VOICE_ASSIST,
        )
    }
}

/** 方案 D V4 克制暗底激光轮廓开关（64×36 轨道 + 28px 滑块）。 */
internal class BoardSwitch(context: Context) : View(context) {

    var tint: Int = Skin.ACCENT
    var checked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (isAttachedToWindow) {
                animateKnob(value)
            } else {
                knobCx = if (value) ON_CX else OFF_CX
                invalidate()
            }
        }

    private var knobCx = OFF_CX
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(SW, SH)
    }

    fun toggle() {
        checked = !checked
    }

    private fun animateKnob(target: Boolean) {
        val from = knobCx
        val to = if (target) ON_CX else OFF_CX
        Motion.animateProgress(this, MotionSpec.KNOB_DURATION) { t ->
            knobCx = from + (to - from) * t
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)

        paint.style = Paint.Style.FILL
        paint.color = if (checked) (tint and 0x00FFFFFF) or 0x38000000 else 0xFF161C27.toInt()
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f
        paint.color = if (checked) (tint and 0x00FFFFFF) or 0xB8000000.toInt() else 0x24FFFFFF
        rect.inset(0.7f, 0.7f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        rect.set(0f, 0f, w, h)

        paint.style = Paint.Style.FILL
        paint.color = if (checked) 0xFFF8FAFC.toInt() else 0xFF94A3B8.toInt()
        canvas.drawCircle(knobCx, h / 2f, KNOB / 2f, paint)
    }

    companion object {
        const val SW = 64
        const val SH = 36
        const val KNOB = 28f
        private const val OFF_CX = 4f + KNOB / 2f
        private const val ON_CX = SW - 4f - KNOB / 2f
    }
}
