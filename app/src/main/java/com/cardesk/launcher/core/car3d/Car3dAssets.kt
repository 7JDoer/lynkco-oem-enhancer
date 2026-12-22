package com.cardesk.launcher.core.car3d

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 车模运行时设置（纯 E03 精简版）：
 * 已内置无拉花纯深灰领克 03 俯视高清车模，移除「写实车模开关 / 车漆颜色 / 车况卡视角 / 远端资源包」，
 * 仅保留只读常量以兼容现有绘制调用方与 debug 姿态注入。
 */
object Car3dSettings {

    const val KEY = "car3d_enabled"
    const val KEY_PAINT = "car3d_paint"
    const val KEY_CARD_VIEW = "car3d_card_view"

    const val CARD_VIEW_HERO = Car3dAssets.VIEW_HERO
    const val CARD_VIEW_CARDTOP = Car3dAssets.VIEW_CARDTOP
    const val CARD_VIEW_FRONT = Car3dAssets.VIEW_CARD

    const val PAINT_DARK = "dark"

    /** 内置纯深灰 03 车模始终启用。 */
    val enabled: Boolean = true

    /** 固定纯深灰金属漆。 */
    val paint: String = PAINT_DARK

    /** 固定俯视视角。 */
    val cardView: String = CARD_VIEW_CARDTOP

    /** 保留与旧调用方的签名兼容（仅在 debug 包安装姿态注入）。 */
    fun load(prefs: Prefs) {
        // 无偏好项需读取
    }

    fun load(context: Context, prefs: Prefs) {
        Car3dDebugPose.install(context)
    }
}

/**
 * 纯 E03 内置车模资产仓库：
 *
 * - 直接从 APK 内置 `assets/car3d/lynk03_clean_darkgray.png`（`360×480` 透明 PNG）懒加载唯一底图；
 * - 零联网下载、零远端资源包同步；
 * - 门 / 窗 / 前机盖 / 后备箱开闭状态由 [Car3dPainter] 在底图上精准叠加 Tesla 数字孪生动态高亮层；
 * - 启动时通过 [purgeLegacyCacheAsync] 自动静默清理旧版本已下载到车机本地的 `filesDir/car3d-models/` 等历史缓存。
 */
object Car3dAssets {

    const val VIEW_TOP = "top"
    const val VIEW_HERO = "hero"
    const val VIEW_CARD = "card"
    const val VIEW_DIALOG = "dialog"
    const val VIEW_CARDTOP = "cardtop"

    const val FALLBACK_DIR = "lynk03"

    /** 内置无拉花纯深灰领克 03 俯视图路径。 */
    const val BUNDLED_ASSET_PATH = "car3d/lynk03_clean_darkgray.png"

    /** 内置图原始槽位宽高（3:4 比例）。 */
    const val SLOT_W = 360
    const val SLOT_H = 480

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

    /** 归一化锚点（对应 `lynk03_clean_darkgray.png` 实测车身与四轮位置）。 */
    private val BUNDLED_ANCHORS: Map<String, CardSnapshot.NormPoint> = mapOf(
        "tires.fl" to CardSnapshot.NormPoint(0.254f, 0.245f),
        "tires.fr" to CardSnapshot.NormPoint(0.744f, 0.245f),
        "tires.rl" to CardSnapshot.NormPoint(0.254f, 0.765f),
        "tires.rr" to CardSnapshot.NormPoint(0.744f, 0.765f),
        "lf" to CardSnapshot.NormPoint(0.256f, 0.475f),
        "rf" to CardSnapshot.NormPoint(0.744f, 0.475f),
        "lb" to CardSnapshot.NormPoint(0.256f, 0.680f),
        "rb" to CardSnapshot.NormPoint(0.744f, 0.680f),
        "trunk" to CardSnapshot.NormPoint(0.500f, 0.915f),
        "hood" to CardSnapshot.NormPoint(0.500f, 0.165f),
    )

    private val lock = Any()
    private var cachedBitmap: Bitmap? = null
    private var decodeFailed = false
    private val legacyPurgeStarted = AtomicBoolean(false)

    /** 永远为纯俯视数字孪生资产。 */
    fun topDownOnly(context: Context, dir: String?): Boolean = true

    /** 统一归一化为俯视视角。 */
    fun usedView(context: Context, dir: String?, view: String): String = VIEW_CARDTOP

    /** 返回内置纯深灰 03 的 3:4 槽位尺寸。 */
    fun slotOf(context: Context, dir: String?, view: String): Pair<Int, Int> = SLOT_W to SLOT_H

    /** 返回四轮与六门/盖归一化锚点（供胎压胶囊水平对齐车轮）。 */
    fun anchors(context: Context, dir: String?, view: String): Map<String, CardSnapshot.NormPoint> =
        BUNDLED_ANCHORS

    /** 关车态车体实心归一化外接框（对应内置 `lynk03_clean_darkgray.png` 车身实测轮廓）。 */
    fun closedBoundsNorm(
        context: Context,
        dir: String?,
        view: String,
        slotW: Int,
        slotH: Int,
    ): android.graphics.RectF = android.graphics.RectF(0.250f, 0.036f, 0.748f, 0.964f)

    /** 懒加载并缓存内置纯深灰 03 透明俯视图（360×480，仅约 690KB 内存）。 */
    fun baseBitmap(context: Context): Bitmap? {
        synchronized(lock) {
            cachedBitmap?.takeIf { !it.isRecycled }?.let { return it }
            if (decodeFailed) return null
        }
        val decoded = runCatching {
            context.applicationContext.assets.open(BUNDLED_ASSET_PATH).use { input ->
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                BitmapFactory.decodeStream(input, null, opts)
            }
        }.onFailure {
            Logx.w(LogTags.CAR3D, "内置纯深灰 03 车模解码失败", it, "asset" to BUNDLED_ASSET_PATH)
        }.getOrNull()

        synchronized(lock) {
            if (decoded != null) {
                cachedBitmap = decoded
                return decoded
            }
            decodeFailed = true
            return null
        }
    }

    /** 释放进程内位图缓存。 */
    fun reset() {
        synchronized(lock) {
            cachedBitmap = null
            decodeFailed = false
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
                // 同步清理已退役的车模开关/车漆/视角偏好键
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
