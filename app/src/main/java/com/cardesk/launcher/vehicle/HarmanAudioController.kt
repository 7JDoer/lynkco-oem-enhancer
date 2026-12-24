package com.cardesk.launcher.vehicle

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.PodcastDetector
import com.cardesk.launcher.core.media.TrackInfo
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 领克 03（E03 `512`）哈曼 Infinity 原厂声学控制器与「蓝牙播客人声 ↔ 车机音乐环绕」智能联动引擎。
 *
 * 字节码逆向核验（`ecarx.adaptapi.jar` + `ecarx.car.audio.jar`）：
 * - `com.ecarx.xui.adaptapi.audio.audiofx.Audio.create(ctx)` -> `AudioImp`（内部持有 `mEcarxAudioManager`）：
 *   1. `getHarmanEqualizer()` (`IHarmanEqualizer`)：
 *      - `isHarmanClariFiOnOff()` / `setHarmanClariFiOnOff(boolean)` -> `EcarxAudioManager.isClariFiEnabled / setClariFi`
 *      - `isSurroundSoundOnOff()` / `setSurroundSoundOnOff(boolean)` -> `EcarxAudioManager.isLogicalSevenEnabled / setLogicalSeven`
 *   2. `getEqualizer()` (`IEqualizer`)：
 *      - `getCurrentPreset()` / `usePreset(short)` -> `EcarxAudioManager.getEqualizerMode / setEqualizerMode`
 *      - 预设值：`0=标准原声(FLAT)`、`1=流行(POPS)`、`2=摇滚(ROCK)`、`3=爵士(JAZZ)`、`4=古典(CLASSICAL)`、`5=人声清晰(NEWS_VOCAL)`、`6=自定义(CUSTOM)`
 *   3. `mEcarxAudioManager` 声场优化：
 *      - `getSeatOptimization()` / `setSeatOptimization(int)`：`0=主驾优享(DRIVER)`、`1=后排专属(REAR)`、`2=全车均衡(ALL)`
 *   4. `getCompensation()` (`ICompensation`) 随速音量补偿：
 *      - `getCompensationLevelOfSpeedCompensatedVolume()` / `setCompensationLevelOfSpeedCompensatedVolume(int)`：
 *        `0=关闭`、`99=低`、`100=中`、`101=高`
 */
object HarmanAudioController {

    enum class EqPreset(val code: Int, val label: String, val shortBadge: String) {
        VOCAL(5, "人声清晰", "人声"),
        FLAT(0, "标准原声", "原声"),
        POPS(1, "流行", "流行"),
        ROCK(2, "摇滚", "摇滚"),
        JAZZ(3, "爵士", "爵士"),
        CLASSICAL(4, "古典", "古典"),
        ;

        companion object {
            fun fromCode(code: Int): EqPreset = values().firstOrNull { it.code == code } ?: FLAT
        }
    }

    enum class SeatStage(val code: Int, val label: String) {
        ALL(2, "全车均衡"),
        DRIVER(0, "主驾优享"),
        REAR(1, "后排专属"),
        ;

        companion object {
            fun fromCode(code: Int): SeatStage = values().firstOrNull { it.code == code } ?: ALL
        }
    }

    enum class SpeedVolumeLevel(val code: Int, val label: String) {
        OFF(0, "关闭"),
        LOW(99, "低"),
        MEDIUM(100, "中"),
        HIGH(101, "高"),
        ;

        companion object {
            fun fromCode(code: Int): SpeedVolumeLevel = when (code) {
                99, 1 -> LOW
                100, 2 -> MEDIUM
                101, 3 -> HIGH
                else -> OFF
            }
        }
    }

    enum class AcousticScene(val id: String, val badgeText: String, val summaryText: String) {
        PODCAST_VOCAL("podcast_vocal", "人声清晰", "播客对白优化 · 主驾声场聚焦"),
        HARMAN_MUSIC("harman_music", "Harman", "Clari-Fi + Logic 7 音乐环绕"),
        MANUAL("manual", "手动声学", "自定义哈曼均衡与声场"),
    }

