package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.AltitudeDesk
import com.cardesk.launcher.core.CarModels
import com.cardesk.launcher.core.DoorAlert
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.car3d.Car3dAssets
import com.cardesk.launcher.core.car3d.Car3dPainter
import com.cardesk.launcher.core.car3d.Car3dSettings
import com.cardesk.launcher.core.car3d.CarPose
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.oem.OemDayNightController
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleInfo
import java.util.Locale

// ============================================================================
// 1. 独立 2×2 桌面卡片：车辆状态（Tesla / Muse-Flow 统一无界数字孪生骨架）
// ============================================================================

class OemVehicleStateWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val onOpenVehicleDetail: () -> Unit,
) : LinearLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val gearViews: List<Pair<String, TextView>>
    private val modeDot: View
    private val modeLabel: TextView
    private val doorSummaryPill: TextView

    private val tireFl: FloatingTpmsView
    private val tireRl: FloatingTpmsView
    private val tireFr: FloatingTpmsView
    private val tireRr: FloatingTpmsView
    private val carView: RealTopDownCarView

    private val healthStrip: LinearLayout
    private val healthDot: View
    private val healthText: TextView
    private val detailHintText: TextView

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { render(info) }
    }

    init {
        orientation = VERTICAL
        setPadding(oemDpInt(context, 24), oemDpInt(context, 18), oemDpInt(context, 24), oemDpInt(context, 18))

        // 1. 顶栏：极简 P R N D 档位条 + 驾驶模式 + 单一门盖状态摘要（零「车外 --°C」伪字段）
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val gearRail = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        gearViews = listOf("P", "R", "N", "D").mapIndexed { idx, g ->
            val tv = oemText(context, g, 32f, bold = true).apply {
                gravity = Gravity.CENTER
                minWidth = oemDpInt(context, 38)
            }
            gearRail.addView(
                tv,
                LayoutParams(-2, -2).apply {
                    if (idx > 0) leftMargin = oemDpInt(context, 14)
                },
            )
            g to tv
        }
        header.addView(gearRail, LayoutParams(-2, -2))

        modeDot = View(context)
        modeLabel = oemText(context, "", 23f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(
            modeDot,
            LayoutParams(oemDpInt(context, 6), oemDpInt(context, 6)).apply {
                leftMargin = oemDpInt(context, 16)
                rightMargin = oemDpInt(context, 12)
            },
        )
        header.addView(modeLabel, LayoutParams(-2, -2))

        // 弹性占位
        header.addView(View(context), LayoutParams(0, 1, 1f))

        doorSummaryPill = oemText(context, "四门两盖已关", 22f, bold = true).apply {
            setPadding(oemDpInt(context, 18), oemDpInt(context, 8), oemDpInt(context, 18), oemDpInt(context, 8))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(doorSummaryPill, LayoutParams(-2, -2))
        addView(header, LayoutParams(-1, -2))

        // 2. 中央无界车模舞台：左双无框胎压（带指向刻度线）+ 居中 80% 比例纯净深灰 03 + 右双无框胎压
        val stage = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        tireFl = FloatingTpmsView(context, "左前", alignEnd = true)
        tireRl = FloatingTpmsView(context, "左后", alignEnd = true)
        leftCol.addView(View(context), LayoutParams(1, 0, 0.42f))
        leftCol.addView(tireFl, LayoutParams(-2, -2))
        leftCol.addView(View(context), LayoutParams(1, 0, 0.90f))
        leftCol.addView(tireRl, LayoutParams(-2, -2))
        leftCol.addView(View(context), LayoutParams(1, 0, 0.48f))

        carView = RealTopDownCarView(context).apply {
            isClickable = true
            isFocusable = true
            oemAttachTactilePress(this)
            setOnClickListener { onOpenVehicleDetail() }
        }

        val rightCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
        }
        tireFr = FloatingTpmsView(context, "右前", alignEnd = false)
        tireRr = FloatingTpmsView(context, "右后", alignEnd = false)
        rightCol.addView(View(context), LayoutParams(1, 0, 0.42f))
        rightCol.addView(tireFr, LayoutParams(-2, -2))
        rightCol.addView(View(context), LayoutParams(1, 0, 0.90f))
        rightCol.addView(tireRr, LayoutParams(-2, -2))
        rightCol.addView(View(context), LayoutParams(1, 0, 0.48f))

        stage.addView(
            leftCol,
            LayoutParams(0, -1, 0.85f).apply {
                rightMargin = oemDpInt(context, 8)
            },
        )
        stage.addView(
            carView,
            LayoutParams(0, -1, 1.55f).apply {
                leftMargin = oemDpInt(context, 4)
                rightMargin = oemDpInt(context, 4)
            },
        )
        stage.addView(
            rightCol,
            LayoutParams(0, -1, 0.85f).apply {
                leftMargin = oemDpInt(context, 8)
            },
        )
        addView(
            stage,
            LayoutParams(-1, 0, 1f).apply {
                topMargin = oemDpInt(context, 8)
                bottomMargin = oemDpInt(context, 6)
            },
        )

        // 3. 底部单行静默健康摘要 + 轻量化「完整车况 ›」入口
        healthStrip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(oemDpInt(context, 22), oemDpInt(context, 14), oemDpInt(context, 22), oemDpInt(context, 14))
            oemAttachTactilePress(this)
            setOnClickListener { onOpenVehicleDetail() }
        }
        healthDot = View(context)
        healthText = oemText(context, "全车系统正常", 22f, bold = false, tabularNums = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        detailHintText = oemText(context, "监测与快捷 ›", 21f, bold = true).apply {
            maxLines = 1
        }
        healthStrip.addView(healthDot, LayoutParams(oemDpInt(context, 10), oemDpInt(context, 10)))
        healthStrip.addView(healthText, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 12) })
        healthStrip.addView(detailHintText, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 14) })
        addView(
            healthStrip,
            LayoutParams(-1, oemDpInt(context, 64)).apply {
                topMargin = oemDpInt(context, 4)
            },
        )

        applyTheme()
        render(latestInfo)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OemThemeConfig.ensureLoaded(context)
        OemCardEnhancer.addVehicleInfoListener(infoListener)
        refreshTheme(force = true)
        carView.refreshModel()
        latestInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
        render(latestInfo)
    }

    override fun onDetachedFromWindow() {
        OemCardEnhancer.removeVehicleInfoListener(infoListener)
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
            render(latestInfo)
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        modeDot.background = oemPillBg(p.textMuted, oemDp(context, 999))
        modeLabel.setTextColor(p.textSub)
        val tpmsSp = resolveTpmsValueSp()
        tireFl.applyTheme(p, tpmsSp)
        tireFr.applyTheme(p, tpmsSp)
        tireRl.applyTheme(p, tpmsSp)
        tireRr.applyTheme(p, tpmsSp)
        carView.applyTheme(p)
        detailHintText.setTextColor(p.textSub)
    }

    private fun resolveTpmsValueSp(): Float = 38f

    private fun render(info: VehicleInfo) {
        val p = pal()

        // 档位条（PRND）
        val activeGear = info.gear.uppercase(Locale.ROOT).take(1).ifBlank { "P" }
        for ((g, tv) in gearViews) {
            val selected = g == activeGear
            tv.setTextColor(if (selected) p.textMain else p.textMuted)
            tv.alpha = if (selected) 1f else 0.48f
            tv.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

        // 驾驶模式
        val driveLabel = info.driveModeLabel?.takeIf { it.isNotBlank() }
        if (driveLabel != null) {
            modeDot.visibility = View.VISIBLE
            modeLabel.visibility = View.VISIBLE
            modeLabel.text = if (driveLabel.endsWith("模式")) driveLabel else "${driveLabel}模式"
        } else {
            modeDot.visibility = View.GONE
            modeLabel.visibility = View.GONE
        }

        // 门盖状态（全关时彻底隐藏，仅任意门/盖未关时红色胶囊高亮）
        val openDoors = DoorAlert.openItems(info.doorsClosed, info.hoodClosed, info.trunkClosed)
        if (openDoors.isEmpty()) {
            doorSummaryPill.visibility = View.GONE
        } else {
            doorSummaryPill.visibility = View.VISIBLE
            doorSummaryPill.text = "${openDoors.joinToString(" · ") { it.label }}未关"
            doorSummaryPill.setTextColor(p.danger)
            doorSummaryPill.background = oemCardBg(
                context,
                p.dangerSoft,
                p.dangerBorder,
                oemDp(context, if (p.isMuse) 999 else 8),
            )
        }

        // 四轮悬浮胎压
        val tpmsSp = resolveTpmsValueSp()
        val tires = info.tires
        tireFl.bind(tires.getOrNull(0) ?: Float.NaN, p, tpmsSp)
        tireFr.bind(tires.getOrNull(1) ?: Float.NaN, p, tpmsSp)
        tireRl.bind(tires.getOrNull(2) ?: Float.NaN, p, tpmsSp)
        tireRr.bind(tires.getOrNull(3) ?: Float.NaN, p, tpmsSp)

        // 中央数字孪生（无拉花纯深灰 03 + 六门盖实时高光）
        carView.updateBodyState(info.doorsClosed, info.windowsOpen, info.hoodClosed, info.trunkClosed)

        // 单行静默健康条（聚合油液/制动/冷却/低油/电瓶/车窗）
        val alerts = ArrayList<String>(4)
        var severe = false
        if (info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_LOW2) {
            alerts.add("机油严重偏低"); severe = true
        } else if (info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_LOW1 || info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_HIGH) {
            alerts.add("机油${AdaptapiSensors.oilLevelLabel(info.oilLevelEvent)}")
        }
        if (info.brakeFluidEvent == AdaptapiSensors.BRAKE_FLUID_LOW) {
            alerts.add("制动液偏低"); severe = true
        }
        if (info.coolantWarnEvent == AdaptapiSensors.WARN_ACTIVE) {
            alerts.add("冷却液报警"); severe = true
        }
        if (info.fuelLowWarnEvent == AdaptapiSensors.WARN_ACTIVE) {
            alerts.add("燃油余量低")
        }
        val battV = info.batteryVoltage?.takeIf { it > 0f }
        val battLow = info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW || (battV != null && battV < 11.8f)
        if (battLow) {
            alerts.add(if (battV != null) String.format(Locale.US, "蓄电池偏低 %.1fV", battV) else "蓄电池电量偏低")
        }

        val openWinCount = info.windowsOpen?.count { it } ?: 0
        if (alerts.isNotEmpty()) {
            val accentCol = if (severe) p.danger else p.warm
            val bgCol = if (severe) p.dangerSoft else p.warmSoft
            val borderCol = if (severe) p.dangerBorder else p.warmBorder
            healthDot.background = oemPillBg(accentCol, oemDp(context, 999))
            healthText.text = alerts.joinToString(" · ")
            healthText.setTextColor(accentCol)
            healthText.typeface = Typeface.DEFAULT_BOLD
            healthStrip.background = oemCardBg(context, bgCol, borderCol, oemDp(context, p.tileRadiusDp))
        } else {
            val parts = ArrayList<String>(2)
            parts.add("油液正常")
            if (openWinCount > 0) {
                parts.add("${openWinCount} 扇车窗未关")
            } else if (info.windowsAllClosed == true) {
                parts.add("车窗已闭")
            } else {
                parts.add("系统状态正常")
            }
            val dotColor = if (openWinCount > 0) p.warm else p.ok
            healthDot.background = oemPillBg(dotColor, oemDp(context, 999))
            healthText.text = parts.joinToString(" · ")
            healthText.setTextColor(if (openWinCount > 0) p.warm else p.textSub)
            healthText.typeface = if (openWinCount > 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            healthStrip.background = if (p.isMuse) {
                oemSurfaceBg(context, p, radiusDp = 999, fillOverride = p.softBg, strokeOverride = p.border, specular = true)
            } else {
                oemCardBg(context, p.softBg, 0, oemDp(context, 10))
            }
            detailHintText.setTextColor(p.textSub)
        }
    }

    /** 无框胎压读数：常态彻底去方框（纯等宽数字 + 极细指向刻度线）；异常态才亮紧凑告警胶囊。 */
    private inner class FloatingTpmsView(
        ctx: Context,
        private val posLabel: String,
        private val alignEnd: Boolean,
    ) : LinearLayout(ctx) {
        private val contentBox = LinearLayout(ctx).apply {
            orientation = VERTICAL
            gravity = if (alignEnd) Gravity.END else Gravity.START
        }
        private val posView = oemText(ctx, posLabel, 20f, bold = false)
        private val valRow = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM or if (alignEnd) Gravity.END else Gravity.START
        }
        private val valView = oemText(ctx, "--", 38f, bold = true, tabularNums = true).apply {
            includeFontPadding = false
        }
        private val unitView = oemText(ctx, "kPa", 18f, bold = false)
        private val pointerLine = View(ctx)
        private var lastAbnormal: Boolean? = null
        private var lastPalette: OemGlassPalette? = null

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val ph = oemDpInt(ctx, 14)
            val pv = oemDpInt(ctx, 10)
            contentBox.setPadding(ph, pv, ph, pv)
            contentBox.addView(posView, LayoutParams(-2, -2))
            valRow.addView(valView, LayoutParams(-2, -2))
            valRow.addView(
                unitView,
                LayoutParams(-2, -2).apply {
                    leftMargin = oemDpInt(ctx, 6)
                    bottomMargin = oemDpInt(ctx, 4)
                },
            )
            contentBox.addView(valRow, LayoutParams(-2, -2).apply { topMargin = oemDpInt(ctx, 3) })

            val lineW = oemDpInt(ctx, 36)
            val lineH = oemDpInt(ctx, 1).coerceAtLeast(1)
            val lineGap = oemDpInt(ctx, 10)
            if (alignEnd) {
                addView(contentBox, LayoutParams(-2, -2))
                addView(pointerLine, LayoutParams(lineW, lineH).apply { leftMargin = lineGap })
            } else {
                addView(pointerLine, LayoutParams(lineW, lineH).apply { rightMargin = lineGap })
                addView(contentBox, LayoutParams(-2, -2))
            }
        }

        fun applyTheme(p: OemGlassPalette, valueSp: Float) {
            lastPalette = null
            valView.setTextSize(TypedValue.COMPLEX_UNIT_PX, oemSp(context, valueSp))
            posView.setTextColor(p.textMuted)
            unitView.setTextColor(p.textMuted)
            pointerLine.setBackgroundColor(p.border)
        }

        fun bind(kpa: Float, p: OemGlassPalette, valueSp: Float) {
            valView.setTextSize(TypedValue.COMPLEX_UNIT_PX, oemSp(context, valueSp))
            val valid = !kpa.isNaN() && kpa > 0f
            val low = valid && kpa < 200f
            val high = valid && kpa > 290f
            val abnormal = low || high
            valView.text = if (valid) kpa.toInt().toString() else "--"
            posView.text = when {
                low -> "$posLabel · 偏低"
                high -> "$posLabel · 偏高"
                else -> posLabel
            }
            valView.setTextColor(
                when {
                    low -> p.danger
                    high -> p.warm
                    valid -> p.textMain
                    else -> p.textMuted
                },
            )
            posView.setTextColor(if (abnormal) (if (low) p.danger else p.warm) else p.textMuted)
            unitView.setTextColor(if (abnormal) (if (low) p.danger else p.warm) else p.textMuted)
            pointerLine.setBackgroundColor(
                when {
                    low -> p.danger
                    high -> p.warm
                    else -> p.border
                },
            )

            if (lastAbnormal != abnormal || lastPalette !== p) {
                lastAbnormal = abnormal
                lastPalette = p
                contentBox.background = when {
                    low -> oemCardBg(context, p.dangerSoft, p.dangerBorder, oemDp(context, p.tileRadiusDp))
                    high -> oemCardBg(context, p.warmSoft, p.warmBorder, oemDp(context, p.tileRadiusDp))
                    else -> null // 常态彻底无边框无方框，零视觉框噪
                }
            }
        }
    }

    /** 居中无拉花纯深灰 03 数字孪生视图（内置本地资产 + 6 门盖实时高亮光效）。 */
    private inner class RealTopDownCarView(ctx: Context) : View(ctx) {
        private var p: OemGlassPalette = OemGlassPalette.NIGHT
        private var doorsClosed: List<Boolean?>? = null
        private var windowsOpen: BooleanArray? = null
        private var hoodClosed: Boolean? = null
        private var trunkClosed: Boolean? = null
        private val car3d = Car3dPainter.Scene(this)
        private val dstRect = RectF()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()
        private val path = Path()

        init { syncCar3dPose() }
        fun applyTheme(pal: OemGlassPalette) { p = pal; invalidate() }
        fun refreshModel() { syncCar3dPose(); invalidate() }

        fun updateBodyState(doors: List<Boolean?>?, windows: BooleanArray?, hood: Boolean?, trunk: Boolean?) {
            val sameDoors = doorsClosed == doors
            val sameWin = (windowsOpen == null && windows == null) ||
                (windowsOpen != null && windows != null && windowsOpen.contentEquals(windows))
            if (sameDoors && sameWin && hoodClosed == hood && trunkClosed == trunk) return
            doorsClosed = doors; windowsOpen = windows; hoodClosed = hood; trunkClosed = trunk
            syncCar3dPose(); invalidate()
        }

        private fun syncCar3dPose() {
            runCatching {
                val prefs = Prefs(context.applicationContext)
                Car3dSettings.load(context.applicationContext, prefs)
                val dir = CarModels.assetDir(prefs.carModel)
                val pose = CarPose.of(doorsClosed, windowsOpen, hoodClosed, trunkClosed)
                car3d.setPose(context, dir, pose, rich = true, view = Car3dAssets.VIEW_TOP)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (width <= 0 || height <= 0) return
            // 车模等比缩至 ~80% 高度，上下留足呼吸空间
            dstRect.set(width * 0.06f, height * 0.10f, width * 0.94f, height * 0.90f)
            if (car3d.paint(canvas, context, Car3dAssets.VIEW_TOP, dstRect, fit = true)) return

            // 极简矢量兜底（仅当资产加载异常时触发）
            val aspect = 220f / 340f
            val drawH = minOf(height * 0.92f, width * 0.84f / aspect)
            val drawW = drawH * aspect
            val ox = (width - drawW) * 0.5f
            val oy = (height - drawH) * 0.5f
            val sx = drawW / 220f
            val sy = drawH / 340f
            fun x(v: Float) = ox + v * sx
            fun y(v: Float) = oy + v * sy

            path.reset()
            path.moveTo(x(62f), y(38f))
            path.cubicTo(x(62f), y(18f), x(158f), y(18f), x(158f), y(38f))
            path.lineTo(x(168f), y(95f)); path.lineTo(x(168f), y(265f))
            path.cubicTo(x(168f), y(304f), x(152f), y(320f), x(110f), y(320f))
            path.cubicTo(x(68f), y(320f), x(52f), y(304f), x(52f), y(265f))
            path.lineTo(x(52f), y(95f)); path.close()
            fillPaint.color = p.carBody; canvas.drawPath(path, fillPaint)
            strokePaint.color = p.carStroke; strokePaint.strokeWidth = 2.2f * sx; canvas.drawPath(path, strokePaint)
            fillPaint.color = p.carGlass; fillPaint.alpha = 200
            rect.set(x(72f), y(138f), x(148f), y(222f)); canvas.drawRoundRect(rect, 12f * sx, 12f * sx, fillPaint)
            fillPaint.alpha = 255
        }
    }
}

