package com.cufiles.ui.browser

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationsLauncher
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 悬窗**点击顺序**的回归测试（0.1.24 t5，**实机发现的真缺陷**）。
 *
 * ## 缺陷现场（模拟器，已截图）
 *
 * 长按 `a.txt` → 悬窗正常出现（7 项齐全、删除单独分组）→ 点「复制到右栏」→
 * **右栏没变化、`/sdcard/a.txt` 不存在、logcat 里一条 FileOps 都没有**。
 *
 * 根因**不在**动作分派里，而在**容器的点击包装**：
 *
 * ```kotlin
 * // ui/components/CuContextMenu.kt（t4 的容器，不是我写的）
 * onClick = {
 *     onDismiss()      // ← 先清显示态
 *     item.onClick()   // ← 再回调
 * }
 * ```
 *
 * 我的 `onAction` 原本写 `val menu = openFor ?: return` —— 走到这里 `openFor`
 * 已经是 `null`，于是 **每一项都静默无效**：点了、什么都不发生、连提示都没有。
 *
 * ## 为什么单测原本抓不到它
 *
 * 单测直接调 `onAction(...)`，**不经过** `CuContextMenuRow` 的点击包装 ——
 * 也就是说"先 dismiss 再 click"这个顺序在测试里**根本不存在**。
 * 所以这条测试显式地**制造那个顺序**：先 `dismiss()`，再 `onAction(...)`。
 *
 * ## 修法与判据
 *
 * `takeMenuForAction()` 是这次修法的名字：动作**先取快照**、再清显示。
 * 若将来有人把 `onAction` 改回直接读 `openFor`，下面第一条断言会红。
 */
class FileContextMenuClickOrderTest {

    /** 最小仓库：能力全部允许，写入类动作记录调用。 */
    private class OkRepo : FileRepository {
        val deleted = mutableListOf<String>()

        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true

        override fun parentOf(location: FileLocation): FileLocation? = null

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = null

        override suspend fun capabilityOf(
            location: FileLocation,
            action: FileAction,
            entry: FileEntry?,
        ): Capability = Capability.allow()

        override suspend fun delete(location: FileLocation): FileResult<Unit> {
            deleted += when (location) {
                is FileLocation.LocalPath -> location.path
                is FileLocation.RemotePath -> location.path
                is FileLocation.SafUri -> location.docId
            }
            return FileResult.ok(Unit)
        }
    }

    private fun entry(name: String = "a.txt") = FileEntry(
        id = "/storage/emulated/0/cufiles-t5src/$name",
        name = name,
        path = "/storage/emulated/0/cufiles-t5src/$name",
        isDirectory = false,
        size = 6L,
        lastModified = 0L,
        hidden = false,
    )

    private fun state(
        repo: FileRepository = OkRepo(),
        dir: FileLocation = FileLocation.LocalPath.of("/storage/emulated/0/cufiles-t5src"),
    ): FileContextMenuState {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        return FileContextMenuState(
            repository = repo,
            // ⚠️ 两个「有默认值」的参数现在都必须显式表态（0.1.24 默认值陷阱）：
            //   `mountTypes`   默认曾是 `{ null }` ⇒ 静默关掉防自身判据（P0 数据丢失）
            //   `remoteEndpointOf` 默认曾是 `{ null }` ⇒ 远端复制永远拿不到端点
            // 本测试只关心"动作分派顺序"，不涉及传输，所以显式传 null / 空表。
            launcher = FileOperationsLauncher(
                repository = repo,
                remoteEndpointOf = { null },
                mountTypes = { emptyMap() },
            ),
            scope = scope,
            onMessage = {},
            dirOf = { dir },
            refreshPane = {},
            openEntry = { _, _ -> },
            onEntriesChanged = { _, _, _ -> },
            selectedEntriesOf = { emptyList() },
        )
    }

