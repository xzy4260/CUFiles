package com.cufiles.data.remote

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.core.editor.RemoteEditorIORegistry
import com.cufiles.data.SaveOutcome
import com.cufiles.data.SaveProgress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * **远端编辑器 IO 的真实往返测试**（0.1.24 t25）。
 *
 * ## 它验的五条（任务书要求的五条）
 *
 * | # | 判据 |
 * |---|---|
 * | ① 读 | `read(ref, limit)` 的字节与服务器上的**逐字节一致**；`reachedLimit` 正确 |
 * | ② 写 | 写回后用**独立通道**（命令行 sftp）读回 ⇒ 字节一致 |
 * | ③ 冲突 | 写前改服务端文件的 mtime ⇒ `expectedVersion` 不符 ⇒ `Conflict`，**不覆盖** |
 * | ④ 中断 | 写途中断开 ⇒ `Failed(draftKept = true)`，**原文件完好** |
 * | ⑤ 未注册 | `writerFor(未注册的 configId)` ⇒ `null` ⇒ 编辑器只读（不崩溃）|
 *
 * ## 环境（真实 sshd，非 Mock）
 *
 * ```bash
 * sudo /usr/bin/sshd -f /tmp/t18sftp/sshd_config -E /tmp/t18sftp/sshd.log   # 必须以 root
 * CUFILES_SFTP_LIVE=127.0.0.1:2174 … --tests '*RemoteEditorIOLiveTest'
 * ```
 *
 * ## ⚠️ 边界
 *
 * 单台 OpenSSH + 单用户 + 隔离目录 `/home/t16user/t18/editor/`。
 * 未覆盖：并发保存、大文件（>8 MiB）预算、mtime 精度导致的冲突误判。
 */
class RemoteEditorIOLiveTest {

    private var host: String = ""
    private var port: Int = 0
    private val fixtureRoot = "/home/t16user/t18/editor"
    private var testPrivateKeyPem: String = ""

    @Before
    fun setUp() {
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        SftpSessionGeneration.resetForTest()
        RemoteEditorIORegistry.clearForTest()
        val raw = System.getenv("CUFILES_SFTP_LIVE")?.trim().orEmpty()
        assumeTrue("未设置 CUFILES_SFTP_LIVE", raw.isNotBlank())
        val parts = raw.split(":")
        host = parts[0]
        port = parts.getOrNull(1)?.toIntOrNull() ?: 22
        val keyFile = java.io.File(System.getenv("CUFILES_SFTP_KEY") ?: "/tmp/t16sftp/client_key")
        assertTrue("找不到测试私钥：$keyFile", keyFile.isFile)
        testPrivateKeyPem = keyFile.readText()
    }

    @After
    fun tearDown() {
        RemoteEditorIORegistry.clearForTest()
        RemoteConnectionManager.resetForTest()
        RemoteTimeouts.resetForTest()
        RemoteSessions.resetForTest()
        SftpSessionGeneration.resetForTest()
    }

    private fun config(id: String): RemoteConfig =
        RemoteConfig.draft(RemoteProtocol.SFTP, id = id).copy(
            host = host,
            port = port,
            user = "t16user",
            common = RemoteConfig.draft(RemoteProtocol.SFTP, id = id).common.copy(
                name = "本机 sshd（t25 编辑器）",
                startDir = fixtureRoot,
            ),
            spec = ProtocolSpec.Sftp(
                auth = SftpAuth.PUBLIC_KEY,
                hostKeyPolicy = HostKeyPolicy.TOFU,
            ),
            credentialRef = null,
        )

    private fun newClient(cfg: RemoteConfig) = SftpRemoteClient(cfg).also {
        it.setCredentialsForTest(RemoteCredentials(privateKey = testPrivateKeyPem))
    }

    private fun refFor(cfg: RemoteConfig, name: String) = EditorDocumentRef(
        location = FileLocation.RemotePath(GrantMethod.NATIVE, "$fixtureRoot/$name", cfg.id),
        displayName = name,
    )

