package com.cufiles.ui.open

import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.core.editor.EditorDraftStore
import com.cufiles.core.editor.EditorEncoding
import com.cufiles.core.editor.LocalEditorDocumentIO
import com.cufiles.data.FileEntry
import com.cufiles.data.SaveOutcome
import com.cufiles.provider.DocumentRoot
import com.cufiles.ui.FileOrigin
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.picker.PickerRoots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.InputStream

class IncomingFileTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun identify(name: String, bytes: String, mime: String? = null) =
        identifyFile(name, mime, "*/*", bytes.toByteArray(Charsets.ISO_8859_1))

    private fun incoming(name: String, bytes: String, mime: String? = null): IncomingInfo {
        val format = identify(name, bytes, mime)
        val head = bytes.toByteArray(Charsets.ISO_8859_1)
        val entry = FileEntry("id", name, "/incoming/file", false, head.size.toLong(), 0, false, format.mime)
        return IncomingInfo(entry, null, format, "Test", head)
    }

    @Test fun `direct editor follows the browser for code empty text and known types`() = runBlocking {
        for (name in listOf("Example.kt", "settings.json", "Dockerfile", "README.md", "log.TXT")) {
            assertEquals(name, BuiltIn.TEXT, incoming(name, "hello\n").directText())
        }
        assertEquals(BuiltIn.TEXT, incoming("empty.txt", "").directText())
        assertEquals(BuiltIn.TEXT, incoming("opaque", "test", "text/plain").directText())
    }

    @Test fun `fallback tools do not turn arbitrary bytes or a guessed type into a shortcut`() = runBlocking {
        for (source in listOf(incoming("data.txt", "\u0000\u0000\u0000\u0000"), incoming("demo.unknown", "hello"),
            incoming("doc.txt", "%PDF-1.4"), incoming("text.log", "\u00ff\u00a0"), incoming("b.bin", "hello", "text/plain"))) {
            assertNull(source.entry.name, source.directText())
        }
    }

    @Test fun `archive shortcut requires the correct supported container`() {
        assertTrue(incoming("logs.tar.gz", "\u001f\u008b\u0008").matchesArchive())
        assertTrue(incoming("logs.7Z", "7z\u00bc\u00af'\u001c").matchesArchive())
        assertFalse(incoming("logs.7z", "invalid").matchesArchive())
        assertFalse(incoming("logs.cab", "MSCF").matchesArchive())
        assertFalse(incoming("document.docx", "PK\u0003\u0004").matchesArchive())
        assertFalse(incoming("file.rar", "7z\u00bc\u00af'\u001c").matchesArchive())
    }

    @Test fun `destination must still be a real directory under the picker root`() {
        val dir = tmp.newFolder("target")
        val root = DocumentRoot("primary", dir.canonicalPath, "Files", null, null)
        val inside = File(dir, "子文件夹").apply { mkdir() }
        val sibling = tmp.newFolder("target-copy")
        val link = java.nio.file.Files.createSymbolicLink(File(dir, "link").toPath(), sibling.toPath())
        assertEquals(inside, PickerRoots.writableDirectory(root, inside.path))
        assertNull(PickerRoots.writableDirectory(root, sibling.path))
        assertNull(PickerRoots.writableDirectory(root, link.toString()))
        assertTrue(inside.delete())
        assertNull(PickerRoots.writableDirectory(root, inside.path))
        assertTrue(inside.createNewFile())
        assertNull(PickerRoots.writableDirectory(root, inside.path))
    }

    @Test fun `save as preserves valid long and hidden names and fits multibyte collision suffixes`() {
        val dir = tmp.newFolder()
        for (name in listOf(".env", ".gitignore", "x".repeat(143) + ".dat", "数据".repeat(40) + "📂.zip")) {
            assertEquals(name, uniqueCopy(dir, name).name)
        }
        val name = "📂".repeat(78) + ".dat"
        val first = uniqueCopy(dir, name)
        val second = uniqueCopy(dir, name)
        assertTrue(first.name.endsWith(".dat") && second.name.endsWith(" (1).dat"))
        for (file in listOf(first, second)) assertTrue(file.name.toByteArray().size <= 255 && '?' !in file.name)
    }

    @Test fun `save as streams unknown length content without touching the existing file`() = runBlocking {
        val dir = tmp.newFolder()
        val bytes = ByteArray(300_001) { it.toByte() }
        val original = File(dir, "sample.bin").apply { writeText("keep") }
        val copy = uniqueCopy(dir, original.name)
        writeIncomingCopy(copy, -1) { bytes.inputStream() }
        assertArrayEquals(bytes, copy.readBytes())
        assertEquals("keep", original.readText())
    }

    @Test fun `truncated and cancelled streams remove only the incomplete copy`() = runBlocking {
        val dir = tmp.newFolder()
        val original = File(dir, "sample.bin").apply { writeText("keep") }
        val copy = uniqueCopy(dir, original.name)
        val error = runCatching { writeIncomingCopy(copy, 4) { byteArrayOf(1, 2).inputStream() } }.exceptionOrNull()
        assertTrue(error is FileProblem)
        assertFalse(copy.exists())
        val retry = uniqueCopy(dir, original.name)
        val cancelled = runCatching {
            writeIncomingCopy(retry, -1) { object : InputStream() {
                var reads = 0
                override fun read() = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int = if (reads++ == 0) len else throw CancellationException()
            } }
        }.exceptionOrNull()
        assertTrue(cancelled is CancellationException)
        assertFalse(retry.exists())
        assertEquals("keep", original.readText())
    }

    @Test fun `file signature overrides misleading types and extension`() {
        val png = identify("note.txt", "\u0089PNG\r\n\u001a\n", "text/plain")
        assertEquals(FileKind.IMAGE, png.kind)
        assertEquals("image/png", png.mime)
        assertEquals("png", png.extension)
        assertEquals(FileKind.AUDIO, identify("sound.bin", "RIFF1234WAVE").kind)
        assertEquals(FileKind.DOCUMENT, identify("opaque", "%PDF-1.7").kind)
        assertEquals(FileKind.VIDEO, identify("unknown", "1234ftypisom").kind)
        assertEquals(FileKind.DATABASE, identify("unknown", "SQLite format 3\u0000").kind)
    }

    @Test fun `specialised zip formats retain their tool and appropriate MIME`() {
        val bytes = "PK\u0003\u0004"
        assertTrue(identify("install.APK", bytes).apk)
        assertTrue(identify("data.bin", bytes).archive)
        assertFalse(identify("example.docx", bytes).archive)
        assertEquals(FileKind.PRESENTATION, identify("deck.pptx", bytes).kind)
        assertEquals(FileKind.EBOOK, identify("book.epub", bytes).kind)
    }

    @Test fun `split APK containers keep both information and archive routes even when a provider says ZIP`() {
        for (ext in listOf("APKS", "xapk", "ApKm")) {
            val item = incoming("sample.$ext", "PK\u0003\u0004", "application/zip")
            assertEquals(FileKind.PACKAGE, item.format.kind)
            assertTrue(item.format.apk)
            assertTrue(item.matchesArchive())
            assertEquals(listOf(BuiltIn.APK, BuiltIn.ARCHIVE), builtIns(item.entry, item.format).take(2))
            assertEquals(BuiltIn.APK, builtIns(item.entry).first())
        }
        assertFalse(identify("bundle.aab", "PK\u0003\u0004").apk)
    }

    @Test fun `generic content is not assigned a made up known type`() {
        val unknown = identify("x.unknown", "\u0000\u0001\u0080\u00fe", "application/octet-stream")
        assertEquals(FileKind.UNKNOWN, unknown.kind)
        assertEquals("application/octet-stream", unknown.mime)
        assertEquals("text/plain", identify("opaque", "hello").mime)
        assertEquals(FileKind.AUDIO, identify("item", "abc", "audio/mpeg; charset=utf-8").kind)
        assertEquals("mp3", identify("no-ext", "ID3").extension)
    }

    @Test fun `display names cannot choose directories override existing files or spoof extension direction`() {
        val dir = tmp.newFolder()
        assertEquals("文档.txt", incomingName("../dir/文档\u202e.txt"))
        assertEquals("sample.txt", incomingName("x\\sample.txt"))
        assertEquals("未命名文件", incomingName(".."))
        val original = File(dir, "a.txt").apply { writeText("original") }
        val copy = uniqueCopy(dir, "../../a.txt")
        assertEquals(dir.canonicalFile, copy.canonicalFile.parentFile)
        assertEquals("a (1).txt", copy.name)
        assertEquals("original", original.readText())
    }

    @Test fun `only shared storage ordinary paths may be resolved as original files`() {
        assertTrue(publicFilePath("/storage/emulated/0/Download/书.pdf"))
        assertTrue(publicFilePath("/storage/ABCD-8877/file"))
        for (bad in listOf("/storage/emulated/01/other", "/data/data/com.cufiles/cache/private", "/proc/self/fd/10",
            "/storage/emulated/0/../1/other", "/storage/emulated/0/a.zip!:/file")) assertFalse(bad, publicFilePath(bad))
    }

    @Test fun `unknown length stream reads no more than the header budget`() {
        var reads = 0
        val source = object : InputStream() { override fun read(): Int { reads++; return 42 } }
        assertEquals(64 * 1024, source.prefix(65536).size)
        assertEquals(65536, reads)
        assertEquals(0, byteArrayOf().inputStream().prefix(8192).size)
    }

    @Test fun `text facts use Unicode characters actual endings and distinguish partial reads`() {
        val head = "a😀\r\nb\n".toByteArray()
        val entry = FileEntry("id", "a.txt", "/a.txt", false, head.size.toLong(), 0L, false)
        val info = IncomingInfo(entry, null, identify("a.txt", "hello"), "Test", head)
        val facts = textFacts(info)
        assertEquals("UTF-8", facts["编码"])
        assertEquals("混合", facts["换行符"])
        assertEquals("3", facts["总行数"])
        assertEquals("6", facts["字符数"])
        assertNull(textFacts(info.copy(entry = entry.copy(size = -1)))["总行数"])
    }

    @Test fun `folder return boundary handles siblings subfolders and nested archives`() {
        val origin = FileOrigin(FileLocation.LocalPath.of("/a/b"), "read.txt") {}
        assertTrue(origin.atBoundary(FileLocation.LocalPath.of("/a/b")))
        assertFalse(origin.atBoundary(FileLocation.LocalPath.of("/a/b/c")))
        assertTrue(origin.atBoundary(FileLocation.LocalPath.of("/a/b2")))
        assertFalse(origin.atBoundary(ArchivePaths.rootLocation("/a/b/x.zip")))
        val zip = FileOrigin(ArchivePaths.rootLocation("/a/b/x.zip"), null) {}
        assertTrue(zip.atBoundary(zip.directory))
        assertFalse(zip.atBoundary(ArchivePaths.location("/a/b/x.zip", "chapter")))
    }

    @Test fun `a read only external view cannot overwrite a writable local file or consume its draft`() = runBlocking {
        val file = tmp.newFile("notes.txt").apply { writeText("kept") }
        val ref = EditorDocumentRef(FileLocation.LocalPath.of(file.path), file.name, readOnly = true)
        val io = LocalEditorDocumentIO()
        val doc = io.load(ref, null).getOrThrow()
        assertTrue(io.save(doc, "changed", null, EditorEncoding(Charsets.UTF_8, false)) is SaveOutcome.ReadOnly)
        val drafts = EditorDraftStore(tmp.newFolder())
        assertNotEquals(drafts.keyFor(ref), drafts.keyFor(ref.copy(readOnly = false)))
        assertEquals("kept", file.readText())
    }
}
