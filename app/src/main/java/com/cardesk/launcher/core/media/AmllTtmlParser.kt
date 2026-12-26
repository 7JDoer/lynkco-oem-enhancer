package com.cardesk.launcher.core.media

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Apple Music-like Lyrics (`amll-ttml-db`, `CC0-1.0` 公有领域) 逐字 TTML 解析器（纯 Kotlin 零 Android 依赖，可直接 JVM 单测）。
 *
 * 核心特性：
 * 1. 解析 `<p begin="..." end="...">` 行与 `<span begin="..." end="...">` 逐字时间轴，产出 [LyricTimeline]（含精确 [LyricWord]）；
 * 2. 深度感知剥离 `ttm:role="x-bg"`（背景和声，含内部嵌套 `<span>`）、`x-translation`（翻译）与 `x-roman`（罗马音），保持主唱行纯净；
 * 3. 自动区分 XML 换行缩进空白与英文单词间行内空格（如 `<span>So</span> <span>bye</span>`），反转义 XML 实体；
 * 4. 尾部接入 [LyricContentCleaner.stripCreditsAndNotices] 清理非演唱演职员与版权标注行。
 */
object AmllTtmlParser {

    /** 对唱长音跨句尾延容差（ms）：允许上一句尾字与下一句起唱合理交叠，同时拦截脏时间戳。 */
    private const val LINE_OVERLAP_TOLERANCE_MS = 4_000L

    private data class Piece(
        val text: String,
        val startMs: Long,
        val endMs: Long,
        val isWord: Boolean,
        val hasLineBreak: Boolean,
    )

    fun parse(raw: String?): LyricTimeline {
        if (raw.isNullOrBlank() || !raw.contains("<p", ignoreCase = true)) {
            return LyricTimeline(emptyList())
        }
        val lines = ArrayList<LyricLine>(64)
        val len = raw.length
        var cursor = 0

        while (cursor < len) {
            val lt = raw.indexOf('<', cursor)
            if (lt < 0) break

            if (raw.startsWith("<!--", lt)) {
                val endComment = raw.indexOf("-->", lt + 4)
                cursor = if (endComment < 0) len else endComment + 3
                continue
            }
            if (raw.startsWith("<![CDATA[", lt)) {
                val endCdata = raw.indexOf("]]>", lt + 9)
                cursor = if (endCdata < 0) len else endCdata + 3
                continue
            }

            val gt = findTagEnd(raw, lt + 1)
            if (gt < 0) break
            val tagBody = raw.substring(lt + 1, gt).trim()
            cursor = gt + 1

            if (!isOpeningTagNamed(tagBody, "p")) continue
            val selfClosingP = tagBody.endsWith("/")
            if (selfClosingP) continue

            val pRole = extractAttr(tagBody, "ttm:role").ifEmpty { extractAttr(tagBody, "role") }.lowercase()
            val pBeginMs = parseTimeMs(extractAttr(tagBody, "begin"))
            if (pRole.startsWith("x-")) {
                cursor = skipUntilClosingP(raw, cursor)
                continue
            }

            val parsedResult = parseInsideP(raw, cursor, pBeginMs)
            cursor = parsedResult.second
            parsedResult.first?.let { lines.add(it) }
        }

        if (lines.isEmpty()) return LyricTimeline(emptyList())
        val sorted = lines.sortedBy { it.timeMs }
        val checked = applyLineWindowCheck(sorted)
        return LyricTimeline(LyricContentCleaner.stripCreditsAndNotices(checked))
    }

