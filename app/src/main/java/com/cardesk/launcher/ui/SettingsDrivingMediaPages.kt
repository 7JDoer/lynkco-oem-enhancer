package com.cardesk.launcher.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.OemKeyProtocol
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.cloud.NeonCloudClient
import com.cardesk.launcher.core.cloud.ParkingSentinelController
import com.cardesk.launcher.core.cloud.QrCodeMatrix
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.ReversePodcastController
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.vehicle.BluetoothVoiceRouteController
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.HarmanAudioController
import com.cardesk.launcher.vehicle.VehicleController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 音频与驾驶模块（`音源与驾驶`）：
 * - 子页 0 [pageMedia]：当前激活音源记忆、车机默认播放器浮层选择、启动后自动播放、媒体来源安装矩阵；
 * - 子页 1 [pageKeys]：方控媒体桥接、方向盘语音与星号键三态自定义动作与驾驶模式、熄火未关窗驻车提醒。
 */
internal fun SettingsOverlay.pageDrivingMedia() {
    val tab = (activeSubTabs["driving_media"] ?: 0).coerceIn(0, 1)
    subTabBar("driving_media", listOf("默认播放器与音源", "方控按键与安全提醒"), tab)
    if (tab == 0) pageMedia() else pageKeys()
}

internal fun SettingsOverlay.pageMedia() {
    section("媒体播放")
    val sources = MediaSources.LIST
    val allCarSources = sources.filter { MediaSources.PRIMARY_PACKAGES.containsKey(it.id) }
    val installedCarSources = allCarSources.filter { src ->
        val pkg = MediaSources.PRIMARY_PACKAGES[src.id]
        !pkg.isNullOrBlank() && runCatching {
            context.packageManager.getPackageInfo(pkg, 0) != null
        }.getOrDefault(false)
    }
    // 仅展示车机实际已安装的播放器（若模拟器/未装任何播放器则保底保留当前默认或 QQ 音乐）
    val carSources = installedCarSources.ifEmpty {
        allCarSources.filter { it.id == prefs.defaultMusicSource || it.id == MediaSources.QQ_ID }
            .ifEmpty { allCarSources }
    }
    val activeBt = prefs.musicSource == MediaSources.BLUETOOTH_ID
    chipRow(
        label = "当前激活音源",
        options = listOf("车机播放器", "蓝牙音乐"),
        selected = if (activeBt) 1 else 0,
        subtitle = "与桌面音源胶囊及真实出声音源双向同步记忆，重启不回退",
        subtitleMarked = false,
    ) { idx ->
        if (idx == 1) {
            prefs.musicSource = MediaSources.BLUETOOTH_ID
            MusicController.get().selectBluetoothSource(context)
        } else {
            val carId = prefs.defaultMusicSource
                .takeIf { MediaSources.PRIMARY_PACKAGES.containsKey(it) }
                ?: MediaSources.QQ_ID
            val carPkg = MediaSources.PRIMARY_PACKAGES[carId] ?: "com.tencent.qqmusiccar"
            MusicController.get().selectCarMusicSourceStandby(carId, carPkg)
        }
        OemCardEnhancer.refreshWallpaperAndCards()
    }

    mediaPopupRow(
        "车机默认播放器",
        carSources,
        carSources.indexOfFirst { it.id == prefs.defaultMusicSource }.coerceAtLeast(0),
        height = SettingsOverlay.MEDIA_DEFAULT_ROW_H,
    ) { index ->
        val src = carSources[index]
        prefs.defaultMusicSource = src.id
        if (prefs.musicSource != MediaSources.BLUETOOTH_ID) {
            prefs.musicSource = src.id
            MusicController.get().onCurrentMediaSourceChanged(src.id)
        }
        onDefaultMediaSource?.invoke(src.id)
        OemCardEnhancer.refreshWallpaperAndCards()
    }

    switchRow("启动后自动播放", prefs.autoLaunchMediaApp) { on ->
        val from = prefs.autoLaunchMediaApp
        prefs.autoLaunchMediaApp = on
        logSetting("auto_launch_media_app", "启动后自动播放", from, on)
    }

    section("驾驶感知与跨屏伴听")
    switchRow(
        "倒车播客自动暂停与续播",
        prefs.reversePodcastAutoPauseEnabled,
        "挂 R 档倒车自动暂停正在播放的播客与有声书，回 D 档稳定 1.5 秒后自动续播（听歌或原本暂停时不误触）",
    ) { on ->
        val from = prefs.reversePodcastAutoPauseEnabled
        prefs.reversePodcastAutoPauseEnabled = on
        logSetting(Prefs.KEY_REVERSE_PODCAST_AUTOPAUSE_ENABLED, "倒车播客自动暂停与续播", from, on, LogTags.MEDIA)
        ReversePodcastController.onSettingChanged(context, on)
    }

    switchRow(
        "仪表盘实时滚动歌词",
        prefs.clusterLyricProjectionEnabled,
        "播放歌曲命中时间轴歌词时将当前句同步至全液晶仪表，全屏导航或 CarPlay 时低头即可看词（播客保持原节目名）",
    ) { on ->
        val from = prefs.clusterLyricProjectionEnabled
        prefs.clusterLyricProjectionEnabled = on
        logSetting(Prefs.KEY_CLUSTER_LYRIC_PROJECTION_ENABLED, "仪表盘实时滚动歌词", from, on, LogTags.MEDIA)
        if (on && !prefs.flag(SettingsOverlay.KEY_BRIDGE_ENABLED)) {
            prefs.setFlag(SettingsOverlay.KEY_BRIDGE_ENABLED, true)
            MusicController.get().syncBridgePreference()
        }
        MusicController.get().setClusterLyricProjectionEnabled(on)
    }

    section("蓝牙连接与麦克风")
    switchRow(
        "蓝牙语音输入走手机",
        prefs.bluetoothPhoneMicPreferred,
        "开启后仅保留蓝牙媒体音频与播控，断开车载麦克风接管（微信语音/输入法 0 延迟且不打断音乐；开启期间来电在手机端接听，自动记忆）",
    ) { on ->
        val from = prefs.bluetoothPhoneMicPreferred
        prefs.bluetoothPhoneMicPreferred = on
        logSetting(Prefs.KEY_BT_PHONE_MIC_PREFERRED, "蓝牙语音输入走手机", from, on, LogTags.MEDIA)
        BluetoothVoiceRouteController.setPhoneMicPreferred(context, on)
    }

    section("哈曼 Infinity 声学")
    switchRow(
        "智能声学场景联动",
        prefs.flag("harman_auto_link_enabled", true),
        "蓝牙播客自动切「人声清晰 + 主驾聚焦」，切回车机音乐自动恢复「Harman Clari-Fi + Logic 7 环绕」",
    ) { on ->
        val from = prefs.flag("harman_auto_link_enabled", true)
        logSetting("harman_auto_link_enabled", "哈曼智能声学场景联动", from, on, LogTags.MEDIA)
        HarmanAudioController.setAutoLinkEnabled(
            context = context,
            enabled = on,
            isBluetoothSlot = prefs.musicSource == MediaSources.BLUETOOTH_ID,
            track = MusicController.get().track,
        )
    }

    val harmanDrawerRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = SettingsOverlay.KV_ROW_H
        background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
        setPadding(20, 12, 20, 12)
        isClickable = true
        oemAttachTactilePress(this) { glassPal.uiStyle }
        setOnClickListener {
            OemCardEnhancer.openHarmanAudioDrawer(context)
        }
    }
    val harmanCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    harmanCol.addView(
        Ui.text(context, "哈曼 Infinity 声学调音抽屉", SettingsOverlay.ROW_TITLE, glassPal.textMain, bold = true),
        LinearLayout.LayoutParams(-1, -2),
    )
    harmanCol.addView(
        Ui.text(context, "调节 Clari-Fi™、Logic 7® 环绕、6 档均衡器、声场聚焦与随速音量补偿", SettingsOverlay.ROW_SUB, glassPal.textSub),
        LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
    )
    harmanDrawerRow.addView(harmanCol, LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 14 })
    harmanDrawerRow.addView(pillTag("打开抽屉", glassPal.accent), LinearLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H))
    hostCol.addView(harmanDrawerRow, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })
}

