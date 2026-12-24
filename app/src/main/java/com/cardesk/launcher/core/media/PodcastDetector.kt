package com.cardesk.launcher.core.media

import java.util.Locale

/**
 * 蓝牙播客 / 有声书 / 长访谈识别与排版提取（纯逻辑，支持 JVM 单元测试）。
 *
 * 解决痛点：
 * 1. E03 蓝牙 AVRCP 经常分批推送元数据（部分帧 `durationMs == 0` 或 `artist == ""`、仅带 `queueTitle`），
 *    仅靠 `duration >= 20min` 会漏判带期数的播客（如 `134. 甘肃往事：留在时间缝隙里的十一人`），
 *    导致浪费 4G 流量搜歌词并落入突兀的「此歌曲为没有填词的纯音乐，请您欣赏」；
 * 2. 识别为播客 / 有声节目后，为 `-1` 屏中央舞台与 `0` 屏媒体卡提供清爽的栏目胶囊、双行主副标题与剩余时长摘要。
 */
object PodcastDetector {

    /** 15 分钟及以上的音频默认视为播客 / 有声书 / 长节目。 */
    const val MIN_PODCAST_DURATION_MS: Long = 15L * 60_000L

    private val SPOKEN_PKG_KEYWORDS = arrayOf(
        "xiaoyuzhou",
        "podcast",
        "ximalaya",
        "ting",
        "qingting",
        "dedao",
        "igetget",
        "weread",
        "lazyaudio",
        "audible",
        "castro",
        "overcast",
        "pocketcasts",
    )

    private val SPOKEN_META_KEYWORDS = arrayOf(
        "播客",
        "podcast",
        "有声",
        "听书",
        "讲书",
        "评书",
        "相声",
        "脱口秀",
        "故事会",
        "电台",
        "圆桌",
        "访谈",
        "夜话",
        "杂谈",
    )

    /** 明确期数前缀：`EP12`、`Vol.08`、`No.134`、`#42`。 */
    private val EP_PREFIX_REGEX = Regex(
        """^(?:EP|Ep|ep|E|VOL|Vol|vol|NO|No|no|#)\s*\.?\s*\d{1,4}(?:\s*[\.、:：｜|\-\s]\s*\S+.*)?$""",
    )

    /** 中文期/集/讲/章/回前缀：`第134期`、`第三章`、`第08讲`。 */
    private val CN_EP_REGEX = Regex(
        """^第\s*[0-9一二三四五六七八九十百千万零两]+\s*[期集讲章回篇季]\s*[\.、:：｜|\-\s]*\S+.*$""",
    )

    /** 数字编号播客标题：`134. 甘肃往事：留在时间缝隙里的十一人`（要求带分隔标点且总长 ≥ 9，避免误伤 `1973` 等短歌名）。 */
    private val NUM_DOT_EP_REGEX = Regex(
        """^\d{1,4}\s*[\.、]\s*\S+.*$""",
    )

    private val FM_TOKEN_REGEX = Regex("""(?i)(?:^|[\s·\-_|｜])FM(?:$|[\s·\-_|｜0-9])""")

    private val SUBTITLE_DELIMITERS = arrayOf("：", ": ", "｜", " | ", " —— ", " — ", " - ")

    fun isPodcastOrSpoken(
        title: String?,
        artist: String? = null,
        album: String? = null,
        durationMs: Long = 0L,
        pkg: String? = null,
    ): Boolean {
        val t = title?.trim().orEmpty()
        if (t.isEmpty() || MediaText.isPlaceholderTrackTitle(t)) return false

        if (durationMs >= MIN_PODCAST_DURATION_MS) return true

        val p = pkg?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (p.isNotEmpty() && SPOKEN_PKG_KEYWORDS.any { p.contains(it) }) return true

        val ar = artist?.trim().orEmpty()
        val al = album?.trim().orEmpty()
        if (containsSpokenKeyword(ar) || containsSpokenKeyword(al) || containsSpokenKeyword(t)) {
            return true
        }

        if (EP_PREFIX_REGEX.matches(t) || CN_EP_REGEX.matches(t)) return true

        if (NUM_DOT_EP_REGEX.matches(t)) {
            val hasColonOrBar = SUBTITLE_DELIMITERS.any { t.contains(it) }
            if (hasColonOrBar || t.length >= 11) return true
        }

        return false
    }

    fun isPodcastOrSpoken(track: TrackInfo?): Boolean {
        if (track == null) return false
        return isPodcastOrSpoken(
            title = track.title,
            artist = track.artist,
            album = track.album,
            durationMs = track.durationMs,
            pkg = track.pkg,
        )
    }

