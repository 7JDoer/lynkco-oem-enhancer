package com.cardesk.launcher.core.car3d

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 纯 E03 内置车模资产仓库：
 *
 * - 从 APK 内置 `assets/car3d/lynk03_clean_darkgray.png`（`360×480` 透明 PNG）按实际显示尺寸降采样加载唯一底图：
 *   第 1 屏车况微画布实际槽位为 `174×232 px`，按 `inSampleSize = 2` 直接解码为 `180×240` `ARGB_8888`（常驻内存仅 `~172.8 KB`，较原图省 75%，解码耗时降至 ~1/4）；
 * - 提供 [prewarmAsync] 后台异步预热与 [peekBitmap] 非阻塞快取，彻底消除冷启动首帧 `onDraw` 主线程同步解码 I/O；
 * - 门 / 窗 / 前机盖 / 后备箱开闭状态由 [Car3dPainter] 在底图上精准叠加数字孪生动态高亮层；
 * - 启动时通过 [purgeLegacyCacheAsync] 自动静默清理旧版本已下载到车机本地的 `filesDir/car3d-models/` 等历史缓存。
 */
object Car3dAssets {

    const val VIEW_TOP = "top"
    const val VIEW_HERO = "hero"
    const val VIEW_CARD = "card"
    const val VIEW_DIALOG = "dialog"
    const val VIEW_CARDTOP = "cardtop"

    /** 内置无拉花纯深灰领克 03 俯视图路径。 */
    const val BUNDLED_ASSET_PATH = "car3d/lynk03_clean_darkgray.png"

    /** 内置图原始槽位宽高（3:4 比例）。 */
    const val SLOT_W = 360
    const val SLOT_H = 480

    /** 默认目标最大高度（对应 E03 1920×1080 第 1 屏 232px 车模槽位，`inSampleSize = 2` -> `180×240`）。 */
    const val DEFAULT_TARGET_MAX_HEIGHT_PX = 232

    /** 关车态车体实心归一化外接框（对应内置 `lynk03_clean_darkgray.png` 车身实测轮廓，免运行时像素扫描）。 */
    val CLOSED_BOUNDS_NORM: RectF = RectF(0.250f, 0.036f, 0.748f, 0.964f)

    private val LEGACY_CACHE_DIRS = listOf(
        "car3d-models",
        "car3d",
        "car_models",
        "car3d_cache",
    )

    private val LEGACY_PREF_KEYS = listOf(
        "car3d_enabled",
        "car3d_paint",
        "car3d_card_view",
        "car3d_autosync_at",
        "car3d_autosync_done",
        "car_models_checked_at",
    )

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var cachedBitmap: Bitmap? = null
    private var cachedSampleSize: Int = Int.MAX_VALUE
    private var decodeFailed = false
    private var prewarmInFlight = false
    private val pendingCallbacks = ArrayList<() -> Unit>(2)
    private val legacyPurgeStarted = AtomicBoolean(false)

    /**
     * 按目标显示高度计算 2 的幂次降采样倍率：
     * - `reqMaxHeightPx <= 240`（如 E03 第 1 屏 `232px`）-> `inSampleSize = 2`（解码输出 `180×240`，无损清晰度且省 75% 内存）；
     * - `reqMaxHeightPx > 240` -> `inSampleSize = 1`（原尺寸 `360×480`）。
     */
    internal fun chooseSampleSize(reqMaxHeightPx: Int): Int {
        val targetH = reqMaxHeightPx.coerceAtLeast(120)
        var sample = 1
        while ((SLOT_H / (sample * 2)) >= targetH) {
            sample *= 2
        }
        return sample
    }

    /**
     * 主线程零阻塞快取：若满足当前采样精度的位图已在内存中则立即返回，否则返回 `null`（交由 [prewarmAsync] 后台解码）。
     */
    fun peekBitmap(reqMaxHeightPx: Int = DEFAULT_TARGET_MAX_HEIGHT_PX): Bitmap? {
        val desiredSample = chooseSampleSize(reqMaxHeightPx)
        synchronized(lock) {
            val bmp = cachedBitmap?.takeIf { !it.isRecycled } ?: return null
            return if (cachedSampleSize <= desiredSample) bmp else null
        }
    }

