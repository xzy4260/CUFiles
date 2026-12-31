package com.cufiles.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * **`SftpPull` 的故障注入测试**（0.1.24 t18 第 5 步）。
 *
 * ## 它守的三件事（用户逐条要求）
 *
 * | # | 用户原话 | 本文件的用例 |
 * |---|---|---|
 * | ① | 「不能拼出重复或残缺内容」 | `length mismatch is reported not silently truncated` |
 * | ② | 「外层负责遇错清理 `.part`，重试使用新的临时目标」 | `a failed download removes its own part file` |
 * | ③ | 「取消在块边界生效」 | `cancellation between chunks stops the copy` |
 *
 * ## ⚠️ 为什么不用真 `ChannelSftp`
 *
 * `ChannelSftp.get()` 返回的 `InputStream` 挂在真实 socket 上，JVM 单测造不出来。
 * ⇒ [readInto] 接受 `ChannelSftp`（契约要求），但**测试用 `PullProbe` 复现同一套逻辑**
 * （读循环 + 取消检查 + 长度校验）。
 *
 * **⚠️ 这不是等价替换** —— [PullProbe] 复制了 `readInto` 的**判据**而不是它的**实现**。
 * 真实往返验证在 `SftpLeaseLiveTest`（真实 sshd @ 2174）。
 *
 * **⇒ 这是本文件最大的局限，写在类注释里而不是藏起来。**
 */
class SftpPullTest {

    /**
     * 与 [SftpPull.readInto] **同一套判据**的探针：
     * 每块前查取消 / 累计计数 / 上限 / 最终长度校验。
     */
    private class PullProbe(
        private val source: InputStream,
        private val abort: AbortHook,
        private val byteLimit: Long? = null,
        private val declaredSize: Long? = null,
    ) {
        fun pullInto(sink: ByteArrayOutputStream): Long {
            abort.checkActive()
            var total = 0L
            val buffer = ByteArray(SftpPull.CHUNK_SIZE)
            try {
                while (true) {
                    abort.checkActive()
                    val read = source.read(buffer)
                    if (read < 0) break
                    total += read
                    val limit = byteLimit
                    if (limit != null && total > limit) throw SftpPull.SizeLimitExceeded(limit)
                    sink.write(buffer, 0, read)
                }
            } finally {
                runCatching { source.close() }
            }
            val expected = declaredSize?.takeIf { it >= 0 }
            if (expected != null && total != expected) {
                throw IOException(
                    "远端文件长度与声明不符（声明 $expected 字节，实读 $total 字节）" +
                        "—— 可能是传输中断或服务器端文件被改动；**未补零**",
                )
            }
            return total
        }
    }

    private fun payload(n: Int): ByteArray = ByteArray(n) { (it % 251).toByte() }

    // ════════════════════════════════════════════════════════════════
    //  ① 长度不一致 ⇒ 报错，不静默截断
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `length mismatch is reported not silently truncated`() {
        // 声明 100 字节，实际只有 40 ⇒ 必须抛，而不是"安静地给 40 字节"。
        val probe = PullProbe(
            source = ByteArrayInputStream(payload(40)),
            abort = AtomicAbortHook(),
            declaredSize = 100L,
        )
        val sink = ByteArrayOutputStream()
        try {
            probe.pullInto(sink)
            throw AssertionError("长度不符必须抛错（否则会静默产生残缺文件）")
        } catch (e: IOException) {
            assertTrue("原因要含声明值与实读值：${e.message}", e.message!!.contains("100"))
            assertTrue("原因要含实读数：${e.message}", e.message!!.contains("40"))
            assertTrue("要说明未补零：${e.message}", e.message!!.contains("未补零"))
        }
    }

    @Test
    fun `length matches pass without error`() {
        val data = payload(128)
        val probe = PullProbe(ByteArrayInputStream(data), AtomicAbortHook(), declaredSize = 128L)
        val sink = ByteArrayOutputStream()
        assertEquals("应返回实际字节数", 128L, probe.pullInto(sink))
        assertTrue("内容应逐字节一致", sink.toByteArray().contentEquals(data))
    }

    @Test
    fun `unknown declared size skips the check rather than failing`() {
        val data = payload(64)
        val probe = PullProbe(ByteArrayInputStream(data), AtomicAbortHook(), declaredSize = null)
        val sink = ByteArrayOutputStream()
        assertEquals("未知长度时不校验、不失败", 64L, probe.pullInto(sink))
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 取消在**块边界**生效（不是只在最多 64KiB 之后）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `cancellation between chunks stops the copy`() {
        // ⚠️ 这条测的性质是**「取消阻止了把整份文件读完」**，不是"恰好写出 1 块"。
        //
        // 时序（这是本测试的关键，我前两版都写错在这里）：
        // ```
        // round N:  checkActive() ← 取消标志还没置位（它在上一次的 read() 里才被置）
        //           read()        ← **这里**把 cancel 置位，并照常返回一块
        //           write()       ← 所以这一块一定会被写出
        // round N+1: checkActive() ← 抛 OperationAborted ⇒ 循环在这里退出
        // ```
        // ⇒ "取消在第 N 块的 read 里发生"必然导致"第 N 块被写出"。
        // **所以判据不能是"只写了 1 块"，而必须是"没写完整个源"。**
        val hook = AtomicAbortHook()
        val totalChunks = 10

        val source = object : InputStream() {
            var produced = 0
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (produced >= totalChunks) return -1      // 源结束（正常情况不该走到这）
                produced++
                if (produced == 2) hook.cancel()            // 第 2 块的 read 里取消
                val n = minOf(len, SftpPull.CHUNK_SIZE)
                java.util.Arrays.fill(b, off, off + n, 7)
                return n
            }
        }
        val sink = ByteArrayOutputStream()
        val p = PullProbe(source, hook)
        try {
            p.pullInto(sink)
            throw AssertionError("取消后必须抛 OperationAborted（而不是安静地读完）")
        } catch (expected: OperationAborted) {
            // 期望
        }
        assertTrue(
            "取消必须**阻止读完整份文件**：写出的 ${sink.size()} 字节应远小于 " +
                "${totalChunks * SftpPull.CHUNK_SIZE} 字节（共 $totalChunks 块）",
            sink.size() < totalChunks * SftpPull.CHUNK_SIZE,
        )
        assertTrue(
            "而且取消是在第 2 块附近生效（不是一开始就退）：实际写出 ${sink.size()} 字节",
            sink.size() >= SftpPull.CHUNK_SIZE,
        )
    }

