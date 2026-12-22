package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickApps
import com.cardesk.launcher.core.WEATHER_KEY_CITY
import com.cardesk.launcher.core.WEATHER_KEY_DISTRICT
import com.cardesk.launcher.core.WEATHER_KEY_SKY
import com.cardesk.launcher.core.WEATHER_KEY_TEMP
import com.cardesk.launcher.core.WEATHER_PREFS_NAME
import com.cardesk.launcher.core.WeatherDesk
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.ui.pip.PipSurface
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleSignalSampler
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val TAG = "OemLibraryCards"

// ==================================================================
// 1. 快捷车控卡（统一磨砂玻璃 + 矢量图标 + 3 档 LED · 支持 1×2 与 1×1）
// ==================================================================

class OemQuickControlCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = false,
) : LinearLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private var latestState: HvacState = runCatching { VehicleController.state }.getOrDefault(HvacState())

    private val headerBadge: OemHeaderBadge
    private val titleView: TextView
    private val statusBadge: TextView

    // 1x2 rich seat tiles
    private var seatHeatD: SeatTile? = null
    private var seatVentD: SeatTile? = null
    private var seatHeatP: SeatTile? = null
    private var seatVentP: SeatTile? = null
    private var btnMaxFan: IconRowBtn? = null
    private var btnPowerWide: IconRowBtn? = null
    private var chipDefrostF: MiniIconChip? = null
    private var chipDefrostR: MiniIconChip? = null
    private var chipAc: MiniIconChip? = null
    private var chipCirc: MiniIconChip? = null

    // 1x1 compact 3x2 tiles
    private var cHeatD: CompactIconTile? = null
    private var cVentD: CompactIconTile? = null
    private var cAc: CompactIconTile? = null
    private var cHeatP: CompactIconTile? = null
    private var cVentP: CompactIconTile? = null
    private var cDefrostF: CompactIconTile? = null

    private val observer: (HvacState) -> Unit = { state ->
        latestState = state
        post { render(state) }
    }

    init {
        orientation = VERTICAL
        isClickable = true
        val padH = oemDpInt(context, if (compact) 16 else 20)
        val padV = oemDpInt(context, if (compact) 14 else 18)
        setPadding(padH, padV, padH, padV)

        // 顶栏
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBadge = OemHeaderBadge(context, OemIcon.CAR, sizeDp = if (compact) 30 else 36, iconDp = if (compact) 18 else 22)
        titleView = oemText(context, "快捷车控", if (compact) 21f else 25f, bold = true)
        statusBadge = oemText(context, "空调待命", if (compact) 17f else 18f, bold = true).apply {
            setPadding(oemDpInt(context, 12), oemDpInt(context, 5), oemDpInt(context, 12), oemDpInt(context, 5))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(headerBadge)
        header.addView(titleView, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
        header.addView(statusBadge)
        addView(header, LayoutParams(-1, -2))

        if (compact) {
            // 1×1：3×2 高频带图标快捷键
            val gap = oemDpInt(context, 10)
            val r1 = LinearLayout(context).apply { orientation = HORIZONTAL }
            cHeatD = CompactIconTile(context, OemIcon.SEAT_HEAT, "主驾热") { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true) }
            cVentD = CompactIconTile(context, OemIcon.SEAT_VENT, "主驾风") { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false) }
            cAc = CompactIconTile(context, OemIcon.SNOWFLAKE, "A/C 制冷") { VehicleController.toggleAc() }
            r1.addView(cHeatD, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r1.addView(cVentD, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r1.addView(cAc, LayoutParams(0, -1, 1f))

            val r2 = LinearLayout(context).apply { orientation = HORIZONTAL }
            cHeatP = CompactIconTile(context, OemIcon.SEAT_HEAT, "副驾热") { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, true) }
            cVentP = CompactIconTile(context, OemIcon.SEAT_VENT, "副驾风") { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, false) }
            cDefrostF = CompactIconTile(context, OemIcon.DEFROST_FRONT, "前除霜") { VehicleController.toggleDefrostFront() }
            r2.addView(cHeatP, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r2.addView(cVentP, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r2.addView(cDefrostF, LayoutParams(0, -1, 1f))

            addView(r1, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 12) })
            addView(r2, LayoutParams(-1, 0, 1f).apply { topMargin = gap })
        } else {
            // 1×2：完整车控台（2×2 座椅 + 最大风挡/空调开关 + 底部 4 图标芯片）
            val gap = oemDpInt(context, 12)
            val r1 = LinearLayout(context).apply { orientation = HORIZONTAL }
            seatHeatD = SeatTile(context, OemIcon.SEAT_HEAT, "主驾加热", isHeat = true) { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true) }
            seatVentD = SeatTile(context, OemIcon.SEAT_VENT, "主驾通风", isHeat = false) { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false) }
            r1.addView(seatHeatD, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r1.addView(seatVentD, LayoutParams(0, -1, 1f))
            addView(r1, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 14) })

            val r2 = LinearLayout(context).apply { orientation = HORIZONTAL }
            seatHeatP = SeatTile(context, OemIcon.SEAT_HEAT, "副驾加热", isHeat = true) { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, true) }
            seatVentP = SeatTile(context, OemIcon.SEAT_VENT, "副驾通风", isHeat = false) { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, false) }
            r2.addView(seatHeatP, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r2.addView(seatVentP, LayoutParams(0, -1, 1f))
            addView(r2, LayoutParams(-1, 0, 1f).apply { topMargin = gap })

            val r3 = LinearLayout(context).apply { orientation = HORIZONTAL }
            btnMaxFan = IconRowBtn(context, OemIcon.WIND, "最大风挡") { VehicleController.toggleMaxFan() }
            btnPowerWide = IconRowBtn(context, OemIcon.BOLT, "空调电源") { VehicleController.togglePower() }
            r3.addView(btnMaxFan, LayoutParams(0, oemDpInt(context, 72), 1f).apply { rightMargin = gap })
            r3.addView(btnPowerWide, LayoutParams(0, oemDpInt(context, 72), 1f))
            addView(r3, LayoutParams(-1, -2).apply { topMargin = gap })

            val r4 = LinearLayout(context).apply { orientation = HORIZONTAL }
            val cGap = oemDpInt(context, 10)
            chipDefrostF = MiniIconChip(context, OemIcon.DEFROST_FRONT, "前除霜") { VehicleController.toggleDefrostFront() }
            chipDefrostR = MiniIconChip(context, OemIcon.DEFROST_REAR, "后除霜") { VehicleController.toggleDefrostRear() }
            chipAc = MiniIconChip(context, OemIcon.SNOWFLAKE, "A/C") { VehicleController.toggleAc() }
            chipCirc = MiniIconChip(context, OemIcon.CIRCULATION, "外循环") { VehicleController.toggleCirculation() }
            r4.addView(chipDefrostF, LayoutParams(0, oemDpInt(context, 78), 1f).apply { rightMargin = cGap })
            r4.addView(chipDefrostR, LayoutParams(0, oemDpInt(context, 78), 1f).apply { rightMargin = cGap })
            r4.addView(chipAc, LayoutParams(0, oemDpInt(context, 78), 1f).apply { rightMargin = cGap })
            r4.addView(chipCirc, LayoutParams(0, oemDpInt(context, 78), 1f))
            addView(r4, LayoutParams(-1, -2).apply { topMargin = gap })
        }

        applyTheme()
        render(latestState)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        VehicleController.addObserver(observer)
        refreshTheme()
        latestState = runCatching { VehicleController.state }.getOrDefault(HvacState())
        render(latestState)
    }

    override fun onDetachedFromWindow() {
        VehicleController.removeObserver(observer)
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    fun refreshNow() {
        latestState = runCatching { VehicleController.state }.getOrDefault(HvacState())
        render(latestState)
    }

    fun detachObserver() {
        VehicleController.removeObserver(observer)
    }

    override fun refreshTheme(force: Boolean) {
        val nowNight = oemIsNight(context)
        val nowVer = OemThemeConfig.version
        if (force || nowNight != night || nowVer != themeVersion) {
            night = nowNight
            themeVersion = nowVer
            applyTheme()
            render(latestState)
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        headerBadge.applyPalette(p)
        titleView.setTextColor(p.textMain)
    }

    private fun render(s: HvacState) {
        val p = pal()
        if (s.power) {
            val fanStr = if (s.fanAuto) "自动" else "${s.fanLevel}档"
            statusBadge.text = String.format(Locale.US, "%.1f° · %s", s.tempDriver, fanStr)
            statusBadge.setTextColor(p.accent)
            statusBadge.background = oemCardBg(context, p.accentSoft, p.accentBorder, oemDp(context, 14))
        } else {
            statusBadge.text = "空调已关闭"
            statusBadge.setTextColor(p.textSub)
            statusBadge.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 14))
        }

        if (compact) {
            cHeatD?.bind(if (s.seatHeatDriver > 0) "主驾热·${s.seatHeatDriver}" else "主驾热", s.seatHeatDriver > 0, isWarm = true, isCool = false, p = p)
            cVentD?.bind(if (s.seatVentDriver > 0) "主驾风·${s.seatVentDriver}" else "主驾风", s.seatVentDriver > 0, isWarm = false, isCool = true, p = p)
            cAc?.bind("A/C 制冷", active = s.ac, isWarm = false, isCool = true, p = p)
            cHeatP?.bind(if (s.seatHeatPassenger > 0) "副驾热·${s.seatHeatPassenger}" else "副驾热", s.seatHeatPassenger > 0, isWarm = true, isCool = false, p = p)
            cVentP?.bind(if (s.seatVentPassenger > 0) "副驾风·${s.seatVentPassenger}" else "副驾风", s.seatVentPassenger > 0, isWarm = false, isCool = true, p = p)
            cDefrostF?.bind("前除霜", s.defrostFront, isWarm = true, isCool = false, p = p)
        } else {
            seatHeatD?.bind(s.seatHeatDriver, p)
            seatVentD?.bind(s.seatVentDriver, p)
            seatHeatP?.bind(s.seatHeatPassenger, p)
            seatVentP?.bind(s.seatVentPassenger, p)
            btnMaxFan?.bind("最大风挡", s.fanLevel >= 7, isTeal = false, isCool = true, p = p)
            btnPowerWide?.bind(if (s.power) "空调已开" else "空调已关", active = s.power, isTeal = true, isCool = false, p = p)
            chipDefrostF?.bind("前除霜", s.defrostFront, isWarm = true, p = p)
            chipDefrostR?.bind("后除霜", s.defrostRear, isWarm = true, p = p)
            chipAc?.bind("A/C", s.ac, isWarm = false, p = p)
            val isInner = s.circulation == 0
            chipCirc?.bind(if (isInner) "内循环" else "外循环", isInner, isWarm = false, p = p)
        }
    }

    private inner class SeatTile(
        ctx: Context,
        icon: OemIcon,
        title: String,
        private val isHeat: Boolean,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val dotsView = OemSeatDotsView(ctx)
        private val titleTv = oemText(ctx, title, 21f, true)
        private val subTv = oemText(ctx, "已关闭", 18f, false)

        init {
            orientation = VERTICAL
            setPadding(oemDpInt(ctx, 16), oemDpInt(ctx, 14), oemDpInt(ctx, 16), oemDpInt(ctx, 14))
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }

            val topRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iSz = oemDpInt(ctx, 32)
            topRow.addView(iconView, LayoutParams(iSz, iSz))
            topRow.addView(View(ctx), LayoutParams(0, 1, 1f))
            topRow.addView(dotsView, LayoutParams(oemDpInt(ctx, 42), oemDpInt(ctx, 14)))
            addView(topRow, LayoutParams(-1, -2))
            addView(View(ctx), LayoutParams(1, 0, 1f))
            addView(titleTv, LayoutParams(-1, -2))
            addView(subTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 2) })
        }

        fun bind(level: Int, p: OemGlassPalette) {
            val active = level > 0
            val accent = if (isHeat) p.warm else p.cool
            val soft = if (isHeat) p.warmSoft else p.coolSoft
            val border = if (isHeat) p.warmBorder else p.coolBorder
            val r = oemDp(context, p.tileRadiusDp)
            if (active) {
                background = oemCardBg(context, soft, border, r)
                iconView.setColor(accent)
                titleTv.setTextColor(accent)
                subTv.setTextColor(accent)
                subTv.text = if (isHeat) "$level 档加热中" else "$level 档送风"
                dotsView.setState(level, accent, (accent and 0x00FFFFFF) or 0x40000000)
            } else {
                background = oemCardBg(context, p.softBg, p.border, r)
                iconView.setColor(p.textSub)
                titleTv.setTextColor(p.textMain)
                subTv.setTextColor(p.textSub)
                subTv.text = "已关闭"
                dotsView.setState(0, p.textSub, (p.textSub and 0x00FFFFFF) or 0x35000000)
            }
        }
    }

    private inner class IconRowBtn(
        ctx: Context,
        icon: OemIcon,
        label: String,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val textView = oemText(ctx, label, 21f, true)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(oemDpInt(ctx, 14), oemDpInt(ctx, 10), oemDpInt(ctx, 14), oemDpInt(ctx, 10))
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
            val iSz = oemDpInt(ctx, 28)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(textView, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 10) })
        }

        fun bind(label: String, active: Boolean, isTeal: Boolean, isCool: Boolean, p: OemGlassPalette) {
            textView.text = label
            val r = oemDp(context, p.buttonRadiusDp)
            if (active) {
                val fg = if (isCool) p.cool else p.accent
                val bg = if (isCool) p.coolSoft else p.accentSoft
                val bd = if (isCool) p.coolBorder else p.accentBorder
                background = oemCardBg(context, bg, bd, r)
                iconView.setColor(fg)
                textView.setTextColor(fg)
            } else {
                background = oemCardBg(context, p.softBg, p.border, r)
                iconView.setColor(if (isCool) p.cool else p.textSub)
                textView.setTextColor(p.textMain)
            }
        }
    }

    private inner class MiniIconChip(
        ctx: Context,
        icon: OemIcon,
        label: String,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val textView = oemText(ctx, label, 18f, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(oemDpInt(ctx, 6), oemDpInt(ctx, 10), oemDpInt(ctx, 6), oemDpInt(ctx, 10))
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
            val iSz = oemDpInt(ctx, 24)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(textView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 6) })
        }

        fun bind(label: String, active: Boolean, isWarm: Boolean, p: OemGlassPalette) {
            textView.text = label
            val r = oemDp(context, p.buttonRadiusDp)
            if (active) {
                val fg = if (isWarm) p.warm else p.accent
                val bg = if (isWarm) p.warmSoft else p.accentSoft
                val bd = if (isWarm) p.warmBorder else p.accentBorder
                background = oemCardBg(context, bg, bd, r)
                iconView.setColor(fg)
                textView.setTextColor(fg)
            } else {
                background = oemCardBg(context, p.softBg, p.border, r)
                iconView.setColor(p.textSub)
                textView.setTextColor(p.textMain)
            }
        }
    }

    private inner class CompactIconTile(
        ctx: Context,
        icon: OemIcon,
        label: String,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val textView = oemText(ctx, label, 18f, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 8), oemDpInt(ctx, 8), oemDpInt(ctx, 8))
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
            val iSz = oemDpInt(ctx, 28)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(textView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 6) })
        }

        fun bind(label: String, active: Boolean, isWarm: Boolean, isCool: Boolean, p: OemGlassPalette) {
            textView.text = label
            val r = oemDp(context, p.buttonRadiusDp)
            if (active) {
                val fg = when { isWarm -> p.warm; isCool -> p.cool; else -> p.accent }
                val bg = when { isWarm -> p.warmSoft; isCool -> p.coolSoft; else -> p.accentSoft }
                val bd = when { isWarm -> p.warmBorder; isCool -> p.coolBorder; else -> p.accentBorder }
                background = oemCardBg(context, bg, bd, r)
                iconView.setColor(fg)
                textView.setTextColor(fg)
            } else {
                background = oemCardBg(context, p.softBg, p.border, r)
                iconView.setColor(p.textSub)
                textView.setTextColor(p.textMain)
            }
        }
    }
}

