package com.cardesk.launcher.ui.embed

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.cardesk.launcher.core.HostTaskMigrator
import com.cardesk.launcher.core.log.LogTags
import com.cardesk.launcher.core.log.Logx

/**
 * 把承载应用的 task **搬到**我们的 VirtualDisplay 上（Android 侧）。
 *
 * ## 这件事的定位
 *
 * **不是**改启动路径，而是**启动之后补一脚**。
 *
 * 启动路径（顺序、旗标、Intent）保持车机验证过的样子，一个字不改；
 * 这里只在启动之后看一眼：
 *
 * - 承载应用的 task **已经在**我们的虚拟屏上 → **什么都不做**；
 * - **不在** → 搬到我们的虚拟屏上。
 *
 * 为什么要补这一脚（实测取证）：
 *
 * | 环境 | 启动后 task 落在哪 | 画中画 |
 * |---|---|---|
 * | 车机（真机 ROM） | 我们的虚拟屏 ✓ | 正常 |
 * | **AOSP 9 官方模拟器** | **默认显示器（display 0）** ✗ | **全屏抢屏**，画中画一块黑 |
 *
 * AOSP 9 落回主屏的根因在 AMS 源码里：
 * `ActivityStackSupervisor.findTaskLocked(r, displayId)` **跨所有 display**
 * 找 affinity 匹配的 task，目标 display 只是「优先」不是「限定」。
 * 官方 `VirtualDisplay Launcher` 示例的做法就是**启动后再搬**
 * （`moveTaskToDisplay`）。
 *
 * ## 为什么这一步对车机是「零风险」
 *
 * 搬之前先判「**已经在我们屏上了吗**」——
 * 已经在 → 直接返回，**一次 AMS 调用都不发**。
 * 车机上这就是常态 → 行为完全不变。
 *
 * 只有「不在」才搬，而「不在」在车机上恰恰就是**那个故障**
 * （画中画变成全屏）—— 搬回来正是我们想要的结果。
 *
 * ## 平台差异
 *
 * | API | 用的 AMS 方法 | 实测 |
 * |---|---|---|
 * | 28（AOSP 9） | `IActivityManager.moveStackToDisplay(stackId, displayId)` | ✓ 模拟器上把高德的 task 从 display 0 搬到虚拟屏 |
 * | 29+ | `moveTaskToDisplay(taskId, displayId, toFront)` | 启动本来就落在虚拟屏上，这一步基本用不到 |
 *
 * AOSP 9 **没有** `moveTaskToDisplay`（设备 framework 里数过，命中 0 次），
 * 所以 28 上只能走「搬栈」。
 */
object HostTaskMigration {

    /** 最多看多少个任务（`getRunningTasks` 的上限）。 */
    private const val MAX_TASKS = 80

    /** 守护窗口里最多「搬回」几次（防应用反复抢屏时无限搬）。 */
    private const val VERIFY_MAX_MOVES = 3

    /** 「用户全屏」标记最长认多久（ms）—— 超过就当标记丢了，免得读不到 task 时永久不搬。 */
    private const val USER_FULLSCREEN_MAX_MS = 30 * 60_000L

    /** 宿主 onPause 后的快速复查时间点（ms）：赶在冷启动跳板 Activity 出窗前拦截。 */
    private val PAUSE_FAST_CHECK_DELAYS_MS = longArrayOf(40L, 120L)

    private val handler = Handler(Looper.getMainLooper())

    /** 正在搬移中的包名（看门狗要靠它**暂缓判黑**，见 [isMigrating]）。 */
    private val inFlight = LinkedHashSet<String>()

    /** 已取消的搬移（包名 → 待执行的 Runnable）。 */
    private val pending = HashMap<String, Runnable>()

    /** 正在搬移/守护中的包对应的承载面（供 [onHostActivityPaused] 立即复查）。 */
    private val activeViews = HashMap<String, java.lang.ref.WeakReference<View>>()

    /** 当前处于可见态的画中画承载面（用于守护窗口到期后的零触摸/多任务被动逃逸拦截）。 */
    private val passiveViews = HashMap<String, java.lang.ref.WeakReference<View>>()

    /** 因宿主 Activity 收到 onPause 触发的快速复查 Runnable（取消时一并清理）。 */
    private val pauseChecks = HashMap<String, MutableList<Runnable>>()

    /** 用户显式把承载应用全屏拉出去的标记（包名 → 标记时刻）。 */
    private val userFullscreen = HashMap<String, Long>()

    /** 读 task 列表用的 Context（标记时记下，弱引用）。 */
    private var contextRef: java.lang.ref.WeakReference<Context>? = null

    /**
     * 用户**显式**把承载应用全屏拉出去了（点「全屏」/ 卡片上的全屏入口）。
     *
     * 标记期间不把它的 task 搬回虚拟屏 —— 搬回去就是把用户正在用的全屏应用
     * 抢回画中画（实车现象：点全屏闪一下就回到画中画）。
     * 标记在「承载应用不再是最近活跃的 task」时自动失效（用户按了主页 / 切走），
     * 那之后搬回照常工作，画中画照旧恢复。
     */
    fun markUserFullscreen(ctx: Context, pkg: String?) {
        val target = pkg ?: return
        if (target.isBlank()) return
        synchronized(inFlight) {
            userFullscreen[target] = SystemClock.elapsedRealtime()
            contextRef = java.lang.ref.WeakReference(ctx.applicationContext)
        }
        cancel(target)
        Logx.i(LogTags.NAV_UI, "用户全屏打开承载应用：暂停搬回虚拟屏", "pkg" to target)
    }

    /** 标记还在、且承载应用此刻仍是最近活跃的 task ⇒ 用户正在主屏全屏用它。 */
    fun userFullscreenActive(pkg: String?): Boolean {
        val target = pkg ?: return false
        if (target.isBlank()) return false
        val markedAt = synchronized(inFlight) { userFullscreen[target] } ?: return false
        if (SystemClock.elapsedRealtime() - markedAt > USER_FULLSCREEN_MAX_MS) {
            clearUserFullscreen(target)
            return false
        }
        val ctx = synchronized(inFlight) { contextRef?.get() } ?: return false
        val tasks = runCatching {
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                ?.getRunningTasks(MAX_TASKS)
        }.getOrNull()
        // 读不到 task 列表就按「还在全屏」处理（宁可晚点搬，也不要把用户正在用的应用抢回来）。
        if (tasks.isNullOrEmpty()) return true
        val newest = tasks.maxByOrNull { readLong(it, "lastActiveTime") ?: Long.MIN_VALUE } ?: return true
        val newestPkg = newest.baseActivity?.packageName ?: newest.topActivity?.packageName
        if (newestPkg == target) return true
        clearUserFullscreen(target)
        return false
    }

    /** 清掉「用户全屏」标记（承载应用回到虚拟屏 / 用户已离开全屏）。 */
    fun clearUserFullscreen(pkg: String?) {
        val target = pkg ?: return
        synchronized(inFlight) { userFullscreen.remove(target) }
    }

