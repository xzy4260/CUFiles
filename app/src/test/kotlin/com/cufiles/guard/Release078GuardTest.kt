package com.cufiles.guard

import com.cufiles.data.FileEntry
import com.cufiles.data.MimeTypes
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.components.FileTypeCatalog
import com.cufiles.ui.components.fileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.78 守门：
 * - 复制/移动/删除详情弹窗完成态「已复制 x 项…」与「从…到…」之间不再有被
 *   SpaceBetween 拉开的大片空白（块间固定间距，底部提示紧贴路径卡片）；
 * - 文件类型图标识别大幅扩充（550+ 扩展名，20 个大类），图标/颜色由同一个 fileKind 决定。
 */
class Release078GuardTest {

    private fun repoRoot(): File {
        val cwd = File(System.getProperty("user.dir"))
        return listOf(cwd, File(cwd, "..")).firstOrNull {
            File(it, "app/src/main/kotlin/com/cufiles/ui/components/FileTypeIcons.kt").isFile
        } ?: error("找不到仓库根目录")
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText()

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inBlock = false
        while (i < source.length) {
            if (inBlock) {
                if (source.startsWith("*/", i)) {
                    inBlock = false
                    i += 2
                } else {
                    i++
                }
            } else if (source.startsWith("/*", i)) {
                inBlock = true
                i += 2
            } else if (source.startsWith("//", i)) {
                val nl = source.indexOf('\n', i)
                if (nl < 0) break
                out.append('\n')
                i = nl + 1
            } else {
                out.append(source[i])
                i++
            }
        }
        return out.toString()
    }

    private fun entry(name: String, mimeType: String? = null): FileEntry = FileEntry(
        id = name,
        name = name,
        path = "/tmp/$name",
        isDirectory = false,
        size = 1L,
        lastModified = 0L,
        hidden = false,
        mimeType = mimeType,
    )

    @Test
    fun `finished transfer detail panel no longer spreads result and path cards apart`() {
        val panel = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        val content = panel.substringAfter("internal fun CuTransferDetailContent(")
            .substringBefore("internal const val TransferDetailHoldMillis")
        assertFalse("不再依靠 SpaceBetween 撑开窗口", content.contains("Arrangement.SpaceBetween"))
        assertTrue("完成后在属性行中呈现结果", content.contains("PropertyRow(\"结果\", status"))
        assertFalse("内容没有最小高度占位", Regex("""\.heightIn\(\s*min\s*=""").containsMatchIn(content))
        assertTrue("删除没有空进度条", content.contains("if (!op.delete &&") && content.contains("progress = animatedProgress"))
        assertTrue("完成后底部提示不渲染（仅运行中有）", content.contains("if (finished == null) {"))
    }

    @Test
    fun `file type catalog covers hundreds of extensions without overlap`() {
        val catalog = FileTypeCatalog
        val total = catalog.all.size
        assertTrue("扩充后的扩展名应 ≥ 500（实际 $total）", total >= 500)
        // 各大类必须互斥：同一个扩展名不能同时属于两个集合。
        val sets = listOf(
            "image" to catalog.image, "video" to catalog.video, "audio" to catalog.audio,
            "presentation" to catalog.presentation, "web" to catalog.web, "code" to catalog.code,
            "document" to catalog.document, "ebook" to catalog.ebook, "archive" to catalog.archive,
            "package" to catalog.packageInstaller, "key" to catalog.key, "subtitle" to catalog.subtitle,
            "playlist" to catalog.playlist, "email" to catalog.email, "contacts" to catalog.contacts,
            "link" to catalog.link, "font" to catalog.font, "database" to catalog.database,
        )
        for (i in sets.indices) for (j in i + 1 until sets.size) {
            val overlap = sets[i].second intersect sets[j].second
            assertTrue("扩展名分类重叠：${sets[i].first} ∩ ${sets[j].first} = $overlap", overlap.isEmpty())
        }
        // 抽查各常见扩展名分类。
        val expected = mapOf(
            "jpg" to FileKind.IMAGE, "heic" to FileKind.IMAGE, "webp" to FileKind.IMAGE, "psd" to FileKind.IMAGE,
            "mp4" to FileKind.VIDEO, "mkv" to FileKind.VIDEO, "flv" to FileKind.VIDEO, "m2ts" to FileKind.VIDEO,
            "mp3" to FileKind.AUDIO, "flac" to FileKind.AUDIO, "opus" to FileKind.AUDIO, "dsf" to FileKind.AUDIO,
            "pdf" to FileKind.DOCUMENT, "docx" to FileKind.DOCUMENT, "xlsx" to FileKind.DOCUMENT, "md" to FileKind.DOCUMENT,
            "pptx" to FileKind.PRESENTATION, "odp" to FileKind.PRESENTATION, "dps" to FileKind.PRESENTATION,
            "html" to FileKind.WEB, "htm" to FileKind.WEB, "php" to FileKind.WEB,
            "kt" to FileKind.CODE, "py" to FileKind.CODE, "ts" to FileKind.CODE, "json" to FileKind.CODE, "yaml" to FileKind.CODE,
            "zip" to FileKind.ARCHIVE, "7z" to FileKind.ARCHIVE, "xz" to FileKind.ARCHIVE, "iso" to FileKind.ARCHIVE,
            "apk" to FileKind.PACKAGE, "xapk" to FileKind.PACKAGE, "ipa" to FileKind.PACKAGE,
            "epub" to FileKind.EBOOK, "mobi" to FileKind.EBOOK, "cbz" to FileKind.EBOOK,
            "pem" to FileKind.KEY, "p12" to FileKind.KEY, "kdbx" to FileKind.KEY,
            "srt" to FileKind.SUBTITLE, "ass" to FileKind.SUBTITLE, "vtt" to FileKind.SUBTITLE,
            "m3u" to FileKind.PLAYLIST, "pls" to FileKind.PLAYLIST,
            "eml" to FileKind.EMAIL, "msg" to FileKind.EMAIL,
            "vcf" to FileKind.CONTACTS, "ics" to FileKind.CONTACTS,
            "url" to FileKind.LINK, "lnk" to FileKind.LINK,
            "ttf" to FileKind.FONT, "woff2" to FileKind.FONT,
            "db" to FileKind.DATABASE, "sqlite" to FileKind.DATABASE, "accdb" to FileKind.DATABASE,
            "zzzunknown" to FileKind.UNKNOWN, "" to FileKind.UNKNOWN,
        )
        for ((ext, kind) in expected) {
            assertEquals("扩展名 .$ext 分类错误", kind, FileTypeCatalog.kindOfExtension(ext))
        }
    }

