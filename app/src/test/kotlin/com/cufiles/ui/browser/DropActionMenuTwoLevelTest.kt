package com.cufiles.ui.browser

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **松手面板「两级目标」**的守门（0.1.31 t52）。
 *
 * ## 用户原话
 *
 * > 「支持拖拽到另一栏的文件夹上时先显示移动/复制到文件夹名里，
 * >  下面再显示移动/复制到此窗口（这个就是当前窗口所在目录）」
 *
 * ## 判据映射
 *
 * ```
 * ① 拖到文件夹行 ⇒ 面板 4 项（前两项「复制/移动到「folder1」」）  ← 本条守
 * ② 拖到空白区   ⇒ 面板 2 项（不退化）                          ← 本条守
 * ⑤ 拖到文件行   ⇒ 2 项                                        ← DragDownPointTest 守（行为级）
 * ③④ 真的复制/移动进哪                    ← 必须实机（accept-028）
 * ```
 *
 * ## 为什么用源码扫描
 *
 * 面板项数在 Compose 运行时才成型，纯 JVM 测不到（本项目无 compose-ui-test）。
 * ⇒ 断言「`folderLabel != null` 时构造**两个** `CuContextMenuGroup`，且**文件夹组在前**」
 *   —— 这正是"4 项 vs 2 项"的**充要前提**。
 */
class DropActionMenuTwoLevelTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String {
        val f = File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    /** 剥注释（保留换行，避免位置漂移被误读）。 */
    private fun stripComments(src: String): String {
        val out = StringBuilder(src.length)
        var i = 0
        while (i < src.length) {
            val c = src[i]
            val n = if (i + 1 < src.length) src[i + 1] else '\u0000'
            when {
                c == '/' && n == '/' -> {
                    while (i < src.length && src[i] != '\n') { out.append(' '); i++ }
                }
                c == '/' && n == '*' -> {
                    while (i < src.length && !(src[i] == '*' && i + 1 < src.length && src[i + 1] == '/')) {
                        out.append(if (src[i] == '\n') '\n' else ' '); i++
                    }
                    repeat(2) { if (i < src.length) { out.append(' '); i++ } }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    /**
     * **`CuDropActionMenu` 有 `folderLabel: String?` 且非 null 时构造两组（文件夹组在前）。**
     */
    @Test
    fun `the drop menu renders a folder group above the current dir group`() {
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))

        assertTrue(
            "`CuDropActionMenu` 必须新增 `folderLabel: String?` 参数（null = 空白区 ⇒ 2 项）。",
            Regex("""folderLabel\s*:\s*String\?""").containsMatchIn(src),
        )

        // 找到构造 folderItems / currentDirItems 的区间，断言顺序：folder 组在 current 组之前
        val folderItemsIdx = src.indexOf("val folderItems")
        val currentItemsIdx = src.indexOf("val currentDirItems")
        assertTrue("找不到 `val folderItems`", folderItemsIdx >= 0)
        assertTrue("找不到 `val currentDirItems`", currentItemsIdx >= 0)

        // 构造 groups 的那段：folderItems 必须先出现在 groups 列表里
        val groupsIdx = src.indexOf("val groups =")
        assertTrue("找不到 `val groups =`", groupsIdx >= 0)
        val groupsBlock = src.substring(groupsIdx, minOf(src.length, groupsIdx + 1200))

        val folderGroupIdx = groupsBlock.indexOf("CuContextMenuGroup(items = folderItems)")
        val currentGroupIdx = groupsBlock.indexOf("CuContextMenuGroup(items = currentDirItems)")
        assertTrue(
            buildString {
                appendLine("⚠️ `folderLabel != null` 时必须是 [文件夹组, 当前目录组] 两组：")
                appendLine("  用户原话「先显示…文件夹名里，**下面**再显示…此窗口」= 上下顺序。")
                appendLine("  现在 folderItems 组位置=$folderGroupIdx，currentDirItems 组位置=$currentGroupIdx")
            },
            folderGroupIdx >= 0 && currentGroupIdx >= 0 && folderGroupIdx < currentGroupIdx,
        )
    }

    /**
     * **文件夹组的标题必须是「复制/移动到「folder1」」（带书名号、带变量）。**
     */
    @Test
    fun `the folder group titles wrap the folder name`() {
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertTrue(
            "文件夹组必须有「复制到「\$folderLabel」」这样的标题（用户要的「到文件夹名里」）。",
            ("复制到「" + '$' + "folderLabel」") in src,
        )
        assertTrue(
            "文件夹组必须有「移动到「\$folderLabel」」。",
            ("移动到「" + '$' + "folderLabel」") in src,
        )
    }

    /**
     * **不得为 4 项硬编码颜色 / 另写渲染循环**（复用 `CuContextMenuContent`，符合 ui/ 约束）。
     */
    @Test
    fun `the two level menu still reuses the shared content and hardcodes no color`() {
        val src = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertTrue("必须仍然复用 `CuContextMenuContent(`（唯一一份内容定义）", src.contains("CuContextMenuContent("))
        assertFalse("不得自己写 `groups.forEachIndexed`（会形成第二份内容定义）", src.contains("groups.forEachIndexed"))
        assertFalse("不得自己调 `CuContextMenuRow(`（行由内容函数负责）", src.contains("CuContextMenuRow("))
        assertFalse(
            "不得硬编码 `Color(` 字面值（ui/ 不许硬编码颜色，颜色走 MiuixTheme 令牌）",
            Regex("""Color\(""").containsMatchIn(src),
        )
    }

    /**
     * **文件夹命中必须在目标栏内按 `paneId` 过滤，且 `target` 为 null 时不产生命中。**
     *
     * ## 为什么只能源码级守
     *
     * 黑盒测不出来：`hitTest(px, null)` 与 `hitTest(px, t.paneId)` 在**两栏不重叠**时
     * 行为相同（手指在目标栏内，只可能命中目标栏的行）。我实测过：把 `t.paneId`
     * 改成 `null`，所有行为测试仍绿 —— 所以它必须用源码断言钉住。
     *
     * 而它的风险是真实的：`target` 为 null（松手在栏外）时若写 `hitTest(px, null)`，
     * 会全局搜、可能命中**源栏**的行 ⇒ 拿源栏文件夹冒充目标。
     */
    @Test
    fun `the folder hit is scoped to the target pane and guarded by target`() {
        val src = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))

        assertTrue(
            buildString {
                appendLine("⚠️ 文件夹命中必须在**目标栏内**按 paneId 过滤：`hitTest(s.fingerPx, t.paneId)`。")
                appendLine("  写成 `hitTest(s.fingerPx, null)` 会全局搜 ——")
                appendLine("  松手在栏外（target == null）时可能命中**源栏**的行，拿源栏文件夹冒充目标。")
            },
            Regex("""hitTest\(\s*s\.fingerPx\s*,\s*t\.paneId\s*\)""").containsMatchIn(src),
        )
        assertFalse(
            "⚠️ 不得写成 `hitTest(s.fingerPx, null)`（全局搜、跨栏冒领）。",
            Regex("""hitTest\(\s*s\.fingerPx\s*,\s*null\s*\)""").containsMatchIn(src),
        )
        assertTrue(
            "文件夹命中必须由 `target?.let { ... }` 保护（target 为 null ⇒ folderHit 必为 null）。",
            Regex("""target\?\.let\s*\{""").containsMatchIn(src),
        )
    }

