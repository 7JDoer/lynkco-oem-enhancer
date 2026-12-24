package com.cardesk.launcher.core

import com.cardesk.launcher.vehicle.AdaptapiSensors

/**
 * 熄火未关窗（含天窗）提醒（纯逻辑状态机，支持 JVM 单元测试）。
 *
 * 设计原则：
 * 1. **读不到（`null`）绝不当成「未关」**：冷启动或信号未就绪时绝不误报；
 * 2. **仅在驻车离车阶段触发**：必须经历过「上电 / 行驶 / 便捷模式」或「运行期间车窗/天窗从全关变为开启」后，
 *    当车辆进入「已熄火 / 离车」（或便捷模式下推开主驾车门准备下车）且仍有车窗或天窗未关时触发；
 * 3. **单次熄火周期免打扰**：用户点「忽略」后同一组未关窗不再反复弹窗；若又新开了别的窗/天窗或下次重新点火再熄火则正常恢复提醒；
 * 4. **全关或重新点火自动消警**：四窗与天窗全部关闭（含点按「一键关窗」升窗完成）或重新点火行驶时立即自动撤窗。
 */
object WindowOffAlert {

    val WINDOW_LABELS = arrayOf("左前车窗", "右前车窗", "左后车窗", "右后车窗")
    const val SUNROOF_LABEL = "天窗"
    const val GENERIC_OPEN_LABEL = "有车窗未全闭"

    sealed class Decision {
        data class Show(val openLabels: List<String>, val signature: String) : Decision()
        object Suppressed : Decision()
        object Dismiss : Decision()
    }

    /**
     * 提取当前确认处于打开状态的车窗与天窗列表（严格遵守 `null != open`）。
     */
    fun openWindowLabels(
        windowsOpen: BooleanArray?,
        windowsAllClosed: Boolean?,
        sunroofOpen: Boolean? = null,
    ): List<String> {
        val out = ArrayList<String>(5)
        var hasSideDetail = false
        if (windowsOpen != null) {
            for (i in 0 until minOf(4, windowsOpen.size)) {
                if (windowsOpen[i]) {
                    out.add(WINDOW_LABELS[i])
                }
            }
            if (out.isNotEmpty() || windowsOpen.size >= 4) {
                hasSideDetail = true
            }
        }
        if (!hasSideDetail && windowsAllClosed == false) {
            out.add(GENERIC_OPEN_LABEL)
        }
        if (sunroofOpen == true) {
            out.add(SUNROOF_LABEL)
        }
        return out
    }

    fun title(openLabels: List<String>): String {
        if (openLabels.isEmpty()) return ""
        val hasSunroof = openLabels.contains(SUNROOF_LABEL)
        val sideCount = if (hasSunroof) openLabels.size - 1 else openLabels.size
        return when {
            hasSunroof && sideCount == 0 -> "熄火提醒 · 天窗未关"
            hasSunroof && sideCount >= 4 -> "熄火提醒 · 四窗与天窗未关"
            hasSunroof -> "熄火提醒 · 车窗与天窗未关"
            sideCount >= 4 -> "熄火提醒 · 四窗未关"
            sideCount > 1 -> "熄火提醒 · ${sideCount} 扇车窗未关"
            else -> "熄火未关窗提醒"
        }
    }

    fun detail(openLabels: List<String>): String {
        if (openLabels.isEmpty()) return ""
        return "检测到车辆已熄火，${openLabels.joinToString("、")}尚未关闭，离车前请注意安全"
    }

    fun isPoweredDrivingOrActive(ignitionState: Int?): Boolean =
        ignitionState == AdaptapiSensors.IGNITION_DRIVING ||
            ignitionState == AdaptapiSensors.IGNITION_ACTIVE

    fun isEngineOffOrExiting(
        ignitionState: Int?,
        doorsClosed: List<Boolean?>?,
    ): Boolean {
        if (ignitionState == AdaptapiSensors.IGNITION_INACTIVE ||
            ignitionState == AdaptapiSensors.IGNITION_ABANDON
        ) {
            return true
        }
        val driverDoorOpen = doorsClosed?.getOrNull(0) == false
        return ignitionState == AdaptapiSensors.IGNITION_CONVENIENCE && driverDoorOpen
    }

    class Tracker {
        private var armed: Boolean = false
        private var sawAllWindowsClosed: Boolean = false
        private var dismissedSignature: String? = null

        fun evaluate(
            enabled: Boolean,
            ignitionState: Int?,
            windowsOpen: BooleanArray?,
            windowsAllClosed: Boolean?,
            doorsClosed: List<Boolean?>? = null,
            sunroofOpen: Boolean? = null,
        ): Decision {
            val openLabels = openWindowLabels(windowsOpen, windowsAllClosed, sunroofOpen)

            val confirmedSideClosed = windowsAllClosed == true || (windowsOpen != null && windowsOpen.size >= 4)
            if (openLabels.isEmpty() && confirmedSideClosed && sunroofOpen != true) {
                sawAllWindowsClosed = true
            }

            if (isPoweredDrivingOrActive(ignitionState) ||
                ignitionState == AdaptapiSensors.IGNITION_CONVENIENCE ||
                (sawAllWindowsClosed && openLabels.isNotEmpty())
            ) {
                armed = true
            }

            if (isPoweredDrivingOrActive(ignitionState)) {
                dismissedSignature = null
                return Decision.Dismiss
            }

            if (!enabled) {
                return Decision.Dismiss
            }

            if (openLabels.isEmpty()) {
                dismissedSignature = null
                return Decision.Dismiss
            }

            if (!armed || !isEngineOffOrExiting(ignitionState, doorsClosed)) {
                return Decision.Dismiss
            }

            val sig = openLabels.joinToString(",")
            if (dismissedSignature == sig) {
                return Decision.Suppressed
            }
            return Decision.Show(openLabels, sig)
        }

        fun markDismissed(signature: String) {
            dismissedSignature = signature
        }

        fun reset() {
            armed = false
            sawAllWindowsClosed = false
            dismissedSignature = null
        }
    }
}
