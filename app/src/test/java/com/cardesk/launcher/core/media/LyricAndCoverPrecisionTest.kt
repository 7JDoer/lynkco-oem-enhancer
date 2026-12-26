package com.cardesk.launcher.core.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Neon `v2.3.3 (4452)` 歌词封面精度进阶四项核心能力纯 JVM 单测：
 * 1. [SongTitleAnatomy] 歌名三段式拆分（OST/Remastered 零损匹配 vs Live/伴奏/特殊版本对称识别）与 [CjkSimplifiedFolder] 繁简折合；
 * 2. [LyricContentCleaner] 演职员表 / 标题头 / 平台版权声明自动去噪（前奏保持 `indexAt == -1`，保留对唱角色前缀）；
 * 3. [AmllTtmlParser] 逐字 TTML 解析（嵌套 `x-bg` 背景和声 / `x-translation` 翻译剥离、英文空格与实体解码、逐字擦除进度）与 [LyricQualityEvaluator]；
 * 4. [CoverArtSearch.pickItunesMusic] 台湾/中国双区繁简互配与 `600×600` 高清封面 URL 升维。
 */
class LyricAndCoverPrecisionTest {

    @Test
    fun songTitleAnatomy_treatsOstAndRemasterAsExactWhileSeparatingLiveAndVariantsSymmetrically() {
        val studio = SongTitleAnatomy.parse("晴天")
        val ost = SongTitleAnatomy.parse("晴天 (电影《头文字D》插曲)")
        val remaster = SongTitleAnatomy.parse("十年 - Remastered 2023")
        val alias = SongTitleAnatomy.parse("K歌之王 (King of Karaoke)")
        val liveEn = SongTitleAnatomy.parse("晴天 (Live)")
        val liveCn = SongTitleAnatomy.parse("晴天 - 演唱会现场版")
        val instTail = SongTitleAnatomy.parse("晴天伴奏")

        assertEquals("晴天", ost.base)
        assertTrue(ost.arrangementTags.isEmpty())
        assertEquals(LyricCandidatePicker.TITLE_EXACT, LyricCandidatePicker.titleTier("晴天", "晴天 (电影《头文字D》插曲)"))
        assertEquals(LyricCandidatePicker.TITLE_EXACT, LyricCandidatePicker.titleTier("十年 - Remastered 2023", "十年"))
        assertEquals("十年", remaster.base)
        assertTrue(alias.arrangementTags.isEmpty())
        assertEquals(LyricCandidatePicker.TITLE_EXACT, LyricCandidatePicker.titleTier("K歌之王", "K歌之王 (King of Karaoke)"))

        // 不同写法的现场版在用户真听现场版时必须互相识别为同一编曲版本 TITLE_EXACT
        assertEquals(setOf("live"), liveEn.arrangementTags)
        assertEquals(setOf("live"), liveCn.arrangementTags)
        assertEquals(LyricCandidatePicker.TITLE_EXACT, LyricCandidatePicker.titleTier("晴天 (Live)", "晴天 - 演唱会现场版"))
        assertEquals(setOf("inst"), instTail.arrangementTags)
        assertEquals("晴天", studio.base)

        // 听原版时：OST 原声版稳赢现场版/伴奏版
        val pickedForStudio = LyricCandidatePicker.pickBest(
            wantTitle = "晴天",
            wantArtist = "周杰伦",
            wantDurationMs = 269_800L,
            candidates = listOf(
                LyricCandidate("晴天 (Live)", "周杰伦", 269_000L, "live_ver"),
                LyricCandidate("晴天 (电影原声)", "周杰伦", 269_700L, "ost_studio_ver"),
            ),
        )
        assertEquals("ost_studio_ver", pickedForStudio?.payload)

        // 听演唱会现场版时：对称惩罚录音室原版，精准命中现场版歌词
        val pickedForLive = LyricCandidatePicker.pickBest(
            wantTitle = "晴天 (周杰伦嘉年华演唱会)",
            wantArtist = "周杰伦",
            wantDurationMs = 270_000L,
            candidates = listOf(
                LyricCandidate("晴天", "周杰伦", 269_800L, "studio_ver"),
                LyricCandidate("晴天 (Live)", "周杰伦", 270_100L, "live_ver"),
            ),
        )
        assertEquals("live_ver", pickedForLive?.payload)
    }

