package com.cardesk.launcher.oem

import android.app.Activity
import android.app.ActivityOptions
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.cardesk.launcher.core.AdbAutoStart
import com.cardesk.launcher.core.AltitudeDesk
import com.cardesk.launcher.core.CustomWallpaper
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.HomeForeground
import com.cardesk.launcher.core.HotspotController
import com.cardesk.launcher.core.OemRecentsSuppressor
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.core.WallpaperCarousel
import com.cardesk.launcher.core.Wallpapers
import com.cardesk.launcher.core.WindowOffAlert
import com.cardesk.launcher.core.car3d.Car3dAssets
import com.cardesk.launcher.core.cloud.ParkingSentinelController
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaAppLauncher
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.OemDimClusterBridge
import com.cardesk.launcher.core.media.ReversePodcastController
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.oem.widgets.NeonDualStageModel
import com.cardesk.launcher.oem.widgets.OemDualStagePrimaryView
import com.cardesk.launcher.oem.widgets.OemDualStageSecondaryView
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.ui.OemKeyRegistry
import com.cardesk.launcher.ui.dialogs.DialogSheet
import com.cardesk.launcher.ui.dialogs.DriveModeDialog
import com.cardesk.launcher.ui.dialogs.HarmanAudioDialog
import com.cardesk.launcher.ui.dialogs.WindowOffAlertDialog
import com.cardesk.launcher.ui.embed.HostTaskMigration
import com.cardesk.launcher.ui.pages.VehiclePage
import com.cardesk.launcher.ui.pip.PipSurface
import com.cardesk.launcher.vehicle.BluetoothVoiceRouteController
import com.cardesk.launcher.vehicle.HarmanAudioController
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo
import com.cardesk.launcher.vehicle.VehicleSignalSampler
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Neon 3.0 领克 E03 原厂桌面（`ecarx.launcher3`）双屏增强宿主：
 * - 100% 保留原厂 `ecarx.launcher3` 系统签名身份、常驻空调 Dock 栏与 `:appsvr` 应用抽屉服务，不改写磁盘 `launcher.db`；
 * - 桌面 Workspace 固定挂载双屏（第 1 屏 `9001L` 音频播客 + 车况微中枢；第 2 屏 `9002L` 63% 高德画中画 + 37% 悬浮歌词）；
 * - 采用分层静默冷启动调度（Phase 1a `+350ms` 车控 → Phase 1b `+750ms` 媒体/方控 → Phase 2 `+2500ms` 后台低优守护），不阻塞首帧渲染。
 */
object OemCardEnhancer {

    private const val TAG = "OemCardEnhancer"

    internal const val LAUNCHER_DB_BACKUP_NAME = "launcher.db.oem.bak"
    private const val OEM_APPWIDGET_HOST_ID = 1024
    private const val KEY_ORPHAN_WIDGETS_PURGED = "neon3_orphan_widgets_purged_v1"

    private const val VEHICLE_PAGE_SCREEN_ID = 9000L
    private const val SCENE_PAGE_SCREEN_ID = 9001L
    private const val SPLIT_HOME_SCREEN_ID = 9002L

    private const val MAX_SCENE_MOUNT_ATTEMPT = 25
    private const val SCENE_MOUNT_RETRY_DELAY_MS = 80L
    private const val VEHICLE_SIGNAL_UI_POLL_MS = 2000L
    private const val WALLPAPER_CAROUSEL_POLL_MS = 5000L
    private const val RECONFIG_RECREATE_WINDOW_MS = 3000L

    private const val TAG_VEHICLE_PAGE_OVERLAY = "cardesk_oem_vehicle_detail_page"
    private const val TAG_HARMAN_AUDIO_OVERLAY = "cardesk_oem_harman_audio_dialog"
    private const val TAG_DRIVE_MODE_OVERLAY = "cardesk_oem_drive_mode_dialog"
    private const val TAG_WINDOW_OFF_ALERT_OVERLAY = "cardesk_oem_window_off_alert_dialog"
    private const val LYNK_DASHCAM_PKG = "cn.anc.aonicardv.lingke"
    private const val LYNK_DASHCAM_ACTIVITY = "cn.anc.aonicardv.module.ui.StartActivity"

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var backendStarted = false
    @Volatile
    private var backendContext: Context? = null

    private var wallpaperSwitchedAtMs = 0L
    private var launcherActivityRef: WeakReference<Activity>? = null
    private var activePipRef: WeakReference<PipSurface>? = null
    private var activeWallpaperRef: WeakReference<OemWallpaperHost>? = null
    private var activePrimaryStageRef: WeakReference<OemDualStagePrimaryView>? = null
    private var activeSecondaryStageRef: WeakReference<OemDualStageSecondaryView>? = null
    private var activeVehiclePageRef: WeakReference<VehiclePage>? = null
    private var activeHarmanDialogRef: WeakReference<HarmanAudioDialog>? = null
    private var activeDriveModeDialogRef: WeakReference<DriveModeDialog>? = null

    private val windowOffAlertTracker = WindowOffAlert.Tracker()
    private var activeWindowAlertRef: WeakReference<WindowOffAlertDialog>? = null
    private var activeWindowAlertUsesWm: Boolean = false

    private var activePipPkg: String? = null
    private var pendingResumeWake: Runnable? = null
    private var pendingSceneMount: Runnable? = null
    private var sceneMountAttempt: Int = 0
    private var pendingLocationSync: Runnable? = null
    private var pendingEditExitSync: Runnable? = null
    private var pendingWindowBgClear: Runnable? = null
    private var statusBarResetDone: Boolean = false
    private var recreateSavedPageIndex: Int = -1
    private var recreateSavedAtMs: Long = 0L
    private var workspaceInEditMode: Boolean = false
    private var initialDefaultPageApplied: Boolean = false
    private var scrollHookedWorkspaceHash: Int = -1
    private var launcherPausedAtMs: Long = 0L

    private val vehicleInfoListeners = CopyOnWriteArraySet<(VehicleInfo) -> Unit>()
    @Volatile
    private var latestVehicleInfo: VehicleInfo = VehicleInfo()
    private var hasPushedVehicleInfo: Boolean = false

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

    /** 刷新壁纸与 Dock 顶部 1px 收边线状态。 */
    @JvmStatic
    fun refreshDockOverlayState(@Suppress("UNUSED_PARAMETER") appCtx: Context) {
        mainHandler.post {
            activeWallpaperRef?.get()?.refresh()
        }
    }

    private fun pushVehicleInfoIfChanged(info: VehicleInfo) {
        backendContext?.let { appCtx ->
            runCatching { syncWindowOffAlert(appCtx, info) }
                .onFailure { Log.w(TAG, "syncWindowOffAlert failed", it) }
            runCatching { ReversePodcastController.onVehicleSnapshot(appCtx, info) }
                .onFailure { Log.w(TAG, "ReversePodcastController.onVehicleSnapshot failed", it) }
            runCatching { NightCruiseController.onVehicleSnapshot(appCtx, info) }
                .onFailure { Log.w(TAG, "NightCruiseController.onVehicleSnapshot failed", it) }
            runCatching { ParkingSentinelController.onVehicleSnapshot(appCtx, info) }
                .onFailure { Log.w(TAG, "ParkingSentinelController.onVehicleSnapshot failed", it) }
        }
        if (!HomeForeground.isForeground) return
        val activity = launcherActivityRef?.get() ?: return
        if (activity.isFinishing) return
        runCatching {
            val changed = !hasPushedVehicleInfo || !info.sameContentAs(latestVehicleInfo)
            if (changed) {
                hasPushedVehicleInfo = true
                latestVehicleInfo = info
                activeVehiclePageRef?.get()?.bind(info)
                for (listener in vehicleInfoListeners) {
                    runCatching { listener(info) }
                }
            }
        }.onFailure {
            Log.w(TAG, "pushVehicleInfoIfChanged failed", it)
        }
    }

    private val vehicleSignalTicker = object : Runnable {
        override fun run() {
            if (!HomeForeground.isForeground) return
            runCatching {
                // 仅读后台采样线程已就绪的快照，严禁在主线程同步触发 Binder 轮询导致首帧/切页卡顿
                VehicleSignalSampler.snapshot()?.let { pushVehicleInfoIfChanged(it) }
            }.onFailure {
                Log.w(TAG, "vehicleSignalTicker failed", it)
            }
            if (HomeForeground.isForeground) {
                mainHandler.postDelayed(this, VEHICLE_SIGNAL_UI_POLL_MS)
            }
        }
    }

