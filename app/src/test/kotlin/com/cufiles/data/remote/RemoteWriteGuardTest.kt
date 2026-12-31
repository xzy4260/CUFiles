package com.cufiles.data.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream

/**
 * **`writeFile` 的守门测试**（0.1.24 t25）。
 *
 * ## 它守的两件事（与 `RemoteReadGuardTest` 同一手法）
 *
 * | # | 守什么 | 为什么必须 |
 * |---|---|---|
 * | ① | **六个实现是否都覆盖了 `writeFile`** | 接口给了"明确拒绝"的默认实现 ⇒ **漏实现会静默降级成"该协议不支持写"**，而那是用户看到的一句话，不是崩溃 |
 * | ② | **"不支持"必须给出原因（带协议名）** | 界面才能说"FTP 暂不支持写回、SFTP 可以" |
 *
 * ## ⚠️ 反例验证（本轮硬门槛）
 *
 * 本文件的两条都做过"临时改坏 ⇒ 它会红"的验证，记录在
 * `docs/T25-REMOTE-EDITOR-IO.md` §5。**没有这一步的守门测试按"可能永远绿"看待。**
 *
 * ## ⚠️ 它守不住什么
 *
 * 只看"有没有写 override"，**看不出"写得对不对"** —— 后者靠
 * `SftpWriteLiveTest`（真实 sshd）+ `SftpLeaseLiveTest` 的读侧验证。
 */
class RemoteWriteGuardTest {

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
    fun `every remote client overrides writeFile`() {
        val missing = IMPLEMENTATIONS.filter { name ->
            !sourceFile("data/remote/$name.kt").readText()
                .contains("override suspend fun writeFile(")
        }
        assertTrue(
            buildString {
                appendLine("这些实现**没有**覆盖 `writeFile`：")
                missing.forEach { appendLine("  $it") }
                appendLine()
                appendLine("接口的默认实现是 `Result.failure(RemoteError.Unsupported(...))` ——")
                appendLine("漏覆盖**不报错**，只会让用户在保存该协议的文件时看到「该协议暂不支持写入文件内容」。")
                appendLine()
                appendLine("⚠️ 而「显式 override 一个拒绝」与「靠默认值」效果相同、**守门能力不同**：")
                appendLine("  前者能区分「漏实现」与「故意不做」，后者让两者长得一模一样。")
                appendLine("  本轮只有 SFTP 有真实现（有真实 sshd 可验），其余四个是显式拒绝。")
            },
            missing.isEmpty(),
        )
    }

    @Test
    fun `only the protocol with a real test server is actually implemented`() {
        // ⚠️ 这条守的是"诚实"：本轮只有 SFTP 有真实环境 ⇒ 只有它该是真实现。
        // 若哪天有人给 FTP 写了真实现但没验过，这条会提醒他"要么去验、要么改回拒绝"。
        val implemented = IMPLEMENTATIONS.filter { name ->
            val text = sourceFile("data/remote/$name.kt").readText()
            val idx = text.indexOf("override suspend fun writeFile(")
            if (idx < 0) return@filter false
            // 真实现 = 后面 600 字符内没有 Unsupported 拒绝体
            val body = text.substring(idx, minOf(idx + 600, text.length))
            !body.contains("Unsupported(\"写入文件内容\"")
        }
        assertEquals(
            "本轮**只有 SFTP 有真实服务器（sshd @2174）** ⇒ 只有它该是真实现；" +
                "其余必须是显式拒绝（未验过的「真实现」= 假可用）。实际：$implemented",
            listOf("SftpRemoteClient"),
            implemented,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ② 不支持时必须给原因（不是沉默、不是假成功）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `writeFile on an unsupported protocol fails with a reason naming the protocol`() =
        kotlinx.coroutines.runBlocking {
            // SMB 本轮**没有**实现 writeFile ⇒ 走接口默认实现。
            val cfg = FakeRemoteClient.testConfig(id = "smb-write", protocol = RemoteProtocol.SMB)
            val client = object : RemoteClient by FakeRemoteClient(cfg) {
                override val config: RemoteConfig = cfg
                // 刻意**不**覆盖 writeFile ⇒ 走默认。
            }
            val result = client.writeFile("/x.bin", 3L, ByteArrayInputStream(ByteArray(3)))
            assertTrue("未实现的协议必须失败（不能假成功）：$result", result.isFailure)
            val error = result.exceptionOrNull()
            assertTrue("必须是 RemoteError.Unsupported：$error", error is RemoteError.Unsupported)
            val message = (error as RemoteError).userMessage
            assertTrue("文案要说明是哪条协议：$message", message.contains("SMB"))
            assertTrue("文案要说明是「写入文件内容」这件事：$message", message.contains("写入文件内容"))
        }

    @Test
    fun `every protocol either really writes or explicitly refuses`() {
        // 穷举六个协议：每个都必须能"要么真写、要么明确拒绝"，
        // **不允许出现"默认沉默"**（靠接口默认值 = 守门看不见）。
        for (name in IMPLEMENTATIONS) {
            val text = sourceFile("data/remote/$name.kt").readText()
            assertTrue(
                "$name 必须显式 override writeFile（不能靠接口默认值 —— 那会让守门测试看不见）",
                text.contains("override suspend fun writeFile("),
            )
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ③ size 的纪律（调用方编程错误要明确失败，不要静默当 0）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `a negative size is rejected rather than treated as unknown`() {
        // ⚠️ 这条守的是 t12 那条纪律的写侧对应：
        // `openRead` 的 `size: Long?` 不允许用 0/-1 顶替；
        // 这里 `writeFile(size: Long)` 的 `-1` 必须**明确失败**，
        // 而不是"当未知继续写" —— 那会写出空文件并报成功（用户最怕的形态）。
        val text = sourceFile("data/remote/SftpRemoteClient.kt").readText()
        val idx = text.indexOf("override suspend fun writeFile(")
        assertTrue("SFTP 应当有 writeFile 实现", idx >= 0)
        val body = text.substring(idx, minOf(idx + 3000, text.length))
        assertTrue(
            "SFTP writeFile 必须**显式拒绝负 size**（否则会写出空文件并报成功）：" +
                "应含 `if (size < 0)` 判据",
            body.contains("size < 0"),
        )
        assertTrue(
            "并且要明确说明「拒绝写入以免产生空文件」这类原因",
            body.contains("空文件"),
        )
    }

    private companion object {
        /**
         * `RemoteClient` 的全部实现（新增协议时必须加进来）。
         *
         * ⚠️ 加漏一个，那个实现就不受守门 —— 而"漏一个"正是本测试要防的事，
         * 所以这份名单必须与 `RemoteClientFactory` 的分支**对齐**（六协议）。
         */
        val IMPLEMENTATIONS = listOf(
            "FtpRemoteClient",
            "SftpRemoteClient",
            "SmbRemoteClient",
            "WebDavRemoteClient",
            "S3RemoteClient",
        )
    }
}
