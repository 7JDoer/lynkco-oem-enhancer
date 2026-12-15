package com.cardesk.launcher.oem

import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import com.cardesk.launcher.core.AutomationEngine
import com.cardesk.launcher.core.DayNight
import com.cardesk.launcher.core.DayNightSource
import com.cardesk.launcher.core.NightResolver
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.nav.AmapDayNight
import com.cardesk.launcher.vehicle.AdaptapiDayNight
import java.util.Calendar

/**
 * 原厂桌面增强模式全局日夜切换控制器（820A / E03 共用）。
 *
 * 支持三种自动切换模式 + 手动一键全局切换：
 * 1. **跟随高德**（`MODE_FOLLOW_AMAP`）：监听高德 `AUTONAVI_STANDARD_BROADCAST_SEND` (`KEY_TYPE=10019`, `EXTRA_STATE=37/38`)，
 *    并在启动/切入时主动发 `13030` 查询高德当前日夜态，同步驱动车机全局日夜接口；
 * 2. **跟随系统光感**（`MODE_FOLLOW_SENSOR`）：挂载车机 AdaptAPI `IDayNightMode` 光感回调并恢复车端 `AUTO` 模式，
 *    光感变化时同步系统全局 `UiModeManager` 与高德地图日夜；
 * 3. **固定时间**（`MODE_FOLLOW_TIME`）：监听系统分钟广播 `ACTION_TIME_TICK`（零高频轮询），按设定白天/夜间起止时刻
 *    自动调用车机全局日夜切换接口并同步高德。
 *
 * 全局日夜切换写入链路（保证原厂桌面、SystemUI 状态栏、底栏、设置页与车机全局一致）：
 * - Android 系统全局：`UiModeManager.setNightMode(YES/NO)`（需 `MODIFY_DAY_NIGHT_MODE`）+ `Settings.Secure.ui_night_mode`
 * - 车机 AdaptAPI 全局：`ICarFunction(0x20150100)` + `Device.setDayNightMode(1/2/3)`（后台单线程执行，零主线程阻塞）
 * - 高德同步（非跟随高德时）：`AUTONAVI_STANDARD_BROADCAST_RECV` (`KEY_TYPE=10048`, `EXTRA_DAY_NIGHT_MODE=1/2`)
 */
object OemDayNightController {

    private const val WRITE_DEBOUNCE_MS = 600L

    private val main = Handler(Looper.getMainLooper())
    private val workerThread by lazy {
        HandlerThread("oem-daynight-worker").apply { start() }
    }
    private val worker by lazy { Handler(workerThread.looper) }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var started = false

    @Volatile
    private var amapReceiverRegistered = false

    @Volatile
    private var timeReceiverRegistered = false

    @Volatile
    private var lastAppliedNight: Boolean? = null

    @Volatile
    private var lastWriteAtMs = 0L

    /** 固定时间模式下上一次分钟评估的结果，避免手动「立即切换」后 1 分钟内被 tick 立刻翻回去。 */
    @Volatile
    private var lastTimeRuleNight: Boolean? = null

