package com.cardesk.launcher.oem

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import com.cardesk.launcher.cluster.ClusterLyricsService
import com.cardesk.launcher.core.CardStyle
import com.cardesk.launcher.core.CustomWallpaper
import com.cardesk.launcher.core.Design
import com.cardesk.launcher.core.ImagePicker
import com.cardesk.launcher.core.Palette
import com.cardesk.launcher.core.Palettes
import com.cardesk.launcher.core.Prefs
import com.cardesk.launcher.core.ScheduledTask
import com.cardesk.launcher.core.SceneQuickApps
import com.cardesk.launcher.core.SceneQuickControls
import com.cardesk.launcher.core.Skin
import com.cardesk.launcher.core.VideoPicker
import com.cardesk.launcher.core.VideoWallpaper
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.media.MusicController
import com.cardesk.launcher.core.wallpaperstore.WallpaperKind
import com.cardesk.launcher.ui.ImagePickerOverlay
import com.cardesk.launcher.ui.SettingsOverlay
import com.cardesk.launcher.ui.VideoPickerOverlay
import com.cardesk.launcher.ui.dialogs.ColorPickerDialog
import com.cardesk.launcher.ui.dialogs.DialogSheet
import com.cardesk.launcher.ui.dialogs.RestartDialog
import com.cardesk.launcher.ui.dialogs.SceneQuickAppsDialog
import com.cardesk.launcher.ui.dialogs.SceneQuickControlsDialog
import com.cardesk.launcher.ui.dialogs.TaskEditorDialog
import com.cardesk.launcher.ui.dialogs.TaskListDialog
import com.cardesk.launcher.ui.dialogs.UpdateDialog
import com.cardesk.launcher.vehicle.VehicleController

/**
 * 原车桌面增强设置独立入口（桌面图标名称：`LynkScape增强设置`）。
 *
 * 复用 CarDesk 的 [SettingsOverlay]（开启 `oemEnhancedMode = true`），
 * 保持系统状态栏与原厂底部空调 Dock 常驻可见（不启用沉浸全屏）。
 */
class OemSettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var rootCanvas: FrameLayout
    private var settingsOverlay: SettingsOverlay? = null
    private var currentNight: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Logx.init(applicationContext)
        Logx.i(LogTags.HOME, "打开增强设置页", "target" to OemTargetProfile.targetId)
        OemCardEnhancer.restoreOemSystemBars(this)

        prefs = Prefs(applicationContext)
        ensureBackendReady()

        currentNight = resolveInitialNight()
        applyStatusBarTheme(currentNight)
        rootCanvas = FrameLayout(this).apply {
            background = createBackdropDrawable(currentNight)
        }
        setContentView(rootCanvas)
        rootCanvas.post {
            mountSettingsOverlay()
            openDialogFromIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        rootCanvas.post { openDialogFromIntent(intent) }
    }

    /** 长按桌面「快捷应用 / 快捷车控」卡片时直接弹出对应的编辑面板。 */
    private fun openDialogFromIntent(intent: Intent?) {
        when (intent?.getStringExtra(EXTRA_OPEN_DIALOG)) {
            DIALOG_QUICK_APPS -> showSceneQuickAppsDialog(resolvePalette())
            DIALOG_QUICK_CONTROLS -> showSceneQuickControlsDialog(resolvePalette())
        }
    }

    override fun onResume() {
        super.onResume()
        OemCardEnhancer.restoreOemSystemBars(this)
        applyStatusBarTheme(currentNight)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val newNight = (newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (newNight != currentNight) {
            val prevKey = settingsOverlay?.currentPageKey()
            currentNight = newNight
            applyStatusBarTheme(currentNight)
            mountSettingsOverlay(prevKey)
        }
    }

    private fun applyStatusBarTheme(night: Boolean) {
        runCatching {
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            @Suppress("DEPRECATION")
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS)
            window.statusBarColor = if (night) 0xFF0A1018.toInt() else 0xFFECF3FA.toInt()
            @Suppress("DEPRECATION")
            val vis = window.decorView.systemUiVisibility
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (night) {
                vis and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv()
            } else {
                vis or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
        }
    }

    override fun onBackPressed() {
        val top = rootCanvas.childCount
        if (top > 1) {
            val child = rootCanvas.getChildAt(top - 1)
            if (child is DialogSheet) {
                closeDialog(child)
                return
            }
        }
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_PICK_IMG_DAY, REQ_PICK_IMG_NIGHT -> {
                val uri = ImagePicker.extractUri(data) ?: run {
                    Toast.makeText(this, "未选择图片文件", Toast.LENGTH_SHORT).show()
                    return
                }
                val night = requestCode == REQ_PICK_IMG_NIGHT
                val ok = CustomWallpaper.importFromUri(applicationContext, uri, night = night)
                if (ok) {
                    prefs.wallpaperCustom = true
                    prefs.wallpaperDefaultDayNight = false
                    prefs.videoWallpaperEnabled = false
                    OemCardEnhancer.refreshWallpaperAndCards()
                    Toast.makeText(this, if (night) "夜间壁纸已导入" else "自定义壁纸已导入", Toast.LENGTH_SHORT).show()
                    settingsOverlay?.refreshWallpaperPage() ?: mountSettingsOverlay()
                } else {
                    Toast.makeText(this, "导入壁纸失败", Toast.LENGTH_SHORT).show()
                }
            }
            REQ_PICK_VIDEO_DAY, REQ_PICK_VIDEO_NIGHT -> {
                val uri = VideoPicker.extractUri(data) ?: run {
                    Toast.makeText(this, "未选择视频文件", Toast.LENGTH_SHORT).show()
                    return
                }
                val night = requestCode == REQ_PICK_VIDEO_NIGHT
                val ok = VideoWallpaper.importFromUri(applicationContext, uri, night = night)
                if (ok) {
                    prefs.videoWallpaperEnabled = true
                    OemCardEnhancer.refreshWallpaperAndCards()
                    Toast.makeText(this, if (night) "夜间动态壁纸已导入" else "动态壁纸已导入", Toast.LENGTH_SHORT).show()
                    settingsOverlay?.refreshWallpaperPage() ?: mountSettingsOverlay()
                } else {
                    Toast.makeText(this, "导入动态壁纸失败", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun ensureBackendReady() {
        runCatching {
            OemKeepAliveService.ensureStarted(applicationContext)
            VehicleController.init(applicationContext, prefs)
            MusicController.get().retain(applicationContext, "OemSettingsActivity")
            // 氛围灯开关就在这个设置页里：通道没接上的话，开关打开也写不到车机。
            OemCardEnhancer.ensureAmbientStarted(applicationContext)
            OemDayNightController.start(applicationContext)
        }
    }

    private fun createBackdropDrawable(night: Boolean): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.BL_TR,
            if (night) {
                intArrayOf(0xFF0A1018.toInt(), 0xFF0F1B24.toInt(), 0xFF0B272B.toInt())
            } else {
                intArrayOf(0xFFECF3FA.toInt(), 0xFFE4F2F6.toInt(), 0xFFCFECE7.toInt())
            },
        )

    private fun resolveInitialNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun resolvePalette(): Palette {
        val base = if (currentNight) Palettes.night else Palettes.day
        val accent = prefs.accentColor
        return if (accent != 0) base.copy(accent = accent) else base
    }

    private fun mountSettingsOverlay(initialPageKey: String? = null) {
        val pal = resolvePalette()
        val cardPal = CardStyle.apply(
            base = pal,
            color = prefs.cardColor,
            opacity = prefs.cardOpacity,
            radius = prefs.cardRadius,
            dockOpacity = prefs.dockOpacity,
        )
        CardStyle.applyRadius(prefs.cardRadius)
        Skin.apply(cardPal, dialogPal = pal, dockOpacity = prefs.dockOpacity)
        rootCanvas.removeAllViews()
        rootCanvas.background = createBackdropDrawable(currentNight)
        applyStatusBarTheme(currentNight)

        val canvasW = rootCanvas.width.toFloat().takeIf { it > 0f } ?: Design.W
        val canvasH = rootCanvas.height.toFloat().takeIf { it > 0f } ?: Design.H
        // 严格 1:1 等比缩放（scaleX == scaleY），按窗口实际高度自动换算 bottomReserve，
        // 彻底消除垂直压扁和多余底部留白。
        val uniformScale = (canvasW / Design.W).coerceAtLeast(0.1f)
        val effectiveDesignH = canvasH / uniformScale
        val dynamicReserve = (Design.H - effectiveDesignH).coerceIn(0f, Design.H / 2f)

        val overlay = SettingsOverlay(
            context = this,
            prefs = prefs,
            pal = pal,
            basePal = pal,
            bottomReserve = dynamicReserve,
            oemEnhancedMode = true,
        )
        overlay.onClose = { finish() }
        overlay.onApply = {
            applyLiveSettings()
            OemDayNightController.onConfigChanged(applicationContext)
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onToggleDayNight = {
            val targetNight = OemDayNightController.toggleGlobalNow(applicationContext)
            Toast.makeText(
                this,
                if (targetNight) "已切换全车夜间模式" else "已切换全车日间模式",
                Toast.LENGTH_SHORT,
            ).show()
            // 若部分环境未立即回调 onConfigurationChanged，保底同步设置页自身配色
            rootCanvas.postDelayed({
                if (!isFinishing && currentNight != targetNight) {
                    val prevKey = settingsOverlay?.currentPageKey()
                    currentNight = targetNight
                    applyStatusBarTheme(currentNight)
                    mountSettingsOverlay(prevKey)
                }
            }, 350L)
        }
        overlay.onDefaultMediaSource = { id ->
            prefs.defaultMusicSource = id
            prefs.musicSource = id
            MusicController.get().onDefaultMediaSourceChanged(id)
        }
        overlay.onVehicleSource = {
            VehicleController.reconnect(applicationContext, prefs)
        }
        overlay.onShowTasks = { showTasksDialog(pal) }
        overlay.onEditTask = { task -> showTaskEditorDialog(pal, task) }
        overlay.onShowClusterLyricColor = { slot -> showClusterColorPicker(pal, slot) }
        overlay.onShowUpdate = {
            val dialog = UpdateDialog(this, pal, channel = prefs.updateChannel)
            dialog.onClose = { closeDialog(dialog) }
            showDialog(dialog)
        }
        overlay.onShowRestart = {
            val dialog = RestartDialog(this, pal)
            dialog.onClose = { closeDialog(dialog) }
            showDialog(dialog)
        }

        // ---- 壁纸设置回调（静态预设 / 自定义照片 / 视频壁纸 / 在线壁纸） ----
        overlay.onWallpaperChange = { index ->
            prefs.wallpaper = index
            prefs.wallpaperCustom = false
            prefs.wallpaperDefaultDayNight = false
            prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onUseDefaultDayNightWallpaper = {
            prefs.wallpaperDefaultDayNight = true
            prefs.wallpaperCustom = false
            prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onImportWallpaper = { startImageImport(night = false, preferInApp = false) }
        overlay.onImportNightWallpaper = { startImageImport(night = true, preferInApp = false) }
        overlay.onPickWallpaper = { startImageImport(night = false, preferInApp = true) }
        overlay.onPickNightWallpaper = { startImageImport(night = true, preferInApp = true) }
        overlay.onUseCustomWallpaper = {
            prefs.wallpaperCustom = true
            prefs.wallpaperDefaultDayNight = false
            prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onDeleteCustomWallpaper = {
            CustomWallpaper.resetDay(applicationContext)
            if (!CustomWallpaper.has(applicationContext)) prefs.wallpaperCustom = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onDeleteCustomNightWallpaper = {
            CustomWallpaper.resetNight(applicationContext)
            if (!CustomWallpaper.has(applicationContext)) prefs.wallpaperCustom = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onWallpaperCarouselChange = { on ->
            OemCardEnhancer.resetWallpaperCarouselTimer()
            Toast.makeText(this, if (on) "壁纸轮播已开启" else "壁纸轮播已关闭", Toast.LENGTH_SHORT).show()
        }
        overlay.onVideoWallpaperChange = { on ->
            prefs.videoWallpaperEnabled = on
            OemCardEnhancer.refreshWallpaperAndCards()
            Toast.makeText(this, if (on) "动态壁纸已启用" else "动态壁纸已关闭", Toast.LENGTH_SHORT).show()
        }
        overlay.onImportVideoWallpaper = { startVideoImport(night = false, preferInApp = false) }
        overlay.onPickVideoWallpaper = { startVideoImport(night = false, preferInApp = true) }
        overlay.onDeleteVideoWallpaper = {
            VideoWallpaper.delete(applicationContext)
            if (!VideoWallpaper.has(applicationContext)) prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onImportNightVideoWallpaper = { startVideoImport(night = true, preferInApp = false) }
        overlay.onPickNightVideoWallpaper = { startVideoImport(night = true, preferInApp = true) }
        overlay.onDeleteNightVideoWallpaper = {
            VideoWallpaper.deleteNight(applicationContext)
            if (!VideoWallpaper.has(applicationContext)) prefs.videoWallpaperEnabled = false
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        overlay.onOnlineWallpaperApplied = { kind, _ ->
            when (kind) {
                WallpaperKind.STATIC -> {
                    prefs.wallpaperCustom = true
                    prefs.wallpaperDefaultDayNight = false
                    prefs.videoWallpaperEnabled = false
                }
                WallpaperKind.VIDEO -> {
                    prefs.videoWallpaperEnabled = true
                }
            }
            OemCardEnhancer.refreshWallpaperAndCards()
        }

        // ---- 中央歌词回调 ----
        overlay.onSceneLyricChanged = { OemCardEnhancer.refreshWallpaperAndCards() }

        if (!initialPageKey.isNullOrBlank()) {
            overlay.showPageKey(initialPageKey)
        }
        settingsOverlay = overlay
        rootCanvas.addView(
            overlay,
            FrameLayout.LayoutParams(
                Design.W.toInt(),
                Design.H.toInt(),
            ),
        )
        rootCanvas.post { fitCanvasScale(overlay) }
    }

    private fun startImageImport(night: Boolean, preferInApp: Boolean) {
        if (preferInApp) {
            openInAppImagePicker(night)
            return
        }
        val reqCode = if (night) REQ_PICK_IMG_NIGHT else REQ_PICK_IMG_DAY
        for (strategy in ImagePicker.strategies()) {
            val intent = ImagePicker.buildIntent(strategy)
            val resolved = runCatching { packageManager.resolveActivity(intent, 0) }.getOrNull() ?: continue
            val ok = runCatching {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, reqCode)
                true
            }.getOrDefault(false)
            if (ok) {
                Logx.i(LogTags.SETTING, "静态壁纸：已拉起系统图片选择器", "handler" to (resolved.activityInfo?.packageName ?: "?"))
                return
            }
        }
        Toast.makeText(this, "车机没有系统图片选择器，已打开车机里的图片列表", Toast.LENGTH_SHORT).show()
        openInAppImagePicker(night)
    }

    private fun openInAppImagePicker(night: Boolean) {
        ensureStoragePermission()
        val overlay = ImagePickerOverlay(this).apply {
            onPick = { item ->
                rootCanvas.removeView(this)
                val ok = CustomWallpaper.importFromUri(applicationContext, android.net.Uri.fromFile(java.io.File(item.path)), night = night)
                if (ok) {
                    prefs.wallpaperCustom = true
                    prefs.wallpaperDefaultDayNight = false
                    prefs.videoWallpaperEnabled = false
                    OemCardEnhancer.refreshWallpaperAndCards()
                    Toast.makeText(this@OemSettingsActivity, if (night) "夜间壁纸已导入" else "自定义壁纸已导入", Toast.LENGTH_SHORT).show()
                    settingsOverlay?.refreshWallpaperPage()
                } else {
                    Toast.makeText(this@OemSettingsActivity, "导入壁纸失败", Toast.LENGTH_SHORT).show()
                }
            }
            onUseSystemPicker = {
                rootCanvas.removeView(this)
                val reqCode = if (night) REQ_PICK_IMG_NIGHT else REQ_PICK_IMG_DAY
                var launched = false
                for (strategy in ImagePicker.strategies()) {
                    val intent = ImagePicker.buildIntent(strategy)
                    if (runCatching { packageManager.resolveActivity(intent, 0) }.getOrNull() == null) continue
                    if (runCatching {
                            @Suppress("DEPRECATION")
                            startActivityForResult(intent, reqCode)
                            true
                        }.getOrDefault(false)
                    ) {
                        launched = true
                        break
                    }
                }
                if (!launched) {
                    Toast.makeText(this@OemSettingsActivity, "车机没有系统图片选择器", Toast.LENGTH_SHORT).show()
                }
            }
        }
        rootCanvas.addView(overlay, FrameLayout.LayoutParams(Design.W.toInt(), Design.H.toInt()))
        fitCanvasScale(overlay)
        overlay.show()
    }

    private fun startVideoImport(night: Boolean, preferInApp: Boolean) {
        if (preferInApp) {
            openInAppVideoPicker(night)
            return
        }
        val reqCode = if (night) REQ_PICK_VIDEO_NIGHT else REQ_PICK_VIDEO_DAY
        for (strategy in VideoPicker.strategies()) {
            val intent = VideoPicker.buildIntent(strategy)
            val resolved = runCatching { packageManager.resolveActivity(intent, 0) }.getOrNull() ?: continue
            val ok = runCatching {
                @Suppress("DEPRECATION")
                startActivityForResult(intent, reqCode)
                true
            }.getOrDefault(false)
            if (ok) {
                Logx.i(LogTags.SETTING, "动态壁纸：已拉起系统视频选择器", "handler" to (resolved.activityInfo?.packageName ?: "?"))
                return
            }
        }
        Toast.makeText(this, "车机没有系统视频选择器，已打开车机里的视频列表", Toast.LENGTH_SHORT).show()
        openInAppVideoPicker(night)
    }

    private fun openInAppVideoPicker(night: Boolean) {
        ensureStoragePermission()
        val overlay = VideoPickerOverlay(this).apply {
            onPick = { item ->
                rootCanvas.removeView(this)
                val ok = VideoWallpaper.importFromUri(applicationContext, android.net.Uri.fromFile(java.io.File(item.path)), night = night)
                if (ok) {
                    prefs.videoWallpaperEnabled = true
                    OemCardEnhancer.refreshWallpaperAndCards()
                    Toast.makeText(this@OemSettingsActivity, if (night) "夜间动态壁纸已导入" else "动态壁纸已导入", Toast.LENGTH_SHORT).show()
                    settingsOverlay?.refreshWallpaperPage()
                } else {
                    Toast.makeText(this@OemSettingsActivity, "导入动态壁纸失败", Toast.LENGTH_SHORT).show()
                }
            }
            onUseSystemPicker = {
                rootCanvas.removeView(this)
                val reqCode = if (night) REQ_PICK_VIDEO_NIGHT else REQ_PICK_VIDEO_DAY
                var launched = false
                for (strategy in VideoPicker.strategies()) {
                    val intent = VideoPicker.buildIntent(strategy)
                    if (runCatching { packageManager.resolveActivity(intent, 0) }.getOrNull() == null) continue
                    if (runCatching {
                            @Suppress("DEPRECATION")
                            startActivityForResult(intent, reqCode)
                            true
                        }.getOrDefault(false)
                    ) {
                        launched = true
                        break
                    }
                }
                if (!launched) {
                    Toast.makeText(this@OemSettingsActivity, "车机没有系统视频选择器", Toast.LENGTH_SHORT).show()
                }
            }
        }
        rootCanvas.addView(overlay, FrameLayout.LayoutParams(Design.W.toInt(), Design.H.toInt()))
        fitCanvasScale(overlay)
        overlay.show()
    }

    private fun ensureStoragePermission() {
        if (android.os.Build.VERSION.SDK_INT >= 23) {
            val perm = android.Manifest.permission.READ_EXTERNAL_STORAGE
            if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                runCatching { requestPermissions(arrayOf(perm), 909) }
            }
        }
    }

    private fun fitCanvasScale(view: View) {
        val w = rootCanvas.width.toFloat()
        if (w <= 0f) return
        val s = (w / Design.W).coerceAtLeast(0.1f)
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = s
        view.scaleY = s
    }

    private fun applyLiveSettings() {
        runCatching {
            ClusterLyricsService.refresh(applicationContext)
        }
    }

    private fun showDialog(dialog: DialogSheet) {
        rootCanvas.addView(
            dialog,
            FrameLayout.LayoutParams(
                Design.W.toInt(),
                Design.H.toInt(),
            ),
        )
        fitCanvasScale(dialog)
    }

    private fun closeDialog(dialog: DialogSheet) {
        rootCanvas.removeView(dialog)
    }

    private fun showTasksDialog(pal: Palette) {
        val dialog = TaskListDialog(this, pal, prefs)
        dialog.onClose = { closeDialog(dialog) }
        dialog.onEdit = { task ->
            closeDialog(dialog)
            showTaskEditorDialog(pal, task)
        }
        dialog.onChange = { }
        showDialog(dialog)
    }

    private fun showTaskEditorDialog(pal: Palette, existing: ScheduledTask?) {
        val dialog = TaskEditorDialog(this, pal, prefs, existing)
        dialog.onClose = { closeDialog(dialog) }
        dialog.onSaved = {
            closeDialog(dialog)
            mountSettingsOverlay()
        }
        showDialog(dialog)
    }

    private fun showClusterColorPicker(pal: Palette, slot: Int) {
        val initial = if (slot == 0) prefs.clusterLyricMainColor else prefs.clusterLyricSubColor
        val title = if (slot == 0) "主歌词颜色" else "副歌词颜色"
        val dialog = ColorPickerDialog(
            context = this,
            pal = pal,
            initial = if (initial != 0) initial else Color.WHITE,
            title = title,
            defaultColor = Color.WHITE,
        )
        dialog.onClose = { closeDialog(dialog) }
        dialog.onPicked = { color ->
            if (slot == 0) prefs.clusterLyricMainColor = color
            else prefs.clusterLyricSubColor = color
            closeDialog(dialog)
            applyLiveSettings()
            mountSettingsOverlay()
        }
        showDialog(dialog)
    }

    private fun showSceneQuickAppsDialog(pal: Palette) {
        val store = SceneQuickApps.PrefsStore(prefs)
        val dialog = SceneQuickAppsDialog(this, pal, store)
        dialog.onRequestPicker = { slotIndex, currentPkg ->
            val picker = com.cardesk.launcher.ui.dialogs.AppPickerDialog(
                this,
                pal,
                multiSelect = false,
                preselected = if (currentPkg.isEmpty()) emptySet() else setOf(currentPkg),
                title = "选择快捷应用",
                hintText = "点一下即把这个应用放进桌面「快捷应用」第 ${slotIndex + 1} 槽位",
            )
            picker.onPicked = { picked ->
                val pkg = picked.firstOrNull().orEmpty()
                dialog.applyPicked(slotIndex, pkg)
                closeDialog(picker)
            }
            picker.onClose = { closeDialog(picker) }
            showDialog(picker)
        }
        dialog.onClose = { closeDialog(dialog) }
        dialog.onChanged = {
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        showDialog(dialog)
    }

    private fun showSceneQuickControlsDialog(pal: Palette) {
        val store = SceneQuickControls.PrefsStore(prefs)
        val dialog = SceneQuickControlsDialog(this, pal, store)
        dialog.onClose = { closeDialog(dialog) }
        dialog.onChanged = {
            OemCardEnhancer.refreshWallpaperAndCards()
        }
        showDialog(dialog)
    }

    companion object {
        const val EXTRA_OPEN_DIALOG = "cardesk_open_dialog"
        const val DIALOG_QUICK_APPS = "quick_apps"
        const val DIALOG_QUICK_CONTROLS = "quick_controls"

        private const val REQ_PICK_IMG_DAY = 9101
        private const val REQ_PICK_IMG_NIGHT = 9102
        private const val REQ_PICK_VIDEO_DAY = 9103
        private const val REQ_PICK_VIDEO_NIGHT = 9104
    }
}
