package com.cardesk.launcher.core.media

import android.graphics.Bitmap
import com.cardesk.launcher.core.JsonLite

/**
 * 一条可显示的曲目状态（来自，见MusicSessionTracker）。
 *
 * `mediaId` 对应 `MediaMetadata.MEDIA_ID`
 * 歌词缓存键优先用它。
 */
data class TrackInfo(
    val pkg: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val playing: Boolean = false,
    val artwork: Bitmap? = null,
    val sourceId: String = "",
    val mediaId: String = "",
    /**
     * 车机会话给的封面 URI。
     *
     * 会话只给 URI 不给 bitmap 时
     * 按 URI 加载封面；两个都没有才走网络搜索。
     * 空串 = 会话没给。
     */
    val artworkUri: String = "",
    /**
     * **播放器自己带的歌词**（的 metadata / description extras 里带的 LRC）。
     *
     * 这类歌词跟播放的是同一份，权威性最高，
     * 有就用它，不联网。空串 = 播放器没带（大多数车机都不带）。
     */
    val playerLyric: String = "",
    /**
     * **播放器自报的「当前正在唱的那一句」**。
     *
     * 。
     *
     * ## 为什么需要它
     *
     * QQ 音乐车机版（`com.tencent.wecarflow`）这类「歌词型来源」有个习惯：
     * 把**当前正在唱的歌词行**塞进 `METADATA_KEY_TITLE`，
     * 把真歌名放进 `METADATA_KEY_DISPLAY_TITLE` / `MediaDescription.title`。
     *
     * 真机诊断包实测（歌曲《怎么我睡不着你也不来救我》）：
     * `METADATA_KEY_TITLE` 随着播放从
     * 「OP/SP：北京有此山文化传媒有限公司」→「近日我体内寂寞癌细胞恶化」
     * → 「害我成了原发性失眠者」→ …… 一句一句地变，
     * 而 `DISPLAY_TITLE` 始终是真歌名。
     *
     * 也就是说：**「现在唱到哪一句」的权威答案就在播放器手里**，
     * 我们却丢掉了它，只靠联网查来的 LRC 时间轴去猜 —— 版本或分段一对不上就错位。
     *
     * 参照实现也是这个口径：
     * `liveLine.isNotEmpty ? liveLine : lrc[active]`（有播放器自报的就用自报的）。
     *
     * 空串 = 这个来源不报当前句（普通播放器），或者这一帧拿不到。
     */
    val playerCurrentLine: String = "",
)

/**
 * 一行歌词及其时间戳（ms）。
 *
 * @param words **逐字时间**（空 = 这行没有逐字数据，擦除回退行级线性）。
 * 行级线性擦除把「擦完」绑死在「下一行开始」上，
 *   歌手提前唱完时高亮还在半路 ⇒ 用户看到的「这句还没擦完就跳下一句」。
 *   有逐字时间就按字推进（见 [wipeFractionByWord]）。
 */
data class LyricLine(
    val timeMs: Long,
    val text: String,
    val words: List<LyricWord> = emptyList(),
)

/**
 * 歌词时间轴：给定播放位置算出「当前行 / 上一行 / 下一行 / 当前行擦除比例」。
 *
 */
class LyricTimeline(val lines: List<LyricLine>) {

    val isEmpty: Boolean get() = lines.isEmpty()

