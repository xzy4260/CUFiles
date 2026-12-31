package com.cufiles.guard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **手势归属守门**（0.1.27 t20 重写）：拖放必须由**双栏外层的 host** 接管，
 * 且「激活栏」那条 `pointerInput` 必须**保留**。
 *
 * ## 为什么这条在 t20 被重写
 *
 * t14 那版断言的是「`BrowserPane` 里有第二条 `pointerInput(dragSession)`」——
 * 而 **t20 把那条删了**（用户要求"一个手势所有者"）。
 * ⇒ 守门随实现退役，**必须改成断言新实现**，而不是删掉 ——
 *   因为它守的是用户判据（「长按前滑动仍是滚动」）。
 *
 * ## 新实现下要守的三件事
 *
 * | # | 断言 | 为什么 |
 * |---|---|---|
 * | 1 | `BrowserPane` 仍有 `pointerInput(slot)`（激活栏）| 那是 **t3 的 P0**，绝不能连带删掉 |
 * | 2 | `BrowserScreen` 里有 `pointerInput(dragHost`（host 的手势）| 拖放必须由 host 接管 |
 * | 3 | host 的 `pointerInput` **只在拖动时 consume** | 否则待定态会拦列表滚动（判据 2）|
 */
class DragPointerInputOrderTest {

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

    /** 「激活栏」那条必须**还在**（t3 P0，t20 不得连带删除）。 */
    @Test
    fun `the activation pointer input still exists`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue(
            "⚠️ `BrowserPane` 里找不到 `pointerInput(slot)` —— 那是 **0.1.24 t3 的 P0**" +
                "（按下即激活栏，与 `setSidebarOpen` 同批修的）。\n" +
                "  t20 只应删掉**拖放**那条，绝不能把这条也删了。",
            Regex("""\.pointerInput\(slot\)""").containsMatchIn(src),
        )
        // 拖放那条必须**不在** BrowserPane 里了（t20 迁到 host）
        assertTrue(
            "⚠️ `BrowserPane` 里仍有 `pointerInput(dragSession` —— t20 要求" +
                "「一个手势所有者」，拖放必须迁到 `CrossPaneDragHost`（双栏外层）。\n" +
                "  两份共存会让「有时弹面板、有时弹菜单」，比稳定地错更难查。",
            !Regex("""\.pointerInput\(dragSession""").containsMatchIn(src),
        )
    }

    /** 拖放手势必须由 `BrowserScreen` 的 host `pointerInput` 接管。 */
    @Test
    fun `the drag gesture is owned by the cross pane host`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue(
            "⚠️ `BrowserScreen` 里找不到 `pointerInput(dragHost` —— 拖放没有手势所有者。\n" +
                "  用户原话：「在包住左右两栏的稳定 Box 上设置 CrossPaneDragHost」。",
            Regex("""\.pointerInput\(dragHost""").containsMatchIn(src),
        )
    }

    /**
     * **只在拖动时 consume**（用户判据 2：「长按前越过滑动阈值 ⇒ 交给列表滚动」）。
     *
     * ⚠️ 这条是 t14 那条的**等价物**，但断言在 host 的调用点（`BrowserScreen`）：
     * 只有 `armed` 之后才 `c.consume()`。
     */
    @Test
    fun `the drag input only consumes after arming`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue(
            "⚠️ 拖放手势里找不到 `dragHost.arm(` —— 长按成立必须**当场**置 Armed" +
                "（用户原话：「c.arm() 当场发布预览状态；这一步不能只记 ID 而不画」）。",
            Regex("""dragHost\.arm\(""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ `consume()` 必须只出现在 `armed` 之后 —— 否则待定态拦掉列表滚动（判据 2）。",
            Regex("""if\s*\(armed\)\s*\{[^}]*consume\(\)""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(src),
        )
    }
}
