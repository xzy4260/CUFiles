package com.cufiles.ui.editor

import com.cufiles.theme.CuSyntaxColors
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * 「缓存重建判据」的测试（0.1.26 t15）—— **纯 JVM**。
 *
 * ## 为什么这个文件存在
 *
 * 「输入中文不打断输入法组合态」要求 **text 不变时不重建**。
 * 而 `rememberHighlightedText` 是 `@Composable`，**纯 JVM 单测跑不了**
 * （工程没有 `compose.ui.test` / robolectric / androidTest）。
 *
 * **⇒ 把判据抽成纯函数 [shouldRehighlight]，就能单测。**
 *
 * ## ⚠️ 但这带来一个更危险的风险：**两套判据漂移**
 *
 * 如果 `rememberHighlightedText` 的 `remember(...)` **key 集合**与
 * [shouldRehighlight] 的**入参集合**不是同一组，
 * 那么**单测绿着守一个空壳** —— 而这正是本轮最贵的教训：
 *
 * | 案例 | 形态 |
 * |---|---|
 * | `capabilityOf` 本地/远端两套 | 判据漂移 |
 * | `retryOpen` 三者靠 `takeIf` 对齐 | 巧合式正确 |
 * | ③ 切栏的区分度 | 测的与用的不是同一个 |
 *
 * **⇒ 所以本文件有一条"源码断言"：两者的参数集合必须相同。**
 */
class CuSyntaxRehighlightTest {

    private val colorsA = CuSyntaxColors(
        keyword = Color(0xFF8E24AA),
        string = Color(0xFF2E7D32),
        number = Color(0xFF8A5A00),
        comment = Color(0xFF7F8288),
        typeName = Color(0xFF01579B),
        functionName = Color(0xFF1565C0),
        annotation = Color(0xFF8D4A00),
        plain = Color(0xFF0F0F0F),
    )

    // 与 colorsA 只有一个成员不同（模拟"切了主题"）
    private val colorsB = colorsA.copy(keyword = Color(0xFFC678DD))

    @Test fun `additional languages color representative documents without changing content`() {
        val samples = mapOf(
            "main.py" to "def main():\n    return '你好' # sample",
            "main.c" to "#include <stdio.h>\nint main() { return 0; }",
            "view.HPP" to "namespace ui { class View {}; }",
            "view.cs" to "public class Page { int count = 2; }",
            "main.go" to "package main\nfunc greet() { println(1) }",
            "lib.rs" to "pub fn greet() { println!(\"Hello\"); }",
            "App.swift" to "let label = \"选择器\"",
            "app.dart" to "final value = 42;",
            "page.php" to "<?php echo \$name; ?>",
            "demo.rb" to "def greet\n  puts 'Hi'\nend",
            "init.lua" to "local answer = 42 -- value",
            "build.gradle" to "plugins { id 'android' }",
            "query.sql" to "sElEcT id FROM files WHERE size > 42;",
            "style.css" to ".title { color: #3482ff; }",
            "build.prop" to "ro.product.model=CUFiles\n# test",
            "Cargo.toml" to "[package]\nname = \"demo\"",
            "data.csv" to "name,size\nnotes,22",
            "data.tsv" to "name\tsize\nnotes\t22",
            "system.log" to "12:05:49 INFO Ready",
            "delta.diff" to "@@ -1 +1 @@\n-old\n+new",
            "Main.smali" to ".method public run()V\n    const/4 v0, 0x1",
            "file.proto" to "message File { string name = 1; }",
            "test.gql" to "query Items { rows(limit: 3) }",
            "Dockerfile.dev" to "FROM alpine\nRUN echo hello",
            "show.ps1" to "Write-Host \$value # sample",
        )
        for ((filename, text) in samples) {
            val lang = SyntaxLanguage.fromFileName(filename)
            val styled = highlightSyntax(text, lang, colorsA)
            assertEquals(filename, text, styled.text)
            assertTrue(filename, styled.spanStyles.map { it.item.color }.distinct().size >= 2)
            assertTrue(filename, styled.spanStyles.all { it.start >= 0 && it.end in it.start + 1..text.length })
        }
        assertEquals(SyntaxLanguage.Config, SyntaxLanguage.fromFileName("/sdcard/project/.env.local"))
        assertEquals(SyntaxLanguage.Plain, SyntaxLanguage.fromFileName("unknown.zzzz"))
    }

    @Test fun `quoted code cannot turn into comments and SQL keywords ignore case`() {
        val py = "@route\ndef read():\n    return '''# key\n# not comment''' # end"
        val tokens = scannerFor(SyntaxLanguage.Python).scan(py)
        assertEquals(listOf("# end"), tokens.filter { it.kind == TokenKind.Comment }.map { py.substring(it.start, it.end) })
        assertEquals("read", tokens.first { it.kind == TokenKind.FunctionName }.let { py.substring(it.start, it.end) })
        val sql = "sElEcT '--data', 12 FROM t -- tail"
        val query = scannerFor(SyntaxLanguage.Sql).scan(sql)
        assertEquals(listOf("sElEcT", "FROM"), query.filter { it.kind == TokenKind.Keyword }.map { sql.substring(it.start,it.end) })
        assertEquals(1, query.count { it.kind == TokenKind.Comment })
    }

