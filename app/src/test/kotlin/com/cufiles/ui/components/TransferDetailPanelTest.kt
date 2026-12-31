package com.cufiles.ui.components

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationsLauncher
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import com.cufiles.ui.browser.FileContextMenu
import com.cufiles.ui.browser.FileContextMenuState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * 传输详情弹窗的守门（0.1.37 t5，用户第 5 条 + 第 3 条的"见下"）。
 *
 * ## 用户原话（两条指向同一个组件）
 *
 * > 第 5 条：「复制，移动文件等操作时**没有弹出详细信息**，做好」
 * > 第 3 条：「点击具体的任务可以**打开详细信息**（**见下**）」
 *
 * ## 本文件守的六件事（每条对应一个**会真的发生**的缺陷形态）
 *
 * | # | 断言 | 若失守会怎样（用户能看到的） |
 * |---|---|---|
 * | ① | 开始复制 ⇒ `detailFor` 自动等于新任务 id（入口 A 接线） | 复制文件**什么弹窗都没有** —— 就是用户报的那条 |
 * | ② | `closeDetail()` **不碰** `runningOperations` / `cancelById`（含反例） | 点空白 ⇒ **传输被静默忘掉**（UI 说关了、其实任务没了） |
 * | ③ | 点空白之后任务仍在 `runningOperations`、`terminatingIds` 不变 | 「隐藏」被实现成「取消」 |
 * | ④ | 完成态**保持** `TransferDetailHoldMillis` 再关（源码级：必须 `delay`） | 100% 那一帧看不见（"没看到结果"） |
 * | ⑤ | `bytesTotal<=0` ⇒ 进度是 `null`（不确定态），不是 `0f` | **假进度**：明明在传却显示 0% |
 * | ⑥ | 取消 / 拒绝**不得**显示「已完成」 | UI 说谎（本轮反复修的就是这一类） |
 *
 * ## 为什么 ⑤ 必须是**纯函数 + 类型**两层
 *
 * 纯函数证明"给定未知总量会返回 null"；但调用点仍可以写 `?: 0f` 把它抹掉。
 * ⇒ 另加一条源码级断言：内容层**不得**出现 `progress = … ?: `。
 */
class TransferDetailPanelTest {

    // ═══════════════════════════════════════════════════════════════
    // 桩：内存端点 + 允许一切的仓库（破坏性动作绝不在真实目录上跑）
    // ═══════════════════════════════════════════════════════════════

    /**
     * 内存端点。
     *
     * ## [hangOnStat] 为什么必须存在（否则这三条断言**根本测不到**）
     *
     * `FileContextMenuState` 的 scope 用的是 `Dispatchers.Unconfined` ⇒ `scope.launch`
     * 会**内联执行到第一个真挂起点**。而内存端点里一次复制只要几微秒
     * ⇒ 断言执行时任务**早就结束了** ⇒ `runningOperations[id]` 是 null
     * ⇒ 得到"没弹详情"的**假红**（第一版实测就是这三条红）。
     *
     * 打开 `hangOnStat` 之后，`stat` 停在 `suspendCoroutine` 上**永不恢复**
     * （`suspendCoroutine` 而非 `suspendCancellableCoroutine`：取消也不会把它唤醒，
     * 于是"已取消但还在收尾"的那段窗口可以被稳定地观测到）。
     * 协程挂在上面不占线程（Unconfined 没有 dispatcher），测试结束即随进程回收。
     */
    private class MemoryEndpoint : TransferEndpoint {
        override val label: String = "内存"
        val files = LinkedHashMap<String, ByteArray>()
        val dirs = LinkedHashSet<String>()

        /** `true` ⇒ 每个 `stat` 都停住不返回（把"正在跑"这个状态冻结下来给断言看）。 */
        var hangOnStat: Boolean = false

        fun addFile(path: String, content: String) {
            files[path] = content.toByteArray()
            var parent = com.cufiles.core.RemotePaths.parentOf(path)
            while (parent != null) {
                dirs += parent
                parent = com.cufiles.core.RemotePaths.parentOf(parent)
            }
        }

