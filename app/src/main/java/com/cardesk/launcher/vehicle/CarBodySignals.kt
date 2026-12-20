package com.cardesk.launcher.vehicle

import android.content.Context
import com.cardesk.launcher.core.VehicleStats
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 车身级信号（门 / 窗 / 总里程）——走 `CarPropertyManager` 通道。
 *
 * ## 为什么要有这一层
 *
 * 核对《车辆运行数据 API 对照表》时发现：「`car_service` 属性通道」
 * 其实就是 AOSP 的 **`CarPropertyManager`**
 * 里面同时挂着标准属性和 ECARX 厂商扩展属性：
 *
 * | 量 | 属性 | id | 位段 |
 * | --- | --- | --- | --- |
 * | 车窗位置 | `WINDOW_POS` | `0x13400BC0` | AOSP 标准 |
 * | 车门位置 | `DOOR_POS` | `0x16400B00` | AOSP 标准 |
 * | 总里程 | `PERF_ODOMETER` | `291504644` | ECARX 扩展 |
 * | 总里程（兜底） | `ODOMETER` | `0x01010201` | AOSP 标准 |
 *
 * 这条通道正好补上我们两个**真实缺口**：
 *
 * 1. **车窗从来没有回读来源**——桌面上的「车窗关/开」一直是本地乐观值，
 *    车外用钥匙开窗、或者车机拒绝关窗，桌面都不会变；
 * 2. **车门只有 `BCM_DOOR_POS` 一条路**——降级链还有 `DOOR_POS` 这一档（我们没接）。
 *
 * ## 缓存
 *
 * 桌面每秒刷新一次（[com.cardesk.launcher.ui.LauncherView] 的 ticker），
 * 而每次读取都是反射调用，所以这里做两级缓存：
 *
 * - 门 / 窗：缓存 [CACHE_MS] 毫秒（窗口状态最多滞后 1 秒，与轮询节奏一致）；
 * - 总里程：缓存 [ODOMETER_CACHE_MS]（几乎不变，没必要每秒读）。
 */
object CarBodySignals {

    /** 门 / 窗缓存时长（毫秒）：覆盖同轮多次降级读取，避免单轮重复跨进程。 */
    const val CACHE_MS = 1_500L

    /** 属性读不到（当前机型未注册/不支持）时的重试退避间隔（毫秒）。 */
    const val UNSUPPORTED_RETRY_MS = 30_000L

    /** 总里程缓存时长（毫秒）。 */
    const val ODOMETER_CACHE_MS = 10_000L

    /** 车外温度缓存时长（毫秒）。 */
    const val OUTSIDE_TEMP_CACHE_MS = 5_000L

    /** 车外温度读不到时的重试间隔（毫秒）—— 属性不存在时每秒试一次只会白刷 binder。 */
    const val OUTSIDE_TEMP_RETRY_MS = 30_000L

    /** 只认这个范围内的车外温度（℃）；超出说明单位不是 ℃，当读不到处理。 */
    private val OUTSIDE_TEMP_RANGE = -50f..80f

    private var attached = false

    /** E03 VHAL 独立车门/机盖/后备箱属性 ID（顺序：FL/FR/RL/RR/Hood/Trunk，DoorSts2: 1=开 2=关）。 */
    private val E03_BODY_PROPS = intArrayOf(
        0x21407217, // DoorDrvrSts
        0x2140721B, // DoorPassSts
        0x21407216, // DoorDrvrReSts
        0x2140721A, // DoorPassReSts
        0x21407226, // HoodSts
        0x21407254, // TrSts
    )

    /** E03 VHAL 续航属性 ID（DstToEmpty / ScrDstToEmpty，INT32，area=0）。 */
    private val E03_RANGE_PROPS = intArrayOf(
        0x21407354, // DstToEmpty
        0x21407418, // ScrDstToEmpty
    )

    /**
     * E03 MCU 调试日志流属性 ID（`PA_McuLog_Panic`，BYTES）。
     * 实车实锤：E03 MCU 固件只把主驾门 (`DoorDrvrSts`) 与后备箱 (`TrSts`) 转发给 `CarSignalManager`，
     * 但同时把全部四门 (`VPAVM_Byte5/6/7/8=1|2`) 与前机盖 (`VF:DBG:HoodSts:1|2`) 实时输出到本属性流中。
     */
    private const val PROP_E03_MCU_LOG_PANIC = 0x21708302

