package com.cardesk.launcher.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.AdbBridge
import com.cardesk.launcher.core.AdbDebug
import com.cardesk.launcher.core.AdbDiagnostics
import com.cardesk.launcher.core.AdbOutcome
import com.cardesk.launcher.core.HotspotController
import com.cardesk.launcher.core.Platforms
import com.cardesk.launcher.core.SystemOps
import com.cardesk.launcher.core.log.Diagnostics
import com.cardesk.launcher.core.log.LogLevel
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.LogTools
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.NotificationAccess
import com.cardesk.launcher.oem.OemDockFastBootController
import com.cardesk.launcher.oem.OemMaintenance
import com.cardesk.launcher.oem.OemMemoryOptimizer
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.vehicle.EcarxSignals
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleSignalSampler
import com.cardesk.launcher.vehicle.VinReader
import java.util.Locale

/**
 * 维护、排障与关于模块（`维护与关于` + `信号自检`）：
 * - [pageMaintenance]：缓存/配置清理 + 一键零残留恢复原厂桌面；
 * - [pageRestart]：1 秒桌面重载 vs 车机系统完整重启；
 * - [pageHotspot]：车载热点自启与手动开关；
 * - [pageAdb]：有线 / 5555 无线 ADB 调试与安全恢复出口；
 * - [pageLogs]：日志级别、云端诊断包上传、本地导出与最近日志结构化预览；
 * - [pageAbout]：版本、适配平台、VIN 与许可声明；
 * - [pageDiagnostics]：实时车辆信号与底层通道核验（由首屏《监测与快捷》直达）。
 */
internal fun SettingsOverlay.pageMaintAbout() {
    val tab = (activeSubTabs["maint_about"] ?: 0).coerceIn(0, 6)
    subTabBar(
        "maint_about",
        listOf("系统减负", "清理与还原", "重启车机", "自动热点", "ADB 调试", "诊断日志", "关于本机"),
        tab,
    )
    when (tab) {
        0 -> pageSystemOptimization()
        1 -> pageMaintenance()
        2 -> pageRestart()
        3 -> pageHotspot()
        4 -> pageAdb()
        5 -> pageLogs()
        else -> pageAbout()
    }
}

