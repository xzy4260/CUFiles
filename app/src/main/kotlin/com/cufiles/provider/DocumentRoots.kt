package com.cufiles.provider

import com.cufiles.core.Paths

/**
 * SAF 根目录（`DocumentsContract.Root`）的**纯数据**描述与解析。
 *
 * ## 为什么解析逻辑独立于 `CuFilesDocumentsProvider`
 *
 * `DocumentsProvider` 是一个 `ContentProvider`：要测它得跑 Android 运行时
 * （Robolectric 或仪器测试），而本工程只有 JVM 单测。把"资源 → 根列表"这一步
 * 拆成**两层**之后：
 *
 * ```
 * ┌ XML 文本 / XmlPullParser ─┐
 * │  （很薄，只负责取属性）      │  parse(xml: String)  ← 单测覆盖
 * └────────────┬──────────────┘
 *              ▼
 *     List<Map<String,String>>  「属性块」
 *              ▼
 *        fromBlocks(...)        ← **全部校验都在这里**，单测覆盖
 * ```
 *
 * 真正的 provider 只有"把 [DocumentRoot] 翻译成 Cursor 行"这种机械工作。
 *
 * ## 一条根的两个身份，必须分清
 *
 * | 名字 | 用途 | 谁写 |
 * |---|---|---|
 * | [DocumentRoot.id] | 进 documentId 前缀，**跨应用长期存活** | 本文件（`id=` 属性） |
 * | [DocumentRoot.path] | 权限边界：provider 只允许访问它及以下 | 本文件（`path=` 属性） |
 *
 * **`id` 发布后永远不能改**：它会进 `content://` URI 被别的应用长期持有
 * （用户在某个应用里的"最近使用"就有）。改了的后果是老 URI 全部
 * `FileNotFoundException`，而系统文件选择器会把它记成一个"已失效的提供方"。
 * 想换展示名改 `title` 就好 —— 那不进 id。
 *
 * ## 为什么要给文档 id 也带根 id
 *
 * 因为 `documentId` 来自**任何应用**（`content://com.cufiles.documents/…` 是公开的）。
 * 如果 id 就是一条裸绝对路径，那么 `documentId=/data/system/users/0` 在语法上完全
 * 合法，我们只能靠"再判一次它在不在根内"兜住。把根 id 编进去之后，**根是身份的
 * 一部分**，越界校验变成结构性的（[DocumentIds.resolve] 第一件事就是查根）。
 */
data class DocumentRoot(
    /** 稳定根 id（只允许 `a-z 0-9 _`，会进 documentId 前缀）。 */
    val id: String,
    /** 该根的绝对路径，同时是**权限边界**。已 `Paths.normalize`。 */
    val path: String,
    /** 系统文件选择器里显示的名字。 */
    val title: String,
    /** 根下面那行小字；`null` = 不显示。 */
    val summary: String?,
    /** 图标名字（由 provider 映射成 drawable；不认识就画默认图标）。 */
    val icon: String?,
)

/**
 * `res/xml/documents_provider.xml` 的解析器。
 *
 * ## 为什么是"最小属性解析"而不是直接用 `XmlPullParser` 吃一切
 *
 * 本对象的输入是本工程**自己的**资源文件（不是从网络 / 别的应用来的不可信 XML），
 * 形态固定为 `<roots><root …/></roots>`。`parse(xml: String)` 只做"读属性"一件事，
 * 于是它能在 JVM 单测里跑（`XmlPullParser` 做不到 —— 它要 `Resources`）。
 *
 * provider 那边走 `parse(parser: XmlPullParser)`：它只负责把每个 `<root>` 的
 * 属性收集成 [Attributes] 块，然后**同一份** [fromBlocks] 做校验 ——
 * 两条路径的校验逻辑**只有一份**。
 *
 * ## 为什么坏条目"丢弃 + 记录"而不是抛异常
 *
 * 一个写坏的根不应该让整个 provider 起不来（那会让系统文件选择器里 CUFiles
 * 变成"不可用"，连好用的根也一起没了）。丢弃并把原因记进 [ParseResult.problems]，
 * provider 会把它打到 logcat 上。
 */
object DocumentRoots {

    /** 一个 `<root>` 的属性集合（已做实体还原与 trim）。 */
    typealias Attributes = Map<String, String>

    /** 一条根被丢弃的原因（诊断用，也进日志）。 */
    data class Problem(val reason: String)

