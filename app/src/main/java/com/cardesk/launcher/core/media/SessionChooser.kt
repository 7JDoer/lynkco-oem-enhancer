package com.cardesk.launcher.core.media

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 会话候选与选择规则。
 *
 * 全部
 * - 锁定包：优先「活跃」的锁定会话，其次「有元数据」的锁定会话；
 * **锁定包一个可用会话都没有时不算数** —— 继续走下面的正常选择；
 * - 非锁定：活跃的非 mediacenter 会话直接胜出；
 * - 其次是活跃的 mediacenter 会话；
 * - 再看「最近被 touch 过且有元数据」的会话；
 * - 已经选中的会话要**稳定 80ms** 才允许被换掉；
 * - mediacenter 包降权。
 */
data class SessionCandidate(
    val pkg: String,
    val playing: Boolean,
    val hasMetadata: Boolean,
    val updatedAt: Long,
    val title: String = "",
    val artist: String = "",
    /** `isActive(PlaybackState)`：PLAYING(3) / BUFFERING(6) / STALLED(8)。 */
    val active: Boolean = playing,
    /** `isMediaCenter(pkg)`：mediacenter 包降权。 */
    val mediaCenter: Boolean = false,
    /**
     * 是不是**真的在放**（见 [SessionAudibility]）。
     *
     * 会话自报 PLAYING 但位置几秒没推进的「僵尸会话」不算 ——
     * 它们**不允许抢占**已在显示的会话（真车诊断包里的 wecarflow 就是这种）。
     *
     * 默认取 [playing]，老调用方（只关心播放态的测试）行为不变。
     */
    val audible: Boolean = playing,
    /**
     * 会话唯一标识。
     *
     * **必须是会话级、不是包级** —— 真机上同一个音乐 App 会同时发布两个
     * 其中只有一个带 metadata。按包名去重会把带歌的那个丢掉。
     *
     * 放在末位并给默认值，是为了不破坏既有的位置参数调用（`SessionCandidate("p", false, false, 0L)`）。
     */
    val tokenKey: String = "",
)

object SessionChooser {

    /** 换会话要领先 80ms 以上。 */
    const val STICKY_THRESHOLD_MS = 80L

    /**
     *
     * 自己、system、launcher、systemui 的会话不算数。
     */
    fun isUsablePackage(pkg: String?, selfPackage: String?): Boolean {
        if (pkg.isNullOrEmpty() || selfPackage == null) return false
        val lower = pkg.lowercase()
        return !(pkg == selfPackage || pkg == "android" ||
            lower.contains("launcher") || lower.contains("systemui"))
    }

    fun isMediaCenter(pkg: String?): Boolean = pkg?.lowercase()?.contains("mediacenter") == true

    /**
     * 打分（保留旧入口）：播放中 > 有元数据 > 锁定包 > 最近更新。
     * 真正的选择走 [choose]，这里的分数只用于日志/调试与旧调用方。
     */
    fun score(c: SessionCandidate, lockedPkg: String?, now: Long): Int {
        var s = 0
        if (c.active) s += 100
        if (c.hasMetadata) s += 50
        if (!lockedPkg.isNullOrEmpty() && c.pkg == lockedPkg) s += 80
        val age = (now - c.updatedAt).coerceAtLeast(0L)
        s += (20 - (age / 3000).toInt()).coerceIn(0, 20)
        return s
    }

    /**
     * 选出一个会话。
     *
     * @param lockedPkg 用户显式锁定的包（切来源 / 默认媒体源）
     * @param now 当前时刻（同一时钟域即可，仅用于日志）
     * @param selectedTokenKey 当前已绑定的**会话**（用于 80ms 稳定判定）
     * @param lastMusicPkg 上次记住的音乐包（MMKV `last_music_package`，touch 时 +1ms 加权）
     */
    fun choose(
        candidates: List<SessionCandidate>,
        lockedPkg: String?,
        now: Long,
        selectedTokenKey: String? = null,
        lastMusicPkg: String = "",
    ): SessionCandidate? {
        val picked = chooseInternal(candidates, lockedPkg, now, selectedTokenKey, lastMusicPkg)
        // 排障场景：为什么接管到了这个会话、为什么没接管到别的会话
        Logx.d(
            LogTags.MEDIA, "会话选择",
            "candidates" to candidates.joinToString(",") { "${it.pkg}#${it.tokenKey}" },
            "locked" to (lockedPkg ?: ""),
            "selected" to (selectedTokenKey ?: ""),
            "lastMusic" to lastMusicPkg,
            "picked" to (picked?.pkg ?: "无"),
        )
        return picked
    }

