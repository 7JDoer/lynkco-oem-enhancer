package com.cardesk.launcher.oem.widgets

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.WEATHER_KEY_SKY
import com.cardesk.launcher.core.WEATHER_KEY_TEMP
import com.cardesk.launcher.core.WeatherDesk
import com.cardesk.launcher.core.car3d.Car3dAssets
import com.cardesk.launcher.core.car3d.Car3dPainter
import com.cardesk.launcher.core.car3d.CarPose
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MediaText
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.PodcastDetector
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.oem.OemCardEnhancer
import com.cardesk.launcher.vehicle.BatteryVoltageProbe
import com.cardesk.launcher.vehicle.HarmanAudioController
import com.cardesk.launcher.vehicle.OemWindowController
import com.cardesk.launcher.vehicle.VehicleInfo
import com.cardesk.launcher.vehicle.VehicleSignalSampler
import java.util.Locale

/**
 * Neon 3.0 · 方案 D V4 物理第 1 屏（`0 屏` · 开机/Home 键默认首屏）：
 * - **左侧 `1216px`（66.4%）音频与蓝牙播客主舞台**：
 *   - 顶栏：当前活跃音源状态 + 哈曼 Infinity 声学场景胶囊（点击打开调音抽屉）+ 右侧 `[ 蓝牙 | QQ音乐 ]` 二段切换胶囊（与 CarPlay 彻底物理隔离防误触）；
 *   - 中央：蓝牙/播客态保留移动端原始完整标题（不强拆冒号）、黑胶声学同心波纹缺省封面、唯一互补时长行 `剩余 X 小时 Y 分`（不重复显示已收听）；
 *     有时间轴歌词的车机歌曲态自动切换 3 行光学渐隐大字歌词 + 左侧 4dp 激光聚焦短线；
 *   - 底部：全宽 4dp 激光进度条 + **全宽对齐雕塑石墨钛灰琴键组**（蓝牙态 3 键 `1 : 1.65 : 1`，无“打开播放器”、无刺眼白块、无“暂停”文字；车机播放器态 5 键）。
 * - **右侧 `592px`（32.3%）车况微中枢 + `2×2` 双色物理触感键帽**：
 *   - 上卡：左上常驻实时车速 + 右上联网气温与天气（地库无网回落 `getAmbTIndcd()`）+ 俯视 03 数字孪生车模（开门珊瑚红空间门翼 + 熄火态四窗及天窗琥珀黄提醒 + 胎压无红框微提示）+ 底部无箭头对称可点击行 `剩余油量 xx.x L | 蓄电池 xx.x V`（点击弹出《监测与快捷》）；
 *   - 下区：`a. CarPlay（iPhone 图标）`、`b. Neon 设置`、`c. 车窗透气（仅四窗降半）`、`d. 一键关窗（四窗与天窗全关）` 统一冷白骨架 + 主题点缀色双色矢量键帽。
 */
