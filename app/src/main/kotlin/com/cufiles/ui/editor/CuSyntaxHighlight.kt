package com.cufiles.ui.editor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import com.cufiles.theme.CuSyntaxColors

/**
 * 支持语法高亮的语言（0.1.26 t15）。
 *
 * 用户要求覆盖：Kotlin/Java、JS/TS、JSON、XML/HTML、YAML、Shell、Markdown。
 *
 * ## ⚠️ `Plain` 是**退回路径**，不是"一种语言"
 *
 * 用户要求「不识别的语言退回纯文本」。
 * 所以 [Plain] 的语义是"**没有任何高亮**" —— 整段文字用 `colors.plain`，
 * **不调用任何扫描器**（既快又安全）。
 */
enum class SyntaxLanguage(val displayName: String) {
    Kotlin("Kotlin"), Java("Java"), JavaScript("JavaScript"), TypeScript("TypeScript"),
    Json("JSON"), Xml("XML"), Html("HTML"), Yaml("YAML"), Shell("Shell"), Markdown("Markdown"),
    Python("Python"), C("C"), Cpp("C++"), CSharp("C#"), Go("Go"), Rust("Rust"), Swift("Swift"), Dart("Dart"),
    Php("PHP"), Ruby("Ruby"), Lua("Lua"), Groovy("Groovy / Gradle"), Sql("SQL"), Css("CSS"),
    Config("配置文件"), Toml("TOML"), Csv("CSV"), Tsv("TSV"), Log("日志"), Diff("Diff"), Smali("Smali"),
    Proto("Protobuf"), GraphQL("GraphQL"), Dockerfile("Dockerfile"), PowerShell("PowerShell"), Plain("纯文本");

    companion object {
        /**
         * 按扩展名 / 文件名猜语言（**纯函数**）。
         *
         * ⚠️ **这是"猜"，不是"判定"** —— 猜错的后果只是"退回纯文本"，
         * 因为 [Plain] 不做任何高亮。所以这里可以安全地宽进严出。
         *
         * @param fileName 文件名（含扩展名；不含路径）。
         */
        fun fromFileName(fileName: String): SyntaxLanguage {
            val lower = fileName.substringAfterLast('/').lowercase()
            if (lower == "dockerfile" || lower == "containerfile" || lower.startsWith("dockerfile.")) return Dockerfile
            if (lower.startsWith(".env.") || lower == ".env") return Config
            if (lower == "makefile" || lower == "gnumakefile") return Shell
            val ext = lower.substringAfterLast('.', "")
            return when (ext) {
                "kt", "kts" -> Kotlin
                "java" -> Java
                "js", "mjs", "cjs", "jsx" -> JavaScript
                "ts", "tsx" -> TypeScript
                "json", "jsonc", "json5", "jsonl", "ndjson", "webmanifest", "geojson", "babelrc", "eslintrc" -> Json
                "xml", "svg", "xsd", "xsl", "xslt", "plist", "pom", "rss", "atom" -> Xml
                "html", "htm", "xhtml", "vue", "svelte" -> Html
                "yaml", "yml" -> Yaml
                "sh", "bash", "zsh", "fish", "ksh", "bashrc", "zshrc", "profile", "mk" -> Shell
                "md", "markdown", "mdown", "mkd", "mdx" -> Markdown
                "py", "pyi", "pyw" -> Python
                "c", "h" -> C
                "cpp", "cc", "cxx", "c++", "hpp", "hh", "hxx", "ino" -> Cpp
                "cs", "csx" -> CSharp
                "go" -> Go
                "rs" -> Rust
                "swift" -> Swift
                "dart" -> Dart
                "php", "phtml" -> Php
                "rb", "rake", "gemspec" -> Ruby
                "lua", "luau" -> Lua
                "gradle", "groovy", "gvy" -> Groovy
                "sql", "ddl", "dml" -> Sql
                "css", "scss", "sass", "less" -> Css
                "ini", "cfg", "conf", "properties", "prop", "env", "editorconfig", "npmrc", "gitconfig", "inf" -> Config
                "toml" -> Toml
                "csv" -> Csv
                "tsv" -> Tsv
                "log", "logcat" -> Log
                "patch", "diff" -> Diff
                "smali" -> Smali
                "proto" -> Proto
                "graphql", "gql" -> GraphQL
                "dockerfile" -> Dockerfile
                "ps1", "psm1", "psd1" -> PowerShell
                else -> Plain
            }
        }
    }
}

