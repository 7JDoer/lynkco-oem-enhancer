package com.cardesk.launcher.core.media

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * E03 原车多媒体（`com.tencent.wecarflow` / `XCMedia2.apk`）蓝牙 3ms 自动暂停抢断防护与自愈器。
 *
 * ## 实车字节码根因（E03 `20.01.01.233740.240512`）
 * 1. 当桌面通过 [OfficialMediaBridge] 为 QQ 音乐等三方播放器 `requestPlay` 接管原车 `ecarx.xsf.mediacenter` 焦点时，
 *    `com.tencent.wecarflow` 的 `MediaCenterHelper.onMediaCenterFocusChanged("ecarx.launcher3")` 会执行
 *    `TabSPUtil.get().saveCurFocusMediaCompName("")`，将其本地 `APP_SP.xml` 的 `CUR_FOCUS_MEDIA_COMP_NAME` 清空；
 * 2. 此后切回蓝牙或次日冷启动 `BOOT_COMPLETED` 拉起 `com.tencent.wecarflow` 后台主进程时，
 *    `BtMusicInitTask` 初始化 `BTMusicManager` 连接 `BluetoothMediaBrowserService`，
 *    因 `CUR_FOCUS_MEDIA_COMP_NAME != "BTBusinessComp"`（`isBtExternal == false`），
 *    手机一旦开始蓝牙播放（`STATE_PLAYING=3`），`BTMusicManager` 会在 **3~7ms** 内立即调用 `pause()` 下发 AVRCP PAUSE(70)；
 * 3. 同时 E03 定制 `A2dpSinkStreamHandler` 在 `mAudioFocus == AUDIOFOCUS_NONE(0)` 时收到手机 `SRC_STR_START`
 *    也会在 ~500ms 内反向 `sendAvrcpPause()`。
 *
 * ## 双重闭环策略
 * - **事前静默清理**：一旦发生过非 `wecarflow` 的 MediaCenter 焦点接管即持久化标记 `wecarflowBtFocusTainted = true`；
 *   在蓝牙冷启动或用户切回「蓝牙」音源时，若蓝牙尚未在播且 `wecarflow` 不在前台、未在播放收音机/爱趣听，
 *   利用 `uid=1000` 的 `ActivityManager.forceStopPackage("com.tencent.wecarflow")` 静默摘除其后台 `BTMusicManager` 监听；
 * - **事中秒级自愈**：若运行期 `com.android.bluetooth` 在非用户主动暂停下出现 `PLAYING -> PAUSED` 瞬时掐断（<=850ms），
 *   立即清理后台 `wecarflow` 并通过 `BluetoothMediaBrowserService` 执行 `prepare() + play()` 自动恢复音频焦点与播放（8s 冷却防环）。
 */
object StockBluetoothGuard {

    const val WECARFLOW_PKG = "com.tencent.wecarflow"
    private const val BT_PKG = "com.android.bluetooth"
    private const val BT_BROWSER_SERVICE = "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService"

    private const val MAX_SUSPICIOUS_PLAY_WINDOW_MS = 850L
    private const val INTENTIONAL_PAUSE_GUARD_MS = 1_600L
    private const val RECOVERY_COOLDOWN_MS = 8_000L
    private const val FORCE_STOP_DEBOUNCE_MS = 2_500L
    private const val STABLE_PLAY_CLEAR_MS = 1_800L

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var lastBtPlayStartedAtMs = 0L

    @Volatile
    private var lastIntentionalPauseAtMs = 0L

    @Volatile
    private var lastRecoveryAtMs = 0L

    @Volatile
    private var lastForceStopAtMs = 0L

    @Volatile
    private var stableCheckToken = 0

    /** 纯策略：判断是否应在切入蓝牙/冷启动蓝牙前静默清理后台被污染的 `wecarflow` 主进程。 */
    internal fun shouldProactivelyNeutralizeWecarflow(
        tainted: Boolean,
        bluetoothAlreadyPlaying: Boolean,
        wecarflowActivelyPlaying: Boolean,
        wecarflowInForeground: Boolean,
    ): Boolean = tainted &&
        !bluetoothAlreadyPlaying &&
        !wecarflowActivelyPlaying &&
        !wecarflowInForeground

    /** 纯策略：判断蓝牙 `PLAYING -> PAUSED` 是否属于原车后台组件或音频焦点丢失导致的异常瞬时抢断。 */
    internal fun isSuspiciousAutoPause(
        playDurationMs: Long,
        userPauseRequested: Boolean,
        sinceIntentionalPauseMs: Long,
        bluetoothPreferred: Boolean,
        sinceLastRecoveryMs: Long,
    ): Boolean {
        if (!bluetoothPreferred || userPauseRequested) return false
        if (playDurationMs < 0L || playDurationMs > MAX_SUSPICIOUS_PLAY_WINDOW_MS) return false
        if (sinceIntentionalPauseMs in 0L..INTENTIONAL_PAUSE_GUARD_MS) return false
        if (sinceLastRecoveryMs in 0L until RECOVERY_COOLDOWN_MS) return false
        return true
    }