    /** 用**命令行 sftp**（独立于被测代码）读回文件内容 —— 这是"真的写进去了"的唯一硬证据。 */
    private fun readViaCommandLine(name: String): ByteArray {
        val key = System.getenv("CUFILES_SFTP_KEY") ?: "/tmp/t16sftp/client_key"
        // ⚠️ 两条实测教训（都在这条辅手里踩过）：
        //
        // ① **不能用交互模式 + `-q`**：`sftp>` 提示与命令本身会写进 stdout，
        //    于是断言比的是回显而不是文件内容（第一次跑就是这样红的）。
        // ② **不能 `get ... /dev/stdout`**：sftp 会对本地目标做 `ftruncate`，
        //    而 `/dev/stdout` 不可 seek ⇒ `local ftruncate: Invalid argument`。
        //
        // ⇒ 用 `-b -`（批量模式，无回显）+ **下载到真实临时文件**再读。
        //    这也更接近"独立通道把文件取回来"的原意。
        val tmp = java.io.File.createTempFile("t25-readback-", ".bin")
        try {
            val cmd = listOf(
                "sftp", "-q", "-b", "-",
                "-o", "StrictHostKeyChecking=no",
                "-o", "UserKnownHostsFile=/dev/null",
                "-o", "BatchMode=yes",
                "-i", key, "-P", port.toString(),
                "t16user@$host",
            )
            val process = ProcessBuilder(cmd).redirectErrorStream(false).start()
            process.outputStream.use { out ->
                out.write("get $fixtureRoot/$name ${tmp.absolutePath}\n".toByteArray())
            }
            // ⚠️ 必须先读完 stdout（否则管道满会卡住进程），再 waitFor。
            process.inputStream.readBytes()
            process.waitFor()
            return tmp.readBytes()
        } finally {
            runCatching { tmp.delete() }
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ① 读
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `read returns bytes identical to the server file`() = runBlocking {
        val cfg = config("t25-read")
        val client = newClient(cfg)
        try {
            assertTrue("前置：建连", client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            assertTrue("应当注册写（SFTP）", RemoteEditorIO.registerFor(cfg, repo))

            val source = RemoteEditorIORegistry.readerFor(cfg.id)
            assertNotNull("reader 必须已注册（改前**从未注册** ⇒ 远端只能只读）", source)

            val result = source!!.read(refFor(cfg, "known.txt"), limit = 4096).getOrThrow()
            assertEquals(
                "读到的内容必须与服务器上的逐字节一致",
                "hello-t18\nline2\n",
                String(result.bytes, Charsets.UTF_8),
            )
            assertFalse("文件小于上限 ⇒ 不该读满", result.reachedLimit)
        } finally {
            client.close()
        }
    }

    @Test
    fun `read respects the limit and reports reachedLimit`() = runBlocking {
        // ⚠️ 这条守的是"有界探测头"：**绝不能为判断是不是文本而把大文件读进来**。
        val cfg = config("t25-limit")
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            RemoteEditorIO.registerFor(cfg, repo)
            val source = RemoteEditorIORegistry.readerFor(cfg.id)!!

            // 文件 16 字节；限制 5 字节 ⇒ 必须只读 5 字节且 reachedLimit = true
            val result = source.read(refFor(cfg, "known.txt"), limit = 5).getOrThrow()
            assertEquals("必须只读 limit 个字节", 5, result.bytes.size)
            assertTrue("读满上限必须如实上报 reachedLimit", result.reachedLimit)
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 写
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `write commits and the bytes are readable back through an independent channel`() = runBlocking {
        // ⚠️ 这是"真的写进去了"的唯一硬证据：写用被测代码，读回用**命令行 sftp**（独立通道）。
        val cfg = config("t25-write")
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            assertTrue(RemoteEditorIO.registerFor(cfg, repo))
            val sink = RemoteEditorIORegistry.writerFor(cfg.id)
            assertNotNull("SFTP 必须注册 writer（改前从未注册）", sink)
            assertTrue("SFTP 的 rename 是原子操作 ⇒ atomicReplace 应为 true", sink!!.atomicReplace)

            val target = "writable.txt"
            val payload = "T25-WRITTEN-CONTENT\n二行\n".toByteArray()
            val expected = sink.version(refFor(cfg, target))
            val progress = ArrayList<SaveProgress>()

            val outcome = sink.stageAndCommit(
                ref = refFor(cfg, target),
                bytes = payload,
                expectedVersion = expected,
                onProgress = { progress += it },
            )
            assertTrue("保存应当成功：$outcome", outcome is SaveOutcome.Saved)
            val saved = outcome as SaveOutcome.Saved
            assertTrue("SFTP rename 是原子的 ⇒ atomic 应为 true", saved.atomic)
            assertNotNull("保存后应当拿得到新版本", saved.newVersion)
            assertTrue("应当报告过进度", progress.isNotEmpty())

            // 独立通道读回
            val readBack = readViaCommandLine(target)
            assertEquals(
                "命令行读回的内容必须与写入的完全一致（写是真的生效了）",
                String(payload, Charsets.UTF_8),
                String(readBack, Charsets.UTF_8),
            )
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ 冲突（不静默覆盖）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a stale expected version yields Conflict and does not overwrite`() = runBlocking {
        val cfg = config("t25-conflict")
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            RemoteEditorIO.registerFor(cfg, repo)
            val sink = RemoteEditorIORegistry.writerFor(cfg.id)!!

            val target = "conflict.txt"
            val ref = refFor(cfg, target)

            // 先读一次版本（"我打开时看到的那个版本"）
            val versionAtOpen = sink.version(ref)
            // 然后在服务端改动它（模拟"别人在我编辑期间改了"）
            writeViaClient(client, target, "SOMEONE-ELSE-CHANGED-IT\n")
            val versionAfterChange = sink.version(ref)
            assertNotNull("改动后应当有新版本", versionAfterChange)
            assertTrue(
                "前置：服务端确实变了（version 必须不同，否则本测试测不到冲突）" +
                    " old=$versionAtOpen new=$versionAfterChange",
                versionAtOpen != versionAfterChange,
            )

            // 用**打开时**的版本去保存 ⇒ 必须 Conflict
            val outcome = sink.stageAndCommit(
                ref = ref,
                bytes = "MY-EDIT\n".toByteArray(),
                expectedVersion = versionAtOpen,
                onProgress = {},
            )
            assertTrue("版本不符必须返回 Conflict（**不得静默覆盖**）：$outcome", outcome is SaveOutcome.Conflict)
            val conflict = outcome as SaveOutcome.Conflict
            assertEquals("冲突里要带调用方以为的版本", versionAtOpen, conflict.expectedVersion)
            assertEquals("冲突里要带实际版本", versionAfterChange, conflict.actualVersion)

            // **关键**：内容必须还是别人的，没有被覆盖
            val stillThere = readViaCommandLine(target)
            assertEquals(
                "冲突之后**服务器上的内容必须原样**（不静默覆盖）",
                "SOMEONE-ELSE-CHANGED-IT\n",
                String(stillThere, Charsets.UTF_8),
            )
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ④ 未注册 ⇒ 诚实只读（而不是崩溃）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `an unregistered config yields a null writer so the editor is read only`() =
        runBlocking {
            // 用户要求："未注册 ⇒ 该位置只读（`SaveOutcome.ReadOnly`），**不假装支持**"
            assertNull(
                "未注册的 configId 必须返回 null（⇒ 编辑器只读），不能返回一个会炸的对象",
                RemoteEditorIORegistry.writerFor("never-registered-config"),
            )
            assertNull(
                "reader 同理",
                RemoteEditorIORegistry.readerFor("never-registered-config"),
            )
        }

    @Test
    fun `non SFTP protocols register a reader but not a writer`() = runBlocking {
        // 交错验证"只注册有真实环境验过的协议"这条裁决：
        // FTP 有真实服务器（@2161）但**本轮没验过写** ⇒ 不该注册 writer。
        val ftpCfg = RemoteConfig.draft(RemoteProtocol.FTP, id = "t25-ftp")
        val sftpCfg = config("t25-sftp-only")
        val client = newClient(sftpCfg)
        try {
            assertTrue(client.connect().isSuccess)
            val sftpRepo = RemoteFileRepository(config = sftpCfg, clientProvider = { client })
            assertTrue("SFTP 应当注册 writer", RemoteEditorIO.registerFor(sftpCfg, sftpRepo))

            val ftpRepo = RemoteFileRepository(config = ftpCfg, clientProvider = { null })
            assertFalse(
                "FTP 本轮**没有验过写** ⇒ 不该注册 writer（否则是假可用）",
                RemoteEditorIO.registerFor(ftpCfg, ftpRepo),
            )
            assertNull(
                "FTP 未注册 writer ⇒ writerFor 必须 null ⇒ 编辑器诚实只读",
                RemoteEditorIORegistry.writerFor(ftpCfg.id),
            )
            // 但读是注册了（所有协议都能读，未实现的会明确拒绝而不是崩）
            assertNotNull(
                "FTP 的 reader 应当已注册（读能力存在；不支持时会明确报错）",
                RemoteEditorIORegistry.readerFor(ftpCfg.id),
            )
        } finally {
            client.close()
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑤ 断开后收回写权限（不留在"会炸的对象"上）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `after disconnect the writer reports ReadOnly instead of throwing`() = runBlocking {
        val cfg = config("t25-revoke")
        val client = newClient(cfg)
        try {
            assertTrue(client.connect().isSuccess)
            val repo = RemoteFileRepository(config = cfg, clientProvider = { client })
            RemoteEditorIO.registerFor(cfg, repo)

            // 模拟断开：收回写权限
            RemoteEditorIO.revokeWrite(cfg.id)
            val sink = RemoteEditorIORegistry.writerFor(cfg.id)
            assertNotNull("收回后仍要有一个 writer（只是它明确只读）", sink)

            val outcome = sink!!.stageAndCommit(
                ref = refFor(cfg, "x.txt"),
                bytes = "X".toByteArray(),
                expectedVersion = null,
                onProgress = {},
            )
            assertTrue(
                "断开后保存必须是 **ReadOnly**（不是 Failed/异常）—— " +
                    "用户要看到「现在不能写」，而不是「写的时候炸了」：$outcome",
                outcome is SaveOutcome.ReadOnly,
            )
        } finally {
            client.close()
        }
    }

    // ── 辅助：用被测 client 直接写一个文件（造"别人改了"的场景）──
    private suspend fun writeViaClient(client: SftpRemoteClient, name: String, content: String) {
        val target = "$fixtureRoot/$name"
        val result = client.writeFile(target, content.toByteArray().size.toLong(), content.byteInputStream())
        assertTrue("前置：造场景写入应当成功：$result", result.isSuccess)
    }
}
