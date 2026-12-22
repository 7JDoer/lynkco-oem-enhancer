package com.cardesk.launcher.oem

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.OemRecentsSuppressor
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaNotificationListener
import com.cardesk.launcher.ui.OemKeyRegistry
import com.cardesk.launcher.ui.SettingsOverlay
import java.io.File

/**
 * 领克 E03 原厂桌面增强维护工具：
 * 1. 统计与清理增强桌面自身的缓存与配置数据（严格保留原车 `launcher.db` 布局数据库与原厂 prefs）；
 * 2. 一键卸载增强桌面与全部 E03 配套插件（RRO 透明底栏、修改版媒体中心、修改版小咔 AI 语音），
 *    并复原方控、按键增强、原车最近任务、系统栏与通知监听等全部系统改动。
 */
object OemMaintenance {

    private const val MEDIACENTER_PKG = "ecarx.xsf.mediacenter"
    private const val XIAOKAGUI_PKG = "com.ecarx.xiaokagui"
    private val KNOWN_RRO_PKGS = listOf(
        "com.cardesk.oemdock.glass.overlay",
        "com.cardesk.oemdock.glass.overlay.e03",
    )
    private val ENHANCER_DATA_DIRS = listOf(
        "logs",
        "wallpapers",
        "custom_wallpapers",
        "car3d-models",
        "car3d",
        "car_models",
        "lyric_cache",
        "wallpaper_cache",
        "car3d_cache",
        "lan_install",
    )
    private val mainHandler = Handler(Looper.getMainLooper())

    data class StorageStats(
        val cacheBytes: Long,
        val dataBytes: Long,
    )

    fun inspectStorage(context: Context): StorageStats {
        val appCtx = context.applicationContext
        val cacheBytes = cacheTargets(appCtx).sumOf { dirSize(it) }
        val dataBytes = enhancerDataFiles(appCtx).sumOf { dirSize(it) }
        return StorageStats(cacheBytes = cacheBytes, dataBytes = dataBytes)
    }

    /** 清理增强桌面自身的缓存目录（不动原车桌面数据库，不动用户局域网传输目录）。 */
    fun clearCache(context: Context): Long {
        val appCtx = context.applicationContext
        var freed = 0L
        for (target in cacheTargets(appCtx)) {
            freed += deleteChildren(target)
        }
        Logx.i(LogTags.SYS, "清理增强桌面缓存完成", "freedBytes" to freed)
        return freed
    }

    /**
     * 清理增强桌面自身的缓存 + 配置数据（`cardesk*.xml`、日志、壁纸/车模私有目录）。
     * 严格保留原车 `ecarx.launcher3` 的 `databases/` 与 `com.android.launcher3.*.xml`。
     */
    fun clearEnhancerData(context: Context): Long {
        val appCtx = context.applicationContext
        var freed = clearCache(appCtx)
        // 先清空进程内 SharedPreferences 内存缓存，防止系统退出时把旧内存值写回已删除的 xml
        val dataRoot = appCtx.filesDir?.parentFile
        val prefsDir = dataRoot?.let { File(it, "shared_prefs") }
        prefsDir?.listFiles()?.forEach { f ->
            val name = f.name
            val lower = name.lowercase()
            if (lower.startsWith("cardesk") && lower.endsWith(".xml")) {
                val prefName = name.substring(0, name.length - 4)
                runCatching {
                    appCtx.getSharedPreferences(prefName, Context.MODE_PRIVATE).edit().clear().commit()
                }
            }
        }
        for (target in enhancerDataFiles(appCtx)) {
            freed += deleteRecursivelyCount(target)
        }
        Logx.i(LogTags.SYS, "清理增强桌面缓存与配置数据完成", "freedBytes" to freed)
        return freed
    }