internal fun SettingsOverlay.pageSystemOptimization() {
    var alive = true
    pageTeardown = { alive = false }

    val initialSnap = OemMemoryOptimizer.inspect(context)
    val initialDockStatus = OemDockFastBootController.inspectStatus(context)

    lateinit var availMemReadout: TextView
    lateinit var slimStateReadout: TextView
    lateinit var dockStateReadout: TextView
    lateinit var recToggle: BoardSwitch
    lateinit var dockFastToggle: BoardSwitch
    lateinit var smartCloudToggle: BoardSwitch
    lateinit var dockProgressNote: TextView

    val groupPills = LinkedHashMap<OemMemoryOptimizer.Group, TextView>()

    fun renderMemoryAndGroups(snap: OemMemoryOptimizer.MemorySnapshot) {
        if (!alive) return
        val availText = if (snap.totalBytes > 0L) {
            val freePct = ((snap.availBytes * 100L) / snap.totalBytes).coerceIn(0L, 100L)
            "${OemMemoryOptimizer.formatMemoryGb(snap.availBytes)} / ${OemMemoryOptimizer.formatMemoryGb(snap.totalBytes)}（空闲 $freePct%）"
        } else {
            OemMemoryOptimizer.formatMemoryGb(snap.availBytes)
        }
        availMemReadout.text = availText
        availMemReadout.setTextColor(if (snap.lowMemory) glassPal.warm else glassPal.accent)

        val frozenCount = snap.recommendedFrozenCount
        val installedCount = snap.recommendedInstalledCount
        val slimSummary = when {
            installedCount == 0 -> if (snap.recommendedPrefEnabled) "已开启（待匹配系统组件）" else "原厂默认运行"
            frozenCount > 0 -> buildString {
                append("已停用 $frozenCount/$installedCount 项常驻冗余")
                if (snap.lastFreedBytes >= 8L * 1024L * 1024L) {
                    append(" · 释放 ${OemMemoryOptimizer.formatMemoryMb(snap.lastFreedBytes)}")
                }
            }
            else -> "未开启（原厂常驻运行中）"
        }
        slimStateReadout.text = slimSummary
        slimStateReadout.setTextColor(if (frozenCount > 0) glassPal.accent else glassPal.textMain)

        recToggle.checked = snap.isRecommendedActive
        smartCloudToggle.checked = snap.isSmartCloudActive

        for ((group, pill) in groupPills) {
            val items = snap.targets.filter { it.spec.group == group && it.installed }
            val frozenInGroup = items.count { it.frozen }
            val runningInGroup = items.count { it.running }
            val (tagLabel, tagCol) = when {
                items.isEmpty() -> "未预装" to glassPal.textMuted
                frozenInGroup == items.size -> "已停用 $frozenInGroup/${items.size}" to glassPal.accent
                frozenInGroup > 0 -> "部分停用 $frozenInGroup/${items.size}" to glassPal.warm
                runningInGroup > 0 -> "后台运行中 ($runningInGroup)" to glassPal.warm
                else -> "默认启用" to glassPal.textSub
            }
            pill.text = tagLabel
            pill.setTextColor(tagCol)
            pill.background = Ui.round(
                pal.withAlpha(tagCol, SettingsOverlay.PILL_TAG_FILL_ALPHA),
                10f,
                1f,
                pal.withAlpha(tagCol, SettingsOverlay.PILL_TAG_STROKE_ALPHA),
            )
        }
    }

    fun renderDockFastBoot(status: OemDockFastBootController.Status) {
        if (!alive) return
        dockFastToggle.checked = status.active
        dockStateReadout.text = if (status.active) "已开启 · 冷启动同步秒出" else "原厂默认（冷启动约晚 4 秒）"
        dockStateReadout.setTextColor(if (status.active) glassPal.accent else glassPal.textMain)
    }

    fun refreshAllAsync() {
        val appCtx = context.applicationContext
        Thread({
            val snap = OemMemoryOptimizer.inspect(appCtx)
            val dockSt = OemDockFastBootController.inspectStatus(appCtx)
            post {
                if (!alive) return@post
                renderMemoryAndGroups(snap)
                renderDockFastBoot(dockSt)
            }
        }, "oem-sys-opt-refresh").start()
    }

    twoColumns(650) { left, right ->
        inColumn(left) {
            section("整车 4GB 内存与底栏启动状态")
            availMemReadout = kvRow("当前可用内存", "读取中…", ok = true)
            slimStateReadout = kvRow("后台减负状态", "读取中…", ok = initialSnap.isRecommendedActive)
            dockStateReadout = kvRow("空调底栏启动", "读取中…", ok = initialDockStatus.active)

            actionButton("刷新实时内存状态", primary = false, full = true) {
                refreshAllAsync()
                Toast.makeText(context, "已刷新整车内存与组件状态", Toast.LENGTH_SHORT).show()
            }

            section("一键减负与开机提速开关")
            recToggle = BoardSwitch(context).apply {
                tint = pal.accent
                checked = initialSnap.isRecommendedActive
            }
            fun triggerRecommendedToggle() {
                if (OemMemoryOptimizer.isBusy()) {
                    Toast.makeText(context, "正在执行后台减负操作，请稍候…", Toast.LENGTH_SHORT).show()
                    return
                }
                val targetEnable = !recToggle.checked
                recToggle.checked = targetEnable
                Motion.bump(recToggle)
                logSetting(OemMemoryOptimizer.KEY_RECOMMENDED_ENABLED, "无用常驻后台一键减负", !targetEnable, targetEnable)
                OemMemoryOptimizer.setRecommendedSlimAsync(context, targetEnable) { ok, msg, snap ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    if (alive) {
                        if (!ok) recToggle.checked = !targetEnable
                        renderMemoryAndGroups(snap)
                    }
                }
            }
            recToggle.setOnClickListener { triggerRecommendedToggle() }
            row(
                control = recToggle,
                label = "无用常驻后台一键减负",
                subtitle = "开启即刻停用并终止 9 项无用常驻进程，当场释放内存；恢复原厂桌面时自动全量恢复",
                onRowClick = { triggerRecommendedToggle() },
            )

            dockFastToggle = BoardSwitch(context).apply {
                tint = pal.accent
                checked = initialDockStatus.active
            }
            dockProgressNote = Ui.text(context, "", 18.5f, glassPal.accent).apply {
                setLineSpacing(5f, 1f)
                visibility = View.GONE
            }
            fun triggerDockFastBootToggle() {
                if (OemDockFastBootController.isBusy()) {
                    Toast.makeText(context, "正在切换底栏开机加速状态，请稍候…", Toast.LENGTH_SHORT).show()
                    return
                }
                val targetEnable = !dockFastToggle.checked
                dockFastToggle.checked = targetEnable
                Motion.bump(dockFastToggle)
                logSetting("oem_dock_fastboot", "底栏开机秒出加速", !targetEnable, targetEnable)
                dockProgressNote.visibility = View.VISIBLE
                dockProgressNote.setTextColor(glassPal.textSub)
                dockProgressNote.text = if (targetEnable) "正在启用底栏开机秒出加速…" else "正在恢复原厂默认底栏启动逻辑…"
                OemDockFastBootController.setEnabledAsync(
                    context = context,
                    enable = targetEnable,
                    onProgress = { progressMsg ->
                        if (alive) {
                            dockProgressNote.visibility = View.VISIBLE
                            dockProgressNote.setTextColor(glassPal.textSub)
                            dockProgressNote.text = progressMsg
                        }
                    },
                    onFinished = { ok, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        if (alive) {
                            val latest = OemDockFastBootController.inspectStatus(context)
                            renderDockFastBoot(latest)
                            dockProgressNote.visibility = View.VISIBLE
                            dockProgressNote.setTextColor(if (ok) glassPal.accent else glassPal.danger)
                            dockProgressNote.text = msg
                        }
                    },
                )
            }
            dockFastToggle.setOnClickListener { triggerDockFastBootToggle() }
            row(
                control = dockFastToggle,
                label = "底栏开机秒出加速",
                subtitle = "消除开机时底部空调栏遍历全车应用导致的 4 秒延迟，与桌面同步秒出；关闭即刻回退原厂",
                onRowClick = { triggerDockFastBootToggle() },
            )
            hostCol.addView(dockProgressNote, LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = 2
                bottomMargin = 8
            })
        }

        inColumn(right) {
            section("默认减负范围（随左侧总开关同步控制）")
            val recommendedGroups = listOf(
                OemMemoryOptimizer.Group.SECURITY_360,
                OemMemoryOptimizer.Group.HUAWEI_HICAR,
                OemMemoryOptimizer.Group.IDLE_EXTRA,
            )
            for (group in recommendedGroups) {
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                    setPadding(20, 15, 20, 15)
                }
                val topRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                topRow.addView(
                    Ui.text(context, group.title, 21.5f, glassPal.textMain, bold = true),
                    LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 12 },
                )
                val pill = pillTag("检测中", glassPal.textMuted)
                groupPills[group] = pill
                topRow.addView(pill, LinearLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H))
                card.addView(topRow, LinearLayout.LayoutParams(-1, -2))

                card.addView(
                    Ui.text(context, group.subtitle, 17.5f, glassPal.textSub).apply {
                        setLineSpacing(4f, 1f)
                    },
                    LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 },
                )
                val namesLine = OemMemoryOptimizer.ALL_SPECS
                    .filter { it.group == group }
                    .joinToString(" · ") { it.label }
                card.addView(
                    Ui.text(context, namesLine, 16.5f, glassPal.textMuted).apply {
                        setLineSpacing(4f, 1f)
                    },
                    LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 },
                )
                hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })
            }

            section("独立可选减负项（默认保留不冻结）")
            smartCloudToggle = BoardSwitch(context).apply {
                tint = pal.accent
                checked = initialSnap.isSmartCloudActive
            }
            fun triggerSmartCloudToggle() {
                if (OemMemoryOptimizer.isBusy()) {
                    Toast.makeText(context, "正在执行后台减负操作，请稍候…", Toast.LENGTH_SHORT).show()
                    return
                }
                val targetEnable = !smartCloudToggle.checked
                smartCloudToggle.checked = targetEnable
                Motion.bump(smartCloudToggle)
                logSetting(OemMemoryOptimizer.KEY_SMARTCLOUD_ENABLED, "停用智能家居（含原车天气）", !targetEnable, targetEnable)
                OemMemoryOptimizer.setSmartCloudSlimAsync(context, targetEnable) { ok, msg, snap ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (alive) {
                        if (!ok) smartCloudToggle.checked = !targetEnable
                        renderMemoryAndGroups(snap)
                    }
                }
            }
            smartCloudToggle.setOnClickListener { triggerSmartCloudToggle() }
            row(
                control = smartCloudToggle,
                label = "停用智能家居（含原车天气）",
                subtitle = "含应用抽屉原车天气与车机天气服务，默认保留；开启停用后桌面自动走公网天气与实车环温传感器",
                onRowClick = { triggerSmartCloudToggle() },
            )
            note("全部减负开关均为 100% 系统级无损可逆控制，不修改 /system 分区；执行「恢复原厂桌面」时自动全量恢复。")
        }
    }

    renderMemoryAndGroups(initialSnap)
    renderDockFastBoot(initialDockStatus)
}

