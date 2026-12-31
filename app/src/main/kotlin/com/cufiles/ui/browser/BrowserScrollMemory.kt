package com.cufiles.ui.browser

import androidx.compose.foundation.lazy.LazyListState
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.core.ArchivePaths
import com.cufiles.data.FileEntry

/**
 * **栏内列表滚动位置**的跨实例保留区（0.1.21，用户第四次「返回动画依然没做好，不流畅」）。
 *
 * ## ⚠️ 这是「四代受害者」中的**第 4 代** —— 先读这张表
 *
 * | # | 版本 | 丢掉的东西 | 修法 |
 * |---|---|---|---|
 * | 1 | 1.4.0 | 双栏目录 / 访问历史 | `DualPaneNavigator` 提到导航层 |
 * | 2 | 1.5.0 | 侧栏展开态 | `sidebarOpen` 提到导航层 |
 * | 3 | 1.7.2 | 设置页滚动位置 + 顶栏折叠态 | `MiuixScrollBehavior`/`LazyListState` 提到导航层 |
 * | **4** | **0.1.21** | **浏览器列表滚动位置** | **本文件** |
 *
 * **共同根因（一句话）**：
 *
 * > **`AppNavHost` 的 `AnimatedContent` 按路由整块回收子树 ——
 * > 任何写在页面内部的 `remember` 都会在路由切换时丢失。**
 *
 * 完整分析（含"为什么不做通用 `rememberAcrossRoutes` 包装"）见
 * `docs/T5-BACK-ANIM-V4.md` §4.0。
 *
 * **遇到"返回后某个状态不对"时，按顺序问三句**：
 * 1. 这个状态是不是 `remember` 在页面内部？
 * 2. 这个页面是不是在 `AnimatedContent` 的 content lambda 里？
 * 3. 若是，**就是这一类缺陷** —— 别再去调动画参数了。
 *
 * ## 这个是第 4 代的具体形态
 *
 * 与 1.7.2 修的「设置页滚动位置丢失」是**同一机制**，但受害者是**浏览器**：
 *
 * | 观察 | 实测（`emulator-5554`，3 次重复，`uiautomator` 读 bounds） |
 * |---|---|
 * | 把左栏上滚（`返回上一级` 行离开首屏） | 首项 = `26-12-04 07:16 0B` @ y≈400 |
 * | 侧栏 → 设置 → 返回 | 首项 = **`返回上一级` @ y=377**（三次全部回到顶部） |
 *
 * 也就是说：**返回的那一帧，被揭开的浏览器整列从顶部重新开始**。
 * 与 1.7.2 那个 323px 跳一样，转场位移本身是平滑的，**跳的是内容** ——
 * 用户读成"不流畅"。
 *
 * ## 根因：`AnimatedContent` 按路由整块回收 ⇒ `rememberLazyListState` 是新的
 *
 * `BrowserPane` 在 `AppNavHost` 的 `AnimatedContent` 里是按路由整块回收的。
 * 进设置页时 `BrowserScreen` 整棵子树离开组合，内部所有 `remember` 一起丢：
 *
 * | 丢的东西 | 何时修的 |
 * |---|---|
 * | `DualPaneNavigator`（目录 / 历史） | 1.4.0（提到导航层） |
 * | 侧栏展开态 | 1.5.0（提到导航层） |
 * | 设置页滚动位置 + 顶栏折叠态 | 1.7.2（提到导航层） |
 * | **浏览器的滚动位置 + 首屏进场窗口** | **本轮（这里）** |
 *
 * ## 为什么是"进程级保留区"而不是把 `LazyListState` 提到导航层
 *
 * `LazyListState` 是 Compose 的**界面对象**（带 `ScrollMutateMutex`、`LazyLayoutInfo`、
 * 与测量管线绑定），把它提到 `AppNavHost` 意味着导航层持有页面的测量状态 ——
 * 一旦 `BrowserScreen` 在别的宿主（`@Preview`、未来分屏）里跑，就是两处抢同一个对象。
 *
 * 所以这里**只存"滚到哪"这个纯数据**（`index` + `offset`），页面重建后**接管**它。
 * 与 [BrowserContentRetention]（存列表内容）是同一个模式、同一个理由。
 *
 * ## 为什么必须带 key
 *
 * 同一个槽位在**不同目录**下的滚动位置没有可比性：
 * `/Android` 滚到第 300 项，`/DCIM` 只有 5 项 —— 直接套用会得到"越界后归零"，
 * 而"用户从设置页回来发现列表跳到第 300 项"比"回到顶部"更糟。
 *
 * key = (槽位, 目录)，与 `BrowserPane` 里 `key(location) { rememberLazyListState() }`
 * **同一个语义**：一份滚动状态绑一个目录。这里只是让那份状态活过"页面被回收"。
 *
 * ## 什么时候必须主动丢弃
 *
 * - 用户**显式刷新**（下拉刷新 / 小悬窗刷新 / 新建成功）：内容变了，旧位置不再有意义；
 * - 目录被移出保留区（见 [BrowserContentRetention.invalidate]）。
 *
 * 见 [forget]。
 */
