package com.cufiles.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 远端进程等待逻辑的单元测试。
 *
 * ## 为什么必须写这些测试
 *
 * 用户反馈的报错是 `Dhizuku 通道不可用：Dhizuku远端进程等待失败: process hasn't exited`。
 * 这句话是 `java.lang.Process.exitValue()` 抛的 `IllegalThreadStateException`
 * 原文，即「进程还没退出就去取退出码」。但 **Dhizuku 真实通道需要 Device Owner**：
 *
 * ```bash
 * adb shell dpm set-device-owner com.rosan.dhizuku/.server.DhizukuDAReceiver
 * ```
 *
 * 这条命令**会清空设备数据**，本机是团队共用设备，按纪律不能执行。因此
 * 「真实 Dhizuku 通道」在本轮**无法端到端验证** —— 本文件用假进程把那条
 * 出错路径**逐条精确复现**，这是本机唯一能拿到的、可信的证据形式。
 *
 * ## 假进程复现的关键事实
 *
 * 用 `javap` + 反编译确认（Dhizuku-API 2.8.0）：
 *
 * - `Dhizuku.newProcess(...)` 返回 `com.rosan.dhizuku.api.DhizukuRemoteProcess`，
 *   它 `extends java.lang.Process`（所以 `waitFor(long, TimeUnit)` **存在**）；
 * - 但该 `waitFor` 内部是：
 *   ```java
 *   IRemoteProcess remote = remoteOrNull();
 *   if (remote == null) return true;              // 进程不存在 → 报"已退出"
 *   try { return remote.waitForTimeout(...); }
 *   catch (RemoteException e) { return true; }    // binder 断了 → 也报"已退出"
 *   ```
 * - 而 `exitValue()` 在进程未退出时抛 `IllegalThreadStateException("process hasn't exited")`，
 *   在 remote 为 null 时抛 `IllegalStateException("remote process has died")`。
 *
 * 于是「`waitFor` 返回 true 但 `exitValue()` 抛异常」是一个**真实成立**的路径，
 * 旧代码 `if (!finished) … ; reader.join(1_000); exitValue()` 必然踩中。
 * [FakeRemoteProcess] 默认就在复现这个行为。
 */
class RemoteProcessWaitTest {

    // ---------------------------------------------------------------------
    // 假进程
    // ---------------------------------------------------------------------

