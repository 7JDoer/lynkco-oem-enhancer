package com.cardesk.launcher.core.update

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.cardesk.launcher.BuildConfig
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.net.FileDownload
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 「检测 R2 上的最新版本清单 → 有新版就下载并安装」（换源）。
 *
 * ## 更新源：HTTPS（ota.jdoer.com）
 *
 * 统一从 HTTPS 服务拉取版本清单与签名包（强制 HTTPS + 64 位 SHA-256 完整性校验）：
 *
 * ```
 * GET https://ota.jdoer.com/oem-enhancer/e03/latest.json
 * ```
 *
 * R2 只是对象存储、没有「release」这种东西，所以清单格式是我们自己定的
 * （见 [R2Release]）。**下载走同一个域名的匿名访问**——
 * App 里不存任何密钥（仓库是公开的，密钥一旦进包就等于公开）。
 *
 * ## 检测时机：**手动触发**
 *
 * 本类**不注册任何定时器、也不在启动时自动跑**。
 * 只有用户点了「检查更新」才会联网查一次 —— 车机常年挂在后台，
 * 自动检查既费流量又会在用户没想更新的时候弹窗。
 *
 * ## 线程
 *
 * [check] / [download] 都是**阻塞**的，必须在后台线程调用（对话框里就是这么用的）。
 */
object AppUpdate {

    /** 更新源域名（由 `targets/<target>.env` 的 `OEM_UPDATE_HOST` 注入，默认 `ota.jdoer.com`）。 */
    val R2_HOST: String = BuildConfig.OEM_UPDATE_HOST.trim().ifEmpty { "ota.jdoer.com" }

    /** 唯一正式版更新清单路径（按车型 target 隔离，默认 `oem-enhancer/e03/latest.json`）。 */
    val MANIFEST_PATH: String = "${BuildConfig.OEM_UPDATE_PREFIX.trim('/').ifEmpty { "oem-enhancer" }}/latest.json"

    /** 唯一正式版更新清单完整 HTTPS 地址。 */
    val MANIFEST_URL: String = "https://$R2_HOST/$MANIFEST_PATH"

    /** 域名根（清单里写相对地址时按它拼开）。 */
    val R2_ROOT_URL: String = "https://$R2_HOST/"

    /** 公共目录下的子目录名（诊断包、下载的更新包都放这儿）。 */
    const val PUBLIC_DIR_NAME = "CarDesk"

    /** APK Manifest `<meta-data>` 中的车机目标机型键名（用于安装前防混装强校验）。 */
    const val META_OEM_TARGET = "com.cardesk.oem.target"

    /** 当前安装包编译目标机型（固定小写，默认 `e03`）。 */
    fun currentTarget(): String =
        BuildConfig.OEM_TARGET.trim().lowercase().ifEmpty { "e03" }

    // ------------------------------------------------------------------ 检查结果

    /** 检查结果。 */
    sealed interface CheckResult {
        /** 已是最新。 */
        data class UpToDate(val current: String, val latestVersion: String) : CheckResult

        /** 可以更新。 */
        data class Available(
            val release: R2Release,
            val current: String,
        ) : CheckResult

        /** 没查到（网络不通 / 清单取不到 / 返回体看不懂）。 */
        data class Failed(val reason: String) : CheckResult
    }

    /** 安装结果。 */
    sealed interface InstallResult {
        /** 已提交静默安装（PackageInstaller）。 */
        object Silent : InstallResult

        /** 静默不行，已转交系统安装器。 */
        data class Installer(val location: String) : InstallResult

        /** 没装成。 */
        data class Fail(val reason: String) : InstallResult
    }

    // ------------------------------------------------------------------ 版本

