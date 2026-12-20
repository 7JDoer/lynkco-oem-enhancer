package com.cardesk.launcher.oem

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.apkstore.ApkEntry
import com.cardesk.launcher.core.apkstore.ApkStore
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.update.AppUpdate
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 车机配套修改插件云端一键安装器：
 * - 不将大体积插件打进桌面安装包（保持桌面包轻量）；
 * - 从云端应用库（`https://file.chuxi.bid/cardesk/apks.json`）按当前目标机型（820A / E03）
 *   自动匹配对应版本插件，经 [ApkStore.download] 下载并校验大小与 SHA-256 后静默安装并安全重载生效；
 * - 极轻量（~8KB）的 E03 透明底栏 RRO 支持云端优先 + 本地 8KB 资产兜底。
 */
object OemPluginInstaller {

    enum class PluginType {
        SYSTEMUI_DOCK_PLUGIN,
        DOCK_RRO_OVERLAY,
        MEDIACENTER_PATCH,
        XIAOKA_AI_PATCH,
    }

    data class PluginSpec(
        val id: String,
        val type: PluginType,
        val title: String,
        val description: String,
        val pkg: String,
        val fallbackAssetName: String,
        val targetVersion: Int,
        val reloadProcessPkg: String? = null,
    )

    data class PluginStatus(
        val spec: PluginSpec,
        val cloudEntry: ApkEntry?,
        val assetFallbackAvailable: Boolean,
        val installedVersion: Int,
        val isUpdatedSystemApp: Boolean,
        val rroEnabled: Boolean,
    ) {
        val canInstall: Boolean
            get() = cloudEntry != null || assetFallbackAvailable

        val isUpToDate: Boolean
            get() = when (spec.type) {
                PluginType.DOCK_RRO_OVERLAY -> installedVersion >= spec.targetVersion && rroEnabled
                PluginType.SYSTEMUI_DOCK_PLUGIN,
                PluginType.MEDIACENTER_PATCH,
                PluginType.XIAOKA_AI_PATCH ->
                    installedVersion >= spec.targetVersion && isUpdatedSystemApp
            }

        val sourceLabel: String
            get() = when {
                cloudEntry != null -> {
                    val sizeText = if (cloudEntry.size > 0L) formatSize(cloudEntry.size) else "未知大小"
                    "云端应用库：${cloudEntry.file}（$sizeText）"
                }
                assetFallbackAvailable -> "内置轻量覆盖层（8 KB）"
                else -> "云端应用库暂未匹配到适配包"
            }

        val statusLabel: String
            get() = when {
                isUpToDate -> "已安装最新 (v$installedVersion)"
                !canInstall -> "云端未匹配到适配包"
                installedVersion > 0 && spec.type == PluginType.DOCK_RRO_OVERLAY && !rroEnabled ->
                    "已安装但未启用 (v$installedVersion)"
                installedVersion > 0 && isUpdatedSystemApp ->
                    "可升级 (v$installedVersion → v${spec.targetVersion})"
                else -> "未安装修改版 (目标 v${spec.targetVersion})"
            }
    }

