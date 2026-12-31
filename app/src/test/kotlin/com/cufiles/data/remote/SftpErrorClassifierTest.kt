package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.SocketException
import java.net.UnknownHostException
import java.nio.channels.ClosedChannelException

/**
 * **`Pipe closed` 来源三分**的守门测试（0.1.24 t18 第 1 步）。
 *
 * ## 这个文件守的那条硬判据（队长裁决）
 * > **同一个 `IOException("Pipe closed")`，在「我方关闭」时必须是 `Cancelled`，
 * > 在「通道死」时必须是 `Recoverable`，在「真断网」时必须是 `NeedsUser`。
 * > 这三种**必须能被测试区分**。**
 *
 * ## ⚠️ 反例验证（本轮硬门槛）
 *
 * 本文件每条断言都经过"临时改坏实现 ⇒ 它会红"的验证，记录在
 * `docs/T18-SFTP-LEASE.md` §4。**没有这一步的守门测试按"可能永远绿"看待。**
 *
 * ## ⚠️ 它守不住什么
 *
 * 只验"分类函数"本身，**不验**"真实 SFTP 场景下会不会真的走到这个分类"
 * —— 那是 `SftpLeaseLiveTest`（真实 sshd）与故障注入测试的事。
 */
class SftpErrorClassifierTest {

    private fun classify(
        error: Throwable,
        aborted: Boolean = false,
        closedByUs: Boolean = false,
        stale: Boolean = false,
        isWrite: Boolean = false,
    ) = SftpErrorClassifier.classify(error, aborted, closedByUs, stale, isWrite)

    // ════════════════════════════════════════════════════════════════
    //  ① 同一个字符串，三种真因 ⇒ 三种分类（核心判据）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `the same Pipe closed string classifies differently by origin`() {
        // ⚠️ 三个异常**字面完全相同** —— 这是本缺陷的全部难点。
        val ours = IOException("Pipe closed")
        val channelDead = IOException("Pipe closed")
        val networkDown = IOException("Pipe closed")

        // 我方关闭（取消 / abandon / 下游 close）⇒ 正常收尾
        val a = classify(ours, closedByUs = true)
        assertTrue(
            "我方关的必须是 Cancelled（否则会向用户报「连接故障」而其实是他自己取消的）：$a",
            a is OperationResult.Cancelled,
        )

        // 用户已取消 ⇒ 也是正常收尾（意图最高优先）
        val b = classify(ours, aborted = true)
        assertTrue("用户取消必须是 Cancelled：$b", b is OperationResult.Cancelled)

        // 通道死（服务端踢了 sftp 子通道）⇒ 可恢复
        val c = classify(channelDead)
        assertTrue(
            "通道死必须是 Recoverable（可在新通道上重试）：$c",
            c is OperationResult.Recoverable,
        )

        // 真网络断 —— 用真实的网络异常类型，而不是同一个 IOException
        val d = classify(SocketException("Network is unreachable"))
        assertTrue(
            "真网络失败必须是 NeedsUser（给重试入口）：$d",
            d is OperationResult.NeedsUser,
        )

        // 三者互不相等（证明它们真的被区分了）
        assertFalse("Cancelled 与 Recoverable 不能混为一谈", a::class == c::class)
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 各"通道已关"信号的识别
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `channel gone signals are recognised across platforms`() {
        val signals = listOf(
            IOException("Pipe closed"),
            IOException("Broken pipe"),
            IOException("channel is closed"),
            IOException("connection is closed"),
            IOException("Session is down"),
            ClosedChannelException(),
            EOFException(),
        )
        for (signal in signals) {
            assertTrue(
                "必须识别为「通道已关」：${signal::class.java.simpleName}: ${signal.message}",
                SftpErrorClassifier.isChannelGoneSignal(signal),
            )
            val result = classify(signal)
            assertTrue(
                "通道已关应判 Recoverable（读类）：$result",
                result is OperationResult.Recoverable,
            )
        }
    }