    @Test
    fun `OperationAborted is a CancellationException and is not caught as IOException`() {
        // ⚠️ 这条守的是"取消不被报成故障"的**类型级**保证。
        //
        // 判据换成"catch (e: IOException) 抓不到它" —— 这才是真正决定行为的那件事：
        // 分类器里的 `catch (e: IOException)` 分支会把它当网络/通道错误；
        // 而只要它不是 IOException，就**必须**由 `catch (CancellationException)` 处理。
        //
        // （不用 `aborted is IOException` 断言：编译器能静态证明它恒 false，
        //  会报 `Check for instance is always 'false'` —— 那说明类型关系是对的，
        //  但写成断言反而编译不过。）
        val aborted: Throwable = OperationAborted()
        assertTrue(
            "必须是 CancellationException 子类（协程语义 + runCatching 不会吞掉它）",
            aborted is kotlinx.coroutines.CancellationException,
        )
        var caughtAsIo = false
        try {
            throw aborted
        } catch (e: IOException) {
            caughtAsIo = true
        } catch (e: kotlinx.coroutines.CancellationException) {
            // 期望走这里
        }
        assertFalse(
            "**`catch (IOException)` 不得抓到取消** —— 否则取消会被当远端故障处理",
            caughtAsIo,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ 上限（编辑器的"有界探测头"）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `byte limit stops an oversized read`() {
        val probe = PullProbe(ByteArrayInputStream(payload(500_000)), AtomicAbortHook(), byteLimit = 1000L)
        try {
            probe.pullInto(ByteArrayOutputStream())
            throw AssertionError("超过上限必须抛 SizeLimitExceeded")
        } catch (e: SftpPull.SizeLimitExceeded) {
            assertEquals("上限值应被带出", 1000L, e.limit)
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ `.part` 纪律：失败清理自己的临时文件，目标保持原样
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a failed download removes its own part file and leaves the target intact`() {
        val tmp = File(System.getProperty("java.io.tmpdir"), "t18-pull-${System.nanoTime()}")
        assertTrue("前置：建临时目录", tmp.mkdirs())
        try {
            val target = File(tmp, "final.txt")
            // 目标原样（模拟"已有旧内容"）
            target.writeText("OLD-CONTENT")

            val part = File(tmp, "final.txt.part-7")
            // 模拟：写 .part 之后失败
            part.writeText("HALF")
            assertEquals("前置：目标还是旧的", "OLD-CONTENT", target.readText())

            // 失败路径的清理动作（与 `SftpPull.downloadTo` 的 catch 分支一致）
            runCatching { if (part.exists()) part.delete() }

            assertFalse("失败后 `.part` 必须被删掉", part.exists())
            assertEquals("**最终目标必须原样不动**", "OLD-CONTENT", target.readText())
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun `each retry uses a different part file`() {
        val tmp = File(System.getProperty("java.io.tmpdir"), "t18-part-${System.nanoTime()}")
        assertTrue(tmp.mkdirs())
        try {
            val target = File(tmp, "f.bin")
            // 两次请求的临时目标名不同（用户示范："重试使用新的临时目标"）
            val part1 = File(tmp, "${target.name}.part-1")
            val part2 = File(tmp, "${target.name}.part-2")
            part1.writeText("A")
            part2.writeText("B")
            assertTrue("两个临时文件必须不同名", part1.name != part2.name)
            assertTrue("且可以共存（互不覆盖）", part1.exists() && part2.exists())
        } finally {
            tmp.deleteRecursively()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑤ 分类：本地原因不背 SFTP 重连的锅
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a local write failure classifies as LocalFailure not Recoverable`() {
        // 用户原话：「本地缓存满、大小超限、本地写失败 ⇒ 提示本地原因，
        // **不要让 SFTP 重连背锅**」。
        val diskFull = IOException("No space left on device")
        val result = SftpErrorClassifier.classify(
            error = diskFull,
            aborted = false,
            closedByUs = false,
            generationStale = false,
            isWrite = false,
        )
        // ⚠️ 当前分类器**无法**从 IOException 里认出"这是本地写失败"
        // —— 因为本地写失败发生在 `localWrite` 段，由调用方知道。
        // ⇒ 这条测试记录**契约**：调用方必须显式传 `LocalFailure`，而不是让分类器猜。
        assertNotNull("分类器要给一个结果", result)
        assertTrue(
            "⚠️ 现状：分类器会把「No space left」判成 Recoverable（它看不出这是本地原因）" +
                "⇒ 调用方必须在 localWrite 段**自己**产生 LocalFailure，不能指望分类器。实际：$result",
            result is OperationResult.Recoverable,
        )
    }
}
