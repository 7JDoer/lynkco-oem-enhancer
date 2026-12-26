package com.cardesk.launcher.core.media

import com.cardesk.launcher.core.JsonLite
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * 在线封面搜索。
 *
 * 调用点
 * —— 车机会话既没给 bitmap、也没给 URI 时，用「歌名 + 歌手 + 时长」去网上搜封面。
 *
 * 渠道顺序照：**先 QQ 音乐，再酷狗**。
 *
 * | 渠道 | 搜索接口 | 封面 URL |
 * |---|---|---|
 * | QQ 音乐 | `c.y.qq.com/soso/fcgi-bin/client_search_cp` | `y.gtimg.cn/music/photo_new/T002R500x500M000\<albummid\>.jpg` |
 * | 酷狗 | `songsearch.kugou.com/song_search_v2` | 候选里的 `Image` 字段（`{size}` 换成 `400`） |
 *
 * 命中判定与完全一致：**用 [LyricMatch.score] 打分，最高分 ≥ [MIN_SCORE]（80）才算命中**
 * —— 避免「同名不同歌」拿到别的歌的封面。
 *
 * 网络请求在这里是**同步**的，调用方（[CoverLoader]）负责放到后台线程。
 */
object CoverArtSearch {

    /** 相似度门槛（`CoverArtSearch` 里 `i3 < 80` 的判断，与歌词同一套阈值）。 */
    const val MIN_SCORE = 80

    /** `CoverArtSearch.fromQq` 的搜索接口。 */
    const val QQ_SEARCH = "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?p=1&n=10&w=%s&format=json"

    /** `CoverArtSearch.fromQq` 的 Referer。 */
    const val QQ_REFERER = "https://y.qq.com/"

    /** `CoverArtSearch.fromQq` 的封面 URL 前缀（后面拼 albummid + `.jpg`）。 */
    const val QQ_COVER_PREFIX = "https://y.gtimg.cn/music/photo_new/T002R500x500M000"

    /** `CoverArtSearch.fromKugou` 的搜索接口。 */
    const val KUGOU_SEARCH =
        "https://songsearch.kugou.com/song_search_v2?keyword=%s&page=1&pagesize=10&userid=-1&clientver=&platform=WebFilter"

    /** `CoverArtSearch.fromKugou` 的 Referer。 */
    const val KUGOU_REFERER = "https://www.kugou.com/"

    /** 酷狗图片 URL 里的尺寸占位符。 */
    const val KUGOU_SIZE_TOKEN = "{size}"

    /** 酷狗图片 URL 的实际尺寸（`CoverArtSearch.fromKugou` `replace("{size}", "400")`）。 */
    const val KUGOU_SIZE = "400"

    /** Apple Podcasts 公开免鉴权栏目搜索接口（国内 CDN 直连，与小宇宙 RSS 同源，返回 `600x600` 高清栏目图）。 */
    const val ITUNES_PODCAST_SEARCH =
        "https://itunes.apple.com/search?media=podcast&country=%s&limit=6&term=%s"
    const val ITUNES_REFERER = "https://podcasts.apple.com/"

    /** Apple Music / iTunes 公开免鉴权单曲搜索接口（`100x100bb` 直升 `600x600bb` 官方无水印正方高清专辑封面）。 */
    const val ITUNES_MUSIC_SEARCH =
        "https://itunes.apple.com/search?media=music&entity=song&country=%s&limit=8&term=%s"
    const val ITUNES_MUSIC_REFERER = "https://music.apple.com/"

    private const val UA = "Mozilla/5.0 LyricsCompanion/desktop"
    private const val CONNECT_MS = 2500
    private const val READ_MS = 3000
    private const val ITUNES_CONNECT_MS = 1600
    private const val ITUNES_READ_MS = 1900
    private const val ITUNES_COOLDOWN_MS = 10 * 60_000L

    @Volatile
    private var itunesConsecutiveFailures = 0

    @Volatile
    private var itunesOpenUntilMs = 0L

