package com.cardesk.launcher.ui.dialogs

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.SeekBar
import android.widget.Toast
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.Shape
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.net.TransferFormat
import com.cardesk.launcher.core.update.AppUpdate
import com.cardesk.launcher.core.update.R2Release
import com.cardesk.launcher.oem.widgets.OemPillProgressBar
import com.cardesk.launcher.oem.widgets.oemAttachTactilePress
import com.cardesk.launcher.oem.widgets.oemCardBg
import com.cardesk.launcher.oem.widgets.oemDp
import com.cardesk.launcher.ui.Ui
import com.cardesk.launcher.ui.anim.Motion
import com.cardesk.launcher.ui.anim.MotionSpec
import com.cardesk.launcher.ui.pressFeedback
import kotlin.math.roundToInt

/**
 * 主题色选择：预设色块 + 色相滑杆 + 预览。
 * 结果写入 `prefs.accentColor`，LauncherView 用它覆盖 Palette 的强调色。
 *
 * 重绘：面板 1040×**660** 摆在 (440,170)，
 * 标题 38px bold (40,34)，8 个预设色块 150×150 圆角 28
 * （left = 60 + c*190、top = 150 + r*190，选中项 4px accent 描边），
 * 1px 分割线 (60,540) 宽 920，「自定义」标签 (60,568)，hex 输入框 (60,596) 920 宽。
 */
