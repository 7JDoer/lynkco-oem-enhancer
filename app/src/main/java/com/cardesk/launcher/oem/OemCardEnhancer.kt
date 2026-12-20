package com.cardesk.launcher.oem

import android.app.Activity
import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentCallbacks
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.database.sqlite.SQLiteDatabase
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.TouchDelegate
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.AutomationEngine
import com.cardesk.launcher.core.CustomWallpaper
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.DoorAlert
import com.cardesk.launcher.core.HomeForeground
import com.cardesk.launcher.core.OemRecentsSuppressor
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Permissions
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.TaskScheduler
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.core.WallpaperCarousel
import com.cardesk.launcher.core.Wallpapers
import com.cardesk.launcher.core.ambient.AdaptapiAmbientLightApi
import com.cardesk.launcher.core.ambient.AmbientLightController
import com.cardesk.launcher.core.car3d.Car3dAssets
import com.cardesk.launcher.core.car3d.CarModelAutoSync
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaAppLauncher
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.oem.widgets.OemAmapPipCard
import com.cardesk.launcher.oem.widgets.OemCabinControlWidgetCard
import com.cardesk.launcher.oem.widgets.OemCarLinkFusionCard
import com.cardesk.launcher.oem.widgets.OemClockWeatherCard
import com.cardesk.launcher.oem.widgets.OemEqBarsView
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.OemIcon
import com.cardesk.launcher.oem.widgets.OemIconView
import com.cardesk.launcher.oem.widgets.OemPillProgressBar
import com.cardesk.launcher.oem.widgets.OemQuickAppsCard
import com.cardesk.launcher.oem.widgets.OemQuickControlCard
import com.cardesk.launcher.oem.widgets.OemRangeEnergyWidgetCard
import com.cardesk.launcher.oem.widgets.OemVehicleStateWidgetCard
import com.cardesk.launcher.oem.widgets.OemWidgetKind
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemDpInt
import com.cardesk.launcher.oem.widgets.oemIsNight
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.core.update.R2Release
import com.cardesk.launcher.core.update.UpdateStartupCheck
import com.cardesk.launcher.ui.OemKeyRegistry
import com.cardesk.launcher.ui.dialogs.DoorAlertDialog
import com.cardesk.launcher.ui.dialogs.UpdateAvailableDialog
import com.cardesk.launcher.ui.dialogs.UpdateDialog
import com.cardesk.launcher.ui.embed.HostTaskMigration
import com.cardesk.launcher.ui.pages.VehiclePage
import com.cardesk.launcher.ui.pip.PipDividerView
import com.cardesk.launcher.ui.pip.PipRatioStore
import com.cardesk.launcher.ui.pip.PipSurface
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.IssAutoStart
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo
import com.cardesk.launcher.vehicle.VehicleSignalSampler
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 方案 A：原车桌面（`ecarx.launcher3`）定点增强宿主。
 *
 * 保留 100% 原厂领克桌面 UI、原厂底部空调栏与 `:appsvr` 系统服务：
 * 1. 第 1 屏左侧 2 列（`ecarx.naviservice` 槽位）：`1220×830` 真·高德画中画（复用 [PipSurface]）；
 * 2. 第 1 屏右下槽位（`ecarx.calendar` 槽位）：媒体播放卡（封面、歌名/歌手/来源、实时双行歌词、进度条、收藏/上曲/播停/下曲/模式，复用 [MusicController]）；
 * 3. 第 2 屏左侧整列（`ecarx.membercenter` 槽位）：快捷车控增强卡（主/副驾座椅加热通风、最大风挡、空调电源、前后除霜、A/C、内外循环，复用 [VehicleController]）；
 * 4. 后台随原厂桌面同启启停自动控制（[IssAutoStart]）。
 */
object OemCardEnhancer {

    private const val TAG = "OemCardEnhancer"
    private const val TAG_PIP_OVERLAY = "cardesk_oem_pip_overlay"
    private const val TAG_VEHICLE_OVERLAY = "cardesk_oem_vehicle_overlay"
    private const val OEM_MIN_SPLIT_RATIO = 0.42f
    private const val OEM_MAX_SPLIT_RATIO = 0.78f

    private val mainHandler = Handler(Looper.getMainLooper())
    private var backendStarted = false
    @Volatile
    private var ambientStarted = false

    /** 后端启动时记下的应用上下文（壁纸轮播心跳等无 Activity 的定时任务用）。 */
    @Volatile
    private var backendContext: Context? = null

    /** 距上次切壁纸过了多久（毫秒）。 */
    private var wallpaperSwitchedAtMs = 0L
    private var launcherActivityRef: WeakReference<Activity>? = null
    private var activePipRef: WeakReference<PipSurface>? = null
    private var activeLibraryPipCardRef: WeakReference<OemAmapPipCard>? = null
    private var activeMediaCardRef: WeakReference<OemMediaCard>? = null
    private var activeVehicleCardRef: WeakReference<OemQuickControlCard>? = null
    private var activeWallpaperRef: WeakReference<OemWallpaperHost>? = null
    private var activeScenePageRef: WeakReference<OemScenePageHost>? = null
    private var activeVehiclePageRef: WeakReference<VehiclePage>? = null
    private var activeDoorAlertRef: WeakReference<DoorAlertDialog>? = null
    private var activeUpdateDialogRef: WeakReference<View>? = null
    private var pendingUpdateCheck: Runnable? = null
    private var doorAlertDismissed: Boolean = false
    private var lastDoorSignature: String? = null
    private var activePipPkg: String? = null
    private var pendingResumeWake: Runnable? = null
    private var pendingSceneMount: Runnable? = null
    private var pendingPipSceneRetry: Runnable? = null
    private var pipSceneRetryCount: Int = 0
    private var sceneMountAttempt: Int = 0
    private var pendingSplitPageMount: Runnable? = null
    private var pendingLocationSync: Runnable? = null
    private var pendingEditExitSync: Runnable? = null
    private var pendingWindowBgClear: Runnable? = null
    @Volatile
    private var dockRroEnabled: Boolean = false
    @Volatile
    private var dockRroInstalled: Boolean = false
    @Volatile
    private var dockRroDesiredActive: Boolean = true
    @Volatile
    private var systemUiPluginActive: Boolean = false
    private var workspaceInEditMode: Boolean = false

    fun isDockGlassOverlayEnabled(): Boolean =
        if (OemTargetProfile.usesNativeSystemUiPlugin) systemUiPluginActive else dockRroEnabled

