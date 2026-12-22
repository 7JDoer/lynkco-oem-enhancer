package com.cardesk.launcher.core

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationManager
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * 离线日出 / 日落时刻计算器（NOAA 太阳赤纬与时差方程，纯 Kotlin，零网络阻塞）。
 *
 * 经纬度获取优先级（全离线、不弹授权框）：
 * 1. [Prefs.weatherFixLat] / [Prefs.weatherFixLon]（天气/定位已缓存的真实车辆经纬度）；
 * 2. 系统 `LocationManager.getLastKnownLocation`（`gps` / `network` / `passive` 最近有效点，并回写缓存）；
 * 3. 兜底坐标：东经 120.1551°、北纬 30.2741°（杭州，东八区标准参考点）。
 */
object SolarTimes {

    /** 兜底默认坐标：杭州（北纬 30.2741°，东经 120.1551°）。 */
    const val FALLBACK_LAT = 30.2741
    const val FALLBACK_LON = 120.1551

    /** 官方日出/日落天顶角（含大气折射 34' 与太阳视半径 16'）。 */
    private const val OFFICIAL_ZENITH_DEG = 90.833

    data class SunWindow(
        val sunriseMin: Int,
        val sunsetMin: Int,
        val lat: Double,
        val lon: Double,
        val sourceLabel: String,
    ) {
        fun formattedRange(): String =
            "${DayNight.formatMinute(sunriseMin)} - ${DayNight.formatMinute(sunsetMin)}"
    }

    /**
     * 按日期、经纬度与时区偏移（小时）计算当日日出与日落分钟数（0..1439）。
     * 误差在 ±1 分钟内，极昼/极夜自动钳位不抛异常。
     */
    fun computeMinutes(
        dayOfYear: Int,
        daysInYear: Int,
        latDeg: Double,
        lonDeg: Double,
        tzOffsetHours: Double,
    ): Pair<Int, Int> {
        val totalDays = if (daysInYear == 366) 366.0 else 365.0
        val gamma = 2.0 * PI / totalDays * (dayOfYear.coerceIn(1, 366) - 1)
        val eqTimeMin = 229.18 * (
            0.000075 +
                0.001868 * cos(gamma) -
                0.032077 * sin(gamma) -
                0.014615 * cos(2.0 * gamma) -
                0.040849 * sin(2.0 * gamma)
            )
        val declRad = 0.006918 -
            0.399912 * cos(gamma) +
            0.070257 * sin(gamma) -
            0.006758 * cos(2.0 * gamma) +
            0.000907 * sin(2.0 * gamma) -
            0.002697 * cos(3.0 * gamma) +
            0.00148 * sin(3.0 * gamma)

        val latRad = Math.toRadians(latDeg.coerceIn(-89.0, 89.0))
        val zenithRad = Math.toRadians(OFFICIAL_ZENITH_DEG)
        val denom = cos(latRad) * cos(declRad)
        val rawCosHa = if (denom == 0.0) 0.0 else (cos(zenithRad) / denom) - tan(latRad) * tan(declRad)
        val cosHa = rawCosHa.coerceIn(-1.0, 1.0)
        val haDeg = Math.toDegrees(acos(cosHa))

        val solarNoonMin = 720.0 - 4.0 * lonDeg - eqTimeMin + tzOffsetHours * 60.0
        val sunrise = DayNight.clampMinute((solarNoonMin - 4.0 * haDeg).roundToInt())
        val sunset = DayNight.clampMinute((solarNoonMin + 4.0 * haDeg).roundToInt())
        return sunrise to sunset
    }

    /**
     * 计算当前日历日的日出日落窗口。
     */
    fun todayWindow(
        context: Context?,
        prefs: Prefs?,
        cal: Calendar = Calendar.getInstance(),
    ): SunWindow {
        val (lat, lon, sourceLabel) = resolveCoordinates(context, prefs)
        val tzHours = cal.timeZone.getOffset(cal.timeInMillis) / 3_600_000.0
        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val daysInYear = cal.getActualMaximum(Calendar.DAY_OF_YEAR)
        val (sunrise, sunset) = computeMinutes(dayOfYear, daysInYear, lat, lon, tzHours)
        return SunWindow(
            sunriseMin = sunrise,
            sunsetMin = sunset,
            lat = lat,
            lon = lon,
            sourceLabel = sourceLabel,
        )
    }

    private fun isValidCoord(lat: Double, lon: Double): Boolean {
        if (!lat.isFinite() || !lon.isFinite()) return false
        if (lat == 0.0 && lon == 0.0) return false
        return lat in -89.0..89.0 && lon in -180.0..180.0
    }

    @SuppressLint("MissingPermission")
    private fun resolveCoordinates(context: Context?, prefs: Prefs?): Triple<Double, Double, String> {
        if (prefs != null) {
            val lat = prefs.weatherFixLat.toDouble()
            val lon = prefs.weatherFixLon.toDouble()
            if (isValidCoord(lat, lon)) {
                val city = prefs.weatherCity.ifBlank { "当前定位" }
                return Triple(lat, lon, city)
            }
        }
        if (context != null) {
            val loc = readLastKnownLocation(context)
            if (loc != null && isValidCoord(loc.latitude, loc.longitude)) {
                if (prefs != null) {
                    runCatching {
                        prefs.weatherFixLat = loc.latitude.toFloat()
                        prefs.weatherFixLon = loc.longitude.toFloat()
                    }
                }
                return Triple(loc.latitude, loc.longitude, "车机定位")
            }
        }
        return Triple(FALLBACK_LAT, FALLBACK_LON, "默认参考·杭州")
    }

    @SuppressLint("MissingPermission")
    private fun readLastKnownLocation(context: Context): Location? {
        return runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER,
            )
            var best: Location? = null
            for (p in providers) {
                val cand = runCatching { lm.getLastKnownLocation(p) }.getOrNull() ?: continue
                if (!isValidCoord(cand.latitude, cand.longitude)) continue
                if (best == null || cand.time > best.time) {
                    best = cand
                }
            }
            best
        }.getOrNull()
    }
}
