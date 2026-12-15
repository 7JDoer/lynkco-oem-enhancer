package com.cardesk.launcher.oem

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.cardesk.launcher.core.CardStyle
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.Glass
import com.cardesk.launcher.core.Skin

/**
 * Dock 毛玻璃统一样式（桌面羽化条 & 其它应用里的 Dock 底板共用，保证两处像素一致）。
 *
 * 参照用户给的样张：几乎不加白雾，主体就是高斯模糊后的壁纸本色，一直延续到屏幕底边。
 */
internal object DockGlassStyle {
    /** 羽化段占整条（羽化 + 原厂底栏）的比例节点。 */
    val STOPS = floatArrayOf(0f, 0.45f, 1f)

    /** 模糊壁纸的不透明度遮罩（DST_IN）。 */
    val MASK = intArrayOf(0x00000000, 0xD8000000.toInt(), 0xFF000000.toInt())

    private val DAY_TINT = intArrayOf(0x00FFFFFF, 0x12FFFFFF, 0x2EF7F5FA)
    private val NIGHT_TINT = intArrayOf(0x000C1018, 0x2A0C1018, 0x5C0C1018)

    fun tint(night: Boolean, scale: Float): IntArray {
        val raw = if (night) NIGHT_TINT else DAY_TINT
        return IntArray(raw.size) { CardStyle.scaleAlpha(raw[it], scale) }
    }

    /** 底栏最底部那一档的色罩（应用内 Dock 底板只覆盖原厂底栏区域，用它即可与桌面完全一致）。 */
    fun bottomTint(night: Boolean, scale: Float): Int = tint(night, scale).last()
}

/**
 * 其它应用前台时垫在原厂 `CarNavigationBar` 正下方的 Dock 毛玻璃底板。
 *
 * 背景：RRO 把 `navibar_bg` 改成全透明后，原厂底栏透出的是**当前应用窗口**自己的
 * `navigationBarColor`（多媒体 wecarflow 为纯黑 → 底栏图标是纯黑像素 → 完全看不见）。
 * XCSystemUIPlugin 只在 SystemUI 启动时读一次 `navibar_bg`，运行时切 RRO 无效，
 * 所以改为由桌面进程在应用前台时补一块与桌面同款的模糊壁纸底板。
 *
 * 层级：本 ROM 把**所有**窗口的 `mBaseLayer` 都强制成 21000（实测各系统窗口类型一律压住底栏），
 * 叠放顺序只看「谁先加入窗口栈」。因此本窗口一旦加入就必然在底栏之上，
 * 必须让底栏重排一次 —— 重启 SystemUI 后 `CarNavigationBar` 重新加入窗口栈，落到本窗口上面。
 * 显示前用 dumpsys 校验层级，不满足就保持隐藏并重试，绝不盖住底栏图标。
 * 不可触摸、不可聚焦，完全不影响底栏点击。
 */
internal class OemAppDockBackdrop {