    /** 安全重启增强桌面进程（释放浮层并刷新日志后结束进程，系统约 1 秒内自动拉起干净新实例）。 */
    fun restartLauncher(context: Context) {
        Logx.i(LogTags.SYS, "用户触发重启增强桌面")
        runCatching { OemCardEnhancer.releaseOverlaysForUninstall() }
        runCatching { Logx.flush(500L) }
        mainHandler.postDelayed({
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 250L)
    }

    /**
     * 复原全部方控、按键增强、原车最近任务、系统栏策略、通知监听与后台服务。
     */
    fun restoreKeyAndSystemFeatures(context: Context) {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        runCatching {
            prefs.keysEnhanced = false
            prefs.setFlag(SettingsOverlay.KEY_BRIDGE_ENABLED, false)
            prefs.setFlag(OemRecentsSuppressor.KEY_APPLIED, false)
        }
        runCatching { OemKeyRegistry.stop(appCtx) }
            .onFailure { Logx.w(LogTags.KEYS, "复原方控/按键增强失败", it) }
        runCatching { OemRecentsSuppressor.release(appCtx, prefs) }
            .onFailure { Logx.w(LogTags.HOME, "复原原车最近任务失败", it) }
        // 兜底确保原车最近任务包处于可用状态
        runCatching {
            val pm = appCtx.packageManager
            pm.getPackageInfo(OemRecentsSuppressor.TARGET_PACKAGE, 0)
            pm.setApplicationEnabledSetting(
                OemRecentsSuppressor.TARGET_PACKAGE,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                0,
            )
        }
        runCatching { SystemOps.applyPolicyControl(appCtx, "null") }
        runCatching { SystemOps.setStatusBarDisabled(appCtx, 0) }
        runCatching { appCtx.stopService(Intent(appCtx, ClusterLyricsService::class.java)) }
        runCatching { appCtx.stopService(Intent(appCtx, OemKeepAliveService::class.java)) }
        runCatching { OemCardEnhancer.releaseOverlaysForUninstall() }
        runCatching { removeNotificationListener(appCtx) }
        Logx.i(LogTags.SYS, "已复原方控、按键增强与系统状态")
    }

    /**
     * 一键卸载：
     * 1. 复原方控、按键增强、最近任务、系统栏与后台服务；
     * 2. 清理增强桌面自身的缓存与配置数据；
     * 3. 禁用并卸载全部 RRO 透明底栏插件；
     * 4. 若安装了修改版 `com.ecarx.systemui.plugin`（/data/app 覆盖更新），卸载更新以恢复原厂插件；
     * 5. 卸载 `ecarx.launcher3` 覆盖更新，自动恢复原厂默认桌面。
     */
    fun uninstallAllAndRestoreOem(
        context: Context,
        onProgress: (String) -> Unit,
        onFinished: (Boolean, String) -> Unit,
    ) {
        val appCtx = context.applicationContext
        Thread({
            fun report(msg: String) {
                Logx.i(LogTags.SYS, "一键卸载进度", "step" to msg)
                mainHandler.post { onProgress(msg) }
            }
            try {
                report("正在复原方控、按键增强与系统栏…")
                restoreKeyAndSystemFeatures(appCtx)

                report("正在清理增强桌面缓存与配置数据…")
                clearEnhancerData(appCtx)

                uninstallPluginsInternal(appCtx, ::report)

                report("正在卸载增强桌面并恢复原厂默认版本…")
                val selfPkg = appCtx.packageName
                val submitted = SystemOps.uninstallPackage(appCtx, selfPkg)
                if (submitted) {
                    mainHandler.post {
                        onFinished(true, "已提交卸载并恢复原厂桌面，桌面将自动重启")
                    }
                } else {
                    // 无 DELETE_PACKAGES 权限时回退系统卸载界面
                    mainHandler.post {
                        runCatching {
                            val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$selfPkg")).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            appCtx.startActivity(intent)
                        }
                        onFinished(false, "请按系统弹窗确认卸载以恢复原厂桌面")
                    }
                }
            } catch (t: Throwable) {
                Logx.e(LogTags.SYS, "一键卸载执行异常", t)
                mainHandler.post {
                    onFinished(false, "卸载异常：${t.message ?: "未知错误"}")
                }
            }
        }, "cardesk-oem-uninstall").start()
    }

    /**
     * 仅卸载 E03 增强插件（RRO 透明底栏、修改版 `ecarx.xsf.mediacenter`、修改版 `com.ecarx.xiaokagui`），
     * 保留增强桌面本身与现有配置。
     */
    fun uninstallPluginsOnly(
        context: Context,
        onProgress: (String) -> Unit,
        onFinished: (Boolean, String) -> Unit,
    ) {
        val appCtx = context.applicationContext
        Thread({
            fun report(msg: String) {
                Logx.i(LogTags.SYS, "仅卸载插件进度", "step" to msg)
                mainHandler.post { onProgress(msg) }
            }
            try {
                val removed = uninstallPluginsInternal(appCtx, ::report)
                val msg = if (removed == 0) {
                    "未检测到已安装的增强插件"
                } else {
                    "已卸载 $removed 个增强插件并恢复原厂组件，增强桌面已保留"
                }
                mainHandler.post { onFinished(true, msg) }
            } catch (t: Throwable) {
                Logx.e(LogTags.SYS, "仅卸载插件执行异常", t)
                mainHandler.post {
                    onFinished(false, "卸载插件异常：${t.message ?: "未知错误"}")
                }
            }
        }, "cardesk-oem-uninstall-plugins").start()
    }

    private fun uninstallPluginsInternal(appCtx: Context, report: (String) -> Unit): Int {
        var removed = 0
        report("正在卸载透明 Dock 插件（RRO）…")
        val rroPkgs = (KNOWN_RRO_PKGS + OemTargetProfile.dockRroPkg)
            .filter { it.isNotBlank() }
            .distinct()
        var rroRemoved = false
        for (rro in rroPkgs) {
            if (isPackageInstalled(appCtx, rro)) {
                disableOverlay(rro)
                if (SystemOps.uninstallPackage(appCtx, rro)) {
                    removed++
                    rroRemoved = true
                }
            }
        }
        if (rroRemoved) {
            Thread.sleep(500L)
            OemCardEnhancer.refreshDockOverlayState(appCtx)
            OemPluginInstaller.reloadProcessSafely(appCtx, "com.android.systemui")
        }

        if (isUpdatedSystemApp(appCtx, MEDIACENTER_PKG)) {
            report("正在恢复原厂媒体中心（ecarx.xsf.mediacenter）…")
            if (SystemOps.uninstallPackage(appCtx, MEDIACENTER_PKG)) {
                removed++
                Thread.sleep(600L)
                OemPluginInstaller.reloadProcessSafely(appCtx, MEDIACENTER_PKG)
            }
        }

        if (isUpdatedSystemApp(appCtx, XIAOKAGUI_PKG)) {
            report("正在恢复原厂小咔语音助手（$XIAOKAGUI_PKG）…")
            if (SystemOps.uninstallPackage(appCtx, XIAOKAGUI_PKG)) {
                removed++
                Thread.sleep(600L)
                OemPluginInstaller.reloadProcessSafely(appCtx, XIAOKAGUI_PKG)
            }
        }
        return removed
    }

    fun isUpdatedSystemApp(context: Context, pkg: String): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)

