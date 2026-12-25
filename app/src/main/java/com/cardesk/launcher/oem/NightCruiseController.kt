package com.cardesk.launcher.oem

import android.app.Activity
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.ReversePodcastStateMachine
import com.cardesk.launcher.ui.pages.NightCruiseOverlayView
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.MockVehicleGateway
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleGateway
import com.cardesk.launcher.vehicle.VehicleInfo
import java.lang.ref.WeakReference
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 「极暗夜航」背光安全计算策略（纯 Kotlin，100% JVM 可单测）。
 *
 * 字节码基准（`ecarx.adaptapi.jar` `IDayMode`）：
 * - `SETTING_FUNC_BRIGHTNESS_BACKLIGHT = 0x29020100`
 * - `SETTING_FUNC_BRIGHTNESS_BACKLIGHT_MAX = 0x29020200`
 * - `SETTING_FUNC_BRIGHTNESS_BACKLIGHT_MIN = 0x29020300`
 */
object NightCruiseBacklightPolicy {

    const val FUNC_BRIGHTNESS_BACKLIGHT = 0x29020100
    const val FUNC_BRIGHTNESS_BACKLIGHT_MAX = 0x29020200
    const val FUNC_BRIGHTNESS_BACKLIGHT_MIN = 0x29020300

    /**
     * 计算极暗夜航目标背光值：
     * - 绝不写入 `0`（避免部分车载 LVDS 背光驱动将 `0` 视作关断故障或越界拒绝），最低钳位为 `>= 1`；
     * - 优先采用硬件上报的 `SETTING_FUNC_BRIGHTNESS_BACKLIGHT_MIN`（合法区间 `1..100`）；
     * - 若用户进入前背光已经低于或等于目标最低值，保持原值不反向提亮。
     */
    fun computeDimTarget(current: Int, minReported: Int?, maxReported: Int? = null): Int {
        val validCurrent = current.coerceAtLeast(1)
        val upper = maxReported?.takeIf { it in 2..1000 } ?: 255
        val safeMin = minReported
            ?.takeIf { !DriveMode.isReadError(it) && it in 1 until upper }
            ?: 1
        return minOf(validCurrent, safeMin).coerceAtLeast(1)
    }

    /** 校验持久化保存的背光原始值是否合法可恢复。 */
    fun isValidSavedBacklight(saved: Int): Boolean =
        saved in 1..1000 && !DriveMode.isReadError(saved)

    /** 挂入 `R` 倒车挡时必须立即退出极暗夜航并恢复原背光，确保 360 倒车影像清晰可见。 */
    fun shouldExitOnGear(gear: String?): Boolean =
        ReversePodcastStateMachine.isReverseGear(gear)
}

/**
 * 高速夜路「极暗夜航 / 纯黑息屏伴听」总控：
 * 1. 进入时同步落盘进入前硬件背光原始值（断电/崩溃保护），将背光压至最低舒适档并铺满 `#000000` 纯黑伴听层；
 * 2. 屏幕任意位置 `ACTION_DOWN` 轻触或挂入 `R` 档，主线程 **单帧（`< 16ms`）** 立即移除覆盖层并在后台异步恢复原背光；
 * 3. 接入 `OemMaintenance` 一键恢复原厂与冷启动残留自检，100% 杜绝屏幕亮度被永久锁低。
 */
