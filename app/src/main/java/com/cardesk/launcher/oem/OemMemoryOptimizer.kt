package com.cardesk.launcher.oem

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 领克 E03（4GB RAM · Android 10）原厂低价值常驻后台白名单一键减负控制器：
 *
 * 1. **两层精细化白名单（经实车 175 包与诊断日志交叉审计）**：
 *    - **默认推荐减负组（9 个包）**：360 车机卫士前后端（`vehiclesafe` + `autosecure`）、华为 HiCar 跨端 5 件套、
 *      无硬件空转的百度车载人脸识别（`faceos`）、以及触发 32 位运行库开销的 AI 绘本（`magicbook`）；
 *      100% 零车控、零导航、零蓝牙电话、零天气依赖。
 *    - **独立可选扩展项（1 个包）**：`com.ecarx.smartcloud`（智能家居 + 原车抽屉天气/天气 SDK 服务二合一包），
 *      默认保留不冻结，由用户按需独立开关。
 * 2. **即时生效**：开启减负时同步写入 `COMPONENT_ENABLED_STATE_DISABLED_USER`（封死开机与广播自启）
 *    并调用 `ActivityManager.forceStopPackage` 当场终止正在运行的后台进程，立即释放内存。
 * 3. **100% 无痕还原三重兜底**：设置页关闭开关、「清理缓存与增强数据」、「一键卸载并恢复原厂桌面」
 *    均会无条件遍历全部候选包恢复为 `COMPONENT_ENABLED_STATE_DEFAULT`，确保卸载后零残留。
 */
object OemMemoryOptimizer {

    const val KEY_RECOMMENDED_ENABLED = "oem_mem_slim_recommended_enabled"
    const val KEY_SMARTCLOUD_ENABLED = "oem_mem_slim_smartcloud_enabled"
    const val KEY_LAST_FREED_BYTES = "oem_mem_slim_last_freed_bytes"

    const val PKG_SMARTCLOUD = "com.ecarx.smartcloud"

    enum class Group(val id: String, val title: String, val subtitle: String) {
        SECURITY_360(
            id = "security_360",
            title = "360 车机卫士套件（2 项）",
            subtitle = "拦截开机全盘扫描 IO 抢占与后台每秒双进程 Socket 重试报错",
        ),
        HUAWEI_HICAR(
            id = "huawei_hicar",
            title = "华为 HiCar 跨端常驻组件（5 项）",
            subtitle = "iPhone CarPlay / 原生车机场景零使用，停用分布式发现与空转导航回调",
        ),
        IDLE_EXTRA(
            id = "idle_extra",
            title = "无硬件人脸识别与 32 位绘本（2 项）",
            subtitle = "停用无摄像头 DMS 空转服务与 32 位广播自启组件",
        ),
        OPTIONAL_SMARTCLOUD(
            id = "optional_smartcloud",
            title = "智能家居 · 含原车天气（可选）",
            subtitle = "含应用抽屉原车天气与车机天气服务，默认保留；关闭后桌面自动走公网天气与环温传感器",
        ),
    }

    data class TargetSpec(
        val packageName: String,
        val label: String,
        val group: Group,
        val recommendedByDefault: Boolean,
    )

    data class TargetStatus(
        val spec: TargetSpec,
        val installed: Boolean,
        val frozen: Boolean,
        val running: Boolean,
    )

    data class MemorySnapshot(
        val availBytes: Long,
        val totalBytes: Long,
        val lowMemory: Boolean,
        val lastFreedBytes: Long,
        val targets: List<TargetStatus>,
        val recommendedPrefEnabled: Boolean,
        val smartCloudPrefEnabled: Boolean,
    ) {
        val recommendedTargets: List<TargetStatus>
            get() = targets.filter { it.spec.recommendedByDefault }

        val recommendedInstalledCount: Int
            get() = recommendedTargets.count { it.installed }

        val recommendedFrozenCount: Int
            get() = recommendedTargets.count { it.installed && it.frozen }

        val recommendedRunningCount: Int
            get() = recommendedTargets.count { it.installed && it.running }

        /** 以系统真实冻结态或开关意图综合判定当前推荐减负是否处于激活态。 */
        val isRecommendedActive: Boolean
            get() = if (recommendedInstalledCount > 0) {
                recommendedFrozenCount > 0
            } else {
                recommendedPrefEnabled
            }

        val smartCloudStatus: TargetStatus?
            get() = targets.firstOrNull { it.spec.packageName == PKG_SMARTCLOUD }

        val isSmartCloudActive: Boolean
            get() = smartCloudStatus?.let { if (it.installed) it.frozen else smartCloudPrefEnabled } ?: false
    }

