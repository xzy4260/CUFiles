package com.cufiles.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 排序 / 过滤 / 存储路径判定的纯函数测试。 */
class FileSorterFilterTest {

    private fun dir(name: String, modified: Long = 0L) = FileEntry(
        id = "/root/$name",
        name = name,
        path = "/root/$name",
        isDirectory = true,
        size = -1L,
        lastModified = modified,
        hidden = name.startsWith("."),
    )

    private fun file(name: String, size: Long, modified: Long = 0L) = FileEntry(
        id = "/root/$name",
        name = name,
        path = "/root/$name",
        isDirectory = false,
        size = size,
        lastModified = modified,
        hidden = name.startsWith("."),
        mimeType = MimeTypes.of(name),
    )

    private val alpha = file("alpha.txt", 300L, 30L)
    private val bravo = file("Bravo.PNG", 100L, 10L)
    private val charlie = file("charlie.zip", 500L, 20L)
    private val zulu = dir("Zulu")
    private val abc = dir("abc")
    private val hiddenFile = file(".hidden.log", 1L, 0L)

    private val sample = listOf(alpha, bravo, charlie, zulu, abc, hiddenFile)

    @Test fun `name order places digit and Latin prefixes before pinyin for files and folders`() {
        val names = listOf("1DMP", "123云盘", "AGC.8.4", "AndVM", "AppMarket", "Brotato", "com.tencent.game",
            "DLManager", "GT远程", "KuGouMusic", "MengNiang", "MiDrive", "MusicRW", "Nearby Sharing", "netease",
            "Operit", "QQ", "shrimpsend", "WeiXin", "暮光", "微信输入法", "只音")
        val entries = names.reversed().flatMap { listOf(file(it, 1), dir(it)) }
        assertEquals(names + names, FileSorter.sort(entries, SortOrder.DEFAULT).map { it.name })
        assertEquals(names.reversed() + names.reversed(), FileSorter.sort(entries, SortOrder(direction = SortDirection.DESC)).map { it.name })
        val numbered = listOf("IMG2", "img02", "IMG10", "IMG123456789012345678901234567890")
        assertEquals(numbered, FileSorter.sort(numbered.reversed().map { file(it, 1) }, SortOrder.DEFAULT).map { it.name })
    }

    @Test
    fun `sort by name keeps folders first and compares case-insensitively`() {
        val sorted = FileSorter.sort(sample, SortOrder(field = SortField.NAME, direction = SortDirection.ASC))
        assertEquals(listOf("abc", "Zulu", ".hidden.log", "alpha.txt", "Bravo.PNG", "charlie.zip"), sorted.map { it.name })
    }

    @Test
    fun `sort by name descending still keeps folders on top`() {
        val sorted = FileSorter.sort(sample, SortOrder(field = SortField.NAME, direction = SortDirection.DESC))
        assertEquals(listOf("Zulu", "abc"), sorted.take(2).map { it.name })
        assertEquals("charlie.zip", sorted[2].name)
        assertEquals(alpha, sorted.last { it.name == "alpha.txt" })
    }

    @Test fun `Chinese names follow pinyin in both directions within each group`() {
        val entries = listOf(dir("只读"), file("只读.txt", 1), dir("暮色"), dir("北京"), file("暮色.txt", 1), dir("苹果"))
        assertEquals(listOf("北京", "暮色", "苹果", "只读", "暮色.txt", "只读.txt"),
            FileSorter.sort(entries, SortOrder.DEFAULT).map { it.name })
        assertEquals(listOf("只读", "苹果", "暮色", "北京", "只读.txt", "暮色.txt"),
            FileSorter.sort(entries, SortOrder(direction = SortDirection.DESC)).map { it.name })
    }

    @Test
    fun `sort by size descending orders files but folders stay first`() {
        val sorted = FileSorter.sort(sample, SortOrder(field = SortField.SIZE, direction = SortDirection.DESC))
        assertEquals(listOf("abc", "Zulu"), sorted.take(2).map { it.name })
        assertEquals(listOf("charlie.zip", "alpha.txt", "Bravo.PNG", ".hidden.log"), sorted.drop(2).map { it.name })
    }

