package com.cardesk.launcher.vehicle

import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * 领克 03（E03 `512` 燃油版）驾驶模式收敛快切与个性化底盘子项控制器。
 *
 * ## 真车信号与 `ecarx.adaptapi.jar` 字节码基准
 * - **主驾驶模式 (`IDriveMode.DM_FUNC_DRIVE_MODE_SELECT = 0x22010100`)**：
 *   E03 固件 `getSupportedFunctionValue` 会返回跨平台 11 项混动/越野冗余枚举；
 *   本控制器将其严格收敛为 E03 燃油车真实有效的 **4 项模式**：
 *   1. 经济 (`0x22010101` = `570491137`)
 *   2. 舒适 (`0x22010102` = `570491138`)
 *   3. 运动 (`0x22010103` = `570491139`)
 *   4. 个性化 (`0x22010140` = `570491200`)
 * - **个性化与底盘子项**：
 *   - 动力响应 `DM_FUNC_DM_CUSTOM_PROPULSION_SYS = 0x22030100`：经济 `0x22030101` / 舒适 `0x22030102` / 运动 `0x22030103`
 *   - 转向助力手感 `DM_FUNC_DM_CUSTOM_STEERING_WHEEL_FEEL = 0x22030900`（回退兼容全局转向助力 `SETTING_FUNC_STEERING_ASSISTANCE_LEVEL = 0x20070800`）：
 *     轻盈 `0x22030901` (`0x20070801`) / 标准 `0x22030902` (`0x20070802`) / 沉稳 `0x22030903` (`0x20070803`)
 *   - 空调能耗策略 `DM_FUNC_DM_CUSTOM_CLIMATE_MODE = 0x22030A00`：标准 `0x22030A01` / 节能 `0x22030A02`
 *   - ESC 运动模式 `SETTING_FUNC_ESC_SPORT_MODE = 0x20020300`：关闭 `0` / 开启 `1`
 */
object E03DriveModeController {

    const val FUNC_DRIVE_MODE_SELECT = DriveMode.FUNCTION_DRIVE_MODE_SELECT // 0x22010100
    const val FUNC_CUSTOM_PROPULSION = 0x22030100
    const val FUNC_CUSTOM_STEERING_FEEL = 0x22030900
    const val FUNC_GLOBAL_STEERING_ASSIST = 0x20070800
    const val FUNC_CUSTOM_CLIMATE = 0x22030A00
    const val FUNC_ESC_SPORT_MODE = 0x20020300

    /** E03 燃油车真实支持的 4 档驾驶模式规范顺序。 */
    val E03_FUEL_MODES: IntArray = intArrayOf(
        DriveMode.SELECTION_ECO,
        DriveMode.SELECTION_COMFORT,
        DriveMode.SELECTION_SPORT,
        DriveMode.SELECTION_CUSTOM,
    )

    enum class PropulsionLevel(val code: Int, val label: String) {
        ECO(0x22030101, "经济"),
        COMFORT(0x22030102, "舒适"),
        SPORT(0x22030103, "运动"),
        ;

        companion object {
            fun fromRaw(raw: Int?): PropulsionLevel? = when (raw) {
                ECO.code, 1 -> ECO
                COMFORT.code, 2 -> COMFORT
                SPORT.code, 3 -> SPORT
                else -> null
            }
        }
    }

    enum class SteeringFeel(val customCode: Int, val globalCode: Int, val label: String) {
        LIGHT(0x22030901, 0x20070801, "轻盈"),
        BALANCED(0x22030902, 0x20070802, "标准"),
        HEAVY(0x22030903, 0x20070803, "沉稳"),
        ;

        companion object {
            fun fromRaw(raw: Int?): SteeringFeel? = when (raw) {
                LIGHT.customCode, LIGHT.globalCode, 1 -> LIGHT
                BALANCED.customCode, BALANCED.globalCode, 2 -> BALANCED
                HEAVY.customCode, HEAVY.globalCode, 3 -> HEAVY
                else -> null
            }
        }
    }

    enum class ClimateStrategy(val code: Int, val label: String) {
        NORMAL(0x22030A01, "标准"),
        ECO(0x22030A02, "节能"),
        ;

