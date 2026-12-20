package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo
import java.util.Locale

// ============================================================================
// 1. 独立 2×2 桌面卡片：车辆状态（统一磨砂玻璃 + 全套矢量图标 + 真实 3D 俯视车模）
// ============================================================================

class OemVehicleStateWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val onOpenVehicleDetail: () -> Unit,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val headerBadge: OemHeaderBadge
    private val statusTitle: TextView
    private val gearPill: TextView
    private val modePill: TextView
    private val extTempIcon: OemIconView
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
    private val btnVentAll: ActionIconBtn
    private val btnCloseAll: ActionIconBtn
    private val btnDetail: ActionIconBtn

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { render(info) }
    }

    init {
        orientation = VERTICAL
        setPadding(oemDpInt(context, 22), oemDpInt(context, 16), oemDpInt(context, 22), oemDpInt(context, 16))

        // 顶栏：汽车徽章 + 标题 + 档位/模式胶囊 + 车外温度/门盖
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBadge = OemHeaderBadge(context, OemIcon.CAR, sizeDp = 40, iconDp = 24)
        statusTitle = oemText(context, "车辆状态", 32f, bold = true)
        gearPill = oemText(context, "P 档 · 驻车中", 21f, bold = true).apply {
            setPadding(oemDpInt(context, 16), oemDpInt(context, 7), oemDpInt(context, 16), oemDpInt(context, 7))
        }
        modePill = oemText(context, "舒适模式", 21f, bold = true).apply {
            setPadding(oemDpInt(context, 16), oemDpInt(context, 7), oemDpInt(context, 16), oemDpInt(context, 7))
        }
        extTempIcon = OemIconView(context, OemIcon.THERMOMETER)
        extTempAndDoorText = oemText(context, "车外 --°C · 四门两盖已关闭", 21f, bold = true).apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(headerBadge)
        header.addView(statusTitle, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 12) })
        header.addView(gearPill, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 12) })
        header.addView(modePill, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 8) })
        val rightMeta = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(extTempIcon, LayoutParams(oemDpInt(context, 22), oemDpInt(context, 22)))
            addView(extTempAndDoorText, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 6) })
        }
        header.addView(rightMeta, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
        addView(header, LayoutParams(-1, -2))

        // 中部三栏：左胎压门盖 + 中央真实车模 + 右胎压门盖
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
            setPadding(oemDpInt(context, 16), oemDpInt(context, 10), oemDpInt(context, 16), oemDpInt(context, 10))
        }
        doorLfRow = DoorRow(context, "主驾门")
        doorLrRow = DoorRow(context, "左后门")
        doorHoodRow = DoorRow(context, "前机盖")
        doorLeftBox.addView(doorLfRow, LayoutParams(-1, -2))
        doorLeftBox.addView(doorLrRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })
        doorLeftBox.addView(doorHoodRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })

        leftCol.addView(tireFl, LayoutParams(-1, -2).apply { bottomMargin = oemDpInt(context, 8) })
        leftCol.addView(tireRl, LayoutParams(-1, -2).apply { bottomMargin = oemDpInt(context, 8) })
        leftCol.addView(doorLeftBox, LayoutParams(-1, -2))

        val centerCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
        }
        carView = RealTopDownCarView(context).apply {
            isClickable = true
            setOnClickListener { onOpenVehicleDetail() }
        }
        carSubStatus = oemText(context, "车况实时同步", 19f, bold = false).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        centerCol.addView(carView, LayoutParams(-1, 0, 1f))
        centerCol.addView(carSubStatus, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 4) })

        val rightCol = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tireFr = TireBadge(context, "右前轮", alignEnd = true)
        tireRr = TireBadge(context, "右后轮", alignEnd = true)
        doorRightBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(oemDpInt(context, 16), oemDpInt(context, 10), oemDpInt(context, 16), oemDpInt(context, 10))
        }
        doorRfRow = DoorRow(context, "副驾门")
        doorRrRow = DoorRow(context, "右后门")
        doorTrunkRow = DoorRow(context, "后备箱")
        doorRightBox.addView(doorRfRow, LayoutParams(-1, -2))
        doorRightBox.addView(doorRrRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })
        doorRightBox.addView(doorTrunkRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })

        rightCol.addView(tireFr, LayoutParams(-1, -2).apply { bottomMargin = oemDpInt(context, 8) })
        rightCol.addView(tireRr, LayoutParams(-1, -2).apply { bottomMargin = oemDpInt(context, 8) })
        rightCol.addView(doorRightBox, LayoutParams(-1, -2))

        stageRow.addView(leftCol, LayoutParams(0, -1, 1.12f))
        stageRow.addView(centerCol, LayoutParams(0, -1, 0.96f).apply {
            leftMargin = oemDpInt(context, 10)
            rightMargin = oemDpInt(context, 10)
        })
        stageRow.addView(rightCol, LayoutParams(0, -1, 1.12f))
        addView(stageRow, LayoutParams(-1, 0, 1f).apply {
            topMargin = oemDpInt(context, 8)
            bottomMargin = oemDpInt(context, 8)
        })

        // 6 项带图标传感器条
        val sensorRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        sensorIgnition = SensorPill(context, OemIcon.BOLT, "电源")
        sensorBattery = SensorPill(context, OemIcon.BATTERY, "蓄电池")
        sensorOil = SensorPill(context, OemIcon.OIL, "机油")
        sensorBrake = SensorPill(context, OemIcon.BRAKE, "制动液")
        sensorCoolant = SensorPill(context, OemIcon.THERMOMETER, "冷却液")
        sensorFuelWarn = SensorPill(context, OemIcon.FUEL, "油量告警")
        val sGap = oemDpInt(context, 8)
        sensorRow.addView(sensorIgnition, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorBattery, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorOil, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorBrake, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorCoolant, LayoutParams(0, -2, 1f).apply { rightMargin = sGap })
        sensorRow.addView(sensorFuelWarn, LayoutParams(0, -2, 1f))
        addView(sensorRow, LayoutParams(-1, -2).apply { bottomMargin = oemDpInt(context, 10) })

        statusDivider = View(context)
        addView(statusDivider, LayoutParams(-1, oemDpInt(context, 1)).apply { bottomMargin = oemDpInt(context, 10) })

        // 底部 3 个带图标快捷按钮
        val quickRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        btnVentAll = ActionIconBtn(context, OemIcon.WINDOW_DOWN, "一键透气") {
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
        btnCloseAll = ActionIconBtn(context, OemIcon.WINDOW_UP, "一键关窗") {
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
        btnDetail = ActionIconBtn(context, OemIcon.GAUGE, "完整车况") { onOpenVehicleDetail() }

        val qGap = oemDpInt(context, 12)
        quickRow.addView(btnVentAll, LayoutParams(0, oemDpInt(context, 62), 1f).apply { rightMargin = qGap })
        quickRow.addView(btnCloseAll, LayoutParams(0, oemDpInt(context, 62), 1f).apply { rightMargin = qGap })
        quickRow.addView(btnDetail, LayoutParams(0, oemDpInt(context, 62), 1f))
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
        val nowNight = oemIsNight(context)
        if (nowNight != night) {
            night = nowNight
            applyTheme()
            render(latestInfo)
        }
        carView.refreshModel()
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
        headerBadge.applyPalette(p)
        statusTitle.setTextColor(p.textMain)
        gearPill.setTextColor(p.accent)
        gearPill.background = oemCardBg(context, p.accentSoft, p.accentBorder, oemDp(context, 14))
        modePill.setTextColor(p.textSub)
        modePill.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 14))
        extTempIcon.setColor(p.accent)
        tireFl.applyTheme(p)
        tireFr.applyTheme(p)
        tireRl.applyTheme(p)
        tireRr.applyTheme(p)
        doorLeftBox.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
        doorRightBox.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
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
        btnVentAll.applyStyle(p, active = false, iconColor = p.cool)
        btnCloseAll.applyStyle(p, active = false, iconColor = p.accent)
        btnDetail.applyStyle(p, active = false, iconColor = p.accent)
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
            extTempAndDoorText.setTextColor(p.warm)
        }

        val tires = info.tires
        tireFl.bind(tires.getOrNull(0) ?: Float.NaN, p)
        tireFr.bind(tires.getOrNull(1) ?: Float.NaN, p)
        tireRl.bind(tires.getOrNull(2) ?: Float.NaN, p)
        tireRr.bind(tires.getOrNull(3) ?: Float.NaN, p)

        val d = info.doorsClosed
        // 仅在整体全关或完全没有逐门明细时才回落 doorsAllClosed；
        // 避免单门（如主驾门）打开导致 doorsAllClosed=false 时把未知（null）的其余门位也误标为未关。
        val hasAnyPerDoor = d?.any { it != null } == true
        val doorFallback = if (info.doorsAllClosed == true || !hasAnyPerDoor) info.doorsAllClosed else null
        doorLfRow.bind(d?.getOrNull(0) ?: doorFallback, p)
        doorRfRow.bind(d?.getOrNull(1) ?: doorFallback, p)
        doorLrRow.bind(d?.getOrNull(2) ?: doorFallback, p)
        doorRrRow.bind(d?.getOrNull(3) ?: doorFallback, p)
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
            when {
                info.batteryVoltage != null && info.batteryVoltage > 0f ->
                    String.format(Locale.US, "%.1fV", info.batteryVoltage)
                info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> "正常"
                info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW -> "偏低"
                else -> "--"
            },
            when {
                info.batteryVoltage != null && info.batteryVoltage > 0f -> {
                    val ok = info.batteryVoltage >= 11.8f && info.batteryEnergyLevel != BatteryVoltageProbe.ENERGY_LEVEL_LOW
                    if (ok) p.accent else p.warm
                }
                info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> p.accent
                info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW -> p.warm
                else -> p.textSub
            },
            p,
            alert = info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW ||
                (info.batteryVoltage != null && info.batteryVoltage > 0f && info.batteryVoltage < 11.8f),
        )
        sensorOil.bind(
            AdaptapiSensors.oilLevelLabel(info.oilLevelEvent),
            when (info.oilLevelEvent) {
                AdaptapiSensors.OIL_LEVEL_OK -> p.accent
                AdaptapiSensors.OIL_LEVEL_LOW1, AdaptapiSensors.OIL_LEVEL_HIGH -> p.warm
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
                AdaptapiSensors.WARN_ACTIVE -> p.warm
                else -> p.textSub
            },
            p,
            alert = info.fuelLowWarnEvent == AdaptapiSensors.WARN_ACTIVE,
        )
    }

    private inner class ActionIconBtn(
        ctx: Context,
        icon: OemIcon,
        label: String,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val textView = oemText(ctx, label, 23f, bold = true)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { onClick() }
            val iSz = oemDpInt(ctx, 26)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(textView, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 8) })
        }

        fun applyStyle(p: OemGlassPalette, active: Boolean, iconColor: Int) {
            if (active) {
                background = oemCardBg(context, p.accentSoft, p.accentBorder, oemDp(context, 12))
                iconView.setColor(p.accent)
                textView.setTextColor(p.accent)
            } else {
                background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
                iconView.setColor(iconColor)
                textView.setTextColor(p.textMain)
            }
        }
    }

    private inner class TireBadge(ctx: Context, title: String, alignEnd: Boolean) : LinearLayout(ctx) {
        private val tireIcon = OemIconView(ctx, OemIcon.TIRE)
        private val nameView = oemText(ctx, title, 21f, true)
        private val pressureView = oemText(ctx, "-- kPa", 36f, true)
        private val stateView = oemText(ctx, "待读取", 19f, true)

        init {
            orientation = VERTICAL
            gravity = if (alignEnd) Gravity.END else Gravity.START
            setPadding(oemDpInt(ctx, 16), oemDpInt(ctx, 8), oemDpInt(ctx, 16), oemDpInt(ctx, 8))

            val topRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iSz = oemDpInt(ctx, 20)
            if (alignEnd) {
                topRow.addView(stateView)
                topRow.addView(View(ctx), LayoutParams(0, 1, 1f))
                topRow.addView(nameView)
                topRow.addView(tireIcon, LayoutParams(iSz, iSz).apply { leftMargin = oemDpInt(ctx, 6) })
            } else {
                topRow.addView(tireIcon, LayoutParams(iSz, iSz).apply { rightMargin = oemDpInt(ctx, 6) })
                topRow.addView(nameView)
                topRow.addView(View(ctx), LayoutParams(0, 1, 1f))
                topRow.addView(stateView)
            }
            addView(topRow, LayoutParams(-1, -2))
            addView(pressureView, LayoutParams(-2, -2).apply { topMargin = oemDpInt(ctx, 4) })
        }

        private var lastBgState: Int = -1
        private var lastPalette: OemGlassPalette? = null

        fun applyTheme(p: OemGlassPalette) {
            lastPalette = p
            lastBgState = 0
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            tireIcon.setColor(p.accent)
            nameView.setTextColor(p.textSub)
            pressureView.setTextColor(p.textMain)
            stateView.setTextColor(p.accent)
        }

        fun bind(kpa: Float, p: OemGlassPalette) {
            if (kpa.isNaN() || kpa <= 1f) {
                if (lastBgState != 0 || lastPalette !== p) {
                    lastBgState = 0
                    lastPalette = p
                    background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
                }
                tireIcon.setColor(p.accent)
                if (pressureView.text != "-- kPa") pressureView.text = "-- kPa"
                pressureView.setTextColor(p.textMain)
                if (stateView.text != "待读取") stateView.text = "待读取"
                stateView.setTextColor(p.textSub)
                return
            }
            val v = kpa.toInt()
            val pText = "$v kPa"
            if (pressureView.text != pText) pressureView.text = pText
            val abnormal = v < 200 || v > 290
            val nextBg = if (abnormal) 1 else 0
            if (nextBg != lastBgState || lastPalette !== p) {
                lastBgState = nextBg
                lastPalette = p
                background = if (abnormal) {
                    oemCardBg(context, p.warmSoft, p.warmBorder, oemDp(context, 12))
                } else {
                    oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
                }
            }
            if (abnormal) {
                tireIcon.setColor(p.warm)
                pressureView.setTextColor(p.warm)
                val sText = if (v < 200) "偏低" else "偏高"
                if (stateView.text != sText) stateView.text = sText
                stateView.setTextColor(p.warm)
            } else {
                tireIcon.setColor(p.accent)
                pressureView.setTextColor(p.textMain)
                if (stateView.text != "正常") stateView.text = "正常"
                stateView.setTextColor(p.accent)
            }
        }
    }

    private inner class DoorRow(ctx: Context, label: String) : LinearLayout(ctx) {
        private val nameView = oemText(ctx, label, 21f, true)
        private val valView = oemText(ctx, "--", 21f, true).apply { gravity = Gravity.END }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(nameView, LayoutParams(0, -2, 1f))
            addView(valView)
        }

        fun applyTheme(p: OemGlassPalette) {
            nameView.setTextColor(p.textSub)
            valView.setTextColor(p.textSub)
        }

        fun bind(closed: Boolean?, p: OemGlassPalette) {
            when (closed) {
                true -> { valView.text = "● 已关"; valView.setTextColor(p.accent) }
                false -> { valView.text = "● 未关"; valView.setTextColor(p.warm) }
                null -> { valView.text = "--"; valView.setTextColor(p.textSub) }
            }
        }
    }

    private inner class SensorPill(ctx: Context, icon: OemIcon, label: String) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val labelView = oemText(ctx, label, 19f, true).apply { gravity = Gravity.CENTER; maxLines = 1 }
        private val valueView = oemText(ctx, "--", 23f, true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(oemDpInt(ctx, 6), oemDpInt(ctx, 8), oemDpInt(ctx, 6), oemDpInt(ctx, 8))
            val topRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                val iSz = oemDpInt(ctx, 18)
                addView(iconView, LayoutParams(iSz, iSz))
                addView(labelView, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 4) })
            }
            addView(topRow)
            addView(valueView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 3) })
        }

        private var lastAlert: Boolean? = null
        private var lastAlertColor: Int = 0
        private var lastPalette: OemGlassPalette? = null

        fun applyTheme(p: OemGlassPalette) {
            lastPalette = p
            lastAlert = false
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
            iconView.setColor(p.accent)
            labelView.setTextColor(p.textSub)
            valueView.setTextColor(p.textSub)
        }

        fun bind(value: String, color: Int, p: OemGlassPalette, alert: Boolean) {
            if (valueView.text != value) valueView.text = value
            valueView.setTextColor(color)
            iconView.setColor(if (alert) color else p.accent)
            if (lastAlert != alert || (alert && lastAlertColor != color) || lastPalette !== p) {
                lastAlert = alert
                lastAlertColor = color
                lastPalette = p
                background = if (alert) {
                    oemCardBg(context, p.warmSoft, color, oemDp(context, 10))
                } else {
                    oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
                }
            }
        }
    }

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
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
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
            dstRect.set(width * 0.04f, height * 0.02f, width * 0.96f, height * 0.98f)
            if (car3d.paint(canvas, context, Car3dAssets.VIEW_TOP, dstRect, fit = true)) return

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
// 2. 独立 1×1 / 1×2 桌面卡片：续航与能耗（统一磨砂玻璃 + 图标 + 1×2 行程扩展）
// ============================================================================

class OemRangeEnergyWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = true,
    private val onOpenDetail: () -> Unit,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()

    private val headerBadge: OemHeaderBadge
    private val rangeTitle: TextView
    private val maintIcon: OemIconView
    private val maintBadge: TextView
    private val heroCard: LinearLayout
    private val rangeNum: TextView
    private val rangeUnit: TextView
    private val fuelProgress: OemPillProgressBar
    private val fuelLitersText: TextView
    private val fuelPctText: TextView
    private val odoTile: StatTile
    private val avgTile: StatTile
    private val speedTile: StatTile
    private val altTile: StatTile
    private var tripStripBox: LinearLayout? = null
    private var tripStripLabel: TextView? = null
    private var tripStripVal: TextView? = null

    private val infoListener: (VehicleInfo) -> Unit = { info ->
        latestInfo = info
        post { render(info) }
    }

    init {
        orientation = VERTICAL
        setPadding(oemDpInt(context, 18), oemDpInt(context, 14), oemDpInt(context, 18), oemDpInt(context, 14))
        isClickable = true
        setOnClickListener { onOpenDetail() }

        // 顶栏
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBadge = OemHeaderBadge(context, OemIcon.FUEL, sizeDp = if (compact) 32 else 36, iconDp = if (compact) 19 else 22)
        rangeTitle = oemText(context, "续航与能耗", if (compact) 25f else 28f, true)
        maintIcon = OemIconView(context, OemIcon.WRENCH)
        maintBadge = oemText(context, "保养 --", if (compact) 18f else 19f, true)
        header.addView(headerBadge)
        header.addView(rangeTitle, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
        val maintWrap = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(maintIcon, LayoutParams(oemDpInt(context, 18), oemDpInt(context, 18)))
            addView(maintBadge, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 5) })
        }
        header.addView(maintWrap)
        addView(header, LayoutParams(-1, -2))

        // 主续航区
        heroCard = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            if (!compact) {
                setPadding(oemDpInt(context, 18), oemDpInt(context, 16), oemDpInt(context, 18), oemDpInt(context, 16))
            }
        }
        val rangeLine = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        rangeNum = oemText(context, "--", if (compact) 62f else 72f, true)
        rangeUnit = oemText(context, if (compact) "km 续航" else "km 表显续航", if (compact) 22f else 24f, true)
        rangeLine.addView(rangeNum)
        rangeLine.addView(rangeUnit, LayoutParams(-2, -2).apply {
            leftMargin = oemDpInt(context, 10)
            bottomMargin = oemDpInt(context, 9)
        })
        heroCard.addView(rangeLine, LayoutParams(-1, -2))

        fuelProgress = OemPillProgressBar(context).apply {
            max = 100
            progress = 0
        }
        heroCard.addView(fuelProgress, LayoutParams(-1, oemDpInt(context, 10)).apply { topMargin = oemDpInt(context, 8) })

        val fuelMetaRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        fuelLitersText = oemText(context, "剩余油量 --", 20f, true)
        fuelPctText = oemText(context, "--%", 21f, true).apply { gravity = Gravity.END }
        fuelMetaRow.addView(fuelLitersText, LayoutParams(0, -2, 1f))
        fuelMetaRow.addView(fuelPctText)
        heroCard.addView(fuelMetaRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 4) })

        if (compact) {
            addView(heroCard, LayoutParams(-1, 0, 1f))
        } else {
            addView(heroCard, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 14) })
        }

        // 2×2 带图标数据格
        val gap = oemDpInt(context, if (compact) 8 else 12)
        odoTile = StatTile(context, OemIcon.GAUGE, "总里程", compact)
        avgTile = StatTile(context, OemIcon.DROPLET, "平均油耗", compact)
        speedTile = StatTile(context, OemIcon.BOLT, "实时车速", compact)
        altTile = StatTile(context, OemIcon.MOUNTAIN, "当前海拔", compact)

        val row1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(odoTile, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            addView(avgTile, LayoutParams(0, -1, 1f))
        }
        val row2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            addView(speedTile, LayoutParams(0, -1, 1f).apply { rightMargin = gap })
            addView(altTile, LayoutParams(0, -1, 1f))
        }

        if (compact) {
            addView(row1, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })
            addView(row2, LayoutParams(-1, -2).apply { topMargin = gap })
        } else {
            addView(row1, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 14) })
            addView(row2, LayoutParams(-1, 0, 1f).apply { topMargin = gap })

            tripStripLabel = oemText(context, "本次行程", 18f, true)
            tripStripVal = oemText(context, "-- km · -- 分钟 · -- L", 19f, true).apply {
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            tripStripBox = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(oemDpInt(context, 16), oemDpInt(context, 14), oemDpInt(context, 16), oemDpInt(context, 14))
                addView(tripStripLabel)
                addView(tripStripVal, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
            }
            addView(tripStripBox, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 12) })
        }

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
        val nowNight = oemIsNight(context)
        if (nowNight != night) {
            night = nowNight
            applyTheme()
            render(latestInfo)
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
        headerBadge.applyPalette(p)
        rangeTitle.setTextColor(p.textMain)
        maintIcon.setColor(p.accent)
        maintBadge.setTextColor(p.textSub)
        if (!compact) {
            heroCard.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 14))
        }
        rangeNum.setTextColor(p.accent)
        rangeUnit.setTextColor(p.textSub)
        fuelProgress.setColors(if (night) 0x26FFFFFF else 0x1A0F172A, p.accent)
        fuelLitersText.setTextColor(p.textSub)
        fuelPctText.setTextColor(p.textMain)
        odoTile.applyTheme(p, p.accent)
        avgTile.applyTheme(p, p.warm)
        speedTile.applyTheme(p, p.cool)
        altTile.applyTheme(p, p.accent)
        tripStripBox?.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
        tripStripLabel?.setTextColor(p.textSub)
        tripStripVal?.setTextColor(p.textMain)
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
        odoTile.setValue(if (info.odometerKm > 0) String.format(Locale.US, "%,d km", info.odometerKm) else "-- km")
        avgTile.setValue(
            info.avgFuelConsumption?.takeIf { it > 0.0 }?.let {
                String.format(Locale.US, "%.1f L/100", it)
            } ?: "-- L/100",
        )
        speedTile.setValue("${info.speedKmh.coerceAtLeast(0)} km/h")
        altTile.setValue(runCatching { AltitudeDesk.text() }.getOrDefault("--"))

        if (!compact) {
            val km = info.tripKm?.let { String.format(Locale.US, "%.1f km", it) } ?: "-- km"
            val min = info.tripDurationMs?.let { "${(it / 60_000L).toInt()}分" } ?: "--分"
            val fuel = info.tripFuelConsumption?.let { String.format(Locale.US, "%.1f L", it) } ?: "-- L"
            tripStripVal?.text = "$km · $min · $fuel"
        }
    }

    private inner class StatTile(
        ctx: Context,
        icon: OemIcon,
        label: String,
        compact: Boolean,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val labelView = oemText(ctx, label, if (compact) 17f else 19f, false)
        private val valView = oemText(ctx, "--", if (compact) 24f else 28f, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            val ph = oemDpInt(ctx, if (compact) 12 else 16)
            val pv = oemDpInt(ctx, if (compact) 7 else 14)
            setPadding(ph, pv, ph, pv)
            val top = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val iSz = oemDpInt(ctx, if (compact) 18 else 22)
                addView(iconView, LayoutParams(iSz, iSz))
                addView(labelView, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 6) })
            }
            addView(top)
            addView(valView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, if (compact) 2 else 6) })
        }

        fun applyTheme(p: OemGlassPalette, iconColor: Int) {
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            iconView.setColor(iconColor)
            labelView.setTextColor(p.textSub)
            valView.setTextColor(p.textMain)
        }

        fun setValue(v: String) {
            valView.text = v
        }
    }
}