    private fun containsSpokenKeyword(raw: String): Boolean {
        if (raw.isBlank() || MediaText.isPlaceholderTrackTitle(raw)) return false
        val lower = raw.lowercase(Locale.ROOT)
        if (SPOKEN_META_KEYWORDS.any { lower.contains(it) }) return true
        return FM_TOKEN_REGEX.containsMatchIn(raw)
    }

    /**
     * 提取顶部栏目胶囊文案：优先展示播客节目名（如 `播客 · 霓达播客`），无歌手时退回专辑/队列名或来源标签。
     */
    fun showBadge(artist: String?, album: String?, sourceLabel: String = "蓝牙音频"): String {
        val cleanArtist = artist?.trim().orEmpty().takeIf {
            it.isNotEmpty() && !MediaText.isPlaceholderTrackTitle(it) && it != "未知歌手"
        }
        val cleanAlbum = album?.trim().orEmpty().takeIf {
            it.isNotEmpty() && !MediaText.isPlaceholderTrackTitle(it)
        }
        val name = cleanArtist ?: cleanAlbum
        if (name == null) return "播客与有声 · $sourceLabel"
        return if (name.contains("播客") || name.contains("有声") || name.contains("电台") ||
            name.contains("听书") || FM_TOKEN_REGEX.containsMatchIn(name)
        ) {
            "播客 · $name"
        } else {
            "有声节目 · $name"
        }
    }

    /**
     * 将长单集标题优雅拆分为主标题 + 副标题两行（例如 `134. 甘肃往事` + `留在时间缝隙里的十一人`）。
     */
    fun splitEpisodeHeadline(title: String?, maxSingleLineLen: Int = 18): Pair<String, String> {
        val t = title?.trim().orEmpty()
        if (t.isEmpty()) return "暂无节目" to ""
        for (delim in SUBTITLE_DELIMITERS) {
            val idx = t.indexOf(delim)
            if (idx in 3..(t.length - delim.length - 2)) {
                val head = t.substring(0, idx).trim()
                val sub = t.substring(idx + delim.length).trim()
                if (head.isNotEmpty() && sub.isNotEmpty()) {
                    return head to sub
                }
            }
        }
        if (t.length <= maxSingleLineLen) return t to ""
        // 无显式分隔符的超长标题：优先在中间附近的空格或标点断行，否则均分两行
        val mid = t.length / 2
        var splitAt = -1
        for (offset in 0..6) {
            for (cand in intArrayOf(mid - offset, mid + offset)) {
                if (cand in 6 until (t.length - 4)) {
                    val ch = t[cand]
                    if (ch == ' ' || ch == '，' || ch == ',' || ch == '、' || ch == '·') {
                        splitAt = cand
                        break
                    }
                }
            }
            if (splitAt >= 0) break
        }
        return if (splitAt >= 0) {
            t.substring(0, splitAt).trim() to t.substring(splitAt + 1).trim()
        } else {
            val cut = maxSingleLineLen.coerceAtMost(t.length - 4).coerceAtLeast(8)
            t.substring(0, cut).trim() to t.substring(cut).trim()
        }
    }

    /**
     * 格式化底部进度与剩余时长摘要（支持超过 60 分钟的长节目）。
     */
    fun progressSummary(positionMs: Long, durationMs: Long, playing: Boolean): String {
        val dur = durationMs.coerceAtLeast(0L)
        val pos = positionMs.coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
        if (dur <= 0L) {
            return if (playing) {
                if (pos >= 1_000L) "已播 ${formatClock(pos)}  ·  长音频直通中" else "长音频直通播放中"
            } else {
                "已暂停  ·  长音频模式"
            }
        }
        val remainMin = ((dur - pos).coerceAtLeast(0L) + 30_000L) / 60_000L
        val totalMin = (dur + 30_000L) / 60_000L
        val prefix = if (playing) "已播 ${formatClock(pos)}" else "已暂停 ${formatClock(pos)}"
        return if (remainMin > 0L) {
            "$prefix  ·  还剩 $remainMin 分钟（共 $totalMin 分钟）"
        } else {
            "$prefix  ·  共 $totalMin 分钟"
        }
    }

    /**
     * 格式化时长文本：`< 60 分钟` 输出 `MM:SS`，`≥ 60 分钟` 输出 `H:MM:SS`。
     */
    fun formatClock(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }
}
