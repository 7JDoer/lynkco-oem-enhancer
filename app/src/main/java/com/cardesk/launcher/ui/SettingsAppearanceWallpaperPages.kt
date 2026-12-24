package com.cardesk.launcher.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.CustomWallpaper
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.WallpaperCarousel
import com.cardesk.launcher.core.Wallpapers
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.oem.OemDockStyleController
import com.cardesk.launcher.oem.widgets.OemColorTheme
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemTitaniumKeyBg
import com.cardesk.launcher.ui.dialogs.OnlineWallpaperDialog
import com.cardesk.launcher.ui.widget.WallpaperThumbView

/**
 * 座舱视觉模块：
 * - [pageAppearance]：3 套纯夜激光点缀色（极夜萤绿 / 琥珀流金 / 冰川冷青）+ 底栏 `#0A0D12` 深空融合与一键还原原厂；
 * - [pageWallpaper]：两栏桌面壁纸工作台（当前预览、云端精选、定时轮播、无图纯色模式、本地导入与 9 款内置山水壁纸）。
 */
internal fun SettingsOverlay.pageAppearance() {
    val curTheme = OemThemeConfig.theme

    section("座舱激光点缀色（纯夜 ≤ 2% 克制点缀）")
    val themeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    OemColorTheme.values().forEachIndexed { idx, theme ->
        val selected = theme == curTheme
        val accentCol = theme.swatchNight
        val previewBg = theme.previewBgNight
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(22, 18, 22, 18)
            background = settingsSelectableCardBg(selected = selected)
            oemAttachTactilePress(this) { glassPal.uiStyle }
            setOnClickListener {
                if (OemThemeConfig.setTheme(context, theme)) {
                    logSetting("oem_color_theme", "主题配色", curTheme.id, theme.id)
                    onThemeOrStyleChanged?.invoke() ?: run {
                        pal = withHighContrastText(basePal)
                        buildNavTree()
                    }
                }
            }
        }
        val topLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val swatchWrap = FrameLayout(context).apply {
            background = oemCardBg(context, previewBg, 0x1EFFFFFF, 999f)
            val dot = View(context).apply { background = oemPillBg(accentCol, 999f) }
            addView(dot, FrameLayout.LayoutParams(16, 16, Gravity.CENTER))
        }
        val radioDot = makeDoubleRingRadioView(selected = selected, ringColor = accentCol)
        topLine.addView(swatchWrap, LinearLayout.LayoutParams(36, 36))
        topLine.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        topLine.addView(radioDot, LinearLayout.LayoutParams(24, 24))
        card.addView(topLine, LinearLayout.LayoutParams(-1, -2))
        card.addView(
            Ui.text(context, theme.label, 23f, if (selected) Color.WHITE else glassPal.textMain, bold = true).apply {
                maxLines = 1
            },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 14 },
        )
        card.addView(
            Ui.text(context, theme.subtitle, 17f, if (selected) glassPal.textSub else glassPal.textMuted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 5 },
        )
        themeRow.addView(
            card,
            LinearLayout.LayoutParams(0, 148, 1f).also {
                if (idx > 0) it.leftMargin = 16
            },
        )
    }
    hostCol.addView(themeRow, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 18 })

    section("底栏 (Dock) 深空融合与原厂还原")
    val curDockStyle = prefs.oemDockStyle
    val dockOptions = listOf(
        Triple(
            OemDockStyleController.STYLE_COCKPIT,
            "座舱深空融合底栏",
            "#0A0D12 深空底色同步 · 防眩柔光图标（推荐）",
        ),
        Triple(
            OemDockStyleController.STYLE_STOCK,
            "原厂默认底栏",
            "一键无损卸载覆盖层，100% 恢复出厂底栏",
        ),
    )
    val dockRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
    dockOptions.forEachIndexed { idx, (styleId, label, sub) ->
        val selected = curDockStyle == styleId
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(24, 18, 24, 18)
            background = settingsSelectableCardBg(selected = selected)
            oemAttachTactilePress(this) { glassPal.uiStyle }
            setOnClickListener {
                if (OemDockStyleController.isBusy()) {
                    Toast.makeText(context, "正在切换底栏样式，请稍候…", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                logSetting("oem_dock_style", "底栏样式", curDockStyle, styleId)
                prefs.oemDockStyle = styleId
                selectKeepingScroll(selectedKey)
                OemDockStyleController.applyDesiredStyleAsync(
                    context = context,
                    desiredStyle = styleId,
                    userTriggered = true,
                ) { _, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textCol.addView(
            Ui.text(context, label, 23f, if (selected) Color.WHITE else glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        textCol.addView(
            Ui.text(context, sub, 17f, if (selected) glassPal.textSub else glassPal.textMuted),
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 },
        )
        val radioDot = makeDoubleRingRadioView(selected = selected)
        card.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
        card.addView(radioDot, LinearLayout.LayoutParams(24, 24).also { it.leftMargin = 14 })
        dockRow.addView(
            card,
            LinearLayout.LayoutParams(0, 108, 1f).also {
                if (idx > 0) it.leftMargin = 16
            },
        )
    }
    hostCol.addView(dockRow, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 12 })
}

internal fun SettingsOverlay.pageWallpaper() {
    val current = Wallpapers.normalize(prefs.wallpaper)
    val core = CustomWallpaper
    val galleryItems = core.listGallery(context)
    val hasDayCustom = core.hasDay(context)
    val hasNightCustom = core.hasNight(context)
    val hasCustom = hasDayCustom || hasNightCustom || galleryItems.isNotEmpty()
    val usingCustom = prefs.wallpaperCustom && hasCustom
    val usingPureMatte = !usingCustom && prefs.wallpaperDefaultDayNight

    val activeGalleryId = prefs.wallpaperCustomActiveId.takeIf { id ->
        id.isNotBlank() && galleryItems.any { it.id == id }
    }.orEmpty()
    val effectiveActiveGalleryId = activeGalleryId.ifEmpty {
        if (usingCustom) galleryItems.firstOrNull()?.id.orEmpty() else ""
    }
    val dayCustomBmp = if (hasDayCustom) (core.cachedBitmap(night = false) ?: core.loadScaled(context, night = false)) else null
    val nightCustomBmp = if (hasNightCustom) (core.cachedBitmap(night = true) ?: core.loadScaled(context, night = true)) else null
    val activeCustomBmp = when {
        effectiveActiveGalleryId.isNotBlank() -> core.loadGalleryBitmap(context, effectiveActiveGalleryId)
            ?: nightCustomBmp
            ?: dayCustomBmp
        else -> nightCustomBmp ?: dayCustomBmp
    }

    var previewThumb: WallpaperThumbView? = null
    var captionView: TextView? = null
    var pureMatteCard: LinearLayout? = null
    var pureMatteTitle: TextView? = null
    var pureMatteCheck: TextView? = null
    val thumbs = ArrayList<WallpaperThumbView>()
    val labels = ArrayList<TextView>()

    fun wpCard(topGap: Int = 14, block: () -> Unit) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 18, 20, 18)
        }
        hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = topGap })
        inColumn(card) { block() }
    }

    fun wpCardHeader(
        title: String,
        tagText: String? = null,
        rightView: View? = null,
    ) {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Ui.text(context, title, 22f, glassPal.textMain, bold = true), LinearLayout.LayoutParams(-2, -2))
        if (!tagText.isNullOrEmpty()) {
            header.addView(
                Ui.text(context, tagText, 17f, glassPal.textSub).apply {
                    setPadding(12, 4, 12, 4)
                    background = oemCardBg(context, glassPal.cardBg, glassPal.border, Shape.PILL)
                },
                LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
            )
        }
        header.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        if (rightView != null) {
            header.addView(rightView, LinearLayout.LayoutParams(-2, -2))
        }
        hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 12 })
    }

    fun wpHeaderPill(label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
        Ui.text(context, label, 19f, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = 46
            setPadding(20, 8, 20, 8)
            background = if (primary) {
                oemTitaniumKeyBg(context, glassPal, primary = true, radiusDp = 999)
            } else {
                oemCardBg(context, glassPal.cardBg, glassPal.border, SettingsOverlay.PILL)
            }
            oemAttachTactilePress(this) { glassPal.uiStyle }
            setOnClickListener { onClick() }
        }

    fun refresh(index: Int, pureMatteMode: Boolean = usingPureMatte) {
        val spec = Wallpapers.spec(index)
        previewThumb?.let { p ->
            p.defaultDayNight = pureMatteMode
            p.palette = pal
            p.spec = spec
        }
        captionView?.text = when {
            usingCustom -> "当前：自定义壁纸"
            pureMatteMode -> "当前：Neon 纯色深空座舱底色（无背景图片）"
            else -> "当前：内置精选 · ${spec.name}"
        }
        pureMatteCard?.background = settingsSelectableCardBg(selected = pureMatteMode)
        pureMatteTitle?.setTextColor(if (pureMatteMode) Color.WHITE else glassPal.textMain)
        pureMatteCheck?.text = if (pureMatteMode) "●" else ""
        thumbs.forEachIndexed { i, t ->
            val on = !pureMatteMode && !usingCustom && i == index
            t.chosen = on
            labels[i].setTextColor(if (on) Color.WHITE else glassPal.textSub)
            labels[i].typeface = Typeface.create(Typeface.DEFAULT, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    twoColumns(SettingsOverlay.WALLPAPER_COL_W + 24) { left, right ->
        inColumn(left) {
            wpCard(topGap = 0) {
                wpCardHeader(
                    title = "当前桌面背景",
                    rightView = wpHeaderPill("云端精选壁纸 ›", primary = true) {
                        openOnlineWallpaperDialog()
                    },
                )
                val previewHolder = FrameLayout(context)
                if (usingCustom && activeCustomBmp != null) {
                    val iv = ImageView(context).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        background = Ui.round(pal.surfaceSoft, SettingsOverlay.CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                        clipToOutline = true
                        setImageBitmap(activeCustomBmp)
                    }
                    previewHolder.addView(iv, FrameLayout.LayoutParams(-1, -1))
                    val border = View(context).apply {
                        background = Ui.round(0x00000000, SettingsOverlay.CARD_RADIUS, 2f, glassPal.accent)
                    }
                    previewHolder.addView(border, FrameLayout.LayoutParams(-1, -1))
                } else {
                    val p = WallpaperThumbView(
                        context,
                        Wallpapers.spec(current),
                        pal.night,
                        glassPal.accent,
                    ).apply {
                        defaultDayNight = usingPureMatte
                        palette = pal
                        chosen = true
                    }
                    previewThumb = p
                    previewHolder.addView(p, FrameLayout.LayoutParams(-1, -1))
                }
                hostCol.addView(previewHolder, LinearLayout.LayoutParams(-1, 236))

                val caption = Ui.text(
                    context,
                    "",
                    18.5f,
                    if (usingCustom || usingPureMatte) glassPal.accent else glassPal.textSub,
                )
                captionView = caption
                hostCol.addView(caption, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 })
            }

            wpCard(topGap = 14) {
                wpCardHeader(title = "壁纸自动轮播")
                switchRow(
                    "定时轮播",
                    prefs.wallpaperCarousel,
                    "按设定间隔自动切换静态背景",
                    height = 54,
                ) { on ->
                    if (on && galleryItems.isNotEmpty() && prefs.wallpaperCarouselCustomIds.isEmpty()) {
                        prefs.wallpaperCarouselCustomIds = galleryItems.map { it.id }
                    }
                    prefs.wallpaperCarousel = on
                    logSetting("design_wallpaper_carousel", "壁纸轮播", !on, on, LogTags.SETTING)
                    onWallpaperCarouselChange?.invoke(on)
                }

                val pillRadius = SettingsOverlay.PILL
                val intervalOptions = WallpaperCarousel.INTERVAL_SECONDS
                    .map { if (it >= 60) "${it / 60} 分钟" else "$it 秒" }
                val currentInterval = WallpaperCarousel.normalizeInterval(prefs.wallpaperCarouselIntervalSec)
                var selectedIdx = intervalOptions.indexOf(
                    if (currentInterval >= 60) "${currentInterval / 60} 分钟" else "$currentInterval 秒",
                ).coerceAtLeast(0)
                val intervalRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                intervalRow.addView(
                    Ui.text(context, "轮播间隔", 19.5f, glassPal.textMain, bold = true),
                    LinearLayout.LayoutParams(-2, -2),
                )
                intervalRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                val pillViews = ArrayList<TextView>()
                fun paintIntervalPills() {
                    pillViews.forEachIndexed { idx, tv ->
                        val on = idx == selectedIdx
                        tv.setTextColor(if (on) Color.WHITE else glassPal.textSub)
                        tv.background = if (on) {
                            settingsSelectableCardBg(selected = true, radius = pillRadius)
                        } else {
                            oemCardBg(context, glassPal.unselectedRowBg, glassPal.border, pillRadius)
                        }
                    }
                }
                intervalOptions.forEachIndexed { idx, label ->
                    val tv = Ui.text(context, label, 18f, glassPal.textSub, bold = true).apply {
                        gravity = Gravity.CENTER
                        setPadding(16, 0, 16, 0)
                        oemAttachTactilePress(this) { glassPal.uiStyle }
                        setOnClickListener {
                            if (selectedIdx == idx) return@setOnClickListener
                            selectedIdx = idx
                            paintIntervalPills()
                            val sec = WallpaperCarousel.INTERVAL_SECONDS[idx]
                            prefs.wallpaperCarouselIntervalSec = sec
                            logSetting("design_wallpaper_carousel_interval", "轮播间隔", currentInterval, sec, LogTags.SETTING)
                        }
                    }
                    pillViews.add(tv)
                    intervalRow.addView(tv, LinearLayout.LayoutParams(-2, 44).also { if (idx > 0) it.leftMargin = 8 })
                }
                paintIntervalPills()
                hostCol.addView(intervalRow, LinearLayout.LayoutParams(-1, 52).also { it.topMargin = 6 })

                val sourceKeys = WallpaperCarousel.SOURCE_KEYS
                var activeSource = prefs.wallpaperCarouselSource
                val sourceRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                sourceRow.addView(
                    Ui.text(context, "轮播范围", 19.5f, glassPal.textMain, bold = true),
                    LinearLayout.LayoutParams(-2, -2),
                )
                sourceRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                val sourcePills = ArrayList<TextView>()
                fun paintSourcePills() {
                    sourceKeys.forEachIndexed { idx, key ->
                        val on = key == activeSource
                        val tv = sourcePills[idx]
                        tv.setTextColor(if (on) Color.WHITE else glassPal.textSub)
                        tv.background = if (on) {
                            settingsSelectableCardBg(selected = true, radius = pillRadius)
                        } else {
                            oemCardBg(context, glassPal.unselectedRowBg, glassPal.border, pillRadius)
                        }
                    }
                }
                sourceKeys.forEachIndexed { idx, key ->
                    val tv = Ui.text(
                        context,
                        WallpaperCarousel.sourceLabel(key),
                        18f,
                        glassPal.textSub,
                        bold = true,
                    ).apply {
                        gravity = Gravity.CENTER
                        setPadding(16, 0, 16, 0)
                        oemAttachTactilePress(this) { glassPal.uiStyle }
                        setOnClickListener {
                            if (activeSource == key) return@setOnClickListener
                            val prev = activeSource
                            activeSource = key
                            prefs.wallpaperCarouselSource = key
                            if (key != WallpaperCarousel.SOURCE_PRESET && galleryItems.isNotEmpty()) {
                                prefs.wallpaperCarouselCustomIds = galleryItems.map { it.id }
                                prefs.wallpaperCarouselCustomConfigured = false
                            }
                            paintSourcePills()
                            logSetting("design_wallpaper_carousel_source", "轮播范围", prev, key, LogTags.SETTING)
                            onWallpaperCarouselChange?.invoke(prefs.wallpaperCarousel)
                        }
                    }
                    sourcePills.add(tv)
                    sourceRow.addView(tv, LinearLayout.LayoutParams(-2, 44).also { if (idx > 0) it.leftMargin = 8 })
                }
                paintSourcePills()
                hostCol.addView(sourceRow, LinearLayout.LayoutParams(-1, 52).also { it.topMargin = 6 })
            }
        }

        inColumn(right) {
            wpCard(topGap = 0) {
                wpCardHeader(title = "无图纯色模式")
                val matteRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(20, 16, 20, 16)
                    oemAttachTactilePress(this) { glassPal.uiStyle }
                    setOnClickListener {
                        if (usingPureMatte) return@setOnClickListener
                        prefs.wallpaperDefaultDayNight = true
                        prefs.wallpaperCustom = false
                        prefs.wallpaperCustomActiveId = ""
                        prefs.videoWallpaperEnabled = false
                        prefs.videoWallpaper = false
                        logSetting("design_wallpaper_default_daynight", "壁纸", "image", "pure_matte_daynight", LogTags.SETTING)
                        refresh(current, pureMatteMode = true)
                        onUseDefaultDayNightWallpaper?.invoke()
                        selectKeepingScroll(selectedKey)
                    }
                }
                val matteTextCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val mTitle = Ui.text(context, "Neon 纯色座舱底色", 21.5f, glassPal.textMain, bold = true)
                val mSub = Ui.text(context, "不使用背景图片 · 呈现纯净曜石深黑哑光座舱底色", 17.5f, glassPal.textSub)
                matteTextCol.addView(mTitle, LinearLayout.LayoutParams(-1, -2))
                matteTextCol.addView(mSub, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 })
                val mCheck = Ui.text(context, "", 23f, glassPal.accent, bold = true).apply {
                    gravity = Gravity.CENTER
                }
                matteRow.addView(matteTextCol, LinearLayout.LayoutParams(0, -2, 1f))
                matteRow.addView(mCheck, LinearLayout.LayoutParams(34, -2))

                pureMatteCard = matteRow
                pureMatteTitle = mTitle
                pureMatteCheck = mCheck
                hostCol.addView(matteRow, LinearLayout.LayoutParams(-1, -2))
            }

            wpCard(topGap = 14) {
                wpCardHeader(
                    title = "图片壁纸库",
                    rightView = wpHeaderPill("+ 导入本地图片", primary = false) {
                        (onPickWallpaper ?: onImportWallpaper)?.invoke()
                    },
                )

                if (galleryItems.isNotEmpty()) {
                    val galHeader = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    galHeader.addView(
                        Ui.text(context, "我的壁纸（${galleryItems.size} 张）", 19f, glassPal.textMain, bold = true),
                        LinearLayout.LayoutParams(0, -2, 1f),
                    )
                    galHeader.addView(
                        Ui.text(context, "点选设为桌面壁纸", 17f, glassPal.textMuted),
                        LinearLayout.LayoutParams(-2, -2),
                    )
                    hostCol.addView(galHeader, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 8 })

                    val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    val cellRadius = styleButtonRadius()
                    galleryItems.forEachIndexed { idx, item ->
                        val isAct = usingCustom && item.id == effectiveActiveGalleryId
                        val thumbBmp = core.loadThumb(context, item.id)
                        val cell = FrameLayout(context).apply {
                            oemAttachTactilePress(this) { glassPal.uiStyle }
                            setOnClickListener { onSelectCustomGalleryWallpaper?.invoke(item.id) }
                        }
                        val iv = ImageView(context).apply {
                            scaleType = ImageView.ScaleType.CENTER_CROP
                            background = oemCardBg(context, glassPal.cardBg, glassPal.border, cellRadius)
                            clipToOutline = true
                            if (thumbBmp != null) setImageBitmap(thumbBmp)
                        }
                        cell.addView(iv, FrameLayout.LayoutParams(-1, -1))
                        val bd = View(context).apply {
                            background = Ui.round(
                                0x00000000,
                                cellRadius,
                                if (isAct) 3f else 1f,
                                if (isAct) glassPal.accent else glassPal.border,
                            )
                        }
                        cell.addView(bd, FrameLayout.LayoutParams(-1, -1))
                        val delBtn = Ui.text(context, "×", 20f, 0xFFF4F8FC.toInt(), bold = true).apply {
                            gravity = Gravity.CENTER
                            background = Ui.round(0xCC121826.toInt(), 18f)
                            setOnClickListener {
                                showConfirmDialog(
                                    "移除这张壁纸？",
                                    "将从本地壁纸库与轮播列表中删除。",
                                    confirmLabel = "确认移除",
                                    danger = true,
                                ) {
                                    onDeleteCustomGalleryWallpaper?.invoke(item.id)
                                }
                            }
                        }
                        cell.addView(
                            delBtn,
                            FrameLayout.LayoutParams(36, 36, Gravity.TOP or Gravity.END).also {
                                it.topMargin = 5
                                it.rightMargin = 5
                            },
                        )
                        strip.addView(
                            cell,
                            LinearLayout.LayoutParams(156, 92).also { if (idx > 0) it.leftMargin = 10 },
                        )
                    }
                    val hScroll = HorizontalScrollView(context).apply {
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                        addView(strip, FrameLayout.LayoutParams(-2, -2))
                    }
                    hostCol.addView(hScroll, LinearLayout.LayoutParams(-1, 96).also { it.bottomMargin = 14 })
                }

                hostCol.addView(
                    Ui.text(context, "内置精选壁纸（9 款 · 点选即切换）", 19f, glassPal.textMain, bold = true),
                    LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 8 },
                )
                for (r in 0 until 3) {
                    val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    for (c in 0 until 3) {
                        val index = r * 3 + c
                        val spec = Wallpapers.spec(index)
                        val cell = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                        val thumb = WallpaperThumbView(context, spec, pal.night, glassPal.accent).apply {
                            oemAttachTactilePress(this) { glassPal.uiStyle }
                        }
                        val label = Ui.text(context, spec.name, 17.5f, glassPal.textSub).apply {
                            gravity = Gravity.CENTER
                        }
                        cell.addView(thumb, LinearLayout.LayoutParams(-1, 86))
                        cell.addView(label, LinearLayout.LayoutParams(-1, SettingsOverlay.WALLPAPER_THUMB_LABEL_H).also { it.topMargin = 4 })
                        line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).also { if (c > 0) it.leftMargin = 12 })
                        thumbs.add(thumb)
                        labels.add(label)
                    }
                    hostCol.addView(line, LinearLayout.LayoutParams(-1, -2).also { if (r > 0) it.topMargin = 8 })
                }

                thumbs.forEachIndexed { index, thumb ->
                    thumb.setOnClickListener {
                        val from = prefs.wallpaper
                        val next = Wallpapers.normalize(index)
                        if (next == from && !usingPureMatte && !usingCustom) return@setOnClickListener
                        prefs.wallpaperDefaultDayNight = false
                        prefs.wallpaperCustom = false
                        prefs.wallpaperCustomActiveId = ""
                        prefs.wallpaper = next
                        logSetting(
                            "design_wallpaper_index", "壁纸", from, next, LogTags.SETTING,
                            "name" to Wallpapers.name(next),
                        )
                        refresh(next, pureMatteMode = false)
                        onWallpaperChange?.invoke(next)
                        selectKeepingScroll(selectedKey)
                    }
                }
            }
        }
    }

    refresh(current)
}

private fun SettingsOverlay.openOnlineWallpaperDialog() {
    activeModal?.let { prev ->
        removeView(prev)
        activeModal = null
        activeModalDismiss = null
    }
    val dlg = OnlineWallpaperDialog(
        context = context,
        pal = pal,
        onApplied = { kind, night ->
            onOnlineWallpaperApplied?.invoke(kind, night)
        },
    ).apply {
        bottomReservePx = bottomReserve.toInt()
    }
    val closeSelf: () -> Unit = {
        if (activeModal === dlg) {
            activeModal = null
            activeModalDismiss = null
        }
        dlg.dismissAnimated { removeView(dlg) }
    }
    dlg.onClose = closeSelf
    activeModal = dlg
    activeModalDismiss = {
        if (!dlg.handleBackPress()) closeSelf()
    }
    addView(dlg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
}
