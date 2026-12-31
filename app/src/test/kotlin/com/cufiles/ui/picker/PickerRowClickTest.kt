package com.cufiles.ui.picker

import android.content.Intent
import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import com.cufiles.provider.DocumentRoot
import com.cufiles.ui.ExitOutcome
import com.cufiles.ui.browser.BrowserState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 选择器**点击行为**的策略层测试（0.1.23 用户第 ⑩ 条）。
 *
 * ============================================================================
 * ## 为什么这条必须在单测里钉住
 *
 * 用户原话：
 *   「还有文件夹不允许多选，**点击文件夹直接进入就行**」
 *
 * 这一条错的时候**不会崩**，只会让"点文件夹"变成"勾上它"——
 * 用户点三次都进不去子目录，只能靠顶栏的「..」行或底栏的 ↑ 才动得了。
 * 那种缺陷在**自己写的自测 Intent** 里几乎不可能被发现：默认的
 * `ACTION_OPEN_DOCUMENT` 是单选，而单选路径本来就是"点目录就进去"。
 * 出问题的是**多选路径**，而多选路径只有别的应用会发。
 *
 * 所以这里用纯 JVM 测试直接喂两种 [PickerRequest]，断言 [PickerState.onRowClick]
 * 的分支 —— 不需要 Activity、不需要设备。
 *
 * ============================================================================
 * ## 为什么用 `Dispatchers.Unconfined`
 *
 * [BrowserState.openEntry] 会通过 `scope.launch` 触发一次目录读取。`Unconfined`
 * 让那段协程**同步**执行（与 `BrowserStateTest` 同一条做法），于是
 * "点目录 ⇒ 导航器位置变了"这件事可以在**同一行之后**被断言，不需要 `runTest`
 * 或 sleep。
 */
class PickerRowClickTest {

    // ---------------------------------------------------------------- 夹具

    /** 极简仓库：`list()` 恒返回空，只为让 `BrowserState` 能构造出来。 */
    private class FakeRepository : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.Ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true

