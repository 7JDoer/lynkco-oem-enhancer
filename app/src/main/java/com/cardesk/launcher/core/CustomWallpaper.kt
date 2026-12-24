package com.cardesk.launcher.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 自定义静态壁纸与本地导入壁纸库。
 *
 * ## 口径
 *
 * 导入时在后台线程**只解一次**：
 * 1. `inJustDecodeBounds` 读尺寸，按 2 的幂算 `inSampleSize`，避免把 4K 原图整张解进内存；
 * 2. 解出来立刻**等比缩放 + 居中裁切**到 [TARGET_W]×[TARGET_H]（1920×1080）；
 * 3. 只把预缩放副本存成 JPEG 落盘（约 0.2–0.8 MB），不保留 4K 原图；
 * 4. 内存缓存严格限额：日/夜槽位与图库当前生效位图各最多留 1 张全屏位图，缩略图走小容量 `LruCache`。
 *
 * ## 文件布局
 *
 * - `filesDir/custom_wallpaper/wallpaper.jpg`：日间兼容槽位
 * - `filesDir/custom_wallpaper/wallpaper_night.jpg`：夜间兼容槽位
 * - `filesDir/custom_wallpaper/gallery/<id>.jpg`：多图导入壁纸库（供单选应用与壁纸轮播勾选）
 */
object CustomWallpaper {

    const val TARGET_W = 1920
    const val TARGET_H = 1080

    private const val DIR = "custom_wallpaper"
    private const val GALLERY_DIR = "gallery"
    private const val FILE_DAY = "wallpaper.jpg"
    private const val FILE_NIGHT = "wallpaper_night.jpg"
    private const val LEGACY_DAY_ID = "legacy_day.jpg"
    private const val LEGACY_NIGHT_ID = "legacy_night.jpg"
    private const val QUALITY = 88

    private val seq = AtomicInteger(0)

    data class GalleryItem(
        val id: String,
        val file: File,
        val modifiedAt: Long,
    )

    data class BatchImportResult(
        val importedIds: List<String>,
        val failedCount: Int,
    ) {
        val successCount: Int get() = importedIds.size
    }

    /** 双槽缓存：日间与夜间自定义壁纸的全屏位图（各最多留一张）。 */
    @Volatile
    private var cachedDay: Bitmap? = null

    @Volatile
    private var cachedNight: Bitmap? = null

    /** 图库单槽全屏缓存（仅保留当前显示中的那一张）。 */
    @Volatile
    private var cachedGalleryId: String? = null

    @Volatile
    private var cachedGalleryBmp: Bitmap? = null

    /** 图库缩略图缓存（最多 24 张 RGB_565 240×135 ≈ 1.5MB）。 */
    private val thumbCache = object : LruCache<String, Bitmap>(24) {}

    fun dayFile(context: Context): File = File(File(context.filesDir, DIR), FILE_DAY)

    fun nightFile(context: Context): File = File(File(context.filesDir, DIR), FILE_NIGHT)

    fun file(context: Context, night: Boolean = false): File =
        if (night) nightFile(context) else dayFile(context)

    fun galleryDir(context: Context): File = File(File(context.filesDir, DIR), GALLERY_DIR)

    fun galleryFile(context: Context, id: String): File {
        val safeName = File(id).name
        return File(galleryDir(context), safeName)
    }

    fun hasDay(context: Context): Boolean {
        val f = dayFile(context)
        return f.isFile && f.length() > 0
    }

    fun hasNight(context: Context): Boolean {
        val f = nightFile(context)
        return f.isFile && f.length() > 0
    }

    fun hasGallery(context: Context): Boolean = listGallery(context).isNotEmpty()

    /** 是否已导入任意一张自定义静态壁纸（日间、夜间或图库）。 */
    fun has(context: Context): Boolean = hasDay(context) || hasNight(context) || hasGallery(context)

