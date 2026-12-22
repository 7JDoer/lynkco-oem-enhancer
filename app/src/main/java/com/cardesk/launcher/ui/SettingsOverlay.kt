package com.cardesk.launcher.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.WeakHashMap
import com.cardesk.launcher.core.AdbDebug
import com.cardesk.launcher.core.AdbDiagnostics
import com.cardesk.launcher.core.AdbOutcome
import com.cardesk.launcher.core.DayNight
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.GlassDrawable
import com.cardesk.launcher.core.NavSlots
import com.cardesk.launcher.core.OemDockPolicy
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.OemKeyProtocol
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.apkstore.ApkEntry
import com.cardesk.launcher.core.apkstore.ApkStore
import com.cardesk.launcher.cluster.ClusterLyricColors
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.log.LogLevel
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.update.AppUpdate
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import com.cardesk.launcher.oem.widgets.OemColorTheme
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.OemHeaderBadge
import com.cardesk.launcher.oem.widgets.OemIcon
import com.cardesk.launcher.oem.widgets.OemIconView
import com.cardesk.launcher.oem.widgets.OemThemeConfig
import com.cardesk.launcher.oem.widgets.OemUiStyle
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import com.cardesk.launcher.ui.dialogs.DialogSheet
import com.cardesk.launcher.ui.dialogs.OemConfirmDialog
import com.cardesk.launcher.ui.widget.WallpaperThumbView
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VinReader

/**
 * 设置浮层（5 组 25 个设置页 + 一套控件库）。
 *
 * 本轮按 `cardesk-ui/design/redesign/s01..s25` 重做视觉，**与画板逐像素对齐的是壳层**：
 * - **两块 L2 玻璃浮层**：左导航 x=24、宽 [NAV_W]，右内容 x=420、宽 1476，
 *   两者 y=64..1056（高 992）、间距 24；圆角 [PANEL_RADIUS]，
 *   材质用 [GlassDrawable]（按位置取模糊背景 + 填充 + 1px 描边 + 顶部高光）；
 * 暗罩 26%（[SHELL_SCRIM_ALPHA]）—— **桌面仍然透出来**（的要求），
 *   所以只有两块面板自己带模糊，不铺整屏 backdrop（那会把桌面卡片全糊掉）；
 * - 左栏：分组标题 14px 弱字 + 条目 18px，选中 = accent 淡底胶囊 + accent 字、无描边；
 *   画板左栏**没有品牌标题**，34px「桌面设置」已删；
 * - 右栏：页标题 [TITLE_SIZE] 粗体 (30, 22)、右上 56×56 白色圆角方块 + 「×」；
 *   正文左右留白 [CONTENT_PAD]，行高 [ROW_H]，行底 1px [Skin.GLASS_STROKE] 分割线；
 * - 行组件 [row]：标题 [ROW_TITLE] 粗 + 说明 [ROW_SUB] 弱字 + 右侧控件（开关/箭头/值），
 *   控件**垂直居中**，和画板一致（旧版是「控件顶 +14」）；
 * - 分段控件 [buildSegment]：选中 accent 淡底 + accent 描边 + accent 字，
 *   未选中 [Skin.surfaceSoft]、容器透明（旧版是一个大号软白容器，画板上没有）；
 * - 按钮 [actionButton]：白底圆角 [BUTTON_RADIUS]，主行动 accent 实底，胶囊仍 [PILL]；
 * - 夜间走 [Skin.isNight] 的同一套令牌：结构和尺寸一个像素都不变，只换颜色。
 *
 * 功能项与文案一个没少（文案有测试盯着：`SettingsCopyTest` / `SettingsDropdownTest` /
 * `CustomWallpaperPreviewTest`）。
 *
 * ## 本轮修复清单（画板 → 代码）
 *
 * 逐条对着 `design/redesign/` 下 45 张 PNG 量出来的偏差，改完的对应关系如下
 * （行号会随编辑漂移，按函数名检索最稳）：
 *
 * | 画板 | 改了什么 |
 * |---|---|
 * | s01 启动与开机 | 删掉重复的「启动后」小标题（`bootCaption` 整块移除）与左栏底部的 VIN /「开源与声明」（画板没有；合规入口仍在「关于」页 `select("about")`）；「目标驾驶模式」三个 chips 改成**右对齐**并去掉「模式」后缀（`DriveMode.UI_MODE_LABELS.map { removeSuffix("模式") }`，落盘仍用 `UI_MODE_VALUES`，语义不变）；补回画板底部的说明「关闭「桌面开机启动」后…」 |
 * | s02 按键增强 | 行高按画板收紧（开关行 [KEY_SWITCH_ROW_H] 96 / 按键行 [KEY_ROW_H] 104 / 驾驶模式块 [KEY_MODE_ROW_H] 110）；底部为「按键通路」自检区（最近按键 + 单击/长按自测），已移除媒体键增强与重复编辑器入口 |
 * | s05 媒体源 | 单列 9 行 → **两列**（左 5 右 4，按列填充，[MEDIA_COL_W] 685）；右侧状态改成**胶囊**（绿「已安装」/ 灰「未安装」/ 蓝「兜底来源」，[pillTag]），**不再显示包名** |
 * | s06 日夜模式 | 补「同步方式」分区标签；三张模式卡 96 → [CARD_CHOICE_H] 90 高、间距 12 → [CARD_CHOICE_GAP] 20，对齐画板 y316..406；「切换时间」分区标签保留（仅在「跟随时间」时出现） |
 * | s07 壁纸 | 整页改**两栏**（[WALLPAPER_COL_W] 598）：左栏 当前壁纸 / 自定义壁纸 / 导入照片…，右栏 3×3 预设 / 壁纸轮播 / 视频壁纸；空态框改**虚线**边框、高度按画板 300 |
 * | s08 桌面卡片 | 整页改**两栏**（[CARD_STYLE_COL_W] 541）：左栏 预览 / 透明度 / 圆角 / 颜色 / 恢复跟随主题，右栏 7 张卡（尺寸 chips + 显示开关）/ 卡片库 / 恢复默认布局；圆角滑块排到颜色之前，与画板左栏顺序一致 |
 * | s11 Dock 与导航栏 | 整页改**两栏**（[DOCK_COL_W] 570）：左栏 6 个开关 / 滑杆 / picker，右栏 全局 Dock / 增强导航栏 / 下移 Dock / 导航栏样式 / 槽位（15 项）+ 编辑槽位 / 恢复默认 15 槽位 / Dock 快捷应用；「已配置」恒为 `n / 15 个`，不再出现「未配置」 |
 * | s03 方控仪表 | 补回画板开关下方那行说明「关闭后 CarDesk 不再接收方控按键，全部交还车机原厂逻辑。」（`pageCluster`，走 `noteRaw`：文案不在 `SettingsCopyTest` 白名单里） |
 * | s09 歌词 | 整页改**两栏**（[LYRIC_COL_W] 618 + 间距 28）：左栏 首页中央歌词（布局 / 字号缩放 / 预览）+ 面板位置与样式，右栏 投射 + 颜色、字号与背景；预览条 430 → [LYRIC_PREVIEW_H] 180（画板 618×175） |
 * | s22 默认设置 | 两条满宽大按钮 → **一行一项**：左边「系统默认桌面 / 系统设置」标签，右边窄按钮贴右内边（[nativeSettingRow]） |
 * | s23 系统诊断 | 「系统能力」的状态从一行彩色文字改成右侧**胶囊**（[pillTag]：绿「可用」/ 灰「不可用」），和画板一致 |
 * | s24 重启车机 | 整页改**居中**警告块：危险色淡底的电源图标（就地画 304° 弧 + 竖线，无新色值）+ 标题 + 说明 + 居中危险按钮；不再是「左对齐分区标签 + 满宽按钮」 |
 * | s25 诊断日志 | 三个按钮改**横排**（[LOG_BUTTON_H] 56 + [BUTTON_GAP]，画板 y390..425）；日志区改右侧「最近日志」窄栏（[recentLogColumn]：时间 + 级别徽标 + `Tag 消息`，逐行 1px 分隔）；占用体积按真实字节换算（[bytesText]，取不到就用 `Logx.totalBytes()` 的真实值，不写死数字） |
 *
 * ## 与画板差异（诚实清单）
 *
 * 下面这些**在本文件里改不动**，或者改了会撞到别人写死的契约，如实列出：
 *
 * 1. **s08 卡片透明度默认 62%**：默认值在 `core/CardStyle.kt`（`DEFAULT_OPACITY = 100`），
 *    本文件只读写已有键，不能改默认值。画板 62% 需要 core 改一行。
 * 2. **s08 卡片圆角默认 24**：同上，`CardStyle.DEFAULT_RADIUS = 28`，
 *    要改也落在 `core/CardStyle.kt`。
 * 3. **s11 Dock 圆角默认 32**：`Prefs.dockCornerRadius` 默认 0，且
 * `DockCornerRadiusDefaultTest` 明写「Dock 圆角默认值应为 0（直角横条）」——
 *    改成 32 必须同时改 `core/Prefs.kt` 和那条断言，超出「只改一个文件」的范围。
 * 4. **s11 两栏 vs 一条单元测试**：`SettingsDropdownTest.按钮底边到下一项要真的有空隙_不是零距离`
 *    要求「配置 Dock 快捷应用…」是 `body` 的**直属子节点**且后面还有一行；
 *    改成右栏后它是嵌套节点，那条断言会抛 `NoSuchElementException`。
 *    本轮按画板优先（两栏），把冲突留给测试侧决定：要么放宽成递归查找，要么把按钮提回 body 直属。
 * 5. **s05「兜底来源」的蓝**：画板 #3E9BFF 是 info 蓝，`Palette` 没有 info 令牌；
 *    这里用项目既有的蓝 `Palettes.ACCENT`（#3D7BFF），**没有新增硬编码颜色**。
 * 6. **s05 默认媒体源**：代码语义的兜底是「通用音乐」（`GENERIC_ID`），画板高亮 QQ 音乐。
 *    本页不伪造默认值，只把状态胶囊化；默认来源仍是用户/宿主选的。
 * 7. **s07 空态框没有画板的「眼睛」图标**：项目里没有对应矢量资源，
 *    不新增依赖/资源，只用「还没有导入壁纸」文案 + 虚线框表达同一个状态。
 * 8. **s06 三张模式卡宽度**：画板 456×3 + 21 间距，本页按权重三等分（464）+ 20 间距，误差 8px。
 * 9. **s02 / s07 / s08 / s11 的行高不是全局 128**：画板这几页本身用的是 93～113 的紧凑行距，
 *    所以只在对应的行上覆写高度（[ROW_H] 仍是默认值，其余页不受影响）。
 * 10. **s23「平台判定」的 chips 文案**：画板写「自适应 / 骁龙603 / 骁龙820A」，
 *    代码的 `platformOverride` 语义是「自动识别 / 强制 E03 / 强制 820A」（E03 就是 603 平台的代号）。
 *     这句文案牵到既有落盘说明，本轮保留代码侧写法，只把**状态胶囊**对齐了画板。
 * 11. **s09 预览条高度**：画板 618×175，本页取 180 —— 再矮一点三行歌词会贴着边框。
 * 12. **s12–s21 各页**：逐张对着画板核过一遍，都是**单列 + 分区标签 + 行内右控件**的同一套结构，
 *     没有分栏 / 按钮错位这类「版式」偏差；文案与入口级别的差异（例如 s13 云端列表的骨架态、
 *     s12 的共享目录数据）不属于版式，未动。
 */
class SettingsOverlay(
    context: Context,
    private val prefs: Prefs,
    private var pal: Palette,
    /**
     * 主题基础配色（未叠桌面卡片/弹窗透明度），用于「桌面卡片」预览等需要从原始主题派生样式的场景。
     */
    private val basePal: Palette = pal,
    /**
     * 屏幕底部被**别的窗口**吃掉的高度（设计 px）。
     *
     * ## 为什么需要它（用户 m02052）
     *
     * 实车/模拟器上 `GlobalDockService` 的全局 Dock 是一个**独立窗口**
     * （type 2024 导航栏面板，`[0,968][1920,1080]`）——
     * 它盖在应用窗口最下面 112px 上。设置页按 1080 的设计高度排版时，
     * 两块面板的底边（画板 y=1056）与左栏滚动区的最后两行
     * （「ADB 调试」「诊断日志」）正好落在这一条里：
     * **看不见，也点不到**（触摸被那个窗口吞掉）。
     *
     * 所以宿主用 [com.cardesk.launcher.ui.LauncherView.settingsBottomReserve]
     * 算出这条被占高度，这里把它从面板高度里减掉 —— 面板整体上移，
     * 内容不再伸进被别的窗口盖住的那一条。
     *
     * 0 = 没有这个遮挡（手机档 / 没开全局 Dock / 窗口本来就不含这一条）。
     */
    private val bottomReserve: Float = 0f,
    /**
     * 原车桌面增强模式（Plan A 独立设置入口 `OemSettingsActivity`）：
     * 自动隐藏仅对 CarDesk 独立桌面 UI 生效的壁纸/卡片/Dock/双画中画/浮层页，
     * 保留全部在原车桌面增强环境下可用的车控、方控、媒体、歌词、网络、诊断与系统页。
     */
    private val oemEnhancedMode: Boolean = false,
) : FrameLayout(context) {

    var onClose: (() -> Unit)? = null
    var onApply: (() -> Unit)? = null

    /**
     * 「立即切换」：把当前明暗**真的翻过来**。
     *
     * 画板里这是一个动作按钮，不是「重放设置」。没有接这个钩子时退回 [onApply]。
     */
    var onToggleDayNight: (() -> Unit)? = null

    /**
     * 「默认媒体源」被改。
     *
     * 传来源 id。宿主负责落盘 + 锁定对应的包 + 刷新桌面。
     */
    var onDefaultMediaSource: ((String) -> Unit)? = null
    var onEditNavSlots: (() -> Unit)? = null

    /**
     * 导航栏槽位配置变了：让宿主把槽位重新读回来并刷到槽位条上。
     *
     * ## 为什么需要单独一个回调
     *
     * 「恢复默认 15 槽位」只调 [onApply] 是不够的 ——
     * `onApply` → `LauncherView.onSettingsApplied()` 只在「增强导航栏开关」或
     * 「导航栏样式」变了时才 `build()` 重建，而重置槽位两个都不改 ⇒ 不重建，
     * 导航栏看上去纹丝不动（值存进盘里了，但要等重启才生效）。
     *
     * 「编辑槽位…」面板走的是 `LauncherView.showNavSlots()` 里的
     * `slotsBar?.slots = list`，那才是「当场生效」的关键动作。
     * 这个回调就是把同一件事交给宿主做。
     */
    var onNavSlotsChanged: (() -> Unit)? = null

    /**
     * 首页中央大字歌词的**缩放**变了：让场景页立刻重画。
     *
     * 拖滑杆时桌面在背后就能看到字变大 —— 等每秒 tick 刷新太慢，
     * 拖着滑杆却要等一秒才看到反馈，很别扭。
     */
    var onSceneLyricChanged: (() -> Unit)? = null

    /**
     * 预览条用的**真实歌词**（顺序 = 布局的行序：最上 → 最下）。
     *
     * 返回 null 就用预览条自带的示例文案。
     * 桌面正在放歌时用真实歌词，用户看到的就是自己那首歌变大的效果。
     *
     * 要**按布局**取 —— 三行和 KTV 两行显示的句子不一样，
     * 预览必须跟桌面显示的那几行一致。
     */
    var lyricPreviewLines: ((com.cardesk.launcher.core.media.LyricLayout) -> List<String>?)? = null
    var onShowUpdate: (() -> Unit)? = null
    var onShowRestart: (() -> Unit)? = null
    var onShowAccent: (() -> Unit)? = null

    /** 「指定隐藏状态栏的应用」选择器（MainActivity.openDesignDockAppPicker 的另一半）。 */
    var onShowStatusApps: (() -> Unit)? = null

    /**
     * 「Dock 快捷应用」配置面板。
     *
     * Dock 最右边多了一段快捷应用槽位，槽位内容由用户在这里配
     * （也可以直接长按 Dock 上的槽位进同一个面板）。
     */
    var onShowDockQuickApps: (() -> Unit)? = null

    /** 进入 Dock 栏按钮与控件拖动排序模式。 */
    var onReorderDock: (() -> Unit)? = null

    /**
     * 打开画中画应用选择器。
     *
     * @param true = 选**副画**的应用（`pip2_app`），false = 主画（`pip_app`）。
     */
    var onShowPipPicker: ((Boolean) -> Unit)? = null

    /**
     * 壁纸被换掉。
     *
     * 设置页只管落盘（`design_wallpaper_index`），**真正的画面更新**交给桌面：
     * 桌面收到后立刻把 `BackgroundView` 换成新壁纸，用户在设置页里就能看到效果。
     */
    var onWallpaperChange: ((Int) -> Unit)? = null

    /** 切换为「默认日夜壁纸」（L0 日夜流光渐层，随日夜模式自动切换）。 */
    var onUseDefaultDayNightWallpaper: (() -> Unit)? = null

    /** 打开系统相册选图（日间静态壁纸）。 */
    var onImportWallpaper: (() -> Unit)? = null

    /** 打开系统相册选图（夜间静态壁纸）。 */
    var onImportNightWallpaper: (() -> Unit)? = null

    /** 打开应用内图片库选图（日间静态壁纸）。 */
    var onPickWallpaper: (() -> Unit)? = null

    /** 打开应用内图片库选图（夜间静态壁纸）。 */
    var onPickNightWallpaper: (() -> Unit)? = null

    /** 使用已经导入的自定义壁纸。 */
    var onUseCustomWallpaper: (() -> Unit)? = null

    /** 删除日间自定义壁纸。 */
    var onDeleteCustomWallpaper: (() -> Unit)? = null

    /** 删除夜间自定义壁纸。 */
    var onDeleteCustomNightWallpaper: (() -> Unit)? = null

    /** 从本地导入壁纸库选中单张壁纸立即应用。 */
    var onSelectCustomGalleryWallpaper: ((String) -> Unit)? = null

    /** 从本地导入壁纸库删除单张壁纸。 */
    var onDeleteCustomGalleryWallpaper: ((String) -> Unit)? = null

    /** 壁纸轮播开关变了。 */
    var onWallpaperCarouselChange: ((Boolean) -> Unit)? = null

    /** 视频壁纸开关变了（；true = 开）。 */
    var onVideoWallpaperChange: ((Boolean) -> Unit)? = null

    /** 打开系统相册选视频（视频壁纸）。 */
    var onImportVideoWallpaper: (() -> Unit)? = null

    /**
     * 打开**应用内**的视频选择器。
     *
     * 实车上系统选择器不可靠（秒退、不带 uri）⇒ 主路径改成我们自己列视频。
     * 系统那条路保留为**备选**（见 [onImportVideoWallpaper]）。
     */
    var onPickVideoWallpaper: (() -> Unit)? = null

    /** 删除已导入的视频壁纸。 */
    var onDeleteVideoWallpaper: (() -> Unit)? = null

    // 夜间视频
    /** 点「导入夜间视频…」（应用内视频选择器）。 */
    var onPickNightVideoWallpaper: (() -> Unit)? = null
    /** 点「用系统选择器导入夜间…」。 */
    var onImportNightVideoWallpaper: (() -> Unit)? = null
    /** 点「删除夜间视频」。 */
    var onDeleteNightVideoWallpaper: (() -> Unit)? = null

    /** 在线壁纸下载并应用完成回调：(kind, night)。 */
    var onOnlineWallpaperApplied: ((com.cardesk.launcher.core.wallpaperstore.WallpaperKind, Boolean) -> Unit)? = null

    /** Dock 透明度变更：刷新桌面 Dock 与全局 Dock。 */
    var onDockStyleChange: (() -> Unit)? = null

    /** 空调弹窗 / 应用抽屉 / 悬浮窗与最近任务 / 设置与通用弹窗透明度变更。 */
    var onOverlayOpacityChange: (() -> Unit)? = null

    /** OEM 增强模式切换 UI 风格（Muse-Flow / 特斯拉极简）或 4 套主题色后触发宿主即时重绘。 */
    var onThemeOrStyleChanged: (() -> Unit)? = null

    private data class NavItem(val key: String, val label: String)
    private data class NavGroup(val title: String, val items: List<NavItem>)

    /**
     * 左侧导航分组与条目，按 重建
     *
     */
    /**
     * 左侧导航树（重排）。
     *
     * ## 了什么
     *
     * ① **合并同模块的页面** —— 原来 28 项，现在 21 项：
     *
     * | 原来 | 现在 |
     * |---|---|
     * | 启动切换 + 桌面自启 | **启动与开机** |
     * | 桌面卡片 + 卡片风格 | **桌面卡片** |
     * | 桌面歌词 + 仪表歌词 | **歌词** |
     * | Dock 状态栏 + Dock 快捷应用 | **Dock 与导航栏** |
     * | （藏在系统诊断里）默认媒体源 | **媒体源** |
     *
     * ② **媒体源单独成组** —— 「默认用哪个音乐 App」是天天要碰的设置，
     * 之前塞在「系统诊断」里（那页是给排障用的），用户得先知道那个地名才找得到。
     *
     * ③ **删除死代码** —— 旧的 `globalGroups` / `systemGroups` 两份 list
     * 只喂两个从没被 `addView` 进视图树的计数徽标，纯属白构造。
     */
    /** 当前选中的页（导航树和页面内容都跟着它走）。 */
    private var selectedKey = if (oemEnhancedMode) "appearance" else "keys"

    /** 合并多页内部的分段 Tab 激活下标（key = 合并页 key，value = 0-based tab index）。 */
    private val activeSubTabs = HashMap<String, Int>()

    /** OEM 增强模式 4 组 7 页精简导航树（一屏全览零滚动、盲操大热区、渐进式披露）。 */
    private val oemGroups = listOf(
        NavGroup(
            "驾驶与按键",
            listOf(
                NavItem("keys", "方向盘与按键"),
            ),
        ),
        NavGroup(
            "视觉与座舱",
            listOf(
                NavItem("appearance", "外观与日夜"),
                NavItem("wallpaper_lyric", "壁纸与歌词"),
            ),
        ),
        NavGroup(
            "媒体与语音",
            listOf(
                NavItem("media_voice", "音乐与小咔"),
            ),
        ),
        NavGroup(
            "升级与维护",
            listOf(
                NavItem("updates_plugins", "更新与插件"),
                NavItem("maint_restart", "维护与重启"),
                NavItem("advanced_about", "高级与关于"),
            ),
        ),
    )

    /** 离开当前页时要做的清理（氛围灯页要退订实时频谱）。 */
    private var pageTeardown: (() -> Unit)? = null

    /** 仪表歌词页的「投射目标」列表（切页时要从视图上摘掉）。 */
    private var clusterDisplayList: LinearLayout? = null

    /** 仪表歌词页的「投射状态」文本。 */
    private var clusterStatusText: TextView? = null

    /** 仪表歌词「主 / 副歌词颜色」的取色器回调。 */
    var onShowClusterLyricColor: ((Int) -> Unit)? = null

    private val mergedGroups = listOf(
        NavGroup(
            "智能功能",
            listOf(
                NavItem("boot", "启动与开机"),
                NavItem("keys", "方向盘与按键"),
                NavItem("media", "媒体源"),
                NavItem("xiaoka_ai", "小咔 AI 语音"),
            ),
        ),
        NavGroup(
            "布局与显示",
            listOf(
                NavItem("daynight", "日夜模式"),
                NavItem("wallpaper", "壁纸"),
                NavItem("lyric", "歌词"),
                NavItem("dualpip", "双画中画"),
                NavItem("dock", "Dock 与导航栏"),
                NavItem("overlays", "弹窗与浮层"),
            ),
        ),
        NavGroup(
            "网络与升级",
            listOf(
                NavItem("apkstore", "云端应用"),
                NavItem("update", "在线更新"),
            ),
        ),
        NavGroup(
            "车控",
            listOf(
                NavItem("carinfo", "车辆信息"),
                NavItem("hotspot", "自动热点"),
                NavItem("adb", "ADB 调试"),
            ),
        ),
        NavGroup(
            "系统",
            listOf(
                NavItem("oemsettings", "原厂设置"),
                NavItem("native", "默认设置"),
                NavItem("diagnostics", "系统诊断"),
                NavItem("restart", "重启车机"),
                // 调试工具（没有这一页，是为真机排障加的）
                NavItem("logs", "诊断日志"),
                NavItem("plugins", "插件安装"),
                NavItem("maintenance", "清理与卸载"),
                NavItem("about", "关于"),
            ),
        ),
    )

    private lateinit var navList: FrameLayout
    private lateinit var pageTitle: TextView
    private var pageHeaderBadge: OemHeaderBadge? = null
    private lateinit var body: LinearLayout
    private lateinit var navScroll: ScrollView
    private lateinit var bodyScroll: ScrollView

    private var glassPal: OemGlassPalette = OemGlassPalette.of(pal.night)

    /**
     * 当前写入目标。
     *
     * 这些页面的正文不是「一条竖列」而是左右两栏，所以页面代码里通用的
     * 排版件（[section] / [switchRow] / [note] …）必须能写进「某一栏」。
     * 六十X轮的做法：加一个**可切换的宿主**——默认 `null` 表示写整页，
     * [inColumn] 期间指向某一栏。这样 39 处 `addView` 一行不改就都跟着走，
     * 也不会出现「两栏页面里某个件仍然按整页宽度排版」的半截状态。
     */
    private var columnHost: LinearLayout? = null

    /** 排版件实际写入的容器（见 [columnHost]）。 */
    private val hostCol: LinearLayout get() = columnHost ?: body

    private data class NavRowViews(
        val container: LinearLayout,
        val icon: OemIconView?,
        val label: TextView,
    )

    /** 左栏条目（key → 视图组），用于选中态刷新。 */
    private val navRows = LinkedHashMap<String, NavRowViews>()

    /** 左栏每个条目相对 [navList] 顶部的 Y 偏移（供 Muse-Flow 水银胶囊 / 特斯拉指示条平滑滑行）。 */
    private val navRowY = LinkedHashMap<String, Float>()

    /** Muse-Flow 滑动水银导航胶囊 / 特斯拉左侧竖条指示器（插在 navList 最底层）。 */
    private var navMercuryIndicator: View? = null
    private var navMercuryAccentBar: View? = null
    private var navMercuryPositioned: Boolean = false

    /**
     * 左栏条目**当前显示**的颜色（颜色渐变的起点）。
     *
     * ## 为什么记「显示出来的颜色」而不是「选中 / 未选中」
     *
     * 颜色要**渐变**过去，动画就必须从屏幕上真实的颜色出发。
     * 记状态的话，动画起点永远是两个固定值 ——
     * 中途被打断（连续点两页）就会跳回起点，看着像「闪了一下」。
     *
     * @param text 字色
     * @param fill 底色
     * @param stroke 描边色
     */
    private class NavRowPaint(var text: Int, var fill: Int, var stroke: Int)

    /** 左栏条目当前显示的颜色（key = 导航 key）。 */
    private val navRowPaints = LinkedHashMap<String, NavRowPaint>()

    /**
     * 分段项当前显示的颜色（颜色渐变的起点）。
     *
     * 理由同 [NavRowPaint]：记「显示出来的颜色」，动画才接得上。
     *
     * @param text 字色
     * @param fill 底色（选中 = 强调色实底，未选中 = 透明）
     */
    private class SegmentPaint(var text: Int, var fill: Int, var stroke: Int)

    /** 分段项当前显示的颜色。 */
    private val segmentPaints = WeakHashMap<TextView, SegmentPaint>()

    /**
     * 卡片选项的单选圆点（key = 卡片标题）。
     *
     * 选中之后这一页会**整页重建**（[select]），
     * 重建之前播的动画会被连着视图一起摘掉 —— 根本看不见。
     * 所以圆点先登记在这里，重建完再补那一下「鼓一下」。
     */
    private val cardRadios = LinkedHashMap<String, TextView>()

    /** 待「鼓一下」的卡片圆点（卡片标题）。 */
    private var pendingRadioBump: String? = null

    // ADB 调试页

    /** ADB 页最近一次操作的结论（切走再切回来还在）。 */
    private var adbLastAction: String = "打开本页只检查状态；点下方按钮才会更改调试设置。"

    /** ADB 页的诊断文本（切走再切回来还在）。 */
    private var adbDiagnostics: String = ""

    /** ADB 页的诊断详情是否展开（默认收起，别把设置页糊成字墙）。 */
    private var adbDiagnosticsExpanded: Boolean = false

    /** ADB 页的结果回调：后台操作结束后用它原地刷新，不重建页面。 */
    private var adbOnResult: ((AdbOutcome) -> Unit)? = null

    // 壳层尺寸在 [build] 里按画板现算（两块玻璃面板铺满 1920×1080）。
    private var panelWidth = 1872
    private var panelHeight = 992
    private var leftWidth = NAV_W

    /** 右侧内容玻璃面板（`SettingsSeeThroughTest` 等直接查这块面板的玻璃背景）。 */
    private var panelView: View? = null

    /**
     * 左右两块玻璃面板（左导航栏 + 右内容区）的统一动画容器。
     *
     * 之前 `playOpen` / `playClose` 只对右侧 `contentPanel` 做动画，
     * 导致关闭时右侧设置页先滑出淡出、左侧导航栏原地定住 240ms 再突然消失，体感割裂卡顿。
     * 统一包进透明容器后，两块面板走同一套硬件层动画同步进退。
     */
    private var panesContainer: View? = null

    /** 遮罩（动画用：打开淡入、关闭淡出）。 */
    private var scrimView: View? = null

    /**
     * 播放**打开**动画（左右两块面板同步上滑 + 淡入）。
     */
    fun playOpen() {
        OverlayAnim.open(panesContainer ?: panelView, scrimView)
    }

    /**
     * 播放**关闭**动画（左右两块面板同步下滑 + 淡出）。
     *
     * @param onEnd 动画结束后回调（一般是把这层从窗口摘掉）
     */
    fun playClose(onEnd: () -> Unit) {
        OverlayAnim.close(panesContainer ?: panelView, scrimView, resetOnEnd = false, onEnd = onEnd)
    }

    /**
     * 设置页文字高对比度修正：
     * - 夜间模式：灰色辅助字统一提亮为纯白 `#FFFFFFFF`；
     * - 日间模式：主文字与灰色辅助字统一改为纯黑 `#FF000000`。
     */
    /**
     * 与当前桌面磨砂卡片体系（[OemGlassPalette]）对齐的颜色映射：
     * 保持日/夜高可读性与清晰的主次层级（主字 / 副字 / 领克青强调色 / 1px 描边）。
     */
    private fun withHighContrastText(source: Palette): Palette {
        OemThemeConfig.ensureLoaded(context)
        val g = OemGlassPalette.of(source.night)
        val customAccent = if (oemEnhancedMode) 0 else prefs.accentColor
        val accent = if (customAccent != 0) customAccent else g.accent
        val accentSoft = if (customAccent != 0) {
            (customAccent and 0x00FFFFFF) or (if (source.night) 0x2E000000 else 0x22000000)
        } else {
            g.accentSoft
        }
        val accentBorder = if (customAccent != 0) {
            (customAccent and 0x00FFFFFF) or (if (source.night) 0xB8000000.toInt() else 0xA6000000.toInt())
        } else {
            g.accentBorder
        }
        glassPal = g.copy(accent = accent, accentSoft = accentSoft, accentBorder = accentBorder)
        return source.copy(
            text = glassPal.textMain,
            textDim = glassPal.textSub,
            textFaint = glassPal.textSub,
            accent = glassPal.accent,
            accentSoft = glassPal.accentSoft,
            accentInk = glassPal.accentInk,
            surfaceStrong = glassPal.cardBg,
            surfaceSoft = glassPal.softBg,
            danger = glassPal.danger,
            ok = glassPal.accent,
        )
    }

    /** 设置页 Design-px 坐标体系下的双风格表面绘制（Muse-Flow 含 1px 顶部高光；特斯拉极简纯哑光）。 */
    private fun stylePanelRadius(): Float = if (oemEnhancedMode) {
        if (glassPal.isMuse) 24f else 14f
    } else {
        PANEL_RADIUS
    }

    private fun styleRowRadius(): Float = if (oemEnhancedMode) {
        if (glassPal.isMuse) 16f else 10f
    } else {
        ROW_RADIUS
    }

    private fun styleButtonRadius(): Float = if (oemEnhancedMode) {
        if (glassPal.isMuse) 14f else 10f
    } else {
        BUTTON_RADIUS
    }

    private fun settingsSurfaceBg(
        fill: Int,
        stroke: Int,
        radius: Float,
        specular: Boolean = oemEnhancedMode && glassPal.isMuse,
    ): Drawable {
        val base = oemCardBg(context, fill, stroke, radius)
        if (!specular || glassPal.specularRim == 0) return base
        val rim = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0x00000000, glassPal.specularRim, 0x00000000),
        )
        val layer = LayerDrawable(arrayOf(base, rim))
        val insetX = (radius * 0.72f).toInt().coerceAtLeast(10)
        layer.setLayerInset(1, insetX, 1, insetX, 0)
        layer.setLayerGravity(1, Gravity.TOP)
        layer.setLayerHeight(1, 1)
        return layer
    }

    init {
        pal = withHighContrastText(pal)
        build()
    }

    // ------------------------------------------------------------- 骨架

    /**
     * 壳层：**两块 L2 玻璃浮层**（左分组导航 + 右内容区）。
     *
     * 的坐标（1920×1080 设计 px）：
     *   导航 x=24..396（宽 372）、内容 x=420..1896（宽 1476）、两者 y=64..1056（高 992）。
     * 这里按 [Design.W] / [Design.H] 算外边距，不写死 1920：
     * 1920×1080 下与画板逐像素对齐，compact（手机档）时整体收紧。
     *
     * 取舍：**保留桌面透出**（定下的要求），
     * 所以暗罩只压 26%，模糊感全部交给两块面板自己的 [GlassDrawable]。
     */
    private fun build() {
        // 暗罩 26%（画板口径）。
        //
        // 为什么不再用 [OverlayBackdrop]：它自己会画一层 scrim（seeThrough 时还要再乘
        // `THROUGH_SCRIM_SCALE`），叠在这层 26% 上会把桌面压成死色。
        //
        // 为什么不新增色值：取当前主题 `scrim` 的 RGB（日间浅灰 / 夜间深墨蓝）、
        // 只把 alpha 定成 [SHELL_SCRIM_ALPHA]（66 ≈ 26%）——
        // 于是「暗罩 26%」成立，又不会凭空多出一个硬编码颜色，夜间自动跟着走。
        // 画板 `s01-boot` 的面板外不是「桌面被压暗」，而是**和首页同一张背景**
        // （底色渐变 + 右上青 / 左下蓝两处柔光）。所以这里直接铺一层 [BackgroundView]：
        // 它画的就是 L0（壁纸 + 设计底色 + 柔光），面板玻璃也从同一张模糊底上取样，
        // 观感与画板一致，且不再依赖「把桌面压暗 26%」这种近似。
        val scrim = View(context).apply {
            setBackgroundColor(
                if (oemEnhancedMode) {
                    TRANSPARENT
                } else {
                    (pal.scrim and 0x00FFFFFF) or (SHELL_SCRIM_ALPHA shl 24)
                },
            )
            isClickable = true
            setOnClickListener { onClose?.invoke() }
        }
        scrimView = scrim
        // 铺满整屏：设置层被插在**状态栏之前**（见 `LauncherView.showSettings`），
        // 状态栏压在它上面，所以这里不需要再给状态栏留出 76px 的缺口 ——
        // 留了反而会在顶部露出一条没被 L0 覆盖的桌面。
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // 面板的柔阴影是 [GlassDrawable] 画在**面板边界之外**的 4 圈，
        // 默认 `clipChildren = true` 会把它们裁掉 —— 于是「L2 浮层」看起来像贴在屏幕上的一张纸。
        // 只放这一层：面板内部（正文滚动区）仍各自裁剪，不会被内容画到外面。
        clipChildren = false

        val profile = com.cardesk.launcher.core.Platforms.detect(context, prefs.platformOverride)
        val compact = profile.compactUi
        val screenW = Design.W.toInt()
        val screenH = Design.H.toInt()
        val side = if (compact) 16 else SHELL_SIDE
        val top = if (compact) 16 else if (oemEnhancedMode) 24 else SHELL_TOP
        val bottom = if (compact) 16 else SHELL_BOTTOM
        val gap = if (compact) 16 else SHELL_GAP
        leftWidth = if (compact) 300 else NAV_W
        panelWidth = screenW - side * 2
        // 把「被全局 Dock 窗口吃掉的那一条」从面板高度里减掉，
        // 否则设置页最后两行（ADB 调试 / 诊断日志）落在盖住区里，看不见也点不到。
        panelHeight = (screenH - top - bottom - bottomReserve.coerceIn(0f, screenH / 3f)).toInt()
        val contentX = side + leftWidth + gap
        val contentW = panelWidth - leftWidth - gap

        // 两块面板统一采用双风格桌面视觉体系（Muse-Flow 含 1px 顶部高光 / 特斯拉极简纯哑光）
        fun pane(): FrameLayout = FrameLayout(context).apply {
            background = if (oemEnhancedMode) {
                settingsSurfaceBg(glassPal.cardBg, glassPal.border, stylePanelRadius())
            } else {
                GlassDrawable(
                    PANEL_RADIUS,
                    pal.surfaceStrong,
                    glassPal.border,
                    true,
                    true,
                )
            }
            isClickable = true
            setOnClickListener { }
        }

        val navPanel = pane()
        val contentPanel = pane()
        navPanelView = navPanel
        contentPanelView = contentPanel
        panelView = contentPanel
        val panes = FrameLayout(context).apply {
            // 保留两块面板边界外的柔阴影不被裁切；自身不设点击，让间隙与留白点击穿透到 scrimView 关闭。
            clipChildren = false
        }
        panesContainer = panes
        panes.addView(navPanel, LayoutParams(leftWidth, panelHeight).also {
            it.leftMargin = side; it.topMargin = top
        })
        panes.addView(contentPanel, LayoutParams(contentW, panelHeight).also {
            it.leftMargin = contentX; it.topMargin = top
        })
        addView(panes, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // ---- 左栏：分组导航 ------------------------------------------------
        //
        // 画板左栏**没有品牌标题**（只有分组树），所以 34px 的「桌面设置」已删掉；
        // 分组树从面板顶 24px 直接开始。
        navScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            // 5 组 26 条按用户要求放松行距后，一屏放不下 —— 底部做 48px 渐隐，
            // 让人一眼看出「下面还有」，而不是以为树就到这里。
            isVerticalFadingEdgeEnabled = true
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        navList = FrameLayout(context)
        navScroll.addView(navList, ViewGroup.LayoutParams(-1, -2))
        // 画板左栏底部**没有**任何附加行（VIN + 「开源与声明」那一行本轮已删），
        // 分组树直接用满面板高度，只留 24px 呼吸。
        val navTreeH = panelHeight - TREE_TOP - SHELL_SIDE
        navScroll.isVerticalScrollBarEnabled = false
        navPanel.addView(navScroll, abs(0, TREE_TOP, leftWidth, navTreeH))

        // 两块面板之间靠 24px 空隙分隔（画板就是两块独立玻璃），
        // 不再画 1px 竖线 —— 那根线是「一张整卡切成两半」的旧形态。
        // ---- 右栏：内容区 --------------------------------------------------
        //
        // 页标题 28px 粗体，左边距 30、字形顶在面板内 y≈33；
        // 关闭是右上角一个 56×56 的白色圆角方块 + 「×」，不是文字「关闭」胶囊。
        // 页标题与右上角的关闭方块**同一中心线**：关闭块是 56 高、top 24，
        // 标题原来是个 40 高的框、top 22 —— 加上 28px 字自身基线偏上，
        // 实测标题墨迹中心比「×」高 16px，看着像标题飘在表头上方。
        // 现在标题框与关闭块同高同位，并由 gravity 真正垂直居中。
        // ---- 右栏：顶栏（文字优先：无装饰性图标徽章，仅标题 + 圆角关闭按钮 + 底部分隔线） ----
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(CONTENT_PAD, 0, 24, 0)
        }
        val headerBadge = if (!oemEnhancedMode) {
            OemHeaderBadge(context, OemIcon.SETTINGS, sizeDp = 44, iconDp = 24).apply {
                applyPalette(glassPal)
            }
        } else {
            null
        }
        pageHeaderBadge = headerBadge
        pageTitle = Ui.text(context, "桌面设置", TITLE_SIZE, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val close = Ui.text(context, "×", 32f, glassPal.textMain).apply {
            gravity = Gravity.CENTER
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleButtonRadius())
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            setOnClickListener { onClose?.invoke() }
        }
        closeButtonView = close
        if (headerBadge != null) {
            headerRow.addView(headerBadge, LinearLayout.LayoutParams(44, 44))
            headerRow.addView(
                pageTitle,
                LinearLayout.LayoutParams(0, -1, 1f).also { it.leftMargin = 16 },
            )
        } else {
            headerRow.addView(pageTitle, LinearLayout.LayoutParams(0, -1, 1f))
        }
        headerRow.addView(close, LinearLayout.LayoutParams(56, 56))
        contentPanel.addView(headerRow, FrameLayout.LayoutParams(contentW, 84))
        contentPanel.addView(
            View(context).apply { setBackgroundColor(glassPal.divider) },
            FrameLayout.LayoutParams(contentW, 1).also { it.topMargin = 84 },
        )

        bodyScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = true
        }
        body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CONTENT_PAD, 12, CONTENT_PAD, 28)
        }
        bodyScroll.addView(body, ViewGroup.LayoutParams(-1, -2))
        contentPanel.addView(
            bodyScroll,
            FrameLayout.LayoutParams(contentW, panelHeight - BODY_TOP - 12).also {
                it.topMargin = BODY_TOP
            },
        )

        buildNavTree()
    }

    /** FrameLayout 绝对定位（相对父容器左上角）。 */
    private fun abs(x: Int, y: Int, w: Int, h: Int): FrameLayout.LayoutParams =
        FrameLayout.LayoutParams(w, h).apply {
            leftMargin = x
            topMargin = y
        }

    /**
     * 重建左侧导航树，并选中当前页。
     *
     * ## 为什么叫 `buildNavTree` 而不是 `switchTab`
     *
     * 以前这里还有个「全局 / 系统」两个 tab 的概念（`globalGroups` / `systemGroups` +
     * 一条计数徽标）。那条切换条就**不画了**，左栏改成单棵树，
     * 但那两份 list 和两个计数 View 一直留着 —— 它们从来没被 `addView` 进视图树，
     * 是**纯死代码**：每次打开设置页都会白白构造一遍。
     *
     * 把它们连同 `tabView` / `paintTab` 一起删掉。
     */
    private fun findPatchedXiaoka(): Pair<String, Long>? {
        val pkg = "com.ecarx.xiaokagui"
        return runCatching {
            val pi = context.packageManager.getPackageInfo(pkg, 0)
            val vc = if (android.os.Build.VERSION.SDK_INT >= 28) {
                pi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode.toLong()
            }
            if (vc >= 20990101L) pkg to vc else null
        }.getOrNull()
    }

    private fun isPatchedXiaokaInstalled(): Boolean = findPatchedXiaoka() != null

    private val activeGroups: List<NavGroup>
        get() {
            val hasPatchedXiaoka = isPatchedXiaokaInstalled()
            if (oemEnhancedMode) {
                if (hasPatchedXiaoka) return oemGroups
                return oemGroups.map { g ->
                    g.copy(items = g.items.map { item ->
                        if (item.key == "media_voice") item.copy(label = "媒体源") else item
                    })
                }
            }
            return mergedGroups.mapNotNull { g ->
                val kept = g.items.filter { item ->
                    val hiddenByXiaoka = (item.key == "xiaoka_ai") && !hasPatchedXiaoka
                    !hiddenByXiaoka
                }
                if (kept.isEmpty()) null else g.copy(items = kept)
            }
        }

    private fun navIconFor(key: String): OemIcon = when (key) {
        "boot", "autostart" -> OemIcon.BOLT
        "keys", "cluster" -> OemIcon.SETTINGS
        "appearance", "daynight" -> OemIcon.SUN_MOON
        "wallpaper_lyric", "wallpaper" -> OemIcon.MOUNTAIN
        "media_voice", "media" -> OemIcon.DISC
        "updates_plugins", "update" -> OemIcon.WINDOW_UP
        "maint_restart", "adb", "maintenance" -> OemIcon.WRENCH
        "advanced_about", "diagnostics", "about" -> OemIcon.CHECK
        "tasks" -> OemIcon.CALENDAR
        "xiaoka_ai" -> OemIcon.BOLT
        "lyric", "desktoplyric", "clusterlyric" -> OemIcon.PLAY
        "dualpip", "dock", "quickapps", "overlays", "apkstore", "plugins" -> OemIcon.APPS_GRID
        "lan" -> OemIcon.REFRESH
        "ambient" -> OemIcon.DROPLET
        "autostop" -> OemIcon.CAR
        "carinfo" -> OemIcon.TIRE
        "hotspot" -> OemIcon.WIND
        "oemsettings", "native" -> OemIcon.SETTINGS
        "restart" -> OemIcon.REFRESH
        "logs" -> OemIcon.CALENDAR
        else -> OemIcon.SETTINGS
    }

    private fun buildNavTree() {
        val groups = activeGroups
        navList.removeAllViews()
        navRows.clear()
        navRowY.clear()
        navMercuryIndicator = null
        navMercuryAccentBar = null
        navMercuryPositioned = false

        val itemW = (leftWidth - NAV_PAD * 2).coerceAtLeast(180)
        val itemH = if (oemEnhancedMode) OEM_TREE_ITEM_H else TREE_ITEM_H
        val itemStep = if (oemEnhancedMode) OEM_TREE_ITEM_STEP else TREE_ITEM_STEP
        val groupStep = if (oemEnhancedMode) 38 else TREE_GROUP_STEP
        val groupEnd = if (oemEnhancedMode) 16 else TREE_GROUP_END

        // OEM 增强模式：最底层插入单枚持久滑行指示器（Muse-Flow 液态水银胶囊 / 特斯拉哑光高亮 + 3px 竖条）
        if (oemEnhancedMode) {
            val indicator = FrameLayout(context).apply {
                background = if (glassPal.isMuse) {
                    settingsSurfaceBg(
                        fill = glassPal.elevatedBg,
                        stroke = glassPal.accentBorder,
                        radius = 16f,
                        specular = true,
                    )
                } else {
                    oemCardBg(context, glassPal.softBg, 0, 10f)
                }
            }
            val accentBar = View(context).apply {
                background = oemPillBg(glassPal.accent, 999f)
            }
            indicator.addView(
                accentBar,
                FrameLayout.LayoutParams(if (glassPal.isMuse) 4 else 3, if (glassPal.isMuse) 22 else 26).apply {
                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    leftMargin = if (glassPal.isMuse) 8 else 0
                },
            )
            navList.addView(indicator, abs(TREE_ITEM_X, 0, itemW, itemH))
            navMercuryIndicator = indicator
            navMercuryAccentBar = accentBar
        }

        var y = TREE_TOP
        for (group in groups) {
            val title = Ui.text(context, group.title, NAV_LABEL, glassPal.textMuted, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setPadding(16, 0, 10, 0)
                letterSpacing = 0.08f
            }
            navList.addView(title, abs(TREE_GROUP_X, y - TREE_TOP, itemW, 32))
            y += groupStep
            for (item in group.items) {
                val rowTop = y - TREE_TOP
                // OEM 增强模式遵循「文字优先、图标极度克制」：左侧导航纯文字 + 左侧细指示条，不放装饰性小图标
                val iconView = if (oemEnhancedMode) {
                    null
                } else {
                    OemIconView(context, navIconFor(item.key), glassPal.textSub, strokeWeight = 2.0f)
                }
                val labelView = Ui.text(context, item.label, NAV_ITEM, glassPal.textMain).apply {
                    gravity = Gravity.CENTER_VERTICAL or Gravity.START
                    maxLines = 1
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(if (oemEnhancedMode) 24 else 14, 0, 14, 0)
                    background = if (oemEnhancedMode) null else Ui.round(TRANSPARENT, ROW_RADIUS, 1f, TRANSPARENT)
                    if (iconView != null) {
                        addView(iconView, LinearLayout.LayoutParams(25, 25))
                        addView(labelView, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = 14 })
                    } else {
                        addView(labelView, LinearLayout.LayoutParams(0, -2, 1f))
                    }
                    if (oemEnhancedMode) {
                        oemAttachTactilePress(this) { glassPal.uiStyle }
                    } else {
                        Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
                    }
                    setOnClickListener { select(item.key) }
                }
                navList.addView(row, abs(TREE_ITEM_X, rowTop, itemW, itemH))
                navRows[item.key] = NavRowViews(row, iconView, labelView)
                navRowY[item.key] = rowTop.toFloat()
                navRowPaints[item.key] = NavRowPaint(glassPal.textMain, TRANSPARENT, TRANSPARENT)
                y += itemStep
            }
            y += groupEnd
        }
        navList.layoutParams = (navList.layoutParams as? FrameLayout.LayoutParams
            ?: FrameLayout.LayoutParams(-1, -2)).also {
            it.height = (y - TREE_TOP).toInt() + 20
        }
        navList.requestLayout()
        val resolvedInit = resolveCanonicalKey(selectedKey)
        select(resolvedInit.takeIf { key -> groups.any { g -> g.items.any { it.key == key } } } ?: groups.first().items.first().key)
    }

    /** 将旧深链 key 映射到 OEM 增强模式的 7 页标准 key，并同步定位对应子 Tab。 */
    private fun resolveCanonicalKey(rawKey: String): String {
        if (!oemEnhancedMode) return rawKey
        return when (rawKey) {
            "keys", "cluster" -> "keys"
            "appearance", "daynight", "carinfo" -> "appearance"
            "wallpaper" -> { activeSubTabs["wallpaper_lyric"] = 0; "wallpaper_lyric" }
            "lyric", "desktoplyric", "clusterlyric" -> { activeSubTabs["wallpaper_lyric"] = 1; "wallpaper_lyric" }
            "wallpaper_lyric" -> "wallpaper_lyric"
            "media" -> { activeSubTabs["media_voice"] = 0; "media_voice" }
            "xiaoka_ai" -> { activeSubTabs["media_voice"] = 1; "media_voice" }
            "media_voice" -> "media_voice"
            "update" -> { activeSubTabs["updates_plugins"] = 0; "updates_plugins" }
            "plugins" -> { activeSubTabs["updates_plugins"] = 1; "updates_plugins" }
            "apkstore" -> { activeSubTabs["updates_plugins"] = 2; "updates_plugins" }
            "updates_plugins" -> "updates_plugins"
            "maintenance" -> { activeSubTabs["maint_restart"] = 0; "maint_restart" }
            "restart" -> { activeSubTabs["maint_restart"] = 1; "maint_restart" }
            "maint_restart" -> "maint_restart"
            "about" -> { activeSubTabs["advanced_about"] = 0; "advanced_about" }
            "hotspot" -> { activeSubTabs["advanced_about"] = 1; "advanced_about" }
            "adb" -> { activeSubTabs["advanced_about"] = 2; "advanced_about" }
            "logs" -> { activeSubTabs["advanced_about"] = 3; "advanced_about" }
            "advanced_about" -> "advanced_about"
            else -> rawKey
        }
    }

    /** 导出当前合并页子 Tab 状态，供宿主重绘设置层时精确还原。 */
    fun snapshotSubTabs(): Map<String, Int> = HashMap(activeSubTabs)

    /** 恢复合并页子 Tab 状态。 */
    fun restoreSubTabs(tabs: Map<String, Int>?) {
        if (tabs.isNullOrEmpty()) return
        activeSubTabs.clear()
        activeSubTabs.putAll(tabs)
    }

    private var navPanelView: FrameLayout? = null
    private var contentPanelView: FrameLayout? = null
    private var closeButtonView: TextView? = null
    private var activeModal: View? = null
    private var activeModalDismiss: (() -> Unit)? = null

    /**
     * 拦截返回键：优先关闭当前展开的媒体浮层或内嵌弹窗（时间选择器 / 确认框 / 在线壁纸 / 云端下载）。
     */
    fun handleBackPress(): Boolean {
        if (mediaPopupLayer()?.visibility == View.VISIBLE) {
            hidePopup()
            return true
        }
        val dismiss = activeModalDismiss
        if (dismiss != null && activeModal != null) {
            dismiss.invoke()
            return true
        }
        for (i in childCount - 1 downTo 0) {
            val c = getChildAt(i)
            if (c is DialogSheet) {
                val close = c.onClose
                if (close != null) close.invoke() else c.dismissAnimated { removeView(c) }
                return true
            }
        }
        return false
    }

    /** 弹出双风格车载二次确认框（自动避让 E03 原厂底栏并支持返回键关闭）。 */
    private fun showConfirmDialog(
        title: String,
        message: String,
        confirmLabel: String = "确认",
        cancelLabel: String = "取消",
        danger: Boolean = false,
        onConfirm: () -> Unit,
    ) {
        activeModal?.let { prev ->
            removeView(prev)
            activeModal = null
            activeModalDismiss = null
        }
        val dlg = OemConfirmDialog(
            context = context,
            pal = pal,
            title = title,
            message = message,
            confirmLabel = confirmLabel,
            cancelLabel = cancelLabel,
            danger = danger,
            onConfirm = onConfirm,
        ).apply {
            bottomReservePx = bottomReserve.toInt()
        }
        val dismiss: () -> Unit = {
            if (activeModal === dlg) {
                activeModal = null
                activeModalDismiss = null
            }
            dlg.dismissAnimated { removeView(dlg) }
        }
        dlg.onClose = dismiss
        activeModal = dlg
        activeModalDismiss = dismiss
        addView(dlg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** 重建当前页并保持垂直滚动位置，避免开关/选项操作后画面突然跳回顶部。 */
    private fun selectKeepingScroll(rawKey: String) {
        val prevY = bodyScroll.scrollY
        select(rawKey)
        if (prevY > 0) {
            bodyScroll.post { bodyScroll.scrollTo(0, prevY) }
        }
    }

    /** 拖动「设置与通用弹窗透明度」滑杆时，实时刷新设置页两块主面板的不透明度。 */
    fun refreshOpacity(newPal: Palette) {
        pal = withHighContrastText(newPal)
        if (oemEnhancedMode) {
            navPanelView?.background = settingsSurfaceBg(glassPal.cardBg, glassPal.border, stylePanelRadius())
            contentPanelView?.background = settingsSurfaceBg(glassPal.cardBg, glassPal.border, stylePanelRadius())
        } else {
            navPanelView?.background = GlassDrawable(PANEL_RADIUS, pal.surfaceStrong, glassPal.border, true, true)
            contentPanelView?.background = GlassDrawable(PANEL_RADIUS, pal.surfaceStrong, glassPal.border, true, true)
        }
        closeButtonView?.background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleButtonRadius())
        pageHeaderBadge?.applyPalette(glassPal)
    }

    /** 供外部（深链/预览测试）直接切到某一页。 */
    fun showPageKey(key: String) = select(key)

    /** 当前选中页面 key（用于宿主日夜切肤重建时保持所在标签页）。 */
    fun currentPageKey(): String = selectedKey

    /** 导入 / 删除自定义壁纸后重建「壁纸」页（预览与按钮状态要跟着变）。 */
    fun refreshWallpaperPage() {
        if (selectedKey == "wallpaper" || (selectedKey == "wallpaper_lyric" && (activeSubTabs["wallpaper_lyric"] ?: 0) == 0)) {
            selectKeepingScroll(selectedKey)
        }
    }

    /** 重建「车辆信息 / 外观与日夜」页。 */
    fun refreshCarInfoPage() {
        if (selectedKey == "carinfo" || selectedKey == "appearance") selectKeepingScroll(selectedKey)
    }

    /** 重建「歌词」页。 */
    fun refreshLyricPage() {
        if (selectedKey == "lyric" || selectedKey == "desktoplyric" || selectedKey == "clusterlyric" ||
            (selectedKey == "wallpaper_lyric" && (activeSubTabs["wallpaper_lyric"] ?: 0) == 1)
        ) {
            selectKeepingScroll(selectedKey)
        }
    }

    private fun select(rawKey: String) {
        val key = resolveCanonicalKey(rawKey)
        selectedKey = key
        for ((k, row) in navRows) {
            paintNavRow(k, row, k == key)
        }
        // OEM 增强模式：驱动水银胶囊（Muse-Flow 弹簧滑行）或特斯拉哑光指示器定位
        val indicator = navMercuryIndicator
        val targetY = navRowY[key]
        if (indicator != null && targetY != null) {
            indicator.visibility = View.VISIBLE
            indicator.animate().cancel()
            if (!navMercuryPositioned || !indicator.isAttachedToWindow) {
                indicator.translationY = targetY
                navMercuryPositioned = true
            } else if (glassPal.isMuse) {
                indicator.animate()
                    .translationY(targetY)
                    .setDuration(300L)
                    .setInterpolator(OvershootInterpolator(0.85f))
                    .start()
            } else {
                indicator.animate()
                    .translationY(targetY)
                    .setDuration(160L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        } else if (indicator != null) {
            indicator.visibility = View.INVISIBLE
        }

        val label = when (key) {
            "appearance" -> "外观与日夜"
            "wallpaper_lyric" -> "壁纸与歌词"
            "media_voice" -> if (isPatchedXiaokaInstalled()) "音乐与小咔" else "媒体源"
            "updates_plugins" -> "更新与插件"
            "maint_restart" -> "维护与重启"
            "advanced_about" -> "高级与关于"
            "diagnostics" -> "信号自检"
            "about" -> "关于"
            "autostart" -> "启动与开机"
            "cluster" -> "方向盘与按键"
            "desktoplyric", "clusterlyric" -> "歌词"
            "quickapps" -> "Dock 与导航栏"
            else -> activeGroups.flatMap { it.items }.firstOrNull { it.key == key }?.label
                ?: mergedGroups.flatMap { it.items }.firstOrNull { it.key == key }?.label
                ?: ""
        }
        pageTitle.text = label
        pageHeaderBadge?.setIcon(navIconFor(key))
        pageTeardown?.invoke()
        pageTeardown = null
        body.removeAllViews()
        removeMediaPopupLayer()
        cardRadios.clear()
        bodyScroll.scrollTo(0, 0)
        if (key != "adb" && !(key == "advanced_about" && (activeSubTabs["advanced_about"] ?: 0) == 2)) {
            adbOnResult = null
        }
        Logx.event(LogTags.SETTING, "进入设置页", "page" to key, "name" to label)
        when (key) {
            // OEM 7 页精简合并入口
            "appearance" -> pageAppearance()
            "wallpaper_lyric" -> pageWallpaperLyric()
            "media_voice" -> pageMediaVoice()
            "updates_plugins" -> pageUpdatesPlugins()
            "maint_restart" -> pageMaintRestart()
            "advanced_about" -> pageAdvancedAbout()
            // 独立 / 兼容路由
            "boot" -> pageBoot()
            "keys", "cluster" -> pageKeys()
            "autostart" -> pageBoot()
            "daynight" -> pageDayNight()
            "wallpaper" -> pageWallpaper()
            "dualpip" -> pageDualPip()
            "apkstore" -> pageApkStore()
            "update" -> pageUpdate()
            "hotspot" -> pageHotspot()
            "adb" -> pageAdb()
            "desktoplyric" -> pageLyric()
            "clusterlyric" -> pageLyric()
            "carinfo" -> pageCarInfo()
            "dock" -> pageDock()
            "quickapps" -> pageDock()
            "overlays" -> pageOverlays()
            "oemsettings" -> pageOemSettings()
            "native" -> pageNativeSettings()
            "lyric" -> pageLyric()
            "media" -> pageMedia()
            "xiaoka_ai" -> pageXiaokaAi()
            "diagnostics" -> pageDiagnostics()
            "restart" -> pageRestart()
            "logs" -> pageLogs()
            "plugins" -> pagePlugins()
            "maintenance" -> pageMaintenance()
            "about" -> pageAbout()
        }
        pendingRadioBump?.let { title ->
            pendingRadioBump = null
            cardRadios[title]?.let { Motion.bump(it) }
        }
    }

    private fun paintNavRow(key: String, row: NavRowViews, active: Boolean) {
        val targetText = if (active) {
            if (oemEnhancedMode && glassPal.isTesla) glassPal.textMain else glassPal.accent
        } else {
            if (oemEnhancedMode) glassPal.textSub else glassPal.textMain
        }
        val targetIcon = if (active) glassPal.accent else glassPal.textSub
        row.label.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)

        // OEM 增强模式下底板交给最底层的滑动水银胶囊 / 特斯拉指示条绘制，条目自身保持透明，过渡无比丝滑
        if (oemEnhancedMode) {
            row.label.setTextColor(targetText)
            row.icon?.setColor(targetIcon)
            return
        }

        val targetFill = if (active) glassPal.accentSoft else TRANSPARENT
        val targetStroke = if (active) glassPal.accentBorder else TRANSPARENT
        val bg = row.container.background as? GradientDrawable
        if (bg == null) {
            row.label.setTextColor(targetText)
            row.icon?.setColor(targetIcon)
            row.container.background = if (active) {
                oemCardBg(context, targetFill, targetStroke, ROW_RADIUS)
            } else {
                null
            }
            return
        }
        val state = navRowPaints[key]
            ?: NavRowPaint(targetText, targetFill, targetStroke).also { navRowPaints[key] = it }
        val fromText = state.text
        val fromFill = state.fill
        val fromStroke = state.stroke
        if (!row.container.isAttachedToWindow ||
            (fromText == targetText && fromFill == targetFill && fromStroke == targetStroke)
        ) {
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            row.label.setTextColor(targetText)
            row.icon?.setColor(targetIcon)
            bg.setColor(targetFill)
            bg.setStroke(1, targetStroke)
            return
        }
        row.icon?.setColor(targetIcon)
        Motion.animateProgress(row.container, MotionSpec.STATE_BUMP_DURATION) { t ->
            val text = MotionSpec.lerpColor(fromText, targetText, t)
            val fill = MotionSpec.lerpColor(fromFill, targetFill, t)
            val stroke = MotionSpec.lerpColor(fromStroke, targetStroke, t)
            state.text = text
            state.fill = fill
            state.stroke = stroke
            row.label.setTextColor(text)
            bg.setColor(fill)
            bg.setStroke(1, stroke)
        }
    }

    // ------------------------------------------------------------- 控件库

    private fun section(title: String, parent: LinearLayout = hostCol) {
        val tv = Ui.text(context, title, GROUP_LABEL, glassPal.textSub, bold = true).apply {
            letterSpacing = 0.06f
        }
        if (oemEnhancedMode) {
            parent.addView(
                tv,
                LinearLayout.LayoutParams(-1, -2).also {
                    it.topMargin = if (parent.childCount == 0) 6 else GROUP_GAP
                    it.bottomMargin = 10
                },
            )
            return
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bar = View(context).apply {
            background = oemPillBg(glassPal.accent, 2f)
        }
        row.addView(bar, LinearLayout.LayoutParams(4, 22))
        row.addView(tv, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        parent.addView(
            row,
            LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = if (parent.childCount == 0) 6 else GROUP_GAP
                it.bottomMargin = 10
            },
        )
    }

    /** 1px 细腻分割线（对齐桌面 OemGlassPalette.divider）。 */
    private fun hairline(parent: LinearLayout = hostCol) {
        parent.addView(
            View(context).apply { setBackgroundColor(glassPal.divider) },
            LinearLayout.LayoutParams(-1, 1),
        )
    }

    /**
     * 一行说明文字。
     *
     * **返回这个 TextView**：有些说明会跟着用户的选择变
     * （比如的「歌词布局」—— 切到 KTV 两行时，
     * 说明要从「上一句 / 当前句 / 下一句」改成「当前句在上、下一句在下」）。
     * 那种地方要能**就地改文案**，不能只在建页时写一次。
     */
    private fun note(text: String, parent: LinearLayout = hostCol): TextView {
        // 说明行打上标记，测试才能从视图树里把它挑出来
        // （见 [SettingsCopyTest]）—— 精简文案后要能盯住「别又加回来」。
        val tv = Ui.text(context, text, 20f, pal.textDim).apply {
            setLineSpacing(8f, 1f)
            tag = NOTE_MARK
        }
        parent.addView(tv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })
        return tv
    }

    /**
     * 一行**原始数据**（不是「说明文字」）—— **不打** [NOTE_MARK]。
     *
     * ## 为什么日志预览不该打说明文字的标记
     *
     * [NOTE_MARK] 的含义是「这是一行**说明文案**，要对着白名单核」
     * （把设置页里的啰嗦文案删干净后立的规矩）。
     *
     * 而「最近日志」那一段显示的是**日志原文**——它是数据，不是文案：
     *
     * - 它天然会随设备变（有多少行、什么内容）；
     * - 它里面**可能包含**被列进 `FORBIDDEN` 的词
     *   （比如某条日志里写了「开机后进入本桌面」）⇒
     *   把它算进「说明文字」会让 [SettingsCopyTest] 误报；
     * - 真机上它一直显示的就是 40 行日志（不是「(暂无日志)」），
     *   只是 Robolectric 里日志目录是空的，才一直显示占位符。
     *
     * 所以：**日志预览走 [noteRaw]，不进文案白名单**。
     */
    private fun noteRaw(text: String, parent: LinearLayout = hostCol): TextView {
        val tv = Ui.text(context, text, 20f, pal.textDim).apply {
            setLineSpacing(8f, 1f)
        }
        parent.addView(tv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })
        return tv
    }

    /**
     * 统一「行」组件：**标题 [ROW_TITLE] 粗体 + 说明 [ROW_SUB] 弱字 + 右侧控件**。
     *
     * 对齐画板 s01 的行：块高 [ROW_H]（行底一条 1px `Skin.GLASS_STROKE`），
     * 左右内边距由 body 的 [CONTENT_PAD] 给，控件**垂直居中**在行里。
     *
     * 取舍：
     * - 行**不再自带卡片底**，扁平地压在玻璃面板上、靠分割线分隔 ——
     *   画板上所有行都是这个形态，没有「一张卡包住几行」的那种块；
     * - 标题 28 → [ROW_TITLE]，副标题 19 → [ROW_SUB]：
     *   28px 的行标题在 128px 的行里太满，和画板的 18/14 差了一档；
     * - 右侧控件从「顶 +14」改成垂直居中，跟文字基线对齐。
     */
    private fun row(
        control: View,
        label: String,
        subtitle: String? = null,
        height: Int = ROW_H,
        onRowClick: (() -> Unit)? = null,
    ) {
        val effectiveH = if (subtitle.isNullOrEmpty()) height.coerceAtMost(92) else height.coerceAtLeast(104)
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = effectiveH
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 14, 20, 14)
        }
        if (onRowClick != null) {
            holder.isClickable = true
            if (oemEnhancedMode) oemAttachTactilePress(holder) { glassPal.uiStyle } else Motion.press(holder, MotionSpec.PRESS_SCALE_ROW)
            holder.setOnClickListener { onRowClick() }
        }
        val textBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textBox.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        if (!subtitle.isNullOrEmpty()) {
            textBox.addView(
                Ui.text(context, subtitle, ROW_SUB, glassPal.textSub).apply {
                    tag = SUBTITLE_MARK
                    setLineSpacing(4f, 1f)
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
            )
        }
        holder.addView(
            textBox,
            LinearLayout.LayoutParams(0, -2, 1f).also {
                it.rightMargin = ROW_CONTROL_GAP
            },
        )
        holder.addView(
            control,
            LinearLayout.LayoutParams(-2, -2),
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })
    }

    /**
     * 行内左侧的行标题（默认设置 / 桌面卡片 / 系统诊断 / 媒体源 四处共用）。
     *
     * ## 为什么必须自己设 `gravity = CENTER_VERTICAL`
     *
     * 这些标题是直接 `addView` 进 `FrameLayout` 行容器的，参数写的是
     * `FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL)`。
     * 高度 `-1` 是 **MATCH_PARENT** —— 视图已经铺满整行，父容器的
     * `CENTER_VERTICAL` 对它就完全不起作用；而 [Ui.text] 没有设 gravity，
     * 默认是 `TOP|START`，于是字被画在**行顶**：
     * 比居中位置高 `(行高 - 字高) / 2`，在 128 高的行里就是 40px 上下，
     * 看上去贴着上一行的分割线。
     *
     * 用户反馈的「设置界面部分文字未上下居中，个别文字越线」就是这几处
     * （`默认设置` 的两条、`桌面卡片` 的六张卡、`系统诊断` 的系统能力、
     * `媒体源` 的每一行）—— 它们原来都是贴顶的。
     */
    private fun rowTitleText(s: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView =
        Ui.text(context, s, size, color, bold).apply { gravity = Gravity.CENTER_VERTICAL }

    /**
     * 一行「标签 + 右侧取值」（紧凑档，[KV_ROW_H]）。
     *
     * 画板 s20「当前状态」/ s23「系统能力」都是这一档：行高 ~47、
     * 标签弱字、取值右对齐（可用/正常时用 `OK`）。
     * 它不是「设置行」，所以比 [row] 矮一半多 —— 页面上十行状态也不会糊成一团。
     *
     * @param valueColor 指定取值颜色；不传时按 [ok] 走（绿 / 弱文字）。
     *
     * @return 取值那个 TextView（ADB 页要在操作后**原地刷新**取值，
     *         所以这里把视图交出去，而不是只往 body 里塞。
     */
    private fun kvRow(
        label: String,
        value: String,
        ok: Boolean,
        valueColor: Int? = null,
        parent: LinearLayout = hostCol,
    ): TextView {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = KV_ROW_H
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(18, 12, 18, 12)
        }
        holder.addView(
            Ui.text(context, label, 22f, glassPal.textSub, bold = false).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = 16 },
        )
        val readout = Ui.text(context, value, 22f, valueColor ?: if (ok) glassPal.accent else glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            fontFeatureSettings = "tnum"
            setLineSpacing(4f, 1f)
        }
        holder.addView(
            readout,
            LinearLayout.LayoutParams(0, -2, 1f),
        )
        parent.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 8 })
        return readout
    }

    private fun switchRow(
        label: String,
        initial: Boolean,
        subtitle: String? = null,
        height: Int = ROW_H,
        onChange: (Boolean) -> Unit,
    ) {
        val toggle = BoardSwitch(context)
        toggle.tint = pal.accent
        toggle.checked = initial
        toggle.setOnClickListener {
            toggle.toggle()
            // 状态变了要**看得见**：开关自己的圆点会滑过去，
            // 这里再补一下形变确认 —— 余光里也能察觉「这一下真的生效了」。
            Motion.bump(toggle)
            onChange(toggle.checked)
            onApply?.invoke()
        }
        // 整行点击也可触发开关切换，避免车载触屏仅点 64×36 滑块难以命中。
        row(toggle, label, subtitle, height, onRowClick = { toggle.performClick() })
    }

    /** 一行选择：左侧标题 + 右侧横向滚动的选项条（选项多时也能滚）。 */
    /** 按**下标**取值的选择行（options 是文案，selected 是下标）。 */
    private fun chipRow(
        label: String,
        options: List<String>,
        selected: Int,
        compact: Boolean = false,
        height: Int = ROW_H,
        chipH: Int = 0,
        subtitle: String? = null,
        subtitleMarked: Boolean = true,
        onPick: (Int) -> Unit,
    ) {
        chipRowCore<Int>(label, options, selected, { it }, compact, onPick, subtitle, height, subtitleMarked, chipH)
    }

    /** 按**字符串**取值的选择行（如车型编号 `01` / `02HB` / `03+`，不是下标）。 */
    private fun chipRow(
        label: String,
        options: List<String>,
        selected: String,
        compact: Boolean = false,
        height: Int = ROW_H,
        chipH: Int = 0,
        subtitle: String? = null,
        subtitleMarked: Boolean = true,
        onPick: (String) -> Unit,
    ) {
        chipRowCore<String>(label, options, options.indexOf(selected), { options[it] }, compact, onPick, subtitle, height, subtitleMarked, chipH)
    }

    /**
     * @param compact 收紧每个选项的内边距（22 → 16、间距 6 → 4）。
     *
     * 选项多的一行（氛围灯的 6 个预设）在 1920 宽下会超出可视区一点，
     * 最后一个 chip 被裁掉半截 —— 它不是看不见，是**看起来像被截断**，
     * 比真的看不见更糟。收紧一点正好放下；其它行保持原样。
     */
    private fun <T> chipRowCore(
        label: String,
        options: List<String>,
        selectedIndex: Int,
        valueOf: (Int) -> T,
        compact: Boolean = false,
        onPick: (T) -> Unit,
        subtitle: String? = null,
        height: Int = ROW_H,
        subtitleMarked: Boolean = true,
        chipH: Int = 0,
    ) {
        val holder = FrameLayout(context).apply {
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 0, 20, 0)
        }
        val labelBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelBox.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        if (!subtitle.isNullOrEmpty()) {
            labelBox.addView(
                Ui.text(context, subtitle, ROW_SUB, glassPal.textSub).apply {
                    if (subtitleMarked) tag = SUBTITLE_MARK
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
            )
        }
        val labelTaken = if (label.isEmpty() && subtitle.isNullOrEmpty()) 0 else CHIP_LABEL_W
        if (labelTaken > 0) {
            holder.addView(labelBox, FrameLayout.LayoutParams(labelTaken, -1, Gravity.CENTER_VERTICAL))
        }
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }
        val seg = buildSegment(options, selectedIndex, compact, chipH) { index ->
            onPick(valueOf(index))
            onApply?.invoke()
        }
        val segBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        segBox.addView(seg, LinearLayout.LayoutParams(-2, -2))
        scroll.addView(segBox, ViewGroup.LayoutParams(-1, -2))
        if (selectedIndex > 0) {
            scroll.post {
                val child = seg.getChildAt(selectedIndex) ?: return@post
                val target = (child.left - scroll.width / 2 + child.width / 2).coerceAtLeast(0)
                scroll.scrollTo(target, 0)
            }
        }
        holder.addView(
            scroll,
            FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL or Gravity.END).also {
                it.leftMargin = labelTaken
            },
        )
        val effectiveH = if (subtitle.isNullOrEmpty()) height.coerceAtMost(92) else height.coerceAtLeast(104)
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, effectiveH).also { it.bottomMargin = 10 })
    }

    /**
     * 分段控件：**容器透明**，每个选项自己是一颗胶囊。
     *
     * 画板 s07「轮播间隔」/ s23「平台判定」都是这个形态：
     * 未选中 = 一层软白（[Skin.surfaceSoft]）+ 无描边，选中 = accent 12% 底 + accent 描边。
     * 以前是一个 surfaceSoft 大圆角容器把选项包起来 —— 那会在玻璃上再糊一层灰底。
     */
    private fun buildSegment(
        options: List<String>,
        selectedIndex: Int,
        compact: Boolean = false,
        chipH: Int = 0,
        onPick: (Int) -> Unit,
    ): LinearLayout {
        val seg = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            if (oemEnhancedMode && glassPal.isTesla) {
                background = oemCardBg(context, glassPal.cardBg, glassPal.border, 10f)
                setPadding(4, 4, 4, 4)
            } else {
                // 容器**不画底**：选项之间留 8px 空隙，靠各自的胶囊分界。
                background = Ui.round(TRANSPARENT, PILL, 0f, TRANSPARENT)
            }
            // 打标记，测试要能断言「哪一页还在用 chip 行」。
            tag = CHIP_SEG_MARK
        }
        val views = ArrayList<TextView>()
        val chipRadius = if (oemEnhancedMode && glassPal.isMuse) 999f else styleButtonRadius()
        options.forEachIndexed { index, text ->
            val padX = if (chipH > 0) 18 else if (compact) 18 else 22
            val padY = if (chipH > 0) 10 else 12
            val item = Ui.text(context, text, 20f, glassPal.textMain)
            item.apply {
                gravity = Gravity.CENTER
                setPadding(padX, padY, padX, padY)
                background = Ui.round(glassPal.cardBg, chipRadius, 1f, glassPal.border)
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            }
            item.setOnClickListener {
                views.forEachIndexed { i, v -> paintSegment(v, i == index) }
                Motion.bump(item)
                onPick(index)
            }
            views.add(item)
            seg.addView(
                item,
                LinearLayout.LayoutParams(-2, -2).also {
                    if (index > 0) it.leftMargin = if (oemEnhancedMode && glassPal.isTesla) 4 else 8
                },
            )
        }
        views.forEachIndexed { i, v -> paintSegment(v, i == selectedIndex, animate = false) }
        return seg
    }

    private fun paintSegment(seg: TextView, active: Boolean, animate: Boolean = true) {
        val isTeslaSeg = oemEnhancedMode && glassPal.isTesla
        val targetText = if (active) {
            if (isTeslaSeg) glassPal.textMain else glassPal.accent
        } else {
            if (isTeslaSeg) glassPal.textSub else glassPal.textMain
        }
        val targetFill = if (active) {
            if (isTeslaSeg) glassPal.elevatedBg else glassPal.accentSoft
        } else {
            if (isTeslaSeg) TRANSPARENT else glassPal.cardBg
        }
        val targetStroke = if (active) {
            if (isTeslaSeg) glassPal.border else glassPal.accentBorder
        } else {
            if (isTeslaSeg) TRANSPARENT else glassPal.border
        }
        seg.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
        val state = segmentPaints[seg]
            ?: SegmentPaint(targetText, targetFill, targetStroke).also { segmentPaints[seg] = it }
        val bg = seg.background as? GradientDrawable
        if (bg == null) {
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            seg.setTextColor(targetText)
            seg.background = Ui.round(targetFill, BUTTON_RADIUS, 1f, targetStroke)
            return
        }
        val fromText = state.text
        val fromFill = state.fill
        val fromStroke = state.stroke
        if (!animate || (fromText == targetText && fromFill == targetFill && fromStroke == targetStroke)) {
            state.text = targetText
            state.fill = targetFill
            state.stroke = targetStroke
            seg.setTextColor(targetText)
            bg.setColor(targetFill)
            bg.setStroke(1, targetStroke)
            return
        }
        Motion.animateProgress(seg, MotionSpec.STATE_BUMP_DURATION) { t ->
            val text = MotionSpec.lerpColor(fromText, targetText, t)
            val fill = MotionSpec.lerpColor(fromFill, targetFill, t)
            val stroke = MotionSpec.lerpColor(fromStroke, targetStroke, t)
            state.text = text
            state.fill = fill
            state.stroke = stroke
            seg.setTextColor(text)
            bg.setColor(fill)
            bg.setStroke(1, stroke)
        }
    }

    /** 一行选择器：左侧标题 + 右侧当前值（点开另一个面板）。 */
    private fun pickerRow(label: String, valueText: String, onClick: () -> Unit) {
        val value = Ui.text(context, valueText, 20f, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = 52
            setPadding(22, 10, 22, 10)
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            setOnClickListener { onClick() }
        }
        row(value, label, onRowClick = onClick)
    }

    /**
     * 一行「标签 + 当前值 + 下拉箭头」，点开后在**下方原地展开**一列选项。
     *
     * ## 为什么「默认媒体源」要改成下拉
     *
     * 那一行原来是一排 chip（分段控件）。三个问题：
     * 1. 9 个选项在 1920 宽下挤成两行还要横向滚动；
     * 2. 选中项（默认是「通用音乐」）在**中间**，得靠 `post` 把它滚到可视区才看得见；
     * 3. 打开设置页一眼看不出当前选的是谁 —— chip 行太宽，当前值淹没在中间。
     *
     * 改成一个下拉行：**收起时只占一行，当前值就写在行上**；展开时 9 个选项一次列全。
     *
     * ## 为什么是「原地展开」而不是 PopupWindow
     *
     * 设置页自己就是盖在桌面上的一层浮层，再往上盖一层浮层，层级和裁剪都要重新踩坑
     * （这个项目至今没用过 PopupWindow）。原地展开最稳 ——
     * 展开时下面的内容被推下去，设置页本来就能滚。
     *
     * ## 交互
     *
     * - 点行（标题或值）→ 展开 / 收起；箭头跟着转 180°；
     * - 点某个选项 → 选中、收起、回调 [onPick]；
     * - 选中项在列表里高亮（强调色底 + 强调色字 + 加粗）。
     *
     * @param selectedIndex 当前选中的下标；越界 = 没选中（显示「未选择」）。
     */
    /**
     * 媒体源选择浮层（画板 11，）。
     *
     * 画板 11 是一枚 **361×625 的紧凑浮层**，三处入口共用同一套版式：
     * 设置页 s05「默认媒体源」、首页音乐卡的来源行（弹在卡片**上方**）、
     * 导航页音乐卡的来源行（**盖在卡片上**）。
     *
     * 设置页原来是把 9 项在行下方**整宽展开**（横跨 1400px 的列表），
     * 和画板那枚窄浮层完全不是一回事 —— 这里改成贴着值胶囊弹出的 PopupWindow。
     */
    private fun mediaPopupRow(
        label: String,
        sources: List<com.cardesk.launcher.core.media.MediaSources.Source>,
        selectedIndex: Int,
        height: Int,
        onPick: (Int) -> Unit,
    ) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = height.coerceAtLeast(82)
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 12, 20, 12)
            isClickable = true
        }
        holder.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 16 },
        )

        val valueText = Ui.text(
            context,
            sources.getOrNull(selectedIndex)?.label ?: "未选择",
            20f,
            glassPal.textMain,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            tag = DROPDOWN_VALUE_MARK
        }
        val chevron = Ui.text(context, "⌄", 20f, glassPal.textSub).apply { gravity = Gravity.CENTER }
        val valueBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 52
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
            setPadding(24, 10, 20, 10)
            isClickable = true
        }
        valueBox.addView(valueText, LinearLayout.LayoutParams(-2, -2))
        valueBox.addView(chevron, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        holder.addView(valueBox, LinearLayout.LayoutParams(-2, -2))
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = settingsSurfaceBg(glassPal.elevatedBg, glassPal.border, stylePanelRadius())
            isClickable = true
            setPadding(12, 12, 12, 12)
            tag = MEDIA_POPUP_TAG
        }
        val layer = FrameLayout(context).apply {
            visibility = View.GONE
            isClickable = true
            setOnClickListener { hidePopup() }
        }
        layer.addView(panel, LayoutParams(MEDIA_POPUP_W, MEDIA_POPUP_H))
        removeMediaPopupLayer()
        addView(layer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        var current = selectedIndex
        val rows = ArrayList<FrameLayout>()
        val labels = ArrayList<TextView>()
        val tags = ArrayList<TextView>()

        panel.addView(
            Ui.text(context, "切换音乐来源", 18f, glassPal.textSub, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14, 0, 0, 0)
            },
            LinearLayout.LayoutParams(-1, MEDIA_POPUP_HEADER_H),
        )
        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = true
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        scroll.addView(
            listBox,
            ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
        panel.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val itemRadius = styleButtonRadius()
        fun paint() {
            rows.forEachIndexed { i, row ->
                val active = i == current
                row.background = if (active) {
                    oemCardBg(context, glassPal.accentSoft, glassPal.accentBorder, itemRadius)
                } else {
                    null
                }
                labels[i].typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
                labels[i].setTextColor(if (active) glassPal.accent else glassPal.textMain)
                tags[i].visibility = if (active) View.VISIBLE else View.GONE
            }
        }

        sources.forEachIndexed { index, src ->
            val row = FrameLayout(context).apply {
                isClickable = true
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            }
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(src.brandColor)
                setSize(22, 22)
            }
            val name = Ui.text(context, src.label, 21f, glassPal.textMain).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(18, 0, 80, 0)
                setCompoundDrawablesWithIntrinsicBounds(dot, null, null, null)
                compoundDrawablePadding = 14
                tag = DROPDOWN_OPTION_MARK
                isClickable = true
            }
            row.addView(name, FrameLayout.LayoutParams(-1, -1))
            val tagView = Ui.text(context, "当前", 17f, glassPal.accent, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(
                tagView,
                FrameLayout.LayoutParams(-2, -1, Gravity.END).also { it.rightMargin = 16 },
            )
            rows.add(row)
            labels.add(name)
            tags.add(tagView)
            row.setOnClickListener {
                current = index
                paint()
                valueText.text = src.label
                hidePopup()
                onPick(index)
                onApply?.invoke()
            }
            name.setOnClickListener { row.performClick() }
            listBox.addView(row, LinearLayout.LayoutParams(-1, MEDIA_POPUP_ROW_H))
        }

        paint()

        fun openAt(box: View) {
            layer.visibility = View.VISIBLE
            panel.post {
                val loc = IntArray(2)
                box.getLocationInWindow(loc)
                val self = IntArray(2)
                getLocationInWindow(self)
                val px = loc[0] - self[0]
                val py = loc[1] - self[1]
                val availBottom = (Design.H - bottomReserve).toInt() - 24
                val minTop = Design.STATUS_H.toInt() + 12
                val maxPopupH = (availBottom - minTop).coerceAtLeast(320)
                val popupH = minOf(MEDIA_POPUP_H, maxPopupH)
                val left = (px + box.width - MEDIA_POPUP_W)
                    .coerceIn(24, (width - 24 - MEDIA_POPUP_W).coerceAtLeast(24))
                val top = (py + box.height + 10)
                    .coerceAtMost(availBottom - popupH)
                    .coerceAtLeast(minTop)
                (panel.layoutParams as LayoutParams).also { lp ->
                    lp.height = popupH
                    lp.leftMargin = left
                    lp.topMargin = top
                }
                panel.requestLayout()
            }
        }

        if (oemEnhancedMode) oemAttachTactilePress(holder) { glassPal.uiStyle } else Motion.press(holder, MotionSpec.PRESS_SCALE_ROW)
        holder.setOnClickListener { openAt(valueBox) }
        if (oemEnhancedMode) oemAttachTactilePress(valueBox) { glassPal.uiStyle } else Motion.press(valueBox)
        valueBox.setOnClickListener { openAt(valueBox) }
    }

    /** 关掉媒体源浮层（没有打开时什么也不做）。 */
    private fun hidePopup() {
        mediaPopupLayer()?.visibility = View.GONE
    }

    /** 找出当前这层浮层的容器（一个铺满的透明点击层 + 里面一枚面板）。 */
    private fun mediaPopupLayer(): FrameLayout? {
        for (i in 0 until childCount) {
            val c = getChildAt(i) as? FrameLayout ?: continue
            if (c.childCount == 1 && c.getChildAt(0)?.tag == MEDIA_POPUP_TAG) return c
        }
        return null
    }

    /** 摘掉上一层的浮层（页面重建时调用）。 */
    private fun removeMediaPopupLayer() {
        while (true) {
            val layer = mediaPopupLayer() ?: return
            removeView(layer)
        }
    }

    private fun dropdownRow(
        label: String,
        options: List<String>,
        selectedIndex: Int,
        height: Int = ROW_H,
        onPick: (Int) -> Unit,
    ) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = height.coerceAtMost(92)
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 12, 20, 12)
            isClickable = true
        }
        holder.addView(
            Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true).apply {
                gravity = Gravity.CENTER_VERTICAL
            },
            LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 16 },
        )

        val valueText = Ui.text(context, options.getOrNull(selectedIndex) ?: "未选择", 20f, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            tag = DROPDOWN_VALUE_MARK
        }
        val chevron = Ui.text(context, "⌄", 20f, glassPal.textSub).apply { gravity = Gravity.CENTER }
        val valueBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 52
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
            setPadding(24, 10, 20, 10)
            isClickable = true
        }
        valueBox.addView(valueText, LinearLayout.LayoutParams(-2, -2))
        valueBox.addView(chevron, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
        holder.addView(valueBox, LinearLayout.LayoutParams(-2, -2))

        hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            background = settingsSurfaceBg(glassPal.cardBg, glassPal.border, styleRowRadius())
            setPadding(8, 8, 8, 8)
        }
        hostCol.addView(panel, LinearLayout.LayoutParams(-1, -2).also {
            it.bottomMargin = 14
        })

        val optRadius = styleButtonRadius()
        fun paintOption(item: TextView, active: Boolean) {
            item.setTextColor(if (active) glassPal.accent else glassPal.textMain)
            item.typeface = Typeface.create(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
            item.background = if (active) {
                oemCardBg(context, glassPal.accentSoft, glassPal.accentBorder, optRadius)
            } else {
                null
            }
        }

        val optionViews = ArrayList<TextView>()
        options.forEach { text ->
            val item = Ui.text(context, text, 20f, glassPal.textMain).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 0, 20, 0)
                tag = DROPDOWN_OPTION_MARK
                isClickable = true
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            }
            optionViews.add(item)
            panel.addView(item, LinearLayout.LayoutParams(-1, 58))
        }

        var current = selectedIndex
        optionViews.forEachIndexed { i, v -> paintOption(v, i == current) }

        var expanded = false
        fun toggle() {
            expanded = !expanded
            panel.visibility = if (expanded) View.VISIBLE else View.GONE
            chevron.animate()
                .rotation(if (expanded) 180f else 0f)
                .setDuration(MotionSpec.KNOB_DURATION)
                .setInterpolator(Motion.STANDARD)
                .start()
            if (expanded) {
                panel.post {
                    var y = panel.top
                    var p: android.view.ViewParent? = panel.parent
                    while (p is View && p !== body) {
                        val pv = p as View
                        y += pv.top
                        p = pv.parent
                    }
                    val viewBottom = bodyScroll.scrollY + bodyScroll.height
                    if (y + panel.height > viewBottom) {
                        bodyScroll.smoothScrollTo(0, (y - bodyScroll.height / 3).coerceAtLeast(0))
                    }
                }
            }
        }

        if (oemEnhancedMode) oemAttachTactilePress(holder) { glassPal.uiStyle } else Motion.press(holder, MotionSpec.PRESS_SCALE_ROW)
        holder.setOnClickListener { toggle() }
        if (oemEnhancedMode) oemAttachTactilePress(valueBox) { glassPal.uiStyle } else Motion.press(valueBox)
        valueBox.setOnClickListener { toggle() }

        optionViews.forEachIndexed { index, item ->
            item.setOnClickListener {
                current = index
                optionViews.forEachIndexed { i, v -> paintOption(v, i == index) }
                valueText.text = options.getOrNull(index) ?: "未选择"
                if (expanded) toggle()
                onPick(index)
                onApply?.invoke()
            }
        }
    }

    /**
     * 设置页是桌面的**子 View**（`LauncherView.content` 里 `addView` 进去的），
     * 所以桌面的 `onInterceptTouchEvent` 对设置页里的控件**同样生效**：
     * 桌面把「单指横滑超过阈值」当成翻页手势，会把 MOVE 事件抢走。
     *
     * ## 这个 bug 最常见的表现
     *
     * 拖设置页里的滑杆时，滑杆卡住不动，**桌面反而翻页了** ——
     * 因为拖滑杆时手指必然横向移动，一越过阈值就被桌面抢走。
     *
     * ## 修法
     *
     * `requestDisallowInterceptTouchEvent(true)` 会把 `FLAG_DISALLOW_INTERCEPT`
     * 一路传到祖先；祖先的 `ViewGroup.dispatchTouchEvent` 看到这个标志位时，
     * **不会**再去调 `onInterceptTouchEvent` —— 设置页独占这次触摸。
     *
     * ## 踩过的坑：置位时机比「置不置位」重要得多
     *
     * 把 `android-all`（android-14）的 `ViewGroup` 反编译出来看，真相是这样的：
     *
     * ① `dispatchTouchEvent` 在 **ACTION_DOWN** 时会调 `resetTouchState()`，
     *    而 `resetTouchState()` 干的第一件事就是
     *    `mGroupFlags &= ~FLAG_DISALLOW_INTERCEPT` ——
     *    **每次新手势开始，祖先身上的「禁止拦截」标志都会被清掉**。
     *
     * ② 同一段字节码里，`disallowIntercept` 为真时 **不会**去调
     *    `onInterceptTouchEvent`（这正是我们要的效果）。
     *
     * ③ `resetTouchState()` 还会在手势**结束**（UP / CANCEL）时再调一次。
     *
     * 由此推出两条结论：
     *
     * - **「挂上去时置一次」是没用的**：标志会在下一次按下时被清掉，
     *   等于每次手势都没保护。（这一版就是这么写的，结果 bug 还在。）
     * - **「等滑杆回调了再置」也太晚**：`AbsSeekBar.onTouchEvent` 里，
     *   如果自己在一个 `ScrollView` 中（设置页的正文就在 `ScrollView` 里），
     *   按下时走的是 `isInScrollingContainer()` 分支，**不会**调 `startDrag`，
     *   要等**位移超过 touch slop 的第一个 MOVE** 才调 ——
     *   而那个 MOVE 恰恰就是桌面判定「横滑超阈值 → 抢事件」的那个 MOVE。
     *   桌面先抢，滑杆连 `onStartTrackingTouch` 都等不到。
     *   （手指划得快，一个 MOVE 位移就超过阈值，正是最容易复现的场景。）
     *
     * ## 正确做法：在 DOWN 派发**之后**立刻置位
     *
     * `super.dispatchTouchEvent(ev)` 返回时，这次事件已经派发完毕，
     * 而祖先的**下一个 MOVE 还没开始** —— 此时置位，第一个 MOVE 就已经被保护。
     *
     * 顺序也关键：必须在 `super` **之后**调。
     * `super` 内部在 ACTION_DOWN 时会先 `resetTouchState()` 清掉自己身上的标志；
     * 如果在 `super` **之前**调，`requestDisallowInterceptTouchEvent` 里
     * 「已经是这个状态就直接返回」的短路会让标志**传不上去**
     * （子节点还留着 → 认为重复调用 → 直接返回 → 祖先没被置位）。
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handled = super.dispatchTouchEvent(ev)
        requestDisallowInterceptTouchEvent(true)
        return handled
    }

    /**
     * 摘掉设置页时把标志撤掉 —— 否则关掉设置页后桌面就再也翻不了页。
     *
     * 正常情况下手势结束（UP）时 `ViewGroup.resetTouchState()` 也会清掉它，
     * 这里显式清一次是为了兜住「摘掉时还有手指按着」的情况。
     */
    override fun onDetachedFromWindow() {
        // 关设置（LauncherView.closeSettings）只把这层 View 摘掉，不经过 select()，
        // 所以页面挂的后台轮询 / 监听要在这里统一收掉，避免关页后继续跑到超时。
        pageTeardown?.invoke()
        pageTeardown = null
        requestDisallowInterceptTouchEvent(false)
        super.onDetachedFromWindow()
    }

    /**
     * 一行滑块。
     *
     * @param step 步长（例如 30 表示 30 分钟一档）
     * @param format 自定义读数格式（例如把分钟数显示成 "06:00"）
     */
    private fun sliderRow(
        label: String,
        value: Int,
        min: Int,
        max: Int,
        unit: String = "",
        step: Int = 1,
        format: ((Int) -> String)? = null,
        onChange: (Int) -> Unit,
    ) {
        // 用**水平 LinearLayout + 权重**而不是 FrameLayout 叠放。
        //
        // 叠放版把滑杆写死 420 宽、读数写死 130 宽（FrameLayout 右对齐），
        // 只有在单栏整宽（约 1476）下才放得下。s08 / s11 改成两栏后
        // 左栏只有 541 / 570 —— 420+146+130 = 696 > 栏宽，
        // 滑杆被顶到栏外，**压在标题文字上**（用户实测反馈）。
        // 权重方案让滑杆吃掉剩余宽度，任何栏宽都不会重叠。
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(20, 0, 20, 0)
        }
        val caption = Ui.text(context, label, ROW_TITLE, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            minWidth = 148
            maxWidth = 224
            maxLines = 2
        }
        val readout = Ui.text(context, format?.invoke(value) ?: "$value$unit", 19f, glassPal.accent, bold = true).apply {
            gravity = Gravity.CENTER
            fontFeatureSettings = "tnum"
            minWidth = 104
            maxLines = 1
            setPadding(16, 0, 16, 0)
            background = oemPillBg(glassPal.accentSoft, if (oemEnhancedMode && glassPal.isMuse) 999f else 8f)
        }
        var nudging = false
        fun nudgeReadout() {
            if (nudging) return
            nudging = true
            Motion.nudge(readout)
            readout.postDelayed({ nudging = false }, MotionSpec.VALUE_DURATION)
        }
        holder.addView(caption, LinearLayout.LayoutParams(-2, -2))
        val bar = SeekBar(context).apply {
            this.max = ((max - min) / step).coerceAtLeast(0)
            progress = ((value - min) / step).coerceIn(0, this.max)
            progressTintList = android.content.res.ColorStateList.valueOf(glassPal.accent)
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(
                    (glassPal.textMain and 0x00FFFFFF) or (0x2A shl 24),
                )
            thumbTintList = android.content.res.ColorStateList.valueOf(glassPal.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = progress * step + min
                    val text = format?.invoke(v) ?: "$v$unit"
                    if (readout.text.toString() != text) {
                        readout.text = text
                        nudgeReadout()
                    }
                    if (fromUser) {
                        onChange(v)
                        onApply?.invoke()
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    holder.requestDisallowInterceptTouchEvent(true)
                }

                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        holder.addView(bar, LinearLayout.LayoutParams(0, 56, 1f).also {
            it.marginStart = 14
            it.marginEnd = 14
        })
        holder.addView(readout, LinearLayout.LayoutParams(-2, 46))
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, 90).also { it.bottomMargin = 10 })
    }

    private fun bodyField(view: android.view.View, height: Int = 60) {
        hostCol.addView(view, LinearLayout.LayoutParams(-1, height).also { it.topMargin = 10 })
    }

    /**
     * 动作按钮：圆角 [BUTTON_RADIUS]、高 64。
     *
     * @param primary accent 实底（主操作，如「检查更新」「导出诊断包」）
     * @param danger 危险色实底（恢复/删除类）
     * @param full 占满整行、文字左对齐 —— 画板 s20「操作」那 8 条、
     *             s23「重新探测平台与通道」、s13「刷新列表」都是这个形态；
     *             不传时保持「紧凑、居中」，用于页脚那种单个按钮（如 s14 的居中按钮）。
     */
    /**
     * 造一枚按钮（不挂到任何容器上，由调用方决定摆哪儿）。
     *
     * 抽出来是为了 [actionButton]（整行一条）和 [actionPair]（并排两枚）共用同一套
     * 字号 / 圆角 / 填充 / 按压反馈 —— 两处若各写一份，画板那种「白条」很快就不一致了。
     */
    private fun makeButton(text: String, primary: Boolean, danger: Boolean, full: Boolean): TextView =
        Ui.text(
            context,
            text,
            21f,
            when {
                danger -> 0xFFFFFFFF.toInt()
                primary -> glassPal.accentInk
                else -> glassPal.textMain
            },
            bold = true,
        ).apply {
            gravity = if (full) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
            setPadding(BUTTON_PAD, 12, BUTTON_PAD, 12)
            tag = ACTION_BUTTON_MARK
            val btnRadius = styleButtonRadius()
            background = when {
                danger -> oemPillBg(glassPal.danger, btnRadius)
                primary -> oemPillBg(glassPal.accent, btnRadius)
                else -> settingsSurfaceBg(glassPal.softBg, glassPal.border, btnRadius)
            }
            if (oemEnhancedMode) {
                oemAttachTactilePress(this) { glassPal.uiStyle }
            } else {
                Motion.press(this)
            }
        }

    private fun actionButton(
        text: String,
        primary: Boolean = false,
        danger: Boolean = false,
        full: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val tv = makeButton(text, primary, danger, full)
        tv.setOnClickListener { onClick() }
        hostCol.addView(tv, LinearLayout.LayoutParams(if (full) -1 else -2, 64).also {
            it.topMargin = 12
            it.bottomMargin = 16
        })
        return tv
    }

    /**
     * 并排两枚**等宽**按钮。
     *
     * 画板里 s06 底部（「立即切换」/「自定义主题色…」）、s07「视频壁纸」（「导入视频…」/
     * 「用系统选择器导入…」）都是并排两枚，不是上下两条。
     *
     * 取舍：两枚按钮**各自保留 18/24 的上下间距**（放进横向容器里就是行内留白）。
     * 看着像多余，其实是故意 —— 测试「按钮底下必须留间距」（`SettingsButtonGapTest`）
     * 是按视图树里所有带标记的按钮查的，并排按钮也算在内；
     * 若在容器里把它们的外边距抹成 0，那条回归就会失守。
     *
     * @param leftPrimary 左边那枚是不是主行动（accent 实底）
     */
    private fun actionPair(
        left: String,
        right: String,
        leftPrimary: Boolean = false,
        onLeft: () -> Unit,
        onRight: () -> Unit,
    ) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val l = makeButton(left, leftPrimary, false, false).apply { setOnClickListener { onLeft() } }
        val r = makeButton(right, false, false, false).apply { setOnClickListener { onRight() } }
        row.addView(l, LinearLayout.LayoutParams(0, 64, 1f).also {
            it.topMargin = 12; it.bottomMargin = 16
        })
        row.addView(r, LinearLayout.LayoutParams(0, 64, 1f).also {
            it.topMargin = 12; it.bottomMargin = 16; it.leftMargin = 14
        })
        hostCol.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun pillButton(
        parent: ViewGroup,
        label: String,
        primary: Boolean = false,
        onClick: () -> Unit,
    ): TextView {
        val r = styleButtonRadius()
        val tv = Ui.text(context, label, 20f, if (primary) glassPal.accentInk else glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(24, 12, 24, 12)
            background = if (primary) {
                oemPillBg(glassPal.accent, r)
            } else {
                settingsSurfaceBg(glassPal.softBg, glassPal.border, r)
            }
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            setOnClickListener { onClick() }
        }
        parent.addView(tv, LinearLayout.LayoutParams(-2, 60))
        return tv
    }

    /**
     * **两栏**正文。
     *
     * 左栏给固定宽（画板量出来的那一档），右栏吃掉剩下的宽度，中间 [gap]。
     * 两栏各自是一个纵向 LinearLayout，用 [inColumn] 把通用的排版件写进去，
     * 于是「两栏」只是容器的差别，行高 / 标签 / chips 的写法一套到底。
     *
     * @param leftW 左栏宽度（设计像素，含它自己的右内边）
     * @param block 第一参数 = 左栏，第二参数 = 右栏
     */
    private fun twoColumns(leftW: Int, gap: Int = COLUMN_GAP, block: (LinearLayout, LinearLayout) -> Unit) {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(left, LinearLayout.LayoutParams(leftW, -2))
        wrap.addView(right, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = gap })
        body.addView(wrap, LinearLayout.LayoutParams(-1, -2))
        block(left, right)
    }

    /**
     * 在某一栏里排版：期间 [section] / [row] / [note] / chip 行都写进 `col`，
     * 结束后自动切回整页（异常也会切回，不会把后面的页面带歪）。
     */
    private fun <R> inColumn(col: LinearLayout, block: () -> R): R {
        val prev = columnHost
        columnHost = col
        try {
            return block()
        } finally {
            columnHost = prev
        }
    }

    /**
     * 胶囊标签。
     *
     * 形态：**满圆角 + 同色 12% 软底 + 同色字**，高 [PILL_TAG_H]。
     * 颜色一律由调用方从调色板派生（[Palette.ok] / [Palette.textDim] / [Palette.accent] …），
     * 本文件不出现任何字面色值。
     */
    private fun pillTag(text: String, color: Int): TextView {
        val tv = Ui.text(context, text, PILL_TAG_TEXT, color, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(14, 0, 14, 0)
            background = Ui.round(
                pal.withAlpha(color, PILL_TAG_FILL_ALPHA),
                10f,
                1f,
                pal.withAlpha(color, PILL_TAG_STROKE_ALPHA),
            )
        }
        tv.layoutParams = LinearLayout.LayoutParams(-2, PILL_TAG_H)
        return tv
    }

    private fun readInt(key: String, def: Int) = prefs.intValue(key, def)

    private fun writeInt(key: String, v: Int) {
        prefs.setIntValue(key, v)
        onApply?.invoke()
    }

    /**
     * 记录一次设置变更。
     *
     * 排障场景：真机上「设置改了没生效」—— 用 `key` + `name` + `from` + `to`
     * 就能确认到底写进了哪个偏好键、旧值和新值是什么，落盘日志里可直接 `grep key=xxx`。
     *
     * @param tag 按键增强相关的用 [LogTags.KEYS]，其余用 [LogTags.SETTING]。
     */
    private fun logSetting(
        key: String,
        name: String,
        from: Any?,
        to: Any?,
        tag: String = LogTags.SETTING,
        vararg extra: Pair<String, Any?>,
    ) {
        val fields = arrayOf<Pair<String, Any?>>(
            "key" to key,
            "name" to name,
            "from" to from,
            "to" to to,
        ) + extra
        Logx.i(tag, "设置变更", *fields)
    }

    /**
     * 记录一次设置变更（滑杆/拖动类高频操作）。
     *
     * 高频刷新的设置项不能打 INFO（会刷爆车机存储），这里只进 Logcat。
     */
    private fun logSettingDebug(key: String, name: String, from: Any?, to: Any?) {
        Logx.d(LogTags.SETTING, "设置变更", "key" to key, "name" to name, "from" to from, "to" to to)
    }

    // ------------------------------------------------------------- 各页

    /** 方向盘与按键（合并原「方控仪表」桥接开关与「按键增强」）。 */
    private fun pageKeys() {
        section("方控媒体桥接")
        switchRow("方控桥接开关", prefs.flag(KEY_BRIDGE_ENABLED), height = KEY_SWITCH_ROW_H) {
            val from = prefs.flag(KEY_BRIDGE_ENABLED)
            prefs.setFlag(KEY_BRIDGE_ENABLED, it)
            logSetting(KEY_BRIDGE_ENABLED, "方控桥接开关", from, it)
            // 桥不跟着开关即时启停的话，用户会以为「开了没反应」
            MusicController.get().syncBridgePreference()
        }
        noteRaw("关闭后不再接管方向盘媒体按键，全部交还车机原厂逻辑。")

        section("按键增强")
        val keysContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderKeysContent() {
            keysContent.removeAllViews()
            if (!prefs.keysEnhanced) {
                keysContent.visibility = View.GONE
                return
            }
            keysContent.visibility = View.VISIBLE
            val prevHost = columnHost
            columnHost = keysContent
            try {
                section("语音助手 / * 键")
                keySlot("单击", prefs.voiceClickAction, { prefs.voiceClickAction = it }, prefs.voiceClickMode) {
                    prefs.voiceClickMode = it
                }
                keySlot("双击", prefs.voiceDoubleAction, { prefs.voiceDoubleAction = it }, prefs.voiceDoubleMode) {
                    prefs.voiceDoubleMode = it
                }
                keySlot("长按", prefs.voiceLongAction, { prefs.voiceLongAction = it }, prefs.voiceLongMode) {
                    prefs.voiceLongMode = it
                }
                // 车机方控走**广播**（不是 KeyEvent），真车上又没法用 adb
                // 模拟按键（shell 没权限）。所以这一页自己带一块「按键通路」自检：
                // 显示最近一次收到的按键，并能往执行端灌一次单击 / 长按，
                // 用来在车上确认「配置 → 手势 → 动作」这条链是通的。
                section("按键通路（车机广播）")
                val lastKey = prefs.stringValue(KeyActionExecutor.KEY_DIAG_LAST, "")
                kvRow(
                    "最近按键",
                    if (lastKey.isEmpty()) "还没收到（在车上按一下语音键）" else lastKey,
                    ok = lastKey.isNotEmpty(),
                )
                chipRow("自测", listOf("单击", "长按"), -1, height = KEY_ROW_H) { idx ->
                    val press = if (idx == 0) OemKeyProtocol.Press.CLICK else OemKeyProtocol.Press.LONG
                    Logx.event(LogTags.KEYS, "按键增强自测", "press" to press.name)
                    val handled = OemKeyRuntime.dispatch(
                        context = context.applicationContext ?: context,
                        event = OemKeyProtocol.OemKeyEvent(
                            keyCode = OemKeyProtocol.KEY_R_VOICE_ASSIST,
                            press = press,
                            sourceAction = "selftest",
                        ),
                        path = "selftest",
                    )
                    Logx.i(LogTags.KEYS, "按键增强自测结果", "press" to press.name, "handled" to handled)
                    renderKeysContent()
                }

                // Home 键双击。
                //
                // 车机上 Home 键短按回桌面是系统行为，双击默认开**车机自己的**最近任务。
                // 这里把双击改成打开本项目的最近任务页；接管状态与最近一次 Home 事件都
                // 显示出来，方便在车上判断「拦截通道有没有生效、走的是哪条路」。
                //
                // 增强模式**不接管**：成品里没有本项目的最近任务页（`MainActivity` /
                // `LauncherView` 都不存在），接管只会白白吃掉 Home 并把原车最近任务禁用掉。
                // 所以这一段整段藏起来，只留一行说明。
                if (!oemEnhancedMode) {
                    section("Home 键")
                    switchRow(
                        "双击 Home 打开最近任务",
                        prefs.flag(com.cardesk.launcher.core.HomeKeyRuntime.KEY_DOUBLE_RECENTS, true),
                        height = KEY_SWITCH_ROW_H,
                    ) {
                        val from = prefs.flag(com.cardesk.launcher.core.HomeKeyRuntime.KEY_DOUBLE_RECENTS, true)
                        prefs.setFlag(com.cardesk.launcher.core.HomeKeyRuntime.KEY_DOUBLE_RECENTS, it)
                        Logx.event(LogTags.HOME, "双击 Home 开关变更", "from" to from, "to" to it)
                        com.cardesk.launcher.core.HomeKeyRuntime.reset()
                        // 关掉双击映射就把车机的最近任务放回去；打开则按当前接管状态重新压制。
                        val ctx = context.applicationContext ?: context
                        runCatching {
                            com.cardesk.launcher.core.OemRecentsSuppressor.sync(ctx, prefs)
                        }.onFailure { Logx.w(LogTags.HOME, "原车最近任务同步失败", it) }
                    }
                    kvRow(
                        "Home 键接管",
                        com.cardesk.launcher.core.HomeKeyRuntime.interceptorStatus,
                        ok = com.cardesk.launcher.core.HomeKeyRuntime.interceptorActive,
                    )
                    val recentsStatus = com.cardesk.launcher.core.OemRecentsSuppressor.statusText
                    kvRow(
                        "原车最近任务",
                        recentsStatus,
                        ok = recentsStatus.startsWith("已压制") || recentsStatus.contains("未安装"),
                    )
                    val lastHome = prefs.stringValue(com.cardesk.launcher.core.HomeKeyRuntime.KEY_DIAG_LAST, "")
                    kvRow(
                        "最近 Home",
                        if (lastHome.isEmpty()) "还没收到（在车上按一下 Home 键）" else lastHome,
                        ok = lastHome.isNotEmpty(),
                    )
                    chipRow("自测", listOf("单击", "双击"), -1, height = KEY_ROW_H) { idx ->
                        Logx.event(LogTags.HOME, "Home 键自测", "index" to idx)
                        val ctx = context.applicationContext ?: context
                        // 双击 = 连续两次按压：第一下只做判定（dispatch=false），否则第一下就把
                        // 设置页关掉、第二下没地方点；第二下才是真正执行的那个。
                        val presses = if (idx == 0) 1 else 2
                        repeat(presses) { i ->
                            val dispatch = i == presses - 1
                            val action = runCatching {
                                com.cardesk.launcher.core.HomeKeyRuntime.simulate(ctx, prefs, dispatch)
                            }.getOrElse {
                                Logx.w(LogTags.HOME, "Home 键自测失败", it)
                                com.cardesk.launcher.core.HomeKeyPolicy.Action.NONE
                            }
                            Logx.i(
                                LogTags.HOME,
                                "Home 键自测结果",
                                "index" to idx,
                                "press" to (i + 1),
                                "dispatch" to dispatch,
                                "action" to action.name,
                            )
                        }
                        renderKeysContent()
                    }
                } else {
                    noteRaw("增强模式下 Home 键保持原车行为（双击仍是原车最近任务），本桌面不接管。")
                }
            } finally {
                columnHost = prevHost
            }
        }

        // 拨开「启用按键增强」后立即原地展开下方配置区，无需切页再切回，
        // 且不重建顶行开关本身，避免开关动画被打断或跳动。
        switchRow("启用按键增强", prefs.keysEnhanced, height = KEY_SWITCH_ROW_H) {
            val from = prefs.keysEnhanced
            prefs.keysEnhanced = it
            logSetting("custom_keys_enabled", "启用按键增强", from, it, LogTags.KEYS)
            renderKeysContent()
        }
        hostCol.addView(keysContent, LinearLayout.LayoutParams(-1, -2))
        renderKeysContent()
    }

    /**
     * 一个键位
     * 一行 = 键位名 + 动作选择；**只有动作是「切换驾驶模式」时**才追加「目标驾驶模式」一行。
     * 切换动作时就地显隐「目标驾驶模式」，不重建整页。
     */
    private fun keySlot(
        label: String,
        action: Int,
        onAction: (Int) -> Unit,
        mode: Int,
        onMode: (Int) -> Unit,
    ) {
        var currentAction = action
        var currentMode = mode
        val modeBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderModeBox() {
            modeBox.removeAllViews()
            if (currentAction != Prefs.ACTION_DRIVE_MODE) {
                modeBox.visibility = View.GONE
                return
            }
            modeBox.visibility = View.VISIBLE
            val prevHost = columnHost
            columnHost = modeBox
            try {
                // 画板 s02：这一行紧跟在键位行下面，标题「目标驾驶模式」+ 副标题
                // 「动作为「切换驾驶模式」时使用」，动态列出本车支持的模式。
                val keyModes = VehicleController.supportedDriveModes()
                chipRow(
                    "目标驾驶模式",
                    keyModes.map { DriveMode.chipLabel(it) },
                    driveModeIndex(keyModes, currentMode),
                    height = KEY_MODE_ROW_H,
                    subtitle = "动作为「切换驾驶模式」时使用",
                    // 画板新加的副标题，白名单里没有 → 不打标记（否则 SettingsCopyTest 误报）。
                    subtitleMarked = false,
                ) { idx ->
                    val from = currentMode
                    val to = keyModes[idx]
                    currentMode = to
                    onMode(to)
                    // 排障场景：切换驾驶模式没切过去 —— 记下目标驾驶模式
                    logSetting(
                        keyModeKey(label),
                        "$label·目标驾驶模式",
                        keyModeName(from),
                        keyModeName(to),
                        LogTags.KEYS,
                        "fromValue" to from,
                        "toValue" to to,
                    )
                }
            } finally {
                columnHost = prevHost
            }
        }

        chipRow(
            label,
            KEY_ACTION_LABELS,
            KEY_ACTION_VALUES.indexOf(currentAction).takeIf { it >= 0 } ?: 0,
            height = KEY_ROW_H,
        ) { idx ->
            val from = currentAction
            val to = KEY_ACTION_VALUES[idx]
            currentAction = to
            onAction(to)
            // 排障场景：方向盘按键改绑后没反应 —— 记下键名与改绑前后的动作
            logSetting(
                keyActionKey(label),
                label,
                keyActionName(from),
                keyActionName(to),
                LogTags.KEYS,
                "fromValue" to from,
                "toValue" to to,
            )
            renderModeBox()
        }
        hostCol.addView(modeBox, LinearLayout.LayoutParams(-1, -2))
        renderModeBox()
    }

    /** 按键动作值 → 中文名（日志用，认不出来就回显原值）。 */
    private fun keyActionName(value: Int): String {
        val index = KEY_ACTION_VALUES.indexOf(value)
        return if (index >= 0) KEY_ACTION_LABELS[index] else value.toString()
    }

    /** 驾驶模式值 → 中文名（日志用，认不出来就回显原值）。 */
    private fun keyModeName(value: Int): String =
        if (DriveMode.normalizeModeId(value) != DriveMode.SELECTION_NONE) DriveMode.fullLabel(value) else value.toString()

    /** 键位名 → 持久化键名（按键动作），日志用。 */
    private fun keyActionKey(label: String): String = when (label) {
        "单击" -> "voice_click_action"
        "双击" -> "voice_double_action"
        "长按" -> "voice_long_action"
        else -> "key_action_$label"
    }

    /** 键位名 → 持久化键名（目标驾驶模式），日志用。 */
    private fun keyModeKey(label: String): String = when (label) {
        "单击" -> "voice_click_mode"
        "双击" -> "voice_double_mode"
        "长按" -> "voice_long_mode"
        else -> "key_mode_$label"
    }

    /** 取值 → 动态驾驶模式清单下标（未配置/不在清单内时回落第 0 项）。 */
    private fun driveModeIndex(modes: IntArray, value: Int): Int {
        val norm = DriveMode.normalizeModeId(value)
        val index = modes.indexOf(norm)
        return if (index >= 0) index else 0
    }

    /** 外部修改槽位 / 状态栏生效应用 / Dock 快捷应用后刷新「Dock 与导航栏」页。 */
    fun refreshDockPage() {
        if (selectedKey == "dock" || selectedKey == "quickapps") select(selectedKey)
    }

    private fun appLabelOf(pkg: String): String? {
        if (pkg.isBlank()) return null
        val pm = context.packageManager
        return runCatching {
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull()
    }

    /** 桌面自启（case "autostart"）。 */
    private fun autostartBody() {
        // 这个开关**接上实现**了。
        //
        // 之前它写进 `desktop_boot_autostart` 就没人读 —— 但其实**功能一直存在**：
        // BootReceiver 开机时会显式拉一次桌面（兜底那些不主动 re-launch HOME 的车机），
        // 只是没有开关管它。现在由用户决定要不要开：
        // - 开（默认）：开机照旧拉桌面（跟今天一模一样）；
        // - 关：开机不显式拉桌面。
        switchRow("桌面开机启动", prefs.bootAutostart) {
            val from = prefs.bootAutostart
            prefs.bootAutostart = it
            logSetting("desktop_boot_autostart", "桌面开机启动", from, it)
        }
    }

    /**
     * 启动与开机（把「桌面自启」并进来）。
     *
     * ## 为什么合并
     *
     * 「桌面开机启动」和「启动后投屏 / 切驾驶模式」讲的是**同一件事**：
     * 开机时桌面要干什么。原先分两页，用户为了改一个开关要来回点。
     *
     * 「桌面开机启动」只有 1 个开关，单开一页太浪费。
     */
    private fun pageBoot() {
        section("开机自启")
        autostartBody()
        noteRaw("关闭「桌面开机启动」后，开机停在系统桌面，需要手动打开 CarDesk。")
    }

    // =========================================================================
    // OEM 增强模式：7 页双风格合并页面（外观与日夜 / 壁纸与歌词 / 音乐与小咔 / 更新与插件 / 维护与重启 / 高级与关于）
    // =========================================================================

    /**
     * 合并页顶部分段 Tab 切换条：
     * - **Muse-Flow**：悬浮大胶囊轨道 + 1px 顶部高光激活胶囊 + 弹簧触感；
     * - **特斯拉极简**：全宽水平分段控制条（Tesla Segmented Control），等宽哑光分格。
     */
    private fun subTabBar(pageKey: String, tabs: List<String>, activeIndex: Int) {
        val isMuse = glassPal.isMuse
        val track = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(6, 6, 6, 6)
            background = settingsSurfaceBg(
                fill = glassPal.softBg,
                stroke = glassPal.border,
                radius = if (isMuse) 999f else 12f,
                specular = false,
            )
        }
        tabs.forEachIndexed { idx, label ->
            val selected = idx == activeIndex
            val tabView = Ui.text(
                context,
                label,
                21f,
                when {
                    selected && isMuse -> glassPal.accent
                    selected -> glassPal.textMain
                    else -> glassPal.textSub
                },
                bold = selected,
            ).apply {
                gravity = Gravity.CENTER
                setPadding(28, 0, 28, 0)
                background = if (selected) {
                    settingsSurfaceBg(
                        fill = glassPal.elevatedBg,
                        stroke = if (isMuse) glassPal.accentBorder else glassPal.border,
                        radius = if (isMuse) 999f else 9f,
                        specular = isMuse,
                    )
                } else {
                    null
                }
                oemAttachTactilePress(this) { glassPal.uiStyle }
                setOnClickListener {
                    if (activeIndex != idx) {
                        activeSubTabs[pageKey] = idx
                        select(pageKey)
                    }
                }
            }
            val lp = if (isMuse) {
                LinearLayout.LayoutParams(-2, 54).also { if (idx > 0) it.leftMargin = 4 }
            } else {
                LinearLayout.LayoutParams(0, 54, 1f).also { if (idx > 0) it.leftMargin = 4 }
            }
            track.addView(tabView, lp)
        }
        hostCol.addView(
            track,
            LinearLayout.LayoutParams(if (isMuse) -2 else -1, 66).also {
                it.topMargin = 4
                it.bottomMargin = 18
            },
        )
    }

    /** 视觉与座舱 ①：外观与日夜（双 UI 风格切换 + 4 套四字主题色 + 日夜切换 + 胎压字号 / 03 车模编号）。 */
    private fun pageAppearance() {
        val curStyle = OemThemeConfig.style
        val curTheme = OemThemeConfig.theme

        // 1. UI 风格二选一（Muse-Flow 默认 vs 特斯拉极简）
        section("界面风格")
        val styleRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        OemUiStyle.values().forEachIndexed { idx, style ->
            val selected = style == curStyle
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(22, 18, 22, 18)
                background = settingsSurfaceBg(
                    fill = if (selected) glassPal.accentSoft else glassPal.softBg,
                    stroke = if (selected) glassPal.accentBorder else glassPal.border,
                    radius = if (style == OemUiStyle.MUSE_FLOW) 20f else 12f,
                    specular = style == OemUiStyle.MUSE_FLOW,
                )
                oemAttachTactilePress(this) { style }
                setOnClickListener {
                    if (OemThemeConfig.setStyle(context, style)) {
                        logSetting("oem_ui_style", "界面风格", curStyle.id, style.id)
                        onThemeOrStyleChanged?.invoke() ?: run {
                            pal = withHighContrastText(basePal)
                            buildNavTree()
                        }
                    }
                }
            }
            // 迷你风格图示徽章
            val previewPill = FrameLayout(context).apply {
                background = settingsSurfaceBg(
                    fill = glassPal.cardBg,
                    stroke = if (selected) glassPal.accentBorder else glassPal.border,
                    radius = if (style == OemUiStyle.MUSE_FLOW) 14f else 6f,
                    specular = style == OemUiStyle.MUSE_FLOW,
                )
                val bar = View(context).apply {
                    background = oemPillBg(if (selected) glassPal.accent else glassPal.textSub, 999f)
                }
                addView(
                    bar,
                    FrameLayout.LayoutParams(
                        if (style == OemUiStyle.MUSE_FLOW) 22 else 4,
                        if (style == OemUiStyle.MUSE_FLOW) 8 else 22,
                        if (style == OemUiStyle.MUSE_FLOW) Gravity.CENTER else Gravity.START or Gravity.CENTER_VERTICAL,
                    ).also { if (style != OemUiStyle.MUSE_FLOW) it.leftMargin = 8 },
                )
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val titleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(
                Ui.text(context, style.label, 24f, if (selected) glassPal.accent else glassPal.textMain, bold = true),
                LinearLayout.LayoutParams(-2, -2),
            )
            if (style == OemUiStyle.MUSE_FLOW) {
                val defaultTag = Ui.text(context, "默认", 18f, glassPal.accent, bold = true).apply {
                    setPadding(12, 3, 12, 3)
                    background = oemPillBg(glassPal.accentSoft, 999f)
                }
                titleRow.addView(defaultTag, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 })
            }
            textCol.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
            textCol.addView(
                Ui.text(context, style.subtitle, 18f, glassPal.textSub),
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 },
            )
            val checkView = Ui.text(
                context,
                if (selected) "✓" else "",
                24f,
                glassPal.accent,
                bold = true,
            ).apply { gravity = Gravity.CENTER }

            card.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(checkView, LinearLayout.LayoutParams(32, -2))

            styleRow.addView(
                card,
                LinearLayout.LayoutParams(0, 108, 1f).also {
                    if (idx > 0) it.leftMargin = 16
                },
            )
        }
        hostCol.addView(styleRow, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 10 })

        // 2. 五套主题配色（含第 5 套极夜萤绿，单行五列排布，日夜自动适配）
        section("主题配色")
        val themeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        OemColorTheme.values().forEachIndexed { idx, theme ->
            val selected = theme == curTheme
            val accentCol = if (glassPal.night) theme.swatchNight else theme.swatchDay
            val previewBg = if (glassPal.night) theme.previewBgNight else theme.previewBgDay
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(16, 14, 16, 14)
                background = settingsSurfaceBg(
                    fill = if (selected) glassPal.accentSoft else glassPal.softBg,
                    stroke = if (selected) accentCol else glassPal.border,
                    radius = styleRowRadius(),
                    specular = glassPal.isMuse,
                )
                oemAttachTactilePress(this) { glassPal.uiStyle }
                setOnClickListener {
                    if (OemThemeConfig.setTheme(context, theme)) {
                        logSetting("oem_color_theme", "主题配色", curTheme.id, theme.id)
                        onThemeOrStyleChanged?.invoke() ?: run {
                            pal = withHighContrastText(basePal)
                            buildNavTree()
                        }
                    }
                }
            }
            val topLine = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val swatchWrap = FrameLayout(context).apply {
                background = oemCardBg(context, previewBg, glassPal.border, 999f)
                val dot = View(context).apply { background = oemPillBg(accentCol, 999f) }
                addView(dot, FrameLayout.LayoutParams(15, 15, Gravity.CENTER))
            }
            val check = Ui.text(context, if (selected) "✓" else "", 20f, accentCol, bold = true).apply {
                gravity = Gravity.END
            }
            topLine.addView(swatchWrap, LinearLayout.LayoutParams(32, 32))
            topLine.addView(check, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(topLine, LinearLayout.LayoutParams(-1, -2))
            card.addView(
                Ui.text(context, theme.label, 21f, if (selected) accentCol else glassPal.textMain, bold = true).apply {
                    maxLines = 1
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 },
            )
            card.addView(
                Ui.text(context, theme.subtitle, 16f, glassPal.textSub).apply {
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
            )
            themeRow.addView(
                card,
                LinearLayout.LayoutParams(0, 142, 1f).also {
                    if (idx > 0) it.leftMargin = 10
                },
            )
        }
        hostCol.addView(themeRow, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 12 })

        // 3. 全车日夜切换（沿用日落日出默认方案）
        section("全车日夜切换")
        pageDayNight()

        // 4. 车模型号（03 / 03+）
        section("车模型号")
        chipRow("车模编号", com.cardesk.launcher.core.CarModels.MODEL_IDS, prefs.carModel) { modelId ->
            val from = prefs.carModel
            prefs.carModel = modelId
            logSetting("tpms_car_model", "车模编号", from, modelId)
            onApply?.invoke()
        }
    }

    /** 视觉与座舱 ②：壁纸与歌词（分段 Tab 切换，零冗余嵌套）。 */
    private fun pageWallpaperLyric() {
        val tab = (activeSubTabs["wallpaper_lyric"] ?: 0).coerceIn(0, 1)
        subTabBar("wallpaper_lyric", listOf("桌面壁纸", "桌面与仪表歌词"), tab)
        if (tab == 0) pageWallpaper() else pageLyric()
    }

    /** 媒体与语音：默认媒体源 +（已安装补丁版时显示）小咔 AI 语音。 */
    private fun pageMediaVoice() {
        val hasXiaoka = isPatchedXiaokaInstalled()
        if (!hasXiaoka) {
            pageMedia()
            return
        }
        val tab = (activeSubTabs["media_voice"] ?: 0).coerceIn(0, 1)
        subTabBar("media_voice", listOf("默认媒体源", "小咔 AI 语音"), tab)
        if (tab == 0) pageMedia() else pageXiaokaAi()
    }

    /** 升级与维护 ①：在线更新 / 插件安装 / 云端应用。 */
    private fun pageUpdatesPlugins() {
        val tab = (activeSubTabs["updates_plugins"] ?: 0).coerceIn(0, 2)
        subTabBar("updates_plugins", listOf("在线更新", "插件安装", "云端应用"), tab)
        when (tab) {
            0 -> pageUpdate()
            1 -> pagePlugins()
            else -> pageApkStore()
        }
    }

    /** 升级与维护 ②：清理与卸载 / 重启。 */
    private fun pageMaintRestart() {
        val tab = (activeSubTabs["maint_restart"] ?: 0).coerceIn(0, 1)
        subTabBar("maint_restart", listOf("清理与卸载", "重启"), tab)
        if (tab == 0) pageMaintenance() else pageRestart()
    }

    /** 升级与维护 ③：关于本机（默认）+ 渐进式披露（自动热点 / ADB / 诊断日志）。 */
    private fun pageAdvancedAbout() {
        val tab = (activeSubTabs["advanced_about"] ?: 0).coerceIn(0, 3)
        subTabBar("advanced_about", listOf("关于本机", "自动热点", "ADB", "诊断日志"), tab)
        when (tab) {
            0 -> pageAbout()
            1 -> pageHotspot()
            2 -> pageAdb()
            else -> pageLogs()
        }
    }

    /** 日夜模式。 */
    private fun pageDayNight() {
        val currentMode = DayNight.normalizeMode(prefs.dayNightMode)
        val todaySun = com.cardesk.launcher.core.SolarTimes.todayWindow(context, prefs)
        switchRow(
            if (oemEnhancedMode) "启用全车自动日夜切换" else "启用日夜模式同步",
            prefs.dayNightEnabled,
            subtitle = if (oemEnhancedMode) "通过车机全局日夜接口同步系统、原厂桌面与导航主题" else null,
        ) {
            val from = prefs.dayNightEnabled
            prefs.dayNightEnabled = it
            logSetting("daynight_enabled", "启用日夜模式同步", from, it)
            if (oemEnhancedMode) {
                selectKeepingScroll(selectedKey)
            }
        }
        section("切换方式")
        val modeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        cardChoice(
            "日落日出", "按当地经纬度自动计算日出日落",
            currentMode == DayNight.MODE_FOLLOW_SUN, modeRow,
        ) {
            val from = prefs.dayNightMode
            prefs.dayNightMode = DayNight.MODE_FOLLOW_SUN
            logSetting("daynight_mode", "日夜模式来源·日落日出", from, DayNight.MODE_FOLLOW_SUN)
        }
        cardChoice(
            "系统光感", "依据车机环境光感自动切换",
            currentMode == DayNight.MODE_FOLLOW_SENSOR, modeRow,
        ) {
            val from = prefs.dayNightMode
            prefs.dayNightMode = DayNight.MODE_FOLLOW_SENSOR
            logSetting("daynight_mode", "日夜模式来源·跟随光感", from, DayNight.MODE_FOLLOW_SENSOR)
        }
        cardChoice(
            "固定时间", "按设定时刻自动切换日夜",
            currentMode == DayNight.MODE_FOLLOW_TIME, modeRow,
        ) {
            val from = prefs.dayNightMode
            prefs.dayNightMode = DayNight.MODE_FOLLOW_TIME
            logSetting("daynight_mode", "日夜模式来源·跟随时间", from, DayNight.MODE_FOLLOW_TIME)
        }
        hostCol.addView(modeRow, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 14 })
        if (currentMode == DayNight.MODE_FOLLOW_SUN) {
            kvRow(
                "今日日出 / 日落",
                "${todaySun.formattedRange()}（${todaySun.sourceLabel}）",
                true,
            )
        }
        if (currentMode == DayNight.MODE_FOLLOW_TIME) {
            section("固定时间段")
            timePickerRow("白天开始", prefs.dayStartMin) {
                prefs.dayStartMin = it
            }
            timePickerRow("夜间开始", prefs.nightStartMin) {
                prefs.nightStartMin = it
            }
        }
        val night = pal.night
        val modeLabel = when (currentMode) {
            DayNight.MODE_FOLLOW_SENSOR -> "系统光感"
            DayNight.MODE_FOLLOW_TIME -> "固定时间（${DayNight.formatMinute(prefs.dayStartMin)} - ${DayNight.formatMinute(prefs.nightStartMin)}）"
            else -> "日落日出（今日 ${todaySun.formattedRange()}）"
        }
        if (oemEnhancedMode) {
            section("当前状态")
            kvRow("全车当前模式", if (night) "夜间（深色）" else "日间（浅色）", true)
            kvRow("自动切换来源", if (prefs.dayNightEnabled) modeLabel else "未启用自动切换", prefs.dayNightEnabled)
            actionButton(
                if (night) "立即切换为全车日间模式" else "立即切换为全车夜间模式",
                primary = true,
                full = false,
            ) {
                onToggleDayNight?.invoke() ?: onApply?.invoke()
            }
        } else {
            note(
                "当前：" + (if (night) "夜间（深色）" else "日间（浅色）") + " · " +
                    (if (prefs.dayNightEnabled) "已启用同步" else "未启用同步"),
            )
            actionPair(
                "立即切换",
                "自定义主题色…",
                onLeft = { onToggleDayNight?.invoke() ?: onApply?.invoke() },
                onRight = { onShowAccent?.invoke() },
            )
        }
    }

    /**
     * 一张「卡片选项」：标题 + 副标题，选中时 accent 淡底 + accent 描边。
     *
     * ## 动效
     *
     * - 整张卡片按下有反馈（整行可点，用「行」的缩放幅度）；
     * - 选中的那一项，单选圆点会「鼓一下」——
     *   但这一页随后会**整页重建**（见 [pendingRadioBump]），
     *   所以圆点要先登记、重建完再补那一下。
     *
     * ## [host]：为什么值得多一个参数
     *
     * 画板 s06 的三个来源是**横排**的。要横排就得先有一个横向容器，
     * 而 [cardChoice] 原来是直接往 [body] 里塞行的 ——
     * 所以给它一个可选的「挂到哪」：给了就等分宽度挂在那个容器里，
     * 没给就还是整行挂在 [body] 里（现在的调用只有日夜模式页那一处）。
     */
    private fun cardChoice(
        title: String,
        subtitle: String,
        selected: Boolean,
        host: LinearLayout? = null,
        onPick: () -> Unit,
    ) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = settingsSurfaceBg(
                fill = if (selected) glassPal.accentSoft else glassPal.softBg,
                stroke = if (selected) glassPal.accentBorder else glassPal.border,
                radius = styleRowRadius(),
                specular = oemEnhancedMode && glassPal.isMuse,
            )
            setPadding(20, 14, 20, 14)
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            setOnClickListener {
                pendingRadioBump = title
                onPick()
                onApply?.invoke()
                selectKeepingScroll(selectedKey)
            }
        }
        val textBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textBox.addView(
            Ui.text(context, title, ROW_TITLE, if (selected) glassPal.accent else glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        textBox.addView(
            Ui.text(context, subtitle, ROW_SUB, glassPal.textSub),
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
        )
        holder.addView(textBox, LinearLayout.LayoutParams(0, -2, 1f))
        val radio = Ui.text(context, if (selected) "●" else "○", 22f, if (selected) glassPal.accent else glassPal.textSub)
            .apply { gravity = Gravity.CENTER }
        cardRadios[title] = radio
        holder.addView(radio, LinearLayout.LayoutParams(28, -2))
        if (host != null) {
            host.addView(holder, LinearLayout.LayoutParams(0, CARD_CHOICE_H, 1f).also {
                if (host.childCount > 0) it.leftMargin = 14
            })
        } else {
            hostCol.addView(holder, LinearLayout.LayoutParams(-1, CARD_CHOICE_H))
        }
    }

    /** 时/分双滚轮。 */
    private fun timePickerRow(label: String, minutes: Int, onChange: (Int) -> Unit) {
        val openPicker = { showTimePicker(label, minutes, onChange) }
        val value = Ui.text(context, DayNight.formatMinute(minutes), 22f, glassPal.textMain, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = 52
            fontFeatureSettings = "tnum"
            setPadding(24, 10, 24, 10)
            background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            setOnClickListener { openPicker() }
        }
        row(value, label, onRowClick = openPicker)
    }

    private fun showTimePicker(title: String, minutes: Int, onChange: (Int) -> Unit) {
        Logx.event(LogTags.SETTING, "打开时间选择器", "title" to title, "current" to minutes)
        activeModal?.let { prev ->
            removeView(prev)
            activeModal = null
            activeModalDismiss = null
        }
        val overlay = FrameLayout(context)
        val scrim = View(context).apply {
            setBackgroundColor(if (glassPal.night) 0xA8000000.toInt() else 0x7A0B1220)
            isClickable = true
        }
        overlay.addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = settingsSurfaceBg(glassPal.elevatedBg, glassPal.border, stylePanelRadius())
            setPadding(32, 28, 32, 28)
            isClickable = true
        }
        overlay.addView(
            sheet,
            LayoutParams(560, -2, Gravity.CENTER).also {
                it.bottomMargin = bottomReserve.toInt()
            },
        )

        var dismissed = false
        fun dismissPicker() {
            if (dismissed) return
            dismissed = true
            if (activeModal === overlay) {
                activeModal = null
                activeModalDismiss = null
            }
            Motion.exitSheet(sheet, scrim) { (overlay.parent as? ViewGroup)?.removeView(overlay) }
        }

        activeModal = overlay
        activeModalDismiss = { dismissPicker() }
        scrim.setOnClickListener { dismissPicker() }
        sheet.addView(Ui.text(context, title, 30f, glassPal.textMain, bold = true), LinearLayout.LayoutParams(-1, -2))
        val wheels = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(16, 12, 16, 12)
        }
        fun stylePicker(np: NumberPicker) {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    np.textSize = 36f
                    np.textColor = glassPal.textMain
                }
            }
        }
        val hourPicker = NumberPicker(context).apply {
            minValue = 0
            maxValue = 23
            value = minutes / 60
            wrapSelectorWheel = false
            setFormatter { String.format("%02d", it) }
            stylePicker(this)
        }
        val minutePicker = NumberPicker(context).apply {
            minValue = 0
            maxValue = 59
            value = minutes % 60
            wrapSelectorWheel = false
            setFormatter { String.format("%02d", it) }
            stylePicker(this)
        }
        wheels.addView(hourPicker, LinearLayout.LayoutParams(0, 200, 1f))
        wheels.addView(
            Ui.text(context, ":", 48f, glassPal.textMain, bold = true).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(64, 200),
        )
        wheels.addView(minutePicker, LinearLayout.LayoutParams(0, 200, 1f))
        sheet.addView(wheels, LinearLayout.LayoutParams(-1, 224).also { it.topMargin = 20 })
        val btnRadius = styleButtonRadius()
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        buttons.addView(
            Ui.text(context, "取消", 22f, glassPal.textMain, bold = true).apply {
                gravity = Gravity.CENTER
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, btnRadius)
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                setOnClickListener {
                    Logx.event(LogTags.SETTING, "取消时间选择器", "title" to title)
                    dismissPicker()
                }
            },
            LinearLayout.LayoutParams(0, 62, 1f).also { it.rightMargin = 14 },
        )
        buttons.addView(
            Ui.text(context, "确认", 22f, pal.accentInk, bold = true).apply {
                gravity = Gravity.CENTER
                background = oemPillBg(glassPal.accent, btnRadius)
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                setOnClickListener {
                    val picked = DayNight.minuteOfDay(hourPicker.value, minutePicker.value)
                    val from = minutes
                    onChange(picked)
                    logSetting(
                        timePickerKey(title),
                        title,
                        from,
                        picked,
                    )
                    Logx.event(
                        LogTags.SETTING,
                        "确认时间选择器",
                        "title" to title,
                        "from" to from,
                        "to" to picked,
                        "text" to DayNight.formatMinute(picked),
                    )
                    dismissPicker()
                    onApply?.invoke()
                    selectKeepingScroll(selectedKey)
                }
            },
            LinearLayout.LayoutParams(0, 62, 1f),
        )
        sheet.addView(buttons, LinearLayout.LayoutParams(-1, 66).also { it.topMargin = 20 })
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        Motion.enterSheet(sheet, scrim)
    }

    /** 时间选择器标题 → 持久化键名（日志用）。 */
    private fun timePickerKey(title: String): String = when (title) {
        "白天开始" -> "daynight_day_start_min"
        "夜间开始" -> "daynight_night_start_min"
        else -> "daynight_time_$title"
    }

    /**
     * 壁纸设置（页）。
     *
     * 「浮屿」把壁纸压成了纯色底，用户明确要求
     * 「默认壁纸不要用纯色的，用风景、拟物类的」——
     * 这一页就是挑风景的入口：上面一张大预览，下面 9 张缩略图（点一下立刻换）。
     *
     * 缩略图画的是**和桌面上完全一样**的那张壁纸（同一个渲染器、同一套日夜配色），
     * 所以「缩略图里长什么样，桌面上就是什么样」。
     */
    /**
     * 壁纸设置：**两栏**。
     *
     * 左栏（598 宽）= 当前壁纸大预览 + 自定义壁纸（空框 / 预览 + 导入 / 使用 / 删除）；
     * 右栏（784 宽）= 9 张预设壁纸的 3×3 网格 + 壁纸轮播 + 视频壁纸。
     *
     * ## 以前是「一整条竖排」
     *
     * 大预览 620×349 占满整行，接着又是一块 620×349 的自定义预览，
     * 9 张预设要滚过整整两屏才看得到，轮播和视频壁纸还在更下面 ——
     * 于是验收在「首屏」只看到「当前壁纸 / 自定义壁纸」，判成「画板上的能力没有实现」。
     * 其实这些能力**一直都在**（本页原来就有），只是被两块大预览压到了折叠线以下。
     * 现在按画板分栏：左边看当前 / 自定义，右边一屏就能看到 9 张预设 + 轮播 + 视频。
     *
     * ## 缩略图尺寸跟着栏宽收
     *
     * 右栏 784 宽放 3 列 ⇒ 每格约 254（画板也是 254）。缩略图高度按画板取 107
     * （原来 172 是整行宽时的比例），三行 + 间距一共 398，右栏才塞得下轮播和视频。
     */
    private fun pageWallpaper() {
        val current = com.cardesk.launcher.core.Wallpapers.normalize(prefs.wallpaper)
        val core = com.cardesk.launcher.core.CustomWallpaper
        val galleryItems = core.listGallery(context)
        val hasDayCustom = core.hasDay(context)
        val hasNightCustom = core.hasNight(context)
        val hasCustom = hasDayCustom || hasNightCustom || galleryItems.isNotEmpty()
        val hasDayVideo = com.cardesk.launcher.core.VideoWallpaper.hasDay(context)
        val hasNightVideo = com.cardesk.launcher.core.VideoWallpaper.hasNight(context)
        val hasAnyVideo = hasDayVideo || hasNightVideo
        val usingVideo = prefs.videoWallpaperEnabled && hasAnyVideo
        val usingCustom = !usingVideo && prefs.wallpaperCustom && hasCustom
        val usingDefaultDayNight = !usingVideo && !usingCustom && prefs.wallpaperDefaultDayNight

        val activeGalleryId = prefs.wallpaperCustomActiveId.takeIf { id ->
            id.isNotBlank() && galleryItems.any { it.id == id }
        }.orEmpty()
        val dayCustomBmp = if (hasDayCustom) (core.cachedBitmap(night = false) ?: core.loadScaled(context, night = false)) else null
        val nightCustomBmp = if (hasNightCustom) (core.cachedBitmap(night = true) ?: core.loadScaled(context, night = true)) else null
        val activeCustomIsNight = activeGalleryId.isBlank() && hasCustom && core.activeSlotIsNight(context, pal.night)
        val activeCustomBmp = when {
            activeGalleryId.isNotBlank() -> core.loadGalleryBitmap(context, activeGalleryId)
                ?: dayCustomBmp
                ?: nightCustomBmp
            activeCustomIsNight -> nightCustomBmp ?: dayCustomBmp
            else -> dayCustomBmp ?: nightCustomBmp
        } ?: galleryItems.firstOrNull()?.let { core.loadGalleryBitmap(context, it.id) }

        val activeVideoIsNight = hasAnyVideo && com.cardesk.launcher.core.VideoWallpaper.activeSlotIsNight(context, pal.night)
        val dayVideoThumb = if (hasDayVideo) com.cardesk.launcher.core.VideoWallpaper.cachedThumbnail(night = false) else null
        val nightVideoThumb = if (hasNightVideo) com.cardesk.launcher.core.VideoWallpaper.cachedThumbnail(night = true) else null
        val activeVideoThumb = if (activeVideoIsNight) (nightVideoThumb ?: dayVideoThumb) else (dayVideoThumb ?: nightVideoThumb)
        val videoThumbViews = ArrayList<Pair<Boolean, android.widget.ImageView>>()
        val videoThumbPlaceholders = ArrayList<Pair<Boolean, View>>()

        var previewThumb: WallpaperThumbView? = null
        var captionView: TextView? = null
        var defaultCard: com.cardesk.launcher.ui.widget.DayNightWallpaperCardView? = null
        var defaultLabel: TextView? = null
        val thumbs = ArrayList<WallpaperThumbView>()
        val labels = ArrayList<TextView>()

        fun modeBadge(label: String, active: Boolean): TextView =
            Ui.text(
                context,
                label,
                17f,
                if (active) pal.accentInk else 0xFFF4F8FC.toInt(),
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                background = Ui.round(
                    if (active) glassPal.accent else 0xCC121826.toInt(),
                    com.cardesk.launcher.core.Shape.PILL,
                )
                setPadding(14, 5, 14, 5)
            }

        /** 渲染自定义静态壁纸的单个日/夜预览槽（左日间 / 右夜间）。 */
        fun buildStaticSlot(
            badgeLabel: String,
            bmp: android.graphics.Bitmap?,
            isActiveSlot: Boolean,
            emptyHint: String,
            onTap: () -> Unit,
        ): FrameLayout {
            val slotRadius = styleRowRadius()
            val slot = FrameLayout(context).apply {
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener { onTap() }
            }
            if (bmp != null) {
                val iv = android.widget.ImageView(context).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    background = oemCardBg(context, glassPal.cardBg, glassPal.border, slotRadius)
                    clipToOutline = true
                    setImageBitmap(bmp)
                }
                slot.addView(iv, FrameLayout.LayoutParams(-1, -1))
                val border = View(context).apply {
                    background = Ui.round(
                        0x00000000,
                        slotRadius,
                        if (isActiveSlot) 3f else 1f,
                        if (isActiveSlot) glassPal.accent else glassPal.border,
                    )
                }
                slot.addView(border, FrameLayout.LayoutParams(-1, -1))
            } else {
                val dashed = Ui.round(TRANSPARENT, slotRadius, 1.5f, glassPal.border)
                dashed.setStroke(2, glassPal.border, 10f, 7f)
                slot.background = dashed
                slot.addView(
                    Ui.text(context, emptyHint, 18f, glassPal.textSub).apply {
                        gravity = Gravity.CENTER
                        setPadding(14, 34, 14, 10)
                    },
                    FrameLayout.LayoutParams(-1, -1),
                )
            }
            slot.addView(
                modeBadge(badgeLabel, isActiveSlot),
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).also {
                    it.leftMargin = 10
                    it.topMargin = 10
                },
            )
            return slot
        }

        /** 渲染动态视频壁纸的单个日/夜封面略缩图槽（左日间 / 右夜间，与静态双槽同视觉语言）。 */
        fun buildVideoSlot(
            nightSlot: Boolean,
            badgeLabel: String,
            hasSlot: Boolean,
            sizeText: String,
            cachedBmp: android.graphics.Bitmap?,
            isActiveSlot: Boolean,
            emptyHint: String,
            onTap: () -> Unit,
        ): FrameLayout {
            val slotRadius = styleRowRadius()
            val slot = FrameLayout(context).apply {
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                setOnClickListener { onTap() }
            }
            if (hasSlot) {
                val iv = android.widget.ImageView(context).apply {
                    scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                    background = oemCardBg(context, glassPal.cardBg, glassPal.border, slotRadius)
                    clipToOutline = true
                    if (cachedBmp != null) setImageBitmap(cachedBmp)
                }
                slot.addView(iv, FrameLayout.LayoutParams(-1, -1))
                val loadingHint = Ui.text(context, "正在加载封面…", 17f, glassPal.textSub).apply {
                    gravity = Gravity.CENTER
                    visibility = if (cachedBmp != null) View.GONE else View.VISIBLE
                }
                slot.addView(loadingHint, FrameLayout.LayoutParams(-1, -1))
                if (cachedBmp == null) {
                    videoThumbViews.add(nightSlot to iv)
                    videoThumbPlaceholders.add(nightSlot to loadingHint)
                }
                val metaBadge = Ui.text(context, "▶ $sizeText", 17f, 0xFFF4F8FC.toInt(), bold = true).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(0xCC121826.toInt(), com.cardesk.launcher.core.Shape.PILL)
                    setPadding(12, 4, 12, 4)
                }
                slot.addView(
                    metaBadge,
                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).also {
                        it.rightMargin = 10
                        it.bottomMargin = 10
                    },
                )
                val border = View(context).apply {
                    background = Ui.round(
                        0x00000000,
                        slotRadius,
                        if (isActiveSlot) 3f else 1f,
                        if (isActiveSlot) glassPal.accent else glassPal.border,
                    )
                }
                slot.addView(border, FrameLayout.LayoutParams(-1, -1))
            } else {
                val dashed = Ui.round(TRANSPARENT, slotRadius, 1.5f, glassPal.border)
                dashed.setStroke(2, glassPal.border, 10f, 7f)
                slot.background = dashed
                slot.addView(
                    Ui.text(context, emptyHint, 18f, glassPal.textSub).apply {
                        gravity = Gravity.CENTER
                        setPadding(14, 34, 14, 10)
                    },
                    FrameLayout.LayoutParams(-1, -1),
                )
            }
            slot.addView(
                modeBadge(badgeLabel, isActiveSlot),
                FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).also {
                    it.leftMargin = 10
                    it.topMargin = 10
                },
            )
            return slot
        }

        /** 刷新「当前壁纸」预览 + 选中态（跨两栏）。 */
        fun refresh(index: Int, defaultMode: Boolean = usingDefaultDayNight) {
            val spec = com.cardesk.launcher.core.Wallpapers.spec(index)
            previewThumb?.let { p ->
                p.defaultDayNight = defaultMode
                p.palette = pal
                p.spec = spec
            }
            val customDesc = when {
                hasDayCustom && hasNightCustom -> "日夜双图 · 随日夜自动切换"
                hasNightCustom -> "夜间静态图"
                else -> "导入的照片"
            }
            captionView?.text = when {
                usingVideo -> when {
                    hasDayVideo && hasNightVideo -> "当前：动态视频壁纸（日夜双片 · 自动切换）"
                    hasNightVideo -> "当前：动态视频壁纸（夜间版）"
                    else -> "当前：动态视频壁纸"
                }
                usingCustom -> "当前：自定义壁纸（$customDesc）"
                defaultMode -> "当前：默认日夜壁纸 · 随日夜模式自动切换"
                else -> "当前：${spec.name} · ${spec.desc}"
            }
            defaultCard?.chosen = defaultMode
            defaultLabel?.let { lbl ->
                lbl.setTextColor(if (defaultMode) pal.accent else pal.textDim)
                lbl.typeface = Typeface.create(Typeface.DEFAULT, if (defaultMode) Typeface.BOLD else Typeface.NORMAL)
            }
            thumbs.forEachIndexed { i, t ->
                val on = !defaultMode && !usingCustom && !usingVideo && i == index
                t.chosen = on
                labels[i].setTextColor(if (on) pal.accent else pal.textDim)
                labels[i].typeface = Typeface.create(Typeface.DEFAULT, if (on) Typeface.BOLD else Typeface.NORMAL)
            }
        }

        /** 壁纸页模块化玻璃卡片容器：双风格圆角与高光边。 */
        fun wpCard(topGap: Int = 14, block: () -> Unit) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                setPadding(20, 18, 20, 18)
            }
            hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
            inColumn(card) { block() }
        }

        /** 卡片内顶栏：左侧标题 + 可选副标签，右侧可选胶囊按钮或自定义控件。 */
        fun wpCardHeader(
            title: String,
            tagText: String? = null,
            rightView: View? = null,
        ) {
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                Ui.text(context, title, 22f, glassPal.textMain, bold = true),
                LinearLayout.LayoutParams(-2, -2),
            )
            if (!tagText.isNullOrEmpty()) {
                header.addView(
                    Ui.text(context, tagText, 17f, glassPal.textSub).apply {
                        setPadding(12, 4, 12, 4)
                        background = oemCardBg(context, glassPal.cardBg, glassPal.border, com.cardesk.launcher.core.Shape.PILL)
                    },
                    LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
                )
            }
            header.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (rightView != null) {
                header.addView(rightView, LinearLayout.LayoutParams(-2, -2))
            }
            hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also {
                it.bottomMargin = 12
            })
        }

        /** 紧凑胶囊入口（卡片顶栏右侧使用，如「浏览在线壁纸 ›」「使用自定义壁纸」）。 */
        fun wpHeaderPill(label: String, primary: Boolean = true, onClick: () -> Unit): TextView =
            Ui.text(
                context,
                label,
                19f,
                if (primary) pal.accentInk else glassPal.textMain,
                bold = true,
            ).apply {
                gravity = Gravity.CENTER
                minHeight = 46
                setPadding(20, 8, 20, 8)
                val r = if (oemEnhancedMode && glassPal.isMuse) PILL else styleButtonRadius()
                background = if (primary) {
                    oemPillBg(glassPal.accent, r)
                } else {
                    oemCardBg(context, glassPal.cardBg, glassPal.border, r)
                }
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                setOnClickListener { onClick() }
            }

        /** 卡片内紧凑操作按钮（普通 / 柔和次级 / 描边危险三档）。 */
        fun wpButton(
            label: String,
            subtle: Boolean = false,
            danger: Boolean = false,
            onClick: () -> Unit,
        ): TextView = Ui.text(
            context,
            label,
            19f,
            when {
                danger -> glassPal.danger
                subtle -> glassPal.textSub
                else -> glassPal.textMain
            },
            bold = !subtle,
        ).apply {
            gravity = Gravity.CENTER
            setPadding(16, 0, 16, 0)
            tag = ACTION_BUTTON_MARK
            val r = styleButtonRadius()
            background = when {
                danger -> oemCardBg(context, glassPal.dangerSoft, glassPal.dangerBorder, r)
                subtle -> oemCardBg(context, TRANSPARENT, glassPal.border, r)
                else -> oemCardBg(context, glassPal.cardBg, glassPal.border, r)
            }
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            setOnClickListener { onClick() }
        }

        /** 卡片内水平按钮组（1～2 枚并排均分，高 52px，底部留正间距）。 */
        fun wpButtonRow(
            vararg buttons: TextView,
            height: Int = 54,
            topGap: Int = 10,
            bottomGap: Int = 6,
        ) {
            if (buttons.isEmpty()) return
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            buttons.forEachIndexed { idx, btn ->
                row.addView(btn, LinearLayout.LayoutParams(0, height, 1f).also {
                    it.bottomMargin = bottomGap
                    if (idx > 0) it.leftMargin = 10
                })
            }
            hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
        }

        twoColumns(WALLPAPER_COL_W + 24) { left, right ->
            // ------------------------------------------------------ 左栏：当前壁纸 / 自定义静态 / 壁纸轮播
            inColumn(left) {
                // ① 当前生效壁纸 + 在线壁纸入口
                wpCard(topGap = 4) {
                    wpCardHeader(
                        title = "当前壁纸",
                        rightView = wpHeaderPill("浏览在线壁纸 ›", primary = true) {
                            openOnlineWallpaperDialog()
                        },
                    )
                    val previewHolder = FrameLayout(context)
                    if (usingVideo) {
                        val iv = android.widget.ImageView(context).apply {
                            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                            clipToOutline = true
                            if (activeVideoThumb != null) setImageBitmap(activeVideoThumb)
                        }
                        previewHolder.addView(iv, FrameLayout.LayoutParams(-1, -1))
                        val loadingHint = Ui.text(context, "动态视频封面加载中…", 18f, glassPal.textSub).apply {
                            gravity = Gravity.CENTER
                            visibility = if (activeVideoThumb != null) View.GONE else View.VISIBLE
                        }
                        previewHolder.addView(loadingHint, FrameLayout.LayoutParams(-1, -1))
                        if (activeVideoThumb == null) {
                            videoThumbViews.add(activeVideoIsNight to iv)
                            videoThumbPlaceholders.add(activeVideoIsNight to loadingHint)
                        }
                        val videoBadge = Ui.text(context, "▶ 动态视频", 17f, 0xFFF4F8FC.toInt(), bold = true).apply {
                            gravity = Gravity.CENTER
                            background = Ui.round(0xCC121826.toInt(), com.cardesk.launcher.core.Shape.PILL)
                            setPadding(14, 5, 14, 5)
                        }
                        previewHolder.addView(
                            videoBadge,
                            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).also {
                                it.rightMargin = 14
                                it.bottomMargin = 14
                            },
                        )
                        val border = View(context).apply {
                            background = Ui.round(0x00000000, CARD_RADIUS, 2f, pal.accent)
                        }
                        previewHolder.addView(border, FrameLayout.LayoutParams(-1, -1))
                    } else if (usingCustom && activeCustomBmp != null) {
                        val iv = android.widget.ImageView(context).apply {
                            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
                            clipToOutline = true
                            setImageBitmap(activeCustomBmp)
                        }
                        previewHolder.addView(iv, FrameLayout.LayoutParams(-1, -1))
                        val border = View(context).apply {
                            background = Ui.round(0x00000000, CARD_RADIUS, 2f, pal.accent)
                        }
                        previewHolder.addView(border, FrameLayout.LayoutParams(-1, -1))
                    } else {
                        val p = WallpaperThumbView(
                            context,
                            com.cardesk.launcher.core.Wallpapers.spec(current),
                            pal.night,
                            pal.accent,
                        ).apply {
                            defaultDayNight = usingDefaultDayNight
                            palette = pal
                            chosen = true
                        }
                        previewThumb = p
                        previewHolder.addView(p, FrameLayout.LayoutParams(-1, -1))
                    }
                    previewHolder.addView(
                        modeBadge(if (pal.night) "当前 · 夜间模式" else "当前 · 日间模式", active = true),
                        FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).also {
                            it.leftMargin = 14
                            it.topMargin = 14
                        },
                    )
                    hostCol.addView(previewHolder, LinearLayout.LayoutParams(-1, 210))

                    val caption = Ui.text(
                        context,
                        "",
                        ROW_SUB,
                        if (usingCustom || usingVideo || usingDefaultDayNight) pal.accent else pal.textDim,
                    )
                    captionView = caption
                    hostCol.addView(caption, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })
                }

                // ② 自定义静态壁纸（日间 + 夜间并排双槽）
                wpCard(topGap = 14) {
                    wpCardHeader(
                        title = "自定义静态壁纸",
                        tagText = "随日夜切换",
                        rightView = if (hasCustom && !usingCustom) {
                            wpHeaderPill("使用自定义壁纸", primary = true) { onUseCustomWallpaper?.invoke() }
                        } else {
                            null
                        },
                    )
                    val slotsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    val daySlot = buildStaticSlot(
                        badgeLabel = if (usingCustom && !activeCustomIsNight) "日间 · 生效" else "日间静态",
                        bmp = dayCustomBmp,
                        isActiveSlot = usingCustom && !activeCustomIsNight,
                        emptyHint = if (!hasCustom) "还没有导入壁纸" else "未导入日间照片",
                        onTap = { (onPickWallpaper ?: onImportWallpaper)?.invoke() },
                    )
                    val nightSlot = buildStaticSlot(
                        badgeLabel = if (usingCustom && activeCustomIsNight) "夜间 · 生效" else "夜间静态",
                        bmp = nightCustomBmp,
                        isActiveSlot = usingCustom && activeCustomIsNight,
                        emptyHint = "未导入 · 夜间沿用日间",
                        onTap = { (onPickNightWallpaper ?: onImportNightWallpaper)?.invoke() },
                    )
                    slotsRow.addView(daySlot, LinearLayout.LayoutParams(0, 134, 1f))
                    slotsRow.addView(
                        nightSlot,
                        LinearLayout.LayoutParams(0, 134, 1f).also { it.leftMargin = 12 },
                    )
                    hostCol.addView(slotsRow, LinearLayout.LayoutParams(-1, -2))

                    wpButtonRow(
                        wpButton("批量导入照片…") { (onPickWallpaper ?: onImportWallpaper)?.invoke() },
                        wpButton(if (hasNightCustom) "更换夜间照片…" else "导入夜间照片…") {
                            (onPickNightWallpaper ?: onImportNightWallpaper)?.invoke()
                        },
                        height = 54,
                        topGap = 12,
                    )
                    val staticDeletes = ArrayList<TextView>()
                    if (hasDayCustom) {
                        staticDeletes.add(wpButton("删除自定义壁纸", danger = true) {
                            showConfirmDialog("删除日间自定义壁纸？", "删除后将清除当前日间槽位的自定义图片。", confirmLabel = "确认删除", danger = true) {
                                onDeleteCustomWallpaper?.invoke()
                            }
                        })
                    }
                    if (hasNightCustom) {
                        staticDeletes.add(wpButton("删除夜间壁纸", danger = true) {
                            showConfirmDialog("删除夜间自定义壁纸？", "删除后夜间模式将自动沿用日间壁纸。", confirmLabel = "确认删除", danger = true) {
                                onDeleteCustomNightWallpaper?.invoke()
                            }
                        })
                    }
                    if (staticDeletes.isNotEmpty()) {
                        wpButtonRow(*staticDeletes.toTypedArray(), height = 50, topGap = 6)
                    }
                    if (galleryItems.isNotEmpty()) {
                        val galHeader = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        galHeader.addView(
                            Ui.text(context, "已导入壁纸库（${galleryItems.size} 张）", 19f, glassPal.textMain, bold = true),
                            LinearLayout.LayoutParams(0, -2, 1f),
                        )
                        galHeader.addView(
                            Ui.text(context, "点击即可应用", 17f, glassPal.textSub),
                            LinearLayout.LayoutParams(-2, -2),
                        )
                        hostCol.addView(galHeader, LinearLayout.LayoutParams(-1, -2).also {
                            it.topMargin = 14
                            it.bottomMargin = 8
                        })
                        val strip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                        val cellRadius = styleButtonRadius()
                        galleryItems.forEachIndexed { idx, item ->
                            val isAct = usingCustom && item.id == activeGalleryId
                            val thumbBmp = core.loadThumb(context, item.id)
                            val cell = FrameLayout(context).apply {
                                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                                setOnClickListener { onSelectCustomGalleryWallpaper?.invoke(item.id) }
                            }
                            val iv = android.widget.ImageView(context).apply {
                                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                                background = oemCardBg(context, glassPal.cardBg, glassPal.border, cellRadius)
                                clipToOutline = true
                                if (thumbBmp != null) setImageBitmap(thumbBmp)
                            }
                            cell.addView(iv, FrameLayout.LayoutParams(-1, -1))
                            val bd = View(context).apply {
                                background = Ui.round(
                                    0x00000000,
                                    cellRadius,
                                    if (isAct) 3f else 1f,
                                    if (isAct) glassPal.accent else glassPal.border,
                                )
                            }
                            cell.addView(bd, FrameLayout.LayoutParams(-1, -1))
                            if (isAct) {
                                cell.addView(
                                    modeBadge("当前", active = true),
                                    FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).also {
                                        it.leftMargin = 6
                                        it.bottomMargin = 6
                                    },
                                )
                            }
                            val delBtn = Ui.text(context, "×", 22f, 0xFFF4F8FC.toInt(), bold = true).apply {
                                gravity = Gravity.CENTER
                                background = Ui.round(0xCC121826.toInt(), 20f)
                                setOnClickListener {
                                    showConfirmDialog("移除这张导入壁纸？", "移除后将从本地壁纸库与轮播列表中删除。", confirmLabel = "确认移除", danger = true) {
                                        onDeleteCustomGalleryWallpaper?.invoke(item.id)
                                    }
                                }
                            }
                            cell.addView(
                                delBtn,
                                FrameLayout.LayoutParams(40, 40, Gravity.TOP or Gravity.END).also {
                                    it.topMargin = 5
                                    it.rightMargin = 5
                                },
                            )
                            strip.addView(
                                cell,
                                LinearLayout.LayoutParams(164, 98).also {
                                    if (idx > 0) it.leftMargin = 10
                                },
                            )
                        }
                        val hScroll = android.widget.HorizontalScrollView(context).apply {
                            isHorizontalScrollBarEnabled = false
                            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                            addView(strip, FrameLayout.LayoutParams(-2, -2))
                        }
                        hostCol.addView(hScroll, LinearLayout.LayoutParams(-1, 104))
                    }
                }

                // ③ 静态壁纸轮播（支持选择内置预设 / 已导入壁纸 / 混合轮播）
                wpCard(topGap = 14) {
                    wpCardHeader(title = "壁纸轮播")
                    switchRow(
                        "自动轮播",
                        prefs.wallpaperCarousel,
                        "每隔一段时间自动换一张静态壁纸",
                        height = 56,
                    ) { on ->
                        prefs.wallpaperCarousel = on
                        logSetting(
                            "design_wallpaper_carousel", "壁纸轮播",
                            !on, on, LogTags.SETTING,
                        )
                        onWallpaperCarouselChange?.invoke(on)
                    }
                    val intervalOptions = com.cardesk.launcher.core.WallpaperCarousel.INTERVAL_SECONDS
                        .map { if (it >= 60) "${it / 60} 分钟" else "$it 秒" }
                    val currentInterval = com.cardesk.launcher.core.WallpaperCarousel
                        .normalizeInterval(prefs.wallpaperCarouselIntervalSec)
                    var selectedIdx = intervalOptions.indexOf(
                        if (currentInterval >= 60) "${currentInterval / 60} 分钟" else "$currentInterval 秒",
                    ).coerceAtLeast(0)
                    val intervalRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    intervalRow.addView(
                        Ui.text(context, "轮播间隔", 20f, glassPal.textMain, bold = true),
                        LinearLayout.LayoutParams(-2, -2),
                    )
                    intervalRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                    val pillRadius = if (oemEnhancedMode && glassPal.isMuse) PILL else styleButtonRadius()
                    val pillViews = ArrayList<TextView>()
                    fun paintIntervalPills() {
                        pillViews.forEachIndexed { idx, tv ->
                            val on = idx == selectedIdx
                            tv.setTextColor(if (on) glassPal.accent else glassPal.textSub)
                            tv.background = if (on) {
                                oemCardBg(context, glassPal.accentSoft, glassPal.accentBorder, pillRadius)
                            } else {
                                oemCardBg(context, glassPal.cardBg, glassPal.border, pillRadius)
                            }
                        }
                    }
                    intervalOptions.forEachIndexed { idx, label ->
                        val tv = Ui.text(context, label, 18f, glassPal.textSub, bold = true).apply {
                            gravity = Gravity.CENTER
                            setPadding(16, 0, 16, 0)
                            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                            setOnClickListener {
                                if (selectedIdx == idx) return@setOnClickListener
                                selectedIdx = idx
                                paintIntervalPills()
                                val sec = com.cardesk.launcher.core.WallpaperCarousel.INTERVAL_SECONDS[idx]
                                prefs.wallpaperCarouselIntervalSec = sec
                                logSetting(
                                    "design_wallpaper_carousel_interval", "轮播间隔",
                                    currentInterval, sec, LogTags.SETTING,
                                )
                            }
                        }
                        pillViews.add(tv)
                        intervalRow.addView(
                            tv,
                            LinearLayout.LayoutParams(-2, 46).also {
                                if (idx > 0) it.leftMargin = 8
                            },
                        )
                    }
                    paintIntervalPills()
                    hostCol.addView(intervalRow, LinearLayout.LayoutParams(-1, 56).also {
                        it.topMargin = 6
                    })

                    // 轮播来源选择：内置预设 / 已导入壁纸 / 预设 + 已导入
                    val sourceKeys = com.cardesk.launcher.core.WallpaperCarousel.SOURCE_KEYS
                    var activeSource = prefs.wallpaperCarouselSource
                    val sourceRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    sourceRow.addView(
                        Ui.text(context, "轮播来源", 20f, glassPal.textMain, bold = true),
                        LinearLayout.LayoutParams(-2, -2),
                    )
                    sourceRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
                    val sourcePills = ArrayList<TextView>()
                    val customPickerBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

                    fun paintSourcePills() {
                        sourceKeys.forEachIndexed { idx, key ->
                            val on = key == activeSource
                            val tv = sourcePills[idx]
                            tv.setTextColor(if (on) glassPal.accent else glassPal.textSub)
                            tv.background = if (on) {
                                oemCardBg(context, glassPal.accentSoft, glassPal.accentBorder, pillRadius)
                            } else {
                                oemCardBg(context, glassPal.cardBg, glassPal.border, pillRadius)
                            }
                        }
                        customPickerBox.visibility = if (
                            galleryItems.isNotEmpty() || activeSource != com.cardesk.launcher.core.WallpaperCarousel.SOURCE_PRESET
                        ) {
                            View.VISIBLE
                        } else {
                            View.GONE
                        }
                    }

                    sourceKeys.forEachIndexed { idx, key ->
                        val tv = Ui.text(
                            context,
                            com.cardesk.launcher.core.WallpaperCarousel.sourceLabel(key),
                            18f,
                            glassPal.textSub,
                            bold = true,
                        ).apply {
                            gravity = Gravity.CENTER
                            setPadding(16, 0, 16, 0)
                            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                            setOnClickListener {
                                if (activeSource == key) return@setOnClickListener
                                val prev = activeSource
                                activeSource = key
                                prefs.wallpaperCarouselSource = key
                                if (key != com.cardesk.launcher.core.WallpaperCarousel.SOURCE_PRESET &&
                                    !prefs.wallpaperCarouselCustomConfigured &&
                                    galleryItems.isNotEmpty()
                                ) {
                                    prefs.wallpaperCarouselCustomIds = galleryItems.map { it.id }
                                }
                                paintSourcePills()
                                logSetting("design_wallpaper_carousel_source", "轮播来源", prev, key, LogTags.SETTING)
                                onWallpaperCarouselChange?.invoke(prefs.wallpaperCarousel)
                            }
                        }
                        sourcePills.add(tv)
                        sourceRow.addView(
                            tv,
                            LinearLayout.LayoutParams(-2, 46).also {
                                if (idx > 0) it.leftMargin = 8
                            },
                        )
                    }
                    hostCol.addView(sourceRow, LinearLayout.LayoutParams(-1, 56).also {
                        it.topMargin = 6
                    })

                    val galleryIdSet = galleryItems.map { it.id }.toSet()
                    val selectedCustomSet = LinkedHashSet<String>().apply {
                        val saved = prefs.wallpaperCarouselCustomIds.filter { it in galleryIdSet }
                        if (prefs.wallpaperCarouselCustomConfigured) {
                            addAll(saved)
                        } else {
                            addAll(if (saved.isNotEmpty()) saved else galleryItems.map { it.id })
                        }
                    }
                    if (galleryItems.isEmpty()) {
                        val emptyRow = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        emptyRow.addView(
                            Ui.text(context, "暂无已导入壁纸，请先批量导入照片", 18f, glassPal.textSub),
                            LinearLayout.LayoutParams(0, -2, 1f),
                        )
                        emptyRow.addView(
                            wpHeaderPill("去导入…", primary = false) {
                                (onPickWallpaper ?: onImportWallpaper)?.invoke()
                            },
                            LinearLayout.LayoutParams(-2, -2),
                        )
                        customPickerBox.addView(emptyRow, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10 })
                    } else {
                        val pickCountTv = Ui.text(context, "", 18f, glassPal.textSub, bold = true)
                        val tileRefMap = LinkedHashMap<String, Triple<android.widget.ImageView, View, TextView>>()
                        val cellRadius = styleButtonRadius()

                        fun persistAndPaintCustomSelection() {
                            val ordered = galleryItems.map { it.id }.filter { it in selectedCustomSet }
                            prefs.wallpaperCarouselCustomIds = ordered
                            prefs.wallpaperCarouselCustomConfigured = true
                            pickCountTv.text = "轮播导入壁纸（已选 ${ordered.size}/${galleryItems.size}）"
                            for (item in galleryItems) {
                                val ref = tileRefMap[item.id] ?: continue
                                val on = item.id in selectedCustomSet
                                ref.first.alpha = if (on) 1f else 0.48f
                                ref.second.background = Ui.round(
                                    0x00000000,
                                    cellRadius,
                                    if (on) 3f else 1f,
                                    if (on) glassPal.accent else glassPal.border,
                                )
                                ref.third.text = if (on) "✓" else ""
                                ref.third.background = if (on) {
                                    Ui.round(glassPal.accent, 16f)
                                } else {
                                    Ui.round(0x88121826.toInt(), 16f, 1.5f, 0x77FFFFFF)
                                }
                            }
                        }

                        val pickHeader = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        pickHeader.addView(pickCountTv, LinearLayout.LayoutParams(0, -2, 1f))
                        val selectAllMini = Ui.text(context, "全选", 18f, glassPal.accent, bold = true).apply {
                            gravity = Gravity.CENTER
                            setPadding(16, 6, 16, 6)
                            background = oemCardBg(context, glassPal.cardBg, glassPal.border, pillRadius)
                            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                            setOnClickListener {
                                galleryItems.forEach { selectedCustomSet.add(it.id) }
                                if (activeSource == com.cardesk.launcher.core.WallpaperCarousel.SOURCE_PRESET) {
                                    activeSource = com.cardesk.launcher.core.WallpaperCarousel.SOURCE_CUSTOM
                                    prefs.wallpaperCarouselSource = activeSource
                                    paintSourcePills()
                                }
                                persistAndPaintCustomSelection()
                                onWallpaperCarouselChange?.invoke(prefs.wallpaperCarousel)
                            }
                        }
                        val clearMini = Ui.text(context, "清空", 18f, glassPal.textSub, bold = true).apply {
                            gravity = Gravity.CENTER
                            setPadding(16, 6, 16, 6)
                            background = oemCardBg(context, glassPal.cardBg, glassPal.border, pillRadius)
                            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                            setOnClickListener {
                                selectedCustomSet.clear()
                                persistAndPaintCustomSelection()
                                onWallpaperCarouselChange?.invoke(prefs.wallpaperCarousel)
                            }
                        }
                        pickHeader.addView(selectAllMini, LinearLayout.LayoutParams(-2, 42))
                        pickHeader.addView(clearMini, LinearLayout.LayoutParams(-2, 42).also { it.leftMargin = 8 })
                        customPickerBox.addView(pickHeader, LinearLayout.LayoutParams(-1, -2).also {
                            it.topMargin = 12
                            it.bottomMargin = 8
                        })

                        val pickStrip = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                        galleryItems.forEachIndexed { idx, item ->
                            val thumbBmp = core.loadThumb(context, item.id)
                            val cell = FrameLayout(context).apply {
                                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                            }
                            val iv = android.widget.ImageView(context).apply {
                                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                                background = oemCardBg(context, glassPal.cardBg, glassPal.border, cellRadius)
                                clipToOutline = true
                                if (thumbBmp != null) setImageBitmap(thumbBmp)
                            }
                            val bd = View(context)
                            val chk = Ui.text(context, "", 18f, pal.accentInk, bold = true).apply {
                                gravity = Gravity.CENTER
                            }
                            cell.addView(iv, FrameLayout.LayoutParams(-1, -1))
                            cell.addView(bd, FrameLayout.LayoutParams(-1, -1))
                            cell.addView(
                                chk,
                                FrameLayout.LayoutParams(32, 32, Gravity.TOP or Gravity.END).also {
                                    it.topMargin = 6
                                    it.rightMargin = 6
                                },
                            )
                            tileRefMap[item.id] = Triple(iv, bd, chk)
                            cell.setOnClickListener {
                                if (!selectedCustomSet.add(item.id)) {
                                    selectedCustomSet.remove(item.id)
                                } else if (activeSource == com.cardesk.launcher.core.WallpaperCarousel.SOURCE_PRESET) {
                                    activeSource = com.cardesk.launcher.core.WallpaperCarousel.SOURCE_CUSTOM
                                    prefs.wallpaperCarouselSource = activeSource
                                    paintSourcePills()
                                    com.cardesk.launcher.core.log.LogTools.toast(context, "轮播来源已切换为：已导入壁纸")
                                }
                                persistAndPaintCustomSelection()
                                onWallpaperCarouselChange?.invoke(prefs.wallpaperCarousel)
                            }
                            pickStrip.addView(
                                cell,
                                LinearLayout.LayoutParams(148, 88).also {
                                    if (idx > 0) it.leftMargin = 10
                                },
                            )
                        }
                        val pickScroll = android.widget.HorizontalScrollView(context).apply {
                            isHorizontalScrollBarEnabled = false
                            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                            addView(pickStrip, FrameLayout.LayoutParams(-2, -2))
                        }
                        customPickerBox.addView(pickScroll, LinearLayout.LayoutParams(-1, 94))
                        pickCountTv.text = "轮播导入壁纸（已选 ${selectedCustomSet.size}/${galleryItems.size}）"
                        for (item in galleryItems) {
                            val ref = tileRefMap[item.id] ?: continue
                            val on = item.id in selectedCustomSet
                            ref.first.alpha = if (on) 1f else 0.48f
                            ref.second.background = Ui.round(
                                0x00000000,
                                cellRadius,
                                if (on) 3f else 1f,
                                if (on) glassPal.accent else glassPal.border,
                            )
                            ref.third.text = if (on) "✓" else ""
                            ref.third.background = if (on) {
                                Ui.round(glassPal.accent, 16f)
                            } else {
                                Ui.round(0x88121826.toInt(), 16f, 1.5f, 0x77FFFFFF)
                            }
                        }
                    }
                    paintSourcePills()
                    hostCol.addView(customPickerBox, LinearLayout.LayoutParams(-1, -2))
                }
            }

            // ------------------------------------------------------ 右栏：默认与预设静态壁纸（已移除动态视频壁纸模块）
            inColumn(right) {
                wpCard(topGap = 4) {
                    wpCardHeader(title = "默认与预设壁纸", tagText = "点选即切换")
                    val dnCard = com.cardesk.launcher.ui.widget.DayNightWallpaperCardView(
                        context,
                        glassPal.accent,
                    ).apply {
                        chosen = usingDefaultDayNight
                        if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                        setOnClickListener {
                            if (usingDefaultDayNight) return@setOnClickListener
                            prefs.wallpaperDefaultDayNight = true
                            prefs.wallpaperCustom = false
                            prefs.videoWallpaperEnabled = false
                            prefs.videoWallpaper = false
                            logSetting(
                                "design_wallpaper_default_daynight", "壁纸", "preset/custom", "default_daynight",
                                LogTags.SETTING,
                            )
                            refresh(current, defaultMode = true)
                            onUseDefaultDayNightWallpaper?.invoke()
                            selectKeepingScroll(selectedKey)
                        }
                    }
                    val dnLbl = Ui.text(context, "默认日夜壁纸 · 自动跟随日间 / 夜间模式", 18f, glassPal.textSub).apply {
                        gravity = Gravity.CENTER
                    }
                    defaultCard = dnCard
                    defaultLabel = dnLbl
                    hostCol.addView(dnCard, LinearLayout.LayoutParams(-1, 88))
                    hostCol.addView(dnLbl, LinearLayout.LayoutParams(-1, WALLPAPER_THUMB_LABEL_H).also { it.topMargin = 4 })

                    for (r in 0 until 3) {
                        val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                        for (c in 0 until 3) {
                            val index = r * 3 + c
                            val spec = com.cardesk.launcher.core.Wallpapers.spec(index)
                            val cell = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                            val thumb = WallpaperThumbView(context, spec, pal.night, glassPal.accent).apply {
                                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
                            }
                            val label = Ui.text(context, spec.name, 18f, glassPal.textSub).apply {
                                gravity = Gravity.CENTER
                            }
                            cell.addView(thumb, LinearLayout.LayoutParams(-1, 92))
                            cell.addView(label, LinearLayout.LayoutParams(-1, WALLPAPER_THUMB_LABEL_H).also { it.topMargin = 4 })
                            line.addView(cell, LinearLayout.LayoutParams(0, -2, 1f).also {
                                if (c > 0) it.leftMargin = 12
                            })
                            thumbs.add(thumb)
                            labels.add(label)
                        }
                        hostCol.addView(line, LinearLayout.LayoutParams(-1, -2).also {
                            it.topMargin = 10
                        })
                    }

                    thumbs.forEachIndexed { index, thumb ->
                        thumb.setOnClickListener {
                            val from = prefs.wallpaper
                            val next = com.cardesk.launcher.core.Wallpapers.normalize(index)
                            if (next == from && !usingDefaultDayNight && !usingCustom && !usingVideo) return@setOnClickListener
                            prefs.wallpaperDefaultDayNight = false
                            prefs.wallpaper = next
                            logSetting(
                                "design_wallpaper_index", "壁纸", from, next, LogTags.SETTING,
                                "name" to com.cardesk.launcher.core.Wallpapers.name(next),
                            )
                            refresh(next, defaultMode = false)
                            onWallpaperChange?.invoke(next)
                            selectKeepingScroll(selectedKey)
                        }
                    }
                }
            }
        }

        // 两栏都建完再落一次选中态（网格是右栏建的，必须先有 thumb 才能刷）。
        refresh(current)

        // 后台异步加载尚未进内存缓存的视频封面略缩图，抽帧不阻塞设置页打开。
        if (videoThumbViews.isNotEmpty()) {
            val needDay = videoThumbViews.any { !it.first }
            val needNight = videoThumbViews.any { it.first }
            val appCtx = context.applicationContext ?: context
            Thread({
                val dayBmp = if (needDay) com.cardesk.launcher.core.VideoWallpaper.loadThumbnail(appCtx, night = false) else null
                val nightBmp = if (needNight) com.cardesk.launcher.core.VideoWallpaper.loadThumbnail(appCtx, night = true) else null
                post {
                    for ((isNight, iv) in videoThumbViews) {
                        val bmp = if (isNight) nightBmp else dayBmp
                        if (bmp != null && !bmp.isRecycled) {
                            iv.setImageBitmap(bmp)
                        }
                    }
                    for ((isNight, ph) in videoThumbPlaceholders) {
                        val bmp = if (isNight) nightBmp else dayBmp
                        if (bmp != null && !bmp.isRecycled) {
                            ph.visibility = View.GONE
                        } else if (ph is TextView) {
                            ph.text = "已导入视频"
                        }
                    }
                }
            }, "video-thumb-loader").start()
        }
    }

    /** 打开在线壁纸浏览弹窗（自动避让 E03 底栏并支持返回键逐级关闭）。 */
    private fun openOnlineWallpaperDialog() {
        activeModal?.let { prev ->
            removeView(prev)
            activeModal = null
            activeModalDismiss = null
        }
        val dlg = com.cardesk.launcher.ui.dialogs.OnlineWallpaperDialog(
            context = context,
            pal = pal,
            onApplied = { kind, night ->
                onOnlineWallpaperApplied?.invoke(kind, night)
            },
        ).apply {
            bottomReservePx = bottomReserve.toInt()
        }
        val closeSelf: () -> Unit = {
            if (activeModal === dlg) {
                activeModal = null
                activeModalDismiss = null
            }
            dlg.dismissAnimated { removeView(dlg) }
        }
        dlg.onClose = closeSelf
        activeModal = dlg
        activeModalDismiss = {
            if (!dlg.handleBackPress()) closeSelf()
        }
        addView(dlg, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /**
     * 卡片风格（页）：**透明度 / 颜色 / 圆角**。
     *
     * 这一页改的是**全局 token**：
     * - **透明度** → 卡面 + 卡内两层一起变透明（壁纸透得出来）；
     * - **颜色** → 换掉卡面色，卡内两层按「浮屿」的明度差规则派生；
     * - **圆角** → 卡片圆角可调，内嵌块 / 图标底**等比缩放**。
     *
     * 改动**即时生效**：设置页自己刷新预览，同时通知桌面重算 token 并刷新画面。
     */

    /** 双画中画。 */
    private fun pageDualPip() {
        switchRow("双画中画", prefs.dualPip) {
            val from = prefs.dualPip
            //
            // 开双画时主副画不能是同一个应用，否则拒绝并提示。
            if (it && !prefs.pipApp.isBlank() && prefs.pipApp == prefs.pip2App) {
                Toast.makeText(context, "双画中画请选择不同应用", Toast.LENGTH_SHORT).show()
                Logx.w(
                    LogTags.SETTING,
                    "开启双画中画被拒：主副画是同一个应用",
                    "pkg" to prefs.pipApp,
                )
                return@switchRow
            }
            prefs.dualPip = it
            logSetting("desk_dual_pip", "双画中画", from, it)
        }
        //
        // 两行分别是「一画显示应用」「二画显示应用」，右侧显示**应用名**（不是包名），
        // 没设置时显示「未设置」。
        pickerRow("一画显示应用", pipPickerValue(prefs.pipApp)) {
            // 排障场景：画中画应用选不了 / 选错 —— 记下打开了选择器
            Logx.event(LogTags.SETTING, "打开画中画应用选择器", "current" to prefs.pipApp, "secondary" to false)
            onShowPipPicker?.invoke(false)
        }
        pickerRow("二画显示应用", pipPickerValue(prefs.pip2App)) {
            Logx.event(LogTags.SETTING, "打开画中画应用选择器", "current" to prefs.pip2App, "secondary" to true)
            onShowPipPicker?.invoke(true)
        }
    }

    /**
     * 画中画选择器右侧的当前值
     * 显示**应用名**，没设置时显示「未设置」。
     */
    private fun pipPickerValue(pkg: String): String =
        if (pkg.isBlank()) "未设置" else (appLabelOf(pkg) ?: pkg)

    /**
     * Dock 快捷应用。
     *
     * Dock 最右边是一段快捷应用槽位（默认 3 个），这里进配置面板挑应用；
     * 也可以直接**长按 Dock 上的某个槽位**进同一个面板。
     */
    private fun quickAppsBody() {
        section("Dock 快捷应用")
        val assigned = prefs.dockQuickApps.filter { it.isNotEmpty() }
        // 画板 s11 只有「0 / 2 个」这一种写法。
        // 以前空集时把**值**写成「未配置」，于是行上并排出现「已配置 | 未配置」——
        // 两个状态互相矛盾（验收报告点名的 s11 问题之一）。现在永远给「N / M 个」。
        kvRow(
            "已配置",
            "${assigned.size} / ${com.cardesk.launcher.core.DockQuickApps.SLOTS} 个",
            assigned.isNotEmpty(),
        )
        actionButton("配置 Dock 快捷应用…", primary = true, full = true) {
            Logx.event(
                LogTags.SETTING,
                "打开 Dock 快捷应用配置",
                "current" to prefs.dockQuickApps.joinToString(","),
            )
            onShowDockQuickApps?.invoke()
        }
    }

    /** 自动热点（case "hotspot"）。 */
    private fun pageHotspot() {
        var alive = true
        var busy = false
        pageTeardown = { alive = false }
        val statusBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        fun renderStatus() {
            if (!alive) return
            statusBox.removeAllViews()
            val prevHost = columnHost
            columnHost = statusBox
            try {
                val apState = com.cardesk.launcher.core.HotspotController.getApState(context)
                val active = com.cardesk.launcher.core.HotspotController.isActiveState(apState)
                val ssid = com.cardesk.launcher.core.HotspotController.readSsid(context)
                val stateText = buildString {
                    append(com.cardesk.launcher.core.HotspotController.stateLabel(apState))
                    if (!ssid.isNullOrEmpty()) append(" · ").append(ssid)
                }
                kvRow("当前热点状态", stateText, ok = active)
                val lastResult = prefs.stringValue(com.cardesk.launcher.core.HotspotController.KEY_AUTO_LAST_RESULT, "")
                kvRow(
                    "最近自动执行",
                    if (lastResult.isEmpty()) "尚未执行" else lastResult,
                    ok = lastResult.contains("已开启"),
                )
            } finally {
                columnHost = prevHost
            }
        }

        switchRow("自动热点", com.cardesk.launcher.core.HotspotController.isHotspotAutoEnabled(prefs)) {
            val from = com.cardesk.launcher.core.HotspotController.isHotspotAutoEnabled(prefs)
            com.cardesk.launcher.core.HotspotController.setHotspotAutoEnabled(prefs, it)
            logSetting(com.cardesk.launcher.core.HotspotController.KEY_HOTSPOT_AUTO, "自动热点", from, it)
        }
        section("当前状态")
        hostCol.addView(statusBox, LinearLayout.LayoutParams(-1, -2))
        renderStatus()
        section("手动控制")
        fun triggerHotspot(enable: Boolean) {
            if (busy) return
            busy = true
            com.cardesk.launcher.core.HotspotController.setEnabledAsync(context, enable, "设置页手动操作") { res ->
                busy = false
                Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                if (alive) renderStatus()
            }
        }
        actionPair(
            left = "开启热点",
            right = "关闭热点",
            leftPrimary = true,
            onLeft = { triggerHotspot(true) },
            onRight = { triggerHotspot(false) },
        )
    }

    /**
     * ADB 调试页。
     *
     * 原来这一页只有一个「自动 ADB」开关（写 `adb_enabled` 一个键）。
     * 这一轮把「领克 05 调试工具 2.0」逆出来的**完整无线 ADB 链路**整合进来
     *
     * - **状态**：身份 / 开发者选项 / USB 调试 / 开发者页面 / ADB 服务 /
     *   无线端口 / 本机 5555 / 本机 IPv4 / 恢复记录 / 前置检查；
     * - **自动开关**：开机自动开调试开关、开机自动开无线端口；
     * - **操作**：开启 USB 调试 / 开启无线 ADB(5555) / 关闭无线并恢复端口 /
     *   恢复 USB 接口 / 恢复调试开关 / **恢复全部设置** / 打开原生开发者选项；
     * - **诊断**：属性清单 + USB 功能 + SELinux 上下文 + 崩溃日志，可复制。
     *
     * 「恢复全部设置」是**安全出口**：无线 ADB 开着的时候同网段任何设备都能连上车机，
     * 所以它必须显眼、好找，而且失败要如实报。
     */
    private fun pageAdb() {
        val runtime = com.cardesk.launcher.core.AdbBridge.AdbRuntime
        val controller = runtime.controller(context)
        var state = runtime.state(context)
        var support = runtime.support(context)

        // 状态行绑定：操作完成后**原地刷新**取值，不重建页面（免得滚动位置被重置）。
        val bindings = ArrayList<Pair<TextView, () -> Pair<String, Boolean>>>()

        fun live(label: String, provider: () -> Pair<String, Boolean>) {
            val (value, ok) = provider()
            bindings += kvRow(label, value, ok) to provider
        }

        fun refreshState() {
            state = runtime.state(context)
            support = runtime.support(context)
            for ((view, provider) in bindings) {
                val (value, ok) = provider()
                view.text = value
                view.setTextColor(if (ok) pal.ok else pal.textDim)
            }
        }

        // 画板 s20 是**两栏**：左「当前状态 / 自动开关」，右「操作 / 诊断」。
        // 单列排下来的实测后果（终验 B-1）：「操作」标题落到 y=984，
        // 第一个按钮被面板底裁得只剩 2px —— 首屏一个可点的按钮都没有。
        twoColumns(ADB_LEFT_W, ADB_COL_GAP) { left, right ->
            inColumn(left) {
        section("当前状态")
        live("身份") {
            val identity = "uid ${state.uid}" + if (state.platformSigned) " · 平台签名" else " · 非平台签名"
            identity to (state.uid == 1000)
        }
        live("开发者选项") { AdbDiagnostics.settingLabel(state.devSetting) to (state.devSetting == "1") }
        live("USB 调试") { AdbDiagnostics.settingLabel(state.adbSetting) to (state.adbSetting == "1") }
        live("开发者页面") {
            AdbDiagnostics.componentLabel(state.componentState) to state.componentEnabled
        }
        live("ADB 服务") {
            (if (state.adbdService.isEmpty()) "<空>" else state.adbdService) to (state.adbdService == "running")
        }
        live("无线端口") {
            (if (state.wirelessPort.isEmpty()) "未配置" else state.wirelessPort) to
                (state.wirelessPort == AdbDebug.WIRELESS_PORT)
        }
        live("本机 5555") { (if (state.portOpen) "接受连接" else "未接受连接") to state.portOpen }
        live("本机 IPv4") { state.localIp to true }
        live("恢复记录") {
            state.restoreSummary to (state.hasDebugSnapshot || state.hasUsbSnapshot || state.hasPortSnapshot)
        }
        live("前置检查") { support.reason to support.ok }

        section("自动开关")
        switchRow("自动 ADB", prefs.adbAuto) {
            val from = prefs.adbAuto
            prefs.adbAuto = it
            logSetting("adb_boot_auto", "自动 ADB", from, it)
            if (it) {
                // 立刻生效一次（开机自启由 BootReceiver 负责）
                runAdbAction("自动 ADB") { controller.enableDebug() }
            }
        }
        switchRow("无线 ADB 自启", prefs.adbWirelessAuto) {
            val from = prefs.adbWirelessAuto
            prefs.adbWirelessAuto = it
            logSetting("adb_wireless_boot_auto", "无线 ADB 自启", from, it)
            if (it) {
                runAdbAction("无线 ADB 自启") { controller.enableWirelessSession() }
            }
        }
            }
            inColumn(right) {

        val adbButtons = mutableListOf<View>()
        var adbAlive = true
        pageTeardown = {
            adbAlive = false
            adbOnResult = null
        }
        fun setAdbBusy(busy: Boolean) {
            for (b in adbButtons) {
                b.isEnabled = !busy
                b.alpha = if (busy) 0.55f else 1f
            }
        }
        fun runSafeAdb(label: String, block: () -> AdbOutcome) {
            setAdbBusy(true)
            runAdbAction(label, block)
        }

        section("ADB 与开发者调试")
        adbButtons += actionButton("开启 ADB（有线 USB 调试）", primary = true, full = true) {
            runSafeAdb("开启有线 ADB") { controller.enableUsbSession() }
        }
        adbButtons += actionButton("开启无线 ADB（5555 端口）", primary = true, full = true) {
            runSafeAdb("开启无线 ADB") { controller.enableWirelessSession() }
        }
        adbButtons += actionButton("打开开发者选项（系统调试页）", full = true) {
            Logx.event(LogTags.SETTING, "打开系统开发者选项")
            val ok = runtime.openDevSettings(context)
            if (!ok) {
                Logx.w(LogTags.SYS, "打开系统开发者选项失败", "component" to AdbDebug.COMPONENT_ACTIVITY)
                Toast.makeText(context, "未找到可用的开发者选项页面", Toast.LENGTH_SHORT).show()
            }
        }
        adbButtons += actionButton("关闭无线并恢复端口", full = true) {
            runSafeAdb("关闭无线并恢复端口") { controller.restoreWirelessSession() }
        }
        adbButtons += actionButton("恢复 USB 接口", full = true) {
            runSafeAdb("恢复 USB 接口") { controller.restoreUsb() }
        }
        adbButtons += actionButton("恢复调试开关", full = true) {
            runSafeAdb("恢复调试开关") { controller.restoreDebug() }
        }
        adbButtons += actionButton("恢复全部设置", danger = true, full = true) {
            showConfirmDialog(
                title = "确认恢复全部 ADB 设置？",
                message = "将关闭无线 ADB 端口并恢复 USB 接口与系统调试开关至默认状态。确定继续吗？",
                confirmLabel = "确认恢复",
                danger = true,
            ) {
                runSafeAdb("恢复全部设置") { controller.restoreAll() }
            }
        }

        section("诊断")
        val collapsed = if (adbDiagnosticsExpanded) View.VISIBLE else View.GONE
        val diagCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(18, 14, 18, 14)
            visibility = collapsed
        }
        val resultView = Ui.text(context, adbLastAction, 19f, glassPal.textMain).apply {
            setLineSpacing(8f, 1f)
            setTextIsSelectable(true)
            visibility = if (adbLastAction.isNotEmpty()) View.VISIBLE else View.GONE
        }
        diagCard.addView(resultView, LinearLayout.LayoutParams(-1, -2))
        val diagView = Ui.text(context, adbDiagnostics, 17f, glassPal.textSub).apply {
            setLineSpacing(6f, 1f)
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
        }
        diagCard.addView(diagView, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 8 })
        hostCol.addView(diagCard, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 10; it.bottomMargin = 8 })

        val refreshBtn = actionButton("刷新诊断", full = true) {
            adbDiagnostics = runtime.diagnostics(context)
            diagView.text = adbDiagnostics
            refreshState()
            Toast.makeText(context, "诊断已刷新", Toast.LENGTH_SHORT).show()
        }
        val copyBtn = actionButton("复制诊断", full = true) {
            val report = runtime.report(context, adbLastAction)
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CarDesk ADB 诊断", report))
                Toast.makeText(context, "诊断已复制到剪贴板", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "拿不到剪贴板服务", Toast.LENGTH_SHORT).show()
            }
        }
        refreshBtn.visibility = collapsed
        copyBtn.visibility = collapsed
        lateinit var toggleDiagBtn: TextView
        toggleDiagBtn = actionButton(
            if (adbDiagnosticsExpanded) "收起诊断详情" else "展开诊断详情",
            full = true,
        ) {
            adbDiagnosticsExpanded = !adbDiagnosticsExpanded
            if (adbDiagnosticsExpanded && adbDiagnostics.isEmpty()) {
                adbDiagnostics = runtime.diagnostics(context)
                diagView.text = adbDiagnostics
            }
            val v = if (adbDiagnosticsExpanded) View.VISIBLE else View.GONE
            diagCard.visibility = v
            refreshBtn.visibility = v
            copyBtn.visibility = v
            toggleDiagBtn.text = if (adbDiagnosticsExpanded) "收起诊断详情" else "展开诊断详情"
        }

        adbOnResult = { outcome ->
            if (adbAlive) {
                setAdbBusy(false)
                adbLastAction = if (outcome.detail.isEmpty()) {
                    outcome.title
                } else {
                    "${outcome.title}\n${outcome.detail}"
                }
                adbDiagnostics = runtime.diagnostics(context)
                resultView.text = adbLastAction
                resultView.visibility = View.VISIBLE
                diagView.text = adbDiagnostics
                refreshState()
            }
        }
            }
        }
    }

    /**
     * 在后台线程跑一次 ADB 操作，结束后回主线程刷新状态。
     *
     * 为什么必须放后台：写系统设置、切 USB 功能位、重启 adbd、等端口，
     * 任何一步都可能卡住几百毫秒到一秒多，堵在主线程上会让整页假死。
     */
    private fun runAdbAction(label: String, block: () -> AdbOutcome) {
        Logx.event(LogTags.SETTING, "ADB 操作", "action" to label)
        Thread {
            val outcome = runCatching(block).getOrElse {
                AdbOutcome(false, "操作未完成", AdbDiagnostics.describe(it))
            }
            com.cardesk.launcher.core.AdbBridge.AdbRuntime.logOutcome(label, outcome)
            post {
                adbOnResult?.invoke(outcome)
                Toast.makeText(context, outcome.title, Toast.LENGTH_LONG).show()
            }
        }.apply {
            name = "adb-action"
            isDaemon = true
        }.start()
    }

    /** 仪表歌词 + 桌面歌词字号 + 胎压。 */
    /**
     * 桌面歌词（case "desktoplyric"）。
     *
     * ## 为什么单独开一页
     *
     * 以前这些设置和仪表歌词、壁纸、胎压、车模挤在同一个页面里
     * （当时那个页面的导航名字叫「仪表歌词」，内容却大半是桌面歌词），
     * 仪表歌词的真正入口还藏在页面最底下那个「打开布局参数对话框…」按钮里 ——
     * **入口名字和内容对不上**，用户根本不知道去哪找。
     *
     * 拆成三页，各归各位：
     * - 「桌面歌词」= 这一页（桌面**自己**屏幕上显示的歌词）；
     * - 「仪表歌词」= [pageClusterLyric]（**投到副屏**的歌词）；
     * - 「车辆信息」= [pageCarInfo]（胎压 / 车模 / 数据源）。
     */
    /**
     * 歌词设置页（均衡等宽双栏卡片布局）：
     * - 左栏：① 首页中央歌词（总开关 / 布局 / 实时预览 / 字号缩放） + ② 仪表歌词投射（总开关 / 目标屏 / 投射状态）；
     * - 右栏：③ 仪表歌词位置与布局（水平/垂直位置、行数、样式、宽度） + ④ 仪表歌词字号与样式（字号、背景透明、描边、颜色）。
     *
     * 左右两栏等宽（1:1 weight）且垂直内容量接近，消除原有「左轻右重」失衡感。
     */
    private fun pageLyric() {
        fun lyricCard(topGap: Int = 16, block: () -> Unit) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                setPadding(20, 18, 20, 18)
            }
            hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
            inColumn(card) { block() }
        }

        fun lyricCardHeader(title: String, tagText: String? = null) {
            val header = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(
                Ui.text(context, title, 22f, glassPal.textMain, bold = true),
                LinearLayout.LayoutParams(-2, -2),
            )
            if (!tagText.isNullOrEmpty()) {
                header.addView(
                    Ui.text(context, tagText, 17f, glassPal.textSub).apply {
                        setPadding(12, 4, 12, 4)
                        background = oemCardBg(context, glassPal.cardBg, glassPal.border, com.cardesk.launcher.core.Shape.PILL)
                    },
                    LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
                )
            }
            hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also {
                it.bottomMargin = 10
            })
        }

        fun lyricBtn(label: String, onClick: () -> Unit): TextView =
            Ui.text(context, label, 19f, glassPal.textMain, bold = true).apply {
                gravity = Gravity.CENTER
                setPadding(16, 0, 16, 0)
                tag = ACTION_BUTTON_MARK
                background = oemCardBg(context, glassPal.cardBg, glassPal.border, styleButtonRadius())
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                setOnClickListener { onClick() }
            }

        fun lyricButtonRow(vararg buttons: TextView, topGap: Int = 10) {
            if (buttons.isEmpty()) return
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            buttons.forEachIndexed { idx, btn ->
                row.addView(btn, LinearLayout.LayoutParams(0, 54, 1f).also {
                    it.bottomMargin = 6
                    if (idx > 0) it.leftMargin = 10
                })
            }
            hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also {
                it.topMargin = topGap
            })
        }

        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        wrap.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
        wrap.addView(right, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = LYRIC_COL_GAP })
        body.addView(wrap, LinearLayout.LayoutParams(-1, -2))

        // ------------------------------------------------------------ 左栏：首页中央歌词 + 仪表歌词投射
        inColumn(left) {
            // ① 首页中央歌词
            lyricCard(topGap = 0) {
                lyricCardHeader("首页中央歌词", "桌面大字")
                val layoutOptions = com.cardesk.launcher.core.media.LyricLayout.values().toList()
                var preview: com.cardesk.launcher.ui.widget.LyricScalePreviewView? = null
                lateinit var hintView: TextView
                lateinit var positionNoteView: TextView

                switchRow("显示首页大字歌词", prefs.sceneLyricEnabled) { on ->
                    val from = prefs.sceneLyricEnabled
                    prefs.sceneLyricEnabled = on
                    logSetting("scene_lyric_enabled", "显示首页大字歌词", from, on)
                    preview?.alpha = if (on) 1f else 0.35f
                    onSceneLyricChanged?.invoke()
                }

                dropdownRow(
                    "歌词布局",
                    layoutOptions.map { it.label },
                    layoutOptions.indexOfFirst { it.key == prefs.sceneLyricLayout }.coerceAtLeast(0),
                ) { idx ->
                    val from = prefs.sceneLyricLayout
                    val to = layoutOptions[idx].key
                    prefs.sceneLyricLayout = to
                    logSettingDebug("scene_lyric_layout", "首页中央歌词布局", from, to)
                    preview?.let { p ->
                        p.layout = layoutOptions[idx]
                        p.lyricLines = lyricPreviewLines?.invoke(layoutOptions[idx])
                            ?: com.cardesk.launcher.ui.widget.LyricScalePreviewView.defaultLines(layoutOptions[idx])
                    }
                    hintView.text = layoutOptions[idx].hint
                    positionNoteView.text = layoutOptions[idx].positionHint
                    onSceneLyricChanged?.invoke()
                }
                hintView = note(layoutOptions.firstOrNull { it.key == prefs.sceneLyricLayout }?.hint ?: "")

                val curLayout = com.cardesk.launcher.core.media.LyricLayout.fromKey(prefs.sceneLyricLayout)
                preview = com.cardesk.launcher.ui.widget.LyricScalePreviewView(context).apply {
                    layout = curLayout
                    scale = prefs.sceneLyricScalePct / 100f
                    lineGapScale = prefs.sceneLyricLineGapPct / 100f
                    alpha = if (prefs.sceneLyricEnabled) 1f else 0.35f
                    lyricLines = lyricPreviewLines?.invoke(curLayout)
                        ?: com.cardesk.launcher.ui.widget.LyricScalePreviewView.defaultLines(curLayout)
                }
                hostCol.addView(preview, LinearLayout.LayoutParams(-1, LYRIC_PREVIEW_H).also { it.topMargin = 10 })

                sliderRow("字号缩放", prefs.sceneLyricScalePct, 70, 140, "%", step = 5) { v ->
                    val from = prefs.sceneLyricScalePct
                    prefs.sceneLyricScalePct = v
                    logSettingDebug("scene_lyric_scale_pct", "首页中央歌词字号", from, v)
                    preview?.scale = v / 100f
                    onSceneLyricChanged?.invoke()
                }
                sliderRow("行间距", prefs.sceneLyricLineGapPct, 50, 200, "%", step = 10) { v ->
                    val from = prefs.sceneLyricLineGapPct
                    prefs.sceneLyricLineGapPct = v
                    logSettingDebug("scene_lyric_line_gap_pct", "首页中央歌词行间距", from, v)
                    preview?.lineGapScale = v / 100f
                    onSceneLyricChanged?.invoke()
                }
                // 位置调整（水平 / 垂直偏移，设计 px）。
                //
                // 为什么用**设计像素**而不是百分比：歌词的位置是「相对整块留白」的，
                // 用户想挪的是「往左 60 个像素」这种绝对量；而且整层会按
                // `Design.scaleFor` 等比缩放，设计像素在不同分辨率上比例一致。
                sliderRow(
                    "水平位置",
                    prefs.sceneLyricOffsetX,
                    -300,
                    300,
                    "px",
                    step = 10,
                    format = { v -> if (v > 0) "右 $v" else if (v < 0) "左 ${-v}" else "居中" },
                ) { v ->
                    val from = prefs.sceneLyricOffsetX
                    prefs.sceneLyricOffsetX = v
                    logSettingDebug("scene_lyric_offset_x", "首页中央歌词水平位置", from, v)
                    onSceneLyricChanged?.invoke()
                }
                sliderRow(
                    "垂直位置",
                    prefs.sceneLyricOffsetY,
                    -300,
                    300,
                    "px",
                    step = 10,
                    format = { v -> if (v > 0) "下 $v" else if (v < 0) "上 ${-v}" else "原位" },
                ) { v ->
                    val from = prefs.sceneLyricOffsetY
                    prefs.sceneLyricOffsetY = v
                    logSettingDebug("scene_lyric_offset_y", "首页中央歌词垂直位置", from, v)
                    onSceneLyricChanged?.invoke()
                }
                // 复位：滑杆拖久了容易跑偏，给一个一键回到设计原位的出口。
                chipRow("位置复位", listOf("回到原位"), 0) { _ ->
                    val fromX = prefs.sceneLyricOffsetX
                    val fromY = prefs.sceneLyricOffsetY
                    prefs.sceneLyricOffsetX = 0
                    prefs.sceneLyricOffsetY = 0
                    logSettingDebug("scene_lyric_offset_x", "首页中央歌词水平位置", fromX, 0)
                    logSettingDebug("scene_lyric_offset_y", "首页中央歌词垂直位置", fromY, 0)
                    onSceneLyricChanged?.invoke()
                    // 重建本页，让两个滑杆的读数与滑块回到 0。
                    refreshLyricPage()
                }
                // BUG-20261205-01：歌词时间偏移微调，适配不同蓝牙/车机音频通路延迟。
                sliderRow(
                    "歌词时间微调",
                    prefs.lyricTimeOffsetMs,
                    -3000,
                    3000,
                    "ms",
                    step = 100,
                    format = { v ->
                        when {
                            v > 0 -> "提前 ${v}ms"
                            v < 0 -> "延后 ${-v}ms"
                            else -> "原速"
                        }
                    },
                ) { v ->
                    val from = prefs.lyricTimeOffsetMs
                    prefs.lyricTimeOffsetMs = v
                    com.cardesk.launcher.core.media.MusicController.get().setLyricTimeOffsetMs(v)
                    logSettingDebug("lyric_time_offset_ms", "歌词时间微调", from, v)
                }
                positionNoteView = note(
                    layoutOptions.firstOrNull { it.key == prefs.sceneLyricLayout }?.positionHint ?: "",
                )
            }

            // ② 仪表歌词投射（开关 + 目标屏 + 实时状态）
            lyricCard(topGap = 16) {
                lyricCardHeader("仪表歌词投射", "副屏 Overlay")
                switchRow("仪表 Overlay 歌词", prefs.clusterOverlayEnabled) {
                    val from = prefs.clusterOverlayEnabled
                    prefs.clusterOverlayEnabled = it
                    logSetting("desk_cluster_overlay", "仪表 Overlay 歌词", from, it)
                    ClusterLyricsService.apply(context)
                    refreshClusterStatus()
                    if (it && ClusterLyricsService.displays(context).isEmpty()) {
                        Toast.makeText(
                            context,
                            "这台车机没有向应用暴露副屏，歌词无处可投",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
                note("投射到哪块屏：")
                val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                hostCol.addView(list, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 8 })
                clusterDisplayList = list
                rebuildClusterDisplayList()

                note("当前投射状态：")
                val statusText = Ui.text(context, "", 20f, pal.textDim)
                hostCol.addView(statusText, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 6 })
                clusterStatusText = statusText

                lyricButtonRow(
                    lyricBtn("刷新屏幕列表") {
                        rebuildClusterDisplayList()
                        refreshClusterStatus()
                    },
                    lyricBtn("刷新状态") { refreshClusterStatus() },
                    topGap = 12,
                )
            }
        }

        // ------------------------------------------------------------ 右栏：仪表歌词位置布局 + 字号颜色样式
        inColumn(right) {
            // ③ 仪表歌词位置与布局
            lyricCard(topGap = 0) {
                lyricCardHeader("仪表歌词位置与布局", "坐标与形态")
                sliderRow("水平位置", prefs.overlayXPct, 0, 100, "%") {
                    val from = prefs.overlayXPct
                    prefs.overlayXPct = it
                    logSettingDebug("desk_overlay_x", "水平位置", from, it)
                    liveClusterRefresh()
                }
                sliderRow("垂直位置", prefs.overlayYPct, 0, 100, "%") {
                    val from = prefs.overlayYPct
                    prefs.overlayYPct = it
                    logSettingDebug("desk_overlay_y", "垂直位置", from, it)
                    liveClusterRefresh()
                }
                sliderRow("显示行数", prefs.clusterRows, 1, 3, " 行") {
                    val from = prefs.clusterRows
                    prefs.clusterRows = it
                    logSettingDebug("desk_cluster_rows", "显示行数", from, it)
                    liveClusterRefresh()
                }
                chipRow(
                    "面板样式",
                    com.cardesk.launcher.cluster.ClusterLyricStyles.OPTIONS.map { it.first },
                    com.cardesk.launcher.cluster.ClusterLyricStyles.indexOf(prefs.clusterStyle),
                ) { index ->
                    val from = prefs.clusterStyle
                    val to = com.cardesk.launcher.cluster.ClusterLyricStyles.OPTIONS[index].second
                    prefs.clusterStyle = to
                    logSetting("desk_cluster_style", "面板样式", from, to)
                    liveClusterRefresh()
                }
                sliderRow("模块宽度", prefs.overlayWidthPct, 10, 100, "%") {
                    val from = prefs.overlayWidthPct
                    prefs.overlayWidthPct = it
                    logSettingDebug("desk_overlay_w", "模块宽度", from, it)
                    liveClusterRefresh()
                }
            }

            // ④ 仪表歌词字号与样式
            lyricCard(topGap = 16) {
                lyricCardHeader("仪表歌词字号与样式", "外观与配色")
                sliderRow("主歌词字号", prefs.overlayMainSp, 12, 72, " px") {
                    val from = prefs.overlayMainSp
                    prefs.overlayMainSp = it
                    logSettingDebug("desk_overlay_main_sp", "主歌词字号", from, it)
                    liveClusterRefresh()
                }
                sliderRow("副歌词字号", prefs.overlaySubSp, 8, 48, " px") {
                    val from = prefs.overlaySubSp
                    prefs.overlaySubSp = it
                    logSettingDebug("desk_overlay_sub_sp", "副歌词字号", from, it)
                    liveClusterRefresh()
                }
                sliderRow("仪表背景透明度", prefs.overlayBgAlpha, 0, 100, "%") {
                    val from = prefs.overlayBgAlpha
                    prefs.overlayBgAlpha = it
                    logSettingDebug("desk_overlay_bg_alpha", "仪表背景透明度", from, it)
                    liveClusterRefresh()
                }
                switchRow("文字描边", prefs.clusterHalo) { next ->
                    val from = prefs.clusterHalo
                    prefs.clusterHalo = next
                    logSetting("desk_cluster_halo", "文字描边", from, next)
                    liveClusterRefresh()
                }
                pickerRow("主歌词颜色", clusterLyricColorLabel(0)) { onShowClusterLyricColor?.invoke(0) }
                pickerRow("副歌词颜色", clusterLyricColorLabel(1)) { onShowClusterLyricColor?.invoke(1) }
                lyricButtonRow(
                    lyricBtn("恢复跟随日夜") {
                        val fromMain = prefs.clusterLyricMainColor
                        val fromSub = prefs.clusterLyricSubColor
                        prefs.clusterLyricMainColor = 0
                        prefs.clusterLyricSubColor = 0
                        logSetting("desk_cluster_lyric_main_color", "主歌词颜色", fromMain, 0)
                        logSetting("desk_cluster_lyric_sub_color", "副歌词颜色", fromSub, 0)
                        liveClusterRefresh()
                        refreshLyricPage()
                    },
                    topGap = 12,
                )
            }
        }

        // 首次进入歌词页时立刻显示当前投射状态，不再空白等待点「刷新状态」。
        refreshClusterStatus()
    }

    /**
     * 重建「投射目标」的屏幕列表。
     *
     * 列表项就是这台车机**真正暴露给应用**的屏 ——
     * 不是「车机物理上有几块屏」，而是「Android 侧能看到几块」。
     * 这个差别很关键：仪表常常由独立 SoC / 总线驱动，
     * 对系统而言它压根不是一块 `Display`，那就**画不上去**。
     */
    private fun rebuildClusterDisplayList() {
        val list = clusterDisplayList ?: return
        list.removeAllViews()
        val rows = ClusterLyricsService.displays(context)
        if (rows.isEmpty()) {
            list.addView(
                Ui.text(
                    context,
                    "这台车机没有向应用暴露副屏。\n" +
                        "如果仪表由独立 SoC / 总线驱动，第三方窗口画不上去 —— 这不是设置问题。",
                    20f,
                    pal.textFaint,
                ),
                LinearLayout.LayoutParams(-1, -2),
            )
            return
        }
        rows.forEach { r ->
            val selected = r.id == prefs.clusterDisplayId ||
                (
                    prefs.clusterDisplayId <= 0 && r.name.isNotEmpty() &&
                        r.name.equals(prefs.clusterDisplayName, ignoreCase = true)
                    )
            val line = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                // 按压反馈：整行可选，用「行」的缩放幅度。
                Motion.press(this, MotionSpec.PRESS_SCALE_ROW)
            }
            line.addView(
                Ui.text(
                    context,
                    (if (selected) "● " else "○ ") + r.label,
                    24f,
                    // 选中态用强调色（不是 accentInk —— 那是压在强调色**底**上的字色，
                    // 这里行底是透明的，用它会变成深底深字）。
                    if (selected) pal.accent else pal.text,
                    bold = selected,
                ),
                LinearLayout.LayoutParams(0, -2, 1f),
            )
            if (r.presentation) {
                line.addView(
                    Ui.text(context, "副屏", 20f, pal.textFaint),
                    LinearLayout.LayoutParams(-2, -2).also { it.rightMargin = 18 },
                )
            }
            line.setOnClickListener {
                val from = prefs.clusterDisplayId
                prefs.clusterDisplayId = r.id
                prefs.clusterDisplayName = r.name
                logSetting("desk_cluster_display_id", "投射目标屏", from, r.id)
                // 选完就生效：不用等「应用」。
                ClusterLyricsService.refresh(context)
                rebuildClusterDisplayList()
                refreshClusterStatus()
            }
            list.addView(line, LinearLayout.LayoutParams(-1, 72))
        }
    }

    /** 就地刷新（不改窗口连接）。 */
    private fun liveClusterRefresh() {
        ClusterLyricsService.refresh(context)
        refreshClusterStatus()
    }

    /** 刷新「投射状态」那段文字。 */
    private fun refreshClusterStatus() {
        val tv = clusterStatusText ?: return
        val status = ClusterLyricsService.status(context)
        val report = status["report"] as? String ?: "未启用"
        val target = status["displayName"] as? String ?: ""
        val track = status["track"] as? String ?: ""
        val artist = status["artist"] as? String ?: ""
        val lines = status["lyricLines"] as? Int ?: 0
        tv.text = buildString {
            append("状态：").append(report)
            append('\n')
            append("目标屏：").append(if (target.isEmpty()) "未选择" else target)
            append('\n')
            append("曲目：").append(if (track.isEmpty()) "—" else "$track / $artist")
            append('\n')
            append("歌词：").append(if (lines > 0) "$lines 行" else "无")
        }
    }

    /**
     * 歌词颜色那一行的取值文案。
     *
     * 没挑过颜色（`0`）时显示「跟随日夜 · #xxxxxx」——
     * 把**当前这套日夜会用的实际色值**一起写出来。
     * 光写「跟随日夜」四个字，用户点进去之前不知道到底会是什么颜色；
     * 而这一页要解决的正是「日间看不清」，色值透明比「跟随」两个字有用得多。
     */
    private fun clusterLyricColorLabel(slot: Int): String {
        val c = if (slot == 0) prefs.clusterLyricMainColor else prefs.clusterLyricSubColor
        if (c != 0) return String.format("#%06X", c and 0xFFFFFF)
        // 用**投射服务同一个解析器**算当前是白天还是晚上 ——
        // 否则这里显示的色值和实际投到仪表上的可能对不上。
        val night = com.cardesk.launcher.core.NightResolver.resolve(prefs, context)
        val effective = if (slot == 0) ClusterLyricColors.main(night) else ClusterLyricColors.sub(night)
        return "跟随日夜 · " + String.format("#%06X", effective and 0xFFFFFF)
    }

    /**
     * 取色器选完颜色后刷新「歌词颜色」两行的标签。
     *
     * 取色器是**另一个弹层**（桌面那边开的），选完回到设置页时
     * 这两行的标签还是旧的色值，得主动刷一遍。
     */
    fun refreshClusterLyricColorLabels() {
        select("clusterlyric")
    }

    /**
     * 车辆信息（case "carinfo"）。
     *
     * ## 为什么从「仪表歌词」页里搬出来
     *
     * 胎压数字字号、车模编号等**都不是歌词**，
     * 它们管的是桌面上那块车况卡片（第134~136轮做的车门提醒 / 续航分级配色
     * 也都落在同一块卡片上）。它们混在「仪表歌词」页里，
     * 是这一页名字与内容对不上的根源之一 —— 搬到这里归位。
     */
    private fun pageCarInfo() {
        section("胎压")
        // 这个滑杆**接上实现**了 —— `prefs.deskTpmsValueSp` 现在真的
        // 喂给第一页胎压卡的渲染（`ScenePage.drawTireCard` → `scenePage.tpmsValueSp`），
        // 拖动时桌面上的胎压数字会实时变大变小。
        //
        // 之前它是写进偏好就没人读（审计标成「暂不可用」）。
        sliderRow("胎压数字字号", prefs.deskTpmsValueSp, 10, 48, " px") {
            val from = prefs.deskTpmsValueSp
            prefs.deskTpmsValueSp = it
            logSettingDebug("desk_tpms_value_sp", "胎压数字字号", from, it)
        }
        // 车型编号（键 `tpms_car_model`，默认 `03`）：仅保留 03 / 03+ 标识，
        // 车模图已内置无拉花纯深灰领克 03 数字孪生（零联网、零写实/车漆/资源包冗余项）。
        chipRow("车模编号", com.cardesk.launcher.core.CarModels.MODEL_IDS, prefs.carModel) { modelId ->
            val from = prefs.carModel
            prefs.carModel = modelId
            logSetting("tpms_car_model", "车模编号", from, modelId)
            onApply?.invoke()
        }
    }

    /** Dock 状态栏（case "dock"）+ 增强导航栏 / 槽位。 */
    /**
     * Dock 与导航栏（把「Dock 快捷应用」并进来）。
     *
     * ## 为什么合并
     *
     * 「Dock 快捷应用」讲的是 Dock 上的**槽位里放什么**，
     * 「Dock 状态栏」讲的是 Dock **本身怎么显示** —— 同一块区域的两种设置。
     *
     * 快捷应用只有 4 项（已配置 / 说明 / 一个按钮），单开一页太浪费。
     */
    /**
     * 「Dock 与导航栏」页（画板 `s11-dock.png`）：**两栏**。
     *
     * 左栏（570 宽）是「原车 Dock / 状态栏」那几个开关 + Dock 圆角 + 状态栏生效应用；
     * 右栏（800 宽）是「全局 Dock / 增强导航栏 / 下移 Dock / 导航栏样式 / 槽位 /
     * Dock 快捷应用」。画板这样分，是因为左右两栏是**两套东西**：
     * 左边调「挡住原车的东西」，右边调「CarDesk 自己的 Dock 怎么长」。
     *
     * 以前是**一整条竖排**（快捷应用在最上面，然后一路往下），
     * 一屏只看得见前四个开关，「全局 Dock / 槽位 / 快捷应用」全在折叠线以下。
     *
     * ⚠️ 已知代价：`SettingsDropdownTest.按钮底边到下一项要真的有空隙_不是零距离`
     * 断言「配置 Dock 快捷应用…」是 `body` 的**直接子 view**、且下一个兄弟是
     * 「沉浸系统导航栏」那一行 —— 那是**单列**版式才成立的写法。
     * 分栏后按钮落在右栏容器里，这条断言会抛 `NoSuchElementException`。
     * 版式按画板优先（验收口径），测试需要同步改成「按视图树递归找 + 取兄弟的行位置」。
     */
    private fun pageDock() {
        // 左右等宽卡片分区：左栏管「底部 Dock 栏」，右栏管「顶部状态栏」，层次清晰且高度均衡。
        twoColumns(690) { left, right ->
            inColumn(left) { dockLeftColumn() }
            inColumn(right) { dockRightColumn() }
        }
    }

    private fun dockCard(topGap: Int = 16, block: () -> Unit) {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.round(pal.surfaceSoft, CARD_RADIUS, 1f, Skin.GLASS_STROKE)
            setPadding(20, 16, 20, 16)
        }
        hostCol.addView(card, LinearLayout.LayoutParams(-1, -2).also {
            it.topMargin = topGap
        })
        inColumn(card) { block() }
    }

    private fun dockCardHeader(title: String, tagText: String? = null) {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            Ui.text(context, title, 18f, pal.text, bold = true),
            LinearLayout.LayoutParams(-2, -2),
        )
        if (!tagText.isNullOrEmpty()) {
            header.addView(
                Ui.text(context, tagText, 12f, pal.textDim).apply {
                    setPadding(10, 2, 10, 2)
                    background = Ui.round(pal.surfaceStrong, com.cardesk.launcher.core.Shape.PILL)
                },
                LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 10 },
            )
        }
        hostCol.addView(header, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 8 })
    }

    /** 左栏：底部 Dock 外观、按钮自定义与原车接管。 */
    private fun dockLeftColumn() {
        // ① Dock 外观与按钮（高频调节放最上面）
        dockCard(topGap = 0) {
            dockCardHeader("Dock 外观与按钮", "样式 · 圆角 · 顺序")
            chipRow(
                "Dock 样式",
                listOf("经典玻璃", "通透极简"),
                if (prefs.dockStyle == com.cardesk.launcher.core.Prefs.DOCK_STYLE_MINIMAL) 1 else 0,
            ) { idx ->
                val from = prefs.dockStyle
                val to = if (idx == 1) {
                    com.cardesk.launcher.core.Prefs.DOCK_STYLE_MINIMAL
                } else {
                    com.cardesk.launcher.core.Prefs.DOCK_STYLE_CLASSIC
                }
                prefs.dockStyle = to
                com.cardesk.launcher.ui.shell.DockBarView.refreshAll(context)
                com.cardesk.launcher.core.dock.GlobalDockService.refreshVisibility()
                logSetting(com.cardesk.launcher.core.Prefs.KEY_DOCK_STYLE, "Dock 样式", from, to)
            }
            sliderRow("Dock 圆角", prefs.dockCornerRadius, 0, 52, " px") {
                val from = prefs.dockCornerRadius
                prefs.dockCornerRadius = it
                com.cardesk.launcher.ui.shell.DockBarView.refreshAll(context)
                logSettingDebug("dock_corner_radius", "Dock 圆角", from, it)
            }
            sliderRow(
                "Dock 透明度",
                prefs.dockOpacity,
                com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
                com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
                "%",
                5,
            ) { v ->
                val from = prefs.dockOpacity
                prefs.dockOpacity = v
                logSetting("dock_opacity", "Dock 透明度", from, v)
                onDockStyleChange?.invoke() ?: run {
                    com.cardesk.launcher.ui.shell.DockBarView.invalidateAll()
                    com.cardesk.launcher.ui.shell.NavSlotBarView.invalidateAll()
                }
            }
            quickAppsBody()
            actionButton("调整 Dock 按钮顺序…", full = true) {
                Logx.event(LogTags.SETTING, "进入 Dock 拖动排序模式")
                onReorderDock?.invoke()
            }
        }

        // ② 全局 Dock 与原车接管
        dockCard(topGap = 16) {
            dockCardHeader("全局 Dock 与原车接管", "跨应用显示 · 隐藏原车栏")
            switchRow("全局 Dock 栏（其他应用也显示）", prefs.globalDockEnabled) {
                val from = prefs.globalDockEnabled
                prefs.globalDockEnabled = it
                logSetting(com.cardesk.launcher.core.Prefs.KEY_GLOBAL_DOCK, "全局 Dock 栏", from, it)
                if (it) ensureGlobalDockPermission()
                com.cardesk.launcher.core.dock.GlobalDockService.ensureStarted(context.applicationContext)
                select("dock")
            }
            if (prefs.globalDockEnabled && !runCatching {
                    com.cardesk.launcher.core.dock.NavInsets.applied(context)
                }.getOrDefault(false)
            ) {
                note("预留区未启用：其它应用底部可能被 Dock 遮挡（平台签名版会自动启用）。")
            }
            switchRow("隐藏桌面 Dock", prefs.hideHomeDock) {
                val from = prefs.hideHomeDock
                prefs.hideHomeDock = it
                logSetting("home_dock_hidden", "隐藏桌面 Dock", from, it)
                com.cardesk.launcher.core.dock.GlobalDockService.refreshVisibility()
            }
            switchRow("隐藏原车 Dock", prefs.hideDock, "对所有应用生效") {
                val from = prefs.hideDock
                prefs.hideDock = it
                logSetting("dockbar_hide_dock", "隐藏原车 Dock", from, it)
            }
            switchRow("隐藏原车状态栏", prefs.hideStatus) {
                val from = prefs.hideStatus
                prefs.hideStatus = it
                logSetting("dockbar_hide_status", "隐藏原车状态栏", from, it)
            }
            pickerRow("状态栏生效应用", dockAppSummary(prefs.hideStatusApps)) {
                Logx.event(
                    LogTags.SETTING,
                    "打开状态栏生效应用选择器",
                    "current" to prefs.hideStatusApps.joinToString(","),
                )
                onShowStatusApps?.invoke()
            }
        }
    }

    /** 右栏：顶部状态栏自定义显示项。 */
    private fun dockRightColumn() {
        dockCard(topGap = 0) {
            dockCardHeader("顶部状态栏显示项", "按需隐藏重复信息与图标")
            switchRow("显示时间", prefs.statusShowClock) { on ->
                val from = prefs.statusShowClock
                prefs.statusShowClock = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_clock", "状态栏显示时间", from, on)
            }
            switchRow("显示天气", prefs.statusShowWeather) { on ->
                val from = prefs.statusShowWeather
                prefs.statusShowWeather = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_weather", "状态栏显示天气", from, on)
            }
            switchRow("显示位置", prefs.statusShowLocation) { on ->
                val from = prefs.statusShowLocation
                prefs.statusShowLocation = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_location", "状态栏显示位置", from, on)
            }
            switchRow("显示油量", prefs.statusShowFuel) { on ->
                val from = prefs.statusShowFuel
                prefs.statusShowFuel = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_fuel", "状态栏显示油量", from, on)
            }
            switchRow("显示蓝牙图标", prefs.statusShowBluetooth) { on ->
                val from = prefs.statusShowBluetooth
                prefs.statusShowBluetooth = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_bluetooth", "状态栏显示蓝牙图标", from, on)
            }
            switchRow("显示 WiFi / 热点图标", prefs.statusShowWifi) { on ->
                val from = prefs.statusShowWifi
                prefs.statusShowWifi = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_wifi", "状态栏显示 WiFi / 热点图标", from, on)
            }
            switchRow("显示蜂窝信号图标", prefs.statusShowCellular) { on ->
                val from = prefs.statusShowCellular
                prefs.statusShowCellular = on
                com.cardesk.launcher.ui.shell.ShellStatusBar.refreshAll(context)
                logSetting("status_show_cellular", "状态栏显示蜂窝信号图标", from, on)
            }
        }
    }

    /**
     * 弹窗与浮层透明度：按实际功能与区域拆分，与桌面卡片、Dock 相互独立。
     */
    private fun pageOverlays() {
        section("车控弹窗")
        sliderRow(
            "空调弹窗透明度",
            prefs.climateOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.climateOpacity
            prefs.climateOpacity = v
            logSetting("climate_opacity", "空调弹窗透明度", from, v)
            onOverlayOpacityChange?.invoke()
        }

        section("桌面浮层")
        sliderRow(
            "应用抽屉透明度",
            prefs.drawerOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.drawerOpacity
            prefs.drawerOpacity = v
            logSetting("drawer_opacity", "应用抽屉透明度", from, v)
            onOverlayOpacityChange?.invoke()
        }
        sliderRow(
            "最近任务与悬浮窗透明度",
            prefs.floatOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.floatOpacity
            prefs.floatOpacity = v
            logSetting("float_opacity", "最近任务与悬浮窗透明度", from, v)
            onOverlayOpacityChange?.invoke()
        }

        section("系统弹窗")
        sliderRow(
            "设置与通用弹窗透明度",
            prefs.dialogOpacity,
            com.cardesk.launcher.core.CardStyle.MIN_OPACITY,
            com.cardesk.launcher.core.CardStyle.MAX_OPACITY,
            "%",
            5,
        ) { v ->
            val from = prefs.dialogOpacity
            prefs.dialogOpacity = v
            logSetting("dialog_opacity", "设置与通用弹窗透明度", from, v)
            refreshOpacity(com.cardesk.launcher.core.CardStyle.applySurfaceOpacity(basePal, v))
            onOverlayOpacityChange?.invoke()
        }

        actionButton("恢复全部浮层默认透明度", full = true) {
            val def = com.cardesk.launcher.core.CardStyle.DEFAULT_OPACITY
            prefs.climateOpacity = def
            prefs.drawerOpacity = def
            prefs.floatOpacity = def
            prefs.dialogOpacity = def
            logSetting("overlay_opacity_reset", "恢复全部浮层默认透明度", 0, def)
            refreshOpacity(com.cardesk.launcher.core.CardStyle.applySurfaceOpacity(basePal, def))
            onOverlayOpacityChange?.invoke()
            select("overlays")
        }
    }

    /**
     * 全局 Dock 的悬浮窗授权引导。
     *
     * ## 为什么要跳系统页而不是直接 `requestPermissions`
     *
     * `SYSTEM_ALERT_WINDOW` 不是运行时权限，没有系统弹窗，只能让用户去
     * 「显示在其他应用上层」页手动开。带 `package:` 的 Uri 能直接落到本应用
     * 那一项（`Settings.ACTION_MANAGE_OVERLAY_PERMISSION`），少让用户找两屏。
     *
     * ## 为什么授完权不用在这等
     *
     * 授权页返回时 Activity 会 `onResume`，`MainActivity.onResume` 里已经
     * 重新 `ensureStarted` + 重算 policy —— 这里只要负责把人送过去。
     *
     * 已经能接管导航栏（`NavInsets.supported()`）时不引导：那条路径不需要悬浮窗。
     */
    private fun ensureGlobalDockPermission() {
        val app = context.applicationContext
        if (runCatching { Settings.canDrawOverlays(context) }.getOrDefault(false)) return
        if (runCatching {
                com.cardesk.launcher.core.dock.NavInsets.supported(app)
            }.getOrDefault(false)
        ) {
            return
        }
        Logx.event(LogTags.SETTING, "全局 Dock 缺少悬浮窗权限，跳系统授权页")
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + app.packageName),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val opened = runCatching { context.startActivity(intent) }.isSuccess
        Toast.makeText(
            context,
            if (opened) {
                "请允许「显示在其他应用上层」，返回桌面后全局 Dock 会自动生效"
            } else {
                "请在系统设置中允许「显示在其他应用上层」"
            },
            Toast.LENGTH_LONG,
        ).show()
        Logx.i(LogTags.SETTING, "全局 Dock 授权引导结束", "opened" to opened)
    }

    /** 已选应用数（不含「一个都不隐藏」的哨兵）。 */

    /**
     * 「生效应用」摘要
     * 空集 = 全部应用；含哨兵 = 未选择应用；否则列出前两个应用名。
     */
    private fun dockAppSummary(apps: Set<String>): String {
        if (apps.isEmpty()) return "全部应用"
        if (apps.contains(OemDockPolicy.NO_APPS)) return "未选择应用"
        val all = launcherApps().map { it.first }
        if (all.isNotEmpty() && all.all { apps.contains(it) }) return "全部应用"
        val names = apps.mapNotNull { appLabelOf(it) ?: it }.take(2)
        val joined = names.joinToString("、")
        return if (apps.size <= names.size) joined else "$joined 等${apps.size}个"
    }

    private fun launcherApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return runCatching { pm.queryIntentActivities(intent, PackageManager.MATCH_ALL) }
            .getOrElse { emptyList() }
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                pkg to info.loadLabel(pm).toString()
            }
            .distinctBy { it.first }
            .sortedBy { it.second }
    }

    /**
     * 「Dock / 状态栏生效应用」面板由共享的 `AppPickerDialog` 承担
     * 标题区分 Dock / 状态栏
     * 预勾选规则同、「全选 / 清空」按钮 + 「已选择 N/M」、勾选后立即生效。
     */

    /**
     * 原厂设置目录（case "oemsettings"，C4）。
     *
     * 「默认设置」只打开 Android 系统设置；这一页把**车机原厂的设置页**也列出来：
     * 驾驶模式、蓝牙、热点、显示/声音等都在 `com.ecarx.settings` 里，没有统一 action，
     * 所以用 [com.cardesk.launcher.core.SystemSettingsCatalog] 按 action/组件名实时解析。
     */
    private fun pageOemSettings() {
        com.cardesk.launcher.core.SystemSettingsCatalog.warmAsync(context)
        val catalog = com.cardesk.launcher.core.SystemSettingsCatalog.entries()
        if (catalog.isEmpty()) {
            if (com.cardesk.launcher.core.SystemSettingsCatalog.isWarmed()) {
                note("这台车机没有解析到原厂设置入口（原厂设置包可能未安装或被禁用）。")
            } else {
                note("正在扫描原厂设置入口…")
                // 后台扫描完成后重画这一页（每次扫描最多重画一次，见 warmAsync 的 TTL）
                postDelayed({
                    if (selectedKey == "oemsettings") select(selectedKey)
                }, 600L)
            }
        } else {
            section("原厂设置入口")
            for (entry in catalog) {
                oemSettingRow(entry)
            }
        }
        section("兜底入口")
        actionButton("打开 Android 系统设置", primary = true, full = true) {
            // 排障场景：原厂目录为空时至少还能进 Android 设置
            Logx.event(LogTags.SETTING, "打开 Android 系统设置（原厂设置页兜底）")
            val intents = listOf(
                Intent(Settings.ACTION_SETTINGS),
                Intent(Settings.ACTION_SETTINGS).setPackage("com.android.settings"),
            )
            for (intent in intents) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    return@actionButton
                } catch (e: Exception) {
                    Logx.w(LogTags.SETTING, "打开 Android 系统设置失败", e,"action" to intent.action)
                }
            }
            Toast.makeText(context, "打不开系统设置", Toast.LENGTH_SHORT).show()
        }
        actionButton("重新扫描原厂设置", full = true) {
            com.cardesk.launcher.core.SystemSettingsCatalog.invalidate()
            com.cardesk.launcher.core.SystemSettingsCatalog.warmAsync(context)
            Logx.event(LogTags.SETTING, "重新扫描原厂设置目录")
            select(selectedKey)
        }
        if (com.cardesk.launcher.FusedHost.isFusedRuntime(context)) {
            actionButton("切回原车桌面", full = true) {
                Logx.event(LogTags.SETTING, "切回原车桌面（融合模式）")
                com.cardesk.launcher.FusedHost.switchToOemLauncher(context)
            }
        }
    }

    /** 一行原厂设置入口：主标题 + 来源副标题 + 可点打开。 */
    private fun oemSettingRow(entry: com.cardesk.launcher.core.SystemSettingsCatalog.Entry) {
        val holder = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 0, 18, 0)
            isClickable = true
            pressFeedback()
            setOnClickListener {
                Logx.event(LogTags.SETTING, "打开原厂设置入口", "id" to entry.id, "label" to entry.label)
                if (!com.cardesk.launcher.core.SystemSettingsCatalog.open(context, entry)) {
                    Toast.makeText(context, "打不开：${entry.label}", Toast.LENGTH_SHORT).show()
                }
            }
        }
        holder.addView(
            Ui.text(context, entry.label, 26f, pal.text, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        holder.addView(
            Ui.text(context, entry.source, 19f, pal.textDim),
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 4 },
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, 96))
        hostCol.addView(
            View(context).apply { setBackgroundColor(Skin.NAV_STROKE) },
            LinearLayout.LayoutParams(-1, 1),
        )
    }

    /** 默认设置（case "native"）。 */
    private fun pageNativeSettings() {
        nativeSettingRow("系统默认桌面", "打开系统默认桌面设置", primary = true) {
            // 排障场景：系统默认桌面页打不开 —— 记下尝试了哪个 Intent
            Logx.event(LogTags.SETTING, "打开系统默认桌面设置")
            val intents = listOf(
                Intent(Settings.ACTION_HOME_SETTINGS),
                Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS),
                Intent(Settings.ACTION_SETTINGS),
            )
            for (intent in intents) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    Logx.i(LogTags.SETTING, "已打开系统设置页", "action" to intent.action)
                    return@nativeSettingRow
                } catch (e: Exception) {
                    // 排障场景：某些车机没有这个系统页
                    Logx.w(LogTags.SETTING, "打开系统设置页失败", e, "action" to intent.action)
                }
            }
            Toast.makeText(context, "本机没有可打开的系统设置页", Toast.LENGTH_SHORT).show()
        }
        nativeSettingRow("系统设置", "打开系统设置", primary = false) {
            Logx.event(LogTags.SETTING, "打开系统设置")
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (e: Exception) {
                // 排障场景：系统设置打不开
                Logx.w(LogTags.SETTING, "打开系统设置失败", e)
                Toast.makeText(context, "打不开系统设置", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 画板 `s22-native.png` 的一行：左边分区标签（系统默认桌面 / 系统设置），
     * 右边一颗**窄按钮**贴右内边。
     *
     * 旧版是两条满宽大按钮上下一摞 —— 画板上按钮只有 ~190 宽，而且和标签同一行。
     */
    private fun nativeSettingRow(title: String, buttonText: String, primary: Boolean, onClick: () -> Unit) {
        val holder = FrameLayout(context)
        holder.addView(
            rowTitleText(title, ROW_TITLE, pal.text),
            FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
        )
        val btn = makeButton(buttonText, primary = primary, danger = false, full = false)
        btn.setOnClickListener { onClick() }
        holder.addView(
            btn,
            // 高度只到 [S22_BTN_H]（不铺满行），父容器的 CENTER_VERTICAL 才是真的居中。
            // 上下各留 12：只给底边距的话，居中会被往上顶 6px，和左边标签的基线差一截
            // （`SettingsDropdownTest` 又要求按钮底边距 > 0，所以不能干脆去掉）；
            // 上下对称就等于没偏心，同时还留住了「按钮别贴着下一行」的间距。
            FrameLayout.LayoutParams(-2, S22_BTN_H, Gravity.END or Gravity.CENTER_VERTICAL).apply {
                topMargin = 12
                bottomMargin = 12
            },
        )
        hostCol.addView(holder, LinearLayout.LayoutParams(-1, S22_ROW_H))
        hairline()
    }

    /** 小咔 AI 语音配置入口（仅检测到安装 E03 修改版 com.ecarx.xiaokagui versionCode>=20990101 时显示）。 */
    private fun pageXiaokaAi() {
        section("小咔 AI 语音（增强版）")
        val detected = findPatchedXiaoka()
        val vcText = if (detected != null) {
            "已安装 E03 增强版（versionCode=${detected.second}）"
        } else {
            "未检测到增强版"
        }
        kvRow("检测状态", vcText, true)
        kvRow("配置文件", "/sdcard/xiaoka_ai/config.json", false)

        section("模型与唤醒词配置")
        actionButton("打开小咔 AI 配置面板（含手机扫码配 Key）", primary = true, full = true) {
            val appCtx = context.applicationContext ?: context
            try {
                val svc = android.content.Intent().setClassName(
                    "com.ecarx.xiaokagui",
                    "com.ecarx.xiaoka.GUIForegroundService",
                )
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    appCtx.startForegroundService(svc)
                } else {
                    appCtx.startService(svc)
                }
            } catch (_: Throwable) {
            }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                runCatching {
                    appCtx.sendBroadcast(
                        android.content.Intent("com.cardesk.xiaoka.AI_CMD").putExtra("op", "ui"),
                    )
                }
            }, 250L)
            onClose?.invoke()
        }
        actionButton("热重载 AI 配置", primary = false, full = true) {
            context.sendBroadcast(
                android.content.Intent("com.cardesk.xiaoka.AI_CMD").putExtra("op", "reload"),
            )
            android.widget.Toast.makeText(context, "已发送配置热重载指令", android.widget.Toast.LENGTH_SHORT).show()
        }
        actionButton("打开原厂小咔语音设置", primary = false, full = true) {
            try {
                context.startActivity(
                    android.content.Intent().apply {
                        setClassName("com.ecarx.magicbook", "com.ecarx.magicbook.ui.MagicActivity")
                        putExtra("notificationAction", "VODS_SETTING")
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    },
                )
                onClose?.invoke()
            } catch (t: Throwable) {
                android.widget.Toast.makeText(context, "打开失败：${t.message}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        note("• 唤醒小咔直接说「打开AI设置」或「配置大模型」也可随时唤出配置面板与手机扫码二维码\n• 说「进入智能模式」开启连续多轮对话，说「退下」退出")
    }

    /** 系统诊断 + E03 实时车辆信号核验 + 平台与系统能力。 */
    private fun pageDiagnostics() {
        section("实时车辆信号核验")
        val snap = com.cardesk.launcher.vehicle.VehicleSignalSampler.snapshot()
            ?: com.cardesk.launcher.vehicle.VehicleSignalSampler.ensureSnapshot()
        kvRow("当前挡位", snap.gear, true)
        note(com.cardesk.launcher.vehicle.EcarxSignals.gearDebugSnapshot())
        kvRow("剩余续航", if (snap.rangeKm >= 0) "${snap.rangeKm} km" else "读不到", snap.rangeKm >= 0)
        kvRow(
            "平均油耗",
            snap.avgFuelConsumption?.let { String.format(java.util.Locale.US, "%.1f L/100km", it) } ?: "读不到",
            snap.avgFuelConsumption != null,
        )
        kvRow(
            "油量 / 电瓶",
            "${snap.fuelPercent?.let { "$it%" } ?: "--"} · ${snap.batteryVoltage?.let { String.format(java.util.Locale.US, "%.1f V", it) } ?: "--"}",
            snap.fuelPercent != null || snap.batteryVoltage != null,
        )
        note(com.cardesk.launcher.vehicle.EcarxSignals.avgFuelDebugSnapshot())
        actionButton("刷新实时信号", primary = false, full = true) {
            com.cardesk.launcher.vehicle.VehicleSignalSampler.requestImmediateRefresh()
            postDelayed({ if (selectedKey == "diagnostics") select("diagnostics") }, 350L)
        }

        section("设备与分支")
        val metrics = context.resources.displayMetrics
        kvRow("系统", "Android ${android.os.Build.VERSION.RELEASE} · API ${android.os.Build.VERSION.SDK_INT}", true)
        kvRow("屏幕", "${metrics.widthPixels}×${metrics.heightPixels} · ${metrics.densityDpi} dpi", true)
        section("平台识别")
        val profile = com.cardesk.launcher.vehicle.VehicleController.platformProfile
            ?: com.cardesk.launcher.core.Platforms.detect(context)
        note(profile.summary())
        section("车控通道状态")
        val vc = com.cardesk.launcher.vehicle.VehicleController
        val gw = if (vc.initialized) runCatching { vc.gateway }.getOrNull() else null
        kvRow("当前生效通道", vc.sourceLabel, !vc.isMockFallback)
        kvRow("通道连接", if (gw?.isConnected() == true) "已连接" else "未连接", gw?.isConnected() == true)
        kvRow("车机服务", if (gw?.isServiceConnected() == true) "已连上" else "未连上", gw?.isServiceConnected() == true)
        kvRow(
            "最近一次写入",
            when {
                vc.lastWriteAt == 0L -> "尚未写入"
                vc.lastWriteOk -> "成功"
                else -> "失败"
            },
            vc.lastWriteOk,
        )
        vc.lastWriteError?.let { kvRow("失败原因", it, false) }
        section("系统能力")
        val caps = com.cardesk.launcher.core.SystemOps.capabilityReport(context)
        for ((cap, ok) in caps) {
            // 画板 s23：能力状态右侧是**胶囊**（绿「可用」/ 灰「不可用」），不是一行彩色文字。
            val capRow = FrameLayout(context)
            capRow.addView(
                rowTitleText(cap.label, ROW_TITLE, pal.text),
                FrameLayout.LayoutParams(-2, -1, Gravity.START or Gravity.CENTER_VERTICAL),
            )
            capRow.addView(
                pillTag(if (ok) "可用" else "不可用", if (ok) pal.ok else pal.textDim),
                FrameLayout.LayoutParams(-2, PILL_TAG_H, Gravity.END or Gravity.CENTER_VERTICAL),
            )
            hostCol.addView(capRow, LinearLayout.LayoutParams(-1, S23_CAP_ROW_H))
            hairline()
        }
        // 排障场景：系统能力（静默安装/系统设置写入等）到底哪几项可用
        Logx.i(
            LogTags.SYS,
            "系统能力报告",
            "caps" to caps.joinToString(",") { "${it.first.label}=${if (it.second) "可用" else "不可用"}" },
        )
        actionButton("重新探测平台与通道", primary = true, full = true) {
            com.cardesk.launcher.vehicle.VehicleController.reconnect(context, prefs)
            select(selectedKey)
        }
        actionButton("前往诊断日志与上报", primary = false, full = true) {
            select("logs")
        }
    }

    /**
     * 媒体源（从「系统诊断」页里**独立出来**）。
     *
     * ## 为什么从系统诊断页搬出来
     *
     * 「默认用哪个音乐 App」是**天天要碰**的设置，
     * 之前塞在「系统诊断」页里 —— 那一页是给排障用的
     * （平台判定、车控通道状态、系统能力签名…），
     * 想找「默认音乐 App」得先知道「系统诊断」这个地名。
     *
     * 独立成一页之后，它和「开机自启」「桌面卡片」这些常用项是平级的。
     *
     * ## 内容
     *
     * 「默认来源」：桌面启动时锁定哪个 App（就有；**成下拉**）；
     * 「启动后自动播放」： —— 桌面起来后把它拉起来并播放；
     * - 「媒体来源（固定 9 个）」：这 9 个分别装没装（纯状态展示）。
     */
    private fun pageMedia() {
        val sources = com.cardesk.launcher.core.media.MediaSources.LIST
        var genericNote: TextView? = null
        mediaPopupRow(
            "默认媒体源",
            sources,
            sources.indexOfFirst { it.id == prefs.defaultMusicSource }
                .let { if (it >= 0) it else sources.indexOfFirst { s -> s.id == com.cardesk.launcher.core.media.MediaSources.GENERIC_ID } },
            height = MEDIA_DEFAULT_ROW_H,
        ) { index ->
            val src = sources[index]
            prefs.defaultMusicSource = src.id
            genericNote?.visibility =
                if (src.id == com.cardesk.launcher.core.media.MediaSources.GENERIC_ID) View.VISIBLE else View.GONE
            onDefaultMediaSource?.invoke(src.id)
        }

        switchRow("启动后自动播放", prefs.autoLaunchMediaApp) { on ->
            val from = prefs.autoLaunchMediaApp
            prefs.autoLaunchMediaApp = on
            logSetting("auto_launch_media_app", "启动后自动播放", from, on)
        }
        genericNote = note(
            "要先在上面把默认来源选成具体的 App ——「通用音乐」是跟随系统当前会话，没有对应的 App 可拉。",
        ).apply {
            visibility =
                if (prefs.defaultMusicSource == com.cardesk.launcher.core.media.MediaSources.GENERIC_ID) {
                    View.VISIBLE
                } else {
                    View.GONE
                }
        }

        // 将已安装/通路来源置于上方，未安装来源默认折叠收起，减少视觉噪音
        val availableList = ArrayList<Pair<com.cardesk.launcher.core.media.MediaSources.Source, Pair<String, Int>>>()
        val uninstalledList = ArrayList<com.cardesk.launcher.core.media.MediaSources.Source>()
        for (src in sources) {
            val candidates = com.cardesk.launcher.core.media.MediaSources.packageCandidates(src.label)
            if (candidates.isEmpty()) {
                availableList += src to ("系统通路" to glassPal.accent)
            } else if (candidates.any { pkg ->
                    runCatching { context.packageManager.getPackageInfo(pkg, 0) != null }.getOrDefault(false)
                }
            ) {
                availableList += src to ("已安装" to glassPal.ok)
            } else {
                uninstalledList += src
            }
        }

        fun mediaSourceRow(
            src: com.cardesk.launcher.core.media.MediaSources.Source,
            badge: String,
            color: Int,
        ) {
            val holder = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = KV_ROW_H
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                setPadding(18, 10, 18, 10)
            }
            holder.addView(
                Ui.text(context, src.label, ROW_TITLE, glassPal.textMain, bold = true),
                LinearLayout.LayoutParams(0, -2, 1f).also { it.rightMargin = 12 },
            )
            holder.addView(
                pillTag(badge, color),
                LinearLayout.LayoutParams(-2, PILL_TAG_H),
            )
            hostCol.addView(holder, LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 8 })
        }

        fun renderTwoCol(
            items: List<Pair<com.cardesk.launcher.core.media.MediaSources.Source, Pair<String, Int>>>,
            target: LinearLayout,
        ) {
            val half = (items.size + 1) / 2
            val wrap = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            val left = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val right = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            wrap.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            wrap.addView(right, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = 20 })
            target.addView(wrap, LinearLayout.LayoutParams(-1, -2))
            inColumn(left) { for ((s, meta) in items.take(half)) mediaSourceRow(s, meta.first, meta.second) }
            inColumn(right) { for ((s, meta) in items.drop(half)) mediaSourceRow(s, meta.first, meta.second) }
        }

        section("可用媒体源（${availableList.size} 项）")
        renderTwoCol(availableList, body)

        if (uninstalledList.isNotEmpty()) {
            var expanded = false
            val foldContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
            }
            renderTwoCol(uninstalledList.map { it to ("未安装" to glassPal.textSub) }, foldContainer)
            val toggleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = KV_ROW_H
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
                setPadding(20, 12, 20, 12)
                if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            }
            val toggleLabel = Ui.text(context, "未安装的媒体源（${uninstalledList.size} 项）", ROW_TITLE, glassPal.textSub, bold = true)
            val toggleState = Ui.text(context, "展开 ▾", 19f, glassPal.textSub, bold = true)
            toggleRow.addView(toggleLabel, LinearLayout.LayoutParams(0, -2, 1f))
            toggleRow.addView(toggleState, LinearLayout.LayoutParams(-2, -2))
            toggleRow.setOnClickListener {
                expanded = !expanded
                foldContainer.visibility = if (expanded) View.VISIBLE else View.GONE
                toggleState.text = if (expanded) "收起 ▴" else "展开 ▾"
            }
            body.addView(toggleRow, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 14; it.bottomMargin = 10 })
            body.addView(foldContainer, LinearLayout.LayoutParams(-1, -2))
        }
    }

    /** 重启（双卡片：重启增强桌面 + 重启车机系统，纯文字零装饰图标）。 */
    private fun pageRestart() {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        fun buildCard(
            title: String,
            desc: String,
            btnLabel: String,
            primary: Boolean,
            danger: Boolean,
            onClick: () -> Unit,
        ): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                background = settingsSurfaceBg(glassPal.softBg, glassPal.border, stylePanelRadius())
                setPadding(28, 28, 28, 28)
            }
            card.addView(
                Ui.text(context, title, 28f, glassPal.textMain, bold = true),
                LinearLayout.LayoutParams(-1, -2),
            )
            val noteTv = Ui.text(context, desc, 20f, glassPal.textSub).apply {
                setLineSpacing(8f, 1f)
                tag = NOTE_MARK
            }
            card.addView(noteTv, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 14; it.bottomMargin = 28 })
            val btn = makeButton(btnLabel, primary = primary, danger = danger, full = false).apply {
                setOnClickListener { onClick() }
            }
            card.addView(btn, LinearLayout.LayoutParams(-1, 64))
            return card
        }

        val launcherCard = buildCard(
            title = "重启增强桌面",
            desc = "仅重载桌面界面、卡片与设置进程，约 1～2 秒自动恢复，不会中断音乐或导航后台运行。",
            btnLabel = "立即重启桌面",
            primary = true,
            danger = false,
        ) {
            showConfirmDialog(
                title = "确认重启增强桌面？",
                message = "将立即重载增强桌面进程（约 1～2 秒恢复），不影响音乐和导航继续运行。",
                confirmLabel = "立即重启",
                danger = false,
            ) {
                com.cardesk.launcher.oem.OemMaintenance.restartLauncher(context)
            }
        }

        val systemCard = buildCard(
            title = "重启车机系统",
            desc = "将关闭车机全部应用并重新启动 Android 系统，约需 40 秒。请确认车辆处于驻车状态。",
            btnLabel = "立即重启车机",
            primary = false,
            danger = true,
        ) {
            Logx.event(LogTags.SETTING, "打开重启车机确认框")
            onShowRestart?.invoke()
        }

        row.addView(launcherCard, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(systemCard, LinearLayout.LayoutParams(0, -2, 1f).also { it.leftMargin = 20 })
        hostCol.addView(row, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 24 })
    }

    /**
     * 画板 s24 里那枚「危险色淡底 + 电源图标」的圆角方块。
     *
     * 项目里没有现成的电源图标资源（`DockBarView.drawPower` 是私有的），
     * 这里就地画：一段 304° 的弧 + 一条竖线，颜色/淡底都从 [pal] 派生，不新增色值。
     */
    private fun restartGlyphTile(): View = object : View(context) {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()
        private val arc = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            box.set(0f, 0f, w, h)
            fill.style = Paint.Style.FILL
            fill.color = pal.withAlpha(pal.danger, RESTART_TILE_FILL_ALPHA)
            canvas.drawRoundRect(box, RESTART_TILE_RADIUS, RESTART_TILE_RADIUS, fill)

            val r = w * 0.21f
            val cx = w / 2f
            val cy = h / 2f + r * 0.10f
            stroke.style = Paint.Style.STROKE
            stroke.strokeWidth = RESTART_GLYPH_STROKE
            stroke.strokeCap = Paint.Cap.ROUND
            stroke.color = pal.danger
            arc.set(cx - r, cy - r, cx + r, cy + r)
            canvas.drawArc(arc, -62f, 304f, false, stroke)
            canvas.drawLine(cx, cy - r * 1.34f, cx, cy - r * 0.16f, stroke)
        }
    }

    /**
     * 诊断日志（**没有这一页**，是为真机排障加的调试工具）。
     *
     * - 日志级别：控制哪些级别会落盘（低于级别的只进 Logcat）；
     * - 导出诊断包：把日志 + 运行快照打成 zip，放到 `Download/CarDesk/`；
     * - 分享：直接把 zip 调起系统分享发出来；
     * - 预览：看最后若干行，确认日志确实在写。
     */
    private fun pageLogs() {
        var alive = true
        pageTeardown = { alive = false }
        twoColumns(LOG_LEFT_W) { left, right ->
            inColumn(left) {
                section("通知使用权")
                note(com.cardesk.launcher.core.media.NotificationAccess.describeEnumeration(context))

                section("日志级别")
                val levels = listOf(
                    LogLevel.ERROR to "仅错误",
                    LogLevel.WARN to "错误+警告",
                    LogLevel.INFO to "错误+警告+信息",
                    LogLevel.DEBUG to "全部（含调试）",
                )
                chipRow(
                    "",
                    levels.map { it.second },
                    levels.indexOfFirst { it.first == Logx.level() }.coerceAtLeast(0),
                    height = LOG_CHIP_ROW_H,
                ) { idx ->
                    Logx.setLevel(levels[idx].first)
                    selectKeepingScroll(selectedKey)
                }

                section("收集与上传")
                note(
                    "云端私有上传：${com.cardesk.launcher.core.log.Diagnostics.UPLOAD_HOST}（含全缓冲 *:W 报错 + 最近 10000 行系统日志）；" +
                        "本地导出：Download/CarDesk/；当前占用 ${bytesText(com.cardesk.launcher.core.log.Logx.totalBytes())}",
                )

                val uploadStatus = Ui.text(context, "", 20f, glassPal.textSub).apply {
                    visibility = View.GONE
                }

                val btnRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                fun addBtn(v: TextView, gap: Int = 0) {
                    btnRow.addView(v, LinearLayout.LayoutParams(-2, LOG_BUTTON_H).also {
                        it.topMargin = 12
                        it.bottomMargin = 12
                        it.leftMargin = gap
                    })
                }
                val uploadBtn = makeButton("上传诊断包", primary = true, danger = false, full = false)
                uploadBtn.setOnClickListener {
                    uploadBtn.isEnabled = false
                    uploadBtn.alpha = 0.6f
                    uploadBtn.text = "上传中…"
                    uploadStatus.visibility = View.VISIBLE
                    uploadStatus.setTextColor(glassPal.textSub)
                    uploadStatus.text = "正在打包桌面日志与系统 logcat 并上传至 ${com.cardesk.launcher.core.log.Diagnostics.UPLOAD_HOST}…"
                    com.cardesk.launcher.core.log.LogTools.upload(context) { ok, msg ->
                        com.cardesk.launcher.core.log.LogTools.toast(context, msg)
                        if (!alive) return@upload
                        uploadBtn.isEnabled = true
                        uploadBtn.alpha = 1f
                        uploadBtn.text = "上传诊断包"
                        uploadStatus.visibility = View.VISIBLE
                        uploadStatus.setTextColor(if (ok) glassPal.ok else glassPal.danger)
                        uploadStatus.text = msg
                    }
                }
                addBtn(uploadBtn)
                addBtn(
                    makeButton("导出到本地", primary = false, danger = false, full = false).apply {
                        setOnClickListener {
                            com.cardesk.launcher.core.log.LogTools.export(context) { msg ->
                                com.cardesk.launcher.core.log.LogTools.toast(context, msg)
                            }
                        }
                    },
                    BUTTON_GAP,
                )
                addBtn(
                    makeButton("清空日志", primary = false, danger = true, full = false).apply {
                        setOnClickListener {
                            showConfirmDialog(
                                title = "确认清空本地日志？",
                                message = "将删除车机本地保存的所有历史运行日志，不影响已上传的云端诊断包。",
                                confirmLabel = "确认清空",
                                danger = true,
                            ) {
                                com.cardesk.launcher.core.log.LogTools.clear(context) { msg ->
                                    com.cardesk.launcher.core.log.LogTools.toast(context, msg)
                                    if (alive) selectKeepingScroll(selectedKey)
                                }
                            }
                        }
                    },
                    BUTTON_GAP,
                )
                hostCol.addView(btnRow, LinearLayout.LayoutParams(-1, -2))
                hostCol.addView(uploadStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4 })
            }
            inColumn(right) {
                recentLogColumn()
            }
        }
    }

    /**
     * 右侧「最近日志」窄栏（画板 s25 右栏，x1273..1866）。
     *
     * 画板是**结构化**的每条一行：`HH:mm:ss` + 级别小徽标 + `Tag 消息` + 1px 分隔线。
     * 落盘格式见 [com.cardesk.launcher.core.log.LogFormat]：
     * `MM-dd HH:mm:ss.SSS <级别> <tag> : <消息> [ key=value… ]`。
     * 这里按空格切成 4 段渲染；切不出来的行（比如「(暂无日志)」）原样显示一行，
     * 不让一条格式怪的日志把整个列表搞坏。
     */
    private fun recentLogColumn() {
        section("最近日志")
        val raw = com.cardesk.launcher.core.log.LogTools.preview(LOG_PREVIEW_LINES)
        val lines = raw.split('\n').filter { it.isNotBlank() }
        if (lines.isEmpty() || raw.startsWith("(暂无日志)")) {
            noteRaw("(暂无日志)")
            return
        }
        lines.forEach { line ->
            val entry = parseLogLine(line)
            val holder = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, 0)
            }
            holder.addView(
                Ui.text(context, entry.time, LOG_TIME_TEXT, pal.textFaint).apply { gravity = Gravity.CENTER_VERTICAL },
                LinearLayout.LayoutParams(LOG_TIME_W, -1),
            )
            holder.addView(
                Ui.text(context, entry.level.label, LOG_BADGE_TEXT, levelColor(entry.level)).apply {
                    gravity = Gravity.CENTER
                    background = Ui.round(
                        pal.withAlpha(levelColor(entry.level), PILL_TAG_FILL_ALPHA),
                        BADGE_RADIUS,
                    )
                },
                LinearLayout.LayoutParams(LOG_BADGE_W, LOG_BADGE_H).also { it.leftMargin = 6 },
            )
            holder.addView(
                Ui.text(context, entry.body, LOG_BODY_TEXT, pal.textDim).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                },
                LinearLayout.LayoutParams(0, -1, 1f).also { it.leftMargin = 8 },
            )
            hostCol.addView(holder, LinearLayout.LayoutParams(-1, LOG_LINE_H))
            hairline()
        }
    }

    /** 一条日志的三段（时间 / 级别 / 正文），见 [recentLogColumn]。 */
    private data class LogEntry(val time: String, val level: LogLevel, val body: String)

    /**
     * 解析一行落盘日志。
     *
     * 形如 `11-22 09:12:33.123 INFO CarDesk: 设置变更 key=…`：
     * 前两段是日期时间、第三段是级别名、剩下全是正文。
     * 认不出来时按 INFO 处理、时间留空 —— **不丢行**，比丢掉更能说明问题。
     */
    private fun parseLogLine(line: String): LogEntry {
        val parts = line.trim().split(' ', limit = 4)
        if (parts.size < 4) {
            return LogEntry("", LogLevel.INFO, line.trim())
        }
        val time = when {
            parts[1].length >= 8 -> parts[1].substring(0, 8) // HH:mm:ss（丢掉毫秒）
            else -> parts[1]
        }
        val level = LogLevel.entries.firstOrNull {
            it.name.equals(parts[2], ignoreCase = true) || it.label.equals(parts[2], ignoreCase = true)
        } ?: LogLevel.INFO
        return LogEntry(time, level, parts[3])
    }

    /** 级别徽标颜色（全部从调色板派生，不引入字面色值）。 */
    private fun levelColor(level: LogLevel): Int = when (level) {
        LogLevel.ERROR -> pal.danger
        LogLevel.WARN -> pal.warn
        LogLevel.INFO -> pal.accent
        LogLevel.DEBUG -> pal.textDim
    }

    /**
     * 真实占用 → 人读文本（12.4 MB / 823 KB / 512 B）。
     *
     * 画板写的是「12.4 MB」：保留一位小数，和画板的量级口径一致。
     * 这里**只格式化真实字节数**，没有任何兜底假值。
     */
    private fun bytesText(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> "$bytes B"
    }

    /**
 * 云端应用库。
 *
 * ## 它解决什么
 *
 * 车机要装别的 App（导航、音乐、视频…）时，原来只有两条路：
 *
 * - 带 U 盘到车上插；
 * - 在车上让电脑和车机连**同一个局域网**，用「局域网传输」推过去。
 *
 * 两条都要求**人在车旁边**。这里是第三条路：手机上把 APK 传到
 * Cloudflare R2，车机在这一页直接下载并安装 ——
 * **出门前传好，到车上不用插 U 盘，也不用和车机连同一个局域网**。
 *
 * 清单在 `cardesk/apks.json`（格式见 `core/apkstore/ApkIndex.kt`），
 * 由上传端维护（手机上的 Worker 网页，或 `tools/publish_apks.py`）。
 *
 * ## 为什么进页面就自动拉一次清单
 *
 * 「在线更新」桌面启动 3 秒后自动检测一次，也可以点「检查更新」手动联网——
 * 那是后台更新，怕的是自动下载、自动弹窗。
 * 这一页不一样：**用户点进这一页就是想看有哪些包**，自动拉一次清单
 * 正是这一页存在的意义；而且拉清单只是几 KB，不下载任何东西。
 * 真正的下载仍然要用户点每个包自己的「下载安装」。
 */
    private fun pageApkStore() {
        section("云端应用库")
        kvRow("应用源", ApkStore.SOURCES_SUMMARY, true)

        val main = android.os.Handler(android.os.Looper.getMainLooper())
        // 离开这一页就别再往已经不存在的视图上贴东西了（和氛围灯页同一个道理）
        var alive = true
        pageTeardown = { alive = false }

        val status = Ui.text(context, "状态：正在拉清单…", 22f, pal.textDim)
        val listBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        var currentItems: List<ApkEntry> = emptyList()
        var openDialog: View? = null
        // 列表重画函数（先声明后赋值：openDownload 要回调它，而它要先建行）
        var rerender: (() -> Unit)? = null

        fun fmtSize(bytes: Long): String = when {
            bytes >= 1 shl 20 -> String.format("%.1f MB", bytes / 1048576f)
            bytes >= 1 shl 10 -> String.format("%.0f KB", bytes / 1024f)
            else -> "$bytes B"
        }

        /**
         * 关掉下载弹窗。
         *
         * ## 为什么要分「带动画」和「立刻摘」
         *
         * 弹窗继承 [com.cardesk.launcher.ui.dialogs.DialogSheet]，
         * 退场（下滑 + 淡出）由它自己播 —— 播完再把这一层摘掉，
         * 否则视图已经不在树上了，动画根本看不见。
         *
         * 但**换页**和**打开另一个弹窗**时不能等：
         * 旧的还挂在树上，新的又要加进来，两层会叠在一起。
         * 那两种情况立刻摘。
         *
         * @param animate true = 播退场动画后再摘层
         */
        fun dismissDialog(animate: Boolean = true) {
            val dialog = openDialog ?: return
            openDialog = null
            if (activeModal === dialog) {
                activeModal = null
                activeModalDismiss = null
            }
            val sheet = dialog as? com.cardesk.launcher.ui.dialogs.DialogSheet
            if (animate && sheet != null) {
                sheet.dismissAnimated { removeView(dialog) }
            } else {
                removeView(dialog)
            }
        }

        /** 打开下载进度弹窗（弹窗自己负责下载、安装和结果提示）。 */
        fun openDownload(entry: ApkEntry) {
            dismissDialog(animate = false)
            val dialog = com.cardesk.launcher.ui.dialogs.CloudDownloadDialog(
                context, pal, entry,
                onInstalled = { parsedPkg ->
                    prefs.markCloudInstalled(entry.sha256, entry.file)
                    if (!parsedPkg.isNullOrBlank()) {
                        prefs.saveCloudPackage(entry.sha256, entry.file, parsedPkg)
                    }
                    if (alive) rerender?.invoke()
                },
            ).apply {
                bottomReservePx = bottomReserve.toInt()
            }
            dialog.onClose = { dismissDialog() }
            openDialog = dialog
            activeModal = dialog
            activeModalDismiss = { dismissDialog() }
            addView(dialog, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        /** 卸载单个云端应用或将覆盖式系统组件退回原厂版本。 */
        fun confirmUninstall(entry: ApkEntry, state: ApkStore.CloudAppInstallState) {
            val titleName = entry.name.ifBlank { entry.file }
            val actionWord = if (state.isSystemUpdate) "退回原厂版本" else "卸载"
            val pkgLine = state.packageName?.let { "\n目标包名：$it" }.orEmpty()
            val detail = if (state.isSystemUpdate) {
                "将卸载「$titleName」的覆盖更新并恢复原厂默认系统版本，相关服务会短暂重载 1~2 秒。$pkgLine"
            } else {
                "将从车机卸载「$titleName」。$pkgLine"
            }
            showConfirmDialog(
                title = "确认$actionWord？",
                message = detail,
                confirmLabel = "确认$actionWord",
                danger = true,
            ) {
                if (!alive) return@showConfirmDialog
                status.text = "状态：正在执行$actionWord…"
                ApkStore.uninstallEntryAsync(context, entry, state) { _, msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    if (alive) {
                        status.text = "状态：$msg"
                        rerender?.invoke()
                    }
                }
            }
        }

        /**
         * 一个应用一张卡：序号 + 名称/文件名/大小/日期 + 真实安装状态 + 下载/卸载按钮。
         */
        fun apkRow(entry: ApkEntry, index: Int): View {
            val installState = ApkStore.inspectInstalledState(context, entry)
            return com.cardesk.launcher.ui.widget.CloudAppRowView.build(
                context = context,
                pal = pal,
                entry = entry,
                index = index,
                installed = installState.installed,
                canUninstall = installState.canUninstall,
                isSystemUpdate = installState.isSystemUpdate,
                onDownload = { openDownload(it) },
                onUninstall = { confirmUninstall(it, installState) },
            )
        }

        /** 重新画列表。 */
        fun render(items: List<ApkEntry>) {
            rerender = { render(currentItems) }
            currentItems = items
            listBox.removeAllViews()
            if (items.isEmpty()) {
                listBox.addView(
                    Ui.text(
                        context,
                        "云端还没有应用。",
                        22f,
                        pal.textDim,
                    ),
                    LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 16 },
                )
                return
            }
            for ((index, entry) in items.withIndex()) {
                listBox.addView(
                    apkRow(entry, index),
                    LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = 16 },
                )
            }
        }

        var refreshBtnView: TextView? = null
        var fetching = false
        /** 拉一次清单（后台线程）。 */
        fun refresh() {
            if (fetching) return
            fetching = true
            refreshBtnView?.isEnabled = false
            refreshBtnView?.alpha = 0.55f
            status.text = "状态：正在拉取清单…"
            Thread {
                val result = ApkStore.fetchIndex(context)
                main.post {
                    fetching = false
                    if (!alive) return@post
                    refreshBtnView?.isEnabled = true
                    refreshBtnView?.alpha = 1f
                    when (result) {
                        is ApkStore.FetchResult.Ok -> {
                            val filtered = result.index.items.filter { ApkStore.isCompatibleWithE03(it) }
                            val count = filtered.size
                            val when0 = result.index.updatedAt.take(10)
                            status.text = if (count == 0) {
                                "状态：云端还没有应用"
                            } else {
                                "状态：云端有 $count 个应用" + if (when0.isNotEmpty()) "（清单更新于 $when0）" else ""
                            }
                            render(filtered)
                        }
                        is ApkStore.FetchResult.Failed -> {
                            status.text = "状态：拉清单失败（${result.reason}）"
                        }
                    }
                }
            }.start()
        }

        refreshBtnView = pillButton(body, "刷新列表", primary = true) { refresh() }
        hostCol.addView(status, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = 12 })
        hostCol.addView(listBox, LinearLayout.LayoutParams(-1, -2))

        pageTeardown = {
            alive = false
            // 离开这一页：弹窗立刻摘（它不属于正文，再留 240ms 只会挡住新页面）。
            dismissDialog(animate = false)
        }
        refresh()
    }

    /**
 * 在线更新（重写，换源）。
 *
 * 原来这一页让用户手填一个 APK 地址（`prefs.updateUrl`）—— 填错就更新不了，
 * 地址变了还得重填；接着改成读 GitHub Release；
 * 成读 **Cloudflare R2 自定义域**上的更新清单
 * （`file.chuxi.bid/cardesk/latest.json`，格式见 `core/update/R2Release.kt`）——
 * 车机在国内访问 `api.github.com` 又慢又不稳，R2 走 Cloudflare 自己的 CDN。
 *
 * **启动检测一次 + 手动**：桌面启动 3 秒后联网查一次，
 * 桌面不在后台自动检测、也不会自动下载。
 */
    private fun pageUpdate() {
        section("更新通道")
        // 更新分两条通道 —— 正式版 / 开发版。
        // 选哪条就查哪条清单（R2 上是两份独立清单、两套包），
        // 正式版用户不会被开发版的更新弹窗打扰，反之亦然。
        val channels = listOf(
            com.cardesk.launcher.core.update.AppUpdate.CHANNEL_STABLE to "正式版",
            com.cardesk.launcher.core.update.AppUpdate.CHANNEL_PREVIEW to "开发版",
        )
        val currentChannel = com.cardesk.launcher.core.update.AppUpdate.normalizeChannel(
            prefs.updateChannel,
        )
        dropdownRow(
            label = "更新渠道",
            options = channels.map { it.second },
            selectedIndex = channels.indexOfFirst { it.first == currentChannel }.coerceAtLeast(0),
        ) { index ->
            val picked = channels.getOrNull(index)?.first
                ?: com.cardesk.launcher.core.update.AppUpdate.CHANNEL_STABLE
            prefs.updateChannel = picked
            logSetting(
                "update_channel", "更新渠道", currentChannel, picked,
                tag = LogTags.SETTING,
                "label" to com.cardesk.launcher.core.update.AppUpdate.channelLabel(picked),
                "manifest" to com.cardesk.launcher.core.update.AppUpdate.manifestPath(picked),
            )
            onApply?.invoke()
            selectKeepingScroll(selectedKey)
        }
        note("正式版只推验证过的稳定包；开发版更新更早、可能不稳（版本号带 -preview）")
        kvRow(
            "更新源",
            com.cardesk.launcher.core.update.AppUpdate.R2_HOST + " · " + com.cardesk.launcher.core.update.AppUpdate.channelLabel(currentChannel),
            true,
        )
        kvRow("当前版本", com.cardesk.launcher.core.update.AppUpdate.versionLabel(context), true)
        actionButton("检查更新", primary = true, full = true) {
            // 排障场景：点了检查更新没反应 —— 记下打开更新对话框
            Logx.event(LogTags.SETTING, "打开在线更新对话框")
            onShowUpdate?.invoke()
        }
        actionButton("系统能力自检", full = true) {
            val report = com.cardesk.launcher.core.SystemOps.capabilityReport(context)
            val text = report.joinToString("\n") { (cap, ok) -> "${if (ok) "✔" else "✘"} ${cap.label}" }
            // 排障场景：系统能力自检结果 —— 记下哪几项可用
            Logx.i(
                LogTags.SYS,
                "系统能力自检",
                "caps" to report.joinToString(",") { "${it.first.label}=${if (it.second) "可用" else "不可用"}" },
            )
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }
    }

    /**
 * 氛围灯。
 *
 * 这一页做两件事：
 *
 * 1. **设置项**：开关 / 颜色模式 / 固定色 / 灵敏度 / 亮度上下限；
 * 2. **频谱预览**：实时显示正在采集的频段（低频在左、高频在右），
 *    以及按当前设置算出来的颜色 —— 让「频谱解析」这件事**看得见**。
 *
 * ## 这一页现在真的**接到控制器**了
 *
 * 以前五个设置项只写 Prefs + 日志，**完全不通知控制器** ——
 * 改完设置，灯还是老样子（要等下一次进程重启才可能生效）。
 * 现在每一项改完都立刻下发（见 `AmbientLightController.applySettings`
 * 与 `AmbientLightController.setBrightness`），不用等下一帧频谱。
 *
 * ## 录音权限在**这一页**才要
 *
 * 频谱采集必须要 `RECORD_AUDIO`。
 * 启动时弹窗会打断首屏观感，而用户点进「氛围灯」这一页就说明
 * 他要用这个功能了 —— 这时弹权限框最自然（见 `ensureAmbientAudioPermission`）。
 */
    /**
     * 一键插件安装（从云端应用库按当前车型 820A / E03 下载并静默安装修改版媒体中心、系统 Dock 插件等）。
     */
    private fun pagePlugins() {
        var alive = true
        pageTeardown = { alive = false }
        section("云端一键插件安装")
        kvRow("当前适配车型", com.cardesk.launcher.oem.OemTargetProfile.displayName, true)
        kvRow("插件下载源", ApkStore.SOURCES_SUMMARY, true)
        val statusText = Ui.text(context, "正在从云端应用库拉取适配插件清单…", 20f, glassPal.textSub).apply {
            setLineSpacing(6f, 1f)
        }
        hostCol.addView(statusText, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        note(
            "按当前车型从云端应用库按需下载并校验 SHA-256（不占用桌面安装包体积），" +
                "下载完成后自动静默安装并安全重载服务生效；如需回退原厂，可在「清理与卸载」中一键恢复。",
        )

        val dynamicStartIdx = hostCol.childCount

        fun renderLoaded(result: com.cardesk.launcher.oem.OemPluginInstaller.InspectResult) {
            if (!alive) return
            val isPluginsVisible = selectedKey == "plugins" ||
                (selectedKey == "updates_plugins" && (activeSubTabs["updates_plugins"] ?: 0) == 1)
            if (!isPluginsVisible) return
            while (hostCol.childCount > dynamicStartIdx) {
                hostCol.removeViewAt(hostCol.childCount - 1)
            }
            val statuses = result.statuses
            if (result.cloudError != null) {
                statusText.text = "云端清单拉取失败：${result.cloudError}（请确认车机已联网后重试）"
            } else {
                statusText.text = "云端适配清单已就绪（共 ${statuses.size} 项适配插件）"
            }

            val installable = statuses.filter { it.canInstall }
            val needInstallCount = installable.count { !it.isUpToDate }
            val allBtnLabel = when {
                installable.isEmpty() -> "暂无可用云端插件（请检查网络）"
                needInstallCount > 0 -> "一键从云端安装/更新全部适配插件（待处理 $needInstallCount 项）"
                else -> "一键从云端重新安装全部适配插件（均已最新）"
            }

            val allButtons = mutableListOf<View>()
            fun setButtonsEnabled(enabled: Boolean) {
                for (b in allButtons) {
                    b.isEnabled = enabled
                    b.alpha = if (enabled) 1f else 0.55f
                }
            }

            val installAllBtn = actionButton(allBtnLabel, primary = true, full = true) {}
            allButtons += installAllBtn
            installAllBtn.isEnabled = installable.isNotEmpty() && !com.cardesk.launcher.oem.OemPluginInstaller.isBusy()
            if (!installAllBtn.isEnabled) installAllBtn.alpha = 0.55f
            installAllBtn.setOnClickListener {
                val forceReinstall = needInstallCount == 0
                val title = if (forceReinstall) "从云端重新安装全部插件？" else "一键从云端安装适配插件？"
                val names = installable.joinToString("\n") { "• ${it.spec.title}\n  ${it.sourceLabel}" }
                showConfirmDialog(
                    title = title,
                    message = "将从云端为 ${com.cardesk.launcher.oem.OemTargetProfile.displayName} 下载并静默安装：\n\n$names\n\n" +
                        "安装完成后底栏或媒体服务可能会短暂重载 1~2 秒，确定继续吗？",
                    confirmLabel = "开始下载并安装",
                ) {
                    if (!alive) return@showConfirmDialog
                    setButtonsEnabled(false)
                    statusText.text = "正在准备从云端下载安装…"
                    com.cardesk.launcher.oem.OemPluginInstaller.installAll(
                        context = context,
                        statuses = installable,
                        forceReinstall = forceReinstall,
                        onProgress = { msg -> if (alive) statusText.text = msg },
                        onFinished = { _, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (alive) {
                                statusText.text = msg
                                selectKeepingScroll(selectedKey)
                            }
                        },
                    )
                }
            }

            section("适配插件清单（${statuses.size} 项）")
            for (st in statuses) {
                kvRow(st.spec.title, st.statusLabel, st.isUpToDate)
                note("${st.spec.description}\n${st.sourceLabel} · 包名：${st.spec.pkg}")
                val shortName = st.spec.title.substringBefore('（')
                val singleLabel = when {
                    !st.canInstall -> "云端暂未匹配（检查网络或稍后重试）"
                    st.isUpToDate -> "重新安装「$shortName」"
                    st.installedVersion > 0 -> "升级「$shortName」"
                    else -> "下载并安装「$shortName」"
                }
                val actionRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val isPrimaryInstall = !st.isUpToDate && st.canInstall
                val singleBtn = Ui.text(
                    context,
                    singleLabel,
                    20f,
                    if (isPrimaryInstall) pal.accentInk else glassPal.textMain,
                    bold = true,
                ).apply {
                    gravity = Gravity.CENTER
                    minHeight = 58
                    setPadding(24, 14, 24, 14)
                    background = if (isPrimaryInstall) {
                        oemCardBg(context, glassPal.accent, 0, styleButtonRadius())
                    } else {
                        oemCardBg(context, glassPal.softBg, glassPal.border, styleButtonRadius())
                    }
                    isClickable = true
                    if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                }
                allButtons += singleBtn
                singleBtn.isEnabled = st.canInstall && !com.cardesk.launcher.oem.OemPluginInstaller.isBusy()
                if (!singleBtn.isEnabled) singleBtn.alpha = 0.55f
                singleBtn.setOnClickListener {
                    setButtonsEnabled(false)
                    statusText.text = "正在准备下载 ${st.spec.title}…"
                    com.cardesk.launcher.oem.OemPluginInstaller.installSingle(
                        context = context,
                        status = st,
                        onProgress = { msg -> if (alive) statusText.text = msg },
                        onFinished = { _, msg ->
                            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            if (alive) {
                                statusText.text = msg
                                selectKeepingScroll(selectedKey)
                            }
                        },
                    )
                }
                actionRow.addView(singleBtn, LinearLayout.LayoutParams(0, -2, 1f))

                if (st.canUninstall) {
                    val isRro = st.spec.type == com.cardesk.launcher.oem.OemPluginInstaller.PluginType.DOCK_RRO_OVERLAY
                    val removeWord = if (isRro) "卸载" else "退回原厂"
                    val uninstallBtn = Ui.text(context, removeWord, 20f, glassPal.danger, bold = true).apply {
                        gravity = Gravity.CENTER
                        minHeight = 58
                        minWidth = 152
                        setPadding(24, 14, 24, 14)
                        background = oemCardBg(context, glassPal.dangerSoft, glassPal.dangerBorder, styleButtonRadius())
                        isClickable = true
                        if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
                    }
                    allButtons += uninstallBtn
                    uninstallBtn.isEnabled = !com.cardesk.launcher.oem.OemPluginInstaller.isBusy()
                    if (!uninstallBtn.isEnabled) uninstallBtn.alpha = 0.55f
                    uninstallBtn.setOnClickListener {
                        val confirmMsg = if (isRro) {
                            "将关闭并卸载「$shortName」（${st.spec.pkg}），恢复原厂实心底栏。确定继续吗？"
                        } else {
                            "将卸载「$shortName」（${st.spec.pkg}）的修改版覆盖更新并退回原厂系统版本，对应服务会短暂重载 1~2 秒。确定继续吗？"
                        }
                        showConfirmDialog(
                            title = "确认$removeWord「$shortName」？",
                            message = confirmMsg,
                            confirmLabel = "确认$removeWord",
                            danger = true,
                        ) {
                            if (!alive) return@showConfirmDialog
                            setButtonsEnabled(false)
                            statusText.text = "正在$removeWord「$shortName」…"
                            com.cardesk.launcher.oem.OemPluginInstaller.uninstallSingle(
                                context = context,
                                status = st,
                                onProgress = { msg -> if (alive) statusText.text = msg },
                                onFinished = { _, msg ->
                                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                                    if (alive) {
                                        statusText.text = msg
                                        selectKeepingScroll(selectedKey)
                                    }
                                },
                            )
                        }
                    }
                    actionRow.addView(uninstallBtn, LinearLayout.LayoutParams(-2, -2).also { it.leftMargin = 12 })
                }
                hostCol.addView(actionRow, LinearLayout.LayoutParams(-1, -2).also {
                    it.topMargin = 8
                    it.bottomMargin = 14
                })
            }

            val refreshBtn = actionButton("刷新云端插件清单", primary = false, full = true) {
                selectKeepingScroll(selectedKey)
            }
            allButtons += refreshBtn
        }

        com.cardesk.launcher.oem.OemPluginInstaller.inspectPluginsAsync(context) { res ->
            renderLoaded(res)
        }
    }

    /**
     * 清理与卸载（增强桌面缓存/数据清理 + 一键卸载恢复原厂桌面）。
     */
    private fun pageMaintenance() {
        var alive = true
        pageTeardown = { alive = false }
        fun fmtSize(bytes: Long): String = when {
            bytes >= 1 shl 20 -> String.format("%.2f MB", bytes / 1048576f)
            bytes >= 1 shl 10 -> String.format("%.1f KB", bytes / 1024f)
            else -> "$bytes B"
        }

        section("缓存与数据清理")
        val cacheRow = kvRow("增强桌面缓存", "计算中…", false)
        val dataRow = kvRow("增强配置与私有数据", "计算中…", false)
        note("仅清理增强桌面自身的缓存、日志、自定义壁纸缓存与增强配置，不会删除原车桌面卡片布局数据库。")

        fun refreshStorage() {
            val appCtx = context.applicationContext
            Thread({
                val stats = com.cardesk.launcher.oem.OemMaintenance.inspectStorage(appCtx)
                post {
                    if (!alive) return@post
                    cacheRow.text = fmtSize(stats.cacheBytes)
                    dataRow.text = fmtSize(stats.dataBytes)
                }
            }, "cardesk-storage-inspect").start()
        }

        actionButton("仅清理缓存", primary = false, full = true) {
            val appCtx = context.applicationContext
            Thread({
                val freed = com.cardesk.launcher.oem.OemMaintenance.clearCache(appCtx)
                post {
                    Toast.makeText(context, "缓存已清理，释放 ${fmtSize(freed)}", Toast.LENGTH_LONG).show()
                    if (alive) refreshStorage()
                }
            }, "cardesk-clear-cache").start()
        }

        actionButton("清理缓存与增强数据", primary = false, full = true) {
            showConfirmDialog(
                title = "清理缓存与增强数据",
                message = "将清空增强桌面的全部缓存、日志、自定义壁纸缓存及增强设置项（恢复默认配置），原车桌面卡片布局不受影响。是否继续？",
                confirmLabel = "确认清理",
                danger = true,
            ) {
                val appCtx = context.applicationContext
                Thread({
                    val freed = com.cardesk.launcher.oem.OemMaintenance.clearEnhancerData(appCtx)
                    OemThemeConfig.reload(appCtx)
                    post {
                        Toast.makeText(
                            context,
                            "已清理缓存与增强数据（释放 ${fmtSize(freed)}），部分设置重启桌面后生效",
                            Toast.LENGTH_LONG,
                        ).show()
                        onThemeOrStyleChanged?.invoke()
                        if (alive) refreshStorage()
                    }
                }, "cardesk-clear-data").start()
            }
        }

        refreshStorage()

        section("一键卸载（恢复原厂桌面）")
        val pluginSummaryRow = kvRow("已检测增强插件", com.cardesk.launcher.oem.OemMaintenance.installedPluginSummary(context), true)
        val uninstallStatus = Ui.text(context, "", 20f, glassPal.textSub).apply {
            setLineSpacing(6f, 1f)
            visibility = View.GONE
        }
        hostCol.addView(uninstallStatus, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 })
        note(
            "「仅卸载增强插件」将卸载透明 Dock 插件（RRO）、修改版媒体中心（ecarx.xsf.mediacenter）及修改版小咔语音助手（com.ecarx.xiaokagui），并保留增强桌面；\n" +
                "「一键卸载并恢复原厂桌面」将同时复原方控/按键增强、清理增强桌面数据，并卸载增强桌面恢复原厂默认版本。",
        )

        val uninstallPluginsBtn = actionButton("仅卸载增强插件（保留桌面）", primary = false, full = true) {}
        val uninstallBtn = actionButton("一键卸载并恢复原厂桌面", primary = false, danger = true, full = true) {}

        uninstallPluginsBtn.setOnClickListener {
            showConfirmDialog(
                title = "确认仅卸载增强插件？",
                message = "将卸载透明 Dock 插件、修改版媒体中心及修改版小咔语音助手并恢复原厂组件，增强桌面与现有设置将保留。确定继续吗？",
                confirmLabel = "确认卸载插件",
                danger = true,
            ) {
                if (!alive) return@showConfirmDialog
                uninstallPluginsBtn.isEnabled = false
                uninstallPluginsBtn.alpha = 0.6f
                uninstallBtn.isEnabled = false
                uninstallBtn.alpha = 0.6f
                uninstallStatus.visibility = View.VISIBLE
                uninstallStatus.text = "正在准备卸载插件…"
                com.cardesk.launcher.oem.OemMaintenance.uninstallPluginsOnly(
                    context = context,
                    onProgress = { msg ->
                        if (alive) uninstallStatus.text = msg
                    },
                    onFinished = { _, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        if (alive) {
                            uninstallStatus.text = msg
                            pluginSummaryRow.text = com.cardesk.launcher.oem.OemMaintenance.installedPluginSummary(context)
                            uninstallPluginsBtn.isEnabled = true
                            uninstallPluginsBtn.alpha = 1f
                            uninstallBtn.isEnabled = true
                            uninstallBtn.alpha = 1f
                        }
                    },
                )
            }
        }

        uninstallBtn.setOnClickListener {
            showConfirmDialog(
                title = "确认一键卸载增强桌面？",
                message = "将复原方控/按键增强，卸载所有配套插件及增强桌面，并恢复车机原厂默认桌面。确定继续吗？",
                confirmLabel = "确认卸载",
                danger = true,
            ) {
                if (!alive) return@showConfirmDialog
                uninstallPluginsBtn.isEnabled = false
                uninstallPluginsBtn.alpha = 0.6f
                uninstallBtn.isEnabled = false
                uninstallBtn.alpha = 0.6f
                uninstallStatus.visibility = View.VISIBLE
                uninstallStatus.text = "正在准备卸载…"
                com.cardesk.launcher.oem.OemMaintenance.uninstallAllAndRestoreOem(
                    context = context,
                    onProgress = { msg ->
                        if (alive) uninstallStatus.text = msg
                    },
                    onFinished = { ok, msg ->
                        Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                        if (alive) {
                            uninstallStatus.text = msg
                            if (!ok) {
                                uninstallPluginsBtn.isEnabled = true
                                uninstallPluginsBtn.alpha = 1f
                                uninstallBtn.isEnabled = true
                                uninstallBtn.alpha = 1f
                            }
                        }
                    },
                )
            }
        }
    }

    /**
     * 「关于」页（开源信息 + 免责声明）。
     *
     * ## 许可口径
     *
     * 依据仓库根目录 `LICENSE`：采用 **PolyForm Noncommercial License 1.0.0**，
     * 并附带「附加署名要求（Attribution Requirement）」：非商业用途免费使用、修改与分发，
     * 商业用途需作者书面授权，分发须保留版权声明、`Required Notice` 与 `LICENSE` 文件。
     */
    private fun pageAbout() {
        section("座舱信息")
        kvRow("应用名称", "Neon", true)
        kvRow("当前版本", appVersionLabel(), true)
        kvRow("适配平台", "领克 03 · E03（Android 10 · 64 位）", true)
        kvRow("云端更新与壁纸源", "https://ota.jdoer.com", true)

        section("车辆识别")
        val vinRow = kvRow("车辆 VIN", "读取中…", false)
        VinReader.refresh(context) { value ->
            val text = value ?: "读不到"
            vinRow.post { vinRow.text = text }
        }
    }

    /** 交流反馈群图文卡片：左侧白底入群二维码，右侧群信息与一键复制群号按钮。 */
    private fun feedbackGroupCard() {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = settingsSurfaceBg(glassPal.softBg, glassPal.border, styleRowRadius())
            setPadding(24, 22, 24, 22)
        }
        val qrFrame = FrameLayout(context).apply {
            background = Ui.round(0xFFFFFFFF.toInt(), 18f)
            setPadding(10, 10, 10, 10)
        }
        val qrView = android.widget.ImageView(context).apply {
            setImageResource(com.cardesk.launcher.FusedHost.drawableId(context, "qq_group_qr", com.cardesk.launcher.R.drawable.qq_group_qr))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = "CarDesk 交流反馈群入群二维码"
        }
        qrFrame.addView(qrView, FrameLayout.LayoutParams(180, 180))
        card.addView(qrFrame, LinearLayout.LayoutParams(200, 200))

        val info = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        info.addView(
            Ui.text(context, QQ_GROUP_NAME, 28f, glassPal.textMain, bold = true),
            LinearLayout.LayoutParams(-1, -2),
        )
        info.addView(
            Ui.text(context, "QQ 群号：$QQ_GROUP_NUMBER", 23f, glassPal.accent, bold = true),
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 8 },
        )
        info.addView(
            Ui.text(
                context,
                "遇到问题、功能建议或抢先体验开发版，欢迎使用手机 QQ 扫描左侧二维码入群交流。",
                20f,
                glassPal.textSub,
            ).apply { setLineSpacing(6f, 1f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10 },
        )
        val copyBtn = Ui.text(context, "复制群号", 21f, pal.accentInk, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = 54
            setPadding(28, 10, 28, 10)
            background = oemPillBg(glassPal.accent, styleButtonRadius())
            isClickable = true
            if (oemEnhancedMode) oemAttachTactilePress(this) { glassPal.uiStyle } else Motion.press(this)
            setOnClickListener { copyQqGroupNumber() }
        }
        info.addView(
            copyBtn,
            LinearLayout.LayoutParams(-2, 54).apply { topMargin = 16 },
        )
        card.addView(
            info,
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 28 },
        )
        hostCol.addView(
            card,
            LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = 6
                bottomMargin = 12
            },
        )
    }

    /** 复制交流反馈 QQ 群号到剪贴板并提示。 */
    private fun copyQqGroupNumber() {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("CarDesk 交流反馈群", QQ_GROUP_NUMBER))
        }
        Toast.makeText(context, "QQ 群号 $QQ_GROUP_NUMBER 已复制", Toast.LENGTH_SHORT).show()
        Logx.event(LogTags.SETTING, "复制交流反馈群号", "group" to QQ_GROUP_NUMBER)
    }

    /** 一组段落：每条单独一段，行距比 [note] 松一点，长文本读起来不挤。 */
    private fun paragraphs(items: List<String>) {
        for ((i, item) in items.withIndex()) {
            hostCol.addView(
                Ui.text(context, item, 20f, pal.textDim).apply { setLineSpacing(8f, 1f) },
                LinearLayout.LayoutParams(-1, -2).also { it.topMargin = if (i == 0) 6 else 16 },
            )
        }
    }

    /** 当前版本号（`1.0.1037（4133）`）。读不到就写「?」，不编。 */
    private fun appVersionLabel(): String = runCatching {
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pi = pm.getPackageInfo(context.packageName, 0)
        val name = pi.versionName ?: "?"
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
        "$name（$code）"
    }.getOrDefault("?")

    /**
     * 打开项目主页。
     *
     * 车机上不一定有浏览器（很多车机系统不装）→ 打不开就**复制到剪贴板**，
     * 别让用户点了没反应。
     */
    private fun openRepoPage() {
        val opened = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(REPO_URL))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.isSuccess
        if (!opened) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("CarDesk 源码仓库", REPO_URL))
            }
            Toast.makeText(context, "没有可用浏览器，仓库地址已复制", Toast.LENGTH_LONG).show()
        }
        Logx.event(LogTags.SETTING, "打开项目主页", "url" to REPO_URL, "opened" to opened)
    }

    companion object {
        /** 原车桌面增强模式下隐藏的 CarDesk 独占桌面布局及系统冗余页。 */
        private val OEM_HIDDEN_KEYS = setOf(
            "boot", "dualpip", "dock", "overlays",
            "oemsettings", "native", "diagnostics",
        )
        // 壳层几何
        //
        // 画板实测（1920×1080）：导航 x=24..396（宽 372）、内容 x=420..1896、
        // 两块面板 y=64..1056，面板之间 24px 空隙。
        // 这些数只描述**设计坐标**，实际布局按 [Design.W]/[Design.H] 算，
        // 小屏（compact）时整体收紧。

        /** 浮层左右外边距。 */
        const val SHELL_SIDE = 24

        /** 浮层上边距（画板 64：上面留出状态栏那条）。 */
        const val SHELL_TOP = 64

        /** 浮层下边距。 */
        const val SHELL_BOTTOM = 24

        /** 两块面板之间的空隙。 */
        const val SHELL_GAP = 24

        /**
         * 暗罩 alpha：**26%**（画板口径 `rgba(0,0,0,.26)`）。
         *
         * 只用 alpha、RGB 取当前主题 `scrim`：
         * 日间是浅灰、夜间是深墨蓝 —— 同一个「26%」在两种主题下都对，
         * 也不用新增一个硬编码颜色。
         */
        const val SHELL_SCRIM_ALPHA = 66

        /** 左侧导航面板宽。 */
        const val NAV_W = 320

        /** 浮层圆角（对齐桌面磨砂卡片体系：主面板 20 / 卡片 16 / 子行 14 / 按钮 12）。 */
        const val PANEL_RADIUS = 20f

        /** 卡片圆角。 */
        const val CARD_RADIUS = 16f

        /** 行 / 值胶囊圆角。 */
        const val ROW_RADIUS = 14f

        /** 动作按钮 / 分段选项圆角。 */
        const val BUTTON_RADIUS = 12f

        /** 胶囊圆角。 */
        const val PILL = 999f

        /** 右栏内容区左右内边距。 */
        const val CONTENT_PAD = 28

        /** 正文滚动区起点（相对内容面板顶，位于 84px 顶栏 + 1px 分隔线之下）。 */
        const val BODY_TOP = 88

        /** 页标题字号（32 粗体，车载屏幕远距清晰可读）。 */
        const val TITLE_SIZE = 32f

        /** 组标题字号（20 粗体）。 */
        const val GROUP_LABEL = 20f

        /** 组标题行高。 */
        const val GROUP_LABEL_H = 28

        /** 交流反馈 QQ 群名称与群号（与 README / 更新弹窗口径一致）。 */
        const val QQ_GROUP_NAME = "CarDesk 交流反馈群"
        const val QQ_GROUP_NUMBER = "170220182"

        /** 组间间距。 */
        const val GROUP_GAP = 20

        /** 统一行高（适配 24/19px 车载大号字阶）。 */
        const val ROW_H = 96

        /** s05 的「默认媒体源」行高（画板 ~62，是行内下拉而不是整块行）。 */
        const val MEDIA_DEFAULT_ROW_H = 62

        /**
         * 紧凑行高。
         *
         * 这些页面的画板行高**不是 128**：s02 底部那块「按键通路」自检区
         * 之所以被面板裁掉，就是因为六行 128 把 884px 的视口撑爆了。
         * 按画板量出来的档位收窄，按钮才落回面板内（画板 y986..1025）。
         */
        const val ROW_H_COMPACT = 106

        /** 更紧凑的一档。 */
        const val ROW_H_TIGHT = 78

        /** 媒体源浮层内容视图的标记（测试与 [hidePopup] 都靠它认）。 */
        const val MEDIA_POPUP_TAG = "settings_media_popup"

        /** 媒体源浮层宽度（画板 11：361，与 SourceMenuLayer 同值）。 */
        const val MEDIA_POPUP_W = 361

        /** 媒体源浮层高度（画板 11：625）。 */
        const val MEDIA_POPUP_H = 625

        /** 浮层标题行高（与 SourceMenuLayer 的 HEADER_H 一致）。 */
        const val MEDIA_POPUP_HEADER_H = 44

        /** 浮层每行高（与 SourceMenuLayer 的 ITEM_H 一致）。 */
        const val MEDIA_POPUP_ROW_H = 64

        /** 滑杆行标签宽度。 */
        const val SLIDER_LABEL_W = 260

        /** 滑杆行读数宽度（「100%」「36 sp」这类 4~6 字）。 */
        const val SLIDER_READOUT_W = 130

        /** 两栏正文之间的横向空隙。 */
        const val COLUMN_GAP = 34

        /** s20：左栏加宽至 660，避免「uid 1000 · 平台签名」等状态值折行拥挤。 */
        const val ADB_LEFT_W = 660
        const val ADB_COL_GAP = 24

        // s02 按键增强 ------------------------------------------------------

        /** 顶部「启用按键增强」开关行（画板 93）。 */
        const val KEY_SWITCH_ROW_H = 96

        /** 一个键位行（画板 单击 112 / 双击 106 / 长按 106）。 */
        const val KEY_ROW_H = 104

        /** 「目标驾驶模式」那行（画板 113，多一行副标题）。 */
        const val KEY_MODE_ROW_H = 110

        // s05 媒体源 --------------------------------------------------------

        /** 两列里左栏的宽度：画板胶囊右边缘在 x1135（正文左 450 ⇒ 685）。 */
        const val MEDIA_COL_W = 685

        /** 一个来源行的高度（画板行距 59；胶囊 30 高，留上下呼吸）。 */
        const val MEDIA_ROW_H = 56

        // s06 日夜模式 ------------------------------------------------------

        /** 三张「同步方式」卡片的高度（适配 24/19px 车载字阶）。 */
        const val CARD_CHOICE_H = 110

        /** 卡片之间的横向空隙（画板 21）。 */
        const val CARD_CHOICE_GAP = 20

        // ---- s23 系统诊断 -------------------------------------------------------

        /** 一条「系统能力」行的高度（画板行距 ~56）。 */
        const val S23_CAP_ROW_H = 56

        // ---- s22 默认设置 -------------------------------------------------------

        /** 一行的高度（画板行距 ~96）与右对齐按钮高度。 */
        const val S22_ROW_H = 96
        const val S22_BTN_H = 48

        // ---- s24 重启车机 -------------------------------------------------------

        /** 居中警告块的顶部留白（画板图标上沿在面板顶下 276）。 */
        const val RESTART_TOP = 180

        /** 图标方块尺寸（画板 110×96、圆角 28）。 */
        const val RESTART_TILE_W = 110
        const val RESTART_TILE_H = 96
        const val RESTART_TILE_RADIUS = 28f

        /** 图标淡底透明度 / 弧线粗细（都从 `pal.danger` 派生，无新色值）。 */
        const val RESTART_TILE_FILL_ALPHA = 0x1F
        const val RESTART_GLYPH_STROKE = 3.4f

        /** 标题 / 说明 / 按钮的纵向间距（画板 26 / 20 / 30）。 */
        const val RESTART_TITLE_TOP = 26
        const val RESTART_NOTE_TOP = 20
        const val RESTART_BTN_TOP = 30

        /** 「立即重启」按钮宽度 / 高度（画板 320×64）。 */
        const val RESTART_BTN_W = 320
        const val RESTART_BTN_H = 64

        // s09 歌词 ----------------------------------------------------------

        /** 左栏（首页中央歌词）栏宽：画板预览卡 x450..1068。 */
        const val LYRIC_COL_W = 618

        /** 歌词页两栏间距（画板 28）。 */
        const val LYRIC_COL_GAP = 28

        /** 歌词预览条高度（224px，确保三行大字歌词不裁切）。 */
        const val LYRIC_PREVIEW_H = 224

        // s07 壁纸 ----------------------------------------------------------

        /** 左栏（当前 / 自定义壁纸）栏宽：面板内 x450..1048。 */
        const val WALLPAPER_COL_W = 598

        /** 当前壁纸大预览的高度（画板 561×333；按栏宽 598 等比取 330）。 */
        const val WALLPAPER_PREVIEW_H = 330

        /** 自定义壁纸那块框的高度（画板空框 318）。 */
        const val WALLPAPER_CUSTOM_BOX_H = 300

        /** 预设壁纸缩略图 / 名字行的高度。 */
        const val WALLPAPER_THUMB_H = 100
        const val WALLPAPER_THUMB_LABEL_H = 34

        // ---- s11 Dock 与导航栏 -------------------------------------------------

        /** 左栏（原车 Dock / 状态栏）栏宽：面板内 x450..1020。 */
        const val DOCK_COL_W = 570

        /** 右栏「槽位（N 项） + 编辑槽位」那一行的高度（画板 ~62）。 */
        const val DOCK_SLOT_ROW_H = 84

        /** 「编辑槽位」小按钮的高度（画板 42；受内边距约束取 48）。 */
        const val DOCK_SLOT_BTN_H = 48

        /** 行标题字号（24px 车载清晰粗体）。 */
        const val ROW_TITLE = 24f

        /** 行说明字号（19px 车载弱字）。 */
        const val ROW_SUB = 19f

        /** 行内右侧控件与标题之间至少留出的距离。 */
        const val ROW_CONTROL_GAP = 24

        /** 紧凑状态行高。 */
        const val KV_ROW_H = 68

        /** 选择行的标签列宽（「轮播间隔」这种 4 个字的标签要放得下）。 */
        const val CHIP_LABEL_W = 300

        /** 胶囊标签高度。 */
        const val PILL_TAG_H = 38

        /** 胶囊标签字号。 */
        const val PILL_TAG_TEXT = 18f

        /** 胶囊标签底色透明度（同色 12%）。 */
        const val PILL_TAG_FILL_ALPHA = 0x1F

        /** 胶囊标签描边透明度（同色 20%）。 */
        const val PILL_TAG_STROKE_ALPHA = 0x33

        /** 并排按钮之间的横向空隙。 */
        const val BUTTON_GAP = 16

        // ---- 诊断日志（画板 s25）---------------------------------------------

        /** 左栏宽度：面板内 x450..1240（右栏「最近日志」起 x1273）。 */
        const val LOG_LEFT_W = 790

        /** 日志级别那行 chips 的高度。 */
        const val LOG_CHIP_ROW_H = 84

        /** 日志页三枚横排按钮的高度。 */
        const val LOG_BUTTON_H = 64

        /** 最近日志预览取多少行（画板右栏一屏约 20 行，取 40 可滚动看）。 */
        const val LOG_PREVIEW_LINES = 40

        /** 日志行内的时间字号 / 时间列宽。 */
        const val LOG_TIME_TEXT = 18f
        const val LOG_TIME_W = 100

        /** 级别徽标字号 / 尺寸 / 圆角。 */
        const val LOG_BADGE_TEXT = 17f
        const val LOG_BADGE_W = 30
        const val LOG_BADGE_H = 30
        const val BADGE_RADIUS = 6f

        /** 日志正文字号。 */
        const val LOG_BODY_TEXT = 18f

        /** 单条日志行高（含 1px 分隔线）。 */
        const val LOG_LINE_H = 44

        /** 导航内边距。 */
        const val NAV_PAD = 14

        /** 导航树起点。 */
        const val TREE_TOP = 16

        /** 导航组标题字号（左对齐弱对比分类头）。 */
        const val NAV_LABEL = 17f

        /** 导航条目字号（配 25px 线性图标，车载远距清晰）。 */
        const val NAV_ITEM = 24f

        /** 导航组标题左边距（相对面板）。 */
        const val TREE_GROUP_X = NAV_PAD

        /** 导航条目左边距（相对面板）。 */
        const val TREE_ITEM_X = NAV_PAD

        /** 导航条目宽。 */
        const val TREE_ITEM_W = NAV_W - NAV_PAD * 2

        /** 导航条目行高。 */
        const val TREE_ITEM_H = 54

        /** 导航条目行距。 */
        const val TREE_ITEM_STEP = 58

        /** OEM 7 页精简导航条目的宽裕盲操行高 / 行距（全 7 页一屏完整显示，零垂直滚动）。 */
        const val OEM_TREE_ITEM_H = 62
        const val OEM_TREE_ITEM_STEP = 70

        /** 组标题 → 首条目间距。 */
        const val TREE_GROUP_STEP = 30

        /** 组尾 → 下一组组标题间距。 */
        const val TREE_GROUP_END = 14

        /** 按钮左右内边距（整行按钮的文字缩进）。 */
        const val BUTTON_PAD = 24


        /**
         * **说明行**（[note] 生成的 TextView）的标记 —— 测试用。
         *
         * ## 为什么要有这个
         *
         * 把设置页里啰嗦的功能描述、需求解释全删了，
         * 只留状态、风险警告、法律声明这几类。
         * 但「删掉」很容易，「别又加回来」很难 ——
         * 光看源码里的 [note] 调用没法一眼数清还剩哪些说明文字。
         *
         * 所以给说明行打个标记，测试顺着视图树就能把它们**挑出来**，
         * 一条一条对着白名单核。
         */
        val NOTE_MARK = Any()

        /**
         * **开关行副标题**的标记 —— 测试用，理由同 [NOTE_MARK]。
         *
         * 副标题也是「功能描述」的主要载体（`switchRow` 的第三个实参）。
         */
        val SUBTITLE_MARK = Any()

        // 下拉选择

        /**
         * 下拉行的「当前值」标记。
         *
         * 测试要能断言「媒体源那一行显示的确实是当前选中的来源」，
         * 所以这个 TextView 得能**从视图树里被认出来**。
         */
        val DROPDOWN_VALUE_MARK = Any()

        /** 下拉展开后的**每个选项**的标记。 */
        val DROPDOWN_OPTION_MARK = Any()

        /**
         * chip 分段控件的标记。
         *
         * 有了它，测试才能断言「媒体源页**已经没有** chip 行了」——
         * 否则「改回 chip 行」这种回退没人拦。
         */
        val CHIP_SEG_MARK = Any()

        /**
         * 操作按钮（[actionButton]）的标记。
         *
         * 用它守住「按钮底边要留间距」——
         * 之前按钮底边直接贴住下一行的标题，看着像压在上面。
         */
        val ACTION_BUTTON_MARK = Any()

        /** 局域网传输页的二维码边长（设计 px）。 */
        const val QR_SIZE_PX = 300

        // 开源与声明

        /** 项目仓库地址（「开源与声明」页 + 「打开项目主页」用同一个）。 */
        const val REPO_URL = "https://github.com/Bigcaibird/cardesk"

        /** 页面上显示的仓库地址（去掉协议前缀，好读）。 */
        const val REPO_URL_TEXT = "github.com/Bigcaibird/cardesk"

        /**
         * 免责声明正文（一条一段）。
         *
         * 措辞口径：
         * - 与车厂无隶属 / 授权关系（第三方个人项目必写）；
         * - 会读取车辆状态并下发控制指令，风险自负；
         * - 按「现状」提供，不作担保；
         * - 遵守车辆使用规范与当地法规；
         * - 日志与局域网传输的知情说明。
         *
         * 放在 [companion object] 里是为了**改文案只改一处**。
         */
        val DISCLAIMER_ITEMS: List<String> = listOf(
            "1. 本项目为个人开发的第三方开源项目，与任何汽车厂商、供应商及其关联公司不存在隶属、" +
                "赞助、授权或合作关系；产品名称、商标与车型信息仅用于说明兼容性，相关权利归各自权利人所有。",
            "2. 本应用会通过系统接口读取车辆状态（空调、车门、车窗、续航、油量、胎压等），" +
                "并可能向车辆下发控制指令。安装、启用或使用本应用所引发的任何直接或间接后果，" +
                "包括但不限于车辆状态显示异常、第三方应用行为异常、系统不稳定或数据丢失等，均由使用者自行承担。",
            "3. 本应用按「现状」提供，不作任何明示或默示的担保，包括但不限于适销性、特定用途适用性、" +
                "不侵权及不受干扰的担保；在法律允许的最大范围内，作者不对使用本应用造成的任何损失承担责任。",
            "4. 使用前请自行确认车辆使用规范、当地法律法规与安全要求；因违反规定或不当使用造成的后果由使用者自行承担。",
            "5. 本应用的诊断日志只写入车机本地，不会自动上传。发现本应用与车辆系统或其他应用存在冲突时，请停止使用并通过仓库反馈。",
        )

        /**
         * 旧壳层的固定尺寸（PANEL_H / PANEL_LEFT / PANEL_TOP / LEFT_W / CONTENT_W /
         * TREE_VIEW_H）已随「两块玻璃面板铺满画板」一起删掉：
         * 现在尺寸全部按 [Design.W]/[Design.H] 现算，见 [build]。
         */

        /**
         * 「没有底色」的透明色。
         *
         * 未选中的分段项 / 导航条目**看起来**是「没有背景」，
         * 但颜色要渐变就得有一个能改颜色的 drawable 可改 ——
         * 所以背景**始终存在**，未选中时画成透明（等于没有）。
         */
        private const val TRANSPARENT = 0x00000000

        /** 方控桥接开关（本应用自有的开关位；用车机 SDK 的 SessionBridge）。 */
        const val KEY_BRIDGE_ENABLED = "session_bridge_enabled"

        /** 按键动作清单。 */
        val KEY_ACTION_LABELS: List<String> = listOf("无", "切换驾驶模式", "打开 360", "唤起语音助手")

        /** 按键动作编码。 */
        val KEY_ACTION_VALUES: List<Int> = listOf(
            Prefs.ACTION_NONE, Prefs.ACTION_DRIVE_MODE, Prefs.ACTION_360_TOGGLE, Prefs.ACTION_VOICE_ASSIST,
        )
    }
}

/**
 * 画板 s01 的开关：**64×36** 胶囊轨道 + 28 白圆点。
 *
 * 尺寸按画板量出来的比例（行高 128 里开关占 36，视觉重量和 18px 标题配得上）；
 * 共享的 `ToggleSwitch` 是 76×44，在 128 的行里偏胖，所以这里单独画一个 ——
 * 交互不变（点一下切换）。
 *
 * 两态：
 * - 开：accent 实底 + 白圆点在右；
 * - 关：**40% 白**轨道 + 白圆点在左（日间白玻璃上 40% 白看不见，压到 12%，见 [OFF_ALPHA_DAY]）。
 *
 * ## 动效
 *
 * 圆点从一头滑到另一头（[MotionSpec.KNOB_DURATION] = 200ms），
 * 不是「啪」地瞬移过去 —— 瞬移的话用户会以为是两张不同的图，
 * 滑过去才知道「这是个开关」。
 * 按下时也有反馈（[MotionSpec.PRESS_SCALE_ICON]），
 * 否则「点开关」和「点普通文字」手感一样。
 */
private class BoardSwitch(context: Context) : View(context) {

    /** 开启时的强调色。 */
    var tint: Int = Skin.ACCENT

    /** 是否开启。 */
    var checked: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // 还没挂到窗口上时是**初始状态**，不是「切换」——
            // 那时候播动画就成了「打开设置页时开关自己滑了一下」。
            if (isAttachedToWindow) {
                animateKnob(value)
            } else {
                knobCx = if (value) ON_CX else OFF_CX
                invalidate()
            }
        }

    /**
     * 圆点当前的横坐标（动画中间态也用它）。
     *
     * 之前是在 [onDraw] 里按 [checked] 现算的 ——
     * 那样圆点只能瞬移，看不出它滑过去。记成字段才能画动画中间态。
     */
    private var knobCx = OFF_CX

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    init {
        isClickable = true
        // 按下也要有反馈，否则「点开关」和「点普通文字」手感一样。
        Motion.press(this, MotionSpec.PRESS_SCALE_ICON)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(SW, SH)
    }

    /** 切换开关。 */
    fun toggle() {
        checked = !checked
    }

    /**
     * 圆点滑到新位置。
     *
     * 和对话框里的 [com.cardesk.launcher.ui.dialogs.FlatSwitch] 同一套做法：
     * [Motion.animateProgress] 每帧给一个 0→1 的进度，圆点位置在两端之间插值。
     */
    private fun animateKnob(target: Boolean) {
        val from = knobCx
        val to = if (target) ON_CX else OFF_CX
        Motion.animateProgress(this, MotionSpec.KNOB_DURATION) { t ->
            knobCx = from + (to - from) * t
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        rect.set(0f, 0f, w, h)

        // —— 轨道 ——
        //
        // 开启：accent 实底（画板口径）。
        // 关闭：**40% 白**（画板口径）。但 40% 白落在日间的白色玻璃上等于看不见，
        // 所以「40% 白」只在夜间成立；日间取同一 token（`text`）的 12%，
        // 落在白底上正好是画板那种浅灰 —— 同一个规则、两个亮度档，不新增色值。
        paint.style = Paint.Style.FILL
        paint.color = if (checked) {
            tint
        } else {
            if (Skin.isNight) 0x38FFFFFF else 0x260F172A
        }
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1f
        paint.color = if (checked) tint else if (Skin.isNight) 0x26FFFFFF else 0x1E0F172A
        rect.inset(0.5f, 0.5f)
        canvas.drawRoundRect(rect, h / 2f, h / 2f, paint)
        rect.set(0f, 0f, w, h)

        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(knobCx, h / 2f, KNOB / 2f, paint)
    }

    companion object {
        /** 开关宽（设计 px）—— 画板行内开关约 64×36。 */
        const val SW = 64

        /** 开关高（设计 px）。 */
        const val SH = 36

        /** 圆点直径（设计 px）。 */
        const val KNOB = 28f

        /** 关闭态圆点圆心（设计 px）—— 轨道内留 4px。 */
        private const val OFF_CX = 4f + KNOB / 2f

        /** 开启态圆点圆心（设计 px）。 */
        private const val ON_CX = SW - 4f - KNOB / 2f

        /** 关闭态轨道的白度：夜间 40%（验收口径）。 */
        private const val OFF_ALPHA_NIGHT = 0x66

        /** 关闭态轨道的白度：日间 12%（40% 白在白玻璃上看不见，取同一 token 压暗）。 */
        private const val OFF_ALPHA_DAY = 0x1F
    }
}

