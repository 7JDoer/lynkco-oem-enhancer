package com.cardesk.launcher.oem

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * E03 原厂底栏（`CarNavigationBar` / `com.ecarx.systemui.plugin`）实心座舱融合样式与一键无损还原控制器。
 *
 * - **座舱融合实心（`cockpit`）**：通过静态不透明纯色 RRO（`com.cardesk.oemdock.cockpit.overlay`，100% 不透明，零模糊、零轮询、零额外窗口）
 *   将夜间死黑 `#FF000000` 微调为座舱曜石深灰 `#FF12151B`、日间 `#FFF8F8F8` 微调为柔雾灰白 `#FFF2F4F8`，并柔化图标防眩对比度与分割线；
 * - **原厂默认底栏（`stock`）**：一键禁用并彻底卸载全部 Dock RRO 覆盖包，安全重载 `com.android.systemui`，100% 无痕恢复出厂底栏；
 * - **行车安全红线**：处于 `D` / `R` 挡或车速 > 0 时严禁重载 `com.android.systemui`，待挂入 `P` 挡或下次启动自动生效。
 */
object OemDockStyleController {

    const val STYLE_COCKPIT = "cockpit"
    const val STYLE_STOCK = "stock"

    const val COCKPIT_RRO_PKG = "com.cardesk.oemdock.cockpit.overlay"
    const val COCKPIT_RRO_ASSET = "oem-dock-cockpit-overlay.apk"
    const val COCKPIT_RRO_VERSION = 1

    val LEGACY_GLASS_RRO_PKGS = listOf(
        "com.cardesk.oemdock.glass.overlay",
        "com.cardesk.oemdock.glass.overlay.e03",
    )

    val ALL_DOCK_RRO_PKGS = (listOf(COCKPIT_RRO_PKG) + LEGACY_GLASS_RRO_PKGS).distinct()

    private val mainHandler = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val seqGen = AtomicInteger(800)

    fun isBusy(): Boolean = busy.get()

    fun isCockpitOverlayActive(context: Context): Boolean {
        val ver = installedVersionCode(context, COCKPIT_RRO_PKG)
        return ver >= COCKPIT_RRO_VERSION && isOverlayEnabled(COCKPIT_RRO_PKG)
    }

    fun isAnyLegacyGlassInstalled(context: Context): Boolean =
        LEGACY_GLASS_RRO_PKGS.any { installedVersionCode(context, it) > 0 }

    /** 行车安全门禁：仅在非 D/R 行驶态且车速为 0 时才允许安全重载 CarSystemUI。 */
    private fun isSafeToReloadSystemUi(): Boolean {
        val snap = runCatching { OemCardEnhancer.latestVehicleInfoSnapshot() }.getOrNull() ?: return true
        val gear = snap.gear.trim().uppercase()
        return gear != "D" && gear != "R" && snap.speedKmh <= 0
    }

    /**
     * 冷启动进入桌面稳定后后台静默校对一次：
     * - 若目标样式已是最新生效态（绝大多数正常启动），零安装、零重载、零闪烁立即返回；
     * - 若刚升级完尚未安装 `cockpit` RRO（或残留旧版透明 `glass` RRO），在 P 挡静止态下一次性静默同步。
     */
    fun syncOnBootIdle(context: Context) {
        val appCtx = context.applicationContext
        val desired = Prefs(appCtx).oemDockStyle
        val cockpitActive = isCockpitOverlayActive(appCtx)
        val hasLegacy = isAnyLegacyGlassInstalled(appCtx)
        val anyCockpitInstalled = installedVersionCode(appCtx, COCKPIT_RRO_PKG) > 0

        val needsWork = when (desired) {
            STYLE_COCKPIT -> !cockpitActive || hasLegacy
            else -> anyCockpitInstalled || hasLegacy
        }
        if (!needsWork) return
        applyDesiredStyleAsync(appCtx, desired, userTriggered = false)
    }