    private var hostCtx: Context? = null
    private var wm: WindowManager? = null
    private var view: BackdropView? = null
    private var attached = false
    private var wantShown = false
    private var navHidden = false
    /** 底栏可见性与 Home 键层级回调（复用同一次 dumpsys，零额外开销）。 */
    var onNavBarSnapshot: ((navVisible: Boolean, homeAboveNav: Boolean) -> Unit)? = null
    /** null = 尚未校验；true = 已确认位于底栏之下；false = 底栏重排后仍不满足。 */
    @Volatile
    private var zOrderSafe: Boolean? = null
    @Volatile
    private var restartAttempts: Int = 0
    @Volatile
    private var restartGaveUp: Boolean = false
    @Volatile
    private var lastVerifyMs: Long = 0L
    @Volatile
    private var verifying: Boolean = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "cardesk-dock-zorder").apply { isDaemon = true }
    }

    /** 应用前台期间持续复检：SystemUI 若自行重启，底栏会排到底板之上，必须重新校验。 */
    private val recheck = object : Runnable {
        override fun run() {
            if (!wantShown) return
            if (restartGaveUp) return
            verifyOrApply()
            val nextInterval = if (zOrderSafe == true && !navHidden) RECHECK_STABLE_INTERVAL_MS else RECHECK_INTERVAL_MS
            main.postDelayed(this, nextInterval)
        }
    }

    /** 绑定宿主上下文并立刻把窗口插进窗口栈（先加入，才能靠「底栏重排」落到它下面）。 */
    fun bindHost(ctx: Context) {
        if (hostCtx === ctx) return
        hostCtx = ctx
        wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        zOrderSafe = null
        restartAttempts = 0
        restartGaveUp = false
        attach(ctx)
    }

    fun show(navHeightPx: Int) {
        wantShown = true
        val ctx = hostCtx ?: return
        if (navHeightPx <= 0) return
        if (!attached) attach(ctx)
        val v = view ?: return
        runCatching {
            wm?.updateViewLayout(v, buildParams(ctx, navHeightPx))
            v.invalidate()
        }.onFailure { Log.w(TAG, "update app dock backdrop failed", it) }
        verifyOrApply()
        main.removeCallbacks(recheck)
        if (!restartGaveUp) {
            main.postDelayed(recheck, RECHECK_INTERVAL_MS)
        }
    }

    fun hide() {
        wantShown = false
        main.removeCallbacks(recheck)
        applyVisibility()
    }

    fun invalidate() {
        view?.invalidate()
    }

    /**
     * RRO 已启用（底栏已透明）后调用：确认本窗口位于底栏之下，不满足就重启 SystemUI 让底栏重排。
     */
    fun ensureBelowNavBar() {
        val ctx = hostCtx ?: return
        if (!attached) attach(ctx)
        verifyZOrder()
    }

    private fun attach(ctx: Context) {
        if (attached) return
        val sysNavH = runCatching {
            val resId = ctx.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
        }.getOrDefault(0)
        val navH = if (sysNavH > 0) {
            sysNavH
        } else {
            (OemTargetProfile.dockHeightDp * ctx.resources.displayMetrics.density + 0.5f).toInt()
        }
        if (navH <= 0) return
        val v = view ?: BackdropView(ctx).also { view = it }
        runCatching {
            v.visibility = View.GONE
            wm?.addView(v, buildParams(ctx, navH))
            attached = true
        }.onFailure { Log.w(TAG, "attach app dock backdrop failed", it) }
    }

    /** 窗口一旦加入就留在栈里：重排失败只隐藏不摘除（摘除再加入会回到最顶层）。 */
    private fun verifyOrApply() {
        if (verifying || restartGaveUp) {
            applyVisibility()
            return
        }
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastVerifyMs < VERIFY_COOLDOWN_MS) {
            applyVisibility()
            return
        }
        verifyZOrder()
    }

    /**
     * 窗口先以 GONE 加入，再用 `dumpsys window windows`（自上而下列出）确认本窗口排在
     * `CarNavigationBar` 之后（即在其下方）才允许显示；否则立即隐藏并重启 SystemUI 让底栏重排。
     */
    private fun verifyZOrder() {
        if (verifying) return
        verifying = true
        lastVerifyMs = android.os.SystemClock.uptimeMillis()
        worker.execute {
            var navVisible = true
            var homeAboveNav = true
            val safe = runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("/system/bin/dumpsys", "window", "windows"))
                try {
                    runCatching { p.outputStream.close() }
                    val lines = p.inputStream.bufferedReader().use { it.readLines() }
                    runCatching { p.errorStream.close() }
                    p.waitFor()
                    var mine = -1
                    var nav = -1
                    var homeBtn = -1
                    var curIsNav = false
                    lines.forEach { line ->
                        val t = line.trim()
                        if (t.startsWith("Window #")) {
                            val idx = t.substringAfter("Window #").substringBefore(' ').toIntOrNull() ?: return@forEach
                            curIsNav = t.contains("CarNavigationBar")
                            if (mine < 0 && t.contains(WINDOW_TITLE)) mine = idx
                            if (nav < 0 && curIsNav) nav = idx
                            if (homeBtn < 0 && t.contains(OemDockHomeButton.WINDOW_TITLE)) homeBtn = idx
                            return@forEach
                        }
                        // 底栏窗口自己的可见态：0 = VISIBLE，其余（GONE/INVISIBLE）都算「底栏不在屏上」。
                        // 应用进沉浸式把底栏收起来时，我们的底板必须跟着收，
                        // 否则那块模糊壁纸就盖在应用内容的底部（用户反馈「打开应用后被 Dock 遮挡」）。
                        if (curIsNav && t.startsWith("mViewVisibility=")) {
                            // 这一行后面还跟着 mHaveFrame / mObscured，只能取第一个字段。
                            navVisible = t.substringAfter("=").substringBefore(' ').trim()
                                .let { it == "0" || it == "0x0" }
                        }
                    }
                    Log.i(TAG, "zorder check mine=$mine nav=$nav homeBtn=$homeBtn navVisible=$navVisible lines=${lines.size}")
                    if (nav < 0) navVisible = false
                    homeAboveNav = homeBtn >= 0 && (nav < 0 || homeBtn < nav)
                    mine >= 0 && nav >= 0 && mine > nav
                } finally {
                    runCatching { p.destroy() }
                }
            }.onFailure {
                Log.w(TAG, "zorder check failed", it)
            }.getOrDefault(false)
            main.post {
                verifying = false
                onNavBarSnapshot?.invoke(navVisible, homeAboveNav)
                if (navVisible != !navHidden) {
                    navHidden = !navVisible
                    Log.i(TAG, "navbar visibility changed hidden=$navHidden")
                }
                if (!navVisible) {
                    // 底栏不在屏上：底板跟着隐藏，且**不要**为它去重启 SystemUI。
                    applyVisibility()
                    return@post
                }
                if (safe) {
                    restartAttempts = 0
                    restartGaveUp = false
                    zOrderSafe = true
                    applyVisibility()
                    return@post
                }
                zOrderSafe = false
                applyVisibility()
                if (restartAttempts < MAX_RESTART_ATTEMPTS) {
                    restartAttempts++
                    Log.i(TAG, "above navbar, restarting SystemUI attempt=$restartAttempts")
                    restartSystemUi()
                    main.postDelayed({ verifyZOrder() }, RESTART_WAIT_MS)
                } else {
                    restartGaveUp = true
                    main.removeCallbacks(recheck)
                    Log.w(TAG, "zorder check gave up after $restartAttempts attempts; keeping backdrop hidden to avoid SystemUI crash loop")
                }
            }
        }
    }

    /** 让底栏重排：仅在非 820A 目标使用；820A 上 `am crash` 会触发 SystemUI PluginManagerImpl 崩溃保护导致 XCSystemUIPlugin/360 图标消失，严禁调用。 */
    private fun restartSystemUi() {
        if (OemTargetProfile.targetId == "820a") {
            Log.i(TAG, "skip am crash SystemUI on 820a to protect XCSystemUIPlugin / 360 icon")
            return
        }
        worker.execute {
            runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("/system/bin/am", "crash", "com.android.systemui"))
                try {
                    runCatching { p.outputStream.close() }
                    runCatching { p.inputStream.close() }
                    runCatching { p.errorStream.close() }
                    p.waitFor()
                } finally {
                    runCatching { p.destroy() }
                }
            }.onFailure { Log.w(TAG, "restart SystemUI failed", it) }
        }
    }

    private fun applyVisibility() {
        val v = view ?: return
        val vis = if (wantShown && !navHidden && zOrderSafe == true) View.VISIBLE else View.GONE
        if (v.visibility != vis) v.visibility = vis
    }

    @Suppress("DEPRECATION")
    private fun buildParams(ctx: Context, navH: Int): WindowManager.LayoutParams {
        val real = android.util.DisplayMetrics()
        wm?.defaultDisplay?.getRealMetrics(real)
        val screenH = if (real.heightPixels > 0) real.heightPixels else ctx.resources.displayMetrics.heightPixels + navH
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            navH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = screenH - navH
            setTitle(WINDOW_TITLE)
            windowAnimations = 0
        }
    }

    private inner class BackdropView(ctx: Context) : View(ctx) {
        private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        private val tintPaint = Paint()
        private val srcRect = Rect()
        private val dstRect = RectF()

        init {
            @Suppress("DEPRECATION")
            setOnSystemUiVisibilityChangeListener { flags ->
                val hidden = (flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION) != 0
                if (hidden != navHidden) {
                    navHidden = hidden
                    applyVisibility()
                }
            }
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val scale = (Skin.dockOpacity / 100f).coerceIn(0f, 1f)
            val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val bd: Bitmap? = Glass.backdrop
            if (bd != null && !bd.isRecycled && bd.width > 0 && bd.height > 0) {
                val srcH = (bd.height * (h / Design.H)).toInt().coerceIn(1, bd.height)
                srcRect.set(0, bd.height - srcH, bd.width, bd.height)
                dstRect.set(0f, 0f, w, h)
                bmpPaint.alpha = (255 * scale).toInt().coerceIn(0, 255)
                canvas.drawBitmap(bd, srcRect, dstRect, bmpPaint)
            } else {
                // 模糊底图尚未生成：退化为与日夜匹配的实色磨砂底，绝不透出应用的黑色导航栏底
                tintPaint.shader = null
                tintPaint.color = if (night) 0xFF1A1F28.toInt() else 0xFFEDEFF3.toInt()
                canvas.drawRect(0f, 0f, w, h, tintPaint)
            }
            tintPaint.shader = null
            tintPaint.color = DockGlassStyle.bottomTint(night, scale)
            canvas.drawRect(0f, 0f, w, h, tintPaint)
        }
    }

    private companion object {
        const val TAG = "OemAppDockBackdrop"
        const val WINDOW_TITLE = "CardeskAppDockBackdrop"
        const val MAX_RESTART_ATTEMPTS = 2
        const val RESTART_WAIT_MS = 9000L
        const val VERIFY_COOLDOWN_MS = 5000L
        const val RECHECK_INTERVAL_MS = 15_000L
        const val RECHECK_STABLE_INTERVAL_MS = 60_000L
    }
}
