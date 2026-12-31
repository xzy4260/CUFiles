package com.cufiles.ui.open

import com.cufiles.core.ArchivePaths
import com.cufiles.core.Slot
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.core.editor.EditorEncoding
import com.cufiles.core.editor.LocalEditorDocumentIO
import com.cufiles.data.SaveOutcome
import com.cufiles.data.FileEntry
import com.cufiles.data.LocalTransferEndpoint
import com.cufiles.data.PaneSideRef
import com.cufiles.ui.browser.FileContextMenu
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class FileTargetsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun entry(name: String, folder: Boolean = false) = FileEntry(
        name, name, File(tmp.root, name).absolutePath, folder, if (folder) -1 else 5, 0, false,
    )

    @Test fun `file and folder menus support explicit opening and sharing and reject dangling links`() {
        for (dir in listOf(true, false)) {
            val source = entry("example", dir)
            val items = FileContextMenu.forEntry(source, PaneSideRef.LEFT)
            val actions = listOf(FileContextMenu.Action.SHARE, FileContextMenu.Action.OPEN_WITH)
            assertEquals(actions, items.takeLast(2).map { it.action })
            for (action in actions) assertTrue(items.single { it.action == action }.enabled)
            val broken = FileContextMenu.forEntry(source.copy(isSymlink = true, linkBroken = true), PaneSideRef.RIGHT)
            for (action in actions) assertTrue(broken.single { it.action == action }.let { !it.enabled && it.disabledReason.isNotBlank() })
        }
    }

    @Test fun `known documents keep text routing and unassigned extensions get a choice`() {
        for (name in listOf("file.txt", "Dockerfile", "Project.kt", "readme.md", "App.py", "file.log")) {
            assertTrue(name, hasTextHandler(entry(name)))
        }
        for (name in listOf("mail.unassigned", "image.png", "data.bin", "other.pdf")) {
            assertFalse(name, hasTextHandler(entry(name)))
        }
    }

    @Test fun `apps are matched by actual type with a common family for batches`() {
        assertEquals("image/png", fileMime(entry("a.PNG").copy(mimeType = "application/octet-stream")))
        assertEquals("text/plain", fileMime(entry("custom.bin").copy(mimeType = "Text/Plain; charset=utf-8")))
        assertEquals("application/octet-stream", fileMime(entry("a.unknown")))
        assertEquals("image/*", combinedMime(listOf("image/jpeg", "image/png")))
        assertEquals("text/plain", combinedMime(listOf("text/plain", "text/plain")))
        assertEquals("*/*", combinedMime(listOf("text/plain", "image/png")))
    }

    @Test fun `directory views use a document tree while shares and remote folders use zip`() {
        val folder = entry("Docs", true)
        val view = FileRequest(listOf(folder), Slot.RIGHT, false)
        assertTrue(view.directory && !view.zipped)
        assertEquals("vnd.android.document/directory", view.mime)
        val share = FileRequest(listOf(folder), null, true)
        assertTrue(share.zipped && !share.directory)
        assertEquals("application/zip", share.mime)
        assertTrue(FileRequest(listOf(folder.copy(remote = true)), Slot.LEFT, false).zipped)
        assertFalse(FileRequest(listOf(entry("a.txt")), Slot.LEFT, false).zipped)
    }

    @Test fun `built in routes cannot recursively choose a nested archive`() {
        assertEquals(listOf(BuiltIn.BROWSE, BuiltIn.OTHER_PANE), builtIns(entry("folder", true)))
        assertTrue(BuiltIn.ARCHIVE in builtIns(entry("real.zip")))
        val nested = entry("nested.zip").copy(path = ArchivePaths.encode("/storage/root.zip", "nested.zip"))
        assertFalse(BuiltIn.ARCHIVE in builtIns(nested))
        assertTrue(BuiltIn.APK in builtIns(entry("app.APK")))
        assertTrue(builtIns(entry("mystery")).containsAll(listOf(BuiltIn.AUDIO, BuiltIn.TEXT)))
    }

    @Test fun `folder share preserves hidden files empty subfolders unicode and input bytes`() = runBlocking {
        val dir = tmp.newFolder("Docs")
        File(dir, "empty").mkdir()
        File(dir, ".hidden").writeText("hidden")
        val file = File(dir, "样本.txt").apply { writeText("文件内容") }
        val target = tmp.newFile("bundle.zip")
        val size = writeFolderZip(LocalTransferEndpoint(), entry("Docs", true), target) {}
        assertEquals(target.length(), size)
        ZipFile(target).use { z ->
            assertEquals(4, z.size())
            assertTrue(z.getEntry("Docs/empty/").isDirectory)
            assertNotNull(z.getEntry("Docs/.hidden"))
            assertArrayEquals(file.readBytes(), z.getInputStream(z.getEntry("Docs/样本.txt")).use { it.readBytes() })
        }
        assertEquals("文件内容", file.readText())
    }

    @Test fun `cancelled staging does not leave an incomplete zip or alter its source`() = runBlocking {
        val source = tmp.newFolder("dir")
        File(source, "a.txt").writeText("untouched")
        val root = tmp.newFolder("stage")
        val folder = entry("dir", true)
        try {
            stageDocument(root, folder.toEditorRef().copy(displayName = "dir.zip"), RemoteStagingCache.Limits(), {}) { _, _, dest ->
                writeFolderZip(LocalTransferEndpoint(), folder, dest) { throw CancellationException() }
            }
            fail("cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals(0, root.listFiles()!!.size)
        assertEquals("untouched", File(source, "a.txt").readText())
    }

    @Test fun `selection failure clears prior temporary streams and launches nothing`() = runBlocking {
        val staged = tmp.newFile("a.txt").apply { writeText("first") }
        val opener = object : ExternalOpener {
            override suspend fun open(ref: EditorDocumentRef, mimeType: String): OpenAttempt = error("partial launch")
            override suspend fun openAll(refs: List<EditorDocumentRef>, mimeType: String): OpenAttempt = error("partial launch")
            override suspend fun mayHaveNoReceiver(mimeType: String) = false
        }
        val cache = object : RemoteStagingCache {
            override suspend fun cleanupSweep(now: Long) = 0L
            override suspend fun stage(ref: EditorDocumentRef, mimeType: String, onProgress: (StagedProgress) -> Unit): StagingResult =
                if (ref.displayName == "a.txt") StagingResult.Staged(staged, 5) else StagingResult.NoSpace(100, 2)
        }
        val result = ExternalOpenHost(opener, cache).openBatch(listOf(entry("a.txt").toEditorRef(), entry("b.txt").toEditorRef()), "text/plain")
        assertTrue(result is OpenAttempt.StagingFailed)
        assertFalse(staged.exists())
    }

    @Test fun `editor reads archive bytes and cannot overwrite the archive or its virtual entry`() = runBlocking {
        val file = tmp.newFile("view.zip")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("a.txt")); zip.write("content".toByteArray()); zip.closeEntry()
        }
        val original = file.readBytes()
        val ref = EditorDocumentRef(ArchivePaths.location(file.absolutePath, "a.txt"), "a.txt")
        val io = LocalEditorDocumentIO()
        val doc = io.load(ref, null).getOrThrow()
        assertEquals("content", doc.text)
        assertTrue(io.save(doc, "changed", doc.version, EditorEncoding(Charsets.UTF_8, false)) is SaveOutcome.ReadOnly)
        assertArrayEquals(original, file.readBytes())
    }
}
