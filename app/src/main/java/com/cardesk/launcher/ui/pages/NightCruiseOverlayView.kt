package com.cardesk.launcher.ui.pages

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.cardesk.launcher.core.media.ClusterLyricProjection
import com.cardesk.launcher.core.media.LyricTimeline
import com.cardesk.launcher.core.media.MediaText
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.media.PodcastDetector
import com.cardesk.launcher.core.media.TrackInfo
import com.cardesk.launcher.oem.widgets.oemDpInt
import com.cardesk.launcher.oem.widgets.oemText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 高速夜路「极暗夜航 / 纯黑息屏伴听」全屏纯黑覆盖层：
 * - `100%` `#000000` 纯黑背景消除中控大屏在无路灯高速上的漫反射眩光；
 * - 仅保留极低亮度冷石板灰时间（`HH:mm`，`tnum` 等宽数字，无秒针跳动）与当前音频微光伴听行；
 * - 每 60 秒做 `±8dp` 极微防眩/防残影像素慢移；
 * - **毫秒级安全退出**：屏幕任意位置 `ACTION_DOWN` 单指轻触立即唤醒（`< 16ms`），方控音量/切歌按键透传支持盲操。
 */
@SuppressLint("ViewConstructor")
class NightCruiseOverlayView(
    context: Context,
    private val onWakeRequested: (String) -> Unit,
) : FrameLayout(context), MusicController.Listener {

    private val centerStack: LinearLayout
    private val clockTv: TextView
    private val primaryAudioTv: TextView
    private val secondaryAudioTv: TextView
    private val hintTv: TextView

    private var attached = false
    private var driftStep = 0
    private val clockFmt = SimpleDateFormat("HH:mm", Locale.US)

    private val clockTicker = object : Runnable {
        override fun run() {
            if (!attached) return
            updateClockAndDrift()
            postDelayed(this, 15_000L)
        }
    }

    init {
        setBackgroundColor(Color.BLACK)
        isClickable = true
        isFocusable = true
        isFocusableInTouchMode = true
        keepScreenOn = false

        @Suppress("DEPRECATION")
        systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )

        centerStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(oemDpInt(context, 96), 0, oemDpInt(context, 96), 0)
        }

        clockTv = oemText(context, clockFmt.format(Date()), 64f, bold = false, tabularNums = true).apply {
            setTextColor(0xFF475263.toInt())
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            gravity = Gravity.CENTER
        }

        primaryAudioTv = oemText(context, "", 24f, bold = true).apply {
            setTextColor(0xFF5D6B80.toInt())
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }

        secondaryAudioTv = oemText(context, "", 16.5f, bold = false).apply {
            setTextColor(0xFF394353.toInt())
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        centerStack.addView(clockTv, LinearLayout.LayoutParams(-2, -2))
        centerStack.addView(primaryAudioTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 24)
        })
        centerStack.addView(secondaryAudioTv, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = oemDpInt(context, 10)
        })

        addView(centerStack, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        hintTv = oemText(context, "极暗夜航中 · 轻触屏幕任意位置或挂 R 档即刻唤醒", 14.5f, bold = false).apply {
            setTextColor(0xFF2D3644.toInt())
            gravity = Gravity.CENTER
            alpha = 0.9f
        }
        addView(
            hintTv,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = oemDpInt(context, 42)
            },
        )
    }

    private val dimHintRunnable = Runnable {
        if (attached) {
            hintTv.animate().alpha(0.45f).setDuration(800L).start()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        updateClockAndDrift()
        MusicController.get().addListener(this)
        renderAudio(MusicController.get().track, MusicController.get().lyric, MusicController.get().lyricIndex)
        removeCallbacks(clockTicker)
        postDelayed(clockTicker, 15_000L)
        removeCallbacks(dimHintRunnable)
        postDelayed(dimHintRunnable, 4_000L)
        post { runCatching { requestFocus() } }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        attached = false
        removeCallbacks(clockTicker)
        removeCallbacks(dimHintRunnable)
        MusicController.get().removeListener(this)
    }

    override fun onMediaChanged(track: TrackInfo?) {
        val mc = MusicController.get()
        post { renderAudio(track, mc.lyric, mc.lyricIndex) }
    }

    override fun onLyricChanged(timeline: LyricTimeline?, index: Int, wipe: Float) {
        val mc = MusicController.get()
        post { renderAudio(mc.track, timeline, index) }
    }

    private fun updateClockAndDrift() {
        clockTv.text = clockFmt.format(Date())
        driftStep = (driftStep + 1) % 20
        // 每分钟步进一次极微位移（±8dp），肉眼无感但保护液晶分子与夜间视觉舒适度
        if (driftStep % 4 == 0) {
            val phase = (driftStep / 4) % 4
            val dxDp = when (phase) {
                1 -> 6
                3 -> -6
                else -> 0
            }
            val dyDp = when (phase) {
                0 -> -5
                2 -> 5
                else -> 0
            }
            centerStack.translationX = oemDpInt(context, dxDp).toFloat()
            centerStack.translationY = oemDpInt(context, dyDp).toFloat()
        }
    }

    private fun renderAudio(track: TrackInfo?, timeline: LyricTimeline?, lyricIndex: Int) {
        val t = track
        val cleanTitle = t?.title?.trim().orEmpty()
            .takeUnless { it.isEmpty() || MediaText.isPlaceholderTrackTitle(it) || it == "暂无播放" }
            .orEmpty()
        if (t == null || cleanTitle.isEmpty()) {
            primaryAudioTv.text = "静音伴航"
            primaryAudioTv.visibility = View.VISIBLE
            secondaryAudioTv.text = ""
            secondaryAudioTv.visibility = View.GONE
            return
        }

        val isPodcast = PodcastDetector.isPodcastOrSpoken(t)
        val lyricOverlay = ClusterLyricProjection.evaluate(
            enabled = true,
            track = t,
            timeline = timeline,
            lyricIndex = lyricIndex,
        )

        if (!isPodcast && lyricOverlay.active) {
            if (primaryAudioTv.text.toString() != lyricOverlay.primaryLine) {
                primaryAudioTv.text = lyricOverlay.primaryLine
            }
            primaryAudioTv.visibility = View.VISIBLE
            val sub = lyricOverlay.secondaryLine
            if (secondaryAudioTv.text.toString() != sub) {
                secondaryAudioTv.text = sub
            }
            secondaryAudioTv.visibility = if (sub.isNotEmpty()) View.VISIBLE else View.GONE
        } else {
            val prefix = if (t.playing) "" else "已暂停 · "
            val headline = prefix + cleanTitle
            if (primaryAudioTv.text.toString() != headline) {
                primaryAudioTv.text = headline
            }
            primaryAudioTv.visibility = View.VISIBLE
            val artist = t.artist.trim().takeUnless {
                it.equals("unknown", ignoreCase = true) ||
                    it.equals("not provided", ignoreCase = true) ||
                    it == "未知歌手"
            }.orEmpty()
            if (secondaryAudioTv.text.toString() != artist) {
                secondaryAudioTv.text = artist
            }
            secondaryAudioTv.visibility = if (artist.isNotEmpty()) View.VISIBLE else View.GONE
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            onWakeRequested("touch")
            return true
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        // 放行方控媒体与音量按键，支持夜航息屏盲操切歌/调音量；返回键或主页键立即唤醒退出
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_ESCAPE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                onWakeRequested("key:$code")
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
