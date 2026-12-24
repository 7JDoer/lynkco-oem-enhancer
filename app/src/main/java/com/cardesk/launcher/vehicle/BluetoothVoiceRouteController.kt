package com.cardesk.launcher.vehicle

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.Locale

/**
 * 蓝牙连接时「语音输入走手机」路由控制器（支持跨熄火重启与重连持久化记忆）。
 *
 * ## 原理
 * - 车机蓝牙同时挂载 `A2dpSink`（高清立体声媒体）与 `HeadsetClient`（HFP 免提通话/车载麦克风）；
 * - 只要 HFP 保持连接，手机端微信语音、输入法语音转文字或语音助手都会强制请求蓝牙 SCO 窄带拾音链路（0.8~1.5s 握手延迟并打断媒体音乐）；
 * - 开启「蓝牙语音输入走手机」后，仅将 `HeadsetClient`（profile=16）设为 `PRIORITY_OFF(0)` 并断开 HFP，
 *   100% 保持 `A2dpSink(11)` 与 `AvrcpController` 不断连；
 * - 关闭开关时立即恢复已记录设备的 `PRIORITY_AUTO_CONNECT(1000)` 并对当前已连蓝牙媒体的手机主动重连 HFP。
 */
object BluetoothVoiceRouteController {

    private const val PROFILE_A2DP_SINK = 11
    private const val PROFILE_HEADSET_CLIENT = 16

    private const val PRIORITY_OFF = 0
    private const val PRIORITY_AUTO_CONNECT = 1000
    private const val CONNECTION_POLICY_FORBIDDEN = 0
    private const val CONNECTION_POLICY_ALLOWED = 100

    private const val ACTION_HFP_CLIENT_CONNECTION_CHANGED =
        "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"
    private const val ACTION_HFP_CLIENT_AUDIO_CHANGED =
        "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED"
    private const val ACTION_A2DP_SINK_CONNECTION_CHANGED =
        "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var headsetClientProxy: BluetoothProfile? = null

    @Volatile
    private var a2dpSinkProxy: BluetoothProfile? = null