    /** 首次访问图库时把历史单图槽位平滑纳入图库，避免老用户升级后看不到已导入的壁纸。 */
    @Synchronized
    fun ensureLegacyMigrated(context: Context) {
        val gDir = galleryDir(context)
        val existing = gDir.listFiles()?.count { it.isFile && it.length() > 0L } ?: 0
        if (existing > 0) return
        val day = dayFile(context)
        val night = nightFile(context)
        if (!day.isFile && !night.isFile) return
        gDir.mkdirs()
        if (day.isFile && day.length() > 0L) {
            runCatching { day.copyTo(File(gDir, LEGACY_DAY_ID), overwrite = true) }
        }
        if (night.isFile && night.length() > 0L) {
            runCatching { night.copyTo(File(gDir, LEGACY_NIGHT_ID), overwrite = true) }
        }
    }

    /** 列出全部已导入的静态壁纸（按最新导入在前排序）。 */
    fun listGallery(context: Context): List<GalleryItem> {
        ensureLegacyMigrated(context)
        val dir = galleryDir(context)
        val files = dir.listFiles() ?: return emptyList()
        return files
            .filter { it.isFile && it.length() > 0L }
            .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
            .map { GalleryItem(id = it.name, file = it, modifiedAt = it.lastModified()) }
    }

    /** 当前日夜模式下是否命中了**独立夜间静态壁纸**（命中时绘制不再叠加人工压暗 scrim）。 */
    fun usesDedicatedNight(context: Context, night: Boolean): Boolean = night && hasNight(context)

    /** 按日夜模式选择生效的落盘文件：夜间优先夜间图、缺省回退日间图；日间优先日间图、缺省回退夜间图。 */
    fun activeSlotIsNight(context: Context, night: Boolean): Boolean = when {
        night && hasNight(context) -> true
        !night && hasDay(context) -> false
        hasDay(context) -> false
        else -> true
    }

    /** 已解码的指定槽位自定义壁纸（没有就返回 null）。 */
    fun cachedBitmap(night: Boolean = false): Bitmap? =
        (if (night) cachedNight else cachedDay)?.takeIf { !it.isRecycled }

    /** 已解码的指定图库壁纸（未命中缓存返回 null）。 */
    fun cachedGalleryBitmap(id: String): Bitmap? =
        if (cachedGalleryId == id) cachedGalleryBmp?.takeIf { !it.isRecycled } else null

    /** 已解码的当前日夜模式生效位图（未缓存则返回 null）。 */
    fun cachedForMode(context: Context, night: Boolean, activeGalleryId: String? = null): Bitmap? {
        if (!activeGalleryId.isNullOrBlank()) {
            cachedGalleryBitmap(activeGalleryId)?.let { return it }
        }
        return if (!has(context)) null else cachedBitmap(activeSlotIsNight(context, night))
    }

    /**
     * 丢掉缓存（传 null 清全部；传 true/false 只清对应槽位）。
     * 不主动调用 `recycle()`，避免正在绘制中的 `BackgroundView` / `ImageView` 踩到已回收位图。
     */
    fun invalidate(night: Boolean? = null) {
        if (night == null || !night) {
            cachedDay = null
        }
        if (night == null || night) {
            cachedNight = null
        }
        if (night == null) {
            cachedGalleryId = null
            cachedGalleryBmp = null
            synchronized(thumbCache) { thumbCache.evictAll() }
        }
    }

    /** 解码落盘的预缩放副本（日/夜兼容槽位）。 */
    fun loadScaled(context: Context, night: Boolean = false): Bitmap? {
        cachedBitmap(night)?.let { return it }
        val f = file(context, night)
        val bmp = decodeFittedFile(f) ?: return null
        if (night) cachedNight = bmp else cachedDay = bmp
        return bmp
    }

    /** 解码图库中指定 ID 的全屏位图（单槽缓存，切换壁纸不堆叠内存）。 */
    fun loadGalleryBitmap(context: Context, id: String): Bitmap? {
        if (id.isBlank()) return null
        cachedGalleryBitmap(id)?.let { return it }
        val f = galleryFile(context, id)
        val bmp = decodeFittedFile(f) ?: return null
        cachedGalleryId = id
        cachedGalleryBmp = bmp
        return bmp
    }

