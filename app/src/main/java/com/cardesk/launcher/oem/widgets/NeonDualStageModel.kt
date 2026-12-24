package com.cardesk.launcher.oem.widgets

import com.cardesk.launcher.core.DoorAlert
import com.cardesk.launcher.core.media.MediaText
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.vehicle.AdaptapiSensors
import com.cardesk.launcher.vehicle.DriveMode
import java.util.Locale

/**
 * Neon 3.0 方案 D V4 双屏座舱核心纯函数状态模型（零 Android UI 依赖，100% 支持 JVM 单元测试）。
 */
object NeonDualStageModel {

    const val EASYPLAY_PKG = "com.shihab.diplay.legacy"

    /** 胎压微提示分级（零红框，仅数字/引线变色 + 轮位柔和微光 + 极简标签）。 */
    enum class TireAlertLevel {
        UNKNOWN,
        NORMAL,
        WARN_LOW,
        CRITICAL_LOW,
        WARN_HIGH,
    }

    /** 剩余油量微提示分级（`≤ 8.0 L` 琥珀黄提醒，`≤ 4.0 L` 珊瑚红告警）。 */
    enum class FuelAlertLevel {
        NORMAL,
        LOW,
        CRITICAL,
    }

    /** 车模下方紧凑空间提示文案与告警级别。 */
    data class CarModelCaption(
        val text: String,
        val isDanger: Boolean,
    )

    fun evaluateTireAlert(kpa: Float): TireAlertLevel {
        if (kpa.isNaN() || kpa <= 0f) return TireAlertLevel.UNKNOWN
        return when {
            kpa < 180f -> TireAlertLevel.CRITICAL_LOW
            kpa < 200f -> TireAlertLevel.WARN_LOW
            kpa > 300f -> TireAlertLevel.WARN_HIGH
            else -> TireAlertLevel.NORMAL
        }
    }

    fun tireMicroLabel(slotLabel: String, level: TireAlertLevel): String = when (level) {
        TireAlertLevel.CRITICAL_LOW -> "● $slotLabel · 低压"
        TireAlertLevel.WARN_LOW -> "● $slotLabel · 偏低"
        TireAlertLevel.WARN_HIGH -> "● $slotLabel · 偏高"
        TireAlertLevel.NORMAL, TireAlertLevel.UNKNOWN -> slotLabel
    }

    fun evaluateFuelAlert(fuelLiters: Float?, fuelPercent: Int?): FuelAlertLevel {
        if (fuelLiters != null && !fuelLiters.isNaN() && fuelLiters >= 0f) {
            return when {
                fuelLiters <= 4.0f -> FuelAlertLevel.CRITICAL
                fuelLiters <= 8.0f -> FuelAlertLevel.LOW
                else -> FuelAlertLevel.NORMAL
            }
        }
        if (fuelPercent != null && fuelPercent >= 0) {
            return when {
                fuelPercent <= 8 -> FuelAlertLevel.CRITICAL
                fuelPercent <= 15 -> FuelAlertLevel.LOW
                else -> FuelAlertLevel.NORMAL
            }
        }
        return FuelAlertLevel.NORMAL
    }

    fun formatFuelValue(fuelLiters: Float?, fuelPercent: Int?): Pair<String, String> {
        if (fuelLiters != null && !fuelLiters.isNaN() && fuelLiters >= 0f) {
            return String.format(Locale.US, "%.1f", fuelLiters) to "L"
        }
        if (fuelPercent != null && fuelPercent in 0..100) {
            return fuelPercent.toString() to "%"
        }
        return "--" to "L"
    }

    /**
     * 车窗微开黄色提醒仅在**驻车熄火态**展示，行驶或点火运行过程中完全静默不打扰。
     */
    fun shouldDisplayOpenWindowsOnCar(
        ignitionState: Int?,
        speedKmh: Int,
        gear: String,
    ): Boolean {
        if (speedKmh > 0) return false
        val g = gear.trim().uppercase(Locale.ROOT)
        if (g == "D" || g == "R") return false
        return when (ignitionState) {
            AdaptapiSensors.IGNITION_DRIVING,
            AdaptapiSensors.IGNITION_ACTIVE,
            -> false
            AdaptapiSensors.IGNITION_ABANDON,
            AdaptapiSensors.IGNITION_INACTIVE,
            AdaptapiSensors.IGNITION_CONVENIENCE,
            -> true
            else -> false
        }
    }