    fun isItunesCircuitOpen(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < itunesOpenUntilMs

    @Synchronized
    fun resetItunesCircuit() {
        itunesConsecutiveFailures = 0
        itunesOpenUntilMs = 0L
    }

    @Synchronized
    private fun recordItunesFailure(nowMs: Long = System.currentTimeMillis()): Boolean {
        itunesConsecutiveFailures++
        if (itunesConsecutiveFailures >= 2) {
            val newlyTripped = nowMs >= itunesOpenUntilMs
            itunesOpenUntilMs = nowMs + ITUNES_COOLDOWN_MS
            return newlyTripped
        }
        return false
    }

    /** 播客栏目名 → 高清封面 URL 内存记忆（同一栏目跨单集切换 0 网络开销）。 */
    private val podcastShowMemo = object : LinkedHashMap<String, String>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 24
    }

    /** 一条封面候选（搜索结果里的一条）。 */
    data class Candidate(
        val title: String,
        val artist: String,
        val durationMs: Long,
        /** 封面图片 URL（已经是可直接下载的地址）。 */
        val imageUrl: String,
        /** 相似度得分（[LyricMatch.score]）。 */
        val score: Int,
    )

    // ------------------------------------------------------------------ 纯函数

    /**
     * 从 QQ 音乐搜索结果里挑出最匹配的一条（纯函数，可单测）。
     *
     * `CoverArtSearch.fromQugou`… 更正：`CoverArtSearch.fromQq`
     * 取 `data.song.list[]`，每条的 `songname` / `singer[0].name` / `interval`（秒）/ `albummid`，
     * 用 [LyricMatch.score] 打分取最高分。
     */
    fun pickQq(
        root: Map<*, *>?,
        title: String,
        artist: String,
        durationMs: Long,
    ): Candidate? {
        val data = root?.get("data") as? Map<*, *>
        val song = data?.get("song") as? Map<*, *>
        val list = song?.get("list") as? List<*> ?: return null
        var best: Candidate? = null
        for (raw in list) {
            val item = raw as? Map<String, Any?> ?: continue
            val singers = item["singer"] as? List<*>
            val singerNames = singers
                ?.mapNotNull { entry ->
                    (entry as? Map<String, Any?>)?.let { JsonLite.str(it, "name").trim() }?.takeIf { it.isNotEmpty() }
                }
                ?.joinToString("/")
                .orEmpty()
            val mid = JsonLite.str(item, "albummid")
            if (mid.isEmpty()) continue
            val cand = Candidate(
                title = JsonLite.str(item, "songname"),
                artist = singerNames,
                durationMs = JsonLite.int(item, "interval").toLong() * 1000L,
                imageUrl = qqCoverUrl(mid),
                score = 0,
            )
            val score = LyricMatch.score(
                title, artist, durationMs,
                cand.title, cand.artist, cand.durationMs,
            )
            if (score > (best?.score ?: LyricMatch.EMPTY_SCORE)) {
                best = cand.copy(score = score)
            }
        }
        val hit = best ?: return null
        return if (hit.score < MIN_SCORE) null else hit
    }

    /**
     * 从酷狗搜索结果里挑出最匹配的一条（纯函数，可单测）。
     *
     * `CoverArtSearch.fromKugou`：取 `data.lists[]`，每条的
     * `SongName` / `SingerName` / `Duration`（秒）/ `Image`。
     */
    fun pickKugou(
        root: Map<*, *>?,
        title: String,
        artist: String,
        durationMs: Long,
    ): Candidate? {
        val data = root?.get("data") as? Map<*, *>
        val list = data?.get("lists") as? List<*> ?: return null
        var best: Candidate? = null
        for (raw in list) {
            val item = raw as? Map<String, Any?> ?: continue
            val image = JsonLite.str(item, "Image")
            if (image.isEmpty()) continue
            val cand = Candidate(
                title = JsonLite.str(item, "SongName"),
                artist = JsonLite.str(item, "SingerName"),
                durationMs = JsonLite.int(item, "Duration").toLong() * 1000L,
                imageUrl = kugouCoverUrl(image),
                score = 0,
            )
            val score = LyricMatch.score(
                title, artist, durationMs,
                cand.title, cand.artist, cand.durationMs,
            )
            if (score > (best?.score ?: LyricMatch.EMPTY_SCORE)) {
                best = cand.copy(score = score)
            }
        }
        val hit = best ?: return null
        return if (hit.score < MIN_SCORE) null else hit
    }

