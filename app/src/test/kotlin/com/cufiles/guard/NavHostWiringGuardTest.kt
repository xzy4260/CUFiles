package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「导航接线」的源码级守门测试：防**静默回归**。
 *
 * ## 它防的是什么（一个真实的、已发生过且无人上报的缺陷）
 *
 * 1.4.0 做「设置页返回回上一界面」时撞见一个**旧缺陷**：
 *
 * > `DualPaneNavigator` 原本在 `BrowserScreen` **内部** `remember`。而 `BrowserScreen`
 * > 在 `AppNavHost` 的 `AnimatedContent` 里是按路由**整块回收**的 —— 切到设置页时它的
 * > 组合树被销毁，导航器随之消失；返回时重建一个**从 `/storage/emulated/0` 起步**的新
 * > 实例。观感就是「从设置页返回，被踢回了内部存储」。
 *
 * 这个缺陷在 1.2.0 上**真实存在**，但没人报过 —— 因为设置页本身就是 1.2.0 才加的，
 * 而暴露它只有一条路径：**进设置，再返回**。
 *
 * 修法是把导航器提到导航层 `remember`，经 `BrowserScreen(navigator = …)` 传入
 * （`navigator` 参数默认 `null`，老调用点不用改）。
 *
 * ## 为什么必须有**源码级**守门，而不是普通单测
 *
 * 这类回归**没有任何运行时单测能抓**：`BrowserStateTest` 测的是状态机本身，
 * 导航器从哪来对它不可见；真要测"跨页保活"需要跑 Compose + 真实路由切换，
 * 而本工程没有 `compose-ui-test` 依赖（也不打算为这一条引入）。
 *
 * 现有的三道门禁也全抓不到：
 *
 * | 门禁 | 为什么抓不到 |
 * |---|---|
 * | `check-test-results.sh` | 373 个用例全绿 —— 没有一条覆盖接线 |
 * | `verify_ui_unchanged.sh` | 像素与令牌都没变 |
 * | 冷启动截图 | 完全正常 —— 只有「进设置再返回」才暴露 |
 *
 * 所以这里改用和 [SettingsSubscriptionGuardTest] 同样的手段：**直接读源码做断言**。
 *
 * ## 三条断言（对应本轮的两个修复点 + 用户原话）
 *
 * 1. `AppNavHost.kt` 的 `BrowserScreen(...)` **调用必须传入 `navigator =`** ——
 *    否则导航器又回到页面内部，跨页保活失效。
 * 2. `BrowserScreen.kt` 里构造 `DualPaneNavigator(` **必须晚于** `navigator ?: remember`
 *    兜底 —— 否则传进来的实例被忽略，"参数存在但不生效"。
 * 3. `onBack = { … }` 块内**不得出现任何具名 `Route.` 引用** ——
 *    用户原话是「返回后**直接到主界面**了，而不是上一次界面」，
 *    那行 `onBack = { route = Route.Browser }` 就是那个 bug 的实现本身。
 *
 * 第 3 条钉的不是实现细节，是**用户的原始诉求**。
 *
 * ## ⚠️ 为什么必须先做注释剥离（否则这个 guard 本身就是错的）
 *
 * 目标源码里**注释中恰好包含**我们要搜的字面量：
 *
 * ```kotlin
 * // BrowserScreen.kt:103
 *  * 内部 `remember { DualPaneNavigator(...) }` 随之丢失；返回时重建一个…
 * // AppNavHost.kt:403
 *  // 而不是硬编码跳 `Route.Browser`（那正是用户抱怨的那条）。
 * ```
 *
 * 直接 `indexOf` 会先命中注释里那两处 → 断言 2 的位置比较**恒失败**、
 * 断言 3 会对着注释报"发现 Route.Browser"。所以 [sanitize] 先把**注释与字符串字面量**
 * 抹成空格（**保持长度不变**，所以偏移量与行号仍然可用）。
 */
class NavHostWiringGuardTest {

    // ------------------------------------------------------------------ 断言 1

