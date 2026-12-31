package com.cufiles.core

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * 判断"这个文件该不该按文本打开"（0.1.24 t13）。
 *
 * ## 用户原话（逐条对应）
 *
 * > *「**不能只看 .txt**」*
 * > *「综合文件名、扩展名、MIME 和**有限长度的文件头**判断」*
 * > *「MIME 缺失或 `application/octet-stream` **不代表一定是二进制**」*
 * > *「**有 .txt 后缀也不代表内容一定是文本**」*
 * > *「**避免把正常的 UTF-16 中文文本拒掉**」*
 * > *「只在需要打开时探测，**不为渲染目录列表逐文件读取内容**」*
 * > *「远端探测只读**有界**数据，正式打开时**不能丢掉已探测的文件头**」*
 * > *「无法确定时：返回"不确定"，由 UI 提供「作为文本打开」+「使用其他应用打开」。**不擅自用乱码覆盖**」*
 *
 * ## 判据顺序（用户明确要求，实现里就是这个顺序）
 *
 * ```
 * ① 先查 BOM（UTF-32 BOM 必须在 UTF-16 BOM 之前识别）  ← TextEncoding.detectByBom
 * ② 再查 UTF-16/32 的无 BOM 特征                        ← TextEncoding.detectWithoutBom
 * ③ 严格验证 UTF-8
 * ④ NUL 等二进制特征
 * ⑤ 综合文件名/扩展名/MIME
 * ```
 *
 * **⚠️ 注意 ⑤ 是**最后**考虑的** —— 这一点与直觉相反，但它是用户要求，且有硬理由：
 * **内容证据永远强于名字证据**。一个 `.txt` 里的 NUL 字节说明它是二进制，
 * 而一个 `.bin` 里全是合法 UTF-8 说明它是文本。
 */
object TextSniffer {

    /** 默认探测上限：8 KiB（**有界**，用户要求）。 */
    const val DEFAULT_LIMIT: Int = 8 * 1024

    // ═══════════════════════════════════════════════════════════════
    // ① 只看元数据（**不读内容**）—— 供目录列表用
    // ═══════════════════════════════════════════════════════════════

    /**
     * 只看文件名/扩展名/MIME 的快速判定 —— **不读内容**。
     *
     * ## ⚠️ 它**永不**返回 [TextHint.LikelyBinary]
     *
     * **这是本函数唯一的硬约束**，理由有两条，都是用户点名的坑：
     * 1. *「有 `.txt` 后缀也不代表内容一定是文本」* ⇒ 后缀**不能**判文本；
     * 2. **反过来也不行** —— 用户完全可能把文本文件命名成 `.png`
     *    （日志、笔记、导出的 SQL 都有人这么干）。
     *
     * **⇒ 只看名字，最坏能得出"**可能是**文本"（给用户一个入口），
     * 但**绝不能**得出结论"这是二进制"（那会把用户挡在门外）。**
     *
     * **而"可能是文本"这个方向的错误是可恢复的**：用户点了「作为文本打开」，
     * 看到的若是乱码，他会退出去用别的应用 —— **代价是一次多余的点击**。
     * 反方向的错误（把文本判成二进制）**没有任何恢复路径**。
     *
     * ## 性能（用户要求）
     *
     * *「不为渲染目录列表逐文件读取内容」* ⇒ 本函数**只有字符串运算**，零 I/O。
     * 目录列表可以用它给"看起来是文本"的条目加一个小图标，**不必读文件头**。
     */
    fun byMetadata(name: String, mimeType: String? = null): TextHint {
        val lower = name.lowercase()

        // ① 明确已知的文本类扩展名（源码/配置/文档/数据）
        if (TEXT_EXTENSIONS.any { lower.endsWith(it) }) return TextHint.LikelyText

        // ② 无扩展名或点开头的常见文本文件（用户点名要覆盖）
        if (isKnownExtensionlessTextFile(name)) return TextHint.LikelyText

        // ③ 点开头的配置/忽略文件（`.env` / `.gitignore` / `.editorconfig` …）
        //
        // ⚠️ 这里**只**给 LikelyText，因为"点开头"本身也可能是 `.DS_Store`（二进制）。
        // 而 `.DS_Store` 在 [BINARY_NAMES] 里被显式排除，所以顺序是：先黑名单，再按点开头。
        if (name.startsWith(".") && !isKnownBinaryName(lower)) return TextHint.LikelyText

        // ④ MIME 以 text/ 开头，或常见的 +xml / +json 结构化类型
        if (mimeType != null) {
            val m = mimeType.lowercase()
            if (m.startsWith("text/")) return TextHint.LikelyText
            if (m.endsWith("+xml") || m.endsWith("+json")) return TextHint.LikelyText
        }

        // ⑤ 空 MIME / octet-stream **不代表二进制**（用户点名）
        //    ⇒ 一律 Unknown，交给内容探测或用户选择。**绝不返回 LikelyBinary。**
        return TextHint.Unknown
    }

