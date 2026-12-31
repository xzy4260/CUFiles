package com.cufiles.guard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **D9 守门**：`dropFileAreas` 必须**真的被写入**，且写入用**窗口坐标**。
 *
 * ## 它守的缺陷（0.1.26 第 5 种"零接线"形态）
 *
 * | 引用形态 | 是否存在 |
 * |---|---|
 * | 声明（`remember { mutableStateMapOf<…>() }`）| ✅ |
 * | 读取（`fileAreaOf = { slot -> map[slot] }`）| ✅ |
 * | 传参（`dropFileAreas = dropFileAreas`）| ✅ |
 * | **写入（`map[slot] = …`）** | ❌ **不存在** |
 *
 * ⇒ map 恒空 ⇒ `fileAreaOf` 返回 null ⇒ `dropZones()` 空
 * ⇒ `resolveDropTarget` **恒 null** ⇒ 面板永不弹 ⇒「请拖到另一栏的文件区域再松手」。
 *
 * ## 为什么它骗过了所有静态检查
 *
 * | 层 | 能否发现 |
 * |---|---|
 * | 编译 | ❌ 声明在、引用在 |
 * | 单测 | ❌ `DragPendingMachineTest` 18 条全绿（它自己造 `DropZone`）|
 * | 源码级守门 | ❌ 除非专门写"必须有赋值" |
 * | **实机** | ✅ **只有这里** |
 *
 * ⇒ 所以本守门是"**必须有赋值**"这一层的唯一自动化。
 *
 * ⚠️ 它与前 4 种"零接线"不同：
 * 1-4 是**函数没被调用**；D9 是**状态没人写** —— 后者更隐蔽，因为"读取方"看起来完全正常。
 */
class DropFileAreaWiringGuardTest {

    private fun source(rel: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin/$rel"),
            File(cwd, "app/src/main/kotlin/$rel"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue("找不到 $rel", hit != null)
        return hit!!.readText()
    }

    /**
     * **`BrowserPane` 里必须出现对 `dropFileAreas` 的赋值**。
     *
     * 允许的形态：`dropFileAreas?.put(slot, …)` 或 `dropFileAreas[slot] = …`。
     */
    @Test
    fun `every drop file area is written by the pane that draws it`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))

        val writes = Regex("""dropFileAreas\s*\??\.\s*(put\s*\(|set\s*\()""").findAll(src).toList() +
            Regex("""dropFileAreas\s*\[[^\]]+\]\s*=""").findAll(src).toList()

        assertTrue(
            buildString {
                appendLine("⚠️ `BrowserPane` 里**没有任何对 `dropFileAreas` 的写入** —— 这就是 D9：")
                appendLine("  声明 ✅ / 读取 ✅ / 传参 ✅ / **赋值 ❌**")
                appendLine()
                appendLine("  后果链：map 恒空 ⇒ fileAreaOf 返回 null ⇒ dropZones() 空")
                appendLine("        ⇒ resolveDropTarget 恒 null ⇒ 面板永不弹")
                appendLine()
                appendLine("  ⚠️ 而编译、单测、其它源码守门**全都发现不了** —— 只有实机。")
            },
            writes.isNotEmpty(),
        )
    }

    /**
     * **写入必须用 `boundsInWindow()`（窗口坐标）**，不能用 `size` / 局部坐标。
     *
     * `DropZone.fileArea` 的 KDoc 写明是「窗口坐标矩形」；松手点也必须换算到窗口，
     * 否则两者不同源 ⇒ 判据恒 false。
     */
    @Test
    fun `the reported area uses window coordinates`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue(
            "上报文件区必须用 `boundsInWindow()` —— `DropZone.fileArea` 要求窗口坐标。" +
                "用局部坐标或 size 会让落点判据恒 false（且在两栏都从 (0,0) 起的布局里看起来是对的）",
            Regex("""boundsInWindow\s*\(\s*\)""").containsMatchIn(src),
        )
        assertTrue(
            "`onGloballyPositioned` 必须存在 —— 需要**位置**，不只是尺寸（`onSizeChanged` 不够）",
            Regex("""onGloballyPositioned\s*\{""").containsMatchIn(src),
        )
    }

    /**
     * **指针坐标必须换算到窗口**（`+ paneOriginInWindow.value.*`）。
     *
     * 这条守住"坐标系同源"：`change.position` 是局部，`DropZone` 是窗口。
     */
    @Test
    fun `the pointer is converted to window coordinates`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue(
            buildString {
                appendLine("指针坐标必须换算到窗口坐标后再交给会话（D9 配套）：")
                appendLine("  `change.position` 是**局部**，`DropZone.fileArea` 是**窗口**")
                appendLine("  ⇒ 少了这一步，落点判据恒 false，而两栏布局看起来正常")
            },
            src.contains("paneOriginInWindow"),
        )
    }
}