internal fun SettingsOverlay.pageMaintenance() {
    var alive = true
    pageTeardown = { alive = false }
    fun fmtSize(bytes: Long): String = when {
        bytes >= 1 shl 20 -> String.format("%.2f MB", bytes / 1048576f)
        bytes >= 1 shl 10 -> String.format("%.1f KB", bytes / 1024f)
        else -> "$bytes B"
    }

    section("缓存与数据清理")
    val cacheRow = kvRow("增强桌面缓存", "计算中…", false)
    val dataRow = kvRow("增强配置与私有数据", "计算中…", false)
    note("仅清理增强桌面自身的缓存、日志、自定义壁纸缓存与增强配置，不会删除原车桌面卡片布局数据库。")

    fun refreshStorage() {
        val appCtx = context.applicationContext
        Thread({
            val stats = OemMaintenance.inspectStorage(appCtx)
            post {
                if (!alive) return@post
                cacheRow.text = fmtSize(stats.cacheBytes)
                dataRow.text = fmtSize(stats.dataBytes)
            }
        }, "cardesk-storage-inspect").start()
    }

    actionButton("仅清理缓存", primary = false, full = true) {
        val appCtx = context.applicationContext
        Thread({
            val freed = OemMaintenance.clearCache(appCtx)
            post {
                Toast.makeText(context, "缓存已清理，释放 ${fmtSize(freed)}", Toast.LENGTH_LONG).show()
                if (alive) refreshStorage()
            }
        }, "cardesk-clear-cache").start()
    }

    actionButton("清理缓存与增强数据", primary = false, full = true) {
        showConfirmDialog(
            title = "清理缓存与增强数据",
            message = "将清空增强桌面的全部缓存、日志、自定义壁纸缓存及增强设置项（恢复默认配置），原车桌面卡片布局不受影响。是否继续？",
            confirmLabel = "确认清理",
            danger = true,
        ) {
            val appCtx = context.applicationContext
            Thread({
                val freed = OemMaintenance.clearEnhancerData(appCtx)
                OemThemeConfig.reload(appCtx)
                post {
                    Toast.makeText(
                        context,
                        "已清理缓存与增强数据（释放 ${fmtSize(freed)}），部分设置重启桌面后生效",
                        Toast.LENGTH_LONG,
                    ).show()
                    onThemeOrStyleChanged?.invoke()
                    if (alive) refreshStorage()
                }
            }, "cardesk-clear-data").start()
        }
    }

    refreshStorage()

    section("一键卸载（恢复原厂桌面）")
    val uninstallStatus = Ui.text(context, "", 20f, glassPal.textSub).apply {
        setLineSpacing(6f, 1f)
        visibility = View.GONE
    }
    hostCol.addView(uninstallStatus, LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = 2
        bottomMargin = 10
    })
    note("将同步复原座舱底栏、后台减负组件、方控/按键/哈曼声学与系统栏状态，无损还原原厂桌面数据库并退回原厂默认桌面，保证卸载后与安装前系统一模一样。")

    val uninstallBtn = actionButton("一键卸载并恢复原厂桌面", primary = false, danger = true, full = true) {}

    uninstallBtn.setOnClickListener {
        showConfirmDialog(
            title = "确认一键纯净卸载并恢复原厂系统？",
            message = "将复原座舱底栏、后台减负组件、方控/按键/哈曼声学及系统状态，无损还原原厂桌面数据库，并退回原厂默认桌面（与安装前系统一模一样）。确定继续吗？",
            confirmLabel = "确认纯净卸载",
            danger = true,
        ) {
            if (!alive) return@showConfirmDialog
            uninstallBtn.isEnabled = false
            uninstallBtn.alpha = 0.6f
            uninstallStatus.visibility = View.VISIBLE
            uninstallStatus.text = "正在准备卸载…"
            OemMaintenance.uninstallAllAndRestoreOem(
                context = context,
                onProgress = { msg -> if (alive) uninstallStatus.text = msg },
                onFinished = { ok, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (alive) {
                        uninstallStatus.text = msg
                        if (!ok) {
                            uninstallBtn.isEnabled = true
                            uninstallBtn.alpha = 1f
                        }
                    }
                },
            )
        }
    }
}

