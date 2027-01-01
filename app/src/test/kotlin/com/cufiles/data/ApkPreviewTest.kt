package com.cufiles.data

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ApkPreviewTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `an unreadable split set cannot create paths from member names or retain temporary files`() = runBlocking {
        val cache = tmp.newFolder("cache")
        val file = tmp.newFile("broken.apks")
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("../bad.apk")); zip.write(byteArrayOf(1, 2, 3)); zip.closeEntry()
            zip.putNextEntry(ZipEntry("base.apk")); zip.write(byteArrayOf(4, 5, 6)); zip.closeEntry()
        }
        try {
            withApkFiles(file, "APKS", cache) { fail("must not accept an APK without a manifest") }
            fail("expected missing main package")
        } catch (_: java.io.IOException) { }
        assertFalse(tmp.root.resolve("bad.apk").exists())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun `duplicate prompt and coexistence never overwrite existing names`() {
        val folder = tmp.newFolder("Download")
        fun save(policy: IconConflict, value: Int) = IconExport.save(folder, "示例应用", policy) { it.write(value) }
        val original = save(IconConflict.ASK, 1)!!
        assertEquals("示例应用.png", original.name)
        assertNull(save(IconConflict.ASK, 2))
        assertEquals("示例应用（1）.png", save(IconConflict.KEEP_BOTH, 3)!!.name)
        assertEquals("示例应用（2）.png", save(IconConflict.KEEP_BOTH, 4)!!.name)
        assertArrayEquals(byteArrayOf(1), original.readBytes())
        assertEquals(original, save(IconConflict.REPLACE, 5))
        assertArrayEquals(byteArrayOf(5), original.readBytes())
        assertArrayEquals(byteArrayOf(3), File(folder, "示例应用（1）.png").readBytes())
    }

    @Test fun `write failure keeps original and discards temporary file`() {
        val folder = tmp.newFolder("Download")
        val original = File(folder, "sample.png").apply { writeText("existing") }
        assertTrue(runCatching {
            IconExport.save(folder, "sample", IconConflict.REPLACE) { it.write(3); throw IOException("disk full") }
        }.isFailure)
        assertEquals("existing", original.readText())
        assertEquals(listOf(original), folder.listFiles()!!.toList())
    }

    @Test fun `unsafe or empty labels stay inside the chosen download folder`() {
        for (label in listOf("../bad", "../..", "x\\bad", " \u202E", "\u0000foo", "字".repeat(700), "   ")) {
            val name = IconExport.name(label)
            assertFalse('/' in name || '\\' in name || '\u0000' in name || '\u202E' in name)
            assertTrue(name.endsWith(".png") && name.length > 4 && name.toByteArray().size < 240)
        }
    }

    @Test fun `debug certificate marker is independent of app name and protection hints`() {
        assertTrue(ApkInspector.isDebug("CN=Android Debug,O=Android,C=US"))
        assertTrue(ApkInspector.isDebug("C=US, O=Android, CN=Android Debug"))
        assertFalse(ApkInspector.isDebug("CN=Android Debugging,O=Android"))
        assertFalse(ApkInspector.isDebug("CN=Release,O=Android Debug"))
        assertEquals("未发现常见加固特征", ApkInspector.protection(setOf("libcufiles_audio.so"), "com.cufiles.App"))
        assertTrue(ApkInspector.protection(setOf("libjiagu.so"), null).contains("360"))
        assertTrue(ApkInspector.protection(emptySet(), "com.secneo.apkwrapper.ApplicationWrapper").contains("疑似"))
    }

    @Test fun `text XML handles special characters and literal replacements without touching names`() {
        val dest = tmp.newFile("strings.xml")
        val rows = listOf(ApkText("sample", "A & B <1> sample"), ApkText("second", "unchanged"))
        ApkTools.writeXml(dest, rows, emptyMap(), "sample" to "示例")
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(dest).getElementsByTagName("string")
        assertEquals("sample", nodes.item(0).attributes.getNamedItem("name").nodeValue)
        assertEquals("\"A & B <1> 示例\"", nodes.item(0).textContent)
        assertEquals("\"unchanged\"", nodes.item(1).textContent)
        ApkTools.writeXml(dest, rows, mapOf("second" to "新文本"))
        assertTrue(dest.readText().contains("新文本"))
    }

    @Test fun `resource analysis groups equal files but excludes empty and same length differences`() = runBlocking {
        val apk = tmp.newFile("sample.apk")
        ZipOutputStream(apk.outputStream()).use { zip ->
            listOf("same", "diff", "", "same", "").forEachIndexed { i, text ->
                zip.putNextEntry(ZipEntry("res/file$i")); zip.write(text.toByteArray()); zip.closeEntry()
            }
        }
        val entries = ApkTools.entries(apk)
        val groups = ApkTools.repeated(apk, entries)
        assertEquals(listOf("res/file0", "res/file3"), groups.single().map { it.name })
        assertEquals("RES 资源", ApkTools.group(entries.first().name))
    }

    @Test fun `tool exports preserve an existing file and clean partial writes on failure`() = runBlocking {
        val folder = tmp.newFolder("Download")
        val original = File(folder, "test.apk").apply { writeText("existing") }
        val saved = ApkTools.publish(folder, "test", ".apk") { it.writeText("copy") }
        assertEquals("test（1）.apk", saved.name)
        assertEquals("existing", original.readText())
        assertTrue(runCatching { ApkTools.publish(folder, "test", ".txt") { it.writeText("partial"); error("fail") } }.isFailure)
        assertEquals(setOf(original, saved), folder.listFiles()!!.toSet())
    }

    @Test fun `dex panel counts valid headers and skips incomplete entries`() {
        val apk = tmp.newFile("dex.apk")
        val header = java.nio.ByteBuffer.allocate(112).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
            put("dex\n035\u0000".toByteArray()); putInt(40, 0x12345678); putInt(96, 12); putInt(88, 1020); putInt(80, 54)
        }.array()
        ZipOutputStream(apk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes2.dex")); zip.write(header); zip.closeEntry()
            zip.putNextEntry(ZipEntry("classes.dex")); zip.write(header.copyOf(16)); zip.closeEntry()
        }
        assertEquals(listOf(DexSummary("classes2.dex", 112L, 12, 1020, 54)), ApkTools.dex(apk))
    }

    @Test fun `png recompression preserves every pixel and rejects broken input`() {
        val image = java.awt.image.BufferedImage(190, 180, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        for (x in 0 until image.width) for (y in 0 until image.height) image.setRGB(x, y, (x shl 24) or 0x5049ff)
        val buffer = java.io.ByteArrayOutputStream()
        val png = javax.imageio.ImageIO.getImageWritersByFormatName("PNG").next()
        javax.imageio.ImageIO.createImageOutputStream(buffer).use { stream ->
            png.output = stream
            val params = png.defaultWriteParam.apply { compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT; compressionQuality = 1f }
            png.write(null, javax.imageio.IIOImage(image, null, null), params)
        }
        png.dispose()
        val original = buffer.toByteArray()
        val smaller = PngResource.recompress(original)!!
        assertTrue(smaller.size < original.size)
        val copy = javax.imageio.ImageIO.read(smaller.inputStream())
        assertArrayEquals(image.getRGB(0, 0, 190, 180, null, 0, 190), copy.getRGB(0, 0, 190, 180, null, 0, 190))
        original[28] = (original[28].toInt() xor 1).toByte()
        assertNull(PngResource.recompress(original))
        assertNull(PngResource.recompress(smaller.copyOf(60)))
    }
}
