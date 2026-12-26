package com.cardesk.launcher.core.cloud

import com.cardesk.launcher.core.WindowOffAlert
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import java.util.Locale
import kotlin.math.abs

/**
 * 驻车哨兵上报阶段枚举。
 */
enum class SentinelStage(val wireName: String, val urgent: Boolean) {
    /** 行驶后挂入 P 挡：预建 TLS 连接并预存驻车坐标、油量、胎压，防止进地库深处或锁车瞬断丢失定位。 */
    PARKED_P("PARKED_P", urgent = false),

    /** 熄火断电并避开升窗电机运转压降后：上报静态 12V 电压、车窗与门锁快照。 */
    IGNITION_OFF("IGNITION_OFF", urgent = false),

    /** 熄火推门离车满 60 秒且尚未上锁时：若存在车窗/天窗未关或车门/两盖未关严，提前上报触发强提醒。 */
    EXIT_OPEN_CHECK("EXIT_OPEN_CHECK", urgent = false),

    /** 车外上锁（`LockSt2 -> Lockd/Safe`）：`< 120ms` 瞬发终态快照；若锁车后仍有窗/门未关则云端 0 秒直推告警。 */
    LOCKED("LOCKED", urgent = true),

    /** 熄火推门离车并关门后满固定 3 分钟（`180s`）仍未上锁且车机未休眠：实锤忘锁车离车并触发强提醒。 */
    UNLOCKED_TIMEOUT("UNLOCKED_TIMEOUT", urgent = false),

    /** 车机收到熄屏 / STR 休眠广播前的终态兜底刷盘。 */
    SCREEN_OFF_FINAL("SCREEN_OFF_FINAL", urgent = true),

    /** 用户在设置页开启开关或点「立即同步」时的主动实况上报。 */
    MANUAL_SYNC("MANUAL_SYNC", urgent = false),
}

/**
 * 驻车异常分类与告警详情（严格遵守 `null / NaN != 异常` 铁律，读不到绝不误报）。
 */
data class ParkingAnomaly(
    val code: String,
    val title: String,
    val body: String,
    val level: String = "timeSensitive",
)

object ParkingAnomalyEvaluator {

    const val CODE_WINDOW_OPEN = "WINDOW_OPEN"
    const val CODE_DOOR_OR_LID_OPEN = "DOOR_OR_LID_OPEN"
    const val CODE_UNLOCKED_3MIN = "UNLOCKED_3MIN"
    const val CODE_BATTERY_LOW = "BATTERY_LOW"
    const val CODE_TIRE_ABNORMAL = "TIRE_ABNORMAL"

    /** 12V 蓄电池静态亏电强提醒阈值（V）。 */
    const val LOW_BATTERY_THRESHOLD_V = 11.8f

    /** 12V 蓄电池严重亏电阈值（V）。 */
    const val CRITICAL_BATTERY_THRESHOLD_V = 11.5f

    /** 蓄电池健康电压阈值（V，高于等于此值为绿色健康，介于 11.8~12.2V 为琥珀关注）。 */
    const val HEALTHY_BATTERY_THRESHOLD_V = 12.2f

    /** 轮胎低压告警阈值（kPa，对应 1.95 bar）。 */
    const val TIRE_MIN_KPA = 195f

    /** 轮胎高压告警阈值（kPa，对应 3.10 bar）。 */
    const val TIRE_MAX_KPA = 310f

    /** 同轴左右轮胎压差慢撒气预警阈值（kPa，对应 0.25 bar）。 */
    const val TIRE_AXLE_DIFF_KPA = 25f

    private val DOOR_LABELS = arrayOf("主驾车门", "副驾车门", "左后车门", "右后车门")
    private val WHEEL_LABELS = arrayOf("左前轮", "右前轮", "左后轮", "右后轮")

