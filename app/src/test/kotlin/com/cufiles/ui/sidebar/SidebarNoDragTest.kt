package com.cufiles.ui.sidebar

import com.cufiles.guard.sanitize
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **侧栏弹出后不允许拖动**的守门测试（0.1.21 用户第 ② 条）。
 *
 * ## 用户原话
 *
 * > 「**侧拉栏弹出后不允许拖动**（我之前一直没注意，手误了一下发现这玩意还能水平
 * > 拖拽什么鬼）」
 *
 * ## 为什么需要一条源码级守门
 *
 * 1.5.0 曾在面板上加过一条 `draggable`（"向左拖跟手位移、松手超 35% 面板宽或
 * 甩速 > 900px/s 就关闭"）。那套实现**看起来**很完整：有回弹、有阈值、有弹簧复用。
 * 正因为"看起来合理"，下一个人很容易在调侧栏观感时把它加回来
 * （或从旧版复制回来）。而它的实际效果是**用户以为的 bug**。
 *
 * 本工程没有 `compose-ui-test` 依赖，跑不了真手势；所以这里用同一套
 * **源码扫描**（与 `guard/SettingsSubscriptionGuardTest` 一致）：剥离注释与字符串后，
 * `CuSidebar` 的源码里不许出现拖拽相关的标识符。
 *
 * ## 判据为什么是"这五个名字都不许出现"
 *
 * | 名字 | 原本的作用 | 出现即意味着 |
 * |---|---|---|
 * | `draggable` | 面板上的拖拽 modifier | 面板又能被手指拖走了 |
 * | `rememberDraggableState` | 拖拽状态 | 同上（`draggable` 的必要搭档） |
 * | `dragPx` | 跟手位移量 | 面板仍有"可以被拖走的位移"这个状态 |
 * | `SidebarDismissFraction` | 松手关闭的进度阈值 | 拖拽关闭判定又回来了 |
 * | `SidebarDismissVelocity` | 松手关闭的甩速阈值 | 同上 |
 *
 * ## 同时确认**该留的都还在**
 *
 * 删拖拽不等于"整块不动交互"：点遮罩关闭、打开时的滑入转场、面板吞点击
 * （防穿透）这三样必须仍然存在 —— 否则就是"为了删一个手势把抽屉交互删坏了"。
 */
class SidebarNoDragTest {

    private val dragTokens = listOf(
        "draggable",
        "rememberDraggableState",
        "dragPx",
        "SidebarDismissFraction",
        "SidebarDismissVelocity",
    )

    /**
     * **核心断言**：侧栏源码里没有任何拖拽标识符。
     *
     * 用 `sanitize` 剥注释：本次改动在源码里留下了大段
     * "原来有一条 `draggable`…整条删掉"的说明性注释，原文里必然出现这些名字。
     * 真正被编译的代码里出现它们才是问题。
     */
    @Test
    fun `the sidebar panel has no drag gesture left`() {
        val text = sanitize(sidebarSource().readText())

        val hits = dragTokens.filter { token ->
            Regex("""\b${Regex.escape(token)}\b""").containsMatchIn(text)
        }
        assertTrue(
            buildString {
                appendLine("${SOURCES} 里仍然有拖拽相关的标识符：")
                hits.forEach { appendLine("  · $it") }
                appendLine()
                appendLine("用户第 ② 条：「侧拉栏弹出后不允许拖动」——")
                appendLine("面板展开后就是一块静态面板。1.5.0 的 `draggable` 已整条删除，")
                appendLine("连它的位移状态（`dragPx`）与两个阈值常量一起删。")
                appendLine("关闭方式只保留两种：点遮罩 / 返回键。")
            },
            hits.isEmpty(),
        )
    }

    /**
     * 反向断言：**该留的三样都还在**。
     *
     * | 该留的 | 为什么不能一起删 |
     * |---|---|
     * | `onDismiss`（遮罩点击） | 删了面板就关不掉（拖拽也不能关了） |
     * | `slideInHorizontally` | 打开时的滑入是**转场**，不是拖拽 |
     * | 面板上的 `clickable(onClick = {})` | 它防"点面板空白处穿透到遮罩把抽屉关掉" —— 实机踩过的真 bug，删了 `draggable` 之后它是唯一的拦截者 |
     *
     * 还有 `Motion.sidebarSlide()`：进场/退场的弹簧曲线必须仍在用（否则滑入动画
     * 会退回库默认的 tween，"照 miuix 的手感"那条需求就丢了）。
     */
    @Test
    fun `the kept close paths and the entrance transition are still there`() {
        val text = sanitize(sidebarSource().readText())

        assertTrue(
            "遮罩关闭的入口不见了（onDismiss）—— 面板就再也关不掉了",
            Regex("""\bonDismiss\b""").containsMatchIn(text),
        )
        assertTrue(
            "面板的滑入转场不见了（slideInHorizontally）—— 那是「打开时的动画」，不是拖拽",
            Regex("""\bslideInHorizontally\s*\(""").containsMatchIn(text),
        )
        assertTrue(
            "面板上的空点击消费者不见了（clickable + onClick = {}）—— " +
                "点面板空白处会穿透到遮罩，把抽屉关掉",
            Regex("""clickable\s*\([^)]*\)""", RegexOption.DOT_MATCHES_ALL)
                .findAll(text).count() >= 2,
        )
        assertTrue(
            "面板转场必须仍走 Motion.sidebarSlide() 这条 miuix 弹簧",
            Regex("""Motion\.sidebarSlide\s*\(\s*\)""").containsMatchIn(text),
        )
    }

    // ------------------------------------------------------------------ 工具

    private fun sidebarSource(): File = File(mainSourceRoot(), SOURCES).also {
        assertTrue("找不到 $SOURCES —— 源扫描的前提失效了", it.isFile)
    }

    /**
     * `src/main/kotlin` 的绝对路径。
     *
     * `user.dir` 在本工程的单测里是 `app/`，但也兼容从仓库根目录跑。
     */
    private fun mainSourceRoot(): File {
        val cwd = File(System.getProperty("user.dir"))
        return listOf(
            File(cwd, "src/main/kotlin"),
            File(cwd, "app/src/main/kotlin"),
        ).firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin（user.dir=${cwd.absolutePath}）")
    }

    private companion object {
        const val SOURCES = "com/cufiles/ui/sidebar/SidebarScreen.kt"
    }
}