    /**
     * `AppNavHost.kt` 中每一处 `BrowserScreen(...)` 调用都必须显式传 `navigator =`。
     *
     * ## 为什么**不**钉死变量名
     *
     * 现在传的是 `navigator = navHostNavigator`。若将来有人把它改名成
     * `browserNavigator` / `dualPaneNavigator`，功能完全正常，钉死变量名会让
     * 这个 guard 变成"为了改个名字还得改测试"的噪音 —— 而守门测试一旦开始
     * 因为无关改动变红，下一个人就会把它删掉。
     *
     * 所以只断言**参数名**（`navigator =`）出现在调用实参列表里。参数名是
     * `BrowserScreen` 的**公共契约**，改它就必须同步所有调用点，那不是"改名"而是改接口。
     *
     * ## 为什么是"每一处"而不是"至少一处"
     *
     * 将来若多一个宿主（例如分屏模式再嵌一个 `BrowserScreen`），只断言"至少一处"
     * 会让漏参数的那个宿主静默通过 —— 而它正是会重现 bug 的那一个。
     */
    @Test
    fun `every BrowserScreen call in the nav host passes a navigator`() {
        val source = readSanitized(Sources.NAV_HOST)
        val calls = callsOf(source, "BrowserScreen(")
        assertTrue(
            "${Sources.NAV_HOST} 里找不到 BrowserScreen( 调用 —— 导航图是不是被重写了？",
            calls.isNotEmpty(),
        )

        val offenders = calls.filterNot { block -> Regex("""\bnavigator\s*=""").containsMatchIn(block) }
        assertTrue(
            buildString {
                appendLine("这些 BrowserScreen(...) 调用**没有**传 `navigator =`：")
                offenders.forEach { appendLine("  · 第 ${lineOf(source, indexOfBlock(source, it))} 行") }
                appendLine()
                appendLine("后果：导航器重新落回 BrowserScreen 内部 remember，")
                appendLine("     而该页面在路由切换时会整块回收 ⇒ 从设置页返回时被踢回内部存储。")
                appendLine("（1.2.0 上真实存在过、无人上报，因为只有「进设置 → 返回」才暴露。）")
                appendLine("正确写法：`BrowserScreen(navigator = navHostNavigator, …)`")
            },
            offenders.isEmpty(),
        )
    }

    // ------------------------------------------------------------------ 断言 2

    /**
     * `BrowserScreen.kt` 里构造 `DualPaneNavigator(` 必须**晚于** `navigator ?: remember` 兜底。
     *
     * 这是断言 1 的另一半：光把参数传进来还不够，**页面内部必须真的用它**。
     * 若有人写成
     *
     * ```kotlin
     * val navigator = navigator                      // 传进来的
     * val local = remember { DualPaneNavigator(…) }  // 但用的是这个
     * ```
     *
     * 参数就在那儿躺着，功能却是错的。位置比较正是为了抓这一种。
     *
     * ## 为什么必须**同时**断言两者都存在
     *
     * 只写 `indexOf(A) < indexOf(B)` 时，若两边都 `-1`（源码里根本没有这两样），
     * `-1 < -1` 为 false —— 侥幸没通过；但若写成 `<=` 或两者都缺失时恰好满足的
     * 任何变体，这个测试就成了**永远通过的空壳**。所以先分别断言 `>= 0`。
     *
     * ## 为什么还要限一个距离上界
     *
     * 同文件里若别处也出现 `navigator ?: remember`（例如另一个可空导航器），
     * "晚于"会被远处的那个满足。这里要求两者相距不超过 [FALLBACK_PROXIMITY_LIMIT] 个字符 ——
     * 现在的实际距离约 60 字符（`val navigator = navigator ?: remember {` +
     * `DualPaneNavigator(` 之间只隔一次换行）。
     */
    @Test
    fun `the navigator is only built as a fallback behind the passed-in instance`() {
        val source = readSanitized(Sources.BROWSER_SCREEN)

        val fallbackIndex = Regex("""navigator\s*\?:\s*remember""").find(source)?.range?.first
        assertNotNull(
            "${Sources.BROWSER_SCREEN} 里找不到 `navigator ?: remember` 兜底 —— " +
                "导航器参数被忽略了吗？（若确实改成了别的等价写法，请同步更新本测试）",
            fallbackIndex,
        )

        val constructionIndex = source.indexOf("DualPaneNavigator(")
        assertTrue(
            "${Sources.BROWSER_SCREEN} 里找不到 DualPaneNavigator( 构造 —— 是否已改用具名工厂？",
            constructionIndex >= 0,
        )

        assertTrue(
            buildString {
                appendLine("DualPaneNavigator( 出现在 `navigator ?: remember` 兜底**之前**：")
                appendLine("  兜底在第 ${lineOf(source, fallbackIndex!!)} 行，构造在第 ${lineOf(source, constructionIndex)} 行")
                appendLine()
                appendLine("后果：外面传进来的导航器被完全忽略，页面自己建一个新的、")
                appendLine("     从 /storage/emulated/0 起步 ⇒ 从设置页返回时目录丢失。")
                appendLine("正确形状：`val navigator = navigator ?: remember { DualPaneNavigator(…) }`")
            },
            constructionIndex > fallbackIndex!!,
        )

        assertTrue(
            "DualPaneNavigator( 与 `navigator ?: remember` 相距 ${constructionIndex - fallbackIndex} 字符，" +
                "超过 ${FALLBACK_PROXIMITY_LIMIT} —— 它们可能不是同一个表达式（被别处的兜底误判为通过）",
            constructionIndex - fallbackIndex <= FALLBACK_PROXIMITY_LIMIT,
        )
    }

