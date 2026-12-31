package com.cufiles.core

import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 文本编码的**检测**与**严格转换**（0.1.24 t13）。
 *
 * ## 用户原话（逐条对应到实现）
 *
 * > *「至少覆盖 UTF-8（有无 BOM）、UTF-16 LE/BE、GBK/GB18030、Big5、Shift_JIS、常见西文；
 * > UTF-32 按运行环境实际支持提供。」*
 *
 * > *「**BOM 优先**，UTF-32 BOM 在 UTF-16 之前识别。」*
 *
 * > *「无 BOM 时严格验证 UTF-8，再结合有限探测或用户选择。」*
 *
 * > *「**GBK / Big5 / 单字节编码并非总能自动区分 ⇒ 不把猜测显示为确定结果**。」*
 *
 * > *「新增字符无法用原编码表示时**必须报错，禁止静默写 `?` 或替换字符**。」*
 *
 * ## 为什么"不确定"是一等状态（[CharsetGuess.Unknown]）
 *
 * 一个 3 字节的 `0xB0 0xA1` 序列，在 GBK 里是「啊」，在 Big5 里是别的字，
 * 在 Shift_JIS 里又是另一个 —— **没有任何字节模式能区分它们**。
 * 任何声称"我检测出来了"的库，本质上都在用**频率/统计**猜。
 *
 * **⇒ 猜可以，但必须标成猜测（[CharsetGuess.Probable]），不能冒充确定（[CharsetGuess.Certain]）。**
 */
object TextEncoding {

    // ---------------------------------------------------------------- BOM
    //
    // ⚠️ 判序**必须**是 UTF-32 在 UTF-16 之前（用户明确要求）。
    //
    // 理由：UTF-32LE 的 BOM 是 `FF FE 00 00`，而 UTF-16LE 的是 `FF FE`。
    // 若先比 UTF-16，`FF FE 00 00` 会被判成 "UTF-16LE + 一个 U+0000 字符" ——
    // 那是**能解出来但全错**的结果（每个字符后面多一个 NUL），
    // 而用户读到的是"满屏方块"或"文件被截断"。
    //
    // 这个顺序错误极其隐蔽：**检测函数返回了一个合法的 Charset，解码也不抛异常。**

