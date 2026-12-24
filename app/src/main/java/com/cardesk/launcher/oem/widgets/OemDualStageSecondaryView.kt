package com.cardesk.launcher.oem.widgets

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MediaText
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.PodcastDetector
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.ui.pip.PipSurface

/**
 * Neon 3.0 · 方案 D V4 物理第 2 屏（`+1 屏` · 右滑一屏）：
 * - **左侧 `1156px`（63.1%）纯净光学高德画中画视窗**：
 *   - 右上角仅保留单颗 `52×52dp` 暗钛全屏展开键 `⤢`：**单击进入全屏高德地图，长按 `1.5 秒` 静默刷新重绑画中画**。
 * - **右侧 `652px`（35.6%）与第 1 屏统一黑曜石底板的纯粹伴听 / 歌词舞台**：
 *   - 彻底去除音源切换器、`CarPlay ↗` 与冗余「蓝牙音频 · 无线音频直通中」状态头（切源与调音统一归口第 1 屏）；
 *   - 歌曲歌词态：紧凑封面标题头 + 5 行光学渐隐大歌词（聚焦行左侧 4dp 激光短线）+ 3.5dp 激光进度条 + 5 键全宽钛灰控制栏；
 *   - 蓝牙 / 播客态：直接呈现居中节目眉标、完整大标题与 `剩余 xx` 时长行 + 底部进度条与全宽对齐 3 键（`1 : 1.65 : 1`）。
 */
