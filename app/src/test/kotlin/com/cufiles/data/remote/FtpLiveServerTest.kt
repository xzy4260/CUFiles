package com.cufiles.data.remote

import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * **链路真实往返测试**（0.1.24 用户第 ①⑤ 条的证据来源）。
 *
 * ## 它和 `SftpLiveServerTest` 的分工
 *
 * 那个测的是"**JSch 这套参数在真服务器上通不通**"（R8 裁剪 / 主机密钥 /
 * 认证方式）。这个测的是**本轮改的那条链路**：
 *
 * | 用例 | 回答的问题 |
 * |---|---|
 * | ① | 建连 + 认证 + 切根目录**整段**能不能走完，耗时多少 |
 * | ② | 首次列目录能不能列出**空目录**（用户第 ① 条："空目录也算成功"） |
 * | ③ | 进子目录能不能列出内容（分段定位的第二跳） |
 * | ④ | 「显示隐藏文件」开关是否只影响**显示**、不动连接（用户第 ② 条） |
 * | ⑤ | 服务器**不回 LIST** 时，是否真的到超时预算就返回（用户第 ① 条的核心） |
 *
 * ## ⚠️ 它连的是**本机自建**服务器，不是第三方产品
 *
 * 用的是 `tools/` 之外的一个最小 python3 FTP 实现（控制通道 + PASV + LIST/MLSD），
 * 通过 `adb reverse` 或本机回环可达。**它不是 vsftpd / Serv-U 那种真实产品**，
 * 所以文档里给它单列一档 —— 见 `docs/T1-REMOTE-CONNECT.md` 的六协议状态表。
 *
 * **未覆盖**（必须如实列出，否则这条证据会被读成"FTP 在真实环境可用"）：
 * - 字符编码（GBK 降级 / `OPTS UTF8 ON` 的真实应答差异）；
 * - PASV 地址回填（我的实现固定回 `127.0.0.1`，不测 NAT 后回内网地址那种情况）；
 * - MLSD 与 LIST 的**真实差异**（两个都实现了，但只测到"能列"）；
 * - 超长文件名、非 ASCII 路径、目录里几万项的耗时；
 * - FTPS 的 `AUTH TLS` / `PBSZ` / `PROT`、证书校验与指纹。
 *
 * ## 怎么跑（默认跳过，不在常规构建里依赖本机服务）
 *
 * ```bash
 * # 起服务（PASV 必须用固定端口，否则数据连接在设备侧没有转发表项）
 * python3 /tmp/mini_ftp.py --port 2121 --pasv-port 2122 --root /tmp/cufiles-ftp-root &
 * CUFILES_FTP_LIVE=127.0.0.1:2121 ./tools/gradle-lock.sh --clean-test \
 *     :app:testDebugUnitTest --tests '*FtpLiveServerTest' --rerun-tasks
 * ```
 *
 * `CUFILES_FTP_LIVE` 的形态：`host:port`（用户名/密码不校验 —— 那台最小实现
 * 只回 `230 logged in`；要测认证失败它在 `--hang` 之外不支持，所以这里不假造）。
 */
class FtpLiveServerTest {

