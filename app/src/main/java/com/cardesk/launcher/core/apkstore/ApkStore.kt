package com.cardesk.launcher.core.apkstore

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.BuildConfig
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.net.FileDownload
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.oem.OemPluginInstaller
import com.cardesk.launcher.oem.OemTargetProfile
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * 云端应用库。
 *
 * ## 它是什么
 *
 * 车机要装别的 App（导航、音乐、视频…）时，只有两条老路：
 *
 * - 带 U 盘到车上插；
 * - 在车上让电脑和车机连**同一个局域网**，用 CarDesk 的「局域网传输」推过去。
 *
 * 两条都要求**人在车旁边**。这里做的是第三条路：
 *
 * ```
 * 手机浏览器 ──上传──▶ Cloudflare Worker ──▶ R2（cardesk/apks/）
 *                                              │
 * 车机 CarDesk ──GET https://file.chuxi.bid/cardesk/apks.json ──▶ 清单
 *                    └── 下载 APK ──校验──▶ 静默安装 / 系统安装器
 * ```
 *
 * **出门前在手机上上传，到车上直接装** —— 不用带 U 盘，
 * 也不用和车机连同一个局域网（车机走 4G 就行）。
 *
 * ## 和「在线更新」的关系
 *
 * 两者共用同一套基础设施：同一个 R2 bucket、同一个公开自定义域、同一套
 * 「下载 → 校验长度和 SHA-256 → 安装」链路（下载与校验见 [AppUpdate.download]，
 * 安装见 [AppUpdate.installExternal] —— 装的是别人的包，不走自更新那道包名判断）。
 * 区别只在于**清单和语义**：
 *
 * | | 在线更新 | 云端应用库 |
 * |---|---|---|
 * | 清单 | `cardesk/latest.json` | `cardesk/apks.json` |
 * | 条目 | 一个（CarDesk 自己） | 多个（任意 APK） |
 * | 版本比较 | 要比 versionCode | 不用比（列表全给你） |
 *
 * ## 线程
 *
 * [fetchIndex] / [download] 都是**阻塞**的，必须在后台线程调用。
 */
object ApkStore {

    /** 自建云端应用源标签（优先展示在列表最前，且插件安装器优先命中）。 */
    const val SOURCE_SELF = "自建源"

    /** 上游原作者云端应用源标签。 */
    const val SOURCE_UPSTREAM = "上游源"

    /** 自建云端应用库域名（复用当前 OTA 自建域，默认 `ota.jdoer.com`）。 */
    val SELF_HOST: String = BuildConfig.OEM_UPDATE_HOST.trim().ifEmpty { "ota.jdoer.com" }

    /** 自建云端应用清单路径（`https://ota.jdoer.com/apks/apks.json`）。 */
    const val SELF_INDEX_PATH = "apks/apks.json"

    /** 自建清单完整地址。 */
    val SELF_INDEX_URL: String = "https://$SELF_HOST/$SELF_INDEX_PATH"

    /** 自建域名根。 */
    val SELF_ROOT_URL: String = "https://$SELF_HOST/"

    /** 上游原作者云端应用库的域名（自定义域，走 Cloudflare CDN）。 */
    const val HOST = "file.chuxi.bid"

    /** 上游清单的路径（R2 对象 key）。 */
    const val INDEX_PATH = "cardesk/apks.json"

    /** 上游清单的完整地址。 */
    const val INDEX_URL = "https://$HOST/$INDEX_PATH"

    /** 上游域名根（清单里写相对 key 时按它拼开）。 */
    const val ROOT_URL = "https://$HOST/"

    /** 设置页展示用的双源摘要。 */
    val SOURCES_SUMMARY: String = "自建 $SELF_HOST（优先） · 上游 $HOST"

    private data class SourceDef(
        val label: String,
        val indexUrl: String,
        val rootUrl: String,
        val treat404AsEmpty: Boolean,
    )

    private val SOURCES: List<SourceDef> = listOf(
        SourceDef(SOURCE_SELF, SELF_INDEX_URL, SELF_ROOT_URL, treat404AsEmpty = true),
        SourceDef(SOURCE_UPSTREAM, INDEX_URL, ROOT_URL, treat404AsEmpty = false),
    )