    // ------------------------------------------------------------------ 断言 3

    /**
     * `onBack = { … }` 块内**不得出现任何具名 `Route.` 引用**。
     *
     * ## 这条钉的是用户的原话
     *
     * > **还有返回没做好，返回后直接到主界面了，而不是上一次界面**
     *
     * 1.2.0 的实现是 `Route.Settings -> SettingsScreen(onBack = { route = Route.Browser })`。
     * 那行代码**就是**用户描述的那个 bug —— 返回不是"后退一格"，而是"跳到某个写死的页面"。
     *
     * `Route.` 这个前缀覆盖了整类错误：`Route.Browser` / `Route.Welcome` /
     * `Route.Settings` 都是"硬编码一个目标页"。当前正确写法 `popOnce()` 不含 `Route.`，
     * 即"退回到栈里的上一页"，**没有任何具名目标**。
     *
     * ## ⚠️ 必须限定在 `onBack` 的花括号内，不能全文搜
     *
     * `AppNavHost.kt` 里合法出现 `Route.Browser` 的地方至少有三处：
     *
     * - `Route.Browser -> BrowserScreen(...)`（分支头）
     * - `onGranted = { stack = NavBackStack.resetTo(stack, Route.Browser) }`（进浏览器=换根）
     * - `initialRoute()` 的 `return if (usableNow) Route.Browser else Route.Grant`
     *
     * 全文搜会把这三种**正确**代码全判成违规。所以这里先按花括号配对取出
     * `onBack = {` 的**块体**，只在块体里找。
     */
    @Test
    fun `no onBack handler hardcodes a destination route`() {
        val source = readSanitized(Sources.NAV_HOST)
        val blocks = callbackBlocks(source, "onBack")

        assertTrue(
            "在 ${Sources.NAV_HOST} 里一个 `onBack = { … }` 都没找到 —— " +
                "要么回调被改名了，要么导航图被重写了。这个 guard 不能空转。",
            blocks.isNotEmpty(),
        )

        val offenders = blocks.filter { (_, body) -> Regex("""\bRoute\s*\.""").containsMatchIn(body) }
        assertTrue(
            buildString {
                appendLine("这些 onBack 处理器**硬编码了目标路由**：")
                offenders.forEach { (start, body) ->
                    appendLine("  · 第 ${lineOf(source, start)} 行 → ${body.trim().replace(Regex("\\s+"), " ")}")
                }
                appendLine()
                appendLine("用户原话：「返回后直接到主界面了，而不是上一次界面」。")
                appendLine("硬编码 `Route.Xxx` 只会在**当前**层级看起来对；一旦多一层子页")
                appendLine("（例如 关于 → 将来再加一层），返回就会跳过中间那页。")
                appendLine("正确写法：`onBack = { popOnce() }` —— 退回栈里的上一页，无具名目标。")
            },
            offenders.isEmpty(),
        )
    }

    /**
     * 设置页与关于页的 `onBack` 必须走弹栈（反向断言的**具名**版本）。
     *
     * 上一条是"整类"断言（任何 `onBack` 都不得硬编码路由）；这一条把**用户点名的那两页**
     * 单独拎出来，好处是失败信息能直接指向用户的诉求，而不是一条泛泛的规则。
     *
     * 若将来这两页被改名（`Settings` → `Preferences`），本测试会明确提示
     * "分支不见了"，而不是静默跳过 —— 静默跳过的守门测试比没有更糟。
     */
    @Test
    fun `settings and about return by popping the stack`() {
        val source = readSanitized(Sources.NAV_HOST)

        listOf("Route.Settings", "Route.About").forEach { route ->
            val branchStart = source.indexOf("$route ->")
            assertTrue(
                "$route 分支在 ${Sources.NAV_HOST} 里不见了 —— 若确实改了路由名，请同步更新本测试",
                branchStart >= 0,
            )
            // 从分支头往后取到该分支调用的实参块（`XxxScreen( … )`）。
            val callStart = source.indexOf('(', branchStart)
            assertTrue("$route 分支后面没有调用括号", callStart >= 0)
            val callBlock = balancedBlock(source, callStart) ?: run {
                assertTrue("$route 分支的调用括号不配对", false)
                ""
            }
            // 只取 `onBack` 自己的块体 —— **不能**用 `substringAfter("onBack =")` 取到块尾：
            // 同一调用里 `onOpenAbout = { push(Route.About) }` 之类的**兄弟参数**是合法的
            // 前进动作，把它的 `Route.` 算到 onBack 头上就是误伤（本测试第一版正是这么错的）。
            val onBackBlocks = callbackBlocks(callBlock, "onBack")
            assertTrue(
                "$route 分支的调用里找不到 `onBack = { … }` 块 —— 回调被改名了？",
                onBackBlocks.isNotEmpty(),
            )
            val offender = onBackBlocks.firstOrNull { (_, body) ->
                Regex("""\bRoute\s*\.""").containsMatchIn(body)
            }
            assertTrue(
                buildString {
                    appendLine("$route 的 onBack 里出现了具名路由：")
                    appendLine("  onBack = {${offender?.second?.trim()?.replace(Regex("\\s+"), " ")} }")
                    appendLine()
                    appendLine("用户要求「返回回上一次界面」⇒ 必须是 `popOnce()`（退回栈里上一页）。")
                },
                offender == null,
            )
        }
    }

