package com.cardesk.launcher.core

import com.cardesk.launcher.core.media.MediaText
import com.cardesk.launcher.core.media.PodcastDetector
import com.cardesk.launcher.core.media.SessionCandidate
import com.cardesk.launcher.core.media.SessionChooser
import com.cardesk.launcher.oem.widgets.OemColorTheme
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.vehicle.AdaptapiSensors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NeonPolishFourFeaturesTest {

    // ------------------------------------------------------------------ 1. 播客 / 有声书识别与排版

    @Test
    fun `podcast detector recognizes real E03 bluetooth podcast episodes even when AVRCP omits duration`() {
        // 实车快照：蓝牙 AVRCP 部分帧漏传歌手与总时长（durationMs = 0, artist = ""）
        assertTrue(
            PodcastDetector.isPodcastOrSpoken(
                title = "134. 甘肃往事：留在时间缝隙里的十一人",
                artist = "",
                album = "",
                durationMs = 0L,
                pkg = "com.android.bluetooth",
            ),
        )
        // 完整元数据帧（霓达播客 · 193 分 51 秒）
        assertTrue(
            PodcastDetector.isPodcastOrSpoken(
                title = "134. 甘肃往事：留在时间缝隙里的十一人",
                artist = "霓达播客",
                album = "",
                durationMs = 11_631_000L,
                pkg = "com.android.bluetooth",
            ),
        )
        // 期数/章节/长时长特征
        assertTrue(PodcastDetector.isPodcastOrSpoken("EP42 | 城市夜归人", "", "", 0L, "com.android.bluetooth"))
        assertTrue(PodcastDetector.isPodcastOrSpoken("第18期 聊聊冬季用车", "", "", 0L, "com.android.bluetooth"))
        assertTrue(PodcastDetector.isPodcastOrSpoken("第三章 风起陇西", "有声小说", "", 0L, "com.android.bluetooth"))
        assertTrue(PodcastDetector.isPodcastOrSpoken("普通标题长访谈", "某嘉宾", "", 18L * 60_000L, "com.android.bluetooth"))

        // 常规流行歌曲（含纯数字歌名）绝不能误判为播客
        assertFalse(
            PodcastDetector.isPodcastOrSpoken(
                title = "人生路漫漫",
                artist = "白小白",
                album = "人生路漫漫",
                durationMs = 235_000L,
                pkg = "com.tencent.qqmusiccar",
            ),
        )
        assertFalse(PodcastDetector.isPodcastOrSpoken("1973", "James Blunt", "", 240_000L, "com.android.bluetooth"))
        assertFalse(PodcastDetector.isPodcastOrSpoken("七里香", "周杰伦", "七里香", 299_000L, "com.tencent.qqmusiccar"))
        assertFalse(PodcastDetector.isPodcastOrSpoken("Not Provided", "", "", 0L, "com.android.bluetooth"))
    }

    @Test
    fun `podcast headline splitter and progress summary format cleanly for cockpit stage`() {
        val (head, sub) = PodcastDetector.splitEpisodeHeadline("134. 甘肃往事：留在时间缝隙里的十一人")
        assertEquals("134. 甘肃往事", head)
        assertEquals("留在时间缝隙里的十一人", sub)

        assertEquals("播客 · 霓达播客", PodcastDetector.showBadge("霓达播客", "纪实专题", "蓝牙音乐"))
        assertEquals("有声节目 · 罪案纪实", PodcastDetector.showBadge("", "罪案纪实", "蓝牙音乐"))

        val summary = PodcastDetector.progressSummary(
            positionMs = 610_501L,
            durationMs = 11_631_000L,
            playing = true,
        )
        assertEquals("已播 10:10  ·  还剩 184 分钟（共 194 分钟）", summary)
        assertEquals("3:13:51", PodcastDetector.formatClock(11_631_000L))
        assertEquals("10:10", PodcastDetector.formatClock(610_501L))
    }

    // ------------------------------------------------------------------ 2. 多音源同时存活优先级规则闭环

    @Test
    fun `multi-source chooser allows newly audible source to preempt paused locked source while holding standby lock when idle`() {
        val qqPaused = SessionCandidate(
            pkg = "com.tencent.qqmusiccar",
            playing = false,
            active = false,
            audible = false,
            hasMetadata = true,
            updatedAt = 1_000L,
            title = "人生路漫漫",
            tokenKey = "qq#1",
        )
        val btPaused = SessionCandidate(
            pkg = "com.android.bluetooth",
            playing = false,
            active = false,
            audible = false,
            hasMetadata = true,
            updatedAt = 2_000L,
            title = "134. 甘肃往事：留在时间缝隙里的十一人",
            tokenKey = "bt#1",
        )

        // 规则 A（智能待命）：双源都暂停时，锁定在谁就稳稳停在谁，后连上的暂停态蓝牙绝不抢走 QQ 音乐，反之亦然
        val standbyQq = SessionChooser.choose(
            candidates = listOf(qqPaused, btPaused),
            lockedPkg = "com.tencent.qqmusiccar",
            now = 3_000L,
        )
        assertEquals("com.tencent.qqmusiccar", standbyQq?.pkg)

        val standbyBt = SessionChooser.choose(
            candidates = listOf(qqPaused, btPaused),
            lockedPkg = "com.android.bluetooth",
            now = 3_000L,
        )
        assertEquals("com.android.bluetooth", standbyBt?.pkg)

        // 规则 B（后出声抢占）：即便此前锁在暂停的 QQ 音乐上，手机端一旦点播蓝牙播客（audible=true），蓝牙立即胜出
        val btPlaying = btPaused.copy(playing = true, active = true, audible = true, updatedAt = 4_000L)
        val preemptToBt = SessionChooser.choose(
            candidates = listOf(qqPaused, btPlaying),
            lockedPkg = "com.tencent.qqmusiccar",
            now = 4_100L,
        )
        assertEquals("com.android.bluetooth", preemptToBt?.pkg)

        // 反之：此前锁在暂停的蓝牙上，车机打开 QQ 音乐开播（audible=true），QQ 音乐立即胜出
        val qqPlaying = qqPaused.copy(playing = true, active = true, audible = true, updatedAt = 5_000L)
        val preemptToQq = SessionChooser.choose(
            candidates = listOf(qqPlaying, btPaused),
            lockedPkg = "com.android.bluetooth",
            now = 5_100L,
        )
        assertEquals("com.tencent.qqmusiccar", preemptToQq?.pkg)

        // 规则 C（短暂双源重叠时后出声者胜出）：未锁包或同级竞争时，updatedAt 更新的出声音源胜出
        val newerBtPlaying = btPlaying.copy(updatedAt = 6_500L)
        val overlapPick = SessionChooser.choose(
            candidates = listOf(qqPlaying, newerBtPlaying),
            lockedPkg = null,
            now = 6_600L,
            lastMusicPkg = "com.tencent.qqmusiccar",
        )
        assertEquals("com.android.bluetooth", overlapPick?.pkg)
    }

    // ------------------------------------------------------------------ 3. 熄火未关窗提醒状态机

    @Test
    fun `window off alert ignores cold-boot unknown or pre-drive state and alerts cleanly on engine off`() {
        val tracker = WindowOffAlert.Tracker()

        // 1. 清晨刚拉门上车、尚未点火上电（已熄火态）：即使昨晚留了缝，上车瞬间不误弹离车提醒
        val morningEntry = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(true, false, false, false),
            windowsAllClosed = false,
            doorsClosed = listOf(false, true, true, true),
        )
        assertEquals(WindowOffAlert.Decision.Dismiss, morningEntry)

        // 2. 点火行驶中开窗透气：正常行驶不弹窗打扰，同时自动完成驻车监测武装
        val drivingOpen = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_DRIVING,
            windowsOpen = booleanArrayOf(true, false, false, true),
            windowsAllClosed = false,
            doorsClosed = listOf(true, true, true, true),
        )
        assertEquals(WindowOffAlert.Decision.Dismiss, drivingOpen)

        // 3. 到达目的地挂 P 挡按下熄火键（行驶中 -> 已熄火），左前与右后窗未关 → 立即触发弹窗！
        val engineOffShow = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(true, false, false, true),
            windowsAllClosed = false,
            doorsClosed = listOf(true, true, true, true),
        )
        assertTrue(engineOffShow is WindowOffAlert.Decision.Show)
        val show = engineOffShow as WindowOffAlert.Decision.Show
        assertEquals(listOf("左前车窗", "右后车窗"), show.openLabels)
        assertEquals("熄火提醒 · 2 扇车窗未关", WindowOffAlert.title(show.openLabels))

        // 4. 用户点「忽略」后，同一次熄火周期内不再重复弹窗骚扰
        tracker.markDismissed(show.signature)
        val afterIgnore = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(true, false, false, true),
            windowsAllClosed = false,
            doorsClosed = listOf(false, true, true, true),
        )
        assertEquals(WindowOffAlert.Decision.Suppressed, afterIgnore)

        // 5. 下次重新点火行驶再熄火时，忽略锁自动解除，再次忠实提醒
        tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_DRIVING,
            windowsOpen = booleanArrayOf(false, true, false, false),
            windowsAllClosed = false,
        )
        val nextDriveOff = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(false, true, false, false),
            windowsAllClosed = false,
        )
        assertTrue(nextDriveOff is WindowOffAlert.Decision.Show)
        assertEquals(listOf("右前车窗"), (nextDriveOff as WindowOffAlert.Decision.Show).openLabels)

        // 6. 点按「一键关窗」四窗升起全关后，立即自动消警撤窗
        val allClosed = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = booleanArrayOf(false, false, false, false),
            windowsAllClosed = true,
        )
        assertEquals(WindowOffAlert.Decision.Dismiss, allClosed)
    }

    @Test
    fun `window off alert strictly obeys null is not open and supports convenience exit on driver door open`() {
        val tracker = WindowOffAlert.Tracker()
        // 上电武装
        tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_ACTIVE,
            windowsOpen = null,
            windowsAllClosed = null,
        )
        // 熄火瞬间车窗信号为 null（读不到）→ 绝不误报
        val nullSignal = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_INACTIVE,
            windowsOpen = null,
            windowsAllClosed = null,
        )
        assertEquals(WindowOffAlert.Decision.Dismiss, nullSignal)

        // 便捷模式（CONVENIENCE）下主驾推门准备下车且左后窗未关 → 立即提醒
        val convDoorClosed = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE,
            windowsOpen = booleanArrayOf(false, false, true, false),
            windowsAllClosed = false,
            doorsClosed = listOf(true, true, true, true),
        )
        assertEquals(WindowOffAlert.Decision.Dismiss, convDoorClosed)

        val convDriverExit = tracker.evaluate(
            enabled = true,
            ignitionState = AdaptapiSensors.IGNITION_CONVENIENCE,
            windowsOpen = booleanArrayOf(false, false, true, false),
            windowsAllClosed = false,
            doorsClosed = listOf(false, true, true, true),
        )
        assertTrue(convDriverExit is WindowOffAlert.Decision.Show)
        assertEquals(listOf("左后车窗"), (convDriverExit as WindowOffAlert.Decision.Show).openLabels)
    }

    // ------------------------------------------------------------------ 4. 纯夜间架构调色板不变量 & 蓝牙空占位防冲刷

    @Test
    fun `pure night palette always resolves to dark night tokens across all five themes regardless of night argument`() {
        assertTrue(OemGlassPalette.DAY.night)
        assertTrue(OemGlassPalette.NIGHT.night)
        for (theme in OemColorTheme.values()) {
            val fromDayArg = OemGlassPalette.of(night = false, theme = theme)
            val fromNightArg = OemGlassPalette.of(night = true, theme = theme)
            assertTrue("theme=${theme.id} should always be night", fromDayArg.night)
            assertEquals(fromNightArg, fromDayArg)
        }
    }

    @Test
    fun `bluetooth placeholder titles are strictly flagged so cold-boot Not Provided never overwrites saved podcast`() {
        assertTrue(MediaText.isPlaceholderTrackTitle("Not Provided"))
        assertTrue(MediaText.isPlaceholderTrackTitle("not provided"))
        assertFalse(MediaText.isPlaceholderTrackTitle("134. 甘肃往事：留在时间缝隙里的十一人"))
    }

    @Test
    fun `bluetooth avrcp lyric combo extracts true song and artist without mangling hyphenated stage names or podcasts`() {
        // 实车复现 1：周杰伦《我是如此相信》，上一状态为「暂无播放」，手机推蓝牙歌词
        val metaJay = MediaText.Meta(
            title = "一直与我并肩而行",
            descriptionTitle = "一直与我并肩而行",
            artist = "我是如此相信-周杰伦",
            subtitle = "我是如此相信-周杰伦",
            durationMs = 266_000L,
        )
        assertEquals("我是如此相信" to "周杰伦", MediaText.splitAvrcpTitleArtistCombo(metaJay.artist))
        assertEquals(
            "我是如此相信",
            MediaText.resolveTrackName(metaJay, lastTitle = "暂无播放", lyricTitleSource = true, allowFallback = false),
        )
        assertEquals("周杰伦", MediaText.resolveArtistName(metaJay, lyricTitleSource = true))
        assertEquals(
            "一直与我并肩而行",
            MediaText.playerCurrentLine(
                rawTitle = metaJay.title,
                resolvedTitle = "我是如此相信",
                artist = "周杰伦",
                pkg = "com.android.bluetooth",
            ),
        )

        // 实车复现 2：许美静《遗憾》，中途切歌首帧即歌词句
        val metaMavis = MediaText.Meta(
            title = "让你飞向梦中的世界",
            descriptionTitle = "让你飞向梦中的世界",
            artist = "遗憾-许美静",
            subtitle = "遗憾-许美静",
            durationMs = 281_000L,
        )
        assertEquals(
            "遗憾",
            MediaText.resolveTrackName(metaMavis, lastTitle = "我是如此相信", lyricTitleSource = true, allowFallback = false),
        )
        assertEquals("许美静", MediaText.resolveArtistName(metaMavis, lyricTitleSource = true))

        // 连字符英文艺名保护：`给我一个理由忘记-A-Lin` 与单独 `A-Lin` / `G-Dragon` / `长谈·脱不花`
        assertEquals("给我一个理由忘记" to "A-Lin", MediaText.splitAvrcpTitleArtistCombo("给我一个理由忘记-A-Lin"))
        assertEquals(null, MediaText.splitAvrcpTitleArtistCombo("A-Lin"))
        assertEquals(null, MediaText.splitAvrcpTitleArtistCombo("G-Dragon"))
        assertEquals(null, MediaText.splitAvrcpTitleArtistCombo("长谈·脱不花"))
        val metaALinNoLyric = MediaText.Meta(title = "给我一个理由忘记", artist = "A-Lin", durationMs = 255_000L)
        assertEquals("A-Lin", MediaText.resolveArtistName(metaALinNoLyric, lyricTitleSource = true))

        // 紧凑英文蓝牙歌词组合串（实车 `Communication-The Cardigans`）与法文连字符名保护
        assertEquals("Communication" to "The Cardigans", MediaText.splitAvrcpTitleArtistCombo("Communication-The Cardigans"))
        assertEquals(null, MediaText.splitAvrcpTitleArtistCombo("Jean-Michel Jarre"))
    }

    @Test
    fun `podcast cover matcher selects exact 600x600 show artwork and strictly rejects unrelated podcasts`() {
        val nidaRoot = mapOf(
            "resultCount" to 1,
            "results" to listOf(
                mapOf(
                    "collectionName" to "霓达故事",
                    "trackName" to "霓达故事",
                    "artworkUrl100" to "http://is1-ssl.mzstatic.com/image/thumb/Podcasts126/v4/58/mza.png/100x100bb.jpg",
                    "artworkUrl600" to "http://is1-ssl.mzstatic.com/image/thumb/Podcasts126/v4/58/mza.png/600x600bb.jpg",
                ),
            ),
        )
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Podcasts126/v4/58/mza.png/600x600bb.jpg",
            com.cardesk.launcher.core.media.CoverArtSearch.pickItunesPodcast(nidaRoot, "霓达故事"),
        )

        val unrelatedRoot = mapOf(
            "resultCount" to 2,
            "results" to listOf(
                mapOf(
                    "collectionName" to "搞钱搞流量",
                    "artworkUrl600" to "https://is1-ssl.mzstatic.com/wrong1/600x600bb.jpg",
                ),
                mapOf(
                    "collectionName" to "促膝长谈｜历史故事.古典文学",
                    "artworkUrl600" to "https://is1-ssl.mzstatic.com/wrong2/600x600bb.jpg",
                ),
            ),
        )
        assertEquals(
            null,
            com.cardesk.launcher.core.media.CoverArtSearch.pickItunesPodcast(unrelatedRoot, "长谈·脱不花"),
        )
    }

    @Test
    fun `long lyric line alignment tolerates space-vs-comma punctuation and prevents early-live backward flicker`() {
        val timeline = com.cardesk.launcher.core.media.LyricTimeline(
            listOf(
                com.cardesk.launcher.core.media.LyricLine(58_564L, "他脸上的笑是很勉强的"),
                com.cardesk.launcher.core.media.LyricLine(68_022L, "如果当时我们能不那么倔强 现在也不那么遗憾"),
                com.cardesk.launcher.core.media.LyricLine(74_872L, "你都如何回忆我 带着笑或是很沉默"),
            ),
        )
        // 1) 蓝牙 AVRCP 提前 300ms 推长句（rawIndex 仍在 0），且用逗号/省略号而非空格 → 归一化直接对齐到第 1 行，不覆盖第 0 行
        val earlyIdx = timeline.alignLiveIndex(
            rawIndex = 0,
            live = "如果当时我们能不那么倔强，现在也不那么遗憾…",
            prevIndex = 0,
            seekedBackward = false,
        )
        assertEquals(1, earlyIdx)

        // 2) 100ms 后若蓝牙推空帧或跑马灯过渡而 positionMs 仍差 200ms 才到 68_022ms（rawIndex=0），单调前进锁保持在 1，绝不退回 0 引发闪烁
        val heldIdx = timeline.alignLiveIndex(
            rawIndex = 0,
            live = "",
            prevIndex = 1,
            seekedBackward = false,
        )
        assertEquals(1, heldIdx)

        // 3) 移动端将超长句拆为前半句/后半句两次推送时，均稳定锁定第 1 行不跳动
        assertEquals(1, timeline.alignLiveIndex(rawIndex = 1, live = "如果当时我们能不那么倔强", prevIndex = 1))
        assertEquals(1, timeline.alignLiveIndex(rawIndex = 1, live = "现在也不那么遗憾", prevIndex = 1))

        // 4) 用户手动快退拖动进度条（seekedBackward=true）时立即解除单调锁，回退到第 0 行
        val rewoundIdx = timeline.alignLiveIndex(
            rawIndex = 0,
            live = "",
            prevIndex = 2,
            seekedBackward = true,
        )
        assertEquals(0, rewoundIdx)
    }
}
