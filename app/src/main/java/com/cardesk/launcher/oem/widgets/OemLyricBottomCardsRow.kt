package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickApps
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.MediaText
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.core.nav.AmapTrafficLight
import com.cardesk.launcher.core.nav.DesktopGuide
import com.cardesk.launcher.core.nav.NavGuideText
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.VehicleInfo

/**
 * 桌面歌词页（-1 页）底部 `1 : 2 : 1` 黄金比例三卡布局（无毛玻璃，文字优先、图标极度克制）：
 * 1. 左（权重 1）：**导航卡片**（实时 TBT 导航引导 / 高德巡航路名与红绿灯 / 待机快捷回家·去公司）
 * 2. 中（权重 2，双倍宽）：**宽幅音乐控制器 + 顶右三态音源一键切换 `[ QQ音乐 · 蓝牙 · CarPlay ]`**
 * 3. 右（权重 1）：**快捷应用**（无多余计数角标，默认高德 / QQ音乐 / EasyPlay / 蓝牙设置，长按自定义）
 */
class OemLyricBottomCardsRow(
    context: Context,
    initialNight: Boolean,
    private val onPlayPause: () -> Unit,
    private val onPrev: () -> Unit,
    private val onNext: () -> Unit,
    private val onFavoriteToggle: () -> Unit,
    private val onOpenMusic: () -> Unit,
    private val onSelectAudioSource: (AudioSourceSlot) -> Unit,
    private val onLongPressCarSource: () -> Unit,
    private val onCarPlayArmPrompt: () -> Unit = {},
    private val onOpenNav: () -> Unit,
    private val onNavQuickDest: (isCompany: Boolean) -> Unit,
    private val onLaunchApp: (String) -> Unit,
    private val onEditQuickApps: () -> Unit,
) : LinearLayout(context) {

    enum class AudioSourceSlot { CAR, BLUETOOTH, CARPLAY }

    private val prefs = Prefs(context.applicationContext)
    private val cardGapPx = oemDpInt(context, 14)

    private var night: Boolean = initialNight
    private var themeVersion: Int = OemThemeConfig.version
    private var lastMarginKey: String = ""

    private val navCard: CompactNavMiniCard = CompactNavMiniCard(context)
    private val mediaCard: WideMediaControllerCard = WideMediaControllerCard(context)
    private val appsCard: CompactQuickAppsMiniCard = CompactQuickAppsMiniCard(context)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false

        addView(navCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(
            mediaCard,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 2f).apply {
                leftMargin = cardGapPx
            },
        )
        addView(
            appsCard,
            LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = cardGapPx
            },
        )

        applyTheme(night, force = true)
        appsCard.refreshApps(force = true)
    }

    /** 根据宿主尺寸动态适配 E03（host 1830×1080，含底栏+页码点）边距。 */
    fun updateHostMargins(hostW: Int, hostH: Int, winW: Int) {
        if (hostW <= 0 || hostH <= 0) return
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        val isFullHeightHost = hostH > 960
        // 对齐第 0 屏 / -2 屏卡片底边（y = 913px = 1080 - 167px），为上方沉浸歌词多释放空间，同时在实心 Dock（y=943px）上方与分页点保持等距呼吸感
        val bottomMargin = oemDpInt(context, if (isFullHeightHost) 167 else 16)
        val isFullWidthHost = winW <= 0 || hostW >= (winW * 0.96f).toInt()
        val horizMargin = oemDpInt(context, if (isFullWidthHost) 42 else 2)
        val wantH = oemDpInt(context, 232)
        val key = "$horizMargin:$bottomMargin:$wantH"
        if (key == lastMarginKey) return
        lastMarginKey = key
        lp.height = wantH
        lp.leftMargin = horizMargin
        lp.rightMargin = horizMargin
        lp.bottomMargin = bottomMargin
        layoutParams = lp
    }

    fun applyTheme(isNight: Boolean, force: Boolean = false) {
        val nowVer = OemThemeConfig.version
        if (!force && night == isNight && themeVersion == nowVer) return
        night = isNight
        themeVersion = nowVer
        val p = OemGlassPalette.of(isNight)
        navCard.applyPalette(p)
        mediaCard.applyPalette(p)
        appsCard.applyPalette(p)
    }

    fun bindNavGuide(guide: DesktopGuide?) {
        navCard.bind(guide)
    }

    fun bindTrack(track: TrackInfo?) {
        mediaCard.bind(track)
    }

    fun bindFavorite(favorite: MediaActions.FavoriteState) {
        mediaCard.bindFavorite(favorite)
    }

    fun setActiveAudioSlot(slot: AudioSourceSlot, carLabel: String? = null) {
        mediaCard.setSelectedSlot(slot, carLabel)
    }

    fun refreshApps(force: Boolean = false) {
        appsCard.refreshApps(force)
    }

    // —— 保留外部兼容调用桩 ——
    fun refreshOrder() = Unit
    fun refreshControls(force: Boolean = false) = Unit
    fun bindHvac(state: HvacState) = Unit
    fun bindVehicleInfo(info: VehicleInfo) = Unit
    fun bindControlExtras(hotspotOn: Boolean? = null) = Unit

    // =========================================================================
    // 1. 左侧导航卡片（权重 1 · 实时导航 / 巡航路名+红绿灯 / 待机快捷目的地）
    // =========================================================================

    private inner class CompactNavMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val headerTitle = oemText(ctx, "导航", 21f, bold = true)
        private val statusCaption = oemText(ctx, "待机", 17f, bold = false).apply {
            maxLines = 1
            gravity = Gravity.END
        }

        private val mainZone = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onOpenNav() }
        }
        private val arrowView = NavTurnGlyphView(ctx)
        private val textCol = LinearLayout(ctx).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        private val primaryTv = oemText(ctx, "高德地图", 26f, bold = true, tabularNums = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val secondaryTv = oemText(ctx, "点击打开地图或选择目的地", 17f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        // 导航态底部摘要行（剩余里程/ETA + 红绿灯倒计时）
        private val navFooterRow = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        private val remainTv = oemText(ctx, "", 17f, bold = false, tabularNums = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val lightPill = oemText(ctx, "", 16f, bold = true, tabularNums = true).apply {
            maxLines = 1
            visibility = View.GONE
            setPadding(oemDpInt(ctx, 10), oemDpInt(ctx, 4), oemDpInt(ctx, 10), oemDpInt(ctx, 4))
        }

        // 巡航/待机态底部双快捷按钮（回家 / 去公司，纯文字无图标）
        private val quickDestRow = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        private val homeBtn = oemText(ctx, "回家", 19f, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onNavQuickDest(false) }
        }
        private val workBtn = oemText(ctx, "去公司", 19f, bold = true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { onNavQuickDest(true) }
        }

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var currentGuide: DesktopGuide? = null

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 18)
            val padV = oemDpInt(ctx, 14)
            setPadding(padH, padV, padH, padV)

            val header = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(headerTitle, LayoutParams(0, -2, 1f))
            header.addView(statusCaption, LayoutParams(-2, -2))
            addView(header, LayoutParams(-1, -2))

            textCol.addView(primaryTv, LayoutParams(-1, -2))
            textCol.addView(secondaryTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 4) })

            val arrowSz = oemDpInt(ctx, 46)
            mainZone.addView(arrowView, LayoutParams(arrowSz, arrowSz))
            mainZone.addView(
                textCol,
                LayoutParams(0, -2, 1f).apply {
                    leftMargin = oemDpInt(ctx, 12)
                },
            )
            addView(mainZone, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 8) })

            navFooterRow.addView(remainTv, LayoutParams(0, -2, 1f))
            navFooterRow.addView(lightPill, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 8) })
            addView(navFooterRow, LayoutParams(-1, oemDpInt(ctx, 44)).apply { topMargin = oemDpInt(ctx, 6) })

            val gap = oemDpInt(ctx, 10)
            quickDestRow.addView(homeBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            quickDestRow.addView(workBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
            addView(quickDestRow, LayoutParams(-1, oemDpInt(ctx, 50)).apply { topMargin = oemDpInt(ctx, 6) })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            background = oemSurfaceBg(context, p)
            headerTitle.setTextColor(p.textMain)
            primaryTv.setTextColor(p.textMain)
            secondaryTv.setTextColor(p.textSub)
            remainTv.setTextColor(p.textSub)
            val btnR = oemDp(context, p.buttonRadiusDp)
            homeBtn.background = oemCardBg(context, p.softBg, p.border, btnR)
            homeBtn.setTextColor(p.textMain)
            workBtn.background = oemCardBg(context, p.softBg, p.border, btnR)
            workBtn.setTextColor(p.textMain)
            render(currentGuide)
        }

        fun bind(guide: DesktopGuide?) {
            currentGuide = guide
            render(guide)
        }

        private fun render(guide: DesktopGuide?) {
            val p = lastPalette
            val pillR = oemDp(context, if (p.isMuse) 999 else 8)
            if (guide == null) {
                statusCaption.text = "待机"
                statusCaption.setTextColor(p.textMuted)
                arrowView.setDirection(NavGuideText.GuideIcon.STRAIGHT, p.textMuted, idle = true)
                primaryTv.text = "高德地图"
                secondaryTv.text = "点击打开地图或一键出发"
                navFooterRow.visibility = View.GONE
                quickDestRow.visibility = View.VISIBLE
                return
            }

            if (guide.cruise) {
                statusCaption.text = "巡航"
                statusCaption.setTextColor(p.accent)
                arrowView.setDirection(guide.icon, p.accent, idle = false)
                primaryTv.text = guide.road.ifBlank { "高德巡航中" }
                val firstLight = guide.cruiseLights.firstOrNull()
                if (firstLight != null) {
                    val lampName = NavGuideText.trafficLampText(firstLight.lamp)
                    val sec = firstLight.countdownSeconds?.takeIf { it > 0 }?.let { " ${it}s" }.orEmpty()
                    secondaryTv.text = "前方路口 · $lampName$sec"
                } else {
                    secondaryTv.text = "高德后台巡航 · 点击打开地图"
                }
                navFooterRow.visibility = View.GONE
                quickDestRow.visibility = View.VISIBLE
                return
            }

            // 正在导航
            statusCaption.text = "导航中"
            statusCaption.setTextColor(p.accent)
            arrowView.setDirection(guide.icon, p.accent, idle = false)
            primaryTv.text = "${guide.segmentText} ${guide.segmentUnit}".trim()
            secondaryTv.text = guide.road.ifBlank { "沿当前道路行驶" }
            val parts = listOfNotNull(
                guide.remainKm.takeIf { it.isNotBlank() }?.let { "${it}km" },
                guide.remainTime.takeIf { it.isNotBlank() },
                guide.etaTime.takeIf { it.isNotBlank() }?.let { "${it}到达" },
            )
            remainTv.text = parts.joinToString(" · ")
            val light = guide.trafficLight
            if (light != null && light.lamp != AmapTrafficLight.Lamp.UNKNOWN) {
                val sec = light.countdownSeconds?.takeIf { it > 0 }?.let { "${it}s" }
                    ?: NavGuideText.trafficLampText(light.lamp)
                val (fg, bg) = when (light.lamp) {
                    AmapTrafficLight.Lamp.RED -> p.danger to p.dangerSoft
                    AmapTrafficLight.Lamp.GREEN -> p.ok to p.okSoft
                    AmapTrafficLight.Lamp.AMBER -> p.warm to p.warmSoft
                    AmapTrafficLight.Lamp.UNKNOWN -> p.textSub to p.softBg
                }
                lightPill.text = sec
                lightPill.setTextColor(fg)
                lightPill.background = oemPillBg(bg, pillR)
                lightPill.visibility = View.VISIBLE
            } else {
                lightPill.visibility = View.GONE
            }
            navFooterRow.visibility = View.VISIBLE
            quickDestRow.visibility = View.GONE
        }
    }

    /** 导航功能性转向箭头（纯空间指示，非装饰图标）。 */
    private class NavTurnGlyphView(ctx: Context) : View(ctx) {
        private var dir: NavGuideText.GuideIcon = NavGuideText.GuideIcon.STRAIGHT
        private var color: Int = 0xFF4F8CFF.toInt()
        private var isIdle: Boolean = true
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        fun setDirection(direction: NavGuideText.GuideIcon, tint: Int, idle: Boolean) {
            if (dir == direction && color == tint && isIdle == idle) return
            dir = direction
            color = tint
            isIdle = idle
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = minOf(w, h)
            paint.color = color
            paint.strokeWidth = (s * 0.10f).coerceAtLeast(3f)
            path.reset()
            val cx = w * 0.5f
            val cy = h * 0.5f
            if (isIdle) {
                // 极简方向指针（指南针箭头）
                path.moveTo(cx, h * 0.16f)
                path.lineTo(w * 0.78f, h * 0.78f)
                path.lineTo(cx, h * 0.62f)
                path.lineTo(w * 0.22f, h * 0.78f)
                path.close()
                paint.style = Paint.Style.STROKE
                canvas.drawPath(path, paint)
                return
            }
            paint.style = Paint.Style.STROKE
            when (dir) {
                NavGuideText.GuideIcon.STRAIGHT -> {
                    path.moveTo(cx, h * 0.84f)
                    path.lineTo(cx, h * 0.20f)
                    path.moveTo(w * 0.28f, h * 0.42f)
                    path.lineTo(cx, h * 0.20f)
                    path.lineTo(w * 0.72f, h * 0.42f)
                }
                NavGuideText.GuideIcon.LEFT -> {
                    path.moveTo(w * 0.66f, h * 0.84f)
                    path.lineTo(w * 0.66f, h * 0.44f)
                    path.quadTo(w * 0.66f, h * 0.34f, w * 0.52f, h * 0.34f)
                    path.lineTo(w * 0.22f, h * 0.34f)
                    path.moveTo(w * 0.38f, h * 0.18f)
                    path.lineTo(w * 0.22f, h * 0.34f)
                    path.lineTo(w * 0.38f, h * 0.50f)
                }
                NavGuideText.GuideIcon.RIGHT -> {
                    path.moveTo(w * 0.34f, h * 0.84f)
                    path.lineTo(w * 0.34f, h * 0.44f)
                    path.quadTo(w * 0.34f, h * 0.34f, w * 0.48f, h * 0.34f)
                    path.lineTo(w * 0.78f, h * 0.34f)
                    path.moveTo(w * 0.62f, h * 0.18f)
                    path.lineTo(w * 0.78f, h * 0.34f)
                    path.lineTo(w * 0.62f, h * 0.50f)
                }
                NavGuideText.GuideIcon.UTURN -> {
                    path.moveTo(w * 0.68f, h * 0.84f)
                    path.lineTo(w * 0.68f, h * 0.38f)
                    path.cubicTo(w * 0.68f, h * 0.16f, w * 0.32f, h * 0.16f, w * 0.32f, h * 0.38f)
                    path.lineTo(w * 0.32f, h * 0.66f)
                    path.moveTo(w * 0.18f, h * 0.52f)
                    path.lineTo(w * 0.32f, h * 0.66f)
                    path.lineTo(w * 0.46f, h * 0.52f)
                }
            }
            canvas.drawPath(path, paint)
        }
    }

    // =========================================================================
    // 2. 中央宽幅音乐控制器（权重 2 · 封面 + 三态音源切换胶囊 + 进度条 + 4 键播控）
    // =========================================================================

    private inner class WideMediaControllerCard(ctx: Context) : LinearLayout(ctx) {
        private val coverFrame = FrameLayout(ctx)
        private val coverPlaceholder = OemIconView(ctx, OemIcon.DISC)
        private val coverImage = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        private val titleTv = oemText(ctx, "暂无播放", 25f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val artistTv = oemText(ctx, "点击打开音乐或切换音源", 18f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        // 顶右三态音源一键切换胶囊：[ QQ音乐 ] [ 蓝牙 ] | [ CarPlay（防误触二步确认） ]
        private val pillCar = sourcePillView(ctx, "QQ音乐") {
            disarmCarPlay()
            onSelectAudioSource(AudioSourceSlot.CAR)
        }.apply {
            setOnLongClickListener {
                disarmCarPlay()
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongPressCarSource()
                true
            }
        }
        private val pillBt = sourcePillView(ctx, "蓝牙") {
            disarmCarPlay()
            onSelectAudioSource(AudioSourceSlot.BLUETOOTH)
        }
        private val carPlayDivider = View(ctx)
        private val pillCarPlay = sourcePillView(ctx, "CarPlay") { handleCarPlayTap() }
        private var carPlayArmed = false
        private val disarmCarPlayRunnable = Runnable { disarmCarPlay() }

        private val progressBar = OemPillProgressBar(ctx).apply { max = 1000 }
        private val posTv = oemText(ctx, "00:00", 17f, bold = false, tabularNums = true)
        private val durTv = oemText(ctx, "00:00", 17f, bold = false, tabularNums = true)

        private val favBtn = FrameLayout(ctx)
        private val favIcon = OemIconView(ctx, OemIcon.HEART)
        private val prevBtn = FrameLayout(ctx)
        private val prevIcon = OemIconView(ctx, OemIcon.PREV)
        private val playBtn = LinearLayout(ctx)
        private val playIcon = OemIconView(ctx, OemIcon.PLAY)
        private val playLabelTv = oemText(ctx, "播放", 19f, bold = true).apply { maxLines = 1 }
        private val nextBtn = FrameLayout(ctx)
        private val nextIcon = OemIconView(ctx, OemIcon.NEXT)

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var selectedSlot: AudioSourceSlot =
            if (prefs.musicSource == MediaSources.BLUETOOTH_ID) AudioSourceSlot.BLUETOOTH else AudioSourceSlot.CAR
        private var carSourceLabel: String = resolveCarSourceLabel()
        private var lastTitle: String? = null
        private var lastArtist: String? = null
        private var lastPlaying: Boolean? = null
        private var lastArtworkRef: Bitmap? = null
        private var lastPosSec: Long = -1L
        private var lastDurSec: Long = -1L
        private var lastFav: Boolean? = null

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 20)
            val padV = oemDpInt(ctx, 14)
            setPadding(padH, padV, padH, padV)

            val topRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val coverSz = oemDpInt(ctx, 84)
            coverFrame.apply {
                clipToOutline = true
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onOpenMusic() }
                addView(
                    coverPlaceholder,
                    FrameLayout.LayoutParams(oemDpInt(ctx, 34), oemDpInt(ctx, 34), Gravity.CENTER),
                )
                addView(coverImage, FrameLayout.LayoutParams(-1, -1))
            }
            topRow.addView(coverFrame, LayoutParams(coverSz, coverSz))

            val metaCol = LinearLayout(ctx).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }

            // 第一行：曲名（左侧弹性） + 三态音源切换胶囊（右侧紧凑）
            val headRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleTv.apply {
                isClickable = true
                setOnClickListener { onOpenMusic() }
            }
            headRow.addView(titleTv, LayoutParams(0, -2, 1f).apply { rightMargin = oemDpInt(ctx, 12) })

            val pillGap = oemDpInt(ctx, 8)
            val sourceGroup = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(pillCar, LayoutParams(-2, -2))
                addView(pillBt, LayoutParams(-2, -2).apply { leftMargin = pillGap })
                // 用细分隔线与宽安全间距隔离 CarPlay 外部投屏入口，防止点按蓝牙时误触跳屏
                addView(
                    carPlayDivider,
                    LayoutParams(oemDpInt(ctx, 1).coerceAtLeast(1), oemDpInt(ctx, 18)).apply {
                        leftMargin = oemDpInt(ctx, 12)
                        rightMargin = oemDpInt(ctx, 12)
                    },
                )
                addView(pillCarPlay, LayoutParams(-2, -2))
            }
            headRow.addView(sourceGroup, LayoutParams(-2, -2))

            metaCol.addView(headRow, LayoutParams(-1, -2))
            artistTv.apply {
                isClickable = true
                setOnClickListener { onOpenMusic() }
            }
            metaCol.addView(artistTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 6) })

            topRow.addView(
                metaCol,
                LayoutParams(0, -2, 1f).apply {
                    leftMargin = oemDpInt(ctx, 16)
                },
            )
            addView(topRow, LayoutParams(-1, -2))

            val progressRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            progressRow.addView(posTv, LayoutParams(-2, -2))
            progressRow.addView(
                progressBar,
                LayoutParams(0, oemDpInt(ctx, 7), 1f).apply {
                    leftMargin = oemDpInt(ctx, 12)
                    rightMargin = oemDpInt(ctx, 12)
                },
            )
            progressRow.addView(durTv, LayoutParams(-2, -2))
            addView(progressRow, LayoutParams(-1, oemDpInt(ctx, 26)).apply { topMargin = oemDpInt(ctx, 10) })

            val ctrlRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconSz = oemDpInt(ctx, 22)
            val gap = oemDpInt(ctx, 10)

            favBtn.apply {
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onFavoriteToggle() }
                addView(favIcon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            }
            prevBtn.apply {
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onPrev() }
                addView(prevIcon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            }
            playBtn.apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onPlayPause() }
                addView(playIcon, LayoutParams(iconSz, iconSz))
                addView(playLabelTv, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 8) })
            }
            nextBtn.apply {
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onNext() }
                addView(nextIcon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            }

            ctrlRow.addView(favBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.8f))
            ctrlRow.addView(prevBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
            ctrlRow.addView(playBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.8f).apply { leftMargin = gap })
            ctrlRow.addView(nextBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
            addView(ctrlRow, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 10) })
        }

        private fun handleCarPlayTap() {
            if (carPlayArmed) {
                disarmCarPlay()
                onSelectAudioSource(AudioSourceSlot.CARPLAY)
                return
            }
            carPlayArmed = true
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            applySourcePillStyles(lastPalette)
            onCarPlayArmPrompt()
            removeCallbacks(disarmCarPlayRunnable)
            postDelayed(disarmCarPlayRunnable, 3_000L)
        }

        private fun disarmCarPlay() {
            removeCallbacks(disarmCarPlayRunnable)
            if (!carPlayArmed) return
            carPlayArmed = false
            applySourcePillStyles(lastPalette)
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(disarmCarPlayRunnable)
            carPlayArmed = false
            super.onDetachedFromWindow()
        }

        private fun sourcePillView(ctx: Context, label: String, onClick: () -> Unit): TextView =
            oemText(ctx, label, 16f, bold = true).apply {
                maxLines = 1
                gravity = Gravity.CENTER
                setPadding(oemDpInt(ctx, 13), oemDpInt(ctx, 7), oemDpInt(ctx, 13), oemDpInt(ctx, 7))
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onClick() }
            }

        private fun resolveCarSourceLabel(): String {
            val id = prefs.defaultMusicSource.ifBlank { prefs.musicSource }
            return when (id) {
                "netease" -> "网易云"
                "kuwo" -> "酷我"
                "soda" -> "汽水"
                "jimu" -> "积木"
                else -> "QQ音乐"
            }
        }

        fun setSelectedSlot(slot: AudioSourceSlot, carLabel: String? = null) {
            selectedSlot = slot
            if (!carLabel.isNullOrBlank()) carSourceLabel = carLabel
            if (slot != AudioSourceSlot.CARPLAY) disarmCarPlay()
            pillCar.text = carSourceLabel
            applySourcePillStyles(lastPalette)
        }

        private fun applySourcePillStyles(p: OemGlassPalette) {
            val r = oemDp(context, if (p.isMuse) 999 else 8)
            fun style(tv: TextView, active: Boolean) {
                if (active) {
                    tv.background = oemPillBg(p.accent, r)
                    tv.setTextColor(p.accentInk)
                } else {
                    tv.background = oemCardBg(context, p.softBg, p.border, r)
                    tv.setTextColor(p.textSub)
                }
            }
            pillCar.text = carSourceLabel
            style(pillCar, selectedSlot == AudioSourceSlot.CAR)
            style(pillBt, selectedSlot == AudioSourceSlot.BLUETOOTH)
            carPlayDivider.setBackgroundColor(p.divider)
            if (carPlayArmed) {
                pillCarPlay.text = "再点确认"
                pillCarPlay.background = oemCardBg(context, p.accentSoft, p.accent, r)
                pillCarPlay.setTextColor(p.accent)
            } else {
                pillCarPlay.text = "CarPlay"
                style(pillCarPlay, selectedSlot == AudioSourceSlot.CARPLAY)
            }
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            val tileRadius = oemDp(context, p.buttonRadiusDp)
            background = oemSurfaceBg(context, p)
            coverFrame.background = oemCardBg(context, p.softBg, p.border, oemDp(context, p.tileRadiusDp))
            coverPlaceholder.setColor(p.accent)
            titleTv.setTextColor(p.textMain)
            artistTv.setTextColor(p.textSub)
            progressBar.setColors(p.divider, p.accent)
            posTv.setTextColor(p.textSub)
            durTv.setTextColor(p.textSub)
            prevBtn.background = oemCardBg(context, p.softBg, p.border, tileRadius)
            nextBtn.background = oemCardBg(context, p.softBg, p.border, tileRadius)
            prevIcon.setColor(p.textMain)
            nextIcon.setColor(p.textMain)
            playBtn.background = oemPillBg(p.accent, tileRadius)
            playIcon.setColor(p.accentInk)
            playLabelTv.setTextColor(p.accentInk)
            applySourcePillStyles(p)
            applyFavoriteStyle(lastFav == true, p)
        }

        private fun applyFavoriteStyle(favorited: Boolean, p: OemGlassPalette) {
            val tileRadius = oemDp(context, p.buttonRadiusDp)
            if (favorited) {
                favBtn.background = oemCardBg(context, p.dangerSoft, p.dangerBorder, tileRadius)
                favIcon.setIcon(OemIcon.HEART_FILLED)
                favIcon.setColor(p.danger)
            } else {
                favBtn.background = oemCardBg(context, p.softBg, p.border, tileRadius)
                favIcon.setIcon(OemIcon.HEART)
                favIcon.setColor(p.textSub)
            }
        }

        fun bindFavorite(favorite: MediaActions.FavoriteState) {
            val fav = favorite.isFavorited
            if (lastFav == fav) return
            lastFav = fav
            applyFavoriteStyle(fav, lastPalette)
        }

        fun bind(track: TrackInfo?) {
            // 非出声态下，槽位高亮严格对齐 prefs.musicSource（避免后台暂停的 QQ 音乐把刚选中的「蓝牙」胶囊顶回「QQ音乐」）
            val prefSlot = if (prefs.musicSource == MediaSources.BLUETOOTH_ID) {
                AudioSourceSlot.BLUETOOTH
            } else {
                AudioSourceSlot.CAR
            }
            if ((track == null || !track.playing) && selectedSlot != AudioSourceSlot.CARPLAY && selectedSlot != prefSlot) {
                selectedSlot = prefSlot
                applySourcePillStyles(lastPalette)
            }

            // 当选定蓝牙音源但传入的是已暂停的非蓝牙后台曲目时，优先展示上次记忆的蓝牙曲目或蓝牙待机提示，绝不串显车机暂停歌名
            val effectiveTrack: TrackInfo? = if (
                selectedSlot == AudioSourceSlot.BLUETOOTH &&
                track != null &&
                !track.playing &&
                track.pkg != "com.android.bluetooth"
            ) {
                com.cardesk.launcher.core.media.MusicController.get().restoredTrack?.takeIf { it.pkg == "com.android.bluetooth" }
            } else {
                track
            }

            val rawTitle = effectiveTrack?.title?.trim().orEmpty()
            val resolvedTitle = when {
                effectiveTrack == null -> ""
                !MediaText.isPlaceholderTrackTitle(rawTitle) -> rawTitle
                effectiveTrack.playerCurrentLine.isNotBlank() && !MediaText.isPlaceholderTrackTitle(effectiveTrack.playerCurrentLine) ->
                    effectiveTrack.playerCurrentLine.trim()
                effectiveTrack.album.isNotBlank() && !MediaText.isPlaceholderTrackTitle(effectiveTrack.album) -> effectiveTrack.album.trim()
                effectiveTrack.artist.isNotBlank() && !MediaText.isPlaceholderTrackTitle(effectiveTrack.artist) -> effectiveTrack.artist.trim()
                else -> ""
            }
            val valid = effectiveTrack != null && (resolvedTitle.isNotBlank() || effectiveTrack.playing)
            val title = when {
                resolvedTitle.isNotBlank() -> resolvedTitle
                valid -> MediaSources.labelForPackage(effectiveTrack!!.pkg)
                selectedSlot == AudioSourceSlot.BLUETOOTH -> "蓝牙音乐"
                else -> "暂无播放"
            }
            val rawArtist = effectiveTrack?.artist?.trim().orEmpty()
            val artist = if (valid) {
                rawArtist.takeIf { it.isNotBlank() && !MediaText.isPlaceholderTrackTitle(it) } ?: "未知歌手"
            } else if (selectedSlot == AudioSourceSlot.BLUETOOTH) {
                "点击播放或从手机起播"
            } else {
                "点击打开音乐或点右上切换音源"
            }
            val playing = valid && effectiveTrack!!.playing

            // 仅当某路音源真正进入 playing == true 出声状态（且未被手动切源压制）时，才自动翻转胶囊高亮
            if (playing) {
                val pkg = effectiveTrack!!.pkg
                val inferredSlot = when {
                    pkg == "com.android.bluetooth" -> AudioSourceSlot.BLUETOOTH
                    pkg == EASYPLAY_PKG -> AudioSourceSlot.CARPLAY
                    else -> AudioSourceSlot.CAR
                }
                if (inferredSlot == AudioSourceSlot.CAR) {
                    val label = shortCarLabelForPkg(pkg)
                    if (label != null && label != carSourceLabel) {
                        carSourceLabel = label
                    }
                }
                if (inferredSlot != selectedSlot) {
                    selectedSlot = inferredSlot
                    applySourcePillStyles(lastPalette)
                } else {
                    pillCar.text = carSourceLabel
                }
            } else {
                carSourceLabel = resolveCarSourceLabel()
                pillCar.text = carSourceLabel
            }

            if (title != lastTitle) {
                lastTitle = title
                titleTv.text = title
            }
            if (artist != lastArtist) {
                lastArtist = artist
                artistTv.text = artist
            }
            if (playing != lastPlaying) {
                lastPlaying = playing
                playIcon.setIcon(if (playing) OemIcon.PAUSE else OemIcon.PLAY)
                playLabelTv.text = if (playing) "暂停" else "播放"
            }

            val art = if (valid) effectiveTrack!!.artwork?.takeIf { !it.isRecycled } else null
            if (art !== lastArtworkRef) {
                lastArtworkRef = art
                if (art != null) {
                    coverImage.setImageBitmap(art)
                    coverImage.visibility = View.VISIBLE
                    coverPlaceholder.visibility = View.GONE
                } else {
                    coverImage.setImageDrawable(null)
                    coverImage.visibility = View.GONE
                    coverPlaceholder.visibility = View.VISIBLE
                }
            }

            val durMs = if (valid) effectiveTrack!!.durationMs.coerceAtLeast(0L) else 0L
            val posMs = if (valid) effectiveTrack!!.positionMs.coerceIn(0L, durMs.coerceAtLeast(0L)) else 0L
            val prog = if (durMs > 0L) ((posMs * 1000L) / durMs).toInt().coerceIn(0, 1000) else 0
            progressBar.progress = prog

            val posSec = posMs / 1000L
            val durSec = durMs / 1000L
            if (posSec != lastPosSec) {
                lastPosSec = posSec
                posTv.text = formatTime(posSec)
            }
            if (durSec != lastDurSec) {
                lastDurSec = durSec
                durTv.text = formatTime(durSec)
            }
        }

        private fun shortCarLabelForPkg(pkg: String): String? = when (pkg) {
            "com.tencent.qqmusiccar" -> "QQ音乐"
            "com.netease.cloudmusic.iot" -> "网易云"
            "cn.kuwo.kwmusiccar", "cn.kuwo.kwmusiccarclone" -> "酷我"
            "com.luna.music.car" -> "汽水"
            else -> null
        }

        private fun formatTime(sec: Long): String {
            val s = sec.coerceAtLeast(0L)
            return "%02d:%02d".format(s / 60L, s % 60L)
        }
    }

    // =========================================================================
    // 3. 右侧快捷应用卡片（权重 1 · 纯文字标题无计数角标 · 1×4 应用直达，长按编辑）
    // =========================================================================

    private inner class CompactQuickAppsMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val titleTv = oemText(ctx, "快捷应用", 21f, bold = true)
        private val appsRow = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var lastSlots: List<String> = emptyList()

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 18)
            val padV = oemDpInt(ctx, 14)
            setPadding(padH, padV, padH, padV)

            isLongClickable = true
            setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onEditQuickApps()
                true
            }

            titleTv.setOnLongClickListener {
                performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onEditQuickApps()
                true
            }
            addView(titleTv, LayoutParams(-1, -2))
            addView(appsRow, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 12) })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            background = oemSurfaceBg(context, p)
            titleTv.setTextColor(p.textMain)
            refreshApps(force = true)
        }

        fun refreshApps(force: Boolean) {
            val slots = resolveSlots()
            if (!force && slots == lastSlots && appsRow.childCount == slots.size) return
            lastSlots = slots
            appsRow.removeAllViews()

            val p = lastPalette
            val pm = context.packageManager
            val gap = oemDpInt(context, 8)
            val iconSz = oemDpInt(context, 62)
            val iconInnerPad = oemDpInt(context, 6)
            val tileBg = if (night) 0x22FFFFFF else 0x100F172A

            slots.forEachIndexed { idx, pkg ->
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isLongClickable = true
                    oemAttachTactilePress(this)
                    setOnLongClickListener {
                        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onEditQuickApps()
                        true
                    }
                }
                val iconR = oemDp(context, p.buttonRadiusDp)
                if (pkg.isNotEmpty()) {
                    cell.setOnClickListener { onLaunchApp(pkg) }
                    if (SceneQuickApps.isVirtualShortcut(pkg)) {
                        val iconFrame = FrameLayout(context).apply {
                            background = oemCardBg(context, p.softBg, p.border, iconR)
                            addView(
                                oemText(context, "BT", 22f, bold = true).apply {
                                    setTextColor(p.accent)
                                    gravity = Gravity.CENTER
                                },
                                FrameLayout.LayoutParams(-1, -1),
                            )
                        }
                        val nameTv = oemText(context, SceneQuickApps.virtualLabel(pkg), 17f, bold = false).apply {
                            setTextColor(p.textMain)
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        cell.addView(iconFrame, LayoutParams(iconSz, iconSz))
                        cell.addView(nameTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 8) })
                    } else {
                        val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                        val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                        val label = runCatching { appInfo?.let { pm.getApplicationLabel(it).toString() } }
                            .getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }

                        val iconFrame = FrameLayout(context).apply {
                            background = oemPillBg(tileBg, iconR)
                            clipToOutline = true
                            setPadding(iconInnerPad, iconInnerPad, iconInnerPad, iconInnerPad)
                            addView(
                                ImageView(context).apply {
                                    setImageDrawable(icon)
                                    scaleType = ImageView.ScaleType.FIT_CENTER
                                },
                                FrameLayout.LayoutParams(-1, -1),
                            )
                        }
                        val nameTv = oemText(context, label, 17f, bold = false).apply {
                            setTextColor(p.textMain)
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        }
                        cell.addView(iconFrame, LayoutParams(iconSz, iconSz))
                        cell.addView(nameTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 8) })
                    }
                } else {
                    cell.setOnClickListener { onEditQuickApps() }
                    val dashed = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(0x00000000)
                        cornerRadius = iconR
                        setStroke(
                            oemDpInt(context, 1).coerceAtLeast(1),
                            p.border,
                            oemDp(context, 6),
                            oemDp(context, 4),
                        )
                    }
                    val plusFrame = FrameLayout(context).apply {
                        background = dashed
                        addView(
                            oemText(context, "+", 24f, bold = false).apply {
                                setTextColor(p.textSub)
                                gravity = Gravity.CENTER
                            },
                            FrameLayout.LayoutParams(-1, -1),
                        )
                    }
                    val addTv = oemText(context, "添加", 17f, bold = false).apply {
                        setTextColor(p.textSub)
                        gravity = Gravity.CENTER
                        maxLines = 1
                    }
                    cell.addView(plusFrame, LayoutParams(iconSz, iconSz))
                    cell.addView(addTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 8) })
                }

                appsRow.addView(
                    cell,
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (idx > 0) leftMargin = gap
                    },
                )
            }
        }

        private fun resolveSlots(): List<String> {
            val store = SceneQuickApps.PrefsStore(prefs)
            if (store.isConfigured()) {
                val pm = context.packageManager
                return SceneQuickApps.normalize(store.load()).map { pkg ->
                    when {
                        pkg.isEmpty() -> ""
                        SceneQuickApps.isVirtualShortcut(pkg) -> pkg
                        pm.getLaunchIntentForPackage(pkg) != null -> pkg
                        else -> ""
                    }
                }
            }
            val defaults = resolveDefaultApps(context, SceneQuickApps.SLOTS)
            return List(SceneQuickApps.SLOTS) { i -> defaults.getOrElse(i) { "" } }
        }
    }

    companion object {
        const val EASYPLAY_PKG = "com.shihab.diplay.legacy"

        /**
         * 解析未自定义时的默认快捷应用（4 槽位：高德地图、QQ音乐/音乐、EasyPlay、蓝牙设置），
         * 供桌面卡片与编辑弹窗共用（所见即所得）。
         */
        fun resolveDefaultApps(context: Context, limit: Int = SceneQuickApps.SLOTS): List<String> {
            val pm = context.packageManager
            val result = ArrayList<String>(limit)
            fun tryPickFirst(vararg candidates: String) {
                if (result.size >= limit) return
                for (pkg in candidates) {
                    if (pkg in result) return
                    if (SceneQuickApps.isVirtualShortcut(pkg) || pm.getLaunchIntentForPackage(pkg) != null) {
                        result.add(pkg)
                        return
                    }
                }
            }

            // 1. 高德地图
            tryPickFirst("com.autonavi.amapauto", "com.autonavi.amapautp.yh", "com.autonavi.amapautolite")
            // 2. 车机音乐（优先 QQ音乐 → 网易云）
            tryPickFirst("com.tencent.qqmusiccar", "com.netease.cloudmusic.iot")
            // 3. EasyPlay（CarPlay 投屏）
            tryPickFirst(EASYPLAY_PKG)
            // 4. 蓝牙设置（虚拟快捷入口）
            tryPickFirst(SceneQuickApps.SHORTCUT_BLUETOOTH)

            // 兜底补齐
            val extras = listOf(
                "com.ximalaya.ting.android.car",
                "com.ecarx.mycar",
                "com.ecarx.settings",
            )
            for (pkg in extras) {
                if (result.size >= limit) break
                if (pkg !in result && pm.getLaunchIntentForPackage(pkg) != null) {
                    result.add(pkg)
                }
            }
            return result.take(limit)
        }
    }
}
