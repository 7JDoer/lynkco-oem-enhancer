package com.cardesk.launcher.vehicle

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.lang.reflect.Proxy

/**
 * 第三级真实信号通道：反射 ECARX 私有 `ecarx.car.ECarXCar`。
 *
 * 里车门/续航/胎压的降级链是
 *   AdaptAPI 属性（SIG_DST_TO_EMPTY / SIG_SCR_DST_TO_EMPTY 等信号 id）
 *   PHEV DTE → 4 个 SENSOR_ENDURANCE → `car.RANGE_REMAINING` 广播。
 * 这里把第二级（ECarXCar 的 SignalManager）单独抽出来：即使 AdaptAPI 的空调通道可用，
 * 续航/车门这类信号也常常只能从 SignalManager 拿到。
 *
 * ## 修正（真机 4383 诊断包）
 *
 * 之前这条通道**从来没连上过**，日志里也没有一条成功记录。根因是取 manager 的方法名错了：
 *
 * - 我们写的是；
 * -写的是
 *   **`ecarxCar.getCarManager("car_signal")`**，
 *   PHEV 那条才是 `getCarManager("car_publicattribute").getECarXCarPhevManager()`。
 *
 * 还会在 之后**延迟 1.5 秒**再去取 manager
 * （的 `postDelayed(..., 1500L)`），
 * 因为服务那会儿还没起来 —— 我们现在也照做。
 *
 * ## 车门读法
 *
 * 读车门用的是 **car_signal 管理器上的无参 getter**
 *
 * `java
 * {"getDoorDrvrSts", "getDoorPassSts", "getDoorDrvrReSts", "getDoorPassReSts",
 *  "getHoodSts", "getTrSts"}
 * `
 *
 * 取值口径是 `interpretDoorSignal`：`0` = 关、`1` = 开、其它 = 读不出来。
 * 我们之前用的是 `getSignalValue(int)`，这台车上的 manager 没有这个方法 → 永远读不到。
 *
 * 所有调用都可能失败（不同固件的类名/方法名不一致），失败返回 null，由调用方继续降级。
 */
object EcarxSignals {

    private val main = Handler(Looper.getMainLooper())

    private var car: Any? = null
    private var signalManager: Any? = null
    /** 当前 `signalManager` 是否来自已绑定的 `ECarXCar.getCarManager("car_signal")`。 */
    private var signalManagerFromCar = false
    private var phevManager: Any? = null
    private var airqlyManager: Any? = null
    private var connected = false
    private var lastError: String? = null

    /**
     * 车机是否使用 E03/CMA `DoorSts2` 枚举（`0=Ukwn, 1=Opend, 2=Clsd`）。
     * 通过检查 `ecarx.car.hardware.annotation.DoorSts2` 是否存在于运行时类路径动态判定。
     */
    private val hasDoorSts2Enum: Boolean by lazy {
        runCatching { Class.forName("ecarx.car.hardware.annotation.DoorSts2") }.isSuccess
    }

    /** 当前运行环境是否为 E03/CMA `DoorSts2` 平台（供车身/VHAL 保护分支判定）。 */
    fun isDoorSts2Platform(): Boolean = hasDoorSts2Enum

    /**
     * `car_signal` 信号变化回调（车门 / 引擎盖 / 后备箱 / 续航那几个 id）。
     *
     * 是事件驱动的：信号一变就。
     * 桌面每秒轮询一次，车门开了最多要等 1 秒 —— 这里把变化接出来，
     * 让桌面立刻刷新。
     */
    @Volatile
    var onSignalChanged: (() -> Unit)? = null

    /**
     * 仅在车身开闭（四门 / 前机盖 / 后备箱）信号变化时触发的实时回调。
     * 用于唤醒后台采样线程做一次轻量快采（避免被高频电瓶电压抖动刷屏）。
     */
    @Volatile
    var onBodySignalChanged: (() -> Unit)? = null

    /**
     * 挡位信号变化回调（`car_signal` 通道的 [SIG_GEAR]）。
     *
     * 只在这个信号**真的变了**的时候触发，参数是归一化后的挡位字符
     * （`D` / `R` / `N` / `P`；读不出来或值不在已知口径内则不会回调），
     * 具体映射由 `CarSignalMath.gearFromSignal` 统一负责。
     */
    @Volatile
    var onGearChanged: ((Char?) -> Unit)? = null

    /** 常量（内联的 id）。 */
    const val SIG_DOOR_DRVR = 29207
    const val SIG_DOOR_PASS = 29211
    const val SIG_DOOR_DRVR_RE = 29206
    const val SIG_DOOR_PASS_RE = 29210
    const val SIG_HOOD = 29222
    const val SIG_TRUNK = 29268
    const val SIG_DST_TO_EMPTY = 29524
    const val SIG_SCR_DST_TO_EMPTY = 29720

    private val BODY_SIGNAL_IDS = setOf(
        SIG_DOOR_DRVR, SIG_DOOR_PASS, SIG_DOOR_DRVR_RE, SIG_DOOR_PASS_RE,
        SIG_HOOD, SIG_TRUNK,
    )

    /** 电瓶电压信号 id = 29386（`car_signal` 通道，单位 V）。 */
    const val SIG_BATTERY_VOLTAGE = 29386

    /** 方控语音键实时按下/抬起信号 id = 29498（1=按下，0=抬起）。 */
    const val SIG_VOICE = 29498

    @Volatile
    var onVoiceKeySignal: ((Boolean) -> Unit)? = null

