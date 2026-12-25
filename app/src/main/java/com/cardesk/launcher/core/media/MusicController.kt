package com.cardesk.launcher.core.media

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.media.browse.MediaBrowser
import android.media.session.MediaController
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 音乐总控：把「会话追踪 + 歌词多级回退」拼成 UI 可直接消费的一条流。
 * 沿用 的关键路径：
 *
 * 1. 会话：`MusicSessionTracker`（MediaSessionManager + 通知监听）；
 * 2. 歌词优先级：QQ 车机广播 → 在线竞速（4.5s 预算）→ 酷狗旧接口兜底 → 失败态；
 * 3. 显示：当前行 / 上一行 / 下一行 + 行内擦除比例，切歌时丢弃旧结果（代数号）；
 * 4. 失败 60 秒内不重复请求**同一首歌**
 * 5. 上次歌曲状态：每次元数据/进度变化落盘，启动时恢复
 *
 */
class MusicController private constructor() {

    interface Listener {
        fun onMediaChanged(track: TrackInfo?)
        fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float)
    }

    /**
     * 「上次歌曲状态恢复」的可选监听。
     *
     * 单独开一个接口而不是加进 [Listener]：[Listener] 已经有实现方了（UI 侧），
     * 加方法会逼着所有实现方一起改。这里做成**可选接口** ——
     * 实现了它的监听者才会在 [addListener] 时收到恢复结果。
     */
    interface RestoredListener {
        fun onLastTrackRestored(state: LastTrackStore.State?)
    }

    /**
     * 「收藏态 / 播放模式」的**可选**监听。
     *
     * ## 为什么单独开一个接口
     *
     * 和 [RestoredListener] 同一个理由：[Listener] 已经有实现方了
     * （`LauncherView` / `GlobalDockService`），加方法会逼着它们一起改。
     *
     * 音乐卡上的**收藏按钮**和**播放模式按钮**要靠它刷新 ——
     * 这两个状态**不是**曲目的一部分（歌没换，收藏态变了），
     * 所以不能塞进 `onMediaChanged`。
     */
    interface ActionStateListener {
        /**
         * 收藏态 / 播放模式变了。
         *
         * @param favorite 当前收藏态（true / false / null=不知道）
         * @param playMode 当前播放模式（null = 不知道）
         */
        fun onActionStateChanged(favorite: MediaActions.FavoriteState, playMode: MediaActions.PlayModeState)
    }

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()
    private val actionStateListeners = LinkedHashSet<ActionStateListener>()
    private var context: Context? = null
    private var started = false

    /** 上次歌曲状态的持久化（MMKV 那 5 个键）。 */
    private var store: LastTrackStore? = null

    /** 设置项（读「默认媒体源」用；）。 */
    private var prefs: com.cardesk.launcher.core.Prefs? = null

    // QQ 广播统计

    /** 收到的 QQ 车机广播总条数。 */
    var qqBroadcastCount: Int = 0
        private set

    /** 其中**被采纳**的条数。 */
    var qqBroadcastAccepted: Int = 0
        private set

    /** 其中**被门挡掉**的条数。 */
    var qqBroadcastDropped: Int = 0
        private set

    /** 最近一条广播的原始内容（截断到 600 字，给诊断包看）。 */
    var lastQqBroadcastRaw: String = ""
        private set

    /**
     * QQ 音乐的「允许对外发送」开关**是不是已经开了**。
     *
     * 判据是**收到过广播** —— QQ 音乐一旦收到 `action=100`，
     * 就会**立刻**回一条 `update_state`（实测：
     * `setAllowSendOutside, allow=true` 后面紧跟着一条 `update_state`）。
     * 所以「收到广播」就是「门开了」的凭据，比我们自己记一个标志可靠。
     */
    var qqDoorOpened: Boolean = false
        private set

    /**
     * 已发出的 QQ 音乐方控命令条数。
     *
     * 原车把方向盘方控交给我们之后，按键要靠它才能作用到 QQ 音乐上；
     * 这条计数能看出「方控有没有真的落到 QQ 音乐」。
     */
    var qqControlCount: Int = 0
        private set

    /** 上次发「开门」命令的时刻（用于重试节流）。 */
    private var qqDoorSentAt = 0L

    /** 缓存的「默认媒体源」id（避免 16ms 一次的 tick 里反复读 prefs）。 */
    private var qqSourceCache: String = ""

    /**
     * 缓存的「**当前**媒体源」id。
     *
     * 为什么单独缓存：用户在**卡片来源行**里选 QQ 音乐，写的是
     * `design_music_source_v1`（[Prefs.musicSource]），
     * 与设置页里的「默认媒体源」（`default_music_source_v1`）**是两个不同的键**。
     * 真车诊断包实测：用户只在前者上选过 QQ 音乐，后者**压根没写过**，
     * 于是只读后者 → 采纳门永远关着、开门广播一次都没发。
     */
    private var qqCurrentCache: String = ""

    /** 上次读「默认媒体源」的时刻。 */
    private var qqSourceCheckedAt = 0L

    /**
     * 最近收到的 QQ 广播收藏态缓存（按歌名索引，防广播早于 MediaSession 切歌导致丢失）。
     *
     * 实车诊断包（2026-11-27）证实：QQ 音乐切歌时会先发 `update_song` / `update_state`（已带新歌
     * `key_is_fav`），1~5 秒后 Android `MediaSession` 才更新新歌 metadata；旧逻辑把早到的新歌广播
     * 误判成「迟到的旧歌回报」直接丢弃，等 MediaSession 切过来又把收藏态复位成 UNKNOWN，
     * 导致后台切歌永远拿不到收藏态，必须把 QQ 音乐切到前台触发新广播才能看到。
     */
    private data class CachedQqFav(val state: MediaActions.FavoriteState, val atMs: Long)
    private val recentQqFavByTitle = LinkedHashMap<String, CachedQqFav>()
    private var lastQqFavQueryTitle: String = ""
    private var lastQqFavQueryAt: Long = 0L

    internal fun recordRecentQqFavorite(
        title: String,
        state: MediaActions.FavoriteState,
        now: Long = System.currentTimeMillis(),
    ) {
        val key = title.trim()
        if (key.isEmpty() || !state.known) return
        recentQqFavByTitle.remove(key)
        recentQqFavByTitle[key] = CachedQqFav(state, now)
        while (recentQqFavByTitle.size > 8) {
            val firstKey = recentQqFavByTitle.keys.firstOrNull() ?: break
            recentQqFavByTitle.remove(firstKey)
        }
    }

    internal fun applyRecentQqFavoriteIfPresent(
        title: String,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val key = title.trim()
        if (key.isEmpty()) return false
        val cached = recentQqFavByTitle[key] ?: return false
        val ageMs = now - cached.atMs
        if (ageMs < 0L || ageMs > QQ_FAV_CACHE_TTL_MS) {
            recentQqFavByTitle.remove(key)
            return false
        }
        Logx.i(
            LogTags.MEDIA,
            "命中预到达的 QQ 收藏态缓存",
            "title" to key,
            "favorited" to cached.state.isFavorited,
            "ageMs" to ageMs,
        )
        setFavoriteState(cached.state)
        return true
    }

    /**
     * 当前曲目是 QQ 音乐且收藏态仍未知时，静默发一条 `CMD_ALLOW_SEND_OUTSIDE` 广播请 QQ 回报一次
     * `update_state`（含 `key_is_fav`）。仅在 QQ 音乐进程已运行时发送，绝不冷唤醒。
     */
    private fun requestQqFavoriteSnapshot(title: String) {
        val ctx = context ?: return
        val key = title.trim()
        if (key.isEmpty()) return
        val now = System.currentTimeMillis()
        if (key == lastQqFavQueryTitle && now - lastQqFavQueryAt < QQ_FAV_QUERY_COOLDOWN_MS) return
        if (now - lastQqFavQueryAt < 2_500L) return
        if (!isQqProcessRunning(ctx, now)) return
        lastQqFavQueryTitle = key
        lastQqFavQueryAt = now
        val sent = QqBroadcast.openSendDoor(ctx)
        qqDoorSentAt = now
        qqDoorSentCount++
        Logx.i(
            LogTags.MEDIA,
            "QQ 收藏态未知，静默请求状态快照",
            "title" to key,
            "sent" to sent,
        )
    }

    private var qqRunningCheckedAt = 0L
    private var qqRunningCache = false
    private var qqColdSkipLogged = false

    /**
     * 检查 QQ 音乐车机版进程当前是否已存活（3 秒缓存，避免 16ms ticker 频繁 IPC）。
     *
     * BUG-20261206-01：向未运行的 `com.tencent.qqmusiccar` 发定向广播会冷唤醒其进程，
     * 在 820A 实车上导致打开桌面就自动拉起 QQ 音乐，与椒盐音乐等第三方播放器冲突致卡死。
     * 只有进程已在运行时才允许发 `openSendDoor` 开门广播。
     */
    private fun isQqProcessRunning(ctx: Context, nowMs: Long, force: Boolean = false): Boolean {
        if (!force && nowMs - qqRunningCheckedAt < 3_000L) return qqRunningCache
        qqRunningCheckedAt = nowMs
        val running = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            am?.runningAppProcesses?.any { it.processName == QqBroadcast.PACKAGE } == true
        }.getOrDefault(false)
        qqRunningCache = running
        if (!running) {
            qqDoorOpened = false
        }
        return running
    }

    /** 「允许对外发送」开门命令**已发送次数**（诊断用）。 */
    var qqDoorSentCount: Int = 0
        private set

    /**
     * 上一次的开门判定结果（`null` = 还没判过）。
     *
     * 只用来做「变化时才记日志」—— 判定每 16ms 跑一次，
     * 不去重会把车机磁盘刷爆。
     */
    private var qqDoorDecision: Boolean? = null

    /**
     * QQ 广播的 **method 计数表**（诊断用）。
     *
     * 形如 `update_song×3, update_state×12, update_app_foreground×4`。
     *
     * 为什么不能只看「最后一条 raw」：真车诊断包里最后一条是
     * `update_app_foreground`（QQ 音乐说「我在不在前台」），
     * 它**不含歌名**，看完会误判成「QQ 音乐根本没发曲目广播」。
     * 计数表能一眼看出 QQ 到底发过哪些 method、各几条。
     */
    private val qqBroadcastMethods = LinkedHashMap<String, Int>()

    /** 上面那张计数表的可读形式（诊断包里显示）。 */
    val qqBroadcastMethodSummary: String
        get() = qqBroadcastMethods.entries.joinToString(", ") { "${it.key}×${it.value}" }

    var track: TrackInfo?
        get() = sessionTrack ?: liveBroadcastTrack()
        private set(value) {
            sessionTrack = value
        }
    /** 会话推来的曲目（权威来源）。 */
    private var sessionTrack: TrackInfo? = null

    /**
     * 从 **QQ 车机广播**合成的曲目。
     *
     * 优先级：**会话优先**（有会话就以会话为准），会话没有才用广播合成的。
     */
    private var broadcastTrack: TrackInfo? = null

    /**
     * QQ 广播进度外推锚点（毫秒）。
     *
     * QQ 音乐车机版仅在切歌/启停/拖动时广播一次 `curr_time`，播放期间不会逐秒广播进度；
     * 若直接把静态 `payload.positionMs` 喂给歌词引擎，`-1` 屏中央歌词与进度条会停在首句不动。
     * 在播放态按 `SystemClock.elapsedRealtime()` 外推实时位置，收到新 `curr_time` 时自动重锚纠偏。
     */
    private var broadcastPosAnchorMs: Long = 0L
    private var broadcastPosAnchorAtElapsedMs: Long = 0L

    private fun anchorBroadcastPosition(posMs: Long) {
        broadcastPosAnchorMs = posMs.coerceAtLeast(0L)
        broadcastPosAnchorAtElapsedMs = android.os.SystemClock.elapsedRealtime()
    }

    private fun liveBroadcastTrack(): TrackInfo? {
        val bt = broadcastTrack ?: return null
        if (!bt.playing) return bt
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = (now - broadcastPosAnchorAtElapsedMs).coerceAtLeast(0L)
        val raw = broadcastPosAnchorMs + elapsed
        val clamped = if (bt.durationMs > 0L) raw.coerceIn(0L, bt.durationMs) else raw
        return if (clamped == bt.positionMs) bt else bt.copy(positionMs = clamped)
    }

    // 收藏态 / 播放模式

    /**
     * 当前**收藏态**（三态：已收藏 / 未收藏 / 不知道）。
     *
     * ## 三态为什么不能省
     *
     * QQ 音乐只在 `update_song` 那类广播里带 `key_is_fav`，
     * `update_state`（只有播放态）里**没有** →
     * 那时若当成「未收藏」，界面会在每次播放态更新时闪一下「未收藏」，
     * **用户看着像收藏状态丢了**。
     */
    var favoriteState: MediaActions.FavoriteState = MediaActions.FavoriteState.UNKNOWN
        private set

    /**
     * 当前**播放模式**（null = 不知道）。
     *
     * ## 网易云：问得出来
     *
     * 发 `"get_play_mode_action"`，它用会话事件回（见 [NeteaseMediaActions]）。
     *
     * ## QQ 音乐：问不出来
     *
     * 它的三方广播里没有播放模式字段，URI 协议也只有「设置」没有「读取」→
     * 所以 QQ 的模式只能由桌面**自己记**（记自己下发的最后一次）。
     */
    var playModeState: MediaActions.PlayModeState = MediaActions.PlayModeState.UNKNOWN
        private set

    /**
     * 写收藏态（变了才通知上层）。
     *
     * @param state 新的收藏态
     * @param optimistic true = 这是**乐观**写入（等回报的兜底），
     *   不作废挂起的乐观更新
     */
    private fun setFavoriteState(state: MediaActions.FavoriteState, optimistic: Boolean = false) {
        // 播放器的**权威回报**到了 → 挂起的乐观更新作废（以回报为准）。
        if (!optimistic) cancelPendingFavorite()
        if (favoriteState == state) return
        Logx.event(
            LogTags.MEDIA, "收藏态变化",
            "old" to (favoriteState.favorited?.toString() ?: "unknown"),
            "new" to (state.favorited?.toString() ?: "unknown"),
            "乐观" to optimistic,
        )
        favoriteState = state
        syncBridgeActionState()
        actionStateListeners.forEach { it.onActionStateChanged(favoriteState, playModeState) }
    }

    /**
     * **挂起中的乐观收藏更新**。
     *
     * ## 为什么不立即乐观更新
     *
     * 收藏按钮是**实心/空心**的心形 —— 立即乐观更新的话，
     * 界面会先跳成实心，几十毫秒后又被播放器的权威回报纠正回来 →
     * **肉眼看到一次闪烁**（看着像按钮抽风）。
     *
     * → 改成**延后乐观**：下发后先等播放器回报；
     * 回报到了就用回报值；一直没人回报（比如这个播放器不回报），
     * [OPTIMISTIC_FAVORITE_MS] 之后才落乐观值。
     *
     * 播放模式那边没有这个问题（图标是 repeat / repeat_one / shuffle，
     * 闪一下不明显，而且 QQ 根本不回报模式 → 必须立即乐观），所以它不走这里。
     */
    private var pendingFavorite: Runnable? = null

    /** 取消挂起的乐观收藏更新。 */
    private fun cancelPendingFavorite() {
        pendingFavorite?.let { main.removeCallbacks(it) }
        pendingFavorite = null
    }

    /**
     * 排一个**延后**的乐观收藏更新。
     *
     * @param target true = 乐观认为「已收藏」
     */
    private fun scheduleOptimisticFavorite(target: Boolean) {
        cancelPendingFavorite()
        val state = if (target) {
            MediaActions.FavoriteState.FAVORITED
        } else {
            MediaActions.FavoriteState.NOT_FAVORITED
        }
        val job = Runnable {
            pendingFavorite = null
            setFavoriteState(state, optimistic = true)
        }
        pendingFavorite = job
        main.postDelayed(job, OPTIMISTIC_FAVORITE_MS)
    }

    /**
     * 写播放模式（变了才通知上层）。
     *
     * @param state 新的播放模式
     */
    private fun setPlayModeState(state: MediaActions.PlayModeState) {
        if (playModeState == state) return
        playModeState = state
        syncBridgeActionState()
        actionStateListeners.forEach { it.onActionStateChanged(favoriteState, playModeState) }
    }

    /** 把当前收藏态 / 播放模式 / 能力同步给原车媒体桥（供小咔查询）。 */
    private fun syncBridgeActionState() {
        val caps = actionCaps
        val oemMode = when (playModeState.mode) {
            MediaActions.PlayMode.REPEAT_ONE -> 1
            MediaActions.PlayMode.SHUFFLE -> 2
            else -> 0
        }
        OfficialMediaBridge.updateActionState(
            supportCollect = caps.favorite,
            collected = favoriteState.isFavorited,
            supportLoopMode = caps.playMode,
            loopMode = oemMode,
        )
    }

    /**
     * 换歌 → 收藏态复位成「**不知道**」。
     *
     * 新歌的收藏态要么由播放器重发 metadata 带来（网易云），
     * 要么由下一条 `update_song` 广播带来（QQ 音乐）。
     */
    internal fun resetActionStateOnSongChange() {
        setFavoriteState(MediaActions.FavoriteState.UNKNOWN)
        // 换歌了 → 上一首歌挂起的乐观更新没有意义。
        cancelPendingFavorite()
        // 换歌了 → 上一首歌的指令目标/回滚快照一并作废（二三）：
        // onFavoriteResult 再带着旧歌的结果来，也不能写进新歌的状态。
        lastFavoriteTarget = null
        favoriteStateBeforeSend = null
        // 播放模式是**播放器级**的（不是歌曲级）→ 换歌不该清它。
        syncBridgeActionState()
    }

    /**
     * 当前会话的**运行时探测**结果。
     *
     * ## 干什么用
     *
     * 能力表（[MediaActions.capsOf]）只覆盖逆向过的三个播放器；
     * 桌面上还有一堆别的音乐 App → 靠**标准 MediaSession 通道**兜底。
     *
     * 但不能无脑乱发 → 先看这个会话**自己发布的事实**：
     *
     * - metadata 里**有**心形评分 → 它用标准收藏语义 → 可以亮收藏按钮；
     * - `PlaybackState` **暴露了**模式字段 → 它用标准模式语义 → 可以亮播放模式按钮。
     *
     * @return 探测结果；**null = 没有会话**（探不到 → 兜底一律不支持）
     */
    val actionProbe: MediaActions.Probe?
        get() {
            val c = MusicSessionTracker.get().boundController() ?: return null
            // 只认**当前曲目**那个包的会话 —— 别的 App 的会话探出来的事实
            // 跟当前播放器没关系（会话是全局的，当前绑定的未必是当前在播的）。
            val cur = track?.pkg
            if (cur != null && c.packageName != cur) return null
            val metadata = runCatching { c.metadata }.getOrNull()
            val state = runCatching { c.playbackState }.getOrNull()
            return MediaActions.Probe(
                favoriteHeart = StandardMediaActions.favoriteHeart(metadata),
                repeatMode = StandardMediaActions.repeatModeOf(state),
                shuffleMode = StandardMediaActions.shuffleModeOf(state),
            )
        }

    /**
     * 当前播放器**实际支持**哪些动作（能力表 + 运行时探测）。
     *
     * 这是界面决定「按钮亮不亮」的唯一依据。
     */
    val actionCaps: MediaActions.Caps
        get() = MediaActions.capsOf(track?.pkg, actionProbe)

    /**
     * 从**当前会话的 metadata** 里读收藏态（→ 通用化）。
     *
     * 走标准通道的播放器（网易云 / 汽水 / 其它）都把收藏态放在**心形评分**里，
     * 收藏 / 取消收藏后都会重发 metadata → 这里直接读当前控制器的那份。
     */
    private fun readFavoriteFromSession() {
        val c = MusicSessionTracker.get().boundController() ?: return
        // 同上：只认当前曲目那个包的会话
        val cur = track?.pkg
        if (cur != null && c.packageName != cur) return
        val heart = StandardMediaActions.favoriteHeart(runCatching { c.metadata }.getOrNull()) ?: return
        setFavoriteState(
            if (heart) MediaActions.FavoriteState.FAVORITED
            else MediaActions.FavoriteState.NOT_FAVORITED,
        )
    }

    /**
     * 下一次收藏指令的**目标状态**（true = 收藏）。
     *
     * 播放器回报结果时用它来校正状态
     * （见 [trackerActionListener] 的 [MusicSessionTracker.ActionStateListener.onFavoriteResult]）。
     */
    private var lastFavoriteTarget: Boolean? = null

    /** 下发收藏指令**之前**的状态（失败要回滚到它）。 */
    private var favoriteStateBeforeSend: MediaActions.FavoriteState? = null

    /**
     * 上一次**成功下发**收藏指令的时刻（二三）。
     *
     * QQ 的收藏回报走服务器推送、会迟到且乱序（实测 61 秒）——
     * 刚下发之后的短暂窗口里，与目标相反的回报是**上一次切换的回声**，
     * 不能让它把心形打回去。宽限窗长度见 [FAVORITE_ECHO_GRACE_MS]。
     */
    private var lastFavoriteSentAt = 0L

    /**
     * **收藏 / 取消收藏**当前歌曲。
     *
     * ## 三态在这里怎么用
     *
     * 状态「不知道」时，按下收藏按钮 → **收藏**（不是「取消收藏」）。
     * 理由：用户点收藏按钮的心智是「我想收藏它」，
     * 不是「我想把状态翻转一下」。
     *
     * ## 乐观更新
     *
     * 下发成功就先按目标状态更新界面，等播放器把真实状态带回来再校正
     * （网易云重发 metadata / QQ 音乐重发 `update_song`）。
     *
     * @return 是否真的下发了（false = 当前播放器不支持，或下发失败）
     */
    fun toggleFavorite(): Boolean {
        val pkg = track?.pkg
        if (!actionCaps.favorite) {
            Logx.i(LogTags.MEDIA, "收藏：当前播放器不支持", "pkg" to (pkg ?: ""))
            return false
        }
        return sendFavoriteTarget(!favoriteState.isFavorited)
    }

    /**
     * 语音「收藏 / 取消收藏」的入口：按**目标态**下发。
     *
     * [toggleFavorite] 是「翻转」，而语音给的是**明确目标**（收藏 / 取消收藏）。
     * QQ 的三方通道只有 toggle（`controlPlay` 里 `case 5` / `case 6` 落在一起，
     * 内部是 `true ^ isFav`），所以语音「收藏」打到一首已收藏的歌上会把它**取消**掉。
     *
     * → 状态已知且已是目标态：不下发；
     * → 状态未知：先要一次 QQ 状态快照（`update_state` 里带 `key_is_fav`），
     *   拿到再判；一直拿不到才按 toggle 兜底。
     *
     * @param desired true = 收藏，false = 取消收藏
     * @return 是否已经处理（true 含「已是目标态，不用下发」）
     */
    fun setFavoriteFromVoice(desired: Boolean): Boolean {
        if (context == null) return false
        val pkg = track?.pkg
        if (!actionCaps.favorite) {
            Logx.i(LogTags.MEDIA, "语音收藏：当前播放器不支持", "pkg" to (pkg ?: ""))
            return false
        }
        if (!favoriteState.known) applyRecentQqFavoriteIfPresent(currentTitle)
        if (favoriteState.known) return decideVoiceFavorite(desired)
        if (pkg != QqBroadcast.PACKAGE) return decideVoiceFavorite(desired)
        val title = currentTitle
        requestQqFavoriteSnapshot(title)
        Logx.i(LogTags.MEDIA, "语音收藏：状态未知，等 QQ 回报快照后再定", "desired" to desired)
        main.postDelayed({
            if (currentTitle != title) {
                Logx.w(
                    LogTags.MEDIA, "语音收藏：等快照期间换歌，放弃下发",
                    "desired" to desired, "title" to title, "now" to currentTitle,
                )
                return@postDelayed
            }
            decideVoiceFavorite(desired)
        }, VOICE_FAV_SNAPSHOT_WAIT_MS)
        return true
    }

    private fun decideVoiceFavorite(desired: Boolean): Boolean {
        if (favoriteState.known && favoriteState.isFavorited == desired) {
            Logx.i(
                LogTags.MEDIA, "语音收藏：已是目标态，不下发",
                "desired" to desired, "pkg" to (track?.pkg ?: ""),
            )
            return true
        }
        if (!favoriteState.known) {
            Logx.w(
                LogTags.MEDIA, "语音收藏：状态仍未知，按 toggle 下发（可能与预期相反）",
                "desired" to desired, "pkg" to (track?.pkg ?: ""),
            )
        }
        return sendFavoriteTarget(desired)
    }

    /** 按目标态下发收藏指令，并挂上回声 / 乐观更新那一套记账。 */
    private fun sendFavoriteTarget(target: Boolean): Boolean {
        val ctx = context ?: return false
        val pkg = track?.pkg
        lastFavoriteTarget = target
        favoriteStateBeforeSend = favoriteState
        val ok = MediaActionsDispatcher.sendFavorite(
            context = ctx,
            controller = MusicSessionTracker.get().boundController(),
            packageName = pkg,
            favorited = target,
            caps = actionCaps,
        )
        if (ok) {
            // **不立即乐观更新** —— 等播放器的权威回报（QQ 的 `update_fav` 广播 /
            // 网易云重发的 metadata）。没人回报时才在 [OPTIMISTIC_FAVORITE_MS] 后兜底。
            lastFavoriteSentAt = System.currentTimeMillis()
            scheduleOptimisticFavorite(target)
        }
        return ok
    }

    /**
     * **切播放模式**（顺序 → 单曲 → 随机 → 顺序）。
     *
     * ## 状态未知时先落到「顺序播放」
     *
     * 见 [MediaActions.nextPlayMode]：随机播放会让用户「下一首听到的歌跟预期不一样」，
     * 在不知道当前状态时先落到最不容易出意外的档位。
     *
     * @return 是否真的下发了
     */
    fun cyclePlayMode(): Boolean {
        val ctx = context ?: return false
        val pkg = track?.pkg
        val caps = actionCaps
        if (!caps.playMode) {
            Logx.i(LogTags.MEDIA, "播放模式：当前播放器不支持", "pkg" to (pkg ?: ""))
            return false
        }
        val next = MediaActions.nextPlayMode(playModeState.mode)
        val ok = MediaActionsDispatcher.sendPlayMode(
            context = ctx,
            controller = MusicSessionTracker.get().boundController(),
            packageName = pkg,
            mode = next,
            caps = caps,
        )
        if (ok) {
            setPlayModeState(MediaActions.PlayModeState(next))
            // 网易云答得出来 → 顺口问一句，用它的答案校正我们记的值。
            MediaActionsDispatcher.requestPlayMode(ctx, MusicSessionTracker.get().boundController(), pkg)
        }
        return ok
    }

    /**
     * 语音「切换播放模式」入口（OEM 码：0=列表循环 1=单曲循环 2=随机播放）。
     *
     * @param oemLoopMode 原车 mediacenter 的 loopMode（0/1/2）
     * @param fallbackPkg 当前无 track 时的兜底目标包名
     */
    fun setPlayModeFromVoice(oemLoopMode: Int, fallbackPkg: String = ""): Boolean {
        val ctx = context ?: return false
        val mode = when (oemLoopMode) {
            1 -> MediaActions.PlayMode.REPEAT_ONE
            2 -> MediaActions.PlayMode.SHUFFLE
            else -> MediaActions.PlayMode.REPEAT_ALL
        }
        val pkg = track?.pkg?.takeIf { it.isNotBlank() } ?: fallbackPkg.trim()
        if (pkg.isEmpty()) return false
        val caps = if (pkg == track?.pkg) {
            actionCaps
        } else {
            MediaActions.capsOf(pkg, actionProbe)
        }
        if (!caps.playMode) {
            Logx.i(LogTags.MEDIA, "语音播放模式：当前播放器不支持", "pkg" to pkg, "oemMode" to oemLoopMode)
            return false
        }
        val ok = MediaActionsDispatcher.sendPlayMode(
            context = ctx,
            controller = MusicSessionTracker.get().boundController(),
            packageName = pkg,
            mode = mode,
            caps = caps,
        )
        Logx.i(
            LogTags.MEDIA, "语音播放模式",
            "oemMode" to oemLoopMode, "mode" to mode.name, "pkg" to pkg, "ok" to ok,
        )
        if (ok) {
            setPlayModeState(MediaActions.PlayModeState(mode))
            MediaActionsDispatcher.requestPlayMode(ctx, MusicSessionTracker.get().boundController(), pkg)
        }
        return ok
    }

    var lyric: LyricTimeline? = null
        private set
    var lyricIndex: Int = -1
        private set
    var lyricWipe: Float = 0f
        private set
    var lyricState: String = ""
        private set

    /**
     * 启动时从 [LastTrackStore] 恢复出来的「上次歌曲」状态。
     *
     * UI 层据此显示
     * 上次的歌名 / 歌手 / 总时长 / 进度，以及来源徽标（包名）。
     */
    var lastRestored: LastTrackStore.State? = null
        private set

    /** 失败冷却：记录「哪一首歌」在什么时候失败（按歌冷却）。 */
    private var lastFailAt = 0L
    private var lastFailKey = ""
    private var lyricNotFound = false

    /**
     * 正在取歌词的**歌名 key**（null = 没有请求在飞）。
     *
     * 之前是一个布尔量 只能表达「有没有请求在飞」。
     * 但同一时刻可能有两次请求在飞（切歌后旧歌的结果还没回来），
     * 布尔量没法区分「是我这次的结果」还是「别人的」，
     * 于是过期结果被丢弃时（`key != lastLyricSongKey`）标志位不复位，
     * 下一轮同歌的请求会被 `if (sameSong && inFlight) return` 挡掉 → 歌词永远不出来。
     * 改成按 key 作用域后：谁的结果谁负责清自己的标记。
     */
    private var lyricFetchInFlightKey: String? = null

    /** 「歌词加载中」超时的代数：新一轮进入加载中时作废上一轮挂着的超时。 */
    private var lyricLoadingGeneration = 0
    private var lastLyricSongKey = ""
    private var broadcastLyric: LyricTimeline? = null
    private var broadcastSongKey = ""

    /**
     * 来自**会话事件**的歌词。
     *
     * 网易云音乐车机版把歌词塞进 `MediaMetadata`（`android.media.metadata.LYRIC`）
     * **或**用会话事件推（`wt_music_lyric`）—— 走哪一条由车机配置决定，
     * 两条都得接（协议见 [NeteaseSessionLyric]）。
     */
    private var sessionLyric: LyricTimeline? = null

    /** 会话歌词对应的歌 key（空串 = 还没有会话歌词）。 */
    private var sessionLyricSongKey = ""

    /**
     * 收到的**会话歌词事件**条数。
     *
     * 真车排障时最想知道的是「网易云到底有没有往会话里推歌词」——
     * 计数为 0 就说明那台车的 `notifyLyricManner` 走的是 metadata 通道，
     * 或者压根没推。
     */
    var sessionLyricEventCount: Int = 0
        private set

    /** 最近一次会话歌词事件的行数（0 = 没收到过）。 */
    var sessionLyricLines: Int = 0
        private set

    /**
     * 最近一次会话歌词的**来源**（诊断用）。
     *
     * `netease-metadata` = 走 metadata 的 `android.media.metadata.LYRIC`；
     * `netease-session-event` = 走会话事件 `wt_music_lyric`。
     */
    var sessionLyricSource: String = ""
        private set

    /**
     * 当前显示的歌词是不是来自会话事件。
     *
     * 决定「播放器让我们清空歌词」（加载中 / 出错）时要不要把界面上那份一起清掉 ——
     * 只有本来就是它给的才清，否则会把联网查来的好歌词误伤。
     */
    private var lyricFromSession = false
    private var tickerRunning = false

    /**
     * 当前歌词**来源候选自带的时长**（ms）；0 = 不知道（本地缓存 / 旧接口兜底）。
     *
     * 用来复核「挂上去的歌词是不是这首歌的那个长度」。
     * 车机会话的总时长常常晚几秒才推过来（诊断包实测晚 3.1 秒），
     * 取词那一刻时长可能是 0 —— 那时只能靠「同分取更长」来猜；
     * 等真实时长到齐，这里就能复核，差太多就重取（见 [revalidateLyricVersion]）。
     */
    private var lyricSourceDurationMs = 0L

    /**
     * 播放器自报的「当前正在唱的那一句」。
     *
     * 空串 = 这个来源不报（普通播放器），或这一帧拿不到。
     * 有值时**它优先于** LRC 时间轴算出来的当前行 —— 见 [recomputeLyric]。
     */
    private var playerCurrentLine: String = ""

    /**
     * 上一次**显示**出去的当前行文字。
     *
     * 用来判断「播放器自报的当前句变了」——
     * LRC 的行号没变但自报句变了时，界面也得跟着刷新，
     * 否则新的一句要等到行号跳了才显示出来。
     */
    private var lyricLiveText: String = ""
    private var lastFallbackLiveLine: String = ""
    private var lastFallbackState: String = ""
    private var tickerFastMode: Boolean = false

    /** 会话消失后的清空计时器代数。 */
    private var nullClearGeneration = 0
    private var pendingClearGeneration = 0

    /**
     * 连续收到多少次「没有会话」的通知。
     *
     * 用来判断会话是不是**真的**没了：追一次 null 可能只是重扫的空档，
     * 连续两次（约 5s）就是真没了。
     */
    private var consecutiveNullNotifies = 0

    private val ticker = object : Runnable {
        override fun run() {
            if (!tickerRunning) return
            recomputeLyric()
            // 开门重试（只在「默认源是 QQ 且门还没开」时才真的发广播）
            maybeOpenQqDoor()
            val activeTimeline = track?.playing == true && lyric?.isEmpty == false
            tickerFastMode = activeTimeline
            val nextDelay = if (activeTimeline) LYRIC_TICK_MS else LYRIC_IDLE_TICK_MS
            main.postDelayed(this, nextDelay)
        }
    }

    private val nullClearRunnable = Runnable {
        if (started && pendingClearGeneration == nullClearGeneration) clearToIdle()
    }

    private val qqReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            runCatching { handleQqLyricBroadcast(intent ?: return) }
                .onFailure { Logx.w(LogTags.MEDIA, "处理 QQ 歌词广播异常", it) }
        }
    }

    private val retainedClients = linkedSetOf<String>()

    /**
     * 按客户端标识（如 MainActivity / GlobalDockService / ClusterLyricsService）引用计数启动媒体总控。
     * 避免单个 Activity 销毁时误停同进程常驻服务的媒体监听。
     */
    fun retain(context: Context, clientTag: String) {
        synchronized(retainedClients) {
            retainedClients.add(clientTag)
        }
        start(context)
    }

    /** 释放客户端引用；仅当无任何活跃客户端时才停止媒体总控。 */
    fun release(clientTag: String) {
        val shouldStop = synchronized(retainedClients) {
            retainedClients.remove(clientTag)
            retainedClients.isEmpty()
        }
        if (shouldStop) stop()
    }

    fun start(context: Context) {
        if (started) return
        val app = context.applicationContext
        this.context = app
        started = true
        // 上次歌曲状态：启动时恢复
        store = LastTrackStore(app)
        // 读「默认媒体源」—— QQ 广播的采纳条件之一。
        runCatching {
            val p = com.cardesk.launcher.core.Prefs(app)
            prefs = p
            lyricTimeOffsetMs = p.lyricTimeOffsetMs.toLong()
            clusterLyricEnabledCache = p.clusterLyricProjectionEnabled
        }
        restoreLastSongState()
        MusicSessionTracker.get().addListener(trackerListener)
        MusicSessionTracker.get().addActionStateListener(trackerActionListener)
        MusicSessionTracker.get().start(context)
        // 把「广播来源的方控」落点交给 tracker ——
        // 原车把方向盘方控交给我们之后，按键要能真的作用到 QQ 音乐上
        //（它没有可用会话，`transportControls` 发过去没人接）。
        MusicSessionTracker.get().broadcastControl = { action -> sendQqControl(action) }
        MusicSessionTracker.get().onNonBluetoothPlaybackStopped = { _ ->
            if (started && isBluetoothPreferredAndIdle()) {
                scheduleBluetoothSinkPreArm(app, "other-audio-stopped", longArrayOf(350L))
            }
        }
        registerQqReceiver(app)
        registerBtSinkReceiver(app)
        // 默认源是 QQ 音乐的话，先把「允许对外发送」这扇门打开 ——
        // 不开门，QQ 音乐一个字节都不会往外广播（歌名、歌词全都没有）。
        maybeOpenQqDoor(force = true)
        // 熄火前停留在「蓝牙」音源时：开机自动清理失焦残留的原车 wecarflow 抢断监听，并静默预激活 E03 蓝牙 A2DP Sink 音频焦点（onPrepare），
        // 保证全程静音不自启播放，但用户在手机播客/音乐 App 点击播放时车机立即可出声、不再被 BTMusicManager / A2dpSinkStreamHandler 反向暂停。
        if (isBluetoothPreferredAndIdle()) {
            qqCurrentCache = MediaSources.BLUETOOTH_ID
            val tracker = MusicSessionTracker.get()
            tracker.lockToPackage("com.android.bluetooth")
            StockBluetoothGuard.ensureReadyForBluetooth(
                context = app,
                reason = "cold-start",
                bluetoothAlreadyPlaying = tracker.isBluetoothActivelyPlaying(),
                wecarflowActivelyPlaying = tracker.isPackageActivelyPlaying(StockBluetoothGuard.WECARFLOW_PKG),
            )
            scheduleBluetoothSinkPreArm(app, "cold-start", longArrayOf(600L, 2_600L))
            scheduleEnsureBluetoothA2dpSink(app, null, "cold-start", longArrayOf(1_200L))
        }
        tickerRunning = true
        main.post(ticker)
        Logx.i(
            LogTags.MEDIA, "媒体总控启动",
            "lyricTickMs" to LYRIC_TICK_MS,
            "failCooldownMs" to LYRIC_FAIL_COOLDOWN_MS,
        )
    }

    fun stop() {
        synchronized(retainedClients) { retainedClients.clear() }
        // —— 退出前把当前状态落盘
        track?.let { persistTrack(it, force = true) }
        started = false
        tickerRunning = false
        syncClusterLyricOverlay(forceInactive = true)
        OemDimClusterBridge.stop()
        Logx.i(LogTags.MEDIA, "媒体总控停止", "title" to (track?.title ?: ""))
        main.removeCallbacksAndMessages(null)
        MusicSessionTracker.get().removeListener(trackerListener)
        MusicSessionTracker.get().removeActionStateListener(trackerActionListener)
        MusicSessionTracker.get().stop()
        // 广播来源的方控落点也要一起摘掉。
        MusicSessionTracker.get().broadcastControl = null
        MusicSessionTracker.get().onNonBluetoothPlaybackStopped = null
        runCatching { context?.unregisterReceiver(qqReceiver) }
        runCatching { context?.unregisterReceiver(btSinkReceiver) }
    }

    fun addListener(l: Listener) {
        listeners.add(l)
        l.onMediaChanged(track ?: restoredFallback())
        l.onLyricChanged(lyric, lyricIndex, lyricWipe)
        (l as? RestoredListener)?.onLastTrackRestored(lastRestored)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    // 收藏态 / 播放模式

    /** 注册「收藏态 / 播放模式」监听（可选，见 [ActionStateListener]）。 */
    fun addActionStateListener(l: ActionStateListener) {
        actionStateListeners.add(l)
        l.onActionStateChanged(favoriteState, playModeState)
    }

    /** 注销「收藏态 / 播放模式」监听。 */
    fun removeActionStateListener(l: ActionStateListener) {
        actionStateListeners.remove(l)
    }

    // ---------------------------------------------------------------- tracker

    private val trackerListener = object : MusicSessionTracker.Listener, MusicSessionTracker.SessionLyricListener {
        /**
         * 会话推来了歌词（网易云 `wt_music_lyric`）。
         */
        override fun onSessionLyric(pkg: String, lrc: String, lines: List<String>, cleared: Boolean) {
            handleSessionLyric(pkg, lrc, lines, cleared)
        }

        override fun onTrackChanged(t: TrackInfo?) {
            if (t == null) {
                if (sessionTrack == null && track == null) {
                    return
                }
                consecutiveNullNotifies++
                // —— 会话消失后延迟 NULL_SESSION_CLEAR_MS 再清空
                // 排障场景：界面突然变成「暂无播放」时，这里能看到会话是被谁收回的
                //
                // 追踪器是 2.5s 一轮，而延迟是 3s —— 只要它**持续**发 null，
                // 这颗延迟 Runnable 就永远被重排，清空**从来不会发生**：
                // 之前绑定的那个会话曲目会一直挂在卡片上（选定来源被僵尸会话占住时，
                // 广播那份也被它挡着）。所以这里加两条立即清空的出口：
                // - 广播那份还在（QQ 音乐车机版就靠它）：会话该让位就让位；
                // - 连续两次 null（约 5s）：会话确实没有了，别再挂着旧曲目。
                val hasBroadcast = broadcastTrack != null
                val needClear = sessionTrack != null &&
                    (hasBroadcast || consecutiveNullNotifies >= NULL_CLEAR_AFTER_NOTIFIES)
                if (needClear) {
                    Logx.i(
                        LogTags.MEDIA, "会话让位（立即清空）",
                        "broadcast" to hasBroadcast,
                        "nullNotifies" to consecutiveNullNotifies,
                    )
                    nullClearGeneration++
                    main.removeCallbacks(nullClearRunnable)
                    clearToIdle()
                    return
                }
                Logx.i(LogTags.MEDIA, "会话消失（延迟清空）", "delayMs" to NULL_SESSION_CLEAR_MS)
                nullClearGeneration++
                pendingClearGeneration = nullClearGeneration
                main.removeCallbacks(nullClearRunnable)
                main.postDelayed(nullClearRunnable, NULL_SESSION_CLEAR_MS)
                return
            }
            consecutiveNullNotifies = 0
            nullClearGeneration++
            main.removeCallbacks(nullClearRunnable)
            val prev = track
            val changed = isTrackChanged(track, t)
            // **会话优先** —— 真的有会话了，就把广播合成的曲目让位。
            //
            // QQ 音乐车机版那种「只有广播、没有会话」的来源，全靠广播撑着；
            // 一旦有别的 App（爱趣听 / 网易云…）真的接管了会话，
            // 广播那份就必须让位，否则仪表上会一直挂着上一首 QQ 音乐的歌。
            if (broadcastTrack != null) {
                broadcastTrack = null
                OfficialMediaBridge.clearBroadcast()
                Logx.i(LogTags.MEDIA, "会话接管，放弃 QQ 广播曲目", "pkg" to t.pkg)
            }
            // 会话推来的 metadata 里没有 bitmap 时，用已经取到的封面补回去；
            // 蓝牙播客冷启动首帧缺省歌手/总时长时，若与落盘同曲则自动回填持久化歌手与总时长。
            val merged = mergeCachedCover(mergeRestoredTrackMeta(t))
            track = merged
            listeners.forEach { it.onMediaChanged(merged) }
            // 会话**自带**位图时也要推给桥（会话没给 Uri 的话，
            // 桥只能靠我们这份位图来给仪表出图）。
            pushArtworkToBridge(merged)
            // 播放器自报的当前句
            //
            // 变了就要重算当前行：LRC 的行号没动、但播放器报的那句变了，
            // 界面也得立刻换成新的一句。
            val liveChanged = playerCurrentLine != merged.playerCurrentLine
            playerCurrentLine = merged.playerCurrentLine
            if (liveChanged) recomputeLyric()
            // 会话没给封面 → 按优先级链自己取一张
            requestCover(merged)
            // 排障场景：换歌 / 歌手时长变了 → 落盘一条；每 2.5s 一次的重复推送只进 Logcat
            val contentChanged = prev == null || prev.title != t.title || prev.artist != t.artist ||
                prev.durationMs != t.durationMs || prev.mediaId != t.mediaId
            if (contentChanged) {
                Logx.i(
                    LogTags.MEDIA, "会话曲目变化",
                    "pkg" to t.pkg, "title" to t.title, "artist" to t.artist,
                    "durationMs" to t.durationMs, "mediaId" to t.mediaId,
                    "playing" to t.playing, "sourceId" to t.sourceId,
                )
            } else {
                Logx.d(
                    LogTags.MEDIA, "会话曲目推送（内容未变）",
                    "pkg" to t.pkg, "title" to t.title, "positionMs" to t.positionMs,
                )
            }
            // 元数据变了 → 立刻落盘
            persistTrack(t, force = changed)
            syncClusterLyricOverlay()
            if (changed) {
                // 换歌 → 收藏态复位成「不知道」。
                //
                // 新歌的收藏态由播放器自己带回来：
                // 网易云重发 metadata（心形评分），QQ 音乐重发 `update_song`（`key_is_fav`）。
                resetActionStateOnSongChange()
                readFavoriteFromSession()
                if (t.pkg == QqBroadcast.PACKAGE && !favoriteState.known) {
                    if (!applyRecentQqFavoriteIfPresent(t.title)) {
                        requestQqFavoriteSnapshot(t.title)
                    }
                }
                onTrackReset(t)
            } else if (t.pkg == QqBroadcast.PACKAGE && !favoriteState.known && t.title.isNotEmpty()) {
                // 冷启动或后台接续播放时若收藏态仍未知，先查预到达缓存，未命中则静默向 QQ 要一次快照
                if (!applyRecentQqFavoriteIfPresent(t.title)) {
                    requestQqFavoriteSnapshot(t.title)
                }
            }
            // 歌词版本复核（把触发条件补齐）
            //
            // 取词那一刻如果车机会话还没给出总时长（换歌瞬间很常见），
            // 就判别不出「专辑原版」和「电台剪辑版」—— 两者歌名歌手都相同，分数一样，
            // 只能靠「同分取更长」来猜。猜错了整首歌的歌词就越走越偏。
            //
            // 原来的条件是 `prev.durationMs <= 0 && t.durationMs > 0`，而且**只在
            // 「曲目内容没变」的分支里**调。可是「时长从 0 变成真值」在
            // [isTrackChanged] 里恰好算「变了」（时长差 >2s）→ 走的是上面的
            // `onTrackReset` 分支 → 这条复核**一次都没跑过**
            // （真机诊断包实测：日志里「复核」0 命中）。
            //
            // 现在改成：**只要时长变了就复核**，与「曲目变没变」无关。
            // 复核本身是安全的 —— 歌名/歌手/时长都没到齐时它会自己提前返回。
            if (prev != null && t.durationMs > 0 && prev.durationMs != t.durationMs) {
                revalidateLyricVersion(t)
            }
        }

        override fun onPlaybackChanged(playing: Boolean, positionMs: Long) {
            val cur = track ?: return
            val playStateFlipped = cur.playing != playing
            if (!playStateFlipped && cur.positionMs == positionMs) return
            track = cur.copy(playing = playing, positionMs = positionMs)
            // 进度每 200ms 推一次，这里只进 Logcat（播放/暂停的切换由会话层记 INFO）
            Logx.d(
                LogTags.MEDIA, "播放进度推送",
                "pkg" to cur.pkg, "playing" to playing, "positionMs" to positionMs,
            )
            // 播放/暂停翻转时立即推 UI（0 延迟同步 -1 屏音源胶囊与播放键）；常规进度变化按 1s 粒度节流
            val nowMs = System.currentTimeMillis()
            if (playStateFlipped || nowMs - lastPositionPushAt >= POSITION_PUSH_MS) {
                lastPositionPushAt = nowMs
                listeners.forEach { it.onMediaChanged(track) }
            }
            if (playStateFlipped) {
                syncClusterLyricOverlay()
            }
            // 进度同样要落盘；刚进入播放态时强制同步一次记忆音源槽位
            persistTrack(track ?: return, force = playStateFlipped && playing)
        }
    }

    /**
     * 会话侧的**收藏态 / 播放模式**监听（→ 通用化）。
     *
     * ## 这条通道是谁
     *
     * [MusicSessionTracker] 从**会话元数据**里读**心形评分**（= 收藏态），
     * 从**会话事件**里读网易云答回来的播放模式。
     *
     * ## 收藏态为什么不再只认网易云
     *
     * 汽水（`com.luna.music.car`）也把收藏态放在**心形评分**里
     * （逆向：`CoreRemoteControlListener.onSetRating` → `handleCollectOrUnCollectCommand`），
     * 而且它收藏完会重发 metadata → **同一套读法**就能拿到。
     *
     * ## 但要分清「是谁的收藏态」
     *
     * 别的 App 的会话事件也会走到这里 →
     * 只有**当前曲目那个包**的状态才认（`pkg` 对不上就丢）。
     */
    private val trackerActionListener = object : MusicSessionTracker.ActionStateListener {
        override fun onActionStateChanged(favoriteHeart: Boolean?, playModeCode: Int?, pkg: String?) {
            // 只认**当前**播放器的会话 —— 别的 App 的会话事件也会走到这里。
            val cur = track?.pkg
            // 收藏态：**标准通道**通用（网易云 / 汽水 / 其它未适配的播放器）
            if (favoriteHeart != null && pkg != null && pkg == cur) {
                setFavoriteState(
                    if (favoriteHeart) MediaActions.FavoriteState.FAVORITED
                    else MediaActions.FavoriteState.NOT_FAVORITED,
                )
            }
            // 播放模式编码是**网易云口径**（1/2/3），只有网易云会回
            if (playModeCode != null && pkg == MediaButtonTransport.NETEASE_PACKAGE) {
                val mode = MediaActions.playModeFromNeteaseCode(playModeCode)
                if (mode != null) setPlayModeState(MediaActions.PlayModeState(mode))
            }
        }

        /**
         * 播放器回报了「收藏指令的结果」。
         *
         * ## 为什么要校正
         *
         * 网易云进程内缓存的收藏态，和它发出来的 metadata **可能不一致**
         * （缓存 true、metadata false）→ 桌面按 metadata 判「未收藏」，
         * 再发一次收藏指令，网易云回「已经是收藏状态了」→ **什么都不会变**，
         * 界面却停在「未收藏」。
         *
         * → 听到回报就**校正**（`0` 成功 / `-2` 本来就是这样 → 都按目标态；
         * 其它 → 失败，**回滚**到下发前的状态）。
         */
        override fun onFavoriteResult(code: Int, message: String, pkg: String?) {
            if (pkg != null && pkg != track?.pkg) return
            val target = lastFavoriteTarget ?: return
            val corrected = MediaActions.favoriteStateFromResult(code, target)
            if (corrected != null) {
                setFavoriteState(corrected)
                return
            }
            // 失败 → 回到下发前的状态（别让界面停在「以为收藏了」）
            cancelPendingFavorite()
            favoriteStateBeforeSend?.let { setFavoriteState(it) }
            Logx.i(
                LogTags.MEDIA, "收藏指令失败，已回滚",
                "code" to code, "message" to message, "pkg" to (pkg ?: ""),
            )
        }
    }

    private var lastPositionPushAt = 0L

    // ---------------------------------------------------------------- 封面

    /**
     * 已经取到的封面（按歌记住）。
     *
     * 会话推来的 metadata 里通常**没有** bitmap（车机音乐 App 大多只给 URI，
     * 有的连 URI 都不给，所以封面是我们自己按优先级链取回来的。
     * 会话每 200ms~2.5s 推一次 metadata，若不留着，取回来的封面会被立刻抹掉。
     */
    private var coverBitmap: Bitmap? = null
    private var coverBitmapKey: String = ""

    /** 正在取封面的那首歌的键（同一首歌不重复请求）。 */
    private var coverRequestKey: String = ""

    /** 封面请求代数号：切歌后旧请求的结果要丢弃。 */
    private var coverRequestGen = 0

    /**
     * 会话没给 bitmap、但我们已经取过这首歌的封面 → 把封面补回去。
     */
    private fun mergeCachedCover(t: TrackInfo): TrackInfo {
        if (t.artwork != null) return t
        val bmp = coverBitmap ?: return t
        if (coverBitmapKey.isEmpty()) return t
        if (coverBitmapKey != CoverLoader.songKey(t.mediaId, t.title, t.artist)) return t
        return t.copy(artwork = bmp)
    }

    /**
     * 蓝牙 AVRCP 冷启动或重连初期常只推 `title`、漏推 `artist` 与 `durationMs=0`；
     * 若与上次持久化曲目（`lastRestored`）同包同名，直接补齐已知的节目名与总时长。
     */
    private fun mergeRestoredTrackMeta(t: TrackInfo): TrackInfo {
        // 蓝牙已断开（STATE_ERROR 蓝牙音频已断开连接）时严禁回填设备 1 落盘的旧曲目，让双屏干净回落到「等待手机蓝牙播放」
        if (t.pkg == "com.android.bluetooth" && MusicSessionTracker.get().isBoundBluetoothDisconnected()) {
            return t
        }
        val saved = lastRestored
        // 蓝牙连接初期处于暂停待命态时，常先推送 `Not Provided` / 空标题占位；
        // 若与上次落盘曲目同包且上次保存了真实标题，直接沿用上次节目/歌曲快照，避免覆盖成 `Not Provided`。
        if (!t.playing && (t.title.isBlank() || t.title == MusicSessionTracker.NO_PLAYBACK || MediaText.isPlaceholderTrackTitle(t.title))) {
            if (saved != null && !saved.isEmpty && saved.packageName == t.pkg && !MediaText.isPlaceholderTrackTitle(saved.title)) {
                return t.copy(
                    title = saved.title,
                    artist = saved.artist,
                    durationMs = if (t.durationMs > 0L) t.durationMs else saved.durationMs,
                    positionMs = if (t.positionMs > 0L) t.positionMs else saved.positionMs,
                )
            }
            return t
        }
        if (t.title.isBlank() || MediaText.isPlaceholderTrackTitle(t.title)) return t
        if (saved == null || saved.isEmpty || saved.packageName != t.pkg) return t
        if (saved.title != MediaText.stableSongTitle(t.title)) return t
        val patchedArtist = if (t.artist.isBlank() && saved.artist.isNotBlank()) saved.artist else t.artist
        val patchedDuration = if (t.durationMs <= 0L && saved.durationMs > 0L) saved.durationMs else t.durationMs
        if (patchedArtist == t.artist && patchedDuration == t.durationMs) return t
        return t.copy(artist = patchedArtist, durationMs = patchedDuration)
    }

    /**
     * 把封面推给原车媒体桥。
     *
     * ## 为什么需要这一步
     *
     * 仪表的封面走 `IMediaInfo#getArtwork()`（返回 `android.net.Uri`）。
     * 桥自己能拿到的是**会话 metadata 里的 Uri 字符串**；
     * 但下面两种情况它拿不到：
     * - 会话只给了**位图**、没给 Uri；
     * - **根本没有会话** —— QQ 音乐车机版不发布会话，它的广播里也没有图
     *   （实测 apk：广播字段只有 `key_title` / `key_artist` / `key_album` / `key_is_fav`）。
     *
     * 这两种情况下，唯一的图就是**我们自己取到的那张**
     * （会话位图，或 [CoverLoader] 搜出来的网络图）。
     *
     * 压 JPEG + 落盘 + 换 Uri 都在桥的 worker 线程上做（主线程不碰文件 IO）。
     */
    private fun pushArtworkToBridge(t: TrackInfo?) {
        val bmp = t?.artwork ?: return
        val key = BridgeArtwork.songKey(t.pkg, t.title, t.artist)
        if (key.isEmpty()) return
        OfficialMediaBridge.updateArtwork(bmp, key)
        context?.let { ctx ->
            OemDimClusterBridge.cacheCoverForSong(ctx, key, bmp)
        }
    }

    /**
     * 按优先级链取封面。
     *
     * 链路：会话 bitmap → → → 网络搜索
     * （`CoverArtSearch`：先 QQ 音乐，再酷狗）。
     *
     * 取回来后写进 [coverBitmap]（同一首歌复用）并推给 UI。
     */
    private fun requestCover(t: TrackInfo) {
        val ctx = context ?: return
        if (t.artwork != null) return
        // 占位标题（蓝牙没拿到 AVRCP 元数据时的 `Not Provided` 一类）**不搜**：
        // 拿它去搜只会搜回一张无关封面，先显示错图、真封面到了再换 —— 导航页又闪一次。
        if (MediaText.isPlaceholderTrackTitle(t.title)) return
        val key = CoverLoader.songKey(t.mediaId, t.title, t.artist)
        if (coverRequestKey == key) return
        coverRequestKey = key
        val gen = ++coverRequestGen
        Logx.i(
            LogTags.MEDIA, "开始取封面",
            "key" to key, "title" to t.title, "artist" to t.artist,
            "hasUri" to t.artworkUri.isNotEmpty(), "uri" to t.artworkUri,
        )
        CoverLoader.fetch(
            context = ctx,
            title = t.title,
            artist = t.artist,
            durationMs = t.durationMs,
            mediaId = t.mediaId,
            artworkUri = t.artworkUri,
            album = t.album,
            pkg = t.pkg,
        ) { bmp, source ->
            if (gen != coverRequestGen) {
                Logx.d(LogTags.MEDIA, "丢弃过期封面结果", "key" to key)
                return@fetch
            }
            if (bmp == null) {
                Logx.i(
                    LogTags.MEDIA, "封面获取失败（保持占位图）",
                    "key" to key, "title" to t.title, "artist" to t.artist,
                )
                return@fetch
            }
            coverBitmap = bmp
            coverBitmapKey = key
            val cur = track ?: return@fetch
            // 期间换歌了 → 这张封面不属于当前歌，丢弃
            if (CoverLoader.songKey(cur.mediaId, cur.title, cur.artist) != key) {
                Logx.d(LogTags.MEDIA, "封面结果已过期（当前是别的歌）", "key" to key)
                return@fetch
            }
            if (sessionTrack != null) {
                sessionTrack = cur.copy(artwork = bmp)
            } else {
                broadcastTrack = cur.copy(artwork = bmp)
            }
            listeners.forEach { it.onMediaChanged(track) }
            // 把封面推给原车媒体桥 → 仪表才有图。
            pushArtworkToBridge(track)
            Logx.i(
                LogTags.MEDIA, "封面已回填",
                "key" to key, "source" to source, "w" to bmp.width, "h" to bmp.height,
            )
        }
    }

    // ---------------------------------------------------------------- 持久化

    /** 上次状态的落盘时刻（进度每 200ms 变一次，不能每次都写盘）。 */
    private var lastPersistAt = 0L

    /**
     * 启动时恢复上次歌曲状态。
     *
     * 规则：
     * - 歌名非空才恢复；**歌词源的歌名恢复成空串**
     * - 歌手非空才恢复；
     * - 总时长 > 0 才恢复；
     * - 进度 > 0 才恢复；
     * - 包名非空才恢复（来源徽标用）。
     */
    private fun restoreLastSongState() {
        val st = store ?: return
        // 判定「是不是歌词源」复用 LyricMatch（LyricMatch.isLyricTitleSource:82-88）
        val state = st.loadRestored { pkg -> LyricMatch.isLyricTitleSource(pkg) }
        lastRestored = state
        // 排障场景：冷启动后音乐页显示的是上次的歌，这里要能看到恢复了什么
        Logx.i(
            LogTags.MEDIA, "恢复上次歌曲状态",
            "pkg" to state.packageName,
            "title" to state.title,
            "artist" to state.artist,
            "durationMs" to state.durationMs,
            "positionMs" to state.positionMs,
            "empty" to state.isEmpty,
        )
        notifyRestored(state)
        // 冷启动 / 清后台重开音乐 App 后，它要过一阵才发会话；这段空窗里卡片不能是
        // 「暂无播放」—— 把落盘的「上次播放」先顶上去，会话来了自然被替换。
        if (track == null && !state.isEmpty) {
            listeners.forEach { it.onMediaChanged(restoredTrack) }
        }
    }

    /**
     * 没有任何会话时的兜底曲目：把最近一次落盘的「上次播放」重新读一遍。
     *
     * 不能直接用启动时那份 `lastRestored` —— 长驻进程里会话消失时它可能已经是几首歌之前的。
     */
    private fun restoredFallback(): TrackInfo? {
        val st = store ?: return null
        lastRestored = st.loadRestored { pkg -> LyricMatch.isLyricTitleSource(pkg) }
        return restoredTrack
    }

    private fun notifyRestored(state: LastTrackStore.State?) {
        listeners.forEach { (it as? RestoredListener)?.onLastTrackRestored(state) }
    }

    /**
     * 把当前曲目写进「上次歌曲」存储。
     *
     * 歌名取**稳定歌名**（过滤掉「不稳定标题」——存的是 `lastTitle`
     * 见；
     * 歌手取 ARTIST；总时长取 DURATION；进度取播放位置；包名取当前会话的包名。
     *
     * @param force 换歌 / 退出时立刻写；平时按 [PERSIST_THROTTLE_MS] 节流，
     *   避免每 200ms 一次的进度 tick 把磁盘写爆
     *   （5000ms 节流）。
     */
    /**
     * 当某路音源（蓝牙或车机已识别播放器）实际进入 `playing == true` 出声状态时，
     * 自动将 `prefs.musicSource`（`-1` 屏音源记忆槽位）同步到该音源：
     * - 解决用户通过原车「多媒体」切到蓝牙播放、未手动点 `-1` 屏「蓝牙」胶囊就熄火，次日仍回落 `QQ音乐` 的问题；
     * - 仅在 `playing == true` 时触发，后台暂停态会话绝不会误覆盖手动选中的 `CarPlay` 槽位。
     */
    @Volatile
    private var manualSourceLockId: String = ""
    @Volatile
    private var manualSourceLockUntilMs: Long = 0L
    private var lastBtSelectAtMs: Long = 0L

    private fun syncRememberedActiveSource(pkg: String) {
        val p = prefs ?: return
        val sid = MediaSources.idForPackage(pkg)
        if (sid.isEmpty() || sid == MediaSources.GENERIC_ID || sid == MediaSources.USB_ID || sid == "local") {
            return
        }
        // 用户刚手动切换音源的保护窗口内，或该包正处于切源后的压制期内，严禁被旧音源残留的 PCM 尾帧覆盖回退
        val now = android.os.SystemClock.uptimeMillis()
        if (now < manualSourceLockUntilMs && manualSourceLockId.isNotEmpty() && sid != manualSourceLockId) {
            return
        }
        if (MusicSessionTracker.get().isSuppressedBySourceSwitch(pkg)) {
            return
        }
        if (p.musicSource != sid) {
            val prev = p.musicSource
            p.musicSource = sid
            qqCurrentCache = sid
            Logx.i(
                LogTags.MEDIA,
                "实际出声音源变化，自动同步记忆槽位",
                "from" to prev,
                "to" to sid,
                "pkg" to pkg,
            )
        }
    }

    private fun persistTrack(t: TrackInfo, force: Boolean = false) {
        if (t.playing && t.pkg.isNotEmpty()) {
            syncRememberedActiveSource(t.pkg)
        }
        val rawTitle = if (t.title == MusicSessionTracker.NO_PLAYBACK) "" else t.title
        // 蓝牙未同步 AVRCP 元数据时的占位标题（如 `Not Provided`）或空标题绝不落盘，防止冲掉真实上次曲目
        if (rawTitle.isBlank() || MediaText.isPlaceholderTrackTitle(rawTitle)) {
            return
        }
        val st = store ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistAt < PERSIST_THROTTLE_MS) return
        lastPersistAt = now
        val saved = LastTrackStore.State(
            packageName = t.pkg,
            title = MediaText.stableSongTitle(rawTitle),
            artist = t.artist,
            durationMs = t.durationMs,
            positionMs = t.positionMs,
        )
        st.save(saved)
        // 排障场景：冷启动后「上次播放」显示不对时，这里能看到到底落盘了什么
        if (force) {
            Logx.i(
                LogTags.MEDIA, "上次歌曲状态落盘（强制）",
                "pkg" to saved.packageName, "title" to saved.title, "rawTitle" to rawTitle,
                "artist" to saved.artist, "durationMs" to saved.durationMs,
                "positionMs" to saved.positionMs,
            )
        } else {
            Logx.d(
                LogTags.MEDIA, "上次歌曲状态落盘",
                "pkg" to saved.packageName, "title" to saved.title,
                "positionMs" to saved.positionMs,
            )
        }
    }

    /**
     * 是否「换歌了」（判定）
     * - 时长变化 >2s → 换歌；
     * - 「歌词型来源」（本地/蓝牙/USB）：歌手变化 → 换歌；
     * - 其他来源：mediaId 变化 → 换歌；
     * - 标题变化 → 换歌。
     */
    private fun isTrackChanged(prev: TrackInfo?, next: TrackInfo): Boolean {
        if (prev == null) return true
        if (next.title.isNotEmpty() && next.title != prev.title) return true
        val durationChanged = next.durationMs > 0 && prev.durationMs > 0 &&
            kotlin.math.abs(next.durationMs - prev.durationMs) > 2000
        if (durationChanged) return true
        val artistChanged = next.artist.isNotEmpty() && prev.artist.isNotEmpty() &&
            next.artist != prev.artist
        val mediaIdChanged = next.mediaId.isNotEmpty() && prev.mediaId.isNotEmpty() &&
            next.mediaId != prev.mediaId
        return if (LyricMatch.isLyricTitleSource(next.pkg)) artistChanged else mediaIdChanged
    }

    /**
     * 失去会话：清空曲目与歌词，歌词回到「等待播放」。
     *
     */
    private fun clearToIdle() {
        // 已经空过了就别再空一次。
        //
        // 诊断包里「清空媒体状态」出现 164 次、每 2.5s 一次：没有可用会话时
        // 每次 reconcile 都会发一次 null，界面被反复通知「暂无播放」，
        // 和刚恢复的歌名叠在一起就是「播放/暂停状态不断跳动」。
        if (track == null && lyric == null) return
        // 排障场景：界面变成「暂无播放 / 等待播放」时，这里能看到清空时机
        Logx.i(LogTags.MEDIA, "清空媒体状态（回到暂无播放）")
        track = null
        // 广播那份**不能**被会话清空带走——
        //
        // QQ 音乐车机版没有可用会话，它的歌名/歌词只能来自广播；
        // 会话追踪器每 2.5s 扫一次、每 2.5s 发一次 null → 清空每 3 秒触发一次。
        // 全清的话，卡片上的歌名和歌词就每 3 秒跳一次（修过的老毛病）。
        // 规则见 [SessionClearPolicy]。
        val keep = SessionClearPolicy.afterSessionClear(broadcastTrack, lyric != null)
        if (!keep.keepLyric) {
            lyric = null
            lyricIndex = -1
            lyricWipe = 0f
            lyricLiveText = ""
            lastFallbackLiveLine = ""
            lastFallbackState = ""
            playerCurrentLine = ""
            lyricState = LYRIC_IDLE
            lyricNotFound = false
            lyricFetchInFlightKey = null
            lyricSourceDurationMs = 0L
            lastLyricSongKey = ""
            lastFailKey = ""
            // 会话歌词也一起清（会话都没了，那份歌词已经没有归属）
            sessionLyric = null
            sessionLyricSongKey = ""
            lyricFromSession = false
        }
        if (!keep.keepCover) {
            coverBitmap = null
            coverBitmapKey = ""
            coverRequestKey = ""
            coverRequestGen++
            OnlineLyricCatalog.invalidate()
        }
        // 通知时给**有效曲目**（广播那份），不能给 null ——
        // 否则界面会被清成「暂无播放」，歌名每 3 秒闪一次。
        // 会话和广播都没了时退到「上次播放」，同样不让卡片空白。
        listeners.forEach { it.onMediaChanged(keep.track ?: restoredFallback()) }
        listeners.forEach {
            it.onLyricChanged(if (keep.keepLyric) lyric else null, lyricIndex, lyricWipe)
        }
        syncClusterLyricOverlay()
    }

    /**
     * 收到会话事件歌词（网易云 `wt_music_lyric`）。
     *
     * ## 这条通道解决什么
     *
     * 网易云车机版把歌词塞进 `MediaMetadata`（`android.media.metadata.LYRIC`）
     * **或**用会话事件推 —— 走哪条由**车机配置**（`notifyLyricManner`）决定，
     * 用户那台车是几我们不知道 → **两条都得接**。
     *
     * 协议细节见 [NeteaseSessionLyric]。
     *
     * ## 两种载荷分开处理
     *
     * - **整份 LRC**（`wt_music_lyric_obj`）→ 解析成时间轴，直接挂上去；
     * - **当前三行**（`get_lyric_action`）→ **没有时间戳**，只能当
     *   「播放器自报的当前句」（[playerCurrentLine]）——
     *   那是最权威的「现在唱到哪一句」，比联网查来的时间轴更准。
     */
    private fun handleSessionLyric(pkg: String, lrc: String, lines: List<String>, cleared: Boolean) {
        sessionLyricEventCount++
        sessionLyricLines = lines.size
        sessionLyricSource = if (cleared) "cleared" else "netease-session-event"
        // ① 当前句（没有时间戳）：直接当「播放器自报的当前行」
        if (lines.size >= 2) {
            val cur = lines[1].trim()
            if (cur.isNotEmpty() && cur != playerCurrentLine) {
                playerCurrentLine = cur
                Logx.i(
                    LogTags.MEDIA, "会话事件：更新当前歌词行",
                    "pkg" to pkg, "line" to cur,
                )
                recomputeLyric()
            }
        }
        // ② 播放器让我们清空歌词（加载中 / 出错）
        if (cleared) {
            sessionLyric = null
            sessionLyricSongKey = ""
            if (lyricFromSession) {
                lyric = null
                lyricIndex = -1
                lyricWipe = 0f
                lyricLiveText = ""
                lyricState = LYRIC_LOADING
                lyricFromSession = false
                Logx.i(LogTags.MEDIA, "会话事件：歌词被播放器清空", "pkg" to pkg)
                enterLyricLoading()
            }
            return
        }
        // ③ 整份 LRC
        if (lrc.isEmpty()) return
        val timeline = LrcParser.parse(lrc)
        if (timeline.isEmpty) {
            Logx.i(LogTags.MEDIA, "会话事件歌词解析后为空", "pkg" to pkg, "len" to lrc.length)
            return
        }
        val t = track
        if (t == null) {
            // 还没有曲目：先存着，等曲目来了再挂上去
            sessionLyric = timeline
            sessionLyricSongKey = ""
            return
        }
        val key = lyricKey(t)
        sessionLyric = timeline
        sessionLyricSongKey = key
        Logx.i(
            LogTags.MEDIA, "收到会话事件歌词",
            "pkg" to pkg, "key" to key, "lines" to timeline.lines.size,
            "title" to t.title, "artist" to t.artist,
        )
        // 已经是当前这首歌 → 直接挂上去
        if (key == lastLyricSongKey) {
            lyric = timeline
            lyricState = ""
            lyricNotFound = false
            lyricSourceDurationMs = 0L
            lyricFromSession = true
            recomputeLyric()
        }
    }

    /** 切歌：丢弃旧歌词结果，走多级回退重新取词。 */
    fun onTrackReset(t: TrackInfo) {
        val key = lyricKey(t)
        val sameSong = key == lastLyricSongKey
        // 占位标题不联网取词：蓝牙刚连上时 `Not Provided` 会白跑一轮在线竞速，
        // 回来的还是别的歌。等真歌名到了（key 变了）自然会再走一次。
        if (MediaText.isPlaceholderTrackTitle(t.title)) {
            lyric = null
            lyricState = if (t.playing) LYRIC_NONE else ""
            lyricNotFound = false
            lyricFromSession = false
            lyricSourceDurationMs = 0L
            lastLyricSongKey = key
            return
        }
        val curLyric = lyric
        if (sameSong && curLyric != null && !curLyric.isEmpty) {
            Logx.d(LogTags.MEDIA, "歌词已存在，跳过请求", "key" to key, "title" to t.title)
            return
        }
        if (sameSong && lyricFetchInFlightKey == key) {
            Logx.d(LogTags.MEDIA, "歌词请求进行中，跳过", "key" to key, "title" to t.title)
            return
        }

        lyric = null
        lyricIndex = -1
        lyricWipe = 0f
        lyricLiveText = ""
        lyricSourceDurationMs = 0L
        if (!sameSong) {
            lastLyricSongKey = key
            lyricNotFound = false
            // 换歌时**不**在这里清 `playerCurrentLine`：
            // 它是在 [onTrackChanged] 里跟着新曲目一起赋值的，
            // 清掉反而会把**新歌**自报的那一句也抹了（要等下一次推送才补回来）。
            // 换歌作废旧句这件事，由「每次推送都按新曲目重新赋值」天然保证。
        }

        // 1) 广播歌词（QQ 音乐车机版自己推的整份 LRC —— 权威性最高）
        val broadcast = broadcastLyric
        if (key == broadcastSongKey && broadcast != null) {
            lyric = broadcast
            lyricState = ""
            lyricSourceDurationMs = 0L
            Logx.i(
                LogTags.MEDIA, "使用 QQ 广播歌词",
                "key" to key, "lines" to broadcast.lines.size, "title" to t.title,
            )
            recomputeLyric()
            return
        }
        // 1.2) 会话事件歌词（网易云 `wt_music_lyric`）
        //
        // 网易云的歌词有两条通道：metadata 的 `android.media.metadata.LYRIC`
        // 与会话事件 `wt_music_lyric` —— 走哪条由**车机配置**决定，我们都得接。
        // 事件那份排在「播放器自供」前面：它是播放器**刚刚**推过来的那一份。
        val sess = sessionLyric
        if (sess != null && key == sessionLyricSongKey) {
            lyric = sess
            lyricState = ""
            lyricNotFound = false
            lyricSourceDurationMs = 0L
            lyricFromSession = true
            Logx.i(
                LogTags.MEDIA, "使用会话事件歌词",
                "key" to key, "lines" to sess.lines.size, "title" to t.title,
            )
            recomputeLyric()
            return
        }
        // 1.5) 播放器自供歌词
        //
        //  里带的 LRC（metadata 自定义 key / description extras）。
        // 这是**播放器自己那份**，跟播放的是同一首歌，比联网查更准 ——
        // 有就用它，不联网。没有这条通道，属于增强。
        val playerLrc = t.playerLyric
        if (playerLrc.isNotEmpty()) {
            // 诊断：这条歌词是**播放器自供**的（网易云走的就是 metadata 里的
            // `android.media.metadata.LYRIC`；见 [NeteaseSessionLyric]）
            sessionLyricSource = "netease-metadata"
            val playerTimeline = LrcParser.parse(playerLrc)
            sessionLyricLines = playerTimeline.lines.size
            if (!playerTimeline.isEmpty) {
                lyric = playerTimeline
                lyricState = ""
                lyricNotFound = false
                lyricSourceDurationMs = 0L
                lyricFromSession = false
                Logx.i(
                    LogTags.MEDIA, "使用播放器自供歌词",
                    "key" to key, "lines" to playerTimeline.lines.size,
                    "title" to t.title, "artist" to t.artist,
                )
                recomputeLyric()
                return
            }
        }
        // 2) 失败冷却 60s —— 只冷却「同一首歌」
        if (lyricNotFound && key == lastFailKey &&
            System.currentTimeMillis() - lastFailAt < LYRIC_FAIL_COOLDOWN_MS
        ) {
            // 排障场景：歌词一直是「纯音乐」提示时，要能看到是被冷却挡住的
            Logx.i(
                LogTags.MEDIA, "命中歌词失败冷却（按歌）",
                "key" to key, "title" to t.title,
                "remainMs" to (LYRIC_FAIL_COOLDOWN_MS - (System.currentTimeMillis() - lastFailAt)),
            )
            lyricState = LYRIC_NONE
            listeners.forEach { it.onLyricChanged(null, -1, 0f) }
            syncClusterLyricOverlay()
            return
        }
        // 2.5) 播客 / 有声书 / 长音频（≥ 15 分钟或命中期数/播客栏目特征，无播放器内嵌歌词）：
        // 直接进入播客专属展示态（LYRIC_PODCAST），既避免浪费 4G 流量搜词，也告别突兀的「此歌曲为没有填词的纯音乐，请您欣赏」。
        if (PodcastDetector.isPodcastOrSpoken(t)) {
            Logx.i(
                LogTags.MEDIA, "播客/有声长音频跳过在线歌词检索，进入专属展示态",
                "key" to key, "title" to t.title, "artist" to t.artist, "durationMs" to t.durationMs,
            )
            lyricState = LYRIC_PODCAST
            listeners.forEach { it.onLyricChanged(null, -1, 0f) }
            syncClusterLyricOverlay()
            return
        }
        // 3) 在线竞速（QQ / 网易 / 酷狗并行）
        val pkg = t.pkg
        enterLyricLoading()
        lyricFetchInFlightKey = key
        // 排障场景：歌词不对 / 歌词不出来，这里能看到请求用的是哪首歌、哪个来源
        Logx.i(
            LogTags.MEDIA, "歌词请求发起",
            "title" to t.title, "artist" to t.artist, "pkg" to pkg,
            "durationMs" to t.durationMs, "key" to key,
        )
        OnlineLyricCatalog.load(t.title, t.artist, t.durationMs, pkg, t.mediaId) { result ->
            if (key != lastLyricSongKey) {
                // 过期结果丢弃（切歌后旧歌的歌词回来了）
                // 顺手清掉**自己**的在飞标记（新一轮请求用的是别的 key，不受影响）
                if (lyricFetchInFlightKey == key) lyricFetchInFlightKey = null
                Logx.d(LogTags.MEDIA, "丢弃过期歌词结果", "key" to key, "current" to lastLyricSongKey)
                return@load
            }
            if (result != null && !result.timeline.isEmpty) {
                Logx.i(
                    LogTags.MEDIA, "歌词目录命中",
                    "key" to key, "lines" to result.timeline.lines.size, "title" to t.title,
                    "provider" to result.provider, "score" to result.score,
                    "sourceDurationMs" to result.sourceDurationMs,
                )
                applyLyric(result.timeline, result.sourceDurationMs)
                return@load
            }
            Logx.i(
                LogTags.MEDIA, "歌词目录未命中",
                "key" to key, "title" to t.title, "artist" to t.artist,
            )
            // 4) 目录没命中 → 酷狗旧接口兜底
            fetchKugouFallback(t, key)
        }
    }

    /**
     * 复核：挂上去的歌词是不是这首歌**那个长度**的版本。
     *
     * （对应用户反馈「歌词和歌曲播放速度不匹配」）；
     * 把调用点补齐（原来只在「曲目没变」的分支里调，等于没跑过）。
     *
     * 取词那一刻如果车机会话还没给出总时长（本地音乐来源很常见），
     * 就没法判别「专辑原版」和「电台剪辑版」—— 后者的歌词时间轴更短，
     * 挂上去以后歌词会跑得比歌曲快。
     * 等真实时长到齐，这里比一次：
     *
     * - 差 ≤ 15s（[LyricCandidatePicker.DURATION_TOLERANCE_MS]）→ 同一个版本，不管；
     * - 差得太多 → **挂错版本了** → 清掉缓存重取（这次时长已知，
     *   [LyricCandidatePicker] 的时长硬过滤会挑中长度对得上的那条。
     */
    private fun revalidateLyricVersion(next: TrackInfo) {
        val source = lyricSourceDurationMs
        if (lyric == null || source <= 0) return
        if (next.durationMs <= 0) return
        val diff = kotlin.math.abs(next.durationMs - source)
        if (diff <= LyricCandidatePicker.DURATION_TOLERANCE_MS) {
            Logx.d(
                LogTags.MEDIA, "歌词版本复核通过",
                "key" to lastLyricSongKey, "sourceDurationMs" to source,
                "songDurationMs" to next.durationMs, "diffMs" to diff,
            )
            return
        }
        Logx.i(
            LogTags.MEDIA, "歌词版本复核不通过（时长对不上，重取）",
            "key" to lastLyricSongKey, "sourceDurationMs" to source,
            "songDurationMs" to next.durationMs, "diffMs" to diff,
            "title" to next.title,
        )
        OnlineLyricCatalog.evict(next.mediaId, next.title, next.artist)
        lyric = null
        lyricIndex = -1
        lyricWipe = 0f
        lyricLiveText = ""
        lyricSourceDurationMs = 0L
        onTrackReset(next)
    }

    /**
     * 酷狗旧接口兜底
     *
     *
     * 只有在线目录**没**命中（目录失败或都没匹配上）才走这条路；
     * 两条路都失败才记失败并进入 60s 按歌冷却。
     */
    private fun fetchKugouFallback(t: TrackInfo, key: String) {
        // —— 用清洗后的标题/歌手去查
        val query = LyricMatch.clean(t.title, t.artist)
        // 排障场景：目录没命中后是否走了旧接口兜底，这里能看出来
        Logx.i(
            LogTags.MEDIA, "酷狗旧接口兜底触发",
            "key" to key, "title" to query.title, "artist" to query.artist,
        )
        if (query.title.isEmpty()) {
            Logx.w(LogTags.MEDIA, "酷狗兜底放弃：清洗后歌名为空", "key" to key, "rawTitle" to t.title)
            markLyricFailed(key)
            return
        }
        KugouLyricFetcher.fetch(query.title, query.artist) { lines ->
            // 过期结果丢弃
            if (key != lastLyricSongKey) {
                // 同上：只清自己 key 的在飞标记（新一轮请求用的是别的 key，不受影响）
                if (lyricFetchInFlightKey == key) lyricFetchInFlightKey = null
                Logx.d(LogTags.MEDIA, "丢弃过期酷狗兜底结果", "key" to key)
                return@fetch
            }
            if (lines == null || lines.isEmpty() || !LyricMatch.isUsableLyric(lines)) {
                Logx.i(
                    LogTags.MEDIA, "酷狗兜底未命中",
                    "key" to key, "lines" to (lines?.size ?: 0),
                )
                markLyricFailed(key)
                return@fetch
            }
            val timeline = LyricTimeline(lines)
            Logx.i(LogTags.MEDIA, "酷狗兜底命中", "key" to key, "lines" to lines.size)
            // 兜底拿到的歌词也进共享缓存
            OnlineLyricCatalog.put(t.mediaId, query.title, query.artist, timeline)
            applyLyric(timeline, 0L)
        }
    }

    /**
     * 进入「歌词加载中」并挂一个**超时**。
     *
     * ## 为什么必须有超时
     *
     * 之前「加载中」是个**没有出口的状态**：两条路都会走到它，而两条路都可能永远不回来 ——
     * - 播放器发会话事件「歌词被清空」（网易云加载歌词时就会发）后，整份 LRC 迟迟不来；
     * - 在线竞速的回调因为 `key != lastLyricSongKey` 被当作过期结果丢弃（CarPlay 音源
     *   把**歌词行**当歌名推，几秒就换一个 key），于是那一轮请求**没有任何人负责收尾**。
     *
     * 结果就是用户看到的「歌词时有时无」：中央歌词一直卡在「歌词加载中」。
     * 超时后落到「暂无歌词」，界面至少是确定的；真歌词来了照样会盖上去。
     */
    private fun enterLyricLoading() {
        lastFallbackLiveLine = ""
        lastFallbackState = ""
        lyricState = LYRIC_LOADING
        listeners.forEach { it.onLyricChanged(null, -1, 0f) }
        syncClusterLyricOverlay()
        val gen = ++lyricLoadingGeneration
        main.postDelayed({
            if (gen != lyricLoadingGeneration) return@postDelayed
            val curLyric = lyric
            if (curLyric != null && !curLyric.isEmpty) return@postDelayed
            if (lyricState != LYRIC_LOADING) return@postDelayed
            Logx.i(
                LogTags.MEDIA, "歌词加载超时（落到暂无歌词）",
                "key" to lastLyricSongKey, "timeoutMs" to LYRIC_LOADING_TIMEOUT_MS,
            )
            lyricState = LYRIC_NONE
            listeners.forEach { it.onLyricChanged(null, -1, 0f) }
        }, LYRIC_LOADING_TIMEOUT_MS)
    }

    /**
     * 采纳一份歌词。
     *
     * [sourceDurationMs] = 这份歌词的**来源候选自带的时长**（0 = 不知道），
     * 供时长后到时复核版本（见 [revalidateLyricVersion]）。
     */
    private fun applyLyric(timeline: LyricTimeline, sourceDurationMs: Long) {
        lyricFetchInFlightKey = null
        lyric = timeline
        lyricState = ""
        lyricNotFound = false
        lyricSourceDurationMs = sourceDurationMs
        // 联网查来的歌词不是「会话事件歌词」——
        // 播放器让我们清空歌词时，不能把这一份一起清掉。
        lyricFromSession = false
        // 排障场景：歌词行数不对（少一半 / 重复）时，这里能看到拿到多少行
        Logx.i(
            LogTags.MEDIA, "歌词已应用",
            "key" to lastLyricSongKey, "lines" to timeline.lines.size,
            "sourceDurationMs" to sourceDurationMs,
        )
        recomputeLyric()
        // 立刻复核一次版本
        //
        // 取词那一刻歌曲时长可能还是 0（换歌瞬间车机常常先推歌名、后推时长），
        // 这时 [LyricCandidatePicker.durationTier] 判别不出「专辑原版」和
        // 「电台剪辑版」—— 两者歌名歌手都一样，只能靠「同分取更长」猜。
        //
        // 猜错了的后果不是「差一点」，而是**整首歌越走越偏**：
        // 2 分 17 秒的剪辑版配 4 分 37 秒的原曲，歌词进度会差出一大截。
        //
        // 现在歌已经挂上了、时长也到了，正是复核的时机：
        // 差太多就把这份错的丢掉重取（这次时长已知，挑选时会挑长度对得上的那条）。
        //
        // 原来的复核只在「曲目内容没变」的分支里调，
        // 而「时长从 0 变成真值」在 [isTrackChanged] 里算「变了」——
        // 于是这条复核**一次都没跑过**（真机诊断包实测：日志里「复核」0 命中）。
        val t = track
        if (t != null && t.durationMs > 0) revalidateLyricVersion(t)
    }

    /**
     * 两条路都没命中：记失败 + 进入 60s 按歌冷却。
     */
    private fun markLyricFailed(key: String) {
        lyricFetchInFlightKey = null
        lastFailAt = System.currentTimeMillis()
        lastFailKey = key
        lyricNotFound = true
        lyricState = LYRIC_NONE
        // 排障场景：歌词一直不出来时，这里能看到冷却的是哪一首歌
        Logx.i(
            LogTags.MEDIA, "歌词获取失败（进入按歌冷却）",
            "key" to key, "cooldownMs" to LYRIC_FAIL_COOLDOWN_MS,
        )
        listeners.forEach { it.onLyricChanged(null, -1, 0f) }
        syncClusterLyricOverlay()
    }

    @Volatile
    private var clusterLyricEnabledCache: Boolean = true

    private var activeClusterPlan: ClusterLyricProjection.ScrollPlan? = null
    private var activeClusterPlanAnchor: String = ""
    private var activeClusterStep: Int = 0

    private val clusterScrollRunnable = object : Runnable {
        override fun run() {
            if (!started || !clusterLyricEnabledCache) return
            val plan = activeClusterPlan ?: return
            val curTrack = track ?: return
            if (!curTrack.playing) return
            val nextStep = activeClusterStep + 1
            if (nextStep !in plan.windows.indices) return
            activeClusterStep = nextStep
            val overlay = ClusterLyricOverlay(
                active = true,
                sourcePkg = curTrack.pkg,
                primaryLine = plan.windows[nextStep],
                secondaryLine = plan.secondaryLine,
            )
            OfficialMediaBridge.updateClusterLyric(overlay)
            pushDimClusterSync(curTrack, overlay)
            if (nextStep < plan.windows.lastIndex) {
                val delayMs = plan.stepDelaysMs.getOrElse(nextStep) {
                    ClusterLyricProjection.MIN_STEP_INTERVAL_MS
                }
                main.postDelayed(this, delayMs)
            }
        }
    }

    private fun isDimProjectionEnabled(): Boolean =
        clusterLyricEnabledCache || (prefs?.flag("session_bridge_enabled", false) == true)

    private fun pushDimClusterSync(curTrack: TrackInfo?, overlay: ClusterLyricOverlay) {
        val ctx = context ?: return
        OemDimClusterBridge.syncFromController(
            context = ctx,
            track = curTrack,
            overlay = overlay,
            enabled = isDimProjectionEnabled(),
        )
    }

    private fun cancelClusterScrollPlan() {
        main.removeCallbacks(clusterScrollRunnable)
        activeClusterPlan = null
        activeClusterPlanAnchor = ""
        activeClusterStep = 0
    }

    /** 设置页切换「仪表盘实时滚动歌词投射」开关后即时生效（关闭时立即还原仪表歌名与歌手）。 */
    fun setClusterLyricProjectionEnabled(enabled: Boolean) {
        clusterLyricEnabledCache = enabled
        prefs?.clusterLyricProjectionEnabled = enabled
        syncClusterLyricOverlay(forceInactive = !enabled)
    }

    private fun syncClusterLyricOverlay(
        displayOverride: LyricTimeline? = null,
        indexOverride: Int = lyricIndex,
        forceInactive: Boolean = false,
    ) {
        val curTrack = track
        if (!started) {
            cancelClusterScrollPlan()
            OfficialMediaBridge.updateClusterLyric(ClusterLyricOverlay.INACTIVE)
            return
        }
        if (forceInactive || curTrack == null) {
            cancelClusterScrollPlan()
            OfficialMediaBridge.updateClusterLyric(ClusterLyricOverlay.INACTIVE)
            pushDimClusterSync(curTrack, ClusterLyricOverlay.INACTIVE)
            return
        }
        val tl = displayOverride ?: lyric
        val plan = ClusterLyricProjection.buildScrollPlan(
            enabled = clusterLyricEnabledCache,
            track = curTrack,
            timeline = tl,
            lyricIndex = indexOverride,
        )
        if (plan == null) {
            cancelClusterScrollPlan()
            OfficialMediaBridge.updateClusterLyric(ClusterLyricOverlay.INACTIVE)
            pushDimClusterSync(curTrack, ClusterLyricOverlay.INACTIVE)
            return
        }
        val anchor = "${curTrack.pkg}|${curTrack.playing}|${curTrack.title}|${curTrack.artist}|" +
            "$indexOverride|${plan.windows.first()}|${plan.windows.size}|${plan.secondaryLine}"
        if (anchor == activeClusterPlanAnchor) {
            val safeStep = activeClusterStep.coerceIn(0, plan.windows.lastIndex)
            val curOverlay = ClusterLyricOverlay(
                active = true,
                sourcePkg = curTrack.pkg,
                primaryLine = plan.windows[safeStep],
                secondaryLine = plan.secondaryLine,
            )
            pushDimClusterSync(curTrack, curOverlay)
            return
        }
        main.removeCallbacks(clusterScrollRunnable)
        activeClusterPlan = plan
        activeClusterPlanAnchor = anchor
        activeClusterStep = 0
        val step0Overlay = ClusterLyricOverlay(
            active = true,
            sourcePkg = curTrack.pkg,
            primaryLine = plan.windows[0],
            secondaryLine = plan.secondaryLine,
        )
        OfficialMediaBridge.updateClusterLyric(step0Overlay)
        pushDimClusterSync(curTrack, step0Overlay)
        if (plan.windows.size > 1 && plan.stepDelaysMs.isNotEmpty()) {
            main.postDelayed(clusterScrollRunnable, plan.stepDelaysMs[0])
        }
    }

    /** 用户手动微调的歌词时间偏移（毫秒，正值 = 歌词提前；BUG-20261205-01）。 */
    @Volatile
    private var lyricTimeOffsetMs: Long = 0L

    /** 单调前进防跳闪锚点：记住上一拍对齐的时间轴实例与有效播放进度。 */
    private var lastAlignedTimelineRef: LyricTimeline? = null
    private var lastAlignedEffectivePosMs: Long = -1L

    /** 更新歌词时间偏移并立刻刷新当前句（设置页拖动实时生效）。 */
    fun setLyricTimeOffsetMs(offsetMs: Int) {
        val clamped = offsetMs.coerceIn(-3000, 3000).toLong()
        if (lyricTimeOffsetMs == clamped) return
        lyricTimeOffsetMs = clamped
        lastAlignedEffectivePosMs = -1L
        main.post { recomputeLyric() }
    }

    private fun recomputeLyric() {
        val t = track ?: return
        val timeline = lyric
        if (timeline == null || timeline.isEmpty) {
            lastAlignedTimelineRef = null
            lastAlignedEffectivePosMs = -1L
            val liveOnly = playerCurrentLine
            if (liveOnly.isNotEmpty()) {
                if (liveOnly != lastFallbackLiveLine || lyricLiveText != liveOnly) {
                    lastFallbackLiveLine = liveOnly
                    lastFallbackState = ""
                    val single = LyricTimeline(listOf(LyricLine(0L, liveOnly)))
                    lyricLiveText = liveOnly
                    listeners.forEach { it.onLyricChanged(single, 0, 0f) }
                    syncClusterLyricOverlay(displayOverride = single, indexOverride = 0)
                }
                return
            }
            if (lyricState.isNotEmpty()) {
                if (lyricState != lastFallbackState || lastFallbackLiveLine.isNotEmpty()) {
                    lastFallbackLiveLine = ""
                    lastFallbackState = lyricState
                    listeners.forEach { it.onLyricChanged(null, -1, 0f) }
                    syncClusterLyricOverlay()
                }
            }
            return
        }
        lastFallbackLiveLine = ""
        lastFallbackState = ""
        if (tickerRunning && !tickerFastMode && t.playing) {
            tickerFastMode = true
            main.removeCallbacks(ticker)
            main.postDelayed(ticker, LYRIC_TICK_MS)
        }
        val effectivePosMs = (t.positionMs + lyricTimeOffsetMs).coerceAtLeast(0L)
        val sameTimeline = timeline === lastAlignedTimelineRef
        val seekedBackward = !sameTimeline ||
            lastAlignedEffectivePosMs < 0L ||
            effectivePosMs + 800L < lastAlignedEffectivePosMs
        lastAlignedTimelineRef = timeline
        lastAlignedEffectivePosMs = effectivePosMs

        val rawIndex = timeline.indexAt(effectivePosMs)
        val live = playerCurrentLine
        // 归一化对齐蓝牙 AVRCP 实时句并保持连续播放单调不回跳，根治长句歌词标点/空格差异与早到帧引发的跳闪
        val index = timeline.alignLiveIndex(
            rawIndex = rawIndex,
            live = live,
            prevIndex = if (sameTimeline) lyricIndex else -1,
            seekedBackward = seekedBackward,
        )
        val wipe = if (index < 0) 0f else timeline.wipeFraction(effectivePosMs, index, t.durationMs)
        val liveChanged = live != lyricLiveText
        val indexChanged = index != lyricIndex
        val wipeChanged = kotlin.math.abs(wipe - lyricWipe) > 0.01f
        val changed = indexChanged || wipeChanged || (timeline.lines.size <= 1 && liveChanged)
        lyricIndex = index
        lyricWipe = wipe
        lyricLiveText = live
        if (indexChanged || liveChanged) {
            val line = timeline.lines.getOrNull(index)
            val lineMs = line?.timeMs ?: -1L
            val lineText = line?.text.orEmpty()
            Logx.d(
                LogTags.MEDIA, "歌词当前行",
                "index" to index, "total" to timeline.lines.size,
                "positionMs" to t.positionMs, "key" to lastLyricSongKey,
                "lineMs" to lineMs,
                "offsetMs" to (if (lineMs >= 0) t.positionMs - lineMs else -1L),
                "durationMs" to t.durationMs,
                "playing" to t.playing,
                "live" to live,
                "lineText" to lineText,
            )
        }
        if (changed) {
            // 多行完整 LRC 已命中时始终保持原时间轴完整歌词句，绝不拿蓝牙 AVRCP 截断/跑马灯单句去覆盖当前行导致长句闪烁
            val display = if (timeline.lines.size <= 1 && live.isNotEmpty() && index >= 0) {
                timeline.withLineText(index, live)
            } else {
                timeline
            }
            if (indexChanged || liveChanged) {
                syncClusterLyricOverlay(displayOverride = display, indexOverride = index)
            }
            listeners.forEach { it.onLyricChanged(display, index, wipe) }
        }
    }

    // ---------------------------------------------------------------- QQ 广播

    private fun registerQqReceiver(ctx: Context) {
        val filter = IntentFilter().apply {
            addAction(QQ_LYRIC_ACTION)
        }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                // `Context.RECEIVER_EXPORTED` 是 API 33 才公开的常量，
                // 本项目 compileSdk 29（一致）编不到 —— 这里用它的值 2。
                ctx.registerReceiver(qqReceiver, filter, 2)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                ctx.registerReceiver(qqReceiver, filter)
            }
        }
    }

    /**
     * QQ 车机广播（重写）。
     *
     * ## 旧实现错在哪
     *
     * 旧实现只认 `command.method == "update_lyric"` **且**要求「当前绑定的会话是
     * QQ 音乐」。但 QQ 音乐车机版**根本不发可用的 MediaSession** ——
     * 在模拟器上装了真的 `com.tencent.qqmusiccar` 1.9.8.22，
     * `dumpsys media_session` 实测：
     *
     * ```
     * mbr com.tencent.qqmusiccar/mbr
     *   state=PlaybackState {state=0, position=0, ..., actions=631}
     *   metadata: null
     * ```
     *
     * `metadata: null` + `state=0` + 没有 `setCallback` —— 这个会话**等于没有**：
     * 桌面绑不到它、拿不到歌名、也发不动 transport。
     *
     * 于是形成**循环死锁**：
     *
     * ```
     * QQ 音乐不发可用会话 → 桌面绑不到 QQ 音乐 → 广播被「当前不是 QQ 音乐」挡掉
     *                       → 歌词永远不来 → 歌名也拿不到
     * ```
     *
     * 模拟器上实测到的那一行就是这个死锁的现场：
     * `CarDesk/Media: 忽略 QQ 歌词广播（当前会话不是 QQ 音乐） boundPkg=`
     *
     * ## 现在的采纳条件
     *
     * 1. **当前绑定的会话就是 QQ 音乐** —— 原来就有，保持；
     * 2. **当前没有绑定任何会话**，而且**用户在设置里把默认媒体源选成了 QQ 音乐**
     *    —— 真车上的实际情况（`default_music_source_v1=qq`）。
     *
     * 条件 2 不会误伤：一旦有别的播放器在播（比如爱趣听），绑定包就不是空了，
     * 条件 2 不成立 → QQ 的广播不会盖掉正在播的歌。
     *
     * ## 采纳之后做什么
     *
     * - **歌名 / 歌手 / 时长 / 进度 / 播放态**：合成一张 [TrackInfo]（[broadcastTrack]）；
     * - **歌词**：[QqBroadcast.parse] 拿 `data.lyric` → 解析成时间轴；
     * - **原车媒体桥**：把合成的曲目喂给 [OfficialMediaBridge] ——
     *   没有这一条，原车不会把**方向盘方控**交给我们（真车现象：方控还在爱趣听上）。
     */
    private fun handleQqLyricBroadcast(intent: Intent) {
        if (intent.action != QQ_LYRIC_ACTION) return
        val raw = intent.getStringExtra(QQ_LYRIC_EXTRA)?.takeIf { it.isNotEmpty() } ?: return
        qqBroadcastCount++
        // 收到广播 = 「允许对外发送」那扇门确实开了（的判据）。
        qqDoorOpened = true
        // 原始内容留一份（截断）—— 下次诊断包就能看到 QQ 音乐到底发了什么字段。
        lastQqBroadcastRaw = if (raw.length > 600) raw.take(600) + "…" else raw

        // method 计数表：先记，解析失败也要记
        val method = QqBroadcast.methodOf(raw)
        qqBroadcastMethods[method] = (qqBroadcastMethods[method] ?: 0) + 1

        val boundPkg = sessionTrack?.pkg.orEmpty()
        if (!acceptQqBroadcast(boundPkg)) {
            qqBroadcastDropped++
            Logx.i(
                LogTags.MEDIA, "忽略 QQ 广播（当前会话不是 QQ 音乐）",
                "boundPkg" to boundPkg,
                "defaultSrc" to (prefs?.defaultMusicSource ?: ""),
                "currentSrc" to (prefs?.musicSource ?: ""),
                "method" to method,
            )
            return
        }

        val payload = QqBroadcast.parse(raw)
        if (payload == null) {
            qqBroadcastDropped++
            Logx.i(LogTags.MEDIA, "忽略 QQ 广播（内容无法解析）", "boundPkg" to boundPkg)
            return
        }
        qqBroadcastAccepted++
        Logx.d(
            LogTags.MEDIA, "采纳 QQ 广播",
            "method" to method, "module" to payload.module,
            "boundPkg" to boundPkg,
        )

        // ——歌名 / 歌手 / 进度：合成曲目（没有会话时，这是唯一的来源）——
        //
        // `update_fav` **不是播放事件**：它只回报收藏态，绝不能拿它合成/切换曲目 ——
        // 它走 TME 服务器推送、延迟可达分钟级（二三实测 61 秒），
        // 迟到的旧歌 update_fav 会把整个卡片拖回上一首。
        val isFavEvent = payload.method == "update_fav"
        // 若同条广播携带整份歌词，先写入 broadcastLyric，避免新歌触发 onTrackReset 时白跑一轮在线拉词
        val parsedBroadcastLyric = if (payload.hasLyric) {
            LrcParser.parse(payload.lyric).takeIf { !it.isEmpty }
        } else {
            null
        }
        if (parsedBroadcastLyric != null && payload.hasSong) {
            broadcastLyric = parsedBroadcastLyric
            broadcastSongKey = LyricMatch.buildSongKey(
                "",
                LyricMatch.clean(payload.title, payload.artist).title,
            )
        }
        if (payload.hasSong && !isFavEvent) {
            applyQqBroadcastTrack(payload)
        } else if (!isFavEvent && payload.hasState && sessionTrack == null) {
            // QQ 音乐在方向盘暂停/恢复时常发送不含歌名的纯 `update_state` 广播（hasSong=false, hasState=true）；
            // 必须同步更新已有 broadcastTrack 的 playing 与进度锚点，保证屏幕播放/暂停按钮 0 延迟联动。
            val prev = broadcastTrack
            if (prev != null) {
                val currentLivePos = liveBroadcastTrack()?.positionMs ?: prev.positionMs
                val nextPos = if (payload.hasPosition && payload.positionMs > 0L) payload.positionMs else currentLivePos
                if (payload.hasPosition || payload.playing != prev.playing) {
                    anchorBroadcastPosition(nextPos)
                }
                val updated = prev.copy(playing = payload.playing, positionMs = nextPos)
                if (updated != prev) {
                    broadcastTrack = updated
                    listeners.forEach { it.onMediaChanged(track) }
                    recomputeLyric()
                    syncClusterLyricOverlay()
                }
            }
        }

        // 收藏态：QQ 音乐在 `update_song` 这类广播里带 `key_is_fav` ——
        //
        // 出处：`BroadcastSenderCenterForThird.putSongInfo()`
        // （`i4 = (songInfo == null || !MyFavManager.H().R(songInfo)) ? 0 : 1`）
        // → **1 = 已收藏，0 = 未收藏**。
        //
        // `update_state`（只有播放态）里**没有**这个字段 → 那时是「不知道」，
        // 不能当成「未收藏」，否则界面会在每次播放态更新时闪一下（看着像收藏丢了）。
        //
        // 放在 [applyQqBroadcastTrack] **之后**：换歌时那里会先把收藏态复位成「不知道」，
        // 这里再把**这首歌**的收藏态写进去。
        //
        // 二三：收藏回报的**采纳判定**——
        //
        // 迟到的旧歌回报（key_title 对不上当前曲目）不能写到当前心形上；
        // 挂起指令未决时，与目标相反的回报是上一次切换的回声（推送乱序），同样丢弃。
        val fav = MediaActions.favoriteFromRaw(payload.favorite)
        if (fav.known) {
            val now = System.currentTimeMillis()
            // 非 update_fav 的实时播放广播（update_song / update_state / update_album / update_lyric）
            // 往往比 MediaSession 切歌早到 1~5 秒：先按歌名缓存，避免后面 MediaSession 切歌时丢失收藏态。
            if (!isFavEvent && payload.title.isNotBlank()) {
                recordRecentQqFavorite(payload.title, fav, now)
            }
            val echoGrace = pendingFavorite != null ||
                now - lastFavoriteSentAt < FAVORITE_ECHO_GRACE_MS
            when (
                MediaActions.favoriteReportVerdict(
                    payloadTitle = payload.title,
                    currentTitle = currentTitle,
                    incomingFavorited = fav.isFavorited,
                    pendingTarget = lastFavoriteTarget,
                    echoGrace = echoGrace,
                )
            ) {
                MediaActions.FavReportVerdict.DROP_STALE_SONG ->
                    Logx.i(
                        LogTags.MEDIA, "丢弃迟到的收藏回报（歌名已换）",
                        "method" to payload.method,
                        "payloadTitle" to payload.title,
                        "currentTitle" to currentTitle,
                        "fav" to payload.favorite,
                    )
                MediaActions.FavReportVerdict.DROP_ECHO ->
                    Logx.i(
                        LogTags.MEDIA, "丢弃收藏回声（与挂起目标相反）",
                        "method" to payload.method,
                        "fav" to payload.favorite,
                        "target" to lastFavoriteTarget,
                    )
                MediaActions.FavReportVerdict.APPLY -> {
                    // 报文确认到了 → 不再需要乐观兜底（避免它之后又把旧目标写回来）。
                    if (payload.title.isNotBlank()) {
                        recordRecentQqFavorite(payload.title, fav, now)
                    }
                    cancelPendingFavorite()
                    setFavoriteState(fav)
                }
            }
        } else {
            // 没带 key_is_fav → 维持现状。
            // 注意**不要**在这里调 setFavoriteState：它会把挂起的乐观更新
            // 当成「权威回报到了」误杀（QQ 的 update_lyric/update_state 一秒一条，
            // 无脑调用 = 乐观兜底永远轮不到落地）。
        }

        // ——喂给原车媒体桥：方控要靠它才能被原车接管——
        pushBroadcastToBridge(payload)

        if (!payload.hasLyric) {
            Logx.d(
                LogTags.MEDIA, "QQ 广播（本次不含歌词）",
                "boundPkg" to boundPkg, "method" to payload.method,
                "title" to payload.title, "artist" to payload.artist,
            )
            return
        }
        val timeline = parsedBroadcastLyric ?: LrcParser.parse(payload.lyric)
        if (timeline.isEmpty) {
            Logx.i(LogTags.MEDIA, "QQ 歌词广播解析后为空", "boundPkg" to boundPkg)
            return
        }
        broadcastLyric = timeline
        broadcastSongKey = track?.let { lyricKey(it) } ?: ""
        lyric = timeline
        lyricState = ""
        lyricNotFound = false
        Logx.i(
            LogTags.MEDIA, "收到 QQ 歌词广播",
            "boundPkg" to boundPkg, "lines" to timeline.lines.size,
            "title" to payload.title, "artist" to payload.artist,
        )
        recomputeLyric()
    }

    /**
     * 这条 QQ 广播要不要采纳。
     *
     * 判定规则在 [QqBroadcast.shouldAccept]（纯 Kotlin，可单测）；
     * 这里只负责把「设置里的默认媒体源」塞进去。
     */
    private fun acceptQqBroadcast(boundPkg: String): Boolean =
        QqBroadcast.shouldAccept(
            boundPkg,
            prefs?.defaultMusicSource,
            prefs?.musicSource,
        )

    /**
     * 把「允许对外发送」的门打开。
     *
     * ## 为什么这一步是**第一因**
     *
     * `BroadcastSenderCenterForThird` 里每个 `updateXxx()` 的第一句都是
     * `if (this.allowSendOutside)` —— **QQ 音乐默认不往外挂广播**，
     * 而这个开关只有第三方发 `action=100` 才能打开。
     *
     * 我们以前**从来没发过这一条** → QQ 音乐一个字都不往外广播 →
     * 「拿不到歌名、没有歌词」就是这么来的（不是歌词格式认错了，是**根本没收到**）。
     *
     * ## 什么时候发
     *
     * 只在**用户把默认媒体源选成 QQ 音乐**时发（这是用户的显式选择，
     * 不是我们替用户开的）；门开过一次之后就不再发（QQ 那边把开关持久化了）。
     * 没收到广播就按 [QQ_DOOR_RETRY_MS] 重试。
     */
    private fun maybeOpenQqDoor(force: Boolean = false) {
        val ctx = context ?: return
        val now = System.currentTimeMillis()
        // 默认媒体源读得便宜但也别 16ms 一次地读 —— 缓存 5 秒。
        if (force || now - qqSourceCheckedAt > QQ_SOURCE_CACHE_MS) {
            qqSourceCheckedAt = now
            qqSourceCache = runCatching { prefs?.defaultMusicSource }.getOrNull().orEmpty()
            qqCurrentCache = runCatching { prefs?.musicSource }.getOrNull().orEmpty()
        }
        // 「默认媒体源」或「当前媒体源」任一选了 QQ 音乐即可。
        // 真车诊断包：用户只在卡片来源行选了 QQ（design_music_source_v1=qq），
        // 设置页的 default_music_source_v1 压根没写过 → 的门永远关着，
        // 开门广播一次都没发出去 → QQ 音乐不往外挂 update_song → 我们拿不到歌名。
        if (!QqBroadcast.isQqSelected(qqSourceCache, qqCurrentCache)) {
            // 只在**判定结果变化**时记一条。
            // 这个方法每 16ms 被 ticker 调一次，无脑记日志会把车机磁盘刷爆
            // （项目里踩过：2.5s 一次的 WARN 就已经刷爆过）。
            if (qqDoorDecision != false) {
                qqDoorDecision = false
                Logx.i(
                    LogTags.MEDIA, "QQ 开门广播：用户没选 QQ 音乐，不发",
                    "defaultSrc" to qqSourceCache, "currentSrc" to qqCurrentCache,
                )
            }
            return
        }
        if (qqDoorDecision != true) {
            qqDoorDecision = true
            Logx.i(
                LogTags.MEDIA, "QQ 开门广播：已选 QQ 音乐，准备开门",
                "defaultSrc" to qqSourceCache, "currentSrc" to qqCurrentCache,
            )
        }
        if (qqDoorOpened && !force) return
        if (!force && now - qqDoorSentAt < QQ_DOOR_RETRY_MS) return
        // BUG-20261206-01：其他播放器正在播放时，或 QQ 音乐进程本身未运行时，绝不发定向广播冷唤醒 QQ 音乐。
        val otherPlaying = track?.let {
            it.playing && it.pkg.isNotEmpty() && it.pkg != QqBroadcast.PACKAGE
        } == true
        if (otherPlaying || !isQqProcessRunning(ctx, now, force = force)) {
            if (!qqColdSkipLogged) {
                qqColdSkipLogged = true
                Logx.i(
                    LogTags.MEDIA, "QQ 开门广播：跳过（避免冷唤醒或与其他播放器冲突）",
                    "otherPlaying" to otherPlaying,
                    "qqRunning" to qqRunningCache,
                    "defaultSrc" to qqSourceCache,
                    "currentSrc" to qqCurrentCache,
                )
            }
            return
        }
        qqColdSkipLogged = false
        val sent = QqBroadcast.openSendDoor(ctx)
        qqDoorSentAt = now
        qqDoorSentCount++
        Logx.i(
            LogTags.MEDIA, "请求 QQ 音乐打开「允许对外发送」",
            "sent" to sent, "doorOpened" to qqDoorOpened,
            "defaultSrc" to qqSourceCache, "currentSrc" to qqCurrentCache,
        )
    }

    /**
     * 把 QQ 音乐的传输控制命令发出去。
     *
     * 走 QQ 音乐自己的三方协议（`qqmusiccar://?action=20&m0=…`）——
     * 广播通道的 `action=0/2/3` 只会把 QQ 音乐的界面打开，**不会**切歌。
     */
    private fun sendQqControl(action: String): Boolean {
        val ctx = context ?: return false
        val ok = QqBroadcast.sendControl(ctx, action)
        qqControlCount++
        Logx.i(LogTags.MEDIA, "QQ 音乐方控命令", "action" to action, "ok" to ok)
        return ok
    }

    /**
     * 用户换了「默认媒体源」。
     *
     * 换成 QQ 音乐的话，**立刻**把「允许对外发送」的门打开 ——
     * 不开门，QQ 音乐不会往外挂任何广播（歌名、歌词、方控全都没有）。
     */
    fun onDefaultMediaSourceChanged(sourceId: String) {
        qqSourceCache = sourceId
        qqSourceCheckedAt = System.currentTimeMillis()
        if (sourceId == MediaSources.QQ_ID) maybeOpenQqDoor(force = true)
    }

    /**
     * 用户在**卡片来源行**里换了媒体源。
     *
     * 与设置页的「默认媒体源」是**两个不同的键**，但对「我要用 QQ 音乐」
     * 这件事来说是同一个意思 —— 开门广播要跟着它走。
     */
    fun onCurrentMediaSourceChanged(sourceId: String) {
        qqCurrentCache = sourceId
        qqSourceCheckedAt = System.currentTimeMillis()
        if (sourceId == MediaSources.QQ_ID) maybeOpenQqDoor(force = true)
    }

    /**
     * 把广播里的曲目喂给原车媒体桥。
     *
     * 没有这一条，桥拿不到 QQ 音乐的样本 → 不会注册到原车 →
     * **方向盘方控还在原车音源（爱趣听）上**（真车实测的现象）。
     */
    private fun pushBroadcastToBridge(payload: QqBroadcast.Payload) {
        val t = liveBroadcastTrack() ?: return
        OfficialMediaBridge.updateBroadcast(
            source = QqBroadcast.PACKAGE,
            title = t.title,
            artist = t.artist,
            album = t.album,
            positionMs = t.positionMs,
            durationMs = if (t.durationMs > 0) t.durationMs else payload.durationMs,
            playing = t.playing,
        )
    }

    /**
     * 把广播里的歌名 / 歌手合成成曲目。
     *
     * 只有**当前没有会话曲目**时才合成 —— 有会话的话以会话为准。
     */
    private fun applyQqBroadcastTrack(payload: QqBroadcast.Payload) {
        if (sessionTrack != null) return
        val title = payload.title
        val artist = payload.artist
        if (title.isEmpty() && artist.isEmpty()) return
        val prev = broadcastTrack
        val sameSong = prev != null && prev.title == title && prev.artist == artist
        if (sameSong && prev != null) {
            // ——同一首歌：保留未在当前广播里携带的字段（避免 update_lyric/update_song 缺省 state/curr_time 把播放态打成 false 或把进度归零）——
            val nextDuration = if (payload.durationMs > 0L) payload.durationMs else prev.durationMs
            val nextPlaying = if (payload.hasState) payload.playing else prev.playing
            val currentLivePos = liveBroadcastTrack()?.positionMs ?: prev.positionMs
            val acceptPos = payload.hasPosition &&
                (payload.positionMs > 0L || payload.method == "update_state" || currentLivePos <= 2_000L)
            val nextPos = if (acceptPos) payload.positionMs else currentLivePos
            if (acceptPos || (payload.hasState && nextPlaying != prev.playing)) {
                anchorBroadcastPosition(nextPos)
            }
            val updated = prev.copy(
                durationMs = nextDuration,
                positionMs = nextPos,
                playing = nextPlaying,
            )
            if (updated != prev) {
                broadcastTrack = updated
                listeners.forEach { it.onMediaChanged(track) }
                recomputeLyric()
                syncClusterLyricOverlay()
            }
            return
        }
        // 新歌：若广播未携带 state（如 update_song/update_lyric），默认继承上一次播放态或置 true（切歌即在播）
        val initPlaying = if (payload.hasState) payload.playing else (prev?.playing ?: true)
        val initPos = if (payload.hasPosition) payload.positionMs else 0L
        anchorBroadcastPosition(initPos)
        val synthetic = TrackInfo(
            pkg = QqBroadcast.PACKAGE,
            title = title,
            artist = artist,
            album = payload.album,
            durationMs = payload.durationMs,
            positionMs = initPos,
            playing = initPlaying,
            sourceId = MediaSources.QQ_ID,
        )
        broadcastTrack = synthetic
        resetActionStateOnSongChange()
        Logx.i(
            LogTags.MEDIA, "QQ 广播合成曲目",
            "title" to title, "artist" to artist,
            "durationMs" to payload.durationMs, "method" to payload.method,
            "positionMs" to initPos, "playing" to initPlaying,
            "hasState" to payload.hasState, "hasPos" to payload.hasPosition,
        )
        listeners.forEach { it.onMediaChanged(track) }
        onTrackReset(synthetic)
        requestCover(synthetic)
    }

    // ---------------------------------------------------------------- 取值入口

    /** 当前歌名（没有会话时是空串）。 */
    val currentTitle: String get() = track?.title.orEmpty()

    /** 当前歌手（没有会话时是空串）。 */
    val currentArtist: String get() = track?.artist.orEmpty()

    /** 当前封面（没有会话时是 null）。 */
    val currentArtwork: Bitmap? get() = track?.artwork

    /** 当前曲目时长（ms，没有会话时 0）。 */
    val currentDurationMs: Long get() = track?.durationMs ?: 0L

    // ------------------------------------------------- 上次歌曲（启动时恢复）

    /** 恢复出来的上次歌名（歌词源为空串；）。 */
    val restoredTitle: String get() = lastRestored?.title.orEmpty()

    /** 恢复出来的上次歌手。 */
    val restoredArtist: String get() = lastRestored?.artist.orEmpty()

    /** 恢复出来的上次总时长（ms）。 */
    val restoredDurationMs: Long get() = lastRestored?.durationMs ?: 0L

    /** 恢复出来的上次进度（ms）。 */
    val restoredPositionMs: Long get() = lastRestored?.positionMs ?: 0L

    /** 恢复出来的上次来源包名（来源徽标用）。 */
    val restoredSourcePkg: String get() = lastRestored?.packageName.orEmpty()

    /**
     * 恢复出来的曲目（用现有的 [TrackInfo] 结构承载；没有可恢复内容时是 null）。
     *
     * UI 层可以直接拿它渲染「上次的歌名 / 歌手 / 总时长 / 进度」。
     */
    val restoredTrack: TrackInfo? get() {
        val s = lastRestored ?: return null
        if (s.isEmpty) return null
        return TrackInfo(
            pkg = s.packageName,
            title = s.title,
            artist = s.artist,
            durationMs = s.durationMs,
            positionMs = s.positionMs,
            playing = false,
            sourceId = MediaSources.idForPackage(s.packageName),
        )
    }

    /**
     * 相对当前行的歌词文本：`-1` 上一行、`0` 当前行、`1` 下一行。
     * 没有歌词时返回空串。
     */
    fun lyricLineAt(offset: Int): String = lyric?.lineAt(lyricIndex + offset).orEmpty()

    // ---------------------------------------------------------------- controls

    /** 上一次媒体键**真正处理**的物理按下：`(keyCode, downTime)`（见 [MediaKeyPolicy.isSamePhysicalEvent]）。 */
    private var lastMediaKeyCode = 0
    private var lastMediaKeyDownTimeMs = 0L

    fun isManualSourceLockActive(): Boolean =
        android.os.SystemClock.uptimeMillis() < manualSourceLockUntilMs

    fun playPause(source: String = "界面") {
        val ctx = context
        val selectedSrc = prefs?.musicSource.orEmpty()
        if (selectedSrc == MediaSources.BLUETOOTH_ID) {
            val tracker = MusicSessionTracker.get()
            val wantPlay = track?.playing != true
            if (wantPlay && ctx != null) {
                StockBluetoothGuard.ensureReadyForBluetooth(
                    context = ctx,
                    reason = "play-tap($source)",
                    bluetoothAlreadyPlaying = tracker.isBluetoothActivelyPlaying(),
                    wecarflowActivelyPlaying = tracker.isPackageActivelyPlaying(StockBluetoothGuard.WECARFLOW_PKG),
                )
            } else if (!wantPlay) {
                StockBluetoothGuard.noteIntentionalBluetoothPause()
            }
            if (ctx != null && tracker.isBoundBluetoothDisconnected()) {
                ensureBluetoothA2dpSinkConnected(
                    app = ctx,
                    preferredDevice = null,
                    reason = "play-tap($source)",
                    autoPlayAfterConnect = true,
                )
                return
            }
            if (wantPlay && ctx != null && !tracker.hasActiveSessionFor("com.android.bluetooth")) {
                wakeStockBluetoothMusic(ctx)
                return
            }
            tracker.playPause(source)
            return
        }

        // 当前处于车机音乐槽位（默认 QQ 音乐）：确保不会误控残留的蓝牙会话，未启动时直接冷启动并起播目标播放器
        val targetPkg = MediaSources.PRIMARY_PACKAGES[selectedSrc]
            ?: MediaSources.PRIMARY_PACKAGES[prefs?.defaultMusicSource.orEmpty()]
            ?: QqBroadcast.PACKAGE
        val tracker = MusicSessionTracker.get()
        val boundPkg = tracker.boundController()?.packageName.orEmpty()
        if (boundPkg.isNotEmpty() && boundPkg != targetPkg) {
            tracker.switchStandbyToPackage(targetPkg)
        }
        val curBroadcast = broadcastTrack
        if (ctx != null &&
            targetPkg == QqBroadcast.PACKAGE &&
            tracker.boundController()?.packageName != QqBroadcast.PACKAGE &&
            curBroadcast != null &&
            isQqProcessRunning(ctx, System.currentTimeMillis(), force = true)
        ) {
            val wantPlay = !curBroadcast.playing
            sendQqControl(if (wantPlay) "play" else "pause")
            anchorBroadcastPosition(liveBroadcastTrack()?.positionMs ?: curBroadcast.positionMs)
            broadcastTrack = curBroadcast.copy(playing = wantPlay)
            listeners.forEach { it.onMediaChanged(track) }
            recomputeLyric()
            return
        }
        tracker.playPause(source)
    }

    /**
     * 一键切音源到车机本地音乐（默认 QQ 音乐）：
     * 暂停蓝牙/其它活动会话并锁定目标播放器，立即清空非目标会话曲目，**不自动播放**，等待用户点按播放键。
     */
    fun selectCarMusicSourceStandby(sourceId: String, pkg: String) {
        manualSourceLockId = sourceId
        manualSourceLockUntilMs = android.os.SystemClock.uptimeMillis() + 8_000L
        prefs?.musicSource = sourceId
        prefs?.defaultMusicSource = sourceId
        val tracker = MusicSessionTracker.get()
        tracker.pauseOtherSessions(excludePkg = pkg)
        if (sessionTrack != null && sessionTrack?.pkg != pkg) {
            sessionTrack = null
            lyric = null
            lyricIndex = -1
            lyricWipe = 0f
        }
        if (pkg != QqBroadcast.PACKAGE) {
            broadcastTrack = null
        }
        onCurrentMediaSourceChanged(sourceId)
        onDefaultMediaSourceChanged(sourceId)
        tracker.switchStandbyToPackage(pkg)
        listeners.forEach { it.onMediaChanged(track) }
        listeners.forEach { it.onLyricChanged(lyric, lyricIndex, lyricWipe) }
        Logx.i(LogTags.MEDIA, "一键切至车机音源（待机不自动播放）", "sourceId" to sourceId, "pkg" to pkg)
    }

    /**
     * 一键切音源到蓝牙音乐：
     * 1. 暂停车机/第三方会话，释放在线媒体桥焦点并锁定 `com.android.bluetooth`；
     * 2. 若系统已有蓝牙会话，直接恢复播放；
     * 3. 若尚无蓝牙会话，依次通过 Android 10 AVRCP `BluetoothMediaBrowserService`、
     *    E03 原车 `IMediaCenterInternalApiSvc(SOURCE_TYPE_BT=2)` 与原车多媒体宿主兜底唤起蓝牙音乐。
     */
    fun selectBluetoothSource(context: Context? = null): Boolean {
        val btPkg = "com.android.bluetooth"
        val now = android.os.SystemClock.uptimeMillis()
        val debounced = (now - lastBtSelectAtMs < 450L) && qqCurrentCache == MediaSources.BLUETOOTH_ID
        lastBtSelectAtMs = now
        manualSourceLockId = MediaSources.BLUETOOTH_ID
        manualSourceLockUntilMs = now + 8_000L
        prefs?.musicSource = MediaSources.BLUETOOTH_ID
        val tracker = MusicSessionTracker.get()
        tracker.pauseOtherSessions(excludePkg = btPkg)
        broadcastTrack = null
        if (sessionTrack != null && sessionTrack?.pkg != btPkg) {
            sessionTrack = null
        }
        OfficialMediaBridge.clearClaimForRelaySource("一键切至蓝牙音源")
        onCurrentMediaSourceChanged(MediaSources.BLUETOOTH_ID)
        tracker.lockToPackage(btPkg)
        val ctx = (context ?: this.context)?.applicationContext ?: context ?: this.context
        if (!debounced && ctx != null) {
            StockBluetoothGuard.ensureReadyForBluetooth(
                context = ctx,
                reason = "select-bt-source",
                bluetoothAlreadyPlaying = tracker.isBluetoothActivelyPlaying(),
                wecarflowActivelyPlaying = tracker.isPackageActivelyPlaying(StockBluetoothGuard.WECARFLOW_PKG),
            )
        }
        val btDisconnected = tracker.isBoundBluetoothDisconnected()
        if (!debounced && ctx != null && !btDisconnected && !tracker.isBluetoothActivelyPlaying()) {
            prepareBluetoothSinkSilently(ctx, "select-bt-source", force = true)
        }
        val hasSession = !btDisconnected && tracker.resumeSessionIfPresent(btPkg)
        listeners.forEach { it.onMediaChanged(track) }
        if (debounced) {
            Logx.d(LogTags.MEDIA, "一键切至蓝牙音源（450ms 内防抖跳过重复唤起）", "hasBtSession" to hasSession)
            return hasSession
        }
        Logx.i(LogTags.MEDIA, "一键切至蓝牙音源", "hasBtSession" to hasSession, "btDisconnected" to btDisconnected)
        if (!hasSession && ctx != null) {
            ensureBluetoothA2dpSinkConnected(
                app = ctx,
                preferredDevice = null,
                reason = "select-bt-source",
                autoPlayAfterConnect = true,
            )
            wakeStockBluetoothMusic(ctx)
        }
        return hasSession
    }

    /**
     * 无蓝牙活跃会话时静默唤起 E03 蓝牙媒体通道（100% 留在当前桌面，绝不跳出全屏原车「多媒体」打扰驾驶）：
     * 连接 `com.android.bluetooth/.avrcpcontroller.BluetoothMediaBrowserService`，
     * 先 `prepare()` 申请 `A2dpSinkStreamHandler` 音频焦点（`mAudioFocus=1`），再下发 AVRCP `play()`。
     */
    private fun wakeStockBluetoothMusic(ctx: Context) {
        val btPkg = "com.android.bluetooth"
        StockBluetoothGuard.ensureReadyForBluetooth(
            context = ctx,
            reason = "wake-bt-music",
            bluetoothAlreadyPlaying = MusicSessionTracker.get().isBluetoothActivelyPlaying(),
            wecarflowActivelyPlaying = MusicSessionTracker.get().isPackageActivelyPlaying(StockBluetoothGuard.WECARFLOW_PKG),
        )
        main.post {
            runCatching {
                var browserRef: MediaBrowser? = null
                val disconnectGuard = Runnable {
                    runCatching { browserRef?.disconnect() }
                    browserRef = null
                }
                val cb = object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        val b = browserRef ?: return
                        runCatching {
                            val mc = MediaController(ctx, b.sessionToken)
                            mc.transportControls.prepare()
                            mc.transportControls.play()
                            Logx.i(LogTags.MEDIA, "蓝牙音乐静默唤起：AVRCP MediaBrowser 已下发 prepare+play")
                        }.onFailure {
                            Logx.d(LogTags.MEDIA, "蓝牙 MediaBrowser play 失败", "err" to (it.message ?: it.javaClass.simpleName))
                        }
                        main.removeCallbacks(disconnectGuard)
                        main.postDelayed(disconnectGuard, 600L)
                    }

                    override fun onConnectionFailed() {
                        Logx.d(LogTags.MEDIA, "蓝牙 MediaBrowser 连接失败（可能未连接手机或服务名不同）")
                        main.removeCallbacks(disconnectGuard)
                        browserRef = null
                    }
                }
                val browser = MediaBrowser(
                    ctx,
                    ComponentName(btPkg, "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService"),
                    cb,
                    null,
                )
                browserRef = browser
                browser.connect()
                main.postDelayed(disconnectGuard, 2_500L)
            }.onFailure {
                Logx.d(LogTags.MEDIA, "创建蓝牙 MediaBrowser 失败", "err" to (it.message ?: it.javaClass.simpleName))
            }
        }
    }

    /**
     * 切往 CarPlay / EasyPlay 前暂停当前所有车机与蓝牙会话，避免双音源混音。
     */
    fun pauseAllForExternalAudio(reason: String) {
        MusicSessionTracker.get().pauseOtherSessions(excludePkg = null)
        Logx.i(LogTags.MEDIA, "外部音源接管前暂停车机/蓝牙会话", "reason" to reason)
    }

    // ------------------------------------------------- 蓝牙 A2DP Sink 静默预激活（解决隔夜点火手机点播无声）

    private var lastBtPreArmAtMs = 0L
    private var lastA2dpConnectAttemptAtMs = 0L
    @Volatile
    private var pendingAutoPlayOnA2dpConnectedUntilMs = 0L

    /**
     * 当前是否应将蓝牙音频通道保持在「预就绪（Prepared）」状态：
     * - 用户当前选定的媒体源为「蓝牙」（或未显式切换时上次落盘曲目来自蓝牙）；
     * - 且当前没有其他车机音源（如 QQ 音乐 / CarPlay）正在播放，绝不抢占正在出声的其他音源。
     */
    private fun isBluetoothPreferredAndIdle(): Boolean {
        val savedSrc = runCatching { prefs?.musicSource }.getOrNull().orEmpty()
        val btSelected = savedSrc == MediaSources.BLUETOOTH_ID ||
            (savedSrc.isBlank() && restoredSourcePkg == "com.android.bluetooth")
        if (!btSelected) return false
        val cur = track
        if (cur != null && cur.playing && cur.pkg != "com.android.bluetooth") return false
        return true
    }

    private val btSinkReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            runCatching {
                val app = ctx?.applicationContext ?: context ?: return
                val act = intent?.action ?: return
                @Suppress("DEPRECATION")
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                when (act) {
                    ACTION_A2DP_SINK_CONN -> {
                        val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (st == BluetoothProfile.STATE_CONNECTED) {
                            MusicSessionTracker.get().requestRescan(150L)
                            val shouldAutoPlay = android.os.SystemClock.uptimeMillis() < pendingAutoPlayOnA2dpConnectedUntilMs
                            if (shouldAutoPlay) {
                                pendingAutoPlayOnA2dpConnectedUntilMs = 0L
                                main.postDelayed({
                                    if (started && prefs?.musicSource == MediaSources.BLUETOOTH_ID) {
                                        wakeStockBluetoothMusic(app)
                                    }
                                }, 550L)
                            } else if (isBluetoothPreferredAndIdle()) {
                                scheduleBluetoothSinkPreArm(app, "a2dp-connected", longArrayOf(450L, 1_800L))
                            }
                        } else if (st == BluetoothProfile.STATE_DISCONNECTED) {
                            // 设备 1 的蓝牙音频已断开：立即重扫清空旧曲目，并检查车内是否已有设备 2 连着 HFP/ACL 等待接管 A2DP Sink
                            MusicSessionTracker.get().requestRescan(120L)
                            scheduleEnsureBluetoothA2dpSink(
                                app = app,
                                preferredDevice = null,
                                reason = "a2dp-disconnected-handoff",
                                delaysMs = longArrayOf(650L, 2_400L),
                                excludeAddress = device?.address,
                            )
                        }
                    }
                    ACTION_AVRCP_CTRL_CONN -> {
                        val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (st == BluetoothProfile.STATE_CONNECTED) {
                            MusicSessionTracker.get().requestRescan(150L)
                            if (isBluetoothPreferredAndIdle()) {
                                scheduleBluetoothSinkPreArm(app, "avrcp-connected", longArrayOf(450L, 1_800L))
                            }
                        }
                    }
                    ACTION_A2DP_SINK_PLAYING -> {
                        val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (st == A2DP_STATE_PLAYING && isBluetoothPreferredAndIdle()) {
                            prepareBluetoothSinkSilently(app, "a2dp-stream-playing")
                        }
                    }
                    ACTION_HFP_CLIENT_CONN -> {
                        val st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
                        if (st == BluetoothProfile.STATE_CONNECTED) {
                            // 实车核实（设备 1 断开后设备 2 接上）：E03 蓝牙栈常只连上 HFP(16) + PBAP，漏建 A2DP Sink(11)，导致设备 2 播放无声
                            scheduleEnsureBluetoothA2dpSink(
                                app = app,
                                preferredDevice = device,
                                reason = "hfp-connected",
                                delaysMs = longArrayOf(550L, 2_200L),
                            )
                        }
                    }
                    BluetoothDevice.ACTION_ACL_CONNECTED -> {
                        if (device != null) {
                            scheduleEnsureBluetoothA2dpSink(
                                app = app,
                                preferredDevice = device,
                                reason = "acl-connected",
                                delaysMs = longArrayOf(1_400L, 3_400L),
                            )
                        }
                    }
                    else -> Unit
                }
                Unit
            }.onFailure {
                Logx.w(LogTags.MEDIA, "蓝牙接收端广播处理异常", it)
            }
        }
    }

    private fun registerBtSinkReceiver(app: Context) {
        runCatching {
            val filter = IntentFilter().apply {
                addAction(ACTION_A2DP_SINK_CONN)
                addAction(ACTION_AVRCP_CTRL_CONN)
                addAction(ACTION_A2DP_SINK_PLAYING)
                addAction(ACTION_HFP_CLIENT_CONN)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            }
            app.registerReceiver(btSinkReceiver, filter)
        }.onFailure {
            Logx.w(LogTags.MEDIA, "注册蓝牙 A2DP Sink 监听失败", it)
        }
    }

    private fun scheduleEnsureBluetoothA2dpSink(
        app: Context,
        preferredDevice: BluetoothDevice?,
        reason: String,
        delaysMs: LongArray,
        excludeAddress: String? = null,
    ) {
        for (d in delaysMs) {
            main.postDelayed({
                if (started) {
                    ensureBluetoothA2dpSinkConnected(
                        app = app,
                        preferredDevice = preferredDevice,
                        reason = "$reason+${d}ms",
                        excludeAddress = excludeAddress,
                    )
                }
            }, d)
        }
    }

    /**
     * 双蓝牙设备无缝接管守护（实车 `dumpsys bluetooth_manager` 根因修复）：
     * - 当手机 1 断开、手机 2 连上车机时，E03 原车蓝牙栈经常只建立 `HeadsetClient (HFP=16)` 与 `PBAP`，
     *   而 `A2dpSinkService (11)` 与 `AvrcpControllerService (12)` 处于 `Devices Tracked = 0` 空置态；
     * - 此处先检查 `A2DP_SINK` 是否已有活动设备（已有则绝不抢断）；若为空，则优先选取当前已连接 HFP / ACL 的手机 2，
     *   校验用户未在系统蓝牙页手动关闭其媒体音频（`priority != PRIORITY_OFF`），反射调用 `BluetoothA2dpSink.connect(device)` 自动补齐媒体声道，
     *   且所有 `ProfileProxy` 均在当前回调 `finally` 内立即 `closeProfileProxy` 零泄漏释放。
     */
    private fun ensureBluetoothA2dpSinkConnected(
        app: Context,
        preferredDevice: BluetoothDevice?,
        reason: String,
        excludeAddress: String? = null,
        autoPlayAfterConnect: Boolean = false,
    ) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!autoPlayAfterConnect && now - lastA2dpConnectAttemptAtMs < 900L) return
        lastA2dpConnectAttemptAtMs = now
        if (autoPlayAfterConnect) {
            pendingAutoPlayOnA2dpConnectedUntilMs = now + 6_000L
        }
        val adapter = runCatching { BluetoothAdapter.getDefaultAdapter() }.getOrNull() ?: return
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return

        if (preferredDevice != null && preferredDevice.address != excludeAddress) {
            connectA2dpSinkIfEmpty(app, adapter, listOf(preferredDevice), reason)
            return
        }

        // 未指定设备时：先向 HEADSET_CLIENT (16) 查询当前已连上车机蓝牙电话的手机，再兜底扫描已配对且 ACL 在线的手机
        val gotHfpProxy = runCatching {
            adapter.getProfileProxy(
                app,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                        val candidates = ArrayList<BluetoothDevice>(4)
                        try {
                            if (proxy != null) {
                                val hfpConnected = runCatching { proxy.connectedDevices }.getOrNull().orEmpty()
                                for (d in hfpConnected) {
                                    if (d != null && d.address != excludeAddress) {
                                        candidates.add(d)
                                    }
                                }
                            }
                        } finally {
                            if (proxy != null) {
                                runCatching { adapter.closeProfileProxy(profile, proxy) }
                            }
                        }
                        appendAclConnectedBondedDevices(adapter, excludeAddress, candidates)
                        if (candidates.isNotEmpty()) {
                            connectA2dpSinkIfEmpty(app, adapter, candidates, reason)
                        }
                    }

                    override fun onServiceDisconnected(profile: Int) = Unit
                },
                PROFILE_HEADSET_CLIENT,
            )
        }.getOrDefault(false)

        if (!gotHfpProxy) {
            val fallbackCandidates = ArrayList<BluetoothDevice>(4)
            appendAclConnectedBondedDevices(adapter, excludeAddress, fallbackCandidates)
            if (fallbackCandidates.isNotEmpty()) {
                connectA2dpSinkIfEmpty(app, adapter, fallbackCandidates, reason)
            }
        }
    }

    private fun appendAclConnectedBondedDevices(
        adapter: BluetoothAdapter,
        excludeAddress: String?,
        out: MutableList<BluetoothDevice>,
    ) {
        val bonded = runCatching { adapter.bondedDevices }.getOrNull() ?: return
        for (d in bonded) {
            if (d == null || d.address == excludeAddress) continue
            if (out.any { it.address == d.address }) continue
            val aclConnected = runCatching {
                (d.javaClass.getMethod("isConnected").invoke(d) as? Boolean) == true
            }.getOrDefault(false)
            if (aclConnected) {
                out.add(d)
            }
        }
    }

    private fun connectA2dpSinkIfEmpty(
        app: Context,
        adapter: BluetoothAdapter,
        candidates: List<BluetoothDevice>,
        reason: String,
    ) {
        if (candidates.isEmpty()) return
        runCatching {
            adapter.getProfileProxy(
                app,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                        if (proxy == null) return
                        try {
                            val activeDevices = runCatching { proxy.connectedDevices }.getOrNull().orEmpty()
                            if (activeDevices.isNotEmpty()) {
                                Logx.d(
                                    LogTags.MEDIA,
                                    "蓝牙 A2DP Sink 已有连接设备，无需补连",
                                    "reason" to reason,
                                    "connected" to activeDevices.joinToString(",") { it.name ?: it.address ?: "?" },
                                )
                                if (isBluetoothPreferredAndIdle()) {
                                    prepareBluetoothSinkSilently(app, "$reason-already-connected")
                                }
                                return
                            }
                            val connectMethod = runCatching {
                                proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                            }.getOrNull() ?: return
                            val priorityMethod = runCatching {
                                proxy.javaClass.getMethod("getPriority", BluetoothDevice::class.java)
                            }.getOrNull()
                            for (target in candidates) {
                                val st = runCatching { proxy.getConnectionState(target) }.getOrDefault(-1)
                                if (st == BluetoothProfile.STATE_CONNECTING || st == BluetoothProfile.STATE_CONNECTED) {
                                    return
                                }
                                val prio = runCatching {
                                    (priorityMethod?.invoke(proxy, target) as? Number)?.toInt()
                                }.getOrNull()
                                // PRIORITY_OFF == 0 表示用户在系统蓝牙设置里显式关掉了该手机的「媒体音频」，尊重用户开关不强连
                                if (prio != null && prio == 0) {
                                    Logx.i(
                                        LogTags.MEDIA,
                                        "跳过已手动关闭媒体音频权限的蓝牙设备",
                                        "reason" to reason,
                                        "device" to (target.name ?: target.address ?: "?"),
                                    )
                                    continue
                                }
                                val initiated = runCatching {
                                    (connectMethod.invoke(proxy, target) as? Boolean) == true
                                }.getOrDefault(false)
                                Logx.i(
                                    LogTags.MEDIA,
                                    "双蓝牙接管：自动补连新设备 A2DP Sink 媒体通道",
                                    "reason" to reason,
                                    "device" to (target.name ?: "?"),
                                    "addr" to (target.address ?: "?"),
                                    "priority" to (prio ?: -1),
                                    "initiated" to initiated,
                                )
                                if (initiated) break
                            }
                        } finally {
                            runCatching { adapter.closeProfileProxy(profile, proxy) }
                        }
                    }

                    override fun onServiceDisconnected(profile: Int) = Unit
                },
                PROFILE_A2DP_SINK,
            )
        }.onFailure {
            Logx.d(LogTags.MEDIA, "获取 A2DP_SINK ProfileProxy 失败", "reason" to reason, "err" to (it.message ?: ""))
        }
    }

    private fun scheduleBluetoothSinkPreArm(app: Context, reason: String, delaysMs: LongArray) {
        for (d in delaysMs) {
            main.postDelayed({
                if (started && isBluetoothPreferredAndIdle()) {
                    prepareBluetoothSinkSilently(app, "$reason+${d}ms")
                }
            }, d)
        }
    }

    /**
     * 静默连接 E03 `BluetoothMediaBrowserService` 并调用 `transportControls.prepare()`：
     * - 仅触发 `AvrcpControllerStateMachine.onPrepare()` → `A2dpSinkStreamHandler` `REQUEST_FOCUS (8)`，
     *   将蓝牙音轨焦点置为 `1`（增益 `1.0`）并激活 `com.android.bluetooth` 的 `MediaSession`；
     * - **绝不发送 AVRCP PLAY (`key_code=68`)**，上车连蓝牙时保持 100% 静音不自启；
     * - 随后用户在手机播客/音乐软件上点击播放时，车机立即出声，不会被 `A2dpSinkStreamHandler` 反向发 `PAUSE (key_code=70)` 掐断。
     */
    private fun prepareBluetoothSinkSilently(ctx: Context, reason: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastBtPreArmAtMs < 1_000L) return
        lastBtPreArmAtMs = now
        val tracker = MusicSessionTracker.get()
        StockBluetoothGuard.ensureReadyForBluetooth(
            context = ctx,
            reason = "prearm:$reason",
            bluetoothAlreadyPlaying = tracker.isBluetoothActivelyPlaying(),
            wecarflowActivelyPlaying = tracker.isPackageActivelyPlaying(StockBluetoothGuard.WECARFLOW_PKG),
        )
        main.post {
            if (!started || (!force && !isBluetoothPreferredAndIdle())) return@post
            runCatching {
                var browserRef: MediaBrowser? = null
                val disconnectGuard = Runnable {
                    runCatching { browserRef?.disconnect() }
                    browserRef = null
                }
                val cb = object : MediaBrowser.ConnectionCallback() {
                    override fun onConnected() {
                        val b = browserRef ?: return
                        runCatching {
                            if (force || isBluetoothPreferredAndIdle()) {
                                MediaController(ctx, b.sessionToken).transportControls.prepare()
                                Logx.i(LogTags.MEDIA, "蓝牙音频通道静默预激活(onPrepare)", "reason" to reason, "force" to force)
                            }
                        }.onFailure {
                            Logx.d(LogTags.MEDIA, "蓝牙 MediaBrowser prepare 失败", "reason" to reason, "err" to (it.message ?: ""))
                        }
                        main.removeCallbacks(disconnectGuard)
                        main.postDelayed(disconnectGuard, 500L)
                    }

                    override fun onConnectionFailed() {
                        main.removeCallbacks(disconnectGuard)
                        browserRef = null
                    }
                }
                val browser = MediaBrowser(
                    ctx,
                    ComponentName("com.android.bluetooth", "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService"),
                    cb,
                    null,
                )
                browserRef = browser
                browser.connect()
                main.postDelayed(disconnectGuard, 2_200L)
            }
        }
    }

    /**
     * 媒体键（85 / 旋钮）的**切换**入口。
     *
     * ## 必须遵守的红线
     *
     * 用户按媒体键时**绝不能**因为「没有会话」就把播放器拉起来 ——
     * 那是 [playPause] 的 UI 语义（用户点了播放键），不是按键语义。
     * 没有可控制对象时返回 `false`，让按键继续交给系统处理。
     *
     * 返工：只对**有活动会话**的目标生效；没有会话一律返回 false
     * （`MediaKeyRoute` 会把它当成 CONSUME，不转发、不拉起播放器）。
     * 这里也删掉了 QQ 车机版的广播特判 —— 那条通道走 `startActivity(ACTION_VIEW)`，
     * 正是「按一下媒体键就把 QQ 音乐拉到台前」的根因。
     *
     * @param source 这条按键从哪来（Activity / 有序广播），只用于日志
     * @param downTimeMs 本条 `KeyEvent.downTime`：同一次物理按下从多条路到达时相同
     * @return true = 已处理（消费掉这条按键）；false = 放行给系统
     */
    fun toggleFromMediaKey(source: String, downTimeMs: Long = 0L): Boolean {
        if (isSameMediaKeyEvent(MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE, downTimeMs)) {
            Logx.d(
                LogTags.MEDIA, "媒体键：同一次物理按下的另一条路，吞掉",
                "source" to source, "downTime" to downTimeMs,
            )
            return true
        }
        val tracker = MusicSessionTracker.get()
        val pkg = tracker.controllablePackage()
        if (pkg == null) {
            if (tracker.coldStartFromPlayKeyIfAllowed(source)) {
                rememberMediaKey(MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE, downTimeMs)
                return true
            }
            Logx.i(
                LogTags.MEDIA, "媒体键：没有活动会话，吞掉（不拉起播放器）",
                "source" to source,
            )
            return false
        }
        rememberMediaKey(MediaKeyPolicy.KEYCODE_MEDIA_PLAY_PAUSE, downTimeMs)
        Logx.i(LogTags.MEDIA, "媒体键：切换当前会话", "source" to source, "pkg" to pkg)
        // 关键：不能走 playPause() —— 那里有 800ms 连点仲裁，会把 201ms 的
        // 第二次按键当成手抖吞掉；媒体键的连按是两次独立意图。
        tracker.playPauseFromMediaKey(source)
        return true
    }

    /**
     * 媒体键（126 播放 / 127 暂停）的**绝对语义**入口。
     *
     * 与 [toggleFromMediaKey] 同一条红线：没有会话时不下发、不拉起播放器。
     *
     * @param downTimeMs 本条 `KeyEvent.downTime`，用于识别同一次物理按下的多条路
     * @return 是否真的下发了控制命令
     */
    fun setPlayingFromMediaKey(desired: Boolean, downTimeMs: Long = 0L): Boolean {
        val keyCode = if (desired) {
            MediaKeyPolicy.KEYCODE_MEDIA_PLAY
        } else {
            MediaKeyPolicy.KEYCODE_MEDIA_PAUSE
        }
        if (isSameMediaKeyEvent(keyCode, downTimeMs)) {
            Logx.d(
                LogTags.MEDIA, "媒体键（绝对语义）：同一次物理按下的另一条路，吞掉",
                "desired" to desired, "downTime" to downTimeMs,
            )
            return true
        }
        val tracker = MusicSessionTracker.get()
        val pkg = tracker.controllablePackage()
        if (pkg == null) {
            if (desired && tracker.coldStartFromPlayKeyIfAllowed("媒体键PLAY")) {
                rememberMediaKey(keyCode, downTimeMs)
                return true
            }
            Logx.i(
                LogTags.MEDIA, "媒体键（绝对语义）：没有活动会话，吞掉（不拉起播放器）",
                "desired" to desired,
            )
            return false
        }
        rememberMediaKey(keyCode, downTimeMs)
        // 只对已绑定的会话下发；即使状态已经满足也不碰 playWithoutSession 的拉起分支。
        tracker.setPlayingFromMediaKey(desired)
        Logx.i(
            LogTags.MEDIA, "媒体键（绝对语义）：设置播放态",
            "desired" to desired, "pkg" to pkg,
        )
        // **有会话就归我们**：即使已经是目标状态（没发命令），
        // 这条按键也要消费掉，否则系统可能把它转给别的播放器。
        return true
    }

    private fun isSameMediaKeyEvent(keyCode: Int, downTimeMs: Long): Boolean =
        MediaKeyPolicy.isSamePhysicalEvent(
            keyCode = keyCode,
            downTimeMs = downTimeMs,
            lastKeyCode = lastMediaKeyCode,
            lastDownTimeMs = lastMediaKeyDownTimeMs,
        )

    private fun rememberMediaKey(keyCode: Int, downTimeMs: Long) {
        lastMediaKeyCode = keyCode
        lastMediaKeyDownTimeMs = downTimeMs
    }

    /**
     * **幂等**设置播放态：`true` = 播放，`false` = 暂停。
     *
     * 全局 Dock 的播放键、仪表盘、方控（原车 MediaCenter 桥）都调这个，
     * 而不是各自调 [playPause] 的「切换」——「切换」在多点并发 / 连点时会互相抵消。
     *
     * 返回值 = **是否真的下发了控制命令**：已满足（界面在放、再设一次在放）、
     * 播放器不支持该动作、没有会话且不需要动作时返回 `false`。
     * 乐观 UI 由 [MusicSessionTracker] 内部统一处理，这里**不再**重复加一层。
     */
    fun setPlaying(desired: Boolean): Boolean = MusicSessionTracker.get().setPlaying(desired)

    /**
     * 供系统级智能联动（如倒车播客自动暂停 / 回 `D` 档自动续播）幂等控制播放态：
     * - 蓝牙音源：暂停前登记主动暂停意图防止误触发 850ms 抢断自愈，恢复前确保蓝牙焦点就绪；
     * - 标准会话音源：走 [setPlaying] 绝对语义控制；
     * - QQ 车机无会话纯广播曲目：兜底走 [sendQqControl] 下发 `play / pause`。
     */
    fun setPlayingFromAutomation(desired: Boolean, reason: String): Boolean {
        val ctx = context
        val cur = track
        if (cur?.pkg == "com.android.bluetooth") {
            if (!desired) {
                StockBluetoothGuard.noteIntentionalBluetoothPause()
            } else if (ctx != null) {
                val tracker = MusicSessionTracker.get()
                StockBluetoothGuard.ensureReadyForBluetooth(
                    context = ctx,
                    reason = reason,
                    bluetoothAlreadyPlaying = tracker.isBluetoothActivelyPlaying(),
                    wecarflowActivelyPlaying = tracker.isPackageActivelyPlaying(StockBluetoothGuard.WECARFLOW_PKG),
                )
            }
        }
        val tracker = MusicSessionTracker.get()
        if (tracker.boundController() != null) {
            return tracker.setPlaying(desired)
        }
        val curBt = broadcastTrack
        if (ctx != null && curBt != null && isQqProcessRunning(ctx, System.currentTimeMillis(), force = true)) {
            if (curBt.playing == desired) return false
            val sent = sendQqControl(if (desired) "play" else "pause")
            if (sent) {
                anchorBroadcastPosition(liveBroadcastTrack()?.positionMs ?: curBt.positionMs)
                broadcastTrack = curBt.copy(playing = desired)
                listeners.forEach { it.onMediaChanged(track) }
                recomputeLyric()
                syncClusterLyricOverlay()
            }
            return sent
        }
        return tracker.setPlaying(desired)
    }

    fun next() = MusicSessionTracker.get().next()
    fun previous() = MusicSessionTracker.get().previous()
    fun seekTo(positionMs: Long) = MusicSessionTracker.get().seekTo(positionMs)

    /**
     * 设置页「桥接开关」切换后立刻应用。
     *
     * 桥的启停在 [MusicSessionTracker] 里按 `session_bridge_enabled` 判，
     * 只有桌面启动时读一次；这里让用户不用重启桌面就能生效。
     */
    fun syncBridgePreference() = MusicSessionTracker.get().syncBridgePreference()

    /**
     * 切来源：锁定包 → 启动该 App → **立即**释放锁。
     *
     * 9 个来源的包名解析与「未安装/未连接」提示统一走 [MediaSources]，
     * 这里只负责执行动作并把结果回给调用方（用于 Toast）。
     */
    fun selectSource(context: Context, sourceId: String): MediaSources.Pick {
        val source = MediaSources.byId(sourceId)
        if (source == null) {
            // 排障场景：来源 id 不认识（多半是菜单与映射表不一致）
            Logx.w(LogTags.MEDIA, "来源切换失败：未知来源 id", "sourceId" to sourceId)
            return MediaSources.Pick.Generic
        }
        // 用户点了哪个来源（关键交互，落盘后可复现用户操作路径）
        Logx.event(
            LogTags.MEDIA, "用户选择音乐来源",
            "sourceId" to source.id, "label" to source.label,
        )
        val isInstalled: (String) -> Boolean = { pkg ->
            runCatching {
                context.packageManager.getLaunchIntentForPackage(pkg) != null
            }.getOrDefault(false)
        }
        return when (val pick = MediaSources.pick(source, isInstalled)) {
            is MediaSources.Pick.Generic -> {
                // 通用音乐：不锁定包，跟随系统当前会话
                Logx.i(LogTags.MEDIA, "来源切换：通用音乐（跟随当前会话）", "sourceId" to source.id)
                MusicSessionTracker.get().clearPackageLock()
                pick
            }
            is MediaSources.Pick.Missing -> {
                // 排障场景：用户点了某个来源但车机上没装 / 没连上
                Logx.w(
                    LogTags.MEDIA, "来源切换失败",
                    "sourceId" to source.id, "label" to source.label,
                    "reason" to pick.message,
                )
                MusicSessionTracker.get().clearPackageLock()
                pick
            }
            is MediaSources.Pick.Launch -> {
                MusicSessionTracker.get().lockToPackage(pick.pkg)
                runCatching {
                    context.packageManager.getLaunchIntentForPackage(pick.pkg)?.let { context.startActivity(it) }
                }.onFailure {
                    Logx.w(LogTags.MEDIA, "来源 App 启动失败", it, "pkg" to pick.pkg, "label" to source.label)
                }
                Logx.i(
                    LogTags.MEDIA, "来源切换成功",
                    "sourceId" to source.id, "label" to source.label, "pkg" to pick.pkg,
                )
                // —— 启动后立刻释放包锁（不再等 2.5s）
                MusicSessionTracker.get().clearPackageLock()
                pick
            }
        }
    }

    companion object {
        private val instance = MusicController()
        fun get(): MusicController = instance

        // 会话短暂消失（音乐 App 暂停/缓冲时会把会话销毁几秒）不再 600ms 就清屏，
        // 否则界面会在「暂无播放」和歌名之间来回跳；3s 覆盖 2.5s 周扫的空窗。
        const val NULL_SESSION_CLEAR_MS = 3_000L

        /** 连续收到这么多次「没有会话」就直接清空（约 5s）。 */
        const val NULL_CLEAR_AFTER_NOTIFIES = 2

        const val LYRIC_IDLE = "等待播放"

        const val LYRIC_LOADING = "歌词加载中"

        const val LYRIC_NONE = "此歌曲为没有填词的纯音乐，请您欣赏"

        const val LYRIC_PODCAST = "播客与长音频模式"

        /** 「歌词加载中」最长挂多久；超时落到 [LYRIC_NONE]，不能永久卡住。 */
        const val LYRIC_LOADING_TIMEOUT_MS = 8_000L

        /** 歌词失败冷却 20s。 */
        const val LYRIC_FAIL_COOLDOWN_MS = 20_000L

        /** 歌词擦除刷新周期（有时间轴且播放中）。 */
        const val LYRIC_TICK_MS = 16L

        /** 空闲/暂停/无时间轴歌词时的低频巡检周期（避免主线程 62.5Hz 空转）。 */
        const val LYRIC_IDLE_TICK_MS = 500L

        /** 进度往 UI 推送的最小间隔（UI 自身 1s 刷新）。 */
        const val POSITION_PUSH_MS = 1_000L

        /**
         * 收藏的**乐观更新延迟**。
         *
         * 下发收藏指令后，等这么久还没等到播放器的权威回报，才落乐观值。
         *
         * - QQ 音乐：回报是 `update_fav` 广播，**实测 50ms 内**就到；
         * - 网易云：回报是重发的 metadata（`setRating` 之后），也就百来毫秒；
         * - 这个间隔只是**兜底**（万一某个播放器不回报），不是等待时间。
         */
        const val OPTIMISTIC_FAVORITE_MS = 600L

        /**
         * 收藏「回声宽限窗」（二三）。
         *
         * QQ 的收藏回报走服务器推送、会迟到且乱序（实测 61 秒、同一条发两遍）——
         * 刚下发收藏指令之后这个窗口内，与目标相反的回报按**上一次切换的回声**
         * 丢弃（[MediaActions.favoriteReportVerdict]）。窗口过后照常采纳
         * （比如用户直接在 QQ 音乐自己的界面上点了收藏）。
         */
        const val FAVORITE_ECHO_GRACE_MS = 5_000L

        /**
         * 「上次歌曲」落盘的最小间隔。
         *
         * `now - lastSnapshotSavedElapsed >= 5000`
         * 才写，非强制（换歌/退出）一律 5s 一次。
         *
         * 之前我们复用了 [POSITION_PUSH_MS]（1s），写盘频率是 5 倍
         * 且 SharedPreferences 一次 会重写整个 prefs XML，
         * 5 个键逐个写 = 每秒 5 次 XML 重写，车机上就是掉帧 + 磨 flash。
         */
        const val PERSIST_THROTTLE_MS = 5_000L

        const val QQ_LYRIC_ACTION = "com.tencent.qqmusiccar.action.PLAY_COMMAND_SEND_FOR_THIRD"

        const val QQ_LYRIC_EXTRA = "com.tencent.qqmusiccar.EXTRA_COMMAND_DATA"

        /**
         * 「允许对外发送」的重试间隔。
         *
         * QQ 音乐没在运行 / 没装 / 版本不同协议时，开门广播会**没人接**，
         * 于是歌名、歌词、方控全都拿不到 —— 这条重试就是给这种情况兜底。
         */
        const val QQ_DOOR_RETRY_MS = 30_000L

        /** 「默认媒体源」的缓存时长（；ticker 是 16ms 一次，别每次都读 prefs）。 */
        const val QQ_SOURCE_CACHE_MS = 5_000L

        /** 预到达的 QQ 广播收藏态缓存有效期（覆盖广播比 MediaSession 早到 1~6 秒的窗口）。 */
        const val QQ_FAV_CACHE_TTL_MS = 30_000L

        /** 同一首歌收藏态未知时，静默向 QQ 要状态快照的最小间隔。 */
        const val QQ_FAV_QUERY_COOLDOWN_MS = 10_000L

        /** 语音收藏在状态未知时，等 QQ 回报状态快照的最长时间。 */
        const val VOICE_FAV_SNAPSHOT_WAIT_MS = 700L

        private const val ACTION_A2DP_SINK_CONN = "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private const val ACTION_AVRCP_CTRL_CONN = "android.bluetooth.avrcp-controller.profile.action.CONNECTION_STATE_CHANGED"
        private const val ACTION_A2DP_SINK_PLAYING = "android.bluetooth.a2dp-sink.profile.action.PLAYING_STATE_CHANGED"
        private const val ACTION_HFP_CLIENT_CONN = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"
        private const val A2DP_STATE_PLAYING = 10
        private const val PROFILE_A2DP_SINK = 11
        private const val PROFILE_HEADSET_CLIENT = 16

        fun songKey(title: String, artist: String): String =
            LyricMatch.buildSongKey(null, LyricMatch.clean(title, artist).title)

        /** 有 mediaId 用 mediaId，否则用清洗后的标题。 */
        fun lyricKey(track: TrackInfo): String =
            LyricMatch.buildSongKey(track.mediaId, LyricMatch.clean(track.title, track.artist).title)
    }
}
