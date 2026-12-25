package com.cardesk.launcher.core.media

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.cardesk.launcher.core.SafeProxy
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 领克 E03 (`512`) 全液晶仪表盘（`DimInteraction` -> `DiServer`）直通媒体与封面投射桥。
 *
 * ## 为什么需要直通 `DimInteraction`
 * 逆向原车 `ecarx.xsf.mediacenter`（`MediaMainApiImpl.checkPermissions` & `DimInteractionHelper`）证实：
 * 1. 蓝牙音频处于「只转报、不 `requestPlay` 抢焦点」模式时，`MediaMainApiImpl` 因 `mCurrentMusicClient != clientToken`
 *    会将 `OfficialMediaBridge.updateMusicPlaybackState` 100% 拦截丢弃；
 * 2. 原车 `DimInteractionHelper` 对蓝牙 `SOURCE_TYPE_BT (2)` 硬编码跳过本地/ContentProvider 封面转换，
 *    且对 `ONLINE (6)` 按 `/sdcard/Music/mediacenter/images/<album>-<title>-<artist>.jpg` 拼路径：
 *    一旦歌手名含 `'/'`（如 `李圣杰/林隆璇`）就会建出无法删除的子目录，且一旦 `title` 随滚动歌词变化就会令封面失配闪烁。
 *
 * 本桥利用 `ecarx.launcher3` (`uid=1000`) 系统权限直接连接 `com.ecarx.xui.adaptapi.diminteraction.DimInteraction`：
 * - **零音频焦点干扰**：完全不调用 `MediaCenter.requestPlay`，绝不触发后台 `wecarflow` 3ms 反向暂停蓝牙；
 * - **封面稳固不闪**：按真实歌曲 `pkg|cleanTitle|cleanArtist` 生成纯 ASCII MD5 文件名落盘至
 *   `/sdcard/Music/mediacenter/images/neon_cover_<hash>.jpg`，在整首歌 6 字滑窗滚动期间锁定同一 `file://` URI；
 * - **原车音源礼让**：当原车收音机/原车多媒体处于活跃播放（`nativeSourcePlaying == true`）时立即静默停推。
 */
object OemDimClusterBridge {

    private const val DIM_CLASS = "com.ecarx.xui.adaptapi.diminteraction.DimInteraction"
    private const val CONNECTABLE_CLASS = "com.ecarx.xui.adaptapi.binder.IConnectable"
    private const val WATCHER_CLASS = "com.ecarx.xui.adaptapi.binder.IConnectable\$IConnectWatcher"
    private const val PLAYBACK_INFO_IFACE =
        "com.ecarx.xui.adaptapi.diminteraction.IMediaInteraction\$IPlaybackInfo"

    /** 使用 ONLINE(6) 模板以在 E03 全液晶仪表盘启用完整专辑封面 + 双行文本卡片渲染。 */
    private const val DIM_SOURCE_TYPE_ONLINE = 6
    private const val DIM_IMAGES_DIR = "/sdcard/Music/mediacenter/images"
    private const val COVER_PREFIX = "neon_cover_"
    private const val MAX_NEON_COVER_FILES = 16

