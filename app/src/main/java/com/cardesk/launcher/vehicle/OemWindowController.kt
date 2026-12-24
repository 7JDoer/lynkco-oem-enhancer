package com.cardesk.launcher.vehicle

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 原车四门车窗与天窗协同控制器（领克 E03 `512` 字节码与实车云端日志 `e03-diag-20261224-193147` 核验）：
 *
 * 1. **为何禁用组合区域码 `zone=816` / `zone=820`（`CB_Speech_TargetWinCtrlAll` `0x813c`）**：
 *    - E03 `CarFunctionCustomizedValueImpl` 对 `zone=816/820` 调用 `CB_Speech_TargetWinCtrlAll`（`void`）后**无条件返回 `true`**，
 *      但 E03（`512`）MCU/CEM 固件并未桥接 `0x813c` 批量帧，导致原逻辑误判下发成功而跳过了单窗通道，四窗纹丝不动；
 *    - 实车验证 E03 真正驱动车窗电机的唯一可靠通路是**逐扇独立区域码 `16 / 32 / 256 / 512`**
 *      （底层映射 `CB_Speech_TargetWinCtrlFrntLe/FrntRi/ReLe/ReRi` `0x812d..0x8130`），每扇间隔 `65ms` 下发防 IPCP 粘包丢帧。
 * 2. **为何天窗滑轨关（`zone=4`）与翘起关（`zone=8`）不可同毫秒连发**：
 *    - 两者在 `CarFunctionCustomizedValueImpl` 中写入**同一个 PA 属性 `0x8131`（`CB_Speech_TargetRoofCtrl`）**（`1=关滑轨`、`4=关后翘`）；
 *    - `1ms` 内连续写会令 `4` 在 IPCP 发送队列里直接覆盖 `1`；现改为先发 `zone=4 -> 0f`，等待 `420ms` 后仅在天窗仍处于开启态时补发 `zone=8 -> 0f`。
 * 3. **熄火断电（`UsgMod == Inactive/Convenience/Abandon`）原车 CEM 安全锁提示**：
 *    - 车辆熄火断电后 CMA 架构 CEM 可能锁止 CAN 远程升窗指令（`PA_Speech_TargetWinCtrl*` 置 `invalid/127`），
 *      上层在 `+2.4s` 复核硬件车窗状态，若熄火态未响应则如实提示物理开关或长按钥匙锁车升窗。
 */
object OemWindowController {

    const val CLOSE_PERCENT = 0
    const val OPEN_PERCENT = 50

    /** `IBcm.BCM_FUNC_WINDOW`（整数开关/状态通道）。 */
    const val BCM_FUNC_WINDOW = 553844992

    /** `IBcm.BCM_FUNC_WINDOW_POS`（浮点百分比通道）。 */
    const val BCM_FUNC_WINDOW_POS = 553845504

    /** 天窗水平滑开区域位（`IBcm.WINDOW_ROOF_TOP = 4`）。 */
    const val ZONE_ROOF_TOP = 4

    /** 天窗后翘透气区域位（`IBcm.WINDOW_ROOF_ABAT_VENT = 8`）。 */
    const val ZONE_ROOF_ABAT_VENT = 8

    /** 四门车窗独立区域位（FL=16, FR=32, RL=256, RR=512）。 */
    val WINDOW_ZONES = intArrayOf(16, 32, 256, 512)

    private const val PER_WINDOW_STAGGER_MS = 65L
    private const val SUNROOF_MODE_STAGGER_MS = 420L

    private val main = Handler(Looper.getMainLooper())

    /** 与 [WINDOW_ZONES] 顺序一一对应的 Vfmisc 单窗百分比直控方法（FL / FR / RL / RR）。 */
    private val TARGET_APIS = arrayOf(
        "CB_Speech_TargetWinCtrlFrntLe",
        "CB_Speech_TargetWinCtrlFrntRi",
        "CB_Speech_TargetWinCtrlReLe",
        "CB_Speech_TargetWinCtrlReRi",
    )

    /** 当前点火电源状态是否处于熄火断电期（CMA CEM 可能锁止车机 CAN 升窗请求）。 */
    fun isIgnitionOffPowerLocked(ignitionState: Int?): Boolean = when (ignitionState) {
        AdaptapiSensors.IGNITION_INACTIVE,
        AdaptapiSensors.IGNITION_ABANDON,
        AdaptapiSensors.IGNITION_CONVENIENCE,
        -> true
        else -> false
    }

    /** 车机上是否解析得到车窗控制通道。 */
    fun isAvailable(): Boolean =
        (VehicleController.initialized && VehicleController.gatewayOrNull()?.isConnected() == true) ||
            EcarxSignals.vfmiscManager() != null