    /**
     * 生成车模正下方的紧凑空间状态文案：
     * - 车门 / 前机盖 / 后备箱未关：全时段珊瑚红高优提示（支持单门、多门、四门合并）；
     * - 车窗未关：仅当 [showOpenWindows] 为 `true`（熄火态）时展示琥珀提醒黄（支持单窗、多窗、四窗合并）；
     * - 常态全关或行驶中开窗通风：返回 `null`（零噪音）。
     */
    fun buildCarModelAlertCaption(
        doorsClosed: List<Boolean?>?,
        hoodClosed: Boolean?,
        trunkClosed: Boolean?,
        windowsOpen: BooleanArray?,
        showOpenWindows: Boolean,
        sunroofOpen: Boolean? = null,
    ): CarModelCaption? {
        val openDoorsAndLids = DoorAlert.openItems(doorsClosed, hoodClosed, trunkClosed)
        if (openDoorsAndLids.isNotEmpty()) {
            val doorIdxs = openDoorsAndLids.filter { it.kind == DoorAlert.Kind.DOOR }.map { it.index }
            val hasHood = openDoorsAndLids.any { it.kind == DoorAlert.Kind.HOOD }
            val hasTrunk = openDoorsAndLids.any { it.kind == DoorAlert.Kind.TRUNK }
            val parts = ArrayList<String>(4)
            if (doorIdxs.size == 4) {
                parts.add("四门")
            } else {
                val doorShortNames = arrayOf("主驾", "副驾", "左后门", "右后门")
                for (idx in doorIdxs) {
                    val name = if (doorIdxs.size == 1 && !hasHood && !hasTrunk) {
                        when (idx) {
                            0 -> "主驾车门"
                            1 -> "副驾车门"
                            2 -> "左后车门"
                            else -> "右后车门"
                        }
                    } else {
                        doorShortNames.getOrElse(idx) { "车门" }
                    }
                    parts.add(name)
                }
            }
            if (hasHood) parts.add("前机盖")
            if (hasTrunk) parts.add("后备箱")
            return CarModelCaption(
                text = "${parts.joinToString(" · ")}未关",
                isDanger = true,
            )
        }

        if (showOpenWindows) {
            val openIdxs = windowsOpen?.indices?.filter { windowsOpen[it] }.orEmpty()
            val roofOpen = sunroofOpen == true
            if (openIdxs.isNotEmpty() || roofOpen) {
                val text = when {
                    openIdxs.isEmpty() && roofOpen -> "天窗未关"
                    openIdxs.size == 4 && roofOpen -> "四窗 · 天窗未关"
                    openIdxs.size == 4 -> "四窗未关"
                    openIdxs.size == 1 && roofOpen -> {
                        val fullNames = arrayOf("主驾车窗", "副驾车窗", "左后车窗", "右后车窗")
                        "${fullNames.getOrElse(openIdxs[0]) { "车窗" }} · 天窗未关"
                    }
                    openIdxs.size == 1 -> {
                        val fullNames = arrayOf("主驾车窗", "副驾车窗", "左后车窗", "右后车窗")
                        "${fullNames.getOrElse(openIdxs[0]) { "车窗" }}未关"
                    }
                    roofOpen -> {
                        val shortNames = arrayOf("主驾", "副驾", "左后", "右后")
                        "${openIdxs.joinToString(" · ") { shortNames.getOrElse(it) { "车窗" } }}车窗 · 天窗未关"
                    }
                    else -> {
                        val shortNames = arrayOf("主驾", "副驾", "左后", "右后")
                        "${openIdxs.joinToString(" · ") { shortNames.getOrElse(it) { "车窗" } }}车窗未关"
                    }
                }
                return CarModelCaption(text = text, isDanger = false)
            }
        }
        return null
    }

    /**
     * 蓝牙 / 播客模式的唯一互补时长信息：**只显示剩余时长，不重复显示「已收听 xx:xx」**。
     */
    fun formatRemainingDuration(
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
    ): String {
        val dur = durationMs.coerceAtLeast(0L)
        if (dur <= 0L) {
            return if (playing) "蓝牙音频直通播放中" else "蓝牙音频已暂停"
        }
        val pos = positionMs.coerceIn(0L, dur)
        val remainMs = (dur - pos).coerceAtLeast(0L)
        val totalMin = ((remainMs + 30_000L) / 60_000L).toInt()
        return when {
            totalMin >= 60 -> {
                val h = totalMin / 60
                val m = totalMin % 60
                if (m > 0) "剩余 $h 小时 $m 分" else "剩余 $h 小时"
            }
            totalMin >= 1 -> "剩余 $totalMin 分钟"
            remainMs > 5_000L -> "即将播完"
            else -> "本集已播完"
        }
    }