internal fun SettingsOverlay.pageRestart() {
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.TOP
    }
    fun buildCard(
        title: String,
        desc: String,
        btnLabel: String,
        primary: Boolean,
        danger: Boolean,
        onClick: () -> Unit,
    ): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, stylePanelRadius())
            setPadding(28, 28, 28, 28)
        }
        card.addView(Ui.text(context, title, 28f, glassPal.textMain, bold = true), LinearLayout.LayoutParams(-1, -2))
        val noteTv = Ui.text(context, desc, 20f, glassPal.textSub).apply {
            setLineSpacing(8f, 1f)
            tag = SettingsOverlay.NOTE_MARK
        }
        card.addView(noteTv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 14; it.bottomMargin = 28 })
        val btn = makeButton(btnLabel, primary = primary, danger = danger, full = false).apply {
            setOnClickListener { onClick() }
        }
        card.addView(btn, LinearLayout.LayoutParams(-1, 64))
        return card
    }

    val launcherCard = buildCard(
        title = "重启增强桌面",
        desc = "仅重载桌面界面、卡片与设置进程，约 1～2 秒自动恢复，不会中断音乐或导航后台运行。",
        btnLabel = "立即重启桌面",
        primary = true,
        danger = false,
    ) {
        showConfirmDialog(
            title = "确认重启增强桌面？",
            message = "将立即重载增强桌面进程（约 1～2 秒恢复），不影响音乐和导航继续运行。",
            confirmLabel = "立即重启",
            danger = false,
        ) {
            OemMaintenance.restartLauncher(context)
        }
    }

    val systemCard = buildCard(
        title = "重启车机系统",
        desc = "将关闭车机全部应用并重新启动 Android 系统，约需 40 秒。请确认车辆处于驻车状态。",
        btnLabel = "立即重启车机",
        primary = false,
        danger = true,
    ) {
        Logx.event(LogTags.SETTING, "打开重启车机确认框")
        onShowRestart?.invoke()
    }

    row.addView(launcherCard, LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(systemCard, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = 20 })
    hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 })
}

internal fun SettingsOverlay.pageHotspot() {
    var alive = true
    var busy = false
    pageTeardown = { alive = false }
    val statusBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun renderStatus() {
        if (!alive) return
        statusBox.removeAllViews()
        inColumn(statusBox) {
            val apState = HotspotController.getApState(context)
            val active = HotspotController.isActiveState(apState)
            val ssid = HotspotController.readSsid(context)
            val stateText = buildString {
                append(HotspotController.stateLabel(apState))
                if (!ssid.isNullOrEmpty()) append(" · ").append(ssid)
            }
            kvRow("当前热点状态", stateText, ok = active)
            val lastResult = prefs.stringValue(HotspotController.KEY_AUTO_LAST_RESULT, "")
            kvRow(
                "最近自动执行",
                if (lastResult.isEmpty()) "尚未执行" else lastResult,
                ok = lastResult.contains("已开启"),
            )
        }
    }

    section("热点自启")
    switchRow("自动热点", HotspotController.isHotspotAutoEnabled(prefs)) {
        val from = HotspotController.isHotspotAutoEnabled(prefs)
        HotspotController.setHotspotAutoEnabled(prefs, it)
        logSetting(HotspotController.KEY_HOTSPOT_AUTO, "自动热点", from, it)
    }
    section("当前状态")
    hostCol.addView(statusBox, LinearLayout.LayoutParams(-1, -2))
    renderStatus()
    section("手动控制")
    fun triggerHotspot(enable: Boolean) {
        if (busy) return
        busy = true
        HotspotController.setEnabledAsync(context, enable, "设置页手动操作") { res ->
            busy = false
            Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
            if (alive) renderStatus()
        }
    }
    actionPair(
        left = "开启热点",
        right = "关闭热点",
        leftPrimary = true,
        onLeft = { triggerHotspot(true) },
        onRight = { triggerHotspot(false) },
    )
}

