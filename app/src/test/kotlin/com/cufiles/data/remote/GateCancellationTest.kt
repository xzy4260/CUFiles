package com.cufiles.data.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.InputStream

/**
 * **按连接闸门（`RemoteConnection.gate`）的故障注入测试**（0.1.24 t18 第 1 步，P0）。
 *
 * ## 它守的那个缺陷（审计发现，我方核实）
 *
 * 改前 `RemoteFileRepository.openRead` 的形态：
 * ```kotlin
 * gate.lock()
 * val outcome = runStage(…) { client.openRead(path).getOrThrow() }
 * when (outcome) {
 *     is TimedOut -> { gate.unlock(); … }          // ← 只有这里解锁
 *     is Done -> FileResult.ok(GateReleasingStream(…))   // 锁随流释放
 * }
 * ```
 * **⇒ `runStage` 抛 `CancellationException`（用户取消 / 协程取消）时，
 * 两个分支都不走 ⇒ `gate` 永不释放。**
 * 而 `gate` 是**按连接**的 `Mutex` ⇒ **两栏永久阻塞，且无任何提示**。
 *
 * **⇒ 这与用户原话的反面**：*「取消时释放本次操作占用的句柄」* ——
 * 改前不是"误关另一栏"，是**永不释放**，比误关更糟。
 *
 * ## 修法：`handedOff` 标志 + `finally`
 *
 * | 路径 | `handedOff` | `finally` 动作 | 锁由谁释放 |
 * |---|---|---|---|
 * | 成功拿到流 | **true** | 不解锁 | `GateReleasingStream.close()` |
 * | 超时 | false | 解锁 | `finally` |
 * | **取消 / 异常** | false | **解锁** | `finally` ← **本 P0** |
 *
 * **⚠️ 为什么不能无条件 `finally { unlock() }`**：
 * 成功路径解锁责任已交给流 —— 无条件解锁会让"流还活着时另一栏进来"，
 * **那正是 t12 修的「流被另一栏踩死」复发**。
 *
 * ## 反例验证（本轮硬门槛）
 * 把 `finally { if (!handedOff) gate.unlock() }` 改回"只在 TimedOut 分支解锁" ⇒
 * `cancellation releases the gate` 与 `a cancelled read does not block the other pane` **两条会红**。
 * 证据见 `docs/T18-SFTP-LEASE.md` §4。
 */
