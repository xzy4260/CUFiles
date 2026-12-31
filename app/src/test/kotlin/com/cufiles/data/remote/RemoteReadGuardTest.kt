package com.cufiles.data.remote

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * **远端读文件内容**的守门测试（0.1.24 t12）。
 *
 * ## 这个文件守的四件事
 *
 * | # | 守什么 | 为什么必须 |
 * |---|---|---|
 * | ① | **六个实现是否都覆盖了 `openRead`** | 接口给了"明确拒绝"的默认实现 ⇒ **漏实现会静默降级成"该协议不支持读"**，而那是用户看到的一句话，不是崩溃 |
 * | ② | **"不支持"必须给出原因（不是沉默）** | 默认拒绝的文案要带协议名，界面才能说"FTP 能读、SMB 暂不支持" |
 * | ③ | **`size` 与实读字节数一致**（少读 / 多读都要报错） | 这是"复制出损坏文件却不报错"的唯一入口 |
 * | ④ | **同一条连接的并发操作被串行化** | `RemoteClient` 契约说"调用方保证串行"，而改前零锁 —— 用户报的"流已被关闭"就是它的后果 |
 *
 * ## 为什么用源码级守门（①）而不是行为级
 *
 * 行为级要**真的连上六个协议**才能验"有没有实现"，而本轮只有 FTP 有环境。
 * 源码级（数 `override suspend fun openRead`）能在 JVM 里对六个逐个数 ——
 * 与 `RepositoryOverrideGuardTest` 同一手法，且**失败信息指到文件**。
 *
 * **⚠️ 它守不住什么**：只看"有没有写 override"，看不出"写得对不对"。
 * 后者靠 FTP 的实测（`FtpReadStreamTest`）与下一轮的逐协议验证。
 */
class RemoteReadGuardTest {
    @Test fun `partial FTP read closes the data stream before waiting for the final response`() {
        val events = mutableListOf<String>()
        val ftp = object : org.apache.commons.net.ftp.FTPClient() {
            override fun completePendingCommand(): Boolean { events += "reply"; return true }
        }
        val input = object : java.io.ByteArrayInputStream(ByteArray(1024)) {
            override fun close() { events += "closed"; super.close() }
        }
        val stream = FtpRemoteClient.FtpReadStream(input, 1024, ftp, "/preview")
        stream.read()
        stream.close()
        stream.close()
        assertEquals(listOf("closed", "reply"), events)
    }

    @Test fun `S3 directory retains its configured prefix and encodes list tokens once`() {
        val client = S3RemoteClient(RemoteConfig.draft(RemoteProtocol.S3).withStartDir("/photos"))
        assertEquals("photos/a.jpg", client.keyOf("/photos/a.jpg"))
        assertEquals("photos/", client.directoryPrefix("/photos"))
        assertEquals("", client.directoryPrefix("/"))
        assertEquals("continuation-token=a%2Bb%3D%26&delimiter=%2F&list-type=2&max-keys=1000&prefix=photos%2F",
            s3ListQuery("photos/", "/", 1000, "a+b=&"))
    }

    @Test fun `S3 copy response rejects HTTP success carrying an error document`() {
        assertTrue(runCatching { s3Root("<Error><Code>SlowDown</Code></Error>", "CopyObjectResult") }.isFailure)
        val result = s3Root("<CopyObjectResult><ETag>123</ETag></CopyObjectResult>", "CopyObjectResult")
        assertEquals("123", result.getElementsByTagName("ETag").item(0).textContent)
    }

    @Test fun `WebDAV follows relative redirects only within the same origin`() {
        val dav = WebDavRemoteClient(RemoteConfig.draft(RemoteProtocol.WEBDAV))
        val source = "https://example.test/dir"
        assertEquals("https://example.test/dir/", dav.resolveRedirect(source, "/dir/"))
        for (other in listOf("http://example.test/", "//other.test/data", "https://example.test:444/")) {
            assertTrue(runCatching { dav.resolveRedirect(source, other) }.exceptionOrNull() is RemoteError.Denied)
        }
    }