    private val MCU_DOOR_PATTERN = Regex("""(?:VPAVM_Byte([5678])=|HoodSts:)([12])""")

    /** E03 MCU 事件流解析出的车身开闭状态（下标 0..4 = FL/FR/RL/RR/Hood，true=关 / false=开 / null=未上报）。 */
    private val e03McuBodyLock = Any()
    private val e03McuBodyState = arrayOfNulls<Boolean>(5)
    @Volatile
    private var e03McuSubscribedGen = -1
    @Volatile
    private var e03McuNextTryAt = 0L

    // E03 独立 VHAL 车身状态缓存
    private var e03BodyCache: List<Boolean?>? = null
    private var e03BodyCacheAt = 0L
    private var e03BodyNextTryAt = 0L
    private var lastLoggedE03BodyRaw: String? = null

    // E03 VHAL 续航缓存
    private var e03RangeCache: Int? = null
    private var e03RangeCacheAt = 0L
    private var e03RangeNextTryAt = 0L

    // 门 / 窗缓存
    private var windowCache: List<Boolean?>? = null
    private var windowCacheAt = 0L
    private var windowNextTryAt = 0L
    private var doorCache: List<Boolean?>? = null
    private var doorCacheAt = 0L
    private var doorNextTryAt = 0L
    private var lastLoggedDoorSummary: String? = null

    // 引擎盖 / 后备箱缓存
    private var hoodTrunkCache: Pair<Boolean?, Boolean?>? = null
    private var hoodTrunkCacheAt = 0L
    private var hoodTrunkNextTryAt = 0L
    private var lastLoggedHoodTrunk: Pair<Boolean?, Boolean?>? = null

    // 里程缓存
    private var odometerCache: Int? = null
    private var odometerCacheAt = 0L
    private var odometerNextTryAt = 0L

    // 续航缓存（标准 VHAL RANGE_REMAINING = 0x11600308）
    private var rangeCache: Int? = null
    private var rangeCacheAt = 0L
    private var rangeNextTryAt = 0L

    // 车外温度缓存
    private var outsideTempCache: Float? = null
    private var outsideTempCacheAt = 0L
    private var outsideTempNextTryAt = 0L
    private var lastLoggedOutsideTemp: Float? = null

    /** 区域号缓存（属性 id → 可用区域）。区域表不会变，查一次就够。 */
    private val areaCache = HashMap<Int, IntArray>()

    // ------------------------------------------------------------ 连接

    /**
     * 挂上 `CarPropertyManager` 通道（幂等）。
     *
     * [CarProperties.attach] 改成「B 路同步 + A 路后台」，
     * 所以这里每次都问一次通道状态，不能用本地 `attached` 标志缓存。
     *
     * @return 通道此刻是否可用
     */
    fun attach(context: Context): Boolean {
        val ctx = context.applicationContext ?: context
        attached = CarProperties.attach(ctx)
        return attached
    }

    /** 通道是否可用。 */
    fun isAvailable(): Boolean = CarProperties.isAvailable()

    /** 清缓存（换车 / 通道重建时调）。 */
    fun invalidate() {
        windowCache = null
        windowCacheAt = 0L
        windowNextTryAt = 0L
        doorCache = null
        doorCacheAt = 0L
        doorNextTryAt = 0L
        hoodTrunkCache = null
        hoodTrunkCacheAt = 0L
        hoodTrunkNextTryAt = 0L
        odometerCache = null
        odometerCacheAt = 0L
        odometerNextTryAt = 0L
        rangeCache = null
        rangeCacheAt = 0L
        rangeNextTryAt = 0L
        outsideTempCache = null
        outsideTempCacheAt = 0L
        outsideTempNextTryAt = 0L
        e03BodyCache = null
        e03BodyCacheAt = 0L
        e03BodyNextTryAt = 0L
        e03RangeCache = null
        e03RangeCacheAt = 0L
        e03RangeNextTryAt = 0L
        e03McuSubscribedGen = -1
        e03McuNextTryAt = 0L
        synchronized(e03McuBodyLock) {
            e03McuBodyState.fill(null)
        }
    }

