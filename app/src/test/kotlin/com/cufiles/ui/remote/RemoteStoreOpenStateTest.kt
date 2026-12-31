package com.cufiles.ui.remote

import com.cufiles.core.FileLocation
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.FakeRemoteClient
import com.cufiles.data.remote.RemoteClientFactory
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnectionManager
import com.cufiles.data.remote.RemoteError
import com.cufiles.data.remote.RemoteSessions
import com.cufiles.data.remote.RemoteTimeouts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [RemoteStoreController] 的**打开状态机**测试（0.1.24 用户第 ①②③④ 条）。
 *
 * ## 为什么这一组必须存在（它不是"测试 UI"，是测试**时序**）
 *
 * 用户报的是 *「网络存储一直转圈」*，而"转圈"在代码里其实对应**四条互不相同**
 * 的失败路径，每一条都能单独把界面卡住：
 *
 * | # | 用户动作 | 改前的行为 | 本文件钉住的判据 |
 * |---|---|---|---|
 * | ① | 点一条没连的存储 | `scope.launch` 里裸 connect，**没有任何反馈** | 立刻进入 `Connecting`，成功后回 `Idle` 并导航 |
 * | ② | 连接失败 / 超时 | Snackbar 一条，**但状态无处可查**（侧栏无法显示原因/重试） | 进入 `Failed(原因)`，`retryOpen()` 能真的重试 |
 * | ③ | 点一条**已连着**的 | 会走同一条 `connect`（幸好管理器内复用） | `reuse=true`、**不重新登录**（`connectCalls == 1`） |
 * | ④ | 连点两条不同的 | 两个协程并行，**先点的后回来会把界面拽走** | 旧回包被丢弃，`openState` 始终是**最后点的那条** |
 *
 * ## 为什么能在纯 JVM 里测
 *
 * `RemoteStoreController` 的状态是 Compose 的 `mutableStateOf`（纯 JVM 可用，
 * 见 `BrowserStateTest` 的同一结论），协程用真 `CoroutineScope` + `delay`
 * 等待状态落地。**不渲染、不需要 Robolectric**。
 *
 * ## 为什么不 mock 协程调度器
 *
 * 因为本文件要验证的正是"**真实时序**下旧回包会不会覆盖新选择"。用
 * `TestDispatcher` 的虚拟时间反而会把真实的提交顺序抹平 —— 那是把被测量的东西
 * 换成测量工具。代价是每条用例最多等几百毫秒，可接受（这些 `delay` 都在
 * 假客户端的延迟里，不是空等）。
 */
