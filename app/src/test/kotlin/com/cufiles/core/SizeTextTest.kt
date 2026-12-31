package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/**
 * 副标题格式化口径（1.7.0 用户第 ④ 条）的边界值测试。
 *
 * 用户原话：
 *
 * > 主界面文件区域的文件夹小字那里区域（包含文件）不显示文件夹，改为显示
 * > **26-12-06 12:04 6.73MB** 这样的格式（文件大小自动决定单位 B，KB，MB，GB，TB，
 * > 文件夹大小统计总大小）
 *
 * 这里钉三件事：
 * 1. **单位阶梯**（B / KB / MB / GB / TB）与 **1024 进制**（不是 1000）；
 * 2. **小数位规则**（<10 两位、<100 一位、≥100 整数；末尾 0 去掉）；
 * 3. **日期格式**逐字符相等（`yy-MM-dd HH:mm`）。
 *
 * ## 为什么每一条边界都要有
 *
 * 这类纯函数最容易在"刚好跨单位"的那一个值上出错，而那个值在真实目录里**每天都会
 * 出现**（一张 1MB 的图、一个 4GB 的镜像）。所以 `1023B/1024B/1MB-1/1MB/1GB` 这
 * 五个点一个不少 —— 其中 `1MB-1 = 1048575` 是**最容易错**的一个：按 KB 渲染是
 * `1023.999KB`，四舍五入会变成 `1024KB`，那是既不准确又不自洽的字符串（见
 * [SizeText] 的"进位修正"一节）。
 */
class SizeTextTest {

    // ------------------------------------------------------------ 单位阶梯

    @Test
    fun `bytes below one KiB are printed as plain bytes`() {
        assertEquals("0B", SizeText.formatSize(0))
        assertEquals("1B", SizeText.formatSize(1))
        assertEquals("512B", SizeText.formatSize(512))
        // 边界：1023B 仍是 B，不是 KB。
        assertEquals("1023B", SizeText.formatSize(1023))
    }

    @Test
    fun `exactly one KiB switches to KB`() {
        assertEquals("1KB", SizeText.formatSize(1024))
        assertEquals("1.5KB", SizeText.formatSize(1536))
        assertEquals("2KB", SizeText.formatSize(2048))
    }

    @Test
    fun `one byte below one MiB must not render as 1024KB`() {
        // 这是进位修正那条规则的落点：1048575B = 1023.999KB
        // ⇒ 四舍五入会得到 "1024KB"，必须升一级渲染成 "1MB"。
        assertEquals("1MB", SizeText.formatSize(1024L * 1024L - 1L))
    }

    @Test
    fun `exactly one MiB is one MB`() {
        assertEquals("1MB", SizeText.formatSize(1024L * 1024L))
        assertEquals("6.73MB", SizeText.formatSize(7056000L))
    }

    @Test
    fun `exactly one GiB is one GB`() {
        assertEquals("1GB", SizeText.formatSize(1024L * 1024L * 1024L))
        assertEquals("2.5GB", SizeText.formatSize(2560L * 1024L * 1024L))
    }

    @Test
    fun `exactly one TiB is one TB`() {
        assertEquals("1TB", SizeText.formatSize(1024L * 1024L * 1024L * 1024L))
    }

    /** 用户明确要求的五个单位都要能出现，且顺序是 B→KB→MB→GB→TB。 */
    @Test
    fun `all five units requested by the user are reachable`() {
        val texts = listOf(
            SizeText.formatSize(500L),
            SizeText.formatSize(2L * 1024),
            SizeText.formatSize(3L * 1024 * 1024),
            SizeText.formatSize(4L * 1024 * 1024 * 1024),
            SizeText.formatSize(5L * 1024 * 1024 * 1024 * 1024),
        )
        assertEquals(listOf("500B", "2KB", "3MB", "4GB", "5TB"), texts)
    }

    // ------------------------------------------------------------ 小数位

    @Test
    fun `values below ten keep two decimals and trailing zeros are trimmed`() {
        // 7056000B = 6.7291… MB ⇒ 6.73MB（用户举的就是这个值）
        assertEquals("6.73MB", SizeText.formatSize(7_056_000L))
        assertEquals("1.5KB", SizeText.formatSize(1536))
        // 1.00 必须显示成 1（不是 "1.00KB"）
        assertEquals("1KB", SizeText.formatSize(1024))
    }

    @Test
    fun `values below one hundred keep one decimal`() {
        // 47.3MB
        val bytes = (47.3 * 1024 * 1024).toLong()
        assertEquals("47.3MB", SizeText.formatSize(bytes))
    }