    fun indexAt(positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var lo = 0
        var hi = lines.size - 1
        var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (lines[mid].timeMs <= positionMs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    fun lineAt(index: Int): String = lines.getOrNull(index)?.text.orEmpty()

    /**
     * 这份时间轴里**有没有逐字时间**。
     *
     * 取词渠道竞速时，「带逐字数据的候选」优先 ——
     * 逐字擦除比行级线性准得多（歌手唱完当场到 100%）。
     */
    val hasWordTiming: Boolean get() = lines.any { it.words.isNotEmpty() }

    /**
     * 复制一份时间轴，把第 [index] 行的文字换成 [text]。
     *
     * ## 为什么要「复制」而不是直接改
     *
     * [LyricTimeline] 是**共享缓存**里的那一份（联网取回的原文），
     * 直接改它会把缓存也改了 —— 下一次换歌复用同一份缓存时就带着
     * 上一次的「当前句」，越用越乱。
     *
     * 用来把「播放器自报的当前句」盖到时间轴的当前行上，
     * **只改当前行**，上一句 / 下一句仍按 LRC 时间轴走
     * （擦除进度 wipe 也是按时间轴算的，不能动）。
     */
    fun withLineText(index: Int, text: String): LyricTimeline {
        if (index < 0 || index >= lines.size) return this
        if (lines[index].text == text) return this
        val copy = lines.toMutableList()
        copy[index] = copy[index].copy(text = text)
        return LyricTimeline(copy)
    }

    /**
     * 将蓝牙 AVRCP / 会话实时上报的当前歌词句 [live] 对齐到多行 LRC 时间轴行号：
     * 1. 归一化剥除空格、标点及合唱角色前缀（如 `"李：你那么爱她"` -> `"你那么爱她"`，保留作词/作曲演职员标签不误剥）；
     * 2. 先在 [rawIndex] ±6 行窗口内优先匹配归一化全等行，其次匹配有效子句（较短串归一化长度 ≥ 4）；
     * 3. 若 ±6 行内无匹配（例如在线 LRC 前奏/演职员行数与手机音源存在 6~18 行偏移），扩大到 ±18 行做精确全等重锚；
     * 4. 连续播放未发生回退拖动（`!seekedBackward`）时启用单调前进锁，根治早到帧引发的上下跳闪。
     */
    fun alignLiveIndex(
        rawIndex: Int,
        live: String,
        prevIndex: Int = -1,
        seekedBackward: Boolean = false,
    ): Int {
        if (lines.isEmpty()) return -1
        if (lines.size == 1) return rawIndex.coerceAtLeast(0)
        val strippedLive = live.trim().trimEnd('.', '…')
        val normLive = LyricMatch.normalizeLyricSentence(strippedLive)
        var candidate = rawIndex
        if (normLive.length >= 2) {
            val base = if (rawIndex >= 0) rawIndex else 0
            val lo = (base - 6).coerceAtLeast(0)
            val hi = (base + 6).coerceAtMost(lines.lastIndex)
            var bestIdx = -1
            var bestTier = 0
            var bestDist = Int.MAX_VALUE
            val liveIsCredit = LyricMatch.isCreditSentence(strippedLive)
            for (idx in lo..hi) {
                val rawLineText = lines[idx].text
                // 跳过首行「歌名 - 歌手」标题头与演职员表行对正式唱词的子串误吸（如唱到同名副歌「你那么爱她」时误吸第 0 行标题头）
                if (!liveIsCredit && (LyricMatch.isCreditSentence(rawLineText) || (idx == 0 && TITLE_HEADER_SEP.containsMatchIn(rawLineText)))) {
                    continue
                }
                val normTxt = LyricMatch.normalizeLyricSentence(rawLineText)
                if (normTxt.length < 2) continue
                val tier = when {
                    normTxt == normLive -> 2
                    minOf(normTxt.length, normLive.length) >= 4 &&
                        (normTxt.contains(normLive) || normLive.contains(normTxt)) -> 1
                    else -> 0
                }
                if (tier <= 0) continue
                val dist = kotlin.math.abs(idx - base)
                val better = when {
                    tier > bestTier -> true
                    tier < bestTier -> false
                    dist < bestDist -> true
                    dist == bestDist && idx == prevIndex -> true
                    else -> false
                }
                if (better) {
                    bestTier = tier
                    bestDist = dist
                    bestIdx = idx
                }
            }
            // 前奏偏移或顶部演职员表行数差异超过 6 行（或 ±6 行内仅有子串弱匹配）时：在 ±18 行范围内按精确整句全等（tier=2）重锚
            if (bestTier < 2 && normLive.length >= 4 && !liveIsCredit) {
                val anchorCenter = if (!seekedBackward && prevIndex in lines.indices) prevIndex else base
                val wideLo = (base - 18).coerceAtLeast(0)
                val wideHi = (base + 18).coerceAtMost(lines.lastIndex)
                var wideDist = Int.MAX_VALUE
                for (idx in wideLo..wideHi) {
                    val rawLineText = lines[idx].text
                    if (idx == 0 && TITLE_HEADER_SEP.containsMatchIn(rawLineText)) continue
                    val normTxt = LyricMatch.normalizeLyricSentence(rawLineText)
                    if (normTxt == normLive) {
                        val dist = kotlin.math.abs(idx - anchorCenter)
                        if (dist < wideDist) {
                            wideDist = dist
                            bestIdx = idx
                            bestTier = 2
                        }
                    }
                }
            }
            if (bestIdx >= 0) {
                candidate = bestIdx
            }
        }
        if (!seekedBackward &&
            prevIndex in lines.indices &&
            candidate < prevIndex &&
            prevIndex - rawIndex.coerceAtLeast(0) <= 2
        ) {
            return prevIndex
        }
        return candidate
    }

    /**
     * 当前行擦除比例 0..1。
     *
     * 末行的跨度取**剩余时长**（曲目总长），总长不可用时退化为 +5000ms
     *
     * ## 优先按**逐字**推进
     *
     * 这一行带逐字时间（[LyricLine.words] 非空）时走 [wipeFractionByWord]：
     * 按「唱完的字数 + 当前字的部分进度」算，擦除边界跟着**实际演唱**走。
     *
     * 没有逐字时间时才是行级线性 —— **与对标 App 的
     * `MusicManager.computeLineWipeFraction` 公式完全一致**，不猜、不倒退。
     */
    fun wipeFraction(positionMs: Long, index: Int, durationMs: Long = 0L): Float {
        val line = lines.getOrNull(index) ?: return 0f
        if (line.words.isNotEmpty()) return line.wipeFractionByWord(positionMs)
        var end = lines.getOrNull(index + 1)?.timeMs ?: durationMs
        if (end <= line.timeMs) end = line.timeMs + 5000L
        val span = (end - line.timeMs).coerceAtLeast(1L)
        val p = ((positionMs - line.timeMs).toFloat() / span).coerceIn(0f, 1f)
        return p
    }

    companion object {
        private val TITLE_HEADER_SEP = Regex("""\s+[-–—]\s+""")
    }
}

/**
 * LRC 解析：`[mm:ss.xx]text`，支持一行多个时间戳。
 *
 * （这是「歌词不同步」的一个真凶）
 *
 * 解析是
 *
 * `java
 * Pattern.compile("\\[(\\d{2}):(\\d{2})(\\.(\\d{1,3}))?\\](.+)")
 *     matcher(str
 *         replaceAll("\\\\[(id|ti|ar|al|by|offset|total|hash|sign|qq|language):.*?\\]", "") // ① 剥掉元数据标签
 * `
 *
 * - ① 把 `[offset:...]` 当**元数据标签删掉**，**不把偏移量算进时间戳**
 *   我们之前是**把 offset 加到时间戳上** —— 歌词整体前后平移几秒，
 *   表现就是「歌词跟唱对不上」。**这一条就是不同步的根因之一。**
 *
 * 这里照口径改：剥掉元数据标签（**含 offset**，不参与时间戳计算）。
 *
 * ## `<n,n,n>` **不再直接剥掉**
 *
 * 以前这里是 `replaceAll("<\\d+,\\d+,\\d+>", "")` —— 把行首的逐字时间标签
 * 当垃圾删掉。现在**保留**它，交给 [LyricWordTiming]：
 *
 * - 标签在**时间戳之后**、且行首就是标签 ⇒ 按**逐字片段**切
 *   （切不出映射就当垃圾删掉，行为与旧版一致）；
 * - 切出来的片段交给 [LyricWordTiming.attach] 做**语义自校准**
 *   （绝对 / 相对行首两种口径，按全篇数据投票定，判不出来就丢弃、回退行级）。
 *
 * 动机：用户反馈「**一句歌词还没擦除完就到下一句**」——
 * 行级线性擦除把「唱完」绑死在「下一行开始」上，只有拿到逐字时间才修得动。
 *
 * ## 另一条逐字通道：酷狗 KRC
 *
 * KRC 是**另一种格式**（`[行首,行时长]<相对行首偏移,时长,0>文字`），
 * 语义有权威来源 ⇒ 走**独立解析器** [KugouKrc]，不经过这里的自校准。
 */
object LrcParser {

    /** QQ 音乐 / 网易的逐字时间标签：`<1234,2345,100>`。 */
    private val WORD_TAG = Regex("<\\d+,\\d+,\\d+>")

    /** 元数据标签（**含 offset** ——是删掉，不是应用）。 */
    private val META_TAG = Regex("\\[(id|ti|ar|al|by|offset|total|hash|sign|qq|language):.*?]")

    /** 时间戳：`[mm:ss]` / `[mm:ss.xx]` / `[mm:ss.xxx]`。 */
    private val TIME_TAG = Regex("""\[(\d{1,2}):(\d{1,2})(?:[.:](\d{1,3}))?]""")

    fun parse(raw: String?): LyricTimeline {
        if (raw.isNullOrBlank()) return LyricTimeline(emptyList())
        // ① 剥掉元数据标签（含 offset，口径：**不应用偏移**）
        // ② 逐字时间标签**不再直接剥掉** —— 要拿它做逐字擦除，
        //    语义由 [LyricWordTiming] 用数据自证（详见那里的 KDoc）。
        val cleaned = META_TAG.replace(raw, "")        // 行与它的逐字片段要**成对**排序，所以先存 pair。
        val pairs = ArrayList<Pair<LyricLine, LyricWordTiming.Parsed?>>(64)
        for (line in cleaned.split('\n')) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val matches = TIME_TAG.findAll(trimmed).toList()
            if (matches.isEmpty()) continue
            val body = trimmed.substring(matches.last().range.last + 1).trim()
            if (body.isEmpty()) continue
            // 能切出逐字片段就用它；切不出来（没有标签 / 标签前有正文）就把标签当垃圾去掉。
            val parsed = LyricWordTiming.split(body)
            val text = parsed?.text ?: body.replace(WORD_TAG, "").trim()
            if (text.isEmpty()) continue
            for (m in matches) {
                val min = m.groupValues[1].toLongOrNull() ?: continue
                val sec = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val frac = when (fracRaw.length) {
                    0 -> 0L
                    1 -> fracRaw.toLong() * 100
                    2 -> fracRaw.toLong() * 10
                    else -> fracRaw.take(3).toLong()
                }
                pairs.add(LyricLine(min * 60_000 + sec * 1000 + frac, text) to parsed)
            }
        }
        pairs.sortBy { it.first.timeMs }
        val sortedLines = pairs.map { it.first }
        val sortedParsed = pairs.map { it.second }
        val attached = LyricWordTiming.attach(sortedLines, sortedParsed)
        return LyricTimeline(LyricContentCleaner.stripCreditsAndNotices(attached))
    }

    /**
     * LRC 头里的**元数据**。
     *
     * `[ti:歌名]` / `[ar:歌手]` / `[al:专辑]` —— 这三个标签是**歌名 / 歌手最可靠的来源**：
     * 它们一定跟着歌词一起来，而各家音乐 App 在 `data` 里用的字段名各不相同。
     *
     * 之前 [parse] 只是把元数据标签**剥掉**（当垃圾），内容没留下来 ——
     * 于是「只有歌词、没有会话元数据」的场景下，歌名/歌手就丢了。
     */
    data class Meta(
        /** `[ti:]` 歌名。 */
        val title: String = "",
        /** `[ar:]` 歌手。 */
        val artist: String = "",
        /** `[al:]` 专辑。 */
        val album: String = "",
    )

    /** 元数据标签（`ti` / `ar` / `al`）。 */
    private val META_VALUE_TAG = Regex("""\[(ti|ar|al):([^\]]*)]""", RegexOption.IGNORE_CASE)

    /** 解析 LRC 头里的元数据；没有就返回空 [Meta]。 */
    fun parseMeta(raw: String?): Meta {
        if (raw.isNullOrBlank()) return Meta()
        var title = ""
        var artist = ""
        var album = ""
        for (m in META_VALUE_TAG.findAll(raw)) {
            val value = m.groupValues[2].trim()
            if (value.isEmpty()) continue
            when (m.groupValues[1].lowercase()) {
                "ti" -> if (title.isEmpty()) title = value
                "ar" -> if (artist.isEmpty()) artist = value
                "al" -> if (album.isEmpty()) album = value
            }
        }
        return Meta(title = title, artist = artist, album = album)
    }
}

/**
 * 歌名「三段式」结构化解剖（核心歌名 `base` + 改变时间轴的编曲特征 `arrangementTags` + 不改时间轴的附注 `annotations`）。
 *
 * 解决两大痛点：
 * 1. 影视 OST / 母带重制 / 外文译名后缀（如 `"晴天 (电影《头文字D》插曲)"`、`"十年 - Remastered 2023"`、`"K歌之王 (King of Karaoke)"`）
 *    不改变演唱时间轴，拆入 [annotations] 后可与原版歌名达到 `TITLE_EXACT` 等级精确命中；
 * 2. 演唱会/现场/伴奏/混音/升降调/特殊版本（如 `"晴天 (Live)"` vs `"晴天 - 演唱会现场版"` vs 录音室原版）拆入归一化
 *    [arrangementTags]，既支持对称惩罚录音室与现场版错配，又能在用户真听现场版时跨不同写法精准配齐现场版歌词。
 */
data class SongTitleAnatomy(
    val base: String,
    val rawNormalized: String,
    val arrangementTags: Set<String>,
    val annotations: List<String>,
) {
    companion object {
        private val TRAILING_BRACKET = Regex(
            """^(.*\S)\s*(?:\(([^()]+)\)|（([^（）]+)）|\[([^\[\]]+)]|【([^【】]+)】)\s*$""",
        )
        private val TRAILING_HYPHEN_SUFFIX = Regex("""^(.*\S)\s+[-–—]\s+([^-–—]+)$""")
        private val UNBRACKETED_ARRANGEMENT_TAIL = Regex(
            """(?i)^(.+?)\s*(伴奏版?|纯音乐版?|演唱会现场版?|现场版|live版|dj版|慢摇版|remix版|翻唱版|钢琴版|不插电版|加速版|降速版|升调版|降调版)$""",
        )

        private val ORIGINAL_EDITION_REGEX = Regex(
            """(?i)^(original(\s+(version|mix|ver\.?))?|album\s+version|single\s+version|studio\s+version|原版|专辑版|录音室版|数字版|完整版|正式版)$""",
        )
        private val ANNOTATION_REGEX = Regex(
            """(?i)(电影|电视剧|网剧|动画|动漫|游戏|纪录片|综艺|舞台剧|音乐剧|话剧|主题曲|片头曲|片尾曲|插曲|推广曲|宣传曲|概念曲|片中曲|原声|\bost\b|soundtrack|theme\s+song|remaster|remastered|mastered|deluxe|anniversary|bonus\s+track|explicit|clean\s+version|dolby|atmos|spatial|全景声|母带|重制版?|修复版?|臻品|超清|无损|\bfeat\.?\b|\bft\.?\b|\bwith\b)""",
        )
        private val VARIANT_TAG_REGEX = Regex("""(?i)(?:^.{1,16}版$|.*\b(?:ver\.?|version)\b.*)""")

        private val ARRANGEMENT_RULES: List<Pair<String, Regex>> = listOf(
            "live" to Regex("""(?i)(\blive\b|livehouse|现场|演唱会|音乐节|音乐会|巡演|巡回|实况)"""),
            "inst" to Regex(
                """(?i)(^(?:karaoke|卡拉\s*ok)(?:\s*(?:ver\.?|version|版))?$|(?:\bkaraoke\b|卡拉\s*ok)\s*(?:ver\.?|version|版)|\binst\.?\b|instrumental|off\s*vocal|backing\s*track|伴奏|纯音乐|\bktv\b|消音|无人声)""",
            ),
            "remix" to Regex("""(?i)(remix|混音版|bootleg|mashup|(?:vip|club|extended|dub)\s*mix)"""),
            "dj" to Regex("""(?i)(\bdj\b|dj版|慢摇|串烧|电音版)"""),
            "acoustic" to Regex("""(?i)(acoustic|unplugged|不插电|木吉他版|清唱)"""),
            "piano" to Regex("""(?i)(\bpiano\s*(?:ver\.?|version|版)\b|钢琴版|吉他版|弦乐版|器乐版|orchestra|交响版)"""),
            "speed" to Regex("""(?i)(\bsped\b|sped\s*up|slowed|nightcore|加速|降速|倍速|升调|降调|0\.[789]x|1\.[1235]x)"""),
            "cover" to Regex("""(?i)(\bcover\s*(?:ver\.?|version|by)?\b|^cover$|翻唱)"""),
            "cut" to Regex("""(?i)(radio\s*edit|tv\s*size|short\s*ver|试听版|片段|剪辑版|铃声版?)"""),
        )

        private fun collectArrangementTags(foldedSegment: String, sink: MutableSet<String>): Boolean {
            if (ORIGINAL_EDITION_REGEX.matches(foldedSegment)) return false
            var matched = false
            for ((tag, regex) in ARRANGEMENT_RULES) {
                if (regex.containsMatchIn(foldedSegment)) {
                    sink.add(tag)
                    matched = true
                }
            }
            return matched
        }

        fun parse(raw: String?): SongTitleAnatomy {
            val cleaned = LyricMatch.stripNoise(raw)
            val rawNorm = LyricMatch.normalize(cleaned)
            if (rawNorm.isEmpty()) {
                return SongTitleAnatomy("", "", emptySet(), emptyList())
            }
            var work = cleaned
            val tags = LinkedHashSet<String>()
            val notes = ArrayList<String>(2)

            for (step in 0 until 4) {
                val bracketMatch = TRAILING_BRACKET.matchEntire(work)
                if (bracketMatch != null) {
                    val prefix = bracketMatch.groupValues[1].trim()
                    val inner = (2..5)
                        .map { bracketMatch.groupValues[it] }
                        .firstOrNull { it.isNotEmpty() }
                        ?.trim()
                        .orEmpty()
                    if (prefix.isNotEmpty() && inner.isNotEmpty()) {
                        val foldedInner = CjkSimplifiedFolder.fold(inner.lowercase().trim())
                        when {
                            ORIGINAL_EDITION_REGEX.matches(foldedInner) -> notes.add(inner)
                            collectArrangementTags(foldedInner, tags) -> Unit
                            ANNOTATION_REGEX.containsMatchIn(foldedInner) -> notes.add(inner)
                            VARIANT_TAG_REGEX.matches(foldedInner) -> {
                                val normVar = LyricMatch.normalize(foldedInner)
                                if (normVar.isNotEmpty()) tags.add("variant:$normVar")
                            }
                            else -> notes.add(inner)
                        }
                        work = prefix
                        continue
                    }
                }

                val hyphenMatch = TRAILING_HYPHEN_SUFFIX.matchEntire(work)
                if (hyphenMatch != null) {
                    val prefix = hyphenMatch.groupValues[1].trim()
                    val suffix = hyphenMatch.groupValues[2].trim()
                    val foldedSuffix = CjkSimplifiedFolder.fold(suffix.lowercase())
                    val recognized = when {
                        ORIGINAL_EDITION_REGEX.matches(foldedSuffix) -> {
                            notes.add(suffix)
                            true
                        }
                        collectArrangementTags(foldedSuffix, tags) -> true
                        ANNOTATION_REGEX.containsMatchIn(foldedSuffix) -> {
                            notes.add(suffix)
                            true
                        }
                        VARIANT_TAG_REGEX.matches(foldedSuffix) -> {
                            val normVar = LyricMatch.normalize(foldedSuffix)
                            if (normVar.isNotEmpty()) tags.add("variant:$normVar")
                            true
                        }
                        else -> false
                    }
                    if (recognized && prefix.isNotEmpty()) {
                        work = prefix
                        continue
                    }
                }
                break
            }

            val foldedWork = CjkSimplifiedFolder.fold(work)
            val tailMatch = UNBRACKETED_ARRANGEMENT_TAIL.matchEntire(foldedWork)
            if (tailMatch != null) {
                val candidatePrefix = tailMatch.groupValues[1].trim()
                val tail = tailMatch.groupValues[2].trim().lowercase()
                val prefixNorm = LyricMatch.normalize(candidatePrefix)
                val hasCjkPrefix = candidatePrefix.any { it in '\u4e00'..'\u9fa5' }
                if ((hasCjkPrefix && prefixNorm.isNotEmpty()) || prefixNorm.length >= 2) {
                    if (collectArrangementTags(tail, tags)) {
                        work = candidatePrefix
                    }
                }
            }

            val baseNorm = LyricMatch.normalize(work).ifEmpty { rawNorm }
            return SongTitleAnatomy(
                base = baseNorm,
                rawNormalized = rawNorm,
                arrangementTags = tags,
                annotations = notes,
            )
        }
    }
}

/**
 * 歌词正文自动去噪器：剔除 LRC / KRC / TTML 混入的非演唱信息行
 * （顶部 `歌名 - 歌手` 横幅、作词/作曲/编曲/混音/乐器演职员表、OP/SP 发行信息及平台法律版权声明），
 * 避免前奏与间奏期间双屏舞台及 E03 仪表 6 字滑窗滚动演职员名单。
 *
 * 保底策略：若某文件全部为演职员/占位行，过滤后为空则原样退回，交由上层占位词检测统一处理。
 */
object LyricContentCleaner {

