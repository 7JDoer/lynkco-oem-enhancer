package com.cardesk.launcher.vehicle

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cardesk.launcher.core.DayNightSource
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * AdaptAPI 的昼夜通道（`Device.getDayNightMode()`）—— 桌面「跟随光感」的真来源。
 *
 * ## 为什么必须是这条通道
 *
 * 车机日间模式功能值（`0x20150100`）在真车上恒为 **AUTO（跟随系统）**
 * （诊断包实测：`读取属性 func=0x20150100 value=538247427`），
 * AUTO 时它没有明暗信息，只能回落到「系统 UI 夜间态」——
 * 而 `UiModeManager.nightMode` 是**设置值**不是当前明暗，在没人写它的车机上是个死值。
 *
 * 真正给出**当前明暗**的是 AdaptAPI 的昼夜通道：
 * - `getDayNight()`：`1` 白天 / `2` 夜间；处于「跟随」时取车机光照信号 `Twlibrists`
 *   （`OFF`→夜间、`ON`→白天），这才是「光感」。
 * - `registerDayNightModeCallBack()`：车机明暗一变就回调
 *   `onDayNightChanged(显示态)` / `onDayNightModeChange(模式)`。
 *
 * 对标 App 读明暗走的就是这条通道（`DayNightController.readSystemNightUi`）。
 *
 * ## 实现方式
 *
 * `com.ecarx.xui.adaptapi.*` 只存在于车机 `/system` 分区，普通 APK 里没有实现，
 * 所以全部用**反射 + 动态代理**（与 `AdaptapiGateway` 同一套路）：
 * - `Device.create(context)` → `getDayNightMode()` → `getDayNight()`
 * - `IDayNightMode$IDayNightChangeCallBack` 用 `Proxy` 实现。
 *
 * `DeviceImpl` 与车控通道（`Car.create`）共用单例 `VehicleSignalManager`，
 * 所以开这条通道**不需要**额外的 binder 连接。
 *
 * 缺任何一环都只意味着「读不到光感」，按下一个来源回落，不会让桌面崩溃。
 */
object AdaptapiDayNight {

    private const val CLS_DEVICE = "com.ecarx.xui.adaptapi.device.Device"
    private const val CLS_IDAYNIGHT = "com.ecarx.xui.adaptapi.device.daynigntmode.IDayNightMode"
    private const val CLS_CALLBACK =
        "com.ecarx.xui.adaptapi.device.daynigntmode.IDayNightMode\$IDayNightChangeCallBack"
    /**
     * E03 原厂 `DayNightMode` 实现类（包名带 `daynigntmode` 拼写错；820A 是 `daynightmode`）。
     *
     * E03 原厂 `registerDayNightModeCallBack` 有逻辑 Bug：
     * `mModeCallBackList.isEmpty()` 时注册底层监听后直接 `return true`，漏掉把第一个回调加进列表。
     * 检测到该实现类时连续调用两次即可让回调真正入列。
     */
    private const val CLS_E03_DAYNIGHT_IMPL =
        "com.ecarx.xui.adaptapi.device.daynigntmode.DayNightMode"

    /** 挂载失败后的重试间隔（毫秒）。 */
    private const val RETRY_INTERVAL_MS = 5_000L

    /**
     * 重试间隔的上限（毫秒）—— 。
     *
     * 失败时逐次拉长（5 → 10 → 20 → 30 秒封顶），
     * 成功一次就复位回 [RETRY_INTERVAL_MS]。
     */
    private const val MAX_RETRY_INTERVAL_MS = 30_000L

    /** 连续失败多少次记一条日志（第一次必记）—— 。 */
    private const val FAIL_LOG_EVERY = 10

    /**
     * `getDayNight()` 返回不支持值（如 `0`）后的轮询退避间隔（毫秒）。
     *
     * 模拟器或部分车机固件的 `DayNightMode.getDayNight()` 会在不支持时打印
     * `Unknown DayNightMode value: 0 not supported` 并输出完整堆栈到 `System.err`。
     * 退避 30 秒可避免后台轮询刷屏；若车端主动推送 `onDayNightChanged` 回调，仍会立刻生效。
     */
    private const val UNSUPPORTED_BACKOFF_MS = 30_000L

    /**
     * 光感变化的合并延时（毫秒）。
     *
     * 对标 App 是 400ms（`scheduleApplyFollowSensorCoalesced`）：车机在明暗边界上
     * 会连着推好几帧，不合并会看到配色来回闪。
     */
    private const val DEBOUNCE_MS = 400L