    /** QQ 封面 URL（`CoverArtSearch.fromQq` 结尾的拼接）。 */
    fun qqCoverUrl(albumMid: String): String = QQ_COVER_PREFIX + albumMid + ".jpg"

    /** 酷狗封面 URL（把 `{size}` 换成 `400`，`CoverArtSearch.fromKugou`）。 */
    fun kugouCoverUrl(image: String): String =
        image.replace(KUGOU_SIZE_TOKEN, KUGOU_SIZE).replaceFirst("http://", "https://")

    private val ITUNES_SIZE_REGEX = Regex("""/\d+x\d+bb\.""")

    /** Apple Music / iTunes 单曲封面 URL 升维至 `600×600` 官方无水印正方高清图。 */
    fun itunesMusicCoverUrl(artworkUrl: String): String =
        artworkUrl.trim()
            .replace(ITUNES_SIZE_REGEX, "/600x600bb.")
            .replaceFirst("http://", "https://")

    /**
     * 从 Apple Music / iTunes 单曲搜索结果中挑选最匹配的 `600×600` 高清封面（纯函数，支持 JVM 单测）：
     * - 自动受益于 [LyricMatch.score] 的三段式版本识别（`Remastered` / `OST` / `Live`）与繁简歌手/歌名折合（如台湾区 `周杰倫` / `陳奕迅`）；
     * - 严格执行最高分 `>= MIN_SCORE (80)` 门槛，杜绝同名异曲错拿封面。
     */
    fun pickItunesMusic(
        root: Map<*, *>?,
        title: String,
        artist: String,
        durationMs: Long,
    ): Candidate? {
        val list = root?.get("results") as? List<*> ?: return null
        var best: Candidate? = null
        for (raw in list) {
            val item = raw as? Map<String, Any?> ?: continue
            val rawArt = JsonLite.str(item, "artworkUrl100")
                .ifEmpty { JsonLite.str(item, "artworkUrl60") }
            if (rawArt.isEmpty()) continue
            val trackName = JsonLite.str(item, "trackName")
                .ifEmpty { JsonLite.str(item, "trackCensoredName") }
            if (trackName.isEmpty()) continue
            val artistName = JsonLite.str(item, "artistName")
            val cand = Candidate(
                title = trackName,
                artist = artistName,
                durationMs = JsonLite.long(item, "trackTimeMillis"),
                imageUrl = itunesMusicCoverUrl(rawArt),
                score = 0,
            )
            val score = LyricMatch.score(
                title, artist, durationMs,
                cand.title, cand.artist, cand.durationMs,
            )
            if (score > (best?.score ?: LyricMatch.EMPTY_SCORE)) {
                best = cand.copy(score = score)
            }
        }
        val hit = best ?: return null
        return if (hit.score < MIN_SCORE) null else hit
    }

    private val SHOW_CLEAN_REGEX = Regex("""[\s·•‧\-–—_|｜:：\.、()（）【】\[\]《》"'“”‘’]+""")

    private fun normalizePodcastShowName(raw: String?): String =
        CjkSimplifiedFolder.fold(raw?.trim()?.lowercase()?.replace(SHOW_CLEAN_REGEX, "").orEmpty())

    /**
     * 从 Apple Podcasts 搜索结果中严格匹配对应播客栏目的 `600×600` 高清封面（纯函数，支持 JVM 单测）：
     * - 严格校验 `collectionName` 与目标栏目名的归一化匹配度（`>= 85`），杜绝单集简介提及时误拿无关播客封面。
     */
    fun pickItunesPodcast(root: Map<*, *>?, showName: String): String? {
        val target = normalizePodcastShowName(showName)
        if (target.length < 2) return null
        val list = root?.get("results") as? List<*> ?: return null
        var bestScore = 0
        var bestUrl = ""
        for (raw in list) {
            val item = raw as? Map<String, Any?> ?: continue
            val colName = JsonLite.str(item, "collectionName")
                .ifEmpty { JsonLite.str(item, "trackName") }
            val cand = normalizePodcastShowName(colName)
            if (cand.isEmpty()) continue
            val rawArt = JsonLite.str(item, "artworkUrl600")
                .ifEmpty {
                    JsonLite.str(item, "artworkUrl100")
                        .replace("100x100bb", "600x600bb")
                }
                .replaceFirst("http://", "https://")
            if (rawArt.isEmpty()) continue

            val score = when {
                cand == target -> 100
                target.length >= 3 && cand.length >= 3 && (cand.startsWith(target) || target.startsWith(cand)) -> 92
                target.length >= 4 && cand.length >= 4 && (cand.contains(target) || target.contains(cand)) -> 86
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestUrl = rawArt
            }
        }
        return if (bestScore >= 85) bestUrl else null
    }

