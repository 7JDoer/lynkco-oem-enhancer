package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.oem.widgets.oemPillBg
import com.cardesk.launcher.ui.Ui

/**
 * 桌面「快捷车控」自定义编辑面板（双栏一页式）。
 */
class SceneQuickControlsDialog(
    context: Context,
    pal: Palette,
    private val store: SceneQuickControls.Store,
) : DialogSheet(context, pal, 1500, 740, "自定义快捷车控", 210, 80) {

    var onChanged: ((List<String>) -> Unit)? = null

    private var slots: List<String> = SceneQuickControls.normalize(store.load())

    private val leftHeader: TextView = Ui.text(context, "", 22f, glassPal.textMain, bold = true)
    private val leftList: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val rightList: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
    }
    private val resetButton: TextView = chip("恢复默认", sizePx = 20f, onClick = { resetDefault() })

    init {
        addTitle(sizePx = 34f)
        addClose()

        place(
            Ui.text(
                context,
                "支持自定义 ${SceneQuickControls.MIN_SLOTS}~${SceneQuickControls.MAX_SLOTS} 个一键车控显示在桌面「快捷车控」卡片中。" +
                    "右侧勾选增删，左侧 ↑ / ↓ 自由排序。",
                20f,
                glassPal.textSub,
            ),
            40,
            92,
            panelWidth - 80,
            32,
        )

        // 左栏：已选槽位
        val leftX = 40
        val colTop = 142
        val leftW = 550
        place(leftHeader, leftX, colTop, leftW, 34)
        place(leftList, leftX, colTop + 44, leftW, 444)
        place(resetButton, leftX, panelHeight - 82, 180, 56)

        // 中间分隔竖线
        val divider = android.view.View(context).apply {
            setBackgroundColor(glassPal.divider)
        }
        place(divider, leftX + leftW + 24, colTop, 1, panelHeight - colTop - 36)

        // 右栏：全部分类可选车控（可滚动）
        val rightX = leftX + leftW + 48
        val rightW = panelWidth - rightX - 40
        place(
            Ui.text(context, "全部可用一键车控（${SceneQuickControls.ALL.size} 项）", 22f, glassPal.textMain, bold = true),
            rightX,
            colTop,
            rightW,
            34,
        )
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            overScrollMode = ScrollView.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(
                rightList,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        place(scroll, rightX, colTop + 44, rightW, panelHeight - colTop - 76)

        render()
    }

    fun toggleControl(id: String) {
        if (id in slots) {
            if (slots.size <= SceneQuickControls.MIN_SLOTS) {
                Toast.makeText(context, "快捷车控至少保留 ${SceneQuickControls.MIN_SLOTS} 项", Toast.LENGTH_SHORT).show()
                return
            }
            applySlots(SceneQuickControls.remove(slots, id), "移除", id)
        } else {
            if (slots.size >= SceneQuickControls.MAX_SLOTS) {
                Toast.makeText(
                    context,
                    "最多配置 ${SceneQuickControls.MAX_SLOTS} 个快捷车控，请先移除一个",
                    Toast.LENGTH_SHORT,
                ).show()
                return
            }
            applySlots(SceneQuickControls.add(slots, id), "添加", id)
        }
    }

    fun moveSlot(from: Int, to: Int) {
        if (to !in slots.indices || from == to) return
        applySlots(SceneQuickControls.swap(slots, from, to), "排序", "$from->$to")
    }

    private fun resetDefault() {
        store.resetDefault()
        slots = SceneQuickControls.DEFAULT_SLOTS
        Logx.event(LogTags.SETTING, "快捷车控恢复默认", "slots" to slots.joinToString(","))
        onChanged?.invoke(slots)
        render()
    }

    private fun applySlots(next: List<String>, action: String, detail: String) {
        slots = SceneQuickControls.normalize(next)
        store.save(slots)
        Logx.event(
            LogTags.SETTING,
            "桌面快捷车控变更",
            "action" to action,
            "detail" to detail,
            "slots" to slots.joinToString(","),
        )
        onChanged?.invoke(slots)
        render()
    }

    private fun render() {
        leftHeader.text = "当前卡片槽位（已选 ${slots.size}/${SceneQuickControls.MAX_SLOTS}）"
        renderLeftSlots()
        renderCatalog()
    }

    private fun renderLeftSlots() {
        leftList.removeAllViews()
        val gp = glassPal
        val rowR = oemDp(context, gp.tileRadiusDp)
        slots.forEachIndexed { index, id ->
            val def = SceneQuickControls.defOf(id) ?: return@forEachIndexed
            val row = FrameLayout(context).apply {
                background = oemCardBg(context, gp.softBg, gp.border, rowR)

                val badge = Ui.text(context, "${index + 1}", 20f, 0xFFFFFFFF.toInt(), bold = true).apply {
                    gravity = Gravity.CENTER
                    background = oemPillBg(gp.accent, oemDp(context, gp.buttonRadiusDp))
                }
                addView(
                    badge,
                    FrameLayout.LayoutParams(38, 38, Gravity.CENTER_VERTICAL or Gravity.START).apply {
                        leftMargin = 16
                    },
                )

                addView(
                    Ui.text(context, def.label, 23f, gp.textMain, bold = true).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply {
                        leftMargin = 68
                        topMargin = 16
                        rightMargin = 248
                    },
                )
                addView(
                    Ui.text(context, "${def.category.title} · ${def.description}", 18f, gp.textSub).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    },
                    FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply {
                        leftMargin = 68
                        topMargin = 50
                        rightMargin = 248
                    },
                )

                if (index > 0) {
                    addView(
                        chip("↑", sizePx = 24f, padH = 0, padV = 0, onClick = { moveSlot(index, index - 1) }),
                        FrameLayout.LayoutParams(54, 54, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 182
                        },
                    )
                }
                if (index < slots.size - 1) {
                    addView(
                        chip("↓", sizePx = 24f, padH = 0, padV = 0, onClick = { moveSlot(index, index + 1) }),
                        FrameLayout.LayoutParams(54, 54, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 120
                        },
                    )
                }
                if (slots.size > SceneQuickControls.MIN_SLOTS) {
                    addView(
                        chip("移除", sizePx = 20f, padH = 18, padV = 10, onClick = { toggleControl(id) }),
                        FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, 54, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                            rightMargin = 14
                        },
                    )
                }
            }
            leftList.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 94).apply {
                    bottomMargin = 12
                },
            )
        }
    }

    private fun renderCatalog() {
        rightList.removeAllViews()
        val selected = slots.toSet()
        val gp = glassPal
        for (cat in SceneQuickControls.Category.values()) {
            val items = SceneQuickControls.ALL.filter { it.category == cat }
            if (items.isEmpty()) continue

            rightList.addView(
                Ui.text(context, "${cat.title}（${items.size}）", 21f, gp.textSub, bold = true),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = if (rightList.childCount == 0) 0 else 18
                    bottomMargin = 10
                },
            )

            var i = 0
            while (i < items.size) {
                val pairRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                for (col in 0..1) {
                    val item = items.getOrNull(i + col)
                    if (item != null) {
                        val on = item.id in selected
                        val card = buildCatalogTile(item, on)
                        pairRow.addView(
                            card,
                            LinearLayout.LayoutParams(0, 92, 1f).apply {
                                if (col == 0) rightMargin = 12
                            },
                        )
                    } else {
                        pairRow.addView(
                            android.view.View(context),
                            LinearLayout.LayoutParams(0, 92, 1f),
                        )
                    }
                }
                rightList.addView(
                    pairRow,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply {
                        bottomMargin = 12
                    },
                )
                i += 2
            }
        }
    }

    private fun buildCatalogTile(def: SceneQuickControls.ControlDef, selected: Boolean): FrameLayout {
        val gp = glassPal
        val bgColor = if (selected) gp.accentSoft else gp.softBg
        val strokeColor = if (selected) gp.accentBorder else gp.border
        val tileR = oemDp(context, gp.tileRadiusDp)
        return FrameLayout(context).apply {
            background = oemCardBg(context, bgColor, strokeColor, tileR, strokeDp = if (selected) 2 else 1)
            isClickable = true
            oemAttachTactilePress(this)
            setOnClickListener { toggleControl(def.id) }

            addView(
                Ui.text(context, def.label, 22f, gp.textMain, bold = true).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply {
                    leftMargin = 18
                    topMargin = 16
                    rightMargin = 118
                },
            )
            addView(
                Ui.text(context, def.description, 18f, gp.textSub).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                },
                FrameLayout.LayoutParams(-1, -2, Gravity.TOP or Gravity.START).apply {
                    leftMargin = 18
                    topMargin = 48
                    rightMargin = 118
                },
            )

            val badgeText = if (selected) "已添加" else "+ 添加"
            val badgeBg = if (selected) gp.accent else gp.elevatedBg
            val badgeFg = if (selected) 0xFFFFFFFF.toInt() else gp.textSub
            addView(
                Ui.text(context, badgeText, 18f, badgeFg, bold = selected).apply {
                    gravity = Gravity.CENTER
                    background = oemPillBg(badgeBg, oemDp(context, gp.pillRadiusDp))
                },
                FrameLayout.LayoutParams(96, 40, Gravity.CENTER_VERTICAL or Gravity.END).apply {
                    rightMargin = 14
                },
            )
        }
    }

    companion object {
        fun fromPrefs(context: Context, pal: Palette): SceneQuickControlsDialog =
            SceneQuickControlsDialog(
                context,
                pal,
                SceneQuickControls.PrefsStore(Prefs(context.applicationContext)),
            )
    }
}
