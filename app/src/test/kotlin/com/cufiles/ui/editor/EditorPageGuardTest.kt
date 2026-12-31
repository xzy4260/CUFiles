package com.cufiles.ui.editor

import com.cufiles.core.editor.EditorPhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 编辑器页面守门（0.1.27 t22）。
 *
 * ## 守什么
 *
 * 用户报的三个缺陷，每个都要有一条**会在回退时变红**的断言：
 *
 * | 缺陷 | 断言 |
 * |---|---|
 * | 「点正文没反应」 | `EditableBody` 必须是 `BasicTextField`、`onValueChange` 必须调 `acceptIme`、不得出现 `Text(` 伪装 |
 * | 「返回甚至回到桌面」 | `Route.Editor` 分支必须渲染 `EditorDestination`；后者必须且只能有一个 `BackHandler` 且调 `requestLeaveEditor()` |
 * | 「外观不属于 CUFiles」 | `ui/editor/` 新文件不得出现 `Color(0x` / `Color.White` / `Color.Black` |
 *
 * 外加两条队长裁决：
 * - `PARTIAL_PREVIEW` / `FAILED` ⇒ 保存禁用、离开对话框不给「保存」；
 * - 全仓 `ui/` KDoc 注释深度必须闭合（本轮三次 `core/editor/` + 双星 glob 挡全队）。
 */
class EditorPageGuardTest {

    // ── 纯逻辑：EditorLeave 决策 ─────────────────────────────────────────────

    @Test
    fun `no changes pops once regardless of phase`() {
        for (p in EditorPhase.entries) {
            assertEquals(
                "phase=$p 不脏时必须直接 Pop（只弹编辑页一次）",
                EditorLeave.Verdict.Pop,
                EditorLeave.decide(dirty = false, phase = p, saveStateConflict = false),
            )
        }
    }

    @Test
    fun `dirty and editable asks with save allowed`() {
        assertEquals(
            EditorLeave.Verdict.Ask(allowSave = true),
            EditorLeave.decide(dirty = true, phase = EditorPhase.EDITABLE, saveStateConflict = false),
        )
    }

    @Test
    fun `partial preview with changes asks but forbids save`() {
        // 用户原话：严禁允许用截断文本覆盖原文件 ⇒ 不能给「保存并返回」。
        val v = EditorLeave.decide(dirty = true, phase = EditorPhase.PARTIAL_PREVIEW, saveStateConflict = false)
        assertTrue(v is EditorLeave.Verdict.Ask)
        assertFalse((v as EditorLeave.Verdict.Ask).allowSave)
    }

    @Test
    fun `failed open with user input asks but forbids save`() {
        // 队长裁决：打开失败 + 有输入 ⇒ 保存必然失败，给保存按钮是骗用户。
        val v = EditorLeave.decide(dirty = true, phase = EditorPhase.FAILED, saveStateConflict = false)
        assertTrue(v is EditorLeave.Verdict.Ask)
        assertFalse((v as EditorLeave.Verdict.Ask).allowSave)
    }

    @Test
    fun `conflict always wins over everything else`() {
        for (dirty in listOf(true, false)) {
            assertEquals(
                EditorLeave.Verdict.Conflict,
                EditorLeave.decide(dirty = dirty, phase = EditorPhase.EDITABLE, saveStateConflict = true),
            )
        }
    }

    @Test
    fun `save-and-leave stays on page when still dirty`() {
        assertEquals(EditorLeave.Verdict.Ask(allowSave = true), EditorLeave.afterSaveAndLeave(stillDirty = true, conflict = false))
        assertEquals(EditorLeave.Verdict.Pop, EditorLeave.afterSaveAndLeave(stillDirty = false, conflict = false))
        assertEquals(EditorLeave.Verdict.Conflict, EditorLeave.afterSaveAndLeave(stillDirty = true, conflict = true))
    }

    // ── 纯逻辑：行列 / 查找 ──────────────────────────────────────────────────

    @Test
    fun `line column is one-based and handles CRLF`() {
        assertEquals(1 to 1, EditorTextMath.lineColumnOf("abc", 0))
        assertEquals(1 to 4, EditorTextMath.lineColumnOf("abc", 3))
        assertEquals(2 to 1, EditorTextMath.lineColumnOf("a\r\nb", 3))
        assertEquals(3 to 2, EditorTextMath.lineColumnOf("a\nbb\ncc", 6))
        // 越界夹住，不抛
        assertEquals(1 to 1, EditorTextMath.lineColumnOf("abc", -5))
        assertEquals(1 to 4, EditorTextMath.lineColumnOf("abc", 99))
    }

