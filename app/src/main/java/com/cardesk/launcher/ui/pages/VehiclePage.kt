package com.cardesk.launcher.ui.pages

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.CarModels
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.NeonDualStageModel
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemObsidianPanelBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemTitaniumKeyBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.VehicleInfo
import com.cardesk.launcher.vehicle.WiperServiceController
import java.util.Locale
import kotlin.math.abs

/**
 * Neon 3.0 · 方案 D V4 《监测与快捷》光学弹窗面板（点击第 1 屏「剩余油量 | 蓄电池」行唤起）：
 * - **左栏「车况传感器监测」**（5 项核心传感器）：机油液位、制动液位、冷却液温度、燃油低油位、距下次保养；
 * - **右栏「系统快捷入口」**（`2 列 × 3 行` 无副标题雕塑六宫格，**无点缀色圆点、无尾随箭头**）：
 *   雨刮维修模式（状态切换按钮）、领克记录仪、我的汽车、原厂设置、蓝牙设置、信号自检。
 */
@SuppressLint("ViewConstructor")
class VehiclePage(context: Context, private val pal: Palette) : FrameLayout(context) {

    private val gp = OemGlassPalette.NIGHT

    private class SensorRowHolder(
        val divider: View?,
        val row: LinearLayout,
        val dot: View,
        val valTv: TextView,
    )

    private val oilRow: SensorRowHolder
    private val brakeRow: SensorRowHolder
    private val coolantRow: SensorRowHolder
    private val fuelLowRow: SensorRowHolder
    private val maintRow: SensorRowHolder

    private val wiperToggleBtn: LinearLayout
    private val wiperStateTv: TextView
    private var wiperEnabled: Boolean = false
    private var wiperBusy: Boolean = false
    private var wiperAllowedByDriving: Boolean = true

    /** 兼容宿主既有属性赋值。 */
    var carModel: String = CarModels.MODEL_03
    var altitudeText: String = "--"

    var onClose: (() -> Unit)? = null
    var onOpenDashcam: (() -> Unit)? = null
    var onOpenMyCar: (() -> Unit)? = null
    var onOpenClimate: (() -> Unit)? = null
    var onOpenBluetooth: (() -> Unit)? = null
    var onOpenOem: (() -> Unit)? = null
    var onOpenDiagnostics: (() -> Unit)? = null
    var onOpenNightCruise: (() -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var swiping = false
    private val swipeSlop = 24f
    private val dismissDistance = 80f

    init {
        // 深空压暗遮罩，点击空白处关闭
        addView(
            View(context).apply {
                setBackgroundColor(0xC605070C.toInt())
                isClickable = true
                setOnClickListener { onClose?.invoke() }
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        // 居中光学曜石面板（1240×640，垂直避让底部 137px 实心 Dock）
        val panelW = 1240
        val panelH = 640
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { }
            setPadding(42, 32, 42, 36)
            background = oemObsidianPanelBg(
                context,
                gp,
                radiusDp = 28,
                topColor = 0xFA161C27.toInt(),
                bottomColor = 0xFC0E121A.toInt(),
            )
        }
        addView(
            panel,
            Ui.frame(panelW, panelH, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 132),
        )

        // 顶栏：纯净主标题 + 「极暗夜航 · 息屏伴听」快捷胶囊 + 右上大热区 × 关闭键帽
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            Ui.text(context, "监测与快捷", 30f, gp.textMain, bold = true),
            Ui.linear(0, -2, 1f),
        )

        val nightCruiseBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(22, 0, 24, 0)
            background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 18)
            oemAttachTactilePress(this)
            setOnClickListener { onOpenNightCruise?.invoke() }
            addView(
                View(context).apply {
                    background = oemPillBg(gp.accent, oemDp(context, 99))
                },
                Ui.linear(7, 7).apply { rightMargin = 10 },
            )
            addView(
                Ui.text(context, "极暗夜航 · 息屏伴听", 18.5f, gp.textMain, bold = true),
                Ui.linear(-2, -2),
            )
        }
        header.addView(nightCruiseBtn, Ui.linear(-2, 54).apply { rightMargin = 12 })

