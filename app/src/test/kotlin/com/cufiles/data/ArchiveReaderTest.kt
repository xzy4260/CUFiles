package com.cufiles.data

import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 0.1.81：各种压缩格式的只读列目录 / 解压流 / 格式识别与错误提示。 */
class ArchiveReaderTest {

    private lateinit var dir: File
    private val reader = ArchiveReader()

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("cufiles-archive-test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun file(name: String): File = File(dir, name)

    private fun createZip(
        name: String,
        entries: List<Pair<String, String>>,
        extraDirs: List<String> = emptyList(),
    ): File {
        val out = file(name)
        ZipOutputStream(FileOutputStream(out)).use { zip ->
            for (d in extraDirs) {
                zip.putNextEntry(ZipEntry(d.trimEnd('/') + "/"))
                zip.closeEntry()
            }
            for ((entryName, content) in entries) {
                zip.putNextEntry(ZipEntry(entryName))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return out
    }

    private fun createTar(target: File, entries: List<Pair<String, ByteArray>>) {
        TarArchiveOutputStream(FileOutputStream(target)).use { tar ->
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            for ((name, bytes) in entries) {
                val isDir = name.endsWith("/")
                val entry = TarArchiveEntry(name)
                if (isDir) {
                    entry.size = 0
                    tar.putArchiveEntry(entry)
                    tar.closeArchiveEntry()
                } else {
                    entry.size = bytes.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(bytes)
                    tar.closeArchiveEntry()
                }
            }
        }
    }

    private fun createCompressedTar(name: String, entries: List<Pair<String, ByteArray>>): File {
        val out = file(name)
        val raw = FileOutputStream(out)
        val compressed: OutputStream = when {
            name.endsWith(".gz") || name.endsWith(".tgz") ->
                GzipCompressorOutputStream(raw)
            name.endsWith(".bz2") || name.endsWith(".tbz2") || name.endsWith(".tbz") ->
                BZip2CompressorOutputStream(raw)
            name.endsWith(".xz") || name.endsWith(".txz") -> XZCompressorOutputStream(raw)
            else -> raw
        }
        TarArchiveOutputStream(compressed).use { tar ->
            for ((entryName, bytes) in entries) {
                val entry = TarArchiveEntry(entryName)
                val isDir = entryName.endsWith("/")
                entry.size = if (isDir) 0 else bytes.size.toLong()
                tar.putArchiveEntry(entry)
                if (!isDir) tar.write(bytes)
                tar.closeArchiveEntry()
            }
        }
        return out
    }

    private fun readAll(input: InputStream): ByteArray = input.use { it.readBytes() }

    @Test
    fun `zip lists nested folders and streams real file contents`() {
        val zip = createZip(
            "books.zip",
            entries = listOf(
                "top.txt" to "top",
                "folder/a.txt" to "hello",
                "folder/sub/b.bin" to "xyz",
                ".hidden" to "secret",
                "../evil.txt" to "bad",
                "folder/../escape.txt" to "bad2",
            ),
            extraDirs = listOf("folder"),
        )

        val root = reader.list(zip.absolutePath, "").getOrThrow()
        assertEquals(listOf(".hidden", "folder", "top.txt"), root.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))

        val folder = reader.list(zip.absolutePath, "folder").getOrThrow()
        assertEquals(listOf("a.txt", "sub"), folder.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))
        assertTrue(reader.stat(zip.absolutePath, "folder").getOrThrow()!!.isDirectory)
        assertFalse(reader.stat(zip.absolutePath, "folder/a.txt").getOrThrow()!!.isDirectory)
        assertEquals(5L, reader.stat(zip.absolutePath, "folder/a.txt").getOrThrow()!!.size)

        val sub = reader.list(zip.absolutePath, "folder/sub").getOrThrow()
        assertEquals(listOf("b.bin"), sub.map { it.name })
        assertEquals("xyz", String(readAll(reader.openEntryStream(zip.absolutePath, "folder/sub/b.bin").getOrThrow())))

        // 越界条目被忽略，不会出现在包内任何目录。
        assertNull(reader.stat(zip.absolutePath, "evil.txt").getOrThrow())
        assertNull(reader.stat(zip.absolutePath, "escape.txt").getOrThrow())
        assertTrue(reader.list(zip.absolutePath, "folder/a.txt").isFailure)
        assertTrue(reader.list(zip.absolutePath, "nope").isFailure)
    }

    @Test
    fun `all tar and compressed tar variants list and open entries`() {
        val entries = listOf(
            "dir/" to ByteArray(0),
            "dir/a.txt" to "alpha".toByteArray(),
            "dir/sub/b.txt" to "bravo".toByteArray(),
            "top.txt" to "top".toByteArray(),
        )
        val formats = listOf("sample.tar", "sample.tar.gz", "sample.tgz", "sample.tar.bz2", "sample.tbz2", "sample.tar.xz")
        for (name in formats) {
            val archive = if (name == "sample.tar") {
                file(name).also { createTar(it, entries) }
            } else {
                createCompressedTar(name, entries)
            }
            val root = reader.list(archive.absolutePath, "").getOrElse { throw AssertionError("$name 列根失败：$it") }
            assertEquals("$name 根目录", listOf("dir", "top.txt"), root.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))
            val dirEntries = reader.list(archive.absolutePath, "dir").getOrThrow()
            assertEquals("$name 子目录", listOf("a.txt", "sub"), dirEntries.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))
            assertEquals(
                "$name 内容",
                "bravo",
                String(readAll(reader.openEntryStream(archive.absolutePath, "dir/sub/b.txt").getOrThrow())),
            )
            val stats = reader.treeStats(archive.absolutePath, "dir").getOrThrow()
            assertEquals(10L, stats.bytes) // alpha + bravo
            assertEquals(2, stats.files)
            assertEquals(1, stats.directories)
        }
    }

    @Test
    fun `seven zarchive lists and opens entries`() {
        val archive = file("pack.7z")
        SevenZOutputFile(archive).use { out ->
            fun add(name: String, content: ByteArray, directory: Boolean = false) {
                val entry = SevenZArchiveEntry()
                entry.name = name
                if (directory) {
                    entry.isDirectory = true
                    out.putArchiveEntry(entry)
                    out.closeArchiveEntry()
                } else {
                    entry.size = content.size.toLong()
                    out.putArchiveEntry(entry)
                    out.write(content)
                    out.closeArchiveEntry()
                }
            }
            add("folder", ByteArray(0), directory = true)
            add("folder/note.txt", "seven".toByteArray())
            add("folder/sub/data.bin", byteArrayOf(1, 2, 3, 4))
        }
        val root = reader.list(archive.absolutePath, "").getOrThrow()
        assertEquals(listOf("folder"), root.map { it.name })
        val folder = reader.list(archive.absolutePath, "folder").getOrThrow()
        assertEquals(listOf("note.txt", "sub"), folder.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER))
        assertEquals("seven", String(readAll(reader.openEntryStream(archive.absolutePath, "folder/note.txt").getOrThrow())))
        assertEquals(listOf<Byte>(1, 2, 3, 4), readAll(reader.openEntryStream(archive.absolutePath, "folder/sub/data.bin").getOrThrow()).toList())
    }

    @Test
    fun `rar4 and rar5 archives list and open entries`() {
        val rar4 = "UmFyIRoHAM+QcwAADQAAAAAAAAAJl3QggCkABwAAAAcAAAACun0Zem4DYz0dMAkAIAAAAEZJTEUxLlRYVGZpbGUxDQo8d3QggCkABwAAAAcAAAAC48NfeHEDYz0dMAkAIAAAAEZJTEUyLlRYVGZpbGUyDQrEPXsAQAcA"
        val rar5 = "UmFyIRoHAQDz4YLrCwEFBwAGAQGAgIAATS800SUCAwuHAASHACC6fRl6gAAACUZJTEUxLlRYVAoDAgDwWYPlessBZmlsZTENCqOo3u8lAgMLhwAEhwAg48NfeIAAAAlGSUxFMi5UWFQKAwIAd+2G5XrLAWZpbGUyDQodd1ZRAwUEAA=="
        for ((name, b64) in listOf("v4.rar" to rar4, "v5.rar" to rar5)) {
            val archive = file(name)
            archive.writeBytes(java.util.Base64.getDecoder().decode(b64))
            val root = reader.list(archive.absolutePath, "").getOrThrow()
            assertEquals("$name 条目名", listOf("FILE1.TXT", "FILE2.TXT"), root.map { it.name }.sorted())
            assertEquals("$name 大小", listOf(7L, 7L), root.map { it.size })
            assertEquals(
                "$name 内容",
                "file1\r\n",
                String(readAll(reader.openEntryStream(archive.absolutePath, "FILE1.TXT").getOrThrow())),
            )
        }
    }

    @Test
    fun `single stream gzip bzip2 and xz archives expose one decompressed file`() {
        // GZIP with original filename in header + ISIZE trailer.
        val gz = file("notes.txt.gz")
        FileOutputStream(gz).use { fos ->
            GzipCompressorOutputStream(fos, GzipParameters().apply { setFileName("notes.txt") }).use { out ->
                out.write("hello gzip".toByteArray())
            }
        }
        val gzEntries = reader.list(gz.absolutePath, "").getOrThrow()
        assertEquals(listOf("notes.txt"), gzEntries.map { it.name })
        assertEquals(10L, gzEntries.single().size)
        assertEquals("hello gzip", String(readAll(reader.openEntryStream(gz.absolutePath, "notes.txt").getOrThrow())))

        // GZIP without header filename => strip .gz suffix.
        val plainGz = file("plain.txt.gz")
        FileOutputStream(plainGz).use { fos ->
            GzipCompressorOutputStream(fos).use { it.write("plain".toByteArray()) }
        }
        assertEquals("plain.txt", reader.list(plainGz.absolutePath, "").getOrThrow().single().name)

        // BZIP2 / XZ single stream: size is unknown at list time, measured on demand.
        val bz = file("single.txt.bz2")
        FileOutputStream(bz).use { fos ->
            BZip2CompressorOutputStream(fos).use { it.write("bzip data".toByteArray()) }
        }
        assertEquals("single.txt", reader.list(bz.absolutePath, "").getOrThrow().single().name)
        assertEquals(9L, reader.entrySize(bz.absolutePath, "single.txt").getOrThrow())
        assertEquals("bzip data", String(readAll(reader.openEntryStream(bz.absolutePath, "single.txt").getOrThrow())))

        val xz = file("single.txt.xz")
        FileOutputStream(xz).use { fos ->
            XZCompressorOutputStream(fos).use { it.write("xz data".toByteArray()) }
        }
        assertEquals("single.txt", reader.list(xz.absolutePath, "").getOrThrow().single().name)
        assertEquals(7L, reader.entrySize(xz.absolutePath, "single.txt").getOrThrow())
        assertEquals("xz data", String(readAll(reader.openEntryStream(xz.absolutePath, "single.txt").getOrThrow())))
    }

    @Test
    fun `gzip that actually wraps tar is detected as tar archive`() {
        val tarGz = createCompressedTar("renamed.gz", listOf("a.txt" to "inner".toByteArray()))
        val root = reader.list(tarGz.absolutePath, "").getOrThrow()
        assertEquals(listOf("a.txt"), root.map { it.name })
        assertEquals("inner", String(readAll(reader.openEntryStream(tarGz.absolutePath, "a.txt").getOrThrow())))
    }

    @Test
    fun `unsupported and corrupt archives fail with actionable messages`() {
        val iso = file("disk.iso").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val isoResult = reader.list(iso.absolutePath, "")
        assertTrue(isoResult.isFailure)
        assertTrue(isoResult.exceptionOrNull()!!.message!!.contains("ISO 9660"))

        val corrupt = file("broken.zip").apply { writeText("not a zip") }
        val corruptResult = reader.list(corrupt.absolutePath, "")
        assertTrue(corruptResult.isFailure)
        assertTrue(corruptResult.exceptionOrNull()!!.message!!.contains("无法读取压缩包"))

        val missing = reader.list(file("missing.zip").absolutePath, "")
        assertTrue(missing.isFailure)
        assertTrue(missing.exceptionOrNull()!!.message!!.contains("压缩包不存在"))

        assertTrue(ArchiveFormats.isSupportedName("a.ZIP"))
        assertTrue(ArchiveFormats.isSupportedName("a.rar"))
        assertTrue(ArchiveFormats.isSupportedName("a.tar.gz"))
        assertTrue(ArchiveFormats.isSupportedName("a.tgz"))
        assertTrue(ArchiveFormats.isCandidateName("a.iso"))
        assertTrue(ArchiveFormats.isSupportedName("a.iso"))
        assertEquals(ArchiveFormat.RAR, ArchiveFormats.formatOf("a.RAR"))
        assertFalse(ArchiveFormats.isCandidateName("a.txt"))
        assertNotNull(ArchiveFormats.formatOf("x.7z"))
        assertEquals(ArchiveFormat.TAR_BZ2, ArchiveFormats.formatOf("x.tar.bz2"))
        assertEquals(ArchiveFormat.TAR_XZ, ArchiveFormats.formatOf("x.txz"))
        assertEquals(ArchiveFormat.ZIP, ArchiveFormats.formatOf("app.jar"))
    }
}