    private val TITLE_BANNER_REGEX = Regex("""^[^。？！…，,]{1,26}\s+[-–—]\s+[^。？！…，,]{1,26}$""")

    private val LEGAL_WATERMARK_REGEX = Regex(
        """(?i)(未经著作权人|不得以任何方式|不得翻唱|享有本翻译作品的著作权|腾讯音乐享有|qq音乐享有|网易云音乐享有|酷狗音乐享有|lrc歌词由|歌词整理[:：])""",
    )

    private val SPACE_CREDIT_REGEX = Regex(
        """(?i)^(作词|作曲|词曲|编曲|制作人|配唱制作人|监制|统筹|混音师?|母带(?:工程|处理)?|录音(?:师|棚|室)|和声编写|弦乐编写|出品人?|op/sp)\s+\S.{0,30}$""",
    )

    private val CREDIT_KEY_SET = setOf(
        "作词", "作曲", "词", "曲", "词曲", "编曲", "原词", "原曲", "中文词", "填词", "谱曲", "改编词", "改编曲",
        "lyricist", "lyrics", "lyricsby", "composer", "composedby", "arranger", "arrangedby", "writtenby",
        "制作", "制作人", "联合制作", "配唱制作人", "人声制作", "监制", "总监制", "音乐总监", "统筹", "音乐统筹",
        "策划", "企划", "出品", "出品人", "联合出品", "发行", "发行方", "营销", "营销推广", "推广", "宣发", "宣传",
        "商用授权", "版权", "版权方", "版权运营", "op", "sp", "opsp", "twop", "producer", "producedby",
        "executiveproducer", "a&r", "publisher",
        "混音", "混音师", "混音工程", "混音工程师", "混音室", "母带", "母带处理", "母带工程", "母带工程师", "母带室",
        "录音", "录音师", "录音工程", "录音工程师", "录音棚", "录音室", "人声录音", "人声编辑", "音频编辑", "修音",
        "mixing", "mixedby", "mastering", "masteredby", "recording", "recordedby",
        "吉他", "木吉他", "电吉他", "箱琴", "贝斯", "鼓", "架子鼓", "打击乐", "钢琴", "键盘", "合成器",
        "弦乐", "弦乐编写", "弦乐监制", "第一小提琴", "第二小提琴", "小提琴", "中提琴", "大提琴", "管弦乐", "铜管",
        "长笛", "笛子", "萧", "箫", "古筝", "琵琶", "二胡", "唢呐", "萨克斯", "口琴", "手风琴", "竖琴",
        "和声", "和声编写", "和音", "和音编写", "伴唱", "合音", "童声", "演唱", "原唱", "翻唱", "主唱", "特邀演唱",
        "歌手", "艺人", "封面", "封面设计", "视觉设计", "平面设计", "文案", "鸣谢", "特别鸣谢",
        "lrc", "歌词编辑", "歌词校准", "时间轴", "校对",
        "guitars", "guitar", "bass", "drums", "piano", "keyboards", "strings", "backingvocals", "chorus",
    )

