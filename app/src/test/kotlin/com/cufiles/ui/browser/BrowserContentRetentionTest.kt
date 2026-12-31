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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **进入设置再退出后不要重新刷新主界面文件**（1.7.1 用户第 ⑤ 条）。
 *
 * ## 用户原话
 *
 * > 「进入设置然后退出后**不要重新刷新主界面文件**」
 *
 * ## 根因（本测试钉的就是它）
 *
 * `BrowserScreen` 在 `AppNavHost` 的 `AnimatedContent` 里是**按路由整块回收**的；
 * 返回时重建：
 *
 * ```
 * rememberDefaultRepository(shizukuEpoch)   → 新仓库对象
 * remember(activeRepository) { BrowserState }→ 新 BrowserState（两栏 PaneUiState 全空）
 * LaunchedEffect(loadKey, activeRepository)  → key 变了 ⇒ 真的发一次 list()
 * ```
 *
 * 用户看到的是「返回 → 列表空一下 → 重新填上」。1.4.0 已经把 `DualPaneNavigator`
 * 提到导航层（目录保住了），1.5.0 把侧栏展开态也提了上去 —— 但**列表数据**仍在页面里。
 *
 * 修法：把「已加载内容」留在进程级保留区（`BrowserContentRetention`），
 * **口径一致就接管**、不发 `list()`。
 *
 * ## 这个测试怎么模拟"进设置再返回"
 *
 * 同一个假仓库、同一个导航器，**新建第二个 `BrowserState`**（= 页面重建）。
 * 断言：
 * 1. 第二个实例**一次 `list()` 都不发**；
 * 2. 它在**构造期**就已经有内容（`location` + `entries` 同帧到位）——
 *    否则返回后的第一帧仍会空一下；
 * 3. 任何"用户明确要求重读"的动作（下拉刷新 / 小悬窗刷新）会让保留区失效。
 */
class BrowserContentRetentionTest {

    private val root = "/storage/emulated/0"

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

