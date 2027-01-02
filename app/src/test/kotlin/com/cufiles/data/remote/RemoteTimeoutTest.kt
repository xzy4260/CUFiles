package com.cufiles.data.remote

import com.cufiles.core.FileLocation
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * **「一直转圈」的守门测试**（0.1.24 用户第 ① ⑤ 条）。
 *
 * ## 这个文件在守什么（一句话：**到点必须返回**）
 *
 * 用户原话：*「网络存储一直转圈」*。改前的三处代码（`connect()` / `list()` /
 * `isAlive()` 探活）**都没有上界**。这个文件用**真的会挂住的假客户端**证明：
 *
 * | 场景 | 改前的行为 | 这里断言的行为 |
 * |---|---|---|
 * | 服务器不回 handshake | 永不返回 | ≤ 预算 + 余量后返回 `Failed` |
 * | 服务器不回 LIST | 永不返回 | ≤ 预算 + 余量后返回失败 |
 * | 服务器不回 NOOP（探活） | 永不返回 | 视为已死 → 重建 |
 * | 超时后 socket 还开着 | — | **确实被 close 了**（否则线程/socket 泄漏） |
 *
 * ## 为什么不能只断言"返回了失败"
 *
 * 因为**失败本来就会返回**（只要服务器回一个错误码）。真正要钉的是
 * **"服务器什么都不回"时也会返回** —— 所以这里的 fake 用的是
 * `delay(...)` / 忙等，而不是 `Result.failure(...)`。测一个"服务器回了错误"
 * 是测不出本轮这个 bug 的。
 *
 * ## 为什么每次都要 `RemoteTimeouts.resetForTest()`
 *
 * `listTimeoutOverrideMs` 是 `object` 上的可变字段（单例），串一条就会让
 * 下一条测试的超时预算变成上一条的毫秒数 —— 那种失败看起来像"随机偶发"。
 */
