package com.cardesk.launcher.oem

import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2 系统级 4GB 内存后台减负与底栏开机秒出加速安全门禁单元测试：
 * 1. 验证默认推荐减负白名单严格锁定为经实车审计的 9 个包（含 360 前后端成对绑定），`com.ecarx.smartcloud` 默认不纳入；
 * 2. 验证核心系统、桌面自身、车控、导航、蓝牙、空调、360 环影、底栏组件 100% 受保护，永不允许被禁用；
 * 3. 验证系统组件状态判定、快照聚合与内存格式化；
 * 4. 验证底栏加速版本号阈值判定与行驶态（D/R 挡或车速 > 0）严禁重载 `CarSystemUI` 的行车安全红线。
 */
class OemSystemOptimizationTest {

    @Test
    fun `recommended whitelist has exact 9 audited packages and excludes smartcloud by default`() {
        val recommended = OemMemoryOptimizer.RECOMMENDED_PACKAGES
        assertEquals(9, recommended.size)
        // 360 前后端共生组件必须成对包含
        assertTrue(recommended.contains("com.qihoo360.vehiclesafe"))
        assertTrue(recommended.contains("ecarx.autosecure"))
        // 华为 HiCar 5 件套
        assertTrue(recommended.contains("com.huawei.dmsdpdevice"))
        assertTrue(recommended.contains("com.huawei.nearby"))
        assertTrue(recommended.contains("com.huawei.hisight"))
        assertTrue(recommended.contains("com.huawei.hiviewlite"))
        assertTrue(recommended.contains("com.ecarx.hmi"))
        // 无硬件人脸识别 + 32 位绘本
        assertTrue(recommended.contains("com.baidu.iov.faceos"))
        assertTrue(recommended.contains("com.ecarx.magicbook"))

        // 智能家居 + 原车天气二合一包必须处于独立可选扩展项，默认不冻结
        assertFalse(recommended.contains(OemMemoryOptimizer.PKG_SMARTCLOUD))
        val smartCloudSpec = OemMemoryOptimizer.ALL_SPECS.firstOrNull {
            it.packageName == OemMemoryOptimizer.PKG_SMARTCLOUD
        }
        assertTrue(smartCloudSpec != null && !smartCloudSpec.recommendedByDefault)
    }

    @Test
    fun `core system launcher vehicle nav and audio packages are strictly blocked from freezing`() {
        val coreProtected = listOf(
            "",
            "   ",
            "android",
            "ecarx.launcher3",
            "com.android.systemui",
            "com.android.bluetooth",
            "com.android.phone",
            "com.ecarx.systemui.plugin",
            "com.android.car",
            "com.ecarx.car",
            "com.autonavi.amapauto",
            "ecarx.naviservice",
            "com.ecarx.btphone",
            "com.ecarx.hvac",
            "com.ecarx.parking",
            "com.ecarx.settings",
            "ecarx.xsf.mediacenter",
            "com.ecarx.dim_interaction",
            "com.shihab.diplay.legacy",
            "cn.anc.aonicardv.lingke",
            "com.unknown.arbitrary.app",
        )
        for (pkg in coreProtected) {
            assertFalse("Package $pkg must never be allowed to freeze", OemMemoryOptimizer.isAllowedToFreeze(pkg))
        }
        for (spec in OemMemoryOptimizer.ALL_SPECS) {
            assertTrue(
                "Audited spec ${spec.packageName} should be allowed",
                OemMemoryOptimizer.isAllowedToFreeze(spec.packageName),
            )
        }
    }

    @Test
    fun `enabled state and snapshot aggregation reflect live frozen status`() {
        assertTrue(OemMemoryOptimizer.isEnabledStateFrozen(PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER))
        assertTrue(OemMemoryOptimizer.isEnabledStateFrozen(PackageManager.COMPONENT_ENABLED_STATE_DISABLED))
        assertFalse(OemMemoryOptimizer.isEnabledStateFrozen(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT))
        assertFalse(OemMemoryOptimizer.isEnabledStateFrozen(PackageManager.COMPONENT_ENABLED_STATE_ENABLED))

        val statuses = OemMemoryOptimizer.ALL_SPECS.map { spec ->
            OemMemoryOptimizer.TargetStatus(
                spec = spec,
                installed = true,
                frozen = spec.recommendedByDefault,
                running = false,
            )
        }
        val snap = OemMemoryOptimizer.MemorySnapshot(
            availBytes = 1610612736L, // 1.50 GB
            totalBytes = 3951369912L, // 3.68 GB
            lowMemory = false,
            lastFreedBytes = 419430400L, // 400 MB
            targets = statuses,
            recommendedPrefEnabled = false, // 即便本地配置被意外重置，只要系统真实处于冻结态就必须如实回显
            smartCloudPrefEnabled = false,
        )
        assertEquals(9, snap.recommendedInstalledCount)
        assertEquals(9, snap.recommendedFrozenCount)
        assertTrue(snap.isRecommendedActive)
        assertFalse(snap.isSmartCloudActive)
        assertEquals("1.50 GB", OemMemoryOptimizer.formatMemoryGb(snap.availBytes))
        assertEquals("400 MB", OemMemoryOptimizer.formatMemoryMb(snap.lastFreedBytes))
    }

    @Test
    fun `dock fastboot version detection and driving safety gate work accurately`() {
        // 原厂 /system 版本 versionCode = 99999999 不应误判为加速版已激活
        assertFalse(
            OemDockFastBootController.isFastBootVersion(
                versionCode = OemDockFastBootController.STOCK_VERSION_CODE,
                isUpdatedSysApp = false,
            ),
        )
        assertFalse(
            OemDockFastBootController.isFastBootVersion(
                versionCode = OemDockFastBootController.STOCK_VERSION_CODE,
                isUpdatedSysApp = true,
            ),
        )
        assertFalse(
            OemDockFastBootController.isFastBootVersion(
                versionCode = OemDockFastBootController.MIN_FASTBOOT_VERSION_CODE,
                isUpdatedSysApp = false,
            ),
        )
        assertTrue(
            OemDockFastBootController.isFastBootVersion(
                versionCode = OemDockFastBootController.MIN_FASTBOOT_VERSION_CODE,
                isUpdatedSysApp = true,
            ),
        )

        // 行车安全红线：D 挡、R 挡或车速 > 0 时严禁重载 CarSystemUI
        assertTrue(OemDockFastBootController.isSafeToReloadForGearAndSpeed("P", 0))
        assertTrue(OemDockFastBootController.isSafeToReloadForGearAndSpeed("N", 0))
        assertTrue(OemDockFastBootController.isSafeToReloadForGearAndSpeed("", 0))
        assertFalse(OemDockFastBootController.isSafeToReloadForGearAndSpeed("D", 0))
        assertFalse(OemDockFastBootController.isSafeToReloadForGearAndSpeed("d", 15))
        assertFalse(OemDockFastBootController.isSafeToReloadForGearAndSpeed("R", 0))
        assertFalse(OemDockFastBootController.isSafeToReloadForGearAndSpeed("P", 3))
    }
}