    /**
     * 启动承载应用之后调它：**在几秒内**把承载应用的 task 搬到我们的虚拟屏。
     *
     * @param view 承载面（用来拿我们的 VirtualDisplay id）
     * @param pkg 承载应用的包名
     */
    fun schedule(view: View, pkg: String?) {
        val target = pkg ?: return
        if (target.isBlank()) return
        if (userFullscreenActive(target)) {
            Logx.i(LogTags.NAV_UI, "用户正在主屏全屏使用承载应用，不搬回虚拟屏", "pkg" to target)
            return
        }
        cancel(target)
        synchronized(inFlight) {
            inFlight += target
            activeViews[target] = java.lang.ref.WeakReference(view)
        }
        attempt(view, target, 0)
    }

    /**
     * 在 `setFocusedStack` 唤醒画中画前挂一段短时逃逸守护（默认 4 秒）：
     *
     * 实车高德拿到焦点后偶发把 Activity 弹到主屏（Display 0）覆盖桌面；
     * 这里只把该包纳入 [inFlight] + [activeViews]，并在 +450ms / +1200ms 轻检两次，
     * 一旦触发 [onHostActivityPaused] 立刻把逃逸回主屏的任务搬回虚拟屏。
     * 守护窗到期后自动撤出，不影响用户后续从 Dock/抽屉手动全屏打开高德。
     */
    fun armEscapeGuard(view: View, pkg: String?, durationMs: Long = 4_000L) {
        val target = pkg ?: return
        if (target.isBlank()) return
        if (userFullscreenActive(target)) return
        val alreadyRunning = synchronized(inFlight) { inFlight.contains(target) }
        if (alreadyRunning) {
            synchronized(inFlight) {
                activeViews[target] = java.lang.ref.WeakReference(view)
            }
            return
        }
        synchronized(inFlight) {
            inFlight += target
            activeViews[target] = java.lang.ref.WeakReference(view)
            pending.remove(target)?.let { handler.removeCallbacks(it) }
            pauseChecks.remove(target)?.forEach { handler.removeCallbacks(it) }
        }
        val check450 = Runnable { runPauseFastCheck(view, target) }
        val check1200 = Runnable { runPauseFastCheck(view, target) }
        val expire = Runnable {
            synchronized(inFlight) {
                if (!inFlight.contains(target)) return@Runnable
                inFlight.remove(target)
                activeViews.remove(target)
                pending.remove(target)
                pauseChecks.remove(target)?.forEach { handler.removeCallbacks(it) }
            }
        }
        synchronized(inFlight) {
            if (!inFlight.contains(target)) return
            pauseChecks[target] = mutableListOf(check450, check1200)
            pending[target] = expire
        }
        handler.postDelayed(check450, 450L)
        handler.postDelayed(check1200, 1_200L)
        handler.postDelayed(expire, durationMs)
    }

    /** 登记当前可见的画中画承载面（供长时运行期间的被动多任务/子页面逃逸拦截使用）。 */
    fun registerPassiveGuard(view: View, pkg: String?) {
        val target = pkg ?: return
        if (target.isBlank()) return
        synchronized(inFlight) {
            passiveViews[target] = java.lang.ref.WeakReference(view)
        }
    }

    /** 撤下可见画中画被动登记。 */
    fun unregisterPassiveGuard(pkg: String?) {
        val target = pkg ?: return
        if (target.isBlank()) return
        synchronized(inFlight) {
            passiveViews.remove(target)
        }
    }

    /**
     * 在释放 `ActivityView` / `VirtualDisplay`（日夜切换重建、黑屏重建、刷新、解绑）**之前**调用：
     *
     * AOSP `ActivityStackSupervisor.onDisplayRemoved()` 在虚拟屏销毁时会把上面的应用栈
     * 自动迁回主屏（Display 0）并置顶，导致高德突然全屏盖住桌面（实测日夜切换必现）。
     * - API 29+（E03）：提前用 `moveTaskToDisplay(taskId, 0, toFront=false)` 将高德停放到主屏底层；
     * - API 28（820A）：无 `moveTaskToDisplay`，返回一个 `postRelease` 回调，在释放虚拟屏后
     *   于 `0ms / +120ms / +320ms / +600ms` 检查若高德被系统顶到主屏最前则立刻把桌面稳回前台。
     *
     * 仅在 `!userFullscreenActive(pkg)` 时生效，不干扰用户主动全屏。
     */
    fun prepareReleaseWithoutFullscreen(view: View, pkg: String?): (() -> Unit)? {
        val target = pkg ?: return null
        if (target.isBlank() || userFullscreenActive(target)) return null
        val ourId = ActivityEmbed.virtualDisplayIdOf(view) ?: return null
        if (ourId <= 0) return null
        val appCtx = view.context.applicationContext
        val svc = taskService() ?: return null
        val rawStacks = runCatching {
            svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
        }.getOrNull() ?: return null

        val taskIdsOnOurDisplay = mutableListOf<Int>()
        var homeStackId: Int? = null
        for (info in rawStacks) {
            if (info == null) continue
            val did = runCatching { info.javaClass.getField("displayId").getInt(info) }.getOrNull() ?: continue
            val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
            val topActivity = runCatching {
                info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName
            }.getOrNull()
            val ids = runCatching {
                (info.javaClass.getField("taskIds").get(info) as? IntArray)?.toList()
            }.getOrNull().orEmpty()
            val names = runCatching {
                (info.javaClass.getField("taskNames").get(info) as? Array<*>)?.mapNotNull { it as? String }
            }.getOrNull().orEmpty()
            if (did == ourId) {
                for (i in ids.indices) {
                    val name = names.getOrNull(i) ?: ""
                    if (name == target || name.startsWith("$target/") || topActivity?.packageName == target) {
                        taskIdsOnOurDisplay += ids[i]
                    }
                }
            } else if (did == android.view.Display.DEFAULT_DISPLAY) {
                if (sid == 0 || topActivity?.className?.endsWith(".Launcher") == true) {
                    homeStackId = sid
                }
            }
        }
        if (taskIdsOnOurDisplay.isEmpty()) return null

        // API 29+：直接停放到主屏底层（toFront=false），虚拟屏销毁时已无任务，零全屏闪烁
        if (hasMethod("moveTaskToDisplay", 3)) {
            var parkedAny = false
            for (tid in taskIdsOnOurDisplay.distinct()) {
                if (moveTaskToDisplay(tid, android.view.Display.DEFAULT_DISPLAY, toFront = false)) {
                    parkedAny = true
                }
            }
            if (parkedAny) {
                Logx.i(
                    LogTags.NAV_UI,
                    "虚拟屏释放前已将承载任务停放至主屏底层（防止系统迁回全屏）",
                    "pkg" to target,
                    "from" to ourId,
                    "tasks" to taskIdsOnOurDisplay.joinToString(","),
                )
                return null
            }
        }

        // API 28：释放前先压底，释放后短时高频盯防，若系统 onDisplayRemoved 把高德顶上主屏则立刻稳回桌面
        for (tid in taskIdsOnOurDisplay.distinct()) {
            moveTaskBackwards(tid)
        }
        val homeId = homeStackId
        return {
            val delays = longArrayOf(0L, 50L, 140L, 300L)
            for (d in delays) {
                handler.postDelayed({
                    if (userFullscreenActive(target)) return@postDelayed
                    bringHomeBackIfHostJumpedToMain(appCtx, target, homeId)
                }, d)
            }
        }
    }