/**
 * 高亮文本（**纯函数**，0.1.26 t15）。
 *
 * ## ⚠️ 只渲染，**绝不执行**
 *
 * 用户硬要求：「**高亮只渲染，不执行文件内容**」。
 * 本函数只做**字符串扫描**（正则 / 状态机），不 `eval`、不 `exec`、
 * 不加载任何脚本引擎、不解析成可执行结构。
 * **Markdown 的内嵌 HTML 也只当文本染色，不解析成 DOM。**
 *
 * ## 为什么是纯函数
 *
 * 1. **可单测**：不依赖组合、不依赖设备；
 * 2. **可记忆**：[rememberHighlightedText] 用 `remember(text, language, colors)`
 *    ⇒ **text 不变时不重建** —— 这是"不打断输入法组合态"的前提；
 * 3. **不持有状态**：调用方不能依赖"高亮会记住什么"。
 *
 * ## 实现策略（按语言分派）
 *
 * 每个语言一个**独立的小扫描器**，共用同一套 token 类型。
 * **未识别的语言（[SyntaxLanguage.Plain]）直接返回整段纯文本**，不扫描。
 *
 * @param text 原始文本。
 * @param language 语言；[SyntaxLanguage.Plain] 时不扫描。
 * @param colors 配色（由 `cuSyntaxColors()` 给）。
 * @return 带 `SpanStyle` 的 [AnnotatedString]。
 */
fun highlightSyntax(
    text: String,
    language: SyntaxLanguage,
    colors: CuSyntaxColors,
): AnnotatedString {
    // Plain ⇒ **不扫描**，整段用 plain 色（既快又安全）。
    if (language == SyntaxLanguage.Plain) {
        return AnnotatedString(text)
    }
    val styles = TokenKind.entries.map { styleFor(it, colors) }
    return buildAnnotatedString {
        append(text)
        val scanner = scannerFor(language)
        scanner.scan(text).forEach { token ->
            addStyle(
                style = styles[token.kind.ordinal],
                start = token.start,
                end = token.end,
            )
        }
    }
}

/**
 * 记忆版高亮（0.1.26 t15）。
 *
 * ## ⚠️ 为什么"text 不变时不重建"是硬要求
 *
 * 用户硬约束：「**输入中文时不能打断输入法组合态、移动光标或重置滚动位置**」。
 *
 * 如果每次按键都重建 `AnnotatedString`，`TextField` 会重组 ⇒
 * **可能打断 IME 组合态**（正在输入的拼音被吞）。
 *
 * 所以这里用 `remember(text, language, colors)`：
 * **三者都不变时返回同一个实例**（单测用 `assertSame` 钉住）。
 *
 * ## ⚠️ 边界（我必须说清）
 *
 * **本函数只保证"不重建"，不保证"输入法一定不被打断"** ——
 * 后者取决于 `TextField` 的接线方式（是否每次都塞新的 `AnnotatedString`）。
 * **接线责任在调用方**。
 *
 * @param text 原始文本。
 * @param language 语言。
 * @param colors 配色（**必须传进来**，不能在这里读 `MiuixTheme`，
 *   否则主题变化会让 remember key 变化而重建）。
 */
@Composable
fun rememberHighlightedText(
    text: String,
    language: SyntaxLanguage,
    colors: CuSyntaxColors,
): AnnotatedString = remember(text, language, colors) {
    highlightSyntax(text, language, colors)
}

/**
 * 缓存是否**必须**重建（**纯函数**，不依赖 Compose 运行时，0.1.26 t15）。
 *
 * ## 为什么需要它
 *
 * 「输入中文不打断输入法组合态」这条硬约束要求**"text 不变时不重建"**。
 * 而 `@Composable` 的 `remember` **在纯 JVM 单测里跑不了**（工程没有
 * `compose.ui.test` / robolectric / androidTest）。
 *
 * **⇒ 把判据抽成纯函数，就能单测。**
 *
 * ## ⚠️ 但这带来一个更危险的风险：两套判据漂移
 *
 * 如果 `rememberHighlightedText` 的 `remember(...)` key 与本函数的入参**不是同一组**，
 * 那么**单测绿着守一个空壳** —— 而这正是本轮最贵的教训
 * （`capabilityOf` 的本地/远端两套、`retryOpen` 的巧合对齐）。
 *
 * **⇒ `CuSyntaxHighlightKeysTest` 用源码断言钉住"两者参数集合相同"。**
 *
 * ## 为什么 `colors` 也算重建条件
 *
 * 切换主题（浅色 ⇄ 纯黑）后高亮**必须跟着变色**。
 * 若 `colors` 不进 key，就会出现"文本没变、但配色停在旧主题"的缺陷。
 *
 * @param oldText 上一次的文本。
 * @param newText 当前的文本。
 * @param oldLanguage 上一次的语言。
 * @param newLanguage 当前的语言。
 * @param oldColors 上一次的配色。
 * @param newColors 当前的配色。
 */