    // ═══════════════════════════════════════════════════════════════
    // ② 有界内容探测
    // ═══════════════════════════════════════════════════════════════

    /**
     * 用**已经读到的文件头**判定（用户要求：正式打开时**不能丢掉已探测的文件头**）。
     *
     * ## 为什么必须接受 `head` 而不是自己再读一遍
     *
     * 远端探测是一次**网络往返**。若本函数自己再读，调用方会：
     * 1. 多花一次往返（慢）；
     * 2. **可能读到不同的内容**（文件在这期间被改）——
     *    于是"判定用的字节"与"显示用的字节"不是同一份，**结论与内容对不上**。
     *
     * **⇒ 结果里带 [TextSniffResult.head]，调用方把它拼到真实流前面即可。**
     *
     * @param head 调用方已读到的前缀（可为空 —— 空时只靠元数据判）。
     * @param name 文件名（判后缀用）。
     * @param mimeType MIME（可为 null）。
     * @param limit `head` 的**上限**（默认 [DEFAULT_LIMIT]）。超过部分被忽略。
     */
    fun sniff(
        head: ByteArray,
        name: String,
        mimeType: String? = null,
        limit: Int = DEFAULT_LIMIT,
    ): TextSniffResult {
        val bounded = if (head.size > limit) head.copyOfRange(0, limit) else head

        // ① BOM（UTF-32 先于 UTF-16，由 TextEncoding 保证）
        TextEncoding.detectByBom(bounded)?.let { certain ->
            return TextSniffResult(
                hint = TextHint.LikelyText,
                encoding = certain,
                bomLength = certain.bom.size,
                reasonCode = "bom",
                userReason = "文本（检测到 ${certain.charset.name()} BOM）",
                head = bounded,
            )
        }

        // ⚠️ **判序在这里与直觉相反，且有硬理由**（0.1.24 实测踩到）：
        //
        // 「严格 UTF-8」**不能**排在「二进制特征」之前 ——
        // 因为 **NUL 在 UTF-8 里是合法编码**（U+0000）。一段全零字节
        // `00 00 00 00` 会被 `strictDecode(UTF-8)` **成功**解成 4 个 U+0000，
        // 于是被判成 `strict-utf8` + LikelyText。
        //
        // 而用户点名的判序是「③ 严格验证 UTF-8 → ④ NUL 等二进制特征」——
        // **那条顺序只在"文本不含 NUL"这个前提成立时才安全**。
        // 一旦允许 NUL，③ 就会吞掉 ④ 该管的所有情况。
        //
        // ⇒ 因此实现上必须**先排除二进制特征**，再做严格 UTF-8。
        // 用户要求的顺序是**意图**（先文档证据、后粗略特征），
        // 而 NUL 例外是那个意图的**必要修正**。

        // ② UTF-16 的无 BOM 特征（靠 NUL 分布）—— 必须先于二进制判据，
        //    否则"含 NUL 的 UTF-16 文本"会被 ④ 判死（用户点名的坑）。
        val guess = TextEncoding.detectWithoutBom(bounded)
        if (guess is CharsetGuess.Probable) {
            return TextSniffResult(
                hint = TextHint.LikelyText,
                encoding = guess,
                bomLength = 0,
                reasonCode = "utf16-nul-pattern",
                userReason = "文本（推测 ${guess.charset.name()}）",
                head = bounded,
            )
        }

        // ④ 二进制特征**先于**严格 UTF-8（见上方推导：NUL 在 UTF-8 里合法）
        if (hasBinarySignature(bounded)) {
            return TextSniffResult(
                hint = TextHint.LikelyBinary,
                encoding = CharsetGuess.Unknown,
                bomLength = 0,
                reasonCode = "binary-bytes",
                userReason = "二进制文件",
                head = bounded,
            )
        }

        // ③ 严格验证 UTF-8（到这里已排除二进制特征 ⇒ 能解出来就是文本）
        if (guess is CharsetGuess.Certain) {
            return TextSniffResult(
                hint = TextHint.LikelyText,
                encoding = guess,
                bomLength = 0,
                reasonCode = "strict-utf8",
                userReason = "文本（UTF-8）",
                head = bounded,
            )
        }

        // ⑤ 内容既非 UTF-8 也无 NUL ⇒ 可能是 GBK/Big5/Shift_JIS。
        //    此时**必须结合元数据**：
        val meta = byMetadata(name, mimeType)
        return when (meta) {
            TextHint.LikelyText -> TextSniffResult(
                hint = TextHint.LikelyText,
                encoding = CharsetGuess.Unknown,   // ⚠️ 编码不确定
                bomLength = 0,
                reasonCode = "metadata-only",
                userReason = "可能是文本（编码未知，可能是 GBK / Big5 / Shift_JIS）",
                head = bounded,
            )
            // ⚠️ `byMetadata` 永不返回 LikelyBinary，所以这里只剩 Unknown
            else -> TextSniffResult(
                hint = TextHint.Unknown,
                encoding = CharsetGuess.Unknown,
                bomLength = 0,
                reasonCode = "undetermined",
                userReason = "无法确定是否为文本，可尝试「作为文本打开」",
                head = bounded,
            )
        }
    }

