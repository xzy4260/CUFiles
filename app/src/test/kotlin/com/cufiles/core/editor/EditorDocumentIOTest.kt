package com.cufiles.core.editor

import com.cufiles.core.FileLocation
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.TextEncoding
import com.cufiles.data.SaveOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files

/**
 * [LocalEditorDocumentIO] 的字节级验证（0.1.27 t21）。
 *
 * ## 纪律
 *
 * 破坏性写入只在 [TemporaryFolder]（系统临时目录 + 随机名）里，**绝不触碰用户真实文件**。
 *
 * ## 用户原话（逐条对应）
 *
 * > *「对固定样本做字节级验证」* ⇒ 每个 `round trip ... byte identical` 用例都断言
 *   「打开→不改→保存」后 **文件字节与打开前完全相同**，且 `stats.stagedWrites == 0`。
 * > *「混合换行不能一次保存就无提示全量规范化」* ⇒ `mixed line endings are written back verbatim`。
 * > *「只展示了部分内容时必须明确标"部分预览"，严禁允许用截断文本覆盖原文件」*
 *   ⇒ `partial preview refuses to overwrite`。
 * > *「超长单行也测试」* ⇒ `a single very long line is a partial preview, not a crash`。
 *
 * ## 反例验证记录
 *
 * | 守门 | 改坏方式 | 结果 |
 * |---|---|---|
 * | 未改内容不重写 | `save()` 去掉 `text == doc.text` 短路 | 所有 `byte identical` 用例变红（`stagedWrites == 0` 失败）|
 * | 部分预览禁止覆盖 | `save()` 去掉 `!doc.rawBytesLoaded` 判据 | `partial preview refuses to overwrite` 变红 |
 * | 严格编码 | `writeTextToStaging` 用 `REPLACE` | `unrepresentable char fails instead of writing a question mark` 变红 |
 */
class EditorDocumentIOTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun ref(file: File) = EditorDocumentRef(FileLocation.LocalPath.of(file.absolutePath), file.name)

    private fun io(limits: EditorLimits = EditorLimits.DEFAULT) = LocalEditorDocumentIO(limits = limits)

    // ═══════════════════════════════════════════════════════════════
    // 字节级往返
    // ═══════════════════════════════════════════════════════════════

    private suspend fun roundTripBytes(original: ByteArray, limits: EditorLimits = EditorLimits.DEFAULT): Pair<ByteArray, LocalEditorDocumentIO> {
        val file = temp.newFile("sample.txt").apply { writeBytes(original) }
        val io = io(limits)
        val doc = io.load(ref(file), null).getOrThrow()
        val outcome = io.save(doc, doc.text, doc.version, EditorEncoding(doc.charset, doc.keepsBom))
        assertTrue("保存应成功：$outcome", outcome is SaveOutcome.Saved)
        return file.readBytes() to io
    }

    private suspend fun assertRoundTrip(original: ByteArray) {
        val (after, io) = roundTripBytes(original)
        assertArrayEquals("打开→不改→保存 必须字节级相同", original, after)
        assertEquals("未改内容不得重写", 0, io.stats.stagedWrites)
    }

    @Test
    fun `utf8 with bom round trip is byte identical`() = runBlocking {
        val text = "你好，世界\nsecond line\n"
        assertRoundTrip(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `utf8 without bom round trip is byte identical`() = runBlocking {
        assertRoundTrip("plain ascii + 中文\nno bom\n".toByteArray(Charsets.UTF_8))
    }

    @Test
    fun `utf16 le with bom round trip is byte identical`() = runBlocking {
        val text = "UTF-16 内容\r\nwith crlf"
        assertRoundTrip(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE))
    }

    @Test
    fun `utf16 be with bom round trip is byte identical`() = runBlocking {
        val text = "big endian 文本"
        assertRoundTrip(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE))
    }

    @Test
    fun `utf32 le bom is detected before utf16`() = runBlocking {
        val text = "三十二位"
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00) + text.toByteArray(Charsets.UTF_32LE)
        val file = temp.newFile("u32.txt").apply { writeBytes(bytes) }
        val doc = io().load(ref(file), null).getOrThrow()
        assertEquals("UTF-32LE", doc.charset.name())
        assertEquals(text, doc.text)
        assertRoundTrip(bytes)
    }

    @Test
    fun `gb18030 bytes decode and round trip byte identical`() = runBlocking {
        val gb: Charset = Charset.forName("GB18030")
        val text = "简体中文与 emoji 不能存的字符"
        val bytes = text.toByteArray(gb)
        val file = temp.newFile("gb.txt").apply { writeBytes(bytes) }
        val io = io()
        val loaded = io.load(ref(file), null).getOrThrow()
        // 无 BOM 的 GB 字节不是合法 UTF-8 ⇒ 编码不确定（不把猜测显示为确定）⇒ 待手选，正文为空
        assertFalse("GB18030 不能被当成确定结果", loaded.encodingCertain)
        assertTrue(loaded.needsCharsetChoice)
        assertEquals("", loaded.text)
        // 待手选时不得保存（正文是空的）
        assertTrue(io.save(loaded, loaded.text, loaded.version, EditorEncoding(Charsets.UTF_8, false)) is SaveOutcome.ReadOnly)
        // 用户手选 GB18030 预览
        val doc = io.reinterpret(loaded, gb).getOrThrow()
        assertEquals(text, doc.text)
        assertTrue(doc.encodingCertain)
        val outcome = io.save(doc, doc.text, doc.version, EditorEncoding(gb, false))
        assertTrue(outcome is SaveOutcome.Saved)
        assertArrayEquals(bytes, file.readBytes())
        assertEquals("未改内容不得重写", 0, io.stats.stagedWrites)
    }

    @Test
    fun `big5 reinterpret works on the same bytes`() = runBlocking {
        val big5: Charset = Charset.forName("Big5")
        val text = "繁體中文"
        val bytes = text.toByteArray(big5)
        val file = temp.newFile("b5.txt").apply { writeBytes(bytes) }
        val io = io()
        val loaded = io.load(ref(file), null).getOrThrow()
        assertTrue(loaded.needsCharsetChoice)
        val doc = io.reinterpret(loaded, big5).getOrThrow()
        assertEquals(text, doc.text)
        assertFalse(doc.needsCharsetChoice)
        // 手选错了编码 ⇒ 明确失败，不显示乱码
        assertTrue(io.reinterpret(loaded, Charset.forName("Shift_JIS")).isFailure)
    }

    @Test
    fun `crlf is preserved and reported`() = runBlocking {
        val bytes = "a\r\nb\r\n".toByteArray()
        val (after, _) = roundTripBytes(bytes)
        assertArrayEquals(bytes, after)
        val file = temp.newFile("crlf.txt").apply { writeBytes(bytes) }
        val doc = io().load(ref(file), null).getOrThrow()
        assertEquals(LineEndingStyle.Crlf, doc.lineEndings.style)
        assertTrue(doc.lineEndings.endsWithNewline)
    }

    @Test
    fun `missing trailing newline is preserved`() = runBlocking {
        assertRoundTrip("no trailing newline".toByteArray())
        val file = temp.newFile("nt.txt").apply { writeText("x") }
        assertFalse(io().load(ref(file), null).getOrThrow().lineEndings.endsWithNewline)
    }

    @Test
    fun `mixed line endings are written back verbatim`() = runBlocking {
        val bytes = "a\r\nb\nc\r\nd".toByteArray()
        val file = temp.newFile("mixed.txt").apply { writeBytes(bytes) }
        val io = io()
        val doc = io.load(ref(file), null).getOrThrow()
        assertEquals(LineEndingStyle.Mixed, doc.lineEndings.style)
        assertTrue(doc.hasMixedLineEndings)
        // 用户改了内容：混合部分必须逐字保留，不得归一化
        io.save(doc, doc.text + "e", doc.version, EditorEncoding(doc.charset, false))
        assertArrayEquals("a\r\nb\nc\r\nde".toByteArray(), file.readBytes())
    }

    // ═══════════════════════════════════════════════════════════════
    // 严格编码
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `unrepresentable char fails instead of writing a question mark`() = runBlocking {
        val gb: Charset = Charset.forName("GBK")
        val file = temp.newFile("gbk.txt").apply { writeBytes("中文".toByteArray(gb)) }
        val io = io()
        val doc = io.reinterpret(io.load(ref(file), null).getOrThrow(), gb).getOrThrow()
        val before = file.readBytes()
        val outcome = io.save(doc, "中文 😀", doc.version, EditorEncoding(gb, false))
        assertTrue("GBK 装不下 emoji ⇒ 必须失败：$outcome", outcome is SaveOutcome.Failed)
        assertArrayEquals("原件不得改动", before, file.readBytes())
        assertFalse("不得残留临时文件", temp.root.listFiles()!!.any { it.name.contains("cufiles-tmp") })
    }

    @Test
    fun `writeTextToStaging reports unmappable characters`() {
        val r = LocalEditorDocumentIO.writeTextToStaging(
            java.io.ByteArrayOutputStream(), Charset.forName("US-ASCII"), ByteArray(0), "é",
        )
        assertTrue("必须报告失败（Result.failure），不能静默写 ?，也不能让异常飞出", r.isFailure)
        assertTrue(r.exceptionOrNull() is com.cufiles.core.TextEncodingException)
        // 对照：能表示的正文成功
        assertTrue(LocalEditorDocumentIO.writeTextToStaging(
            java.io.ByteArrayOutputStream(), Charset.forName("US-ASCII"), ByteArray(0), "ok",
        ).isSuccess)
    }

    // ═══════════════════════════════════════════════════════════════
    // 大文件预算（按真实读取量）
    // ═══════════════════════════════════════════════════════════════

    private fun smallLimits() = EditorLimits(editableBytes = 16, degradedHighlightBytes = 64, previewMaxBytes = 256)

    @Test
    fun `size tiers follow actual bytes read`() = runBlocking {
        val limits = smallLimits()
        val small = temp.newFile("s.txt").apply { writeText("12345678") }          // 8
        val medium = temp.newFile("m.txt").apply { writeText("x".repeat(32)) }     // 32
        val large = temp.newFile("l.txt").apply { writeText("x".repeat(100)) }    // 100
        assertEquals(SizeTier.EDITABLE, io(limits).load(ref(small), null).getOrThrow().sizeTier)
        assertEquals(SizeTier.DEGRADED_HIGHLIGHT, io(limits).load(ref(medium), null).getOrThrow().sizeTier)
        val doc = io(limits).load(ref(large), null).getOrThrow()
        assertEquals(SizeTier.PREVIEW_ONLY, doc.sizeTier)
        assertTrue("100 字节 ≤ 预览上限 256 ⇒ 全部读到", doc.rawBytesLoaded)
    }

    @Test
    fun `beyond preview max is a partial preview that refuses to overwrite`() = runBlocking {
        val limits = smallLimits()
        val content = "0123456789".repeat(100)   // 1000 > 256
        val file = temp.newFile("huge.txt").apply { writeText(content) }
        val io = io(limits)
        val doc = io.load(ref(file), null).getOrThrow()
        assertFalse("只读了预览上限 ⇒ rawBytesLoaded=false", doc.rawBytesLoaded)
        assertEquals(limits.previewMaxBytes, doc.text.length)
        val outcome = io.save(doc, doc.text + "x", doc.version, EditorEncoding(doc.charset, false))
        assertTrue("部分预览严禁覆盖：$outcome", outcome is SaveOutcome.ReadOnly)
        assertEquals("原文件不得被截断文本覆盖", content, file.readText())
    }

    @Test
    fun `a single very long line is a partial preview, not a crash`() = runBlocking {
        val limits = smallLimits()
        val line = "a".repeat(5000)     // 单行、无换行、远超上限
        val file = temp.newFile("one-line.txt").apply { writeText(line) }
        val io = io(limits)
        val doc = io.load(ref(file), null).getOrThrow()
        assertEquals(SizeTier.PREVIEW_ONLY, doc.sizeTier)
        assertFalse(doc.rawBytesLoaded)
        assertEquals(LineEndingStyle.None, doc.lineEndings.style)
        assertTrue(io.save(doc, doc.text, doc.version, EditorEncoding(doc.charset, false)) is SaveOutcome.ReadOnly)
        assertEquals(5000, file.length().toInt())
    }

    @Test
    fun `known head from sniffing occurs exactly once`() = runBlocking {
        val file = temp.newFile("k.txt").apply { writeText("hello world") }
        val io = io()
        val doc = io.load(ref(file), "hello".toByteArray()).getOrThrow()
        assertEquals("hello world", doc.text)
    }

    @Test fun `replacement after sniffing never splices in the old prefix`() = runBlocking {
        val file = temp.newFile("changed.txt").apply { writeText("now") }
        val doc = io().load(ref(file), "before changing".toByteArray()).getOrThrow()
        assertEquals("now", doc.text)
        assertArrayEquals(file.readBytes(), doc.rawBytes)
    }

    @Test fun `remote source opens at zero and receives the full preview budget`() = runBlocking {
        val ref = EditorDocumentRef(FileLocation.RemotePath(com.cufiles.core.GrantMethod.NATIVE, "/note", "head-test"), "note")
        val bytes = "abcdefghijkl".toByteArray()
        RemoteEditorIORegistry.registerReader("head-test") { _, limit ->
            Result.success(RemoteReadResult(bytes.take(limit).toByteArray(), bytes.size > limit))
        }
        try {
            val doc = io(EditorLimits(4, 8, 12)).load(ref, bytes.copyOf(4)).getOrThrow()
            assertArrayEquals(bytes, doc.rawBytes)
            assertTrue(doc.rawBytesLoaded)
        } finally { RemoteEditorIORegistry.unregisterReader("head-test") }
    }

    @Test fun `preview boundary inside UTF8 and UTF16 keeps complete characters and refuses writes`() = runBlocking {
        for (charset in listOf(Charsets.UTF_8, Charsets.UTF_16LE)) {
            val bytes = TextEncoding.bomFor(charset)!! + "测😀".toByteArray(charset)
            val file = temp.newFile().apply { writeBytes(bytes) }
            val io = io(EditorLimits(1, 2, bytes.size - 1))
            val doc = io.load(ref(file), null).getOrThrow()
            assertEquals("测", doc.text)
            assertFalse(doc.rawBytesLoaded)
            assertTrue(io.save(doc, "replace", doc.version, EditorEncoding(charset, true)) is SaveOutcome.ReadOnly)
            assertArrayEquals(bytes, file.readBytes())
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 冲突 / 版本
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `external modification is reported as conflict and not overwritten`() = runBlocking {
        val file = temp.newFile("c.txt").apply { writeText("base") }
        val io = io()
        val doc = io.load(ref(file), null).getOrThrow()
        file.writeText("changed elsewhere")    // 外部修改
        val outcome = io.save(doc, "mine", doc.version, EditorEncoding(doc.charset, false))
        assertTrue("$outcome", outcome is SaveOutcome.Conflict)
        assertEquals("changed elsewhere", file.readText())
    }

    // ═══════════════════════════════════════════════════════════════
    // 符号链接 / 权限
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `saving through a symlink replaces the target and keeps the link`() = runBlocking {
        val real = temp.newFile("real.txt").apply { writeText("real") }
        val link = File(temp.root, "link.txt")
        Files.createSymbolicLink(link.toPath(), real.toPath())
        val io = io()
        val doc = io.load(ref(link), null).getOrThrow()
        assertEquals("real", doc.text)
        val outcome = io.save(doc, "updated", doc.version, EditorEncoding(doc.charset, false))
        assertTrue("$outcome", outcome is SaveOutcome.Saved)
        assertTrue("链接必须仍是符号链接，不能被替换成普通文件", Files.isSymbolicLink(link.toPath()))
        assertEquals("updated", real.readText())
        assertEquals(real.readText(), link.readText())
    }

    @Test
    fun `saving keeps the original permission bits`() = runBlocking {
        val file = temp.newFile("perm.txt").apply { writeText("secret") }
        val path = file.toPath()
        val before = try {
            Files.getPosixFilePermissions(path)
        } catch (e: Throwable) {
            org.junit.Assume.assumeNoException("该文件系统不支持 POSIX 权限（如 exFAT/FUSE），跳过", e)
            return@runBlocking
        }
        try {
            Files.setPosixFilePermissions(path, java.util.EnumSet.of(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE))
            val io = io()
            val doc = io.load(ref(file), null).getOrThrow()
            assertTrue(io.save(doc, "secret2", doc.version, EditorEncoding(doc.charset, false)) is SaveOutcome.Saved)
            val after = Files.getPosixFilePermissions(path)
            assertEquals(
                setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE),
                after,
            )
        } finally {
            Files.setPosixFilePermissions(path, before)
        }
    }
}
