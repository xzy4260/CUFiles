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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.24 t14 ①：点击分派的**默认出口必须"会说话"**（队长要求的守门）。
 *
 * ## 它守的具体判据（本轮自己立的）
 *
 * > **判据：默认实现会不会让功能静默消失、且用户无从发现？**
 * >
 * > | 默认值 | 漏传后果 | 判定 |
 * > |---|---|---|
 * > | `remoteEndpointOf = { null }` | 静默失去防自身判据（实测丢 4 项）| **禁止** |
 * > | `phase = Idle` | 指示器永不渲染 | **禁止** |
 * > | **`onOpenInEditor` / `onOpenUnknown`** | **它 `onMessage(…)` ⇒ 用户看得到** | **允许** |
 *
 * ## 为什么必须有这条测试
 *
 * **没有它，判据只活在 KDoc 里。** 下一个人把默认值改成 `{}`（静默）时，
 * 编译照过、行为变成"点了完全没反应"，而**没有任何测试会红** ——
 * 那正是本轮反复出现的第五类缺陷（静默失败）。
 *
 * ## 为什么它测的是"默认值"而不是"生产实现"
 *
 * 生产宿主（`BrowserScreen`）显式传了真实现；**默认值只服务 `CuFilePickerActivity`**
 * （禁改文件，且选择器没有"进编辑器"语义）。
 * ⇒ 所以这里**不传那两个参数**，测的正是"漏传时的行为"。
 */
class EditorOpenerDefaultTest {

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

    private val root = Paths.PRIMARY_STORAGE

    /** 隔离临时目录（`@After` 清理；不碰用户真实文件）。 */
    private val tempDir: java.io.File = java.nio.file.Files.createTempDirectory("t14-editor").toFile()

    @org.junit.After
    fun cleanup() {
        tempDir.deleteRecursively()
    }

    private fun loc(path: String) = FileLocation.LocalPath.of(path)

    /**
     * 构造状态。
     *
     * ## ⚠️ 为什么这里要 `runBlocking` 把调度器"钉住"
     *
     * `openEntry` 里的三岔是 `scope.launch { probeOpenKind(…) … }` —— 而
     * `probeOpenKind` 内部还有 `withContext(Dispatchers.IO)`（它要读文件头）。
     * **在 `Unconfined` 下那次 `withContext` 会真的切到 IO 线程** ⇒ 断言执行时
     * 提示还没写进 `messages` ⇒ 表现为 `messages=[]`。
     *
     * **⇒ 这不是实现的缺陷，是测试没有等协程。** 所以这里用 `runBlocking` 的
     * 上下文构造 scope，并在每个用例后让调度器跑完（见 [drain]）。
     *
     * ⚠️ 而这也是一条值得记的判据：**「异步出口的测试必须等它结束」** ——
     * 否则会得到"实现正确但断言为空"的假红（与 GIGO 的假绿互为镜像）。
     */
    private fun state(messages: MutableList<String>): BrowserState = BrowserState(
        navigator = DualPaneNavigator(loc(root), loc(root), Slot.LEFT),
        repository = EmptyRepository(),
        scope = scope,
        onMessage = { messages += it },
        // ⚠️ 刻意**不传** onOpenInEditor / onOpenUnknown ⇒ 走默认实现
    )

