package com.cufiles.data

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackingLevelsTest {
    @get:Rule val tmp = TemporaryFolder()
    @After fun clear() = ArchivePasswords.clear()

    @Test fun `format levels match encoder methods and memory constraints`() {
        fun options(f: PackingFormat, password: Boolean = false) = f.levels(password, 2048L shl 20).map { it.preset }
        for (f in listOf(PackingFormat.ZIP, PackingFormat.ZIPX)) {
            assertEquals(listOf(-1) + (1..9), options(f))
            assertEquals(listOf(-1, 1, 3, 5, 9), options(f, true))
        }
        for (f in listOf(PackingFormat.BZ2, PackingFormat.TBZ)) assertEquals((1..9).toList(), options(f))
        for (f in listOf(PackingFormat.SEVEN, PackingFormat.XZ, PackingFormat.TXZ)) {
            assertEquals((-1..9).toList(), options(f))
            assertFalse(PackingLevel.HIGH in f.levels(false, 96L shl 20))
            assertTrue(PackingLevel.STORE in f.levels(false, 96L shl 20))
        }
        for (f in listOf(PackingFormat.RAR, PackingFormat.TAR, PackingFormat.ISO)) assertEquals(listOf(-1), options(f))
    }

    private fun pack(format: PackingFormat, level: PackingLevel, data: File, secret: String? = null): File = runBlocking {
        val target = File(tmp.root, "${format.name}-${level.name}-${secret != null}${format.suffix}")
        val request = PackRequest(listOf(data), target, format, level, false)
        Compression.create(request, secret?.toCharArray()) {}
        val reader = ArchiveReader()
        if (secret != null) ArchivePasswords.unlock(target.path, secret.toCharArray()).getOrThrow()
        val path = reader.list(target.path, "").getOrThrow().single().path
        assertArrayEquals(data.readBytes(), reader.openEntryStream(target.path, path).getOrThrow().use { it.readBytes() })
        target
    }

    @Test fun `store writes uncompressed payloads and preserves encrypted store`() {
        val f = tmp.newFile("source").apply { writeBytes(ByteArray(288017) { (it % 237).toByte() }) }
        for (fmt in PackingFormat.entries.filter { PackingLevel.STORE in it.levels(false) }) {
            val store = pack(fmt, PackingLevel.STORE, f)
            assertTrue(fmt.name, store.length() >= f.length())
            if (fmt.password) assertTrue(pack(fmt, PackingLevel.STORE, f, "audio90").length() >= f.length())
            if (fmt == PackingFormat.ZIP || fmt == PackingFormat.ZIPX) java.util.zip.ZipFile(store).use {
                assertEquals(java.util.zip.ZipEntry.STORED, it.entries().nextElement().method)
            }
            if (PackingLevel.FAST in fmt.levels(false)) assertTrue(pack(fmt, PackingLevel.FAST, f).length() < f.length())
        }
    }

    @Test fun `bz2 rejects direct storage instead of ignoring the setting`() {
        val source = tmp.newFile("data").apply { writeText("initial") }
        for (format in listOf(PackingFormat.BZ2, PackingFormat.TBZ)) {
            assertTrue(runCatching { pack(format, PackingLevel.STORE, source) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertEquals("initial", source.readText())
    }
}