    private val wallpaperCarouselTicker = object : Runnable {
        override fun run() {
            val ctx = backendContext
            if (!HomeForeground.isForeground || ctx == null) return
            val keepRunning = runCatching {
                if (!Prefs(ctx).wallpaperCarousel) return@runCatching false
                checkWallpaperCarousel(ctx)
                true
            }.onFailure {
                Log.w(TAG, "wallpaperCarouselTicker failed", it)
            }.getOrDefault(false)
            if (keepRunning && HomeForeground.isForeground) {
                mainHandler.postDelayed(this, WALLPAPER_CAROUSEL_POLL_MS)
            }
        }
    }

    private fun scheduleWallpaperCarouselIfEnabled(ctx: Context) {
        mainHandler.removeCallbacks(wallpaperCarouselTicker)
        if (HomeForeground.isForeground && Prefs(ctx).wallpaperCarousel) {
            mainHandler.postDelayed(wallpaperCarouselTicker, WALLPAPER_CAROUSEL_POLL_MS)
        }
    }

    // ------------------------------------------------------------------ Smali 注入钩子入口

    /**
     * 供原车 `LauncherModel.updateWorkspaceScreenOrder()`（E03 混淆为 `o00000O`）开头调用：
     * 返回摘除虚拟屏（`9000 / 9001 / 9002`）后的新列表副本，严禁原地修改传入列表。
     */
    @JvmStatic
    fun filterVirtualScreenIdsCopy(screens: java.util.ArrayList<*>?): java.util.ArrayList<*>? {
        val list = screens ?: return null
        return runCatching {
            var hasVirtual = false
            for (item in list) {
                val id = (item as? Number)?.toLong()
                if (id == VEHICLE_PAGE_SCREEN_ID || id == SCENE_PAGE_SCREEN_ID || id == SPLIT_HOME_SCREEN_ID) {
                    hasVirtual = true
                    break
                }
            }
            if (!hasVirtual) return@runCatching list
            val filtered = java.util.ArrayList<Any?>(list.size)
            for (item in list) {
                val id = (item as? Number)?.toLong()
                if (id != VEHICLE_PAGE_SCREEN_ID && id != SCENE_PAGE_SCREEN_ID && id != SPLIT_HOME_SCREEN_ID) {
                    filtered.add(item)
                }
            }
            filtered
        }.getOrElse {
            Log.w(TAG, "filterVirtualScreenIdsCopy failed", it)
            list
        }
    }

    /**
     * Neon 3.0 固定双屏拦截钩子（供 `LauncherImpl.bindScreens(orderedScreenIds, container)` 开头调用）：
     * - `container == -100`（桌面主 Workspace）：直接返回固定 2 屏 `[9001L, 9002L]`，不触碰磁盘原厂 `launcher.db`；
     * - `container != -100`（如 `AppPane` 应用抽屉 `-102`）：原样放行全部应用页。
     */
    @JvmStatic
    fun filterBindScreenIds(
        @Suppress("UNUSED_PARAMETER") launcherImpl: Any?,
        screens: java.util.ArrayList<*>?,
        container: Int,
    ): java.util.ArrayList<*>? {
        if (container != -100) return screens
        return runCatching {
            java.util.ArrayList<Long>(2).apply {
                add(SCENE_PAGE_SCREEN_ID)
                add(SPLIT_HOME_SCREEN_ID)
            }
        }.getOrElse {
            Log.w(TAG, "filterBindScreenIds failed", it)
            screens
        }
    }

    /**
     * 供 `LauncherImpl.bindScreens(orderedScreenIds, container)` 末尾调用：
     * 在桌面首帧合成前立即把第 1 屏与第 2 屏挂载进 2 张虚拟屏，消除冷启动跳屏。
     */
    @JvmStatic
    fun onDesktopScreensBound(launcherImpl: Any?, container: Int) {
        if (container != -100) return
        runCatching {
            val activity = extractActivity(launcherImpl) ?: launcherActivityRef?.get() ?: return
            launcherActivityRef = WeakReference(activity)
            val ws = readFieldAny(launcherImpl ?: return, "mWorkspace", "OooOO0") as? ViewGroup
            mountDualStagePagesIfNeeded(activity, ws)
        }.onFailure {
            Log.w(TAG, "onDesktopScreensBound failed", it)
        }
    }

    /**
     * 供 `LauncherImpl.bindAppWidget()` 开头调用：
     * 固定双屏架构下跳过原厂旧直角桌面 AppWidget 实例化与跨进程绑定，大幅提速冷启动并节省 4GB 车机内存。
     */
    @JvmStatic
    fun shouldSkipDesktopAppWidget(@Suppress("UNUSED_PARAMETER") widgetInfo: Any?): Boolean = true

