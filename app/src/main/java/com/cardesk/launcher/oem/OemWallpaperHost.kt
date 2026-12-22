package com.cardesk.launcher.oem

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.util.Log
import android.view.Gravity
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.cardesk.launcher.core.CardStyle
import com.cardesk.launcher.core.CustomWallpaper
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Glass
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.ui.widget.BackgroundView
import java.io.File

/**
 * 原车桌面壁纸承载层：挂在原厂 `ecarx.launcher3.Launcher` 根视图最底层。
 *
 * - 静态壁纸：复用 CarDesk [BackgroundView]（支持默认日夜渐变、9 套内置预设壁纸、
 *   本地相册/在线导入的日间与夜间静态图片），同时为 [OemScenePageHost] 的毛玻璃卡片提供模糊底图；
 * - 动态壁纸：使用 [TextureView] + 静音循环 [MediaPlayer]（不占独立 SurfaceView 图层，
 *   与高德画中画的 `SurfaceView` 零 Z-order 冲突）。
 */
class OemWallpaperHost(context: Context) : FrameLayout(context) {

    private val prefs = Prefs(context.applicationContext)
    private val bgView = BackgroundView(context)
    private val videoView = TextureView(context).apply {
        visibility = View.GONE
    }
    private var insetNavHeightPx: Int = 0
    private var lastAppliedNight: Boolean? = null

    /**
     * 底部无缝羽化高斯模糊毛玻璃带（预合成位图缓存，零逐帧 saveLayer / DST_IN）：
     * - 仅在 RRO（`com.cardesk.oemdock.glass.overlay`）确认启用时显示，避免实心原厂底栏叠出假白/暗边显得 Dock 变高；
     * - 真实底栏高度优先取 WindowInsets / 系统 `navigation_bar_height`，兼容 160dpi/240dpi/720p；
     * - 顶部羽化带收窄至 `~28dp`（始终位于分页圆点下方，不侵入卡片区），日夜切换高度稳定无突兀白雾；
     * - 模糊底图 + 遮罩 + 羽化色罩在壁纸/日夜/高度变化时一次性预合成至低分缓存位图，每次 `onDraw` 仅 1 次 `drawBitmap`。
     */
    private val dockGlassStrip = object : View(context) {
        private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        }
        private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val srcRect = Rect()
        private val dstRect = RectF()
        private var cachedStripBmp: Bitmap? = null
        private var cachedBackdrop: Bitmap? = null
        private var cachedH = -1f
        private var cachedNavH = -1f
        private var cachedNight: Boolean? = null
        private var cachedOpacity = -1

        fun recycleCache() {
            cachedStripBmp?.let { if (!it.isRecycled) it.recycle() }
            cachedStripBmp = null
            cachedBackdrop = null
            cachedH = -1f
            cachedNavH = -1f
            cachedNight = null
            cachedOpacity = -1
        }

