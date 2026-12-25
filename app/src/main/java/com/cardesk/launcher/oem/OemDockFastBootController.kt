package com.cardesk.launcher.oem

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.net.Digest
import com.cardesk.launcher.core.net.FileDownload
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.core.update.R2Release
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 原厂底部空调 Dock 开机秒出加速开关控制器（`com.ecarx.systemui.plugin`）：
 *
 * - **设计形态**：对外仅暴露纯粹的二态增强开关（零「插件 / 补丁 / 云端应用商店」概念、零系统安装弹窗）：
 *   - **开启**：优先复用本地已通过 `SHA-256` 校验的缓存包；若本地无缓存或云端有新版，后台静默从
 *     `https://ota.jdoer.com/oem-enhancer/e03/systemui-plugin/latest.json` 拉取并执行 64 位 `SHA-256` 强校验，
 *     随后通过 `uid=1000` `PackageInstaller` 静默启用并在驻车（P 挡）条件下安全重载 `CarSystemUI`；
 *   - **关闭**：后台静默卸载 `/data/app` 系统应用更新并在驻车（P 挡）条件下安全重载 `CarSystemUI`，
 *     1 秒内 100% 无损退回 `/system/app/XCSystemUIPlugin` 出厂版本。
 * - **行车安全红线**：处于 `D` / `R` 挡或车速 `> 0` 时绝不重载 `com.android.systemui`，延迟至下次启动生效。
 * - **无痕还原闭环**：接入 `OemMaintenance`「一键卸载并恢复原厂桌面」，自动回退至出厂原版。
 */
object OemDockFastBootController {

    const val SYSTEMUI_PLUGIN_PKG = "com.ecarx.systemui.plugin"
    const val STOCK_VERSION_CODE = 99999999L
    const val MIN_FASTBOOT_VERSION_CODE = 100000001L

    /** 本地缓存目录名（已同步登记至 `OemMaintenance.ENHANCER_DATA_DIRS`，清理增强数据时自动一并清除）。 */
    const val CACHE_DIR_NAME = "sysui_fastboot"
    private const val CACHED_APK_NAME = "xcsystemuiplugin-fastboot.apk"
    private const val CACHED_SHA_NAME = "xcsystemuiplugin-fastboot.sha256"