    @Test
    fun `find all reports no match as empty so the page can give feedback`() {
        assertTrue(EditorFind.findAll("hello", "", ignoreCase = false).isEmpty())
        assertTrue(EditorFind.findAll("hello", "zzz", ignoreCase = false).isEmpty())
        assertEquals(2, EditorFind.findAll("abab", "ab", ignoreCase = false).size)
        assertEquals(2, EditorFind.findAll("aXbXc", "x", ignoreCase = true).size)
        assertTrue(EditorFind.findAll("aXbXc", "x", ignoreCase = false).isEmpty())
    }

    @Test
    fun `replace all returns count and zero-match is a no-op`() {
        assertEquals("a-b-c" to 2, EditorFind.replaceAll("a b c", EditorFind.findAll("a b c", " ", false), "-"))
        assertEquals("a b c" to 0, EditorFind.replaceAll("a b c", EditorFind.findAll("a b c", "zzz", false), "-"))
    }

    @Test
    fun `find panel state raises no-match flag exactly when query has no hits`() {
        val s = EditorFindPanelState(query = "zz")
        s.update("hello world", androidx.compose.ui.text.TextRange(0))
        assertTrue(s.noMatchFeedback)
        assertEquals("无匹配", s.counterText())
        s.acknowledgeNoMatch()
        assertFalse(s.noMatchFeedback)

        s.editQuery("o")
        s.update("hello world", androidx.compose.ui.text.TextRange(0))
        assertFalse(s.noMatchFeedback)
        assertEquals("1 / 2", s.counterText())
    }

    // ── 源码守门：EditableBody 是 BasicTextField ───────────────────────────────

    @Test
    fun `EditableBody is a real BasicTextField wired to the buffer`() {
        val src = read("com/cufiles/ui/editor/EditableBody.kt")
        assertTrue("EditableBody 必须调用 BasicTextField(", src.contains("BasicTextField("))
        assertTrue("value 必须是 buffer.value（唯一数据源）", src.contains("value = buffer.value"))
        assertTrue("onValueChange 必须写回 buffer.acceptIme", src.contains("buffer.acceptIme("))
        assertTrue("染色必须用 OffsetMapping.Identity", src.contains("OffsetMapping.Identity"))
        assertFalse(
            "EditableBody 不得用 Text( 伪装编辑器",
            Regex("""(?<![\w.])Text\(""").containsMatchIn(src),
        )
        assertFalse(
            "EditableBody 不得在输入面上叠 Box 截获点击",
            Regex("""\bBox\(""").containsMatchIn(src),
        )
    }

    // ── 源码守门：返回入口 ───────────────────────────────────────────────────

    @Test
    fun `Route_Editor renders EditorDestination`() {
        val nav = readSanitized("com/cufiles/ui/AppNavHost.kt")
        val block = routeBranch(nav, "Route.Editor -> {")
        assertTrue("Route.Editor 分支必须渲染 EditorDestination(", block.contains("EditorDestination("))
        assertFalse("旧只读 EditorLayout 不得再被引用", nav.contains("EditorLayout("))
        assertFalse("编辑页不得调 finish()", block.contains("finish()"))
        assertTrue("离开编辑页只允许 popOnce()", block.contains("onPop = { popOnce() }"))
        // `resetTo` 只允许出现在「会话丢失」的兜底里（进程被杀后恢复到 Editor 路由、无文档可画），
        // 且目标必须是 Route.Browser —— 绝不能是 Welcome/桌面。
        val resets = Regex("""resetTo\(stack,\s*Route\.(\w+)\)""").findAll(block).toList()
        assertTrue(
            "resetTo 只允许在 editorDraft == null 的兜底里，实际出现 ${resets.size} 次且不在兜底里",
            resets.all { it.groupValues[1] == "Browser" },
        )
        assertTrue(
            "有文档时（else 分支）不得 resetTo —— 那会把浏览器一起清掉",
            block.substring(block.indexOf("EditorDestination(")).let { rest -> !rest.contains("resetTo(") },
        )
    }

    @Test
    fun `EditorDestination owns exactly one BackHandler and it routes through requestLeaveEditor`() {
        val src = readSanitized("com/cufiles/ui/editor/EditorDestination.kt")
        val handlers = Regex("""BackHandler\(""").findAll(src).count()
        assertEquals(
            "EditorDestination 必须有且只有一个 BackHandler（多个会同时弹掉编辑页和浏览器）",
            1,
            handlers,
        )
        val h = Regex("""BackHandler\([^)]*\)\s*\{\s*([a-zA-Z_]+)\(\)""").find(src)
        assertNotNull("BackHandler 的 body 必须是 `requestLeaveEditor()`", h)
        assertEquals("requestLeaveEditor", h!!.groupValues[1])
        assertFalse("编辑页不得调 Activity.finish()", src.contains(".finish()"))
    }