    fun collectOpenDoorsAndLids(
        doorsClosed: List<Boolean?>?,
        hoodClosed: Boolean?,
        trunkClosed: Boolean?,
    ): List<String> {
        val out = ArrayList<String>(6)
        if (doorsClosed != null) {
            for (i in 0 until minOf(4, doorsClosed.size)) {
                if (doorsClosed[i] == false) {
                    out.add(DOOR_LABELS[i])
                }
            }
        }
        if (hoodClosed == false) out.add("前机盖")
        if (trunkClosed == false) out.add("后备箱")
        return out
    }

    fun batteryHealthTag(staticVoltage: Float?, energyLevel: Int?): String {
        if (staticVoltage != null && !staticVoltage.isNaN() && staticVoltage > 5f) {
            return when {
                staticVoltage < LOW_BATTERY_THRESHOLD_V -> "LOW"
                staticVoltage < HEALTHY_BATTERY_THRESHOLD_V -> "WARN"
                else -> "OK"
            }
        }
        if (energyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW) return "LOW"
        return "UNKNOWN"
    }

    /**
     * 评估驻车终态五类异常：
     * - 门窗告警仅在确认离车/锁车阶段（`LOCKED` / `EXIT_OPEN_CHECK` / `UNLOCKED_TIMEOUT` / `SCREEN_OFF_FINAL`）触发，
     *   避免车主刚挂 P 挡或刚按熄火键尚未关窗下车时抢先误报；
     * - 未锁门告警仅在 `UNLOCKED_TIMEOUT`（熄火下车关门满固定 3 分钟仍为 `centralLocked == false`）触发；
     * - 电瓶与胎压异常在 `IGNITION_OFF` 及后续驻车阶段均可检出。
     */
    fun evaluate(
        stage: SentinelStage,
        centralLocked: Boolean?,
        doorsClosed: List<Boolean?>?,
        hoodClosed: Boolean?,
        trunkClosed: Boolean?,
        windowsOpen: BooleanArray?,
        windowsAllClosed: Boolean?,
        sunroofOpen: Boolean?,
        staticBatteryV: Float?,
        batteryEnergyLevel: Int?,
        tiresKpa: FloatArray?,
    ): List<ParkingAnomaly> {
        val out = ArrayList<ParkingAnomaly>(4)
        val checkClosure = stage == SentinelStage.LOCKED ||
            stage == SentinelStage.EXIT_OPEN_CHECK ||
            stage == SentinelStage.UNLOCKED_TIMEOUT ||
            stage == SentinelStage.SCREEN_OFF_FINAL

        val openWindows = WindowOffAlert.openWindowLabels(windowsOpen, windowsAllClosed, sunroofOpen)
        if (checkClosure && openWindows.isNotEmpty()) {
            out.add(
                ParkingAnomaly(
                    code = CODE_WINDOW_OPEN,
                    title = "领克 03 车窗/天窗未关",
                    body = "检测到车辆驻车离车后，【${openWindows.joinToString("、")}】尚未关闭，请及时处理。",
                ),
            )
        }

        val openDoorsLids = collectOpenDoorsAndLids(doorsClosed, hoodClosed, trunkClosed)
        if (checkClosure && openDoorsLids.isNotEmpty()) {
            out.add(
                ParkingAnomaly(
                    code = CODE_DOOR_OR_LID_OPEN,
                    title = "领克 03 车门/尾门未关严",
                    body = "检测到【${openDoorsLids.joinToString("、")}】未完全闭合，可能导致无法落锁与蓄电池耗电。",
                ),
            )
        }

        if (stage == SentinelStage.UNLOCKED_TIMEOUT && centralLocked == false) {
            val winNote = if (openWindows.isEmpty()) "四窗已关" else "且${openWindows.joinToString("、")}未关"
            out.add(
                ParkingAnomaly(
                    code = CODE_UNLOCKED_3MIN,
                    title = "领克 03 离车 3 分钟未锁门",
                    body = "车辆已熄火离车满 3 分钟仍处于未上锁状态（$winNote），请确认锁车。",
                ),
            )
        }

        val checkHealth = stage != SentinelStage.PARKED_P && stage != SentinelStage.MANUAL_SYNC
        if (checkHealth) {
            val validBatt = staticBatteryV?.takeIf { !it.isNaN() && it in 5f..30f }
            val isLowBatt = (validBatt != null && validBatt < LOW_BATTERY_THRESHOLD_V) ||
                (validBatt == null && batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW)
            if (isLowBatt) {
                val voltText = validBatt?.let { String.format(Locale.US, "%.1fV", it) } ?: "电量偏低"
                out.add(
                    ParkingAnomaly(
                        code = CODE_BATTERY_LOW,
                        title = "领克 03 蓄电池亏电预警 ($voltText)",
                        body = "驻车静态电压低于 11.8V 安全阈值（当前 $voltText），建议近期行驶充电以防启动困难。",
                    ),
                )
            }

            evaluateTireAnomaly(tiresKpa)?.let { out.add(it) }
        }

        return out
    }

