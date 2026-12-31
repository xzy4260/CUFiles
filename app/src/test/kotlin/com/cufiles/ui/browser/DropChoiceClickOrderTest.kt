package com.cufiles.ui.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **松手面板点击顺序**的回归测试（0.1.31 t51，**实机发现的真缺陷**）。
 *
 * ## 缺陷现场（用户原话）
 *
 * > 「拖动文件过去后的**移动和复制按钮点了无作用**」
 *
 * ## 根因链（三处代码，一条因果）
 *
 * ```kotlin
 * // ① ui/components/CuContextMenu.kt —— 容器的点击包装
 * onClick = {
 *     onDismiss()       // ← 先关面板
 *     item.onClick()    // ← 再执行动作
 * }
 *
 * // ② BrowserScreen 里松手面板的 onDismiss
 * onDismiss = { dragOverlay.dismiss(menuId) }
 * //  ⇒ dismiss(): if (currentId == id) overlay = Overlay.None
 *
 * // ③ CrossPaneDragHost.chooseDropAction 的第一行
 * val menu = overlay as? Overlay.DropChoice ?: return false   // ← overlay 已 None
 * ```
 *
 * **⇒ 传输从未入队。** 用户看到"面板关了"（所以不像点了没反应），但**文件没动**。
 *
 * ## 为什么这条缺陷躲过了既有测试
 *
 * `choosing an action enqueues exactly once`（`DropPathIsolationGuardTest`）测的是
 * `chooseDropAction` **自身**的顺序（先切 `Closing` 再 `enqueue`）—— 它直接调
 * `chooseDropAction`，**不经过容器的 `onDismiss` 包装**。
 * ⇒ 也就是说"先 dismiss 再 click"这个顺序在测试里**根本不存在**。
 *
 * ## 修法与判据
 *
 * `CuContextMenuContent` 新增 `dismissOnClick: Boolean = true`，
 * 松手面板传 `false`（它自己的动作会切 `Closing`，面板由那个态关）。
 * 下面第一条测试**显式制造那个顺序**（先 `dismiss()` 再 `chooseDropAction`）——
 * 若将来有人把 `dismissOnClick` 去掉、或把顺序改回去，它会红。
 */
class DropChoiceClickOrderTest {

    private val source = FileEntry(
        id = "/sdcard/a.txt",
        name = "a.txt",
        path = "/sdcard/a.txt",
        isDirectory = false,
        size = 10,
        lastModified = 0L,
        hidden = false,
    )

    private val row = CrossPaneDragHost.RowRegistration(
        paneId = Slot.LEFT,
        entryId = source.id,
        entry = source,
        boundsInHost = Rect(0f, 100f, 1000f, 200f),
    )

    private val target = CrossPaneDragHost.DropTarget(
        paneId = Slot.RIGHT,
        directory = FileLocation.LocalPath.of("/sdcard/target"),
        directoryLabel = "目标",
        fileAreaInHost = Rect(1000f, 100f, 1900f, 1900f),
    )

    /**
     * **面板已被 dismiss 之后，`chooseDropAction` 必须返回 false —— 这就是缺陷本体。**
     *
     * 它不是在"验证 bug 存在"，而是在**把缺陷的因果钉住**：
     * 若哪天有人让 `chooseDropAction` 在 `overlay` 为 None 时也能工作
     * （比如改成按 id 独立记账），这条会红 —— 那时应当**同步更新本条**，
     * 而不是让它继续绿着（它守的是"顺序敏感"这个事实本身）。
     */
    @Test
    fun `dismissing before the action loses the transfer which is exactly the bug`() {
        val overlay = CrossPaneDragHost()
        val state = DragOverlayState()
        val id = state.openDropChoice(row, target, Offset(1400f, 750f))

        var enqueued = 0
        // ⚠️ 制造缺陷现场的顺序：**先 dismiss，再 choose**
        state.dismiss(id)
        val ok = state.chooseDropAction(id, TransferKind.COPY) {
            enqueued++
            true
        }

        assertFalse(
            "面板先被 dismiss ⇒ overlay 已是 None ⇒ chooseDropAction 必须返回 false。" +
                "这条钉住「先关后点」会导致传输丢失 —— 而 t51 修的正是这个顺序。",
            ok,
        )
        assertEquals("传输**不得**入队（这正是用户看到的『点了无作用』）。", 0, enqueued)
    }

    /**
     * **正确顺序（先 choose、不预先 dismiss）⇒ 传输入队且只入队一次。**
     *
     * 这是修复后 `dismissOnClick = false` 的效果：`item.onClick()` 先跑，
     * 此时 `overlay` 仍是 `DropChoice` ⇒ 能正常入队。
     */
    @Test
    fun `choosing without a prior dismiss enqueues exactly once`() {
        val state = DragOverlayState()
        val id = state.openDropChoice(row, target, Offset(1400f, 750f))

        var enqueued = 0
        val ok = state.chooseDropAction(id, TransferKind.COPY) {
            enqueued++
            true
        }

        assertTrue("面板仍开着时 chooseDropAction 必须成功。", ok)
        assertEquals("必须恰好入队一次。", 1, enqueued)
        assertTrue(
            "成功后面板必须进入 Closing（退场态）—— 关面板由动作驱动，不是靠 onDismiss。",
            state.overlay is Overlay.Closing,
        )
    }