    /**
     * 判断云端应用条目是否适配领克 E03，严格过滤 820A / 753 专用包：
     * - 排除含 `820a`、`753`、`xcsystemuiplugin`、`aixiaokagui`、`mediacenter_v1f` 的条目；
     * - 对 `mediacenter` 补丁包仅放行明确标注 `e03` 的版本；
     * - 通用第三方车机 App（如高德、音乐、视频等）正常放行。
     */
    fun isCompatibleWithE03(entry: ApkEntry): Boolean {
        val hay = "${entry.file} ${entry.name} ${entry.url}".lowercase(java.util.Locale.ROOT)
        if (hay.contains("820a") || hay.contains("753")) return false
        if (hay.contains("xcsystemuiplugin") || hay.contains("aixiaokagui")) return false
        if (hay.contains("mediacenter_v1f")) return false
        if (hay.contains("mediacenter") && !hay.contains("e03")) return false
        return true
    }

    /** 拉清单的结果。 */
    sealed interface FetchResult {
        /** 拉到了。 */
        data class Ok(val index: ApkIndex) : FetchResult

        /** 没拉到。[reason] 是能直接给人看的短句。 */
        data class Failed(val reason: String) : FetchResult
    }

    /**
     * 并行拉取双源云端应用清单（阻塞）：**自建源（`ota.jdoer.com`）排在最前，上游原作者源（`file.chuxi.bid`）紧随其后**。
     *
     * 容错策略：
     * - 任一源拉取成功即返回合并结果，不因另一源临时抖动或尚未上传包而阻断整个列表；
     * - 仅当全部源均网络失败时才返回 [FetchResult.Failed]。
     */
    fun fetchIndex(context: Context, timeoutMs: Int = 10_000): FetchResult {
        val results = Array<AtomicReference<FetchResult?>>(SOURCES.size) { AtomicReference(null) }
        val latch = CountDownLatch(SOURCES.size)
        SOURCES.forEachIndexed { idx, src ->
            Thread({
                try {
                    results[idx].set(fetchSingleSource(src, timeoutMs))
                } finally {
                    latch.countDown()
                }
            }, "cardesk-apkstore-$idx").start()
        }
        runCatching { latch.await((timeoutMs + 2_000).toLong(), TimeUnit.MILLISECONDS) }

        val mergedItems = ArrayList<ApkEntry>()
        var latestUpdatedAt = ""
        var anyOk = false
        val errors = ArrayList<String>()

        SOURCES.forEachIndexed { idx, src ->
            when (val r = results[idx].get()) {
                is FetchResult.Ok -> {
                    anyOk = true
                    mergedItems.addAll(r.index.items)
                    if (r.index.updatedAt > latestUpdatedAt) {
                        latestUpdatedAt = r.index.updatedAt
                    }
                }
                is FetchResult.Failed -> errors.add("${src.label}:${r.reason}")
                null -> errors.add("${src.label}:超时")
            }
        }

        return if (anyOk) {
            Logx.i(
                LogTags.APK_STORE, "云端应用双源清单已拉取",
                "total" to mergedItems.size,
                "selfCount" to mergedItems.count { it.sourceLabel == SOURCE_SELF },
                "upstreamCount" to mergedItems.count { it.sourceLabel == SOURCE_UPSTREAM },
                "updatedAt" to latestUpdatedAt,
                "partialErrors" to errors.joinToString(";"),
            )
            FetchResult.Ok(ApkIndex(latestUpdatedAt, mergedItems))
        } else {
            FetchResult.Failed(errors.joinToString("；").ifBlank { "网络异常" })
        }
    }

