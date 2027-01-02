package com.cufiles.ui.browser

import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `BrowserState` 的行为测试：**读取的原子切换**（第 ① 条）与
 * **面包屑规则**（第 ⑤ 条）在真实状态机上是否成立。
 *
 * 这里直接构造 `BrowserState`，用 `Dispatchers.Unconfined` 的 scope 让 `load()` 的
 * 协程**同步跑完**，因此可以对"点下文件夹的那一刻"与"结果回来之后"分别断言 ——
 * Compose 的 `mutableStateOf` 在纯 JVM 单测里可用（见 `Scratch` 实验），不需要
 * Robolectric 或仪器测试。
 */
class BrowserStateTest {

    private val root = "/storage/emulated/0"
    private val onePath = "$root/1"
    private val twoPath = "$root/1/2"
    private val threePath = "$root/1/2/3"

    private fun loc(path: String) = FileLocation.LocalPath.of(path)

    private fun dirEntry(parentPath: String, name: String) = FileEntry(
        id = Paths.join(parentPath, name),
        name = name,
        path = Paths.join(parentPath, name),
        isDirectory = true,
        size = -1,
        lastModified = 0L,
        hidden = false,
    )

    /** 假仓库：目录内容按路径写死；`gate` 非 null 时可以拦住回包（模拟慢读取）。 */
    private class FakeRepository(
        private val listing: Map<String, List<String>> = emptyMap(),
    ) : FileRepository {
        val calls = mutableListOf<String>()
        var gate: (suspend (FileLocation) -> FileResult<List<FileEntry>>)? = null

        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> {
            val path = (location as? FileLocation.LocalPath)?.path.orEmpty()
            calls += path
            gate?.let { return it(location) }
            return FileResult.ok(
                (listing[path] ?: emptyList()).map { name ->
                    FileEntry(
                        id = Paths.join(path, name),
                        name = name,
                        path = Paths.join(path, name),
                        isDirectory = true,
                        size = -1,
                        lastModified = 0L,
                        hidden = false,
                    )
                },
            )
        }

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
            FileResult.ok(
                FileEntry(
                    id = Paths.join((parent as FileLocation.LocalPath).path, name),
                    name = name,
                    path = Paths.join(parent.path, name),
                    isDirectory = directory,
                    size = -1,
                    lastModified = 0L,
                    hidden = false,
                ),
            )

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path
    }

    private fun newState(
        repository: FileRepository,
        scope: CoroutineScope,
        messages: MutableList<String> = mutableListOf(),
    ): BrowserState = BrowserState(
        navigator = DualPaneNavigator(initialHome(), initialHome(), Slot.LEFT),
        repository = repository,
        scope = scope,
        onMessage = { messages += it },
    )

    private fun initialHome(): FileLocation = loc(root)

    @Test
    fun `search typing and cancellation only project the current sorted directory`() {
        val names = listOf("Foo-1", "目录2", "abc", "FOO-10", "工作目录")
        val repo = FakeRepository(mapOf(root to names))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        state.load(Slot.RIGHT)
        val keys = Slot.entries.map(state::loadKey)
        state.openSearch()
        state.onSearchQueryChange("  foo ")
        assertEquals(listOf("Foo-1", "FOO-10"), state.left.entries.map { it.name })
        assertEquals(names, state.right.entries.map { it.name })
        state.selectAllOnActive()
        assertEquals(2, state.selectedEntries(Slot.LEFT).size)
        state.onSearchQueryChange("目录")
        assertFalse(state.left.hasSelection)
        assertEquals(listOf("目录2", "工作目录"), state.left.entries.map { it.name })
        state.onSearchQueryChange("no-such-name")
        assertTrue(state.left.entries.isEmpty())
        state.onSearchQueryChange("  ")
        assertTrue(state.searchVisible)
        assertEquals(names, state.left.entries.map { it.name })
        state.closeSearch()
        state.onSearchQueryChange("late IME callback")
        assertFalse(state.searchVisible)
        assertEquals("", state.searchQuery)
        assertEquals(keys, Slot.entries.map(state::loadKey))
        assertEquals(2, repo.calls.size)
    }