    private val verifyRunnable = Runnable {
        val ctx = appContext ?: return@Runnable
        syncRoute(ctx, "verify-followup")
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            when (profile) {
                PROFILE_HEADSET_CLIENT -> {
                    headsetClientProxy = proxy
                    Logx.i(LogTags.MEDIA, "BluetoothVoiceRoute: HeadsetClient 代理已连接")
                }
                PROFILE_A2DP_SINK -> {
                    a2dpSinkProxy = proxy
                    Logx.i(LogTags.MEDIA, "BluetoothVoiceRoute: A2dpSink 代理已连接")
                }
            }
            val ctx = appContext
            if (ctx != null) {
                syncRoute(ctx, "proxy-connected-$profile")
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            when (profile) {
                PROFILE_HEADSET_CLIENT -> headsetClientProxy = null
                PROFILE_A2DP_SINK -> a2dpSinkProxy = null
            }
        }
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            runCatching {
                val ctx = (context?.applicationContext ?: appContext) ?: return
                val act = intent?.action.orEmpty()
                when (act) {
                    BluetoothAdapter.ACTION_STATE_CHANGED -> {
                        val st = intent?.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
                        if (st == BluetoothAdapter.STATE_ON) {
                            bindProfileProxies(ctx)
                            scheduleSync(ctx, "adapter-on", 250L)
                        }
                    }
                    ACTION_HFP_CLIENT_CONNECTION_CHANGED -> {
                        val st = intent?.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) ?: -1
                        if (st == BluetoothProfile.STATE_CONNECTING || st == BluetoothProfile.STATE_CONNECTED) {
                            val prefs = Prefs(ctx)
                            if (prefs.bluetoothPhoneMicPreferred) {
                                val dev = extractDevice(intent)
                                if (dev != null) {
                                    muteHfpForDevice(prefs, dev, "hfp-state-$st")
                                } else {
                                    syncRoute(ctx, "hfp-state-$st")
                                }
                            }
                        }
                    }
                    ACTION_HFP_CLIENT_AUDIO_CHANGED -> {
                        val prefs = Prefs(ctx)
                        if (prefs.bluetoothPhoneMicPreferred) {
                            val dev = extractDevice(intent)
                            if (dev != null) {
                                muteHfpForDevice(prefs, dev, "hfp-sco-audio")
                            } else {
                                syncRoute(ctx, "hfp-sco-audio")
                            }
                        }
                    }
                    ACTION_A2DP_SINK_CONNECTION_CHANGED -> {
                        val st = intent?.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) ?: -1
                        if (st == BluetoothProfile.STATE_CONNECTED) {
                            scheduleSync(ctx, "a2dp-connected", 180L)
                        }
                    }
                }
            }.onFailure {
                Logx.w(LogTags.MEDIA, "BluetoothVoiceRoute 广播处理异常", it)
            }
        }
    }

    fun initAsync(context: Context) {
        val ctx = context.applicationContext ?: context
        appContext = ctx
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    initialized = true
                    registerBtReceiver(ctx)
                    bindProfileProxies(ctx)
                }
            }
        } else if (headsetClientProxy == null || a2dpSinkProxy == null) {
            bindProfileProxies(ctx)
        }
        scheduleSync(ctx, "init", 200L)
    }

    /**
     * 设置页切换「蓝牙语音输入走手机」开关后即时生效并持久化。
     */
    fun setPhoneMicPreferred(context: Context, preferPhoneMic: Boolean) {
        val ctx = context.applicationContext ?: context
        runCatching {
            val prefs = Prefs(ctx)
            prefs.bluetoothPhoneMicPreferred = preferPhoneMic
        }
        initAsync(ctx)
        syncRoute(ctx, if (preferPhoneMic) "user-enable-phone-mic" else "user-restore-car-hfp")
        mainHandler.removeCallbacks(verifyRunnable)
        mainHandler.postDelayed(verifyRunnable, 900L)
    }

    private fun scheduleSync(ctx: Context, reason: String, delayMs: Long) {
        mainHandler.postDelayed({ syncRoute(ctx, reason) }, delayMs)
    }

    private fun registerBtReceiver(ctx: Context) {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(ACTION_HFP_CLIENT_CONNECTION_CHANGED)
                addAction(ACTION_HFP_CLIENT_AUDIO_CHANGED)
                addAction(ACTION_A2DP_SINK_CONNECTION_CHANGED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(btReceiver, filter, 2)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                ctx.registerReceiver(btReceiver, filter)
            }
        }.onFailure {
            Logx.w(LogTags.MEDIA, "BluetoothVoiceRoute 注册广播失败", it)
        }
    }

    private fun bindProfileProxies(ctx: Context) {
        runCatching {
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
            if (!adapter.isEnabled) return
            if (headsetClientProxy == null) {
                adapter.getProfileProxy(ctx, profileListener, PROFILE_HEADSET_CLIENT)
            }
            if (a2dpSinkProxy == null) {
                adapter.getProfileProxy(ctx, profileListener, PROFILE_A2DP_SINK)
            }
        }.onFailure {
            Logx.w(LogTags.MEDIA, "BluetoothVoiceRoute 获取蓝牙代理失败", it)
        }
    }

    private fun syncRoute(ctx: Context, reason: String) {
        runCatching {
            val prefs = Prefs(ctx)
            val preferPhoneMic = prefs.bluetoothPhoneMicPreferred
            val mutedMacs = prefs.bluetoothHfpMutedMacs
            // 默认关闭且无历史静默记录时零干预，100% 保持原厂蓝牙行为
            if (!preferPhoneMic && mutedMacs.isEmpty() && !reason.startsWith("user-")) {
                return
            }
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
            if (!adapter.isEnabled) return
            val hfp = headsetClientProxy
            if (hfp == null) {
                bindProfileProxies(ctx)
                return
            }

            if (preferPhoneMic) {
                val targets = LinkedHashMap<String, BluetoothDevice>()
                collectProfileDevices(hfp, targets)
                a2dpSinkProxy?.let { collectProfileDevices(it, targets) }
                runCatching { adapter.bondedDevices }.getOrNull()?.forEach { dev ->
                    val mac = safeAddress(dev)
                    if (mac.isNotEmpty()) targets[mac] = dev
                }
                for (dev in targets.values) {
                    muteHfpForDevice(prefs, dev, reason)
                }
            } else {
                val a2dpConnected = LinkedHashMap<String, BluetoothDevice>()
                a2dpSinkProxy?.let { sink ->
                    runCatching { sink.connectedDevices }.getOrNull()?.forEach { dev ->
                        val mac = safeAddress(dev)
                        if (mac.isNotEmpty()) a2dpConnected[mac] = dev
                    }
                }
                val toRestore = LinkedHashMap<String, BluetoothDevice>()
                runCatching { adapter.bondedDevices }.getOrNull()?.forEach { dev ->
                    val mac = safeAddress(dev)
                    if (mac.isNotEmpty() && (mutedMacs.contains(mac) || a2dpConnected.containsKey(mac))) {
                        toRestore[mac] = dev
                    }
                }
                for ((mac, dev) in a2dpConnected) {
                    toRestore[mac] = dev
                }
                for ((mac, dev) in toRestore) {
                    val prioOk = setHfpAutoConnect(hfp, dev, enabled = true)
                    val shouldConnectNow = a2dpConnected.containsKey(mac) &&
                        runCatching { hfp.getConnectionState(dev) }.getOrDefault(BluetoothProfile.STATE_DISCONNECTED) ==
                        BluetoothProfile.STATE_DISCONNECTED
                    val connOk = if (shouldConnectNow) invokeDeviceBool(hfp, "connect", dev) else false
                    Logx.i(
                        LogTags.MEDIA,
                        "BluetoothVoiceRoute: 恢复车载蓝牙 HFP 通话/麦克风通道",
                        "reason" to reason,
                        "mac" to maskMac(mac),
                        "prioOk" to prioOk,
                        "connectTriggered" to shouldConnectNow,
                        "connOk" to connOk,
                    )
                }
                if (mutedMacs.isNotEmpty()) {
                    prefs.bluetoothHfpMutedMacs = emptySet()
                }
            }
        }.onFailure {
            Logx.w(LogTags.MEDIA, "BluetoothVoiceRoute 同步路由异常", it, "reason" to reason)
        }
    }

    private fun muteHfpForDevice(prefs: Prefs, device: BluetoothDevice, reason: String) {
        val hfp = headsetClientProxy ?: return
        val mac = safeAddress(device)
        if (mac.isEmpty()) return
        val state = runCatching { hfp.getConnectionState(device) }.getOrDefault(BluetoothProfile.STATE_DISCONNECTED)
        val prioOk = setHfpAutoConnect(hfp, device, enabled = false)
        var scoDisconnected = false
        var hfpDisconnected = false
        if (state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_CONNECTING) {
            scoDisconnected = invokeDeviceBool(hfp, "disconnectAudio", device)
            hfpDisconnected = invokeDeviceBool(hfp, "disconnect", device)
        }
        val recorded = prefs.bluetoothHfpMutedMacs
        if (!recorded.contains(mac)) {
            prefs.bluetoothHfpMutedMacs = recorded + mac
        }
        if (state != BluetoothProfile.STATE_DISCONNECTED || reason.startsWith("user-")) {
            Logx.i(
                LogTags.MEDIA,
                "BluetoothVoiceRoute: 已切换语音输入走手机（断开 HFP，保留 A2DP 媒体）",
                "reason" to reason,
                "mac" to maskMac(mac),
                "prevState" to state,
                "prioOk" to prioOk,
                "scoOff" to scoDisconnected,
                "hfpOff" to hfpDisconnected,
            )
        }
    }

    private fun collectProfileDevices(proxy: BluetoothProfile, out: MutableMap<String, BluetoothDevice>) {
        val states = intArrayOf(
            BluetoothProfile.STATE_CONNECTING,
            BluetoothProfile.STATE_CONNECTED,
        )
        val list = runCatching { proxy.getDevicesMatchingConnectionStates(states) }.getOrNull()
            ?: runCatching { proxy.connectedDevices }.getOrNull()
            ?: emptyList()
        for (dev in list) {
            val mac = safeAddress(dev)
            if (mac.isNotEmpty()) out[mac] = dev
        }
    }

    private fun setHfpAutoConnect(proxy: BluetoothProfile, device: BluetoothDevice, enabled: Boolean): Boolean {
        val targetPriority = if (enabled) PRIORITY_AUTO_CONNECT else PRIORITY_OFF
        val byPriority = runCatching {
            val cur = proxy.javaClass.getMethod("getPriority", BluetoothDevice::class.java)
                .invoke(proxy, device) as? Int
            if (cur == targetPriority) return@runCatching true
            (proxy.javaClass.getMethod("setPriority", BluetoothDevice::class.java, Int::class.javaPrimitiveType)
                .invoke(proxy, device, targetPriority) as? Boolean) ?: false
        }.getOrNull()
        if (byPriority != null) return byPriority

        val targetPolicy = if (enabled) CONNECTION_POLICY_ALLOWED else CONNECTION_POLICY_FORBIDDEN
        return runCatching {
            (proxy.javaClass.getMethod("setConnectionPolicy", BluetoothDevice::class.java, Int::class.javaPrimitiveType)
                .invoke(proxy, device, targetPolicy) as? Boolean) ?: false
        }.getOrDefault(false)
    }

    private fun invokeDeviceBool(proxy: BluetoothProfile, methodName: String, device: BluetoothDevice): Boolean =
        runCatching {
            (proxy.javaClass.getMethod(methodName, BluetoothDevice::class.java)
                .invoke(proxy, device) as? Boolean) ?: false
        }.getOrDefault(false)

    private fun extractDevice(intent: Intent?): BluetoothDevice? {
        if (intent == null) return null
        return runCatching {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) as? BluetoothDevice
        }.getOrNull()
    }

    private fun safeAddress(device: BluetoothDevice?): String =
        runCatching { device?.address?.trim()?.uppercase(Locale.ROOT).orEmpty() }.getOrDefault("")

    private fun maskMac(mac: String): String =
        if (mac.length >= 8) "***" + mac.takeLast(8) else mac
}
