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
import android.widget.Toast
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.oem.widgets.OemGlassPalette
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemObsidianPanelBg
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.oem.widgets.oemTitaniumKeyBg
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.vehicle.DriveMode
import com.cardesk.launcher.vehicle.E03DriveModeController

/**
 * Neon 3.0 首屏「驾驶模式快切 + 个性化底盘微调」曜石抽屉弹窗：
 * - 严格对齐 Pure Night 光学曜石面板规范（与 [HarmanAudioDialog] 同源视觉体系）；
 * - 上区：E03 燃油车收敛 4 档大热区雕塑键帽（经济 / 舒适 / 运动 / 个性化）；
 * - 下区：个性化子项（动力响应 / 转向手感 / 空调策略）与 ESC 运动模式微调。
 */
@SuppressLint("ViewConstructor")
class DriveModeDialog(context: Context) : FrameLayout(context) {

    private val gp = OemGlassPalette.NIGHT
    var onClose: (() -> Unit)? = null

    private class ModeCardHolder(
        val modeId: Int,
        val card: LinearLayout,
        val dot: View,
        val titleTv: TextView,
        val subTv: TextView,
    )

    private val canvasBox: FrameLayout
    private val activePillTv: TextView
    private val modeRow: LinearLayout
    private val modeCards = ArrayList<ModeCardHolder>(4)
    private val customHintTv: TextView

    private val propulsionBox: LinearLayout
    private val steeringBox: LinearLayout
    private val climateBox: LinearLayout
    private val escCard: LinearLayout
    private val escStateTv: TextView
    private val escDot: View

    private val propulsionChips = ArrayList<Pair<E03DriveModeController.PropulsionLevel, TextView>>()
    private val steeringChips = ArrayList<Pair<E03DriveModeController.SteeringFeel, TextView>>()
    private val climateChips = ArrayList<Pair<E03DriveModeController.ClimateStrategy, TextView>>()