class BrowserScrollMemory {

    /** 一份滚动位置的纯数据快照。 */
    data class Position(val index: Int, val offset: Int, val firstId: String? = null, val pinChild: Boolean = false)

    private val lock = Any()

    /** key = 槽位 → 目录 → 位置。两层 map 而不是复合 key：单测好断言、也便于整槽清理。 */
    private val positions = HashMap<Slot, HashMap<FileLocation, Position>>()

    /**
     * 记下 [state] 当前位置。
     *
     * 滚动停止、点进目录或页面离开组合时保存，跳过未测量的列表。
     */
    fun remember(slot: Slot, location: FileLocation, state: LazyListState) {
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull() ?: return
        val pos = Position(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, first.key as? String,
            state.layoutInfo.visibleItemsInfo.any { it.key == "pane-return-space" && it.size > 0 })
        synchronized(lock) {
            val history = positions.getOrPut(slot) { LinkedHashMap() }
            history.remove(location)
            history[location] = pos
            if (history.size > 128) history.remove(history.keys.first())
        }
    }

    /** 优先按首行身份恢复。若没有记录则定位刚离开的直接子目录（含压缩包根）。 */
    internal fun resolve(
        remembered: Position?, entries: List<FileEntry>, previous: FileLocation?,
    ): Position {
        if (remembered != null) {
            if (remembered.index == 0) return remembered
            val found = remembered.firstId?.let { id -> entries.indexOfFirst { it.id == id } } ?: -1
            if (found >= 0) return remembered.copy(index = found + 1)
            if (remembered.firstId == null && remembered.index <= entries.size) return remembered
        }
        val child = (previous as? FileLocation.LocalPath)?.let { ArchivePaths.parse(it) }
            ?.takeIf { it.isRoot }?.archiveLocation ?: previous
        val index = if (child == null) -1 else entries.indexOfFirst { it.toLocation() == child }
        return Position(index + 1, 0, pinChild = index >= 0)
    }

    /** 取 [slot] 在 [location] 下记过的位置；没有 ⇒ `null`（照常从顶部开始）。 */
    fun peek(slot: Slot, location: FileLocation): Position? = synchronized(lock) {
        positions[slot]?.get(location)
    }

    /** 丢掉一个（槽位, 目录）的位置 —— 用户显式刷新后调用。 */
    fun forget(slot: Slot, location: FileLocation) {
        synchronized(lock) { positions[slot]?.remove(location) }
    }

    /** 丢掉整个槽位（`clear()` 刷新两栏时）。 */
    fun forgetSlot(slot: Slot) {
        synchronized(lock) { positions.remove(slot) }
    }

    /** 单测用：某槽位是否记过某个目录。 */
    fun has(slot: Slot, location: FileLocation): Boolean = peek(slot, location) != null

    companion object {
        /**
         * 进程级实例（只在 `BrowserScreen` 里使用）。
         *
         * 与 `DirectorySizeCache.shared` / `BrowserContentRetention.shared` 同一模式：
         * **没有**任何 Activity 相关状态，键里已包含"哪个槽位 / 哪条目录"。
         */
        val shared: BrowserScrollMemory by lazy { BrowserScrollMemory() }
    }
}