    /** 经实车审计锁定的白名单（严禁开放任意包名输入）。 */
    val ALL_SPECS: List<TargetSpec> = listOf(
        // 1. 360 车机卫士前后端共生组件（2 项）
        TargetSpec(
            packageName = "com.qihoo360.vehiclesafe",
            label = "360 车机卫士后台服务",
            group = Group.SECURITY_360,
            recommendedByDefault = true,
        ),
        TargetSpec(
            packageName = "ecarx.autosecure",
            label = "原车安全卫士前端与唤醒器",
            group = Group.SECURITY_360,
            recommendedByDefault = true,
        ),
        // 2. 华为 HiCar 跨端常驻套件（5 项）
        TargetSpec(
            packageName = "com.huawei.dmsdpdevice",
            label = "华为分布式设备虚拟化服务",
            group = Group.HUAWEI_HICAR,
            recommendedByDefault = true,
        ),
        TargetSpec(
            packageName = "com.huawei.nearby",
            label = "华为近场设备发现服务",
            group = Group.HUAWEI_HICAR,
            recommendedByDefault = true,
        ),
        TargetSpec(
            packageName = "com.huawei.hisight",
            label = "华为 HiCar 投屏服务",
            group = Group.HUAWEI_HICAR,
            recommendedByDefault = true,
        ),
        TargetSpec(
            packageName = "com.huawei.hiviewlite",
            label = "华为 HiView 诊断守护",
            group = Group.HUAWEI_HICAR,
            recommendedByDefault = true,
        ),
        TargetSpec(
            packageName = "com.ecarx.hmi",
            label = "亿咖通 HiCar 桥接服务",
            group = Group.HUAWEI_HICAR,
            recommendedByDefault = true,
        ),
        // 3. 无硬件人脸识别与 32 位儿童娱乐冗余（2 项）
        TargetSpec(
            packageName = "com.baidu.iov.faceos",
            label = "百度车载人脸识别（CarID）",
            group = Group.IDLE_EXTRA,
            recommendedByDefault = true,
        ),
        TargetSpec(
            packageName = "com.ecarx.magicbook",
            label = "AI 儿童绘本（32 位常驻广播）",
            group = Group.IDLE_EXTRA,
            recommendedByDefault = true,
        ),
        // 4. 独立可选扩展项（默认保留不冻结）
        TargetSpec(
            packageName = PKG_SMARTCLOUD,
            label = "智能家居（含原车天气应用与服务）",
            group = Group.OPTIONAL_SMARTCLOUD,
            recommendedByDefault = false,
        ),
    )

    val RECOMMENDED_PACKAGES: Set<String> = ALL_SPECS
        .filter { it.recommendedByDefault }
        .map { it.packageName }
        .toSet()