    private val KEY_STRIP_REGEX = Regex("""[\s/／·•_\-]+""")

    fun isCreditPrefixKey(rawPrefix: String?): Boolean {
        if (rawPrefix.isNullOrBlank()) return false
        val folded = CjkSimplifiedFolder.fold(rawPrefix.trim().lowercase())
        val compact = KEY_STRIP_REGEX.replace(folded, "")
        return compact in CREDIT_KEY_SET
    }

    fun isCreditOrNoticeText(input: String?): Boolean {
        val raw = input?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val folded = CjkSimplifiedFolder.fold(raw)
        if (LEGAL_WATERMARK_REGEX.containsMatchIn(folded)) return true
        val sepIdx = folded.indexOfFirst { it == ':' || it == '：' }
        if (sepIdx in 1..16) {
            val prefix = folded.substring(0, sepIdx)
            val rhs = folded.substring(sepIdx + 1).trim()
            if (rhs.isNotEmpty() && isCreditPrefixKey(prefix)) return true
        }
        if (SPACE_CREDIT_REGEX.matches(folded)) return true
        return false
    }

    fun stripCreditsAndNotices(lines: List<LyricLine>): List<LyricLine> {
        if (lines.isEmpty()) return lines
        if (lines.size == 1) {
            val single = CjkSimplifiedFolder.fold(lines[0].text.trim())
            return if (LEGAL_WATERMARK_REGEX.containsMatchIn(single)) emptyList() else lines
        }
        val kept = ArrayList<LyricLine>(lines.size)
        for (idx in lines.indices) {
            val line = lines[idx]
            val text = line.text.trim()
            if (text.isEmpty()) continue
            if (isCreditOrNoticeText(text)) continue
            if (kept.isEmpty() && idx == 0 && line.timeMs <= 10_000L && TITLE_BANNER_REGEX.matches(text)) {
                val followedByCredit = lines.drop(1).take(3).any { isCreditOrNoticeText(it.text) }
                if (line.timeMs <= 5_000L || followedByCredit) continue
            }
            kept.add(line)
        }
        return if (kept.isEmpty()) lines else kept
    }
}

/**
 * 歌名 / 歌手匹配与歌词文本清洗。
 *
 * 全部`LyricMatch`
 * - `clean`:29-43（标题 + 歌手成对清洗，标题里带「- 歌手」时拆开）
 * - `score`:150-184（标题 100/55/-80，歌手 ±70/±45，时长 35/30/5/-20，版本噪声 -60）
 * - `stripNoise`:186-191（去扩展名 → 去尾部方括号标签 → 去 track 前缀）
 */
object LyricMatch {

    const val MIN_SCORE = 80

    /** `com.bumptech.glide.request.target.Target.SIZE_ORIGINAL` = -1。 */
    const val EMPTY_SCORE = -1

    private val TRACK_PREFIX = Regex("""(?i)^(?:\d{1,3}(?:\s*[-.)]\s*|\s+)|track\s*\d+\s*[-.]?\s*)""")
    private val EXTENSION = Regex("""(?i)\.(mp3|flac|wav|m4a|aac|ogg|wma|ape|dsf|dff|aiff)$""")
    private val BRACKET_TAG = Regex("""(?i)\s*[\[(](flac|wav|ape|dsd|hi[-]?res|explicit)[\])]\s*$""")

    private val PUNCT_OR_SPACE = Regex("""[\p{P}\s]+""")
    private val DIGITS = Regex("""\d+""")
    private val TITLE_ARTIST_SPLIT = Regex("""\s+[-–—]\s+""")
    private val VERSION_NOISE = Regex("""(?i).*(伴奏|翻唱|现场|升调|降调|live|remix|dj|sped|slowed|ktv).*""")
    private val ARTIST_TOKEN_SPLIT = Regex("""(?i)\s*(?:[/、,，&｜|;；+]|\bfeat\.?\b|\bft\.?\b)\s*""")
    private val ROLE_PREFIX_REGEX = Regex("""^([\u4e00-\u9fa5]{1,3}|[A-Za-z]{1,6})\s*[:：]\s*(.+)$""")
    private val CREDIT_PREFIX_SET = setOf(
        "作词", "作曲", "词", "曲", "编曲", "制作", "制作人", "混音", "录音",
        "监制", "吉他", "贝斯", "鼓", "弦乐", "和声", "演唱", "原唱", "出品",
        "发行", "统筹", "策划", "母带", "op", "sp",
    )

    /** 清洗后的「标题 + 歌手」二元组（LyricMatch.Query）。 */
    data class Query(val title: String, val artist: String)

    /**
     *
     * 标题去掉噪声；歌手为空时把标题里的「歌名 - 歌手」拆开。
     */
    fun clean(title: String?, artist: String?): Query {
        var t = stripNoise(title)
        var a = artist?.trim() ?: ""
        if (a.isEmpty()) {
            val parts = t.split(TITLE_ARTIST_SPLIT, limit = 2)
            if (parts.size == 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) {
                t = parts[0].trim()
                a = stripNoise(parts[1])
            }
        } else {
            a = stripNoise(a)
        }
        return Query(t, a)
    }