    /**
     * 用例共用的作用域。
     *
     * 用 **`Dispatchers.Default`** 而不是 `Unconfined`：`Unconfined` 会在
     * `withContext(Dispatchers.IO)` 处真的切走，导致断言时提示还没写入。
     * 用 Default 则明确"这是后台执行"，测试用 [awaitMessages] 等它。
     */
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default)

    /**
     * 等协程把提示写进 [messages]（最多 [timeoutMs]）。
     *
     * ## 为什么测试必须等
     *
     * `openEntry` 的三岔是异步的（`scope.launch` + `withContext(IO)` 读文件头）。
     * 不等就会得到 `messages=[]` —— 那是**"实现正确但断言为空"的假红**，
     * 与 GIGO 的假绿互为镜像。
     */
    private fun awaitMessages(messages: MutableList<String>, timeoutMs: Long = 2_000L): List<String> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (messages.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20)
        }
        return messages.toList()
    }

    /**
     * **真实**的临时文本文件条目。
     *
     * ## 为什么必须是真实文件（0.1.27 起）
     *
     * `fileops` 把 `.txt` 移进了 `WEAK_TEXT_EXTENSIONS`
     *（理由：`.txt` 里**可能是二进制**，不能凭扩展名判 TEXT）
     * ⇒ `decideByName` 对 `.txt` 返回 `null` ⇒ 落到**嗅探**。
     * 而嗅探**要真的读文件头**（`TextOpenPolicy.readHead` 直接读磁盘）。
     *
     * ⇒ 若仍用"假的路径 + `mimeType = text/plain`"，嗅探读不到 ⇒ `UNKNOWN`。
     * **而那是测试脚手架的问题，不是实现的问题**（与 GIGO 同族）。
     *
     * ⚠️ 用 `createTempDirectory`：**只用隔离临时目录**，不碰用户真实文件。
     */
    private fun realTextEntry(dir: java.io.File, name: String = "note.txt"): FileEntry {
        val f = java.io.File(dir, name)
        f.writeText("editor opener test\n")
        return FileEntry(
            id = f.absolutePath,
            name = name,
            path = f.absolutePath,
            isDirectory = false,
            size = f.length(),
            lastModified = f.lastModified(),
            hidden = false,
            mimeType = null,   // 让它走**嗅探**（`fileops` 的 WEAK_TEXT 判据）
        )
    }

    /**
     * **文本文件 + 默认出口** ⇒ 必须说出"编辑器尚未接入"，**不能静默**。
     *
     * 这是本文件的核心断言：默认值可以存在，但**它必须让用户看见**。
     */
    @Test
    fun `the default editor opener tells the user instead of doing nothing`() {
        val messages = mutableListOf<String>()
        val s = state(messages)

        s.openEntry(Slot.LEFT, realTextEntry(tempDir))
        val seen = awaitMessages(messages)

        assertTrue(
            "默认的 onOpenInEditor **必须**给用户一条可见的提示 —— " +
                "若这里为空，说明它退化成了 `{}`（静默），" +
                "用户点文本文件会看到「完全没反应」（本轮第五类缺陷）。实际 messages=$seen",
            seen.isNotEmpty(),
        )
        assertTrue(
            "提示里必须含「尚未接入」这类**可理解的说明**（用户原话：不能执行的动作要说明原因），" +
                "实际=$seen",
            seen.any { "尚未接入" in it },
        )
        // 提示里应带文件名 —— 用户需要知道是哪个文件
        assertTrue(
            "提示应点名具体文件（用户要确认他点的是哪个），实际=$seen",
            seen.any { "note.txt" in it },
        )
    }

    /**
     * **判不出来（UNKNOWN）+ 默认出口** ⇒ 必须说出"两个选择将在后续提供"。
     *
     * ## 为什么是"两个选择"这句，而不是"打不开"
     *
     * 用户原话：「无法确定时提供『**作为文本打开**』和『**使用其他应用打开**』，
     * **不擅自用乱码覆盖文件**」。
     *
     * 本轮两个选择都还没落地，**但必须把这件事告诉用户** ——
     * 含糊一句"打不开"会让用户以为"这个文件永远打不开"，而实际上只是**功能未接入**。
     *
     * @return 构造一个"判不出来"的条目：无扩展名白名单命中、无 MIME、且内容是
     *   非 UTF-8 字节（这样 `TextOpenPolicy.decideByName` 返回 null、
     *   `classifySniffed` 返回 UNKNOWN）。为免真读文件，这里用 `size > 0` 且
     *   **无扩展名无 MIME** —— 走嗅探；而 `EmptyRepository` 场景下文件不存在 ⇒
     *   `readHead` 返回 null ⇒ `UNKNOWN`。
     */
    @Test
    fun `an unreadable file is refused with a specific reason`() {
        val messages = mutableListOf<String>()
        val s = state(messages)

        // 无扩展名、无 MIME、非空 ⇒ decideByName 返回 null ⇒ 走嗅探 ⇒ 文件不存在 ⇒ UNKNOWN
        val opaque = FileEntry(
            id = Paths.join(root, "opaque"),
            name = "opaque",
            path = Paths.join(root, "opaque"),
            isDirectory = false,
            size = 64,
            lastModified = 0L,
            hidden = false,
            mimeType = null,
        )
        s.openEntry(Slot.LEFT, opaque)
        val seen = awaitMessages(messages)

        assertTrue("出口不能静默（实际 messages=$seen）", seen.isNotEmpty())
        // 0.1.27：**不存在的文件** 走 `OpenRoute.Refused`（带具体原因），不是 `AskUser`。
        //
        // ## 为什么这比"两个选择"更对
        //
        // 一个读不到的路径，"作为文本打开"也打不开 ⇒ **给原因比给选择更诚实**。
        // 用户原话是「无法确定时提供……」—— 而这里**不是"无法确定"，是"确定读不到"**
        //（`Refused.userReason` 明确说"没有权限或文件已不存在"）。
        assertTrue(
            "读不到的文件应给**具体原因**（`Refused.userReason`），而不是含糊一句" +
                "「暂不支持」，也不是硬塞两个打不开的选项。实际=$seen",
            seen.any { "无法读取" in it || "不存在" in it || "权限" in it },
        )
    }

    /**
     * **明确定为二进制** ⇒ 提示"不是文本"，且**不该**提"作为文本打开"。
     *
     * 三态要真正区分开：若 BINARY 也提示两个选择，那三态就退化成两态了。
     */
    @Test
    fun `a binary file is refused with a reason and no false choices`() {
        val messages = mutableListOf<String>()
        val s = state(messages)

        val png = FileEntry(
            id = Paths.join(root, "pic.png"),
            name = "pic.png",
            path = Paths.join(root, "pic.png"),
            isDirectory = false,
            size = 1024,
            lastModified = 0L,
            hidden = false,
            mimeType = "image/png",
        )
        s.openEntry(Slot.LEFT, png)
        val seen = awaitMessages(messages)

        assertTrue("二进制也要说明原因（用户要求：不能执行的动作说明原因）", seen.isNotEmpty())
        // 0.1.27：`FileOpenRouter` 把"明确不是文本"路由到 `OpenRoute.External`
        // ⇒ 默认出口给的是**「需要用其他应用打开」**（比旧的"不是文本，暂不支持"更接近用户判据）。
        // N-11（t31）：默认实现已改成**说实话** ——
        // 它不再承诺"后续版本"，而是说「**未接入外部打开（宿主未传 onOpenExternal）**」。
        //
        // ⚠️ 本用例**不传** `onOpenExternal` ⇒ 走的正是默认实现 ⇒ 期望那句实话。
        // （生产路径由 `BrowserScreen` 传真实实现 ⇒ 会真的打开，见 `ExternalOpenWiringGuardTest`。）
        assertTrue(
            "明确不是文本 ⇒ 默认出口应**如实说「未接入外部打开」**（而不是含糊的" +
                "「暂不支持」，也不再承诺「后续版本」）。实际=$seen",
            seen.any { "未接入外部打开" in it },
        )
        assertTrue(
            "⚠️ 二进制**不该**给出「作为文本打开」的选择 —— 那会让三态退化成两态，" +
                "并且诱导用户把图片当文本打开。实际=${messages}",
            seen.none { "作为文本打开" in it },
        )
    }

    /** 目录仍然走"进入目录"，不受三岔影响（回归保护）。 */
    @Test
    fun `directories still navigate and never hit the three-way dispatch`() {
        val messages = mutableListOf<String>()
        val s = state(messages)
        val dir = FileEntry(
            id = Paths.join(root, "sub"),
            name = "sub",
            path = Paths.join(root, "sub"),
            isDirectory = true,
            size = -1,
            lastModified = 0L,
            hidden = false,
        )
        s.openEntry(Slot.LEFT, dir)

        // 进入目录成功 ⇒ 当前位置变了、且**没有**任何"打不开"的提示
        assertEquals(
            "目录必须真的进去（三岔不该拦住目录）",
            loc(Paths.join(root, "sub")),
            s.current(Slot.LEFT),
        )
        assertTrue(
            "进目录不该产生任何提示，实际=$messages",
            messages.none { "尚未接入" in it || "不是文本" in it },
        )
    }
}