    /** 只记调用次数、内容按路径写死的假仓库（带可调的口径签名）。 */
    private open class FakeRepository(
        private val listing: Map<String, List<String>> = emptyMap(),
        private val signature: String = "fake",
    ) : FileRepository {
        val calls = mutableListOf<String>()

        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> {
            val path = (location as? FileLocation.LocalPath)?.path.orEmpty()
            calls += path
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

        override fun contentSignature(): String = signature
    }

    private fun newState(
        repository: FileRepository,
        retention: BrowserContentRetention?,
        navigator: DualPaneNavigator = DualPaneNavigator(loc(root), loc(root), Slot.LEFT),
    ): BrowserState = BrowserState(
        navigator = navigator,
        repository = repository,
        scope = CoroutineScope(Dispatchers.Unconfined),
        onMessage = {},
        retention = retention,
    )

    // ------------------------------------------------------------ 核心：返回不重读

    @Test
    fun `creation replaces retained snapshots of both panes displaying the same directory`() {
        val listing = mutableMapOf(root to listOf("existing"))
        val repo = FakeRepository(listing)
        val retention = BrowserContentRetention()
        val state = newState(repo, retention)
        Slot.entries.forEach(state::load)
        listing[root] = listOf("existing", "new")
        state.createEntry("new", directory = true)
        val restored = newState(repo, retention)
        for (slot in Slot.entries) {
            assertEquals(listing[root], state.pane(slot).entries.map { it.name })
            assertEquals(listing[root], restored.pane(slot).entries.map { it.name })
        }
        assertEquals("new", state.pendingCreated(Slot.LEFT, loc(root)))
        assertNull(state.pendingCreated(Slot.RIGHT, loc(root)))
    }

    @Test
    fun `foreground refresh sees external changes once per pane and retains valid selections`() {
        val items = mutableMapOf(root to listOf("kept", "gone"), "/other" to listOf("old"))
        val repo = FakeRepository(items)
        val state = newState(repo, BrowserContentRetention(), DualPaneNavigator(loc(root), loc("/other"), Slot.LEFT))
        Slot.entries.forEach(state::load)
        state.pane(Slot.LEFT).entries.forEach { state.pane(Slot.LEFT).toggleSelection(it.id) }
        items[root] = listOf("kept", "fresh")
        items["/other"] = listOf("different")
        repo.calls.clear()
        state.onForeground()
        assertEquals(listOf(root, "/other").sorted(), repo.calls.sorted())
        assertEquals(listOf("kept"), state.selectedEntries(Slot.LEFT).map { it.name })
        assertEquals(items[root], state.pane(Slot.LEFT).entries.map { it.name })
        assertEquals(items["/other"], state.pane(Slot.RIGHT).entries.map { it.name })
    }

    @Test
    fun `returning from settings does not list again`() {
        val retention = BrowserContentRetention()
        val repo = FakeRepository(mapOf(root to listOf("DCIM", "Download")))

        // 第一次进浏览器：读一次。
        val first = newState(repo, retention)
        first.load(Slot.LEFT)
        first.load(Slot.RIGHT)
        assertEquals("首帧两栏各读一次", listOf(root, root), repo.calls)
        assertEquals(2, first.pane(Slot.LEFT).entries.size)

        // 「进设置 → 返回」：页面整块重建 ⇒ BrowserState 是新实例，导航器同一份。
        val navigator = DualPaneNavigator(loc(root), loc(root), Slot.LEFT)
        first.let { /* 第一个实例作废 */ }
        val rebuilt = newState(repo, retention, navigator)

        assertEquals(
            "★★ 构造期就已经接管，不发任何 list()",
            listOf(root, root),
            repo.calls,
        )
        assertEquals(
            "★★ 第一帧就有内容（不是空一下再填）",
            listOf("DCIM", "Download"),
            rebuilt.pane(Slot.LEFT).entries.map { it.name },
        )
        assertEquals("已加载目录与内容同帧到位", loc(root), rebuilt.pane(Slot.LEFT).location)
        assertFalse(rebuilt.pane(Slot.LEFT).loading)
        assertNull(rebuilt.pane(Slot.LEFT).error)
        assertEquals("转场目标已归位（不会留一个永远等数据的骨架页）", null, rebuilt.pane(Slot.LEFT).expected)

        // 随后的 LaunchedEffect(loadKey) 仍会调 load() —— 它必须命中保留区。
        rebuilt.load(Slot.LEFT)
        assertEquals("★ load() 也必须命中保留区，不再发 list()", listOf(root, root), repo.calls)
    }

    @Test
    fun `without a retention store the rebuilt state reads as before`() {
        // 反向断言：默认（`retention = null`）语义与 1.7.0 **逐字一致** ——
        // 单测 / @Preview / 其他宿主不会因为这条改动而改变行为。
        val repo = FakeRepository(mapOf(root to listOf("a")))
        val first = newState(repo, retention = null)
        first.load(Slot.LEFT)
        val rebuilt = newState(repo, retention = null)
        rebuilt.load(Slot.LEFT)
        assertEquals("没有保留区 ⇒ 两次都读", 2, repo.calls.size)
    }

    // ------------------------------------------------------------ 口径不一致就不接管

    /**
     * **通道口径变了 ⇒ 不接管**。
     *
     * 用户在设置页里可能换了授权通道 / 拨了「仅使用 Root」。那时旧列表是**另一条
     * 通道**读出来的（`Android/data` 在原生下读不到、在 Root 下读得到），
     * 绝不能当成新口径的答案。
     */
    @Test
    fun `a different channel signature is not adopted`() {
        val retention = BrowserContentRetention()
        val nativeRepo = FakeRepository(mapOf(root to listOf("only-native")), signature = "hybrid|rootOnly=false")
        val rootRepo = FakeRepository(mapOf(root to listOf("native", "android-data")), signature = "hybrid|rootOnly=true")

        val first = newState(nativeRepo, retention)
        first.load(Slot.LEFT)
        assertEquals(1, nativeRepo.calls.size)

        // 用户在设置里拨了「仅使用 Root」⇒ 仓库签名变了。
        val rebuilt = newState(rootRepo, retention, DualPaneNavigator(loc(root), loc(root), Slot.LEFT))
        assertEquals("签名不同 ⇒ 构造期不接管", 0, rebuilt.pane(Slot.LEFT).location?.let { 1 } ?: 0)

        rebuilt.load(Slot.LEFT)
        assertEquals("★ 必须重读一次（新口径的真实答案）", 1, rootRepo.calls.size)
        assertEquals(listOf("native", "android-data"), rebuilt.pane(Slot.LEFT).entries.map { it.name })
    }

    /** 换了目录 / 换了排序 / 换了过滤 ⇒ 都不是"同一个问题的答案"。 */
    @Test
    fun `a different location or list preference is not adopted`() {
        val retention = BrowserContentRetention()
        val repo = FakeRepository(
            mapOf(root to listOf("a"), "$root/1" to listOf("b")),
        )
        val first = newState(repo, retention)
        first.load(Slot.LEFT)

        // 换目录（导航器不同）
        val moved = newState(
            repo,
            retention,
            DualPaneNavigator(loc(root), loc("$root/1"), Slot.LEFT),
        )
        moved.load(Slot.RIGHT)
        assertEquals("目录不同 ⇒ 不接管", 1, moved.pane(Slot.RIGHT).entries.size)
        assertEquals("$root/1", moved.pane(Slot.RIGHT).location?.let { (it as FileLocation.LocalPath).path })

        // 换排序（同一实例内直接算 key）
        val sorted = newState(repo, retention, DualPaneNavigator(loc(root), loc(root), Slot.LEFT))
        sorted.applySort(com.cufiles.data.SortField.SIZE)
        sorted.load(Slot.LEFT)
        assertTrue("排序不同 ⇒ 不接管（会重读）", repo.calls.size >= 3)
    }

    // ------------------------------------------------------------ 用户要求重读时必须失效

    @Test
    fun `pull to refresh invalidates the retained page`() {
        val retention = BrowserContentRetention()
        val repo = FakeRepository(mapOf(root to listOf("a")))
        val state = newState(repo, retention)
        state.load(Slot.LEFT)
        assertTrue(retention.has(Slot.LEFT))

        state.refreshPane(Slot.LEFT)
        assertFalse("★ 下拉刷新是『用户明确要求重读』⇒ 保留区必须失效", retention.has(Slot.LEFT))
        assertEquals("刷新真的发了 list()", 2, repo.calls.size)
    }

    @Test
    fun `refresh both invalidates everything`() {
        val retention = BrowserContentRetention()
        val repo = FakeRepository(mapOf(root to listOf("a")))
        val state = newState(repo, retention)
        state.load(Slot.LEFT)
        assertTrue(retention.has(Slot.LEFT))

        state.refreshBoth()
        assertFalse(retention.has(Slot.LEFT))
        assertFalse(retention.has(Slot.RIGHT))
    }

    @Test
    fun `reload both invalidates everything`() {
        // `reloadBoth()` 是"授权状态变化 / 小悬窗刷新"的入口；
        // 不失效的话，页面重建后会拿旧口径的列表当答案（= 刷新了但看起来没刷）。
        val retention = BrowserContentRetention()
        val repo = FakeRepository(mapOf(root to listOf("a")))
        val state = newState(repo, retention)
        state.load(Slot.LEFT)
        assertTrue(retention.has(Slot.LEFT))
        state.reloadBoth()
        assertFalse(retention.has(Slot.LEFT))
    }

    // ------------------------------------------------------------ 失败也保留

    /**
     * **失败也保留**：返回时不该因为"上一次就是权限错误"就重试一遍 & 再闪一次错误态。
     *
     * 真正想重试的入口是下拉刷新 —— 它会 `invalidate`（见上面那条）。
     */
    @Test
    fun `an error state is retained too`() {
        val retention = BrowserContentRetention()
        val repo = object : FakeRepository(emptyMap()) {
            override suspend fun list(
                location: FileLocation,
                sort: SortOrder,
                filter: ListFilter,
            ): FileResult<List<FileEntry>> = FileResult.fail(FileOperationError.PermissionDenied)
        }
        val first = newState(repo, retention)
        first.load(Slot.LEFT)
        assertEquals(FileOperationError.PermissionDenied, first.pane(Slot.LEFT).error)

        val rebuilt = newState(repo, retention, DualPaneNavigator(loc(root), loc(root), Slot.LEFT))
        assertEquals(
            "★ 错误态也要接管（否则返回会再闪一次错误）",
            FileOperationError.PermissionDenied,
            rebuilt.pane(Slot.LEFT).error,
        )
    }

    // ------------------------------------------------------------ 保留区本身

    @Test
    fun `the key covers slot channel location sort and filter`() {
        val store = BrowserContentRetention()
        val key = BrowserContentRetention.Key(
            slot = Slot.LEFT,
            channel = "hybrid",
            location = loc(root),
            sortOrder = SortOrder.DEFAULT,
            filter = ListFilter.DEFAULT,
        )
        store.store(key, listOf(dirEntry(root, "a")), null)
        assertTrue(store.peek(key) != null)
        assertNull("槽位不同 ⇒ 不匹配", store.peek(key.copy(slot = Slot.RIGHT)))
        assertNull("口径不同 ⇒ 不匹配", store.peek(key.copy(channel = "rootOnly")))
        assertNull("目录不同 ⇒ 不匹配", store.peek(key.copy(location = loc("$root/1"))))
        assertNull("排序不同 ⇒ 不匹配", store.peek(key.copy(sortOrder = SortOrder(field = com.cufiles.data.SortField.SIZE))))
    }

    @Test
    fun `list preferences survive a rebuild`() {
        // 返回后排序不该被打回默认 —— 否则 UI 显示"按名称"，而列表是按上次的排序读的。
        val retention = BrowserContentRetention()
        val repo = FakeRepository(mapOf(root to listOf("a")))
        val first = newState(repo, retention)
        first.applySort(com.cufiles.data.SortField.SIZE)
        first.load(Slot.LEFT)

        val rebuilt = newState(repo, retention, DualPaneNavigator(loc(root), loc(root), Slot.LEFT))
        assertEquals(
            "★ 排序偏好必须跟内容一起保留",
            com.cufiles.data.SortField.SIZE,
            rebuilt.sortOrder.field,
        )
    }

    @Test
    fun `shared store is a process singleton`() {
        assertTrue(BrowserContentRetention.shared === BrowserContentRetention.shared)
    }
}
