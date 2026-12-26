package com.cardesk.launcher.vehicle

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 桌面需要展示的车辆概览信息。真车通道读不到时保留上一次值并标记来源。
 */
data class VehicleInfo(
    val ambientTemp: Float = 26.5f,
    val rangeKm: Int = 386,
    /**
     * 总里程（公里）；读不到时为 -1。
     *
     * 读 `PERF_ODOMETER` / `ODOMETER` 属性；
     * **第一顺位是 AdaptAPI `ISensor` 的 `ODOMETER`（1050368，单位确定是 km）**，
     * 属性通道退成兜底 —— 那条路在这台车机上从来没读到过值。
     */
    val odometerKm: Int = -1,
    val speedKmh: Int = 0,
    val gear: String = "P",
    /** 驾驶模式短标签；读不到时为 null。 */
    val driveModeLabel: String? = null,

    /** 驾驶模式原始值（`DriveMode.SELECTION_*`）；读不到时为 null。快捷面板靠它高亮当前项。 */
    val driveModeRaw: Int? = null,
    /** 四轮胎压（**kPa**，顺序 FL/FR/RL/RR）。单位确认为 kPa。 */
    val tires: FloatArray = floatArrayOf(240f, 240f, 238f, 235f),
    /** 油量百分比（0..100）；读不到时为 null。。 */
    val fuelPercent: Int? = null,
    /**
     * 剩余油量（**升**）；`null` = 读不到。
     *
     * 口径 = 油量百分比 × 油箱容量（升），见 [CarSignalMath.fuelLiters]。
     * 桌面续航卡上「燃料剩余 · 34.1 L · 62%」里的那个升数就是它。
     */
    val fuelLiters: Float? = null,
    val source: String = "模拟车辆",
    /**
     * 四门是否关闭（主驾/副驾/左后/右后）；真车读不到的那一扇是 null。
     *
     * 改成**逐门独立**（`List<Boolean?>`，长度 4）：
     * 之前是「四门全读到才算数」的 `BooleanArray`，
     * 少一个门位区域就整组作废，连另外三扇门的正确状态一起丢掉。
     */
    val doorsClosed: List<Boolean?>? = null,
    /**
     * 四门是否**全部**关闭（返回值）。
     *
     *  UI 只有一个「车门关/车门开」的二态，所以这个才是与一一对应的量
     * [doorsClosed] 是我们车辆页用的四门明细。
     */
    val doorsAllClosed: Boolean? = null,
    val hoodClosed: Boolean? = null,
    val trunkClosed: Boolean? = null,
    /** 全车中控锁状态（`true` = 已上锁，`false` = 未上锁，`null` = 暂不可读）。 */
    val centralLocked: Boolean? = null,
    /**
     * 四扇车窗是否**打开**（左前/右前/左后/右后）；真车读不到时为 null。
     *
     * 之前桌面上的「车窗关/开」是**纯本地乐观值**，
     * 车外用钥匙开窗、车机拒绝关窗都不会反映到桌面。
     * 现在改读 `WINDOW_POS` 属性（`0x13400BC0`）。
     */
    val windowsOpen: BooleanArray? = null,
    /** 四扇车窗是否**全部关闭**；读不到时为 null。 */
    val windowsAllClosed: Boolean? = null,
    /** 天窗是否处于开启/翘起状态（`true` = 未关，`false` = 已关，`null` = 暂不可读）。 */
    val sunroofOpen: Boolean? = null,
    /** 平均油耗（L/100km）；读不到时为 null。 */
    val avgFuelConsumption: Double? = null,
    /** 电瓶电压（V）；读不到时为 null。 */
    val batteryVoltage: Float? = null,
    /** 蓄电池电量状态（`GeelyVehicleProperty.Vehicle_Energy_Level`：1=正常 / 0=偏低）；读不到时为 null。 */
    val batteryEnergyLevel: Int? = null,
    /** 车内空气质量指数 AQI（0..1023）；读不到时为 null。 */
    val aqiIndoor: Int? = null,
    /** 车内 PM2.5（0..1023）；读不到时为 null。 */
    val pm25Indoor: Int? = null,
    /** 保养剩余里程（km）；读不到时为 null。 */
    val maintenanceKm: Int? = null,
    /** 电源/点火状态事件值（`AdaptapiSensors.IGNITION_*`）；读不到时为 null。 */
    val ignitionState: Int? = null,
    /** 机油液位事件值（`AdaptapiSensors.OIL_LEVEL_*`）；读不到时为 null。 */
    val oilLevelEvent: Int? = null,
    /** 制动液位事件值（`AdaptapiSensors.BRAKE_FLUID_*`）；读不到时为 null。 */
    val brakeFluidEvent: Int? = null,
    /** 冷却液告警事件值（`AdaptapiSensors.WARN_*`）；读不到时为 null。 */
    val coolantWarnEvent: Int? = null,
    /** 低油量告警事件值（`AdaptapiSensors.WARN_*`）；读不到时为 null。 */
    val fuelLowWarnEvent: Int? = null,
    /**
     * 本次行程油耗（**L，总升数**）；读不到时为 null。
     *
     * 之前它和平均油耗混在一条兜底里
     * （`avgFuelConsumption ?: tripFuelConsumption`），
     * 导致「显示的平均油耗」和「自检的平均油耗」是两个口径。
     *
     * **单位差**：厂商口径 `getTripFuelConsumption = avgFuel × odo / 100`
     * → 单位是**升**；而平均油耗是 **L/100km**。两者差 100 倍，
     * 所以这个字段**不能**直接当平均油耗的兜底 ——
     * 现在平均油耗的兜底改用 [TripStats.avgFuelConsumptionFromTrip]
     * （由行程油耗反解出的、单位一致的 L/100km）。
     */
    val tripFuelConsumption: Double? = null,
    /** 本次行程里程（公里）；读不到时为 null。 */
    val tripKm: Double? = null,
    /** 本次行程时长（毫秒）；读不到时为 null。 */
    val tripDurationMs: Double? = null,

    // ------------------------------------------------------------ 行程1（总行程）
    //
    // 文档 里 ITripData 没有行程1 的 API（只有常量和
    // 不可用的 getTripInfo），所以行程1 直接读 VHAL `TS_*` 属性（TS_TripDistance /
    // TS_TripTime / TS_TripAverageConsumption），见 [TripSignals]。

    /** 行程1 里程（公里）；读不到为 null。 */
    val trip1Km: Double? = null,

    /** 行程1 时长（分钟）；读不到为 null（`TS_TripTime` 文档未标单位，按分钟解释）。 */
    val trip1DurationMin: Int? = null,

    /** 行程1 平均油耗（L/100km）；读不到为 null。 */
    val trip1AvgFuel: Double? = null,
) {
    /**
     * 内容等价判断：正确比较 `FloatArray`/`BooleanArray` 内容与 `NaN == NaN`，
     * 避免默认 `data class equals` 按数组引用判不等导致每 2s 轮询全量重绘。
     */
    fun sameContentAs(other: VehicleInfo): Boolean {
        if (this === other) return true
        return floatSame(ambientTemp, other.ambientTemp) &&
            rangeKm == other.rangeKm &&
            odometerKm == other.odometerKm &&
            speedKmh == other.speedKmh &&
            gear == other.gear &&
            driveModeLabel == other.driveModeLabel &&
            driveModeRaw == other.driveModeRaw &&
            floatArraySame(tires, other.tires) &&
            fuelPercent == other.fuelPercent &&
            nullableFloatSame(fuelLiters, other.fuelLiters) &&
            source == other.source &&
            doorsClosed == other.doorsClosed &&
            doorsAllClosed == other.doorsAllClosed &&
            hoodClosed == other.hoodClosed &&
            trunkClosed == other.trunkClosed &&
            centralLocked == other.centralLocked &&
            boolArraySame(windowsOpen, other.windowsOpen) &&
            windowsAllClosed == other.windowsAllClosed &&
            sunroofOpen == other.sunroofOpen &&
            avgFuelConsumption == other.avgFuelConsumption &&
            nullableFloatSame(batteryVoltage, other.batteryVoltage) &&
            batteryEnergyLevel == other.batteryEnergyLevel &&
            aqiIndoor == other.aqiIndoor &&
            pm25Indoor == other.pm25Indoor &&
            maintenanceKm == other.maintenanceKm &&
            ignitionState == other.ignitionState &&
            oilLevelEvent == other.oilLevelEvent &&
            brakeFluidEvent == other.brakeFluidEvent &&
            coolantWarnEvent == other.coolantWarnEvent &&
            fuelLowWarnEvent == other.fuelLowWarnEvent &&
            tripFuelConsumption == other.tripFuelConsumption &&
            tripKm == other.tripKm &&
            tripDurationMs == other.tripDurationMs &&
            trip1Km == other.trip1Km &&
            trip1DurationMin == other.trip1DurationMin &&
            trip1AvgFuel == other.trip1AvgFuel
    }

    private fun floatSame(a: Float, b: Float): Boolean =
        (a.isNaN() && b.isNaN()) || a == b

    private fun nullableFloatSame(a: Float?, b: Float?): Boolean =
        when {
            a == null && b == null -> true
            a == null || b == null -> false
            else -> floatSame(a, b)
        }

    private fun floatArraySame(a: FloatArray, b: FloatArray): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            if (!floatSame(a[i], b[i])) return false
        }
        return true
    }

    private fun boolArraySame(a: BooleanArray?, b: BooleanArray?): Boolean =
        when {
            a == null && b == null -> true
            a == null || b == null -> false
            else -> a.contentEquals(b)
        }
}

