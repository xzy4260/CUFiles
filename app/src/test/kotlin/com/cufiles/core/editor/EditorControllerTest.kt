package com.cufiles.core.editor

import androidx.compose.ui.text.input.TextFieldValue
import com.cufiles.core.FileLocation
import com.cufiles.data.SaveOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset

/**
 * [EditorController] + [EditorDraftStore]（0.1.27 t21）。
 *
 * ## 钉住的时序判据（用户原话）
 *
 * | 原话 | 用例 |
 * |---|---|
 * | 「后台结果必须匹配文档 ID 和版本」 | `a stale save result from document A never marks B as saved` |
 * | 「保存期间又继续打字，只能把实际提交的那个版本标成已保存」 | `typing during an in flight save stays dirty` |
 * | 「外部修改要提示冲突」+「保留原件与草稿」 | `conflict keeps the buffer and the draft` |
 * | 「旋转、界面重建不丢未保存内容」「按文档与会话隔离，保存/放弃后清理」 | `draft is isolated per document and cleared after save` |
 * | 「部分预览严禁覆盖」 | `partial preview never saves` |
 *
 * ## 反例验证记录
 *
 * | 守门 | 改坏方式 | 结果 |
 * |---|---|---|
 * | 旧回包丢弃 | `isCurrent()` 恒 `true` | `a stale save result ...` 变红 |
 * | 草稿清理 | 保存成功后不 `clear` | `... cleared after save` 变红 |
 */
class EditorControllerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var drafts: EditorDraftStore
    private lateinit var draftsDir: File

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        draftsDir = temp.newFolder("drafts")
        drafts = EditorDraftStore(draftsDir)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun ref(file: File) = EditorDocumentRef(FileLocation.LocalPath.of(file.absolutePath), file.name)

    /** 真 IO + Unconfined：`open()` 同步跑完。 */
    private fun controller(io: EditorDocumentIO = LocalEditorDocumentIO()) = EditorController(io, drafts, scope)

    private fun awaitState(c: EditorController, pred: (EditorUiState) -> Boolean) = runBlocking {
        withTimeout(5000) { while (!pred(c.state)) delay(5) }
    }

    /**
     * `open()` 内部用 `withContext(Dispatchers.IO)` 做真 I/O ⇒ 即使 scope 是 Unconfined，
     * 也会在后台线程恢复。**每个 open 后必须等它离开 LOADING**（根因 A：测试没等异步）。
     */
    private fun EditorController.opened(request: EditorOpenRequest) {
        open(request)
        awaitState(this) { it.phase != EditorPhase.LOADING && it.phase != EditorPhase.IDLE }
    }

    @Test
    fun `format alone dirties the document and survives draft restoration`() {
        val file = temp.newFile("encoding.txt").apply { writeText("中文\nabc") }
        val request = EditorOpenRequest(ref(file))
        val c = controller().apply { opened(request) }
        val utf16 = EditorFormat(Charsets.UTF_16LE, com.cufiles.core.LineEndingStyle.Crlf, true)
        c.changeFormat(utf16)
        assertTrue(c.buffer!!.dirty)
        c.persistDraftNow()
        assertEquals("中文\nabc", file.readText())
        val restored = controller().apply { opened(request) }
        assertEquals(utf16, restored.state.format)
        restored.save()
        awaitState(restored) { it.save is SaveState.Idle }
        val expected = byteArrayOf(-1, -2) + "中文\r\nabc".toByteArray(Charsets.UTF_16LE)
        assertArrayEquals(expected, file.readBytes())
        assertArrayEquals(expected, restored.state.doc!!.rawBytes)
        assertFalse(restored.buffer!!.dirty)
        assertFalse(drafts.has(ref(file)))
    }

    @Test
    fun `second save can restore the original text without stale unchanged skip`() {
        val file = temp.newFile("baseline.txt").apply { writeText("a\rb") }
        val c = controller().apply { opened(EditorOpenRequest(ref(file))) }
        for (text in listOf("aaa\nb", "a\nb")) {
            c.buffer!!.replaceText(text)
            c.save()
            awaitState(c) { it.save is SaveState.Idle }
            assertEquals(text.replace('\n', '\r'), file.readText())
            assertEquals(file.readText(), c.state.doc!!.text)
        }
    }

    @Test
    fun `unrepresentable output leaves file and dirty format intact`() {
        val file = temp.newFile("strict.txt").apply { writeText("你好") }
        val c = controller().apply { opened(EditorOpenRequest(ref(file))) }
        val old = c.state.format!!
        c.changeFormat(old.copy(charset = Charsets.US_ASCII))
        c.save()
        awaitState(c) { it.save is SaveState.Failed }
        assertEquals("你好", file.readText())
        assertTrue(c.buffer!!.dirty)
        c.changeFormat(old)
        assertFalse(c.buffer!!.dirty)
    }

    @Test
    fun `open loads text and is clean`() {
        val f = temp.newFile("a.txt").apply { writeText("hello") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(f)))
        assertEquals(EditorPhase.EDITABLE, c.state.phase)
        assertEquals("hello", c.buffer!!.text)
        assertFalse(c.buffer!!.dirty)
        assertTrue(c.canClose)
    }

    @Test
    fun `open fails cleanly for a missing file`() {
        val c = controller()
        c.opened(EditorOpenRequest(ref(File(temp.root, "nope.txt"))))
        assertEquals(EditorPhase.FAILED, c.state.phase)
        assertNull(c.buffer)
    }

    @Test
    fun `save succeeds and clears dirty`() {
        val f = temp.newFile("a.txt").apply { writeText("hello") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(f)))
        c.buffer!!.acceptIme(TextFieldValue("hello world"))
        assertTrue(c.requestClose().not())
        c.save()
        awaitState(c) { it.save is SaveState.Idle && it.phase == EditorPhase.EDITABLE }
        assertFalse(c.buffer!!.dirty)
        assertEquals("hello world", f.readText())
    }

    @Test
    fun `typing during an in flight save stays dirty`() {
        val f = temp.newFile("a.txt").apply { writeText("v1") }
        val gate = java.util.concurrent.CompletableFuture<Unit>()
        val io = object : EditorDocumentIO by LocalEditorDocumentIO() {
            override suspend fun save(doc: LoadedDocument, text: String, expectedVersion: String?, encoding: EditorEncoding): SaveOutcome {
                gate.join()
                return SaveOutcome.Saved(newVersion = "x", atomic = true)
            }
        }
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val c = EditorController(io, drafts, scope2)
            c.opened(EditorOpenRequest(ref(f)))
            val b = c.buffer!!
            b.acceptIme(TextFieldValue("v2"))
            c.save()
            b.acceptIme(TextFieldValue("v3"))
            gate.complete(Unit)
            awaitState(c) { it.save is SaveState.Idle }
            assertTrue("rev=v3 不能被 v2 的回包标成已保存", b.dirty)
            assertEquals(1L, b.savedRevision)
            assertEquals("v3", b.text)
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun `a stale save result from document A never marks B as saved`() {
        val a = temp.newFile("a.txt").apply { writeText("A") }
        val b = temp.newFile("b.txt").apply { writeText("B") }
        val gate = java.util.concurrent.CompletableFuture<Unit>()
        val real = LocalEditorDocumentIO()
        val io = object : EditorDocumentIO by real {
            override suspend fun save(doc: LoadedDocument, text: String, expectedVersion: String?, encoding: EditorEncoding): SaveOutcome {
                gate.join()
                return SaveOutcome.Saved(newVersion = "late", atomic = true)
            }
        }
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val c = EditorController(io, drafts, scope2)
            c.opened(EditorOpenRequest(ref(a)))
            c.buffer!!.acceptIme(TextFieldValue("A2"))
            c.save()
            // 不等 A 的回包，直接打开 B 并修改
            c.opened(EditorOpenRequest(ref(b)))
            awaitState(c) { it.phase == EditorPhase.EDITABLE && it.doc?.ref == ref(b) }
            c.buffer!!.acceptIme(TextFieldValue("B2"))
            gate.complete(Unit)     // A 的迟到回包到达
            Thread.sleep(100)
            assertTrue("B 的修改不能被 A 的回包清掉", c.buffer!!.dirty)
            assertEquals("B", b.readText())
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun `conflict keeps the buffer and the draft`() {
        val f = temp.newFile("a.txt").apply { writeText("base") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(f)))
        c.buffer!!.acceptIme(TextFieldValue("mine"))
        f.writeText("theirs")
        c.save()
        awaitState(c) { it.save is SaveState.Conflict }
        assertEquals("mine", c.buffer!!.text)
        assertEquals("theirs", f.readText())
        assertTrue("冲突时草稿必须落盘", drafts.has(ref(f)))
        assertEquals("mine", drafts.load(ref(f))!!.text)

        // 重新加载（丢弃我的修改）
        c.resolveConflict(ConflictChoice.RELOAD_DISCARD_MINE)
        awaitState(c) { it.save is SaveState.Idle && c.buffer?.text == "theirs" }
        assertFalse(c.buffer!!.dirty)
        assertFalse("放弃后草稿必须清理", drafts.has(ref(f)))
    }

    @Test
    fun `legacy charset asks for a choice then previews with the chosen one`() {
        val f = temp.newFile("gb.txt")
        val gb = Charset.forName("GB18030")
        f.writeBytes("旧编码正文".toByteArray(gb))
        val c = controller()
        c.opened(EditorOpenRequest(ref(f)))
        assertEquals(EditorPhase.NEEDS_CHARSET, c.state.phase)
        assertEquals("", c.buffer!!.text)
        c.save()
        assertTrue("待手选编码不得保存", c.state.save is SaveState.Failed)
        c.reinterpret(gb)
        awaitState(c) { it.phase == EditorPhase.EDITABLE }
        assertEquals("旧编码正文", c.buffer!!.text)
        assertFalse(c.buffer!!.dirty)
        assertArrayEquals("旧编码正文".toByteArray(gb), f.readBytes())
    }

    @Test
    fun `open with a suggested charset previews directly`() {
        val f = temp.newFile("gb.txt")
        val gb = Charset.forName("GB18030")
        f.writeBytes("手选".toByteArray(gb))
        val c = controller()
        c.opened(EditorOpenRequest(ref(f), suggestedCharset = gb))
        assertEquals(EditorPhase.EDITABLE, c.state.phase)
        assertEquals("手选", c.buffer!!.text)
    }

    @Test
    fun `failed save keeps the draft and the original`() {
        val f = temp.newFile("gbk.txt")
        val gb = Charset.forName("GBK")
        f.writeBytes("中文".toByteArray(gb))
        val io = LocalEditorDocumentIO()
        val c = EditorController(io, drafts, scope)
        c.opened(EditorOpenRequest(ref(f), suggestedCharset = gb))
        val before = f.readBytes()
        c.buffer!!.acceptIme(TextFieldValue("中文 😀"))
        c.save()
        awaitState(c) { it.save is SaveState.Failed }
        assertArrayEquals(before, f.readBytes())
        assertEquals("中文 😀", c.buffer!!.text)
        assertTrue(drafts.has(ref(f)))
    }

    @Test
    fun `partial preview never saves`() {
        val f = temp.newFile("big.txt").apply { writeText("x".repeat(1000)) }
        val io = LocalEditorDocumentIO(limits = EditorLimits(16, 64, 256))
        val c = EditorController(io, drafts, scope)
        c.opened(EditorOpenRequest(ref(f)))
        assertEquals(EditorPhase.PARTIAL_PREVIEW, c.state.phase)
        c.buffer!!.acceptIme(TextFieldValue("truncated"))
        c.save()
        assertTrue(c.state.save is SaveState.Failed)
        assertEquals("x".repeat(1000), f.readText())
    }

    @Test
    fun `draft is restored on reopen and isolated per document`() {
        val a = temp.newFile("a.txt").apply { writeText("disk") }
        val b = temp.newFile("b.txt").apply { writeText("other") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(a)))
        c.buffer!!.acceptIme(TextFieldValue("unsaved edit"))
        c.confirmCloseKeepDraft()
        assertTrue(drafts.has(ref(a)))
        assertFalse("另一个文档不该有草稿", drafts.has(ref(b)))

        // 旋转/重建：新控制器实例恢复同一份草稿
        val c2 = controller()
        c2.opened(EditorOpenRequest(ref(a)))
        assertEquals(EditorNotice.DRAFT_RESTORED, c2.state.notice)
        assertEquals("unsaved edit", c2.buffer!!.text)
        assertTrue(c2.buffer!!.dirty)
        // 磁盘正文没有变
        assertEquals("disk", a.readText())
    }

    @Test
    fun `draft is cleared after save or discard`() {
        val a = temp.newFile("a.txt").apply { writeText("disk") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(a)))
        c.buffer!!.acceptIme(TextFieldValue("saved now"))
        c.persistDraftNow()
        assertTrue(drafts.has(ref(a)))
        c.save()
        awaitState(c) { it.save is SaveState.Idle }
        assertFalse("保存后草稿必须清理", drafts.has(ref(a)))

        c.buffer!!.acceptIme(TextFieldValue("discard me"))
        c.confirmCloseDiscard()
        assertFalse(drafts.has(ref(a)))
        assertNull(c.buffer)
    }

    @Test
    fun `draft survives a controller restart with non-utf8 text`() {
        val a = temp.newFile("a.txt").apply { writeText("x") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(a)))
        c.buffer!!.acceptIme(TextFieldValue("emoji 😀 中文"))
        c.confirmCloseKeepDraft()
        val d = drafts.load(ref(a))
        assertNotNull(d)
        assertEquals("emoji 😀 中文", d!!.text)
    }

    @Test
    fun `reinterpret does not dirty the buffer and does not write`() {
        val f = temp.newFile("big5.txt")
        val big5 = Charset.forName("Big5")
        f.writeBytes("繁體".toByteArray(big5))
        val io = LocalEditorDocumentIO()
        val c = EditorController(io, drafts, scope)
        c.opened(EditorOpenRequest(ref(f)))
        val before = f.readBytes()
        c.reinterpret(big5)
        awaitState(c) { it.doc?.text == "繁體" }
        assertFalse("重新解释不是修改", c.buffer!!.dirty)
        assertArrayEquals("重新解释不写盘", before, f.readBytes())
        assertEquals(0, io.stats.stagedWrites)
    }

    @Test
    fun `saveAs converts encoding without touching the original`() {
        val src = temp.newFile("src.txt").apply { writeText("plain") }
        val dst = File(temp.root, "dst-utf16.txt")
        val io = LocalEditorDocumentIO()
        val c = EditorController(io, drafts, scope)
        c.opened(EditorOpenRequest(ref(src)))
        c.buffer!!.acceptIme(TextFieldValue("另存"))
        c.saveAs(EditorSaveTarget(ref(dst)), EditorEncoding(Charsets.UTF_16LE, withBom = true))
        awaitState(c) { it.save !is SaveState.Saving }
        val bytes = dst.readBytes()
        assertEquals(0xFF, bytes[0].toInt() and 0xFF)
        assertEquals("另存", String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE))
        assertEquals("plain", src.readText())
        assertTrue("另存为不清当前文档的脏标记", c.buffer!!.dirty)
    }

    @Test
    fun `mixed line endings raise a notice on open`() {
        val f = temp.newFile("m.txt").apply { writeText("a\r\nb\n") }
        val c = controller()
        c.opened(EditorOpenRequest(ref(f)))
        assertEquals(EditorNotice.MIXED_LINE_ENDINGS, c.state.notice)
    }

    @Test
    fun `draft store ignores corrupted files`() {
        val a = temp.newFile("a.txt")
        drafts.save(ref(a), Charsets.UTF_8, false, 1, "ok")
        val f = draftsDir.listFiles()!!.first()
        f.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(drafts.load(ref(a)))
    }

    @Test fun `damaged UTF8 draft does not replace the original with substitution characters`() {
        val ref = ref(temp.newFile())
        assertTrue(drafts.save(ref, Charsets.UTF_8, false, 1, "ok"))
        val file = draftsDir.listFiles()!!.single()
        file.writeBytes(file.readBytes().apply { this[lastIndex] = 0xc2.toByte() })
        assertNull(drafts.load(ref))
    }

    @Test fun `save as retains the chosen line endings`() {
        val src = temp.newFile().apply { writeText("line\r\nend") }
        val dst = temp.newFile()
        val c = controller().apply { opened(EditorOpenRequest(ref(src))) }
        c.saveAs(EditorSaveTarget(ref(dst)), EditorEncoding(Charsets.UTF_8, false))
        awaitState(c) { it.save !is SaveState.Saving }
        assertArrayEquals(src.readBytes(), dst.readBytes())
    }

    @Test fun `save as never writes an undecoded empty placeholder`() {
        val src = temp.newFile().apply { writeBytes(byteArrayOf(-1)) }
        val dst = temp.newFile().apply { writeText("preserve") }
        val c = controller().apply { opened(EditorOpenRequest(ref(src))) }
        assertEquals(EditorPhase.NEEDS_CHARSET, c.state.phase)
        c.saveAs(EditorSaveTarget(ref(dst)), EditorEncoding(Charsets.UTF_8, false))
        assertTrue(c.state.save is SaveState.Failed)
        assertEquals("preserve", dst.readText())
    }

    @Test fun `reload result cannot discard later typing`() = runBlocking {
        val src = temp.newFile().apply { writeText("old") }
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val real = LocalEditorDocumentIO()
        val c = controller(object : EditorDocumentIO by real {
            override suspend fun reload(doc: LoadedDocument): Result<LoadedDocument> {
                gate.await()
                return Result.success(doc.copy(text = "other"))
            }
        }).apply { opened(EditorOpenRequest(ref(src))) }
        c.reload()
        c.buffer!!.acceptIme(TextFieldValue("my newer edit"))
        gate.complete(Unit)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList().forEach { it.join() }
        assertEquals("my newer edit", c.buffer!!.text)
        assertTrue(c.buffer!!.dirty)
    }

    @Test fun `remote without a writer stays read only even after choosing an encoding`() {
        val ref = EditorDocumentRef(FileLocation.RemotePath(com.cufiles.core.GrantMethod.NATIVE, "/test", "readonly"), "test")
        RemoteEditorIORegistry.registerReader("readonly") { _, _ -> Result.success(RemoteReadResult(byteArrayOf(65), false)) }
        try {
            val c = controller().apply { opened(EditorOpenRequest(ref)) }
            assertEquals(EditorPhase.READ_ONLY, c.state.phase)
            c.reinterpret(Charsets.US_ASCII)
            awaitState(c) { it.doc?.charset == Charsets.US_ASCII }
            assertEquals(EditorPhase.READ_ONLY, c.state.phase)
        } finally { RemoteEditorIORegistry.unregisterReader("readonly") }
    }
}