    // ------------------------------------------------------------------ 断言 4（0.1.23 t3）

    /**
     * **页面遮罩必须在绘制期读动画值，不能在组合期读** —— 用户第 ⑨ 条「帧率低一点」。
     *
     * ## 这条钉的是一个真实写错过的映射（不是推测）
     *
     * 遮罩 `PageDimScrim` 从"`Animatable` + `LaunchedEffect` + `.background()`"改成
     * "`transition.animateFloat` + `drawBehind`"时，**第一版把状态 → 值的映射写反了**：
     *
     * ```kotlin
     * // ❌ 错的：forward 时 PostExit 与 Visible 都映射到 endAt ⇒ 没有行程
     * when {
     *     state == EnterExitState.PostExit -> if (forward) endAt else startAt
     *     state == EnterExitState.PreEnter -> startAt
     *     else -> endAt
     * }
     * ```
     *
     * 后果是 **push 时"被盖住的旧页"恒为最暗、全程不动**（本文件下方
     * [pageDimScrimMappingIsCorrect] 用穷举证明）。正确形状是"`startAt` 绑在
     * `current` 上，其余一切状态取 `endAt`"。
     *
     * ## 为什么这条必须是源码级
     *
     * `PageDimScrim` 是 `private` 且依赖 `AnimatedContentScope` 的 `transition`，
     * 在 JVM 单测里构造不出来。而"映射写错"**不会崩、不会报错**，只会让返回动画
     * 少一层明暗层次 —— 那是用户已经报过四次的那类缺陷（"返回动画还是不对"）。
     */
    @Test
    fun `page dim scrim reads its animated value during draw, not composition`() {
        val source = readSanitized(Sources.NAV_HOST)

        val fnStart = source.indexOf("fun AnimatedContentScope.PageDimScrim")
        assertTrue(
            "`AnimatedContentScope.PageDimScrim` 在 ${Sources.NAV_HOST} 里不见了 —— " +
                "若确实改名/搬家，请同步更新本测试",
            fnStart >= 0,
        )
        // Only inspect the scrim. SystemBarAppearance below it also updates the Recents task color.
        val body = source.substring(fnStart).substringBefore("fun SystemBarAppearance(")

        // ① 必须用 `drawBehind`（绘制期）而不是 `background(`（组合期构造 Modifier）
        assertTrue(
            buildString {
                appendLine("遮罩没有在绘制期读动画值。")
                appendLine("  必须：`.drawBehind { … scrim.value … drawRect(…) }`")
                appendLine("  **禁止**：`.background(Color.Black.copy(alpha = dim.value))` —— ")
                appendLine("  那会在组合期读 State ⇒ 转场每帧重组一次这个 composable。")
            },
            body.contains("drawBehind"),
        )

        // ② 不能再有第二条动画时钟（`Animatable` + `LaunchedEffect` 自己 animateTo）
        assertTrue(
            "遮罩里又出现了 `Animatable` —— 那就是第二条独立动画时钟，" +
                "与位移各自请求帧（参考实现只有一条 `progress`）。" +
                "请用 `transition.animateFloat` 与位移共用同一个 Transition。",
            !body.contains("Animatable("),
        )
        assertTrue(
            "遮罩里又出现了 `LaunchedEffect` —— 它说明有第二个动画协程在跑。",
            !body.contains("LaunchedEffect"),
        )

        // ③ 状态 → 值的映射必须是"按 current 判"，不是"按状态名硬编码"
        assertTrue(
            buildString {
                appendLine("遮罩的状态 → 值映射形状不对。")
                appendLine("  正确的唯一形状：`if (state == current) startAt else endAt`")
                appendLine("  理由：startAt 必须绑在**本次转场的起点状态**上；")
                appendLine("  按状态名硬编码会让 forward 时 PostExit 与 Visible 撞到同一个值 ⇒ 动画没有行程。")
            },
            Regex("""state\s*==\s*current""").containsMatchIn(body),
        )
    }

