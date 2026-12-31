package com.cufiles.ui.browser

import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationError
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder

/**
 * **已加载内容**的跨实例保留区（1.7.1 用户第 ⑤ 条）。
 *
 * ## 用户原话
 *
 * > 「进入设置然后退出后**不要重新刷新主界面文件**」
 *
 * ## 为什么"返回时一定会重读"（根因）
 *
 * 浏览器的组合树在 `AnimatedContent` 里是按**路由整块回收**的：切到设置页时
 * `BrowserScreen` 整棵子树离开组合，返回时重建。1.4.0 已经把 `DualPaneNavigator`
 * 提到导航层（所以**目录与历史**保住了），1.5.0 又把侧栏展开态提了上去 ——
 * 但**列表数据本身**仍留在页面里：
 *
 * ```
 * BrowserScreen（被回收）
 *   └ remember(activeRepository) { BrowserState(…) }
 *         └ PaneUiState { location, entries, error }
 * ```
 *
 * 于是返回时：
 * 1. `rememberDefaultRepository(shizukuEpoch)` 重新求值 ⇒ **仓库是新的对象**；
 * 2. `remember(activeRepository) { BrowserState(…) }` 的 key 变了 ⇒ 新 `BrowserState`，
 *    两栏 `PaneUiState` 都是空的；
 * 3. `LaunchedEffect(loadKey, activeRepository)` 的 key 也变了 ⇒ **真的发一次 `list()`**。
 *
 * 用户看到的就是：返回主界面 → 列表空一下 → 重新填上（重排一遍、滚动回到顶部）。
 * 那就是他说的「重新刷新主界面文件」。
 *
 * ## 为什么是"进程级保留区"而不是把 `BrowserState` 提到导航层
 *
 * 提到 `AppNavHost` 是 1.4.0 那条的修法，但它要改 `ui/AppNavHost.kt`（本轮不在
 * 本任务的改动范围里），而且 `BrowserState` 需要 `scope` / `onMessage` / `Activity Context`
 * 这些**属于页面**的东西 —— 把它整个提上去会让导航层持有页面的副作用。
 *
 * 所以这里只把**纯数据**（`location` + `entries` + `error`）留在进程级，
 * 页面重建后"接管"它。这也是本工程已有的模式（`RemoteStoreStore` / `DirectorySizeCache.shared`）。
 *
 * ## 为什么必须带 **key**（而不是按槽位存一份）
 *
 * 保留的内容只在**同一个问题**下才算答案：同一个槽位、同一个目录、同一套排序 /
 * 过滤、**同一条通道口径**。任一项变了 → key 不匹配 → **不接管**，照常去读。
 * 关键的是最后一项：用户可能在设置页里换了授权通道、或拨了「仅使用 Root」——
 * 那时旧列表是**另一条通道**读出来的，绝不能当成新口径的答案。
 *
 * ## 什么时候必须**主动**丢弃
 *
 * 任何"用户明确要求重新读"的动作：下拉刷新、小悬窗「刷新」、新建条目成功后。
 * 见 [invalidate]。否则"新建完再进设置再返回"会看到**没有新文件夹**的旧列表。
 *
 * ## 内存
 *
 * 每槽位**一份**快照（不是历史）：一屏 2500 项的列表约 2500 × 一个 `FileEntry`
 * （≈120B）≈ 300KB，两栏 600KB 上限。与"每次返回都重新 `list()` 2500 项"相比，
 * 这是明确的净赢。
 *
 * ## 单测隔离
 *
 * `BrowserState` 的构造参数默认 `null`（**不保留**），只有 `BrowserScreen` 显式传
 * [shared]。直接构造状态机的单测因此完全不受这个单例影响（不会跨用例串数据）。
 */
class BrowserContentRetention {

    /**
     * 一份内容的身份：**同 key 才允许接管**。
     *
     * @property channel 通道口径签名（见 [com.cufiles.data.FileRepository.contentSignature]）。
     *   换通道 / 换「仅使用 Root」之后签名会变 —— 那时旧内容不能被当成新口径的答案。
     */
    data class Key(
        val slot: Slot,
        val channel: String,
        val location: FileLocation,
        val sortOrder: SortOrder,
        val filter: ListFilter,
    )

    /** 一次已加载内容的快照。 */
    data class Snapshot(
        val key: Key,
        val entries: List<FileEntry>,
        val error: FileOperationError?,
    )

    /** 两栏共两份快照 + 一份列表偏好（`synchronized` 足够：临界区只有几次引用赋值）。 */
    private val lock = Any()
    private val slots = HashMap<Slot, Snapshot>()
    private var sortOrder: SortOrder = SortOrder.DEFAULT
    private var listFilter: ListFilter = ListFilter.DEFAULT

    /**
     * 记下一次成功 / 失败的加载结果（以及当时的列表偏好）。
     *
     * @param key 由 [Key] 表达的身份（槽位 + 通道口径 + 目录 + 排序 + 过滤）。
     */
    fun store(key: Key, entries: List<FileEntry>, error: FileOperationError?) {
        synchronized(lock) {
            slots[key.slot] = Snapshot(key = key, entries = entries, error = error)
            this.sortOrder = key.sortOrder
            this.listFilter = key.filter
        }
    }

    /** 取 [key] 完全匹配的那份快照；不匹配 / 没有 ⇒ `null`（= 照常去读）。 */
    fun peek(key: Key): Snapshot? = synchronized(lock) { slots[key.slot]?.takeIf { it.key == key } }

    /** 上次生效的列表偏好（用于重建时恢复，避免"返回后排序被打回默认"）。 */
    fun sortOrderOrDefault(): SortOrder = synchronized(lock) { sortOrder }

    /** 上次生效的过滤条件（同上）。 */
    fun filterOrDefault(): ListFilter = synchronized(lock) { listFilter }

    /**
     * 丢弃某个槽位的内容（**用户明确要求重读**时调用：下拉刷新 / 小悬窗刷新 / 新建成功）。
     *
     * 只丢内容、不丢列表偏好：排序与过滤是用户的选择，不是"内容"。
     */
    fun invalidate(slot: Slot) {
        synchronized(lock) { slots.remove(slot) }
    }

    /** 丢弃两栏（「刷新」小悬窗 / 通道变化时）。 */
    fun clear() {
        synchronized(lock) { slots.clear() }
    }

    /** 当前是否留有某个槽位的内容（单测用）。 */
    fun has(slot: Slot): Boolean = synchronized(lock) { slots.containsKey(slot) }

    companion object {
        /**
         * 进程级实例（只在 `BrowserScreen` 里使用）。
         *
         * 与 `DirectorySizeCache.shared` 同一模式：**没有**任何 Activity 相关的状态，
         * 键里已经包含"哪个槽位 / 哪条目录 / 哪套偏好 / 哪条通道"。
         */
        val shared: BrowserContentRetention by lazy { BrowserContentRetention() }
    }
}