    // ------------------------------------------------------------ 车窗

    /**
     * 四扇车窗的开闭（**true = 开**），顺序 FL/FR/RL/RR；读不到返回 null。
     *
     * 走 `WINDOW_POS` 属性；区域号先翻译成角色（见 [VehicleStats.areaRoles]），
     * 拿不到再退回 AOSP 的固定顺序（`0/1/2/3`）。
     *
     * 注意：**读不到的那一扇在 [readWindowsEach] 里是 null**，
     * 这里转成布尔数组时按 `false`（关）处理 —— UI 的协议是布尔数组。
     */
    fun readWindows(): BooleanArray? =
        readWindowsEach()?.map { it == true }?.toBooleanArray()

    /**
     * 四扇车窗的开闭（**true = 开**），**逐扇独立**；每扇读不到时那一项是 null。
     *
     * 走 `WINDOW_POS` 属性；区域号先翻译成角色（见 [VehicleStats.areaRoles]），
     * 拿不到再退回 AOSP 的固定顺序（`0/1/2/3`）。
     */
    fun readWindowsEach(): List<Boolean?>? {
        // E03/CMA 固件的 vendor VHAL 对 AOSP WINDOW_POS(0x13400BC0) 执行 get() 会空指针 SIGSEGV 崩溃；
        // E03 车窗已由 AdaptAPI BCM_FUNC_WINDOW_POS 稳定提供，严禁触碰该 AOSP 属性。
        if (EcarxSignals.isDoorSts2Platform()) return null
        val now = System.currentTimeMillis()
        windowCache?.let { if (now - windowCacheAt < CACHE_MS) return it }
        if (now < windowNextTryAt) return null
        // 属性号：这台车机上 AOSP 标准号与 ECARX 自己那份不一样，
        // 拿属性清单核对一下，用真正注册的那个（见 [CarProperties.resolvePropertyId]）。
        val propId = CarProperties.resolvePropertyId(VehicleIds.WINDOW_POS_CANDIDATES)
        val roles = VehicleStats.areaRoles(
            areasOf(propId, VehicleIds.WINDOW_AREAS),
            VehicleStats.WINDOW_AREA_MASKS,
        )
        val values = DoubleArray(4) { Double.NaN }
        var any = false
        for (i in 0 until 4) {
            val area = roles[i]
            if (area < 0) continue
            val v = CarProperties.readNumber(propId, area)
            if (v != null) {
                values[i] = v
                any = true
            } else if (CarProperties.isSlowCoolingDown(propId)) {
                break
            }
        }
        if (!any) {
            windowNextTryAt = now + UNSUPPORTED_RETRY_MS
            Logx.d(LogTags.SIGNAL, "车窗位置读不到", "prop" to "0x%08X".format(propId))
            return null
        }
        val flags = VehicleStats.windowOpenFlagsEach(values)
        if (flags == null) {
            windowNextTryAt = now + UNSUPPORTED_RETRY_MS
            return null
        }
        windowCache = flags
        windowCacheAt = now
        return flags
    }

    // ------------------------------------------------------------ 车门