    @Test
    fun `search ends on pane or directory change and never hides children`() {
        val names = listOf("1", "other")
        val repo = FakeRepository(mapOf(root to names, onePath to listOf("child")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        state.load(Slot.RIGHT)
        state.openSearch()
        state.onSearchQueryChange("other")
        state.activate(Slot.RIGHT)
        assertFalse(state.searchVisible)
        assertEquals(names, state.left.entries.map { it.name })
        assertEquals(names, state.right.entries.map { it.name })
        state.openSearch()
        state.onSearchQueryChange("1")
        state.onEntryClick(Slot.RIGHT, state.right.entries.single())
        assertFalse(state.searchVisible)
        state.load(Slot.RIGHT)
        assertEquals("child", state.right.entries.single().name)
    }

    @Test
    fun `search survives a file preview without leaking into another browser or cache`() {
        val retention = BrowserContentRetention()
        val session = DirectorySearch()
        val repo = FakeRepository(mapOf(root to listOf("alpha", "beta")))
        fun browser(search: DirectorySearch) = BrowserState(DualPaneNavigator(initialHome(), initialHome(), Slot.LEFT),
            repo, CoroutineScope(Dispatchers.Unconfined), {}, retention = retention, search = search)
        val state = browser(session)
        state.load(Slot.LEFT)
        state.openSearch()
        state.onSearchQueryChange("alpha")
        val restored = browser(session)
        assertTrue(restored.searchVisible)
        assertEquals("alpha", restored.left.entries.single().name)
        val other = browser(DirectorySearch())
        assertFalse(other.searchVisible)
        assertEquals(2, other.left.entries.size)
        restored.closeSearch()
        assertEquals(2, restored.left.entries.size)
    }

    @Test
    fun `search cancels a stale large scan and refresh uses the latest query`() = runBlocking {
        val pane = PaneUiState(this)
        val many = List(5000) { dirEntry(root, "file-$it") }
        pane.setResult(initialHome(), many)
        pane.filterNames("file-1")
        pane.filterNames("file-4999")
        kotlinx.coroutines.withTimeout(4000) { while (pane.filtering) kotlinx.coroutines.yield() }
        assertEquals(many.last(), pane.entries.single())
        pane.filterNames("file-2")
        val fresh = listOf(dirEntry(root, "file-2-new"), dirEntry(root, "unrelated"))
        pane.setResult(initialHome(), fresh)
        kotlinx.coroutines.yield()
        assertEquals(fresh.first(), pane.entries.single())
        pane.setResult(initialHome(), many)
        pane.filterNames("")
        kotlinx.coroutines.yield()
        assertFalse(pane.filtering)
        assertEquals(many, pane.entries)
    }

    @Test
    fun `provider retry requires leaving CUFiles and applies only once to the original pane`() {
        val target = com.cufiles.data.TreeRecord(7, "content://sample/tree/r", "r", "Demo").location
        val actions = TreeActions()
        val request = TreeOpen(Slot.RIGHT, target, history = -1)
        actions.pending = request
        actions.startProvider(request, loc(onePath))
        assertFalse(actions.resumeProvider { loc(onePath) })
        actions.onPause()
        assertTrue(actions.resumeProvider { if (it == Slot.RIGHT) loc(onePath) else initialHome() })
        assertEquals(request.copy(providerReturned = true), actions.pending)
        actions.onPause()
        assertFalse(actions.resumeProvider { loc(onePath) })
    }

    @Test
    fun `return from provider ignores superseded requests and a pane that has moved`() {
        val target = com.cufiles.data.TreeRecord(7, "content://sample/tree/r", "r", "Demo").location
        val actions = TreeActions()
        val request = TreeOpen(Slot.LEFT, target, launchProvider = true)
        actions.pending = request
        actions.startProvider(request, target)
        actions.onPause()
        assertFalse(actions.resumeProvider { initialHome() })
        assertNull(actions.pending)
        actions.pending = request
        actions.startProvider(request, target)
        actions.onPause()
        actions.open(Slot.RIGHT, target)
        assertFalse(actions.resumeProvider { target })
        assertEquals(TreeOpen(Slot.RIGHT, target), actions.pending)
    }

    @Test
    fun `provider recovery targets the failed nested folder even when the other pane is active`() {
        val folder = com.cufiles.data.TreeRecord(7, "content://sample/tree/r", "r", "Demo").location
            .child("opaque:9", "Notes")
        val opens = mutableListOf<TreeOpen>()
        val state = BrowserState(DualPaneNavigator(initialHome(), folder, Slot.LEFT), FakeRepository(),
            CoroutineScope(Dispatchers.Unconfined), onMessage = {}, onOpenTree = { opens += it })
        val right = state.pane(Slot.RIGHT)
        right.setError(folder, FileOperationError.IoFailure(com.cufiles.data.ProviderUnavailable()))
        state.openProvider(Slot.RIGHT)
        state.openProvider(Slot.LEFT)
        right.setResult(folder, emptyList())
        state.openProvider(Slot.RIGHT)
        right.setError(folder, FileOperationError.PermissionDenied)
        state.openProvider(Slot.RIGHT)
        assertEquals(listOf(TreeOpen(Slot.RIGHT, folder, launchProvider = true)), opens)
        assertEquals(Slot.LEFT, state.activeSlot)
        assertEquals(folder, state.current(Slot.RIGHT))
    }

    // =================================================== ① 读取的原子切换

    @Test
    fun `beginLoad does not touch the loaded location or entries`() {
        // 这是「闪两次」的根因所在：读取开始时**不许**把已加载目录换成目标目录，
        // 也不许清空条目。两者一动，界面就会先闪一次。
        val repo = FakeRepository()
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        val pane = state.pane(Slot.LEFT)

        pane.beginLoad(loc(onePath))

        assertNull("还没读到任何内容，已加载目录应为 null", pane.location)
        assertTrue("应当进入读取中", pane.loading)
        assertEquals("目标目录记在 requested 上", loc(onePath), pane.requested)
        assertTrue(pane.entries.isEmpty())
    }

    @Test
    fun `entries and location flip together only when the result arrives`() {
        // 用户验收：点文件夹 → 新目录内容出现，**中间不能看到旧目录内容，也不能看到空白**。
        //
        // 用门闩把回包按住，模拟"读取要花一点时间"的那一段：这段时间里状态必须
        // **完全不动**（既不空、也不引用新目录），松开门闩后 location 与 entries 同帧翻转。
        val repo = FakeRepository(
            listing = mapOf(
                root to listOf("old-file"),
                onePath to listOf("new-a", "new-b"),
            ),
        )
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val state = newState(repo, scope)
        val pane = state.pane(Slot.LEFT)

        state.load(Slot.LEFT) // 首帧：根目录
        assertEquals(loc(root), pane.location)
        assertEquals(listOf("old-file"), pane.entries.map { it.name })
        assertFalse(pane.loading)

        // 点进 /1：把回包按住
        var release: (() -> Unit)? = null
        repo.gate = { location ->
            kotlinx.coroutines.suspendCancellableCoroutine { cont ->
                release = { cont.resumeWith(Result.success(FileResult.ok(
                    listOf(
                        FileEntry(
                            id = Paths.join(onePath, "new-a"),
                            name = "new-a",
                            path = Paths.join(onePath, "new-a"),
                            isDirectory = true,
                            size = -1,
                            lastModified = 0L,
                            hidden = false,
                        ),
                    ),
                ))) }
            }
        }
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.load(Slot.LEFT)

        // —— 读取在途：这就是"点下文件夹之后、数据回来之前"的那一帧 ——
        assertEquals("导航器已经指向新目录", loc(onePath), state.current(Slot.LEFT))
        assertEquals("★ 已加载目录仍是旧目录（不闪空、不提前切）", loc(root), state.loadedLocation(Slot.LEFT))
        assertEquals("★ 列表仍是旧内容（不闪空）", listOf("old-file"), pane.entries.map { it.name })
        assertTrue("数量不变，没有闪成 0 项", pane.entries.isNotEmpty())

        // —— 回包到达 ——
        release!!.invoke()
        assertEquals("数据到手才切目录", loc(onePath), pane.location)
        assertEquals(listOf("new-a"), pane.entries.map { it.name })
        assertFalse(pane.loading)
    }

    @Test
    fun `stale result from a slow earlier request is dropped`() {
        // 连点两个文件夹：先发的 A 后到，不能把界面拽回 A。
        val repo = FakeRepository()
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        val pane = state.pane(Slot.LEFT)

        pane.beginLoad(loc(onePath))
        pane.beginLoad(loc(twoPath)) // 用户又点进了 /1/2

        assertFalse("过期回包必须被丢弃", pane.setResult(loc(onePath), listOf(dirEntry(onePath, "x"))))
        assertNull("被丢弃的回包不许写任何状态", pane.location)
        assertTrue(pane.loading)

        assertTrue(pane.setResult(loc(twoPath), listOf(dirEntry(twoPath, "y"))))
        assertEquals(loc(twoPath), pane.location)
        assertFalse(pane.loading)
    }

    @Test
    fun `stale error is dropped as well`() {
        val repo = FakeRepository()
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        val pane = state.pane(Slot.LEFT)

        pane.beginLoad(loc(onePath))
        pane.beginLoad(loc(twoPath))
        assertFalse(pane.setError(loc(onePath), com.cufiles.data.FileOperationError.PermissionDenied))
        assertNull(pane.error)
        assertEquals(loc(twoPath), pane.requested)
    }

    // =================================================== ④ 面包屑规则

    private fun threeLevelState(): Pair<BrowserState, FakeRepository> {
        val repo = FakeRepository()
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        // 一路下到 /0/1/2/3/
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.navigateTo(Slot.LEFT, loc(twoPath))
        state.navigateTo(Slot.LEFT, loc(threePath))
        return state to repo
    }

    @Test
    fun `tapping breadcrumb keeps the full path and only moves the highlight`() {
        // 用户原话：/0/1/2/3/ 点「1」→ 高亮跳到 1，面包屑仍是 /0/1/2/3/
        val (state, _) = threeLevelState()
        val before = state.breadcrumb(Slot.LEFT)
        assertEquals(listOf("内部存储", "1", "2", "3"), before.segments.map { it.name })
        assertEquals(3, before.highlightIndex)

        // 点「1」= 显示层级里下标 1
        state.navigateFromBreadcrumb(Slot.LEFT, 1)

        // 实际位置变成 /1/ —— 列表因此会列 /1/ 的内容
        assertEquals(loc(onePath), state.current(Slot.LEFT))
        assertEquals("已加载目录跟随实际位置", loc(onePath), state.loadedLocation(Slot.LEFT))

        val after = state.breadcrumb(Slot.LEFT)
        assertEquals("★ 面包屑不截断", listOf("内部存储", "1", "2", "3"), after.segments.map { it.name })
        assertEquals("★ 高亮移到「1」", 1, after.highlightIndex)
        assertEquals("1", after.segments[after.highlightIndex].name)
        assertEquals("钉住的是完整路径", loc(threePath), state.pinnedFor(Slot.LEFT))
    }

    @Test
    fun `going up after a breadcrumb tap truncates the breadcrumb`() {
        // 接上一步：按「返回上一级」→ 面包屑变 /0/
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1) // → /1/
        state.goUp()                               // → /0/

        assertEquals(loc(root), state.current(Slot.LEFT))
        val after = state.breadcrumb(Slot.LEFT)
        assertEquals("★ 返回类操作截断面包屑", listOf("内部存储"), after.segments.map { it.name })
        assertEquals(0, after.highlightIndex)
        assertNull("钉住被取消", state.pinnedFor(Slot.LEFT))
    }

    @Test
    fun `back button truncates the breadcrumb`() {
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1) // → /1/，钉住 /0/1/2/3
        assertEquals(listOf("内部存储", "1", "2", "3"), state.breadcrumb(Slot.LEFT).segments.map { it.name })

        state.back() // 历史回退：/1/ → /1/2/3/（点击面包屑前的位置）

        assertNull("返回键也取消钉住", state.pinnedFor(Slot.LEFT))
        val after = state.breadcrumb(Slot.LEFT)
        assertEquals(loc(threePath), state.current(Slot.LEFT))
        assertEquals(listOf("内部存储", "1", "2", "3"), after.segments.map { it.name })
        assertEquals("高亮落在末段（就是当前目录）", 3, after.highlightIndex)
    }