    private data class DimState(
        val active: Boolean = false,
        val playing: Boolean = false,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val durationMs: Long = 0L,
        val positionMs: Long = 0L,
        val coverUri: Uri = Uri.EMPTY,
        val songIdentityKey: String = "",
    )

    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "cardesk-dim-cluster").apply { isDaemon = true }
    }

    @Volatile
    private var appCtx: Context? = null
    @Volatile
    private var dimInstance: Any? = null
    @Volatile
    private var mediaInteraction: Any? = null
    @Volatile
    private var playbackProxy: Any? = null
    @Volatile
    private var initAttempted: Boolean = false
    @Volatile
    private var nativeSourceActive: Boolean = false
    @Volatile
    private var state: DimState = DimState()

    private val coverFileUriCache = object : LinkedHashMap<String, Uri>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Uri>?): Boolean = size > 24
    }

    private var lastPushedFingerprint: String = ""

    fun setNativeSourcePlaying(playing: Boolean) {
        nativeSourceActive = playing
        if (playing) {
            lastPushedFingerprint = ""
        }
    }

    /** 将真实曲目封面落盘为 `DiServer` 可直读的无斜杠 `file:///sdcard/Music/mediacenter/images/neon_cover_<hash>.jpg`。 */
    fun cacheCoverForSong(context: Context, songIdentityKey: String, bitmap: Bitmap?) {
        if (songIdentityKey.isBlank() || bitmap == null || bitmap.isRecycled) return
        appCtx = context.applicationContext ?: context
        synchronized(coverFileUriCache) {
            if (coverFileUriCache.containsKey(songIdentityKey)) return
        }
        worker.execute {
            runCatching {
                val uri = writeDimCoverFile(songIdentityKey, bitmap) ?: return@execute
                synchronized(coverFileUriCache) {
                    coverFileUriCache[songIdentityKey] = uri
                }
                val cur = state
                if (cur.active && cur.songIdentityKey == songIdentityKey && cur.coverUri != uri) {
                    state = cur.copy(coverUri = uri)
                    pushToDimInternal(force = true)
                }
            }.onFailure {
                Logx.d(LogTags.CLUSTER, "写入仪表直通封面文件失败", "err" to (it.message ?: ""))
            }
        }
    }

    fun resolveCachedFileUri(songIdentityKey: String): String {
        if (songIdentityKey.isBlank()) return ""
        return synchronized(coverFileUriCache) {
            coverFileUriCache[songIdentityKey]?.toString().orEmpty()
        }
    }

    /**
     * 同步当前曲目与（可选的）仪表 6 字水平滑窗歌词覆盖层至全液晶仪表盘：
     * - 覆盖蓝牙音频与所有可桥接车机音乐源（`MediaBridgePolicy.isBridgeable`）：
     *   蓝牙音频绕过 `MediaCenter` 未 `requestPlay` 的权限拦截直接显示高清封面与滑窗歌词；
     *   车机音乐在 6 字水平滑窗期间也由本桥直接刷新 `DimInteraction`，避免 `MediaCenter` 每步按新歌词写盘导致封面闪烁；
     * - 原车自带音源（收音机 / 爱趣听原生活跃态）处于播放时（`nativeSourceActive == true`）立即静默礼让。
     */
    fun syncFromController(
        context: Context,
        track: TrackInfo?,
        overlay: ClusterLyricOverlay,
        enabled: Boolean,
    ) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        if (!enabled || nativeSourceActive) return
        val t = track ?: return
        if (!MediaBridgePolicy.isBridgeable(t.pkg)) return
        if (t.title.isBlank() || MediaText.isPlaceholderTrackTitle(t.title)) return

        val identityKey = BridgeArtwork.songKey(t.pkg, t.title, t.artist)
        val songSwitched = identityKey != state.songIdentityKey
        val bmp = t.artwork?.takeIf { !it.isRecycled }
        if (bmp != null) {
            cacheCoverForSong(ctx, identityKey, bmp)
        }

        val lyricActive = overlay.active && overlay.sourcePkg == t.pkg && overlay.primaryLine.isNotEmpty()
        val displayTitle = if (lyricActive) {
            overlay.primaryLine
        } else {
            t.title.trim()
        }
        val displayArtist = if (lyricActive && overlay.secondaryLine.isNotEmpty()) {
            overlay.secondaryLine
        } else {
            t.artist.trim()
        }

        val cachedUri = synchronized(coverFileUriCache) { coverFileUriCache[identityKey] } ?: Uri.EMPTY
        val next = DimState(
            active = true,
            playing = t.playing,
            title = displayTitle,
            artist = displayArtist,
            album = t.album.replace('/', ' ').trim(),
            durationMs = t.durationMs.coerceAtLeast(0L),
            positionMs = t.positionMs.coerceAtLeast(0L),
            coverUri = cachedUri,
            songIdentityKey = identityKey,
        )
        state = next
        worker.execute {
            pushToDimInternal(force = false)
        }
        // 车机音乐切歌首帧 MediaCenter 异步解码封面约 ~80ms 后会回调一次 DimInteraction，补一拍 +220ms 稳态重申确保锁定封面与首句歌词不被冲掉
        if (songSwitched && !MediaBridgePolicy.isRelayOnly(t.pkg)) {
            worker.schedule({
                if (state.songIdentityKey == identityKey) {
                    pushToDimInternal(force = true)
                }
            }, 220L, TimeUnit.MILLISECONDS)
        }
    }

    fun stop() {
        state = DimState()
        lastPushedFingerprint = ""
    }

    /**
     * 后台低优维护：清理原车 `DimImageLoader` 因歌名/歌手含 `'/'` 历史遗留的数百个空子目录，
     * 避免原车每次保存封面时空转遍历近千个目录项。
     */
    fun purgeLegacyBrokenSubdirs() {
        worker.execute {
            runCatching {
                val root = File(DIM_IMAGES_DIR)
                if (!root.exists() || !root.isDirectory) return@execute
                val entries = root.listFiles() ?: return@execute
                var removedDirs = 0
                for (entry in entries) {
                    if (entry.isDirectory) {
                        if (deleteDirSafe(entry, depth = 0)) {
                            removedDirs++
                        }
                    }
                }
                if (removedDirs > 0) {
                    Logx.i(LogTags.CLUSTER, "已清理原车媒体封面目录历史残留斜杠子目录", "removedDirs" to removedDirs)
                }
            }
        }
    }

    private fun deleteDirSafe(dir: File, depth: Int): Boolean {
        if (depth > 4) return false
        val children = dir.listFiles()
        if (children != null) {
            for (c in children) {
                if (c.isDirectory) {
                    deleteDirSafe(c, depth + 1)
                } else {
                    runCatching { c.delete() }
                }
            }
        }
        return runCatching { dir.delete() }.getOrDefault(false)
    }

    private fun writeDimCoverFile(songIdentityKey: String, bitmap: Bitmap): Uri? {
        val dir = File(DIM_IMAGES_DIR)
        if (!dir.exists() && !dir.mkdirs()) return null
        val hash = md5Hex12(songIdentityKey)
        val outFile = File(dir, "$COVER_PREFIX$hash.jpg")
        if (outFile.exists() && outFile.length() > 256L) {
            outFile.setLastModified(System.currentTimeMillis())
            return Uri.fromFile(outFile)
        }
        trimOldNeonCovers(dir)
        val scaled = if (bitmap.width > 320 || bitmap.height > 320) {
            runCatching { Bitmap.createScaledBitmap(bitmap, 300, 300, true) }.getOrDefault(bitmap)
        } else {
            bitmap
        }
        val tmpFile = File(dir, "$COVER_PREFIX$hash.tmp")
        FileOutputStream(tmpFile).use { fos ->
            scaled.compress(Bitmap.CompressFormat.JPEG, 88, fos)
            fos.flush()
        }
        if (scaled !== bitmap) {
            runCatching { scaled.recycle() }
        }
        if (outFile.exists()) runCatching { outFile.delete() }
        if (!tmpFile.renameTo(outFile)) {
            tmpFile.copyTo(outFile, overwrite = true)
            runCatching { tmpFile.delete() }
        }
        Logx.i(
            LogTags.CLUSTER,
            "蓝牙仪表直通封面已落盘",
            "key" to songIdentityKey,
            "file" to outFile.name,
            "bytes" to outFile.length(),
        )
        return Uri.fromFile(outFile)
    }

    private fun trimOldNeonCovers(dir: File) {
        val neonFiles = dir.listFiles { f -> f.isFile && f.name.startsWith(COVER_PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        if (neonFiles.size >= MAX_NEON_COVER_FILES) {
            for (old in neonFiles.drop(MAX_NEON_COVER_FILES - 1)) {
                runCatching { old.delete() }
            }
        }
    }

    private fun md5Hex12(input: String): String = runCatching {
        val bytes = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(12)
        for (i in 0 until minOf(6, bytes.size)) {
            sb.append(String.format("%02x", bytes[i].toInt() and 0xFF))
        }
        sb.toString()
    }.getOrElse { input.hashCode().toUInt().toString(16) }

    private fun ensureConnectedBlocking(): Any? {
        mediaInteraction?.let { return it }
        val ctx = appCtx ?: return null
        if (!initAttempted) {
            initAttempted = true
            runCatching {
                val dimCls = Class.forName(DIM_CLASS)
                val inst = dimCls.getMethod("create", Context::class.java).invoke(null, ctx) ?: return null
                dimInstance = inst
                val pIface = Class.forName(PLAYBACK_INFO_IFACE)
                playbackProxy = SafeProxy.create(
                    iface = pIface,
                    tag = LogTags.CLUSTER,
                    label = "NeonDimPlaybackInfo",
                ) { method, _ ->
                    val s = state
                    when (method.name) {
                        "getTitle" -> s.title
                        "getArtist" -> s.artist
                        "getAlbum" -> s.album
                        "getArtwork", "getPreviousArtwork", "getNextArtwork" ->
                            if (method.name == "getArtwork") s.coverUri else null
                        "getDuration" -> s.durationMs
                        "getSourceType" -> DIM_SOURCE_TYPE_ONLINE
                        "getPlaybackStatus" -> if (s.playing) 1 else 0
                        "getLoopMode", "getPlayingItemPositionInQueue", "getRadioMode" -> 0
                        "getCurrentLyricSentence", "getLyricContent", "getRadioFrequency", "getRadioStationName", "getUUID" -> ""
                        "getLyric" -> null
                        else -> defaultReturn(method.returnType)
                    }
                }
                val connectableCls = runCatching { Class.forName(CONNECTABLE_CLASS) }.getOrNull()
                if (connectableCls != null && connectableCls.isInstance(inst)) {
                    val watcherIface = Class.forName(WATCHER_CLASS)
                    val watcher = SafeProxy.create(
                        iface = watcherIface,
                        tag = LogTags.CLUSTER,
                        label = "NeonDimConnectWatcher",
                    ) { m, _ ->
                        when (m.name) {
                            "onConnected" -> {
                                worker.execute {
                                    bindMediaInteraction(inst)
                                    pushToDimInternal(force = true)
                                }
                                null
                            }
                            "onDisConnected" -> {
                                mediaInteraction = null
                                lastPushedFingerprint = ""
                                null
                            }
                            else -> null
                        }
                    }
                    connectableCls.getMethod("registerConnectWatcher", watcherIface).invoke(inst, watcher)
                    connectableCls.getMethod("connect").invoke(inst)
                }
                bindMediaInteraction(inst)
            }.onFailure {
                Logx.w(LogTags.CLUSTER, "初始化 DimInteraction 直通仪表通道失败", it)
            }
        } else {
            dimInstance?.let { bindMediaInteraction(it) }
        }
        return mediaInteraction
    }

    private fun bindMediaInteraction(inst: Any) {
        val mi = runCatching {
            inst.javaClass.getMethod("getMediaInteraction").invoke(inst)
        }.getOrNull()
        if (mi != null) {
            mediaInteraction = mi
        }
    }

    private fun pushToDimInternal(force: Boolean) {
        if (nativeSourceActive) return
        val s = state
        if (!s.active) return
        val mi = ensureConnectedBlocking() ?: return
        val proxy = playbackProxy ?: return
        val fp = "${s.playing}|${s.title}|${s.artist}|${s.durationMs}|${s.coverUri}"
        if (!force && fp == lastPushedFingerprint) return
        val ok = runCatching {
            val pIface = Class.forName(PLAYBACK_INFO_IFACE)
            runCatching {
                mi.javaClass.getMethod("updateCurrentSourceType", Int::class.javaPrimitiveType)
                    .invoke(mi, DIM_SOURCE_TYPE_ONLINE)
            }
            mi.javaClass.getMethod("updatePlaybackInfo", pIface).invoke(mi, proxy)
            runCatching {
                mi.javaClass.getMethod("updateCurrentProgress", Long::class.javaPrimitiveType)
                    .invoke(mi, s.positionMs)
            }
            true
        }.onFailure {
            Logx.d(LogTags.CLUSTER, "DimInteraction.updatePlaybackInfo 调用异常", "err" to (it.message ?: ""))
        }.getOrDefault(false)
        if (ok) {
            lastPushedFingerprint = fp
        }
    }

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        String::class.java -> ""
        else -> null
    }
}