    @Volatile
    private var lastVoiceSignalDown = false

    /**
     * 挡位信号 id = 29693（`car_signal` 通道）。
     *
     * 实车口径：`1` = D、`2` = R、`3` = N、`0` 或 `4` = P；
     * 具体映射在 `CarSignalMath.gearFromSignal` 里。
     * 这个 id 必须进 [SignalFilter] 白名单才会回调；同时 [gear] 也能直接读，
     * 供轮询兜底（回调丢失时不至于完全读不到挡位）。
     */
    const val SIG_GEAR = 29693

    /** 同一次信号回调里最多每 [GEAR_CALLBACK_PROBE_INTERVAL_MS] 读一次挡位，避免被高频信号拖慢。 */
    private const val GEAR_CALLBACK_PROBE_INTERVAL_MS = 250L

    /** 上一次通过回调识别出的挡位；null = 还没识别过一次。 */
    private var lastGearSignal: Char? = null

    /** 是否已经通过回调识别出过挡位（用来区分「第一次读到」和「一直为 null」）。 */
    private var gearSignalSeen = false

    /** 上次在回调里探测挡位的时间（毫秒，`System.currentTimeMillis` 口径）。 */
    private var lastGearProbeAt = 0L

    /**
     * ——**6 项**：4 门 + 引擎盖 + 后备箱。
     *
     * 每一项列了**两种拼写**：里写的是 `getDoorDrvrSts`
     * 但真机（以及用户给的图）上是 `getDoorDrvSts`（少一个 r）——
     * 两种都试，先试拼写。
     */
    private val DOOR_GETTERS = arrayOf(
        arrayOf("getDoorDrvrSts", "getDoorDrvSts"),      // 主驾门 = 左前
        arrayOf("getDoorPassSts"),                      // 副驾门 = 右前
        arrayOf("getDoorDrvrReSts", "getDoorDrvReSts"), // 主驾后门 = 左后
        arrayOf("getDoorPassReSts"),                    // 副驾后门 = 右后
        arrayOf("getHoodSts"),                          // 引擎盖
        arrayOf("getTrSts"),                            // 后备箱
    )

    /** connect 之后延迟这么久再去取 manager。 */
    private const val MANAGER_DELAY_MS = 1500L

    /**
     * 「这一条通道不存在」的日志限频（毫秒）。
     *
     * 桌面每秒调一次 [connect]，不限频的话日志会被同一条刷爆
     * （真机诊断包里 `ECarXCar 信号通道不可用（类不存在）` 刷了几百行）。
     */
    private const val UNAVAILABLE_LOG_INTERVAL_MS = 60_000L

    /**
     * 直取 `CarSignalManager` 的重试间隔（毫秒）。
     *
     * 桌面每秒调一次 [connect]；拿不到时不用每秒都去反射一遍。
     */
    private const val DIRECT_RETRY_MS = 30_000L

    /** `ECarXCar` 的候选类名（不同固件的包名不一样）。 */
    private val ECARX_CAR_CLASSES = arrayOf(
        "ecarx.car.ECarXCar",
        "ecarx.car.hardware.ECarXCar",
        "com.ecarx.car.ECarXCar",
        "ecarx.vehicle.ECarXCar",
    )

    /**
     * `CarSignalManager` 的候选类名。
     *
     * 文档口径（`vehicle-body-signals-read.md` §2 / §3.1）：
     * 四门 + 机盖 + 后备箱的开合 getter 都在**这个类**上
     * （`getDoorDrvrSts` / `getHoodSts` / `getTrSts` …），
     * 事件回调是它嵌套类 `CarSignalEventCallback`。
     */
    private val SIGNAL_MANAGER_CLASSES = arrayOf(
        "ecarx.car.hardware.signal.CarSignalManager",
        "com.ecarx.car.hardware.signal.CarSignalManager",
    )

    /** 类可用性的缓存（`null` = 还没探测过）。 */
    private var cachedAvailable: Boolean? = null

    /** 找到的 `ECarXCar` 类（`null` = 这台车上没有）。 */
    private var ecarxCarClass: Class<*>? = null

    /** 找到的 `CarSignalManager` 类（`null` = 这台车上没有）。 */
    private var signalManagerClass: Class<*>? = null

    /** 上次打「通道不可用」日志的时刻。 */
    private var lastUnavailableLogAt = 0L

    /** 上次尝试直取 `CarSignalManager` 的时刻。 */
    private var lastDirectAttemptAt = 0L

    /**
     * `ecarx.car.ECarXCar` / `CarSignalManager` 这两个类在不在。
     *
     * 结果**缓存**起来： 会被桌面每秒调一次
     * （`currentVehicleInfo` → `EcarxSignals.connect`），
     * 非 ECARX 车机上每次都抛一次 太浪费。
     *
     * 注意口径：**两个类任意一个在就算这条通道有戏** ——
     * 就算 `ECarXCar` 不在（真机实测就是不在），
     * 也可能是 `CarSignalManager` 能直接拿到。
     */
    fun isAvailable(): Boolean {
        cachedAvailable?.let { return it }
        val car = findClass(ECARX_CAR_CLASSES)
        val mgr = findClass(SIGNAL_MANAGER_CLASSES)
        ecarxCarClass = car
        signalManagerClass = mgr
        val ok = car != null || mgr != null
        cachedAvailable = ok
        if (!ok) {
            // 排障场景：非 ECARX 车机上必然探测不到，说明「续航/车门为什么读不到」。
            Logx.d(
                LogTags.SIGNAL,
                "ECarXCar 信号通道探测失败",
                "reason" to "ECarXCar 与 CarSignalManager 两个类都不存在",
            )
        } else {
            Logx.i(
                LogTags.SIGNAL,
                "ECarXCar 信号通道类可用",
                "ecarxCar" to (car?.name ?: "无"),
                "signalManager" to (mgr?.name ?: "无"),
            )
        }
        return ok
    }