    @Test fun `csv preserves quoted commas escaped quotes and embedded line breaks`() {
        val csv = "name,notes\nA,\"first,\"\"second\"\"\nthird\"\nB,3"
        val tokens = scannerFor(SyntaxLanguage.Csv).scan(csv)
        assertEquals(6, tokens.size)
        assertEquals("\"first,\"\"second\"\"\nthird\"", tokens[3].let { csv.substring(it.start, it.end) })
        assertEquals(TokenKind.Number, tokens.last().kind)
    }

    @Test(timeout = 3000) fun `multiline JavaScript backticks always advance including unclosed strings`() {
        val s = "const title = `a\nb\nc`;\nlet pending = `more\n"
        val tokens = scannerFor(SyntaxLanguage.JavaScript).scan(s)
        assertEquals(listOf("`a\nb\nc`", "`more\n"), tokens.filter { it.kind == TokenKind.Str }.map { s.substring(it.start, it.end) })
    }

    @Test fun `XML values may contain closing angle brackets and JSON5 supports comments and literals`() {
        val xml = "<a cond=\"x > 0\" name='ok'/>"
        val tokens = scannerFor(SyntaxLanguage.Xml).scan(xml)
        assertEquals(listOf("cond", "name"), tokens.filter { it.kind==TokenKind.Annotation }.map { xml.substring(it.start, it.end) })
        assertEquals(listOf("\"x > 0\"", "'ok'"), tokens.filter { it.kind==TokenKind.Str }.map { xml.substring(it.start, it.end) })
        val js = "{key: true, // text\n 'value': null}"
        val json = scannerFor(SyntaxLanguage.fromFileName("test.json5")).scan(js)
        assertEquals(2, json.count { it.kind == TokenKind.Keyword })
        assertEquals(2, json.count { it.kind == TokenKind.Annotation })
        assertEquals(1, json.count { it.kind == TokenKind.Comment })
    }

    @Test(timeout = 6000) fun `partial input in every syntax mode keeps valid offsets`() {
        val text = "\n#----:;= [\n? \"abc\\\n `+1-<t attr='😀'>\n // /* --- */ \n\$var=0\t\\\"${'\''}"
        for (mode in SyntaxLanguage.entries) {
            for (i in text.indices) {
                val part = text.take(i)
                val tokens = scannerFor(mode).scan(part)
                assertTrue("$mode at $i", tokens.all { it.start in 0..it.end && it.end <= i })
            }
        }
    }

    // ── 核心判据 ──────────────────────────────────────────────────────────

    @Test
    fun `identical inputs must not rehighlight`() {
        // 这是"不打断输入法"的前提：文本/语言/配色都没变 ⇒ 不重建。
        assertFalse(
            shouldRehighlight(
                oldText = "val x = 1",
                newText = "val x = 1",
                oldLanguage = SyntaxLanguage.Kotlin,
                newLanguage = SyntaxLanguage.Kotlin,
                oldColors = colorsA,
                newColors = colorsA,
            ),
        )
    }

    @Test
    fun `changed text must rehighlight`() {
        // ⚠️ 这一条防的是"缓存永远不更新"那种实现 ——
        // 它**不会打断输入法**，但**高亮永远停在第一版**。
        assertTrue(
            shouldRehighlight(
                oldText = "val x = 1",
                newText = "val x = 2",
                oldLanguage = SyntaxLanguage.Kotlin,
                newLanguage = SyntaxLanguage.Kotlin,
                oldColors = colorsA,
                newColors = colorsA,
            ),
        )
    }

    @Test
    fun `changed language must rehighlight`() {
        assertTrue(
            shouldRehighlight(
                oldText = "same",
                newText = "same",
                oldLanguage = SyntaxLanguage.Plain,
                newLanguage = SyntaxLanguage.Kotlin,
                oldColors = colorsA,
                newColors = colorsA,
            ),
        )
    }

    @Test
    fun `changed colors must rehighlight`() {
        // ⚠️ 切换主题（浅色 ⇄ 纯黑）后高亮**必须跟着变色**。
        // 若 `colors` 不进 key ⇒ "文本没变、配色停在旧主题"是下一个缺陷。
        assertTrue(
            shouldRehighlight(
                oldText = "same",
                newText = "same",
                oldLanguage = SyntaxLanguage.Kotlin,
                newLanguage = SyntaxLanguage.Kotlin,
                oldColors = colorsA,
                newColors = colorsB,
            ),
        )
    }

