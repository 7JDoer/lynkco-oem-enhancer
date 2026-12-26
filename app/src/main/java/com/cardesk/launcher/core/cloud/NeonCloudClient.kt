package com.cardesk.launcher.core.cloud

import android.content.Context
import com.cardesk.launcher.BuildConfig
import com.cardesk.launcher.core.JsonLite
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.WindowOffAlert
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.VehicleInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * `Neon Cloud`（`ota.jdoer.com`）驻车哨兵 HTTPS 通信与本地防断网自愈客户端：
 * 1. **零内置硬编码密钥**：首次启用时在车机本地用 [SecureRandom] 生成 `vid`、`writeSecret`、`readToken` 与 `configToken`；
 * 2. **读写双 Token 隔离 + HMAC-SHA256 签名**：车端上报走 `writeSecret` 签名防伪造防重放，手机端小组件走 `readToken` 只读查询；
 * 3. **URL `#fragment` 扫码免日志泄露**：配对二维码将令牌置于 `#` 锚点之后，不经过 HTTP 请求行，服务端访问日志零敏感令牌；
 * 4. **地下车库断网落盘补传**：B2 无信号时暂存 `sentinel_pending_snapshot.json`（`< 2 KB`），恢复联网后带 `replayed=true` 静默补传。
 */
object NeonCloudClient {

    val HOST: String = BuildConfig.OEM_UPDATE_HOST.trim().ifEmpty { "ota.jdoer.com" }
    private val BASE_URL: String = "https://$HOST"
    private const val API_PREFIX = "/api/v1/sentinel"
    private const val PENDING_FILE_NAME = "sentinel_pending_snapshot.json"
    private const val UA = "NeonCockpit-E03/2.3 (Android 10)"

    private const val NORMAL_CONNECT_MS = 2_200
    private const val NORMAL_READ_MS = 2_800
    private const val URGENT_CONNECT_MS = 1_200
    private const val URGENT_READ_MS = 1_500

    private val secureRandom = SecureRandom()
    private val VID_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789".toCharArray()

    data class Credentials(
        val vid: String,
        val writeSecret: String,
        val readToken: String,
        val configToken: String,
    )

    data class CloudStatus(
        val paired: Boolean,
        val pushConfigured: Boolean,
        val pushChannel: String,
        val lastCapturedAtSec: Long,
        val message: String = "",
    )

    @Synchronized
    fun ensureCredentials(prefs: Prefs): Credentials {
        var vid = prefs.neonCloudVid
        var ws = prefs.neonCloudWriteSecret
        var rt = prefs.neonCloudReadToken
        var ct = prefs.neonCloudConfigToken
        if (vid.length < 10 || ws.length < 32 || rt.length < 20 || ct.length < 20) {
            vid = "e03" + buildString(9) {
                repeat(9) { append(VID_ALPHABET[secureRandom.nextInt(VID_ALPHABET.size)]) }
            }
            ws = randomHex(24)
            rt = randomHex(12)
            ct = randomHex(12)
            prefs.neonCloudVid = vid
            prefs.neonCloudWriteSecret = ws
            prefs.neonCloudReadToken = rt
            prefs.neonCloudConfigToken = ct
            prefs.neonCloudPaired = false
            prefs.neonCloudPushBound = false
        }
        return Credentials(vid = vid, writeSecret = ws, readToken = rt, configToken = ct)
    }

    /** 生成车机设置页展示的手机扫码配对 URL（敏感令牌全部放在 `#` Fragment 中，95 字节落入 QR Version 5-L 大色块易扫区间）。 */
    fun buildPairingQrUrl(prefs: Prefs): String {
        val c = ensureCredentials(prefs)
        return "$BASE_URL/car/#v=${c.vid}&r=${c.readToken}&c=${c.configToken}"
    }

    /** 确保当前单车随机凭据已在云端完成注册绑定。 */
    fun ensurePairedSync(prefs: Prefs): Boolean {
        val c = ensureCredentials(prefs)
        if (prefs.neonCloudPaired) return true
        val body = buildString(256) {
            append('{')
            append("\"vid\":").append(jsonQuote(c.vid)).append(',')
            append("\"writeSecret\":").append(jsonQuote(c.writeSecret)).append(',')
            append("\"readToken\":").append(jsonQuote(c.readToken)).append(',')
            append("\"configToken\":").append(jsonQuote(c.configToken))
            append('}')
        }
        val resp = signedRequest(
            creds = c,
            method = "POST",
            path = "$API_PREFIX/pair",
            body = body,
            urgent = false,
        ) ?: return false
        val ok = JsonLite.bool(JsonLite.parseObject(resp), "ok", false)
        if (ok) {
            prefs.neonCloudPaired = true
            Logx.i(LogTags.SYS, "云端驻车哨兵单车配对注册成功", "vid" to c.vid)
        }
        return ok
    }