// ============================================================================
// 2. 独立 1×1 / 1×2 桌面卡片：续航与能耗（无嵌套框 · 巨幅等宽读数 · 细腻分割线）
// ============================================================================

class OemRangeEnergyWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = true,
    private val onOpenDetail: () -> Unit,
) : LinearLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val rangeTitle: TextView
    private val maintCaption: TextView
    private val rangeNum: TextView
    private val rangeUnit: TextView
    private val fuelMeta: TextView
    private val fuelProgress: OemPillProgressBar
    private val dividerTop: View
    private val dividerMidH: View
    private val dividerColTop: View
    private val dividerColBot: View

    private val odoCell: CleanMetricCell
    private val avgCell: CleanMetricCell
    private val battCell: CleanMetricCell
    private val altCell: CleanMetricCell

    private var tripDivider: View? = null
    private var tripRow: LinearLayout? = null
    private var tripVal: TextView? = null
    private var tripLabel: TextView? = null

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { render(info) }
    }

    init {
        orientation = VERTICAL
        val padH = oemDpInt(context, if (compact) 22 else 26)
        val padV = oemDpInt(context, if (compact) 16 else 22)
        setPadding(padH, padV, padH, padV)
        isClickable = true
        oemAttachTactilePress(this)
        setOnClickListener { onOpenDetail() }

        // 顶栏：极简标题 + 右上角距保养里程
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rangeTitle = oemText(context, "续航与能耗", if (compact) 22f else 25f, bold = true)
        maintCaption = oemText(context, "", if (compact) 18f else 20f, bold = false, tabularNums = true).apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(rangeTitle, LayoutParams(0, -2, 1f))
        header.addView(maintCaption, LayoutParams(-2, -2))
        addView(header, LayoutParams(-1, -2))

        // 巨幅等宽续航读数 + 燃油余量
        val heroRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        rangeNum = oemText(context, "--", if (compact) 66f else 76f, bold = true, tabularNums = true).apply {
            includeFontPadding = false
        }
        rangeUnit = oemText(context, "km", if (compact) 24f else 28f, bold = false)
        fuelMeta = oemText(context, "--%", if (compact) 22f else 24f, bold = true, tabularNums = true).apply {
            gravity = Gravity.END
            maxLines = 1
        }
        heroRow.addView(rangeNum, LayoutParams(-2, -2))
        heroRow.addView(
            rangeUnit,
            LayoutParams(-2, -2).apply {
                leftMargin = oemDpInt(context, 8)
                bottomMargin = oemDpInt(context, if (compact) 6 else 8)
            },
        )
        heroRow.addView(
            fuelMeta,
            LayoutParams(0, -2, 1f).apply {
                bottomMargin = oemDpInt(context, if (compact) 6 else 8)
            },
        )
        addView(
            heroRow,
            LayoutParams(-1, -2).apply {
                topMargin = oemDpInt(context, if (compact) 6 else 12)
            },
        )

        // 纤细胶囊油量进度条
        fuelProgress = OemPillProgressBar(context).apply {
            max = 100
            progress = 0
        }
        addView(
            fuelProgress,
            LayoutParams(-1, oemDpInt(context, if (compact) 9 else 11)).apply {
                topMargin = oemDpInt(context, if (compact) 8 else 12)
                bottomMargin = oemDpInt(context, if (compact) 12 else 16)
            },
        )

        dividerTop = View(context)
        addView(dividerTop, LayoutParams(-1, oemDpInt(context, 1).coerceAtLeast(1)))

        // 无框 2×2 指标网格（全部展示 E03 真实可用信号：累计里程 / 平均油耗 / 蓄电池 / 当前海拔）
        val r1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        odoCell = CleanMetricCell(context, "累计里程", compact)
        dividerColTop = View(context)
        avgCell = CleanMetricCell(context, "平均油耗", compact)
        r1.addView(odoCell, LayoutParams(0, -1, 1f))
        r1.addView(
            dividerColTop,
            LayoutParams(oemDpInt(context, 1).coerceAtLeast(1), -1).apply {
                topMargin = oemDpInt(context, 8)
                bottomMargin = oemDpInt(context, 8)
            },
        )
        r1.addView(avgCell, LayoutParams(0, -1, 1f))
        addView(r1, LayoutParams(-1, 0, 1f))

        dividerMidH = View(context)
        addView(dividerMidH, LayoutParams(-1, oemDpInt(context, 1).coerceAtLeast(1)))

        val r2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        battCell = CleanMetricCell(context, "蓄电池", compact)
        dividerColBot = View(context)
        altCell = CleanMetricCell(context, "当前海拔", compact)
        r2.addView(battCell, LayoutParams(0, -1, 1f))
        r2.addView(
            dividerColBot,
            LayoutParams(oemDpInt(context, 1).coerceAtLeast(1), -1).apply {
                topMargin = oemDpInt(context, 8)
                bottomMargin = oemDpInt(context, 8)
            },
        )
        r2.addView(altCell, LayoutParams(0, -1, 1f))
        addView(r2, LayoutParams(-1, 0, 1f))

        // 1×2 展开模式：底部追加干净的本次行程汇总行
        if (!compact) {
            tripDivider = View(context)
            addView(tripDivider, LayoutParams(-1, oemDpInt(context, 1).coerceAtLeast(1)))
            tripLabel = oemText(context, "本次行程", 20f, bold = false)
            tripVal = oemText(context, "-- km · --分", 23f, bold = true, tabularNums = true).apply {
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            tripRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, oemDpInt(context, 14), 0, oemDpInt(context, 2))
                addView(tripLabel, LayoutParams(-2, -2))
                addView(tripVal, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
            }
            addView(tripRow, LayoutParams(-1, -2))
        }

        applyTheme()
        render(latestInfo)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OemThemeConfig.ensureLoaded(context)
        OemCardEnhancer.addVehicleInfoListener(infoListener)
        refreshTheme(force = true)
        latestInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
        render(latestInfo)
    }

    override fun onDetachedFromWindow() {
        OemCardEnhancer.removeVehicleInfoListener(infoListener)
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
            render(latestInfo)
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        rangeTitle.setTextColor(p.textSub)
        maintCaption.setTextColor(p.textMuted)
        rangeNum.setTextColor(p.textMain)
        rangeUnit.setTextColor(p.textSub)
        fuelMeta.setTextColor(p.textSub)
        dividerTop.setBackgroundColor(p.divider)
        dividerMidH.setBackgroundColor(p.divider)
        dividerColTop.setBackgroundColor(p.divider)
        dividerColBot.setBackgroundColor(p.divider)
        odoCell.applyTheme(p)
        avgCell.applyTheme(p)
        battCell.applyTheme(p)
        altCell.applyTheme(p)
        tripDivider?.setBackgroundColor(p.divider)
        tripLabel?.setTextColor(p.textMuted)
        tripVal?.setTextColor(p.textMain)
    }

    private fun render(info: VehicleInfo) {
        val p = pal()
        val km = info.rangeKm
        rangeNum.text = if (km >= 0) km.toString() else "--"
        val barColor = when {
            km in 0..60 -> p.danger
            km in 61..120 -> p.warm
            else -> p.accent
        }
        rangeNum.setTextColor(
            when {
                km in 0..60 -> p.danger
                km in 61..120 -> p.warm
                else -> p.textMain
            },
        )
        val pct = info.fuelPercent?.coerceIn(0, 100)
        fuelProgress.setColors(p.divider, barColor)
        fuelProgress.progress = pct ?: 0
        fuelMeta.text = when {
            pct != null && info.fuelLiters != null -> String.format(Locale.US, "%d%% · %.1f L", pct, info.fuelLiters)
            pct != null -> "$pct%"
            info.fuelLiters != null -> String.format(Locale.US, "%.1f L", info.fuelLiters)
            else -> "--%"
        }
        val maintKm = info.maintenanceKm?.takeIf { it > 0 }
        if (maintKm != null) {
            maintCaption.visibility = View.VISIBLE
            maintCaption.text = String.format(Locale.US, "距保养 %,d km", maintKm)
            maintCaption.setTextColor(if (maintKm <= 500) p.warm else p.textMuted)
        } else {
            maintCaption.visibility = View.GONE
        }

        odoCell.setValue(
            if (info.odometerKm > 0) String.format(Locale.US, "%,d km", info.odometerKm) else "-- km",
            p.textMain,
        )
        avgCell.setValue(
            info.avgFuelConsumption?.takeIf { it > 0.0 }?.let {
                String.format(Locale.US, "%.1f L/100km", it)
            } ?: "-- L/100km",
            p.textMain,
        )
        val battV = info.batteryVoltage?.takeIf { it > 0f }
        val battLow = battV != null && battV < 11.8f
        battCell.setValue(
            if (battV != null) String.format(Locale.US, "%.1f V", battV) else "-- V",
            if (battLow) p.warm else p.textMain,
        )
        val altStr = runCatching { AltitudeDesk.text() }.getOrNull()?.takeIf { it.isNotBlank() }
        altCell.setValue(
            altStr ?: "-- m",
            if (altStr != null) p.textMain else p.textMuted,
        )

        if (!compact) {
            val tripKmStr = info.tripKm?.let { String.format(Locale.US, "%.1f km", it) } ?: "-- km"
            val minStr = info.tripDurationMs?.let { "${(it / 60_000L).toInt()}分" } ?: "--分"
            val fuelStr = info.tripFuelConsumption?.let { String.format(Locale.US, "%.1f L", it) } ?: "-- L"
            tripVal?.text = "$tripKmStr · $minStr · $fuelStr"
        }
    }

    private inner class CleanMetricCell(
        ctx: Context,
        label: String,
        compact: Boolean,
    ) : LinearLayout(ctx) {
        private val labelView = oemText(ctx, label, if (compact) 19f else 21f, bold = false)
        private val valView = oemText(ctx, "--", if (compact) 28f else 32f, bold = true, tabularNums = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            val ph = oemDpInt(ctx, if (compact) 12 else 14)
            val pv = oemDpInt(ctx, if (compact) 6 else 10)
            setPadding(ph, pv, ph, pv)
            addView(labelView, LayoutParams(-1, -2))
            addView(valView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 4) })
        }

        fun applyTheme(p: OemGlassPalette) {
            labelView.setTextColor(p.textSub)
            valView.setTextColor(p.textMain)
        }

        fun setValue(v: String, color: Int) {
            valView.text = v
            valView.setTextColor(color)
        }
    }
}