    /** UTF-32LE BOM：`FF FE 00 00`。 */
    private val BOM_UTF32_LE = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)

    /** UTF-32BE BOM：`00 00 FE FF`。 */
    private val BOM_UTF32_BE = byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())

    /** UTF-8 BOM：`EF BB BF`。 */
    private val BOM_UTF8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

    /** UTF-16LE BOM：`FF FE`。 */
    private val BOM_UTF16_LE = byteArrayOf(0xFF.toByte(), 0xFE.toByte())

    /** UTF-16BE BOM：`FE FF`。 */
    private val BOM_UTF16_BE = byteArrayOf(0xFE.toByte(), 0xFF.toByte())

    /**
     * 按 BOM 判编码。**UTF-32 先于 UTF-16**（见上方推导）。
     *
     * @return 有 BOM 时给 [CharsetGuess.Certain]（BOM 是**规范里的事实**，不是猜测）；否则 `null`。
     */
    fun detectByBom(head: ByteArray): CharsetGuess.Certain? {
        fun startsWith(prefix: ByteArray): Boolean {
            if (head.size < prefix.size) return false
            for (i in prefix.indices) if (head[i] != prefix[i]) return false
            return true
        }
        // ⚠️ 顺序即判据：32 必须先于 16
        if (startsWith(BOM_UTF32_LE)) return certainOrNull("UTF-32LE", BOM_UTF32_LE)
        if (startsWith(BOM_UTF32_BE)) return certainOrNull("UTF-32BE", BOM_UTF32_BE)
        if (startsWith(BOM_UTF8)) return CharsetGuess.Certain(StandardCharsets.UTF_8, BOM_UTF8)
        if (startsWith(BOM_UTF16_LE)) return CharsetGuess.Certain(StandardCharsets.UTF_16LE, BOM_UTF16_LE)
        if (startsWith(BOM_UTF16_BE)) return CharsetGuess.Certain(StandardCharsets.UTF_16BE, BOM_UTF16_BE)
        return null
    }

    /**
     * UTF-32 只在**运行环境支持**时返回（用户原话：「按运行环境实际支持提供」）。
     *
     * Android 的 `minSdk` 是 24，其 `Charset` 实现**不保证**含 UTF-32。
     * 若环境不支持却硬造一个名字，`Charset.forName` 会抛
     * `UnsupportedCharsetException` —— **那会在检测阶段就把整次打开弄崩**。
     */
    private fun certainOrNull(charsetName: String, bom: ByteArray): CharsetGuess.Certain? {
        val cs = charsetOrNull(charsetName) ?: return null
        return CharsetGuess.Certain(cs, bom)
    }

    /** 取编码；不可用返回 `null`（**不抛**）。 */
    fun charsetOrNull(name: String): Charset? =
        try {
            Charset.forName(name)
        } catch (t: Throwable) {
            // IllegalCharsetNameException / UnsupportedCharsetException（都是 RuntimeException）
            null
        }

    // ------------------------------------------------------- 无 BOM 的探测

    /**
     * 无 BOM 时判定编码。
     *
     * ## 判序（用户明确要求）
     *
     * ```
     * ① BOM（已在 [detectByBom] 处理，这里只看无 BOM）
     * ② UTF-16/32 的无 BOM 特征 —— 靠 **NUL 的分布规律**（见下）
     * ③ 严格验证 UTF-8
     * ④ NUL 等二进制特征
     * ⑤ 文件名/扩展名/MIME（由 `TextSniffer` 负责，不在这里）
     * ```
     *
     * ## ② 为什么 UTF-16 无 BOM 能靠 NUL 分布判出来
     *
     * ASCII 文本在 UTF-16LE 里是 `41 00 42 00`（**奇数位多为 0**），
     * 在 UTF-16BE 里是 `00 41 00 42`（**偶数位多为 0**）。
     * 而**纯 UTF-8 文本几乎不出现在 NUL** ⇒ 这个特征在真实样本上很强。
     *
     * ⚠️ 但它**不是**确定判据：某些二进制文件（如未压缩位图）也有类似规律。
     * ⇒ 所以这里只给 [CharsetGuess.Probable]，**不给 Certain**。
     *
     * ## ③ 严格验证 UTF-8
     *
     * 用 `CodingErrorAction.REPORT` 解码 —— **能完整解出来才算 UTF-8**。
     * 这是**唯一**可以给 Certain（在无 BOM 情况下）的判据：
     * 因为 UTF-8 的字节结构有强约束（续字节必须 `10xxxxxx`），
     * **一段随机字节"恰好"整段合法 UTF-8 的概率极低**。
     */
    fun detectWithoutBom(head: ByteArray): CharsetGuess {
        if (head.isEmpty()) return CharsetGuess.Unknown

        // ② UTF-16/32 的无 BOM 特征（NUL 分布）
        nulPatternGuess(head)?.let { return it }

        // ③ 严格验证 UTF-8
        if (isStrictUtf8(head)) return CharsetGuess.Certain(StandardCharsets.UTF_8, ByteArray(0))

        // ④ 含 NUL 且不是 UTF-16 规律 ⇒ 几乎必然是二进制
        if (head.any { it == 0.toByte() }) return CharsetGuess.Unknown

        // ⑤ 到这里：不是 UTF-8、没有 NUL、也没有 UTF-16 规律
        //
        // ⇒ 可能是 GBK / Big5 / Shift_JIS / 单字节西文 —— **无法区分**。
        // 用户要求：「不把猜测显示为确定结果」⇒ 一律 Unknown，让 UI 提示用户选。
        return CharsetGuess.Unknown
    }

    /**
     * 靠 NUL 位置规律猜 UTF-16（**只给 Probable**）。
     *
     * 判据：**一半以上的字节是 NUL，且 NUL 集中在同一奇偶位置上。**
     * 门槛取"一半以上"是为了避开"偶尔出现 NUL"的二进制文件。
     */
    private fun nulPatternGuess(head: ByteArray): CharsetGuess.Probable? {
        if (head.size < 4) return null
        val evenNul = head.indices.count { it % 2 == 0 && head[it] == 0.toByte() }
        val oddNul = head.indices.count { it % 2 == 1 && head[it] == 0.toByte() }
        val totalNul = evenNul + oddNul
        // 少于 1/4 的 NUL ⇒ 不像 UTF-16
        if (totalNul * 4 < head.size) return null

        // ⚠️ **两侧都是 NUL ⇒ 不是 UTF-16，是"零填充"**（0.1.24 实测踩到）。
        //
        // 全零字节（`00 00 00 00`）在下面两条判据下会**同时**满足
        // "奇数位几乎全是 NUL"和"偶数位几乎全是 NUL" —— 于是被判成 UTF-16LE。
        //
        // 而真实含义是：**这是二进制**（稀疏文件、未写入的扇区、全零区域）。
        // UTF-16 文本**不可能**两侧都几乎全是 NUL —— 那要求每个字符都是 U+0000，
        // 而 U+0000 不是可显示文本。
        //
        // ⇒ 排除条件：**少数侧也超过 40% 的 NUL** 时不认为像 UTF-16。
        val minorityNul = minOf(evenNul, oddNul)
        val minorityHalf = if (evenNul >= oddNul) head.size / 2 else (head.size + 1) / 2
        if (minorityHalf > 0 && minorityNul * 10 >= minorityHalf * 4) return null

        val evenHalf = (head.size + 1) / 2
        val oddHalf = head.size / 2
        // 奇数位几乎全是 NUL ⇒ UTF-16LE（`41 00`）
        if (oddHalf > 0 && oddNul * 10 >= oddHalf * 7) {
            return CharsetGuess.Probable(StandardCharsets.UTF_16LE, confidence = 0.8)
        }
        // 偶数位几乎全是 NUL ⇒ UTF-16BE（`00 41`）
        if (evenHalf > 0 && evenNul * 10 >= evenHalf * 7) {
            return CharsetGuess.Probable(StandardCharsets.UTF_16BE, confidence = 0.8)
        }
        return null
    }

    /** 这段字节是否**整段**是合法 UTF-8（严格，不允许替换字符）。 */
    fun isStrictUtf8(bytes: ByteArray): Boolean = strictDecode(bytes, StandardCharsets.UTF_8).isSuccess

    // ------------------------------------------------------------ 严格转换

    /**
     * 严格解码：解不动就**失败**，绝不产生替换字符（U+FFFD）。
     *
     * ## 为什么不能用 `String(bytes, charset)`
     *
     * 那个构造函数**静默替换**坏字节为 `?` 或 U+FFFD ——
     * 于是"这个文件不是这种编码"这个**关键事实被抹掉**，用户看到的是满屏问号，
     * 而程序认为一切正常。
     *
     * ⚠️ 而"整段流式解码"与"按块解码"不等价（多字节字符会跨块）——
     * 所以本函数**要求传入完整字节**；分块场景请用 [StrictDecoder]。
     */
    fun strictDecode(bytes: ByteArray, charset: Charset): Result<String> =
        try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            Result.success(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString())
        } catch (t: Throwable) {
            Result.failure(TextEncodingException("这段内容不是有效的 ${charset.name()}", t))
        }

    /** 去掉 BOM 后的字节（无 BOM 则原样返回）。 */
    fun stripBom(bytes: ByteArray): ByteArray {
        val bom = detectByBom(bytes)?.bom ?: return bytes
        return bytes.copyOfRange(bom.size, bytes.size)
    }

    /**
     * 严格编码：**无法表示时失败**，绝不写 `?`。
     *
     * ## 用户原话
     *
     * > *「新增字符无法用原编码表示时**必须报错，禁止静默写 `?` 或替换字符**」*
     *
     * ## 为什么这条是保存安全的**前提**
     *
     * 用户在 GBK 文件里粘一个 emoji 然后保存：
     * - 若静默写 `?` ⇒ **原文被永久破坏**，而用户以为保存成功；
     * - 若报错 ⇒ 用户知道"这个字符存不进去"，可以选择换编码或删掉它。
     *
     * **⇒ 静默替换是"假成功"的典型形态：文件确实写了，但内容不是用户编辑的那个。**
     */
    fun strictEncode(text: String, charset: Charset): Result<ByteArray> =
        try {
            val encoder = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val buf = encoder.encode(java.nio.CharBuffer.wrap(text))
            val out = ByteArray(buf.remaining())
            buf.get(out)
            Result.success(out)
        } catch (t: Throwable) {
            Result.failure(
                TextEncodingException(
                    "有字符无法用 ${charset.name()} 表示，换一种编码或删掉该字符",
                    t,
                ),
            )
        }

    /**
     * 按 [charset] 编码并在需要时**前置 BOM**（[withBom] 为真且该编码有 BOM 时）。
     *
     * 用于"另存为 UTF-8 with BOM"这类明确要求；默认不加（现代工具多数不需要）。
     */
    fun encodeWithOptionalBom(text: String, charset: Charset, withBom: Boolean): Result<ByteArray> {
        val body = strictEncode(text, charset).getOrElse { return Result.failure(it) }
        if (!withBom) return Result.success(body)
        val bom = bomFor(charset) ?: return Result.success(body)
        return Result.success(bom + body)
    }

    /** 该编码对应的 BOM；无 BOM（如 GBK）返回 `null`。 */
    fun bomFor(charset: Charset): ByteArray? = when (charset.name()) {
        "UTF-8" -> BOM_UTF8
        "UTF-16LE" -> BOM_UTF16_LE
        "UTF-16BE" -> BOM_UTF16_BE
        "UTF-32LE" -> BOM_UTF32_LE
        "UTF-32BE" -> BOM_UTF32_BE
        else -> null
    }

    // -------------------------------------------------------------- 换行

    /**
     * 检测换行风格与**末尾是否有换行**（用户明确要求）。
     *
     * ## 为什么"混合"必须单独报告
     *
     * 用户原话：*「混合换行要能报告"混合"而不是静默归一化」*。
     *
     * 一个文件里既有 CRLF 又有 LF，通常是**编辑器/工具不一致**的痕迹。
     * 若保存时静默归一化，**整个文件的 diff 会变成"每一行都变了"** ——
     * 而那会让代码评审失去意义。**⇒ 报告混合，由用户决定。**
     */
    fun detectLineEndings(text: String): LineEndingInfo {
        var crlf = 0
        var lfOnly = 0
        var crOnly = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\r') {
                if (i + 1 < text.length && text[i + 1] == '\n') {
                    crlf++
                    i += 2
                    continue
                }
                crOnly++
            } else if (c == '\n') {
                lfOnly++
            }
            i++
        }
        val kinds = listOf(crlf, lfOnly, crOnly).count { it > 0 }
        val style = when {
            kinds == 0 -> LineEndingStyle.None
            kinds > 1 -> LineEndingStyle.Mixed
            crlf > 0 -> LineEndingStyle.Crlf
            lfOnly > 0 -> LineEndingStyle.Lf
            else -> LineEndingStyle.Cr
        }
        return LineEndingInfo(
            style = style,
            // "末尾是否有换行"只看有没有**任意**换行符结尾，与风格无关
            endsWithNewline = text.isNotEmpty() && (text.last() == '\n' || text.last() == '\r'),
            crlfCount = crlf,
            lfOnlyCount = lfOnly,
            crOnlyCount = crOnly,
        )
    }
}

