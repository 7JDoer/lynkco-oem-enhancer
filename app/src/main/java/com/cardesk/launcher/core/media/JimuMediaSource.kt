package com.cardesk.launcher.core.media

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 积木音乐（`com.uestcit.jimu.music`）的**协议事实与调用辅助**。
 *
 * ## 协议事实（基于 v3.4.0 反编译验证）
 *
 * 1. **标准 MediaSession（`JimuMusicSession`）**：
 *    - `setFlags(3)`、`setActions(2999L)`、`setRatingType(Rating.RATING_HEART)`；
 *    - `MediaMetadata` 带标准字段 + `METADATA_KEY_USER_RATING`（心形收藏态）；
 *    - `MediaSession.Callback` 完整实现 `onPlay` / `onPause` / `onStop` /
 *      `onSkipToNext` / `onSkipToPrevious` / `onSeekTo` / `onSetRating` / `onPlayFromSearch`；
 *    - `onPlayFromSearch(query, extras)`：
 *      - `"我喜欢的音乐"` / `"我喜欢"` → 直接播放本地「我喜欢」歌单；
 *      - 空串 → 恢复播放；
 *      - 其它非空关键词 → 全源搜索并直接自动起播。
 * 2. **搜索直达 Intent**：
 *    - `MainActivity`（`launchMode=singleTop`）在 `onCreate` 与 `onNewIntent` 中均读取
 *      `com.uestcit.jimu.music.extra.SEARCH_KEYWORD`，跳转搜索页并自动触发搜索。
 * 3. **MediaButtonReceiver（`exported=true`）**：
 *    - 只消费 `ACTION_DOWN && repeatCount == 0`；
 *    - 支持 `PLAY(126)` / `PAUSE(127)` / `PLAY_PAUSE(85)` / `STOP(86)` / `NEXT(87)` / `PREV(88)` /
 *      `REWIND(89)` / `FAST_FORWARD(90)`；
 *    - 若 `PlaybackService` 尚未启动，收到媒体键会自动在后台启动 `PlaybackService`、激活
 *      `JimuMusicSession` 并执行该命令（发 `PAUSE(127)` 可静默冷拉起服务而不先出声）。
 * 4. **自带领克原车 MediaCenter 客户端（`MediaCenterBridge` / `JimuMusicClient`）**：
 *    - 播放时会自主注册到 `ecarx.xsf.mediacenter` 并 `requestPlay`，原生承接原车仪表、
 *      歌词推送、方控、循环模式（`onLoopModeChange`）与收藏（`onCollect`）；
 *    - **硬约束**：其 `onMediaCenterFocusChanged` 收到任何非自身包名会立即自我暂停
 *      （`focusLoss-pause`），因此桌面桥在积木音乐活跃时必须主动让出 MediaCenter 焦点
 *      （见 [MediaBridgePolicy.isSelfBridged]）。
 */
object JimuMediaSource {

    /** 积木音乐包名。 */
    const val PACKAGE = "com.uestcit.jimu.music"

    /** 主界面 Activity（支持 `EXTRA_SEARCH_KEYWORD` 直达搜索）。 */
    const val MAIN_ACTIVITY = "com.uestcit.jimu.music.ui.MainActivity"

    /** 主界面搜索关键词 Extra（`onCreate` / `onNewIntent` 均处理）。 */
    const val EXTRA_SEARCH_KEYWORD = "com.uestcit.jimu.music.extra.SEARCH_KEYWORD"

    /** `onPlayFromSearch` 约定的「播放我喜欢的音乐」特殊查询词。 */
    const val FAVORITE_SEARCH_QUERY = "我喜欢的音乐"

    fun isPackage(pkg: String?): Boolean = pkg?.trim() == PACKAGE

    /** 打开积木音乐并直达搜索页执行关键词搜索。 */
    fun openSearch(context: Context, keyword: String): Boolean {
        val kw = keyword.trim()
        if (kw.isEmpty()) return false
        return runCatching {
            val intent = Intent(Intent.ACTION_MAIN)
                .setComponent(ComponentName(PACKAGE, MAIN_ACTIVITY))
                .putExtra(EXTRA_SEARCH_KEYWORD, kw)
                .addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP,
                )
            context.startActivity(intent)
            Logx.i(LogTags.MEDIA, "积木音乐：已拉起搜索页", "kw" to kw)
            true
        }.getOrElse {
            Logx.w(LogTags.MEDIA, "积木音乐：拉起搜索页失败", it, "kw" to kw)
            false
        }
    }

    /** 通过标准 MediaSession `playFromSearch` 让积木音乐后台搜歌或播放「我喜欢」并自动起播。 */
    fun playFromSearch(controller: MediaController?, query: String): Boolean {
        val c = controller ?: return false
        if (!isPackage(c.packageName)) return false
        return runCatching {
            c.transportControls.playFromSearch(query.trim(), null)
            Logx.i(LogTags.MEDIA, "积木音乐：已下发 playFromSearch", "query" to query.trim())
            true
        }.getOrElse {
            Logx.w(LogTags.MEDIA, "积木音乐：playFromSearch 失败", it, "query" to query.trim())
            false
        }
    }
}
