package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.Intent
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
import com.cardesk.launcher.vehicle.VehicleInfo
import com.cardesk.launcher.vehicle.VehicleSignalSampler
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val TAG = "OemLibraryCards"

private fun designScale(ctx: Context): Float {
    val w = ctx.resources.displayMetrics.widthPixels
    return if (w > 0) (w / 1920f).coerceIn(0.6f, 1.5f) else 1f
}

private fun dp(ctx: Context, value: Int): Float = value * designScale(ctx)

private fun dpInt(ctx: Context, value: Int): Int = (dp(ctx, value) + 0.5f).toInt()

private fun roundRect(color: Int, radiusPx: Float, strokeWidth: Int = 0, strokeColor: Int = 0): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(color)
        if (strokeWidth > 0) setStroke(strokeWidth, strokeColor)
    }

// ==================================================================
// 1. 车况续航卡（1×2）
// ==================================================================

class OemVehicleStatusCard(
    context: Context,
    private val night: Boolean,
    private val onOpenDetail: (() -> Unit)? = null,
) : LinearLayout(context) {

    private val bgCard = if (night) 0xFF1A1F29.toInt() else 0xFFFFFFFF.toInt()
    private val bgTile = if (night) 0xFF242B38.toInt() else 0xFFF3F6FA.toInt()
    private val accent = 0xFF00C2A8.toInt()
    private val warnColor = 0xFFFF6B57.toInt()
    private val textMain = if (night) 0xFFF5F7FA.toInt() else 0xFF18202A.toInt()
    private val textSub = if (night) 0xFF9AA5B4.toInt() else 0xFF6B7785.toInt()

    private val gearBadge: TextView
    private val rangeText: TextView
    private val fuelSubText: TextView
    private val tireViews = ArrayList<TextView>(4)
    private val doorChip: TextView
    private val windowChip: TextView
    private val odoText: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshNow()
            mainHandler.postDelayed(this, 1500L)
        }
    }

    init {
        orientation = VERTICAL
        background = roundRect(bgCard, dp(context, 16))
        setPadding(dpInt(context, 20), dpInt(context, 18), dpInt(context, 20), dpInt(context, 18))
        isClickable = true

        // 顶栏
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = "车况续航"
                setTextColor(textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        gearBadge = TextView(context).apply {
            text = "P 档"
            setTextColor(accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            background = roundRect(if (night) 0xFF1D3436.toInt() else 0xFFE6F8F5.toInt(), dp(context, 10))
            setPadding(dpInt(context, 10), dpInt(context, 4), dpInt(context, 10), dpInt(context, 4))
        }
        header.addView(gearBadge)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 主续航区
        val heroBox = LinearLayout(context).apply {
            orientation = VERTICAL
            background = roundRect(bgTile, dp(context, 14))
            setPadding(dpInt(context, 16), dpInt(context, 14), dpInt(context, 16), dpInt(context, 14))
            setOnClickListener { onOpenDetail?.invoke() }
        }
        heroBox.addView(
            TextView(context).apply {
                text = "表显续航"
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            },
        )
        rangeText = TextView(context).apply {
            text = "-- km"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.DEFAULT_BOLD
        }
        heroBox.addView(
            rangeText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 2)
            },
        )
        fuelSubText = TextView(context).apply {
            text = "余油 -- · 油耗 --"
            setTextColor(textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        heroBox.addView(
            fuelSubText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 4)
            },
        )
        addView(
            heroBox,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 12)
            },
        )

        // 四轮胎压 2×2
        val tireLabels = arrayOf("左前胎压", "右前胎压", "左后胎压", "右后胎压")
        for (rowIdx in 0 until 2) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (colIdx in 0 until 2) {
                val idx = rowIdx * 2 + colIdx
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundRect(bgTile, dp(context, 12))
                    setPadding(dpInt(context, 12), dpInt(context, 10), dpInt(context, 12), dpInt(context, 10))
                }
                cell.addView(
                    TextView(context).apply {
                        text = tireLabels[idx]
                        setTextColor(textSub)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    },
                )
                val valView = TextView(context).apply {
                    text = "--"
                    setTextColor(textMain)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    typeface = Typeface.DEFAULT_BOLD
                }
                tireViews.add(valView)
                cell.addView(
                    valView,
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                        topMargin = dpInt(context, 2)
                    },
                )
                row.addView(
                    cell,
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIdx == 0) rightMargin = dpInt(context, 8)
                    },
                )
            }
            addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    topMargin = dpInt(context, 10)
                },
            )
        }

        // 底部车门/车窗/里程状态条
        val statusRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        doorChip = makeStatusChip("车门关")
        windowChip = makeStatusChip("车窗关")
        statusRow.addView(
            doorChip,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dpInt(context, 8) },
        )
        statusRow.addView(windowChip, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        addView(
            statusRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 10)
            },
        )

        odoText = TextView(context).apply {
            text = "总里程 -- km · 车外 --°C"
            setTextColor(textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        addView(
            odoText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 8)
            },
        )

        refreshNow()
    }

    private fun makeStatusChip(label: String): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(textMain)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.DEFAULT_BOLD
        background = roundRect(bgTile, dp(context, 10))
        setPadding(dpInt(context, 8), dpInt(context, 8), dpInt(context, 8), dpInt(context, 8))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mainHandler.removeCallbacks(ticker)
        mainHandler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    fun refreshNow() {
        val info = runCatching {
            VehicleSignalSampler.snapshot() ?: VehicleSignalSampler.ensureSnapshot()
        }.getOrNull() ?: return
        bind(info)
    }

    fun bind(info: VehicleInfo) {
        val gear = info.gear.ifBlank { "P" }
        gearBadge.text = if (info.speedKmh > 0) "$gear · ${info.speedKmh}km/h" else "$gear 档"
        rangeText.text = if (info.rangeKm > 0) "${info.rangeKm} km" else "-- km"

        val fuelPart = when {
            info.fuelPercent != null -> "余油 ${info.fuelPercent}%"
            info.fuelLiters != null -> String.format(Locale.US, "余油 %.1fL", info.fuelLiters)
            else -> "余油 --"
        }
        val avg = info.avgFuelConsumption ?: info.trip1AvgFuel
        val avgPart = if (avg != null && avg > 0.0) String.format(Locale.US, "油耗 %.1fL", avg) else "油耗 --"
        fuelSubText.text = "$fuelPart · $avgPart"

        for (i in 0 until 4) {
            val kpa = info.tires.getOrNull(i) ?: 0f
            val tv = tireViews[i]
            if (kpa > 10f) {
                val bar = kpa / 100f
                tv.text = String.format(Locale.US, "%.2f bar", bar)
                val abnormal = bar < 2.0f || bar > 3.0f
                tv.setTextColor(if (abnormal) warnColor else textMain)
            } else {
                tv.text = "--"
                tv.setTextColor(textSub)
            }
        }

        val doorOpen = info.doorsAllClosed == false || info.hoodClosed == false || info.trunkClosed == false
        doorChip.text = if (doorOpen) "车门未关" else "车门已关"
        doorChip.setTextColor(if (doorOpen) warnColor else textMain)

        val winOpen = info.windowsAllClosed == false
        windowChip.text = if (winOpen) "车窗未关" else "车窗已关"
        windowChip.setTextColor(if (winOpen) warnColor else textMain)

        val odoPart = if (info.odometerKm >= 0) "总里程 ${info.odometerKm} km" else "总里程 --"
        val tempPart = if (!info.ambientTemp.isNaN()) {
            String.format(Locale.US, "车外 %.1f°C", info.ambientTemp)
        } else {
            "车外 --°C"
        }
        odoText.text = "$odoPart · $tempPart"
    }
}