    /**
     * 搜索用的关键词（`CoverArtSearch` 里 `歌名 + (" " + 歌手)`）。
     * 歌手为空（或只有空白）时只有歌名。
     */
    fun keyword(title: String, artist: String): String {
        val a = artist.trim()
        return if (a.isEmpty()) title.trim() else "${title.trim()} $a"
    }

    // ------------------------------------------------------------------ 网络

    /**
     * 播客栏目高清封面检索（先中国区 `CN`，未命中再查全球华语 RSS 库 `US`，结果按栏目名缓存）。
     */
    fun findPodcastCover(showName: String): String {
        val cleanShow = showName.trim()
        val normKey = normalizePodcastShowName(cleanShow)
        if (normKey.length < 2 || MediaText.isPlaceholderTrackTitle(cleanShow)) return ""
        synchronized(podcastShowMemo) {
            podcastShowMemo[normKey]?.let { cached ->
                if (cached.isNotEmpty()) {
                    Logx.d(LogTags.MEDIA, "播客栏目封面记忆命中", "show" to cleanShow, "url" to cached)
                }
                return cached
            }
        }
        for (country in arrayOf("CN", "US")) {
            try {
                val url = String.format(ITUNES_PODCAST_SEARCH, country, enc(cleanShow))
                val body = http(url, ITUNES_REFERER)
                val hitUrl = pickItunesPodcast(JsonLite.parseObject(body), cleanShow)
                if (!hitUrl.isNullOrEmpty()) {
                    synchronized(podcastShowMemo) { podcastShowMemo[normKey] = hitUrl }
                    Logx.i(
                        LogTags.MEDIA, "播客栏目高清封面命中（Apple Podcasts）",
                        "country" to country, "show" to cleanShow, "imageUrl" to hitUrl,
                    )
                    return hitUrl
                }
            } catch (t: Throwable) {
                Logx.w(LogTags.MEDIA, "Apple Podcasts 封面搜索异常", t, "country" to country, "show" to cleanShow)
            }
        }
        Logx.i(LogTags.MEDIA, "播客栏目封面未命中", "show" to cleanShow)
        return ""
    }