    @Test
    fun `sort by time ascending orders files`() {
        val sorted = FileSorter.sort(sample, SortOrder(field = SortField.TIME, direction = SortDirection.ASC))
        assertEquals(listOf(".hidden.log", "Bravo.PNG", "charlie.zip", "alpha.txt"), sorted.drop(2).map { it.name })
    }

    @Test
    fun `sort by type groups by extension`() {
        val sorted = FileSorter.sort(sample, SortOrder(field = SortField.TYPE, direction = SortDirection.ASC))
        val fileNames = sorted.drop(2).map { it.name }
        assertEquals("扩展名顺序：log < png < txt < zip", listOf(".hidden.log", "Bravo.PNG", "alpha.txt", "charlie.zip"), fileNames)
    }

    @Test
    fun `foldersFirst disabled mixes folders and files`() {
        val sorted = FileSorter.sort(
            sample,
            SortOrder(field = SortField.NAME, direction = SortDirection.ASC, foldersFirst = false),
        )
        assertEquals(listOf(".hidden.log", "abc", "alpha.txt", "Bravo.PNG", "charlie.zip", "Zulu"), sorted.map { it.name })
    }

    @Test
    fun `sort does not mutate the input list`() {
        val input = sample.toList()
        FileSorter.sort(input, SortOrder(field = SortField.SIZE))
        assertEquals(sample, input)
    }

    @Test
    fun `sort order toggle flips direction on the same field`() {
        val base = SortOrder()
        val toggled = base.toggle(SortField.NAME)
        assertEquals(SortDirection.DESC, toggled.direction)
        assertEquals(SortField.NAME, toggled.field)

        val other = base.toggle(SortField.SIZE)
        assertEquals(SortField.SIZE, other.field)
        assertEquals("换字段时方向回到升序", SortDirection.ASC, other.direction)
    }

    @Test
    fun `filter hides dot files by default`() {
        val result = FileFilter.filter(sample, ListFilter.DEFAULT)
        assertFalse(result.any { it.name == ".hidden.log" })
        assertEquals(5, result.size)
    }

    @Test
    fun `filter can show hidden entries`() {
        val result = FileFilter.filter(sample, ListFilter(showHidden = true))
        assertTrue(result.any { it.name == ".hidden.log" })
        assertEquals(6, result.size)
    }

    @Test
    fun `filter by keyword is case insensitive`() {
        val result = FileFilter.filter(sample, ListFilter(keyword = "ALPH"))
        assertEquals(listOf(alpha), result)
        assertTrue(FileFilter.matchesKeyword(alpha, "ALPH"))
        assertFalse(FileFilter.matchesKeyword(alpha, "zzz"))
    }

    @Test
    fun `filter by extension keeps directories`() {
        val result = FileFilter.filter(sample, ListFilter(extensions = setOf("png")))
        assertEquals(listOf("Bravo.PNG"), result.filter { !it.isDirectory }.map { it.name })
        assertTrue("目录不应被扩展名过滤掉", result.any { it.isDirectory })
    }

    @Test
    fun `filter directoriesOnly drops files`() {
        val result = FileFilter.filter(sample, ListFilter(directoriesOnly = true))
        assertEquals(listOf(zulu, abc), result)
        assertTrue(ListFilter(directoriesOnly = true).isActive)
    }

    @Test
    fun `filter normalize extensions lowercases and strips dots`() {
        assertEquals(setOf("png", "zip"), FileFilter.normalizeExtensions(listOf(" .PNG ", "zip", "")))
    }

    @Test
    fun `filter combined conditions apply together`() {
        val result = FileFilter.filter(
            sample,
            ListFilter(keyword = "alpha", extensions = setOf("txt"), showHidden = true),
        )
        assertEquals(listOf(alpha), result)
    }

    @Test
    fun `mime types are inferred for common extensions`() {
        assertEquals("image/png", MimeTypes.of("Bravo.PNG"))
        assertEquals("video/mp4", MimeTypes.of("clip.mp4"))
        assertEquals("audio/mpeg", MimeTypes.of("song.mp3"))
        assertEquals("application/pdf", MimeTypes.of("doc.pdf"))
        assertNull(MimeTypes.of("README"))
        assertNull(MimeTypes.of("noext."))
    }

