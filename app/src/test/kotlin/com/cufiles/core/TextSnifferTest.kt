package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * `TextSniffer` 的守门测试（0.1.24 t13）。
 *
 * 每条都对应任务书（用户原话）里的一条要求，注释标出是哪一条。
 */
class TextSnifferTest {

    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    // ═══════════════════════════════════════════════════════════════
    // ① **元数据永不判"二进制"** —— 用户点名的坑
    // ═══════════════════════════════════════════════════════════════

    /**
     * **本类唯一的硬约束**：`byMetadata` **永不**返回 [TextHint.LikelyBinary]。
     *
     * ## 两条理由都是用户点名的坑
     *
     * 1. *「有 `.txt` 后缀也不代表内容一定是文本」* ⇒ **后缀不能判文本**；
     * 2. **反过来也不行** —— 用户完全可能把文本命名为 `.png`（日志、笔记、导出 SQL）。
     *
     * ## 为什么方向的错误必须是不对称的
     *
     * | 错误方向 | 用户代价 |
     * |---|---|
     * | 把二进制判成"可能文本" | 点了「作为文本打开」看到乱码，**退出去用别的应用** —— 一次多余点击 |
     * | **把文本判成"二进制"** | **没有任何恢复路径** —— 用户被挡在门外 |
     *
     * **⇒ 只看名字，最坏只能说"可能是文本"，绝不能说"这是二进制"。**
     */
    @Test
    fun `metadata alone never concludes binary`() {
        val samples = listOf(
            "a.txt", "a.png", "a.jpg", "a.zip", "a.bin", "a.exe", "a.mp4",
            "noextension", ".env", ".gitignore", "README", "Makefile", "Dockerfile",
            "weird.", "a", "",
        )
        val mimes = listOf(null, "", "application/octet-stream", "text/plain", "image/png", "video/mp4")
        val offenders = mutableListOf<String>()
        samples.forEach { name ->
            mimes.forEach { mime ->
                if (TextSniffer.byMetadata(name, mime) == TextHint.LikelyBinary) {
                    offenders += "$name / mime=$mime"
                }
            }
        }
        assertTrue(
            "⚠️ 只凭元数据**永不**能判二进制（用户点名的坑）。以下组合返回了 LikelyBinary：$offenders",
            offenders.isEmpty(),
        )
    }

    /** 用户点名要覆盖的**无扩展名 / 点开头**文本文件。 */
    @Test
    fun `extensionless and dotfiles are recognized as likely text`() {
        listOf(
            "README", "LICENSE", "Makefile", "Dockerfile",
            ".env", ".gitignore", ".editorconfig",
        ).forEach { name ->
            assertEquals(
                "用户点名的无扩展名/点开头文本文件：$name",
                TextHint.LikelyText,
                TextSniffer.byMetadata(name),
            )
        }
    }

    /** 源码/脚本/配置/日志/结构化数据 —— 用户点名要覆盖的类别。 */
    @Test
    fun `common text extensions are recognized`() {
        listOf(
            "a.kt", "a.java", "a.py", "a.sh", "a.rs", "a.go",   // 源码/脚本
            "a.json", "a.xml", "a.yaml", "a.yml", "a.toml", "a.ini",  // 配置
            "a.md", "a.csv", "a.tsv", "a.log", "a.txt",          // 文档/日志
        ).forEach { name ->
            assertEquals("$name 应判 LikelyText", TextHint.LikelyText, TextSniffer.byMetadata(name))
        }
    }

    /**
     * **用户点名的坑**：*「MIME 缺失或 `application/octet-stream` 不代表一定是二进制」*。
     *
     * ⇒ 它们只能给出 [TextHint.Unknown]，**不能**给 LikelyBinary。
     */
    @Test
    fun `octet stream and missing mime are unknown not binary`() {
        assertEquals(
            "`application/octet-stream` 不代表二进制（用户点名）",
            TextHint.Unknown,
            TextSniffer.byMetadata("data.unknownext", "application/octet-stream"),
        )
        assertEquals(
            "MIME 缺失不代表二进制",
            TextHint.Unknown,
            TextSniffer.byMetadata("data.unknownext", null),
        )
    }

    /** MIME 以 `text/` 开头 ⇒ LikelyText（即便扩展名不认识）。 */
    @Test
    fun `text mime implies likely text regardless of extension`() {
        assertEquals(TextHint.LikelyText, TextSniffer.byMetadata("a.zzz", "text/plain"))
        assertEquals(TextHint.LikelyText, TextSniffer.byMetadata("a.zzz", "text/x-python"))
    }

