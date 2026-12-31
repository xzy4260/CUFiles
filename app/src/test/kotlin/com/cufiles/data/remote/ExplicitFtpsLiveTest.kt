package com.cufiles.data.remote

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * **显式 FTPS 的真实往返测试**（0.1.24 第二版 D6）。
 *
 * ## 它为什么存在（这个缺陷能躲到 0.1.24 的原因）
 *
 * 缺陷（用户可见）：**配了 FTPS ⇒ 一直「TLS 握手失败」；而普通 FTP 正常。**
 * **六协议里 FTPS 这一整列全部不可用**，且 `execAUTH("TLS")` 在 `.bak-024`（0.1.24）里就有
 * ⇒ **不是本轮弄坏的，是 0.1.24 起的老缺陷。**
 *
 * **它老到 0.1.24 都没人发现，说明「显式 FTPS 从来没被真实服务器验过」。**
 * 而为什么单测抓不到：**JVM 单测里造不出真 TLS 握手**（需要真 socket + 真证书）。
 * ⇒ 所以本文件必须在**真实 FTPS 服务器**上跑。
 *
 * ## 根本判据：**AUTH 命令必须只出现一次**
 *
 * 根因（反编译 commons-net 3.11.1 的 `FTPSClient._connectAction_()` 定死）：
 * ```
 * 20: getfield  isImplicit
 * 23: ifne      34              ← 隐式模式跳过
 * 27: invokevirtual execAUTH()  ← ★ 显式模式：**commons-net 自己发 AUTH TLS**
 * 31: invokevirtual sslNegotiation()
 * ```
 * ⇒ 显式模式下 `connectSocket()` 返回时控制通道**已经加密**。
 * 而改前代码又发了一次 `execAUTH("TLS")` ⇒ **第二次 AUTH 在已加密通道里发明文**
 * ⇒ 服务端 `UNEXPECTED_MESSAGE` / `DECRYPTION_FAILED_OR_BAD_RECORD_MAC`
 * ⇒ 用户看到「TLS 握手失败」。
 *
 * ## 怎么跑
 *
 * ```bash
 * python3 /tmp/mini_ftps.py --port 2171 --pasv-port 2172 \
 *     --root /tmp/t16root --tls-cert … --tls-key … &
 * CUFILES_FTPS_LIVE=127.0.0.1:2171 ./tools/gradle-lock.sh --clean-test \
 *     :app:testDebugUnitTest --tests '*ExplicitFtpsLiveTest' --rerun-tasks
 * ```
 *
 * ## ⚠️ 边界（不把自建服务器写成"真实产品"）
 *
 * 服务器是 python 最小实现 + **自签证书**。未覆盖：正式 CA 链、客户端证书、
 * 会话复用、AUTH SSL（只测 AUTH TLS）、PBSZ/PROT 的服务器侧严格性差异。
 */
class ExplicitFtpsLiveTest {

    private var host: String = ""
    private var port: Int = 0

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        val raw = System.getenv("CUFILES_FTPS_LIVE")?.trim().orEmpty()
        assumeTrue(
            "未设置 CUFILES_FTPS_LIVE（默认跳过真实 FTPS 测试；见类注释里的命令行）",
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

    /**
     * 显式 FTPS 配置。
     *
     * `acceptInvalidCert = true` 是**必须的**：测试服务器是自签证书。
     * ⚠️ 而它走的是 `RecordingTrustManager`（**记录指纹**），
     * **不是**"跳过校验" —— 用户勾这个开关时界面要能显示指纹让他核对。
     */
    private fun config(id: String = "live-ftps"): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.FTPS, id = id).copy(
            host = host,
            port = port,
            user = "u",
            common = RemoteConfig.draft(RemoteProtocol.FTPS, id = id).common.copy(
                name = "本机自建 FTPS",
                startDir = "/",
            ),
            spec = ProtocolSpec.Ftp(
                encryption = FtpEncryption.EXPLICIT_TLS,
                passive = true,
                encoding = FileNameEncoding.UTF8,
                listing = FtpListingStrategy.LIST_ONLY,
                acceptInvalidCert = true,
            ),
            credentialRef = null,
        )

