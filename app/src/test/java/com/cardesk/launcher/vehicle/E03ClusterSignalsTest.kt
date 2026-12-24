package com.cardesk.launcher.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class E03ClusterSignalsTest {

    @Test
    fun `normalizeAmbTIndcd decodes CMA 0_1C offset minus 100 and filters invalid sentinels`() {
        // 实车仪表 7°C -> Volvo SPA/CMA AUTOSAR 11/12-bit (0.1, offset -100): raw = 1070, qf = 3 (AccurData)
        assertEquals(7.0f, CarSignalMath.normalizeAmbTIndcd(1070, qf = 3, unit = 0) ?: Float.NaN, 0.05f)
        assertEquals(-5.5f, CarSignalMath.normalizeAmbTIndcd(945, qf = 3, unit = 0) ?: Float.NaN, 0.05f)
        // 10-bit (0.1, offset -40): raw = 470 -> 7.0°C
        assertEquals(7.0f, CarSignalMath.normalizeAmbTIndcd(470, qf = 3, unit = 0) ?: Float.NaN, 0.05f)
        // 8-bit (0.5, offset -40): raw = 94 -> 7.0°C
        assertEquals(7.0f, CarSignalMath.normalizeAmbTIndcd(94, qf = 3, unit = 0) ?: Float.NaN, 0.05f)
        // Fahrenheit (unit = 1): 44.6°F -> 7.0°C (raw = 1446 under offset -100)
        assertEquals(7.0f, CarSignalMath.normalizeAmbTIndcd(1446, qf = 3, unit = 1) ?: Float.NaN, 0.1f)

        // 未就绪质量位或满量程哨兵值应返回 null
        assertNull(CarSignalMath.normalizeAmbTIndcd(0, qf = 0, unit = 0))
        assertNull(CarSignalMath.normalizeAmbTIndcd(1070, qf = 1, unit = 0))
        assertNull(CarSignalMath.normalizeAmbTIndcd(2047, qf = 3, unit = 0))
        assertNull(CarSignalMath.normalizeAmbTIndcd(4095, qf = 3, unit = 0))
    }

    @Test
    fun `reconstructE03ClusterTripFuel reproduces 8_4 L per 100km on real 27_8km drive`() {
        // 2026-12-22 18:08 实车全程数据：tripKm = 27.8, duration = 3638s, 仪表盘表显 ø 8.4 l/100km
        val stats100 = FloatArray(20).apply {
            this[0] = 10.348f
            this[1] = 8.768f
            this[2] = 5.872f
            this[3] = 6.900f
            this[4] = 6.168f
        }
        val stats10 = floatArrayOf(
            5.52f, 9.28f, 6.28f, 11.48f, 4.36f,
            2.68f, 5.48f, 7.16f, 5.44f, 2.68f,
            8.72f, 3.00f, 1.16f, 9.52f, 15.84f,
            13.12f, 11.56f, 10.36f, 9.68f, 7.76f,
        )
        val res = CarSignalMath.reconstructE03ClusterTripFuel(
            tripKm = 27.8,
            tripDurationSec = 3638,
            stats10Buckets = stats10,
            stats10Count = 55,
            stats100Buckets = stats100,
            stats100Count = 5,
            fallbackTripAvgL100 = 7.554,
        )
        assertNotNull(res)
        res!!
        assertEquals(27.5, res.bucketedKm, 0.01)
        assertEquals(2.1652, res.bucketedLiters, 0.005)
        // 四舍五入到表显 1 位小数应与仪表盘 ø 8.4 l/100km 完全一致
        assertEquals(8.4, Math.round(res.avgL100 * 10.0) / 10.0, 0.01)
    }

    @Test
    fun `reconstructE03ClusterTripFuel adds zero idle bias on highway cruise and ignores empty buckets`() {
        // 1. 高速畅通巡航：30 km 用时 22.5 分钟 (80 km/h) -> idleHours = 0, 纯桶均值 6.2 L/100km
        val highway100 = FloatArray(20).apply {
            for (i in 0 until 6) this[i] = 6.2f
        }
        val hw = CarSignalMath.reconstructE03ClusterTripFuel(
            tripKm = 30.0,
            tripDurationSec = 1350,
            stats10Buckets = null,
            stats10Count = 60,
            stats100Buckets = highway100,
            stats100Count = 6,
            fallbackTripAvgL100 = 6.2,
        )
        assertNotNull(hw)
        assertEquals(0.0, hw!!.idleLiters, 1e-6)
        assertEquals(6.2, hw.avgL100, 0.05)

        // 2. 短途 < 10km（仅完成 4 个 0.5km 桶 = 2.0km，其余 16 桶为 0.0）：不得被 0 桶拉低
        val short10 = FloatArray(20).apply {
            this[0] = 11.0f
            this[1] = 10.0f
            this[2] = 9.0f
            this[3] = 10.0f
        }
        val shortRes = CarSignalMath.reconstructE03ClusterTripFuel(
            tripKm = 2.0,
            tripDurationSec = 180, // 40 km/h 畅通，无怠速附加
            stats10Buckets = short10,
            stats10Count = 4,
            stats100Buckets = FloatArray(20),
            stats100Count = 0,
            fallbackTripAvgL100 = 2.0,
        )
        assertNotNull(shortRes)
        assertEquals(10.0, shortRes!!.avgL100, 0.05)
    }

    @Test
    fun `reconstructE03ClusterTripFuel reproduces 8_0 L per 100km on 28_1km 62_8min evening commute`() {
        // 2026-12-23 20:11 实车全程数据：tripKm = 28.1, duration = 62.8 min (3768s), ITripData 行驶燃油 = 1.91 L, 仪表盘表显 ø 8.0 l/100km
        // 28.0km 已入桶行驶燃油 ≈ 2.08 L (7.43 L/100km)，叠加 62.8 分钟低均速驻车怠速补偿后应精确对齐 8.0 L/100km
        val stats100 = FloatArray(20).apply {
            this[0] = 8.90f
            this[1] = 7.80f
            this[2] = 6.60f
            this[3] = 6.90f
            this[4] = 7.10f
        }
        val stats10 = FloatArray(20).apply {
            for (i in 0 until 14) this[i] = 7.0f
            // 尾部 6 个余数桶 (25.0 -> 28.0 km)
            this[14] = 7.20f
            this[15] = 7.40f
            this[16] = 7.30f
            this[17] = 7.10f
            this[18] = 7.20f
            this[19] = 7.20f
        }
        val res = CarSignalMath.reconstructE03ClusterTripFuel(
            tripKm = 28.1,
            tripDurationSec = 3768,
            stats10Buckets = stats10,
            stats10Count = 56,
            stats100Buckets = stats100,
            stats100Count = 5,
            fallbackTripAvgL100 = 7.15,
        )
        assertNotNull(res)
        assertEquals(8.0, Math.round(res!!.avgL100 * 10.0) / 10.0, 0.01)
    }
}