    fun evaluateTireAnomaly(tiresKpa: FloatArray?): ParkingAnomaly? {
        if (tiresKpa == null || tiresKpa.size < 4) return null
        val valid = BooleanArray(4) { idx ->
            val p = tiresKpa[idx]
            !p.isNaN() && !p.isInfinite() && p in 31f..630f
        }
        if (!valid.any { it }) return null

        val issues = ArrayList<String>(4)
        for (i in 0 until 4) {
            if (!valid[i]) continue
            val p = tiresKpa[i]
            val pInt = p.toInt()
            if (p < TIRE_MIN_KPA) {
                issues.add("${WHEEL_LABELS[i]}偏低(${pInt}kPa)")
            } else if (p > TIRE_MAX_KPA) {
                issues.add("${WHEEL_LABELS[i]}偏高(${pInt}kPa)")
            }
        }
        if (valid[0] && valid[1]) {
            val diffFront = abs(tiresKpa[0] - tiresKpa[1])
            if (diffFront >= TIRE_AXLE_DIFF_KPA && issues.isEmpty()) {
                val lowerLabel = if (tiresKpa[0] < tiresKpa[1]) WHEEL_LABELS[0] else WHEEL_LABELS[1]
                issues.add("前轴压差${diffFront.toInt()}kPa(${lowerLabel}疑似慢撒气)")
            }
        }
        if (valid[2] && valid[3]) {
            val diffRear = abs(tiresKpa[2] - tiresKpa[3])
            if (diffRear >= TIRE_AXLE_DIFF_KPA && issues.none { it.contains("后轮") }) {
                val lowerLabel = if (tiresKpa[2] < tiresKpa[3]) WHEEL_LABELS[2] else WHEEL_LABELS[3]
                issues.add("后轴压差${diffRear.toInt()}kPa(${lowerLabel}疑似慢撒气)")
            }
        }
        if (issues.isEmpty()) return null

        val summaryFour = (0 until 4).joinToString(" / ") { idx ->
            if (valid[idx]) "${WHEEL_LABELS[idx].take(2)} ${tiresKpa[idx].toInt()}" else "${WHEEL_LABELS[idx].take(2)} --"
        }
        return ParkingAnomaly(
            code = CODE_TIRE_ABNORMAL,
            title = "领克 03 胎压异常预警",
            body = "检测到${issues.joinToString("、")}；当前四轮：$summaryFour kPa，请及时检查轮胎。",
        )
    }
}

/**
 * 驻车哨兵四阶边沿状态机（纯 Kotlin 零 Android 依赖，100% 可单测）。
 *
 * 时间常量：
 * - 熄火静态电压采样避让窗：[BATTERY_SETTLE_DELAY_MS] = `2,800ms`（且要求 `windowMotorSettling == false`）；
 * - 熄火离车未关窗/门提前检查窗：[OPEN_AJAR_CHECK_DELAY_MS] = `60,000ms`（1 分钟）；
 * - 熄火下车关门后未锁门强提醒延时：[UNLOCKED_REMINDER_DELAY_MS] = **`180,000ms`（固定 3 分钟）**。
 */