// ============================================================================
// 3. 独立 1×1 / 1×2 桌面卡片：高频快捷车控（保留类名兼容原厂槽位，彻底剔除 PM2.5/AQI/重复底栏空调）
// ============================================================================

class OemCabinControlWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = true,
) : LinearLayout(context), OemThemeRefreshable {

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val titleView: TextView
    private val styleBadge: TextView

    private val tileVent: QuickActionTile
    private val tileCloseWin: QuickActionTile
    private val tileDayNight: QuickActionTile
    private val tileSettings: QuickActionTile

    // 1×2 展开态额外提供一键切风格 & 一键切主题
    private var tileStyleSwitch: QuickActionTile? = null
    private var tileThemeSwitch: QuickActionTile? = null

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { renderState() }
    }

    init {
        orientation = VERTICAL
        val padH = oemDpInt(context, if (compact) 20 else 24)
        val padV = oemDpInt(context, if (compact) 18 else 22)
        setPadding(padH, padV, padH, padV)

        // 顶栏：极简纯文字标题（去掉冗余风格/配色角标，贯彻「文字优先、零装饰噪音」）
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleView = oemText(context, "常用车控", if (compact) 22f else 25f, bold = true)
        styleBadge = oemText(context, "", if (compact) 18f else 20f, bold = false).apply {
            visibility = View.GONE
        }
        header.addView(titleView, LayoutParams(0, -2, 1f))
        header.addView(styleBadge, LayoutParams(-2, -2))
        addView(header, LayoutParams(-1, -2))

        val gap = oemDpInt(context, 12)

        // 第一排：一键透气 | 一键关窗
        val r1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        tileVent = QuickActionTile(context, OemIcon.WIND, "一键透气", "四窗微降") {
            OemWindowController.setWindowsClosedAsync(context, closed = false) { ok ->
                Toast.makeText(
                    context,
                    if (ok) "已发送一键透气指令" else "车窗控制通道暂不可用",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        tileCloseWin = QuickActionTile(context, OemIcon.WINDOW_UP, "一键关窗", "四窗全闭") {
            OemWindowController.setWindowsClosedAsync(context, closed = true) { ok ->
                Toast.makeText(
                    context,
                    if (ok) "已发送一键关窗指令" else "车窗控制通道暂不可用",
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
        r1.addView(tileVent, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
        r1.addView(tileCloseWin, LayoutParams(0, -1, 1f))
        addView(r1, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 14) })

        // 第二排：日夜切换 | 增强设置
        val r2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        tileDayNight = QuickActionTile(context, OemIcon.SUN_MOON, "日夜切换", "跟随日落") {
            val targetNight = OemDayNightController.toggleGlobalNow(context)
            Toast.makeText(
                context,
                if (targetNight) "已切换全车夜间模式" else "已切换全车日间模式",
                Toast.LENGTH_SHORT,
            ).show()
            night = targetNight
            applyTheme()
            renderState()
        }
        tileSettings = QuickActionTile(context, OemIcon.SETTINGS, "增强设置", "风格 · 按键") {
            OemCardEnhancer.openEnhancedSettings(context)
        }
        r2.addView(tileDayNight, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
        r2.addView(tileSettings, LayoutParams(0, -1, 1f))
        addView(r2, LayoutParams(-1, 0, 1f).apply { topMargin = gap })

        // 1×2 展开模式：第三排直达风格 / 配色切换
        if (!compact) {
            val r3 = LinearLayout(context).apply { orientation = HORIZONTAL }
            tileStyleSwitch = QuickActionTile(context, OemIcon.APPS_GRID, "切换风格", OemThemeConfig.style.label) {
                val next = if (OemThemeConfig.isMuse) OemUiStyle.TESLA else OemUiStyle.MUSE_FLOW
                OemThemeConfig.setStyle(context, next)
                OemCardEnhancer.refreshWallpaperAndCards()
                Toast.makeText(context, "已切换为 ${next.label} 风格", Toast.LENGTH_SHORT).show()
            }
            tileThemeSwitch = QuickActionTile(context, OemIcon.DROPLET, "切换主题", OemThemeConfig.theme.label) {
                val all = OemColorTheme.values()
                val next = all[(all.indexOf(OemThemeConfig.theme) + 1) % all.size]
                OemThemeConfig.setTheme(context, next)
                OemCardEnhancer.refreshWallpaperAndCards()
                Toast.makeText(context, "已切换为「${next.label}」主题", Toast.LENGTH_SHORT).show()
            }
            r3.addView(tileStyleSwitch, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            r3.addView(tileThemeSwitch, LayoutParams(0, -1, 1f))
            addView(r3, LayoutParams(-1, 0, 1f).apply { topMargin = gap })
        }

        applyTheme()
        renderState()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OemThemeConfig.ensureLoaded(context)
        OemCardEnhancer.addVehicleInfoListener(infoListener)
        refreshTheme(force = true)
        latestInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
        renderState()
    }

    override fun onDetachedFromWindow() {
        OemCardEnhancer.removeVehicleInfoListener(infoListener)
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
            renderState()
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        titleView.setTextColor(p.textSub)
        styleBadge.visibility = View.GONE
    }

    private fun renderState() {
        val p = pal()
        val openWinCount = latestInfo.windowsOpen?.count { it } ?: 0
        val winAnyOpen = openWinCount > 0 || latestInfo.windowsAllClosed == false
        tileVent.bind(
            sub = if (openWinCount > 0) "已开 ${openWinCount} 扇" else "四窗微降",
            active = winAnyOpen,
            p = p,
        )
        tileCloseWin.bind(
            sub = if (latestInfo.windowsAllClosed == true) "当前已闭" else "一键全闭",
            active = false,
            p = p,
        )
        tileDayNight.bind(
            sub = if (night) "当前夜间" else "当前日间",
            active = false,
            p = p,
        )
        tileSettings.bind(
            sub = "${p.colorTheme.label}",
            active = false,
            p = p,
        )
        tileStyleSwitch?.bind(sub = p.uiStyle.label, active = false, p = p)
        tileThemeSwitch?.bind(sub = p.colorTheme.label, active = true, p = p)
    }

    /** 2×2 大热区触感控制瓷砖（文字优先 · 零冗余陪衬图标，常态静默单色 + 激活态微染主题色）。 */
    private inner class QuickActionTile(
        ctx: Context,
        @Suppress("UNUSED_PARAMETER") icon: OemIcon,
        title: String,
        initialSub: String,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val titleView = oemText(ctx, title, if (compact) 24f else 26f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val subView = oemText(ctx, initialSub, if (compact) 18f else 20f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            val ph = oemDpInt(ctx, 20)
            val pv = oemDpInt(ctx, 14)
            setPadding(ph, pv, ph, pv)

            addView(titleView, LayoutParams(-1, -2))
            addView(subView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 8) })

            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
        }

        fun bind(sub: String, active: Boolean, p: OemGlassPalette) {
            subView.text = sub
            background = oemSurfaceBg(
                context,
                p,
                radiusDp = p.tileRadiusDp,
                fillOverride = if (active) p.accentSoft else p.softBg,
                strokeOverride = if (active) p.accentBorder else p.border,
                specular = p.isMuse,
            )
            titleView.setTextColor(if (active) p.accent else p.textMain)
            subView.setTextColor(if (active) p.accent else p.textSub)
        }
    }
}
