package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickApps
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.vehicle.HvacIds
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.VehicleController
import com.cardesk.launcher.vehicle.VehicleInfo
import kotlin.math.roundToInt

/**
 * 桌面歌词页（-1 页）底部 4 张均匀铺开的紧凑磨砂玻璃小卡片：
 * 1. 媒体播放（封面、歌名/歌手、音源、进度条、切歌/播放控制）
 * 2. 快捷车控（主驾加热/通风 + 3 颗 LED 档位点、A/C 制冷、前除霜）
 * 3. 续航与车况（续航里程、油量进度条、胎压摘要、四门状态，点击进车辆详情页）
 * 4. 快捷应用（1×4 常用应用图标直达，支持长按自定义）
 *
 * 独立原生 View 树承载，与 [com.cardesk.launcher.ui.pages.ScenePage] 的 60fps 歌词画布完全解耦，
 * 避免歌词逐帧重绘拖累底部卡片；同时全部字段做脏检查，零多余监听/定时器。
 */
class OemLyricBottomCardsRow(
    context: Context,
    initialNight: Boolean,
    private val onPlayPause: () -> Unit,
    private val onPrev: () -> Unit,
    private val onNext: () -> Unit,
    private val onFavoriteToggle: () -> Unit,
    private val onOpenMusic: () -> Unit,
    private val onOpenVehicleDetail: () -> Unit,
    private val onLaunchApp: (String) -> Unit,
    private val onEditQuickApps: () -> Unit,
    private val onEditQuickControls: () -> Unit,
) : LinearLayout(context) {

    private var night: Boolean = initialNight
    private val mediaCard: CompactMediaMiniCard
    private val controlCard: CompactQuickControlMiniCard
    private val rangeCard: CompactRangeStatusMiniCard
    private val appsCard: CompactQuickAppsMiniCard
    private var lastMarginKey: String = ""

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false

        val gap = oemDpInt(context, 14)

        mediaCard = CompactMediaMiniCard(context)
        controlCard = CompactQuickControlMiniCard(context)
        rangeCard = CompactRangeStatusMiniCard(context)
        appsCard = CompactQuickAppsMiniCard(context)

        addView(mediaCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(controlCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
        addView(rangeCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
        addView(appsCard, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })

        applyTheme(night, force = true)
        appsCard.refreshApps(force = true)
    }

    /** 根据宿主尺寸动态适配 820A（host 1920×904）与 E03（host 1830×1080，含底栏+页码点）边距。 */
    fun updateHostMargins(hostW: Int, hostH: Int, winW: Int) {
        if (hostW <= 0 || hostH <= 0) return
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        // E03 整页宿主高 ~1080（包含 137px Dock + 页码指示点），820A 宿主高 ~904（已在 Dock 上方）
        val isFullHeightHost = hostH > 960
        val bottomMargin = oemDpInt(context, if (isFullHeightHost) 184 else 22)
        // E03 CellLayout 左右已自带 ~45px 留白；820A 宿主铺满 1920px 宽，需要 42px 左右留白与左上角导航卡对齐
        val isFullWidthHost = winW <= 0 || hostW >= (winW * 0.96f).toInt()
        val horizMargin = oemDpInt(context, if (isFullWidthHost) 42 else 2)
        val wantH = oemDpInt(context, 188)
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
        if (!force && night == isNight) return
        night = isNight
        val p = OemGlassPalette.of(isNight)
        mediaCard.applyPalette(p)
        controlCard.applyPalette(p)
        rangeCard.applyPalette(p)
        appsCard.applyPalette(p)
    }

    fun bindTrack(track: TrackInfo?) {
        mediaCard.bind(track)
    }

    fun bindFavorite(favorite: MediaActions.FavoriteState) {
        mediaCard.bindFavorite(favorite)
    }

    fun bindHvac(state: HvacState) {
        controlCard.bind(state)
    }

    fun bindVehicleInfo(info: VehicleInfo) {
        rangeCard.bind(info)
    }

    fun refreshApps() {
        appsCard.refreshApps(force = false)
    }

    // =========================================================================
    // 1. 媒体播放迷你卡片（左大封面 + 行内进度条 + 底部全宽 4 键磨砂控制坞）
    // =========================================================================

    private inner class CompactMediaMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val coverFrame = FrameLayout(ctx)
        private val coverPlaceholder = OemIconView(ctx, OemIcon.DISC)
        private val coverImage = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
        }
        private val sourcePill = oemText(ctx, "音乐", 11f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 3), oemDpInt(ctx, 8), oemDpInt(ctx, 3))
        }
        private val eqBars = OemEqBarsView(ctx)
        private val titleTv = oemText(ctx, "暂无播放", 18f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val artistTv = oemText(ctx, "点击打开音乐应用", 13f, bold = false).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val progressBar = OemPillProgressBar(ctx).apply { max = 1000 }
        private val posTv = oemText(ctx, "00:00", 11f, bold = false)
        private val durTv = oemText(ctx, "00:00", 11f, bold = false)

        private val favBtn = FrameLayout(ctx)
        private val favIcon = OemIconView(ctx, OemIcon.HEART)
        private val prevBtn = FrameLayout(ctx)
        private val prevIcon = OemIconView(ctx, OemIcon.PREV)
        private val playBtn = LinearLayout(ctx)
        private val playIcon = OemIconView(ctx, OemIcon.PLAY)
        private val playLabelTv = oemText(ctx, "播放", 14f, bold = true).apply {
            maxLines = 1
        }
        private val nextBtn = FrameLayout(ctx)
        private val nextIcon = OemIconView(ctx, OemIcon.NEXT)

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var lastTitle: String? = null
        private var lastArtist: String? = null
        private var lastSource: String? = null
        private var lastPlaying: Boolean? = null
        private var lastArtworkRef: Bitmap? = null
        private var lastPosSec: Long = -1L
        private var lastDurSec: Long = -1L
        private var lastFav: Boolean? = null

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 16)
            val padV = oemDpInt(ctx, 12)
            setPadding(padH, padV, padH, padV)

            // 上部：左侧 72×72 大封面 + 右侧（音源+律动条 / 歌名 / 歌手）
            val topRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener { onOpenMusic() }
            }
            val coverSz = oemDpInt(ctx, 72)
            coverFrame.apply {
                clipToOutline = true
                addView(
                    coverPlaceholder,
                    FrameLayout.LayoutParams(oemDpInt(ctx, 30), oemDpInt(ctx, 30), Gravity.CENTER),
                )
                addView(coverImage, FrameLayout.LayoutParams(-1, -1))
            }
            topRow.addView(coverFrame, LayoutParams(coverSz, coverSz))

            val metaCol = LinearLayout(ctx).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val badgeRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            badgeRow.addView(sourcePill, LayoutParams(-2, -2))
            badgeRow.addView(View(ctx), LayoutParams(0, 1, 1f))
            badgeRow.addView(eqBars, LayoutParams(oemDpInt(ctx, 16), oemDpInt(ctx, 12)))
            metaCol.addView(badgeRow, LayoutParams(-1, -2))
            metaCol.addView(titleTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 5) })
            metaCol.addView(artistTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 2) })
            topRow.addView(
                metaCol,
                LayoutParams(0, -2, 1f).apply {
                    leftMargin = oemDpInt(ctx, 14)
                },
            )
            addView(topRow, LayoutParams(-1, -2))

            // 中部：行内时间 + 胶囊进度条（03:21 ━━━━ 06:36）
            val progressRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            progressRow.addView(posTv, LayoutParams(-2, -2))
            progressRow.addView(
                progressBar,
                LayoutParams(0, oemDpInt(ctx, 6), 1f).apply {
                    leftMargin = oemDpInt(ctx, 8)
                    rightMargin = oemDpInt(ctx, 8)
                },
            )
            progressRow.addView(durTv, LayoutParams(-2, -2))
            addView(progressRow, LayoutParams(-1, oemDpInt(ctx, 18)).apply { topMargin = oemDpInt(ctx, 10) })

            // 底部：全宽 4 键磨砂控制坞（与右侧快捷车控/续航卡底边视觉重心对齐）
            val ctrlRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconSz = oemDpInt(ctx, 18)
            val gap = oemDpInt(ctx, 8)

            favBtn.apply {
                isClickable = true
                setOnClickListener { onFavoriteToggle() }
                addView(favIcon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            }
            prevBtn.apply {
                isClickable = true
                setOnClickListener { onPrev() }
                addView(prevIcon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            }
            playBtn.apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener { onPlayPause() }
                addView(playIcon, LayoutParams(iconSz, iconSz))
                addView(playLabelTv, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(ctx, 6) })
            }
            nextBtn.apply {
                isClickable = true
                setOnClickListener { onNext() }
                addView(nextIcon, FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER))
            }

            ctrlRow.addView(favBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 0.85f))
            ctrlRow.addView(prevBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
            ctrlRow.addView(playBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1.65f).apply { leftMargin = gap })
            ctrlRow.addView(nextBtn, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { leftMargin = gap })
            addView(ctrlRow, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 10) })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            val tileRadius = oemDp(context, 12)
            background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
            coverFrame.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 14))
            coverPlaceholder.setColor(p.accent)
            titleTv.setTextColor(p.textMain)
            artistTv.setTextColor(p.textSub)
            sourcePill.setTextColor(p.accent)
            sourcePill.background = oemPillBg(p.accentSoft, oemDp(context, 10))
            eqBars.setState(lastPlaying == true, if (lastPlaying == true) p.accent else p.textSub)
            progressBar.setColors(p.divider, p.accent)
            posTv.setTextColor(p.textSub)
            durTv.setTextColor(p.textSub)
            prevBtn.background = oemCardBg(context, p.softBg, p.border, tileRadius)
            nextBtn.background = oemCardBg(context, p.softBg, p.border, tileRadius)
            prevIcon.setColor(p.textMain)
            nextIcon.setColor(p.textMain)
            playBtn.background = oemPillBg(p.accent, tileRadius)
            playIcon.setColor(0xFFFFFFFF.toInt())
            playLabelTv.setTextColor(0xFFFFFFFF.toInt())
            applyFavoriteStyle(lastFav == true, p)
        }

        private fun applyFavoriteStyle(favorited: Boolean, p: OemGlassPalette) {
            val tileRadius = oemDp(context, 12)
            if (favorited) {
                favBtn.background = oemCardBg(
                    context,
                    (p.danger and 0x00FFFFFF) or 0x22000000,
                    (p.danger and 0x00FFFFFF) or 0x99000000.toInt(),
                    tileRadius,
                )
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
            val valid = track != null && track.title.isNotBlank()
            val title = if (valid) track!!.title else "暂无播放"
            val artist = if (valid) track!!.artist.ifBlank { "未知歌手" } else "点击打开音乐应用"
            val source = if (valid) MediaSources.labelForPackage(track!!.pkg) else "音乐"
            val playing = valid && track!!.playing

            if (title != lastTitle) {
                lastTitle = title
                titleTv.text = title
            }
            if (artist != lastArtist) {
                lastArtist = artist
                artistTv.text = artist
            }
            if (source != lastSource) {
                lastSource = source
                sourcePill.text = source
            }
            if (playing != lastPlaying) {
                lastPlaying = playing
                playIcon.setIcon(if (playing) OemIcon.PAUSE else OemIcon.PLAY)
                playLabelTv.text = if (playing) "暂停" else "播放"
                eqBars.setState(playing, if (playing) lastPalette.accent else lastPalette.textSub)
            }

            val art = if (valid) track!!.artwork?.takeIf { !it.isRecycled } else null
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

            val durMs = if (valid) track!!.durationMs.coerceAtLeast(0L) else 0L
            val posMs = if (valid) track!!.positionMs.coerceIn(0L, durMs.coerceAtLeast(0L)) else 0L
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

        private fun formatTime(sec: Long): String {
            val s = sec.coerceAtLeast(0L)
            val m = s / 60L
            val r = s % 60L
            return "%02d:%02d".format(m, r)
        }
    }

    // =========================================================================
    // 2. 快捷车控迷你卡片（2×2 磁贴：主驾加热 / 主驾通风 / A/C 制冷 / 前除霜）
    // =========================================================================

    private inner class CompactQuickControlMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val headerBadge = OemHeaderBadge(ctx, OemIcon.CAR, sizeDp = 26, iconDp = 15)
        private val titleTv = oemText(ctx, "快捷车控", 17f, bold = true)
        private val hvacPill = oemText(ctx, "空调已关", 12f, bold = true).apply {
            maxLines = 1
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 3), oemDpInt(ctx, 8), oemDpInt(ctx, 3))
        }

        private val heatTile = MiniSeatTile(ctx, OemIcon.SEAT_HEAT, "主驾加热", isHeat = true) {
            VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, true)
        }
        private val ventTile = MiniSeatTile(ctx, OemIcon.SEAT_VENT, "主驾通风", isHeat = false) {
            VehicleController.cycleSeat(HvacIds.ZONE_DRIVER, false)
        }
        private val acTile = MiniToggleTile(ctx, OemIcon.SNOWFLAKE, "A/C 制冷", isWarm = false) {
            VehicleController.toggleAc()
        }
        private val defrostTile = MiniToggleTile(ctx, OemIcon.DEFROST_FRONT, "前除霜", isWarm = true) {
            VehicleController.toggleDefrostFront()
        }

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var lastState: HvacState = HvacState()
        private var lastHvacText: String? = null
        private var lastHvacOn: Boolean? = null

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 16)
            val padV = oemDpInt(ctx, 12)
            setPadding(padH, padV, padH, padV)
            setOnLongClickListener {
                onEditQuickControls()
                true
            }

            val header = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(headerBadge)
            header.addView(titleTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 8) })
            header.addView(hvacPill, LayoutParams(-2, -2))
            addView(header, LayoutParams(-1, -2))

            val gap = oemDpInt(ctx, 8)
            val row1 = LinearLayout(ctx).apply { orientation = HORIZONTAL }
            row1.addView(heatTile, LayoutParams(0, -1, 1f))
            row1.addView(ventTile, LayoutParams(0, -1, 1f).apply { leftMargin = gap })
            addView(row1, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 10) })

            val row2 = LinearLayout(ctx).apply { orientation = HORIZONTAL }
            row2.addView(acTile, LayoutParams(0, -1, 1f))
            row2.addView(defrostTile, LayoutParams(0, -1, 1f).apply { leftMargin = gap })
            addView(row2, LayoutParams(-1, 0, 1f).apply { topMargin = gap })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
            headerBadge.applyPalette(p)
            titleTv.setTextColor(p.textMain)
            lastHvacOn = null
            bind(lastState, force = true)
        }

        fun bind(state: HvacState, force: Boolean = false) {
            lastState = state
            val p = lastPalette
            val hvacOn = state.power
            val hvacLabel = if (hvacOn) {
                val t = if (state.tempDriver in 15f..35f) "%.1f°".format(state.tempDriver) else "已开启"
                val tag = when {
                    state.auto -> " AUTO"
                    state.ac -> " A/C"
                    else -> ""
                }
                "$t$tag"
            } else {
                "空调已关"
            }
            if (force || hvacLabel != lastHvacText) {
                lastHvacText = hvacLabel
                hvacPill.text = hvacLabel
            }
            if (force || hvacOn != lastHvacOn) {
                lastHvacOn = hvacOn
                if (hvacOn) {
                    hvacPill.setTextColor(p.accent)
                    hvacPill.background = oemPillBg(p.accentSoft, oemDp(context, 10))
                } else {
                    hvacPill.setTextColor(p.textSub)
                    hvacPill.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
                }
            }
            heatTile.bind(state.seatHeatDriver, p, force)
            ventTile.bind(state.seatVentDriver, p, force)
            acTile.bind(state.ac, p, force)
            defrostTile.bind(state.defrostFront, p, force)
        }
    }

    private inner class MiniSeatTile(
        ctx: Context,
        icon: OemIcon,
        label: String,
        private val isHeat: Boolean,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val labelTv = oemText(ctx, label, 14f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val dotsView = OemSeatDotsView(ctx)
        private var lastLevel: Int = -1

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = oemDpInt(ctx, 10)
            val padV = oemDpInt(ctx, 6)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            setOnClickListener { onClick() }
            setOnLongClickListener {
                onEditQuickControls()
                true
            }
            val iSz = oemDpInt(ctx, 20)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(
                labelTv,
                LayoutParams(0, -2, 1f).apply {
                    leftMargin = oemDpInt(ctx, 6)
                    rightMargin = oemDpInt(ctx, 4)
                },
            )
            addView(dotsView, LayoutParams(oemDpInt(ctx, 30), oemDpInt(ctx, 10)))
        }

        fun bind(level: Int, p: OemGlassPalette, force: Boolean) {
            val clamped = level.coerceIn(0, 3)
            if (!force && clamped == lastLevel) return
            lastLevel = clamped
            val active = clamped > 0
            val accent = if (isHeat) p.warm else p.cool
            val soft = if (isHeat) p.warmSoft else p.coolSoft
            val border = if (isHeat) p.warmBorder else p.coolBorder
            if (active) {
                background = oemCardBg(context, soft, border, oemDp(context, 12))
                iconView.setColor(accent)
                labelTv.setTextColor(accent)
                dotsView.setState(clamped, accent, (accent and 0x00FFFFFF) or 0x40000000)
            } else {
                background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
                iconView.setColor(p.textSub)
                labelTv.setTextColor(p.textMain)
                dotsView.setState(0, p.textSub, (p.textSub and 0x00FFFFFF) or 0x35000000)
            }
        }
    }

    private inner class MiniToggleTile(
        ctx: Context,
        icon: OemIcon,
        label: String,
        private val isWarm: Boolean,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val iconView = OemIconView(ctx, icon)
        private val labelTv = oemText(ctx, label, 14f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private var lastActive: Boolean? = null

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = oemDpInt(ctx, 10)
            val padV = oemDpInt(ctx, 6)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            setOnClickListener { onClick() }
            setOnLongClickListener {
                onEditQuickControls()
                true
            }
            val iSz = oemDpInt(ctx, 20)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(labelTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 7) })
        }

        fun bind(active: Boolean, p: OemGlassPalette, force: Boolean) {
            if (!force && lastActive == active) return
            lastActive = active
            if (active) {
                val fg = if (isWarm) p.warm else p.accent
                val bg = if (isWarm) p.warmSoft else p.accentSoft
                val bd = if (isWarm) p.warmBorder else p.accentBorder
                background = oemCardBg(context, bg, bd, oemDp(context, 12))
                iconView.setColor(fg)
                labelTv.setTextColor(fg)
            } else {
                background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
                iconView.setColor(p.textSub)
                labelTv.setTextColor(p.textMain)
            }
        }
    }

    // =========================================================================
    // 3. 续航与车况迷你卡片
    // =========================================================================

    private inner class CompactRangeStatusMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val headerBadge = OemHeaderBadge(ctx, OemIcon.FUEL, sizeDp = 26, iconDp = 15)
        private val titleTv = oemText(ctx, "续航与车况", 17f, bold = true)
        private val statusPill = oemText(ctx, "正常", 12f, bold = true).apply {
            maxLines = 1
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 3), oemDpInt(ctx, 8), oemDpInt(ctx, 3))
        }

        private val rangeNumTv = oemText(ctx, "--", 30f, bold = true)
        private val rangeUnitTv = oemText(ctx, " km", 14f, bold = true)
        private val fuelTv = oemText(ctx, "油量 --%", 13f, bold = true)
        private val fuelBar = OemPillProgressBar(ctx).apply { max = 100 }

        private val tireChip = LinearLayout(ctx)
        private val tireIcon = OemIconView(ctx, OemIcon.TIRE)
        private val tireTv = oemText(ctx, "胎压 --", 12f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        private val doorChip = LinearLayout(ctx)
        private val doorIcon = OemIconView(ctx, OemIcon.CHECK)
        private val doorTv = oemText(ctx, "四门已关", 12f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var lastInfo: VehicleInfo = VehicleInfo()
        private var lastRenderKey: String = ""

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 16)
            val padV = oemDpInt(ctx, 12)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            setOnClickListener { onOpenVehicleDetail() }

            val header = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(headerBadge)
            header.addView(titleTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 8) })
            header.addView(statusPill, LayoutParams(-2, -2))
            addView(header, LayoutParams(-1, -2))

            // 续航数值 + 油量百分比
            val rangeRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.BOTTOM
            }
            rangeRow.addView(rangeNumTv, LayoutParams(-2, -2))
            rangeRow.addView(
                rangeUnitTv,
                LayoutParams(-2, -2).apply { bottomMargin = oemDpInt(ctx, 3) },
            )
            rangeRow.addView(View(ctx), LayoutParams(0, 1, 1f))
            rangeRow.addView(
                fuelTv,
                LayoutParams(-2, -2).apply { bottomMargin = oemDpInt(ctx, 4) },
            )
            addView(rangeRow, LayoutParams(-1, -2).apply { topMargin = oemDpInt(ctx, 8) })

            addView(fuelBar, LayoutParams(-1, oemDpInt(ctx, 6)).apply { topMargin = oemDpInt(ctx, 6) })

            // 底部 2 个紧凑状态胶囊（胎压 + 四门状态）
            val chipsRow = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val iconSz = oemDpInt(ctx, 15)
            val chipPadH = oemDpInt(ctx, 10)
            val chipPadV = oemDpInt(ctx, 6)

            tireChip.apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(chipPadH, chipPadV, chipPadH, chipPadV)
                addView(tireIcon, LayoutParams(iconSz, iconSz))
                addView(tireTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 6) })
            }
            doorChip.apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(chipPadH, chipPadV, chipPadH, chipPadV)
                addView(doorIcon, LayoutParams(iconSz, iconSz))
                addView(doorTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 6) })
            }

            chipsRow.addView(tireChip, LayoutParams(0, -2, 1f))
            chipsRow.addView(
                doorChip,
                LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 8) },
            )
            addView(chipsRow, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 10) })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
            headerBadge.applyPalette(p)
            titleTv.setTextColor(p.textMain)
            rangeNumTv.setTextColor(p.accent)
            rangeUnitTv.setTextColor(p.textSub)
            fuelTv.setTextColor(p.textSub)
            lastRenderKey = ""
            bind(lastInfo)
        }

        fun bind(info: VehicleInfo) {
            lastInfo = info
            val p = lastPalette
            val rangeVal = info.rangeKm.takeIf { it >= 0 }
            val fuelPct = info.fuelPercent?.coerceIn(0, 100)
                ?: rangeVal?.let { ((it / 600f) * 100f).roundToInt().coerceIn(5, 100) }
                ?: 0
            val validTires = info.tires.filter { !it.isNaN() && it > 50f && it < 500f }
            val avgTire = if (validTires.isNotEmpty()) validTires.average().roundToInt() else -1
            val tireWarn = validTires.any { it < 190f || it > 300f }
            val doorsOpen = info.doorsAllClosed == false ||
                info.doorsClosed?.any { it == false } == true ||
                info.trunkClosed == false ||
                info.hoodClosed == false
            val lowFuel = (info.fuelPercent != null && info.fuelPercent <= 15) ||
                (rangeVal != null && rangeVal in 0..50)
            val hasAlert = tireWarn || doorsOpen || lowFuel

            val key = "$rangeVal:$fuelPct:$avgTire:$tireWarn:$doorsOpen:$lowFuel:${info.fuelPercent != null}"
            if (key == lastRenderKey) return
            lastRenderKey = key

            rangeNumTv.text = rangeVal?.toString() ?: "--"
            fuelTv.text = if (info.fuelPercent != null) "油量 ${info.fuelPercent}%" else "估算 ${fuelPct}%"
            val barColor = if (lowFuel) p.warm else p.accent
            fuelBar.setColors(p.divider, barColor)
            fuelBar.progress = fuelPct

            if (hasAlert) {
                statusPill.text = "告警"
                statusPill.setTextColor(p.danger)
                statusPill.background = oemPillBg((p.danger and 0x00FFFFFF) or 0x26000000, oemDp(context, 10))
            } else {
                statusPill.text = "正常"
                statusPill.setTextColor(p.accent)
                statusPill.background = oemPillBg(p.accentSoft, oemDp(context, 10))
            }

            tireTv.text = if (avgTire > 0) "胎压 ${avgTire} kPa" else "胎压 --"
            if (tireWarn) {
                tireChip.background = oemCardBg(
                    context,
                    (p.danger and 0x00FFFFFF) or 0x22000000,
                    (p.danger and 0x00FFFFFF) or 0x99000000.toInt(),
                    oemDp(context, 10),
                )
                tireIcon.setColor(p.danger)
                tireTv.setTextColor(p.danger)
            } else {
                tireChip.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
                tireIcon.setColor(p.accent)
                tireTv.setTextColor(p.textMain)
            }

            if (doorsOpen) {
                doorTv.text = "车门未关"
                doorChip.background = oemCardBg(context, p.warmSoft, p.warmBorder, oemDp(context, 10))
                doorIcon.setColor(p.warm)
                doorTv.setTextColor(p.warm)
            } else {
                doorTv.text = "四门已关"
                doorChip.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
                doorIcon.setColor(p.accent)
                doorTv.setTextColor(p.textMain)
            }
        }
    }

    // =========================================================================
    // 4. 快捷应用迷你卡片（1×4 横向图标直达）
    // =========================================================================

    private inner class CompactQuickAppsMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val headerBadge = OemHeaderBadge(ctx, OemIcon.APPS_GRID, sizeDp = 26, iconDp = 15)
        private val titleTv = oemText(ctx, "快捷应用", 17f, bold = true)
        private val countPill = oemText(ctx, "4 项", 12f, bold = true).apply {
            maxLines = 1
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 3), oemDpInt(ctx, 8), oemDpInt(ctx, 3))
        }
        private val appsRow = LinearLayout(ctx).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var lastPackages: List<String> = emptyList()

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 16)
            val padV = oemDpInt(ctx, 12)
            setPadding(padH, padV, padH, padV)
            setOnLongClickListener {
                onEditQuickApps()
                true
            }

            val header = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(headerBadge)
            header.addView(titleTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 8) })
            header.addView(countPill, LayoutParams(-2, -2))
            addView(header, LayoutParams(-1, -2))

            addView(appsRow, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 10) })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
            headerBadge.applyPalette(p)
            titleTv.setTextColor(p.textMain)
            countPill.setTextColor(p.textSub)
            countPill.background = oemCardBg(context, p.softBg, p.border, oemDp(context, 10))
            refreshApps(force = true)
        }

        fun refreshApps(force: Boolean) {
            val pkgs = resolvePackages(4)
            if (!force && pkgs == lastPackages && appsRow.childCount == pkgs.size) return
            lastPackages = pkgs
            countPill.text = "${pkgs.size} 项"
            appsRow.removeAllViews()

            val p = lastPalette
            val pm = context.packageManager
            val gap = oemDpInt(context, 8)
            val iconSz = oemDpInt(context, 52)
            val iconInnerPad = oemDpInt(context, 6)
            val tileBg = if (night) 0x26FFFFFF else 0x120F172A

            pkgs.forEachIndexed { idx, pkg ->
                val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                val label = runCatching { appInfo?.let { pm.getApplicationLabel(it).toString() } }
                    .getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }

                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    setOnClickListener { onLaunchApp(pkg) }
                    setOnLongClickListener {
                        onEditQuickApps()
                        true
                    }
                }
                val iconFrame = FrameLayout(context).apply {
                    background = oemPillBg(tileBg, oemDp(context, 14))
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
                val nameTv = oemText(context, label, 13f, bold = false).apply {
                    setTextColor(p.textMain)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                cell.addView(iconFrame, LayoutParams(iconSz, iconSz))
                cell.addView(nameTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })

                appsRow.addView(
                    cell,
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (idx > 0) leftMargin = gap
                    },
                )
            }
        }

        private fun resolvePackages(limit: Int): List<String> {
            val pm = context.packageManager
            val result = ArrayList<String>(limit)
            runCatching {
                val store = SceneQuickApps.PrefsStore(Prefs(context.applicationContext))
                if (store.isConfigured()) {
                    for (pkg in store.load()) {
                        if (pkg.isNotEmpty() && pm.getLaunchIntentForPackage(pkg) != null && pkg !in result) {
                            result.add(pkg)
                        }
                    }
                }
            }
            val preferred = listOf(
                "com.autonavi.amapauto",
                "com.autonavi.amapautp.yh",
                "com.tencent.qqmusiccar",
                "com.netease.cloudmusic.iot",
                "com.uestcit.jimu.music",
                "com.ximalaya.ting.android.car",
                "com.ecarx.mycar",
                "com.ecarx.settings",
                "com.android.settings",
            )
            for (pkg in preferred) {
                if (result.size >= limit) break
                if (pkg !in result && pm.getLaunchIntentForPackage(pkg) != null) {
                    result.add(pkg)
                }
            }
            if (result.size < limit) {
                runCatching {
                    val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    val resolved = pm.queryIntentActivities(mainIntent, 0)
                    for (ri in resolved) {
                        if (result.size >= limit) break
                        val pkg = ri.activityInfo?.packageName ?: continue
                        if (pkg != context.packageName && pkg !in result) {
                            result.add(pkg)
                        }
                    }
                }
            }
            return result.take(limit)
        }
    }
}
