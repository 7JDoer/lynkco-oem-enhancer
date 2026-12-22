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
import com.cardesk.launcher.core.CarModels
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemSurfaceBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import com.cardesk.launcher.vehicle.VehicleInfo
import java.util.Locale
import kotlin.math.abs

/**
 * 方案 A · 精简双栏哑光小弹窗：「监测与快捷」。
 *
 * 彻底移除与 -2 车况主屏重复的车模、胎压、门盖、续航信息，仅保留主屏放不下的两块实用增量：
 * - 左栏「传感器与保养监测」：电源状态、蓄电池、机油液位、制动液位、冷却液、燃油低油位、四窗状态、距下次保养；
 * - 右栏「车机快捷入口」：我的汽车、原车空调、蓝牙设置、原厂设置、信号自检（纯文字零装饰图标）。
 */
@SuppressLint("ViewConstructor")
class VehiclePage(context: Context, private val pal: Palette) : FrameLayout(context) {

    private val gp = OemGlassPalette.of(pal.night)

    private val ignitionVal: TextView
    private val ambientVal: TextView
    private val batteryVal: TextView
    private val oilVal: TextView
    private val brakeVal: TextView
    private val coolantVal: TextView
    private val fuelLowVal: TextView
    private val windowsVal: TextView
    private val maintVal: TextView

    /** 兼容宿主既有属性赋值（精简版弹窗不再重复绘制车模与海拔）。 */
    var carModel: String = CarModels.MODEL_03
    var altitudeText: String = "--"

    var onClose: (() -> Unit)? = null
    var onOpenMyCar: (() -> Unit)? = null
    var onOpenClimate: (() -> Unit)? = null
    var onOpenBluetooth: (() -> Unit)? = null
    var onOpenOem: (() -> Unit)? = null
    var onOpenDiagnostics: (() -> Unit)? = null

    private var downX = 0f
    private var downY = 0f
    private var swiping = false
    private val swipeSlop = 24f
    private val dismissDistance = 80f

