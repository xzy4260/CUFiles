package com.cufiles.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest

/**
 * **FTP 读文件内容的真实往返测试**（0.1.24 t12）。
 *
 * ## 它回答的三个问题（每个都对应一条用户要求）
 *
 * | # | 问题 | 用例 |
 * |---|---|---|
 * | ① | 读出来的字节**与服务器上的完全一致**吗 | `content matches the server byte for byte` |
 * | ② | `stat()` 报的 size **等于**实读字节数吗 | `declared size equals the bytes actually read` |
 * | ③ | `close()` 之后**下一次操作还能用**吗（`completePendingCommand` 的验收） | `the next operation after a read still works` |
 *
 * ## ③ 为什么是本文件最重要的一条
 *
 * FTP 的 `retrieveFileStream` 会在数据连接结束后留一条 `226` 在控制连接上。
 * **不 `completePendingCommand()` 的后果**（用户原话）：
 * > 「**否则第一个文件能读、下一次操作卡住**」
 *
 * 而它的表现极其隐蔽：
 * - 数据本身**完全正确**（所以①②会绿）；
 * - 下一次 `list` 会解析出一条名字叫 `226 Transfer complete` 的**假条目**，或直接卡住。
 *
 * **⇒ 所以必须"读完 → 再列一次目录"才算验完。** 只测①②是不够的。
 *
 * ## 怎么跑
 *
 * 默认跳过（CI 里没有那台服务器，也不该依赖外网）：
 *
 * ```bash
 * python3 /tmp/mini_ftp.py --port 2161 --pasv-port 2162 --root /tmp/t12root &
 * CUFILES_FTP_LIVE=127.0.0.1:2161 ./tools/gradle-lock.sh --clean-test \
 *     :app:testDebugUnitTest --tests '*FtpReadStreamTest' --rerun-tasks
 * ```
 *
 * ## ⚠️ 它连的是**本机自建**服务器，不是第三方产品
 *
 * 所以文档里给它单列一档（`本轮本机自建服务器通过`），**不写成"真实服务器通过"**。
 * 未覆盖：编码、PASV 地址回填、超长文件名、几万项目录、FTPS 的数据通道保护。
 */
class FtpReadStreamTest {

