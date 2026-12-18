package com.cardesk.launcher.oem.widgets

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.HotspotController
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickApps
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MediaActions
import com.cardesk.launcher.core.media.MediaSources
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.vehicle.HvacState
import com.cardesk.launcher.vehicle.VehicleInfo
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * 桌面歌词页（-1 页）底部 4 张均匀铺开的紧凑磨砂玻璃小卡片：
 * 1. 媒体播放（封面、歌名/歌手、音源、进度条、切歌/播放控制）
 * 2. 快捷车控（1~4 项可自定义一键车控磁贴，支持长按自定义）
 * 3. 续航与车况（续航里程、油量进度条、胎压摘要、四门状态，点击进车辆详情页）
 * 4. 快捷应用（1×4 常用应用图标直达，支持长按自定义）
 *
 * 交互：
 * - 长按任意卡片后左右拖动可实时调整 4 张卡片的排列顺序并自动持久化；
 * - 长按「快捷应用」或「快捷车控」卡片松手（未拖动）立即进入自定义编辑面板；
 * - 短按直接触发卡内按钮，快速横向滑动不拦截外层桌面翻页。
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
    private val onQuickControl: (String) -> Unit,
    private val onEditQuickApps: () -> Unit,
    private val onEditQuickControls: () -> Unit,
) : LinearLayout(context) {

    private val prefs = Prefs(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cardGapPx = oemDpInt(context, 14)
    private val touchSlopPx = oemDp(context, 16)
    private val dragMoveSlopPx = oemDp(context, 18)
    private val dragLiftZ = oemDp(context, 16)

    private var night: Boolean = initialNight
    private val mediaCard: CompactMediaMiniCard = CompactMediaMiniCard(context)
    private val controlCard: CompactQuickControlMiniCard = CompactQuickControlMiniCard(context)
    private val rangeCard: CompactRangeStatusMiniCard = CompactRangeStatusMiniCard(context)
    private val appsCard: CompactQuickAppsMiniCard = CompactQuickAppsMiniCard(context)
    private val cardsById: Map<String, View> = linkedMapOf(
        CARD_MEDIA to mediaCard,
        CARD_CONTROL to controlCard,
        CARD_RANGE to rangeCard,
        CARD_APPS to appsCard,
    )
    private var cardOrder: MutableList<String> = loadCardOrder().toMutableList()
    private var lastMarginKey: String = ""

    // —— 长按 / 拖拽排序状态机 ——
    private var pendingCardId: String? = null
    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var draggingId: String? = null
    private var dragMoved: Boolean = false
    private var dragAnchorRawX: Float = 0f

    private val longPressRunnable = Runnable {
        val id = pendingCardId ?: return@Runnable
        if (!isAttachedToWindow) return@Runnable
        val card = cardsById[id] ?: return@Runnable
        draggingId = id
        dragMoved = false
        dragAnchorRawX = downRawX
        parent?.requestDisallowInterceptTouchEvent(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // 向子控件派发一次合成 CANCEL，取消按钮按压态，确保松手不误触发点击
        val now = android.os.SystemClock.uptimeMillis()
        val cancelEv = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            super.dispatchTouchEvent(cancelEv)
        } finally {
            cancelEv.recycle()
        }
        setCardDragVisual(id, card, lifted = true)
        Logx.event(LogTags.SCENE, "负一屏卡片长按激活", "card" to id)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false

        mountCardsInOrder()

        applyTheme(night, force = true)
        controlCard.refreshControls(force = true)
        appsCard.refreshApps(force = true)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(longPressRunnable)
        val active = draggingId
        if (active != null) {
            cardsById[active]?.let { setCardDragVisual(active, it, lifted = false) }
            draggingId = null
            dragMoved = false
        }
        pendingCardId = null
        super.onDetachedFromWindow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(longPressRunnable)
                val hitId = findCardIdAt(ev.x, ev.y)
                pendingCardId = hitId
                downRawX = ev.rawX
                downRawY = ev.rawY
                draggingId = null
                dragMoved = false
                if (hitId != null) {
                    mainHandler.postDelayed(longPressRunnable, LONG_PRESS_MS)
                }
                val handled = super.dispatchTouchEvent(ev)
                // 即使点在卡片空白/标题区也要接收后续 MOVE/UP，确保全卡任意位置均可长按拖动或编辑；
                // 未调用 requestDisallowInterceptTouchEvent 前，外层 Workspace 仍可正常拦截左右翻页。
                return handled || hitId != null
            }

            MotionEvent.ACTION_MOVE -> {
                val activeId = draggingId
                if (activeId != null) {
                    handleDragMove(activeId, ev.rawX)
                    return true
                }
                if (pendingCardId != null) {
                    val dist = hypot(ev.rawX - downRawX, ev.rawY - downRawY)
                    if (dist > touchSlopPx) {
                        mainHandler.removeCallbacks(longPressRunnable)
                        pendingCardId = null
                    }
                }
                return super.dispatchTouchEvent(ev)
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                mainHandler.removeCallbacks(longPressRunnable)
                pendingCardId = null
                val activeId = draggingId
                if (activeId != null) {
                    val moved = dragMoved
                    val isUp = ev.actionMasked == MotionEvent.ACTION_UP
                    draggingId = null
                    dragMoved = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    val card = cardsById[activeId]
                    if (card != null) {
                        setCardDragVisual(activeId, card, lifted = false)
                    }
                    if (moved) {
                        saveCardOrder(cardOrder)
                        Logx.event(
                            LogTags.SCENE,
                            "负一屏底部卡片顺序变更",
                            "card" to activeId,
                            "order" to cardOrder.joinToString(","),
                        )
                    } else if (isUp) {
                        when (activeId) {
                            CARD_APPS -> onEditQuickApps()
                            CARD_CONTROL -> onEditQuickControls()
                        }
                    }
                    return true
                }
                return super.dispatchTouchEvent(ev)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun handleDragMove(activeId: String, rawX: Float) {
        val card = cardsById[activeId] ?: return
        if (!dragMoved && abs(rawX - downRawX) > dragMoveSlopPx) {
            dragMoved = true
        }
        val rawDx = rawX - dragAnchorRawX
        val minTx = (-card.left).toFloat() - oemDp(context, 12)
        val maxTx = (width - card.right).toFloat() + oemDp(context, 12)
        card.translationX = rawDx.coerceIn(minTx, maxTx)

        val currentIdx = cardOrder.indexOf(activeId)
        if (currentIdx !in cardOrder.indices) return
        val count = cardOrder.size
        val slotW = ((width - cardGapPx * (count - 1)).toFloat() / count).coerceAtLeast(1f)
        val pitch = slotW + cardGapPx
        val cardCenterX = currentIdx * pitch + slotW * 0.5f + card.translationX
        val targetIdx = (cardCenterX / pitch).toInt().coerceIn(0, count - 1)

        if (targetIdx != currentIdx) {
            val stepDir = if (targetIdx > currentIdx) 1 else -1
            val nextIdx = currentIdx + stepDir
            val siblingId = cardOrder[nextIdx]
            val sibling = cardsById[siblingId]
            val stepPx = pitch * stepDir

            cardOrder.removeAt(currentIdx)
            cardOrder.add(nextIdx, activeId)
            reorderChildViews(cardOrder)

            // 保持被拖卡片紧贴手指无跳动
            dragAnchorRawX += stepPx
            card.translationX = (rawX - dragAnchorRawX)

            // 兄弟卡片反向补偿后平滑滑入新槽位
            if (sibling != null) {
                sibling.animate().cancel()
                sibling.translationX = stepPx
                sibling.animate()
                    .translationX(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            dragMoved = true
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun findCardIdAt(x: Float, y: Float): String? {
        if (y < 0f || y > height) return null
        for (id in cardOrder) {
            val v = cardsById[id] ?: continue
            if (x >= v.left && x <= v.right && y >= v.top && y <= v.bottom) {
                return id
            }
        }
        return null
    }

    private fun setCardDragVisual(id: String, card: View, lifted: Boolean) {
        val p = OemGlassPalette.of(night)
        card.animate().cancel()
        if (lifted) {
            card.translationZ = dragLiftZ
            card.animate()
                .scaleX(1.035f)
                .scaleY(1.035f)
                .alpha(0.95f)
                .setDuration(130L)
                .setInterpolator(DecelerateInterpolator())
                .start()
            card.background = oemCardBg(context, p.cardBg, p.accent, oemDp(context, 16), strokeDp = 2)
        } else {
            card.animate()
                .translationX(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(180L)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    card.translationZ = 0f
                    card.background = oemCardBg(context, OemGlassPalette.of(night).cardBg, OemGlassPalette.of(night).border, oemDp(context, 16))
                }
                .start()
        }
        // 避免无意义告警
        if (id.isEmpty()) return
    }

    private fun mountCardsInOrder() {
        removeAllViews()
        cardOrder.forEachIndexed { idx, id ->
            val card = cardsById[id] ?: return@forEachIndexed
            addView(
                card,
                LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    leftMargin = if (idx > 0) cardGapPx else 0
                },
            )
        }
    }

    private fun reorderChildViews(order: List<String>) {
        // 避免 removeAllViews 导致重绘闪烁；逐个移到对应位置并同步 leftMargin
        order.forEachIndexed { idx, id ->
            val card = cardsById[id] ?: return@forEachIndexed
            val cur = indexOfChild(card)
            if (cur != idx) {
                if (cur >= 0) removeViewAt(cur)
                addView(
                    card,
                    idx,
                    LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        leftMargin = if (idx > 0) cardGapPx else 0
                    },
                )
            } else {
                val lp = card.layoutParams as? LayoutParams
                val wantLeft = if (idx > 0) cardGapPx else 0
                if (lp != null && lp.leftMargin != wantLeft) {
                    lp.leftMargin = wantLeft
                    card.layoutParams = lp
                }
            }
        }
    }

    private fun loadCardOrder(): List<String> = parseCardOrder(prefs.stringValue(PREF_KEY_CARD_ORDER, ""))

    private fun saveCardOrder(order: List<String>) {
        prefs.setStringValue(PREF_KEY_CARD_ORDER, normalizeCardOrder(order).joinToString(","))
    }

    /** 外部（如 reloadStyleAndLayout）同步已持久化的卡片顺序。 */
    fun refreshOrder() {
        if (draggingId != null) return
        val saved = loadCardOrder()
        if (saved != cardOrder) {
            cardOrder = saved.toMutableList()
            reorderChildViews(cardOrder)
        }
    }

    /** 根据宿主尺寸动态适配 820A（host 1920×904）与 E03（host 1830×1080，含底栏+页码点）边距。 */
    fun updateHostMargins(hostW: Int, hostH: Int, winW: Int) {
        if (hostW <= 0 || hostH <= 0) return
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        val isFullHeightHost = hostH > 960
        val bottomMargin = oemDpInt(context, if (isFullHeightHost) 184 else 22)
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
        controlCard.bindHvac(state)
    }

    fun bindVehicleInfo(info: VehicleInfo) {
        rangeCard.bind(info)
        controlCard.bindVehicleInfo(info)
    }

    fun bindControlExtras(issOn: Boolean? = null, ambientOn: Boolean? = null, hotspotOn: Boolean? = null) {
        controlCard.bindExtras(issOn, ambientOn, hotspotOn)
    }

    fun refreshControls(force: Boolean = false) {
        controlCard.refreshControls(force)
    }

    fun refreshApps(force: Boolean = false) {
        appsCard.refreshApps(force)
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
    // 2. 快捷车控迷你卡片（动态渲染 1~4 项用户自定义一键车控，长按可自定义）
    // =========================================================================

    private inner class CompactQuickControlMiniCard(ctx: Context) : LinearLayout(ctx) {
        private val headerBadge = OemHeaderBadge(ctx, OemIcon.CAR, sizeDp = 26, iconDp = 15)
        private val titleTv = oemText(ctx, "快捷车控", 17f, bold = true)
        private val hvacPill = oemText(ctx, "空调已关", 12f, bold = true).apply {
            maxLines = 1
            setPadding(oemDpInt(ctx, 8), oemDpInt(ctx, 3), oemDpInt(ctx, 8), oemDpInt(ctx, 3))
        }
        private val tilesContainer = LinearLayout(ctx).apply {
            orientation = VERTICAL
        }

        private var lastPalette: OemGlassPalette = OemGlassPalette.of(night)
        private var lastState: HvacState = HvacState()
        private var lastVehicleInfo: VehicleInfo = VehicleInfo()
        private var lastIssOn: Boolean? = null
        private var lastAmbientOn: Boolean = prefs.ambientEnabled
        private var lastHotspotOn: Boolean = HotspotController.isEnablingOrEnabled(ctx)
        private var lastHvacText: String? = null
        private var lastHvacOn: Boolean? = null
        private var configuredIds: List<String> = emptyList()
        private val activeTiles = LinkedHashMap<String, DynamicControlTile>()

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 16)
            val padV = oemDpInt(ctx, 12)
            setPadding(padH, padV, padH, padV)

            val header = LinearLayout(ctx).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            header.addView(headerBadge)
            header.addView(titleTv, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(ctx, 8) })
            header.addView(hvacPill, LayoutParams(-2, -2))
            addView(header, LayoutParams(-1, -2))

            addView(tilesContainer, LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(ctx, 10) })
        }

        fun applyPalette(p: OemGlassPalette) {
            lastPalette = p
            background = oemCardBg(context, p.cardBg, p.border, oemDp(context, 16))
            headerBadge.applyPalette(p)
            titleTv.setTextColor(p.textMain)
            lastHvacOn = null
            bindAll(force = true)
        }

        fun refreshControls(force: Boolean = false) {
            val ids = SceneQuickControls.normalize(SceneQuickControls.PrefsStore(prefs).load())
            lastAmbientOn = prefs.ambientEnabled
            lastHotspotOn = HotspotController.isEnablingOrEnabled(context)
            if (!force && ids == configuredIds && activeTiles.size == ids.size) {
                bindAll(force = false)
                return
            }
            configuredIds = ids
            tilesContainer.removeAllViews()
            activeTiles.clear()

            val gap = oemDpInt(context, 8)
            val rows: List<List<String>> = when (ids.size) {
                1 -> listOf(ids)
                2 -> listOf(listOf(ids[0]), listOf(ids[1]))
                3 -> listOf(listOf(ids[0], ids[1]), listOf(ids[2]))
                else -> listOf(ids.subList(0, 2), ids.subList(2, minOf(4, ids.size)))
            }

            rows.forEachIndexed { rowIdx, rowIds ->
                val row = LinearLayout(context).apply { orientation = HORIZONTAL }
                rowIds.forEachIndexed { colIdx, id ->
                    val tile = DynamicControlTile(context, id) { onQuickControl(id) }
                    activeTiles[id] = tile
                    row.addView(
                        tile,
                        LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                            if (colIdx > 0) leftMargin = gap
                        },
                    )
                }
                tilesContainer.addView(
                    row,
                    LayoutParams(-1, 0, 1f).apply {
                        if (rowIdx > 0) topMargin = gap
                    },
                )
            }
            bindAll(force = true)
        }

        fun bindHvac(state: HvacState) {
            lastState = state
            bindAll(force = false)
        }

        fun bindVehicleInfo(info: VehicleInfo) {
            lastVehicleInfo = info
            bindAll(force = false)
        }

        fun bindExtras(issOn: Boolean?, ambientOn: Boolean?, hotspotOn: Boolean?) {
            if (issOn != null) lastIssOn = issOn
            if (ambientOn != null) lastAmbientOn = ambientOn
            if (hotspotOn != null) lastHotspotOn = hotspotOn
            bindAll(force = false)
        }

        private fun bindAll(force: Boolean) {
            val p = lastPalette
            val state = lastState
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
            for ((id, tile) in activeTiles) {
                tile.bind(resolveControlVisual(id), p, force)
            }
        }

        private fun resolveControlVisual(id: String): ControlTileState {
            val s = lastState
            val info = lastVehicleInfo
            val defLabel = SceneQuickControls.defOf(id)?.label ?: id
            return when (id) {
                SceneQuickControls.SEAT_HEAT_DRIVER -> ControlTileState(
                    icon = OemIcon.SEAT_HEAT,
                    label = defLabel,
                    active = s.seatHeatDriver > 0,
                    level = s.seatHeatDriver.coerceIn(0, 3),
                    tone = TileTone.WARM,
                )
                SceneQuickControls.SEAT_VENT_DRIVER -> ControlTileState(
                    icon = OemIcon.SEAT_VENT,
                    label = defLabel,
                    active = s.seatVentDriver > 0,
                    level = s.seatVentDriver.coerceIn(0, 3),
                    tone = TileTone.COOL,
                )
                SceneQuickControls.SEAT_HEAT_PASSENGER -> ControlTileState(
                    icon = OemIcon.SEAT_HEAT,
                    label = defLabel,
                    active = s.seatHeatPassenger > 0,
                    level = s.seatHeatPassenger.coerceIn(0, 3),
                    tone = TileTone.WARM,
                )
                SceneQuickControls.SEAT_VENT_PASSENGER -> ControlTileState(
                    icon = OemIcon.SEAT_VENT,
                    label = defLabel,
                    active = s.seatVentPassenger > 0,
                    level = s.seatVentPassenger.coerceIn(0, 3),
                    tone = TileTone.COOL,
                )
                SceneQuickControls.MAX_FAN -> ControlTileState(
                    icon = OemIcon.WIND,
                    label = defLabel,
                    active = s.power && s.fanLevel >= 7,
                    tone = TileTone.COOL,
                )
                SceneQuickControls.HVAC_POWER -> ControlTileState(
                    icon = OemIcon.BOLT,
                    label = defLabel,
                    active = s.power,
                    tone = TileTone.ACCENT,
                )
                SceneQuickControls.HVAC_AC -> ControlTileState(
                    icon = OemIcon.SNOWFLAKE,
                    label = defLabel,
                    active = s.ac,
                    tone = TileTone.ACCENT,
                )
                SceneQuickControls.HVAC_AUTO -> ControlTileState(
                    icon = OemIcon.GAUGE,
                    label = defLabel,
                    active = s.auto,
                    tone = TileTone.ACCENT,
                )
                SceneQuickControls.HVAC_CIRC -> {
                    val inner = s.circulation == 0
                    ControlTileState(
                        icon = OemIcon.CIRCULATION,
                        label = if (inner) "内循环" else "外循环",
                        active = inner,
                        tone = TileTone.ACCENT,
                    )
                }
                SceneQuickControls.DEFROST_FRONT -> ControlTileState(
                    icon = OemIcon.DEFROST_FRONT,
                    label = defLabel,
                    active = s.defrostFront,
                    tone = TileTone.WARM,
                )
                SceneQuickControls.DEFROST_REAR -> ControlTileState(
                    icon = OemIcon.DEFROST_REAR,
                    label = defLabel,
                    active = s.defrostRear,
                    tone = TileTone.WARM,
                )
                SceneQuickControls.HVAC_SYNC -> ControlTileState(
                    icon = OemIcon.REFRESH,
                    label = defLabel,
                    active = s.tempSynced,
                    tone = TileTone.ACCENT,
                )
                SceneQuickControls.WINDOWS_CLOSE -> ControlTileState(
                    icon = OemIcon.WINDOW_UP,
                    label = defLabel,
                    active = info.windowsAllClosed == true,
                    tone = TileTone.ACCENT,
                )
                SceneQuickControls.WINDOWS_OPEN -> ControlTileState(
                    icon = OemIcon.WINDOW_DOWN,
                    label = defLabel,
                    active = info.windowsAllClosed == false || info.windowsOpen?.any { it } == true,
                    tone = TileTone.COOL,
                )
                SceneQuickControls.ISS_TOGGLE -> ControlTileState(
                    icon = OemIcon.BOLT,
                    label = defLabel,
                    active = lastIssOn == true,
                    tone = TileTone.WARM,
                )
                SceneQuickControls.DRIVE_MODE_CYCLE -> {
                    val mode = info.driveModeLabel?.takeIf { it.isNotBlank() }
                    ControlTileState(
                        icon = OemIcon.CAR,
                        label = mode ?: defLabel,
                        active = mode != null,
                        tone = TileTone.ACCENT,
                    )
                }
                SceneQuickControls.AMBIENT_TOGGLE -> ControlTileState(
                    icon = OemIcon.SUN_MOON,
                    label = defLabel,
                    active = lastAmbientOn,
                    tone = TileTone.ACCENT,
                )
                SceneQuickControls.HOTSPOT_TOGGLE -> ControlTileState(
                    icon = OemIcon.PIN,
                    label = defLabel,
                    active = lastHotspotOn,
                    tone = TileTone.ACCENT,
                )
                else -> ControlTileState(
                    icon = OemIcon.CAR,
                    label = defLabel,
                    active = false,
                    tone = TileTone.ACCENT,
                )
            }
        }
    }

    private enum class TileTone { ACCENT, WARM, COOL }

    private data class ControlTileState(
        val icon: OemIcon,
        val label: String,
        val active: Boolean,
        val level: Int = -1,
        val tone: TileTone = TileTone.ACCENT,
    )

    private inner class DynamicControlTile(
        ctx: Context,
        controlId: String,
        onClick: () -> Unit,
    ) : LinearLayout(ctx) {
        private val hasLevels = SceneQuickControls.defOf(controlId)?.hasLevels == true
        private val iconView = OemIconView(ctx, OemIcon.CAR)
        private val labelTv = oemText(ctx, SceneQuickControls.defOf(controlId)?.label ?: controlId, 14f, bold = true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        private val dotsView = if (hasLevels) OemSeatDotsView(ctx) else null
        private var lastKey: String = ""

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val padH = oemDpInt(ctx, 10)
            val padV = oemDpInt(ctx, 6)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            setOnClickListener { onClick() }

            val iSz = oemDpInt(ctx, 20)
            addView(iconView, LayoutParams(iSz, iSz))
            addView(
                labelTv,
                LayoutParams(0, -2, 1f).apply {
                    leftMargin = oemDpInt(ctx, 6)
                    if (hasLevels) rightMargin = oemDpInt(ctx, 4)
                },
            )
            if (dotsView != null) {
                addView(dotsView, LayoutParams(oemDpInt(ctx, 30), oemDpInt(ctx, 10)))
            }
        }

        fun bind(st: ControlTileState, p: OemGlassPalette, force: Boolean) {
            val key = "${st.icon.ordinal}:${st.label}:${st.active}:${st.level}:${st.tone.ordinal}"
            if (!force && key == lastKey) return
            lastKey = key

            iconView.setIcon(st.icon)
            labelTv.text = st.label

            val fg = when (st.tone) {
                TileTone.WARM -> p.warm
                TileTone.COOL -> p.cool
                TileTone.ACCENT -> p.accent
            }
            val bg = when (st.tone) {
                TileTone.WARM -> p.warmSoft
                TileTone.COOL -> p.coolSoft
                TileTone.ACCENT -> p.accentSoft
            }
            val bd = when (st.tone) {
                TileTone.WARM -> p.warmBorder
                TileTone.COOL -> p.coolBorder
                TileTone.ACCENT -> p.accentBorder
            }

            if (st.active) {
                background = oemCardBg(context, bg, bd, oemDp(context, 12))
                iconView.setColor(fg)
                labelTv.setTextColor(fg)
                dotsView?.setState(st.level.coerceIn(0, 3), fg, (fg and 0x00FFFFFF) or 0x40000000)
            } else {
                background = oemCardBg(context, p.softBg, p.border, oemDp(context, 12))
                iconView.setColor(p.textSub)
                labelTv.setTextColor(p.textMain)
                dotsView?.setState(0, p.textSub, (p.textSub and 0x00FFFFFF) or 0x35000000)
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
    // 4. 快捷应用迷你卡片（1×4 横向图标直达，长按自定义槽位）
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
        private var lastSlots: List<String> = emptyList()

        init {
            orientation = VERTICAL
            val padH = oemDpInt(ctx, 16)
            val padV = oemDpInt(ctx, 12)
            setPadding(padH, padV, padH, padV)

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
            val slots = resolveSlots()
            if (!force && slots == lastSlots && appsRow.childCount == slots.size) return
            lastSlots = slots
            val filledCount = slots.count { it.isNotEmpty() }
            countPill.text = "$filledCount 项"
            appsRow.removeAllViews()

            val p = lastPalette
            val pm = context.packageManager
            val gap = oemDpInt(context, 8)
            val iconSz = oemDpInt(context, 52)
            val iconInnerPad = oemDpInt(context, 6)
            val tileBg = if (night) 0x26FFFFFF else 0x120F172A

            slots.forEachIndexed { idx, pkg ->
                val cell = LinearLayout(context).apply {
                    orientation = VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                }
                if (pkg.isNotEmpty()) {
                    val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
                    val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                    val label = runCatching { appInfo?.let { pm.getApplicationLabel(it).toString() } }
                        .getOrNull().orEmpty().ifBlank { pkg.substringAfterLast('.') }

                    cell.setOnClickListener { onLaunchApp(pkg) }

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
                } else {
                    // 用户已自定义但留空的槽位：虚线框 +「添加」，点击直达配置面板
                    cell.setOnClickListener { onEditQuickApps() }
                    val dashed = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        setColor(0x00000000)
                        cornerRadius = oemDp(context, 14)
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
                            oemText(context, "+", 22f, bold = false).apply {
                                setTextColor(p.textSub)
                                gravity = Gravity.CENTER
                            },
                            FrameLayout.LayoutParams(-1, -1),
                        )
                    }
                    val addTv = oemText(context, "添加", 13f, bold = false).apply {
                        setTextColor(p.textSub)
                        gravity = Gravity.CENTER
                        maxLines = 1
                    }
                    cell.addView(plusFrame, LayoutParams(iconSz, iconSz))
                    cell.addView(addTv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })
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
                    if (pkg.isNotEmpty() && pm.getLaunchIntentForPackage(pkg) != null) pkg else ""
                }
            }
            val defaults = resolveDefaultApps(context, SceneQuickApps.SLOTS)
            return List(SceneQuickApps.SLOTS) { i -> defaults.getOrElse(i) { "" } }
        }
    }

    companion object {
        const val CARD_MEDIA = "media"
        const val CARD_CONTROL = "control"
        const val CARD_RANGE = "range"
        const val CARD_APPS = "apps"

        const val PREF_KEY_CARD_ORDER = "oem_lyric_bottom_cards_order_v1"
        private const val LONG_PRESS_MS = 450L

        val DEFAULT_ORDER: List<String> = listOf(CARD_MEDIA, CARD_CONTROL, CARD_RANGE, CARD_APPS)

        fun parseCardOrder(csv: String?): List<String> {
            if (csv.isNullOrBlank()) return DEFAULT_ORDER
            return normalizeCardOrder(csv.split(','))
        }

        fun normalizeCardOrder(raw: List<String>): List<String> {
            val out = LinkedHashSet<String>(DEFAULT_ORDER.size)
            for (item in raw) {
                val id = item.trim()
                if (id in DEFAULT_ORDER) out.add(id)
            }
            for (id in DEFAULT_ORDER) {
                if (id !in out) out.add(id)
            }
            return out.toList()
        }

        /** 解析未自定义时的默认快捷应用列表，供卡片与编辑弹窗共用（所见即所得）。 */
        fun resolveDefaultApps(context: Context, limit: Int = SceneQuickApps.SLOTS): List<String> {
            val pm = context.packageManager
            val result = ArrayList<String>(limit)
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