    @Test
    fun lyricContentCleaner_stripsHeaderCreditsAndWatermarksWhileKeepingDuetPrefixesAndCleanIntro() {
        val rawLrc = """
            [00:00.00]你那么爱她 - 林隆璇/李圣杰
            [00:01.00]作词 : 林隆璇
            [00:02.00]作曲：林隆璇
            [00:03.00]编曲 洪敬尧
            [00:04.00]OP/SP：滚石国际音乐股份有限公司
            [00:05.00]未经著作权人书面许可，不得以任何方式（包括翻唱、翻录等）使用
            [00:24.50]隆：直到爱消失你才懂得
            [00:29.80]李：你那么爱她 为什么不把她留下
            [04:18.00]腾讯音乐享有本翻译作品的著作权
        """.trimIndent()

        val timeline = LrcParser.parse(rawLrc)
        assertEquals(2, timeline.lines.size)
        assertEquals("隆：直到爱消失你才懂得", timeline.lines[0].text)
        assertEquals("李：你那么爱她 为什么不把她留下", timeline.lines[1].text)

        // 前奏阶段（00:08）尚未进入第一句人声，indexAt 返回 -1，仪表盘静默保持原生歌名与歌手不滚演职员表
        val introIdx = timeline.indexAt(8_000L)
        assertEquals(-1, introIdx)
        val song = TrackInfo(
            pkg = "com.android.bluetooth",
            title = "你那么爱她",
            artist = "林隆璇/李圣杰",
            durationMs = 266_000L,
            positionMs = 8_000L,
            playing = true,
        )
        assertEquals(
            ClusterLyricOverlay.INACTIVE,
            ClusterLyricProjection.evaluate(enabled = true, track = song, timeline = timeline, lyricIndex = introIdx),
        )
    }

    @Test
    fun amllTtmlParser_extractsAccurateWordTimingsAndStripsNestedBackgroundHarmonyAndTranslations() {
        val sampleTtml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body dur="04:29.800">
                <div>
                  <p begin="00:01.000" end="00:03.000">
                    <span begin="00:01.000" end="00:03.000">作词：周杰伦</span>
                  </p>
                  <p begin="00:29.000" end="00:33.000" ttm:agent="v1">
                    <span begin="00:29.000" end="00:29.500">故</span>
                    <span begin="00:29.500" end="00:30.000">事</span>
                    <span begin="00:30.000" end="00:30.400">的</span>
                    <span begin="00:30.400" end="00:31.000">小</span>
                    <span begin="00:31.000" end="00:31.600">黄</span>
                    <span begin="00:31.600" end="00:32.400">花</span>
                    <span ttm:role="x-bg" begin="00:31.800" end="00:33.000">
                      <span begin="00:31.800" end="00:32.400">(小</span>
                      <span begin="00:32.400" end="00:33.000">黄花)</span>
                      <span ttm:role="x-translation" xml:lang="en">little yellow flower</span>
                    </span>
                    <span ttm:role="x-translation" xml:lang="en">The little yellow flower of the story</span>
                    <span ttm:role="x-roman">gu shi de xiao huang hua</span>
                  </p>
                  <p begin="01:10.000" end="01:13.000">
                    <span begin="01:10.000" end="01:10.600">So </span><span begin="01:10.600" end="01:11.200">bye</span> <span begin="01:11.200" end="01:12.200">don&apos;t</span> <span begin="01:12.200" end="01:13.000">cry</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val timeline = AmllTtmlParser.parse(sampleTtml)
        assertEquals(2, timeline.lines.size)
        assertTrue(timeline.hasWordTiming)

        val first = timeline.lines[0]
        assertEquals(29_000L, first.timeMs)
        assertEquals("故事的小黄花", first.text)
        assertEquals(6, first.words.size)
        // 唱完前 3 个字（30_400ms）时逐字擦除进度精确为 3/6 = 0.5f；32_400ms 提前唱完即 1.0f（不等下一句 01:10）
        assertEquals(0.5f, timeline.wipeFraction(30_400L, index = 0, durationMs = 269_800L), 0.01f)
        assertEquals(1.0f, timeline.wipeFraction(32_400L, index = 0, durationMs = 269_800L), 0.001f)

        val second = timeline.lines[1]
        assertEquals("So bye don't cry", second.text)
        assertEquals(4, second.words.size)

        // 质量评估：带逐字时间轴高于纯行级时间轴，越界错版轴显著扣分
        val plainTimeline = LyricTimeline(
            (0 until 12).map { LyricLine(it * 15_000L, "第${it + 1}句测试正常唱词") },
        )
        val wordTimeline = LyricTimeline(
            (0 until 12).map { idx ->
                val base = idx * 15_000L
                LyricLine(
                    base,
                    "逐字唱词",
                    listOf(
                        LyricWord(base, base + 1_000L, 0, 2),
                        LyricWord(base + 1_000L, base + 2_000L, 2, 4),
                    ),
                )
            },
        )
        val overflowTimeline = LyricTimeline(
            (0 until 12).map { LyricLine(280_000L + it * 10_000L, "越界错版唱词") },
        )
        val wordQ = LyricQualityEvaluator.qualityScore(wordTimeline, 200_000L)
        val plainQ = LyricQualityEvaluator.qualityScore(plainTimeline, 200_000L)
        val overflowQ = LyricQualityEvaluator.qualityScore(overflowTimeline, 200_000L)
        assertTrue(wordQ > plainQ + 15)
        assertTrue(overflowQ < 0)
    }