internal fun shouldRehighlight(
    oldText: String,
    newText: String,
    oldLanguage: SyntaxLanguage,
    newLanguage: SyntaxLanguage,
    oldColors: CuSyntaxColors,
    newColors: CuSyntaxColors,
): Boolean = oldText != newText ||
    oldLanguage != newLanguage ||
    oldColors != newColors

// ── token 模型 ────────────────────────────────────────────────────────────

/** 一个 token 的种类。 */
internal enum class TokenKind {
    Keyword,
    Str,
    Number,
    Comment,
    TypeName,
    FunctionName,
    Annotation,
}

/** 一个 token（半开区间 `[start, end)`）。 */
internal data class Token(
    val kind: TokenKind,
    val start: Int,
    val end: Int,
) {
    init {
        require(start >= 0 && end >= start) { "token 区间非法：[$start, $end)" }
    }
}

/** token → `SpanStyle`（注释额外斜体）。 */
private fun styleFor(kind: TokenKind, colors: CuSyntaxColors): SpanStyle = when (kind) {
    TokenKind.Keyword -> SpanStyle(color = colors.keyword)
    TokenKind.Str -> SpanStyle(color = colors.string)
    TokenKind.Number -> SpanStyle(color = colors.number)
    // 注释：低对比 + 斜体 —— 双重"退后"，而对比度仍 ≥ 3.0。
    TokenKind.Comment -> SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)
    TokenKind.TypeName -> SpanStyle(color = colors.typeName)
    TokenKind.FunctionName -> SpanStyle(color = colors.functionName)
    TokenKind.Annotation -> SpanStyle(color = colors.annotation)
}

/** 语言 → 扫描器。 */
internal fun scannerFor(language: SyntaxLanguage): TokenScanner = when (language) {
    SyntaxLanguage.Kotlin, SyntaxLanguage.Java -> CLikeScanner(kotlinJavaKeywords)
    SyntaxLanguage.JavaScript, SyntaxLanguage.TypeScript -> CLikeScanner(jsTsKeywords)
    SyntaxLanguage.Json -> JsonScanner
    SyntaxLanguage.Xml, SyntaxLanguage.Html -> MarkupScanner
    SyntaxLanguage.Yaml -> YamlScanner
    SyntaxLanguage.Shell -> ShellScanner
    SyntaxLanguage.Markdown -> MarkdownScanner
    SyntaxLanguage.Config, SyntaxLanguage.Toml, SyntaxLanguage.Csv, SyntaxLanguage.Tsv,
    SyntaxLanguage.Log, SyntaxLanguage.Diff, SyntaxLanguage.Smali, SyntaxLanguage.Dockerfile -> LineSyntax(language)
    // Plain 已在入口短路；这里只是让 `when` 穷尽。
    SyntaxLanguage.Plain -> EmptyScanner
    else -> SourceSyntax(language)
}

/** 扫描器接口。 */
internal interface TokenScanner {
    /** 扫出全部 token；实现必须**只读** `text`，不持有状态。 */
    fun scan(text: String): List<Token>
}

/** 不产出任何 token（Plain 兜底）。 */
internal object EmptyScanner : TokenScanner {
    override fun scan(text: String): List<Token> = emptyList()
}

// ── 关键字表 ──────────────────────────────────────────────────────────────

/** Kotlin / Java 关键字（两者的并集 —— 宁可多染，不可漏染）。 */
internal val kotlinJavaKeywords: Set<String> = setOf(
    "abstract", "actual", "annotation", "as", "assert", "break", "by", "catch",
    "class", "companion", "const", "constructor", "continue", "crossinline",
    "data", "default", "delegate", "do", "dynamic", "else", "enum", "expect",
    "extends", "external", "false", "final", "finally", "for", "fun", "get",
    "if", "implements", "import", "in", "infix", "init", "inline", "inner",
    "interface", "internal", "is", "it", "lateinit", "native", "new", "null",
    "object", "open", "operator", "out", "override", "package", "private",
    "protected", "public", "reified", "return", "sealed", "set", "static",
    "strictfp", "super", "suspend", "switch", "synchronized", "this", "throw",
    "throws", "transient", "true", "try", "typealias", "typeof", "val", "var",
    "vararg", "volatile", "when", "while", "yield",
)