class ParkingSentinelStateMachine(
    val unlockedReminderDelayMs: Long = UNLOCKED_REMINDER_DELAY_MS,
    val openAjarCheckDelayMs: Long = OPEN_AJAR_CHECK_DELAY_MS,
    val batterySettleDelayMs: Long = BATTERY_SETTLE_DELAY_MS,
) {

    companion object {
        const val UNLOCKED_REMINDER_DELAY_MS = 180_000L
        const val OPEN_AJAR_CHECK_DELAY_MS = 60_000L
        const val BATTERY_SETTLE_DELAY_MS = 2_800L
    }

    data class Input(
        val nowMs: Long,
        val wallEpochSec: Long,
        val ignitionState: Int?,
        val gear: String,
        val speedKmh: Int,
        val centralLocked: Boolean?,
        val doorsClosed: List<Boolean?>?,
        val hoodClosed: Boolean?,
        val trunkClosed: Boolean?,
        val windowsOpen: BooleanArray?,
        val windowsAllClosed: Boolean?,
        val sunroofOpen: Boolean?,
        val batteryVoltage: Float?,
        val batteryEnergyLevel: Int?,
        val tiresKpa: FloatArray?,
        val windowMotorSettling: Boolean,
    )

    data class Output(
        val reportStage: SentinelStage? = null,
        val tripId: String = "",
        val settledBatteryV: Float? = null,
        /** 距离下一次定时器复核的毫秒数（`<= 0` 表示无需挂起定时唤醒）。 */
        val nextTimerDelayMs: Long = 0L,
    )

    private var tripSeq: Int = 0
    var currentTripId: String = ""
        private set

    private var armedByPoweredSession: Boolean = false
    private var movedSinceLastParkReport: Boolean = false
    private var parkedPReported: Boolean = false

    private var ignitionOffAtMs: Long = 0L
    private var ignitionOffReported: Boolean = false
    private var settledBatteryVoltage: Float? = null

    private var driverDoorOpenedSinceOff: Boolean = false
    private var driverDoorClosedAfterOpen: Boolean = false
    private var exitDoorClosedAtMs: Long = 0L

    private var exitOpenCheckReported: Boolean = false
    private var lockedReported: Boolean = false
    private var unlockedTimeoutReported: Boolean = false

    fun reset() {
        currentTripId = ""
        armedByPoweredSession = false
        movedSinceLastParkReport = false
        parkedPReported = false
        ignitionOffAtMs = 0L
        ignitionOffReported = false
        settledBatteryVoltage = null
        driverDoorOpenedSinceOff = false
        driverDoorClosedAfterOpen = false
        exitDoorClosedAtMs = 0L
        exitOpenCheckReported = false
        lockedReported = false
        unlockedTimeoutReported = false
    }

    fun onStep(input: Input): Output {
        val drivingOrActive = WindowOffAlert.isPoweredDrivingOrActive(input.ignitionState)
        val driverDoorOpen = input.doorsClosed?.getOrNull(0) == false
        val driverDoorClosed = input.doorsClosed?.getOrNull(0) == true

        if (drivingOrActive) {
            if (!armedByPoweredSession || ignitionOffAtMs > 0L || currentTripId.isEmpty()) {
                tripSeq++
                currentTripId = "t-${input.wallEpochSec}-$tripSeq"
                armedByPoweredSession = true
                movedSinceLastParkReport = false
                parkedPReported = false
            }
            // 重新上电点火：清空上一轮熄火离车周期全部标记
            ignitionOffAtMs = 0L
            ignitionOffReported = false
            settledBatteryVoltage = null
            driverDoorOpenedSinceOff = false
            driverDoorClosedAfterOpen = false
            exitDoorClosedAtMs = 0L
            exitOpenCheckReported = false
            lockedReported = false
            unlockedTimeoutReported = false

            if (input.speedKmh >= 5 || input.gear == "D" || input.gear == "R") {
                movedSinceLastParkReport = true
                parkedPReported = false
            }
            if (movedSinceLastParkReport && input.gear == "P" && input.speedKmh == 0 && !parkedPReported) {
                parkedPReported = true
                movedSinceLastParkReport = false
                return Output(
                    reportStage = SentinelStage.PARKED_P,
                    tripId = currentTripId,
                    settledBatteryV = null,
                    nextTimerDelayMs = 0L,
                )
            }
            return Output(tripId = currentTripId)
        }

        // 未经历过上电/行驶会话（例如清晨刚拉门上车尚未点火，或冷启动信号未知）绝不误触发离车哨兵
        if (!armedByPoweredSession || !isOffOrConvenience(input.ignitionState)) {
            return Output(tripId = currentTripId)
        }

        if (ignitionOffAtMs == 0L) {
            ignitionOffAtMs = input.nowMs
            if (currentTripId.isEmpty()) {
                tripSeq++
                currentTripId = "t-${input.wallEpochSec}-$tripSeq"
            }
        }

        // 追踪主驾推门下车 -> 关门完整离车动作链
        if (driverDoorOpen) {
            driverDoorOpenedSinceOff = true
            driverDoorClosedAfterOpen = false
            exitDoorClosedAtMs = 0L
        } else if (driverDoorOpenedSinceOff && driverDoorClosed && !driverDoorClosedAfterOpen) {
            driverDoorClosedAfterOpen = true
            exitDoorClosedAtMs = input.nowMs
        }

        // 若此前已锁车，车主又解锁车门（如折返后备箱取物），重新打开未锁门 3 分钟保护计时
        if (lockedReported && input.centralLocked == false) {
            lockedReported = false
            unlockedTimeoutReported = false
            exitOpenCheckReported = false
            if (driverDoorClosed) {
                driverDoorOpenedSinceOff = true
                driverDoorClosedAfterOpen = true
                exitDoorClosedAtMs = input.nowMs
            }
        }

        // 采集避开升窗电机压降后的 12V 静态开路电压
        val sinceOffMs = input.nowMs - ignitionOffAtMs
        if (!input.windowMotorSettling && sinceOffMs >= batterySettleDelayMs) {
            val v = input.batteryVoltage?.takeIf { !it.isNaN() && it in 5f..30f }
            if (v != null) {
                settledBatteryVoltage = v
            }
        }

        // 优先级 1：中控上锁瞬发边沿（抢在 STR 休眠前 < 120ms 立即发出）
        if (input.centralLocked == true && !lockedReported) {
            lockedReported = true
            return Output(
                reportStage = SentinelStage.LOCKED,
                tripId = currentTripId,
                settledBatteryV = settledBatteryVoltage ?: input.batteryVoltage,
                nextTimerDelayMs = 0L,
            )
        }

        // 优先级 2：熄火静置满 2.8s 且车窗电机已停稳，上报静态电压与驻车快照
        if (!ignitionOffReported && !input.windowMotorSettling && sinceOffMs >= batterySettleDelayMs) {
            ignitionOffReported = true
            return Output(
                reportStage = SentinelStage.IGNITION_OFF,
                tripId = currentTripId,
                settledBatteryV = settledBatteryVoltage ?: input.batteryVoltage,
                nextTimerDelayMs = computeNextDelay(input.nowMs),
            )
        }

        // 优先级 3：离车关门满固定 3 分钟（180s）仍处于确认未上锁态 -> 实锤忘锁门强提醒
        if (!lockedReported &&
            !unlockedTimeoutReported &&
            driverDoorOpenedSinceOff &&
            driverDoorClosedAfterOpen &&
            input.centralLocked == false &&
            exitDoorClosedAtMs > 0L &&
            input.nowMs - exitDoorClosedAtMs >= unlockedReminderDelayMs
        ) {
            unlockedTimeoutReported = true
            return Output(
                reportStage = SentinelStage.UNLOCKED_TIMEOUT,
                tripId = currentTripId,
                settledBatteryV = settledBatteryVoltage ?: input.batteryVoltage,
                nextTimerDelayMs = 0L,
            )
        }

        // 优先级 4：熄火推门离车满 60s 尚未锁车，但存在未关窗或门盖虚掩 -> 提前提醒
        if (!lockedReported &&
            !exitOpenCheckReported &&
            driverDoorOpenedSinceOff &&
            sinceOffMs >= openAjarCheckDelayMs
        ) {
            val hasOpenWin = WindowOffAlert.openWindowLabels(
                input.windowsOpen, input.windowsAllClosed, input.sunroofOpen,
            ).isNotEmpty()
            val hasOpenDoorLid = ParkingAnomalyEvaluator.collectOpenDoorsAndLids(
                input.doorsClosed, input.hoodClosed, input.trunkClosed,
            ).isNotEmpty()
            exitOpenCheckReported = true
            if (hasOpenWin || hasOpenDoorLid) {
                return Output(
                    reportStage = SentinelStage.EXIT_OPEN_CHECK,
                    tripId = currentTripId,
                    settledBatteryV = settledBatteryVoltage ?: input.batteryVoltage,
                    nextTimerDelayMs = computeNextDelay(input.nowMs),
                )
            }
        }

        return Output(
            reportStage = null,
            tripId = currentTripId,
            settledBatteryV = settledBatteryVoltage,
            nextTimerDelayMs = computeNextDelay(input.nowMs),
        )
    }

    /** 收到系统熄屏 / STR 休眠广播时的终态补发判定。 */
    fun onScreenOffOrSuspend(nowMs: Long, wallEpochSec: Long, currentBatteryV: Float?): Output? {
        if (!armedByPoweredSession || ignitionOffAtMs == 0L || lockedReported) return null
        val trip = currentTripId.ifEmpty { "t-$wallEpochSec-${++tripSeq}" }
        return Output(
            reportStage = SentinelStage.SCREEN_OFF_FINAL,
            tripId = trip,
            settledBatteryV = settledBatteryVoltage ?: currentBatteryV,
            nextTimerDelayMs = 0L,
        )
    }

    private fun computeNextDelay(nowMs: Long): Long {
        if (!armedByPoweredSession || ignitionOffAtMs == 0L || lockedReported) return 0L
        val candidates = ArrayList<Long>(3)
        if (!ignitionOffReported) {
            val rem = (ignitionOffAtMs + batterySettleDelayMs - nowMs).coerceAtLeast(500L)
            candidates.add(rem)
        }
        if (!exitOpenCheckReported && driverDoorOpenedSinceOff) {
            val rem = (ignitionOffAtMs + openAjarCheckDelayMs - nowMs).coerceAtLeast(500L)
            candidates.add(rem)
        }
        if (!unlockedTimeoutReported && driverDoorOpenedSinceOff && driverDoorClosedAfterOpen && exitDoorClosedAtMs > 0L) {
            val rem = (exitDoorClosedAtMs + unlockedReminderDelayMs - nowMs).coerceAtLeast(500L)
            candidates.add(rem)
        }
        return candidates.minOrNull() ?: 0L
    }

    private fun isOffOrConvenience(ignitionState: Int?): Boolean =
        ignitionState == AdaptapiSensors.IGNITION_CONVENIENCE ||
            ignitionState == AdaptapiSensors.IGNITION_INACTIVE ||
            ignitionState == AdaptapiSensors.IGNITION_ABANDON
}