    @Test
    fun `values of one hundred and above drop decimals`() {
        val bytes = (128.0 * 1024 * 1024).toLong()
        assertEquals("128MB", SizeText.formatSize(bytes))
        assertEquals("100KB", SizeText.formatSize(102_400))
    }

    /** 单位文字必须是用户给的那五个（不是 KiB / MiB）。 */
    @Test
    fun `unit suffixes match the wording the user asked for`() {
        for (bytes in listOf(1L, 1024L, 1024L * 1024, 1024L * 1024 * 1024)) {
            val text = SizeText.formatSize(bytes)
            assertTrue("不应出现 IEC 写法：$text", !text.contains("iB"))
        }
    }

    // ------------------------------------------------------------ 未知

    @Test
    fun `negative size is the placeholder not a negative number`() {
        // 目录在 FileEntry.size 里是 -1；未知大小必须显示占位，不能渲染成 "-1B"。
        assertEquals(SizeText.UNKNOWN, SizeText.formatSize(-1))
        assertEquals("—", SizeText.formatSize(-1))
        assertNotEquals("", SizeText.formatSize(-1))
    }

    // ------------------------------------------------------------ 日期

    /**
     * `26-12-06 12:04` —— 用户给的例子逐字符对上。
     *
     * 用固定时区（UTC）而不是系统时区：否则这条断言会随机器漂移，
     * 而它要钉的是**格式**，不是时区换算。
     */
    @Test
    fun `timestamp matches the exact pattern from the user example`() {
        // 2026-12-06T12:04:00Z
        val millis = 1_796_558_640_000L
        assertEquals(
            "26-12-06 12:04",
            SizeText.formatTimestamp(millis, TimeZone.getTimeZone("UTC"), Locale.US),
        )
    }

    @Test
    fun `timestamp is zero padded on every field`() {
        // 2026-01-02T03:04:00Z ⇒ 所有不足两位的字段都必须补 0。
        val millis = 1_767_323_040_000L
        assertEquals(
            "26-01-02 03:04",
            SizeText.formatTimestamp(millis, TimeZone.getTimeZone("UTC"), Locale.US),
        )
    }

    @Test
    fun `unknown timestamp renders empty rather than a fake date`() {
        assertEquals("", SizeText.formatTimestamp(0L))
        assertEquals("", SizeText.formatTimestamp(-1L))
    }

    @Test
    fun `two digit year keeps the century out`() {
        val millis = 1_796_558_640_000L // 2026-12-06
        val text = SizeText.formatTimestamp(millis, TimeZone.getTimeZone("UTC"))
        assertTrue("年份必须是两位：$text", text.startsWith("26-"))
        assertTrue("不应出现四位年份：$text", !text.startsWith("2026-"))
    }

    // ------------------------------------------------------------ 拼装

    @Test
    fun `subtitle is date then a single space then size`() {
        // 生产重载用系统时区（用户看的是本地时间）。这里只断言**拼装结构**：
        // 「日期 + 一个空格 + 大小」，日期那一半由同一个函数的 UTC 重载单独钉住。
        val millis = 1_796_558_640_000L
        val utcTime = SizeText.formatTimestamp(millis, TimeZone.getTimeZone("UTC"))
        assertEquals("26-12-06 12:04", utcTime)
        val subtitle = SizeText.formatEntrySubtitle(millis, "6.73MB")
        assertTrue("必须是「日期 空格 大小」：$subtitle", subtitle.endsWith(" 6.73MB"))
        assertTrue("空格只能有一个：$subtitle", !subtitle.contains("  6.73MB"))
        // 时间未知时只留大小。
        assertEquals("6.73MB", SizeText.formatEntrySubtitle(0L, "6.73MB"))
        // 大小为空时只留时间：`yy-MM-dd HH:mm` = 14 个字符。
        assertEquals(14, SizeText.formatEntrySubtitle(millis, "").length)
    }

    @Test
    fun `subtitle keeps only the size when the timestamp is unknown`() {
        assertEquals("6.73MB", SizeText.formatEntrySubtitle(0L, "6.73MB"))
    }

    @Test
    fun `subtitle is empty when both halves are missing`() {
        assertEquals("", SizeText.formatEntrySubtitle(0L, ""))
    }

    /** 用户格式里**没有**任何「文件夹」字样 —— 这条是需求的原文。 */
    @Test
    fun `subtitle never contains the word folder`() {
        val millis = 1_796_558_640_000L
        for (size in listOf("6.73MB", ">1.2GB", SizeText.UNKNOWN, "")) {
            val text = SizeText.formatEntrySubtitle(millis, size)
            assertTrue("副标题不该出现「文件夹」：$text", !text.contains("文件夹"))
            assertTrue("副标题不该出现「受限」：$text", !text.contains("受限"))
        }
    }
}
