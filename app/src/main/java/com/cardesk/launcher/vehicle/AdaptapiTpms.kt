package com.cardesk.launcher.vehicle

import android.content.ComponentName
import android.content.Context
import android.os.IBinder
import com.cardesk.launcher.core.CarPlatform
import com.cardesk.launcher.core.Platforms
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.lang.reflect.Proxy

/**
 * AdaptAPI 的 **TPMS** 通道：四轮胎压。
 *
 * ## 取值通道
 *
 * 胎压**不是**从属性通道读的，而是走独立的 `TPMS` 接口。
 *
 * - 句柄是**单独 connect 的**：`TPMS.create(context)` → `registerConnectWatcher` → `connect()`，
 *   **不是** `iCar.getTpms()`；
 * - 模式判定：`tpms.isTirePressureCalibrationSupported(0|1)`
 *   —— 0 = ITPMS（间接胎压），1 = DTPMS（直接胎压）；
 * - 取值：`tpms.getTireState(pos)` → `getPressure()` / `getTemperature()`，
 *   以及 `tpms.registerTireStateMonitor(...)` 回调；
 * - **轮位映射**：
 *
 *   | 轮位 | TPMS pos | 我们的下标 |
 *   | --- | --- | --- |
 *   | 左前 FL | 1 | 0 |
 *   | 右前 FR | 3 | 1 |
 *   | 左后 RL | 2 | 2 |
 *   | 右后 RR | 4 | 3 |
 *
 *   （下标语义是 0=FL、1=FR、2=RL、3=RR。）
 *
 * ## 我们之前的问题
 *
 * 之前胎压是**写死 NaN** 的（`VehicleInfo.currentVehicleInfo` 里
 * `tires = floatArrayOf(NaN, NaN, NaN, NaN)`，根本没接任何数据源
 * 真机胎压卡永远是 `NaN`。这次把真正用的 TPMS 通道补上。
 *
 * ## 无效值
 *
 * 车端用 `Float.MIN_VALUE`（1.4E-45）表示「这个轮子的压力读不到」：
 * 单位取不到、availability 不是 `ACTIVE`、或者压力超上限 `637.5 kPa`
 * —— 三种情况都归一成这一个值（`TireStateManager.java:42,46`）。
 * 之前我们**原样返回**，桌面就会把 `1.4E-45` 当成一个真实的压力显示出来。
 * 现在统一在 [validPressure] 里过滤掉。
 */
object AdaptapiTpms {

    /** TPMS 位置 → 我们数组下标（0=FL、1=FR、2=RL、3=RR）。 */
    private val POS_TO_INDEX = mapOf(1 to 0, 3 to 1, 2 to 2, 4 to 3)

    private var tpms: Any? = null
    private var connected = false
    private var monitor: Any? = null

    /** 模式：0 = ITPMS（间接），1 = DTPMS（直接），-1 = 未知。 */
    private var mode = -1

    /**
     * 四轮胎压（**kPa**）；null = 不可读。
     *
     * 对外一律是 kPa：820A 车端给的就是 kPa（4383 诊断包 `240.00,227.50,…`），
     * E03 车端给的是 bar（诊断包 `2.08,2.05,…`），由 [toKpa] 按机型换算。
     */
    private var pressures: FloatArray? = null

    // ------------------------------------------------------------ 无效值约定

    /**
     * 厂商的**胎压物理上限**（`TireStateManager.UPPER_LIMIT = 637.5f`，
     * `TireStateManager.java:46`）。
     *
     * `637.5 kPa ≈ 92.5 psi`；车端 `update*TirePressure` 里
     * `newValue >= UPPER_LIMIT` 一律归一成「无效压力」。
     */
    const val PRESSURE_UPPER_LIMIT = 637.5f

    /**
     * 「这个压力就是没读到」的阈值（`TireStateManager.THRESHOLD = 1.0E-4f`，
     * `TireStateManager.java:45`）。
     *
     * 厂商的「无效压力」是 `INVALID_PRESSURE = Float.MIN_VALUE`（1.4E-45，
     * `TireStateManager.java:42`），它落在 `1e-4f` 以下，
     * 所以用 `p <= 1e-4f` 一条就能把 `Float.MIN_VALUE` 一起盖住。
     */
    const val PRESSURE_EPSILON = 1e-4f

    /**
     * 归一后的**物理下限**（kPa）。
     *
     * 传感器故障 / 轮子没装传感器时车端会给一个极小的值（E03 诊断包里出现过
     * `0.02 bar` = 2 kPa），它不是压力。低于 0.3 bar 一律当「读不到」，
     * 卡片显示 `--`，而不是把 `2 kPa` 当成真实胎压画出来。
     */
    const val PRESSURE_MIN_KPA = 30f