    /** 只清洗标题（保留旧的单参调用）。 */
    fun clean(input: String?): String = clean(input, null).title

    /**
     *
     * ① 去文件扩展名 → ② 去尾部方括号标签（[FLAC] 之类） → ③ 去「01.」「Track 2」前缀。
     *
     * 注意与旧实现不同：括号**不是整段删**，只有尾部那类标签会被删。
     */
    fun stripNoise(input: String?): String {
        if (input == null) return ""
        var s = input.trim()
        s = EXTENSION.replace(s, "")
        s = BRACKET_TAG.replace(s, "")
        s = TRACK_PREFIX.replaceFirst(s, "")
        return s.trim()
    }

    /** 小写 + 去掉所有标点与空白 + 繁简汉字归一化折合（不改动 UI 展示原文）。 */
    fun normalize(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        return CjkSimplifiedFolder.fold(PUNCT_OR_SPACE.replace(input.lowercase(), ""))
    }

    /** 判断某行是否为作词/作曲/编曲/混音/OP/SP/版权声明等演职员或非演唱标注行。 */
    fun isCreditSentence(input: String?): Boolean =
        LyricContentCleaner.isCreditOrNoticeText(input)

    /**
     * 歌词单句归一化：剥除对唱/合唱角色前缀（如 `"李：你那么爱她"` -> `"你那么爱她"`），
     * 同时保留 `"曲：林隆璇"` 等演职员标签不被误剥，再做标点空白消除与繁简折合。
     */
    fun normalizeLyricSentence(input: String?): String {
        val raw = input?.trim()?.trimEnd('.', '…').orEmpty()
        if (raw.isEmpty()) return ""
        val m = ROLE_PREFIX_REGEX.matchEntire(raw)
        if (m != null) {
            val role = m.groupValues[1].trim().lowercase()
            val body = m.groupValues[2].trim()
            if (role !in CREDIT_PREFIX_SET && !LyricContentCleaner.isCreditPrefixKey(role) && body.length >= 2) {
                return normalize(body)
            }
        }
        return normalize(raw)
    }

    /** 拆分多歌手集合（顺序无关：`"李圣杰/林隆璇"` 与 `"林隆璇、李圣杰"` 解析为相同集合）。 */
    fun splitArtistTokens(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(ARTIST_TOKEN_SPLIT)
            .map { normalize(it) }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    /**
     * 多歌手顺序无关匹配关系：
     * - `-1`：任一侧为空（中性，不扣分）
     * - `2`：完全一致（含双歌手/多歌手顺序颠倒，如 `"李圣杰/林隆璇"` vs `"林隆璇、李圣杰"`）
     * - `1`：部分重合或子串包含（如合唱原版 vs 其中一位歌手标名单名）
     * - `0`：歌手不匹配
     */
    fun artistRelation(wantArtist: String?, gotArtist: String?): Int {
        val wa = normalize(wantArtist)
        val ga = normalize(gotArtist)
        if (wa.isEmpty() || ga.isEmpty()) return -1
        if (wa == ga) return 2
        val wTokens = splitArtistTokens(wantArtist)
        val gTokens = splitArtistTokens(gotArtist)
        if (wTokens.isNotEmpty() && gTokens.isNotEmpty()) {
            if (wTokens == gTokens) return 2
            if (wTokens.any { it in gTokens }) return 1
        }
        if (wa.contains(ga) || ga.contains(wa)) return 1
        return 0
    }

    /**
     *
     *
     * QQ 音乐的接口有时会把 JSON 包在 JSONP 回调里（`callback({...})`），
     * 这里截出第一对大括号之间的 JSON 主体。
     */
    fun firstJsonCallback(raw: String?): String {
        if (raw == null) return ""
        val s = raw.trim()
        val i = s.indexOf('{')
        val j = s.lastIndexOf('}')
        return if (i < 0 || j <= i) s else s.substring(i, j + 1)
    }

    /** 歌曲 id：4 位以上的纯数字，且左右不挨着字母/数字。 */
    private val SONG_ID = Regex("(?<![A-Za-z0-9])(\\d{4,})(?![A-Za-z0-9])")

    /**
     * 从 mediaId / URI 里抠出歌曲 id。
     *
     * 网易系来源（网易云音乐）拿到的 mediaId 里通常就带歌曲 id，
     * 可以直接按 id 取歌词。
     *
     * BUG-20261205-01：网易云车机版 3.2 的 `mediaId` 形如 `599536270_165364`（歌单/用户前缀 + 歌曲 ID），
     * 之前 `find()` 误取了第一段 `599536270`，导致直连查回 `[00:00.00]暂无歌词` 并抢先赢得竞速。
     * 改为取最后一段数字 ID（单段 ID 如 `165364` / `song:165364` 行为不变）。
     */
    fun parseSongId(raw: String?): Long {
        if (raw.isNullOrBlank()) return -1L
        val m = SONG_ID.findAll(raw.trim()).lastOrNull() ?: return -1L
        return m.groupValues[1].toLongOrNull() ?: -1L
    }

    fun hasVersionNoise(input: String?): Boolean =
        VERSION_NOISE.matches(input?.lowercase() ?: "")

    /** 播客期数 / 章节 / 结构化标题特征（如 `134. 甘肃往事：…`、`第12期…`、`EP08 …`、`《…》`、`【…】`），绝不当成滚动歌词。 */
    private val STRUCTURED_OR_PODCAST_TITLE = Regex(
        """^(\d{1,4}[\.、\s：:｜|\-]|第\s*[0-9一二三四五六七八九十百千万]+\s*[期集话讲回章节卷]|(ep|vol|no)\.?\s*\d+)""",
        RegexOption.IGNORE_CASE,
    )

    private fun looksLikeEpisodeOrStructuredTitle(t: String): Boolean {
        if (STRUCTURED_OR_PODCAST_TITLE.containsMatchIn(t)) return true
        return t.contains("：") || t.contains(":") || t.contains("｜") || t.contains("|") ||
            t.contains("《") || t.contains("【")
    }

    fun looksLikeLyricLine(input: String?): Boolean {
        if (input == null) return false
        val t = input.trim()
        if (t.length < 6) return false
        if (t.contains(" - ") || t.contains(" – ") || t.contains(" — ")) return false
        if (looksLikeEpisodeOrStructuredTitle(t)) return false
        if (cjkCount(t) < 6) return false
        return t.contains("，") || t.contains("。") || t.contains("？") || t.contains("！") ||
            t.contains(",") || t.contains("...") || t.contains("…") || t.contains("、")
    }

    /**
     * 「这串文字更像一句歌词而不是歌名」→ 视为**不稳定标题**。
     *
     * 注意避免误杀播客期数标题（如 `134. 甘肃往事：留在时间缝隙里的十一人`）和正常中文长歌名：
     * 命中播客/结构化标题特征的一律放行；无句末/句中标点时仅把超长句子（≥24字且≥16汉字）视作歌词。
     */
    fun isLikelyLyricTitle(input: String?): Boolean {
        if (input == null || input.trim().isEmpty()) return true
        val t = input.trim()
        if (looksLikeEpisodeOrStructuredTitle(t)) return false
        if (looksLikeLyricLine(t)) return true
        val hasPunctuation = t.contains("，") || t.contains("。") || t.contains("；") ||
            t.contains("！") || t.contains("、") || t.contains("…") || t.contains("...") ||
            t.contains(",")
        if (!hasPunctuation) {
            if (t.length >= 24 && !t.contains(" - ") && !t.contains(" – ") &&
                !t.contains(" — ") && !t.contains("-")
            ) {
                if (cjkCount(t) >= 16) return true
            }
            return false
        }
        return true
    }

    fun isPlaceholderLyricText(input: String?): Boolean {
        if (input == null) return true
        val t = input.trim()
        return t.isEmpty() || t == "暂无歌词" || t == "纯音乐，请欣赏" || t == "纯音乐请欣赏" ||
            t == "此歌曲为没有填词的纯音乐，请您欣赏"
    }

    /** 至少有一行不是占位文案。 */
    fun isUsableLyric(lines: List<LyricLine>?): Boolean {
        if (lines.isNullOrEmpty()) return false
        return lines.any { !isPlaceholderLyricText(it.text) }
    }

    /** 这类来源的「标题」字段不可信。 */
    fun isLyricTitleSource(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        val lower = pkg.lowercase()
        return lower.contains("aiquting") || lower.contains("qqmusictv") ||
            lower.contains("wecarflow") || lower.contains("ecarx.multimedia") ||
            lower.contains("bluetooth") || lower.contains("btmusic") || lower.contains(".bt.") ||
            lower.contains("a2dp") || lower.contains("avrcp") || lower.contains("usb") ||
            lower.contains("udisk") || lower.contains("u-disk") || lower.contains("localmusic") ||
            lower.contains("local.music") || lower.contains("local_music") ||
            (lower.contains("multimedia") && (lower.contains("local") || lower.contains("usb"))) ||
            (lower.contains("ecarx") && lower.contains("music") &&
                (lower.contains("local") || lower.contains("usb") || lower.contains("file")))
    }

    /**
     *
     *
     * 标题：完全相同 100；互相包含 55；否则 -80。
     * 歌手：完全相同 +70；互相包含 +45；否则 -45（仅当两边都非空）。
     * 时长：差 ≤2s +35；≤5s +30；≤15s +5；否则 -20。
     * 版本噪声：候选带噪声（伴奏/翻唱/live…）而期望不带 → 再 -60。
     */
    fun score(
        wantTitle: String,
        wantArtist: String,
        wantDurationMs: Long,
        gotTitle: String,
        gotArtist: String,
        gotDurationMs: Long,
    ): Int {
        val wa = SongTitleAnatomy.parse(wantTitle)
        val ga = SongTitleAnatomy.parse(gotTitle)
        if (wa.rawNormalized.isEmpty() || ga.rawNormalized.isEmpty()) return EMPTY_SCORE
        val sameArrangement = wa.arrangementTags == ga.arrangementTags
        var s = when {
            wa.rawNormalized == ga.rawNormalized -> 100
            wa.base.isNotEmpty() && wa.base == ga.base && sameArrangement -> 98
            (wa.base.isNotEmpty() && ga.base.isNotEmpty() &&
                (wa.base == ga.base || wa.base.contains(ga.base) || ga.base.contains(wa.base))) ||
                wa.rawNormalized.contains(ga.rawNormalized) ||
                ga.rawNormalized.contains(wa.rawNormalized) -> 55
            else -> -80
        }
        when (artistRelation(wantArtist, gotArtist)) {
            2 -> s += 70
            1 -> s += 45
            0 -> s -= 45
        }
        if (wantDurationMs > 0 && gotDurationMs > 0) {
            val diff = kotlin.math.abs(wantDurationMs - gotDurationMs)
            s += when {
                diff <= 2000L -> 35
                diff <= 5000L -> 30
                diff <= 15000L -> 5
                else -> -20
            }
        }
        return when {
            !sameArrangement -> s - 60
            !hasVersionNoise(wantTitle) && hasVersionNoise(gotTitle) -> s - 60
            else -> s
        }
    }

    /**
     *
     * 有 mediaId 就用 `id:<mediaId>`；否则用 `t:<标题>`（标题为空时用「未知歌曲」）。
     */
    fun buildSongKey(mediaId: String?, title: String?): String {
        val id = mediaId?.trim() ?: ""
        if (id.isNotEmpty() && id != "0" && id != "-1") return "id:$id"
        val t = title?.trim() ?: ""
        return "t:" + if (t.isEmpty()) "未知歌曲" else t
    }

    /**
     * **粗**匹配歌名。
     *
     * 归一化后相等 / 互相包含 → 命中；否则把数字都去掉再比一次
     * （「夜航星」对「夜航星 2」这类同名不同版本能匹配上）。
     *
     * 酷狗旧接口兜底用它挑文件 hash。
     */
    fun titleRoughlyMatches(want: String?, got: String?): Boolean {
        val a = normalize(want)
        val b = normalize(got)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b || a.contains(b) || b.contains(a)) return true
        val a2 = a.replace(DIGITS, "")
        val b2 = b.replace(DIGITS, "")
        if (a2.isEmpty() || b2.isEmpty()) return false
        return a2.contains(b2) || b2.contains(a2)
    }