    /**
     * 供 `LauncherImpl.onLongClick(View)` 开头调用：
     * 屏蔽桌面双屏空白处的原厂卡片编辑态长按（`AppPane` 应用抽屉 `isAppPane == true` 不受影响）。
     */
    @JvmStatic
    fun shouldConsumeDesktopLongClick(launcherImpl: Any?, clickedView: View?): Boolean {
        return runCatching {
            var cur: View? = clickedView
            while (cur != null) {
                if (cur.javaClass.name == OemTargetProfile.workspaceClassName) {
                    val isAppPane = (readFieldAny(cur, "mIsAppPane", "o0000Oo") as? Boolean) == true
                    return@runCatching !isAppPane
                }
                cur = cur.parent as? View
            }
            if (launcherImpl != null) {
                val activeWs = findMethodAny(launcherImpl.javaClass, arrayOf("getActiveWorkspace", "o00000O"))
                    ?.invoke(launcherImpl)
                if (activeWs != null) {
                    val isAppPane = (readFieldAny(activeWs, "mIsAppPane", "o0000Oo") as? Boolean) == true
                    return@runCatching !isAppPane
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * 供原车 `CellLayout.addViewToCellLayout`（E03 混淆为 `OooO0OO`）在 `addView` 前兜底调用：
     * 若待挂载子视图仍残留旧父容器引用，先安全解绑再挂载，杜绝桌面崩溃。
     */
    @JvmStatic
    fun detachViewFromParentIfNeeded(child: View?) {
        runCatching {
            val parent = child?.parent as? ViewGroup ?: return
            parent.removeView(child)
        }.onFailure {
            Log.w(TAG, "detachViewFromParentIfNeeded failed", it)
        }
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

    // ------------------------------------------------------------------ 桌面生命周期

    @JvmStatic
    fun onLauncherResume(activity: Activity?) {
        val act = activity ?: return
        runCatching {
            val appCtx = act.applicationContext ?: act
            launcherActivityRef = WeakReference(act)
            HomeForeground.isOnScreen = true
            HomeForeground.isForeground = true
            restoreOemSystemBars(act)
            ensureBackendStarted(appCtx)
            ensureWallpaperBackdrop(act)
            if (!areDualStagePagesAttached()) {
                scheduleMountWallpaperScenePage(act)
            } else {
                runCatching { activePrimaryStageRef?.get()?.refreshTheme(force = false) }
                runCatching { activeSecondaryStageRef?.get()?.refreshTheme(force = false) }
            }
            runCatching { activeWallpaperRef?.get()?.onHostResume() }
            schedulePipResumeWake(act)
            scheduleClearRedundantWindowBg(act)
            mainHandler.removeCallbacks(vehicleSignalTicker)
            mainHandler.postDelayed(vehicleSignalTicker, 1000L)
            scheduleWallpaperCarouselIfEnabled(appCtx)
        }.onFailure {
            Log.e(TAG, "onLauncherResume failed", it)
        }
    }

    private fun scheduleClearRedundantWindowBg(activity: Activity) {
        pendingWindowBgClear?.let { mainHandler.removeCallbacks(it) }
        val ref = WeakReference(activity)
        val r = Runnable {
            pendingWindowBgClear = null
            val act = ref.get() ?: return@Runnable
            if (act.isFinishing || act.isDestroyed) return@Runnable
            runCatching { act.window?.setBackgroundDrawable(null) }
        }
        pendingWindowBgClear = r
        mainHandler.postDelayed(r, 450L)
    }

    @JvmStatic
    fun onLauncherNewIntent(activity: Activity?, @Suppress("UNUSED_PARAMETER") intent: Intent?) {
        val act = activity ?: return
        runCatching {
            launcherActivityRef = WeakReference(act)
            HomeForeground.isOnScreen = true
            HomeForeground.isForeground = true
            restoreOemSystemBars(act)
            schedulePipResumeWake(act)
            if (!areDualStagePagesAttached()) {
                scheduleMountWallpaperScenePage(act)
            }
        }.onFailure {
            Log.w(TAG, "onLauncherNewIntent failed", it)
        }
    }

    @JvmStatic
    fun onLauncherPause(@Suppress("UNUSED_PARAMETER") activity: Activity?) {
        runCatching {
            launcherPausedAtMs = SystemClock.uptimeMillis()
            runCatching { HostTaskMigration.onHostActivityPaused() }
            pendingResumeWake?.let { mainHandler.removeCallbacks(it) }
            pendingResumeWake = null
            pendingWindowBgClear?.let { mainHandler.removeCallbacks(it) }
            pendingWindowBgClear = null
            mainHandler.removeCallbacks(vehicleSignalTicker)
            mainHandler.removeCallbacks(wallpaperCarouselTicker)
            runCatching { HostTaskMigration.cancelAll() }
            HomeForeground.isForeground = false
            runCatching { activeWallpaperRef?.get()?.onHostPause() }
        }.onFailure {
            Log.w(TAG, "onLauncherPause failed", it)
        }
    }

    @JvmStatic
    fun onLauncherStop(@Suppress("UNUSED_PARAMETER") activity: Activity?) {
        runCatching {
            HomeForeground.isOnScreen = false
            HomeForeground.isForeground = false
            activePipRef?.get()?.let { pip ->
                runCatching { pip.onHostStopped() }
                    .onFailure { Log.w(TAG, "stop PipSurface failed", it) }
            }
        }.onFailure {
            Log.w(TAG, "onLauncherStop failed", it)
        }
    }

    @JvmStatic
    fun onLauncherDestroy(activity: Activity?) {
        runCatching {
            val nowMs = SystemClock.uptimeMillis()
            if (activity != null && (activity.isChangingConfigurations() || nowMs - launcherPausedAtMs < RECONFIG_RECREATE_WINDOW_MS)) {
                runCatching {
                    val decor = activity.window?.decorView as? ViewGroup
                    val ws = decor?.let { findDesktopWorkspace(it) }
                    if (ws != null) {
                        recreateSavedPageIndex = readWorkspaceCurrentPage(ws)
                        recreateSavedAtMs = nowMs
                    }
                }
            } else {
                recreateSavedPageIndex = -1
            }
            pendingResumeWake?.let { mainHandler.removeCallbacks(it) }
            pendingResumeWake = null
            pendingWindowBgClear?.let { mainHandler.removeCallbacks(it) }
            pendingWindowBgClear = null
            pendingSceneMount?.let { mainHandler.removeCallbacks(it) }
            pendingSceneMount = null
            pendingLocationSync?.let { mainHandler.removeCallbacks(it) }
            pendingLocationSync = null
            pendingEditExitSync?.let { mainHandler.removeCallbacks(it) }
            pendingEditExitSync = null
            mainHandler.removeCallbacks(vehicleSignalTicker)
            mainHandler.removeCallbacks(wallpaperCarouselTicker)
            runCatching { HostTaskMigration.cancelAll() }
            HomeForeground.isForeground = false
            HomeForeground.isOnScreen = false
            initialDefaultPageApplied = false
            scrollHookedWorkspaceHash = -1
            sceneMountAttempt = 0
            runCatching { closeVehicleDetail() }
            runCatching { closeHarmanAudioDrawer() }
            runCatching { closeDriveModeDrawer() }
            if (!activeWindowAlertUsesWm) {
                runCatching { closeWindowOffAlert() }
            }
            runCatching { activeWallpaperRef?.get()?.release() }
            activeWallpaperRef = null
            activePrimaryStageRef = null
            activeSecondaryStageRef = null
            activePipRef?.get()?.let { pip ->
                runCatching { pip.release("oem_launcher_destroy") }
                    .onFailure { Log.w(TAG, "release PipSurface failed", it) }
            }
            activePipRef = null
        }.onFailure {
            Log.w(TAG, "onLauncherDestroy failed", it)
        }
    }

    @JvmStatic
    fun refreshWallpaperAndCards() {
        mainHandler.post {
            runCatching {
                backendContext?.let { OemThemeConfig.reload(it) }
                activeWallpaperRef?.get()?.refresh()
                activePrimaryStageRef?.get()?.refreshTheme(force = true)
                activeSecondaryStageRef?.get()?.refreshTheme(force = true)
            }.onFailure {
                Log.w(TAG, "refreshWallpaperAndCards failed", it)
            }
        }
    }

    /** 一键卸载或重启前在主线程撤掉画中画与夜航覆盖层，避免残留窗口或锁低背光。 */
    @JvmStatic
    fun releaseOverlaysForUninstall() {
        mainHandler.post {
            runCatching { NightCruiseController.exit(backendContext, "oem_uninstall") }
            runCatching { ReversePodcastController.resetAndCancel() }
            runCatching { ParkingSentinelController.stopAndReset(backendContext) }
            runCatching { activePipRef?.get()?.release("oem_uninstall") }
        }
    }

    /**
     * 自更新（`PackageInstaller.Session.commit` 覆盖本应用）提交前的同步准备：
     * 1. 先在主线程干净释放 `PipSurface`（`ActivityView` / `VirtualDisplay`），杜绝本进程被 `PackageManagerService`
     *    强杀时系统将虚拟屏内的高德地图意外迁回主屏弹全屏；
     * 2. 强制刷盘 `Logx`，确保更新下载与提交记录在进程退出前完整落盘。
     */
    @JvmStatic
    fun prepareForSelfUpdate() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { NightCruiseController.exit(backendContext, "oem_self_update") }
            runCatching { ReversePodcastController.resetAndCancel() }
            runCatching { activePipRef?.get()?.release("oem_self_update") }
            activePipRef = null
        } else {
            val latch = CountDownLatch(1)
            mainHandler.post {
                try {
                    runCatching { NightCruiseController.exit(backendContext, "oem_self_update") }
                    runCatching { ReversePodcastController.resetAndCancel() }
                    runCatching { activePipRef?.get()?.release("oem_self_update") }
                    activePipRef = null
                } finally {
                    latch.countDown()
                }
            }
            runCatching { latch.await(350L, TimeUnit.MILLISECONDS) }
        }
        runCatching { Logx.flush(300L) }
    }

    @JvmStatic
    fun restoreOemSystemBars(ctx: Context) {
        runCatching {
            val current = Settings.Global.getString(ctx.contentResolver, "policy_control")
            val hadImmersive = !current.isNullOrBlank() && current != "null"
            if (hadImmersive) {
                SystemOps.applyPolicyControl(ctx.applicationContext, "null")
                Log.i(TAG, "cleared immersive policy_control (was=$current) to keep OEM bottom dock visible")
            }
            if (!statusBarResetDone || hadImmersive) {
                statusBarResetDone = true
                SystemOps.setStatusBarDisabled(ctx.applicationContext, 0)
            }
        }.onFailure {
            Log.w(TAG, "restoreOemSystemBars failed", it)
        }
    }

    // ------------------------------------------------------------------ 壁纸底座与固定双屏挂载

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
            // 保持 content.getChildAt(0) 为原厂 R.id.launcher，将壁纸层挂载于其内部 index=0
            val launcherRoot = (0 until content.childCount)
                .mapNotNull { content.getChildAt(it) }
                .firstOrNull { it is FrameLayout && it !is OemWallpaperHost } as? FrameLayout
                ?: return
            launcherRoot.setBackgroundColor(Color.TRANSPARENT)
            val existing = launcherRoot.findViewWithTag<OemWallpaperHost>(OemWallpaperHost.TAG_WALLPAPER_HOST)
            if (existing != null) {
                activeWallpaperRef = WeakReference(existing)
                clearWorkspaceOpaqueBg(launcherRoot, existing)
                existing.refreshIfModeChanged()
                return
            }
            val host = OemWallpaperHost(activity)
            launcherRoot.addView(
                host,
                0,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            clearWorkspaceOpaqueBg(launcherRoot, host)
            activeWallpaperRef = WeakReference(host)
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

    private fun areDualStagePagesAttached(): Boolean =
        activePrimaryStageRef?.get()?.isAttachedToWindow == true &&
            activeSecondaryStageRef?.get()?.isAttachedToWindow == true

    private fun scheduleMountWallpaperScenePage(activity: Activity) {
        if (areDualStagePagesAttached()) return
        pendingSceneMount?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingSceneMount = null
            if (activity.isFinishing || activity.isDestroyed) return@Runnable
            ensureWallpaperScenePage(activity)
        }
        pendingSceneMount = r
        mainHandler.post(r)
    }

    private fun ensureWallpaperScenePage(activity: Activity) {
        val mounted = runCatching { mountDualStagePagesIfNeeded(activity) }.getOrElse {
            Log.w(TAG, "ensureDualStagePages failed", it)
            false
        }
        if (mounted) {
            sceneMountAttempt = 0
        } else {
            scheduleSceneMountRetry(activity)
        }
    }

    private fun scheduleSceneMountRetry(activity: Activity) {
        if (sceneMountAttempt >= MAX_SCENE_MOUNT_ATTEMPT) {
            Log.w(TAG, "dual-stage pages mount gave up after $sceneMountAttempt attempt(s)")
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

    private fun findDesktopWorkspace(root: ViewGroup): ViewGroup? {
        if (root.javaClass.name == OemTargetProfile.workspaceClassName) {
            val isAppPane = (readFieldAny(root, "mIsAppPane", "o0000Oo") as? Boolean) == true
            if (!isAppPane) return root
        }
        for (i in 0 until root.childCount) {
            val child = root.getChildAt(i) as? ViewGroup ?: continue
            val found = findDesktopWorkspace(child)
            if (found != null) return found
        }
        return null
    }

    /**
     * 挂载 Neon 3.0 方案 D V4 固定双屏（不动 `launcher.db`）：
     * - 第 1 屏（`9001L`，`index = 0`，默认首屏 / Home 键落位）：[OemDualStagePrimaryView]；
     * - 第 2 屏（`9002L`，`index = 1`，右滑一屏）：[OemDualStageSecondaryView]。
     */
    private fun mountDualStagePagesIfNeeded(
        activity: Activity,
        workspaceOverride: ViewGroup? = null,
    ): Boolean {
        val decor = activity.window?.decorView as? ViewGroup
        val workspace = workspaceOverride
            ?: decor?.let { findDesktopWorkspace(it) }
            ?: return false
        ensureBackendStarted(activity.applicationContext)

        val getIdx = findMethodAny(
            workspace.javaClass,
            arrayOf("getPageIndexForScreenId", "o000o00"),
            Long::class.javaPrimitiveType,
        ) ?: return false
        val getScreen = findMethodAny(
            workspace.javaClass,
            arrayOf("getScreenWithId", "oooo00o"),
            Long::class.javaPrimitiveType,
        ) ?: return false
        val insertScreen = findMethodAny(
            workspace.javaClass,
            arrayOf("insertNewWorkspaceScreen", "o000oo0"),
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ) ?: return false

        // 1) 若内存中残留任何非双屏页，仅从内存 Workspace 移除（不触发写库）
        runCatching {
            @Suppress("UNCHECKED_CAST")
            val screenOrder = readFieldAny(workspace, "mScreenOrder", "o000000") as? java.util.ArrayList<Long>
            val screensMap = readFieldAny(workspace, "mWorkspaceScreens", "o000OOo") as? android.util.LongSparseArray<*>
            if (screenOrder != null && screensMap != null) {
                val extras = screenOrder.filter { it != SCENE_PAGE_SCREEN_ID && it != SPLIT_HOME_SCREEN_ID }
                for (extraId in extras) {
                    val view = screensMap.get(extraId) as? View
                    screensMap.remove(extraId)
                    screenOrder.remove(extraId)
                    if (view != null) {
                        workspace.removeView(view)
                    }
                }
            }
        }

        // 2) 确保 9001L（index=0）与 9002L（index=1）严格按顺序就位
        if (((getIdx.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? Int) ?: -1) < 0) {
            insertScreen.invoke(workspace, SCENE_PAGE_SCREEN_ID, 0)
        }
        if (((getIdx.invoke(workspace, SPLIT_HOME_SCREEN_ID) as? Int) ?: -1) < 0) {
            val idx0 = ((getIdx.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? Int) ?: 0).coerceAtLeast(0)
            insertScreen.invoke(workspace, SPLIT_HOME_SCREEN_ID, (idx0 + 1).coerceAtMost(workspace.childCount))
        }

        val cell0 = getScreen.invoke(workspace, SCENE_PAGE_SCREEN_ID) as? ViewGroup ?: return false
        val cell1 = getScreen.invoke(workspace, SPLIT_HOME_SCREEN_ID) as? ViewGroup ?: return false

        val lpCls = Class.forName(OemTargetProfile.cellLayoutParamsClassName, false, workspace.javaClass.classLoader)
        val addMethod = findMethodAny(
            cell0.javaClass,
            arrayOf("addViewToCellLayout", "OooO0OO"),
            View::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            lpCls,
            Boolean::class.javaPrimitiveType,
        ) ?: return false

        fun prepareFullScreenCell(cellLayout: ViewGroup): Any {
            cellLayout.setPadding(0, 0, 0, 0)
            cellLayout.clipChildren = false
            cellLayout.clipToPadding = false
            cellLayout.isLongClickable = false
            cellLayout.setOnLongClickListener(null)
            runCatching { cellLayout.javaClass.getMethod("disableDragTarget").invoke(cellLayout) }
            val countX = (runCatching { cellLayout.javaClass.getMethod("getCountX").invoke(cellLayout) as? Int }.getOrNull()) ?: 3
            val countY = (runCatching { cellLayout.javaClass.getMethod("getCountY").invoke(cellLayout) as? Int }.getOrNull()) ?: 2
            val lp = lpCls.getConstructor(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).newInstance(0, 0, countX, countY)
            runCatching { lpCls.getField("canReorder").setBoolean(lp, false) }
            runCatching { lpCls.getField("isFullscreen").setBoolean(lp, true) }
            return lp
        }

        // 3) 第 1 屏（音频播客 + 车况微中枢 + 2×2 双色物理键帽）
        var primaryView = findChildOfType(cell0, OemDualStagePrimaryView::class.java)
        if (primaryView == null) {
            val lp0 = prepareFullScreenCell(cell0)
            primaryView = OemDualStagePrimaryView(
                context = activity,
                onSwitchToBluetooth = { switchToBluetoothSource(activity) },
                onSwitchToCarMusic = { switchToCarMusicSource(activity) },
                onOpenCarMusicApp = { openPreferredCarMusicApp(activity) },
                onOpenCarPlay = { openCarPlayFullscreen(activity) },
                onOpenNeonSettings = { openEnhancedSettings(activity) },
                onOpenMonitorModal = { openVehicleDetail(activity) },
                onOpenHarmanDrawer = { openHarmanAudioDrawer(activity) },
                onOpenDriveModeDrawer = { openDriveModeDrawer(activity) },
            )
            addMethod.invoke(cell0, primaryView, 0, 0, lp0, true)
        }
        activePrimaryStageRef = WeakReference(primaryView)

        // 4) 第 2 屏（63% 纯净光学高德画中画 + 37% 无框悬浮歌词/播客舞台）
        val amapPkg = detectAmapPackage(activity)
        activePipPkg = amapPkg
        var secondaryView = findChildOfType(cell1, OemDualStageSecondaryView::class.java)
        if (secondaryView == null) {
            val lp1 = prepareFullScreenCell(cell1)
            secondaryView = OemDualStageSecondaryView(
                context = activity,
                amapPkg = amapPkg,
                onSwitchToBluetooth = { switchToBluetoothSource(activity) },
                onSwitchToCarMusic = { switchToCarMusicSource(activity) },
                onOpenCarPlay = { openCarPlayFullscreen(activity) },
                onOpenCarMusicApp = { openPreferredCarMusicApp(activity) },
            )
            addMethod.invoke(cell1, secondaryView, 0, 0, lp1, true)
        }
        activeSecondaryStageRef = WeakReference(secondaryView)
        activePipRef?.get()?.let { old ->
            if (old !== secondaryView.pipSurface) {
                runCatching { old.release("oem_dual_stage_replaced") }
            }
        }
        activePipRef = WeakReference(secondaryView.pipSurface)

        // 5) 锁定第 1 屏（index = 0）为开机与 Dock Home 键默认首屏
        val nowMs = SystemClock.uptimeMillis()
        val savedIdx = if (recreateSavedPageIndex >= 0 && nowMs - recreateSavedAtMs < RECONFIG_RECREATE_WINDOW_MS) {
            recreateSavedPageIndex.coerceIn(0, 1)
        } else {
            -1
        }
        recreateSavedPageIndex = -1
        val targetIdx = if (savedIdx >= 0) savedIdx else 0
        runCatching {
            writeIntFieldAny(workspace, 0, "mDefaultPage", "oo0o0Oo")
            writeIntFieldAny(workspace, 0, "mOriginalDefaultPage", "o0OO00O")
            runCatching {
                workspace.javaClass.getMethod("setRestorePage", Int::class.javaPrimitiveType).invoke(workspace, -1001)
            }.onFailure {
                writeIntFieldAny(workspace, -1001, "mRestorePage", "OooOO0o")
            }
            if (!initialDefaultPageApplied || savedIdx >= 0) {
                if (readWorkspaceCurrentPage(workspace) != targetIdx) {
                    workspace.javaClass.getMethod("setCurrentPage", Int::class.javaPrimitiveType).invoke(workspace, targetIdx)
                }
                initialDefaultPageApplied = true
            }
        }

        hookWorkspaceScrollForPip(workspace)
        syncPipWithWorkspace(workspace)
        Logx.i(
            LogTags.HOME,
            "Neon 3.0 固定双屏挂载就绪",
            "pages" to workspace.childCount,
            "defaultPage" to 0,
            "currentPage" to readWorkspaceCurrentPage(workspace),
        )
        return true
    }

    private fun <T : View> findChildOfType(root: ViewGroup, cls: Class<T>): T? {
        for (i in 0 until root.childCount) {
            val c = root.getChildAt(i) ?: continue
            if (cls.isInstance(c)) return cls.cast(c)
            if (c is ViewGroup) {
                val sub = findChildOfType(c, cls)
                if (sub != null) return sub
            }
        }
        return null
    }

    private fun hookWorkspaceScrollForPip(workspace: ViewGroup) {
        val hash = System.identityHashCode(workspace)
        if (scrollHookedWorkspaceHash == hash) return
        scrollHookedWorkspaceHash = hash
        runCatching {
            workspace.viewTreeObserver?.addOnScrollChangedListener {
                pendingLocationSync?.let { mainHandler.removeCallbacks(it) }
                val r = Runnable {
                    pendingLocationSync = null
                    runCatching { syncPipWithWorkspace(workspace) }
                }
                pendingLocationSync = r
                mainHandler.postDelayed(r, 150L)
            }
        }
    }

    @JvmStatic
    fun onWorkspaceEditModeChanged(workspace: ViewGroup?, isEditMode: Boolean) {
        runCatching {
            workspaceInEditMode = isEditMode
            pendingEditExitSync?.let { mainHandler.removeCallbacks(it) }
            pendingEditExitSync = null
            if (isEditMode) {
                runCatching { activePipRef?.get()?.setContentVisible(false) }
                return
            }
            val ws = workspace ?: return
            val r = Runnable {
                pendingEditExitSync = null
                if (workspaceInEditMode) return@Runnable
                runCatching { syncPipWithWorkspace(ws) }
                mainHandler.postDelayed({
                    if (!workspaceInEditMode) {
                        runCatching { syncPipWithWorkspace(ws) }
                    }
                }, 320L)
            }
            pendingEditExitSync = r
            mainHandler.postDelayed(r, 180L)
        }.onFailure {
            Log.w(TAG, "onWorkspaceEditModeChanged failed", it)
        }
    }

    private fun syncPipWithWorkspace(workspace: ViewGroup) {
        runCatching {
            val currentPage = readWorkspaceCurrentPage(workspace)
            activePrimaryStageRef?.get()?.let { primary ->
                val pIdx = findPipPageIndex(workspace, primary)
                primary.setPageVisible(!workspaceInEditMode && pIdx >= 0 && currentPage == pIdx)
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
            val target = activePipPkg ?: detectAmapPackage(pip.context)
            if (!pip.hasContent) {
                if (target != null) {
                    Logx.i(LogTags.HOME, "进入第2屏懒加载高德画中画", "page" to pipPage, "pkg" to target)
                    pip.show(target, "高德地图")
                } else {
                    pip.showPlaceholder("未检测到高德地图车机版")
                }
            } else if (HomeForeground.isForeground) {
                pip.onHostResumed()
            }
            pip.notifyLocationChanged()
            mainHandler.postDelayed({ runCatching { activePipRef?.get()?.notifyLocationChanged() } }, 160L)
        }.onFailure {
            Log.w(TAG, "syncPipWithWorkspace failed", it)
        }
    }

    private fun findPipPageIndex(workspace: ViewGroup, view: View): Int {
        var cur: View? = view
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

    /**
     * 供 `AppPane.onNewIntent` 关闭应用列表时调用：
     * 显式回到原车桌面 `ecarx.launcher3/.Launcher`，替代 `moveTaskToBack(true)`，避免误露后台全屏高德。
     */
    @JvmStatic
    fun returnToOemHome(activity: Activity?): Boolean {
        val act = activity ?: return false
        return runCatching {
            writeIntField(act, "mMoveBackCount", 0)
            val launcherComp = ComponentName(act.packageName, OemTargetProfile.launcherActivityClass)
            val movedExisting = runCatching {
                val am = act.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                @Suppress("DEPRECATION")
                val existingTask = am?.getRunningTasks(20)?.firstOrNull { task ->
                    task.baseActivity == launcherComp || task.topActivity == launcherComp
                }
                if (existingTask != null) {
                    am.moveTaskToFront(existingTask.id, 0)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (!movedExisting) {
                val intent = Intent(Intent.ACTION_MAIN).apply {
                    component = launcherComp
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                act.startActivity(intent)
            }
            act.overridePendingTransition(0, 0)
            true
        }.getOrDefault(false)
    }

    private fun schedulePipResumeWake(activity: Activity) {
        pendingResumeWake?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            pendingResumeWake = null
            if (!HomeForeground.isForeground) return@Runnable
            val decor = runCatching { activity.window?.decorView as? ViewGroup }.getOrNull()
            val workspace = decor?.let { runCatching { findDesktopWorkspace(it) }.getOrNull() }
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

    // ------------------------------------------------------------------ 分阶段静默后端启动

    private fun ensureBackendStarted(appCtx: Context) {
        if (backendStarted) return
        synchronized(this) {
            if (backendStarted) return
            backendStarted = true
            runCatching {
                Logx.init(appCtx)
                OemThemeConfig.ensureLoaded(appCtx)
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
            // 分层静默冷启动调度（绝不阻塞首帧，不集中抢占 CPU/Binder）：
            // - Phase 1a (+350ms 主线程)：车控与车辆信号采样器
            // - Phase 1b (+750ms 主线程 + 子线程)：媒体控制与方控按键
            // - Phase 2  (+2500ms 低优先后台线程)：保活、日夜移交、自动 ADB/热点兜底、Dock RRO 静默核对、遗留缓存清理
            mainHandler.postDelayed({ startPhase1Vehicle(appCtx) }, 350L)
            mainHandler.postDelayed({ startPhase1MediaAndKeys(appCtx) }, 750L)
            mainHandler.postDelayed({ startPhase2DeferredBackground(appCtx) }, 2500L)
        }
    }

    private fun startPhase1Vehicle(appCtx: Context) {
        runCatching {
            val prefs = Prefs(appCtx)
            VehicleController.init(appCtx, prefs)
            NightCruiseController.recoverSavedBacklightIfStranded(appCtx)
            VehicleSignalSampler.onSnapshotUpdated = { info ->
                mainHandler.post { pushVehicleInfoIfChanged(info) }
            }
            VehicleSignalSampler.start(appCtx)
        }.onFailure {
            Logx.e(LogTags.HOME, "OemCardEnhancer Phase1 车控初始化失败", it)
        }
    }

    private fun startPhase1MediaAndKeys(appCtx: Context) {
        runCatching {
            MusicController.get().retain(appCtx, "OemCardEnhancer")
            scheduleWallpaperCarouselIfEnabled(appCtx)
        }.onFailure {
            Logx.e(LogTags.HOME, "OemCardEnhancer Phase1 媒体初始化失败", it)
        }
        Thread({
            runCatching {
                val prefs = Prefs(appCtx)
                runCatching { HarmanAudioController.initAsync(appCtx) }
                    .onFailure { Logx.w(LogTags.MEDIA, "哈曼声学控制器后台初始化失败", it) }
                runCatching { BluetoothVoiceRouteController.initAsync(appCtx) }
                    .onFailure { Logx.w(LogTags.MEDIA, "蓝牙语音路由控制器后台初始化失败", it) }
                runCatching { OemKeyRegistry.start(appCtx) }
                    .onFailure { Logx.w(LogTags.KEYS, "方控按键通道启动失败", it) }
                runCatching {
                    var defId = prefs.defaultMusicSource
                    val fixedPkg = MediaSources.PRIMARY_PACKAGES[defId]
                    val fixedInstalled = !fixedPkg.isNullOrBlank() &&
                        runCatching { appCtx.packageManager.getLaunchIntentForPackage(fixedPkg) != null }.getOrDefault(false)
                    if (defId.isBlank() || defId == MediaSources.GENERIC_ID || defId == MediaSources.BLUETOOTH_ID || !fixedInstalled) {
                        defId = MediaSources.QQ_ID
                        prefs.defaultMusicSource = defId
                    }
                    var activeId = prefs.musicSource
                    val activePkg = MediaSources.PRIMARY_PACKAGES[activeId]
                    val activeInstalled = !activePkg.isNullOrBlank() &&
                        runCatching { appCtx.packageManager.getLaunchIntentForPackage(activePkg) != null }.getOrDefault(false)
                    val activeNonAppValid = activeId == MediaSources.BLUETOOTH_ID || activeId == MediaSources.USB_ID || activeId == "local"
                    if (activeId.isBlank() || activeId == MediaSources.GENERIC_ID || (!activeInstalled && !activeNonAppValid)) {
                        activeId = if (MusicController.get().restoredSourcePkg == "com.android.bluetooth") {
                            MediaSources.BLUETOOTH_ID
                        } else {
                            defId
                        }
                        prefs.musicSource = activeId
                    }
                    MusicController.get().onDefaultMediaSourceChanged(defId)
                    MusicController.get().onCurrentMediaSourceChanged(activeId)
                }.onFailure { Logx.w(LogTags.MEDIA, "默认媒体源应用失败", it) }
            }.onFailure {
                Logx.e(LogTags.HOME, "OemCardEnhancer Phase1 按键后台初始化失败", it)
            }
        }, "cardesk-oem-keys-init").start()
    }

    private fun startPhase2DeferredBackground(appCtx: Context) {
        Thread({
            runCatching {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                val prefs = Prefs(appCtx)
                OemKeepAliveService.ensureStarted(appCtx)
                runCatching { OemDayNightController.start(appCtx) }
                    .onFailure { Logx.w(LogTags.THEME, "全局日夜联动控制器启动失败", it) }
                runCatching { OemRecentsSuppressor.restoreIfNeeded(appCtx, prefs) }
                    .onFailure { Logx.w(LogTags.HOME, "原车最近任务恢复失败", it) }
                // 车机浅休眠（STR）唤醒或自更新重启时不发 BOOT_COMPLETED，在桌面 Phase 2 统一兜底触发（内部自带单次幂等与冷却去重）
                runCatching { AdbAutoStart.apply(appCtx, AdbAutoStart.TRIGGER_DESKTOP) }
                    .onFailure { Logx.w(LogTags.SYS, "桌面启动自动 ADB 触发失败", it) }
                runCatching { HotspotController.applyAutoStart(appCtx, "桌面启动") }
                    .onFailure { Logx.w(LogTags.SYS, "桌面启动自动热点触发失败", it) }
                if (prefs.autoLaunchMediaApp) {
                    runCatching {
                        MediaAppLauncher.launchAndPlay(
                            context = appCtx,
                            autoLaunchEnabled = true,
                            sourceId = prefs.defaultMusicSource,
                        )
                    }.onFailure { Logx.w(LogTags.MEDIA, "启动后唤起媒体 App 失败", it) }
                }
                if (prefs.parkingSentinelEnabled) {
                    runCatching { ParkingSentinelController.start(appCtx) }
                        .onFailure { Logx.w(LogTags.SYS, "云端驻车哨兵启动失败", it) }
                }
                ensureNotificationListenerEnabled(appCtx)
                refreshDockOverlayState(appCtx)
                // 座舱实心底栏与后台减负状态延后到桌面首屏完全稳定后在后台静默核对一次；已生效态零动作、零闪烁
                mainHandler.postDelayed({
                    OemDockStyleController.syncOnBootIdle(appCtx)
                    OemMemoryOptimizer.syncOnBootIdle(appCtx)
                }, 2000L)
                // 海拔定位延后到 +3s 启动，避免冷启动抢占 LocationManager
                mainHandler.postDelayed({
                    AltitudeDesk.onChanged = {
                        val snap = latestVehicleInfo
                        for (listener in vehicleInfoListeners) {
                            runCatching { listener(snap) }
                        }
                        activeVehiclePageRef?.get()?.bind(snap)
                    }
                    runCatching { AltitudeDesk.start(appCtx) }
                        .onFailure { Logx.w(LogTags.ALT, "海拔采集启动失败", it) }
                }, 500L)
                // +5s 低优空闲维护：清理已安装完的历史 OTA 缓存包、旧车模缓存、原车封面目录残留斜杠子目录与孤儿宿主 ID
                mainHandler.postDelayed({
                    Car3dAssets.purgeLegacyCacheAsync(appCtx)
                    OemDimClusterBridge.purgeLegacyBrokenSubdirs()
                    Thread({
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST)
                        AppUpdate.purgeStaleUpdateCache(appCtx)
                        purgeOrphanAppWidgetIdsOnce(appCtx, prefs)
                    }, "cardesk-oem-idle-purge").start()
                }, 2500L)
                Logx.i(LogTags.HOME, "OemCardEnhancer 分层后端初始化完成", "vehicleSource" to VehicleController.sourceLabel)
            }.onFailure {
                Logx.e(LogTags.HOME, "OemCardEnhancer Phase2 后台初始化失败", it)
            }
        }, "cardesk-oem-backend-phase2").start()
    }

    /**
     * 升级至 Neon 3.0 固定双屏后一次性释放已退役的 `Oem*WidgetProvider*` 孤儿 `appWidgetId`：
     * 仅删除 `AppWidgetManager.getAppWidgetInfo(wid) == null` 的失效 ID，原厂自带导航/天气/多媒体等全部有效 Widget ID 100% 原样保留，
     * 确保「一键恢复原厂桌面」还原 `launcher.db.oem.bak` 时所有原厂小组件立即可用。
     */
    private fun purgeOrphanAppWidgetIdsOnce(appCtx: Context, prefs: Prefs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (prefs.flag(KEY_ORPHAN_WIDGETS_PURGED, false)) return
        runCatching {
            val host = AppWidgetHost(appCtx, OEM_APPWIDGET_HOST_ID)
            val awm = AppWidgetManager.getInstance(appCtx)
            var purged = 0
            for (wid in host.appWidgetIds) {
                if (awm.getAppWidgetInfo(wid) == null) {
                    runCatching {
                        host.deleteAppWidgetId(wid)
                        purged++
                    }
                }
            }
            prefs.setFlag(KEY_ORPHAN_WIDGETS_PURGED, true)
            if (purged > 0) {
                Logx.i(LogTags.HOME, "已释放旧版退役桌面小组件孤儿 appWidgetId", "purged" to purged)
            }
        }.onFailure {
            Logx.w(LogTags.HOME, "清理孤儿 appWidgetId 失败（忽略）", it)
        }
    }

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
                Logx.flush(1500L)
            }
            previous?.uncaughtException(thread, error)
        }
        Logx.i(LogTags.APP, "未捕获异常日志已安装")
    }

    // ------------------------------------------------------------------ 壁纸轮播与通知监听

    @JvmStatic
    fun resetWallpaperCarouselTimer() {
        wallpaperSwitchedAtMs = SystemClock.uptimeMillis()
        backendContext?.let { scheduleWallpaperCarouselIfEnabled(it) }
    }

    private fun checkWallpaperCarousel(ctx: Context) {
        val prefs = Prefs(ctx)
        if (!prefs.wallpaperCarousel) return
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

    private fun ensureNotificationListenerEnabled(appCtx: Context) {
        runCatching {
            val cn = ComponentName(appCtx.packageName, "com.cardesk.launcher.core.media.MediaNotificationListener")
            val compFull = cn.flattenToString()
            val compShort = cn.flattenToShortString()
            val cur = Settings.Secure.getString(appCtx.contentResolver, "enabled_notification_listeners").orEmpty()
            val items = cur.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            if (items.any { it.equals(compFull, ignoreCase = true) || it.equals(compShort, ignoreCase = true) }) {
                return@runCatching
            }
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
                    Logx.i(LogTags.MEDIA, "已通过 NotificationManager 自动授予通知监听权", "cn" to compShort)
                    return@runCatching
                }
            }
            val updated = (items + compFull).joinToString(":")
            Settings.Secure.putString(appCtx.contentResolver, "enabled_notification_listeners", updated)
            Logx.i(LogTags.MEDIA, "已通过 Settings.Secure 写入通知监听权", "cn" to compFull)
        }.onFailure {
            Logx.w(LogTags.MEDIA, "自动授予通知监听权失败", it)
        }
    }

    // ------------------------------------------------------------------ 音源路由、弹窗与系统跳转

    private fun resolvePreferredCarMusic(ctx: Context): Triple<String, String, String> {
        val candidates = listOf(
            Triple("qq", "QQ音乐", "com.tencent.qqmusiccar"),
            Triple("netease", "网易云", "com.netease.cloudmusic.iot"),
            Triple("kuwo", "酷我", "cn.kuwo.kwmusiccar"),
            Triple("soda", "汽水", "com.luna.music.car"),
        )
        val pm = ctx.packageManager
        val installed = candidates.filter { (_, _, pkg) ->
            runCatching { pm.getLaunchIntentForPackage(pkg) != null }.getOrDefault(false)
        }.ifEmpty { listOf(candidates.first()) }
        val prefs = Prefs(ctx.applicationContext)
        val savedId = prefs.defaultMusicSource.ifBlank { prefs.musicSource }
        return installed.firstOrNull { it.first == savedId } ?: installed.first()
    }

    private fun switchToBluetoothSource(ctx: Context) {
        val appCtx = ctx.applicationContext ?: ctx
        Prefs(appCtx).musicSource = MediaSources.BLUETOOTH_ID
        val hasBt = MusicController.get().selectBluetoothSource(appCtx)
        activePrimaryStageRef?.get()?.notifyExternalSourceSelected(true)
        activeSecondaryStageRef?.get()?.notifyExternalSourceSelected(true)
        HarmanAudioController.onMediaContextChanged(appCtx, isBluetoothSlot = true, track = MusicController.get().track)
        Toast.makeText(
            ctx,
            if (hasBt) "已切至蓝牙音频" else "正在唤起原车蓝牙音频…",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun switchToCarMusicSource(ctx: Context) {
        val appCtx = ctx.applicationContext ?: ctx
        val (srcId, shortLabel, pkg) = resolvePreferredCarMusic(appCtx)
        val prefs = Prefs(appCtx)
        prefs.musicSource = srcId
        prefs.defaultMusicSource = srcId
        MusicController.get().selectCarMusicSourceStandby(srcId, pkg)
        activePrimaryStageRef?.get()?.notifyExternalSourceSelected(false, shortLabel)
        activeSecondaryStageRef?.get()?.notifyExternalSourceSelected(false, shortLabel)
        HarmanAudioController.onMediaContextChanged(appCtx, isBluetoothSlot = false, track = MusicController.get().track)
        Toast.makeText(ctx, "已切至 $shortLabel", Toast.LENGTH_SHORT).show()
    }

    private fun openPreferredCarMusicApp(ctx: Context) {
        val (_, _, prefPkg) = resolvePreferredCarMusic(ctx)
        val curPkg = MusicController.get().track?.pkg?.takeIf {
            it.isNotBlank() && it != "com.android.bluetooth" && it != NeonDualStageModel.EASYPLAY_PKG
        }
        launchFullscreen(ctx, curPkg ?: prefPkg)
    }

    private fun openCarPlayFullscreen(ctx: Context) {
        MusicController.get().pauseAllForExternalAudio("CarPlay 全屏投屏")
        val pkg = NeonDualStageModel.EASYPLAY_PKG
        val installed = runCatching {
            ctx.packageManager.getLaunchIntentForPackage(pkg) != null
        }.getOrDefault(false)
        if (installed) {
            launchFullscreen(ctx, pkg)
        } else {
            Toast.makeText(ctx, "未检测到 EasyPlay（CarPlay 投屏）", Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun openVehicleDetail(ctx: Context) {
        val activity = (ctx as? Activity) ?: launcherActivityRef?.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = activeVehiclePageRef?.get()
        if (existing != null && existing.isAttachedToWindow && existing.parent === content) return
        closeVehicleDetail()

        runCatching {
            val prefs = Prefs(activity.applicationContext)
            val pal = resolveActivePalette(activity, prefs)
            val page = VehiclePage(activity, pal).apply {
                tag = TAG_VEHICLE_PAGE_OVERLAY
                carModel = prefs.carModel
                onClose = { closeVehicleDetail() }
                onOpenDashcam = {
                    closeVehicleDetail()
                    openLynkDashcam(activity)
                }
                onOpenMyCar = {
                    closeVehicleDetail()
                    openMyCar(activity)
                }
                onOpenClimate = {
                    closeVehicleDetail()
                    openOemClimate(activity)
                }
                onOpenBluetooth = {
                    closeVehicleDetail()
                    openBluetoothSettings(activity)
                }
                onOpenOem = {
                    closeVehicleDetail()
                    openOemCarSettings(activity)
                }
                onOpenDiagnostics = {
                    closeVehicleDetail()
                    openEnhancedSettings(activity, OemSettingsActivity.DIALOG_DIAGNOSTICS)
                }
                onOpenNightCruise = {
                    closeVehicleDetail()
                    NightCruiseController.enter(activity, activity)
                }
            }
            val info = VehicleSignalSampler.snapshot() ?: VehicleSignalSampler.ensureSnapshot()
            page.bind(info)

            mountDesignOverlay(content, page)
            activeVehiclePageRef = WeakReference(page)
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

    @JvmStatic
    fun openHarmanAudioDrawer(ctx: Context) {
        val activity = (ctx as? Activity) ?: launcherActivityRef?.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = activeHarmanDialogRef?.get()
        if (existing != null && existing.isAttachedToWindow && existing.parent === content) return
        closeHarmanAudioDrawer()

        runCatching {
            val appCtx = activity.applicationContext ?: activity
            val dialog = HarmanAudioDialog(
                context = activity,
                isBluetoothSlotProvider = {
                    activePrimaryStageRef?.get()?.isCurrentBluetoothSlot()
                        ?: (Prefs(appCtx).musicSource == MediaSources.BLUETOOTH_ID)
                },
            ).apply {
                tag = TAG_HARMAN_AUDIO_OVERLAY
                onClose = { closeHarmanAudioDrawer() }
            }
            content.addView(
                dialog,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            dialog.post { runCatching { dialog.requestFocus() } }
            activeHarmanDialogRef = WeakReference(dialog)
        }.onFailure {
            Log.e(TAG, "openHarmanAudioDrawer failed", it)
            Toast.makeText(ctx, "打开哈曼声学面板失败", Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun isHarmanAudioDrawerOpen(): Boolean =
        activeHarmanDialogRef?.get()?.isAttachedToWindow == true

    @JvmStatic
    fun closeHarmanAudioDrawer() {
        val dialog = activeHarmanDialogRef?.get()
        if (dialog != null) {
            (dialog.parent as? ViewGroup)?.removeView(dialog)
        }
        activeHarmanDialogRef = null
    }

    @JvmStatic
    fun openDriveModeDrawer(ctx: Context) {
        val activity = (ctx as? Activity) ?: launcherActivityRef?.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val existing = activeDriveModeDialogRef?.get()
        if (existing != null && existing.isAttachedToWindow && existing.parent === content) return
        closeDriveModeDrawer()

        runCatching {
            val dialog = DriveModeDialog(activity).apply {
                tag = TAG_DRIVE_MODE_OVERLAY
                onClose = { closeDriveModeDrawer() }
            }
            content.addView(
                dialog,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            dialog.post { runCatching { dialog.requestFocus() } }
            activeDriveModeDialogRef = WeakReference(dialog)
        }.onFailure {
            Log.e(TAG, "openDriveModeDrawer failed", it)
            Toast.makeText(ctx, "打开驾驶模式面板失败", Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun closeDriveModeDrawer() {
        val dialog = activeDriveModeDialogRef?.get()
        if (dialog != null) {
            (dialog.parent as? ViewGroup)?.removeView(dialog)
        }
        activeDriveModeDialogRef = null
    }

    private fun openLynkDashcam(ctx: Context) {
        val pm = ctx.packageManager
        val launch = runCatching { pm.getLaunchIntentForPackage(LYNK_DASHCAM_PKG) }.getOrNull()
        if (launch != null) {
            launchFullscreen(ctx, LYNK_DASHCAM_PKG)
            return
        }
        val explicit = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            component = ComponentName(LYNK_DASHCAM_PKG, LYNK_DASHCAM_ACTIVITY)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launched = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val opts = ActivityOptions.makeBasic().apply { launchDisplayId = Display.DEFAULT_DISPLAY }
                ctx.startActivity(explicit, opts.toBundle())
            } else {
                ctx.startActivity(explicit)
            }
            true
        }.getOrDefault(false)
        if (!launched) {
            Toast.makeText(ctx, "未检测到领克记录仪应用", Toast.LENGTH_SHORT).show()
        }
    }

    @JvmStatic
    fun dismissWindowOffAlert() {
        mainHandler.post { closeWindowOffAlert() }
    }

    private fun syncWindowOffAlert(appCtx: Context, info: VehicleInfo) {
        val prefs = Prefs(appCtx)
        val decision = windowOffAlertTracker.evaluate(
            enabled = prefs.windowOffAlertEnabled,
            ignitionState = info.ignitionState,
            windowsOpen = info.windowsOpen,
            windowsAllClosed = info.windowsAllClosed,
            doorsClosed = info.doorsClosed,
            sunroofOpen = info.sunroofOpen,
        )
        val existing = activeWindowAlertRef?.get()
        when (decision) {
            is WindowOffAlert.Decision.Dismiss -> {
                if (existing != null) {
                    closeWindowOffAlert()
                }
            }
            is WindowOffAlert.Decision.Suppressed -> Unit
            is WindowOffAlert.Decision.Show -> {
                if (existing != null && existing.isAttachedToWindow) {
                    existing.update(decision.openLabels)
                    return
                }
                showWindowOffAlertDialog(appCtx, decision.openLabels, decision.signature)
            }
        }
    }

    private fun showWindowOffAlertDialog(
        appCtx: Context,
        openLabels: List<String>,
        signature: String,
    ) {
        OemThemeConfig.ensureLoaded(appCtx)
        val dialog = WindowOffAlertDialog(
            context = appCtx,
            night = true,
            initialLabels = openLabels,
        ).apply {
            tag = TAG_WINDOW_OFF_ALERT_OVERLAY
            onIgnore = {
                windowOffAlertTracker.markDismissed(this.signature.ifEmpty { signature })
                closeWindowOffAlert()
            }
            onCloseWindows = {
                OemWindowController.closeAllWindowsAndSunroofAsync(appCtx) { ok ->
                    if (ok) {
                        setClosingFeedback(inFlight = true, statusText = "已下发四窗、天窗与遮光板全闭指令，正在检测升窗状态…")
                        Toast.makeText(appCtx, "已发送全车关窗与遮光板闭合指令", Toast.LENGTH_SHORT).show()
                        mainHandler.postDelayed({
                            runCatching { VehicleSignalSampler.requestImmediateRefresh() }
                        }, 1600L)
                        mainHandler.postDelayed({
                            if (activeWindowAlertRef?.get() !== this) return@postDelayed
                            val snap = latestVehicleInfoSnapshot()
                            val stillSideOpen = snap.windowsOpen?.any { it } == true || snap.windowsAllClosed == false
                            val stillRoofOpen = snap.sunroofOpen == true
                            if (!stillSideOpen && !stillRoofOpen) {
                                windowOffAlertTracker.markDismissed(this.signature.ifEmpty { signature })
                                closeWindowOffAlert()
                            } else if (OemWindowController.isIgnitionOffPowerLocked(snap.ignitionState)) {
                                setClosingFeedback(
                                    inFlight = false,
                                    statusText = "熄火断电后原车安全策略限制车机升窗，请拉主驾车窗开关或长按钥匙锁车关窗",
                                    isError = true,
                                )
                            } else {
                                setClosingFeedback(
                                    inFlight = false,
                                    statusText = "检测到车窗仍在运动或未闭合，可再点一次或拉动主驾物理车窗开关",
                                    isError = false,
                                )
                            }
                        }, 2500L)
                    } else {
                        setClosingFeedback(
                            inFlight = false,
                            statusText = "车窗控制通道暂未响应，请拉主驾车窗开关或长按钥匙锁车关窗",
                            isError = true,
                        )
                    }
                }
            }
        }

        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appCtx)
        if (wm != null && canOverlay) {
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
                },
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
            }
            val added = runCatching {
                wm.addView(dialog, lp)
                true
            }.getOrElse {
                Log.w(TAG, "WM addView WindowOffAlertDialog failed, falling back to Activity content", it)
                false
            }
            if (added) {
                activeWindowAlertRef = WeakReference(dialog)
                activeWindowAlertUsesWm = true
                return
            }
        }

        val activity = launcherActivityRef?.get()?.takeIf { !it.isFinishing } ?: return
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        mountDesignOverlay(content, dialog)
        activeWindowAlertRef = WeakReference(dialog)
        activeWindowAlertUsesWm = false
    }

    private fun closeWindowOffAlert() {
        val dialog = activeWindowAlertRef?.get()
        val usedWm = activeWindowAlertUsesWm
        activeWindowAlertRef = null
        activeWindowAlertUsesWm = false
        if (dialog == null) return
        if (usedWm) {
            val wm = backendContext?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            runCatching { wm?.removeViewImmediate(dialog) }
                .onFailure { runCatching { wm?.removeView(dialog) } }
        } else {
            (dialog.parent as? ViewGroup)?.removeView(dialog)
        }
    }

    private fun mountDesignOverlay(content: ViewGroup, overlay: View) {
        if (overlay is DialogSheet) {
            overlay.bottomReservePx = maxOf(overlay.bottomReservePx, 137)
        }
        content.addView(
            overlay,
            FrameLayout.LayoutParams(Design.W.toInt(), Design.H.toInt()),
        )
        fun applyScale() {
            val w = content.width.toFloat()
            val h = content.height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = minOf(w / Design.W, h / Design.H)
            overlay.pivotX = 0f
            overlay.pivotY = 0f
            overlay.scaleX = s
            overlay.scaleY = s
            overlay.translationX = (w - Design.W * s) / 2f
            overlay.translationY = (h - Design.H * s) / 2f
        }
        if (content.width > 0 && content.height > 0) {
            applyScale()
        } else {
            content.post { applyScale() }
        }
    }

    private fun openMyCar(ctx: Context) {
        val intent = runCatching { ctx.packageManager.getLaunchIntentForPackage("com.ecarx.mycar") }.getOrNull()
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return
        }
        openOemCarSettings(ctx)
    }

    private fun openOemClimate(ctx: Context) {
        val hvacSvc = Intent("com.ecarx.hvac.HvacControlService").apply {
            setPackage("com.ecarx.hvac")
            putExtra("HvacControl", 0)
        }
        if (runCatching { ctx.startService(hvacSvc) != null }.getOrDefault(false)) return

        val explicitIntents = listOf(
            Intent("com.ecarx.hvac.action.HvacMainActivity")
                .setPackage("com.ecarx.hvac")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent()
                .setComponent(ComponentName("com.ecarx.hvac", "com.ecarx.hvac.HvacMainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("android.settings.CLIMATE_SETTINGS")
                .setPackage("com.ecarx.settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        for (intent in explicitIntents) {
            if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return
        }

        val candidates = listOf("com.ecarx.hvac", "com.geely.hvac", "com.ecarx.climate")
        for (pkg in candidates) {
            val intent = runCatching { ctx.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return
            }
        }
        openOemCarSettings(ctx)
    }

    @JvmStatic
    fun openBluetoothSettings(ctx: Context) {
        val btIntents = listOf(
            Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("android.settings.BLUETOOTH_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        for (intent in btIntents) {
            if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return
        }
        openOemCarSettings(ctx)
    }

    private fun openOemCarSettings(ctx: Context) {
        val e03SettingsIntents = listOf(
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                component = ComponentName("com.ecarx.settings", "com.ecarx.settings.setting.SettingActivity")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            },
            Intent("ecarx.intent.action.ECARX_VR_APP_OPEN").apply {
                addCategory("ecarx.intent.category.ECARX_VR_APP_OPEN_SETTING")
                setPackage("com.ecarx.settings")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
        for (intent in e03SettingsIntents) {
            if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return
        }
        val pkgs = listOf("com.ecarx.settings", "com.ecarx.mycar", "com.android.settings")
        for (pkg in pkgs) {
            val intent = runCatching { ctx.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                if (runCatching { ctx.startActivity(intent); true }.getOrDefault(false)) return
            }
        }
        runCatching {
            ctx.startActivity(
                Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun resolveActivePalette(ctx: Context, prefs: Prefs): Palette {
        OemThemeConfig.ensureLoaded(ctx)
        val pal = OemGlassPalette.of(night = true).toCorePalette()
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

    // ------------------------------------------------------------------ 反射工具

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
