package com.cufiles.ui.browser

import com.cufiles.ui.open.prefix

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.DualPaneSnapshot
import com.cufiles.core.AccessModes
import com.cufiles.core.BreadcrumbTrail
import com.cufiles.core.BreadcrumbView
import com.cufiles.core.ArchivePaths
import androidx.compose.runtime.mutableIntStateOf
import com.cufiles.core.PathSegment
import com.cufiles.data.ArchiveFormats
import com.cufiles.core.FileLocation
import com.cufiles.core.NativePermission
import com.cufiles.core.OpenKind
import com.cufiles.core.TextOpenPolicy
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortDirection
import com.cufiles.data.SortField
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * 0.1.71：某个目录里**刚刚被文件操作改过**的条目名字（用于列表里临时显示小米品牌色）。
 *
 * 删除不登记（用户明确排除删除）。它只在 `/` 目录刷新或离开目录时清除：
 * 返回上一级再回来、手动下拉刷新、两栏刷新、`reloadBoth` 都会清；
 * 操作成功后的自动重读（`refreshPane(preserveHighlights = true)`）保留。
 */
internal data class ChangedEntryMark(
    val directory: FileLocation,
    val names: Set<String>,
)

/**
 * 单个槽位的列表视图状态：目录读取结果 + 多选。
 *
 * 这里**不持有任何导航历史**——历史只有 [DualPaneNavigator] 一份真值源，
 * 本类只缓存「当前目录列出来的东西」与「界面上的选择集合」。
 */
@Stable
class PaneUiState(private val scope: CoroutineScope? = null) {

    /**
     * **已加载内容所属**的位置。
     *
     * 读取代号是「原子切换」：读取开始时**不动**这个字段，等结果真的到手才与
     * [entries] 一起翻转（见 [beginLoad] / [setResult]）。因此界面观察它时只会看到
     * 「旧目录 + 旧内容」→「新目录 + 新内容」**一次**变化，不会出现
     * 「新目录 + 旧内容」那个中间态（用户反馈的「闪两次」正是它）。
     */
    var location: FileLocation? by mutableStateOf(null)
        private set

    /**
     * 最近一次请求读取的目标目录（可能还没加载出来）。
     *
     * 只用于两件事：判定回包是否**过期**（连点两个文件夹时，先发的请求后到，
     * 不能把界面拽回前面的目录），以及在读取失败时知道该给哪个目录记错误。
     */
    var requested: FileLocation? by mutableStateOf(null)
        private set

    /** Keep the original sorted listing so typing and cancellation never need another directory read. */
    internal var directoryEntries: List<FileEntry> by mutableStateOf(emptyList(), referentialEqualityPolicy())
        private set
    internal var keyword by mutableStateOf("")
        private set
    internal var filtering by mutableStateOf(false)
        private set
    private var filterJob: Job? = null

    /** Only visible entries participate in selection, menus, drag and media navigation. */
    var entries: List<FileEntry> by mutableStateOf(emptyList(), referentialEqualityPolicy())
        private set

    internal fun filterNames(query: String) {
        val term = query.trim()
        if (term == keyword) return
        keyword = term
        projectEntries()
    }

    private fun replaceDirectory(loaded: List<FileEntry>) {
        directoryEntries = loaded
        projectEntries()
    }

    private fun projectEntries() {
        filterJob?.cancel()
        filterJob = null
        swipeAnchorId = null
        val source = directoryEntries
        val term = keyword
        fun publish(result: List<FileEntry>) {
            entries = result
            if (selectedIds.isNotEmpty()) {
                val selected = selectedIds
                selectedIds = result.mapNotNullTo(hashSetOf()) { it.id.takeIf(selected::contains) }
            }
            filtering = false
        }
        if (term.isEmpty() || source.isEmpty()) {
            publish(source)
        } else if (scope == null || source.size <= 512) {
            publish(source.filter { it.name.contains(term, ignoreCase = true) })
        } else {
            filtering = true
            entries = emptyList()
            filterJob = scope.launch {
                val result = withContext(Dispatchers.Default) {
                    val context = currentCoroutineContext()
                    source.filterIndexed { index, item ->
                        if (index % 128 == 0) context.ensureActive()
                        item.name.contains(term, ignoreCase = true)
                    }
                }
                if (isActive && source === directoryEntries && keyword == term) publish(result)
            }
        }
    }

    /** 是否正在读取。 */
    var loading: Boolean by mutableStateOf(false)
        private set

    /** 读取失败的原因；成功时为 `null`。 */
    var error: FileOperationError? by mutableStateOf(null)
        private set

    var encryptedArchive by mutableStateOf(false)
        private set
    var listingRevision by mutableIntStateOf(0)
        private set

    /** 已勾选的条目 id。 */
    var selectedIds: Set<String> by mutableStateOf(emptySet())
        private set

    /**
     * 0.1.83：连续右滑的锚点 id。
     *
     * 只有**紧接的下一次行交互仍是右滑**时才参与范围选择；任何点击 / 底栏动作 /
     * 换目录都会调用 [resetSwipeAnchor] 清掉它。每个栏各自持有，互不影响另一栏。
     */
    var swipeAnchorId: String? by mutableStateOf(null)
        private set

    /**
     * 0.1.83：本栏列表当前是否在滚动/惯性滑动。
     * 由 `PaneList` 观察 LazyListState 写入；信息栏目录大小统计据此在滚动期间
     * 暂停/取消，避免初次启动上下滑动时后台 statTree 抢资源掉帧。
     */
    var scrolling: Boolean by mutableStateOf(false)
        private set

    fun updateScrolling(value: Boolean) {
        if (scrolling != value) scrolling = value
    }

    /**
     * 用户**刚刚点名要去的**目录（1.7.0 用户第 ③ 条「点击文件夹立刻进入」）。
     *
     * ## 它存在的唯一理由：让"转场"和"数据"解耦
     *
     * 1.6.1 及以前，`AnimatedContent` 的 `targetState` 挂在 [location]（**已加载**的目录）上。
     * 那是 0.8.0 为解决「闪两次」定下来的，代价是：**点下文件夹后，只要 `list()` 没回来，
     * 界面一帧都不动**。原生通道 8~40ms 还好，特权通道冷启动 / 几千项的目录要 300ms+，
     * 用户看到的是"点了没反应，然后突然换了一屏" —— 正是本轮用户第 ③ 条说的
     * 「点击文件夹立刻进入」。
     *
     * 现在：**点下的那一帧**就把 [expect] 写成本次导航目标，转场立刻开始；
     * 数据回来后再由 [setResult] 把 [location] 与 [entries] 原子地换掉，
     * 界面在"新页面"里把加载态换成真实内容（见 `BrowserPane` 的 `PaneLoadingRows`）。
     *
     * ## 为什么不是直接改 [location]
     *
     * [location] 与 [entries] 必须**同帧翻转**（否则会出现"新目录 + 旧列表"这种
     * 自相矛盾的中间态，也就是 0.8.0 修掉的那个 bug）。这里新增的字段只表达
     * "视觉上已经去哪了"，不携带任何内容，所以它可以和 [entries] 不同步 ——
     * 两者分别回答"该画哪个页面"与"这个页面有什么内容"。
     */
    var expected: FileLocation? by mutableStateOf(null)
        private set

    /** 登记"视觉上先进入 [target]"，数据还没到。 */
    fun expect(target: FileLocation) {
        if (expected != target) expected = target
    }

    /** 数据到了（或失败），视觉目标与已加载目录重新合一。 */
    fun settleExpectation() {
        if (expected != null) expected = null
    }

    /**
     * **上一页**的位置与内容（1.7.0，配合 [expect] 的转场）。
     *
     * ## 为什么必须有它
     *
     * `AnimatedContent` 在换目录期间**同时组合两页**：正在离开的旧页与正在进入的新页。
     * 旧页的内容只能来自"换之前的那份列表" —— 而 [entries] 已经和 [location] 一起
     * 翻成新目录的了。没有这份快照，旧页会在滑出的那 180ms 里**突然变成空/骨架**，
     * 用户看到的就是"内容先消失、再从右边推进来"，正是 0.8.0 修掉的那个观感。
     *
     * 只保留**一页**：`AnimatedContent` 的 targetState 中途重定向时，它会把当前正在
     * 动画的内容当作新的 initial、丢弃更早的那一页 —— 因此任何时刻最多只有两页存在
     * （"当前"与"上一页"），一个槽位就够。这也是为什么不用 `Map`：那会让几份
     * 2500 项的列表一直挂在内存里。
     */
    var previousLocation: FileLocation? by mutableStateOf(null)
        private set

    /** [previousLocation] 的内容快照。 */
    var previousEntries: List<FileEntry> by mutableStateOf(emptyList())
        private set

    /**
     * 最近几页的内容快照（0.1.60：支撑**连续点击**期间的转场）。
     *
     * `AnimatedContent` 在快速连点时可能同时保留多张正在滑出的旧页面；
     * 只留 `previousLocation` 一张的话，第二下连点会让更早的那页在滑出途中
     * 突然取不到内容 ⇒ 列表塌成「..」/ 骨架 ⇒ 画面"怪卡的"。
     * 这里按最近使用顺序保留最多 [MaxPageSnapshots] 页；每页只是对不可变列表的引用，
     * 不复制条目。
     */
    private var pageSnapshots: List<PageSnapshot> by mutableStateOf(emptyList())

    private data class PageSnapshot(val location: FileLocation, val entries: List<FileEntry>)

    private fun rememberPageSnapshot(page: FileLocation, entries: List<FileEntry>) {
        pageSnapshots = (listOf(PageSnapshot(page, entries)) + pageSnapshots.filterNot { it.location == page })
            .take(MaxPageSnapshots)
    }

    /**
     * 某一页该画的内容：当前目录画 [entries]，最近滑出的旧页画各自的内容快照，
     * 其余（还没加载过的目录）返回 `null` ⇒ 调用方画骨架。
     */
    fun entriesFor(page: FileLocation): List<FileEntry>? {
        if (page == location) return entries
        return pageSnapshots.firstOrNull { it.location == page }?.entries
    }

    private companion object {
        /** 连续点击时最多保留几张滑出页的内容快照（超出后淘汰最旧的一页）。 */
        const val MaxPageSnapshots = 3
    }

    /** 是否已勾选至少一项。 */
    val hasSelection: Boolean get() = !filtering && selectedIds.isNotEmpty()

    /** 是否全部条目都已勾选（空列表不算全选，避免空目录显示全选态）。 */
    val allSelected: Boolean
        get() = entries.isNotEmpty() && entries.all { it.id in selectedIds }

    /**
     * 标记开始读取 [target]。
     *
     * **刻意不写 [location]、也不清 [entries]**：这两件事必须等结果到手后由
     * [setResult] / [setError] 一次性完成（数据层的「原子切换」）。
     *
     * 为什么不能在这里就切 [location]（用户反馈的「点文件夹后内容闪两次」）：
     * `location` 一变，界面当帧就会认为「我在新目录了」，但 [entries] 还是旧目录的
     * 内容 —— 于是先闪一次「新面包屑 + 旧列表」，等结果回来再闪一次「新列表」。
     * 反过来，若在这里清空 [entries]，则先闪一次空列表（"正在加载"），同样多一次变化。
     * 只有「[location] 与 [entries] 同帧翻转」才能让界面只变一次。
     */
    fun beginLoad(target: FileLocation) {
        requested = target
        // 0.1.60：读取已经转向新目标时，旧的未决视觉目标随之作废
        // （例如面包屑跳转不一定先写 expect；若保留旧目标会误拒新目标的回包）。
        if (expected != null && expected != target) expected = null
        loading = true
        error = null
    }

    /**
     * **接管**一份已经读好的内容（1.7.1 用户第 ⑤ 条：从设置页返回不重读）。
     *
     * ## 为什么需要它（而不是在构造时给 `entries` 一个初值）
     *
     * 数据层的契约是「[location] 与 [entries]**同帧翻转**」（见 [beginLoad] 的说明）。
     * 构造时先写 `entries` 再写 `location` 会留下一个中间态；而且"能不能接管"
     * 取决于**当前生效的仓库口径**（见 `BrowserContentRetention.Key`），
     * 那要等 `BrowserState` 被构造出来之后才知道。
     *
     * 所以走一个显式的 `restore`：它**不做任何 I/O**，只是把两栏的一次历史加载
     * 结果原样搬进来。调用方（`BrowserScreen`）在 `LaunchedEffect` 里先判"要不要读"，
     * 判据不满足时才真的调 [BrowserState.load]。
     *
     * @return 是否接管成功（有可接管的内容）。
     */
    fun restore(location: FileLocation, loaded: List<FileEntry>, failure: FileOperationError?): Boolean {
        if (this.location != location) previousLocation = this.location
        encryptedArchive = false
        this.location = location
        replaceDirectory(loaded)
        this.error = failure
        this.requested = location
        this.expected = null
        this.loading = false
        // 选择集合在页面重建后是空的（它属于"这次页面实例"），与 [entries] 不矛盾。
        selectedIds = emptySet()
        swipeAnchorId = null
        return true
    }

