package com.cardesk.launcher.core.cloud

import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import com.cardesk.launcher.vehicle.EcarxSignals
import com.cardesk.launcher.vehicle.VehicleInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Neon `v2.3.4 (4453)` 待办第 8 项「熄火离车云端驻车哨兵」纯 JVM 单元测试：
 * 1. 四阶边沿状态机（`PARKED_P` 预存 -> 避开升窗电机压降 `IGNITION_OFF` -> 固定 `180s` 忘锁门检测 vs 正常锁车零误报 -> 解锁取物重武装）；
 * 2. 五类异常告警评估器（未关窗含天窗、门盖未关严、离车 3 分钟未锁门、`< 11.8V` 亏电、低胎压与同轴 `>= 25 kPa` 慢撒气，严格 `null != 异常`）；
 * 3. `LockSt2` 字节码枚举映射与 `WGS-84 <-> GCJ-02` 零偏移坐标转换；
 * 4. 纯 Kotlin `QrCodeMatrix` 编码、`HMAC-SHA256` 请求签名与快照 JSON 契约。
 */
class ParkingSentinelTest {

    private fun baseInput(
        nowMs: Long,
        ignitionState: Int? = AdaptapiSensors.IGNITION_DRIVING,
        gear: String = "D",
        speedKmh: Int = 40,
        centralLocked: Boolean? = false,
        doorsClosed: List<Boolean?>? = listOf(true, true, true, true),
        hoodClosed: Boolean? = true,
        trunkClosed: Boolean? = true,
        windowsOpen: BooleanArray? = booleanArrayOf(false, false, false, false),
        windowsAllClosed: Boolean? = true,
        sunroofOpen: Boolean? = false,
        batteryVoltage: Float? = 14.1f,
        tiresKpa: FloatArray? = floatArrayOf(240f, 240f, 238f, 238f),
        windowMotorSettling: Boolean = false,
    ): ParkingSentinelStateMachine.Input = ParkingSentinelStateMachine.Input(
        nowMs = nowMs,
        wallEpochSec = 1_798_244_000L + nowMs / 1_000L,
        ignitionState = ignitionState,
        gear = gear,
        speedKmh = speedKmh,
        centralLocked = centralLocked,
        doorsClosed = doorsClosed,
        hoodClosed = hoodClosed,
        trunkClosed = trunkClosed,
        windowsOpen = windowsOpen,
        windowsAllClosed = windowsAllClosed,
        sunroofOpen = sunroofOpen,
        batteryVoltage = batteryVoltage,
        batteryEnergyLevel = BatteryVoltageProbe.ENERGY_LEVEL_HIGH,
        tiresKpa = tiresKpa,
        windowMotorSettling = windowMotorSettling,
    )