// ==================================================================
// 2. 空调控制卡（1×2）
// ==================================================================

class OemClimateCard(
    context: Context,
    private val night: Boolean,
) : LinearLayout(context) {

    private val bgCard = if (night) 0xFF1A1F29.toInt() else 0xFFFFFFFF.toInt()
    private val bgTile = if (night) 0xFF242B38.toInt() else 0xFFF3F6FA.toInt()
    private val bgActive = 0xFF00C2A8.toInt()
    private val textMain = if (night) 0xFFF5F7FA.toInt() else 0xFF18202A.toInt()
    private val textSub = if (night) 0xFF9AA5B4.toInt() else 0xFF6B7785.toInt()

    private val powerBadge: TextView
    private val driverTempText: TextView
    private val passTempText: TextView
    private val fanText: TextView
    private val btnAc: TextView
    private val btnAuto: TextView
    private val btnDefrostF: TextView
    private val btnDefrostR: TextView
    private val btnCirc: TextView
    private val btnSync: TextView

    private val observer: (HvacState) -> Unit = { state ->
        post { render(state) }
    }

    init {
        orientation = VERTICAL
        background = roundRect(bgCard, dp(context, 16))
        setPadding(dpInt(context, 20), dpInt(context, 18), dpInt(context, 20), dpInt(context, 18))
        isClickable = true

        // 顶栏 + 电源按钮
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = "空调控制"
                setTextColor(textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        powerBadge = TextView(context).apply {
            text = "已关闭"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dpInt(context, 12), dpInt(context, 6), dpInt(context, 12), dpInt(context, 6))
            setOnClickListener { runCatching { VehicleController.togglePower() } }
        }
        header.addView(powerBadge)
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 主驾温度
        val driverPair = makeTempRow("主驾温度", HvacIds.ZONE_DRIVER)
        driverTempText = driverPair.second
        addView(
            driverPair.first,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 12)
            },
        )

        // 副驾温度
        val passPair = makeTempRow("副驾温度", HvacIds.ZONE_PASSENGER)
        passTempText = passPair.second
        addView(
            passPair.first,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 8)
            },
        )

        // 风量条
        val fanRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(bgTile, dp(context, 12))
            setPadding(dpInt(context, 10), dpInt(context, 8), dpInt(context, 10), dpInt(context, 8))
        }
        fanRow.addView(makeStepBtn("－") { runCatching { VehicleController.stepFan(-1) } })
        fanText = TextView(context).apply {
            text = "风量 0 挡"
            gravity = Gravity.CENTER
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
        }
        fanRow.addView(fanText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        fanRow.addView(makeStepBtn("＋") { runCatching { VehicleController.stepFan(+1) } })
        addView(
            fanRow,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 10)
            },
        )

        // 快捷功能 3×2 网格
        btnAc = makeToggle("A/C") { runCatching { VehicleController.toggleAc() } }
        btnAuto = makeToggle("AUTO") { runCatching { VehicleController.toggleAuto() } }
        btnDefrostF = makeToggle("前除霜") { runCatching { VehicleController.toggleDefrostFront() } }
        btnDefrostR = makeToggle("后除霜") { runCatching { VehicleController.toggleDefrostRear() } }
        btnCirc = makeToggle("内循环") { runCatching { VehicleController.toggleCirculation() } }
        btnSync = makeToggle("双区同步") { runCatching { VehicleController.toggleSync() } }

        addView(
            makePairRow(btnAc, btnAuto),
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 10) },
        )
        addView(
            makePairRow(btnDefrostF, btnDefrostR),
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 8) },
        )
        addView(
            makePairRow(btnCirc, btnSync),
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 8) },
        )

        runCatching {
            if (VehicleController.initialized) render(VehicleController.state)
        }
    }

    private fun makeTempRow(label: String, zone: Int): Pair<LinearLayout, TextView> {
        val box = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(bgTile, dp(context, 12))
            setPadding(dpInt(context, 10), dpInt(context, 8), dpInt(context, 10), dpInt(context, 8))
        }
        box.addView(makeStepBtn("－") { runCatching { VehicleController.stepTemp(zone, -0.5f) } })
        val mid = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
        }
        mid.addView(
            TextView(context).apply {
                text = label
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                gravity = Gravity.CENTER
            },
        )
        val valueTv = TextView(context).apply {
            text = "23.5°"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        mid.addView(valueTv)
        box.addView(mid, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        box.addView(makeStepBtn("＋") { runCatching { VehicleController.stepTemp(zone, +0.5f) } })
        return box to valueTv
    }

    private fun makeStepBtn(symbol: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = symbol
        gravity = Gravity.CENTER
        setTextColor(textMain)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        typeface = Typeface.DEFAULT_BOLD
        background = roundRect(if (night) 0xFF323B4D.toInt() else 0xFFE5ECF3.toInt(), dp(context, 10))
        layoutParams = LayoutParams(dpInt(context, 44), dpInt(context, 40))
        setOnClickListener { onClick() }
    }

    private fun makeToggle(label: String, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        setTextColor(textMain)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.DEFAULT_BOLD
        background = roundRect(bgTile, dp(context, 12))
        setOnClickListener { onClick() }
    }

    private fun makePairRow(left: View, right: View): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(left, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dpInt(context, 8) })
        addView(right, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    private fun styleToggle(tv: TextView, active: Boolean) {
        tv.background = roundRect(if (active) bgActive else bgTile, dp(context, 12))
        tv.setTextColor(if (active) 0xFFFFFFFF.toInt() else textMain)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        runCatching {
            VehicleController.addObserver(observer)
            if (VehicleController.initialized) render(VehicleController.state)
        }
    }

    override fun onDetachedFromWindow() {
        runCatching { VehicleController.removeObserver(observer) }
        super.onDetachedFromWindow()
    }

    private fun render(s: HvacState) {
        powerBadge.text = if (s.power) "已开启" else "已关闭"
        powerBadge.background = roundRect(if (s.power) bgActive else bgTile, dp(context, 10))
        powerBadge.setTextColor(if (s.power) 0xFFFFFFFF.toInt() else textSub)

        driverTempText.text = String.format(Locale.US, "%.1f°", s.tempDriver)
        passTempText.text = String.format(Locale.US, "%.1f°", s.tempPassenger)
        fanText.text = if (s.fanAuto) "风量 AUTO" else "风量 ${s.fanLevel} 挡"

        styleToggle(btnAc, s.ac)
        styleToggle(btnAuto, s.auto)
        styleToggle(btnDefrostF, s.defrostFront)
        styleToggle(btnDefrostR, s.defrostRear)
        btnCirc.text = if (s.circulation == 0) "内循环" else "外循环"
        styleToggle(btnCirc, s.circulation == 0)
        styleToggle(btnSync, s.tempSynced)
    }
}