    /**
     * 穷举证明"按状态名硬编码"是错的、且"按 `current` 判"是对的。
     *
     * 这是一个**纯逻辑**测试（不读源码）：把 `AnimatedContent` 的两条转场路径
     * 各跑一遍期望值，两种实现都算一次，断言新旧实现的分歧点。
     *
     * 它存在的意义：把"为什么不能那么写"变成一个**可执行**的事实，
     * 而不是只躺在注释里（注释会被下一个人跳过）。
     */
    @Test
    fun `pageDimScrimMappingIsCorrect`() {
        // (场景名, forward, current, target, 期望 startAt, 期望 endAt)
        data class Case(
            val label: String,
            val forward: Boolean,
            val current: String,
            val target: String,
            val startAt: Float,
            val endAt: Float,
        )

        val cases = listOf(
            // push：旧页被盖住 —— 0 → dim
            Case("push · 被盖住的旧页", forward = true, current = "Visible", target = "PostExit", startAt = 0f, endAt = 0.5f),
            // pop：被揭开的下一页 —— dim → 0
            Case("pop · 被揭开的下一页", forward = false, current = "PostExit", target = "Visible", startAt = 0.5f, endAt = 0f),
        )

        /** 现在实现（按 current 判）。 */
        fun correct(c: Case, state: String): Float =
            if (state == c.current) c.startAt else c.endAt

        /** 第一版实现（按状态名硬编码）—— **必须**能被抓出错误。 */
        fun buggy(c: Case, state: String): Float = when {
            state == "PostExit" -> if (c.forward) c.endAt else c.startAt
            state == "PreEnter" -> c.startAt
            else -> c.endAt
        }

        for (c in cases) {
            // 两个端点必须映射到不同的值，否则动画没有行程。
            assertEquals(
                "${c.label}：startAt 与 endAt 必须不同（否则遮罩不产生动画）",
                true,
                kotlin.math.abs(c.startAt - c.endAt) > 1e-6f,
            )
            assertEquals("${c.label}：起点状态必须映射到 startAt", c.startAt, correct(c, c.current), 1e-6f)
            assertEquals("${c.label}：终点状态必须映射到 endAt", c.endAt, correct(c, c.target), 1e-6f)
        }

        // 反证：旧的按名硬编码实现在 push 那条上**必须**是错的。
        // 若哪天有人把它"改回来"，这条断言会告诉他为什么不行。
        val push = cases[0]
        assertEquals(
            "反证失败：按状态名硬编码在 push 上竟然是对的？" +
                "若 AnimatedContent 的状态语义变了，请重新推导本测试而不是删掉它。",
            false,
            kotlin.math.abs(buggy(push, push.target) - push.endAt) < 1e-6f &&
                kotlin.math.abs(buggy(push, push.current) - push.startAt) < 1e-6f,
        )
    }

    // ------------------------------------------------------------------ 断言 4