    /**
     * t34（验收阻断 N4）：顶栏返回按钮必须跳过「收键盘」那一步，系统返回键必须保留它。
     *
     * ## 守什么
     *
     * 实测：顶栏 tap ×3 无反应，KEYCODE_BACK 好使。根因是编辑器一打开正文就聚焦，
     * 顶栏按钮也走了「键盘开着 ⇒ 第一次只收键盘」。⇒ 顶栏 `onBack` 必须传 `fromButton = true`；
     * `BackHandler`（系统键）**不得**传，否则系统返回会跳过收键盘直接离页（违反「按一次返回只做一件事」）。
     *
     * 反例：把任一 `onBack` 的 `fromButton = true` 删掉 ⇒ 本测试红；给 `BackHandler` 加上 ⇒ 本测试红。
     */
    /**
     * t35（验收阻断 N6）：dirty 时返回对话框「登记了但从未画出来」。
     *
     * ## 根因不是状态，是**宿主**
     *
     * miuix `OverlayDialog`（`CuDialog` 底层）只往 `MiuixPopupUtils` 全局登记表写记录，
     * 由祖先里的 `MiuixPopupHost()` 真正绘制。编辑器路由此前**一个宿主都没有** ⇒
     * `show = true` 照常调用、照常返回、屏幕上什么都不出现。四个对话框全部静默失效。
     *
     * ⇒ 本测试两半缺一不可：
     *   1. 渲染半：`page.leavePrompt?.let { EditorLeaveDialog(…) }` 必须存在（队长原要求）；
     *   2. 宿主半：`EditorDestination` 必须恰好有一个 `MiuixPopupHost()`，且它在 `Box` 里
     *      与对话框**同级**（不是包在 EditorScreen 内部 —— 对话框在 EditorScreen 之外登记）。
     *
     * 反例：删掉渲染 ⇒ 红；删掉 `MiuixPopupHost()` ⇒ 红（这一条正是真实缺陷的形状）。
     */
    @Test
    fun `dirty leave dialog is rendered AND a popup host exists to draw it`() {
        val src = readSanitized("com/cufiles/ui/editor/EditorDestination.kt")

        // 1. 渲染半：dirty ⇒ Ask ⇒ p.leavePrompt 被赋值，且读它来渲染 EditorLeaveDialog。
        assertTrue("决策必须把 Ask 写进 p.leavePrompt", src.contains("is EditorLeave.Verdict.Ask -> p.leavePrompt = v"))
        assertTrue(
            "必须读 page.leavePrompt 来渲染 EditorLeaveDialog（否则 dirty 时被困在编辑器）",
            Regex("""page\.leavePrompt\?\.let\s*\{[^}]*EditorLeaveDialog\(""").containsMatchIn(src),
        )

        // 2. 宿主半：恰好一个 MiuixPopupHost()，且它晚于 EditorScreen 的调用（同级、不是内部）。
        val hosts = Regex("""MiuixPopupHost\(\)""").findAll(src).count()
        assertEquals(
            "EditorDestination 必须恰好托管一个 MiuixPopupHost()（0 = 对话框全部静默失效；>1 = 重复绘制）",
            1,
            hosts,
        )
        val screenAt = src.indexOf("EditorScreen(")
        val hostAt = src.indexOf("MiuixPopupHost()")
        assertTrue("找不到 EditorScreen( 调用", screenAt >= 0)
        assertTrue("MiuixPopupHost() 必须在 EditorScreen( 之后（与对话框同级，而不是在页面内部）", hostAt > screenAt)

        // 纯函数半：dirty=true + EDITABLE + 无冲突 ⇒ Ask（这是整条链的前提）。
        val v = EditorLeave.decide(dirty = true, phase = EditorPhase.EDITABLE, saveStateConflict = false)
        assertTrue(v is EditorLeave.Verdict.Ask)
    }

