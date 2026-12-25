package com.cardesk.launcher.core.media

/**
 * 全液晶仪表盘「实时滚动歌词」投射与窄屏滑窗计算器（纯 Kotlin 无 Android 依赖，100% JVM 可单测）。
 *
 * ## 领克 03 (E03 `512`) 全液晶仪表物理字数真值
 * - **主行（`songTitle10` / `getTitle`）**：物理可见上限为 **6 个汉字**（`12` 个半角视觉单位，1 汉字 = 2 单位）；
 * - **副行（`artistName11` / `getArtist`）**：物理可见上限为 **7 个汉字**（`14` 个半角视觉单位）；
 * - **长句水平滑窗策略**：
 *   - `<= 6` 个汉字（`<= 12` 单位）的短句：单帧静态完整显示，0 额外跨屏推送；
 *   - `> 6` 个汉字的长句：按每步向右推进 **2 个汉字（`4` 单位，前后帧保留 4 字视觉衔接）** 生成滑窗序列，
 *     并根据本句演唱跨度（`lineDurationMs`）动态分配首帧驻留（`~680ms`）与步进间隔（`480~850ms`），
 *     使窄屏仪表也能从左到右顺滑读完长句，同时将跨屏 IPCP 更新控制在安全低频（`<= 2 Hz`）；
 * - **严格排除播客**：`PodcastDetector.isPodcastOrSpoken(track) == true` 时恒返回 [ClusterLyricOverlay.INACTIVE]，
 *   绝不在仪表盘追加「剩余 xx 分钟」。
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

    /** 仪表主行物理容量：6 个汉字 = 12 个半角单位。 */
    const val MAX_PRIMARY_UNITS = 12

    /** 仪表副行物理容量：7 个汉字 = 14 个半角单位。 */
    const val MAX_SECONDARY_UNITS = 14

    /** 长句水平滑窗每步推进宽度：2 个汉字 = 4 个半角单位（保留 4 个汉字重叠区便于视线连续追踪）。 */
    const val SCROLL_STEP_UNITS = 4

    const val INITIAL_HOLD_MS = 680L
    const val TAIL_HOLD_MS = 520L
    const val MIN_STEP_INTERVAL_MS = 480L
    const val MAX_STEP_INTERVAL_MS = 850L
    const val DEFAULT_LINE_DURATION_MS = 3_400L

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

    private val MULTI_SPACE_REGEX = Regex("""[\s\u3000]+""")
    private val ARTIST_SPLIT_REGEX = Regex("""\s*[/、,&｜|]\s*""")

    data class ScrollPlan(
        val windows: List<String>,
        val stepDelaysMs: List<Long>,
        val secondaryLine: String,
    )

    /** 单个字符在仪表等比字体下的近似半角视觉宽度：ASCII 计 1，汉字/全角字符计 2。 */
    fun charVisualUnits(ch: Char): Int = when {
        ch == '·' || ch == '•' || ch == '‧' -> 1
        ch.code <= 0xFF -> 1
        else -> 2
    }

    fun visualUnits(text: String): Int {
        var sum = 0
        for (c in text) sum += charVisualUnits(c)
        return sum
    }

    /** 按最大半角视觉单位 [maxUnits] 从 [startCharIdx] 起截取子串（不截半个字符）。 */
    fun sliceWindowByUnits(text: String, startCharIdx: Int, maxUnits: Int): String {
        if (startCharIdx >= text.length || maxUnits <= 0) return ""
        val sb = StringBuilder()
        var used = 0
        var i = startCharIdx.coerceAtLeast(0)
        while (i < text.length) {
            val ch = text[i]
            val w = charVisualUnits(ch)
            if (used + w > maxUnits) break
            sb.append(ch)
            used += w
            i++
        }
        return sb.toString().trimEnd()
    }

    /** 取文本末尾恰好塞满 [maxUnits] 的收尾窗口，确保长句最后一帧完整露出句尾。 */
    fun tailWindowByUnits(text: String, maxUnits: Int): String {
        if (text.isEmpty() || maxUnits <= 0) return ""
        if (visualUnits(text) <= maxUnits) return text
        var used = 0
        var start = text.length
        while (start > 0) {
            val w = charVisualUnits(text[start - 1])
            if (used + w > maxUnits) break
            used += w
            start--
        }
        return text.substring(start).trimStart()
    }

    /** 清洗单句唱词内多余全角/连续空格，避免空白字符白占仪表 6 字窗口。 */
    fun normalizeClusterLyricText(raw: String): String =
        raw.trim().replace(MULTI_SPACE_REGEX, " ")

    /**
     * 将一句歌词切分为适配仪表 6 汉字主行的水平滑窗序列：
     * - `<= 12` 单位（6 汉字以内）：返回单元素列表，静态展示；
     * - `> 12` 单位：从头按 4 单位（2 汉字）步进滑向句尾，末帧精确对齐句尾最后 6 个汉字。
     */
    fun buildPrimaryScrollWindows(rawLine: String, maxUnits: Int = MAX_PRIMARY_UNITS): List<String> {
        val line = normalizeClusterLyricText(rawLine)
        if (line.isEmpty()) return emptyList()
        if (visualUnits(line) <= maxUnits) return listOf(line)

        val tail = tailWindowByUnits(line, maxUnits)
        val out = ArrayList<String>(8)
        var idx = 0
        while (idx < line.length) {
            val win = sliceWindowByUnits(line, idx, maxUnits)
            if (win.isEmpty()) break
            if (out.lastOrNull() != win) {
                out.add(win)
            }
            if (win == tail || idx + win.length >= line.length) {
                break
            }
            // 向右推进约 4 个半角单位（2 个汉字），并跳过前导空格
            var steppedUnits = 0
            while (idx < line.length && steppedUnits < SCROLL_STEP_UNITS) {
                steppedUnits += charVisualUnits(line[idx])
                idx++
            }
            while (idx < line.length && line[idx] == ' ') {
                idx++
            }
        }
        if (tail.isNotEmpty() && out.lastOrNull() != tail) {
            out.add(tail)
        }
        return out
    }

    /** 根据当前歌词句持续时长（`lineDurationMs`）计算每一步滑窗的触发延时列表（长度 = `windows.size - 1`）。 */
    fun computeStepDelaysMs(windowCount: Int, lineDurationMs: Long): List<Long> {
        if (windowCount <= 1) return emptyList()
        val transitions = windowCount - 1
        val totalBudget = lineDurationMs.takeIf { it in 1_200L..16_000L } ?: DEFAULT_LINE_DURATION_MS
        val usable = (totalBudget - INITIAL_HOLD_MS - TAIL_HOLD_MS).coerceAtLeast(transitions * MIN_STEP_INTERVAL_MS)
        val stepInterval = (usable / transitions).coerceIn(MIN_STEP_INTERVAL_MS, MAX_STEP_INTERVAL_MS)
        return List(transitions) { stepIdx ->
            if (stepIdx == 0) INITIAL_HOLD_MS else stepInterval
        }
    }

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
     * 生成适配仪表 **7 汉字（14 半角单位）** 副行预算的曲目/歌手信息：
     * 1. 采用紧凑中点 `歌名·歌手`（比 ` - ` 节省 3 个半角单位）：如 `百年孤寂·王菲`（7 字）可 100% 完整同屏显示；
     * 2. 若 `歌名·首位歌手` 也塞得下 7 字（如 `对不起·陈奕迅`），优先展示 `歌名·首位歌手`；
     * 3. 若歌名较长超过合排容量（如 `你那么爱她` + `李圣杰/林隆璇`），按 `lyricIndex` 每两句平缓交替展示
     *    7 字以内的 `歌名` 与 `歌手`（避免主副两行同时滚动干扰驾驶视线，同时让歌名与歌手都能完整看见）；
     * 4. 绝不拼入任何播客「剩余 xx 分钟」文案。
     */
    fun formatSubtitle(
        rawTitle: String?,
        rawArtist: String?,
        lyricIndex: Int = 0,
        maxUnits: Int = MAX_SECONDARY_UNITS,
    ): String {
        val cleanArtist = rawArtist?.trim().orEmpty()
            .takeUnless { it.lowercase() in PLACEHOLDER_ARTISTS }
            .orEmpty()
        var cleanTitle = rawTitle?.trim().orEmpty()
            .takeUnless { MediaText.isPlaceholderTrackTitle(it) || it == "暂无播放" }
            .orEmpty()
        if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty()) {
            for (sep in arrayOf(" - ", " – ", " — ", "-", "·")) {
                val suffix = "$sep$cleanArtist"
                if (cleanTitle.endsWith(suffix, ignoreCase = true) && cleanTitle.length > suffix.length) {
                    cleanTitle = cleanTitle.substring(0, cleanTitle.length - suffix.length).trim()
                    break
                }
            }
        }
        if (cleanTitle.isEmpty()) return sliceWindowByUnits(cleanArtist, 0, maxUnits)
        if (cleanArtist.isEmpty()) return sliceWindowByUnits(cleanTitle, 0, maxUnits)

        val compactCombo = "$cleanTitle·$cleanArtist"
        if (visualUnits(compactCombo) <= maxUnits) {
            return compactCombo
        }

        val firstArtist = cleanArtist.split(ARTIST_SPLIT_REGEX).firstOrNull { it.isNotBlank() }.orEmpty()
        if (firstArtist.isNotEmpty() && firstArtist != cleanArtist) {
            val shortCombo = "$cleanTitle·$firstArtist"
            if (visualUnits(shortCombo) <= maxUnits) {
                return shortCombo
            }
        }

        // 超长歌名+歌手：偶数拍稳态显示歌名（7 字内），每第 3 句交替一次歌手名（7 字内）
        val showArtistTurn = lyricIndex >= 0 && (lyricIndex % 3 == 2)
        val chosen = if (showArtistTurn) cleanArtist else cleanTitle
        return sliceWindowByUnits(chosen, 0, maxUnits)
    }

    /** 生成当前歌词行完整的滑窗播放计划（非歌曲或开关关闭时返回 null）。 */
    fun buildScrollPlan(
        enabled: Boolean,
        track: TrackInfo?,
        timeline: LyricTimeline?,
        lyricIndex: Int,
    ): ScrollPlan? {
        if (!enabled) return null
        val t = track ?: return null
        if (!t.playing || t.pkg.isBlank()) return null
        if (PodcastDetector.isPodcastOrSpoken(t)) return null

        val tl = timeline ?: return null
        if (tl.isEmpty || lyricIndex !in tl.lines.indices) return null

        val curLineObj = tl.lines[lyricIndex]
        val line = curLineObj.text.trim()
        if (isPlaceholderLyricLine(line)) return null

        val windows = buildPrimaryScrollWindows(line, MAX_PRIMARY_UNITS)
        if (windows.isEmpty()) return null

        val nextTimeMs = tl.lines.getOrNull(lyricIndex + 1)?.timeMs
            ?: t.durationMs.takeIf { it > curLineObj.timeMs }
            ?: (curLineObj.timeMs + DEFAULT_LINE_DURATION_MS)
        val lineSpanMs = (nextTimeMs - curLineObj.timeMs).coerceAtLeast(1_200L)

        return ScrollPlan(
            windows = windows,
            stepDelaysMs = computeStepDelaysMs(windows.size, lineSpanMs),
            secondaryLine = formatSubtitle(t.title, t.artist, lyricIndex, MAX_SECONDARY_UNITS),
        )
    }

    /** 计算当前时刻（或指定滑窗帧 `windowStep`）应投射给仪表盘的歌词覆盖层快照。 */
    fun evaluate(
        enabled: Boolean,
        track: TrackInfo?,
        timeline: LyricTimeline?,
        lyricIndex: Int,
        windowStep: Int = 0,
    ): ClusterLyricOverlay {
        val plan = buildScrollPlan(enabled, track, timeline, lyricIndex)
            ?: return ClusterLyricOverlay.INACTIVE
        val safeIdx = windowStep.coerceIn(0, plan.windows.lastIndex)
        return ClusterLyricOverlay(
            active = true,
            sourcePkg = track?.pkg.orEmpty(),
            primaryLine = plan.windows[safeIdx],
            secondaryLine = plan.secondaryLine,
        )
    }
}