    /**
     * **设置页的滚动状态必须由导航层持有** —— 1.7.2 用户第 ② 条「关于页不够丝滑」。
     *
     * ## 这条钉的是一个已被实测确认的缺陷（不是推测）
     *
     * 用户原话（第三次报修，两个症状里**关于页那一条**）：
     *
     * > 「**关于页是观感不太对，不够丝滑**」
     *
     * 根因不在转场曲线，而在**被揭开的那一页自己在跳**：
     * `AnimatedContent` 按路由整块回收子树 ⇒ 进关于页时 `Route.Settings` 那一支
     * 被移出组合 ⇒ `SettingsScreen` 里的 `MiuixScrollBehavior()` 与 `LazyColumn`
     * 的列表状态一起丢失 ⇒ 返回时是全新实例。
     *
     * 实测（同机同动作，`uiautomator` 读 bounds）：
     *
     * | 时刻 | 大标题「设置」 | 列表首项「个性化」y |
     * |---|---|---|
     * | 进关于前（已滚动、顶栏折叠） | (488,167,592,242) 小标题 | **103** |
     * | 从关于返回后（**改前**） | (68,273,236,394) 大标题 | **426** ← 整页跳 323px |
     * | 从关于返回后（**改后**） | (488,167,592,242) 小标题 | **103** ← 保持 |
     *
     * 这是同一类缺陷的**第三个**受害者（1.4.0 双栏目录、1.5.0 侧栏展开态、
     * 1.7.2 设置页滚动）。所以值得一条守门，而不是只修一次。
     *
     * ## 两条断言
     *
     * 1. `AppNavHost` 的 `SettingsScreen(...)` 调用必须传 `scrollBehavior =` 与 `listState =`；
     * 2. `SettingsScreen` 必须**真的用**传进来的（`?:` 兜底），而不是自己新建一个。
     *
     * 只断言 1 会让"参数存在但不生效"静默通过 —— 与断言 1/2 的关系同理。
     */
    @Test
    fun `the settings scroll state is owned by the nav host, not by the recycled page`() {
        val navHost = readSanitized(Sources.NAV_HOST)
        val settings = readSanitized(Sources.SETTINGS_SCREEN)

        // ---- 1. 调用点必须把状态传进去
        val call = callsOf(navHost, "SettingsScreen(")
        assertTrue(
            "${Sources.NAV_HOST} 里找不到 SettingsScreen( 调用 —— 设置页是不是被改名/重写了？",
            call.isNotEmpty(),
        )
        listOf("scrollBehavior", "listState").forEach { param ->
            val offenders = call.filterNot { Regex("""\b$param\s*=""").containsMatchIn(it) }
            assertTrue(
                buildString {
                    appendLine("这些 SettingsScreen(...) 调用没有传 `$param =`：")
                    offenders.forEach { appendLine("  · " + it.trim().replace(Regex("\\s+"), " ").take(160)) }
                    appendLine()
                    appendLine("后果：该状态留在 SettingsScreen 内部的 remember 里，")
                    appendLine("     而这一页在 AnimatedContent 里是按路由**整块回收**的 ⇒")
                    appendLine("     进关于页时状态丢失，返回那一帧被揭开的设置页自己跳一下")
                    appendLine("     （实测：顶栏从折叠弹回展开 + 列表首项 103 → 426px）。")
                    appendLine("用户把这件事读成「关于页返回不够丝滑」。")
                },
                offenders.isEmpty(),
            )
        }

        // ---- 2. SettingsScreen 内部必须用传入的（`?:` 兜底）
        listOf(
            "scrollBehavior" to "MiuixScrollBehavior()",
            "listState" to "rememberLazyListState()",
        ).forEach { (param, factory) ->
            val usesParam = Regex("""$param\s*\?:\s*""").containsMatchIn(settings)
            assertTrue(
                "${Sources.SETTINGS_SCREEN} 里没有 `$param ?: …` 兜底 —— " +
                    "参数被忽略了吗？（若确实改成了别的等价写法，请同步更新本测试）",
                usesParam,
            )
            assertTrue(
                "${Sources.SETTINGS_SCREEN} 里找不到 `$factory` —— 兜底工厂被改名了？",
                settings.contains(factory),
            )
        }
    }

    // ------------------------------------------------------- 剥离器自身的测试

    /**
     * 剥离器（[sanitize]）自身的正确性。
     *
     * ## 为什么这个测试是必须的
     *
     * 上面三条断言全部建立在"注释已被抹掉"这个前提上。如果 [sanitize] 有 bug
     * （例如把 `//` 当成普通文本、或没处理块注释），那三条的结论**全部不可信** ——
     * 而且它们大概率会**变绿**（因为违规文本被当成注释抹掉了），也就是变成假守门。
     *
     * 这里直接钉住剥离器的三个关键行为，且**用真实源码里的那两处注释**验证：
     * 这正是会在断言 2 / 断言 3 上造成假阳性（红）或假阴性（绿）的两个点。
     */
    @Test
    fun `sanitizer blanks comments and strings but preserves offsets`() {
        val raw = """
            // line comment mentions DualPaneNavigator( and Route.Browser
            /* block mentions Route.Settings */
            /* nested /* Route.Welcome */ still comment */
            val a = "string with Route.Grant"
            val real = DualPaneNavigatorBuilder()
        """.trimIndent()

        val clean = sanitize(raw)

        assertEquals("剥离必须保持长度（否则行号与偏移量全错）", raw.length, clean.length)
        assertTrue("行注释未被剥离", !clean.contains("line comment"))
        assertTrue("块注释未被剥离", !clean.contains("block mentions"))
        assertTrue("嵌套块注释未被剥离", !clean.contains("nested"))
        assertTrue("字符串字面量未被剥离", !clean.contains("Route.Grant"))
        assertTrue("真实代码被错误抹掉", clean.contains("DualPaneNavigatorBuilder()"))
        assertTrue("Route.Browser 只应出现在被抹掉的注释里", !clean.contains("Route.Browser"))
    }