class ColorPickerDialog(
    context: Context,
    pal: Palette,
    private val initial: Int,
    title: String = "强调色",
    private val defaultColor: Int = Skin.ACCENT,
) : DialogSheet(context, pal, 1040, 700, title, 440, 140) {

    var onPicked: ((Int) -> Unit)? = null

    private var hue: Float = hsvOf(initial)[0]
    private var sat: Float = hsvOf(initial)[1].takeIf { it > 0.01f } ?: 0.85f
    private var picked = initial
    private var updatingHex = false

    private val swatch = View(context)
    private val hueLabel = Ui.text(context, "", 20f, glassPal.textSub)
    private lateinit var seek: SeekBar
    private lateinit var hexInput: EditText

    private var swatchColor = initial

    /** 8 个高频精选色（覆盖 4 套 OEM 主题色 + 纯白/柔青/翡翠/暖红）。 */
    private val presets = listOf(
        0xFFFFFFFF.toInt(), 0xFF3E6AE1.toInt(), 0xFFFF6B2B.toInt(), 0xFFF2B84B.toInt(),
        0xFF9B87F5.toInt(), 0xFF38BDF8.toInt(), 0xFF34D399.toInt(), 0xFFF25F6E.toInt(),
    )

    private val presetDots = mutableListOf<View>()
    private val presetStrokeWidth = FloatArray(presets.size)

    init {
        addTitle(title, 34f, 40, 32)

        val actions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actions.addView(
            chip("恢复默认", sizePx = 20f, padH = 20, padV = 14) {
                val from = picked
                picked = defaultColor
                syncHsvFromPicked()
                Logx.event(
                    LogTags.SETTING,
                    "主题色恢复默认",
                    "from" to String.format("#%06X", from and 0xFFFFFF),
                    "to" to String.format("#%06X", defaultColor and 0xFFFFFF),
                )
                refreshPresetBorders()
                refreshWithNudge()
            },
            LinearLayout.LayoutParams(-2, 54).apply { rightMargin = 12 },
        )
        actions.addView(
            chip("取消", sizePx = 20f, padH = 20, padV = 14) { onClose?.invoke() },
            LinearLayout.LayoutParams(-2, 54).apply { rightMargin = 12 },
        )
        actions.addView(
            primaryButton("应用", 22f) {
                Logx.event(
                    LogTags.SETTING,
                    "应用主题色",
                    "color" to String.format("#%06X", picked and 0xFFFFFF),
                    "hue" to hue.toInt(),
                )
                onPicked?.invoke(picked)
            },
            LinearLayout.LayoutParams(-2, 54),
        )
        placeEnd(actions, 36, 26)

        val hueRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        hueRow.addView(Ui.text(context, "色相", 21f, glassPal.textSub), LinearLayout.LayoutParams(64, -2))
        seek = SeekBar(context).apply {
            max = 360
            progress = hue.toInt()
            progressTintList = android.content.res.ColorStateList.valueOf(glassPal.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(glassPal.accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val from = picked
                    hue = progress.toFloat()
                    picked = Color.HSVToColor(floatArrayOf(hue, sat, 0.95f))
                    Logx.d(
                        LogTags.SETTING,
                        "调整主题色相",
                        "hue" to progress,
                        "from" to String.format("#%06X", from and 0xFFFFFF),
                        "to" to String.format("#%06X", picked and 0xFFFFFF),
                    )
                    refreshPresetBorders()
                    refresh()
                }

                override fun onStartTrackingTouch(bar: SeekBar?) = Unit

                override fun onStopTrackingTouch(bar: SeekBar?) {
                    Motion.nudge(hueLabel)
                }
            })
        }
        hueRow.addView(seek, LinearLayout.LayoutParams(500, 56))
        hueRow.addView(hueLabel, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 16 })
        hueRow.addView(swatch, LinearLayout.LayoutParams(52, 52).apply { leftMargin = 16 })
        place(hueRow, 60, 94, 920, 56)

        val dotRadius = oemDp(context, glassPal.cardRadiusDp)
        presets.forEachIndexed { index, color ->
            val selected = isPresetSelected(index)
            val dot = View(context).apply {
                background = Ui.round(
                    color,
                    dotRadius,
                    if (selected) PRESET_STROKE_PX else 1f,
                    if (selected) glassPal.accent else glassPal.border,
                )
                presetStrokeWidth[index] = if (selected) PRESET_STROKE_PX else 0f
                oemAttachTactilePress(this)
                setOnClickListener { dotView ->
                    val from = picked
                    picked = color
                    syncHsvFromPicked()
                    Logx.event(
                        LogTags.SETTING,
                        "选择预设主题色",
                        "from" to String.format("#%06X", from and 0xFFFFFF),
                        "to" to String.format("#%06X", color and 0xFFFFFF),
                    )
                    Motion.bump(dotView)
                    refreshPresetBorders()
                    refreshWithNudge()
                }
            }
            presetDots += dot
            val row = index / 4
            val col = index % 4
            place(dot, 60 + col * 190, 166 + row * 182, PRESET_SIZE, PRESET_SIZE)
        }

        addHairline(60, 538, 920)
        place(Ui.text(context, "自定义色值", 20f, glassPal.textSub), 60, 558)
        hexInput = EditText(context).apply {
            setText(String.format("#%06X", picked and 0xFFFFFF))
            setTextColor(glassPal.textMain)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 24f)
            background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.buttonRadiusDp))
            setPadding(20, 0, 20, 0)
            gravity = Gravity.CENTER_VERTICAL
            isSingleLine = true
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (updatingHex) return
                    val raw = s?.toString()?.trim()?.removePrefix("#") ?: ""
                    if (raw.length != 6) return
                    val v = raw.toIntOrNull(16) ?: return
                    picked = 0xFF000000.toInt() or v
                    syncHsvFromPicked()
                    refreshPresetBorders()
                    refresh(skipHex = true)
                }
            })
        }
        place(hexInput, 60, 596, 920, 64)

        refresh()
    }

    private fun syncHsvFromPicked() {
        val hsv = hsvOf(if (picked == 0) glassPal.accent else picked)
        hue = hsv[0]
        sat = hsv[1].takeIf { it > 0.01f } ?: 0.85f
        if (::seek.isInitialized) seek.progress = hue.toInt()
    }

    private fun refresh(skipHex: Boolean = false) {
        animateSwatch(picked)
        hueLabel.text = "色相 ${hue.toInt()}° · 饱和度 ${(sat * 100).toInt()}%"
        if (!skipHex && ::hexInput.isInitialized) {
            val formatted = String.format("#%06X", picked and 0xFFFFFF)
            if (hexInput.text?.toString() != formatted) {
                updatingHex = true
                hexInput.setText(formatted)
                hexInput.setSelection(formatted.length)
                updatingHex = false
            }
        }
    }

    /**
     * 刷新预览，并让读数顶一下。
     *
     * 「读数变了」是要被看见的 —— 数字直接换掉的话，
     * 余光根本抓不到「色相从 218 变成 240 了」。
     */
    private fun refreshWithNudge() {
        refresh()
        Motion.nudge(hueLabel)
    }

    /**
     * 预览色块渐变到目标颜色。
     *
     * 用 [Motion.animateProgress] + [MotionSpec.lerpColor]：
     * 每一帧把当前显示色插值到目标色，**就地改** drawable 的颜色
     * （换整个 drawable 会连圆角一起换掉，色块会「变形」一下）。
     */
    private fun animateSwatch(target: Int) {
        val from = swatchColor
        if (from == target) {
            // 颜色没变：把底色补上（第一次刷新时还没有 drawable）
            applySwatchColor(from)
            return
        }
        Motion.animateProgress(swatch, MotionSpec.STATE_BUMP_DURATION) { t ->
            swatchColor = MotionSpec.lerpColor(from, target, t)
            applySwatchColor(swatchColor)
        }
    }

    private fun applySwatchColor(color: Int) {
        val drawable = swatch.background as? GradientDrawable
        if (drawable == null) {
            swatch.background = Ui.round(color, SWATCH_RADIUS, 1f, glassPal.border)
            return
        }
        drawable.setColor(color)
    }

    private fun refreshPresetBorders() {
        val borderCol = glassPal.border
        val accentCol = glassPal.accent
        presetDots.forEachIndexed { index, dot ->
            val selected = isPresetSelected(index)
            val target = if (selected) PRESET_STROKE_PX else 1f
            val from = presetStrokeWidth[index]
            if (from == target) return@forEachIndexed
            val fromColor = if (from >= PRESET_STROKE_PX) accentCol else borderCol
            val toColor = if (selected) accentCol else borderCol
            Motion.animateProgress(
                dot,
                MotionSpec.STATE_BUMP_DURATION,
                onEnd = {
                    val drawable = dot.background as? GradientDrawable
                    drawable?.setStroke(target.toInt(), toColor)
                    presetStrokeWidth[index] = target
                },
            ) { t ->
                val width = (from + (target - from) * t).roundToInt().coerceAtLeast(1)
                val drawable = dot.background as? GradientDrawable
                drawable?.setStroke(width, MotionSpec.lerpColor(fromColor, toColor, t))
            }
        }
    }

    /** 预设色块的选中规则：与当前选中色 RGB 一致时高亮描边。 */
    private fun isPresetSelected(index: Int): Boolean =
        presets.getOrNull(index)?.let { (it and 0xFFFFFF) == (picked and 0xFFFFFF) } == true
}

