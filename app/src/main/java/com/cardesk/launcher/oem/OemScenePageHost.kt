package com.cardesk.launcher.oem

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import com.cardesk.launcher.oem.widgets.OemLyricBottomCardsRow
import com.cardesk.launcher.oem.widgets.oemDpInt
import com.cardesk.launcher.oem.widgets.oemIsNight
import com.cardesk.launcher.core.CardLayout
import com.cardesk.launcher.core.CardStyle
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.HotspotController
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.WEATHER_KEY_CITY
import com.cardesk.launcher.core.WEATHER_KEY_DISTRICT
import com.cardesk.launcher.core.WEATHER_KEY_SKY
import com.cardesk.launcher.core.WEATHER_KEY_TEMP
import com.cardesk.launcher.core.WEATHER_PREFS_NAME
import com.cardesk.launcher.core.WeatherDesk
import com.cardesk.launcher.core.dock.DockBottomProbe
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.LyricLayout
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.core.nav.AmapDesktopGuide
import com.cardesk.launcher.core.nav.AmapTrafficLight
import com.cardesk.launcher.core.nav.NavGuideModel
import com.cardesk.launcher.ui.pages.ScenePage
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo
import kotlin.math.roundToInt

/**
 * 原车桌面「壁纸卡片页」宿主：直接移植 CarDesk 的完整 [ScenePage] 桌面卡片引擎
 * （快捷应用、媒体卡与歌词、快捷车控卡、胎压/续航/3D 车况卡、中央歌词、壁纸切换圆点、
 * 卡片拖动排序与样式透明度/圆角/配色），挂载为原厂 `Workspace` 的独立整屏页面。
 */
