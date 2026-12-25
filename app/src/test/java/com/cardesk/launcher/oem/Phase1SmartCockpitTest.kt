package com.cardesk.launcher.oem

import com.cardesk.launcher.core.media.ClusterLyricOverlay
import com.cardesk.launcher.core.media.ClusterLyricProjection
import com.cardesk.launcher.core.media.LyricCandidate
import com.cardesk.launcher.core.media.LyricCandidatePicker
import com.cardesk.launcher.core.media.LyricLine
import com.cardesk.launcher.core.media.LyricMatch
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.QqWebCircuitBreaker
import com.cardesk.launcher.core.media.ReversePodcastStateMachine
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.E03DriveModeController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Neon `v2.3.1 (4450)` Phase 1 四项核心特性纯 JVM 回归单测：
 * 1. 挂 `R` 档倒车「播客自动暂停 + 回 `D` 档稳定 1.5s 自动续播」状态机；
 * 2. 全液晶仪表盘「实时滚动歌词」换行投射与播客严格排除规则；
 * 3. E03 燃油车 4 档驾驶模式收敛（含 `0x22010140` 个性化）与底盘子项枚举映射；
 * 4. 极暗夜航硬件背光安全钳位与 `R` 档毫秒级安全退出判定。
 */
class Phase1SmartCockpitTest {

    private fun samplePodcast(playing: Boolean = true, title: String = "EP142 · 自动驾驶与座舱演进"): TrackInfo =
        TrackInfo(
            pkg = "com.android.bluetooth",
            title = title,
            artist = "科技早知道",
            durationMs = 42 * 60_000L,
            positionMs = 12 * 60_000L,
            playing = playing,
        )

    private fun sampleSong(
        playing: Boolean = true,
        title: String = "晴天",
        artist: String = "周杰伦",
    ): TrackInfo =
        TrackInfo(
            pkg = "com.tencent.qqmusiccar",
            title = title,
            artist = artist,
            durationMs = 269_000L,
            positionMs = 65_000L,
            playing = playing,
        )

    // ------------------------------------------------------------------ 1. 倒车播客自动暂停与续播

