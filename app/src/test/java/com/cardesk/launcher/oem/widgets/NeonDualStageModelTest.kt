package com.cardesk.launcher.oem.widgets

import com.cardesk.launcher.core.SafeProxy
import com.cardesk.launcher.core.WindowOffAlert
import com.cardesk.launcher.core.car3d.Car3dAssets
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.HarmanAudioController
import com.cardesk.launcher.vehicle.WindowState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeonDualStageModelTest {

    @Test
    fun `three curated themes resolve defaults and migrate legacy ids cleanly`() {
        assertEquals(3, OemColorTheme.values().size)
        assertEquals(OemColorTheme.VOLT, OemColorTheme.fromId(null))
        assertEquals(OemColorTheme.VOLT, OemColorTheme.fromId(""))
        assertEquals(OemColorTheme.VOLT, OemColorTheme.fromId("volt"))
        assertEquals(0xFF2EE66B.toInt(), OemColorTheme.VOLT.swatchNight)

        assertEquals(OemColorTheme.AMBER, OemColorTheme.fromId("amber"))
        assertEquals(OemColorTheme.AMBER, OemColorTheme.fromId("warm"))
        assertEquals(OemColorTheme.AMBER, OemColorTheme.fromId("ember"))
        assertEquals(0xFFF5B731.toInt(), OemColorTheme.AMBER.swatchNight)

        assertEquals(OemColorTheme.GLACIER, OemColorTheme.fromId("glacier"))
        assertEquals(OemColorTheme.GLACIER, OemColorTheme.fromId("cobalt"))
        assertEquals(OemColorTheme.GLACIER, OemColorTheme.fromId("muse"))
        assertEquals(0xFF38BDF8.toInt(), OemColorTheme.GLACIER.swatchNight)
    }

    @Test
    fun `remaining podcast duration never outputs duplicate elapsed text`() {
        // 3h13m51s total - 28m15s elapsed = 2h45m36s remaining -> 剩余 2 小时 45 分 (rounded nearest min = 2h46m or 2h45m)
        val totalMs = (3 * 3600 + 13 * 60 + 51) * 1000L
        val posMs = (28 * 60 + 30) * 1000L
        val summary = NeonDualStageModel.formatRemainingDuration(posMs, totalMs, playing = true)
        assertEquals("剩余 2 小时 45 分", summary)
        assertFalse(summary.contains("已收听"))
        assertFalse(summary.contains("已播"))

        val shortRemain = NeonDualStageModel.formatRemainingDuration(10 * 60_000L, 28 * 60_000L, playing = true)
        assertEquals("剩余 18 分钟", shortRemain)

        val streamNoDur = NeonDualStageModel.formatRemainingDuration(45_000L, 0L, playing = true)
        assertFalse(streamNoDur.contains("已收听"))
    }

    @Test
    fun `tire pressure micro alerts distinguish normal warn-low and critical-low without noise`() {
        assertEquals(NeonDualStageModel.TireAlertLevel.NORMAL, NeonDualStageModel.evaluateTireAlert(238f))
        assertEquals("左前", NeonDualStageModel.tireMicroLabel("左前", NeonDualStageModel.TireAlertLevel.NORMAL))

        val warnLow = NeonDualStageModel.evaluateTireAlert(192f)
        assertEquals(NeonDualStageModel.TireAlertLevel.WARN_LOW, warnLow)
        assertEquals("● 左后 · 偏低", NeonDualStageModel.tireMicroLabel("左后", warnLow))

        val critLow = NeonDualStageModel.evaluateTireAlert(168f)
        assertEquals(NeonDualStageModel.TireAlertLevel.CRITICAL_LOW, critLow)
        assertEquals("● 右后 · 低压", NeonDualStageModel.tireMicroLabel("右后", critLow))
    }

    @Test
    fun `remaining fuel alert thresholds flag 8L amber and 4L coral red`() {
        assertEquals(NeonDualStageModel.FuelAlertLevel.NORMAL, NeonDualStageModel.evaluateFuelAlert(15.9f, 31))
        assertEquals(NeonDualStageModel.FuelAlertLevel.LOW, NeonDualStageModel.evaluateFuelAlert(7.4f, 14))
        assertEquals(NeonDualStageModel.FuelAlertLevel.CRITICAL, NeonDualStageModel.evaluateFuelAlert(3.6f, 7))
        assertEquals("15.9" to "L", NeonDualStageModel.formatFuelValue(15.9f, 31))
    }

    @Test
    fun `open windows are hidden while driving and shown in amber only when engine off`() {
        // 行驶中（D 挡 / 车速 > 0 / IGNITION_DRIVING）：开窗通风完全静默
        assertFalse(
            NeonDualStageModel.shouldDisplayOpenWindowsOnCar(
                ignitionState = AdaptapiSensors.IGNITION_DRIVING,
                speedKmh = 68,
                gear = "D",
            ),
        )
        assertFalse(
            NeonDualStageModel.shouldDisplayOpenWindowsOnCar(
                ignitionState = AdaptapiSensors.IGNITION_ACTIVE,
                speedKmh = 0,
                gear = "P",
            ),
        )
        assertNull(
            NeonDualStageModel.buildCarModelAlertCaption(
                doorsClosed = listOf(true, true, true, true),
                hoodClosed = true,
                trunkClosed = true,
                windowsOpen = booleanArrayOf(true, false, true, false),
                showOpenWindows = false,
            ),
        )

        // 熄火驻车态（IGNITION_CONVENIENCE / INACTIVE / ABANDON）：黄色提醒单窗与多窗未关
        assertTrue(
            NeonDualStageModel.shouldDisplayOpenWindowsOnCar(
                ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE,
                speedKmh = 0,
                gear = "P",
            ),
        )
        val singleWin = NeonDualStageModel.buildCarModelAlertCaption(
            doorsClosed = listOf(true, true, true, true),
            hoodClosed = true,
            trunkClosed = true,
            windowsOpen = booleanArrayOf(false, false, true, false),
            showOpenWindows = true,
        )
        assertEquals("左后车窗未关", singleWin?.text)
        assertEquals(false, singleWin?.isDanger)

        val multiWin = NeonDualStageModel.buildCarModelAlertCaption(
            doorsClosed = listOf(true, true, true, true),
            hoodClosed = true,
            trunkClosed = true,
            windowsOpen = booleanArrayOf(true, true, false, false),
            showOpenWindows = true,
        )
        assertEquals("主驾 · 副驾车窗未关", multiWin?.text)
        assertEquals(false, multiWin?.isDanger)

        // 车门/后备箱开启：全时段高优红色空间文案
        val multiDoor = NeonDualStageModel.buildCarModelAlertCaption(
            doorsClosed = listOf(false, true, true, false),
            hoodClosed = true,
            trunkClosed = false,
            windowsOpen = booleanArrayOf(true, false, false, false),
            showOpenWindows = true,
        )
        assertEquals("主驾 · 右后门 · 后备箱未关", multiDoor?.text)
        assertEquals(true, multiDoor?.isDanger)
    }

    @Test
    fun `temperature prefers live weather and falls back to hardware AmbTIndcd offline`() {
        assertEquals(7, NeonDualStageModel.resolveDisplayTemperature(networkTemp = 7, hardwareAmbientTemp = 9.2f))
        assertEquals(9, NeonDualStageModel.resolveDisplayTemperature(networkTemp = null, hardwareAmbientTemp = 9.2f))
        assertNull(NeonDualStageModel.resolveDisplayTemperature(networkTemp = null, hardwareAmbientTemp = Float.NaN))
        val track = TrackInfo(
            title = "134. 甘肃往事：留在时间缝隙里的十一人",
            artist = "霓达播客",
            album = "",
            playing = true,
            pkg = "com.android.bluetooth",
        )
        assertEquals("霓达播客", NeonDualStageModel.formatTrackEyebrow(track, true, "QQ音乐"))
        assertEquals(35, com.cardesk.launcher.vehicle.CarSignalMath.speedKmhFromVehSpdRaw(0x9cc))
        assertEquals(35, com.cardesk.launcher.vehicle.CarSignalMath.speedKmhFromSensorMs(9.80628f))
    }

    @Test
    fun `car3d asset sample size downsamples 480p base image to 240p for screen 1 slot`() {
        assertEquals(2, Car3dAssets.chooseSampleSize(232))
        assertEquals(2, Car3dAssets.chooseSampleSize(240))
        assertEquals(2, Car3dAssets.chooseSampleSize(121))
        assertEquals(4, Car3dAssets.chooseSampleSize(120))
        assertEquals(1, Car3dAssets.chooseSampleSize(241))
        assertEquals(1, Car3dAssets.chooseSampleSize(480))
    }

    private interface VendorDummyCallback {
        fun onBoolEvent(code: Int): Boolean
        fun onIntEvent(): Int
        fun onVoidCrash()
    }

    @Test
    fun `safe proxy prevents primitive unboxing NPE and traps Error and RuntimeException`() {
        val proxy = SafeProxy.create(VendorDummyCallback::class.java) { method, _ ->
            if (method.name == "onVoidCrash") {
                throw NoSuchMethodError("simulated vendor firmware linkage mismatch")
            }
            null
        } as VendorDummyCallback

        // Object.equals / hashCode / toString must never unbox null
        assertTrue(proxy == proxy)
        assertFalse(proxy.equals("other"))
        assertTrue(proxy.hashCode() != 0 || proxy.toString().contains("SafeProxy"))

        // Null return on primitive methods must safely fall back to false / 0 instead of throwing NPE
        assertFalse(proxy.onBoolEvent(42))
        assertEquals(0, proxy.onIntEvent())

        // Even LinkageError / NoSuchMethodError from vendor HAL callbacks must not escape
        proxy.onVoidCrash()
    }

    @Test
    fun `harman acoustic auto-link switches between podcast vocal and harman surround accurately`() {
        val podcastTrack = TrackInfo(
            title = "134. 甘肃往事：留在时间缝隙里的十一人",
            artist = "霓达播客",
            album = "",
            durationMs = 74 * 60_000L,
            playing = true,
            pkg = "com.android.bluetooth",
        )
        assertEquals(
            HarmanAudioController.AcousticScene.PODCAST_VOCAL,
            HarmanAudioController.decideAutoScene(autoLinkEnabled = true, isBluetoothSlot = true, track = podcastTrack),
        )

        // 蓝牙无总时长流式播客 / 待机槽位：默认进入人声清晰模式
        val streamPodcast = TrackInfo(
            title = "早间商业快讯",
            artist = "小宇宙",
            durationMs = 0L,
            playing = true,
            pkg = "com.android.bluetooth",
        )
        assertEquals(
            HarmanAudioController.AcousticScene.PODCAST_VOCAL,
            HarmanAudioController.decideAutoScene(autoLinkEnabled = true, isBluetoothSlot = true, track = streamPodcast),
        )

        // 蓝牙播放常规 3 分半流行歌曲且无播客特征：保持哈曼音乐环绕
        val btPopSong = TrackInfo(
            title = "晴天",
            artist = "周杰伦",
            album = "叶惠美",
            durationMs = 269_000L,
            playing = true,
            pkg = "com.android.bluetooth",
        )
        assertEquals(
            HarmanAudioController.AcousticScene.HARMAN_MUSIC,
            HarmanAudioController.decideAutoScene(autoLinkEnabled = true, isBluetoothSlot = true, track = btPopSong),
        )

        // 切回车机 QQ 音乐槽位：立即恢复哈曼 Clari-Fi + Logic 7 环绕
        val carMusicTrack = TrackInfo(
            title = "一路向北",
            artist = "周杰伦",
            durationMs = 295_000L,
            playing = true,
            pkg = "com.tencent.qqmusiccar",
        )
        assertEquals(
            HarmanAudioController.AcousticScene.HARMAN_MUSIC,
            HarmanAudioController.decideAutoScene(autoLinkEnabled = true, isBluetoothSlot = false, track = carMusicTrack),
        )

        // 关闭智能联动开关：返回 null，绝不覆盖用户手动调音
        assertNull(
            HarmanAudioController.decideAutoScene(autoLinkEnabled = false, isBluetoothSlot = true, track = podcastTrack),
        )
    }

    @Test
    fun `sunroof joins engine-off window alert state machine and idle pause value is never misread as open`() {
        // E03 固件陷阱防护：PA_Speech_RoofCtrl 空闲初值映射为 0x21030101 (WINDOW_PAUSE)，绝不可误判为天窗未关
        assertNull(WindowState.interpretRoofFunctionValue(0x21030101))
        assertNull(WindowState.interpretRoofFunctionValue(null))
        assertEquals(false, WindowState.interpretRoofFunctionValue(0))
        assertEquals(true, WindowState.interpretRoofFunctionValue(1))
        assertEquals(true, WindowState.interpretRoofFunctionValue(0x21030102))

        // 车模底部空间文案（熄火态）
        val roofOnlyCaption = NeonDualStageModel.buildCarModelAlertCaption(
            doorsClosed = listOf(true, true, true, true),
            hoodClosed = true,
            trunkClosed = true,
            windowsOpen = booleanArrayOf(false, false, false, false),
            showOpenWindows = true,
            sunroofOpen = true,
        )
        assertEquals("天窗未关", roofOnlyCaption?.text)
        assertEquals(false, roofOnlyCaption?.isDanger)

        val allFourPlusRoofCaption = NeonDualStageModel.buildCarModelAlertCaption(
            doorsClosed = listOf(true, true, true, true),
            hoodClosed = true,
            trunkClosed = true,
            windowsOpen = booleanArrayOf(true, true, true, true),
            showOpenWindows = true,
            sunroofOpen = true,
        )
        assertEquals("四窗 · 天窗未关", allFourPlusRoofCaption?.text)

        // 熄火未关窗弹窗状态机：四窗全关但天窗未关 -> 熄火时精准触发「熄火提醒 · 天窗未关」
        val tracker = WindowOffAlert.Tracker()
        val drivingDecision = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_DRIVING,
            windowsOpen = booleanArrayOf(false, false, false, false),
            windowsAllClosed = true,
            sunroofOpen = true,
        )
        assertTrue(drivingDecision is WindowOffAlert.Decision.Dismiss)

        val offDecision = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(false, false, false, false),
            windowsAllClosed = true,
            sunroofOpen = true,
        )
        assertTrue(offDecision is WindowOffAlert.Decision.Show)
        val show = offDecision as WindowOffAlert.Decision.Show
        assertEquals(listOf("天窗"), show.openLabels)
        assertEquals("熄火提醒 · 天窗未关", WindowOffAlert.title(show.openLabels))

        // 一键关窗完成（天窗与四窗均闭合）后自动消警
        val closedDecision = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(false, false, false, false),
            windowsAllClosed = true,
            sunroofOpen = false,
        )
        assertTrue(closedDecision is WindowOffAlert.Decision.Dismiss)
    }

    @Test
    fun `cover corner easter egg activates strictly on Dec 24 through Dec 27 and auto-hides afterwards`() {
        assertNull(OemCoverEasterEgg.resolveActiveEgg(month1Based = 12, dayOfMonth = 23))
        for (day in 24..27) {
            assertEquals(
                OemCoverEasterEgg.EggKind.CHRISTMAS_SANTA_HAT,
                OemCoverEasterEgg.resolveActiveEgg(month1Based = 12, dayOfMonth = day),
            )
        }
        assertNull(OemCoverEasterEgg.resolveActiveEgg(month1Based = 12, dayOfMonth = 28))
        assertNull(OemCoverEasterEgg.resolveActiveEgg(month1Based = 11, dayOfMonth = 25))
        assertNull(OemCoverEasterEgg.resolveActiveEgg(month1Based = 1, dayOfMonth = 1))
    }

    @Test
    fun `drive mode header wiper safety interlock and E03 0x8302 four-door parser work accurately`() {
        assertEquals(
            "舒适模式",
            NeonDualStageModel.formatDriveModeHeader(com.cardesk.launcher.vehicle.DriveMode.SELECTION_COMFORT, "舒适"),
        )
        assertEquals(
            "运动模式",
            NeonDualStageModel.formatDriveModeHeader(com.cardesk.launcher.vehicle.DriveMode.SELECTION_SPORT, "运动"),
        )
        assertEquals(
            "经济模式",
            NeonDualStageModel.formatDriveModeHeader(com.cardesk.launcher.vehicle.DriveMode.SELECTION_ECO_PHEV, "经济PHEV"),
        )
        assertEquals(
            "个性化",
            NeonDualStageModel.formatDriveModeHeader(com.cardesk.launcher.vehicle.DriveMode.SELECTION_CUSTOM, "个性"),
        )
        assertNull(NeonDualStageModel.formatDriveModeHeader(253, "待命"))
        assertNull(NeonDualStageModel.formatDriveModeHeader(null, null))
        assertTrue(NeonDualStageModel.isSportDriveMode(com.cardesk.launcher.vehicle.DriveMode.SELECTION_SPORT, "运动"))
        assertFalse(NeonDualStageModel.isSportDriveMode(com.cardesk.launcher.vehicle.DriveMode.SELECTION_COMFORT, "舒适"))

        // 雨刮维修模式驻车联锁
        assertTrue(NeonDualStageModel.isWiperServiceAllowed(speedKmh = 0, gear = "P"))
        assertFalse(NeonDualStageModel.isWiperServiceAllowed(speedKmh = 12, gear = "P"))
        assertFalse(NeonDualStageModel.isWiperServiceAllowed(speedKmh = 0, gear = "D"))
        assertFalse(NeonDualStageModel.isWiperServiceAllowed(speedKmh = 0, gear = "R"))

        // 熄火断电升窗安全锁识别
        assertTrue(com.cardesk.launcher.vehicle.OemWindowController.isIgnitionOffPowerLocked(AdaptapiSensors.IGNITION_INACTIVE))
        assertTrue(com.cardesk.launcher.vehicle.OemWindowController.isIgnitionOffPowerLocked(AdaptapiSensors.IGNITION_CONVENIENCE))
        assertFalse(com.cardesk.launcher.vehicle.OemWindowController.isIgnitionOffPowerLocked(AdaptapiSensors.IGNITION_DRIVING))
        assertFalse(com.cardesk.launcher.vehicle.OemWindowController.isIgnitionOffPowerLocked(AdaptapiSensors.IGNITION_ACTIVE))

        // E03 PA_McuLog_Panic (0x8302) 含 Protobuf 前缀字节的四门与机盖开闭解析（Byte6=FL, Byte8=FR, Byte5=RL, Byte7=RR）
        com.cardesk.launcher.vehicle.CarBodySignals.invalidate()
        val protoPayload = byteArrayOf(0x0A, 0x2A, 0x10, 0x01) +
            "MCU:VPAVM_Byte6=2,VPAVM_Byte8=1,VPAVM_Byte5=1,VPAVM_Byte7=2,VF:DBG:HoodSts:2\n"
                .toByteArray(Charsets.ISO_8859_1)
        assertTrue(com.cardesk.launcher.vehicle.CarBodySignals.onE03McuLogPayload(protoPayload))
        val parsed = com.cardesk.launcher.vehicle.CarBodySignals.readE03McuBodyOverlay()
        // true=关, false=开 -> 主驾关(true), 副驾开(false), 左后开(false), 右后关(true), 前机盖关(true)
        assertEquals(listOf(true, false, false, true, true), parsed)
        com.cardesk.launcher.vehicle.CarBodySignals.invalidate()
    }
}