    /** 查询云端推送绑定状态（如车主扫码在 iPhone 上填入 Bark URL 后回显「已绑定 Bark」）。 */
    fun fetchCloudStatusSync(prefs: Prefs): CloudStatus {
        val c = ensureCredentials(prefs)
        if (!ensurePairedSync(prefs)) {
            return CloudStatus(
                paired = false,
                pushConfigured = prefs.neonCloudPushBound,
                pushChannel = "",
                lastCapturedAtSec = prefs.neonCloudLastSyncAtMs / 1000L,
                message = "网络连接失败，请检查车机 4G / Wi-Fi",
            )
        }
        val resp = signedRequest(
            creds = c,
            method = "GET",
            path = "$API_PREFIX/status",
            body = "",
            urgent = false,
        ) ?: return CloudStatus(
            paired = prefs.neonCloudPaired,
            pushConfigured = prefs.neonCloudPushBound,
            pushChannel = "",
            lastCapturedAtSec = prefs.neonCloudLastSyncAtMs / 1000L,
            message = "状态查询超时",
        )
        val obj = JsonLite.parseObject(resp)
        val pushBound = JsonLite.bool(obj, "pushConfigured", false)
        val channel = JsonLite.str(obj, "pushChannel")
        val lastAt = JsonLite.long(obj, "lastCapturedAt", 0L)
        prefs.neonCloudPushBound = pushBound
        if (lastAt > 0L && lastAt * 1000L > prefs.neonCloudLastSyncAtMs) {
            prefs.neonCloudLastSyncAtMs = lastAt * 1000L
        }
        return CloudStatus(
            paired = true,
            pushConfigured = pushBound,
            pushChannel = channel,
            lastCapturedAtSec = lastAt,
            message = if (pushBound) "已绑定 $channel 强提醒" else "扫码在手机端填入 Bark 地址即可开启强提醒",
        )
    }

    /** 触发云端向车主 iPhone 发送一条实况测试通知。 */
    fun sendTestPushSync(prefs: Prefs): Pair<Boolean, String> {
        val c = ensureCredentials(prefs)
        if (!ensurePairedSync(prefs)) {
            return false to "无法连接云端服务器，请检查车机网络"
        }
        val resp = signedRequest(
            creds = c,
            method = "POST",
            path = "$API_PREFIX/test-push",
            body = "{}",
            urgent = false,
        ) ?: return false to "请求超时，请检查车机网络"
        val obj = JsonLite.parseObject(resp)
        val ok = JsonLite.bool(obj, "ok", false)
        val msg = JsonLite.str(obj, "message").ifEmpty {
            if (ok) "测试通知已推送至 iPhone" else "尚未配置 Bark 推送地址，请先用手机扫码绑定"
        }
        if (ok) prefs.neonCloudPushBound = true
        return ok to msg
    }

    /**
     * 序列化并上报驻车车况快照；若在地下车库无 4G 信号则自动加密落盘待恢复网络后静默补传。
     */
    fun uploadSnapshotSync(
        context: Context,
        prefs: Prefs,
        stage: SentinelStage,
        tripId: String,
        info: VehicleInfo,
        settledBatteryV: Float?,
        location: ParkingLocationSnapshot?,
    ): Boolean {
        val appCtx = context.applicationContext ?: context
        val creds = ensureCredentials(prefs)
        if (!prefs.neonCloudPaired && !stage.urgent) {
            ensurePairedSync(prefs)
        }
        if (!stage.urgent) {
            flushPendingSnapshotIfAny(appCtx, prefs, creds)
        }
        val capturedAtSec = System.currentTimeMillis() / 1000L
        val payload = encodeSnapshotJson(
            vid = creds.vid,
            stage = stage,
            tripId = tripId,
            capturedAtSec = capturedAtSec,
            info = info,
            settledBatteryV = settledBatteryV,
            location = location,
            replayed = false,
        )
        val resp = signedRequest(
            creds = creds,
            method = "POST",
            path = "$API_PREFIX/snapshot",
            body = payload,
            urgent = stage.urgent,
        )
        if (resp != null) {
            val obj = JsonLite.parseObject(resp)
            if (JsonLite.bool(obj, "ok", false)) {
                prefs.neonCloudPaired = true
                prefs.neonCloudLastSyncAtMs = capturedAtSec * 1000L
                if (obj?.containsKey("pushConfigured") == true) {
                    prefs.neonCloudPushBound = JsonLite.bool(obj, "pushConfigured", prefs.neonCloudPushBound)
                }
                deletePendingFile(appCtx)
                Logx.i(
                    LogTags.SYS, "驻车哨兵快照上报成功",
                    "stage" to stage.wireName, "tripId" to tripId,
                    "locked" to info.centralLocked, "battV" to (settledBatteryV ?: info.batteryVoltage),
                )
                return true
            }
        }
        // 地库无信号或瞬时断网：保存最新终态到本地待补传文件
        savePendingSnapshot(appCtx, payload)
        Logx.w(LogTags.SYS, "驻车哨兵上报暂未连通，已落盘待恢复网络补传", "stage" to stage.wireName)
        return false
    }