    /**
     * 可编程的假进程，复刻上面 `javap` 出来的三种真实行为。
     *
     * @param exitCode 进程最终退出码（`null` 表示永远不退出）。
     * @param exitAfterMs 用「第一次被问」起算的延迟，模拟「跑了一会儿才退出」。
     * @param waitForLies 为 `true` 时 `awaitExitClaim` **立刻**返回 `true` 但进程并未退出
     *   —— 这正是 Dhizuku 包装类在 binder 已死 / remote 为 null 时的行为，
     *   也是用户那条报错的直接来源。
     * @param waitForThrowsNotExited 为 `true` 时 `awaitExitClaim` 直接抛
     *   `IllegalThreadStateException("process hasn't exited")`，复刻另一种
     *   （服务端不吞异常、经 binder 透传的）同源路径。
     * @param remoteDies 为 `true` 时 `exitCode()` 抛
     *   `IllegalStateException("remote process has died")`（binder 已死）。
     */
    private class FakeRemoteProcess(
        override val channel: String = "Dhizuku",
        private val exitCode: Int? = 0,
        private val exitAfterMs: Long = 0,
        private val waitForLies: Boolean = false,
        private val waitForThrowsNotExited: Boolean = false,
        private val remoteDies: Boolean = false,
        private val alive: Boolean = true,
    ) : RemoteProcessHandle {

        private val created = System.nanoTime()
        private val exitCodeCalls = AtomicInteger()
        private val exitCodeAfterKillCalls = AtomicInteger()
        private val claimCalls = AtomicInteger()

        @Volatile
        var killed = false
            private set

        val exitCodeCallCount: Int get() = exitCodeCalls.get()

        /**
         * `kill()` **之后** `exitCode()` 又被调用了几次。
         *
         * 这才是要钉死的不变式：一旦判定超时并终止进程，就绝不能再回头取退出码
         * —— 那正是当初 `process hasn't exited` 的来源。
         * 中止**之前**的探测性调用是允许的（也是必要的：那是"已退出"的唯一判据）。
         */
        val exitCodeCallsAfterKill: Int get() = exitCodeAfterKillCalls.get()

        val claimCallCount: Int get() = claimCalls.get()

        override fun awaitExitClaim(timeoutMs: Long): Boolean {
            claimCalls.incrementAndGet()
            if (waitForThrowsNotExited) throw IllegalThreadStateException("process hasn't exited")
            if (waitForLies) return true
            // 真实实现会阻塞到退出或超时；这里用 sleep 模拟，语义一致。
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
            while (System.nanoTime() < deadline) {
                if (hasExited()) return true
                try {
                    Thread.sleep(1)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return hasExited()
        }

        override fun exitCode(): Int {
            exitCodeCalls.incrementAndGet()
            if (killed) exitCodeAfterKillCalls.incrementAndGet()
            if (remoteDies) throw IllegalStateException("remote process has died")
            if (!hasExited()) throw IllegalThreadStateException("process hasn't exited")
            return exitCode!!
        }

        override fun isAlive(): Boolean = alive && !hasExited()

        override fun kill() {
            killed = true
        }

        private fun hasExited(): Boolean {
            if (exitCode == null) return false
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - created)
            return elapsedMs >= exitAfterMs
        }
    }

    /** 一直阻塞到流被关闭的 InputStream，模拟「读线程被卡住」。 */
    private class BlockingInputStream : InputStream() {
        private val closed = CountDownLatch(1)

        override fun read(): Int {
            closed.await()
            return -1
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            closed.await()
            return -1
        }

        override fun close() {
            closed.countDown()
        }
    }

    /** 读到一半就抛的流，模拟「远端进程被 kill 时流报错」。 */
    private class FailingInputStream(private val payload: ByteArray) : InputStream() {
        private var index = 0
        override fun read(): Int {
            if (index < payload.size) return payload[index++].toInt() and 0xFF
            throw IOException("remote process destroyed")
        }
    }

    // ---------------------------------------------------------------------
    // 1. 正常退出
    // ---------------------------------------------------------------------

    @Test
    fun `normal exit returns the real exit code and full output`() {
        val handle = FakeRemoteProcess(channel = "Dhizuku", exitCode = 0)
        val result = RemoteCommand.run(handle, timeoutMs = 5_000) {
            ByteArrayInputStream("uid=0(root)\n".toByteArray())
        }
        assertEquals(0, result.exitCode)
        assertTrue(result.isSuccess)
        assertEquals("uid=0(root)\n", result.stdout)
        assertFalse("正常退出不该 kill 进程", handle.killed)
    }

    @Test
    fun `non zero exit code is reported as a result not an exception`() {
        // 契约：`test -e` 这类命令的正常失败就是退出码 1，**不抛异常**。
        val handle = FakeRemoteProcess(exitCode = 1)
        val result = RemoteCommand.run(handle, timeoutMs = 5_000) { ByteArrayInputStream(ByteArray(0)) }
        assertEquals(1, result.exitCode)
        assertFalse(result.isSuccess)
    }

    @Test
    fun `process that exits slightly later is still awaited correctly`() {
        val handle = FakeRemoteProcess(exitCode = 7, exitAfterMs = 60)
        val started = System.nanoTime()
        val result = RemoteCommand.run(handle, timeoutMs = 5_000) { ByteArrayInputStream(ByteArray(0)) }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        assertEquals(7, result.exitCode)
        assertTrue("应真的等到进程退出，实际等了 ${elapsedMs}ms", elapsedMs >= 50)
        assertFalse(handle.killed)
    }

    // ---------------------------------------------------------------------
    // 2. 用户那条报错的根因：waitFor 说退出了，其实没退
    // ---------------------------------------------------------------------

    @Test
    fun `waitFor claiming exit while the process is still alive never surfaces process hasn't exited`() {
        // 这就是用户反馈的那条路径：Dhizuku 的 waitFor 在 binder 已死时返回 true，
        // 旧代码紧接着 exitValue() → IllegalThreadStateException("process hasn't exited")。
        val handle = FakeRemoteProcess(
            exitCode = null,          // 永不退出
            waitForLies = true,       // 但 waitFor 一直说"已退出"
        )
        val error = runCatching {
            RemoteCommand.run(handle, timeoutMs = 300) { ByteArrayInputStream(ByteArray(0)) }
        }.exceptionOrNull()

        assertNotNull("必须抛超时异常，而不是静默返回", error)
        assertTrue("应抛 ShellException，实际 ${error!!::class.java.simpleName}", error is ShellException)
        val message = error.message.orEmpty()
        assertFalse(
            "绝不能把 process hasn't exited 原样抛给用户：$message",
            message.contains("hasn't exited"),
        )
        assertTrue("消息应说明是超时：$message", message.contains("超时"))
        assertTrue("超时后必须请求终止进程", handle.killed)
        assertEquals(
            "一旦判定超时并终止，就绝不能再取退出码（那正是原 bug 的来源）",
            0,
            handle.exitCodeCallsAfterKill,
        )
    }

    @Test
    fun `waitFor throwing process hasn't exited is treated as not yet exited`() {
        // 另一种同源路径：服务端不吞异常，让它经 binder 透传给客户端，
        // 于是 waitFor(...) 自己就抛 "process hasn't exited"。
        val handle = FakeRemoteProcess(
            exitCode = null,
            waitForThrowsNotExited = true,
        )
        val error = runCatching {
            RemoteCommand.run(handle, timeoutMs = 250) { ByteArrayInputStream(ByteArray(0)) }
        }.exceptionOrNull()

        assertTrue("应抛 ShellException，实际 ${error?.let { it::class.java.simpleName }}", error is ShellException)
        val message = error!!.message.orEmpty()
        assertFalse("不能原样透传 process hasn't exited：$message", message.contains("hasn't exited"))
        assertTrue("应报超时：$message", message.contains("超时"))
        assertTrue("超时后必须请求终止进程", handle.killed)
        assertEquals("终止之后绝不能再取退出码", 0, handle.exitCodeCallsAfterKill)
    }

    @Test
    fun `waitFor lying does not spin the CPU while burning the deadline`() {
        // Dhizuku 包装类在 remote 为 null 时 waitFor **立刻**返回 true。
        // 没有 sleep 的话这里就是一个跑满 deadline 的 100% CPU 忙等。
        val handle = FakeRemoteProcess(exitCode = null, waitForLies = true)
        val timeoutMs = 400L
        val started = System.nanoTime()
        runCatching { RemoteCommand.run(handle, timeoutMs = timeoutMs) { ByteArrayInputStream(ByteArray(0)) } }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        // 有 20ms 的退避间隔 → 400ms 内应该只问几十次，而不是几十万次。
        assertTrue(
            "等待期间不应忙等（问了 ${handle.claimCallCount} 次）",
            handle.claimCallCount < 200,
        )
        assertTrue("等待时长应接近 timeout（实际 ${elapsedMs}ms）", elapsedMs <= timeoutMs + 500)
    }

    // ---------------------------------------------------------------------
    // 3. 超时
    // ---------------------------------------------------------------------

    @Test
    fun `timeout destroys the process and never reads the exit code`() {
        val handle = FakeRemoteProcess(exitCode = null)
        val error = runCatching {
            RemoteCommand.run(handle, timeoutMs = 200) { ByteArrayInputStream(ByteArray(0)) }
        }.exceptionOrNull()

        assertTrue(error is ShellException)
        assertTrue("必须请求终止进程", handle.killed)
        assertEquals("终止之后绝不能再取退出码", 0, handle.exitCodeCallsAfterKill)
    }

    @Test
    fun `timeout message names the channel and the budget`() {
        val handle = FakeRemoteProcess(channel = "Shizuku", exitCode = null)
        val error = runCatching {
            RemoteCommand.run(handle, timeoutMs = 150) { ByteArrayInputStream(ByteArray(0)) }
        }.exceptionOrNull()
        val message = error!!.message.orEmpty()
        assertTrue("应包含通道名：$message", message.contains("Shizuku"))
        assertTrue("应包含超时预算：$message", message.contains("150"))
    }

    // ---------------------------------------------------------------------
    // 4. 读线程阻塞
    // ---------------------------------------------------------------------

    @Test
    fun `blocking reader thread does not prevent obtaining the exit code`() {
        // 旧代码是 reader.join(1_000) 之后才取退出码，于是"读流没结束"会直接
        // 演化成 exitValue() 的异常。现在退出码先拿到，读不完就关流。
        val handle = FakeRemoteProcess(exitCode = 0)
        val started = System.nanoTime()
        val result = RemoteCommand.run(handle, timeoutMs = 5_000) { BlockingInputStream() }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        assertEquals(0, result.exitCode)
        assertTrue(
            "读线程阻塞不该拖住调用（实际 ${elapsedMs}ms，drain 上限 1000ms）",
            elapsedMs < 3_000,
        )
    }

    @Test
    fun `reader that fails mid stream keeps the bytes read so far`() {
        val handle = FakeRemoteProcess(exitCode = 0)
        val result = RemoteCommand.run(handle, timeoutMs = 5_000) {
            FailingInputStream("partial".toByteArray())
        }
        assertEquals(0, result.exitCode)
        assertEquals("partial", result.stdout)
    }

    @Test
    fun `timeout closes the stream so a blocked reader can finish`() {
        // 超时后必须关流，否则阻塞在 read() 里的线程会永久泄漏。
        val handle = FakeRemoteProcess(exitCode = null)
        val stream = BlockingInputStream()
        val closed = AtomicBoolean(false)
        val wrapper = object : InputStream() {
            override fun read(): Int = stream.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = stream.read(b, off, len)
            override fun close() {
                closed.set(true)
                stream.close()
            }
        }
        runCatching { RemoteCommand.run(handle, timeoutMs = 200) { wrapper } }
        Thread.sleep(100)
        assertTrue("超时后必须关闭输出流", closed.get())
    }

    // ---------------------------------------------------------------------
    // 5. 通道消失（binder 已死）
    // ---------------------------------------------------------------------

    /**
     * 0.1.66：取消探针的返回值必须是「**已取消**」，不是「仍活跃」。
     *
     * 旧 `activeCheck()` 返回 `job?.isActive != false`（活跃=true），而
     * `RemoteExit.awaitExit` 把 `cancelled() == true` 当成「调用方已取消」：
     * 于是每次 Shizuku / Root 命令刚 `newProcess` 就被杀掉。Android/data 读不了、
     * /storage/emulated 的读请求被取消后 loading 卡死，都是这一处反向布尔导致。
     */
    @Test
    fun `cancellation probe reports cancelled only for an inactive job`() {
        val active = kotlinx.coroutines.Job()
        val probe = cancelledProbeOf(active)
        assertFalse("活跃 job 不能被当成已取消", probe())
        active.cancel()
        assertTrue("取消后的 job 必须报告已取消", probe())
        assertFalse("job 为空时保守认为未取消", cancelledProbeOf(null)())
    }

    @Test
    fun `an active caller's command is not killed before it exits`() {
        val job = kotlinx.coroutines.Job()
        val handle = FakeRemoteProcess(channel = "Shizuku", exitCode = 0)
        val result = RemoteCommand.run(
            handle,
            timeoutMs = 1_000,
            cancelled = cancelledProbeOf(job),
        ) { ByteArrayInputStream(ByteArray(0)) }
        assertEquals(0, result.exitCode)
        assertFalse("活跃调用方的进程不能在启动后立刻被杀", handle.killed)
    }

    @Test
    fun `remote death becomes a channel error instead of a raw state exception`() {
        val handle = FakeRemoteProcess(exitCode = 0, remoteDies = true)
        val error = runCatching {
            RemoteCommand.run(handle, timeoutMs = 1_000) { ByteArrayInputStream(ByteArray(0)) }
        }.exceptionOrNull()

        assertTrue("应抛 ShellException，实际 ${error?.let { it::class.java.simpleName }}", error is ShellException)
        assertTrue(
            "消息应带上通道名：${error!!.message}",
            error.message.orEmpty().contains("Dhizuku"),
        )
    }

    @Test
    fun `open stream failure is reported as a channel error`() {
        val handle = FakeRemoteProcess(exitCode = 0)
        val error = runCatching {
            RemoteCommand.run(handle, timeoutMs = 1_000) { throw IllegalStateException("remote process has died") }
        }.exceptionOrNull()
        assertTrue(error is ShellException)
    }
}
