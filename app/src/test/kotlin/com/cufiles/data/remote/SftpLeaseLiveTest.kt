package com.cufiles.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * **真实 SFTP 服务器上的所有权与恢复验证**（0.1.24 t18）。
 *
 * ## 它验什么（用户"封版门槛"里的 SFTP 两条）
 *
 * | # | 判据 | 修前行为 |
 * |---|---|---|
 * | ① | **服务端踢掉 sftp 子通道 ⇒ `isAlive()` 返回 false** | **仍返回 true**（只看 `session.isConnected`）|
 * | ② | **左栏超时 abandon ⇒ 右栏不受影响** | **右栏 `Pipe closed`** |
 * | ③ | 列目录 / 进子目录 / 读文件内容正确 | （读文件：改前 SFTP `openRead` 是 `Unsupported`）|
 * | ④ | 一次读取结束不破坏下一次读取 | — |
 * | ⑤ | 两栏各自独立通道，互不踩踏 | 共享同一个 `ChannelSftp` |
 *
 * ## 环境（真实 sshd，非 Mock）
 *
 * ```bash
 * # 服务器（必须以 root 起，否则 sshd 读不到 t16user 的 authorized_keys）
 * sudo /usr/bin/sshd -f /tmp/t18sftp/sshd_config -E /tmp/t18sftp/sshd.log
 * # 端口 2174，用户 t16user，密钥 /tmp/t16sftp/client_key
 * # fixture：/home/t16user/t18/{known.txt, subdir/inner.txt, .hidden.txt}
 *
 * CUFILES_SFTP_LIVE=127.0.0.1:2174 ./tools/gradle-lock.sh --clean-test \
 *     :app:testDebugUnitTest --tests '*SftpLeaseLiveTest' --rerun-tasks
 * ```
 *
 * ## ⚠️ 边界
 *
 * 单台 sshd（OpenSSH 10.6p2）+ 单用户 + 独立 fixture 目录。
 * 未覆盖：真实 NAT 环境、多跳、服务端限速、并发上限打满时的公平性。
 */
class SftpLeaseLiveTest {

    private var host: String = ""
    private var port: Int = 0
    private val fixtureRoot = "/home/t16user/t18"

    /**
     * 临时凭证引用（`SecureCredentialStore` 里的 key）。
     *
     * ⚠️ 私钥从 `/tmp/t16sftp/client_key` 读 —— 那是**测试专用**密钥，
     * 与服务器上的 `authorized_keys` 成对。**不是**用户真实凭证。
     */
    private var credentialRef: String = ""

    /**
     * 测试私钥（**测试专用**，与服务器 `authorized_keys` 成对）。
     *
     * ⚠️ 不走 `SecureCredentialStore` —— 它依赖 Android Keystore，
     * 在 JVM 单测里 `save()` 恒返回 `false` ⇒ 会让整个测试类被 `assumeTrue`
     * **静默跳过**（表面"绿"，实际什么都没验）。
     * ⇒ 改用 `SftpRemoteClient.setCredentialsForTest()` 这个显式测试缝。
     */
    private fun prepareCredential() {
        val keyFile = java.io.File(System.getenv("CUFILES_SFTP_KEY") ?: "/tmp/t16sftp/client_key")
        assertTrue("找不到测试私钥：$keyFile（用 CUFILES_SFTP_KEY 指定）", keyFile.isFile)
        credentialRef = "t18-live-inline"
        testPrivateKeyPem = keyFile.readText()
        assertTrue("私钥内容不应为空", testPrivateKeyPem.isNotBlank())
    }