    /**
     * **`CuContextMenuContent` 必须先执行动作、再 dismiss**（源码级）。
     *
     * 即使 `dismissOnClick = false` 让松手面板逃过了这个雷，
     * 其它调用方（三点菜单 / 长按面板）若"先关后动作"仍会埋同样的雷 ——
     * 只是它们没有 `chooseDropAction` 那种守卫，所以没暴露。
     *
     * ⇒ 本条把**顺序**钉死：`item.onClick()` 必须在 `onDismiss()` 之前。
     */
    @Test
    fun `the container runs the action before dismissing`() {
        val cwd = java.io.File(System.getProperty("user.dir"))
        val src = listOf(
            java.io.File(cwd, "src/main/kotlin/com/cufiles/ui/components/CuContextMenu.kt"),
            java.io.File(cwd, "app/src/main/kotlin/com/cufiles/ui/components/CuContextMenu.kt"),
        ).firstOrNull { it.isFile }?.readText()
        assertTrue("找不到 CuContextMenu.kt", src != null)

        // ⚠️ 必须先剥注释：本函数的 KDoc 里就写着 `onDismiss()` 与 `item.onClick()`
        //    （作为解释），不剥的话断言会命中注释里的文本 —— 本轮已多次踩这个坑
        //    （"注释照抄被删代码造成假红"）。
        val code = stripComments(src!!)
        val i = code.indexOf("internal fun CuContextMenuContent(")
        assertTrue("找不到 `internal fun CuContextMenuContent(`", i >= 0)
        val end = code.indexOf("\n}", i)
        val body = code.substring(i, end)

        val actionIdx = body.indexOf("item.onClick()")
        val dismissIdx = body.indexOf("onDismiss()")
        assertTrue("`CuContextMenuContent` 里找不到 `item.onClick()`", actionIdx >= 0)
        assertTrue("`CuContextMenuContent` 里找不到 `onDismiss()`", dismissIdx >= 0)

        assertTrue(
            buildString {
                appendLine("⚠️ `CuContextMenuContent` 里 **onDismiss() 在 item.onClick() 之前**：")
                appendLine("  动作位置 = $actionIdx，dismiss 位置 = $dismissIdx")
                appendLine()
                appendLine("  这会重新引入 t51：「面板关了，但动作没执行」。")
                appendLine("  实测根因：松手面板的 onDismiss 把 overlay 置 None ⇒")
                appendLine("  `chooseDropAction` 的 `overlay as? DropChoice ?: return false` 直接返回。")
                appendLine()
                appendLine("  正确顺序：`item.onClick()` 然后 `if (dismissOnClick) onDismiss()`。")
            },
            actionIdx < dismissIdx,
        )
    }