    /**
     * **`onRowClick` 必须检查「长按已接管」标志**（0.1.31 t54，源码级）。
     *
     * ## 它守的缺陷
     *
     * 长按 500ms ⇒ 面板正确弹出 ✅ **但松手时 Card 的 onClick 仍触发**
     * ⇒ 长按文件夹跳进去、长按文件打开编辑器。
     *
     * ## 为什么只能源码级守这一半
     *
     * `wasLongPressConsumed()` 的行为级验证在 `DragDownPointTest`（arm 后为 true 等 4 条）。
     * 但"onRowClick **是否真的读了它**"无法在 JVM 里测（需要 Compose 运行时 + 真实点击）。
     * ⇒ 用源码断言钉住"读了"。
     */
    @Test
    fun `the row click skips itself when long press took over`() {
        val src = stripComments(readSource("ui/browser/BrowserPane.kt"))

        assertTrue(
            buildString {
                appendLine("⚠️ `onRowClick` 里没有检查 `wasLongPressConsumed()`：")
                appendLine("  ⇒ 长按 500ms 后面板弹了，但**松手时 onClick 仍会触发**")
                appendLine("  ⇒ 长按文件夹 ⇒ 跳进那个文件夹；长按文件 ⇒ 直接打开编辑器")
                appendLine()
                appendLine("  根因：host 用 Final pass，Card 的 onClick 在 Main pass 已发生，")
                appendLine("        ⇒ host 的 consume() 挡不住 ⇒ 只能在回调里判断。")
            },
            Regex("""wasLongPressConsumed\s*\(\s*\)""").containsMatchIn(src),
        )
        // 必须是"跳过"，不是"读一下就丢"
        assertTrue(
            "`wasLongPressConsumed()` 的检查必须导致**提前返回**（return），否则读了也没用。",
            Regex("""wasLongPressConsumed\s*\(\s*\)\s*==\s*true\s*\)\s*return""")
                .containsMatchIn(src) ||
                Regex("""if\s*\(\s*dragHost\?\.wasLongPressConsumed""").containsMatchIn(src),
        )
    }

    /**
     * **`BrowserScreen` 必须把 `folderUnderFinger` 传给面板，并接上两个文件夹回调。**
     */
    @Test
    fun `the browser wires the folder hit into the drop menu`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))

        assertTrue(
            "`openDropChoice(...)` 必须传 `folderUnderFinger = result.folderUnderFinger`" +
                "（否则面板永远拿不到「落在哪个文件夹上」）。",
            Regex("""folderUnderFinger\s*=\s*result\.folderUnderFinger""").containsMatchIn(src),
        )
        assertTrue(
            "面板必须接 `folderLabel = folderHit?.label`。",
            Regex("""folderLabel\s*=\s*folderHit\?\.label""").containsMatchIn(src),
        )
        assertTrue(
            "必须接 `onCopyIntoFolder`（复制到该文件夹本身）。",
            src.contains("onCopyIntoFolder"),
        )
        assertTrue(
            "必须接 `onMoveIntoFolder`（移动到该文件夹本身）。",
            src.contains("onMoveIntoFolder"),
        )
        assertTrue(
            "文件夹动作的 targetDir 必须是该文件夹本身（`it.targetLocation`）。",
            src.contains("it.targetLocation"),
        )
    }
}