    /**
     * 读取成功：**同一帧内**把 [location] 与 [entries] 一起换成新目录的结果。
     *
     * @return 本次结果是否被采纳；`false` 表示它已经过期（用户在此期间又跳到了
     *   别的目录），调用方不必再做任何事。
     */
    fun setResult(target: FileLocation, loaded: List<FileEntry>): Boolean {
        if (isStale(target)) return false
        listingRevision++
        encryptedArchive = ArchivePaths.parse(target)?.let { com.cufiles.data.ArchivePasswords.marked(it.archivePath) } == true
        // 换页之前先把"旧的那一页"留一份：`AnimatedContent` 在转场期间还要画它。
        // 只有**真的换了目录**才需要 —— 同目录重读（刷新 / 改排序）不换页，
        // 留快照只会让内存里多一份没人读的列表。
        val previous = location
        val previousList = entries
        location = target
        replaceDirectory(loaded)
        loading = false
        error = null
        if (previous != null && previous != target) {
            previousLocation = previous
            previousEntries = previousList
            rememberPageSnapshot(previous, previousList)
        }
        settleExpectation()
        return true
    }

    /**
     * 读取成功，但**渐进式**：先给条目，大小 / 日期稍后补。
     *
     * 1.7.0 用户第 ③ 条：「加载出文件时间就立刻显示，大小可以等加载出来后再加上」。
     *
     * 语义与 [setResult] 完全一致（原子翻转 + 过期丢弃 + 清选择），区别只在
     * 调用时机：仓库返回的第一批条目（名称 / 图标 / 类型已经齐了，大小可能还是占位）
     * 就立刻走这里，让用户**马上看到文件**；大小由界面逐行异步填。
     */
    fun setProgressiveResult(target: FileLocation, loaded: List<FileEntry>): Boolean =
        setResult(target, loaded)

    fun setError(target: FileLocation, failure: FileOperationError): Boolean {
        if (isStale(target)) return false
        encryptedArchive = failure.cause is com.cufiles.data.ArchivePasswordRequired
        val previous = location
        val previousList = entries
        location = target
        replaceDirectory(emptyList())
        loading = false
        error = failure
        selectedIds = emptySet()
        swipeAnchorId = null
        if (previous != null && previous != target) {
            previousLocation = previous
            previousEntries = previousList
            rememberPageSnapshot(previous, previousList)
        }
        settleExpectation()
        return true
    }

    /**
     * 这个回包是不是**已经过期**：请求目标与最近一次请求不一致。
     *
     * 场景：用户在列表里快速连点 A、B 两个文件夹。A 的读取若比 B 慢，A 的结果回来时
     * 界面已经在 B 了，直接采纳会把界面拽回 A。这里以「最后一次 [beginLoad]」为准，
     * 只采纳与它一致的回包。
     */
    fun isStale(target: FileLocation): Boolean {
        val latest = requested ?: return false
        if (latest != target) return true
        // 0.1.60：快速连点时 `expect()` 已经把视觉目标改成新目录，但旧的 list()
        // 可能还来不及被新的 `beginLoad` 覆盖就返回。若此时 `requested` 仍是旧值，
        // 只看 requested 会误采纳旧结果并把 `expected` 清掉 ⇒ 画面被拽回旧目录、
        // 随后新结果到达又跳一次（连续点击"怪卡的"根因之一）。
        // 视觉目标未决时，只有与它一致的回包才能落地。
        val visual = expected
        return visual != null && visual != target
    }

    fun toggleSelection(id: String) {
        // 点击属于「非右滑操作」⇒ 打断连续右滑（0.1.83 用户规则）。
        swipeAnchorId = null
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }

    fun clearSelection() {
        selectedIds = emptySet()
        swipeAnchorId = null
    }

    fun resetSwipeAnchor() {
        swipeAnchorId = null
    }

    /** 全选 ⇄ 取消全选（小悬窗既有入口保持原语义）。 */
    fun toggleSelectAll() {
        swipeAnchorId = null
        selectedIds = if (allSelected) emptySet() else entries.mapTo(HashSet()) { it.id }
    }

    /** 0.1.83 底栏「全选」：幂等地选中当前目录全部条目。 */
    fun selectAll() {
        swipeAnchorId = null
        selectedIds = entries.mapTo(HashSet()) { it.id }
    }

    /** 0.1.83 底栏「反选」：取消当前选中项，当前未选中项全部选中。 */
    fun invertSelection() {
        swipeAnchorId = null
        selectedIds = invertSelectionIds(entries, selectedIds)
    }

    /** 0.1.83 底栏「同后缀 / 文件夹」：追加同后缀文件；选中有文件夹时追加全部文件夹。 */
    fun selectSameSuffixAndFolders() {
        swipeAnchorId = null
        selectedIds = sameSuffixAndFolderSelection(entries, selectedIds)
    }

    /**
     * 0.1.83 右滑一行触发多选：
     * - 第一次右滑（或锚点失效）⇒ 只选中该项并把它设为锚点；
     * - 紧接着再次右滑另一项 ⇒ 把两者之间的条目一起选中，并把锚点移到本次项，
     *   于是继续右滑可以继续延伸选区。
     */
    fun applyRightSwipeSelection(entry: FileEntry): SwipeSelectionUndo {
        val previous = swipeAnchorId
        val before = selectedIds
        selectedIds = rangeSelectionIds(entries, previous, entry.id, before)
        swipeAnchorId = entry.id
        // 集合只会整体替换。若期间切目录、刷新或另有选择操作，旧手势不能覆盖新状态。
        val applied = selectedIds
        return SwipeSelectionUndo {
            if (selectedIds === applied && swipeAnchorId == entry.id) {
                selectedIds = before
                swipeAnchorId = previous
            }
        }
    }

    /** 0.1.83 右滑拖动预览：选中的全部条目（按当前列表顺序）。 */
    fun selectedEntries(): List<FileEntry> = selectedEntriesInOrder(entries, selectedIds)

    fun isSelected(entry: FileEntry): Boolean = entry.id in selectedIds
}

/**
 * 双栏浏览器的界面状态。
 *
 * 职责边界（严格遵守地基契约）：
 * - **导航**（当前目录、back / forward 历史、同步）：100% 委托 [DualPaneNavigator]；
 *   本类只保存它的**只读快照** [snapshot]，供 Compose 观察，绝不另存一套历史。
 * - **目录内容**：每槽一个 [PaneUiState]，由界面观察 [loadKey] 后异步读取。
 * - **列表偏好**（排序 / 过滤 / 搜索关键词）：两栏共享一份，属于界面偏好而非导航状态。
 *
 * @param navigator 导航真值源。
 * @param repository 目录读取入口；未接入的通道由占位实现兜底，因此不需要 `null` 分支。
 * @param scope 读取协程的宿主作用域（通常来自 `rememberCoroutineScope`）。
 * @param onMessage 需要以 Snackbar 呈现的提示文案。
 * @param contextProvider 权限自救跳转所需的 Context（每次调用时现取）。
 *   必须是 **Activity Context** —— 见 [requestNativePermission] 的说明；用 provider
 *   而不是直接持有 Context，避免把 Activity 钉在长生命周期的 state 里。
 * @param permissionProbe 实时原生权限探测（回到前台时用）；null 表示不探测。
 */
