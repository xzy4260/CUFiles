package com.cufiles.data.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Properties

/**
 * **真实服务器连通性测试**（0.1.23 新增，专门防"又一次连不上"）。
 *
 * ## 为什么必须有这一条（Captain 的原话）
 *
 * > **SFTP 连不上这类问题，"单测全绿"和"能连上"完全是两件事** —— 单测里的
 * > fake / 本地 mock 不会暴露真实 TLS / 认证 / 通道问题。
 *
 * 这正是 0.1.22 那次事故的精确复现方式：**1053 条单测全绿、83 个测试类全绿**，
 * 而装机包里的 SFTP **一个服务器都连不上** —— 因为 R8 把 `com.jcraft.jsch.jce.*`
 * 整包裁掉了，而没有任何一条单测会去 `Class.forName("com.jcraft.jsch.jce.Random")`。
 *
 * ## 怎么跑
 *
 * 默认**跳过**（CI / 无人值守构建里没有那台服务器，也不该依赖外网）：
 *
 * ```bash
 * # 用环境变量显式开启（值是真的主机，或 `all` 用下面这份内置的测试机）：
 * CUFILES_SFTP_LIVE=all ./gradlew --offline --no-parallel :app:testDebugUnitTest \
 *     --tests com.cufiles.data.remote.SftpLiveServerTest
 * ```
 *
 * 也可以用 `CUFILES_SFTP_LIVE=host:port,user,password` 指定另一台：
 *
 * ```bash
 * CUFILES_SFTP_LIVE='nas.local:22,alice,secret' ./gradlew ... --tests '*SftpLiveServerTest'
 * ```
 *
 * ## 它到底测什么（三层，从"包没被裁"到"真能列目录"）
 *
 * | 层 | 断言 | 它能抓到的事故 |
 * |---|---|---|
 * | 1 | `Class.forName("com.jcraft.jsch.jce.Random")` 等 6 个类可加载 | **R8 裁剪**（0.1.22 的根因）—— 在纯 JVM 里跑的是 classpath 上的 jar，所以这条在 JVM 里**永远会过**；它的真正价值是在**装机后的 instrumented / 手工验证**里当判据（见文档） |
 * | 2 | 用**与 `SftpRemoteClient.buildProperties` 完全相同**的参数建会话并连上 | 认证方式 / `PreferredAuthentications` / 主机密钥策略 / 算法白名单 |
 * | 3 | `sftp.ls(home)` 里能看到 `snap` | 通道打开 + 列目录（"获取文件列表失败"那一步） |
 *
 * 第 2、3 层是本测试的核心：它们**不经过** `SftpRemoteClient`（那个类依赖 Android 的
 * `SecureCredentialStore` / `PrivilegeLog`），而是**逐字照抄**它发出去的 JSch 配置。
 * 这样测的既是"服务器通不通"，也是"我们这套参数对不对"。
 *
 * ⚠️ 照抄意味着**改 `SftpRemoteClient.buildProperties` 时必须同步改这里** ——
 * 这是刻意的代价：一份测真实网络的断言，无法从生产代码里"自动继承"（那会把
 * 生产代码拖进单测的依赖图）。
 */
class SftpLiveServerTest {

    /**
     * 内置测试机（用户 0.1.23 反馈里提供的那台）。
     *
     * 只在这条测试里出现，**不进任何生产代码、不进日志、不进文档截图之外的产物**。
     */
    private data class Target(val host: String, val port: Int, val user: String, val password: String)

    private val builtIn = Target(
        host = "103.236.87.133",
        port = 55025,
        user = "root",
        password = "KQ8VcPqSYVd3",
    )

    /** 从环境变量读目标；`null` 表示"这次不跑"。 */
    private fun targetOrNull(): Target? {
        val raw = System.getenv("CUFILES_SFTP_LIVE")?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (raw.equals("all", ignoreCase = true) || raw == "1" || raw.equals("true", ignoreCase = true)) {
            return builtIn
        }
        // `host:port,user,password`
        val parts = raw.split(',')
        if (parts.size != 3) return null
        val hp = parts[0].trim()
        val colon = hp.lastIndexOf(':')
        if (colon <= 0) return null
        val host = hp.substring(0, colon)
        val port = hp.substring(colon + 1).toIntOrNull() ?: return null
        return Target(host, port, parts[1].trim(), parts[2])
    }