class OemScenePageHost(context: Context) : FrameLayout(context),
    MusicController.Listener,
    MusicController.ActionStateListener {

    private val prefs = Prefs(context.applicationContext)
    private val scenePage = ScenePage(context).apply {
        // -1 页隐藏旧版全套画布卡片与左上角重复悬浮导航胶囊，仅保留中央沉浸歌词与壁纸切换圆点，
        // 底部 1:2:1 三卡（导航 / 宽幅音乐+音源切换 / 快捷应用）由原生视图 [bottomCardsRow] 承载。
        hideAllCards = true
        showTopLeftGuideWhenHidden = false
    }
    private lateinit var bottomCardsRow: OemLyricBottomCardsRow
    private val mainHandler = Handler(Looper.getMainLooper())
    private var attached = false
    private var pageVisible = false
    private var dirtyWhileHidden = false
    private var hasBoundVehicleInfo = false
    private var navGuideSource: AmapDesktopGuide? = null
    private var navGuideRaw: AmapDesktopGuide.Guide? = null
    private var navLanesRaw: String? = null
    private var weatherDesk: WeatherDesk? = null
    private var lastFitKey: String = ""

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!attached || !pageVisible) return
            if (com.cardesk.launcher.core.HomeForeground.isOnScreen) {
                val hasNav = navGuideSource?.isNavigating() == true || navGuideSource?.cruise() != null
                if (hasNav) {
                    applyNavGuide()
                }
                if (hasNav || scenePage.mediaPlaying) {
                    scenePage.invalidate()
                }
                if (scenePage.mediaPlaying) {
                    bottomCardsRow.bindTrack(MusicController.get().track)
                }
            }
            mainHandler.postDelayed(this, 1000L)
        }
    }

    private var latestVehicleInfo: VehicleInfo = VehicleInfo()

    fun setPageVisible(visible: Boolean) {
        if (pageVisible == visible) return
        pageVisible = visible
        scenePage.setSceneVisible(visible)
        mainHandler.removeCallbacks(tickRunnable)
        if (visible && attached) {
            mainHandler.postDelayed(tickRunnable, 1000L)
        }
        if (visible && dirtyWhileHidden) {
            dirtyWhileHidden = false
            post {
                val vState = runCatching { VehicleController.state }.getOrNull()
                    ?: com.cardesk.launcher.vehicle.HvacState()
                scenePage.bind(latestVehicleInfo, vState, prefs.wallpaper)
                bottomCardsRow.bindVehicleInfo(latestVehicleInfo)
                bottomCardsRow.bindHvac(vState)
                bottomCardsRow.bindTrack(MusicController.get().track)
                scenePage.invalidate()
            }
        }
    }

    private val hvacObserver: (HvacState) -> Unit = { state ->
        if (!pageVisible) {
            dirtyWhileHidden = true
        } else {
            post {
                scenePage.bind(latestVehicleInfo, state, prefs.wallpaper)
                bottomCardsRow.bindHvac(state)
                scenePage.invalidate()
            }
        }
    }

    fun updateVehicleInfo(info: VehicleInfo) {
        if (hasBoundVehicleInfo && isSameVehicleDisplay(latestVehicleInfo, info)) return
        latestVehicleInfo = info
        hasBoundVehicleInfo = true
        if (!pageVisible) {
            dirtyWhileHidden = true
            return
        }
        post {
            scenePage.bind(info, VehicleController.state, prefs.wallpaper)
            bottomCardsRow.bindVehicleInfo(info)
            scenePage.invalidate()
        }
    }

    private fun isSameVehicleDisplay(a: VehicleInfo, b: VehicleInfo): Boolean =
        a.ambientTemp == b.ambientTemp &&
            a.rangeKm == b.rangeKm &&
            a.odometerKm == b.odometerKm &&
            a.speedKmh == b.speedKmh &&
            a.gear == b.gear &&
            a.driveModeLabel == b.driveModeLabel &&
            a.tires.contentEquals(b.tires) &&
            a.fuelPercent == b.fuelPercent &&
            a.fuelLiters == b.fuelLiters &&
            a.doorsAllClosed == b.doorsAllClosed &&
            a.doorsClosed == b.doorsClosed &&
            a.hoodClosed == b.hoodClosed &&
            a.trunkClosed == b.trunkClosed &&
            a.windowsAllClosed == b.windowsAllClosed &&
            ((a.windowsOpen == null && b.windowsOpen == null) ||
                (a.windowsOpen != null && b.windowsOpen != null && a.windowsOpen.contentEquals(b.windowsOpen))) &&
            a.avgFuelConsumption == b.avgFuelConsumption &&
            a.tripKm == b.tripKm &&
            a.tripDurationMs == b.tripDurationMs &&
            a.tripFuelConsumption == b.tripFuelConsumption &&
            a.trip1Km == b.trip1Km &&
            a.trip1DurationMin == b.trip1DurationMin &&
            a.trip1AvgFuel == b.trip1AvgFuel &&
            a.source == b.source

    init {
        // 严禁设置 String tag：OEM Workspace.mapOverItems() 会将 CellLayout 子 View 的 tag 强转为 ItemInfo。
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        clipToPadding = false
        scenePage.cardShadowEnabled = false
        addView(
            scenePage,
            LayoutParams(Design.W.toInt(), Design.H.toInt()),
        )
        bottomCardsRow = OemLyricBottomCardsRow(
            context = context,
            initialNight = oemIsNight(context),
            onPlayPause = { MusicController.get().playPause("歌词页底部媒体卡") },
            onPrev = { MusicController.get().previous() },
            onNext = { MusicController.get().next() },
            onFavoriteToggle = { MusicController.get().toggleFavorite() },
            onOpenMusic = { openMusicApp() },
            onSelectAudioSource = { slot -> handleAudioSourceSwitch(slot) },
            onLongPressCarSource = { cycleCarMusicPlayer() },
            onCarPlayArmPrompt = { toast("再点一次进入 CarPlay（3秒内）") },
            onOpenNav = { openAmapApp() },
            onNavQuickDest = { isCompany -> launchAmapQuickDestination(isCompany) },
            onLaunchApp = { pkg -> launchApp(pkg) },
            onEditQuickApps = {
                OemCardEnhancer.openEnhancedSettings(context, OemSettingsActivity.DIALOG_QUICK_APPS)
            },
        )
        addView(
            bottomCardsRow,
            LayoutParams(LayoutParams.MATCH_PARENT, oemDpInt(context, 232), Gravity.BOTTOM),
        )
        addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            fitScale()
        }
        wireSceneCallbacks()
    }

    private var lastReloadAtMs = 0L

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        (parent as? ViewGroup)?.let { p ->
            p.clipChildren = false
            p.clipToPadding = false
        }
        MusicController.get().addListener(this)
        MusicController.get().addActionStateListener(this)
        VehicleController.addObserver(hvacObserver)
        startNavGuideAndWeather()
        reloadStyleAndLayout()
        fitScale()
        mainHandler.removeCallbacks(tickRunnable)
        if (pageVisible) {
            mainHandler.postDelayed(tickRunnable, 1000L)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        if (::bottomCardsRow.isInitialized) {
            bottomCardsRow.applyTheme(oemIsNight(context))
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        attached = false
        mainHandler.removeCallbacks(tickRunnable)
        stopNavGuideAndWeather()
        MusicController.get().removeListener(this)
        MusicController.get().removeActionStateListener(this)
        VehicleController.removeObserver(hvacObserver)
    }

    private fun startNavGuideAndWeather() {
        // 1) 高德导航引导卡 & 巡航红绿灯数据源
        if (navGuideSource == null) {
            runCatching {
                val src = AmapDesktopGuide(
                    context.applicationContext,
                    object : AmapDesktopGuide.Listener {
                        override fun onGuide(guide: AmapDesktopGuide.Guide) {
                            navGuideRaw = guide
                            if (guide.lanes.isNotEmpty()) navLanesRaw = guide.lanes
                            post { applyNavGuide() }
                        }

                        override fun onLanes(raw: String) {
                            navLanesRaw = raw
                            post { applyNavGuide() }
                        }

                        override fun onTrafficLight(signal: AmapTrafficLight.Signal?) {
                            post { applyNavGuide() }
                        }

                        override fun onCruise() {
                            post { applyNavGuide() }
                        }

                        override fun onStopped() {
                            navGuideRaw = null
                            navLanesRaw = null
                            post { applyNavGuide() }
                        }

                        override fun onCityChanged(city: String) {
                            if (city.isNotBlank()) {
                                post {
                                    scenePage.weatherCity = city
                                    scenePage.invalidate()
                                }
                            }
                        }
                    },
                )
                src.start()
                navGuideSource = src
                Logx.i(LogTags.HOME, "首页导航引导卡广播监听已启动")
            }.onFailure {
                Logx.w(LogTags.HOME, "首页导航引导卡启动失败", it)
            }
        }
        // 2) 右上角天气数据源
        runCatching {
            val sp = context.applicationContext.getSharedPreferences(WEATHER_PREFS_NAME, Context.MODE_PRIVATE)
            val c = sp.getString(WEATHER_KEY_CITY, "").orEmpty()
            val d = sp.getString(WEATHER_KEY_DISTRICT, "").orEmpty()
            val s = sp.getString(WEATHER_KEY_SKY, "").orEmpty()
            val t = if (sp.contains(WEATHER_KEY_TEMP)) sp.getInt(WEATHER_KEY_TEMP, Int.MIN_VALUE) else Int.MIN_VALUE
            if (c.isNotBlank()) scenePage.weatherCity = c
            if (d.isNotBlank()) scenePage.weatherDistrict = d
            if (s.isNotBlank()) scenePage.weatherSky = s
            if (t != Int.MIN_VALUE) scenePage.weatherTemp = t
        }
        if (weatherDesk == null) {
            runCatching {
                weatherDesk = WeatherDesk(
                    context.applicationContext,
                    object : WeatherDesk.Listener {
                        override fun onWeather(city: String, district: String, sky: String, temp: Int?) {
                            post {
                                if (city.isNotBlank()) scenePage.weatherCity = city
                                if (district.isNotBlank()) scenePage.weatherDistrict = district
                                if (sky.isNotBlank()) scenePage.weatherSky = sky
                                if (temp != null) scenePage.weatherTemp = temp
                                scenePage.invalidate()
                            }
                        }
                    },
                ).also { it.start() }
            }.onFailure {
                Logx.w(LogTags.HOME, "首页天气服务启动失败", it)
            }
        }
    }

    private fun stopNavGuideAndWeather() {
        runCatching { navGuideSource?.stop() }
        navGuideSource = null
        runCatching { weatherDesk?.stop() }
        weatherDesk = null
    }

    private fun applyNavGuide() {
        val navigating = navGuideSource?.isNavigating() == true
        val guide = navGuideRaw
        val model = if (navigating && guide != null) {
            val lanes = guide.lanes.ifEmpty { navLanesRaw.orEmpty() }
            val light = navGuideSource?.trafficLight()
            NavGuideModel.build(
                icon = guide.icon,
                segmentMeters = guide.segmentMeters,
                currentRoad = guide.currentRoad,
                nextRoad = guide.nextRoad,
                remainSeconds = guide.remainSeconds,
                remainMeters = guide.remainMeters,
                lanesRaw = lanes,
                trafficLight = light,
            )
        } else {
            val cruise = navGuideSource?.cruise()
            if (cruise == null) {
                null
            } else {
                NavGuideModel.buildCruise(
                    icon = cruise.icon,
                    road = cruise.road,
                    lanesRaw = cruise.lanes,
                    lights = cruise.lights,
                )
            }
        }
        scenePage.setGuide(model)
        if (::bottomCardsRow.isInitialized) {
            bottomCardsRow.bindNavGuide(model)
        }
    }

    fun reloadStyleAndLayout(force: Boolean = false) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!force && lastReloadAtMs > 0L && now - lastReloadAtMs < 250L) return
        lastReloadAtMs = now
        val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        com.cardesk.launcher.oem.widgets.OemThemeConfig.ensureLoaded(context)
        val pal = com.cardesk.launcher.oem.widgets.OemGlassPalette.of(night).toCorePalette()
        val cardPal = CardStyle.apply(
            base = pal,
            color = prefs.cardColor,
            opacity = prefs.cardOpacity,
            radius = prefs.cardRadius,
            dockOpacity = prefs.dockOpacity,
        )
        CardStyle.applyRadius(prefs.cardRadius)
        Skin.apply(cardPal, dialogPal = pal, dockOpacity = prefs.dockOpacity)

        val layoutStore = CardLayout.PrefsStore(prefs)
        scenePage.layoutStore = layoutStore
        scenePage.cardLayout = CardLayout.normalize(layoutStore.load() ?: CardLayout.DEFAULT)
        scenePage.carModel = prefs.carModel
        scenePage.showCenterLyric = prefs.sceneLyricEnabled
        scenePage.lyricScale = prefs.sceneLyricScalePct / 100f
        scenePage.lyricLineGapScale = prefs.sceneLyricLineGapPct / 100f
        scenePage.lyricOffsetX = prefs.sceneLyricOffsetX.toFloat()
        scenePage.lyricOffsetY = prefs.sceneLyricOffsetY.toFloat()
        scenePage.lyricLayout = LyricLayout.fromKey(prefs.sceneLyricLayout)
        val ctrlStore = SceneQuickControls.PrefsStore(prefs)
        scenePage.quickControls = SceneQuickControls.normalize(ctrlStore.load())
        scenePage.refreshQuickControls()
        scenePage.refreshQuickApps()
        val vState = runCatching { VehicleController.state }.getOrNull()
            ?: com.cardesk.launcher.vehicle.HvacState()
        scenePage.bind(latestVehicleInfo, vState, prefs.wallpaper)
        bottomCardsRow.applyTheme(night, force = force)
        bottomCardsRow.refreshOrder()
        bottomCardsRow.refreshControls(force = true)
        bottomCardsRow.refreshApps(force = true)
        bottomCardsRow.bindVehicleInfo(latestVehicleInfo)
        bottomCardsRow.bindHvac(vState)
        bottomCardsRow.bindControlExtras(
            hotspotOn = HotspotController.isEnablingOrEnabled(context),
        )
        syncTrack(MusicController.get().track)
        scenePage.invalidate()
    }

    private fun fitScale() {
        // 原厂 CellLayout 可能给整页子容器注入顶部/左侧 padding（如 top=30），清零以避免底部卡片被切边
        if (paddingLeft != 0 || paddingTop != 0 || paddingRight != 0 || paddingBottom != 0) {
            setPadding(0, 0, 0, 0)
        }
        val w = (width - paddingLeft - paddingRight).toFloat()
        if (w <= 0f || height <= 0) return
        // ScenePage 底部 965..1080 原为 CarDesk 自带 Dock 预留区；
        // 按 965px 做严格 1:1 等比缩放并关闭卡片外阴影，彻底消除底部切断感与纵向压缩。
        val usableH = 965f
        // 底部卡片行不能超出宿主 bounds：原厂 CellLayout 只给 904 高，溢出的部分父容器不派发触摸。
        val h = minOf(CONTENT_HEIGHT.toFloat(), height * usableH / scenePage.contentBottom)
        val s = minOf(w / Design.W, h / usableH)
        // 画布按 1/s 反向放大，缩放后正好铺满宿主宽度；否则等比缩放会横向富余 (1-s)*w，
        // 居中后左右各多出一截空白，卡片离屏幕边缘就远了。
        val lp = scenePage.layoutParams
        val wantW = (Design.W / s).roundToInt()
        val wantH = (Design.H / s).roundToInt()
        if (lp.width != wantW || lp.height != wantH) {
            lp.width = wantW
            lp.height = wantH
            scenePage.requestLayout()
        }
        scenePage.pivotX = 0f
        scenePage.pivotY = 0f
        scenePage.scaleX = s
        scenePage.scaleY = s
        val shiftX = hostWindowX()
        scenePage.translationX = -scenePage.left.toFloat() - shiftX
        scenePage.translationY = -scenePage.top.toFloat()
        bottomCardsRow.updateHostMargins(width, height, resources.displayMetrics.widthPixels)
        val key = "$width x $height @ $shiftX"
        if (key != lastFitKey) {
            lastFitKey = key
            Logx.i(
                LogTags.HOME, "壁纸卡片页适配",
                "host" to "${width}x${height}",
                "hostWindowX" to shiftX,
                "windowW" to resources.displayMetrics.widthPixels,
                "scale" to s,
            )
        }
    }

    /**
     * 宿主自己在**窗口**里的 x 偏移。
     *
     * ## 为什么必须减掉它
     *
     * 画布按 `Design.W / s` 反向放大后，内容视觉宽度**恒等于 1920**，
     * 而 `pivotX = 0` 让它锚在宿主左上角。原厂 `CellLayout` 布局整页子容器时
     * 会把它往右推一段（E03 上约 42px），于是 1920 宽的内容整体右移，
     * 右侧的天气「°」与详情、胎压卡右缘、底部最右卡片全被屏幕右缘裁掉。
     *
     * 改成锚在**窗口**左上角：内容正好铺满 1920 宽的窗口。
     *
     * 只有宿主确实铺到窗口右缘（= 整屏页）才补偿；
     * 宿主被放进窄栏时偏移不是「CellLayout 的留白」，不能减。
     */
    private fun hostWindowX(): Float {
        val winW = resources.displayMetrics.widthPixels
        if (winW <= 0 || width <= 0) return 0f
        // 宿主已铺满整屏宽（如 820A 为 1920px）时页内无左右留白；
        // 绝不能拿 getLocationInWindow()[0] 当留白，否则场景页位于第 2 屏时会把跨页滚动的 +1920 扣掉导致整页移出屏幕。
        if (width >= winW) return 0f
        // E03 的 CellLayout 左右各留 ~45px 边距（host=1830, winW=1920），
        // 整页宿主按对称留白直接居中回推 (Design.W - width) / 2，不受 Workspace 横向滚动影响。
        if (width >= (winW * 0.85f).toInt()) {
            return (Design.W - width.toFloat()) / 2f
        }
        return 0f
    }

    private fun wireSceneCallbacks() {
        scenePage.onCardLayoutChanged = { slots ->
            CardLayout.PrefsStore(prefs).save(slots)
        }
        scenePage.onOpenDrawer = {
            runCatching {
                val intent = Intent().setComponent(ComponentName("ecarx.launcher3", "ecarx.launcher3.AppPane"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    val opts = android.app.ActivityOptions.makeBasic()
                    opts.launchDisplayId = android.view.Display.DEFAULT_DISPLAY
                    context.startActivity(intent, opts.toBundle())
                } else {
                    context.startActivity(intent)
                }
            }
        }
        scenePage.onOpenNav = {
            val pkgs = listOf("com.autonavi.amapautp.yh", "com.autonavi.amapauto", "com.autonavi.amapautolite")
            val hit = pkgs.firstOrNull { p ->
                runCatching { context.packageManager.getLaunchIntentForPackage(p) != null }.getOrDefault(false)
            }
            if (hit != null) launchApp(hit)
        }
        scenePage.onOpenMusic = { openMusicApp() }
        scenePage.onPlayPause = { MusicController.get().playPause("壁纸卡片页") }
        scenePage.onMediaNext = { MusicController.get().next() }
        scenePage.onMediaPrev = { MusicController.get().previous() }
        scenePage.onFavoriteToggle = { MusicController.get().toggleFavorite() }
        scenePage.onSeatHeat = { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true) }
        scenePage.onSeatVent = { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false) }
        scenePage.onMaxFan = { VehicleController.toggleMaxFan() }
        scenePage.onOpenVehicle = { OemCardEnhancer.openVehicleDetail(context) }
        scenePage.onOpenVehicleStatus = { OemCardEnhancer.openVehicleDetail(context) }
        scenePage.onOpenHvac = { OemCardEnhancer.openEnhancedSettings(context) }
        scenePage.onConfigureQuickApps = {
            OemCardEnhancer.openEnhancedSettings(context, OemSettingsActivity.DIALOG_QUICK_APPS)
        }
        scenePage.onConfigureQuickControls = {
            OemCardEnhancer.openEnhancedSettings(context, OemSettingsActivity.DIALOG_QUICK_CONTROLS)
        }
        scenePage.onQuickControl = { id -> executeQuickControl(id) }
        scenePage.onOpenApp = { pkg, _ -> launchApp(pkg) }
        scenePage.onWallpaperDot = { index ->
            prefs.wallpaper = index
            prefs.wallpaperCustom = false
            prefs.wallpaperCustomActiveId = ""
            prefs.wallpaperDefaultDayNight = false
            prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
    }

    override fun onMediaChanged(track: TrackInfo?) {
        post { syncTrack(track) }
    }

    override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) {
        post {
            if (timeline != null && !timeline.isEmpty) {
                if (index in timeline.lines.indices) {
                    scenePage.setLyricWindow(timeline.lines.map { it.text }, index)
                    scenePage.lyricWipe = wipe
                    val line = timeline.lines[index]
                    // 行尾：正常取下一行起点；下一行隔得很远（间奏）时按阅读速度收尾，
                    // 否则逐字填充会在间奏里慢悠悠地爬完一整句（folia: estimateLrcLineEndTime）。
                    // 同一句挂多个时间戳时下一行起点会相等，那种行按末行处理。
                    val nextStart = timeline.lines.getOrNull(index + 1)?.timeMs?.takeIf { it > line.timeMs }
                    val lineEnd = com.cardesk.launcher.core.media.FoliaLyricTiming.estimateLineEndMs(
                        line.text, line.timeMs, nextStart,
                    )
                    scenePage.setLyricTiming(
                        words = line.words,
                        lineStartMs = line.timeMs,
                        lineEndMs = lineEnd,
                        positionMs = MusicController.get().track?.positionMs ?: line.timeMs,
                        lineStarts = timeline.lines.map { it.timeMs },
                        lineIndex = index,
                    )
                } else {
                    scenePage.setLyricWindow(emptyList(), -1)
                    scenePage.lyricPrev = ""
                    scenePage.lyricCurrent = timeline.lines[0].text
                    scenePage.lyricNext = timeline.lines.getOrNull(1)?.text ?: ""
                    scenePage.lyricWipe = 0f
                    scenePage.clearLyricLineIndex()
                }
            } else {
                scenePage.setLyricWindow(emptyList(), -1)
                scenePage.lyricPrev = ""
                scenePage.lyricCurrent = MusicController.get().lyricState
                scenePage.lyricNext = ""
                scenePage.lyricWipe = 0f
                scenePage.clearLyricLineIndex()
            }
            scenePage.invalidate()
        }
    }

    override fun onActionStateChanged(
        favorite: MediaActions.FavoriteState,
        playMode: MediaActions.PlayModeState,
    ) {
        post {
            scenePage.favoriteState = favorite
            bottomCardsRow.bindFavorite(favorite)
            scenePage.invalidate()
        }
    }

    private fun syncTrack(track: TrackInfo?) {
        bottomCardsRow.bindTrack(track)
        if (track == null || track.title.isBlank()) {
            scenePage.mediaTitle = "暂无播放"
            scenePage.mediaArtist = ""
            scenePage.mediaPlaying = false
            scenePage.mediaArtwork = null
            scenePage.mediaPositionMs = 0L
            scenePage.mediaDurationMs = 0L
            scenePage.mediaSource = "通用音乐"
            scenePage.mediaSourceId = "generic"
            scenePage.invalidate()
            return
        }
        scenePage.mediaTitle = track.title
        scenePage.mediaArtist = track.artist
        scenePage.mediaPlaying = track.playing
        scenePage.mediaArtwork = track.artwork?.takeIf { !it.isRecycled }
        scenePage.mediaPositionMs = track.positionMs
        scenePage.mediaDurationMs = track.durationMs
        scenePage.musicPackage = track.pkg
        scenePage.mediaSource = MediaSources.labelForPackage(track.pkg)
        scenePage.mediaSourceId = MediaSources.idForPackage(track.pkg)
        scenePage.invalidate()
    }

    /** 执行桌面「快捷车控」卡片里的任意一键车控动作（共 18 项）。 */
    private fun executeQuickControl(id: String) {
        when (id) {
            SceneQuickControls.SEAT_HEAT_DRIVER -> VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true)
            SceneQuickControls.SEAT_VENT_DRIVER -> VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false)
            SceneQuickControls.SEAT_HEAT_PASSENGER -> VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, true)
            SceneQuickControls.SEAT_VENT_PASSENGER -> VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, false)
            SceneQuickControls.MAX_FAN -> VehicleController.toggleMaxFan()
            SceneQuickControls.HVAC_POWER -> VehicleController.togglePower()
            SceneQuickControls.HVAC_AC -> VehicleController.toggleAc()
            SceneQuickControls.HVAC_AUTO -> VehicleController.toggleAuto()
            SceneQuickControls.HVAC_CIRC -> VehicleController.toggleCirculation()
            SceneQuickControls.DEFROST_FRONT -> VehicleController.toggleDefrostFront()
            SceneQuickControls.DEFROST_REAR -> VehicleController.toggleDefrostRear()
            SceneQuickControls.HVAC_SYNC -> VehicleController.toggleSync()
            SceneQuickControls.WINDOWS_CLOSE -> {
                val handled = runCatching { VehicleController.gateway.setWindowsOpen(false) }.getOrDefault(false)
                if (handled) {
                    toast("已关闭四扇车窗")
                } else {
                    OemWindowController.setWindowsClosedAsync(context, closed = true) { ok ->
                        toast(if (ok) "已发送一键关窗" else "车窗控制通道不可用")
                    }
                }
            }
            SceneQuickControls.WINDOWS_OPEN -> {
                val handled = runCatching { VehicleController.gateway.setWindowsOpen(true) }.getOrDefault(false)
                if (handled) {
                    toast("已打开四扇车窗透气")
                } else {
                    OemWindowController.setWindowsClosedAsync(context, closed = false) { ok ->
                        toast(if (ok) "已发送一键透气" else "车窗控制通道不可用")
                    }
                }
            }
            SceneQuickControls.DRIVE_MODE_CYCLE -> {
                val supported = VehicleController.supportedDriveModes(latestVehicleInfo.driveModeRaw)
                if (supported.isEmpty()) {
                    toast("当前无可用驾驶模式")
                    return
                }
                val curNorm = latestVehicleInfo.driveModeRaw?.let { DriveMode.normalizeModeId(it) }
                val curIdx = supported.indexOfFirst { DriveMode.normalizeModeId(it) == curNorm }
                VehicleController.setDriveMode(supported[(curIdx + 1) % supported.size]) { ok, msg ->
                    toast(msg)
                }
            }
            SceneQuickControls.HOTSPOT_TOGGLE -> {
                val target = !HotspotController.isEnablingOrEnabled(context)
                HotspotController.setEnabledAsync(context, target, "桌面快捷车控") { res ->
                    val on = HotspotController.isEnablingOrEnabled(context)
                    scenePage.quickHotspotOn = on
                    post { bottomCardsRow.bindControlExtras(hotspotOn = on) }
                    toast(res.message)
                }
            }
        }
        bottomCardsRow.bindHvac(VehicleController.state)
        scenePage.invalidate()
    }

    private fun toast(msg: String) {
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    private fun openAmapApp() {
        val pkgs = listOf("com.autonavi.amapauto", "com.autonavi.amapautp.yh", "com.autonavi.amapautolite")
        val hit = pkgs.firstOrNull { p ->
            runCatching { context.packageManager.getLaunchIntentForPackage(p) != null }.getOrDefault(false)
        }
        if (hit != null) {
            launchApp(hit)
        } else {
            toast("未检测到高德地图车机版")
        }
    }

    private fun launchAmapQuickDestination(isCompany: Boolean) {
        val destLabel = if (isCompany) "去公司" else "回家"
        runCatching {
            val intent = Intent("AUTONAVI_STANDARD_BROADCAST_RECV").apply {
                putExtra("KEY_TYPE", 10040)
                putExtra("DEST", if (isCompany) 1 else 0)
                putExtra("IS_START_NAVI", 0)
                putExtra("SOURCE_APP", "Neon")
            }
            context.sendBroadcast(intent)
        }
        openAmapApp()
        toast("已发送「$destLabel」导航指令")
    }

    private fun installedCarMusicSources(): List<Triple<String, String, String>> {
        val candidates = listOf(
            Triple("qq", "QQ音乐", "com.tencent.qqmusiccar"),
            Triple("kugou", "酷狗", "com.kugou.android.auto"),
            Triple("netease", "网易云", "com.netease.cloudmusic.iot"),
            Triple("kuwo", "酷我", "cn.kuwo.kwmusiccar"),
            Triple("soda", "汽水", "com.luna.music.car"),
        )
        val pm = context.packageManager
        val installed = candidates.filter { (_, _, pkg) ->
            runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
        }
        return installed.ifEmpty { listOf(candidates.first()) }
    }

    private fun resolvePreferredCarMusic(): Triple<String, String, String> {
        val list = installedCarMusicSources()
        val savedId = prefs.defaultMusicSource.ifBlank { prefs.musicSource }
        return list.firstOrNull { it.first == savedId } ?: list.first()
    }

    private fun handleAudioSourceSwitch(slot: OemLyricBottomCardsRow.AudioSourceSlot) {
        when (slot) {
            OemLyricBottomCardsRow.AudioSourceSlot.CAR -> {
                val (srcId, shortLabel, pkg) = resolvePreferredCarMusic()
                prefs.musicSource = srcId
                prefs.defaultMusicSource = srcId
                // 仅暂停其他会话并锁定车机播放器，不自动开播
                MusicController.get().selectCarMusicSourceStandby(srcId, pkg)
                bottomCardsRow.setActiveAudioSlot(OemLyricBottomCardsRow.AudioSourceSlot.CAR, shortLabel)
                toast("已切至车机音源（$shortLabel · 待机）")
            }
            OemLyricBottomCardsRow.AudioSourceSlot.BLUETOOTH -> {
                prefs.musicSource = MediaSources.BLUETOOTH_ID
                val hasBtSession = MusicController.get().selectBluetoothSource(context)
                bottomCardsRow.setActiveAudioSlot(OemLyricBottomCardsRow.AudioSourceSlot.BLUETOOTH)
                toast(
                    if (hasBtSession) "已切至蓝牙音源"
                    else "正在唤起原车蓝牙音乐…",
                )
            }
            OemLyricBottomCardsRow.AudioSourceSlot.CARPLAY -> {
                MusicController.get().pauseAllForExternalAudio("CarPlay / EasyPlay 切换")
                bottomCardsRow.setActiveAudioSlot(OemLyricBottomCardsRow.AudioSourceSlot.CARPLAY)
                val easyPlayPkg = OemLyricBottomCardsRow.EASYPLAY_PKG
                val hasEasyPlay = runCatching {
                    context.packageManager.getLaunchIntentForPackage(easyPlayPkg) != null
                }.getOrDefault(false)
                if (hasEasyPlay) {
                    launchApp(easyPlayPkg)
                } else {
                    toast("未检测到 EasyPlay，请先安装")
                }
            }
        }
    }

    private fun cycleCarMusicPlayer() {
        val list = installedCarMusicSources()
        if (list.size <= 1) {
            val (_, label, _) = list.first()
            toast("当前车机已装播放器：$label")
            return
        }
        val cur = resolvePreferredCarMusic()
        val curIdx = list.indexOfFirst { it.first == cur.first }.coerceAtLeast(0)
        val next = list[(curIdx + 1) % list.size]
        prefs.musicSource = next.first
        prefs.defaultMusicSource = next.first
        MusicController.get().selectCarMusicSourceStandby(next.first, next.third)
        bottomCardsRow.setActiveAudioSlot(OemLyricBottomCardsRow.AudioSourceSlot.CAR, next.second)
        toast("车机默认音源已切至：${next.second}（待机）")
    }

    private fun openMusicApp() {
        val fallbackPkg = listOfNotNull(
            MediaSources.PRIMARY_PACKAGES[prefs.musicSource],
            MediaSources.PRIMARY_PACKAGES[prefs.defaultMusicSource],
            "com.tencent.qqmusiccar",
        ).firstOrNull { p ->
            runCatching { context.packageManager.getLaunchIntentForPackage(p) != null }.getOrDefault(false)
        } ?: "com.tencent.qqmusiccar"
        val pkg = MusicController.get().track?.pkg?.takeIf { it.isNotBlank() && it != "com.android.bluetooth" } ?: fallbackPkg
        launchApp(pkg)
    }

    private fun launchApp(pkg: String) {
        if (com.cardesk.launcher.core.SceneQuickApps.isVirtualShortcut(pkg)) {
            if (pkg == com.cardesk.launcher.core.SceneQuickApps.SHORTCUT_BLUETOOTH) {
                OemCardEnhancer.openBluetoothSettings(context)
            }
            return
        }
        runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    companion object {
        const val TAG_SCENE_PAGE_HOST = "cardesk_oem_scene_page_host"

        /**
         * 内容区目标高度（px）= Dock 顶边再减去原厂自己留的 64px 间隙。
         *
         * 原厂 `CellLayout` 只给宿主 904 高（按 cell 几何 `layout()`，改测量值或 `LayoutParams` 都被重算），
         * Dock 降低后不会跟着变，所以缩放必须按这个目标值算，释放出来的空间才会真正回到内容区。
         * 宿主与 `CellLayout` 都已关闭裁剪，超出的那 16px 能正常绘制。
         */
        val CONTENT_HEIGHT: Int = Design.H.toInt() - DockBottomProbe.DESIGN_BAR_HEIGHT - 64
    }
}
