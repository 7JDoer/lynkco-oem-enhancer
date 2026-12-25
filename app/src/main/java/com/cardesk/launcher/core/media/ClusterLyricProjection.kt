package com.cardesk.launcher.core.media

/**
 * 全液晶仪表盘「实时滚动歌词」投射计算器（纯 Kotlin 无 Android 依赖，100% JVM 可单测）。
 *
 * ## 设计约束
 * 1. **仅事件驱动（换行时更新）**：只在 `lyricIndex` 或有效句文本实际变化（约 2~5s 一次）时生成新快照，
 *    16ms 逐字擦除进度 `wipe` 绝不触发跨进程 Binder 推送；
 * 2. **严格排除播客与长音频**：`PodcastDetector.isPodcastOrSpoken(track) == true` 时一律返回 [ClusterLyricOverlay.INACTIVE]，
 *    保持原样同步节目标题与栏目名，**绝不在仪表盘追加「剩余 xx 分钟」**；
 * 3. **封面零闪烁**：仅覆盖 `OfficialMediaBridge` 对外上报的 `getTitle` / `getArtist`，
 *    底层 `Sample.songKey` 与 `Sample.artwork` 始终锚定真实歌曲，切句不触发封面重烘焙或闪烁。
 */
data class ClusterLyricOverlay(
    val active: Boolean,
    val sourcePkg: String,
    val primaryLine: String,
    val secondaryLine: String,
) {
    companion object {
        val INACTIVE = ClusterLyricOverlay(
            active = false,
            sourcePkg = "",
            primaryLine = "",
            secondaryLine = "",
        )
    }
}

object ClusterLyricProjection {

    private val PLACEHOLDER_ARTISTS = setOf(
        "unknown",
        "unknown artist",
        "<unknown>",
        "not provided",
        "未知歌手",
        "未知艺术家",
        "未知",
        "--",
    )

    /** 判定某句文本是否为非真实唱词的占位提示。 */
    fun isPlaceholderLyricLine(raw: String?): Boolean {
        val t = raw?.trim().orEmpty()
        if (t.isEmpty()) return true
        if (t == MusicController.LYRIC_IDLE ||
            t == MusicController.LYRIC_LOADING ||
            t == MusicController.LYRIC_NONE ||
            t == MusicController.LYRIC_PODCAST
        ) {
            return true
        }
        return t == "暂无歌词" || t == "纯音乐，请欣赏" || t == "纯音乐 请欣赏"
    }

    /**
     * 生成仪表副行 `歌名 - 歌手`：
     * - 歌手为空或占位值时仅返回干净歌名；
     * - 歌名已自带 `- 歌手` 后缀时不重复拼接；
     * - 绝不拼入任何时长或剩余分钟文案。
     */
    fun formatSubtitle(rawTitle: String?, rawArtist: String?): String {
        val cleanTitle = rawTitle?.trim().orEmpty()
            .takeUnless { MediaText.isPlaceholderTrackTitle(it) || it == "暂无播放" }
            .orEmpty()
        val cleanArtist = rawArtist?.trim().orEmpty()
            .takeUnless { it.lowercase() in PLACEHOLDER_ARTISTS }
            .orEmpty()
        if (cleanTitle.isEmpty()) return cleanArtist
        if (cleanArtist.isEmpty()) return cleanTitle
        val compactTitle = cleanTitle.replace(" ", "")
        val compactSuffix = "-${cleanArtist.replace(" ", "")}"
        if (compactTitle.endsWith(compactSuffix, ignoreCase = true)) {
            return cleanTitle
        }
        return "$cleanTitle - $cleanArtist"
    }

    /**
     * 计算当前时刻应投射给仪表盘的歌词覆盖层快照。
     */
    fun evaluate(
        enabled: Boolean,
        track: TrackInfo?,
        timeline: LyricTimeline?,
        lyricIndex: Int,
    ): ClusterLyricOverlay {
        if (!enabled) return ClusterLyricOverlay.INACTIVE
        val t = track ?: return ClusterLyricOverlay.INACTIVE
        if (!t.playing || t.pkg.isBlank()) return ClusterLyricOverlay.INACTIVE
        if (PodcastDetector.isPodcastOrSpoken(t)) return ClusterLyricOverlay.INACTIVE

        val tl = timeline ?: return ClusterLyricOverlay.INACTIVE
        if (tl.isEmpty || lyricIndex !in tl.lines.indices) return ClusterLyricOverlay.INACTIVE

        val line = tl.lineAt(lyricIndex).trim()
        if (isPlaceholderLyricLine(line)) return ClusterLyricOverlay.INACTIVE

        return ClusterLyricOverlay(
            active = true,
            sourcePkg = t.pkg,
            primaryLine = line,
            secondaryLine = formatSubtitle(t.title, t.artist),
        )
    }
}