    private fun parseInsideP(raw: String, startIndex: Int, pBeginMs: Long): Pair<LyricLine?, Int> {
        val len = raw.length
        var i = startIndex
        var ignoredDepth = 0
        var wordDepth = 0
        var activeWordStartMs = -1L
        var activeWordEndMs = -1L
        val activeWordBuf = StringBuilder()
        val pieces = ArrayList<Piece>(16)

        fun flushActiveWord() {
            val wordText = activeWordBuf.toString()
            if (wordText.isNotEmpty()) {
                pieces.add(
                    Piece(
                        text = wordText,
                        startMs = activeWordStartMs,
                        endMs = activeWordEndMs,
                        isWord = true,
                        hasLineBreak = false,
                    ),
                )
            }
            activeWordBuf.setLength(0)
            activeWordStartMs = -1L
            activeWordEndMs = -1L
        }

        while (i < len) {
            val lt = raw.indexOf('<', i)
            if (lt < 0) {
                appendTextChunk(raw.substring(i), ignoredDepth, wordDepth, activeWordBuf, pieces)
                i = len
                break
            }
            if (lt > i) {
                appendTextChunk(raw.substring(i, lt), ignoredDepth, wordDepth, activeWordBuf, pieces)
            }

            if (raw.startsWith("<!--", lt)) {
                val endComment = raw.indexOf("-->", lt + 4)
                i = if (endComment < 0) len else endComment + 3
                continue
            }
            if (raw.startsWith("<![CDATA[", lt)) {
                val endCdata = raw.indexOf("]]>", lt + 9)
                val cdataContent = if (endCdata < 0) raw.substring(lt + 9) else raw.substring(lt + 9, endCdata)
                appendRawDecodedText(cdataContent, ignoredDepth, wordDepth, activeWordBuf, pieces)
                i = if (endCdata < 0) len else endCdata + 3
                continue
            }

            val gt = findTagEnd(raw, lt + 1)
            if (gt < 0) {
                i = len
                break
            }
            val tagBody = raw.substring(lt + 1, gt).trim()
            i = gt + 1

            if (isClosingTagNamed(tagBody, "p")) {
                if (wordDepth > 0) {
                    wordDepth = 0
                    flushActiveWord()
                }
                break
            }

            if (isOpeningTagNamed(tagBody, "span")) {
                val selfClosing = tagBody.endsWith("/")
                if (ignoredDepth > 0) {
                    if (!selfClosing) ignoredDepth++
                } else {
                    val role = extractAttr(tagBody, "ttm:role").ifEmpty { extractAttr(tagBody, "role") }.lowercase()
                    if (role.startsWith("x-")) {
                        if (!selfClosing) ignoredDepth = 1
                    } else if (wordDepth > 0) {
                        if (!selfClosing) wordDepth++
                    } else {
                        val bMs = parseTimeMs(extractAttr(tagBody, "begin"))
                        val eMs = parseTimeMs(extractAttr(tagBody, "end"))
                        if (!selfClosing) {
                            wordDepth = 1
                            activeWordStartMs = bMs
                            activeWordEndMs = if (eMs >= bMs && bMs >= 0L) eMs else bMs
                            activeWordBuf.setLength(0)
                        }
                    }
                }
                continue
            }

            if (isClosingTagNamed(tagBody, "span")) {
                if (ignoredDepth > 0) {
                    ignoredDepth--
                } else if (wordDepth > 0) {
                    wordDepth--
                    if (wordDepth == 0) {
                        flushActiveWord()
                    }
                }
                continue
            }

            if (isOpeningTagNamed(tagBody, "br")) {
                if (ignoredDepth == 0) {
                    appendRawDecodedText(" ", 0, wordDepth, activeWordBuf, pieces)
                }
            }
        }

        return buildLyricLine(pBeginMs, pieces) to i
    }

    private fun appendTextChunk(
        rawChunk: String,
        ignoredDepth: Int,
        wordDepth: Int,
        activeWordBuf: StringBuilder,
        pieces: MutableList<Piece>,
    ) {
        if (ignoredDepth > 0 || rawChunk.isEmpty()) return
        val decoded = unescapeXml(rawChunk)
        appendRawDecodedText(decoded, ignoredDepth, wordDepth, activeWordBuf, pieces)
    }

    private fun appendRawDecodedText(
        decoded: String,
        ignoredDepth: Int,
        wordDepth: Int,
        activeWordBuf: StringBuilder,
        pieces: MutableList<Piece>,
    ) {
        if (ignoredDepth > 0 || decoded.isEmpty()) return
        if (wordDepth > 0) {
            for (ch in decoded) {
                activeWordBuf.append(if (ch == '\r' || ch == '\n' || ch == '\t') ' ' else ch)
            }
        } else {
            val hasBreak = decoded.indexOf('\n') >= 0 || decoded.indexOf('\r') >= 0
            val normalized = StringBuilder(decoded.length)
            for (ch in decoded) {
                normalized.append(if (ch == '\r' || ch == '\n' || ch == '\t') ' ' else ch)
            }
            pieces.add(
                Piece(
                    text = normalized.toString(),
                    startMs = -1L,
                    endMs = -1L,
                    isWord = false,
                    hasLineBreak = hasBreak,
                ),
            )
        }
    }