    /**
     * 同步搜索封面 URL（**阻塞**，调用方要放到后台线程）。
     *
     * - 播客 / 有声书：优先按栏目名（`artist` / `album`）检索 `600×600` 高清播客栏目封面；
     * - 音乐曲目：保持原有先 QQ 音乐、再酷狗音乐双通道检索。
     * 返回空串表示没找到。
     */
    fun find(
        title: String,
        artist: String,
        durationMs: Long,
        album: String = "",
        pkg: String = "",
    ): String {
        if (title.isBlank()) return ""
        val isPodcast = PodcastDetector.isPodcastOrSpoken(
            title = title,
            artist = artist,
            album = album,
            durationMs = durationMs,
            pkg = pkg,
        )
        if (isPodcast) {
            val showCandidate = artist.trim().takeUnless { it.isEmpty() || MediaText.isPlaceholderTrackTitle(it) }
                ?: album.trim().takeUnless { it.isEmpty() || MediaText.isPlaceholderTrackTitle(it) }
            if (!showCandidate.isNullOrEmpty()) {
                val podcastUrl = findPodcastCover(showCandidate)
                if (podcastUrl.isNotEmpty()) return podcastUrl
            }
        }
        val kw = keyword(title.trim(), artist.trim())
        // ① Apple Music / iTunes（国内 is1-ssl.mzstatic.com CDN 直连 600×600 官方无水印专辑封面；TW 优先覆盖港台/周杰伦/主流华语欧美，CN 补齐内地独立发行）
        if (!isItunesCircuitOpen()) {
            for (country in arrayOf("TW", "CN")) {
                try {
                    val body = http(
                        url = String.format(ITUNES_MUSIC_SEARCH, country, enc(kw)),
                        referer = ITUNES_MUSIC_REFERER,
                        connectMs = ITUNES_CONNECT_MS,
                        readMs = ITUNES_READ_MS,
                    )
                    resetItunesCircuit()
                    val hit = pickItunesMusic(JsonLite.parseObject(body), title, artist, durationMs)
                    if (hit != null) {
                        Logx.i(
                            LogTags.MEDIA, "封面搜索命中（Apple Music 600x600）",
                            "country" to country, "score" to hit.score, "imageUrl" to hit.imageUrl,
                            "gotTitle" to hit.title, "gotArtist" to hit.artist,
                        )
                        return hit.imageUrl
                    }
                } catch (t: Throwable) {
                    val tripped = recordItunesFailure()
                    Logx.w(
                        LogTags.MEDIA,
                        if (tripped) "Apple Music 封面搜索连续网络异常，熔断退避 10 分钟" else "Apple Music 封面搜索异常",
                        "country" to country, "title" to title,
                        "reason" to "${t.javaClass.simpleName}: ${t.message ?: "timeout"}",
                    )
                    if (tripped) break
                }
            }
        }
        // ② QQ 音乐（500×500，车载 4G 连续超时时自动熔断跳过，避免每次切歌白等 3s 拖慢酷狗封面加载）
        if (!QqWebCircuitBreaker.isOpen()) {
            try {
                val body = http(
                    url = String.format(QQ_SEARCH, enc(kw)),
                    referer = QQ_REFERER,
                    connectMs = QqWebCircuitBreaker.QQ_CONNECT_TIMEOUT_MS,
                    readMs = QqWebCircuitBreaker.QQ_READ_TIMEOUT_MS,
                )
                QqWebCircuitBreaker.recordSuccess()
                val hit = pickQq(JsonLite.parseObject(body), title, artist, durationMs)
                if (hit != null) {
                    Logx.i(
                        LogTags.MEDIA, "封面搜索命中（QQ 音乐）",
                        "score" to hit.score, "imageUrl" to hit.imageUrl,
                        "gotTitle" to hit.title, "gotArtist" to hit.artist,
                    )
                    return hit.imageUrl
                }
                Logx.i(
                    LogTags.MEDIA, "封面搜索未命中（QQ 音乐）",
                    "minScore" to MIN_SCORE, "title" to title, "artist" to artist,
                )
            } catch (t: Throwable) {
                val tripped = QqWebCircuitBreaker.recordFailure()
                Logx.w(
                    LogTags.MEDIA,
                    if (tripped) "QQ 音乐封面搜索连续异常，已熔断退避 10 分钟直连酷狗" else "QQ 音乐封面搜索异常",
                    "title" to title,
                    "reason" to "${t.javaClass.simpleName}: ${t.message ?: "timeout"}",
                )
            }
        }
        // ③ 酷狗（400×400 兜底）
        return try {
            val body = http(String.format(KUGOU_SEARCH, enc(kw)), KUGOU_REFERER)
            val hit = pickKugou(JsonLite.parseObject(body), title, artist, durationMs)
            if (hit != null) {
                Logx.i(
                    LogTags.MEDIA, "封面搜索命中（酷狗）",
                    "score" to hit.score, "imageUrl" to hit.imageUrl,
                    "gotTitle" to hit.title, "gotArtist" to hit.artist,
                )
                hit.imageUrl
            } else {
                Logx.i(
                    LogTags.MEDIA, "封面搜索未命中（酷狗）",
                    "minScore" to MIN_SCORE, "title" to title, "artist" to artist,
                )
                ""
            }
        } catch (t: Throwable) {
            Logx.w(LogTags.MEDIA, "酷狗封面搜索异常", t, "title" to title)
            ""
        }
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** 默认 2.5s 连接 / 3s 读超时 + UA + Referer。 */
    private fun http(
        url: String,
        referer: String,
        connectMs: Int = CONNECT_MS,
        readMs: Int = READ_MS,
    ): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = connectMs
        conn.readTimeout = readMs
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json,text/plain,*/*")
        conn.setRequestProperty("Referer", referer)
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val buffer = ByteArrayOutputStream()
            stream?.use { it.copyTo(buffer) }
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            String(buffer.toByteArray(), Charsets.UTF_8)
        } finally {
            conn.disconnect()
        }
    }
}