    /** [choose] 的实际判定逻辑。 */
    private fun chooseInternal(
        candidates: List<SessionCandidate>,
        lockedPkg: String?,
        now: Long,
        selectedTokenKey: String?,
        lastMusicPkg: String,
    ): SessionCandidate? {
        if (candidates.isEmpty()) return null

        // 锁定包：活跃优先，其次有元数据（:197-213）
        // 遍历的是**会话列表** —— 同一个包的多个会话都会被考虑
        // 谁活跃 / 谁有 metadata 就选谁。
        //
        // 锁定包**没有可用会话**时不再清空界面 ——
        //
        // 以前这里是 `return fallback`（锁定包没会话就返回 null）。配上的
        // 「默认媒体源 → 启动时锁包」，真车就翻车了：
        // 用户把默认媒体源设成 QQ音乐，但车机上 QQ音乐**不发布可枚举的
        // MediaSession**（真车日志：24 分钟里 `getActiveSessions` 只有
        // bluetooth + wecarflow 两个）→ 锁定包永远不在候选里 →
        // 每 2.5s 选一次都选不中 → **界面被清空**（没歌名、没歌手、没歌词），
        // 而且 OEM 媒体桥拿不到 controller → **方向盘方控还在原车音源（爱趣听）上**。
        //
        // 现在：锁定包**选不出可用会话**时，**继续走下面的正常选择** ——
        // 锁定仍然是「优先用这个源」，但它不再有「一票否决」把界面清空的权力。
        // 多音源同时存活闭环优先级规则：
        // 1. 显式锁定的音源若正在活跃播放（c.active），100% 优先选中；
        // 2. 若锁定的音源处于暂停/待机态，而另一路非 mediacenter 真实音源正在出声（c.audible），
        //    允许「后出声音源自动抢占」并按最新 updatedAt 选出最新起播者（解决锁在暂停的 QQ 音乐时手机点播蓝牙播客界面不跟随，反之亦然）；
        // 3. 若当前所有音源均处于暂停/待机态（无人出声），则严格坚守锁定音源的暂停快照（蓝牙重连静默待命不抢台）。
        var pausedLockedFallback: SessionCandidate? = null
        if (!lockedPkg.isNullOrEmpty()) {
            for (c in candidates) {
                if (c.pkg != lockedPkg) continue
                if (c.active) return c
                if (pausedLockedFallback == null && c.hasMetadata) pausedLockedFallback = c
            }
        }

        var activeNormal: SessionCandidate? = null
        var activeNormalTouch = Long.MIN_VALUE
        var activeMedia: SessionCandidate? = null
        var activeMediaTouch = Long.MIN_VALUE
        var metaNormal: SessionCandidate? = null
        var metaNormalTouch = Long.MIN_VALUE
        var metaMedia: SessionCandidate? = null
        var metaMediaTouch = Long.MIN_VALUE
        var selected: SessionCandidate? = null
        var selectedTouch = Long.MIN_VALUE

        for (c in candidates) {
            val isLast = c.pkg == lastMusicPkg
            val touch = touchOf(c, isLast)
            if (c.audible && !c.mediaCenter) {
                if (activeNormal == null || touch > activeNormalTouch) {
                    activeNormal = c
                    activeNormalTouch = touch
                }
            }
            if (c.audible && c.mediaCenter) {
                if (activeMedia == null || touch > activeMediaTouch) {
                    activeMedia = c
                    activeMediaTouch = touch
                }
            }
            // 251-254 —— 已选中的会话按 **token** 认定（不是包名）
            if (selectedTokenKey != null && selectedTokenKey == c.tokenKey) {
                selected = c
                selectedTouch = c.updatedAt
            }
            if (c.hasMetadata) {
                if (c.mediaCenter) {
                    if (touch > metaMediaTouch) {
                        metaMediaTouch = touch
                        metaMedia = c
                    }
                } else {
                    if (touch > metaNormalTouch) {
                        metaNormalTouch = touch
                        metaNormal = c
                    }
                }
            }
        }

        // 279-284 —— 真实出声的非 mediacenter 会话胜出（多路同时出声时取最近起播/touch 的那一路）
        if (activeNormal != null) return activeNormal
        if (pausedLockedFallback != null) return pausedLockedFallback
        if (activeMedia != null) return activeMedia

        // 285-291 —— 已选中的会话要稳定 80ms 才让位
        if (selected != null) {
            val best = metaNormal ?: metaMedia
            val bestTouch = if (metaNormal != null) metaNormalTouch else metaMediaTouch
            if (best == null || best.tokenKey == selected.tokenKey ||
                bestTouch <= selectedTouch + STICKY_THRESHOLD_MS
            ) {
                return selected
            }
            return best
        }

        // 292-297
        return metaNormal ?: metaMedia
    }

    /** touch 时间：上次记住的包 +1ms（:257）。 */
    private fun touchOf(c: SessionCandidate, isLast: Boolean): Long =
        c.updatedAt + if (isLast) 1L else 0L
}