    @Test
    fun itunesMusicCover_foldsTraditionalChineseAndUpgradesTo600x600HttpsArtwork() {
        // 模拟 iTunes 台湾区真实返回（歌手为繁体「周杰倫」、封面为 100x100bb）
        val jayTwRoot = mapOf(
            "resultCount" to 2,
            "results" to listOf(
                mapOf(
                    "trackName" to "晴天 (Live)",
                    "artistName" to "周杰倫",
                    "trackTimeMillis" to 249_760L,
                    "artworkUrl100" to "http://is1-ssl.mzstatic.com/image/thumb/Music115/v4/live/100x100bb.jpg",
                ),
                mapOf(
                    "trackName" to "晴天",
                    "artistName" to "周杰倫",
                    "trackTimeMillis" to 269_747L,
                    "artworkUrl100" to "http://is1-ssl.mzstatic.com/image/thumb/Music115/v4/yehuimei/100x100bb.jpg",
                ),
            ),
        )

        val hit = CoverArtSearch.pickItunesMusic(
            root = jayTwRoot,
            title = "晴天",
            artist = "周杰伦",
            durationMs = 269_800L,
        )
        assertNotNull(hit)
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music115/v4/yehuimei/600x600bb.jpg",
            hit?.imageUrl,
        )
        assertTrue((hit?.score ?: 0) >= 200)

        // 粤语歌名繁体「海闊天空」vs 简体「海阔天空」精准互配，且蓝牙繁体歌词句可对齐简体时间轴
        assertEquals("海阔天空", LyricMatch.normalize("海闊天空"))
        assertEquals(2, LyricMatch.artistRelation("陈奕迅", "陳奕迅"))
        assertFalse(LyricMatch.normalize("你那麼愛她") != LyricMatch.normalize("你那么爱她"))

        // 同名无关歌手严格拦截，绝不误挂他人封面
        val wrongArtistRoot = mapOf(
            "resultCount" to 1,
            "results" to listOf(
                mapOf(
                    "trackName" to "晴天娃娃",
                    "artistName" to "其他歌手",
                    "trackTimeMillis" to 180_000L,
                    "artworkUrl100" to "https://is1-ssl.mzstatic.com/image/thumb/wrong/100x100bb.jpg",
                ),
            ),
        )
        assertNull(CoverArtSearch.pickItunesMusic(wrongArtistRoot, "晴天", "周杰伦", 269_800L))
    }
}
