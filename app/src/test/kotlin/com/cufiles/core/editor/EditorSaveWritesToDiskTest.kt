package com.cufiles.core.editor

import androidx.compose.ui.text.input.TextFieldValue
import com.cufiles.core.FileLocation
import com.cufiles.data.SaveOutcome

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 验收阻断 N5 的守门（0.1.27 t36）：「保存」必须真的写盘。
 *
 * ## N5 的实测与根因（供后人）
 *
 * 验收：按钮 `clickable=true enabled=true`，点中心 ⇒ md5 不变、零日志、零提示。
 * 根因**不在内核**：`ui/editor/EditorScreen` 在 `enableEdgeToEdge()` 下把顶栏画在 y∈[11,137]，
 * 而状态栏 inset=136 ⇒ 保存/返回/查找全部压在状态栏底下，Compose **收不到点击**。
 * ⇒ `controller.save()` 根本没被调用。内核这条链本身是通的（本文件 ①–④ 钉住）。
 *
 * 本文件钉两件事：
 * 1. **内核链路**：dirty + EDITABLE + 本地可写 ⇒ save 后文件字节真的变（真实临时文件，隔离目录）；
 * 2. **可观测性**：保存链每个出口都有日志（N5 最伤人的是"零日志"，没法判断卡在哪层）。
 *
 * ## 反例验证
 *
 * | 守门 | 改坏方式 | 结果 |
 * |---|---|---|
 * | ① | `LocalTextSaveTarget.save` 在 `Files.move` 前 `return Saved` | `file bytes change` 变红 |
 * | 日志 | 删掉 `save()` 入口的 `EditorLog.debug` | `every save exit is logged` 变红 |
 */
class EditorSaveWritesToDiskTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var drafts: EditorDraftStore
    private val log = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        drafts = EditorDraftStore(temp.newFolder("drafts"))
        EditorLog.setSinkForTest { _, line -> log += line }
    }

    @After
    fun tearDown() {
        EditorLog.setSinkForTest(null)
        scope.cancel()
    }

    private fun ref(file: File) = EditorDocumentRef(FileLocation.LocalPath.of(file.absolutePath), file.name)

    private fun opened(file: File, io: EditorDocumentIO = LocalEditorDocumentIO()): EditorController {
        val c = EditorController(io, drafts, scope)
        c.open(EditorOpenRequest(ref(file)))
        await { c.state.phase == EditorPhase.EDITABLE }
        return c
    }

    private fun await(pred: () -> Boolean) = runBlocking {
        withTimeout(5000) { while (!pred()) delay(5) }
    }

    /** 等 save 真正落地：`state.save` 回到 Idle/Failed（而不是只看 dirty —— dirty 在回包日志之前就清了）。 */
    private fun saveAndAwait(c: EditorController) {
        c.save()
        await { c.state.save is SaveState.Idle || c.state.save is SaveState.Failed }
    }

    // ═══════════════════════════════════════════════════════════════
    // ① 写 LOCAL\n ⇒ save ⇒ 读回 = LOCAL\n（字节一致）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `file bytes change after save on a real temp file`() {
        val f = temp.newFile("n5.txt").apply { writeText("ORIGINAL\n") }
        val before = f.readBytes()
        val c = opened(f)
        assertEquals("ORIGINAL\n", c.buffer!!.text)
        assertTrue("刚打开不该是脏的", !c.buffer!!.dirty)

        c.buffer!!.acceptIme(TextFieldValue("LOCAL\n"))
        assertTrue(c.buffer!!.dirty)
        saveAndAwait(c)

        assertArrayEquals("保存后文件必须等于缓冲正文", "LOCAL\n".toByteArray(), f.readBytes())
        assertFalse("保存后不该残留 .cufiles-tmp", temp.root.listFiles()!!.any { it.name.contains("cufiles-tmp") })
        assertFalse("保存后脏标记必须清", c.buffer!!.dirty)
        assertFalse("字节确实变了", before.contentEquals(f.readBytes()))
        assertTrue(log.any { it.contains("cufiles/editor/save done") && it.contains("dirtyAfter=false") })
    }

    // ═══════════════════════════════════════════════════════════════
    // ② 再改 ⇒ save ⇒ 读回变
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `second edit and save replaces the first saved bytes`() {
        val f = temp.newFile("n5b.txt").apply { writeText("a\n") }
        val c = opened(f)
        c.buffer!!.acceptIme(TextFieldValue("b\n")); saveAndAwait(c)
        assertEquals("b\n", f.readText())
        c.buffer!!.acceptIme(TextFieldValue("c\n")); saveAndAwait(c)
        assertEquals("c\n", f.readText())
        assertFalse(c.buffer!!.dirty)
    }

    // ═══════════════════════════════════════════════════════════════
    // ③ 保存期间继续打字 ⇒ 提交的是保存那一刻的版本，脏标记保留
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `typing during save keeps the later edit dirty`() {
        val f = temp.newFile("n5c.txt").apply { writeText("v1\n") }
        val gate = java.util.concurrent.CompletableFuture<Unit>()
        val real = LocalEditorDocumentIO()
        val slowIo = object : EditorDocumentIO by real {
            override suspend fun save(doc: LoadedDocument, text: String, expectedVersion: String?, encoding: EditorEncoding): SaveOutcome {
                gate.join()
                return real.save(doc, text, expectedVersion, encoding)
            }
        }
        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val c = EditorController(slowIo, drafts, scope2)
            c.open(EditorOpenRequest(ref(f)))
            await { c.state.phase == EditorPhase.EDITABLE }
            c.buffer!!.acceptIme(TextFieldValue("v2\n"))
            c.save()
            await { c.state.save is SaveState.Saving }
            c.buffer!!.acceptIme(TextFieldValue("v3\n"))   // 保存期间继续打字
            gate.complete(Unit)
            await { c.state.save is SaveState.Idle }
            assertEquals("落盘的必须是点保存那一刻的版本", "v2\n", f.readText())
            assertTrue("v3 仍应标为未保存", c.buffer!!.dirty)
            assertTrue(log.any { it.contains("save done") && it.contains("dirtyAfter=true") })
        } finally {
            scope2.cancel()
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ 只读目录 ⇒ save ⇒ Failed 带原因，草稿仍在
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `read only directory fails with a reason and keeps the draft`() {
        val dir = temp.newFolder("ro")
        val f = File(dir, "ro.txt").apply { writeText("keep\n") }
        val before = f.readBytes()
        val c = opened(f)
        c.buffer!!.acceptIme(TextFieldValue("changed\n"))
        // 把目录改成只读（root 下 chmod 拦不住写入 ⇒ 该环境下跳过，不假装验证过）
        val perms = Files.getPosixFilePermissions(dir.toPath())
        try {
            Files.setPosixFilePermissions(dir.toPath(), perms - PosixFilePermission.OWNER_WRITE - PosixFilePermission.GROUP_WRITE - PosixFilePermission.OTHERS_WRITE)
            c.save()
            await { c.state.save is SaveState.Failed || c.state.save is SaveState.Idle }
            val s = c.state.save
            if (s is SaveState.Failed) {
                assertTrue("失败必须带原因", s.reason.isNotBlank())
                assertTrue(s.draftKept)
                assertArrayEquals("原件不得改动", before, f.readBytes())
                assertTrue("失败时草稿必须落盘", drafts.has(ref(f)))
                assertEquals("changed\n", drafts.load(ref(f))!!.text)
                assertTrue(log.any { it.contains("cufiles/editor/save result") && it.contains("Failed") })
            } else {
                org.junit.Assume.assumeNoException("该环境以 root 运行（chmod 不拦写入），只读场景无法构造，跳过", java.io.IOException("root"))
            }
        } finally {
            Files.setPosixFilePermissions(dir.toPath(), perms)
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 可观测性：每个出口都有日志
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `every save exit is logged`() {
        val f = temp.newFile("log.txt").apply { writeText("x\n") }
        val c = opened(f)
        log.clear()

        // 未修改 ⇒ 不写盘，但**有日志**说明原因
        c.save()
        assertTrue(log.any { it.contains("cufiles/editor/save skip | reason=not-dirty") })

        // 修改 ⇒ 保存 ⇒ 入口 / 派发 / I/O 入口 / 结果 / 完成 五段齐全
        c.buffer!!.acceptIme(TextFieldValue("y\n"))
        log.clear()
        saveAndAwait(c)
        val joined = log.joinToString("\n")
        listOf(
            "cufiles/editor/save enter",
            "cufiles/editor/save dispatch",
            "cufiles/editor/io.save enter",
            "cufiles/editor/io.save outcome",
            "cufiles/editor/save result",
            "cufiles/editor/save done",
        ).forEach { marker -> assertTrue("缺日志：$marker\n$joined", joined.contains(marker)) }
        // 日志不泄露正文（只记长度/版本/路径）
        assertFalse("日志不得含正文", joined.contains("\ny") || joined.contains("\"y"))
    }

    @Test
    fun `save without a session is logged not silent`() {
        val c = EditorController(LocalEditorDocumentIO(), drafts, scope)
        log.clear()
        c.save()
        assertTrue(log.any { it.contains("reason=no-session") })
    }
}
