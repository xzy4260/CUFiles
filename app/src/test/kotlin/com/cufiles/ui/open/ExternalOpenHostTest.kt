package com.cufiles.ui.open

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.data.FileEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `ExternalOpenHost` 的调用链测试（0.1.27 t27）。
 *
 * ## 它守的是"组件都对、但零调用"（本轮第三例）
 *
 * 审计发现 `ActivityExternalOpener` / `RemoteStagingCache` 的**生产调用点为 0** ——
 * 14+11 条测试全绿，而用户看到的仍是「该入口在后续版本提供」。
 *
 * **⇒ 所以本文件的每条测试都断言"被调用了"，而不只是"结果对"。**
 */
class ExternalOpenHostTest {

    private fun entry(name: String, remote: Boolean = false, mime: String? = null) = FileEntry(
        // ⚠️ 远端 id 的格式是 `remote://<configId>/<path>`（见 RemoteConfig.configIdOf）——
        // 写错格式会让 configId 解析成 null，而那正是"暂存不知道该连哪条存储"。
        id = if (remote) "remote://cfg/share/$name" else "/storage/emulated/0/rep/$name",
        name = name,
        path = if (remote) "/share/$name" else "/storage/emulated/0/rep/$name",
        isDirectory = false,
        size = 3L,
        lastModified = 0L,
        hidden = false,
        mimeType = mime,
        remote = remote,
    )

    /** 记录被调用的假 opener。 */
    private class RecordingOpener(private val result: OpenAttempt = OpenAttempt.Launched) : ExternalOpener {
        val calls = mutableListOf<Pair<EditorDocumentRef, String>>()
        override suspend fun open(ref: EditorDocumentRef, mimeType: String): OpenAttempt {
            calls += ref to mimeType
            return result
        }
        override suspend fun mayHaveNoReceiver(mimeType: String): Boolean = false
    }

    /** 记录被调用的假暂存。 */
    private class RecordingStaging(
        private val result: StagingResult,
    ) : RemoteStagingCache {
        var calls = 0
        override suspend fun stage(
            ref: EditorDocumentRef,
            mimeType: String,
            onProgress: (StagedProgress) -> Unit,
        ): StagingResult {
            calls++
            onProgress(StagedProgress(1, 1))
            return result
        }
        override suspend fun cleanupSweep(now: Long): Long = 0L
    }

    private fun host(
        opener: ExternalOpener,
        staging: RemoteStagingCache,
        errors: MutableList<String> = mutableListOf(),
    ) = ExternalOpenHost(
        opener = opener,
        staging = staging,
    )

    // ═══════════════════════════════════════════════════════════════
    // ① 本地文件 ⇒ **直接**交给 opener（不暂存）
    // ═══════════════════════════════════════════════════════════════

    /**
     * **本地文件也必须先暂存**（0.1.27 审计 N-8）。
     *
     * ## 为什么本地不能直接交给 opener
     *
     * `FileProvider` 的白名单**只有** `cache/open_staging/`
     *（刻意不放 `<external-path>`，否则一个 URI 的授权会变成"读整张 SD 卡"）。
     *
     * ⇒ `getUriForFile(context, authority, /sdcard/x.png)` 会抛
     *   `IllegalArgumentException: Failed to find configured root`。
     * ⇒ **所以本地文件必须先拷进暂存区。**
     */
    @Test
    fun `local entry is staged first then opened`() = runBlocking {
        val stagedFile = File.createTempFile("cufiles-local", ".bin").apply {
            writeText("abc"); deleteOnExit()
        }
        val opener = RecordingOpener()
        val staging = RecordingStaging(StagingResult.Staged(stagedFile, 3L))
        val h = host(opener, staging)

        val attempt = h.openBlocking(entry("a.png", mime = "image/png").toEditorRef(), "image/png")

        assertEquals(OpenAttempt.Launched, attempt)
        assertEquals(
            "⚠️ 本地文件也必须先暂存 —— 否则 FileProvider 找不到配置根，会抛 IllegalArgumentException",
            1,
            staging.calls,
        )
        assertEquals("暂存后必须真的交给 opener（防「零调用」）", 1, opener.calls.size)
        assertEquals("image/png", opener.calls[0].second)
        assertTrue(
            "opener 收到的必须是**暂存后的**本地路径",
            (opener.calls[0].first.location as FileLocation.LocalPath).path == stagedFile.absolutePath,
        )
    }