// ==================================================================
// 3. 快捷应用卡（1×2）
// ==================================================================

class OemQuickAppsCard(
    context: Context,
    private val night: Boolean,
) : LinearLayout(context) {

    private val bgCard = if (night) 0xFF1A1F29.toInt() else 0xFFFFFFFF.toInt()
    private val bgTile = if (night) 0xFF242B38.toInt() else 0xFFF3F6FA.toInt()
    private val textMain = if (night) 0xFFF5F7FA.toInt() else 0xFF18202A.toInt()
    private val textSub = if (night) 0xFF9AA5B4.toInt() else 0xFF6B7785.toInt()

    private val gridContainer: LinearLayout

    init {
        orientation = VERTICAL
        background = roundRect(bgCard, dp(context, 16))
        setPadding(dpInt(context, 20), dpInt(context, 18), dpInt(context, 20), dpInt(context, 18))
        isClickable = true

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = "快捷应用"
                setTextColor(textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            TextView(context).apply {
                text = "常用直达"
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            },
        )
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        gridContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        addView(
            gridContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dpInt(context, 12)
            },
        )

        rebuildApps()
    }

    private fun resolvePackages(): List<String> {
        val pm = context.packageManager
        val result = ArrayList<String>(6)

        // 1) 优先读取用户已配置的 SceneQuickApps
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

        // 2) 补齐常用车机应用
        val preferred = listOf(
            "com.autonavi.amapauto",
            "com.tencent.wecarflow",
            "com.tencent.qqmusiccar",
            "com.netease.cloudmusic.iot",
            "cn.kuwo.kwmusiccar",
            "com.ximalaya.ting.android.car",
            "com.ecarx.settings",
            "com.ecarx.mycar",
            "com.android.settings",
        )
        for (pkg in preferred) {
            if (result.size >= 6) break
            if (pkg !in result && pm.getLaunchIntentForPackage(pkg) != null) {
                result.add(pkg)
            }
        }

        // 3) 若仍不足 6 个，则从系统可启动应用里补齐
        if (result.size < 6) {
            runCatching {
                val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                val resolved = pm.queryIntentActivities(mainIntent, 0)
                for (ri in resolved) {
                    if (result.size >= 6) break
                    val pkg = ri.activityInfo?.packageName ?: continue
                    if (pkg != context.packageName && pkg !in result) {
                        result.add(pkg)
                    }
                }
            }
        }
        return result.take(6)
    }

    fun rebuildApps() {
        gridContainer.removeAllViews()
        val pm = context.packageManager
        val pkgs = resolvePackages()

        for (rowIdx in 0 until 3) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL }
            for (colIdx in 0 until 2) {
                val idx = rowIdx * 2 + colIdx
                val pkg = pkgs.getOrNull(idx)
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    background = roundRect(bgTile, dp(context, 14))
                    setPadding(dpInt(context, 8), dpInt(context, 10), dpInt(context, 8), dpInt(context, 10))
                }
                if (pkg != null) {
                    val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                    val label = runCatching {
                        appInfo?.let { pm.getApplicationLabel(it).toString() }
                    }.getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }

                    cell.addView(
                        ImageView(context).apply {
                            setImageDrawable(icon)
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        },
                        LayoutParams(dpInt(context, 48), dpInt(context, 48)),
                    )
                    cell.addView(
                        TextView(context).apply {
                            text = label
                            setTextColor(textMain)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        },
                        LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dpInt(context, 6)
                        },
                    )
                    cell.setOnClickListener {
                        runCatching {
                            val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            if (launch != null) context.startActivity(launch)
                        }.onFailure {
                            Log.w(TAG, "launch $pkg failed", it)
                        }
                    }
                } else {
                    cell.alpha = 0.35f
                }
                row.addView(
                    cell,
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (colIdx == 0) rightMargin = dpInt(context, 10)
                    },
                )
            }
            gridContainer.addView(
                row,
                LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    if (rowIdx > 0) topMargin = dpInt(context, 10)
                },
            )
        }
    }
}