class RemoteStoreOpenStateTest {

    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        RemoteSessions.resetForTest()
        scope = CoroutineScope(Dispatchers.IO)
    }

    @After
    fun tearDown() {
        scope.cancel()
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteStoreStore.reset()
        RemoteStoreStore.setPrefsForTest(null)
        RemoteSessions.resetForTest()
    }

    /** 控制器工厂：记录"导航到哪"与"关了几次栏"。 */
    private class Harness {
        val opened = mutableListOf<FileLocation>()

        /**
         * 提示文案（`onMessage` 的收集器）。
         *
         * ## ⚠️ 为什么是 [CopyOnWriteArrayList] 而不是 `mutableListOf`
         *
         * 写入方在 **`Dispatchers.IO`** 上（`RemoteStoreController` 的 `scope`），
         * 而**读**发生在 `runBlocking` 的测试线程里（含下面新增的 `awaitUntil` 轮询）。
         * `ArrayList` 在这种"一边写一边遍历"下**没有内存可见性保证**，
         * 极端情况还会抛 `ConcurrentModificationException` —— 那会变成**另一种**间歇性红，
         * 与本次要修的竞态混在一起，反而更难定位。
         * ⇒ 让容器本身线程安全，测试的竞态就只剩"时序"这一种，而不是"时序 + 数据竞争"两种。
         *
         * 代价：每次写都复制整个数组。这里一条用例最多几条提示，可忽略。
         */
        val messages = CopyOnWriteArrayList<String>()
        var openedCount = 0

        fun controller(
            scope: CoroutineScope,
        ): RemoteStoreController = RemoteStoreController(
            scope = scope,
            onOpenLocation = { location -> opened += location },
            onMessage = { message -> messages += message },
            onDisconnected = {},
            onOpened = { openedCount++ },
        )
    }

    /**
     * 一条**已经保存过**的配置。
     *
     * ⚠️ 必须 `RemoteStoreStore.upsert`：`RemoteStoreController.openStore` 会调
     * `RemoteStoreStore.setActive(id)`，而它的实现是"按 id 从**已保存列表**里查一条"
     * （`get(id)`）—— 没 upsert 的配置查不到 ⇒ `activeConfig` 变 `null`，
     * 路由层之后就会报「还没有选择网络存储」。
     *
     * 第一版没 upsert，用例红在 `expected:<ok-store> but was:<null>` 上：
     * **那是测试脚手架的错**（真实用户点的那条一定在已保存列表里，
     * 否则它不会出现在侧栏）。
     */
    private fun config(id: String) = FakeRemoteClient.testConfig(id = id, rootDir = "/").also {
        RemoteStoreStore.upsert(it)
    }

    /** 等到某个条件成立（最多 [timeoutMs]），失败时把当前状态打进断言消息。 */
    private suspend fun awaitUntil(
        controller: RemoteStoreController,
        timeoutMs: Long = 5_000,
        describe: String,
        predicate: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            delay(10)
        }
        throw AssertionError(
            "$describe（超时 ${timeoutMs}ms；当前 openState=${controller.openState}）",
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ① 点击 → 立刻有 loading 态；成功后才关栏
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `clicking a store enters connecting then navigates and closes the sidebar`() = runBlocking {
        // ⚠️ 用**慢**客户端而不是 `FakeRemoteClient.factory()`：fake 在 IO 线程上
        // 几毫秒就连完了，"Connecting"这个**瞬态**在两次断言之间就消失了 ——
        // 那样的用例会变成"偶尔红、偶尔绿"（本文件第一版实测撞到过，
        // 失败信息是"侧栏的行内查询也要能立刻看到正在连"，其实产品行为是对的）。
        //
        // 慢客户端在这里不是为了"造 bug"，而是为了让**要断言的那个中间态**
        // 有足够长的窗口被观察到 —— 这正是"测时序"该有的做法。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg -> SlowClient(cfg, delayMs = 250) }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("ok-store")

        assertEquals(RemoteStoreController.OpenState.Idle, controller.openState)
        controller.openStore(cfg)

        // 改前的样子：点下去**什么都没有**（openState 不存在）。这里立刻可见。
        val connecting = controller.openState
        assertTrue("点下去必须立刻进入 Connecting，实际：$connecting", connecting is RemoteStoreController.OpenState.Connecting)
        assertEquals(cfg.id, (connecting as RemoteStoreController.OpenState.Connecting).config.id)
        assertFalse("没连过的存储不是「复用」", connecting.reuse)
        assertTrue("侧栏的行内查询也要能立刻看到正在连", controller.isOpening(cfg.id))

        awaitUntil(controller, describe = "打开应当成功") { controller.openState == RemoteStoreController.OpenState.Idle }

        assertEquals("必须导航到服务器给的实际根目录", 1, harness.opened.size)
        assertEquals("用户第 ① 条：成功后才关栏", 1, harness.openedCount)
        assertNull("成功后不该留下失败原因", controller.failureOf(cfg.id))
        assertFalse(controller.isOpening(cfg.id))
        // 激活项要设上（路由仓库靠它）
        assertEquals(cfg.id, RemoteStoreStore.activeConfig.value?.id)
    }

    @Test
    fun `empty directory counts as success`() = runBlocking {
        // 用户第 ① 条原文：「**空目录也算成功**」。
        // 判据是"拿到了目标目录"，不是"列表非空" —— 这一条专门防"用非空当成功判据"。
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory() // fake 的根目录默认就是空
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("empty")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "空目录也必须算成功") {
            controller.openState == RemoteStoreController.OpenState.Idle
        }
        assertEquals("空目录也要导航 + 关栏", 1, harness.openedCount)
        assertEquals(1, harness.opened.size)
        assertTrue("空目录不该弹任何错误：${harness.messages}", harness.messages.isEmpty())
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 失败 / 超时：结束 loading、**保留侧栏**、给原因 + 重试
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a failed connect ends loading keeps the sidebar and exposes the reason`() = runBlocking {
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory(
            failConnect = RemoteError.Auth("认证失败：用户名或密码不正确"),
        )
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("bad-store")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "失败必须落地成 Failed") {
            controller.openState is RemoteStoreController.OpenState.Failed
        }

        val failed = controller.openState as RemoteStoreController.OpenState.Failed
        assertEquals(cfg.id, failed.config.id)
        assertTrue("原因要能读懂：${failed.reason}", failed.reason.contains("认证失败"))
        assertTrue("失败必须能重试", failed.canRetry)
        assertEquals("失败时**不能**导航（栏位不动）", 0, harness.opened.size)
        assertEquals("失败时**必须保留侧栏**（不能关）", 0, harness.openedCount)
        assertEquals("侧栏行内查询能拿到原因", failed.reason, controller.failureOf(cfg.id))
        assertFalse("失败后不再处于「正在连接」", controller.isOpening(cfg.id))
        // Snackbar 仍发一条（用户可能已经关掉侧栏），但它不是唯一反馈。
        assertTrue("失败要有提示：${harness.messages}", harness.messages.any { it.contains("连接失败") })
    }

    @Test
    fun `a connect timeout is reported with the stage name and does not hang`() = runBlocking {
        // 用户第 ① 条的核心：**到点必须结束 loading**。
        // 假客户端挂住 60 秒，预算是用户配的最短合法值 1000ms。
        val cfg = config("timeout-store").let {
            it.copy(common = it.common.copy(connectTimeoutMs = 1_000))
        }
        RemoteConnectionManager.clientFactory = RemoteClientFactory { hanging ->
            object : com.cufiles.data.remote.RemoteClient by FakeRemoteClient(hanging, RemoteError.Io("x")) {
                override val config: RemoteConfig = hanging
                override suspend fun connect(): Result<String> {
                    // 真的阻塞线程（不是 delay）：复现"socket 读不是挂起点"。
                    Thread.sleep(60_000)
                    return Result.success("/")
                }
            }
        }
        val harness = Harness()
        val controller = harness.controller(scope)

        val startedAt = System.currentTimeMillis()
        controller.openStore(cfg)
        awaitUntil(controller, timeoutMs = 10_000, describe = "超时必须落地") {
            controller.openState is RemoteStoreController.OpenState.Failed
        }
        val elapsed = System.currentTimeMillis() - startedAt

        val failed = controller.openState as RemoteStoreController.OpenState.Failed
        assertTrue("原因要指明「建连」这一段：${failed.reason}", failed.reason.contains("建连"))
        assertTrue("原因要说清是超时 + 怎么办：${failed.reason}", failed.reason.contains("超时"))
        assertTrue("必须到点就结束（预算 1000ms，实测 ${elapsed}ms）", elapsed < 8_000)
        assertEquals("超时同样保留侧栏", 0, harness.openedCount)
    }

    @Test
    fun `retry after a failure actually re-attempts`() = runBlocking {
        // 用户第 ② 条「给可理解的原因**或重试入口**」—— 入口必须真的能用。
        var attempts = 0
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            attempts++
            if (attempts == 1) FakeRemoteClient(cfg, RemoteError.Connect("连接被拒绝")) else FakeRemoteClient(cfg)
        }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("retry-store")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "第一次应当失败") {
            controller.openState is RemoteStoreController.OpenState.Failed
        }
        controller.retryOpen()
        awaitUntil(controller, describe = "重试应当成功") {
            controller.openState == RemoteStoreController.OpenState.Idle
        }
        assertEquals("重试必须真的再连一次", 2, attempts)
        assertEquals("重试成功后才关栏", 1, harness.openedCount)
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ 点已连接项：复用会话，不重复登录
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `clicking an already connected store reuses the session without logging in again`() = runBlocking {
        val clients = mutableListOf<FakeRemoteClient>()
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            FakeRemoteClient(cfg).also { clients += it }
        }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("connected")

        // 第一次：建连。
        controller.openStore(cfg)
        awaitUntil(controller, describe = "第一次打开成功") { controller.openState == RemoteStoreController.OpenState.Idle }
        assertEquals(1, clients.size)

        // 第二次：点同一条（界面上它现在也出现在「后台连接」分组里）。
        controller.openStore(cfg)
        // 「复用」的文案分支：reuse=true（不是"正在连接"而是"正在打开"）。
        val state = controller.openState
        if (state is RemoteStoreController.OpenState.Connecting) {
            assertTrue("已连接的存储必须走 reuse 分支", state.reuse)
        }
        awaitUntil(controller, describe = "第二次打开成功") { controller.openState == RemoteStoreController.OpenState.Idle }

        assertEquals("点已连接项**不能**新建客户端（不重复登录）", 1, clients.size)
        // ⚠️ 0.1.26：导航目标是**该配置的根**，不是"此前目录"。
        // 见 `RemoteStoreController.openStore` 的 KDoc（"复用会话 ≠ 回到此前目录"）。
        // 断言只数"导了几次"，不承诺落到哪个子目录 —— 后者本类做不到。
        assertEquals("两次点击都要导航（落点是该配置的根）", 2, harness.opened.size)
        assertEquals(1, RemoteConnectionManager.count)
    }

    @Test
    fun `disconnecting reflects honestly and clears the active route`() = runBlocking {
        // 用户第 ③ 条：「显式断开 / 会话失效要如实反映」。
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("to-disconnect")
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()

        controller.openStore(cfg)
        awaitUntil(controller, describe = "先连上") { controller.openState == RemoteStoreController.OpenState.Idle }
        assertTrue(RemoteConnectionManager.isConnected(cfg.id))

        controller.disconnect(cfg)
        // ⚠️ 必须等**激活项**变 null，不能只等 `isConnected` 变 false：
        // `disconnect()` 的实现顺序是"先摘连接，再清激活项"，只等前者会撞上
        // 两者之间的那一帧（第一版就是这么红的：`isConnected` 已经 false，
        // 而 `activeConfig` 还没清 —— 那是**测试的**竞态，不是产品的）。
        //
        // ── 0.1.37：**再补一项** `onMessage`（同一形状的第二处，见下）──────────
        //
        // ## 它修的是什么（真跑出来的间歇性红）
        //
        // 实测（0.1.37 验收中，机器上有并发构建时）：本用例 **1/3 次红**，报
        // `AssertionError: 断开要有提示：[]`（`harness.messages` 还是空表）。
        // 隔离单跑 3/3 绿 ⇒ **是时序竞态，不是产品缺陷**（`RemoteStoreHost` 是对的）。
        //
        // ## 窗口在哪
        //
        // `RemoteStoreHost.disconnect()` 内部是（`RemoteStoreHost.kt:690-701`）：
        // ```
        // scope.launch {
        //     RemoteConnectionManager.disconnect(config.id)   // ← ① 连接断开
        //     if (activeConfig?.id == config.id) setActive(null)  // ← ② 激活项清掉
        //     onMessage("已断开「…」")                        // ← ③ 提示（**晚一步**）
        //     onDisconnected(config)
        // }
        // ```
        // 而本用例原来只等 ①②：
        // ```
        // awaitUntil { !isConnected(cfg.id) && activeConfig.value == null }   // ①② 到位就返回
        // assertTrue(messages.any { it.contains("已断开") })                   // ③ 可能还没跑
        // ```
        // ⇒ **①② 已成立、③ 未执行**的那一帧，等待就返回了 ⇒ 断言读到空表。
        //
        // ## 为什么这是"补全"而不是"放宽"（断言一个字没动）
        //
        // 下面那条 `assertTrue(...)` **原文保留**。改的只是**等待条件**：
        // 把 ③ 也纳入"落地"的判据 —— 这正是本用例**自己**在上一段注释里宣布的原则
        // （"等最终落地，不等中间帧"）。当初只是漏了 `onMessage` 这一项。
        //
        // ⚠️ 这与该用例 `:323-324` 记录的第一版竞态**完全同形**：
        //   同一个 `scope.launch`、同一个失败形态、同一个修法，只是漏了**第三项**。
        //   ⇒ 所以它不是"新发现的偶发问题"，而是**上一次修竞态时补了一半**。
        //
        // ## 🔴 证据分档（**不要把这个 awaitUntil 简化回两项**）
        //
        // 下一个人看到这里有三项，很自然会想"为什么要等提示？前两项不是已经够了吗"。
        // 答案不是"够不够"，而是**证据支持到什么程度**。逐层标清，包括**失败的那一层**：
        //
        // | 层 | 证据 | 强度 |
        // |---|---|---|
        // | **现象** | 0.1.37 验收期真红过一次：`AssertionError: 断开要有提示：[]`（Gradle 日志与 XML 都在） | **强**（缺陷真实发生过） |
        // | **窗口** | `RemoteStoreHost.disconnect()` 的 `scope.launch` 里 `onMessage` 排在 `disconnect` / `setActive` **之后**（结构决定，非推测） | **强** |
        // | **逻辑** | 把"提示已发出"纳入等待 ⇒ 上述窗口在结构上不存在 | **强** |
        // | **变异** | 试图把修复改回去、期望偶发红 ⇒ **没能复现**（见下） | ❌ **失败** |
        //
        // ### 变异为什么算"失败"（如实标注，**不编解释**）
        //
        // 做过三次尝试，全部绿：
        // ```
        // · 只回退 predicate（保留 CopyOnWriteArrayList）⇒ 隔离单跑 3 次：3/3 绿
        // · 加 6 个 CPU 占满进程后隔离单跑 3 次        ⇒ 3/3 绿
        // · 整轮全量跑 1 次                              ⇒ 绿（0 failures）
        // ```
        // 而**原始缺陷**在整轮全量里是 **1/3 次红**。
        //
        // ⇒ 所以本修复**没有"改回去必红"的变异实证**。它靠的是上表**前三层**证据。
        // ⇒ **失败的原因我不知道，这里不写推测** —— 写一个"听起来合理"的解释
        //   （"负载不够高" / "时序窗口太窄"）会让人以为已经查清，而实际没有。
        //   已知的只有：这个红**对负载/时序敏感**，复现成本高、收益仅是多一层证据。
        //
        // ### ⚠️ 若将来有人要把它简化回两项
        //
        // 那等于**撤销一次有现象证据的修复**，理由是"我现在跑不出来"。
        // 而间歇性缺陷的判据**本来就不能靠"跑一次是绿的"**。
        // ⇒ 要撤销，请先拿出"这个红与 `onMessage` 无关"的证据（例如：证明提示在
        //   `activeConfig` 变 null **之前**必然已经发出）—— 而那与 `RemoteStoreHost`
        //   当前的实现顺序矛盾。
        awaitUntil(controller, timeoutMs = 2_000, describe = "断开要落地（含清激活项、含提示）") {
            !RemoteConnectionManager.isConnected(cfg.id) &&
                RemoteStoreStore.activeConfig.value == null &&
                harness.messages.any { it.contains("已断开") }
        }
        assertNull("断开后激活项要清掉（否则路由会拿着死配置每次触发重连）", RemoteStoreStore.activeConfig.value)
        assertTrue("断开要有提示：${harness.messages}", harness.messages.any { it.contains("已断开") })
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ 连点不同项：旧请求不能覆盖新选择
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `clicking another store makes the older request irrelevant`() = runBlocking {
        // 用户第 ④ 条：**旧请求不能覆盖新选择**。
        //
        // 构造：A 连得**很慢**（300ms），B 连得**很快**。先点 A 再立刻点 B。
        // 改前：两个协程并行，A 后回来 ⇒ 界面被拽到 A（用户点了 B 却进了 A）。
        // 现在：点 B 时 A 的 job 被 cancel + 代次递增 ⇒ A 的回包一律丢弃。
        val slow = config("slow-A")
        val fast = config("fast-B")
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            if (cfg.id == slow.id) SlowClient(cfg, delayMs = 300) else FakeRemoteClient(cfg)
        }
        val harness = Harness()
        val controller = harness.controller(scope)

        controller.openStore(slow)
        delay(30) // 让 A 真的进到连接里
        controller.openStore(fast)

        awaitUntil(controller, describe = "最后一次点击应当成功") {
            controller.openState == RemoteStoreController.OpenState.Idle
        }
        // 再等一会儿，让 A 的回包有机会（错误地）到达。
        delay(600)

        assertEquals(
            "只有最后一次点击（fast-B）能产生导航：${harness.opened}",
            1,
            harness.opened.size,
        )
        val navigatedPath = (harness.opened.single() as FileLocation.RemotePath).path
        assertTrue("导航目标必须来自 B 的根目录，实际：$navigatedPath", navigatedPath.isEmpty() || navigatedPath == "/")
        assertEquals("关栏只该发生一次", 1, harness.openedCount)
        assertNull("过期回包不该留下失败态", controller.failureOf(slow.id))
    }

    @Test
    fun `dismissing while connecting drops back to idle without an error`() = runBlocking {
        // 「取消」不是失败：不该弹错误，也不该把已经建好的连接断掉
        // （用户第 ③ 条：从远端切到本地不主动断开，同一口径）。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg -> SlowClient(cfg, delayMs = 300) }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("cancelled")

        controller.openStore(cfg)
        assertTrue(controller.isOpening(cfg.id))
        controller.dismissOpen()

        assertEquals("取消后立刻回到空闲（不能停在转圈）", RemoteStoreController.OpenState.Idle, controller.openState)
        assertFalse(controller.isOpening(cfg.id))
        assertTrue("取消不该弹错误：${harness.messages}", harness.messages.isEmpty())

        // 连接本身仍可能建好（进了后台连接分组），用户可切回 —— 这里不断言必须断开，
        // 只断言"没有产生导航 / 没有关栏"。
        assertEquals(0, harness.opened.size)
        assertEquals(0, harness.openedCount)
    }

    @Test
    fun `dismiss on idle is a no-op`() = runBlocking {
        val harness = Harness()
        val controller = harness.controller(scope)
        controller.dismissOpen()
        assertEquals(RemoteStoreController.OpenState.Idle, controller.openState)
        controller.retryOpen() // 没有失败项时也不该崩
        assertEquals(RemoteStoreController.OpenState.Idle, controller.openState)
    }

    // ════════════════════════════════════════════════════════════════
    //  行内查询 API（侧栏 owner 接线时用这三个 + openState）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `inline queries are per store id`() = runBlocking {
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            if (cfg.id == "broken") FakeRemoteClient(cfg, RemoteError.Connect("找不到主机")) else SlowClient(cfg, 300)
        }
        val harness = Harness()
        val controller = harness.controller(scope)

        controller.openStore(config("broken"))
        awaitUntil(controller, describe = "broken 应当失败") {
            controller.openState is RemoteStoreController.OpenState.Failed
        }
        assertNotNull("失败的那条能查到原因", controller.failureOf("broken"))
        assertNull("**其它**存储不该被这条失败连累", controller.failureOf("another-store"))
        assertFalse(controller.isOpening("another-store"))
    }

    /**
     * 慢客户端：连接要花 [delayMs]，然后成功。
     *
     * 用 `delay`（挂起点）而不是 `Thread.sleep` —— 这一组测的是**状态机时序**
     * （谁的回包被丢弃），不是"阻塞读能不能被打断"（那个在
     * `RemoteTimeoutTest` 里用真阻塞测）。用挂起点让取消在这里是**立即**生效的，
     * 于是"旧回包被丢弃"这条能稳定复现而不是靠运气。
     */
    private class SlowClient(
        override val config: RemoteConfig,
        private val delayMs: Long,
    ) : com.cufiles.data.remote.RemoteClient by FakeRemoteClient(config) {
        /**
         * ⚠️ 必须**转发到一个真的 delegate**，而不是自己回一个 `Result.success`。
         *
         * 第一版就是自己回的（`return Result.success(config.normalizedRoot)`），
         * 于是 `by FakeRemoteClient(config)` 背后那个实例的 `connected` 一直是
         * `false` —— 紧接着的 `list()` 走到 `FakeRemoteClient` 里报
         * 「尚未连接服务器」，用例红在"打开应当成功"上。
         ** 那是**测试脚手架**的错，不是产品的错（产品里 list 用的就是 connect 建好的那条客户端）。
         */
        private val delegate = FakeRemoteClient(config)

        override suspend fun connect(): Result<String> {
            delay(delayMs)
            return delegate.connect()
        }

        override suspend fun list(path: String): Result<List<com.cufiles.data.remote.RemoteEntry>> =
            delegate.list(path)

        override fun isAlive(): Boolean = delegate.isAlive()

        override fun close() = delegate.close()
    }

    // ════════════════════════════════════════════════════════════════
    //  0.1.24 t7：Connecting / Listing 两段必须都能被观察到
    // ════════════════════════════════════════════════════════════════
    //
    // ## 为什么这条不能用"最终成功"来替代
    //
    // 改前 `Connecting` 一个态盖住建连与列目录两段。用户看到的是"正在连接"一直转，
    // 分不清是"地址填错了"还是"目录太大"。修法是**把两段分开**。
    //
    // 而"分开"这件事**只有在两段都能被观察到时才算实现**：
    // - 若 `Listing` 的赋值与 `Idle` 落在同一帧（中间没有任何可观察点），
    //   用户永远看不到「正在读取目录…」⇒ **等于没做**；
    // - 若做成"列目录完成之后才切 Listing"⇒ 那一帧直接 Idle ⇒ **同样等于没做**。
    //
    // ⇒ 本组用**采样**（在打开过程中反复读 `phaseOf`）来断言两段都出现过。
    // 采样不引入人为延迟（用户硬要求不要为了动画拖时间）；它只是"看着"状态变化。
    // 为了在两段上都有足够的观察窗口，假客户端的连接与列目录各带一个小延迟。

    @Test
    fun `both connecting and listing phases are observable during an open`() = runBlocking {
        // 连接慢 150ms、列目录慢 150ms ⇒ 两段各有 150ms 窗口，采样必然命中。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg -> SlowBothClient(cfg) }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("two-phases")

        val seen = mutableListOf<RemoteStoreController.OpenPhase?>()
        controller.openStore(cfg)
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            seen += controller.phaseOf(cfg.id)
            if (controller.openState == RemoteStoreController.OpenState.Idle) break
            delay(5)
        }

        assertTrue(
            "必须观察到「正在连接」这一段，实际采样序列：$seen",
            seen.contains(RemoteStoreController.OpenPhase.CONNECTING),
        )
        assertTrue(
            "必须观察到「正在读取目录」这一段（否则两段等于没分开），实际采样序列：$seen",
            seen.contains(RemoteStoreController.OpenPhase.LISTING),
        )
        // 顺序也要对：先 CONNECTING 后 LISTING
        val firstConnecting = seen.indexOf(RemoteStoreController.OpenPhase.CONNECTING)
        val firstListing = seen.indexOf(RemoteStoreController.OpenPhase.LISTING)
        assertTrue(
            "顺序必须是 建连 → 列目录（实际 firstConnecting=$firstConnecting firstListing=$firstListing）",
            firstConnecting >= 0 && firstListing > firstConnecting,
        )
        assertEquals("最终必须回到 Idle", RemoteStoreController.OpenState.Idle, controller.openState)
    }

    @Test
    fun `isOpening spans both phases so the row spinner never blinks off`() = runBlocking {
        // 用户报过"转了一下就不转了"。若 `isOpening` 在 Listing 阶段变 false，
        // 侧栏那一行的转圈会在"建连完成、目录还没出来"时消失 —— 正是那个观感。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg -> SlowBothClient(cfg) }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("no-blink")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "应当进入建连段") {
            controller.phaseOf(cfg.id) == RemoteStoreController.OpenPhase.CONNECTING
        }
        assertTrue("CONNECTING 段的 isOpening 必须为 true", controller.isOpening(cfg.id))
        assertFalse("CONNECTING 段不是 isListing", controller.isListing(cfg.id))

        awaitUntil(controller, describe = "应当进入列目录段") {
            controller.phaseOf(cfg.id) == RemoteStoreController.OpenPhase.LISTING
        }
        assertTrue("LISTING 段的 isOpening **仍然是** true（转圈不能中途消失）", controller.isOpening(cfg.id))
        assertTrue("LISTING 段的 isListing 为 true", controller.isListing(cfg.id))

        awaitUntil(controller, describe = "最终完成") {
            controller.openState == RemoteStoreController.OpenState.Idle
        }
        assertFalse("完成后 isOpening 为 false", controller.isOpening(cfg.id))
        assertNull("完成后 phaseOf 为 null", controller.phaseOf(cfg.id))
    }

    @Test
    fun `clicking the same store twice while it is opening does not start a second connect`() = runBlocking {
        // 用户连点同一行（手抖 / 以为没点上）时不该发起第二次握手：
        // 家用 NAS 常常只允许一条控制连接（"too many connections"）。
        var connects = 0
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            connects++
            SlowBothClient(cfg)
        }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("double-click")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "应当进入建连段") {
            controller.phaseOf(cfg.id) == RemoteStoreController.OpenPhase.CONNECTING
        }
        controller.openStore(cfg)   // 连点
        controller.openStore(cfg)   // 再连点

        awaitUntil(controller, describe = "第一次应当完成") {
            controller.openState == RemoteStoreController.OpenState.Idle
        }
        assertEquals("连点同一行只能发起**一次**连接", 1, connects)
        assertEquals("也只能导航一次", 1, harness.opened.size)
    }

    @Test
    fun `a failure during listing clears the phase instead of staying in listing`() = runBlocking {
        // 用户要求"失败/超时/取消必须清除加载态"。列目录段失败若停在 Listing，
        // 侧栏那一行会永久显示"正在读取目录…" —— 那是"一直转圈"的另一种形态。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg ->
            SlowBothClient(cfg, failList = true)
        }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("list-fails")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "列目录失败要落到 Failed") {
            controller.openState is RemoteStoreController.OpenState.Failed
        }
        assertNull("失败后不能停在 Listing（phaseOf 必须为 null）", controller.phaseOf(cfg.id))
        assertFalse("失败后 isOpening 为 false", controller.isOpening(cfg.id))
        val failed = controller.openState as RemoteStoreController.OpenState.Failed
        assertTrue("原因要能读懂：${failed.reason}", failed.reason.contains("读取目录失败", ignoreCase = true) || failed.reason.contains("不存在"))
        assertEquals("失败时不能关栏", 0, harness.openedCount)
    }

    /**
     * 连接与列目录各慢 150ms 的客户端。
     *
     * ⚠️ 必须把调用**转发给真正的 delegate**（`FakeRemoteClient`），
     * 否则它的 `connected` 一直是 false，紧接着的 `list()` 会报「尚未连接服务器」——
     * 那是测试脚手架的错，不是产品的错（`RemoteStoreOpenStateTest` 第一版撞过这个坑）。
     */
    private class SlowBothClient(
        override val config: RemoteConfig,
        private val failList: Boolean = false,
    ) : com.cufiles.data.remote.RemoteClient by FakeRemoteClient(config) {
        private val delegate = FakeRemoteClient(config)

        override suspend fun connect(): Result<String> {
            delay(150)
            return delegate.connect()
        }

        override suspend fun list(path: String): Result<List<com.cufiles.data.remote.RemoteEntry>> {
            delay(150)
            if (failList) return Result.failure(com.cufiles.data.remote.RemoteError.NotFound(path))
            return delegate.list(path)
        }

        override fun isAlive(): Boolean = delegate.isAlive()

        override fun close() = delegate.close()
    }

    // ════════════════════════════════════════════════════════════════
    //  0.1.24 t7 四：按 configId 精确断开花落（六条判据）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `disconnecting mid-open drops the phase and discards the late result`() = runBlocking {
        // 用户硬要求：断开 A 后，A 尚未完成的请求**不得**把已经回本的栏拉回远端。
        //
        // 机制是**代次递增 + job cancel**（两道）。本用例让 A 很慢，
        // 断开后等足够久，断言"全都没发生"。
        RemoteConnectionManager.clientFactory = RemoteClientFactory { cfg -> SlowBothClient(cfg) }
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("disconnect-mid-open")

        controller.openStore(cfg)
        awaitUntil(controller, describe = "应当进入建连段") {
            controller.phaseOf(cfg.id) == RemoteStoreController.OpenPhase.CONNECTING
        }
        assertTrue("前置：已登记为活会话？还未 —— 连接尚未完成", !controller.openConfigIds().contains(cfg.id))

        controller.disconnect(cfg)

        // ① 加载态立刻清掉（不能停在 Connecting/Listing）
        assertEquals("断开后立刻回到 Idle（不能停在转圈）", RemoteStoreController.OpenState.Idle, controller.openState)
        // ② 等足够久让 A 的迟到回包有机会（错误地）到达
        delay(800)

        assertEquals("迟到回包不得触发导航", 0, harness.opened.size)
        assertEquals("迟到回包不得关栏", 0, harness.openedCount)
        assertEquals("迟到回包不得改 openState", RemoteStoreController.OpenState.Idle, controller.openState)
        // ③ 会话确实断了
        assertFalse("A 的会话必须已从后台连接移除", RemoteConnectionManager.isConnected(cfg.id))
        // ④ **保存的配置必须还在**（用户原话：保留"网络存储"里的保存配置）
        assertTrue(
            "断开只移会话，**不能删保存的配置**",
            RemoteStoreStore.stores.value.any { it.id == cfg.id },
        )
        // ⑤ 会话根已遗忘（重连后要重新取，不能用旧会话的边界）
        assertNull("会话根必须遗忘", RemoteSessions.of(cfg.id))
        // ⑥ 它不在活会话集合里
        assertFalse(controller.openConfigIds().contains(cfg.id))
    }

    @Test
    fun `openConfigIds tracks live sessions not saved configs`() = runBlocking {
        // 这两个集合**语义不同**：`stores` = 用户保存的配置；`openConfigIds()` = 已建立的会话。
        // 导航层拿 `stores` 去问"这一栏还在不在远端"会得到错的答案（配置还在，连接没了）。
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        val harness = Harness()
        val controller = harness.controller(scope)
        val cfg = config("live-vs-saved")

        assertTrue("保存的配置一开始就在", RemoteStoreStore.stores.value.any { it.id == cfg.id })
        assertTrue("但还没有活会话", controller.openConfigIds().isEmpty())

        controller.openStore(cfg)
        awaitUntil(controller, describe = "打开完成") { controller.openState == RemoteStoreController.OpenState.Idle }
        assertTrue("连上之后才有活会话", controller.openConfigIds().contains(cfg.id))

        controller.disconnect(cfg)
        awaitUntil(controller, timeoutMs = 2_000, describe = "断开落地") {
            !controller.openConfigIds().contains(cfg.id)
        }
        assertTrue(
            "断开后**保存的配置仍在**（这正是两个集合的区别）",
            RemoteStoreStore.stores.value.any { it.id == cfg.id },
        )
    }
}