    /** 记录原车 `wecarflow` 的蓝牙焦点记忆已被外部音源接管清空（跨熄火重启持久化）。 */
    fun markWecarflowTainted(context: Context?, reason: String) {
        val ctx = context?.applicationContext ?: context ?: return
        runCatching {
            val prefs = Prefs(ctx)
            if (!prefs.wecarflowBtFocusTainted) {
                prefs.wecarflowBtFocusTainted = true
                Logx.i(LogTags.MEDIA, "StockBluetoothGuard: 记录原车多媒体蓝牙焦点已失焦", "reason" to reason)
            }
        }
    }

    /** 记录桌面/方控主动发起的蓝牙暂停意图，避免自愈器将用户暂停误判为抢断。 */
    fun noteIntentionalBluetoothPause() {
        lastIntentionalPauseAtMs = SystemClock.uptimeMillis()
        stableCheckToken++
    }

    /** 蓝牙进入 `STATE_PLAYING` 时记录起播时刻，并在稳定播放满 1.8s 后自动解除污染标记。 */
    fun onBluetoothPlayStarted(context: Context?) {
        val now = SystemClock.uptimeMillis()
        lastBtPlayStartedAtMs = now
        val token = ++stableCheckToken
        val app = context?.applicationContext ?: context ?: return
        runCatching {
            mainHandler.postDelayed({
                if (token != stableCheckToken) return@postDelayed
                runCatching {
                    if (MusicSessionTracker.get().isBluetoothActivelyPlaying()) {
                        val prefs = Prefs(app)
                        if (prefs.wecarflowBtFocusTainted) {
                            prefs.wecarflowBtFocusTainted = false
                            Logx.i(LogTags.MEDIA, "StockBluetoothGuard: 蓝牙已连续稳定播放，解除焦点污染标记")
                        }
                    }
                }
            }, STABLE_PLAY_CLEAR_MS)
        }
    }

    /**
     * 切至蓝牙音源或冷启动处于蓝牙槽位时，事前静默清理后台被污染的 `com.tencent.wecarflow` 主进程。
     */
    fun ensureReadyForBluetooth(
        context: Context?,
        reason: String,
        bluetoothAlreadyPlaying: Boolean,
        wecarflowActivelyPlaying: Boolean,
    ): Boolean {
        val ctx = context?.applicationContext ?: context ?: return false
        return runCatching {
            val prefs = Prefs(ctx)
            if (bluetoothAlreadyPlaying) {
                if (prefs.wecarflowBtFocusTainted) {
                    prefs.wecarflowBtFocusTainted = false
                }
                return@runCatching false
            }
            val tainted = prefs.wecarflowBtFocusTainted
            val inFg = isPackageInForeground(ctx, WECARFLOW_PKG)
            if (!shouldProactivelyNeutralizeWecarflow(
                    tainted = tainted,
                    bluetoothAlreadyPlaying = bluetoothAlreadyPlaying,
                    wecarflowActivelyPlaying = wecarflowActivelyPlaying,
                    wecarflowInForeground = inFg,
                )
            ) {
                return@runCatching false
            }
            forceStopWecarflow(ctx, reason)
        }.getOrDefault(false)
    }

    /**
     * 蓝牙会话发生 `PLAYING -> PAUSED/STOPPED` 时检测是否遭遇 3ms `wecarflow` 或 500ms 焦点抢断，命中则即时自愈。
     */
    fun onBluetoothPausedAfterPlay(
        context: Context?,
        controller: MediaController?,
        userPauseRequested: Boolean,
        bluetoothPreferred: Boolean,
        wecarflowActivelyPlaying: Boolean,
    ): Boolean {
        stableCheckToken++
        val startAt = lastBtPlayStartedAtMs
        if (startAt <= 0L) return false
        val now = SystemClock.uptimeMillis()
        val playDurationMs = now - startAt
        val sinceIntentional = if (lastIntentionalPauseAtMs > 0L) now - lastIntentionalPauseAtMs else Long.MAX_VALUE
        val sinceRecovery = if (lastRecoveryAtMs > 0L) now - lastRecoveryAtMs else Long.MAX_VALUE
        if (!isSuspiciousAutoPause(
                playDurationMs = playDurationMs,
                userPauseRequested = userPauseRequested,
                sinceIntentionalPauseMs = sinceIntentional,
                bluetoothPreferred = bluetoothPreferred,
                sinceLastRecoveryMs = sinceRecovery,
            )
        ) {
            return false
        }

        val ctx = context?.applicationContext ?: context ?: return false
        lastRecoveryAtMs = now
        runCatching { Prefs(ctx).wecarflowBtFocusTainted = true }
        val inFg = isPackageInForeground(ctx, WECARFLOW_PKG)
        val stopped = if (!wecarflowActivelyPlaying && !inFg) {
            forceStopWecarflow(ctx, "autopause-${playDurationMs}ms", bypassDebounce = true)
        } else {
            false
        }
        Logx.w(
            LogTags.MEDIA,
            "StockBluetoothGuard: 检测到蓝牙起播后被瞬时抢断，启动音频焦点与播放自愈",
            "playDurationMs" to playDurationMs,
            "wecarflowStopped" to stopped,
            "wecarflowInFg" to inFg,
        )
        runCatching {
            mainHandler.postDelayed({
                recoverBluetoothFocusAndPlay(ctx, controller)
            }, 160L)
        }
        return true
    }