        private fun rebuildCacheIfNeeded(backdrop: Bitmap, h: Float, navH: Float, night: Boolean, dockOpacity: Int) {
            if (cachedStripBmp != null &&
                !cachedStripBmp!!.isRecycled &&
                cachedBackdrop === backdrop &&
                cachedH == h &&
                cachedNavH == navH &&
                cachedNight == night &&
                cachedOpacity == dockOpacity
            ) {
                return
            }
            cachedStripBmp?.let { if (!it.isRecycled) it.recycle() }
            cachedStripBmp = null

            val bmpW = backdrop.width.coerceAtLeast(1)
            val bmpH = (backdrop.height * (h / Design.H)).toInt().coerceIn(8, backdrop.height)
            val scale = (dockOpacity / 100f).coerceIn(0f, 1f)

            val out = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            if (scale > 0.001f) {
                srcRect.set(0, backdrop.height - bmpH, backdrop.width, backdrop.height)
                dstRect.set(0f, 0f, bmpW.toFloat(), bmpH.toFloat())
                c.drawBitmap(backdrop, srcRect, dstRect, bmpPaint)

                // 与 Cardesk 原版 Glass.featheredBlur() 完全一致的整段连续平滑羽化曲线
                maskPaint.shader = LinearGradient(
                    0f, 0f, 0f, bmpH.toFloat(),
                    IntArray(DockGlassStyle.MASK.size) { CardStyle.scaleAlpha(DockGlassStyle.MASK[it], scale) },
                    DockGlassStyle.STOPS,
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(0f, 0f, bmpW.toFloat(), bmpH.toFloat(), maskPaint)

                // 色罩：羽化段渐入，原厂底栏区域固定为最底一档（与应用内 Dock 底板同色）
                val featherFrac = ((h - navH) / h).coerceIn(0.05f, 0.95f)
                val tint = DockGlassStyle.tint(night, scale)
                tintPaint.shader = LinearGradient(
                    0f, 0f, 0f, bmpH.toFloat(),
                    intArrayOf(tint[0], tint[1], tint[2], tint[2]),
                    floatArrayOf(0f, featherFrac * 0.55f, featherFrac, 1f),
                    Shader.TileMode.CLAMP,
                )
                c.drawRect(0f, 0f, bmpW.toFloat(), bmpH.toFloat(), tintPaint)
            }

            cachedStripBmp = out
            cachedBackdrop = backdrop
            cachedH = h
            cachedNavH = navH
            cachedNight = night
            cachedOpacity = dockOpacity
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val navH = resolveNavHeightPx()
            val night = Skin.isNight

            val backdrop = Glass.backdrop
            if (backdrop != null && !backdrop.isRecycled && backdrop.width > 0 && backdrop.height > 0) {
                rebuildCacheIfNeeded(backdrop, h, navH, night, Skin.dockOpacity)
                val cached = cachedStripBmp
                if (cached != null && !cached.isRecycled) {
                    dstRect.set(0f, 0f, w, h)
                    canvas.drawBitmap(cached, null, dstRect, bmpPaint)
                }
            } else if (bgView.width > 0 && bgView.height > 0 && !prefs.videoWallpaperEnabled) {
                // 首帧尚未生成模糊底图时补触发一次异步刷新并安排重绘
                post {
                    bgView.refreshBackdrop()
                    invalidate()
                }
            }
        }
    }

    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var activeVideoPath: String? = null
    private var surfaceAvailable = false
    private var hostResumed = true