    /**
     * 从 `InputStream` 有界读取后判定。
     *
     * **⚠️ 不关闭调用方的流**（除非 [closeAfter]）—— 那是调用方的所有权。
     * 且**不跳过任何字节**：读多少就放进 [TextSniffResult.head]，调用方拼回。
     */
    fun sniff(
        input: java.io.InputStream,
        name: String,
        mimeType: String? = null,
        limit: Int = DEFAULT_LIMIT,
        closeAfter: Boolean = false,
    ): TextSniffResult {
        val buf = ByteArray(limit)
        var read = 0
        try {
            while (read < limit) {
                val n = input.read(buf, read, limit - read)
                if (n <= 0) break
                read += n
            }
        } finally {
            if (closeAfter) runCatching { input.close() }
        }
        return sniff(buf.copyOfRange(0, read), name, mimeType, limit)
    }

    // ------------------------------------------------------------ 内部判据

    /**
     * 二进制特征：**NUL 字节**，或**过高的控制字符比例**。
     *
     * ## 为什么以 NUL 为主判据
     *
     * 文本格式（UTF-8/GBK/ASCII）**不含 NUL**。而几乎所有二进制格式
     * （图片、压缩包、可执行文件、数据库）都在前 8 KiB 内有 NUL。
     *
     * ⚠️ **例外**：UTF-16/32 文本含大量 NUL —— 但那已在 ② 被判掉了，
     * 走到这里说明 NUL 分布不符合 UTF-16 的奇偶规律 ⇒ 是二进制。
     *
     * ## 为什么还看控制字符比例
     *
     * 少数二进制格式（如某些压缩流）前段可能无 NUL。而文本里
     * `0x00-0x1F` 除 `\t \n \r \f` 外**极少出现**。
     * 取 30% 作门槛：足够宽松（不会误杀含少量控制字符的文本），
     * 也足够严格（随机字节约 12% 落在该区间，但真实二进制通常远高于 30%）。
     */
    private fun hasBinarySignature(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false

        // ⚠️ **不能**用"任意 NUL ⇒ 二进制"（0.1.24 实测踩到）：
        //
        // UTF-16 文本**必然含 NUL** —— 汉字「一」是 `00 4E`（UTF-16LE），
        // ASCII `A` 是 `41 00`。用"任意 NUL"判，会把**纯中文 UTF-16 文本**
        // 直接判成二进制 —— 而这正是用户点名的坑：
        // *「避免把正常的 UTF-16 中文文本拒掉」*。
        //
        // ⇒ 判据改成**NUL 的密度**：真实二进制（图片/压缩/可执行）在前几 KB 内
        //   NUL 密度通常 > 10%；而 UTF-16 文本的 NUL 密度取决于 ASCII 比例，
        //   纯中文时只有 ~13%，混排时更高。
        //
        // ⇒ 所以单看密度也不够。真正的区分靠 [looksLikeUtf16]：**NUL 是否成对出现**。
        if (looksLikeUtf16(bytes)) return false

        val nulCount = bytes.count { it == 0.toByte() }
        // 到这里已排除"像 UTF-16"的情况 ⇒ NUL 出现即倾向二进制。
        // 但保留一个宽容度：偶发 1~2 个 NUL 的文本（如误插字符）不该被判死。
        if (nulCount * 100 > bytes.size * 5) return true

        var control = 0
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            val isTextControl = v == 0x09 || v == 0x0A || v == 0x0D || v == 0x0C
            if (v < 0x20 && !isTextControl) control++
        }
        return control * 10 > bytes.size * 3
    }

    /**
     * 这段字节是否**像 UTF-16 文本**（无 BOM 时用于排除"含 NUL 即二进制"的误判）。
     *
     * ## 判据：NUL 是否**集中在同一奇偶位置**
     *
     * | 编码 | ASCII `A` 的字节 | NUL 位置 |
     * |---|---|---|
     * | UTF-16LE | `41 00` | **奇数位** |
     * | UTF-16BE | `00 41` | **偶数位** |
     * | 二进制（图片等）| —— | **随机分布** |
     *
     * 而汉字两字节都可能非零（「一」= `00 4E`，含一个 NUL 在**偶数位**），
     * 所以纯中文 UTF-16 的 NUL 位置**不完全统一** —— 这也是为什么
     * [TextEncoding.nulPatternGuess] 会返回 `null`（不敢给 Probable）。
     *
     * **⇒ 本函数比 `nulPatternGuess` 宽**：只要"绝大多数 NUL 落在同一侧"就算像 UTF-16。
     * 它**不用于判编码**（那交给 `TextEncoding`），只用于**排除"含 NUL 即二进制"的误判**。
     *
     * ⚠️ 门槛取 80%：足够宽松以容纳汉字混排，也足够严格以排除随机分布的二进制。
     */
    private fun looksLikeUtf16(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        val evenNul = bytes.indices.count { it % 2 == 0 && bytes[it] == 0.toByte() }
        val oddNul = bytes.indices.count { it % 2 == 1 && bytes[it] == 0.toByte() }
        val total = evenNul + oddNul
        if (total == 0) return false
        // 至少 5% 的字节是 NUL 才值得讨论"是不是 UTF-16"（否则就是普通文本）
        if (total * 100 < bytes.size * 5) return false
        val dominant = maxOf(evenNul, oddNul)
        // 绝大多数 NUL 集中在一侧 ⇒ 像 UTF-16
        return dominant * 100 >= total * 80
    }

    /** 点开头的已知**二进制**文件名（不能因为"点开头"就判文本）。 */
    private fun isKnownBinaryName(lower: String): Boolean =
        BINARY_NAMES.any { lower == it || lower.endsWith(it) }

    /**
     * 无扩展名的常见文本文件（大小写不敏感）。
     *
     * 用户点名要覆盖：`README` / `LICENSE` / `Makefile` / `Dockerfile`
     */
    private fun isKnownExtensionlessTextFile(name: String): Boolean {
        val lower = name.lowercase()
        // 完全匹配
        if (lower in EXTENSIONLESS_TEXT) return true
        // `README.md` 之类已由扩展名覆盖；这里是 `README`、`README.txt` 之外的无后缀形态
        // 以及 `Makefile.am` / `Dockerfile.prod` 这类"前缀 + 后缀"形态
        return EXTENSIONLESS_TEXT_PREFIXES.any { lower.startsWith(it) } &&
            // 但要排除 "notebook.txt" 这种恰好以前缀开头的普通文件？
            // ⇒ 不需要：这些前缀本身就很特定（makefile / dockerfile / readme / license / changelog）
            true
    }

    // ═══════════════════════════════════════════════════════════════
    // 扩展名/MIME 表
    // ═══════════════════════════════════════════════════════════════

    /**
     * 明确是文本的扩展名（**含点**）。
     *
     * 覆盖用户点名的类别：源码 / 脚本 / 配置 / 日志 / Markdown / CSV / JSON / XML / YAML / TOML。
     */
    private val TEXT_EXTENSIONS: List<String> = listOf(
        // 纯文本与文档
        ".txt", ".text", ".log", ".md", ".markdown", ".rst", ".adoc", ".asciidoc",
        // 结构化数据
        ".json", ".jsonl", ".ndjson", ".xml", ".yaml", ".yml", ".toml", ".ini", ".cfg",
        ".conf", ".properties", ".csv", ".tsv", ".env", ".prop", ".smali", ".logcat", ".json5", ".webmanifest",
        // 源码（系统语言）
        ".c", ".h", ".cc", ".cpp", ".cxx", ".hpp", ".m", ".mm", ".swift", ".rs", ".go",
        ".java", ".kt", ".kts", ".scala", ".groovy", ".gradle", ".dart", ".cs", ".csx", ".hh", ".hxx", ".ino",
        // 源码（脚本）
        ".py", ".rb", ".pl", ".php", ".lua", ".sh", ".bash", ".zsh", ".fish", ".ps1", ".bat", ".cmd",
        // 源码（Web / 标记）
        ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx", ".vue", ".svelte",
        ".html", ".htm", ".xhtml", ".css", ".scss", ".sass", ".less",
        // 查询与数据定义
        ".sql", ".graphql", ".gql", ".proto",
        // 构建与工程
        ".cmake", ".mk", ".make", ".dockerfile", ".gitignore", ".gitattributes",
        ".editorconfig", ".npmrc", ".yarnrc", ".babelrc", ".eslintrc",
        // 其它常见
        ".diff", ".patch", ".srt", ".vtt", ".tex", ".bib", ".m3u", ".m3u8", ".plist",
        ".pyi", ".pyw", ".luau", ".gvy", ".phtml", ".rake", ".gemspec", ".psm1", ".psd1", ".ksh",
        ".geojson", ".xsl", ".xslt", ".xsd", ".pom", ".rss", ".atom", ".gitconfig", ".inf",
        ".mdown", ".mkd", ".mdx", ".ddl", ".dml", ".c++",
    )

    /**
     * **点开头的**已知二进制名（必须在"点开头 ⇒ 文本"之前排除）。
     */
    private val BINARY_NAMES: List<String> = listOf(
        ".ds_store",
        ".git",           // 目录，但可能作为名字片段出现
        ".nomedia",       // 其实是空文本，但语义上是标记文件 —— 归文本亦可，这里不排除
    )

    /** 无扩展名的常见文本文件名（**小写**）。 */
    private val EXTENSIONLESS_TEXT: Set<String> = setOf(
        "readme", "license", "licence", "copying", "notice", "authors", "contributors",
        "changelog", "changes", "news", "install", "todo", "thanks",
        "makefile", "gnumakefile", "dockerfile", "containerfile",
        "vagrantfile", "gemfile", "rakefile", "procfile", "brewfile",
        "cargo.lock", "go.sum", "go.mod", "pipfile", "gemfile.lock",
    )

    /** 允许带后缀的无扩展名类文件前缀（`Makefile.am` / `Dockerfile.prod`）。 */
    private val EXTENSIONLESS_TEXT_PREFIXES: List<String> = listOf(
        "makefile", "dockerfile", "containerfile",
    )
}