    /** 核心系统、车控、桌面、导航、蓝牙电话与多媒体绝对保护名单（永不允许被误纳入禁用）。 */
    private val PROTECTED_CORE_PACKAGES: Set<String> = setOf(
        "android",
        "ecarx.launcher3",
        "com.android.systemui",
        "com.ecarx.systemui.plugin",
        "com.android.car",
        "com.ecarx.car",
        "com.autonavi.amapauto",
        "ecarx.naviservice",
        "com.ecarx.btphone",
        "com.android.bluetooth",
        "com.ecarx.bluetooth.launcher",
        "com.ecarx.hvac",
        "com.ecarx.parking",
        "com.ecarx.car.avm.service",
        "com.ecarx.settings",
        "ecarx.xsf.mediacenter",
        "com.ecarx.dim_interaction",
        "android.car.cluster",
        "com.ecarx.car.audio.service",
        "com.shihab.diplay.legacy",
        "cn.anc.aonicardv.lingke",
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val busy = AtomicBoolean(false)

    fun isBusy(): Boolean = busy.get()

    /** 纯函数安全门禁：校验包名是否处于核心保护集中或不在允许冻结白名单内。 */
    internal fun isAllowedToFreeze(packageName: String): Boolean {
        val clean = packageName.trim()
        if (clean.isEmpty()) return false
        if (clean in PROTECTED_CORE_PACKAGES) return false
        if (clean.startsWith("com.android.")) return false
        return ALL_SPECS.any { it.packageName == clean }
    }

    /** 纯函数：判定 `PackageManager.getApplicationEnabledSetting` 返回值是否属于冻结态。 */
    internal fun isEnabledStateFrozen(enabledState: Int): Boolean =
        enabledState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            enabledState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED

    internal fun formatMemoryGb(bytes: Long): String {
        if (bytes <= 0L) return "--"
        return String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    }

    internal fun formatMemoryMb(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        return String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }

    /** 采集当前整车内存与白名单包实时启用/运行状态（可在后台线程调用）。 */
    fun inspect(context: Context): MemorySnapshot {
        val appCtx = context.applicationContext ?: context
        val prefs = Prefs(appCtx)
        val pm = appCtx.packageManager
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager

        val memInfo = ActivityManager.MemoryInfo()
        val memOk = runCatching {
            if (am != null) {
                am.getMemoryInfo(memInfo)
                true
            } else {
                false
            }
        }.getOrDefault(false)

        val runningPkgs = HashSet<String>()
        runCatching {
            am?.runningAppProcesses?.forEach { proc ->
                proc?.pkgList?.forEach { pkg ->
                    if (!pkg.isNullOrBlank()) runningPkgs.add(pkg)
                }
                val procName = proc?.processName.orEmpty()
                val basePkg = procName.substringBefore(':').trim()
                if (basePkg.isNotEmpty()) runningPkgs.add(basePkg)
            }
        }

        val statuses = ALL_SPECS.map { spec ->
            val installed = isPackageInstalled(pm, spec.packageName)
            val frozen = if (installed) {
                val state = runCatching { pm.getApplicationEnabledSetting(spec.packageName) }
                    .getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
                isEnabledStateFrozen(state)
            } else {
                false
            }
            val running = installed && !frozen && (spec.packageName in runningPkgs)
            TargetStatus(
                spec = spec,
                installed = installed,
                frozen = frozen,
                running = running,
            )
        }

        return MemorySnapshot(
            availBytes = if (memOk) memInfo.availMem else 0L,
            totalBytes = if (memOk) memInfo.totalMem else 0L,
            lowMemory = memOk && memInfo.lowMemory,
            lastFreedBytes = runCatching {
                prefs.stringValue(KEY_LAST_FREED_BYTES, "0").toLongOrNull() ?: 0L
            }.getOrDefault(0L),
            targets = statuses,
            recommendedPrefEnabled = prefs.flag(KEY_RECOMMENDED_ENABLED, false),
            smartCloudPrefEnabled = prefs.flag(KEY_SMARTCLOUD_ENABLED, false),
        )
    }

    /**
     * 切换「9 项推荐常驻后台一键减负」开关（当场立即冻结/强杀进程释放内存，或当场立即解冻恢复）。
     */
    fun setRecommendedSlimAsync(
        context: Context,
        enable: Boolean,
        onFinished: ((Boolean, String, MemorySnapshot) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext ?: context
        if (!busy.compareAndSet(false, true)) {
            if (onFinished != null) {
                val snap = inspect(appCtx)
                mainHandler.post { onFinished(false, "正在执行后台减负操作，请稍候…", snap) }
            }
            return
        }
        Thread({
            try {
                val prefs = Prefs(appCtx)
                prefs.setFlag(KEY_RECOMMENDED_ENABLED, enable)
                val targetPkgs = ALL_SPECS.filter { it.recommendedByDefault }.map { it.packageName }
                val (changedCount, freedBytes) = applyPackagesStateSync(appCtx, targetPkgs, freeze = enable)
                if (enable && freedBytes > 0L) {
                    runCatching { prefs.setStringValue(KEY_LAST_FREED_BYTES, freedBytes.toString()) }
                }
                val afterSnap = inspect(appCtx)
                val availLabel = formatMemoryGb(afterSnap.availBytes)
                val msg = if (enable) {
                    val freedPart = if (freedBytes >= 8L * 1024L * 1024L) {
                        "，即时释放 ${formatMemoryMb(freedBytes)}"
                    } else {
                        ""
                    }
                    "已停用 ${afterSnap.recommendedFrozenCount} 项无用常驻后台$freedPart（可用内存 $availLabel）"
                } else {
                    "已恢复 ${changedCount.coerceAtLeast(afterSnap.recommendedInstalledCount)} 项原厂后台默认状态"
                }
                Logx.i(
                    LogTags.SYS,
                    "切换推荐后台减负完成",
                    "enable" to enable,
                    "changed" to changedCount,
                    "frozen" to afterSnap.recommendedFrozenCount,
                    "freedBytes" to freedBytes,
                    "availBytes" to afterSnap.availBytes,
                )
                if (onFinished != null) {
                    mainHandler.post { onFinished(true, msg, afterSnap) }
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.SYS, "切换推荐后台减负异常", t)
                val fallbackSnap = runCatching { inspect(appCtx) }.getOrElse { emptySnapshot() }
                if (onFinished != null) {
                    mainHandler.post {
                        onFinished(false, "操作未完成：${t.message ?: t.javaClass.simpleName}", fallbackSnap)
                    }
                }
            } finally {
                busy.set(false)
            }
        }, "oem-mem-slim-toggle").start()
    }

    /**
     * 切换独立可选扩展项 `com.ecarx.smartcloud`（智能家居 + 原车天气二合一包）。
     */
    fun setSmartCloudSlimAsync(
        context: Context,
        enable: Boolean,
        onFinished: ((Boolean, String, MemorySnapshot) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext ?: context
        if (!busy.compareAndSet(false, true)) {
            if (onFinished != null) {
                val snap = inspect(appCtx)
                mainHandler.post { onFinished(false, "正在执行后台减负操作，请稍候…", snap) }
            }
            return
        }
        Thread({
            try {
                val prefs = Prefs(appCtx)
                prefs.setFlag(KEY_SMARTCLOUD_ENABLED, enable)
                val (_, freedBytes) = applyPackagesStateSync(appCtx, listOf(PKG_SMARTCLOUD), freeze = enable)
                val afterSnap = inspect(appCtx)
                val msg = if (enable) {
                    val freedPart = if (freedBytes >= 4L * 1024L * 1024L) "（释放 ${formatMemoryMb(freedBytes)}）" else ""
                    "已停用智能家居与原车天气后台$freedPart，桌面天气自动走公网与环温传感器"
                } else {
                    "已恢复智能家居与原车抽屉天气应用"
                }
                Logx.i(LogTags.SYS, "切换 smartcloud 可选减负完成", "enable" to enable, "freedBytes" to freedBytes)
                if (onFinished != null) {
                    mainHandler.post { onFinished(true, msg, afterSnap) }
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.SYS, "切换 smartcloud 可选减负异常", t)
                val fallbackSnap = runCatching { inspect(appCtx) }.getOrElse { emptySnapshot() }
                if (onFinished != null) {
                    mainHandler.post {
                        onFinished(false, "操作未完成：${t.message ?: t.javaClass.simpleName}", fallbackSnap)
                    }
                }
            } finally {
                busy.set(false)
            }
        }, "oem-smartcloud-slim-toggle").start()
    }

    /**
     * 冷启动进入桌面稳定后后台静默巡检对齐一次：
     * - 若用户未开启任何减负开关，零 IPC 立即返回；
     * - 若用户开启了减负开关，对仍在运行或被意外唤醒的目标包兜底执行静默冻结与停止。
     */
    fun syncOnBootIdle(context: Context) {
        val appCtx = context.applicationContext ?: context
        val prefs = Prefs(appCtx)
        val wantRec = prefs.flag(KEY_RECOMMENDED_ENABLED, false)
        val wantSmart = prefs.flag(KEY_SMARTCLOUD_ENABLED, false)
        if (!wantRec && !wantSmart) return
        if (!busy.compareAndSet(false, true)) return
        Thread({
            try {
                val toFreeze = ArrayList<String>(ALL_SPECS.size)
                if (wantRec) {
                    ALL_SPECS.filter { it.recommendedByDefault }.forEach { toFreeze.add(it.packageName) }
                }
                if (wantSmart) {
                    toFreeze.add(PKG_SMARTCLOUD)
                }
                val (changed, _) = applyPackagesStateSync(appCtx, toFreeze, freeze = true)
                if (changed > 0) {
                    Logx.i(LogTags.SYS, "启动空闲巡检已同步后台减负状态", "enforced" to changed)
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.SYS, "启动空闲巡检后台减负失败", t)
            } finally {
                busy.set(false)
            }
        }, "oem-mem-slim-boot-sync").start()
    }

    /**
     * 无痕还原原厂专用（同步阻塞，供 `OemMaintenance` 在清理配置与一键卸载前强制调用）：
     * **不依赖 `Prefs` 记录**，无条件遍历全部 10 个候选白名单包，只要处于禁用态一律恢复为 `DEFAULT`。
     */
    fun restoreAllToStockSync(context: Context): Int {
        val appCtx = context.applicationContext ?: context
        val pm = appCtx.packageManager
        var restored = 0
        for (spec in ALL_SPECS) {
            val pkg = spec.packageName
            if (!isPackageInstalled(pm, pkg)) continue
            val ok = runCatching {
                val cur = pm.getApplicationEnabledSetting(pkg)
                if (cur != PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                    cur != PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                ) {
                    pm.setApplicationEnabledSetting(
                        pkg,
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                        PackageManager.DONT_KILL_APP,
                    )
                    true
                } else {
                    false
                }
            }.onFailure {
                Logx.w(LogTags.SYS, "恢复原厂后台包状态失败", it, "pkg" to pkg)
            }.getOrDefault(false)
            if (ok) restored++
        }
        runCatching {
            val prefs = Prefs(appCtx)
            prefs.setFlag(KEY_RECOMMENDED_ENABLED, false)
            prefs.setFlag(KEY_SMARTCLOUD_ENABLED, false)
            prefs.setStringValue(KEY_LAST_FREED_BYTES, "0")
        }
        Logx.i(LogTags.SYS, "已全量解冻还原原厂后台组件", "restoredCount" to restored)
        return restored
    }

    private fun applyPackagesStateSync(
        appCtx: Context,
        packages: List<String>,
        freeze: Boolean,
    ): Pair<Int, Long> {
        val pm = appCtx.packageManager
        val availBefore = if (freeze) readAvailMemBytes(appCtx) else 0L
        var processed = 0

        for (pkg in packages) {
            if (!isAllowedToFreeze(pkg)) {
                Logx.w(LogTags.SYS, "拦截非白名单包减负请求", "pkg" to pkg)
                continue
            }
            if (!isPackageInstalled(pm, pkg)) continue
            if (freeze) {
                val disabledOk = runCatching {
                    val cur = pm.getApplicationEnabledSetting(pkg)
                    if (!isEnabledStateFrozen(cur)) {
                        pm.setApplicationEnabledSetting(
                            pkg,
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER,
                            0,
                        )
                    }
                    true
                }.onFailure {
                    Logx.w(LogTags.SYS, "写入 DISABLED_USER 失败", it, "pkg" to pkg)
                }.getOrDefault(false)
                // 同步调用 forceStopPackage 确保正在运行的常驻进程与定时任务当场终止并立即释放内存
                forceStopPackageCompat(appCtx, pkg)
                if (disabledOk) processed++
            } else {
                val enabledOk = runCatching {
                    pm.setApplicationEnabledSetting(
                        pkg,
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                        PackageManager.DONT_KILL_APP,
                    )
                    true
                }.onFailure {
                    Logx.w(LogTags.SYS, "恢复 DEFAULT 状态失败", it, "pkg" to pkg)
                }.getOrDefault(false)
                if (enabledOk) processed++
            }
        }

        val freedBytes = if (freeze && availBefore > 0L) {
            runCatching { Thread.sleep(260L) }
            val availAfter = readAvailMemBytes(appCtx)
            (availAfter - availBefore).coerceAtLeast(0L)
        } else {
            0L
        }
        return processed to freedBytes
    }

    /** 利用 `uid=1000` + `FORCE_STOP_PACKAGES` 权限按包名精准停止后台进程（不触碰桌面自身进程）。 */
    private fun forceStopPackageCompat(appCtx: Context, packageName: String) {
        if (!isAllowedToFreeze(packageName)) return
        if (packageName == appCtx.packageName) return
        runCatching {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val method = am.javaClass.getMethod("forceStopPackage", String::class.java)
            method.invoke(am, packageName)
        }.onFailure {
            Logx.d(LogTags.SYS, "forceStopPackage 反射调用异常（已由 PMS 接管停止）", "pkg" to packageName)
        }
    }

    private fun isPackageInstalled(pm: PackageManager, pkg: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        true
    }.recoverCatching {
        @Suppress("DEPRECATION")
        pm.getApplicationInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun readAvailMemBytes(appCtx: Context): Long = runCatching {
        val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 0L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.availMem
    }.getOrDefault(0L)

    private fun emptySnapshot(): MemorySnapshot = MemorySnapshot(
        availBytes = 0L,
        totalBytes = 0L,
        lowMemory = false,
        lastFreedBytes = 0L,
        targets = emptyList(),
        recommendedPrefEnabled = false,
        smartCloudPrefEnabled = false,
    )
}