    @Test
    fun `empty text change is still a change`() {
        // "" → "a" 必须重建（否则空文件打开后高亮永远空）。
        assertTrue(
            shouldRehighlight(
                oldText = "",
                newText = "a",
                oldLanguage = SyntaxLanguage.Kotlin,
                newLanguage = SyntaxLanguage.Kotlin,
                oldColors = colorsA,
                newColors = colorsA,
            ),
        )
    }

    @Test
    fun `typing one character triggers rehighlight`() {
        // 中文输入法组合态下的典型情况：拼音字母逐个进文本。
        assertTrue(
            shouldRehighlight(
                oldText = "zhong",
                newText = "zhongw",
                oldLanguage = SyntaxLanguage.Plain,
                newLanguage = SyntaxLanguage.Plain,
                oldColors = colorsA,
                newColors = colorsA,
            ),
        )
    }

    // ── ⚠️ 源码断言：两套判据的参数集合必须相同 ──────────────────────────

    @Test
    fun `the remember keys and the rebuild predicate agree`() {
        // ⚠️ 判据锚在**签名维度**，不锚在**表达式写法**。
        //
        // 第一版扫的是"表达式里必须出现 `text` 字面量"，**当天就被自己拦下** ——
        // 因为实现写的是 `oldText != newText`（变量名带 old/new 前缀，没有裸 `text`）。
        //
        // **⇒ 教训：判据不要建在易变的东西上。**
        // 实现细节（变量名、表达式写法）会变，而**签名维度集合不会变**。
        //
        // 这里改成：扫 `remember(...)` 的 key **个数与名称**，
        // 对比 `shouldRehighlight` 的**成对形参**（oldX / newX）。
        val src = readSource()

        val rememberKeys = Regex("""remember\(([^)]*)\)""").find(src)
            ?.groupValues?.get(1)
            ?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: error("找不到 remember(...) 调用")

        assertTrue(
            "remember 的 key 必须是 text / language / colors 三个（实际：$rememberKeys）",
            rememberKeys == listOf("text", "language", "colors"),
        )

        // shouldRehighlight 的形参：每个维度必须**成对**（oldX 与 newX）。
        val params = Regex("""internal fun shouldRehighlight\((.*?)\): Boolean""",
            RegexOption.DOT_MATCHES_ALL).find(src)?.groupValues?.get(1)
            ?: error("找不到 shouldRehighlight 的签名")

        rememberKeys.forEach { key ->
            val cap = key.replaceFirstChar { it.uppercase() }
            assertTrue(
                "shouldRehighlight 必须有 old$cap 与 new$cap 一对形参（维度：$key）",
                params.contains("old$cap") && params.contains("new$cap"),
            )
        }

        // 形参对数必须正好等于 remember 的 key 个数（防止"加了维度忘了加 key"）。
        val oldCount = Regex("""\bold[A-Z]""").findAll(params).count()
        assertTrue(
            "shouldRehighlight 的维度数（$oldCount）必须等于 remember 的 key 数（${rememberKeys.size}）",
            oldCount == rememberKeys.size,
        )
    }

    @Test
    fun `the predicate compares all three dimensions`() {
        // 判据同样锚在**比较次数**而非表达式写法：
        // `shouldRehighlight` 必须正好比较 3 次（三个维度各一次）。
        //
        // ⚠️ 数字 `3` 是**硬编码**的 —— 将来加第 4 个维度时这条会红，
        // **而那正是提醒**（防止"加了维度忘了加进 remember 的 key"）。
        val src = readSource()
        val expr = Regex("""internal fun shouldRehighlight\(.*?\): Boolean = (.*?)\n\n""",
            RegexOption.DOT_MATCHES_ALL).find(src)?.groupValues?.get(1)
            ?: error("找不到 shouldRehighlight 的表达式")
        val neqCount = Regex("""!=""").findAll(expr).count()
        assertTrue("必须正好比较三个维度（实际 $neqCount 个 !=）", neqCount == 3)
    }

    @Test
    fun `the composable still calls the pure highlighter`() {
        // `rememberHighlightedText` 内部必须调 `highlightSyntax`（不得自己实现一份）。
        val src = readSource()
        val body = Regex("""fun rememberHighlightedText\(.*?\): AnnotatedString = (.*?)\n\}""",
            RegexOption.DOT_MATCHES_ALL).find(src)?.groupValues?.get(1)
            ?: error("找不到 rememberHighlightedText 的实现")
        assertTrue("必须调 highlightSyntax", body.contains("highlightSyntax("))
    }

    // ── 工具 ─────────────────────────────────────────────────────────────

    private fun readSource(): String {
        val root = File("..").takeIf { File(it, "app/src/main").exists() } ?: File(".")
        val f = File(root, "app/src/main/kotlin/com/cufiles/ui/editor/CuSyntaxHighlight.kt")
        assertTrue("源码不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }
}