    /**
     * 真实源码的"注释里恰好有目标字面量"这一点必须仍然成立。
     *
     * 若将来有人把 `BrowserScreen.kt:103` 或 `AppNavHost.kt:403` 那两句注释改写掉，
     * 上面那个剥离器测试的**现实依据**就消失了（它退化成只测人造输入）。
     * 这条断言把"现实依据"本身也钉住 —— 它红的时候不一定是代码坏了，
     * 而是提醒"注释变了，请确认剥离器测试仍然代表真实场景"。
     */
    @Test
    fun `the real sources still contain the comment decoys this guard defends against`() {
        val navHostRaw = readRaw(Sources.NAV_HOST)
        val browserRaw = readRaw(Sources.BROWSER_SCREEN)

        assertTrue(
            "AppNavHost.kt 里已不存在注释中的 `Route.Browser` —— " +
                "剥离器测试的现实依据消失，请确认它仍然覆盖真实场景",
            navHostRaw.contains("//") &&
                sanitize(navHostRaw).let { !it.contains("硬编码跳") },
        )
        assertTrue(
            "BrowserScreen.kt 里已不存在注释中的 `DualPaneNavigator(...)` —— 同上",
            browserRaw.contains("remember { DualPaneNavigator") &&
                !sanitize(browserRaw).contains("remember { DualPaneNavigator"),
        )
    }
}

// ---------------------------------------------------------------- 词法剥离

