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
import com.cardesk.launcher.core.DayNight
import com.cardesk.launcher.core.DayNightSource
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SolarTimes
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.nav.AmapDayNight
import com.cardesk.launcher.vehicle.AdaptapiDayNight
import java.util.Calendar

/**
 * 领克 E03 原厂桌面增强模式全局日夜切换控制器。
 *
 * 支持三种自动切换模式 + 手动一键全局切换：
 * 1. **日落日出**（`MODE_FOLLOW_SUN`，默认）：按当地经纬度离线计算当日日出/日落时刻，
 *    监听系统分钟广播 `ACTION_TIME_TICK` 自动切换车机全局日夜并同步高德；
 * 2. **系统光感**（`MODE_FOLLOW_SENSOR`）：挂载车机 AdaptAPI `IDayNightMode` 光感回调并恢复车端 `AUTO` 模式，
 *    光感变化时同步系统全局 `UiModeManager` 与高德地图日夜；
 * 3. **固定时间**（`MODE_FOLLOW_TIME`）：监听系统分钟广播 `ACTION_TIME_TICK`（零高频轮询），按设定白天/夜间起止时刻
 *    自动调用车机全局日夜切换接口并同步高德。
 *
 * 全局日夜切换写入链路（保证原厂桌面、SystemUI 状态栏、底栏、设置页与车机全局一致）：
 * - Android 系统全局：`UiModeManager.setNightMode(YES/NO)`（需 `MODIFY_DAY_NIGHT_MODE`）+ `Settings.Secure.ui_night_mode`
 * - 车机 AdaptAPI 全局：`ICarFunction(0x20150100)` + `Device.setDayNightMode(1/2/3)`（后台单线程执行，零主线程阻塞）
 * - 高德同步：`AUTONAVI_STANDARD_BROADCAST_RECV` (`KEY_TYPE=10048`, `EXTRA_DAY_NIGHT_MODE=1/2`)
 */
object OemDayNightController {

    private const val WRITE_DEBOUNCE_MS = 600L

    /** 系统光感模式持续态滞回防抖窗口（5 秒），防止过短隧道/高架桥时屏幕与高德黑白频闪。 */
    private const val SENSOR_HYSTERESIS_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private var pendingSensorNight: Boolean? = null
    private var pendingSensorTask: Runnable? = null
    private val workerThread by lazy {
        HandlerThread("oem-daynight-worker").apply { start() }
    }
    private val worker by lazy { Handler(workerThread.looper) }

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var started = false

    @Volatile
    private var timeReceiverRegistered = false

    @Volatile
    private var lastAppliedNight: Boolean? = null

    @Volatile
    private var lastWriteAtMs = 0L