internal fun SettingsOverlay.pageAdb() {
    val runtime = AdbBridge.AdbRuntime
    val controller = runtime.controller(context)
    var state = runtime.state(context)
    var support = runtime.support(context)

    val bindings = ArrayList<Pair<TextView, () -> Pair<String, Boolean>>>()

    fun live(label: String, provider: () -> Pair<String, Boolean>) {
        val (value, ok) = provider()
        bindings += kvRow(label, value, ok) to provider
    }

    fun refreshState() {
        state = runtime.state(context)
        support = runtime.support(context)
        for ((view, provider) in bindings) {
            val (value, ok) = provider()
            view.text = value
            view.setTextColor(if (ok) pal.ok else pal.textDim)
        }
    }

    twoColumns(SettingsOverlay.ADB_LEFT_W, SettingsOverlay.ADB_COL_GAP) { left, right ->
        inColumn(left) {
            section("当前状态")
            live("身份") {
                val identity = "uid ${state.uid}" + if (state.platformSigned) " · 平台签名" else " · 非平台签名"
                identity to (state.uid == 1000)
            }
            live("开发者选项") { AdbDiagnostics.settingLabel(state.devSetting) to (state.devSetting == "1") }
            live("USB 调试") { AdbDiagnostics.settingLabel(state.adbSetting) to (state.adbSetting == "1") }
            live("开发者页面") {
                AdbDiagnostics.componentLabel(state.componentState) to state.componentEnabled
            }
            live("ADB 服务") {
                (if (state.adbdService.isEmpty()) "<空>" else state.adbdService) to (state.adbdService == "running")
            }
            live("无线端口") {
                (if (state.wirelessPort.isEmpty()) "未配置" else state.wirelessPort) to
                    (state.wirelessPort == AdbDebug.WIRELESS_PORT)
            }
            live("本机 5555") { (if (state.portOpen) "接受连接" else "未接受连接") to state.portOpen }
            live("本机 IPv4") { state.localIp to true }
            live("恢复记录") {
                state.restoreSummary to (state.hasDebugSnapshot || state.hasUsbSnapshot || state.hasPortSnapshot)
            }
            live("前置检查") { support.reason to support.ok }

            section("自动开关")
            switchRow("自动 ADB", prefs.adbAuto) {
                val from = prefs.adbAuto
                prefs.adbAuto = it
                logSetting("adb_boot_auto", "自动 ADB", from, it)
                if (it) {
                    runAdbAction("自动 ADB") { controller.enableDebug() }
                }
            }
            switchRow("无线 ADB 自启", prefs.adbWirelessAuto) {
                val from = prefs.adbWirelessAuto
                prefs.adbWirelessAuto = it
                logSetting("adb_wireless_boot_auto", "无线 ADB 自启", from, it)
                if (it) {
                    runAdbAction("无线 ADB 自启") { controller.enableWirelessSession() }
                }
            }
        }
        inColumn(right) {
            val adbButtons = mutableListOf<View>()
            var adbAlive = true
            pageTeardown = {
                adbAlive = false
                adbOnResult = null
            }
            fun setAdbBusy(busy: Boolean) {
                for (b in adbButtons) {
                    b.isEnabled = !busy
                    b.alpha = if (busy) 0.55f else 1f
                }
            }
            fun runSafeAdb(label: String, block: () -> AdbOutcome) {
                setAdbBusy(true)
                runAdbAction(label, block)
            }

            section("ADB 与开发者调试")
            adbButtons += actionButton("开启 ADB（有线 USB 调试）", primary = true, full = true) {
                runSafeAdb("开启有线 ADB") { controller.enableUsbSession() }
            }
            adbButtons += actionButton("开启无线 ADB（5555 端口）", primary = true, full = true) {
                runSafeAdb("开启无线 ADB") { controller.enableWirelessSession() }
            }
            adbButtons += actionButton("打开开发者选项（系统调试页）", full = true) {
                Logx.event(LogTags.SETTING, "打开系统开发者选项")
                val ok = runtime.openDevSettings(context)
                if (!ok) {
                    Logx.w(LogTags.SYS, "打开系统开发者选项失败", "component" to AdbDebug.COMPONENT_ACTIVITY)
                    Toast.makeText(context, "未找到可用的开发者选项页面", Toast.LENGTH_SHORT).show()
                }
            }
            adbButtons += actionButton("关闭无线并恢复端口", full = true) {
                runSafeAdb("关闭无线并恢复端口") { controller.restoreWirelessSession() }
            }
            adbButtons += actionButton("恢复 USB 接口", full = true) {
                runSafeAdb("恢复 USB 接口") { controller.restoreUsb() }
            }
            adbButtons += actionButton("恢复调试开关", full = true) {
                runSafeAdb("恢复调试开关") { controller.restoreDebug() }
            }
            adbButtons += actionButton("恢复全部设置", danger = true, full = true) {
                showConfirmDialog(
                    title = "确认恢复全部 ADB 设置？",
                    message = "将关闭无线 ADB 端口并恢复 USB 接口与系统调试开关至默认状态。确定继续吗？",
                    confirmLabel = "确认恢复",
                    danger = true,
                ) {
                    runSafeAdb("恢复全部设置") { controller.restoreAll() }
                }
            }

            section("诊断")
            val collapsed = if (adbDiagnosticsExpanded) View.VISIBLE else View.GONE
            val diagCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                setPadding(18, 14, 18, 14)
                visibility = collapsed
            }
            val resultView = Ui.text(context, adbLastAction, 19f, glassPal.textMain).apply {
                setLineSpacing(8f, 1f)
                setTextIsSelectable(true)
                visibility = if (adbLastAction.isNotEmpty()) View.VISIBLE else View.GONE
            }
            diagCard.addView(resultView, LinearLayout.LayoutParams(-1, -2))
            val diagView = Ui.text(context, adbDiagnostics, 17f, glassPal.textSub).apply {
                setLineSpacing(6f, 1f)
                setTextIsSelectable(true)
                typeface = Typeface.MONOSPACE
            }
            diagCard.addView(diagView, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 8 })
            hostCol.addView(diagCard, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10; it.bottomMargin = 8 })

            val refreshBtn = actionButton("刷新诊断", full = true) {
                adbDiagnostics = runtime.diagnostics(context)
                diagView.text = adbDiagnostics
                refreshState()
                Toast.makeText(context, "诊断已刷新", Toast.LENGTH_SHORT).show()
            }
            val copyBtn = actionButton("复制诊断", full = true) {
                val report = runtime.report(context, adbLastAction)
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Neon ADB 诊断", report))
                    Toast.makeText(context, "诊断已复制到剪贴板", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(context, "拿不到剪贴板服务", Toast.LENGTH_SHORT).show()
                }
            }
            refreshBtn.visibility = collapsed
            copyBtn.visibility = collapsed
            lateinit var toggleDiagBtn: TextView
            toggleDiagBtn = actionButton(
                if (adbDiagnosticsExpanded) "收起诊断详情" else "展开诊断详情",
                full = true,
            ) {
                adbDiagnosticsExpanded = !adbDiagnosticsExpanded
                if (adbDiagnosticsExpanded && adbDiagnostics.isEmpty()) {
                    adbDiagnostics = runtime.diagnostics(context)
                    diagView.text = adbDiagnostics
                }
                val v = if (adbDiagnosticsExpanded) View.VISIBLE else View.GONE
                diagCard.visibility = v
                refreshBtn.visibility = v
                copyBtn.visibility = v
                toggleDiagBtn.text = if (adbDiagnosticsExpanded) "收起诊断详情" else "展开诊断详情"
            }

            adbOnResult = { outcome ->
                if (adbAlive) {
                    setAdbBusy(false)
                    adbLastAction = if (outcome.detail.isEmpty()) outcome.title else "${outcome.title}\n${outcome.detail}"
                    adbDiagnostics = runtime.diagnostics(context)
                    resultView.text = adbLastAction
                    resultView.visibility = View.VISIBLE
                    diagView.text = adbDiagnostics
                    refreshState()
                }
            }
        }
    }
}

