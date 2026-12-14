package com.cardesk.launcher.oem

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.HomeForeground
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 820A 底部原厂 Dock 栏左侧按键组：`[Home 键 | 应用抽屉键]`（与 E03 原厂布局保持一致）。
 *
 * 实现方式：
 * - 通过 820A 专属 RRO（`oem-dock-glass-overlay-820a.apk`）将原厂 `XCSystemUIPlugin` 最左侧的
 *   `@drawable/ic_panel_app` 覆盖为全透明，保留完整毛玻璃底栏透出效果；
 * - 本悬浮窗口覆盖 `x = 40..271px`（高 `navH = 96px`），位于 `CarNavigationBar` 之上：
 *   - 左侧槽位（中心 `x = 87.5px`，原应用抽屉位置）：**Home 返回桌面键**；
 *   - 右侧槽位（中心 `x = 223px`，与右侧媒体/导航键 135px 镜像对称）：**应用抽屉键**（打开 `ecarx.launcher3/.AppPane`）；
 * - `CarNavigationBar` 隐藏（沉浸模式 / 360 环影）时自动跟随隐藏；SystemUI 重启后自动重排置顶；
 * - 仅在 `OemTargetProfile.targetId == "820a"` 启用（E03 原厂底栏已是 `[Home | 应用抽屉]`）。
 */
internal class OemDockHomeButton {

    private var hostCtx: Context? = null
    private var wm: WindowManager? = null
    private var view: DockLeftKeysView? = null
    private var attached = false
    private var navVisible = true
    private var navHeightPx = 0
    /** 已在桌面时点击 Home 键的回调（例如平滑翻回第 1 页），返回 true 表示已消费。 */
    var onAlreadyHome: (() -> Boolean)? = null
    @Volatile
    private var checkingZOrder = false
    @Volatile
    private var lastZCheckMs = 0L
    private val main = Handler(Looper.getMainLooper())

    fun bindHost(ctx: Context) {
        if (!isEnabledForTarget()) return
        if (hostCtx === ctx && attached) return
        hostCtx = ctx
        wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        attach(ctx)
        ensureAboveNavBar(force = true)
    }

    /** 宿主回到前台 / 主题切换时刷新图标颜色并校验层级。 */
    fun refresh() {
        if (!isEnabledForTarget()) return
        val ctx = hostCtx ?: return
        if (!attached) attach(ctx)
        view?.invalidate()
        ensureAboveNavBar(force = false)
    }

    /** 一键卸载或退出时立即移除底栏 Home/抽屉浮层。 */
    fun release() {
        main.removeCallbacksAndMessages(null)
        val v = view ?: return
        view = null
        attached = false
        runCatching { wm?.removeViewImmediate(v) }
    }

    /**
     * 复用 [OemAppDockBackdrop] 的 `dumpsys window windows` 扫描结果，零额外开销同步底栏可见性与层级。
     */
    fun onNavBarSnapshot(barVisible: Boolean, homeAboveNav: Boolean) {
        if (!isEnabledForTarget()) return
        main.post {
            navVisible = barVisible
            applyVisibility()
            if (barVisible && !homeAboveNav) {
                bringAboveNavBar()
            }
        }
    }