        companion object {
            fun fromRaw(raw: Int?): ClimateStrategy? = when (raw) {
                NORMAL.code, 1 -> NORMAL
                ECO.code, 2 -> ECO
                else -> null
            }
        }
    }

    data class Snapshot(
        val availableModes: List<Int> = E03_FUEL_MODES.toList(),
        val activeMode: Int = DriveMode.SELECTION_COMFORT,
        val propulsion: PropulsionLevel = PropulsionLevel.COMFORT,
        val propulsionSupported: Boolean = true,
        val steering: SteeringFeel = SteeringFeel.BALANCED,
        val steeringSupported: Boolean = true,
        val climate: ClimateStrategy = ClimateStrategy.NORMAL,
        val climateSupported: Boolean = true,
        val escSportOn: Boolean = false,
        val escSupported: Boolean = true,
        val busy: Boolean = false,
    )

    /**
     * 将车机动态上报的驾驶模式数组收敛为 E03 燃油车 4 档列表（纯函数，JVM 可单测）：
     * - 剔除 PHEV / 混动 / 纯电 / 雪地 / 越野等非 E03 燃油车冗余枚举；
     * - 若动态上报为空或交集为空（如冷启动尚未采到），回落到完整 4 档 [E03_FUEL_MODES]；
     * - 始终按 `经济 -> 舒适 -> 运动 -> 个性化` 顺序输出。
     */
    fun resolveE03FuelModes(dynamicRaw: IntArray?, currentRaw: Int? = null): IntArray {
        val allowed = E03_FUEL_MODES.toSet()
        val picked = LinkedHashSet<Int>(4)
        if (dynamicRaw != null) {
            for (v in dynamicRaw) {
                val norm = DriveMode.normalizeModeId(v)
                if (norm in allowed) picked.add(norm)
            }
        }
        val curNorm = currentRaw?.let { DriveMode.normalizeModeId(it) } ?: DriveMode.SELECTION_NONE
        if (curNorm in allowed) {
            picked.add(curNorm)
        }
        if (picked.isEmpty()) {
            return E03_FUEL_MODES.copyOf()
        }
        return E03_FUEL_MODES.filter { it in picked }.toIntArray()
    }

    fun modeTitle(modeId: Int): String = when (DriveMode.normalizeModeId(modeId)) {
        DriveMode.SELECTION_ECO -> "经济"
        DriveMode.SELECTION_COMFORT -> "舒适"
        DriveMode.SELECTION_SPORT -> "运动"
        DriveMode.SELECTION_CUSTOM -> "个性化"
        else -> DriveMode.chipLabel(modeId)
    }

    fun modeSubtitle(modeId: Int): String = when (DriveMode.normalizeModeId(modeId)) {
        DriveMode.SELECTION_ECO -> "平顺节油巡航"
        DriveMode.SELECTION_COMFORT -> "均衡日常驾驶"
        DriveMode.SELECTION_SPORT -> "激进动力响应"
        DriveMode.SELECTION_CUSTOM -> "自定义底盘组合"
        else -> "原车驾驶模式"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cardesk-e03-drivemode").apply { isDaemon = true }
    }
    private val listeners = CopyOnWriteArraySet<(Snapshot) -> Unit>()

    @Volatile
    private var currentSnapshot = Snapshot()

    fun snapshot(): Snapshot = currentSnapshot

    fun addListener(listener: (Snapshot) -> Unit) {
        listeners.add(listener)
        listener(currentSnapshot)
    }

    fun removeListener(listener: (Snapshot) -> Unit) {
        listeners.remove(listener)
    }

    private fun publish(next: Snapshot) {
        currentSnapshot = next
        mainHandler.post {
            for (l in listeners) {
                runCatching { l(next) }
            }
        }
    }

    fun refreshAsync() {
        worker.execute {
            runCatching { readSnapshotBlocking() }
                .onSuccess { publish(it) }
                .onFailure { Logx.w(LogTags.VEHICLE, "刷新驾驶模式与个性化子项失败", it) }
        }
    }