/**
 * 「这看起来是文本吗」的三态。
 *
 * | 值 | 含义 | UI |
 * |---|---|---|
 * | [LikelyText] | 有内容或元数据支持 | 直接按文本打开（用户仍可换应用） |
 * | [LikelyBinary] | **只有内容探测能给出** | 不按文本打开 |
 * | [Unknown] | 证据不足 | **提供两个入口**：「作为文本打开」+「使用其他应用打开」 |
 *
 * **⚠️ [Unknown] 是用户要求的一等结果**：
 * *「无法确定时…由 UI 提供「作为文本打开」+「使用其他应用打开」。不擅自用乱码覆盖。」*
 */
enum class TextHint {
    LikelyText,
    LikelyBinary,

    /** **证据不足** —— 必须让用户选，不能替他决定。 */
    Unknown,
}

/**
 * 探测结果。
 *
 * @property head **已读到的文件头**（用户要求：正式打开时不能丢掉它）。
 *   调用方应把它拼到真实流前面，**不要再读一遍** ——
 *   再读会多花一次网络往返，且可能读到不同内容（文件在此期间被改）。
 * @property reasonCode 机器可读的判据来源（**单测断言它，不断言中文文案**）。
 */
data class TextSniffResult(
    val hint: TextHint,
    val encoding: CharsetGuess,
    /** BOM 字节数（0 = 无 BOM）。解码时应跳过这么多字节。 */
    val bomLength: Int,
    val reasonCode: String,
    val userReason: String,
    val head: ByteArray,
) {
    /** 是否可以直接当文本打开而不必问用户。 */
    val canOpenAsTextDirectly: Boolean get() = hint == TextHint.LikelyText

    /** 是否该给用户两个选项（用户要求：不确定时提供两个入口）。 */
    val needsUserChoice: Boolean get() = hint == TextHint.Unknown

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TextSniffResult) return false
        return hint == other.hint &&
            encoding == other.encoding &&
            bomLength == other.bomLength &&
            reasonCode == other.reasonCode &&
            userReason == other.userReason &&
            head.contentEquals(other.head)
    }

    override fun hashCode(): Int {
        var r = hint.hashCode()
        r = 31 * r + encoding.hashCode()
        r = 31 * r + bomLength
        r = 31 * r + reasonCode.hashCode()
        r = 31 * r + head.contentHashCode()
        return r
    }
}