    @Test
    fun `unknown type asks the user instead of opening externally`() {
        val src = readSanitized("com/cufiles/ui/browser/BrowserScreen.kt")
        assertTrue(src.contains("onOpenUnknown = { entry -> showTargets(entry) }"))
        assertTrue(src.contains("FileActionSheet(request)"))
        assertTrue(src.contains("BuiltIn.TEXT -> openInEditor(entry, knownHead = null)"))
        assertFalse(src.contains("BuiltIn.TEXT -> state.openEntry("))
        // openInEditor 本身必须存在且不含 route( 调用。
        val fn = Regex("""fun openInEditor\([^)]*\)\s*\{""").find(src)
        assertNotNull("openInEditor(entry, knownHead) 必须存在", fn)
        val fnBody = src.substring(fn!!.range.last + 1, src.indexOf("\n    }\n", fn.range.last))
        assertFalse("openInEditor 内部不得调用 route()", fnBody.contains("route("))
    }

    @Test
    fun `a focused cursor after IME dismissal never consumes another back`() {
        val src = readSanitized("com/cufiles/ui/editor/EditorDestination.kt")
        val decision = src.substringAfter("fun requestLeaveEditor()").substringBefore("BackHandler(")
        assertFalse(decision.contains("bodyFocused"))
        assertFalse(Regex("""clearFocus\([^)]*\)[;\s]*return""").containsMatchIn(decision))
        assertTrue(decision.contains("EditorLeave.decide("))
        assertTrue(src.contains("onBack = { requestLeaveEditor() }"))
    }

    @Test
    fun `BrowserScreen does not register a second handler for the editor route`() {
        // 浏览器的 BackHandler 只属于 Route.Browser 子树；这里只确认它没有被搬进 Editor 分支。
        val nav = readSanitized("com/cufiles/ui/AppNavHost.kt")
        val block = routeBranch(nav, "Route.Editor -> {")
        assertFalse("AppNavHost 的 Editor 分支不得自己再写 BackHandler（归 EditorDestination）", block.contains("BackHandler("))
    }

    // ── 源码守门：PARTIAL_PREVIEW 禁保存 ─────────────────────────────────────

    @Test
    fun `save is disabled in partial preview and failed phases`() {
        assertFalse(EditorLeave.saveAllowedIn(EditorPhase.PARTIAL_PREVIEW))
        assertFalse(EditorLeave.saveAllowedIn(EditorPhase.FAILED))
        assertTrue(EditorLeave.saveAllowedIn(EditorPhase.EDITABLE))
        val src = readSanitized("com/cufiles/ui/editor/EditorDestination.kt")
        assertTrue(
            "页面必须用 EditorLeave.saveAllowedIn 决定保存可用性（不能自己写一套）",
            src.contains("EditorLeave.saveAllowedIn(state.phase)"),
        )
    }

    // ── 源码守门：ui/ 不硬编码颜色 ──────────────────────────────────────────

    @Test
    fun `new editor files do not hardcode colors`() {
        for (f in listOf("EditorScreen.kt", "EditableBody.kt", "EditorDestination.kt", "FindReplacePanel.kt")) {
            val src = read("com/cufiles/ui/editor/$f")
            assertFalse("$f 不得 Color(0x", src.contains("Color(0x"))
            assertFalse("$f 不得 Color.White", src.contains("Color.White"))
            assertFalse("$f 不得 Color.Black", src.contains("Color.Black"))
        }
    }

    // ── 源码守门：KDoc 注释深度必须闭合（本轮三次 glob 事故）────────────────

    @Test
    fun `every kotlin source has balanced block comments`() {
        val root = File(mainSourceRoot(), "com/cufiles")
        assertTrue("找不到源码根：${root.absolutePath}", root.isDirectory)
        val files = root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("源码扫描为空？", files.size > 100)
        val bad = files.mapNotNull { f ->
            val depth = commentDepth(f.readText())
            if (depth != 0) "${f.relativeTo(File(mainSourceRoot()))} (final depth = $depth)" else null
        }
        assertTrue(
            buildString {
                appendLine("以下文件块注释未闭合（通常是 KDoc 里写了 `dir/**` 这样的 glob，`/*` 多开一层）：")
                bad.forEach { appendLine("  · $it") }
                appendLine("修法：写成 `dir/` 或 `dir/ *`。")
            },
            bad.isEmpty(),
        )
    }