    fun selectDriveMode(modeId: Int, onResult: ((Boolean, String) -> Unit)? = null) {
        val norm = DriveMode.normalizeModeId(modeId)
        if (norm == DriveMode.SELECTION_NONE) {
            onResult?.invoke(false, "未知驾驶模式")
            return
        }
        publish(currentSnapshot.copy(activeMode = norm, busy = true))
        VehicleController.setDriveMode(norm) { ok, msg ->
            runCatching { VehicleSignalSampler.requestImmediateRefresh() }
            worker.execute {
                val refreshed = runCatching { readSnapshotBlocking() }.getOrElse { currentSnapshot }
                val finalSnap = if (ok) {
                    refreshed.copy(activeMode = norm, busy = false)
                } else {
                    refreshed.copy(busy = false)
                }
                publish(finalSnap)
                mainHandler.post {
                    runCatching { onResult?.invoke(ok, msg) }
                }
            }
        }
    }

    fun setPropulsion(level: PropulsionLevel, onResult: ((Boolean) -> Unit)? = null) {
        publish(currentSnapshot.copy(propulsion = level))
        worker.execute {
            val ok = writeSubFunction(FUNC_CUSTOM_PROPULSION, level.code, "个性化动力响应:${level.label}")
            val refreshed = runCatching { readSnapshotBlocking() }.getOrElse { currentSnapshot }
            publish(if (ok) refreshed.copy(propulsion = level) else refreshed)
            mainHandler.post { runCatching { onResult?.invoke(ok) } }
        }
    }

    fun setSteering(feel: SteeringFeel, onResult: ((Boolean) -> Unit)? = null) {
        publish(currentSnapshot.copy(steering = feel))
        worker.execute {
            val okCustom = writeSubFunction(FUNC_CUSTOM_STEERING_FEEL, feel.customCode, "个性化转向手感:${feel.label}")
            val ok = okCustom || writeSubFunction(FUNC_GLOBAL_STEERING_ASSIST, feel.globalCode, "全局转向助力:${feel.label}")
            val refreshed = runCatching { readSnapshotBlocking() }.getOrElse { currentSnapshot }
            publish(if (ok) refreshed.copy(steering = feel) else refreshed)
            mainHandler.post { runCatching { onResult?.invoke(ok) } }
        }
    }

    fun setClimate(strategy: ClimateStrategy, onResult: ((Boolean) -> Unit)? = null) {
        publish(currentSnapshot.copy(climate = strategy))
        worker.execute {
            val ok = writeSubFunction(FUNC_CUSTOM_CLIMATE, strategy.code, "个性化空调策略:${strategy.label}")
            val refreshed = runCatching { readSnapshotBlocking() }.getOrElse { currentSnapshot }
            publish(if (ok) refreshed.copy(climate = strategy) else refreshed)
            mainHandler.post { runCatching { onResult?.invoke(ok) } }
        }
    }

    fun setEscSport(enabled: Boolean, onResult: ((Boolean) -> Unit)? = null) {
        publish(currentSnapshot.copy(escSportOn = enabled))
        worker.execute {
            val target = if (enabled) 1 else 0
            val ok = writeSubFunction(FUNC_ESC_SPORT_MODE, target, "ESC运动模式:$enabled")
            val refreshed = runCatching { readSnapshotBlocking() }.getOrElse { currentSnapshot }
            publish(if (ok) refreshed.copy(escSportOn = enabled) else refreshed)
            mainHandler.post { runCatching { onResult?.invoke(ok) } }
        }
    }

