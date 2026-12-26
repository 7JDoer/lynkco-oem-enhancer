package com.cardesk.launcher.core.cloud

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.location.Location
import android.location.LocationManager
import com.cardesk.launcher.core.AmapCitySource
import com.cardesk.launcher.core.JsonLite
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.EcarxSignals
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 驻车定位快照（统一提供国内地图零偏移 `GCJ-02` 火星坐标与原始/反解 `WGS-84` 双坐标）。
 */
data class ParkingLocationSnapshot(
    val gcjLat: Double,
    val gcjLon: Double,
    val wgsLat: Double,
    val wgsLon: Double,
    val headingDeg: Int,
    val area: String,
    val source: String,
    val fixTimestampMs: Long,
)

/**
 * 纯 Kotlin `WGS-84 <-> GCJ-02` 坐标转换器（零 Android 依赖，支持纯 JVM 单测）。
 *
 * 高德 iOS（`dev=0`）与 Apple Maps 中国大陆底图均使用 `GCJ-02`，而系统 `LocationManager` / VHAL 卫星定位输出为 `WGS-84`；
 * 显式统一到 `GCJ-02` 可彻底消除 300~600 米步行寻车偏移。
 */
object Gcj02Converter {

    private const val PI = 3.1415926535897932384626
    private const val AXIS = 6378245.0
    private const val EE = 0.00669342162296594323

    fun isValidCoord(lat: Double, lon: Double): Boolean {
        if (lat.isNaN() || lon.isNaN() || lat.isInfinite() || lon.isInfinite()) return false
        if (lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) return false
        if (abs(lat) < 1e-4 && abs(lon) < 1e-4) return false
        return true
    }

    fun isOutOfChina(lat: Double, lon: Double): Boolean =
        lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271

    fun wgs84ToGcj02(wgsLat: Double, wgsLon: Double): Pair<Double, Double> {
        if (!isValidCoord(wgsLat, wgsLon) || isOutOfChina(wgsLat, wgsLon)) {
            return wgsLat to wgsLon
        }
        val (dLat, dLon) = delta(wgsLat, wgsLon)
        return (wgsLat + dLat) to (wgsLon + dLon)
    }

    fun gcj02ToWgs84Approx(gcjLat: Double, gcjLon: Double): Pair<Double, Double> {
        if (!isValidCoord(gcjLat, gcjLon) || isOutOfChina(gcjLat, gcjLon)) {
            return gcjLat to gcjLon
        }
        val (dLat, dLon) = delta(gcjLat, gcjLon)
        return (gcjLat - dLat) to (gcjLon - dLon)
    }

    /**
     * 将车载总线整型经纬度（`1e-7` 或 `1e-6` 度标度）还原为浮点度数；无效或 `(0,0)` 返回 `null`。
     */
    fun decodeBusIntCoord(rawLat: Int?, rawLon: Int?): Pair<Double, Double>? {
        val rLat = rawLat ?: return null
        val rLon = rawLon ?: return null
        if (rLat == 0 && rLon == 0) return null
        val absLon = abs(rLon.toLong())
        val scale = when {
            absLon > 180_000_000L -> 1e7
            absLon >= 1_000_000L -> 1e6
            absLon >= 100_000L -> 1e5
            else -> return null
        }
        val lat = rLat / scale
        val lon = rLon / scale
        return if (isValidCoord(lat, lon)) lat to lon else null
    }