@SuppressLint("ViewConstructor")
class OemDualStageSecondaryView(
    context: Context,
    private val amapPkg: String?,
    @Suppress("UNUSED_PARAMETER")
    private val onSwitchToBluetooth: () -> Unit,
    @Suppress("UNUSED_PARAMETER")
    private val onSwitchToCarMusic: () -> Unit,
    @Suppress("UNUSED_PARAMETER")
    private val onOpenCarPlay: () -> Unit,
    private val onOpenCarMusicApp: () -> Unit,
) : FrameLayout(context),
    MusicController.Listener,
    MusicController.ActionStateListener,
    OemThemeRefreshable {

    private val prefs = Prefs(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var themeVersion: Int = OemThemeConfig.version

    private var isBluetoothSlot: Boolean = true
    private var carMusicShortLabel: String = "QQ音乐"
    private var currentTrack: TrackInfo? = null
    private var currentTimeline: LyricTimeline? = null
    private var currentLyricIndex: Int = -1
    private var currentFav: MediaActions.FavoriteState = MediaActions.FavoriteState.UNKNOWN
    private var currentPlayMode: MediaActions.PlayModeState = MediaActions.PlayModeState.UNKNOWN
    private var lastRenderedArtwork: android.graphics.Bitmap? = null

    val pipSurface: PipSurface
    private val pipViewportFrame: FrameLayout
    private val expandFullscreenBtn: FrameLayout
    private val expandGlyphView: ExpandCornerGlyphView

    private val rightStageCol: LinearLayout

    // 紧凑曲目头（仅车机歌曲歌词态展示；蓝牙/播客态彻底隐藏冗余说明）
    private val headerTrackRow: LinearLayout
    private val miniCoverFrame: FrameLayout
    private val miniCoverImg: ImageView
    private val miniCoverEmblem: OemVinylAcousticEmblemView
    private val miniTitleTv: TextView
    private val miniArtistTv: TextView

    // 7 行大字号自动换行悬浮歌词区
    private val floatingLyricsBox: LinearLayout
    private val lyricFarFarPrevTv: TextView
    private val lyricFarPrevTv: TextView
    private val lyricPrevTv: TextView
    private val focusLyricLaserBar: View
    private val lyricFocusTv: TextView
    private val lyricNextTv: TextView
    private val lyricFarNextTv: TextView
    private val lyricFarFarNextTv: TextView

    // 蓝牙 / 播客无歌词专注舞台
    private val bluetoothHeroBox: LinearLayout
    private val btEyebrowTv: TextView
    private val btFullTitleTv: TextView
    private val btRemainTv: TextView

    // 底部进度条与全宽雕塑钛灰琴键组
    private val timeElapsedTv: TextView
    private val laserProgressBar: OemLaserProgressBar
    private val timeTotalTv: TextView
    private val keyFav: FrameLayout
    private val iconFav: OemIconView
    private val keyPrev: FrameLayout
    private val iconPrev: OemIconView
    private val keyPlay: FrameLayout
    private val iconPlay: OemIconView
    private val playActiveLaserBar: View
    private val keyNext: FrameLayout
    private val iconNext: OemIconView
    private val keyMode: FrameLayout
    private val iconMode: OemIconView

    init {
        setBackgroundColor(Color.TRANSPARENT)
        clipChildren = false
        clipToPadding = false
        syncInitialSourceSlot()

        val rootRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

        // =====================================================================
        // 左侧 1156px（权重 1156）：纯净光学高德画中画视窗
        // =====================================================================
        val mapCornerR = oemDp(context, 28)
        pipViewportFrame = object : FrameLayout(context) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            setBackgroundColor(Color.TRANSPARENT)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, mapCornerR)
                }
            }
            clipToOutline = true
        }

        pipSurface = PipSurface(context, OemGlassPalette.NIGHT.toCorePalette()).apply {
            role = PipSurface.ROLE_MAIN
            cornerRadius = mapCornerR
            skipOffscreenShift = true
            setContentVisible(false)
            disableHeaderOverlay()
            onOpenFullscreen = { pkg ->
                openFullscreenAmap(pkg)
            }
        }
        pipViewportFrame.addView(pipSurface, LayoutParams(-1, -1))

        // 右上单颗 52×52dp 全屏展开键 `⤢`（单击进全屏高德，长按 1.5s 静默重绑刷新）
        expandGlyphView = ExpandCornerGlyphView(context)
        expandFullscreenBtn = FrameLayout(context).apply {
            isClickable = true
            oemAttachTactilePress(this)
            val isz = oemDpInt(context, 20)
            addView(expandGlyphView, LayoutParams(isz, isz, Gravity.CENTER))
            installTapAnd1500msLongPress(
                onTap = {
                    val pkg = amapPkg
                    if (!pkg.isNullOrBlank()) {
                        openFullscreenAmap(pkg)
                    } else {
                        Toast.makeText(context, "未检测到高德地图车机版", Toast.LENGTH_SHORT).show()
                    }
                },
                onLongPress1500ms = {
                    val pkg = amapPkg
                    if (!pkg.isNullOrBlank()) {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        Logx.i(LogTags.HOME, "第2屏长按1.5s静默刷新高德画中画", "pkg" to pkg)
                        Toast.makeText(context, "正在刷新高德地图画中画…", Toast.LENGTH_SHORT).show()
                        pipSurface.manualRefresh(pkg, "高德地图")
                    }
                },
            )
        }
        val expandSz = oemDpInt(context, 52)
        pipViewportFrame.addView(
            expandFullscreenBtn,
            LayoutParams(expandSz, expandSz, Gravity.TOP or Gravity.END).apply {
                topMargin = oemDpInt(context, 16)
                rightMargin = oemDpInt(context, 16)
            },
        )

        if (amapPkg.isNullOrBlank()) {
            pipSurface.showPlaceholder("未检测到高德地图车机版")
        }

        // =====================================================================
        // 右侧 652px（权重 652）：与首屏统一黑曜石底板的纯粹伴听 / 大字歌词舞台
        // =====================================================================
        rightStageCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val padH = oemDpInt(context, 36)
            val padV = oemDpInt(context, 28)
            setPadding(padH, padV, padH, padV)
            clipToOutline = true
        }

        // 1) 紧凑封面曲目头（仅在车机歌曲歌词态显示，点击拉起播放器；蓝牙/播客态完全隐藏）
        headerTrackRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener {
                if (!isBluetoothSlot) onOpenCarMusicApp()
            }
        }
        val coverSz = oemDpInt(context, 60)
        val coverR = oemDp(context, 15)
        miniCoverEmblem = OemVinylAcousticEmblemView(context)
        miniCoverImg = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        miniCoverFrame = FrameLayout(context).apply {
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, coverR)
                }
            }
            clipToOutline = true
            addView(miniCoverEmblem, LayoutParams(-1, -1))
            addView(miniCoverImg, LayoutParams(-1, -1))
        }
        headerTrackRow.addView(miniCoverFrame, LinearLayout.LayoutParams(coverSz, coverSz))

        val miniMetaCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        miniTitleTv = oemText(context, "暂无播放", 23f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniArtistTv = oemText(context, "", 17f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        miniMetaCol.addView(miniTitleTv, LinearLayout.LayoutParams(-1, -2))
        miniMetaCol.addView(miniArtistTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 4) })
        headerTrackRow.addView(miniMetaCol, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 16) })
        rightStageCol.addView(headerTrackRow, LinearLayout.LayoutParams(-1, -2))

        // 3) 中央可变区：7 行大字号自动换行悬浮歌词 vs 蓝牙/播客专注大标题舞台
        val stageCenter = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
        }

        floatingLyricsBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        lyricFarFarPrevTv = oemText(context, "", 20.5f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 2.5f), 1f)
            alpha = 0.20f
        }
        lyricFarPrevTv = oemText(context, "", 23f, bold = false).apply {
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
            alpha = 0.52f
        }
        val focusRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        focusLyricLaserBar = View(context)
        lyricFocusTv = oemText(context, "", 38f, bold = true).apply {
            isSingleLine = false
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 4), 1f)
        }
        focusRow.addView(
            focusLyricLaserBar,
            LinearLayout.LayoutParams(oemDpInt(context, 4), LinearLayout.LayoutParams.MATCH_PARENT).apply {
                topMargin = oemDpInt(context, 6)
                bottomMargin = oemDpInt(context, 6)
            },
        )
        focusRow.addView(lyricFocusTv, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 16) })

        lyricNextTv = oemText(context, "", 26f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 3), 1f)
            alpha = 0.58f
        }
        lyricFarNextTv = oemText(context, "", 23f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 3), 1f)
            alpha = 0.36f
        }
        lyricFarFarNextTv = oemText(context, "", 20.5f, bold = false).apply {
            isSingleLine = false
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 2.5f), 1f)
            alpha = 0.20f
        }

        val indent = oemDpInt(context, 20)
        floatingLyricsBox.addView(lyricFarFarPrevTv, LinearLayout.LayoutParams(-1, -2).apply { leftMargin = indent })
        floatingLyricsBox.addView(lyricFarPrevTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 13)
            leftMargin = indent
        })
        floatingLyricsBox.addView(lyricPrevTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 14)
            leftMargin = indent
        })
        floatingLyricsBox.addView(focusRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 16) })
        floatingLyricsBox.addView(lyricNextTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 16)
            leftMargin = indent
        })
        floatingLyricsBox.addView(lyricFarNextTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 14)
            leftMargin = indent
        })
        floatingLyricsBox.addView(lyricFarFarNextTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 13)
            leftMargin = indent
        })
        stageCenter.addView(floatingLyricsBox, LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))

        bluetoothHeroBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        btEyebrowTv = oemText(context, "手机蓝牙无线直通", 19f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        btFullTitleTv = oemText(context, "等待蓝牙播放", 33f, bold = true).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(oemDp(context, 6), 1f)
        }
        btRemainTv = oemText(context, "", 20f, bold = false, tabularNums = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        bluetoothHeroBox.addView(btEyebrowTv, LinearLayout.LayoutParams(-1, -2))
        bluetoothHeroBox.addView(btFullTitleTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 14) })
        bluetoothHeroBox.addView(btRemainTv, LinearLayout.LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 18) })
        stageCenter.addView(bluetoothHeroBox, LayoutParams(-1, -1, Gravity.CENTER_VERTICAL))

        rightStageCol.addView(stageCenter, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = oemDpInt(context, 10)
            bottomMargin = oemDpInt(context, 10)
        })

        // 4) 底部 3.5dp 激光时间轴 + 全宽对齐雕塑石墨钛灰琴键组
        val progRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        timeElapsedTv = oemText(context, "00:00", 17f, bold = false, tabularNums = true)
        laserProgressBar = OemLaserProgressBar(context)
        timeTotalTv = oemText(context, "--:--", 17f, bold = false, tabularNums = true)
        progRow.addView(timeElapsedTv)
        progRow.addView(laserProgressBar, LinearLayout.LayoutParams(0, oemDpInt(context, 18), 1f).apply {
            leftMargin = oemDpInt(context, 14)
            rightMargin = oemDpInt(context, 14)
        })
        progRow.addView(timeTotalTv)
        rightStageCol.addView(progRow, LinearLayout.LayoutParams(-1, -2))

        val transportRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val btnH = oemDpInt(context, 66)
        val gap = oemDpInt(context, 12)

        val pFav = buildPianoKey(OemIcon.HEART, 22) { MusicController.get().toggleFavorite() }
        keyFav = pFav.first; iconFav = pFav.second

        val pPrev = buildPianoKey(OemIcon.PREV, 22) { MusicController.get().previous() }
        keyPrev = pPrev.first; iconPrev = pPrev.second

        iconPlay = OemIconView(context, OemIcon.PLAY)
        playActiveLaserBar = View(context)
        keyPlay = FrameLayout(context).apply {
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { MusicController.get().playPause("第2屏伴听舞台播放键") }
            val psz = oemDpInt(context, 26)
            addView(iconPlay, LayoutParams(psz, psz, Gravity.CENTER))
            addView(
                playActiveLaserBar,
                LayoutParams(oemDpInt(context, 22), oemDpInt(context, 3), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                    bottomMargin = oemDpInt(context, 8)
                },
            )
        }

        val pNext = buildPianoKey(OemIcon.NEXT, 22) { MusicController.get().next() }
        keyNext = pNext.first; iconNext = pNext.second

        val pMode = buildPianoKey(OemIcon.REPEAT, 22) { MusicController.get().cyclePlayMode() }
        keyMode = pMode.first; iconMode = pMode.second

        transportRow.addView(keyFav, LinearLayout.LayoutParams(0, btnH, 0.9f).apply { rightMargin = gap })
        transportRow.addView(keyPrev, LinearLayout.LayoutParams(0, btnH, 1f).apply { rightMargin = gap })
        transportRow.addView(keyPlay, LinearLayout.LayoutParams(0, btnH, 1.65f).apply { rightMargin = gap })
        transportRow.addView(keyNext, LinearLayout.LayoutParams(0, btnH, 1f))
        transportRow.addView(keyMode, LinearLayout.LayoutParams(0, btnH, 0.9f).apply { leftMargin = gap })
        rightStageCol.addView(transportRow, LinearLayout.LayoutParams(-1, btnH).apply { topMargin = oemDpInt(context, 18) })

        rootRow.addView(pipViewportFrame, LinearLayout.LayoutParams(0, -1, 1156f))
        rootRow.addView(rightStageCol, LinearLayout.LayoutParams(0, -1, 652f).apply {
            leftMargin = oemDpInt(context, 24)
        })
        addView(rootRow, LayoutParams(-1, -1))

        addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
            syncStageViewportPadding(v, right - left, bottom - top)
        }

        refreshTheme(force = true)
        renderRightStage()
    }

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
            v.postDelayed({ pipSurface.notifyLocationChanged() }, 100L)
        }
    }

    private fun openFullscreenAmap(pkg: String) {
        runCatching {
            if (pipSurface.moveHostToMainDisplayForFullscreen()) return@runCatching
            val launch = context.packageManager.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            } ?: return@runCatching
            pipSurface.notifyUserOpenedFullscreen()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val opts = ActivityOptions.makeBasic()
                opts.launchDisplayId = Display.DEFAULT_DISPLAY
                context.startActivity(launch, opts.toBundle())
            } else {
                context.startActivity(launch)
            }
        }.onFailure {
            Logx.w(LogTags.HOME, "拉起全屏高德地图失败", it)
        }
    }

    fun notifyExternalSourceSelected(isBluetooth: Boolean, carShortLabel: String? = null) {
        isBluetoothSlot = isBluetooth
        if (!carShortLabel.isNullOrBlank()) {
            carMusicShortLabel = carShortLabel
        }
        renderRightStage()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncInitialSourceSlot()
        MusicController.get().addListener(this)
        MusicController.get().addActionStateListener(this)
        currentTrack = MusicController.get().track
        currentTimeline = MusicController.get().lyric
        refreshTheme(force = true)
        renderRightStage()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        MusicController.get().removeListener(this)
        MusicController.get().removeActionStateListener(this)
    }

    override fun refreshTheme(force: Boolean) {
        val nowVer = OemThemeConfig.version
        if (!force && nowVer == themeVersion) return
        themeVersion = nowVer
        val p = OemGlassPalette.NIGHT

        expandFullscreenBtn.background = oemCardBg(context, 0xCC0D1119.toInt(), 0x24FFFFFF, oemDp(context, 16))
        expandGlyphView.setColor(0xFFE6ECF5.toInt())

        // 与第 1 屏主舞台统一使用同一套黑曜石实体高对比底板
        rightStageCol.background = oemObsidianPanelBg(context, p, radiusDp = 28)

        miniCoverFrame.background = oemCardBg(context, 0xFF121722.toInt(), 0x14FFFFFF, oemDp(context, 15))
        miniTitleTv.setTextColor(p.textMain)
        miniArtistTv.setTextColor(p.textSub)

        lyricFarFarPrevTv.setTextColor(p.textSub)
        lyricFarPrevTv.setTextColor(p.textSub)
        lyricPrevTv.setTextColor(p.textSub)
        focusLyricLaserBar.background = oemPillBg(p.accent, oemDp(context, 99))
        lyricFocusTv.setTextColor(Color.WHITE)
        lyricNextTv.setTextColor(p.textSub)
        lyricFarNextTv.setTextColor(p.textSub)
        lyricFarFarNextTv.setTextColor(p.textSub)

        btEyebrowTv.setTextColor(p.textSub)
        btFullTitleTv.setTextColor(p.textMain)
        btRemainTv.setTextColor(p.textSub)

        timeElapsedTv.setTextColor(p.textMuted)
        timeTotalTv.setTextColor(p.textMuted)
        laserProgressBar.setColors(0x1CFFFFFF, p.accent)

        keyFav.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 18)
        keyPrev.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 18)
        keyPlay.background = oemTitaniumKeyBg(context, p, primary = true, radiusDp = 18)
        keyNext.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 18)
        keyMode.background = oemTitaniumKeyBg(context, p, primary = false, radiusDp = 18)
        iconPrev.setColor(0xFFCBD5E1.toInt())
        iconPlay.setColor(p.textMain)
        iconNext.setColor(0xFFCBD5E1.toInt())
        playActiveLaserBar.background = oemPillBg(p.accent, oemDp(context, 99))

        renderRightStage()
    }

    private fun syncInitialSourceSlot() {
        val activeSrc = prefs.musicSource
        val trackPkg = MusicController.get().track?.pkg.orEmpty()
        isBluetoothSlot = when {
            trackPkg == "com.android.bluetooth" && MusicController.get().track?.playing == true -> true
            trackPkg.isNotEmpty() && trackPkg != "com.android.bluetooth" && MusicController.get().track?.playing == true -> false
            activeSrc == MediaSources.BLUETOOTH_ID -> true
            else -> false
        }
        carMusicShortLabel = when (prefs.defaultMusicSource) {
            "netease" -> "网易云"
            "kuwo" -> "酷我"
            "soda" -> "汽水"
            else -> "QQ音乐"
        }
    }

    private fun renderRightStage() {
        val p = OemGlassPalette.NIGHT

        val rawTrack = currentTrack
        val track = rawTrack?.takeUnless { t ->
            val fromBt = t.pkg == "com.android.bluetooth"
            val manualLocked = MusicController.get().isManualSourceLockActive()
            if (manualLocked) {
                fromBt != isBluetoothSlot
            } else {
                !t.playing && (fromBt != isBluetoothSlot)
            }
        }
        val playing = track?.playing == true
        if (playing && track != null && !MusicController.get().isManualSourceLockActive()) {
            val fromBt = track.pkg == "com.android.bluetooth"
            if (fromBt != isBluetoothSlot) {
                isBluetoothSlot = fromBt
            }
        }

        // 第 2 屏蓝牙模式下：自动隐藏无用的「收藏 ♡」与「循环 ⇄」按钮，呈现清爽全宽三联琴键
        keyFav.visibility = if (isBluetoothSlot) View.GONE else View.VISIBLE
        keyMode.visibility = if (isBluetoothSlot) View.GONE else View.VISIBLE

        iconFav.setIcon(if (currentFav.isFavorited) OemIcon.HEART_FILLED else OemIcon.HEART)
        iconFav.setColor(if (currentFav.isFavorited) p.danger else 0xFFCBD5E1.toInt())
        iconMode.setIcon(
            when (currentPlayMode.mode) {
                MediaActions.PlayMode.REPEAT_ONE -> OemIcon.REPEAT_ONE
                MediaActions.PlayMode.SHUFFLE -> OemIcon.SHUFFLE
                else -> OemIcon.REPEAT
            },
        )
        iconMode.setColor(0xFFCBD5E1.toInt())
        iconPlay.setIcon(if (playing) OemIcon.PAUSE else OemIcon.PLAY)
        playActiveLaserBar.visibility = if (playing) View.VISIBLE else View.INVISIBLE

        miniCoverEmblem.setState(p.accent, playing)
        val bmp = track?.artwork?.takeIf { !it.isRecycled }
        if (bmp !== lastRenderedArtwork) {
            lastRenderedArtwork = bmp
            miniCoverImg.setImageBitmap(bmp)
        }
        if (bmp != null) {
            miniCoverImg.visibility = View.VISIBLE
            miniCoverEmblem.visibility = View.GONE
        } else {
            miniCoverImg.visibility = View.GONE
            miniCoverEmblem.visibility = View.VISIBLE
        }

        val hasValidTrack = track != null && track.title.isNotBlank() && !MediaText.isPlaceholderTrackTitle(track.title)
        val timeline = currentTimeline
        val isSpoken = PodcastDetector.isPodcastOrSpoken(track)
        val usePodcastSeekIcons = isBluetoothSlot && isSpoken
        iconPrev.setIcon(if (usePodcastSeekIcons) OemIcon.FAST_REWIND else OemIcon.PREV)
        iconNext.setIcon(if (usePodcastSeekIcons) OemIcon.FAST_FORWARD else OemIcon.NEXT)
        val showLyricsStage = hasValidTrack && !isSpoken && timeline != null && !timeline.isEmpty
        headerTrackRow.isClickable = !isBluetoothSlot

        if (showLyricsStage && track != null && timeline != null) {
            // 7 行大字自动换行悬浮歌词舞台（车机音乐 + 手机蓝牙音乐共享）
            headerTrackRow.visibility = View.VISIBLE
            bluetoothHeroBox.visibility = View.GONE
            floatingLyricsBox.visibility = View.VISIBLE
            setTextIfChanged(miniTitleTv, track.title.trim())
            setTextIfChanged(miniArtistTv, NeonDualStageModel.formatTrackEyebrow(track, isBluetoothSlot, carMusicShortLabel))
            val idx = currentLyricIndex.takeIf { it in timeline.lines.indices } ?: 0
            setTextIfChanged(lyricFarFarPrevTv, timeline.lines.getOrNull(idx - 3)?.text.orEmpty())
            setTextIfChanged(lyricFarPrevTv, timeline.lines.getOrNull(idx - 2)?.text.orEmpty())
            setTextIfChanged(lyricPrevTv, timeline.lines.getOrNull(idx - 1)?.text.orEmpty())
            setTextIfChanged(lyricFocusTv, timeline.lines.getOrNull(idx)?.text.orEmpty())
            setTextIfChanged(lyricNextTv, timeline.lines.getOrNull(idx + 1)?.text.orEmpty())
            setTextIfChanged(lyricFarNextTv, timeline.lines.getOrNull(idx + 2)?.text.orEmpty())
            setTextIfChanged(lyricFarFarNextTv, timeline.lines.getOrNull(idx + 3)?.text.orEmpty())
        } else if (isBluetoothSlot || isSpoken) {
            // 蓝牙待机 / 播客 / 纯音乐极简专注舞台：仅播客有声书展示「剩余 xx 分钟」，播放音乐时彻底隐藏剩余分钟数
            headerTrackRow.visibility = View.GONE
            floatingLyricsBox.visibility = View.GONE
            bluetoothHeroBox.visibility = View.VISIBLE
            setTextIfChanged(btEyebrowTv, NeonDualStageModel.formatTrackEyebrow(track, isBluetoothSlot, carMusicShortLabel))
            if (hasValidTrack && track != null) {
                setTextIfChanged(btFullTitleTv, track.title.trim())
                if (isSpoken) {
                    btRemainTv.visibility = View.VISIBLE
                    setTextIfChanged(btRemainTv, NeonDualStageModel.formatRemainingDuration(track.positionMs, track.durationMs, playing))
                } else {
                    btRemainTv.visibility = View.GONE
                }
            } else {
                setTextIfChanged(btFullTitleTv, "等待手机蓝牙播放")
                btRemainTv.visibility = View.VISIBLE
                setTextIfChanged(btRemainTv, "播放播客或音乐后自动同步")
            }
        } else {
            // 车机播放器待机或纯音乐无词态
            headerTrackRow.visibility = View.VISIBLE
            bluetoothHeroBox.visibility = View.GONE
            floatingLyricsBox.visibility = View.VISIBLE
            val eyebrowText = if (hasValidTrack && track != null) {
                setTextIfChanged(miniTitleTv, track.title.trim())
                NeonDualStageModel.formatTrackEyebrow(track, false, carMusicShortLabel)
            } else {
                setTextIfChanged(miniTitleTv, "$carMusicShortLabel · 待机")
                "点击播放或打开播放器"
            }
            setTextIfChanged(miniArtistTv, eyebrowText)
            setTextIfChanged(lyricFarFarPrevTv, "")
            setTextIfChanged(lyricFarPrevTv, "")
            setTextIfChanged(lyricPrevTv, "")
            setTextIfChanged(lyricFocusTv, if (hasValidTrack && track != null) track.title.trim() else "等待歌词同步")
            setTextIfChanged(lyricNextTv, if (hasValidTrack) eyebrowText else "")
            setTextIfChanged(lyricFarNextTv, "")
            setTextIfChanged(lyricFarFarNextTv, "")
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
            renderRightStage()
        }
    }

    override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) {
        post {
            if (currentTimeline === timeline && currentLyricIndex == index) return@post
            currentTimeline = timeline
            currentLyricIndex = index
            renderRightStage()
        }
    }

    override fun onActionStateChanged(
        favorite: MediaActions.FavoriteState,
        playMode: MediaActions.PlayModeState,
    ) {
        post {
            currentFav = favorite
            currentPlayMode = playMode
            renderRightStage()
        }
    }

    private fun buildPianoKey(icon: OemIcon, iconDp: Int, onClick: () -> Unit): Pair<FrameLayout, OemIconView> {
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

    /** 单击全屏、长按 1500ms 静默刷新画中画的手势拦截器。 */
    @SuppressLint("ClickableViewAccessibility")
    private fun View.installTapAnd1500msLongPress(
        onTap: () -> Unit,
        onLongPress1500ms: () -> Unit,
    ) {
        var firedLong = false
        val longRunnable = Runnable {
            firedLong = true
            onLongPress1500ms()
        }
        setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    firedLong = false
                    mainHandler.removeCallbacks(longRunnable)
                    mainHandler.postDelayed(longRunnable, 1500L)
                }
                MotionEvent.ACTION_UP -> {
                    mainHandler.removeCallbacks(longRunnable)
                    if (!firedLong) {
                        v.performClick()
                        onTap()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longRunnable)
                }
            }
            false
        }
    }

    /** 极简双对角展开矢量图标 `⤢`（零字体乱码风险）。 */
    private class ExpandCornerGlyphView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = 0xFFE6ECF5.toInt()
        }
        private val path = Path()

        fun setColor(c: Int) {
            if (paint.color != c) {
                paint.color = c
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = minOf(width, height).toFloat()
            if (s <= 0f) return
            val u = s / 24f
            paint.strokeWidth = (1.9f * u).coerceAtLeast(1.5f)
            // 右上展开角 + 对角线
            path.reset()
            path.moveTo(14f * u, 4.5f * u)
            path.lineTo(19.5f * u, 4.5f * u)
            path.lineTo(19.5f * u, 10f * u)
            canvas.drawPath(path, paint)
            canvas.drawLine(19.5f * u, 4.5f * u, 13f * u, 11f * u, paint)

            // 左下展开角 + 对角线
            path.reset()
            path.moveTo(10f * u, 19.5f * u)
            path.lineTo(4.5f * u, 19.5f * u)
            path.lineTo(4.5f * u, 14f * u)
            canvas.drawPath(path, paint)
            canvas.drawLine(4.5f * u, 19.5f * u, 11f * u, 13f * u, paint)
        }
    }
}
