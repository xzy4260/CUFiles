package com.cufiles.ui

import com.cufiles.ui.Route.Browser
import com.cufiles.ui.Route.Grant
import com.cufiles.ui.Route.Settings
import com.cufiles.ui.Route.Welcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 返回栈（1.4.0 用户第 ④ 条）的纯函数契约测试。
 *
 * ## 为什么这条测试值得存在
 *
 * 用户报的 bug 原话是：「还有返回没做好，返回后**直接到主界面**了，而不是上一次界面」。
 * 根因不是某一处写错，而是**结构上没有栈** —— 于是每个子页的返回只能写死一个目标，
 * 而写死的那个目标恰好就是"主界面"。
 *
 * 因此这里钉的不是"某一行代码"，而是**"栈能不能表达上一次界面"**这件事本身：
 * `[Browser, Settings]` 弹一次必须得到 `[Browser]`、`[Browser, Settings, About]`
 * 弹一次必须得到 `[Browser, Settings]`（而不是浏览器）。
 *
 * 这些断言是**先写测试后改实现**的那一类：它们不需要 Compose 运行时，
 * 所以每次改导航层都会跑，而真机手点的成本是每次三分钟。
 */
class NavBackStackTest {
    @Test fun `the license reader has a bundled text for every listed component`() {
        val groups = com.cufiles.ui.settings.licenseGroups
        val entries = groups.values.flatten()
        assertEquals(entries.size, entries.map { it.name }.distinct().size)
        val assets = listOf("src/main/assets/licenses", "app/src/main/assets/licenses")
            .map { java.io.File(it) }.first { it.isDirectory }
        val files = entries.flatMap { it.assets.toList() }.toSet()
        assertEquals(assets.listFiles()!!.filter { it.extension == "txt" }.map { it.nameWithoutExtension }.toSet(), files)
        for (file in files) assertTrue(file, assets.resolve("$file.txt").readText().isNotBlank())
        assertTrue(navForward(Route.About, Route.Licenses))
        assertFalse(navForward(Route.Licenses, Route.About))
    }


    @Test
    fun `push appends and keeps the previous page underneath`() {
        val stack = NavBackStack.push(NavBackStack.push(emptyList(), Browser), Settings)
        assertEquals(listOf(Browser, Settings), stack)
        assertEquals(Browser, stack[stack.lastIndex - 1])
    }

    @Test
    fun `push of the same route twice does not stack duplicates`() {
        // 连点两次侧栏齿轮：栈里不能出现两个 Settings，否则用户要按两次返回才退得出。
        val once = NavBackStack.push(listOf(Browser), Settings)
        val twice = NavBackStack.push(once, Settings)
        assertEquals(listOf(Browser, Settings), twice)
        assertTrue(once === twice || once == twice)
    }

    @Test
    fun `push on an empty stack creates a single page stack`() {
        assertEquals(listOf(Welcome), NavBackStack.push(emptyList<Route>(), Welcome))
    }

    @Test
    fun `pop returns to the previous interface not to the browser`() {
        // 用户原话的核心：从子页退回来的是**它上面那一页**，不是写死的浏览器。
        // 这里用第三个具体页（「关于」在 1.3.0 由设置页负责人新增）演示三层：
        // 无论中间插多少层，弹一次只退一层。
        val threeDeep: List<String> = listOf("browser", "settings", "about")
        assertEquals(listOf("browser", "settings"), NavBackStack.pop(threeDeep))
    }

    @Test
    fun `pop from a two page stack lands on the browser`() {
        assertEquals(listOf(Browser), NavBackStack.pop(listOf(Browser, Settings)))
    }

    @Test
    fun `pop on the root page is a no-op so callers can fall back to exit`() {
        // 栈只剩根页 = 已经到顶层：浏览器据此走「再按一次退出」，而不是弹成空栈。
        assertEquals(listOf(Browser), NavBackStack.pop(listOf(Browser)))
        assertEquals(emptyList<Route>(), NavBackStack.pop(emptyList<Route>()))
        assertFalse(NavBackStack.canGoBack(listOf(Browser)))
        assertTrue(NavBackStack.canGoBack(listOf(Browser, Settings)))
    }

    @Test
    fun `resetTo drops the whole history`() {
        // 引导流程走完进浏览器 = 换根；用户在浏览器顶层按返回绝不能回到授权页。
        val onboarding = listOf(Welcome, Grant)
        assertEquals(listOf(Browser), NavBackStack.resetTo(onboarding, Browser))
        assertEquals(listOf(Welcome), NavBackStack.resetTo(listOf(Browser, Settings), Welcome))
    }

    @Test
    fun `current is the top of the stack`() {
        assertEquals(Settings, NavBackStack.current(listOf(Browser, Settings)))
        assertNull(NavBackStack.current(emptyList<Route>()))
    }

    @Test
    fun `restore falls back when the snapshot is empty`() {
        // rememberSaveable 首次没有存档时必须落到 initialRoute，而不是空栈。
        assertEquals(listOf(Browser), NavBackStack.restore(emptyList(), Browser))
        assertEquals(
            listOf(Browser, Settings),
            NavBackStack.restore(listOf(Browser, Settings), Welcome),
        )
    }

    @Test
    fun `route keys round trip through the saver`() {
        // RouteStackSaver 只存 key 字符串；这里钉住 fromKey 的双向一致性，
        // 否则进程重建后栈会全部折成 Welcome（= 用户被迫重走引导）。
        //
        // 清单是显式的（不是 `entries`）：`Route` 是 `sealed interface`，没有
        // 枚举那样的 `entries`。新增路由时**请把 key 加到这里** —— 漏加的后果
        // 正是"进程重建后回到欢迎页"，而那种 bug 极难在真机上复现。
        // 1.3.0 用户第 ② 条新增 `Route.About`（关于独立子页）——由 settings-engineer
        // 按 nav-engineer 的交接口径补进这份显式清单（漏加 = 进程重建后栈还原
        // 覆盖不到新页，且测试不会失败）。
        listOf(Welcome, Grant, Browser, Settings, Route.About, Route.Licenses, Route.Notices, Route.Editor, Route.FontViewer, Route.MediaViewer, Route.HtmlPreview).forEach { route ->
            assertEquals("Route.${route.key} 的 key → Route 往返失败", route, Route.fromKey(route.key))
        }
        assertEquals("未知 key 必须折成欢迎页，不能抛", Welcome, Route.fromKey("nope"))
        assertEquals(Welcome, Route.fromKey(null))
    }

    @Test
    fun `walking the actual user timeline goes back one step at a time`() {
        // 模拟真机动作序列：侧栏 → 设置 → 关于 → 返回 → 返回 → 顶层再按一次。
        var stack: List<Route> = listOf(Browser)
        stack = NavBackStack.push(stack, Settings)
        assertEquals(Settings, NavBackStack.current(stack))

        stack = NavBackStack.pop(stack)
        assertEquals("返回必须回浏览器", Browser, NavBackStack.current(stack))

        stack = NavBackStack.pop(stack)
        assertEquals("再返回必须回浏览器", Browser, NavBackStack.current(stack))

        assertFalse("到根页后不再能弹栈（交给退出确认）", NavBackStack.canGoBack(stack))
        assertEquals(stack, NavBackStack.pop(stack))
    }
}