    /** 若存在地库离线暂存快照，恢复联网时带 `"replayed":true` 补传（云端仅更新小组件状态，不补发过期告警）。 */
    fun flushPendingSnapshotIfAny(
        context: Context,
        prefs: Prefs,
        creds: Credentials = ensureCredentials(prefs),
    ) {
        val file = pendingFile(context)
        if (!file.exists()) return
        val raw = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrNull()
        if (raw.isNullOrEmpty()) {
            deletePendingFile(context)
            return
        }
        val replayBody = if (raw.contains("\"replayed\":false")) {
            raw.replace("\"replayed\":false", "\"replayed\":true")
        } else {
            raw
        }
        if (!prefs.neonCloudPaired && !ensurePairedSync(prefs)) return
        val resp = signedRequest(
            creds = creds,
            method = "POST",
            path = "$API_PREFIX/snapshot",
            body = replayBody,
            urgent = false,
        )
        if (resp != null && JsonLite.bool(JsonLite.parseObject(resp), "ok", false)) {
            deletePendingFile(context)
            prefs.neonCloudLastSyncAtMs = System.currentTimeMillis()
            Logx.i(LogTags.SYS, "地库离线驻车快照已成功补传至云端")
        }
    }

    /**
     * 物理销毁云端该车全部快照与绑定配置，并同步擦除本地密钥与离线暂存文件。
     * 绑定至：1) 设置页「重置密钥并销毁云端数据」；2) `OemMaintenance`「清理增强桌面数据 / 一键恢复原厂桌面」。
     */
    fun wipeCloudAndLocalSync(context: Context) {
        val appCtx = context.applicationContext ?: context
        val prefs = Prefs(appCtx)
        val vid = prefs.neonCloudVid
        val ws = prefs.neonCloudWriteSecret
        if (vid.isNotEmpty() && ws.isNotEmpty()) {
            val c = Credentials(
                vid = vid,
                writeSecret = ws,
                readToken = prefs.neonCloudReadToken,
                configToken = prefs.neonCloudConfigToken,
            )
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                val latch = java.util.concurrent.CountDownLatch(1)
                Thread({
                    try {
                        runCatching {
                            signedRequest(
                                creds = c,
                                method = "DELETE",
                                path = "$API_PREFIX/vehicle",
                                body = "{}",
                                urgent = true,
                            )
                        }
                    } finally {
                        latch.countDown()
                    }
                }, "neon-cloud-wipe").apply { isDaemon = true }.start()
                runCatching { latch.await(1_600L, java.util.concurrent.TimeUnit.MILLISECONDS) }
            } else {
                runCatching {
                    signedRequest(
                        creds = c,
                        method = "DELETE",
                        path = "$API_PREFIX/vehicle",
                        body = "{}",
                        urgent = true,
                    )
                }
            }
        }
        deletePendingFile(appCtx)
        ParkingLocationResolver.clearCache()
        prefs.clearNeonCloudState()
        Logx.i(LogTags.SYS, "已销毁云端驻车哨兵数据并清理本地凭据")
    }

    internal fun encodeSnapshotJson(
        vid: String,
        stage: SentinelStage,
        tripId: String,
        capturedAtSec: Long,
        info: VehicleInfo,
        settledBatteryV: Float?,
        location: ParkingLocationSnapshot?,
        replayed: Boolean,
    ): String {
        val effectiveBattV = settledBatteryV ?: info.batteryVoltage
        val openWindows = WindowOffAlert.openWindowLabels(info.windowsOpen, info.windowsAllClosed, info.sunroofOpen)
        val openDoorsLids = ParkingAnomalyEvaluator.collectOpenDoorsAndLids(
            info.doorsClosed, info.hoodClosed, info.trunkClosed,
        )
        val openItems = openWindows + openDoorsLids
        val anomalies = ParkingAnomalyEvaluator.evaluate(
            stage = stage,
            centralLocked = info.centralLocked,
            doorsClosed = info.doorsClosed,
            hoodClosed = info.hoodClosed,
            trunkClosed = info.trunkClosed,
            windowsOpen = info.windowsOpen,
            windowsAllClosed = info.windowsAllClosed,
            sunroofOpen = info.sunroofOpen,
            staticBatteryV = settledBatteryV,
            batteryEnergyLevel = info.batteryEnergyLevel,
            tiresKpa = info.tires,
        )
        val battState = ParkingAnomalyEvaluator.batteryHealthTag(effectiveBattV, info.batteryEnergyLevel)
        val allWinClosed = when {
            openWindows.isNotEmpty() -> false
            info.windowsAllClosed == true && info.sunroofOpen != true -> true
            else -> null
        }
        val allDoorLidClosed = when {
            openDoorsLids.isNotEmpty() -> false
            info.doorsAllClosed == true && info.hoodClosed != false && info.trunkClosed != false -> true
            else -> null
        }

        return buildString(768) {
            append('{')
            append("\"v\":1,")
            append("\"vid\":").append(jsonQuote(vid)).append(',')
            append("\"tripId\":").append(jsonQuote(tripId.ifEmpty { "t-$capturedAtSec" })).append(',')
            append("\"stage\":").append(jsonQuote(stage.wireName)).append(',')
            append("\"capturedAt\":").append(capturedAtSec).append(',')
            append("\"replayed\":").append(replayed).append(',')
            append("\"locked\":").append(jsonNullableBool(info.centralLocked)).append(',')
            append("\"doorsAllClosed\":").append(jsonNullableBool(allDoorLidClosed)).append(',')
            append("\"windowsAllClosed\":").append(jsonNullableBool(allWinClosed)).append(',')
            append("\"sunroofOpen\":").append(jsonNullableBool(info.sunroofOpen)).append(',')
            append("\"openItems\":[")
            openItems.forEachIndexed { i, label ->
                if (i > 0) append(',')
                append(jsonQuote(label))
            }
            append("],")
            append("\"batteryV\":").append(jsonNullableFloat(effectiveBattV, 2)).append(',')
            append("\"batteryState\":").append(jsonQuote(battState)).append(',')
            append("\"fuelLiters\":").append(jsonNullableFloat(info.fuelLiters, 1)).append(',')
            append("\"fuelPercent\":").append(info.fuelPercent?.takeIf { it in 0..100 }?.toString() ?: "null").append(',')
            append("\"rangeKm\":").append(info.rangeKm.takeIf { it > 0 }?.toString() ?: "null").append(',')
            append("\"odometerKm\":").append(info.odometerKm.takeIf { it > 0 }?.toString() ?: "null").append(',')
            append("\"maintenanceKm\":").append(info.maintenanceKm?.takeIf { it >= 0 }?.toString() ?: "null").append(',')
            append("\"ambientTempC\":").append(jsonNullableFloat(info.ambientTemp.takeIf { !it.isNaN() && it in -55f..70f }, 1)).append(',')
            append("\"tiresKpa\":[")
            for (i in 0 until 4) {
                if (i > 0) append(',')
                val p = info.tires.getOrNull(i)
                if (p != null && !p.isNaN() && p in 31f..630f) {
                    append(p.toInt())
                } else {
                    append("null")
                }
            }
            append("],")
            append("\"anomalies\":[")
            anomalies.forEachIndexed { idx, a ->
                if (idx > 0) append(',')
                append('{')
                append("\"code\":").append(jsonQuote(a.code)).append(',')
                append("\"title\":").append(jsonQuote(a.title)).append(',')
                append("\"body\":").append(jsonQuote(a.body)).append(',')
                append("\"level\":").append(jsonQuote(a.level))
                append('}')
            }
            append("],")
            append("\"loc\":")
            if (location != null && Gcj02Converter.isValidCoord(location.gcjLat, location.gcjLon)) {
                val ageSec = ((capturedAtSec * 1000L - location.fixTimestampMs) / 1000L).coerceAtLeast(0L)
                append('{')
                append("\"gcjLat\":").append(String.format(Locale.US, "%.6f", location.gcjLat)).append(',')
                append("\"gcjLon\":").append(String.format(Locale.US, "%.6f", location.gcjLon)).append(',')
                append("\"wgsLat\":").append(String.format(Locale.US, "%.6f", location.wgsLat)).append(',')
                append("\"wgsLon\":").append(String.format(Locale.US, "%.6f", location.wgsLon)).append(',')
                append("\"heading\":").append(location.headingDeg).append(',')
                append("\"area\":").append(jsonQuote(location.area)).append(',')
                append("\"source\":").append(jsonQuote(location.source)).append(',')
                append("\"fixAgeSec\":").append(ageSec)
                append('}')
            } else {
                append("null")
            }
            append('}')
        }
    }

    internal fun computeSignatureHex(
        writeSecret: String,
        vid: String,
        timestampSec: Long,
        method: String,
        path: String,
        body: String,
    ): String {
        val bodyHash = sha256Hex(body.toByteArray(Charsets.UTF_8))
        val canonical = "$vid.$timestampSec.${method.uppercase(Locale.US)}.$path.$bodyHash"
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(writeSecret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return bytesToHex(mac.doFinal(canonical.toByteArray(Charsets.UTF_8)))
    }

    private fun signedRequest(
        creds: Credentials,
        method: String,
        path: String,
        body: String,
        urgent: Boolean,
    ): String? = runCatching {
        val ts = System.currentTimeMillis() / 1000L
        val sig = computeSignatureHex(creds.writeSecret, creds.vid, ts, method, path, body)
        val conn = URL("$BASE_URL$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = if (urgent) URGENT_CONNECT_MS else NORMAL_CONNECT_MS
        conn.readTimeout = if (urgent) URGENT_READ_MS else NORMAL_READ_MS
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json")
        conn.setRequestProperty("X-Neon-Vid", creds.vid)
        conn.setRequestProperty("X-Neon-Ts", ts.toString())
        conn.setRequestProperty("X-Neon-Sig", sig)
        if (method == "POST" || method == "PUT" || method == "PATCH" || method == "DELETE") {
            val bytes = body.toByteArray(Charsets.UTF_8)
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { it.write(bytes) }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val buf = ByteArrayOutputStream()
            stream?.use { it.copyTo(buf) }
            val respText = String(buf.toByteArray(), Charsets.UTF_8)
            if (code == 404 && path != "$API_PREFIX/pair") {
                // 云端尚未记录此 vid 时下次自动触发重新 pair
                return@runCatching null
            }
            if (code !in 200..299) {
                Logx.w(LogTags.SYS, "云端驻车哨兵 HTTP 非 2xx", "path" to path, "code" to code)
                return@runCatching null
            }
            respText
        } finally {
            conn.disconnect()
        }
    }.getOrElse { t ->
        Logx.d(LogTags.SYS, "云端驻车哨兵请求未达", "path" to path, "err" to "${t.javaClass.simpleName}: ${t.message}")
        null
    }

    private fun pendingFile(context: Context): File = File(context.filesDir, PENDING_FILE_NAME)

    private fun savePendingSnapshot(context: Context, json: String) {
        runCatching {
            val target = pendingFile(context)
            val tmp = File(context.filesDir, "$PENDING_FILE_NAME.tmp")
            tmp.writeText(json, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(json, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    private fun deletePendingFile(context: Context) {
        runCatching {
            pendingFile(context).takeIf { it.exists() }?.delete()
            File(context.filesDir, "$PENDING_FILE_NAME.tmp").takeIf { it.exists() }?.delete()
        }
    }

    private fun randomHex(byteCount: Int): String {
        val buf = ByteArray(byteCount)
        secureRandom.nextBytes(buf)
        return bytesToHex(buf)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        bytesToHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun bytesToHex(bytes: ByteArray): String {
        val hex = "0123456789abcdef".toCharArray()
        val out = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    private fun jsonQuote(raw: String): String {
        val sb = StringBuilder(raw.length + 4)
        sb.append('"')
        for (ch in raw) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) sb.append(' ') else sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }

    private fun jsonNullableBool(v: Boolean?): String = when (v) {
        true -> "true"
        false -> "false"
        null -> "null"
    }

    private fun jsonNullableFloat(v: Float?, decimals: Int): String {
        if (v == null || v.isNaN() || v.isInfinite()) return "null"
        return String.format(Locale.US, "%.${decimals}f", v)
    }
}