private fun SettingsOverlay.runAdbAction(label: String, block: () -> AdbOutcome) {
    Logx.event(LogTags.SETTING, "ADB 操作", "action" to label)
    Thread {
        val outcome = runCatching(block).getOrElse {
            AdbOutcome(false, "操作未完成", AdbDiagnostics.describe(it))
        }
        AdbBridge.AdbRuntime.logOutcome(label, outcome)
        post {
            adbOnResult?.invoke(outcome)
            Toast.makeText(context, outcome.title, Toast.LENGTH_LONG).show()
        }
    }.apply {
        name = "adb-action"
        isDaemon = true
    }.start()
}

internal fun SettingsOverlay.pageLogs() {
    var alive = true
    pageTeardown = { alive = false }
    twoColumns(SettingsOverlay.LOG_LEFT_W) { left, right ->
        inColumn(left) {
            section("通知使用权")
            note(NotificationAccess.describeEnumeration(context))

            section("日志级别")
            val levels = listOf(
                LogLevel.ERROR to "仅错误",
                LogLevel.WARN to "错误+警告",
                LogLevel.INFO to "标准信息",
                LogLevel.DEBUG to "全部调试",
            )
            val activeLevelIdx = levels.indexOfFirst { it.first == Logx.level() }.coerceAtLeast(0)
            val levelRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                setPadding(12, 12, 12, 12)
            }
            val btnRadius = styleButtonRadius()
            levels.forEachIndexed { idx, (lvl, title) ->
                val selected = idx == activeLevelIdx
                val pill = Ui.text(
                    context,
                    title,
                    19f,
                    if (selected) android.graphics.Color.WHITE else glassPal.textSub,
                    bold = selected,
                ).apply {
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    background = if (selected) {
                        settingsSelectableCardBg(selected = true, radius = btnRadius)
                    } else {
                        oemCardBg(context, glassPal.unselectedRowBg, glassPal.border, btnRadius)
                    }
                    oemAttachTactilePress(this) { glassPal.uiStyle }
                    setOnClickListener {
                        Logx.setLevel(lvl)
                        selectKeepingScroll(selectedKey)
                    }
                }
                levelRow.addView(
                    pill,
                    LinearLayout.LayoutParams(0, 56, 1f).apply { if (idx > 0) leftMargin = 10 },
                )
            }
            hostCol.addView(levelRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 10 })

            section("收集与上传")
            note(
                "云端私有上传：${Diagnostics.UPLOAD_HOST}（含全缓冲 *:W 报错 + 最近 10000 行系统日志）；" +
                    "本地导出：Download/CarDesk/；当前占用 ${bytesText(Logx.totalBytes())}",
            )

            val uploadStatus = Ui.text(context, "", 20f, glassPal.textSub).apply {
                visibility = View.GONE
            }

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun addBtn(v: TextView, gap: Int = 0) {
                btnRow.addView(v, LinearLayout.LayoutParams(-2, SettingsOverlay.LOG_BUTTON_H).also {
                    it.topMargin = 12
                    it.bottomMargin = 12
                    it.leftMargin = gap
                })
            }
            val uploadBtn = makeButton("上传诊断包", primary = true, danger = false, full = false)
            uploadBtn.setOnClickListener {
                uploadBtn.isEnabled = false
                uploadBtn.alpha = 0.6f
                uploadBtn.text = "上传中…"
                uploadStatus.visibility = View.VISIBLE
                uploadStatus.setTextColor(glassPal.textSub)
                uploadStatus.text = "正在打包桌面日志与系统 logcat 并上传至 ${Diagnostics.UPLOAD_HOST}…"
                LogTools.upload(context) { ok, msg ->
                    LogTools.toast(context, msg)
                    if (!alive) return@upload
                    uploadBtn.isEnabled = true
                    uploadBtn.alpha = 1f
                    uploadBtn.text = "上传诊断包"
                    uploadStatus.visibility = View.VISIBLE
                    uploadStatus.setTextColor(if (ok) glassPal.ok else glassPal.danger)
                    uploadStatus.text = msg
                }
            }
            addBtn(uploadBtn)
            addBtn(
                makeButton("导出到本地", primary = false, danger = false, full = false).apply {
                    setOnClickListener {
                        LogTools.export(context) { msg -> LogTools.toast(context, msg) }
                    }
                },
                SettingsOverlay.BUTTON_GAP,
            )
            addBtn(
                makeButton("清空日志", primary = false, danger = true, full = false).apply {
                    setOnClickListener {
                        showConfirmDialog(
                            title = "确认清空本地日志？",
                            message = "将删除车机本地保存的所有历史运行日志，不影响已上传的云端诊断包。",
                            confirmLabel = "确认清空",
                            danger = true,
                        ) {
                            LogTools.clear(context) { msg ->
                                LogTools.toast(context, msg)
                                if (alive) selectKeepingScroll(selectedKey)
                            }
                        }
                    }
                },
                SettingsOverlay.BUTTON_GAP,
            )
            hostCol.addView(btnRow, LinearLayout.LayoutParams(-1, -2))
            hostCol.addView(uploadStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4 })
        }
        inColumn(right) {
            recentLogColumn()
        }
    }
}

