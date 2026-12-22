package com.cardesk.launcher.oem.widgets

import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * 原生领克桌面「手机融合应用」增强卡片（支持 1×2 与 1×1 双尺寸、日夜模式自动切换）。
 *
 * 通过跨进程 `content://com.lynkco.carlink.fusion/{state,apps,icon/<id>}` 实时读取
 * `lynkco-carlink` 的连接状态、配对码、手机融合应用列表及真 PNG 图标；
 * 点击任意手机应用直接全屏投屏该 App，不干扰仪表独立高德导航。
 */
class OemCarLinkFusionCard(
    context: Context,
    initialNight: Boolean,
    private val compact: Boolean = false,
) : LinearLayout(context), OemThemeRefreshable {

    private var themeVersion: Int = OemThemeConfig.version

    data class FusionState(
        val installed: Boolean = false,
        val connected: Boolean = false,
        val deviceName: String = "",
        val phase: String = "",
        val pinCode: String = "",
        val appCount: Int = 0,
        val navigating: Boolean = false,
    )

    data class FusionAppItem(
        val appId: Int,
        val label: String,
        val packageName: String,
        val category: Int,
        val icon: Bitmap?,
    )

    private var night: Boolean = initialNight
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExec = Executors.newSingleThreadExecutor()
    private val iconCache = HashMap<Int, Bitmap>()

    private val headerBadge: OemHeaderBadge
    private val titleView: TextView
    private val statusPill: TextView
    private val bodyContainer: LinearLayout

    private var latestState = FusionState()
    private var latestApps: List<FusionAppItem> = emptyList()
    private var receiverRegistered = false
    private var observerRegistered = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            refreshAsync()
        }
    }

    private val contentObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            refreshAsync()
        }
    }

    private val periodicRefresh = object : Runnable {
        override fun run() {
            if (isAttachedToWindow) {
                refreshAsync()
                mainHandler.postDelayed(this, 8000L)
            }
        }
    }

    init {
        orientation = VERTICAL
        isClickable = true
        val padH = oemDpInt(context, if (compact) 16 else 20)
        val padV = oemDpInt(context, if (compact) 14 else 18)
        setPadding(padH, padV, padH, padV)

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerBadge = OemHeaderBadge(
            context,
            OemIcon.APPS_GRID,
            sizeDp = if (compact) 30 else 36,
            iconDp = if (compact) 18 else 22,
        )
        titleView = oemText(context, "手机融合", if (compact) 21f else 25f, bold = true)
        statusPill = oemText(context, "检测中…", if (compact) 17f else 18f, bold = true).apply {
            setPadding(oemDpInt(context, 14), oemDpInt(context, 6), oemDpInt(context, 14), oemDpInt(context, 6))
            oemAttachTactilePress(this)
            setOnClickListener { openCarLinkHome() }
        }
        header.addView(headerBadge)
        header.addView(titleView, LayoutParams(0, -2, 1f).apply { leftMargin = oemDpInt(context, 10) })
        header.addView(statusPill)
        addView(header, LayoutParams(-1, -2))

        bodyContainer = LinearLayout(context).apply { orientation = VERTICAL }
        addView(
            bodyContainer,
            LayoutParams(-1, 0, 1f).apply { topMargin = oemDpInt(context, if (compact) 10 else 14) },
        )

        applyTheme()
        renderBody()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!receiverRegistered) {
            runCatching {
                context.registerReceiver(stateReceiver, IntentFilter(ACTION_FUSION_STATE_CHANGED))
                receiverRegistered = true
            }
        }
        if (!observerRegistered) {
            runCatching {
                context.contentResolver.registerContentObserver(URI_APPS, true, contentObserver)
                context.contentResolver.registerContentObserver(URI_STATE, true, contentObserver)
                observerRegistered = true
            }
        }
        refreshAsync()
        mainHandler.removeCallbacks(periodicRefresh)
        mainHandler.postDelayed(periodicRefresh, 8000L)
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(periodicRefresh)
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(stateReceiver) }
            receiverRegistered = false
        }
        if (observerRegistered) {
            runCatching { context.contentResolver.unregisterContentObserver(contentObserver) }
            observerRegistered = false
        }
        super.onDetachedFromWindow()
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        refreshTheme()
    }

    override fun refreshTheme(force: Boolean) {
        val nowNight = oemIsNight(context)
        val nowVer = OemThemeConfig.version
        if (force || nowNight != night || nowVer != themeVersion) {
            night = nowNight
            themeVersion = nowVer
            applyTheme()
            renderBody()
        }
    }

    private fun pal(): OemGlassPalette = OemGlassPalette.of(night)

    private fun applyTheme() {
        val p = pal()
        background = oemSurfaceBg(context, p)
        headerBadge.applyPalette(p)
        titleView.setTextColor(p.textMain)
        statusPill.setTextColor(if (latestState.connected) p.accent else p.textSub)
        statusPill.background = oemCardBg(
            context,
            if (latestState.connected) p.accentSoft else p.softBg,
            if (latestState.connected) p.accent else p.border,
            oemDp(context, 14),
        )
    }

    private fun refreshAsync() {
        ioExec.execute {
            val st = queryFusionState()
            val apps = if (st.connected) queryFusionApps() else emptyList()
            mainHandler.post {
                latestState = st
                latestApps = apps
                applyTheme()
                renderBody()
            }
        }
    }

    private fun queryFusionState(): FusionState {
        val installed = runCatching {
            context.packageManager.getPackageInfo(CARLINK_PKG, 0)
            true
        }.getOrDefault(false)
        if (!installed) return FusionState(installed = false)
        return runCatching {
            context.contentResolver.query(URI_STATE, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    FusionState(
                        installed = true,
                        connected = c.getInt(c.getColumnIndexOrThrow("connected")) == 1,
                        deviceName = c.getString(c.getColumnIndexOrThrow("device_name")).orEmpty(),
                        phase = c.getString(c.getColumnIndexOrThrow("phase")).orEmpty(),
                        pinCode = c.getString(c.getColumnIndexOrThrow("pin_code")).orEmpty(),
                        appCount = c.getInt(c.getColumnIndexOrThrow("app_count")),
                        navigating = c.getInt(c.getColumnIndexOrThrow("navigating")) == 1,
                    )
                } else {
                    FusionState(installed = true)
                }
            } ?: FusionState(installed = true)
        }.getOrDefault(FusionState(installed = true))
    }

    private fun queryFusionApps(): List<FusionAppItem> {
        val list = ArrayList<FusionAppItem>()
        runCatching {
            context.contentResolver.query(URI_APPS, null, null, null, null)?.use { c ->
                val idxId = c.getColumnIndexOrThrow("app_id")
                val idxLabel = c.getColumnIndexOrThrow("label")
                val idxPkg = c.getColumnIndexOrThrow("package_name")
                val idxCat = c.getColumnIndexOrThrow("category")
                val idxIcon = c.getColumnIndexOrThrow("has_icon")
                while (c.moveToNext()) {
                    val id = c.getInt(idxId)
                    val label = c.getString(idxLabel).orEmpty().ifBlank { "App $id" }
                    val pkg = c.getString(idxPkg).orEmpty()
                    val cat = c.getInt(idxCat)
                    val hasIcon = c.getInt(idxIcon) == 1
                    val bmp = if (hasIcon) loadIconCached(id) else null
                    list += FusionAppItem(id, label, pkg, cat, bmp)
                }
            }
        }
        return list
    }

    private fun loadIconCached(appId: Int): Bitmap? {
        iconCache[appId]?.let { return it }
        return runCatching {
            val uri = Uri.parse("content://$AUTHORITY/icon/$appId")
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)?.also { bmp ->
                    iconCache[appId] = bmp
                }
            }
        }.getOrNull()
    }

    private fun renderBody() {
        val p = pal()
        bodyContainer.removeAllViews()

        statusPill.text = when {
            !latestState.installed -> "未安装 CarLink"
            latestState.connected && latestApps.isNotEmpty() -> "已融合 · ${latestApps.size} 项"
            latestState.connected -> "手机已连接"
            latestState.pinCode.isNotBlank() && latestState.pinCode != "------" -> "配对码 ${latestState.pinCode}"
            else -> "等待手机连接"
        }

        if (!latestState.connected || latestApps.isEmpty()) {
            renderDisconnectedView(p)
            return
        }

        // Connected with live Fusion Apps!
        val cols = if (compact) 2 else 3
        val rows = if (compact) 2 else 3
        val maxItems = cols * rows
        // Prioritize real apps (skip id=10 手机镜像 in the top grid unless few apps exist)
        val displayApps = latestApps
            .filter { it.appId != 10 && it.appId != 2 }
            .ifEmpty { latestApps }
            .take(maxItems)

        val gridWrap = LinearLayout(context).apply { orientation = VERTICAL }
        for (r in 0 until rows) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            for (c in 0 until cols) {
                val idx = r * cols + c
                val item = displayApps.getOrNull(idx)
                val tile = if (item != null) {
                    buildAppTile(item, p, compact)
                } else {
                    View(context)
                }
                row.addView(
                    tile,
                    LayoutParams(0, -1, 1f).apply {
                        if (c > 0) leftMargin = oemDpInt(context, if (compact) 8 else 10)
                    },
                )
            }
            gridWrap.addView(
                row,
                LayoutParams(-1, 0, 1f).apply {
                    if (r > 0) topMargin = oemDpInt(context, if (compact) 8 else 10)
                },
            )
        }
        bodyContainer.addView(gridWrap, LayoutParams(-1, 0, 1f))

        if (!compact) {
            val btnR = oemDp(context, p.buttonRadiusDp)
            val footer = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val btnAll = oemText(context, "全部融合应用 (${latestApps.size})", 18f, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = oemDpInt(context, 52)
                setTextColor(p.textMain)
                background = oemCardBg(context, p.softBg, p.border, btnR)
                setPadding(oemDpInt(context, 16), oemDpInt(context, 10), oemDpInt(context, 16), oemDpInt(context, 10))
                oemAttachTactilePress(this)
                setOnClickListener { showAllFusionAppsDialog() }
            }
            val btnCast = oemText(context, "投屏页", 18f, bold = true).apply {
                gravity = Gravity.CENTER
                minHeight = oemDpInt(context, 52)
                setTextColor(p.accent)
                background = oemCardBg(context, p.accentSoft, p.accentBorder, btnR)
                setPadding(oemDpInt(context, 18), oemDpInt(context, 10), oemDpInt(context, 18), oemDpInt(context, 10))
                oemAttachTactilePress(this)
                setOnClickListener { openCarLinkProjection() }
            }
            footer.addView(btnAll, LayoutParams(0, -2, 1f))
            footer.addView(btnCast, LayoutParams(-2, -2).apply { leftMargin = oemDpInt(context, 10) })
            bodyContainer.addView(footer, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 12) })
        }
    }

    private fun renderDisconnectedView(p: OemGlassPalette) {
        val box = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            setPadding(oemDpInt(context, 16), oemDpInt(context, 14), oemDpInt(context, 16), oemDpInt(context, 14))
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, p.tileRadiusDp))
        }
        val mainText = when {
            !latestState.installed -> "请先安装 Lynk&Co CarLink"
            latestState.connected -> "已连接手机（点击进入投屏）"
            latestState.pinCode.isNotBlank() && latestState.pinCode != "------" ->
                "配对码  ${latestState.pinCode}"
            else -> "连接手机后自动融合应用"
        }
        val tvMain = oemText(context, mainText, if (compact) 20f else 24f, bold = true).apply {
            gravity = Gravity.CENTER
            setTextColor(p.textMain)
        }
        val tvSub = oemText(
            context,
            if (latestState.connected) "小米 CarWith / ICCOA 1.x 模式" else "支持 vivo 2.0 融合应用 & 小米 CarWith",
            if (compact) 17f else 18f,
        ).apply {
            gravity = Gravity.CENTER
            setTextColor(p.textSub)
        }
        val btn = oemText(
            context,
            if (latestState.connected) "进入投屏画面" else "打开 CarLink 配对",
            if (compact) 18f else 19f,
            bold = true,
        ).apply {
            gravity = Gravity.CENTER
            minHeight = oemDpInt(context, 52)
            setTextColor(p.accent)
            background = oemCardBg(context, p.accentSoft, p.accentBorder, oemDp(context, p.buttonRadiusDp))
            setPadding(oemDpInt(context, 22), oemDpInt(context, 10), oemDpInt(context, 22), oemDpInt(context, 10))
            oemAttachTactilePress(this)
            setOnClickListener {
                if (latestState.connected) openCarLinkProjection() else openCarLinkHome()
            }
        }
        box.addView(tvMain)
        box.addView(tvSub, LayoutParams(-2, -2).apply { topMargin = oemDpInt(context, 6) })
        box.addView(btn, LayoutParams(-2, -2).apply { topMargin = oemDpInt(context, if (compact) 10 else 16) })
        bodyContainer.addView(box, LayoutParams(-1, 0, 1f))
    }

    private fun buildAppTile(item: FusionAppItem, p: OemGlassPalette, isCompact: Boolean): LinearLayout {
        val iconSize = oemDpInt(context, if (isCompact) 44 else 56)
        return LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            isClickable = true
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, p.tileRadiusDp))
            setPadding(oemDpInt(context, 8), oemDpInt(context, 8), oemDpInt(context, 8), oemDpInt(context, 8))
            oemAttachTactilePress(this)
            setOnClickListener { launchFusionApp(item) }

            if (item.icon != null) {
                val iv = ImageView(context).apply {
                    setImageBitmap(item.icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                addView(iv, LayoutParams(iconSize, iconSize))
            } else {
                val badge = oemText(context, item.label.take(1), if (isCompact) 20f else 24f, bold = true).apply {
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    background = oemCardBg(context, p.accent, p.accent, oemDp(context, p.buttonRadiusDp))
                }
                addView(badge, LayoutParams(iconSize, iconSize))
            }

            val tv = oemText(context, item.label, if (isCompact) 17f else 18f, bold = true).apply {
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(p.textMain)
            }
            addView(tv, LayoutParams(-1, -2).apply { topMargin = oemDpInt(context, 6) })
        }
    }

    private fun showAllFusionAppsDialog() {
        val p = pal()
        val dialog = Dialog(context).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        val panel = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(oemDpInt(context, 30), oemDpInt(context, 24), oemDpInt(context, 30), oemDpInt(context, 24))
            background = oemSurfaceBg(context, p, radiusDp = p.cardRadiusDp, elevated = true)
        }
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tvTitle = oemText(context, "手机融合应用 (${latestApps.size}) · 点击直投中控", 28f, bold = true).apply {
            setTextColor(p.textMain)
        }
        val btnClose = oemText(context, "关闭", 20f, bold = true).apply {
            gravity = Gravity.CENTER
            minHeight = oemDpInt(context, 54)
            setTextColor(p.textMain)
            background = oemCardBg(context, p.softBg, p.border, oemDp(context, p.buttonRadiusDp))
            setPadding(oemDpInt(context, 24), oemDpInt(context, 10), oemDpInt(context, 24), oemDpInt(context, 10))
            oemAttachTactilePress(this)
            setOnClickListener { dialog.dismiss() }
        }
        header.addView(tvTitle, LayoutParams(0, -2, 1f))
        header.addView(btnClose)
        panel.addView(header)

        val grid = GridLayout(context).apply {
            columnCount = 6
            setPadding(0, oemDpInt(context, 18), 0, oemDpInt(context, 8))
        }
        for (item in latestApps) {
            val tile = buildAppTile(item, p, isCompact = false).apply {
                setOnClickListener {
                    dialog.dismiss()
                    launchFusionApp(item)
                }
            }
            grid.addView(
                tile,
                GridLayout.LayoutParams().apply {
                    width = 0
                    height = oemDpInt(context, 132)
                    columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                    setMargins(oemDpInt(context, 6), oemDpInt(context, 6), oemDpInt(context, 6), oemDpInt(context, 6))
                },
            )
        }
        val scroll = ScrollView(context).apply { addView(grid) }
        panel.addView(scroll, LayoutParams(-1, oemDpInt(context, 520)))

        dialog.setContentView(panel)
        dialog.window?.setLayout(oemDpInt(context, 1180), WindowManager.LayoutParams.WRAP_CONTENT)
        runCatching { dialog.show() }
    }

    private fun launchFusionApp(item: FusionAppItem) {
        val intent = Intent(ACTION_LAUNCH_FUSION_APP).apply {
            setClassName(CARLINK_PKG, "$CARLINK_PKG.ui.ProjectionActivity")
            putExtra(EXTRA_APP_ID, item.appId)
            putExtra(EXTRA_PACKAGE_NAME, item.packageName)
            putExtra(EXTRA_LABEL, item.label)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val ok = runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
        if (!ok) {
            Toast.makeText(context, "无法启动 ${item.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openCarLinkHome() {
        val intent = context.packageManager.getLaunchIntentForPackage(CARLINK_PKG)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
        } else {
            Toast.makeText(context, "未安装 Lynk&Co CarLink", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openCarLinkProjection() {
        val intent = Intent().apply {
            setClassName(CARLINK_PKG, "$CARLINK_PKG.ui.ProjectionActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(intent); true }.getOrDefault(false)) return
        openCarLinkHome()
    }

    companion object {
        private const val CARLINK_PKG = "com.lynkco.carlink"
        private const val AUTHORITY = "com.lynkco.carlink.fusion"
        private val URI_STATE: Uri = Uri.parse("content://$AUTHORITY/state")
        private val URI_APPS: Uri = Uri.parse("content://$AUTHORITY/apps")
        private const val ACTION_FUSION_STATE_CHANGED = "com.lynkco.carlink.ACTION_FUSION_STATE_CHANGED"
        private const val ACTION_LAUNCH_FUSION_APP = "com.lynkco.carlink.ACTION_LAUNCH_FUSION_APP"
        private const val EXTRA_APP_ID = "extra_app_id"
        private const val EXTRA_PACKAGE_NAME = "extra_package_name"
        private const val EXTRA_LABEL = "extra_label"
    }
}