    private fun cjkCount(s: String): Int {
        var n = 0
        for (c in s) {
            if (c.code in 19968..40959) n++
        }
        return n
    }
}

/**
 * 车载 T-Box 4G 网络下 `c.y.qq.com` 网页接口快速熔断器：
 * 实车诊断日志证实 E03 车载网络访问 `c.y.qq.com` 常出现连续超时或 HTTP 500，导致封面与在线搜词每次白等 3 秒并刷 WARN；
 * 连续失败 2 次后熔断冷却 10 分钟，期间秒级直走酷狗/网易云通道，恢复可用后自动闭合。
 */
object QqWebCircuitBreaker {
    const val QQ_CONNECT_TIMEOUT_MS = 1_600
    const val QQ_READ_TIMEOUT_MS = 1_800
    private const val TRIP_THRESHOLD = 2
    private const val COOLDOWN_MS = 10 * 60_000L

    @Volatile
    private var consecutiveFailures: Int = 0
    @Volatile
    private var openUntilMs: Long = 0L

    fun isOpen(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < openUntilMs

    @Synchronized
    fun recordSuccess() {
        consecutiveFailures = 0
        openUntilMs = 0L
    }

    @Synchronized
    fun recordFailure(nowMs: Long = System.currentTimeMillis()): Boolean {
        consecutiveFailures++
        if (consecutiveFailures >= TRIP_THRESHOLD) {
            val newlyTripped = nowMs >= openUntilMs
            openUntilMs = nowMs + COOLDOWN_MS
            return newlyTripped
        }
        return false
    }
}

/**
 * MediaMetadata 的取值链（纯 Kotlin 快照，便于 JVM 单测）。
 *
 *
 * - `resolveTrackName`
 * - `resolveArtistName`
 * - `hasMetadata` MusicSessionTracker:332-337
 */
object MediaText {

    /** MediaMetadata / MediaDescription 的纯数据快照。 */
    data class Meta(
        val title: String = "",
        val displayTitle: String = "",
        val artist: String = "",
        val albumArtist: String = "",
        val album: String = "",
        val subtitle: String = "",
        val descriptionTitle: String = "",
        val mediaId: String = "",
        val durationMs: Long = 0L,
        /**
         * 车机会话给的封面 URI。
         *
         *
         * 两个都没有才落到网络搜索（`CoverArtSearch`）。
         */
        val artworkUri: String = "",
        /**
         * 播放器自带的歌词。
         *
         * **没有**这条通道（它读 `MediaDescription` 只取 title / subtitle）
         * 这里作为增强补上；只有能解析出带时间戳的 LRC 才认。
         */
        val playerLyric: String = "",
    )

    /** TITLE 或 DISPLAY_TITLE 任一非空。 */
    fun hasMetadata(meta: Meta?): Boolean =
        meta != null && (meta.title.isNotEmpty() || meta.displayTitle.isNotEmpty())

    /** 「不稳定标题」= 更像一句歌词。 */
    fun unstableTitle(title: String?): Boolean = LyricMatch.isLikelyLyricTitle(title)

    /**
     * 「没有歌」的占位标题 —— 不是真歌名，别拿它去联网搜封面 / 歌词。
     *
     * ## 为什么需要
     *
     * 真车诊断包（2.0.16-preview 4377）里，蓝牙刚连上、A2DP 的 AVRCP 通道还没
     * 开始补发元数据时，车机会话报的是 `Not Provided`。我们把它当歌名去搜，
     * 结果搜到一首同名无关曲目（日志里 `score=100 gotTitle=Not Provided`），
     * 于是导航页音乐卡先显示一张**错的封面**，真封面到了再换掉 —— 又是一次闪。
     *
     * ## 口径
     *
     * 只认几家车机/蓝牙栈真会给的写法；宁可漏判（多搜一次），
     * 也不要把 "Unknown" 这类**可能是真歌名**的词一律拉黑 ——
     * 所以除了空串与自家「暂无播放」，其余都要求**整串完全相等**。
     */
    fun isPlaceholderTrackTitle(title: String?): Boolean {
        val t = title?.trim().orEmpty()
        if (t.isEmpty() || t == MusicSessionTracker.NO_PLAYBACK) return true
        val lower = t.lowercase()
        return lower == "not provided" || lower == "unknown" ||
            lower == "unknown title" || lower == "<unknown>" || lower == "no title" ||
            lower == "无" || t == "未知"
    }