    /**
     * 车门位置（**true = 关**），顺序 FL/FR/RL/RR。
     *
     * 走 `DOOR_POS` 属性，是降级链里的**第三档**
     * `BCM_DOOR_POS`（`ICarFunction`）→ **`DOOR_POS`（属性）**。
     *
     * ## 逐门独立
     *
     * 之前是「四扇门**全都**读得到才算数」，少一个就整组作废 ——
     * 一台车只注册了三个门位区域时，连另外三扇门的正确状态一起丢掉。
     * 现在**每一扇独立**：读不到的那一扇是 null，其余照常。
     * （口径与另一个 一致：五个属性各自维护，谁变了就整包发布。）
     *
     * @return 每项 null = 这一扇读不到；整组 null = 一扇都读不到
     */
    fun readDoorsViaProperty(): List<Boolean?>? {
        // E03/CMA 固件的 vendor VHAL 对 AOSP DOOR_POS(0x16400B00) 执行 get() 会空指针 SIGSEGV 崩溃
        // （并连带杀掉 avm_daemon），E03 车门应仅走 CarSignalManager / E03 独立 VHAL 与 MCU 流。
        if (EcarxSignals.isDoorSts2Platform()) return null
        val now = System.currentTimeMillis()
        doorCache?.let { if (now - doorCacheAt < CACHE_MS) return it }
        if (now < doorNextTryAt) return null
        val propId = CarProperties.resolvePropertyId(VehicleIds.DOOR_POS_CANDIDATES)
        val roles = VehicleStats.areaRoles(
            areasOf(propId, VehicleIds.DOOR_AREAS),
            VehicleStats.DOOR_AREA_MASKS,
        )
        val out = MutableList<Boolean?>(4) { null }
        var any = false
        for (i in 0 until 4) {
            val area = roles[i]
            if (area < 0) continue
            val v = CarProperties.readNumber(propId, area)
            if (v == null && CarProperties.isSlowCoolingDown(propId)) break
            val closed = VehicleStats.interpretDoorClosed(v) ?: continue
            out[i] = closed
            any = true
        }
        if (!any) {
            doorNextTryAt = now + UNSUPPORTED_RETRY_MS
            Logx.d(LogTags.SIGNAL, "车门位置读不到", "prop" to "0x%08X".format(propId))
            return null
        }
        doorCache = out
        doorCacheAt = now
        val summary = out.joinToString(",") { c -> c?.let { if (it) "关" else "开" } ?: "?" }
        if (summary != lastLoggedDoorSummary) {
            lastLoggedDoorSummary = summary
            Logx.d(LogTags.SIGNAL, "车门位置", "closed" to summary)
        }
        return out
    }

    /**
     * 引擎盖与后备箱（**true = 关**）；读不到返回 null。
     *
     * 走 `DOOR_POS` 属性里对应「引擎盖 / 后备箱」的两个区域
     * （AOSP： = 32、 = 64）。
     *
     * 车机若只注册了四个门位区域（没有盖），这里返回 null。
     */
    fun readHoodTrunkViaProperty(): Pair<Boolean?, Boolean?>? {
        // 同 readDoorsViaProperty：E03 上禁止对 0x16400B00 调用 get()，防触发 vendor VHAL SIGSEGV。
        if (EcarxSignals.isDoorSts2Platform()) return null
        val now = System.currentTimeMillis()
        hoodTrunkCache?.let { if (now - hoodTrunkCacheAt < CACHE_MS) return it }
        if (now < hoodTrunkNextTryAt) return null
        val propId = CarProperties.resolvePropertyId(VehicleIds.DOOR_POS_CANDIDATES)
        val roles = VehicleStats.areaRoles(
            areasOf(propId, VehicleIds.DOOR_AREAS),
            VehicleStats.DOOR_AREA_MASKS,
        )
        val hoodArea = roles.getOrNull(4)?.takeIf { it >= 0 }
        val trunkArea = roles.getOrNull(5)?.takeIf { it >= 0 }
        if (hoodArea == null && trunkArea == null) {
            hoodTrunkNextTryAt = now + UNSUPPORTED_RETRY_MS
            Logx.d(LogTags.SIGNAL, "引擎盖/后备箱区域不可用", "areas" to areasOf(propId, VehicleIds.DOOR_AREAS).joinToString(","))
            return null
        }
        val hood = hoodArea?.let { VehicleStats.interpretDoorClosed(CarProperties.readNumber(propId, it)) }
        val trunk = trunkArea?.let { VehicleStats.interpretDoorClosed(CarProperties.readNumber(propId, it)) }
        if (hood == null && trunk == null) {
            hoodTrunkNextTryAt = now + UNSUPPORTED_RETRY_MS
            Logx.d(LogTags.SIGNAL, "引擎盖/后备箱读不到")
            return null
        }
        val pair = hood to trunk
        hoodTrunkCache = pair
        hoodTrunkCacheAt = now
        if (pair != lastLoggedHoodTrunk) {
            lastLoggedHoodTrunk = pair
            Logx.d(LogTags.SIGNAL, "引擎盖/后备箱", "hood" to hood, "trunk" to trunk)
        }
        return pair
    }