    /** 一键插件安装完成后立即同步 Dock 插件/RRO 状态并刷新桌面毛玻璃与底栏透明态。 */
    @JvmStatic
    fun refreshDockOverlayState(appCtx: Context) {
        if (OemTargetProfile.usesNativeSystemUiPlugin) {
            val pkg = OemTargetProfile.systemUiPluginPkg
            val targetVer = OemTargetProfile.systemUiPluginVersion
            val ver = runCatching {
                @Suppress("DEPRECATION")
                appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
            }.getOrDefault(0)
            systemUiPluginActive = targetVer > 0 && ver >= targetVer
            dockRroInstalled = false
            dockRroEnabled = false
            mainHandler.post {
                activeWallpaperRef?.get()?.refresh()
                notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen)
                mainHandler.postDelayed({ notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen) }, 1800L)
                mainHandler.postDelayed({ notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen) }, 4000L)
            }
            return
        }
        val pkg = OemTargetProfile.dockRroPkg
        val targetVer = OemTargetProfile.dockRroVersion
        if (pkg.isBlank()) return
        val ver = runCatching {
            @Suppress("DEPRECATION")
            appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
        }.getOrDefault(0)
        val enabled = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: return@runCatching false
            val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
            val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching false
            val infoObj = om.javaClass.getMethod("getOverlayInfo", String::class.java, Int::class.javaPrimitiveType)
                .invoke(om, pkg, 0) ?: return@runCatching false
            (runCatching { infoObj.javaClass.getMethod("isEnabled").invoke(infoObj) as? Boolean }.getOrNull())
                ?: infoObj.toString().contains("STATE_ENABLED")
        }.getOrDefault(false)
        dockRroInstalled = ver >= targetVer
        dockRroEnabled = ver >= targetVer && enabled
        mainHandler.post {
            activeWallpaperRef?.get()?.refresh()
            if (dockRroEnabled) appDockBackdrop.ensureBelowNavBar()
        }
    }

    private const val PREFS_OEM_DOCK = "cardesk_oem_dock"
    private const val KEY_DOCK_RRO_PENDING_SYSUI_PID = "rro_pending_sysui_pid"
    private const val KEY_DOCK_HIDE_DRAWER_PENDING_TOKEN = "rro_hide_drawer_pending_token"
    private const val ACTION_DOCK_BG_STATE = "com.cardesk.oemdock.DOCK_BG_STATE"
    private const val EXTRA_HOME_FOREGROUND = "home_foreground"
    private const val EXTRA_CARDESK_DOCK_HOME = "cardesk_dock_home"
    private val LEGACY_820A_RRO_PKGS = listOf("com.cardesk.oemdock.glass.overlay")
    private const val VEHICLE_PAGE_SCREEN_ID = 9000L
    private const val SCENE_PAGE_SCREEN_ID = 9001L
    private const val SPLIT_HOME_SCREEN_ID = 9002L

    /**
     * 原车导航卡（`ecarx.naviservice`）所在屏 id。
     *
     * [NAV_SPLIT_SCREEN_ID_UNSET] 表示「尚未绑定」。桌面 Activity 被原车日夜切换重建后
     * 必须复位：否则上一次残留的 [SPLIT_HOME_SCREEN_ID] 会让 [onBindAppWidget] 的导航分支
     * 整条被跳过，表现为重建后导航页没有高德画中画。
     */
    private const val NAV_SPLIT_SCREEN_ID_UNSET = -1L

    /** 场景页补挂重试次数上限（超过后放行画中画自拉起，避免画中画永远停在占位态）。 */
    private const val MAX_PIP_SCENE_RETRY = 6

    /** 场景页挂载失败后的重试次数上限与间隔。 */
    private const val MAX_SCENE_MOUNT_ATTEMPT = 16
    private const val SCENE_MOUNT_RETRY_DELAY_MS = 300L

    /** 原厂 Dock 行可见性轮询间隔（毫秒）。 */
    private const val DOCK_ROW_POLL_MS = 600L
    private const val VEHICLE_SIGNAL_UI_POLL_MS = 2000L
    private const val WALLPAPER_CAROUSEL_POLL_MS = 5000L
    private var cachedAppPaneId: Int = -1
    private var cachedHotseatId: Int = -1
    private var cachedAppPaneRef: WeakReference<View>? = null
    private var cachedHotseatRef: WeakReference<View>? = null

    private var navSplitScreenId: Long = NAV_SPLIT_SCREEN_ID_UNSET
    private var navPipCellX: Int = -1
    private var initialDefaultPageApplied: Boolean = false
    /** 严格单实例表：每种自研卡片在工作区仅允许存在 1 个宿主实例。 */
    private val activeCustomHostByKind = HashMap<OemWidgetKind, WeakReference<AppWidgetHostView>>()
    private const val PREF_FILE_OEM_WIDGET = "cardesk_oem_widget_prefs"
    private const val PREF_AMAP_PIP_SPAN_X = "oem_amap_pip_span_x"
    private const val PREF_VEHICLE_SCREEN_SEEDED = "oem_vehicle_screen_seeded_v1"
    private const val PREF_VEHICLE_SCREEN_ID = "oem_vehicle_screen_id"
    private const val OEM_APPWIDGET_HOST_ID = 1024

    private val vehicleInfoListeners = CopyOnWriteArraySet<(VehicleInfo) -> Unit>()
    @Volatile
    private var latestVehicleInfo: VehicleInfo = VehicleInfo()

    fun latestVehicleInfoSnapshot(): VehicleInfo {
        val snap = runCatching { VehicleSignalSampler.snapshot() }.getOrNull()
        if (snap != null) latestVehicleInfo = snap
        return latestVehicleInfo
    }

    fun addVehicleInfoListener(listener: (VehicleInfo) -> Unit) {
        vehicleInfoListeners.add(listener)
    }

    fun removeVehicleInfoListener(listener: (VehicleInfo) -> Unit) {
        vehicleInfoListeners.remove(listener)
    }

    private fun readSeededVehicleScreenId(ctx: Context?): Long {
        val c = ctx ?: backendContext ?: launcherActivityRef?.get() ?: return -1L
        return runCatching {
            c.applicationContext.getSharedPreferences(PREF_FILE_OEM_WIDGET, Context.MODE_PRIVATE)
                .getLong(PREF_VEHICLE_SCREEN_ID, -1L)
        }.getOrDefault(-1L)
    }

    private fun readAmapPipSpanX(ctx: Context?): Int {
        val c = ctx ?: backendContext ?: launcherActivityRef?.get() ?: return 2
        val raw = runCatching {
            c.applicationContext.getSharedPreferences(PREF_FILE_OEM_WIDGET, Context.MODE_PRIVATE)
                .getInt(PREF_AMAP_PIP_SPAN_X, 2)
        }.getOrDefault(2)
        return if (raw == 1) 1 else 2
    }

    private fun saveAmapPipSpanX(ctx: Context, spanX: Int) {
        val clamped = if (spanX == 1) 1 else 2
        runCatching {
            ctx.applicationContext.getSharedPreferences(PREF_FILE_OEM_WIDGET, Context.MODE_PRIVATE)
                .edit()
                .putInt(PREF_AMAP_PIP_SPAN_X, clamped)
                .apply()
        }
    }
    private var scrollHookedWorkspaceHash: Int = -1
    private const val TAG_VEHICLE_PAGE_OVERLAY = "cardesk_oem_vehicle_detail_page"
    private const val TAG_DOOR_ALERT_OVERLAY = "cardesk_oem_door_alert_dialog"
    private const val TAG_UPDATE_DIALOG_OVERLAY = "cardesk_oem_update_dialog"

    /**
     * 上一次桌面 `onPause` 的时刻（毫秒，单调时钟）。
     *
     * 用来分辨「桌面重建了」和「用户离开了又回来」：
     * 原车日夜切换会 `recreate()` 整个桌面 Activity，
     * 那时 `onPause → onDestroy → onCreate → onResume` 连着发生，
     * 桌面**根本没离开过屏幕**，不该再触发一次「进入桌面后」的任务。
     */
    private var launcherPausedAtMs = 0L

    /** 上一次销毁是不是「配置变化重建」（`Activity.isChangingConfigurations()`）。 */
    private var configChangedRecreate = false

    /**
     * 上一次 resume 时的桌面 Activity（弱引用）。
     *
     * 用来认「桌面是不是被重建了」：原车日夜切换会 `recreate()` 整个 Activity，
     * 新旧两次 resume 的 Activity **不是同一个实例**。
     *
     * （`isChangingConfigurations()` 在这种**显式 `recreate()`** 里是 false ——
     *  只有系统因配置变化销毁 Activity 时才为 true，所以不能只靠它。）
     */
    private var lastResumedActivity: WeakReference<Activity>? = null

    /**
     * 配置变化重建的判定窗口（毫秒）：`onPause` 到新 `onResume` 的间隔小于它，
     * 就认为桌面一直没离开过屏幕（是重建，不是用户回来）。
     */
    private const val RECONFIG_RECREATE_WINDOW_MS = 3000L

    private var hasPushedVehicleInfo: Boolean = false

    private fun pushVehicleInfoIfChanged(info: VehicleInfo) {
        if (!HomeForeground.isForeground) return
        val activity = launcherActivityRef?.get() ?: return
        if (activity.isFinishing) return
        runCatching {
            val changed = !hasPushedVehicleInfo || !info.sameContentAs(latestVehicleInfo)
            if (changed) {
                hasPushedVehicleInfo = true
                latestVehicleInfo = info
                activeScenePageRef?.get()?.updateVehicleInfo(info)
                activeVehiclePageRef?.get()?.bind(info)
                for (listener in vehicleInfoListeners) {
                    runCatching { listener(info) }
                }
                syncDoorAlert(activity, info)
            }
        }.onFailure {
            Log.w(TAG, "pushVehicleInfoIfChanged failed", it)
        }
    }

    private val vehicleSignalTicker = object : Runnable {
        override fun run() {
            if (!HomeForeground.isForeground) return
            // 仅读后台采样线程已就绪的快照，严禁在主线程同步触发 Binder 轮询导致首帧/切页卡顿
            VehicleSignalSampler.snapshot()?.let { pushVehicleInfoIfChanged(it) }
            mainHandler.postDelayed(this, VEHICLE_SIGNAL_UI_POLL_MS)
        }
    }

    /**
     * 壁纸轮播心跳（每 5 秒查一次「够不够时间切了」；未开启轮播或桌面退后台时不跑）。
     *
     * 独立版这条心跳挂在 `LauncherView` 的 ticker 上，而成品没有 `LauncherView` ——
     * 设置页把轮播开关打开后只会写盘 + 弹一句 toast，壁纸永远不换。
     */
    private val wallpaperCarouselTicker = object : Runnable {
        override fun run() {
            val ctx = backendContext
            if (!HomeForeground.isForeground || ctx == null) return
            if (!Prefs(ctx).wallpaperCarousel) return
            runCatching { checkWallpaperCarousel(ctx) }
                .onFailure { Log.w(TAG, "wallpaperCarouselTicker failed", it) }
            mainHandler.postDelayed(this, WALLPAPER_CAROUSEL_POLL_MS)
        }
    }

    private fun scheduleWallpaperCarouselIfEnabled(ctx: Context) {
        mainHandler.removeCallbacks(wallpaperCarouselTicker)
        if (HomeForeground.isForeground && Prefs(ctx).wallpaperCarousel) {
            mainHandler.postDelayed(wallpaperCarouselTicker, WALLPAPER_CAROUSEL_POLL_MS)
        }
    }

    /**
     * 供 `LauncherImpl$32.run()` 在 `workspace.addInScreen(...)` 之前调用：
     * 仅处理我们新增的独立「高德画中画」卡片（按用户选择的 1×2 或 2×2 恢复跨度），
     * 不占用、不修改任何原车自带导航/媒体/天气卡片。
     */
    @JvmStatic
    fun prepareWidgetLayout(widgetInfo: Any?) {
        if (widgetInfo == null) return
        runCatching {
            val provider = readFieldAny(widgetInfo, "providerName", "OooOOo") as? ComponentName
                ?: readFieldByType(widgetInfo, ComponentName::class.java) ?: return
            val kind = OemWidgetKind.fromComponent(provider)
            if (kind == OemWidgetKind.AMAP_PIP || kind == OemWidgetKind.VEHICLE_STATUS) {
                val wantSpanX = if (kind == OemWidgetKind.AMAP_PIP) readAmapPipSpanX(null) else 2
                val curCellX = (readFieldAny(widgetInfo, "cellX", "OooO0o0") as? Int) ?: 0
                val clampedCellX = if (wantSpanX >= 2) curCellX.coerceIn(0, 1) else curCellX.coerceIn(0, 2)
                if (clampedCellX != curCellX) {
                    writeIntFieldAny(widgetInfo, clampedCellX, "cellX", "OooO0o0")
                }
                writeIntFieldAny(widgetInfo, 0, "cellY", "OooO0o")
                writeIntFieldAny(widgetInfo, wantSpanX, "spanX", "OooO0oO")
                writeIntFieldAny(widgetInfo, 2, "spanY", "OooO0oo")
                Log.i(TAG, "ensured wide widget span (${kind.name}): cellX=$clampedCellX span=${wantSpanX}x2")
            }
        }.onFailure {
            Log.w(TAG, "prepareWidgetLayout failed", it)
        }
    }

    /**
     * 供原车 `LauncherModel.updateWorkspaceScreenOrder()` 开头调用：
     * 把我们注入的虚拟屏（壁纸卡片页 / 独立分栏页）从待写库的屏序里摘掉。
     *
     * 原车会把 `Workspace.mScreenOrder` 原样写进 `workspaceScreens` 表。一旦把我们注入的
     * 运行时虚拟屏写进去，原车在重建桌面（日夜切换等）时就会把这张「空屏」恢复出来，
     * 而我们注入的场景页宿主并不会随之恢复 —— 于是首页变成一片空白、画中画也永远不拉起。
     * 虚拟屏只是运行时产物，不应该进原车数据库。
     */
    @JvmStatic
    fun filterVirtualScreenIds(screens: java.util.ArrayList<*>?) {
        val list = screens ?: return
        runCatching {
            val iterator = list.iterator()
            var removed = 0
            while (iterator.hasNext()) {
                val id = (iterator.next() as? Number)?.toLong()
                if (id == VEHICLE_PAGE_SCREEN_ID || id == SCENE_PAGE_SCREEN_ID || id == SPLIT_HOME_SCREEN_ID) {
                    iterator.remove()
                    removed++
                }
            }
            if (removed > 0) {
                Log.i(TAG, "filtered $removed virtual screen id(s) before OEM workspaceScreens write")
            }
        }.onFailure {
            Log.w(TAG, "filterVirtualScreenIds failed", it)
        }
    }

    /**
     * 供 `LauncherImpl` 绑定首页 Widget 的 Runnable 末尾调用。
     */
    @JvmStatic
    fun onBindAppWidget(launcherImpl: Any?, widgetInfo: Any?) {
        if (widgetInfo == null) return
        runCatching {
            val activity = extractActivity(launcherImpl) ?: launcherActivityRef?.get()
            if (activity != null) {
                launcherActivityRef = WeakReference(activity)
            }
            val provider = readFieldAny(widgetInfo, "providerName", "OooOOo") as? ComponentName
                ?: readFieldByType(widgetInfo, ComponentName::class.java) ?: return
            val hostView = readFieldAny(widgetInfo, "hostView", "OooOo0O") as? AppWidgetHostView
                ?: readFieldByType(widgetInfo, AppWidgetHostView::class.java) ?: return
            val screenId = (readFieldAny(widgetInfo, "screenId", "OooO0Oo") as? Long) ?: -1L
            val cellX = (readFieldAny(widgetInfo, "cellX", "OooO0o0") as? Int) ?: -1
            val hostCtx: Context = activity ?: hostView.context.applicationContext
            val pkg = provider.packageName
            Log.i(TAG, "onBindAppWidget: provider=$provider screenId=$screenId cellX=$cellX hostCtxPkg=${hostCtx.packageName}")
            val customKind = OemWidgetKind.fromComponent(provider)
            if (customKind != null) {
                // 严格限制每种卡片只允许添加一次（放行同卡片 1×2 ↔ 1×1 原厂缩放替换，拦截重复实例）
                val prevHost = activeCustomHostByKind[customKind]?.get()
                val sameExactProvider = prevHost?.appWidgetInfo?.provider == provider
                if (prevHost != null && prevHost !== hostView && prevHost.isAttachedToWindow && sameExactProvider) {
                    Logx.w(LogTags.HOME, "拦截重复添加自研卡片", "kind" to customKind.name, "provider" to provider.className)
                    removeWidgetHostView(hostView, provider.className)
                    return
                }
                activeCustomHostByKind[customKind] = WeakReference(hostView)
                val widgetSpanY = readFieldAny(widgetInfo, "spanY", "OooO0oo") as? Int
                val compact1x1 = if (widgetSpanY != null && widgetSpanY > 0) {
                    widgetSpanY == 1
                } else {
                    OemWidgetKind.isCompact1x1(provider)
                }
                if (customKind == OemWidgetKind.AMAP_PIP) {
                    val wantSpanX = readAmapPipSpanX(hostCtx)
                    applyWideHostViewSpan(widgetInfo, hostView, wantSpanX, "AMAP_PIP")
                    val fixedCellX = (readFieldAny(widgetInfo, "cellX", "OooO0o0") as? Int) ?: cellX
                    if (screenId >= 0L) {
                        navSplitScreenId = screenId
                        navPipCellX = if (wantSpanX >= 2) fixedCellX.coerceIn(0, 1) else fixedCellX.coerceIn(0, 2)
                    }
                } else if (customKind == OemWidgetKind.VEHICLE_STATUS) {
                    applyWideHostViewSpan(widgetInfo, hostView, 2, "VEHICLE_STATUS")
                }
                attachCustomLibraryCard(hostView, hostCtx, activity, customKind, widgetInfo, compact1x1)
            }
            if (activity != null && activeScenePageRef?.get()?.isAttachedToWindow != true) {
                scheduleMountWallpaperScenePage(activity)
            }
        }.onFailure {
            Log.e(TAG, "onBindAppWidget failed", it)
        }
    }

    /**
     * 将宽幅自研卡片（高德画中画 `1×2`/`2×2` 或车辆状态 `2×2`）调整为目标跨度。
     */
    private fun applyWideHostViewSpan(widgetInfo: Any, hostView: AppWidgetHostView, wantSpanX: Int, kindLabel: String) {
        val targetX = if (wantSpanX == 1) 1 else 2
        runCatching {
            val curCellX = (readFieldAny(widgetInfo, "cellX", "OooO0o0") as? Int) ?: 0
            val clampedX = if (targetX >= 2) curCellX.coerceIn(0, 1) else curCellX.coerceIn(0, 2)
            writeIntFieldAny(widgetInfo, clampedX, "cellX", "OooO0o0")
            writeIntFieldAny(widgetInfo, 0, "cellY", "OooO0o")
            writeIntFieldAny(widgetInfo, targetX, "spanX", "OooO0oO")
            writeIntFieldAny(widgetInfo, 2, "spanY", "OooO0oo")
            val lp = hostView.layoutParams
            if (lp != null) {
                val lpCellX = (readFieldAny(lp, "cellX", "OooO00o") as? Int) ?: clampedX
                val fixedLpX = if (targetX >= 2) lpCellX.coerceIn(0, 1) else lpCellX.coerceIn(0, 2)
                writeIntFieldAny(lp, fixedLpX, "cellX", "OooO00o")
                writeIntFieldAny(lp, 0, "cellY", "OooO0O0")
                writeIntFieldAny(lp, fixedLpX, "tmpCellX", "OooO0OO")
                writeIntFieldAny(lp, 0, "tmpCellY", "OooO0Oo")
                writeIntFieldAny(lp, targetX, "cellHSpan", "OooO0o")
                writeIntFieldAny(lp, 2, "cellVSpan", "OooO0oO")
                hostView.layoutParams = lp
                hostView.requestLayout()
                (hostView.parent as? View)?.requestLayout()
                (hostView.parent?.parent as? View)?.requestLayout()
                hostView.invalidate()
                Log.i(TAG, "applied $kindLabel hostView layoutParams to ${targetX}x2 at cellX=$fixedLpX")
            }
        }.onFailure {
            Log.w(TAG, "applyWideHostViewSpan($kindLabel, $targetX) failed", it)
        }
    }

    private fun removeWidgetHostView(hostView: AppWidgetHostView, pkg: String) {
        hostView.visibility = View.GONE
        (hostView.parent as? ViewGroup)?.removeView(hostView)
        Log.i(TAG, "removed OEM widget from page-1: pkg=$pkg")
    }

    private fun extractActivity(launcherImpl: Any?): Activity? {
        if (launcherImpl == null) return null
        val fromMethod = runCatching {
            launcherImpl.javaClass.getMethod("getActivity").invoke(launcherImpl) as? Activity
        }.getOrNull()
        if (fromMethod != null) return fromMethod
        return (readFieldAny(launcherImpl, "mContext", "o00ooo", "o00o0O") as? Activity)
            ?: readFieldByType(launcherImpl, Activity::class.java)
    }

    @JvmStatic
    fun onLauncherResume(activity: Activity) {
        launcherActivityRef = WeakReference(activity)
        HomeForeground.isOnScreen = true
        HomeForeground.isForeground = true
        restoreOemSystemBars(activity)
        ensureBackendStarted(activity.applicationContext)
        ensureWallpaperBackdrop(activity)
        scheduleMountWallpaperScenePage(activity)
        activeWallpaperRef?.get()?.onHostResume()
        if (OemTargetProfile.usesNativeSystemUiPlugin) {
            notifyPluginDockBgState(activity, homeForeground = true)
        } else {
            appDockBackdrop.hide()
            dockHomeButton.refresh()
        }
        startDockRowWatch()
        schedulePipResumeWake(activity)
        activeVehicleCardRef?.get()?.refreshNow()
        activeScenePageRef?.get()?.reloadStyleAndLayout()
        scheduleClearRedundantWindowBg(activity)
        mainHandler.removeCallbacks(vehicleSignalTicker)
        mainHandler.post(vehicleSignalTicker)
        scheduleWallpaperCarouselIfEnabled(activity.applicationContext)
        scheduleScheduledTasks(activity)
        scheduleStartupUpdateCheck(activity)
    }

    /**
     * 桌面回到前台时登记计划任务。
     *
     * ## 「进入桌面后」类任务
     *
     * 以前这条任务的登记挂在 `MainActivity.startLaunchServices` 上，
     * 而 `MainActivity` **在成品 APK 里根本没注册**（成品是把原车
     * `ecarx.launcher3.Launcher` 打补丁，HOME 活动是原车那个）——
     * 于是这条任务在成品里**一次都不会触发**。
     *
     * 现在挂在原车桌面的 `onResume` 钩子上，也就是**每次真正回到桌面**。
     *
     * ## 「开机完成后」类任务
     *
     * 主路径是开机广播（`BootReceiver`）；这里只在**刚开机**（2 分钟内）兜底一次，
     * 覆盖那些不发 `BOOT_COMPLETED` 的车机。
     */
    private fun scheduleScheduledTasks(activity: Activity) {
        val ctx = activity.applicationContext
        val prefs = Prefs(ctx)
        runCatching { TaskScheduler.scheduleBootTasksOnLauncherStart(ctx, prefs) }
            .onFailure { Logx.w(LogTags.TASK, "开机任务兜底登记失败", it) }
        // 原车日夜切换会重建整个桌面 Activity：桌面**没离开过屏幕**，
        // 那不是「用户进入桌面」，不该再触发一次「进入桌面后」的任务。
        val prev = lastResumedActivity?.get()
        val rebuilt = prev != null && prev !== activity
        lastResumedActivity = WeakReference(activity)
        val nowMs = SystemClock.uptimeMillis()
        val awayMs = if (launcherPausedAtMs > 0L) nowMs - launcherPausedAtMs else Long.MAX_VALUE
        val rebuiltInPlace = (rebuilt || configChangedRecreate) && awayMs < RECONFIG_RECREATE_WINDOW_MS
        configChangedRecreate = false
        // 排障场景：「进入桌面后」的任务该不该在这一次登记 —— 看这条判断依据
        Logx.i(
            LogTags.TASK,
            "桌面回到前台：登记计划任务",
            "rebuilt" to rebuilt,
            "rebuiltInPlace" to rebuiltInPlace,
            "awayMs" to if (awayMs == Long.MAX_VALUE) -1 else awayMs,
            "activity" to activity.hashCode(),
        )
        if (rebuiltInPlace) {
            Logx.i(
                LogTags.TASK,
                "日夜切换重建桌面，不重复登记进桌面任务",
                "awayMs" to awayMs,
            )
            return
        }
        runCatching { TaskScheduler.scheduleLaunchTasks(ctx, prefs) }
            .onFailure { Logx.w(LogTags.TASK, "进桌面任务登记失败", it) }
    }

    /**
     * E03 原厂 `BaseFragmentActivity.updateBgAsync()` 会在 onResume 后约 160ms 给 Window 设全屏背景图，
     * 盖在全屏不透明的 [OemWallpaperHost] 底下造成整屏 1920×1080 过度绘制；延迟清掉 Window 背景即可消除。
     */
    private fun scheduleClearRedundantWindowBg(activity: Activity) {
        pendingWindowBgClear?.let { mainHandler.removeCallbacks(it) }
        val ref = WeakReference(activity)
        val r = Runnable {
            pendingWindowBgClear = null
            val act = ref.get() ?: return@Runnable
            if (act.isFinishing || act.isDestroyed) return@Runnable
            runCatching { act.window.setBackgroundDrawable(null) }
        }
        pendingWindowBgClear = r
        mainHandler.postDelayed(r, 450L)
    }

    @JvmStatic
    fun onLauncherNewIntent(activity: Activity, intent: Intent?) {
        launcherActivityRef = WeakReference(activity)
        HomeForeground.isOnScreen = true
        HomeForeground.isForeground = true
        notifyPluginDockBgState(activity, homeForeground = true)
        if (intent?.getBooleanExtra(EXTRA_CARDESK_DOCK_HOME, false) == true) {
            if (snapWorkspaceToFirstPage()) {
                Logx.i(LogTags.HOME, "原生 Dock Home 键：已在桌面，滑回默认首页")
            }
        }
        restoreOemSystemBars(activity)
        schedulePipResumeWake(activity)
        startDockRowWatch()
        // 原车日夜切换重建桌面后会走一次 onNewIntent（singleInstance），
        // 这里再确认一次场景页在位，避免重建后那一次挂载没赶上工作区就绪而一直空着首页。
        scheduleMountWallpaperScenePage(activity)
    }

    @JvmStatic
    fun refreshWallpaperAndCards() {
        mainHandler.post {
            activeWallpaperRef?.get()?.refresh()
            activeScenePageRef?.get()?.reloadStyleAndLayout(force = true)
            appDockBackdrop.invalidate()
        }
    }

    /** 一键卸载前在主线程撤掉 Dock 浮层与画中画，避免卸载过程中残留悬浮窗口。 */
    @JvmStatic
    fun releaseOverlaysForUninstall() {
        mainHandler.post {
            runCatching { dockHomeButton.release() }
            runCatching { appDockBackdrop.hide() }
            runCatching { activePipRef?.get()?.release("oem_uninstall") }
        }
    }

    /**
     * 修复原车底部空调 Dock（CarNavigationBar）与状态栏被沉浸模式隐藏的问题：
     * 清空全局 `policy_control` 沉浸标志与状态栏禁用位，确保原厂底部 Dock 常驻可见。
     */
    @JvmStatic
    fun restoreOemSystemBars(ctx: Context) {
        runCatching {
            val current = Settings.Global.getString(ctx.contentResolver, "policy_control")
            if (!current.isNullOrBlank() && current != "null") {
                SystemOps.applyPolicyControl(ctx.applicationContext, "null")
                Log.i(TAG, "cleared immersive policy_control (was=$current) to keep OEM bottom dock visible")
            }
            SystemOps.setStatusBarDisabled(ctx.applicationContext, 0)
        }.onFailure {
            Log.w(TAG, "restoreOemSystemBars failed", it)
        }
    }

    private fun ensureWallpaperBackdrop(activity: Activity) {
        runCatching {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION)
            activity.window.navigationBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            activity.window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            activity.window.setBackgroundDrawable(null)
            activity.window.decorView.setBackgroundColor(Color.TRANSPARENT)
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            content.setBackgroundColor(Color.TRANSPARENT)
            val existing = content.findViewWithTag<OemWallpaperHost>(OemWallpaperHost.TAG_WALLPAPER_HOST)
            if (existing != null) {
                activeWallpaperRef = WeakReference(existing)
                clearWorkspaceOpaqueBg(content, existing)
                existing.refreshIfModeChanged()
                return
            }
            val host = OemWallpaperHost(activity)
            content.addView(
                host,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            clearWorkspaceOpaqueBg(content, host)
            activeWallpaperRef = WeakReference(host)
            Log.i(TAG, "attached OemWallpaperHost behind OEM Launcher")
        }.onFailure {
            Log.w(TAG, "ensureWallpaperBackdrop failed", it)
        }
    }

    private fun clearWorkspaceOpaqueBg(root: ViewGroup, skip: View) {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child === skip) continue
            val name = child.javaClass.name
            if (name.contains("DragLayer") || name.contains("Workspace") || name.contains("LauncherRootView")) {
                child.setBackgroundColor(Color.TRANSPARENT)
            }
            if (child is ViewGroup && !name.contains("AppWidgetHostView")) {
                clearWorkspaceOpaqueBg(child, skip)
            }
        }
    }

    private fun scheduleMountWallpaperScenePage(activity: Activity) {
        pendingSceneMount?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingSceneMount = null
            ensureWallpaperScenePage(activity)
        }
        pendingSceneMount = r
        mainHandler.postDelayed(r, 150L)
    }

    /**
     * 场景页挂载入口。
     *
     * 桌面被原车日夜切换重建后，原车的模型加载是异步的：工作区视图树可能还没进内容视图，
     * 这时任何一次「静默 return」都会让场景页**永远挂不上** —— 首页没有我们的卡片，
     * 而画中画又以场景页为前提（见 [syncPipWithWorkspace]），于是导航页只剩一个占位框；
     * 用户再次进桌面（重新 resume）才会补上，看起来就像「刷新一下才显示」。
     *
     * 这里改成：挂载失败就按 [SCENE_MOUNT_RETRY_DELAY_MS] 重试，最多 [MAX_SCENE_MOUNT_ATTEMPT] 次。
     */
    private fun ensureWallpaperScenePage(activity: Activity) {
        val mounted = runCatching { mountScenePageIfNeeded(activity) }.getOrElse {
            Log.w(TAG, "ensureWallpaperScenePage failed", it)
            false
        }
        if (mounted) {
            sceneMountAttempt = 0
            pipSceneRetryCount = 0
        } else {
            scheduleSceneMountRetry(activity)
        }
    }

    private fun scheduleSceneMountRetry(activity: Activity) {
        if (sceneMountAttempt >= MAX_SCENE_MOUNT_ATTEMPT) {
            Log.w(TAG, "scene page mount gave up after $sceneMountAttempt attempt(s)")
            return
        }
        sceneMountAttempt++
        pendingSceneMount?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingSceneMount = null
            if (activity.isFinishing || activity.isDestroyed) return@Runnable
            ensureWallpaperScenePage(activity)
        }
        pendingSceneMount = r
        mainHandler.postDelayed(r, SCENE_MOUNT_RETRY_DELAY_MS)
    }

    /** 真正执行挂载；返回 false 表示这次没挂上（由调用方重试）。 */
    private fun mountScenePageIfNeeded(activity: Activity): Boolean {
        val decor = activity.window.decorView as? ViewGroup ?: return false
        val workspace = findViewByClassName(decor, OemTargetProfile.workspaceClassName) as? ViewGroup ?: return false
        val getIdx = findMethodAny(workspace.javaClass, arrayOf("getPageIndexForScreenId", "o000o00"), Long::class.javaPrimitiveType)
            ?: return false
        val getScreen = findMethodAny(
            workspace.javaClass,
            arrayOf("getScreenWithId", "oooo00o"),
            Long::class.javaPrimitiveType,
        )
        val existingIdx = (getIdx.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? Int) ?: -1
        val existingHost = if (existingIdx >= 0) findScenePageHost(workspace) else null
        if (existingHost != null) {
            activeScenePageRef = WeakReference(existingHost)
            seedEditableVehicleScreenIfNeeded(activity)
            hookWorkspaceScrollForPip(workspace)
            syncPipWithWorkspace(workspace)
            return true
        }
        // 首次升级/安装时，一次性在原厂 launcher.db 写入可自由编辑的 -2 屏（screenRank=0）与 3 张原生车辆 AppWidget；
        // 若刚写入并已触发原厂重新加载，则等待加载完成后再挂载 -1 屏。
        if (seedEditableVehicleScreenIfNeeded(activity)) {
            return true
        }

        // 原车重建桌面时，可能把我们注入的虚拟屏号一起从 `workspaceScreens` 表恢复出来，
        // 而恢复出来的只是一张**没有任何子 View 的空 CellLayout** —— 场景页宿主不会自动回来。
        // 这里必须复用这张空屏并重新填充场景页宿主；若直接跳过，首页就是一片空白，
        // 而且画中画因为找不到场景页（见 [syncPipWithWorkspace]）会永远停在占位态。
        val cellLayout = if (existingIdx >= 0) {
            Log.i(TAG, "scene page screen $SCENE_PAGE_SCREEN_ID restored empty, re-filling host")
            getScreen?.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? ViewGroup ?: return false
        } else {
            val vehicleScreenId = readSeededVehicleScreenId(activity)
            val vehicleIdx = if (vehicleScreenId >= 0L) (getIdx.invoke(workspace, vehicleScreenId) as? Int) ?: -1 else -1
            val sceneInsertIdx = if (vehicleIdx >= 0) vehicleIdx + 1 else 0
            findMethodAny(
                workspace.javaClass,
                arrayOf("insertNewWorkspaceScreen", "o000oo0"),
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )?.invoke(workspace, SCENE_PAGE_SCREEN_ID, sceneInsertIdx) ?: return false
            getScreen?.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? ViewGroup ?: return false
        }
        cellLayout.setPadding(0, 0, 0, 0)
        // 宿主高度按 Dock 顶边算，会超出原厂 CellLayout 给的 904；不关裁剪底部卡片会被切掉。
        cellLayout.clipChildren = false
        cellLayout.clipToPadding = false
        runCatching { cellLayout.javaClass.getMethod("disableDragTarget").invoke(cellLayout) }
        val countX = (cellLayout.javaClass.getMethod("getCountX").invoke(cellLayout) as? Int) ?: 3
        val countY = (cellLayout.javaClass.getMethod("getCountY").invoke(cellLayout) as? Int) ?: 2
        val lpCls = Class.forName(OemTargetProfile.cellLayoutParamsClassName, false, workspace.javaClass.classLoader)
        val lp = lpCls.getConstructor(
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).newInstance(0, 0, countX, countY)
        runCatching { lpCls.getField("canReorder").setBoolean(lp, false) }
        runCatching { lpCls.getField("isFullscreen").setBoolean(lp, true) }

        val sceneHost = OemScenePageHost(activity)
        val addMethod = findMethodAny(
            cellLayout.javaClass,
            arrayOf("addViewToCellLayout", "OooO0OO"),
            View::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            lpCls,
            Boolean::class.javaPrimitiveType,
        ) ?: return false
        addMethod.invoke(cellLayout, sceneHost, 0, 0, lp, true)
        activeScenePageRef = WeakReference(sceneHost)

        // 不再强制注入不可删除的虚拟分栏屏（9002）：高德画中画与媒体播放作为独立原厂小组件自由增删/换位。
        // 将负一屏壁纸歌词页（index=0）右侧的原厂主屏（index=1）设为默认首页并切到该屏。
        if (workspace.childCount > 1) {
            val defaultIdx = resolveNavDefaultPageIndex(workspace)
            runCatching {
                writeIntField(workspace, "mDefaultPage", defaultIdx)
                writeIntField(workspace, "mOriginalDefaultPage", defaultIdx)
                workspace.javaClass.getMethod("setCurrentPage", Int::class.javaPrimitiveType).invoke(workspace, defaultIdx)
                initialDefaultPageApplied = true
            }
        }
        val defaultIdx = resolveNavDefaultPageIndex(workspace)
        hookWorkspaceScrollForPip(workspace)
        syncPipWithWorkspace(workspace)
        Log.i(TAG, "mounted CarDesk -1 ScenePage ($SCENE_PAGE_SCREEN_ID), vehicleScreen=${readSeededVehicleScreenId(activity)}, defaultPage=$defaultIdx, pages=${workspace.childCount}")
        return true
    }

    /**
     * 方案 A：一次性在原厂 `launcher.db` 初始化真正可编辑的 `-2` 屏（`screenRank = 0`），
     * 放入 3 张独立原生桌面 AppWidget：
     * - 车辆状态（`2×2`，`cellX=0, cellY=0`）
     * - 续航与能耗（`1×1`，`cellX=2, cellY=0`，支持原厂编辑态 `1×1 ↔ 1×2` 缩放）
     * - 车内环境与车控（`1×1`，`cellX=2, cellY=1`，支持原厂编辑态 `1×1 ↔ 1×2` 缩放）
     *
     * 仅执行一次（写入 SharedPreferences 标记后不再干扰用户的任何删除/移动/排版修改）。
     * 返回 `true` 表示本次刚写入并已触发重新加载。
     */
    private fun seedEditableVehicleScreenIfNeeded(activity: Activity): Boolean {
        val appCtx = activity.applicationContext
        val sp = appCtx.getSharedPreferences(PREF_FILE_OEM_WIDGET, Context.MODE_PRIVATE)
        if (sp.getBoolean(PREF_VEHICLE_SCREEN_SEEDED, false)) return false
        val dbFile = appCtx.getDatabasePath("launcher.db")
        if (!dbFile.exists()) return false

        return runCatching {
            val db = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE)
            try {
                // 等待原厂工作区完成首启建表与默认屏写入
                val screenCount = db.rawQuery("SELECT COUNT(*) FROM workspaceScreens", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
                if (screenCount <= 0) return@runCatching false

                // 若用户已手动添加过任一张新版车辆卡片，直接记下所在屏并标记已初始化，不重复添加
                val existingScreenId = db.rawQuery(
                    "SELECT screen FROM favorites WHERE appWidgetProvider LIKE ? OR appWidgetProvider LIKE ? OR appWidgetProvider LIKE ? LIMIT 1",
                    arrayOf(
                        "%OemVehicleStatusWidgetProvider%",
                        "%OemTripEnergyWidgetProvider%",
                        "%OemClimateWidgetProvider%",
                    ),
                ).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else -1L
                }
                if (existingScreenId >= 0L) {
                    sp.edit()
                        .putBoolean(PREF_VEHICLE_SCREEN_SEEDED, true)
                        .putLong(PREF_VEHICLE_SCREEN_ID, existingScreenId)
                        .apply()
                    Log.i(TAG, "vehicle widgets already exist in launcher.db on screen=$existingScreenId, skip seeding")
                    return@runCatching false
                }

                val pkg = appCtx.packageName
                val specs = listOf(
                    Triple(ComponentName(pkg, "${OemWidgetKind.VEHICLE_STATUS.providerPrefix}1x2"), Pair(0, 0), Pair(2, 2)),
                    Triple(ComponentName(pkg, "${OemWidgetKind.TRIP_ENERGY.providerPrefix}1x1"), Pair(2, 0), Pair(1, 1)),
                    Triple(ComponentName(pkg, "${OemWidgetKind.CLIMATE.providerPrefix}1x1"), Pair(2, 1), Pair(1, 1)),
                )
                val host = AppWidgetHost(appCtx, OEM_APPWIDGET_HOST_ID)
                val awm = AppWidgetManager.getInstance(appCtx)
                val allocated = mutableListOf<Pair<Int, Triple<ComponentName, Pair<Int, Int>, Pair<Int, Int>>>>()
                for (spec in specs) {
                    val wid = host.allocateAppWidgetId()
                    val bound = runCatching { awm.bindAppWidgetIdIfAllowed(wid, spec.first) }.getOrDefault(false)
                    if (!bound) {
                        Log.w(TAG, "bindAppWidgetIdIfAllowed returned false for ${spec.first.flattenToShortString()} (wid=$wid)")
                        host.deleteAppWidgetId(wid)
                        allocated.forEach { runCatching { host.deleteAppWidgetId(it.first) } }
                        return@runCatching false
                    }
                    allocated.add(wid to spec)
                }

                val wsCols = readTableColumns(db, "workspaceScreens")
                val favCols = readTableColumns(db, "favorites")

                val newScreenId: Long
                db.beginTransaction()
                try {
                    val maxScreenId = db.rawQuery("SELECT MAX(_id) FROM workspaceScreens", null).use { c ->
                        if (c.moveToFirst()) c.getLong(0) else 0L
                    }
                    newScreenId = (maxScreenId + 1L).coerceAtLeast(1L).let { id ->
                        if (id in VEHICLE_PAGE_SCREEN_ID..SPLIT_HOME_SCREEN_ID) SPLIT_HOME_SCREEN_ID + 1L else id
                    }
                    // 所有桌面屏（container=-100）screenRank 后移 1 位，腾出最左 screenRank=0 给可编辑 -2 车辆屏
                    if ("container" in wsCols) {
                        db.execSQL("UPDATE workspaceScreens SET screenRank = screenRank + 1 WHERE container = -100")
                    } else {
                        db.execSQL("UPDATE workspaceScreens SET screenRank = screenRank + 1")
                    }
                    val wsValues = ContentValues().apply {
                        put("_id", newScreenId)
                        put("screenRank", 0)
                        if ("container" in wsCols) put("container", -100)
                        if ("modified" in wsCols) put("modified", System.currentTimeMillis())
                    }
                    db.insertOrThrow("workspaceScreens", null, wsValues)

                    var nextFavId = db.rawQuery("SELECT MAX(_id) FROM favorites", null).use { c ->
                        if (c.moveToFirst()) c.getLong(0) + 1L else 1L
                    }.coerceAtLeast(1L)

                    for ((wid, spec) in allocated) {
                        val (cn, cell, span) = spec
                        val fv = ContentValues().apply {
                            put("_id", nextFavId++)
                            put("container", -100)
                            put("screen", newScreenId)
                            put("cellX", cell.first)
                            put("cellY", cell.second)
                            put("spanX", span.first)
                            put("spanY", span.second)
                            put("itemType", 4)
                            put("appWidgetId", wid)
                            put("appWidgetProvider", cn.flattenToString())
                            if ("restored" in favCols) put("restored", 0)
                            if ("rank" in favCols) put("rank", 0)
                            if ("profileId" in favCols) put("profileId", 0)
                            if ("modified" in favCols) put("modified", System.currentTimeMillis())
                        }
                        db.insertOrThrow("favorites", null, fv)
                    }
                    db.setTransactionSuccessful()
                } finally {
                    db.endTransaction()
                }

                sp.edit()
                    .putBoolean(PREF_VEHICLE_SCREEN_SEEDED, true)
                    .putLong(PREF_VEHICLE_SCREEN_ID, newScreenId)
                    .apply()
                Logx.i(
                    LogTags.HOME,
                    "已一次性初始化原厂可编辑 -2 车辆信息屏与 3 张独立卡片",
                    "screenId" to newScreenId,
                    "widgets" to allocated.map { "${it.second.first.shortClassName}#${it.first}" },
                )
                triggerLauncherDbReload(activity)
                true
            } finally {
                db.close()
            }
        }.onFailure {
            Log.w(TAG, "seedEditableVehicleScreenIfNeeded failed", it)
        }.getOrDefault(false)
    }

    private fun readTableColumns(db: SQLiteDatabase, table: String): Set<String> {
        val cols = HashSet<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) cols.add(c.getString(nameIdx))
            }
        }
        return cols
    }

    private fun triggerLauncherDbReload(activity: Activity) {
        val reloaded = runCatching {
            val appStateCls = Class.forName("ecarx.launcher3.LauncherAppState", false, activity.classLoader)
            val appState = runCatching {
                appStateCls.getMethod("getInstance", Context::class.java).invoke(null, activity.applicationContext)
            }.getOrNull() ?: appStateCls.getMethod("getInstanceNoCreate").invoke(null)
            val model = appState?.javaClass?.getMethod("getModel")?.invoke(appState)
            model?.javaClass?.getMethod("forceReload")?.invoke(model)
            model != null
        }.getOrDefault(false)
        if (reloaded) {
            Log.i(TAG, "triggered LauncherModel.forceReload() after seeding -2 vehicle screen")
            return
        }
        // E03 混淆版本无标准 forceReload 方法名：一次性冷重启桌面进程，让原厂从 launcher.db 完整加载新 -2 屏
        Log.i(TAG, "forceReload unavailable (obfuscated target), scheduling one-time launcher process reload")
        mainHandler.postDelayed({
            runCatching { android.os.Process.killProcess(android.os.Process.myPid()) }
        }, 250L)
    }

    /**
     * 当目标车机（如 E03）初始桌面未绑定 `ecarx.naviservice` 导航卡时，
     * 自动在第 1 屏壁纸页右侧插入独立第 2 屏（`SPLIT_HOME_SCREEN_ID = 9002L`），
     * 完整承载 `[高德画中画 | 长按拖拽分割条 | 媒体播放卡]`，确保 E03 与 820A 体验一致。
     */
    private fun scheduleMountSplitHomePageIfMissing(activity: Activity) {
        pendingSplitPageMount?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingSplitPageMount = null
            ensureSplitHomePageIfMissing(activity)
        }
        pendingSplitPageMount = r
        mainHandler.postDelayed(r, 2500L)
    }

    private fun ensureSplitHomePageIfMissing(activity: Activity) {
        runCatching {
            val decor = activity.window.decorView as? ViewGroup ?: return
            val workspace = findViewByClassName(decor, OemTargetProfile.workspaceClassName) as? ViewGroup ?: return
            // 已有分栏容器就别再插独立屏：用「工作区里是否已存在分栏容器」判定，
            // 而不是 `PipSurface.isAttachedToWindow` —— 离屏页的 View 同样处于未 attach 状态，
            // 用 attach 状态判定会在导航页未显示时误插一张 9002 屏，并把 `navSplitScreenId` 改成 9002，
            // 之后导航卡的绑定分支会被整条跳过（画中画再也不出现）。
            if (findViewByTagDeep(workspace, TAG_PIP_OVERLAY) != null) return
            val getIdx = findMethodAny(workspace.javaClass, arrayOf("getPageIndexForScreenId", "o000o00"), Long::class.javaPrimitiveType)
                ?: return
            val existingIdx = (getIdx.invoke(workspace, SPLIT_HOME_SCREEN_ID) as? Int) ?: -1
            if (existingIdx >= 0) return

            // 负一屏为壁纸歌词页（index=0），导航画中画页插入其右侧作为默认第 1 屏（index=1）
            val sceneIdx = (getIdx.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? Int) ?: -1
            val insertIdx = if (sceneIdx >= 0) sceneIdx + 1 else minOf(1, workspace.childCount)
            findMethodAny(
                workspace.javaClass,
                arrayOf("insertNewWorkspaceScreen", "o000oo0"),
                Long::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )?.invoke(workspace, SPLIT_HOME_SCREEN_ID, insertIdx) ?: return

            val cellLayout = findMethodAny(workspace.javaClass, arrayOf("getScreenWithId", "oooo00o"), Long::class.javaPrimitiveType)
                ?.invoke(workspace, SPLIT_HOME_SCREEN_ID) as? ViewGroup ?: return
            cellLayout.setPadding(0, 0, 0, 0)
            cellLayout.clipChildren = false
            cellLayout.clipToPadding = false
            runCatching { cellLayout.javaClass.getMethod("disableDragTarget").invoke(cellLayout) }
            val countX = (cellLayout.javaClass.getMethod("getCountX").invoke(cellLayout) as? Int) ?: 3
            val countY = (cellLayout.javaClass.getMethod("getCountY").invoke(cellLayout) as? Int) ?: 2
            val lpCls = Class.forName(OemTargetProfile.cellLayoutParamsClassName, false, workspace.javaClass.classLoader)
            val lp = lpCls.getConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).newInstance(0, 0, countX, countY)
            runCatching { lpCls.getField("canReorder").setBoolean(lp, false) }
            runCatching { lpCls.getField("isFullscreen").setBoolean(lp, true) }

            val initialBottomPad = if (OemTargetProfile.targetId == "e03") dpInt(activity, 176) else 0
            // 外层 FrameLayout 不设 String tag，避免 Workspace.mapOverItems 强转 ItemInfo 崩溃。
            // 820A 的 CellLayout 高度仅 904px（已在底栏之上），E03 则为 1080px 全屏高度；
            // 根据容器实际在屏纵向坐标与宽高动态算出 padding，确保自动恢复后的画中画始终铺满
            // 屏幕 [45, 74, screenW-45, screenH-176]（1830×830），不被二次扣高变扁。
            val container = FrameLayout(activity).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setPadding(dpInt(activity, 45), dpInt(activity, 74), dpInt(activity, 45), initialBottomPad)
                clipChildren = false
                clipToPadding = false
                addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
                    val w = right - left
                    val h = bottom - top
                    if (w <= 0 || h <= 0) return@addOnLayoutChangeListener
                    val real = android.util.DisplayMetrics()
                    @Suppress("DEPRECATION")
                    activity.windowManager?.defaultDisplay?.getRealMetrics(real)
                    val screenW = if (real.widthPixels > 0) real.widthPixels else resources.displayMetrics.widthPixels
                    val screenH = if (real.heightPixels > 0) real.heightPixels else resources.displayMetrics.heightPixels
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    val targetW = (screenW - dpInt(activity, 90)).coerceAtLeast(1)
                    val padH = ((w - targetW) / 2).coerceAtLeast(0)
                    val wantTop = dpInt(activity, 74)
                    val wantBottom = screenH - dpInt(activity, 176)
                    val padT = (wantTop - loc[1]).coerceAtLeast(0)
                    val padB = ((loc[1] + h) - wantBottom).coerceAtLeast(0)
                    if (v.paddingLeft != padH || v.paddingTop != padT || v.paddingRight != padH || v.paddingBottom != padB) {
                        v.setPadding(padH, padT, padH, padB)
                        Log.i(
                            TAG,
                            "adjusted split container padding: size=${w}x${h} locY=${loc[1]} pad=($padH,$padT,$padH,$padB)",
                        )
                    }
                }
            }
            val addMethod = findMethodAny(
                cellLayout.javaClass,
                arrayOf("addViewToCellLayout", "OooO0OO"),
                View::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                lpCls,
                Boolean::class.javaPrimitiveType,
            ) ?: return
            addMethod.invoke(cellLayout, container, 0, 0, lp, true)
            attachSplitHomeCard(container, activity)
            navSplitScreenId = SPLIT_HOME_SCREEN_ID
            runCatching {
                writeIntField(workspace, "mDefaultPage", insertIdx)
                writeIntField(workspace, "mOriginalDefaultPage", insertIdx)
                workspace.javaClass.getMethod("setCurrentPage", Int::class.javaPrimitiveType).invoke(workspace, insertIdx)
            }
            hookWorkspaceScrollForPip(workspace)
            syncPipWithWorkspace(workspace)
            Logx.i(LogTags.HOME, "自动挂载默认第1屏高德画中画分栏页", "screenId" to SPLIT_HOME_SCREEN_ID, "insertIdx" to insertIdx)
        }.onFailure {
            Logx.w(LogTags.HOME, "自动挂载默认第1屏画中画分栏页失败", it)
        }
    }

    /** 计算默认首页（导航画中画页）的页索引：负一屏为壁纸歌词页（index=0），导航页在其右侧（通常 index=1）。 */
    private fun resolveNavDefaultPageIndex(workspace: ViewGroup): Int {
        val pip = activePipRef?.get()
        if (pip != null) {
            val pipIdx = findPipPageIndex(workspace, pip)
            if (pipIdx >= 0) return pipIdx
        }
        val getIdx = findMethodAny(workspace.javaClass, arrayOf("getPageIndexForScreenId", "o000o00"), Long::class.javaPrimitiveType)
        if (getIdx != null) {
            if (navSplitScreenId != NAV_SPLIT_SCREEN_ID_UNSET) {
                val navIdx = (getIdx.invoke(workspace, navSplitScreenId) as? Int) ?: -1
                if (navIdx >= 0) return navIdx
            }
            val sceneIdx = (getIdx.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? Int) ?: -1
            if (sceneIdx >= 0 && sceneIdx + 1 < workspace.childCount) return sceneIdx + 1
        }
        return if (workspace.childCount > 1) 1 else 0
    }

    private fun hookWorkspaceScrollForPip(workspace: ViewGroup) {
        val hash = System.identityHashCode(workspace)
        if (scrollHookedWorkspaceHash == hash) return
        scrollHookedWorkspaceHash = hash
        workspace.viewTreeObserver.addOnScrollChangedListener {
            pendingLocationSync?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable {
                pendingLocationSync = null
                syncPipWithWorkspace(workspace)
            }
            pendingLocationSync = r
            mainHandler.postDelayed(r, 150L)
        }
    }

    /**
     * 供 `Workspace.updateEditMode()` 末尾调用：
     * - 进入编辑模式时（`isEditMode == true`）：将高德 `ActivityView` 暂时移出屏外，避免 Workspace 缩放动画
     *   导致 `SurfaceView` 图层错位或退出后变成透明空洞；
     * - 退出编辑模式时（`isEditMode == false`）：等缩放复原动画落位后分两段同步可见态、强制 `SurfaceView`
     *   重算图层位置并唤醒高德渲染。
     */
    @JvmStatic
    fun onWorkspaceEditModeChanged(workspace: ViewGroup, isEditMode: Boolean) {
        workspaceInEditMode = isEditMode
        pendingEditExitSync?.let { mainHandler.removeCallbacks(it) }
        pendingEditExitSync = null
        if (isEditMode) {
            activePipRef?.get()?.setContentVisible(false)
            activeLibraryPipCardRef?.get()?.setEditModeHidden(true)
            Logx.i(LogTags.HOME, "进入原车编辑模式，暂隐高德画中画")
            return
        }
        val r = Runnable {
            pendingEditExitSync = null
            if (workspaceInEditMode) return@Runnable
            activeLibraryPipCardRef?.get()?.setEditModeHidden(false)
            syncPipWithWorkspace(workspace)
            mainHandler.postDelayed({
                if (!workspaceInEditMode) {
                    syncPipWithWorkspace(workspace)
                }
            }, 320L)
        }
        pendingEditExitSync = r
        mainHandler.postDelayed(r, 180L)
        Logx.i(LogTags.HOME, "退出原车编辑模式，恢复高德画中画")
    }

    /**
     * 按 `Workspace` 当前所在页同步高德画中画的可见态、懒加载启动与图层坐标：
     * - 位于画中画页（第 2 页）且非编辑模式时：恢复可见态（`translationX=0` 强制 `SurfaceView` 更新图层坐标）、
     *   按需启动或唤醒高德、并通知 `ActivityView.onLocationChanged()`；
     * - 位于壁纸卡片页（第 1 页）、车控页（第 3 页）或编辑模式中时：标记不可见以暂停离屏看门狗并避免图层错位。
     */
    private fun syncPipWithWorkspace(workspace: ViewGroup) {
        val currentPage = readWorkspaceCurrentPage(workspace)
        val sceneHost = findScenePageHost(workspace)
        if (sceneHost != null) {
            val scenePageIdx = findPipPageIndex(workspace, sceneHost)
            sceneHost.setPageVisible(!workspaceInEditMode && scenePageIdx >= 0 && currentPage == scenePageIdx)
        }
        val pip = activePipRef?.get() ?: return
        if (workspaceInEditMode) {
            pip.setContentVisible(false)
            return
        }
        val pipPage = findPipPageIndex(workspace, pip)
        val onPipPage = pipPage >= 0 && currentPage == pipPage
        if (!onPipPage) {
            pip.setContentVisible(false)
            return
        }
        pip.setContentVisible(true)
        // 第 1 页壁纸卡片页尚未插入前不提前拉起高德，避免刚建面就被 insertNewWorkspaceScreen 推到屏外 x=1973；
        // 但**不能因此把画中画永久按死** —— 原车重建桌面后若场景页没挂上，
        // 画中画会永远停在占位态（实车：日夜切换后导航页高德画中画不显示）。
        // 这里改为排一次补挂重试；重试若干次仍失败则放行，让画中画自己拉起。
        if (sceneHost == null && pipSceneRetryCount < MAX_PIP_SCENE_RETRY) {
            schedulePipSceneRetry()
            return
        }
        val target = activePipPkg ?: detectAmapPackage(pip.context)
        if (!pip.hasContent) {
            if (target != null) {
                Log.i(TAG, "lazy-launching Amap PIP on entering page-$pipPage: pkg=$target")
                Logx.i(LogTags.HOME, "进入画中画页懒加载高德", "page" to pipPage, "pkg" to target)
                pip.show(target, "高德地图")
            } else {
                pip.showPlaceholder("未检测到高德地图车机版")
            }
        } else if (HomeForeground.isForeground) {
            pip.onHostResumed()
        }
        pip.notifyLocationChanged()
        mainHandler.postDelayed({ activePipRef?.get()?.notifyLocationChanged() }, 160L)
    }

    /**
     * 场景页还没挂上时，排一次「补挂场景页 + 重新同步画中画」。
     *
     * 单独一个回调，不复用 [pendingSceneMount]：后者是 800ms 防抖的，
     * 被滚动同步反复推迟会永远排不上队。
     */
    private fun schedulePipSceneRetry() {
        pendingPipSceneRetry?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingPipSceneRetry = null
            val activity = launcherActivityRef?.get() ?: return@Runnable
            if (activity.isFinishing || activity.isDestroyed) return@Runnable
            val decor = activity.window.decorView as? ViewGroup ?: return@Runnable
            val workspace = findViewByClassName(decor, OemTargetProfile.workspaceClassName) as? ViewGroup
                ?: return@Runnable
            pipSceneRetryCount++
            if (findScenePageHost(workspace) == null) {
                ensureWallpaperScenePage(activity)
            }
            syncPipWithWorkspace(workspace)
        }
        pendingPipSceneRetry = r
        mainHandler.postDelayed(r, 500L)
    }

    private fun findPipPageIndex(workspace: ViewGroup, pip: View): Int {
        var cur: View? = pip
        while (cur != null) {
            val parent = cur.parent
            if (parent === workspace) {
                return workspace.indexOfChild(cur)
            }
            cur = parent as? View
        }
        return -1
    }

    private fun readWorkspaceCurrentPage(workspace: ViewGroup): Int {
        val fromMethod = runCatching {
            workspace.javaClass.getMethod("getCurrentPage").invoke(workspace) as? Int
        }.getOrNull()
        if (fromMethod != null) return fromMethod
        return (readField(workspace, "mCurrentPage") as? Int) ?: 0
    }

    private fun findScenePageHost(root: ViewGroup): OemScenePageHost? {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child is OemScenePageHost) return child
            if (child is ViewGroup) {
                val found = findScenePageHost(child)
                if (found != null) return found
            }
        }
        return null
    }

    /** 在整棵工作区视图树里按 tag 找 View（用于判断分栏容器是否已经存在）。 */
    private fun findViewByTagDeep(root: ViewGroup, tag: String): View? {
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child.tag == tag) return child
            if (child is ViewGroup) {
                val found = findViewByTagDeep(child, tag)
                if (found != null) return found
            }
        }
        return null
    }

    private fun findViewByClassName(root: ViewGroup, className: String): View? {
        if (root.javaClass.name == className) return root
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) ?: continue
            if (child.javaClass.name == className) return child
            if (child is ViewGroup) {
                val found = findViewByClassName(child, className)
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * 供 `AppPane.onNewIntent` 关闭应用列表时调用：
     * 显式回到原车桌面 `ecarx.launcher3/.Launcher`，替代 `moveTaskToBack(true)`，
     * 避免把后台栈中可能存在的全屏高德直接露到前台。
     */
    @JvmStatic
    fun returnToOemHome(activity: Activity): Boolean {
        return runCatching {
            writeIntField(activity, "mMoveBackCount", 0)
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                component = ComponentName(activity.packageName, OemTargetProfile.launcherActivityClass)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            }
            activity.startActivity(intent)
            activity.overridePendingTransition(0, 0)
            true
        }.getOrDefault(false)
    }

    /**
     * 延迟 280ms 防抖唤醒画中画：等待 `SurfaceView.surfaceCreated` 完成后再体检输出面，
     * 避免在 `onResume` 当帧因 Surface 尚未就绪而误判输出面丢失、触发全屏重拉闪烁。
     */
    private fun schedulePipResumeWake(activity: Activity) {
        pendingResumeWake?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingResumeWake = null
            if (!HomeForeground.isForeground) return@Runnable
            val decor = activity.window.decorView as? ViewGroup
            val workspace = decor?.let { findViewByClassName(it, OemTargetProfile.workspaceClassName) as? ViewGroup }
            if (workspace != null) {
                runCatching { syncPipWithWorkspace(workspace) }
                    .onFailure { Log.w(TAG, "syncPipWithWorkspace on resume failed", it) }
                return@Runnable
            }
            activePipRef?.get()?.let { pip ->
                runCatching {
                    pip.setContentVisible(true)
                    pip.onHostResumed()
                    val target = activePipPkg ?: detectAmapPackage(activity)
                    if (!pip.hasContent && target != null) {
                        pip.show(target, "高德地图")
                    }
                }.onFailure {
                    Log.w(TAG, "resume PipSurface failed", it)
                }
            }
        }
        pendingResumeWake = r
        mainHandler.postDelayed(r, 280L)
    }

    @JvmStatic
    fun onLauncherPause(activity: Activity) {
        launcherPausedAtMs = SystemClock.uptimeMillis()
        // 关键：与独立版 MainActivity.onPause 对齐，若正处于画中画启动/唤醒守护窗口内
        // 桌面突然失焦，立即（0ms / +40ms / +120ms）检查高德是否逃逸到主屏并实时搬回虚拟屏。
        com.cardesk.launcher.ui.embed.HostTaskMigration.onHostActivityPaused()
        pendingResumeWake?.let { mainHandler.removeCallbacks(it) }
        pendingResumeWake = null
        pendingWindowBgClear?.let { mainHandler.removeCallbacks(it) }
        pendingWindowBgClear = null
        pendingUpdateCheck?.let { mainHandler.removeCallbacks(it) }
        pendingUpdateCheck = null
        mainHandler.removeCallbacks(vehicleSignalTicker)
        mainHandler.removeCallbacks(wallpaperCarouselTicker)
        stopDockRowWatch()
        runCatching { HostTaskMigration.cancelAll() }
        HomeForeground.isForeground = false
        // 注意：不要在 onPause 里置 HomeForeground.isOnScreen = false 或调 pip.onHostStopped()！
        // Android 9 单 resumed 限制下，用户点击高德画中画或补一次 setFocusedStack 都会让桌面走 onPause，
        // 但桌面此时仍在屏上可见；只有真正 onStop 离开屏幕时才调用 onHostStopped()。
        activeWallpaperRef?.get()?.onHostPause()
        showAppDockBackdrop(activity)
    }

    @JvmStatic
    fun onLauncherStop(activity: Activity) {
        HomeForeground.isOnScreen = false
        HomeForeground.isForeground = false
        notifyPluginDockBgState(activity, homeForeground = false)
        activePipRef?.get()?.let { pip ->
            runCatching { pip.onHostStopped() }
                .onFailure { Log.w(TAG, "stop PipSurface failed", it) }
        }
    }

    @JvmStatic
    fun onLauncherDestroy(activity: Activity) {
        // 原车日夜切换会 `recreate()` 整个桌面 Activity：这时桌面**没离开过屏幕**，
        // 新 Activity 的 onResume 不该再触发一次「进入桌面后」的任务。
        // `isChangingConfigurations()` 只在「因配置变化而被销毁」时为 true，
        // 用户真正退出桌面（Activity 被回收）时为 false。
        if (activity.isChangingConfigurations()) {
            configChangedRecreate = true
        }
        pendingResumeWake?.let { mainHandler.removeCallbacks(it) }
        pendingResumeWake = null
        pendingWindowBgClear?.let { mainHandler.removeCallbacks(it) }
        pendingWindowBgClear = null
        pendingPipSceneRetry?.let { mainHandler.removeCallbacks(it) }
        pendingPipSceneRetry = null
        pendingSceneMount?.let { mainHandler.removeCallbacks(it) }
        pendingSceneMount = null
        pendingSplitPageMount?.let { mainHandler.removeCallbacks(it) }
        pendingSplitPageMount = null
        pendingUpdateCheck?.let { mainHandler.removeCallbacks(it) }
        pendingUpdateCheck = null
        mainHandler.removeCallbacks(vehicleSignalTicker)
        mainHandler.removeCallbacks(wallpaperCarouselTicker)
        stopDockRowWatch()
        runCatching { HostTaskMigration.cancelAll() }
        HomeForeground.isForeground = false
        HomeForeground.isOnScreen = false
        // 原车日夜切换会重建整个桌面 Activity（`recreate()`），这些「上一轮桌面」的静态状态必须复位，
        // 否则新 Activity 会继承旧值：导航卡分支被跳过 → 画中画不再出现；工作区滚动钩子去重命中
        // 旧 identityHashCode → 新工作区不再同步画中画。
        navSplitScreenId = NAV_SPLIT_SCREEN_ID_UNSET
        navPipCellX = -1
        initialDefaultPageApplied = false
        activeCustomHostByKind.clear()
        scrollHookedWorkspaceHash = -1
        pipSceneRetryCount = 0
        sceneMountAttempt = 0
        closeVehicleDetail()
        closeDoorAlert()
        closeUpdateDialog()
        cachedAppPaneRef = null
        cachedHotseatRef = null
        activeWallpaperRef?.get()?.release()
        activeWallpaperRef = null
        activeScenePageRef = null
        activePipRef?.get()?.let { pip ->
            runCatching { pip.release("oem_launcher_destroy") }
                .onFailure { Log.w(TAG, "release PipSurface failed", it) }
        }
        activePipRef = null
        activeLibraryPipCardRef = null
        activeMediaCardRef?.get()?.detach()
        activeMediaCardRef = null
        activeVehicleCardRef?.get()?.detachObserver()
        activeVehicleCardRef = null
    }

    private fun ensureBackendStarted(appCtx: Context) {
        if (backendStarted) return
        synchronized(this) {
            if (backendStarted) return
            backendStarted = true
            runCatching {
                Logx.init(appCtx)
                backendContext = appCtx
                installCrashLogger()
                Logx.i(
                    LogTags.HOME,
                    "OemCardEnhancer 后端启动（异步分阶段，不阻塞首帧）",
                    "target" to OemTargetProfile.targetId,
                    "pkg" to appCtx.packageName,
                    "dockDp" to OemTargetProfile.dockHeightDp,
                )
            }.onFailure {
                Logx.e(LogTags.HOME, "OemCardEnhancer 后端日志初始化失败", it)
            }
            // 将重的车控/媒体/按键/RRO 初始化推迟到首帧渲染之后并在后台线程分担，消除冷启动主线程卡顿
            mainHandler.postDelayed({ startDeferredBackend(appCtx) }, 220L)
        }
    }

    /** 已在桌面且当前不在默认首页（导航画中画页）时，平滑滑回默认首页。 */
    private fun snapWorkspaceToFirstPage(): Boolean {
        val activity = launcherActivityRef?.get() ?: return false
        if (activity.isFinishing || activity.isDestroyed) return false
        val root = activity.window?.decorView as? ViewGroup ?: return false
        val workspace = findViewByClassName(root, OemTargetProfile.workspaceClassName) as? ViewGroup
            ?: return false
        return runCatching {
            val targetPage = resolveNavDefaultPageIndex(workspace)
            val cur = readWorkspaceCurrentPage(workspace)
            if (cur == targetPage) return@runCatching true
            val snapped = runCatching {
                workspace.javaClass.getMethod("snapToPage", Int::class.javaPrimitiveType)
                    .invoke(workspace, targetPage)
                true
            }.getOrDefault(false)
            if (!snapped) {
                workspace.javaClass.getMethod("setCurrentPage", Int::class.javaPrimitiveType)
                    .invoke(workspace, targetPage)
            }
            true
        }.getOrDefault(false)
    }

    private fun startDeferredBackend(appCtx: Context) {
        runCatching {
            val prefs = Prefs(appCtx)
            VehicleController.init(appCtx, prefs)
            VehicleSignalSampler.onSnapshotUpdated = { info ->
                mainHandler.post { pushVehicleInfoIfChanged(info) }
            }
            VehicleSignalSampler.start(appCtx)
            MusicController.get().retain(appCtx, "OemCardEnhancer")
            if (!OemTargetProfile.usesNativeSystemUiPlugin) {
                appDockBackdrop.onNavBarSnapshot = { visible, homeAboveNav ->
                    dockHomeButton.onNavBarSnapshot(visible, homeAboveNav)
                }
                appDockBackdrop.bindHost(appCtx)
                dockHomeButton.onAlreadyHome = { snapWorkspaceToFirstPage() }
            }
            scheduleWallpaperCarouselIfEnabled(appCtx)
            activeScenePageRef?.get()?.reloadStyleAndLayout(force = true)
            activeVehicleCardRef?.get()?.refreshNow()
        }.onFailure {
            Logx.e(LogTags.HOME, "OemCardEnhancer 后端主线程阶段初始化失败", it)
        }
        Thread({
            runCatching {
                val prefs = Prefs(appCtx)
                OemKeepAliveService.ensureStarted(appCtx)
                ensureAmbientStarted(appCtx)
                runCatching { OemDayNightController.start(appCtx) }
                    .onFailure { Logx.w(LogTags.THEME, "全局日夜联动控制器启动失败", it) }
                CarModelAutoSync.onUpdated = { dirs ->
                    Logx.i(LogTags.HOME, "云端3D车模同步完成", "dirs" to dirs)
                    Car3dAssets.reset()
                    refreshWallpaperAndCards()
                }
                CarModelAutoSync.start(appCtx)
                IssAutoStart.apply(appCtx, "oem_launcher_start", quiet = true)
                runCatching { OemKeyRegistry.start(appCtx) }
                    .onFailure { Logx.w(LogTags.KEYS, "方控按键通道启动失败", it) }
                runCatching { OemRecentsSuppressor.restoreIfNeeded(appCtx, prefs) }
                    .onFailure { Logx.w(LogTags.HOME, "原车最近任务恢复失败", it) }
                runCatching {
                    val id = prefs.defaultMusicSource
                    if (id != MediaSources.GENERIC_ID) {
                        MusicController.get().onDefaultMediaSourceChanged(id)
                        prefs.musicSource = id
                    }
                }.onFailure { Logx.w(LogTags.MEDIA, "默认媒体源应用失败", it) }
                runCatching {
                    MediaAppLauncher.launchAndPlay(
                        context = appCtx,
                        autoLaunchEnabled = prefs.autoLaunchMediaApp,
                        sourceId = prefs.defaultMusicSource,
                    )
                }.onFailure { Logx.w(LogTags.MEDIA, "启动后唤起媒体 App 失败", it) }
                runCatching { ClusterLyricsService.apply(appCtx) }
                    .onFailure { Logx.w(LogTags.CLUSTER, "启动仪表歌词投射失败", it) }
                ensureNotificationListenerEnabled(appCtx)
                ensureOemDockGlassOverlay(appCtx)
                Logx.i(LogTags.HOME, "OemCardEnhancer 后端初始化完成", "vehicleSource" to VehicleController.sourceLabel)
            }.onFailure {
                Logx.e(LogTags.HOME, "OemCardEnhancer 后端后台阶段启动失败", it)
            }
        }, "cardesk-oem-backend-init").start()
    }

    /**
     * 氛围灯后端（融合运行态必须自己起，幂等）。
     *
     * ## 为什么这里要补
     *
     * 氛围灯的接线全在 `MainActivity`（attach / setApi / 录音权限 / 恢复上次开关 / 日夜联动），
     * 而成品是**原车桌面 + 定点增强**：入口是 `ecarx.launcher3.Launcher`，
     * `MainActivity` 根本不会启动 —— 实车诊断包里启动分段只有 `draw:bg` / `draw:scene`，
     * 氛围灯自检是「灯珠通道: 未接入」「频谱状态: 未启动」。
     *
     * 于是设置页把开关打开之后，颜色与开关全部写给空通道，灯不亮，界面上还看不出异常。
     */
    fun ensureAmbientStarted(appCtx: Context) {
        if (ambientStarted) return
        synchronized(this) {
            if (ambientStarted) return
            ambientStarted = true
            runCatching {
                val ambient = AmbientLightController
                ambient.attach(appCtx)
                ambient.setApi(AdaptapiAmbientLightApi())
                // 频谱采集要 RECORD_AUDIO：system app 直接开 AppOps，不弹窗。
                Thread {
                    runCatching {
                        if (!Permissions.hasRecordAudioAppOp(appCtx)) {
                            Permissions.tryGrantRecordAudioAppOps(appCtx)
                        }
                        Logx.i(
                            LogTags.AMBIENT,
                            "录音权限检查（不弹窗）",
                            "state" to Permissions.describeRecordAudioState(appCtx),
                        )
                    }.onFailure { Logx.w(LogTags.AMBIENT, "录音权限检查失败", it) }
                }.apply { name = "cardesk-perm-audio" }.start()
                registerAmbientDayNight(appCtx)
                // 没开就**什么都不写**：`syncPolicy` 会把「关」写给车机，
                // 那等于把原车自己的氛围灯也关掉。
                if (!Prefs(appCtx).ambientEnabled) return@runCatching
                Logx.i(LogTags.AMBIENT, "恢复上次开着的氛围灯")
                ambient.onDayNightChanged(appCtx, resolveNight(appCtx))
                ambient.syncPolicy(appCtx)
            }.onFailure { Logx.e(LogTags.AMBIENT, "氛围灯启动失败", it) }
        }
    }

    /**
     * 车机日夜态：先问 `UiModeManager`（这台车机返回的是 1=白天 / 2=夜间），
     * 再退到配置里的 `uiMode`。
     */
    private fun resolveNight(context: Context): Boolean =
        AutomationEngine.currentNightState(context) ?: isNightMode(context)

    /** 原车日夜切换会改 `uiMode` —— 「仅夜间」要靠这条跟着开 / 关灯。 */
    private fun registerAmbientDayNight(appCtx: Context) {
        appCtx.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                if (!Prefs(appCtx).ambientEnabled) return
                runCatching { AmbientLightController.onDayNightChanged(appCtx, resolveNight(appCtx)) }
                    .onFailure { Logx.w(LogTags.AMBIENT, "氛围灯日夜联动失败", it) }
            }

            override fun onLowMemory() = Unit
        })
    }

    /**
     * 未捕获异常先落进文件日志，再交给系统原来的处理流程。
     *
     * 独立版这段在 `MainActivity`，成品入口是原车 `Launcher` —— 不补的话实车崩溃栈
     * 只在 logcat 里，而诊断包不含 logcat，等于没有证据。
     */
    private fun installCrashLogger() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                Logx.e(
                    LogTags.APP,
                    "未捕获异常（进程即将退出）",
                    error,
                    "thread" to thread.name,
                    "stack" to error.stackTraceToString().replace("\n", " <- "),
                )
                // 落盘是异步的（写线程 + 队列），进程马上就没了 —— 不等这一下堆栈就丢了。
                Logx.flush(1500L)
            }
            previous?.uncaughtException(thread, error)
        }
        Logx.i(LogTags.APP, "未捕获异常日志已安装")
    }

    /** 设置页开关动了轮播：重置计时，让用户马上看到切换节奏。 */
    @JvmStatic
    fun resetWallpaperCarouselTimer() {
        wallpaperSwitchedAtMs = SystemClock.uptimeMillis()
        backendContext?.let { scheduleWallpaperCarouselIfEnabled(it) }
    }

    /** 轮播到点就换下一张壁纸（支持内置预设 / 已导入壁纸 / 混合模式，判据全在 [WallpaperCarousel]）。 */
    private fun checkWallpaperCarousel(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.wallpaperCarousel) return
        // 视频壁纸开着时不轮播：静态壁纸根本不画。
        if (prefs.videoWallpaperEnabled && VideoWallpaper.has(ctx)) return
        val elapsed = SystemClock.uptimeMillis() - wallpaperSwitchedAtMs
        val should = WallpaperCarousel.shouldSwitch(
            enabled = true,
            elapsedMs = elapsed,
            intervalSec = prefs.wallpaperCarouselIntervalSec,
            dragging = false,
        )
        if (!should) return

        val source = prefs.wallpaperCarouselSource
        val galleryIds = CustomWallpaper.listGallery(ctx).map { it.id }
        val selectedIds = if (prefs.wallpaperCarouselCustomConfigured) {
            prefs.wallpaperCarouselCustomIds
        } else {
            prefs.wallpaperCarouselCustomIds.ifEmpty { galleryIds }
        }
        val pool = WallpaperCarousel.buildPool(
            source = source,
            selectedCustomIds = selectedIds,
            availableCustomIds = galleryIds,
            presetCount = Wallpapers.COUNT,
        )
        if (pool.isEmpty()) {
            wallpaperSwitchedAtMs = SystemClock.uptimeMillis()
            return
        }
        // 纯内置预设模式下，若用户当前停留在单张自定义静态壁纸且未选定导入轮播，则不强行打断；
        // 只要来源包含已导入壁纸（custom/mixed）则按候选池正常轮播。
        if (source == WallpaperCarousel.SOURCE_PRESET && prefs.wallpaperCustom && CustomWallpaper.has(ctx)) {
            wallpaperSwitchedAtMs = SystemClock.uptimeMillis()
            return
        }

        val current: WallpaperCarousel.Entry? = if (prefs.wallpaperCustom) {
            val activeId = prefs.wallpaperCustomActiveId.ifBlank { galleryIds.firstOrNull().orEmpty() }
            if (activeId.isNotEmpty()) WallpaperCarousel.Entry.Custom(activeId) else null
        } else {
            WallpaperCarousel.Entry.Preset(Wallpapers.normalize(prefs.wallpaper))
        }
        val next = WallpaperCarousel.nextEntry(pool, current) ?: return
        if (pool.size == 1 && next == current) {
            wallpaperSwitchedAtMs = SystemClock.uptimeMillis()
            return
        }

        when (next) {
            is WallpaperCarousel.Entry.Custom -> {
                Logx.event(
                    LogTags.SCENE,
                    "壁纸轮播切换",
                    "source" to source,
                    "type" to "custom",
                    "to" to next.id,
                    "intervalSec" to prefs.wallpaperCarouselIntervalSec,
                )
                prefs.wallpaperDefaultDayNight = false
                prefs.wallpaperCustom = true
                prefs.wallpaperCustomActiveId = next.id
                prefs.videoWallpaperEnabled = false
                prefs.videoWallpaper = false
            }
            is WallpaperCarousel.Entry.Preset -> {
                val targetIdx = Wallpapers.normalize(next.index)
                Logx.event(
                    LogTags.SCENE,
                    "壁纸轮播切换",
                    "source" to source,
                    "type" to "preset",
                    "from" to prefs.wallpaper,
                    "to" to targetIdx,
                    "intervalSec" to prefs.wallpaperCarouselIntervalSec,
                )
                prefs.wallpaperDefaultDayNight = false
                prefs.wallpaper = targetIdx
                prefs.wallpaperCustom = false
                prefs.wallpaperCustomActiveId = ""
                prefs.videoWallpaperEnabled = false
                prefs.videoWallpaper = false
            }
        }
        wallpaperSwitchedAtMs = SystemClock.uptimeMillis()
        refreshWallpaperAndCards()
    }

    /**
     * 静默授予本应用的 `MediaNotificationListener` 通知使用权（保留原车监听项），
     * 确保原车自带爱趣听（`com.tencent.wecarflow`）等音源的会话与通知级歌词兜底通路畅通。
     */
    private fun ensureNotificationListenerEnabled(appCtx: Context) {
        runCatching {
            val cn = ComponentName(appCtx.packageName, "com.cardesk.launcher.core.media.MediaNotificationListener")
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE)
            if (nm != null) {
                val ok = runCatching {
                    nm.javaClass.getMethod(
                        "setNotificationListenerAccessGranted",
                        ComponentName::class.java,
                        Boolean::class.javaPrimitiveType,
                    ).invoke(nm, cn, true)
                    true
                }.getOrDefault(false)
                if (ok) {
                    Logx.i(LogTags.MEDIA, "已通过 NotificationManager 自动授予通知监听权", "cn" to cn.flattenToShortString())
                    return@runCatching
                }
            }
            val comp = cn.flattenToString()
            val cur = Settings.Secure.getString(appCtx.contentResolver, "enabled_notification_listeners").orEmpty()
            val items = cur.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            if (items.any { it.equals(comp, ignoreCase = true) }) return@runCatching
            val updated = (items + comp).joinToString(":")
            Settings.Secure.putString(appCtx.contentResolver, "enabled_notification_listeners", updated)
            Logx.i(LogTags.MEDIA, "已通过 Settings.Secure 写入通知监听权", "cn" to comp)
        }.onFailure {
            Logx.w(LogTags.MEDIA, "自动授予通知监听权失败", it)
        }
    }

    private fun isWeatherWidgetPackage(pkg: String): Boolean =
        OemTargetProfile.isWeatherWidgetPackage(pkg)

    private fun isNavWidgetPackage(pkg: String): Boolean =
        OemTargetProfile.isNavWidgetPackage(pkg)

    private fun isMediaSlotPackage(pkg: String): Boolean =
        OemTargetProfile.isMediaSlotPackage(pkg)

    private fun isVehicleSlotPackage(pkg: String): Boolean =
        OemTargetProfile.isVehicleSlotPackage(pkg)

    private fun isNightMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun detectAmapPackage(context: Context): String? {
        val pm = context.packageManager
        val candidates = listOf(
            "com.autonavi.amapautp.yh",
            "com.autonavi.amapauto",
            "com.autonavi.amapautolite",
        )
        for (pkg in candidates) {
            if (isPackageInstalled(pm, pkg)) return pkg
        }
        return null
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean =
        runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    /**
     * 通知修改版 `XCSystemUIPlugin` 当前桌面是否在前台（仅 820A 原生插件模式生效）：
     * - `homeForeground = true`：底栏全透明，透出桌面毛玻璃壁纸羽化；
     * - `homeForeground = false`：底栏切换为日夜磨砂底色，保障第三方应用内底栏图标清晰。
     */
    private fun notifyPluginDockBgState(ctx: Context, homeForeground: Boolean) {
        if (!OemTargetProfile.usesNativeSystemUiPlugin) return
        runCatching {
            val intent = Intent(ACTION_DOCK_BG_STATE).apply {
                putExtra(EXTRA_HOME_FOREGROUND, homeForeground)
                addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY or Intent.FLAG_RECEIVER_FOREGROUND)
            }
            val appCtx = ctx.applicationContext
            val sentAsUser = runCatching {
                val userHandleAll = android.os.UserHandle::class.java.getField("ALL").get(null) as android.os.UserHandle
                appCtx.javaClass.getMethod("sendBroadcastAsUser", Intent::class.java, android.os.UserHandle::class.java)
                    .invoke(appCtx, intent, userHandleAll)
                true
            }.getOrDefault(false)
            if (!sentAsUser) {
                appCtx.sendBroadcast(intent)
            }
        }
    }

    /**
     * 仅在 `com.ecarx.systemui.plugin` 刚完成安装/升级时调用一次：
     * 通过 AMS Binder `killApplicationProcess` 以内核信号干净重启 SystemUI 以立即加载新版插件。
     * 与 `am crash` 不同，信号终止不会触发 SystemUI 内部 `PluginExceptionHandler`（绝不禁用插件/不丢 360）。
     */
    private fun reloadSystemUiProcessSafely(appCtx: Context): Boolean {
        return runCatching {
            val sysUiUid = appCtx.packageManager.getApplicationInfo("com.android.systemui", 0).uid
            val amCls = Class.forName("android.app.ActivityManager")
            val iam = amCls.getMethod("getService").invoke(null) ?: return@runCatching false
            iam.javaClass.getMethod(
                "killApplicationProcess",
                String::class.java,
                Int::class.javaPrimitiveType,
            ).invoke(iam, "com.android.systemui", sysUiUid)
            Logx.i(LogTags.HOME, "已触发SystemUI安全重载以启用新版底栏插件", "sysUiUid" to sysUiUid)
            true
        }.onFailure {
            Logx.w(LogTags.HOME, "触发SystemUI安全重载失败（重启车机后自动生效）", it)
        }.getOrDefault(false)
    }

    /**
     * 820A 原生插件模式：
     * 1. 自动清理并卸载旧版 RRO（`com.cardesk.oemdock.glass.overlay`）与悬浮窗，彻底消除 RRO 兼容问题；
     * 2. 自动静默安装/升级内置修改版 `com.ecarx.systemui.plugin`（内置 `[Home | 应用抽屉]`、透明/磨砂底栏、
     *    第三方应用 Dock 解锁与空调中轴对齐），由 SystemUI `PluginInstanceManager` 热重载，无需重启或崩溃 SystemUI。
     */
    private fun ensureOemSystemUiPlugin(appCtx: Context) {
        val pkg = OemTargetProfile.systemUiPluginPkg
        val assetName = OemTargetProfile.systemUiPluginAsset
        val targetVer = OemTargetProfile.systemUiPluginVersion
        if (pkg.isBlank() || targetVer <= 0) return
        Thread({
            runCatching {
                // 1) 退役旧版 820A RRO 与悬浮窗
                mainHandler.post {
                    runCatching { dockHomeButton.release() }
                    runCatching { appDockBackdrop.hide() }
                }
                cleanupLegacy820aRro(appCtx)

                // 2) 检查当前已安装的 XCSystemUIPlugin 版本；仅在安装包内置了资产时静默升级，否则由「设置 → 插件安装」按需从云端下载
                val installedVer = runCatching {
                    @Suppress("DEPRECATION")
                    appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
                }.getOrDefault(0)
                val hasBundledAsset = assetName.isNotBlank() && runCatching {
                    appCtx.assets.open(assetName).use { true }
                }.getOrDefault(false)
                Logx.i(
                    LogTags.HOME,
                    "检查原生SystemUI插件",
                    "pkg" to pkg,
                    "installedVer" to installedVer,
                    "targetVer" to targetVer,
                    "hasBundledAsset" to hasBundledAsset,
                )
                var upgraded = false
                if (installedVer < targetVer && hasBundledAsset) {
                    val installer = appCtx.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    val sid = installer.createSession(params)
                    installer.openSession(sid).use { session ->
                        appCtx.assets.open(assetName).use { input ->
                            session.openWrite("systemui_plugin.apk", 0, -1).use { out ->
                                input.copyTo(out)
                                session.fsync(out)
                            }
                        }
                        val pi = android.app.PendingIntent.getBroadcast(
                            appCtx,
                            sid,
                            Intent("com.cardesk.oemdock.systemui.plugin.INSTALLED"),
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                        session.commit(pi.intentSender)
                    }
                    // 等待 PackageInstaller 完成替换（最多 6 秒）
                    val deadline = SystemClock.uptimeMillis() + 6000L
                    var afterVer = installedVer
                    while (SystemClock.uptimeMillis() < deadline) {
                        Thread.sleep(300L)
                        afterVer = runCatching {
                            @Suppress("DEPRECATION")
                            appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
                        }.getOrDefault(0)
                        if (afterVer >= targetVer) break
                    }
                    upgraded = afterVer >= targetVer
                    Logx.i(
                        LogTags.HOME,
                        "原生SystemUI插件安装提交完成",
                        "beforeVer" to installedVer,
                        "afterVer" to afterVer,
                        "upgraded" to upgraded,
                    )
                }

                val finalVer = runCatching {
                    @Suppress("DEPRECATION")
                    appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
                }.getOrDefault(0)
                systemUiPluginActive = finalVer >= targetVer
                dockRroInstalled = false
                dockRroEnabled = false
                var sysUiReloaded = false
                if (upgraded) {
                    sysUiReloaded = reloadSystemUiProcessSafely(appCtx)
                }
                mainHandler.post {
                    activeWallpaperRef?.get()?.refresh()
                    notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen)
                    if (upgraded) {
                        // SystemUI 重载后约 1.5~4s 完成 NavigationBarView 挂载，补发同步桌面透明状态
                        mainHandler.postDelayed({ notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen) }, 1500L)
                        mainHandler.postDelayed({ notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen) }, 3500L)
                        mainHandler.postDelayed({ notifyPluginDockBgState(appCtx, HomeForeground.isOnScreen) }, 6000L)
                        if (!sysUiReloaded) {
                            Toast.makeText(appCtx, "底栏插件已升级，重启车机后生效", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                Logx.i(
                    LogTags.HOME,
                    "原生SystemUI插件就绪状态",
                    "finalVer" to finalVer,
                    "active" to systemUiPluginActive,
                    "upgraded" to upgraded,
                    "sysUiReloaded" to sysUiReloaded,
                )
            }.onFailure {
                Logx.w(LogTags.HOME, "原生SystemUI插件安装或校验失败", it)
            }
        }, "cardesk-sysui-plugin").start()
    }

    /** 清理并卸载旧版 820A RRO（`com.cardesk.oemdock.glass.overlay`）及遗留重启标记。 */
    private fun cleanupLegacy820aRro(appCtx: Context) {
        runCatching {
            val sp = appCtx.getSharedPreferences(PREFS_OEM_DOCK, Context.MODE_PRIVATE)
            if (sp.contains(KEY_DOCK_RRO_PENDING_SYSUI_PID) || sp.contains(KEY_DOCK_HIDE_DRAWER_PENDING_TOKEN)) {
                sp.edit()
                    .remove(KEY_DOCK_RRO_PENDING_SYSUI_PID)
                    .remove(KEY_DOCK_HIDE_DRAWER_PENDING_TOKEN)
                    .apply()
            }
        }
        val om = runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: return@runCatching null
            val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
            stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
        }.getOrNull()
        for (rroPkg in LEGACY_820A_RRO_PKGS) {
            if (!isPackageInstalled(appCtx.packageManager, rroPkg)) continue
            runCatching {
                om?.javaClass?.getMethod(
                    "setEnabled",
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )?.invoke(om, rroPkg, false, 0)
            }
            val uninstalled = runCatching { SystemOps.uninstallPackage(appCtx, rroPkg) }.getOrDefault(false)
            Logx.i(LogTags.HOME, "清理旧版820A Dock RRO", "pkg" to rroPkg, "uninstalled" to uninstalled)
        }
    }

    /**
     * 自动静默安装并启用原厂底栏透明 RRO 覆盖包（E03 等非原生插件目标），
     * 820A 则自动切换为 [ensureOemSystemUiPlugin]（直接修改 `XCSystemUIPlugin`）。
     */
    private fun ensureOemDockGlassOverlay(appCtx: Context) {
        if (OemTargetProfile.usesNativeSystemUiPlugin) {
            ensureOemSystemUiPlugin(appCtx)
            return
        }
        val pkg = OemTargetProfile.dockRroPkg
        val assetName = OemTargetProfile.dockRroAsset
        val targetVer = OemTargetProfile.dockRroVersion
        if (pkg.isBlank() || assetName.isBlank()) return
        Thread {
            runCatching {
                val installedPkgInfo = runCatching {
                    appCtx.packageManager.getPackageInfo(pkg, 0)
                }.getOrNull()
                @Suppress("DEPRECATION")
                val installedVer = installedPkgInfo?.versionCode ?: 0
                val sm = Class.forName("android.os.ServiceManager")
                val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: run {
                    Logx.w(LogTags.HOME, "OverlayManager 服务不可用")
                    dockRroInstalled = false
                    dockRroEnabled = false
                    return@runCatching
                }
                val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
                val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching
                val getInfoMethod = om.javaClass.getMethod("getOverlayInfo", String::class.java, Int::class.javaPrimitiveType)
                fun readOverlayEnabled(): Boolean = runCatching {
                    val infoObj = getInfoMethod.invoke(om, pkg, 0) ?: return@runCatching false
                    val enabled = runCatching {
                        infoObj.javaClass.getMethod("isEnabled").invoke(infoObj) as? Boolean
                    }.getOrNull()
                    enabled ?: infoObj.toString().contains("STATE_ENABLED")
                }.getOrDefault(false)

                Logx.i(LogTags.HOME, "检查Dock毛玻璃RRO", "pkg" to pkg, "installedVer" to installedVer, "targetVer" to targetVer)
                if (installedVer < targetVer) {
                    val installer = appCtx.packageManager.packageInstaller
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
                    val sid = installer.createSession(params)
                    installer.openSession(sid).use { session ->
                        appCtx.assets.open(assetName).use { input ->
                            session.openWrite("overlay.apk", 0, -1).use { out ->
                                input.copyTo(out)
                                session.fsync(out)
                            }
                        }
                        val pi = android.app.PendingIntent.getBroadcast(
                            appCtx,
                            sid,
                            Intent("com.cardesk.oemdock.glass.overlay.INSTALLED"),
                            android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                        )
                        session.commit(pi.intentSender)
                    }
                    Thread.sleep(1500L)
                    val afterVer = runCatching {
                        @Suppress("DEPRECATION")
                        appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
                    }.getOrDefault(0)
                    Logx.i(LogTags.HOME, "Dock毛玻璃RRO安装提交完成", "afterVer" to afterVer)
                }

                val ok = om.javaClass.getMethod(
                    "setEnabled",
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(om, pkg, true, 0) as? Boolean
                val finalVer = runCatching {
                    @Suppress("DEPRECATION")
                    appCtx.packageManager.getPackageInfo(pkg, 0).versionCode
                }.getOrDefault(0)
                val isNowEnabled = readOverlayEnabled()
                dockRroInstalled = finalVer >= targetVer
                dockRroEnabled = finalVer >= targetVer && isNowEnabled
                mainHandler.post { activeWallpaperRef?.get()?.refresh() }
                if (dockRroEnabled) {
                    mainHandler.post { appDockBackdrop.ensureBelowNavBar() }
                }
                Logx.i(LogTags.HOME, "Dock毛玻璃RRO启用结果", "ok" to ok, "finalVer" to finalVer, "isNowEnabled" to isNowEnabled)
            }.onFailure {
                dockRroInstalled = false
                dockRroEnabled = false
                mainHandler.post { activeWallpaperRef?.get()?.refresh() }
                Logx.w(LogTags.HOME, "Dock毛玻璃RRO安装或启用失败", it)
            }
        }.start()
    }

    private val appDockBackdrop = OemAppDockBackdrop()
    private val dockHomeButton = OemDockHomeButton()

    /** 替换面板打开期间原厂把 Hotseat 变成带减号的 Dock 行压在面板上时，底板是否已由本轮询挂上。 */
    private var dockRowBackdropShown = false

    /**
     * 轮询原厂 Dock 行（`Hotseat`）是否被显示出来。
     *
     * 长按 Dock 图标进「替换」面板时，E03 会把 Hotseat 变成一行带红色减号的 Dock 压在面板最后一行上，
     * 而 RRO 已把 `navibar_bg` 置成全透明 —— 那一行既没有底色、又和面板内容叠在一起。
     * 面板这条流程不经过 `Workspace.updateEditMode()`，只能直接看视图可见性。
     *
     * 820A 上替换面板打开时 Hotseat 是 GONE（底栏整条被收起），此时不需要也不能垫底板，
     * 否则会在纯白面板底部多出一条模糊壁纸。
     */
    private val dockRowTicker = object : Runnable {
        override fun run() {
            val activity = launcherActivityRef?.get()
            if (activity == null || activity.isFinishing || activity.isDestroyed) return
            if (!HomeForeground.isForeground) return
            val dockRow = runCatching { isOemDockRowShowing(activity) }.getOrDefault(false)
            if (dockRow && !dockRowBackdropShown) {
                dockRowBackdropShown = true
                Logx.i(LogTags.HOME, "原厂 Dock 行显示在面板上，垫毛玻璃底板")
                showAppDockBackdrop(activity)
            } else if (!dockRow && dockRowBackdropShown) {
                dockRowBackdropShown = false
                Logx.i(LogTags.HOME, "原厂 Dock 行收起，收起毛玻璃底板")
                appDockBackdrop.hide()
            }
            mainHandler.postDelayed(this, DOCK_ROW_POLL_MS)
        }
    }

    /** 替换面板（`apppane_view`）在场、且原厂 `Hotseat` 这条 Dock 行可见。 */
    private fun isOemDockRowShowing(activity: Activity): Boolean {
        val decor = activity.window?.decorView as? ViewGroup ?: return false
        if (cachedAppPaneId < 0) {
            cachedAppPaneId = activity.resources.getIdentifier("apppane_view", "id", activity.packageName)
        }
        if (cachedHotseatId < 0) {
            cachedHotseatId = activity.resources.getIdentifier("hotseat", "id", activity.packageName)
        }
        if (cachedAppPaneId == 0 || cachedHotseatId == 0) return false
        val pane = cachedAppPaneRef?.get()?.takeIf { it.isAttachedToWindow }
            ?: decor.findViewById<View>(cachedAppPaneId)?.also { cachedAppPaneRef = WeakReference(it) }
            ?: return false
        val hotseat = cachedHotseatRef?.get()?.takeIf { it.isAttachedToWindow }
            ?: decor.findViewById<View>(cachedHotseatId)?.also { cachedHotseatRef = WeakReference(it) }
            ?: return false
        // 面板容器自身是 INVISIBLE（只让子视图画），所以不能拿 isShown / visibility == VISIBLE 判在场。
        if (pane.visibility == View.GONE || pane.width <= 0) return false
        return hotseat.visibility == View.VISIBLE && hotseat.width > 0
    }

    private fun startDockRowWatch() {
        mainHandler.removeCallbacks(dockRowTicker)
        dockRowBackdropShown = false
        // 仅 E03 长按 Dock 替换面板时会显示 Hotseat；820A 替换面板打开时 Hotseat 是 GONE，无需轮询。
        if (OemTargetProfile.targetId != "e03") return
        mainHandler.postDelayed(dockRowTicker, DOCK_ROW_POLL_MS)
    }

    private fun stopDockRowWatch() {
        mainHandler.removeCallbacks(dockRowTicker)
        dockRowBackdropShown = false
    }

    /**
     * 其它应用前台时，在原厂透明底栏下方垫一块与桌面同款的模糊壁纸 Dock 底板，
     * 避免透出应用自己的黑色 navigationBarColor（多媒体里灰蒙蒙/发黑）。
     */
    private fun showAppDockBackdrop(ctx: Context) {
        if (OemTargetProfile.usesNativeSystemUiPlugin) return
        if (!dockRroEnabled || OemTargetProfile.dockHeightDp <= 0f) {
            appDockBackdrop.hide()
            return
        }
        val navH = activeWallpaperRef?.get()?.navHeightPx()
            ?: (OemTargetProfile.dockHeightDp * ctx.resources.displayMetrics.density + 0.5f).toInt()
        appDockBackdrop.show(navH)
    }

    private fun setDockGlassOverlayActive(active: Boolean) {
        val pkg = OemTargetProfile.dockRroPkg
        if (pkg.isBlank() || dockRroDesiredActive == active) return
        dockRroDesiredActive = active
        Thread {
            runCatching {
                val sm = Class.forName("android.os.ServiceManager")
                val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: return@runCatching
                val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
                val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching
                om.javaClass.getMethod(
                    "setEnabled",
                    String::class.java,
                    Boolean::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(om, pkg, active, 0)
            }.onFailure {
                Log.w(TAG, "setDockGlassOverlayActive($active) failed", it)
            }
        }.start()
    }

    // ------------------------------------------------------------------ 第1屏统一分栏：高德画中画 | 长按调节条 | 媒体播放卡片

    private fun attachSplitHomeCard(hostView: ViewGroup, ctx: Context) {
        if (hostView.findViewWithTag<View>(TAG_PIP_OVERLAY) != null) return
        ensureBackendStarted(ctx.applicationContext)

        val night = isNightMode(ctx)
        val pal = if (night) Palettes.night else Palettes.day
        Skin.apply(pal)

        val ratioStore = PipRatioStore(ctx)
        var currentRatio = ratioStore.read(dual = false).coerceIn(OEM_MIN_SPLIT_RATIO, OEM_MAX_SPLIT_RATIO)
        var sidesSwapped = ratioStore.readSidesSwapped()

        // 彻底禁用原厂 LauncherAppWidgetHostView 的长按拖拽，避免长按画中画/媒体卡/调节条时
        // 触发系统整卡拖拽导致 ActivityView 被摘除、高德弹出全屏。
        hostView.isLongClickable = false
        hostView.setOnLongClickListener(null)
        val cancelHostLongPress = {
            runCatching {
                val helper = readField(hostView, "mLongPressHelper")
                helper?.javaClass?.getMethod("cancelLongPress")?.invoke(helper)
            }
            Unit
        }

        val splitRow = object : LinearLayout(ctx) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                cancelHostLongPress()
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            tag = TAG_PIP_OVERLAY
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
        }

        // ---- 左侧：高德画中画（禁止外层 Widget/Workspace 抢占地图触摸与拖拽） ----
        val pipContainer = object : FrameLayout(ctx) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            // 严禁给 SurfaceView 宿主容器垫不透明白底，否则窗口重排时会出现白色半透明遮盖；
            // 仅用 ViewOutlineProvider 做圆角裁剪。
            setBackgroundColor(Color.TRANSPARENT)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, dp(ctx, 16))
                }
            }
            clipToOutline = true
            isClickable = false
        }

        val pip = PipSurface(ctx, Palettes.night).apply {
            role = PipSurface.ROLE_MAIN
            cornerRadius = dp(ctx, 16)
            skipOffscreenShift = true
            setContentVisible(false)
            disableHeaderOverlay()
            onOpenFullscreen = {
                pkg ->
                if (!moveHostToMainDisplayForFullscreen()) {
                    notifyUserOpenedFullscreen()
                    launchFullscreen(ctx, pkg)
                }
            }
        }
        pipContainer.addView(
            pip,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dpInt(ctx, 12), dpInt(ctx, 6), dpInt(ctx, 10), dpInt(ctx, 6))
            background = roundRect(0x9910151C.toInt(), dp(ctx, 18))
        }
        val title = TextView(ctx).apply {
            text = "高德画中画"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(ctx, 13f))
            typeface = Typeface.DEFAULT_BOLD
        }
        topBar.addView(title)

        val refreshBtn = pillAction(ctx, "刷新") {
            val pkg = activePipPkg ?: detectAmapPackage(ctx)
            if (pkg != null) {
                pip.manualRefresh(pkg, "高德地图")
            }
        }
        topBar.addView(refreshBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpInt(ctx, 10) })

        val swapBtn = pillAction(ctx, "⇄ 换位") {
            sidesSwapped = !sidesSwapped
            ratioStore.writeSidesSwapped(sidesSwapped)
            // 由下方的 applySplitOrder 统一重排左右位置并刷新 ActivityView 坐标
            splitRow.tag = TAG_PIP_OVERLAY
        }
        topBar.addView(swapBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpInt(ctx, 8) })

        val fullBtn = TextView(ctx).apply {
            text = "⛶ 全屏"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(ctx, 13f))
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dpInt(ctx, 12), dpInt(ctx, 5), dpInt(ctx, 12), dpInt(ctx, 5))
            background = roundRect(0xFF00B8A0.toInt(), dp(ctx, 14))
            isClickable = true
            setOnClickListener {
                val pkg = activePipPkg ?: detectAmapPackage(ctx)
                if (pkg != null) {
                    if (!pip.moveHostToMainDisplayForFullscreen()) {
                        pip.notifyUserOpenedFullscreen()
                        launchFullscreen(ctx, pkg)
                    }
                }
            }
        }
        topBar.addView(fullBtn, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dpInt(ctx, 8) })

        pipContainer.addView(
            topBar,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                topMargin = dpInt(ctx, 10)
                rightMargin = dpInt(ctx, 10)
            },
        )

        // ---- 右侧：媒体播放卡片 ----
        val mediaCard = OemMediaCard(ctx, night)

        // ---- 中间：长按调节条（复用 CarDesk PipDividerView） ----
        val dividerW = dpInt(ctx, 32)
        val divider = PipDividerView(ctx).apply {
            dualMode = false
            this.sidesSwapped = sidesSwapped
            gestureEnabled = true
            ratioProvider = { currentRatio }
            onSingleTap = {
                val pkg = activePipPkg ?: detectAmapPackage(ctx)
                if (pkg != null) {
                    if (!pip.moveHostToMainDisplayForFullscreen()) {
                        pip.notifyUserOpenedFullscreen()
                        launchFullscreen(ctx, pkg)
                    }
                }
            }
        }
        val dividerSlot = FrameLayout(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            addView(
                divider,
                FrameLayout.LayoutParams(
                    PipDividerView.HANDLE_W,
                    PipDividerView.HANDLE_H,
                    Gravity.CENTER,
                ),
            )
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.width > 0 && v.height > 0) {
                    v.touchDelegate = TouchDelegate(Rect(0, 0, v.width, v.height), divider)
                }
            }
        }

        fun applySplitRatio(rawRatio: Float, commit: Boolean) {
            val clamped = rawRatio.coerceIn(OEM_MIN_SPLIT_RATIO, OEM_MAX_SPLIT_RATIO)
            currentRatio = clamped
            (pipContainer.layoutParams as? LinearLayout.LayoutParams)?.weight = clamped
            (mediaCard.layoutParams as? LinearLayout.LayoutParams)?.weight = 1f - clamped
            splitRow.requestLayout()
            if (commit) {
                ratioStore.write(dual = false, ratio = clamped)
                splitRow.postDelayed({ pip.notifyLocationChanged() }, 100L)
                Log.i(TAG, "committed page-1 split ratio=$clamped")
            }
        }

        fun layoutSplitChildren() {
            splitRow.removeAllViews()
            divider.sidesSwapped = sidesSwapped
            val pipLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, currentRatio)
            val divLp = LinearLayout.LayoutParams(dividerW, ViewGroup.LayoutParams.MATCH_PARENT)
            val mediaLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - currentRatio)
            if (sidesSwapped) {
                splitRow.addView(mediaCard, mediaLp)
                splitRow.addView(dividerSlot, divLp)
                splitRow.addView(pipContainer, pipLp)
            } else {
                splitRow.addView(pipContainer, pipLp)
                splitRow.addView(dividerSlot, divLp)
                splitRow.addView(mediaCard, mediaLp)
            }
            splitRow.requestLayout()
            splitRow.postDelayed({ pip.notifyLocationChanged() }, 150L)
            Log.i(TAG, "updated page-2 split order: sidesSwapped=$sidesSwapped ratio=$currentRatio")
        }

        swapBtn.setOnClickListener {
            sidesSwapped = !sidesSwapped
            ratioStore.writeSidesSwapped(sidesSwapped)
            layoutSplitChildren()
        }

        divider.onRatioChanged = { raw -> applySplitRatio(raw, commit = false) }
        divider.onRatioCommitted = { raw -> applySplitRatio(raw, commit = true) }

        layoutSplitChildren()
        splitRow.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val dragW = (v.width - dividerW).coerceAtLeast(1).toFloat()
            divider.totalDragWidth = dragW
        }

        hostView.addView(
            splitRow,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        // 隐藏原厂静态导航 Widget 的白底 RemoteViews，避免刷新或切回时糊住 SurfaceView
        if (hostView is AppWidgetHostView) {
            keepOverlayOnTop(hostView, splitRow, hideSiblings = true)
        }

        activePipRef?.get()?.let { old ->
            if (old !== pip) runCatching { old.release("oem_pip_replaced") }
        }
        activePipRef = WeakReference(pip)
        activeMediaCardRef?.get()?.detach()
        activeMediaCardRef = WeakReference(mediaCard)

        val amapPkg = detectAmapPackage(ctx)
        activePipPkg = amapPkg
        if (amapPkg == null) {
            pip.showPlaceholder("未检测到高德地图车机版")
        }
        // 不在此处提前定时启动高德；等 ensureWallpaperScenePage() 将第 1 页壁纸页挂载完毕并注册
        // hookWorkspaceScrollForPip() 后，由 syncPipWithWorkspace() 在用户进入第 2 页时按真实屏内坐标懒加载。
    }

    @JvmStatic
    fun openVehicleDetail(ctx: Context) {
        val activity = launcherActivityRef?.get() ?: (ctx as? Activity) ?: return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (activeVehiclePageRef?.get() != null) return

        runCatching {
            val prefs = Prefs(activity.applicationContext)
            val pal = resolveActivePalette(activity, prefs)
            val page = VehiclePage(activity, pal).apply {
                tag = TAG_VEHICLE_PAGE_OVERLAY
                carModel = prefs.carModel
                onClose = { closeVehicleDetail() }
                onOpenClimate = {
                    closeVehicleDetail()
                    openEnhancedSettings(activity)
                }
                onOpenOem = {
                    closeVehicleDetail()
                    openEnhancedSettings(activity)
                }
            }
            val info = VehicleSignalSampler.snapshot() ?: VehicleSignalSampler.ensureSnapshot()
            page.bind(info)

            mountDesignOverlay(content, page)
            activeVehiclePageRef = WeakReference(page)
            Log.i(TAG, "opened VehiclePage detail overlay")
        }.onFailure {
            Log.e(TAG, "openVehicleDetail failed", it)
            Toast.makeText(ctx, "打开车况详情失败", Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun closeVehicleDetail() {
        val page = activeVehiclePageRef?.get()
        if (page != null) {
            (page.parent as? ViewGroup)?.removeView(page)
        }
        activeVehiclePageRef = null
    }

    private fun syncDoorAlert(activity: Activity, info: VehicleInfo) {
        val items = DoorAlert.openItems(info.doorsClosed, info.hoodClosed, info.trunkClosed)
        val existing = activeDoorAlertRef?.get()
        if (items.isEmpty()) {
            if (existing != null) {
                closeDoorAlert()
                Log.i(TAG, "all doors closed -> auto-dismissed DoorAlertDialog")
            }
            doorAlertDismissed = false
            lastDoorSignature = null
            return
        }

        val signature = items.joinToString(",") { "${it.kind.name}:${it.index}" }
        val prefs = Prefs(activity.applicationContext)
        if (existing != null && existing.parent != null) {
            existing.update(
                openItems = items,
                doorsClosed = info.doorsClosed,
                windowsOpen = info.windowsOpen,
                hoodClosed = info.hoodClosed,
                trunkClosed = info.trunkClosed,
                carModel = prefs.carModel,
            )
            lastDoorSignature = signature
            return
        }

        if (doorAlertDismissed && signature == lastDoorSignature) return
        lastDoorSignature = signature
        doorAlertDismissed = false

        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val pal = resolveActivePalette(activity, prefs)
        val dialog = DoorAlertDialog(
            context = activity,
            pal = pal,
            openItems = items,
            doorsClosed = info.doorsClosed,
            windowsOpen = info.windowsOpen,
            hoodClosed = info.hoodClosed,
            trunkClosed = info.trunkClosed,
            carModel = prefs.carModel,
        ).apply {
            tag = TAG_DOOR_ALERT_OVERLAY
            onClose = {
                doorAlertDismissed = true
                closeDoorAlert()
            }
        }
        mountDesignOverlay(content, dialog)
        activeDoorAlertRef = WeakReference(dialog)
        Log.i(TAG, "shown DoorAlertDialog: $signature")
    }

    private fun closeDoorAlert() {
        val dialog = activeDoorAlertRef?.get()
        if (dialog != null) {
            (dialog.parent as? ViewGroup)?.removeView(dialog)
        }
        activeDoorAlertRef = null
    }

    /**
     * 桌面启动自动检测更新：延迟 [UpdateStartupCheck.CHECK_DELAY_MS] 在后台线程拉取对应车型的
     * R2 更新清单，发现新版且未被用户「稍后」跳过时，在桌面弹出 [UpdateAvailableDialog]；
     * 用户点「立即更新」后切入 [UpdateDialog] 自动下载与安装。
     */
    private fun scheduleStartupUpdateCheck(activity: Activity) {
        pendingUpdateCheck?.let { mainHandler.removeCallbacks(it) }
        val ref = WeakReference(activity)
        val r = Runnable {
            pendingUpdateCheck = null
            val act = ref.get() ?: return@Runnable
            if (act.isFinishing || act.isDestroyed || !HomeForeground.isForeground) return@Runnable
            if (activeUpdateDialogRef?.get()?.parent != null ||
                activeVehiclePageRef?.get()?.parent != null ||
                activeDoorAlertRef?.get()?.parent != null
            ) {
                return@Runnable
            }
            val appCtx = act.applicationContext
            val prefs = Prefs(appCtx)
            UpdateStartupCheck.maybeCheck(appCtx, prefs) { release ->
                showUpdateAvailableDialog(release)
            }
        }
        pendingUpdateCheck = r
        mainHandler.postDelayed(r, UpdateStartupCheck.CHECK_DELAY_MS)
    }

    private fun showUpdateAvailableDialog(release: R2Release) {
        val activity = launcherActivityRef?.get() ?: return
        if (activity.isFinishing || activity.isDestroyed || !HomeForeground.isForeground) return
        if (activeUpdateDialogRef?.get()?.parent != null ||
            activeVehiclePageRef?.get()?.parent != null ||
            activeDoorAlertRef?.get()?.parent != null
        ) {
            return
        }
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        runCatching {
            val prefs = Prefs(activity.applicationContext)
            val pal = resolveActivePalette(activity, prefs)
            val dialog = UpdateAvailableDialog(activity, pal, release).apply {
                tag = TAG_UPDATE_DIALOG_OVERLAY
                onUpdate = {
                    closeUpdateDialog()
                    Logx.event(LogTags.SETTING, "启动更新：用户选择立即更新", "version" to release.version)
                    val update = UpdateDialog(
                        activity,
                        pal,
                        autoDownload = release,
                        channel = AppUpdate.normalizeChannel(prefs.updateChannel),
                    ).apply {
                        tag = TAG_UPDATE_DIALOG_OVERLAY
                        onClose = { closeUpdateDialog() }
                    }
                    mountDesignOverlay(content, update)
                    activeUpdateDialogRef = WeakReference(update)
                }
                onLater = {
                    prefs.updateSkippedVersionCode = release.versionCode
                    Logx.event(LogTags.SETTING, "启动更新：用户选择稍后", "versionCode" to release.versionCode)
                    closeUpdateDialog()
                }
            }
            mountDesignOverlay(content, dialog)
            activeUpdateDialogRef = WeakReference(dialog)
        }.onFailure {
            Logx.w(LogTags.SETTING, "弹出桌面更新提示框失败", it)
        }
    }

    private fun closeUpdateDialog() {
        val dialog = activeUpdateDialogRef?.get()
        if (dialog != null) {
            (dialog.parent as? ViewGroup)?.removeView(dialog)
        }
        activeUpdateDialogRef = null
    }

    private fun mountDesignOverlay(content: ViewGroup, overlay: View) {
        content.addView(
            overlay,
            FrameLayout.LayoutParams(Design.W.toInt(), Design.H.toInt()),
        )
        content.post {
            val w = content.width.toFloat()
            val h = content.height.toFloat()
            if (w <= 0f || h <= 0f) return@post
            val s = minOf(w / Design.W, h / Design.H)
            overlay.pivotX = 0f
            overlay.pivotY = 0f
            overlay.scaleX = s
            overlay.scaleY = s
            overlay.translationX = (w - Design.W * s) / 2f
            overlay.translationY = (h - Design.H * s) / 2f
        }
    }

    private fun resolveActivePalette(ctx: Context, prefs: Prefs): Palette {
        val base = if (isNightMode(ctx)) Palettes.night else Palettes.day
        val accent = prefs.accentColor
        val pal = if (accent != 0) base.copy(accent = accent) else base
        Skin.apply(pal, dialogPal = pal, dockOpacity = prefs.dockOpacity)
        return pal
    }

    @JvmStatic
    fun openEnhancedSettings(ctx: Context, openDialog: String? = null) {
        runCatching {
            val intent = Intent().apply {
                component = ComponentName(ctx.packageName, "com.cardesk.launcher.oem.OemSettingsActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!openDialog.isNullOrBlank()) {
                    putExtra(OemSettingsActivity.EXTRA_OPEN_DIALOG, openDialog)
                }
            }
            ctx.startActivity(intent)
        }.onFailure {
            Log.e(TAG, "openEnhancedSettings failed", it)
            Toast.makeText(ctx, "打开增强设置失败", Toast.LENGTH_SHORT).show()
        }
    }

    private fun launchFullscreen(ctx: Context, pkg: String) {
        runCatching {
            val launch = ctx.packageManager.getLaunchIntentForPackage(pkg) ?: return
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val opts = ActivityOptions.makeBasic()
                opts.launchDisplayId = Display.DEFAULT_DISPLAY
                ctx.startActivity(launch, opts.toBundle())
            } else {
                ctx.startActivity(launch)
            }
        }.onFailure {
            Log.w(TAG, "launchFullscreen failed: $pkg", it)
        }
    }

    // ------------------------------------------------------------------ 媒体播放卡片（对齐 CarDesk 导航页）

    private class OemMediaCard(
        context: Context,
        initialNight: Boolean,
        private val compact: Boolean = false,
    ) : LinearLayout(context),
        MusicController.Listener,
        MusicController.ActionStateListener {

        private var night: Boolean = initialNight
        private var headerTitle: TextView
        private var eqBars: OemEqBarsView
        private var settingsBtn: FrameLayout
        private var settingsIcon: OemIconView
        private var coverWrap: FrameLayout
        private var coverFallbackIcon: OemIconView
        private var lyricBox: LinearLayout
        private var compactEqBars: OemEqBarsView? = null

        private val sourceBadge: TextView
        private val coverView: ImageView
        private val titleView: TextView
        private val artistView: TextView
        private val lyricPrevView: TextView
        private val lyricMainView: TextView
        private val lyricNextView: TextView
        private val progressBar: OemPillProgressBar
        private val timeCurView: TextView
        private val timeTotalView: TextView
        private val btnFav: FrameLayout?
        private val iconFav: OemIconView?
        private val btnPrev: FrameLayout
        private val iconPrev: OemIconView
        private val btnPlay: FrameLayout
        private val iconPlay: OemIconView
        private val btnNext: FrameLayout
        private val iconNext: OemIconView
        private val btnMode: FrameLayout?
        private val iconMode: OemIconView?

        private var currentTrack: TrackInfo? = null
        private var currentFav = MediaActions.FavoriteState.UNKNOWN
        private var currentMode = MediaActions.PlayModeState.UNKNOWN

        init {
            orientation = VERTICAL
            clipToOutline = true
            if (compact) {
                setPadding(oemDpInt(context, 16), oemDpInt(context, 14), oemDpInt(context, 16), oemDpInt(context, 14))
            } else {
                setPadding(oemDpInt(context, 22), oemDpInt(context, 18), oemDpInt(context, 22), oemDpInt(context, 18))
            }
            isClickable = true

            // 顶栏：律动波形 + 标题 + 来源胶囊 + 设置图标按钮
            val header = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            eqBars = OemEqBarsView(context)
            header.addView(eqBars, LayoutParams(oemDpInt(context, 22), oemDpInt(context, 18)))

            headerTitle = TextView(context).apply {
                text = "媒体播放"
                setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, if (compact) 18f else 22f))
                typeface = Typeface.DEFAULT_BOLD
            }
            header.addView(headerTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = oemDpInt(context, 10)
            })

            sourceBadge = TextView(context).apply {
                text = "通用音乐"
                setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, if (compact) 14f else 15f))
                typeface = Typeface.DEFAULT_BOLD
                setPadding(
                    oemDpInt(context, if (compact) 10 else 14),
                    oemDpInt(context, if (compact) 4 else 5),
                    oemDpInt(context, if (compact) 10 else 14),
                    oemDpInt(context, if (compact) 4 else 5),
                )
                isClickable = true
                setOnClickListener { openCurrentPlayer() }
            }
            header.addView(sourceBadge)

            settingsIcon = OemIconView(context, OemIcon.SETTINGS)
            val sBtnSz = oemDpInt(context, if (compact) 34 else 38)
            val sIconSz = oemDpInt(context, if (compact) 18 else 20)
            settingsBtn = FrameLayout(context).apply {
                isClickable = true
                setOnClickListener { openEnhancedSettings(context) }
                addView(settingsIcon, FrameLayout.LayoutParams(sIconSz, sIconSz, Gravity.CENTER))
            }
            header.addView(settingsBtn, LayoutParams(sBtnSz, sBtnSz).apply { leftMargin = oemDpInt(context, 8) })
            addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

            coverFallbackIcon = OemIconView(context, OemIcon.DISC, strokeWeight = 1.7f)
            coverView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                isClickable = true
                setOnClickListener { openCurrentPlayer() }
            }
            coverWrap = FrameLayout(context).apply {
                clipToOutline = true
                isClickable = true
                setOnClickListener { openCurrentPlayer() }
                val discSz = oemDpInt(context, if (compact) 42 else 74)
                addView(coverFallbackIcon, FrameLayout.LayoutParams(discSz, discSz, Gravity.CENTER))
                addView(coverView, FrameLayout.LayoutParams(-1, -1))
            }

            if (compact) {
                // 1×1 紧凑版：左封面 + 右歌名/歌手/进度条 + 独立大字歌词栏 + 3 大核心控制键
                titleView = TextView(context).apply {
                    text = "暂无播放"
                    gravity = Gravity.START
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 21f))
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                artistView = TextView(context).apply {
                    text = "点击播放开始听歌"
                    gravity = Gravity.START
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 15f))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                progressBar = OemPillProgressBar(context).apply {
                    max = 1000
                    progress = 0
                }
                timeCurView = TextView(context).apply { visibility = View.GONE }
                timeTotalView = TextView(context).apply { visibility = View.GONE }

                val infoCol = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(titleView, LayoutParams(-1, -2))
                    addView(artistView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 3) })
                    addView(progressBar, LayoutParams(-1, oemDpInt(context, 7)).apply { topMargin = oemDpInt(context, 10) })
                }
                val heroRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    addView(coverWrap, LayoutParams(oemDpInt(context, 90), oemDpInt(context, 90)))
                    addView(infoCol, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 14) })
                }
                addView(heroRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 10) })

                // 独立磨砂大字歌词栏
                lyricPrevView = TextView(context).apply { visibility = View.GONE }
                lyricNextView = TextView(context).apply { visibility = View.GONE }
                compactEqBars = OemEqBarsView(context)
                lyricMainView = TextView(context).apply {
                    text = "等待歌词同步"
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 24f))
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                lyricBox = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(oemDpInt(context, 14), oemDpInt(context, 10), oemDpInt(context, 14), oemDpInt(context, 10))
                    addView(compactEqBars, LayoutParams(oemDpInt(context, 18), oemDpInt(context, 16)))
                    addView(lyricMainView, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
                }
                addView(lyricBox, LayoutParams(-1, 0, 1f).apply {
                    topMargin = oemDpInt(context, 10)
                    bottomMargin = oemDpInt(context, 10)
                })

                // 1×1 底部 5 键矢量播控栏（收藏 / 上一首 / 播放暂停 / 下一首 / 播放顺序，纯矢量图标零 Emoji）
                val controls = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                }
                val btnH = oemDpInt(context, 52)
                val btnGap = oemDpInt(context, 8)
                val pFav = vectorBtn(OemIcon.HEART, 22) { MusicController.get().toggleFavorite() }
                btnFav = pFav.first; iconFav = pFav.second
                val pPrev = vectorBtn(OemIcon.PREV, 22) { MusicController.get().previous() }
                btnPrev = pPrev.first; iconPrev = pPrev.second
                val pPlay = vectorBtn(OemIcon.PLAY, 26) { MusicController.get().playPause("原车桌面媒体卡") }
                btnPlay = pPlay.first; iconPlay = pPlay.second
                val pNext = vectorBtn(OemIcon.NEXT, 22) { MusicController.get().next() }
                btnNext = pNext.first; iconNext = pNext.second
                val pMode = vectorBtn(OemIcon.REPEAT, 22) { MusicController.get().cyclePlayMode() }
                btnMode = pMode.first; iconMode = pMode.second
                controls.addView(btnFav, LayoutParams(0, btnH, 1f).apply { rightMargin = btnGap })
                controls.addView(btnPrev, LayoutParams(0, btnH, 1f).apply { rightMargin = btnGap })
                controls.addView(btnPlay, LayoutParams(0, btnH, 1.35f).apply { rightMargin = btnGap })
                controls.addView(btnNext, LayoutParams(0, btnH, 1f).apply { rightMargin = btnGap })
                controls.addView(btnMode, LayoutParams(0, btnH, 1f))
                addView(controls, LayoutParams(-1, -2))
            } else {
                // 1×2 标准版：适度收紧封面为超大号 3 行歌词留出充裕舞台
                addView(
                    coverWrap,
                    LayoutParams(oemDpInt(context, 180), oemDpInt(context, 180)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = oemDpInt(context, 14)
                    },
                )

                titleView = TextView(context).apply {
                    text = "暂无播放"
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 24f))
                    typeface = Typeface.DEFAULT_BOLD
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                artistView = TextView(context).apply {
                    text = "点击播放开始听歌"
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 16f))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                addView(titleView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 14) })
                addView(artistView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 4) })

                // 磨砂玻璃 3 行超大歌词舞台
                lyricPrevView = TextView(context).apply {
                    text = ""
                    gravity = Gravity.CENTER
                    alpha = 0.72f
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 22f))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                lyricMainView = TextView(context).apply {
                    text = ""
                    gravity = Gravity.CENTER
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 34f))
                    typeface = Typeface.DEFAULT_BOLD
                    setLineSpacing(oemDp(context, 4), 1f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                lyricNextView = TextView(context).apply {
                    text = ""
                    gravity = Gravity.CENTER
                    alpha = 0.80f
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 23f))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                lyricBox = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(oemDpInt(context, 14), oemDpInt(context, 14), oemDpInt(context, 14), oemDpInt(context, 14))
                    addView(lyricPrevView, LayoutParams(-1, -2))
                    addView(lyricMainView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 12) })
                    addView(lyricNextView, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 12) })
                }
                addView(lyricBox, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                    topMargin = oemDpInt(context, 14)
                    bottomMargin = oemDpInt(context, 14)
                })

                // 进度条 + 时间
                val progRow = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                timeCurView = TextView(context).apply {
                    text = "00:00"
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 14f))
                }
                progressBar = OemPillProgressBar(context).apply {
                    max = 1000
                    progress = 0
                }
                timeTotalView = TextView(context).apply {
                    text = "00:00"
                    setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 14f))
                }
                progRow.addView(timeCurView)
                progRow.addView(progressBar, LayoutParams(0, oemDpInt(context, 8), 1f).apply {
                    leftMargin = oemDpInt(context, 10)
                    rightMargin = oemDpInt(context, 10)
                })
                progRow.addView(timeTotalView)
                addView(progRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                // 底部 5 键矢量播控栏（零 Emoji）
                val controls = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER
                }
                val btnH = oemDpInt(context, 60)
                val btnGap = oemDpInt(context, 10)
                val pFav = vectorBtn(OemIcon.HEART, 24) { MusicController.get().toggleFavorite() }
                btnFav = pFav.first; iconFav = pFav.second
                val pPrev = vectorBtn(OemIcon.PREV, 24) { MusicController.get().previous() }
                btnPrev = pPrev.first; iconPrev = pPrev.second
                val pPlay = vectorBtn(OemIcon.PLAY, 28) { MusicController.get().playPause("原车桌面媒体卡") }
                btnPlay = pPlay.first; iconPlay = pPlay.second
                val pNext = vectorBtn(OemIcon.NEXT, 24) { MusicController.get().next() }
                btnNext = pNext.first; iconNext = pNext.second
                val pMode = vectorBtn(OemIcon.REPEAT, 24) { MusicController.get().cyclePlayMode() }
                btnMode = pMode.first; iconMode = pMode.second

                controls.addView(btnFav, LayoutParams(0, btnH, 1f).apply { rightMargin = btnGap })
                controls.addView(btnPrev, LayoutParams(0, btnH, 1f).apply { rightMargin = btnGap })
                controls.addView(btnPlay, LayoutParams(0, btnH, 1.35f).apply { rightMargin = btnGap })
                controls.addView(btnNext, LayoutParams(0, btnH, 1f).apply { rightMargin = btnGap })
                controls.addView(btnMode, LayoutParams(0, btnH, 1f))
                addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = oemDpInt(context, 14)
                })
            }

            applyTheme()
            MusicController.get().addListener(this)
            MusicController.get().addActionStateListener(this)
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            val nowNight = oemIsNight(context)
            if (nowNight != night) {
                night = nowNight
                applyTheme()
            }
        }

        private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

        private fun applyTheme() {
            val p = pal()
            background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
            headerTitle.setTextColor(p.textMain)
            eqBars.setState(currentTrack?.playing == true, p.accent)
            compactEqBars?.setState(currentTrack?.playing == true, p.accent)
            sourceBadge.setTextColor(p.accent)
            sourceBadge.background = oemCardBg(context, p.accentSoft, p.accentBorder, oemDp(context, 14))
            settingsBtn.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
            settingsIcon.setColor(p.textSub)
            coverWrap.background = oemCardBg(context, p.softBg, p.border, oemDp(context, if (compact) 14 else 20))
            coverFallbackIcon.setColor(p.accent)
            titleView.setTextColor(p.textMain)
            artistView.setTextColor(p.textSub)
            lyricBox.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 14))
            lyricPrevView.setTextColor(p.textSub)
            lyricMainView.setTextColor(p.accent)
            lyricNextView.setTextColor(p.textSub)
            progressBar.setColors(if (night) 0x26FFFFFF else 0x1A0F172A, p.accent)
            timeCurView.setTextColor(p.textSub)
            timeTotalView.setTextColor(p.textSub)
            btnFav?.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            iconFav?.setColor(if (currentFav.isFavorited) 0xFFE53935.toInt() else p.textSub)
            btnPrev.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            iconPrev.setColor(p.textMain)
            btnPlay.background = oemPillBg(p.accent, oemDp(context, 12))
            iconPlay.setColor(Color.WHITE)
            btnNext.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            iconNext.setColor(p.textMain)
            btnMode?.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
            iconMode?.setColor(p.textSub)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            MusicController.get().addListener(this)
            MusicController.get().addActionStateListener(this)
        }

        fun detach() {
            MusicController.get().removeListener(this)
            MusicController.get().removeActionStateListener(this)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            detach()
        }

        override fun onMediaChanged(track: TrackInfo?) {
            post {
                val p = pal()
                currentTrack = track
                val isPlaying = track?.playing == true
                eqBars.setState(isPlaying, p.accent)
                compactEqBars?.setState(isPlaying, p.accent)
                if (track == null || track.title.isBlank()) {
                    sourceBadge.text = "通用音乐"
                    titleView.text = "暂无播放"
                    artistView.text = "点击播放开始听歌"
                    coverView.setImageBitmap(null)
                    coverFallbackIcon.visibility = View.VISIBLE
                    progressBar.progress = 0
                    timeCurView.text = "00:00"
                    timeTotalView.text = "00:00"
                    iconPlay.setIcon(OemIcon.PLAY)
                    return@post
                }
                sourceBadge.text = labelForPkg(track.pkg)
                titleView.text = track.title
                artistView.text = track.artist.ifBlank { labelForPkg(track.pkg) }
                if (track.artwork != null && !track.artwork.isRecycled) {
                    coverView.setImageBitmap(track.artwork)
                    coverFallbackIcon.visibility = View.GONE
                } else {
                    coverView.setImageBitmap(null)
                    coverFallbackIcon.visibility = View.VISIBLE
                }
                val dur = track.durationMs.coerceAtLeast(0L)
                val pos = track.positionMs.coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
                progressBar.progress = if (dur > 0L) ((pos * 1000L) / dur).toInt().coerceIn(0, 1000) else 0
                timeCurView.text = fmtTime(pos)
                timeTotalView.text = fmtTime(dur)
                iconPlay.setIcon(if (isPlaying) OemIcon.PAUSE else OemIcon.PLAY)
            }
        }

        override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) {
            post {
                if (timeline != null && !timeline.isEmpty) {
                    if (index in timeline.lines.indices) {
                        lyricPrevView.text = timeline.lines.getOrNull(index - 1)?.text ?: ""
                        lyricMainView.text = timeline.lines[index].text
                        lyricNextView.text = timeline.lines.getOrNull(index + 1)?.text ?: ""
                    } else {
                        lyricPrevView.text = ""
                        lyricMainView.text = timeline.lines[0].text
                        lyricNextView.text = timeline.lines.getOrNull(1)?.text ?: ""
                    }
                    return@post
                }
                val fallback = MusicController.get().lyricState
                lyricPrevView.text = ""
                lyricMainView.text = fallback.ifBlank { if (compact) "等待歌词同步" else "" }
                lyricNextView.text = ""
            }
        }

        override fun onActionStateChanged(
            favorite: MediaActions.FavoriteState,
            playMode: MediaActions.PlayModeState,
        ) {
            post {
                currentFav = favorite
                currentMode = playMode
                val favOn = favorite.isFavorited
                iconFav?.setIcon(if (favOn) OemIcon.HEART_FILLED else OemIcon.HEART)
                iconFav?.setColor(if (favOn) 0xFFE53935.toInt() else pal().textSub)
                iconMode?.setIcon(
                    when (playMode.mode) {
                        MediaActions.PlayMode.REPEAT_ONE -> OemIcon.REPEAT_ONE
                        MediaActions.PlayMode.SHUFFLE -> OemIcon.SHUFFLE
                        else -> OemIcon.REPEAT
                    },
                )
            }
        }

        private fun openCurrentPlayer() {
            val prefs = runCatching { Prefs(context.applicationContext) }.getOrNull()
            val fallbackPkg = listOfNotNull(
                prefs?.musicSource?.let { MediaSources.PRIMARY_PACKAGES[it] },
                prefs?.defaultMusicSource?.let { MediaSources.PRIMARY_PACKAGES[it] },
                "com.tencent.qqmusiccar",
            ).firstOrNull { p ->
                runCatching { context.packageManager.getLaunchIntentForPackage(p) != null }.getOrDefault(false)
            } ?: "com.tencent.qqmusiccar"
            val pkg = currentTrack?.pkg?.takeIf { it.isNotBlank() } ?: fallbackPkg
            launchFullscreen(context, pkg)
        }

        private fun labelForPkg(pkg: String): String = when {
            pkg.contains("qqmusic", ignoreCase = true) -> "QQ 音乐"
            pkg.contains("netease", ignoreCase = true) -> "网易云"
            pkg.contains("luna", ignoreCase = true) -> "汽水音乐"
            pkg.contains("jimu", ignoreCase = true) -> "积木音乐"
            pkg.contains("kugou", ignoreCase = true) -> "酷狗音乐"
            else -> "车机媒体"
        }

        private fun fmtTime(ms: Long): String {
            val sec = (ms / 1000L).coerceAtLeast(0L)
            return String.format("%02d:%02d", sec / 60L, sec % 60L)
        }

        private fun vectorBtn(icon: OemIcon, iconDp: Int, onClick: () -> Unit): Pair<FrameLayout, OemIconView> {
            val iv = OemIconView(context, icon)
            val sz = oemDpInt(context, iconDp)
            val box = FrameLayout(context).apply {
                isClickable = true
                setOnClickListener { onClick() }
                addView(iv, FrameLayout.LayoutParams(sz, sz, Gravity.CENTER))
            }
            return box to iv
        }
    }

    // ------------------------------------------------------------------ 卡片库独立增强卡片挂载（支持 1×1 ↔ 1×2 实时热切）

    private fun attachCustomLibraryCard(
        hostView: AppWidgetHostView,
        ctx: Context,
        activity: Activity?,
        kind: OemWidgetKind,
        widgetInfo: Any,
        compact1x1: Boolean,
    ) {
        ensureBackendStarted(ctx.applicationContext)

        val supportsDualSize = kind != OemWidgetKind.AMAP_PIP && kind != OemWidgetKind.VEHICLE_STATUS
        val resizeThresholdPx = dpInt(ctx, 560)
        val initialCompact = if (supportsDualSize && hostView.height > 0) {
            hostView.height < resizeThresholdPx
        } else {
            compact1x1
        }

        fun createInnerCard(isCompact: Boolean): View {
            val night = isNightMode(ctx)
            return when (kind) {
                OemWidgetKind.QUICK_CONTROL -> OemQuickControlCard(
                    context = ctx,
                    initialNight = night,
                    compact = isCompact,
                ).also {
                    activeVehicleCardRef?.get()?.detachObserver()
                    activeVehicleCardRef = WeakReference(it)
                }
                OemWidgetKind.MUSIC_LYRIC -> OemMediaCard(ctx, night, compact = isCompact)
                OemWidgetKind.VEHICLE_STATUS -> OemVehicleStateWidgetCard(
                    context = ctx,
                    initialNight = night,
                    onOpenVehicleDetail = { openVehicleDetail(activity ?: ctx) },
                )
                OemWidgetKind.CLIMATE -> OemCabinControlWidgetCard(ctx, night, compact = isCompact)
                OemWidgetKind.QUICK_APPS -> OemQuickAppsCard(ctx, night, compact = isCompact)
                OemWidgetKind.CARLINK_FUSION -> OemCarLinkFusionCard(ctx, night, compact = isCompact)
                OemWidgetKind.CLOCK_WEATHER -> OemClockWeatherCard(ctx, night, compact = isCompact)
                OemWidgetKind.TRIP_ENERGY -> OemRangeEnergyWidgetCard(ctx, night, compact = isCompact) {
                    openVehicleDetail(activity ?: ctx)
                }
                OemWidgetKind.AMAP_PIP -> {
                    val pkg = detectAmapPackage(ctx) ?: "com.autonavi.amapauto"
                    val initSpanX = readAmapPipSpanX(ctx)
                    OemAmapPipCard(ctx, pkg, night, initialSpanX = initSpanX).also { pipCard ->
                        activeLibraryPipCardRef = WeakReference(pipCard)
                        activePipRef = WeakReference(pipCard.pipSurface)
                        activePipPkg = pkg
                        pipCard.onToggleSpan = { nextSpanX ->
                            saveAmapPipSpanX(ctx, nextSpanX)
                            applyWideHostViewSpan(widgetInfo, hostView, nextSpanX, "AMAP_PIP")
                            pipCard.postDelayed({ pipCard.pipSurface.notifyLocationChanged() }, 150L)
                            Logx.i(LogTags.HOME, "切换高德画中画卡片尺寸", "span" to "${nextSpanX}x2")
                        }
                        pipCard.onDetachedCallback = { surface ->
                            if (activePipRef?.get() === surface) {
                                activePipRef = null
                            }
                            if (activeLibraryPipCardRef?.get() === pipCard) {
                                activeLibraryPipCardRef = null
                            }
                            if (activeCustomHostByKind[kind]?.get() === hostView) {
                                activeCustomHostByKind.remove(kind)
                            }
                        }
                        pipCard.post {
                            val act = activity ?: launcherActivityRef?.get() ?: return@post
                            val decor = act.window?.decorView as? ViewGroup ?: return@post
                            val ws = findViewByClassName(decor, OemTargetProfile.workspaceClassName) as? ViewGroup
                                ?: return@post
                            if (!initialDefaultPageApplied && ws.childCount > 1) {
                                val defaultIdx = resolveNavDefaultPageIndex(ws)
                                runCatching {
                                    writeIntField(ws, "mDefaultPage", defaultIdx)
                                    writeIntField(ws, "mOriginalDefaultPage", defaultIdx)
                                    ws.javaClass.getMethod("setCurrentPage", Int::class.javaPrimitiveType).invoke(ws, defaultIdx)
                                    initialDefaultPageApplied = true
                                }
                            }
                            syncPipWithWorkspace(ws)
                        }
                    }
                }
            }.apply {
                tag = kind.viewTag
            }
        }

        val insetH = dpInt(
            ctx,
            when (kind) {
                OemWidgetKind.VEHICLE_STATUS, OemWidgetKind.TRIP_ENERGY, OemWidgetKind.CLIMATE -> 12
                else -> 12
            },
        )
        val insetV = dpInt(
            ctx,
            when (kind) {
                OemWidgetKind.VEHICLE_STATUS, OemWidgetKind.TRIP_ENERGY, OemWidgetKind.CLIMATE -> 14
                else -> 20
            },
        )
        fun mountCard(isCompact: Boolean) {
            hostView.setOnHierarchyChangeListener(null)
            val prev = hostView.findViewWithTag<View>(kind.viewTag)
            if (prev != null) {
                if (prev is OemMediaCard) prev.detach()
                if (prev is OemQuickControlCard) prev.detachObserver()
                hostView.removeView(prev)
            }
            val card = createInnerCard(isCompact)
            card.visibility = View.VISIBLE
            val lp = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ).apply {
                leftMargin = insetH
                rightMargin = insetH
                topMargin = insetV
                bottomMargin = insetV
            }
            hostView.addView(card, lp)
            keepOverlayOnTop(hostView, card, hideSiblings = true)
        }

        val existing = hostView.findViewWithTag<View>(kind.viewTag)
        if (existing != null) return

        var mountedCompact = initialCompact
        mountCard(mountedCompact)

        // 实时监听编辑态 1×1 ↔ 1×2 缩放高度变化，跨阈值立即重建对应尺寸布局（零裁切、零留白）
        if (supportsDualSize) {
            var pendingSwap = false
            hostView.addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
                val h = bottom - top
                if (h <= 0) return@addOnLayoutChangeListener
                val wantCompact = h < resizeThresholdPx
                if (wantCompact != mountedCompact && !pendingSwap) {
                    pendingSwap = true
                    mountedCompact = wantCompact
                    v.post {
                        pendingSwap = false
                        if (v.isAttachedToWindow) {
                            mountCard(mountedCompact)
                            Logx.i(LogTags.HOME, "卡片实时缩放重排", "kind" to kind.name, "compact" to mountedCompact, "h" to h)
                        }
                    }
                }
            }
        }
        Log.i(TAG, "attached custom library card: kind=$kind compact=$mountedCompact")
        Logx.i(LogTags.HOME, "挂载原车卡片库自定义卡片", "kind" to kind.name, "label" to kind.label, "compact1x1" to mountedCompact)
    }

    // ------------------------------------------------------------------ 第2屏左侧整列：车控增强卡（保留兼容方法）

    private fun attachVehicleCard(hostView: AppWidgetHostView, ctx: Context) {
        if (hostView.findViewWithTag<View>(TAG_VEHICLE_OVERLAY) != null) return
        ensureBackendStarted(ctx.applicationContext)

        val card = OemQuickControlCard(
            context = ctx,
            initialNight = isNightMode(ctx),
            compact = false,
        ).apply {
            tag = TAG_VEHICLE_OVERLAY
        }
        hostView.addView(
            card,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ).apply {
                // 与左侧高德画中画保留清晰的视觉间隙
                leftMargin = dpInt(ctx, 10)
            },
        )
        keepOverlayOnTop(hostView, card, hideSiblings = true)
        activeVehicleCardRef?.get()?.detachObserver()
        activeVehicleCardRef = WeakReference(card)
        Log.i(TAG, "attached OemVehicleCard to page-2 membercenter widget slot")
    }

    private fun keepOverlayOnTop(
        hostView: AppWidgetHostView,
        overlay: View,
        hideSiblings: Boolean = false,
    ) {
        if (hideSiblings) {
            for (i in 0 until hostView.childCount) {
                val c = hostView.getChildAt(i)
                if (c != null && c !== overlay) c.visibility = View.GONE
            }
        }
        hostView.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) {
                if (child != null && child !== overlay) {
                    if (hideSiblings) child.visibility = View.GONE
                    overlay.bringToFront()
                }
            }

            override fun onChildViewRemoved(parent: View?, child: View?) = Unit
        })
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
    }

    private class OemVehicleCard(context: Context, private val night: Boolean) : LinearLayout(context) {

        private val bgCard = if (night) 0xFF1A1F29.toInt() else 0xFFFFFFFF.toInt()
        private val bgBtn = if (night) 0xFF262D3B.toInt() else 0xFFF2F5F8.toInt()
        private val bgActive = 0xFF00C2A8.toInt()
        private val textMain = if (night) 0xFFF5F7FA.toInt() else 0xFF18202A.toInt()
        private val textSub = if (night) 0xFF9AA5B4.toInt() else 0xFF6B7785.toInt()

        private val statusBadge: TextView
        private val btnHeatD: TextView
        private val btnVentD: TextView
        private val btnHeatP: TextView
        private val btnVentP: TextView
        private val btnMaxFan: TextView
        private val btnPower: TextView
        private val btnDefrostF: TextView
        private val btnDefrostR: TextView
        private val btnAc: TextView
        private val btnCirc: TextView

        private val observer: (HvacState) -> Unit = { state ->
            post { render(state) }
        }

        init {
            orientation = VERTICAL
            background = roundRect(bgCard, dp(context, 16))
            setPadding(dpInt(context, 20), dpInt(context, 18), dpInt(context, 20), dpInt(context, 18))
            isClickable = true

            // 顶栏：标题 + 状态胶囊
            val header = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val title = TextView(context).apply {
                text = "快捷车控"
                setTextColor(textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 20f))
                typeface = Typeface.DEFAULT_BOLD
            }
            header.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

            statusBadge = TextView(context).apply {
                text = "空调 待命"
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 12f))
                setPadding(dpInt(context, 10), dpInt(context, 5), dpInt(context, 10), dpInt(context, 5))
                background = roundRect(bgBtn, dp(context, 12))
            }
            header.addView(statusBadge)
            addView(header, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

            // 行 1：主驾加热 / 主驾通风
            val row1 = LinearLayout(context).apply { orientation = HORIZONTAL }
            btnHeatD = controlTile("主驾加热") { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true) }
            btnVentD = controlTile("主驾通风") { VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false) }
            row1.addView(btnHeatD, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dpInt(context, 12) })
            row1.addView(btnVentD, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(row1, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 16) })

            // 行 2：副驾加热 / 副驾通风
            val row2 = LinearLayout(context).apply { orientation = HORIZONTAL }
            btnHeatP = controlTile("副驾加热") { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, true) }
            btnVentP = controlTile("副驾通风") { VehicleController.cycleSeat(HvacIds.ZONE_PASSENGER, false) }
            row2.addView(btnHeatP, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dpInt(context, 12) })
            row2.addView(btnVentP, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(row2, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 12) })

            // 行 3：最大风挡 / 空调电源
            val row3 = LinearLayout(context).apply { orientation = HORIZONTAL }
            btnMaxFan = controlTile("最大风挡") { VehicleController.toggleMaxFan() }
            btnPower = controlTile("空调电源") { VehicleController.togglePower() }
            row3.addView(btnMaxFan, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { rightMargin = dpInt(context, 12) })
            row3.addView(btnPower, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(row3, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dpInt(context, 12) })

            // 底部 2x2 快捷芯片：前除霜 / 后除霜 / A/C / 内外循环
            val row4 = LinearLayout(context).apply { orientation = HORIZONTAL }
            btnDefrostF = miniChip("前除霜") { VehicleController.toggleDefrostFront() }
            btnDefrostR = miniChip("后除霜") { VehicleController.toggleDefrostRear() }
            row4.addView(btnDefrostF, LayoutParams(0, dpInt(context, 48), 1f).apply { rightMargin = dpInt(context, 10) })
            row4.addView(btnDefrostR, LayoutParams(0, dpInt(context, 48), 1f))
            addView(row4, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dpInt(context, 14) })

            val row5 = LinearLayout(context).apply { orientation = HORIZONTAL }
            btnAc = miniChip("A/C") { VehicleController.toggleAc() }
            btnCirc = miniChip("外循环") { VehicleController.toggleCirculation() }
            row5.addView(btnAc, LayoutParams(0, dpInt(context, 48), 1f).apply { rightMargin = dpInt(context, 10) })
            row5.addView(btnCirc, LayoutParams(0, dpInt(context, 48), 1f))
            addView(row5, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dpInt(context, 10) })

            VehicleController.addObserver(observer)
        }

        fun refreshNow() {
            render(VehicleController.state)
        }

        fun detachObserver() {
            VehicleController.removeObserver(observer)
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            detachObserver()
        }

        private fun render(s: HvacState) {
            statusBadge.text = if (s.power) {
                val temp = String.format("%.1f°", s.tempDriver)
                "空调开 · ${s.fanLevel}档 · $temp"
            } else {
                "空调已关闭"
            }
            applyTileState(btnHeatD, if (s.seatHeatDriver > 0) "主驾加热 ${s.seatHeatDriver}档" else "主驾加热", s.seatHeatDriver > 0)
            applyTileState(btnVentD, if (s.seatVentDriver > 0) "主驾通风 ${s.seatVentDriver}档" else "主驾通风", s.seatVentDriver > 0)
            applyTileState(btnHeatP, if (s.seatHeatPassenger > 0) "副驾加热 ${s.seatHeatPassenger}档" else "副驾加热", s.seatHeatPassenger > 0)
            applyTileState(btnVentP, if (s.seatVentPassenger > 0) "副驾通风 ${s.seatVentPassenger}档" else "副驾通风", s.seatVentPassenger > 0)
            applyTileState(btnMaxFan, if (s.power && s.fanLevel >= 7) "最大风挡 · 开" else "最大风挡", s.power && s.fanLevel >= 7)
            applyTileState(btnPower, if (s.power) "空调已开" else "空调电源", s.power)
            applyChipState(btnDefrostF, "前除霜", s.defrostFront)
            applyChipState(btnDefrostR, "后除霜", s.defrostRear)
            applyChipState(btnAc, "A/C", s.ac)
            val isInner = s.circulation == 0
            applyChipState(btnCirc, if (isInner) "内循环" else "外循环", isInner)
        }

        private fun controlTile(label: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(textMain)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 16f))
                typeface = Typeface.DEFAULT_BOLD
                background = roundRect(bgBtn, dp(context, 14))
                isClickable = true
                setOnClickListener { onClick() }
            }

        private fun miniChip(label: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                gravity = Gravity.CENTER
                setTextColor(textSub)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(context, 14f))
                typeface = Typeface.DEFAULT_BOLD
                background = roundRect(bgBtn, dp(context, 12))
                isClickable = true
                setOnClickListener { onClick() }
            }

        private fun applyTileState(tv: TextView, label: String, active: Boolean) {
            tv.text = label
            tv.setTextColor(if (active) Color.WHITE else textMain)
            tv.background = roundRect(if (active) bgActive else bgBtn, dp(context, 14))
        }

        private fun applyChipState(tv: TextView, label: String, active: Boolean) {
            tv.text = label
            tv.setTextColor(if (active) Color.WHITE else textSub)
            tv.background = roundRect(if (active) bgActive else bgBtn, dp(context, 12))
        }
    }

    private fun pillAction(ctx: Context, label: String, onClick: () -> Unit): TextView =
        TextView(ctx).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, spPx(ctx, 12f))
            setPadding(dpInt(ctx, 10), dpInt(ctx, 4), dpInt(ctx, 10), dpInt(ctx, 4))
            background = roundRect(0x66FFFFFF, dp(ctx, 12))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun roundRect(color: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(color)
            cornerRadius = radiusPx
        }

    private fun designScale(ctx: Context): Float {
        val w = ctx.resources.displayMetrics.widthPixels
        return if (w > 0) (w / Design.W).coerceIn(0.6f, 1.5f) else 1f
    }

    private fun dp(ctx: Context, v: Int): Float = v * designScale(ctx)
    private fun dpInt(ctx: Context, v: Int): Int = (dp(ctx, v) + 0.5f).toInt()
    private fun spPx(ctx: Context, v: Float): Float = v * designScale(ctx)

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val c = cls
            val f = runCatching { c.getDeclaredField(name) }.getOrNull()
            if (f != null) {
                f.isAccessible = true
                return f.get(target)
            }
            cls = c.superclass
        }
        return null
    }

    private fun readFieldAny(target: Any, vararg names: String): Any? {
        for (n in names) {
            val v = readField(target, n)
            if (v != null) return v
        }
        return null
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> readFieldByType(target: Any, type: Class<T>): T? {
        var cls: Class<*>? = target.javaClass
        while (cls != null && cls != Any::class.java) {
            for (f in cls.declaredFields) {
                if (type.isAssignableFrom(f.type)) {
                    runCatching {
                        f.isAccessible = true
                        val v = f.get(target)
                        if (v != null && type.isInstance(v)) return v as T
                    }
                }
            }
            cls = cls.superclass
        }
        return null
    }

    private fun findMethodAny(cls: Class<*>, names: Array<String>, vararg params: Class<*>?): java.lang.reflect.Method? {
        for (n in names) {
            val m = runCatching { cls.getMethod(n, *params) }.getOrNull()
            if (m != null) return m
        }
        return null
    }

    private fun writeIntField(target: Any, name: String, value: Int): Boolean {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val c = cls
            val f = runCatching { c.getDeclaredField(name) }.getOrNull()
            if (f != null) {
                f.isAccessible = true
                f.setInt(target, value)
                return true
            }
            cls = c.superclass
        }
        return false
    }

    private fun writeIntFieldAny(target: Any, value: Int, vararg names: String) {
        for (n in names) {
            if (writeIntField(target, n, value)) return
        }
    }
}