private const val PRESET_SIZE = 150

/** 预设色块圆角（设计 px）。 */
private const val PRESET_RADIUS = 28f

/** 预设色块选中时的描边宽度（设计 px）。 */
private const val PRESET_STROKE_PX = 4f

/** 预览色块圆角（设计 px）。 */
private const val SWATCH_RADIUS = 12f

/**
 * 颜色 → HSV。
 *
 * 强制补 alpha（`color | 0xFF000000`），保证反推出来的色相是纯色相。
 */
private fun hsvOf(color: Int): FloatArray {
    val hsv = FloatArray(3)
    Color.colorToHSV(color or 0xFF000000.toInt(), hsv)
    return hsv
}

/**
 * 在线更新：拉 R2 上的更新清单 → 有新版本就下载并安装（重写，换源）。
 *
 * ## 更新源
 *
 * 读取 HTTPS 更新源（`ota.jdoer.com/oem-enhancer/e03/latest.json`），
 * 读出版本和安装包地址（强制 HTTPS + 64 位 SHA-256 校验）并与车机当前版本比对。
 *
 * 车机在国内访问 `api.github.com` 又慢又不稳，R2 走 Cloudflare 自己的 CDN。
 * 清单格式见 `core/update/R2Release.kt`。
 *
 * ## 检测时机：启动自动检测一次 + 手动
 *
 * 仅在用户主动打开本弹窗时检查更新（不在开机进桌面时自动请求或弹窗）；
 * 打开弹窗后自动发起检查，省去再手动点一次「检查更新」的多余操作。下载始终由用户确认后开始。
 *
 * ## 下载与安装
 *
 * 下载 → 校验长度和 SHA-256（清单给了才校验）→ 优先**静默安装**
 * （system 变体有 `INSTALL_PACKAGES`）；静默不行就退到系统安装器
 * （普通安装包唯一能走的路）。
 */
