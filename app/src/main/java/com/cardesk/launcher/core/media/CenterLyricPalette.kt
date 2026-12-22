package com.cardesk.launcher.core.media

import com.cardesk.launcher.oem.widgets.OemColorTheme
import com.cardesk.launcher.oem.widgets.OemThemeConfig

/**
 * 首页中央大字歌词的高对比主题协调配色（白底托影 + 跟随 4 套主题的高亮度强调色）。
 */
object CenterLyricPalette {

    /** 已唱到 / 当前句的逐字高亮色：跟随当前主题，但固定使用面向壁纸的高亮度柔和色相，避免暗沉或突兀撞色。 */
    val ACTIVE: Int
        get() = when (OemThemeConfig.theme) {
            OemColorTheme.COBALT -> 0xFF8AB8FF.toInt()
            OemColorTheme.EMBER -> 0xFFFF9B6A.toInt()
            OemColorTheme.WARM -> 0xFFFFD37A.toInt()
            OemColorTheme.MUSE -> 0xFFC7B8FF.toInt()
            OemColorTheme.VOLT -> 0xFF69F899.toInt()
        }

    /** 当前句还没唱到的部分（纯白）。 */
    const val INACTIVE: Int = 0xFFFFFFFF.toInt()

    /** 相邻衬句（上一句 / 下一句）的柔白。 */
    const val NEAR: Int = 0xFFEAF6F1.toInt()

    /** 更远衬句的柔白（当前布局未使用，保留给更长布局）。 */
    const val FAR: Int = 0xFFD6E7E0.toInt()

    /** 正文阴影色（约 60% 黑），用来把白 / 绿字从浅色壁纸上「托」出来。 */
    const val SHADOW_COLOR: Int = 0x99000000.toInt()

    /** 正文阴影模糊半径（设计 px）。 */
    const val SHADOW_RADIUS: Float = 8f

    /** 正文阴影向下偏移（设计 px），模拟自然光从上方来。 */
    const val SHADOW_DY: Float = 2f

    /**
     * 设置页预览条的**固定深色底板**。
     *
     * 预览条不能跟着主题底板走：日间主题的 `Skin.surface` 是半透明白，
     * 白字 / 柔白字压上去等于白底白字；夜间虽然能看，但颜色仍会随主题漂。
     * 这里用一块不透明的近黑底，观感对齐桌面夜间壁纸，
     * 白 / 绿字在日夜两种主题下都有足够对比度。
     *
     * 只给预览条用，不影响桌面壁纸和桌面歌词的实际绘制。
     */
    const val PREVIEW_BACKDROP: Int = 0xFF12171E.toInt()

    /** 预览条描边色（固定 20% 白，压在深色底板上仍有轮廓）。 */
    const val PREVIEW_STROKE: Int = 0x33FFFFFF.toInt()

    /**
     * 衬句字号档 → 固定颜色。
     *
     * 当前句不走这里：它要按擦除比例分「已唱 / 未唱」两色，
     * 见 [ACTIVE] 与 [INACTIVE]。
     */
    fun colorOf(tier: Int): Int = when (tier) {
        LyricSizeTier.MAIN -> ACTIVE
        LyricSizeTier.NEAR -> NEAR
        else -> FAR
    }
}