    @Test
    fun `going up from two levels truncates to one level`() {
        // 用户原话：/0/1/2/ 点「返回上一级」→ 变 /0/1/
        val repo = FakeRepository()
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.navigateTo(Slot.LEFT, loc(twoPath))

        state.goUp()

        val after = state.breadcrumb(Slot.LEFT)
        assertEquals(loc(onePath), state.current(Slot.LEFT))
        assertEquals(listOf("内部存储", "1"), after.segments.map { it.name })
        assertEquals(1, after.highlightIndex)
    }

    @Test
    fun `entering a folder clears the pin and rebuilds from the new location`() {
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1) // → /1/，钉住 /0/1/2/3
        assertNotEquals(null, state.pinnedFor(Slot.LEFT))

        // 进入 /1/2（列表项）
        state.openEntry(Slot.LEFT, dirEntry(onePath, "2"))

        assertNull("★ 进目录取消钉住", state.pinnedFor(Slot.LEFT))
        assertEquals(loc(twoPath), state.current(Slot.LEFT))
        assertEquals(
            "面包屑从头按新目录重建",
            listOf("内部存储", "1", "2"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
    }

    @Test
    fun `entering a subdirectory of the deepest level rebuilds without pin`() {
        // 任务要求的场景：进入 c 的子目录 d → 面包屑 /a/b/c/d（无 override）
        val (state, _) = threeLevelState()
        state.openEntry(Slot.LEFT, dirEntry(threePath, "d"))

        assertNull(state.pinnedFor(Slot.LEFT))
        assertEquals(loc("$threePath/d"), state.current(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "1", "2", "3", "d"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
        assertEquals(4, state.breadcrumb(Slot.LEFT).highlightIndex)
    }

    @Test
    fun `payload navigation truncates the breadcrumb`() {
        // 路径栏提交 / 侧栏跳转都不是"点面包屑"，必须直接显示新路径。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        assertNotEquals(null, state.pinnedFor(Slot.LEFT))

        state.navigateTo(Slot.LEFT, loc("$root/Download"))

        assertNull(state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "Download"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
    }

    @Test
    fun `breadcrumb pins are per slot`() {
        // 两栏各自的钉住路径互不影响：右栏不能被左栏的 pin 污染。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1) // 左栏 → /1/，钉住 /0/1/2/3

        state.navigateTo(Slot.RIGHT, loc(twoPath)) // 右栏 → /1/2/

        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))
        assertNull("右栏没有钉住", state.pinnedFor(Slot.RIGHT))
        assertEquals(
            listOf("内部存储", "1", "2"),
            state.breadcrumb(Slot.RIGHT).segments.map { it.name },
        )
        assertEquals(
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
    }

    @Test
    fun `tapping the current deepest segment is a no-op`() {
        val (state, messages) = run {
            val repo = FakeRepository()
            val msgs = mutableListOf<String>()
            val s = newState(repo, CoroutineScope(Dispatchers.Unconfined), msgs)
            s.navigateTo(Slot.LEFT, loc(onePath))
            s.navigateTo(Slot.LEFT, loc(twoPath))
            s to msgs
        }

        // 点末段「2」= 当前所在目录：不导航、不钉住、高亮不变
        state.navigateFromBreadcrumb(Slot.LEFT, 2)

        assertEquals(loc(twoPath), state.current(Slot.LEFT))
        assertNull(state.pinnedFor(Slot.LEFT))
        assertEquals(2, state.breadcrumb(Slot.LEFT).highlightIndex)
        assertTrue("应给出「已在当前目录」提示", messages.any { "已在当前目录" in it })
    }

    @Test
    fun `out of range breadcrumb index does not navigate`() {
        val (state, messages) = run {
            val msgs = mutableListOf<String>()
            val s = newState(FakeRepository(), CoroutineScope(Dispatchers.Unconfined), msgs)
            s.navigateTo(Slot.LEFT, loc(onePath))
            s to msgs
        }
        state.navigateFromBreadcrumb(Slot.LEFT, 99)
        assertEquals(loc(onePath), state.current(Slot.LEFT))
        assertTrue(messages.isNotEmpty())
    }

    @Test
    fun `breadcrumb after a tap still lists the tapped directory`() {
        // 用户的核心诉求：点「1」之后**列表必须是 /1/ 的内容**，而面包屑还是完整路径。
        val repo = FakeRepository(
            listing = mapOf(onePath to listOf("inside-one")),
        )
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val state = BrowserState(
            navigator = DualPaneNavigator(initialHome(), initialHome(), Slot.LEFT),
            repository = repo,
            scope = scope,
            onMessage = {},
        )
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.navigateTo(Slot.LEFT, loc(twoPath))
        state.navigateTo(Slot.LEFT, loc(threePath))

        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        state.load(Slot.LEFT)

        assertEquals(listOf(onePath), repo.calls.takeLast(1))
        assertEquals(listOf("inside-one"), state.pane(Slot.LEFT).entries.map { it.name })
        assertEquals(1, state.breadcrumb(Slot.LEFT).highlightIndex)
    }

    // ======================================= ④ × 刷新：pin 必须存活（覆盖盲区）

    @Test
    fun `reload keeps the pinned breadcrumb`() {
        // 队长指出的覆盖盲区：刷新**不是**返回类操作，它只让读取键失效，
        // 不该动面包屑的钉住路径。
        //
        // 场景：在 /0/1/2/3 点面包屑「1」→ 面包屑仍显示完整路径、高亮在「1」；
        // 此时点小悬窗「刷新」→ 面包屑**必须还是**完整路径、高亮还在「1」。
        // 若这里把 pin 清掉，用户会看到"我只是刷新了一下，面包屑突然被截断了"。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))

        state.reloadBoth()

        assertEquals("★ 刷新后 pin 保留", loc(threePath), state.pinnedFor(Slot.LEFT))
        val after = state.breadcrumb(Slot.LEFT)
        assertEquals(
            "★ 刷新后面包屑仍不截断",
            listOf("内部存储", "1", "2", "3"),
            after.segments.map { it.name },
        )
        assertEquals("★ 高亮仍在被点的那一段", 1, after.highlightIndex)
        assertEquals("实际位置没变", loc(onePath), state.current(Slot.LEFT))
    }

    @Test
    fun `pane refresh keeps the pinned breadcrumb`() {
        // 下拉刷新同理：它只重读**这一栏**，是"重新列一遍同样的东西"，
        // 没有发生任何层级变化，pin 必须原样保留。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))

        state.refreshPane(Slot.LEFT)

        assertEquals("★ 下拉刷新后 pin 保留", loc(threePath), state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
        assertEquals(1, state.breadcrumb(Slot.LEFT).highlightIndex)
    }

    @Test
    fun `reload of the other pane does not disturb this panes pin`() {
        // 刷新另一栏更不该影响这一栏的 pin（两栏 pin 本就分开存）。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1)

        state.refreshPane(Slot.RIGHT)

        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
    }

    @Test
    fun `refresh does not resurrect a pin cleared by going up`() {
        // 反向保证：返回类操作已经清掉 pin 后，刷新**不能**把它"复活"。
        // （刷新只碰 refreshTick，天然不会；这条是防止将来有人为修 bug 在刷新路径里
        //   "顺手恢复 pin"，那会让用户看到面包屑在刷新后又变回未截断的样子。）
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        state.goUp() // → /0/，pin 清空
        assertNull(state.pinnedFor(Slot.LEFT))

        state.reloadBoth()

        assertNull("刷新不许复活已清掉的 pin", state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
    }

    // ============================ ④ × 切栏 / 同步：pin 的作用域边界（反向断言）

    @Test
    fun `switching panes keeps the pinned breadcrumb`() {
        // 切栏**不是**返回类操作：它只改"底栏操作作用于哪一栏"，不改任何一栏的位置。
        // 若把 pin 挂在"激活槽"这种会随切栏跑的东西上、或在切栏时误清，
        // 用户切一下就发现面包屑被截断了。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1) // 左栏 → /1/，钉住 /0/1/2/3
        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))

        state.activate(Slot.RIGHT)
        state.activate(Slot.LEFT)

        assertEquals("★ 切栏后本栏 pin 保留", loc(threePath), state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
        assertEquals(1, state.breadcrumb(Slot.LEFT).highlightIndex)
    }

    @Test
    fun `sync clears only the target panes pin`() {
        // 同步 = 把**非激活栏**整栏搬到激活栏的目录，是一次真实的位置变化，
        // 所以目标栏的 pin 必须清掉（否则它会继续显示自己之前那条更深的路径）。
        // 而**源栏没动**，它的 pin 必须原样保留 —— 这是"只清目标、不动源"的边界。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1) // 左栏 → /1/，钉住 /0/1/2/3
        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))

        state.sync() // 左栏（激活）→ 右栏

        assertEquals("源栏 pin 保留", loc(threePath), state.pinnedFor(Slot.LEFT))
        assertNull("★ 目标栏 pin 被清", state.pinnedFor(Slot.RIGHT))
        assertEquals(loc(onePath), state.current(Slot.RIGHT))
        assertEquals(
            "目标栏面包屑跟着变成新目录",
            listOf("内部存储", "1"),
            state.breadcrumb(Slot.RIGHT).segments.map { it.name },
        )
        assertEquals(
            "源栏面包屑仍不截断",
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
    }

    @Test
    fun `clicking a file does not clear the pinned breadcrumb`() {
        // 反向断言：点非目录条目会走「暂不支持打开」并 return，
        // 这条提前返回**不能**顺手把 pin 清掉 —— 用户点错一个文件不该让面包屑变样。
        val messages = mutableListOf<String>()
        val state = newState(FakeRepository(), CoroutineScope(Dispatchers.Unconfined), messages)
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.navigateTo(Slot.LEFT, loc(twoPath))
        state.navigateTo(Slot.LEFT, loc(threePath))
        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))

        val file = FileEntry(
            id = Paths.join(onePath, "note.txt"),
            name = "note.txt",
            path = Paths.join(onePath, "note.txt"),
            isDirectory = false,
            size = 3,
            lastModified = 0L,
            hidden = false,
        )
        state.openEntry(Slot.LEFT, file)
        // ⚠️ 0.1.24 t14：`openEntry` 对非目录条目改成**异步三岔**（点击时才探测），
        // 所以这里要等协程把提示写出来 —— 否则断言会看到空列表（假红）。
        val deadline = System.currentTimeMillis() + 2_000L
        while (messages.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }

        assertEquals("★ 点文件不清 pin", loc(threePath), state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
        // ⚠️ 断言从「暂不支持打开」改成**三岔后的实际语义**（0.1.24 t14 ①）：
        //
        // 改前三岔不存在，所有非目录条目一律「暂不支持打开」。
        // 现在 `note.txt` 有 `text/plain`（构造时未给 mimeType，但扩展名 .txt 命中白名单）
        // ⇒ 走 `OpenKind.TEXT` ⇒ 默认 `onOpenInEditor` 说「编辑器尚未接入」。
        //
        // **本用例真正要守的仍是"点文件不清 pin"**（上面那条），这里只顺带确认
        // **三岔确实给出了一个可见的答复**（不是静默）。
        assertTrue(
            "三岔必须给出可见答复（不是静默）。实际 messages=$messages",
            messages.isNotEmpty(),
        )
    }

    @Test
    fun `load does not clear the pinned breadcrumb`() {
        // 反向断言：`load()` 是最频繁的路径（首次进入、导航、排序/过滤变化都会触发）。
        // 它只读数据，绝不能碰 pin —— 否则任何一次重读都会把面包屑打成截断态。
        val (state, _) = threeLevelState()
        state.navigateFromBreadcrumb(Slot.LEFT, 1)
        assertEquals(loc(threePath), state.pinnedFor(Slot.LEFT))

        state.load(Slot.LEFT)

        assertEquals("★ load 不清 pin", loc(threePath), state.pinnedFor(Slot.LEFT))
        assertEquals(
            listOf("内部存储", "1", "2", "3"),
            state.breadcrumb(Slot.LEFT).segments.map { it.name },
        )
        assertEquals(1, state.breadcrumb(Slot.LEFT).highlightIndex)
    }

    // =========================================== 1.7.0 ③ 立刻进入 + 渐进加载

    /**
     * 用户第 ③ 条「**点击文件夹立刻进入**」在状态机上的落点。
     *
     * 点下文件夹的那一帧，**不管数据回来没有**，`expected` 必须立刻是目标目录 ——
     * 界面的 `AnimatedContent` 就挂在它上面（`BrowserPane.visualLocation`），
     * 于是 180ms 推入在点击当帧开始，而不是等 `list()`。
     */
    @Test
    fun `opening a folder registers the visual target immediately`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("sub")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT) // 先把根目录读出来
        val pane = state.pane(Slot.LEFT)
        assertEquals(loc(root), pane.location)
        assertNull("稳态下没有未决的视觉目标", pane.expected)

        // 拦住回包，模拟"读取要花一点时间"
        repo.gate = { kotlinx.coroutines.awaitCancellation() }
        state.openEntry(Slot.LEFT, dirEntry(root, "sub"))

        assertEquals("★ 导航目标已更新", loc("$root/sub"), state.current(Slot.LEFT))
        assertEquals("★★ 视觉目标当帧就是新目录（不等 I/O）", loc("$root/sub"), pane.expected)
        assertEquals("已加载目录仍是旧的（内容不提前换）", loc(root), pane.location)
    }

