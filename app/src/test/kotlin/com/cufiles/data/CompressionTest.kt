package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.ui.browser.BrowserScrollMemory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CompressionTest {
    @get:Rule val tmp = TemporaryFolder()
    @After fun clear() = ArchivePasswords.clear()

    private fun create(format: PackingFormat, files: List<File>, name: String = "out", password: String? = null, remove: Boolean = false): File {
        val target = File(tmp.root, name + format.suffix)
        return runBlocking {
            Compression.create(PackRequest(files, target, format, PackingLevel.NORMAL, remove), password?.toCharArray()) { }.archive
        }
    }

    @Test fun `nested unicode trees empty folders and hidden files round trip in every container`() {
        val folder = tmp.newFolder("资源")
        File(folder, "empty").mkdir()
        File(folder, "子目录").mkdir()
        File(folder, "子目录/.note.txt").writeText("中文和 UTF-8")
        val other = tmp.newFile("two.txt").apply { writeText("second") }
        for (format in PackingFormat.entries.filterNot { it.single }) {
            val archive = create(format, listOf(folder, other))
            val reader = ArchiveReader()
            assertEquals(format.name, 2, reader.list(archive.path, "").getOrThrow().size)
            assertEquals(format.name, true, reader.stat(archive.path, "资源/empty").getOrThrow()?.isDirectory)
            assertEquals(format.name, "中文和 UTF-8", reader.openEntryStream(archive.path, "资源/子目录/.note.txt").getOrThrow().bufferedReader().use { it.readText() })
            assertEquals(format.name, "second", reader.openEntryStream(archive.path, "two.txt").getOrThrow().bufferedReader().use { it.readText() })
        }
    }

    @Test fun `single stream formats read back and reject extra inputs`() {
        val source = tmp.newFile("a.txt").apply { writeText("hello") }
        for (format in PackingFormat.entries.filter { it.single }) {
            val reader = ArchiveReader()
            val file = create(format, listOf(source))
            val entry = reader.list(file.path, "").getOrThrow().single()
            assertEquals("hello", reader.openEntryStream(file.path, entry.path).getOrThrow().bufferedReader().use { it.readText() })
            assertTrue(runCatching { create(format, listOf(source, source), "bad") }.isFailure)
        }
    }

    @Test fun `password is required even with readable names and is forgotten on exit`() {
        val source = tmp.newFile("secret.txt").apply { writeText("protected data") }
        for (format in PackingFormat.entries.filter { it.password }) {
            val archive = create(format, listOf(source), password = "密码123")
            val reader = ArchiveReader()
            assertEquals(source.name, reader.list(archive.path, "").getOrThrow().single().name)
            assertTrue(format.name, reader.needsPassword(archive.path))
            assertTrue(reader.openEntryStream(archive.path, source.name).isFailure)
            assertTrue(ArchivePasswords.unlock(archive.path, "wrong".toCharArray()).isFailure)
            assertTrue(reader.needsPassword(archive.path))
            ArchivePasswords.unlock(archive.path, "密码123".toCharArray()).getOrThrow()
            assertFalse(reader.needsPassword(archive.path))
            assertEquals("protected data", reader.openEntryStream(archive.path, source.name).getOrThrow().bufferedReader().use { it.readText() })
            ArchivePasswords.clear()
            assertTrue(reader.needsPassword(archive.path))
        }
    }

    @Test fun `independently created header encrypted 7z prompts before returning any names`() {
        val bytes = "N3q8ryccAASWmOX2kAAAAAAAAAAuAAAAAAAAADfiA9bKILh/RZos852vIXJ+yzUAqUZF4n+Tq/50lfMUjv9XMpueK8mLxL27vHqXvshG02nAikyeLunYpD44LpOZeaPwChb3/ZgLZNNo1265MMR2TNnehmKi+HHdvlBZYJGA7iaUBJXQJyxQlt0kDzm+L2nUd9RDsgFzi6d6DlLkKvrYTOXFOjpKyRPhPqSZ/rTyAaUXBiABCXAABwsBAAEkBvEHARJTD1A2n1rY9Lsk2m58TDAsl7IMagoBGb9AXgAA"
        val file = tmp.newFile("hidden.7z").apply { writeBytes(java.util.Base64.getDecoder().decode(bytes)) }
        val reader = ArchiveReader()
        assertTrue(reader.list(file.path, "").exceptionOrNull() is ArchivePasswordRequired)
        ArchivePasswords.unlock(file.path, "Demo088".toCharArray()).getOrThrow()
        assertEquals("note.txt", reader.list(file.path, "").getOrThrow().single().name)
        assertEquals("CUFiles archive interop", reader.openEntryStream(file.path, "note.txt").getOrThrow().bufferedReader().use { it.readText() })
        ArchivePasswords.clear()
        assertTrue(reader.list(file.path, "").isFailure)
    }

    @Test fun `same path size and mtime never carry credentials into a replacement`() {
        val source = tmp.newFile("a").apply { writeText("hello") }
        val first = create(PackingFormat.ZIP, listOf(source), "one", "old")
        val second = create(PackingFormat.ZIP, listOf(source), "two", "new")
        val reader = ArchiveReader()
        assertTrue(reader.needsPassword(first.path))
        ArchivePasswords.unlock(first.path, "old".toCharArray()).getOrThrow()
        val time = first.lastModified()
        assertEquals(first.length(), second.length())
        assertTrue(first.delete()); assertTrue(second.renameTo(first)); first.setLastModified(time)
        assertTrue(reader.needsPassword(first.path))
        ArchivePasswords.unlock(first.path, "new".toCharArray()).getOrThrow()
        assertTrue(first.delete())
        val plain = create(PackingFormat.ZIP, listOf(source), "one")
        assertFalse(reader.needsPassword(plain.path))
        assertFalse(ArchivePasswords.marked(first.path))
    }

    @Test fun `verified removal retains unrelated files and preserves sources on refusal`() {
        val folder = tmp.newFolder("keep")
        val source = File(folder, "value").apply { writeText("saved") }
        val other = tmp.newFile("other").apply { writeText("safe") }
        assertTrue(runCatching { create(PackingFormat.ZIP, listOf(folder), "keep/danger", remove = true) }.isFailure)
        assertTrue(source.isFile)
        val archive = create(PackingFormat.ZIP, listOf(folder), password = "123", remove = true)
        assertFalse(folder.exists()); assertTrue(archive.isFile)
        assertTrue(runCatching { create(PackingFormat.ZIP, listOf(other), remove = true) }.isFailure)
        assertEquals("safe", other.readText())
        assertTrue(tmp.root.listFiles()!!.none { it.name.startsWith(".cufiles-") })
    }

    @Test fun `a source modified after encoding cannot be deleted`() = runBlocking {
        val source = tmp.newFile("change.txt").apply { writeText("before") }
        val target = File(tmp.root,"saved.zip")
        val result = Compression.create(PackRequest(listOf(source), target, PackingFormat.ZIP, PackingLevel.FAST, true), null) {
            if (it.phase == "正在校验") source.writeText("after!")
        }
        assertEquals(1, result.kept)
        assertEquals("after!", source.readText())
    }

    @Test fun `missing scroll memory uses child row while saved offset survives sorting`() {
        val rows = (0..7).map { FileEntry("/$it", "$it", "/$it", true, 0L, 0L, false) }
        val memory = BrowserScrollMemory()
        val child = FileLocation.LocalPath.of("/4")
        assertEquals(5, memory.resolve(null, rows, child).index)
        val saved = BrowserScrollMemory.Position(3, 19, "/2")
        assertEquals(BrowserScrollMemory.Position(6, 19, "/2"), memory.resolve(saved, rows.reversed(), child))
        assertEquals(4, memory.resolve(saved, rows.filterNot { it.id == "/2" }, child).index)
        assertEquals(0, memory.resolve(null, rows, null).index)
        assertTrue(memory.resolve(null, rows, rows.last().toLocation()).pinChild)
    }

    @Test fun `blank names unsafe names and unsupported passwords never produce output`() {
        for (bad in listOf("", "   ", "../new", "/path", "..", "a\\b")) {
            assertTrue(runCatching { PackingFormat.ZIP.fileName(bad) }.isFailure)
        }
        assertEquals("名字.zip", PackingFormat.ZIP.fileName("名字.zip"))
        val source = tmp.newFile("data").apply { writeText("keep") }
        for (format in PackingFormat.entries.filterNot { it.password }) {
            assertTrue(runCatching { create(format, listOf(source), password = "a", remove = true) }.isFailure)
            assertEquals("keep", source.readText())
        }
    }

    @Test fun `readable traditional ZipCrypto names still require a valid password before extraction`() {
        val f = tmp.newFile("traditional.zip").apply {
            writeBytes(java.util.Base64.getDecoder().decode("UEsDBBQAAQAAALC+lF2lID7PIwAAABcAAAAIAAAAbm90ZS50eHQ5Lwo7DGq2rjznFZlqqdNec+bhLwTqdiIBxJhLqrlO8oWoG1BLAQI/AxQAAQAAALC+lF2lID7PIwAAABcAAAAIACQAAAAAAAAAIICkgQAAAABub3RlLnR4dAoAIAAAAAAAAQAYAP7OhUKakN0BAAAAAAAAAAAAAAAAAAAAAFBLBQYAAAAAAQABAFoAAABJAAAAAAA="))
        }
        val r = ArchiveReader()
        assertEquals("note.txt", r.list(f.path, "").getOrThrow().single().name)
        assertTrue(r.needsPassword(f.path))
        ArchivePasswords.unlock(f.path, "Demo088".toCharArray()).getOrThrow()
        assertEquals("CUFiles archive interop",r.openEntryStream(f.path, "note.txt").getOrThrow().bufferedReader().use { it.readText() })
    }
}
