package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **判据 8 的接线守门**（0.1.26 D10）：`dropTargetInvalid` 必须**真的被调用**。
 *
 * ## 它守的缺陷
 *
 * 我做完判据 8 时，**纯函数写了、5 条测试写了、注释也修了** —— 但**忘了接线**：
 *
 * ```kotlin
 * // core/DragPending.kt
 * internal fun dropTargetInvalid(snapshot, current) = snapshot != current   ← 写了
 * // 5 条测试全绿                                                          ← 测了
 *
 * // ui/browser/BrowserScreen.kt（实际仍在用两份内联代码）
 * if (state.current(panel.targetSlot) != panel.targetSnapshot) { … }        ← 没调它
 * ```
 *
 * ⇒ 于是：**函数存在、测试全绿、而面板仍然不检查目标是否失效**
 * ⇒ 用户在面板打开期间切走目标栏目录、再点复制 ⇒ **悄悄复制到新目录**（用户明确禁止）。
 *
 * ## 为什么 5 条测试抓不到
 *
 * | 测试 | 测什么 | 能否发现"没接线" |
 * |---|---|---|
 * | `DropTargetInvalidTest`（5 条）| **纯函数对不对** | ❌ **它自己调函数**，绕过了"生产有没有调" |
 * | **本文件** | **生产代码有没有调** | ✅ |
 *
 * **⇒ 这是本轮第 6 次"零接线"，也是"判据层测试全绿 ≠ 功能可用"的第 N 次实证。**
 *
 * ## 为什么必须是源码级
 *
 * 「有没有被调用」是**接线事实**，不是纯逻辑。任何"自己调函数"的测试都看不到它。
 */
class DropTargetInvalidWiringGuardTest {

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
     * **`BrowserScreen` 必须调用 `dropTargetInvalid`，且 4 条动作路径都经过它。**
     *
     * ## 0.1.31 t52 的收敛
     *
     * 原来 onCopy / onMove **各写一份**内联校验 ⇒ 此处断言 `dropTargetInvalid(` ≥ 2 次。
     * t52 改成**共享 `performDrop` lambda**（4 个回调都调它）⇒ 只需 1 处实现。
     *
     * ⇒ 断言随之改成**更强**的形态（而不是放宽）：
     * ```
     * ① `dropTargetInvalid(` 恰好 1 次（唯一一份判据，不许再内联第二份）
     * ② 4 个回调 onCopy / onMove / onCopyIntoFolder / onMoveIntoFolder 都调 `performDrop(`
     *    ⇒ 少接一条就是"那条路径绕过判据 ⇒ 悄悄改投"
     * ```
     *
     * 若将来有人新增第 5 条路径却不走 `performDrop`，② 里"只数 performDrop 调用点"的
     * 断言会因数量不符而红。
     */
    @Test
    fun `the drop panel compares targets through the shared predicate`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))

        val calls = Regex("""dropTargetInvalid\s*\(""").findAll(src).count()
        assertTrue(
            buildString {
                appendLine("⚠️ `BrowserScreen` 里 `dropTargetInvalid(` 出现 **$calls** 次（期望 **1**）：")
                appendLine("  · 0 次 ⇒ **判据 8 零接线**（函数写了、测试绿了，但没人调）")
                appendLine("  · ≥2 次 ⇒ 出现了**第二份内联判据** ⇒ 会与共享那份漂移")
                appendLine()
                appendLine("  用户要求：「面板显示期间若目标失效，取消并提示，**不得悄悄改投新目录**」")
            },
            calls == 1,
        )

        // 4 条Action 路径都必须经过共享的 performDrop（少接一条 = 那条绕过判据）
        val performDropCalls = Regex("""performDrop\s*\(""").findAll(src).count()
        // 1 处定义（`val performDrop: ... = {`）+ 4 处调用 = 5（`performDrop(` 的 `(` 只在调用处出现）
        assertTrue(
            buildString {
                appendLine("⚠️ `performDrop(` 出现 **$performDropCalls** 次（期望 **4** 次调用）：")
                appendLine("  4 个回调 = onCopy / onMove / onCopyIntoFolder / onMoveIntoFolder。")
                appendLine("  少于 4 ⇒ 有一条动作路径没走共享校验 ⇒ 它会**悄悄改投新目录**。")
            },
            performDropCalls == 4,
        )
        listOf("onCopy =", "onMove =", "onCopyIntoFolder =", "onMoveIntoFolder =").forEach { name ->
            assertTrue(
                "⚠️ 面板回调 `$name` 不见了 —— 4 条路径都不能少。",
                Regex("""${Regex.escape(name)}\s*\{[^}]*performDrop\(""").containsMatchIn(src),
            )
        }
    }

    /**
     * **不得再有裸的 `!= panel.targetSnapshot` 比较** —— 防绕过判据。
     *
     * 允许的形态只有 `dropTargetInvalid(snapshot, current)`；
     * 任何直接比较都是**第二份判据**，会与共享那份漂移。
     */
    @Test
    fun `no inline comparison against the target snapshot remains`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))

        val inline = Regex("""!=\s*panel\.targetSnapshot""").findAll(src).count()

        assertFalse(
            buildString {
                appendLine("⚠️ 仍有 **$inline** 处裸比较 `!= panel.targetSnapshot`：")
                appendLine("  ⇒ 那是**第二份判据**，会与 `dropTargetInvalid` 漂移")
                appendLine("  ⇒ 必须改成 `dropTargetInvalid(panel.targetSnapshot, state.current(panel.targetSlot))`")
            },
            inline > 0,
        )
    }

    /**
     * **判据本体必须存在且只有一个实现**。
     *
     * 防"删掉共享判据、把两处内联改回来"这种回退。
     */
    @Test
    fun `the shared predicate still exists in core`() {
        val src = sanitize(source("com/cufiles/core/DragPending.kt"))
        assertTrue(
            "`core/DragPending.kt` 里找不到 `dropTargetInvalid` —— " +
                "若它被删/改名，判据 8 就没有唯一实现，本守门失效，请同步更新",
            Regex("""fun\s+dropTargetInvalid\s*\(""").containsMatchIn(src),
        )
    }
}