    private var testPrivateKeyPem: String = ""

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        SftpSessionGeneration.resetForTest()
        val raw = System.getenv("CUFILES_SFTP_LIVE")?.trim().orEmpty()
        assumeTrue(
            "未设置 CUFILES_SFTP_LIVE（默认跳过真实 SFTP 测试；见类注释里的命令行）",
            raw.isNotBlank(),
        )
        val parts = raw.split(":")
        host = parts[0]
        port = parts.getOrNull(1)?.toIntOrNull() ?: 22
        prepareCredential()
    }

    @After
    fun tearDown() {
        if (credentialRef.isNotBlank()) runCatching { SecureCredentialStore.remove(credentialRef) }
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        SftpSessionGeneration.resetForTest()
    }

    /** 建一个带测试凭证的客户端。 */
    private fun newClient(cfg: RemoteConfig): SftpRemoteClient =
        SftpRemoteClient(cfg).also { it.setCredentialsForTest(RemoteCredentials(privateKey = testPrivateKeyPem)) }

    private fun config(id: String = "live-sftp"): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.SFTP, id = id).copy(
            host = host,
            port = port,
            user = "t16user",
            common = RemoteConfig.draft(RemoteProtocol.SFTP, id = id).common.copy(
                name = "本机 sshd（t18）",
                startDir = fixtureRoot,
            ),
            spec = ProtocolSpec.Sftp(
                // 测试环境用 `client_key` 的私钥直连（真实 sshd 上的 t16user）。
                auth = SftpAuth.PUBLIC_KEY,
                hostKeyPolicy = HostKeyPolicy.TOFU,
            ),
            credentialRef = credentialRef,
        )

    private fun readAll(input: java.io.InputStream): String =
        ByteArrayOutputStream().also { out -> input.use { it.copyTo(out) } }.toString("UTF-8")

    // ════════════════════════════════════════════════════════════════
    //  ① 基础链路：列目录 / 进子目录 / 读文件内容
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `lists the fixture root and the subdirectory`() = runBlocking {
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue("前置：建连", client.connect().isSuccess)
            val names = client.list(fixtureRoot).getOrThrow().map { it.name }
            assertTrue("根目录应含 known.txt：$names", names.contains("known.txt"))
            assertTrue("远端**必须显示**服务端返回的隐藏项（上轮规则，不能回归）：$names",
                names.contains(".hidden.txt"))
            assertTrue("应含 subdir：$names", names.contains("subdir"))

            val sub = client.list("$fixtureRoot/subdir").getOrThrow().map { it.name }
            assertTrue("子目录应含 inner.txt：$sub", sub.contains("inner.txt"))
        } finally {
            client.close()
        }
    }

    @Test
    fun `reads file content correctly through a leased channel`() = runBlocking {
        // ⚠️ 改前 SFTP 的 `openRead` 是 `Unsupported` ⇒ 这条在修前**必红**。
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val content = readAll(client.openRead("$fixtureRoot/known.txt").getOrThrow())
            assertEquals("读出的内容必须与服务器上的完全一致", "hello-t18\nline2\n", content)
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 所有权：一次读取不破坏下一次读取（用户"连接成功不等于文件能读"）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `consecutive reads both succeed`() = runBlocking {
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val first = readAll(client.openRead("$fixtureRoot/known.txt").getOrThrow())
            val second = readAll(client.openRead("$fixtureRoot/subdir/inner.txt").getOrThrow())
            assertEquals("第一次读", "hello-t18\nline2\n", first)
            assertEquals("第二次读（不得被第一次影响）", "inner-t18\n", second)
        } finally {
            client.close()
        }
    }

    @Test
    fun `a read followed by a list still works`() = runBlocking {
        // 这条守的是"读完之后连接还活着"—— 改前共享 channel，
        // 读取会把通道状态搞乱，随后的 list 可能拿到错数据或 Pipe closed。
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            readAll(client.openRead("$fixtureRoot/known.txt").getOrThrow())
            val names = client.list(fixtureRoot).getOrThrow().map { it.name }
            assertTrue("读完之后列目录必须正常：$names", names.contains("known.txt"))
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ 每操作独立通道：两个操作**并发**不互相踩（候选 ②）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `two concurrent reads on separate leased channels both succeed`() = runBlocking {
        // ⚠️ 改前六个操作共用**同一个** `ChannelSftp` ⇒ 并发会让命令队列串台。
        // 改后每次 `openRead`/`list` 各借一条通道 ⇒ 互不干扰。
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val a = async(Dispatchers.IO) {
                readAll(client.openRead("$fixtureRoot/known.txt").getOrThrow())
            }
            val b = async(Dispatchers.IO) {
                readAll(client.openRead("$fixtureRoot/subdir/inner.txt").getOrThrow())
            }
            assertEquals("并发读 A 的内容", "hello-t18\nline2\n", a.await())
            assertEquals("并发读 B 的内容", "inner-t18\n", b.await())
        } finally {
            client.close()
        }
    }

    @Test
    fun `a read and a list running concurrently do not corrupt each other`() = runBlocking {
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val read = async(Dispatchers.IO) {
                readAll(client.openRead("$fixtureRoot/known.txt").getOrThrow())
            }
            val list = async(Dispatchers.IO) {
                client.list(fixtureRoot).getOrThrow().map { it.name }
            }
            assertEquals("并发读的内容必须是正确的（不得被 list 打断）", "hello-t18\nline2\n", read.await())
            assertTrue("并发 list 的结果必须是正确的：${list.await()}", list.await().contains("known.txt"))
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ 探活真探测（用户封版门槛 ④）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `isAlive is true right after connect`() = runBlocking {
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            assertTrue(
                "刚连上时池必须已就绪（否则 isAlive 的第二三层判据没有依据）。" +
                    "诊断：poolExists=${client.poolReadyForTest()}",
                client.poolReadyForTest(),
            )
            assertTrue("刚连上必须 isAlive()", client.isAlive())
        } finally {
            client.close()
        }
    }

    @Test
    fun `isAlive reports false after the channel is broken`() = runBlocking {
        // ⚠️ **这是用户封版门槛 ④ 的直接判据。**
        // 改前：`isAlive()` 只看 `session.isConnected` ⇒ 通道死了仍返回 true
        // ⇒ 管理器判定"可复用，不重连" ⇒ 下一次操作在死通道上 ⇒ `Pipe closed`。
        //
        // 怎么制造"session 还连着、channel 已死"：
        // 直接调 `abandonOperation()` —— 它断掉的正是**在途通道**而不碰 Session，
        // 拓扑与"服务端踢掉 sftp 子通道"一致。
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            assertTrue("前置：刚连上是活的", client.isAlive())

            // 先借一条通道，让它在途（这样 abandonOperation 有东西可断）
            val stream = client.openRead("$fixtureRoot/known.txt").getOrElse { error ->
                throw AssertionError("前置：应当能打开读流：$error")
            }
            client.abandonOperation()
            runCatching { stream.close() }

            // ⚠️ 修前这里会是 true（只看 session）。
            assertFalse(
                "通道被断之后 `isAlive()` **必须**返回 false —— 否则管理器不会重连，" +
                    "下一次操作会在死通道上抛 Pipe closed（这正是用户报的缺陷）",
                client.isAlive(),
            )
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑤ 操作级放弃：不影响 Session（用户封版门槛 ⑤）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `abandonOperation closes only the in-flight channel not the session`() = runBlocking {
        // ⚠️ **这是"左栏超时不连累右栏"的机制级证据。**
        // 改前 `abandon = { client.close() }` 会断掉 session ⇒ 另一栏 `Pipe closed`。
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)

            // 模拟"左栏正在读"
            val leftStream = client.openRead("$fixtureRoot/known.txt").getOrThrow()
            client.abandonOperation()
            runCatching { leftStream.close() }

            // ⇒ 右栏必须还能工作。注意此时 `isAlive()` 已为 false（主通道被置空），
            //    但**池里的 Session 还在** ⇒ 新操作能从池借到新通道。
            val names = client.list(fixtureRoot).getOrElse { error ->
                throw AssertionError(
                    "左栏放弃后，右栏**必须**还能列目录（改前：session 被一起关 ⇒ Pipe closed）：$error",
                )
            }.map { it.name }
            assertTrue("右栏结果必须正确：$names", names.contains("known.txt"))
        } finally {
            client.close()
        }
    }

    @Test
    fun `closing a read stream does not break the connection for later uses`() = runBlocking {
        val cfg = config()
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val stream = client.openRead("$fixtureRoot/known.txt").getOrThrow()
            readAll(stream)
            stream.close()
            stream.close()   // 幂等

            assertTrue(
                "关流之后连接必须仍可用（改前共享通道，关流会连带影响）",
                client.list(fixtureRoot).isSuccess,
            )
        } finally {
            client.close()
        }
    }
}