/** JS / TS 关键字。 */
internal val jsTsKeywords: Set<String> = setOf(
    "abstract", "any", "as", "async", "await", "boolean", "break", "case",
    "catch", "class", "const", "continue", "debugger", "declare", "default",
    "delete", "do", "else", "enum", "export", "extends", "false", "finally",
    "for", "from", "function", "get", "if", "implements", "import", "in",
    "instanceof", "interface", "is", "let", "namespace", "never", "new",
    "null", "number", "of", "private", "protected", "public", "readonly",
    "return", "set", "static", "string", "super", "switch", "this", "throw",
    "true", "try", "type", "typeof", "undefined", "unknown", "var", "void",
    "while", "with", "yield",
)

// ── 扫描器实现 ────────────────────────────────────────────────────────────

/**
 * C 家族（Kotlin / Java / JS / TS）扫描器。
 *
 * **实现说明**：单遍扫描，逐字符判定。
 * **不做嵌套解析** —— 字符串里的 `#` 不当注释、注释里的引号不当字符串。
 */
internal class CLikeScanner(private val keywords: Set<String>) : TokenScanner {

    override fun scan(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                // 行注释：// 与 #
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    val end = text.indexOf('\n', i).let { if (it < 0) n else it }
                    out += Token(TokenKind.Comment, i, end)
                    i = end
                }
                // 块注释 /* */
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val close = text.indexOf("*/", i + 2)
                    val end = if (close < 0) n else close + 2
                    out += Token(TokenKind.Comment, i, end)
                    i = end
                }
                // 字符串
                c == '"' || c == '\'' || c == '`' -> {
                    val end = scanQuoted(text, i, c)
                    out += Token(TokenKind.Str, i, end)
                    i = end
                }
                // 数字
                c.isDigit() -> {
                    var j = i
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == '.' || text[j] == '_')) j++
                    out += Token(TokenKind.Number, i, j)
                    i = j
                }
                // 注解 / 标签：@Foo
                c == '@' -> {
                    var j = i + 1
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                    if (j > i + 1) out += Token(TokenKind.Annotation, i, j)
                    i = maxOf(j, i + 1)
                }
                // 标识符：关键字 / 类型名 / 函数名
                c.isLetter() || c == '_' -> {
                    var j = i
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                    val word = text.substring(i, j)
                    val kind = when {
                        word in keywords -> TokenKind.Keyword
                        // 大写开头 ⇒ 类型名（约定俗成，不是语义判定）
                        word.first().isUpperCase() -> TokenKind.TypeName
                        // 后面紧跟 `(` ⇒ 函数名
                        j < n && text[j] == '(' -> TokenKind.FunctionName
                        else -> null
                    }
                    if (kind != null) out += Token(kind, i, j)
                    i = j
                }
                else -> i++
            }
        }
        return out
    }

    /** 从 `open` 处的引号扫到闭合引号（处理转义）。 */
    private fun scanQuoted(text: String, open: Int, quote: Char): Int {
        var j = open + 1
        val n = text.length
        while (j < n) {
            when (text[j]) {
                '\\' -> j += 2 // 跳过转义符与它后面那个字符
                quote -> return j + 1
                '\n' -> if (quote != '`') return j else j++
                else -> j++
            }
        }
        return n
    }
}