private data class LogEntry(val time: String, val level: LogLevel, val body: String)

private fun SettingsOverlay.recentLogColumn() {
    section("最近日志")
    val raw = LogTools.preview(SettingsOverlay.LOG_PREVIEW_LINES)
    val lines = raw.split('\n').filter { it.isNotBlank() }
    val logCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
        setPadding(18, 10, 18, 10)
    }
    if (lines.isEmpty() || raw.startsWith("(暂无日志)")) {
        logCard.addView(
            Ui.text(context, "暂无本地运行日志", 19f, glassPal.textMuted).apply { setPadding(4, 14, 4, 14) },
            LinearLayout.LayoutParams(-1, -2),
        )
        hostCol.addView(logCard, LinearLayout.LayoutParams(-1, -2))
        return
    }
    lines.forEachIndexed { idx, line ->
        if (idx > 0) {
            logCard.addView(
                View(context).apply { setBackgroundColor(glassPal.divider) },
                LinearLayout.LayoutParams(-1, 1),
            )
        }
        val entry = parseLogLine(line)
        val badgeCol = when (entry.level) {
            LogLevel.ERROR -> glassPal.danger
            LogLevel.WARN -> glassPal.warm
            LogLevel.INFO -> glassPal.accent
            LogLevel.DEBUG -> glassPal.textMuted
        }
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        holder.addView(
            Ui.text(context, entry.time, SettingsOverlay.LOG_TIME_TEXT, glassPal.textMuted).apply {
                gravity = Gravity.CENTER_VERTICAL
                fontFeatureSettings = "tnum"
            },
            LinearLayout.LayoutParams(SettingsOverlay.LOG_TIME_W, -1),
        )
        holder.addView(
            Ui.text(context, entry.level.label, SettingsOverlay.LOG_BADGE_TEXT, badgeCol, bold = true).apply {
                gravity = Gravity.CENTER
                background = Ui.round(
                    pal.withAlpha(badgeCol, SettingsOverlay.PILL_TAG_FILL_ALPHA),
                    SettingsOverlay.BADGE_RADIUS,
                    1f,
                    pal.withAlpha(badgeCol, SettingsOverlay.PILL_TAG_STROKE_ALPHA),
                )
            },
            LinearLayout.LayoutParams(36, 28).also { it.leftMargin = 6 },
        )
        holder.addView(
            Ui.text(context, entry.body, SettingsOverlay.LOG_BODY_TEXT, glassPal.textSub).apply {
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, -1, 1f).also { it.leftMargin = 10 },
        )
        logCard.addView(holder, LinearLayout.LayoutParams(-1, SettingsOverlay.LOG_LINE_H))
    }
    hostCol.addView(logCard, LinearLayout.LayoutParams(-1, -2))
}