internal fun SettingsOverlay.pageKeys() {
    section("方控媒体桥接")
    switchRow("方控桥接开关", prefs.flag(SettingsOverlay.KEY_BRIDGE_ENABLED), height = SettingsOverlay.KEY_SWITCH_ROW_H) {
        val from = prefs.flag(SettingsOverlay.KEY_BRIDGE_ENABLED)
        prefs.setFlag(SettingsOverlay.KEY_BRIDGE_ENABLED, it)
        logSetting(SettingsOverlay.KEY_BRIDGE_ENABLED, "方控桥接开关", from, it)
        MusicController.get().syncBridgePreference()
    }
    noteRaw("优先控制当前正在出声的音源（车机 / 蓝牙 / CarPlay）；全部暂停时恢复最近使用的音源；无音源时仅按「播放/暂停」拉起 QQ 音乐。关闭后全部交还车机原厂逻辑。")

    section("按键增强")
    val keysContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun renderKeysContent() {
        keysContent.removeAllViews()
        if (!prefs.keysEnhanced) {
            keysContent.visibility = View.GONE
            return
        }
        keysContent.visibility = View.VISIBLE
        inColumn(keysContent) {
            section("语音助手 / * 键")
            keySlot("单击", prefs.voiceClickAction, { prefs.voiceClickAction = it }, prefs.voiceClickMode) {
                prefs.voiceClickMode = it
            }
            keySlot("双击", prefs.voiceDoubleAction, { prefs.voiceDoubleAction = it }, prefs.voiceDoubleMode) {
                prefs.voiceDoubleMode = it
            }
            keySlot("长按", prefs.voiceLongAction, { prefs.voiceLongAction = it }, prefs.voiceLongMode) {
                prefs.voiceLongMode = it
            }
            section("按键通路（车机广播）")
            val lastKey = prefs.stringValue(KeyActionExecutor.KEY_DIAG_LAST, "")
            kvRow(
                "最近按键",
                if (lastKey.isEmpty()) "还没收到（在车上按一下语音键）" else lastKey,
                ok = lastKey.isNotEmpty(),
            )
            chipRow("自测", listOf("单击", "长按"), -1, height = SettingsOverlay.KEY_ROW_H) { idx ->
                val press = if (idx == 0) OemKeyProtocol.Press.CLICK else OemKeyProtocol.Press.LONG
                Logx.event(LogTags.KEYS, "按键增强自测", "press" to press.name)
                val handled = OemKeyRuntime.dispatch(
                    context = context.applicationContext ?: context,
                    event = OemKeyProtocol.OemKeyEvent(
                        keyCode = OemKeyProtocol.KEY_R_VOICE_ASSIST,
                        press = press,
                        sourceAction = "selftest",
                    ),
                    path = "selftest",
                )
                Logx.i(LogTags.KEYS, "按键增强自测结果", "press" to press.name, "handled" to handled)
                renderKeysContent()
            }
            noteRaw("增强模式下 Home 键保持原车行为（双击仍是原车最近任务），本桌面不接管。")
        }
    }

    switchRow("启用按键增强", prefs.keysEnhanced, height = SettingsOverlay.KEY_SWITCH_ROW_H) {
        val from = prefs.keysEnhanced
        prefs.keysEnhanced = it
        logSetting("custom_keys_enabled", "启用按键增强", from, it, LogTags.KEYS)
        renderKeysContent()
    }
    hostCol.addView(keysContent, LinearLayout.LayoutParams(-1, -2))
    renderKeysContent()

    section("驻车安全守护")
    switchRow(
        "熄火未关窗提醒",
        prefs.windowOffAlertEnabled,
        "检测到车辆熄火或推门离车时仍有四窗或天窗未关，立即弹窗提醒并提供一键全关",
        height = SettingsOverlay.KEY_SWITCH_ROW_H,
    ) { on ->
        val from = prefs.windowOffAlertEnabled
        prefs.windowOffAlertEnabled = on
        logSetting(Prefs.KEY_WINDOW_OFF_ALERT_ENABLED, "熄火未关窗提醒", from, on, LogTags.SETTING)
        if (!on) {
            OemCardEnhancer.dismissWindowOffAlert()
        }
    }

    val uiHandler = Handler(Looper.getMainLooper())
    val sentinelBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun formatSyncTime(epochMs: Long): String {
        if (epochMs <= 0L) return "尚未同步"
        return runCatching {
            SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(Date(epochMs))
        }.getOrDefault("刚刚")
    }

    fun renderSentinelPanel() {
        sentinelBox.removeAllViews()
        if (!prefs.parkingSentinelEnabled) {
            sentinelBox.visibility = View.GONE
            return
        }
        sentinelBox.visibility = View.VISIBLE
        val creds = NeonCloudClient.ensureCredentials(prefs)
        val qrUrl = NeonCloudClient.buildPairingQrUrl(prefs)
        val qrMatrix = QrCodeMatrix.encode(qrUrl)

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(22, 18, 22, 18)
        }

        val qrView = object : View(context) {
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8FAFC.toInt() }
            private val darkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF080B0F.toInt() }
            private val bgRect = RectF()

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val w = width.toFloat()
                val h = height.toFloat()
                bgRect.set(0f, 0f, w, h)
                canvas.drawRoundRect(bgRect, 14f, 14f, bgPaint)
                val m = qrMatrix ?: return
                val quiet = 3
                val totalModules = m.size + quiet * 2
                val cell = minOf(w, h) / totalModules.toFloat()
                val ox = (w - cell * totalModules) * 0.5f + quiet * cell
                val oy = (h - cell * totalModules) * 0.5f + quiet * cell
                for (r in 0 until m.size) {
                    val top = oy + r * cell
                    val bot = top + cell + 0.35f
                    for (c in 0 until m.size) {
                        if (m.get(r, c)) {
                            val left = ox + c * cell
                            canvas.drawRect(left, top, left + cell + 0.35f, bot, darkPaint)
                        }
                    }
                }
            }
        }
        card.addView(qrView, LinearLayout.LayoutParams(196, 196).also { it.rightMargin = 22 })

        val rightCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val titleLine = Ui.text(
            context,
            "iPhone 相机扫码配对 · 寻车与桌面小组件",
            SettingsOverlay.ROW_TITLE,
            glassPal.textMain,
            bold = true,
        )
        rightCol.addView(titleLine, LinearLayout.LayoutParams(-1, -2))

        val statusView = Ui.text(
            context,
            buildString {
                append("车辆标识：").append(creds.vid)
                append("  ·  ")
                append(if (prefs.neonCloudPushBound) "已绑定 Bark 强提醒" else if (prefs.neonCloudPaired) "云端已就绪（待手机扫码填 Bark）" else "正在注册云端配对…")
                append("  ·  最近同步：").append(formatSyncTime(prefs.neonCloudLastSyncAtMs))
            },
            SettingsOverlay.ROW_SUB,
            if (prefs.neonCloudPushBound) glassPal.accent else glassPal.textSub,
        )
        rightCol.addView(statusView, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 })

        val guideView = Ui.text(
            context,
            "扫码在 iPhone 打开控制台：1) 粘贴 Bark 地址开启未关窗 / 离车 3 分钟未锁门 / <11.8V 亏电 / 胎压异常强提醒；2) 一键复制黑曜石桌面小组件脚本与高德步行寻车。",
            SettingsOverlay.ROW_SUB,
            glassPal.textMuted,
        )
        rightCol.addView(guideView, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 })

        val btnRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        fun makeActionPill(label: String, tint: Int, onClick: (TextView) -> Unit): TextView {
            val pill = pillTag(label, tint).apply {
                isClickable = true
                setPadding(20, 0, 20, 0)
                oemAttachTactilePress(this) { glassPal.uiStyle }
            }
            pill.setOnClickListener { onClick(pill) }
            return pill
        }

        val syncBtn = makeActionPill("立即同步", glassPal.accent) { btn ->
            btn.text = "同步中…"
            ParkingSentinelController.syncManualNowAsync(context, uiHandler) { ok, msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                renderSentinelPanel()
                if (!ok) btn.text = "立即同步"
            }
        }
        btnRow.addView(syncBtn, LinearLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H).also { it.rightMargin = 12 })

        val pushTestBtn = makeActionPill("测试推送", glassPal.accent) { btn ->
            btn.text = "发送中…"
            Thread({
                val (ok, msg) = NeonCloudClient.sendTestPushSync(prefs)
                uiHandler.post {
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    renderSentinelPanel()
                    if (!ok) btn.text = "测试推送"
                }
            }, "neon-cloud-test-push").apply { isDaemon = true }.start()
        }
        btnRow.addView(pushTestBtn, LinearLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H).also { it.rightMargin = 12 })

        val refreshBtn = makeActionPill("刷新状态", glassPal.textSub) { btn ->
            btn.text = "查询中…"
            Thread({
                val st = NeonCloudClient.fetchCloudStatusSync(prefs)
                uiHandler.post {
                    Toast.makeText(context, st.message, Toast.LENGTH_SHORT).show()
                    renderSentinelPanel()
                }
            }, "neon-cloud-status").apply { isDaemon = true }.start()
        }
        btnRow.addView(refreshBtn, LinearLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H).also { it.rightMargin = 12 })

        val resetBtn = makeActionPill("重置密钥并清除云端", glassPal.danger) { btn ->
            btn.text = "清理中…"
            Thread({
                NeonCloudClient.wipeCloudAndLocalSync(context)
                prefs.parkingSentinelEnabled = true
                NeonCloudClient.ensureCredentials(prefs)
                NeonCloudClient.ensurePairedSync(prefs)
                uiHandler.post {
                    Toast.makeText(context, "已清除旧云端记录并生成全新配对二维码", Toast.LENGTH_SHORT).show()
                    renderSentinelPanel()
                }
            }, "neon-cloud-rotate").apply { isDaemon = true }.start()
        }
        btnRow.addView(resetBtn, LinearLayout.LayoutParams(-2, SettingsOverlay.PILL_TAG_H))

        rightCol.addView(btnRow, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 14 })
        card.addView(rightCol, LinearLayout.LayoutParams(0, -2, 1f))
        sentinelBox.addView(card, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6; it.bottomMargin = 12 })
    }

    switchRow(
        "云端驻车哨兵与 iPhone 强提醒",
        prefs.parkingSentinelEnabled,
        "熄火离车瞬时上报终态车况快照；未关窗（含天窗）、门盖未关严、离车 3 分钟未锁门、胎压异常或 12V 电瓶 < 11.8V 秒推 iPhone 强提醒，配套桌面小组件与步行寻车",
        height = SettingsOverlay.KEY_SWITCH_ROW_H,
    ) { on ->
        val from = prefs.parkingSentinelEnabled
        prefs.parkingSentinelEnabled = on
        logSetting(Prefs.KEY_PARKING_SENTINEL_ENABLED, "云端驻车哨兵与 iPhone 强提醒", from, on, LogTags.SETTING)
        ParkingSentinelController.onSettingChanged(context, on, uiHandler)
        renderSentinelPanel()
        if (on) {
            uiHandler.postDelayed({ renderSentinelPanel() }, 1_800L)
        }
    }
    hostCol.addView(sentinelBox, LinearLayout.LayoutParams(-1, -2))
    renderSentinelPanel()
}