    /** 当前装着的 `versionName`（`1.0.1038-system`）。读不到写 `?`。 */
    fun currentVersionName(context: Context): String = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.packageName, 0).versionName ?: "?"
    }.getOrDefault("?")

    /** 当前装着的 `versionCode`。 */
    fun currentVersionCode(context: Context): Long = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pi = pm.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    }.getOrDefault(0L)

    /** 版本展示串：`2.2.0（4440 · E03）`。 */
    fun versionLabel(context: Context): String {
        val name = currentVersionName(context)
        val code = currentVersionCode(context)
        val targetTag = currentTarget().uppercase()
        return if (code > 0) "$name（$code · $targetTag）" else "$name（$targetTag）"
    }

    /**
     * 更新清单的机型防混装校验（纯函数）。
     *
     * - 清单缺失 `target` 或与本机编译目标（`e03`）不一致：一律拦截，防止误装。
     */
    internal fun manifestTargetRejection(remoteTarget: String, ownTarget: String): String? {
        val own = ownTarget.trim().lowercase().ifEmpty { "e03" }
        val remote = remoteTarget.trim().lowercase()
        return when {
            remote.isEmpty() ->
                "更新清单缺少机型标识（本机 ${own.uppercase()}），已拦截以防混装"
            remote != own ->
                "更新包机型不匹配（本机 ${own.uppercase()}，远端 ${remote.uppercase()}），已拦截以防混装"
            else -> null
        }
    }

    // ------------------------------------------------------------------ 查询

    /**
     * 拉取唯一正式版更新清单（阻塞）。
     *
     * @return 解析好的清单；**网络失败抛 IOException**，清单结构不对返回 null。
     */
    fun fetchRelease(
        context: Context,
        timeoutMs: Int = 10_000,
    ): R2Release? {
        val conn = URL(MANIFEST_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = timeoutMs
        conn.readTimeout = timeoutMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "CarDesk/${currentVersionName(context)}")
        conn.setRequestProperty("Accept", "application/json")
        val code = conn.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect()
            throw IOException("HTTP $code")
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        return R2Release.parse(text, R2_ROOT_URL)
    }

    /**
     * 检查单通道正式版是否有新版本（阻塞，优先比较单调递增的 `versionCode`）。
     */
    fun check(context: Context): CheckResult {
        val url = MANIFEST_URL
        val current = currentVersionName(context)
        val currentCode = currentVersionCode(context)
        return try {
            val release = fetchRelease(context)
            if (release == null) {
                Logx.w(LogTags.SETTING, "检查更新：清单读不懂", "url" to url)
                return CheckResult.Failed("更新清单读不懂（格式不对）")
            }
            val targetReject = manifestTargetRejection(release.target, currentTarget())
            if (targetReject != null) {
                Logx.w(
                    LogTags.SETTING, "检查更新拦截：机型不匹配",
                    "url" to url,
                    "ownTarget" to currentTarget(), "remoteTarget" to release.target.ifEmpty { "<missing>" },
                )
                return CheckResult.Failed(targetReject)
            }
            if (isNewer(release, current, currentCode)) {
                Logx.i(
                    LogTags.SETTING,
                    "检查更新：有新版本",
                    "current" to current, "latest" to release.version,
                    "latestCode" to release.versionCode,
                    "apk" to (release.apk?.name ?: ""),
                )
                CheckResult.Available(release, current)
            } else {
                Logx.i(
                    LogTags.SETTING, "检查更新：已是最新",
                    "current" to current, "latest" to release.version,
                    "latestCode" to release.versionCode,
                )
                CheckResult.UpToDate(current, release.version)
            }
        } catch (t: Throwable) {
            Logx.w(LogTags.SETTING, "检查更新失败", t, "url" to url)
            CheckResult.Failed(t.message ?: "网络异常")
        }
    }

    /**
     * 远端是否比本地新。
     *
     * 优先比 `versionCode`：它是单调递增的整数，不会踩「1.0.9 比 1.0.10 新」
     * 这种字符串比较的坑。清单里没给 `versionCode`（或本地读不到）时，
     * 退回比版本号字符串，兼容手写的旧清单。
     */
    private fun isNewer(remote: R2Release, localName: String, localCode: Long): Boolean {
        if (remote.versionCode > 0 && localCode > 0) return remote.versionCode > localCode
        return ReleaseVersion.isNewer(remote.version, localName)
    }

    // ------------------------------------------------------------------ 下载

    /**
     * 下载 APK（阻塞）。
     *
     * 下载完做两道校验：长度（清单给了大小才查）和 SHA-256（清单给了摘要才查）。
     * 任一对不上就删掉半成品、当作下载失败 —— 车机装一个残缺的 APK 比不更新更糟。
     *
     * 真正的下载 + 校验抽到了 [FileDownload]，
     * 「云端应用库」用的是同一套逻辑（公网下载被截断不会报错，只看 HTTP 200 不够）。
     *
     * @param onProgress 0..100 的进度（主线程回调）。
     * @return 下载好的文件；失败返回 null。
     */
    fun download(context: Context, release: R2Release, onProgress: (Int) -> Unit): File? {
        val targetReject = manifestTargetRejection(release.target, currentTarget())
        if (targetReject != null) {
            Logx.w(
                LogTags.SETTING, "更新下载拦截：机型不匹配",
                "ownTarget" to currentTarget(), "remoteTarget" to release.target.ifEmpty { "<missing>" },
                "version" to release.version,
            )
            return null
        }
        val apk = release.apk
        if (apk == null || apk.url.isBlank()) {
            Logx.w(LogTags.SETTING, "更新下载失败：清单里没有安装包", "version" to release.version)
            return null
        }
        val rawUrl = apk.url.trim()
        if (!rawUrl.startsWith("https://")) {
            Logx.w(LogTags.SETTING, "更新下载失败：仅允许 HTTPS 地址", "url" to rawUrl)
            return null
        }
        val sha = apk.sha256.trim().lowercase(java.util.Locale.ROOT)
        if (!isValidSha256Hex(sha)) {
            Logx.w(LogTags.SETTING, "更新下载失败：清单缺少有效的 64 位十六进制 SHA-256 摘要", "version" to release.version)
            return null
        }
        purgeStaleUpdateCache(context)
        val file = File(context.cacheDir, "cardesk-update-${release.version}.apk")
        val result = FileDownload.download(
            url = rawUrl,
            target = file,
            expectSize = apk.size,
            expectSha256 = sha,
            onProgress = onProgress,
        )
        return when (result) {
            is FileDownload.Result.Ok -> {
                Logx.i(
                    LogTags.SETTING, "更新下载完成",
                    "file" to file.name, "bytes" to result.bytes,
                    "elapsedMs" to result.elapsedMs,
                )
                file
            }
            is FileDownload.Result.Failed -> {
                Logx.w(LogTags.SETTING, "更新下载失败", "reason" to result.reason, "url" to apk.url)
                null
            }
        }
    }

    // ------------------------------------------------------------------ 安装

    internal fun isValidSha256Hex(raw: String): Boolean {
        val s = raw.trim()
        return s.length == 64 && s.all { ch ->
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F'
        }
    }

    /**
     * 安装**本项目的更新包**（强制校验包名必须与本机一致，仅允许自更新）。
     *
     * 先走**静默安装**（system 变体有 `INSTALL_PACKAGES`，装完直接生效）；
     * 静默不行就退到**系统安装器**。
     *
     * @param allowDowngrade 允许装版本号更小的包。只在**跨更新通道切换**时为 true：
     *   两条通道各自递增版本号，切到另一条时目标包的 versionCode 可能更小，
     *   系统默认会以 `INSTALL_FAILED_VERSION_DOWNGRADE` 拒装。
     */
    fun install(context: Context, apk: File, allowDowngrade: Boolean = false): InstallResult =
        install(context, apk, allowDowngrade, requireOwnPackage = true)

    private fun install(
        context: Context,
        apk: File,
        allowDowngrade: Boolean,
        requireOwnPackage: Boolean,
    ): InstallResult {
        val (archivePkg, archiveTarget) = readArchiveIdentity(context, apk)
        val ownTarget = currentTarget()
        val rejection = archiveRejection(
            archivePkg = archivePkg,
            ownPkg = context.packageName,
            archiveTarget = archiveTarget,
            ownTarget = ownTarget,
            requireOwnPackage = requireOwnPackage,
        )
        if (rejection != null) {
            Logx.w(
                LogTags.SETTING,
                if (requireOwnPackage) "更新安装拦截" else "安装拦截",
                "reason" to rejection,
                "ownPackage" to requireOwnPackage,
                "expectedPkg" to context.packageName,
                "actualPkg" to (archivePkg ?: "<invalid>"),
                "expectedTarget" to ownTarget,
                "actualTarget" to (archiveTarget ?: "<missing>"),
                "path" to apk.absolutePath,
            )
            return InstallResult.Fail(rejection)
        }
        if (requireOwnPackage) {
            runCatching { com.cardesk.launcher.oem.OemCardEnhancer.prepareForSelfUpdate() }
        }
        if (SystemOps.installApk(context, apk, allowDowngrade)) return InstallResult.Silent
        // —— 回退：把 APK 放进公共目录，再叫系统安装器 ——
        val published = publishToPublic(context, apk)
        return when (published) {
            null -> InstallResult.Fail("静默安装失败，且无法写入公共目录")
            else -> {
                val opened = openInstaller(context, published)
                if (opened) {
                    InstallResult.Installer(published.location)
                } else {
                    InstallResult.Fail("已下载到 ${published.location}，但拉不起系统安装器，请手动安装")
                }
            }
        }
    }

    /**
     * 装之前先看包名：返回 `null` = 放行，否则返回**给人看的失败原因**。
     *
     * 两条规则分开写，因为它们防的不是同一件事：
     *
     * - **解不出包名**（残包 / 下成了网页 / 根本不是一个 APK）—— 谁装都一样，
     *   拿去试装只会得到系统一句含糊的失败，不如在这里说清楚；
     * - **包名不是本机包名** —— 只对「自更新」成立：更新清单是外部数据，
     *   被它带偏去覆盖别的应用就麻烦大了。云端应用库装的是别人家的包，
     *   这一条必须**关掉**，否则每个云端应用都会被判「校验失败」。
     *
     * 抽成纯函数是为了单测能直接覆盖这两种情形（不需要真 APK、不需要 PackageManager）。
     */
    internal fun archiveRejection(
        archivePkg: String?,
        ownPkg: String,
        archiveTarget: String?,
        ownTarget: String,
        requireOwnPackage: Boolean,
    ): String? {
        val expected = ownTarget.trim().lowercase().ifEmpty { "e03" }
        val actual = archiveTarget?.trim()?.lowercase().orEmpty()
        return when {
            archivePkg.isNullOrBlank() -> "安装包无法解析（文件不完整或不是 APK）"
            requireOwnPackage && archivePkg != ownPkg -> "安装包签名或包名校验失败"
            requireOwnPackage && actual.isEmpty() ->
                "安装包缺少机型标识（本机 ${expected.uppercase()}），已拦截以防混装"
            requireOwnPackage && actual != expected ->
                "安装包机型不匹配（本机 ${expected.uppercase()}，安装包 ${actual.uppercase()}），已拦截以防混装"
            else -> null
        }
    }

    /**
     * 从 APK 归档读取包名与 `com.cardesk.oem.target` 机型标识。
     *
     * 仅做清单元数据解析，不执行 APK 内代码；由于 820A 与 E03 共用包名 `ecarx.launcher3`
     * 和同一平台签名，必须额外核验 `META_OEM_TARGET` 才能彻底杜绝跨车型混装。
     */
    @Suppress("DEPRECATION")
    private fun readArchiveIdentity(context: Context, apk: File): Pair<String?, String?> = runCatching {
        val pi = context.packageManager.getPackageArchiveInfo(
            apk.absolutePath,
            android.content.pm.PackageManager.GET_META_DATA,
        ) ?: return@runCatching null to null
        val target = pi.applicationInfo?.metaData?.getString(META_OEM_TARGET)?.trim()?.lowercase()
        pi.packageName to target
    }.getOrDefault(null to null)

    /** 已发布到公共目录的文件。 */
    private data class Published(val uri: android.net.Uri?, val location: String)

    /**
     * 把 APK 放进 `Download/CarDesk/`。
     *
     * - Android 10+：走 `MediaStore.Downloads`，拿得到 `content://` Uri；
     * - Android 9 及以下：直接写文件（需要 `WRITE_EXTERNAL_STORAGE`）。
     */
    private fun publishToPublic(context: Context, apk: File): Published? {
        val name = apk.name
        return if (Build.VERSION.SDK_INT >= 29) {
            try {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_DIR_NAME")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                resolver.openOutputStream(uri)?.use { out -> apk.inputStream().use { it.copyTo(out) } }
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                Published(uri, "Download/$PUBLIC_DIR_NAME/$name")
            } catch (t: Throwable) {
                Logx.w(LogTags.SETTING, "更新包写入公共目录失败", t)
                null
            }
        } else {
            try {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    PUBLIC_DIR_NAME,
                )
                if (!dir.exists() && !dir.mkdirs()) return null
                val out = File(dir, name)
                apk.inputStream().use { input -> out.outputStream().use { output -> input.copyTo(output) } }
                Published(null, out.absolutePath)
            } catch (t: Throwable) {
                Logx.w(LogTags.SETTING, "更新包写入公共目录失败", t)
                null
            }
        }
    }

    /** 叫起系统安装器。 */
    private fun openInstaller(context: Context, published: Published): Boolean {
        val uri = published.uri ?: ApkFileProvider.uriFor(context, File(published.location))
        return runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            context.startActivity(intent)
            true
        }.getOrElse {
            Logx.w(LogTags.SETTING, "拉起系统安装器失败", it, "location" to published.location)
            false
        }
    }

    /** 清理 `cacheDir` 内已下载/已安装完毕的历史 OTA 临时包（`cardesk-update*.apk` 及 `.part`），防止长期升级堆积占用缓存分区。 */
    fun purgeStaleUpdateCache(context: Context) {
        runCatching {
            val dir = context.cacheDir ?: return
            var freed = 0L
            dir.listFiles()?.forEach { f ->
                val name = f.name
                if (name.startsWith("cardesk-update") && (name.endsWith(".apk") || name.endsWith(".part"))) {
                    val len = f.length()
                    if (f.delete()) freed += len
                }
            }
            if (freed > 0L) {
                Logx.i(LogTags.SETTING, "已清理历史 OTA 更新缓存包", "freedBytes" to freed)
            }
        }
    }

    // ------------------------------------------------------------------ 杂项
}