    // ═══════════════════════════════════════════════════════════════
    // ② **内容强于名字**：`.txt` 里有 NUL ⇒ 二进制
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户点名的坑**：*「有 `.txt` 后缀也不代表内容一定是文本」*。
     *
     * ## 为什么内容证据必须强于名字
     *
     * 后缀是**用户/工具随手起的**，内容是**事实**。
     * 一个命名为 `notes.txt` 的 PNG 文件，按后缀打开会得到乱码；
     * 按内容判断则能正确提示"这是二进制"。
     */
    @Test
    fun `a txt file with NUL bytes is judged binary by content`() {
        val pngHeader = bytes(
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
        )
        val result = TextSniffer.sniff(pngHeader, "fake.txt")
        assertEquals(
            "⚠️ `.txt` 后缀 + PNG 文件头 ⇒ 必须判二进制（用户点名：有 .txt 不代表是文本）",
            TextHint.LikelyBinary,
            result.hint,
        )
        assertEquals("binary-bytes", result.reasonCode)
    }

    /** 反例：纯 UTF-8 内容即便是 `.png` 后缀也判文本（防只看后缀的过头修法）。 */
    @Test
    fun `utf8 content is text even with a binary-looking extension`() {
        val text = "这是一段文本，只是名字叫 fake.png".toByteArray(StandardCharsets.UTF_8)
        val result = TextSniffer.sniff(text, "fake.png")
        assertEquals(
            "内容严格通过 UTF-8 ⇒ 必须判文本，不论后缀（防「只看后缀」的过头修法）",
            TextHint.LikelyText,
            result.hint,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ③ BOM 判序：UTF-32 先于 UTF-16（用户明确要求）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `utf32 BOM wins over utf16 BOM`() {
        val utf32le = bytes(0xFF, 0xFE, 0x00, 0x00) + "A".toByteArray(Charset.forName("UTF-32LE"))
        val result = TextSniffer.sniff(utf32le, "a.txt")
        assertEquals(TextHint.LikelyText, result.hint)
        assertTrue("必须判出 BOM", result.encoding is CharsetGuess.Certain)
        assertEquals(
            "⚠️ UTF-32LE BOM 必须先于 UTF-16LE 识别。判成 UTF-16LE 会解出每字符后跟 NUL 的乱码且不报错",
            "UTF-32LE",
            (result.encoding as CharsetGuess.Certain).charset.name(),
        )
        assertEquals(4, result.bomLength)
        assertEquals("bom", result.reasonCode)
    }

    @Test
    fun `utf8 BOM is detected with correct bom length`() {
        val withBom = bytes(0xEF, 0xBB, 0xBF) + "hello".toByteArray()
        val result = TextSniffer.sniff(withBom, "a")
        assertEquals("UTF-8", (result.encoding as CharsetGuess.Certain).charset.name())
        assertEquals("BOM 应跳过 3 字节", 3, result.bomLength)
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ **UTF-16 中文不得被拒**（用户点名的坑）
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户原话**：*「避免把正常的 UTF-16 中文文本拒掉」*。
     *
     * ## 为什么这条是个坑
     *
     * "靠 NUL 分布判 UTF-16"只对**含大量 ASCII** 的文本有效 ——
     * 中文汉字两个字节都可能非零（「中」= `0x4E 0x2D`），**NUL 比例低**。
     * ⇒ 一个纯中文的 UTF-16 文件，NUL 探测**判不出来**，
     * 而它又不是合法 UTF-8 ⇒ 很容易被误判成二进制。
     *
     * **⇒ 本测试钉住：它可以是 LikelyText 或 Unknown，但绝不能是 LikelyBinary。**
     */
    @Test
    fun `pure chinese utf16 text is not rejected as binary`() {
        val text = "这是一个纯中文的文本文件没有任何ASCII字符"
        listOf(StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE).forEach { cs ->
            val body = text.toByteArray(cs)
            val result = TextSniffer.sniff(body, "chinese.txt")
            assertNotEquals(
                "⚠️ 纯中文 ${cs.name()} 文本不得被判二进制（用户点名的坑）。" +
                    "实际 reasonCode=${result.reasonCode}",
                TextHint.LikelyBinary,
                result.hint,
            )
        }
    }

    /** 带 BOM 的 UTF-16 中文：必须判文本且编码确定。 */
    @Test
    fun `utf16 chinese with BOM is certain text`() {
        val body = "\uFEFF中文测试".toByteArray(StandardCharsets.UTF_16LE)
        // 手工前置 BOM（toByteArray 不会自动加）
        val withBom = bytes(0xFF, 0xFE) + body
        val result = TextSniffer.sniff(withBom, "x.txt")
        assertEquals(TextHint.LikelyText, result.hint)
        assertEquals("UTF-16LE", (result.encoding as CharsetGuess.Certain).charset.name())
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑤ 有界探测 + head 不丢（用户明确要求）
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户要求**：*「远端探测只读**有界**数据，正式打开时**不能丢掉已探测的文件头**」*
     *
     * ⇒ `head` 必须**原样回传**（≤ limit 的那部分），调用方用它拼流。
     */
    @Test
    fun `the sniffed head is returned so the caller need not re-read`() {
        val body = "hello world".toByteArray()
        val result = TextSniffer.sniff(body, "a.txt")
        org.junit.Assert.assertArrayEquals(
            "⚠️ 已读字节必须原样回传 —— 调用方再读一遍会多一次网络往返，" +
                "且可能读到不同内容（文件在此期间被改）",
            body,
            result.head,
        )
    }

    @Test
    fun `head is truncated to the limit`() {
        val big = ByteArray(100) { 'a'.code.toByte() }
        val result = TextSniffer.sniff(big, "a.txt", limit = 10)
        assertEquals("head 必须 ≤ limit（有界探测）", 10, result.head.size)
    }

    /** 默认上限是 8 KiB。 */
    @Test
    fun `default limit is eight kibibytes`() {
        assertEquals(8 * 1024, TextSniffer.DEFAULT_LIMIT)
    }

    /** `InputStream` 重载：读到的字节进 head，且**不关闭调用方的流**。 */
    @Test
    fun `stream overload returns head and does not close the stream`() {
        val stream = "streamed text".byteInputStream()
        val result = TextSniffer.sniff(stream, "a.txt")
        assertEquals(TextHint.LikelyText, result.hint)
        assertEquals("streamed text", String(result.head, StandardCharsets.UTF_8))
        // 未关闭：还能继续读（读到的是空，因为已被读完，但不该抛 IllegalStateException）
        assertEquals(-1, stream.read())
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑥ 不确定时要给"两个入口"（用户要求）
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户原话**：*「无法确定时：返回"不确定"，由 UI 提供「作为文本打开」+「使用其他应用打开」。
     * 不擅自用乱码覆盖」*
     *
     * ⇒ `needsUserChoice` 必须为真，且 `canOpenAsTextDirectly` 为假。
     */
    @Test
    fun `unknown result asks for user choice`() {
        // GBK 中文：不是合法 UTF-8、无 NUL、无 UTF-16 规律 ⇒ Unknown
        val gbk = "中文测试".toByteArray(Charset.forName("GBK"))
        val result = TextSniffer.sniff(gbk, "unknown.xyz")
        assertEquals(
            "GBK/Big5 无法区分 ⇒ 必须 Unknown（用户要求：不擅自用乱码覆盖）",
            TextHint.Unknown,
            result.hint,
        )
        assertTrue("不确定时必须让用户选（两项入口）", result.needsUserChoice)
        assertFalse("不确定时不能直接按文本打开", result.canOpenAsTextDirectly)
    }

    /** 但同样的 GBK 内容，若**元数据说是文本** ⇒ 给 LikelyText（编码仍未知）。 */
    @Test
    fun `gbk content with text metadata is likely text but encoding unknown`() {
        val gbk = "中文测试".toByteArray(Charset.forName("GBK"))
        val result = TextSniffer.sniff(gbk, "notes.txt")
        assertEquals(
            "内容是 GBK + 后缀 .txt ⇒ 判文本（内容与元数据互相支持），但编码必须 Unknown",
            TextHint.LikelyText,
            result.hint,
        )
        assertEquals(
            "⚠️ 编码必须是 Unknown —— 不能假装知道是 GBK 还是 Big5（用户要求：不把猜测当确定）",
            CharsetGuess.Unknown,
            result.encoding,
        )
        assertEquals("metadata-only", result.reasonCode)
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑦ 空输入与 reasonCode
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `empty head only uses metadata`() {
        assertEquals(
            "空内容 + .txt 后缀 ⇒ LikelyText（元数据）",
            TextHint.LikelyText,
            TextSniffer.sniff(ByteArray(0), "a.txt").hint,
        )
        assertEquals(
            "空内容 + 未知后缀 ⇒ Unknown（不猜）",
            TextHint.Unknown,
            TextSniffer.sniff(ByteArray(0), "a.zzz").hint,
        )
    }

    /**
     * **`reasonCode` 必须区分判据来源**（单测断言它，不断言中文文案）。
     *
     * 理由：中文文案会改，判据来源不该改 —— 而"这条结果是怎么来的"是排查的关键。
     */
    @Test
    fun `reasonCode identifies the evidence source`() {
        assertEquals("bom", TextSniffer.sniff(bytes(0xEF, 0xBB, 0xBF, 0x41), "a").reasonCode)
        assertEquals(
            "strict-utf8",
            TextSniffer.sniff("hello".toByteArray(), "a").reasonCode,
        )
        assertEquals(
            "binary-bytes",
            TextSniffer.sniff(bytes(0x00, 0x00, 0x00, 0x00), "a.txt").reasonCode,
        )
        assertEquals(
            "metadata-only",
            TextSniffer.sniff("中文".toByteArray(Charset.forName("GBK")), "a.txt").reasonCode,
        )
    }
}