// ==================================================================
// 4. 时钟天气卡（1×2）
// ==================================================================

class OemClockWeatherCard(
    context: Context,
    private val night: Boolean,
) : LinearLayout(context) {

    private val bgCard = if (night) 0xFF1A1F29.toInt() else 0xFFFFFFFF.toInt()
    private val bgTile = if (night) 0xFF242B38.toInt() else 0xFFF3F6FA.toInt()
    private val accent = 0xFF00C2A8.toInt()
    private val textMain = if (night) 0xFFF5F7FA.toInt() else 0xFF18202A.toInt()
    private val textSub = if (night) 0xFF9AA5B4.toInt() else 0xFF6B7785.toInt()

    private val cityText: TextView
    private val timeText: TextView
    private val dateText: TextView
    private val tempText: TextView
    private val skyText: TextView
    private val ambientText: TextView

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.CHINA)
    private val dateFmt = SimpleDateFormat("M月d日 EEEE", Locale.CHINA)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var weatherDesk: WeatherDesk? = null

    private val clockTicker = object : Runnable {
        override fun run() {
            updateClockAndAmbient()
            mainHandler.postDelayed(this, 5000L)
        }
    }

    init {
        orientation = VERTICAL
        background = roundRect(bgCard, dp(context, 16))
        setPadding(dpInt(context, 20), dpInt(context, 18), dpInt(context, 20), dpInt(context, 18))
        isClickable = true

        // 顶栏：城市 + 刷新
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        cityText = TextView(context).apply {
            text = "时钟天气"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        header.addView(cityText, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(
            TextView(context).apply {
                text = "刷新"
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = roundRect(if (night) 0xFF1D3436.toInt() else 0xFFE6F8F5.toInt(), dp(context, 10))
                setPadding(dpInt(context, 10), dpInt(context, 4), dpInt(context, 10), dpInt(context, 4))
                setOnClickListener { refreshWeather() }
            },
        )
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 时钟区
        val clockBox = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = roundRect(bgTile, dp(context, 14))
            setPadding(dpInt(context, 16), dpInt(context, 22), dpInt(context, 16), dpInt(context, 22))
        }
        timeText = TextView(context).apply {
            text = "--:--"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 52f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        clockBox.addView(timeText)
        dateText = TextView(context).apply {
            text = "--"
            setTextColor(textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
        }
        clockBox.addView(
            dateText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 4)
            },
        )
        addView(
            clockBox,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dpInt(context, 14)
            },
        )

        // 天气区
        val weatherBox = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(bgTile, dp(context, 14))
            setPadding(dpInt(context, 18), dpInt(context, 16), dpInt(context, 18), dpInt(context, 16))
        }
        tempText = TextView(context).apply {
            text = "--°"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 40f)
            typeface = Typeface.DEFAULT_BOLD
        }
        weatherBox.addView(tempText)
        skyText = TextView(context).apply {
            text = "正在获取天气..."
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        weatherBox.addView(
            skyText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 4)
            },
        )
        ambientText = TextView(context).apply {
            text = "车外温度 --°C"
            setTextColor(textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        weatherBox.addView(
            ambientText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 6)
            },
        )
        addView(
            weatherBox,
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = dpInt(context, 12)
            },
        )

        loadCachedWeather()
        updateClockAndAmbient()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mainHandler.removeCallbacks(clockTicker)
        mainHandler.post(clockTicker)
        refreshWeather()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(clockTicker)
        runCatching { weatherDesk?.stop() }
        weatherDesk = null
        super.onDetachedFromWindow()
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
        }.onFailure {
            Log.w(TAG, "refreshWeather failed", it)
        }
    }

    private fun applyWeather(city: String, district: String, sky: String, temp: Int?) {
        val loc = listOf(city, district).filter { it.isNotBlank() }.joinToString(" · ")
        if (loc.isNotBlank()) cityText.text = loc
        if (temp != null) tempText.text = "${temp}°"
        if (sky.isNotBlank()) skyText.text = sky
    }

    private fun updateClockAndAmbient() {
        val now = Date()
        timeText.text = timeFmt.format(now)
        dateText.text = dateFmt.format(now)
        val ambient = runCatching {
            (VehicleSignalSampler.snapshot() ?: VehicleSignalSampler.ensureSnapshot()).ambientTemp
        }.getOrNull()
        if (ambient != null && !ambient.isNaN()) {
            ambientText.text = String.format(Locale.US, "车外温度 %.1f°C", ambient)
        } else {
            ambientText.text = "车外温度 --°C"
        }
    }
}