object NightCruiseController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cardesk-night-cruise").apply { isDaemon = true }
    }

    @Volatile
    private var active: Boolean = false
    private var overlayRef: WeakReference<NightCruiseOverlayView>? = null
    private var hostActivityRef: WeakReference<Activity>? = null
    private var mountedViaWindowManager: Boolean = false
    private var appContext: Context? = null

    fun isActive(): Boolean = active

    fun enter(context: Context, hostActivity: Activity? = null) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { enter(context, hostActivity) }
            return
        }
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        if (active && overlayRef?.get()?.isAttachedToWindow == true) {
            return
        }
        val activity = hostActivity ?: (context as? Activity)
        if (activity != null) {
            hostActivityRef = WeakReference(activity)
        }

        val overlay = NightCruiseOverlayView(activity ?: appCtx) { reason ->
            exit(appCtx, reason)
        }
        val mounted = mountOverlayView(appCtx, activity, overlay)
        if (!mounted) {
            Logx.w(LogTags.SCENE, "极暗夜航覆盖层挂载失败（无可用窗口宿主）")
            return
        }
        active = true
        overlayRef = WeakReference(overlay)
        Logx.i(LogTags.SCENE, "已进入极暗夜航息屏伴听模式", "viaWm" to mountedViaWindowManager)

        worker.execute {
            runCatching { applyHardwareBacklightDim(appCtx) }
                .onFailure { Logx.w(LogTags.SCENE, "极暗夜航调低硬件背光异常", it) }
        }
    }

    fun exit(context: Context? = null, reason: String = "manual") {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { exit(context, reason) }
            return
        }
        val ctx = (context?.applicationContext ?: context) ?: appContext
        val hadOverlay = overlayRef?.get() != null || active
        active = false
        removeOverlayViewImmediate(ctx)
        if (hadOverlay) {
            Logx.i(LogTags.SCENE, "已退出极暗夜航模式并唤醒屏幕", "reason" to reason)
        }
        if (ctx != null) {
            worker.execute {
                runCatching { restoreSavedBacklightBlocking(ctx, reason) }
                    .onFailure { Logx.w(LogTags.SCENE, "退出极暗夜航恢复硬件背光异常", it) }
            }
        }
    }

    /** 供「恢复原厂桌面 / 重启桌面 / 卸载前」同步退出并恢复进入前背光。 */
    fun exitAndRestoreSync(context: Context, reason: String = "maintenance") {
        val appCtx = context.applicationContext ?: context
        if (Looper.myLooper() == Looper.getMainLooper()) {
            active = false
            removeOverlayViewImmediate(appCtx)
        } else {
            val uiLatch = CountDownLatch(1)
            mainHandler.post {
                try {
                    active = false
                    removeOverlayViewImmediate(appCtx)
                } finally {
                    uiLatch.countDown()
                }
            }
            runCatching { uiLatch.await(300L, TimeUnit.MILLISECONDS) }
        }

        val hwLatch = CountDownLatch(1)
        worker.execute {
            try {
                runCatching { restoreSavedBacklightBlocking(appCtx, reason) }
            } finally {
                hwLatch.countDown()
            }
        }
        runCatching { hwLatch.await(600L, TimeUnit.MILLISECONDS) }
    }

    /**
     * 冷启动断电兜底：若上次在极暗夜航生效期间车机直接断电熄火，启动后自动将持久化保存的原背光恢复并清零标记。
     */
    fun recoverSavedBacklightIfStranded(context: Context) {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        if (active) return
        val prefs = Prefs(appCtx)
        if (prefs.nightCruiseSavedBacklight < 0 && prefs.nightCruiseSavedSysBrightness < 0) {
            return
        }
        worker.execute {
            if (!active) {
                runCatching { restoreSavedBacklightBlocking(appCtx, "boot-stranded-recovery") }
                    .onFailure { Logx.w(LogTags.SCENE, "冷启动恢复残留夜航背光异常", it) }
            }
        }
    }

    fun onVehicleSnapshot(context: Context, info: VehicleInfo) {
        if (!active) return
        if (NightCruiseBacklightPolicy.shouldExitOnGear(info.gear)) {
            exit(context, "reverse-gear-safety-exit")
        }
    }

    private fun mountOverlayView(
        appCtx: Context,
        activity: Activity?,
        overlay: NightCruiseOverlayView,
    ): Boolean {
        removeOverlayViewImmediate(appCtx)
        val wm = appCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val canOverlay = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(appCtx)
        if (wm != null && canOverlay) {
            @Suppress("DEPRECATION")
            val flags = (
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                    or WindowManager.LayoutParams.FLAG_FULLSCREEN
                )
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
                },
                flags,
                PixelFormat.OPAQUE,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                screenBrightness = 0.01f
            }
            val added = runCatching {
                wm.addView(overlay, lp)
                true
            }.getOrDefault(false)
            if (added) {
                mountedViaWindowManager = true
                return true
            }
        }

        val act = activity?.takeIf { !it.isFinishing && !it.isDestroyed } ?: return false
        val content = act.findViewById<ViewGroup>(android.R.id.content) ?: return false
        content.addView(
            overlay,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        runCatching {
            val attrs = act.window?.attributes
            if (attrs != null) {
                attrs.screenBrightness = 0.01f
                act.window?.attributes = attrs
            }
        }
        mountedViaWindowManager = false
        return true
    }

    private fun removeOverlayViewImmediate(ctx: Context?) {
        val view = overlayRef?.get()
        val usedWm = mountedViaWindowManager
        overlayRef = null
        mountedViaWindowManager = false
        if (view != null) {
            if (usedWm) {
                val wm = (ctx ?: view.context)?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                runCatching { wm?.removeViewImmediate(view) }
                    .onFailure { runCatching { wm?.removeView(view) } }
            } else {
                (view.parent as? ViewGroup)?.removeView(view)
            }
        }
        hostActivityRef?.get()?.let { act ->
            runCatching {
                val attrs = act.window?.attributes
                if (attrs != null && attrs.screenBrightness >= 0f) {
                    attrs.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    act.window?.attributes = attrs
                }
            }
        }
    }

    private fun applyHardwareBacklightDim(appCtx: Context) {
        val prefs = Prefs(appCtx)
        val gw = VehicleController.gatewayOrNull()
        if (gw != null && gw.isConnected() && gw !is MockVehicleGateway) {
            val cur = readBacklightFunc(gw, NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT)
            val minVal = readBacklightFunc(gw, NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT_MIN)
            val maxVal = readBacklightFunc(gw, NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT_MAX)
            if (cur != null && NightCruiseBacklightPolicy.isValidSavedBacklight(cur)) {
                if (!NightCruiseBacklightPolicy.isValidSavedBacklight(prefs.nightCruiseSavedBacklight)) {
                    prefs.nightCruiseSavedBacklight = cur
                }
                val target = NightCruiseBacklightPolicy.computeDimTarget(cur, minVal, maxVal)
                if (active && target < cur) {
                    val ok = writeBacklightFunc(gw, target)
                    Logx.i(
                        LogTags.SCENE,
                        "极暗夜航硬件背光已调至最低舒适档",
                        "saved" to prefs.nightCruiseSavedBacklight,
                        "target" to target,
                        "min" to (minVal ?: -1),
                        "ok" to ok,
                    )
                    if (ok) return
                }
            }
        }

        // Android 系统亮度兜底
        val curSys = runCatching {
            Settings.System.getInt(appCtx.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        }.getOrNull()
        if (curSys != null && curSys in 2..255) {
            if (prefs.nightCruiseSavedSysBrightness < 0) {
                prefs.nightCruiseSavedSysBrightness = curSys
            }
            if (active) {
                runCatching {
                    Settings.System.putInt(appCtx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 2)
                }
            }
        }
    }

    private fun restoreSavedBacklightBlocking(appCtx: Context, reason: String) {
        val prefs = Prefs(appCtx)
        val savedHw = prefs.nightCruiseSavedBacklight
        if (NightCruiseBacklightPolicy.isValidSavedBacklight(savedHw)) {
            val gw = VehicleController.gatewayOrNull()
            val ok = if (gw != null && gw.isConnected() && gw !is MockVehicleGateway) {
                writeBacklightFunc(gw, savedHw)
            } else {
                false
            }
            Logx.i(
                LogTags.SCENE,
                "极暗夜航恢复硬件背光",
                "reason" to reason,
                "restored" to savedHw,
                "ok" to ok,
            )
            if (ok || gw is MockVehicleGateway) {
                prefs.nightCruiseSavedBacklight = -1
            }
        } else if (savedHw >= 0) {
            prefs.nightCruiseSavedBacklight = -1
        }

        val savedSys = prefs.nightCruiseSavedSysBrightness
        if (savedSys in 1..255) {
            runCatching {
                Settings.System.putInt(appCtx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, savedSys)
            }
            prefs.nightCruiseSavedSysBrightness = -1
        } else if (savedSys >= 0) {
            prefs.nightCruiseSavedSysBrightness = -1
        }
    }

    private fun readBacklightFunc(gw: VehicleGateway, funcId: Int): Int? {
        val raw = runCatching { gw.readFunction(funcId) }.getOrNull()
            ?: runCatching { gw.readValue(funcId, 0) }.getOrNull()
            ?: runCatching { gw.readValue(funcId, 1) }.getOrNull()
            ?: return null
        return if (DriveMode.isReadError(raw) || raw < 0) null else raw
    }

    private fun writeBacklightFunc(gw: VehicleGateway, value: Int): Boolean =
        runCatching {
            gw.writeFunction(NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT, value) ||
                gw.writeSelectFunction(NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT, value) ||
                gw.setHvac(NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT, 0, value) ||
                gw.setHvac(NightCruiseBacklightPolicy.FUNC_BRIGHTNESS_BACKLIGHT, 1, value)
        }.getOrDefault(false)
}