    private val amapReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent == null || intent.action != AmapDayNight.ACTION_SEND) return
            val keyType = intent.getIntExtra(AmapDayNight.KEY_TYPE, -1)
            if (keyType != AmapDayNight.KEY_TYPE_AUTO_STATUS) return
            val state = intent.getIntExtra(AmapDayNight.EXTRA_STATE, Int.MIN_VALUE)
            val night = AmapDayNight.nightFromAutoState(state) ?: return
            NightResolver.onAmapDayNight(night)
            val ctx = appContext ?: context.applicationContext
            val prefs = Prefs(ctx)
            Logx.i(
                LogTags.THEME,
                "收到高德日夜广播",
                "state" to state,
                "night" to night,
                "enabled" to prefs.dayNightEnabled,
                "mode" to prefs.dayNightMode,
            )
            if (prefs.dayNightEnabled && DayNight.normalizeMode(prefs.dayNightMode) == DayNight.MODE_FOLLOW_AMAP) {
                applyGlobalNight(
                    context = ctx,
                    night = night,
                    reason = "follow_amap",
                    pushToAmap = false,
                    writeVehicle = true,
                )
            }
        }
    }

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            val ctx = appContext ?: context.applicationContext
            evaluateTimeRule(ctx, forceApply = false, reason = "time_tick")
        }
    }

    /** 幂等启动全局日夜控制器（由 `OemCardEnhancer` 后端初始化调用）。 */
    fun start(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (started) {
            onConfigChanged(ctx, fromStart = true)
            return
        }
        started = true
        ensureAmapReceiver(ctx)
        AdaptapiDayNight.listener = { sensorNight ->
            val c = appContext
            if (c != null) {
                val p = Prefs(c)
                if (p.dayNightEnabled && DayNight.normalizeMode(p.dayNightMode) == DayNight.MODE_FOLLOW_SENSOR) {
                    applyGlobalNight(
                        context = c,
                        night = sensorNight,
                        reason = "follow_sensor_cb",
                        pushToAmap = true,
                        writeVehicle = false,
                    )
                }
            }
        }
        Logx.i(LogTags.THEME, "OemDayNightController 已启动")
        onConfigChanged(ctx, fromStart = true)
    }

    /** 用户在设置页修改日夜开关、切换方式或固定时间后立即生效。 */
    fun onConfigChanged(context: Context, fromStart: Boolean = false) {
        val ctx = context.applicationContext
        appContext = ctx
        ensureAmapReceiver(ctx)
        val prefs = Prefs(ctx)
        val enabled = prefs.dayNightEnabled
        val mode = DayNight.normalizeMode(prefs.dayNightMode)

        updateTimeReceiver(ctx, need = enabled && mode == DayNight.MODE_FOLLOW_TIME)

        if (!enabled) {
            lastTimeRuleNight = null
            Logx.i(LogTags.THEME, "自动日夜切换已关闭")
            return
        }

        when (mode) {
            DayNight.MODE_FOLLOW_AMAP -> {
                lastTimeRuleNight = null
                val known = NightResolver.amapNightUi
                if (known != null) {
                    applyGlobalNight(
                        context = ctx,
                        night = known,
                        reason = if (fromStart) "start_amap_cached" else "switch_to_amap",
                        pushToAmap = false,
                        writeVehicle = true,
                    )
                }
                worker.post { queryAmapDayNight(ctx, prefs) }
            }

            DayNight.MODE_FOLLOW_SENSOR -> {
                lastTimeRuleNight = null
                worker.post {
                    // 切入系统光感时先恢复车机 AUTO 模式，让硬件光感重新接管
                    if (!fromStart) {
                        AdaptapiDayNight.writeVehicleDayNightMode(ctx, DayNightSource.MODE_AUTO)
                    }
                    AdaptapiDayNight.attach(ctx, force = !fromStart)
                    val sensorNight = AdaptapiDayNight.nightUi()
                    if (sensorNight != null) {
                        main.post {
                            applyGlobalNight(
                                context = ctx,
                                night = sensorNight,
                                reason = if (fromStart) "start_sensor" else "switch_to_sensor",
                                pushToAmap = true,
                                writeVehicle = false,
                            )
                        }
                    } else if (!fromStart) {
                        // 模拟器或无 AdaptAPI 固件兜底：尝试切 Android UiModeManager 为 AUTO
                        runCatching {
                            val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                            um?.nightMode = UiModeManager.MODE_NIGHT_AUTO
                        }
                    }
                }
            }

            DayNight.MODE_FOLLOW_TIME -> {
                evaluateTimeRule(
                    context = ctx,
                    forceApply = true,
                    reason = if (fromStart) "start_time" else "switch_to_time",
                )
            }
        }
    }

    /** 手动一键切换全车全局日夜模式（返回切换后的目标状态：true=夜间，false=日间）。 */
    fun toggleGlobalNow(context: Context): Boolean {
        val ctx = context.applicationContext
        appContext = ctx
        val current = isGlobalNight(ctx)
        val target = !current
        // 若正处于固定时间模式，记录当前时段判定值，防止下一个 ACTION_TIME_TICK 立刻把手动切换翻回去
        val prefs = Prefs(ctx)
        if (prefs.dayNightEnabled && DayNight.normalizeMode(prefs.dayNightMode) == DayNight.MODE_FOLLOW_TIME) {
            lastTimeRuleNight = DayNight.isNight(currentMinuteOfDay(), prefs.dayStartMin, prefs.nightStartMin)
        }
        applyGlobalNight(
            context = ctx,
            night = target,
            reason = "manual_toggle",
            pushToAmap = true,
            writeVehicle = true,
            force = true,
        )
        return target
    }

    /** 读取当前全车全局夜间态（优先 UiModeManager，回落配置 uiMode）。 */
    fun isGlobalNight(context: Context): Boolean {
        AutomationEngine.currentNightState(context)?.let { return it }
        return (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun evaluateTimeRule(context: Context, forceApply: Boolean, reason: String) {
        val prefs = Prefs(context)
        if (!prefs.dayNightEnabled || DayNight.normalizeMode(prefs.dayNightMode) != DayNight.MODE_FOLLOW_TIME) {
            return
        }
        val minute = currentMinuteOfDay()
        val desired = DayNight.isNight(minute, prefs.dayStartMin, prefs.nightStartMin)
        val prevRule = lastTimeRuleNight
        lastTimeRuleNight = desired
        if (!forceApply && prevRule != null && prevRule == desired) {
            return
        }
        applyGlobalNight(
            context = context,
            night = desired,
            reason = reason,
            pushToAmap = true,
            writeVehicle = true,
            force = forceApply,
        )
    }

    private fun currentMinuteOfDay(): Int {
        val cal = Calendar.getInstance()
        return DayNight.minuteOfDay(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
    }

    /**
     * 执行车机全局日夜切换：
     * 1. Android 全局 `UiModeManager.setNightMode` + `Settings.Secure.ui_night_mode`
     * 2. 车机 AdaptAPI `ICarFunction(0x20150100)` + `Device.setDayNightMode`（工作线程）
     * 3. 推送高德地图日夜广播 `10048`（非跟随高德模式）
     */
    fun applyGlobalNight(
        context: Context,
        night: Boolean,
        reason: String,
        pushToAmap: Boolean,
        writeVehicle: Boolean = true,
        force: Boolean = false,
    ) {
        val ctx = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        val currentGlobal = isGlobalNight(ctx)
        if (!force && currentGlobal == night && lastAppliedNight == night) {
            return
        }
        if (!force && lastAppliedNight == night && now - lastWriteAtMs < WRITE_DEBOUNCE_MS) {
            return
        }
        lastAppliedNight = night
        lastWriteAtMs = now

        val prefs = Prefs(ctx)
        prefs.setLastAppliedNight(night)

        val uiOk = writeAndroidGlobalNightMode(ctx, night, reason)
        Logx.i(
            LogTags.THEME,
            "执行全车全局日夜切换",
            "night" to night,
            "reason" to reason,
            "uiOk" to uiOk,
            "writeVehicle" to writeVehicle,
            "pushToAmap" to pushToAmap,
        )

        worker.post {
            if (writeVehicle) {
                val carMode = if (night) DayNightSource.DISPLAY_NIGHT else DayNightSource.DISPLAY_DAY
                AdaptapiDayNight.writeVehicleDayNightMode(ctx, carMode)
            }
            if (pushToAmap) {
                sendDayNightToAmap(ctx, prefs, night)
            }
        }
    }

    private fun writeAndroidGlobalNightMode(context: Context, night: Boolean, reason: String): Boolean {
        val mode = if (night) UiModeManager.MODE_NIGHT_YES else UiModeManager.MODE_NIGHT_NO
        var ok = false
        runCatching {
            val um = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            if (um != null) {
                um.nightMode = mode
                ok = true
            }
        }.onFailure { t ->
            Logx.w(LogTags.THEME, "UiModeManager.setNightMode 失败", t, "mode" to mode, "reason" to reason)
        }
        runCatching {
            Settings.Secure.putInt(context.contentResolver, "ui_night_mode", mode)
        }.onFailure { t ->
            Logx.d(LogTags.THEME, "写入 Settings.Secure.ui_night_mode 失败", "mode" to mode, "reason" to t.message)
        }
        return ok
    }

    private fun ensureAmapReceiver(context: Context) {
        if (amapReceiverRegistered) return
        synchronized(this) {
            if (amapReceiverRegistered) return
            runCatching {
                context.registerReceiver(amapReceiver, IntentFilter(AmapDayNight.ACTION_SEND))
                amapReceiverRegistered = true
            }.onFailure { t ->
                Logx.w(LogTags.THEME, "注册高德日夜广播接收器失败", t)
            }
        }
    }

    private fun updateTimeReceiver(context: Context, need: Boolean) {
        synchronized(this) {
            if (need && !timeReceiverRegistered) {
                runCatching {
                    val filter = IntentFilter().apply {
                        addAction(Intent.ACTION_TIME_TICK)
                        addAction(Intent.ACTION_TIME_CHANGED)
                        addAction(Intent.ACTION_TIMEZONE_CHANGED)
                    }
                    context.registerReceiver(timeReceiver, filter)
                    timeReceiverRegistered = true
                }.onFailure { t ->
                    Logx.w(LogTags.THEME, "注册固定时间日夜监听失败", t)
                }
            } else if (!need && timeReceiverRegistered) {
                runCatching { context.unregisterReceiver(timeReceiver) }
                timeReceiverRegistered = false
            }
            Unit
        }
    }

    private fun amapTargetPackages(context: Context, prefs: Prefs): List<String> {
        val candidates = linkedSetOf(
            "com.autonavi.amapauto",
            "com.autonavi.amapautp.yh",
            "com.autonavi.amapautolite",
        )
        val extra = prefs.stringValue("daynight_extra_amap_pkg", "").trim()
        if (extra.isNotBlank()) candidates.add(extra)
        val pm = context.packageManager
        val installed = candidates.filter { pkg ->
            runCatching { pm.getPackageInfo(pkg, 0) != null }.getOrDefault(false)
        }
        return installed.ifEmpty { listOf("com.autonavi.amapauto") }
    }

    private fun sendDayNightToAmap(context: Context, prefs: Prefs, night: Boolean) {
        val mode = AmapDayNight.dayNightModeFor(night)
        for (pkg in amapTargetPackages(context, prefs)) {
            val intent = Intent(AmapDayNight.ACTION_RECV).apply {
                setPackage(pkg)
                setClassName(pkg, AmapDayNight.AMAP_RECEIVER)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(AmapDayNight.KEY_TYPE, AmapDayNight.KEY_TYPE_SET_DAY_NIGHT)
                putExtra(AmapDayNight.EXTRA_DAY_NIGHT_MODE, mode)
            }
            sendBroadcastSafe(context, intent)
        }
    }

    private fun queryAmapDayNight(context: Context, prefs: Prefs) {
        for (pkg in amapTargetPackages(context, prefs)) {
            val intent = Intent(AmapDayNight.ACTION_RECV).apply {
                setPackage(pkg)
                setClassName(pkg, AmapDayNight.AMAP_RECEIVER)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(AmapDayNight.KEY_TYPE, AmapDayNight.KEY_TYPE_QUERY_DAY_NIGHT)
            }
            sendBroadcastSafe(context, intent)
        }
    }

    private fun sendBroadcastSafe(context: Context, intent: Intent) {
        val sentAsUser = runCatching {
            val user = Process.myUserHandle()
            val m = Context::class.java.getMethod(
                "sendBroadcastAsUser",
                Intent::class.java,
                android.os.UserHandle::class.java,
            )
            m.invoke(context, intent, user)
            true
        }.getOrDefault(false)
        if (!sentAsUser) {
            runCatching { context.sendBroadcast(intent) }
        }
    }
}
