package com.cardesk.launcher.ui.dialogs

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemObsidianPanelBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemTitaniumKeyBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.vehicle.HarmanAudioController

/**
 * Neon 3.0 哈曼 Infinity 原厂声学快捷抽屉弹窗：
 * - 蓝牙播客「人声清晰」↔ 车机音乐「哈曼 Clari-Fi / Logic 7」智能联动开关；
 * - Harman Clari-Fi™ 音源细节修复 & Logic 7® 环绕声双独立开关卡；
 * - 6 档均衡器预设（人声清晰 / 标准原声 / 流行 / 摇滚 / 爵士 / 古典）；
 * - 3 档声场聚焦（全车均衡 / 主驾优享 / 后排专属）+ 4 档随速音量补偿（关闭 / 低 / 中 / 高）。
 */
@SuppressLint("ViewConstructor")
class HarmanAudioDialog(
    context: Context,
    private val isBluetoothSlotProvider: () -> Boolean,
) : FrameLayout(context) {

    private val gp = OemGlassPalette.NIGHT
    var onClose: (() -> Unit)? = null

    private val canvasBox: FrameLayout
    private val scenePillTv: TextView
    private val autoLinkCard: LinearLayout
    private val autoLinkStateTv: TextView
    private val autoLinkDot: View
    private val autoLinkSubTv: TextView
    private val clariFiCard: LinearLayout
    private val clariFiStateTv: TextView
    private val clariFiDot: View
    private val logic7Card: LinearLayout
    private val logic7StateTv: TextView
    private val logic7Dot: View

    private val eqChipViews = ArrayList<Pair<HarmanAudioController.EqPreset, TextView>>()
    private val seatChipViews = ArrayList<Pair<HarmanAudioController.SeatStage, TextView>>()
    private val speedChipViews = ArrayList<Pair<HarmanAudioController.SpeedVolumeLevel, TextView>>()

    private val listener: (HarmanAudioController.Snapshot) -> Unit = { snap ->
        post { runCatching { bind(snap) } }
    }

    init {
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true

        addView(
            View(context).apply {
                setBackgroundColor(0xC605070C.toInt())
                isClickable = true
                setOnClickListener { onClose?.invoke() }
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )

        canvasBox = FrameLayout(context)
        addView(canvasBox, LayoutParams(Design.W.toInt(), Design.H.toInt()))

        val panelW = 1160
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setOnClickListener { }
            setPadding(40, 30, 40, 34)
            background = oemObsidianPanelBg(
                context,
                gp,
                radiusDp = 28,
                topColor = 0xFA161C27.toInt(),
                bottomColor = 0xFC0E121A.toInt(),
            )
        }
        // 居中悬浮并避让底部 137px 原厂实心空调 Dock
        canvasBox.addView(
            panel,
            Ui.frame(panelW, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 128),
        )

        // 1. 顶栏：标题 + 当前生效声学胶囊 + 关闭按钮
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(
            Ui.text(context, "哈曼 Infinity 声学", 29f, gp.textMain, bold = true),
            Ui.linear(-2, -2),
        )
        scenePillTv = Ui.text(context, "Harman", 16f, gp.accent, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(16, 6, 16, 6)
            background = oemCardBg(context, gp.accentSoft, gp.accentBorder, oemDp(context, 999))
        }
        titleRow.addView(scenePillTv, Ui.linear(-2, -2).apply { leftMargin = 16 })
        header.addView(titleRow, Ui.linear(0, -2, 1f))

        val closeVisual = Ui.text(context, "×", 31f, gp.textSub).apply {
            gravity = Gravity.CENTER
            background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 16)
            isClickable = false
            isFocusable = false
        }
        val closeHitBox = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            oemAttachTactilePress(this)
            setOnClickListener { onClose?.invoke() }
            addView(closeVisual, LayoutParams(56, 56, Gravity.CENTER_VERTICAL or Gravity.END))
        }
        header.addView(closeHitBox, Ui.linear(88, 64))
        panel.addView(header, Ui.linear(-1, -2))

        panel.addView(
            View(context).apply { setBackgroundColor(gp.divider) },
            Ui.linear(-1, 1).apply {
                topMargin = 18
                bottomMargin = 20
            },
        )

        // 2. 智能声学场景自动联动主卡片（与下方 Clari-Fi / Logic 7 统一开关指示样式）
        autoLinkCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(24, 18, 22, 18)
            oemAttachTactilePress(this)
            setOnClickListener {
                val cur = HarmanAudioController.snapshot().autoLinkEnabled
                HarmanAudioController.setAutoLinkEnabled(
                    context = context,
                    enabled = !cur,
                    isBluetoothSlot = isBluetoothSlotProvider(),
                    track = MusicController.get().track,
                )
            }
        }
        val autoTextCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        autoTextCol.addView(
            Ui.text(context, "智能声学场景联动", 21f, gp.textMain, bold = true),
            Ui.linear(-1, -2),
        )
        autoLinkSubTv = Ui.text(
            context,
            "蓝牙播客自动切「人声清晰 + 主驾聚焦」，车机音乐自动恢复「Clari-Fi + Logic 7」",
            15.5f,
            gp.textMuted,
        ).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        autoTextCol.addView(autoLinkSubTv, Ui.linear(-1, -2).apply { topMargin = 4 })
        autoLinkCard.addView(autoTextCol, Ui.linear(0, -2, 1f).apply { rightMargin = 18 })

        autoLinkDot = View(context)
        autoLinkStateTv = Ui.text(context, "开启", 17f, gp.accent, bold = true)
        val autoStatusBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(autoLinkDot, Ui.linear(7, 7).apply { rightMargin = 8 })
            addView(autoLinkStateTv, Ui.linear(-2, -2))
        }
        autoLinkCard.addView(autoStatusBox, Ui.linear(-2, -2))
        panel.addView(autoLinkCard, Ui.linear(-1, -2))

        // 3. Harman Clari-Fi™ & Logic 7® 双独立 DSP 键帽
        val dspRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val cfTriple = buildDspToggleCard(
            title = "Harman Clari-Fi™",
            desc = "压缩音源高频细节还原",
        ) {
            val cur = HarmanAudioController.snapshot().clariFi
            HarmanAudioController.setClariFi(context, !cur)
        }
        clariFiCard = cfTriple.first; clariFiStateTv = cfTriple.second; clariFiDot = cfTriple.third

        val l7Triple = buildDspToggleCard(
            title = "Logic 7® 环绕声",
            desc = "多声道沉浸立体环绕声场",
        ) {
            val cur = HarmanAudioController.snapshot().logic7
            HarmanAudioController.setLogic7(context, !cur)
        }
        logic7Card = l7Triple.first; logic7StateTv = l7Triple.second; logic7Dot = l7Triple.third

        dspRow.addView(clariFiCard, Ui.linear(0, 96, 1f))
        dspRow.addView(logic7Card, Ui.linear(0, 96, 1f).apply { leftMargin = 16 })
        panel.addView(dspRow, Ui.linear(-1, -2).apply { topMargin = 16 })

        // 4. 均衡器预设行
        panel.addView(
            buildChipSection(
                label = "均衡器预设",
                items = HarmanAudioController.EqPreset.values().map { it to it.label },
                outStore = eqChipViews,
            ) { preset ->
                HarmanAudioController.setEqPreset(context, preset)
            },
            Ui.linear(-1, -2).apply { topMargin = 16 },
        )

        // 5. 声场聚焦 & 随速音量补偿双栏行
        val bottomDualRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val seatBox = buildChipSection(
            label = "声场聚焦",
            items = HarmanAudioController.SeatStage.values().map { it to it.label },
            outStore = seatChipViews,
        ) { stage ->
            HarmanAudioController.setSeatStage(context, stage)
        }
        val speedBox = buildChipSection(
            label = "随速音量",
            items = HarmanAudioController.SpeedVolumeLevel.values().map { it to it.label },
            outStore = speedChipViews,
        ) { lv ->
            HarmanAudioController.setSpeedVolumeLevel(context, lv)
        }
        bottomDualRow.addView(seatBox, Ui.linear(0, -2, 1f))
        bottomDualRow.addView(speedBox, Ui.linear(0, -2, 1.08f).apply { leftMargin = 16 })
        panel.addView(bottomDualRow, Ui.linear(-1, -2).apply { topMargin = 16 })

        bind(HarmanAudioController.snapshot())
    }

    private fun buildDspToggleCard(
        title: String,
        desc: String,
        onClick: () -> Unit,
    ): Triple<LinearLayout, TextView, View> {
        val dot = View(context)
        val stateTv = Ui.text(context, "开启", 17f, gp.accent, bold = true)
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(24, 16, 22, 16)
            oemAttachTactilePress(this)
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(Ui.text(context, title, 21f, gp.textMain, bold = true), Ui.linear(-1, -2))
        col.addView(Ui.text(context, desc, 15.5f, gp.textMuted), Ui.linear(-1, -2).apply { topMargin = 4 })
        card.addView(col, Ui.linear(0, -2, 1f).apply { rightMargin = 12 })

        val statusBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusBox.addView(dot, Ui.linear(7, 7).apply { rightMargin = 8 })
        statusBox.addView(stateTv, Ui.linear(-2, -2))
        card.addView(statusBox, Ui.linear(-2, -2))
        return Triple(card, stateTv, dot)
    }

    private fun <T> buildChipSection(
        label: String,
        items: List<Pair<T, String>>,
        outStore: MutableList<Pair<T, TextView>>,
        onSelect: (T) -> Unit,
    ): LinearLayout {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 14, 22, 16)
            background = oemCardBg(context, 0xFF11151E.toInt(), 0x12FFFFFF, oemDp(context, 20))
        }
        wrap.addView(Ui.text(context, label, 16.5f, gp.textSub, bold = true), Ui.linear(-2, -2))
        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        items.forEachIndexed { idx, (item, text) ->
            val tv = Ui.text(context, text, 18f, gp.textSub, bold = false).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                isClickable = true
                oemAttachTactilePress(this)
                setOnClickListener { onSelect(item) }
            }
            outStore.add(item to tv)
            chipsRow.addView(
                tv,
                Ui.linear(0, 48, 1f).apply {
                    if (idx > 0) leftMargin = 10
                },
            )
        }
        wrap.addView(chipsRow, Ui.linear(-1, -2).apply { topMargin = 12 })
        return wrap
    }

    fun bind(snap: HarmanAudioController.Snapshot) {
        scenePillTv.text = when (snap.activeScene) {
            HarmanAudioController.AcousticScene.PODCAST_VOCAL -> "当前 · 人声清晰"
            HarmanAudioController.AcousticScene.HARMAN_MUSIC -> "当前 · 哈曼环绕"
            HarmanAudioController.AcousticScene.MANUAL -> "当前 · 手动调音"
        }

        styleDspCard(autoLinkCard, autoLinkStateTv, autoLinkDot, snap.autoLinkEnabled)
        styleDspCard(clariFiCard, clariFiStateTv, clariFiDot, snap.clariFi)
        styleDspCard(logic7Card, logic7StateTv, logic7Dot, snap.logic7)

        styleChips(eqChipViews, snap.eqPreset)
        styleChips(seatChipViews, snap.seatStage)
        styleChips(speedChipViews, snap.speedVolume)
    }

    private fun styleDspCard(card: LinearLayout, stateTv: TextView, dot: View, on: Boolean) {
        if (on) {
            card.background = oemCardBg(context, gp.selectedNeutralBg, gp.accentBorder, oemDp(context, 20))
            stateTv.text = "开启"
            stateTv.setTextColor(gp.accent)
            dot.background = oemPillBg(gp.accent, 99f)
        } else {
            card.background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
            stateTv.text = "关闭"
            stateTv.setTextColor(gp.textMuted)
            dot.background = oemPillBg(0x33FFFFFF, 99f)
        }
    }

    private fun <T> styleChips(store: List<Pair<T, TextView>>, selected: T) {
        val r = oemDp(context, 13)
        for ((item, tv) in store) {
            val active = item == selected
            if (active) {
                tv.background = oemCardBg(context, gp.selectedNeutralBg, gp.accentBorder, r)
                tv.setTextColor(Color.WHITE)
                tv.typeface = Typeface.DEFAULT_BOLD
            } else {
                tv.background = oemCardBg(context, 0xFF161B26.toInt(), 0x12FFFFFF, r)
                tv.setTextColor(gp.textSub)
                tv.typeface = Typeface.DEFAULT
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        HarmanAudioController.addListener(listener)
        HarmanAudioController.refreshAsync(context)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        HarmanAudioController.removeListener(listener)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val s = minOf(w.toFloat() / Design.W, h.toFloat() / Design.H)
        canvasBox.pivotX = 0f
        canvasBox.pivotY = 0f
        canvasBox.scaleX = s
        canvasBox.scaleY = s
        canvasBox.translationX = (w - Design.W * s) / 2f
        canvasBox.translationY = (h - Design.H * s) / 2f
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            onClose?.invoke()
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
