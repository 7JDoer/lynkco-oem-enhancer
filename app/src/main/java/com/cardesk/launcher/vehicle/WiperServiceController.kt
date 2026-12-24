package com.cardesk.launcher.vehicle

import android.os.Handler
import android.os.Looper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 领克 03（E03 `512`）雨刮维修位置控制器（洗车 / 暴雪立雨刮一键切换）。
 *
 * 字节码逆向核验（`ecarx.adaptapi.jar` `IVehicle` & `CarFunctionValueImpl`）：
 * - 功能号：`SETTING_FUNC_WINDSCREEN_SERVICE_POSITION = 537657600` (`0x200C0100`)；
 * - 读取：`getPA_WWC_ServicePos()` -> `0 = 关闭(复位)`、`1 = 开启(抬起至前挡维修位)`；
 * - 写入：`setFunctionValue(0x200C0100, 0|1)` -> `ECarXCarVfmiscManager.CB_WWC_ServicePos(0|1)`；
 * - 实车核验：`PA_WWC_ServicePos{availability = Active}`。
 */
object WiperServiceController {

    const val FUNC_WIPER_SERVICE_POS = 0x200C0100 // 537657600

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var mockEnabled: Boolean = false

    /** 读取当前雨刮维修模式状态（`true` = 已抬起，`false` = 已关闭，`null` = 暂不可读）。 */
    fun readEnabled(): Boolean? {
        val gw = VehicleController.gatewayOrNull()
        if (gw is MockVehicleGateway) {
            return mockEnabled
        }
        if (gw != null && gw.isConnected()) {
            val v = runCatching {
                gw.readFunction(FUNC_WIPER_SERVICE_POS)
                    ?: gw.readValue(FUNC_WIPER_SERVICE_POS, 1)
                    ?: gw.readValue(FUNC_WIPER_SERVICE_POS, 0)
            }.getOrNull()
            if (v == 1) return true
            if (v == 0) return false
        }
        val vfmisc = EcarxSignals.vfmiscManager()
        if (vfmisc != null) {
            val pa = runCatching {
                vfmisc.javaClass.getMethod("getPA_WWC_ServicePos").invoke(vfmisc)
            }.getOrNull()
            val data = runCatching {
                (pa?.javaClass?.getMethod("getData")?.invoke(pa) as? Number)?.toInt()
            }.getOrNull()
            if (data == 1) return true
            if (data == 0) return false
        }
        return null
    }

    /** 后台异步切换或设定雨刮维修位置，并在主线程回调 `(ok, targetEnabled)`。 */
    fun setEnabledAsync(targetEnabled: Boolean, onResult: (Boolean, Boolean) -> Unit) {
        Thread({
            val ok = runCatching { writeBlocking(targetEnabled) }
                .onFailure { Logx.w(LogTags.VEHICLE, "切换雨刮维修模式异常", it) }
                .getOrDefault(false)
            val confirmed = if (ok) (readEnabled() ?: targetEnabled) else (readEnabled() ?: !targetEnabled)
            mainHandler.post {
                runCatching { onResult(ok, confirmed) }
            }
        }, "cardesk-wiper-service").apply { isDaemon = true }.start()
    }

    internal fun writeBlocking(enabled: Boolean): Boolean {
        val targetVal = if (enabled) 1 else 0
        val gw = VehicleController.gatewayOrNull()
        if (gw is MockVehicleGateway) {
            mockEnabled = enabled
            return true
        }
        if (gw != null && gw.isConnected()) {
            val wrote = runCatching {
                gw.writeFunction(FUNC_WIPER_SERVICE_POS, targetVal) ||
                    gw.setHvac(FUNC_WIPER_SERVICE_POS, 1, targetVal) ||
                    gw.setHvac(FUNC_WIPER_SERVICE_POS, 0, targetVal)
            }.getOrDefault(false)
            if (wrote) {
                Logx.i(LogTags.VEHICLE, "雨刮维修模式已通过 AdaptAPI 下发", "enabled" to enabled)
                return true
            }
        }
        val vfmisc = EcarxSignals.vfmiscManager() ?: return false
        val res = runCatching {
            vfmisc.javaClass.getMethod("CB_WWC_ServicePos", Integer.TYPE).invoke(vfmisc, targetVal)
        }.getOrNull() ?: return false
        val ok = res.toString().contains("SUCCEED", ignoreCase = true)
        Logx.i(LogTags.VEHICLE, "雨刮维修模式已通过 Vfmisc 下发", "enabled" to enabled, "result" to res, "ok" to ok)
        return ok
    }
}