/** 编码/解码失败（**不是** `IllegalArgumentException` —— 它是可预期的用户可见错误）。 */
class TextEncodingException(
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * 编码判定的三态。
 *
 * | 状态 | 含义 | UI 应如何显示 |
 * |---|---|---|
 * | [Certain] | 有 BOM，或整段严格通过 UTF-8 验证 | 直接显示编码名（如「UTF-8」） |
 * | [Probable] | 靠 NUL 分布等**统计特征**推断 | 显示「UTF-8（推测）」 |
 * | [Unknown] | 无法区分（GBK/Big5/Shift_JIS 之间） | **不要显示猜测**，让用户选 |
 *
 * **⇒ 三态的存在本身就是"不把猜测显示为确定结果"这条要求的类型化。**
 */
sealed interface CharsetGuess {

    /** **确定**：有 BOM，或整段严格通过 UTF-8 验证。 */
    data class Certain(val charset: Charset, val bom: ByteArray) : CharsetGuess {
        // ⚠️ ByteArray 的 equals 是引用比较 —— data class 自动生成的会用它，
        // 导致两个"内容相同"的 Certain 不相等。测试与 Set 场景都会踩。
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Certain) return false
            return charset == other.charset && bom.contentEquals(other.bom)
        }

        override fun hashCode(): Int = 31 * charset.hashCode() + bom.contentHashCode()
    }

    /** **推测**：靠统计特征（如 UTF-16 的 NUL 分布）推断。 */
    data class Probable(val charset: Charset, val confidence: Double) : CharsetGuess

    /**
     * **不确定**。
     *
     * 用户要求：「GBK / Big5 / 单字节编码并非总能自动区分 ⇒ **不把猜测显示为确定结果**」
     * ⇒ 此时 UI 应提供「作为文本打开」+「使用其他应用打开」，**不擅自用乱码覆盖**。
     */
    data object Unknown : CharsetGuess
}

/** 换行风格。 */
enum class LineEndingStyle {
    Lf,
    Crlf,
    Cr,

    /** 同一个文件里混用多种 —— **必须报告，不能静默归一化**。 */
    Mixed,

    /** 没有换行符（单行文本）。 */
    None,
}

/** 换行检测结果。 */
data class LineEndingInfo(
    val style: LineEndingStyle,
    /** **末尾是否有换行**（用户明确要求记录）。 */
    val endsWithNewline: Boolean,
    val crlfCount: Int,
    val lfOnlyCount: Int,
    val crOnlyCount: Int,
)