    /** 解析结果。[roots] 已通过全部校验、已去重。 */
    data class ParseResult(
        val roots: List<DocumentRoot>,
        val problems: List<Problem> = emptyList(),
    ) {
        companion object {
            val EMPTY: ParseResult = ParseResult(emptyList(), emptyList())
        }
    }

    /**
     * 解析 `documents_provider.xml` 的**文本**内容（单测 / 诊断入口）。
     *
     * 支持两种排版：
     * 1. 自闭合：`<root id="…" path="…" />`
     * 2. 带空白 / 子节点：`<root\n  id="…"\n  path="…">…</root>`
     *
     * 注释（`<!-- … -->`）**先整体剥掉** —— 本工程资源的注释里就举了
     * `<root id="primary" …>` 这样的例子，不剥会被当成真的根
     * （那会得到一个"注释里那个根"的幽灵条目）。
     *
     * **永不抛异常**：坏输入 ⇒ 空结果 + problem。
     */
    fun parse(xml: String): ParseResult =
        fromBlocks(rootBlocks(stripComments(xml)).map { attributes(it) })

    /**
     * 校验并构造根列表 —— **两条解析路径的唯一真值源**。
     *
     * @param blocks 每个 `<root>` 元素的属性集合，按文件顺序。
     */
    fun fromBlocks(blocks: List<Attributes>): ParseResult {
        val candidates = ArrayList<DocumentRoot>(blocks.size)
        val problems = ArrayList<Problem>()
        for (attrs in blocks) {
            val id = attrs["id"]?.trim().orEmpty()
            val rawPath = attrs["path"]?.trim().orEmpty()
            if (id.isEmpty()) {
                problems.add(Problem("缺少 id 的 <root> 已丢弃"))
                continue
            }
            if (!isValidRootId(id)) {
                problems.add(Problem("id「$id」不合法（只允许 a-z 0-9 _），已丢弃"))
                continue
            }
            if (!rawPath.startsWith("/")) {
                problems.add(Problem("根「$id」的 path 必须是绝对路径：$rawPath"))
                continue
            }
            val path = Paths.normalize(rawPath)
            // 规整之后仍含 `..` ⇒ 绝对路径从 `/` 起算，含 `..` 只可能是
            // "规整没吃掉"的异常输入（例如路径里出现字面量 `..` 作为文件名的一部分，
            // 那是 `..x` 而不是 `..`；真正的 `..` 段会被 `normalize` 消掉）。
            if (path.contains("/../") || path.endsWith("/..")) {
                problems.add(Problem("根「$id」的 path 规整后仍含逃逸成分：$rawPath → $path"))
                continue
            }
            candidates.add(
                DocumentRoot(
                    id = id,
                    path = path,
                    title = attrs["title"]?.trim()?.takeIf { it.isNotEmpty() } ?: Paths.name(path),
                    summary = attrs["summary"]?.trim()?.takeIf { it.isNotEmpty() },
                    icon = attrs["icon"]?.trim()?.takeIf { it.isNotEmpty() },
                ),
            )
        }
        // 重复 id：保留**第一个**、丢弃后面的。
        // 重复 id 会让 documentId 撞车（两个根共用一个前缀 ⇒ 一个根下的文档能被
        // 解析成另一个根下的），而且系统那边 root_id 也必须是唯一的。
        val seen = HashSet<String>(candidates.size)
        val roots = ArrayList<DocumentRoot>(candidates.size)
        for (root in candidates) {
            if (!seen.add(root.id)) {
                problems.add(Problem("重复的根 id「${root.id}」，已丢弃后出现的那个"))
                continue
            }
            roots.add(root)
        }
        return ParseResult(roots, problems)
    }

    /** 根 id 的字符集：小写字母、数字、下划线。**不允许** `:`（它是 documentId 分隔符）。 */
    fun isValidRootId(id: String): Boolean =
        id.isNotEmpty() && id.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

    // ---------------------------------------------------------------- 文本解析