    /**
     * 从原始 `METADATA_KEY_TITLE` 里认出「当前正在唱的歌词行」。
     *
     * （纯函数，便于 JVM 单测）。
     *
     * ## 背景
     *
     * QQ 音乐车机版这类「歌词型来源」把**当前歌词行**放进 `METADATA_KEY_TITLE`，
     * 真歌名放进 `DISPLAY_TITLE` / `MediaDescription.title`。
     * 于是原始 TITLE 有三种可能：
     *
     * 1. 一句歌词（绝大多数时候）；
     * 2. 真歌名（有些 App 两个字段填一样）；
     * 3. 「歌名 - 歌手」（切歌那一瞬间会这样）。
     *
     * 只有第 1 种才是「当前句」，第 2、3 种必须排除掉 ——
     * 否则界面会在唱到第一句之前显示「怎么我睡不着你也不来救我 - 焦迈奇」。
     *
     * ## 为什么不用「像不像歌词」来判
     *
     * [LyricMatch.isLikelyLyricTitle] 要求**有标点或 ≥16 字**，
     * 而真机上的歌词行长这样：「近日我体内寂寞癌细胞恶化」（12 字、无标点）
     * —— 用它判会把真歌词行判成歌名。
     * 所以这里改用**与歌名 / 歌手比对**的硬判据，不猜。
     *
     * @param rawTitle 原始 `METADATA_KEY_TITLE`
     * @param resolvedTitle 本次解析出来的真歌名
     * @param artist 本次解析出来的歌手
     * @param pkg 来源包名（只有「歌词型来源」才会报当前句）
     * @return 认得出的当前歌词行；认不出返回空串
     */
    fun playerCurrentLine(
        rawTitle: String,
        resolvedTitle: String,
        artist: String,
        pkg: String,
    ): String {
        // 不是「歌词型来源」→ TITLE 就是歌名，不可能是歌词行
        if (!LyricMatch.isLyricTitleSource(pkg)) return ""
        val t = rawTitle.trim()
        if (t.isEmpty()) return ""
        val song = resolvedTitle.trim()
        // 第 2 种：跟真歌名一模一样 → 那是歌名不是歌词
        if (song.isNotEmpty() && t == song) return ""
        // 第 3 种：「歌名 - 歌手」/「歌手 - 歌名」→ 切歌瞬间的格式，也不是歌词
        val who = artist.trim()
        if (song.isNotEmpty() && who.isNotEmpty()) {
            if (t == "$song - $who" || t == "$who - $song") return ""
        }
        return t
    }

    /**
     * 「稳定歌名」（纯函数）。
     *
     * `lastTitle` 只保存**稳定**标题 —— 不稳定标题（更像一句歌词）
     * 一律当作没有歌名。持久化上次歌曲状态时用的是这个值
     * （写的是 `this.lastTitle`）。
     */
    fun stableSongTitle(title: String?): String {
        if (title.isNullOrBlank()) return ""
        val t = title.trim()
        if (unstableTitle(t)) return ""
        return t
    }

    private val CJK_REGEX = Regex("""[\u4e00-\u9fff]""")
    private val SPACED_DASH_REGEX = Regex("""\s+[-–—]\s+""")

    private fun Char.isAsciiAlnum(): Boolean =
        (this in 'a'..'z') || (this in 'A'..'Z') || (this in '0'..'9')

    /**
     * 拆分移动端「车载蓝牙歌词」写入 `METADATA_KEY_ARTIST` 的 `"<真歌名>-<真歌手>"` 组合串：
     * - 支持紧凑中文组合（如 `"我是如此相信-周杰伦"`、`"遗憾-许美静"`、`"Mojito-周杰伦"`、`"给我一个理由忘记-A-Lin"`）；
     * - 支持带空白分隔的组合（如 `"Shape of You - Ed Sheeran"`、`"Re-born - 周杰伦"`）；
     * - 绝不切分中点 `·`（保护 `"长谈·脱不花"`、`"卡尔·萨根"`）与纯英文无空格连字符艺名（保护 `"A-Lin"`、`"G-Dragon"`、`"Jay-Z"`）。
     */
    fun splitAvrcpTitleArtistCombo(raw: String?): Pair<String, String>? {
        val s = raw?.trim().orEmpty()
        if (s.isEmpty() || isPlaceholderTrackTitle(s)) return null

        // 1) 优先按带两侧空白的 ` - ` 从右侧切分
        val spacedMatches = SPACED_DASH_REGEX.findAll(s).toList()
        if (spacedMatches.isNotEmpty()) {
            val lastMatch = spacedMatches.last()
            val left = s.substring(0, lastMatch.range.first).trim()
            val right = s.substring(lastMatch.range.last + 1).trim()
            if (left.isNotEmpty() && right.isNotEmpty() &&
                !isPlaceholderTrackTitle(left) && !isPlaceholderTrackTitle(right)
            ) {
                return left to right
            }
        }

        // 2) 紧凑无空格连字符：
        //    a) 含中文字符时，仅在非纯英文/数字词内连字符处从右侧切分（保护 `给我一个理由忘记-A-Lin`）；
        //    b) 纯英文时（如实车 `Communication-The Cardigans`），仅在总串包含多词空格且非连字符教名前缀时单点切分（保护 `A-Lin` / `G-Dragon` / `Jean-Michel Jarre`）。
        if (!CJK_REGEX.containsMatchIn(s)) {
            if (!s.contains(' ')) return null
            val dashCount = s.count { it == '-' || it == '–' || it == '—' }
            if (dashCount != 1) return null
            val idx = s.indexOfFirst { it == '-' || it == '–' || it == '—' }
            if (idx <= 1 || idx >= s.lastIndex - 1) return null
            val left = s.substring(0, idx).trim()
            val right = s.substring(idx + 1).trim()
            val givenPrefixes = setOf("jean", "anne", "marie", "pierre", "saint", "st")
            if (!left.contains(' ') && left.lowercase() in givenPrefixes) return null
            if (left.isNotEmpty() && right.isNotEmpty() &&
                !isPlaceholderTrackTitle(left) && !isPlaceholderTrackTitle(right)
            ) {
                return left to right
            }
            return null
        }
        var splitIdx = -1
        for (i in s.lastIndex downTo 1) {
            val ch = s[i]
            if (ch == '-' || ch == '–' || ch == '—') {
                if (i >= s.lastIndex) continue
                val prev = s[i - 1]
                val next = s[i + 1]
                if (!(prev.isAsciiAlnum() && next.isAsciiAlnum())) {
                    splitIdx = i
                    break
                }
            }
        }
        if (splitIdx <= 0 || splitIdx >= s.lastIndex) return null
        val left = s.substring(0, splitIdx).trim()
        val right = s.substring(splitIdx + 1).trim()
        if (left.isEmpty() || right.isEmpty() ||
            isPlaceholderTrackTitle(left) || isPlaceholderTrackTitle(right)
        ) {
            return null
        }
        return left to right
    }

    /**
     * 当 `DISPLAY_TITLE` 为空（如蓝牙 AVRCP）且 `ARTIST` 携带 `"<真歌名>-<真歌手>"` 时直接提取权威真歌名，
     * 避免半途接入或切歌首帧就是歌词句时把第一句歌词误锁成歌名。
     */
    fun extractAvrcpComboSong(meta: Meta?): String? {
        if (meta == null || meta.displayTitle.isNotBlank()) return null
        val raw = meta.artist.ifBlank { meta.albumArtist.ifBlank { meta.subtitle } }
        return splitAvrcpTitleArtistCombo(raw)?.first
    }

    fun hasTitleArtistSeparator(value: String): Boolean =
        value.contains('-') || value.contains('–') || value.contains('—') ||
            value.contains('·') || value.contains('•') || value.contains('‧')

    fun looksLikeTitleArtistCombo(
        value: String?,
        artist: String?,
        title: String?,
        fallback: String?,
    ): Boolean {
        if (value.isNullOrEmpty()) return false
        val t = value.trim()
        if (splitAvrcpTitleArtistCombo(t) != null) return true
        if (!hasTitleArtistSeparator(t)) return false
        var titleRef = title
        if (titleRef.isNullOrEmpty()) titleRef = fallback
        if (!titleRef.isNullOrEmpty() && !unstableTitle(titleRef) && t.contains(titleRef.trim())) return true
        val a = artist
        if (!a.isNullOrEmpty() && t.contains(a.trim()) && t.length > a.trim().length + 2) {
            return true
        }
        return false
    }