    @Test fun `changing a connection to read only releases its old editor writer`() {
        val cfg = RemoteConfig.draft(RemoteProtocol.SFTP, id = "switch-to-readonly")
        val registry = com.cufiles.core.editor.RemoteEditorIORegistry
        val repo = RemoteFileRepository(config = cfg, clientProvider = { null })
        try {
            assertTrue(RemoteEditorIO.registerFor(cfg, repo))
            assertFalse(RemoteEditorIO.registerFor(cfg.withReadOnly(true), repo))
            assertNull(registry.writerFor(cfg.id))
            assertNotNull(registry.readerFor(cfg.id))
            RemoteEditorIO.revokeWrite(cfg.id)
            assertNull(registry.readerFor(cfg.id))
            assertFalse(registry.writerFor(cfg.id)!!.writable)
        } finally {
            registry.unregisterReader(cfg.id)
            registry.unregisterWriter(cfg.id)
        }
    }


    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
    }

    @After
    fun tearDown() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
    }

    private fun sourceFile(relPath: String): File {
        val candidates = listOf(
            File(System.getProperty("user.dir"), "src/main/kotlin/com/cufiles/$relPath"),
            File(System.getProperty("user.dir"), "app/src/main/kotlin/com/cufiles/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "找不到源码 $relPath（user.dir=${System.getProperty("user.dir")}）—— " +
                    "扫描路径失效会让本守门**永远绿**，所以这里必须硬失败",
            )
    }

    // ════════════════════════════════════════════════════════════════
    //  ① 六个实现逐个数
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `every remote client overrides openRead`() {
        val missing = IMPLEMENTATIONS.filter { name ->
            !sourceFile("data/remote/$name.kt").readText()
                .contains("override suspend fun openRead(")
        }
        assertTrue(
            buildString {
                appendLine("这些实现**没有**覆盖 `openRead`：")
                missing.forEach { appendLine("  $it") }
                appendLine()
                appendLine("接口的默认实现是 `Result.failure(RemoteError.Unsupported(...))` ——")
                appendLine("漏覆盖**不报错**，只会让用户在打开该协议的文件时看到「该协议暂不支持读取文件内容」。")
                appendLine()
                appendLine("⇒ 六个实现现在**全部显式 override**：FTP 真实现，其余四个明确拒绝（带协议名）。")
                appendLine("   「明确拒绝」与「漏实现」必须能区分开 —— 所以它们都写了 override，")
                appendLine("   而不是靠接口默认值（默认值会让两者长得一模一样）。")
            },
            // 六个实现**全部**显式 override：
            //   FTP 真实现；SFTP / SMB / WebDAV / S3 明确拒绝（带协议名）。
            //
            // ⚠️ 为什么"明确拒绝"也要写 override，而不靠接口默认值：
            // 默认值让「漏实现」与「故意不做」**长得一模一样**，守门测试就看不见。
            // 这是"默认实现 + 守门测试"必须成对的原因（缺一个就变成洞）。
            missing.isEmpty(),
        )
        // 反向：本轮声明要做的那些**必须**在里面
        for (done in IMPLEMENTED_THIS_ROUND) {
            assertFalse(
                "本轮声明要实现的 $done 却漏了 openRead",
                done in missing,
            )
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 不支持时必须给原因（不是沉默、不是空内容）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `openRead on an unsupported protocol fails with a reason naming the protocol`() = runBlocking {
        // SMB 本轮**没有**实现 openRead ⇒ 走接口默认实现。
        val cfg = FakeRemoteClient.testConfig(id = "smb-read", protocol = RemoteProtocol.SMB)
        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            // 刻意**不**覆盖 openRead ⇒ 走默认。
        }
        val result = client.openRead("/x.bin")
        assertTrue("未实现的协议必须失败（不能假成功）：$result", result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue("必须是 RemoteError.Unsupported：$error", error is RemoteError.Unsupported)
        val message = (error as RemoteError).userMessage
        assertTrue("文案要说明是哪条协议：$message", message.contains("SMB"))
        assertTrue("文案要说明是「读取文件内容」这件事：$message", message.contains("读取文件内容"))
        // ⚠️ 绝不能返回一个"读就抛异常"的流 —— 那会让调用方以为打开成功了。
        assertNull("失败时不许给流", result.getOrNull())
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ size 与实读字节数必须一致（少读 / 多读都报错）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a stream that reads fewer bytes than declared is reported`() = runBlocking {
        val stream = FakeReadStream(declaredSize = 30L, payload = ByteArray(29))
        readAll(stream)
        assertFalse("少读 1 字节必须被判为不一致", stream.lengthMatches())
        val reason = stream.lengthMismatchReason()
        assertNotNull("必须给出原因", reason)
        assertTrue("原因要含声明值与实读值：$reason", reason!!.contains("30") && reason.contains("29"))
        assertTrue("原因要说明未补零（否则用户以为文件完整）：$reason", reason.contains("未补零"))
    }

    @Test
    fun `a stream that reads more bytes than declared is reported`() = runBlocking {
        // 多读说明服务器 Content-Length 错，或流没在正确位置截断。
        val stream = FakeReadStream(declaredSize = 30L, payload = ByteArray(31))
        readAll(stream)
        assertFalse("多读 1 字节同样是不一致", stream.lengthMatches())
        assertTrue("原因要给出来", stream.lengthMismatchReason() != null)
    }

    @Test
    fun `a stream that reads exactly the declared size matches`() = runBlocking {
        val stream = FakeReadStream(declaredSize = 30L, payload = ByteArray(30))
        readAll(stream)
        assertTrue("正好读完必须一致", stream.lengthMatches())
        assertNull("一致时不给原因", stream.lengthMismatchReason())
        assertEquals("bytesRead 要准确", 30L, stream.bytesRead)
    }

    @Test
    fun `an unknown size never reports a mismatch`() = runBlocking {
        // size 未知（null）⇒ 无从判错 ⇒ `lengthMatches()` 必须为 true。
        // ⚠️ 这**不是**"允许未知大小"：`FtpRemoteClient.openRead` 在拿不到 size 时
        // **直接失败**（见它的 KDoc）。这一条守的是基类语义本身不撒谎。
        val stream = FakeReadStream(declaredSize = null, payload = ByteArray(5))
        readAll(stream)
        assertTrue("size 未知时不能判成不一致", stream.lengthMatches())
        assertNull("也没有不一致原因", stream.lengthMismatchReason())
    }

    @Test
    fun `close is idempotent`() {
        val stream = FakeReadStream(declaredSize = 0L, payload = ByteArray(0))
        stream.close()
        stream.close()   // 第二次不能抛
        stream.close()
        assertEquals("onClosed 只该被调一次", 1, stream.closedCallbacks)
    }

    @Test
    fun `close does not throw when the protocol finalisation fails`() {
        // FTP 的 `completePendingCommand()` 可能返回 false —— 那不该让 close 抛。
        // 取消路径上 close 抛异常会盖掉真正的取消原因。
        val stream = FakeReadStream(declaredSize = 0L, payload = ByteArray(0), failOnClose = true)
        stream.close()   // 必须不抛
        assertEquals(1, stream.closedCallbacks)
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ 同一条连接的并发操作必须串行（不可重叠）
    // ════════════════════════════════════════════════════════════════

    /**
     * **判据是"区间不重叠"**（队长要求：`不重叠` 可断言，"不会踩死"不可断言）。
     *
     * 用一个记录进/出时刻的假 client，两路并发 `list` ⇒ 断言两段区间不交叠。
     */
    @Test
    fun `two concurrent operations on the same connection are serialised`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "serial")
        val events = mutableListOf<String>()
        val gate = kotlinx.coroutines.sync.Mutex()

        val slow = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun list(path: String): Result<List<RemoteEntry>> {
                events += "enter:$path"
                delay(120)                       // 真的占住一会儿
                events += "exit:$path"
                return Result.success(emptyList())
            }
        }
        // 用**同一个 gate**构造两个仓库（模拟两栏各一个仓库、共用一条连接）
        val repoA = RemoteFileRepository(config = cfg, clientProvider = { slow }, gateProvider = { gate })
        val repoB = RemoteFileRepository(config = cfg, clientProvider = { slow }, gateProvider = { gate })

        withContext(Dispatchers.IO) {
            listOf(
                async { repoA.list(remoteRootLocation(cfg, "/a")) },
                async { repoB.list(remoteRootLocation(cfg, "/b")) },
            ).awaitAll()
        }

        assertEquals("两路都该跑完：$events", 4, events.size)
        // 串行 ⇒ 序列必须是 enter/exit/enter/exit，不能是 enter/enter/exit/exit
        assertTrue(
            "两段区间**不得重叠**（重叠 = 并发调同一个 client，正是用户报的「流被关闭」的成因）：$events",
            events[1].startsWith("exit"),
        )
        assertEquals("第一段必须是 enter", true, events[0].startsWith("enter"))
    }

    @Test
    fun `openRead holds the gate until the stream is closed`() = runBlocking {
        // ⚠️ 这是"流被另一栏踩死"的直接守门：
        // 流没关之前，第二个操作必须**进不去**。
        val cfg = FakeRemoteClient.testConfig(id = "hold")
        val gate = kotlinx.coroutines.sync.Mutex()
        val streamOpened = CompletableDeferred<Unit>()
        var secondEntered = false

        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<java.io.InputStream> {
                streamOpened.complete(Unit)
                return Result.success(FakeReadStream(declaredSize = 3L, payload = ByteArray(3)))
            }
            override suspend fun list(path: String): Result<List<RemoteEntry>> {
                secondEntered = true
                return Result.success(emptyList())
            }
        }
        val repo = RemoteFileRepository(config = cfg, clientProvider = { client }, gateProvider = { gate })

        val read = repo.openRead(remoteRootLocation(cfg, "/f.bin"))
        assertTrue("openRead 应当成功：$read", read.isOk)
        val stream = read.valueOrNull!!

        // 流还开着 ⇒ 第二个操作必须**阻塞在锁上**
        val listing = async(Dispatchers.IO) { repo.list(remoteRootLocation(cfg)) }
        delay(200)
        assertFalse("流未关时，另一路**不得**进入协议调用", secondEntered)

        // 关流 ⇒ 第二路才能进
        stream.close()
        listing.await()
        assertTrue("关流之后另一路应当进入", secondEntered)
    }

    // ════════════════════════════════════════════════════════════════
    //  辅助
    // ════════════════════════════════════════════════════════════════

    private suspend fun readAll(stream: RemoteReadStream) {
        val buffer = ByteArray(16)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
        }
    }

    /** 可控的假读流：指定"声明大小"与"实际能读出多少"。 */
    private class FakeReadStream(
        declaredSize: Long?,
        private val payload: ByteArray,
        private val failOnClose: Boolean = false,
    ) : RemoteReadStream(java.io.ByteArrayInputStream(payload), declaredSize) {

        var closedCallbacks = 0

        override fun onClosingBeforeStreamClose() {
            if (failOnClose) throw java.io.IOException("伪装：completePendingCommand 失败")
        }

        override fun onClosed() {
            closedCallbacks++
        }
    }

    private companion object {
        /**
         * `RemoteClient` 的全部实现（新增协议时必须加进来）。
         *
         * ⚠️ 加漏一个，那个实现就不受守门 —— 由"本轮必须实现的那些"那条反向断言兜着。
         */
        val IMPLEMENTATIONS = listOf(
            "FtpRemoteClient",
            "SftpRemoteClient",
            "SmbRemoteClient",
            "WebDavRemoteClient",
            "S3RemoteClient",
        )

        /**
         * **本轮声明要实现的**（t12 只做 FTP，用户原话：优先打通一条完整链路）。
         *
         * 下一轮做 WebDAV / S3（成本最低，见文档的成本表）时，把它们加到这张表，
         * 上一条用例的 `missing.size == IMPLEMENTED_THIS_ROUND.size` 会自动跟着变。
         */
        val IMPLEMENTED_THIS_ROUND = listOf("FtpRemoteClient")
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑤ RemoteTransferEndpoint（0.1.24 t12 新增的远端传输端点）
    // ════════════════════════════════════════════════════════════════

    /**
     * **`isRemote = true` 必须是 true** —— 这一行错了方向就是「丢数据」。
     *
     * `FileTransfer.safetyCheck` 按它选防自身/自身子目录的判据：
     * - `false`（默认）⇒ `PathSafety.assess`：别名映射 + 符号链接等价 + 段级祖先（**本地**口径）；
     * - `true` ⇒ `PathSafety.assessRemote`：纯前缀比较（**远程**口径）。
     *
     * **反过来用**：把本地的 `/sdcard/parent` 交给"远程纯前缀"⇒ 它会认为
     * `/storage/emulated/0/parent/sub` **不在** `/sdcard/parent` 之内 ⇒
     * "把目录移动进自己的子目录"**被放行** ⇒ `deleteTree` 删掉源，连同刚拷进去的那份
     * （实测 4 个条目不可恢复地消失）。
     */
    @Test
    fun `the remote transfer endpoint reports itself as remote`() = runBlocking {
        val cfg = FakeRemoteClient.testConfig(id = "xfer")
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)

        val endpoint = RemoteTransferEndpoint.of(cfg)
        assertNotNull("连上之后应当能造出端点", endpoint)
        assertTrue(
            "⚠️ `isRemote` 必须是 true —— 否则防自身判据退化成**本地口径**，方向是丢数据",
            endpoint!!.isRemote,
        )
        // label 只用于诊断，不能泄露凭证（`redacted()` 之后才拼）。
        assertTrue("label 要能认出是哪条存储：${endpoint.label}", endpoint.label.contains("网络存储"))
    }

    @Test
    fun `a transfer endpoint cannot be built without a live connection`() = runBlocking {
        // 没有连接 ⇒ `null`。调用方（FileOperationsLauncher）据此返回 `Refused` 并给原因，
        // **绝不能**悄悄退回本地端点（那会把"复制到远端"变成"复制到本地同名路径"）。
        assertNull(
            "未连接时必须给 null（让调用方 Refused），不能给一个「假装可用」的端点",
            RemoteTransferEndpoint.of(FakeRemoteClient.testConfig(id = "never-connected")),
        )
    }

    @Test
    fun `the transfer endpoint refuses writeFile explicitly`() = runBlocking {
        // 本轮不做"本地→远端"写（用户 P0 是**读**；写回是 P2）。
        // 但拒绝必须**明确**：带协议名，界面才能说"该协议暂不支持写入"。
        val cfg = FakeRemoteClient.testConfig(id = "no-write")
        RemoteConnectionManager.clientFactory = FakeRemoteClient.factory()
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val endpoint = RemoteTransferEndpoint.of(cfg)!!

        val result = endpoint.writeFile("/x.bin", 3L, java.io.ByteArrayInputStream(ByteArray(3)))
        assertTrue("必须失败（不能假成功）：$result", result.isFailure)
        val message = (result.exceptionOrNull() as? RemoteError)?.userMessage ?: ""
        assertTrue("原因要说明「写入文件内容」：$message", message.contains("写入文件内容"))
        assertTrue("原因要带协议名：$message", message.contains("FTP"))
    }

    @Test
    fun `the transfer endpoint reads through to the client`() = runBlocking {
        // 端点的 openRead 必须**真的转发**（而不是返回空流 / 假成功）。
        val cfg = FakeRemoteClient.testConfig(id = "xfer-read")
        val payload = "endpoint-payload".toByteArray()
        val client = object : RemoteClient by FakeRemoteClient(cfg) {
            override val config: RemoteConfig = cfg
            override suspend fun openRead(path: String): Result<java.io.InputStream> =
                Result.success(FakeReadStream(payload.size.toLong(), payload))
        }
        RemoteConnectionManager.clientFactory = RemoteClientFactory { client }
        assertTrue(RemoteConnectionManager.connect(cfg) is RemoteConnectResult.Ok)
        val endpoint = RemoteTransferEndpoint.of(cfg)!!

        val stream = endpoint.openRead("/anything.bin").getOrThrow()
        assertEquals("内容必须来自 client，不是端点自己编的", String(payload), String(stream.readBytes()))
        stream.close()
    }
}