    fun installedPluginSummary(context: Context): String {
        val found = mutableListOf<String>()
        val rroPkgs = (KNOWN_RRO_PKGS + OemTargetProfile.dockRroPkg)
            .filter { it.isNotBlank() }
            .distinct()
        for (rro in rroPkgs) {
            if (isPackageInstalled(context, rro)) {
                found += "透明 Dock 插件（$rro）"
            }
        }
        if (isUpdatedSystemApp(context, MEDIACENTER_PKG)) {
            found += "修改版媒体中心（$MEDIACENTER_PKG）"
        }
        if (isUpdatedSystemApp(context, XIAOKAGUI_PKG)) {
            found += "修改版小咔语音助手（$XIAOKAGUI_PKG）"
        }
        return if (found.isEmpty()) "未检测到额外增强插件" else found.joinToString("、")
    }

    private fun isPackageInstalled(context: Context, pkg: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun disableOverlay(pkg: String) {
        runCatching {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay")
                ?: return@runCatching
            val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
            val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
                ?: return@runCatching
            om.javaClass.getMethod(
                "setEnabled",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            ).invoke(om, pkg, false, 0)
        }
    }

    private fun removeNotificationListener(context: Context) {
        val cn = ComponentName(context, MediaNotificationListener::class.java).flattenToString()
        val current = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        if (current.isBlank() || !current.contains(cn)) return
        val updated = current.split(':')
            .filter { it.isNotBlank() && it != cn }
            .joinToString(":")
        Settings.Secure.putString(context.contentResolver, "enabled_notification_listeners", updated)
    }

    private fun cacheTargets(context: Context): List<File> {
        val list = mutableListOf<File>()
        context.cacheDir?.let { list += it }
        context.externalCacheDir?.let { list += it }
        context.codeCacheDir?.let { list += it }
        return list.distinctBy { it.absolutePath }
    }

    private fun enhancerDataFiles(context: Context): List<File> {
        val list = mutableListOf<File>()
        val dataRoot = context.filesDir?.parentFile
        val prefsDir = dataRoot?.let { File(it, "shared_prefs") }
        prefsDir?.listFiles()?.forEach { f ->
            val lower = f.name.lowercase()
            if (lower.startsWith("cardesk") && lower.endsWith(".xml")) {
                list += f
            }
        }
        val filesDir = context.filesDir
        val extFilesDir = context.getExternalFilesDir(null)
        for (name in ENHANCER_DATA_DIRS) {
            filesDir?.let { File(it, name) }?.takeIf { it.exists() }?.let { list += it }
            extFilesDir?.let { File(it, name) }?.takeIf { it.exists() }?.let { list += it }
        }
        return list.distinctBy { it.absolutePath }
    }

    private fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.listFiles()?.forEach { total += dirSize(it) }
        return total
    }

    private fun deleteChildren(dir: File): Long {
        if (!dir.exists() || !dir.isDirectory) return 0L
        var freed = 0L
        dir.listFiles()?.forEach { child ->
            freed += deleteRecursivelyCount(child)
        }
        return freed
    }

    private fun deleteRecursivelyCount(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) {
            val len = file.length()
            return if (file.delete()) len else 0L
        }
        var freed = 0L
        file.listFiles()?.forEach { freed += deleteRecursivelyCount(it) }
        file.delete()
        return freed
    }
}