    /** bar → kPa。 */
    private const val BAR_TO_KPA = 100f

    /** 量级分界：小于它就是 bar（轿车胎压 1.5~4.0 bar）。 */
    private const val BAR_MAX = 10f

    /** 量级分界：小于它就是 psi（轿车胎压 22~58 psi；kPa 至少 150）。 */
    private const val PSI_MAX = 150f

    /** psi → kPa（与 `TireStateManager.convertToKpa` 用的同一个系数）。 */
    private const val PSI_TO_KPA = 0.14504f

    /** 车端**原值**的单位，按机型定（见 [resolveRawUnit]）。 */
    private enum class RawUnit { KPA, BAR, UNKNOWN }

    /** 当前机型下原值的单位；`connect()` 时判定一次，机型不会中途变。 */
    private var rawUnit: RawUnit = RawUnit.UNKNOWN

    /**
     * 过滤厂商的「无效压力」标记。
     *
     * 车端的约定（`TireStateManager`）：
     * - 单位取不到（`PaDTpmsUnitSetting` 为空 / 单位不认识）或
     *   availability 不是 `ACTIVE` → 返回 `Float.MIN_VALUE`（1.4E-45）；
     * - 压力 `>= 637.5f` → 同样归一成 `Float.MIN_VALUE`。
     *
     * 另外 `TireState` 的初值就是 `mPressure = Float.MIN_VALUE`
     * （`TireState.java:20`）—— 也就是说**从没更新过的轮子也是这个值**。
     *
     * 所以这些值**不是压力**，直接当成「读不到」。
     *
     * @return null = 读不到（厂商的无效值）
     */
    fun validPressure(raw: Float?): Float? {
        if (raw == null) return null
        // NaN 同样不是压力（比较运算对 NaN 恒 false，只能单独判）
        if (raw.isNaN()) return null
        // 无效标记 Float.MIN_VALUE(1.4E-45) 与「车端还没给值」的 0 都在这下面
        if (raw <= PRESSURE_EPSILON) return null
        val kpa = toKpa(raw)
        if (kpa < PRESSURE_MIN_KPA) return null
        // 换算后超出物理上限 → 厂商也把它归一成无效值
        if (kpa >= PRESSURE_UPPER_LIMIT) return null
        return kpa
    }

    /**
     * 按**机型**把车端原值换算成 **kPa**。
     *
     * `ITireState.getPressure()` 的单位跟着车机版本走，而接口上**没有任何单位字段**
     * （只有 `getPressure/getTemperature/getTireWarning`）：
     * - 820A：`TireStateManager.convertToKpa()` 已经按 `PaDTpmsUnitSetting` 换算过，
     *   原值就是 kPa（4383 诊断包 `240.00,227.50,…`）；
     * - E03：车端**没有**做这个换算，原值是车机显示单位（诊断包 `2.08,2.05,…` = bar）。
     *
     * E03 上若某版固件其实也换算过（给的是 kPa），bar 换算会顶到物理上限之外，
     * 这时退回量级判，不至于把 240 kPa 乘成 24000。
     */
    private fun toKpa(raw: Float): Float = when (rawUnit) {
        RawUnit.KPA -> raw
        RawUnit.BAR -> {
            val kpa = raw * BAR_TO_KPA
            if (kpa >= PRESSURE_MIN_KPA && kpa < PRESSURE_UPPER_LIMIT) kpa else normalizeByMagnitude(raw)
        }
        RawUnit.UNKNOWN -> normalizeByMagnitude(raw)
    }

    /**
     * 机型认不出（或 E03 的 bar 解释不成立）时按**量级**判单位：
     * 轿车胎压 1.5~4.0 bar = 150~400 kPa = 22~58 psi，三段互不重叠。
     */
    private fun normalizeByMagnitude(v: Float): Float = when {
        // bar：2.08 → 208 kPa
        v < BAR_MAX -> v * BAR_TO_KPA
        // psi：32 → 220 kPa
        v < PSI_MAX -> v / PSI_TO_KPA
        else -> v
    }

    /**
     * 按机型判定车端原值的单位。
     *
     * 判据与 cardesk 完全一致：`Platforms.detect()`（密度 + 长边）+ 设置里的
     * 「平台判定」手动覆盖（`prefs.platformOverride`）。
     */
    private fun resolveRawUnit(context: Context): RawUnit {
        val override = runCatching { Prefs(context).platformOverride }.getOrDefault(0)
        val platform = runCatching { Platforms.detect(context, override).platform }.getOrNull()
        val unit = when (platform) {
            CarPlatform.E820A -> RawUnit.KPA
            CarPlatform.E03 -> RawUnit.BAR
            else -> RawUnit.UNKNOWN
        }
        Logx.i(
            LogTags.SIGNAL,
            "胎压单位按机型判定",
            "platform" to (platform?.label ?: "未识别"),
            "override" to override,
            "unit" to unit.name,
        )
        return unit
    }