    /**
     * 读取 E03 `car_service` 注册的 6 项独立车身开闭属性（顺序：FL/FR/RL/RR/Hood/Trunk，true = 关）。
     * 仅在 `CarProperties` 已注册对应属性时尝试，820A 机型会安静返回 null 并退避 30s。
     */
    fun readE03BodyViaProperty(): List<Boolean?>? {
        val now = System.currentTimeMillis()
        e03BodyCache?.let { if (now - e03BodyCacheAt < CACHE_MS) return it }
        if (now < e03BodyNextTryAt) return null
        if (!CarProperties.isAvailable()) return null
        val out = ArrayList<Boolean?>(E03_BODY_PROPS.size)
        val rawVals = ArrayList<String>(E03_BODY_PROPS.size)
        var any = false
        for (propId in E03_BODY_PROPS) {
            val raw = CarProperties.readInt(propId, 0)
            rawVals.add(raw?.toString() ?: "-")
            val closed = raw?.let { BodyState.interpretDoorSts2(it) }
            if (closed != null) any = true
            out.add(closed)
        }
        val rawSummary = rawVals.joinToString(",")
        if (rawSummary != lastLoggedE03BodyRaw && rawVals.any { it != "-" }) {
            lastLoggedE03BodyRaw = rawSummary
            Logx.i(LogTags.SIGNAL, "E03 VHAL 车身原始值", "rawFL_FR_RL_RR_H_T" to rawSummary)
        }
        if (!any) {
            e03BodyNextTryAt = now + UNSUPPORTED_RETRY_MS
            return null
        }
        e03BodyCache = out
        e03BodyCacheAt = now
        return out
    }

    /**
     * E03 MCU 日志流车身开闭覆盖层（下标 0..4 = 主驾/副驾/左后/右后/前机盖，true=关 / false=开 / null=未上报）。
     * 仅在 E03 (`DoorSts2`) 平台按需订阅 `PA_McuLog_Panic (0x21708302)`，820A 机型直接返回 null。
     */
    fun readE03McuBodyOverlay(): List<Boolean?>? {
        if (!EcarxSignals.isDoorSts2Platform()) return null
        ensureE03McuDoorSubscribed()
        return synchronized(e03McuBodyLock) {
            if (e03McuBodyState.all { it == null }) null else e03McuBodyState.toList()
        }
    }

    private fun ensureE03McuDoorSubscribed() {
        val gen = CarProperties.managerAGeneration()
        if (e03McuSubscribedGen == gen) return
        if (!CarProperties.hasManagerA()) return
        val now = System.currentTimeMillis()
        if (now < e03McuNextTryAt) return
        val ok = CarProperties.registerPropertyCallback(PROP_E03_MCU_LOG_PANIC, 0f) { raw ->
            parseE03McuLogPayload(raw)
        }
        if (ok) {
            e03McuSubscribedGen = gen
        } else {
            e03McuNextTryAt = now + UNSUPPORTED_RETRY_MS
        }
    }

    private fun parseE03McuLogPayload(raw: Any?) {
        val text = when (raw) {
            is ByteArray -> String(raw, Charsets.ISO_8859_1)
            is String -> raw
            else -> return
        }
        // 快速过滤：99% 的 MCU 心跳日志不含门/机盖关键字，避免正则开销
        if (!text.contains("VPAVM_Byte") && !text.contains("HoodSts:")) return
        var changed = false
        for (match in MCU_DOOR_PATTERN.findAll(text)) {
            val byteNum = match.groupValues[1]
            val valStr = match.groupValues[2]
            val closed = (valStr == "2")
            // 实车绕车一周验证映射：Byte6=主驾(FL), Byte8=副驾(FR), Byte5=左后(RL), Byte7=右后(RR), HoodSts=前机盖
            val idx = when (byteNum) {
                "6" -> 0
                "8" -> 1
                "5" -> 2
                "7" -> 3
                "" -> 4
                else -> continue
            }
            val label = when (idx) {
                0 -> "主驾门"
                1 -> "副驾门"
                2 -> "左后门"
                3 -> "右后门"
                else -> "前机盖"
            }
            var slotChanged = false
            synchronized(e03McuBodyLock) {
                if (e03McuBodyState[idx] != closed) {
                    e03McuBodyState[idx] = closed
                    slotChanged = true
                }
            }
            if (slotChanged) {
                changed = true
                Logx.i(LogTags.SIGNAL, "E03 MCU 车身开闭事件", "item" to label, "closed" to closed, "raw" to valStr)
            }
        }
        if (changed) {
            VehicleSignalSampler.requestImmediateRefresh()
        }
    }