class UpdateDialog(
    context: Context,
    pal: Palette,
    private val autoDownload: R2Release? = null,
    private val channel: String = AppUpdate.CHANNEL_STABLE,
    private val autoCheckOnOpen: Boolean = true,
) :
    DialogSheet(context, pal, 880, 620, "在线更新") {

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile
    private var alive = true
    private var checking = false
    private var downloading = false

    private val status = Ui.text(
        context,
        if (autoDownload == null && autoCheckOnOpen) "状态：正在检查更新…" else "状态：尚未检查",
        22f,
        glassPal.textMain,
        bold = true,
    ).apply {
        fontFeatureSettings = "tnum"
        includeFontPadding = false
    }
    private val detail = Ui.text(
        context,
        if (autoDownload == null && autoCheckOnOpen) "正在获取最新版本清单，请稍候…" else "",
        20f,
        glassPal.textMain,
    ).apply { setLineSpacing(8f, 1f) }
    private val bar = OemPillProgressBar(context).apply {
        max = 100
        progress = 0
        setColors(glassPal.divider, glassPal.accent)
        visibility = View.INVISIBLE
    }
    private val footer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
    }
    private val checkBtn: TextView = chip("重新检查", active = false, sizePx = 22f, padH = 30, padV = 14) { check() }
    private val downloadBtn: TextView = primaryButton("下载并更新", 22f) {
        pendingRelease?.let { (rel, allowDowngrade) -> download(rel, allowDowngrade) }
    }.apply { visibility = View.GONE }
    private var pendingRelease: Pair<R2Release, Boolean>? = null

    init {
        val content = flowContent()
        content.addView(section("版本信息"))
        content.addView(
            line("当前版本：${AppUpdate.versionLabel(context)} · ${AppUpdate.channelLabel(channel)}"),
            Ui.linear(-1, -2).apply { topMargin = 4 },
        )
        content.addView(status, Ui.linear(-1, -2).apply { topMargin = 10 })

        val detailScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            background = oemCardBg(context, glassPal.softBg, glassPal.border, oemDp(context, glassPal.tileRadiusDp))
            setPadding(22, 18, 22, 18)
            addView(detail, FrameLayout.LayoutParams(-1, -2))
        }
        content.addView(detailScroll, Ui.linear(-1, 0, 1f, 0, 14))
        content.addView(bar, Ui.linear(-1, 14, 0f, 0, 14))
        content.addView(footer, Ui.linear(-1, 62, 0f, 0, 16))
        footer.addView(checkBtn, Ui.linear(-2, 60))
        footer.addView(downloadBtn, Ui.linear(-2, 60).apply { leftMargin = 14 })

        if (autoDownload != null) {
            handler.post {
                if (!alive) return@post
                onChecked(AppUpdate.CheckResult.Available(autoDownload, AppUpdate.versionLabel(context)))
                download(autoDownload)
            }
        } else if (autoCheckOnOpen) {
            setCheckEnabled(false)
            handler.post {
                if (!alive) return@post
                check()
            }
        }
    }

    private fun line(text: String): TextView =
        Ui.text(context, text, 20f, glassPal.textSub).apply { setLineSpacing(6f, 1f) }

    private fun setStatus(text: String) {
        if (status.text == text) return
        status.text = text
    }

    private fun setCheckEnabled(enabled: Boolean) {
        checkBtn.isEnabled = enabled
        checkBtn.alpha = if (enabled) 1f else 0.5f
    }

    private fun check() {
        if (checking || downloading) return
        checking = true
        setCheckEnabled(false)
        setStatus("状态：正在检查更新…")
        detail.text = "正在获取最新版本清单，请稍候…"
        bar.progress = 0
        bar.visibility = View.INVISIBLE
        pendingRelease = null
        downloadBtn.visibility = View.GONE
        Logx.event(
            LogTags.SETTING, "检查更新（手动触发）",
            "channel" to AppUpdate.channelLabel(channel),
            "url" to AppUpdate.manifestUrl(channel),
        )
        Thread {
            val result = AppUpdate.check(context, channel, allowBranchSwitch = true)
            handler.post {
                if (!alive) return@post
                checking = false
                setCheckEnabled(true)
                onChecked(result)
            }
        }.start()
    }

    private fun onChecked(result: AppUpdate.CheckResult) {
        when (result) {
            is AppUpdate.CheckResult.UpToDate -> {
                setStatus("状态：已是最新版本（${result.current}）")
                detail.text = "当前已安装最新版本：${result.latestVersion}，无需升级。"
            }
            is AppUpdate.CheckResult.Available -> {
                val r = result.release
                val asset = r.apk
                val target = AppUpdate.channelLabel(channel)
                val installed = AppUpdate.channelLabel(AppUpdate.installedChannel(context))
                if (result.branchSwitch) {
                    setStatus("状态：可切换到$target（${r.version}）")
                } else {
                    setStatus("状态：发现新版本 ${r.version}")
                }
                val notes = r.notes.trim()
                detail.text = buildString {
                    append(r.name.ifBlank { r.tag.ifBlank { r.version } })
                    if (asset != null && asset.size > 0) {
                        append("  ·  ").append(TransferFormat.bytes(asset.size))
                    }
                    if (result.branchSwitch) {
                        append("\n\n当前安装的是$installed，选中的是$target。跨通道可直接切换安装。")
                    }
                    if (notes.isNotEmpty()) append("\n\n$notes")
                }
                pendingRelease = r to result.branchSwitch
                downloadBtn.text = if (result.branchSwitch) "下载并切换" else "下载并更新"
                downloadBtn.visibility = View.VISIBLE
            }
            is AppUpdate.CheckResult.Failed -> {
                setStatus("状态：检查失败")
                detail.text = "${result.reason}\n\n请确认车机网络已连接后重试。"
            }
        }
    }

    private fun download(release: R2Release, allowDowngrade: Boolean = false) {
        if (downloading) return
        downloading = true
        dismissOnBackdropTap = false
        setCheckEnabled(false)
        setStatus("状态：正在下载更新包…")
        bar.visibility = View.VISIBLE
        bar.progress = 0
        downloadBtn.visibility = View.GONE
        Thread {
            val file = AppUpdate.download(context, release) { p ->
                handler.post {
                    if (!alive) return@post
                    bar.progress = p
                    setStatus("状态：正在下载更新包（$p%）")
                }
            }
            if (file == null) {
                handler.post {
                    if (!alive) return@post
                    downloading = false
                    dismissOnBackdropTap = true
                    setCheckEnabled(true)
                    setStatus("状态：下载失败")
                    detail.text = "安装包未能下载完成，请检查车机网络后点击重试。"
                    downloadBtn.text = "重试下载"
                    downloadBtn.visibility = View.VISIBLE
                }
                return@Thread
            }
            handler.post {
                if (!alive) return@post
                bar.progress = 100
                setStatus("状态：下载完成，正在安装…")
            }
            val result = AppUpdate.install(context, file, allowDowngrade)
            handler.post {
                if (!alive) return@post
                downloading = false
                dismissOnBackdropTap = true
                setCheckEnabled(true)
                onInstalled(result)
            }
        }.start()
    }

    private fun onInstalled(result: AppUpdate.InstallResult) {
        when (result) {
            AppUpdate.InstallResult.Silent -> {
                setStatus("状态：已提交静默安装")
                detail.text = "新版本正在后台静默安装，桌面将自动刷新生效。"
            }
            is AppUpdate.InstallResult.Installer -> {
                setStatus("状态：已转交系统安装器")
                detail.text = "安装包已准备就绪，请在弹出的系统安装界面确认即可。"
            }
            is AppUpdate.InstallResult.Fail -> {
                setStatus("状态：安装未完成")
                detail.text = result.reason
                downloadBtn.text = "重试下载"
                downloadBtn.visibility = View.VISIBLE
            }
        }
    }

    override fun onDetachedFromWindow() {
        alive = false
        handler.removeCallbacksAndMessages(null)
        super.onDetachedFromWindow()
    }
}