    /** 主动校验是否位于 `CarNavigationBar` 之上（如桌面 resume 或 SystemUI 重启后）。 */
    fun ensureAboveNavBar(force: Boolean = false) {
        if (!isEnabledForTarget()) return
        if (checkingZOrder) return
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastZCheckMs < Z_CHECK_COOLDOWN_MS) return
        checkingZOrder = true
        lastZCheckMs = now
        Thread {
            var barVisible = true
            var homeAboveNav = true
            runCatching {
                val p = Runtime.getRuntime().exec(arrayOf("/system/bin/dumpsys", "window", "windows"))
                val lines = p.inputStream.bufferedReader().readLines()
                p.waitFor()
                var homeIdx = -1
                var navIdx = -1
                var curIsNav = false
                for (raw in lines) {
                    val t = raw.trim()
                    if (t.startsWith("Window #")) {
                        val idx = t.substringAfter("Window #").substringBefore(' ').toIntOrNull() ?: continue
                        curIsNav = t.contains("CarNavigationBar")
                        if (homeIdx < 0 && t.contains(WINDOW_TITLE)) homeIdx = idx
                        if (navIdx < 0 && curIsNav) navIdx = idx
                        continue
                    }
                    if (curIsNav && t.startsWith("mViewVisibility=")) {
                        barVisible = t.substringAfter("=").substringBefore(' ').trim()
                            .let { it == "0" || it == "0x0" }
                    }
                }
                if (navIdx < 0) barVisible = false
                homeAboveNav = homeIdx >= 0 && (navIdx < 0 || homeIdx < navIdx)
            }.onFailure {
                Log.w(TAG, "zorder check failed", it)
            }
            main.post {
                checkingZOrder = false
                navVisible = barVisible
                applyVisibility()
                if (barVisible && !homeAboveNav) {
                    bringAboveNavBar()
                }
            }
        }.start()
    }

    private fun attach(ctx: Context) {
        if (attached) return
        val navH = resolveNavHeightPx(ctx)
        if (navH <= 0) return
        navHeightPx = navH
        val v = view ?: DockLeftKeysView(ctx).also { view = it }
        val w = wm ?: return
        runCatching {
            addWindowWithPreferredType(w, v, ctx, navH)
            attached = true
            applyVisibility()
            Log.i(TAG, "attached 820A dock left keys (Home + AppDrawer) navH=$navH type=$activeWindowType")
        }.onFailure {
            Log.w(TAG, "attach dock left keys failed", it)
        }
    }

    /** 摘除后重新加入窗口栈，使本按键组立刻排到 `CarNavigationBar` 之上。 */
    private fun bringAboveNavBar() {
        val ctx = hostCtx ?: return
        val w = wm ?: return
        val v = view ?: return
        val navH = resolveNavHeightPx(ctx).takeIf { it > 0 } ?: navHeightPx
        if (navH <= 0) return
        runCatching {
            if (attached) {
                runCatching { w.removeViewImmediate(v) }
                attached = false
            }
            addWindowWithPreferredType(w, v, ctx, navH)
            attached = true
            applyVisibility()
            Log.i(TAG, "re-attached 820A dock left keys above CarNavigationBar type=$activeWindowType")
        }.onFailure {
            Log.w(TAG, "bringAboveNavBar failed", it)
        }
    }

    private var activeWindowType: Int = TYPE_NAVIGATION_BAR_PANEL

    /**
     * 优先使用 `TYPE_NAVIGATION_BAR_PANEL (2024)`：在 Android 9 实车 `PhoneWindowManager` 中，
     * 其窗口层（layer 24）严格高于 `TYPE_NAVIGATION_BAR`（layer 23）和 `TYPE_APPLICATION_OVERLAY`（layer 22），
     * 确保本按钮组在实车上稳定位于 `CarNavigationBar` 之上、不被原厂透明抽屉热区拦截触摸。
     */
    private fun addWindowWithPreferredType(w: WindowManager, v: View, ctx: Context, navH: Int) {
        val primary = runCatching {
            w.addView(v, buildParams(ctx, navH, TYPE_NAVIGATION_BAR_PANEL))
            activeWindowType = TYPE_NAVIGATION_BAR_PANEL
        }
        if (primary.isSuccess) return
        Log.w(TAG, "TYPE_NAVIGATION_BAR_PANEL rejected, fallback to TYPE_APPLICATION_OVERLAY", primary.exceptionOrNull())
        w.addView(v, buildParams(ctx, navH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY))
        activeWindowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    }

    private fun applyVisibility() {
        val v = view ?: return
        val vis = if (navVisible) View.VISIBLE else View.GONE
        if (v.visibility != vis) v.visibility = vis
    }

    private fun resolveNavHeightPx(ctx: Context): Int {
        val sysNavH = runCatching {
            val resId = ctx.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            if (resId > 0) ctx.resources.getDimensionPixelSize(resId) else 0
        }.getOrDefault(0)
        return if (sysNavH > 0) {
            sysNavH
        } else {
            (OemTargetProfile.dockHeightDp * ctx.resources.displayMetrics.density + 0.5f).toInt()
        }
    }

    @Suppress("DEPRECATION")
    private fun buildParams(ctx: Context, navH: Int, windowType: Int): WindowManager.LayoutParams {
        val real = DisplayMetrics()
        wm?.defaultDisplay?.getRealMetrics(real)
        val screenW = if (real.widthPixels > 0) real.widthPixels else ctx.resources.displayMetrics.widthPixels
        val screenH = if (real.heightPixels > 0) real.heightPixels else ctx.resources.displayMetrics.heightPixels + navH
        val scale = (screenW.toFloat() / Design.W).coerceIn(0.5f, 2f)
        val xStart = (WINDOW_LEFT_DESIGN_PX * scale + 0.5f).toInt().coerceAtLeast(0)
        val winW = (WINDOW_WIDTH_DESIGN_PX * scale + 0.5f).toInt().coerceAtLeast(120)
        return WindowManager.LayoutParams(
            winW,
            navH,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = xStart
            y = screenH - navH
            setTitle(WINDOW_TITLE)
            windowAnimations = 0
        }
    }

    private fun goHome(ctx: Context) {
        if (HomeForeground.isOnScreen) {
            val handled = runCatching { onAlreadyHome?.invoke() == true }.getOrDefault(false)
            if (handled) {
                Logx.i(LogTags.HOME, "820A Dock Home 键：已在桌面，滑回第 1 页")
                return
            }
        }
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            val opts = runCatching {
                ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
            }.getOrNull()
            if (opts != null) {
                ctx.startActivity(intent, opts)
            } else {
                ctx.startActivity(intent)
            }
            Logx.i(LogTags.HOME, "820A Dock Home 键触发返回桌面")
        }.onFailure {
            Log.w(TAG, "goHome failed", it)
        }
    }

    private fun openAppDrawer(ctx: Context) {
        runCatching {
            val intent = Intent().apply {
                component = ComponentName("ecarx.launcher3", "ecarx.launcher3.AppPane")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val opts = runCatching {
                ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle()
            }.getOrNull()
            if (opts != null) {
                ctx.startActivity(intent, opts)
            } else {
                ctx.startActivity(intent)
            }
            Logx.i(LogTags.HOME, "820A Dock 应用抽屉键触发打开 AppPane")
        }.onFailure {
            Log.w(TAG, "openAppDrawer failed", it)
        }
    }

    private fun isEnabledForTarget(): Boolean = OemTargetProfile.targetId == "820a"

    private inner class DockLeftKeysView(ctx: Context) : View(ctx) {
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val iconPath = Path()
        private val rectTmp = RectF()
        private var pressedSlot = SLOT_NONE

        init {
            isClickable = true
            contentDescription = "返回桌面与应用抽屉"
        }

        override fun onConfigurationChanged(newConfig: Configuration?) {
            super.onConfigurationChanged(newConfig)
            invalidate()
        }

        private fun hitSlot(x: Float, y: Float): Int {
            if (y < 0f || y > height.toFloat()) return SLOT_NONE
            val w = width.toFloat()
            if (w <= 0f) return SLOT_NONE
            val splitX = w * ((SLOT_SPLIT_X_DESIGN_PX - WINDOW_LEFT_DESIGN_PX) / WINDOW_WIDTH_DESIGN_PX)
            return when {
                x in 0f..splitX -> SLOT_HOME
                x in splitX..w -> SLOT_DRAWER
                else -> SLOT_NONE
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val slot = hitSlot(event.x, event.y)
                    if (slot == SLOT_NONE) return false
                    pressedSlot = slot
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val slot = hitSlot(event.x, event.y)
                    if (slot != pressedSlot) {
                        pressedSlot = slot
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val slot = hitSlot(event.x, event.y)
                    val active = pressedSlot
                    pressedSlot = SLOT_NONE
                    invalidate()
                    if (slot != SLOT_NONE && slot == active) {
                        when (slot) {
                            SLOT_HOME -> goHome(context)
                            SLOT_DRAWER -> openAppDrawer(context)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pressedSlot = SLOT_NONE
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return

            val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val baseColor = if (night) NIGHT_ICON_COLOR else DAY_ICON_COLOR

            val scale = (h / 96f).coerceIn(0.6f, 2f)
            val iconSize = 38f * scale
            strokePaint.strokeWidth = 3.2f * scale

            // 实车 112px 底栏中原厂 DockIconView（360 / 座椅 / 空调）垂直中心在 y=1032px（顶起 64px = h/2 + 8px）；
            // 模拟器 96px 底栏垂直中心也在 y=1032px（h/2 = 48px），据此对齐整条底栏中轴线。
            val cy = if (h > 100f) h * 0.5f + 8f else h * 0.5f
            val homeCx = w * ((HOME_CENTER_X_DESIGN_PX - WINDOW_LEFT_DESIGN_PX) / WINDOW_WIDTH_DESIGN_PX)
            val drawerCx = w * ((DRAWER_CENTER_X_DESIGN_PX - WINDOW_LEFT_DESIGN_PX) / WINDOW_WIDTH_DESIGN_PX)

            drawHomeIcon(canvas, homeCx, cy, iconSize, scale, baseColor, pressedSlot == SLOT_HOME)
            drawDrawerIcon(canvas, drawerCx, cy, iconSize, scale, baseColor, pressedSlot == SLOT_DRAWER)
        }

        private fun applyPaintColor(baseColor: Int, pressed: Boolean) {
            val alphaMul = if (pressed) 0.52f else 1f
            val baseAlpha = (baseColor ushr 24) and 0xFF
            val finalAlpha = (baseAlpha * alphaMul).toInt().coerceIn(0, 255)
            strokePaint.color = (finalAlpha shl 24) or (baseColor and 0x00FFFFFF)
        }

        private fun drawHomeIcon(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            iconSize: Float,
            scale: Float,
            baseColor: Int,
            pressed: Boolean,
        ) {
            applyPaintColor(baseColor, pressed)
            val half = iconSize * 0.5f

            canvas.save()
            if (pressed) canvas.scale(0.92f, 0.92f, cx, cy)

            val topY = cy - half + 1.5f * scale
            val roofEaveY = cy - half * 0.08f
            val botY = cy + half - 1.5f * scale
            val leftX = cx - half + 2.5f * scale
            val rightX = cx + half - 2.5f * scale
            val wallLeftX = cx - half * 0.72f
            val wallRightX = cx + half * 0.72f
            val doorHalfW = half * 0.28f
            val doorTopY = cy + half * 0.24f

            iconPath.reset()
            iconPath.moveTo(leftX, roofEaveY)
            iconPath.lineTo(cx, topY)
            iconPath.lineTo(rightX, roofEaveY)
            iconPath.moveTo(wallLeftX, roofEaveY - 1.5f * scale)
            iconPath.lineTo(wallLeftX, botY)
            iconPath.lineTo(cx - doorHalfW, botY)
            iconPath.lineTo(cx - doorHalfW, doorTopY)
            iconPath.lineTo(cx + doorHalfW, doorTopY)
            iconPath.lineTo(cx + doorHalfW, botY)
            iconPath.lineTo(wallRightX, botY)
            iconPath.lineTo(wallRightX, roofEaveY - 1.5f * scale)

            canvas.drawPath(iconPath, strokePaint)
            canvas.restore()
        }

        private fun drawDrawerIcon(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            iconSize: Float,
            scale: Float,
            baseColor: Int,
            pressed: Boolean,
        ) {
            applyPaintColor(baseColor, pressed)
            val half = iconSize * 0.5f
            val gap = 6.5f * scale
            val cell = (iconSize - gap) * 0.5f - 1.2f * scale
            val corner = 3.5f * scale

            canvas.save()
            if (pressed) canvas.scale(0.92f, 0.92f, cx, cy)

            val left0 = cx - half + 1.2f * scale
            val top0 = cy - half + 1.2f * scale
            val left1 = cx + gap * 0.5f
            val top1 = cy + gap * 0.5f

            rectTmp.set(left0, top0, left0 + cell, top0 + cell)
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint)
            rectTmp.set(left1, top0, left1 + cell, top0 + cell)
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint)
            rectTmp.set(left0, top1, left0 + cell, top1 + cell)
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint)
            rectTmp.set(left1, top1, left1 + cell, top1 + cell)
            canvas.drawRoundRect(rectTmp, corner, corner, strokePaint)

            canvas.restore()
        }
    }

    companion object {
        private const val TAG = "OemDockHomeButton"
        const val WINDOW_TITLE = "CardeskDockHomeButton"
        private const val SLOT_NONE = 0
        private const val SLOT_HOME = 1
        private const val SLOT_DRAWER = 2

        /**
         * 820A 实车左侧底栏布局（像素级等距）：
         * - Home 键：中心 48px（图标 27..69px，点击热区 14..89px）
         * - 应用抽屉键：中心 130px（图标 107..153px，点击热区 89..170px）
         * - 原厂 dock_app_1（360 环影）：190..257px
         * 净间距：Home→抽屉 = 38px，抽屉→360 = 37px，与 360 同处于中轴线 cy=1032px。
         */
        private const val TYPE_NAVIGATION_BAR_PANEL = 2024
        private const val HOME_CENTER_X_DESIGN_PX = 48f
        private const val DRAWER_CENTER_X_DESIGN_PX = 130f
        private const val SLOT_SPLIT_X_DESIGN_PX = 89f
        private const val WINDOW_LEFT_DESIGN_PX = 14f
        private const val WINDOW_WIDTH_DESIGN_PX = 156f
        private const val DAY_ICON_COLOR = 0xE614181F.toInt()
        private const val NIGHT_ICON_COLOR = 0xF2F2F5FA.toInt()
        private const val Z_CHECK_COOLDOWN_MS = 2000L
    }
}
