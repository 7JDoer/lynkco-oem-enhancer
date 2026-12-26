package com.cardesk.launcher.core.cloud

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.EcarxSignals
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleInfo
import com.cardesk.launcher.vehicle.VehicleSignalSampler

/**
 * 领克 E03 云端驻车哨兵运行时调度器：
 * - 全程运行在独立后台低优线程 `cardesk-parking-sentinel`，主线程 `0` 阻塞；
 * - 接入四条边沿触发源：
 *   1. `VehicleSignalSampler` 车辆状态快照流（驱动 `PARKED_P` / `IGNITION_OFF` / `60s` 门窗检查 / `3 分钟` 忘锁门倒计时）；
 *   2. `EcarxSignals.onCentralLockChanged` 中控锁直通回调（车外按钥匙锁车 `< 15ms` 唤醒瞬发 `LOCKED`，抢在 STR 断网前送达）；
 *   3. `ACTION_SCREEN_OFF` / `ACTION_SHUTDOWN` 系统休眠广播（STR 休眠兜底刷盘）；
 *   4. `ConnectivityManager.NetworkCallback`（驶出地下车库恢复 4G 瞬间自动补传离线暂存快照）。
 */
object ParkingSentinelController {

    private const val THREAD_NAME = "cardesk-parking-sentinel"

    private val stateMachine = ParkingSentinelStateMachine()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var workerThread: HandlerThread? = null

    @Volatile
    private var workerHandler: Handler? = null

    @Volatile
    private var latestInfo: VehicleInfo? = null

    @Volatile
    private var receiversRegistered = false

