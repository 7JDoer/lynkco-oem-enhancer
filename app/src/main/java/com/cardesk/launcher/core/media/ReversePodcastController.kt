package com.cardesk.launcher.core.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleInfo

/**
 * 挂 `R` 档倒车「播客自动暂停 + 回 `D` 档稳定 1.5s 自动续播」纯状态机（无 Android 依赖，100% JVM 可单测）。
 *
 * ## 核心安全与体验边界
 * 1. **仅限正在播放的播客/有声内容**：`PodcastDetector.isPodcastOrSpoken(track) == true && track.playing == true` 时才触发；
 *    听音乐歌曲、或进 `R` 档前用户本就手动暂停的播客，绝不触发任何自动暂停或自动续播；
 * 2. **多把揉库防抖（`1.5s` 稳定前进挡）**：侧方/倒库常见 `R -> N -> D(0.6s) -> R` 往复切挡，
 *    只有切入前进挡（`D / M / S`）并连续稳定保持满 `1,500ms` 后才自动恢复播放；中途再次退回 `R / N / P` 立即取消待续播计时但保留挂起记忆；
 * 3. **绝对尊重用户手动意图**：倒车暂停期间若用户主动点击了播放、切换了音源/其他节目、或挂 `P` 档熄火下电，立即清除挂起标记，绝不反向抢控。
 */
