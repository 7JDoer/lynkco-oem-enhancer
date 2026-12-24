package com.cardesk.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import android.util.Log
import com.cardesk.launcher.core.AdbAutoStart
import com.cardesk.launcher.core.HotspotController
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.update.AppUpdate

/**
 * 开机与覆盖升级广播接收器（领克 E03 原厂桌面增强运行态）：
 * - 原厂 HOME 桌面与原厂底部 Dock 由 `ecarx.launcher3` 自身负责拉起；
 * - 开机广播（`BOOT_COMPLETED` / `LOCKED_BOOT_COMPLETED`）：在用户存储已解锁的前提下静默恢复自动 ADB 与自动车载热点；
 * - 自身覆盖更新广播（`MY_PACKAGE_REPLACED`）：记录新版本安装完成并在后台即时清理已安装完毕的 OTA 临时包。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        runCatching {
            val ctx = context ?: return
            val action = runCatching { intent?.action }.getOrNull() ?: return
            val unlocked = runCatching {
                (ctx.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked != false
            }.getOrDefault(true)
            if (!unlocked) {
                Log.i("BootReceiver", "skip $action before user CE storage unlock")
                return
            }
            val appCtx = ctx.applicationContext ?: ctx
            if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                runCatching { Logx.init(appCtx) }
                Logx.i(
                    LogTags.APP,
                    "Neon 覆盖升级完成（MY_PACKAGE_REPLACED）",
                    "version" to AppUpdate.versionLabel(appCtx),
                )
                Thread({
                    runCatching { AppUpdate.purgeStaleUpdateCache(appCtx) }
                        .onFailure { Logx.w(LogTags.SYS, "清理历史更新包缓存异常", it) }
                }, "cardesk-post-update-purge").start()
                return
            }
            if (action != Intent.ACTION_BOOT_COMPLETED &&
                action != Intent.ACTION_LOCKED_BOOT_COMPLETED
            ) {
                return
            }
            runCatching { Logx.init(appCtx) }
            Logx.i(
                LogTags.APP,
                "收到开机广播",
                "action" to action,
                "bootMs" to android.os.SystemClock.elapsedRealtime(),
            )
            runCatching {
                AdbAutoStart.apply(appCtx, AdbAutoStart.TRIGGER_BOOT)
            }.onFailure { Logx.w(LogTags.SYS, "开机自动 ADB 触发失败", it) }
            runCatching {
                HotspotController.applyAutoStart(appCtx, "开机广播")
            }.onFailure { Logx.w(LogTags.SYS, "开机自动热点失败", it) }
        }.onFailure {
            Log.w("BootReceiver", "onReceive failed", it)
        }
    }
}
