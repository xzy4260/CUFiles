package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * `TextEncoding` 的守门测试（0.1.24 t13）。
 *
 * 每条都对应任务书（用户原话）里的一条要求，注释里标出是哪一条。
 */
class TextEncodingTest {

    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    // ═══════════════════════════════════════════════════════════════
    // ① BOM 判定：**UTF-32 必须先于 UTF-16**
    // ═══════════════════════════════════════════════════════════════

    /**
     * **这条是任务书点名的判序要求**：
     * *「先查 BOM（**UTF-32 BOM 必须在 UTF-16 BOM 之前识别**）」*
     *
     * ## 为什么这条必须单独测
     *
     * UTF-32LE 的 BOM 是 `FF FE 00 00`，而 UTF-16LE 的是 `FF FE`。
     * **若先比 UTF-16，`FF FE 00 00` 会被判成 UTF-16LE** ——
     * 而 UTF-16LE 是**合法**解码器，**不抛异常**，只是每个字符后面多一个 U+0000。
     *
     * **⇒ 失效形态是"能打开但全是乱码"，而不是"打不开"** ——
     * 那是最难被用户描述、也最难被排查的一类。
     */
    @Test
    fun `utf32 BOM is recognized before utf16 BOM`() {
        val utf32le = bytes(0xFF, 0xFE, 0x00, 0x00, 0x41, 0x00, 0x00, 0x00)
        val guess = TextEncoding.detectByBom(utf32le)
        assertNotNull("必须以 BOM 判出编码", guess)
        // 若环境不支持 UTF-32，这个断言会失败 —— 那是**有意的**：
        // 它逼实现者把"不支持"显式处理成别的可辨状态，而不是静默退化成 UTF-16。
        assertEquals(
            "⚠️ `FF FE 00 00` 必须判成 UTF-32LE。判成 UTF-16LE 会解出每字符后跟 NUL 的乱码，且不报错",
            "UTF-32LE",
            guess!!.charset.name(),
        )
        assertEquals(4, guess.bom.size)

        val utf32be = bytes(0x00, 0x00, 0xFE, 0xFF, 0x00, 0x00, 0x00, 0x41)
        assertEquals("UTF-32BE", TextEncoding.detectByBom(utf32be)!!.charset.name())
    }

    @Test
    fun `utf16 and utf8 BOMs are recognized`() {
        assertEquals("UTF-8", TextEncoding.detectByBom(bytes(0xEF, 0xBB, 0xBF, 0x41))!!.charset.name())
        assertEquals("UTF-16LE", TextEncoding.detectByBom(bytes(0xFF, 0xFE, 0x41, 0x00))!!.charset.name())
        assertEquals("UTF-16BE", TextEncoding.detectByBom(bytes(0xFE, 0xFF, 0x00, 0x41))!!.charset.name())
    }

    @Test
    fun `no BOM yields null from detectByBom`() {
        assertNull("无 BOM 必须返回 null，交给无 BOM 探测", TextEncoding.detectByBom("hello".toByteArray()))
    }

    // ═══════════════════════════════════════════════════════════════
    // ② 无 BOM 探测
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户明确的坑**：*「避免把正常的 UTF-16 中文文本拒掉」*。
     *
     * 中文在 UTF-16 里**没有 ASCII 那样的 0x41 0x00 规律** ——
     * 一个汉字的两个字节**都可能非零**（如 `0x4E 0x2D` = 「中」）。
     * 所以"靠 NUL 分布"判 UTF-16 只对**含大量 ASCII 的**文本有效。
     *
     * **⇒ 这条测的正是那个陷阱**：混合中英的 UTF-16LE 文本，NUL 比例低，
     * 必须**不**被判成二进制，且**不能**被误判成 UTF-8。
     */
    @Test
    fun `utf16 chinese text without BOM is not rejected as binary`() {
        val text = "中文字符测试 with some ASCII"
        val utf16le = text.toByteArray(StandardCharsets.UTF_16LE)
        val result = TextSniffer.sniff(utf16le, "mixed.txt")

        org.junit.Assert.assertNotEquals(
            "⚠️ 含中文的 UTF-16 文本不得被判成二进制（用户点名的坑）",
            TextHint.LikelyBinary,
            result.hint,
        )
        // 它也可能落到 Unknown（编码不确定）—— 那是**可接受**的，因为用户可以选"作为文本打开"。
        // 但若落到 LikelyText，编码必须是 UTF-16LE 或 Unknown，**绝不能是 UTF-8**。
        if (result.hint == TextHint.LikelyText && result.encoding is CharsetGuess.Certain) {
            assertEquals("UTF-16LE", (result.encoding as CharsetGuess.Certain).charset.name())
        }
    }