    /** 上次一次的模式（用于日志）。 */
    private var lastError: String? = null

    /**
     * 连接 TPMS（幂等）。
     *
     * `TPMS.create(context)` 返回的是
     * `IConnectable`，需要自己注册连接监听并。
     */
    fun connect(context: Context) {
        if (connected) return
        rawUnit = resolveRawUnit(context)
        val instance = runCatching {
            Class.forName("com.ecarx.xui.adaptapi.tpms.TPMS")
                .getMethod("create", Context::class.java)
                .invoke(null, context)
        }.getOrElse {
            lastError = "TPMS.create(): ${it.javaClass.simpleName}: ${it.message}"
            // 排障场景：真机胎压读不到时，要能一眼看出「是没这个类」还是「连不上」。
            Logx.w(LogTags.SIGNAL, "TPMS 通道不可用", it, "reason" to lastError)
            return
        }
        if (instance == null) {
            lastError = "TPMS.create() 返回 null"
            Logx.w(LogTags.SIGNAL, "TPMS 通道不可用", "reason" to lastError)
            return
        }
        tpms = instance
        registerConnectWatcher(instance)
        val ok = runCatching {
            instance.javaClass.getMethod("connect").invoke(instance)
        }.onFailure {
            lastError = "TPMS connect(): ${it.message}"
            Logx.w(LogTags.SIGNAL, "TPMS connect() 调用失败", it, "reason" to lastError)
        }.isSuccess
        connected = true
        Logx.i(LogTags.SIGNAL, "TPMS 通道已建立", "connectOk" to ok, "class" to instance.javaClass.name)
    }

    /** 注册连接监听（`IConnectable.IConnectWatcher` 是接口 → 动态代理）。 */
    private fun registerConnectWatcher(instance: Any) {
        runCatching {
            val watcherIface = Class.forName("com.ecarx.xui.adaptapi.binder.IConnectable\$IConnectWatcher")
            val proxy = Proxy.newProxyInstance(watcherIface.classLoader, arrayOf(watcherIface)) { proxyObj, method, args ->
                when (method.name) {
                    "onConnected" -> {
                        Logx.i(LogTags.SIGNAL, "TPMS 车机服务已连接")
                        init()
                        null
                    }
                    "onDisConnected" -> {
                        Logx.w(LogTags.SIGNAL, "TPMS 车机服务断开")
                        null
                    }
                    "hashCode" -> System.identityHashCode(proxyObj)
                    "equals" -> (args?.firstOrNull() === proxyObj)
                    "toString" -> "CarDeskTpmsConnectWatcher"
                    else -> null
                }
            }
            instance.javaClass.methods.firstOrNull {
                it.name == "registerConnectWatcher" && it.parameterCount == 1
            }?.invoke(instance, proxy)
        }.onFailure {
            Logx.w(LogTags.SIGNAL, "注册 TPMS 连接监听失败", it)
        }
    }

    /**
     * 初始化：判模式 + 读一次 + 注册变化监听。
     *
     *
     */
    private fun init() {
        val t = tpms ?: return
        mode = detectMode(t)
        Logx.i(LogTags.SIGNAL, "TPMS 模式", "mode" to mode, "name" to modeName(mode))
        readAll(t)
        registerMonitor(t)
    }

    /**
     * 模式判定。
     *
     * 0 = ITPMS、1 = DTPMS； 表示不支持。
     * 优先级是「DTPMS 覆盖 ITPMS」（后判的会覆盖前面的）。
     */
    private fun detectMode(t: Any): Int {
        var m = -1
        for (candidate in intArrayOf(0, 1)) {
            val status = runCatching {
                t.javaClass.methods.firstOrNull {
                    it.name == "isTirePressureCalibrationSupported" && it.parameterCount == 1
                }?.invoke(t, candidate)
            }.getOrNull() ?: continue
            val name = status?.toString()?.lowercase() ?: continue
            if (!name.contains("notavailable")) {
                m = candidate
                Logx.i(
                    LogTags.SIGNAL,
                    "TPMS 支持状态",
                    "mode" to candidate,
                    "status" to status,
                )
            }
        }
        return m
    }

