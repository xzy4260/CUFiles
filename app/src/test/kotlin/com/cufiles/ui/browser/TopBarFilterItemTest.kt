package com.cufiles.ui.browser

import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.24 t10：顶栏「更多操作」里「显示隐藏文件」项的**有无**判据（用户要求）。
 *
 * ## 用户原话
 *
 * > 「如果当前目录菜单有『显示隐藏文件』，**远端上下文不显示该项**。」
 *
 * ## 这一条守的是什么
 *
 * `acceptance-engineer` 实机证明：改前远端目录下顶栏菜单**仍有**「显示隐藏文件」，
 * 而且**可点** —— 两栏完全一样，判据从未生效（`showHiddenItemVisible` 零调用点）。
 *
 * ## ⚠️ 判据必须是**激活栏的当前目录**，不是"仓库是不是远端"
 *
 * 两栏可以一本地一远端。判据跟着 `activeSlot` 走，用户切栏时该项应**出现/消失**。
 * 本文件用真实 `BrowserState` + 注入的 `DualPaneNavigator` 验证这一点（含切栏）。
 *
 * ## 与 `showHiddenItemVisible` 的关系
 *
 * 顶栏**复用** `fileops-engineer` 的纯函数，**不自己再写一份 `is RemotePath`** ——
 * 两份判据会漂。本文件同时钉住"复用"这件事（源码级断言见第二个用例）。
 */
class TopBarFilterItemTest {

    private class EmptyRepository : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.Ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)
        override fun localPathOf(location: FileLocation): String? = null
        override fun contentSignature(): String = "empty"
    }

    private fun state(left: FileLocation, right: FileLocation, active: Slot): BrowserState {
        val nav = DualPaneNavigator(leftInitial = left, rightInitial = right, activePane = active)
        return BrowserState(
            navigator = nav,
            repository = EmptyRepository(),
            scope = CoroutineScope(Dispatchers.Unconfined),
            onMessage = { },
        )
    }

    private fun remote(path: String) = FileLocation.RemotePath(GrantMethod.NATIVE, path, "cfg")
    private fun local(path: String) = FileLocation.LocalPath.of(path)

    private val home = local(Paths.PRIMARY_STORAGE)
    private val remoteRoot = remote("/share")

    /**
     * **本地栏 ⇒ 有「显示隐藏文件」项；远端栏 ⇒ 没有。**
     *
     * 判定直接走 `showHiddenItemVisible`（与顶栏用的是同一个函数）——
     * 所以这条断言的就是渲染入口的判据本身，中间没有空档。
     */
    @Test
    fun `filter item is shown for local panes and hidden for remote panes`() {
        // 激活栏 = 左栏（本地）
        val onLocal = state(home, home, Slot.LEFT)
        assertTrue(
            "本地目录必须显示「显示隐藏文件」项",
            showHiddenItemVisible(onLocal.current(onLocal.activeSlot)),
        )

        // 激活栏 = 左栏（远端）
        val onRemote = state(remoteRoot, home, Slot.LEFT)
        assertFalse(
            "⚠️ 远端目录**不得**显示「显示隐藏文件」项（用户要求）",
            showHiddenItemVisible(onRemote.current(onRemote.activeSlot)),
        )

        // 远端子目录同样不显示（判据是 RemotePath 类型，与深度无关）
        val deepRemote = state(remote("/share/a/b"), home, Slot.LEFT)
        assertFalse(showHiddenItemVisible(deepRemote.current(deepRemote.activeSlot)))
    }

    /**
     * **切栏时立刻变化**（这正是"必须把判据放进 `remember` 的 key"那条注释的可执行版本）。
     *
     * 场景：左栏本地、右栏远端。切到右栏 ⇒ 判据翻成 false；切回左栏 ⇒ 翻回 true。
     *
     * ⚠️ 这条**测不到"菜单是否重建"**（那要 Compose 测试）。它测的是**判据随激活栏变**——
     * 而"菜单重建"由源码级守门（`filterable` 必须在 `remember` 的 key 里）负责。
     */
    @Test
    fun `the criterion follows the active slot`() {
        val s = state(home, remoteRoot, Slot.LEFT)
        assertTrue("左栏（本地）⇒ 显示", showHiddenItemVisible(s.current(s.activeSlot)))
        s.activate(Slot.RIGHT)
        assertFalse("切到右栏（远端）⇒ 不显示", showHiddenItemVisible(s.current(s.activeSlot)))
        s.activate(Slot.LEFT)
        assertTrue("切回左栏 ⇒ 又显示", showHiddenItemVisible(s.current(s.activeSlot)))
    }

    /**
     * **源码级守门**：顶栏必须**复用** `showHiddenItemVisible`，且判据必须在
     * `remember` 的 **key** 里（只放 lambda 里读 ⇒ 切栏后菜单不重建 ⇒ 静默失效）。
     */
    @Test
    fun `the top bar reuses the shared predicate and keys the memo on it`() {
        val source = com.cufiles.guard.sanitize(readTopBar())
        assertTrue(
            "BrowserTopBar.kt 没有调用 `showHiddenItemVisible(...)` —— " +
                "说明它自己写了一份判据（两份会漂），或者根本没有过滤逻辑",
            Regex("""showHiddenItemVisible\s*\(""").containsMatchIn(source),
        )
        assertTrue(
            "BrowserTopBar.kt 仍然自己写 `is FileLocation.RemotePath` —— " +
                "判据必须复用 fileops 的纯函数，不要在 UI 层再判一次",
            !Regex("""is\s+FileLocation\.RemotePath""").containsMatchIn(source),
        )
        // remember 的 key 必须含 filterable
        val rememberLine = Regex("""remember\([^)]*\)\s*\{""").findAll(source)
            .map { it.value }
            .firstOrNull { it.contains("showHidden") }
        assertTrue("找不到顶栏菜单的 remember(...) 调用", rememberLine != null)
        val keyLine: String = rememberLine ?: ""
        assertTrue(
            buildString {
                appendLine("顶栏菜单的 `remember(...)` **没有**把 `filterable` 放进 key：")
                appendLine("  " + keyLine.replace(Regex("\\s+"), " ").take(160))
                appendLine()
                appendLine("后果：切栏后菜单不重建 ⇒ 从本地栏切到远端栏，「显示隐藏文件」项**还在**")
                appendLine("（表现为「这个修改没生效」）。而 key 里原本只有三个 summary 字符串，")
                appendLine("切栏时它们**可能不变** ⇒ 缺陷静默存在。")
            },
            keyLine.contains("filterable"),
        )
    }

    private fun readTopBar(): String {
        val cwd = java.io.File(System.getProperty("user.dir"))
        val candidates = listOf(
            java.io.File(cwd, "src/main/kotlin/com/cufiles/ui/browser/BrowserTopBar.kt"),
            java.io.File(cwd, "app/src/main/kotlin/com/cufiles/ui/browser/BrowserTopBar.kt"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue(
            "找不到 BrowserTopBar.kt；试过：" + candidates.joinToString { it.absolutePath },
            hit != null,
        )
        return hit!!.readText()
    }
}