    fun unwrapTitleArtistCombo(value: String?, displayTitle: String?, title: String?): String {
        if (value.isNullOrEmpty()) return value.orEmpty()
        splitAvrcpTitleArtistCombo(value)?.let { return it.second }
        if (!looksLikeTitleArtistCombo(value, null, displayTitle, title)) return value
        val parts = value.trim().split(Regex("""\s*[-–—·•‧]\s*"""), limit = 2)
        return if (parts.size != 2 || parts[1].isEmpty()) value else parts[1].trim()
    }

    fun firstStableSongTitle(primary: String?, secondary: String?): String? {
        if (!primary.isNullOrEmpty() && !isPlaceholderTrackTitle(primary) && !unstableTitle(primary)) return primary
        if (secondary.isNullOrEmpty() || isPlaceholderTrackTitle(secondary) || unstableTitle(secondary)) return null
        return secondary
    }

    /**
     *
     * - 普通来源：MediaDescription.title → TITLE（跳过 `Not Provided` 等占位标题）；
     * - 「歌词型来源」（本地/蓝牙/USB 等）：优先认 `ARTIST` 中的 `"<歌名>-<歌手>"` 蓝牙歌词权威歌名，
     *   其次 DISPLAY_TITLE → TITLE（跳过占位标题与不稳定标题），并在允许回退时保留上一首歌名。
     */
    fun resolveTrackName(
        meta: Meta?,
        lastTitle: String?,
        lyricTitleSource: Boolean,
        allowFallback: Boolean,
    ): String? {
        val cleanLast = lastTitle?.takeUnless { isPlaceholderTrackTitle(it) }
        if (meta == null) return if (cleanLast.isNullOrEmpty()) null else cleanLast
        if (!lyricTitleSource) {
            if (meta.descriptionTitle.isNotEmpty() && !isPlaceholderTrackTitle(meta.descriptionTitle)) {
                return meta.descriptionTitle
            }
            if (meta.title.isNotEmpty() && !isPlaceholderTrackTitle(meta.title)) {
                return meta.title
            }
            return meta.descriptionTitle.ifEmpty { meta.title }
        }
        val comboSong = extractAvrcpComboSong(meta)
        if (!comboSong.isNullOrEmpty()) return comboSong
        if (!allowFallback && !cleanLast.isNullOrEmpty()) return cleanLast
        val first = firstStableSongTitle(meta.displayTitle, meta.title)
        if (!first.isNullOrEmpty()) return first
        if (cleanLast.isNullOrEmpty()) {
            if (meta.displayTitle.isNotEmpty() && !isPlaceholderTrackTitle(meta.displayTitle)) {
                return meta.displayTitle
            }
            if (meta.title.isNotEmpty() && !isPlaceholderTrackTitle(meta.title)) {
                return meta.title
            }
            return meta.displayTitle.ifEmpty { meta.title }
        }
        return cleanLast
    }

    /**
     *
     * ARTIST → ALBUM_ARTIST → MediaDescription.subtitle → ALBUM_ARTIST 兜底；
     * 「歌词型来源」还会把「歌名 - 歌手」这类组合串拆出歌手部分。
     */
    fun resolveArtistName(meta: Meta?, lyricTitleSource: Boolean): String? {
        if (meta == null) return null
        val display = meta.displayTitle
        val title = meta.title
        val artist = meta.artist
        if (lyricTitleSource) {
            if (artist.isNotEmpty()) return unwrapTitleArtistCombo(artist, display, title)
            if (meta.albumArtist.isNotEmpty()) return unwrapTitleArtistCombo(meta.albumArtist, display, title)
        }
        val subtitle = meta.subtitle
        if (subtitle.isNotEmpty()) {
            if (!lyricTitleSource || !looksLikeTitleArtistCombo(subtitle, artist, display, title)) {
                return subtitle
            }
            val unwrapped = unwrapTitleArtistCombo(subtitle, display, title)
            if (unwrapped != subtitle) return unwrapped
        }
        return if (artist.isNotEmpty()) artist else meta.albumArtist
    }
}

/**
 * QQ 车机歌词广播
 *
 *
 * **只**认一个固定 extra、**只**认 `command.method == "update_lyric"`
 * 且要求当前绑定的是 QQ 音乐 —— 解析逻辑单独抽出来是为了能纯 JVM 单测。
 */
object QqLyric {

    const val ACTION = "com.tencent.qqmusiccar.action.PLAY_COMMAND_SEND_FOR_THIRD"

    const val EXTRA = "com.tencent.qqmusiccar.EXTRA_COMMAND_DATA"

    /** 只解析 `command.method == "update_lyric"` 的 `data.lyric`，其余一律返回空串。 */
    fun parseLyric(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val root = JsonLite.parseObject(raw) ?: return ""
        val command = root["command"] as? Map<String, Any?> ?: return ""
        if (JsonLite.str(command, "method") != "update_lyric") return ""
        val data = command["data"] as? Map<String, Any?> ?: return ""
        return JsonLite.str(data, "lyric")
    }

    fun isQqMusicPackage(pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        val lower = pkg.lowercase()
        if (lower.contains("wecarflow") || lower.contains("aiquting") || lower.contains("qqmusictv")) return false
        return lower.contains("qqmusic")
    }
}

/**
 * 从封面取强调色。
 *
 * 打分 = ((v * 0.65) + 0.35) * s²，在封面 10%..90% 区域按 1/16 步长采样，
 * 取分数最高的那个像素的色相，饱和度/明度分别抬到 ≥0.72 / ≥0.78。
 */
object CoverAccent {

    /** 0xFFB8743A。 */
    const val DEFAULT_ACCENT = 0xFFB8743A.toInt()

    /** 从一批 ARGB 像素里挑强调色（纯逻辑，可单测）。 */
    fun pick(pixels: IntArray): Int {
        if (pixels.isEmpty()) return DEFAULT_ACCENT
        var best = 0f
        var bestH = 0f
        var bestS = 0f
        var bestV = 0f
        for (p in pixels) {
            if ((p ushr 24) < 80) continue
            val hsv = rgbToHsv(p)
            val score = ((hsv[2] * 0.65f) + 0.35f) * hsv[1] * hsv[1]
            if (hsv[2] >= 0.12f && score > best) {
                best = score
                bestH = hsv[0]
                bestS = hsv[1]
                bestV = hsv[2]
            }
        }
        if (best < 0.04f) return DEFAULT_ACCENT
        val s = maxOf(0.72f, minOf(1.0f, bestS * 1.12f))
        val v = maxOf(0.78f, minOf(1.0f, bestV * 1.08f))
        return hsvToColor(bestH, s, v)
    }

    /** 从封面位图采样（10%..90% 区域，步长 宽/16、高/16）。 */
    fun sample(bitmap: Bitmap?): Int {
        val bmp = bitmap ?: return DEFAULT_ACCENT
        val w = bmp.width
        val h = bmp.height
        if (w < 2 || h < 2) return DEFAULT_ACCENT
        val stepX = maxOf(1, w / 16)
        val stepY = maxOf(1, h / 16)
        val pixels = ArrayList<Int>(256)
        var y = h / 10
        while (y < (h * 9) / 10) {
            var x = w / 10
            while (x < (w * 9) / 10) {
                pixels.add(bmp.getPixel(x, y))
                x += stepX
            }
            y += stepY
        }
        return pick(pixels.toIntArray())
    }

    private fun rgbToHsv(color: Int): FloatArray {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val v = max
        val s = if (max <= 0f) 0f else d / max
        var h = 0f
        if (d > 0f) {
            h = when (max) {
                r -> ((g - b) / d) % 6f
                g -> ((b - r) / d) + 2f
                else -> ((r - g) / d) + 4f
            } * 60f
            if (h < 0f) h += 360f
        }
        return floatArrayOf(h, s, v)
    }

    private fun hsvToColor(h: Float, s: Float, v: Float): Int {
        val c = v * s
        val hp = (((h % 360f) + 360f) % 360f) / 60f
        val x = c * (1f - kotlin.math.abs(hp % 2f - 1f))
        val m = v - c
        val rgb = when (hp.toInt()) {
            0 -> floatArrayOf(c, x, 0f)
            1 -> floatArrayOf(x, c, 0f)
            2 -> floatArrayOf(0f, c, x)
            3 -> floatArrayOf(0f, x, c)
            4 -> floatArrayOf(x, 0f, c)
            else -> floatArrayOf(c, 0f, x)
        }
        val r = ((rgb[0] + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val g = ((rgb[1] + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        val b = ((rgb[2] + m) * 255f + 0.5f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
