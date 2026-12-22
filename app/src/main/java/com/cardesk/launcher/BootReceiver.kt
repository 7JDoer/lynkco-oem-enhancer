package com.cardesk.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 开机广播接收器（纯领克 E03 原厂桌面增强运行态）：
 * - 原厂 HOME 桌面与原厂底部 Dock 由 `ecarx.launcher3` 自身负责拉起，本接收器不再拉起旧独立版桌面或全局 Dock；
 * - 仅按用户配置在开机后静默恢复：自动 ADB（有线/无线）、副屏歌词服务（若开启）与自动车载热点。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_LOCKED_BOOT_COMPLETED
        ) {
            return
        }
        Logx.init(context.applicationContext)
        Logx.i(
            LogTags.APP,
            "收到开机广播",
            "action" to intent.action,
            "bootMs" to android.os.SystemClock.elapsedRealtime(),
        )
        applyAdbAutoStart(context)
        applyClusterLyricsStart(context)
        // 开机自动热点：与桌面启动共用 10 分钟冷却，避免重复开关。
        runCatching {
            com.cardesk.launcher.core.HotspotController.applyAutoStart(context, "开机广播")
        }.onFailure { Logx.w(LogTags.SYS, "开机自动热点失败", it) }
    }

    /**
     * 开机把「仪表歌词投射」服务拉起来。
     *
     * ## 为什么桌面起来之后还要再拉一次
     *
     * 桌面是 HOME 应用，冷启动一般会被系统拉起 → `MainActivity` 里已经起过一次。
     * 但 Android 10+ 禁止后台启动 Activity，上面那次 `startActivity` **可能失败**
     * （车机不主动 re-launch HOME 时尤其容易失败）；
     * 桌面起不来 = `MainActivity.startLaunchServices` 跑不到 = 投射服务不会起来。
     *
     * 所以这里独立拉一次。开机广播的接收方在系统里有**临时白名单**
     * （`BOOT_COMPLETED` 在 Android 8+ 的后台启动豁免名单里），
     * 所以 `startService` 不会被后台执行限制挡掉。
     *
     * 失败不重试：服务自己带指数退避（1s → 30s），
     * 屏还没热起来 / 悬浮窗权限还没生效时它会自己重连。
     */
    private fun applyClusterLyricsStart(context: Context) {
        val app = context.applicationContext
        if (!Prefs(app).clusterOverlayEnabled) return
        runCatching { com.cardesk.launcher.cluster.ClusterLyricsService.apply(app) }
            .onFailure { Logx.w(LogTags.CLUSTER, "开机启动仪表歌词投射失败", it) }
    }

    /**
     * 开机自动打开 ADB（按设置页的两个开关）。
     *
     * ## 修复 2.0.16-preview「自动 ADB 无效，需手动开启」
     *
     * 这里以前只调 `enableDebug()` + `enableWireless()`：写设置、切端口，
     * **没有切 USB 功能位**。这台车机的 adbd 要等 USB 功能位切到 ADB 才被拉起，
     * 所以自动链路跑完状态页是「已开启」、电脑却连不上；手动按钮
     * （`enableUsbSession()` = 开调试 + 切 USB 功能位）才真的通。
     *
     * 现在执行链路统一收在 [com.cardesk.launcher.core.AdbAutoStart]：
     * 与手动按钮同一条链路、内部后台线程、失败退避重试、结果落盘并写日志。
     * 桌面冷启动（`LauncherView`）也调同一个入口 —— 有些车机（含这台）
     * 冷启动不发 `BOOT_COMPLETED`，光靠广播就是永远不执行。
     */
    private fun applyAdbAutoStart(context: Context) {
        runCatching {
            com.cardesk.launcher.core.AdbAutoStart.apply(
                context,
                com.cardesk.launcher.core.AdbAutoStart.TRIGGER_BOOT,
            )
        }.onFailure { Logx.w(LogTags.SYS, "开机自动 ADB 触发失败", it) }
    }

}
