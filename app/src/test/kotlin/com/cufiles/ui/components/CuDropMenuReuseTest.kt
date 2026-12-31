package com.cufiles.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「松手面板复用同一份内容」的**源码级**守门（0.1.26 t15）。
 *
 * ## 为什么需要它
 *
 * 用户要求松手面板「与现有右上角悬窗**风格、动效一致**」，
 * 而"复用"如果只靠人说，**下一个人可能复制一份菜单项清单出来** ——
 * 那就回到了"两个相似的菜单"这个老问题（而它正是用户明确不要的）。
 *
 * **⇒ 所以这里断言源码本身**：`CuDropActionMenu` 必须调
 * `CuContextMenuContent` / `CuContextMenuFallbackPanel`，
 * **不得自己再写一份 `groups.forEachIndexed { … }` 那种渲染循环**。
 *
 * ## 为什么用源码扫描而不是行为测试
 *
 * 行为测试**测不出"复制了一份"** —— 复制出来的菜单在行为上完全等价
 * （分组、分隔线、危险色都对），**只有源码层面能看出"存在两份定义"**。
 *
 * ## ⚠️ 扫描必须剥注释
 *
 * 否则 `// 不许复制一份 groups.forEachIndexed` 这种注释会让判据误报。
 * （本轮已有多次"判据命中注释"的教训。）
 */
class CuDropMenuReuseTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String {
        val f = File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    /** 剥掉行注释与块注释（避免"注释里的反例"让判据误报）。 */
    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    @Test
    fun `the drop menu reuses the same context menu content`() {
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertTrue(
            "松手面板必须调 CuContextMenuContent（唯一一份内容定义）",
            src.contains("CuContextMenuContent("),
        )
    }

    @Test
    fun `the drop menu reuses the same fallback panel`() {
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertTrue(
            "松手面板必须复用 CuContextMenuFallbackPanel（退化路径也不能另写一份）",
            src.contains("CuContextMenuFallbackPanel("),
        )
    }

    @Test
    fun `the drop menu does not render its own group loop`() {
        // 如果有人复制了一份渲染循环，这里会红。
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertFalse(
            "松手面板不得自己写 groups.forEachIndexed 渲染循环（那会形成第二份内容定义）",
            src.contains("groups.forEachIndexed"),
        )
        assertFalse(
            "松手面板不得自己调 CuContextMenuDivider（分隔线由内容函数负责）",
            src.contains("CuContextMenuDivider("),
        )
    }

    @Test
    fun `the drop menu does not render its own rows`() {
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertFalse(
            "松手面板不得自己调 CuContextMenuRow（行由内容函数负责）",
            src.contains("CuContextMenuRow("),
        )
    }

    @Test
    fun `the drop menu reuses the glass container`() {
        // 「与现有右上角悬窗风格、动效一致」的落点：必须是同一个 CuGlassMorphPanel。
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertTrue("必须复用 CuGlassMorphPanel（容器与动效）", src.contains("CuGlassMorphPanel("))
        assertTrue("必须登记到 root 层（window 坐标只解释一次）", src.contains("CuGlassMenuRegistrar("))
    }

    @Test
    fun `the drop menu does not use the button trigger`() {
        // CuGlassMenuTrigger 为**固定按钮**设计（ButtonSize + 按压态 + onExpandedChange），
        // 而松手位置没有按钮 ⇒ 不得使用。
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertFalse(
            "松手位置没有按钮，不得用 CuGlassMenuTrigger",
            src.contains("CuGlassMenuTrigger("),
        )
    }

    @Test
    fun `the content function is shared by both menus`() {
        // 内容只有一份定义 ⇒ CuContextMenu.kt 里必须仍然只有一个 CuContextMenuContent。
        val ctx = stripComments(readSource("ui/components/CuContextMenu.kt"))
        val count = Regex("""\bfun CuContextMenuContent\(""").findAll(ctx).count()
        assertTrue(
            "CuContextMenuContent 必须只有一份定义（实际 $count 份）",
            count == 1,
        )
    }

    @Test
    fun `the shared members are internal not private`() {
        // 松手面板要复用 ⇒ 这两个不能是 private。
        // （0.1.26 t15 把它们从 private 放宽为 internal —— 只改可见性，逻辑未动。）
        val ctx = stripComments(readSource("ui/components/CuContextMenu.kt"))
        assertFalse(
            "CuContextMenuContent 不得是 private（松手面板要复用）",
            ctx.contains("private fun CuContextMenuContent("),
        )
        assertFalse(
            "CuContextMenuFallbackPanel 不得是 private",
            ctx.contains("private fun CuContextMenuFallbackPanel("),
        )
    }

    @Test
    fun `the drag preview cannot accept a thumbnail`() {
        // 「不给缩略图/不进内存」的**结构保证**：签名里不存在那个参数。
        val src = stripComments(readSource("ui/components/CuDragPreview.kt"))
        assertFalse(
            "预览不得有 thumbnail / ImageBitmap 形参（签名层面杜绝）",
            src.contains("thumbnail") || src.contains("ImageBitmap"),
        )
        assertFalse(
            "预览不得接收 FileEntry（接了就有人会想画缩略图）",
            src.contains("entry: FileEntry") || src.contains("entry: com.cufiles.data.FileEntry"),
        )
    }

    @Test
    fun `the syntax highlighter never executes content`() {
        // 「高亮只渲染，不执行文件内容」的**结构保证**：
        // Plain 语言在入口直接返回原串，不调用任何扫描器。
        val src = stripComments(readSource("ui/editor/CuSyntaxHighlight.kt"))
        assertTrue(
            "Plain 必须在入口短路返回",
            src.contains("if (language == SyntaxLanguage.Plain)"),
        )
        assertFalse(
            "高亮绝不得出现执行类调用（eval / exec / ScriptEngine / Runtime）",
            src.contains("eval(") || src.contains("exec(") ||
                src.contains("ScriptEngine") || src.contains("Runtime.getRuntime"),
        )
    }
}