    /**
     * 异步切换底栏样式并在驻车安全条件下立即重载生效。
     */
    fun applyDesiredStyleAsync(
        context: Context,
        desiredStyle: String,
        userTriggered: Boolean,
        onFinished: ((Boolean, String) -> Unit)? = null,
    ) {
        val normalized = if (desiredStyle == STYLE_STOCK) STYLE_STOCK else STYLE_COCKPIT
        val appCtx = context.applicationContext
        Prefs(appCtx).oemDockStyle = normalized
        if (!busy.compareAndSet(false, true)) {
            if (onFinished != null) {
                mainHandler.post { onFinished(false, "正在切换底栏样式，请稍候…") }
            }
            return
        }

        Thread({
            try {
                var changedSystemUi = false

                // 1. 始终先彻底清理已退役的旧版透明毛玻璃 RRO
                for (legacyPkg in LEGACY_GLASS_RRO_PKGS) {
                    if (installedVersionCode(appCtx, legacyPkg) > 0) {
                        setOverlayEnabled(legacyPkg, false)
                        if (SystemOps.uninstallPackage(appCtx, legacyPkg)) {
                            changedSystemUi = true
                            Logx.i(LogTags.THEME, "已清理退役透明 Dock RRO", "pkg" to legacyPkg)
                        }
                    }
                }

                if (normalized == STYLE_STOCK) {
                    // 一键无损还原原厂默认底栏：禁用并彻底卸载实心 RRO
                    if (installedVersionCode(appCtx, COCKPIT_RRO_PKG) > 0) {
                        if (isOverlayEnabled(COCKPIT_RRO_PKG)) {
                            setOverlayEnabled(COCKPIT_RRO_PKG, false)
                            changedSystemUi = true
                        }
                        if (SystemOps.uninstallPackage(appCtx, COCKPIT_RRO_PKG)) {
                            changedSystemUi = true
                        }
                    }
                    if (changedSystemUi) {
                        Thread.sleep(500L)
                        val reloaded = if (isSafeToReloadSystemUi()) {
                            OemPluginInstaller.reloadProcessSafely(appCtx, "com.android.systemui")
                        } else {
                            false
                        }
                        val msg = if (reloaded) {
                            "已卸载覆盖层并一键还原原厂默认底栏"
                        } else {
                            "已卸载底栏覆盖层（挂 P 挡或下次启动后恢复原厂底栏）"
                        }
                        Logx.i(LogTags.THEME, "底栏还原原厂完成", "reloaded" to reloaded)
                        mainHandler.post {
                            OemCardEnhancer.refreshWallpaperAndCards()
                            onFinished?.invoke(true, msg)
                        }
                    } else {
                        mainHandler.post {
                            onFinished?.invoke(true, "当前已是原厂默认底栏")
                        }
                    }
                } else {
                    // 启用座舱融合实心底栏 RRO
                    val curVer = installedVersionCode(appCtx, COCKPIT_RRO_PKG)
                    val wasEnabled = curVer >= COCKPIT_RRO_VERSION && isOverlayEnabled(COCKPIT_RRO_PKG)
                    if (curVer < COCKPIT_RRO_VERSION) {
                        val (installedOk, reason) = installAssetOverlaySilently(appCtx)
                        if (!installedOk) {
                            Logx.w(LogTags.THEME, "安装座舱实心 Dock RRO 失败", "reason" to reason)
                            mainHandler.post {
                                onFinished?.invoke(false, "启用座舱实心底栏失败：$reason")
                            }
                            return@Thread
                        }
                        changedSystemUi = true
                    }
                    if (!isOverlayEnabled(COCKPIT_RRO_PKG)) {
                        setOverlayEnabled(COCKPIT_RRO_PKG, true)
                        changedSystemUi = true
                    }
                    val nowActive = isCockpitOverlayActive(appCtx)
                    if (!nowActive) {
                        mainHandler.post {
                            onFinished?.invoke(false, "底栏覆盖层未就绪，请稍后重试")
                        }
                        return@Thread
                    }
                    if (changedSystemUi || (!wasEnabled && userTriggered)) {
                        Thread.sleep(450L)
                        val reloaded = if (isSafeToReloadSystemUi()) {
                            OemPluginInstaller.reloadProcessSafely(appCtx, "com.android.systemui")
                        } else {
                            false
                        }
                        val msg = if (reloaded) {
                            "已切换为座舱融合实心底栏"
                        } else {
                            "已启用座舱实心底栏（行驶中不重载底栏，挂 P 挡或下次启动生效）"
                        }
                        Logx.i(LogTags.THEME, "启用座舱实心底栏完成", "reloaded" to reloaded)
                        mainHandler.post {
                            OemCardEnhancer.refreshWallpaperAndCards()
                            onFinished?.invoke(true, msg)
                        }
                    } else {
                        mainHandler.post {
                            onFinished?.invoke(true, "当前已是座舱融合实心底栏")
                        }
                    }
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.THEME, "切换底栏样式异常", t)
                mainHandler.post {
                    onFinished?.invoke(false, "切换底栏样式异常：${t.message ?: t.javaClass.simpleName}")
                }
            } finally {
                busy.set(false)
            }
        }, "oem-dock-style-switch").start()
    }