    @Test
    fun stateMachine_handlesFourStagesMotorSagFilterAndFixedThreeMinuteUnlockedAlert() {
        val sm = ParkingSentinelStateMachine()
        assertEquals(180_000L, sm.unlockedReminderDelayMs)

        // 0) 清晨未点火前拉门上车 -> 未经上电武装，绝不误报
        assertNull(
            sm.onStep(
                baseInput(
                    nowMs = 1_000L,
                    ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                    gear = "P",
                    speedKmh = 0,
                    doorsClosed = listOf(false, true, true, true),
                ),
            ).reportStage,
        )

        // 1) 点火行驶后挂入 P 挡 -> 立即上报 PARKED_P 预存坐标与油量胎压
        assertNull(sm.onStep(baseInput(nowMs = 5_000L, ignitionState = AdaptapiSensors.IGNITION_DRIVING, gear = "D", speedKmh = 48)).reportStage)
        val pOut = sm.onStep(baseInput(nowMs = 20_000L, ignitionState = AdaptapiSensors.IGNITION_DRIVING, gear = "P", speedKmh = 0))
        assertEquals(SentinelStage.PARKED_P, pOut.reportStage)

        // 2) 按熄火键，同时触发一键升窗（电机大电流将电压瞬时拉低至 11.6V）-> 避让期内不采样低电压、不抢报
        val sagOut = sm.onStep(
            baseInput(
                nowMs = 22_000L,
                ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                gear = "P",
                speedKmh = 0,
                batteryVoltage = 11.6f,
                windowMotorSettling = true,
            ),
        )
        assertNull(sagOut.reportStage)
        assertTrue(sagOut.nextTimerDelayMs > 0L)

        // 电机停稳且静置 > 2.8s 后电压回弹至真实静态 12.5V -> 上报 IGNITION_OFF 且电压为健康 12.5V
        val offOut = sm.onStep(
            baseInput(
                nowMs = 26_000L,
                ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                gear = "P",
                speedKmh = 0,
                batteryVoltage = 12.5f,
                windowMotorSettling = false,
            ),
        )
        assertEquals(SentinelStage.IGNITION_OFF, offOut.reportStage)
        assertEquals(12.5f, offOut.settledBatteryV ?: 0f, 0.01f)

        // 3) 主驾推门下车 (t=28s) 并关门 (t=30s)，但忘了锁车 (centralLocked = false)
        assertNull(
            sm.onStep(
                baseInput(
                    nowMs = 28_000L,
                    ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                    gear = "P",
                    speedKmh = 0,
                    doorsClosed = listOf(false, true, true, true),
                    batteryVoltage = 12.5f,
                ),
            ).reportStage,
        )
        val closeDoorOut = sm.onStep(
            baseInput(
                nowMs = 30_000L,
                ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                gear = "P",
                speedKmh = 0,
                doorsClosed = listOf(true, true, true, true),
                centralLocked = false,
                batteryVoltage = 12.5f,
            ),
        )
        assertNull(closeDoorOut.reportStage)

        // 关门后 2 分钟（t=150s < 30s + 180s）在后备箱旁整理物品 -> 不提前误报未锁门
        assertNull(
            sm.onStep(
                baseInput(
                    nowMs = 150_000L,
                    ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                    gear = "P",
                    speedKmh = 0,
                    centralLocked = false,
                    batteryVoltage = 12.5f,
                ),
            ).reportStage,
        )

        // 关门满固定 3 分钟（t=210s == 30s + 180s）仍未上锁 -> 触发 UNLOCKED_TIMEOUT
        val unlockTimeoutOut = sm.onStep(
            baseInput(
                nowMs = 210_000L,
                ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                gear = "P",
                speedKmh = 0,
                centralLocked = false,
                batteryVoltage = 12.5f,
            ),
        )
        assertEquals(SentinelStage.UNLOCKED_TIMEOUT, unlockTimeoutOut.reportStage)

        // 车主收到手机强提醒后遥控锁车 (centralLocked = true) -> 立即上报 LOCKED 终态消警
        val lockRecoveryOut = sm.onStep(
            baseInput(
                nowMs = 225_000L,
                ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
                gear = "P",
                speedKmh = 0,
                centralLocked = true,
                batteryVoltage = 12.5f,
            ),
        )
        assertEquals(SentinelStage.LOCKED, lockRecoveryOut.reportStage)
        assertEquals(0L, lockRecoveryOut.nextTimerDelayMs)
    }

    @Test
    fun anomalyEvaluator_detectsWindowsDoorsUnlockedLowBatteryAndAxleSlowPunctureWithoutNullFalsePositives() {
        // 1) 信号为 null / NaN 时严格遵守「读不到绝不误报」
        val nullSafe = ParkingAnomalyEvaluator.evaluate(
            stage = SentinelStage.LOCKED,
            centralLocked = null,
            doorsClosed = null,
            hoodClosed = null,
            trunkClosed = null,
            windowsOpen = null,
            windowsAllClosed = null,
            sunroofOpen = null,
            staticBatteryV = null,
            batteryEnergyLevel = null,
            tiresKpa = floatArrayOf(Float.NaN, Float.NaN, Float.NaN, Float.NaN),
        )
        assertTrue(nullSafe.isEmpty())

        // 2) 锁车后右前窗与天窗未关 + 后备箱未关严 + 11.65V 亏电 + 右后轮慢撒气（同轴压差 30 kPa >= 25 kPa）
        val anomalies = ParkingAnomalyEvaluator.evaluate(
            stage = SentinelStage.UNLOCKED_TIMEOUT,
            centralLocked = false,
            doorsClosed = listOf(true, true, true, true),
            hoodClosed = true,
            trunkClosed = false,
            windowsOpen = booleanArrayOf(false, true, false, false),
            windowsAllClosed = false,
            sunroofOpen = true,
            staticBatteryV = 11.65f,
            batteryEnergyLevel = BatteryVoltageProbe.ENERGY_LEVEL_LOW,
            tiresKpa = floatArrayOf(240f, 240f, 242f, 212f),
        )
        val codes = anomalies.map { it.code }.toSet()
        assertTrue(ParkingAnomalyEvaluator.CODE_WINDOW_OPEN in codes)
        assertTrue(ParkingAnomalyEvaluator.CODE_DOOR_OR_LID_OPEN in codes)
        assertTrue(ParkingAnomalyEvaluator.CODE_UNLOCKED_3MIN in codes)
        assertTrue(ParkingAnomalyEvaluator.CODE_BATTERY_LOW in codes)
        assertTrue(ParkingAnomalyEvaluator.CODE_TIRE_ABNORMAL in codes)
    }