    /**
     * 读取 E03 `car_service` 续航里程属性（`0x21407354` `DstToEmpty` / `0x21407418` `ScrDstToEmpty`，单位 km）。
     */
    fun readE03RangeKmViaProperty(): Int? {
        val now = System.currentTimeMillis()
        e03RangeCache?.let { if (now - e03RangeCacheAt < ODOMETER_CACHE_MS) return it }
        if (now < e03RangeNextTryAt) return null
        if (!CarProperties.isAvailable()) return null
        for (propId in E03_RANGE_PROPS) {
            val raw = CarProperties.readInt(propId, 0)
            if (raw != null && raw in 1..2000) {
                e03RangeCache = raw
                e03RangeCacheAt = now
                return raw
            }
        }
        e03RangeNextTryAt = now + UNSUPPORTED_RETRY_MS
        return null
    }

    // ------------------------------------------------------------ 总里程

    /**
     * 总里程（公里）；读不到返回 null。
     *
     * 先读 ECARX 厂商扩展属性 `PERF_ODOMETER`，读不到再退到 AOSP 标准 `ODOMETER`。
     *
     * ## 这条退成兜底
     *
     * 这条属性通道在这台车机上**从来没读到过值** —— 桌面行程卡的「总里程」一直是 `--`。
     * 现在第一顺位是 AdaptAPI `ISensor` 的 `ODOMETER`（1050368，单位确定是 km），
     * 见 `AdaptapiSensors.odometerKm()`；这条留着当兜底 —— 万一将来在别的车型上能用。
     *
     * 另外这条的属性单位**米/公里不明**，所以走的是 `VehicleStats.odometerKm`
     * 那套「大于 10 万就当米」的猜测换算；`ISensor` 那条不需要猜。
     */
    fun readOdometerKm(): Int? {
        val now = System.currentTimeMillis()
        odometerCache?.let { if (now - odometerCacheAt < ODOMETER_CACHE_MS) return it }
        if (now < odometerNextTryAt) return null
        var km = VehicleStats.odometerKm(CarProperties.readNumber(VehicleIds.PERF_ODOMETER, 0))
        if (km == null) {
            km = VehicleStats.odometerKm(CarProperties.readNumber(VehicleIds.ODOMETER, 0))
        }
        if (km == null) {
            odometerNextTryAt = now + UNSUPPORTED_RETRY_MS
            Logx.d(LogTags.SIGNAL, "总里程读不到")
            return null
        }
        odometerCache = km
        odometerCacheAt = now
        Logx.i(LogTags.SIGNAL, "总里程", "km" to km)
        return km
    }

    /**
     * 剩余续航（km），走标准 VHAL `VehiclePropertyIds.RANGE_REMAINING`（`0x11600308`，单位米或公里）。
     *
     * E03 `car_service` 明确注册了 `0x11600308(Float)`；当 `ISensor` 1050624 返回 0.0 时作为高可靠兜底。
     */
    fun readRangeRemainingKm(): Int? {
        val now = System.currentTimeMillis()
        rangeCache?.let { if (now - rangeCacheAt < ODOMETER_CACHE_MS) return it }
        if (now < rangeNextTryAt) return null
        if (!CarProperties.isAvailable()) {
            rangeNextTryAt = now + UNSUPPORTED_RETRY_MS
            return null
        }
        val propId = VehicleIds.RANGE_REMAINING
        val raw = CarProperties.readNumber(propId, 0)
            ?: CarProperties.availableAreas(propId)?.firstOrNull()?.let {
                CarProperties.readNumber(propId, it)
            }
        val km = raw?.toFloat()?.let { CarSignalMath.rangeKm(it) }
        if (km == null) {
            rangeNextTryAt = now + ODOMETER_CACHE_MS
            Logx.d(LogTags.SIGNAL, "续航 VHAL(0x11600308) 读不到", "raw" to raw)
            return null
        }
        rangeCache = km
        rangeCacheAt = now
        Logx.d(LogTags.SIGNAL, "续航 VHAL(0x11600308)", "km" to km, "raw" to raw)
        return km
    }