class ReversePodcastStateMachine(
    val resumeStableDelayMs: Long = DEFAULT_RESUME_STABLE_D_MS,
    val pauseEchoGraceMs: Long = DEFAULT_PAUSE_ECHO_GRACE_MS,
) {

    enum class Action {
        NONE,
        PAUSE_PODCAST,
        SCHEDULE_RESUME_IN_D,
        CANCEL_PENDING_RESUME,
        RESUME_PODCAST_NOW,
        CLEAR_STATE,
    }

    var pausedByReverse: Boolean = false
        private set

    var pausedPkg: String = ""
        private set

    var pausedTitle: String = ""
        private set

    var dGearEnteredAtMs: Long = -1L
        private set

    var lastGearNormalized: String = ""
        private set

    private var ignorePauseEchoUntilMs: Long = 0L

    fun reset() {
        pausedByReverse = false
        pausedPkg = ""
        pausedTitle = ""
        dGearEnteredAtMs = -1L
        lastGearNormalized = ""
        ignorePauseEchoUntilMs = 0L
    }

    fun onVehicleState(
        enabled: Boolean,
        gearRaw: String?,
        ignitionOff: Boolean,
        track: TrackInfo?,
        nowMs: Long,
    ): Action {
        val gear = normalizeGear(gearRaw)
        val prevGear = lastGearNormalized
        lastGearNormalized = gear

        if (!enabled || ignitionOff) {
            return if (pausedByReverse || dGearEnteredAtMs >= 0L) {
                clearPendingPause()
                Action.CLEAR_STATE
            } else {
                Action.NONE
            }
        }

        if (isReverseGear(gear)) {
            if (pausedByReverse) {
                if (dGearEnteredAtMs >= 0L) {
                    dGearEnteredAtMs = -1L
                    return Action.CANCEL_PENDING_RESUME
                }
                return Action.NONE
            }
            // 仅在进入 R 档（或首次采样即处于 R 档）且当前正在播放播客时触发一次自动暂停
            val enteringReverse = !isReverseGear(prevGear)
            if (enteringReverse &&
                track != null &&
                track.playing &&
                PodcastDetector.isPodcastOrSpoken(track)
            ) {
                pausedByReverse = true
                pausedPkg = track.pkg
                pausedTitle = track.title
                dGearEnteredAtMs = -1L
                ignorePauseEchoUntilMs = nowMs + pauseEchoGraceMs
                return Action.PAUSE_PODCAST
            }
            return Action.NONE
        }

        if (!pausedByReverse) {
            return Action.NONE
        }

        // 若倒车后用户在手机/屏幕/方控上已手动恢复播放，或切到了其它音源/新节目，尊重用户操作并撤除自动续播
        if (didUserOverrideWhilePaused(track, nowMs)) {
            clearPendingPause()
            return Action.CLEAR_STATE
        }

        if (isForwardDriveGear(gear)) {
            if (dGearEnteredAtMs < 0L) {
                dGearEnteredAtMs = nowMs
                return Action.SCHEDULE_RESUME_IN_D
            }
            if (nowMs - dGearEnteredAtMs >= resumeStableDelayMs) {
                clearPendingPause()
                return if (track?.playing == true) Action.CLEAR_STATE else Action.RESUME_PODCAST_NOW
            }
            return Action.NONE
        }

        // 处于 N / P 等非前进挡：若此前正在 D 档倒计时，立即取消倒计时，但保留 pausedByReverse 等待最终挂入 D 档（或熄火清除）
        if (dGearEnteredAtMs >= 0L) {
            dGearEnteredAtMs = -1L
            return Action.CANCEL_PENDING_RESUME
        }
        return Action.NONE
    }

    fun onMediaUpdated(track: TrackInfo?, nowMs: Long): Action {
        if (!pausedByReverse) return Action.NONE
        if (didUserOverrideWhilePaused(track, nowMs)) {
            clearPendingPause()
            return Action.CLEAR_STATE
        }
        return Action.NONE
    }

    fun onResumeTimerFired(
        enabled: Boolean,
        currentGearRaw: String?,
        ignitionOff: Boolean,
        track: TrackInfo?,
        nowMs: Long,
    ): Boolean {
        if (!enabled || ignitionOff || !pausedByReverse) {
            clearPendingPause()
            return false
        }
        if (didUserOverrideWhilePaused(track, nowMs)) {
            clearPendingPause()
            return false
        }
        val gear = normalizeGear(currentGearRaw)
        if (!isForwardDriveGear(gear) || dGearEnteredAtMs < 0L) {
            dGearEnteredAtMs = -1L
            return false
        }
        if (nowMs - dGearEnteredAtMs < resumeStableDelayMs) {
            return false
        }
        clearPendingPause()
        return track?.playing != true
    }

    private fun didUserOverrideWhilePaused(track: TrackInfo?, nowMs: Long): Boolean {
        val t = track ?: return false
        if (nowMs > ignorePauseEchoUntilMs && t.playing) {
            return true
        }
        if (pausedPkg.isNotBlank() && t.pkg.isNotBlank() && t.pkg != pausedPkg) {
            return true
        }
        if (pausedTitle.isNotBlank() &&
            t.title.isNotBlank() &&
            !MediaText.isPlaceholderTrackTitle(t.title) &&
            t.title != "暂无播放" &&
            t.title != pausedTitle
        ) {
            return true
        }
        return false
    }

    private fun clearPendingPause() {
        pausedByReverse = false
        pausedPkg = ""
        pausedTitle = ""
        dGearEnteredAtMs = -1L
        ignorePauseEchoUntilMs = 0L
    }

    companion object {
        const val DEFAULT_RESUME_STABLE_D_MS = 1_500L
        const val DEFAULT_PAUSE_ECHO_GRACE_MS = 1_200L

        fun normalizeGear(gear: String?): String = gear?.trim()?.uppercase().orEmpty()

        fun isReverseGear(gear: String?): Boolean {
            val g = normalizeGear(gear)
            return g == "R" || g == "REVERSE"
        }

        fun isForwardDriveGear(gear: String?): Boolean {
            val g = normalizeGear(gear)
            if (g == "D" || g == "M" || g == "S") return true
            return (g.length == 2 && (g[0] == 'D' || g[0] == 'M' || g[0] == 'S') && g[1].isDigit())
        }
    }
}

/**
 * 倒车播客自动暂停与回 `D` 档续播运行期总控：
 * - 在主线程消费 `VehicleSignalSampler` 实时挡位快照（桌面退后台、CarPlay 或 360 环影全屏覆盖期间照常生效）；
 * - 监听 `MusicController` 播放态变化，确保用户手动操作优先。
 */
object ReversePodcastController {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val machine = ReversePodcastStateMachine()
    private var appCtx: Context? = null
    private var latestGear: String = "P"
    private var latestIgnitionState: Int? = null
    private var mediaListenerRegistered = false