    @Test
    fun reversePodcast_pausesPlayingPodcastAndResumesAfterStableDGear() {
        val sm = ReversePodcastStateMachine(resumeStableDelayMs = 1_500L, pauseEchoGraceMs = 1_200L)
        val playingPod = samplePodcast(playing = true)

        // D 档正常行驶听播客 -> 无动作
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "D", ignitionOff = false, track = playingPod, nowMs = 1_000L),
        )
        assertFalse(sm.pausedByReverse)

        // 挂 R 档倒车 -> 立即暂停播客并记账
        assertEquals(
            ReversePodcastStateMachine.Action.PAUSE_PODCAST,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = playingPod, nowMs = 2_000L),
        )
        assertTrue(sm.pausedByReverse)

        val pausedPod = playingPod.copy(playing = false)

        // 多把揉库：R -> N -> D (仅停留 600ms) -> R，不应提前续播且应保留挂起态
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "N", ignitionOff = false, track = pausedPod, nowMs = 3_500L),
        )
        assertEquals(
            ReversePodcastStateMachine.Action.SCHEDULE_RESUME_IN_D,
            sm.onVehicleState(enabled = true, gearRaw = "D", ignitionOff = false, track = pausedPod, nowMs = 4_000L),
        )
        assertFalse(
            sm.onResumeTimerFired(enabled = true, currentGearRaw = "D", ignitionOff = false, track = pausedPod, nowMs = 4_600L),
        )
        assertEquals(
            ReversePodcastStateMachine.Action.CANCEL_PENDING_RESUME,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = pausedPod, nowMs = 4_600L),
        )
        assertTrue(sm.pausedByReverse)

        // 揉库完成：切入 D 档并稳定保持满 1,500ms -> 触发自动续播并清空挂起态
        assertEquals(
            ReversePodcastStateMachine.Action.SCHEDULE_RESUME_IN_D,
            sm.onVehicleState(enabled = true, gearRaw = "D", ignitionOff = false, track = pausedPod, nowMs = 6_000L),
        )
        assertTrue(
            sm.onResumeTimerFired(enabled = true, currentGearRaw = "D", ignitionOff = false, track = pausedPod, nowMs = 7_500L),
        )
        assertFalse(sm.pausedByReverse)
    }

    @Test
    fun reversePodcast_ignoresMusicAndManuallyPausedPodcast() {
        val sm = ReversePodcastStateMachine()

        // 1) 听音乐歌曲进 R 档 -> 绝不暂停
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = sampleSong(playing = true), nowMs = 1_000L),
        )
        assertFalse(sm.pausedByReverse)

        // 2) 进 R 档前播客本就处于用户手动暂停态 -> 进 R 再回 D 绝不自动起播
        sm.reset()
        val prePausedPod = samplePodcast(playing = false)
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "D", ignitionOff = false, track = prePausedPod, nowMs = 2_000L),
        )
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = prePausedPod, nowMs = 3_000L),
        )
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "D", ignitionOff = false, track = prePausedPod, nowMs = 5_000L),
        )
        assertFalse(sm.pausedByReverse)
    }

    @Test
    fun reversePodcast_clearsStateOnManualOverrideOrIgnitionOff() {
        val sm = ReversePodcastStateMachine(resumeStableDelayMs = 1_500L, pauseEchoGraceMs = 1_000L)
        val pod = samplePodcast(playing = true)

        assertEquals(
            ReversePodcastStateMachine.Action.PAUSE_PODCAST,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = pod, nowMs = 1_000L),
        )
        assertTrue(sm.pausedByReverse)

        // 用户在倒车暂停后手动按了播放 -> 取消挂起，且仍停留在 R 档期间绝不与用户抢控二次暂停
        assertEquals(
            ReversePodcastStateMachine.Action.CLEAR_STATE,
            sm.onMediaUpdated(pod.copy(playing = true), nowMs = 2_500L),
        )
        assertFalse(sm.pausedByReverse)
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = pod, nowMs = 3_000L),
        )

        // 切回 D 档正常行驶后再次挂 R 档倒车暂停，随后挂 P 档熄火下电 -> 立即清除挂起，防止次日冷启动误播
        assertEquals(
            ReversePodcastStateMachine.Action.NONE,
            sm.onVehicleState(enabled = true, gearRaw = "D", ignitionOff = false, track = pod, nowMs = 4_000L),
        )
        assertEquals(
            ReversePodcastStateMachine.Action.PAUSE_PODCAST,
            sm.onVehicleState(enabled = true, gearRaw = "R", ignitionOff = false, track = pod, nowMs = 5_000L),
        )
        assertTrue(sm.pausedByReverse)
        assertEquals(
            ReversePodcastStateMachine.Action.CLEAR_STATE,
            sm.onVehicleState(enabled = true, gearRaw = "P", ignitionOff = true, track = pod.copy(playing = false), nowMs = 7_000L),
        )
        assertFalse(sm.pausedByReverse)
    }

    // ------------------------------------------------------------------ 2. 仪表盘 6 字水平滑窗歌词与 7 字副标题投射

    @Test
    fun clusterLyric_projectsSixCharSlidingWindowsAndSevenCharCompactSubtitle() {
        val timeline = LyricTimeline(
            listOf(
                LyricLine(0L, "故事的小黄花"),
                LyricLine(4_200L, "从出生那年就飘着"),
                LyricLine(8_600L, "你那么爱她为什么不把她留下"),
            ),
        )
        val song = sampleSong(playing = true, title = "晴天", artist = "周杰伦")

        // <= 6 汉字短句：单窗口静态完整展示
        val shortPlan = ClusterLyricProjection.buildScrollPlan(
            enabled = true,
            track = song,
            timeline = timeline,
            lyricIndex = 0,
        )
        assertEquals(listOf("故事的小黄花"), shortPlan?.windows)
        assertEquals(emptyList<Long>(), shortPlan?.stepDelaysMs)

        // 8 汉字句（"从出生那年就飘着"）：切为 2 帧 6 字水平滑窗，每帧严格 <= 12 半角单位
        val step0 = ClusterLyricProjection.evaluate(
            enabled = true,
            track = song,
            timeline = timeline,
            lyricIndex = 1,
            windowStep = 0,
        )
        val step1 = ClusterLyricProjection.evaluate(
            enabled = true,
            track = song,
            timeline = timeline,
            lyricIndex = 1,
            windowStep = 1,
        )
        assertTrue(step0.active)
        assertEquals("com.tencent.qqmusiccar", step0.sourcePkg)
        assertEquals("从出生那年就", step0.primaryLine)
        assertEquals("生那年就飘着", step1.primaryLine)
        assertEquals("晴天·周杰伦", step0.secondaryLine)
        assertTrue(ClusterLyricProjection.visualUnits(step0.primaryLine) <= ClusterLyricProjection.MAX_PRIMARY_UNITS)
        assertTrue(ClusterLyricProjection.visualUnits(step1.primaryLine) <= ClusterLyricProjection.MAX_PRIMARY_UNITS)
        assertTrue(ClusterLyricProjection.visualUnits(step0.secondaryLine) <= ClusterLyricProjection.MAX_SECONDARY_UNITS)

        // 13 汉字长句水平滑窗序列覆盖首尾且每帧均不超 6 汉字预算
        val longWindows = ClusterLyricProjection.buildPrimaryScrollWindows("你那么爱她为什么不把她留下")
        assertTrue(longWindows.size >= 4)
        assertEquals("你那么爱她为", longWindows.first())
        assertEquals("么不把她留下", longWindows.last())
        assertTrue(longWindows.all { ClusterLyricProjection.visualUnits(it) <= ClusterLyricProjection.MAX_PRIMARY_UNITS })

        // 暂停态、开关关闭或占位提示词立即回退 INACTIVE（还原仪表原歌名+歌手）
        assertEquals(
            ClusterLyricOverlay.INACTIVE,
            ClusterLyricProjection.evaluate(enabled = true, track = song.copy(playing = false), timeline = timeline, lyricIndex = 1),
        )
        assertEquals(
            ClusterLyricOverlay.INACTIVE,
            ClusterLyricProjection.evaluate(enabled = false, track = song, timeline = timeline, lyricIndex = 1),
        )
        val placeholderTl = LyricTimeline(listOf(LyricLine(0L, MusicController.LYRIC_NONE)))
        assertEquals(
            ClusterLyricOverlay.INACTIVE,
            ClusterLyricProjection.evaluate(enabled = true, track = song, timeline = placeholderTl, lyricIndex = 0),
        )
    }

    @Test
    fun clusterLyric_strictlyExcludesPodcastsAndFitsSevenCharSubtitleBudget() {
        val timeline = LyricTimeline(listOf(LyricLine(0L, "播客单句字幕")))
        val pod = samplePodcast(playing = true)

        // 播客严格返回 INACTIVE，绝不覆盖仪表标题，也绝不显示「剩余 xx 分钟」
        val podOverlay = ClusterLyricProjection.evaluate(
            enabled = true,
            track = pod,
            timeline = timeline,
            lyricIndex = 0,
        )
        assertEquals(ClusterLyricOverlay.INACTIVE, podOverlay)
        assertFalse(podOverlay.secondaryLine.contains("剩余"))

        // 副行格式化：7 字预算（"百年孤寂·王菲" 完整合排；超长曲目按句平缓轮换且严格 <= 14 单位）
        assertEquals("百年孤寂·王菲", ClusterLyricProjection.formatSubtitle("百年孤寂", "王菲"))
        assertEquals("晴天", ClusterLyricProjection.formatSubtitle("晴天", "Not Provided"))
        assertEquals("晴天·周杰伦", ClusterLyricProjection.formatSubtitle("晴天 - 周杰伦", "周杰伦"))
        val alt0 = ClusterLyricProjection.formatSubtitle("你那么爱她", "李圣杰/林隆璇", lyricIndex = 0)
        val alt2 = ClusterLyricProjection.formatSubtitle("你那么爱她", "李圣杰/林隆璇", lyricIndex = 2)
        assertEquals("你那么爱她", alt0)
        assertEquals("李圣杰/林隆璇", alt2)
        assertTrue(ClusterLyricProjection.visualUnits(alt2) <= ClusterLyricProjection.MAX_SECONDARY_UNITS)
    }

    @Test
    fun bluetoothLyrics_matchesReversedDuetArtistsAndAlignsRolePrefixedLiveLine() {
        // 1) 双歌手顺序颠倒（"李圣杰/林隆璇" vs "林隆璇、李圣杰"）必须判为完全一致 tier=2 (+70 分)，优先于单人翻唱版
        assertEquals(
            LyricCandidatePicker.ARTIST_EXACT,
            LyricCandidatePicker.artistTier("李圣杰/林隆璇", "林隆璇、李圣杰"),
        )
        val picked = LyricCandidatePicker.pickBest(
            wantTitle = "你那么爱她",
            wantArtist = "李圣杰/林隆璇",
            wantDurationMs = 266_000L,
            candidates = listOf(
                LyricCandidate("你那么爱她", "李圣杰", 266_000L, "solo_cover"),
                LyricCandidate("你那么爱她", "林隆璇、李圣杰", 266_000L, "authentic_duet"),
            ),
        )
        assertEquals("authentic_duet", picked?.payload)

        // 2) 蓝牙 AVRCP 对唱角色前缀（"李：你那么爱她"）剥离 + 顶部演职员表 >6 行偏移时的 ±18 行精确重锚
        val lines = listOf(
            LyricLine(0L, "你那么爱她 - 林隆璇/李圣杰"),
            LyricLine(1_000L, "词：林隆璇"),
            LyricLine(2_000L, "曲：林隆璇"),
            LyricLine(3_000L, "编曲：洪敬尧"),
            LyricLine(4_000L, "制作人：林隆璇"),
            LyricLine(5_000L, "吉他：倪方来"),
            LyricLine(6_000L, "和声：林隆璇"),
            LyricLine(7_000L, "混音：林正忠"),
            LyricLine(8_000L, "录音室：白金录音室"),
            LyricLine(18_000L, "直到爱消失你才懂得"),
            LyricLine(23_000L, "去珍惜身边每个 美好风景"),
            LyricLine(29_000L, "你那么爱她"),
        )
        val tl = LyricTimeline(lines)
        assertEquals("曲林隆璇", LyricMatch.normalizeLyricSentence("曲：林隆璇"))
        assertEquals("你那么爱她", LyricMatch.normalizeLyricSentence("李：你那么爱她"))
        assertEquals(11, tl.alignLiveIndex(rawIndex = 2, live = "李：你那么爱她", prevIndex = 1, seekedBackward = false))

        // 3) QQ 网页接口连续超时 2 次后触发 10 分钟快速熔断，成功后立即复位
        QqWebCircuitBreaker.recordSuccess()
        assertFalse(QqWebCircuitBreaker.isOpen(100_000L))
        assertFalse(QqWebCircuitBreaker.recordFailure(100_000L))
        assertTrue(QqWebCircuitBreaker.recordFailure(101_000L))
        assertTrue(QqWebCircuitBreaker.isOpen(200_000L))
        QqWebCircuitBreaker.recordSuccess()
        assertFalse(QqWebCircuitBreaker.isOpen(200_000L))
    }

    // ------------------------------------------------------------------ 3. E03 驾驶模式 4 档收敛与个性化子项

    @Test
    fun e03DriveMode_filtersBogusFirmwareModesToFourCanonicalFuelModes() {
        // 模拟 E03 实车 getSupportedFunctionValue 返回的 11 项混杂列表（乱序 + PHEV/越野/混动 + 253 错误哨兵）
        val rawFromE03Firmware = intArrayOf(
            DriveMode.READ_ERROR,
            DriveMode.SELECTION_SNOW,
            DriveMode.SELECTION_CUSTOM, // 0x22010140 = 570491200
            DriveMode.SELECTION_PHEV,
            DriveMode.SELECTION_SPORT, // 0x22010103 = 570491139
            DriveMode.SELECTION_HYBRID,
            DriveMode.SELECTION_COMFORT, // 0x22010102 = 570491138
            DriveMode.SELECTION_OFFROAD,
            DriveMode.SELECTION_ECO, // 0x22010101 = 570491137
        )
        val converged = E03DriveModeController.resolveE03FuelModes(rawFromE03Firmware)
        assertArrayEquals(
            intArrayOf(
                0x22010101,
                0x22010102,
                0x22010103,
                0x22010140,
            ),
            converged,
        )

        // 个性化子项功能号与枚举回读映射核验
        assertEquals(E03DriveModeController.PropulsionLevel.SPORT, E03DriveModeController.PropulsionLevel.fromRaw(0x22030103))
        assertEquals(E03DriveModeController.SteeringFeel.LIGHT, E03DriveModeController.SteeringFeel.fromRaw(0x22030901))
        assertEquals(E03DriveModeController.SteeringFeel.HEAVY, E03DriveModeController.SteeringFeel.fromRaw(0x20070803))
        assertEquals(E03DriveModeController.ClimateStrategy.ECO, E03DriveModeController.ClimateStrategy.fromRaw(0x22030A02))
    }

    // ------------------------------------------------------------------ 4. 极暗夜航背光钳位与 R 档安全唤醒

    @Test
    fun nightCruise_backlightClampingAndReverseGearImmediateExit() {
        // 正常从背光 65 压暗至硬件上报最低值 5
        assertEquals(5, NightCruiseBacklightPolicy.computeDimTarget(current = 65, minReported = 5, maxReported = 100))
        // 硬件最低值上报 0 或错误哨兵 253 时，安全钳位为 >= 1，绝不写 0
        assertEquals(1, NightCruiseBacklightPolicy.computeDimTarget(current = 50, minReported = 0, maxReported = 100))
        assertEquals(1, NightCruiseBacklightPolicy.computeDimTarget(current = 50, minReported = DriveMode.READ_ERROR, maxReported = 100))
        // 当前亮度已低于上报最低值时，保持原值不反向提亮
        assertEquals(3, NightCruiseBacklightPolicy.computeDimTarget(current = 3, minReported = 5, maxReported = 100))

        // 挂 R 档立即安全退出判定
        assertTrue(NightCruiseBacklightPolicy.shouldExitOnGear("R"))
        assertTrue(NightCruiseBacklightPolicy.shouldExitOnGear(" r "))
        assertFalse(NightCruiseBacklightPolicy.shouldExitOnGear("D"))
        assertFalse(NightCruiseBacklightPolicy.shouldExitOnGear("P"))
    }
}