    data class InspectResult(
        val statuses: List<PluginStatus>,
        val cloudError: String? = null,
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val seqGen = AtomicInteger(200)

    @Volatile
    private var busy = false

    fun isBusy(): Boolean = busy

    /** 按当前编译目标（820A / E03）返回对应的配套修改插件定义。 */
    fun specsForCurrentTarget(): List<PluginSpec> {
        val list = mutableListOf<PluginSpec>()
        if (OemTargetProfile.usesNativeSystemUiPlugin) {
            list += PluginSpec(
                id = "systemui_dock",
                type = PluginType.SYSTEMUI_DOCK_PLUGIN,
                title = "系统 Dock 栏修改插件（XCSystemUIPlugin）",
                description = "原生透明/磨砂底栏、左侧 [Home | 抽屉] 按键、第三方应用 Dock 解锁与空调中轴对齐（820A 专用）",
                pkg = OemTargetProfile.systemUiPluginPkg,
                fallbackAssetName = OemTargetProfile.systemUiPluginAsset,
                targetVersion = OemTargetProfile.systemUiPluginVersion,
                reloadProcessPkg = "com.android.systemui",
            )
        } else if (OemTargetProfile.dockRroPkg.isNotBlank()) {
            list += PluginSpec(
                id = "dock_rro",
                type = PluginType.DOCK_RRO_OVERLAY,
                title = "透明 Dock 栏毛玻璃插件（RRO）",
                description = "覆盖原厂底栏实心背景为透明，配合桌面底部毛玻璃壁纸羽化显示（E03 专用）",
                pkg = OemTargetProfile.dockRroPkg,
                fallbackAssetName = OemTargetProfile.dockRroAsset,
                targetVersion = OemTargetProfile.dockRroVersion.coerceAtLeast(1),
                reloadProcessPkg = null,
            )
        }
        if (OemTargetProfile.mediaCenterPkg.isNotBlank() && OemTargetProfile.mediaCenterVersion > 0) {
            list += PluginSpec(
                id = "mediacenter",
                type = PluginType.MEDIACENTER_PATCH,
                title = "媒体中心修改插件（MediaCenter）",
                description = "支持「嗨领克」语音点歌、收藏与切歌直接接管 QQ/网易云/汽水/积木等第三方音乐（${OemTargetProfile.displayName} 专用）",
                pkg = OemTargetProfile.mediaCenterPkg,
                fallbackAssetName = OemTargetProfile.mediaCenterAsset,
                targetVersion = OemTargetProfile.mediaCenterVersion,
                reloadProcessPkg = OemTargetProfile.mediaCenterPkg,
            )
        }
        if (OemTargetProfile.targetId == "820a") {
            list += PluginSpec(
                id = "xiaoka_ai",
                type = PluginType.XIAOKA_AI_PATCH,
                title = "小咔 AI 语音增强插件（AIXiaokaGUI）",
                description = "支持自定义唤醒词、云端大模型连续对话、硅基流动模板与手机扫码配置（820A 专用）",
                pkg = "com.ecarx.xiaoka",
                fallbackAssetName = "",
                targetVersion = 20990101,
                reloadProcessPkg = "com.ecarx.xiaoka",
            )
        } else if (OemTargetProfile.targetId == "e03") {
            list += PluginSpec(
                id = "xiaoka_ai",
                type = PluginType.XIAOKA_AI_PATCH,
                title = "小咔 AI 语音增强插件（GKAIServiceUI）",
                description = "支持自定义唤醒词、云端大模型连续对话、硅基流动模板与手机扫码配置（E03 专用）",
                pkg = "com.ecarx.xiaokagui",
                fallbackAssetName = "",
                targetVersion = 20990101,
                reloadProcessPkg = "com.ecarx.xiaokagui",
            )
        }
        return list
    }

    /** 异步拉取云端应用清单并检测当前车机各适配插件状态（回调在主线程）。 */
    fun inspectPluginsAsync(
        context: Context,
        onResult: (InspectResult) -> Unit,
    ) {
        val appCtx = context.applicationContext
        Thread({
            val result = inspectPluginsBlocking(appCtx)
            mainHandler.post { onResult(result) }
        }, "cardesk-plugin-inspect").start()
    }

    private fun inspectPluginsBlocking(appCtx: Context): InspectResult {
        val fetched = ApkStore.fetchIndex(appCtx)
        val cloudItems = when (fetched) {
            is ApkStore.FetchResult.Ok -> fetched.index.items
            is ApkStore.FetchResult.Failed -> emptyList()
        }
        val cloudErr = (fetched as? ApkStore.FetchResult.Failed)?.reason
        val targetId = OemTargetProfile.targetId.lowercase(Locale.ROOT)
        val statuses = specsForCurrentTarget().map { spec ->
            val matched = matchCloudEntry(spec, targetId, cloudItems)
            val fallbackAsset = hasAsset(appCtx, spec.fallbackAssetName)
            val ver = installedVersionCode(appCtx, spec.pkg)
            val updated = isUpdatedSystemApp(appCtx, spec.pkg)
            val rroOn = if (spec.type == PluginType.DOCK_RRO_OVERLAY && ver > 0) {
                isOverlayEnabled(spec.pkg)
            } else {
                false
            }
            PluginStatus(
                spec = spec,
                cloudEntry = matched,
                assetFallbackAvailable = fallbackAsset,
                installedVersion = ver,
                isUpdatedSystemApp = updated,
                rroEnabled = rroOn,
            )
        }
        return InspectResult(statuses = statuses, cloudError = cloudErr)
    }

    /** 按车型与插件类型从云端应用库条目中精准匹配最新适配包（严格隔离 820A / E03）。 */
    private fun matchCloudEntry(spec: PluginSpec, targetId: String, items: List<ApkEntry>): ApkEntry? {
        if (items.isEmpty()) return null
        val isE03 = targetId == "e03"
        val candidates = items.filter { entry ->
            val hay = "${entry.file} ${entry.name} ${entry.url}".lowercase(Locale.ROOT)
            when (spec.type) {
                PluginType.SYSTEMUI_DOCK_PLUGIN -> {
                    val isDockPlugin = hay.contains("xcsystemuiplugin") ||
                        (hay.contains("systemui") && hay.contains("dock"))
                    if (!isDockPlugin) {
                        false
                    } else if (isE03) {
                        hay.contains("e03")
                    } else {
                        !hay.contains("e03") && (hay.contains("820a") || hay.contains("753"))
                    }
                }
                PluginType.DOCK_RRO_OVERLAY -> {
                    val isRro = hay.contains("oem-dock-glass-overlay") || hay.contains("oemdock")
                    if (!isRro) {
                        false
                    } else if (isE03) {
                        !hay.contains("820a")
                    } else {
                        hay.contains("820a")
                    }
                }
                PluginType.MEDIACENTER_PATCH -> {
                    val isMc = hay.contains("mediacenter")
                    if (!isMc) {
                        false
                    } else if (isE03) {
                        hay.contains("e03")
                    } else {
                        !hay.contains("e03")
                    }
                }
                PluginType.XIAOKA_AI_PATCH -> {
                    if (isE03) {
                        hay.contains("gkaiserviceui") || (hay.contains("e03") && (hay.contains("xiaoka") || hay.contains("gkai")))
                    } else {
                        !hay.contains("e03") && hay.contains("xiaoka")
                    }
                }
            }
        }
        if (candidates.isEmpty()) return null
        // 清单已按 addedAt 倒序排列，显式按 addedAt 倒序取最新条目
        return candidates.maxByOrNull { it.addedAt }
    }

    /** 一键从云端下载并安装当前车机全部适配插件。 */
    fun installAll(
        context: Context,
        statuses: List<PluginStatus>,
        forceReinstall: Boolean = false,
        onProgress: (String) -> Unit,
        onFinished: (Boolean, String) -> Unit,
    ) {
        if (statuses.isEmpty()) {
            mainHandler.post { onFinished(false, "当前机型暂无可安装的适配插件") }
            return
        }
        runInstallQueue(context, statuses, forceReinstall, onProgress, onFinished)
    }

    /** 单独从云端下载并安装/重装某一个插件。 */
    fun installSingle(
        context: Context,
        status: PluginStatus,
        onProgress: (String) -> Unit,
        onFinished: (Boolean, String) -> Unit,
    ) {
        runInstallQueue(context, listOf(status), forceReinstall = true, onProgress = onProgress, onFinished = onFinished)
    }

    private fun runInstallQueue(
        context: Context,
        items: List<PluginStatus>,
        forceReinstall: Boolean,
        onProgress: (String) -> Unit,
        onFinished: (Boolean, String) -> Unit,
    ) {
        if (busy) {
            mainHandler.post { onFinished(false, "正在执行插件安装，请稍候…") }
            return
        }
        busy = true
        val appCtx = context.applicationContext
        Thread({
            fun report(msg: String) {
                Logx.i(LogTags.SYS, "云端一键插件安装进度", "msg" to msg)
                mainHandler.post { onProgress(msg) }
            }

            var installedCount = 0
            var skippedCount = 0
            val failedList = mutableListOf<String>()
            try {
                val total = items.size
                items.forEachIndexed { idx, st ->
                    val spec = st.spec
                    val prefix = "[${idx + 1}/$total] ${spec.title}"
                    if (!st.canInstall) {
                        failedList += "${spec.title}（云端暂无适配包）"
                        report("$prefix：云端暂无适配包，跳过")
                        return@forEachIndexed
                    }

                    val curVer = installedVersionCode(appCtx, spec.pkg)
                    val curUpdated = isUpdatedSystemApp(appCtx, spec.pkg)
                    val curRroOn = spec.type == PluginType.DOCK_RRO_OVERLAY && curVer > 0 && isOverlayEnabled(spec.pkg)
                    val alreadyLatest = when (spec.type) {
                        PluginType.DOCK_RRO_OVERLAY -> curVer >= spec.targetVersion && curRroOn
                        else -> curVer >= spec.targetVersion && curUpdated
                    }
                    if (!forceReinstall && alreadyLatest) {
                        skippedCount++
                        report("$prefix：已是最新版（v$curVer），跳过")
                        return@forEachIndexed
                    }

                    val installResult: Pair<Boolean, String> = if (st.cloudEntry != null) {
                        val entry = st.cloudEntry
                        var lastPct = -1
                        report("$prefix：正在从云端下载 ${entry.file}…")
                        val downloaded: File? = ApkStore.download(
                            context = appCtx,
                            entry = entry,
                            onProgress = { pct ->
                                if (pct != lastPct && (pct % 10 == 0 || pct == 100)) {
                                    lastPct = pct
                                    mainHandler.post {
                                        onProgress("$prefix：正在从云端下载 $pct%…")
                                    }
                                }
                            },
                        )
                        if (downloaded == null || !downloaded.exists()) {
                            false to "云端下载或校验失败"
                        } else {
                            try {
                                report("$prefix：下载校验通过，正在静默安装…")
                                val first = downloaded.inputStream().use { input ->
                                    installStreamSilently(appCtx, spec, input)
                                }
                                if (!first.first && spec.type == PluginType.DOCK_RRO_OVERLAY &&
                                    first.second.contains("INCOMPATIBLE", ignoreCase = true)
                                ) {
                                    report("$prefix：检测到旧版签名冲突，正在清理旧版并重装…")
                                    setOverlayEnabled(spec.pkg, false)
                                    SystemOps.uninstallPackage(appCtx, spec.pkg)
                                    downloaded.inputStream().use { input ->
                                        installStreamSilently(appCtx, spec, input)
                                    }
                                } else if (!first.first && !SystemOps.hasPermission(appCtx, SystemOps.Capability.SILENT_INSTALL.permission)) {
                                    when (val ext = AppUpdate.installExternal(appCtx, downloaded, allowDowngrade = true)) {
                                        AppUpdate.InstallResult.Silent -> true to "OK"
                                        is AppUpdate.InstallResult.Installer -> false to "已拉起系统安装器（${ext.location}），请确认安装"
                                        is AppUpdate.InstallResult.Fail -> false to ext.reason
                                    }
                                } else {
                                    first
                                }
                            } finally {
                                runCatching { downloaded.delete() }
                            }
                        }
                    } else {
                        report("$prefix：正在静默安装内置轻量覆盖层…")
                        appCtx.assets.open(spec.fallbackAssetName).use { input ->
                            installStreamSilently(appCtx, spec, input)
                        }
                    }

                    val (ok, detail) = installResult
                    if (!ok) {
                        failedList += "${spec.title}（$detail）"
                        report("$prefix：安装失败（$detail）")
                        return@forEachIndexed
                    }

                    when (spec.type) {
                        PluginType.DOCK_RRO_OVERLAY -> {
                            report("$prefix：正在启用透明底栏覆盖层…")
                            setOverlayEnabled(spec.pkg, true)
                            OemCardEnhancer.refreshDockOverlayState(appCtx)
                        }
                        PluginType.SYSTEMUI_DOCK_PLUGIN -> {
                            report("$prefix：正在清理旧版 RRO 并安全重载底栏…")
                            cleanupLegacyRro(appCtx)
                            OemCardEnhancer.refreshDockOverlayState(appCtx)
                            spec.reloadProcessPkg?.let { killAppProcessSafely(appCtx, it) }
                        }
                        PluginType.MEDIACENTER_PATCH -> {
                            report("$prefix：正在重载媒体中心服务使补丁立即生效…")
                            spec.reloadProcessPkg?.let { killAppProcessSafely(appCtx, it) }
                        }
                        PluginType.XIAOKA_AI_PATCH -> {
                            report("$prefix：正在重载小咔语音服务使补丁立即生效…")
                            spec.reloadProcessPkg?.let { killAppProcessSafely(appCtx, it) }
                        }
                    }
                    installedCount++
                    report("$prefix：安装并生效完成")
                }

                val summary = when {
                    failedList.isEmpty() && installedCount > 0 && skippedCount > 0 ->
                        "安装完成：成功安装 $installedCount 项，已最新跳过 $skippedCount 项"
                    failedList.isEmpty() && installedCount > 0 ->
                        "全部 $installedCount 项插件已从云端安装并生效"
                    failedList.isEmpty() && skippedCount > 0 ->
                        "全部 $skippedCount 项插件均已是最新版本"
                    else ->
                        "成功 $installedCount 项，失败 ${failedList.size} 项：${failedList.joinToString("；")}"
                }
                Logx.i(
                    LogTags.SYS,
                    "云端一键插件安装结束",
                    "target" to OemTargetProfile.targetId,
                    "installed" to installedCount,
                    "skipped" to skippedCount,
                    "failed" to failedList.size,
                )
                mainHandler.post { onFinished(failedList.isEmpty(), summary) }
            } catch (t: Throwable) {
                Logx.e(LogTags.SYS, "云端一键插件安装异常", t)
                mainHandler.post { onFinished(false, "安装异常：${t.message ?: "未知错误"}") }
            } finally {
                busy = false
            }
        }, "cardesk-cloud-plugin-install").start()
    }

    private fun installStreamSilently(
        appCtx: Context,
        spec: PluginSpec,
        input: InputStream,
    ): Pair<Boolean, String> {
        val action = "com.cardesk.oem.PLUGIN_INSTALL_RESULT_${seqGen.incrementAndGet()}"
        val latch = CountDownLatch(1)
        val statusCode = AtomicInteger(PackageInstaller.STATUS_FAILURE)
        val statusMsg = AtomicReference<String>("")

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent == null) return
                val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                statusCode.set(st)
                statusMsg.set(msg)
                latch.countDown()
            }
        }

        return try {
            appCtx.registerReceiver(receiver, IntentFilter(action))
            val installer = appCtx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(spec.pkg)
                runCatching {
                    javaClass.getMethod("setAllowDowngrade", Boolean::class.javaPrimitiveType).invoke(this, true)
                }
            }
            val sid = installer.createSession(params)
            installer.openSession(sid).use { session ->
                session.openWrite("${spec.id}.apk", 0, -1).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
                val pi = PendingIntent.getBroadcast(
                    appCtx,
                    sid,
                    Intent(action).setPackage(appCtx.packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(pi.intentSender)
            }

            val completed = latch.await(25L, TimeUnit.SECONDS)
            if (completed && statusCode.get() == PackageInstaller.STATUS_SUCCESS) {
                true to "OK"
            } else {
                val afterVer = installedVersionCode(appCtx, spec.pkg)
                if (afterVer >= spec.targetVersion) {
                    true to "OK(v$afterVer)"
                } else {
                    val msg = statusMsg.get().ifBlank {
                        if (!completed) "安装超时" else "status=${statusCode.get()}"
                    }
                    false to msg
                }
            }
        } catch (t: Throwable) {
            Logx.w(LogTags.SYS, "静默安装插件失败", t, "pkg" to spec.pkg)
            false to (t.message ?: t.javaClass.simpleName)
        } finally {
            runCatching { appCtx.unregisterReceiver(receiver) }
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1 shl 20 -> String.format(Locale.US, "%.2f MB", bytes / 1048576f)
        bytes >= 1 shl 10 -> String.format(Locale.US, "%.1f KB", bytes / 1024f)
        else -> "$bytes B"
    }

    private fun hasAsset(ctx: Context, assetName: String): Boolean {
        if (assetName.isBlank()) return false
        return runCatching {
            ctx.assets.open(assetName).use { true }
        }.getOrDefault(false)
    }

    private fun installedVersionCode(ctx: Context, pkg: String): Int = runCatching {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(pkg, 0).versionCode
    }.getOrDefault(0)

    private fun isUpdatedSystemApp(ctx: Context, pkg: String): Boolean = runCatching {
        val info = ctx.packageManager.getApplicationInfo(pkg, 0)
        (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
    }.getOrDefault(false)

    private fun isOverlayEnabled(pkg: String): Boolean = runCatching {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "overlay") ?: return@runCatching false
        val stub = Class.forName("android.content.om.IOverlayManager\$Stub")
        val om = stub.getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder) ?: return@runCatching false
        val infoObj = om.javaClass.getMethod("getOverlayInfo", String::class.java, Int::class.javaPrimitiveType)
            .invoke(om, pkg, 0) ?: return@runCatching false
        val enabled = runCatching {
            infoObj.javaClass.getMethod("isEnabled").invoke(infoObj) as? Boolean
        }.getOrNull()
        enabled ?: infoObj.toString().contains("STATE_ENABLED")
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

    private fun cleanupLegacyRro(appCtx: Context) {
        val legacyPkg = "com.cardesk.oemdock.glass.overlay"
        if (installedVersionCode(appCtx, legacyPkg) <= 0) return
        setOverlayEnabled(legacyPkg, false)
        runCatching { SystemOps.uninstallPackage(appCtx, legacyPkg) }
    }

    /** 通过 AMS `killApplicationProcess` 以信号安全重载目标系统进程（不触发 PluginExceptionHandler）。 */
    private fun killAppProcessSafely(appCtx: Context, pkg: String): Boolean = runCatching {
        val uid = appCtx.packageManager.getApplicationInfo(pkg, 0).uid
        val amCls = Class.forName("android.app.ActivityManager")
        val iam = amCls.getMethod("getService").invoke(null) ?: return@runCatching false
        iam.javaClass.getMethod(
            "killApplicationProcess",
            String::class.java,
            Int::class.javaPrimitiveType,
        ).invoke(iam, pkg, uid)
        Logx.i(LogTags.SYS, "已安全重载系统插件进程", "pkg" to pkg, "uid" to uid)
        true
    }.onFailure {
        Logx.w(LogTags.SYS, "安全重载系统插件进程失败（重启车机后生效）", it, "pkg" to pkg)
    }.getOrDefault(false)
}