    /**
     * 组装节目 / 歌手眉标（严格保持下方 `track.title` 原样输出，绝不强拆冒号或提取 `EP.`）。
     */
    fun formatTrackEyebrow(
        track: TrackInfo?,
        isBluetoothMode: Boolean,
        carSourceLabel: String,
    ): String {
        if (track == null || track.title.isBlank() || MediaText.isPlaceholderTrackTitle(track.title)) {
            return if (isBluetoothMode) "手机蓝牙无线直通" else "$carSourceLabel · 待机"
        }
        val artist = track.artist.trim().takeIf {
            it.isNotEmpty() && !MediaText.isPlaceholderTrackTitle(it) && it != "未知歌手"
        }
        val album = track.album.trim().takeIf {
            it.isNotEmpty() && !MediaText.isPlaceholderTrackTitle(it) && it != artist
        }
        return when {
            artist != null && album != null -> "$artist · $album"
            artist != null -> artist
            album != null -> album
            isBluetoothMode -> "蓝牙音频"
            else -> carSourceLabel
        }
    }

    /**
     * 温度优选策略：优先采用联网/车机天气实时温度，地库无网时毫秒级回落原车硬件外温传感器 `getAmbTIndcd()`，绝不显示 `--°`。
     */
    fun resolveDisplayTemperature(networkTemp: Int?, hardwareAmbientTemp: Float): Int? {
        if (networkTemp != null && networkTemp in -50..60) return networkTemp
        if (!hardwareAmbientTemp.isNaN() && hardwareAmbientTemp in -45f..65f) {
            return Math.round(hardwareAmbientTemp)
        }
        return null
    }

    /**
     * 首屏车况卡左上角「驾驶模式」对称标签（与右上角气温天气对称）：
     * - 规范输出 `舒适模式` / `经济模式` / `运动模式` / `个性化` / `赛道模式` 等；
     * - 冷启动首秒未就绪或哨兵值（`待命`）时返回 `null`，绝不展示无意义占位词。
     */
    fun formatDriveModeHeader(driveModeRaw: Int?, driveModeLabel: String?): String? {
        if (driveModeRaw != null && !DriveMode.isReadError(driveModeRaw)) {
            val norm = DriveMode.normalizeModeId(driveModeRaw)
            if (norm != DriveMode.SELECTION_NONE) {
                return when (norm) {
                    DriveMode.SELECTION_CUSTOM -> "个性化"
                    DriveMode.SELECTION_ECO_PHEV -> "经济模式"
                    else -> DriveMode.fullLabel(norm)
                }
            }
            val legacyShort = DriveMode.shortLabelForValue(driveModeRaw)
            if (!legacyShort.isNullOrBlank()) {
                return when {
                    legacyShort == "个性" -> "个性化"
                    legacyShort == "经济PHEV" -> "经济模式"
                    legacyShort.endsWith("模式") -> legacyShort
                    else -> "${legacyShort}模式"
                }
            }
        }
        val clean = driveModeLabel?.trim()?.takeIf {
            it.isNotEmpty() && it != DriveMode.UNKNOWN_LABEL && it != "未知模式"
        } ?: return null
        return when {
            clean == "个性" || clean == "个性化模式" -> "个性化"
            clean == "经济PHEV" || clean == "经济模式PHEV" -> "经济模式"
            clean.endsWith("模式") -> clean
            else -> "${clean}模式"
        }
    }

    /** 当前驾驶模式是否为偏激进的运动 / 赛道 / 动力档（用于左上角微指示点语义着色）。 */
    fun isSportDriveMode(driveModeRaw: Int?, driveModeLabel: String?): Boolean {
        if (driveModeRaw != null) {
            val norm = DriveMode.normalizeModeId(driveModeRaw)
            if (norm == DriveMode.SELECTION_SPORT ||
                norm == DriveMode.SELECTION_TRACK ||
                norm == DriveMode.SELECTION_POWER
            ) {
                return true
            }
        }
        val l = driveModeLabel?.trim().orEmpty()
        return l.contains("运动") || l.contains("赛道") || l.contains("动力")
    }

    /** 雨刮维修模式安全联锁：仅允许在车速为 0 且非 D / R 行驶挡位下切换。 */
    fun isWiperServiceAllowed(speedKmh: Int, gear: String): Boolean {
        if (speedKmh > 0) return false
        val g = gear.trim().uppercase(Locale.ROOT)
        return g != "D" && g != "R"
    }
}