private fun parseLogLine(line: String): LogEntry {
    val parts = line.trim().split(' ', limit = 4)
    if (parts.size < 4) {
        return LogEntry("", LogLevel.INFO, line.trim())
    }
    val time = if (parts[1].length >= 8) parts[1].substring(0, 8) else parts[1]
    val level = LogLevel.entries.firstOrNull {
        it.name.equals(parts[2], ignoreCase = true) || it.label.equals(parts[2], ignoreCase = true)
    } ?: LogLevel.INFO
    return LogEntry(time, level, parts[3])
}

private fun bytesText(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

internal fun SettingsOverlay.pageAbout() {
    section("座舱信息")
    kvRow("应用名称", "Neon", true)
    kvRow("当前版本", appVersionLabel(context), true)
    kvRow("适配平台", "领克 03 · E03（Android 10 · 64 位）", true)
    kvRow("云端更新与壁纸源", "https://ota.jdoer.com", true)

    val vinBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
    }
    hostCol.addView(vinBox, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = SettingsOverlay.GROUP_GAP - 4 })
    section("车辆识别", parent = vinBox)
    val vinRow = kvRow("车辆 VIN", "", false, parent = vinBox)
    VinReader.refresh(context) { value ->
        val cleanVin = value?.trim().orEmpty()
        if (cleanVin.isNotEmpty() && cleanVin != "读不到") {
            vinRow.post {
                vinRow.text = cleanVin
                vinBox.visibility = View.VISIBLE
            }
        }
    }
}

private fun appVersionLabel(context: Context): String = runCatching {
    val pm = context.packageManager
    @Suppress("DEPRECATION")
    val pi = pm.getPackageInfo(context.packageName, 0)
    val name = pi.versionName ?: "?"
    val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    "$name（$code）"
}.getOrDefault("?")

internal fun SettingsOverlay.pageDiagnostics() {
    section("实时车辆信号核验")
    val snap = VehicleSignalSampler.snapshot() ?: VehicleSignalSampler.ensureSnapshot()
    kvRow("当前挡位", snap.gear, true)
    note(EcarxSignals.gearDebugSnapshot())
    kvRow("剩余续航", if (snap.rangeKm >= 0) "${snap.rangeKm} km" else "读不到", snap.rangeKm >= 0)
    kvRow(
        "平均油耗",
        snap.avgFuelConsumption?.let { String.format(Locale.US, "%.1f L/100km", it) } ?: "读不到",
        snap.avgFuelConsumption != null,
    )
    kvRow(
        "油量 / 电瓶",
        "${snap.fuelPercent?.let { "$it%" } ?: "--"} · ${snap.batteryVoltage?.let { String.format(Locale.US, "%.1f V", it) } ?: "--"}",
        snap.fuelPercent != null || snap.batteryVoltage != null,
    )
    note(EcarxSignals.avgFuelDebugSnapshot())
    actionButton("刷新实时信号", primary = false, full = true) {
        VehicleSignalSampler.requestImmediateRefresh()
        postDelayed({ if (selectedKey == "diagnostics") select("diagnostics") }, 350L)
    }

    section("设备与分支")
    val metrics = context.resources.displayMetrics
    kvRow("系统", "Android ${Build.VERSION.RELEASE} · API ${Build.VERSION.SDK_INT}", true)
    kvRow("屏幕", "${metrics.widthPixels}×${metrics.heightPixels} · ${metrics.densityDpi} dpi", true)
    section("平台识别")
    val profile = VehicleController.platformProfile ?: Platforms.detect(context)
    note(profile.summary())
    section("车控通道状态")
    val vc = VehicleController
    val gw = if (vc.initialized) runCatching { vc.gateway }.getOrNull() else null
    kvRow("当前生效通道", vc.sourceLabel, !vc.isMockFallback)
    kvRow("通道连接", if (gw?.isConnected() == true) "已连接" else "未连接", gw?.isConnected() == true)
    kvRow("车机服务", if (gw?.isServiceConnected() == true) "已连上" else "未连上", gw?.isServiceConnected() == true)
    kvRow(
        "最近一次写入",
        when {
            vc.lastWriteAt == 0L -> "尚未写入"
            vc.lastWriteOk -> "成功"
            else -> "失败"
        },
        vc.lastWriteOk,
    )
    vc.lastWriteError?.let { kvRow("失败原因", it, false) }
    section("系统能力")
    val caps = SystemOps.capabilityReport(context)
    for ((cap, ok) in caps) {
        val capRow = FrameLayout(context)
        capRow.addView(
            rowTitleText(cap.label, SettingsOverlay.ROW_TITLE, pal.text),
            FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
        )
        capRow.addView(
            pillTag(if (ok) "可用" else "不可用", if (ok) pal.ok else pal.textDim),
            FrameLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H, Gravity.END or Gravity.CENTER_VERTICAL),
        )
        hostCol.addView(capRow, LinearLayout.LayoutParams(-1, SettingsOverlay.S23_CAP_ROW_H))
        hairline()
    }
    Logx.i(
        LogTags.SYS,
        "系统能力报告",
        "caps" to caps.joinToString(",") { "${it.first.label}=${if (it.second) "可用" else "不可用"}" },
    )
    actionButton("重新探测平台与通道", primary = true, full = true) {
        VehicleController.reconnect(context, prefs)
        select(selectedKey)
    }
    actionButton("前往诊断日志与上报", primary = false, full = true) {
        select("logs")
    }
}