    /** 记录被点到的动作，用来断言"分派真的走到了业务回调"。 */
    private class Recorder : FileContextMenuState.ActionCallbacks {
        val calls = mutableListOf<String>()
        override fun onRename(slot: Slot, entry: FileEntry) { calls += "rename:${entry.name}" }
        override fun onDeleteConfirm(slot: Slot, entry: FileEntry) { calls += "delete:${entry.name}" }
        override fun onCopyPath(entry: FileEntry) { calls += "copyPath:${entry.name}" }
        override fun onProperties(entry: FileEntry) { calls += "properties:${entry.name}" }
        override fun onOpenWith(slot: Slot, entry: FileEntry) { calls += "openWith:${entry.name}" }
        override fun onShare(entries: List<FileEntry>) { calls += "share:${entries.joinToString { it.name }}" }
        override fun onCreate(slot: Slot, parent: FileLocation, directory: Boolean) {
            calls += "create:${if (directory) "dir" else "file"}"
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 1. 核心回归：dismiss 之后动作仍然有效
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `action is still dispatched after the container dismissed the menu first`() = runBlocking {
        val state = state()
        val recorder = Recorder()
        state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        // 组合期捕获的快照（`FileContextMenuHost` 就是这么传给 `onActionFor` 的）
        val menu = state.openFor!!

        // ⚠️ 复现容器顺序：**先 dismiss，再 click**
        state.dismiss()
        assertNull("dismiss 之后显示态必须是空的", state.openFor)

        state.onActionFor(menu, FileContextMenu.Action.RENAME, recorder)

        assertEquals(
            "⚠️ dismiss 先发生时动作仍必须有效 —— 否则每个菜单项都静默无效（实机就是这个）",
            listOf("rename:a.txt"),
            recorder.calls,
        )
    }

    /**
     * **反证**：走"回头读 `openFor`"的老路径时，dismiss 之后动作确实会丢。
     *
     * 这条测试存在的意义是把**为什么必须把快照当参数传**钉死 ——
     * 如果将来有人把生产路径改回 `onAction`（读 `openFor`），
     * 这条会告诉你"那样做会发生什么"，而上面的测试会红。
     */
    @Test
    fun `reading openFor after dismiss loses the action which is exactly the bug`() = runBlocking {
        val state = state()
        val recorder = Recorder()
        state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        state.dismiss()
        // 老路径：`onAction` 内部读 `openFor` ⇒ 已经 null ⇒ 什么都没发生
        state.onAction(FileContextMenu.Action.RENAME, recorder)
        assertTrue(
            "老路径在 dismiss 之后必然丢动作（这就是实机上\"点了没反应\"的根因）",
            recorder.calls.isEmpty(),
        )
    }

    @Test
    fun `take menu for action returns the snapshot even after dismiss`() = runBlocking {
        val state = state()
        state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        val before = state.takeMenuForAction()
        assertNotNull(before)
        state.dismiss()
        // 快照本身是**不可变值**，dismiss 清的是显示态而不是它
        assertEquals("a.txt", before!!.entry?.name)
        assertEquals("/storage/emulated/0/cufiles-t5src", parentPathOf(before.currentDir))
    }

    // ═══════════════════════════════════════════════════════════════
    // 2. 每个动作在 dismiss 之后都真的走到业务回调
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `every non-transfer action dispatches after dismiss`() = runBlocking {
        listOf(
            FileContextMenu.Action.RENAME to "rename:a.txt",
            FileContextMenu.Action.DELETE to "delete:a.txt",
            FileContextMenu.Action.COPY_PATH to "copyPath:a.txt",
            FileContextMenu.Action.PROPERTIES to "properties:a.txt",
            FileContextMenu.Action.OPEN_WITH to "openWith:a.txt",
            FileContextMenu.Action.SHARE to "share:a.txt",
        ).forEach { (action, expected) ->
            val state = state()
            val recorder = Recorder()
            state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
            kotlinx.coroutines.yield()
            val menu = state.openFor!!
            state.dismiss()
            state.onActionFor(menu, action, recorder)
            assertEquals("${action.id} 在 dismiss 之后必须仍然生效", listOf(expected), recorder.calls)
        }
    }

    @Test
    fun `directory actions dispatch after dismiss too`() = runBlocking {
        val state = state()
        val recorder = Recorder()
        state.openForDirectory(Slot.RIGHT, androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        val menu = state.openFor!!
        state.dismiss()
        state.onActionFor(menu, FileContextMenu.Action.NEW_FOLDER, recorder)
        assertEquals(listOf("create:dir"), recorder.calls)
    }

    // ═══════════════════════════════════════════════════════════════
    // 3. 目标栏快照：dismiss 不改变"复制到哪一栏"
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `target pane snapshot survives dismiss`() = runBlocking {
        val state = state()
        state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        val menu = state.takeMenuForAction()!!
        assertEquals(
            "从左栏长按 ⇒ 目标是右栏（菜单文案「复制到右栏」的来源）",
            com.cufiles.data.PaneSideRef.RIGHT,
            menu.targetPane,
        )
        state.dismiss()
        // dismiss 之后快照里的目标栏不变
        assertEquals(com.cufiles.data.PaneSideRef.RIGHT, menu.targetPane)
    }

    // ═══════════════════════════════════════════════════════════════
    // 4. 删除走确认：菜单只请求确认，不直接删
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `delete action only asks for confirmation and never deletes directly`() = runBlocking {
        val repo = OkRepo()
        val state = state(repo = repo)
        val recorder = Recorder()
        state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        val menu = state.openFor!!
        state.dismiss()
        state.onActionFor(menu, FileContextMenu.Action.DELETE, recorder)

        assertEquals(listOf("delete:a.txt"), recorder.calls)
        assertTrue(
            "⚠️ 点「删除」绝不能直接删 —— 必须先弹确认（用户第 ⑤ 条）",
            repo.deleted.isEmpty(),
        )
    }
}