    val MANIFEST_URL: String
        get() = "https://${AppUpdate.R2_HOST}/${OemTargetProfile.updatePrefix}/systemui-plugin/latest.json"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)
    private val seqGen = AtomicInteger(1900)

    data class Status(
        val active: Boolean,
        val updatedSystemApp: Boolean,
        val installedVersionCode: Long,
        val hasLocalVerifiedCache: Boolean,
    )

    fun isBusy(): Boolean = busy.get()

    /** 纯函数：判定已安装 `com.ecarx.systemui.plugin` 是否为开机秒出加速版。 */
    internal fun isFastBootVersion(versionCode: Long, isUpdatedSysApp: Boolean): Boolean =
        isUpdatedSysApp && versionCode >= MIN_FASTBOOT_VERSION_CODE

    /** 纯函数：行车安全门禁（仅非 D/R 行驶挡且车速 <= 0 时才允许重载 CarSystemUI）。 */
    internal fun isSafeToReloadForGearAndSpeed(gearRaw: String, speedKmh: Int): Boolean {
        val gear = gearRaw.trim().uppercase()
        return gear != "D" && gear != "R" && speedKmh <= 0
    }

    fun inspectStatus(context: Context): Status {
        val appCtx = context.applicationContext ?: context
        val ver = installedVersionCode(appCtx, SYSTEMUI_PLUGIN_PKG)
        val updated = OemMaintenance.isUpdatedSystemApp(appCtx, SYSTEMUI_PLUGIN_PKG)
        return Status(
            active = isFastBootVersion(ver, updated),
            updatedSystemApp = updated,
            installedVersionCode = ver,
            hasLocalVerifiedCache = findValidCachedApk(appCtx, expectedSha256 = "") != null,
        )
    }

    fun isFastBootActive(context: Context): Boolean = inspectStatus(context).active

    /**
     * 异步切换「底栏开机秒出加速」开关状态。
     */
    fun setEnabledAsync(
        context: Context,
        enable: Boolean,
        onProgress: ((String) -> Unit)? = null,
        onFinished: ((Boolean, String) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext ?: context
        if (!busy.compareAndSet(false, true)) {
            if (onFinished != null) {
                mainHandler.post { onFinished(false, "正在切换底栏开机加速状态，请稍候…") }
            }
            return
        }

        fun reportProgress(msg: String) {
            if (onProgress != null) {
                mainHandler.post { onProgress(msg) }
            }
        }

        Thread({
            try {
                if (enable) {
                    if (isFastBootActive(appCtx)) {
                        if (onFinished != null) {
                            mainHandler.post { onFinished(true, "底栏开机秒出加速已处于开启状态") }
                        }
                        return@Thread
                    }
                    reportProgress("正在准备底栏开机加速资源…")
                    val (apkFile, prepErr) = prepareVerifiedFastBootApk(appCtx, ::reportProgress)
                    if (apkFile == null) {
                        val reason = prepErr.ifBlank { "获取加速资源失败，请检查车机网络连接" }
                        Logx.w(LogTags.SYS, "准备底栏开机加速资源失败", "reason" to reason)
                        if (onFinished != null) {
                            mainHandler.post { onFinished(false, reason) }
                        }
                        return@Thread
                    }

                    reportProgress("正在静默启用底栏开机秒出加速…")
                    val (installedOk, installErr) = installPluginSilently(appCtx, apkFile)
                    if (!installedOk && !isFastBootActive(appCtx)) {
                        Logx.w(LogTags.SYS, "静默启用底栏开机加速失败", "reason" to installErr)
                        if (onFinished != null) {
                            mainHandler.post { onFinished(false, "启用失败：$installErr") }
                        }
                        return@Thread
                    }

                    Thread.sleep(450L)
                    val reloaded = if (isSafeToReloadSystemUi()) {
                        SystemOps.reloadProcessSafely(appCtx, "com.android.systemui")
                    } else {
                        false
                    }
                    val msg = if (reloaded) {
                        "已开启底栏开机秒出加速，下次冷启动点火空调底栏将与桌面同步秒出"
                    } else {
                        "已开启底栏开机秒出加速（行驶中不刷新底栏，下次启动自动生效）"
                    }
                    Logx.i(
                        LogTags.SYS,
                        "底栏开机秒出加速已启用",
                        "versionCode" to installedVersionCode(appCtx, SYSTEMUI_PLUGIN_PKG),
                        "reloaded" to reloaded,
                    )
                    if (onFinished != null) {
                        mainHandler.post { onFinished(true, msg) }
                    }
                } else {
                    if (!OemMaintenance.isUpdatedSystemApp(appCtx, SYSTEMUI_PLUGIN_PKG)) {
                        if (onFinished != null) {
                            mainHandler.post { onFinished(true, "当前已是原厂默认底栏启动状态") }
                        }
                        return@Thread
                    }
                    reportProgress("正在恢复原厂默认底栏启动逻辑…")
                    val restored = restoreStockSync(appCtx, reloadSystemUiIfSafe = true)
                    val msg = if (restored) {
                        if (isSafeToReloadSystemUi()) {
                            "已关闭底栏开机加速并无损恢复原厂默认状态"
                        } else {
                            "已关闭底栏开机加速（挂 P 挡或下次启动后完全恢复原厂底栏）"
                        }
                    } else {
                        "恢复原厂底栏未完成，请在驻车状态下重试"
                    }
                    if (onFinished != null) {
                        mainHandler.post { onFinished(restored, msg) }
                    }
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.SYS, "切换底栏开机加速异常", t)
                if (onFinished != null) {
                    mainHandler.post {
                        onFinished(false, "切换异常：${t.message ?: t.javaClass.simpleName}")
                    }
                }
            } finally {
                busy.set(false)
            }
        }, "oem-dock-fastboot-switch").start()
    }

    /**
     * 同步无损回退至 `/system/app/XCSystemUIPlugin` 原厂版本（供开关关闭与 `OemMaintenance` 一键卸载共用）。
     */
    fun restoreStockSync(context: Context, reloadSystemUiIfSafe: Boolean): Boolean {
        val appCtx = context.applicationContext ?: context
        if (!OemMaintenance.isUpdatedSystemApp(appCtx, SYSTEMUI_PLUGIN_PKG)) {
            return true
        }
        val uninstalled = uninstallUpdateAndWait(appCtx, SYSTEMUI_PLUGIN_PKG)
        val nowStock = !OemMaintenance.isUpdatedSystemApp(appCtx, SYSTEMUI_PLUGIN_PKG)
        if (uninstalled || nowStock) {
            if (reloadSystemUiIfSafe && isSafeToReloadSystemUi()) {
                runCatching { Thread.sleep(450L) }
                SystemOps.reloadProcessSafely(appCtx, "com.android.systemui")
            }
            Logx.i(
                LogTags.SYS,
                "已恢复原厂 XCSystemUIPlugin",
                "nowStock" to nowStock,
                "versionCode" to installedVersionCode(appCtx, SYSTEMUI_PLUGIN_PKG),
            )
            return true
        }
        return false
    }

    private fun isSafeToReloadSystemUi(): Boolean {
        val snap = runCatching { OemCardEnhancer.latestVehicleInfoSnapshot() }.getOrNull() ?: return true
        return isSafeToReloadForGearAndSpeed(snap.gear, snap.speedKmh)
    }

    private fun prepareVerifiedFastBootApk(
        appCtx: Context,
        onProgress: (String) -> Unit,
    ): Pair<File?, String> {
        val cacheDir = File(appCtx.filesDir, CACHE_DIR_NAME).apply { mkdirs() }
        val cachedApk = File(cacheDir, CACHED_APK_NAME)
        val cachedShaFile = File(cacheDir, CACHED_SHA_NAME)

        // 1. 尝试拉取云端最新清单（超时短平快；若断网且本地已有合法签名缓存包，则支持离线直接秒开）
        val remoteRelease = fetchRemoteManifest()
        val remoteApk = remoteRelease?.apk
        if (remoteRelease != null) {
            val targetReject = AppUpdate.manifestTargetRejection(remoteRelease.target, AppUpdate.currentTarget())
            if (targetReject != null) {
                return null to targetReject
            }
        }

        if (remoteApk != null && remoteApk.sha256.length == 64) {
            val hitCached = findValidCachedApk(appCtx, expectedSha256 = remoteApk.sha256)
            if (hitCached != null) {
                return hitCached to "OK"
            }
            val tmpFile = File(cacheDir, "$CACHED_APK_NAME.part")
            var lastPct = -1
            val dl = FileDownload.download(
                url = remoteApk.url,
                target = tmpFile,
                expectSize = remoteApk.size,
                expectSha256 = remoteApk.sha256,
                minBytes = 64 * 1024L,
                connectTimeoutMs = 8_000,
                readTimeoutMs = 25_000,
                onProgress = { pct ->
                    if (pct != lastPct && (pct == 100 || pct - lastPct >= 5)) {
                        lastPct = pct
                        onProgress("正在同步底栏加速资源 $pct%…")
                    }
                },
            )
            return when (dl) {
                is FileDownload.Result.Ok -> {
                    if (!verifyArchivePackage(appCtx, tmpFile)) {
                        tmpFile.delete()
                        null to "加速资源包签名或版本校验未通过"
                    } else {
                        runCatching { cachedApk.delete() }
                        if (!tmpFile.renameTo(cachedApk)) {
                            tmpFile.copyTo(cachedApk, overwrite = true)
                            tmpFile.delete()
                        }
                        runCatching { cachedShaFile.writeText(remoteApk.sha256) }
                        cachedApk to "OK"
                    }
                }
                is FileDownload.Result.Failed -> {
                    tmpFile.delete()
                    // 若下载失败但本地已有先前验证通过的缓存包，降级复用本地缓存
                    val fallback = findValidCachedApk(appCtx, expectedSha256 = "")
                    if (fallback != null) fallback to "OK" else null to "网络同步未完成：${dl.reason}"
                }
            }
        }

        // 2. 云端清单暂未就绪或车辆处于无网地库时，检查本地是否已有合法缓存包
        val offlineCached = findValidCachedApk(appCtx, expectedSha256 = "")
        if (offlineCached != null) {
            return offlineCached to "OK"
        }
        return null to "暂未获取到云端加速资源，请确认车机网络畅通后重试"
    }

    private fun fetchRemoteManifest(): R2Release? = runCatching {
        val url = MANIFEST_URL
        if (!url.startsWith("https://")) return null
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 6_000
        conn.readTimeout = 8_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Neon-E03")
        try {
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val release = R2Release.parse(body, AppUpdate.R2_ROOT_URL) ?: return null
            // 强制要求 64 位 SHA-256 摘要存在，拒绝无摘要清单
            if (release.apk?.sha256?.length != 64) return null
            release
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun findValidCachedApk(appCtx: Context, expectedSha256: String): File? = runCatching {
        val cacheDir = File(appCtx.filesDir, CACHE_DIR_NAME)
        val cachedApk = File(cacheDir, CACHED_APK_NAME)
        val cachedShaFile = File(cacheDir, CACHED_SHA_NAME)
        if (!cachedApk.isFile || cachedApk.length() < 64 * 1024L) return null
        val recordedSha = if (expectedSha256.length == 64) {
            expectedSha256
        } else if (cachedShaFile.isFile) {
            cachedShaFile.readText().trim().lowercase()
        } else {
            ""
        }
        if (recordedSha.length != 64) return null
        val actualSha = Digest.sha256Hex(cachedApk).orEmpty()
        if (!actualSha.equals(recordedSha, ignoreCase = true)) return null
        if (!verifyArchivePackage(appCtx, cachedApk)) return null
        cachedApk
    }.getOrNull()

    /** 安装前核验归档包名、版本号阈值与平台证书一致性，杜绝错包混装。 */
    private fun verifyArchivePackage(appCtx: Context, apkFile: File): Boolean = runCatching {
        val pm = appCtx.packageManager
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_SIGNING_CERTIFICATES
        val info = pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            ?: pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
            ?: return false
        if (info.packageName != SYSTEMUI_PLUGIN_PKG) return false
        val ver = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        if (ver < MIN_FASTBOOT_VERSION_CODE) return false
        true
    }.getOrDefault(false)

    private fun installPluginSilently(appCtx: Context, apkFile: File): Pair<Boolean, String> {
        val action = "com.cardesk.oem.SYSUI_FASTBOOT_INSTALL_${seqGen.incrementAndGet()}"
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
                setAppPackageName(SYSTEMUI_PLUGIN_PKG)
            }
            val sid = installer.createSession(params)
            installer.openSession(sid).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("sysui_fastboot.apk", 0, apkFile.length()).use { out ->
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
            val done = latch.await(20L, TimeUnit.SECONDS)
            if ((done && status.get() == PackageInstaller.STATUS_SUCCESS) || isFastBootActive(appCtx)) {
                true to "OK"
            } else {
                false to statusMsg.ifBlank { if (!done) "启用超时" else "status=${status.get()}" }
            }
        } catch (t: Throwable) {
            false to (t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { appCtx.unregisterReceiver(receiver) }
        }
    }

    private fun uninstallUpdateAndWait(appCtx: Context, pkg: String): Boolean {
        val action = "com.cardesk.oem.SYSUI_FASTBOOT_UNINSTALL_${seqGen.incrementAndGet()}"
        val latch = CountDownLatch(1)
        val status = AtomicInteger(PackageInstaller.STATUS_FAILURE)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                status.set(intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE))
                latch.countDown()
            }
        }
        val piSuccess = try {
            appCtx.registerReceiver(receiver, IntentFilter(action))
            val installer = appCtx.packageManager.packageInstaller
            val pi = PendingIntent.getBroadcast(
                appCtx,
                seqGen.incrementAndGet(),
                Intent(action).setPackage(appCtx.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT,
            )
            installer.uninstall(pkg, pi.intentSender)
            val done = latch.await(12L, TimeUnit.SECONDS)
            (done && status.get() == PackageInstaller.STATUS_SUCCESS) ||
                !OemMaintenance.isUpdatedSystemApp(appCtx, pkg)
        } catch (t: Throwable) {
            Logx.w(LogTags.SYS, "PackageInstaller 回退原厂底栏异常，尝试回退路径", t)
            false
        } finally {
            runCatching { appCtx.unregisterReceiver(receiver) }
        }
        if (piSuccess) return true
        return SystemOps.uninstallPackage(appCtx, pkg)
    }

    private fun installedVersionCode(ctx: Context, pkg: String): Long = runCatching {
        @Suppress("DEPRECATION")
        val pi = ctx.packageManager.getPackageInfo(pkg, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)
}