    @Test
    fun `cause chain is inspected not just the outer exception`() {
        // 真实情况：外层是 Pipe closed，内层才是真因。
        // ⚠️ 这正是用户要求"保留真正的首个异常"的原因 —— 只看最外层永远分不清。
        val wrapped = IOException("Pipe closed", ClosedChannelException())
        assertTrue("必须能穿透 cause 链识别", SftpErrorClassifier.isChannelGoneSignal(wrapped))

        val network = IOException("Pipe closed", java.net.NoRouteToHostException("no route"))
        assertTrue(
            "内层是网络失败时也要识别出来",
            SftpErrorClassifier.isNetworkFailure(network),
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ 读 vs 写：ResultUnknown 只属于写类
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `write operations produce ResultUnknown but reads never do`() {
        val disconnect = IOException("Pipe closed")

        val write = classify(disconnect, isWrite = true)
        assertTrue(
            "写途中断线必须是 ResultUnknown（服务器可能已执行，不得无条件重放）：$write",
            write is OperationResult.ResultUnknown,
        )

        val read = classify(disconnect, isWrite = false)
        assertTrue("读中断线是可安全重试的：$read", read is OperationResult.Recoverable)
        assertFalse(
            "**读类绝不能产生 ResultUnknown** —— 那会把可自动恢复的情形说成需要人工核对",
            read is OperationResult.ResultUnknown,
        )
    }

    @Test
    fun `no read classification ever yields ResultUnknown for any input`() {
        // 穷举一批典型失败，逐个断言"读类不产生 ResultUnknown"。
        val failures = listOf(
            IOException("Pipe closed"),
            IOException("Broken pipe"),
            EOFException(),
            ClosedChannelException(),
            SocketException("Connection reset"),
            UnknownHostException("nope.invalid"),
            RemoteError.Timeout("读文件内容", 30_000),
            RemoteError.Denied("没有权限"),
            RemoteError.NotFound("/x"),
            RemoteError.Auth("认证失败"),
            IllegalStateException("unexpected"),
        )
        for (failure in failures) {
            val result = classify(failure, isWrite = false)
            assertFalse(
                "读类对「${failure::class.java.simpleName}: ${failure.message}」不得产生 ResultUnknown（实际 $result）",
                result is OperationResult.ResultUnknown,
            )
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ 不盲目重试的四种（需用户处理）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `credential permission and path errors need the user and are not retried`() {
        val cases = mapOf<Throwable, SuggestedAction>(
            RemoteError.Auth("认证失败：530") to SuggestedAction.EDIT_CREDENTIALS,
            RemoteError.Denied("没有权限") to SuggestedAction.CHECK_PERMISSIONS,
            RemoteError.NotFound("/nope") to SuggestedAction.GO_BACK,
        )
        for ((error, expected) in cases) {
            val result = classify(error)
            assertTrue(
                "「${error.message}」必须是 NeedsUser（不得盲目重试）：$result",
                result is OperationResult.NeedsUser,
            )
            assertEquals(
                "建议入口要对应原因",
                expected,
                (result as OperationResult.NeedsUser).action,
            )
        }
    }

    @Test
    fun `host key mismatch is never auto trusted`() {
        // 用户硬要求：「禁止关闭 SSH 主机校验来"修好连接"」。
        // ⇒ 主机密钥变化必须是 NeedsUser + 核对指纹入口，**不能**判成可恢复。
        val mismatch = RemoteError.Connect("服务器主机密钥已变化")
        val result = classify(mismatch)
        assertFalse(
            "主机密钥变化绝不能判成 Recoverable（那会导致自动重连到未知主机）：$result",
            result is OperationResult.Recoverable,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑤ 代次过期：旧回调必须丢弃
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a stale generation callback is discarded not surfaced`() {
        // 用户要求：「旧连接的失败回调不能关闭新连接」。
        val stale = classify(IOException("Pipe closed"), stale = true)
        assertTrue(
            "旧代次的失败必须丢弃（否则会把用户刚恢复的连接又打断）：$stale",
            stale is OperationResult.Cancelled,
        )
    }

    @Test
    fun `generation tracks each new session`() {
        SftpSessionGeneration.resetForTest()
        assertEquals("初始代次", 0L, SftpSessionGeneration.current)
        val first = SftpSessionGeneration.next()
        assertEquals("第一次新建会话 ⇒ 1", 1L, first)
        assertTrue("当前代次匹配", SftpSessionGeneration.isCurrent(first))
        val second = SftpSessionGeneration.next()
        assertEquals("第二次 ⇒ 2", 2L, second)
        assertFalse(
            "旧代次必须不再被认作当前 —— 否则旧回调会动新连接",
            SftpSessionGeneration.isCurrent(first),
        )
        SftpSessionGeneration.resetForTest()
    }

    @Test
    fun `user intent is tracked separately from generation`() {
        SftpSessionGeneration.resetForTest()
        val gen = SftpSessionGeneration.next()
        assertTrue("默认用户是要的", SftpSessionGeneration.userWantsIt)

        SftpSessionGeneration.markUserWantsIt(false)
        assertFalse("用户断开后意图为 false", SftpSessionGeneration.userWantsIt)
        assertTrue(
            "⚠️ 用户断开**不改变代次** —— 两件事必须分开存（否则恢复逻辑会互相覆盖）",
            SftpSessionGeneration.isCurrent(gen),
        )

        SftpSessionGeneration.markUserWantsIt(true)
        SftpSessionGeneration.resetForTest()
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑥ AbortHook：原子性 + 已取消则立即中止
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `abort hook executes immediately when already cancelled`() {
        val hook = AtomicAbortHook()
        hook.cancel()   // 先取消
        var executed = false
        val registration: Closeable = hook.bind { executed = true }
        assertTrue(
            "**已取消时 bind 必须当场执行** —— 否则会出现「创建了通道但没人关」（用户取消无效）",
            executed,
        )
        registration.close()   // 已执行过，注销无害
        assertTrue("注销不应重复执行", executed)
    }

    @Test
    fun `abort hook unregister prevents double execution`() {
        val hook = AtomicAbortHook()
        var count = 0
        val registration = hook.bind { count++ }
        registration.close()   // 正常结束：注销
        hook.cancel()          // 之后才取消
        assertEquals("注销后取消不得再执行动作", 0, count)
    }

    @Test
    fun `abort hook cancel is idempotent`() {
        val hook = AtomicAbortHook()
        var count = 0
        hook.bind { count++ }
        hook.cancel()
        hook.cancel()
        hook.cancel()
        assertEquals("多次 cancel 只执行一次", 1, count)
    }

    @Test
    fun `checkActive throws OperationAborted after cancel`() {
        val hook = AtomicAbortHook()
        hook.checkActive()   // 未取消：不抛
        hook.cancel()
        try {
            hook.checkActive()
            throw AssertionError("取消后 checkActive 必须抛 OperationAborted")
        } catch (expected: OperationAborted) {
            // 期望
        }
    }

    @Test
    fun `OperationAborted is a CancellationException so coroutines treat it as cancellation`() {
        // 它必须是 CancellationException 的子类 —— 否则 `runCatching` 会把它当普通失败，
        // 而"用户取消"就会被报成错误。
        val aborted = OperationAborted()
        assertTrue(
            "必须是 kotlinx.coroutines.CancellationException 的子类",
            aborted is kotlinx.coroutines.CancellationException,
        )
    }
}