    @Test
    fun `utf16le ascii is detected as probable not certain`() {
        val utf16le = "hello world".toByteArray(StandardCharsets.UTF_16LE)
        val guess = TextEncoding.detectWithoutBom(utf16le)
        assertTrue(
            "无 BOM 的 UTF-16 只能给 Probable —— NUL 分布是统计特征，不是规范事实",
            guess is CharsetGuess.Probable,
        )
        assertEquals("UTF-16LE", (guess as CharsetGuess.Probable).charset.name())
    }

    @Test
    fun `utf16be ascii is detected as probable`() {
        val be = "hello world".toByteArray(StandardCharsets.UTF_16BE)
        val guess = TextEncoding.detectWithoutBom(be)
        assertTrue(guess is CharsetGuess.Probable)
        assertEquals("UTF-16BE", (guess as CharsetGuess.Probable).charset.name())
    }

    /**
     * **严格 UTF-8 是唯一能给 Certain 的无 BOM 判据**。
     *
     * 理由：UTF-8 的字节结构有强约束（续字节必须 `10xxxxxx`），
     * 一段随机字节"恰好"整段合法 UTF-8 的概率极低。
     */
    @Test
    fun `strict utf8 is certain without bom`() {
        val guess = TextEncoding.detectWithoutBom("中文 UTF-8 文本".toByteArray(StandardCharsets.UTF_8))
        assertTrue("严格通过 UTF-8 验证 ⇒ 可以给 Certain", guess is CharsetGuess.Certain)
        assertEquals("UTF-8", (guess as CharsetGuess.Certain).charset.name())
    }

    /**
     * **用户要求**：*「GBK / Big5 / 单字节编码并非总能自动区分 ⇒ 不把猜测显示为确定结果」*
     *
     * GBK 的「中文」是 `D6 D0 CE C4` —— 它**不是**合法 UTF-8，
     * 而 Big5 的「中文」是 `A4 A4 A4 E5`。**两者都无法从字节区分是 GBK 还是 Big5。**
     */
    @Test
    fun `gbk bytes are uncertain not certain`() {
        val gbk = "中文".toByteArray(Charset.forName("GBK"))
        val guess = TextEncoding.detectWithoutBom(gbk)
        assertTrue(
            "⚠️ GBK 字节必须判 Unknown（不是确定、也不是任何具体编码）—— " +
                "因为同一段字节在 Big5/Shift_JIS 下也是合法字符，无法区分",
            guess is CharsetGuess.Unknown,
        )
    }