@Stable
class BrowserState(
    private val navigator: DualPaneNavigator,
    private val repository: FileRepository,
    private val scope: CoroutineScope,
    private val onMessage: (String) -> Unit,
    private val contextProvider: () -> Context? = { null },
    private val permissionProbe: (() -> NativePermission)? = null,
    /**
     * 已加载内容的**跨实例保留区**（1.7.1 用户第 ⑤ 条）。
     *
     * `null`（默认）= **不保留**：状态机自己从头读。所有既有单测都走这一档，
     * 因此不会因为进程级单例在用例之间串数据。
     */
    private val retention: BrowserContentRetention? = null,
    /**
     * 「进入编辑器」（0.1.24 t14 ① / ③）。
     *
     * ## 为什么是回调，而不是 `BrowserState` 自己开页面
     *
     * 编辑器是一个**路由**（`Route.Editor`），而路由真值源在 `AppNavHost`。
     * 状态机只上报"用户要编辑这个文件"，由宿主压栈 —— 与 `onOpenSettings` /
     * `onOpenAbout` 完全同构（那条分工在 1.2.0 起就定了）。
     *
     * ## ⚠️ 为什么这里可以有默认值（而 `remoteEndpointOf` 不许）
     *
     * 判据：**默认实现会不会让功能静默消失、且用户无从发现？**
     *
     * | 默认值 | 漏传的后果 | 判定 |
     * |---|---|---|
     * | `remoteEndpointOf = { null }` | 静默失去防自身判据（实测丢 4 项）| **禁止** |
     * | `phase = Idle` | 指示器永不渲染，用户以为"点了没反应" | **禁止** |
     * | **本例 `onOpenInEditor`** | **它会 `onMessage("编辑器尚未接入")` ⇒ 用户会看到** | **允许** |
     *
     * **⭐ "说出来"是判据的关键词** —— 不是"有没有默认值"，而是
     * **默认行为是否告知用户**。一个会说话的默认值不是缺陷；一个沉默的默认值才是。
     *
     * **⚠️ 而生产宿主（`BrowserScreen`）显式传了真实现**；
     * 默认值只服务 `CuFilePickerActivity`（禁改文件，且选择器没有"进编辑器"语义）。
     *
     * **⚠️ 这条判据由 `EditorOpenerDefaultTest` 守门** —— 否则下一个人把默认值
     * 改成 `{}`（静默）时，没有任何测试会红，判据就只活在注释里。
     */
    /**
     * 「进入编辑器」。
     *
     * ## ⚠️ 第二参 `knownHead`: 判定时**已读到的文件头**
     *
     * 用户原话：「远端探测以后正式读取**不能丢掉开头那几 KB**」。
     *
     * ⇒ `FileOpenRouter` 嗅探时已读过 8KB（`sniff.head`），编辑器拿它就能**不重读**：
     * - 远端：省一次网络往返
     * - 且**判定用的字节**与**显示用的字节**是同一份（否则文件在这期间被改就会错位）
     */
    private val onOpenInEditor: (FileEntry, ByteArray?) -> Unit = { entry, _ ->
        onMessage("编辑器尚未接入：「" + entry.name + "」")
    },
    /**
     * 「判不出来时给用户两个选择」（0.1.24 t14 ① 用户原话）。
     *
     * 用户：「无法确定时提供『**作为文本打开**』和『**使用其他应用打开**』，
     * **不擅自用乱码覆盖文件**」。
     *
     * ## 为什么"两个选择"是宿主的事
     *
     * | 选择 | 落到哪 |
     * |---|---|
     * | 作为文本打开 | 复用 [onOpenInEditor]（用户自担乱码风险 —— 那是他的决定）|
     * | 使用其他应用打开 | **需要 `content://` URI + 临时读权限**，是 UI 层动作 |
     *
     * 「启动别的应用」属于 UI 层，不是状态机职责 —— 与 `requestNativePermission`
     * 那条既有分工一致（那里也是状态机给入口、实际 `startActivity` 在状态机里但
     * **只用于权限自救**）。
     */
    private val onOpenUnknown: (FileEntry) -> Unit = { entry ->
        onMessage(
            "无法判断「" + entry.name + "」的类型；" +
                "未接入外部打开（宿主未传 onOpenUnknown）",
        )
    },
    /**
     * 「使用其他应用打开」（0.1.27 判据：`OpenRoute.External` 的出口）。
     *
     * ## 为什么有默认实现
     *
     * 它**不是行为型默认值**（那类会静默让功能失效）：默认实现**仍然说出来**
     *（`onMessage` 给可见提示），只是把"启动别的应用"这件 UI 层的事留给宿主。
     *
     * ⇒ 符合 `DefaultCallbackGuardTest` 的判据"默认值会不会让功能静默消失"——**这里不会**。
     *
     * **⚠️ 生产宿主（`BrowserScreen`）显式传了真实现**；默认值只服务既有单测 / `@Preview`。
     */
    private val onOpenExternal: (FileEntry) -> Unit = { entry ->
        onMessage("未接入外部打开（宿主未传 onOpenExternal）：「" + entry.name + "」")
    },
    /**
     * 单次目录读取的硬超时（毫秒）。0.1.65：
     * 访问失败或通道挂起的目录不能永远停在「正在加载…」——超时后按错误结算
     * （`loading=false`、`error=IoFailure`），骨架与刷新圆环随之收起。
     * 默认 10s：足够覆盖 Shizuku/Root 冷启动与数千项目录，又不会让失败目录无限转圈。
     */
    private val loadTimeoutMs: Long = DirectoryLoadTimeoutMillis,
    private val onPreviewAudio: ((FileEntry) -> Unit)? = null,
    private val onPreviewApk: ((FileEntry) -> Unit)? = null,
    private val onPreviewFont: ((FileEntry) -> Unit)? = null,
    private val onOpenTree: ((TreeOpen) -> Unit)? = null,
    private val onPreviewMedia: ((FileEntry, List<FileEntry>) -> Unit)? = null,
    private val search: DirectorySearch = DirectorySearch(),
) {

    /**
     * 导航器的只读快照。`DualPaneNavigator` 本身不是 Compose 可观察类型，
     * 因此每次写操作后立刻刷新它；界面只读这里，保证重组能拿到最新值。
     */
    var snapshot: DualPaneSnapshot by mutableStateOf(navigator.snapshot())
        private set

    /** 左栏列表状态。 */
    val left: PaneUiState = PaneUiState(scope)
    internal val archivePrompt = ArchivePrompt(scope)

    /** 若保留区里有一份与当前口径匹配的内容，直接搬进 [pane]。 */
    private fun adoptRetained(pane: PaneUiState, slot: Slot) {
        val target = current(slot)
        val key = retentionKey(slot, target) ?: return
        val snapshot = retention?.peek(key) ?: return
        pane.restore(target, snapshot.entries, snapshot.error)
    }

    /** 右栏列表状态。 */
    val right: PaneUiState = PaneUiState(scope)

    /**
     * 列表排序偏好（两栏共享）。
     *
     * 1.7.1 第 ⑤ 条：初值取自保留区（若有）—— 否则"进设置再返回"会把用户刚选的
     * 排序**打回默认**，而列表却是按旧偏好读出来的，两者自相矛盾。
     */
    var sortOrder: SortOrder by mutableStateOf(retention?.sortOrderOrDefault() ?: SortOrder.DEFAULT)
        private set

    /** 列表过滤偏好（两栏共享）。初值同 [sortOrder]。 */
    var listFilter: ListFilter by mutableStateOf(retention?.filterOrDefault()?.copy(keyword = "") ?: ListFilter.DEFAULT)
        private set

    /** 顶栏搜索框是否展开。 */
    val searchVisible: Boolean get() = search.slot != null

    /** 正在显示刷新指示器的槽位集合（每栏独立，互不干扰）。 */
    private var refreshingSlots: Set<Slot> by mutableStateOf(emptySet())

    /** 手动刷新计数：递增即让 [loadKey] 失效，从而触发一次重读。 */
    private var refreshTick: Int by mutableStateOf(0)

    /** 0.1.71：各栏当前目录里被改过名的条目（品牌色高亮，目录刷新时清空）。 */
    private var changedEntries: Map<Slot, ChangedEntryMark> by mutableStateOf(emptyMap())

    /**
     * 登记某栏某目录里刚被改动的条目名字（改名 / 新建 / 复制 / 移动成功后）。
     *
     * 只在「那一栏此刻真的还在那个目录」时登记：用户在长操作期间切走目录时不把
     * 旧目录的高亮偷偷留到下次返回；同一目录连续操作则累加。
     */
    fun markChanged(slot: Slot, directory: FileLocation, names: Set<String>) {
        val clean = names.filter { it.isNotEmpty() }.toSet()
        if (clean.isEmpty()) return
        if (current(slot) != directory) return
        val previous = changedEntries[slot]?.takeIf { it.directory == directory }?.names ?: emptySet()
        changedEntries = changedEntries + (slot to ChangedEntryMark(directory, previous + clean))
    }

    /** 某栏正在显示的 [directory] 里应标品牌色的条目名集合（只读）。 */
    fun changedNames(slot: Slot, directory: FileLocation): Set<String> =
        changedEntries[slot]?.takeIf { it.directory == directory }?.names ?: emptySet()

    private fun clearChanged(slot: Slot) {
        newlyCreated.remove(slot)
        if (changedEntries.containsKey(slot)) changedEntries = changedEntries - slot
    }

    private fun clearAllChanged() {
        newlyCreated.clear()
        if (changedEntries.isNotEmpty()) changedEntries = emptyMap()
    }

    /**
     * 每栏最近一次目录读取任务（0.1.60）。
     *
     * 快速连点时旧目录的读取若还在跑，会和新的读取争用 I/O / 主线程回包；
     * 新读取发起前先取消旧任务，把"连续点击"的并发请求收敛到每栏一个。
     */
    private val loadJobs = mutableMapOf<Slot, Job>()
    private val reads = mutableMapOf<Slot, Long>()
    private fun nextRead(slot: Slot): Long = ((reads[slot] ?: 0L) + 1L).also { reads[slot] = it }
    private val newlyCreated = androidx.compose.runtime.mutableStateMapOf<Slot, Pair<FileLocation, String>>()
    internal fun pendingCreated(slot: Slot, directory: FileLocation): String? =
        newlyCreated[slot]?.takeIf { it.first == directory }?.second
    internal fun creationShown(slot: Slot) { newlyCreated.remove(slot) }

    internal fun revealIncoming(directory: FileLocation, name: String, slot: Slot = Slot.LEFT) {
        if (current(slot) != directory) return
        if (name.startsWith('.')) listFilter = listFilter.copy(showHidden = true)
        markChanged(slot, directory, setOf(name))
        newlyCreated[slot] = directory to name
    }

    /** 当前激活槽位。 */
    val activeSlot: Slot get() = snapshot.activePane

    /**
     * 每个槽位各钉一条面包屑路径（**只由点面包屑写入**，用户第 ⑤ 条需求）。
     *
     * 例：在 `/storage/emulated/0/1/2/3/` 点面包屑的「1」后，实际位置变成 `/1/`，
     * 但这里仍留着 `/storage/emulated/0/1/2/3/` —— 面包屑因此**不截断**，只是把高亮
     * 挪到「1」。任何返回类操作（back / `..` / 底栏上级）都会让实际位置离开这棵子树，
     * [BreadcrumbTrail.build] 便自动不再采用它，显示立即截断成新位置。
     *
     * **正确性不依赖这里被清空**（见 [BreadcrumbTrail] 的说明）：清空只是提前回收，
     * 即使漏清，显示也会因为"实际位置已不在该子树内"而自动退回截断形态。
     *
     * 必须**按槽位分开**：两栏可能停在不同目录，用一条全局 pin 会让右栏的面包屑
     * 显示左栏的路径。
     */
    private var pins: Map<Slot, FileLocation> by mutableStateOf(emptyMap())

    /** 激活槽当前钉住的面包屑路径；`null` 表示没有钉住（面包屑就是实际位置）。 */
    val breadcrumbPin: FileLocation? get() = pinnedFor(activeSlot)

    /** 指定槽位当前钉住的面包屑路径。 */
    fun pinnedFor(slot: Slot): FileLocation? = pins[slot]

    /** 当前激活槽位的面包屑显示状态（显示层级 + 高亮下标）。 */
    fun breadcrumb(): BreadcrumbView = breadcrumb(activeSlot)

    /**
     * 指定槽位的面包屑显示状态。
     *
     * 0.1.81：在压缩包内时顶栏显示「压缩包名（含后缀）› 包内目录…」，
     * 不再显示真实存储路径；点某段回到包内该目录（压缩包段回包内根）。
     */
    fun breadcrumb(slot: Slot): BreadcrumbView {
        val cur = current(slot)
        ArchivePaths.parse(cur)?.let { ref ->
            val segments = ArrayList<PathSegment>(1 + ref.innerSegments.size)
            segments.add(
                PathSegment(
                    name = com.cufiles.core.Paths.name(ref.archivePath),
                    location = ArchivePaths.rootLocation(ref.archivePath),
                ),
            )
            var inner = ""
            for (part in ref.innerSegments) {
                inner = if (inner.isEmpty()) part else "$inner/$part"
                segments.add(PathSegment(name = part, location = ArchivePaths.location(ref.archivePath, inner)))
            }
            return BreadcrumbView(segments, segments.lastIndex.coerceAtLeast(0))
        }
        return BreadcrumbTrail.build(cur, pins[slot], logicalOf(slot))
    }

    /** 指定槽位当前是否在某个压缩包内（只读浏览）。 */
    fun isInsideArchive(slot: Slot): Boolean = ArchivePaths.isArchiveLocation(current(slot))

    /**
     * 指定槽位的**展示路径**（0.1.24 t3 用户第 ③ 条）；`null` = 按规范路径展示。
     *
     * 只有"用户从别名进来的、且仍在别名子树里"时才非 `null`。它只服务展示 / 面包屑 /
     * 「上一级」，**不参与任何身份判断**（权限、防循环、同一文件、I/O 仍走
     * [current] 的规范路径）—— 见 `core/LogicalPath` 的两条口径说明。
     */
    fun logicalOf(slot: Slot): String? = snapshot.of(slot).logical

    /** 激活槽的展示路径。 */
    val activeLogical: String? get() = logicalOf(activeSlot)

    /** 钉住 / 取消钉住某槽位的面包屑路径（`null` = 取消）。 */
    private fun pin(slot: Slot, trail: FileLocation?) {
        pins = if (trail == null) pins - slot else pins + (slot to trail)
    }

    /** 指定槽位是否是激活槽。 */
    fun isActive(slot: Slot): Boolean = snapshot.activePane == slot

    /** 取指定槽位的列表状态。 */
    fun pane(slot: Slot): PaneUiState = when (slot) {
        Slot.LEFT -> left
        Slot.RIGHT -> right
    }

    /** 取指定槽位的当前位置。 */
    fun current(slot: Slot): FileLocation = snapshot.of(slot).current

    fun canBack(slot: Slot): Boolean = snapshot.of(slot).canBack

    fun canForward(slot: Slot): Boolean = snapshot.of(slot).canForward

    /** 该槽位能否「返回上一级」（卷根与 `/` 不能）。 */
    fun canGoUp(slot: Slot): Boolean = navigator.canGoUp(slot)

    /** 把导航器的真实状态同步进可观察快照。所有写操作之后都必须调用。 */
    private fun pushSnapshot() {
        val owner = search.slot
        if (owner != null && (navigator.activePane != owner || navigator.current(owner) != search.directory)) {
            closeSearch()
        }
        snapshot = navigator.snapshot()
    }

    /**
     * 构造时**同步接管**保留区里的内容（1.7.1 用户第 ⑤ 条，见 [load] 的说明）。
     *
     * ## 为什么必须发生在构造期，而不是等 `LaunchedEffect`
     *
     * `BrowserScreen` 的读取入口是 `LaunchedEffect(loadKey, activeRepository)` ——
     * 它在**首次组合之后**才启动。若接管放在那里，返回主界面的**第一帧**会是
     * `pane.location == null`（⇒ `contentReady = false`）⇒ 界面上只有「..」行，
     * 下一帧才填上内容。那就是用户说的「先画一下再填」的闪。
     *
     * 构造期接管之后，**第一帧就已经是完整列表**（`location` 与 `entries` 同帧到位），
     * 而随后的 `LaunchedEffect` 里 `load()` 会再检查一次保留区 —— 命中就直接返回，
     * **不发任何 `list()`**（= 用户要的「不要重新刷新主界面文件」）。
     *
     * ⚠️ 这里**没有任何 I/O**：只是从内存里拷两个引用。
     */
    init {
        if (search.slot == activeSlot && search.directory == current(activeSlot)) {
            pane(activeSlot).filterNames(search.query)
        } else search.reset()
        if (retention != null) {
            adoptRetained(left, Slot.LEFT)
            adoptRetained(right, Slot.RIGHT)
        }
    }

    // ---------------------------------------------------------------- 读取

    /**
     * 界面用来判断「该不该重读」的键：位置 + 排序 + 过滤 + 刷新计数。
     *
     * 交给 `LaunchedEffect` 后，导航、改排序、改过滤、手动刷新这四条路径都被同一条
     * 读取链路覆盖，不会出现「点了但没刷新」的遗漏。
     */
    fun loadKey(slot: Slot): PaneLoadKey = PaneLoadKey(
        location = current(slot),
        sortOrder = sortOrder,
        listFilter = listFilter,
        refreshTick = refreshTick,
    )

    fun keywordFor(slot: Slot): String = pane(slot).keyword

    /** 读取单个槽位的当前目录（由界面在 [loadKey] 变化时调用）。 */
    fun load(slot: Slot) {
        val readId = nextRead(slot)
        // 0.1.60：同一栏只保留最新一次读取（连点时旧任务立刻取消，不排队不叠加）。
        loadJobs.remove(slot)?.cancel()
        val pane = pane(slot)
        val target = current(slot)
        // 0.1.71：换目录（进入/返回/同步/断开回落）就是一次目录刷新 ⇒ 清掉旧目录高亮。
        // 同目录重读（操作后的 refreshTick++、排序/过滤）不清，操作高亮才能留到刷新前。
        if (pane.location != null && pane.location != target) clearChanged(slot)
        val key = retentionKey(slot, target)
        // ── 1.7.1 用户第 ⑤ 条：**能从保留区接管就不发 list()** ────────────────
        //
        // 用户原话：「进入设置然后退出后**不要重新刷新主界面文件**」。
        //
        // 场景：侧栏齿轮 → 设置 → 返回。本页的组合树在 `AnimatedContent` 里被整块
        // 回收，`BrowserState` 与两栏 `PaneUiState` 都是**新建的**（见
        // `BrowserContentRetention` 的类文档：第 1~3 步行）。若这里直接读，
        // 用户会看到"返回 → 列表空一下 → 重新填上"。
        //
        // 判据是 [retentionKey]：槽位 + **通道口径签名** + 目录 + 排序 + 过滤全部一致
        // 才算"同一个问题的答案"。任何一项变了（用户在设置里换了通道 / 拨了仅 Root /
        // 改了排序）都**不接管**，照常去读。
        if (key != null) {
            retention?.peek(key)?.let { snapshot ->
                pane.restore(target, snapshot.entries, snapshot.error)
                // 接管的是**已加载**的内容，不是一次新的读取：不发 `list()`。
                //
                // 这条日志是**验收证据**：实机 `adb logcat -s CUFilesPrivilege:D` 里
                // 「接管」与「发起 list」两类行可以直接数出来 —— 进设置再返回必须
                // 只有前者（用户第 ⑤ 条「不要重新刷新主界面文件」）。
                PrivilegeLog.debug(
                    TAG_LOAD,
                    "load($slot) 接管保留内容，未发 list：${snapshot.entries.size} 项 @ ${target}",
                )
                return
            }
        }
        pane.beginLoad(target)
        val startedAt = System.nanoTime()
        PrivilegeLog.debug(TAG_LOAD, "load($slot) 发起 list：$target")
        loadJobs[slot] = scope.launch {
            // 0.1.65：仓库异常 / 挂起都不能让 `pane.loading` 永远停在 true
            // （之前没有 try/catch + 超时：一次抛异常就会让该栏永久「正在加载…」转圈）。
            when (val result = safeList(target, "load($slot)")) {
                is FileResult.Ok -> {
                    if (reads[slot] != readId || !pane.setResult(target, result.value)) return@launch
                    key?.let { retention?.store(it, result.value, null) }
                    // ⏱ 耗时是 0.5s 闸门的**输入**：这条日志让"这次加载到底算快还是慢"
                    // 变成一个可断言的数字（验收脚本据此分类 —— **不靠肉眼**）。
                    PrivilegeLog.debug(
                        TAG_LOAD,
                        "load($slot) 完成：${result.value.size} 项，耗时 " +
                            (System.nanoTime() - startedAt) / 1_000_000L + "ms（" +
                            if ((System.nanoTime() - startedAt) / 1_000_000L < 500L) "低于" else "超过" +
                            " 0.5s）",
                    )
                }
                is FileResult.Failed -> {
                    if (reads[slot] != readId || !pane.setError(target, result.error)) return@launch
                    val locked = result.error.cause as? com.cufiles.data.ArchivePasswordRequired
                    if (locked != null) {
                        archivePrompt.ask(locked.path, onCancel = {
                            if (current(slot) == target && navigator.goUp(slot)) {
                                pane.expect(navigator.current(slot))
                                pushSnapshot()
                            }
                        }) { if (current(slot) == target) load(slot) }
                        return@launch
                    }
                    // 失败也保留：返回时不该因为"上一次就是权限错误"就重试一遍 &
                    // 再闪一次错误态。真正想重试的入口是下拉刷新（它会 invalidate）。
                    key?.let { retention?.store(it, emptyList(), result.error) }
                }
            }
        }
    }

    /**
     * 构造保留区的 key；`null` 表示**不保留**（没有保留区）。
     *
     * `channel` 取 [FileRepository.contentSignature]：同配置重建 ⇒ 同签名（见该方法的
     * 说明 —— 路由切换后仓库对象一定是新的，用身份判据会让保留永远 miss）。
     */
    private fun retentionKey(slot: Slot, target: FileLocation): BrowserContentRetention.Key? {
        if (retention == null || ArchivePaths.isArchiveLocation(target) || target is FileLocation.SafUri ||
            (target as? FileLocation.LocalPath)?.path == "/storage") return null
        return BrowserContentRetention.Key(
            slot = slot,
            channel = repository.contentSignature(),
            location = target,
            sortOrder = sortOrder,
            filter = listFilter,
        )
    }

    /**
     * 该槽位**已经列出来的**那个目录；还没读到过任何内容时退回导航器的当前位置。
     *
     * 列表的转场动画、滚动状态、「读取中」的视觉身份都必须挂在它上面 —— 挂
     * `current(slot)` 就会在点下文件夹的瞬间先"换目录"一次（旧内容 + 新目录），
     * 等数据回来再换一次，正是用户反馈的「闪两次」。见 [PaneUiState.beginLoad]。
     */
    fun loadedLocation(slot: Slot): FileLocation = pane(slot).location ?: current(slot)

    /** 直接复用列目录时解析的归档树，避开按路径缓存的本地磁盘占用。 */
    internal suspend fun archiveSizeText(location: FileLocation): String? {
        if (!ArchivePaths.isArchiveLocation(location)) return null
        return repository.statTree(location).valueOrNull?.sizeText()
    }

    /**
     * 重读两栏（小悬窗「刷新」/ 授权状态变化）：不改导航，只让两栏的读取键失效。
     *
     * 1.7.1 第 ⑤ 条：**同时丢掉保留区里两栏的内容** —— 这是"用户/系统明确要求重读"，
     * 若仍留着旧快照，页面重建后会把它当答案接管（那就是"刷新了但看起来没刷"）。
     */
    fun reloadBoth() {
        retention?.clear()
        clearAllChanged()
        refreshTick++
    }

    /** 从后台回来时重新读磁盘，保留浏览位置、选择和刚创建的高亮。 */
    fun onForeground() {
        retention?.clear()
        for (slot in Slot.entries) {
            val target = current(slot)
            val pending = archivePrompt.question
            if (pending != null && ArchivePaths.parse(target)?.archivePath == pending.path) continue
            load(slot)
        }
    }

    /**
     * 单栏刷新（下拉刷新）。
     *
     * 一栏的下拉只应该重读**这一栏**：否则用户在左栏下拉时右栏会闪一下「正在刷新」
     * 甚至被拽回自己的目录，是很明显的干扰（实机自测发现）。
     *
     * @param slot 触发刷新的那一栏。
     * @param preserveHighlights 0.1.71：操作成功后的自动重读传 `true`（保留品牌色高亮）；
     *   用户下拉刷新走默认 `false`（目录刷新 ⇒ 颜色恢复）。
     */
    fun refreshPane(slot: Slot, preserveHighlights: Boolean = false) {
        if (slot in refreshingSlots && !preserveHighlights) return
        val readId = nextRead(slot)
        refreshingSlots = refreshingSlots + slot
        if (!preserveHighlights) clearChanged(slot)
        // 1.7.1 第 ⑤ 条：下拉刷新是"用户明确要求重读" ⇒ 保留区里的旧内容必须失效。
        retention?.invalidate(slot)
        val pane = pane(slot)
        val target = current(slot)
        scope.launch {
            try {
                val result = safeList(target, "refreshPane($slot)")
                if (reads[slot] != readId) return@launch
                when (result) {
                    is FileResult.Ok -> pane.setResult(target, result.value)
                    is FileResult.Failed -> pane.setError(target, result.error)
                }
            } finally {
                refreshingSlots = refreshingSlots - slot
            }
        }
    }

    /** 该槽位是否正在刷新（该栏下拉指示器只认自己的状态）。 */
    fun isRefreshing(slot: Slot): Boolean = slot in refreshingSlots

    /**
     * 两栏一起刷新的完整流程（小悬窗「刷新」）。
     *
     * 这是**显式要求重读两栏**的入口，因此两栏同时进入 [refreshingSlots]，
     * 让两个下拉指示器一起出现；普通下拉不走这里。
     *
     * @param showHint 是否在完成后给一条 Snackbar 提示。
     */
    fun refreshBoth(showHint: Boolean = false) {
        if (refreshingSlots.isNotEmpty()) return
        refreshingSlots = setOf(Slot.LEFT, Slot.RIGHT)
        retention?.clear()
        clearAllChanged()
        scope.launch {
            try {
                for (slot in listOf(Slot.LEFT, Slot.RIGHT)) {
                    val pane = pane(slot)
                    val target = current(slot)
                    val readId = nextRead(slot)
                    val result = safeList(target, "refreshBoth($slot)")
                    if (reads[slot] != readId) continue
                    when (result) {
                        is FileResult.Ok -> pane.setResult(target, result.value)
                        is FileResult.Failed -> pane.setError(target, result.error)
                    }
                }
            } finally {
                refreshingSlots = emptySet()
            }
            if (showHint) onMessage("已刷新两栏")
        }
    }

    /**
     * 带**超时 + 异常兜底**的目录读取（0.1.65）。
     *
     * 仓库契约是「不抛异常」，但现实中实现漏 catch 一次异常就会让
     * `pane.loading` 永久停在 true，界面永远转圈（0.1.64 `/storage/emulated`
     * 仍转圈的根因之一）。超时兜底还保证「一直访问失败的目录」最终落到错误态，
     * 而不是无限骨架 + 刷新圆环。
     */
    private suspend fun safeList(
        target: FileLocation,
        label: String,
    ): FileResult<List<FileEntry>> = try {
        withTimeout(loadTimeoutMs) {
            repository.list(target, sortOrder, listFilter)
        }
    } catch (e: TimeoutCancellationException) {
        val failure = FileOperationError.IoFailure(
            DirectoryLoadTimeoutFailure(loadTimeoutMs),
        )
        PrivilegeLog.warn(TAG_LOAD, "$label 读取超时（${loadTimeoutMs}ms）：$target", e)
        FileResult.fail(failure)
    } catch (e: CancellationException) {
        // 0.1.66：调用方主动取消（例如快速连点时旧任务被取消）要继续向上传播；
        // 但「调用方仍活着、是仓库/通道内部超时抛出的 CancellationException」必须
        // 当成一次失败结算，否则 load 协程静默结束而 `pane.loading` 永久停在 true
        // ⇒ 界面一直转圈（Shizuku 通道在 Android/data 上就这么卡死的）。
        if (!currentCoroutineContext().isActive) throw e
        PrivilegeLog.warn(TAG_LOAD, "$label 读取被内部取消（调用方仍存活），按失败结算：$target", e)
        FileResult.fail(FileOperationError.IoFailure(e))
    } catch (t: Throwable) {
        PrivilegeLog.warn(TAG_LOAD, "$label 仓库抛异常：$target", t)
        FileResult.fail(FileOperationError.IoFailure(t))
    }

    // ---------------------------------------------------------------- 权限自救

    /**
     * 权限失败时的自救入口：跳系统「所有文件访问权限」页。
     *
     * 为什么浏览器必须自己有这么个入口（F-01 的第 3 层）：进程被回收后若权限缓存陈旧，
     * 用户会看到两栏 0 项 + 锁图标，而浏览器内早先**没有任何补救路径** ——
     * 只能退回欢迎页、重读 100% 协议、再进授权页。这条路径完全不可接受。
     *
     * 授权完回到前台时，浏览器会通过 [recheckNativePermission] 重新探测并刷新两栏。
     *
     * **必须带 `FLAG_ACTIVITY_NEW_TASK`**（N-01，终审抓到的真 bug）：
     * 这里拿到的 Context 可能是 `applicationContext`（非 Activity）。用非 Activity
     * Context 调 `startActivity` 必须带这个 flag，否则系统抛
     * `AndroidRuntimeException: Calling startActivity() from outside of an Activity context
     * requires the FLAG_ACTIVITY_NEW_TASK flag`，被 `runCatching` 吞掉后表现为
     * **「按钮点了完全没反应」**——既不跳转、也没有任何提示。
     */
    fun requestNativePermission() {
        val context = contextProvider()
        val packageUri = Uri.fromParts("package", context?.packageName ?: "com.cufiles", null)
        // 依次尝试两个 Action：应用专属页 → 总列表页（个别 ROM 缺前者）。
        val intents = listOf(
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, packageUri),
            Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
        )
        val launched = context != null && intents.any { intent ->
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }.isSuccess
        }
        // 两个都失败才提示；成功时不要打扰用户。
        if (!launched) {
            onMessage("无法打开系统授权页，请到「设置 → 应用 → 特殊权限」手动授予")
        }
    }

    /**
     * 回到前台时重新探测原生权限，**变了就重读两栏**。
     *
     * 只在事实发生变化时才 `refreshTick++`，避免每次切前台都白刷一遍列表。
     */
    fun recheckNativePermission() {
        val probe = permissionProbe ?: return
        val latest = probe()
        if (latest != AccessModes.nativePermission) {
            AccessModes.nativePermission = latest
            clearAllChanged()
            refreshTick++
        }
    }

    // ---------------------------------------------------------------- 导航

    /** 切换激活槽位；点已激活的槽位不重复写状态，避免无谓重组。 */
    fun activate(slot: Slot) {
        if (navigator.activePane == slot) return
        navigator.setActivePane(slot)
        pushSnapshot()
    }

    // ═══════════════════════════ 0.1.24 t14 ①：点击分派（三岔）

    /**
     * 一个条目"能不能当文本打开"的三态（用户要求的三岔）。
     *
     * ## 为什么需要第三态 [UNKNOWN]，而不是二值
     *
     * 用户原话：「**无法确定时**提供『作为文本打开』和『使用其他应用打开』，
     * **不擅自用乱码覆盖文件**」。
     *
     * 二值化（能/不能）会把"读不到内容"（远端端点未接、权限不足、IO 失败）
     * 强行归进"不能"⇒ 用户看到一个**假的确定性结论**。
     * 而三态把"不知道"单独拿出来 ⇒ 界面可以给出**两个选项**让用户决定，
     * 这正是用户要的。
     */
    /**
     * **点击时**探测该条目能否按文本打开（用户要求「只在需要打开时探测」）。
     *
     * ## 判据顺序（便宜的先做，贵的后做）
     *
     * | # | 判据 | 代价 | 不确定时 |
     * |---|---|---|---|
     * | 1 | 目录 / 大小为 0 | O(1) | — |
     * | 2 | **MIME 前缀** `text/` 或已知文本扩展名 | O(1) | 落到 3 |
     * | 3 | 读**开头一段**字节嗅探（NUL 字节 / UTF-8 解码） | 一次 `openRead` | **`UNKNOWN`** |
     *
     * ## ⚠️ 远端当前恒为 `UNKNOWN`（如实降级，不是缺陷）
     *
     * `FileOperationsLauncher.endpointFor` 对 `RemotePath` 走 `remoteEndpointOf`，
     * 而它现在是显式 `{ null }`（传输端点尚未接入）⇒ **远端读不到任何内容** ⇒
     * 第 3 步拿不到字节 ⇒ 只能返回 `UNKNOWN`。
     *
     * **端点接上后，本函数一行都不用改就会自动可探测** —— 这是刻意的降级设计：
     * 宁可如实说"不知道"，也不编一个"这是文本 / 不是文本"的假结论。
     *
     * @return 三态之一；**绝不抛异常**（任何失败都折成 `UNKNOWN`）。
     */
    suspend fun probeOpenKind(entry: FileEntry): OpenKind {
        // ① 廉价判据：空文件没有"是不是文本"的问题，但**空文件当文本打开是安全的**
        //    （不会显示乱码），所以归 TEXT 而不是 BINARY。
        if (entry.size == 0L && !entry.isDirectory) return OpenKind.TEXT
        // ② MIME / 扩展名（O(1)，不读内容）
        //
        // ⚠️ 只用**已有的** `MimeTypes.of(name)`（`NativeFileRepository.kt:892` 的 object），
        // **不新增** `textDecision` 之类的方法 —— 那个 object 在 `data/` 包里，
        // 属于 `fileops-engineer` 的文件，我不越界。判据放在本层的
        // [TextOpenPolicy]（纯函数、可单测）。
        val byMime = TextOpenPolicy.decideByName(entry.name, entry.mimeType)
        if (byMime != null) return byMime
        // ③ 嗅探：只读开头一段。**读不到 ⇒ UNKNOWN**（不猜）。
        return sniffText(entry)
    }

    /** 读开头一小段判断是不是文本；任何失败/读不到 ⇒ [OpenKind.UNKNOWN]。 */
    private suspend fun sniffText(entry: FileEntry): OpenKind {
        val location = entry.toLocation()
        return try {
            val bytes = TextOpenPolicy.readHead(location) ?: return OpenKind.UNKNOWN
            TextOpenPolicy.classifySniffed(bytes)
        } catch (_: Throwable) {
            // 读失败（端点缺失 / 权限 / IO）⇒ **不知道**，而不是"不是文本"。
            OpenKind.UNKNOWN
        }
    }

    /**
     * **读出编辑器要显示的文本内容**（0.1.24 t14 ①，P0 的最终落点）。
     *
     * ## 为什么必须有这个方法
     *
     * 改前链路的最后一步是断的：`openEntry` 判定为文本 ⇒ `onOpenInEditor(entry)` ⇒
     * **编辑器打开了，但它没有内容** —— 因为 `FileRepository` 接口里
     * **根本没有"读文件内容"的方法**（它只有 list / stat / create / delete / rename）。
     *
     * ⇒ 于是"点开远端文本文件"只能到"接口就绪"，用户看不到一个字。
     *
     * ## 读法（两条，按位置类型分派）
     *
     * | 位置 | 走哪 | 为什么 |
     * |---|---|---|
     * | `LocalPath` | `java.io.File` 直读 | `FileRepository` 没有内容读法，而本地不需要端点 |
     * | `RemotePath` | `RemoteFileRepository.openRead`（`RemoteTransferEndpoint` 也有）| 它已带**超时**（`RemoteStageRunner`）与**串行化**（`gate`）—— 不绕开重写 |
     * | `SafUri` | `null` | 需要 `ContentResolver`，本层没有 Context |
     *
     * ## ⚠️ 三条必须有的性质
     *
     * 1. **有界**：最多读 [EDITOR_MAX_BYTES]。超预算**明确返回 `null` 并说明**，
     *    **不返回截断后的内容** —— 那会让用户以为文件就这么长（本轮反复修的"空 vs 读不到"）。
     * 2. **不返回空串当失败**：读失败一律 `null`（调用方据此提示原因）。
     *    空文件**是**合法内容（返回 `""`），两者必须分开。
     * 3. **复用探测到的头**：用户要求「远端探测只读有界数据，正式打开时**不能丢掉已探测的文件头**」。
     *    ⇒ 由调用方把它作为 [knownHead] 传进来（`OpenRoute.Editor.sniff.head`），
     *    `load()` 内部复用它 —— **不为同一个文件头读两遍**。
     *
     *    **⚠️ 这里曾写「缓存到 `probeHeads`」—— 而那个字段**从未存在**
     *（幻影引用，与 `DragPointerInputOrderTest` 那次同族）。改成实情：**通过参数传入**。
     *
     * @return 文件文本；读不到 / 超预算 / 编码不支持时 `null`（调用方给明确提示）。
     */
    suspend fun readTextForEditor(entry: FileEntry, knownHead: ByteArray? = null): String? {
        val location = entry.toLocation()
        // ── 0.1.27：**走 `editor-core` 的 `load()`**，不在本层自己解码 ────────────
        //
        // ## 为什么改（`fileops` 给的三条判据，逐条对照）
        //
        // | # | 判据 | 改前（本层自己解码）| 改后 |
        // |---|---|---|---|
        // | 1 | 读文件头必须走 `TextSniffer` | ❌ 只调了 `detectByBom` | ✅ `load()` 内部走 `TextSniffer` |
        // | 2 | 解码必须 `decodeStrict`（失败返回 null）| ❌ `String(bytes, charset)` **静默替换非法字节** | ✅ `load()` 用严格解码 |
        // | 3 | 返回值必须带"编码是否确定" | ❌ 只返回 `String`，**丢掉了确定性** | ✅ `LoadedDocument.encodingCertain` |
        //
        // **⚠️ 判据 2 是最严重的**：`String(bytes, Charsets.UTF_8)` 对非法字节**不抛异常**，
        // 而是替换成 `\uFFFD`（�）—— 那正是用户明确反对的「**不擅自用乱码覆盖**」。
        // 改前那个 `try/catch` 根本抓不到它（因为不抛）。
        //
        // ## 为什么不是"修本层解码"而是"调 editor-core"
        //
        // `editor-core` 的 `LocalEditorDocumentIO.load()` 已实现完整链路：
        // 有界读 + `TextSniffer` 判编码 + **严格解码** + `encodingCertain` / `needsCharsetChoice`
        // + 行尾检测（`lineEndings`）。**再写一份就是两份判据会漂**（本轮反复踩的形态）。
        //
        // ## `knownHead` 参数 = 用户要求的"不丢掉已探测的文件头"
        //
        // 用户原话：「远端探测只读有界数据，正式打开时**不能丢掉已探测的文件头**」。
        // ⇒ `load(ref, knownHead)` 的第二参正是这个用途：把探测阶段读过的头传进去，
        //   **同一个头不读两遍**。
        //
        // @return 文本；读不到 / 编码不确定 / 超预算 ⇒ `null`（调用方给明确提示）。
        val result = editorIo.load(
            ref = com.cufiles.core.editor.EditorDocumentRef(
                location = location,
                displayName = entry.name,
            ),
            // ⭐ 判定阶段已读过的头（`FileOpenRouter` 嗅探读了 8KB）——
            // 用户要求「远端探测以后正式读取**不能丢掉开头那几 KB**」。
            // ⇒ 传进去 ⇒ `load()` 复用它、**不重读**（省一次远端往返，且两处字节同源）。
            knownHead = knownHead,
        )
        val loaded = result.getOrNull() ?: return null
        // 编码**不确定** ⇒ 不给文本（用户要求「不擅自用乱码覆盖文件」）。
        // 让调用方提示"需要选择编码"，而不是先塞一段可能是乱码的文本。
        if (loaded.needsCharsetChoice) return null
        return loaded.text
    }

    /**
     * `editor-core` 的文档 IO（**唯一解码入口**）。
     *
     * ⚠️ 每 `BrowserState` 一份：它内部只持有 dispatcher / limits / saveTarget，
     * 都是无状态的 ⇒ 多实例安全（且避免了把 `BrowserState` 变成单例依赖）。
     */
    private val editorIo: com.cufiles.core.editor.LocalEditorDocumentIO by lazy {
        com.cufiles.core.editor.LocalEditorDocumentIO()
    }

    /**
     * **打开分派**（`fileops` 的 `FileOpenRouter`，0.1.27）。
     *
     * ## 为什么它和 `editorIo` 是两个东西
     *
     * | 类 | 职责 |
     * |---|---|
     * | `FileOpenRouter` | **判**：该进编辑器 / 外部 / 问用户 / 拒绝 |
     * | `LocalEditorDocumentIO` | **读**：真解码（严格）+ 版本 + 预算 |
     *
     * ⇒ router **只判定**（读 8KB 嗅探），editorIo **只解码**（真打开时）。
     * 这个分工让 router 能在"不读整个文件"的前提下判断该走哪条路。
     */
    private val openRouter: com.cufiles.core.FileOpenRouter by lazy {
        com.cufiles.core.DefaultFileOpenRouter(
            readHead = { ref, limit ->
                // ── 0.1.27 t32：**远端也要真的读得到**（验收阻断 N2）──────────────
                //
                // ## 改前为什么远端点不开
                //
                // 只调了 `TextOpenPolicy.readHead`，而它里面是：
                // ```kotlin
                // is FileLocation.RemotePath -> null        // ← 硬编码
                // ```
                // ⇒ `FileOpenRouter` 拿到 null ⇒ 走 `Refused("…（没有权限或文件已不存在）")`
                // ⇒ **提示原因是假的**（服务端文件明明存在可读）——
                //   违反用户「不能执行的动作**说明原因**」。
                //
                // **⚠️ 这是"新链路覆盖旧链路时丢了能力"**：0.1.26 的 `readRemoteHead`
                // 在我清死代码时被删，而新链路没把远端分支补回来。
                //
                // ## 现在怎么读
                //
                // 走 **`RemoteFileRepository.openRead`**（带 `gate` 串行化 + `RemoteStageRunner`
                // 超时，**六协议通用**）—— 而**不直接碰 `client`**（那是 t17 审计查出的同类缺陷）。
                //
                // **⚠️ 按 `configId` 现造一条仓库**：`repository` 的静态类型是 `FileRepository`，
                // 而 `openRead` 不在该接口上；生产路径的仓库是 `RemoteRouterRepository`（也没有它）
                // ⇒ **不能靠 `as?` 强转**，只能由 `RemoteStoreStore` 查配置再构造。
                // （`RemoteFileRepository` 的 `clientProvider` 默认从 `RemoteConnectionManager` 取，
                //   `resolvedRootProvider` 默认从会话取 ⇒ 默认参数够用。）
                val loc = ref.location
                if (loc is FileLocation.SafUri) {
                    val trees = (repository as? com.cufiles.data.TreeRepository)?.trees ?: return@DefaultFileOpenRouter null
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        trees.input(loc).use { it.prefix(limit) }
                    }
                } else if (loc is com.cufiles.core.FileLocation.RemotePath) {
                    val config = loc.configId?.let { id ->
                        com.cufiles.data.RemoteStoreStore.stores.value.firstOrNull { it.id == id }
                    } ?: return@DefaultFileOpenRouter null
                    val repo = com.cufiles.data.remote.RemoteFileRepository(config)
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        repo.openRead(loc).valueOrNull?.use { it.prefix(limit) }
                    }
                } else {
                    // 本地 / SAF：复用既有读法（`TextOpenPolicy.readHead` 已覆盖本地）
                    com.cufiles.core.TextOpenPolicy.readHead(loc)
                        ?.let { if (it.size > limit) it.copyOfRange(0, limit) else it }
                }
            },
        )
    }

    /** 交给外部应用打开（用户判据：「使用其他应用打开」）。 */
    private fun requestOpenExternal(entry: FileEntry) {
        onOpenExternal(entry)
    }

    /** 编辑器内容上限（字节）。超出 ⇒ 明确拒绝，不截断（见 [readTextForEditor] 的性质 1）。 */
    private companion object {
        const val EDITOR_MAX_BYTES: Int = 2 * 1024 * 1024
    }

    /**
     * 进编辑器（route 由宿主接；`BrowserState` 只上报）。
     *
     * @param knownHead 判定时**已读到的文件头**（`OpenRoute.Editor.sniff.head`）——
     *   用户要求「不能丢掉开头那几 KB」。
     */
    private fun requestOpenInEditor(entry: FileEntry, knownHead: ByteArray?) {
        onOpenInEditor(entry, knownHead)
    }

    /** 判不出来时的两个选择（用户要求：不擅自处置）。 */
    private fun requestOpenUnknown(entry: FileEntry) {
        onOpenUnknown(entry)
    }

    /**
     * 进入子目录；非目录条目只给一句提示。
     *
     * 进目录属于「新的一层从头开始」，因此**取消面包屑钉住**：面包屑回到
     * 「就是实际位置」的形态（用户第 ⑤ 条：点列表项进目录不该保留旧的完整路径）。
     */
    fun openEntry(slot: Slot, entry: FileEntry) = openEntry(slot, entry, asArchive = false)

    internal var pendingRemoteOpen by mutableStateOf<Pair<Slot, FileEntry>?>(null)
        private set

    internal fun confirmRemoteOpen(accepted: Boolean) {
        val (slot, entry) = pendingRemoteOpen ?: return
        pendingRemoteOpen = null
        if (accepted) openConfirmed(slot, entry, false)
    }

    fun openEntry(slot: Slot, entry: FileEntry, asArchive: Boolean) {
        if (entry.remote && !entry.isDirectory && entry.size !in 0L..REMOTE_THUMBNAIL_LIMIT) {
            pendingRemoteOpen = slot to entry
            return
        }
        openConfirmed(slot, entry, asArchive)
    }

    private fun openConfirmed(slot: Slot, entry: FileEntry, asArchive: Boolean) {
        activate(slot)
        if (entry.linkBroken) {
            onMessage("无法打开「${entry.name}」，链接目标已不存在")
            return
        }
        if (!entry.isDirectory) {
            if (onPreviewMedia != null && com.cufiles.ui.media.mediaKind(entry) != null) {
                val entries = pane(slot).entries
                if (entry.remote) onPreviewMedia.invoke(entry, entries)
                else archivePrompt.beforeCopy(entry.path) { onPreviewMedia.invoke(entry, entries) }
                return
            }
            if (onPreviewFont != null && com.cufiles.ui.font.fontCandidate(entry)) {
                if (entry.remote) onPreviewFont.invoke(entry)
                else archivePrompt.beforeCopy(entry.path) { onPreviewFont.invoke(entry) }
                return
            }
            if (!asArchive && onPreviewApk != null && com.cufiles.data.isApkFile(entry.extension)) {
                if (entry.remote) onPreviewApk.invoke(entry)
                else archivePrompt.beforeCopy(entry.path) { onPreviewApk.invoke(entry) }
                return
            }
            if (onPreviewAudio != null && com.cufiles.ui.components.fileKind(entry) == com.cufiles.ui.components.FileKind.AUDIO &&
                entry.extension.lowercase() !in setOf("aup", "aup3")) {
                if (entry.remote) onPreviewAudio.invoke(entry)
                else archivePrompt.beforeCopy(entry.path) { onPreviewAudio.invoke(entry) }
                return
            }
            if (ArchivePaths.isArchiveLocation(entry.toLocation())) {
                requestOpenUnknown(entry)
                return
            }
            // 真实压缩包文件：点击后像文件夹一样进入压缩包（虚拟根）。
            if (ArchiveFormats.isCandidateName(entry.name)) {
                val location = entry.toLocation()
                if (location !is FileLocation.LocalPath || !ArchiveFormats.isSupportedName(entry.name)) {
                    requestOpenExternal(entry)
                    return
                }
                val target = ArchivePaths.rootLocation(location.path)
                if (navigator.navigateTo(slot, target, null)) {
                    pane(slot).expect(target)
                    pin(slot, null)
                    pushSnapshot()
                } else {
                    val currentPane = pane(slot)
                    if (currentPane.expected != target) {
                        currentPane.settleExpectation()
                        refreshTick++
                    }
                }
                return
            }
            if (!com.cufiles.ui.open.hasTextHandler(entry)) {
                if (entry.document != null || entry.remote || TextOpenPolicy.decideByName(entry.name, entry.mimeType) == OpenKind.BINARY) {
                    requestOpenExternal(entry)
                } else {
                    val parent = current(slot)
                    scope.launch {
                        val readable = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            val file = java.io.File(com.cufiles.data.StoragePaths.canonical(entry.path))
                            file.isFile && file.canRead()
                        }
                        if (activeSlot != slot || current(slot) != parent) return@launch
                        if (readable) requestOpenUnknown(entry)
                        else onMessage("无法读取「${entry.name}」，请检查文件是否存在及读取权限")
                    }
                }
                return
            }
            // ── 0.1.24 t14 ①：点击分派改为**三岔**（用户要求） ────────────────
            //
            // 用户原话：「**只在需要打开时探测，不为渲染目录列表逐文件读取内容**」；
            // 「无法确定时提供『**作为文本打开**』和『**使用其他应用打开**』，
            //   **不擅自用乱码覆盖文件**」。
            //
            // ## 改前
            // 所有非目录条目一律 `onMessage("暂不支持打开「X」")` 并 return。
            // 那违反了「不能执行的动作**说明原因**」的反面 —— 这里是
            // **能执行的动作也没给入口**。
            //
            // ## 探测时机（**这是本项最容易做错的地方**）
            // `probeOpenKind` **只在这里被调用** —— 即用户真的点了才去读内容。
            // 渲染 `FileRow` 时**不读任何内容**（由 `FileRowNoContentReadTest` 守门）。
            // ⚠️ `probeOpenKind` 是 suspend（它要读文件），而 `openEntry` 不是 ——
            // 所以在页面作用域里起协程。**这不是"探测变异步"的妥协**：
            // 用户点下去的那一帧界面本来就该"没反应"（正在判定），
            // 判定完成后才分派 —— 与"点文件夹立刻进入"的既有口径不同，
            // 因为打开文件**没有"可以先画一页"的目标**。
            scope.launch {
                // ── 0.1.27：**走 `FileOpenRouter` 的四态分派**（`fileops` 交付）───
                //
                // ## 为什么不再自己判（`probeOpenKind` / `TextOpenPolicy`）
                //
                // 旧链路在本层自己嗅探、自己判"是不是文本"、自己解码 ——
                // 而 `fileops` 的 `FileOpenRouter` 已经把**同一件事**做得更完整：
                //
                // | 判据 | 旧（本层） | 新（router） |
                // |---|---|---|
                // | 读头走 `TextSniffer` | 部分 | ✅ |
                // | **编码确定性单独成态** | ❌ 混进 `OpenKind.TEXT` | ✅ `Certain` 才 `Editor`，否则 `AskUser` |
                // | 严格解码 | ❌（`String(bytes, UTF_8)` 会替换成 `\uFFFD`）| ✅ `decodeStrict` |
                // | 大文件 | ❌ 直接给编辑器 | ✅ 超预算 ⇒ `AskUser`（用户自己决定）|
                //
                // **⇒ 两份判据会漂 —— 所以本层不再判，只分派。**
                //
                // ## ⚠️ 为什么 `AskUser` 不是 `Refused`
                //
                // 用户原话：「无法确定时提供『**作为文本打开**』和『**使用其他应用打开**』，
                //            **不擅自用乱码覆盖文件**。」
                // ⇒ `AskUser` = 给两个选择；`Refused` = 明确做不到（附 `userReason`）。
                // ── 0.1.27 t32：**`route()` 的结果必须有日志** ──────────────────
                //
                // ## 为什么加日志
                //
                // 验收人这次报「**零日志**」—— 而根因就是**这条路径没有任何日志点**：
                // 用户点了远端文件、没打开、提示还是假的，而 logcat 里一条都没有 ⇒
                // 只能靠读源码推（本轮花了四环去追）。
                //
                // ⇒ 现在：失败有 `warn`（带异常）、成功有 `debug`（带 route 类型）。
                // **判据**：`adb logcat -s CUFilesPrivilege:V | grep OpenRoute`
                val docRef = com.cufiles.core.editor.EditorDocumentRef(
                    location = entry.toLocation(),
                    displayName = entry.name,
                )
                val route = try {
                    openRouter.route(ref = docRef, mimeType = entry.mimeType)
                } catch (e: Throwable) {
                    // ⚠️ `FileOpenRouter` 的契约是"不抛异常"，但**契约不等于实现**——
                    // 万一它抛了，不能让整个点击静默消失。
                    com.cufiles.data.PrivilegeLog.warn(
                        "OpenRoute",
                        "route() 抛异常 ref=" + docRef.displayName + " type=" + e::class.java.simpleName,
                        e,
                    )
                    onMessage("打开「" + docRef.displayName + "」失败：" +
                        (e.message ?: e::class.java.simpleName))
                    return@launch
                }
                com.cufiles.data.PrivilegeLog.debug(
                    "OpenRoute",
                    "ref=" + docRef.displayName + " route=" + route::class.simpleName,
                )
                when (route) {
                    // 明确是文本 ⇒ 进编辑器（带**判定时已读到的头**，不重读）
                    // ⚠️ 带上 `sniff.head` —— 判定时已读到的头，编辑器复用不重读
                    is com.cufiles.core.OpenRoute.Editor -> requestOpenInEditor(entry, route.sniff.head)
                    // 明确不是文本 ⇒ 交给外部应用（用户判据：「使用其他应用打开」）
                    is com.cufiles.core.OpenRoute.External -> requestOpenExternal(entry)
                    // 不确定（编码 / 超大）⇒ 两个选择，不擅自处置
                    is com.cufiles.core.OpenRoute.AskUser -> requestOpenUnknown(entry)
                    // 明确做不到 ⇒ **带原因**（不是"当前版本未实现"）
                    is com.cufiles.core.OpenRoute.Refused -> onMessage(route.userReason)
                }
            }
            return
        }
        val target = entry.toLocation()
        if (target is FileLocation.SafUri && onOpenTree != null) {
            onOpenTree.invoke(TreeOpen(slot, target))
            return
        }
        // 0.1.24 t3：子项沿用本栏的逻辑前缀（用户在 `/sdcard` 里点进 Download
        // ⇒ 显示 `/sdcard/Download`，而不是 `/storage/emulated/0/Download`）。
        //
        // ⚠️ 必须传 **`entry.path`（列表给的原始路径）**，不能传 `target.path`：
        // `entry.toLocation()` 走的是 `FileLocation.LocalPath.of(...)`，它内部
        // `Paths.normalize` 已经**把 `/sdcard` 展开成 `/storage/emulated/0` 了** ——
        // 拿它去判"是不是别名子树"永远判不出来。（实测踩到：从 `/` 点进 `sdcard`，
        // 面包屑仍显示「内部存储」。）
        if (navigator.navigateTo(slot, target, projectedLogical(slot, entry.path))) {
            // 1.7.0 用户第 ③ 条「点击文件夹立刻进入」：**导航成功的同一帧**就把
            // 视觉目标登记上（见 [PaneUiState.expect]），于是下一帧组合时
            // `AnimatedContent` 的 targetState 已经是新目录，180ms 推入**立刻开始**，
            // 而 `list()` 在后面并发跑 —— 转场与 I/O 完全解耦。
            pane(slot).expect(target)
            pin(slot, null)
            pushSnapshot()
        } else {
            val currentPane = pane(slot)
            // 0.1.60：快速连点同一个文件夹时，第二次点击仍落在正在滑出的旧页面上。
            // 此时导航器因为"已在目标目录"返回 false；若照旧清掉 expected，画面会
            // 从"正在进入 B"弹回 A，等 B 的结果回来又前进一次 —— 正是用户看到的
            // 「连续点击动画怪卡的」。重复点击应被吸收：保留目标、不重读、不倒退。
            if (currentPane.expected == target) return
            // 没换目录（导航器拒绝）：撤销可能残留的视觉意图，否则界面会停在一个
            // 永远等不到数据的骨架页上。
            currentPane.settleExpectation()
            refreshTick++
        }
    }

    /**
     * **普通**跳转（路径栏提交 / 侧栏 / 同步）：只改实际位置，面包屑随之截断。
     *
     * 这些都不是「点面包屑」，所以不能保留钉住路径 —— 用户输入一条新路径时，
     * 面包屑必须直接显示新路径，而不是继续展示旧的完整路径。
     */
    internal fun openProvider(slot: Slot) {
        val target = current(slot) as? FileLocation.SafUri ?: return
        val failed = pane(slot)
        if (failed.location != target || failed.error?.cause !is com.cufiles.data.ProviderUnavailable) return
        onOpenTree?.invoke(TreeOpen(slot, target, launchProvider = true))
    }

    internal fun treeRecordsChanged(removed: Set<Long> = emptySet()) {
        val records = (repository as? com.cufiles.data.TreeRepository)?.trees?.records?.value.orEmpty()
        for (slot in Slot.entries) {
            val stack = navigator.stack(slot)
            val snapshot = stack.snapshot()
            fun removedLocation(loc: FileLocation) = loc is FileLocation.SafUri && loc.number in removed
            if (removedLocation(snapshot.current)) {
                stack.reset(FileLocation.LocalPath.of("/storage"))
                pane(slot).expect(stack.current)
                pin(slot, null)
            } else {
                fun remap(loc: FileLocation): FileLocation {
                    if (loc !is FileLocation.SafUri || loc.trail.isEmpty()) return loc
                    val record = records.find { it.number == loc.number } ?: return loc
                    return loc.copy(trail = record.location.trail + loc.trail.drop(1))
                }
                val back = snapshot.backEntries.indices.filterNot { removedLocation(snapshot.backEntries[it]) }
                val forward = snapshot.forwardEntries.indices.filterNot { removedLocation(snapshot.forwardEntries[it]) }
                stack.restore(snapshot.copy(current = remap(snapshot.current), backEntries = back.map { remap(snapshot.backEntries[it]) },
                    backLogicals = back.map { snapshot.backLogicals.getOrNull(it) },
                    forwardEntries = forward.map { remap(snapshot.forwardEntries[it]) },
                    forwardLogicals = forward.map { snapshot.forwardLogicals.getOrNull(it) }))
                if (pinnedFor(slot)?.let(::removedLocation) == true) pin(slot, null)
                if (snapshot.current != stack.current) pane(slot).expect(stack.current)
            }
            if ((stack.current as? FileLocation.LocalPath)?.path == "/storage") {
                pane(slot).clearSelection()
                refreshPane(slot)
            }
        }
        pushSnapshot()
    }

    fun navigateTo(slot: Slot, target: FileLocation) {
        navigateTo(slot, target, keepBreadcrumb = false)
    }

    /**
     * 带**逻辑路径提示**的普通跳转（0.1.24 t3）。
     *
     * @param logicalHint 用户**实际输入 / 来源**的那条路径文本（例如路径栏里敲的
     *   `/sdcard`）。`LocalPath.of` 会把它规范化成 `/storage/emulated/0`，
     *   所以逻辑路径必须在**规范化之前**取到 —— 这就是把这个参数一路传下来的原因。
     *   `null` = 没有提示，按 [target] 的规范路径处理。
     */
    fun navigateTo(slot: Slot, target: FileLocation, logicalHint: String?) {
        if (target is FileLocation.LocalPath && onOpenTree != null) {
            val record = (repository as? com.cufiles.data.TreeRepository)?.trees?.fromPath(target.path)
            if (record != null) {
                onOpenTree.invoke(TreeOpen(slot, record.location, Paths.segments(target.path).drop(2)))
                return
            }
        }
        val logical = projectedLogical(slot, logicalHint ?: pathOf(target))
        navigateToCore(slot, target, keepBreadcrumb = false, logical = logical)
    }

    /** [FileLocation] 的路径文本（SAF 无路径 ⇒ `null`）。 */
    private fun pathOf(location: FileLocation): String? = when (location) {
        is FileLocation.LocalPath -> location.path
        is FileLocation.RemotePath -> location.path
        is FileLocation.SafUri -> null
    }

    /**
     * 点面包屑的某一段（用户第 ⑤ 条需求的入口）。
     *
     * **只移高亮、不截断面包屑**：把点击前的完整路径钉住，再导航到被点的层级。
     * 于是 `/0/1/2/3/` 点「1」之后：实际位置 = `/1/`（列表列 `/1/` 的内容），
     * 面包屑仍显示 `/0/1/2/3/`，高亮落在「1」。
     *
     * @param index 被点段在**当前显示层级**中的下标。
     */
    fun navigateFromBreadcrumb(slot: Slot, index: Int) {
        activate(slot)
        val view = breadcrumb(slot)
        val segment = view.segments.getOrNull(index)
        if (segment == null) {
            onMessage("路径已失效，请重新进入目录")
            return
        }
        // 0.1.24 t3：段自带逻辑前缀（从 `/sdcard` 进来的那栏，点「/sdcard」段仍显示
        // `/sdcard`，不会跳回「内部存储」）。
        if (segment.location is FileLocation.SafUri && onOpenTree != null) {
            onOpenTree.invoke(TreeOpen(slot, segment.location))
            return
        }
        if (!navigator.navigateTo(slot, segment.location, segment.logical)) {
            // 点的就是当前所在层级（例如末段）：没有导航，但**高亮不该乱跳**，
            // 钉住路径也不该被清掉，直接视为无操作。
            onMessage("已在当前目录")
            return
        }
        // 0.1.81：压缩包内点面包屑是直接切到包内目录（不保留更深的旧层级）。
        if (ArchivePaths.isArchiveLocation(segment.location)) {
            pane(slot).expect(segment.location)
            pin(slot, null)
            pushSnapshot()
            return
        }
        // 钉住「点击前显示的那条完整路径」—— 这就是"不截断"的全部实现。
        pin(slot, view.segments.lastOrNull()?.location)
        pushSnapshot()
    }

    /**
     * 本次导航**应当携带的逻辑前缀**（0.1.24 t3 用户第 ③ 条）。
     *
     * 三条规则（顺序即优先级）：
     *
     * | 情形 | 结果 | 例 |
     * |---|---|---|
     * | 目标**就是别名根**（`/sdcard`）或在其下，且本栏已有别名前缀 | 沿用本栏前缀投影 | `在 /sdcard` 点 `Download` ⇒ `/sdcard/Download` |
     * | 目标本身是别名路径且在别名子树里 | 用它自己 | 侧栏/路径栏跳到 `/sdcard/Download` ⇒ `/sdcard/Download` |
     * | 其余（含"跳出别名子树"） | `null` ⇒ 按规范路径展示 | 退到 `/` ⇒ 显示「设备根目录」 |
     *
     * ## 为什么"跳出子树"要清空而不是保留
     *
     * 用户从 `/sdcard` 退到 `/` 之后，若还挂着 `/sdcard` 前缀，面包屑会算出
     * `/sdcard/..` 这类怪路径、或把 `/` 显示成 `/sdcard` —— 那是**伪造**。
     * 前缀只在"目标仍在别名子树内"时有效，超出即作废（[com.cufiles.core.LogicalPath.keepsPrefix]）。
     *
     * ## 为什么是私有 + 纯函数
     *
     * 它只做字符串投影，不碰导航器、不碰 I/O —— 因此行为可以被
     * `LogicalPathTest` 直接钉住，不需要跑 Compose。
     */
    private fun projectedLogical(slot: Slot, rawPath: String?): String? {
        // 远程路径的 `/sdcard` 是**服务器自己的** /sdcard，与本地别名表无关 ——
        // 远程那一栏永远不携带本地逻辑前缀（见 `PathBreadcrumb.splitRemote`）。
        // 调用方对远程 / SAF 传 `null`（见 [pathOf] 与 [openEntry] 的调用点）。
        val canonical = rawPath ?: return null
        val existing = logicalOf(slot)
        // ① 已有前缀且目标仍在其子树里 ⇒ 投影（`/sdcard` + `/storage/emulated/0/Download`
        //    ⇒ `/sdcard/Download`）。
        if (existing != null && com.cufiles.core.LogicalPath.keepsPrefix(existing, canonical)) {
            return com.cufiles.core.LogicalPath.project(existing, canonical)
        }
        // ② 目标自己是别名路径（用户从侧栏点了「/sdcard」，或路径栏输入了它）。
        if (com.cufiles.core.LogicalPath.isAliasRooted(canonical)) {
            return com.cufiles.core.LogicalPath.lexicalNormalize(canonical)
        }
        // ③ 其余：不携带，按规范路径展示。
        return null
    }

    /** [navigateFromBreadcrumb] / [navigateTo] 共用的跳转内核。 */
    private fun navigateTo(slot: Slot, target: FileLocation, keepBreadcrumb: Boolean) {
        navigateToCore(slot, target, keepBreadcrumb, projectedLogical(slot, pathOf(target)))
    }

    /** [navigateTo] 三兄弟共用的跳转内核。 */
    private fun navigateToCore(
        slot: Slot,
        target: FileLocation,
        keepBreadcrumb: Boolean,
        logical: String?,
    ) {
        activate(slot)
        if (navigator.navigateTo(slot, target, logical)) {
            // 与 [openEntry] 同一条口径：导航成功的同一帧登记视觉目标，
            // 让转场立刻开始。面包屑横跳 / 侧栏跳转 / 同步同样受益
            //（用户第 ③ 条说的是"点击立刻进入"，而"进入"包含所有换目录的动作）。
            pane(slot).expect(target)
            if (!keepBreadcrumb) pin(slot, null)
            pushSnapshot()
        } else {
            onMessage("已在当前目录")
        }
    }

    /**
     * 底栏「上级」/ 列表「..」/ 系统返回键：**返回类操作，面包屑截断**（用户第 ⑤ 条）。
     *
     * 一次新导航（会清空该槽 forward），同时取消钉住 —— 例如从 `/0/1/2/3/` 点面包屑
     * 跳到 `/1/` 后再按这里，实际位置变 `/0/`，面包屑也随之截断成 `/0/`。
     */
    fun goUp() {
        val slot = navigator.activePane
        if (!navigator.canGoUp(slot)) {
            onMessage("已到达顶层目录")
            return
        }
        if (navigator.goUp(slot)) {
            // 返回类操作同样"立刻进入"：转场从点击那一帧开始，不等新目录的 I/O。
            pane(slot).expect(navigator.current(slot))
            pin(slot, null)
            pushSnapshot()
        }
    }

    /** 底栏「回退」：激活槽遍历历史（不清 forward）。**返回类操作，面包屑截断**。 */
    fun back() {
        val slot = navigator.activePane
        if (!navigator.canBack(slot)) {
            onMessage("没有可回退的历史")
            return
        }
        val tree = navigator.stack(slot).backEntries.lastOrNull() as? FileLocation.SafUri
        if (tree != null && onOpenTree != null) { onOpenTree.invoke(TreeOpen(slot, tree, history = -1)); return }
        if (navigator.back(slot)) {
            pane(slot).expect(navigator.current(slot))
            pin(slot, null)
            pushSnapshot()
        }
    }

    /**
     * 底栏「前进」。
     *
     * **同样取消钉住**：前进也是一次"换到另一层"，保留旧的完整路径会让面包屑指向
     * 一个与当前目录不相干的层级。取消后显示的就是前进到的那一层，语义最直白。
     */
    fun forward() {
        val slot = navigator.activePane
        if (!navigator.canForward(slot)) {
            onMessage("没有可前进的历史")
            return
        }
        val tree = navigator.stack(slot).forwardEntries.lastOrNull() as? FileLocation.SafUri
        if (tree != null && onOpenTree != null) { onOpenTree.invoke(TreeOpen(slot, tree, history = 1)); return }
        if (navigator.forward(slot)) {
            pane(slot).expect(navigator.current(slot))
            pin(slot, null)
            pushSnapshot()
        }
    }

    /**
     * 底栏「同步」：把另一槽导航到激活槽当前目录。
     *
     * 历史语义完全由 [DualPaneNavigator.syncFromActiveToOther] 决定：目标槽保留自己的
     * back 历史（被覆盖的位置可从它自己的 back 找回）、清空自己的 forward，
     * 源槽历史不动。
     */
    internal fun completeTreeHistory(request: TreeOpen) {
        val stack = navigator.stack(request.slot)
        val back = request.history < 0
        if ((if (back) stack.backEntries else stack.forwardEntries).lastOrNull() != request.target) return
        if (back) stack.back() else stack.forward()
        pane(request.slot).expect(stack.current)
        pin(request.slot, null)
        pushSnapshot()
    }

    fun sync() {
        val source = navigator.activePane
        val target = source.opposite
        if (navigator.current(target) == navigator.current(source)) {
            onMessage("两栏已在同一目录")
            return
        }
        if (navigator.syncFromActiveToOther()) {
            // 目标栏被整栏搬到源栏的目录：它的面包屑必须跟着变成新目录，
            // 不能留着它自己之前的钉住路径。
            pane(target).expect(navigator.current(target))
            pin(target, null)
            pushSnapshot()
            onMessage(slotLabel(target) + "已跟随" + slotLabel(source))
        }
    }

    // ══════════════════════════════ 网络存储：断开花落（0.1.24 t8 用户第 ④ 条）

    /**
     * 某条网络存储**断开**后，把"确实在用它"的栏回落回本地内部存储根。
     *
     * ## 用户原话
     *
     * > 「断开 A 时：**仅左栏使用 A**，就只让左栏回到内部存储根；**两栏都在 A**，
     * > 即使目录不同，**两栏都回去**；**两栏都不在 A**，就**不改变任何栏**的位置。
     * > 另一栏使用同主机的配置 B，也不能受影响。」
     *
     * ## 改前的两个缺陷（这一行里两个独立错误）
     *
     * ```kotlin
     * // BrowserScreen.kt（改前）
     * if (remotePath.path == targetPath.path) { 回落 }   // ← 只比 path
     * ```
     *
     * | # | 错误 | 后果 |
     * |---|---|---|
     * | ① | 只比 `path`，不比配置 | 两条配置 chroot 到同一根 ⇒ **必然误伤另一栏** |
     * | ② | **要求"当前 path == 配置根"** | 停在子目录 `/share/sub` 时断开 ⇒ **根本不回落**，栏卡在已断开会话上，界面显示"读取失败" |
     *
     * ## 三道交叉校验（**必须全过**，任何一道不过就**不动这一栏**）
     *
     * | # | 判据 | 挡掉什么 |
     * |---|---|---|
     * | 1 | `RemotePath.configId != null` | 解析失败（异常存档） |
     * | 2 | `configId ∈ RemoteSessions.all()` 的活跃集合 | 被切错的 configId（如把 `tenant` 当成 id） |
     * | 3 | `RemoteSessions.contains(configId, path)` | 该栏路径其实不在那条会话的范围内 |
     *
     * **⚠️ 第 3 道的强度取决于 `actualRoot`**：`contains` 的实现是
     * `root == "/" || path == root || path.startsWith("$root/")` —— 当 `actualRoot == "/"`
     * （chroot 到 `/` 的常见配置）时它**恒为 true**。也就是说**最常见配置下真正起作用的
     * 只有第 1、2 道**，不要读成"三道都在这条路径上把关"。
     *
     * ## 为什么整栏 reset（而不是"删掉栈里指向 A 的条目"）
     *
     * 用户要求：「不能按一次返回又进入已断开的会话 ⇒ 历史栈里指向 A 的条目要清掉」。
     *
     * 只删"指向 A"的条目**清不干净**：一条历史链条整条都属于 A（`/share/a → /share/a/b → /share`），
     * 删掉中间几条之后 `back()` 仍会回到**另一个同样属于 A 的父目录**。
     * 所以**只对命中 A 的那一栏**做 [DualPaneNavigator.reset]（清 back + forward + logical），
     * 该栏从此不可回退。
     *
     * **代价**：丢掉该栏的本地历史。**用户只对 A 那一栏提出这一点**，
     * 所以未命中的另一栏**一个字节都不动**（由 `fallbackKeepsOtherPaneIntact` 测试钉住）。
     *
     * @param config 被断开的那条配置（用它的 `id` 判断，**不是**主机名 / 协议 / 路径）。
     * @return 实际发生回落的槽位列表（空 = 两栏都没在用它，未改动任何状态）。
     */
    fun fallbackAfterDisconnect(config: com.cufiles.data.remote.RemoteConfig): List<Slot> {
        // ── 第 1 道：位置自带的 configId 必须就是被断开的那条 ─────────────────
        //
        // ⚠️ 这里**不查"活跃会话集合"**，理由是本函数的调用时机决定的：
        // `RemoteStoreController.disconnect` 的顺序是
        //   RemoteConnectionManager.disconnect(id)  →  RemoteStoreStore.setActive(null)
        //   →  onMessage  →  onDisconnected(config)
        // 也就是说**回调发生时该会话已经从 `active` 里消失了**。
        // 若这里要求 `configId ∈ 活跃集合`，条件**永远不成立** ⇒ 回落永远不发生
        // （那正是改前"停在根才回落"的另一种形态）。
        //
        // 真正的第 1 道是 `belongsTo`：位置里记的 configId == 被断开的 config.id。
        // 它对"异常存档切错 id"依然有效 —— 切错的 id 不等于任何真实配置的 id，
        // 于是 `belongsTo` 返回 false ⇒ 该栏不动（保守方向）。
        val affected = ArrayList<Slot>(Slot.entries.size)
        for (slot in Slot.entries) {
            val current = current(slot)
            if (!belongsTo(current, config.id)) continue
            affected += slot
        }
        if (affected.isEmpty()) return emptyList()

        val home = FileLocation.LocalPath.of(Paths.PRIMARY_STORAGE)
        for (slot in affected) {
            // 整栏 reset：清 back / forward / logical（见 KDoc 的"为什么"）
            navigator.reset(slot, home)
            pin(slot, null)
            pane(slot).expect(home)
        }
        pushSnapshot()
        onMessage(
            if (affected.size == 2) "已断开，两栏回到设备存储"
            else "已断开，" + slotLabel(affected[0]) + "回到设备存储",
        )
        return affected
    }

    /**
     * [location] 是否属于配置 [configId]。
     *
     * ### 判据（**唯一**）
     *
     * `RemotePath.configId == configId`。
     *
     * ### 为什么不是 path / channel / host
     *
     * | 候选判据 | 为什么不行 |
     * |---|---|
     * | `path` | 两条配置 chroot 到同一根时**完全相同** ⇒ 必然误伤（改前的缺陷 ①） |
     * | `channel` | 12 处构造全是 `GrantMethod.NATIVE`，对网络存储**没有语义** |
     * | 主机名 / 协议 | 同一主机的两条配置是**不同会话**（用户明确要求 B 不受影响） |
     *
     * ### `configId == null` 怎么处理
     *
     * **不匹配**（`false`）。理由同 `FileLocation.RemotePath.configId` 的 KDoc：
     * `null` 表示"解析不出来（不知道）"，而"不知道"时**不动这一栏**是保守方向 ——
     * 宁可不回落（用户看得见、可手动点侧栏），也绝不错误地踢掉另一条还连着的栏。
     */
    fun belongsTo(location: FileLocation, configId: String): Boolean =
        (location as? FileLocation.RemotePath)?.configId == configId

    /** 槽位的中文名，用于提示文案。 */
    fun slotLabel(slot: Slot): String = if (slot == Slot.LEFT) "左栏" else "右栏"

    // ---------------------------------------------------------------- 排序 / 过滤

    /** 小悬窗「排序」：切换字段（同字段再点翻方向）。 */
    fun applySort(field: SortField) {
        sortOrder = sortOrder.toggle(field)
    }

    /** 小悬窗「排序」：显式指定字段与方向（排序子菜单选方向时用）。 */
    fun applySort(field: SortField, direction: SortDirection) {
        val next = sortOrder.copy(field = field, direction = direction)
        if (next != sortOrder) sortOrder = next
    }

    /** 排序摘要（小悬窗第二行的状态说明）。 */
    val sortSummary: String get() = sortOrder.field.label + " · " + sortOrder.direction.label

    /** 小悬窗「显示隐藏文件」开关。 */
    fun toggleShowHidden() {
        listFilter = listFilter.copy(showHidden = !listFilter.showHidden)
    }

    // ---------------------------------------------------------------- 搜索

    /** 小悬窗「搜索」：展开顶栏搜索条。 */
    fun openSearch() {
        if (searchVisible) return
        search.slot = activeSlot
        search.directory = current(activeSlot)
    }

    fun closeSearch() {
        val owner = search.slot ?: return
        search.reset()
        pane(owner).filterNames("")
    }

    fun onSearchQueryChange(query: String) {
        val owner = search.slot ?: return
        if (activeSlot != owner || current(owner) != search.directory) return
        search.query = query
        pane(owner).filterNames(query)
    }

    /** 当前搜索关键词。 */
    val searchQuery: String get() = search.query

    // ---------------------------------------------------------------- 全选

    /** 小悬窗「全选」：只作用于激活槽（既有 toggle 语义保持）。 */
    fun toggleSelectAllOnActive() {
        val pane = pane(navigator.activePane)
        if (pane.entries.isEmpty()) {
            onMessage(when {
                pane.filtering -> "正在搜索"
                pane.keyword.isNotEmpty() -> "没有可选择的匹配项"
                else -> "当前目录没有可选择的条目"
            })
            return
        }
        pane.toggleSelectAll()
        onMessage(if (pane.hasSelection) "已全选 " + pane.selectedIds.size + " 项" else "已取消全选")
    }

    // ---------------------------------------------------------------- 多选底栏（0.1.83）

    /** 0.1.83 底栏「全选」：选中激活栏当前目录全部条目。 */
    fun selectAllOnActive() {
        val pane = pane(navigator.activePane)
        if (pane.entries.isEmpty()) return
        pane.selectAll()
    }

    /** 0.1.83 底栏「反选」：取消当前选中、选中当前未选中。 */
    fun invertSelectionOnActive() {
        val pane = pane(navigator.activePane)
        if (pane.entries.isEmpty()) return
        pane.invertSelection()
    }

    /** 0.1.83 底栏「同后缀 / 文件夹」。 */
    fun selectSameSuffixOnActive() {
        val pane = pane(navigator.activePane)
        if (pane.entries.isEmpty()) return
        pane.selectSameSuffixAndFolders()
    }

    /** 0.1.83 底栏中心「叉」：退出多选（清空激活栏选择）。 */
    fun exitSelectionOnActive() {
        pane(navigator.activePane).clearSelection()
    }

    /**
     * 0.1.83：在某一栏右滑一行触发多选。
     *
     * 只写该栏的选择集合与锚点；**不改另一栏的任何状态**（另一栏的选择、锚点、
     * 目录与交互都不受影响）。
     */
    fun onRowRightSwipeSelect(slot: Slot, entry: FileEntry): SwipeSelectionUndo {
        activate(slot)
        return pane(slot).applyRightSwipeSelection(entry)
    }

    /** 0.1.83：取某栏选中的条目（按列表顺序，多选面板 / 拖动 / 信息栏用）。 */
    fun selectedEntries(slot: Slot): List<FileEntry> = pane(slot).selectedEntries()

    /** 0.1.83：任一栏列表是否正在滚动（信息栏大小统计的暂停/Cancel 判据）。 */
    fun isAnyPaneScrolling(): Boolean = left.scrolling || right.scrolling

    /** 点列表项：多选状态下切勾选，否则进目录 / 提示不可打开。 */
    fun onEntryClick(slot: Slot, entry: FileEntry) {
        activate(slot)
        val pane = pane(slot)
        if (pane.hasSelection) {
            pane.toggleSelection(entry.id)
            return
        }
        // 普通点击同样是「非右滑操作」，会打断该栏的连续右滑锚点。
        pane.resetSwipeAnchor()
        openEntry(slot, entry)
    }

    // ---------------------------------------------------------------- 新建

    /**
     * 在激活槽当前目录下新建文件夹 / 空文件。
     *
     * 成功后**主动清空搜索词**：否则新建的条目很可能不匹配当前关键词，
     * 列表看起来毫无变化，用户会以为创建失败（这是实机自测踩到的真实问题）。
     */
    fun createEntry(name: String, directory: Boolean, slot: Slot = navigator.activePane,
                    parent: FileLocation = current(slot), onResult: ((String?) -> Unit)? = null) {
        scope.launch {
            val result = try {
                com.cufiles.data.FileNotices.perform(if (directory) "正在新建文件夹" else "正在新建文件", name,
                    { it.errorOrNull?.userMessage() }) { repository.create(parent, name, directory) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileResult.fail(FileOperationError.IoFailure(e))
            }
            when (result) {
                is FileResult.Ok -> {
                    val created = result.value.name
                    if (search.slot == slot && search.directory == parent) closeSearch()
                    // 0.1.71：新建成功 ⇒ 新名字标小米品牌色（同目录自动重读保留，直到刷新）。
                    markChanged(slot, parent, setOf(created))
                    if (current(slot) == parent) newlyCreated[slot] = parent to created
                    // 先撤销旧快照。两栏同目录时同步刷新，不打断另一栏的独立浏览。
                    for (affected in Slot.entries) {
                        if (current(affected) != parent) continue
                        retention?.invalidate(affected)
                        load(affected)
                    }
                    onResult?.invoke(null)
                    onMessage("已创建「" + created + "」")
                }
                is FileResult.Failed -> {
                    val reason = when (result.error) {
                        FileOperationError.AlreadyExists -> "此目录已有同名文件或文件夹，请换一个名称"
                        is FileOperationError.IoFailure -> "创建失败，请检查目录写入权限和剩余空间"
                        else -> result.error.userMessage()
                    }
                    if (onResult != null) onResult(reason) else onMessage(reason)
                }
            }
        }
    }
}