// ==================================================================
// 5. 行程能耗卡（1×2）
// ==================================================================

class OemTripEnergyCard(
    context: Context,
    private val night: Boolean,
) : LinearLayout(context) {

    private val bgCard = if (night) 0xFF1A1F29.toInt() else 0xFFFFFFFF.toInt()
    private val bgTile = if (night) 0xFF242B38.toInt() else 0xFFF3F6FA.toInt()
    private val accent = 0xFF00C2A8.toInt()
    private val textMain = if (night) 0xFFF5F7FA.toInt() else 0xFF18202A.toInt()
    private val textSub = if (night) 0xFF9AA5B4.toInt() else 0xFF6B7785.toInt()

    private val tripKmText: TextView
    private val tripSubText: TextView
    private val avgFuelVal: TextView
    private val trip1KmVal: TextView
    private val batteryVal: TextView
    private val aqiVal: TextView
    private val maintText: TextView

    private val mainHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshNow()
            mainHandler.postDelayed(this, 2000L)
        }
    }

    init {
        orientation = VERTICAL
        background = roundRect(bgCard, dp(context, 16))
        setPadding(dpInt(context, 20), dpInt(context, 18), dpInt(context, 20), dpInt(context, 18))
        isClickable = true

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(context).apply {
                text = "行程能耗"
                setTextColor(textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.DEFAULT_BOLD
            },
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f),
        )
        header.addView(
            TextView(context).apply {
                text = "本次行程"
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                background = roundRect(if (night) 0xFF1D3436.toInt() else 0xFFE6F8F5.toInt(), dp(context, 10))
                setPadding(dpInt(context, 10), dpInt(context, 4), dpInt(context, 10), dpInt(context, 4))
            },
        )
        addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        val heroBox = LinearLayout(context).apply {
            orientation = VERTICAL
            background = roundRect(bgTile, dp(context, 14))
            setPadding(dpInt(context, 16), dpInt(context, 14), dpInt(context, 16), dpInt(context, 14))
        }
        heroBox.addView(
            TextView(context).apply {
                text = "本次行驶里程"
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            },
        )
        tripKmText = TextView(context).apply {
            text = "-- km"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = Typeface.DEFAULT_BOLD
        }
        heroBox.addView(tripKmText)
        tripSubText = TextView(context).apply {
            text = "时长 -- · 本次耗油 --"
            setTextColor(textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
        heroBox.addView(
            tripSubText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 4)
            },
        )
        addView(
            heroBox,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 12)
            },
        )

        val avgPair = makeMetricTile("平均油耗")
        avgFuelVal = avgPair.second
        val trip1Pair = makeMetricTile("累计行程")
        trip1KmVal = trip1Pair.second
        val batPair = makeMetricTile("电瓶电压")
        batteryVal = batPair.second
        val aqiPair = makeMetricTile("车内空气")
        aqiVal = aqiPair.second

        addView(
            makePairRow(avgPair.first, trip1Pair.first),
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 10) },
        )
        addView(
            makePairRow(batPair.first, aqiPair.first),
            LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 10) },
        )

        maintText = TextView(context).apply {
            text = "距下次保养 -- km"
            setTextColor(textSub)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
        }
        addView(
            maintText,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 10)
            },
        )
        refreshNow()
    }

    private fun makeMetricTile(label: String): Pair<LinearLayout, TextView> {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(bgTile, dp(context, 12))
            setPadding(dpInt(context, 12), dpInt(context, 10), dpInt(context, 12), dpInt(context, 10))
        }
        box.addView(
            TextView(context).apply {
                text = label
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            },
        )
        val tv = TextView(context).apply {
            text = "--"
            setTextColor(textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
        }
        box.addView(
            tv,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dpInt(context, 4)
            },
        )
        return box to tv
    }

    private fun makePairRow(left: View, right: View): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(left, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dpInt(context, 8) })
        addView(right, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        mainHandler.removeCallbacks(ticker)
        mainHandler.post(ticker)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    fun refreshNow() {
        val info = runCatching {
            VehicleSignalSampler.snapshot() ?: VehicleSignalSampler.ensureSnapshot()
        }.getOrNull() ?: return
        bind(info)
    }

    fun bind(info: VehicleInfo) {
        tripKmText.text = info.tripKm?.let { String.format(Locale.US, "%.1f km", it) } ?: "-- km"
        val durMin = info.tripDurationMs?.let { (it / 60_000.0).toInt() }
        val durPart = if (durMin != null) "时长 ${durMin}分" else "时长 --"
        val fuelPart = info.tripFuelConsumption?.let { String.format(Locale.US, "耗油 %.1fL", it) } ?: "耗油 --"
        tripSubText.text = "$durPart · $fuelPart"

        val avg = info.avgFuelConsumption ?: info.trip1AvgFuel
        avgFuelVal.text = if (avg != null && avg > 0.0) String.format(Locale.US, "%.1f L", avg) else "--"
        trip1KmVal.text = info.trip1Km?.let { String.format(Locale.US, "%.0f km", it) } ?: "--"
        batteryVal.text = info.batteryVoltage?.let { String.format(Locale.US, "%.1f V", it) } ?: "--"
        aqiVal.text = when {
            info.aqiIndoor != null -> "AQI ${info.aqiIndoor}"
            info.pm25Indoor != null -> "PM2.5 ${info.pm25Indoor}"
            else -> "--"
        }
        maintText.text = info.maintenanceKm?.let { "距下次保养 $it km" } ?: "距下次保养 -- km"
    }
}

