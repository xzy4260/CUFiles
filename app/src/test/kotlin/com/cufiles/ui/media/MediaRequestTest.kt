package com.cufiles.ui.media

import com.cufiles.core.ArchivePaths
import com.cufiles.data.FileEntry
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.open.BuiltIn
import com.cufiles.ui.open.builtIns
import com.cufiles.ui.open.identifyFile
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MediaRequestTest {
    private fun item(name: String) = FileEntry(name, name, "/test/$name", false, 25L, 0, false)

    @Test fun `playlist preserves pane order and skips folders broken links and unrelated formats`() {
        val a = item("z.tiff")
        val b = item("a.svg")
        val c = item("v.mkv")
        val pane = listOf(a, item("b.jpg").copy(isDirectory = true), c, item("x.png").copy(linkBroken = true), b)
        assertEquals(listOf(a, b), MediaRequest.browser(b, pane).playlist())
        assertEquals(listOf(c), MediaRequest.browser(c, pane).playlist())
        assertEquals(BuiltIn.IMAGE, builtIns(b).first())
        assertEquals(BuiltIn.VIDEO, builtIns(c).first())
    }

    @Test fun `archive members remain single until another member is explicitly opened`() {
        val entry = item("x.png").copy(path = ArchivePaths.encode("/test/photos.zip", "x.png"))
        assertEquals(listOf(entry), MediaRequest.browser(entry, listOf(entry, item("y.jpg"))).playlist())
    }

    @Test fun `file signatures override unrelated extensions and keep TypeScript separate from MPEG transport streams`() {
        fun read(header: String) = identifyFile("foo.txt", "text/plain", null, header.toByteArray(Charsets.ISO_8859_1))
        assertEquals(FileKind.IMAGE, read("II*\u0000").kind)
        assertEquals(FileKind.IMAGE, read("<svg viewBox='0 0 2 2'/>").kind)
        assertEquals(FileKind.VIDEO, read("\u001aE\u00df\u00a3webm").kind)
        assertEquals("flv", read("FLV\u0001").extension)
        val ts = ByteArray(564).apply { this[0] = 71; this[188] = 71; this[376] = 71 }
        assertEquals(FileKind.VIDEO, identifyFile("film.ts", null, null, ts).kind)
        assertNotEquals(FileKind.VIDEO, identifyFile("code.ts", null, null, "let n = 1".toByteArray()).kind)
    }

    @Test fun `information providers are isolated deduplicated and receive a fresh read stream`() = runBlocking {
        val doc = MediaDocument(MediaKind.IMAGE, "x.png", "image/png", "png", 1, null, "test") {
            ByteArrayInputStream(byteArrayOf(7))
        }
        val added = MediaInfoGroup("自定义", mapOf("来源" to "测试"))
        fun provider(key: String, fail: Boolean) = object : MediaInfoProvider {
            override val id = key
            override fun supports(document: MediaDocument) = document.mimeType == "image/png"
            override suspend fun inspect(document: MediaDocument): List<MediaInfoGroup> {
                assertEquals(7, document.openStream().use { it.read() })
                assertEquals(1920, document.properties.width)
                assertEquals(1, document.schemaVersion)
                if (fail) error("optional provider unavailable")
                return listOf(added)
            }
        }
        val good = provider("a", false)
        val groups = additionalInformation(PreparedMedia(File("nonexistent"), doc, null), listOf(provider("b", true), good, good),
            MediaProperties(width = 1920, height = 1080))
        assertEquals(listOf(added), groups)
    }
}