/**
 * 车辆信号的上一次取值。
 *
 * 桌面每秒刷新一次（[currentVehicleInfo]），如果每次刷新都写一条日志会直接把日志文件刷爆，
 * 所以这里只保留上一轮的快照，**只在数值变化时**才落一条日志。
 */
private object SignalTrace {
    var source: String? = null
    var rangeKm: Int? = null
    var gear: String? = null
    var doors: List<Boolean?>? = null
    var doorsAll: Boolean? = null
    var hood: Boolean? = null
    var trunk: Boolean? = null
    var driveModeLabel: String? = null
    var driveModeRaw: Int? = null
    var tires: FloatArray? = null
    var fuelPercent: Int? = null
    var odometerKm: Int? = null
    var windows: BooleanArray? = null
    var ambientTemp: Float? = null
    var avgFuel: Double? = null
    var tripFuel: Double? = null
}

private const val DRIVE_MODE_FAIL_RETRY_MS = 10_000L
@Volatile
private var driveModeFailNextTryAt = 0L
@Volatile
private var lastValidDriveModeRaw: Int? = null

/** 当前网关能给出的车辆概览；真车通道暂时只提供温度/续航这类基础项。 */
fun currentVehicleInfo(): VehicleInfo {
    val gw = try {
        VehicleController.gateway
    } catch (e: Throwable) {
        return VehicleInfo(source = "未连接")
    }
    // 后台采样线程顺手刷新「本车支持的驾驶模式」（内部自带节流，不会每秒查 12 路信号）。
    VehicleController.maybeRefreshSupportedDriveModes(gw)
    // 驾驶模式原始值：日志里要同时给出「模式值」和「短标签」。
    var driveModeRaw: Int? = null
    // 模拟通道：读回自己刚写进去的模式，模拟器上也能看到「切完状态栏跟着变」。
    if (gw is MockVehicleGateway) {
        driveModeRaw = runCatching { gw.readFunction(DriveMode.FUNCTION_DRIVE_MODE_SELECT) }.getOrNull()
    }
    val info = when (gw) {
        is MockVehicleGateway -> VehicleInfo(
            ambientTemp = gw.ambientTempC() ?: 26.5f,
            rangeKm = gw.rangeKm() ?: 386,
            odometerKm = 12480,
            speedKmh = gw.speedKmh,
            gear = gw.gear,
            tires = gw.tirePressures() ?: floatArrayOf(240f, 240f, 238f, 235f),
            fuelPercent = gw.fuelPercent(),
            fuelLiters = CarSignalMath.fuelLiters(
                gw.fuelPercent(),
                CarSignalMath.capacityLiters(gw.simFuelCapacityLiters) ?: 0f,
            ),
            source = gw.displayName,
            avgFuelConsumption = 6.8,
            batteryVoltage = 12.6f,
            batteryEnergyLevel = BatteryVoltageProbe.ENERGY_LEVEL_HIGH,
            aqiIndoor = gw.simAqiIndoor,
            pm25Indoor = gw.simPm25Indoor,
            maintenanceKm = 6500,
            ignitionState = AdaptapiSensors.IGNITION_ACTIVE,
            oilLevelEvent = AdaptapiSensors.OIL_LEVEL_OK,
            brakeFluidEvent = AdaptapiSensors.BRAKE_FLUID_OK,
            coolantWarnEvent = AdaptapiSensors.WARN_NORMAL,
            fuelLowWarnEvent = AdaptapiSensors.WARN_NORMAL,
            tripKm = gw.simTrip2Km,
            tripDurationMs = gw.simTrip2Minutes * 60_000L.toDouble(),
            trip1Km = gw.simTrip1Km,
            trip1DurationMin = gw.simTrip1Minutes,
            trip1AvgFuel = 6.8,
            // 模拟车辆：四门 / 四窗 / 两个盖默认全关
            doorsClosed = gw.simDoorsClosed.map { it },
            doorsAllClosed = true,
            windowsOpen = gw.simWindowsOpen.copyOf(),
            windowsAllClosed = gw.simWindowsOpen.none { it },
            sunroofOpen = gw.simSunroofOpen,
            hoodClosed = gw.simHoodClosed,
            trunkClosed = gw.simTrunkClosed,
            centralLocked = false,
            driveModeLabel = driveModeRaw?.let { DriveMode.currentShortLabel(it) },
            driveModeRaw = driveModeRaw,
        )
        else -> {
            val ctx = VehicleController.appContext()
            // 车身属性通道（车门/车窗/总里程）：`android.car` 的 CarPropertyManager。
            // 之前车窗完全没有回读来源，桌面显示的是本地乐观值。
            if (ctx != null) CarBodySignals.attach(ctx)
            val signalsReady = ctx != null && EcarxSignals.connect(ctx)
            // 续航多级降级：
            // 1. AdaptAPI ISensor (1050624)
            // 2. ECarXCar CarSignalManager (getDstToEmpty / getScrDstToEmpty) & PHEV (PA_TS_DTEIndicated)
            // 3. 标准 VHAL RANGE_REMAINING (0x11600308) → E03 VHAL DstToEmpty 属性兜底
            // 4. ITripData IDrivingInfo (PA_TS_DTEIndicated / PA_TS_DTEHVBattIndicated)
            val sensorRange = gw.rangeKm()
            val ecarxRange = if (sensorRange == null && signalsReady) EcarxSignals.rangeKm() else null
            val vhalRange = if (sensorRange == null && ecarxRange == null) {
                CarBodySignals.readRangeRemainingKm() ?: CarBodySignals.readE03RangeKmViaProperty()
            } else null
            val trip = TripDataReader.stats()
            val tripDteRange = if (sensorRange == null && ecarxRange == null && vhalRange == null) {
                trip.dteFuelKm ?: trip.dteEleKm
            } else null
            val range = sensorRange ?: ecarxRange ?: vhalRange ?: tripDteRange ?: -1
            // 驾驶模式：优先读一参 `getFunctionValue(0x22010100)`，再退 E03 实车 zone=1 / 0 / 2；
            // 过滤 253..255 读失败哨兵，并在熄火/服务瞬断期保持最近一次有效驾驶模式，确保首屏左上角常驻稳定不跳「待命」。
            val nowMs = System.currentTimeMillis()
            val freshModeRaw = if (nowMs < driveModeFailNextTryAt) {
                null
            } else {
                val raw = try {
                    gw.readFunction(DriveMode.FUNCTION_DRIVE_MODE_SELECT)?.takeUnless { DriveMode.isReadError(it) }
                        ?: gw.readValue(DriveMode.FUNCTION_DRIVE_MODE_SELECT, 1)?.takeUnless { DriveMode.isReadError(it) }
                        ?: gw.readValue(DriveMode.FUNCTION_DRIVE_MODE_SELECT, 0)?.takeUnless { DriveMode.isReadError(it) }
                        ?: gw.readValue(DriveMode.FUNCTION_DRIVE_MODE_SELECT, DriveMode.ZONE)?.takeUnless { DriveMode.isReadError(it) }
                } catch (e: Throwable) {
                    null
                }
                if (raw == null) {
                    driveModeFailNextTryAt = nowMs + DRIVE_MODE_FAIL_RETRY_MS
                } else {
                    driveModeFailNextTryAt = 0L
                    if (DriveMode.normalizeModeId(raw) != DriveMode.SELECTION_NONE || raw in 1..11) {
                        lastValidDriveModeRaw = raw
                    }
                }
                raw
            }
            driveModeRaw = freshModeRaw ?: lastValidDriveModeRaw
            val driveMode = driveModeRaw?.let { DriveMode.currentShortLabel(it) }
            // 胎压：AdaptAPI 的 TPMS 通道
            val tires = gw.tirePressures()
            // 车身状态（车门 / 引擎盖 / 后备箱）：按来源顺序编排
            // （car_signal → IDoorAndWindow → BCM_DOOR_POS → DOOR_POS 属性 → MC），
            // 见 `BodyState.resolve`。
            val body = BodyState.resolve(gw, signalsReady, ctx)
            // 车窗：IDoorAndWindow → BCM_FUNC_WINDOW → WINDOW_POS 属性
            // （前只有最后一档，而那一档在这台车上不可用）
            val windows = WindowState.resolve(gw, ctx)
            // 行程1（总行程）只有 VHAL TS_* 属性一条路（ITripData 没有行程1 的 API）。
            val trip1 = runCatching { TripSignals.readTrip1() }.getOrNull()
            // 行程2 兜底：ITripData 读不到时用 TS_OdometerTripMeter2 / TS_EDT_time2。
            val trip2Fallback = if (trip.tripKm == null) {
                runCatching { TripSignals.readTrip2() }.getOrNull()
            } else {
                null
            }
            // 总里程改为**两条路都读，传感器优先**。
            //
            // 原来只有属性通道（`CarBodySignals.readOdometerKm` → `PERF_ODOMETER` / `ODOMETER`），
            // 而那条路在这台车机上从来没读到过值 —— 桌面行程卡的「总里程」一直是 `--`。
            //
            // 现在第一顺位走 AdaptAPI 的 `ISensor`：`SENSOR_TYPE_ODOMETER = 1050368`，
            // 厂商 SDK 里取值 / 支持判定 / 监听注册 / 变化回调**四样都有**，
            // 单位确定是公里（值域 0..2,000,000），不用再猜米/公里。
            // 属性通道退成兜底 —— 万一将来它在别的车型上能用。
            val odoSensor = AdaptapiSensors.odometerKm().takeIf { it > 0 }
            val odometer = odoSensor ?: CarBodySignals.readOdometerKm() ?: -1
            // 实车行驶日志验证（E03 512）：car_signal 通道（GearIndcn + DrvrDesDir）直出 P / R / D 三挡（已精简去掉 N 挡显示）；
            // 标准 VHAL 0x11400400 在 E03 上常年停在 status=2(UNAVAILABLE) 的死值 4(P)，不可抢占真车通道。
            val rawGear = (if (signalsReady) EcarxSignals.gear() else null)
                ?: AdaptapiSensors.gearChar()
                ?: CarBodySignals.readGearChar()
            val resolvedGear = when (rawGear) {
                'D' -> "D"
                'R' -> "R"
                else -> "P"
            }
            val battVoltage = BatteryVoltageProbe.readVoltage(ctx, signalsReady)
            val battEnergyLevel = BatteryVoltageProbe.readEnergyLevel()
                ?: battVoltage?.takeIf { it > 0f }?.let { v ->
                    if (v >= 11.8f) BatteryVoltageProbe.ENERGY_LEVEL_HIGH else BatteryVoltageProbe.ENERGY_LEVEL_LOW
                }
            val resolvedTripKm = trip.tripKm ?: trip2Fallback?.distanceKm
            val phevClusterFuel = EcarxSignals.phevClusterAlignedFuel(
                context = ctx,
                liveTripKm = resolvedTripKm,
            )
            val resolvedAmbientTemp = EcarxSignals.ambientTempC()
                ?: gw.ambientTempC()
                ?: CarBodySignals.readOutsideTempC()
                ?: Float.NaN
            val resolvedSpeedKmh = (
                AdaptapiSensors.pollCarSpeedKmh()
                    ?: (if (signalsReady) EcarxSignals.speedKmh() else null)
                    ?: 0
                ).coerceAtLeast(0)
            VehicleInfo(
                rangeKm = range,
                odometerKm = odometer,
                speedKmh = resolvedSpeedKmh,
                gear = resolvedGear,
                ambientTemp = resolvedAmbientTemp,
                driveModeLabel = driveMode,
                driveModeRaw = driveModeRaw,
                tires = tires ?: floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
                fuelPercent = gw.fuelPercent(),
                fuelLiters = CarSignalMath.fuelLiters(
                    gw.fuelPercent(),
                    AdaptapiSensors.fuelCapacityRaw(),
                ),
                source = if (range >= 0) "${gw.displayName} + ISensor" else gw.displayName,
                doorsClosed = body.doors,
                doorsAllClosed = if (body.valid) body.allClosed else null,
                hoodClosed = body.hood,
                trunkClosed = body.trunk,
                centralLocked = EcarxSignals.centralLocked(),
                windowsOpen = windows.open,
                windowsAllClosed = windows.allClosed,
                sunroofOpen = WindowState.resolveSunroofOpen(gw, signalsReady),
                // 平均油耗优先级（E03 实车 27.8km 全程日志与字节码核实）：
                // 1. 优先读 DIM 仪表盘广播表显平均油耗（CarSignalManager.getFuCnsAvg / 0x7356）；
                // 2. 次选 PA_TS_fuelStats100(5km桶) + PA_TS_fuelStats10(0.5km桶) + 尾段 + 驻车怠速全程融合（对齐仪表盘行程 2 表显）；
                // 3. 其次 ECarXCarPhevManager.getPA_TS_TripAverageConsumption（最近 10km 滚动平均油耗）；
                // 4. 其次 VHAL TripSignals（PAFloatType + area 0x20000000）；
                // 5. 再退回 ITripData 行程油耗反解 / onAvgEnergyInfoUpdate。
                avgFuelConsumption = (if (signalsReady) EcarxSignals.avgFuelConsumptionL100() else null)
                    ?: phevClusterFuel?.avgL100?.takeIf { it in 1.0..40.0 }
                    ?: (if (signalsReady) EcarxSignals.phevTripAvgFuelL100() else null)
                    ?: trip1?.avgFuelL100?.takeIf { it in 1.0..40.0 }
                    ?: trip2Fallback?.avgFuelL100?.takeIf { it in 1.0..40.0 }
                    ?: trip.avgFuelConsumptionFromTrip?.takeIf { it in 1.0..40.0 }
                    ?: trip.avgFuelConsumption?.takeIf { it in 1.0..40.0 },
                batteryVoltage = battVoltage,
                batteryEnergyLevel = battEnergyLevel,
                aqiIndoor = AdaptapiSensors.aqiIndoor().takeIf { it > 0 },
                pm25Indoor = AdaptapiSensors.pm25Indoor().takeIf { it > 0 },
                maintenanceKm = AdaptapiSensors.maintenanceKm().takeIf { it > 0 },
                ignitionState = AdaptapiSensors.ignitionEvent().takeIf { it > 0 },
                oilLevelEvent = AdaptapiSensors.oilLevelEvent().takeIf { it > 0 },
                brakeFluidEvent = AdaptapiSensors.brakeFluidEvent().takeIf { it > 0 },
                coolantWarnEvent = AdaptapiSensors.coolantWarnEvent().takeIf { it > 0 },
                fuelLowWarnEvent = AdaptapiSensors.fuelLowWarnEvent().takeIf { it > 0 },
                tripFuelConsumption = phevClusterFuel?.totalLiters ?: trip.tripFuelConsumption,
                tripKm = resolvedTripKm,
                tripDurationMs = trip.tripDurationMs ?: trip2Fallback?.durationMs?.toDouble(),
                trip1Km = trip1?.distanceKm,
                trip1DurationMin = trip1?.durationMinutes,
                trip1AvgFuel = trip1?.avgFuelL100 ?: trip.avgFuelConsumption,
            )
        }
    }
    logSignalChanges(info, driveModeRaw)
    return info
}

