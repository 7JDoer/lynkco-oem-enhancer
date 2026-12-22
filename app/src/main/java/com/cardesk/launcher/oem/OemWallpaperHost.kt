package com.cardesk.launcher.oem

import android.content.Context
import android.content.res.Configuration
import android.graphics.Matrix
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
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.ui.widget.BackgroundView
import java.io.File

/**
 * 原车桌面壁纸承载层：挂在原厂 `ecarx.launcher3.Launcher` 根视图最底层。
 *
 * - 静态壁纸：复用 CarDesk [BackgroundView]（支持日夜主题渐变、精选云端/本地壁纸），
 *   彻底关闭昂贵毛玻璃模糊与像素亮度扫描（零冷启动卡顿、零逐帧 Bitmap 合成）；
 * - 底部 Dock 1px 建筑级收边线（[dockTopSeamView]）：沿 `CarNavigationBar` 顶边（`y = 943px`）绘制 1px 日夜自适应细线，
 *   消除日间浅色壁纸与实心底栏的糊边粘连感；
 * - 动态壁纸：保留 [TextureView] 静音循环兼容桩（默认关闭）。
 */
class OemWallpaperHost(context: Context) : FrameLayout(context) {

    private val prefs = Prefs(context.applicationContext)
    private val bgView = BackgroundView(context)
    private val videoView = TextureView(context).apply {
        visibility = View.GONE
    }
    /** 紧贴原厂实心底栏顶边（`y = 943px`）的 1px 日夜自适应细腻收边线（零 Bitmap 开销）。 */
    private val dockTopSeamView = View(context)
    private var insetNavHeightPx: Int = 0
    private var lastAppliedNight: Boolean? = null

    private var mediaPlayer: MediaPlayer? = null
    private var videoSurface: Surface? = null
    private var activeVideoPath: String? = null
    private var surfaceAvailable = false
    private var hostResumed = true
    private var wallpaperLoadGen = 0

    init {
        tag = TAG_WALLPAPER_HOST
        OemThemeConfig.ensureLoaded(context)
        val initialPal = OemGlassPalette.of(isNightMode())
        setBackgroundColor(initialPal.canvasBg)
        // 纯实心底栏架构：永久关闭玻璃模糊底图与像素亮度采样，彻底消除主线程同步模糊开销
        bgView.skipBackdropSampling = true
        bgView.skipGlassBlur = true
        addView(
            bgView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        addView(
            videoView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dockTopSeamView.setBackgroundColor(initialPal.border)
        addView(
            dockTopSeamView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1, Gravity.BOTTOM).apply {
                bottomMargin = navHeightPx()
            },
        )
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            val bottom = insets.systemWindowInsetBottom
            if (bottom > 0 && bottom != insetNavHeightPx) {
                insetNavHeightPx = bottom
                syncDockTopSeamLayout()
            }
            insets
        }
        syncDockTopSeamLayout()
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

    /** 原厂底栏实际高度（px）。 */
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

    private fun syncDockTopSeamLayout() {
        val navH = navHeightPx()
        if (OemTargetProfile.dockHeightDp <= 0f || navH <= 0) {
            if (dockTopSeamView.visibility != View.GONE) {
                dockTopSeamView.visibility = View.GONE
            }
            return
        }
        if (dockTopSeamView.visibility != View.VISIBLE) {
            dockTopSeamView.visibility = View.VISIBLE
        }
        val lp = dockTopSeamView.layoutParams as? LayoutParams
        if (lp != null && lp.bottomMargin != navH) {
            lp.bottomMargin = navH
            dockTopSeamView.layoutParams = lp
        }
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
        val glassPal = OemGlassPalette.of(night)
        setBackgroundColor(glassPal.canvasBg)
        dockTopSeamView.setBackgroundColor(glassPal.border)
        val pal = glassPal.toCorePalette()
        val cardPal = CardStyle.apply(
            base = pal,
            color = prefs.cardColor,
            opacity = prefs.cardOpacity,
            radius = prefs.cardRadius,
            dockOpacity = prefs.dockOpacity,
        )
        CardStyle.applyRadius(prefs.cardRadius)
        Skin.apply(cardPal, dialogPal = pal, dockOpacity = prefs.dockOpacity)

        bgView.skipBackdropSampling = true
        bgView.skipGlassBlur = true
        bgView.palette = pal
        bgView.wallpaper = prefs.wallpaper
        bgView.defaultDayNight = prefs.wallpaperDefaultDayNight && !prefs.wallpaperCustom
        val gen = ++wallpaperLoadGen
        if (prefs.wallpaperCustom && CustomWallpaper.has(context)) {
            val activeId = prefs.wallpaperCustomActiveId
            val cached = CustomWallpaper.cachedForMode(context, night, activeId)
            val usesNightAsset = activeId.isBlank() && CustomWallpaper.usesDedicatedNight(context, night)
            if (cached != null) {
                bgView.custom = true
                bgView.customUsesNightAsset = usesNightAsset
                bgView.customBitmap = cached
            } else {
                // 冷启动未命中内存缓存时，先以主题画布色瞬时首帧出图，再后台解码自定义壁纸，消除主线程 1.2s 卡顿
                bgView.custom = false
                bgView.customUsesNightAsset = false
                bgView.customBitmap = null
                bgView.defaultDayNight = true
                val appCtx = context.applicationContext
                Thread({
                    val bmp = runCatching {
                        CustomWallpaper.loadActiveForMode(appCtx, night, activeId)
                    }.getOrNull()
                    post {
                        if (gen != wallpaperLoadGen || !isAttachedToWindow) return@post
                        if (bmp != null && !bmp.isRecycled) {
                            bgView.defaultDayNight = false
                            bgView.customUsesNightAsset = usesNightAsset
                            bgView.customBitmap = bmp
                            bgView.custom = true
                            bgView.invalidate()
                        }
                    }
                }, "oem-wallpaper-decode").start()
            }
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
            if (videoView.visibility != View.GONE) videoView.visibility = View.GONE
            if (mediaPlayer != null) releasePlayer()
            bgView.videoPassthrough = false
        }
        bgView.invalidate()
        syncDockTopSeamLayout()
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