    private fun readSnapshotBlocking(): Snapshot {
        val prev = currentSnapshot
        val gw = VehicleController.gatewayOrNull()
        if (gw == null || !gw.isConnected() || gw is MockVehicleGateway) {
            val snapRaw = VehicleSignalSampler.snapshot()?.driveModeRaw
            val curMode = snapRaw?.let { DriveMode.normalizeModeId(it) }
                ?.takeIf { it != DriveMode.SELECTION_NONE }
                ?: prev.activeMode
            return prev.copy(
                availableModes = resolveE03FuelModes(null, curMode).toList(),
                activeMode = curMode,
                busy = false,
            )
        }

        val curModeRaw = DriveModeSwitch.readCurrent(gw)
            ?: VehicleSignalSampler.snapshot()?.driveModeRaw
        val activeMode = curModeRaw?.let { DriveMode.normalizeModeId(it) }
            ?.takeIf { it != DriveMode.SELECTION_NONE }
            ?: prev.activeMode

        val dynamicSupported = runCatching {
            gw.supportedFunctionValues(FUNC_DRIVE_MODE_SELECT)
        }.getOrNull() ?: VehicleController.supportedDriveModes(curModeRaw)
        val modes = resolveE03FuelModes(dynamicSupported, activeMode).toList()

        val propRaw = readSubFunction(gw, FUNC_CUSTOM_PROPULSION)
        val prop = PropulsionLevel.fromRaw(propRaw) ?: prev.propulsion
        val propSup = propRaw != null || isSubFunctionSupported(gw, FUNC_CUSTOM_PROPULSION)

        val steerCustomRaw = readSubFunction(gw, FUNC_CUSTOM_STEERING_FEEL)
        val steerGlobalRaw = if (steerCustomRaw == null) readSubFunction(gw, FUNC_GLOBAL_STEERING_ASSIST) else null
        val steer = SteeringFeel.fromRaw(steerCustomRaw ?: steerGlobalRaw) ?: prev.steering
        val steerSup = steerCustomRaw != null || steerGlobalRaw != null ||
            isSubFunctionSupported(gw, FUNC_CUSTOM_STEERING_FEEL) ||
            isSubFunctionSupported(gw, FUNC_GLOBAL_STEERING_ASSIST)

        val climRaw = readSubFunction(gw, FUNC_CUSTOM_CLIMATE)
        val clim = ClimateStrategy.fromRaw(climRaw) ?: prev.climate
        val climSup = climRaw != null || isSubFunctionSupported(gw, FUNC_CUSTOM_CLIMATE)

        val escRaw = readSubFunction(gw, FUNC_ESC_SPORT_MODE)
        val escOn = when (escRaw) {
            1 -> true
            0 -> false
            else -> prev.escSportOn
        }
        val escSup = escRaw == 0 || escRaw == 1 || isSubFunctionSupported(gw, FUNC_ESC_SPORT_MODE)

        return Snapshot(
            availableModes = modes,
            activeMode = activeMode,
            propulsion = prop,
            propulsionSupported = propSup,
            steering = steer,
            steeringSupported = steerSup,
            climate = clim,
            climateSupported = climSup,
            escSportOn = escOn,
            escSupported = escSup,
            busy = false,
        )
    }

    private fun readSubFunction(gw: VehicleGateway, funcId: Int): Int? {
        val raw = runCatching { gw.readFunction(funcId) }.getOrNull()
            ?: runCatching { gw.readValue(funcId, 0) }.getOrNull()
            ?: runCatching { gw.readValue(funcId, DriveMode.ZONE) }.getOrNull()
            ?: runCatching { gw.readValue(funcId, 1) }.getOrNull()
            ?: return null
        return if (DriveMode.isReadError(raw)) null else raw
    }

    private fun isSubFunctionSupported(gw: VehicleGateway, funcId: Int): Boolean {
        val vals = runCatching { gw.supportedFunctionValues(funcId) }.getOrNull()
        return vals != null && vals.isNotEmpty()
    }

    private fun writeSubFunction(funcId: Int, value: Int, tagLabel: String): Boolean {
        val gw = VehicleController.gatewayOrNull()
        if (gw is MockVehicleGateway) return true
        if (gw == null || !gw.isConnected()) return false
        val ok = runCatching {
            gw.writeSelectFunction(funcId, value) ||
                gw.writeFunction(funcId, value) ||
                gw.setHvac(funcId, 0, value) ||
                gw.setHvac(funcId, DriveMode.ZONE, value) ||
                gw.setHvac(funcId, 1, value)
        }.getOrDefault(false)
        Logx.i(
            LogTags.VEHICLE,
            if (ok) "写入驾驶模式子项成功" else "写入驾驶模式子项未响应",
            "item" to tagLabel,
            "func" to VehicleLog.hex(funcId),
            "value" to VehicleLog.hex(value),
            "ok" to ok,
        )
        return ok
    }
}