private fun SettingsOverlay.keySlot(
    label: String,
    action: Int,
    onAction: (Int) -> Unit,
    mode: Int,
    onMode: (Int) -> Unit,
) {
    var currentAction = action
    var currentMode = mode
    val modeBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    fun renderModeBox() {
        modeBox.removeAllViews()
        if (currentAction != Prefs.ACTION_DRIVE_MODE) {
            modeBox.visibility = View.GONE
            return
        }
        modeBox.visibility = View.VISIBLE
        inColumn(modeBox) {
            val keyModes = VehicleController.supportedDriveModes()
            chipRow(
                "目标驾驶模式",
                keyModes.map { DriveMode.chipLabel(it) },
                driveModeIndex(keyModes, currentMode),
                height = SettingsOverlay.KEY_MODE_ROW_H,
                subtitle = "动作为「切换驾驶模式」时使用",
                subtitleMarked = false,
            ) { idx ->
                val from = currentMode
                val to = keyModes[idx]
                currentMode = to
                onMode(to)
                logSetting(
                    keyModeKey(label),
                    "$label·目标驾驶模式",
                    keyModeName(from),
                    keyModeName(to),
                    LogTags.KEYS,
                    "fromValue" to from,
                    "toValue" to to,
                )
            }
        }
    }

    chipRow(
        label,
        SettingsOverlay.KEY_ACTION_LABELS,
        SettingsOverlay.KEY_ACTION_VALUES.indexOf(currentAction).takeIf { it >= 0 } ?: 0,
        height = SettingsOverlay.KEY_ROW_H,
    ) { idx ->
        val from = currentAction
        val to = SettingsOverlay.KEY_ACTION_VALUES[idx]
        currentAction = to
        onAction(to)
        logSetting(
            keyActionKey(label),
            label,
            keyActionName(from),
            keyActionName(to),
            LogTags.KEYS,
            "fromValue" to from,
            "toValue" to to,
        )
        renderModeBox()
    }
    hostCol.addView(modeBox, LinearLayout.LayoutParams(-1, -2))
    renderModeBox()
}

private fun keyActionName(value: Int): String {
    val index = SettingsOverlay.KEY_ACTION_VALUES.indexOf(value)
    return if (index >= 0) SettingsOverlay.KEY_ACTION_LABELS[index] else value.toString()
}

private fun keyModeName(value: Int): String =
    if (DriveMode.normalizeModeId(value) != DriveMode.SELECTION_NONE) DriveMode.fullLabel(value) else value.toString()

private fun keyActionKey(label: String): String = when (label) {
    "单击" -> "voice_click_action"
    "双击" -> "voice_double_action"
    "长按" -> "voice_long_action"
    else -> "key_action_$label"
}

private fun keyModeKey(label: String): String = when (label) {
    "单击" -> "voice_click_mode"
    "双击" -> "voice_double_mode"
    "长按" -> "voice_long_mode"
    else -> "key_mode_$label"
}

private fun driveModeIndex(modes: IntArray, value: Int): Int {
    val norm = DriveMode.normalizeModeId(value)
    val index = modes.indexOf(norm)
    return if (index >= 0) index else 0
}
