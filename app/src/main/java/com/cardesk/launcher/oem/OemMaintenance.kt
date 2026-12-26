package com.cardesk.launcher.oem

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.cardesk.launcher.core.OemRecentsSuppressor
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.cloud.NeonCloudClient
import com.cardesk.launcher.core.cloud.ParkingSentinelController
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.ClusterLyricOverlay
import com.cardesk.launcher.core.media.MediaNotificationListener
import com.cardesk.launcher.core.media.OemDimClusterBridge
import com.cardesk.launcher.core.media.OfficialMediaBridge
import com.cardesk.launcher.core.media.ReversePodcastController
import com.cardesk.launcher.core.media.VoiceMediaBridge
import com.cardesk.launcher.ui.OemKeyRegistry
import com.cardesk.launcher.ui.SettingsOverlay
import com.cardesk.launcher.vehicle.HarmanAudioController
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 领克 E03 原厂桌面增强维护工具：
 * 1. 统计与清理增强桌面自身的缓存与配置数据（严格保留原车 `launcher.db` 布局数据库与原厂 prefs）；
 * 2. 一键卸载增强桌面与全部 E03 配套插件（RRO 透明底栏、修改版媒体中心、修改版小咔 AI 语音），
 *    并复原方控、按键增强、原车最近任务、系统栏与通知监听等全部系统改动。
 */
object OemMaintenance {