    private val listener: (E03DriveModeController.Snapshot) -> Unit = { snap ->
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
        canvasBox.addView(
            panel,
            Ui.frame(panelW, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 128),
        )

        // 1. 顶栏：标题 + 当前生效驾驶模式胶囊 + 大热区 × 关闭键帽
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(
            Ui.text(context, "驾驶模式与底盘调校", 29f, gp.textMain, bold = true),
            Ui.linear(-2, -2),
        )
        activePillTv = Ui.text(context, "当前 · 舒适模式", 16f, gp.accent, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(16, 6, 16, 6)
            background = oemCardBg(context, gp.accentSoft, gp.accentBorder, oemDp(context, 999))
        }
        titleRow.addView(activePillTv, Ui.linear(-2, -2).apply { leftMargin = 16 })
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

        // 2. E03 燃油车 4 档主驾驶模式大热区雕塑键帽行
        modeRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        rebuildModeCards(E03DriveModeController.E03_FUEL_MODES.toList())
        panel.addView(modeRow, Ui.linear(-1, 112))

        // 3. 个性化与底盘子项分隔标题行
        val subHeaderRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        subHeaderRow.addView(
            Ui.text(context, "个性化组合与底盘微调", 17.5f, gp.textSub, bold = true),
            Ui.linear(0, -2, 1f),
        )
        customHintTv = Ui.text(context, "切至「个性化」模式后应用动力/转向/空调自定义组合", 15f, gp.textMuted)
        subHeaderRow.addView(customHintTv, Ui.linear(-2, -2))
        panel.addView(subHeaderRow, Ui.linear(-1, -2).apply { topMargin = 22; bottomMargin = 12 })

        // 4. 第一排双栏：动力响应 (经济 / 舒适 / 运动) + 转向手感 (轻盈 / 标准 / 沉稳)
        val topTuningRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        propulsionBox = buildChipSection(
            label = "动力响应",
            items = E03DriveModeController.PropulsionLevel.values().map { it to it.label },
            outStore = propulsionChips,
        ) { level ->
            if (!E03DriveModeController.snapshot().propulsionSupported) {
                Toast.makeText(context, "当前固件暂未开放个性化动力响应直写", Toast.LENGTH_SHORT).show()
                return@buildChipSection
            }
            E03DriveModeController.setPropulsion(level) { ok ->
                if (!ok) Toast.makeText(context, "动力响应写入未响应（请确认车辆处于点火状态）", Toast.LENGTH_SHORT).show()
            }
        }
        steeringBox = buildChipSection(
            label = "方向盘转向手感",
            items = E03DriveModeController.SteeringFeel.values().map { it to it.label },
            outStore = steeringChips,
        ) { feel ->
            if (!E03DriveModeController.snapshot().steeringSupported) {
                Toast.makeText(context, "当前固件暂未开放转向手感直写", Toast.LENGTH_SHORT).show()
                return@buildChipSection
            }
            E03DriveModeController.setSteering(feel) { ok ->
                if (!ok) Toast.makeText(context, "转向手感写入未响应（请确认车辆处于点火状态）", Toast.LENGTH_SHORT).show()
            }
        }
        topTuningRow.addView(propulsionBox, Ui.linear(0, -2, 1f))
        topTuningRow.addView(steeringBox, Ui.linear(0, -2, 1f).apply { leftMargin = 16 })
        panel.addView(topTuningRow, Ui.linear(-1, -2))

        // 5. 第二排双栏：空调能耗策略 (标准 / 节能) + ESC 运动模式 (开关卡片)
        val bottomTuningRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        climateBox = buildChipSection(
            label = "空调能耗策略",
            items = E03DriveModeController.ClimateStrategy.values().map { it to it.label },
            outStore = climateChips,
        ) { strategy ->
            if (!E03DriveModeController.snapshot().climateSupported) {
                Toast.makeText(context, "当前固件暂未开放个性化空调策略直写", Toast.LENGTH_SHORT).show()
                return@buildChipSection
            }
            E03DriveModeController.setClimate(strategy) { ok ->
                if (!ok) Toast.makeText(context, "空调策略写入未响应（请确认车辆处于点火状态）", Toast.LENGTH_SHORT).show()
            }
        }

        escDot = View(context)
        escStateTv = Ui.text(context, "关闭", 17f, gp.textMuted, bold = true)
        escCard = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setPadding(24, 16, 22, 16)
            oemAttachTactilePress(this)
            setOnClickListener {
                val snap = E03DriveModeController.snapshot()
                if (!snap.escSupported) {
                    Toast.makeText(context, "当前固件暂未开放 ESC 运动模式桌面直写", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val target = !snap.escSportOn
                E03DriveModeController.setEscSport(target) { ok ->
                    if (!ok) {
                        Toast.makeText(context, "ESC 运动模式切换未响应（请确认车辆处于点火驻车/行驶允许态）", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        val escCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        escCol.addView(Ui.text(context, "ESC 运动模式", 20.5f, gp.textMain, bold = true), Ui.linear(-1, -2))
        escCol.addView(Ui.text(context, "放宽车身稳定介入阈值，提升动态驾驶乐趣", 15f, gp.textMuted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, Ui.linear(-1, -2).apply { topMargin = 6 })
        escCard.addView(escCol, Ui.linear(0, -2, 1f).apply { rightMargin = 12 })

        val escStatusBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(escDot, Ui.linear(7, 7).apply { rightMargin = 8 })
            addView(escStateTv, Ui.linear(-2, -2))
        }
        escCard.addView(escStatusBox, Ui.linear(-2, -2))

        bottomTuningRow.addView(climateBox, Ui.linear(0, -2, 1f))
        bottomTuningRow.addView(escCard, Ui.linear(0, -1, 1f).apply { leftMargin = 16 })
        panel.addView(bottomTuningRow, Ui.linear(-1, -2).apply { topMargin = 16 })

        bind(E03DriveModeController.snapshot())
    }

    private fun rebuildModeCards(modes: List<Int>) {
        val currentIds = modeCards.map { it.modeId }
        if (currentIds == modes && modeCards.isNotEmpty()) return
        modeRow.removeAllViews()
        modeCards.clear()
        modes.forEachIndexed { idx, modeId ->
            val dot = View(context)
            val titleTv = Ui.text(context, E03DriveModeController.modeTitle(modeId), 24f, gp.textMain, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val subTv = Ui.text(context, E03DriveModeController.modeSubtitle(modeId), 15f, gp.textMuted).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }
            val topLine = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(titleTv, Ui.linear(0, -2, 1f))
                addView(dot, Ui.linear(8, 8))
            }
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setPadding(24, 16, 22, 16)
                oemAttachTactilePress(this)
                setOnClickListener {
                    E03DriveModeController.selectDriveMode(modeId) { ok, msg ->
                        if (!ok) {
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                addView(topLine, Ui.linear(-1, -2))
                addView(subTv, Ui.linear(-1, -2).apply { topMargin = 8 })
            }
            modeCards.add(ModeCardHolder(modeId, card, dot, titleTv, subTv))
            modeRow.addView(
                card,
                Ui.linear(0, -1, 1f).apply {
                    if (idx > 0) leftMargin = 14
                },
            )
        }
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

    fun bind(snap: E03DriveModeController.Snapshot) {
        rebuildModeCards(snap.availableModes)
        val activeNorm = DriveMode.normalizeModeId(snap.activeMode)
        val isSport = activeNorm == DriveMode.SELECTION_SPORT
        val isCustom = activeNorm == DriveMode.SELECTION_CUSTOM
        val activeTone = if (isSport) gp.warm else gp.accent
        val activeSoft = if (isSport) 0x24F59E0B else gp.accentSoft
        val activeBorder = if (isSport) 0x66F59E0B else gp.accentBorder

        val modeTitle = E03DriveModeController.modeTitle(activeNorm)
        activePillTv.text = if (snap.busy) "切换中 · $modeTitle" else "当前 · ${modeTitle}模式"
        activePillTv.setTextColor(activeTone)
        activePillTv.background = oemCardBg(context, activeSoft, activeBorder, oemDp(context, 999))

        for (holder in modeCards) {
            val selected = holder.modeId == activeNorm
            val cardSport = holder.modeId == DriveMode.SELECTION_SPORT
            val dotColor = if (cardSport) gp.warm else gp.accent
            val borderColor = if (cardSport) 0x70F59E0B else gp.accentBorder
            if (selected) {
                holder.card.background = oemCardBg(context, gp.selectedNeutralBg, borderColor, oemDp(context, 20))
                holder.titleTv.setTextColor(Color.WHITE)
                holder.subTv.setTextColor(gp.textSub)
                holder.dot.background = oemPillBg(dotColor, 99f)
                holder.dot.alpha = 1f
            } else {
                holder.card.background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
                holder.titleTv.setTextColor(gp.textMain)
                holder.subTv.setTextColor(gp.textMuted)
                holder.dot.background = oemPillBg(0x2EFFFFFF, 99f)
                holder.dot.alpha = 0.8f
            }
        }

        if (isCustom) {
            customHintTv.text = "当前处于个性化模式，子项修改实时作用于整车"
            customHintTv.setTextColor(gp.accent)
        } else {
            customHintTv.text = "预设随时可调，切至「个性化」模式后应用组合"
            customHintTv.setTextColor(gp.textMuted)
        }

        propulsionBox.alpha = if (snap.propulsionSupported) 1f else 0.48f
        steeringBox.alpha = if (snap.steeringSupported) 1f else 0.48f
        climateBox.alpha = if (snap.climateSupported) 1f else 0.48f
        escCard.alpha = if (snap.escSupported) 1f else 0.48f

        styleChips(propulsionChips, snap.propulsion)
        styleChips(steeringChips, snap.steering)
        styleChips(climateChips, snap.climate)
        styleEscCard(snap.escSportOn)
    }

    private fun styleEscCard(on: Boolean) {
        if (on) {
            escCard.background = oemCardBg(context, gp.selectedNeutralBg, 0x70F59E0B, oemDp(context, 20))
            escStateTv.text = "已开启"
            escStateTv.setTextColor(gp.warm)
            escDot.background = oemPillBg(gp.warm, 99f)
        } else {
            escCard.background = oemTitaniumKeyBg(context, gp, primary = false, radiusDp = 20)
            escStateTv.text = "已关闭"
            escStateTv.setTextColor(gp.textMuted)
            escDot.background = oemPillBg(0x33FFFFFF, 99f)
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
        E03DriveModeController.addListener(listener)
        E03DriveModeController.refreshAsync()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        E03DriveModeController.removeListener(listener)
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