    /**
     * 后台线程预热解码车模底图；解码完成后自动切回主线程触发 [onReady] 刷新画布。
     * 若命中缓存则零线程开销直接同步/主线程回调。
     */
    fun prewarmAsync(
        context: Context,
        reqMaxHeightPx: Int = DEFAULT_TARGET_MAX_HEIGHT_PX,
        onReady: (() -> Unit)? = null,
    ) {
        val desiredSample = chooseSampleSize(reqMaxHeightPx)
        synchronized(lock) {
            val existing = cachedBitmap?.takeIf { !it.isRecycled }
            if (existing != null && cachedSampleSize <= desiredSample) {
                if (onReady != null) {
                    if (Looper.myLooper() == Looper.getMainLooper()) onReady() else mainHandler.post(onReady)
                }
                return
            }
            if (decodeFailed) return
            if (onReady != null) pendingCallbacks.add(onReady)
            if (prewarmInFlight) return
            prewarmInFlight = true
        }

        val appCtx = context.applicationContext
        val t = Thread({
            val bmp = baseBitmap(appCtx, reqMaxHeightPx)
            val callbacks: List<() -> Unit>
            synchronized(lock) {
                prewarmInFlight = false
                callbacks = ArrayList(pendingCallbacks)
                pendingCallbacks.clear()
            }
            if (bmp != null && callbacks.isNotEmpty()) {
                mainHandler.post {
                    callbacks.forEach { cb -> runCatching { cb() } }
                }
            }
        }, "car3d-prewarm")
        t.isDaemon = true
        t.start()
    }

    /** 同步按需降采样加载并缓存内置纯深灰 03 透明俯视图（默认 `180×240`，约 `172.8 KB` 内存）。 */
    fun baseBitmap(
        context: Context,
        reqMaxHeightPx: Int = DEFAULT_TARGET_MAX_HEIGHT_PX,
    ): Bitmap? {
        val desiredSample = chooseSampleSize(reqMaxHeightPx)
        synchronized(lock) {
            val existing = cachedBitmap?.takeIf { !it.isRecycled }
            if (existing != null && cachedSampleSize <= desiredSample) return existing
            if (decodeFailed) return null
        }

        val decoded = runCatching {
            context.applicationContext.assets.open(BUNDLED_ASSET_PATH).use { input ->
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = desiredSample
                    inScaled = false
                }
                BitmapFactory.decodeStream(input, null, opts)
            }
        }.onFailure {
            Logx.w(LogTags.CAR3D, "内置纯深灰 03 车模解码失败", it, "asset" to BUNDLED_ASSET_PATH, "sample" to desiredSample)
        }.getOrNull()

        synchronized(lock) {
            if (decoded != null) {
                val prev = cachedBitmap
                if (prev == null || prev.isRecycled || desiredSample < cachedSampleSize) {
                    cachedBitmap = decoded
                    cachedSampleSize = desiredSample
                }
                return cachedBitmap
            }
            if (cachedBitmap == null) {
                decodeFailed = true
            }
            return cachedBitmap
        }
    }

    /** 释放进程内位图缓存。 */
    fun reset() {
        synchronized(lock) {
            cachedBitmap = null
            cachedSampleSize = Int.MAX_VALUE
            decodeFailed = false
            prewarmInFlight = false
            pendingCallbacks.clear()
        }
    }

    /**
     * 后台静默清理历史版本下载到车机本地的远端车模包（`filesDir/car3d-models/` 等）
     * 及已退役的车模偏好键；每次进程生命周期最多跑一次，目录不存在时零开销返回。
     */
    fun purgeLegacyCacheAsync(context: Context) {
        if (!legacyPurgeStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        val t = Thread({
            runCatching {
                var freedBytes = 0L
                val removedDirs = ArrayList<String>()
                val roots = listOfNotNull(appCtx.filesDir, appCtx.getExternalFilesDir(null))
                for (root in roots) {
                    for (name in LEGACY_CACHE_DIRS) {
                        val dir = File(root, name)
                        if (dir.exists()) {
                            freedBytes += deleteRecursivelyCount(dir)
                            removedDirs.add(dir.absolutePath)
                        }
                    }
                }
                runCatching {
                    val sp = appCtx.getSharedPreferences("cardesk_prefs", Context.MODE_PRIVATE)
                    val editor = sp.edit()
                    var touched = false
                    for (k in LEGACY_PREF_KEYS) {
                        if (sp.contains(k)) {
                            editor.remove(k)
                            touched = true
                        }
                    }
                    if (touched) editor.apply()
                }
                if (removedDirs.isNotEmpty() || freedBytes > 0L) {
                    Logx.i(
                        LogTags.CAR3D,
                        "已自动清理旧版远端车模本地缓存",
                        "freedBytes" to freedBytes,
                        "dirs" to removedDirs.joinToString(","),
                    )
                }
            }.onFailure {
                Logx.w(LogTags.CAR3D, "清理旧版车模本地缓存异常", it)
            }
        }, "car3d-legacy-purge")
        t.isDaemon = true
        t.start()
    }

    private fun deleteRecursivelyCount(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) {
            val len = file.length()
            return if (file.delete()) len else 0L
        }
        var total = 0L
        file.listFiles()?.forEach { child -> total += deleteRecursivelyCount(child) }
        file.delete()
        return total
    }
}
