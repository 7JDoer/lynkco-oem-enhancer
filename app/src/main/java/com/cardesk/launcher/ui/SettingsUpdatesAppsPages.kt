package com.cardesk.launcher.ui

import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx
import com.cardesk.launcher.core.update.AppUpdate

/**
 * 在线版本更新模块（`版本更新` · 单通道正式版）：
 * - 已废弃开发版/预览版分支，统一走单通道正式版 HTTPS 更新源与 SHA-256 签名核验，单屏极简零滚动。
 */
internal fun SettingsOverlay.pageUpdatesPlugins() {
    pageUpdate()
}

internal fun SettingsOverlay.pageUpdate() {
    kvRow("当前版本", AppUpdate.versionLabel(context), true)
    kvRow("更新源", AppUpdate.R2_HOST, true)
    note("仅在手动点击「检查更新」时联网校验 SHA-256 正式签名包，后台零轮询不耗流量。")
    actionButton("检查更新", primary = true, full = true) {
        Logx.event(LogTags.SETTING, "打开在线更新对话框")
        onShowUpdate?.invoke()
    }
}