    /**
     * 「**进入后加载完成就完成**」：数据到达时 `expected` 必须清掉，
     * 否则界面会永远认为"这一页还没加载完"，一直画骨架。
     */
    @Test
    fun `expected clears as soon as the result arrives`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("sub"), "$root/sub" to listOf("a")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)

        state.openEntry(Slot.LEFT, dirEntry(root, "sub"))
        state.load(Slot.LEFT)

        assertNull("★★ 加载完成 ⇒ 视觉目标归位", pane.expected)
        assertEquals(loc("$root/sub"), pane.location)
        assertEquals(listOf("a"), pane.entries.map { it.name })
    }

    /**
     * 拒绝的导航不能留下一个"永远等不到数据"的骨架页。
     *
     * `DualPaneNavigator.navigateTo` 在"目标 == 当前"时返回 `false` 且不改状态；
     * 此时必须把可能残留的视觉目标撤掉。
     */
    @Test
    fun `a rejected navigation clears the visual target`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("sub")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)
        // 先手工登记一个视觉目标，模拟"上一次点击留下的未决目标"。
        pane.expect(loc("$root/nonexistent"))

        // 点当前目录自己：导航器拒绝。
        state.openEntry(Slot.LEFT, dirEntry(root, ""))

        assertNull("拒绝之后不许留着未决目标", pane.expected)
    }

    /**
     * 「**加载出文件时间就立刻显示**」：`setProgressiveResult` 与 `setResult`
     * 走同一条原子翻转，因此条目一到就能显示，不需要等"大小都算完"。
     */
    @Test
    fun `progressive result shows entries right away`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("a", "b")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)

        // 真实链路里 `load()` 会先 `beginLoad(target)`（登记 requested），
        // 这里手工走同一段，因为要控制"结果什么时候到"。
        pane.expect(loc("$root/sub"))
        pane.beginLoad(loc("$root/sub"))
        val accepted = pane.setProgressiveResult(loc("$root/sub"), listOf(dirEntry("$root/sub", "x")))

        assertTrue("结果应被采纳", accepted)
        assertEquals("条目立刻可见", listOf("x"), pane.entries.map { it.name })
        assertEquals("目录与条目同帧翻转", loc("$root/sub"), pane.location)
        assertNull("转场目标归位", pane.expected)
    }

    /**
     * 「**大小可以等加载出来后再加上**」：条目的 `size` 不影响它能不能先显示。
     *
     * 目录在 `FileEntry.size` 里固定是 `-1`（见 `FileEntry` 的文档），而列表必须先
     * 把它画出来 —— 大小是后面由 `DirectorySizeCache` 异步填的。
     */
    @Test
    fun `directories with unknown size still show up immediately`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("folder")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)

        assertEquals(1, pane.entries.size)
        val entry = pane.entries.first()
        assertTrue(entry.isDirectory)
        assertEquals("目录的大小是占位 -1", -1L, entry.size)
    }

    /**
     * **上一页的内容快照**：转场期间 `AnimatedContent` 还要画正在离开的那一页，
     * 而 `entries` 已经翻成新目录的了 —— 没有快照，旧页会在滑出的 180ms 里变空。
     */
    @Test
    fun `previous page keeps its entries during the transition`() {
        val repo = FakeRepository(
            listing = mapOf(root to listOf("old-file"), "$root/next" to listOf("new-file")),
        )
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)
        assertEquals(listOf("old-file"), pane.entries.map { it.name })

        state.navigateTo(Slot.LEFT, loc("$root/next"))
        pane.beginLoad(loc("$root/next"))
        // 数据还没到：这一页还没有内容（⇒ 界面画骨架），而上一页仍是 root 的内容。
        assertNull("新页在数据到达前没有内容", pane.entriesFor(loc("$root/next")))
        assertEquals("★ 旧页在数据到达前必须仍能画出来", listOf("old-file"), pane.entriesFor(loc(root))?.map { it.name })

        assertTrue(pane.setProgressiveResult(loc("$root/next"), listOf(dirEntry("$root/next", "new-file"))))

        assertEquals("当前页内容是新的", listOf("new-file"), pane.entriesFor(loc("$root/next"))?.map { it.name })
        assertEquals(
            "★★ 旧页仍拿得到自己的内容（转场期间不会变空）",
            listOf("old-file"),
            pane.entriesFor(loc(root))?.map { it.name },
        )
    }

    /** 没见过的目录 ⇒ `entriesFor` 返回 `null` ⇒ 界面画骨架（不是画别人的内容）。 */
    @Test
    fun `unknown page has no entries so the pane shows the skeleton`() {
        val repo = FakeRepository()
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        val pane = state.pane(Slot.LEFT)
        assertNull("★ 没加载过的目录不许借用别人的条目", pane.entriesFor(loc("/nowhere")))
    }

    /** 同目录重读（刷新 / 改排序）不该产生"上一页" —— 那是纯内存浪费。 */
    @Test
    fun `refreshing the same directory does not create a previous page`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("a")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)
        assertNull(pane.previousLocation)

        state.load(Slot.LEFT) // 同目录重读
        assertNull("★ 同目录重读不该留快照", pane.previousLocation)
    }

    // =========================================== 0.1.60：快速连续点击稳定性

    @Test
    fun `repeated tap on the same folder keeps the pending visual target`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("sub"), "$root/sub" to emptyList()))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)

        state.openEntry(Slot.LEFT, dirEntry(root, "sub"))
        assertEquals(loc("$root/sub"), pane.expected)

        // 连点第二下：仍落在正在滑出的旧页面同一行上，导航器返回 false。
        state.openEntry(Slot.LEFT, dirEntry(root, "sub"))

        assertEquals(
            "重复点击同一文件夹不得清掉未决目标（否则画面会弹回旧目录再前进一次）",
            loc("$root/sub"),
            pane.expected,
        )
        assertEquals("导航位置仍是目标目录", loc("$root/sub"), state.current(Slot.LEFT))
        assertEquals("已加载目录仍是旧目录（数据尚未回来）", loc(root), pane.location)
    }

    @Test
    fun `a result for an older target is dropped while a newer visual target is pending`() {
        val pane = PaneUiState()
        pane.beginLoad(loc("$root/a"))
        // 用户紧接着点了另一个目录：expected 已指向 b，但 b 的 beginLoad 还没跑。
        pane.expect(loc("$root/b"))

        val accepted = pane.setResult(loc("$root/a"), listOf(dirEntry("$root/a", "old")))

        assertFalse("旧目标回包必须被丢弃，不能把视觉目标拽回 a", accepted)
        assertEquals("未决视觉目标仍是 b", loc("$root/b"), pane.expected)
        assertNull("旧目录内容不得落地", pane.location)
    }

    @Test
    fun `starting a new load cancels the previous in-flight load for the same slot`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("sub"), onePath to emptyList()))
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val state = newState(repo, scope)
        var firstCancelled = false
        var calls = 0
        repo.gate = {
            calls += 1
            if (calls == 1) {
                try {
                    awaitCancellation()
                } finally {
                    firstCancelled = true
                }
            } else {
                FileResult.ok(emptyList())
            }
        }

        state.load(Slot.LEFT)
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.load(Slot.LEFT)

        assertTrue("新读取必须取消同一栏仍在进行的旧读取", firstCancelled)
        assertEquals("旧读取不得继续占着通道", loc(onePath), state.pane(Slot.LEFT).location)
    }


    @Test
    fun `rapid consecutive navigation keeps content snapshots for every exiting page`() {
        val repo = FakeRepository(
            listing = mapOf(
                root to listOf("a-file"),
                onePath to listOf("b-file"),
                twoPath to listOf("c-file"),
            ),
        )
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        val pane = state.pane(Slot.LEFT)

        // A → B → C 连续进入：第二次切换发生在第一次转场还没结束时。
        state.navigateTo(Slot.LEFT, loc(onePath))
        state.load(Slot.LEFT)
        state.navigateTo(Slot.LEFT, loc(twoPath))
        state.load(Slot.LEFT)

        assertEquals(listOf("c-file"), pane.entries.map { it.name })
        assertEquals(
            "更早滑出的 A 页在连点后仍必须拿得到自己的内容（不能塌成骨架）",
            listOf("a-file"),
            pane.entriesFor(loc(root))?.map { it.name },
        )
        assertEquals(
            "上一页 B 同样保持内容快照",
            listOf("b-file"),
            pane.entriesFor(loc(onePath))?.map { it.name },
        )
    }

    // =========================================== 0.1.65：失败/挂起目录必须结算

    /**
     * 0.1.65 用户第 1/5 条：仓库抛异常时 `pane.loading` 不能永远卡在 true。
     * 改前 `load()` 协程没有 try/catch，一次异常就让该栏永久显示「正在加载…」。
     */
    @Test
    fun `a repository exception settles loading and surfaces an error`() {
        val repo = FakeRepository()
        repo.gate = { throw IllegalStateException("boom") }
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))

        state.load(Slot.LEFT)

        val pane = state.pane(Slot.LEFT)
        assertFalse("异常后必须退出 loading（否则界面永远转圈）", pane.loading)
        assertTrue("异常必须落成 IoFailure", pane.error is FileOperationError.IoFailure)
        assertEquals("请求目标仍被记录", loc(root), pane.requested)
    }

    /**
     * 0.1.65 用户第 5 条：一直不返回的目录读取必须超时结算，而不是无限转圈。
     */
    @Test
    fun `a hanging directory read times out and leaves the loading state`() = runBlocking {
        val repo = FakeRepository()
        repo.gate = { awaitCancellation() }
        val state = BrowserState(
            navigator = DualPaneNavigator(initialHome(), initialHome(), Slot.LEFT),
            repository = repo,
            scope = this,
            onMessage = {},
            loadTimeoutMs = 120L,
        )

        state.load(Slot.LEFT)
        delay(260L)

        val pane = state.pane(Slot.LEFT)
        assertFalse("超时后必须退出 loading", pane.loading)
        val failure = pane.error
        assertTrue("超时必须落成 IoFailure", failure is FileOperationError.IoFailure)
        assertTrue(
            "错误文案应说明读取超时，实际=${failure?.userMessage()}",
            failure?.userMessage()?.contains("超时") == true,
        )
    }

    /**
     * 0.1.66：仓库/通道内部抛出的 `CancellationException`（例如命令取消）在调用方
     * 仍存活时必须落成一次失败结算，而不是让 load 协程静默结束、loading 永久转圈。
     */
    @Test
    fun `an internal cancellation exception settles loading when the caller is alive`() {
        val repo = FakeRepository()
        repo.gate = { throw kotlinx.coroutines.CancellationException("internal cancel") }
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))

        state.load(Slot.LEFT)

        val pane = state.pane(Slot.LEFT)
        assertFalse("内部取消后必须退出 loading（否则界面永远转圈）", pane.loading)
        assertTrue("内部取消必须落成 IoFailure", pane.error is FileOperationError.IoFailure)
    }

    /**
     * 下拉刷新同样要有异常兜底：刷新圆环（refreshingSlots）必须收起、错误态要落地。
     */
    @Test
    fun `a refresh exception stops the indicator and writes the error`() {
        val repo = FakeRepository(listing = mapOf(root to listOf("a")))
        val state = newState(repo, CoroutineScope(Dispatchers.Unconfined))
        state.load(Slot.LEFT)
        repo.gate = { throw IllegalStateException("refresh boom") }

        state.refreshPane(Slot.LEFT)

        assertFalse("刷新失败后不能让刷新圆环一直转", state.isRefreshing(Slot.LEFT))
        assertFalse("刷新失败后不能保留 loading", state.pane(Slot.LEFT).loading)
        assertTrue(
            "刷新异常必须落成错误态",
            state.pane(Slot.LEFT).error is FileOperationError.IoFailure,
        )
    }

}