    private var host: String = ""
    private var port: Int = 0

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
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
    }

    /**
     * 一条指向本机测试服务器的配置。
     *
     * `listing = LIST_ONLY`：最小实现两个都支持，但**只用 LIST** 让证据集中在
     * 一条路径上（MLSD 的差异是"未覆盖"，不该混进这条用例的成功里）。
     */
    private fun config(rootDir: String = "/"): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.FTP, id = "live-ftp").copy(
            host = host,
            port = port,
            user = "tester",
            common = RemoteConfig.draft(RemoteProtocol.FTP, id = "live-ftp").common.copy(
                name = "本机自建 FTP",
                startDir = rootDir,
            ),
            spec = ProtocolSpec.Ftp(
                encryption = FtpEncryption.NONE,
                passive = true,
                encoding = FileNameEncoding.UTF8,
                listing = FtpListingStrategy.LIST_ONLY,
            ),
            // 不设 credentialRef：最小实现不校验密码，`SecureCredentialStore.load(null)`
            // 返回 null ⇒ 客户端按"空凭证"发（真实服务器上这叫 anonymous）。
            credentialRef = null,
        )

    // ════════════════════════════════════════════════════════════════
    //  ① 建连 + 认证 + 切根目录：整段
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `real server connect completes and reports the actual root`() = runBlocking {
        val client = FtpRemoteClient(config())
        try {
            val startedAt = System.nanoTime()
            val result = client.connect()
            val elapsed = (System.nanoTime() - startedAt) / 1_000_000L
            assertTrue("建连必须成功（本机服务器）：$result", result.isSuccess)
            assertEquals("服务器回的根目录", "/", result.getOrThrow())
            println("[live-ftp] 建连 耗时=${elapsed}ms root=${result.getOrThrow()}")
            assertTrue("本机回环建连不该超过 5 秒（实测 ${elapsed}ms）", elapsed < 5_000)
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ② ③ 首次列目录 / 进子目录
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `first list and entering a subdirectory both work on a real server`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)

            // —— 首次列目录（点存储 → 进列表那一跳）——
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            val first = repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = true))
            assertTrue("首次列目录必须成功：$first", first.isOk)
            val names = first.valueOrNull!!.map { it.name }
            println("[live-ftp] 首次列目录 = $names")
            assertTrue("根目录里必须有 visible.txt（本机测试根的内容）：$names", names.contains("visible.txt"))
            assertTrue("必须有一个子目录 subdir：$names", names.contains("subdir"))

            // —— 进子目录（第二跳）——
            val sub = repo.list(remoteRootLocation(cfg, "/subdir"), filter = ListFilter(showHidden = true))
            assertTrue("进子目录必须成功：$sub", sub.isOk)
            val subNames = sub.valueOrNull!!.map { it.name }
            println("[live-ftp] 进子目录 = $subNames")
            assertEquals(listOf("inner.txt"), subNames)
        } finally {
            client.close()
        }
    }

    @Test
    fun `an empty directory is a success not a failure`() = runBlocking {
        // 用户第 ① 条：「空目录也算成功」。这里用一个**真的空目录**在真服务器上验。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            // 建一个临时空目录 → 列它 → 删掉（**只在隔离测试根里**，不碰用户文件）。
            val created = repo.create(remoteRootLocation(cfg), "empty-for-test", directory = true)
            assumeTrue("本机服务器不允许建目录（跳过）：$created", created.isOk)
            val listing = repo.list(remoteRootLocation(cfg, "/empty-for-test"))
            assertTrue("空目录的 list 必须是成功（不是失败）：$listing", listing.isOk)
            assertEquals("空目录返回空列表", emptyList<String>(), listing.valueOrNull!!.map { it.name })
            // 清理（**只删这个刚建的测试目录**，不碰任何其它路径）
            client.delete("/empty-for-test")
            Unit
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ 隐藏只影响显示（用户第 ② 条）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `hidden toggle filters the display only and never touches the connection`() = runBlocking {
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)

            // 协议层：**完整集合**（含 dotfile）。这是复制/移动递归枚举看到的东西。
            val raw = client.list("/").getOrThrow()
            val rawNames = raw.map { it.name }
            println("[live-ftp] 协议层原始集合 = $rawNames")
            assertTrue("协议层必须返回 dotfile（隐藏只影响显示）：$rawNames", rawNames.contains(".hidden.txt"))

            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            val hiddenOff = repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = false))
            val hiddenOn = repo.list(remoteRootLocation(cfg), filter = ListFilter(showHidden = true))
            // ⚠️ 0.1.24 t7 **替换了这条语义**：远端**永久显示**隐藏文件，
            // 与本地「显示隐藏文件」开关**彻底独立**（用户明确要求，双栏并存）。
            //
            // 旧断言（t7 之前）是「默认显示不包含 dotfile」—— 它现在与用户要求直接冲突。
            // 保留这一行是为了让下一个人看得出这里曾经是另一种语义：
            //   assertTrue("默认显示不包含 dotfile", hiddenDefault.valueOrNull!!.none { it.name == ".hidden.txt" })
            assertTrue(
                "本地开关**关**着时，远端也必须显示 dotfile（远端永久显示）：" +
                    "${hiddenOff.valueOrNull!!.map { it.name }}",
                hiddenOff.valueOrNull!!.any { it.name == ".hidden.txt" },
            )
            assertEquals(
                "本地开关切换**不能**改变远端列表（两栏独立）",
                hiddenOff.valueOrNull!!.map { it.name },
                hiddenOn.valueOrNull!!.map { it.name },
            )

            // 切换两次之后连接仍然是同一条（用户的"无需手动断线重连"）。
            assertTrue("切换显示开关后连接必须仍然活着", client.isAlive())
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑤ 服务器不回 LIST ⇒ 到预算就返回（本轮的核心）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a server that never answers LIST still returns within the budget`() = runBlocking {
        assumeTrue(
            "这条用例需要 `--hang list-hang` 模式的服务器（见类注释）",
            System.getenv("CUFILES_FTP_LIVE_HANG")?.trim() == "1",
        )
        val cfg = config()
        RemoteTimeouts.listTimeoutOverrideMs = 1_200L // 把预算压到毫秒级，测试跑得快
        val client = FtpRemoteClient(cfg)
        try {
            // 建连是好的（LIST 才挂）：这正好复现用户说的"进去了但一直转"。
            assertTrue("建连本身应当成功", client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })

            val startedAt = System.nanoTime()
            val result = repo.list(remoteRootLocation(cfg))
            val elapsed = (System.nanoTime() - startedAt) / 1_000_000L

            assertTrue("挂住的 LIST 必须返回失败：$result", result.isFailure)
            val message = result.errorOrNull!!.userMessage()
            println("[live-ftp] 挂住 LIST 的返回：${elapsed}ms / $message")
            assertTrue("必须报「首次列目录」这一段：$message", message.contains("首次列目录"))
            assertTrue("必须报超时：$message", message.contains("超时"))
            assertTrue(
                "必须到点就返回（预算 1200ms，实测 ${elapsed}ms）—— 这是用户「一直转圈」的正解",
                elapsed < 8_000,
            )
            assertFalse("超时后这条连接应当被视为不可用", client.isAlive())
        } finally {
            client.close()
        }
    }
}