    /**
     * 新虚拟屏首次就绪时优先尝试**直接接管**高德已有的后台任务（不发 `startActivity`）：
     *
     * 在 API 28（820A）上，只要高德已有存活任务（如日夜切换后刚停放到主屏后台），
     * 走 `ActivityEmbed.startActivity()` 会被 AMS 的 `findTaskLocked` 先在主屏全屏拉到前台，
     * 再等 200ms 搬回虚拟屏，肉眼可见一次高德全屏闪现。
     * 直接 `moveStackToDisplay` / `moveTaskToDisplay` 迁入新虚拟屏，全程不经过主屏前台，彻底零闪屏。
     */
    fun tryDirectAdoptExistingTask(view: View, pkg: String?): Boolean {
        val target = pkg ?: return false
        if (target.isBlank() || userFullscreenActive(target)) return false
        val ourId = ActivityEmbed.virtualDisplayIdOf(view) ?: return false
        if (ourId <= 0) return false
        val svc = taskService() ?: return false
        val rawStacks = runCatching {
            svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
        }.getOrNull() ?: return false

        var existingStackId: Int? = null
        var existingTaskId: Int? = null
        var alreadyOnOurs = false
        for (info in rawStacks) {
            if (info == null) continue
            val did = runCatching { info.javaClass.getField("displayId").getInt(info) }.getOrNull() ?: continue
            val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
            val topPkg = runCatching {
                (info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName)?.packageName
            }.getOrNull()
            val ids = runCatching {
                (info.javaClass.getField("taskIds").get(info) as? IntArray)?.toList()
            }.getOrNull().orEmpty()
            val names = runCatching {
                (info.javaClass.getField("taskNames").get(info) as? Array<*>)?.mapNotNull { it as? String }
            }.getOrNull().orEmpty()
            val idx = names.indexOfLast { it == target || it.startsWith("$target/") }
            if (idx >= 0 || topPkg == target) {
                if (did == ourId) {
                    alreadyOnOurs = true
                    existingStackId = sid
                    break
                }
                existingStackId = sid
                existingTaskId = ids.getOrNull(idx) ?: ids.lastOrNull()
            }
        }
        if (alreadyOnOurs) {
            existingStackId?.let { setFocusedStack(it) }
            armEscapeGuard(view, target, 6_000L)
            return true
        }
        val sid = existingStackId ?: return false
        val tid = existingTaskId ?: -1

        val moved = if (hasMethod("moveTaskToDisplay", 3) && tid > 0) {
            moveTaskToDisplay(tid, ourId, toFront = true)
        } else if (!stackHasOtherApps(sid, target)) {
            moveStackToDisplay(sid, ourId)
        } else if (tid > 0 && isolateAndMoveStackToDisplay(sid, tid, ourId, target)) {
            true
        } else {
            false
        }
        if (!moved) return false
        evictForeignStacksFromVirtualDisplay(ourId, target)
        findStackOnDisplay(ourId, target)?.let { setFocusedStack(it) }
        armEscapeGuard(view, target, 6_000L)
        Logx.i(
            LogTags.NAV_UI,
            "新虚拟屏就绪：直接迁入已有高德任务（跳过 startActivity 零闪全屏）",
            "pkg" to target,
            "stack" to sid,
            "task" to tid,
            "to" to ourId,
        )
        return true
    }