    @Test
    fun `comment depth detector catches a glob inside a comment`() {
        assertEquals(1, commentDepth("/** see `core/editor/**` */\nfun x() {}"))
        assertEquals(0, commentDepth("/** see `core/editor/` */\nfun x() {}"))
        assertEquals(0, commentDepth("val s = \"/* not a comment */\"\n"))
        // 回归：块注释里的 URL 不能被当成行注释（第一版误报过 4 个无辜文件）。
        assertEquals(
            0,
            commentDepth("/** `https://endpoint/bucket/key` —— path-style。 */\nval x = 1\n"),
        )
        assertEquals(0, commentDepth("/** `ftp://user@host` 连上的那条 */\nfun f() {}"))
        // Kotlin 嵌套块注释按语义算嵌套。
        assertEquals(0, commentDepth("/* outer /* inner */ still outer */\n"))
        assertEquals(1, commentDepth("/* outer /* inner */\n"))
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    /** 从 `marker` 处开始，按花括号配对取出整个分支（源码已剥离注释/字符串，计数不受干扰）。 */
    private fun routeBranch(sanitized: String, marker: String): String {
        val i = sanitized.indexOf(marker)
        assertTrue("AppNavHost 找不到 `$marker`", i >= 0)
        val open = sanitized.indexOf('{', i)
        assertTrue("`$marker` 后没有 `{`", open > 0)
        var depth = 0
        for (j in open until sanitized.length) {
            when (sanitized[j]) {
                '{' -> depth += 1
                '}' -> { depth -= 1; if (depth == 0) return sanitized.substring(i, j + 1) }
            }
        }
        error("`$marker` 分支花括号不配对")
    }

    private fun mainSourceRoot(): String {
        var d = File(System.getProperty("user.dir") ?: ".")
        repeat(6) {
            val c = File(d, "app/src/main/kotlin")
            if (c.isDirectory) return c.absolutePath
            d = d.parentFile ?: d
        }
        error("找不到 app/src/main/kotlin")
    }

    private fun read(relative: String): String = File(mainSourceRoot(), relative).readText()

    /** 剥掉注释与字符串字面量（抹成空格，保持行号），供源码级断言。 */
    private fun readSanitized(relative: String): String {
        val raw = read(relative)
        val sb = StringBuilder(raw.length)
        var i = 0
        var inStr = false
        var inLine = false
        var inBlock = false
        while (i < raw.length) {
            val c = raw[i]
            val n = raw.getOrNull(i + 1)
            when {
                inLine -> { if (c == '\n') { inLine = false; sb.append(c) } else sb.append(' ') }
                inBlock -> {
                    if (c == '*' && n == '/') { inBlock = false; sb.append("  "); i += 2; continue }
                    sb.append(if (c == '\n') '\n' else ' ')
                }
                inStr -> {
                    if (c == '\\') { sb.append("  "); i += 2; continue }
                    if (c == '"') inStr = false
                    sb.append(' ')
                }
                c == '/' && n == '/' -> { inLine = true; sb.append("  "); i += 2; continue }
                c == '/' && n == '*' -> { inBlock = true; sb.append("  "); i += 2; continue }
                c == '"' -> { inStr = true; sb.append(' ') }
                else -> sb.append(c)
            }
            i += 1
        }
        return sb.toString()
    }

    /**
     * 逐字符扫描块注释深度（**不是**逐行 `count`）。
     *
     * ## 为什么不能用逐行 count
     *
     * 第一版按行处理：先去掉行注释，再数块注释的起始符与结束符个数。
     * 结果把「写在块注释里的 URL」（双斜杠在块注释**内部**）当成了行注释，
     * 把同一行后面的块注释结束符一起删掉 ⇒ 4 个无辜文件被判"未闭合"。
     *
     * ⇒ 正确做法是单趟状态机：块注释内的双斜杠**不是**行注释；字符串里的起始符也不是注释。
     * Kotlin 的嵌套块注释在这里**按 Kotlin 语义算嵌套**：
     * 起始符在块注释内部会 +1，结束符会 -1。
     * （本注释刻意不写字面的起始/结束符 —— 写了就会把这段 KDoc 自己提前闭合。）
     */
    private fun commentDepth(source: String): Int {
        var depth = 0
        var i = 0
        var inStr = false
        var inLine = false
        val n = source.length
        while (i < n) {
            val c = source[i]
            val next = if (i + 1 < n) source[i + 1] else '\u0000'
            when {
                inLine -> if (c == '\n') inLine = false
                inStr -> when {
                    c == '\\' -> i += 1
                    c == '"' -> inStr = false
                }
                depth > 0 -> when {
                    c == '/' && next == '*' -> { depth += 1; i += 1 }
                    c == '*' && next == '/' -> { depth -= 1; i += 1 }
                }
                c == '/' && next == '/' -> { inLine = true; i += 1 }
                c == '/' && next == '*' -> { depth += 1; i += 1 }
                c == '"' -> inStr = true
            }
            i += 1
        }
        return depth
    }
}