/** JSON 扫描器：字符串 / 数字 / 键名。 */
internal object JsonScanner : TokenScanner {
    private val literals = setOf("true", "false", "null", "Infinity", "NaN")
    override fun scan(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c == '/' && text.getOrNull(i + 1) == '/' -> {
                    val end = text.indexOf('\n', i).let { if (it < 0) n else it }
                    out += Token(TokenKind.Comment, i, end)
                    i = end
                }
                c == '/' && text.getOrNull(i + 1) == '*' -> {
                    val close = text.indexOf("*/", i + 2)
                    val end = if (close < 0) n else close + 2
                    out += Token(TokenKind.Comment, i, end)
                    i = end
                }
                c.isLetter() || c == '_' -> {
                    var end = i + 1
                    while (end < n && (text[end].isLetterOrDigit() || text[end] == '_')) end++
                    var next = end
                    while (next < n && text[next].isWhitespace()) next++
                    if (text.getOrNull(next) == ':') out += Token(TokenKind.Annotation, i, end)
                    else if (text.substring(i, end) in literals) out += Token(TokenKind.Keyword, i, end)
                    i = end
                }
                c == '"' || c == '\'' -> {
                    val end = scanQuotedSimple(text, i)
                    // 后面（跳过空白）紧跟 `:` ⇒ 这是键名，用 annotation 色
                    var k = end
                    while (k < n && text[k].isWhitespace()) k++
                    val kind = if (k < n && text[k] == ':') TokenKind.Annotation else TokenKind.Str
                    out += Token(kind, i, end)
                    i = end
                }
                c.isDigit() || (c == '-' && i + 1 < n && text[i + 1].isDigit()) -> {
                    var j = i + 1
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == '.' ||
                            text[j] == '+' || text[j] == '-')) j++
                    out += Token(TokenKind.Number, i, j)
                    i = j
                }
                else -> i++
            }
        }
        return out
    }
}

/** XML / HTML 扫描器：标签 / 属性 / 注释。 */
internal object MarkupScanner : TokenScanner {
    override fun scan(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            if (text.startsWith("<!--", i)) {
                val close = text.indexOf("-->", i + 4)
                val end = if (close < 0) n else close + 3
                out += Token(TokenKind.Comment, i, end)
                i = end
                continue
            }
            if (text[i] == '<') {
                var k = i + 1
                while (k < n && text[k] !in " \t\n\r>") k++
                out += Token(TokenKind.TypeName, i, k)
                while (k < n && text[k] != '>') {
                    if (text[k] == '"' || text[k] == '\'') {
                        val end = text.indexOf(text[k], k + 1).let { if (it < 0) n else it + 1 }
                        out += Token(TokenKind.Str, k, end)
                        k = end
                    } else if (text[k].isLetter() || text[k] == '_') {
                        var j = k
                        while (j < n && (text[j].isLetterOrDigit() ||
                                text[j] == '_' || text[j] == '-' || text[j] == ':')) j++
                        var m = j
                        while (m < n && text[m].isWhitespace()) m++
                        if (m < n && text[m] == '=') out += Token(TokenKind.Annotation, k, j)
                        k = j
                    } else {
                        k++
                    }
                }
                if (k < n) out += Token(TokenKind.TypeName, k, k + 1)
                i = minOf(n, k + 1)
                continue
            }
            i++
        }
        return out
    }
}

/** YAML 扫描器：键 / 注释 / 字符串 / 数字。 */
internal object YamlScanner : TokenScanner {
    override fun scan(text: String): List<Token> {
        val out = ArrayList<Token>()
        var lineStart = 0
        val n = text.length
        while (lineStart <= n) {
            val nl = text.indexOf('\n', lineStart).let { if (it < 0) n else it }
            val line = text.substring(lineStart, nl)
            // 行内注释（` #` 之后，且不在引号里 —— 简化：取第一个非引号内的 #）
            val hash = indexOfUnquoted(line, '#')
            val codeEnd = if (hash < 0) line.length else hash
            if (hash >= 0) out += Token(TokenKind.Comment, lineStart + hash, nl)
            // 键：行首（跳过缩进）到 `:` 或 `: `
            var k = 0
            while (k < codeEnd && line[k].isWhitespace()) k++
            val colon = line.indexOf(':', k)
            if (colon in k until codeEnd) {
                out += Token(TokenKind.Annotation, lineStart + k, lineStart + colon)
            }
            // 值里的字符串 / 数字
            var j = maxOf(colon + 1, k)
            while (j < codeEnd) {
                val c = line[j]
                when {
                    c == '"' || c == '\'' -> {
                        val end = scanQuotedSimple(line, j)
                        out += Token(TokenKind.Str, lineStart + j, lineStart + minOf(end, codeEnd))
                        j = minOf(end, codeEnd)
                    }
                    c.isDigit() || (c == '-' && j + 1 < codeEnd && line[j + 1].isDigit()) -> {
                        var e = j + 1
                        while (e < codeEnd && (line[e].isLetterOrDigit() || line[e] == '.')) e++
                        out += Token(TokenKind.Number, lineStart + j, lineStart + e)
                        j = e
                    }
                    else -> j++
                }
            }
            if (nl >= n) break
            lineStart = nl + 1
        }
        return out
    }