    @Test
    fun lockSt2AndGcj02Converter_accuratelyMapE03SignalsAndCoordinates() {
        // E03 ecarx.car.hardware.annotation.LockSt2 字节码真值：0=Undefd, 1=Opend, 2=Clsd, 3=Lockd, 4=Safe
        assertNull(EcarxSignals.decodeLockSt2(0))
        assertNull(EcarxSignals.decodeLockSt2(null))
        assertEquals(false, EcarxSignals.decodeLockSt2(1))
        assertEquals(false, EcarxSignals.decodeLockSt2(2))
        assertEquals(true, EcarxSignals.decodeLockSt2(3))
        assertEquals(true, EcarxSignals.decodeLockSt2(4))

        // 杭州西湖 WGS-84 -> GCJ-02 偏移核验（约数百米）及近似逆变换精度 (< 2m)
        val wgsLat = 30.259244
        val wgsLon = 120.130203
        val (gcjLat, gcjLon) = Gcj02Converter.wgs84ToGcj02(wgsLat, wgsLon)
        assertTrue(abs(gcjLat - wgsLat) > 0.001)
        assertTrue(abs(gcjLon - wgsLon) > 0.002)
        val (backLat, backLon) = Gcj02Converter.gcj02ToWgs84Approx(gcjLat, gcjLon)
        assertEquals(wgsLat, backLat, 0.00003)
        assertEquals(wgsLon, backLon, 0.00003)

        // (0, 0) 空定位严格拦截
        assertFalse(Gcj02Converter.isValidCoord(0.0, 0.0))
        assertNull(Gcj02Converter.decodeBusIntCoord(0, 0))
        assertNotNull(Gcj02Converter.decodeBusIntCoord(302_592_440, 1_201_302_030))
    }

    @Test
    fun qrCodeMatrixAndCloudPayload_encodeValidPairingQrAndSignedJson() {
        val url = "https://ota.jdoer.com/car/#v=e03k9m4p2x7q&r=0123456789abcdef01234567&c=fedcba9876543210fedcba98"
        val matrix = QrCodeMatrix.encode(url)
        assertNotNull(matrix)
        val m = matrix ?: return
        // 95 字节命中 QR Version 5-L (37x37)
        assertEquals(37, m.size)
        // 三个角 Finder Pattern 中心 (3,3), (3, size-4), (size-4, 3) 必须为深色模块
        assertTrue(m.get(3, 3))
        assertTrue(m.get(3, m.size - 4))
        assertTrue(m.get(m.size - 4, 3))
        // Dark Module (size-8, 8) 恒为深色
        assertTrue(m.get(m.size - 8, 8))

        // 输出测试矩阵供构建期 Apple CoreImage Vision 二维码解码器交叉校验（若设定了导出路径）
        val dumpPath = System.getProperty("neon.qr.dump.path")
        if (!dumpPath.isNullOrBlank()) {
            val rows = (0 until m.size).joinToString("\n") { r ->
                (0 until m.size).joinToString("") { c -> if (m.get(r, c)) "1" else "0" }
            }
            File(dumpPath).writeText("$url\n$rows", Charsets.UTF_8)
        }

        // 验证快照 JSON 与 HMAC-SHA256 签名输出稳定合法
        val info = VehicleInfo(
            rangeKm = 418,
            odometerKm = 28_450,
            fuelPercent = 62,
            fuelLiters = 34.2f,
            batteryVoltage = 12.52f,
            centralLocked = true,
            doorsAllClosed = true,
            windowsAllClosed = true,
            sunroofOpen = false,
            tires = floatArrayOf(240f, 240f, 236f, 238f),
        )
        val loc = ParkingLocationSnapshot(
            gcjLat = 30.312458,
            gcjLon = 120.142891,
            wgsLat = 30.314700,
            wgsLon = 120.138300,
            headingDeg = 180,
            area = "杭州市 · 拱墅区",
            source = "amap_cache",
            fixTimestampMs = 1_798_244_000_000L,
        )
        val json = NeonCloudClient.encodeSnapshotJson(
            vid = "e03k9m4p2x7q",
            stage = SentinelStage.LOCKED,
            tripId = "t-1798244000-1",
            capturedAtSec = 1_798_244_015L,
            info = info,
            settledBatteryV = 12.52f,
            location = loc,
            replayed = false,
        )
        assertTrue(json.contains("\"stage\":\"LOCKED\""))
        assertTrue(json.contains("\"locked\":true"))
        assertTrue(json.contains("\"gcjLat\":30.312458"))
        assertFalse(json.contains("parkingNote"))

        val sig = NeonCloudClient.computeSignatureHex(
            writeSecret = "0123456789abcdef0123456789abcdef0123456789abcdef",
            vid = "e03k9m4p2x7q",
            timestampSec = 1_798_244_015L,
            method = "POST",
            path = "/api/v1/sentinel/snapshot",
            body = json,
        )
        assertEquals(64, sig.length)
    }
}
