package com.cufiles.guard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **网络存储浏览边界的接线守门**（0.1.24 t8 用户第 ③ 条）。
 *
 * ## 它防的是什么（一种**不会报错**的失效）
 *
 * `DualPaneNavigator` 的 `remoteRootResolver` 参数**有默认值**
 * `RemoteBoundary.UNBOUNDED`（= 不做任何边界判断）。
 *
 * 那个默认值是**刻意**的：`core/` 不依赖 `data/remote`，而全部既有单测都在
 * 不传它的情况下构造 navigator —— 默认值让它们**零改动、零行为变化**。
 *
 * **但对生产构造点，忘了传的后果是静默的**：
 *
 * | 忘了传 | 用户看到什么 | 报错吗 |
 * |---|---|---|
 * | 远端根上仍能「上一级」 | 一点就跳到服务端的 `/`（越界） | **不报** |
 * | 边界的其它判断（父级不跨根） | 完全不生效 | **不报** |
 *
 * 这就是本工程反复出现的那一类"**看起来在工作**"的缺陷：
 * 页面能开、目录能列、按钮能点，只是点下去去了一个不该去的地方。
 *
 * ## 为什么必须是源码级
 *
 * `DualPaneNavigator` 的 `remoteRootResolver` 是 `private val`，且默认值就是
 * `UNBOUNDED` —— 从外部**观察不到**"构造时到底传没传"。要测它得构造真实的
 * `AppNavHost` / `BrowserScreen`（需要 Compose + 真实设备），本工程没有
 * `compose-ui-test`。所以这里用与 [NavHostWiringGuardTest] 相同的手法：读源码断言。
 *
 * ## 三条断言（覆盖"传了"、「传的是真东西」、「两处都传」）
 *
 * 1. **每一处** `DualPaneNavigator(` 构造都必须出现 `remoteRootResolver =`；
 * 2. 传进去的必须是 `RemoteBoundary.RootResolver {...}`（不是 `UNBOUNDED` —— 那等于没传）；
 * 3. `AppNavHost` 与 `BrowserScreen` **两个**构造点都要成立（它们各是一条真实路径：
 *    宿主持有的那个 + 页面内部兜底的那个）。
 */
class RemoteBoundaryWiringGuardTest {

    /**
     * 断言 1 + 2：每个构造点都显式传了 resolver，且不是 `UNBOUNDED`。
     *
     * ⚠️ 判据必须**按调用块**取，不能全文搜：`BrowserScreen.kt` 的注释里
     * 出现 `DualPaneNavigator(...)` 字样（"内部 `remember { DualPaneNavigator(...) }` 随之丢失"），
     * 全文搜会把那处注释算成"一个没传参数的结构点"。
     */
    @Test
    fun `every navigator construction passes a real remote root resolver`() {
        val sources = listOf(
            Sources.APP_NAV_HOST,
            Sources.BROWSER_SCREEN,
        )
        var checked = 0
        for (relative in sources) {
            val source = sanitize(read(relative))
            val calls = callsOf(source, "DualPaneNavigator(")
            assertTrue(
                "$relative 里找不到 `DualPaneNavigator(` 构造 —— 若已改用具名工厂，" +
                    "请同步更新本测试（不要让这条守门空转）",
                calls.isNotEmpty(),
            )
            for (call in calls) {
                checked++
                assertTrue(
                    buildString {
                        appendLine("$relative 里有一处 `DualPaneNavigator(...)` 没有传 `remoteRootResolver =`：")
                        appendLine("  " + call.trim().replace(Regex("\\s+"), " ").take(200))
                        appendLine()
                        appendLine("后果（**不会报错**）：远端根上仍能按「上一级」跳到服务端的 `/`，")
                        appendLine("用户会从一个「只开放 `/share`」的连接里退到根之外。")
                        appendLine("该参数的默认值是 `RemoteBoundary.UNBOUNDED`（= 不做边界判断），")
                        appendLine("它存在只是为了「既有单测零改动」，**生产构造点必须显式传**。")
                    },
                    Regex("""\bremoteRootResolver\s*=""").containsMatchIn(call),
                )
                assertTrue(
                    buildString {
                        appendLine("$relative 的 `DualPaneNavigator(...)` 把 resolver 传成了 `UNBOUNDED`：")
                        appendLine("  " + call.trim().replace(Regex("\\s+"), " ").take(200))
                        appendLine()
                        appendLine("`UNBOUNDED` 就是默认值 —— 显式传它等于**没传**，")
                        appendLine("边界判断完全不生效，而且**一行代码都不会报错**。")
                    },
                    !Regex("""remoteRootResolver\s*=\s*[^\n]*UNBOUNDED""").containsMatchIn(call),
                )
            }
        }
        assertTrue("一个构造点都没检查到 —— 文件路径可能变了，本守门已空转", checked >= 2)
    }

    /**
     * 断言 3：`AppNavHost` 那一处传的必须是 `RemoteBoundary.RootResolver { … }`。
     *
     * 单独再钉一次的理由：**宿主持有的那个 navigator 才是生产的常驻实例**
     * （`BrowserScreen` 内部那个只在"没人传 navigator"时兜底 —— 单测 / `@Preview`）。
     * 若只保住 BrowserScreen 那一处，真机上跑的是没边界的那一个，**症状与完全没做一样**。
     */
    @Test
    fun `the nav host resolver is built from the session facts`() {
        val source = sanitize(read(Sources.APP_NAV_HOST))
        val call: String = callsOf(source, "DualPaneNavigator(").firstOrNull()
            ?: run {
                assertTrue("AppNavHost 里找不到 DualPaneNavigator( 构造", false)
                ""
            }
        assertTrue(
            buildString {
                appendLine("AppNavHost 传给 navigator 的 resolver 不是 `RemoteBoundary.RootResolver { … }`：")
                appendLine("  " + call.trim().replace(Regex("\\s+"), " ").take(300))
                appendLine()
                appendLine("它必须从**会话事实**算根（`RemoteSessions.rootOf(configId)`），")
                appendLine("也就是：根 = 这次连接实际开放的根，而不是字符串 `/`。")
                appendLine("用户原话：「边界是该连接**实际对用户开放的远端根**，不一定是字符串 `/`」。")
            },
            call.contains("RemoteBoundary.RootResolver"),
        )
        // 且必须真的问 RemoteSessions（而不是凭 configId 猜一个根）
        assertTrue(
            "AppNavHost 的 resolver 没有问 `RemoteSessions.rootOf(...)` —— " +
                "那说明根不是从会话事实来的（会影响「实际开放的根」这一语义）",
            call.contains("RemoteSessions.rootOf"),
        )
    }

    // ---------------------------------------------------------------- 辅助

    private object Sources {
        const val APP_NAV_HOST = "com/cufiles/ui/AppNavHost.kt"
        const val BROWSER_SCREEN = "com/cufiles/ui/browser/BrowserScreen.kt"
    }

    /**
     * 读 `src/main/kotlin` 下的源文件。
     *
     * `user.dir` 在本工程单测里是 `app/`（与 [NavHostWiringGuardTest] 同口径），
     * 但也可能是仓库根 —— 两处都试。
     */
    private fun read(relative: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(File(cwd, "src/main/kotlin"), relative),
            File(File(cwd, "app/src/main/kotlin"), relative),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue(
            "找不到源文件 $relative；试过：" + candidates.joinToString { it.absolutePath },
            hit != null,
        )
        return hit!!.readText()
    }
}