    private fun delta(lat: Double, lon: Double): Pair<Double, Double> {
        var dLat = transformLat(lon - 105.0, lat - 35.0)
        var dLon = transformLon(lon - 105.0, lat - 35.0)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1.0 - EE * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((AXIS * (1.0 - EE)) / (magic * sqrtMagic) * PI)
        dLon = (dLon * 180.0) / (AXIS / sqrtMagic * cos(radLat) * PI)
        return dLat to dLon
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320.0 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLon(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}

/**
 * E03 驻车三级定位解析器：
 * 1. **L1 原厂高德 `pos_cache.db`（首选 · 原生 `GCJ-02`）**：含驶入地下车库坡道前的最后精准坐标与车头航向角；
 * 2. **L2 系统 `LocationManager` 缓存定位（`WGS-84` -> `GCJ-02`）**：零阻塞读取 `gps` / `passive` / `network`；
 * 3. **L3 车身总线卫星坐标 `PosnFromSatlt`（`0x214073BC/BD`，`WGS-84` -> `GCJ-02`）**；
 * 4. 内存滚动保底：行车与挂 `P` 挡期间缓存最近有效定位，确保熄火锁车 `< 120ms` 瞬发阶段无需等待磁盘或 GNSS。
 */
object ParkingLocationResolver {

    @Volatile
    private var cachedFix: ParkingLocationSnapshot? = null

    @Volatile
    private var lastProbeElapsedMs: Long = 0L

    private const val MIN_PROBE_INTERVAL_MS = 10_000L

    fun resolve(context: Context, forceRefresh: Boolean = false): ParkingLocationSnapshot? {
        val nowElapsed = android.os.SystemClock.elapsedRealtime()
        if (!forceRefresh && cachedFix != null && nowElapsed - lastProbeElapsedMs < MIN_PROBE_INTERVAL_MS) {
            return cachedFix
        }
        lastProbeElapsedMs = nowElapsed
        val areaLabel = resolveAreaSummary(context)
        val fresh = readFromAmapDb(context, areaLabel)
            ?: readFromLocationManager(context, areaLabel)
            ?: readFromBusSatellite(areaLabel)
        if (fresh != null) {
            cachedFix = fresh
            return fresh
        }
        return cachedFix?.let { old ->
            if (areaLabel.isNotEmpty() && old.area.isEmpty()) old.copy(area = areaLabel) else old
        }
    }

    fun latestCached(): ParkingLocationSnapshot? = cachedFix

    fun clearCache() {
        cachedFix = null
        lastProbeElapsedMs = 0L
    }

    private fun resolveAreaSummary(context: Context): String {
        val city = AmapCitySource.broadcastCity
            ?.takeIf { it.isNotBlank() }
            ?: AmapCitySource.readCityFromFile(context)
            ?: AmapCitySource.persistedCity(context)
            ?: ""
        val district = AmapCitySource.broadcastDistrict
            ?.takeIf { it.isNotBlank() }
            ?: AmapCitySource.readDistrictFromFile(context)
            ?: AmapCitySource.persistedDistrict(context)
            ?: ""
        return when {
            city.isNotBlank() && district.isNotBlank() && city != district -> "$city · $district"
            city.isNotBlank() -> city
            district.isNotBlank() -> district
            else -> ""
        }
    }

    private fun readFromAmapDb(context: Context, areaLabel: String): ParkingLocationSnapshot? {
        val pkg = AmapCitySource.findAmapPackage(context) ?: return null
        val path = "/data/data/$pkg/files/${AmapCitySource.FILE_POS_CACHE_DB}"
        val dbFile = File(path)
        if (!dbFile.exists() || !dbFile.canRead()) return null
        val fileMtime = runCatching { dbFile.lastModified() }.getOrDefault(0L)
        var db: SQLiteDatabase? = null
        return try {
            db = SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY)
            val raw = db.rawQuery("SELECT DATA FROM ${AmapCitySource.TABLE_POS} LIMIT 1", null).use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
            val json = raw?.trim().orEmpty()
            if (json.isEmpty()) return null
            val obj = JsonLite.parseObject(json) ?: return null
            val gcjLat = JsonLite.double(obj, "lat", Double.NaN)
            val gcjLon = JsonLite.double(obj, "lon", Double.NaN)
            if (!Gcj02Converter.isValidCoord(gcjLat, gcjLon)) return null
            val course = JsonLite.double(obj, "course", -1.0).toInt().let { if (it in 0..360) it else -1 }
            val (wgsLat, wgsLon) = Gcj02Converter.gcj02ToWgs84Approx(gcjLat, gcjLon)
            ParkingLocationSnapshot(
                gcjLat = gcjLat,
                gcjLon = gcjLon,
                wgsLat = wgsLat,
                wgsLon = wgsLon,
                headingDeg = course,
                area = areaLabel,
                source = "amap_cache",
                fixTimestampMs = if (fileMtime > 0L) fileMtime else System.currentTimeMillis(),
            )
        } catch (t: Throwable) {
            Logx.d(LogTags.SYS, "读取高德驻车定位缓存异常", "err" to t.message)
            null
        } finally {
            runCatching { db?.close() }
        }
    }

    private fun readFromLocationManager(context: Context, areaLabel: String): ParkingLocationSnapshot? = runCatching {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return@runCatching null
        var best: Location? = null
        for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (!Gcj02Converter.isValidCoord(loc.latitude, loc.longitude)) continue
            val currentBest = best
            if (currentBest == null || loc.time > currentBest.time) {
                best = loc
            }
        }
        val hit = best ?: return@runCatching null
        val (gcjLat, gcjLon) = Gcj02Converter.wgs84ToGcj02(hit.latitude, hit.longitude)
        val bearing = if (hit.hasBearing()) hit.bearing.toInt().coerceIn(0, 360) else -1
        ParkingLocationSnapshot(
            gcjLat = gcjLat,
            gcjLon = gcjLon,
            wgsLat = hit.latitude,
            wgsLon = hit.longitude,
            headingDeg = bearing,
            area = areaLabel,
            source = "gnss_system",
            fixTimestampMs = if (hit.time > 0L) hit.time else System.currentTimeMillis(),
        )
    }.getOrNull()

    private fun readFromBusSatellite(areaLabel: String): ParkingLocationSnapshot? {
        val (wgsLat, wgsLon) = EcarxSignals.satellitePositionWgs84() ?: return null
        val (gcjLat, gcjLon) = Gcj02Converter.wgs84ToGcj02(wgsLat, wgsLon)
        return ParkingLocationSnapshot(
            gcjLat = gcjLat,
            gcjLon = gcjLon,
            wgsLat = wgsLat,
            wgsLon = wgsLon,
            headingDeg = -1,
            area = areaLabel,
            source = "vhal_satlt",
            fixTimestampMs = System.currentTimeMillis(),
        )
    }
}