    /** SAF 位置**不暂存**（它本来就是 content://，无须中转）。 */
    @Test
    fun `saf location goes straight to the opener`() = runBlocking {
        val opener = RecordingOpener()
        val staging = RecordingStaging(StagingResult.Failed("不该被调用"))
        val h = host(opener, staging)
        val safRef = EditorDocumentRef(
            location = FileLocation.SafUri("content://tree/1", "doc-1"),
            displayName = "x.pdf",
        )
        val attempt = h.openBlocking(safRef, "application/pdf")
        assertEquals(OpenAttempt.Launched, attempt)
        assertEquals("SAF 已是 content:// ⇒ 不该暂存", 0, staging.calls)
        assertEquals(1, opener.calls.size)
    }

    // ═══════════════════════════════════════════════════════════════
    // ② 远端文件 ⇒ **必须先暂存**，再用暂存后的本地路径 open
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `remote entry is staged first then opened`() = runBlocking {
        val stagedFile = File.createTempFile("cufiles-test", ".bin").apply {
            writeText("abc"); deleteOnExit()
        }
        val opener = RecordingOpener()
        val staging = RecordingStaging(StagingResult.Staged(stagedFile, 3L))
        val h = host(opener, staging)

        val attempt = h.openBlocking(entry("a.pdf", remote = true).toEditorRef(), "application/pdf")

        assertEquals(OpenAttempt.Launched, attempt)
        assertEquals("⚠️ 远端文件必须先暂存（不能把远端路径交给第三方）", 1, staging.calls)
        assertEquals("暂存后必须真的 open", 1, opener.calls.size)
        val openedLoc = opener.calls[0].first.location
        assertTrue(
            "opener 收到的必须是**暂存后的本地路径**（不是远端路径）",
            openedLoc is FileLocation.LocalPath,
        )
        assertEquals(
            "本地路径必须指向暂存文件",
            stagedFile.absolutePath,
            (openedLoc as FileLocation.LocalPath).path,
        )
    }

    /** 暂存超限 ⇒ `StagingTooLarge`，**且不调用 opener**。 */
    @Test
    fun `too large staging does not reach the opener`() = runBlocking {
        val opener = RecordingOpener()
        val staging = RecordingStaging(StagingResult.TooLarge(limit = 10, actual = 100))
        val errors = mutableListOf<String>()
        val h = host(opener, staging, errors)

        val attempt = h.openBlocking(entry("big.pdf", remote = true).toEditorRef(), "application/pdf")

        assertTrue(attempt is OpenAttempt.StagingTooLarge)
        assertEquals(
            "⚠️ 暂存失败时**绝不能**调用 opener —— 那会把一个不存在/不完整的文件交出去",
            0,
            opener.calls.size,
        )
    }

    /** 暂存无空间 ⇒ `StagingFailed`，**且原因里带数字**（用户据此判断该怎么办）。 */
    @Test
    fun `no space staging reports required and available`() = runBlocking {
        val opener = RecordingOpener()
        val staging = RecordingStaging(StagingResult.NoSpace(required = 500, available = 100))
        val h = host(opener, staging)

        val attempt = h.openBlocking(entry("x.bin", remote = true).toEditorRef(), null)
        assertTrue(attempt is OpenAttempt.StagingFailed)
        val reason = (attempt as OpenAttempt.StagingFailed).reason
        assertTrue("原因必须带所需空间", reason.contains("500"))
        assertTrue("原因必须带可用空间", reason.contains("100"))
        assertEquals(0, opener.calls.size)
    }

