package com.cardesk.launcher.oem

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import com.cardesk.launcher.core.DayNightSource
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.nav.AmapDayNight
import com.cardesk.launcher.vehicle.AdaptapiDayNight

/**
 * 纯夜间版 Neon 桌面日夜解耦守护：
 * - Neon 桌面与座舱实心 Dock 全天候固定为深色夜间视觉，不再接管或改写车机全局日夜与高德地图日夜；
 * - 升级至纯夜间架构后首次启动时，一次性静默将车机、Android 系统及高德车机版复原为原厂 `AUTO` 光感自动策略，
 *   把高德地图与原车系统设置的日夜控制权 100% 交还原车。
 */
object OemDayNightController {

    private const val KEY_OEM_AUTO_HANDOFF_DONE = "pure_night_oem_auto_handoff_v1"

    private val workerThread by lazy {
        HandlerThread("oem-daynight-handoff").apply {
            isDaemon = true
            start()
        }
    }
    private val worker by lazy { Handler(workerThread.looper) }

    fun start(context: Context) {
        val ctx = context.applicationContext
        AdaptapiDayNight.listener = null
        val prefs = Prefs(ctx)
        val needHandoff = prefs.dayNightEnabled || !prefs.flag(KEY_OEM_AUTO_HANDOFF_DONE, false)
        if (!needHandoff) return

        prefs.dayNightEnabled = false
        prefs.setFlag(KEY_OEM_AUTO_HANDOFF_DONE, true)
        worker.post {
            restoreSystemToOemAuto(ctx, "pure_night_upgrade_handoff")
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun onConfigChanged(context: Context, fromStart: Boolean = false) = Unit

    /** Neon 桌面视觉恒为夜间深色模式。 */
    @Suppress("UNUSED_PARAMETER")
    fun isGlobalNight(context: Context): Boolean = true

    /** 卸载增强桌面回退原厂前保底复原车机原厂自动日夜策略。 */
    fun restoreOemDefaultAndStop(context: Context) {
        val ctx = context.applicationContext
        AdaptapiDayNight.listener = null
        runCatching { Prefs(ctx).dayNightEnabled = false }
        restoreSystemToOemAuto(ctx, "uninstall_restore_oem")
    }

    private fun restoreSystemToOemAuto(ctx: Context, reason: String) {
        runCatching {
            AdaptapiDayNight.writeVehicleDayNightMode(ctx, DayNightSource.MODE_AUTO)
        }.onFailure { t ->
            Logx.w(LogTags.THEME, "复原车机原厂自动日夜模式异常", t, "reason" to reason)
        }
        runCatching {
            val um = ctx.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            um?.nightMode = UiModeManager.MODE_NIGHT_AUTO
        }
        restoreAmapAutoMode(ctx)
        Logx.i(LogTags.THEME, "已将车机全局与高德日夜控制权交还原厂 AUTO 策略", "reason" to reason)
    }

    private fun restoreAmapAutoMode(ctx: Context) {
        val pm = ctx.packageManager
        val amapCandidates = listOf(
            "com.autonavi.amapautp.yh",
            "com.autonavi.amapauto",
            "com.autonavi.amapautolite",
        )
        for (pkg in amapCandidates) {
            val installed = runCatching { pm.getPackageInfo(pkg, 0); true }.getOrDefault(false)
            if (!installed) continue
            runCatching {
                val intent = Intent(AmapDayNight.ACTION_RECV).apply {
                    setPackage(pkg)
                    setClassName(pkg, AmapDayNight.AMAP_RECEIVER)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra(AmapDayNight.KEY_TYPE, AmapDayNight.KEY_TYPE_SET_DAY_NIGHT)
                    putExtra(AmapDayNight.EXTRA_DAY_NIGHT_MODE, AmapDayNight.MODE_AUTO)
                }
                ctx.sendBroadcast(intent)
            }
        }
    }
}