// ==================================================================
// 2. 快捷应用卡（统一磨砂玻璃 + 图标柔光底框 · 1×2 六宫格 / 1×1 四宫格）
// ==================================================================

class OemQuickAppsCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = false,
) : LinearLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private val headerBadge: OemHeaderBadge
    private val titleView: TextView
    private val subBadge: TextView
    private val gridContainer: LinearLayout

    init {
        orientation = VERTICAL
        isClickable = true
        val padH = oemDpInt(context, if (compact) 16 else 20)
        val padV = oemDpInt(context, if (compact) 14 else 18)
        setPadding(padH, padV, padH, padV)

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBadge = OemHeaderBadge(context, OemIcon.APPS_GRID, sizeDp = if (compact) 30 else 36, iconDp = if (compact) 18 else 22)
        titleView = oemText(context, "快捷应用", if (compact) 21f else 25f, bold = true)
        subBadge = oemText(context, if (compact) "精选 4 项" else "常用直达", if (compact) 17f else 18f, bold = true).apply {
            setPadding(oemDpInt(context, 12), oemDpInt(context, 5), oemDpInt(context, 12), oemDpInt(context, 5))
        }
        header.addView(headerBadge)
        header.addView(titleView, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
        header.addView(subBadge)
        addView(header, LayoutParams(-1, -2))

        gridContainer = LinearLayout(context).apply { orientation = VERTICAL }
        addView(gridContainer, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, if (compact) 12 else 14) })

        applyTheme()
        rebuildApps()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    override fun refreshTheme(force: Boolean) {
        val nowNight = oemIsNight(context)
        val nowVer = OemThemeConfig.version
        if (force || nowNight != night || nowVer != themeVersion) {
            night = nowNight
            themeVersion = nowVer
            applyTheme()
            rebuildApps()
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        headerBadge.applyPalette(p)
        titleView.setTextColor(p.textMain)
        subBadge.setTextColor(p.textSub)
        subBadge.background = oemCardBg(context, p.softBg, p.border, oemDp(context, p.pillRadiusDp.coerceAtMost(14)))
    }

    private fun resolvePackages(limit: Int): List<String> {
        val pm = context.packageManager
        val result = ArrayList<String>(limit)
        runCatching {
            val store = SceneQuickApps.PrefsStore(Prefs(context.applicationContext))
            if (store.isConfigured()) {
                for (pkg in store.load()) {
                    if (pkg.isNotEmpty() && pm.getLaunchIntentForPackage(pkg) != null && pkg !in result) {
                        result.add(pkg)
                    }
                }
            }
        }
        val preferred = listOf(
            "com.autonavi.amapauto",
            "com.autonavi.amapautp.yh",
            "com.tencent.qqmusiccar",
            "com.netease.cloudmusic.iot",
            "com.uestcit.jimu.music",
            "com.ximalaya.ting.android.car",
            "com.ecarx.mycar",
            "com.ecarx.settings",
            "com.android.settings",
        )
        for (pkg in preferred) {
            if (result.size >= limit) break
            if (pkg !in result && pm.getLaunchIntentForPackage(pkg) != null) {
                result.add(pkg)
            }
        }
        if (result.size < limit) {
            runCatching {
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(mainIntent, 0)
                for (ri in resolved) {
                    if (result.size >= limit) break
                    val pkg = ri.activityInfo?.packageName ?: continue
                    if (pkg != context.packageName && pkg !in result) {
                        result.add(pkg)
                    }
                }
            }
        }
        return result.take(limit)
    }

    fun rebuildApps() {
        gridContainer.removeAllViews()
        val p = pal()
        val pm = context.packageManager
        val rows = if (compact) 2 else 3
        val cols = 2
        val pkgs = resolvePackages(rows * cols)
        val gap = oemDpInt(context, if (compact) 10 else 12)

        for (r in 0 until rows) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (c in 0 until cols) {
                val pkg = pkgs.getOrNull(r * cols + c)
                val cell = LinearLayout(context).apply {
                    orientation = if (compact) HORIZONTAL else VERTICAL
                    gravity = if (compact) Gravity.CENTER_VERTICAL else Gravity.CENTER
                    background = oemCardBg(context, p.softBg, p.border, oemDp(context, p.tileRadiusDp))
                    val ph = oemDpInt(context, if (compact) 14 else 10)
                    val pv = oemDpInt(context, if (compact) 10 else 14)
                    setPadding(ph, pv, ph, pv)
                }
                if (pkg != null) {
                    cell.isClickable = true
                    oemAttachTactilePress(cell)
                    val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                    val label = runCatching { appInfo?.let { pm.getApplicationLabel(it).toString() } }
                        .getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }

                    val iconSz = oemDpInt(context, if (compact) 54 else 68)
                    val iconFrame = FrameLayout(context).apply {
                        background = oemPillBg(if (night) 0x26FFFFFF else 0x120F172A, oemDp(context, p.buttonRadiusDp))
                        clipToOutline = true
                        val pad = oemDpInt(context, 6)
                        setPadding(pad, pad, pad, pad)
                        addView(
                            ImageView(context).apply {
                                setImageDrawable(icon)
                                scaleType = ImageView.ScaleType.FIT_CENTER
                            },
                            FrameLayout.LayoutParams(-1, -1),
                        )
                    }
                    cell.addView(iconFrame, LayoutParams(iconSz, iconSz))

                    val tv = oemText(context, label, if (compact) 19f else 18f, bold = true).apply {
                        setTextColor(p.textMain)
                        gravity = if (compact) Gravity.START else Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    if (compact) {
                        cell.addView(tv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 12) })
                    } else {
                        cell.addView(tv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 10) })
                    }
                    cell.setOnClickListener {
                        runCatching {
                            val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            if (launch != null) context.startActivity(launch)
                        }.onFailure { Log.w(TAG, "launch $pkg failed", it) }
                    }
                } else {
                    cell.alpha = 0.35f
                }
                row.addView(cell, LayoutParams(0, -1, 1f).apply { if (c == 0) rightMargin = gap })
            }
            gridContainer.addView(row, LayoutParams(-1, 0, 1f).apply { if (r > 0) topMargin = gap })
        }
    }
}