        val closeVisual = Ui.text(context, "×", 31f, gp.textSub).apply {
            gravity = Gravity.CENTER
            background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 16)
            isClickable = false
            isFocusable = false
        }
        val closeHitBox = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClose?.invoke() }
            addView(closeVisual, LayoutParams(58, 58, Gravity.CENTER_VERTICAL or Gravity.END))
        }
        header.addView(closeHitBox, Ui.linear(88, 66))
        panel.addView(header, Ui.linear(-1, -2))

        panel.addView(
            View(context).apply { setBackgroundColor(gp.divider) },
            Ui.linear(-1, 1).apply {
                topMargin = 20
                bottomMargin = 22
            },
        )

        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        // 左栏：5 项车况传感器监测
        val leftCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        leftCol.addView(
            Ui.text(context, "车况传感器监测", 18f, gp.textSub, bold = true),
            Ui.linear(-2, -2).apply { bottomMargin = 14 },
        )
        val sensorCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(26, 8, 26, 8)
            background = oemCardBg(context, 0xFF11151E.toInt(), 0x12FFFFFF, oemDp(context, 20))
        }

        fun addSensorRow(label: String, first: Boolean = false): SensorRowHolder {
            val div = if (!first) {
                View(context).apply { setBackgroundColor(gp.divider) }.also {
                    sensorCard.addView(it, Ui.linear(-1, 1))
                }
            } else {
                null
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val keyTv = Ui.text(context, label, 20f, gp.textSub)
            val dot = View(context)
            val valTv = Ui.text(context, "正常", 21f, gp.textMain, bold = true).apply {
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(keyTv, Ui.linear(0, -2, 1f))
            row.addView(dot, Ui.linear(7, 7).apply { rightMargin = 10 })
            row.addView(valTv, Ui.linear(-2, -2))
            sensorCard.addView(row, Ui.linear(-1, 0, 1f))
            return SensorRowHolder(div, row, dot, valTv)
        }

        oilRow = addSensorRow("机油液位", first = true)
        brakeRow = addSensorRow("制动液位")
        coolantRow = addSensorRow("冷却液温度")
        fuelLowRow = addSensorRow("燃油油位")
        maintRow = addSensorRow("距下次保养")
        leftCol.addView(sensorCard, Ui.linear(-1, 0, 1f))

        // 右栏：2×3 无副标题系统快捷六宫格（去掉全部副标题、装饰点缀色圆点与尾随箭头）
        val rightCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rightCol.addView(
            Ui.text(context, "系统快捷入口", 18f, gp.textSub, bold = true),
            Ui.linear(-2, -2).apply { bottomMargin = 14 },
        )

        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val row3 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cellGap = 14

        fun buildPureTextShortcut(title: String, action: () -> Unit): LinearLayout =
            LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(18, 0, 18, 0)
                background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
                oemAttachTactilePress(this)
                setOnClickListener { action() }
                addView(
                    Ui.text(context, title, 22f, gp.textMain, bold = true).apply {
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    Ui.linear(-2, -2),
                )
            }

        wiperStateTv = Ui.text(context, "已关闭", 15f, gp.textMuted, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(12, 4, 12, 4)
            maxLines = 1
        }
        wiperToggleBtn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(16, 0, 16, 0)
            oemAttachTactilePress(this)
            setOnClickListener { toggleWiperServiceMode() }
            addView(
                Ui.text(context, "雨刮维修模式", 21.5f, gp.textMain, bold = true).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                Ui.linear(-2, -2),
            )
            addView(wiperStateTv, Ui.linear(-2, -2).apply { topMargin = 8 })
        }
        renderWiperToggleVisual()

        row1.addView(wiperToggleBtn, Ui.linear(0, -1, 1f))
        row1.addView(
            buildPureTextShortcut("领克记录仪") {
                onOpenDashcam?.invoke()
            },
            Ui.linear(0, -1, 1f).apply { leftMargin = cellGap },
        )

        row2.addView(
            buildPureTextShortcut("我的汽车") {
                (onOpenMyCar ?: onOpenOem)?.invoke()
            },
            Ui.linear(0, -1, 1f),
        )
        row2.addView(
            buildPureTextShortcut("原厂设置") {
                onOpenOem?.invoke()
            },
            Ui.linear(0, -1, 1f).apply { leftMargin = cellGap },
        )

        row3.addView(
            buildPureTextShortcut("蓝牙设置") {
                onOpenBluetooth?.invoke()
            },
            Ui.linear(0, -1, 1f),
        )
        row3.addView(
            buildPureTextShortcut("信号自检") {
                onOpenDiagnostics?.invoke()
            },
            Ui.linear(0, -1, 1f).apply { leftMargin = cellGap },
        )

        grid.addView(row1, Ui.linear(-1, 0, 1f))
        grid.addView(row2, Ui.linear(-1, 0, 1f).apply { topMargin = cellGap })
        grid.addView(row3, Ui.linear(-1, 0, 1f).apply { topMargin = cellGap })
        rightCol.addView(grid, Ui.linear(-1, 0, 1f))

        columns.addView(leftCol, Ui.linear(0, -1, 1.06f).apply { rightMargin = 26 })
        columns.addView(rightCol, Ui.linear(0, -1, 1f))
        panel.addView(columns, Ui.linear(-1, 0, 1f))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshWiperStateAsync()
    }

    private fun refreshWiperStateAsync() {
        Thread({
            val cur = runCatching { WiperServiceController.readEnabled() }.getOrNull()
            if (cur != null) {
                post {
                    wiperEnabled = cur
                    renderWiperToggleVisual()
                }
            }
        }, "cardesk-wiper-read").apply { isDaemon = true }.start()
    }

    private fun toggleWiperServiceMode() {
        if (!wiperAllowedByDriving) {
            Toast.makeText(context, "行驶或挂挡状态下不可开启雨刮维修模式", Toast.LENGTH_SHORT).show()
            return
        }
        if (wiperBusy) return
        val target = !wiperEnabled
        wiperBusy = true
        renderWiperToggleVisual()
        WiperServiceController.setEnabledAsync(target) { ok, confirmed ->
            wiperBusy = false
            wiperEnabled = confirmed
            renderWiperToggleVisual()
            val msg = when {
                !ok -> "雨刮维修通道暂未响应（请确认车辆处于熄火/驻车状态）"
                confirmed -> "已开启雨刮维修模式（雨刮抬起）"
                else -> "已关闭雨刮维修模式（雨刮复位）"
            }
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderWiperToggleVisual() {
        val pillR = oemDp(context, 999)
        if (!wiperAllowedByDriving) {
            wiperToggleBtn.alpha = 0.42f
            wiperToggleBtn.background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
            wiperStateTv.text = "驻车可用"
            wiperStateTv.setTextColor(gp.textMuted)
            wiperStateTv.background = oemCardBg(context, 0xFF141822.toInt(), 0x14FFFFFF, pillR)
            return
        }
        wiperToggleBtn.alpha = 1f
        when {
            wiperBusy -> {
                wiperToggleBtn.background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
                wiperStateTv.text = "切换中…"
                wiperStateTv.setTextColor(gp.textSub)
                wiperStateTv.background = oemCardBg(context, 0xFF1A202D.toInt(), 0x18FFFFFF, pillR)
            }
            wiperEnabled -> {
                wiperToggleBtn.background = oemCardBg(context, gp.selectedNeutralBg, gp.accentBorder, oemDp(context, 20))
                wiperStateTv.text = "已抬起"
                wiperStateTv.setTextColor(gp.accent)
                wiperStateTv.background = oemCardBg(context, gp.accentSoft, gp.accentBorder, pillR)
            }
            else -> {
                wiperToggleBtn.background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
                wiperStateTv.text = "已关闭"
                wiperStateTv.setTextColor(gp.textMuted)
                wiperStateTv.background = oemCardBg(context, 0xFF141822.toInt(), 0x14FFFFFF, pillR)
            }
        }
    }

    fun bind(info: VehicleInfo) {
        Logx.d(LogTags.SCENE, "监测与快捷弹窗数据绑定", "source" to info.source)
        val allowedNow = NeonDualStageModel.isWiperServiceAllowed(info.speedKmh, info.gear)
        if (allowedNow != wiperAllowedByDriving) {
            wiperAllowedByDriving = allowedNow
            renderWiperToggleVisual()
        }

        // 1. 机油液位
        val oilRaw = AdaptapiSensors.oilLevelLabel(info.oilLevelEvent)
        val oilColor = when (info.oilLevelEvent) {
            AdaptapiSensors.OIL_LEVEL_LOW2 -> gp.danger
            AdaptapiSensors.OIL_LEVEL_LOW1, AdaptapiSensors.OIL_LEVEL_HIGH -> gp.warm
            AdaptapiSensors.OIL_LEVEL_OK -> gp.textMain
            else -> gp.textMuted
        }
        applyRow(oilRow, if (oilRaw == "--") "未上报" else oilRaw, oilColor, dotOk = info.oilLevelEvent == AdaptapiSensors.OIL_LEVEL_OK)

        // 2. 制动液位
        val brakeRaw = AdaptapiSensors.brakeFluidLabel(info.brakeFluidEvent)
        val brakeColor = when (info.brakeFluidEvent) {
            AdaptapiSensors.BRAKE_FLUID_LOW -> gp.danger
            AdaptapiSensors.BRAKE_FLUID_OK -> gp.textMain
            else -> gp.textMuted
        }
        applyRow(brakeRow, if (brakeRaw == "--") "未上报" else brakeRaw, brakeColor, dotOk = info.brakeFluidEvent == AdaptapiSensors.BRAKE_FLUID_OK)

        // 3. 冷却液温度 / 告警
        val coolantRaw = AdaptapiSensors.coolantWarnLabel(info.coolantWarnEvent)
        val coolantColor = when (info.coolantWarnEvent) {
            AdaptapiSensors.WARN_ACTIVE -> gp.danger
            AdaptapiSensors.WARN_NORMAL -> gp.textMain
            else -> gp.textMuted
        }
        applyRow(coolantRow, if (coolantRaw == "--") "未上报" else coolantRaw, coolantColor, dotOk = info.coolantWarnEvent == AdaptapiSensors.WARN_NORMAL)

        // 4. 燃油油位（结合硬件低油位告警与实时油量阈值，正常态与机油/制动/冷却液统一显示「正常」）
        val fuelAlert = NeonDualStageModel.evaluateFuelAlert(info.fuelLiters, info.fuelPercent)
        val fuelWarnActive = info.fuelLowWarnEvent == AdaptapiSensors.WARN_ACTIVE ||
            fuelAlert != NeonDualStageModel.FuelAlertLevel.NORMAL
        val (fuelLabel, fuelColor) = when {
            fuelAlert == NeonDualStageModel.FuelAlertLevel.CRITICAL -> "油量过低" to gp.danger
            fuelWarnActive -> "油量偏低" to gp.warm
            info.fuelLowWarnEvent == AdaptapiSensors.WARN_NORMAL || info.fuelLiters != null -> "正常" to gp.textMain
            else -> "未上报" to gp.textMuted
        }
        applyRow(fuelLowRow, fuelLabel, fuelColor, dotOk = !fuelWarnActive && fuelColor == gp.textMain)

        // 5. 距下次保养
        val maintKm = info.maintenanceKm?.takeIf { it >= 0 }
        val (maintText, maintColor) = when {
            maintKm == null -> "未上报" to gp.textMuted
            maintKm <= 500 -> String.format(Locale.US, "%,d km", maintKm) to gp.warm
            else -> String.format(Locale.US, "%,d km", maintKm) to gp.textMain
        }
        applyRow(maintRow, maintText, maintColor, dotOk = false, hideDotIfNeutral = true)
    }

    private fun applyRow(
        holder: SensorRowHolder,
        text: String,
        textColor: Int,
        dotOk: Boolean,
        hideDotIfNeutral: Boolean = false,
    ) {
        holder.valTv.text = text
        holder.valTv.setTextColor(textColor)
        val dotColor = when {
            textColor == gp.danger -> gp.danger
            textColor == gp.warm -> gp.warm
            dotOk -> gp.accent
            else -> 0
        }
        if (dotColor == 0 || (hideDotIfNeutral && dotColor == gp.accent)) {
            holder.dot.visibility = View.GONE
        } else {
            holder.dot.visibility = View.VISIBLE
            holder.dot.background = oemPillBg(dotColor, oemDp(context, 99))
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.rawX
                downY = ev.rawY
                swiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = abs(ev.rawX - downX)
                val dy = ev.rawY - downY
                if (dy > swipeSlop && dy > dx * 1.4f) {
                    swiping = true
                    return true
                }
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (swiping && event.actionMasked == MotionEvent.ACTION_UP) {
            if (event.rawY - downY > dismissDistance) {
                onClose?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