    private var host: String = ""
    private var port: Int = 0

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        val raw = System.getenv("CUFILES_FTP_LIVE")?.trim().orEmpty()
        assumeTrue(
            "未设置 CUFILES_FTP_LIVE（默认跳过本机 FTP 往返测试；见类注释里的命令行）",
            raw.isNotBlank(),
        )
        val parts = raw.split(":")
        host = parts[0]
        port = parts.getOrNull(1)?.toIntOrNull() ?: 21
    }

    @After
    fun tearDown() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
    }

    private fun config(id: String = "live-read"): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.FTP, id = id).copy(
            host = host,
            port = port,
            user = "tester",
            common = RemoteConfig.draft(RemoteProtocol.FTP, id = id).common.copy(
                name = "本机自建 FTP（读）",
                startDir = "/",
            ),
            spec = ProtocolSpec.Ftp(
                encryption = FtpEncryption.NONE,
                passive = true,
                listing = FtpListingStrategy.LIST_ONLY,
            ),
            credentialRef = null,
        )

    private fun readAll(stream: java.io.InputStream): ByteArray = stream.use { it.readBytes() }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // ════════════════════════════════════════════════════════════════
    //  ① 内容逐字节一致
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `content matches the server byte for byte`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue("前置：建连", client.connect().isSuccess)

            // 服务器上 `/visible.txt` 由测试夹具写入，内容是 `HELLO-REMOTE-FILE\nline2\nline3\n`
            val expected = "HELLO-REMOTE-FILE\nline2\nline3\n".toByteArray()
            val stream = client.openRead("/visible.txt").getOrThrow()
            assertTrue("返回的应当是 RemoteReadStream（带 size 与幂等 close）", stream is RemoteReadStream)
            val actual = readAll(stream)

            assertEquals("长度必须一致", expected.size, actual.size)
            assertEquals(
                "内容必须逐字节一致（SHA-256 相同）",
                sha256(expected),
                sha256(actual),
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun `a file in a subdirectory reads correctly too`() = runBlocking {
        // 进子目录之后读 —— 验路径拼接没有在某一跳被改坏。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val actual = readAll(client.openRead("/subdir/inner.txt").getOrThrow())
            assertEquals("inner-content-abc\n", String(actual, Charsets.UTF_8))
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ② stat 的 size == 实读字节数
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `declared size equals the bytes actually read`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val statSize = client.stat("/visible.txt").getOrThrow().size
            assertTrue("前置：stat 必须给出正长度（got $statSize）", statSize > 0)

            val stream = client.openRead("/visible.txt").getOrThrow() as RemoteReadStream
            assertEquals("流上带的大小必须与 stat 一致", statSize, stream.size)
            readAll(stream)

            assertEquals("实读字节数必须等于声明值", statSize, stream.bytesRead)
            assertTrue(
                "长度核对必须通过（少读/多读都要在这里红）：${stream.lengthMismatchReason()}",
                stream.lengthMatches(),
            )
            assertNull("一致时不该有原因", stream.lengthMismatchReason())
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ close 之后下一次操作还能用（completePendingCommand 的验收）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `the next operation after a read still works`() = runBlocking {
        // ⚠️ **这是本文件最重要的一条。**
        // 漏 `completePendingCommand()` 时，这条会红在"列目录卡住"或
        // "列表里多出一条 226 Transfer complete"。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)

            // 读一次
            readAll(client.openRead("/visible.txt").getOrThrow())

            // 立刻列目录 —— 若 226 没被收掉，这里会读到那条应答
            val entries = client.list("/").getOrThrow()
            val names = entries.map { it.name }
            assertTrue("读完之后列目录必须成功：$names", names.contains("visible.txt"))
            assertFalse_(
                "**绝不能**出现名字像服务器应答的假条目：$names",
                names.any { it.contains("226") || it.contains("Transfer complete", ignoreCase = true) },
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun `two consecutive reads both work`() = runBlocking {
        // 第一次读的收尾如果没做，第二次读会拿错数据 / 卡住。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val first = String(readAll(client.openRead("/visible.txt").getOrThrow()), Charsets.UTF_8)
            val second = String(readAll(client.openRead("/subdir/inner.txt").getOrThrow()), Charsets.UTF_8)
            assertEquals("HELLO-REMOTE-FILE\nline2\nline3\n", first)
            assertEquals("inner-content-abc\n", second)
        } finally {
            client.close()
        }
    }

    @Test
    fun `closing a read stream twice does not break the connection`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val stream = client.openRead("/visible.txt").getOrThrow()
            readAll(stream)
            stream.close()
            stream.close()   // 幂等：第二次不能抛、也不能再发一次收尾
            stream.close()

            // 连接仍然可用
            assertTrue("读完并重复 close 之后，连接必须仍可用", client.list("/").isSuccess)
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  失败路径：不存在 / 是目录 —— 必须分类清楚，不能返回空流
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `reading a missing file fails with a reason instead of an empty stream`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val result = client.openRead("/no-such-file.bin")
            assertTrue("不存在必须失败：$result", result.isFailure)
            assertNull("**绝不许**给一个空流（那会被当成空文件）", result.getOrNull())
            val message = (result.exceptionOrNull() as? RemoteError)?.userMessage ?: ""
            assertTrue("原因要能看懂：$message", message.isNotBlank())
        } finally {
            client.close()
        }
    }

    @Test
    fun `reading a directory fails instead of returning its listing as content`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val result = client.openRead("/subdir")
            assertTrue("读目录必须失败：$result", result.isFailure)
            assertNull("不许把目录当作文件读", result.getOrNull())
        } finally {
            client.close()
        }
    }

    /** `assertFalse` 的别名（避免与本文件其它断言风格不一致时的误读）。 */
    private fun assertFalse_(message: String, condition: Boolean) {
        assertTrue(message, !condition)
    }
}