    /** 加载图库缩略图（供设置页壁纸库与壁纸轮播勾选条使用）。 */
    fun loadThumb(context: Context, id: String, targetW: Int = 240, targetH: Int = 135): Bitmap? {
        if (id.isBlank()) return null
        synchronized(thumbCache) {
            thumbCache.get(id)?.takeIf { !it.isRecycled }?.let { return it }
        }
        val f = galleryFile(context, id)
        if (!f.isFile || f.length() <= 0L) return null
        val bmp = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, targetW, targetH)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            BitmapFactory.decodeFile(f.absolutePath, opts)
        }.getOrNull() ?: return null
        synchronized(thumbCache) { thumbCache.put(id, bmp) }
        return bmp
    }

    private fun decodeFittedFile(f: File): Bitmap? {
        if (!f.isFile || f.length() <= 0L) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val opts = BitmapFactory.Options().apply {
                inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, TARGET_W, TARGET_H)
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = BitmapFactory.decodeFile(f.absolutePath, opts) ?: return null
            val fitted = fitTo(decoded, TARGET_W, TARGET_H)
            if (fitted !== decoded) decoded.recycle()
            fitted
        } catch (e: Throwable) {
            Logx.w(LogTags.SETTING, "自定义壁纸解码失败", e)
            null
        }
    }

    /** 按日夜模式加载生效的自定义静态壁纸（夜间优先夜间图、缺省自动回退日间图）。 */
    fun loadForMode(context: Context, night: Boolean): Bitmap? {
        if (!has(context)) return null
        val slotNight = activeSlotIsNight(context, night)
        val slotBmp = loadScaled(context, slotNight) ?: loadScaled(context, !slotNight)
        if (slotBmp != null) return slotBmp
        val first = listGallery(context).firstOrNull() ?: return null
        return loadGalleryBitmap(context, first.id)
    }

    /**
     * 加载当前生效的自定义静态壁纸：
     * 优先按 [activeGalleryId] 加载用户主动选中或壁纸轮播切到的图库壁纸；
     * 若未指定或文件已删，则自动回落至日/夜槽位或图库首图。
     */
    fun loadActiveForMode(context: Context, night: Boolean, activeGalleryId: String?): Bitmap? {
        if (!activeGalleryId.isNullOrBlank()) {
            val f = galleryFile(context, activeGalleryId)
            if (f.isFile && f.length() > 0L) {
                loadGalleryBitmap(context, activeGalleryId)?.let { return it }
            }
        }
        return loadForMode(context, night)
    }

    /** 从本地文件导入单张静态壁纸（同时写入图库与日/夜槽位）。 */
    fun importFromFile(context: Context, source: File, night: Boolean = false): Boolean =
        importFromFileReturningId(context, source, night, updateSlot = true) != null

    /** 从本地文件批量导入多张静态壁纸（后台线程调用）。 */
    fun importManyFromFiles(context: Context, files: List<File>, night: Boolean = false): BatchImportResult {
        ensureLegacyMigrated(context)
        val imported = ArrayList<String>(files.size)
        var failed = 0
        for (file in files) {
            val id = importFromFileReturningId(context, file, night, updateSlot = imported.isEmpty())
            if (id != null) imported.add(id) else failed++
        }
        return BatchImportResult(imported, failed)
    }

    /** 从相册 Uri 导入单张静态壁纸（同时写入图库与日/夜槽位）。 */
    fun importFromUri(context: Context, uri: Uri, night: Boolean = false): Boolean =
        importFromUriReturningId(context, uri, night, updateSlot = true) != null

    /** 从相册/系统选择器返回的多个 Uri 批量导入静态壁纸（后台线程调用）。 */
    fun importManyFromUris(context: Context, uris: List<Uri>, night: Boolean = false): BatchImportResult {
        ensureLegacyMigrated(context)
        val imported = ArrayList<String>(uris.size)
        var failed = 0
        for (uri in uris) {
            val id = importFromUriReturningId(context, uri, night, updateSlot = imported.isEmpty())
            if (id != null) imported.add(id) else failed++
        }
        return BatchImportResult(imported, failed)
    }

    private fun importFromFileReturningId(
        context: Context,
        source: File,
        night: Boolean,
        updateSlot: Boolean,
    ): String? {
        return try {
            if (!source.isFile || source.length() <= 0L) {
                Logx.w(LogTags.SETTING, "自定义壁纸导入失败：文件不存在或为空", "path" to source.absolutePath)
                return null
            }
            val bytes = source.inputStream().use { readAllBounded(it) }
            importBytesToGallery(context, bytes, night, updateSlot)
        } catch (e: Throwable) {
            Logx.w(LogTags.SETTING, "自定义壁纸从文件导入失败", e, "path" to source.absolutePath)
            null
        }
    }

    private fun importFromUriReturningId(
        context: Context,
        uri: Uri,
        night: Boolean,
        updateSlot: Boolean,
    ): String? {
        return try {
            val resolver = context.contentResolver
            val bytes = resolver.openInputStream(uri)?.use { readAllBounded(it) }
                ?: run {
                    Logx.w(LogTags.SETTING, "自定义壁纸导入失败：打不开图片", "uri" to uri.toString())
                    return null
                }
            importBytesToGallery(context, bytes, night, updateSlot)
        } catch (e: Throwable) {
            Logx.w(LogTags.SETTING, "自定义壁纸导入失败", e, "uri" to uri.toString())
            null
        }
    }

    private fun importBytesToGallery(
        context: Context,
        bytes: ByteArray,
        night: Boolean,
        updateSlot: Boolean,
    ): String? {
        if (bytes.isEmpty()) {
            Logx.w(LogTags.SETTING, "自定义壁纸导入失败：图片为空")
            return null
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Logx.w(LogTags.SETTING, "自定义壁纸导入失败：读不到图片尺寸")
            return null
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeSampleSize(bounds.outWidth, bounds.outHeight, TARGET_W, TARGET_H)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            ?: run {
                Logx.w(LogTags.SETTING, "自定义壁纸导入失败：解码为空")
                return null
            }
        val orientation = parseJpegOrientation(bytes)
        val rotated = if (orientation != 0) rotate(decoded, orientation) else decoded
        val fitted = fitTo(rotated, TARGET_W, TARGET_H)
        if (rotated !== decoded) decoded.recycle()
        if (fitted !== rotated) rotated.recycle()

        val gDir = galleryDir(context)
        gDir.mkdirs()
        val id = "wp_${System.currentTimeMillis()}_${seq.incrementAndGet()}.jpg"
        val galleryOut = File(gDir, id)
        FileOutputStream(galleryOut).use { fitted.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        fitted.recycle()

        if (updateSlot) {
            val slotOut = file(context, night)
            slotOut.parentFile?.mkdirs()
            runCatching { galleryOut.copyTo(slotOut, overwrite = true) }
            invalidate(night)
        }
        synchronized(thumbCache) { thumbCache.remove(id) }
        Logx.i(
            LogTags.SETTING,
            "自定义壁纸已导入",
            "id" to id,
            "night" to night,
            "srcW" to bounds.outWidth,
            "srcH" to bounds.outHeight,
            "sample" to opts.inSampleSize,
            "bytes" to galleryOut.length(),
        )
        return id
    }

    /** 将指定图库壁纸同步到日间或夜间兼容槽位。 */
    fun applyGalleryToSlot(context: Context, id: String, night: Boolean = false): Boolean {
        val src = galleryFile(context, id)
        if (!src.isFile || src.length() <= 0L) return false
        return runCatching {
            val dst = file(context, night)
            dst.parentFile?.mkdirs()
            src.copyTo(dst, overwrite = true)
            invalidate(night)
            true
        }.getOrDefault(false)
    }

    /** 删除图库中的单张已导入壁纸。 */
    fun deleteGalleryItem(context: Context, id: String): Boolean {
        if (id.isBlank()) return false
        val f = galleryFile(context, id)
        val deleted = runCatching { f.delete() }.getOrDefault(false)
        if (cachedGalleryId == id) {
            cachedGalleryId = null
            cachedGalleryBmp = null
        }
        synchronized(thumbCache) { thumbCache.remove(id) }
        // 若图库已空，同步清理兼容槽位
        val remain = galleryDir(context).listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        if (remain.isEmpty()) {
            resetDay(context)
            resetNight(context)
        }
        return deleted
    }

    /** 删除日间自定义壁纸槽位。 */
    fun resetDay(context: Context) {
        invalidate(night = false)
        runCatching { dayFile(context).delete() }
    }

    /** 删除夜间自定义壁纸槽位。 */
    fun resetNight(context: Context) {
        invalidate(night = true)
        runCatching { nightFile(context).delete() }
    }

    /** 删除全部自定义壁纸（日间 + 夜间 + 图库，文件 + 缓存）。 */
    fun reset(context: Context) {
        invalidate(night = null)
        runCatching { dayFile(context).delete() }
        runCatching { nightFile(context).delete() }
        runCatching {
            galleryDir(context).listFiles()?.forEach { runCatching { it.delete() } }
        }
    }

    // ------------------------------------------------------------------ 纯函数（可单测）

    fun computeSampleSize(srcW: Int, srcH: Int, targetW: Int, targetH: Int): Int {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return 1
        var sample = 1
        while (srcW / (sample * 2) >= targetW && srcH / (sample * 2) >= targetH) {
            sample *= 2
        }
        return sample
    }

    fun fitTo(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (src.width == targetW && src.height == targetH) return src
        val scale = max(targetW / src.width.toFloat(), targetH / src.height.toFloat())
        val nw = max(1, (src.width * scale).roundToInt())
        val nh = max(1, (src.height * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(src, nw, nh, true)
        val x = ((nw - targetW) / 2).coerceAtLeast(0)
        val y = ((nh - targetH) / 2).coerceAtLeast(0)
        val out = Bitmap.createBitmap(scaled, x, y, targetW, targetH)
        if (out !== scaled) scaled.recycle()
        return out
    }

    // ------------------------------------------------------------------ EXIF 方向

    private fun rotate(src: Bitmap, degrees: Int): Bitmap {
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun readAllBounded(input: java.io.InputStream): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > 64 * 1024 * 1024) throw IllegalArgumentException("图片超过 64MB")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    private fun parseJpegOrientation(bytes: ByteArray): Int {
        return try {
            var i = 2
            while (i + 4 <= bytes.size) {
                if ((bytes[i].toInt() and 0xFF) != 0xFF) {
                    i++
                    continue
                }
                val marker = bytes[i + 1].toInt() and 0xFF
                if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                    i += 2
                    continue
                }
                if (marker == 0xDA) return 0
                val len = ((bytes[i + 2].toInt() and 0xFF) shl 8) or (bytes[i + 3].toInt() and 0xFF)
                if (len < 2) return 0
                if (marker == 0xE1 && i + 10 <= bytes.size) {
                    val tag = String(bytes, i + 4, 6, Charsets.US_ASCII)
                    if (tag == "Exif\u0000\u0000") return parseTiffOrientation(bytes, i + 10)
                }
                i += 2 + len
            }
            0
        } catch (_: Throwable) {
            0
        }
    }

    private fun parseTiffOrientation(bytes: ByteArray, tiffStart: Int): Int {
        if (tiffStart + 8 > bytes.size) return 0
        val little = bytes[tiffStart] == 'I'.code.toByte() && bytes[tiffStart + 1] == 'I'.code.toByte()
        fun u16(off: Int): Int {
            val a = bytes[off].toInt() and 0xFF
            val b = bytes[off + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }
        fun u32(off: Int): Int {
            var v = 0
            for (k in 0 until 4) {
                val b = bytes[off + if (little) 3 - k else k].toInt() and 0xFF
                v = (v shl 8) or b
            }
            return v
        }
        if (u16(tiffStart + 2) != 42) return 0
        val ifd0 = tiffStart + u32(tiffStart + 4)
        if (ifd0 + 2 > bytes.size) return 0
        val count = u16(ifd0)
        var p = ifd0 + 2
        repeat(count) {
            if (p + 12 > bytes.size) return 0
            val tag = u16(p)
            if (tag == 0x0112) {
                val value = u16(p + 8)
                return when (value) {
                    3 -> 180
                    6 -> 90
                    8 -> 270
                    else -> 0
                }
            }
            p += 12
        }
        return 0
    }

    /** 供「资源占用」口径的自检：当前缓存位图的总字节数（日间 + 夜间 + 图库当前槽）。 */
    fun cachedBytes(): Long {
        val d = cachedDay?.takeIf { !it.isRecycled }?.byteCount?.toLong() ?: 0L
        val n = cachedNight?.takeIf { !it.isRecycled }?.byteCount?.toLong() ?: 0L
        val g = cachedGalleryBmp?.takeIf { !it.isRecycled }?.byteCount?.toLong() ?: 0L
        return d + n + g
    }
}