    data class Snapshot(
        val available: Boolean = false,
        val autoLinkEnabled: Boolean = true,
        val clariFi: Boolean = true,
        val logic7: Boolean = true,
        val eqPreset: EqPreset = EqPreset.FLAT,
        val seatStage: SeatStage = SeatStage.ALL,
        val speedVolume: SpeedVolumeLevel = SpeedVolumeLevel.MEDIUM,
        val activeScene: AcousticScene = AcousticScene.HARMAN_MUSIC,
    )

    private const val CLS_ADAPT_AUDIO = "com.ecarx.xui.adaptapi.audio.audiofx.Audio"

    private const val PREF_AUTO_LINK = "harman_auto_link_enabled"
    private const val PREF_MUSIC_CLARIFI = "harman_music_clarifi"
    private const val PREF_MUSIC_LOGIC7 = "harman_music_logic7"
    private const val PREF_MUSIC_EQ = "harman_music_eq"
    private const val PREF_MUSIC_SEAT = "harman_music_seat"
    private const val PREF_SPEED_VOL = "harman_speed_vol"
    private const val PREF_ACTIVE_SCENE = "harman_active_scene"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(Snapshot) -> Unit>()

    private val workerHandler: Handler by lazy {
        val t = HandlerThread("cardesk-harman-audio", Process.THREAD_PRIORITY_BACKGROUND)
        t.start()
        Handler(t.looper)
    }

    @Volatile
    private var appCtx: Context? = null
    @Volatile
    private var audioObj: Any? = null
    @Volatile
    private var ecarxMgrObj: Any? = null
    @Volatile
    private var harmanEqObj: Any? = null
    @Volatile
    private var eqObj: Any? = null
    @Volatile
    private var compObj: Any? = null
    @Volatile
    private var latestSnapshot: Snapshot = Snapshot()
    @Volatile
    private var lastAppliedAutoScene: AcousticScene? = null

    fun snapshot(): Snapshot = latestSnapshot

