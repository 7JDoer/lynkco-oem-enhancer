package com.cardesk.launcher.vehicle

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import java.util.concurrent.atomic.AtomicInteger

/**
 * 原车四门车窗与天窗协同控制器（领克 E03 `512` 字节码与实车云端日志 `e03-diag-20261224-193147` 核验）：
 *
 * 1. **为何禁用组合区域码 `zone=816` / `zone=820`（`CB_Speech_TargetWinCtrlAll` `0x813c`）**：
 *    - E03 `CarFunctionCustomizedValueImpl` 对 `zone=816/820` 调用 `CB_Speech_TargetWinCtrlAll`（`void`）后**无条件返回 `true`**，
 *      但 E03（`512`）MCU/CEM 固件并未桥接 `0x813c` 批量帧，导致原逻辑误判下发成功而跳过了单窗通道，四窗纹丝不动；
 *    - 实车验证 E03 真正驱动车窗电机的唯一可靠通路是**逐扇独立区域码 `16 / 32 / 256 / 512`**
 *      （底层映射 `CB_Speech_TargetWinCtrlFrntLe/FrntRi/ReLe/ReRi` `0x812d..0x8130`），每扇间隔 `65ms` 下发防 IPCP 粘包丢帧。
 * 2. **天窗玻璃（`zone=4`）与天窗遮光板/遮阳帘（`zone=8`）错峰接力联动**：
 *    - 逆向 E03 `ecarx.adaptapi.jar`（`CarFunctionCustomizedValueImpl`）与原厂语音车控 `GKAICarControl`（`VehicleV2Model.controlDormerCurtains`）证实：
 *      `zone=4 (WINDOW_ROOF_TOP) -> 0f` 映射 `CB_Speech_TargetRoofCtrl(1 = CLOSE_SUNROOF)`（关闭天窗滑轨及后翘）；
 *      `zone=8 (WINDOW_ROOF_ABAT_VENT) -> 0f` 映射 `CB_Speech_TargetRoofCtrl(4 = CLOSE_SUNCURT)`（**关闭天窗电动遮阳帘/遮光板**），两者共用同一 PA 属性 `0x8131`；
 *    - 若天窗玻璃已处于闭合态（`EcarxSignals.sunroofOpen() == false`），直接下发 `zone=8 -> 0f`（`CLOSE_SUNCURT=4`），遮光板零延迟即刻闭合；
 *    - 若天窗玻璃处于滑开或翘起态，先下发 `zone=4 -> 0f`（`CLOSE_SUNROOF=1`）让玻璃无中断闭合，后台监听 `sunroofOpen() == false` 到位后自动接力下发 `CLOSE_SUNCURT=4` 关闭遮光板。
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

    /** 天窗玻璃区域位（`IBcm.WINDOW_ROOF_TOP = 4`，`0f` 对应 `CLOSE_SUNROOF = 1`）。 */
    const val ZONE_ROOF_TOP = 4

    /** 天窗电动遮阳帘/遮光板区域位（E03 `IBcm.WINDOW_ROOF_ABAT_VENT = 8`，`0f` 对应 `CLOSE_SUNCURT = 4`）。 */
    const val ZONE_ROOF_SUNSHADE = 8
    const val ZONE_ROOF_ABAT_VENT = ZONE_ROOF_SUNSHADE

    private const val ROOF_CMD_CLOSE_SUNROOF = 1
    private const val ROOF_CMD_CLOSE_SUNSHADE = 4

    /** 四门车窗独立区域位（FL=16, FR=32, RL=256, RR=512）。 */
    val WINDOW_ZONES = intArrayOf(16, 32, 256, 512)

    private const val PER_WINDOW_STAGGER_MS = 65L
    private const val SUNROOF_MODE_STAGGER_MS = 520L
    private const val GLASS_CLOSE_POLL_MS = 550L
    private const val GLASS_CLOSE_MAX_POLLS = 14

    private val main = Handler(Looper.getMainLooper())
    private val sunshadeFollowupGen = AtomicInteger(0)

    /** 车窗/天窗电机最近一次动作后的预计带载窗口截止时刻（elapsedRealtime ms），供驻车哨兵避开 20A+ 电机瞬态压降。 */
    @Volatile
    private var windowMotorBusyUntilElapsedMs: Long = 0L

    private const val WINDOW_MOTOR_SETTLE_WINDOW_MS = 6_000L

    fun markWindowMotorActuated(nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()) {
        windowMotorBusyUntilElapsedMs = nowElapsedMs + WINDOW_MOTOR_SETTLE_WINDOW_MS
    }

    fun isWindowMotorSettling(nowElapsedMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean =
        nowElapsedMs < windowMotorBusyUntilElapsedMs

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
        markWindowMotorActuated()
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
     * **一键全车关窗（四扇侧窗 + 天窗 + 天窗遮光板全关）**。
     */
    fun closeAllWindowsAndSunroof(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
        markWindowMotorActuated()
        Logx.event(LogTags.WINDOW, "一键全关（四窗+天窗+遮光板）")
        if (writeCloseAllAndSunroof()) {
            Logx.i(LogTags.WINDOW, "四窗+天窗+遮光板全关下发成功")
            return true
        }
        Logx.w(LogTags.WINDOW, "四窗+天窗+遮光板全关首次未确认，800ms 后重试一次")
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
            Logx.i(LogTags.WINDOW, "四窗+天窗+遮光板全关已下发（模拟通道）")
            return true
        }
        // E03 实车核实：严禁使用无条件返回 true 但 MCU 不响应的组合码 zone=820/816，改为逐扇错峰下发四窗 + 联动关闭天窗与遮光板
        val sideOk = writeSideWindows(CLOSE_PERCENT)
        sleepQuietly(80L)
        val roofOk = writeCloseSunroofAndSunshade(gw)
        return sideOk || roofOk
    }

    /**
     * 关闭天窗玻璃与电动遮光板（遮阳帘）：
     * - 天窗玻璃已关闭（`sunroofOpen() == false`）时：直接发送 `ZONE_ROOF_SUNSHADE (8) -> 0f`（`CLOSE_SUNCURT = 4`），遮光板立即合拢；
     * - 天窗玻璃处于开启态（`sunroofOpen() == true`）时：先发送 `ZONE_ROOF_TOP (4) -> 0f`（`CLOSE_SUNROOF = 1`）闭合玻璃，
     *   后台轮询待玻璃完全锁止后自动接力发送 `CLOSE_SUNCURT = 4` 关闭遮光板，防止共用 `0x8131` 信号中途互相覆盖；
     * - 天窗状态未知（`null`）时：先发 `CLOSE_SUNROOF = 1`，错峰 `520ms` 后若未检出玻璃运动中则补发 `CLOSE_SUNCURT = 4`。
     */
    private fun writeCloseSunroofAndSunshade(gw: VehicleGateway?): Boolean {
        val gen = sunshadeFollowupGen.incrementAndGet()
        val glassOpen = EcarxSignals.sunroofOpen()
        if (glassOpen == false) {
            val shadeOk = sendCloseSunshade(gw)
            Logx.i(LogTags.WINDOW, "天窗玻璃已闭合，直接下发关闭遮光板指令", "ok" to shadeOk)
            return shadeOk
        }
        val glassOk = sendCloseSunroofGlass(gw)
        if (glassOpen == true) {
            Logx.i(LogTags.WINDOW, "天窗玻璃开启中，已下发关天窗并排队玻璃闭合后自动关闭遮光板", "glassOk" to glassOk)
            scheduleSunshadeCloseAfterGlassLatch(gen)
            return glassOk
        }
        // glassOpen == null：错峰 520ms 后复核一次，若转为玻璃开启中则走接力等待，否则直接补发关闭遮光板
        sleepQuietly(SUNROOF_MODE_STAGGER_MS)
        if (gen != sunshadeFollowupGen.get()) return glassOk
        if (EcarxSignals.sunroofOpen() == true) {
            scheduleSunshadeCloseAfterGlassLatch(gen)
            return glassOk
        }
        val shadeOk = sendCloseSunshade(gw)
        return glassOk || shadeOk
    }

    private fun sendCloseSunroofGlass(gw: VehicleGateway?): Boolean {
        var sent = false
        if (gw != null && gw.isConnected()) {
            sent = runCatching {
                gw.writeCustomizeFunctionValue(BCM_FUNC_WINDOW_POS, ZONE_ROOF_TOP, 0f) ||
                    gw.setHvac(BCM_FUNC_WINDOW, ZONE_ROOF_TOP, 0)
            }.getOrDefault(false)
        }
        if (!sent) {
            val manager = EcarxSignals.vfmiscManager()
            if (manager != null) {
                val res = runCatching {
                    manager.javaClass.getMethod("CB_Speech_TargetRoofCtrl", Integer.TYPE)
                        .invoke(manager, ROOF_CMD_CLOSE_SUNROOF)
                }.getOrNull()
                sent = isPaApiSucceed(res)
            }
        }
        return sent
    }

    private fun sendCloseSunshade(gw: VehicleGateway?): Boolean {
        var sent = false
        if (gw != null && gw.isConnected()) {
            sent = runCatching {
                gw.writeCustomizeFunctionValue(BCM_FUNC_WINDOW_POS, ZONE_ROOF_SUNSHADE, 0f)
            }.getOrDefault(false)
        }
        if (!sent) {
            val manager = EcarxSignals.vfmiscManager()
            if (manager != null) {
                val res = runCatching {
                    manager.javaClass.getMethod("CB_Speech_TargetRoofCtrl", Integer.TYPE)
                        .invoke(manager, ROOF_CMD_CLOSE_SUNSHADE)
                }.getOrNull()
                sent = isPaApiSucceed(res)
            }
        }
        return sent
    }

    private fun scheduleSunshadeCloseAfterGlassLatch(gen: Int) {
        Thread({
            runCatching {
                var closedDetected = false
                for (step in 1..GLASS_CLOSE_MAX_POLLS) {
                    sleepQuietly(GLASS_CLOSE_POLL_MS)
                    if (gen != sunshadeFollowupGen.get()) return@Thread
                    if (EcarxSignals.sunroofOpen() == false) {
                        closedDetected = true
                        break
                    }
                }
                if (gen != sunshadeFollowupGen.get()) return@Thread
                sleepQuietly(180L)
                val ok = sendCloseSunshade(VehicleController.gatewayOrNull())
                Logx.i(
                    LogTags.WINDOW,
                    "天窗闭合接力：已补发关闭遮光板指令",
                    "glassClosedDetected" to closedDetected,
                    "ok" to ok,
                )
            }.onFailure {
                Logx.w(LogTags.WINDOW, "天窗闭合后接力关闭遮光板异常", it)
            }
        }, "cardesk-sunshade-relay").apply { isDaemon = true }.start()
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