    private const val MEDIACENTER_PKG = "ecarx.xsf.mediacenter"
    internal const val XIAOKAGUI_PKG = "com.ecarx.xiaokagui"
    private const val ACTION_XIAOKA_AI_CMD = "com.cardesk.xiaoka.AI_CMD"
    private const val PERM_SECURE_IPC = "android.permission.WRITE_SECURE_SETTINGS"
    private val KNOWN_RRO_PKGS = listOf(
        "com.cardesk.oemdock.cockpit.overlay",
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
        OemDockFastBootController.CACHE_DIR_NAME,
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
        // 清空增强配置前先将极暗夜航保存的背光与已停用的原厂后台组件恢复默认，避免配置清空后残留低背光或禁用态
        runCatching { NightCruiseController.exitAndRestoreSync(appCtx, "clear-data") }
            .onFailure { Logx.w(LogTags.SYS, "清理配置前恢复极暗夜航背光异常", it) }
        runCatching { ReversePodcastController.resetAndCancel() }
        runCatching { ParkingSentinelController.stopAndReset(appCtx) }
        runCatching { NeonCloudClient.wipeCloudAndLocalSync(appCtx) }
            .onFailure { Logx.w(LogTags.SYS, "清理配置前销毁云端驻车哨兵数据异常", it) }
        runCatching { OemMemoryOptimizer.restoreAllToStockSync(appCtx) }
            .onFailure { Logx.w(LogTags.SYS, "清理配置前恢复后台组件状态异常", it) }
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
        // 清理可能残留的公共下载临时安装包目录（/sdcard/Download/CarDesk）
        runCatching {
            val pubDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "CarDesk",
            )
            if (pubDir.exists()) {
                freed += deleteRecursivelyCount(pubDir)
            }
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
        runCatching { NightCruiseController.exitAndRestoreSync(appCtx, "restore-oem") }
            .onFailure { Logx.w(LogTags.SYS, "复原极暗夜航背光默认状态失败", it) }
        runCatching { ReversePodcastController.resetAndCancel() }
        runCatching { ParkingSentinelController.stopAndReset(appCtx) }
        runCatching { NeonCloudClient.wipeCloudAndLocalSync(appCtx) }
            .onFailure { Logx.w(LogTags.SYS, "复原原厂前销毁云端驻车哨兵数据失败", it) }
        runCatching { OfficialMediaBridge.updateClusterLyric(ClusterLyricOverlay.INACTIVE) }
        runCatching { OemDimClusterBridge.stop() }
        runCatching { OemMemoryOptimizer.restoreAllToStockSync(appCtx) }
            .onFailure { Logx.w(LogTags.SYS, "复原原厂后台组件默认启用状态失败", it) }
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
        runCatching { OemDayNightController.restoreOemDefaultAndStop(appCtx) }
            .onFailure { Logx.w(LogTags.THEME, "复原原厂自动日夜策略失败", it) }
        runCatching { HarmanAudioController.restoreMusicProfileForUninstall(appCtx) }
            .onFailure { Logx.w(LogTags.MEDIA, "复原哈曼声学默认状态失败", it) }
        runCatching { OfficialMediaBridge.stop() }
        runCatching { VoiceMediaBridge.stop() }
        runCatching { SystemOps.applyPolicyControl(appCtx, "null") }
        runCatching { SystemOps.setStatusBarDisabled(appCtx, 0) }
        runCatching { appCtx.stopService(Intent(appCtx, OemKeepAliveService::class.java)) }
        runCatching { OemCardEnhancer.releaseOverlaysForUninstall() }
        runCatching { removeNotificationListener(appCtx) }
        Logx.i(LogTags.SYS, "已复原方控、按键增强、日夜策略与系统状态")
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
                val seededVehicleScreenId = runCatching {
                    appCtx.getSharedPreferences("cardesk_oem_widget_prefs", Context.MODE_PRIVATE)
                        .getLong("oem_vehicle_screen_id", -1L)
                }.getOrDefault(-1L)
                clearEnhancerData(appCtx)

                report("正在还原原厂桌面布局数据库…")
                restoreStockLauncherDb(appCtx, seededVehicleScreenId)

                cleanupResidualOverlaysAndLegacyPackages(appCtx, ::report)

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

    private fun cleanupResidualOverlaysAndLegacyPackages(appCtx: Context, report: (String) -> Unit): Int {
        var removed = 0
        report("正在还原原厂底栏…")
        val rroPkgs = (KNOWN_RRO_PKGS + OemTargetProfile.dockRroPkg)
            .filter { it.isNotBlank() }
            .distinct()
        var needReloadSystemUi = false
        for (rro in rroPkgs) {
            if (isPackageInstalled(appCtx, rro)) {
                disableOverlay(rro)
                if (SystemOps.uninstallPackage(appCtx, rro)) {
                    removed++
                    needReloadSystemUi = true
                }
            }
        }
        if (isUpdatedSystemApp(appCtx, OemDockFastBootController.SYSTEMUI_PLUGIN_PKG)) {
            report("正在恢复原厂默认底栏启动逻辑…")
            if (OemDockFastBootController.restoreStockSync(appCtx, reloadSystemUiIfSafe = false)) {
                removed++
                needReloadSystemUi = true
            }
        }
        if (needReloadSystemUi) {
            Thread.sleep(500L)
            OemCardEnhancer.refreshDockOverlayState(appCtx)
            SystemOps.reloadProcessSafely(appCtx, "com.android.systemui")
        }

        if (isUpdatedSystemApp(appCtx, MEDIACENTER_PKG)) {
            report("正在恢复原厂媒体中心（ecarx.xsf.mediacenter）…")
            if (SystemOps.uninstallPackage(appCtx, MEDIACENTER_PKG)) {
                removed++
                Thread.sleep(600L)
                SystemOps.reloadProcessSafely(appCtx, MEDIACENTER_PKG)
            }
        }

        if (isUpdatedSystemApp(appCtx, XIAOKAGUI_PKG)) {
            report("正在恢复原厂语音助手（$XIAOKAGUI_PKG）…")
            prepareXiaokaAiForUninstall(appCtx, report)
            if (SystemOps.uninstallPackage(appCtx, XIAOKAGUI_PKG)) {
                removed++
                Thread.sleep(600L)
                SystemOps.reloadProcessSafely(appCtx, XIAOKAGUI_PKG)
            }
        }
        // 即便未检测到覆盖包，一键卸载时也顺带清理旧版可能遗留的外部目录
        cleanupLegacyXiaokaExternalResidue()
        return removed
    }

    /**
     * 卸载小咔 AI 增强版前的无痕清理握手：
     * 系统应用卸载 `/data/app` 覆盖更新时不会清空 `/data/user/0/com.ecarx.xiaokagui`（保留原厂语音自身数据），
     * 因此先通过受权限保护的有序广播通知增强版小咔自毁其私有加密配置、缓存与 Keystore 密钥，并兜底清除旧版外部目录。
     */
    internal fun prepareXiaokaAiForUninstall(
        context: Context,
        report: ((String) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext
        if (isUpdatedSystemApp(appCtx, XIAOKAGUI_PKG)) {
            report?.invoke("正在通知小咔 AI 清理私有加密配置与缓存…")
            runCatching {
                val svc = Intent().setClassName(XIAOKAGUI_PKG, "com.ecarx.xiaoka.GUIForegroundService")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(svc)
                } else {
                    appCtx.startService(svc)
                }
            }
            Thread.sleep(180L)
            val latch = CountDownLatch(1)
            runCatching {
                val cmd = Intent(ACTION_XIAOKA_AI_CMD).apply {
                    setPackage(XIAOKAGUI_PKG)
                    putExtra("op", "prepare_uninstall")
                    addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND)
                }
                appCtx.sendOrderedBroadcast(
                    cmd,
                    PERM_SECURE_IPC,
                    object : BroadcastReceiver() {
                        override fun onReceive(ctx: Context?, intent: Intent?) {
                            Logx.i(LogTags.SYS, "小咔 AI 自清理广播回执", "resultCode" to resultCode)
                            latch.countDown()
                        }
                    },
                    mainHandler,
                    Activity.RESULT_CANCELED,
                    null,
                    null,
                )
                latch.await(1500L, TimeUnit.MILLISECONDS)
            }.onFailure { t ->
                Logx.w(LogTags.SYS, "发送小咔 AI 自清理广播失败（继续执行卸载回退）", t)
            }
        }
        cleanupLegacyXiaokaExternalResidue()
    }