/**
 * 「列表重读」的日志标签（诊断 / 验收用）。
 *
 * 与 `PrivilegeLog.TAG`（`CUFilesPrivilege`）同一个 logcat 通道，只是 tag 前缀不同：
 * `adb logcat -s CUFilesPrivilege:D` 能同时看到授权链与列表读取两类事件，
 * 这是在**没有 compose-ui-test** 的前提下验证「进设置再返回不重读」最直接的手段。
 */
private const val TAG_LOAD = "BrowserLoad"

/** A query belongs to the browser route and never enters the shared directory cache. */
@Stable
class DirectorySearch {
    internal var slot by mutableStateOf<Slot?>(null)
    internal var directory: FileLocation? = null
    internal var query by mutableStateOf("")
    internal fun reset() {
        slot = null
        directory = null
        query = ""
    }
}

/**
 * 单次目录读取超时（毫秒），0.1.65。
 *
 * 10s 足够让 Shizuku（默认 exec 超时 15s 但正常 <1s）/ Root 冷启动与数万项目录完成；
 * 同时给「一直访问失败的目录」一个明确终态 —— 不再无限转圈。
 */
internal const val DirectoryLoadTimeoutMillis: Long = 10_000L

/** 目录读取超时的错误标记；`IoFailure.userMessage()` 会拼成「读取目录失败：读取超时（10s）」。 */
internal class DirectoryLoadTimeoutFailure(timeoutMs: Long) :
    Exception("读取超时（${timeoutMs / 1000}s）")

/**
 * 两栏列表的重读键：导航位置 + 排序 + 过滤 + 刷新计数。
 *
 * 界面用 `LaunchedEffect(key)` 观察它，键一变就重读——这样导航、排序、过滤、刷新
 * 四条改状态的路径共用同一条读取链路。
 */
data class PaneLoadKey(
    val location: FileLocation,
    val sortOrder: SortOrder,
    val listFilter: ListFilter,
    val refreshTick: Int,
)