    /** 读一次四个轮子的胎压。 */
    private fun readAll(t: Any) {
        val getState = t.javaClass.methods.firstOrNull {
            it.name == "getTireState" && it.parameterCount == 1
        } ?: run {
            lastError = "TPMS 没有 getTireState(pos)"
            Logx.w(LogTags.SIGNAL, "TPMS 取值接口缺失", "reason" to lastError)
            return
        }
        val out = FloatArray(4) { Float.NaN }
        var any = false
        for ((pos, index) in POS_TO_INDEX) {
            val state = runCatching { getState.invoke(t, pos) }.getOrNull() ?: continue
            val raw = readRawPressure(state) ?: continue
            val pressure = validPressure(raw)
            if (pressure == null) {
                // 厂商的「无效压力」标记（Float.MIN_VALUE / 超上限）—— 不是压力，记一笔。
                Logx.w(LogTags.SIGNAL, "胎压是厂商的无效值（忽略）", "pos" to pos, "raw" to raw)
                continue
            }
            out[index] = pressure
            any = true
        }
        if (!any) {
            Logx.w(LogTags.SIGNAL, "TPMS 读取胎压失败", "mode" to mode)
            return
        }
        publish(out)
    }

    /**
     * 读一个轮子的**原始**胎压（反射 `getPressure()`）。
     *
     * 返回的是车端的原值，**没过滤** —— 过滤见 [validPressure]。
     */
    private fun readRawPressure(state: Any): Float? = runCatching {
        state.javaClass.methods.firstOrNull {
            it.name == "getPressure" && it.parameterCount == 0
        }?.invoke(state) as? Float
    }.getOrNull()

    /**
     * 读一个轮子的胎压；**读不到返回 null**。
     *
     * 车端返回的「无效值」（`Float.MIN_VALUE` / 超上限）在这里就被滤掉，
     * 不能让它进 [pressures] —— 桌面会把 1.4E-45 当成一个真实的压力显示。
     */
    private fun readPressure(state: Any): Float? = validPressure(readRawPressure(state))

    /** 注册胎压变化监听。 */
    private fun registerMonitor(t: Any) {
        runCatching {
            val monitorIface = Class.forName("com.ecarx.xui.adaptapi.tpms.TPMS\$ITireStateMonitor")
            val proxy = Proxy.newProxyInstance(monitorIface.classLoader, arrayOf(monitorIface)) { proxyObj, method, args ->
                when (method.name) {
                    "onTireStateChanged" -> {
                        val pos = args?.getOrNull(0) as? Int ?: 0
                        val state = args?.getOrNull(1)
                        val index = POS_TO_INDEX[pos]
                        if (index != null && state != null) {
                            readPressure(state)?.let { p ->
                                val cur = pressures?.copyOf() ?: FloatArray(4) { Float.NaN }
                                cur[index] = p
                                publish(cur)
                            }
                        }
                        null
                    }
                    "hashCode" -> System.identityHashCode(proxyObj)
                    "equals" -> (args?.firstOrNull() === proxyObj)
                    "toString" -> "CarDeskTireStateMonitor"
                    else -> null
                }
            }
            t.javaClass.methods.firstOrNull {
                it.name == "registerTireStateMonitor" && it.parameterCount == 1
            }?.invoke(t, proxy)
            monitor = proxy
            Logx.i(LogTags.SIGNAL, "TPMS 变化监听已注册")
        }.onFailure {
            Logx.w(LogTags.SIGNAL, "注册 TPMS 变化监听失败", it)
        }
    }

    /** 发布胎压（只在变化时记一条 INFO）。 */
    private fun publish(next: FloatArray) {
        val old = pressures
        pressures = next
        if (old != null && old.contentEquals(next)) return
        Logx.i(
            LogTags.SIGNAL,
            "胎压变化",
            "from" to (old?.joinToString(",") ?: "无"),
            "to" to next.joinToString(","),
            "unit" to "kPa",
        )
    }

    /** 断开（切通道时调用）。 */
    fun disconnect() {
        val t = tpms
        val m = monitor
        if (t != null && m != null) {
            runCatching {
                t.javaClass.methods.firstOrNull {
                    it.name == "unregisterTireStateMonitor" && it.parameterCount == 1
                }?.invoke(t, m)
            }
        }
        connected = false
        tpms = null
        monitor = null
        mode = -1
        pressures = null
        rawUnit = RawUnit.UNKNOWN
    }

    // ------------------------------------------------------------ 对外取值

    /** 四轮胎压（**kPa**，顺序 FL/FR/RL/RR）；null = 不可读。 */
    fun tirePressures(): FloatArray? = pressures?.copyOf()

    /** 是否已经连上 TPMS。 */
    fun isAvailable(): Boolean = tpms != null

    /** 当前模式。 */
    fun tpmsMode(): Int = mode

    /** 最近一次失败原因。 */
    fun lastError(): String? = lastError

    private fun modeName(m: Int): String = when (m) {
        0 -> "ITPMS（间接胎压）"
        1 -> "DTPMS（直接胎压）"
        else -> "未知"
    }
}