// ==================================================================
// 6. 高德画中画卡片（2×2 宽卡）
// ==================================================================

class OemAmapPipCard(
    context: Context,
    private val amapPkg: String,
    private val night: Boolean,
    initialSpanX: Int = 2,
) : FrameLayout(context) {

    private var currentSpanX: Int = if (initialSpanX == 1) 1 else 2
    private val sizeToggleBtn: TextView

    /** 切换 1×2 ↔ 2×2 尺寸的回调（由 OemCardEnhancer 更新 CellLayout 跨度并持久化）。 */
    var onToggleSpan: ((wantSpanX: Int) -> Unit)? = null

    val pipSurface = PipSurface(context, if (night) Palettes.night else Palettes.day).apply {
        role = PipSurface.ROLE_MAIN
        cornerRadius = dp(context, 16)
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
        val radius = dp(context, 16)
        background = roundRect(if (night) 0xFF141923.toInt() else 0xFFEAF0F6.toInt(), radius)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, radius)
            }
        }

        addView(
            pipSurface,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundRect(0xCC12161E.toInt(), dp(context, 12))
            setPadding(dpInt(context, 8), dpInt(context, 4), dpInt(context, 8), dpInt(context, 4))
        }
        bar.addView(
            TextView(context).apply {
                text = "高德画中画"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dpInt(context, 4), 0, dpInt(context, 6), 0)
            },
        )
        bar.addView(
            makePill("刷新", 0xFF334155.toInt()) {
                Logx.i(LogTags.HOME, "独立画中画卡片点击刷新", "pkg" to amapPkg)
                com.cardesk.launcher.ui.embed.HostTaskMigration.clearUserFullscreen(amapPkg)
                pipSurface.release("oem_manual_refresh")
                pipSurface.setContentVisible(true)
                pipSurface.show(amapPkg, "高德地图")
                pipSurface.notifyLocationChanged()
                // 自动唤醒已全部收口（桌面回前台不再抢焦点），这里是用户显式的那一脚。
                pipSurface.wakeByUser("用户点击刷新")
            },
        )
        sizeToggleBtn = makePill(if (currentSpanX == 2) "1×2" else "2×2", 0xFF334155.toInt()) {
            val next = if (currentSpanX == 2) 1 else 2
            updateSpanLabel(next)
            onToggleSpan?.invoke(next)
        }.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dpInt(context, 6)
        }
        bar.addView(sizeToggleBtn)
        bar.addView(
            makePill("全屏", 0xFF00C2A8.toInt()) {
                runCatching {
                    // 优先把画中画独占栈直接迁到主屏全屏（避免 API 28 与 QQ 音乐 / AppPane 混栈）
                    if (pipSurface.moveHostToMainDisplayForFullscreen()) return@runCatching
                    val launch = context.packageManager.getLaunchIntentForPackage(amapPkg)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (launch != null) {
                        // 先打标记：全屏期间不把高德搬回画中画。
                        pipSurface.notifyUserOpenedFullscreen()
                        context.startActivity(launch)
                    }
                }
            }.apply {
                (layoutParams as? LinearLayout.LayoutParams)?.leftMargin = dpInt(context, 6)
            },
        )
        addView(
            bar,
            LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                topMargin = dpInt(context, 10)
                rightMargin = dpInt(context, 10)
            },
        )
    }

    private fun makePill(label: String, bg: Int, onClick: () -> Unit): TextView = TextView(context).apply {
        text = label
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        background = roundRect(bg, dp(context, 8))
        setPadding(dpInt(context, 10), dpInt(context, 4), dpInt(context, 10), dpInt(context, 4))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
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
