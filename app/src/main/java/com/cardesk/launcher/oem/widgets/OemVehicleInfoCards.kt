package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.AltitudeDesk
import com.cardesk.launcher.core.CarModels
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.DoorAlert
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.car3d.Car3dAssets
import com.cardesk.launcher.core.car3d.Car3dPainter
import com.cardesk.launcher.core.car3d.Car3dSettings
import com.cardesk.launcher.core.car3d.CarPose
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo
import java.util.Locale

private data class VehPalette(
    val cardBg: Int,
    val softBg: Int,
    val border: Int,
    val divider: Int,
    val textMain: Int,
    val textSub: Int,
    val accent: Int,
    val accentSoft: Int,
    val warn: Int,
    val warnSoft: Int,
    val danger: Int,
    val carBody: Int,
    val carGlass: Int,
    val carStroke: Int,
) {
    companion object {
        val NIGHT = VehPalette(
            cardBg = 0xE21A1F29.toInt(),
            softBg = 0xEB262D3B.toInt(),
            border = 0x1AFFFFFF,
            divider = 0x18FFFFFF,
            textMain = 0xFFF5F7FA.toInt(),
            textSub = 0xFF9AA5B4.toInt(),
            accent = 0xFF00B8A0.toInt(),
            accentSoft = 0x2B00B8A0,
            warn = 0xFFF59E0B.toInt(),
            warnSoft = 0x26F59E0B,
            danger = 0xFFEF4444.toInt(),
            carBody = 0xFF2C3748.toInt(),
            carGlass = 0xFF121A26.toInt(),
            carStroke = 0x3DFFFFFF,
        )
        val DAY = VehPalette(
            cardBg = 0xE8FFFFFF.toInt(),
            softBg = 0xF5F1F5F9.toInt(),
            border = 0x160F172A,
            divider = 0x140F172A,
            textMain = 0xFF18202A.toInt(),
            textSub = 0xFF64748B.toInt(),
            accent = 0xFF00A892.toInt(),
            accentSoft = 0x2200A892,
            warn = 0xFFD97706.toInt(),
            warnSoft = 0x22D97706,
            danger = 0xFFDC2626.toInt(),
            carBody = 0xFFDCE5EF.toInt(),
            carGlass = 0xFF64748B.toInt(),
            carStroke = 0x380F172A,
        )
    }
}

private fun isNightConfig(ctx: Context): Boolean =
    (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

private fun vScale(ctx: Context): Float {
    val w = ctx.resources.displayMetrics.widthPixels
    return if (w > 0) (w / Design.W).coerceIn(0.6f, 1.5f) else 1f
}

private fun vDp(ctx: Context, v: Int): Float = v * vScale(ctx)
private fun vDpInt(ctx: Context, v: Int): Int = (vDp(ctx, v) + 0.5f).toInt()
private fun vSp(ctx: Context, v: Float): Float = v * vScale(ctx)

private fun vCardBg(ctx: Context, fill: Int, stroke: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radius
        setStroke(vDpInt(ctx, 1).coerceAtLeast(1), stroke)
    }

private fun vPillBg(fill: Int, radius: Float): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = radius
    }

private fun vText(ctx: Context, label: String, sp: Float, bold: Boolean = false): TextView =
    TextView(ctx).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_PX, vSp(ctx, sp))
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

// ============================================================================
// 1. 独立 2×2 桌面卡片：车辆状态（真实 3D 俯视车模 + 胎压 + 门盖 + 6 项传感器 + 车窗/360）
// ============================================================================

class OemVehicleStateWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val onTrigger360: () -> Unit,
    private val onOpenVehicleDetail: () -> Unit,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val statusTitle: TextView
    private val gearPill: TextView
    private val modePill: TextView
    private val extTempAndDoorText: TextView
    private val tireFl: TireBadge
    private val tireRl: TireBadge
    private val tireFr: TireBadge
    private val tireRr: TireBadge
    private val doorLeftBox: LinearLayout
    private val doorRightBox: LinearLayout
    private val doorLfRow: DoorRow
    private val doorLrRow: DoorRow
    private val doorHoodRow: DoorRow
    private val doorRfRow: DoorRow
    private val doorRrRow: DoorRow
    private val doorTrunkRow: DoorRow
    private val carView: RealTopDownCarView
    private val carSubStatus: TextView
    private val sensorIgnition: SensorPill
    private val sensorBattery: SensorPill
    private val sensorOil: SensorPill
    private val sensorBrake: SensorPill
    private val sensorCoolant: SensorPill
    private val sensorFuelWarn: SensorPill
    private val statusDivider: View
    private val btnVentAll: TextView
    private val btnCloseAll: TextView
    private val btnDetail: TextView
    private val btn360: TextView

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { render(info) }
    }

    init {
        orientation = VERTICAL
        setPadding(vDpInt(context, 24), vDpInt(context, 18), vDpInt(context, 24), vDpInt(context, 18))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusTitle = vText(context, "车辆状态", 21f, bold = true)
        gearPill = vText(context, "P 档 · 驻车中", 13f, bold = true).apply {
            setPadding(vDpInt(context, 12), vDpInt(context, 5), vDpInt(context, 12), vDpInt(context, 5))
        }
        modePill = vText(context, "舒适模式", 13f, bold = false).apply {
            setPadding(vDpInt(context, 12), vDpInt(context, 5), vDpInt(context, 12), vDpInt(context, 5))
        }
        extTempAndDoorText = vText(context, "车外 --°C · 四门两盖已关闭", 14f, bold = false).apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(statusTitle)
        header.addView(gearPill, LayoutParams(-2, -2).apply { leftMargin = vDpInt(context, 12) })
        header.addView(modePill, LayoutParams(-2, -2).apply { leftMargin = vDpInt(context, 8) })
        header.addView(extTempAndDoorText, LayoutParams(0, -2, 1f).apply { leftMargin = vDpInt(context, 12) })
        addView(header, LayoutParams(-1, -2))

        val stageRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val leftCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tireFl = TireBadge(context, "左前轮", alignEnd = false)
        tireRl = TireBadge(context, "左后轮", alignEnd = false)
        doorLeftBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(vDpInt(context, 14), vDpInt(context, 10), vDpInt(context, 14), vDpInt(context, 10))
        }
        doorLfRow = DoorRow(context, "主驾门")
        doorLrRow = DoorRow(context, "左后门")
        doorHoodRow = DoorRow(context, "前机盖")
        doorLeftBox.addView(doorLfRow, LayoutParams(-1, -2))
        doorLeftBox.addView(doorLrRow, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 6) })
        doorLeftBox.addView(doorHoodRow, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 6) })

        leftCol.addView(tireFl, LayoutParams(-1, -2).apply { bottomMargin = vDpInt(context, 12) })
        leftCol.addView(tireRl, LayoutParams(-1, -2).apply { bottomMargin = vDpInt(context, 12) })
        leftCol.addView(doorLeftBox, LayoutParams(-1, -2))

        val centerCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
        }
        carView = RealTopDownCarView(context).apply {
            isClickable = true
            setOnClickListener { onOpenVehicleDetail() }
        }
        carSubStatus = vText(context, "车况实时同步", 12f, bold = false).apply { gravity = Gravity.CENTER }
        centerCol.addView(carView, LayoutParams(-1, 0, 1f))
        centerCol.addView(carSubStatus, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 4) })

        val rightCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tireFr = TireBadge(context, "右前轮", alignEnd = true)
        tireRr = TireBadge(context, "右后轮", alignEnd = true)
        doorRightBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(vDpInt(context, 14), vDpInt(context, 10), vDpInt(context, 14), vDpInt(context, 10))
        }
        doorRfRow = DoorRow(context, "副驾门")
        doorRrRow = DoorRow(context, "右后门")
        doorTrunkRow = DoorRow(context, "后备箱")
        doorRightBox.addView(doorRfRow, LayoutParams(-1, -2))
        doorRightBox.addView(doorRrRow, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 6) })
        doorRightBox.addView(doorTrunkRow, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 6) })

        rightCol.addView(tireFr, LayoutParams(-1, -2).apply { bottomMargin = vDpInt(context, 12) })
        rightCol.addView(tireRr, LayoutParams(-1, -2).apply { bottomMargin = vDpInt(context, 12) })
        rightCol.addView(doorRightBox, LayoutParams(-1, -2))

        stageRow.addView(leftCol, LayoutParams(0, -1, 0.96f))
        stageRow.addView(centerCol, LayoutParams(0, -1, 1.28f).apply {
            leftMargin = vDpInt(context, 12)
            rightMargin = vDpInt(context, 12)
        })
        stageRow.addView(rightCol, LayoutParams(0, -1, 0.96f))
        addView(stageRow, LayoutParams(-1, 0, 1f).apply {
            topMargin = vDpInt(context, 10)
            bottomMargin = vDpInt(context, 10)
        })

        val sensorRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        sensorIgnition = SensorPill(context, "电源")
        sensorBattery = SensorPill(context, "蓄电池")
        sensorOil = SensorPill(context, "机油")
        sensorBrake = SensorPill(context, "制动液")
        sensorCoolant = SensorPill(context, "冷却液")
        sensorFuelWarn = SensorPill(context, "油量告警")
        val sGap = vDpInt(context, 8)
        sensorRow.addView(sensorIgnition, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorBattery, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorOil, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorBrake, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorCoolant, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorFuelWarn, LayoutParams(0, -2, 1f))
        addView(sensorRow, LayoutParams(-1, -2).apply { bottomMargin = vDpInt(context, 12) })

        statusDivider = View(context)
        addView(statusDivider, LayoutParams(-1, vDpInt(context, 1)).apply { bottomMargin = vDpInt(context, 12) })

        val quickRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        btnVentAll = actionBtn("一键透气") {
            OemWindowController.setWindowsClosedAsync(context, closed = false) { ok ->
                post {
                    Toast.makeText(
                        context,
                        if (ok) "已发送一键透气指令" else "当前车机不支持车窗控制",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
        btnCloseAll = actionBtn("一键关窗") {
            OemWindowController.setWindowsClosedAsync(context, closed = true) { ok ->
                post {
                    Toast.makeText(
                        context,
                        if (ok) "已发送一键关窗指令" else "当前车机不支持车窗控制",
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
        btnDetail = actionBtn("完整车况") { onOpenVehicleDetail() }
        btn360 = actionBtn("360 环影") { onTrigger360() }

        val qGap = vDpInt(context, 12)
        quickRow.addView(btnVentAll, LayoutParams(0, vDpInt(context, 48), 1f).apply { rightMargin = qGap })
        quickRow.addView(btnCloseAll, LayoutParams(0, vDpInt(context, 48), 1f).apply { rightMargin = qGap })
        quickRow.addView(btnDetail, LayoutParams(0, vDpInt(context, 48), 1f).apply { rightMargin = qGap })
        quickRow.addView(btn360, LayoutParams(0, vDpInt(context, 48), 1f))
        addView(quickRow, LayoutParams(-1, -2))

        applyTheme()
        render(latestInfo)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OemCardEnhancer.addVehicleInfoListener(infoListener)
        refreshTheme()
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

    fun refreshTheme() {
        val nowNight = isNightConfig(context)
        if (nowNight != night) {
            night = nowNight
            applyTheme()
            render(latestInfo)
        }
        carView.refreshModel()
    }

    private fun pal(): VehPalette = if (night) VehPalette.NIGHT else VehPalette.DAY

    private fun applyTheme() {
        val p = pal()
        background = vCardBg(context, p.cardBg, p.border, vDp(context, 16))
        statusTitle.setTextColor(p.textMain)
        gearPill.setTextColor(p.accent)
        gearPill.background = vPillBg(p.accentSoft, vDp(context, 14))
        modePill.setTextColor(p.textSub)
        modePill.background = vPillBg(p.softBg, vDp(context, 14))
        tireFl.applyTheme(p)
        tireFr.applyTheme(p)
        tireRl.applyTheme(p)
        tireRr.applyTheme(p)
        doorLeftBox.background = vCardBg(context, p.softBg, p.border, vDp(context, 12))
        doorRightBox.background = vCardBg(context, p.softBg, p.border, vDp(context, 12))
        doorLfRow.applyTheme(p)
        doorLrRow.applyTheme(p)
        doorHoodRow.applyTheme(p)
        doorRfRow.applyTheme(p)
        doorRrRow.applyTheme(p)
        doorTrunkRow.applyTheme(p)
        carView.applyTheme(p)
        carSubStatus.setTextColor(p.textSub)
        sensorIgnition.applyTheme(p)
        sensorBattery.applyTheme(p)
        sensorOil.applyTheme(p)
        sensorBrake.applyTheme(p)
        sensorCoolant.applyTheme(p)
        sensorFuelWarn.applyTheme(p)
        statusDivider.setBackgroundColor(p.divider)
        styleBtn(btnVentAll, p, false)
        styleBtn(btnCloseAll, p, false)
        styleBtn(btnDetail, p, false)
        styleBtn(btn360, p, true)
    }

    private fun render(info: VehicleInfo) {
        val p = pal()
        gearPill.text = when (info.gear.uppercase(Locale.ROOT)) {
            "P" -> "P 档 · 驻车中"
            "R" -> "R 档 · 倒车中"
            "N" -> "N 档 · 空档"
            "D" -> if (info.speedKmh > 0) "D 档 · ${info.speedKmh} km/h" else "D 档 · 行驶中"
            else -> "${info.gear} 档"
        }
        val driveLabel = info.driveModeLabel?.takeIf { it.isNotBlank() }
        if (driveLabel != null) {
            modePill.visibility = View.VISIBLE
            modePill.text = if (driveLabel.endsWith("模式")) driveLabel else "${driveLabel}模式"
        } else {
            modePill.visibility = View.GONE
        }

        val openDoors = DoorAlert.openItems(info.doorsClosed, info.hoodClosed, info.trunkClosed)
        val extTempStr = if (!info.ambientTemp.isNaN() && info.ambientTemp > -60f && info.ambientTemp < 85f) {
            String.format(Locale.US, "车外 %.1f°C", info.ambientTemp)
        } else {
            "车外 --°C"
        }
        if (openDoors.isEmpty()) {
            extTempAndDoorText.text = "$extTempStr · 四门两盖已关闭"
            extTempAndDoorText.setTextColor(p.textSub)
        } else {
            extTempAndDoorText.text = "$extTempStr · ${openDoors.joinToString("/")}未关"
            extTempAndDoorText.setTextColor(p.warn)
        }

        val tires = info.tires
        tireFl.bind(tires.getOrNull(0) ?: Float.NaN, p)
        tireFr.bind(tires.getOrNull(1) ?: Float.NaN, p)
        tireRl.bind(tires.getOrNull(2) ?: Float.NaN, p)
        tireRr.bind(tires.getOrNull(3) ?: Float.NaN, p)

        val d = info.doorsClosed
        doorLfRow.bind(d?.getOrNull(0) ?: info.doorsAllClosed, p)
        doorRfRow.bind(d?.getOrNull(1) ?: info.doorsAllClosed, p)
        doorLrRow.bind(d?.getOrNull(2) ?: info.doorsAllClosed, p)
        doorRrRow.bind(d?.getOrNull(3) ?: info.doorsAllClosed, p)
        doorHoodRow.bind(info.hoodClosed, p)
        doorTrunkRow.bind(info.trunkClosed, p)

        carView.updateBodyState(info.doorsClosed, info.windowsOpen, info.hoodClosed, info.trunkClosed)
        val openWinCount = info.windowsOpen?.count { it } ?: 0
        carSubStatus.text = when {
            openWinCount > 0 -> "当前有 ${openWinCount} 扇车窗未关 · 来源 ${info.source}"
            info.windowsAllClosed == true -> "车窗全部关闭 · 来源 ${info.source}"
            else -> "车况实时同步 · 来源 ${info.source}"
        }

        sensorIgnition.bind(
            AdaptapiSensors.ignitionLabel(info.ignitionState),
            when (info.ignitionState) {
                AdaptapiSensors.IGNITION_DRIVING, AdaptapiSensors.IGNITION_ACTIVE, AdaptapiSensors.IGNITION_CONVENIENCE -> p.accent
                else -> p.textSub
            },
            p,
            alert = false,
        )
        sensorBattery.bind(
            when (info.batteryEnergyLevel) {
                BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> "正常"
                BatteryVoltageProbe.ENERGY_LEVEL_LOW -> "偏低"
                else -> "--"
            },
            when (info.batteryEnergyLevel) {
                BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> p.accent
                BatteryVoltageProbe.ENERGY_LEVEL_LOW -> p.warn
                else -> p.textSub
            },
            p,
            alert = info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW,
        )
        sensorOil.bind(
            AdaptapiSensors.oilLevelLabel(info.oilLevelEvent),
            when (info.oilLevelEvent) {
                AdaptapiSensors.OIL_LEVEL_OK -> p.accent
                AdaptapiSensors.OIL_LEVEL_LOW1, AdaptapiSensors.OIL_LEVEL_HIGH -> p.warn
                AdaptapiSensors.OIL_LEVEL_LOW2 -> p.danger
                else -> p.textSub
            },
            p,
            alert = info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_LOW1 ||
                info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_LOW2 ||
                info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_HIGH,
        )
        sensorBrake.bind(
            AdaptapiSensors.brakeFluidLabel(info.brakeFluidEvent),
            when (info.brakeFluidEvent) {
                AdaptapiSensors.BRAKE_FLUID_OK -> p.accent
                AdaptapiSensors.BRAKE_FLUID_LOW -> p.danger
                else -> p.textSub
            },
            p,
            alert = info.brakeFluidEvent == AdaptapiSensors.BRAKE_FLUID_LOW,
        )
        sensorCoolant.bind(
            AdaptapiSensors.coolantWarnLabel(info.coolantWarnEvent),
            when (info.coolantWarnEvent) {
                AdaptapiSensors.WARN_NORMAL -> p.accent
                AdaptapiSensors.WARN_ACTIVE -> p.danger
                else -> p.textSub
            },
            p,
            alert = info.coolantWarnEvent == AdaptapiSensors.WARN_ACTIVE,
        )
        sensorFuelWarn.bind(
            AdaptapiSensors.fuelLowWarnLabel(info.fuelLowWarnEvent),
            when (info.fuelLowWarnEvent) {
                AdaptapiSensors.WARN_NORMAL -> p.accent
                AdaptapiSensors.WARN_ACTIVE -> p.warn
                else -> p.textSub
            },
            p,
            alert = info.fuelLowWarnEvent == AdaptapiSensors.WARN_ACTIVE,
        )
    }

    private fun actionBtn(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_PX, vSp(context, 14f))
        typeface = Typeface.DEFAULT_BOLD
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun styleBtn(v: TextView, p: VehPalette, active: Boolean) {
        if (active) {
            v.background = vCardBg(context, p.accentSoft, p.accent, vDp(context, 12))
            v.setTextColor(p.accent)
        } else {
            v.background = vCardBg(context, p.softBg, p.border, vDp(context, 12))
            v.setTextColor(p.textMain)
        }
    }

    private inner class TireBadge(ctx: Context, title: String, alignEnd: Boolean) : LinearLayout(ctx) {
        private val nameView = vText(ctx, title, 12f, false)
        private val pressureView = vText(ctx, "-- kPa", 20f, true)
        private val stateView = vText(ctx, "待读取", 11f, false)

        init {
            orientation = VERTICAL
            gravity = if (alignEnd) Gravity.END else Gravity.START
            setPadding(vDpInt(ctx, 14), vDpInt(ctx, 8), vDpInt(ctx, 14), vDpInt(ctx, 8))
            addView(nameView)
            addView(pressureView, LayoutParams(-2, -2).apply { topMargin = vDpInt(ctx, 2) })
            addView(stateView, LayoutParams(-2, -2).apply { topMargin = vDpInt(ctx, 1) })
        }

        fun applyTheme(p: VehPalette) {
            background = vCardBg(context, p.softBg, p.border, vDp(context, 12))
            nameView.setTextColor(p.textSub)
            pressureView.setTextColor(p.textMain)
            stateView.setTextColor(p.accent)
        }

        fun bind(kpa: Float, p: VehPalette) {
            if (kpa.isNaN() || kpa <= 1f) {
                background = vCardBg(context, p.softBg, p.border, vDp(context, 12))
                pressureView.text = "-- kPa"
                pressureView.setTextColor(p.textMain)
                stateView.text = "待读取"
                stateView.setTextColor(p.textSub)
                return
            }
            val v = kpa.toInt()
            pressureView.text = "$v kPa"
            val abnormal = v < 200 || v > 290
            if (abnormal) {
                background = vCardBg(context, p.warnSoft, p.warn, vDp(context, 12))
                pressureView.setTextColor(p.warn)
                stateView.text = if (v < 200) "胎压偏低" else "胎压偏高"
                stateView.setTextColor(p.warn)
            } else {
                background = vCardBg(context, p.softBg, p.border, vDp(context, 12))
                pressureView.setTextColor(p.textMain)
                stateView.text = "胎压正常"
                stateView.setTextColor(p.accent)
            }
        }
    }

    private inner class DoorRow(ctx: Context, label: String) : LinearLayout(ctx) {
        private val nameView = vText(ctx, label, 12f, false)
        private val valView = vText(ctx, "--", 12f, true).apply { gravity = Gravity.END }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(nameView, LayoutParams(0, -2, 1f))
            addView(valView)
        }

        fun applyTheme(p: VehPalette) {
            nameView.setTextColor(p.textSub)
            valView.setTextColor(p.textSub)
        }

        fun bind(closed: Boolean?, p: VehPalette) {
            when (closed) {
                true -> { valView.text = "已关闭"; valView.setTextColor(p.accent) }
                false -> { valView.text = "未关闭"; valView.setTextColor(p.warn) }
                null -> { valView.text = "--"; valView.setTextColor(p.textSub) }
            }
        }
    }

    private inner class SensorPill(ctx: Context, label: String) : LinearLayout(ctx) {
        private val labelView = vText(ctx, label, 11f, false).apply { gravity = Gravity.CENTER; maxLines = 1 }
        private val valueView = vText(ctx, "--", 12f, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(vDpInt(ctx, 8), vDpInt(ctx, 7), vDpInt(ctx, 8), vDpInt(ctx, 7))
            addView(labelView)
            addView(valueView, LayoutParams(-1, -2).apply { topMargin = vDpInt(ctx, 2) })
        }

        fun applyTheme(p: VehPalette) {
            background = vCardBg(context, p.softBg, p.border, vDp(context, 10))
            labelView.setTextColor(p.textSub)
            valueView.setTextColor(p.textSub)
        }

        fun bind(value: String, color: Int, p: VehPalette, alert: Boolean) {
            valueView.text = value
            valueView.setTextColor(color)
            background = if (alert) {
                vCardBg(context, p.warnSoft, color, vDp(context, 10))
            } else {
                vCardBg(context, p.softBg, p.border, vDp(context, 10))
            }
        }
    }

    private inner class RealTopDownCarView(ctx: Context) : View(ctx) {
        private var p: VehPalette = VehPalette.NIGHT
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
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        }
        private val rect = RectF()
        private val path = Path()

        init { syncCar3dPose() }
        fun applyTheme(pal: VehPalette) { p = pal; invalidate() }
        fun refreshModel() { syncCar3dPose(); invalidate() }

        fun updateBodyState(doors: List<Boolean?>?, windows: BooleanArray?, hood: Boolean?, trunk: Boolean?) {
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
            dstRect.set(width * 0.04f, height * 0.02f, width * 0.96f, height * 0.98f)
            if (car3d.paint(canvas, context, Car3dAssets.VIEW_TOP, dstRect, fit = true)) return

            // 降级矢量俯视车模
            val aspect = 220f / 340f
            val drawH = minOf(height * 0.92f, width * 0.84f / aspect)
            val drawW = drawH * aspect
            val ox = (width - drawW) * 0.5f
            val oy = (height - drawH) * 0.5f
            val sx = drawW / 220f
            val sy = drawH / 340f
            fun x(v: Float) = ox + v * sx
            fun y(v: Float) = oy + v * sy

            fillPaint.color = if (night) 0xFF0D131D.toInt() else 0xFF334155.toInt()
            val wr = 6f * sx
            rect.set(x(34f), y(62f), x(50f), y(106f)); canvas.drawRoundRect(rect, wr, wr, fillPaint)
            rect.set(x(170f), y(62f), x(186f), y(106f)); canvas.drawRoundRect(rect, wr, wr, fillPaint)
            rect.set(x(34f), y(230f), x(50f), y(274f)); canvas.drawRoundRect(rect, wr, wr, fillPaint)
            rect.set(x(170f), y(230f), x(186f), y(274f)); canvas.drawRoundRect(rect, wr, wr, fillPaint)

            path.reset()
            path.moveTo(x(62f), y(38f))
            path.cubicTo(x(62f), y(18f), x(158f), y(18f), x(158f), y(38f))
            path.lineTo(x(168f), y(95f)); path.lineTo(x(168f), y(265f))
            path.cubicTo(x(168f), y(304f), x(152f), y(320f), x(110f), y(320f))
            path.cubicTo(x(68f), y(320f), x(52f), y(304f), x(52f), y(265f))
            path.lineTo(x(52f), y(95f)); path.close()
            fillPaint.color = p.carBody; canvas.drawPath(path, fillPaint)
            strokePaint.color = p.carStroke; strokePaint.strokeWidth = 2.4f * sx; canvas.drawPath(path, strokePaint)

            strokePaint.color = p.accent; strokePaint.strokeWidth = 3.6f * sx
            path.reset(); path.moveTo(x(64f), y(34f)); path.quadTo(x(80f), y(25f), x(94f), y(30f)); canvas.drawPath(path, strokePaint)
            path.reset(); path.moveTo(x(126f), y(30f)); path.quadTo(x(140f), y(25f), x(156f), y(34f)); canvas.drawPath(path, strokePaint)

            fillPaint.color = p.carGlass; fillPaint.alpha = 210
            rect.set(x(72f), y(138f), x(148f), y(222f)); canvas.drawRoundRect(rect, 12f * sx, 12f * sx, fillPaint)
            fillPaint.alpha = 255

            strokePaint.color = 0xFFEF4444.toInt(); strokePaint.strokeWidth = 3.2f * sx
            canvas.drawLine(x(66f), y(306f), x(154f), y(306f), strokePaint)
            textPaint.color = p.textMain; textPaint.textSize = 13.5f * sx
            canvas.drawText("LYNK & CO", width * 0.5f, y(185f), textPaint)
        }
    }
}

// ============================================================================
// 2. 独立 1×1 / 1×2 桌面卡片：续航与能耗
// ============================================================================

class OemRangeEnergyWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val onOpenDetail: () -> Unit,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val rangeTitle: TextView
    private val maintBadge: TextView
    private val rangeNum: TextView
    private val rangeUnit: TextView
    private val fuelProgress: ProgressBar
    private val fuelLitersText: TextView
    private val fuelPctText: TextView
    private val rangeDivider: View
    private val odoLabel: TextView
    private val odoVal: TextView
    private val avgLabel: TextView
    private val avgVal: TextView
    private val speedLabel: TextView
    private val speedVal: TextView
    private val altLabel: TextView
    private val altVal: TextView

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { render(info) }
    }

    init {
        orientation = VERTICAL
        setPadding(vDpInt(context, 22), vDpInt(context, 16), vDpInt(context, 22), vDpInt(context, 16))
        isClickable = true
        setOnClickListener { onOpenDetail() }

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rangeTitle = vText(context, "续航与能耗", 18f, true)
        maintBadge = vText(context, "保养 --", 12f, false).apply { gravity = Gravity.END }
        header.addView(rangeTitle, LayoutParams(0, -2, 1f))
        header.addView(maintBadge)
        addView(header, LayoutParams(-1, -2))

        val heroBox = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rangeLine = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        rangeNum = vText(context, "--", 40f, true)
        rangeUnit = vText(context, "km 续航", 14f, false)
        rangeLine.addView(rangeNum)
        rangeLine.addView(rangeUnit, LayoutParams(-2, -2).apply {
            leftMargin = vDpInt(context, 8)
            bottomMargin = vDpInt(context, 5)
        })
        heroBox.addView(rangeLine, LayoutParams(-1, -2))

        fuelProgress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        heroBox.addView(fuelProgress, LayoutParams(-1, vDpInt(context, 7)).apply { topMargin = vDpInt(context, 8) })

        val fuelMetaRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        fuelLitersText = vText(context, "剩余油量 --", 12f, false)
        fuelPctText = vText(context, "--%", 12f, true).apply { gravity = Gravity.END }
        fuelMetaRow.addView(fuelLitersText, LayoutParams(0, -2, 1f))
        fuelMetaRow.addView(fuelPctText)
        heroBox.addView(fuelMetaRow, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 4) })
        addView(heroBox, LayoutParams(-1, 0, 1f))

        rangeDivider = View(context)
        addView(rangeDivider, LayoutParams(-1, vDpInt(context, 1)).apply { bottomMargin = vDpInt(context, 8) })

        val statsRow1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        val odoCol = LinearLayout(context).apply { orientation = VERTICAL }
        odoLabel = vText(context, "总里程", 11f, false)
        odoVal = vText(context, "-- km", 15f, true)
        odoCol.addView(odoLabel)
        odoCol.addView(odoVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })

        val avgCol = LinearLayout(context).apply { orientation = VERTICAL }
        avgLabel = vText(context, "平均油耗", 11f, false)
        avgVal = vText(context, "-- L/100km", 15f, true)
        avgCol.addView(avgLabel)
        avgCol.addView(avgVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })
        statsRow1.addView(odoCol, LayoutParams(0, -2, 1f))
        statsRow1.addView(avgCol, LayoutParams(0, -2, 1f))
        addView(statsRow1, LayoutParams(-1, -2))

        val statsRow2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        val speedCol = LinearLayout(context).apply { orientation = VERTICAL }
        speedLabel = vText(context, "实时车速", 11f, false)
        speedVal = vText(context, "0 km/h", 15f, true)
        speedCol.addView(speedLabel)
        speedCol.addView(speedVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })

        val altCol = LinearLayout(context).apply { orientation = VERTICAL }
        altLabel = vText(context, "当前海拔", 11f, false)
        altVal = vText(context, "--", 15f, true)
        altCol.addView(altLabel)
        altCol.addView(altVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })
        statsRow2.addView(speedCol, LayoutParams(0, -2, 1f))
        statsRow2.addView(altCol, LayoutParams(0, -2, 1f))
        addView(statsRow2, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 8) })

        applyTheme()
        render(latestInfo)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OemCardEnhancer.addVehicleInfoListener(infoListener)
        runCatching { AltitudeDesk.start(context.applicationContext) }
        refreshTheme()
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

    fun refreshTheme() {
        val nowNight = isNightConfig(context)
        if (nowNight != night) {
            night = nowNight
            applyTheme()
            render(latestInfo)
        }
    }

    private fun pal(): VehPalette = if (night) VehPalette.NIGHT else VehPalette.DAY

    private fun applyTheme() {
        val p = pal()
        background = vCardBg(context, p.cardBg, p.border, vDp(context, 16))
        rangeTitle.setTextColor(p.textMain)
        maintBadge.setTextColor(p.textSub)
        rangeNum.setTextColor(p.accent)
        rangeUnit.setTextColor(p.textSub)
        fuelProgress.progressDrawable?.setTint(p.accent)
        fuelLitersText.setTextColor(p.textSub)
        fuelPctText.setTextColor(p.textMain)
        rangeDivider.setBackgroundColor(p.divider)
        odoLabel.setTextColor(p.textSub)
        odoVal.setTextColor(p.textMain)
        avgLabel.setTextColor(p.textSub)
        avgVal.setTextColor(p.textMain)
        speedLabel.setTextColor(p.textSub)
        speedVal.setTextColor(p.textMain)
        altLabel.setTextColor(p.textSub)
        altVal.setTextColor(p.textMain)
    }

    private fun render(info: VehicleInfo) {
        rangeNum.text = if (info.rangeKm >= 0) info.rangeKm.toString() else "--"
        val pct = info.fuelPercent?.coerceIn(0, 100)
        fuelProgress.progress = pct ?: 0
        fuelPctText.text = if (pct != null) "$pct%" else "--%"
        fuelLitersText.text = when {
            info.fuelLiters != null -> String.format(Locale.US, "剩余油量 %.1f L", info.fuelLiters)
            pct != null -> "燃油余量"
            else -> "剩余油量 --"
        }
        maintBadge.text = info.maintenanceKm?.takeIf { it > 0 }?.let {
            String.format(Locale.US, "保养余 %,d km", it)
        } ?: "保养 --"
        odoVal.text = if (info.odometerKm > 0) String.format(Locale.US, "%,d km", info.odometerKm) else "-- km"
        avgVal.text = info.avgFuelConsumption?.takeIf { it > 0.0 }?.let {
            String.format(Locale.US, "%.1f L/100km", it)
        } ?: "-- L/100km"
        speedVal.text = "${info.speedKmh.coerceAtLeast(0)} km/h"
        altVal.text = runCatching { AltitudeDesk.text() }.getOrDefault("--")
    }
}