    private fun moveTaskBackwards(taskId: Int): Boolean {
        if (taskId <= 0) return false
        for (svc in listOfNotNull(taskService(), service()).distinct()) {
            val ok = runCatching {
                svc.javaClass.getMethod("moveTaskBackwards", Int::class.javaPrimitiveType)
                    .invoke(svc, taskId)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    private fun bringHomeBackIfHostJumpedToMain(appCtx: Context, pkg: String, homeStackId: Int?) {
        runCatching {
            val svc = taskService() ?: return@runCatching
            val rawStacks = svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
                ?: return@runCatching
            // getAllStackInfos 按 Z-order 排序，第一个位于 Display 0 且可见的栈即当前主屏顶层应用
            var mainTopPkg: String? = null
            var detectedHomeStackId = homeStackId
            for (info in rawStacks) {
                if (info == null) continue
                val did = runCatching { info.javaClass.getField("displayId").getInt(info) }.getOrNull() ?: continue
                if (did != android.view.Display.DEFAULT_DISPLAY) continue
                val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
                val topActivity = runCatching {
                    info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName
                }.getOrNull()
                val visible = runCatching { info.javaClass.getField("visible").getBoolean(info) }.getOrDefault(true)
                if (sid == 0 || topActivity?.className?.endsWith(".Launcher") == true) {
                    if (detectedHomeStackId == null) detectedHomeStackId = sid
                }
                if (mainTopPkg == null && visible && topActivity != null) {
                    mainTopPkg = topActivity.packageName
                }
            }
            if (mainTopPkg != pkg) return@runCatching
            val focusedHome = detectedHomeStackId != null && setFocusedStack(detectedHomeStackId)
            if (!focusedHome) {
                val home = android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                    addCategory(android.content.Intent.CATEGORY_HOME)
                    setPackage(appCtx.packageName)
                    addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                            android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                    )
                }
                appCtx.startActivity(home)
            }
            Logx.i(
                LogTags.NAV_UI,
                "虚拟屏释放后高德被系统顶上主屏，已自动稳回桌面",
                "pkg" to pkg,
                "homeStack" to detectedHomeStackId,
                "byStack" to focusedHome,
            )
        }
    }

    /**
     * 宿主桌面 Activity 收到 `onPause()` 时调用：
     *
     * 1) 若处于主动搬移/守护窗口（[inFlight] 非空），立刻复查并在 +40ms / +120ms 再查两次；
     * 2) 即使守护窗口已到期，若存在已登记的可见画中画（[passiveViews]），也在 +40ms / +120ms 做一次
     *    轻量被动检查：仅拦截「虚拟屏上仍有高德且主屏又冒出第二个高德任务」或「主屏冒出高德非主界面跳板/弹窗」
     *    的异常逃逸，绝不干扰用户从 Dock 手动打开全屏高德。
     */
    fun onHostActivityPaused() {
        val activeSnapshot: List<Pair<String, View>>
        val passiveSnapshot: List<Pair<String, View>>
        synchronized(inFlight) {
            activeSnapshot = inFlight.mapNotNull { pkg ->
                val v = activeViews[pkg]?.get()
                if (v != null && v.isAttachedToWindow) pkg to v else null
            }
            passiveSnapshot = passiveViews.entries.mapNotNull { (pkg, ref) ->
                if (inFlight.contains(pkg)) return@mapNotNull null
                val v = ref.get()
                if (v != null && v.isAttachedToWindow) pkg to v else null
            }
        }
        for ((pkg, view) in activeSnapshot) {
            runPauseFastCheck(view, pkg)
            val list = ArrayList<Runnable>(2)
            for (delay in PAUSE_FAST_CHECK_DELAYS_MS) {
                val r = Runnable { runPauseFastCheck(view, pkg) }
                list += r
                handler.postDelayed(r, delay)
            }
            synchronized(inFlight) {
                if (inFlight.contains(pkg)) {
                    pauseChecks.remove(pkg)?.forEach { handler.removeCallbacks(it) }
                    pauseChecks[pkg] = list
                } else {
                    list.forEach { handler.removeCallbacks(it) }
                }
            }
        }
        for ((pkg, view) in passiveSnapshot) {
            for (delay in PAUSE_FAST_CHECK_DELAYS_MS) {
                handler.postDelayed({ runPassiveEscapeCheck(view, pkg) }, delay)
            }
        }
    }

    /** 长时运行期间（守护窗到期后）的轻量被动逃逸检查：仅拦多任务分裂或子 Activity 跳板抢屏。 */
    private fun runPassiveEscapeCheck(view: View, pkg: String) {
        if (!view.isAttachedToWindow || userFullscreenActive(pkg)) return
        val ourId = ActivityEmbed.virtualDisplayIdOf(view) ?: return
        if (ourId <= 0) return
        val ctx = view.context
        val ourMetrics = metricsOf(displayById(ctx, ourId))
        val mainMetrics = metricsOf(view.display)
        val tasks = runCatching {
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                ?.getRunningTasks(MAX_TASKS)
        }.getOrNull() ?: return
        val mine = tasks.filter { (it.baseActivity?.packageName ?: it.topActivity?.packageName) == pkg }
        if (mine.isEmpty()) return

        var hasOnOurDisplay = false
        var escapedMainTask: ActivityManager.RunningTaskInfo? = null
        for (t in mine) {
            val snap = HostTaskMigrator.TaskSnapshot(
                taskId = readInt(t, "taskId") ?: readInt(t, "id") ?: -1,
                stackId = readInt(t, "stackId"),
                displayId = ActivityEmbed.displayIdOfTask(t),
                pkg = pkg,
                screenWidthDp = readConfigDp(t, "screenWidthDp"),
                screenHeightDp = readConfigDp(t, "screenHeightDp"),
            )
            when (HostTaskMigrator.isOnOurDisplay(snap, ourId, ourMetrics, mainMetrics)) {
                true -> hasOnOurDisplay = true
                false -> if (escapedMainTask == null) escapedMainTask = t
                null -> Unit
            }
        }
        val escaped = escapedMainTask ?: return
        val topCls = escaped.topActivity?.className.orEmpty()
        val isSplitMultiTask = hasOnOurDisplay
        val isSubActivityEscape = topCls.isNotBlank() &&
            !topCls.endsWith(".MainMapActivity") &&
            !topCls.endsWith(".SplashActivity")
        if (!isSplitMultiTask && !isSubActivityEscape) return

        Logx.w(
            LogTags.NAV_UI,
            "长时运行检测到高德异常逃逸至主屏，立即拦回虚拟屏",
            "pkg" to pkg,
            "split" to isSplitMultiTask,
            "top" to topCls,
        )
        armEscapeGuard(view, pkg, 6_000L)
        runPauseFastCheck(view, pkg)
    }

    private fun runPauseFastCheck(view: View, pkg: String) {
        synchronized(inFlight) { if (!inFlight.contains(pkg)) return }
        if (!view.isAttachedToWindow) return
        val r = runOnce(view, pkg)
        if (r == Result.USER_FULLSCREEN) {
            finish(pkg, moved = false, reason = "用户正在主屏全屏使用承载应用，不搬回")
            return
        }
        if (r == Result.MOVED) {
            Logx.i(LogTags.NAV_UI, "承载任务抢主屏（onPause 实时拦截），已立刻搬回虚拟屏", "pkg" to pkg)
            startVerify(view, pkg, 0, "onPause 实时拦回", moves = 1)
        }
    }

    /**
     * 这个包**正在搬移**中吗？
     *
     * ## 看门狗为什么要问这个
     *
     * 搬移完成之前，承载应用的 task 确实**不在**我们的虚拟屏上
     * （它还在主屏，等着被搬）。
     * 这时候黑屏判据会把它判成「黑屏」→ **重启承载应用** → 越搬越乱。
     *
     * 所以搬移期间判据一律按「**不知道**」处理（= 不判黑、不动作）。
     *
     * @param pkg 承载应用的包名
     */
    fun isMigrating(pkg: String): Boolean = synchronized(inFlight) { inFlight.contains(pkg) }

    // 宽度证据

    /**
     * 给 `ActivityEmbed.hostTaskInfo` 补的**第二套证据** —— 只看宽度。
     *
     * ## 为什么需要
     *
     * 搬移守护（[runOnce]）一直靠「任务显示配置的宽度」判 task 在哪块屏，
     * 但这套判据没被「承载面重建 / 黑屏自愈」用上：
     * 那两处只调 `ActivityEmbed.hostTaskInfo`，而它在 API 28 上因为
     * `RunningTaskInfo` 没有 `displayId` 字段恒返回 UNKNOWN
     * ⇒ 用户报的「dock 全屏打开 → 直接切导航页 → 画中画黑屏」既没人搬、也没人自愈。
     *
     * 现在把宽度证据接到四态判据里（规则仍是 [HostTaskMigrator.screenVerdict]，
     * 与搬移守护**同一份**）。下面三个小函数只是把「宽多少」取出来。
     */

    /** 任务所在屏的显示配置宽（dp）；`null` = 读不到。 */
    fun taskWidthDp(task: ActivityManager.RunningTaskInfo): Int? =
        readConfigDp(task, "screenWidthDp")

    /** 我们虚拟屏的宽（dp）；`null` = 读不到虚拟屏 / 度量失败。 */
    fun ourDisplayWidthDp(view: View): Int? {
        val ourId = ActivityEmbed.virtualDisplayIdOf(view) ?: return null
        return metricsOf(displayById(view.context, ourId))?.widthDp
    }

    /** 主屏（承载面所在那块屏）的宽（dp）；`null` = 读不到。 */
    fun mainDisplayWidthDp(view: View): Int? = metricsOf(view.display)?.widthDp

    /**
     * 把承载应用所在的独占栈从我们的虚拟屏直接迁到主屏（`Display.DEFAULT_DISPLAY`）全屏显示。
     *
     * 为什么优先走「搬独占栈」而不是 `context.startActivity(launch)`：
     * 在 API 28（820A）上，对已在虚拟屏运行的单任务应用调 `startActivity`，AMS 会把它
     * reparent 合并进主屏已有的标准栈（例如正在后台的 QQ 音乐、应用抽屉），
     * 之后按 HOME 回桌面时就不得不面对混栈问题；而直接 `moveStackToDisplay(ourStackId, 0)`
     * 会保留高德的独立栈，回桌面时再原样迁回虚拟屏，全程零混栈、零重载、零黑屏。
     */
    fun moveHostToMainDisplay(view: View, pkg: String): Boolean {
        if (pkg.isBlank()) return false
        val ourId = ActivityEmbed.virtualDisplayIdOf(view) ?: return false
        if (ourId <= 0) return false
        val stackId = findStackOnDisplay(ourId, pkg) ?: return false
        if (stackHasOtherApps(stackId, pkg)) return false
        val moved = moveStackToDisplay(stackId, android.view.Display.DEFAULT_DISPLAY)
        if (!moved) return false
        setFocusedStack(stackId)
        Logx.i(
            LogTags.NAV_UI,
            "独占栈直接迁到主屏全屏（避免与其它应用混栈）",
            "pkg" to pkg,
            "stack" to stackId,
            "from" to ourId,
        )
        return true
    }

    /** 取消某个包正在进行的搬移（承载面被拆了 / 换应用了）。 */
    fun cancel(pkg: String) {
        synchronized(inFlight) {
            inFlight.remove(pkg)
            activeViews.remove(pkg)
            pending.remove(pkg)?.let { handler.removeCallbacks(it) }
            pauseChecks.remove(pkg)?.forEach { handler.removeCallbacks(it) }
        }
    }

    /** 取消全部搬移（桌面退出时用）。 */
    fun cancelAll() {
        synchronized(inFlight) {
            val all = pending.values.toList()
            val allPause = pauseChecks.values.flatten()
            pending.clear()
            pauseChecks.clear()
            activeViews.clear()
            passiveViews.clear()
            inFlight.clear()
            userFullscreen.clear()
            all.forEach { handler.removeCallbacks(it) }
            allPause.forEach { handler.removeCallbacks(it) }
        }
    }

    /** 第 attempt 次尝试。 */
    private fun attempt(view: View, pkg: String, attempt: Int) {
        if (attempt >= HostTaskMigrator.MAX_ATTEMPTS) {
            finish(pkg, moved = false, reason = "尝试次数用尽")
            return
        }
        val r = runOnce(view, pkg)
        when (r) {
            Result.DONE -> startVerify(view, pkg, 0, "已在我们的虚拟屏上")
            Result.USER_FULLSCREEN ->
                finish(pkg, moved = false, reason = "用户正在主屏全屏使用承载应用，不搬回")
            // 搬完**不等于搬稳了** —— AMS 调用没报错 ≠ task 真留在虚拟屏上。
            // （实测：高德进程自己起活动时会把 task 又拉回主屏。）
            // 所以搬完**再验一次**：还在 → 收工；不在 → 继续追。
            Result.MOVED -> scheduleNext(view, pkg, attempt, "已搬一次，再验一次是否搬稳")
            Result.NOT_FOUND -> scheduleNext(view, pkg, attempt, "还没找到承载应用的 task")
            Result.NO_DISPLAY_ID -> scheduleNext(view, pkg, attempt, "取不到我们的虚拟屏 id")
            Result.UNKNOWN_DISPLAY -> scheduleNext(view, pkg, attempt, "读不到 task 的 displayId（判据不可用）")
            Result.CANNOT_MOVE -> scheduleNext(view, pkg, attempt, "搬不了（缺 stackId）")
            Result.FAILED -> scheduleNext(view, pkg, attempt, "搬移调用失败")
        }
    }

    private fun scheduleNext(view: View, pkg: String, attempt: Int, reason: String) {
        val next = attempt + 1
        if (next >= HostTaskMigrator.MAX_ATTEMPTS) {
            finish(pkg, moved = false, reason = "$reason，且已达最大尝试次数")
            return
        }
        val delay = HostTaskMigrator.delayMsForAttempt(next)
        val runnable = Runnable { attempt(view, pkg, next) }
        synchronized(inFlight) {
            if (!inFlight.contains(pkg)) return
            pending[pkg]?.let { handler.removeCallbacks(it) }
            pending[pkg] = runnable
        }
        Logx.d(
            LogTags.NAV_UI,
            "承载任务搬移重试",
            "pkg" to pkg,
            "attempt" to next,
            "delay" to delay,
            "reason" to reason,
        )
        handler.postDelayed(runnable, delay)
    }

    /**
     * **搬稳之后继续守一会儿**。
     *
     * 承载应用（实测是高德）进来之后自己还会再起一个活动，那个活动**不带
     * `launchDisplayId`**，AOSP 9 会把它放到默认显示器上 —— task 又跑回主屏，
     * 画中画变黑、应用全屏抢屏。原来的搬移在「已在我们的虚拟屏上」就收工，
     * 正好漏掉这一次（见 [com.cardesk.launcher.core.HostTaskMigrator.verifyDelayMsForAttempt]）。
     *
     * 这里按 [HostTaskMigrator.verifyDelayMsForAttempt] 的节奏复查若干次：
     * - 还在我们屏上 → 继续等下一轮；
     * - 又跑到别的屏 → **搬回来**（只搬 task，不重启应用）；
     * - 判据不可用 / task 暂时找不到 → 交回原来的搬移流程重试。
     *
     * @param round 第几次复查（0 = 搬稳后的第一次）
     */
    private fun startVerify(
        view: View,
        pkg: String,
        round: Int,
        reason: String,
        moves: Int = 0,
    ) {
        // 应用自己反复把活动拉到主屏时，别无限搬下去。
        if (moves > VERIFY_MAX_MOVES) {
            finish(pkg, moved = false, reason = "承载应用反复把自己的活动拉到主屏，停止搬移（$reason）")
            return
        }
        val delay = HostTaskMigrator.verifyDelayMsForAttempt(round)
        if (delay == null) {
            finish(pkg, moved = true, reason = "$reason，守护窗口结束")
            return
        }
        val runnable = Runnable { verify(view, pkg, round, moves) }
        synchronized(inFlight) {
            if (!inFlight.contains(pkg)) return
            pending[pkg]?.let { handler.removeCallbacks(it) }
            pending[pkg] = runnable
        }
        Logx.d(
            LogTags.NAV_UI,
            "承载任务守护",
            "pkg" to pkg,
            "round" to round,
            "delay" to delay,
            "reason" to reason,
        )
        handler.postDelayed(runnable, delay)
    }

    /** 守护窗口里的一次复查。 */
    private fun verify(view: View, pkg: String, round: Int, moves: Int) {
        synchronized(inFlight) { if (!inFlight.contains(pkg)) return }
        when (runOnce(view, pkg)) {
            Result.DONE -> startVerify(view, pkg, round + 1, "还在我们的虚拟屏上", moves)
            Result.USER_FULLSCREEN ->
                finish(pkg, moved = false, reason = "用户正在主屏全屏使用承载应用，不搬回")
            // 刚被打回主屏、又搬回来了 —— 守护窗口从头再数一遍
            Result.MOVED -> startVerify(view, pkg, 0, "又被拉到别的屏，已搬回", moves + 1)
            // 判据不可用 / task 暂时不在 → 回到搬移流程（它还会再试几轮）
            else -> {
                Logx.d(LogTags.NAV_UI, "承载任务守护：判据不可用，回到搬移流程", "pkg" to pkg)
                attempt(view, pkg, 0)
            }
        }
    }

    private fun finish(pkg: String, moved: Boolean, reason: String) {
        synchronized(inFlight) {
            inFlight.remove(pkg)
            activeViews.remove(pkg)
            pending.remove(pkg)?.let { handler.removeCallbacks(it) }
            pauseChecks.remove(pkg)?.forEach { handler.removeCallbacks(it) }
        }
        if (moved) {
            Logx.i(LogTags.NAV_UI, "承载任务搬移完成", "pkg" to pkg, "reason" to reason)
        } else {
            Logx.w(
                LogTags.NAV_UI,
                "承载任务没能搬到我们的虚拟屏（画中画可能显示为全屏）",
                "pkg" to pkg,
                "reason" to reason,
            )
        }
    }

    /** 一次尝试的结果。 */
    private enum class Result {
        /** 已经在我们的虚拟屏上。 */
        DONE,

        /** 搬完了。 */
        MOVED,

        /** 还没找到承载应用的 task（应用刚起来，task 还没建好）。 */
        NOT_FOUND,

        /** 取不到我们的虚拟屏 id。 */
        NO_DISPLAY_ID,

        /** 搬不了（缺 stackId）。 */
        CANNOT_MOVE,

        /** AMS 调用抛了。 */
        FAILED,

        /**
         * 找到了 task，但**读不到它的 displayId** → 不知道它在哪个屏上。
         *
         * 这跟「已在我们的屏上」是**两回事**：
         * 前者 = 判据不可用（读不到隐藏字段），后者 = 确确实实在上面。
         * 混为一谈会让排障时把「读不到」当成「正常」（踩过）。
         */
        UNKNOWN_DISPLAY,

        /** 用户正把承载应用全屏开在主屏上用 —— 这一轮不搬。 */
        USER_FULLSCREEN,
    }

    /** 跑一次。 */
    private fun runOnce(view: View, pkg: String): Result {
        if (userFullscreenActive(pkg)) return Result.USER_FULLSCREEN
        val ctx = view.context
        val ourId = ActivityEmbed.virtualDisplayIdOf(view) ?: return Result.NO_DISPLAY_ID
        // 两块屏的度量（dp）：
        // - **我们的虚拟屏** —— 判「在不在我们屏上」要比它；
        // - **主屏**（我们自己的窗口所在那块屏）—— 比不上它就说明「不在我们屏上」。
        val ourMetrics = metricsOf(displayById(ctx, ourId))
        val mainMetrics = metricsOf(view.display)
        val tasks = runCatching {
            (ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)
                ?.getRunningTasks(MAX_TASKS)
        }.getOrNull() ?: return Result.NOT_FOUND
        if (tasks.isEmpty()) return Result.NOT_FOUND

        val snapshots = tasks.map { t ->
            HostTaskMigrator.TaskSnapshot(
                taskId = readInt(t, "taskId") ?: readInt(t, "id") ?: -1,
                stackId = readInt(t, "stackId"),
                // API 29+ 才有这个字段；API 28 上恒为 null（→ 走「显示配置」那条路）
                displayId = ActivityEmbed.displayIdOfTask(t),
                pkg = t.baseActivity?.packageName ?: t.topActivity?.packageName ?: "",
                // 任务所在屏的显示配置（dp 尺寸）—— API 28 上判「在哪块屏」就靠它
                screenWidthDp = readConfigDp(t, "screenWidthDp"),
                screenHeightDp = readConfigDp(t, "screenHeightDp"),
            )
        }
        // **先找「跑到别的屏上」的那个 task**。
        //
        // 承载应用（实测高德）进来之后自己会再起一个活动、建一个**新 task**；
        // 那个 task 不带 `launchDisplayId`，会被 AMS 放到默认显示器上（全屏抢屏）。
        // 老代码只挑「第一个有 stackId 的 task」，挑中的是**还留在虚拟屏上的那个** →
        // 判成「已在我们的虚拟屏上」→ 收工，于是满屏的高德没人管。
        // 现在优先挑「不在我们屏上」的那个，把它搬回来。
        val mine = snapshots.filter { it.pkg == pkg }
        if (mine.isEmpty()) return Result.NOT_FOUND
        val escaped = mine.firstOrNull {
            HostTaskMigrator.isOnOurDisplay(it, ourId, ourMetrics, mainMetrics) == false
        }
        val host = escaped ?: HostTaskMigrator.pickHostTask(mine, pkg) ?: return Result.NOT_FOUND
        if (escaped != null) {
            Logx.d(
                LogTags.NAV_UI,
                "承载任务跑到别的屏上，优先搬它",
                "pkg" to pkg,
                "task" to host.taskId,
                "stack" to host.stackId,
                "size" to "${host.screenWidthDp}x${host.screenHeightDp}",
                "候选" to mine.size,
            )
        }
        // 诊断行（**限频**：每次搬移只有几行）：把「我们看到的」原样记下来。
        //
        // 为什么必须记：`displayId` / `stackId` 都是**隐藏字段**，
        // 各版本字段集又不一样（AOSP 9 的 RunningTaskInfo **没有** displayId），
        // 所以把真实字段名和真实值打出来，排障时一眼能看出「读到了什么」。
        Logx.d(
            LogTags.NAV_UI,
            "承载任务快照",
            "pkg" to pkg,
            "our" to ourId,
            "task" to host.taskId,
            "stack" to host.stackId,
            "display" to host.displayId,
            "size" to "${host.screenWidthDp}x${host.screenHeightDp}",
            "ourSize" to ourMetrics?.let { "${it.widthDp}x${it.heightDp}" },
            "mainSize" to mainMetrics?.let { "${it.widthDp}x${it.heightDp}" },
            "fields" to taskFieldNames(),
        )

        // 判「在不在我们的虚拟屏上」——
        // **不知道就不搬**（宁可不动，也不能误搬一个本来就在对的地方的 task）。
        val onOurs = HostTaskMigrator.isOnOurDisplay(host, ourId, ourMetrics, mainMetrics)
        if (onOurs == null) return Result.UNKNOWN_DISPLAY
        if (onOurs) {
            clearUserFullscreen(pkg)
            return Result.DONE
        }

        // 平台支不支持 task 级搬法（AOSP 10+ 在 IActivityTaskManager；AOSP 9 在 IActivityManager 只有搬栈）
        val taskApi = hasMethod("moveTaskToDisplay", 3)
        val api = HostTaskMigrator.planMove(host, taskApi) ?: return Result.CANNOT_MOVE

        var usedApi = api.name
        val ok = when (api) {
            HostTaskMigrator.MoveApi.TASK_TO_DISPLAY -> {
                moveTaskToDisplay(host.taskId, ourId) ||
                    (host.stackId != null && !stackHasOtherApps(host.stackId, pkg) && moveStackToDisplay(host.stackId, ourId).also { if (it) usedApi = "STACK_TO_DISPLAY" }) ||
                    relaunchOnVirtualDisplay(view, pkg).also { if (it) usedApi = "START_ON_VD" }
            }
            HostTaskMigrator.MoveApi.STACK_TO_DISPLAY -> {
                // API 28 上 moveStackToDisplay 会把整个栈（包括同栈的 QQ 音乐、AppPane 等其它应用）
                // 一起搬进虚拟屏。若栈内混有其它应用：
                // 1) 若虚拟屏上已有栈，优先 moveTaskToStack 只搬单个 task；
                // 2) 否则通过 ActivityView 定向拉起（不触发同步递归 schedule）。
                val hostStackId = host.stackId
                if (hostStackId == null) {
                    false
                } else if (stackHasOtherApps(hostStackId, pkg)) {
                    val targetStackOnVd = findStackOnDisplay(ourId, pkg)
                    val movedSingle = if (targetStackOnVd != null && host.taskId > 0) {
                        moveTaskToStack(host.taskId, targetStackOnVd, toTop = true).also {
                            if (it) usedApi = "TASK_TO_STACK"
                        }
                    } else {
                        false
                    }
                    if (movedSingle) {
                        true
                    } else if (host.taskId > 0 && isolateAndMoveStackToDisplay(hostStackId, host.taskId, ourId, pkg)) {
                        usedApi = "ISOLATE_STACK_TO_DISPLAY"
                        true
                    } else {
                        Logx.w(
                            LogTags.NAV_UI,
                            "源栈混有其它应用且无法单任务剥离，改用定向拉起",
                            "pkg" to pkg,
                            "stack" to host.stackId,
                            "to" to ourId,
                        )
                        relaunchOnVirtualDisplay(view, pkg).also { if (it) usedApi = "START_ON_VD" }
                    }
                } else {
                    moveStackToDisplay(host.stackId, ourId) ||
                        relaunchOnVirtualDisplay(view, pkg).also { if (it) usedApi = "START_ON_VD" }
                }
            }
        }
        if (!ok) return Result.FAILED
        evictForeignStacksFromVirtualDisplay(ourId, pkg)
        Logx.i(
            LogTags.NAV_UI,
            "承载任务搬到我们的虚拟屏",
            "pkg" to pkg,
            "api" to usedApi,
            "task" to host.taskId,
            "stack" to host.stackId,
            "from" to host.displayId,
            "to" to ourId,
        )
        return Result.MOVED
    }

    /** 读一个 int 字段（隐藏字段用；读不到返回 null）。 */
    private fun readInt(obj: Any, name: String): Int? = runCatching {
        obj.javaClass.getField(name).getInt(obj)
    }.getOrNull()

    /** 读一个 long 字段（隐藏字段用；读不到返回 null）。 */
    private fun readLong(obj: Any, name: String): Long? = runCatching {
        obj.javaClass.getField(name).getLong(obj)
    }.getOrNull()

    /**
     * 读任务所在屏的**显示配置**里的一个 dp 值（`screenWidthDp` / `screenHeightDp`）。
     *
     * `RunningTaskInfo.configuration` 是**公开字段**（AOSP 9 就有），
     * 它记的是**任务所在那块屏**的配置 → API 28 上判断「task 在哪块屏」
     * 就靠它（实测：`RunningTaskInfo` 里**没有** `displayId`）。
     */
    private fun readConfigDp(task: Any, name: String): Int? = runCatching {
        val cfg = task.javaClass.getField("configuration").get(task)
                as? android.content.res.Configuration ?: return null
        cfg.javaClass.getField(name).getInt(cfg)
    }.getOrNull()

    /** 按 displayId 取那块屏（拿不到返回 null）。 */
    private fun displayById(ctx: Context, displayId: Int): android.view.Display? = runCatching {
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? android.hardware.display.DisplayManager
        dm?.getDisplay(displayId)
    }.getOrNull()

    /**
     * 一块屏的度量（dp）。
     *
     * 用 `getRealSize()`（**未做兼容缩放**的真实尺寸）+ 密度换算成 dp ——
     * 跟任务的 `Configuration.screenWidthDp` 是同一个口径，才能直接比。
     */
    private fun metricsOf(display: android.view.Display?): HostTaskMigrator.DisplayMetrics? {
        val d = display ?: return null
        return runCatching {
            val size = android.graphics.Point()
            d.getRealSize(size)
            val dm = android.util.DisplayMetrics()
            d.getMetrics(dm)
            val dpi = dm.densityDpi.takeIf { it > 0 } ?: 160
            HostTaskMigrator.DisplayMetrics(
                widthDp = size.x * 160 / dpi,
                heightDp = size.y * 160 / dpi,
            )
        }.getOrNull()
    }

    /**
     * 运行时这个 task 类**真实**的公开字段名（诊断用）。
     *
     * 为什么需要它：`RunningTaskInfo` 的字段集**按版本不同**
     * AOSP 9 里**没有** `displayId`（在设备上数过字段），
     * AOSP 10 才加的。想知道「这个平台上到底能读到什么」，
     * 最快的办法就是把真实字段名打出来，而不是照着某个版本的源码猜。
     */
    private fun taskFieldNames(): String = runCatching {
        ActivityManager.RunningTaskInfo::class.java.fields
            .map { it.name }
            .sorted()
            .joinToString(",")
    }.getOrDefault("")

    /** API 29+ 优先取 `ActivityTaskManager.getService()`，否则退回 `ActivityManager.getService()`。 */
    private fun taskService(): Any? {
        val atm = runCatching {
            Class.forName("android.app.ActivityTaskManager")
                .getMethod("getService")
                .invoke(null)
        }.getOrNull()
        return atm ?: service()
    }

    /** AMS 服务代理（`ActivityManager.getService()`，隐藏方法）。 */
    private fun service(): Any? = runCatching {
        ActivityManager::class.java.getMethod("getService").invoke(null)
    }.getOrNull()

    /** 平台支不支持某个任务管理方法（同时查 `IActivityTaskManager` 与 `IActivityManager`）。 */
    private fun hasMethod(name: String, argCount: Int): Boolean = runCatching {
        listOfNotNull(taskService(), service()).any { svc ->
            svc.javaClass.methods.any { it.name == name && it.parameterTypes.size == argCount }
        }
    }.getOrDefault(false)

    /**
     * 检查指定栈里是否混有其它包名的任务（如 QQ 音乐、`ecarx.launcher3/.AppPane`）。
     *
     * **失败保守返回 `true`**：查不到栈信息时绝不盲目 `moveStackToDisplay`，
     * 防止异常/反射失败时把包含其它应用的共享栈整栈拖进虚拟屏。
     */
    private fun stackHasOtherApps(stackId: Int, pkg: String): Boolean = runCatching {
        val svc = taskService() ?: return@runCatching true
        val rawStacks = svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
            ?: return@runCatching true
        var found = false
        for (info in rawStacks) {
            if (info == null) continue
            val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
            if (sid != stackId) continue
            found = true
            val topPkg = runCatching {
                (info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName)?.packageName
            }.getOrNull()
            if (!topPkg.isNullOrBlank() && topPkg != pkg) return@runCatching true
            val names = runCatching {
                (info.javaClass.getField("taskNames").get(info) as? Array<*>)?.mapNotNull { it as? String }
            }.getOrNull().orEmpty()
            if (names.any { name -> !name.startsWith("$pkg/") && name != pkg }) return@runCatching true
            val ids = runCatching {
                info.javaClass.getField("taskIds").get(info) as? IntArray
            }.getOrNull()
            if (ids != null && ids.size > 1) return@runCatching true
        }
        // 找不到目标 stackId 时也按「保守不搬整栈」处理
        !found
    }.getOrDefault(true)

    /** 在指定虚拟屏 [displayId] 上找一个可用于接纳 [pkg] 任务的栈 id。 */
    private fun findStackOnDisplay(displayId: Int, pkg: String): Int? = runCatching {
        if (displayId <= 0) return@runCatching null
        val svc = taskService() ?: return@runCatching null
        val rawStacks = svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
            ?: return@runCatching null
        var fallback: Int? = null
        for (info in rawStacks) {
            if (info == null) continue
            val did = runCatching { info.javaClass.getField("displayId").getInt(info) }.getOrNull() ?: continue
            if (did != displayId) continue
            val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
            val topPkg = runCatching {
                (info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName)?.packageName
            }.getOrNull()
            val names = runCatching {
                (info.javaClass.getField("taskNames").get(info) as? Array<*>)?.mapNotNull { it as? String }
            }.getOrNull().orEmpty()
            if (topPkg == pkg || names.any { it == pkg || it.startsWith("$pkg/") }) {
                return@runCatching sid
            }
            if (fallback == null) fallback = sid
        }
        fallback
    }.getOrNull()

    /**
     * 把误落到我们虚拟屏 [ourDisplayId] 上的**异包名栈**（如 QQ 音乐、AppPane）迁回主屏（display 0）。
     *
     * 虚拟屏是画中画专用的 `ActivityView`，只应承载 [pkg]；若历史原因或系统 reparent
     * 把其它应用的栈带了进来，迁回主屏既能恢复画中画，也不会杀掉该应用进程。
     */
    fun evictForeignStacksFromVirtualDisplay(ourDisplayId: Int, pkg: String) {
        if (ourDisplayId <= 0 || pkg.isBlank()) return
        runCatching {
            val svc = taskService() ?: return@runCatching
            val rawStacks = svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
                ?: return@runCatching
            for (info in rawStacks) {
                if (info == null) continue
                val did = runCatching { info.javaClass.getField("displayId").getInt(info) }.getOrNull() ?: continue
                if (did != ourDisplayId) continue
                val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
                val topPkg = runCatching {
                    (info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName)?.packageName
                }.getOrNull()
                val names = runCatching {
                    (info.javaClass.getField("taskNames").get(info) as? Array<*>)?.mapNotNull { it as? String }
                }.getOrNull().orEmpty()
                val containsTarget = topPkg == pkg || names.any { it == pkg || it.startsWith("$pkg/") }
                if (!containsTarget) {
                    val moved = moveStackToDisplay(sid, android.view.Display.DEFAULT_DISPLAY)
                    Logx.w(
                        LogTags.NAV_UI,
                        "虚拟屏发现异包名栈，已迁回主屏",
                        "pkg" to pkg,
                        "foreignTop" to topPkg,
                        "stack" to sid,
                        "from" to ourDisplayId,
                        "moved" to moved,
                    )
                }
            }
        }
    }

    /**
     * 当外部入口（如 Dock / 应用抽屉）把 [pkg] 合并进主屏的混合栈 [stackId] 时，
     * 先把同栈里的异包名任务（如 QQ 音乐）移到主屏另一个标准栈，再把只剩 [hostTaskId] 的
     * [stackId] 搬到虚拟屏 [ourId]，最后把主屏焦点稳回桌面（Stack #0）。
     */
    private fun isolateAndMoveStackToDisplay(
        stackId: Int,
        hostTaskId: Int,
        ourId: Int,
        pkg: String,
    ): Boolean = runCatching {
        val svc = taskService() ?: return@runCatching false
        val rawStacks = svc.javaClass.getMethod("getAllStackInfos").invoke(svc) as? List<*>
            ?: return@runCatching false

        var foreignTaskIds: List<Int> = emptyList()
        var homeStackId: Int? = null
        var otherStandardStackId: Int? = null

        for (info in rawStacks) {
            if (info == null) continue
            val sid = runCatching { info.javaClass.getField("stackId").getInt(info) }.getOrNull() ?: continue
            val did = runCatching { info.javaClass.getField("displayId").getInt(info) }.getOrNull() ?: continue
            val topActivity = runCatching {
                info.javaClass.getField("topActivity").get(info) as? android.content.ComponentName
            }.getOrNull()
            val ids = runCatching {
                (info.javaClass.getField("taskIds").get(info) as? IntArray)?.toList()
            }.getOrNull().orEmpty()

            if (sid == stackId) {
                foreignTaskIds = ids.filter { it != hostTaskId }
            } else if (did == android.view.Display.DEFAULT_DISPLAY) {
                val isHome = sid == 0 || topActivity?.className?.endsWith(".Launcher") == true
                if (isHome) {
                    homeStackId = sid
                } else if (otherStandardStackId == null && ids.isNotEmpty()) {
                    otherStandardStackId = sid
                }
            }
        }

        if (foreignTaskIds.isEmpty()) {
            return@runCatching moveStackToDisplay(stackId, ourId)
        }
        val targetOther = otherStandardStackId ?: return@runCatching false
        for (tid in foreignTaskIds) {
            if (!moveTaskToStack(tid, targetOther, toTop = false)) {
                return@runCatching false
            }
        }
        val moved = moveStackToDisplay(stackId, ourId)
        // 把主屏焦点稳回桌面，防止接收异包名任务的 otherStandardStackId 盖住桌面。
        if (homeStackId != null) setFocusedStack(homeStackId)
        if (moved) {
            setFocusedStack(stackId)
            Logx.i(
                LogTags.NAV_UI,
                "已从混合栈剥离异包名任务并单栈迁回虚拟屏",
                "pkg" to pkg,
                "stack" to stackId,
                "evictedTasks" to foreignTaskIds.joinToString(","),
                "evictedToStack" to targetOther,
                "to" to ourId,
            )
        }
        moved
    }.getOrDefault(false)

    /** `setFocusedStack(stackId)`（恢复焦点用）。 */
    private fun setFocusedStack(stackId: Int): Boolean {
        for (svc in listOfNotNull(taskService(), service()).distinct()) {
            val ok = runCatching {
                svc.javaClass.getMethod("setFocusedStack", Int::class.javaPrimitiveType)
                    .invoke(svc, stackId)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /** `moveTaskToStack(taskId, stackId, toTop)`（AOSP 9 单任务跨栈搬迁，不牵连源栈内其它 App）。 */
    private fun moveTaskToStack(taskId: Int, stackId: Int, toTop: Boolean): Boolean {
        for (svc in listOfNotNull(taskService(), service()).distinct()) {
            val ok = runCatching {
                val m = svc.javaClass.getMethod(
                    "moveTaskToStack",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                )
                m.invoke(svc, taskId, stackId, toTop)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /**
     * 通过 `ActivityView` 定向把 [pkg] 重新拉回虚拟屏（不牵连原栈内其它 App）。
     *
     * 关键：必须传 `scheduleMigration = false`，绝不能在 `runOnce()` 内同步递归调用
     * `HostTaskMigration.schedule()`（否则共享栈场景下会形成无限同步递归直到 `StackOverflowError`）。
     */
    private fun relaunchOnVirtualDisplay(view: View, pkg: String): Boolean = runCatching {
        val intent = view.context.packageManager.getLaunchIntentForPackage(pkg)
            ?.addFlags(ActivityEmbed.PIP_LAUNCH_FLAGS)
            ?: return@runCatching false
        ActivityEmbed.startActivity(view, intent, scheduleMigration = false)
        true
    }.getOrDefault(false)

    /** `moveTaskToDisplay(taskId, displayId, toFront)`（AOSP 10+）。 */
    private fun moveTaskToDisplay(taskId: Int, displayId: Int, toFront: Boolean = true): Boolean {
        for (svc in listOfNotNull(taskService(), service()).distinct()) {
            val ok = runCatching {
                val m = svc.javaClass.getMethod(
                    "moveTaskToDisplay",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                )
                m.invoke(svc, taskId, displayId, toFront)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    /** `moveStackToDisplay(stackId, displayId)`（AOSP 9 / API 28 与 API 29 IActivityTaskManager）。 */
    private fun moveStackToDisplay(stackId: Int, displayId: Int): Boolean {
        for (svc in listOfNotNull(taskService(), service()).distinct()) {
            val ok = runCatching {
                val m = svc.javaClass.getMethod(
                    "moveStackToDisplay",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                )
                m.invoke(svc, stackId, displayId)
                true
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }
}