    private val mediaListener = object : MusicController.Listener {
        override fun onMediaChanged(track: TrackInfo?) {
            val act = machine.onMediaUpdated(track, SystemClock.elapsedRealtime())
            if (act == ReversePodcastStateMachine.Action.CLEAR_STATE) {
                mainHandler.removeCallbacks(resumeRunnable)
                Logx.i(LogTags.MEDIA, "倒车播客自动续播已取消（检测到用户手动操作或曲目切换）")
            }
        }

        override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) = Unit
    }

    private val resumeRunnable = Runnable {
        val ctx = appCtx ?: return@Runnable
        val enabled = runCatching { Prefs(ctx).reversePodcastAutoPauseEnabled }.getOrDefault(true)
        val ignitionOff = OemWindowController.isIgnitionOffPowerLocked(latestIgnitionState)
        val curTrack = MusicController.get().track
        val shouldResume = machine.onResumeTimerFired(
            enabled = enabled,
            currentGearRaw = latestGear,
            ignitionOff = ignitionOff,
            track = curTrack,
            nowMs = SystemClock.elapsedRealtime(),
        )
        if (shouldResume) {
            val ok = MusicController.get().setPlayingFromAutomation(true, "reverse-to-D-podcast-resume")
            Logx.i(
                LogTags.MEDIA,
                "回 D 档稳定 1.5s，已自动续播倒车前暂停的播客",
                "gear" to latestGear,
                "title" to (curTrack?.title ?: ""),
                "ok" to ok,
            )
        }
    }

    private fun ensureMediaListener(context: Context) {
        appCtx = context.applicationContext ?: context
        if (mediaListenerRegistered) return
        mediaListenerRegistered = true
        runCatching { MusicController.get().addListener(mediaListener) }
    }

    fun onSettingChanged(context: Context, enabled: Boolean) {
        ensureMediaListener(context)
        if (!enabled) {
            mainHandler.removeCallbacks(resumeRunnable)
            machine.reset()
        }
    }

    fun resetAndCancel() {
        mainHandler.removeCallbacks(resumeRunnable)
        machine.reset()
    }

    fun onVehicleSnapshot(context: Context, info: VehicleInfo) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { onVehicleSnapshot(context, info) }
            return
        }
        ensureMediaListener(context)
        latestGear = info.gear
        latestIgnitionState = info.ignitionState
        val enabled = runCatching { Prefs(context).reversePodcastAutoPauseEnabled }.getOrDefault(true)
        val ignitionOff = OemWindowController.isIgnitionOffPowerLocked(info.ignitionState)
        val curTrack = MusicController.get().track
        val action = machine.onVehicleState(
            enabled = enabled,
            gearRaw = info.gear,
            ignitionOff = ignitionOff,
            track = curTrack,
            nowMs = SystemClock.elapsedRealtime(),
        )
        when (action) {
            ReversePodcastStateMachine.Action.NONE -> Unit
            ReversePodcastStateMachine.Action.PAUSE_PODCAST -> {
                mainHandler.removeCallbacks(resumeRunnable)
                val ok = MusicController.get().setPlayingFromAutomation(false, "reverse-gear-podcast-pause")
                Logx.i(
                    LogTags.MEDIA,
                    "挂 R 档倒车，已自动暂停播客播放",
                    "title" to (curTrack?.title ?: ""),
                    "pkg" to (curTrack?.pkg ?: ""),
                    "ok" to ok,
                )
            }
            ReversePodcastStateMachine.Action.SCHEDULE_RESUME_IN_D -> {
                mainHandler.removeCallbacks(resumeRunnable)
                mainHandler.postDelayed(resumeRunnable, machine.resumeStableDelayMs)
                Logx.i(
                    LogTags.MEDIA,
                    "已切入前进挡，等待 1.5s 稳定后自动续播播客",
                    "gear" to info.gear,
                )
            }
            ReversePodcastStateMachine.Action.CANCEL_PENDING_RESUME -> {
                mainHandler.removeCallbacks(resumeRunnable)
                Logx.d(LogTags.MEDIA, "离开前进挡，取消待续播计时（保留倒车挂起态）", "gear" to info.gear)
            }
            ReversePodcastStateMachine.Action.RESUME_PODCAST_NOW -> {
                mainHandler.removeCallbacks(resumeRunnable)
                val ok = MusicController.get().setPlayingFromAutomation(true, "reverse-to-D-podcast-resume")
                Logx.i(LogTags.MEDIA, "回 D 档已稳定，自动续播播客", "gear" to info.gear, "ok" to ok)
            }
            ReversePodcastStateMachine.Action.CLEAR_STATE -> {
                mainHandler.removeCallbacks(resumeRunnable)
            }
        }
    }
}