    private fun buildLyricLine(pBeginMs: Long, pieces: List<Piece>): LyricLine? {
        if (pieces.isEmpty()) return null
        val hasWordPieces = pieces.any { it.isWord }
        if (!hasWordPieces) {
            if (pBeginMs < 0L) return null
            val plain = pieces.joinToString("") { it.text }.replace(MULTI_SPACE_REGEX, " ").trim()
            if (plain.isEmpty()) return null
            return LyricLine(pBeginMs, plain)
        }

        val filtered = pieces.filterNot { !it.isWord && it.hasLineBreak && it.text.isBlank() }
        val plainBuilder = StringBuilder()
        for (p in filtered) plainBuilder.append(p.text)
        val plain = plainBuilder.toString()
        val trimmed = plain.trim()
        if (trimmed.isEmpty()) return null

        val leadTrim = plain.length - plain.trimStart().length
        val rawWords = ArrayList<LyricWord>(filtered.size)
        var charCursor = 0
        var allTimestampsValid = true

        for (p in filtered) {
            val cs = (charCursor - leadTrim).coerceIn(0, trimmed.length)
            charCursor += p.text.length
            val ce = (charCursor - leadTrim).coerceIn(cs, trimmed.length)
            if (p.isWord && ce > cs) {
                if (p.startMs < 0L || p.endMs < p.startMs) {
                    allTimestampsValid = false
                } else {
                    rawWords.add(LyricWord(p.startMs, p.endMs, cs, ce))
                }
            }
        }

        val lineStartMs = when {
            pBeginMs >= 0L -> pBeginMs
            rawWords.isNotEmpty() -> rawWords.first().startMs
            else -> return null
        }

        val validWords = if (allTimestampsValid && isMonotonicWords(rawWords)) rawWords else emptyList()
        return LyricLine(lineStartMs, trimmed, validWords)
    }

    private fun isMonotonicWords(words: List<LyricWord>): Boolean {
        if (words.isEmpty()) return false
        if (words.last().endMs <= words.first().startMs) return false
        for (idx in 1 until words.size) {
            if (words[idx].startMs < words[idx - 1].startMs) return false
        }
        return true
    }

    private fun applyLineWindowCheck(sortedLines: List<LyricLine>): List<LyricLine> {
        if (sortedLines.isEmpty()) return sortedLines
        val distinctTimes = sortedLines.map { it.timeMs }.distinct().sorted()
        val out = ArrayList<LyricLine>(sortedLines.size)
        for (line in sortedLines) {
            val words = line.words
            if (words.isEmpty()) {
                out.add(line)
                continue
            }
            val nextStart = nextDistinctStart(distinctTimes, line.timeMs)
            val withinWindow = nextStart == Long.MAX_VALUE ||
                words.last().endMs <= nextStart + LINE_OVERLAP_TOLERANCE_MS
            out.add(if (withinWindow) line else line.copy(words = emptyList()))
        }
        return out
    }