    @Test
    fun `big5 bytes are also uncertain`() {
        val big5 = "中文".toByteArray(Charset.forName("Big5"))
        assertTrue(
            "Big5 与 GBK 无法从字节区分 ⇒ 必须 Unknown，不把猜测当确定",
            TextEncoding.detectWithoutBom(big5) is CharsetGuess.Unknown,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // ③ 严格转换：**禁止静默写 `?`**
    // ═══════════════════════════════════════════════════════════════

    /**
     * **任务书的硬要求**：
     * *「新增字符无法用原编码表示时**必须报错**，禁止静默写 `?` 或替换字符」*
     *
     * ## 为什么这条是保存安全的前提
     *
     * 用户在 GBK 文件里粘 emoji 再保存：
     * - 静默写 `?` ⇒ **原文被永久破坏**，而用户以为保存成功（假成功）；
     * - 报错 ⇒ 用户知道"存不进去"，可以换编码或删字符。
     */
    @Test
    fun `strictEncode fails instead of writing question marks`() {
        val gbk = Charset.forName("GBK")
        val withEmoji = "测试 😀 表情"
        val result = TextEncoding.strictEncode(withEmoji, gbk)
        assertTrue(
            "⚠️ 无法用 GBK 表示的字符必须让编码**失败**，不能静默替换成 `?` —— " +
                "静默替换是「假成功」：文件确实写了，但内容不是用户编辑的那个",
            result.isFailure,
        )
    }

    @Test
    fun `strictEncode succeeds for representable text`() {
        // 反例：可表示时必须成功，否则上一条的"失败"毫无意义
        val result = TextEncoding.strictEncode("中文测试", Charset.forName("GBK"))
        assertTrue("GBK 能表示的文本必须编码成功", result.isSuccess)
        // 往返验证
        val back = TextEncoding.strictDecode(result.getOrThrow(), Charset.forName("GBK"))
        assertEquals("中文测试", back.getOrThrow())
    }

    @Test
    fun `strictDecode fails on invalid bytes instead of emitting replacement chars`() {
        // 0xFF 在 UTF-8 里是非法的起始字节
        val bad = bytes(0xFF, 0xFF, 0xFF)
        val result = TextEncoding.strictDecode(bad, StandardCharsets.UTF_8)
        assertTrue("非法 UTF-8 必须解码失败", result.isFailure)
        // ⚠️ 反面：宽松解码会产生 U+FFFD —— 那种"看起来成功"的结果才是危险
        val lenient = String(bad, StandardCharsets.UTF_8)
        assertTrue("（对照）宽松解码确实会产出替换字符", lenient.contains('\uFFFD'))
    }

    @Test
    fun `stripBom removes the right number of bytes`() {
        val utf8Bom = bytes(0xEF, 0xBB, 0xBF) + "abc".toByteArray()
        org.junit.Assert.assertArrayEquals("abc".toByteArray(), TextEncoding.stripBom(utf8Bom))

        val utf16leBom = bytes(0xFF, 0xFE) + "ab".toByteArray(StandardCharsets.UTF_16LE)
        org.junit.Assert.assertArrayEquals("ab".toByteArray(StandardCharsets.UTF_16LE), TextEncoding.stripBom(utf16leBom))

        val noBom = "abc".toByteArray()
        org.junit.Assert.assertArrayEquals("无 BOM 时应原样返回", noBom, TextEncoding.stripBom(noBom))
    }

    // ═══════════════════════════════════════════════════════════════
    // ④ 换行：**混合必须报告，不静默归一化**
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `line endings LF and CRLF are told apart`() {
        assertEquals(LineEndingStyle.Lf, TextEncoding.detectLineEndings("a\nb\nc").style)
        assertEquals(LineEndingStyle.Crlf, TextEncoding.detectLineEndings("a\r\nb\r\nc").style)
        assertEquals(LineEndingStyle.Cr, TextEncoding.detectLineEndings("a\rb\rc").style)
    }

    /**
     * **用户原话**：*「混合换行要能报告"混合"而不是静默归一化」*
     *
     * 理由：静默归一化会让整个文件的 diff 变成"每一行都变了"，代码评审失去意义。
     */
    @Test
    fun `mixed line endings are reported as mixed`() {
        val info = TextEncoding.detectLineEndings("a\r\nb\nc\r\n")
        assertEquals(
            "⚠️ 混用 CRLF 与 LF 必须报告 Mixed —— 静默归一化会让 diff 变成「每行都变了」",
            LineEndingStyle.Mixed,
            info.style,
        )
        assertEquals(2, info.crlfCount)
        assertEquals(1, info.lfOnlyCount)
    }

    /**
     * **用户明确要求记录"末尾是否有换行"**。
     *
     * 这条在实际使用里很实在：POSIX 工具（`cat`、`diff`、`git`）对
     * "文件末尾无换行"会给出 `\ No newline at end of file` ——
     * 而编辑器若保存时擅自加一个，**整个文件的最后一行就变了**。
     */
    @Test
    fun `trailing newline presence is recorded`() {
        assertTrue("以 \\n 结尾", TextEncoding.detectLineEndings("a\nb\n").endsWithNewline)
        assertTrue("以 \\r\\n 结尾", TextEncoding.detectLineEndings("a\r\nb\r\n").endsWithNewline)
        assertFalse("不以换行结尾", TextEncoding.detectLineEndings("a\nb").endsWithNewline)
        assertFalse("空文本不算以换行结尾", TextEncoding.detectLineEndings("").endsWithNewline)
    }

    @Test
    fun `single line text has no line ending style`() {
        assertEquals(LineEndingStyle.None, TextEncoding.detectLineEndings("single line").style)
    }

    // ═══════════════════════════════════════════════════════════════
    // ⑤ charsetOrNull 不抛
    // ═══════════════════════════════════════════════════════════════

    /**
     * **`UTF-32` 按运行环境实际支持提供**（用户原话）。
     *
     * 若环境不支持却硬造名字，`Charset.forName` 抛 `UnsupportedCharsetException` ——
     * 那会在**检测阶段**就把整次打开弄崩。⇒ 本函数必须返回 null 而不是抛。
     */
    @Test
    fun `charsetOrNull never throws`() {
        assertNull("不存在的编码必须返回 null 而不是抛异常", TextEncoding.charsetOrNull("NO-SUCH-CHARSET"))
        assertNull("非法名字也必须返回 null", TextEncoding.charsetOrNull("bad\u0000name"))
        assertNotNull("UTF-8 必然可用", TextEncoding.charsetOrNull("UTF-8"))
    }

}