/** 重启确认：后台异步下发重启指令，不阻塞主线程，危险确认按钮使用 danger 语义色。 */
class RestartDialog(context: Context, pal: Palette) : DialogSheet(context, pal, 740, 360, "重启车机") {

    init {
        val content = flowContent()
        content.addView(
            Ui.text(context, "重启将关闭当前全部应用并重新启动车机系统，约需 40 秒。行车中请勿操作，确认现在重启吗？", 22f, glassPal.textMain).apply {
                setLineSpacing(8f, 1f)
            },
            Ui.linear(-1, -2).apply { topMargin = 8 },
        )
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        content.addView(footer, Ui.linear(-1, 64, 0f, 0, 28))
        footer.addView(chip("取消", sizePx = 22f, padH = 30, padV = 14) { onClose?.invoke() }, Ui.linear(-2, 58, 0f, 14))
        footer.addView(dangerButton("立即重启", 22f) {
            Logx.event(LogTags.SETTING, "确认重启车机")
            val appCtx = context.applicationContext
            onClose?.invoke()
            Thread({
                val ok = com.cardesk.launcher.core.SystemOps.reboot(appCtx) || runCatching {
                    Runtime.getRuntime().exec(arrayOf("su", "-c", "reboot")).waitFor() == 0
                }.getOrDefault(false)
                if (ok) {
                    Logx.i(LogTags.SETTING, "重启命令已下发")
                } else {
                    Logx.w(LogTags.SETTING, "重启命令下发失败：无系统重启权限")
                }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(
                        appCtx,
                        if (ok) "已发送重启指令" else "当前系统不支持一键重启，请长按电源键重启车机",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }, "cardesk-reboot").start()
        }, Ui.linear(-2, 58))
    }
}