@SuppressLint("ViewConstructor")
class OemDualStagePrimaryView(
    context: Context,
    private val onSwitchToBluetooth: () -> Unit,
    private val onSwitchToCarMusic: () -> Unit,
    private val onOpenCarMusicApp: () -> Unit,
    private val onOpenCarPlay: () -> Unit,
    private val onOpenNeonSettings: () -> Unit,
    private val onOpenMonitorModal: () -> Unit,
    private val onOpenHarmanDrawer: () -> Unit = {},
    private val onOpenDriveModeDrawer: () -> Unit = {},
) : FrameLayout(context),
    MusicController.Listener,
    MusicController.ActionStateListener,
    OemThemeRefreshable {

    private val prefs = Prefs(context.applicationContext)
    private var themeVersion: Int = OemThemeConfig.version
    private var attached = false
    private var pageVisible = true

    // ---- 音频/歌词状态 ----
    private var isBluetoothSlot: Boolean = true
    private var carMusicShortLabel: String = "QQ音乐"
    private var manualSlotSwitchGuardUntilMs: Long = 0L
    private var currentTrack: TrackInfo? = null
    private var currentTimeline: LyricTimeline? = null
    private var currentLyricIndex: Int = -1
    private var currentFav: MediaActions.FavoriteState = MediaActions.FavoriteState.UNKNOWN
    private var lastRenderedArtwork: android.graphics.Bitmap? = null

    // ---- 车况与天气状态 ----
    private var latestVehicle: VehicleInfo = OemCardEnhancer.latestVehicleInfoSnapshot()
    private var latestHarmanSnapshot: HarmanAudioController.Snapshot = HarmanAudioController.snapshot()
    private var networkTemp: Int? = null
    private var networkSky: String = ""
    private var weatherDesk: WeatherDesk? = null
    private val weatherStartRunnable = Runnable {
        if (attached) {
            runCatching { weatherDesk?.start() }
            scheduleNextWeatherRefresh()
        }
    }
    private val weatherRefreshRunnable = object : Runnable {
        override fun run() {
            if (!attached) return
            if (com.cardesk.launcher.core.HomeForeground.isOnScreen) {
                runCatching { weatherDesk?.requestFresh() }
            }
            scheduleNextWeatherRefresh()
        }
    }
    private var optimisticWindowAction: Boolean? = null // true = 刚发四窗降半，false = 刚发四窗+天窗全关

    // ---- 左侧主舞台视图引用 ----
    private val audioStageCard: LinearLayout
    private val sourceGlyphView: SourceGlyphView
    private val sourceTitleTv: TextView
    private val sourceActiveDot: View
    private val harmanPillBtn: LinearLayout
    private val harmanPillDot: View
    private val harmanPillTv: TextView
    private val switcherShell: LinearLayout
    private val segBtBtn: TextView
    private val segCarBtn: TextView

    // 播客 / 非歌词封面舞台（含右上角无裁剪节日彩蛋槽位）
    private val podcastHeroWrap: LinearLayout
    private val coverStageBox: FrameLayout
    private val coverFrame: FrameLayout
    private val coverImage: ImageView
    private val coverEmblem: OemVinylAcousticEmblemView
    private val coverEasterEggView: OemCoverEasterEggView
    private val metaCol: LinearLayout
    private val eyebrowTv: TextView
    private val headlineTv: TextView
    private val remainDurationTv: TextView

    // 歌曲 7 行光学渐隐歌词舞台（自动换行、充分铺满纵向留白）
    private val lyricStageWrap: LinearLayout
    private val songCompactCoverFrame: FrameLayout
    private val songCompactCoverImg: ImageView
    private val songCompactEmblem: OemVinylAcousticEmblemView
    private val songHeaderTitleTv: TextView
    private val songHeaderArtistTv: TextView
    private val lyricPrev3Tv: TextView
    private val lyricPrev2Tv: TextView
    private val lyricPrevTv: TextView
    private val lyricFocusLaserBar: View
    private val lyricMainTv: TextView
    private val lyricNextTv: TextView
    private val lyricNext2Tv: TextView
    private val lyricNext3Tv: TextView

    // 底部进度条与全宽雕塑钛灰琴键栏
    private val timeElapsedTv: TextView
    private val laserProgressBar: OemLaserProgressBar
    private val timeTotalTv: TextView
    private val transportRow: LinearLayout
    private val keyFav: FrameLayout
    private val iconFav: OemIconView
    private val keyPrev: FrameLayout
    private val iconPrev: OemIconView
    private val keyPlay: FrameLayout
    private val iconPlay: OemIconView
    private val playActiveLaserBar: View
    private val keyNext: FrameLayout
    private val iconNext: OemIconView
    private val keyOpenApp: LinearLayout
    private val openAppTv: TextView

    // ---- 右侧车况微中枢视图引用 ----
    private val vehicleCard: LinearLayout
    private val driveModeWrap: LinearLayout
    private val driveModeDotView: View
    private val driveModeTv: TextView
    private val weatherGlyphView: OemMinimalWeatherGlyphView
    private val tempValueTv: TextView
    private val weatherSkyTv: TextView
    private val carTwinCanvas: CarTwinMicroCanvas
    private val tireViews: Array<TireReadoutSlot>
    private val bottomMetricRow: LinearLayout
    private val metricMidHairline: View
    private val fuelDotView: View
    private val fuelLabelTv: TextView
    private val fuelValueTv: TextView
    private val fuelUnitTv: TextView
    private val battLabelTv: TextView
    private val battValueTv: TextView
    private val battUnitTv: TextView

    // ---- 右下 2×2 双色物理触感键帽 ----
    private val keycapCarPlay: KeycapHolder
    private val keycapSettings: KeycapHolder
    private val keycapVent: KeycapHolder
    private val keycapCloseWindows: KeycapHolder

    private val vehicleListener: (VehicleInfo) -> Unit = { info ->
        latestVehicle = info
        if (optimisticWindowAction != null && (info.windowsOpen != null || info.sunroofOpen != null)) {
            optimisticWindowAction = null
        }
        post { renderVehicle(info) }
    }

    private val harmanListener: (HarmanAudioController.Snapshot) -> Unit = { snap ->
        latestHarmanSnapshot = snap
        post { renderHarmanPill() }
    }

    init {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        clipToPadding = false
        restoreCachedWeather()
        syncInitialSourceSlot()

        val rootRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

        // =====================================================================
        // 左侧 1216px（权重 1216）：音频与蓝牙播客主舞台
        // =====================================================================
        audioStageCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = oemDpInt(context, 44)
            val padTop = oemDpInt(context, 34)
            val padBot = oemDpInt(context, 34)
            setPadding(padH, padTop, padH, padBot)
            clipToOutline = true
        }

        // 1) 顶栏：左侧活跃音源徽标 + 右侧 [ 蓝牙 | QQ音乐 ] 精密胶囊
        val topHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        sourceGlyphView = SourceGlyphView(context)
        sourceTitleTv = oemText(context, "蓝牙音频", 21f, bold = true)
        sourceActiveDot = View(context)
        val leftBadgeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sourceGlyphView, LinearLayout.LayoutParams(oemDpInt(context, 22), oemDpInt(context, 22)))
            addView(sourceTitleTv, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 10) })
            addView(sourceActiveDot, LinearLayout.LayoutParams(oemDpInt(context, 7), oemDpInt(context, 7)).apply {
                leftMargin = oemDpInt(context, 10)
            })
        }
        topHeader.addView(leftBadgeRow, LinearLayout.LayoutParams(0, -2, 1f))

        harmanPillDot = View(context)
        harmanPillTv = oemText(context, "Harman", 16.5f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        harmanPillBtn = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(oemDpInt(context, 16), 0, oemDpInt(context, 18), 0)
            isClickable = true
            oemAttachTactilePress(this)
            setOnTouchListener { v, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            setOnClickListener { onOpenHarmanDrawer() }
            addView(harmanPillDot, LinearLayout.LayoutParams(oemDpInt(context, 6), oemDpInt(context, 6)))
            addView(harmanPillTv, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 8) })
        }
        topHeader.addView(harmanPillBtn, LinearLayout.LayoutParams(-2, oemDpInt(context, 46)).apply {
            rightMargin = oemDpInt(context, 12)
        })

        switcherShell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = oemDpInt(context, 4)
            setPadding(p, p, p, p)
        }
        segBtBtn = buildSegmentPill("蓝牙") {
            manualSlotSwitchGuardUntilMs = SystemClock.uptimeMillis() + 5_000L
            isBluetoothSlot = true
            onSwitchToBluetooth()
            currentTrack = MusicController.get().track
            currentTimeline = MusicController.get().lyric
            renderAudioStage()
        }
        segCarBtn = buildSegmentPill(carMusicShortLabel) {
            manualSlotSwitchGuardUntilMs = SystemClock.uptimeMillis() + 5_000L
            isBluetoothSlot = false
            onSwitchToCarMusic()
            currentTrack = MusicController.get().track
            currentTimeline = MusicController.get().lyric
            renderAudioStage()
        }
        switcherShell.addView(segBtBtn, LinearLayout.LayoutParams(-2, oemDpInt(context, 46)))
        switcherShell.addView(segCarBtn, LinearLayout.LayoutParams(-2, oemDpInt(context, 46)).apply {
            leftMargin = oemDpInt(context, 4)
        })
        topHeader.addView(switcherShell, LinearLayout.LayoutParams(-2, -2))
        audioStageCard.addView(topHeader, LinearLayout.LayoutParams(-1, -2))

        // 2a) 中央舞台（蓝牙 / 播客 / 无歌词态；放开父级裁剪以承载封面右上角节日微彩蛋）
        val centerHolder = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }

        podcastHeroWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val coverSize = oemDpInt(context, 156)
        val coverRadius = oemDp(context, 28)
        coverEmblem = OemVinylAcousticEmblemView(context)
        coverImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        coverFrame = FrameLayout(context).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, coverRadius)
                }
            }
            clipToOutline = true
            addView(coverEmblem, LayoutParams(-1, -1))
            addView(coverImage, LayoutParams(-1, -1))
        }
        coverEasterEggView = OemCoverEasterEggView(context)
        coverStageBox = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            isClickable = true
            setOnClickListener { coverEasterEggView.playGentleNodIfActive() }
            addView(coverFrame, LayoutParams(coverSize, coverSize))
            addView(
                coverEasterEggView,
                LayoutParams(
                    oemDpInt(context, OemCoverEasterEggView.VIEW_WIDTH_DP),
                    oemDpInt(context, OemCoverEasterEggView.VIEW_HEIGHT_DP),
                    Gravity.TOP or Gravity.END,
                ).apply {
                    topMargin = oemDpInt(context, OemCoverEasterEggView.TOP_OFFSET_DP)
                    rightMargin = oemDpInt(context, OemCoverEasterEggView.RIGHT_OFFSET_DP)
                },
            )
        }
        podcastHeroWrap.addView(coverStageBox, LinearLayout.LayoutParams(coverSize, coverSize))

        metaCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        eyebrowTv = oemText(context, "手机蓝牙无线直通", 21f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        headlineTv = oemText(context, "等待播放音频", 42f, bold = true).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 6), 1f)
        }
        remainDurationTv = oemText(context, "点击播放键继续收听", 21f, bold = false, tabularNums = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        metaCol.addView(eyebrowTv, LinearLayout.LayoutParams(-1, -2))
        metaCol.addView(headlineTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 12) })
        metaCol.addView(remainDurationTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 16) })
        podcastHeroWrap.addView(metaCol, LinearLayout.LayoutParams(0, -2, 1f).apply {
            leftMargin = oemDpInt(context, if (coverEasterEggView.hasActiveEgg) 48 else 36)
        })
        centerHolder.addView(podcastHeroWrap, LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))

        // 2b) 中央舞台（歌曲 7 行光学渐隐歌词态，支持长句自动换行）
        lyricStageWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            clipChildren = true
            clipToPadding = true
        }
        val songHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val miniCoverSz = oemDpInt(context, 60)
        val miniCoverR = oemDp(context, 15)
        songCompactEmblem = OemVinylAcousticEmblemView(context)
        songCompactCoverImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        songCompactCoverFrame = FrameLayout(context).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, miniCoverR)
                }
            }
            clipToOutline = true
            addView(songCompactEmblem, LayoutParams(-1, -1))
            addView(songCompactCoverImg, LayoutParams(-1, -1))
        }
        songHeaderRow.addView(songCompactCoverFrame, LinearLayout.LayoutParams(miniCoverSz, miniCoverSz))

        val songTitleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        songHeaderTitleTv = oemText(context, "", 24f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        songHeaderArtistTv = oemText(context, "", 18f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        songTitleCol.addView(songHeaderTitleTv, LinearLayout.LayoutParams(-1, -2))
        songTitleCol.addView(songHeaderArtistTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 3) })
        songHeaderRow.addView(songTitleCol, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 16) })
        lyricStageWrap.addView(songHeaderRow, LinearLayout.LayoutParams(-1, -2))

        val lyricIndent = oemDpInt(context, 22)
        lyricPrev3Tv = oemText(context, "", 20f, bold = false).apply {
            isSingleLine = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0.20f
        }
        lyricPrev2Tv = oemText(context, "", 22.5f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 3), 1f)
            alpha = 0.34f
        }
        lyricPrevTv = oemText(context, "", 26f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 3), 1f)
            alpha = 0.54f
        }
        val focusLyricRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        lyricFocusLaserBar = View(context)
        lyricMainTv = oemText(context, "", 42f, bold = true).apply {
            isSingleLine = false
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 4), 1f)
        }
        focusLyricRow.addView(
            lyricFocusLaserBar,
            LinearLayout.LayoutParams(oemDpInt(context, 4), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                topMargin = oemDpInt(context, 6)
                bottomMargin = oemDpInt(context, 6)
            },
        )
        focusLyricRow.addView(lyricMainTv, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 18) })
        lyricNextTv = oemText(context, "", 26f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 3), 1f)
            alpha = 0.58f
        }
        lyricNext2Tv = oemText(context, "", 22.5f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 3), 1f)
            alpha = 0.36f
        }
        lyricNext3Tv = oemText(context, "", 20f, bold = false).apply {
            isSingleLine = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0.20f
        }
        lyricStageWrap.addView(lyricPrev3Tv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 20)
            leftMargin = lyricIndent
        })
        lyricStageWrap.addView(lyricPrev2Tv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 12)
            leftMargin = lyricIndent
        })
        lyricStageWrap.addView(lyricPrevTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 14)
            leftMargin = lyricIndent
        })
        lyricStageWrap.addView(focusLyricRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 16) })
        lyricStageWrap.addView(lyricNextTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 16)
            leftMargin = lyricIndent
        })
        lyricStageWrap.addView(lyricNext2Tv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 14)
            leftMargin = lyricIndent
        })
        lyricStageWrap.addView(lyricNext3Tv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 12)
            leftMargin = lyricIndent
        })
        centerHolder.addView(lyricStageWrap, LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))

        audioStageCard.addView(centerHolder, LinearLayout.LayoutParams(-1, 0, 1f))

        // 3) 底部时间轴 + 全宽对齐雕塑石墨钛灰琴键组
        val progressRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timeElapsedTv = oemText(context, "00:00", 18f, bold = false, tabularNums = true)
        laserProgressBar = OemLaserProgressBar(context)
        timeTotalTv = oemText(context, "--:--", 18f, bold = false, tabularNums = true)
        progressRow.addView(timeElapsedTv, LinearLayout.LayoutParams(-2, -2))
        progressRow.addView(laserProgressBar, LinearLayout.LayoutParams(0, oemDpInt(context, 20), 1f).apply {
            leftMargin = oemDpInt(context, 18)
            rightMargin = oemDpInt(context, 18)
        })
        progressRow.addView(timeTotalTv, LinearLayout.LayoutParams(-2, -2))
        audioStageCard.addView(progressRow, LinearLayout.LayoutParams(-1, -2))

        transportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val keyH = oemDpInt(context, 72)
        val keyGap = oemDpInt(context, 16)

        val favPair = buildPianoIconKey(OemIcon.HEART, 24) { MusicController.get().toggleFavorite() }
        keyFav = favPair.first; iconFav = favPair.second

        val prevPair = buildPianoIconKey(OemIcon.PREV, 24) { MusicController.get().previous() }
        keyPrev = prevPair.first; iconPrev = prevPair.second

        iconPlay = OemIconView(context, OemIcon.PLAY)
        playActiveLaserBar = View(context)
        keyPlay = FrameLayout(context).apply {
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { MusicController.get().playPause("首屏主舞台播放键") }
            val playSz = oemDpInt(context, 28)
            addView(iconPlay, LayoutParams(playSz, playSz, Gravity.CENTER))
            addView(
                playActiveLaserBar,
                LayoutParams(oemDpInt(context, 26), oemDpInt(context, 3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = oemDpInt(context, 9)
                },
            )
        }

        val nextPair = buildPianoIconKey(OemIcon.NEXT, 24) { MusicController.get().next() }
        keyNext = nextPair.first; iconNext = nextPair.second

        openAppTv = oemText(context, "打开 QQ音乐 ↗", 19f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        keyOpenApp = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onOpenCarMusicApp() }
            addView(openAppTv, LinearLayout.LayoutParams(-2, -2))
        }

        transportRow.addView(keyFav, LinearLayout.LayoutParams(0, keyH, 0.85f).apply { rightMargin = keyGap })
        transportRow.addView(keyPrev, LinearLayout.LayoutParams(0, keyH, 1f).apply { rightMargin = keyGap })
        transportRow.addView(keyPlay, LinearLayout.LayoutParams(0, keyH, 1.65f).apply { rightMargin = keyGap })
        transportRow.addView(keyNext, LinearLayout.LayoutParams(0, keyH, 1f))
        transportRow.addView(keyOpenApp, LinearLayout.LayoutParams(0, keyH, 1.25f).apply { leftMargin = keyGap })

        audioStageCard.addView(transportRow, LinearLayout.LayoutParams(-1, keyH).apply {
            topMargin = oemDpInt(context, 20)
        })

        // =====================================================================
        // 右侧 592px（权重 592）：上卡车况微中枢 + 下区 2×2 双色物理键帽
        // =====================================================================
        val rightCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }

        vehicleCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(oemDpInt(context, 26), oemDpInt(context, 22), oemDpInt(context, 26), oemDpInt(context, 16))
            clipToOutline = true
        }

        // 1) 右卡顶栏：左上常驻当前驾驶模式 + 右上联网气温与天气（左右严格平衡对称）
        val vehicleTopRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        driveModeDotView = View(context)
        driveModeTv = oemText(context, "舒适模式", 18.5f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        driveModeWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(oemDpInt(context, 14), 0, oemDpInt(context, 16), 0)
            isClickable = true
            isFocusable = true
            oemAttachTactilePress(this)
            setOnTouchListener { v, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            setOnClickListener { onOpenDriveModeDrawer() }
            addView(driveModeDotView, LinearLayout.LayoutParams(oemDpInt(context, 6), oemDpInt(context, 6)))
            addView(driveModeTv, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 8) })
        }
        vehicleTopRow.addView(driveModeWrap, LinearLayout.LayoutParams(-2, oemDpInt(context, 42)))
        vehicleTopRow.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))

        val weatherWrap = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        weatherGlyphView = OemMinimalWeatherGlyphView(context)
        tempValueTv = oemText(context, "--°", 28f, bold = true, tabularNums = true).apply {
            setPadding(oemDpInt(context, 8), 0, 0, 0)
        }
        weatherSkyTv = oemText(context, "", 18f, bold = false).apply {
            setPadding(oemDpInt(context, 6), 0, 0, 0)
        }
        weatherWrap.addView(weatherGlyphView, LinearLayout.LayoutParams(oemDpInt(context, 23), oemDpInt(context, 23)))
        weatherWrap.addView(tempValueTv)
        weatherWrap.addView(weatherSkyTv)
        vehicleTopRow.addView(weatherWrap, LinearLayout.LayoutParams(-2, -2))
        vehicleCard.addView(vehicleTopRow, LinearLayout.LayoutParams(-1, -2))

        // 2) 中央车模与无边框四轮胎压（由自定义画布布局按前后轮轴心坐标 1:1 锚定引线并向中心聚拢）
        carTwinCanvas = CarTwinMicroCanvas(context)
        val slotNames = arrayOf("左前", "右前", "左后", "右后")
        tireViews = Array(4) { idx ->
            val alignRight = (idx % 2 == 0) // 左轮文字靠内侧对准车轮引线，右轮靠左对准引线
            TireReadoutSlot(context, slotNames[idx], isLeftSide = alignRight)
        }
        val carStage = object : FrameLayout(context) {
            private val anchorCarRect = RectF()

            override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
                val w = right - left
                val h = bottom - top
                if (w <= 0 || h <= 0) return
                carTwinCanvas.layout(0, 0, w, h)
                carTwinCanvas.computeCarRect(w.toFloat(), h.toFloat(), anchorCarRect)

                // `lynk03_clean_darkgray.png` 实测轮眉外缘 X=(0.253, 0.744)，前后轮轴心 Y=(0.210, 0.760)
                val leftWheelX = anchorCarRect.left + anchorCarRect.width() * CarTwinMicroCanvas.WHEEL_OUTER_LEFT_X
                val rightWheelX = anchorCarRect.left + anchorCarRect.width() * CarTwinMicroCanvas.WHEEL_OUTER_RIGHT_X
                val frontAxleY = anchorCarRect.top + anchorCarRect.height() * CarTwinMicroCanvas.FRONT_AXLE_Y
                val rearAxleY = anchorCarRect.top + anchorCarRect.height() * CarTwinMicroCanvas.REAR_AXLE_Y
                val wheelGapPx = oemDp(context, 16)

                for (idx in 0 until 4) {
                    val slot = tireViews[idx]
                    val child = slot.root
                    val mw = child.measuredWidth
                    val mh = child.measuredHeight
                    val targetY = if (idx < 2) frontAxleY else rearAxleY
                    val childTop = (targetY - slot.tickCenterOffsetY(mh)).toInt().coerceIn(0, (h - mh).coerceAtLeast(0))
                    val isLeft = (idx % 2 == 0)
                    if (isLeft) {
                        val childRight = (leftWheelX - wheelGapPx).toInt().coerceIn(mw, w)
                        child.layout(childRight - mw, childTop, childRight, childTop + mh)
                    } else {
                        val childLeft = (rightWheelX + wheelGapPx).toInt().coerceIn(0, (w - mw).coerceAtLeast(0))
                        child.layout(childLeft, childTop, childLeft + mw, childTop + mh)
                    }
                }
            }
        }.apply {
            clipChildren = false
            addView(carTwinCanvas, LayoutParams(-1, -1))
            for (idx in 0 until 4) {
                addView(tireViews[idx].root, LayoutParams(-2, -2))
            }
        }
        vehicleCard.addView(carStage, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = oemDpInt(context, 4)
            bottomMargin = oemDpInt(context, 6)
        })

        // 3) 底部无箭头对称暗钛微胶囊槽位（剩余油量 xx.x L | 蓄电池 xx.x V -> 点击弹《监测与快捷》）
        bottomMetricRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onOpenMonitorModal() }
            setPadding(oemDpInt(context, 10), oemDpInt(context, 10), oemDpInt(context, 10), oemDpInt(context, 10))
        }
        val fuelCell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fuelDotView = View(context).apply { visibility = View.GONE }
        fuelLabelTv = oemText(context, "剩余油量", 17f, bold = false)
        fuelValueTv = oemText(context, "--", 26f, bold = true, tabularNums = true).apply {
            setPadding(oemDpInt(context, 8), 0, oemDpInt(context, 3), 0)
        }
        fuelUnitTv = oemText(context, "L", 16f, bold = false)
        fuelCell.addView(fuelDotView, LinearLayout.LayoutParams(oemDpInt(context, 7), oemDpInt(context, 7)).apply {
            rightMargin = oemDpInt(context, 6)
        })
        fuelCell.addView(fuelLabelTv)
        fuelCell.addView(fuelValueTv)
        fuelCell.addView(fuelUnitTv)

        metricMidHairline = View(context)

        val battCell = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        battLabelTv = oemText(context, "蓄电池", 17f, bold = false)
        battValueTv = oemText(context, "--", 26f, bold = true, tabularNums = true).apply {
            setPadding(oemDpInt(context, 8), 0, oemDpInt(context, 3), 0)
        }
        battUnitTv = oemText(context, "V", 16f, bold = false)
        battCell.addView(battLabelTv)
        battCell.addView(battValueTv)
        battCell.addView(battUnitTv)

        bottomMetricRow.addView(fuelCell, LinearLayout.LayoutParams(0, -2, 1f))
        bottomMetricRow.addView(metricMidHairline, LinearLayout.LayoutParams(1, oemDpInt(context, 22)))
        bottomMetricRow.addView(battCell, LinearLayout.LayoutParams(0, -2, 1f))
        vehicleCard.addView(bottomMetricRow, LinearLayout.LayoutParams(-1, -2))

        rightCol.addView(vehicleCard, LinearLayout.LayoutParams(-1, 0, 514f))

        // 4) 右下 2×2 双色物理触感键帽（无外层大盒，4 枚独立雕塑键帽）
        val keycapGrid = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val keycapRow1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val keycapRow2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val kcGap = oemDpInt(context, 16)

        keycapCarPlay = buildKeycap(
            kind = OemDuotoneKind.CARPLAY_IPHONE,
            title = "CarPlay",
            topRightArrow = true,
            hasStatusLed = false,
            onClick = { onOpenCarPlay() },
        )
        keycapSettings = buildKeycap(
            kind = OemDuotoneKind.NEON_SLIDERS,
            title = "Neon 设置",
            topRightArrow = false,
            hasStatusLed = false,
            onClick = { onOpenNeonSettings() },
        )
        keycapVent = buildKeycap(
            kind = OemDuotoneKind.WINDOW_VENT,
            title = "车窗透气",
            topRightArrow = false,
            hasStatusLed = true,
            onClick = { ventFourWindowsHalf() },
        )
        keycapCloseWindows = buildKeycap(
            kind = OemDuotoneKind.WINDOW_CLOSE_ALL,
            title = "一键关窗",
            topRightArrow = false,
            hasStatusLed = true,
            onClick = { closeAllWindowsAndSunroof() },
        )

        keycapRow1.addView(keycapCarPlay.root, LinearLayout.LayoutParams(0, -1, 1f))
        keycapRow1.addView(keycapSettings.root, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = kcGap })
        keycapRow2.addView(keycapVent.root, LinearLayout.LayoutParams(0, -1, 1f))
        keycapRow2.addView(keycapCloseWindows.root, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = kcGap })

        keycapGrid.addView(keycapRow1, LinearLayout.LayoutParams(-1, 0, 1f))
        keycapGrid.addView(keycapRow2, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = kcGap })

        rightCol.addView(keycapGrid, LinearLayout.LayoutParams(-1, 0, 308f).apply {
            topMargin = oemDpInt(context, 20)
        })

        // 左右 24dp 间距拼装双舞台
        rootRow.addView(audioStageCard, LinearLayout.LayoutParams(0, -1, 1216f))
        rootRow.addView(rightCol, LinearLayout.LayoutParams(0, -1, 592f).apply {
            leftMargin = oemDpInt(context, 24)
        })
        addView(rootRow, LayoutParams(-1, -1))

        addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
            syncStageViewportPadding(v, right - left, bottom - top)
        }

        refreshTheme(force = true)
        renderVehicle(latestVehicle)
        renderAudioStage()
    }

    /** 自适应对齐 E03 黄金桌面安全画布（左右 44px、顶 66px、底距 172px 避让实心 Dock 与双页指示点）。 */
    private fun syncStageViewportPadding(v: View, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val real = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm?.defaultDisplay?.getRealMetrics(real)
        val screenW = if (real.widthPixels > 0) real.widthPixels else resources.displayMetrics.widthPixels
        val screenH = if (real.heightPixels > 0) real.heightPixels else resources.displayMetrics.heightPixels
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        val targetW = (screenW - oemDpInt(context, 88)).coerceAtLeast(1)
        val padH = ((w - targetW) / 2).coerceAtLeast(0)
        val wantTop = oemDpInt(context, 66)
        val wantBottom = screenH - oemDpInt(context, 172)
        val padT = (wantTop - loc[1]).coerceAtLeast(0)
        val padB = ((loc[1] + h) - wantBottom).coerceAtLeast(0)
        if (v.paddingLeft != padH || v.paddingTop != padT || v.paddingRight != padH || v.paddingBottom != padB) {
            v.setPadding(padH, padT, padH, padB)
        }
    }

    fun setPageVisible(visible: Boolean) {
        pageVisible = visible
        if (visible && attached) {
            renderAudioStage()
            renderVehicle(OemCardEnhancer.latestVehicleInfoSnapshot())
            if (networkTemp == null) {
                runCatching { weatherDesk?.requestFresh() }
            }
        }
    }

    fun isCurrentBluetoothSlot(): Boolean = isBluetoothSlot

    fun notifyExternalSourceSelected(isBluetooth: Boolean, carShortLabel: String? = null) {
        isBluetoothSlot = isBluetooth
        if (!carShortLabel.isNullOrBlank()) {
            carMusicShortLabel = carShortLabel
            segCarBtn.text = carShortLabel
            openAppTv.text = "打开 $carShortLabel ↗"
        }
        renderAudioStage()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        syncInitialSourceSlot()
        MusicController.get().addListener(this)
        MusicController.get().addActionStateListener(this)
        OemCardEnhancer.addVehicleInfoListener(vehicleListener)
        HarmanAudioController.addListener(harmanListener)
        latestHarmanSnapshot = HarmanAudioController.snapshot()
        startLightweightWeather()
        refreshTheme(force = true)
        currentTrack = MusicController.get().track
        currentTimeline = MusicController.get().lyric
        renderAudioStage()
        renderVehicle(OemCardEnhancer.latestVehicleInfoSnapshot())
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        attached = false
        stopLightweightWeather()
        MusicController.get().removeListener(this)
        MusicController.get().removeActionStateListener(this)
        OemCardEnhancer.removeVehicleInfoListener(vehicleListener)
        HarmanAudioController.removeListener(harmanListener)
    }

    override fun refreshTheme(force: Boolean) {
        val nowVer = OemThemeConfig.version
        if (!force && nowVer == themeVersion) return
        themeVersion = nowVer
        val p = OemGlassPalette.NIGHT

        audioStageCard.background = oemObsidianPanelBg(context, p, radiusDp = 28)
        vehicleCard.background = oemObsidianPanelBg(
            context,
            p,
            radiusDp = 28,
            topColor = p.vehicleBg,
            bottomColor = 0xF70D1017.toInt(),
        )

        sourceGlyphView.setColor(p.accent)
        sourceTitleTv.setTextColor(p.textMain)
        sourceActiveDot.background = oemPillBg(p.accent, oemDp(context, 99))
        switcherShell.background = oemCardBg(context, 0xFF0E121A.toInt(), 0x14FFFFFF, oemDp(context, 999))

        coverFrame.background = oemCardBg(context, 0xFF121722.toInt(), 0x14FFFFFF, oemDp(context, 28))
        songCompactCoverFrame.background = oemCardBg(context, 0xFF121722.toInt(), 0x14FFFFFF, oemDp(context, 15))
        eyebrowTv.setTextColor(p.textSub)
        headlineTv.setTextColor(p.textMain)
        remainDurationTv.setTextColor(p.textSub)

        songHeaderTitleTv.setTextColor(p.textMain)
        songHeaderArtistTv.setTextColor(p.textSub)
        lyricPrev3Tv.setTextColor(p.textSub)
        lyricPrev2Tv.setTextColor(p.textSub)
        lyricPrevTv.setTextColor(p.textSub)
        lyricFocusLaserBar.background = oemPillBg(p.accent, oemDp(context, 99))
        lyricMainTv.setTextColor(Color.WHITE)
        lyricNextTv.setTextColor(p.textSub)
        lyricNext2Tv.setTextColor(p.textSub)
        lyricNext3Tv.setTextColor(p.textSub)

        timeElapsedTv.setTextColor(p.textMuted)
        timeTotalTv.setTextColor(p.textMuted)
        laserProgressBar.setColors(0x1CFFFFFF, p.accent)

        // 全宽雕塑石墨钛灰琴键组
        keyFav.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 20)
        keyPrev.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 20)
        keyPlay.background = oemTitaniumKeyBg(context, p, primary = true, radiusDp = 20)
        keyNext.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 20)
        keyOpenApp.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 20)
        iconPrev.setColor(0xFFCBD5E1.toInt())
        iconPlay.setColor(p.textMain)
        iconNext.setColor(0xFFCBD5E1.toInt())
        openAppTv.setTextColor(p.textSub)
        playActiveLaserBar.background = oemPillBg(p.accent, oemDp(context, 99))

        // 车况微中枢配色
        driveModeWrap.background = oemCardBg(context, 0xFF121722.toInt(), 0x1AFFFFFF, oemDp(context, 999))
        driveModeTv.setTextColor(p.textMain)
        tempValueTv.setTextColor(p.textMain)
        weatherSkyTv.setTextColor(p.textSub)
        bottomMetricRow.background = oemCardBg(context, 0xFF121722.toInt(), 0x16FFFFFF, oemDp(context, 16))
        metricMidHairline.setBackgroundColor(p.divider)
        fuelLabelTv.setTextColor(p.textMuted)
        fuelUnitTv.setTextColor(p.textMuted)
        battLabelTv.setTextColor(p.textMuted)
        battUnitTv.setTextColor(p.textMuted)

        // 2×2 双色物理触感键帽（冷白外骨架 #E6ECF5 + 主题点缀色核心笔画，无冗余副标题）
        val coldWhite = 0xFFE6ECF5.toInt()
        for (kc in arrayOf(keycapCarPlay, keycapSettings, keycapVent, keycapCloseWindows)) {
            kc.root.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 22)
            kc.icon.setColors(coldWhite, p.accent)
            kc.titleTv.setTextColor(p.textMain)
            kc.arrowTv?.setTextColor(p.accent)
        }

        renderHarmanPill()
        renderSegmentPills()
        renderAudioStage()
        renderVehicle(latestVehicle)
        renderKeycapStates()
    }

    private fun renderHarmanPill() {
        val p = OemGlassPalette.NIGHT
        val snap = latestHarmanSnapshot
        val pillR = oemDp(context, 999)
        val label = when (snap.activeScene) {
            HarmanAudioController.AcousticScene.PODCAST_VOCAL -> "人声清晰"
            HarmanAudioController.AcousticScene.HARMAN_MUSIC -> "Harman"
            HarmanAudioController.AcousticScene.MANUAL -> "哈曼·${snap.eqPreset.shortBadge}"
        }
        harmanPillTv.text = label
        if (snap.autoLinkEnabled) {
            harmanPillBtn.background = oemCardBg(context, 0xFF121722.toInt(), p.accentBorder, pillR)
            harmanPillDot.background = oemPillBg(p.accent, pillR)
            harmanPillTv.setTextColor(p.textMain)
        } else {
            harmanPillBtn.background = oemCardBg(context, 0xFF0E121A.toInt(), 0x18FFFFFF, pillR)
            harmanPillDot.background = oemPillBg(0x55FFFFFF, pillR)
            harmanPillTv.setTextColor(p.textSub)
        }
    }

    // -------------------------------------------------------------------------
    // 音频 / 播客 / 歌词渲染
    // -------------------------------------------------------------------------

    private fun syncInitialSourceSlot() {
        val activeSrc = prefs.musicSource
        val trackPkg = MusicController.get().track?.pkg.orEmpty()
        isBluetoothSlot = when {
            trackPkg == "com.android.bluetooth" && MusicController.get().track?.playing == true -> true
            trackPkg.isNotEmpty() && trackPkg != "com.android.bluetooth" && MusicController.get().track?.playing == true -> false
            activeSrc == MediaSources.BLUETOOTH_ID -> true
            else -> false
        }
        carMusicShortLabel = resolveCarMusicLabel()
    }

    private fun resolveCarMusicLabel(): String = when (prefs.defaultMusicSource) {
        "netease" -> "网易云"
        "kuwo" -> "酷我"
        "soda" -> "汽水"
        else -> "QQ音乐"
    }

    private fun renderSegmentPills() {
        val p = OemGlassPalette.NIGHT
        segCarBtn.text = carMusicShortLabel
        openAppTv.text = "打开 $carMusicShortLabel ↗"
        val pillR = oemDp(context, 999)
        if (isBluetoothSlot) {
            segBtBtn.background = oemCardBg(context, p.selectedNeutralBg, 0x26FFFFFF, pillR)
            segBtBtn.setTextColor(Color.WHITE)
            segBtBtn.typeface = Typeface.DEFAULT_BOLD
            segCarBtn.background = null
            segCarBtn.setTextColor(p.textMuted)
            segCarBtn.typeface = Typeface.DEFAULT
        } else {
            segCarBtn.background = oemCardBg(context, p.selectedNeutralBg, 0x26FFFFFF, pillR)
            segCarBtn.setTextColor(Color.WHITE)
            segCarBtn.typeface = Typeface.DEFAULT_BOLD
            segBtBtn.background = null
            segBtBtn.setTextColor(p.textMuted)
            segBtBtn.typeface = Typeface.DEFAULT
        }
    }

    private fun renderAudioStage() {
        val p = OemGlassPalette.NIGHT
        renderSegmentPills()

        val rawTrack = currentTrack
        // 切至车机音乐槽位时绝不渲染残留的蓝牙曲目，反之亦然，确保切换瞬间内容干净到位
        val track = rawTrack?.takeUnless { t ->
            val fromBt = t.pkg == "com.android.bluetooth"
            val manualLocked = SystemClock.uptimeMillis() < manualSlotSwitchGuardUntilMs ||
                MusicController.get().isManualSourceLockActive()
            if (manualLocked) {
                fromBt != isBluetoothSlot
            } else {
                !t.playing && (fromBt != isBluetoothSlot)
            }
        }
        val playing = track?.playing == true
        // 仅在非手动切源保护期内，若另一路真实音源主动起播，自动对齐顶部胶囊状态
        if (playing && track != null &&
            SystemClock.uptimeMillis() >= manualSlotSwitchGuardUntilMs &&
            !MusicController.get().isManualSourceLockActive()
        ) {
            val fromBt = track.pkg == "com.android.bluetooth"
            if (fromBt != isBluetoothSlot) {
                isBluetoothSlot = fromBt
                renderSegmentPills()
            }
        }

        sourceGlyphView.setBluetoothMode(isBluetoothSlot)
        sourceTitleTv.text = if (isBluetoothSlot) "蓝牙音频" else carMusicShortLabel
        sourceActiveDot.alpha = if (playing) 1f else 0.35f
        if (attached) {
            HarmanAudioController.onMediaContextChanged(context, isBluetoothSlot, track)
        }
        renderHarmanPill()

        // 蓝牙模式下：隐藏无用的「收藏 ♡」与「打开播放器」，展示严丝合缝的全宽 3 键（1 : 1.65 : 1）
        keyFav.visibility = if (isBluetoothSlot) View.GONE else View.VISIBLE
        keyOpenApp.visibility = if (isBluetoothSlot) View.GONE else View.VISIBLE
        iconFav.setIcon(if (currentFav.isFavorited) OemIcon.HEART_FILLED else OemIcon.HEART)
        iconFav.setColor(if (currentFav.isFavorited) p.danger else 0xFFCBD5E1.toInt())

        iconPlay.setIcon(if (playing) OemIcon.PAUSE else OemIcon.PLAY)
        playActiveLaserBar.visibility = if (playing) View.VISIBLE else View.INVISIBLE

        val timeline = currentTimeline
        val hasValidTrack = track != null && track.title.isNotBlank() && !MediaText.isPlaceholderTrackTitle(track.title)
        val isSpoken = PodcastDetector.isPodcastOrSpoken(track)
        val showLyricsStage = hasValidTrack && !isSpoken && timeline != null && !timeline.isEmpty

        // 蓝牙播客模式下（如小宇宙）将上一首/下一首图标切换为快退/快进双箭头（⏪/⏩），音乐模式保持标准切歌图标
        val usePodcastSeekIcons = isBluetoothSlot && isSpoken
        iconPrev.setIcon(if (usePodcastSeekIcons) OemIcon.FAST_REWIND else OemIcon.PREV)
        iconNext.setIcon(if (usePodcastSeekIcons) OemIcon.FAST_FORWARD else OemIcon.NEXT)

        // 同步封面右上角节日微彩蛋（仅在彩蛋日期窗口内显示，窗口期外自动无痕隐退并回缩文字间距）
        coverEasterEggView.syncHolidayState()
        val wantMetaMargin = oemDpInt(context, if (coverEasterEggView.hasActiveEgg) 48 else 36)
        val metaLp = metaCol.layoutParams as? LinearLayout.LayoutParams
        if (metaLp != null && metaLp.leftMargin != wantMetaMargin) {
            metaLp.leftMargin = wantMetaMargin
            metaCol.layoutParams = metaLp
        }

        coverEmblem.setState(p.accent, playing)
        songCompactEmblem.setState(p.accent, playing)

        val bmp = track?.artwork?.takeIf { !it.isRecycled }
        if (bmp !== lastRenderedArtwork) {
            lastRenderedArtwork = bmp
            if (bmp != null) {
                coverImage.setImageBitmap(bmp)
                songCompactCoverImg.setImageBitmap(bmp)
            } else {
                coverImage.setImageBitmap(null)
                songCompactCoverImg.setImageBitmap(null)
            }
        }
        if (bmp != null) {
            coverImage.visibility = View.VISIBLE
            coverEmblem.visibility = View.GONE
            songCompactCoverImg.visibility = View.VISIBLE
            songCompactEmblem.visibility = View.GONE
        } else {
            coverImage.visibility = View.GONE
            coverEmblem.visibility = View.VISIBLE
            songCompactCoverImg.visibility = View.GONE
            songCompactEmblem.visibility = View.VISIBLE
        }

        if (showLyricsStage && track != null && timeline != null) {
            podcastHeroWrap.visibility = View.GONE
            lyricStageWrap.visibility = View.VISIBLE
            setTextIfChanged(songHeaderTitleTv, track.title)
            setTextIfChanged(songHeaderArtistTv, NeonDualStageModel.formatTrackEyebrow(track, isBluetoothSlot, carMusicShortLabel))
            val idx = currentLyricIndex.takeIf { it in timeline.lines.indices } ?: 0
            setTextIfChanged(lyricPrev3Tv, timeline.lines.getOrNull(idx - 3)?.text.orEmpty())
            setTextIfChanged(lyricPrev2Tv, timeline.lines.getOrNull(idx - 2)?.text.orEmpty())
            setTextIfChanged(lyricPrevTv, timeline.lines.getOrNull(idx - 1)?.text.orEmpty())
            setTextIfChanged(lyricMainTv, timeline.lines.getOrNull(idx)?.text.orEmpty())
            setTextIfChanged(lyricNextTv, timeline.lines.getOrNull(idx + 1)?.text.orEmpty())
            setTextIfChanged(lyricNext2Tv, timeline.lines.getOrNull(idx + 2)?.text.orEmpty())
            setTextIfChanged(lyricNext3Tv, timeline.lines.getOrNull(idx + 3)?.text.orEmpty())
        } else {
            lyricStageWrap.visibility = View.GONE
            podcastHeroWrap.visibility = View.VISIBLE
            setTextIfChanged(eyebrowTv, NeonDualStageModel.formatTrackEyebrow(track, isBluetoothSlot, carMusicShortLabel))
            if (hasValidTrack && track != null) {
                // 保持移动端传过来的原始完整标题，绝不拆冒号或提取 EP.
                setTextIfChanged(headlineTv, track.title.trim())
                // 仅播客 / 有声书长音频展示「剩余 xx 分钟」；音乐曲目（尚无歌词或纯音乐）彻底隐藏剩余分钟数
                if (isSpoken) {
                    remainDurationTv.visibility = View.VISIBLE
                    setTextIfChanged(
                        remainDurationTv,
                        NeonDualStageModel.formatRemainingDuration(track.positionMs, track.durationMs, playing),
                    )
                } else {
                    remainDurationTv.visibility = View.GONE
                }
            } else {
                setTextIfChanged(headlineTv, if (isBluetoothSlot) "等待手机蓝牙播放" else "点击播放键开启 $carMusicShortLabel")
                remainDurationTv.visibility = View.VISIBLE
                setTextIfChanged(
                    remainDurationTv,
                    if (isBluetoothSlot) "连接手机播客或音乐后自动同步曲目" else "支持方向盘按键与实时桌面歌词",
                )
            }
        }

        val dur = (track?.durationMs ?: 0L).coerceAtLeast(0L)
        val pos = (track?.positionMs ?: 0L).coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
        laserProgressBar.progress = if (dur > 0L) ((pos * 1000L) / dur).toInt().coerceIn(0, 1000) else 0
        setTextIfChanged(timeElapsedTv, PodcastDetector.formatClock(pos))
        setTextIfChanged(timeTotalTv, if (dur > 0L) PodcastDetector.formatClock(dur) else "--:--")
    }

    private fun setTextIfChanged(tv: TextView, value: String) {
        if (tv.text?.toString() != value) {
            tv.text = value
        }
    }

    override fun onMediaChanged(track: TrackInfo?) {
        post {
            currentTrack = track
            currentTimeline = MusicController.get().lyric
            renderAudioStage()
        }
    }

    override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) {
        post {
            if (currentTimeline === timeline && currentLyricIndex == index) return@post
            currentTimeline = timeline
            currentLyricIndex = index
            renderAudioStage()
        }
    }

    override fun onActionStateChanged(
        favorite: MediaActions.FavoriteState,
        playMode: MediaActions.PlayModeState,
    ) {
        post {
            currentFav = favorite
            renderAudioStage()
        }
    }

    // -------------------------------------------------------------------------
    // 车况微中枢 + 联网天气 + 2×2 双色物理键帽渲染
    // -------------------------------------------------------------------------

    private fun restoreCachedWeather() {
        val sp = context.applicationContext.getSharedPreferences("cardesk", Context.MODE_PRIVATE)
        networkSky = sp.getString(WEATHER_KEY_SKY, "")?.substringBefore("•")?.trim().orEmpty()
        if (sp.contains(WEATHER_KEY_TEMP)) {
            networkTemp = sp.getInt(WEATHER_KEY_TEMP, 0)
        }
    }

    private fun scheduleNextWeatherRefresh() {
        removeCallbacks(weatherRefreshRunnable)
        if (!attached) return
        // 地库刚启动尚未拿到 GPS 坐标时每 15s 自动重试，驶出地库锁定卫星后数秒内即出温度；拿到温度后转入 20 分钟常规刷新
        val delayMs = if (networkTemp == null) 15_000L else 20L * 60_000L
        postDelayed(weatherRefreshRunnable, delayMs)
    }

    private fun startLightweightWeather() {
        if (weatherDesk != null) return
        val desk = WeatherDesk(
            context = context.applicationContext,
            lightweightSkyOnly = true,
            listener = object : WeatherDesk.Listener {
                override fun onWeather(city: String, district: String, sky: String, temp: Int?) {
                    val cleanSky = sky.substringBefore("•").trim()
                    if (cleanSky.isNotEmpty()) networkSky = cleanSky
                    val hadTemp = networkTemp != null
                    if (temp != null) networkTemp = temp
                    post {
                        renderWeatherHeader(latestVehicle)
                        if (!hadTemp && networkTemp != null) {
                            scheduleNextWeatherRefresh()
                        }
                    }
                }
            },
        )
        weatherDesk = desk
        // 延后 1.8s 静默拉取天气，绝不抢占桌面冷启动首帧
        removeCallbacks(weatherStartRunnable)
        postDelayed(weatherStartRunnable, 1800L)
    }

    private fun stopLightweightWeather() {
        removeCallbacks(weatherStartRunnable)
        removeCallbacks(weatherRefreshRunnable)
        runCatching { weatherDesk?.stop() }
        weatherDesk = null
    }

    private fun renderWeatherHeader(info: VehicleInfo) {
        val p = OemGlassPalette.NIGHT
        val displayTemp = NeonDualStageModel.resolveDisplayTemperature(networkTemp, info.ambientTemp)
        tempValueTv.text = if (displayTemp != null) "${displayTemp}°" else "--°"
        val sky = networkSky.ifBlank { "多云" }
        weatherSkyTv.text = networkSky
        weatherSkyTv.visibility = if (networkSky.isNotBlank()) View.VISIBLE else View.GONE
        weatherGlyphView.setState(sky, 0xFFCBD5E1.toInt(), p.accent)
    }

    private fun renderVehicle(info: VehicleInfo) {
        val p = OemGlassPalette.NIGHT
        val spd = info.speedKmh.coerceAtLeast(0)

        // 1) 左上驾驶模式胶囊（可点击打开驾驶模式与个性化调校抽屉；与右上气温天气平衡对称）+ 右上气温与天气
        val modeHeader = NeonDualStageModel.formatDriveModeHeader(info.driveModeRaw, info.driveModeLabel)
        if (modeHeader != null) {
            driveModeTv.text = modeHeader
            driveModeTv.setTextColor(p.textMain)
            val isSport = NeonDualStageModel.isSportDriveMode(info.driveModeRaw, info.driveModeLabel)
            driveModeDotView.background = oemPillBg(if (isSport) p.warm else p.accent, oemDp(context, 99))
        } else {
            driveModeTv.text = "驾驶模式"
            driveModeTv.setTextColor(p.textSub)
            driveModeDotView.background = oemPillBg(p.accent, oemDp(context, 99))
        }
        driveModeWrap.visibility = View.VISIBLE
        renderWeatherHeader(info)

        // 3) 四轮胎压无红框微提示 + 轮位局部微光
        val slotNames = arrayOf("左前", "右前", "左后", "右后")
        val tireAlerts = Array(4) { NeonDualStageModel.TireAlertLevel.NORMAL }
        for (i in 0 until 4) {
            val kpa = info.tires.getOrElse(i) { Float.NaN }
            val level = NeonDualStageModel.evaluateTireAlert(kpa)
            tireAlerts[i] = level
            tireViews[i].bind(slotNames[i], kpa, level, p)
        }

        // 4) 车模空间门窗告警（车窗微开黄色提醒仅在熄火态展示，行驶过程中完全隐藏）
        val showOpenWindows = NeonDualStageModel.shouldDisplayOpenWindowsOnCar(
            ignitionState = info.ignitionState,
            speedKmh = spd,
            gear = info.gear,
        )
        val doorsOpen = BooleanArray(4) { idx -> info.doorsClosed?.getOrNull(idx) == false }
        val windowsForCar = BooleanArray(4) { idx ->
            showOpenWindows && (info.windowsOpen?.getOrNull(idx) == true)
        }
        val pose = CarPose(
            doors = doorsOpen,
            windows = windowsForCar,
            trunk = info.trunkClosed == false,
            hood = info.hoodClosed == false,
            sunroof = showOpenWindows && (info.sunroofOpen == true),
        )
        val caption = NeonDualStageModel.buildCarModelAlertCaption(
            doorsClosed = info.doorsClosed,
            hoodClosed = info.hoodClosed,
            trunkClosed = info.trunkClosed,
            windowsOpen = info.windowsOpen,
            showOpenWindows = showOpenWindows,
            sunroofOpen = info.sunroofOpen,
        )
        carTwinCanvas.updateState(pose, tireAlerts, caption, p)

        // 5) 底部剩余油量微提示 + 蓄电池电压
        val (fuelNum, fuelUnit) = NeonDualStageModel.formatFuelValue(info.fuelLiters, info.fuelPercent)
        val fuelLevel = NeonDualStageModel.evaluateFuelAlert(info.fuelLiters, info.fuelPercent)
        fuelValueTv.text = fuelNum
        fuelUnitTv.text = fuelUnit
        when (fuelLevel) {
            NeonDualStageModel.FuelAlertLevel.CRITICAL -> {
                fuelDotView.visibility = View.VISIBLE
                fuelDotView.background = oemPillBg(p.danger, oemDp(context, 99))
                fuelValueTv.setTextColor(p.danger)
            }
            NeonDualStageModel.FuelAlertLevel.LOW -> {
                fuelDotView.visibility = View.VISIBLE
                fuelDotView.background = oemPillBg(p.warm, oemDp(context, 99))
                fuelValueTv.setTextColor(p.warm)
            }
            NeonDualStageModel.FuelAlertLevel.NORMAL -> {
                fuelDotView.visibility = View.GONE
                fuelValueTv.setTextColor(p.textMain)
            }
        }

        val battV = info.batteryVoltage?.takeIf { !it.isNaN() && it > 0f }
        val battLow = info.batteryEnergyLevel == BatteryVoltageProbe.ENERGY_LEVEL_LOW ||
            (battV != null && battV < 11.8f)
        battValueTv.text = if (battV != null) String.format(Locale.US, "%.1f", battV) else "--"
        battValueTv.setTextColor(if (battLow) p.danger else p.textMain)

        renderKeycapStates()
    }

    private fun isAnySideWindowOpen(): Boolean {
        optimisticWindowAction?.let { return it }
        val wins = latestVehicle.windowsOpen
        if (wins != null) return wins.any { it }
        if (latestVehicle.windowsAllClosed != null) return latestVehicle.windowsAllClosed == false
        return false
    }

    private fun isAnyWindowOrSunroofOpen(): Boolean {
        if (optimisticWindowAction == false) return false
        return isAnySideWindowOpen() || latestVehicle.sunroofOpen == true
    }

    /** 车窗透气：仅将 4 扇侧窗降一半（`50%`），绝不触动天窗，也不反向关窗。 */
    private fun ventFourWindowsHalf() {
        optimisticWindowAction = true
        renderKeycapStates()
        OemWindowController.ventFourSideWindowsHalfAsync(context) { ok ->
            if (!ok) optimisticWindowAction = null
            renderKeycapStates()
            Toast.makeText(
                context,
                if (ok) "已发送四窗降半通风指令" else "车窗控制通道暂未响应",
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    /** 一键关窗：将 4 扇侧窗与天窗（含滑开与翘起态）全部关闭，并在 +2.5s 复核熄火 CEM 安全锁状态。 */
    private fun closeAllWindowsAndSunroof() {
        optimisticWindowAction = false
        renderKeycapStates()
        OemWindowController.closeAllWindowsAndSunroofAsync(context) { ok ->
            if (!ok) optimisticWindowAction = null
            renderKeycapStates()
            Toast.makeText(
                context,
                if (ok) "已发送四窗与天窗全关指令" else "车窗控制通道暂未响应",
                Toast.LENGTH_SHORT,
            ).show()
            if (ok) {
                postDelayed({
                    if (attached) runCatching { VehicleSignalSampler.requestImmediateRefresh() }
                }, 1600L)
                postDelayed({
                    if (!attached) return@postDelayed
                    val snap = OemCardEnhancer.latestVehicleInfoSnapshot()
                    val stillOpen = snap.windowsOpen?.any { it } == true ||
                        snap.windowsAllClosed == false ||
                        snap.sunroofOpen == true
                    if (stillOpen) {
                        optimisticWindowAction = null
                        latestVehicle = snap
                        renderVehicle(snap)
                        if (OemWindowController.isIgnitionOffPowerLocked(snap.ignitionState)) {
                            Toast.makeText(
                                context,
                                "熄火断电后原车安全策略限制车机升窗，请拉主驾车窗开关或长按钥匙锁车关窗",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }, 2500L)
            }
        }
    }

    private fun renderKeycapStates() {
        val p = OemGlassPalette.NIGHT
        val sideOpen = isAnySideWindowOpen()
        keycapVent.ledView?.visibility = if (sideOpen) View.VISIBLE else View.INVISIBLE
        keycapVent.ledView?.background = oemPillBg(p.accent, oemDp(context, 99))

        val anyOpen = isAnyWindowOrSunroofOpen()
        keycapCloseWindows.ledView?.visibility = if (anyOpen) View.VISIBLE else View.INVISIBLE
        keycapCloseWindows.ledView?.background = oemPillBg(p.warm, oemDp(context, 99))
    }

    // -------------------------------------------------------------------------
    // 子组件构建辅助
    // -------------------------------------------------------------------------

    private fun buildSegmentPill(label: String, onClick: () -> Unit): TextView =
        oemText(context, label, 18f, bold = false).apply {
            gravity = Gravity.CENTER
            setPadding(oemDpInt(context, 24), 0, oemDpInt(context, 24), 0)
            isClickable = true
            oemAttachTactilePress(this)
            setOnTouchListener { v, ev ->
                if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                false
            }
            setOnClickListener { onClick() }
        }

    private fun buildPianoIconKey(icon: OemIcon, iconDp: Int, onClick: () -> Unit): Pair<FrameLayout, OemIconView> {
        val iv = OemIconView(context, icon)
        val sz = oemDpInt(context, iconDp)
        val box = FrameLayout(context).apply {
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
            addView(iv, LayoutParams(sz, sz, Gravity.CENTER))
        }
        return box to iv
    }

    private class KeycapHolder(
        val root: LinearLayout,
        val icon: OemDuotoneShortcutIconView,
        val titleTv: TextView,
        val arrowTv: TextView?,
        val ledView: View?,
    )

    private fun buildKeycap(
        kind: OemDuotoneKind,
        title: String,
        topRightArrow: Boolean,
        hasStatusLed: Boolean,
        onClick: () -> Unit,
    ): KeycapHolder {
        val iconView = OemDuotoneShortcutIconView(context, kind)
        val arrow = if (topRightArrow) oemText(context, "↗", 19f, bold = true) else null
        val led = if (hasStatusLed) View(context) else null

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(iconView, LinearLayout.LayoutParams(oemDpInt(context, 28), oemDpInt(context, 28)))
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            if (arrow != null) {
                addView(arrow, LinearLayout.LayoutParams(-2, -2))
            }
            if (led != null) {
                val d = oemDpInt(context, 8)
                addView(led, LinearLayout.LayoutParams(d, d))
            }
        }

        val titleTv = oemText(context, title, 24f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(oemDpInt(context, 24), oemDpInt(context, 18), oemDpInt(context, 22), oemDpInt(context, 20))
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
            addView(topRow, LinearLayout.LayoutParams(-1, -2))
            addView(View(context), LinearLayout.LayoutParams(-1, 0, 1f))
            addView(titleTv, LinearLayout.LayoutParams(-1, -2))
        }
        return KeycapHolder(card, iconView, titleTv, arrow, led)
    }

    /** 左上角精致蓝牙/音符状态图标（1.8dp 矢量，零 Emoji）。 */
    private class SourceGlyphView(ctx: Context) : View(ctx) {
        private var bluetoothMode: Boolean = true
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xFF2EE66B.toInt()
        }
        private val path = android.graphics.Path()

        fun setColor(c: Int) {
            if (paint.color != c) {
                paint.color = c
                invalidate()
            }
        }

        fun setBluetoothMode(bt: Boolean) {
            if (bluetoothMode != bt) {
                bluetoothMode = bt
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = minOf(width, height).toFloat()
            if (s <= 0f) return
            val u = s / 24f
            paint.strokeWidth = (1.85f * u).coerceAtLeast(1.5f)
            if (bluetoothMode) {
                path.reset()
                path.moveTo(7f * u, 7.2f * u)
                path.lineTo(17f * u, 16.8f * u)
                path.lineTo(12f * u, 21f * u)
                path.lineTo(12f * u, 3f * u)
                path.lineTo(17f * u, 7.2f * u)
                path.lineTo(7f * u, 16.8f * u)
                canvas.drawPath(path, paint)
            } else {
                path.reset()
                path.moveTo(9f * u, 17.5f * u)
                path.lineTo(9f * u, 6.2f * u)
                path.lineTo(19f * u, 4.5f * u)
                path.lineTo(19f * u, 15.8f * u)
                canvas.drawPath(path, paint)
                canvas.drawCircle(6.8f * u, 17.5f * u, 2.2f * u, paint)
                canvas.drawCircle(16.8f * u, 15.8f * u, 2.2f * u, paint)
            }
        }
    }

    /** 无边框四轮胎压读数槽位（异常时仅文字/引线变色，零红框）。 */
    private class TireReadoutSlot(
        private val ctx: Context,
        defaultLabel: String,
        private val isLeftSide: Boolean,
    ) {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        private val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (isLeftSide) Gravity.END else Gravity.START
        }
        private val posTv = oemText(ctx, defaultLabel, 14.5f, bold = false)
        private val valueRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        private val numTv = oemText(ctx, "240", 27f, bold = true, tabularNums = true)
        private val unitTv = oemText(ctx, "kPa", 13.5f, bold = false).apply {
            setPadding(oemDpInt(ctx, 4), 0, 0, oemDpInt(ctx, 3))
        }
        private val pointerTick = View(ctx)
        private val tickTopMarginPx = oemDpInt(ctx, 8)

        init {
            valueRow.addView(numTv)
            valueRow.addView(unitTv)
            textCol.addView(posTv)
            textCol.addView(valueRow)

            val tickW = oemDpInt(ctx, 16)
            val tickH = oemDpInt(ctx, 2)
            if (isLeftSide) {
                root.addView(textCol)
                root.addView(pointerTick, LinearLayout.LayoutParams(tickW, tickH).apply {
                    leftMargin = oemDpInt(ctx, 10)
                    topMargin = tickTopMarginPx
                })
            } else {
                root.addView(pointerTick, LinearLayout.LayoutParams(tickW, tickH).apply {
                    rightMargin = oemDpInt(ctx, 10)
                    topMargin = tickTopMarginPx
                })
                root.addView(textCol)
            }
        }

        /** 返回水平引线中心点在当前槽位高度内的精确 Y 偏移，确保引线 1:1 指向车轮轴心。 */
        fun tickCenterOffsetY(measuredSlotHeight: Int): Float =
            (measuredSlotHeight + tickTopMarginPx) * 0.5f

        fun bind(
            slotLabel: String,
            kpa: Float,
            level: NeonDualStageModel.TireAlertLevel,
            p: OemGlassPalette,
        ) {
            posTv.text = NeonDualStageModel.tireMicroLabel(slotLabel, level)
            numTv.text = if (!kpa.isNaN() && kpa > 0f) Math.round(kpa).toString() else "--"
            unitTv.setTextColor(p.textMuted)
            when (level) {
                NeonDualStageModel.TireAlertLevel.CRITICAL_LOW -> {
                    posTv.setTextColor(p.danger)
                    posTv.typeface = Typeface.DEFAULT_BOLD
                    numTv.setTextColor(p.danger)
                    pointerTick.setBackgroundColor(p.danger)
                }
                NeonDualStageModel.TireAlertLevel.WARN_LOW,
                NeonDualStageModel.TireAlertLevel.WARN_HIGH,
                -> {
                    posTv.setTextColor(p.warm)
                    posTv.typeface = Typeface.DEFAULT_BOLD
                    numTv.setTextColor(p.warm)
                    pointerTick.setBackgroundColor(p.warm)
                }
                NeonDualStageModel.TireAlertLevel.NORMAL,
                NeonDualStageModel.TireAlertLevel.UNKNOWN,
                -> {
                    posTv.setTextColor(p.textMuted)
                    posTv.typeface = Typeface.DEFAULT
                    numTv.setTextColor(p.textMain)
                    pointerTick.setBackgroundColor(0x36FFFFFF)
                }
            }
        }
    }

    /** 俯视领克 03 数字孪生微画布：开门珊瑚红空间翼 + 熄火未关窗琥珀黄光条 + 异常轮位柔和径向微光 + 车尾紧凑空间文案。 */
    private class CarTwinMicroCanvas(ctx: Context) : View(ctx) {
        companion object {
            // 实测 `lynk03_clean_darkgray.png` (360×480) 四轮外胎壁与前后轴心归一化坐标
            const val CAR_MAX_HEIGHT_DP = 268
            const val WHEEL_OUTER_LEFT_X = 0.253f
            const val WHEEL_OUTER_RIGHT_X = 0.744f
            const val FRONT_AXLE_Y = 0.210f
            const val REAR_AXLE_Y = 0.760f
        }

        private val scene = Car3dPainter.Scene(this)
        private val carRect = RectF()
        private var tireAlerts: Array<NeonDualStageModel.TireAlertLevel> =
            Array(4) { NeonDualStageModel.TireAlertLevel.NORMAL }
        private var caption: NeonDualStageModel.CarModelCaption? = null
        private var warnColor: Int = 0xFFF59E0B.toInt()
        private var dangerColor: Int = 0xFFF43F5E.toInt()

        private val wheelGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val captionBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val captionStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f
        }
        private val captionTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val pillRect = RectF()

        init {
            // 放大车模至 268dp 后直接按 inSampleSize=1 (360×480 原图精度) 后台预热解码，冷启动首帧零主线程 I/O
            Car3dAssets.prewarmAsync(
                context = ctx.applicationContext,
                reqMaxHeightPx = (oemDp(ctx, CAR_MAX_HEIGHT_DP) + 0.5f).toInt(),
            ) {
                postInvalidateOnAnimation()
            }
        }

        fun updateState(
            pose: CarPose,
            alerts: Array<NeonDualStageModel.TireAlertLevel>,
            cap: NeonDualStageModel.CarModelCaption?,
            p: OemGlassPalette,
        ) {
            scene.setPose(context, null, pose, rich = true, view = Car3dAssets.VIEW_TOP)
            tireAlerts = alerts
            caption = cap
            warnColor = p.warm
            dangerColor = p.danger
            invalidate()
        }

        /** 计算固定不跳动的放大版车模矩形框（268dp 饱满比例，开关门时车体与四轮胎压引线零位移）。 */
        fun computeCarRect(w: Float, h: Float, out: RectF) {
            val availH = (h - oemDp(context, 10)).coerceAtLeast(100f)
            val carH = availH.coerceAtMost(oemDp(context, CAR_MAX_HEIGHT_DP))
            val carW = carH * 0.75f
            val cx = w * 0.5f
            val cy = h * 0.49f
            out.set(cx - carW * 0.5f, cy - carH * 0.5f, cx + carW * 0.5f, cy + carH * 0.5f)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            computeCarRect(w, h, carRect)
            val cx = carRect.centerX()
            val carW = carRect.width()

            // 1) 异常胎压轮位柔和径向微光（衬在车体底层，零红框）
            val wheelNormX = floatArrayOf(WHEEL_OUTER_LEFT_X, WHEEL_OUTER_RIGHT_X, WHEEL_OUTER_LEFT_X, WHEEL_OUTER_RIGHT_X)
            val wheelNormY = floatArrayOf(FRONT_AXLE_Y, FRONT_AXLE_Y, REAR_AXLE_Y, REAR_AXLE_Y)
            val glowR = (carW * 0.24f).coerceAtLeast(18f)
            for (i in 0 until 4) {
                val lv = tireAlerts.getOrNull(i) ?: NeonDualStageModel.TireAlertLevel.NORMAL
                val glowBase = when (lv) {
                    NeonDualStageModel.TireAlertLevel.CRITICAL_LOW -> dangerColor
                    NeonDualStageModel.TireAlertLevel.WARN_LOW,
                    NeonDualStageModel.TireAlertLevel.WARN_HIGH,
                    -> warnColor
                    else -> 0
                }
                if (glowBase != 0) {
                    val wx = carRect.left + carRect.width() * wheelNormX[i]
                    val wy = carRect.top + carRect.height() * wheelNormY[i]
                    wheelGlowPaint.shader = RadialGradient(
                        wx,
                        wy,
                        glowR,
                        (glowBase and 0x00FFFFFF) or 0x66000000,
                        0x00000000,
                        Shader.TileMode.CLAMP,
                    )
                    canvas.drawCircle(wx, wy, glowR, wheelGlowPaint)
                    wheelGlowPaint.shader = null
                }
            }

            // 2) 绘制俯视 03 真车渲染与门/机盖/后备箱/熄火未关窗空间高亮
            scene.paint(canvas, context, Car3dAssets.VIEW_TOP, carRect)

            // 3) 车模尾保险杠正下方紧凑文字提示（仅在门盖未关或熄火未关窗时出现）
            val cap = caption ?: return
            val tone = if (cap.isDanger) dangerColor else warnColor
            captionTextPaint.textSize = oemSp(context, 15.5f)
            captionTextPaint.color = tone
            val textW = captionTextPaint.measureText(cap.text)
            val padH = oemDp(context, 14)
            val pillH = oemDp(context, 26)
            // 利用车模底图自带 3.6% 透明下边距贴近后保下方悬浮，无需在开门时上移车体
            val pillTop = (carRect.bottom - oemDp(context, 6)).coerceAtMost(h - pillH - 2f)
            pillRect.set(cx - textW * 0.5f - padH, pillTop, cx + textW * 0.5f + padH, pillTop + pillH)
            captionBgPaint.color = (tone and 0x00FFFFFF) or 0x1F000000
            captionStrokePaint.color = (tone and 0x00FFFFFF) or 0x55000000
            val r = pillH * 0.5f
            canvas.drawRoundRect(pillRect, r, r, captionBgPaint)
            canvas.drawRoundRect(pillRect, r, r, captionStrokePaint)
            val fm = captionTextPaint.fontMetrics
            val baseline = pillRect.centerY() - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(cap.text, cx, baseline, captionTextPaint)
        }
    }
}