    private fun nextDistinctStart(sortedDistinct: List<Long>, t: Long): Long {
        var lo = 0
        var hi = sortedDistinct.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (sortedDistinct[mid] <= t) lo = mid + 1 else hi = mid
        }
        return sortedDistinct.getOrNull(lo) ?: Long.MAX_VALUE
    }

    private fun skipUntilClosingP(raw: String, fromIndex: Int): Int {
        var i = fromIndex
        val len = raw.length
        while (i < len) {
            val lt = raw.indexOf('<', i)
            if (lt < 0) return len
            val gt = findTagEnd(raw, lt + 1)
            if (gt < 0) return len
            val tagBody = raw.substring(lt + 1, gt).trim()
            i = gt + 1
            if (isClosingTagNamed(tagBody, "p")) return i
        }
        return len
    }

    /** 查找标签结束 `>`（跳过属性值引号内的 `>`）。 */
    private fun findTagEnd(s: String, fromIndex: Int): Int {
        var quote = '\u0000'
        for (idx in fromIndex until s.length) {
            val ch = s[idx]
            if (quote != '\u0000') {
                if (ch == quote) quote = '\u0000'
            } else {
                if (ch == '"' || ch == '\'') {
                    quote = ch
                } else if (ch == '>') {
                    return idx
                }
            }
        }
        return -1
    }

    private fun isOpeningTagNamed(tagBody: String, expectedName: String): Boolean {
        if (tagBody.isEmpty() || tagBody[0] == '/' || tagBody[0] == '?' || tagBody[0] == '!') return false
        if (!tagBody.startsWith(expectedName, ignoreCase = true)) return false
        if (tagBody.length == expectedName.length) return true
        val next = tagBody[expectedName.length]
        return next.isWhitespace() || next == '/'
    }

    private fun isClosingTagNamed(tagBody: String, expectedName: String): Boolean {
        if (!tagBody.startsWith("/")) return false
        val rest = tagBody.substring(1).trim()
        return rest.equals(expectedName, ignoreCase = true)
    }

    private fun extractAttr(tagBody: String, attrName: String): String {
        val len = tagBody.length
        var idx = 0
        while (idx < len) {
            val hit = tagBody.indexOf(attrName, idx, ignoreCase = true)
            if (hit < 0) return ""
            val validBoundary = hit == 0 || tagBody[hit - 1].isWhitespace()
            var after = hit + attrName.length
            if (!validBoundary) {
                idx = after
                continue
            }
            while (after < len && tagBody[after].isWhitespace()) after++
            if (after >= len || tagBody[after] != '=') {
                idx = after
                continue
            }
            after++
            while (after < len && tagBody[after].isWhitespace()) after++
            if (after >= len) return ""
            val quote = tagBody[after]
            if (quote == '"' || quote == '\'') {
                val close = tagBody.indexOf(quote, after + 1)
                return if (close < 0) "" else unescapeXml(tagBody.substring(after + 1, close).trim())
            }
            var end = after
            while (end < len && !tagBody[end].isWhitespace() && tagBody[end] != '/') end++
            return unescapeXml(tagBody.substring(after, end).trim())
        }
        return ""
    }

    /**
     * 解析 TTML 时间戳：支持 `MM:SS.mmm`、`HH:MM:SS.mmm`、`SS.mmm`、`29.231s`、`1500ms`。
     * 非法或空串返回 `-1L`。
     */
    fun parseTimeMs(raw: String?): Long {
        val s0 = raw?.trim()?.lowercase().orEmpty()
        if (s0.isEmpty()) return -1L
        if (s0.endsWith("ms")) {
            val num = s0.removeSuffix("ms").trim().toDoubleOrNull() ?: return -1L
            return if (num < 0.0) -1L else num.toLong()
        }
        val s = s0.removeSuffix("s").trim()
        if (s.isEmpty()) return -1L
        val parts = s.split(':')
        return when (parts.size) {
            1 -> parseSecAndMillis(parts[0])
            2 -> {
                val min = parts[0].toLongOrNull() ?: return -1L
                val secMs = parseSecAndMillis(parts[1])
                if (min < 0L || secMs < 0L) -1L else min * 60_000L + secMs
            }
            3 -> {
                val hr = parts[0].toLongOrNull() ?: return -1L
                val min = parts[1].toLongOrNull() ?: return -1L
                val secMs = parseSecAndMillis(parts[2])
                if (hr < 0L || min < 0L || secMs < 0L) -1L else hr * 3_600_000L + min * 60_000L + secMs
            }
            else -> -1L
        }
    }

    private fun parseSecAndMillis(token: String): Long {
        val dot = token.indexOf('.')
        if (dot < 0) {
            val sec = token.toLongOrNull() ?: return -1L
            return if (sec < 0L) -1L else sec * 1_000L
        }
        val secPart = token.substring(0, dot)
        val fracPart = token.substring(dot + 1)
        val sec = if (secPart.isEmpty()) 0L else (secPart.toLongOrNull() ?: return -1L)
        if (sec < 0L) return -1L
        val millis = when (fracPart.length) {
            0 -> 0L
            1 -> (fracPart.toLongOrNull() ?: return -1L) * 100L
            2 -> (fracPart.toLongOrNull() ?: return -1L) * 10L
            else -> fracPart.take(3).toLongOrNull() ?: return -1L
        }
        return if (millis < 0L) -1L else sec * 1_000L + millis
    }

    fun unescapeXml(input: String): String {
        if (input.indexOf('&') < 0) return input
        val out = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch != '&') {
                out.append(ch)
                i++
                continue
            }
            val semi = input.indexOf(';', i + 1)
            if (semi < 0 || semi - i > 10) {
                out.append(ch)
                i++
                continue
            }
            val entity = input.substring(i + 1, semi)
            val decoded: String? = when {
                entity == "amp" -> "&"
                entity == "lt" -> "<"
                entity == "gt" -> ">"
                entity == "quot" -> "\""
                entity == "apos" -> "'"
                entity.startsWith("#x", ignoreCase = true) -> {
                    entity.substring(2).toIntOrNull(16)
                        ?.takeIf { it in 0x20..0x10FFFF }
                        ?.let { String(Character.toChars(it)) }
                }
                entity.startsWith("#") -> {
                    entity.substring(1).toIntOrNull(10)
                        ?.takeIf { it in 0x20..0x10FFFF }
                        ?.let { String(Character.toChars(it)) }
                }
                else -> null
            }
            if (decoded != null) {
                out.append(decoded)
                i = semi + 1
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    private val MULTI_SPACE_REGEX = Regex("""\s{2,}""")
}