    init {
        tag = TAG_WALLPAPER_HOST
        setBackgroundColor(Color.BLACK)
        addView(
            bgView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        bgView.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            val nw = r - l
            val nh = b - t
            if (nw > 0 && nh > 0 && (nw != oldR - oldL || nh != oldB - oldT || Glass.backdrop == null)) {
                bgView.refreshBackdrop()
                dockGlassStrip.postInvalidate()
                postDelayed({ dockGlassStrip.invalidate() }, 250L)
            }
        }
        addView(
            videoView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        val initialH = (resolveNavHeightPx() + resolveFeatherHeightPx(resolveNavHeightPx()) + 0.5f).toInt().coerceAtLeast(1)
        addView(
            dockGlassStrip,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, initialH, Gravity.BOTTOM),
        )
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val bottom = insets.systemWindowInsetBottom
            if (bottom > 0 && bottom != insetNavHeightPx) {
                insetNavHeightPx = bottom
                syncDockGlassStripLayout()
            }
            insets
        }
        syncDockGlassStripLayout()
        videoView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                surfaceAvailable = true
                videoSurface?.release()
                videoSurface = Surface(surface)
                startOrUpdateVideo()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                applyCenterCropTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                surfaceAvailable = false
                releasePlayer()
                videoSurface?.release()
                videoSurface = null
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        refresh()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        requestApplyInsets()
    }

    /** 原厂底栏实际高度（px），供应用内 Dock 底板对齐。 */
    fun navHeightPx(): Int = (resolveNavHeightPx() + 0.5f).toInt()

    private fun resolveNavHeightPx(): Float {
        if (insetNavHeightPx > 0) return insetNavHeightPx.toFloat()
        val resId = resources.getIdentifier("navigation_bar_height", "dimen", "android")
        if (resId > 0) {
            val sysPx = resources.getDimensionPixelSize(resId)
            if (sysPx > 0) return sysPx.toFloat()
        }
        return (OemTargetProfile.dockHeightDp * resources.displayMetrics.density).coerceAtLeast(0f)
    }

    private fun resolveFeatherHeightPx(navH: Float): Float {
        if (navH <= 0f || !OemCardEnhancer.isDockGlassOverlayEnabled()) return 0f
        val designScale = (resources.displayMetrics.widthPixels / Design.W).coerceIn(0.6f, 1.5f)
        // E03 原厂底栏本身已有 137px（91dp@240dpi），若再叠 0.85×navH（116px）羽化带会拉高到 253px，
        // 视觉上让 Dock 栏异常变大并侵入底部卡片区；E03 收窄羽化带至 32px（总高 ~169px，与 820A 视觉一致）。
        if (OemTargetProfile.targetId == "e03") {
            return (32f * designScale).coerceAtLeast(20f)
        }
        val maxFeather = 96f * designScale
        return minOf(maxFeather, navH * 0.85f).coerceAtLeast(32f)
    }

    private fun syncDockGlassStripLayout() {
        val navH = resolveNavHeightPx()
        val rroOn = OemTargetProfile.dockHeightDp > 0f && OemCardEnhancer.isDockGlassOverlayEnabled() && navH > 0f
        if (!rroOn) {
            if (dockGlassStrip.visibility != View.GONE) {
                dockGlassStrip.visibility = View.GONE
            }
            return
        }
        val targetH = (navH + resolveFeatherHeightPx(navH) + 0.5f).toInt().coerceAtLeast(1)
        if (dockGlassStrip.visibility != View.VISIBLE) {
            dockGlassStrip.visibility = View.VISIBLE
        }
        val lp = dockGlassStrip.layoutParams as? LayoutParams
        if (lp != null && lp.height != targetH) {
            lp.height = targetH
            dockGlassStrip.layoutParams = lp
        }
        dockGlassStrip.invalidate()
    }

    fun refreshIfModeChanged() {
        val night = isNightMode()
        if (lastAppliedNight != night) {
            refresh()
        }
    }

    fun refresh() {
        val night = isNightMode()
        lastAppliedNight = night
        OemThemeConfig.ensureLoaded(context)
        val pal = OemGlassPalette.of(night).toCorePalette()
        val cardPal = CardStyle.apply(
            base = pal,
            color = prefs.cardColor,
            opacity = prefs.cardOpacity,
            radius = prefs.cardRadius,
            dockOpacity = prefs.dockOpacity,
        )
        CardStyle.applyRadius(prefs.cardRadius)
        Skin.apply(cardPal, dialogPal = pal, dockOpacity = prefs.dockOpacity)

        bgView.palette = pal
        bgView.wallpaper = prefs.wallpaper
        bgView.defaultDayNight = prefs.wallpaperDefaultDayNight && !prefs.wallpaperCustom
        if (prefs.wallpaperCustom && CustomWallpaper.has(context)) {
            val activeId = prefs.wallpaperCustomActiveId
            val bmp = CustomWallpaper.loadActiveForMode(context, night, activeId)
            bgView.custom = bmp != null
            bgView.customUsesNightAsset = activeId.isBlank() && CustomWallpaper.usesDedicatedNight(context, night)
            bgView.customBitmap = bmp
        } else {
            bgView.custom = false
            bgView.customUsesNightAsset = false
            bgView.customBitmap = null
        }

        val wantVideo = prefs.videoWallpaperEnabled && VideoWallpaper.has(context)
        if (wantVideo) {
            bgView.videoPassthrough = false
            videoView.visibility = View.VISIBLE
            startOrUpdateVideo()
        } else {
            videoView.visibility = View.GONE
            releasePlayer()
            bgView.videoPassthrough = false
        }
        if (bgView.width > 0 && bgView.height > 0) {
            bgView.refreshBackdrop()
        }
        bgView.invalidate()
        syncDockGlassStripLayout()
        postDelayed({
            val bdNow = Glass.backdrop
            if ((bdNow == null || bdNow.isRecycled) && bgView.width > 0 && bgView.height > 0) {
                bgView.refreshBackdrop()
            }
            syncDockGlassStripLayout()
            val bd = Glass.backdrop
            Logx.i(
                LogTags.HOME,
                "壁纸与Dock羽化刷新",
                "night" to night,
                "rroEnabled" to OemCardEnhancer.isDockGlassOverlayEnabled(),
                "navH" to resolveNavHeightPx().toInt(),
                "custom" to bgView.custom,
                "video" to wantVideo,
                "backdrop" to if (bd != null && !bd.isRecycled) "${bd.width}x${bd.height}" else "null",
                "stripH" to if (dockGlassStrip.visibility == View.VISIBLE) dockGlassStrip.height else 0,
            )
        }, 300L)
    }

    fun onHostResume() {
        hostResumed = true
        if (prefs.videoWallpaperEnabled && VideoWallpaper.has(context)) {
            videoView.visibility = View.VISIBLE
            val mp = mediaPlayer
            if (mp != null) {
                runCatching { if (!mp.isPlaying) mp.start() }
            } else {
                startOrUpdateVideo()
            }
        }
    }

    fun onHostPause() {
        hostResumed = false
        runCatching {
            mediaPlayer?.let { if (it.isPlaying) it.pause() }
        }
    }

    fun release() {
        dockGlassStrip.recycleCache()
        releasePlayer()
        videoSurface?.release()
        videoSurface = null
    }

    private fun startOrUpdateVideo() {
        if (!prefs.videoWallpaperEnabled || !VideoWallpaper.has(context)) {
            releasePlayer()
            return
        }
        if (!surfaceAvailable || videoSurface == null) return
        val file = resolveVideoFile() ?: run {
            releasePlayer()
            return
        }
        if (activeVideoPath == file.absolutePath && mediaPlayer != null) {
            if (hostResumed) runCatching { mediaPlayer?.start() }
            return
        }
        releasePlayer()
        runCatching {
            val mp = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setSurface(videoSurface)
                isLooping = true
                setVolume(0f, 0f)
                setOnVideoSizeChangedListener { _, _, _ -> applyCenterCropTransform() }
                setOnPreparedListener { player ->
                    applyCenterCropTransform()
                    if (hostResumed) player.start()
                }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "video wallpaper error: what=$what extra=$extra")
                    releasePlayer()
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
            activeVideoPath = file.absolutePath
            Log.i(TAG, "starting OEM video wallpaper: ${file.name}")
        }.onFailure {
            Log.w(TAG, "failed to start video wallpaper", it)
            releasePlayer()
        }
    }

    private fun applyCenterCropTransform() {
        val mp = mediaPlayer ?: return
        val vw = videoView.width.toFloat()
        val vh = videoView.height.toFloat()
        val mw = mp.videoWidth.toFloat()
        val mh = mp.videoHeight.toFloat()
        if (vw <= 0f || vh <= 0f || mw <= 0f || mh <= 0f) return
        val scaleX: Float
        val scaleY: Float
        val videoRatio = mw / mh
        val viewRatio = vw / vh
        if (videoRatio > viewRatio) {
            scaleX = videoRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / videoRatio
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        videoView.setTransform(m)
    }

    private fun releasePlayer() {
        activeVideoPath = null
        mediaPlayer?.let { mp ->
            runCatching { mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
    }

    private fun resolveVideoFile(): File? {
        val night = isNightMode()
        val target = VideoWallpaper.videoFile(context, night)
        if (target.exists() && target.length() > 0L) return target
        val fallback = VideoWallpaper.dayFile(context)
        return fallback.takeIf { it.exists() && it.length() > 0L }
    }

    private fun isNightMode(): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    companion object {
        private const val TAG = "OemWallpaperHost"
        const val TAG_WALLPAPER_HOST = "cardesk_oem_wallpaper_host"
    }
}