class GateCancellationTest {
    @Test fun `timing out behind another reader cannot abandon that reader or release its gate`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "owner")
        val gate = kotlinx.coroutines.sync.Mutex(locked = true)
        val abandoned = java.util.concurrent.atomic.AtomicBoolean(false)
        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config = cfg
            override fun abandonOperation() { abandoned.set(true) }
        }
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })
        RemoteTimeouts.listTimeoutOverrideMs = 100
        try {
            assertTrue(repo.list(remoteRootLocation(cfg)).isFailure)
            assertTrue(withTimeout(2_000) { repo.openRead(remoteRootLocation(cfg, "/pending.txt")) }.isFailure)
            assertTrue(gate.isLocked)
            assertFalse(abandoned.get())
        } finally { gate.unlock() }
    }

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        SftpSessionGeneration.resetForTest()
    }

    @After
    fun tearDown() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        SftpSessionGeneration.resetForTest()
    }

    /** 一个 `openRead` 会**挂住直到被取消**的假 client。 */
    private fun hangingClient(cfg: RemoteConfig, onEnter: CompletableDeferred<Unit>): RemoteClient =
        object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<InputStream> {
                onEnter.complete(Unit)
                // 模拟"阻塞在 socket 读上"：一个不会自己结束的挂起点。
                // ⚠️ 这里用 `awaitCancellation` 而不是 `delay` —— 因为要模拟
                // "协程被取消时才退出"，与真实阻塞读被 `channel.disconnect()` 打断同形。
                kotlinx.coroutines.awaitCancellation()
            }
        }

    // ════════════════════════════════════════════════════════════════
    //  ① 核心：取消路径必须释放闸门
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `cancellation releases the gate`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "gate-cancel")
        val gate = kotlinx.coroutines.sync.Mutex()
        val entered = CompletableDeferred<Unit>()
        val client = hangingClient(cfg, entered)
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })

        // 起一个会被取消的 openRead
        val job = launch(Dispatchers.IO) {
            repo.openRead(remoteRootLocation(cfg, "/f.bin"))
        }
        withTimeout(5_000) { entered.await() }   // 确认它真的进到 client.openRead 了
        job.cancel()
        job.join()

        // ⚠️ 修前：这条会**超时**（gate 永不释放）—— 那正是本 P0 的形态。
        val reacquired = withTimeout(3_000) {
            gate.tryLock()
        }
        assertTrue(
            "**取消后闸门必须已释放** —— 否则这条连接上的所有后续操作永久阻塞（改前正是如此）",
            reacquired,
        )
        gate.unlock()
    }

    @Test
    fun `a cancelled read does not block the other pane`() = runBlocking {
        // 这条直接从"用户看得见的现象"验：左栏读文件被取消后，右栏必须还能列目录。
        val cfg = FakeRemoteClient.testConfig(id = "two-panes")
        val gate = kotlinx.coroutines.sync.Mutex()
        val entered = CompletableDeferred<Unit>()
        // ⚠️ 必须让 `list` 能成功，否则这条测的就不是"锁泄漏"而是"没连接"
        // （GIGO：`FakeRemoteClient.list` 在未连接时返回 Connect 失败，
        //  于是 `isOk` 恒 false —— 那样即使锁没泄漏，测试也会红，
        //  红的原因却与我们要守的那件事无关。）
        val base = FakeRemoteClient(cfg)
        // ⚠️ 必须真的连一次 —— `FakeRemoteClient.list` 在未连接时返回 `Connect` 失败。
        assertTrue("前置：fake client 要连上", base.connect().isSuccess)
        val client = object : RemoteClient by base {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<InputStream> {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
        }
        val repoLeft = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })
        val repoRight = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })

        val leftJob = launch(Dispatchers.IO) { repoLeft.openRead(remoteRootLocation(cfg, "/a.bin")) }
        withTimeout(5_000) { entered.await() }
        leftJob.cancel()
        leftJob.join()

        // 右栏列目录：修前会在这里**永久挂住**（gate 被左栏的取消泄漏了）
        val listed = withTimeout(5_000) {
            withContext(Dispatchers.IO) { repoRight.list(remoteRootLocation(cfg)) }
        }
        assertTrue(
            "左栏取消后，右栏必须能继续工作（改前：gate 泄漏 ⇒ 右栏永久阻塞、无提示）",
            listed.isOk,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 反例保护：成功路径**不能**在返回前解锁
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a successful read keeps the gate until the stream is closed`() = runBlocking {
        // ⚠️ 这条守的是"修 P0 时不要引入 t12 那个 bug 的复发"：
        // 若 `finally` 无条件 unlock，成功返回后锁立刻释放 ⇒ 流还活着时另一栏能进来
        // ⇒ FTP 的 list 会关掉数据连接、SFTP 不能并发读 ⇒ **流被踩死**。
        val cfg = FakeRemoteClient.testConfig(id = "keep-gate")
        val gate = kotlinx.coroutines.sync.Mutex()
        val payload = "abc".toByteArray()
        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<InputStream> =
                Result.success(java.io.ByteArrayInputStream(payload))
        }
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })

        val result = repo.openRead(remoteRootLocation(cfg, "/f.bin"))
        assertTrue("应当拿到流：$result", result.isOk)

        // 流还没关 ⇒ 锁必须仍被持有
        assertFalse(
            "**流未关时不得释放闸门** —— 否则另一栏能进来踩死这条流（t12 的 bug 复发）",
            gate.tryLock(),
        )

        result.valueOrNull!!.close()   // 关流 ⇒ 释放

        assertTrue(
            "关流之后闸门必须释放",
            withTimeout(3_000) { gate.tryLock() },
        )
        gate.unlock()
    }

    @Test
    fun `closing the stream twice does not throw on double unlock`() = runBlocking {
        // `Mutex.unlock()` 未持锁会抛 `IllegalStateException`。
        // 取消路径上 close 可能被调两次（用户取消 + 上游 use {}）。
        val cfg = FakeRemoteClient.testConfig(id = "double-close")
        val gate = kotlinx.coroutines.sync.Mutex()
        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<InputStream> =
                Result.success(java.io.ByteArrayInputStream(ByteArray(3)))
        }
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })
        val stream = repo.openRead(remoteRootLocation(cfg, "/f.bin")).valueOrNull!!
        stream.close()
        stream.close()   // 必须不抛
        stream.close()
        assertTrue("三次 close 后闸门应处于可获取状态", withTimeout(3_000) { gate.tryLock() })
        gate.unlock()
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ 超时路径仍要释放（原有行为不能退化）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a timed out read releases the gate`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "gate-timeout")
        val gate = kotlinx.coroutines.sync.Mutex()
        val entered = CompletableDeferred<Unit>()
        // 永不返回（模拟服务器不回）。
        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<InputStream> {
                entered.complete(Unit)
                delay(Long.MAX_VALUE)
                error("unreachable")
            }
        }
        RemoteTimeouts.listTimeoutOverrideMs = 300L
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })

        val result = withTimeout(15_000) {
            withContext(Dispatchers.IO) { repo.openRead(remoteRootLocation(cfg, "/slow.bin")) }
        }
        withTimeout(5_000) { entered.await() }
        assertTrue("超时必须失败：$result", result.isFailure)

        assertTrue(
            "超时后闸门必须释放（否则两栏永久阻塞）",
            withTimeout(3_000) { gate.tryLock() },
        )
        gate.unlock()
    }
}