// ==================================================================
// 3. 时钟天气卡（统一磨砂玻璃 + 彩色矢量天气图 + 指针表盘 · 支持 1×2 与 1×1）
// ==================================================================

class OemClockWeatherCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = false,
) : LinearLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private val pinIcon: OemIconView
    private val cityText: TextView
    private var refreshBtn: FrameLayout? = null
    private var refreshIcon: OemIconView? = null
    private val timeText: TextView
    private val dateText: TextView
    private var calIcon: OemIconView? = null
    private var dialView: OemMiniClockDialView? = null
    private val weatherGraphic: OemWeatherGraphicView
    private val tempText: TextView
    private val skyText: TextView
    private var tipSubText: TextView? = null
    private val ambientIcon: OemIconView
    private val ambientValText: TextView
    private var ambientLabelText: TextView? = null
    private var adviceIcon: OemIconView? = null
    private var adviceLabelText: TextView? = null
    private var adviceValText: TextView? = null

    private var clockBox: LinearLayout? = null
    private var weatherBox: LinearLayout? = null
    private var sensorDivider: View? = null
    private var compactWeatherPill: LinearLayout? = null
    private var compactAmbientBar: LinearLayout? = null

    private var latestSky: String = "多云"

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.CHINA)
    private val dateFmtFull = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)
    private val dateFmtShort = SimpleDateFormat("M月d日 E", Locale.CHINA)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var weatherDesk: WeatherDesk? = null
    private var pendingWeatherStart: Runnable? = null

    private var lastTimeStr: String = ""
    private var lastDateStr: String = ""
    private var lastAmbientStr: String = ""
    private var lastGraphicSky: String = ""
    private var lastGraphicNight: Boolean? = null

    private val clockTicker = object : Runnable {
        override fun run() {
            if (com.cardesk.launcher.core.HomeForeground.isForeground) {
                updateClockAndAmbient()
            }
            mainHandler.postDelayed(this, 5000L)
        }
    }

    init {
        orientation = VERTICAL
        isClickable = true
        val padH = oemDpInt(context, if (compact) 16 else 20)
        val padV = oemDpInt(context, if (compact) 14 else 18)
        setPadding(padH, padV, padH, padV)

        // 顶栏：定位图标 + 城市 + (1x2 刷新按钮 / 1x1 短日期)
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pinIcon = OemIconView(context, OemIcon.PIN)
        val pSz = oemDpInt(context, if (compact) 22 else 24)
        header.addView(pinIcon, LayoutParams(pSz, pSz))

        cityText = oemText(context, "时钟天气", if (compact) 19f else 22f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(cityText, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 8) })

        if (compact) {
            dateText = oemText(context, "--", 18f, bold = false).apply { gravity = Gravity.END }
            header.addView(dateText)
        } else {
            dateText = oemText(context, "--", 20f, bold = false)
            refreshIcon = OemIconView(context, OemIcon.REFRESH)
            val rSz = oemDpInt(context, 52)
            val riSz = oemDpInt(context, 24)
            refreshBtn = FrameLayout(context).apply {
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { refreshWeather() }
                addView(refreshIcon, FrameLayout.LayoutParams(riSz, riSz, Gravity.CENTER))
            }
            header.addView(refreshBtn, LayoutParams(rSz, rSz))
        }
        addView(header, LayoutParams(-1, -2))

        if (compact) {
            // 1×1 中部：左大号时钟 + 右彩色天气胶囊
            val midRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            timeText = oemText(context, "--:--", 64f, bold = true, tabularNums = true)
            midRow.addView(timeText, LayoutParams(0, -2, 1f))

            weatherGraphic = OemWeatherGraphicView(context)
            tempText = oemText(context, "--°", 34f, bold = true, tabularNums = true)
            skyText = oemText(context, "获取中", 18f, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val wCol = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(tempText)
                addView(skyText, LayoutParams(-2, -2).apply { topMargin = oemDpInt(context, 2) })
            }
            compactWeatherPill = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(oemDpInt(context, 14), oemDpInt(context, 10), oemDpInt(context, 16), oemDpInt(context, 10))
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { refreshWeather() }
                addView(weatherGraphic, LayoutParams(oemDpInt(context, 56), oemDpInt(context, 56)))
                addView(wCol, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 10) })
            }
            midRow.addView(compactWeatherPill, LayoutParams(-2, -2))
            addView(midRow, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 6) })

            // 1×1 底栏：有效车外温优先，无真实车温时自动显示今日日出/日落（零「--°C」废格）
            ambientIcon = OemIconView(context, OemIcon.SUN_MOON)
            ambientLabelText = oemText(context, "今日日出/日落", 18f, bold = false)
            ambientValText = oemText(context, "--", 20f, bold = true, tabularNums = true).apply { gravity = Gravity.END }
            compactAmbientBar = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(oemDpInt(context, 14), oemDpInt(context, 10), oemDpInt(context, 14), oemDpInt(context, 10))
                addView(ambientIcon, LayoutParams(oemDpInt(context, 22), oemDpInt(context, 22)))
                addView(ambientLabelText, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 8) })
                addView(ambientValText)
            }
            addView(compactAmbientBar, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })
        } else {
            // 1×2 上半区：大时钟 + 日期 + 简约指针表盘
            timeText = oemText(context, "--:--", 72f, bold = true, tabularNums = true)
            calIcon = OemIconView(context, OemIcon.CALENDAR)
            val dateRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(calIcon, LayoutParams(oemDpInt(context, 20), oemDpInt(context, 20)))
                addView(dateText, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 8) })
            }
            val leftClock = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(timeText)
                addView(dateRow, LayoutParams(-2, -2).apply { topMargin = oemDpInt(context, 10) })
            }
            dialView = OemMiniClockDialView(context)
            clockBox = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(oemDpInt(context, 22), oemDpInt(context, 20), oemDpInt(context, 22), oemDpInt(context, 20))
                addView(leftClock, LayoutParams(0, -2, 1f))
                addView(dialView, LayoutParams(oemDpInt(context, 92), oemDpInt(context, 92)))
            }
            addView(clockBox, LayoutParams(-1, 0, 0.92f).apply { topMargin = oemDpInt(context, 14) })

            // 1×2 下半区：大号彩色天气图 + 温度 + 车外实测(或日出日落)/出行建议
            tempText = oemText(context, "--°", 64f, bold = true, tabularNums = true)
            skyText = oemText(context, "正在获取天气...", 22f, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            tipSubText = oemText(context, "点击右上角刷新天气", 18f, bold = false)
            val wTextCol = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(tempText)
                addView(skyText, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 4) })
                addView(tipSubText, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 4) })
            }
            weatherGraphic = OemWeatherGraphicView(context)
            val wTopRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(wTextCol, LayoutParams(0, -2, 1f))
                addView(weatherGraphic, LayoutParams(oemDpInt(context, 120), oemDpInt(context, 120)))
            }

            sensorDivider = View(context)
            ambientIcon = OemIconView(context, OemIcon.SUN_MOON)
            ambientLabelText = oemText(context, "日出/日落", 18f, false)
            ambientValText = oemText(context, "--", 21f, true, tabularNums = true)
            val ambCell = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(ambientIcon, LayoutParams(oemDpInt(context, 24), oemDpInt(context, 24)))
                val col = LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(ambientLabelText)
                    addView(ambientValText)
                }
                addView(col, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 8) })
            }

            adviceIcon = OemIconView(context, OemIcon.DROPLET)
            adviceLabelText = oemText(context, "出行建议", 18f, false)
            adviceValText = oemText(context, "适宜出行", 21f, true)
            val advCell = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(adviceIcon, LayoutParams(oemDpInt(context, 24), oemDpInt(context, 24)))
                val col = LinearLayout(context).apply {
                    orientation = VERTICAL
                    addView(adviceLabelText)
                    addView(adviceValText)
                }
                addView(col, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 8) })
            }

            val bottomStrip = LinearLayout(context).apply {
                orientation = HORIZONTAL
                addView(ambCell, LayoutParams(0, -2, 1f))
                addView(advCell, LayoutParams(0, -2, 1f))
            }

            weatherBox = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(oemDpInt(context, 22), oemDpInt(context, 18), oemDpInt(context, 22), oemDpInt(context, 18))
                addView(wTopRow, LayoutParams(-1, 0, 1f))
                addView(sensorDivider, LayoutParams(-1, oemDpInt(context, 1)).apply {
                    topMargin = oemDpInt(context, 12)
                    bottomMargin = oemDpInt(context, 12)
                })
                addView(bottomStrip, LayoutParams(-1, -2))
            }
            addView(weatherBox, LayoutParams(-1, 0, 1.08f).apply { topMargin = oemDpInt(context, 14) })
        }

        applyTheme()
        loadCachedWeather()
        updateClockAndAmbient()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mainHandler.removeCallbacks(clockTicker)
        mainHandler.post(clockTicker)
        // 先立即渲染本地缓存天气，延后 3.5s 再联网/定位拉取，避免冷启动抢占首帧资源
        pendingWeatherStart?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingWeatherStart = null
            if (isAttachedToWindow) refreshWeather()
        }
        pendingWeatherStart = r
        mainHandler.postDelayed(r, 3500L)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(clockTicker)
        pendingWeatherStart?.let { mainHandler.removeCallbacks(it) }
        pendingWeatherStart = null
        runCatching { weatherDesk?.stop() }
        weatherDesk = null
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    override fun refreshTheme(force: Boolean) {
        val nowNight = oemIsNight(context)
        val nowVer = OemThemeConfig.version
        if (force || nowNight != night || nowVer != themeVersion) {
            night = nowNight
            themeVersion = nowVer
            applyTheme()
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        val tileR = oemDp(context, p.tileRadiusDp)
        val btnR = oemDp(context, p.buttonRadiusDp)
        pinIcon.setColor(p.accent)
        cityText.setTextColor(p.textMain)
        refreshBtn?.background = oemCardBg(context, p.softBg, p.border, btnR)
        refreshIcon?.setColor(p.accent)
        timeText.setTextColor(p.textMain)
        dateText.setTextColor(p.textSub)
        calIcon?.setColor(p.accent)
        dialView?.applyPalette(p)
        tempText.setTextColor(p.textMain)
        skyText.setTextColor(p.textMain)
        tipSubText?.setTextColor(p.textSub)
        ambientIcon.setColor(p.accent)
        ambientLabelText?.setTextColor(p.textSub)
        ambientValText.setTextColor(p.textMain)
        adviceIcon?.setColor(p.cool)
        adviceLabelText?.setTextColor(p.textSub)
        adviceValText?.setTextColor(p.textMain)
        clockBox?.background = oemCardBg(context, p.softBg, p.border, tileR)
        weatherBox?.background = oemCardBg(context, p.softBg, p.border, tileR)
        sensorDivider?.setBackgroundColor(p.divider)
        compactWeatherPill?.background = oemCardBg(context, p.softBg, p.border, tileR)
        compactAmbientBar?.background = oemCardBg(context, p.softBg, p.border, btnR)
    }

    private fun loadCachedWeather() {
        runCatching {
            val sp = context.applicationContext.getSharedPreferences(WEATHER_PREFS_NAME, Context.MODE_PRIVATE)
            val city = sp.getString(WEATHER_KEY_CITY, "").orEmpty()
            val district = sp.getString(WEATHER_KEY_DISTRICT, "").orEmpty()
            val sky = sp.getString(WEATHER_KEY_SKY, "").orEmpty()
            val temp = if (sp.contains(WEATHER_KEY_TEMP)) sp.getInt(WEATHER_KEY_TEMP, Int.MIN_VALUE) else Int.MIN_VALUE
            applyWeather(city, district, sky, if (temp == Int.MIN_VALUE) null else temp)
        }
    }

    private fun refreshWeather() {
        runCatching {
            if (weatherDesk == null) {
                weatherDesk = WeatherDesk(
                    context.applicationContext,
                    object : WeatherDesk.Listener {
                        override fun onWeather(city: String, district: String, sky: String, temp: Int?) {
                            post { applyWeather(city, district, sky, temp) }
                        }
                    },
                ).also { it.start() }
            } else {
                weatherDesk?.requestFresh()
            }
        }.onFailure { Log.w(TAG, "refreshWeather failed", it) }
    }

    private fun applyWeather(city: String, district: String, sky: String, temp: Int?) {
        val loc = listOf(city, district).filter { it.isNotBlank() }.joinToString(" · ")
        if (loc.isNotBlank()) cityText.text = loc
        if (temp != null) tempText.text = "${temp}°"
        if (sky.isNotBlank()) {
            latestSky = sky
            skyText.text = sky
            val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            weatherGraphic.setWeather(sky, h < 6 || h >= 19)
            adviceValText?.text = when {
                sky.contains("雨") -> "雨天慢行"
                sky.contains("雪") -> "注意防滑"
                sky.contains("晴") -> "适宜洗车"
                else -> "适宜出行"
            }
            tipSubText?.text = when {
                sky.contains("雨") -> "路面湿滑 · 注意车距"
                sky.contains("晴") -> "能见度佳 · 适合自驾"
                else -> "实时定位天气同步"
            }
        }
    }

    private fun updateClockAndAmbient() {
        val now = Date()
        val tStr = timeFmt.format(now)
        if (tStr != lastTimeStr) {
            lastTimeStr = tStr
            timeText.text = tStr
            dialView?.invalidate()
        }
        val dStr = if (compact) dateFmtShort.format(now) else dateFmtFull.format(now)
        if (dStr != lastDateStr) {
            lastDateStr = dStr
            dateText.text = dStr
        }
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val nightIcon = h < 6 || h >= 19
        if (latestSky != lastGraphicSky || nightIcon != lastGraphicNight) {
            lastGraphicSky = latestSky
            lastGraphicNight = nightIcon
            weatherGraphic.setWeather(latestSky, nightIcon)
        }

        val ambient = runCatching { VehicleSignalSampler.snapshot()?.ambientTemp }.getOrNull()
        val hasValidAmbient = ambient != null && !ambient.isNaN() && ambient > -60f && ambient < 85f
        val (iconKind, lbl, valStr) = if (hasValidAmbient) {
            Triple(
                OemIcon.THERMOMETER,
                if (compact) "车外实测温度" else "车外实测",
                String.format(Locale.US, "%.1f°C", ambient),
            )
        } else {
            val sun = runCatching {
                com.cardesk.launcher.core.SolarTimes.todayWindow(context, Prefs(context.applicationContext)).formattedRange()
            }.getOrDefault("06:30 - 18:30")
            Triple(
                OemIcon.SUN_MOON,
                if (compact) "今日日出 / 日落" else "日出 / 日落",
                sun,
            )
        }
        val stateKey = "$iconKind:$lbl:$valStr"
        if (stateKey != lastAmbientStr) {
            lastAmbientStr = stateKey
            ambientIcon.setIcon(iconKind)
            ambientLabelText?.text = lbl
            ambientValText.text = valStr
        }
    }
}