    private fun cleanupLegacyXiaokaExternalResidue() {
        runCatching {
            val legacyDir = File(Environment.getExternalStorageDirectory(), "xiaoka_ai")
            if (legacyDir.exists()) {
                val bytes = deleteRecursivelyCount(legacyDir)
                Logx.i(LogTags.SYS, "已清理旧版遗留 /sdcard/xiaoka_ai 目录", "freedBytes" to bytes)
            }
        }
    }

    fun isUpdatedSystemApp(context: Context, pkg: String): Boolean = runCatching {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)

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

    /**
     * 一键恢复原厂桌面时还原 `launcher.db`：
     * 1. 若存在首次注入前留存的纯净备份 `launcher.db.oem.bak`，直接无损覆盖还原；
     * 2. 若属于旧版本升级、尚未生成 `.oem.bak` 的存量设备，则精准剔除本增强版插入的自研卡片记录与空 `-2` 屏，并重排 `screenRank`，杜绝卸载后残留空白屏。
     */
    private fun restoreStockLauncherDb(appCtx: Context, seededVehicleScreenId: Long) {
        runCatching {
            val dbFile = appCtx.getDatabasePath("launcher.db") ?: return
            val parent = dbFile.parentFile ?: return
            val bakFile = File(parent, OemCardEnhancer.LAUNCHER_DB_BACKUP_NAME)
            if (bakFile.isFile && bakFile.length() > 0L) {
                for (suffix in listOf("-wal", "-shm", "-journal")) {
                    runCatching { File(dbFile.path + suffix).delete() }
                }
                bakFile.copyTo(dbFile, overwrite = true)
                bakFile.delete()
                Logx.i(LogTags.SYS, "已从纯净备份还原原厂 launcher.db", "bytes" to dbFile.length())
                return
            }
            if (!dbFile.isFile || dbFile.length() <= 0L) return
            SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                db.beginTransaction()
                try {
                    val removedWidgets = db.delete(
                        "favorites",
                        "appWidgetProvider LIKE ?",
                        arrayOf("%com.cardesk.launcher.%"),
                    )
                    if (seededVehicleScreenId >= 0L) {
                        val remainOnSeeded = db.rawQuery(
                            "SELECT COUNT(*) FROM favorites WHERE screen = ?",
                            arrayOf(seededVehicleScreenId.toString()),
                        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                        val totalScreens = db.rawQuery("SELECT COUNT(*) FROM workspaceScreens", null)
                            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
                        if (remainOnSeeded == 0 && totalScreens > 1) {
                            db.delete("workspaceScreens", "_id = ?", arrayOf(seededVehicleScreenId.toString()))
                            val ids = mutableListOf<Long>()
                            db.rawQuery("SELECT _id FROM workspaceScreens ORDER BY screenRank ASC, _id ASC", null).use { c ->
                                while (c.moveToNext()) ids += c.getLong(0)
                            }
                            ids.forEachIndexed { idx, id ->
                                db.execSQL("UPDATE workspaceScreens SET screenRank = ? WHERE _id = ?", arrayOf<Any>(idx, id))
                            }
                        }
                    }
                    db.setTransactionSuccessful()
                    Logx.i(
                        LogTags.SYS,
                        "已从 launcher.db 清理自研增强卡片与空 -2 屏",
                        "removedWidgets" to removedWidgets,
                        "seededScreenId" to seededVehicleScreenId,
                    )
                } finally {
                    db.endTransaction()
                }
            }
        }.onFailure {
            Logx.w(LogTags.SYS, "还原原厂 launcher.db 失败（不影响继续卸载回退）", it)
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
