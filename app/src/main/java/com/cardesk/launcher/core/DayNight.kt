package com.cardesk.launcher.core

/**
 * 日夜模式的时段判定与模式解析。
 *
 * 键
 * - `daynight_enabled`：总开关，默认 **false**
 * - `daynight_mode`：0=日落日出（默认） / 1=固定时间 / 2=系统光感
 * - `daynight_day_start_min`：白天开始（默认 360 = 06:00）
 * - `daynight_night_start_min`：夜间开始（默认 1110 = 18:30）
 *
 * 白天区间是 `[dayStart, nightStart)`，其余算夜间。
 * 纯 Kotlin，可在 JVM 单测里覆盖（含跨零点的情形）。
 */
object DayNight {

    /** 默认值：白天 06:00 开始。 */
    const val DEFAULT_DAY_START_MIN = 360

    /** 默认值：夜间 18:30 开始。 */
    const val DEFAULT_NIGHT_START_MIN = 1110

    /** = 0：日落日出（默认，按当地经纬度自动计算当日日出日落时刻；历史 0 值自动平滑迁移）。 */
    const val MODE_FOLLOW_SUN = 0

    /** = 1：跟随本地固定时间。 */
    const val MODE_FOLLOW_TIME = 1

    /** = 2：跟随系统光感。 */
    const val MODE_FOLLOW_SENSOR = 2

    /** 只认 1 / 2，其余（含历史 0 值）一律归一化为日落日出（默认）。 */
    fun normalizeMode(mode: Int): Int = if (mode == MODE_FOLLOW_TIME || mode == MODE_FOLLOW_SENSOR) mode else MODE_FOLLOW_SUN

    fun clampMinute(value: Int): Int = value.coerceIn(0, 1439)

    /** 把「小时 + 分钟」折算成当天分钟数。 */
    fun minuteOfDay(hour: Int, minute: Int): Int = clampMinute(hour * 60 + minute)

    /**
     * 判断某个时刻是不是夜间。
     *
     * 逐条（:553-561）
     * - `dayStart == nightStart` → 恒为夜间
     * - `dayStart < nightStart` → 夜间 = `[0, dayStart) ∪ [nightStart, 1440)`
     * - `dayStart > nightStart` → 夜间 = `[nightStart, dayStart)`（跨零点）
     *
     * @param minuteOfDay 当天分钟数（0..1439）
     * @param dayStartMin 白天开始
     * @param nightStartMin 夜间开始
     */
    fun isNight(minuteOfDay: Int, dayStartMin: Int, nightStartMin: Int): Boolean {
        val s = clampMinute(dayStartMin)
        val e = clampMinute(nightStartMin)
        val m = clampMinute(minuteOfDay)
        if (s == e) return true
        return if (s < e) {
            m < s || m >= e
        } else {
            m >= e && m < s
        }
    }

    /** 把分钟数格式化成 "HH:mm"。 */
    fun formatMinute(value: Int): String {
        val m = clampMinute(value)
        return String.format("%02d:%02d", m / 60, m % 60)
    }

    /**
     * 桌面配色该用夜间还是日间。
     *
     * 判定顺序：
     * 1. 总开关关闭（`daynight_enabled=false`）→ 回落到 `daynight_applied_night_ui`（缺省按夜间）；
     * 2. `mode == 0`（日落日出，**默认**）→ 按当地当日日出/日落分钟段判定；
     * 3. `mode == 1`（固定时间）→ 按用户设定时段表判定；
     * 4. `mode == 2`（系统光感）→ 用车机光感（AdaptAPI 昼夜通道），取不到时依次回落到车机日间模式功能值、系统 UI 夜间态、上次应用值。
     */
    fun resolveNightUi(
        enabled: Boolean,
        mode: Int,
        minuteOfDay: Int,
        dayStartMin: Int,
        nightStartMin: Int,
        sunSunriseMin: Int = DEFAULT_DAY_START_MIN,
        sunSunsetMin: Int = DEFAULT_NIGHT_START_MIN,
        sensorNightUi: Boolean? = null,
        carNightUi: Boolean? = null,
        systemNightUi: Boolean? = null,
        lastAppliedNightUi: Boolean? = null,
    ): Boolean {
        if (!enabled) return lastAppliedNightUi ?: true
        return when (normalizeMode(mode)) {
            MODE_FOLLOW_TIME -> isNight(minuteOfDay, dayStartMin, nightStartMin)
            MODE_FOLLOW_SENSOR -> sensorNightUi ?: carNightUi ?: systemNightUi ?: (lastAppliedNightUi ?: true)
            else -> isNight(minuteOfDay, sunSunriseMin, sunSunsetMin)
        }
    }
}