        override suspend fun stat(path: String): TransferNode? {
            if (hangOnStat) kotlin.coroutines.suspendCoroutine<Unit> { /* 永不恢复 */ }
            val n = com.cufiles.core.RemotePaths.normalize(path)
            if (n in dirs) return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), true)
            val c = files[n] ?: return null
            return TransferNode(n, com.cufiles.core.RemotePaths.nameOf(n), false, c.size.toLong())
        }

        override suspend fun list(path: String): Result<List<TransferNode>> {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            val names = (dirs + files.keys).filter {
                it != n && com.cufiles.core.RemotePaths.parentOf(it) == n
            }
            return Result.success(names.mapNotNull { stat(it) })
        }

        override suspend fun openRead(path: String): Result<InputStream> {
            val c = files[com.cufiles.core.RemotePaths.normalize(path)]
                ?: return Result.failure(IllegalStateException("不存在"))
            return Result.success(ByteArrayInputStream(c))
        }

        override suspend fun createDirectory(path: String): Result<Unit> {
            dirs += com.cufiles.core.RemotePaths.normalize(path)
            return Result.success(Unit)
        }

        override suspend fun writeFile(
            path: String,
            size: Long,
            body: InputStream,
        ): Result<Unit> {
            files[com.cufiles.core.RemotePaths.normalize(path)] = body.readBytes()
            return Result.success(Unit)
        }

        override suspend fun renameInPlace(from: String, to: String): Result<Unit> =
            Result.failure(IllegalStateException("EXDEV"))

        override suspend fun delete(path: String): Result<Unit> {
            val n = com.cufiles.core.RemotePaths.normalize(path)
            files.remove(n)
            dirs.remove(n)
            return Result.success(Unit)
        }
    }

    private class OkRepo(private val deny: Set<FileAction> = emptySet()) : FileRepository {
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
        ): Capability = if (action in deny) {
            Capability.deny(com.cufiles.core.CapabilityDenial.NOT_IMPLEMENTED, "桩：故意拒绝")
        } else {
            Capability.allow()
        }
    }

    private fun entry(name: String = "a.txt") = FileEntry(
        id = "/storage/emulated/0/cufiles-t37-src/$name",
        name = name,
        path = "/storage/emulated/0/cufiles-t37-src/$name",
        isDirectory = false,
        size = 6L,
        lastModified = 0L,
        hidden = false,
    )

    /**
     * 造一个状态对象。
     *
     * ⚠️ 端点与仓库全部注入 ⇒ **不会碰开发机上的真实目录**
     * （任务书硬约束：破坏性测试只用隔离目录，而这里连隔离目录都不用 ——
     * 它在内存里跑）。
     */
    private fun state(
        repo: FileRepository = OkRepo(),
        endpoint: MemoryEndpoint = frozenEndpoint(),
        srcDir: FileLocation = FileLocation.LocalPath.of("/storage/emulated/0/cufiles-t37-src"),
        dstDir: FileLocation = FileLocation.LocalPath.of("/storage/emulated/0/cufiles-t37-dst"),
        refreshed: (Slot) -> Unit = {},
    ): FileContextMenuState {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        return FileContextMenuState(
            repository = repo,
            launcher = FileOperationsLauncher(
                repository = repo,
                localEndpoint = { endpoint },
                remoteEndpointOf = { null },
                mountTypes = { emptyMap() },
            ),
            scope = scope,
            onMessage = {},
            // ⚠️ `dirOf` **必须按栏区分**：两栏都给同一个目录时，
            // `targetDir == sourceDir` ⇒ `FileTransfer` 的"防自身"判据会直接把这次复制
            // 判成失败（实测报「已复制 0 项，失败 1 项」）⇒ 任务根本不会跑起来，
            // 这一整组断言测的就变成了"失败的复制"，而不是"正在跑的传输"。
            dirOf = { slot -> if (slot == Slot.LEFT) srcDir else dstDir },
            refreshPane = refreshed,
            openEntry = { _, _ -> },
            onEntriesChanged = { _, _, _ -> },
            selectedEntriesOf = { emptyList() },
        )
    }

    @Test
    fun `right pane deletion refreshes the left pane only when it shows the same directory`() {
        val same = FileLocation.LocalPath.of("/storage/emulated/0/cufiles-t37-src")
        val refreshed = mutableListOf<Slot>()
        val both = state(dstDir = same, refreshed = { refreshed += it })
        both.deleteConfirmed(Slot.RIGHT, entry())
        assertEquals(listOf(Slot.LEFT, Slot.RIGHT), refreshed)
        refreshed.clear()
        both.deleteSelectionConfirmed(Slot.RIGHT, listOf(entry(), entry("b.txt")))
        assertEquals(listOf(Slot.LEFT, Slot.RIGHT), refreshed)
        refreshed.clear()
        state(refreshed = { refreshed += it }).deleteConfirmed(Slot.LEFT, entry())
        assertEquals(listOf(Slot.LEFT), refreshed)
    }

    /** 一个"永远停在扫描阶段"的端点（见 [MemoryEndpoint.hangOnStat]）。 */
    private fun frozenEndpoint(hang: Boolean = true): MemoryEndpoint =
        MemoryEndpoint().also {
            it.addFile("/storage/emulated/0/cufiles-t37-src/a.txt", "hello")
            it.hangOnStat = hang
        }

    /** 发起一次跨栏复制（入口 A 的唯一走法：与用户点「复制到右栏」完全同一条）。 */
    private suspend fun startCopy(state: FileContextMenuState, name: String = "a.txt") {
        state.openForEntry(Slot.LEFT, entry(name), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        val menu = state.openFor!!
        // ⚠️ 与真实点击同序：容器先 `dismiss()` 再回调（`CuContextMenuContent` 的顺序）。
        state.dismiss()
        state.onActionFor(menu, FileContextMenu.Action.COPY_TO_OTHER_PANE, NoCallbacks)
    }

    private object NoCallbacks : FileContextMenuState.ActionCallbacks {
        override fun onRename(slot: Slot, entry: FileEntry) = Unit
        override fun onDeleteConfirm(slot: Slot, entry: FileEntry) = Unit
        override fun onCopyPath(entry: FileEntry) = Unit
        override fun onProperties(entry: FileEntry) = Unit
        override fun onOpenWith(slot: Slot, entry: FileEntry) = Unit
        override fun onShare(entries: List<FileEntry>) = Unit
        override fun onCreate(slot: Slot, parent: FileLocation, directory: Boolean) = Unit
    }


    // ═══════════════════════════════════════════════════════════════
    // ① 判据①：开始复制 ⇒ 详情**自动弹出**（入口 A）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `starting a copy opens the detail automatically`() = runBlocking {
        val state = state()
        assertNull("开始之前不该有详情", state.detailFor)

        startCopy(state)

        assertNotNull(
            "⚠️ 开始复制之后 `detailFor` 仍是 null —— 用户第 5 条「没有弹出详细信息」的**根因**就是这个接线缺失。",
            state.detailFor,
        )
        val id = state.detailFor!!
        assertNotNull(
            "详情指向的任务必须在 `runningOperations` 里（否则宿主读不到 op ⇒ 弹窗不出现）",
            state.runningOperations[id],
        )
        // 判据①的「进度 + 从哪到哪」：字段必须齐（不是「有 id 就行」）。
        val op = state.runningOperations[id]!!
        assertEquals("正在复制", op.label)
        assertFalse(op.move)

        // ── 🔴 0.1.38 t7（实机 FAIL-1）：这里原来只断「非空」，对缺陷**恒绿** ──────
        //
        // 改前：
        // ```kotlin
        // assertTrue("「从」必须非空", op.fromPath.isNotBlank())
        // ```
        // 而实机报的是 `…/src/huge.bin/huge.bin`（文件名出现两次）—— 它**也是非空的**
        // ⇒ 那条断言对该缺陷**永远通过**。这不是"判据写错了"，而是**判据的阈值太松**：
        //   `isNotBlank()` 区分不了 `…/x/x` 与 `…/x`。
        //
        // ⇒ 检查方法（记在 KDoc 里，防下一个人再写松）：
        //   **"这个断言，在错误实现下会不会也成立？"**
        //     · `isNotBlank()`          ⇒ 错误实现也成立 ⇒ **无效**
        //     · `== sourcePath`         ⇒ 错误实现不成立 ⇒ 有效
        //     · 且不得"同一段名字连续两次" ⇒ 错误实现必违反 ⇒ 有效
        assertEquals(
            buildString {
                appendLine("⚠️ 「从」必须是**源完整路径**（与 `sourcePath` 相等）。")
                appendLine("  ⇒ 实机 FAIL-1：曾经显示 `…/src/huge.bin/huge.bin`（文件名拼了两次）")
                appendLine("  ⇒ 根因：`intent.sourcePath` 已是完整路径，`fromPath` 又 join 了 `currentName`。")
            },
            op.sourcePath,
            op.fromPath,
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 「从」路径里**同一段名字连续出现了两次**：")
                appendLine("  实际值：${op.fromPath}")
                appendLine("  这是 FAIL-1 的**形态判据**（比「非空」严得多）：")
                appendLine("  「非空」对 `…/x/x` 和 `…/x` 都成立 ⇒ 它区分不了，等于没测。")
            },
            endsWithDuplicatedSegment(op.fromPath),
        )
        // ── 「到」这一侧：同样的**形态**判据（0.1.38 t7 补，实测发现原来完全无守门）────
        //
        // ## 🔴 这条是怎么被发现的（比补上它更重要）
        //
        // 队长把 FAIL-1 的教训立成规范：**"合理性判据"在契约测试里通常无效** ——
        // `isNotBlank()` 只排除"完全没值"，而缺陷的形态是"值有，但内容错"。
        // 我随即拿这条规范**自查自己的文件**，问：
        // ```
        // 「这个断言，在错误实现下会不会也成立？」
        //   op.toPath.isNotBlank()  ⇒ 会成立（重复拼接后的路径也非空）⇒ **无效**
        // ```
        // 然后做了一次**注入实验**（不是推理）：把 `toPath` 也改成重复拼接
        // （`joinPath(joinPath(targetDir, name), name)`，即 FAIL-1 的同一类缺陷），
        // 跑本文件 ⇒ **仍然绿（exit 0）** ⇒ 证明这一侧**完全没有守门**。
        //
        // ⇒ 教训：**修一处缺陷时，要问"旁边那个对称的地方有没有同一个缺陷/同一个洞"**。
        //   FAIL-1 出在 `fromPath`，而 `toPath` 是它的**镜像实现**（同一个 `joinPath` 工具），
        //   出问题的概率与守门的缺口都对称存在。修了左边、只测了左边，右边就漏了。
        assertEquals(
            buildString {
                appendLine("⚠️ 「到」必须是 `joinPath(targetDir, targetName)` 的结果（拼一次）。")
                appendLine("  实际值：${op.toPath}")
                appendLine("  ⇒ `intent.targetDir` 是**目录** ⇒ 只拼一次；再拼一次就成了 `…/dst/x/x`。")
            },
            // 独立复算期望值（不复用被测实现）：目录 + 目标名，只拼一次。
            "${op.targetDir.trimEnd('/')}/${op.targetName ?: op.currentName}",
            op.toPath,
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 「到」路径里**同一段名字连续出现了两次**：")
                appendLine("  实际值：${op.toPath}")
                appendLine("  这与 FAIL-1 的形态判据对称（那一侧出过实机缺陷，这一侧是镜像实现）。")
            },
            endsWithDuplicatedSegment(op.toPath),
        )
    }

    @Test
    fun `starting a move opens the detail with the move flag`() = runBlocking {
        val state = state()
        state.openForEntry(Slot.LEFT, entry(), androidx.compose.ui.geometry.Rect.Zero)
        kotlinx.coroutines.yield()
        val menu = state.openFor!!
        state.dismiss()
        state.onActionFor(menu, FileContextMenu.Action.MOVE_TO_OTHER_PANE, NoCallbacks)

        val op = state.runningOperations[state.detailFor!!]!!
        assertEquals("正在移动", op.label)
        assertTrue("移动标志必须为 true（用户要能看出是移动还是复制）", op.move)
    }

    // ═══════════════════════════════════════════════════════════════
    // ②③ 判据④⑤：点空白 = **只隐藏**，任务继续跑（含反例）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `closing the detail never touches the running task`() = runBlocking {
        val state = state()
        startCopy(state)
        val id = state.detailFor!!
        val beforeOps = state.runningOperations
        val beforeCancel = state.cancelTransferOf(id)
        assertNotNull(beforeCancel)

        state.closeDetail()

        assertNull("弹窗必须关掉", state.detailFor)
        assertEquals(
            "⚠️ 关弹窗把 `runningOperations` 改了 —— 「隐藏」被实现成「取消」，任务会静默消失。",
            beforeOps,
            state.runningOperations,
        )
        assertNotNull(
            "⚠️ 关弹窗把取消句柄摘了 —— 之后用户**再也无法终止**这个任务。",
            state.cancelTransferOf(id),
        )
        assertTrue(
            "判据⑤：隐藏之后任务必须仍在运行（任务面板里还能看到它）",
            state.runningOperations.containsKey(id),
        )
    }

    @Test
    fun `closing the detail keeps the terminating overlay`() = runBlocking {
        val state = state()
        startCopy(state)
        val id = state.detailFor!!
        state.cancelOperation(id)
        assertTrue(id in state.terminatingIds)

        state.closeDetail()

        assertTrue(
            "⚠️ 关弹窗把「正在终止…」标记清了 ⇒ 任务面板会退回显示「正在复制」，而它其实在停。",
            id in state.terminatingIds,
        )
        assertEquals("关弹窗不得把显示态以外的东西一起改", id, state.finishedTransfer?.operation?.id ?: id)
    }

    /**
     * **反例**：如果 `closeDetail` 顺手清任务，上面那两条必须红。
     *
     * 这条不测生产代码，而是把"会被抓住"演示成可执行的事实 ——
     * 与 `FileContextMenuClickOrderTest` 的第二条同一手法（那条也是反证）。
     */
    @Test
    fun `a version that also cleared the task would be caught`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        val body = functionBody(src, "fun closeDetail(")
        assertTrue("找不到 `fun closeDetail(` —— 若改名，本守门需同步", body.isNotBlank())
        listOf("runningOperations", "cancelById", "terminatingIds", "cancelOperation")
            .forEach { forbidden ->
                assertFalse(
                    buildString {
                        appendLine("⚠️ `closeDetail()` 里出现了 `$forbidden`：")
                        appendLine("  ⇒ 用户第 5 条说「点空白或其他方式会**直接隐藏**」，")
                        appendLine("    而隐藏 ≠ 取消任务。碰它就是**静默把任务停掉**。")
                    },
                    Regex("""\b${Regex.escape(forbidden)}\b""").containsMatchIn(body),
                )
            }
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ 判据③：完成态保持可见再关（源码级：必须有 delay）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `the finished state is held before closing`() {
        val src = stripComments(readSource("ui/components/CuTransferDetailPanel.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ 完成态没有 `delay(TransferDetailHoldMillis)`：")
                appendLine("  ⇒ 100% 那一帧等于不存在 —— 用户盯着进度却「没看到结果」。")
                appendLine("  ⇒ 也要检查它没有被写成「置位后立刻 close」。")
            },
            Regex("""delay\(\s*TransferDetailHoldMillis\s*\)""").containsMatchIn(src),
        )
        assertTrue(
            "保持时长必须是一个**有名字的常量**（不是硬编码 1200），否则改它要 grep 魔法数。",
            Regex("""const val TransferDetailHoldMillis""").containsMatchIn(src),
        )
        val holdValue = Regex("""const val TransferDetailHoldMillis\s*:\s*Long\s*=\s*(\d+)L""")
            .find(src)?.groupValues?.get(1)?.toLongOrNull()
        assertNotNull("找不到 `TransferDetailHoldMillis` 的值", holdValue)
        assertTrue(
            "⚠️ 完成态只停留 ${holdValue}ms —— 退场弹簧本身约 450ms，短于 1000ms 会读成「闪一下」。",
            holdValue!! >= 1000L,
        )
    }

    @Test
    fun `closing after the hold only clears the display state`() {
        val src = stripComments(readSource("ui/components/CuTransferDetailPanel.kt"))
        assertTrue(
            "⚠️ 计时器结束后必须调 `state.closeDetail()`（不是自己去改 state 的字段）。",
            Regex("""state\.closeDetail\(\)""").containsMatchIn(src),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 详情弹窗里出现了 `cancelOperation` / `cancelTransferOf`：")
                appendLine("  ⇒ 队长裁决：本弹窗**没有**终止按钮（终止的唯一入口在任务面板）。")
                appendLine("  ⇒ 多一个终止入口 = 两个地方控制同一个状态。")
            },
            Regex("""cancelOperation|cancelTransferOf""").containsMatchIn(src),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑤ 判据②：不确定态不得渲染成 0%（纯函数 + 源码两层）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `unknown total is an indeterminate bar not a fake zero`() {
        assertNull(
            "⚠️ 总量未知时必须是不确定态（null），**不是** 0f —— 那是假进度。",
            transferDetailProgressFraction(bytesDone = 0L, bytesTotal = -1L),
        )
        assertNull(
            "总量 0 同样是「不可分」（空文件 / 还没统计出来）",
            transferDetailProgressFraction(bytesDone = 0L, bytesTotal = 0L),
        )
    }

    @Test
    fun `known total gives a fraction between zero and one`() {
        assertEquals(0f, transferDetailProgressFraction(0L, 100L)!!, 0.0001f)
        assertEquals(0.5f, transferDetailProgressFraction(50L, 100L)!!, 0.0001f)
        assertEquals(1f, transferDetailProgressFraction(100L, 100L)!!, 0.0001f)
        // 超传（目标端写入比 stat 大）也必须夹住，否则进度条会画出界。
        assertEquals(1f, transferDetailProgressFraction(150L, 100L)!!, 0.0001f)
    }

    // ═══════════════════════════════════════════════════════════════
    //   0.1.38 t7（实机 FAIL-2）：单文件**不可分**这一支
    // ═══════════════════════════════════════════════════════════════

    /**
     * **总量已知但进度不可推进（单文件）⇒ 必须是不确定态**。
     *
     * ## 它守的缺陷（实机，accept-037，900MB 单文件连采 4 帧）
     * ```
     * sample 1~4：0% ＋ 「0B / 900MB」＋ 进度条=确定态停在最左
     * sample 5  ：已传输 0B（终态）
     * ```
     * ⇒ 整个传输期间**恒 0%**，而文件确实在写。
     *
     * ## 为什么原来测不到
     *
     * 上面 `unknown total …` 只测 `bytesTotal <= 0` 那一支；
     * 而单文件的 `bytesTotal > 0`（= 文件大小）⇒ **零覆盖**。
     * ⇒ 这是"分支覆盖缺口"：两支里只测了一支，而**漏的那一支正是实机出问题的那一支**。
     */
    @Test
    fun `single file transfer is indeterminate even though the total is known`() {
        assertNull(
            buildString {
                appendLine("⚠️ 单文件（总量已知、进度不可分）返回了确定值 —— 实机 FAIL-2：恒显示 0%。")
                appendLine("  ⇒ 数据层对单文件不报块级进度（onChunk 写死为空）⇒ bytesDone 恒 0。")
                appendLine("  ⇒ 0 / 900MB 画成「0%」是**假进度**（它在动，却显示 0%）。")
            },
            transferDetailProgressFraction(bytesDone = 0L, bytesTotal = 900_000_000L, progressIndivisible = true),
        )
        // 即便 bytesDone 已经推进了一点（保守起见），"不可分"这个事实仍然优先。
        assertNull(
            "不可分时**不论** bytesDone 多少都必须是不确定态 —— 因为那个数字不可信。",
            transferDetailProgressFraction(bytesDone = 1L, bytesTotal = 900_000_000L, progressIndivisible = true),
        )
    }

    /**
     * **可分时不得退化成不确定态**（反向守门：防"一律返回 null"的过度修正）。
     *
     * ## 为什么必须有这一条
     *
     * 修 FAIL-2 最省事的错法是"干脆什么都返回 null" —— 那会让**所有**传输都变成
     * 不确定态，包括正常工作的目录传输。症状是"进度条一直转圈但文件在正常传"
     * ⇒ 用户以为卡住了。**过度修正比不修更难发现**（因为看起来"有在动"）。
     *
     * ⚠️ 特别是「只含一个文件的目录」：它的 `entriesTotal` 也是 1，
     * 若按 `entriesTotal == 1` 判"不可分"就会误伤它 —— 而它**是可分的**
     * （完成后从 0 跳到 size）。这正是当初否掉 `entriesTotal` 方案的理由。
     */
    @Test
    fun `divisible transfer still renders a definite bar`() {
        assertEquals(
            "目录传输（可分）必须给确定值 —— 否则就是「一律 null」的过度修正。",
            0.5f,
            transferDetailProgressFraction(bytesDone = 50L, bytesTotal = 100L, progressIndivisible = false)!!,
            0.0001f,
        )
        // 默认值必须是 `false`（可分）：既有构造点不传它时行为**不得**改变。
        assertEquals(
            "默认（不传 progressIndivisible）必须等价于「可分」，否则会误伤所有既有传输。",
            transferDetailProgressFraction(bytesDone = 50L, bytesTotal = 100L)!!,
            transferDetailProgressFraction(bytesDone = 50L, bytesTotal = 100L, progressIndivisible = false)!!,
            0.0001f,
        )
    }

    /**
     * `percent` 也必须是 `-1`（0.1.38 t7，FAIL-2 的**第二个显示出口**）。
     *
     * ## 为什么单独一条（这是本轮"一个缺陷多个出口"的实例）
     *
     * 实机症状是 **`0%` ＋ `0B / 900MB`** —— **两样东西、两个函数**：
     * ```
     * CuTransferDetailPanel.kt:354  transferDetailPercentText(op.percent)   ← 顶部「0%」
     * :355                          transferDetailProgressFraction(…)        ← 进度条
     * ```
     * 而 `op.percent`（`FileContextMenuHost.kt` 的 `RunningOperation.percent`）是**独立实现**。
     * ⇒ 只改进度条 ⇒ 顶部**仍然显示「0%」** ⇒ 缺陷只修一半 ⇒ 复测仍见旧症状。
     *
     * ⇒ 检查方法：**症状描述里有几个数字/几段文字 ⇒ 就问几处来源。**
     */
    @Test
    fun `percent is unknown for an indivisible transfer so the top label disappears`() {
        val op = op(id = 1L, bytesDone = 0L, bytesTotal = 900_000_000L, progressIndivisible = true)
        assertEquals(
            buildString {
                appendLine("⚠️ 单文件传输时 `percent` 不是 -1 —— 顶部会显示「0%」（FAIL-2 的另一半）。")
                appendLine("  ⇒ 实机症状是 `0%` ＋ `0B / 900MB` **两样东西**，来自两个独立函数。")
                appendLine("  ⇒ 只改进度条 ⇒ 顶部仍显示 0% ⇒ 验收会判「没修」。")
            },
            -1,
            op.percent,
        )
        // -1 ⇒ 文案函数返回 **null**（不是空串、不是 "0%"）。
        assertNull(
            "`percent = -1` 时 `transferDetailPercentText` 必须返回 null（**不显示**百分比）。",
            transferDetailPercentText(op.percent),
        )
        assertNull(
            "⚠️ 不得返回空串 —— 空串会被画成一段空白（用户看到占位），null 才是「不产生那个 Text」。",
            transferDetailPercentText(-1)?.takeIf { it.isEmpty() },
        )
        // 可分时仍然要给出真实百分比（防过度修正）。
        assertEquals(
            50,
            op(id = 2L, bytesDone = 50L, bytesTotal = 100L, progressIndivisible = false).percent,
        )
    }

    @Test
    fun `unknown percent never renders as zero percent text`() {
        assertNull(
            "⚠️ 总量未知时渲染了百分比 —— 那是假进度（本工程明确禁止）。",
            transferDetailPercentText(-1),
        )
        assertEquals("0%", transferDetailPercentText(0))
        assertEquals("42%", transferDetailPercentText(42))
        assertEquals("100%", transferDetailPercentText(100))
    }

    @Test
    fun `bytes text omits the denominator when the total is unknown`() {
        val unknown = transferDetailBytesText(1024L, -1L)
        assertFalse(
            "⚠️ 总量未知时写了分母（`/ 0B` / `—`）—— 那会读成「总量是 0」。",
            unknown.contains("/"),
        )
        assertTrue("必须写出已传字节", unknown.contains("已传输"))
        assertTrue(
            "总量已知时必须是 `已传 / 总量`",
            transferDetailBytesText(1024L, 2048L).contains("/"),
        )
    }

    /**
     * 源码层：内容层**不得**把 `null` 抹成 `0f`。
     *
     * ## 为什么纯函数那条不够
     *
     * `transferDetailProgressFraction` 返回 `Float?`；调用点写
     * `progress = transferDetailProgressFraction(...) ?: 0f` 就把它抹平了 ——
     * 纯函数仍然绿，用户看到的却是 0%。这类"属性/函数存在但调用点又改写了语义"
     * 是本轮反复出现的假绿形态（队长原话："属性存在但没被读"）。
     */
    @Test
    fun `the content passes the nullable progress straight to the library`() {
        val src = stripComments(readSource("ui/components/CuTransferDetailPanel.kt"))
        assertFalse(
            buildString {
                appendLine("⚠️ 内容层把可空进度抹成了 0f：")
                appendLine("  ⇒ `GUI 显示 0%` 会变成「传输没开始」，而真实情况是「进度不可知」。")
            },
            Regex("""transferDetailProgressFraction\([^)]*\)\s*\?:""").containsMatchIn(src),
        )
        assertTrue(
            "0.1.80：进度条使用线性补间后的确定态 animatedProgress（不循环）。",
            Regex("""LinearProgressIndicator\(\s*\n?\s*progress\s*=\s*animatedProgress""").containsMatchIn(src),
        )
        assertTrue(
            "animatedProgress 的目标值来自 (fraction ?: 0f)，未知/删除给静止 0f。",
            src.contains("targetValue = (fraction ?: 0f)"),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑥ 终态文案：取消 / 失败 / 拒绝都不得说「已完成」
    // ═══════════════════════════════════════════════════════════════

    private fun op(
        id: Long = 1L,
        move: Boolean = false,
        // 0.1.38 t7：新增两个可调参数（默认值与生产默认一致，既有用例一个都不用改）。
        bytesDone: Long = 10L,
        bytesTotal: Long = 10L,
        progressIndivisible: Boolean = false,
    ) = FileContextMenuState.RunningOperation(
        id = id,
        label = if (move) "正在移动" else "正在复制",
        phase = "正在复制",
        bytesDone = bytesDone,
        bytesTotal = bytesTotal,
        currentName = "a.txt",
        sourcePath = "/sdcard/a",
        targetDir = "/sdcard/b",
        targetName = "a.txt",
        move = move,
        progressIndivisible = progressIndivisible,
    )

    private fun finished(
        kind: FileContextMenuState.FinishedKind,
        op: FileContextMenuState.RunningOperation = op(),
        summary: String = "已复制 1 项",
        // 0.1.38 t10：标题要用结构化计数（默认 0 与既有用例一致，不用改旧断言）
        skippedCount: Int = 0,
        copiedCount: Int = 1,
    ) = FileContextMenuState.FinishedTransfer(
        operation = op,
        summary = summary,
        kind = kind,
        skippedCount = skippedCount,
        copiedCount = copiedCount,
    )

    @Test
    fun `a running task title is the operation label`() {
        assertEquals("正在复制", transferDetailTitle(op(move = false), null))
        assertEquals("正在移动", transferDetailTitle(op(move = true), null))
    }

    @Test
    fun `a clean finish says done`() {
        assertEquals(
            TransferDetailText.DoneTitle,
            transferDetailTitle(op(), finished(FileContextMenuState.FinishedKind.DONE)),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    //   0.1.38 t10：跳过场景标题与摘要自相矛盾
    // ═══════════════════════════════════════════════════════════════

    /**
     * ① **全跳过 ⇒ 标题必须反映"跳过"，不得是纯「已完成」**。
     *
     * ## 实机证据（accept-037，隔离目录）
     * ```
     * src/mid.bin = 60MB；dst/ 预置同名 mid.bin = 1000B（大小不同）
     * FileTransfer.kt:346-350 同名即跳过
     * 0.1.39 终态：「已完成」+「已传输 0B」+「已复制 0 项，跳过 1 项」
     * ```
     * ⇒ **同一屏两个断言互相否定**：标题说完成，摘要说一项都没复制。
     *   而错的是标题（摘要 `report.summary()` 是诚实的）。
     */
    @Test
    fun `all skipped never says plain done`() {
        val title = transferDetailTitle(
            op(),
            finished(
                FileContextMenuState.FinishedKind.DONE,
                summary = "已复制 0 项，跳过 1 项",
                skippedCount = 1,
                copiedCount = 0,
            ),
        )
        assertEquals(
            "⚠️ 全跳过时标题不是「未复制（跳过 1 项）」—— 与摘要「已复制 0 项」自相矛盾。",
            TransferDetailText.allSkippedTitle(1),
            title,
        )
        assertNotEquals(
            "⚠️ 全跳过时标题仍是纯「已完成」—— 那正是实机缺陷的形态。",
            TransferDetailText.DoneTitle,
            title,
        )
        assertTrue(
            "标题里必须出现「跳过」这个原因（用户要能知道为什么没复制）。",
            title.contains("跳过"),
        )
        // ⚠️ 首词必须是事实（"未复制"），不能是"已完成"再括号补充 ——
        //    后者在"复制 0 项"时第一眼仍是"完成"，那正是本缺陷。
        assertFalse(
            buildString {
                appendLine("⚠️ 标题以「已完成」开头：")
                appendLine("  ⇒ 「已完成（N 项跳过）」把「完成」放在最前，而复制 0 项时")
                appendLine("    用户第一眼看到的正是「已完成」 ⇒ 与本缺陷同形。")
            },
            title.startsWith(TransferDetailText.DoneTitle),
        )
    }

    /**
     * ② **部分跳过（copied>0）⇒「部分完成」，不得是纯「已完成」**。
     *
     * 目录里复制了 2 个、跳过 1 个 ⇒ 说"已完成"会掩盖"有一项没复制"。
     */
    @Test
    fun `partial skip never says plain done`() {
        val title = transferDetailTitle(
            op(),
            finished(
                FileContextMenuState.FinishedKind.DONE,
                summary = "已复制 2 项，跳过 1 项",
                skippedCount = 1,
                copiedCount = 2,
            ),
        )
        assertEquals(
            "⚠️ 部分跳过时标题不是「部分完成（跳过 1 项）」。",
            TransferDetailText.partialSkippedTitle(1),
            title,
        )
        assertNotEquals(
            "⚠️ 部分跳过时标题仍是纯「已完成」—— 掩盖了「有一项没复制」。",

            TransferDetailText.DoneTitle,
            title,
        )
    }

    /**
     * ③a **反向守门**：干净成功（copied>0, skipped=0）⇒ 标题**仍是**「已完成」。
     *
     * 防"为了修跳过把干净成功也降级"的过度修正。
     */
    @Test
    fun `a clean copy with files still says done`() {
        assertEquals(
            "⚠️ 干净成功被降级了 —— 那是过度修正（本条是反向守门）。",
            TransferDetailText.DoneTitle,
            transferDetailTitle(
                op(),
                finished(
                    FileContextMenuState.FinishedKind.DONE,
                    skippedCount = 0,
                    copiedCount = 2,
                ),
            ),
        )
    }

    /**
     * ③b **反向守门（关键）**：空目录 / **只含子目录的目录** ⇒ 标题**仍是**「已完成」。
     *
     * ## 为什么这条必须有
     *
     * `copied` 只统计**文件**、**不含目录**（`FileTransfer.kt:429-434` 目录走
     * `createDirectory` 后 `continue`，从不 `copied +=`）。所以：
     * ```
     * · 空目录            ⇒ copied=0, skipped=0
     * · **只含子目录的目录** ⇒ copied=0, skipped=0  ← 但**建了一堆真实目录**
     * ```
     * ⇒ 若判据漏写成 `copiedCount == 0 -> allSkippedTitle`（丢掉 `skippedCount > 0`），
     *   这两种场景会显示「**未复制（跳过 0 项）**」—— 荒谬，且是**假报**。
     *
     * ⚠️ 变异实测（去掉 skipped 条件）⇒ **本用例必红**。
     */
    @Test
    fun `an empty or directories-only transfer still says done`() {
        listOf(
            "空目录" to 0,
            "只含子目录的目录（copied 不含目录）" to 0,
        ).forEach { (label, skipped) ->
            val title = transferDetailTitle(
                op(),
                finished(
                    FileContextMenuState.FinishedKind.DONE,
                    summary = "已复制 0 项",
                    skippedCount = skipped,
                    copiedCount = 0,
                ),
            )
            assertEquals(
                buildString {
                    appendLine("⚠️ 「$label」的标题不是「已完成」（copied=0, skipped=0）：")
                    appendLine("  ⇒ `copied` **只统计文件、不含目录** ⇒ copied=0 有多种含义。")
                    appendLine("  ⇒ 若拿 copied==0 单独判「未复制」⇒ 空目录会显示「未复制（跳过 0 项）」")
                    appendLine("    ⇒ 荒谬且是假报。")
                },
                TransferDetailText.DoneTitle,
                title,
            )
        }
    }

    /**
     * ④ **失败（kind=FAILED）⇒ 标题仍是现有「未完成」**，不受本项改动影响。
     *
     * ⚠️ 用**现有常量** `FailedTitle`（不新造措辞）。
     */
    @Test
    fun `a failure still uses the existing failed title`() {
        assertEquals(
            "⚠️ 失败标题被本项改动影响了 —— 应仍是现有的 `FailedTitle`。",
            TransferDetailText.FailedTitle,
            transferDetailTitle(
                op(),
                finished(FileContextMenuState.FinishedKind.FAILED, skippedCount = 0, copiedCount = 0),
            ),
        )
        // 即便失败同时又"有跳过"，也必须是「未完成」—— failed 的优先级更高。
        assertEquals(
            "⚠️ 失败 + 有跳过时标题变成了跳过文案 —— failed 必须优先。",
            TransferDetailText.FailedTitle,
            transferDetailTitle(
                op(),
                finished(FileContextMenuState.FinishedKind.FAILED, skippedCount = 3, copiedCount = 1),
            ),
        )
    }

    /**
     * ⑤ **取消 ⇒ 标题仍是现有「已取消」**，且优先于跳过。
     *
     * ⚠️ 用**现有常量** `CancelledTitle`。
     */
    @Test
    fun `a cancellation still uses the existing cancelled title`() {
        assertEquals(
            "⚠️ 取消标题被本项改动影响了 —— 应仍是现有的 `CancelledTitle`。",
            TransferDetailText.CancelledTitle,
            transferDetailTitle(
                op(),
                finished(FileContextMenuState.FinishedKind.CANCELLED, skippedCount = 2, copiedCount = 1),
            ),
        )
    }

    /**
     * ⑧ 源码级：接线必须传 `report.skipped.size` / `report.copied.size`。
     *
     * ## 为什么必须有源码级（本工程已实测 3 次）
     *
     * 行为测试测**规则**，源码测试测**接线**。而"接线错了"最不容易被发现
     * （规则没变 ⇒ 复刻实现的行为测试照样绿）。
     * 本工程同类：0.1.36 的 `content=null`、A' 的 `carriesTotal`、第四处的 `bytesCompleted`。
     */
    @Test
    fun `the skip counts are wired from the structured report`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `skippedCount = outcome.report.skipped.size`：")
                appendLine("  ⇒ 标题的跳过计数必须来自**结构化的 report.skipped**，")
                appendLine("    不能从 summary 字符串反推。")
            },
            Regex("""skippedCount\s*=\s*outcome\.report\.skipped\.size""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 找不到 `copiedCount = outcome.report.copied.size`。",
            Regex("""copiedCount\s*=\s*outcome\.report\.copied\.size""").containsMatchIn(src),
        )
    }

    /**
     * ⑨ 源码级：**不得**用字符串解析去填这两个计数。
     *
     * ## 它守的是"最省事的错法"
     * ```kotlin
     * skippedCount = if (summary.contains("跳过")) 1 else 0   // ❌
     * ```
     * ⇒ 文案一改（"跳过"→"已存在"）就静默失效；且 `summary` 里"跳过"也可能
     *   出现在别的语境。⇒ 必须用结构化的 `report.skipped.size`。
     */
    @Test
    fun `the skip counts are never parsed from the summary string`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        listOf("跳过", "已复制").forEach { needle ->
            assertFalse(
                buildString {
                    appendLine("⚠️ 出现了从 summary 解析「$needle」的写法：")
                    appendLine("  ⇒ 字符串解析对文案改动**静默失效**（「跳过」→「已存在」 就断了）。")
                    appendLine("  ⇒ 必须用 `outcome.report.skipped.size` / `.copied.size`。")
                },
                Regex("""(skippedCount|copiedCount)\s*=[^\n]*(summary[^\n]*contains|contains[^\n]*summary)""")
                    .containsMatchIn(src),
            )
        }
    }

    @Test
    fun `a cancelled task never claims completion`() {
        val title = transferDetailTitle(op(), finished(FileContextMenuState.FinishedKind.CANCELLED))
        assertEquals(TransferDetailText.CancelledTitle, title)
        assertFalse(
            "⚠️ 取消显示成了「已完成」—— 协作式取消还有「点了但最后一块还在写」的窗口，说完成是说谎。",
            title.contains("完成"),
        )
    }

    @Test
    fun `a refused task never claims completion`() {
        // `OperationOutcome.Refused`（能力拒绝 / 端点没接上）：任务结束了，但**什么也没传**。
        val title = transferDetailTitle(op(), finished(FileContextMenuState.FinishedKind.FAILED))
        assertEquals(TransferDetailText.FailedTitle, title)
        assertFalse(
            "⚠️ 被拒绝也显示「已完成」—— 那是 UI 说谎（本轮反复修的就是这一类）。",
            title.contains("已完成"),
        )
    }

    @Test
    fun `the title function reads the finished kind rather than a boolean`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ 终态种类被压成了一个布尔（少了 FAILED 这一档）：")
                appendLine("  ⇒ `OperationOutcome.Refused` 会落进「已完成」那一档 ⇒ UI 说谎。")
            },
            Regex("""enum class FinishedKind\s*\{\s*DONE\s*,\s*CANCELLED\s*,\s*FAILED\s*\}""")
                .containsMatchIn(src),
        )
    }

    @Test
    fun `the terminating overlay overrides the data layer phase`() {
        assertEquals(
            "⚠️ 「正在终止…」必须覆盖数据层 phase：否则面板说「正在终止」、详情说「正在复制」。",
            TransferDetailText.TerminatingLabel,
            transferDetailPhaseText("正在复制", terminating = true),
        )
        assertEquals("正在复制", transferDetailPhaseText("正在复制", terminating = false))
        assertEquals("", transferDetailPhaseText("", terminating = false))
    }

    @Test
    fun `the terminating label matches the task panel wording`() {
        // 两处文案若漂移，同一个任务会在「任务面板」与「详情」里显示不同状态
        // ⇒ 用户以为其中一个卡住了。
        //
        // ## 判据为什么钉**文案字面量**，而不钉**常量声明**
        //
        // 第一版匹配的是声明形态：
        // ```
        // "const val TerminatingLabel\\s*:\\s*String\\s*=\\s*\"([^\"]+)\""
        // ```
        // 而 `TaskStatusMetrics` 属于 **t4 要重做**的任务面板组件
        // （0.1.37 visual-037）。t4 完全可能：
        //   · 把常量改名（`CancelPendingLabel`）
        //   · 把它挪进另一个 object / 直接内联到调用点
        //   · 把它从 `CuTaskStatusBar.kt` 移到别的文件
        // ⇒ 那时**文案一个字没变**，而上面那个正则会红 ⇒ **按声明形态钉 = 把别人的重构当缺陷**
        //   （这正是本工程反复出现的"守门把实现细节当判据"）。
        //
        // ⇒ 现在钉**字面量本身**：任务面板源码里必须出现 `"正在终止…"`。
        //   它对"改名 / 挪位置 / 内联"全部免疫，只在**文案真的漂移**时红 —— 那才是要守的东西。
        //
        // ⚠️ **不固定点名文件**（第一版写的是 `candidates = listOf("ui/components/CuTaskStatusBar.kt")`）。
        //    那样 t4 一旦把面板拆成新文件、或把文案挪进 `theme/`，就会红在"换文件"上
        //    —— 而那篇文案一个字都没变。⇒ 现在改成**扫目录**（见下面的 `panelFiles`）。
        // ⚠️ **必须剥注释**再查（这一点我实测踩过，记在这）。
        //
        // ## 决定性的变异实验（D）
        //
        // 把任务面板的常量从「正在终止…」改成「已终止」（真漂移），跑本测试：
        // ```
        // 不剥注释 ⇒ **测试仍然绿**（假绿！）
        // 剥注释   ⇒ **测试红**（抓到了）
        // ```
        // 原因：`CuTaskStatusBar.kt` 里「正在终止…」还出现在**4 处注释**中
        // （类文档、判据⑤的表、常量 KDoc、裁决记录）⇒ 不剥注释时，
        // **常量改成什么都会被那 4 处注释中的任意一处"满足"**。
        //
        // ⇒ 这就是"注释干扰判据"的第 N 次：**同一个字符串同时存在于代码与注释里**，
        //   而注释**永远不会随行为漂移** ⇒ 断言恒真。
        // ⚠️ 但注意本条**与上面"查原文"那条方向相反**：
        //   · 查 TODO ⇒ 必须看**原文**（被测对象就在注释里）
        //   · 查文案 ⇒ 必须看**剥注释后**的代码（被测对象在代码里）
        //   ⇒ 判据的"剥不剥"取决于**被测对象写在哪里**，不是一条通用规则。
        // ── 判据：**在任务面板这一侧**（不是我自己的文件）找到那段字面量 ─────────
        //
        // ⚠️ 这里扫的是 `ui/components/` 下的**别的文件**，不是固定点名一个文件。
        //
        // ## 为什么不能固定点名 `CuTaskStatusBar.kt`
        //
        // t4 正在**重做**那个组件。它完全可能：
        //   · 把这块面板拆成 `CuTaskPanel.kt` 之类的**新文件**
        //   · 把文案常量挪进 `theme/` 的令牌对象
        // ⇒ 固定点名会让"文案没变、只是换了文件"变成红 —— 又是把重构当缺陷。
        // ⇒ 改成**扫目录**：只要"任务面板那一侧"的某个文件里有这段字面量就算通过。
        //
        // ## 🔴 但必须**排除 `CuTransferDetailPanel.kt`**（否则这条是假绿）
        //
        // 那段字面量就定义在我自己的 `TransferDetailText.TerminatingLabel` 里
        // （`ui/components/CuTransferDetailPanel.kt`）。若不排除它：
        // ```
        // 任务面板把文案改成「已终止」⇒ 我自己的文件里还留着「正在终止…」
        //   ⇒ "在 ui/components/ 下找到了" ⇒ **测试仍然绿** ⇒ 假绿
        // ```
        // ⇒ 这条的唯一意义就是"**两处**一致"，所以必须查**另一处**。
        // 实测：`ui/components/` 下（剥注释、排除本文件后）该字面量恰好只剩 1 处
        // （`CuTaskStatusBar.kt`），见 CRC 式的一次性核对命令（写在 KDoc 里备查）：
        // ```
        // for f in app/src/main/kotlin/com/cufiles/ui/components/*.kt; do
        //   python3 - "$f" <<'PY'  # 剥注释后数 "正在终止…" 的个数
        //   ...
        // PY
        // done
        // ```
        val ownFile = "CuTransferDetailPanel.kt"
        // ⚠️ 用 `walkTopDown()`（递归），不是 `listFiles`（只一层）。
        //
        // t4 完全可能把任务面板拆成**子包**（例如 `ui/components/task/CuTaskPanel.kt`）。
        // 单层 `listFiles` 会漏掉它 ⇒ 报"找不到文案" ⇒ 又是一次"把重构当缺陷"。
        // 递归扫描的代价：components 目录约几十个文件，每次跑测试多几十次读文件，
        // 可忽略（本用例只在源码级守门里跑，不是每帧）。
        val panelRoot = File(repoRoot, "app/src/main/kotlin/com/cufiles/ui/components")
        val panelFiles: List<File> = panelRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            // 排除**我自己**这个文件（见上面「必须排除」那段的理由）。
            .filterNot { it.name == ownFile }
            // 排除备份文件（`.bak` / `.bak-035` / `.bak-037-t5` …）。
            //
            // ⚠️ 这一条不是洁癖：本工程有大量 `*.bak-*` 备份，它们**也以 `.kt` 结尾之前的名字**
            // 存在于 `components/` 下（例如 `CuTaskStatusBar.kt.bak-035` 的 `extension` 是 `035`，
            // 已被 `extension == "kt"` 挡掉；但 `Foo.kt.bak` 的 extension 是 `bak`，同理挡掉）。
            // 这里保留显式过滤是为了**防止将来有人把备份命名成 `Foo.bak.kt`** 那种形态。
            .filterNot { it.name.contains(".bak") }
            .sortedBy { it.path }
            .toList()

        val owner = panelFiles.firstOrNull { f ->
            stripComments(f.readText(Charsets.UTF_8))
                .contains("\"${TransferDetailText.TerminatingLabel}\"")
        }

        assertNotNull(
            buildString {
                appendLine("⚠️ 任务面板那一侧**代码里**找不到字符串字面量「${TransferDetailText.TerminatingLabel}」：")
                appendLine("  ⇒ 要么 t4 重做时**把文案改了**（那会与详情弹窗不一致 ⇒ 用户以为其中一个卡住了）")
                appendLine("  ⇒ 要么这段文案**移出了 `ui/components/`**（例如挪进 theme 令牌对象）")
                appendLine("     （那就把那个目录也加进本测试的扫描范围，不要删断言）")
                appendLine("  ⚠️ 本条查的是**剥注释后**的源码 —— 文案在注释里出现不算数（变异 D 实测过）。")
                appendLine("  ⚠️ 已排除我自己的 `$ownFile`：那段字面量本来就在我这边，")
                appendLine("     不排除的话「任务面板改成什么」都会被我自己满足 ⇒ 假绿。")
                appendLine("  扫描过的文件（${panelFiles.size} 个）：${panelFiles.joinToString { it.name }}")
            },
            owner,
        )
        // 只让「进行时」这一条留在常量上：它不是排版，是**语义**
        // （协作式取消有"点了但最后一块还在写"的窗口，说完成是说谎）。
        assertTrue(
            "必须是进行时（协作式取消有窗口期，完成时会说谎）",
            TransferDetailText.TerminatingLabel.contains("正在"),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑦ 两个入口：`BrowserScreen` 的 `onOpenDetail` 必须真的接线
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `the task panel entry is wired to the same state`() {
        // ⚠️ **两份**源码：一份剥注释（查代码形态），一份**原文**（查 TODO）。
        //
        // ## 为什么 TODO 那条必须看原文（第一版差点写成死断言）
        //
        // 本工程的占位写法是**注释**：`onOpenDetail = { /* TODO(t67)… */ },`。
        // 而 `stripComments` 会把那条注释整段抹掉 ⇒ 在剥过的源码里 "TODO" **永远**不出现
        // ⇒ 那条 `assertFalse` 变成**恒真**（写了、从来没读过、也永远不会红）。
        // 这正是本工程反复出现的"属性存在但没被读"的假绿形态
        // （队长原话：守门要钉**完整形态**，不能只 grep 名字）。
        // ⇒ TODO 这类"写在注释里的东西"必须在**原文**上查。
        val raw = readSource("ui/browser/BrowserScreen.kt")
        val src = stripComments(raw)

        // ── 判据钉**语义**，不钉**一行的排版** ─────────────────────────────
        //
        // ## ⚠️ 第一版是脆的（已在集成前自我修掉，留记录）
        //
        // 第一版断的是整行字面量：
        // ```kotlin
        // Regex("""onOpenDetail\s*=\s*\{\s*id\s*->\s*fileMenu\.openDetail\(id\)\s*\}""")
        // ```
        // 它把「参数名必须叫 `id`」「lambda 必须写成单参形式」「中间不许换行 / 不许加注释」
        // 都变成了判据的一部分 —— 而这些都是**排版**，不是行为。
        // 实测风险已经出现：本文件我自己在那一行上面加了 5 行注释，行号从 1579 漂到 1585；
        // 而 `visual-037` 本轮还要动 `BrowserScreen`（信息栏 / 任务面板挂载）。
        // ⇒ 他若把 `{ id -> … }` 改成 `{ taskId -> … }` 或多加一个换行，
        //   这条会**红在集成时**，而**功能完全正常** —— 那是典型的"守门把排版当判据"。
        //
        // ## 现在的判据（四条，全部是"语义在场"）
        //
        // ① `onOpenDetail` 参数必须**存在**；
        // ② 必须引用 `fileMenu.openDetail`（**同一个**状态对象上的方法 —— 判据⑥"同一个组件"）；
        // ③ 不得是空实现（判据⑥的"假沉默"反例）；
        // ④ 不得还留着 TODO 占位（**查原文**，见上）。
        assertTrue(
            buildString {
                appendLine("⚠️ `BrowserScreen` 里找不到 `onOpenDetail` 参数：")
                appendLine("  ⇒ 用户第 3 条「点击具体的任务可以打开详细信息」的入口没了。")
            },
            Regex("""onOpenDetail\s*=""").containsMatchIn(src),
        )
        assertTrue(
            buildString {
                appendLine("⚠️ `onOpenDetail` 没有指向 `fileMenu.openDetail(...)`：")
                appendLine("  ⇒ 判据⑥要求任务面板与自动弹窗用**同一个**组件（同一个状态对象上的方法）。")
                appendLine("  ⇒ 指向别的东西 = 出现第二个入口，两个显示态会各自漂移。")
            },
            Regex("""fileMenu\.openDetail\s*\(""").containsMatchIn(src),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ `onOpenDetail` 仍是空实现（`{ }`）：")
                appendLine("  ⇒ 用户第 3 条「点击具体的任务可以打开详细信息」点了没反应（假沉默）。")
            },
            Regex("""onOpenDetail\s*=\s*\{\s*\}""").containsMatchIn(src),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ `onOpenDetail` 里还留着 `TODO` 占位：")
                appendLine("  ⇒ 那是 0.1.36 留下的 TODO 占位注释，本轮必须真的接上。")
                appendLine("  ⇒ ⚠️ 这一条查的是**原文**（TODO 写在注释里，剥注释后就查不到了）。")
            },
            Regex("""onOpenDetail\s*=\s*\{[^}]*TODO""").containsMatchIn(raw),
        )
    }

    @Test
    fun `both entries write the single display state`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        // 入口 A：`runTransfer` 里必须**在 launch 之前**调 `openDetail(id)`。
        assertTrue(
            "⚠️ `runTransfer` 里没有 `openDetail(id)` ⇒ 入口 A（自动弹出）缺失。",
            Regex("""openDetail\(id\)""").containsMatchIn(src),
        )
        // `detailFor` 必须是**一个**显示态，且只能由本类写。
        assertTrue(
            "`detailFor` 必须是 `private set`（外部只能经 openDetail/closeDetail 改）。",
            Regex("""var detailFor\s*:\s*Long\?\s*by\s*mutableStateOf\(null\)\s*\n\s*private set""")
                .containsMatchIn(src),
        )
        // 详情宿主必须在 `FileContextMenuHost` 里、且在 early return **之前**组合。
        val host = functionBody(src, "fun FileContextMenuHost(")
        assertTrue("找不到 `FileContextMenuHost` 函数体", host.isNotBlank())
        val detailAt = host.indexOf("FileTransferDetailHost(")
        val earlyReturnAt = host.indexOf("if (shown == null) return")
        assertTrue(
            buildString {
                appendLine("⚠️ 详情宿主没有组合在 `FileContextMenuHost` 里：")
                appendLine("  ⇒ 它必须画在 `Scaffold.popupHost` 那一层（window 坐标只解释一次）。")
            },
            detailAt >= 0,
        )
        assertTrue(
            buildString {
                appendLine("⚠️ 详情宿主被放在了 `if (shown == null) return` **之后**：")
                appendLine("  ⇒ 长按面板关着时（复制文件的常态）宿主根本不执行 ⇒ **详情永远不出现**。")
            },
            earlyReturnAt < 0 || detailAt < earlyReturnAt,
        )
    }

    /**
     * **t5 在 `FileContextMenuHost.kt` 里的那一块必须完整在场**（0.1.37 t5 补）。
     *
     * ## 为什么需要这条（`FileContextMenuHost.kt` 是**共享文件**）
     *
     * 这个文件被多人改过：t5（我）加详情状态、t3（visual-037）要加幽灵层的尺寸实参。
     * 队长明确说过："若他改完，那个文件的 md5 会变"。
     * ⇒ 而"md5 变了"**无法区分**"他加了 1 个实参"与"他顺手删掉了我的 6 个符号"。
     *
     * 上面的 `both entries write the single display state` 只钉了 3 个点
     * （`openDetail(id)` / `detailFor` 的 `private set` / 宿主的组合位置）。
     * **不够**：`finishedTransfer` / `FinishedKind` / `captureFinished` / `closeDetail`
     * 任缺一个，详情弹窗要么没有终态、要么关不掉、要么把取消显示成"已完成" ——
     * 而上面那 3 条**全部仍然绿**。
     *
     * ⇒ 这条把**我加的那一整块**列成清单，逐个断言在场。它不关心文件里别的东西
     *   （别人加多少实参都不影响），只在**我的块被人削掉**时红。
     *
     * ⚠️ 若将来确实要重构这块（例如把状态挪进独立类），**改这份清单指向新位置**，
     *    不要删断言 —— "详情要能打开/关闭/显示终态"这条产品约束没有变。
     */
    /**
     * **进度合并的语义**（0.1.38 t7 方案 A'）：字节数只被"携带总量"的事件覆盖。
     *
     * ## 它守的实机症状（accept-037，㉙ 的**完成态**那一帧）
     * ```
     * sample 5：「已传输 0B」   ← 而文件已传完 900MB
     * ⇒ 终态 bytesTotal 被打回 -1 ⇒ bytesText 退回"已传输 X"档 ⇒ 显示 0B
     * ```
     *
     * ## 🔴 为什么必须测**真实事件序列**，不能只测 DONE 单个事件
     *
     * 这是本轮"测了不存在的场景"的**第 3 次**（前两次：`Dispatchers.Unconfined` 几微秒
     * 就复制完、`dirOf` 两栏同目录）。数据层的真实序列是：
     * ```
     * COPYING(total=100) → VERIFYING(-1) → DONE(-1)
     *                        ↑ :467 在 :493 之前，先把总量打成 -1
     * ```
     * ⇒ 若只构造 "prev=100 → DONE(-1)"，那测的是**不存在的场景**：
     *   真实世界里 DONE 到来时 prev **早已是 -1**。
     * ⇒ 第一版方案（"只在 DONE 保留旧值"）正是被这个真实序列否证的 —— 见下面 [simulateProgressMerge]。
     */
    @Test
    fun `byte counts survive the events that carry no total`() {
        // 真实序列：COPYING 带总量 → VERIFYING 不带 → DONE 不带。
        val events = listOf(
            ProgressEvent(phase = "正在复制", bytesDone = 40L, bytesTotal = 100L),   // 携带
            ProgressEvent(phase = "正在复制", bytesDone = 100L, bytesTotal = 100L),  // 携带
            ProgressEvent(phase = "正在校验", bytesDone = 0L, bytesTotal = -1L),     // **不带**
            ProgressEvent(phase = "正在校验", bytesDone = 0L, bytesTotal = -1L),     // **不带**
            ProgressEvent(phase = "完成", bytesDone = 0L, bytesTotal = -1L),        // **不带**
        )
        val merged = simulateProgressMerge(events)

        assertEquals(
            buildString {
                appendLine("⚠️ 终态 `bytesTotal` 被不带总量的事件打回了 -1：")
                appendLine("  ⇒ 这会让完成态显示「已传输 0B」，而文件已传完。")
                appendLine("  ⇒ 真实序列里 VERIFYING(:467) 在 DONE(:493) **之前**，")
                appendLine("    所以「只在 DONE 保留」救不回来 —— 那一刻 prev 已经是 -1。")
            },
            100L,
            merged.bytesTotal,
        )
        assertEquals(
            "⚠️ 终态 `bytesDone` 被不带总量的事件打回了 0 —— 那会显示「0B / 100B」。",
            100L,
            merged.bytesDone,
        )

        // ② 完成态文案不得出现「已传输 0B」，应是「100B / 100B」。
        //
        // ⚠️ 第一版这里写的是 `text.contains("0B /")` —— **误报**：
        //    `"100B / 100B"` **包含**子串 `"0B /"`（100**B /** …）。
        // ⇒ 这正是"判据把子串当整体"的同类问题（与本轮"前缀匹配假绿"一体两面）：
        //    · 前缀匹配 ⇒ 假绿（不该绿的绿）
        //    · 子串匹配 ⇒ 假红（该绿的红）
        // ⇒ 正确做法：钉**具体形态**，不钉"是否包含某子串"。
        //   期望的完成态就是 `100B / 100B`；错误态是 `0B / 100B` 或 `已传输 0B`。
        val text = transferDetailBytesText(merged.bytesDone, merged.bytesTotal)
        assertEquals(
            buildString {
                appendLine("⚠️ 完成态文案是「$text」：")
                appendLine("  ⇒ 应为「100B / 100B」（已传 / 总量），而不是「0B / 100B」或「已传输 0B」。")
                appendLine("  ⇒ 后者是 ㉙ 的**完成态**那一帧在说谎（文件已传完，却声称什么都没传）。")
            },
            "100B / 100B",
            text,
        )
        assertFalse(
            "⚠️ 完成态显示「已传输 …」档（总量丢失）—— 那会读成「已传输 0B」。",
            text.startsWith("已传输"),
        )
    }

    /**
     * **反向守门**：首次事件就是 `-1`（远端扫描，真实"总量未知"）时，结果必须仍是 `-1`。
     *
     * ## 为什么必须有这一条
     *
     * 修"不带总量的事件不要覆盖"最省事的错法是"任何 -1 都跳过" —— 那在**首次即未知**
     * 的场景下会保留 `prev.bytesTotal`，而 `prev` 的初值就是 `-1` ⇒ 结果仍是 -1 ⇒
     * 恰好无害。但**若有人把实现改成"跳过所有 <=0 且保留上一个非零值"**，
     * 就会在"总量确实未知"时编造一个假总量。
     *
     * ⇒ 这条钉的是语义：**`-1` 表示"本条事件无此信息"**，
     *   而"从头到尾都没有信息"的结论仍然是 `-1`（未知），不能被"保留"成假值。
     */
    @Test
    fun `a transfer whose total never arrives stays unknown`() {
        val merged = simulateProgressMerge(
            listOf(
                ProgressEvent(phase = "正在统计", bytesDone = 0L, bytesTotal = -1L),
                ProgressEvent(phase = "正在复制", bytesDone = 0L, bytesTotal = -1L),
                ProgressEvent(phase = "完成", bytesDone = 0L, bytesTotal = -1L),
            ),
        )
        assertEquals(
            "⚠️ 全程无总量时，结果**必须**仍是 -1（未知）—— 不得编造一个假总量。",
            -1L,
            merged.bytesTotal,
        )
        assertNull(
            "总量未知 ⇒ 进度条必须是不确定态（不是 0%）。",
            transferDetailProgressFraction(merged.bytesDone, merged.bytesTotal),
        )
        assertNull(
            "总量未知 ⇒ 顶部不显示百分比。",
            transferDetailPercentText(
                if (merged.bytesTotal <= 0) -1 else 0,
            ),
        )
    }

    /**
     * **中间值也不得被抹掉**（不是只看终态）：`VERIFYING` 期间详情仍在显示。
     *
     * ⇒ 若只断言"最终值对"，一个"先打坏再恢复"的实现也会绿 —— 而那在实机上
     *   就是"进度条倒退到 0 再跳回 100%"的闪动。
     */
    @Test
    fun `the total never dips while later events carry no bytes`() {
        val events = listOf(
            ProgressEvent("正在复制", 100L, 100L),
            ProgressEvent("正在校验", 0L, -1L),
        )
        val merged = simulateProgressMerge(events)
        assertEquals(
            buildString {
                appendLine("⚠️ 校验阶段把已知总量抹成了 -1（中间态）：")
                appendLine("  ⇒ 实机表现是「进度条/百分比在传输中途突然倒退到未知」，")
                appendLine("    直到 DONE 也不恢复 ⇒ 用户看到进度「消失」。")
            },
            100L,
            merged.bytesTotal,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    //   0.1.38 t7 第四处：单文件完成态「0B / 858MB」
    // ═══════════════════════════════════════════════════════════════

    /**
     * 终态"已传 = 总量"的**规则复刻**（对应 `captureFinished` 的 bytesDone 分支）。
     *
     * ⚠️ 与 `simulateProgressMerge` 同一限制：`captureFinished` 是 **private**，
     * JVM 单测够不到 ⇒ 这里复刻规则。**它只证明"规则对"，不证明"生产用了它"** ——
     * 后一半由下面的源码级断言 [finishedBytes rule is wired with isClean] 负责。
     */
    private fun finishedBytesDone(
        opBytesDone: Long,
        opBytesTotal: Long,
        progressIndivisible: Boolean,
        kind: FileContextMenuState.FinishedKind,
        bytesCompleted: Boolean,
    ): Long = if (
        bytesCompleted && kind == FileContextMenuState.FinishedKind.DONE &&
        progressIndivisible && opBytesTotal > 0
    ) {
        opBytesTotal
    } else {
        opBytesDone
    }

    /**
     * ① **单文件干净成功 ⇒ 完成态显示「858MB / 858MB」**，不是「0B / 858MB」。
     *
     * 实机症状：单文件 900MB 传完后显示「0B / 858MB」——
     * **同一行里 0B 与 858MB 同时出现**（A' 已保住总量，但 bytesDone 恒 0）。
     */
    @Test
    fun `a cleanly finished single file shows full bytes not zero`() {
        val done = finishedBytesDone(
            opBytesDone = 0L,
            opBytesTotal = 900_000_000L,
            progressIndivisible = true,
            kind = FileContextMenuState.FinishedKind.DONE,
            bytesCompleted = true,
        )
        assertEquals(
            "⚠️ 单文件干净成功后「已传」仍是 0 ⇒ 显示「0B / 858MB」（声称什么都没传）。",
            900_000_000L,
            done,
        )
        val text = transferDetailBytesText(done, 900_000_000L)
        assertEquals("完成态应显示「已传 = 总量」", "858MB / 858MB", text)
        assertFalse(
            "⚠️ 完成态仍声称 0 字节已传。",
            text.startsWith("0B"),
        )
    }

    /**
     * ② **目录完成态不变**（防"针对单文件的修复误伤目录"）。
     *
     * 目录的 `bytesDone` 本来就是对的（数据层逐条目上报）⇒ 该分支**不得**动它。
     */
    @Test
    fun `a directory finish keeps its own byte count`() {
        val done = finishedBytesDone(
            opBytesDone = 2_000_000L,
            opBytesTotal = 2_000_000L,
            progressIndivisible = false,   // ← 目录是"可分"的
            kind = FileContextMenuState.FinishedKind.DONE,
            bytesCompleted = true,
        )
        assertEquals(
            "⚠️ 目录传输的已传字节被改写了 —— 该分支只该影响单文件（progressIndivisible）。",
            2_000_000L,
            done,
        )
        // 更严格的：即便目录的 done 小于 total，也不得被"收"到 total。
        assertEquals(
            "⚠️ 目录有失败/跳过时，已传字节**不得**被抬到总量（那是说谎）。",
            1_500_000L,
            finishedBytesDone(
                opBytesDone = 1_500_000L,
                opBytesTotal = 2_000_000L,
                progressIndivisible = false,
                kind = FileContextMenuState.FinishedKind.DONE,
                bytesCompleted = true,
            ),
        )
    }

    /**
     * ③ **取消态 ⇒ 不得把已传设成总量**（最危险的一条）。
     *
     * 取消时只传了一部分。若把 `bytesDone` 抬到 `bytesTotal`，就是**说"已传完"** ——
     * 那比「0B」更严重的谎。
     */
    @Test
    fun `a cancelled single file never claims full bytes`() {
        assertEquals(
            buildString {
                appendLine("⚠️ 取消的单文件把「已传」抬到了总量 —— 那是说「已传完」。")
                appendLine("  ⇒ 取消时只传了一部分（且协作式取消还有「最后一块还在写」的窗口）。")
                appendLine("  ⇒ 这比「0B」更严重的谎。")
            },
            0L,
            finishedBytesDone(
                opBytesDone = 0L,
                opBytesTotal = 900_000_000L,
                progressIndivisible = true,
                kind = FileContextMenuState.FinishedKind.CANCELLED,
                bytesCompleted = false,
            ),
        )
    }

    /**
     * ⑤ **单文件校验失败**（`OperationOutcome.Done` 但 `isClean == false`）⇒ 不得声称传完。
     *
     * ## 它守的坑（第四处缺陷真正的危险所在）
     *
     * `FileTransfer.kt:362-372`：单文件校验失败**仍然返回 `OperationOutcome.Done`**
     * （`TransferReport(copied = …, failures = listOf(FailureNote("校验失败：大小不一致…")))`）
     * ⇒ `kind` 仍是 `DONE`。
     *
     * ⇒ 若按 `kind == DONE` 就把已传收到总量 ⇒ 校验失败的文件显示「858MB / 858MB」
     *   ⇒ **声称传完了，而它大小不一致** —— 比「0B / 858MB」更严重的谎。
     */
    @Test
    fun `a checksum-failed single file never claims full bytes`() {
        assertEquals(
            buildString {
                appendLine("⚠️ 校验失败的单文件把「已传」抬到了总量（显示「858MB / 858MB」）：")
                appendLine("  ⇒ 而它大小不一致 ⇒ 这是声称「传完了」的谎。")
                appendLine("  ⇒ 根因：`FileTransfer.kt:362-372` 校验失败仍返回 `OperationOutcome.Done`")
                appendLine("    ⇒ `kind` 仍是 DONE ⇒ **不能**用 kind 判断是否真成功。")
            },
            0L,
            finishedBytesDone(
                opBytesDone = 0L,
                opBytesTotal = 900_000_000L,
                progressIndivisible = true,
                kind = FileContextMenuState.FinishedKind.DONE,   // ← 标签是"成功"
                bytesCompleted = false,                          // ← 但 isClean == false
            ),
        )
    }

    /**
     * ⑥ **单文件跳过**（同名已存在 ⇒ 那个文件根本没传）⇒ 不得声称传完。
     *
     * ## 为什么它与 ⑤ 不是同一条（队长特别加的）
     *
     * "跳过"**不在 `failures` 里** —— 它在 `report.skipped`。
     * ```
     * FileTransfer.kt:129  isClean = skipped.isEmpty() && failures.isEmpty() && !cancelled
     * ```
     * ⇒ 若只判 `failures.isEmpty()`，跳过会漏 ⇒ 显示「858MB / 858MB」而文件没被传。
     * ⇒ 只有 `isClean` 能同时抓住 ⑤ 与 ⑥。
     */
    @Test
    fun `a skipped single file never claims full bytes`() {
        assertEquals(
            buildString {
                appendLine("⚠️ 跳过（同名已存在）的单文件把「已传」抬到了总量：")
                appendLine("  ⇒ 而那个文件**根本没被传** ⇒ 显示「858MB / 858MB」是谎。")
                appendLine("  ⇒ ⚠️「跳过」在 `report.skipped` 里、**不在 failures 里**")
                appendLine("    ⇒ 只用 `failures.isEmpty()` 判断会漏掉这一支。")
                appendLine("    ⇒ 必须用 `isClean`（skipped ∧ failures ∧ !cancelled 三者）。")
            },
            0L,
            finishedBytesDone(
                opBytesDone = 0L,
                opBytesTotal = 900_000_000L,
                progressIndivisible = true,
                kind = FileContextMenuState.FinishedKind.DONE,
                bytesCompleted = false,   // isClean == false（因 skipped 非空）
            ),
        )
    }

    /**
     * ④+源码级：**接线点必须用 `report.isClean`**，不得退化成 `kind == DONE`。
     *
     * ## 为什么必须有源码级这条（与前面同一限制）
     *
     * 上面 5 条测的是**规则复刻**（`finishedBytesDone`），它们证明不了
     * "生产代码真的用了这条规则"。**实测：把生产代码改成只看 kind，
     * 上面 5 条仍然全绿**（因为复刻没变）。
     * ⇒ 所以这里钉**接线形态**：调用点必须传 `outcome.report.isClean`。
     */
    @Test
    fun `finishedBytes rule is wired with isClean`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))

        // ① Done 分支必须传 `outcome.report.isClean`
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `bytesCompleted = outcome.report.isClean`：")
                appendLine("  ⇒ `OperationOutcome.Done` **不代表成功**（校验失败 / 有跳过也是 Done）")
                appendLine("  ⇒ 必须用数据层的 `isClean` 判「是否真成功」，不能用 `kind == DONE`。")
            },
            Regex("""bytesCompleted\s*=\s*outcome\.report\.isClean""").containsMatchIn(src),
        )
        // ② 另两处必须显式 false（取消 / 拒绝都不是"完成"）
        assertEquals(
            buildString {
                appendLine("⚠️ 取消 / 拒绝两处没有显式 `bytesCompleted = false`：")
                appendLine("  ⇒ 若它们继承了「完成」的语义，取消的任务会显示「已传完」。")
            },
            2,
            Regex("""bytesCompleted\s*=\s*false""").findAll(src).count(),
        )
        // ③ 反例：不得出现"只看 kind"的接线
        assertFalse(
            buildString {
                appendLine("⚠️ 接线点写成了 `bytesCompleted = kind == …`（只看标签）：")
                appendLine("  ⇒ 校验失败 / 跳过也是 `Done` ⇒ 会说谎。")
            },
            Regex("""bytesCompleted\s*=\s*(kind|unfinished)""").containsMatchIn(src),
        )
        // ④ 规则内部四个条件必须**同时在实际表达式里**（缺一就可能误伤或说谎）。
        //
        // ⚠️ **这里第一版是假绿**（变异 3 实测抓到）：
        // ```kotlin
        // listOf("bytesCompleted", "FinishedKind.DONE", "progressIndivisible", "bytesTotal > 0")
        //     .forEach { assertTrue(src.contains(it)) }
        // ```
        // 把生产代码里的 `op.progressIndivisible &&` **删掉**（⇒ 目录传输会被误伤），
        // 测试**仍然全绿** —— 因为：
        // ```
        // · `src.contains("progressIndivisible")` 命中的是**注释 / 字段声明 /op.copy 参数**，
        //    而不是"那个条件表达式里还有它"
        // · 这就是本工程反复出现的"**存在但没被读**"假绿（同 `enabled` 定义了从不读）
        // ```
        // ⇒ 改成**钉完整条件表达式**：四个条件必须在同一个 `if (` 里、以 `&&` 相连。
        assertTrue(
            buildString {
                appendLine("⚠️ 收敛条件里缺 `progressIndivisible`（或它被移出了那个 if）：")
                appendLine("  ⇒ 该分支会**误伤目录传输** —— 把目录的已传字节也抬到总量。")
                appendLine("  ⇒ 实测：删掉 `op.progressIndivisible &&` 后，行为层断言**全绿**（假绿）")
                appendLine("    ⇒ 所以必须在这里钉**完整的条件表达式**，不能只查名字出现过。")
            },
            Regex(
                """bytesCompleted\s*&&\s*kind\s*==\s*FinishedKind\.DONE\s*&&\s*op\.progressIndivisible\s*&&\s*op\.bytesTotal\s*>\s*0""",
            ).containsMatchIn(src),
        )
    }

    /**
     * 源码级：合并逻辑必须用 **"是否携带总量"** 判据，不得退化成 **阶段白名单**。
     *
     * ## 为什么钉这个（方案 A' 的核心）
     *
     * 队长原方案是"只在 DONE 时保留旧值"。实测否证：`VERIFYING`(:467) 在 `DONE`(:493)
     * **之前**就把总量打坏了 ⇒ 阶段白名单**必然漏**。
     * ⇒ 而"按阶段白名单"这个方法本身就会漏：**场景会新增**（数据层加阶段），信息语义不变。
     */
    @Test
    fun `byte merge keys on carries-total not on a phase whitelist`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `carriesTotal` 判据：")
                appendLine("  ⇒ 字节数合并必须判「这条事件有没有携带总量」，")
                appendLine("    而不是「这是哪个阶段」（阶段白名单会被新增阶段打破）。")
            },
            Regex("""val carriesTotal\s*=\s*progress\.bytesTotal\s*>\s*0""").containsMatchIn(src),
        )
        assertTrue(
            "`bytesTotal` 必须由 `carriesTotal` 条件化，不得无条件覆盖。",
            Regex("""bytesTotal\s*=\s*if\s*\(\s*carriesTotal\s*\)\s*progress\.bytesTotal\s*else\s*prev\.bytesTotal""")
                .containsMatchIn(src),
        )
        assertTrue(
            buildString {
                appendLine("⚠️ `bytesDone` 没有跟着 `carriesTotal` 条件化：")
                appendLine("  ⇒ 只保留 total 而把 done 打回 0 ⇒ 「0B / 900MB」⇒ **比原来更糟**。")
            },
            Regex("""bytesDone\s*=\s*if\s*\(\s*carriesTotal\s*\)\s*progress\.bytesDone\s*else\s*prev\.bytesDone""")
                .containsMatchIn(src),
        )
        // 反例：不得出现"按阶段白名单"的写法。
        assertFalse(
            buildString {
                appendLine("⚠️ 合并逻辑里出现了**按阶段判断**的写法（`phase == DONE` 之类）：")
                appendLine("  ⇒ 阶段白名单必然漏（VERIFYING 在 DONE 之前就会打坏总量）。")
                appendLine("  ⇒ 应判「事件是否携带总量」（`bytesTotal > 0`），不要枚举阶段。")
            },
            Regex("""carriesTotal\s*=\s*[^\n]*phase""").containsMatchIn(src),
        )
    }

    /**
     * 进度合并的**行为复刻**（只复刻被断言的语义，不复刻 Compose 部分）。
     *
     * ⚠️ 这里**故意重写一份**合并逻辑而不是调生产代码：生产代码在 `runTransfer` 的
     * 协程闭包里（依赖 Scope / Launcher），JVM 单测拿不到。而复刻的风险是"复刻与生产
     * 漂移" ⇒ 所以另有上面那条**源码级**断言钉住生产代码的**形态**（`carriesTotal`）。
     * 两者缺一不可：行为层证明"这条规则是对的"，源码层证明"生产代码真的用了这条规则"。
     */
    private data class ProgressEvent(val phase: String, val bytesDone: Long, val bytesTotal: Long)

    private fun simulateProgressMerge(events: List<ProgressEvent>): ProgressEvent {
        var prev = ProgressEvent(phase = "", bytesDone = 0L, bytesTotal = -1L)
        events.forEach { e ->
            val carriesTotal = e.bytesTotal > 0
            prev = e.copy(
                bytesDone = if (carriesTotal) e.bytesDone else prev.bytesDone,
                bytesTotal = if (carriesTotal) e.bytesTotal else prev.bytesTotal,
            )
        }
        return prev
    }

    /**
     * **t5 在 `FileContextMenuHost.kt` 里的那一块必须完整在场**（0.1.37 t5 补）。
     *
     * ## 为什么需要这条（`FileContextMenuHost.kt` 是**共享文件**）
     *
     * 这个文件被多人改过：t5（我）加详情状态、t3（visual-037）要加幽灵层的尺寸实参。
     * 队长明确说过："若他改完，那个文件的 md5 会变"。
     * ⇒ 而"md5 变了"**无法区分**"他加了 1 个实参"与"他顺手删掉了我的 6 个符号"。
     *
     * 上面的 `both entries write the single display state` 只钉了 3 个点
     * （`openDetail(id)` / `detailFor` 的 `private set` / 宿主的组合位置）。
     * **不够**：`finishedTransfer` / `FinishedKind` / `captureFinished` / `closeDetail`
     * 任缺一个，详情弹窗要么没有终态、要么关不掉、要么把取消显示成"已完成" ——
     * 而上面那 3 条**全部仍然绿**。
     *
     * ⇒ 这条把**我加的那一整块**列成清单，逐个断言在场。它不关心文件里别的东西
     *   （别人加多少实参都不影响），只在**我的块被人削掉**时红。
     *
     * ⚠️ 若将来确实要重构这块（例如把状态挪进独立类），**改这份清单指向新位置**，
     *    不要删断言 —— "详情要能打开/关闭/显示终态"这条产品约束没有变。
     */
    @Test
    fun `the t5 detail block survives edits by other members`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))

        // 逐个点名：每个符号**都必须有定义**（不是"名字出现过"）。
        //
        // ⚠️ 判据必须**钉到分隔符**，不能用 `contains("fun captureFinished")`。
        //
        // ## 这是一次实测的假绿（变异 F，已抓到并修掉）
        //
        // 第一版用的就是 `src.contains(needle)`，`needle = "fun captureFinished"`。
        // 把那个函数改名成 `captureFinishedX`（模拟"别人顺手改名"）后：
        // ```
        // "fun captureFinishedX(...)" .contains("fun captureFinished") == true   ← 前缀匹配！
        // ⇒ 测试**仍然绿**（而符号已经不存在了）
        // ```
        // 这正是本工程反复出现的**前缀匹配假绿**（队长在 t57 上记过一次同类：
        // `show = expanded` 用前缀匹配会让 `show = expanded && entered` 也绿）。
        //
        // ⇒ 现在每条都用**正则 + 分隔符**：符号名后面必须紧跟
        //   `(`（函数）/ 空格 + `:`（属性）/ ` {`（枚举）这类**边界**。
        val required = listOf(
            // 显示态（唯一真值：两个入口都只写它）
            Regex("""var\s+detailFor\s*:""") to
                "`detailFor` —— 详情弹窗的唯一显示态；缺了它弹窗永远不会出现",
            // 终态快照（判据③：完成后要能显示 ~1.2s）
            Regex("""var\s+finishedTransfer\s*:""") to
                "`finishedTransfer` —— 终态快照；缺了它 100% 那一帧看不见",
            // 三档终态（压成布尔会让 Refused 落进「已完成」⇒ UI 说谎）
            Regex("""enum\s+class\s+FinishedKind\s*\{""") to
                "`FinishedKind` —— 三档终态；缺了它取消/失败会被说成「已完成」",
            // 两个入口的唯一落点
            Regex("""fun\s+openDetail\s*\(""") to
                "`openDetail` —— 两个入口（自动弹出 / 点任务行）都调它；缺了弹窗打不开",
            // 关窗（且只清显示态）
            Regex("""fun\s+closeDetail\s*\(\s*\)""") to
                "`closeDetail` —— 点空白只隐藏；缺了弹窗关不掉",
            // 终态捕获（必须在摘 runningOperations 之前）
            Regex("""fun\s+captureFinished\s*\(""") to
                "`captureFinished` —— 终态捕获；缺了详情在退场期会退回「运行中」",
        )
        required.forEach { (pattern, why) ->
            assertTrue(
                buildString {
                    appendLine("⚠️ `FileContextMenuHost.kt` 里找不到 $pattern：")
                    appendLine("  ⇒ $why")
                    appendLine("  ⇒ 这是 t5 加的那一块。若被别的改动削掉（该文件是共享文件），")
                    appendLine("    症状是**详情弹窗静默出问题**，而上面那几条入口断言可能仍然绿。")
                    appendLine("  ⚠️ 判据钉到分隔符（`(` / `:` / `{`）—— 前缀匹配会让改名后的符号也算绿。")
                },
                pattern.containsMatchIn(src),
            )
        }

        // 详情宿主必须以**同一个** state 对象为参数（判据⑥：不是第二个显示态）。
        assertTrue(
            "⚠️ 详情宿主没有接 `state = state` —— 它必须读**同一个**状态对象，否则就是两个显示态。",
            Regex("""FileTransferDetailHost\(\s*state\s*=\s*state""").containsMatchIn(src),
        )

        // 入口 A 必须在**任务入表之后**才 openDetail（否则宿主读不到 op ⇒ 弹窗不出现）。
        //
        // ⚠️ 判据钉"顺序"，不是"存在"：`openDetail(id)` 存在但有 3 种写法会静默失效：
        //   · 放在 `runningOperations = runningOperations + (...)` **之前** ⇒ 读不到 op
        //   · 放在 `scope.launch { }` **之内** ⇒ 首帧没有显示态
        //   · 放在 try/catch 的 catch 里 ⇒ 正常路径不弹
        val runTransfer = functionBody(src, "private fun runTransfer(")
        assertTrue("找不到 `runTransfer` 函数体", runTransfer.isNotBlank())
        val insertAt = runTransfer.indexOf("openDetail(id)")
        val tableAt = runTransfer.indexOf("runningOperations = runningOperations + (")
        val launchAt = runTransfer.indexOf("scope.launch")
        assertTrue("`runTransfer` 里没有 `openDetail(id)` ⇒ 入口 A 缺失", insertAt >= 0)
        assertTrue(
            buildString {
                appendLine("⚠️ `openDetail(id)` 被放在了**任务入表之前**：")
                appendLine("  ⇒ 那一刻 `runningOperations[id]` 还不存在 ⇒ 宿主读不到 op ⇒ **弹窗不出现**。")
            },
            tableAt >= 0 && insertAt > tableAt,
        )
        assertTrue(
            buildString {
                appendLine("⚠️ `openDetail(id)` 被放在了 `scope.launch` **之内**：")
                appendLine("  ⇒ 协程还没跑到那一刻的首帧里没有显示态（且取消路径会跳过它）")
                appendLine("  ⇒ 必须写在 launch **之前**（同步，与任务入表同一帧）。")
            },
            launchAt >= 0 && insertAt < launchAt,
        )
    }


    @Test
    fun `the detail sheet dismisses by outside tap or drag without a close button`() {
        val src = stripComments(readSource("ui/components/CuTransferDetailPanel.kt"))
        assertTrue(src.contains("CuGlassBottomSheet("))
        assertTrue(src.contains("onDismiss = state::closeDetail"))
        assertFalse(src.contains("PropertyCloseButton("))
        assertTrue(src.contains("onDismissRequest = onDismiss"))
        assertTrue(src.contains("onDismissed = onDismissFinished"))
        assertFalse(src.contains("CuGlassMorphPanel("))
        assertFalse(src.contains("CuGlassMenuRegistrar("))
        assertFalse(src.contains("Popup("))
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑧ 守门自身的**变异实测**（防止"写了但永远不会红"）
    //
    // ⚠️ 本节记录的是**真跑出来的**结果，不是推演。每个变异都改完→跑→恢复→`diff` 验证。
    // ═══════════════════════════════════════════════════════════════

    /**
     * 上面几条源码级守门的**变异记录**（0.1.37 t5，实测，不是推测）。
     *
     * ## 为什么把变异记录写进测试文件
     *
     * 本工程的教训：`PathSafetyTest` 16 条全绿，但它测的函数**零调用点**；
     * 同理，一条源码级断言可以"写了、绿着、永远不会红"（比如在剥过注释的源码上查
     * 注释里的 TODO —— 恒真）。**只有实际造一次缺陷、看它红，才知道它是活的。**
     *
     * ## 实测结论（三次变异，跑的是本文件）
     *
     * | 变异 | 期望 | 实测 |
     * |---|---|---|
     * | A. `{ id -> … }` 改名成 `{ taskId -> … }`（**排版级**，功能完全正确） | ✅ **必须绿** | **绿**（旧版字面量断言会在这里误报红） |
     * | B. 退回 0.1.36 的 TODO 占位注释（lambda 体里只剩一句 TODO） | ❌ 必须红 | **红**（`the task panel entry is wired…`） |
     * | C. 功能接好了，但 lambda 里**留一条 TODO 注释** | ❌ 必须红 | **红**（证明那条 TODO 断言查的是**原文**、不是死断言） |
     *
     * ⇒ 净效果：**该绿的绿（排版自由），该红的一个不漏（真缺陷）**。
     * 这正是第一版按整行字面量钉的时候做不到的 —— 那时 A 也会红。
     *
     * ⚠️ 变异 C 是专门为"假绿"设计的：若把 TODO 那条写成查 `stripComments` 后的源码，
     * 它会**恒真**（TODO 在注释里，剥完就没了），而没人会发现。
     */
    @Test
    fun `the wiring guard is mutation tested so it is not a dead assertion`() {
        // 这条本身不断言生产代码，它断言的是**上面那条守门的形态**：
        // ① 必须有一份"原文"用于查注释里的 TODO；
        // ② 不得再把 lambda 的参数名写进正则（那是排版，不是判据）。
        val src = stripComments(readUnder("app/src/test", "ui/components/TransferDetailPanelTest.kt"))
        assertTrue(
            "⚠️ 接线守门没有读**原文**（`raw`）—— 查注释里的 TODO 必须用原文，否则恒真。",
            Regex("""val raw = readSource\("ui/browser/BrowserScreen\.kt"\)""").containsMatchIn(src),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 接线守门又把 lambda **参数名**钉进了正则：")
                appendLine("  ⇒ 参数名是**排版**，改名不应让守门红（实测变异 A 必须绿）。")
                appendLine("  ⇒ 判据只该问：`onOpenDetail` 存在 ∧ 指向 `fileMenu.openDetail(…` ∧ 非空 ∧ 无 TODO。")
            },
            Regex("""onOpenDetail\s\*=\s\*\\\{\s\*id\s\*->""").containsMatchIn(src),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 工具
    // ═══════════════════════════════════════════════════════════════

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String =
        readUnder("app/src/main", relative)

    /**
     * 读源码树下的文件（[root] 取 `app/src/main` 或 `app/src/test`）。
     *
     * ## ⚠️ `root` 里**不要写成带星号的形式**（这是本文件真实踩过的坑，已隔离实测）
     *
     * Kotlin 的块注释**可以嵌套**。若在 KDoc 里写 `app/src/` 紧跟两个 `*`
     * （三字符连起来 = 嵌套注释的开标记），它会在这里**开一个嵌套注释** ⇒
     * 本 KDoc 的收尾被当成**内层**收尾 ⇒ 外层一路吞到**下一处**注释收尾为止
     * ⇒ 后面几十行成员函数被当成注释吃掉。
     *
     * **实测（隔离实验，两次）**：
     * ```
     * 只在 KDoc 里放回 `app/src/` + `**`（其余一字不动）
     *   ⇒ compileDebugUnitTestKotlin 失败，44 条错误，
     *     全部指向**文件末尾的辅助函数**（`Unresolved reference 'stripComments'` 等）
     *   ⇒ 根因在**几百行之前的一行 KDoc** —— 极具误导性
     * 把它改掉（其余一字不动）
     *   ⇒ BUILD SUCCESSFUL，0 错误
     * ```
     * ⚠️ 同时**排除**了一个错误归因：有人说根因是"原始字符串引号是奇数"
     * （本文件 [transferDetailTitle] 那条正则有此形态）。隔离实验证明
     * **在保留那个奇数引号的情况下编译是成功的** ⇒ 那不是根因。
     * （但那个写法仍有**歧义**，已单独改成普通转义字符串，见该处注释。）
     *
     * ⇒ 结论：**KDoc / 注释里不要贴带注释定界符的内容** ——
     *   既包括 `**`（通配路径），也包括 `/*` … `*/`（示例代码片段）。
     *
     * ## 为什么需要 [root] 参数（0.1.37 t5 补）
     *
     * 上面那条"守门自身形态"的断言要读**本文件**（它在 `app/src/test` 下），
     * 而第一版 `readSource` 把根硬编码成 `app/src/main` ⇒ 报
     * 「源码文件不存在：…/app/src/main/kotlin/com/cufiles/ui/components/TransferDetailPanelTest.kt」。
     *
     * ⇒ 这条本身也是个小教训：**测试读源码时，"读谁"必须和"它在哪个 sourceSet"分开**，
     * 否则只能读 main，而"守门自己的形态"恰恰在 test 里。

     */
    /**
     * 路径末尾是否**同一段连续出现了两次**（0.1.38 t7，FAIL-1 的形态判据）。
     *
     * ## 为什么用"形态"而不是"精确值"断言
     *
     * 精确断言 `fromPath == sourcePath` 已经能抓住当前缺陷；但**形态断言**多守一层：
     * 若将来有人改了拼法（例如改用 `Paths.join`、或加了前缀），
     * "名字出现两次"这个**症状**仍然会被抓住 —— 而精确断言那时会红在"值不同"，
     * 报错信息**不会告诉你"是重复拼接"**。
     *
     * ## 例
     * ```
     * "/a/b/huge.bin/huge.bin"  ⇒ true   （FAIL-1 的实测形态）
     * "/a/b/huge.bin"           ⇒ false
     * "/a/b/b"                  ⇒ true   （相邻同名目录，同样是重复）
     * "/a/x/y"                  ⇒ false
     * ```
     */
    private fun endsWithDuplicatedSegment(path: String): Boolean {
        val parts = path.trimEnd('/').split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return false
        return parts[parts.size - 1] == parts[parts.size - 2]
    }

    private fun readUnder(root: String, relative: String): String {
        val f = File(repoRoot, "$root/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun `the bottom dialog retains the last frame until dismissal finishes`() {
        val src = stripComments(readSource("ui/components/CuTransferDetailPanel.kt"))
        assertTrue(src.contains("val shown = current ?: lastHeld") && src.contains("if (shown == null && packing == null) return"))
        assertTrue(src.contains("if (state.detailFor == null && state.packing == null)") && src.contains("lastHeld = null") && src.contains("heldDraft = null"))
        assertTrue(src.contains("onDismissFinished = onDismissFinished"))
        assertTrue(src.contains("if (state.detailFor == finishedId) state.closeDetail()"))
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    /** 取某个函数**体**（从声明后的第一个 `{` 到配对的 `}`）。 */
    // ═══════════════════════════════════════════════════════════════
    //   0.1.42 t3（用户第 3 项）：**删除也要同款详情**
    // ═══════════════════════════════════════════════════════════════

    /**
     * ⑦ 删除 ⇒ **弹出详情**（与复制/移动同一个 `detailFor` / 同一个宿主）。
     *
     * ## 用户原话
     * > 「貌似删除文件没有详细信息显示，加上（就是复制/移动文件时那个同款）」
     *
     * ## 改前是什么样（本条的"反例"就是 0.1.41 的实现）
     * ```kotlin
     * fun deleteConfirmed(slot: Slot, entry: FileEntry) {
     *     scope.launch { launcher.delete(...) }     // ← 一个详情都不弹
     * }
     * ```
     * ⇒ 本条断言 `detailFor` 立刻变成"新任务的 id" ⇒ 改前必然红。
     *
     * ## ⚠️ 断言为什么读 `finishedTransfer` 兜底（这条我第一版写错，实测纠正）
     *
     * 桩仓库的 `delete` **同步成功**，而 scope 是 `Dispatchers.Unconfined`
     * ⇒ `scope.launch` 内联跑到第一个真挂起点时**整个删除就做完了**
     * ⇒ 断言执行时 `runningOperations[id]` **已经摘掉**（这是**正确**行为：
     *   终态由 `finishedTransfer` 承载，与复制的收尾完全同一条时序）。
     *
     * 第一版只读 `runningOperations[id]` ⇒ 假红。**假红也是假结论**：
     * 它会让人以为"删除没入表"，而真相是"入表了、也已经正常收尾了"。
     * ⇒ 正确断言：`detailFor` 是**新 id**，且那个 id 的 op（运行中**或**终态快照）
     *   带 `delete = true`。
     *
     * 而"改前会不会红"不受影响：改前 `detailFor` **恒为 null** ⇒ 第一条就红。
     */
    @Test
    fun `deleting opens the detail just like a copy`() = runBlocking {
        val state = state()
        assertNull("删除之前不该有详情", state.detailFor)

        state.deleteConfirmed(Slot.LEFT, entry())

        val id = state.detailFor
        assertNotNull(
            "⚠️ 删除**没有**弹出详情 —— 用户第 3 项报的就是这条。" +
                "删除必须与复制/移动共用 `detailFor` + `FileTransferDetailHost`（同一个组件）。",
            id,
        )
        // 运行中那一格 **或** 终态快照（同步完成的桩会立刻走到后者，见上面的 KDoc）。
        val op = state.runningOperations[id!!] ?: state.finishedTransfer?.operation?.takeIf { it.id == id }
        assertNotNull(
            "详情打开了，但 `runningOperations` 与 `finishedTransfer` 里都没有这个 id ⇒ 内容会是空白",
            op,
        )
        assertTrue("删除的 op 必须标记 `delete = true`（否则内容按复制排版：显示「到 …」）", op!!.delete)
    }

    /**
     * ⑧ 删除的**字段集**：没有「到」、没有百分比、字节行换「类型」。
     *
     * ## 为什么这三条要分开断（而不是只断 `delete == true`）
     *
     * `delete = true` 只是**数据**；真正影响用户看到什么的是下面三处派生：
     * ```
     * ① percent 必须是 -1  ⇒ 顶部不显示百分比（删除没有分母）
     * ② toPath 不得被渲染  ⇒ 源码级：内容层必须按 op.delete 分支
     * ③ 字节行换 entrySummary ⇒ 否则会显示「已传输 0B」（那是复制的话术）
     * ```
     * ⇒ 只断 ① 会让"UI 仍然渲染「到」"漏网；只断 ② 会让「已传输 0B」漏网。
     */
    @Test
    fun `delete has no percentage and no destination`() {
        val del = FileContextMenuState.RunningOperation(
            id = 9L,
            label = TransferDetailText.DeletingTitle,
            phase = TransferDetailText.DeletingPhase,
            bytesDone = 0L,
            bytesTotal = -1L,
            currentName = "a.txt",
            sourcePath = "/storage/emulated/0/cufiles-t42/src/a.txt",
            delete = true,
            entrySummary = transferDetailEntrySummary(isDirectory = false, sizeBytes = 41_600L),
            progressIndivisible = true,
        )
        assertEquals(
            "⚠️ 删除显示了百分比 —— 删除是**一次 unlink**，没有「已删 N/M」这个分母，显示任何百分比都是编造。",
            -1,
            del.percent,
        )
        assertNull(
            "⚠️ 删除渲染了百分比文案 —— 见上，删除没有分母。",
            transferDetailPercentText(del.percent),
        )
        assertEquals(
            "删除的标题必须是「正在删除」",
            TransferDetailText.DeletingTitle,
            del.label,
        )
    }

    /** ⑨ **类型行**纯函数：文件带大小、目录不带、未知大小不写 0B。 */
    @Test
    fun `entry summary says type and never invents a size`() {
        assertEquals("文件 · 40.6KB", transferDetailEntrySummary(false, 41_600L))
        assertEquals(
            "⚠️ 目录写了字节数 —— 目录的 size 在 `FileEntry` 里是 -1，" +
                "任何数字都是编造（且「计算中」也不是这个函数的职责）。",
            EntrySummaryDirectoryLabel,
            transferDetailEntrySummary(true, 41_600L),
        )
        assertEquals(
            "⚠️ 大小未知时写了 `0B` —— 0 是一个具体值，会读成「空文件」。",
            EntrySummaryFileLabel,
            transferDetailEntrySummary(false, -1L),
        )
    }

    /**
     * ⑩ 源码级（**删除不得退化回"没有详情"**）：`deleteConfirmed` 必须
     * 走 `openDetail(id)` 且 `id` 来自 `nextTransferId++`。
     *
     * ## 为什么纯行为断言不够
     *
     * 上一条 ⑦ 用 Unconfined 取"第一帧"，它能抓到"完全不弹"。
     * 但抓不到"弹了、但用的不是新 id"（例如复用上一次的 id ⇒ 详情显示**别人的任务**）。
     * ⇒ 这里钉构造形态：`nextTransferId++` 之后必须 `openDetail(id)`。
     */
    @Test
    fun `delete wires a fresh id into openDetail`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        val body = functionBody(src, "fun deleteConfirmed(")
        assertTrue("找不到 `fun deleteConfirmed(` —— 若改名，本守门需同步", body.isNotBlank())
        assertTrue(
            "⚠️ deleteConfirmed 没有分配新 id（`nextTransferId++`）：" +
                "复用旧 id 会让详情显示**上一个任务**。",
            Regex("""nextTransferId\+\+""").containsMatchIn(body),
        )
        assertTrue(
            "⚠️ deleteConfirmed 没有 `openDetail(id)` —— 删除就又没有详情了（用户第 3 项）。",
            Regex("""openDetail\(id\)""").containsMatchIn(body),
        )
        assertTrue(
            "⚠️ 删除的 op 没有标记 `delete = true` —— 内容层会按复制排版（显示「到 …」）。",
            Regex("""delete\s*=\s*true""").containsMatchIn(body),
        )
    }

    /**
     * ⑪ 源码级（**字段集按操作类型切换**，不是硬塞）：内容层必须按 `op.delete` 分支。
     *
     * ## 它防的**具体**缺陷
     * ```
     * 若内容层无脑渲染「从 … / 到 …」两行
     *   ⇒ 删除时「到」那行会显示 toPath = joinPath("", "") = "" ⇒ 一个空行
     *   ⇒ 用户看到一张有四行的卡片，最后一行是空白 —— 比不给详情更奇怪
     * ```
     */
    @Test
    fun `content switches the path section by operation type`() {
        val src = stripComments(readSource("ui/components/CuTransferDetailPanel.kt"))
        assertTrue(
            "⚠️ 内容层没有按 `op.delete` 切换路径区 —— 删除会渲染一个空白的「到」行。",
            Regex("""if\s*\(\s*op\.delete\s*\)\s*\{""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 内容层没有按 `op.delete` 切换字节行 —— 删除会显示「已传输 0B」。",
            Regex("""if\s*\(\s*op\.delete\s*\)""").containsMatchIn(src),
        )
        assertTrue(
            "删除的类型行必须读 `entrySummary`（不是 bytesText）。",
            Regex("""op\.entrySummary""").containsMatchIn(src),
        )
    }

    private fun functionBody(src: String, declaration: String): String {
        val i = src.indexOf(declaration)
        if (i < 0) return ""
        val braceStart = src.indexOf('{', src.indexOf(')', i))
        if (braceStart < 0) return ""
        var depth = 0
        for (j in braceStart until src.length) {
            when (src[j]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(braceStart, j + 1)
                }
            }
        }
        return ""
    }
}