    /** 定时/日出日落模式下上一次分钟评估的结果，避免手动「立即切换」后 1 分钟内被 tick 立刻翻回去。 */
    @Volatile
    private var lastTimeRuleNight: Boolean? = null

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
        AdaptapiDayNight.listener = { sensorNight ->
            val c = appContext
            if (c != null) {
                main.post {
                    val p = Prefs(c)
                    if (!p.dayNightEnabled || DayNight.normalizeMode(p.dayNightMode) != DayNight.MODE_FOLLOW_SENSOR) {
                        cancelPendingSensorSwitch()
                        return@post
                    }
                    // 若新光感已与当前实际全局状态一致，取消未执行的反向切换（过滤高架桥/短隧道瞬间抖动）
                    if (isGlobalNight(c) == sensorNight) {
                        cancelPendingSensorSwitch()
                        return@post
                    }
                    if (pendingSensorNight == sensorNight && pendingSensorTask != null) {
                        return@post
                    }
                    cancelPendingSensorSwitch()
                    pendingSensorNight = sensorNight
                    val task = Runnable {
                        pendingSensorTask = null
                        val want = pendingSensorNight ?: return@Runnable
                        pendingSensorNight = null
                        val latestPrefs = Prefs(c)
                        if (latestPrefs.dayNightEnabled &&
                            DayNight.normalizeMode(latestPrefs.dayNightMode) == DayNight.MODE_FOLLOW_SENSOR
                        ) {
                            applyGlobalNight(
                                context = c,
                                night = want,
                                reason = "follow_sensor_cb_5s",
                                pushToAmap = true,
                                writeVehicle = false,
                            )
                        }
                    }
                    pendingSensorTask = task
                    main.postDelayed(task, SENSOR_HYSTERESIS_MS)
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
        val prefs = Prefs(ctx)
        val enabled = prefs.dayNightEnabled
        val mode = DayNight.normalizeMode(prefs.dayNightMode)

        updateTimeReceiver(
            ctx,
            need = enabled && (mode == DayNight.MODE_FOLLOW_SUN || mode == DayNight.MODE_FOLLOW_TIME),
        )

        if (!enabled) {
            lastTimeRuleNight = null
            cancelPendingSensorSwitch()
            Logx.i(LogTags.THEME, "自动日夜切换已关闭")
            return
        }

        if (mode != DayNight.MODE_FOLLOW_SENSOR) {
            cancelPendingSensorSwitch()
        }

        when (mode) {
            DayNight.MODE_FOLLOW_SUN -> {
                // 开机冷启动（fromStart=true）采用静默校验：若系统已处于目标日夜态，严禁强写 UiModeManager 触发桌面 recreate 闪烁
                evaluateTimeRule(
                    context = ctx,
                    forceApply = !fromStart,
                    reason = if (fromStart) "start_sun" else "switch_to_sun",
                )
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
                                pushToAmap = !fromStart,
                                writeVehicle = false,
                                force = !fromStart,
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
                    forceApply = !fromStart,
                    reason = if (fromStart) "start_time" else "switch_to_time",
                )
            }
        }
    }

    private fun cancelPendingSensorSwitch() {
        pendingSensorTask?.let { main.removeCallbacks(it) }
        pendingSensorTask = null
        pendingSensorNight = null
    }

    /**
     * 卸载增强桌面回退原厂前复原车机原厂自动日夜联动，并解绑全部监听与定时任务，确保不残留手动日/夜锁死状态。
     */
    fun restoreOemDefaultAndStop(context: Context) {
        val ctx = context.applicationContext
        val wasEnabled = runCatching { Prefs(ctx).dayNightEnabled }.getOrDefault(false)
        updateTimeReceiver(ctx, need = false)
        cancelPendingSensorSwitch()
        AdaptapiDayNight.listener = null
        started = false
        lastTimeRuleNight = null
        lastAppliedNight = null
        if (wasEnabled) {
            runCatching {
                AdaptapiDayNight.writeVehicleDayNightMode(ctx, DayNightSource.MODE_AUTO)
            }.onFailure { t ->
                Logx.w(LogTags.THEME, "卸载复原车机原厂自动日夜模式失败", t)
            }
            runCatching {
                val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
                um?.nightMode = UiModeManager.MODE_NIGHT_AUTO
            }
        }
        Logx.i(LogTags.THEME, "OemDayNightController 已停止并复原原厂日夜策略", "wasEnabled" to wasEnabled)
    }

    /** 手动一键切换全车全局日夜模式（返回切换后的目标状态：true=夜间，false=日间）。 */
    fun toggleGlobalNow(context: Context): Boolean {
        cancelPendingSensorSwitch()
        val ctx = context.applicationContext
        appContext = ctx
        val current = isGlobalNight(ctx)
        val target = !current
        // 若正处于日落日出或固定时间模式，记录当前时段判定值，防止下一个 ACTION_TIME_TICK 立刻把手动切换翻回去
        val prefs = Prefs(ctx)
        if (prefs.dayNightEnabled) {
            val mode = DayNight.normalizeMode(prefs.dayNightMode)
            if (mode == DayNight.MODE_FOLLOW_SUN || mode == DayNight.MODE_FOLLOW_TIME) {
                lastTimeRuleNight = resolveScheduledNight(ctx, prefs, mode)
            }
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
        val umNight = runCatching {
            val um = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            when (um?.nightMode) {
                UiModeManager.MODE_NIGHT_YES -> true
                UiModeManager.MODE_NIGHT_NO -> false
                else -> null
            }
        }.getOrNull()
        if (umNight != null) return umNight
        return (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
    }

    private fun resolveScheduledNight(context: Context, prefs: Prefs, mode: Int): Boolean {
        val minute = currentMinuteOfDay()
        return if (mode == DayNight.MODE_FOLLOW_SUN) {
            val sun = SolarTimes.todayWindow(context, prefs)
            DayNight.isNight(minute, sun.sunriseMin, sun.sunsetMin)
        } else {
            DayNight.isNight(minute, prefs.dayStartMin, prefs.nightStartMin)
        }
    }

    private fun evaluateTimeRule(context: Context, forceApply: Boolean, reason: String) {
        val prefs = Prefs(context)
        if (!prefs.dayNightEnabled) return
        val mode = DayNight.normalizeMode(prefs.dayNightMode)
        if (mode != DayNight.MODE_FOLLOW_SUN && mode != DayNight.MODE_FOLLOW_TIME) {
            return
        }
        val desired = resolveScheduledNight(context, prefs, mode)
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
        if (!force && currentGlobal == night) {
            lastAppliedNight = night
            lastWriteAtMs = now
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

    private fun updateTimeReceiver(context: Context, need: Boolean) {
        synchronized(this) {
            if (need && !timeReceiverRegistered) {
                runCatching {
                    val filter = IntentFilter().apply {
                        addAction(Intent.ACTION_TIME_TICK)
                        addAction(Intent.ACTION_TIME_CHANGED)
                        addAction(Intent.ACTION_TIMEZONE_CHANGED)
                        addAction(Intent.ACTION_DATE_CHANGED)
                    }
                    context.registerReceiver(timeReceiver, filter)
                    timeReceiverRegistered = true
                }.onFailure { t ->
                    Logx.w(LogTags.THEME, "注册定时日夜监听失败", t)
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