    /** 在候选名单里找第一个存在的类。 */
    private fun findClass(names: Array<String>): Class<*>? {
        for (name in names) {
            runCatching { Class.forName(name) }.getOrNull()?.let { return it }
        }
        return null
    }

    /** 「这一条通道不存在」的日志（限频，别刷屏）。 */
    private fun logUnavailable(reason: String) {
        val now = System.currentTimeMillis()
        if (now - lastUnavailableLogAt < UNAVAILABLE_LOG_INTERVAL_MS) return
        lastUnavailableLogAt = now
        Logx.d(LogTags.SIGNAL, "ECarXCar 信号通道不可用", "reason" to reason)
    }

    /** 幂等连接；返回是否可用。 */
    fun connect(context: Context): Boolean {
        if (connected && signalManager != null) return true
        if (!isAvailable()) {
            logUnavailable("类不存在")
            return false
        }
        // 已经建过连接、只是 manager 还没就绪 → 只再试一次取 manager，
        // **不要重复 createCar**（服务只允许一个连接，重复建会抛异常）。
        if (car != null) {
            val cls = ecarxCarClass ?: return tryDirectSignalManager(context)
            resolveManagers(cls)
            return connected
        }
        // 排障场景：信号通道是独立于空调通道的一条链路，连不上要说清楚。
        Logx.d(LogTags.SIGNAL, "连接 ECarXCar 信号通道")
        val cls = ecarxCarClass
        val ok = if (cls == null) {
            // 这台车上没有 ECarXCar → 试试直接拿 CarSignalManager
            logUnavailable("ECarXCar 类不存在")
            tryDirectSignalManager(context)
        } else {
            runCatching {
                val connection = object : ServiceConnection {
                    override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                        // 服务连上后**立刻**取一次 manager（不等延迟）。
                        Logx.i(LogTags.SIGNAL, "ECarXCar 服务已连接", "pkg" to (name?.packageName ?: ""))
                        resolveManagers(cls)
                    }

                    override fun onServiceDisconnected(name: ComponentName?) {
                        Logx.w(LogTags.SIGNAL, "ECarXCar 服务已断开", "pkg" to (name?.packageName ?: ""))
                        signalManager = null
                        signalManagerFromCar = false
                        phevManager = null
                        connected = false
                    }
                }
                car = create(cls, context, connection)
                val instance = car ?: return false
                instance.javaClass.methods.firstOrNull { it.name == "connect" && it.parameterTypes.isEmpty() }
                    ?.invoke(instance)
                // connect 之后延迟 1.5 秒再取 manager（服务那会儿还没完全就绪）。
                main.postDelayed({ resolveManagers(cls) }, MANAGER_DELAY_MS)
                // 立刻先试一次，manager 已经是现成的就不用等。
                resolveManagers(cls)
                connected = signalManager != null
                if (connected) {
                    Logx.i(LogTags.SIGNAL, "ECarXCar 信号通道连接成功", "phevManager" to (phevManager != null))
                } else {
                    Logx.d(LogTags.SIGNAL, "ECarXCar 信号通道异步建连中（等待 onServiceConnected）")
                }
                connected
            }.getOrElse {
                lastError = it.toString()
                Logx.w(LogTags.SIGNAL, "ECarXCar 信号通道连接异常", it, "reason" to lastError)
                false
            }
        }
        // ECarXCar 已创建实例时，连接是异步的（onServiceConnected 会回调 resolveManagers），
        // 绝不能立刻回落 tryDirectSignalManager —— E03 的 CarSignalManager() 无参构造器内部
        // mMgr == null，会造出僵尸实例并把后续真实连接挡住。
        if (!ok && car == null) return tryDirectSignalManager(context)
        return ok
    }

    /**
     * **直接**拿 `CarSignalManager`（不走 `ECarXCar`）。
     *
     * ## 为什么需要这一条
     *
     * 真机（领克 dcy11 / Android 9）诊断包里，
     * `ECarXCar 信号通道不可用（类不存在）` 刷了几百行 —— 这台车机上
     * **没有** `ecarx.car.ECarXCar`，所以「源1」整档失效。
     *
     * 但文档口径里，四个门的 getter 挂在 **`ecarx.car.hardware.signal.CarSignalManager`**
     * 这个类上（事件回调还是它自己的嵌套类）。
     * 于是这里直接试这个类：
     * - 静态工厂方法（`getInstance` / `create` / `getCarSignalManager` …）；
     * - 公开构造器（无参 / 带 Context）。
     *
     * 拿不到就安静返回 false（这一档就当没有，不影响别的档）。
     */
    private fun tryDirectSignalManager(context: Context): Boolean {
        val cls = signalManagerClass ?: return false
        if (signalManager != null) {
            connected = true
            return true
        }
        // 桌面每秒调一次 connect，拿不到就别每秒都去反射一遍
        val now = System.currentTimeMillis()
        if (now - lastDirectAttemptAt < DIRECT_RETRY_MS) return false
        lastDirectAttemptAt = now
        val instance = createSignalManager(cls, context) ?: run {
            logUnavailable("CarSignalManager 存在但拿不到实例")
            return false
        }
        signalManager = instance
        registerSignalCallback(instance)
        connected = true
        Logx.i(
            LogTags.SIGNAL,
            "car_signal 管理器直取就绪",
            "class" to instance.javaClass.name,
        )
        return true
    }

    /**
     * 用反射造一个 `CarSignalManager` 实例。
     *
     * 依次试：静态工厂（无参 → 带 Context）→ 公开构造器（无参 → 带 Context）。
     */
    private fun createSignalManager(cls: Class<*>, context: Context): Any? {
        val ctx: Class<*> = Context::class.java
        for (name in SIGNAL_MANAGER_FACTORIES) {
            val m = runCatching { cls.getMethod(name) }.getOrNull()
            if (m != null) {
                runCatching { m.invoke(null) }.getOrNull()?.let { return it }
            }
            val m1 = runCatching { cls.getMethod(name, ctx) }.getOrNull()
            if (m1 != null) {
                runCatching { m1.invoke(null, context) }.getOrNull()?.let { return it }
            }
        }
        for (params in listOf(arrayOf<Any>(context))) {
            val types = params.map { if (it is Context) ctx else Any::class.java }.toTypedArray()
            val ctor = runCatching { cls.getConstructor(*types) }.getOrNull() ?: continue
            val inst = runCatching { ctor.newInstance(*params) }.getOrNull() ?: continue
            // E03 的 CarSignalManager() 无参构造器会把私有字段 mMgr 置为 null，
            // 调用任何 getter 都会 NPE —— 必须校验 mMgr 非空才允许使用。
            if (isUsableSignalManager(inst)) return inst
        }
        return null
    }

    /** 校验 CarSignalManager 实例有效（若声明了 mMgr 字段则必须非 null，过滤无参构造的空壳实例）。 */
    private fun isUsableSignalManager(inst: Any): Boolean {
        val f = runCatching {
            var c: Class<*>? = inst.javaClass
            var found: java.lang.reflect.Field? = null
            while (c != null && found == null) {
                val cur = c
                found = runCatching { cur.getDeclaredField("mMgr") }.getOrNull()
                c = cur.superclass
            }
            found
        }.getOrNull() ?: return true
        return runCatching {
            f.isAccessible = true
            f.get(inst) != null
        }.getOrDefault(false)
    }

    /** `CarSignalManager` 的候选静态工厂方法名。 */
    private val SIGNAL_MANAGER_FACTORIES = arrayOf(
        "getInstance", "create", "getCarSignalManager", "createSignalManager",
        "get", "newInstance",
    )

    /**
     * 取两个 manager。
     *
     * - `car_signal` → 车门 / 引擎盖 / 后备箱 / 续航信号；
     * - `car_publicattribute` → PHEV DTE。
     */
    private fun resolveManagers(cls: Class<*>) {
        val instance = car ?: return
        if (signalManager == null || !signalManagerFromCar || !isUsableSignalManager(signalManager!!)) {
            val sm = runCatching {
                cls.getMethod("getCarManager", String::class.java).invoke(instance, "car_signal")
            }.getOrNull()
            if (sm != null && isUsableSignalManager(sm)) {
                signalManager = sm
                signalManagerFromCar = true
                registerSignalCallback(sm)
                Logx.i(LogTags.SIGNAL, "car_signal 管理器就绪", "class" to sm.javaClass.name, "doorSts2" to hasDoorSts2Enum)
            }
        }
        if (phevManager == null || airqlyManager == null) {
            val pubAttr = runCatching {
                cls.getMethod("getCarManager", String::class.java)
                    .invoke(instance, "car_publicattribute")
            }.getOrNull()
            if (phevManager == null && pubAttr != null) {
                val pm = runCatching {
                    pubAttr.javaClass.getMethod("getECarXCarPhevManager").invoke(pubAttr)
                }.getOrNull()
                if (pm != null) {
                    phevManager = pm
                    Logx.i(LogTags.SIGNAL, "phev 管理器就绪")
                }
            }
            if (airqlyManager == null && pubAttr != null) {
                val am = runCatching {
                    pubAttr.javaClass.getMethod("getECarXCarAirqlyandfragraManager").invoke(pubAttr)
                }.getOrNull()
                if (am != null) {
                    airqlyManager = am
                    Logx.i(LogTags.SIGNAL, "airqly 管理器就绪")
                }
            }
        }
        connected = signalManager != null
    }

    /**
     * 注册信号变化回调。
     *
     * `SignalFilter` 里 add 上关心的信号 id，再用 `CarSignalEventCallback` 代理接住回调。
     * 注册失败不影响取值（getter 是另一条路），所以只记 DEBUG。
     */
    private fun registerSignalCallback(sm: Any) {
        runCatching {
            val filterCls = Class.forName("ecarx.car.hardware.signal.SignalFilter")
            val filter = filterCls.getConstructor().newInstance()
            // E03 ecarx.car.jar 中 SignalFilter.add 接受装箱 Integer；旧版可能为原始 int
            val add = runCatching { filterCls.getMethod("add", Integer::class.javaObjectType) }.getOrNull()
                ?: filterCls.getMethod("add", Integer.TYPE)
            for (id in intArrayOf(
                SIG_DOOR_DRVR, SIG_DOOR_PASS, SIG_DOOR_DRVR_RE, SIG_DOOR_PASS_RE,
                SIG_HOOD, SIG_TRUNK, SIG_DST_TO_EMPTY, SIG_SCR_DST_TO_EMPTY,
                SIG_BATTERY_VOLTAGE, SIG_GEAR, SIG_VOICE,
            )) {
                add.invoke(filter, id)
            }
            val cbCls = Class.forName("ecarx.car.hardware.signal.CarSignalManager\$CarSignalEventCallback")
            val proxy = Proxy.newProxyInstance(cbCls.classLoader, arrayOf(cbCls)) { proxyObj, method, args ->
                when (method.name) {
                    "onChangeEvent" -> {
                        val propId = extractEventPropertyId(args)
                        if (propId == null || propId in BODY_SIGNAL_IDS) {
                            Logx.d(LogTags.SIGNAL, "car_signal 车身变化回调", "propId" to propId)
                            onBodySignalChanged?.invoke()
                        } else {
                            Logx.dThrottled(LogTags.SIGNAL, "car-sig-cb-$propId", 10_000L, "car_signal 变化回调", "propId" to propId)
                        }
                        // 收到变化就 publishBodyState()
                        // 我们桌面据此立刻刷新车况卡，不等下一秒的轮询。
                        onSignalChanged?.invoke()
                        // 挡位也在同一个回调里识别：args 的形状随固件版本不一样，
                        // 所以不解析参数、直接用捕获的 manager 读 [SIG_GEAR]，再和上次值比。
                        notifyGearChangedFromCallback(sm)
                        notifyVoiceChangedFromCallback(sm)
                        null
                    }
                    "hashCode" -> System.identityHashCode(proxyObj)
                    "equals" -> (args?.firstOrNull() === proxyObj)
                    "toString" -> "CarDeskSignalEventCallback"
                    else -> null
                }
            }
            val register = sm.javaClass.methods.firstOrNull {
                it.name == "registerCallback" && it.parameterCount == 2
            }
            if (register == null) {
                Logx.d(LogTags.SIGNAL, "car_signal 没有 registerCallback")
                return
            }
            register.invoke(sm, proxy, filter)
            Logx.i(LogTags.SIGNAL, "car_signal 变化回调已注册")
        }.onFailure {
            Logx.d(LogTags.SIGNAL, "注册 car_signal 回调失败", "reason" to "${it.javaClass.simpleName}: ${it.message}")
        }
    }

    /**
     * 收到任意 `car_signal` 变化回调时顺带识别挡位。
     *
     * 为什么不在回调参数里拿 id：`CarSignalEventCallback.onChangeEvent` 的参数形状
     * 在不同固件上不一样（有的给 id，有的给 id 数组，有的什么都不给），
     * 解析参数是给自己挖坑。这里统一改成「读一次 [SIG_GEAR] + 和上次值比较」，
     * 对任何固件都成立；多读一次反射的成本用 [GEAR_CALLBACK_PROBE_INTERVAL_MS] 限住。
     */
    private fun notifyGearChangedFromCallback(sm: Any) {
        val now = System.currentTimeMillis()
        if (now - lastGearProbeAt < GEAR_CALLBACK_PROBE_INTERVAL_MS) return
        lastGearProbeAt = now
        val raw = readInt(sm, SIG_GEAR) ?: return
        val gear = CarSignalMath.gearFromSignal(raw) ?: return
        if (gearSignalSeen && gear == lastGearSignal) return
        val prev = lastGearSignal
        gearSignalSeen = true
        lastGearSignal = gear
        Logx.i(
            LogTags.SIGNAL, "挡位信号变化",
            "from" to (prev?.toString() ?: "未知"),
            "to" to gear,
            "raw" to raw,
        )
        onGearChanged?.invoke(gear)
    }

    private fun notifyVoiceChangedFromCallback(sm: Any) {
        val cb = onVoiceKeySignal ?: return
        val raw = readInt(sm, SIG_VOICE) ?: return
        val down = raw == 1
        if (down == lastVoiceSignalDown) return
        lastVoiceSignalDown = down
        Logx.d(LogTags.KEYS, "方控语音信号变化", "down" to down, "raw" to raw)
        cb.invoke(down)
    }

    /**
     * 读当前挡位（`car_signal` 通道的 [SIG_GEAR]）。
     *
     * 返回 `D` / `R` / `N` / `P`；通道不可用、读不到、或值不在已知口径内都返回 null
     * （调用方继续往下一级通道降级，见 `vehicle/GearSource.kt`）。
     *
     * 原始值按限频落日志：**实车校准时就看这一条** —— 不同固件对 29693 的编码
     * 可能与已知口径不一致，日志里能直接看到读到的 raw 值。
     */
    fun gear(): Char? {
        val sm = signalManager ?: return null
        // SIG_GEAR(29693 / 0x73FD) 在 E03 上对应的无参 getter 为 getDrvrDesDir()
        val raw = invokeNoArgInt(sm, "getDrvrDesDir") ?: readInt(sm, SIG_GEAR) ?: return null
        val gear = CarSignalMath.gearFromSignal(raw)
        if (gear == null) {
            Logx.dThrottled(
                LogTags.SIGNAL, "gear-$SIG_GEAR-unmapped", 30_000L,
                "挡位信号值无法解释（实车校准用）",
                "signalId" to SIG_GEAR, "raw" to raw,
            )
        } else {
            Logx.dThrottled(
                LogTags.SIGNAL, "gear-$SIG_GEAR", 10_000L,
                "挡位信号",
                "signalId" to SIG_GEAR, "raw" to raw, "gear" to gear,
            )
        }
        return gear
    }

    fun disconnect() {
        connected = false
        signalManager = null
        signalManagerFromCar = false
        phevManager = null
        airqlyManager = null
        car = null
        // 通道断开后旧的挡位记忆就失效了：重连后第一次读到的值要能重新通知出去。
        lastGearSignal = null
        gearSignalSeen = false
        lastGearProbeAt = 0L
    }

    private var rangeFailNextTryAt = 0L

    /** 剩余续航（km）：E03 无参 getter → signalId 读 → PHEV PA_TS_DTEIndicated / 兜底 getter。 */
    fun rangeKm(): Int? {
        val now = System.currentTimeMillis()
        if (now < rangeFailNextTryAt) return null
        val sm = signalManager
        if (sm != null) {
            // 1. E03 CarSignalManager 真实暴露的是无参 getter（getDstToEmpty / getScrDstToEmpty），
            // 没有 getSignalValue(int) 重载；0 视为未就绪占位值，跳过继续降级。
            for (getter in arrayOf("getDstToEmpty", "getScrDstToEmpty")) {
                val raw = invokeNoArgInt(sm, getter) ?: continue
                Logx.dThrottled(
                    LogTags.SIGNAL, "ecarx-range-$getter", 30_000L,
                    "car_signal 续航原始值", "getter" to getter, "raw" to raw,
                )
                CarSignalMath.rangeKm(raw.toFloat())?.let { km ->
                    rangeFailNextTryAt = 0L
                    return km
                }
            }
            // 2. 兼容带 int signalId 参数的固件。
            for (id in intArrayOf(SIG_SCR_DST_TO_EMPTY, SIG_DST_TO_EMPTY)) {
                val raw = readInt(sm, id) ?: continue
                CarSignalMath.rangeKm(raw.toFloat())?.let { km ->
                    rangeFailNextTryAt = 0L
                    return km
                }
            }
        }
        phevManager?.let { pm ->
            // 3. E03 ECarXCarPhevManager 真实方法：getPA_TS_DTEIndicated() / getPA_TS_DTEHVBattIndicated() → PATypes$PA_IntBase。
            for (name in arrayOf("getPA_TS_DTEIndicated", "getPA_TS_DTEHVBattIndicated")) {
                val paObj = runCatching { pm.javaClass.getMethod(name).invoke(pm) }.getOrNull() ?: continue
                val avail = readPaIntFieldOrGetter(paObj, "getAvailability", "availability")
                val data = readPaIntFieldOrGetter(paObj, "getData", "data")
                Logx.dThrottled(
                    LogTags.SIGNAL, "ecarx-phev-$name", 30_000L,
                    "phev 续航原始值", "method" to name, "availability" to avail, "data" to data,
                )
                if ((avail == null || avail == 1) && data != null) {
                    CarSignalMath.rangeKm(data.toFloat())?.let { km ->
                        rangeFailNextTryAt = 0L
                        return km
                    }
                }
            }
            for (name in listOf("getDte", "getPhevDte", "getRemainDistance", "getEndurance")) {
                val v = runCatching { pm.javaClass.getMethod(name).invoke(pm) }.getOrNull()
                val rawF = (v as? Number)?.toFloat() ?: continue
                CarSignalMath.rangeKm(rawF)?.let { km ->
                    rangeFailNextTryAt = 0L
                    return km
                }
            }
        }
        rangeFailNextTryAt = now + DIRECT_RETRY_MS
        Logx.d(LogTags.SIGNAL, "续航读取失败", "signalReady" to (sm != null), "phevReady" to (phevManager != null))
        return null
    }

    /** 读取电瓶电压原始值（`getVehBattUSysU()` → `readFloat(29386)`）；供诊断输出与换算。 */
    fun batteryVoltageRaw(): Float? {
        val sm = signalManager ?: return null
        invokeNoArgFloat(sm, "getVehBattUSysU")?.let { return it }
        return readFloat(sm, SIG_BATTERY_VOLTAGE)
    }

    /** 电瓶电压（V）：优先 `CarSignalManager.getVehBattUSysU()`，再回落按 ID [SIG_BATTERY_VOLTAGE]（29386）。 */
    fun batteryVoltage(): Float? {
        val sm = signalManager ?: return null
        val getterRaw = invokeNoArgFloat(sm, "getVehBattUSysU")
        val qf = invokeNoArgInt(sm, "getVehBattUSysUQf")
        val raw = getterRaw ?: readFloat(sm, SIG_BATTERY_VOLTAGE) ?: return null
        val norm = BatteryVoltageProbe.normalizeVoltage(raw)
        Logx.dThrottled(
            LogTags.SIGNAL, "ecarx-batt-u", 30_000L,
            "car_signal 蓄电池电压原始值",
            "raw" to raw, "qf" to qf, "norm" to norm, "via" to if (getterRaw != null) "getVehBattUSysU" else "id",
        )
        return norm
    }

    /**
     * E03 车内 PM2.5 兜底读取（`ECarXCarAirqlyandfragraManager.getPA_PM25_IntPm25Vlu`
     * → `CarSignalManager.getAirQlyMeasInValAirMtrlSnsrConcMeasd`）。
     * 同时按 60s 限频输出原始值与状态，便于实车确认该车型是否选装 PM2.5 传感器。
     */
    fun pm25Indoor(): Int? {
        var paAvail: Int? = null
        var paData: Int? = null
        airqlyManager?.let { am ->
            val paObj = runCatching { am.javaClass.getMethod("getPA_PM25_IntPm25Vlu").invoke(am) }.getOrNull()
            if (paObj != null) {
                paAvail = readPaIntFieldOrGetter(paObj, "getAvailability", "availability")
                paData = readPaIntFieldOrGetter(paObj, "getData", "data")
            }
        }
        val sm = signalManager
        val sigSts = sm?.let { invokeNoArgInt(it, "getAirQlyMeasInValSnsrAirQlySts") }
        val sigConc = sm?.let { invokeNoArgInt(it, "getAirQlyMeasInValAirMtrlSnsrConcMeasd") }
        val sigIdx = sm?.let { invokeNoArgInt(it, "getAirQlyMeasInValAirMtrlSnsrAirQlyIdx") }
        Logx.dThrottled(
            LogTags.SIGNAL, "ecarx-airqly-probe", 60_000L,
            "E03 空气质量原始探针",
            "paAvail" to paAvail, "paPm25" to paData,
            "sigSts" to sigSts, "sigConc" to sigConc, "sigIdx" to sigIdx,
        )
        if ((paAvail == null || paAvail == 1) && paData != null && paData in 1..999) {
            return paData
        }
        if (sigSts == 1 && sigConc != null && sigConc in 1..999) {
            return sigConc
        }
        return null
    }

    /** E03 车内 AQI 兜底读取（`CarSignalManager.getAirQlyMeasInValAirMtrlSnsrAirQlyIdx`，仅在 `sts==1` 有效）。 */
    fun aqiIndoor(): Int? {
        val sm = signalManager ?: return null
        val sigSts = invokeNoArgInt(sm, "getAirQlyMeasInValSnsrAirQlySts")
        val sigIdx = invokeNoArgInt(sm, "getAirQlyMeasInValAirMtrlSnsrAirQlyIdx")
        if (sigSts == 1 && sigIdx != null && sigIdx in 1..999) {
            return sigIdx
        }
        return null
    }

    /**
     * E03 车外温度原始信号只读诊断探针（`getAmbTIndcd` / `Qf` / `Unit`，60s 限频）。
     * 用于实车确认 `AmbTIndcd` 在 VHAL 稳定后的真实原始编码。
     */
    fun probeAmbientTempRaw() {
        val sm = signalManager ?: return
        val raw = invokeNoArgInt(sm, "getAmbTIndcd") ?: return
        val qf = invokeNoArgInt(sm, "getAmbTIndcdQf")
        val unit = invokeNoArgInt(sm, "getAmbTIndcdUnit")
        Logx.dThrottled(
            LogTags.SIGNAL, "ecarx-amb-temp-raw", 60_000L,
            "car_signal 车外温度原始值",
            "raw" to raw, "qf" to qf, "unit" to unit,
        )
    }

    /** 从 `CarSignalEventCallback.onChangeEvent` 的回调参数中提取 signal/propertyId（提取不到返回 null）。 */
    private fun extractEventPropertyId(args: Array<out Any?>?): Int? {
        val first = args?.firstOrNull() ?: return null
        if (first is Int) return first
        return runCatching {
            val m = first.javaClass.methods.firstOrNull {
                (it.name == "getPropertyId" || it.name == "getSignalId") && it.parameterCount == 0
            }
            (m?.invoke(first) as? Number)?.toInt()
        }.getOrNull()
    }

    /** 读取 `PATypes$PA_IntBase` 对象的 int 字段或 getter。 */
    private fun readPaIntFieldOrGetter(obj: Any, getterName: String, fieldName: String): Int? {
        runCatching {
            val m = obj.javaClass.methods.firstOrNull { it.name == getterName && it.parameterCount == 0 }
            (m?.invoke(obj) as? Number)?.toInt()
        }.getOrNull()?.let { return it }
        return runCatching {
            var cls: Class<*>? = obj.javaClass
            while (cls != null) {
                val f = cls.declaredFields.firstOrNull { it.name == fieldName }
                if (f != null) {
                    f.isAccessible = true
                    return@runCatching (f.get(obj) as? Number)?.toInt()
                }
                cls = cls.superclass
            }
            null
        }.getOrNull()
    }

    /**
     * 车身 **6 项**（4 门 + 引擎盖 + 后备箱）的开闭：**true = 关**；读不到的那项是 null。
     *
     * 走**无参 getter**（[DOOR_GETTERS]），取值口径是
     * `interpretDoorSignal`：`0` = 关、`1` = 开、其它 = 读不出来
     * （见 [BodyState.interpretDoorSignal]，纯函数、可单测）。
     *
     * 与差别：只聚合成「全关 / 不全关」
     * 我们要显示**每一扇**门，所以逐项取、**逐项容错**（读不到的那扇按 null 处理）。
     */
    fun bodyItems(): List<Boolean?> {
        val sm = signalManager ?: return emptyList()
        return DOOR_GETTERS.map { names -> readDoorGetter(sm, names) }
    }

    /**
     * 车门四角开闭：true=关。
     *
     * 取 [bodyItems] 的前 4 项，**逐扇独立**：
     * 读不到的那一扇是 null，其余照常 —— 不再因为少一扇就整组作废。
     */
    fun doorsClosed(): List<Boolean?>? {
        val items = bodyItems()
        if (items.size < 4) return null
        val four = items.subList(0, 4)
        if (four.all { it == null }) {
            Logx.d(LogTags.SIGNAL, "车门状态读不到", "items" to four.joinToString(","))
            return null
        }
        Logx.d(
            LogTags.SIGNAL,
            "读取车门状态",
            "driver" to four[0],
            "passenger" to four[1],
            "rearLeft" to four[2],
            "rearRight" to four[3],
        )
        return four
    }

    /** 引擎盖 / 后备箱（true = 关）；读不到返回 null。 */
    fun hoodClosed(): Boolean? = bodyItems().getOrNull(4)

    fun trunkClosed(): Boolean? = bodyItems().getOrNull(5)

    /**
     * 读一项门位 getter（[DOOR_GETTERS] 的顺序），**兼容两种拼写**。
     *
     * 口径
     * `0` → 关（true）、`1` → 开（false）、其它 → 读不出来（null）。
     */
    private fun readDoorGetter(sm: Any, names: Array<String>): Boolean? {
        for (name in names) {
            val v = invokeNoArgInt(sm, name) ?: continue
            // E03 ecarx.car.jar 使用 DoorSts2 枚举：0=Ukwn(未知), 1=Opend(开), 2=Clsd(关)；
            // 其余旧固件沿用 BodyState.interpretDoorSignal：0=关, 1=开。
            val closed = if (hasDoorSts2Enum) {
                BodyState.interpretDoorSts2(v)
            } else {
                BodyState.interpretDoorSignal(v)
            }
            Logx.dThrottled(
                LogTags.SIGNAL, "ecarx-door-$name", 30_000L,
                "car_signal 车门原始值", "name" to name, "raw" to v, "closed" to closed, "doorSts2" to hasDoorSts2Enum,
            )
            if (closed != null) return closed
        }
        return null
    }

    fun lastError(): String? = lastError

    /**
     * 取 `VfmiscManager`
     * `car.getCarManager("car_publicattribute").getECarXCarVfmiscManager()`。
     * 车窗开闭走这个通道（见 [OemWindowController]）。
     */
    fun vfmiscManager(): Any? {
        val instance = car ?: return null
        return runCatching {
            val carManager = instance.javaClass
                .getMethod("getCarManager", String::class.java)
                .invoke(instance, "car_publicattribute")
            carManager?.javaClass
                ?.getMethod("getECarXCarVfmiscManager")
                ?.invoke(carManager)
        }.onFailure {
            // 排障场景：车窗通道拿不到时的原因（类名/方法名不匹配）要留痕。
            Logx.d(LogTags.SIGNAL, "取 VfmiscManager 失败", "reason" to "${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    // ------------------------------------------------------------ 反射细节

    private fun create(cls: Class<*>, context: Context, connection: ServiceConnection): Any? {
        val ctx: Class<*> = Context::class.java
        val sc: Class<*> = ServiceConnection::class.java
        val handler: Class<*> = Handler::class.java
        val attempts: List<() -> Any?> = listOf(
            { cls.getMethod("createCar", ctx, sc).invoke(null, context, connection) },
            { cls.getMethod("createCar", ctx, sc, handler).invoke(null, context, connection, main) },
            { cls.getMethod("createCar", ctx, handler).invoke(null, context, main) },
            { cls.getMethod("createCar", ctx).invoke(null, context) },
        )
        for (attempt in attempts) {
            runCatching { attempt() }.getOrNull()?.let { return it }
        }
        return null
    }

    /** 调一个**无参**方法并把返回值转成 Float（找不到 / 失败都返回 null）。 */
    private fun invokeNoArgFloat(target: Any, name: String): Float? = runCatching {
        val m = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == 0
        } ?: return null
        (m.invoke(target) as? Number)?.toFloat()
    }.getOrNull()

    /** 调一个**无参**方法并把返回值转成 Int（找不到 / 失败都返回 null）。 */
    private fun invokeNoArgInt(target: Any, name: String): Int? = runCatching {
        val m = target.javaClass.methods.firstOrNull {
            it.name == name && it.parameterCount == 0
        } ?: return null
        when (val v = m.invoke(target)) {
            is Int -> v
            is Float -> v.toInt()
            is Double -> v.toInt()
            is Boolean -> if (v) 1 else 0
            else -> null
        }
    }.getOrNull()

    private fun readInt(manager: Any, signalId: Int): Int? {
        val names = arrayOf(
            "getSignalValue", "getSignalIntValue", "getIntSignalValue",
            "getValue", "getSignal", "getSignalValueByKey",
        )
        for (name in names) {
            val method = runCatching {
                manager.javaClass.methods.firstOrNull {
                    it.name == name && it.parameterTypes.size == 1 && it.parameterTypes[0] == Integer.TYPE
                }
            }.getOrNull() ?: continue
            val v = runCatching { method.invoke(manager, signalId) }.getOrNull() ?: continue
            return when (v) {
                is Int -> v
                is Float -> v.toInt()
                is Double -> v.toInt()
                is Boolean -> if (v) 1 else 0
                else -> null
            }
        }
        return null
    }

    private fun readFloat(manager: Any, signalId: Int): Float? {
        val names = arrayOf(
            "getSignalValue", "getSignalFloatValue", "getFloatSignalValue",
            "getValue", "getSignal", "getSignalValueByKey",
        )
        for (name in names) {
            val method = runCatching {
                manager.javaClass.methods.firstOrNull {
                    it.name == name && it.parameterTypes.size == 1 && it.parameterTypes[0] == Integer.TYPE
                }
            }.getOrNull() ?: continue
            val v = runCatching { method.invoke(manager, signalId) }.getOrNull() ?: continue
            return when (v) {
                is Float -> v
                is Double -> v.toFloat()
                is Int -> v.toFloat()
                else -> null
            }
        }
        return null
    }
}