/**
 * 车辆信号变化日志：**只在数值变化时**记一条。
 *
 * 排障场景：续航/车门/胎压/驾驶模式这些值在真机上要么读不到、要么一直不变，
 * 出问题时需要知道「到底是读不到，还是读到了但没变」——
 * 所以变化记 INFO，读不到的变化也记一条 WARN。
 */
private fun logSignalChanges(info: VehicleInfo, driveModeRaw: Int?) {
    val trace = SignalTrace

    if (trace.source != info.source) {
        Logx.i(LogTags.SIGNAL, "车辆数据源变化", "from" to trace.source, "to" to info.source)
        trace.source = info.source
    }

    if (trace.gear != info.gear) {
        Logx.i(LogTags.SIGNAL, "挡位变化", "from" to trace.gear, "to" to info.gear, "speedKmh" to info.speedKmh)
        trace.gear = info.gear
    }

    if (trace.rangeKm != info.rangeKm) {
        val from = trace.rangeKm
        if (info.rangeKm < 0) {
            // 排障场景：续航从有值变成读不到，说明信号链路掉线了。
            Logx.w(LogTags.SIGNAL, "续航变为不可读", "from" to from)
        } else {
            Logx.i(LogTags.SIGNAL, "续航变化", "from" to from, "to" to info.rangeKm)
        }
        trace.rangeKm = info.rangeKm
    }

    val doors = info.doorsClosed
    if (!sameDoors(trace.doors, doors)) {
        Logx.i(
            LogTags.SIGNAL,
            "车门状态变化",
            "from" to (trace.doors?.joinToString(",") ?: "无"),
            "to" to (doors?.joinToString(",") ?: "不可读"),
        )
        trace.doors = doors?.toList()
    }

    if (trace.doorsAll != info.doorsAllClosed) {
        Logx.i(
            LogTags.SIGNAL,
            "车门整体状态变化",
            "from" to (trace.doorsAll?.toString() ?: "无"),
            "to" to (info.doorsAllClosed?.toString() ?: "不可读"),
        )
        trace.doorsAll = info.doorsAllClosed
    }

    if (trace.hood != info.hoodClosed) {
        Logx.i(LogTags.SIGNAL, "前舱盖状态变化", "from" to trace.hood, "to" to info.hoodClosed)
        trace.hood = info.hoodClosed
    }

    if (trace.trunk != info.trunkClosed) {
        Logx.i(LogTags.SIGNAL, "后备箱状态变化", "from" to trace.trunk, "to" to info.trunkClosed)
        trace.trunk = info.trunkClosed
    }

    if (trace.driveModeLabel != info.driveModeLabel) {
        // 驾驶模式切换：短标签 + 模式值一起给出，方便对照固件的模式枚举。
        Logx.i(
            LogTags.SIGNAL,
            "驾驶模式变化",
            "from" to trace.driveModeLabel,
            "to" to info.driveModeLabel,
            "prevMode" to trace.driveModeRaw,
            "mode" to driveModeRaw,
            "label" to info.driveModeLabel,
        )
        trace.driveModeLabel = info.driveModeLabel
    }
    if (driveModeRaw != null) trace.driveModeRaw = driveModeRaw

    if (trace.fuelPercent != info.fuelPercent) {
        val from = trace.fuelPercent
        if (info.fuelPercent == null) {
            Logx.w(LogTags.SIGNAL, "油量变为不可读", "from" to from)
        } else {
            Logx.i(LogTags.SIGNAL, "油量变化", "from" to from, "to" to info.fuelPercent)
        }
        trace.fuelPercent = info.fuelPercent
    }

    if (!sameTires(trace.tires, info.tires)) {
        Logx.i(
            LogTags.SIGNAL,
            "胎压变化",
            "from" to (trace.tires?.joinToString(",") ?: "无"),
            "to" to info.tires.joinToString(","),
        )
        trace.tires = info.tires.copyOf()
    }

    // 总里程 / 车窗 / 平均油耗
    if (trace.odometerKm != info.odometerKm) {
        Logx.i(LogTags.SIGNAL, "总里程变化", "from" to trace.odometerKm, "to" to info.odometerKm)
        trace.odometerKm = info.odometerKm
    }

    val windows = info.windowsOpen
    if (!sameWindows(trace.windows, windows)) {
        Logx.i(
            LogTags.SIGNAL,
            "车窗状态变化",
            "from" to (trace.windows?.joinToString(",") ?: "无"),
            "to" to (windows?.joinToString(",") ?: "不可读"),
        )
        trace.windows = windows?.copyOf()
    }

    val ambDouble = if (info.ambientTemp.isNaN()) null else info.ambientTemp.toDouble()
    val prevAmbDouble = trace.ambientTemp?.takeIf { !it.isNaN() }?.toDouble()
    if (!sameDoubleRounded(prevAmbDouble, ambDouble, 10.0)) {
        Logx.i(
            LogTags.SIGNAL,
            "车外环温变化",
            "from" to formatDecimal(prevAmbDouble, "%.1f"),
            "to" to formatDecimal(ambDouble, "%.1f"),
        )
        trace.ambientTemp = if (info.ambientTemp.isNaN()) null else info.ambientTemp
    }

    // 按 0.1 L/100km（平均油耗）与 0.05 L（本行程油耗）去抖，消除浮点第 7 位尾差导致的 INFO 刷屏。
    if (!sameDoubleRounded(trace.avgFuel, info.avgFuelConsumption, 10.0)) {
        Logx.i(
            LogTags.SIGNAL,
            "平均油耗变化",
            "from" to formatDecimal(trace.avgFuel, "%.1f"),
            "to" to formatDecimal(info.avgFuelConsumption, "%.1f"),
        )
        trace.avgFuel = info.avgFuelConsumption
    }

    if (!sameDoubleRounded(trace.tripFuel, info.tripFuelConsumption, 20.0)) {
        Logx.i(
            LogTags.SIGNAL,
            "本行程油耗变化",
            "from" to formatDecimal(trace.tripFuel, "%.2f"),
            "to" to formatDecimal(info.tripFuelConsumption, "%.2f"),
        )
        trace.tripFuel = info.tripFuelConsumption
    }
}