    @Test
    fun `entry extension is empty for directories`() {
        assertEquals("", zulu.extension)
        assertEquals("txt", alpha.extension)
        assertEquals("300 B", alpha.displaySize())
        assertEquals("", zulu.displaySize())
    }

    @Test
    fun `human size formatting scales units`() {
        assertEquals("512 B", humanSize(512))
        assertEquals("1.0 KB", humanSize(1024))
        assertEquals("1.5 KB", humanSize(1536))
        assertEquals("1.0 MB", humanSize(1024L * 1024L))
        assertEquals("", humanSize(-1))
    }

    @Test
    fun `storage paths canonicalize aliases`() {
        assertEquals("/storage/emulated/0/DCIM", StoragePaths.canonical("/sdcard/DCIM"))
        assertEquals("/storage/emulated/0", StoragePaths.canonical("/storage/self/primary"))
        assertTrue(StoragePaths.isOnPrimaryStorage("/sdcard/DCIM"))
        assertFalse(StoragePaths.isOnPrimaryStorage("/data/local/tmp"))
        assertEquals(2, StoragePaths.depth("/storage/emulated/0/DCIM/Camera"))
        assertEquals(0, StoragePaths.depth("/sdcard"))
    }

    @Test
    fun `storage permission policy differs by sdk generation`() {
        // API 30+ 只认「所有文件访问权限」。
        assertTrue(StoragePaths.canReadNatively("/storage/emulated/0", 33, hasLegacyRead = false, hasManageStorage = true))
        assertFalse(StoragePaths.canReadNatively("/storage/emulated/0", 33, hasLegacyRead = true, hasManageStorage = false))
        // API 23–29 的降级通道。
        assertTrue(StoragePaths.canReadNatively("/storage/emulated/0", 29, hasLegacyRead = true, hasManageStorage = false))
        assertFalse(StoragePaths.canReadNatively("/storage/emulated/0", 29, hasLegacyRead = false, hasManageStorage = false))
        // 应用专属目录免权限。
        assertTrue(
            StoragePaths.canReadNatively(
                "/storage/emulated/0/Android/data/com.cufiles/files",
                33,
                hasLegacyRead = false,
                hasManageStorage = false,
            ),
        )
    }

    @Test
    fun `storage app specific dir detection`() {
        assertTrue(StoragePaths.isAppSpecificDir("/storage/emulated/0/Android/data/com.cufiles"))
        assertTrue(StoragePaths.isAppSpecificDir("/storage/emulated/0/Android/obb/com.cufiles"))
        assertFalse(StoragePaths.isAppSpecificDir("/storage/emulated/0/Android/data/other.app"))
    }

    @Test
    fun `storage can go up continues past the volume root up to the filesystem root`() {
        // 1.4.0 用户第 ④ 条：「位于内部存储时仍可返回上一级，不要置灰」。
        // 旧口径把 /storage/emulated/0（含 /sdcard 别名）当成最顶层，底栏 ↑ 会置灰。
        assertTrue(StoragePaths.canGoUp("/storage/emulated/0/DCIM"))
        assertTrue("内部存储必须还能往上", StoragePaths.canGoUp("/storage/emulated/0"))
        assertTrue("别名先规范化再判定", StoragePaths.canGoUp("/sdcard"))
        assertTrue(StoragePaths.canGoUp("/storage/emulated"))
        assertTrue(StoragePaths.canGoUp("/storage"))
        assertFalse("只有真正的文件系统根没有上一级", StoragePaths.canGoUp("/"))
    }

    @Test
    fun `file result helpers expose value and error`() {
        val ok = FileResult.ok(listOf(alpha))
        assertTrue(ok.isOk)
        assertFalse(ok.isFailure)
        assertEquals(listOf(alpha), ok.valueOrNull)
        assertNull(ok.errorOrNull)

        val failed: FileResult<List<FileEntry>> = FileResult.fail(FileOperationError.PermissionDenied)
        assertTrue(failed.isFailure)
        assertNull(failed.valueOrNull)
        assertEquals(FileOperationError.PermissionDenied, failed.errorOrNull)
        assertEquals("没有访问该目录的权限", FileOperationError.PermissionDenied.userMessage())
    }
}