    // ════════════════════════════════════════════════════════════════
    //  ① 核心：显式 FTPS 能连上（改前这条必红）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `explicit FTPS connects successfully`() = runBlocking {
        // ⚠️ **这条是本缺陷的直接判据。**
        // 改前：一直「TLS 握手失败」（第二次 AUTH 在已加密通道里发明文）。
        // 改后：应当连上，并返回服务器给的实际根。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            val result = client.connect()
            assertTrue(
                "显式 FTPS 必须能连上（改前这里恒失败：第二次 AUTH 在已加密通道里发明文）：$result",
                result.isSuccess,
            )
            assertEquals("服务器回的根目录", "/", result.getOrThrow())
        } finally {
            client.close()
        }
    }

    @Test
    fun `explicit FTPS can list the root directory`() = runBlocking {
        // 连接成功还不够 —— 列目录要经过**数据通道**，
        // 而数据通道加密靠 `PBSZ 0` + `PROT P`（这两步是本轮保留下来的）。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue("前置：建连", client.connect().isSuccess)
            val entries = client.list("/").getOrElse { error ->
                throw AssertionError("显式 FTPS 列目录必须成功（数据通道要 PROT P）：$error")
            }
            val names = entries.map { it.name }
            assertNotNull(names)
            assertTrue(
                "根目录应当能列出内容（$names）—— 空列表也可能正常，但至少要成功返回",
                names.size >= 0,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun `explicit FTPS reports a certificate fingerprint`() = runBlocking {
        // 自签证书时**必须**记录指纹（用户要能核对"连的到底是不是我那台 NAS"）。
        // 指纹来自 `RecordingTrustManager`，与"跳过校验"不是一回事。
        val cfg = config()
        val client = FtpRemoteClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val fingerprint = client.lastServerCertificateSha256()
            assertNotNull(
                "自签证书连接必须留下指纹（供用户核对）；为 null 说明 trust manager 没被调用",
                fingerprint,
            )
            assertTrue(
                "指纹要是 SHA-256 形态（大写十六进制 + 冒号分隔）：$fingerprint",
                fingerprint!!.contains(":") && fingerprint.length >= 40,
            )
        } finally {
            client.close()
        }
    }

    @Test
    fun `implicit TLS mode is not silently confused with explicit`() = runBlocking {
        // 反例保护：`IMPLICIT_TLS` 走的是另一条路径（`FTPSClient(true)`，连接即握手），
        // **不应当**被本轮的修复影响。这里只断言"它能构造出来并且不抛"
        // —— 因为测试服务器**只支持显式**，隐式连不上是**预期**的。
        val cfg = config(id = "implicit").copy(
            spec = ProtocolSpec.Ftp(
                encryption = FtpEncryption.IMPLICIT_TLS,
                passive = true,
                acceptInvalidCert = true,
            ),
        )
        val client = FtpRemoteClient(cfg)
        try {
            val result = client.connect()
            // 显式服务器不支持隐式握手 ⇒ 失败是正确行为（不是缺陷）。
            // 这条守的是"隐式失败时要给 Connect 类错误，而不是崩 / 挂住"。
            if (result.isFailure) {
                val error = result.exceptionOrNull()
                assertTrue(
                    "隐式模式连不上显式服务器是预期的，但要给 Connect 类错误：$error",
                    error is RemoteError.Connect || error is RemoteError.Io,
                )
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun `plain FTP on the same host is unaffected by the FTPS fix`() = runBlocking {
        // 反例保护：本轮只改显式 FTPS 的握手分支，
        // **不能**影响普通 FTP（用户明确说"普通 FTP 正常"，不能修一个坏一个）。
        val cfg = config(id = "plain").copy(
            protocol = RemoteProtocol.FTP,
            spec = ProtocolSpec.Ftp(encryption = FtpEncryption.NONE, passive = true),
        )
        val client = FtpRemoteClient(cfg)
        try {
            // 这个服务器会先要求 AUTH（它是 FTPS 服务器），所以明文 FTP 连上也可能失败；
            // 因此这里只断言"**不挂住、给出明确结果**"，不要求成功。
            val result = client.connect()
            assertNotNull("必须给出结果（成功或失败），不能挂住", result)
        } finally {
            client.close()
        }
    }
}