private fun sameDoubleRounded(a: Double?, b: Double?, scale: Double): Boolean {
    if (a == null || b == null) return a == null && b == null
    if (a.isNaN() || b.isNaN()) return a.isNaN() && b.isNaN()
    return Math.round(a * scale) == Math.round(b * scale)
}

private fun formatDecimal(v: Double?, fmt: String): String =
    if (v == null || v.isNaN() || v.isInfinite()) "null" else String.format(java.util.Locale.US, fmt, v)

/** 车门状态比较（逐门独立；null 项按「不可读」原样比较，避免每次刷新都记）。 */
private fun sameDoors(a: List<Boolean?>?, b: List<Boolean?>?): Boolean = a == b

/** 车窗状态比较（null = 不可读，与 null 视为相同，避免每次刷新都记）。 */
private fun sameWindows(a: BooleanArray?, b: BooleanArray?): Boolean {
    if (a == null || b == null) return a == null && b == null
    return a.contentEquals(b)
}

/** 胎压比较：NaN 与 NaN 视为相同（真车读不到时胎压是 NaN，不能每次都当成变化）。 */
private fun sameTires(a: FloatArray?, b: FloatArray): Boolean {
    if (a == null) return false
    if (a.size != b.size) return false
    for (i in b.indices) {
        if (a[i].isNaN() && b[i].isNaN()) continue
        if (a[i] != b[i]) return false
    }
    return true
}
