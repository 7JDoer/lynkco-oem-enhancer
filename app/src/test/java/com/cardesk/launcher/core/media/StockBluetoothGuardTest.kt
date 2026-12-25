package com.cardesk.launcher.core.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StockBluetoothGuardTest {

    @Test
    fun `proactive neutralization runs only when tainted and safe`() {
        assertTrue(
            StockBluetoothGuard.shouldProactivelyNeutralizeWecarflow(
                tainted = true,
                bluetoothAlreadyPlaying = false,
                wecarflowActivelyPlaying = false,
                wecarflowInForeground = false,
            ),
        )

        // 蓝牙已经在稳定播放时绝不干预
        assertFalse(
            StockBluetoothGuard.shouldProactivelyNeutralizeWecarflow(
                tainted = true,
                bluetoothAlreadyPlaying = true,
                wecarflowActivelyPlaying = false,
                wecarflowInForeground = false,
            ),
        )

        // 原车收音机 / 爱趣听正在播放时绝不强停
        assertFalse(
            StockBluetoothGuard.shouldProactivelyNeutralizeWecarflow(
                tainted = true,
                bluetoothAlreadyPlaying = false,
                wecarflowActivelyPlaying = true,
                wecarflowInForeground = false,
            ),
        )

        // 用户主动打开了原车「多媒体」前台界面时绝不强停
        assertFalse(
            StockBluetoothGuard.shouldProactivelyNeutralizeWecarflow(
                tainted = true,
                bluetoothAlreadyPlaying = false,
                wecarflowActivelyPlaying = false,
                wecarflowInForeground = true,
            ),
        )

        // 未失焦污染时零干预
        assertFalse(
            StockBluetoothGuard.shouldProactivelyNeutralizeWecarflow(
                tainted = false,
                bluetoothAlreadyPlaying = false,
                wecarflowActivelyPlaying = false,
                wecarflowInForeground = false,
            ),
        )
    }

    @Test
    fun `suspicious auto-pause catches 3ms wecarflow and 530ms focus loss pauses`() {
        // 3ms 原车 wecarflow BTMusicManager 抢断
        assertTrue(
            StockBluetoothGuard.isSuspiciousAutoPause(
                playDurationMs = 5L,
                userPauseRequested = false,
                sinceIntentionalPauseMs = 10_000L,
                bluetoothPreferred = true,
                sinceLastRecoveryMs = 20_000L,
            ),
        )

        // 530ms A2dpSinkStreamHandler AUDIOFOCUS_NONE 抢断
        assertTrue(
            StockBluetoothGuard.isSuspiciousAutoPause(
                playDurationMs = 530L,
                userPauseRequested = false,
                sinceIntentionalPauseMs = Long.MAX_VALUE,
                bluetoothPreferred = true,
                sinceLastRecoveryMs = Long.MAX_VALUE,
            ),
        )

        // 正常播放数秒后用户在手机上暂停：绝不误触发自愈
        assertFalse(
            StockBluetoothGuard.isSuspiciousAutoPause(
                playDurationMs = 2_400L,
                userPauseRequested = false,
                sinceIntentionalPauseMs = Long.MAX_VALUE,
                bluetoothPreferred = true,
                sinceLastRecoveryMs = Long.MAX_VALUE,
            ),
        )

        // 桌面/方控主动暂停：绝不触发自愈
        assertFalse(
            StockBluetoothGuard.isSuspiciousAutoPause(
                playDurationMs = 120L,
                userPauseRequested = true,
                sinceIntentionalPauseMs = 50L,
                bluetoothPreferred = true,
                sinceLastRecoveryMs = Long.MAX_VALUE,
            ),
        )

        // 8s 冷却期内不重复触发，防止死循环
        assertFalse(
            StockBluetoothGuard.isSuspiciousAutoPause(
                playDurationMs = 6L,
                userPauseRequested = false,
                sinceIntentionalPauseMs = Long.MAX_VALUE,
                bluetoothPreferred = true,
                sinceLastRecoveryMs = 3_000L,
            ),
        )
    }
}