class RemoteTimeoutTest {

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
    }

    @After
    fun tearDown() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
    }

    /**
     * 一个**会挂住**的客户端：`connect` / `list` / `isAlive` 都可以配置成
     * "卡住 N 毫秒"（模拟服务器不回话的 socket 读）。
     *
     * 它刻意**不**用 `Result.failure`：那测的是错误翻译，不是超时。
     */
    private class HangingClient(
        override val config: RemoteConfig,
        private val hangConnectMs: Long = 0,
        private val hangListMs: Long = 0,
        private val hangAliveMs: Long = 0,
        private val connectResult: Result<String> = Result.success("/"),
        private val listResult: Result<List<RemoteEntry>> = Result.success(emptyList()),
    ) : RemoteClient {

        var closed = false

        /**
         * 被 `abandonOperation()` 放弃的次数（0.1.24 t18 第 4 步新增）。
         *
         * 它存在的理由：超时收尾的语义从"关整条连接"改成了"只放弃本次操作"，
         * 而**旧断言 `closed` 会把正确的新行为判成失败**。
         * ⇒ 计数"放弃了几次"才能验"该发生的发生了、不该发生的没发生"。
         */
        var abandonedOperations = 0

        var connectCalls = 0
        var listCalls = 0
        var aliveCalls = 0

        override suspend fun connect(): Result<String> {
            connectCalls++
            if (hangConnectMs > 0) blockingWait(hangConnectMs)
            if (closed) return Result.failure(RemoteError.Io("客户端已被关闭"))
            return connectResult
        }

        override suspend fun list(path: String): Result<List<RemoteEntry>> {
            listCalls++
            if (hangListMs > 0) blockingWait(hangListMs)
            if (closed) return Result.failure(RemoteError.Io("客户端已被关闭"))
            return listResult
        }

        override fun abandonOperation() {
            abandonedOperations++
        }

        override suspend fun stat(path: String): Result<RemoteEntry> =
            Result.failure(RemoteError.Unsupported("stat", config.protocol))

        override suspend fun createDirectory(path: String): Result<RemoteEntry> =
            Result.failure(RemoteError.Unsupported("mkdir", config.protocol))

        override suspend fun createFile(path: String): Result<RemoteEntry> =
            Result.failure(RemoteError.Unsupported("createFile", config.protocol))

        override suspend fun delete(path: String): Result<Unit> =
            Result.failure(RemoteError.Unsupported("delete", config.protocol))

        override suspend fun rename(from: String, to: String): Result<Unit> =
            Result.failure(RemoteError.Unsupported("rename", config.protocol))

        override fun close() {
            closed = true
        }

        override fun isAlive(): Boolean {
            aliveCalls++
            if (hangAliveMs > 0) blockingWait(hangAliveMs)
            return !closed
        }

        /**
         * **真的阻塞线程**（而不是 `delay`）。
         *
         * 这是本文件最重要的一个细节：`delay` 是**可取消的挂起点**，
         * 用它来模拟"挂住"会让 `withTimeout` 那个（错误的）实现也能通过测试 ——
         * 而真实故障是阻塞式 socket 读，**不是挂起点**。
         *
         * 用 `Thread.sleep` 才能复现"协程被取消、但线程还在读"的真相
         * （见 `RemoteStageRunner` 的类注释）。
         */
        private fun blockingWait(ms: Long) {
            try {
                Thread.sleep(ms)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }

    private fun config(
        id: String = "slow",
        timeoutMs: Int = RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS,
    ): RemoteConfig = FakeRemoteClient.testConfig(id = id).copy(
        common = RemoteConfig.draft(RemoteProtocol.FTP, id = id).common.copy(
            connectTimeoutMs = timeoutMs,
        ),
    )

    // ════════════════════════════════════════════════════════════════
    //  1. 建连段：服务器不回 handshake
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `connect returns a timeout failure instead of hanging forever`() = runBlocking {
        val cfg = config(timeoutMs = 1_000) // 最短合法值，测试跑得快
        val client = HangingClient(cfg, hangConnectMs = 60_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }

        val startedAt = System.nanoTime()
        val result = RemoteConnectionManager.connect(cfg)
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue("建连挂住时必须返回失败，实际：$result", result is RemoteConnectResult.Failed)
        val message = (result as RemoteConnectResult.Failed).message
        assertTrue("失败原因必须说清是「哪一段 + 超时」，实际：$message", message.contains("建连") && message.contains("超时"))
        assertTrue("必须到点就返回（预算 1000ms，实测 ${elapsedMs}ms）", elapsedMs < 5_000L)
        assertEquals("超时后不能把这条连接留在「后台连接」里", 0, RemoteConnectionManager.count)
        // runStage schedules socket cleanup off the caller thread, independently of returning the timeout.
        kotlinx.coroutines.withTimeout(1500L) { while (!client.closed) delay(10) }
        assertTrue("超时必须关掉客户端（否则被抛弃的阻塞线程与 socket 泄漏）", client.closed)
    }

    @Test
    fun `connect timeout does not poison the next attempt for the same store`() = runBlocking {
        // 用户第 ② 条要「重试入口」-- 重试必须能成功，不能因为上一次超时留下脏状态。
        val cfg = config(id = "retry-me", timeoutMs = 1_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { HangingClient(cfg, hangConnectMs = 60_000) }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Failed)

        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val second = RemoteConnectionManager.connect(cfg)
        assertTrue("超时之后重试必须能连上，实际：$second", second is RemoteConnectResult.Ok)
        assertEquals(1, RemoteConnectionManager.count)
    }

    // ════════════════════════════════════════════════════════════════
    //  2. 列目录段：服务器不回 LIST / PROPFIND / ListObjects
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `first list returns a timeout failure instead of hanging forever`() = runBlocking {
        val cfg = config(id = "list-hang")
        RemoteTimeouts.listTimeoutOverrideMs = 400L // 只在这一条里把预算压到毫秒级
        val client = HangingClient(cfg, hangListMs = 60_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)

        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
        val startedAt = System.nanoTime()
        val result = repo.list(remoteRootLocation(cfg))
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue("列目录挂住时必须返回失败，实际：$result", result.isFailure)
        val message = result.errorOrNull!!.userMessage()
        assertTrue("原因必须指明是「首次列目录」这一段超时，实际：$message", message.contains("首次列目录"))
        assertTrue("必须到点就返回（预算 400ms，实测 ${elapsed}ms）", elapsed < 5_000L)
        // ── 0.1.24 t18 第 4 步：**语义变了，断言必须跟着变** ────────────────
        //
        // 改前：超时收尾是 `abandon = { client.close() }` ⇒ 关掉**整条连接**。
        // 改后：改成 `abandonOperation()` ⇒ **只放弃本次操作**，Session 留给别的栏。
        //
        // **为什么这个改动是对的**（用户第 5 条约束）：
        // > *「取消一个读取，优先取消该操作的通道，**不得顺手断开另一栏正在使用的整个会话**。」*
        //
        // 改前那条语义会造成：左栏列目录超时 ⇒ 关掉整个 client ⇒ **右栏 Pipe closed**
        // ⇒ 用户看到「网络错误」而网络是好的（这正是本轮用户报的缺陷）。
        assertTrue(
            "超时必须**放弃本次操作**（不是关整条连接）—— 关整条会让另一栏 Pipe closed",
            client.abandonedOperations > 0,
        )
    }

    @Test
    fun `sub directory list is labelled differently from the first list`() = runBlocking {
        // 用户第 ⑤ 条：首次列目录 与 进子目录 必须能分开（日志与失败文案都要分）。
        val cfg = config(id = "sub-hang")
        RemoteTimeouts.listTimeoutOverrideMs = 400L
        val client = HangingClient(cfg, hangListMs = 60_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)

        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
        // 第一次：连接刚建好、还没列过 ⇒ 首次列目录。
        assertTrue(repo.list(remoteRootLocation(cfg)).isFailure)
        assertFalse("失败的 list 不该把「已列过」记账", RemoteConnectionManager.hasListed(cfg.id))

        // 手动记一次成功（模拟"列表已经出来了"），再让第二次挂住。
        RemoteConnectionManager.markListed(cfg.id)
        val client2 = HangingClient(cfg, hangListMs = 60_000)
        val repo2 = RemoteFileRepository(config = cfg, clientProvider = { client2 })
        val second = repo2.list(remoteRootLocation(cfg, "/sub"))
        val message = second.errorOrNull!!.userMessage()
        assertTrue("第二次列目录必须报「进子目录」而不是「首次列目录」，实际：$message", message.contains("进子目录"))
    }

    @Test
    fun `a successful list marks the connection as listed`() = runBlocking {
        val cfg = config(id = "ok-list")
        val client = HangingClient(cfg)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        assertFalse(RemoteConnectionManager.hasListed(cfg.id))

        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
        assertTrue(repo.list(remoteRootLocation(cfg)).isOk)
        assertTrue("成功列过一次之后，下一次就算「进子目录」", RemoteConnectionManager.hasListed(cfg.id))

        // 断开后这条记账要清掉：重建连接的第一次 list **确实**又是首次列目录。
        RemoteConnectionManager.disconnect(cfg.id)
        assertFalse("断开后必须清掉「已列过」记账", RemoteConnectionManager.hasListed(cfg.id))
        assertFalse(RemoteConnectionManager.isConnected(cfg.id))
    }

    // ════════════════════════════════════════════════════════════════
    //  3. 复用判定（`isAlive()` 探活）也是一次网络往返 —— 同样要有上界
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a hanging isAlive probe falls back to reconnect instead of hanging`() = runBlocking {
        // 用户第 ③ 条：「点已连接项」不重复登录。但"判断还连着没"本身要走网络
        // （FTP 的 isAlive 是 sendNoOp）。它挂住时同样不能转圈。
        val cfg = config(id = "probe-hang", timeoutMs = 1_000)
        val hanging = HangingClient(cfg, hangAliveMs = 60_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { hanging }
        // 先正常建连（此时 isAlive 没被调用过）。
        val first = RemoteConnectionManager.connect(cfg)
        assertTrue(first is RemoteConnectResult.Ok)
        assertTrue(RemoteConnectionManager.isConnected(cfg.id))

        // 再点一次同一条：会先探活。探活挂住 ⇒ 必须落到"重建"路径（而不是干等）。
        val fresh = HangingClient(cfg)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { fresh }
        val startedAt = System.nanoTime()
        val second = RemoteConnectionManager.connect(cfg)
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue("探活挂住时也必须返回（不能一直等 NOOP），实际：$second", second is RemoteConnectResult.Ok)
        assertTrue("必须到点就返回（探活预算 = 1000/2，下限 3000，实测 ${elapsed}ms）", elapsed < 8_000L)
        assertEquals("同一 id 只留一条连接", 1, RemoteConnectionManager.count)
        assertTrue("探活判定为死之后必须重建客户端", fresh.connectCalls == 1)
    }

    @Test
    fun `a healthy connection is reused without logging in again`() = runBlocking {
        // 与上一条**成对**：修超时不能把"复用"改成"每次都重连"。
        val cfg = config(id = "reuse")
        val client = HangingClient(cfg)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        assertEquals("健康的连接必须复用：connect 只该走 1 次", 1, client.connectCalls)
        assertEquals(1, RemoteConnectionManager.count)
    }

    // ════════════════════════════════════════════════════════════════
    //  4. 超时预算的推导（每一档都要有理由 —— 见 RemoteTimeouts 的注释）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `connect budget is the user configured value`() {
        val cfg = config(timeoutMs = 25_000)
        assertEquals(25_000L, RemoteTimeouts.connectMs(cfg))
    }

    @Test
    fun `list budget is derived from the connect budget and clamped`() {
        // 默认 10s × 3 = 30s（在 15s~120s 区间内）。
        assertEquals(30_000L, RemoteTimeouts.listMs(config(timeoutMs = 10_000)))
        // 用户调到 1s：列目录**不能**跟着变成 3s（那在所有服务器上都会误报）⇒ 抬到下限 15s。
        assertEquals(RemoteTimeouts.LIST_MIN_MS, RemoteTimeouts.listMs(config(timeoutMs = 1_000)))
        // 用户调到 120s：× 3 = 360s 超上限 ⇒ 夹到 120s（超过它就是"没有上界"）。
        assertEquals(RemoteTimeouts.LIST_MAX_MS, RemoteTimeouts.listMs(config(timeoutMs = 120_000)))
        // 跨公网用户把连接超时调到 30s ⇒ 列目录 90s（他本来就该等更久，这是正确行为）。
        assertEquals(90_000L, RemoteTimeouts.listMs(config(timeoutMs = 30_000)))
    }

    @Test
    fun `explicit override wins and is reset for test`() {
        RemoteTimeouts.listTimeoutOverrideMs = 400L
        assertEquals(400L, RemoteTimeouts.listMs(config()))
        RemoteTimeouts.resetForTest()
        assertEquals(30_000L, RemoteTimeouts.listMs(config()))
    }

    // ════════════════════════════════════════════════════════════════
    //  5. 取消 ≠ 失败（用户连点另一条存储时走这条）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `cancelling the caller does not turn into a timeout failure`() = runBlocking {
        val cfg = config(id = "cancel-me", timeoutMs = 30_000)
        val client = HangingClient(cfg, hangConnectMs = 60_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val job = scope.launchConnect(cfg)
        delay(120) // 让它真的进到阻塞段
        job.cancel()
        // 协程被取消后必须**立刻**结束（不是等 30s 预算也不是等 60s 阻塞）。
        val finished = runCatching { job.join() }
        assertTrue("取消必须能让这支出击结束：$finished", finished.isSuccess)
        assertTrue("取消路径也必须关掉客户端，否则线程留着跑", client.closed)
        assertEquals("取消不是成功：不能留下半条连接", 0, RemoteConnectionManager.count)
        scope.cancel()
    }

    /** 在独立 scope 里发一次 connect（便于从外面 cancel 它）。 */
    private fun CoroutineScope.launchConnect(cfg: RemoteConfig): Job = launch {
        runCatching { RemoteConnectionManager.connect(cfg) }
        Unit
    }

    // ════════════════════════════════════════════════════════════════
    //  6. 错误类型：超时必须是「时间到」而不是「连不上」
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `timeout error message tells the user to retry or raise the timeout`() {
        val error = RemoteError.Timeout(RemoteStage.CONNECT.label, 10_000L)
        assertTrue("必须带段名：${error.userMessage}", error.userMessage.contains("建连"))
        assertTrue("必须带预算：${error.userMessage}", error.userMessage.contains("10000"))
        assertTrue("必须给出下一步：${error.userMessage}", error.userMessage.contains("重试"))
        // 它**不能**被误当成"连接被拒绝"那类（用户会去改一个其实正确的地址）。
        assertTrue("超时不能走「连接被拒绝」那条文案", (error as RemoteError).userMessage.startsWith("「建连」"))
    }

    // ════════════════════════════════════════════════════════════════
    //  7. 远端隐藏文件：**永久显示**，与本地设置彻底独立（0.1.24 t7 替换上一轮）
    // ════════════════════════════════════════════════════════════════
    //
    // ## 这一组是**替换**，不是"改断言让它过"
    //
    // 上一轮的语义是"远端跟随 `showHidden` 开关（协议位 OR 点文件名）"。
    // 用户后来明确改口：**远端永久显示隐藏文件，与本地设置彻底独立** ——
    // ```
    // 左栏本地：不显示 .test                ← 跟随本地开关
    // 右栏远端：显示 .test                   ← 永久显示，不受本地开关影响
    // 切换本地开关 ⇒ 左栏变化，右栏不变
    // ```
    // ⇒ 旧断言 `默认不显示隐藏项` 与新的用户要求**直接矛盾**，必须替换。
    // 这不是"放宽断言"，是**用户改了需求**。原来的失败信息我都保留下来，
    // 以便下一个人看得出"这里曾经是另一种语义"。

    @Test
    fun `remote entries are always visible regardless of the local hidden toggle`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "hidden")
        val client = HangingClient(
            cfg,
            listResult = Result.success(
                listOf(
                    RemoteEntry("visible", "/visible", isDirectory = false, size = 3),
                    RemoteEntry(".dotfile", "/.dotfile", isDirectory = false, size = 1),
                    RemoteEntry(".dotdir", "/.dotdir", isDirectory = true),
                ),
            ),
        )
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        // ① 本地开关**关**（默认）⇒ 远端照样把 dotfile 显示出来
        val hiddenOff = repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = false))
        assertTrue(hiddenOff.isOk)
        assertEquals(
            "远端永久显示隐藏文件：本地开关关着时也必须出现 .dotfile / .dotdir",
            listOf(".dotdir", ".dotfile", "visible"),
            hiddenOff.valueOrNull!!.map { it.name },
        )

        // ② 本地开关**开** ⇒ 远端结果**逐项相同**（开关对远端无影响）
        val hiddenOn = repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = true))
        assertEquals(
            "本地开关切换**不能**改变远端列表（用户要求两栏独立）",
            hiddenOff.valueOrNull!!.map { it.name },
            hiddenOn.valueOrNull!!.map { it.name },
        )

        // ③ 界面模型里的 `hidden` 恒 false（这才是"同一个 FileFilter 不滤它"的机制）
        assertTrue(
            "远端条目的 hidden 必须恒 false —— 否则共用的 FileFilter 会把它滤掉",
            hiddenOn.valueOrNull!!.none { it.hidden },
        )

        // ④ 协议层仍然拿到完整集合（复制 / 移动的递归枚举走这里，不经 FileFilter）
        val raw = client.list((remoteRootLocation(cfg) as FileLocation.RemotePath).path).getOrThrow()
        assertEquals("协议层必须返回完整集合（含隐藏项）", 3, raw.size)
        assertTrue(".dotfile 必须在协议层结果里", raw.any { it.name == ".dotfile" })
    }

    @Test
    fun `protocol reported hidden attribute no longer hides anything on the remote side`() = runBlocking {
        // SMB 的 FILE_ATTRIBUTE_HIDDEN：用户在 Windows 上勾了"隐藏"，名字不带点。
        //
        // ⚠️ 上一轮这条断言"协议报 hidden=true ⇒ 必须被隐藏"。
        // t7 之后**不再隐藏** —— 用户要求远端"永久显示隐藏文件"，协议位也不例外：
        // 用户在 Windows 上勾了隐藏，正是他想在手机上也看得见的东西。
        val cfg = FakeRemoteClient.testConfig(id = "smb-hidden", protocol = RemoteProtocol.SMB)
        val client = HangingClient(
            cfg,
            listResult = Result.success(
                listOf(
                    RemoteEntry("季度报表.docx", "/季度报表.docx", isDirectory = false, size = 9, hidden = true),
                    RemoteEntry("普通.txt", "/普通.txt", isDirectory = false, size = 3),
                ),
            ),
        )
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        val result = repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = false))
        assertEquals(
            "协议报 hidden=true 的条目**也必须**显示（远端永久显示隐藏文件）",
            listOf("季度报表.docx", "普通.txt"),
            result.valueOrNull!!.map { it.name }!!.sortedBy { it },
        )
        assertTrue(
            "条目模型上的 hidden 恒 false（协议位不再参与显示判据）",
            result.valueOrNull!!.none { it.hidden },
        )
    }

    @Test
    fun `dot and dotdot are navigation pseudo entries not hidden files`() {
        // `.` / `..` **不是**隐藏文件，是导航伪条目 —— 用户明确要求"不得作为隐藏文件展示"。
        //
        // 远端现在**不过滤任何条目**（永久显示隐藏文件），所以"不展示它们"
        // **不能**靠 `hidden` 标记，只能靠协议层剔除。本函数是那条剔除的守门锚点：
        // 六个 `*RemoteClient.list()` 各自显式剔除（FTP :394 / SFTP :342 / SMB :436
        // 显式判断；WebDAV / S3 结构性不产出）—— 若某天有人改坏了剔除，这里会红。
        assertTrue("`.` 是导航伪条目", isRemoteNavigationPseudoEntry("."))
        assertTrue("`..` 是导航伪条目", isRemoteNavigationPseudoEntry(".."))
        assertFalse("`.nomedia` 是**真实条目**，不是伪条目", isRemoteNavigationPseudoEntry(".nomedia"))
        assertFalse("普通文件名不是伪条目", isRemoteNavigationPseudoEntry("普通.txt"))
    }

    @Test
    fun `hidden toggle does not require reconnecting`() = runBlocking {
        // 「切换后无需手动断线重连」—— 两次 list 之间**连接必须还是同一条**。
        //
        // 注意 t7 之后远端**不再跟随** `showHidden`（永久显示），但这条断言**依然成立且必要**：
        // 它钉的是"切开关不重建连接"。若哪一天有人把远端实现改成"切换开关时重连一次
        // 以刷新"，这条会红 —— 那正是用户禁止的行为。
        val cfg = FakeRemoteClient.testConfig(id = "no-reconnect")
        val client = HangingClient(
            cfg,
            listResult = Result.success(
                listOf(
                    RemoteEntry("a.txt", "/a.txt", isDirectory = false, size = 1),
                    RemoteEntry(".b", "/.b", isDirectory = false, size = 1),
                ),
            ),
        )
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = false))
        val connectionAfterFirst = RemoteConnectionManager.connectionFor(cfg.id)
        repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = true))

        assertTrue("切换显示隐藏文件不能重建连接", connectionAfterFirst === RemoteConnectionManager.connectionFor(cfg.id))
        assertEquals("也不能重新登录", 1, client.connectCalls)
        assertEquals("两次 list 各自走一次协议层", 2, client.listCalls)
    }

    // ════════════════════════════════════════════════════════════════
    //  8. 「延迟清理」的隔离性（队长 0.1.24 收尾时点名要的判据）
    // ════════════════════════════════════════════════════════════════

    /**
     * **`closeQuietly()` 等 1.5 秒超时后放它自己跑 —— 它会不会把重建后的新连接关掉？**
     *
     * 这是"延迟清理"最典型的危险（队长原话：*"那个线程还在跑，它会不会在之后
     * 某个时刻改到已被重建的连接状态？比如把 `active` 里的新连接关掉"*）。
     *
     * ## 隔离手段（三条，缺一条就会出这个事故）
     *
     * 1. **清理闭包只持有"那一个客户端对象"**，不查也不改 `active`：
     *    `closeQuietly(connection)` 的参数是 `RemoteConnection`（旧的那个），
     *    里面只有 `connection.client.close()`。它**没有** `_active` 的引用，
     *    所以物理上不可能关掉新连接。
     * 2. **`closedIds` 记账按 id 去重**，且登记新连接时 `closedIds.remove(id)`
     *    （见 `connect` 里那段注释）。因此"旧连接的延迟关闭"与"新连接的首次关闭"
     *    是两个独立的动作，不会互相短路。
     * 3. **`isAlive()` 判据在重建前就取完了**（`existing.client.isAlive()` 的结果
     *    是一个布尔值，不是之后再去问旧对象）—— 延迟清理不会影响那个判定。
     *
     * 本用例把这三条合起来验：让**旧客户端**的 `close()` 故意慢（模拟 FTP 的
     * `logout()` 卡在读上），重建之后断言**新客户端仍然活着**。
     */
    @Test
    fun `a delayed cleanup of the old client never closes the rebuilt connection`() = runBlocking {
        val cfg = config(id = "delayed-cleanup", timeoutMs = 1_000)
        val oldClient = object : RemoteClient by HangingClient(cfg) {
            override val config: RemoteConfig = cfg
            /** 故意慢：模拟 `logout()` 卡在 socket 读上（真实 FTP 的行为）。 */
            override fun close() {
                Thread.sleep(2_500)
                closedFlag = true
            }
            var closedFlag = false
            override fun isAlive(): Boolean = false // ⇒ 触发重建路径
        }
        RemoteConnectionManager.clientFactory = RemoteClientFactory { oldClient }
        // 第一次 connect：登记 oldClient（它的 isAlive() 恒为 false，模拟"已死"）。
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        assertEquals("第一次只登记一条", 1, RemoteConnectionManager.count)
        assertTrue(RemoteConnectionManager.connectionFor(cfg.id)!!.client === oldClient)

        // 把工厂换成新的、健康的客户端，然后**再点一次** —— 这一下才会：
        //   探活(oldClient)=false → closeQuietly(oldClient)【这里开始 2.5s 的慢关闭】
        //   → removeActive → 用新工厂建 freshClient → 登记。
        val freshClient = HangingClient(cfg)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { freshClient }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        assertEquals("重建后仍然只有一条连接", 1, RemoteConnectionManager.count)
        val before = RemoteConnectionManager.connectionFor(cfg.id)!!.client
        assertTrue("这个位置必须已经是新客户端（否则下面断言的不是「重建后的连接」）", before === freshClient)

        // 等过 1.5 秒关闭预算 + 旧客户端那 2.5 秒的 sleep，确认延迟清理已经跑完。
        delay(4_500)

        val after = RemoteConnectionManager.connectionFor(cfg.id)!!.client
        assertTrue(
            "延迟清理**不能**把 active 里的连接换掉/关掉",
            before === after,
        )
        assertTrue("新连接必须仍然活着", after.isAlive())
        assertEquals("active 里仍然是 1 条", 1, RemoteConnectionManager.count)
        assertTrue("旧客户端最终确实被关掉了（清理没有丢）", oldClient.closedFlag)
    }

    @Test
    fun `closeQuietly does not block the caller beyond its budget`() = runBlocking {
        // 「取消连接」这条用户动作不能被一个半死 socket 拖住：
        // 旧实现是同步 `close()`，FTP 的 logout() 会挂到 socket 读超时（默认 10s 起）。
        val cfg = config(id = "slow-close", timeoutMs = 1_000)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { c ->
            object : RemoteClient by HangingClient(c) {
                override val config: RemoteConfig = c
                override fun close() {
                    Thread.sleep(10_000) // 模拟"半死 socket 上的 QUIT 读"
                }
            }
        }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val startedAt = System.nanoTime()
        RemoteConnectionManager.disconnect(cfg.id)
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
        assertTrue("取消连接最多等 1.5s 关闭预算，实测 ${elapsed}ms", elapsed < 3_000L)
        assertEquals("连接必须已经从 active 摘掉（界面要能立刻反映）", 0, RemoteConnectionManager.count)
    }

    // ════════════════════════════════════════════════════════════════
    //  9. 阶段日志：分段定位的可读证据（用户第 ⑤ 条）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `stage log lines carry the segment name and the elapsed time`() = runBlocking {
        // 用户第 ⑤ 条要求"分别判断卡在哪一段，逐段给证据"。
        // 证据就是这些行：`[建连] 超时 id=… 耗时=1002ms 原因=…`
        val captured = mutableListOf<String>()
        com.cufiles.data.PrivilegeLog.setSinkForTest { _, message -> captured += message }
        try {
            val cfg = config(id = "log-stage", timeoutMs = 1_000)
            RemoteConnectionManager.clientFactory = RemoteClientFactory { HangingClient(cfg, hangConnectMs = 60_000) }
            assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Failed)

            assertTrue(
                "必须留下一条「建连」段日志：$captured",
                captured.any { it.contains("[建连]") },
            )
            assertTrue(
                "段日志必须带耗时（区分「到点返回」与「服务器报错」）：$captured",
                captured.any { it.contains("[建连]") && it.contains("耗时=") },
            )
            assertTrue(
                "段日志必须带 id（多条存储时能分清是谁）：$captured",
                captured.any { it.contains("id=log-stage") },
            )
        } finally {
            com.cufiles.data.PrivilegeLog.setSinkForTest(null)
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  10. 远程条目必须解析成 RemotePath，绝不能落到本地路径
    //      （0.1.24 实机复现的阻断性缺陷；比"转圈"更严重 —— 它是**假成功**）
    // ════════════════════════════════════════════════════════════════

    /**
     * **实机现场**（模拟器 + 本机自建 FTP）：
     * ```
     * [BrowserLoad] load(LEFT) 完成：2 项                          ← 远端根目录列出来了
     * [BrowserLoad] load(LEFT) 发起 list：LocalPath(path=/subdir)  ← 点远程文件夹，去了本地
     * ```
     * 根因：`FileEntry.toLocation()` 无条件 `LocalPath.of(path)`，而远程条目的
     * `path` 是 `/subdir`。修改是三方各一行：
     * - `data/FileEntry.kt`：`val remote: Boolean = false` + `toLocation()` 分支（fileops）；
     * - **本仓库**：`RemoteEntry.toFileEntry()` 里 `remote = true`（这一条用例钉它）；
     * - `ui/browser` 下的 6 个调用点自动受益，无需逐个改。
     *
     * ## 为什么必须钉在"仓库 → 条目"这个边界上
     *
     * 同一个 `toLocation()` 还被 `FileContextMenuHost` 的删除 / 重命名 / 复制-移动用着。
     * 漏标 `remote` 的后果不止"进错目录"，而是**对远程条目点删除会去删本地同名文件**。
     * 所以这里断言的不是"某个 UI 分支对不对"，而是**数据层有没有把事实标出来**。
     */
    @Test
    fun `remote entries resolve to RemotePath and never to a local path`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "remote-path")
        val client = HangingClient(
            cfg,
            listResult = Result.success(
                listOf(
                    RemoteEntry("subdir", "/subdir", isDirectory = true),
                    RemoteEntry("file.txt", "/file.txt", isDirectory = false, size = 1),
                ),
            ),
        )
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        val entries = repo.list(remoteRootLocation(cfg)).valueOrNull!!
        assertTrue("前置：应当列出两条", entries.size == 2)

        entries.forEach { entry ->
            assertTrue("远程条目必须标记 remote=true：${entry.name}", entry.remote)
            val location = entry.toLocation()
            assertTrue(
                "远程条目「${entry.name}」必须解析成 RemotePath，实际：$location",
                location is FileLocation.RemotePath,
            )
            assertFalse(
                "远程条目「${entry.name}」绝不能被当成 LocalPath（那会去读写本地的同名路径）",
                location is FileLocation.LocalPath,
            )
            assertEquals("远程路径要原样保留", entry.path, (location as FileLocation.RemotePath).path)
        }
    }

    @Test
    fun `a local entry still resolves to a local path`() = runBlocking {
        // 与上一条**成对**：修远端不能把本地也改成 RemotePath（那会让本地目录打不开）。
        // 默认 `remote = false` 是这条能成立的全部依据（加字段必须给默认值）。
        val local = com.cufiles.data.FileEntry(
            id = "/storage/emulated/0/Download",
            name = "Download",
            path = "/storage/emulated/0/Download",
            isDirectory = true,
            size = -1L,
            lastModified = 0L,
            hidden = false,
        )
        assertFalse("本地条目默认 remote=false", local.remote)
        assertTrue("本地条目必须仍然是 LocalPath", local.toLocation() is FileLocation.LocalPath)
    }

    // ════════════════════════════════════════════════════════════════
    //  11. 删除 / 重命名也必须在超时体系内（0.1.24 补充轮）
    // ════════════════════════════════════════════════════════════════
    //
    // ## 为什么这两个也要超时
    //
    // 它们是**写操作**，而写操作挂住的后果比"列不出来"更糟：
    // - 删除挂住 ⇒ 用户点了确认、转了一会、**文件可能已经删了也可能没删**
    //   （服务器收到了 `DELE` 但没回应答）—— 他不知道该不该再点一次；
    // - 重命名同理：名字可能已经改了。
    //
    // 而这与 §1 的转圈是**同一条** socket 上同一种故障（阻塞读不回来），
    // 所以走同一个 `runStage`，预算用 `listMs`（"服务器侧处理一个请求"的同类开销）。

    @Test
    fun `a hanging delete returns a timeout instead of blocking forever`() = runBlocking {
        val cfg = config(id = "delete-hang")
        RemoteTimeouts.listTimeoutOverrideMs = 400L
        val client = HangingClient(cfg)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)

        val hanging = object : RemoteClient by client {
            override val config: RemoteConfig = cfg
            override suspend fun delete(path: String): Result<Unit> {
                Thread.sleep(60_000)     // 真阻塞：服务器收了 DELE 不回
                return Result.success(Unit)
            }
        }
        val repo = RemoteFileRepository(config = cfg, clientProvider = { hanging })
        val startedAt = System.nanoTime()
        val result = repo.delete(remoteRootLocation(cfg, "/doomed.txt"))
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue("删除挂住时必须返回失败：$result", result.isFailure)
        val message = result.errorOrNull!!.userMessage()
        assertTrue("段名要说「删除/重命名」而不是「打开文件」：$message", message.contains("删除/重命名"))
        assertTrue("要说清是超时：$message", message.contains("超时"))
        assertTrue("必须到点就返回（预算 400ms，实测 ${elapsed}ms）", elapsed < 5_000L)
    }

    @Test
    fun `a hanging rename returns a timeout instead of blocking forever`() = runBlocking {
        val cfg = config(id = "rename-hang")
        RemoteTimeouts.listTimeoutOverrideMs = 400L
        val client = HangingClient(cfg)
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)

        val hanging = object : RemoteClient by client {
            override val config: RemoteConfig = cfg
            override suspend fun rename(from: String, to: String): Result<Unit> {
                Thread.sleep(60_000)
                return Result.success(Unit)
            }
        }
        val repo = RemoteFileRepository(config = cfg, clientProvider = { hanging })
        val startedAt = System.nanoTime()
        val result = repo.rename(remoteRootLocation(cfg, "/a.txt"), "b.txt")
        val elapsed = (System.nanoTime() - startedAt) / 1_000_000L

        assertTrue("重命名挂住时必须返回失败：$result", result.isFailure)
        val message = result.errorOrNull!!.userMessage()
        assertTrue("段名要说「删除/重命名」：$message", message.contains("删除/重命名"))
        assertTrue("必须到点就返回（预算 400ms，实测 ${elapsed}ms）", elapsed < 5_000L)
    }

    @Test
    fun `renaming a directory must not be reported as a file`() = runBlocking {
        // ⚠️ 第一版在"stat 拿不回元数据"时兜了一个 `isDirectory = false` 的假条目 ——
        // 对**目录**改名会把文件夹显示成文件（图标错、"能否进入"也错）。
        // 现在的行为：改名成功但元数据读不回 ⇒ **如实报"已改名但读不回元数据"**，
        // 而不是猜一个方向。
        val cfg = config(id = "rename-dir")
        val client = object : RemoteClient by HangingClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun rename(from: String, to: String): Result<Unit> = Result.success(Unit)
            override suspend fun stat(path: String): Result<RemoteEntry> =
                Result.failure(RemoteError.Io("服务器不回 stat"))
        }
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        val result = repo.rename(remoteRootLocation(cfg, "/adb-dir"), "renamed-dir")
        // 关键断言：**不能**返回一个 isDirectory=false 的假条目
        val entry = result.valueOrNull
        if (entry != null) {
            assertTrue("拿不到元数据时不许把目录说成文件", entry.isDirectory)
        } else {
            assertTrue(
                "必须说清「改名已生效、只是读不回元数据」：${result.errorOrNull?.userMessage()}",
                result.errorOrNull!!.userMessage().contains("已改名"),
            )
        }
    }

    @Test
    fun `rename to the same name is not a failure and does not fake a change`() = runBlocking {
        // 「名字没变」既不是失败、也不是成功改名。应当如实返回**当前条目**。
        val cfg = config(id = "same-name")
        val client = object : RemoteClient by HangingClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun stat(path: String): Result<RemoteEntry> =
                Result.success(RemoteEntry("a.txt", "/a.txt", isDirectory = false, size = 7))
            override suspend fun rename(from: String, to: String): Result<Unit> =
                Result.failure(RemoteError.Denied("不该被调到"))
        }
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        val result = repo.rename(remoteRootLocation(cfg, "/a.txt"), "a.txt")
        assertTrue("名字没变不是失败：$result", result.isOk)
        assertEquals("要返回当前条目（不是编一个）", "a.txt", result.valueOrNull?.name)
        assertEquals("元数据要来自 stat", 7L, result.valueOrNull?.size)
    }

    @Test
    fun `rename with an invalid name fails before touching the network`() = runBlocking {
        val cfg = config(id = "bad-name")
        var renamed = 0
        val client = object : RemoteClient by HangingClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun rename(from: String, to: String): Result<Unit> {
                renamed++
                return Result.success(Unit)
            }
        }
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

        for (bad in listOf("", "  ", "a/b", ".", "..")) {
            val result = repo.rename(remoteRootLocation(cfg, "/x.txt"), bad)
            assertTrue("非法名「$bad」必须失败", result.isFailure)
            assertTrue(
                "要报 InvalidName：${result.errorOrNull}",
                result.errorOrNull is com.cufiles.data.FileOperationError.InvalidName,
            )
        }
        assertEquals("非法名**一次网络都不该发**", 0, renamed)
    }
}