// ============================================================================
// 3. 独立 1×1 / 1×2 桌面卡片：车内环境与车控（统一磨砂玻璃 + 图标 + 1×2 温控扩展）
// ============================================================================

class OemCabinControlWidgetCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = true,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private var latestInfo: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
    private var latestHvac: HvacState = runCatching { VehicleController.state }.getOrDefault(HvacState())

    private val headerBadge: OemHeaderBadge
    private val envTitle: TextView
    private val batteryIcon: OemIconView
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

    // 1x2 扩展：双区温度调节条
    private var driverTempRow: TempStepperRow? = null
    private var passTempRow: TempStepperRow? = null

    private val btnVentD: IconChipBtn
    private val btnHeatD: IconChipBtn
    private val btnVentP: IconChipBtn
    private val btnHeatP: IconChipBtn
    private val btnMaxFan: IconChipBtn
    private val btnCirc: IconChipBtn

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
        setPadding(oemDpInt(context, 18), oemDpInt(context, 14), oemDpInt(context, 18), oemDpInt(context, 14))

        // 顶栏
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBadge = OemHeaderBadge(context, OemIcon.WIND, sizeDp = if (compact) 32 else 36, iconDp = if (compact) 19 else 22)
        envTitle = oemText(context, "车内环境与车控", if (compact) 25f else 28f, true)
        batteryIcon = OemIconView(context, OemIcon.BATTERY)
        batteryBadge = oemText(context, "电瓶 --", if (compact) 18f else 19f, true)
        header.addView(headerBadge)
        header.addView(envTitle, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
        val batWrap = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(batteryIcon, LayoutParams(oemDpInt(context, 20), oemDpInt(context, 20)))
            addView(batteryBadge, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 5) })
        }
        header.addView(batWrap)
        addView(header, LayoutParams(-1, -2))

        // 空气与空调三格
        val airRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        pmTile = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(oemDpInt(context, 12), oemDpInt(context, 10), oemDpInt(context, 12), oemDpInt(context, 10))
        }
        pmLabel = oemText(context, "PM2.5", 18f, false)
        pmVal = oemText(context, "--", 25f, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        pmTile.addView(pmLabel)
        pmTile.addView(pmVal, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 3) })

        aqiTile = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(oemDpInt(context, 12), oemDpInt(context, 10), oemDpInt(context, 12), oemDpInt(context, 10))
        }
        aqiLabel = oemText(context, "空气 AQI", 18f, false)
        aqiVal = oemText(context, "--", 25f, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        aqiTile.addView(aqiLabel)
        aqiTile.addView(aqiVal, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 3) })

        hvacTile = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(oemDpInt(context, 12), oemDpInt(context, 10), oemDpInt(context, 12), oemDpInt(context, 10))
        }
        hvacLabel = oemText(context, "空调状态", 18f, false)
        hvacVal = oemText(context, "已关闭", 25f, true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        hvacTile.addView(hvacLabel)
        hvacTile.addView(hvacVal, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 3) })

        val aGap = oemDpInt(context, 8)
        airRow.addView(pmTile, LayoutParams(0, -2, 1f).apply { rightMargin = aGap })
        airRow.addView(aqiTile, LayoutParams(0, -2, 1f).apply { rightMargin = aGap })
        airRow.addView(hvacTile, LayoutParams(0, -2, 1.15f))
        addView(airRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 12) })

        // 1×2 扩展版：增加主/副驾双区温度调节条
        if (!compact) {
            driverTempRow = TempStepperRow(context, "主驾温度", HvacIds.ZONE_DRIVER)
            passTempRow = TempStepperRow(context, "副驾温度", HvacIds.ZONE_PASSENGER)
            addView(driverTempRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 14) })
            addView(passTempRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 10) })
        }

        // 底部 2×3 带图标车控芯片
        val ctrlWrap = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = if (compact) Gravity.BOTTOM else Gravity.FILL
        }
        val cRow1 = LinearLayout(context).apply { orientation = HORIZONTAL }
        val cRow2 = LinearLayout(context).apply { orientation = HORIZONTAL }
        btnVentD = IconChipBtn(context, OemIcon.SEAT_VENT, "主驾通风", vertical = !compact) {
            VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false)
        }
        btnHeatD = IconChipBtn(context, OemIcon.SEAT_HEAT, "主驾加热", vertical = !compact) {
            VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true)
        }
        btnVentP = IconChipBtn(context, OemIcon.SEAT_VENT, "副驾通风", vertical = !compact) {
            VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, false)
        }
        btnHeatP = IconChipBtn(context, OemIcon.SEAT_HEAT, "副驾加热", vertical = !compact) {
            VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, true)
        }
        btnMaxFan = IconChipBtn(context, OemIcon.WIND, "最大风挡", vertical = !compact) {
            VehicleController.toggleMaxFan()
        }
        btnCirc = IconChipBtn(context, OemIcon.CIRCULATION, "外循环", vertical = !compact) {
            VehicleController.toggleCirculation()
        }

        val cGap = oemDpInt(context, if (compact) 8 else 10)
        val chipH = if (compact) oemDpInt(context, 62) else LayoutParams.MATCH_PARENT
        cRow1.addView(btnVentD, LayoutParams(0, chipH, 1f).apply { rightMargin = cGap })
        cRow1.addView(btnHeatD, LayoutParams(0, chipH, 1f).apply { rightMargin = cGap })
        cRow1.addView(btnVentP, LayoutParams(0, chipH, 1f))

        cRow2.addView(btnHeatP, LayoutParams(0, chipH, 1f).apply { rightMargin = cGap })
        cRow2.addView(btnMaxFan, LayoutParams(0, chipH, 1f).apply { rightMargin = cGap })
        cRow2.addView(btnCirc, LayoutParams(0, chipH, 1f))

        if (compact) {
            ctrlWrap.addView(cRow1, LayoutParams(-1, -2))
            ctrlWrap.addView(cRow2, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 8) })
            addView(ctrlWrap, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 10) })
        } else {
            ctrlWrap.addView(cRow1, LayoutParams(-1, 0, 1f))
            ctrlWrap.addView(cRow2, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 10) })
            addView(ctrlWrap, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, 14) })
        }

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
        val nowNight = oemIsNight(context)
        if (nowNight != night) {
            night = nowNight
            applyTheme()
            renderInfo(latestInfo)
            renderHvac(latestHvac)
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
        headerBadge.applyPalette(p)
        envTitle.setTextColor(p.textMain)
        batteryIcon.setColor(p.accent)
        batteryBadge.setTextColor(p.accent)
        pmTile.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
        pmLabel.setTextColor(p.textSub)
        pmVal.setTextColor(p.textMain)
        aqiTile.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
        aqiLabel.setTextColor(p.textSub)
        aqiVal.setTextColor(p.textMain)
        hvacTile.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
        hvacLabel.setTextColor(p.textSub)
        hvacVal.setTextColor(p.textMain)
        driverTempRow?.applyTheme(p)
        passTempRow?.applyTheme(p)
    }

    private fun renderInfo(info: VehicleInfo) {
        val p = pal()
        batteryBadge.text = when {
            info.batteryVoltage != null && info.batteryVoltage > 0f -> {
                val ok = info.batteryVoltage >= 11.8f && info.batteryEnergyLevel != BatteryVoltageProbe.ENERGY_LEVEL_LOW
                val c = if (ok) p.accent else p.warm
                batteryBadge.setTextColor(c)
                batteryIcon.setColor(c)
                String.format(Locale.US, "%.1fV · %s", info.batteryVoltage, if (ok) "正常" else "偏低")
            }
            info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW -> {
                batteryBadge.setTextColor(p.warm); batteryIcon.setColor(p.warm); "电瓶偏低"
            }
            info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> {
                batteryBadge.setTextColor(p.accent); batteryIcon.setColor(p.accent); "电瓶正常"
            }
            else -> {
                batteryBadge.setTextColor(p.textSub); batteryIcon.setColor(p.textSub); "待读取"
            }
        }
        val pm = info.pm25Indoor
        if (pm != null && pm > 0) {
            val grade = when { pm <= 35 -> "优"; pm <= 75 -> "良"; else -> "中" }
            pmVal.text = "$pm · $grade"
            pmVal.setTextColor(if (pm <= 75) p.accent else p.warm)
        } else {
            pmVal.text = "--"
            pmVal.setTextColor(p.textMain)
        }
        val aqi = info.aqiIndoor
        if (aqi != null && aqi > 0) {
            val grade = when { aqi <= 50 -> "清新"; aqi <= 100 -> "良"; else -> "一般" }
            aqiVal.text = "$aqi · $grade"
            aqiVal.setTextColor(if (aqi <= 100) p.accent else p.warm)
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
            hvacVal.setTextColor(p.cool)
        } else {
            hvacVal.text = "已关闭"
            hvacVal.setTextColor(p.textSub)
        }
        driverTempRow?.setTemp(s.tempDriver)
        passTempRow?.setTemp(s.tempPassenger)

        btnVentD.bind(if (s.seatVentDriver > 0) "主驾风·${s.seatVentDriver}" else "主驾通风", s.seatVentDriver > 0, isWarm = false, isCool = true, p = p)
        btnHeatD.bind(if (s.seatHeatDriver > 0) "主驾热·${s.seatHeatDriver}" else "主驾加热", s.seatHeatDriver > 0, isWarm = true, isCool = false, p = p)
        btnVentP.bind(if (s.seatVentPassenger > 0) "副驾风·${s.seatVentPassenger}" else "副驾通风", s.seatVentPassenger > 0, isWarm = false, isCool = true, p = p)
        btnHeatP.bind(if (s.seatHeatPassenger > 0) "副驾热·${s.seatHeatPassenger}" else "副驾加热", s.seatHeatPassenger > 0, isWarm = true, isCool = false, p = p)
        btnMaxFan.bind("最大风挡", s.fanLevel >= 7, isWarm = false, isCool = true, p = p)
        val isInner = s.circulation == 0
        btnCirc.bind(if (isInner) "内循环" else "外循环", isInner, isWarm = false, isCool = false, p = p)
    }

    private inner class TempStepperRow(
        ctx: Context,
        label: String,
        private val zone: Int,
    ) : LinearLayout(ctx) {
        private val labelTv = oemText(ctx, label, 20f, true)
        private val btnMinus = oemText(ctx, "−", 26f, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { VehicleController.stepTemp(zone, -0.5f) }
        }
        private val valTv = oemText(ctx, "24.0°", 28f, true).apply { gravity = Gravity.CENTER }
        private val btnPlus = oemText(ctx, "+", 26f, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setOnClickListener { VehicleController.stepTemp(zone, 0.5f) }
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(oemDpInt(ctx, 16), oemDpInt(ctx, 12), oemDpInt(ctx, 16), oemDpInt(ctx, 12))
            addView(labelTv, LayoutParams(0, -2, 1f))
            val bSz = oemDpInt(ctx, 48)
            addView(btnMinus, LayoutParams(bSz, bSz))
            addView(valTv, LayoutParams(oemDpInt(ctx, 108), -2))
            addView(btnPlus, LayoutParams(bSz, bSz))
        }

        fun applyTheme(p: OemGlassPalette) {
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            labelTv.setTextColor(p.textSub)
            valTv.setTextColor(p.textMain)
            val btnBg = oemCardBg(context, p.cardBg, p.border, oemDp(context, 10))
            btnMinus.background = btnBg
            btnMinus.setTextColor(p.textMain)
            btnPlus.background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 10))
            btnPlus.setTextColor(p.textMain)
        }

        fun setTemp(t: Float) {
            valTv.text = if (t > 10f && t < 40f) String.format(Locale.US, "%.1f°", t) else "--°"
        }
    }

    private inner class IconChipBtn(
        ctx: Context,
        icon: OemIcon,
        label: String,
        vertical: Boolean,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val textView = oemText(ctx, label, if (vertical) 19f else 20f, true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = if (vertical) VERTICAL else HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 8), oemDpInt(ctx, 8), oemDpInt(ctx, 8))
            isClickable = true
            setOnClickListener { onClick() }
            val iSz = oemDpInt(ctx, if (vertical) 26 else 22)
            addView(iconView, LayoutParams(iSz, iSz))
            if (vertical) {
                addView(textView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 6) })
            } else {
                addView(textView, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 6) })
            }
        }

        fun bind(label: String, active: Boolean, isWarm: Boolean, isCool: Boolean, p: OemGlassPalette) {
            textView.text = label
            if (active) {
                val fg = when { isWarm -> p.warm; isCool -> p.cool; else -> p.accent }
                val bg = when { isWarm -> p.warmSoft; isCool -> p.coolSoft; else -> p.accentSoft }
                val bd = when { isWarm -> p.warmBorder; isCool -> p.coolBorder; else -> p.accentBorder }
                background = oemCardBg(context, bg, bd, oemDp(context, 10))
                iconView.setColor(fg)
                textView.setTextColor(fg)
            } else {
                background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
                iconView.setColor(p.textSub)
                textView.setTextColor(p.textMain)
            }
        }
    }
}
