package com.cufiles.data

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Archive089Test {
    @get:Rule val tmp = TemporaryFolder()
    @After fun clear() = ArchivePasswords.clear()

    private fun checkHidden(format: PackingFormat) = runBlocking {
        val folder = tmp.newFolder("隐私-folder")
        val payload = ByteArray(1024 * 48 + 7).also { java.util.Random(42).nextBytes(it) }
        File(folder, "name-not-visible.txt").writeBytes(payload)
        File(folder, "空目录").mkdir()
        val file = File(tmp.root, "hidden" + format.suffix)
        val req = PackRequest(listOf(folder), file, format, PackingLevel.NORMAL, true, hideNames = true)
        Compression.create(req, "密码89".toCharArray()) {}
        assertFalse(folder.exists())
        val reader = ArchiveReader()
        assertTrue(reader.list(file.path, "").exceptionOrNull() is ArchivePasswordRequired)
        assertTrue(ArchivePasswords.unlock(file.path, "incorrect".toCharArray()).isFailure)
        assertTrue(reader.needsPassword(file.path))
        ArchivePasswords.unlock(file.path, "密码89".toCharArray()).getOrThrow()
        assertEquals(folder.name, reader.list(file.path, "").getOrThrow().single().name)
        val inner = folder.name + "/name-not-visible.txt"
        assertArrayEquals(payload, reader.openEntryStream(file.path, inner).getOrThrow().use { it.readBytes() })
        ArchivePasswords.clear()
        assertTrue(reader.list(file.path, "").exceptionOrNull() is ArchivePasswordRequired)
    }

    @Test fun sevenZHiddenNames() = checkHidden(PackingFormat.SEVEN)
    @Test fun rarHiddenNames() = checkHidden(PackingFormat.RAR)

    @Test fun archivePropertiesUseOriginalSizesIncludingHiddenAndNestedFiles() {
        val zip = tmp.newFile("tree.zip")
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, size) in mapOf("sub/.hidden" to 3500, "sub/deep/note" to 8192, "root" to 18)) {
                out.putNextEntry(java.util.zip.ZipEntry(name).apply { comment = "备注" })
                out.write(ByteArray(size)); out.closeEntry()
            }
        }
        val reader = ArchiveReader()
        assertEquals(11710L, reader.treeStats(zip.path, "").getOrThrow().bytes)
        val sub = reader.properties(zip.path, "sub").getOrThrow()
        assertEquals(ArchiveTreeStats(11692, 2, 1), sub.contents)
        assertEquals(ArchiveTreeStats(11710, 3, 2), reader.selectionStats(zip.path, setOf("sub", "root")).getOrThrow())
        assertEquals(ArchiveTreeStats(8192, 1, 1), reader.selectionStats(zip.path, setOf("sub/deep")).getOrThrow())
        val note = reader.properties(zip.path, "sub/deep/note").getOrThrow()
        assertEquals(8192L, note.originalBytes)
        assertTrue(note.entry.packedSize!! < note.originalBytes!!)
        assertEquals("备注", note.entry.comment)
        assertEquals("Deflate", note.entry.method)
        assertNotNull(note.entry.crc32)
    }

    @Test fun hidingNeverFallsBackToVisibleNames() = runBlocking {
        val source = tmp.newFile("source").apply { writeText("keep") }
        for (format in PackingFormat.entries) {
            val out = File(tmp.root, "out" + format.suffix)
            val req = PackRequest(listOf(source), out, format, PackingLevel.FAST, true, true)
            val password = if (format.canHideNames) null else "password".toCharArray()
            assertTrue(runCatching { Compression.create(req, password) {} }.isFailure)
            assertFalse(out.exists())
            assertEquals("keep", source.readText())
        }
    }
}