    private fun installAssetOverlaySilently(appCtx: Context): Pair<Boolean, String> {
        val action = "com.cardesk.oem.DOCK_RRO_INSTALL_${seqGen.incrementAndGet()}"
        val latch = CountDownLatch(1)
        val status = AtomicInteger(PackageInstaller.STATUS_FAILURE)
        var statusMsg = ""
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                status.set(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
                statusMsg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                latch.countDown()
            }
        }
        return try {
            appCtx.registerReceiver(receiver, IntentFilter(action))
            val installer = appCtx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(COCKPIT_RRO_PKG)
            }
            val sid = installer.createSession(params)
            installer.openSession(sid).use { session ->
                appCtx.assets.open(COCKPIT_RRO_ASSET).use { input ->
                    session.openWrite("dock_cockpit_rro.apk", 0, -1).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    sid,
                    Intent(action).setPackage(appCtx.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(pi.intentSender)
            }
            val done = latch.await(15L, TimeUnit.SECONDS)
            if (done && status.get() == PackageInstaller.STATUS_SUCCESS) {
                true to "OK"
            } else if (installedVersionCode(appCtx, COCKPIT_RRO_PKG) >= COCKPIT_RRO_VERSION) {
                true to "OK"
            } else {
                false to statusMsg.ifBlank { if (!done) "安装超时" else "status=${status.get()}" }
            }
        } catch (t: Throwable) {
            false to (t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { appCtx.unregisterReceiver(receiver) }
        }
    }

    private fun installedVersionCode(ctx: Context, pkg: String): Int = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(pkg, 0).versionCode
    }.getOrDefault(0)

    private fun isOverlayEnabled(pkg: String): Boolean = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: return@runCatching false
        val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
        val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching false
        val infoObj = om.javaClass.getMethod("getOverlayInfo", String::class.java, Int::class.javaPrimitiveType)
            .invoke(om, pkg, 0) ?: return@runCatching false
        (runCatching { infoObj.javaClass.getMethod("isEnabled").invoke(infoObj) as? Boolean }.getOrNull())
            ?: infoObj.toString().contains("STATE_ENABLED")
    }.getOrDefault(false)

    private fun setOverlayEnabled(pkg: String, enabled: Boolean): Boolean = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: return@runCatching false
        val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
        val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching false
        (om.javaClass.getMethod(
            "setEnabled",
            String::class.java,
            Boolean::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        ).invoke(om, pkg, enabled, 0) as? Boolean) ?: true
    }.getOrDefault(false)
}