// ==================================================================
// 4. 高德画中画卡片（保持原有逻辑不变）
// ==================================================================

class OemAmapPipCard(
    context: Context,
    private val amapPkg: String,
    initialNight: Boolean,
    initialSpanX: Int = 2,
) : FrameLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private var currentSpanX: Int = if (initialSpanX == 1) 1 else 2
    private val titlePill: TextView
    private val sizeToggleBtn: TextView
    private val toolbar: LinearLayout
    private val refreshPill: TextView
    private val fullPill: TextView

    /** 切换 1×2 ↔ 2×2 尺寸的回调（由 OemCardEnhancer 更新 CellLayout 跨度并持久化）。 */
    var onToggleSpan: ((wantSpanX: Int) -> Unit)? = null

    val pipSurface = PipSurface(context, OemGlassPalette.of(initialNight).toCorePalette()).apply {
        role = PipSurface.ROLE_MAIN
        cornerRadius = oemDp(context, OemGlassPalette.of(initialNight).cardRadiusDp)
        skipOffscreenShift = true
        setContentVisible(false)
        disableHeaderOverlay()
        onOpenFullscreen = { pkg ->
            if (!moveHostToMainDisplayForFullscreen()) {
                val launch = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launch != null) {
                    notifyUserOpenedFullscreen()
                    context.startActivity(launch)
                }
            }
        }
    }

    /** 解绑回调（供 OemCardEnhancer 清理 activePipRef 引用）。 */
    var onDetachedCallback: ((PipSurface) -> Unit)? = null

    init {
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val r = oemDp(context, OemGlassPalette.of(night).cardRadiusDp)
                outline.setRoundRect(0, 0, view.width, view.height, r)
            }
        }

        addView(
            pipSurface,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(oemDpInt(context, 12), oemDpInt(context, 6), oemDpInt(context, 10), oemDpInt(context, 6))
        }
        titlePill = oemText(context, "高德画中画", 18f, bold = true).apply {
            setPadding(oemDpInt(context, 4), 0, oemDpInt(context, 10), 0)
        }
        toolbar.addView(titlePill)
        refreshPill = makePill("刷新") {
            Logx.i(LogTags.HOME, "独立画中画卡片点击刷新", "pkg" to amapPkg)
            pipSurface.manualRefresh(amapPkg, "高德地图")
        }
        toolbar.addView(refreshPill)
        sizeToggleBtn = makePill(if (currentSpanX == 2) "1×2" else "2×2") {
            val next = if (currentSpanX == 2) 1 else 2
            updateSpanLabel(next)
            onToggleSpan?.invoke(next)
        }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = oemDpInt(context, 8)
        }
        toolbar.addView(sizeToggleBtn)
        fullPill = makePill("全屏") {
            runCatching {
                if (pipSurface.moveHostToMainDisplayForFullscreen()) return@runCatching
                val launch = context.packageManager.getLaunchIntentForPackage(amapPkg)?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launch != null) {
                    pipSurface.notifyUserOpenedFullscreen()
                    context.startActivity(launch)
                }
            }
        }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = oemDpInt(context, 8)
        }
        toolbar.addView(fullPill)
        addView(
            toolbar,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                topMargin = oemDpInt(context, 12)
                rightMargin = oemDpInt(context, 12)
            },
        )
        applyTheme()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    override fun refreshTheme(force: Boolean) {
        val nowNight = oemIsNight(context)
        val nowVer = OemThemeConfig.version
        if (force || nowNight != night || nowVer != themeVersion) {
            night = nowNight
            themeVersion = nowVer
            applyTheme()
        }
    }

    private fun applyTheme() {
        val p = OemGlassPalette.of(night)
        val cardR = oemDp(context, p.cardRadiusDp)
        val pillR = oemDp(context, if (p.isMuse) 999 else 8)
        pipSurface.cornerRadius = cardR
        background = oemPillBg(p.canvasBg, cardR)
        invalidateOutline()
        toolbar.background = oemCardBg(context, p.elevatedBg, p.border, oemDp(context, if (p.isMuse) 18 else 10))
        titlePill.setTextColor(p.textMain)
        refreshPill.setTextColor(p.textMain)
        refreshPill.background = oemCardBg(context, p.softBg, p.border, pillR)
        sizeToggleBtn.setTextColor(p.textMain)
        sizeToggleBtn.background = oemCardBg(context, p.softBg, p.border, pillR)
        fullPill.setTextColor(Color.WHITE)
        fullPill.background = oemPillBg(p.accent, pillR)
    }

    private fun makePill(label: String, onClick: () -> Unit): TextView = oemText(context, label, 18f, bold = true).apply {
        gravity = Gravity.CENTER
        minHeight = oemDpInt(context, 46)
        setPadding(oemDpInt(context, 16), oemDpInt(context, 6), oemDpInt(context, 16), oemDpInt(context, 6))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        oemAttachTactilePress(this)
        setOnClickListener { onClick() }
    }

    fun updateSpanLabel(spanX: Int) {
        currentSpanX = if (spanX == 1) 1 else 2
        sizeToggleBtn.text = if (currentSpanX == 2) "1×2" else "2×2"
    }

    override fun onDetachedFromWindow() {
        runCatching { pipSurface.release("oem_library_pip_detach") }
        onDetachedCallback?.invoke(pipSurface)
        super.onDetachedFromWindow()
    }

    fun setEditModeHidden(hidden: Boolean) {
        if (hidden) {
            pipSurface.visibility = View.INVISIBLE
            pipSurface.setContentVisible(false)
        } else {
            pipSurface.visibility = View.VISIBLE
            post { pipSurface.notifyLocationChanged() }
        }
    }
}