    /**
     * 把 XML 文本拆成一个个 `<root>` 的属性块（不含标签本身）。
     *
     * `<roots>` 也会被 `indexOf("<root")` 命中，所以必须校验标签名后面的字符：
     * 只有 `空白` / `>` 才算"这就是 root 标签"。
     */
    internal fun rootBlocks(xml: String): List<String> {
        val out = ArrayList<String>()
        var cursor = 0
        while (true) {
            val open = xml.indexOf("<root", cursor)
            if (open < 0) break
            val afterName = xml.getOrNull(open + 5)
            val isRootTag = afterName == null || afterName == '>' || afterName.isWhitespace()
            if (!isRootTag) {
                cursor = open + 5
                continue
            }
            val close = xml.indexOf('>', open)
            if (close < 0) break
            // 去掉自闭合的 `/` 与尾随空白，剩下的就是纯属性串。
            out.add(xml.substring(open + 5, close).trim().trimEnd('/').trim())
            cursor = close + 1
        }
        return out
    }

    /** 剥掉 `<!-- … -->`。未闭合的注释 ⇒ 从这里到末尾全部丢弃（安全的一侧）。 */
    internal fun stripComments(xml: String): String {
        if (!xml.contains("<!--")) return xml
        val sb = StringBuilder(xml.length)
        var cursor = 0
        while (cursor < xml.length) {
            val start = xml.indexOf("<!--", cursor)
            if (start < 0) {
                sb.append(xml, cursor, xml.length)
                break
            }
            sb.append(xml, cursor, start)
            val end = xml.indexOf("-->", start + 4)
            if (end < 0) break
            cursor = end + 3
        }
        return sb.toString()
    }

    /**
     * 读属性：`name="value"`（单双引号都认）。
     *
     * 值里的 `&quot;` / `&apos;` / `&amp;` / `&lt;` / `&gt;` / `&#…;` 做最小还原 ——
     * 标题里出现 `&amp;` 是常见写法，不还原会让界面显示成 `&amp;`。
     */
    internal fun attributes(block: String): Attributes {
        val out = LinkedHashMap<String, String>()
        var cursor = 0
        while (cursor < block.length) {
            while (cursor < block.length && block[cursor].isWhitespace()) cursor++
            val nameStart = cursor
            while (cursor < block.length && isAttributeNameChar(block[cursor])) cursor++
            if (cursor == nameStart) {
                cursor++
                continue
            }
            val name = block.substring(nameStart, cursor)
            while (cursor < block.length && block[cursor].isWhitespace()) cursor++
            if (cursor >= block.length || block[cursor] != '=') continue
            cursor++
            while (cursor < block.length && block[cursor].isWhitespace()) cursor++
            if (cursor >= block.length) break
            val quote = block[cursor]
            if (quote != '"' && quote != '\'') continue
            val valueStart = cursor + 1
            val valueEnd = block.indexOf(quote, valueStart).let { if (it < 0) block.length else it }
            out[name] = unescapeXml(block.substring(valueStart, valueEnd))
            cursor = valueEnd + 1
        }
        return out
    }

    private fun isAttributeNameChar(c: Char): Boolean =
        c.isLetterOrDigit() || c == '_' || c == '-' || c == ':' || c == '.'

    /** XML 实体的最小还原（5 个预定义实体 + 数字引用）。 */
    internal fun unescapeXml(raw: String): String {
        if (!raw.contains('&')) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            if (raw[i] != '&') {
                sb.append(raw[i])
                i++
                continue
            }
            val semi = raw.indexOf(';', i)
            if (semi < 0) {
                sb.append(raw[i])
                i++
                continue
            }
            val decoded = decodeEntity(raw.substring(i + 1, semi))
            if (decoded == null) {
                sb.append(raw[i])
                i++
            } else {
                sb.append(decoded)
                i = semi + 1
            }
        }
        return sb.toString()
    }

    private fun decodeEntity(entity: String): String? = when {
        entity == "amp" -> "&"
        entity == "lt" -> "<"
        entity == "gt" -> ">"
        entity == "quot" -> "\""
        entity == "apos" -> "'"
        entity.startsWith("#x") || entity.startsWith("#X") ->
            entity.drop(2).toIntOrNull(16)?.let { code -> safeCodePoint(code) }
        entity.startsWith("#") ->
            entity.drop(1).toIntOrNull()?.let { code -> safeCodePoint(code) }
        else -> null
    }

    /** `Character.toChars` 对非法码点会抛 —— 坏实体一律折成"不还原"。 */
    private fun safeCodePoint(code: Int): String? = try {
        if (code < 0 || code > Character.MAX_CODE_POINT) null else String(Character.toChars(code))
    } catch (_: IllegalArgumentException) {
        null
    }
}