// ============================================================================
// 3. 独立 1×1 / 1×2 桌面卡片：车内环境与车控
// ============================================================================

class OemCabinControlWidgetCard(
    context: Context,
    initialNight: Boolean,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
    private var latestHvac: HvacState = runCatching { VehicleController.state }.getOrDefault(HvacState())

    private val envTitle: TextView
    private val batteryBadge: TextView
    private val pmTile: LinearLayout
    private val pmLabel: TextView
    private val pmVal: TextView
    private val aqiTile: LinearLayout
    private val aqiLabel: TextView
    private val aqiVal: TextView
    private val hvacTile: LinearLayout
    private val hvacLabel: TextView
    private val hvacVal: TextView
    private val btnVentD: TextView
    private val btnHeatD: TextView
    private val btnVentP: TextView
    private val btnHeatP: TextView
    private val btnMaxFan: TextView
    private val btnCirc: TextView

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { renderInfo(info) }
    }
    private val hvacObserver: (HvacState) -> Unit = { state ->
        latestHvac = state
        post { renderHvac(state) }
    }

    init {
        orientation = VERTICAL
        setPadding(vDpInt(context, 22), vDpInt(context, 16), vDpInt(context, 22), vDpInt(context, 16))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        envTitle = vText(context, "车内环境与车控", 18f, true)
        batteryBadge = vText(context, "电瓶 --", 12f, true).apply { gravity = Gravity.END }
        header.addView(envTitle, LayoutParams(0, -2, 1f))
        header.addView(batteryBadge)
        addView(header, LayoutParams(-1, -2))

        val airRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        pmTile = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(vDpInt(context, 12), vDpInt(context, 9), vDpInt(context, 12), vDpInt(context, 9))
        }
        pmLabel = vText(context, "PM2.5", 11f, false)
        pmVal = vText(context, "--", 15f, true).apply { maxLines = 1 }
        pmTile.addView(pmLabel)
        pmTile.addView(pmVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })

        aqiTile = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(vDpInt(context, 12), vDpInt(context, 9), vDpInt(context, 12), vDpInt(context, 9))
        }
        aqiLabel = vText(context, "空气 AQI", 11f, false)
        aqiVal = vText(context, "--", 15f, true).apply { maxLines = 1 }
        aqiTile.addView(aqiLabel)
        aqiTile.addView(aqiVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })

        hvacTile = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(vDpInt(context, 12), vDpInt(context, 9), vDpInt(context, 12), vDpInt(context, 9))
        }
        hvacLabel = vText(context, "空调状态", 11f, false)
        hvacVal = vText(context, "已关闭", 15f, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        hvacTile.addView(hvacLabel)
        hvacTile.addView(hvacVal, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 2) })

        val aGap = vDpInt(context, 8)
        airRow.addView(pmTile, LayoutParams(0, -2, 1f).apply { rightMargin = aGap })
        airRow.addView(aqiTile, LayoutParams(0, -2, 1f).apply { rightMargin = aGap })
        airRow.addView(hvacTile, LayoutParams(0, -2, 1.15f))
        addView(airRow, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 12) })

        val ctrlWrap = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.BOTTOM
        }
        val cRow1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        val cRow2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        btnVentD = miniChip("主驾通风") { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false) }
        btnHeatD = miniChip("主驾加热") { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true) }
        btnVentP = miniChip("副驾通风") { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, false) }
        btnHeatP = miniChip("副驾加热") { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, true) }
        btnMaxFan = miniChip("最大风挡") { VehicleController.toggleMaxFan() }
        btnCirc = miniChip("外循环") { VehicleController.toggleCirculation() }

        val cGap = vDpInt(context, 8)
        cRow1.addView(btnVentD, LayoutParams(0, vDpInt(context, 46), 1f).apply { rightMargin = cGap })
        cRow1.addView(btnHeatD, LayoutParams(0, vDpInt(context, 46), 1f).apply { rightMargin = cGap })
        cRow1.addView(btnVentP, LayoutParams(0, vDpInt(context, 46), 1f))

        cRow2.addView(btnHeatP, LayoutParams(0, vDpInt(context, 46), 1f).apply { rightMargin = cGap })
        cRow2.addView(btnMaxFan, LayoutParams(0, vDpInt(context, 46), 1f).apply { rightMargin = cGap })
        cRow2.addView(btnCirc, LayoutParams(0, vDpInt(context, 46), 1f))

        ctrlWrap.addView(cRow1, LayoutParams(-1, -2))
        ctrlWrap.addView(cRow2, LayoutParams(-1, -2).apply { topMargin = vDpInt(context, 8) })
        addView(ctrlWrap, LayoutParams(-1, 0, 1f).apply { topMargin = vDpInt(context, 12) })

        applyTheme()
        renderInfo(latestInfo)
        renderHvac(latestHvac)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        OemCardEnhancer.addVehicleInfoListener(infoListener)
        VehicleController.addObserver(hvacObserver)
        refreshTheme()
        latestInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
        latestHvac = runCatching { VehicleController.state }.getOrDefault(HvacState())
        renderInfo(latestInfo)
        renderHvac(latestHvac)
    }

    override fun onDetachedFromWindow() {
        OemCardEnhancer.removeVehicleInfoListener(infoListener)
        VehicleController.removeObserver(hvacObserver)
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    fun refreshTheme() {
        val nowNight = isNightConfig(context)
        if (nowNight != night) {
            night = nowNight
            applyTheme()
            renderInfo(latestInfo)
            renderHvac(latestHvac)
        }
    }

    private fun pal(): VehPalette = if (night) VehPalette.NIGHT else VehPalette.DAY

    private fun applyTheme() {
        val p = pal()
        background = vCardBg(context, p.cardBg, p.border, vDp(context, 16))
        envTitle.setTextColor(p.textMain)
        batteryBadge.setTextColor(p.accent)
        pmTile.background = vPillBg(p.softBg, vDp(context, 12))
        pmLabel.setTextColor(p.textSub)
        pmVal.setTextColor(p.textMain)
        aqiTile.background = vPillBg(p.softBg, vDp(context, 12))
        aqiLabel.setTextColor(p.textSub)
        aqiVal.setTextColor(p.textMain)
        hvacTile.background = vPillBg(p.softBg, vDp(context, 12))
        hvacLabel.setTextColor(p.textSub)
        hvacVal.setTextColor(p.textMain)
    }

    private fun renderInfo(info: VehicleInfo) {
        val p = pal()
        batteryBadge.text = when {
            info.batteryVoltage != null && info.batteryVoltage > 0f -> {
                val ok = info.batteryVoltage >= 11.8f && info.batteryEnergyLevel != BatteryVoltageProbe.ENERGY_LEVEL_LOW
                batteryBadge.setTextColor(if (ok) p.accent else p.warn)
                String.format(Locale.US, "电瓶 %.1fV · %s", info.batteryVoltage, if (ok) "正常" else "偏低")
            }
            info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW -> {
                batteryBadge.setTextColor(p.warn)
                "电瓶电量偏低"
            }
            info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> {
                batteryBadge.setTextColor(p.accent)
                "电瓶正常"
            }
            else -> {
                batteryBadge.setTextColor(p.textSub)
                "电瓶待读取"
            }
        }
        val pm = info.pm25Indoor
        if (pm != null && pm > 0) {
            val grade = when { pm <= 35 -> "优"; pm <= 75 -> "良"; else -> "中" }
            pmVal.text = "$pm · $grade"
            pmVal.setTextColor(if (pm <= 75) p.accent else p.warn)
        } else {
            pmVal.text = "--"
            pmVal.setTextColor(p.textMain)
        }
        val aqi = info.aqiIndoor
        if (aqi != null && aqi > 0) {
            val grade = when { aqi <= 50 -> "清新"; aqi <= 100 -> "良"; else -> "一般" }
            aqiVal.text = "$aqi · $grade"
            aqiVal.setTextColor(if (aqi <= 100) p.accent else p.warn)
        } else {
            aqiVal.text = "--"
            aqiVal.setTextColor(p.textMain)
        }
    }

    private fun renderHvac(s: HvacState) {
        val p = pal()
        if (s.power) {
            val fanStr = if (s.fanAuto) "自动" else "风${s.fanLevel}"
            hvacVal.text = String.format(Locale.US, "%.1f° · %s", s.tempDriver, fanStr)
            hvacVal.setTextColor(p.accent)
        } else {
            hvacVal.text = "已关闭"
            hvacVal.setTextColor(p.textSub)
        }
        styleChip(btnVentD, p, s.seatVentDriver > 0, if (s.seatVentDriver > 0) "主驾通风 ${s.seatVentDriver}" else "主驾通风")
        styleChip(btnHeatD, p, s.seatHeatDriver > 0, if (s.seatHeatDriver > 0) "主驾加热 ${s.seatHeatDriver}" else "主驾加热")
        styleChip(btnVentP, p, s.seatVentPassenger > 0, if (s.seatVentPassenger > 0) "副驾通风 ${s.seatVentPassenger}" else "副驾通风")
        styleChip(btnHeatP, p, s.seatHeatPassenger > 0, if (s.seatHeatPassenger > 0) "副驾加热 ${s.seatHeatPassenger}" else "副驾加热")
        styleChip(btnMaxFan, p, s.fanLevel >= 7, "最大风挡")
        val isInner = s.circulation == 0
        styleChip(btnCirc, p, isInner, if (isInner) "内循环" else "外循环")
    }

    private fun miniChip(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_PX, vSp(context, 13f))
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun styleChip(v: TextView, p: VehPalette, active: Boolean, label: String) {
        v.text = label
        if (active) {
            v.background = vCardBg(context, p.accentSoft, p.accent, vDp(context, 10))
            v.setTextColor(p.accent)
        } else {
            v.background = vCardBg(context, p.softBg, p.border, vDp(context, 10))
            v.setTextColor(p.textMain)
        }
    }
}