    // ------------------------------------------------------------ 车外温度

    /**
     * 车外环境温度（℃）；读不到返回 null。
     *
     * ## 为什么需要这条
     *
     * `ISensor` 上的环温传感器在厂商 SDK 里**没实现**（取值恒 -1.0f、连监听都注册不上，
     * 见 [AdaptapiSensors.SENSOR_TEMP_AMBIENT]），所以 `AdaptapiGateway.ambientTempC()`
     * 恒为 null —— 真车诊断包里就是「环温=不可读」，
     * 温度类自动任务（温度联动座椅加热/通风）因此永远拿不到温度、永远不触发。
     *
     * 环温的正确来源是**属性通道** [VehicleIds.ENV_OUTSIDE_TEMPERATURE]：
     * 先按整车级区域 0 读，读不到再试属性自己报的第一个区域。
     *
     * ## 只认合理值
     *
     * 这条属性在这台车机上有没有注册、给的是什么单位，实测之前不知道。
     * 所以只接受 [OUTSIDE_TEMP_RANGE] 内的值：0.1℃（235 = 23.5℃）或开尔文之类的口径
     * 会被判成「读不到」—— 宁可退到天气温度，也不能拿一个看不懂的数去联动座椅加热。
     */
    fun readOutsideTempC(): Float? {
        val now = System.currentTimeMillis()
        outsideTempCache?.let { if (now - outsideTempCacheAt < OUTSIDE_TEMP_CACHE_MS) return it }
        if (now < outsideTempNextTryAt) return null
        if (!CarProperties.isAvailable()) {
            outsideTempNextTryAt = now + OUTSIDE_TEMP_RETRY_MS
            return null
        }
        val propId = VehicleIds.ENV_OUTSIDE_TEMPERATURE
        val raw = CarProperties.readNumber(propId, 0)
            ?: CarProperties.availableAreas(propId)?.firstOrNull()?.let {
                CarProperties.readNumber(propId, it)
            }
        val temp = raw?.toFloat()?.takeIf { !it.isNaN() && it in OUTSIDE_TEMP_RANGE }
        if (temp == null) {
            outsideTempNextTryAt = now + OUTSIDE_TEMP_RETRY_MS
            Logx.d(
                LogTags.SIGNAL,
                "车外温度读不到",
                "prop" to "0x%08X".format(propId),
                "raw" to raw,
            )
            return null
        }
        outsideTempCache = temp
        outsideTempCacheAt = now
        if (temp != lastLoggedOutsideTemp) {
            lastLoggedOutsideTemp = temp
            Logx.i(LogTags.SIGNAL, "车外温度", "c" to temp, "raw" to raw)
        }
        return temp
    }

    // ------------------------------------------------------------ 区域

    /**
     * 取一个属性的可用区域号。
     *
     * 优先用属性自己报的 （就是这么用的
     * `int[] areas`，拿不到再退回固定顺序。
     *
     * 这里**保留全部区域**（不再截断到前 4 个）——引擎盖 / 后备箱要用到第 5、6 个。
     * 区域号 → 角色（下标）的翻译交给 [VehicleStats.areaRoles]，
     * 因为这台车可能是位掩码、也可能是顺序索引。
     */
    private fun areasOf(propId: Int, fallback: IntArray): IntArray {
        areaCache[propId]?.let { return it }
        val discovered = CarProperties.availableAreas(propId)
        val areas = if (discovered == null || discovered.isEmpty()) fallback else discovered
        areaCache[propId] = areas
        Logx.d(LogTags.SIGNAL, "属性区域", "prop" to propId, "areas" to areas.joinToString(","))
        return areas
    }
}