    private fun recoverBluetoothFocusAndPlay(ctx: Context, controller: MediaController?) {
        runCatching {
            if (Prefs(ctx).musicSource != MediaSources.BLUETOOTH_ID) return
            // 先通过已绑定 MediaController 快速 prepare + play，再由 BluetoothMediaBrowserService 兜底确保 REQUEST_FOCUS 生效
            if (controller != null && controller.packageName == BT_PKG) {
                runCatching { controller.transportControls.prepare() }
                mainHandler.postDelayed({
                    runCatching {
                        if (Prefs(ctx).musicSource == MediaSources.BLUETOOTH_ID) {
                            controller.transportControls.play()
                            Logx.i(LogTags.MEDIA, "StockBluetoothGuard: 已通过蓝牙会话自动重发 prepare+play")
                        }
                    }
                }, 90L)
                return
            }
            var browserRef: MediaBrowser? = null
            val disconnectGuard = Runnable {
                runCatching { browserRef?.disconnect() }
                browserRef = null
            }
            val cb = object : MediaBrowser.ConnectionCallback() {
                override fun onConnected() {
                    val b = browserRef ?: return
                    runCatching {
                        val mc = MediaController(ctx, b.sessionToken)
                        mc.transportControls.prepare()
                        mainHandler.postDelayed({
                            runCatching {
                                if (Prefs(ctx).musicSource == MediaSources.BLUETOOTH_ID) {
                                    mc.transportControls.play()
                                    Logx.i(LogTags.MEDIA, "StockBluetoothGuard: 已通过 MediaBrowser 自动恢复蓝牙播放")
                                }
                            }
                            mainHandler.removeCallbacks(disconnectGuard)
                            mainHandler.postDelayed(disconnectGuard, 500L)
                        }, 90L)
                    }.onFailure {
                        mainHandler.removeCallbacks(disconnectGuard)
                        disconnectGuard.run()
                    }
                }

                override fun onConnectionFailed() {
                    mainHandler.removeCallbacks(disconnectGuard)
                    browserRef = null
                }
            }
            val browser = MediaBrowser(ctx, ComponentName(BT_PKG, BT_BROWSER_SERVICE), cb, null)
            browserRef = browser
            browser.connect()
            mainHandler.postDelayed(disconnectGuard, 2_200L)
        }
    }

    private fun forceStopWecarflow(
        ctx: Context,
        reason: String,
        bypassDebounce: Boolean = false,
    ): Boolean {
        val now = SystemClock.uptimeMillis()
        if (!bypassDebounce && lastForceStopAtMs > 0L && now - lastForceStopAtMs < FORCE_STOP_DEBOUNCE_MS) {
            return false
        }
        val am = runCatching { ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
            ?: return false
        return runCatching {
            val method = am.javaClass.getMethod("forceStopPackage", String::class.java)
            method.invoke(am, WECARFLOW_PKG)
            lastForceStopAtMs = now
            Logx.i(
                LogTags.MEDIA,
                "StockBluetoothGuard: 已静默清理后台失焦的原车多媒体蓝牙抢断进程",
                "pkg" to WECARFLOW_PKG,
                "reason" to reason,
            )
            true
        }.onFailure {
            Logx.d(
                LogTags.MEDIA,
                "StockBluetoothGuard: forceStopPackage 未执行（非系统签名或无权限）",
                "reason" to reason,
                "err" to (it.cause?.message ?: it.message ?: it.javaClass.simpleName),
            )
        }.getOrDefault(false)
    }

    private fun isPackageInForeground(ctx: Context, targetPkg: String): Boolean =
        runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching false
            @Suppress("DEPRECATION")
            val topPkg = am.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName
            if (!topPkg.isNullOrEmpty()) {
                return@runCatching topPkg == targetPkg
            }
            val procs = am.runningAppProcesses ?: return@runCatching false
            procs.any { info ->
                info != null &&
                    info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND &&
                    info.pkgList?.contains(targetPkg) == true
            }
        }.getOrDefault(false)
}
