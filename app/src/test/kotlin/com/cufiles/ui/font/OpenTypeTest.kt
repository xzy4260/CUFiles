package com.cufiles.ui.font

import com.cufiles.data.FileEntry
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.open.BuiltIn
import com.cufiles.ui.open.builtIns
import com.cufiles.ui.open.identifyFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

class OpenTypeTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun names(): ByteArray {
        val words = listOf(1 to "Test", 2 to "Regular", 16 to "Test", 256 to "Weight", 257 to "Light", 9 to "张三")
        val start = 6 + words.size * 12 + 6
        val b = ByteBuffer.allocate(512).putShort(1).putShort(words.size.toShort()).putShort(start.toShort())
        var offset = 0
        for ((id, text) in words) {
            b.putShort(3).putShort(1).putShort(0x409).putShort(id.toShort()).putShort((text.length * 2).toShort()).putShort(offset.toShort())
            offset += text.length * 2
        }
        b.putShort(1).putShort(4).putShort(offset.toShort())
        for ((_, text) in words) b.put(text.toByteArray(Charsets.UTF_16BE))
        b.put("en".toByteArray(Charsets.UTF_16BE))
        return b.array().copyOf(b.position())
    }

    private fun fvar() = ByteBuffer.allocate(44).putInt(0x10000).putShort(16).putShort(2).putShort(1)
        .putShort(20).putShort(1).putShort(8).putInt(0x77676874).putInt(150 shl 16).putInt(330 shl 16)
        .putInt(700 shl 16).putShort(0).putShort(256).putShort(257).putShort(0).putInt(185 shl 16).array()

    private fun specimen(collection: Boolean = false, lastOffset: Short = 2): File {
        val b = ByteBuffer.allocate(2048)
        if (collection) b.putInt(0x74746366).putInt(0x10000).putInt(1).putInt(16)
        val tables = mapOf("head" to ByteArray(54), "name" to names(), "fvar" to fvar(), "glyf" to byteArrayOf(1, 2, 3, 4),
            "maxp" to ByteBuffer.allocate(6).putInt(0x10000).putShort(1).array(),
            "loca" to ByteBuffer.allocate(4).putShort(0).putShort(lastOffset).array(), "DSIG" to ByteArray(8))
        b.putInt(0x10000).putShort(tables.size.toShort()).putShort(64).putShort(2).putShort(48)
        var offset = b.position() + tables.size * 16
        for ((tag, data) in tables) {
            b.put(tag.toByteArray()).putInt(0).putInt(offset).putInt(data.size)
            data.copyInto(b.array(), offset)
            offset += (data.size + 3) and -4
        }
        return tmp.newFile().apply { writeBytes(b.array().copyOf(offset)) }
    }

    @Test fun `variable bounds and named instances come from fvar not a weight heuristic`() {
        val variation = OpenType(specimen(), 0).variation
        assertEquals(Axis("wght", "字重", 150f, 330f, 700f), variation.axes.single())
        assertEquals(Preset("Light", listOf(185f)), variation.presets.single())
        val matrix = fvar()
        ByteBuffer.wrap(matrix).putInt(16, 0x736c6e74).putInt(20, -12 * 65536).putInt(24, -32768).putInt(28, 0)
        val axis = readVariation(matrix, emptyMap()).axes.single()
        assertEquals(-.5f, axis.initial)
        assertEquals(-12f, axis.min)
    }

    @Test fun `bad axes lengths and inconsistent ranges are rejected`() {
        assertThrows(FontProblem::class.java) { readVariation(fvar().copyOf(43), emptyMap()) }
        val bytes = fvar()
        ByteBuffer.wrap(bytes).putInt(24, 801 shl 16)
        assertThrows(FontProblem::class.java) { readVariation(bytes, emptyMap()) }
        ByteBuffer.wrap(bytes).putShort(8, (-1).toShort())
        assertThrows(FontProblem::class.java) { readVariation(bytes, emptyMap()) }
    }

    @Test fun `language tags and untouched variable name IDs survive Unicode edits`() {
        val edited = FontNames(names()).rewrite(mapOf(1 to "云端 𠀀", 2 to "细体", 9 to "", 5 to "Version 1.1"))
        val actual = FontNames(edited).values
        assertEquals("云端 𠀀", actual[1]); assertEquals(actual[1], actual[16]); assertEquals("细体", actual[2])
        assertFalse(9 in actual); assertEquals("Version 1.1", actual[5]); assertEquals("Light", actual[257])
        assertArrayEquals("en".toByteArray(Charsets.UTF_16BE), edited.takeLast(4).toByteArray())
    }

    @Test fun `invalid postscript names and empty family cannot be written`() {
        val n = FontNames(names())
        for (bad in listOf("My Font", "中文", "a".repeat(64), "invalid/PS", "", "F[1]")) {
            assertThrows(FontProblem::class.java) { n.rewrite(mapOf(6 to bad)) }
        }
        assertThrows(FontProblem::class.java) { n.rewrite(mapOf(1 to " ")) }
        assertEquals("Test-Bold", FontNames(n.rewrite(mapOf(6 to "Test-Bold"))).values[6])
    }

    @Test fun `collection extraction yields a valid standalone checksum and retains outlines and VF`() {
        val src = specimen(true)
        val before = src.readBytes()
        val face = OpenType(src, 0)
        val out = tmp.newFile()
        face.export(out, mapOf(1 to "Different", 8 to "Studio"))
        val bytes = out.readBytes()
        assertEquals(0, bytes.size % 4)
        val buf = ByteBuffer.wrap(bytes)
        var checksum = 0
        while (buf.hasRemaining()) checksum += buf.int
        assertEquals(0xb1b0afba.toInt(), checksum)
        assertEquals(0x10000, buf.getInt(0)); assertEquals(6, buf.getShort(4).toInt())
        val exported = OpenType(out, 0)
        assertEquals(face.variation, exported.variation)
        assertEquals("Studio", exported.names?.values?.get(8)); assertEquals("TrueType", exported.outline)
        assertArrayEquals(before, src.readBytes())
        assertThrows(FontProblem::class.java) { face.export(src, emptyMap()) }
    }

    @Test fun `invalid final loca offset prevents exporting a truncated glyph table`() {
        val font = OpenType(specimen(lastOffset = 120), 0)
        val dest = tmp.newFile()
        assertThrows(FontProblem::class.java) { font.export(dest, mapOf(1 to "Renamed")) }
        assertEquals(0L, dest.length())
    }

    @Test fun `truncated names offset overruns duplicate tables and bad face indices fail safely`() {
        val file = specimen(true)
        assertThrows(FontProblem::class.java) { OpenType(file, 1) }
        val b = file.readBytes()
        ByteBuffer.wrap(b).putInt(36, Int.MAX_VALUE); file.writeBytes(b)
        assertThrows(FontProblem::class.java) { OpenType(file, 0) }
        val normal = specimen()
        val duplicate = normal.readBytes()
        ByteBuffer.wrap(duplicate).putInt(28, 0x68656164); normal.writeBytes(duplicate)
        assertThrows(FontProblem::class.java) { OpenType(normal, 0) }
        assertThrows(FontProblem::class.java) { FontNames(names().copyOf(20)) }
    }

    @Test fun `supplementary characters and literal or hexadecimal lookup do not split surrogates`() {
        val units = codePoints("A永😀𠀀")
        assertArrayEquals(intArrayOf(65, 0x6c38, 0x1f600, 0x20000), units)
        assertArrayEquals(intArrayOf(0x6c38, 0x20000), filterCharacters(units, "汉字", ""))
        assertArrayEquals(intArrayOf(0x1f600), filterCharacters(units, "全部", "U+1f600"))
        assertArrayEquals(intArrayOf(0x6c38, 65), filterCharacters(units, "全部", "永A永B"))
        assertTrue(filterCharacters(units, "全部", "U+110000").isEmpty())
    }

    @Test fun `binary font signatures take priority over misleading file type and title`() {
        for (magic in listOf("\u0000\u0001\u0000\u0000", "OTTO", "ttcf", "wOFF", "wOF2")) {
            val header = ByteBuffer.allocate(48).put(magic.toByteArray()).putInt(0x10000).putInt(1).array()
            val format = identifyFile("bad.txt", "text/plain", null, header)
            assertEquals(FileKind.FONT, format.kind)
            assertEquals(BuiltIn.FONT, builtIns(FileEntry("a", "bad.txt", "/bad.txt", false, 0, 0, false), format).first())
        }
        assertNull(fontSignature("true or false?".toByteArray()))
    }

    @Test fun `browser and manual picker use the same font candidates without taking folders`() {
        for (ext in listOf("TTF", "otf", "OTC", "ttc", "vf", "woff", "woff2", "eot", "pfb", "BDF", "pcf")) {
            val item = FileEntry("x", "item.$ext", "/item.$ext", false, 1, 0, false)
            assertTrue(fontCandidate(item)); assertEquals(BuiltIn.FONT, builtIns(item).first())
            assertFalse(fontCandidate(item.copy(isDirectory = true)))
            assertFalse(BuiltIn.FONT in builtIns(item.copy(name = "x.pdf")))
        }
    }
}