/**
 * 歌词时间轴内容质量评估器（用于跨渠道同层级候选择优，拦截残缺占位词、越界错版轴，并奖励高覆盖逐字时间轴）。
 */
object LyricQualityEvaluator {

    fun qualityScore(timeline: LyricTimeline, targetDurationMs: Long): Int {
        val lines = timeline.lines
        if (!LyricMatch.isUsableLyric(lines)) return -1_000
        if (targetDurationMs >= 60_000L && lines.size < 3) return -200

        var score = 0
        if (lines.size in 6..180) score += 6

        if (targetDurationMs > 0L) {
            val overflowBound = targetDurationMs + 12_000L
            val overflowCount = lines.count { it.timeMs > overflowBound }
            if (overflowCount > 0) {
                score -= (overflowCount * 25).coerceAtMost(100)
            }
            val lastTime = lines.lastOrNull()?.timeMs ?: 0L
            if (targetDurationMs >= 90_000L && lastTime < (targetDurationMs * 40L) / 100L) {
                score -= 30
            }
        }

        val wordLines = lines.count { it.words.isNotEmpty() }
        if (wordLines > 0) {
            val ratio = wordLines.toDouble() / lines.size.coerceAtLeast(1)
            score += (ratio * 24.0).toInt()
        }
        return score
    }
}

/**
 * `amll-ttml-db` 按歌曲 ID 轻量直取客户端（零全量索引下载，保护 E03 4GB 内存与车载 4G 流量）：
 * - 主源：`cdn.jsdelivr.net/gh/amll-dev/amll-ttml-db@main`；备用镜像：`amlldb.bikonoo.com`；
 * - 主源返回 `HTTP 404` 代表该曲尚未收录，视为正常缓存未命中，**立即返回 null 不请求备用镜像**；
 * - 仅当主源发生超时 / `5xx` 网络异常时尝试一次备用镜像；双源连续网络失败 2 次自动熔断退避 10 分钟。
 */
object AmllTtmlClient {

    private const val PRIMARY_BASE = "https://cdn.jsdelivr.net/gh/amll-dev/amll-ttml-db@main"
    private const val MIRROR_BASE = "https://amlldb.bikonoo.com"
    private const val CONNECT_TIMEOUT_MS = 1_500
    private const val READ_TIMEOUT_MS = 1_800
    private const val TRIP_THRESHOLD = 2
    private const val COOLDOWN_MS = 10 * 60_000L
    private const val UA = "Mozilla/5.0 (Linux; Android 10; CarDesk) AppleWebKit/537.36"