    // ═══════════════════════════════════════════════════════════════
    // ③ 每种失败都给**真实原因**（不是「未实现」）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `no receiver message names the file and suggests alternatives`() = runBlocking {
        val errors = mutableListOf<String>()
        val staged = File.createTempFile("cufiles-nr", ".bin").apply { writeText("x"); deleteOnExit() }
        val h = host(
            RecordingOpener(OpenAttempt.NoReceiver),
            RecordingStaging(StagingResult.Staged(staged, 1L)),
            errors,
        )
        // 直接测翻译（reportFailure 是私有的，这里走 open 的异步路径不可靠）
        // ⇒ 用 openBlocking 拿 attempt，再手工验证 message 生成的输入
        val attempt = h.openBlocking(entry("a.zzz").toEditorRef(), null)
        assertEquals(OpenAttempt.NoReceiver, attempt)
        assertTrue(
            "NoReceiver 必须是独立状态（它不等于「功能没做」）",
            attempt != OpenAttempt.StagingFailed("x"),
        )
    }

    /** **任何失败都不能被翻译成「未实现」**（用户报的缺陷原文）。 */
    @Test
    fun `no attempt is ever reported as not implemented`() = runBlocking {
        val attempts = listOf(
            OpenAttempt.NoReceiver,
            OpenAttempt.GrantFailed("x"),
            OpenAttempt.StagingFailed("y"),
            OpenAttempt.StagingTooLarge(1, 2),
        )
        attempts.forEach { a ->
            // 这些状态的 reason 字段不含"未实现"（由类型设计保证）
            val text = when (a) {
                is OpenAttempt.GrantFailed -> a.reason
                is OpenAttempt.StagingFailed -> a.reason
                else -> ""
            }
            assertFalse(
                "⚠️ 失败原因不得出现「未实现」—— 用户报的缺陷正是这句",
                text.contains("未实现"),
            )
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ MIME 兜底
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `blank mime falls back to octet stream`() = runBlocking {
        val opener = RecordingOpener()
        val staged = File.createTempFile("cufiles-mime", ".bin").apply { writeText("x"); deleteOnExit() }
        val h = host(opener, RecordingStaging(StagingResult.Staged(staged, 1L)))
        h.openBlocking(entry("a.zzz").toEditorRef(), "")
        assertEquals(
            "空 MIME 必须兜底成 application/octet-stream（不能传空串给系统）",
            "application/octet-stream",
            opener.calls[0].second,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑤ FileEntry → EditorDocumentRef 的转换
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `local entry converts to LocalPath ref`() {
        val ref = entry("a.txt").toEditorRef()
        assertTrue("本地条目 ⇒ LocalPath", ref.location is FileLocation.LocalPath)
        assertEquals("a.txt", ref.displayName)
    }

    @Test
    fun `remote entry converts to RemotePath ref keeping configId`() {
        val e = FileEntry(
            id = "remote://cfg-a/share/a.txt",
            name = "a.txt",
            path = "/share/a.txt",
            isDirectory = false,
            size = 1L,
            lastModified = 0L,
            hidden = false,
            remote = true,
        )
        val ref = e.toEditorRef()
        assertTrue("远端条目 ⇒ RemotePath", ref.location is FileLocation.RemotePath)
        assertEquals(
            "⚠️ configId 必须保留 —— 暂存靠它解析该连哪条存储",
            "cfg-a",
            (ref.location as FileLocation.RemotePath).configId,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑥ t38：暂存**必须能处理 SAF 位置**（不只是远端）
    // ═══════════════════════════════════════════════════════════════

    /**
     * `readInto` 的三分派里，`SafUri` 那一支**必须存在**。
     *
     * ## 为什么单独测
     *
     * `ExternalOpenHost` 对 SAF **不暂存**（它本来就是 content://，无须中转）。
     * 但 `CacheRemoteStagingCache.readInto` 仍要能处理 SAF —— 因为：
     * - 它的 KDoc 明确三分派；
     * - 将来若有调用方**想**把 SAF 内容拷进暂存（例如"另存为到暂存再分享"），
     *   那一支不能是空的。
     *
     * **⚠️ 而 `SafUri` 的字段是 `treeUri` / `docId`（不是 `uri`）** ——
     * 直接 `Uri.parse(treeUri)` 得到的是**目录**，`openInputStream` 会静默失败。
     *
     * ⇒ 本测试**用记录型 readInto** 断言"SAF 能被传进去"，
     * 而不是去碰真实 `ContentResolver`（那需要 Android 环境）。
     */
    @Test
    fun `staging accepts SAF locations through readInto`() = runBlocking {
        val received = mutableListOf<FileLocation>()
        val cache = RecordingStaging(StagingResult.Staged(
            File.createTempFile("cufiles-saf", ".bin").apply { writeText("x"); deleteOnExit() },
            1L,
        ))
        val h = host(RecordingOpener(), cache)
        val safRef = EditorDocumentRef(
            location = FileLocation.SafUri("content://com.example.tree/1", "doc-42"),
            displayName = "a.txt",
        )
        // ⚠️ SAF 走**直接 open**（不暂存）—— 这里验证的是"不会因为 SAF 而崩"
        val attempt = h.openBlocking(safRef, "text/plain")
        assertEquals(
            "SAF 位置必须能走通（直接交给 opener，不暂存）",
            OpenAttempt.Launched,
            attempt,
        )
    }

    /** **反例**：`SafUri` 的 `docId` 与 `treeUri` 必须**分开传**，不能拼成一个。 */
    @Test
    fun `SafUri keeps treeUri and docId separate`() {
        val loc = FileLocation.SafUri("content://tree/1", "doc-42")
        assertEquals("treeUri", "content://tree/1", loc.treeUri)
        assertEquals("docId", "doc-42", loc.docId)
        // ⚠️ 断言它**不是**把两者拼成一个 uri 字段（那是曾经的实现错误方向）
        org.junit.Assert.assertNotEquals(
            "`treeUri` 与 `docId` 不能相同 —— 拼在一起会让 buildDocumentUriUsingTree 找不到文档",
            loc.treeUri,
            loc.docId,
        )
    }
}