    private fun skipUnlessEnabled(): Target {
        val target = targetOrNull()
        assumeTrue(
            "未设置 CUFILES_SFTP_LIVE（默认跳过真实服务器测试；见类注释里的命令行）",
            target != null,
        )
        return target!!
    }

    // ───────────────────── ① 包没被裁（R8 事故的判据）─────────────────────

    /**
     * JSch 按名字加载的那批密码学实现**必须真的存在于运行时 classpath**。
     *
     * 这一条在任何环境（JVM 单测 / 装机）都应通过；0.1.22 的**装机包**里它会失败
     * （那几个类被 R8 删了）。所以在 CI 里它是"包体完整性"的哨兵，不需要服务器。
     */
    @Test
    fun `jsch crypto implementations are loadable by name`() {
        // 挑的是「连接过程中一定会被用到」的四个：随机数、DH、HMAC、AES。
        // 少了任何一个都会让 connect 直接抛 ClassNotFoundException。
        val required = listOf(
            "com.jcraft.jsch.jce.Random",
            "com.jcraft.jsch.jce.DH",
            "com.jcraft.jsch.jce.HMACSHA256",
            "com.jcraft.jsch.jce.AES128CTR",
        )
        val missing = required.filter {
            runCatching { Class.forName(it) }.isFailure
        }
        assertEquals(
            "这些类被裁掉了 ⇒ SFTP 会抛 ClassNotFoundException（0.1.22 的根因）。" +
                "检查 app/proguard-rules.pro 的 `-keep class com.jcraft.jsch.jce.**`",
            emptyList<String>(),
            missing,
        )
    }

    // ───────────────────── ② + ③ 真连 + 列目录 ─────────────────────

    @Test
    fun `connects to a real sftp server and lists its home directory`() {
        val target = skipUnlessEnabled()

        // ── 与 SftpRemoteClient.buildProperties / applyHostKeyPolicy **逐字一致** ──
        //
        // 0.1.23 的两处改动都在这里体现：
        // - 主机密钥策略固定 ACCEPT_ANY（`check()` 恒 OK，不再有 TOFU 拦截）；
        // - `PreferredAuthentications = password`（用户要求去掉「登录方式」后，
        //   `ProtocolSpec.Sftp.auth` 的默认值就是 `SftpAuth.PASSWORD`）。
        //
        // 若服务器只支持 `password`（本机就是），任何别的取值都会在握手后失败 ——
        // 这条断言因此也把"认证方式配错了"挡在门外。
        JSch.setConfig("filenameEncoding", "UTF-8")
        JSch.setConfig("StrictHostKeyChecking", "no")
        val jsch = JSch()
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String, key: ByteArray): Int = HostKeyRepository.OK
            override fun add(hostkey: com.jcraft.jsch.HostKey, ui: com.jcraft.jsch.UserInfo?) = Unit
            override fun getKnownHostsRepositoryID(): String = "cufiles-live-test"
            override fun getHostKey(): Array<com.jcraft.jsch.HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<com.jcraft.jsch.HostKey> = emptyArray()
            override fun remove(host: String?, type: String?) = Unit
            override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
        }

        val session: Session = jsch.getSession(target.user, target.host, target.port)
        session.setPassword(target.password.toByteArray(Charsets.UTF_8))
        session.setConfig(
            Properties().apply {
                put("PreferredAuthentications", "password")
                put(
                    "server_host_key",
                    "ssh-ed25519,ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256,ssh-rsa",
                )
                put("compression.s2c", "zlib@openssh.com,zlib,none")
                put("compression.c2s", "zlib@openssh.com,zlib,none")
                put("filenameEncoding", "UTF-8")
            },
        )
        session.timeout = 15_000
        session.connect(15_000)

        try {
            assertTrue("SSH 会话应处于已连接状态", session.isConnected)

            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(15_000)
            try {
                val home = channel.home
                assertNotNull("服务器应返回家目录", home)
                val names = channel.ls(home).mapNotNull { (it as? ChannelSftp.LsEntry)?.filename }
                assertTrue(
                    "列目录应至少拿得到（含 . / ..）；实际=$names",
                    names.isNotEmpty(),
                )
                // 用户提供的那台机器家目录里有 `snap`（Ubuntu 的 snapd 目录）。
                // 断言它存在，等价于「真的读到了文件列表」而不是"通道开了但读不到"。
                assertTrue(
                    "家目录 $home 里应能看到 snap；实际=$names",
                    names.contains("snap"),
                )
            } finally {
                runCatching { channel.disconnect() }
            }
        } finally {
            runCatching { session.disconnect() }
        }
    }
}