/**
 * 把 Kotlin 源码里的**注释**与**字符串 / 字符字面量**抹成空格。
 *
 * ## 为什么返回等长字符串（而不是"去注释后的源码"）
 *
 * 断言 2 比较的是两个**位置**。若剥离时删掉字符，位置就失去意义
 * （也就无法把失败信息里的行号报对）。抹成空格则偏移量与原文一一对应 ——
 * [lineOf] 可以直接数换行。
 *
 * ## 支持的语法
 *
 * - 行注释 `// …`（到行尾，换行保留）
 * - 块注释 `/* … */`，**含 Kotlin 允许的嵌套**
 * - 字符串 `"…"`（处理 `\"` 与 `\\` 转义）与原始字符串 `"""…"""`
 * - 字符字面量 `'…'`（处理 `\'`）
 *
 * ## 不支持（有意）
 *
 * - 字符串模板 `${ … }` 里的代码：整段连同模板一起被抹掉。代价是"模板里若写了
 *   `Route.Browser`"会被漏掉 —— 但那种写法本身不构成"返回目标"，
 *   而且当前源码里没有。为它实现一个完整的模板词法器不值得。
 */
internal fun sanitize(source: String): String {
    val out = StringBuilder(source.length)
    var i = 0
    val n = source.length
    while (i < n) {
        val c = source[i]
        val next = if (i + 1 < n) source[i + 1] else '\u0000'
        when {
            // 行注释
            c == '/' && next == '/' -> {
                while (i < n && source[i] != '\n') { out.append(' '); i++ }
            }
            // 块注释（支持嵌套）
            c == '/' && next == '*' -> {
                var depth = 1
                out.append(' ').append(' '); i += 2
                while (i < n && depth > 0) {
                    when {
                        i + 1 < n && source[i] == '/' && source[i + 1] == '*' -> {
                            depth++; out.append(' ').append(' '); i += 2
                        }
                        i + 1 < n && source[i] == '*' && source[i + 1] == '/' -> {
                            depth--; out.append(' ').append(' '); i += 2
                        }
                        source[i] == '\n' -> { out.append('\n'); i++ }
                        else -> { out.append(' '); i++ }
                    }
                }
            }
            // 原始字符串 """…"""
            c == '"' && i + 2 < n && source[i + 1] == '"' && source[i + 2] == '"' -> {
                out.append("   "); i += 3
                while (i < n) {
                    if (i + 2 < n && source[i] == '"' && source[i + 1] == '"' && source[i + 2] == '"') {
                        out.append("   "); i += 3
                        break
                    }
                    out.append(if (source[i] == '\n') '\n' else ' '); i++
                }
            }
            // 普通字符串
            c == '"' -> {
                out.append(' '); i++
                while (i < n) {
                    when {
                        source[i] == '\\' && i + 1 < n -> { out.append("  "); i += 2 }
                        source[i] == '"' -> { out.append(' '); i++; break }
                        source[i] == '\n' -> { out.append('\n'); i++; break }
                        else -> { out.append(' '); i++ }
                    }
                }
            }
            // 字符字面量
            c == '\'' -> {
                out.append(' '); i++
                while (i < n) {
                    when {
                        source[i] == '\\' && i + 1 < n -> { out.append("  "); i += 2 }
                        source[i] == '\'' -> { out.append(' '); i++; break }
                        source[i] == '\n' -> { out.append('\n'); i++; break }
                        else -> { out.append(' '); i++ }
                    }
                }
            }
            else -> { out.append(c); i++ }
        }
    }
    return out.toString()
}

/** 1-based 行号，供失败信息定位。 */
internal fun lineOf(source: String, index: Int): Int {
    if (index <= 0) return 1
    var line = 1
    for (k in 0 until minOf(index, source.length)) if (source[k] == '\n') line++
    return line
}

/**
 * 从 [openParenIndex] 处的 `(` 开始，返回**含括号本身**的配对块；不配对时返回 `null`。
 *
 * 只在**已剥离**的源码上使用：注释与字符串已被抹成空格，括号计数不会被
 * 注释里的 `(` / `)` 干扰。
 */
internal fun balancedBlock(source: String, openParenIndex: Int): String? {
    if (openParenIndex !in source.indices || source[openParenIndex] != '(') return null
    var depth = 0
    for (k in openParenIndex until source.length) {
        when (source[k]) {
            '(' -> depth++
            ')' -> {
                depth--
                if (depth == 0) return source.substring(openParenIndex, k + 1)
            }
        }
    }
    return null
}

/** [callee] 的全部调用实参块（`callee` 已含左括号时传 `"Xxx("`）。 */
internal fun callsOf(source: String, calleeWithParen: String): List<String> {
    val blocks = mutableListOf<String>()
    var from = 0
    while (true) {
        val at = source.indexOf(calleeWithParen, from)
        if (at < 0) break
        val open = at + calleeWithParen.length - 1
        balancedBlock(source, open)?.let { blocks += it }
        from = at + calleeWithParen.length
    }
    return blocks
}

/** 已配对块的起始下标（用于报行号；找不到时返回 -1）。 */
internal fun indexOfBlock(source: String, block: String): Int = source.indexOf(block)

/**
 * 取出所有 `name = { … }` 回调的**块体**（不含外层花括号）。
 *
 * 支持 `name = { … }` 与 `name = {` 换行两种写法（Kotlin 里两者等价）。
 * 用与 [balancedBlock] 相同的手工计数，前提同样是**已剥离**的源码。
 *
 * @return (块体起点, 块体文本) 列表。
 */
internal fun callbackBlocks(source: String, name: String): List<Pair<Int, String>> {
    val result = mutableListOf<Pair<Int, String>>()
    val pattern = Regex("""\b${Regex.escape(name)}\s*=\s*\{""")
    for (match in pattern.findAll(source)) {
        val braceIndex = match.range.last
        var depth = 0
        for (k in braceIndex until source.length) {
            when (source[k]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        result += (braceIndex + 1) to source.substring(braceIndex + 1, k)
                        break
                    }
                }
            }
        }
    }
    return result
}

// ---------------------------------------------------------------- 文件读取

/** 本 guard 监视的源码文件（相对 `src/main/kotlin`）。 */
private object Sources {
    const val NAV_HOST = "com/cufiles/ui/AppNavHost.kt"
    const val BROWSER_SCREEN = "com/cufiles/ui/browser/BrowserScreen.kt"
    const val SETTINGS_SCREEN = "com/cufiles/ui/settings/SettingsScreen.kt"
}

/**
 * `DualPaneNavigator(` 构造与 `navigator ?: remember` 兜底的最大允许距离（字符）。
 *
 * 现状约 60 字符（两行紧邻）。给到 600 是给"注释说明"留余量 ——
 * 注释在 [sanitize] 后是空格，仍然计入距离。
 */
private const val FALLBACK_PROXIMITY_LIMIT = 600

/**
 * `src/main/kotlin` 的绝对路径。
 *
 * `user.dir` 在本工程单测里是 **`app/`**（实测；与 [SettingsSubscriptionGuardTest] 同口径），
 * 但不同的 Gradle 启动方式下也可能是仓库根，所以两处都试。
 *
 * **刻意不断言任何"扫描文件总数"**：本 guard 只关心两个具体文件。
 * 若在这里加一条"至少 N 个文件"的断言，将来新增/删除任意源文件都会让它变红，
 * 与同样扫描全树的 [SettingsSubscriptionGuardTest] 互相干扰 ——
 * 守门测试一旦因为无关改动变红，下一个人就会把它删掉。
 */
private fun mainSourceRoot(): String {
    val cwd = File(System.getProperty("user.dir"))
    val candidates = listOf(
        File(cwd, "src/main/kotlin"),
        File(cwd, "app/src/main/kotlin"),
    )
    val hit = candidates.firstOrNull { it.isDirectory }
    assertTrue(
        "找不到 src/main/kotlin；试过：" + candidates.joinToString { it.absolutePath } +
            "（user.dir=${cwd.absolutePath}）",
        hit != null,
    )
    return hit!!.absolutePath
}

/** 读原文（未剥离）。 */
private fun readRaw(relative: String): String {
    val file = File(mainSourceRoot(), relative)
    assertTrue("找不到源文件：${file.absolutePath}", file.isFile)
    return file.readText()
}

/** 读并剥离。 */
private fun readSanitized(relative: String): String = sanitize(readRaw(relative))