    private fun fetchSingleSource(src: SourceDef, timeoutMs: Int): FetchResult {
        return try {
            val conn = URL(src.indexUrl).openConnection() as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "CarDesk")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND && src.treat404AsEmpty) {
                conn.disconnect()
                return FetchResult.Ok(ApkIndex("", emptyList()))
            }
            if (code != HttpURLConnection.HTTP_OK) {
                conn.disconnect()
                throw java.io.IOException("HTTP $code")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val index = ApkIndex.parse(text, src.rootUrl, sourceLabel = src.label)
            Logx.i(
                LogTags.APK_STORE, "云端应用单源清单已拉取",
                "source" to src.label, "count" to index.items.size, "updatedAt" to index.updatedAt,
            )
            FetchResult.Ok(index)
        } catch (t: Throwable) {
            Logx.w(LogTags.APK_STORE, "云端应用单源清单拉取失败", t, "source" to src.label, "url" to src.indexUrl)
            FetchResult.Failed(t.message ?: "网络异常")
        }
    }

    /**
     * 下载一个 APK（阻塞）。
     *
     * 走 [FileDownload]：下载完校验**长度**和 **SHA-256**（清单给了才校验），
     * 对不上就删掉半成品、判失败 —— 车机装一个残缺的 APK 比不装更糟。
     */
    fun download(
        context: Context,
        entry: ApkEntry,
        onProgress: (Int) -> Unit = {},
        onDetail: (Long, Long, Long) -> Unit = { _, _, _ -> },
    ): File? {
        // 文件名来自清单（外部数据）—— 只取最后一段，别让它带路径
        val fileName = entry.file.substringAfterLast('/').ifBlank { "app.apk" }
        val target = File(File(context.cacheDir, "apkstore"), fileName)
        val downloadUrl = if (entry.sha256.isNotBlank() && '?' !in entry.url) {
            "${entry.url}?sha=${entry.sha256.take(8)}"
        } else {
            entry.url
        }
        val result = FileDownload.download(
            url = downloadUrl,
            target = target,
            expectSize = entry.size,
            expectSha256 = entry.sha256,
            onProgress = onProgress,
            onDetail = onDetail,
        )
        return when (result) {
            is FileDownload.Result.Ok -> {
                Logx.i(
                    LogTags.APK_STORE, "云端应用下载完成",
                    "file" to fileName, "bytes" to result.bytes, "elapsedMs" to result.elapsedMs,
                )
                target
            }
            is FileDownload.Result.Failed -> {
                Logx.w(LogTags.APK_STORE, "云端应用下载失败", "reason" to result.reason, "url" to entry.url)
                null
            }
        }
    }

    /**
     * 安装下载好的 APK。
     *
     * 复用「在线更新」的**安装链路**（[AppUpdate.installExternal]）：
     * system 变体有 `INSTALL_PACKAGES` → 静默装；普通安装包没这个权限 →
     * 退到系统安装器。这条链路里「先静默、再转安装器」的细节没必要再写一份。
     *
     * ## 为什么不是 [AppUpdate.install]
     *
     * 那个入口是给**自更新**用的，里面有一道「包名必须是 CarDesk 自己」的判断。
     * 云端应用装的是导航、音乐这类**别的 App**，包名当然不是 CarDesk ——
     * 走那条路会在下载 100%、长度和 SHA-256 全对之后被拦下，
     * 弹窗报「安装包签名或包名校验失败」，看起来像下载坏了，其实是装错了门。
     * [AppUpdate.installExternal] 只去掉这道**业务**判断，
     * 「文件是否是个能解析的 APK」仍然会查。
     */
    fun install(context: Context, apk: File): AppUpdate.InstallResult =
        AppUpdate.installExternal(context, apk)

    /** 云端应用条目的真实车机安装与卸载能力状态。 */
    data class CloudAppInstallState(
        val installed: Boolean,
        val canUninstall: Boolean,
        val isSystemUpdate: Boolean,
        val packageName: String?,
    )

    private val KNOWN_RRO_PACKAGES = listOf(
        "com.cardesk.oemdock.glass.overlay.e03",
        "com.cardesk.oemdock.glass.overlay",
    )

    /** 推断云端条目对应的真实包名（优先清单字段 → 安装记录 → 已知包名规则）。 */
    fun resolvePackageName(context: Context, entry: ApkEntry): String? {
        if (entry.packageName.isNotBlank()) return entry.packageName
        val appCtx = context.applicationContext
        Prefs(appCtx).cloudPackageFor(entry.sha256, entry.file)?.takeIf { it.isNotBlank() }?.let { return it }
        val hay = "${entry.file} ${entry.name} ${entry.url}".lowercase(java.util.Locale.ROOT)
        return when {
            hay.contains("gkaiserviceui") || (hay.contains("xiaoka") && !hay.contains("mediacenter")) ->
                "com.ecarx.xiaokagui"
            hay.contains("oem-dock-glass-overlay") || hay.contains("oemdock") -> {
                val rroCandidates = (listOf(OemTargetProfile.dockRroPkg) + KNOWN_RRO_PACKAGES)
                    .filter { it.isNotBlank() }
                    .distinct()
                rroCandidates.firstOrNull { isPackageInstalled(appCtx, it) } ?: rroCandidates.firstOrNull()
            }
            hay.contains("mediacenter") -> "ecarx.xsf.mediacenter"
            hay.contains("amap") || hay.contains("高德") -> "com.autonavi.amapauto"
            hay.contains("qqmusiccar") || hay.contains("qq音乐") -> "com.tencent.qqmusiccar"
            hay.contains("kugou") || hay.contains("酷狗") -> "com.kugou.android.auto"
            hay.contains("kuwo") || hay.contains("酷我") ->
                if (isPackageInstalled(appCtx, "cn.kuwo.kwmusiccarclone")) "cn.kuwo.kwmusiccarclone" else "cn.kuwo.kwmusiccar"
            hay.contains("netease") || hay.contains("cloudmusic") || hay.contains("网易云") -> "com.netease.cloudmusic.iot"
            hay.contains("luna") || hay.contains("qishui") || hay.contains("汽水") -> "com.luna.music.car"
            hay.contains("jimu") || hay.contains("积木") -> "com.uestcit.jimu.music"
            else -> null
        }
    }

    /** 检测云端条目当前在车机上的真实安装与可卸载状态。 */
    fun inspectInstalledState(context: Context, entry: ApkEntry): CloudAppInstallState {
        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        val pkg = resolvePackageName(appCtx, entry)
        if (pkg != null) {
            val appInfo = runCatching { appCtx.packageManager.getApplicationInfo(pkg, 0) }.getOrNull()
            if (appInfo == null) {
                if (prefs.isCloudInstalled(entry.sha256, entry.file)) {
                    prefs.clearCloudInstalled(entry.sha256, entry.file)
                }
                return CloudAppInstallState(installed = false, canUninstall = false, isSystemUpdate = false, packageName = pkg)
            }
            val isSys = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSys = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            return if (isSys) {
                if (!isUpdatedSys && prefs.isCloudInstalled(entry.sha256, entry.file)) {
                    prefs.clearCloudInstalled(entry.sha256, entry.file)
                }
                CloudAppInstallState(
                    installed = isUpdatedSys,
                    canUninstall = isUpdatedSys,
                    isSystemUpdate = isUpdatedSys,
                    packageName = pkg,
                )
            } else {
                CloudAppInstallState(
                    installed = true,
                    canUninstall = true,
                    isSystemUpdate = false,
                    packageName = pkg,
                )
            }
        }
        return CloudAppInstallState(
            installed = prefs.isCloudInstalled(entry.sha256, entry.file),
            canUninstall = false,
            isSystemUpdate = false,
            packageName = null,
        )
    }

    /** 异步静默卸载云端条目（系统覆盖更新包会自动退回原厂版本并安全重载对应服务）。 */
    fun uninstallEntryAsync(
        context: Context,
        entry: ApkEntry,
        state: CloudAppInstallState,
        onFinished: (Boolean, String) -> Unit,
    ) {
        val appCtx = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        val pkg = state.packageName
        if (pkg.isNullOrBlank() || !state.canUninstall) {
            main.post { onFinished(false, "未识别到可卸载的安装包") }
            return
        }
        Thread({
            try {
                val isRro = pkg in KNOWN_RRO_PACKAGES || pkg == OemTargetProfile.dockRroPkg
                if (isRro) {
                    OemPluginInstaller.disableOverlay(pkg)
                }
                val ok = SystemOps.uninstallPackage(appCtx, pkg)
                if (!ok) {
                    main.post { onFinished(false, "卸载提交失败（请确认已授予系统卸载权限）") }
                    return@Thread
                }
                Thread.sleep(700L)
                if (isRro) {
                    OemCardEnhancer.refreshDockOverlayState(appCtx)
                } else if (pkg == "ecarx.xsf.mediacenter" || pkg == "com.ecarx.xiaokagui") {
                    OemPluginInstaller.reloadProcessSafely(appCtx, pkg)
                }
                Prefs(appCtx).clearCloudInstalled(entry.sha256, entry.file)
                val actionLabel = if (state.isSystemUpdate) "已退回原厂版本" else "已卸载"
                Logx.i(LogTags.APK_STORE, "云端应用卸载完成", "pkg" to pkg, "systemUpdate" to state.isSystemUpdate)
                main.post { onFinished(true, "${entry.name.ifBlank { pkg }}：$actionLabel") }
            } catch (t: Throwable) {
                Logx.w(LogTags.APK_STORE, "云端应用卸载异常", t, "pkg" to pkg)
                main.post { onFinished(false, "卸载异常：${t.message ?: "未知错误"}") }
            }
        }, "cardesk-cloud-uninstall").start()
    }

    private fun isPackageInstalled(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)
}