    init {
        // 纯哑光半透明压暗遮罩（无毛玻璃），点空白处即关
        addView(
            View(context).apply {
                setBackgroundColor(if (gp.night) 0xB805070B.toInt() else 0x820B1220.toInt())
                isClickable = true
                setOnClickListener { onClose?.invoke() }
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        // 居中双栏哑光小面板（1280×700，位于 1920×1080 屏幕中上方，充分避开底部原厂 137px 实心底栏）
        val panelW = 1280
        val panelH = 700
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { }
            setPadding(40, 32, 40, 34)
            background = oemSurfaceBg(context, gp, radiusDp = gp.cardRadiusDp, elevated = true)
        }
        addView(
            panel,
            Ui.frame(panelW, panelH, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 108),
        )

        // 顶栏：纯文字主副标题 + 右上角唯一功能图标 ×
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleCol.addView(Ui.text(context, "监测与快捷", 32f, gp.textMain, bold = true), Ui.linear(-2, -2))
        titleCol.addView(
            Ui.text(context, "传感器体检明细与车机常用入口", 18f, gp.textMuted),
            Ui.linear(-2, -2).apply { topMargin = 4 },
        )
        header.addView(titleCol, Ui.linear(0, -2, 1f))

        val closeBtn = Ui.text(context, "×", 30f, gp.textMain).apply {
            gravity = Gravity.CENTER
            background = oemCardBg(context, gp.softBg, gp.border, oemDp(context, gp.buttonRadiusDp))
            oemAttachTactilePress(this)
            setOnClickListener { onClose?.invoke() }
        }
        header.addView(closeBtn, Ui.linear(56, 56))
        panel.addView(header, Ui.linear(-1, -2))

        panel.addView(
            View(context).apply { setBackgroundColor(gp.divider) },
            Ui.linear(-1, 1).apply {
                topMargin = 20
                bottomMargin = 22
            },
        )

        // 主体双栏
        val columns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        // 左栏（58%）：传感器与保养监测
        val leftCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        leftCol.addView(
            Ui.text(context, "传感器与保养监测", 20f, gp.textSub, bold = true),
            Ui.linear(-2, -2).apply { bottomMargin = 14 },
        )
        val sensorCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(26, 8, 26, 8)
            background = oemSurfaceBg(
                context,
                gp,
                radiusDp = gp.tileRadiusDp,
                fillOverride = gp.softBg,
                specular = gp.isMuse,
            )
        }
        fun addSensorRow(label: String, first: Boolean = false): TextView {
            if (!first) {
                sensorCard.addView(View(context).apply { setBackgroundColor(gp.divider) }, Ui.linear(-1, 1))
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val keyTv = Ui.text(context, label, 21f, gp.textSub)
            val valTv = Ui.text(context, "--", 22f, gp.textMain, bold = true).apply {
                fontFeatureSettings = "tnum"
                gravity = Gravity.END
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(keyTv, Ui.linear(-2, -2))
            row.addView(valTv, Ui.linear(0, -2, 1f).apply { leftMargin = 16 })
            sensorCard.addView(row, Ui.linear(-1, 0, 1f))
            return valTv
        }

        ignitionVal = addSensorRow("电源状态", first = true)
        ambientVal = addSensorRow("车外温度")
        batteryVal = addSensorRow("蓄电池状态")
        oilVal = addSensorRow("机油液位")
        brakeVal = addSensorRow("制动液位")
        coolantVal = addSensorRow("冷却液温度")
        fuelLowVal = addSensorRow("燃油低油位")
        windowsVal = addSensorRow("四窗开合")
        maintVal = addSensorRow("距下次保养")
        leftCol.addView(sensorCard, Ui.linear(-1, 0, 1f))

        // 右栏（42%）：车机快捷入口（零陪衬图标，纯文字排版 + 尾随 ›）
        val rightCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        rightCol.addView(
            Ui.text(context, "车机快捷入口", 20f, gp.textSub, bold = true),
            Ui.linear(-2, -2).apply { bottomMargin = 14 },
        )
        val shortcutList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun addShortcut(title: String, sub: String, first: Boolean = false, action: () -> Unit) {
            val btn = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(24, 14, 22, 14)
                background = oemSurfaceBg(
                    context,
                    gp,
                    radiusDp = gp.tileRadiusDp,
                    fillOverride = gp.softBg,
                    specular = gp.isMuse,
                )
                oemAttachTactilePress(this)
                setOnClickListener { action() }
            }
            val textBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            textBox.addView(
                Ui.text(context, title, 23f, gp.textMain, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                Ui.linear(-1, -2),
            )
            textBox.addView(
                Ui.text(context, sub, 17f, gp.textMuted).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                Ui.linear(-1, -2).apply { topMargin = 3 },
            )
            btn.addView(textBox, Ui.linear(0, -2, 1f))
            btn.addView(
                Ui.text(context, "›", 28f, gp.textMuted),
                Ui.linear(-2, -2).apply { leftMargin = 12 },
            )
            shortcutList.addView(
                btn,
                Ui.linear(-1, 0, 1f).apply {
                    if (!first) topMargin = 12
                },
            )
        }

        addShortcut("我的汽车", "原厂车况与驾驶设置", first = true) {
            (onOpenMyCar ?: onOpenOem)?.invoke()
        }
        addShortcut("原车空调", "完整风向与分区温控") {
            onOpenClimate?.invoke()
        }
        addShortcut("蓝牙设置", "设备配对与音频连接") {
            onOpenBluetooth?.invoke()
        }
        addShortcut("原厂设置", "系统显示、声音与车辆") {
            onOpenOem?.invoke()
        }
        addShortcut("信号自检", "核验 E03 底层通道状态") {
            onOpenDiagnostics?.invoke()
        }
        rightCol.addView(shortcutList, Ui.linear(-1, 0, 1f))

        columns.addView(leftCol, Ui.linear(0, -1, 1.38f).apply { rightMargin = 28 })
        columns.addView(rightCol, Ui.linear(0, -1, 1f))
        panel.addView(columns, Ui.linear(-1, 0, 1f))
    }

    fun bind(info: VehicleInfo) {
        Logx.d(LogTags.SCENE, "监测与快捷弹窗数据绑定", "source" to info.source)

        // 1. 电源状态
        setText(ignitionVal, AdaptapiSensors.ignitionLabel(info.ignitionState), when (info.ignitionState) {
            AdaptapiSensors.IGNITION_DRIVING, AdaptapiSensors.IGNITION_ACTIVE -> gp.accent
            AdaptapiSensors.IGNITION_CONVENIENCE -> gp.textMain
            else -> gp.textSub
        })

        // 2. 车外实测环境温度（AmbTIndcd）
        val hasAmbient = !info.ambientTemp.isNaN() && info.ambientTemp in -45f..70f
        setText(
            ambientVal,
            if (hasAmbient) String.format(Locale.US, "%.1f °C", info.ambientTemp) else "--",
            if (hasAmbient) gp.textMain else gp.textMuted,
        )

        // 3. 蓄电池状态（含电压）
        val battV = info.batteryVoltage?.takeIf { it > 0f }
        val battLow = info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW ||
            (battV != null && battV < 11.8f)
        val battText = when {
            battLow && battV != null -> String.format(Locale.US, "偏低 · %.1f V", battV)
            battLow -> "电量偏低"
            battV != null -> String.format(Locale.US, "正常 · %.1f V", battV)
            info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_HIGH -> "正常"
            else -> "--"
        }
        setText(batteryVal, battText, if (battLow) gp.danger else gp.textMain)

        // 3. 机油液位
        setText(oilVal, AdaptapiSensors.oilLevelLabel(info.oilLevelEvent), when (info.oilLevelEvent) {
            AdaptapiSensors.OIL_LEVEL_LOW2 -> gp.danger
            AdaptapiSensors.OIL_LEVEL_LOW1, AdaptapiSensors.OIL_LEVEL_HIGH -> gp.warm
            AdaptapiSensors.OIL_LEVEL_OK -> gp.textMain
            else -> gp.textMuted
        })

        // 4. 制动液位
        setText(brakeVal, AdaptapiSensors.brakeFluidLabel(info.brakeFluidEvent), when (info.brakeFluidEvent) {
            AdaptapiSensors.BRAKE_FLUID_LOW -> gp.danger
            AdaptapiSensors.BRAKE_FLUID_OK -> gp.textMain
            else -> gp.textMuted
        })

        // 5. 冷却液
        setText(coolantVal, AdaptapiSensors.coolantWarnLabel(info.coolantWarnEvent), when (info.coolantWarnEvent) {
            AdaptapiSensors.WARN_ACTIVE -> gp.danger
            AdaptapiSensors.WARN_NORMAL -> gp.textMain
            else -> gp.textMuted
        })

        // 6. 燃油低油位
        setText(fuelLowVal, AdaptapiSensors.fuelLowWarnLabel(info.fuelLowWarnEvent), when (info.fuelLowWarnEvent) {
            AdaptapiSensors.WARN_ACTIVE -> gp.warm
            AdaptapiSensors.WARN_NORMAL -> gp.textMain
            else -> gp.textMuted
        })

        // 7. 四窗开合明细
        val openWinCount = info.windowsOpen?.count { it } ?: 0
        val winText = when {
            openWinCount > 0 -> {
                val names = arrayOf("左前", "右前", "左后", "右后")
                val wins = info.windowsOpen!!
                val opened = wins.indices.mapNotNull { idx ->
                    if (wins[idx]) names.getOrNull(idx) else null
                }
                if (opened.size == 4) "四窗未关" else "${opened.joinToString("·")}未关"
            }
            info.windowsAllClosed == true -> "全部已闭"
            else -> "--"
        }
        setText(windowsVal, winText, if (openWinCount > 0) gp.warm else gp.textMain)

        // 8. 距下次保养
        val maintKm = info.maintenanceKm?.takeIf { it > 0 }
        setText(
            maintVal,
            if (maintKm != null) String.format(Locale.US, "%,d km", maintKm) else "--",
            if (maintKm != null && maintKm <= 500) gp.warm else gp.textMain,
        )
    }

    private fun setText(tv: TextView, text: String, color: Int) {
        if (tv.text?.toString() != text) tv.text = text
        tv.setTextColor(color)
        tv.typeface = if (color == gp.danger || color == gp.warm) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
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