    @Volatile
    private var consecutiveNetFailures = 0

    @Volatile
    private var openUntilMs = 0L

    fun isCircuitOpen(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < openUntilMs

    @Synchronized
    fun recordSuccess() {
        consecutiveNetFailures = 0
        openUntilMs = 0L
    }

    @Synchronized
    fun recordNetFailure(nowMs: Long = System.currentTimeMillis()): Boolean {
        consecutiveNetFailures++
        if (consecutiveNetFailures >= TRIP_THRESHOLD) {
            val newlyTripped = nowMs >= openUntilMs
            openUntilMs = nowMs + COOLDOWN_MS
            return newlyTripped
        }
        return false
    }

    fun fetchNetease(songId: Long): LyricTimeline? {
        if (songId <= 0L) return null
        return fetchRelativePath("ncm-lyrics/$songId.ttml")
    }

    fun fetchQq(songMid: String): LyricTimeline? {
        val clean = songMid.trim()
        if (clean.isEmpty() || !SAFE_ID_REGEX.matches(clean)) return null
        return fetchRelativePath("qq-lyrics/$clean.ttml")
    }

    private fun fetchRelativePath(relativePath: String): LyricTimeline? {
        if (isCircuitOpen()) return null
        val primaryOutcome = fetchSingleUrl("$PRIMARY_BASE/$relativePath")
        when (primaryOutcome) {
            is FetchOutcome.Hit -> {
                recordSuccess()
                val tl = AmllTtmlParser.parse(primaryOutcome.body)
                if (!tl.isEmpty && LyricMatch.isUsableLyric(tl.lines)) {
                    Logx.i(
                        LogTags.MEDIA, "AMLL TTML 人工校对逐字歌词命中",
                        "path" to relativePath,
                        "lines" to tl.lines.size,
                        "wordLines" to tl.lines.count { it.words.isNotEmpty() },
                    )
                    return tl
                }
                return null
            }
            FetchOutcome.NotFound -> {
                recordSuccess()
                return null
            }
            FetchOutcome.NetworkError -> {
                val mirrorOutcome = fetchSingleUrl("$MIRROR_BASE/$relativePath")
                return when (mirrorOutcome) {
                    is FetchOutcome.Hit -> {
                        recordSuccess()
                        val tl = AmllTtmlParser.parse(mirrorOutcome.body)
                        if (!tl.isEmpty && LyricMatch.isUsableLyric(tl.lines)) {
                            Logx.i(
                                LogTags.MEDIA, "AMLL TTML 备用镜像逐字歌词命中",
                                "path" to relativePath,
                                "lines" to tl.lines.size,
                                "wordLines" to tl.lines.count { it.words.isNotEmpty() },
                            )
                            tl
                        } else {
                            null
                        }
                    }
                    FetchOutcome.NotFound -> {
                        recordSuccess()
                        null
                    }
                    FetchOutcome.NetworkError -> {
                        if (recordNetFailure()) {
                            Logx.i(LogTags.MEDIA, "AMLL TTML 双源网络不可达，已启用 10 分钟快速熔断退避")
                        }
                        null
                    }
                }
            }
        }
    }

    private sealed class FetchOutcome {
        data class Hit(val body: String) : FetchOutcome()
        object NotFound : FetchOutcome()
        object NetworkError : FetchOutcome()
    }

    private fun fetchSingleUrl(url: String): FetchOutcome = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        try {
            when (val code = conn.responseCode) {
                in 200..299 -> {
                    val buf = ByteArrayOutputStream()
                    conn.inputStream?.use { it.copyTo(buf) }
                    FetchOutcome.Hit(String(buf.toByteArray(), Charsets.UTF_8))
                }
                404 -> FetchOutcome.NotFound
                else -> {
                    Logx.d(LogTags.MEDIA, "AMLL TTML 非预期状态码", "url" to url, "code" to code)
                    FetchOutcome.NetworkError
                }
            }
        } finally {
            conn.disconnect()
        }
    }.getOrElse { FetchOutcome.NetworkError }

    private val SAFE_ID_REGEX = Regex("""^[A-Za-z0-9_-]{3,40}$""")
}