    private val main = Handler(Looper.getMainLooper())

    private var device: Any? = null
    private var mode: Any? = null
    private var getDayNightMethod: Method? = null
    private var registered = false
    private var sensorHooked = false
    private var lastAttemptAt = 0L

    /** 反射自车机 `IDayNightMode` 的模式常量（820A=1/2/3，E03=0/1/2）。 */
    @Volatile
    private var modeDayConst = DayNightSource.DISPLAY_DAY
    @Volatile
    private var modeNightConst = DayNightSource.DISPLAY_NIGHT
    @Volatile
    private var modeAutoConst = DayNightSource.MODE_AUTO

    /** 挂载用的 application context（读不到时按节流重试要用）。 */
    private var appContext: Context? = null

    /** 待下发的夜间态（合并窗口内只保留最后一个）。 */
    private var pendingNight: Boolean? = null

    private val applyPending = Runnable {
        val night = pendingNight
        pendingNight = null
        if (night != null) listener?.invoke(night)
    }

    /** 光感变化回调（**主线程**触发）。 */
    @Volatile
    var listener: ((Boolean) -> Unit)? = null

    /**
     * 幂等挂载昼夜通道。
     *
     * 车机服务没连上时 `getDayNightMode()` 会抛 `CarNotConnectedException`，
     * 这里按 [RETRY_INTERVAL_MS] 节流重试。
     *
     * **设备句柄只建一次**：回调注册失败时只重试注册，不重建设备 ——
     * `DayNightMode` 构造时会在共享的 `VehicleSignalManager` 上注册信号回调，
     * 反复重建会攒出一串重复回调。
     *
     * @return true = 昼夜通道可用
     */
    fun attach(context: Context, force: Boolean = false): Boolean {
        ensureSensorHook()
        if (registered) return true
        appContext = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastAttemptAt < currentRetryIntervalMs()) return false
        lastAttemptAt = now
        // ① Device 实例**只建一次**：它的构造里会注册蓝牙 PBAP 广播接收器
        //    （厂商 `DeviceImpl` → `BtExtensionImpl` → `PbapExtensionImpl`），
        //    重建会攒出一串重复接收器。
        if (device == null && !createDevice(context)) {
            onAttachFailed()
            return false
        }
        // ② 昼夜通道：车机服务没连上时拿不到（`CarNotConnectedException`），可重试；
        //    但成功后**必须缓存**——`DayNightMode` 构造时会在共享的信号管理器上
        //    注册回调且不可反注册，反复建会攒出一串重复回调。
        if (mode == null && !createMode()) {
            onAttachFailed()
            return false
        }
        // ③ 回调注册（失败了下次再试，不重建上面两步）
        val ok = registerCallback(mode ?: return false)
        if (ok) {
            failCount = 0
            retryIntervalMs = RETRY_INTERVAL_MS
            Logx.i(
                LogTags.THEME,
                "接上车机昼夜通道",
                "device" to device?.javaClass?.name,
                "modeImpl" to mode?.javaClass?.name,
                "night" to nightUi(),
            )
        }
        return ok
    }

    /** 挂载双端统一的硬件光感传感器回调（`ISensor.SENSOR_TYPE_DAY_NIGHT` = 2101248）。 */
    private fun ensureSensorHook() {
        if (sensorHooked) return
        sensorHooked = true
        AdaptapiSensors.onDayNightSensorChanged = { sensorNight ->
            main.post {
                cachedNightUi = sensorNight
                lastUnsupportedAt = 0L
                post(sensorNight)
            }
        }
    }

    /**
     * 挂载失败后的退避。
     *
     * ## 失败要退避，失败日志要节流
     *
     * 之前不管成不成都按 [RETRY_INTERVAL_MS]（5 秒）重试，
     * 而失败时那一条 WARN 会**把异常对象整个记下来** ——
     * 于是「这台机器根本没有 AdaptAPI」这件事，
     * 会以 5 秒一条的速度刷满日志文件。
     *
     * 现在：
     * - 重试间隔**逐次拉长**（5 → 10 → 20 → 30 秒封顶），
     *   成功一次就复位；
     * - 失败日志**第一次必记、之后每第 10 次记一条**。
     *
     * 真车上这条通道第一次就接上了（不触发退避）；
     * 模拟器上没有 AdaptAPI（会退避，日志也就不再刷屏）。
     */
    private fun onAttachFailed() {
        failCount++
        retryIntervalMs = (retryIntervalMs * 2).coerceAtMost(MAX_RETRY_INTERVAL_MS)
        if (failCount % FAIL_LOG_EVERY != 1) return
        Logx.w(
            LogTags.THEME,
            "接车机昼夜通道仍不可用（已退避重试）",
            "连续失败次数" to failCount,
            "下次重试间隔ms" to retryIntervalMs,
        )
    }

    /** 连续失败次数。 */
    private var failCount = 0

    /** 当前的重试间隔（失败时逐次拉长）。 */
    @Volatile
    private var retryIntervalMs = RETRY_INTERVAL_MS

    /** 当前的重试间隔。 */
    private fun currentRetryIntervalMs(): Long = retryIntervalMs

    /** 建 Device 实例。 */
    private fun createDevice(context: Context): Boolean = runCatching {
        val app = context.applicationContext
        val deviceCls = Class.forName(CLS_DEVICE)
        device = deviceCls.getMethod("create", Context::class.java).invoke(null, app)
        device != null
    }.getOrElse { t ->
        device = null
        // **这里不再逐次记 WARN** ——
        // 失败原因统一由 [onAttachFailed] 按「第一次 + 每第 10 次」记一条，
        // 异常对象本身（带栈）只在那几条里带出去。
        Logx.d(
            LogTags.THEME,
            "建设备失败",
            "reason" to "${t.javaClass.simpleName}: ${t.message}",
        )
        false
    }

    /** 取昼夜通道（`Device.getDayNightMode()`）。 */
    private fun createMode(): Boolean = runCatching {
        val dev = device ?: return@runCatching false
        val dn = dev.javaClass.getMethod("getDayNightMode").invoke(dev)
            ?: return@runCatching false
        mode = dn
        getDayNightMethod = runCatching { dn.javaClass.getMethod("getDayNight") }.getOrNull()
        true
    }.getOrElse { t ->
        mode = null
        getDayNightMethod = null
        // 同 [createDevice] —— 失败原因统一由 [onAttachFailed] 节流记。
        Logx.d(
            LogTags.THEME,
            "取昼夜通道失败",
            "reason" to "${t.javaClass.simpleName}: ${t.message}",
        )
        false
    }

    /**
     * 把已建好的 `Device` 句柄借给别的通道复用。
     *
     * `DeviceImpl` 的构造会在共享的 `VehicleSignalManager` 上注册信号回调，
     * 重复建实例会攒出一串重复接收器 —— 所以蓝牙通道（[AdaptapiBluetooth]）
     * 直接拿这里已有的句柄，不再自己 `Device.create` 一个。
     *
     * @return 句柄；null = 昼夜通道还没建（调用方自己建）
     */
    fun deviceForReuse(): Any? = device

    /**
     * 通过车机 AdaptAPI 全局接口写入全车日夜模式（工作线程调用）：
     * 1) `ICarFunction.setFunctionValue(FUNCTION_DAYMODE_SETTING, DAY/NIGHT/AUTO)`
     * 2) `Device.setDayNightMode(1=白天 / 2=夜间 / 3=自动光感)`
     *
     * @param carMode `1`=白天 / `2`=夜间 / `3`=自动光感
     */
    fun writeVehicleDayNightMode(context: Context, carMode: Int): Boolean {
        val funcVal = when (carMode) {
            DayNightSource.DISPLAY_DAY -> DayNightSource.VALUE_DAYMODE_DAY
            DayNightSource.DISPLAY_NIGHT -> DayNightSource.VALUE_DAYMODE_NIGHT
            DayNightSource.MODE_AUTO -> DayNightSource.VALUE_DAYMODE_AUTO
            else -> return false
        }
        var anyOk = false
        val funcOk = runCatching {
            VehicleController.gateway.setHvac(
                DayNightSource.FUNCTION_DAYMODE_SETTING,
                HvacIds.ZONE_GLOBAL,
                funcVal,
            )
        }.getOrDefault(false)
        if (funcOk) anyOk = true

        val dev = device ?: run {
            createDevice(context)
            device
        }
        // 820A DeviceImpl.setDayNightMode() 要求内部 mMode != null（必须先调过 getDayNightMode()），
        // 否则直接 return false；这里提前确保 mode 已初始化。
        if (dev != null && mode == null) {
            createMode()
        }
        val devOk = if (dev != null) {
            runCatching {
                val m = dev.javaClass.getMethod("setDayNightMode", Int::class.javaPrimitiveType)
                (m.invoke(dev, carMode) as? Boolean) ?: true
            }.onFailure { t ->
                Logx.d(LogTags.THEME, "Device.setDayNightMode 不可用", "mode" to carMode, "reason" to t.message)
            }.getOrDefault(false)
        } else {
            false
        }
        if (devOk) anyOk = true
        Logx.i(
            LogTags.THEME,
            "车机全局昼夜接口写入",
            "carMode" to carMode,
            "funcOk" to funcOk,
            "devOk" to devOk,
        )
        return anyOk
    }

    /** 最近一次有效读取或回调推送的夜间态快照（供主线程无锁读取，不触发 Binder IPC）。 */
    @Volatile
    private var cachedNightUi: Boolean? = null

    /** 上次 `getDayNight()` 返回不支持值（`nightFromDisplay == null`）的时刻（单调时钟）。 */
    @Volatile
    private var lastUnsupportedAt = 0L

    /**
     * 读取最近一次缓存的光感明暗（**主线程安全、零 Binder 开销**）。
     *
     * 缓存由三条路径自动更新：
     * 1. [attach] 成功时的首轮读取；
     * 2. 车机主动回调 `onDayNightChanged` / `onDayNightModeChange`；
     * 3. 后台线程 [VehicleSignalSampler] 定期调用 [pollNightUiIfNeeded]。
     */
    fun cachedNightUi(): Boolean? = AdaptapiSensors.dayNightSensorNight() ?: cachedNightUi

    /**
     * 供后台线程（[VehicleSignalSampler]）轮询光感并更新 [cachedNightUi]。
     *
     * - 通道未挂载时按指数退避重试 [attach]；
     * - 通道已挂载但固件返回不支持值（如 0）时按 [UNSUPPORTED_BACKOFF_MS] 退避，避免持续刷屏 `System.err`。
     */
    fun pollNightUiIfNeeded(): Boolean? {
        if (!registered) appContext?.let { attach(it) }
        if (mode == null || getDayNightMethod == null) return cachedNightUi
        val now = SystemClock.elapsedRealtime()
        if (lastUnsupportedAt > 0L && now - lastUnsupportedAt < UNSUPPORTED_BACKOFF_MS) {
            return cachedNightUi
        }
        return nightUi()
    }

    /**
     * 当前是不是夜间（**真·光感**，直接同步读取通道并刷新缓存）。
     *
     * 注意：此方法会通过反射触发一次跨进程读取，不应放在主线程 1Hz 刷新循环中；
     * 主线程请使用 [cachedNightUi]。
     *
     * @return true=夜间 / false=白天；null = 读不到（调用方回落到下一个来源）
     */
    fun nightUi(): Boolean? {
        ensureSensorHook()
        // 优先读双端常量完全一致的硬件光感传感器 `ISensor.SENSOR_TYPE_DAY_NIGHT` (2101248)：
        // 820A(Twlibrists) 与 E03(TwliBriSts) 均直接返回 2101249=白天 / 2101250=夜间，
        // 且不受车机当前是否设为 AUTO 模式影响。
        AdaptapiSensors.dayNightSensorNight(syncRead = true)?.let { sensorNight ->
            cachedNightUi = sensorNight
            lastUnsupportedAt = 0L
            return sensorNight
        }
        // 还没挂上时顺手再试一次（内部有节流 + **失败退避**）：
        // 车机服务连上后自然就接上了；一直连不上也不会每 5 秒就试一次。
        if (!registered) appContext?.let { attach(it) }
        val dn = mode ?: return null
        val m = getDayNightMethod ?: return null
        val value = runCatching { m.invoke(dn) as? Int }.getOrNull()
        val parsed = value?.let { DayNightSource.nightFromDisplay(it) }
        if (parsed != null) {
            cachedNightUi = parsed
            lastUnsupportedAt = 0L
        } else {
            cachedNightUi = null
            lastUnsupportedAt = SystemClock.elapsedRealtime()
        }
        return parsed
    }

    /**
     * 断开监听（视图销毁时调用）。
     *
     * 通道本身留着（下次还能用），只是不再往回调里派发。
     */
    fun detach() {
        listener = null
        main.removeCallbacks(applyPending)
        pendingNight = null
    }

    /**
     * 清空通道状态（**仅供单测**）。
     *
     * 这是一个进程级单测，真机上不该调用。
     */
    fun resetForTest() {
        detach()
        device = null
        mode = null
        getDayNightMethod = null
        registered = false
        sensorHooked = false
        lastAttemptAt = 0L
        appContext = null
        cachedNightUi = null
        lastUnsupportedAt = 0L
        failCount = 0
        retryIntervalMs = RETRY_INTERVAL_MS
        modeDayConst = DayNightSource.DISPLAY_DAY
        modeNightConst = DayNightSource.DISPLAY_NIGHT
        modeAutoConst = DayNightSource.MODE_AUTO
    }

    // ------------------------------------------------------------------ 回调注册

    /** 反射读取车机 `IDayNightMode` 的模式常量，兼容 820A（1/2/3）与 E03（0/1/2）。 */
    private fun resolveModeConstants() {
        runCatching {
            val cls = Class.forName(CLS_IDAYNIGHT)
            (cls.getField("DISPLAY_MODE_DAY").get(null) as? Int)?.let { modeDayConst = it }
            (cls.getField("DISPLAY_MODE_NIGHT").get(null) as? Int)?.let { modeNightConst = it }
            (cls.getField("DISPLAY_MODE_AUTO").get(null) as? Int)?.let { modeAutoConst = it }
        }
    }

    private fun registerCallback(dn: Any): Boolean = runCatching {
        resolveModeConstants()
        val cbCls = Class.forName(CLS_CALLBACK)
        val proxy = com.cardesk.launcher.core.SafeProxy.create(
            iface = cbCls,
            tag = LogTags.THEME,
            label = "CarDeskDayNightCallback",
        ) { method, args ->
            when (method.name) {
                "onDayNightChanged" -> {
                    val value = args?.getOrNull(0) as? Int ?: -1
                    main.post { runCatching { handleDisplay(value) } }
                    null
                }
                "onDayNightModeChange" -> {
                    val value = args?.getOrNull(0) as? Int ?: -1
                    // 在回调后台线程先解析实际明暗，避免在主线程发起同步 Binder nightUi() 调用
                    val resolvedNight = when {
                        value == DayNightSource.MODE_AUTO || (value == modeAutoConst && modeAutoConst != DayNightSource.DISPLAY_NIGHT) -> nightUi()
                        else -> DayNightSource.nightFromMode(value) ?: nightUi()
                    }
                    if (resolvedNight != null) {
                        main.post {
                            runCatching {
                                cachedNightUi = resolvedNight
                                lastUnsupportedAt = 0L
                                Logx.i(LogTags.THEME, "车机昼夜回调·模式", "mode" to value, "night" to resolvedNight)
                                post(resolvedNight)
                            }
                        }
                    }
                    null
                }
                else -> null
            }
        }
        val regMethod = dn.javaClass.getMethod("registerDayNightModeCallBack", cbCls)
        val ok = regMethod.invoke(dn, proxy) as? Boolean ?: false
        // 规避 E03 原厂 DayNightMode.registerDayNightModeCallBack 首次注册早退漏加回调的 Bug：
        // 首次调用仅注册底层 IPowerStatusListener 后即 return true，第二次调用才会把 proxy 加进列表。
        if (ok && dn.javaClass.name == CLS_E03_DAYNIGHT_IMPL) {
            runCatching { regMethod.invoke(dn, proxy) }
        }
        registered = ok
        ok
    }.getOrElse { t ->
        Logx.w(
            LogTags.THEME,
            "注册车机昼夜回调失败",
            t,
            "reason" to "${t.javaClass.simpleName}: ${t.message}",
        )
        false
    }

    private fun handleDisplay(display: Int) {
        val night = DayNightSource.nightFromDisplay(display) ?: return
        cachedNightUi = night
        lastUnsupportedAt = 0L
        Logx.i(LogTags.THEME, "车机昼夜回调·明暗", "display" to display, "night" to night)
        post(night)
    }

    private fun handleMode(modeValue: Int) {
        // 兼容 820A(1/2/3) 与 E03(IECarXCarPower 回调 1/2/3 或接口常量 0/1/2)：
        // 「跟随」时模式本身不定明暗 → 读一次实际明暗
        val night = when {
            modeValue == DayNightSource.MODE_AUTO || (modeValue == modeAutoConst && modeAutoConst != DayNightSource.DISPLAY_NIGHT) -> nightUi()
            else -> DayNightSource.nightFromMode(modeValue) ?: nightUi()
        } ?: return
        cachedNightUi = night
        lastUnsupportedAt = 0L
        Logx.i(LogTags.THEME, "车机昼夜回调·模式", "mode" to modeValue, "night" to night)
        post(night)
    }

    /** 合并窗口内只下发最后一次（避免明暗边界上配色来回闪）。 */
    private fun post(night: Boolean) {
        pendingNight = night
        main.removeCallbacks(applyPending)
        main.postDelayed(applyPending, DEBOUNCE_MS)
    }
}