    /**
     * **松手面板必须传 `dismissOnClick = false`**（源码级）。
     *
     * 只改顺序还不够：若 `dismissOnClick` 仍是默认 `true`，
     * `item.onClick()` 执行完后立刻 `onDismiss()` ⇒ 把刚切成 `Closing` 的态
     * 直接置成 `None` ⇒ **退出动画一帧都不播**（面板"啪"地消失）。
     */
    @Test
    fun `the drop action menu opts out of auto dismiss`() {
        val cwd = java.io.File(System.getProperty("user.dir"))
        val src = listOf(
            java.io.File(cwd, "src/main/kotlin/com/cufiles/ui/components/CuDropActionMenu.kt"),
            java.io.File(cwd, "app/src/main/kotlin/com/cufiles/ui/components/CuDropActionMenu.kt"),
        ).firstOrNull { it.isFile }?.readText()
        assertTrue("找不到 CuDropActionMenu.kt", src != null)
        val code = src!!

        assertTrue(
            buildString {
                appendLine("⚠️ `CuDropActionMenu` 的 `CuContextMenuContent(...)` 没有传 `dismissOnClick = false`：")
                appendLine("  ⇒ 点击后会立刻 onDismiss() ⇒ 把 chooseDropAction 刚切的 Closing 置成 None")
                appendLine("  ⇒ **退出动画一帧都不播**（面板「啪」地消失）")
                appendLine("  或者更糟：若顺序又改回先 dismiss，则传输丢失（t51 复发）。")
            },
            Regex("""CuContextMenuContent\s*\([^)]*dismissOnClick\s*=\s*false""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(code),
        )
    }

    /**
     * **失败分支必须「给原因」且不得再 dismiss**（源码级，0.1.31 t51 收尾；0.1.58 t10 更正）。
     *
     * ## 为什么（0.1.58 t10 更正后的新事实）
     *
     * 松手面板现在 `dismissOnClick = false`（动作自己管关闭）。
     * `chooseDropAction` 在调回调**之前**已经**无条件**把 overlay 切到
     * `Overlay.Closing(menu.id)`（`CrossPaneDragHost.kt:1142`，与成败无关）——
     * 旧版 KDoc 说的"失败路径不会切 Closing"是**过期事实**。
     *
     * 失效分支若再显式 `dragOverlay.dismiss(menuId)`：
     * - `dismiss()` 看到 `current is Closing` ⇒ 立刻 `Overlay.None`
     *   （`CrossPaneDragHost.kt:1201-1205`）⇒ 600ms 退场动画被砍成**硬切**；
     * - 同一帧 `shown == null` ⇒ `CuDropActionMenu` 与锚点 `CuDropMenuAnchor` 同帧
     *   detach，但 `CuGlassMenuLayer` 仍用旧 entry 多渲染一帧 ⇒ 库 anchor 已清空
     *   ⇒ `placeGlassPopup(Rect.Zero)` 把全尺寸面板画到屏幕左上角一帧后直接消失
     *   （t9 AUDIT / t10 证据）。
     *
     * ⇒ 失效分支只保留「snackbar 给原因 + 返回 false」，关闭交给 `chooseDropAction`
     * 切好的 `Closing` 的 600ms 收尾。反过来"只关不给原因"也不行：用户不知道发生了什么。
     */
    @Test
    fun `the invalid target branch explains and never dismisses early`() {
        val cwd = java.io.File(System.getProperty("user.dir"))
        val src = listOf(
            java.io.File(cwd, "src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"),
            java.io.File(cwd, "app/src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"),
        ).firstOrNull { it.isFile }?.readText()
        assertTrue("找不到 BrowserScreen.kt", src != null)
        val code = stripComments(src!!)

        // ⚠️ 0.1.31 t52：校验已收敛进**共享 `performDrop` lambda**（4 个回调都走它），
        //    所以断言对准 `val performDrop` 那段，而不是逐个 `onCopy = {`。
        // ⚠️ 0.1.58 t10：窗口只截到面板自己的 `CuDropActionMenu(` 调用之前 ——
        //    那里 `onDismiss = { dragOverlay.dismiss(menuId) }` 是"点空白关闭"，
        //    不在 performDrop 内，不能被这条反向断言误伤。
        val fnIdx = code.indexOf("val performDrop")
        assertTrue("找不到 `val performDrop`（失败分支校验的共享实现）", fnIdx >= 0)
        val menuIdx = code.indexOf("CuDropActionMenu(", fnIdx)
        val window = code.substring(
            fnIdx,
            if (menuIdx > fnIdx) menuIdx else minOf(code.length, fnIdx + 1800),
        )

        assertTrue(
            "⚠️ 失败分支里没有 toast 原因 —— 用户点了会觉得「没有反应」。",
            window.contains("showToast("),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ `performDrop`（含失效分支）里出现了 `.dismiss(`：")
                appendLine("  `chooseDropAction` 调回调前已无条件切 `Overlay.Closing(menu.id)`")
                appendLine("  （CrossPaneDragHost.kt:1142）；失效分支再 dismiss 会把当前 `Closing`")
                appendLine("  直接置 `None`（同文件 :1201-1205）⇒")
                appendLine("  · 600ms 退场动画被砍成硬切；")
                appendLine("  · 面板多活一帧时锚点已 detach ⇒ Rect.Zero ⇒ 左上角闪一帧全尺寸面板。")
                appendLine("  修法：失效分支只弹 snackbar + 返回 false；关闭交给 Closing 的 600ms 收尾。")
            },
            // ⚠️ 认所有等价写法（`dragOverlay.dismiss(menuId)` / `val ov = …; ov.dismiss(menuId)`），
            //    只认字面量会给"先存变量再调"的等价写法放假绿。
            Regex("""\.dismiss\s*\(""").containsMatchIn(window),
        )
        assertTrue(
            "失败分支必须仍然调用 `dropTargetInvalid(`（判据 8 不能因为重构丢失）。",
            window.contains("dropTargetInvalid("),
        )
    }

    /** 极简注释剥离（`//` 与 `/* */`）—— 只为让源码断言不受解释性注释干扰。 */
    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            val n = if (i + 1 < source.length) source[i + 1] else '\u0000'
            when {
                c == '/' && n == '/' -> {
                    while (i < source.length && source[i] != '\n') { out.append(' '); i++ }
                }
                c == '/' && n == '*' -> {
                    while (i < source.length && !(source[i] == '*' && i + 1 < source.length && source[i + 1] == '/')) {
                        out.append(if (source[i] == '\n') '\n' else ' '); i++
                    }
                    repeat(2) { if (i < source.length) { out.append(' '); i++ } }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }
}