    /**
     * 设置四扇侧窗的开度百分比（不含天窗）。
     */
    fun setAllWindows(context: Context, percent: Int): Boolean {
        val p = percent.coerceIn(0, 100)
        Logx.event(
            LogTags.WINDOW,
            if (p == CLOSE_PERCENT) "关四侧窗" else if (p == OPEN_PERCENT) "四窗降半透气" else "设置四侧窗开度",
            "percent" to p,
        )
        if (writeSideWindows(p)) {
            Logx.i(LogTags.WINDOW, "四侧窗下发成功", "percent" to p)
            return true
        }
        Logx.w(LogTags.WINDOW, "四侧窗下发失败，800ms 后重试一次", "percent" to p)
        scheduleRetry("cardesk-window-retry") { writeSideWindows(p) }
        return false
    }

    /**
     * **一键全车关窗（四扇侧窗 + 天窗全关）**。
     */
    fun closeAllWindowsAndSunroof(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
        Logx.event(LogTags.WINDOW, "一键全关（四窗+天窗）")
        if (writeCloseAllAndSunroof()) {
            Logx.i(LogTags.WINDOW, "四窗+天窗全关下发成功")
            return true
        }
        Logx.w(LogTags.WINDOW, "四窗+天窗全关首次未确认，800ms 后重试一次")
        scheduleRetry("cardesk-close-all-retry") { writeCloseAllAndSunroof() }
        return false
    }

    /** 后台线程执行：**仅将 4 扇侧窗降一半（`50%`）通风**，绝不开启或触动天窗。 */
    fun ventFourSideWindowsHalfAsync(
        context: Context,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext ?: context
        Thread({
            val ok = runCatching { setAllWindows(appCtx, OPEN_PERCENT) }.getOrDefault(false)
            if (onResult != null) {
                main.post { runCatching { onResult(ok) } }
            }
        }, "cardesk-window-vent-half").apply { isDaemon = true }.start()
    }

    /** 后台线程执行：**一键关闭全部 4 扇侧窗与天窗（含滑开与翘起态）**。 */
    fun closeAllWindowsAndSunroofAsync(
        context: Context,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        val appCtx = context.applicationContext ?: context
        Thread({
            val ok = runCatching { closeAllWindowsAndSunroof(appCtx) }.getOrDefault(false)
            if (onResult != null) {
                main.post { runCatching { onResult(ok) } }
            }
        }, "cardesk-window-close-all").apply { isDaemon = true }.start()
    }

    /** 兼容入口：`closed = true` 时一并关闭四窗与天窗；`closed = false` 时仅四扇侧窗降半。 */
    fun setWindowsClosed(context: Context, closed: Boolean): Boolean =
        if (closed) closeAllWindowsAndSunroof(context) else setAllWindows(context, OPEN_PERCENT)

    fun setWindowsClosedAsync(
        context: Context,
        closed: Boolean,
        onResult: ((Boolean) -> Unit)? = null,
    ) {
        if (closed) {
            closeAllWindowsAndSunroofAsync(context, onResult)
        } else {
            ventFourSideWindowsHalfAsync(context, onResult)
        }
    }

    private fun scheduleRetry(threadName: String, action: () -> Boolean) {
        main.postDelayed({
            Thread({
                runCatching {
                    val ok = action()
                    Logx.i(LogTags.WINDOW, "车窗后台重试完成", "thread" to threadName, "ok" to ok)
                }.onFailure {
                    Logx.w(LogTags.WINDOW, "车窗重试线程异常", it)
                }
            }, threadName).apply { isDaemon = true }.start()
        }, 800L)
    }

    private fun writeSideWindows(percent: Int): Boolean {
        if (writeSideWindowsViaGateway(percent)) return true
        return writeSideWindowsViaVfmisc(percent)
    }

    private fun writeCloseAllAndSunroof(): Boolean {
        val gw = VehicleController.gatewayOrNull()
        if (gw is MockVehicleGateway) {
            gw.setWindowsOpen(false)
            gw.simSunroofOpen = false
            Logx.i(LogTags.WINDOW, "四窗+天窗全关已下发（模拟通道）")
            return true
        }
        // E03 实车核实：严禁使用无条件返回 true 但 MCU 不响应的组合码 zone=820/816，改为逐扇错峰下发四窗 + 错峰关闭天窗
        val sideOk = writeSideWindows(CLOSE_PERCENT)
        sleepQuietly(80L)
        val roofOk = writeCloseSunroofStaggered(gw)
        return sideOk || roofOk
    }