    fun addListener(listener: (Snapshot) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    /**
     * 纯函数场景决策（支持 JVM 单元测试）：
     * - 未开启智能声学联动 -> 返回 `null`（保持用户手动状态）；
     * - 车机播放器（QQ 音乐 / 网易云 / 酷我 / 汽水）激活或桌面切在车机音乐槽位 -> [AcousticScene.HARMAN_MUSIC]；
     * - 蓝牙音源：
     *   - 若曲目明确是 `0.5 ~ 7 分钟` 的常规短歌曲且不含任何播客/有声书特征 -> [AcousticScene.HARMAN_MUSIC]；
     *   - 其余蓝牙场景（播客、有声书、长音频、无总时长播客流、蓝牙待机播客槽） -> [AcousticScene.PODCAST_VOCAL]。
     */
    internal fun decideAutoScene(
        autoLinkEnabled: Boolean,
        isBluetoothSlot: Boolean,
        track: TrackInfo?,
    ): AcousticScene? {
        if (!autoLinkEnabled) return null
        val pkg = track?.pkg.orEmpty()
        val fromBtTrack = pkg == "com.android.bluetooth"
        val fromCarTrack = pkg.isNotBlank() && !fromBtTrack
        val effectiveBt = when {
            track?.playing == true && fromBtTrack -> true
            track?.playing == true && fromCarTrack -> false
            else -> isBluetoothSlot
        }
        if (!effectiveBt) {
            return AcousticScene.HARMAN_MUSIC
        }
        if (track != null &&
            track.title.isNotBlank() &&
            !PodcastDetector.isPodcastOrSpoken(track) &&
            track.durationMs in 30_000L..420_000L
        ) {
            return AcousticScene.HARMAN_MUSIC
        }
        return AcousticScene.PODCAST_VOCAL
    }

    fun initAsync(context: Context) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                val snap = readCurrentSnapshot(ctx)
                publishSnapshot(snap)
            }.onFailure {
                Logx.w(LogTags.MEDIA, "初始化哈曼声学通道异常", it)
            }
        }
    }

    fun refreshAsync(context: Context? = null) {
        val ctx = (context?.applicationContext ?: context) ?: appCtx ?: return
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                publishSnapshot(readCurrentSnapshot(ctx))
            }
        }
    }

    /**
     * 音源或曲目变化时触发自动声学场景评估（后台异步执行，零阻塞 UI）。
     */
    fun onMediaContextChanged(
        context: Context,
        isBluetoothSlot: Boolean,
        track: TrackInfo?,
        force: Boolean = false,
    ) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                val prefs = Prefs(ctx)
                val autoOn = prefs.flag(PREF_AUTO_LINK, true)
                val desired = decideAutoScene(autoOn, isBluetoothSlot, track)
                if (desired == null) {
                    publishSnapshot(readCurrentSnapshot(ctx))
                    return@runCatching
                }
                if (!force && desired == lastAppliedAutoScene) {
                    return@runCatching
                }
                ensureConnected(ctx)
                applySceneInternal(ctx, prefs, desired)
            }.onFailure {
                Logx.w(LogTags.MEDIA, "哈曼智能声学联动切换异常", it)
            }
        }
    }

    fun setAutoLinkEnabled(
        context: Context,
        enabled: Boolean,
        isBluetoothSlot: Boolean,
        track: TrackInfo?,
    ) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                val prefs = Prefs(ctx)
                prefs.setFlag(PREF_AUTO_LINK, enabled)
                ensureConnected(ctx)
                if (enabled) {
                    val scene = decideAutoScene(true, isBluetoothSlot, track) ?: AcousticScene.HARMAN_MUSIC
                    applySceneInternal(ctx, prefs, scene)
                } else {
                    prefs.setStringValue(PREF_ACTIVE_SCENE, AcousticScene.MANUAL.id)
                    lastAppliedAutoScene = null
                    publishSnapshot(readCurrentSnapshot(ctx))
                }
            }.onFailure {
                Logx.w(LogTags.MEDIA, "设置哈曼智能联动开关异常", it)
            }
        }
    }

    fun setClariFi(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                writeClariFi(enabled)
                val prefs = Prefs(ctx)
                if (prefs.stringValue(PREF_ACTIVE_SCENE, "") != AcousticScene.PODCAST_VOCAL.id) {
                    prefs.setFlag(PREF_MUSIC_CLARIFI, enabled)
                }
                publishSnapshot(readCurrentSnapshot(ctx))
            }.onFailure {
                Logx.w(LogTags.MEDIA, "切换 Harman Clari-Fi 异常", it)
            }
        }
    }

    fun setLogic7(context: Context, enabled: Boolean) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                writeLogic7(enabled)
                val prefs = Prefs(ctx)
                if (prefs.stringValue(PREF_ACTIVE_SCENE, "") != AcousticScene.PODCAST_VOCAL.id) {
                    prefs.setFlag(PREF_MUSIC_LOGIC7, enabled)
                }
                publishSnapshot(readCurrentSnapshot(ctx))
            }.onFailure {
                Logx.w(LogTags.MEDIA, "切换 Logic 7 环绕声异常", it)
            }
        }
    }

    fun setEqPreset(context: Context, preset: EqPreset) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                writeEqPreset(preset.code)
                val prefs = Prefs(ctx)
                if (preset != EqPreset.VOCAL) {
                    prefs.setIntValue(PREF_MUSIC_EQ, preset.code)
                }
                publishSnapshot(readCurrentSnapshot(ctx))
            }.onFailure {
                Logx.w(LogTags.MEDIA, "切换哈曼均衡器预设异常", it)
            }
        }
    }

    fun setSeatStage(context: Context, stage: SeatStage) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                writeSeatStage(stage.code)
                val prefs = Prefs(ctx)
                if (prefs.stringValue(PREF_ACTIVE_SCENE, "") != AcousticScene.PODCAST_VOCAL.id) {
                    prefs.setIntValue(PREF_MUSIC_SEAT, stage.code)
                }
                publishSnapshot(readCurrentSnapshot(ctx))
            }.onFailure {
                Logx.w(LogTags.MEDIA, "切换哈曼声场聚焦异常", it)
            }
        }
    }

    fun setSpeedVolumeLevel(context: Context, level: SpeedVolumeLevel) {
        val ctx = context.applicationContext ?: context
        appCtx = ctx
        workerHandler.post {
            runCatching {
                ensureConnected(ctx)
                writeSpeedVolume(level.code)
                Prefs(ctx).setIntValue(PREF_SPEED_VOL, level.code)
                publishSnapshot(readCurrentSnapshot(ctx))
            }.onFailure {
                Logx.w(LogTags.MEDIA, "切换随速音量补偿异常", it)
            }
        }
    }

    /** 一键无痕卸载前恢复用户的音乐声场配置，避免停留在临时播客人声模式。 */
    fun restoreMusicProfileForUninstall(context: Context) {
        runCatching {
            val ctx = context.applicationContext ?: context
            val prefs = Prefs(ctx)
            if (prefs.stringValue(PREF_ACTIVE_SCENE, "") == AcousticScene.PODCAST_VOCAL.id) {
                ensureConnected(ctx)
                val clariFi = prefs.flag(PREF_MUSIC_CLARIFI, true)
                val logic7 = prefs.flag(PREF_MUSIC_LOGIC7, true)
                val eq = prefs.intValue(PREF_MUSIC_EQ, EqPreset.FLAT.code)
                val seat = prefs.intValue(PREF_MUSIC_SEAT, SeatStage.ALL.code)
                writeEqPreset(eq)
                writeClariFi(clariFi)
                writeLogic7(logic7)
                writeSeatStage(seat)
            }
        }.onFailure {
            Logx.w(LogTags.MEDIA, "卸载恢复哈曼音乐声场异常（忽略）", it)
        }
    }

    private fun applySceneInternal(ctx: Context, prefs: Prefs, scene: AcousticScene) {
        val prevScene = prefs.stringValue(PREF_ACTIVE_SCENE, "")
        if (scene == AcousticScene.PODCAST_VOCAL) {
            // 首次从音乐态切入播客人声态前，先快照保存用户当前音乐声场设置
            if (prevScene != AcousticScene.PODCAST_VOCAL.id && audioObj != null) {
                readClariFi()?.let { prefs.setFlag(PREF_MUSIC_CLARIFI, it) }
                readLogic7()?.let { prefs.setFlag(PREF_MUSIC_LOGIC7, it) }
                readEqPreset()?.takeIf { it != EqPreset.VOCAL.code }?.let { prefs.setIntValue(PREF_MUSIC_EQ, it) }
                readSeatStage()?.let { prefs.setIntValue(PREF_MUSIC_SEAT, it) }
            }
            writeClariFi(false)
            writeLogic7(false)
            writeEqPreset(EqPreset.VOCAL.code)
            writeSeatStage(SeatStage.DRIVER.code)
            prefs.setStringValue(PREF_ACTIVE_SCENE, AcousticScene.PODCAST_VOCAL.id)
            lastAppliedAutoScene = AcousticScene.PODCAST_VOCAL
            Logx.i(LogTags.MEDIA, "哈曼声学联动：已自动切入「蓝牙播客 · 人声清晰」")
        } else if (scene == AcousticScene.HARMAN_MUSIC) {
            val clariFi = prefs.flag(PREF_MUSIC_CLARIFI, true)
            val logic7 = prefs.flag(PREF_MUSIC_LOGIC7, true)
            val eq = prefs.intValue(PREF_MUSIC_EQ, EqPreset.FLAT.code)
            val seat = prefs.intValue(PREF_MUSIC_SEAT, SeatStage.ALL.code)
            writeEqPreset(eq)
            writeClariFi(clariFi)
            writeLogic7(logic7)
            writeSeatStage(seat)
            prefs.setStringValue(PREF_ACTIVE_SCENE, AcousticScene.HARMAN_MUSIC.id)
            lastAppliedAutoScene = AcousticScene.HARMAN_MUSIC
            Logx.i(
                LogTags.MEDIA,
                "哈曼声学联动：已恢复「车机音乐 · 哈曼环绕」",
                "clariFi" to clariFi,
                "logic7" to logic7,
                "eq" to eq,
                "seat" to seat,
            )
        }
        publishSnapshot(readCurrentSnapshot(ctx))
    }

    @Synchronized
    private fun ensureConnected(ctx: Context): Boolean {
        if (audioObj != null) return true
        val audio = runCatching {
            val cls = Class.forName(CLS_ADAPT_AUDIO)
            cls.getMethod("create", Context::class.java).invoke(null, ctx)
        }.getOrNull() ?: return false

        audioObj = audio
        harmanEqObj = runCatching { audio.javaClass.getMethod("getHarmanEqualizer").invoke(audio) }.getOrNull()
        eqObj = runCatching { audio.javaClass.getMethod("getEqualizer").invoke(audio) }.getOrNull()
        compObj = runCatching { audio.javaClass.getMethod("getCompensation").invoke(audio) }.getOrNull()
        ecarxMgrObj = runCatching {
            var c: Class<*>? = audio.javaClass
            var found: Any? = null
            while (c != null && found == null) {
                val cur = c
                val f = runCatching { cur.getDeclaredField("mEcarxAudioManager") }.getOrNull()
                if (f != null) {
                    f.isAccessible = true
                    found = f.get(audio)
                }
                c = cur.superclass
            }
            found
        }.getOrNull()
        Logx.i(
            LogTags.MEDIA,
            "哈曼 Infinity 声学通道已就绪",
            "harmanEq" to (harmanEqObj != null),
            "eq" to (eqObj != null),
            "comp" to (compObj != null),
            "rawMgr" to (ecarxMgrObj != null),
        )
        return true
    }

    private fun readCurrentSnapshot(ctx: Context): Snapshot {
        val prefs = Prefs(ctx)
        val autoLink = prefs.flag(PREF_AUTO_LINK, true)
        val avail = audioObj != null && (harmanEqObj != null || ecarxMgrObj != null)
        val clariFi = readClariFi() ?: prefs.flag(PREF_MUSIC_CLARIFI, true)
        val logic7 = readLogic7() ?: prefs.flag(PREF_MUSIC_LOGIC7, true)
        val eqCode = readEqPreset() ?: if (prefs.stringValue(PREF_ACTIVE_SCENE, "") == AcousticScene.PODCAST_VOCAL.id) {
            EqPreset.VOCAL.code
        } else {
            prefs.intValue(PREF_MUSIC_EQ, EqPreset.FLAT.code)
        }
        val seatCode = readSeatStage() ?: if (prefs.stringValue(PREF_ACTIVE_SCENE, "") == AcousticScene.PODCAST_VOCAL.id) {
            SeatStage.DRIVER.code
        } else {
            prefs.intValue(PREF_MUSIC_SEAT, SeatStage.ALL.code)
        }
        val speedCode = readSpeedVolume() ?: prefs.intValue(PREF_SPEED_VOL, SpeedVolumeLevel.MEDIUM.code)
        val savedScene = prefs.stringValue(PREF_ACTIVE_SCENE, "")
        val scene = when {
            !autoLink -> AcousticScene.MANUAL
            savedScene == AcousticScene.PODCAST_VOCAL.id || (eqCode == EqPreset.VOCAL.code && !clariFi && !logic7) ->
                AcousticScene.PODCAST_VOCAL
            else -> AcousticScene.HARMAN_MUSIC
        }
        return Snapshot(
            available = avail,
            autoLinkEnabled = autoLink,
            clariFi = clariFi,
            logic7 = logic7,
            eqPreset = EqPreset.fromCode(eqCode),
            seatStage = SeatStage.fromCode(seatCode),
            speedVolume = SpeedVolumeLevel.fromCode(speedCode),
            activeScene = scene,
        )
    }

    private fun publishSnapshot(snap: Snapshot) {
        latestSnapshot = snap
        mainHandler.post {
            for (l in listeners) {
                runCatching { l(snap) }
            }
        }
    }

    private fun readClariFi(): Boolean? {
        harmanEqObj?.let { h ->
            runCatching { h.javaClass.getMethod("isHarmanClariFiOnOff").invoke(h) as? Boolean }
                .getOrNull()?.let { return it }
        }
        ecarxMgrObj?.let { m ->
            runCatching { m.javaClass.getMethod("isClariFiEnabled").invoke(m) as? Boolean }
                .getOrNull()?.let { return it }
        }
        return null
    }

    private fun writeClariFi(on: Boolean): Boolean {
        harmanEqObj?.let { h ->
            val ok = runCatching {
                h.javaClass.getMethod("setHarmanClariFiOnOff", java.lang.Boolean.TYPE).invoke(h, on)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        ecarxMgrObj?.let { m ->
            return runCatching {
                m.javaClass.getMethod("setClariFi", java.lang.Boolean.TYPE).invoke(m, on)
                true
            }.getOrDefault(false)
        }
        return false
    }

    private fun readLogic7(): Boolean? {
        harmanEqObj?.let { h ->
            runCatching { h.javaClass.getMethod("isSurroundSoundOnOff").invoke(h) as? Boolean }
                .getOrNull()?.let { return it }
        }
        ecarxMgrObj?.let { m ->
            runCatching { m.javaClass.getMethod("isLogicalSevenEnabled").invoke(m) as? Boolean }
                .getOrNull()?.let { return it }
        }
        return null
    }

    private fun writeLogic7(on: Boolean): Boolean {
        harmanEqObj?.let { h ->
            val ok = runCatching {
                h.javaClass.getMethod("setSurroundSoundOnOff", java.lang.Boolean.TYPE).invoke(h, on)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        ecarxMgrObj?.let { m ->
            return runCatching {
                m.javaClass.getMethod("setLogicalSeven", java.lang.Boolean.TYPE).invoke(m, on)
                true
            }.getOrDefault(false)
        }
        return false
    }

    private fun readEqPreset(): Int? {
        ecarxMgrObj?.let { m ->
            runCatching { (m.javaClass.getMethod("getEqualizerMode").invoke(m) as? Number)?.toInt() }
                .getOrNull()?.takeIf { it in 0..10 }?.let { return it }
        }
        eqObj?.let { eq ->
            runCatching { (eq.javaClass.getMethod("getCurrentPreset").invoke(eq) as? Number)?.toInt() }
                .getOrNull()?.takeIf { it in 0..10 }?.let { return it }
        }
        return null
    }

    private fun writeEqPreset(code: Int): Boolean {
        ecarxMgrObj?.let { m ->
            val ok = runCatching {
                m.javaClass.getMethod("setEqualizerMode", Integer.TYPE).invoke(m, code)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        eqObj?.let { eq ->
            return runCatching {
                eq.javaClass.getMethod("usePreset", java.lang.Short.TYPE).invoke(eq, code.toShort())
                true
            }.getOrDefault(false)
        }
        return false
    }

    private fun readSeatStage(): Int? {
        ecarxMgrObj?.let { m ->
            val v = runCatching { (m.javaClass.getMethod("getSeatOptimization").invoke(m) as? Number)?.toInt() }
                .getOrNull()
            if (v != null && v in 0..2) return v
        }
        return null
    }

    private fun writeSeatStage(code: Int): Boolean {
        ecarxMgrObj?.let { m ->
            val ok = runCatching {
                m.javaClass.getMethod("setSeatOptimization", Integer.TYPE).invoke(m, code)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        audioObj?.let { a ->
            return runCatching {
                a.javaClass.getMethod("setSeatSoundStageOptimize", Integer.TYPE).invoke(a, code)
                true
            }.getOrDefault(false)
        }
        return false
    }

    private fun readSpeedVolume(): Int? {
        compObj?.let { c ->
            val v = runCatching {
                (c.javaClass.getMethod("getCompensationLevelOfSpeedCompensatedVolume").invoke(c) as? Number)?.toInt()
            }.getOrNull()
            if (v != null && v >= 0) return v
        }
        ecarxMgrObj?.let { m ->
            val raw = runCatching {
                (m.javaClass.getMethod("getVehicleSpeedLevel").invoke(m) as? Number)?.toInt()
            }.getOrNull()
            if (raw != null && raw in 0..3) {
                return when (raw) {
                    1 -> SpeedVolumeLevel.LOW.code
                    2 -> SpeedVolumeLevel.MEDIUM.code
                    3 -> SpeedVolumeLevel.HIGH.code
                    else -> SpeedVolumeLevel.OFF.code
                }
            }
        }
        return null
    }

    private fun writeSpeedVolume(code: Int): Boolean {
        compObj?.let { c ->
            val ok = runCatching {
                c.javaClass.getMethod("setCompensationLevelOfSpeedCompensatedVolume", Integer.TYPE).invoke(c, code)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        ecarxMgrObj?.let { m ->
            val raw = when (code) {
                SpeedVolumeLevel.LOW.code -> 1
                SpeedVolumeLevel.MEDIUM.code -> 2
                SpeedVolumeLevel.HIGH.code -> 3
                else -> 0
            }
            return runCatching {
                m.javaClass.getMethod("setVehicleSpeedLevel", Integer.TYPE).invoke(m, raw)
                true
            }.getOrDefault(false)
        }
        return false
    }
}
