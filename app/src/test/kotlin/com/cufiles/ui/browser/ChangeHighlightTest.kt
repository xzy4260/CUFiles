package com.cufiles.ui.browser

import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.71：变更条目的品牌色高亮状态 —— 操作后保留、目录刷新/离开目录后清除。
 */
class ChangeHighlightTest {

    private val root = "/storage/emulated/0"
    private val sub = "$root/Download"

    private fun loc(path: String) = FileLocation.LocalPath.of(path)

    private class FakeRepo : FileRepository {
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

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path
    }

    private fun state(): BrowserState = BrowserState(
        navigator = DualPaneNavigator(initialHome(), initialHome(), Slot.LEFT),
        repository = FakeRepo(),
        scope = CoroutineScope(Dispatchers.Unconfined),
        onMessage = {},
    )

    private fun initialHome(): FileLocation = loc(root)

    @Test
    fun `mark adds names only for the pane's current directory and accumulates`() {
        val s = state()
        s.load(Slot.LEFT)
        val home = loc(root)
        s.markChanged(Slot.LEFT, home, setOf("renamed.txt"))
        s.markChanged(Slot.LEFT, home, setOf("new.txt"))
        assertEquals(setOf("renamed.txt", "new.txt"), s.changedNames(Slot.LEFT, home))
        assertTrue("另一栏不受影响", s.changedNames(Slot.RIGHT, home).isEmpty())
        assertTrue("别的目录不显示该高亮", s.changedNames(Slot.LEFT, loc(sub)).isEmpty())

        // 当前不在的目录（右栏当前仍是根，不是 sub）⇒ 不登记，避免长操作期间切目录后
        // 回到旧目录时冒出过期高亮。
        s.markChanged(Slot.RIGHT, loc(sub), setOf("ghost.txt"))
        assertTrue(s.changedNames(Slot.RIGHT, loc(sub)).isEmpty())
    }

    @Test
    fun `operation refresh preserves highlight while manual refresh clears it`() {
        val s = state()
        s.load(Slot.LEFT)
        val home = loc(root)
        s.markChanged(Slot.LEFT, home, setOf("created.txt"))

        s.refreshPane(Slot.LEFT, preserveHighlights = true)
        assertEquals(
            "操作后的自动重读必须保留高亮，否则改名/新建后看不到品牌色",
            setOf("created.txt"),
            s.changedNames(Slot.LEFT, home),
        )

        s.refreshPane(Slot.LEFT)
        assertTrue("手动下拉刷新 ⇒ 颜色恢复", s.changedNames(Slot.LEFT, home).isEmpty())
    }

    @Test
    fun `refresh both and reload both clear all highlights`() {
        val s = state()
        s.load(Slot.LEFT)
        s.load(Slot.RIGHT)
        val home = loc(root)
        s.markChanged(Slot.LEFT, home, setOf("a.txt"))
        s.markChanged(Slot.RIGHT, home, setOf("b.txt"))
        s.refreshBoth()
        assertTrue(s.changedNames(Slot.LEFT, home).isEmpty())
        assertTrue(s.changedNames(Slot.RIGHT, home).isEmpty())

        s.markChanged(Slot.LEFT, home, setOf("a.txt"))
        s.reloadBoth()
        assertTrue(s.changedNames(Slot.LEFT, home).isEmpty())
    }

    @Test
    fun `leaving directory and coming back clears the old highlight`() {
        val s = state()
        s.load(Slot.LEFT)
        val home = loc(root)
        val download = loc(sub)
        s.markChanged(Slot.LEFT, home, setOf("changed.txt"))
        assertEquals(setOf("changed.txt"), s.changedNames(Slot.LEFT, home))

        // 返回/进入别的目录再重新读取 ⇒ 旧目录高亮清掉。
        s.navigateTo(Slot.LEFT, download)
        s.load(Slot.LEFT)
        assertTrue(s.changedNames(Slot.LEFT, home).isEmpty())

        // 回到原目录也不会把旧高亮带回来。
        s.navigateTo(Slot.LEFT, home)
        s.load(Slot.LEFT)
        assertTrue(s.changedNames(Slot.LEFT, home).isEmpty())
    }
}