        override fun parentOf(location: FileLocation): FileLocation? =
            (location as? FileLocation.LocalPath)?.path
                ?.trimEnd('/')
                ?.substringBeforeLast('/', "")
                ?.takeIf { it.isNotEmpty() }
                ?.let { FileLocation.LocalPath.of(it) }

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(FileOperationError.NotFound)

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path
    }

    private val root = "/storage/emulated/0"

    @Test fun `files alone carry checkboxes and folders lock until the last selection is removed`() {
        val state = newPickerState(Intent.ACTION_OPEN_DOCUMENT, "*/*", true)
        val dir = folder("Download")
        val one = file("one.txt")
        val two = file("two.txt")
        assertFalse(state.showCheckbox(dir))
        assertTrue(state.showCheckbox(one))
        assertEquals(0, state.selectedCount)
        state.onRowClick(one)
        state.onRowClick(two)
        assertEquals(2, state.selectedCount)
        assertFalse(state.rowEnabled(dir))
        state.onRowClick(dir)
        assertEquals(root, PickerRoots.displayPath(state.current))
        state.onRowClick(one)
        assertFalse(state.rowEnabled(dir))
        state.onRowClick(two)
        assertTrue(state.rowEnabled(dir))
        state.onRowClick(dir)
        assertEquals(dir.path, PickerRoots.displayPath(state.current))
    }

    @Test fun `system back climbs to storage root and asks again after timeout or navigation`() {
        val state = newPickerState(Intent.ACTION_OPEN_DOCUMENT_TREE, null, false)
        assertFalse(state.canGoUp)
        state.goUp()
        assertEquals(listOf(root), state.confirmPaths())
        assertEquals(ExitOutcome.PROMPT, state.back(10))
        state.onRowClick(folder("dir"))
        state.onRowClick(folder("dir/nested"))
        assertEquals(null, state.back(120))
        assertEquals(listOf("$root/dir"), state.confirmPaths())
        assertEquals(null, state.back(150))
        assertEquals(ExitOutcome.PROMPT, state.back(180))
        assertEquals(ExitOutcome.PROMPT, state.back(2300))
        assertEquals(ExitOutcome.EXIT, state.back(2650))
    }

    @Test fun `parent navigation clears selections and rejects a click from the outgoing page`() {
        val state = newPickerState(Intent.ACTION_GET_CONTENT, "text/plain", true)
        state.onRowClick(folder("DCIM"))
        val child = file("DCIM/note.txt")
        assertTrue(state.onRowClick(child))
        assertEquals(null, state.back(100))
        assertFalse(state.onRowClick(child))
        assertTrue(state.confirmPaths().isEmpty())
        assertFalse(state.confirmEnabled)
    }

    @Test fun `refresh drops vanished or replaced files and releases directory lock`() {
        val state = newPickerState(Intent.ACTION_GET_CONTENT, "*/*", true)
        state.onRowClick(file("a"))
        state.onRowClick(file("b"))
        state.reconcile(listOf(folder("a"), file("b")))
        assertEquals(listOf("$root/b"), state.confirmPaths())
        state.reconcile(emptyList())
        assertFalse(state.directoryLocked)
        assertEquals(0, state.selectedCount)
    }

    @Test fun `directory requests reject files and entries outside their root`() {
        val state = newPickerState(Intent.ACTION_OPEN_DOCUMENT_TREE, null, true)
        assertFalse(state.rowEnabled(file("note")))
        assertFalse(state.rowEnabled(folder("../other")))
        assertEquals(null, state.selectedCount)
        assertFalse(state.showCheckbox(file("note")))
        state.browser.navigateTo(Slot.LEFT, FileLocation.LocalPath.of("/storage/emulated/01"))
        assertFalse(state.confirmEnabled)
        assertTrue(state.confirmPaths().isEmpty())
    }

    @Test fun `initial tree location decodes nested documents with literal plus and space`() {
        val roots = listOf(DocumentRoot("primary", root, "存储", null, null))
        fun parse(uri: String) = PickerRoots.initialLocation(uri, "com.cufiles.documents", roots)
        assertEquals("$root/Download/Sub Folder+1", parse("content://com.cufiles.documents/tree/primary%3ADownload/document/primary%3ADownload%2FSub%20Folder+1"))
        assertEquals("$root/文件", parse("content://com.android.externalstorage.documents/tree/primary%3A%E6%96%87%E4%BB%B6"))
        assertEquals(null, parse("content://another.documents/tree/primary%3ADownload"))
        assertEquals(null, parse("content://com.cufiles.documents/tree/primary%3A..%2Fother"))
    }

    @Test fun `confirmation distinguishes empty directory file missing path and sibling`() {
        val base = java.nio.file.Files.createTempDirectory("picker-confirm").toFile()
        try {
            val dir = base.resolve("folder").apply { mkdir() }
            val doc = base.resolve("note").apply { writeText("sample") }
            val spec = DocumentRoot("test", base.canonicalPath, "测试", null, null)
            assertTrue(PickerRoots.readable(spec, dir.path, true))
            assertFalse(PickerRoots.readable(spec, dir.path, false))
            assertTrue(PickerRoots.readable(spec, doc.path, false))
            assertFalse(PickerRoots.readable(spec, doc.path, true))
            assertFalse(PickerRoots.readable(spec, base.parent, true))
            assertTrue(dir.delete())
            assertFalse(PickerRoots.readable(spec, dir.path, true))
        } finally { base.deleteRecursively() }
    }

    private fun folder(name: String): FileEntry = FileEntry(
        id = "$root/$name",
        name = name,
        path = "$root/$name",
        isDirectory = true,
        size = 0L,
        lastModified = 0L,
        hidden = false,
    )

    private fun file(name: String): FileEntry = FileEntry(
        id = "$root/$name",
        name = name,
        path = "$root/$name",
        isDirectory = false,
        size = 1024L,
        lastModified = 0L,
        hidden = false,
    )

    /** 造一个 `PickerState`（单槽，起点 = 主存储根）。 */
    private fun newPickerState(action: String?, type: String?, allowMultiple: Boolean): PickerState {
        val initial = FileLocation.LocalPath.of(root)
        val navigator = DualPaneNavigator(
            leftInitial = initial,
            rightInitial = initial,
            activePane = Slot.LEFT,
        )
        val browser = BrowserState(
            navigator = navigator,
            repository = FakeRepository(),
            scope = CoroutineScope(Dispatchers.Unconfined),
            onMessage = { },
        )
        val request = PickerRequest.of(
            action = action,
            type = type,
            allowMultiple = allowMultiple,
            extraTitle = null,
        )
        return PickerState(browser = browser, request = request)
    }

    // ------------------------------------------------- ① 点目录恒进入（第 ⑩ 条）

    /**
     * **多选模式下点目录也必须进入** —— 这是本轮修的缺陷本身。
     *
     * 改前 `onRowClick` 第一句是 `if (request.multiSelect) { toggle; return }`，
     * 于是多选路径下点目录**只勾选、不导航**。
     *
     * 断言方式：点完之后 `state.current` 必须变成那个目录，且**勾选集合为空**
     * （目录没有被"选中"—— 它不是一个可被选中的条目）。
     */
    @Test
    fun `folder click enters the folder in multi-select file mode`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "*/*",
            allowMultiple = true,
        )
        assertTrue("夹具前提：这条请求必须是多选文件模式", state.request.multiSelect)

        val consumed = state.onRowClick(folder("DCIM"))

        assertFalse("点目录**不是**就地消费（它发起了导航）", consumed)
        assertEquals(
            "多选下点目录必须真的进去",
            "$root/DCIM",
            (state.current as FileLocation.LocalPath).path,
        )
        assertTrue("目录不该被勾选（它不是可选条目）", state.selection.isEmpty)
    }

    /** 单选文件模式下点目录同样进入（改前就是对的，这里作为回归守卫）。 */
    @Test
    fun `folder click enters the folder in single-select file mode`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "*/*",
            allowMultiple = false,
        )
        val consumed = state.onRowClick(folder("Pictures"))

        assertFalse(consumed)
        assertEquals("$root/Pictures", (state.current as FileLocation.LocalPath).path)
        assertTrue(state.selection.isEmpty)
    }

    /** 选文件夹模式下点目录进入（它是唯一的导航方式 —— 列表里没有文件）。 */
    @Test
    fun `folder click enters the folder in directory mode`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT_TREE,
            type = null,
            allowMultiple = false,
        )
        assertEquals(PickerRequest.Mode.PICK_DIRECTORY, state.request.mode)

        val consumed = state.onRowClick(folder("Download"))

        assertFalse(consumed)
        assertEquals("$root/Download", (state.current as FileLocation.LocalPath).path)
        assertTrue(state.selection.isEmpty)
    }

    // ------------------------------------------------- ② 点文件：多选切勾选 / 单选返回

    /** 多选 + 点文件 ⇒ 只切勾选，**不导航**（用户 0.1.21 的「视作点击复选框」）。 */
    @Test
    fun `file click toggles checkbox in multi-select mode`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "*/*",
            allowMultiple = true,
        )
        val entry = file("a.png")

        val first = state.onRowClick(entry)
        assertTrue("多选 + 文件 ⇒ 就地消费", first)
        assertTrue("第一次点 = 勾上", state.selection.isSelected(entry))
        assertEquals("目录没变", root, (state.current as FileLocation.LocalPath).path)

        val second = state.onRowClick(entry)
        assertTrue(second)
        assertFalse("第二次点 = 取消勾选", state.selection.isSelected(entry))
    }

    /**
     * 单选 + 点文件 ⇒ 选中它并返回 `consumed = true`。
     *
     * "立刻 `setResult` 并 finish"由 Activity 侧的 `onRowClicked` 做
     * （它检查 `!multiSelect && !isDirectory`）。这里断言的是**状态层**
     * 已经把这一项放进选择集合 —— Activity 那边正是拿 `entry.path` 去编码 URI 的。
     */
    @Test
    fun `file click selects it in single-select mode`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "*/*",
            allowMultiple = false,
        )
        val entry = file("b.jpg")

        val consumed = state.onRowClick(entry)

        assertTrue("单选 + 文件 ⇒ 就地消费（宿主立刻返回）", consumed)
        assertTrue(state.selection.isSelected(entry))
        assertEquals("单选只可能有一项", 1, state.selection.count)
        assertEquals("目录没变", root, (state.current as FileLocation.LocalPath).path)
    }

    // ------------------------------------------------- ③ 选文件夹的对勾含义唯一

    /**
     * 选文件夹 + 单选 ⇒ 对勾选的是**当前所在目录**，且恒可点。
     *
     * 这一条与「文件夹不允许多选」是同一件事的两面：既然不会有多选，
     * 对勾就**只剩**"确认当前目录"这一种含义（用户 0.1.21 原话
     * 「对勾表示选择当前所在目录文件夹」）。
     */
    @Test
    fun `confirm in directory mode picks the current directory`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT_TREE,
            type = null,
            allowMultiple = false,
        )
        assertEquals("选文件夹恒可确认（它选的是当前目录，不是勾选项）", true, state.confirmEnabled)
        assertEquals("一开始确认的就是起始目录", listOf(root), state.confirmPaths())

        // 进一层之后，确认的是**新**目录。
        state.onRowClick(folder("DCIM"))
        assertEquals(listOf("$root/DCIM"), state.confirmPaths())
    }

    /**
     * 选文件 + 多选 ⇒ 对勾确认的是**勾选的那些**，一项都没勾时不可点。
     *
     * 与上一条共同钉住"对勾的两种含义"不会互相污染。
     */
    @Test
    fun `confirm in multi-select file mode picks checked entries`() {
        val state = newPickerState(
            action = Intent.ACTION_OPEN_DOCUMENT,
            type = "*/*",
            allowMultiple = true,
        )
        assertFalse("一项都没勾 ⇒ 对勾不可点", state.confirmEnabled)

        state.onRowClick(file("one.txt"))
        state.onRowClick(file("two.txt"))

        assertTrue(state.confirmEnabled)
        assertEquals(
            "确认集合必须按勾选顺序",
            listOf("$root/one.txt", "$root/two.txt"),
            state.confirmPaths(),
        )
    }
}