    private val timerStepRunnable = Runnable {
        val ctx = appContext ?: return@Runnable
        val info = VehicleSignalSampler.snapshot() ?: latestInfo ?: return@Runnable
        processOnWorker(ctx, info, overrideLocked = null)
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val ctx = (context?.applicationContext ?: appContext) ?: return
            val action = intent?.action ?: return
            if (action == Intent.ACTION_SCREEN_OFF || action == Intent.ACTION_SHUTDOWN) {
                val h = workerHandler ?: return
                h.postAtFrontOfQueue {
                    runCatching { handleScreenOffOrShutdownOnWorker(ctx) }
                }
            }
        }
    }

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Synchronized
    fun start(context: Context) {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        if (workerHandler == null) {
            val t = HandlerThread(THREAD_NAME, Process.THREAD_PRIORITY_BACKGROUND)
            t.start()
            workerThread = t
            workerHandler = Handler(t.looper)
        }
        registerSystemHooks(appCtx)
        // 启动后若有地库待补传快照，延迟 6s 等 T-Box 4G 就绪后静默补传一次
        workerHandler?.postDelayed({
            runCatching {
                val prefs = Prefs(appCtx)
                if (prefs.parkingSentinelEnabled) {
                    ParkingLocationResolver.resolve(appCtx, forceRefresh = false)
                    NeonCloudClient.flushPendingSnapshotIfAny(appCtx, prefs)
                }
            }
        }, 6_000L)
    }

    @Synchronized
    fun stopAndReset(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: context ?: appContext
        EcarxSignals.onCentralLockChanged = null
        if (ctx != null && receiversRegistered) {
            runCatching { ctx.unregisterReceiver(powerReceiver) }
            networkCallback?.let { cb ->
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                runCatching { cm?.unregisterNetworkCallback(cb) }
            }
            networkCallback = null
            receiversRegistered = false
        }
        workerHandler?.removeCallbacksAndMessages(null)
        stateMachine.reset()
    }

    /** 供 `OemCardEnhancer.pushVehicleInfoIfChanged` 投递最新车辆快照（桌面在后台或熄屏前同样实时触发）。 */
    fun onVehicleSnapshot(context: Context, info: VehicleInfo) {
        val appCtx = context.applicationContext ?: context
        appContext = appCtx
        latestInfo = info
        if (!Prefs(appCtx).parkingSentinelEnabled) return
        if (workerHandler == null) start(appCtx)
        workerHandler?.post {
            runCatching { processOnWorker(appCtx, info, overrideLocked = null) }
                .onFailure { Logx.w(LogTags.SYS, "ParkingSentinel 处理车辆快照异常", it) }
        }
    }

    /** 用户在设置页开启开关或点「立即同步车况」时触发一次主动实况同步（回调切回主线程）。 */
    fun syncManualNowAsync(
        context: Context,
        mainHandler: Handler,
        onDone: ((Boolean, String) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext ?: context
        if (workerHandler == null) start(appCtx)
        workerHandler?.post {
            val prefs = Prefs(appCtx)
            val paired = NeonCloudClient.ensurePairedSync(prefs)
            if (!paired) {
                if (onDone != null) {
                    mainHandler.post { onDone(false, "无法连接云端服务器，请检查车机网络") }
                }
                return@post
            }
            val info = VehicleSignalSampler.snapshot() ?: latestInfo ?: VehicleSignalSampler.ensureSnapshot()
            val loc = ParkingLocationResolver.resolve(appCtx, forceRefresh = true)
            val ok = NeonCloudClient.uploadSnapshotSync(
                context = appCtx,
                prefs = prefs,
                stage = SentinelStage.MANUAL_SYNC,
                tripId = stateMachine.currentTripId.ifEmpty { "manual-${System.currentTimeMillis() / 1000L}" },
                info = info,
                settledBatteryV = info.batteryVoltage,
                location = loc,
            )
            if (onDone != null) {
                val msg = if (ok) "实时车况与定位已同步至云端" else "同步未完成，已加入待传队列"
                mainHandler.post { onDone(ok, msg) }
            }
        }
    }

    fun onSettingChanged(context: Context, enabled: Boolean, mainHandler: Handler) {
        val appCtx = context.applicationContext ?: context
        if (enabled) {
            start(appCtx)
            syncManualNowAsync(appCtx, mainHandler)
        } else {
            workerHandler?.removeCallbacks(timerStepRunnable)
            stateMachine.reset()
        }
    }

    private fun registerSystemHooks(appCtx: Context) {
        EcarxSignals.onCentralLockChanged = { locked ->
            if (Prefs(appCtx).parkingSentinelEnabled) {
                val h = workerHandler
                if (h != null) {
                    h.postAtFrontOfQueue {
                        val base = VehicleSignalSampler.snapshot() ?: latestInfo
                        if (base != null) {
                            runCatching { processOnWorker(appCtx, base.copy(centralLocked = locked), overrideLocked = locked) }
                        }
                    }
                }
            }
        }
        if (receiversRegistered) return
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SHUTDOWN)
            }
            appCtx.registerReceiver(powerReceiver, filter)
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (!Prefs(appCtx).parkingSentinelEnabled) return
                        workerHandler?.postDelayed({
                            runCatching { NeonCloudClient.flushPendingSnapshotIfAny(appCtx, Prefs(appCtx)) }
                        }, 1_500L)
                    }
                }
                cm.registerDefaultNetworkCallback(cb)
                networkCallback = cb
            }
            receiversRegistered = true
        }.onFailure {
            Logx.w(LogTags.SYS, "注册驻车哨兵电源/网络监听异常", it)
        }
    }

    private fun processOnWorker(appCtx: Context, info: VehicleInfo, overrideLocked: Boolean?) {
        val prefs = Prefs(appCtx)
        if (!prefs.parkingSentinelEnabled) return

        // 行车及挂 P 挡期间低频刷新内存驻车定位缓存，确保锁车断电瞬发时 0ms 直取坐标
        if (info.speedKmh >= 5 || info.gear == "P") {
            ParkingLocationResolver.resolve(appCtx, forceRefresh = false)
        }

        val effectiveLocked = overrideLocked ?: info.centralLocked ?: EcarxSignals.centralLocked()
        val nowElapsed = SystemClock.elapsedRealtime()
        val wallSec = System.currentTimeMillis() / 1000L
        val out = stateMachine.onStep(
            ParkingSentinelStateMachine.Input(
                nowMs = nowElapsed,
                wallEpochSec = wallSec,
                ignitionState = info.ignitionState,
                gear = info.gear,
                speedKmh = info.speedKmh,
                centralLocked = effectiveLocked,
                doorsClosed = info.doorsClosed,
                hoodClosed = info.hoodClosed,
                trunkClosed = info.trunkClosed,
                windowsOpen = info.windowsOpen,
                windowsAllClosed = info.windowsAllClosed,
                sunroofOpen = info.sunroofOpen,
                batteryVoltage = info.batteryVoltage,
                batteryEnergyLevel = info.batteryEnergyLevel,
                tiresKpa = info.tires,
                windowMotorSettling = OemWindowController.isWindowMotorSettling(nowElapsed),
            ),
        )

        workerHandler?.removeCallbacks(timerStepRunnable)
        if (out.nextTimerDelayMs > 0L) {
            workerHandler?.postDelayed(timerStepRunnable, out.nextTimerDelayMs)
        }

        val stage = out.reportStage ?: return
        val loc = if (stage.urgent) {
            ParkingLocationResolver.latestCached() ?: ParkingLocationResolver.resolve(appCtx, forceRefresh = false)
        } else {
            ParkingLocationResolver.resolve(appCtx, forceRefresh = stage == SentinelStage.PARKED_P)
        }
        val effectiveInfo = if (effectiveLocked != info.centralLocked) {
            info.copy(centralLocked = effectiveLocked)
        } else {
            info
        }
        NeonCloudClient.uploadSnapshotSync(
            context = appCtx,
            prefs = prefs,
            stage = stage,
            tripId = out.tripId,
            info = effectiveInfo,
            settledBatteryV = out.settledBatteryV,
            location = loc,
        )
    }

    private fun handleScreenOffOrShutdownOnWorker(appCtx: Context) {
        val prefs = Prefs(appCtx)
        if (!prefs.parkingSentinelEnabled) return
        val info = VehicleSignalSampler.snapshot() ?: latestInfo ?: return
        val liveLock = EcarxSignals.centralLocked() ?: info.centralLocked
        if (liveLock == true) {
            processOnWorker(appCtx, info.copy(centralLocked = true), overrideLocked = true)
            return
        }
        val out = stateMachine.onScreenOffOrSuspend(
            nowMs = SystemClock.elapsedRealtime(),
            wallEpochSec = System.currentTimeMillis() / 1000L,
            currentBatteryV = info.batteryVoltage,
        ) ?: return
        val stage = out.reportStage ?: return
        val loc = ParkingLocationResolver.latestCached() ?: ParkingLocationResolver.resolve(appCtx, forceRefresh = false)
        NeonCloudClient.uploadSnapshotSync(
            context = appCtx,
            prefs = prefs,
            stage = stage,
            tripId = out.tripId,
            info = info.copy(centralLocked = liveLock),
            settledBatteryV = out.settledBatteryV,
            location = loc,
        )
    }
}