    @Test
    fun `file entry kind uses extension first then mime then inferred mime`() {
        assertEquals(FileKind.IMAGE, fileKind(entry("photo.heic")))
        assertEquals(FileKind.PRESENTATION, fileKind(entry("slides.pptx")))
        assertEquals(FileKind.CODE, fileKind(entry("build.gradle.kts")))
        assertEquals(FileKind.EBOOK, fileKind(entry("book.epub")))
        assertEquals(FileKind.KEY, fileKind(entry("server.pem")))
        assertEquals(FileKind.SUBTITLE, fileKind(entry("movie.ass")))
        // 未知扩展名但给出 MIME ⇒ 用 MIME。
        assertEquals(FileKind.IMAGE, fileKind(entry("blob.dat", mimeType = "image/png")))
        // 未填 mimeType 的构造点（旧测试 / 存档）也按文件名推断。
        assertEquals(FileKind.PRESENTATION, fileKind(entry("slides.odp")))
        assertEquals(FileKind.FONT, fileKind(entry("font.woff2")))
        // 目录恒为 DIRECTORY。
        val dir = FileEntry("d", "Folder.png", "/tmp/Folder.png", isDirectory = true, size = -1, lastModified = 0, hidden = false)
        assertEquals(FileKind.DIRECTORY, fileKind(dir))
    }

    @Test
    fun `mime table is extended and still returns null for unknown`() {
        val mime = MimeTypes
        assertEquals("image/heic", mime.of("a.HEIC"))
        assertEquals("application/vnd.oasis.opendocument.presentation", mime.of("a.odp"))
        assertEquals("application/epub+zip", mime.of("a.epub"))
        assertEquals("application/x-pkcs12", mime.of("a.p12"))
        assertEquals("font/woff2", mime.of("a.woff2"))
        assertEquals("application/vnd.sqlite3", mime.of("a.sqlite"))
        assertTrue("MimeTypes 已知扩展名应 ≥ 200（实际 ${mime.knownExtensions().size}）", mime.knownExtensions().size >= 200)
        assertEquals(null, mime.of("noext"))
        assertEquals(null, mime.of("x.zzzunknown"))
    }

    @Test
    fun `file icons and tints are driven by the shared file kind`() {
        val icons = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuIcons.kt"))
        val symbolFn = icons.substringAfter("fun fileTypeSymbol(").substringBefore("fun fileTypeTint(")
        val tintFn = icons.substringAfter("fun fileTypeTint(").substringBefore("object CuSymbols")
        assertTrue("图标选择走 fileKind(entry)", symbolFn.contains("when (fileKind(entry))"))
        assertTrue("颜色选择同样走 fileKind(entry)", tintFn.contains("when (fileKind(entry))"))
        for (kind in listOf("PRESENTATION", "WEB", "CODE", "PACKAGE", "EBOOK", "KEY", "SUBTITLE", "PLAYLIST", "EMAIL", "CONTACTS", "LINK", "FONT", "DATABASE", "UNKNOWN")) {
            assertTrue("fileTypeSymbol 缺少 $kind 分支", symbolFn.contains("FileKind.$kind"))
            assertTrue("fileTypeTint 缺少 $kind 分支", tintFn.contains("FileKind.$kind"))
        }
        val catalogSrc = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/FileTypeIcons.kt"))
        assertTrue("未知扩展名回退 MimeTypes.of 推断", catalogSrc.contains("FileTypeCatalog.kindOfMime(MimeTypes.of(entry.name))"))
    }
}