    /**
     * 错峰关闭天窗（避免 `zone=4` 与 `zone=8` 同毫秒写入同一 PA 属性 `0x8131` `CB_Speech_TargetRoofCtrl` 互相覆盖）：
     * 1. 先发 `ZONE_ROOF_TOP (4) -> 0f`（`CB_Speech_TargetRoofCtrl(1)` 关闭水平滑开）；
     * 2. 间隔 `420ms` 让 IPCP 完成首帧 CAN 投递后，仅在天窗未确认全关（`sunroofOpen() != false`）时补发 `ZONE_ROOF_ABAT_VENT (8) -> 0f`（`4` 关闭后翘透气）。
     */
    private fun writeCloseSunroofStaggered(gw: VehicleGateway?): Boolean {
        var slideSent = false
        if (gw != null && gw.isConnected()) {
            slideSent = runCatching {
                gw.writeCustomizeFunctionValue(BCM_FUNC_WINDOW_POS, ZONE_ROOF_TOP, 0f) ||
                    gw.setHvac(BCM_FUNC_WINDOW, ZONE_ROOF_TOP, 0)
            }.getOrDefault(false)
        }
        val manager = EcarxSignals.vfmiscManager()
        if (!slideSent && manager != null) {
            val slideRes = runCatching {
                manager.javaClass.getMethod("CB_Speech_TargetRoofCtrl", Integer.TYPE).invoke(manager, 1)
            }.getOrNull()
            slideSent = isPaApiSucceed(slideRes)
        }

        sleepQuietly(SUNROOF_MODE_STAGGER_MS)
        if (EcarxSignals.sunroofOpen() != false) {
            var tiltSent = false
            if (gw != null && gw.isConnected()) {
                tiltSent = runCatching {
                    gw.writeCustomizeFunctionValue(BCM_FUNC_WINDOW_POS, ZONE_ROOF_ABAT_VENT, 0f)
                }.getOrDefault(false)
            }
            if (!tiltSent && manager != null) {
                val tiltRes = runCatching {
                    manager.javaClass.getMethod("CB_Speech_TargetRoofCtrl", Integer.TYPE).invoke(manager, 4)
                }.getOrNull()
                tiltSent = isPaApiSucceed(tiltRes)
            }
            return slideSent || tiltSent
        }
        return slideSent
    }

    private fun writeSideWindowsViaGateway(percent: Int): Boolean {
        if (!VehicleController.initialized) return false
        val gw = VehicleController.gatewayOrNull() ?: return false
        if (gw is MockVehicleGateway) {
            gw.setWindowsOpen(percent > CLOSE_PERCENT)
            Logx.i(LogTags.WINDOW, "四侧窗指令已下发（模拟通道）", "percent" to percent)
            return true
        }
        if (!gw.isConnected()) return false
        var ok = 0
        WINDOW_ZONES.forEachIndexed { idx, zone ->
            if (idx > 0) sleepQuietly(PER_WINDOW_STAGGER_MS)
            val wrote = runCatching {
                gw.writeCustomizeFunctionValue(BCM_FUNC_WINDOW_POS, zone, percent.toFloat())
            }.getOrDefault(false)
            if (wrote) ok++
        }
        if (ok > 0) {
            Logx.i(
                LogTags.WINDOW,
                "四侧窗指令已通过 AdaptAPI 逐扇错峰下发",
                "channel" to gw.id,
                "percent" to percent,
                "okCount" to ok,
            )
            // 若部分窗口未确认，再用 Vfmisc 直连补齐一轮
            if (ok < WINDOW_ZONES.size) {
                writeSideWindowsViaVfmisc(percent)
            }
            return true
        }
        return false
    }

    private fun writeSideWindowsViaVfmisc(percent: Int): Boolean {
        val manager = EcarxSignals.vfmiscManager() ?: run {
            Logx.w(LogTags.WINDOW, "车窗通道不可用（AdaptAPI 与 VfmiscManager 均失败）", "percent" to percent)
            return false
        }
        var ok = 0
        TARGET_APIS.forEachIndexed { idx, api ->
            if (idx > 0) sleepQuietly(PER_WINDOW_STAGGER_MS)
            val result = runCatching {
                val method = manager.javaClass.getMethod(api, Int::class.javaPrimitiveType)
                method.invoke(manager, percent)
            }
            result.onSuccess { value ->
                if (isPaApiSucceed(value)) {
                    ok++
                } else {
                    Logx.w(LogTags.WINDOW, "车窗指令被拒绝", "api" to api, "percent" to percent, "result" to value)
                }
            }.onFailure { t ->
                Logx.w(LogTags.WINDOW, "车窗指令异常", t, "api" to api, "percent" to percent)
            }
        }
        if (ok > 0) {
            Logx.i(LogTags.WINDOW, "四侧窗指令已通过 VfmiscManager 逐扇下发", "percent" to percent, "okCount" to ok)
        }
        return ok > 0
    }

    private fun sleepQuietly(ms: Long) {
        if (ms <= 0L || Looper.myLooper() == Looper.getMainLooper()) return
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun isPaApiSucceed(result: Any?): Boolean {
        if (result == null) return false
        if (result is Enum<*>) {
            val name = result.name
            if (name == "SUCCEED") return true
            if (name.contains("FAIL") || name.contains("ERROR") ||
                name.contains("INVALID") || name.contains("NOT")
            ) return false
        }
        val text = result.toString()
        if (text.contains("SUCCEED") || text.contains("Succeed")) return true
        return !(text.contains("FAIL") || text.contains("Fail") || text.contains("ERROR"))
    }
}