    private fun indexOfUnquoted(s: String, ch: Char): Int {
        var i = 0
        var quote: Char? = null
        while (i < s.length) {
            val c = s[i]
            when {
                quote != null && c == quote -> quote = null
                quote == null && (c == '"' || c == '\'') -> quote = c
                quote == null && c == ch -> return i
            }
            i++
        }
        return -1
    }
}

/** Shell 扫描器：注释 / 字符串 / 变量 / 关键字。 */
internal object ShellScanner : TokenScanner {
    private val keywords = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "do", "done",
        "case", "esac", "function", "return", "exit", "local", "export",
        "readonly", "declare", "unset", "shift", "source", "in", "select",
        "break", "continue", "trap", "eval", "exec", "set",
    )

    override fun scan(text: String): List<Token> {
        val out = ArrayList<Token>()
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i]
            when {
                c == '#' -> {
                    val end = text.indexOf('\n', i).let { if (it < 0) n else it }
                    out += Token(TokenKind.Comment, i, end)
                    i = end
                }
                c == '"' || c == '\'' -> {
                    val end = scanQuotedSimple(text, i)
                    out += Token(TokenKind.Str, i, end)
                    i = end
                }
                // 变量 $VAR / ${VAR}
                c == '$' && i + 1 < n -> {
                    var j = i + 1
                    if (j < n && text[j] == '{') {
                        val close = text.indexOf('}', j)
                        j = if (close < 0) n else close + 1
                    } else {
                        while (j < n && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                    }
                    out += Token(TokenKind.Annotation, i, j)
                    i = maxOf(j, i + 1)
                }
                c.isLetter() || c == '_' -> {
                    var j = i
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                    val word = text.substring(i, j)
                    if (word in keywords) out += Token(TokenKind.Keyword, i, j)
                    else if (j < n && text[j] == '(') out += Token(TokenKind.FunctionName, i, j)
                    i = j
                }
                c.isDigit() -> {
                    var j = i
                    while (j < n && text[j].isLetterOrDigit()) j++
                    out += Token(TokenKind.Number, i, j)
                    i = j
                }
                else -> i++
            }
        }
        return out
    }
}

/** Markdown 扫描器：标题 / 代码围栏 / 强调。 */
internal object MarkdownScanner : TokenScanner {
    override fun scan(text: String): List<Token> {
        val out = ArrayList<Token>()
        var lineStart = 0
        val n = text.length
        var inFence = false
        while (lineStart <= n) {
            val nl = text.indexOf('\n', lineStart).let { if (it < 0) n else it }
            val line = text.substring(lineStart, nl)
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("```") || trimmed.startsWith("~~~") -> {
                    out += Token(TokenKind.Comment, lineStart, nl)
                    inFence = !inFence
                }
                inFence -> out += Token(TokenKind.Str, lineStart, nl)
                trimmed.startsWith("#") -> out += Token(TokenKind.Keyword, lineStart, nl)
                trimmed.startsWith(">") -> out += Token(TokenKind.Comment, lineStart, nl)
                else -> {
                    // 行内代码 `...` 与强调 **...**
                    scanInline(line, lineStart, out)
                }
            }
            if (nl >= n) break
            lineStart = nl + 1
        }
        return out
    }

    private fun scanInline(line: String, base: Int, out: MutableList<Token>) {
        var i = 0
        while (i < line.length) {
            when {
                line[i] == '`' -> {
                    val close = line.indexOf('`', i + 1)
                    if (close < 0) return
                    out += Token(TokenKind.Str, base + i, base + close + 1)
                    i = close + 1
                }
                line.startsWith("**", i) -> {
                    val close = line.indexOf("**", i + 2)
                    if (close < 0) return
                    out += Token(TokenKind.Annotation, base + i, base + close + 2)
                    i = close + 2
                }
                line[i] == '[' -> {
                    val close = line.indexOf(']', i)
                    if (close < 0) return
                    out += Token(TokenKind.TypeName, base + i, base + close + 1)
                    i = close + 1
                }
                else -> i++
            }
        }
    }
}

/** 简单引号扫描（不处理跨行）。 */
private fun scanQuotedSimple(text: String, open: Int): Int {
    val quote = text[open]
    var j = open + 1
    val n = text.length
    while (j < n) {
        when (text[j]) {
            '\\' -> j += 2
            quote -> return j + 1
            '\n' -> return j
            else -> j++
        }
    }
    return n
}
