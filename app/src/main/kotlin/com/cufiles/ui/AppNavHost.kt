package com.cufiles.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.draw.drawBehind
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.cufiles.R
import com.cufiles.data.GrantStateStore
import com.cufiles.data.NativePermissionProbe
import com.cufiles.data.OnboardingStore
import com.cufiles.ui.browser.BrowserScreen
import com.cufiles.ui.browser.LocalFtpPanel
import com.cufiles.ui.glass.cuGlassMenuBackdrop
import com.cufiles.ui.glass.rememberCuGlassMenuBackdropHost
import com.cufiles.data.ftp.LocalFtp
import com.cufiles.ui.components.CuToastHost
import com.cufiles.ui.components.CuToastHostState
import com.cufiles.ui.components.CuToastTone
import com.cufiles.ui.grant.GrantProbe
import com.cufiles.ui.settings.AboutScreen
import com.cufiles.ui.settings.SettingsScreen
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 向导只占一个导航位置，所有步骤共用一幅插图。 */
sealed interface Route {
    data object Welcome : Route
    data object Grant : Route
    data object Notices : Route
    /** 双栏文件浏览器（由 browser-dev 实现）。 */
    data object Browser : Route

    /**
     * 设置页（1.2.0 用户第 ⑥ / ⑦ 条）。
     *
     * 它是浏览器的**子页**，不是流程里的一步：入口是侧栏右上角的齿轮
     * （`CuSidebar(onOpenSettings = …)`）。因此 [order] 必须**大于** [Browser]，
     * 否则转场会把它当成"返回"从左侧滑入 —— 那与用户的动作方向相反。
     *
     * 为什么值得单列一个路由而不是套一层弹窗/侧栏：设置页有自己的顶栏、返回键、
     * 可滚动列表，用 `AnimatedContent` 的页面转场比在浏览器上盖一层 sheet 更符合
     * 系统设置的心智模型（而且浏览器那层 sheet 已经有侧栏在用）。
     */
    data object Settings : Route

    /**
     * 「关于」子页（1.3.0 用户第 ② 条「**关于是要做单独按钮进入**」）。
     *
     * 设置页的子页：入口是设置页「其他」分组里的 `ArrowPreference("关于")`。
     * 与 [Settings] 同理，[order] 必须**大于** [Settings]，否则转场会把它当成
     * "返回"而从左侧滑入 —— 与用户的动作方向相反。
     *
     * 单列一个路由（而不是把关于做成设置页里的内嵌块）的三个原因：
     * 1. 用户明确要求"单独按钮进入"；
     * 2. 关于页需要自己的返回入口（→ 回设置页），内嵌块做不到这一点；
     * 3. 关于页的内容（图标 / 版本 / AGPL / 隐私口径）比设置页任何一项都长，
     *    内嵌会把它撑成两屏。
     */
    data object About : Route
    data object Mcp : Route
    data object Licenses : Route
    data object HtmlPreview : Route

    /**
     * 文本编辑器（0.1.24 t14 ③）。
     *
     * ## 为什么是浏览器的**子页**、且 `order` 必须比 Settings/About 大
     *
     * 它是从浏览器里"点开一个文本文件"进入的更深一层。`order` 参与转场方向判据
     * （[navForward]）—— **取一个已有的号会让"互跳"两个方向都判成前进**：
     *
     * ```
     * 若 Editor.order == Settings.order
     * ⇒ navForward(Settings, Editor) = true
     * ⇒ navForward(Editor, Settings) = true    ← 两个方向都"前进" ⇒ 返回时反向飞入
     * ```
     * 而它**不会报错**，只是观感不对。取 6（在 About=5 之上）即可避免。
     * 这条由 `NavRouteOrderTest` 钉住（断言任意两个路由的方向相反）。
     *
     * ## 草稿为什么不能放 `Bundle`
     *
     * 用户在编辑器里敲了几千字，**进程被杀后 `rememberSaveable` 会尝试把整段文本
     * 塞进 `savedInstanceState`** —— 超过 `TransactionTooLargeException` 的阈值
     * （约 500KB~1MB）就会**直接崩**，而且那正是"用户以为存着、其实全丢"的场景。
     *
     * ⇒ 草稿由 [editorDraftState] 在导航层持有（`remember`，不 `rememberSaveable`），
     * **与 `settingsScrollBehavior` 同一形态**：`AnimatedContent` 按路由整块回收子树，
     * `remember` 在页面里必丢。
     */
    data object Editor : Route
    data object FontViewer : Route
    data object MediaViewer : Route

    /** 在流程中的位置，决定转场方向（大 → 小 表示返回）。 */
    val order: Int
        get() = when (this) {
            Welcome -> 0
            Notices -> 8
            Grant -> 2
            Browser -> 3
            Settings -> 4
            About -> 5
            Mcp -> 12
            Licenses -> 10
            HtmlPreview -> 11
            // ⚠️ 必须是**没被用过的号**（见 [Editor] 的 KDoc：同号会让两个方向都判成前进）。
            Editor -> 6
            FontViewer -> 7
            MediaViewer -> 9
        }

    /** 稳定的存储键，跨进程重启可还原。 */
    val key: String
        get() = when (this) {
            Welcome -> "welcome"
            Notices -> "notices"
            Grant -> "grant"
            Browser -> "browser"
            Settings -> "settings"
            About -> "about"
            Mcp -> "mcp"
            Licenses -> "licenses"
            HtmlPreview -> "html-preview"
            Editor -> "editor"
            FontViewer -> "font-viewer"
            MediaViewer -> "media-viewer"
        }

    companion object {
        /** 按 [key] 还原路由；无法识别时退回欢迎页。 */
        fun fromKey(key: String?): Route = when (key) {
            "editor" -> Editor
            "font-viewer" -> FontViewer
            "media-viewer" -> MediaViewer
            "notices" -> Notices
            "grant" -> Grant
            "browser" -> Browser
            "settings" -> Settings
            "about" -> About
            "mcp" -> Mcp
            "licenses" -> Licenses
            "html-preview" -> HtmlPreview
            else -> Welcome
        }
    }
}

/**
 * **返回栈**的 `rememberSaveable` 存档器（1.4.0 用户第 ④ 条）。
 *
 * ## 为什么必须自己写一个，而不能让 `rememberSaveable` 自动存 `List<Route>`
 *
 * `rememberSaveable` 的自动存档走 `autoSaver`，它只能存 **Bundle 友好**的类型。
 * `Route` 是 `sealed interface` 的 `data object`，`autoSaver` 能存（`Serializable`？
 * 不是）—— 严格说它会在运行时才炸：`canBeSaved` 只对 Bundle 支持的类型返回 true，
 * 其余在 `SaveableStateRegistry` 里直接抛 `IllegalArgumentException`。
 * 所以必须给一个**显式**的 `Saver<List<Route>, ArrayList<String>>`：
 *
 * - `save`：`List<Route>` → `ArrayList<String>`（只存键名，Bundle 友好，体积也小）；
 * - `restore`：`ArrayList<String>` → `List<Route>`，逐项 [Route.fromKey]。
 *
 * ## 空列表 / 键名损坏怎么办
 *
 * `restore` **不**返回空列表：空栈会让 `last()` 抛异常、界面全白。无法识别的
 * 键名由 [Route.fromKey] 折成 [Route.Welcome]（这是既有的容错口径），
 * 因此**存档损坏的代价是回到欢迎页，而不是崩溃**。
 * 但若整条栈都是坏的（例如 5 个未知键 → 5 个 Welcome），`distinct` 把它压成
 * 一条 —— 不允许出现"栈里 5 个 Welcome、要按 5 次返回才退得出"。
 */
private fun routeStackSaver(context: android.content.Context): Saver<List<Route>, ArrayList<String>> = Saver(
    save = { routes -> ArrayList(routes.map { it.key }) },
    restore = { keys ->
        val entry = initialRoute(context)
        val restored = keys.map { Route.fromKey(it) }.distinct()
        if (entry == Route.Browser && restored.firstOrNull() == Route.Browser) restored else listOf(entry)
    },
)

/** 引导完成后以浏览器为根页面，系统恢复任务时重新检查声明版本和访问权限。 */
@Composable
fun AppNavHost(modifier: Modifier = Modifier, fileOrigin: FileOrigin? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    // 0.1.67：导航层专属 Toast 宿主（编辑器提示 / 启动授权失效提示）。
    // 页面内的提示由各页 Scaffold 的 CuToastHost 承担；编辑器等没有 Scaffold 的
    // 路由共用根 Box 上的这一个，视觉与位置与页面内完全一致。
    val appToastState = remember { CuToastHostState() }
    val appToastScope = rememberCoroutineScope()

    // 引导完成记录与可用权限分别检查，避免某个权限失效阻塞整个混合读取链。
    // ── 1.4.0（用户第 ④ 条）：单路由 → **返回栈** ─────────────────────────────
    //
    // ## 改前的问题（用户原话：「还有返回没做好，返回后直接到主界面了，而不是上一次界面」）
    //
    // 旧状态只有一个 `var route: Route`，**没有栈**。`Route.Settings` 的返回因此
    // 只能硬编码成 `route = Route.Browser`。当设置页是从**侧栏齿轮**进来的时候，
    // 这句话恰好"看起来对"；但只要将来多一层子页（例如「关于」→「开源许可」），
    // 硬编码的返回值就会把它送回浏览器 —— 用户说的"不是上一次界面"正是这件事。
    //
    // 现在状态是 `stack: List<Route>`，`route` 只是 `stack.last()` 的别名：
    //
    // | 动作 | stack |
    // |---|---|
    // | 侧栏齿轮 → 设置 | `[Browser, Settings]` |
    // | 设置里 → 关于 | `[Browser, Settings, About]` |
    // | 关于返回 | `[Browser, Settings]`（回**设置**，不是浏览器） |
    // | 设置返回 | `[Browser]`（回**浏览器**，且目录停在原处） |
    //
    // ## 为什么把「上一次界面」的实现放在栈里，而不是记一个 `previousRoute`
    //
    // 单个 `previousRoute` 只能记住"上一页"，从 A→B→C 返回时它已经指向 B 以外的
    // 东西了。栈是唯一能在任意深度正确后退的结构，而且它天然带着"根页"这个
    // 语义（`stack.size == 1` ⟺ 已经到根，返回键该做别的事）。
    //
    // ## 目录状态为什么能"停在原处"
    //
    // `Route.Settings` 页把 `BrowserScreen` 整块换下（`AnimatedContent` 的两个
    // 不同 target），`BrowserScreen` 内部的 `remember { DualPaneNavigator(...) }`
    // 会**随组合销毁而丢失**。所以导航器被提到本层 `remember`（见下方
    // [navHostNavigator]），作为参数传给 `BrowserScreen` —— 设置页进出一次，
    // 两栏的当前位置、back/forward 历史全部原样保留。
    var stack by rememberSaveable(stateSaver = remember(context) { routeStackSaver(context) }) {
        mutableStateOf(listOf(initialRoute(context)))
    }
    /**
     * 当前页 = 栈顶。所有读路由的地方都读它，不再有第二个真值源。
     *
     * 写成 `val`（而不是自定义 getter）是刻意的：**Kotlin 不允许局部变量带
     * getter**（"Getters/setters are not allowed for local variables"）。这一点
     * 不影响语义 —— `stack` 是 `MutableState`，每次 `stack` 变都会让本函数重组，
     * 这一行随之重新求值，读到的永远是当帧的栈顶。
     */
    val route: Route = stack.last()

    /**
     * 本次转场方向 —— **必须由"上一次是哪一页"算出**，不能从当前栈推。
     *
     * ## 为什么这里有一个 `previousRoute`（1.7.1 修正）
     *
     * 我第一版写的是「`stack` 已经是新栈，所以"上一页"就是 `stack[size-2]`」：
     *
     * ```kotlin
     * val transitionForward =
     *     stack.getOrNull(stack.size - 2)?.let { route.order >= it.order } ?: true
     * ```
     *
     * **这是错的，而且错得很隐蔽**：它只在**前进**时偶然正确。
     *
     * - 前进 `[Browser]` → `push(Settings)` ⇒ 新栈 `[Browser, Settings]`，
     *   `stack[size-2]` = `Browser`，`Settings.order(4) >= Browser.order(3)` = `true` ✅
     * - 返回 `[Browser, Settings]` → `popOnce()` ⇒ 新栈 `[Browser]`，
     *   `stack[size-2]` = **`null`** ⇒ `?: true` ⇒ **被判成前进** ❌
     *
     * 弹栈之后"被弹掉的那页"**已经不在栈里了** —— 从新栈永远推不出"刚才是不是在返回"。
     * 后果是 `PageDimScrim(forward = true)` 在**每一次返回**时都走前进分支：
     * 遮罩给"正在退出的页"上，被揭开的那页始终全亮 —— 正是本轮要修的反向行为。
     *
     * 实测确认（1.7.1 构建，About→Settings 返回录屏，被揭开的设置页中性像素均值）：
     * `f0061..f0121` 全程 **250.1 ~ 250.9**（恒定）⇒ 遮罩没生效。
     *
     * ## 现在的做法：记住"上一次渲染的是哪一页"
     *
     * `AnimatedContent(targetState = route)` 的 target 就是 `route`，而上一帧的 target
     * 放在 `previousRoute` 里 —— 两者都是**真实渲染过的页面**，这才是方向的定义。
     * 用 `remember` 而非状态是刻意的：它只是"上一帧的输入"，写入不触发重组
     * （在组合期赋值会在同一帧内再触发一轮，没必要）。
     *
     * 比较两页的 [Route.order]，与 `transitionSpec` 里那个
     * `targetState.order >= initialState.order` 是**同一个式子**，只是数据来源从
     * `AnimatedContent` 的 scope 换成了我们自己记的一帧。
     */
    // ⚠️ 两个关键点，缺一个方向就会翻回去：
    //
    // 1. **持有者不能是 `MutableState`**。写成 `by remember { mutableStateOf(route) }`
    //    会在 `SideEffect` 里赋值 ⇒ 触发一轮新的重组 ⇒ 那一轮里
    //    `route == previousRoute` ⇒ `transitionForward` 又变成 `true`。
    //    实测后果：遮罩整段都不生效（被揭开的设置页亮度全程恒定 250）。
    //    用一个**普通类**装它，写入不产生快照失效。
    // 2. **方向必须在 `route` 变化时算一次并冻住**（`remember(route)`）。
    //    否则转场途中任何一次重组（遮罩自己每帧都在动）都会重算，
    //    而此时持有者已经更新成新页了 ⇒ 又翻成 `true`。
    val directionAnchor = remember { RouteDirectionAnchor(route) }
    val transitionForward: Boolean = remember(route) {
        // 本块在**组合期**执行，`SideEffect`（更新持有者）还没跑 ⇒ 读到的仍是"上一页"。
        //
        // ⚠️ 判据抽成 [navForward]（`internal` 纯函数）**不是为了整洁**，而是为了让
        // 测试断言的**就是**渲染用的那一个 —— 否则测试只能再写一遍 `>=`，两份会漂。
        // 与 t3 第 4 层守门（`deleteDialogState` 等三个纯函数）同一形态。
        navForward(directionAnchor.value, route)
    }
    SideEffect {
        // 只在组合成功之后更新；下一次 `route` 变化时上面那个 `remember(route)` 会重算。
        directionAnchor.value = route
    }

    /**
     * 压栈前进一页。
     *
     * 与栈顶相同时**不写入**（[NavBackStack.push] 的契约）：避免"连点两次侧栏齿轮"
     * 在栈里留下两个 `Settings`，那样用户要按两次返回才退得出。
     */
    fun push(target: Route) {
        stack = NavBackStack.push(stack, target)
    }

    /**
     * 弹栈后退一页。
     *
     * @return 是否真的退了一页。`false` 表示栈里只剩根页（浏览器/欢迎页）——
     *   各页据此走自己的兜底：浏览器屏是「再按一次退出」，欢迎页是系统默认
     *   （`setResult` / 系统 finish）。
     */
    fun popOnce(): Boolean {
        val popped = NavBackStack.pop(stack)
        if (popped.size == stack.size) return false
        stack = popped
        return true
    }

    /**
     * 双栏导航器（**提升到导航层**，1.4.0 用户第 ④ 条）。
     *
     * ## 为什么它不能继续留在 `BrowserScreen` 里
     *
     * 用户要求「设置页返回回**上一次界面**」，而"上一次界面"对浏览器来说不只是
     * "同一页"，还得是**同一个目录**（在 `/storage/emulated/0/DCIM` 进设置、
     * 返回后必须还在 `DCIM`，两栏历史也不该被清）。
     *
     * `BrowserScreen` 在 `AnimatedContent` 里是**按路由整块回收**的：切到
     * `Route.Settings` 时它的组合树被销毁，内部 `remember { DualPaneNavigator(...) }`
     * 随之消失；返回时重建一个**从主存储根起步**的新导航器 —— 观感就是
     * "返回把我踢回了内部存储"。这在本轮改动前就存在，只是没人从设置页回来观察过。
     *
     * 提到本层后：导航器活到整个导航图销毁，设置页进出只是"换一块内容画"。
     * `BrowserScreen(navigator = …)` 的默认值仍是 `null`（自己 `remember` 一个），
     * 因此单测 / `@Preview` / 其他宿主的调用点**不需要改**。
     *
     * ## 为什么两栏都从主存储根起步
     *
     * 与 `BrowserScreen` 原来的默认值一致（`StoragePaths.DEFAULT_HOME`）。这里
     * 只搬位置、不改语义。
     */
    val navHostNavigator = remember {
        com.cufiles.core.DualPaneNavigator(
            leftInitial = fileOrigin?.directory ?: com.cufiles.data.StoragePaths.DEFAULT_HOME,
            rightInitial = com.cufiles.data.StoragePaths.DEFAULT_HOME,
            activePane = com.cufiles.core.Slot.LEFT,
            // ── 0.1.24 t8：网络存储的浏览边界（用户第 ③ 条）─────────────
            //
            // ⚠️ **必须显式传命名参数**：默认值是 `RemoteBoundary.UNBOUNDED`
            // （= 不做任何边界判断，行为与改前逐位相同）。这在"既有构造点零改动"
            // 这个目标上是对的，**但对这个构造点是错的** —— 忘了传 ⇒ 远端根上
            // 仍能"上一级"跳到服务端的 `/`，而**不会报任何错**。
            //
            // 判据来自**会话自己的事实**（`RemoteSessions`），不依赖"用户最后点了谁"：
            // `RemotePath` 现在带 `configId`（t8 新增），所以这里能精确回答
            // "这个位置属于哪条会话、那条会话实际开放的根是什么"。
            remoteRootResolver = com.cufiles.core.RemoteBoundary.RootResolver { location ->
                val configId = (location as? com.cufiles.core.FileLocation.RemotePath)?.configId
                // `configId == null` ⇒ "不知道"（不是"没有配置"）⇒ 返回 null，
                // 让 navigator 退回词法父级（保守方向：宁可多给一次"上一级"，
                // 也不要把一个普通目录误判成根而置灰）。
                configId?.let { com.cufiles.data.remote.RemoteSessions.rootOf(it) }
            },
        )
    }
    // ── 1.5.0（用户第 ⑤ 条）：侧栏展开态**提到导航层** ──────────────────────
    //
    // 用户原话：
    // > 「从设置页返回回到的不是**侧边栏展开时**而是主界面，修复」
    //
    // ## 缺陷与 1.4.0 那条是同一类
    //
    // `BrowserScreen` 在本文件的 `AnimatedContent` 里是**按路由整块回收**的。
    // 切到 `Route.Settings` 时它的组合树被销毁，内部 `var sidebarVisible by remember`
    // 随之丢失；返回时重建出一个**从 false 起步**的新实例 —— 于是"侧栏 → 设置 → 返回"
    // 落到的是关着侧栏的主界面。1.4.0 修的是同一个机制造成的「返回被踢回内部存储」，
    // 修法也一样：**把状态搬出被回收的那一层**。
    //
    // ## 为什么还要记一个 `sidebarWasOpen`
    //
    // 光把 `sidebarOpen` 提上来**不够**。进入设置前，`BrowserScreen` 会先上报
    // `onOpenSettings()` 再关抽屉（顺序见那一处注释：先上报能让导航层看到"从侧栏进来的"
    // 这个事实，再关保证转场那一帧不拍到滑出的抽屉）。所以当路由真的变成
    // `Route.Settings` 时，`sidebarOpen` 已经被写成 `false` 了 —— 单靠它无法区分
    // 「从侧栏齿轮进来」与「从别处进来」。
    //
    // `sidebarWasOpen` 就是这个"意图"：在**上报进入设置的那一刻**把当时的展开态记下来。
    // 返回时（`route` 变回 `Browser`）据此恢复。
    //
    // ## 为什么用 `remember` 而不是 `rememberSaveable`
    //
    // 它描述的是**一次页面跳转的上下文**，不是用户偏好：进程被杀后重启，用户落在
    // 浏览器（`initialRoute` 的结论），此时恢复一个"上次进设置前侧栏是开的"毫无意义
    // （甚至会莫名其妙地弹出一个抽屉）。`remember` 在进程重建时归零，正是要的语义。
    var sidebarOpen by remember { mutableStateOf(false) }
    // The notification may arrive over an editor or a picker. Keep that page and its draft alive.
    val main = LocalActivity.current as? com.cufiles.MainActivity
    DisposableEffect(main, navHostNavigator) {
        if (main != null) com.cufiles.data.mcp.McpDirectory.attach(navHostNavigator)
        onDispose { com.cufiles.data.mcp.McpDirectory.detach(navHostNavigator) }
    }
    var ftpOpen by rememberSaveable {
        val launch = main?.intent
        mutableStateOf(launch?.action == LocalFtp.SHOW_PANEL &&
            launch.flags and android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0)
    }
    DisposableEffect(main) {
        val listener = androidx.core.util.Consumer<android.content.Intent> { intent ->
            if (intent.action == LocalFtp.SHOW_PANEL) ftpOpen = true
        }
        main?.addOnNewIntentListener(listener)
        onDispose { main?.removeOnNewIntentListener(listener) }
    }
    val ftpHost = rememberCuGlassMenuBackdropHost()
    val directorySearch = remember(navHostNavigator) { com.cufiles.ui.browser.DirectorySearch() }
    val taskScope = rememberCoroutineScope()
    val browserTasks = remember(navHostNavigator, taskScope) { com.cufiles.ui.browser.BrowserTasks(taskScope) }
    var sidebarWasOpen by remember { mutableStateOf(false) }

    /**
     * 从设置页返回时恢复侧栏展开态（1.5.0 用户第 ⑤ 条）。
     *
     * ## 为什么是"在弹栈**之前**同步写"，而不是 `LaunchedEffect(route)` 里补
     *
     * 两种写法都能让侧栏"最终"是展开的，但**第一帧**不同：
     *
     * | 写法 | 返回后的第一帧 | 观感 |
     * |---|---|---|
     * | 弹栈前同步写 | `BrowserScreen` 拿到的 `sidebarOpen` 已经是 `true` | 抽屉**本来就在那儿** ✅ |
     * | `LaunchedEffect(route)` 里补 | 第一帧 `false`（抽屉关着），下一帧才 `true` | 抽屉**从左边滑进来**一次 ❌ |
     *
     * `CuSidebar` 的 `AnimatedVisibility(visible = show)` 在**首次组合**时若 `show`
     * 已是 `true`，走的是"直接处于目标态"（不跑 enter 动画）—— 这正好是我们要的
     * 「返回时侧栏仍然展开」，而不是「返回时侧栏又打开了一次」。
     * 若用 `LaunchedEffect` 补，就一定会看到那次多余的滑入动画。
     *
     * ## 为什么只挂在设置页的 `onBack` 上就够
     *
     * 返回浏览器的路径有三条（顶栏返回按钮 / 系统返回键 / 关于页弹栈后再返回），
     * 但它们**都**经过 `SettingsScreen(onBack = …)`：
     * - 顶栏按钮与系统返回键共用 `SettingsScreen` 的 `onBack`（`BackHandler` 也接它）；
     * - 「关于 → 设置 → 浏览器」里的第二步仍是同一个 `onBack`。
     *
     * 所以这一个落点覆盖全部三条，不需要第二处真值源。
     */
    fun restoreSidebarAfterSettings() {
        if (sidebarWasOpen) {
            sidebarOpen = true
            // 只恢复一次：清掉意图，否则用户回来手动关掉侧栏后，
            // 下一次进出设置又会把它莫名打开。
            sidebarWasOpen = false
        }
    }

    // ── 1.7.2（用户第 ② 条）：设置页的**滚动状态**提到导航层 ────────────────────
    //
    // 用户原话：「**关于页是观感不太对，不够丝滑**」。
    //
    // ## 这是"设置页返回"与"关于页返回"两个症状的**分界点**，别混在一起
    //
    // | 症状 | 用户描述 | 机制 | 修在哪 |
    // |---|---|---|---|
    // | A | 设置页「**触发返回有延迟**」 | 返回首帧位移只有前进的 51%（`NavPagePop=720` 把 `v(0)=0` 的曲线拉长 44%） | `Motion.NavPagePop` 720 → 520 |
    // | B | 关于页「**不够丝滑**」 | **被揭开的设置页自己在跳**（滚动位置 + 顶栏折叠态在返回首帧重置） | **这里**（状态提升） |
    //
    // 两条互不相干：A 是"开始得晚"，B 是"动起来之后内容跳"。
    //
    // ## 为什么必须提到这一层
    //
    // `AnimatedContent` 按路由**整块回收**子树。进关于页时 `Route.Settings` 那一支
    // 被移出组合 ⇒ `SettingsScreen` 里的 `MiuixScrollBehavior()` 与 `LazyColumn`
    // 的列表状态一起丢失 ⇒ 返回时是全新实例（顶栏从"折叠"弹回"展开"、列表从第 0 项开始）。
    //
    // 实测（同机同动作，uiautomator 读 bounds）：
    //
    // | 时刻 | 大标题「设置」 | 列表首项「个性化」y |
    // |---|---|---|
    // | 进关于前（已滚动、顶栏折叠） | (488,167,592,242) 小标题 | **103** |
    // | 从关于返回后 | (68,273,236,394) 大标题（展开） | **426** |
    //
    // ⇒ 返回那一帧，被揭开的页面**自己往下跳 323px**。转场位移是平滑的，
    // 跳的是内容 —— 用户读成"不够丝滑"。
    //
    // ## 这是同一类缺陷的**第三个**受害者（修法也相同）
    //
    // | 版本 | 丢的东西 | 修法 |
    // |---|---|---|
    // | 1.4.0 | 双栏目录（返回被踢回内部存储） | `DualPaneNavigator` 提到本层（[navHostNavigator]） |
    // | 1.5.0 | 侧栏展开态（返回后侧栏是关的） | `sidebarOpen` 提到本层 |
    // | **1.7.2** | **设置页滚动位置 + 顶栏折叠态** | **本段** |
    //
    // 三次都是"状态留在会被 `AnimatedContent` 回收的那一层"。**下次再遇到
    // "返回后某个状态不对"，先查它是不是 remember 在页面内部。**
    //
    // ## 为什么用 `remember` 而不是 `rememberSaveable`
    //
    // 与 [sidebarOpen] 同口径：这是**一次会话内的页面状态**，不是用户偏好。
    // 进程被杀后重启，用户落在浏览器（`initialRoute` 的结论），此时恢复一个
    // "上次进设置滚到哪"没有意义（而且 `TopAppBarState` / `LazyListState` 都要
    // 自定义 Saver，多一份可失效的存档）。`remember` 在进程重建时归零正是要的语义。
    // `MiuixScrollBehavior()` 是 @Composable 工厂，必须**直接调用**而不是包在
    // `remember { }` 里（那样 lambda 不是 @Composable 上下文，编译不过 —— 实测踩到）。
    // 它内部本来就是 `rememberTopAppBarState(...)`，本身已经是"一次组合一份"。
    val settingsScrollBehavior = top.yukonga.miuix.kmp.basic.MiuixScrollBehavior()
    val settingsListState = androidx.compose.foundation.lazy.rememberLazyListState()

    // ── 0.1.24 t14 ③：编辑器草稿（**提到导航层，且不进 Bundle**）──────────────
    //
    // ## 为什么不放 Bundle（用户要求"旋转/重建不丢"）
    //
    // 用户在编辑器里可能有几 MB 文本。`rememberSaveable` 会尝试把它塞进
    // `savedInstanceState` —— 超过 `TransactionTooLargeException` 阈值（约 500KB~1MB）
    // 会**直接崩**，而那正是"用户以为存着、其实全丢"的最坏形态。
    //
    // ⇒ 用 `remember`（进程内保留、进程重建归零）：
    // | 场景 | 草稿 |
    // |---|---|
    // | **旋转屏幕 / 配置变更** | ✅ 保留（`remember` 跨重组，Activity 不重建时）|
    // | **进程被杀后恢复** | ❌ 归零 ⇒ 编辑器明确回退到浏览器（**不显示空白编辑器**）|
    //
    // 后者是**有意的取舍**：宁可"回退并让用户重开"，也不要"塞进 Bundle 然后崩"。
    // 这与 `settingsScrollBehavior` / `sidebarOpen` 同一形态（都是"提到导航层"）。
    var editorDraft by remember { androidx.compose.runtime.mutableStateOf<EditorDraft?>(null) }
    var fontEntry by remember { androidx.compose.runtime.mutableStateOf<com.cufiles.data.FileEntry?>(null) }
    var mediaRequest by remember { mutableStateOf<com.cufiles.ui.media.MediaRequest?>(null) }
    // User-authored HTML can be large and belongs only to this session, never to the saved route bundle.
    var previewHtml by remember { mutableStateOf<String?>(null) }

    /**
     * 编辑器页的提示通道（0.1.67：从系统 Toast 换成应用统一「轻墨」CuToast）。
     *
     * 编辑器是同级路由、没有自己的 Scaffold，所以走导航层根 Box 上的 [CuToastHost]；
     * 位置、造型、动效与页面内提示完全一致，且不占页面布局。
     */
    val showAppMessage: (String) -> Unit = remember(appToastState, appToastScope) {
        { message ->
            appToastScope.launch { appToastState.showToast(message) }
        }
    }

    // ── 0.1.65 用户第 ② 条：每次进入 app 尝试一次已授权的授权器，失效则提示 ──
    //
    // 启动（以及每次切回前台）后台跑一次 `GrantProbe.checkAuthorizedOnStart`：
    // 只探测曾授权过的通道（NATIVE / SHIZUKU / ROOT），明确失效就 Toast 提示；
    // 同时把失效集合写进 `GrantStateStore.invalidMethods`，设置页的授权卡片
    // 据此显示「授权失效」并给出重新授权按钮。
    //
    // 用 ON_RESUME + LaunchedEffect：前者覆盖「从后台切回 app」，后者覆盖首次进入
    // （LifecycleEventEffect 在注册时也会同步补发一次 ON_RESUME，由守卫合并成一次）。
    val grantCheckScope = rememberCoroutineScope()
    var grantCheckRunning by remember { mutableStateOf(false) }
    suspend fun checkAuthorizedGrants(showToast: Boolean) {
        if (grantCheckRunning) return
        grantCheckRunning = true
        try {
            val expired = GrantProbe.checkAuthorizedOnStart(context)
            if (showToast && expired.isNotEmpty()) {
                val names = expired.joinToString("、") { grantMethodLabel(context, it) }
                appToastScope.launch {
                    appToastState.showToast(
                        message = context.getString(R.string.grant_startup_expired, names),
                        tone = CuToastTone.Error,
                        durationMillis = 5000L,
                    )
                }
            }
        } catch (_: Throwable) {
            // 启动检查失败不影响正常使用；下次进前台/进设置会再核对。
        } finally {
            grantCheckRunning = false
        }
    }
    if (route != Route.Welcome && route != Route.Grant) {
        LaunchedEffect(Unit) { checkAuthorizedGrants(showToast = true) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            grantCheckScope.launch { checkAuthorizedGrants(showToast = true) }
        }
    }
    // 系统栏图标明暗跟随**实际渲染出的**背景亮度，而不是系统夜间模式：
    // 主题可能被显式指定为 Light / Dark，与系统设置相反。
    SystemBarAppearance()

    // ── miuix `NavDisplayEffects.backdropColor`（1.5.0 用户第 ③ 条）──────────────
    //
    // miuix 的 `NavDisplay` 在**所有页层之下**画一层 `backdropColor`（它传的是
    // `MiuixTheme.colorScheme.surface`），注释原文：
    //
    // > "Card-style transitions scale layers below full size, revealing the area behind
    // >  the navigation host; the reference shell animation fills it with a color layer
    // >  in the entering page's background color, so the page background reads as
    // >  extending outward."
    //
    // 我们的转场是**纯位移**（`MiuixDefault` 的几何），页面往右/往左推出去时后面
    // 一定会露出这块区域 —— 没有衬底的话露出来的是**窗口底色**，也就是
    // `themes.xml` 里 `android:windowBackground = ?android:attr/colorBackground`
    // 的白色（Activity 主题是 `Theme.Material.Light.NoActionBar`）。
    //
    // 实测（改前）：设置页推入到约 70% 时，屏幕最右侧 130~200px 是一条**纯白**竖条，
    // 在深色主题下极其刺眼 —— 它既不是任何一页的底色，也不是遮罩，是漏出来的窗口。
    //
    // 所以这里照 miuix 的结构补一层：`background`（页面底色，与各页 `Scaffold` 的
    // `containerColor` 同源），垫在整个 `AnimatedContent` 之下。
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
    ) {
        AnimatedContent(
            targetState = route,
            modifier = Modifier.fillMaxSize(),
            // ── 1.5.0（用户第 ③ 条）：整页转场统一到 miuix 的 `NavTransitions.MiuixDefault` ────
            //
            // ## 改前（1.4.0）
            //
            // ```
            // 进：slideIn  1/8 屏宽 + fadeIn 260ms + scaleIn 0.94
            // 出：slideOut 1/10 屏宽 + fadeOut 110ms + scaleOut 0.98
            // ```
            //
            // 进 320ms（`folme(0.85, 0.55)` 弹簧）/ 出 220ms（tween + FastOutSlowIn）——
            // **两页用的是两套时长、两套曲线、两种几何**。这是"看起来像 SharedTransition
            // 但不像 miuix"的根源：miuix 的页面转场只有**一个** driver。
            //
            // ## 改后（逐条对齐 miuix 源码）
            //
            // | 通道 | miuix `MiuixDefault` | 这里 |
            // |---|---|---|
            // | 新页位移 | `translationX = sign * (-d) * width`（整屏宽） | `slideInHorizontally { dir * it * NavPageFullWidth }` |
            // | 被覆盖页位移 | `translationX = -sign * cover * width * 0.25f` | `slideOutHorizontally { -dir * it * NavPageParallax }` |
            // | 被覆盖页透明度 | `alpha = 1f - 0.1f * cover` | 见下方 `PageDimScrim` 的说明（**不能用 alpha**） |
            // | 被覆盖页遮罩 | `NavDisplayEffects.dimAmount = 0.5f`（独立一层） | `PageDimScrim`：0 → 0.5 黑 |
            // | 时长 / 曲线 | `NavSettleSpec.Tween(500, NavProgrammaticEasing)` | `Motion.navPageEnter/Exit()` |
            // | 整页缩放 | **没有**（miuix 是纯位移） | 已删除（`PageEnterScale/PageExitScale` 一并删掉） |
            // | 淡入淡出 | 新页 alpha 恒 1；旧页只做 0.1 的衰减 | 已删除 `fadeIn`/`fadeOut` |
            //
            // ### 为什么必须删掉 fadeIn/fadeOut
            //
            // miuix 的新页是**不透明地整屏推进来**的。若同时叠一层 fadeIn，中途会看到
            // "半透明的新页 + 半透明的旧页"相叠 —— 两层都铺了不透明底色，相叠的结果是
            // 明度被拉到中间灰，正是用户说的"过渡没有质感"。删掉之后每一帧都由**铺满的
            // 不透明页**承担，只有位移在被读。
            //
            // ### 为什么旧页的 `alpha = 0.9` 换成一层 0.5 的黑
            //
            // 我们的每一页都**自己铺了不透明底色**（`Scaffold(containerColor = …)`：
            // 各页面都铺设自己的不透明背景。
            // 对一个**不透明**层调 `alpha`，它下面透出来的是窗口底（同色 `surface`）——
            // 等价于"把同样的颜色以 90% 叠在同样的颜色上"，合成结果几乎不变，观感上
            // 等于没做。miuix 之所以能用 `alpha = 1f - 0.1f * cover` 就够，是因为它下面还有
            // **独立一层** `dimAmount = 0.5` 的遮罩在真正压暗。所以这里照 miuix 的真实结构
            // 补上那层遮罩（`PageDimScrim`），而不是给整页调 alpha。
            transitionSpec = {
                // ═══════════════════════════════════════════════════════════════════
                // 页面转场的几何 —— 四轮教训的最终结论（0.1.21）
                // ═══════════════════════════════════════════════════════════════════
                //
                // 历史（**不要**重复这些修正，它们各自被下一轮推翻过）：
                //
                // | 轮次 | 做法 | 用户反馈 |
                // |---|---|---|
                // | 1.5.0 | 逐条对齐 miuix `NavTransitions.MiuixDefault`（纯位移、无缩放、无 fade） | ✅ 保留至今 |
                // | 1.7.0 | pop 两页各走 0.5w（并令 `Cover = 1 − Reveal`） | 终点硬切（退出页 `t=1` 停在 `+0.5w`） |
                // | 1.7.1 | 退出页回 1.0w；遮罩改挂"被覆盖/被揭开"那页 | 「返回动画还是不对」 |
                // | 1.7.2 | `NavPagePop` 720→520 + 设置页滚动状态提到导航层 | 「返回动画**依然**没做好」 |
                // | **0.1.21** | **取消"返回专用"的几何（下层两向同 0.25w）+ 600/320** | 本段 |
    // | **0.1.64** | **pop 时长 400→480（几何 / 曲线一字不改）** | 用户第五次反馈返回过快 |
                //
                // ## 为什么 1.5.0 那三条（纯位移 / 无缩放 / 无 fadeIn）**不能动**
                //
                // miuix 的新页是**不透明地整屏推进来**的。若同时叠一层 fadeIn，中途会看到
                // "半透明的新页 + 半透明的旧页"相叠 —— 两层都铺了不透明底色，相叠的结果是
                // 明度被拉到中间灰，正是用户说的"过渡没有质感"。删掉之后每一帧都由**铺满的
                // 不透明页**承担，只有位移在被读。
                //
                // ## 为什么旧页用一层 0.5 的黑，而不是 `alpha = 0.9`
                //
                // 我们的每一页都**自己铺了不透明底色**（`Scaffold(containerColor = …)`）。
                // 对一个**不透明**层调 `alpha`，它下面透出来的是窗口底（同色 `surface`）——
                // 等价于"把同样的颜色以 90% 叠在同样的颜色上"，合成结果几乎不变，观感上
                // 等于没做（1.7.1 逐帧确认过：纯 alpha 方案下被覆盖页像素一帧都没变）。
                // miuix 能用 `alpha = 1f - 0.1f * cover` 是因为它下面还有**独立一层**
                // `dimAmount = 0.5` 在真正压暗。所以这里补那层遮罩（`PageDimScrim`）。
                // ═══════════════════════════════════════════════════════════════
                // 0.1.21（用户第四次「返回动画依然没做好，不流畅」）：**取消方向分支**
                // ═══════════════════════════════════════════════════════════════
                //
                // ## 前四轮的做法，以及它们共同的前提错误
                //
                // | 轮次 | 做法 | 结果 |
                // |---|---|---|
                // | 1.7.0 | pop 时两页各走 0.5w（并让和恒为 w） | 终点硬切（退出页 `t=1` 还在 `+0.5w`） |
                // | 1.7.1 | pop 时退出页回 1.0w、被揭开页仍 0.5w | 用户：「返回动画还是不对」 |
                // | 1.7.2 | pop 时长 720→520 + 提状态 | 用户：「返回动画**依然**没做好」 |
                // | **0.1.21** | **取消方向分支，两向同一式** | 本段 |
                //
                // 四轮都在同一个假设下工作：「**返回需要与前进不同的几何**」。
                // 参考实现（`NexioSchedule` `AppNavHost.kt:271-276`）没有这个假设 ——
                // 它按**层的位置**决定位移，与"当前是 push 还是 pop"**无关**：
                //
                // ```kotlin
                // val fraction: () -> Float = when {
                //     isTop         -> ({ 1f - progress.value })           // 栈顶
                //     isDirectUnder -> ({ -NAV_PARALLAX * progress.value }) // 直接下层
                //     else          -> ({ -NAV_PARALLAX })                 // 更深层
                // }
                // ```
                //
                // `progress` 在 push 时 0→1、pop 时 1→0，于是**同一个式子**自动给出
                // 正确方向。展开（`NAV_PARALLAX = 0.24`）：
                //
                // | | 栈顶那页 | 下层那页 |
                // |---|---|---|
                // | push | `+1.00w → 0` | `0 → −0.25w` |
                // | pop | `0 → +1.00w` | `−0.25w → 0` |
                //
                // ## 本工程的落地：只保留"两页各自的角色"，删掉"方向"分支
                //
                // `AnimatedContent` 不像 Nexio 那样有常驻层栈，它给的是
                // 一个 enter 槽 + 一个 exit 槽，且**两个方向上都成立**：
                //
                // | 方向 | enter 槽里是谁 | exit 槽里是谁 |
                // |---|---|---|
                // | push | **栈顶**（新页，从 +1.0w 进来） | 下层（0 → −0.25w） |
                // | pop | **下层**（−0.25w → 0，被揭开） | **栈顶**（0 → +1.0w，飞出） |
                //
                // 所以"栈顶 / 下层"这个角色**不能**只看 enter/exit 槽 —— 必须看方向。
                // 但**行程**可以做到两向一致：只要 `NavPagePopReveal == NavPageParallax`
                // （= 0.25，见 `Motion.NavPagePopReveal`），下面两行就退化成同一个式子：
                //
                // ```
                // 栈顶那页：总是 1.0w（从 +1.0w 进来 / 走到 +1.0w 出去）
                // 下层那页：总是 0.25w（0→−0.25w 被盖 / −0.25w→0 被揭开）
                // ```
                //
                // 也就是说：**几何不再有"返回专用"的数字** —— 这才是参考实现的实质。
                // 剩下必须保留的 `if (forward)` 只用于**判断哪一页扮演哪个角色**
                // （`AnimatedContent` 没有 `isTop` / `directUnder` 这样的观测量），
                // 而它两侧取的**是同一对常量**，所以不可能再漂成两种速度。
                val forward = targetState.order >= initialState.order

                // 角色 → 行程。两条都是**方向无关**的常量。
                //
                // ⚠️ 1.0 是"终点干净"的充要条件（1.7.1 已论证，`MotionTokensTest` 钉着）：
                // 栈顶那页在 `t=1` 必须已完全移出视口，否则 `AnimatedContent` 删掉它时
                // 会有一帧硬切。它与"下层走多少"是两个独立的事 —— 1.7.0 的错误正是
                // 用 `Cover = 1 − Reveal` 把两者绑成"和恒为 w"。
                val topTravel = Motion.NavPageFullWidth       // 1.00w：栈顶那页
                val underTravel = Motion.NavPagePopReveal     // 0.25w：下层那页（== Parallax）

                // `AnimatedContent` 里 enter 槽 = 转场结束时可见的那页（栈顶进去 / 下层被揭开），
                // exit 槽 = 转场开始时可见的那页（下层被盖 / 栈顶飞出）。
                val enterTravel = if (forward) topTravel else underTravel
                val exitTravel = if (forward) underTravel else topTravel

                val enter = slideInHorizontally(
                    animationSpec = Motion.navPageEnter(forward),
                    initialOffsetX = { width ->
                        // 栈顶：从右边缘 +1.0w 进来；下层：从左 −0.25w 归位。
                        (width * enterTravel).toInt() * if (forward) 1 else -1
                    },
                )
                val exit = slideOutHorizontally(
                    animationSpec = Motion.navPageExit(forward),
                    targetOffsetX = { width ->
                        // 下层：往左退到 −0.25w；栈顶：往右走到 +1.0w 出屏。
                        (width * exitTravel).toInt() * if (forward) -1 else 1
                    },
                )
                // Keep the covering page on top in both directions, including interrupted returns.
                (enter togetherWith exit).apply { targetContentZIndex = targetState.order.toFloat() }
            },
            label = "onboarding",
        ) { current ->
            // 页面 + 它的遮罩装进**同一个盒**，这正是"遮罩跟着这一页一起横移"的实现方式。
            //
            // 为什么不能把 `PageDimScrim()` 直接平铺在页面后面（不包 Box）：
            // 遮罩必须画在**这一页之上**（页面是不透明的，画在下面等于没画）；而它又必须
            // 与这一页受**同一段** `AnimatedContent` 位移变换 —— 只有这样，遮罩盖住的才是
            // "正在往左退出去的那一页"，而不是连新推入的页一起压暗（miuix 的新页是全亮的）。
            //
            // `AnimatedContent` 的 enter/exit 变换作用在**整个 content lambda 的子树**上
            // （内部通过 `Modifier.animateEnterExit` 挂在包裹层），所以这个 Box 的
            // 页面与遮罩天然共享同一个 graphiceLayer 位移。
            // Never record a WebView or media surface, including the outgoing frame during a pop.
            Box(modifier = Modifier.fillMaxSize().cuGlassMenuBackdrop(ftpHost.takeIf { current == route && current.canSampleForFtp() })) {
                when (current) {
                Route.Welcome, Route.Grant -> com.cufiles.ui.guide.FirstRun(
                    resumeAccess = current == Route.Grant,
                    onComplete = { stack = NavBackStack.resetTo(stack, Route.Browser) },
                )
                Route.Notices -> com.cufiles.ui.guide.NoticesPage(onBack = { popOnce() }, onMessage = showAppMessage)
                Route.Browser -> BrowserScreen(
                    onLocalFtp = { ftpOpen = true },
                    browserTasks = browserTasks,
                    directorySearch = directorySearch,
                    fileOrigin = fileOrigin,
                    htmlDraft = previewHtml.orEmpty(),
                    onPreviewHtml = { html ->
                        previewHtml = html
                        sidebarOpen = false
                        push(Route.HtmlPreview)
                    },
                    onRequestOpenMedia = { request ->
                        mediaRequest = request
                        push(Route.MediaViewer)
                    },
                    onRequestOpenFont = { entry ->
                        fontEntry = entry
                        push(Route.FontViewer)
                    },
                    // ── 0.1.24 t14 ③：编辑器草稿的**唯一入口** ────────────────
                    //
                    // 内容在这里落进 `editorDraft`（`remember`，**不进 Bundle**），
                    // 然后压栈到 `Route.Editor`。
                    //
                    // ## 为什么草稿不放 Bundle（用户要求"旋转/重建不丢"）
                    //
                    // 用户在编辑器里可能有几 MB 文本。`rememberSaveable` 会尝试把它
                    // 塞进 `savedInstanceState` —— 超过 `TransactionTooLargeException`
                    // 阈值（约 500KB~1MB）会**直接崩**，而那正是"用户以为存着、其实全丢"。
                    // ⇒ 与 `settingsScrollBehavior` 同一形态：**提到导航层用 `remember`**。
                    onRequestOpenEditor = { entry, knownHead ->
                        // ## 0.1.27 t31 N-6b：**`knownHead` 实传**（不再硬编码 null）
                        //
                        // 改前这里是 `knownHead = null` ⇒ 编辑器 `load(knownHead = null)`
                        // ⇒ **把探测阶段读过的 8KB 又读了一遍**：
                        // - 远端：多一次网络往返
                        // - 且"判定用的字节"与"显示用的字节"可能不是同一份
                        //   （文件在这期间被改就会错位 —— 那正是 `TextSniffResult.head` 存在的理由）
                        //
                        // 用户原话：「远端探测以后正式读取**不能丢掉开头那几 KB**」。
                        //
                        editorDraft = EditorDraft(entry = entry, knownHead = knownHead)
                        stack = NavBackStack.push(stack, Route.Editor)
                    },
                    // 导航器由本层持有（见 [navHostNavigator] 的说明）：设置页进出一次，
                    // 两栏的目录与历史原样保留 —— 这就是"返回回上一次界面"的可观测含义。
                    navigator = navHostNavigator,
                    onExitToOnboarding = {
                        // 回到引导起点：保留"已读协议"的事实（协议门禁不重复强制），
                        // 但让用户看到欢迎页而不是直接又被弹回来。
                        //
                        // 1.4.0 起这**不是**返回键的默认行为（顶层返回是「再按一次退出」，
                        // 见 BrowserScreen 的 BackHandler）。保留这条通道是为了让
                        // 授权失效之类的显式"回引导"路径存在；它同时把栈重置成单页。
                        stack = NavBackStack.resetTo(stack, Route.Welcome)
                    },
                    // 侧栏右上角的齿轮（1.2.0 第 ④ 条）。侧栏外壳由 sidebar-engineer
                    // 负责，这里只接一次**压栈** —— 返回时弹栈就回到浏览器，
                    // 而不是硬编码跳 `Route.Browser`（那正是用户抱怨的那条）。
                    //
                    // 1.5.0（用户第 ⑤ 条）：**在压栈之前**把"侧栏是开着的"这个意图记下来。
                    //
                    // `BrowserScreen` 是**先**调本回调、**再**关抽屉的（顺序见它那一处注释），
                    // 所以这里读到的 `sidebarOpen` 正是"用户从侧栏进来的"那一刻的真值。
                    // 返回时由 [restoreSidebarAfterSettings] 在弹栈前恢复。
                    onOpenSettings = {
                        sidebarWasOpen = sidebarOpen
                        push(Route.Settings)
                    },
                    // 1.5.0：侧栏展开态的受控进出（见 [sidebarOpen] 的说明）。
                    sidebarOpen = sidebarOpen,
                    onSidebarOpenChange = { sidebarOpen = it },
                )

                Route.Settings -> SettingsScreen(
                    // 用户第 ④ 条：「返回后直接到主界面了，而不是上一次界面」。
                    // 弹栈 ⇒ 回**进设置之前的那一页**（当前就是浏览器，且目录停在原处）。
                    //
                    // 1.5.0（用户第 ⑤ 条）：**先**恢复侧栏展开态、**再**弹栈 ——
                    // 顺序决定"返回的第一帧"是不是已经展开（见 [restoreSidebarAfterSettings]）。
                    // 这里没有具名 `Route.` 引用，`NavHostWiringGuardTest` 的两条断言都成立。
                    onBack = {
                        restoreSidebarAfterSettings()
                        popOnce()
                    },
                    // 1.3.0 第 ② 条：关于是**单独按钮进入**的子页 ⇒ 压栈到 [Route.About]。
                    // 不直接 `route = Route.About`：那是"替换当前页"，返回时会跳过设置页。
                    onOpenAbout = { push(Route.About) },
                    onOpenMcp = { push(Route.Mcp) },
                    onOpenNotices = { push(Route.Notices) },
                    // 1.7.2（用户第 ② 条）：滚动位置与顶栏折叠态由**本层**持有 ——
                    // 否则进关于页时这一支被 `AnimatedContent` 回收，返回后整页跳一下。
                    // 完整实测与推导见 [settingsScrollBehavior] 那一段。
                    scrollBehavior = settingsScrollBehavior,
                    listState = settingsListState,
                )

                Route.Mcp -> com.cufiles.ui.settings.McpSettingsScreen { popOnce() }
                Route.About -> AboutScreen(
                    onMessage = showAppMessage,
                    onOpenLicenses = { push(Route.Licenses) },
                    // 关于页的返回 = 弹栈 ⇒ 回**设置页**（不是浏览器）。
                    // 这正是"返回回上一界面"在第二层子页上的体现：栈里是
                    // [Browser, Settings, About]，弹一次就是 Settings。
                    onBack = { popOnce() },
                )

                Route.Licenses -> com.cufiles.ui.settings.LicensesScreen(onBack = { popOnce() })
                Route.HtmlPreview -> {
                    val html = previewHtml
                    if (html == null) LaunchedEffect(Unit) { popOnce() }
                    else com.cufiles.ui.editor.HtmlPreviewScreen(html, transition.currentState == EnterExitState.Visible) { popOnce() }
                }
                Route.MediaViewer -> {
                    val request = mediaRequest
                    if (request == null) LaunchedEffect(Unit) { stack = NavBackStack.resetTo(stack, Route.Browser) }
                    else {
                        androidx.compose.runtime.DisposableEffect(request) {
                            onDispose { if (mediaRequest === request) mediaRequest = null }
                        }
                        com.cufiles.ui.media.MediaViewer(request) { popOnce() }
                    }
                }
                Route.FontViewer -> {
                    val entry = fontEntry
                    if (entry == null) LaunchedEffect(Unit) { stack = NavBackStack.resetTo(stack, Route.Browser) }
                    else com.cufiles.ui.font.FontViewer(entry, onBack = { popOnce() })
                }
                Route.Editor -> {
                    // ── 0.1.27 t22：**全新编辑器页面**（取代 t14 的只读预览）──────────
                    //
                    // ## 三件用户报的缺陷，各自的修法在哪
                    //
                    // 1. 「点正文没反应」 ⇒ `EditableBody` 是 `BasicTextField`，
                    //    `value = buffer.value`、`onValueChange = buffer::acceptIme`（不再用 `Text`）。
                    // 2. 「返回甚至回到桌面」 ⇒ `EditorDestination` 内有**唯一** `BackHandler`，
                    //    三个入口都走 `requestLeaveEditor()`；本页只 `popOnce()`，
                    //    **不** `finish()`、**不**清栈。
                    // 编辑器与文件页共用 Dimens、文件类型图标和主题色。
                    //
                    // ## `knownHead` 已实传（0.1.27 t31 N-6b / t41 N-12 改准）
                    //
                    // ⚠️ 这段注释曾写「`knownHead = null`（只是少省一次读，不是正确性依赖）」——
                    // **那已过期**：t31 把 `onRequestOpenEditor` 的签名加了第三参，
                    // 现在 `knownHead` 是**实参**（来自 `OpenRoute.Editor.sniff.head`）。
                    //
                    // 用户原话：「远端探测以后正式读取**不能丢掉开头那几 KB**」⇒
                    // - 远端：省一次网络往返
                    // - 且"判定用的字节"与"显示用的字节"是**同一份**
                    //   （否则文件在这期间被改就会错位）
                    //
                    // ⚠️ 仍存在的过渡：`EditorDraft.text` 是浏览器层读出的全文
                    //（新版 `EditorController` 自己经 `EditorDocumentIO` 有界读 + 严格探测）。
                    // 解除条件是删掉 `EditorDraft.text`，**但 `knownHead` 这条已经对了**。
                    val draft = editorDraft
                    if (draft == null) {
                        // 会话丢失（进程被杀后直接恢复到 Editor 路由）⇒ 明确回退，
                        // **不显示空白编辑器**（那会让用户以为文件是空的）。
                        LaunchedEffect(Unit) {
                            stack = NavBackStack.resetTo(stack, Route.Browser)
                        }
                    } else {
                        val ref = remember(draft.entry.id) {
                            com.cufiles.core.editor.EditorDocumentRef(
                                location = draft.entry.toLocation(),
                                displayName = draft.entry.name,
                                readOnly = draft.entry.document != null && !draft.entry.permissions.writable,
                            )
                        }
                        // IO / 草稿存储随导航图建一次（不随文档重建；controller 内部按 generation 区分会话）。
                        val editorIo = remember(draft.entry.document) {
                            if (draft.entry.document == null) com.cufiles.core.editor.LocalEditorDocumentIO()
                            else com.cufiles.data.treeEditor(context)
                        }
                        val editorDrafts = remember(context) {
                            com.cufiles.core.editor.EditorDraftStore(
                                java.io.File(context.filesDir, "editor-drafts"),
                            )
                        }
                        com.cufiles.ui.editor.EditorDestination(
                            ref = ref,
                            entry = draft.entry,
                            knownHead = draft.knownHead,
                            io = editorIo,
                            drafts = editorDrafts,
                            onPop = { popOnce() },
                            onMessage = showAppMessage,
                        )
                    }
                }
                }
                // 遮罩画在页面**之上**：页面自己铺了不透明底色，画在下面等于没画。
                //
                // `forward` 必须传下去：miuix 的遮罩画在**被盖住的那页**上
                // （`scrimFraction = relativeDepth`），而"被盖住"在前进/返回两个方向
                // 上指的是**不同的那一页**。判据推导见 `PageDimScrim` 的注释。
                PageDimScrim(forward = transitionForward)
            }
            androidx.activity.compose.BackHandler(enabled = current != route) { }
        }

        // 0.1.67：导航层专属 Toast（编辑器 / 启动授权失效）—— 底部居中。
        // 有底栏的路由把底栏高度让出来；Browser 底栏 = 50dp，Grant 底部操作区约 144dp。
        val bottomBarOffset = when (route) {
            Route.Browser -> 50.dp
            Route.Grant -> 144.dp
            else -> 0.dp
        }
        CuToastHost(
            state = appToastState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = bottomBarOffset),
        )
        if (ftpOpen && route != Route.Grant && route != Route.Welcome) {
            LocalFtpPanel(ftpHost.takeIf { route.canSampleForFtp() }, onDismiss = { ftpOpen = false })
        }
        com.cufiles.ui.settings.McpApprovalHost(ftpHost.takeIf { !ftpOpen && route.canSampleForFtp() })
    }
}

private fun Route.canSampleForFtp() = this != Route.HtmlPreview && this != Route.Editor && this != Route.MediaViewer

/** A full-screen tool can share its caller's live state while using the same page motion as the root. */
@Composable
internal fun <T : Any> ToolPageHost(
    child: T?,
    detail: @Composable (T) -> Unit,
    parent: @Composable () -> Unit,
) {
    val forward = child != null
    AnimatedContent(targetState = child, modifier = Modifier.fillMaxSize(), transitionSpec = {
        val enter = slideInHorizontally(Motion.navPageEnter(forward)) { width ->
            if (forward) width else -(width * Motion.NavPagePopReveal).toInt()
        }
        val exit = slideOutHorizontally(Motion.navPageExit(forward)) { width ->
            if (forward) -(width * Motion.NavPagePopReveal).toInt() else width
        }
        (enter togetherWith exit).apply { targetContentZIndex = if (forward) 1f else -1f }
    }, label = "toolPage") { page ->
        Box(Modifier.fillMaxSize()) {
            if (page == null) parent() else detail(page)
            PageDimScrim(forward = forward)
        }
        // An exiting page still owns its BackHandler until the animation ends.
        androidx.activity.compose.BackHandler(enabled = page != child) { }
    }
}

/**
 * 整页转场时叠在**自己身上**的那层黑色遮罩（miuix `NavDisplayEffects.dimAmount`）。
 *
 * ## 这个遮罩是谁的、什么时候画
 *
 * 只画在"**被盖住 / 被揭开**的那一页"上，不画在正在飞入飞出的顶位页上
 * （miuix 的顶位页永远全亮，见下表）。判定见本函数末尾的 `when`。
 *
 * | 方向 | 这一页 | 遮罩 |
 * |---|---|---|
 * | 前进 | 新页（顶位） | **不暗**（`relativeDepth = 0`） |
 * | 前进 | 旧页（被盖住） | `0 → 0.5`（`relativeDepth 0→1`） |
 * | 返回 | 旧页（顶位，飞出） | **不暗**（`relativeDepth = 0`） |
 * | 返回 | 被揭开页（下面） | `0.5 → 0`（`relativeDepth 1→0`） |
 *
 * ⚠️ 表里"正在进场"那一列在**两个方向上都成立**，所以判据不能只看页的状态 ——
 * `AnimatedContent` 的每页（包括返回时被揭开的那页）都是从 `PreEnter` 起步的，
 * 靠状态区分不出来。必须**同时**看方向（`forward`），这也正是 miuix 里
 * `relativeDepth` 的含义：它本身是**有符号的深度**，方向已经写在这个符号里了。
 *
 * ============================================================================
 * ## 0.1.23（用户第 ⑨ 条「帧率硬是比那个低一点」）：遮罩**不再驱动重组**
 * ============================================================================
 *
 * ### 改前（本函数的上一版，这里是最贵的一处）
 *
 * ```kotlin
 * val dim = remember { Animatable(startAt) }          // ← 一个 Compose 状态
 * LaunchedEffect(transition, forward) {
 *     dim.animateTo(endAt, Motion.navPageExit(forward))   // ← **第二条**动画时钟
 * }
 * Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dim.value...)))
 * ```
 *
 * 它有两个独立的问题，**都会在转场的每一帧发生**：
 *
 * | # | 问题 | 每一帧的代价 |
 * |---|---|---|
 * | 1 | `dim.value` 在**组合期**被读 | 遮罩每变化一帧 ⇒ **整个 `PageDimScrim` 重组**（`background()` 的 `Color` 对象重新分配、`Box` 重新组合） |
 * | 2 | 自己再起一条 `Animatable` + `LaunchedEffect` | 转场期间**两个**动画时钟同时跑（`AnimatedContent` 的位移 + 这一条），各自独立请求帧、独立失效 |
 *
 * 第 2 条与参考实现的结构**根本不同**。参考实现（`NexioSchedule`
 * `ui/navigation/AppNavHost.kt:263-265、345-349`）**没有**第二条时钟 ——
 * 它的遮罩是一个 `drawBehind { }` lambda，读的是**同一个** `progress`：
 *
 * ```kotlin
 * val scrimAlpha: () -> Float = { if (progress.value < 1f) NAV_BG_DIM * progress.value else 0f }
 * ...
 * Modifier.drawBehind {
 *     val alpha = scrimAlpha()
 *     if (alpha > 0.001f) drawRect(Color.Black.copy(alpha = alpha))
 * }
 * ```
 *
 * 关键差别是**读快照状态的位置**：`drawBehind` 的 lambda 在**绘制阶段**执行，
 * 读 `progress.value` 只会让这一层**失效重画**（`invalidateDraw`），
 * **不进入重组**。位移那一层的 `fraction` lambda 也是同样处理
 * （`Modifier.layout { ... place(fraction() * width) }` —— 在**布局阶段**读）。
 *
 * 参考实现的注释把这条写成了硬规矩（`AppNavHost.kt:299-304`）：
 * > 不用 `offset`（位移进入 constraints，每帧重测）或 `graphicsLayer`（离屏 layer 干扰
 * > `layerBackdrop` 采样）。
 *
 * ### 改后：走**同一条**时钟、在**绘制阶段**读值
 *
 * `AnimatedContent` **没有**像参考实现那样把 `progress` 暴露成可读的 `Float`，
 * 但它给了每页自己的 `transition`（`Transition<EnterExitState>`）。于是这里读
 * **`transition` 的动画值**（`animateFloat`，一个 `State<Float>`）——
 * 它与位移**同一个 driver、同一段时长、同一条曲线**（都是 `Motion.navPageExit(forward)`），
 * 只是读取的位置从组合期挪到了绘制期。
 *
 * ```
 * 改前：dim.value 在组合期读  ⇒ 每帧重组 1 次 PageDimScrim
 * 改后：scrim.value 在绘制期读 ⇒ 每帧只 invalidateDraw 1 次（不重组）
 * ```
 *
 * 用 `Modifier.drawBehind` 而不是 `.background(Color)`：后者要构造一个新的
 * `Color`（`copy(alpha=…)`）+ 一层 `Background` 修饰符节点，而 `drawBehind` 只在
 * 需要画的时候调 `drawRect`。这与参考实现逐行同一个做法。
 *
 * ⚠️ **不要**把这里改成 `graphicsLayer { alpha = ... }`：那会给这一页加一个
 * **离屏 layer**（整页渲染到一张纹理再合成），在本机（swiftshader 软件 GPU）上
 * 等于把整页多画一遍 —— 正是用户说的"帧率低一点"。参考实现同样明确避开了它。
 *
 * @param forward 本次转场方向（`targetState.order >= initialState.order`）。
 *   由调用点算一次传进来 —— 遮罩必须知道自己在哪个方向上，因为"被盖住的那页"
 *   在两个方向上**不是同一页**。
 */
@Composable
private fun AnimatedContentScope.PageDimScrim(forward: Boolean) {
    // `Transition<EnterExitState>` 暴露 `currentState` / `targetState`
    // （`initialState` 只在 `AnimatedContentTransitionScope` 上，`AnimatedContentScope.transition` 没有）：
    //
    // | 这一页 | currentState | targetState |
    // |---|---|---|
    // | 正在进场 | `PreEnter` | `Visible` |
    // | 静止 | `Visible` | `Visible` |
    // | 正在退出 | `Visible` | `PostExit` |
    // | 退出过又被揭开（返回时下面那页） | `PostExit` | `Visible` |
    val current = transition.currentState
    val target = transition.targetState

    val isLeaving = target == EnterExitState.PostExit
    val isEntering = current == EnterExitState.PreEnter && target == EnterExitState.Visible

    // 谁需要遮罩、往哪个方向走（见上面那张四行表）。
    //
    // ⚠️ `AnimatedContent` 的每页都从 `PreEnter` 起步（**包括**返回时被揭开的那页 ——
    // 它同样是一个新组合的实例），所以"被揭开页"与"新推入页"在状态上**不可区分**。
    // 因此判据不能按"页的身份"，只能按**方向**。
    val startAt: Float
    val endAt: Float
    when {
        isLeaving && forward -> { startAt = 0f; endAt = Motion.NavPageDim }
        isEntering && !forward -> { startAt = Motion.NavPageDim; endAt = 0f }
        // 其余（顶位页进场 / 顶位页飞出 / 静止页）在 miuix 里 relativeDepth = 0 ⇒ 不建遮罩。
        else -> return
    }

    // ⚠️ `remember { }` 必须**无 key**。
    //
    // `AnimatedContent` 的 content lambda 是**按 targetState 分实例**的，同一页在
    // 一次转场里只会组合出一个实例 ⇒ 这个 `remember` 天然是"一次转场一份"。
    // 若给它加 key（例如 `remember(current) { }`），换页时会重新分配一个
    // `animateFloat`，快速连点（本期转场还没跑完就发起下一期）会从头再播一遍，
    // 表现是遮罩"跳一下再从头暗"。
    //
    // `transition.animateFloat`（而不是 `Animatable` + `LaunchedEffect`）：
    // 它是 `Transition` 的**派生动画值**，与位移共用同一个 `Transition` 实例 ——
    // 不需自起协程、不需 `MutatorMutex`，一次转场里只有**一个**时钟在跑。
    // 这正是"参考实现只有一条 `progress`"在 `AnimatedContent` 世界里的等价物。
    val scrim = transition.animateFloat(
        transitionSpec = { Motion.navPageExit(forward) },
        label = "pageDimScrim",
    ) { state ->
        // ⚠️ 这个映射的**唯一正确形状**：`startAt` 必须绑在 `current`（本次转场
        // 的起点状态）上，`endAt` 绑在其余一切状态上。
        //
        // ## 为什么不能按状态名硬编码（本函数的第一版在这里写错过，已实测抓出）
        //
        // 第一版写的是：
        // ```kotlin
        // when {
        //     state == EnterExitState.PostExit -> if (forward) endAt else startAt
        //     state == EnterExitState.PreEnter -> startAt
        //     else -> endAt
        // }
        // ```
        // 它在 **push 的"被盖住的旧页"** 上直接错成"恒 0.5"：
        //
        // | push · 正在退出的旧页 | `current` | `target` | 期望 | 第一版实际 |
        // |---|---|---|---|---|
        // | 值 | `Visible` | `PostExit` | `0 → 0.5` | `0.5 → 0.5`（**全程最暗，不动**）|
        //
        // 原因是 `forward == true` 时 `PostExit → endAt`、`Visible`（走 `else`）也是
        // `endAt` —— 两个状态映射到同一个值，动画就没有行程了。
        //
        // 换成"按 `current` 判"之后两个方向都对：
        //
        // | 场景 | `current` | `target` | 结果 |
        // |---|---|---|---|
        // | push · 被盖住的旧页 | `Visible` | `PostExit` | `Visible→startAt(0)`、`PostExit→endAt(0.5)` ✅ |
        // | pop · 被揭开的下一页 | `PostExit` | `Visible` | `PostExit→startAt(0.5)`、`Visible→endAt(0)` ✅ |
        //
        // 这与被替换掉的 `Animatable(startAt).animateTo(endAt)` **逐帧等价**：
        // 旧写法也是"从 `startAt` 出发、到 `endAt` 结束"，只是时钟是第二条。
        if (state == current) startAt else endAt
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            // 绘制阶段读 `scrim.value`：只失效重画，**不重组**（见上面整段说明）。
            .drawBehind {
                val alpha = scrim.value.coerceIn(0f, Motion.NavPageDim)
                if (alpha > 0.001f) drawRect(Color.Black, alpha = alpha)
            },
    )
}

/**
 * 依据 Miuix 实际渲染出的背景亮度，设置系统栏图标的明暗。
 *
 * 为什么不能直接用 `isSystemInDarkTheme()`：配色由 `ThemeController` 决定，
 * 支持 `ColorSchemeMode.Light / Dark` 的显式覆盖，也可能被 Monet 动态取色改变。
 * 一旦两者相反，深色背景上会画深色图标 → 状态栏时间/电量几乎不可见（实测踩到过）。
 *
 * 用 `background.luminance()` 反推是唯一稳妥的做法（与 Miuix 内部判定深色主题
 * 的口径一致，见 `MiuixTheme` 里 `isDark = background.luminance() < 0.5f`）。
 */
@Composable
internal fun SystemBarAppearance(surface: Color = MiuixTheme.colorScheme.surface) {
    val activity = LocalActivity.current
    val view = LocalView.current
    LaunchedEffect(activity, surface) {
        val color = surface.toArgb()
        activity?.window?.let { window ->
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(color))
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                window.isNavigationBarContrastEnforced = false
                @Suppress("DEPRECATION")
                if (android.os.Build.VERSION.SDK_INT < 35) window.isStatusBarContrastEnforced = false
            }
        }
        if (activity != null && android.os.Build.VERSION.SDK_INT >= 33) {
            activity.setTaskDescription(android.app.ActivityManager.TaskDescription.Builder()
                .setLabel(activity.getString(com.cufiles.R.string.app_name))
                .setPrimaryColor(color).setBackgroundColor(color)
                .setStatusBarColor(color).setNavigationBarColor(color).build())
        }
    }
    val isDarkBackground = MiuixTheme.colorScheme.background.luminance() < 0.5f
    SideEffect {
        val window = activity?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        // 深色背景 → 需要浅色（light）图标，故 appearance 位取反。
        controller.isAppearanceLightStatusBars = !isDarkBackground
        controller.isAppearanceLightNavigationBars = !isDarkBackground
    }
}

/** Folder entered from a file detail has a return point separate from the launcher task. */
class FileOrigin(val directory: com.cufiles.core.FileLocation.LocalPath, val filename: String?, val close: () -> Unit) {
    internal val retention = com.cufiles.ui.browser.BrowserContentRetention()
    internal var revealed = false

    internal fun atBoundary(location: com.cufiles.core.FileLocation): Boolean {
        val path = (location as? com.cufiles.core.FileLocation.LocalPath)?.path ?: return true
        return !path.startsWith(directory.path.trimEnd('/') + "/")
    }
}

/**
 * 编辑器路由参数（0.1.27 t22 收口；原 0.1.24 t14 的「草稿」已退役）。
 *
 * ## 它现在只装「打开哪一条」
 *
 * t14 时这里还带着浏览器层读出的整段 `text` / 固定 `"UTF-8"` / 换行风格。
 * 新版编辑器**自己**经 `EditorController` → `EditorDocumentIO` 有界读 + 严格编码探测，
 * 所以那些字段已**结构性移除**（不是留着不用 —— 留着会让下一个人以为浏览器那份文本还在被信）。
 *
 * ## 为什么不进 Bundle
 *
 * 仍然不放 `rememberSaveable`：`FileEntry` 不是 Bundle 友好类型，
 * 且路由参数的存活语义与「文档会话」一致 —— 进程重建归零并**明确回退**到浏览器。
 *
 * @property entry 被打开的那一条（`toLocation()` 推出 `EditorDocumentRef`，`name` 作标题）。
 * @property knownHead 探测阶段已读到的文件头（`OpenRoute.Editor.sniff.head`）。
 *   **0.1.27 t31 起是实参，不再是 `null`** —— `onRequestOpenEditor` 的签名已携带它。
 *   用户要求「远端探测以后正式读取**不能丢掉开头那几 KB**」。
 *   （⚠️ 此前这段 KDoc 写「过渡适配期间恒为 `null`」，与实现相反 —— t41 N-12 改准。）
 */
data class EditorDraft(
    val entry: com.cufiles.data.FileEntry,
    val knownHead: ByteArray? = null,
)

/**
 * 转场方向判据：从 [from] 到 [to] 是不是**前进**（0.1.24 t14）。
 *
 * ## 为什么必须是一个具名纯函数，而不是内联在 `remember` 里
 *
 * 内联写法（`route.order >= directionAnchor.value.order`）**没法被单测直接断言** ——
 * 测试只能再写一遍 `>=`，于是**测的和用的不是同一个式子**（两份判据会漂）。
 *
 * ## 它守的具体隐患：**两个路由取了同一个 `order`**
 *
 * `Route` 的 `order` 是手写的（`Welcome=0 … About=5`）。**新增路由时若取了一个已有号**，
 * 下面这条就断：
 *
 * ```
 * navForward(Settings, Editor)  // order 相同 ⇒ >= 为真 ⇒ 判成"前进"
 * navForward(Editor,  Settings) // 同上      ⇒ 也判成"前进"   ← 两个方向都"前进"
 * ```
 * ⇒ **`Settings ↔ Editor` 互跳时转场方向都是"前进"**，返回时页面会**反向飞入**。
 * 而它**不会报错**，只是观感不对 —— 所以需要一条测试提前拦住。
 *
 * @param from 上一帧渲染的页。
 * @param to 本帧要渲染的页。
 * @return `true` = 前进（页面从右推入）；`false` = 返回（从左揭开）。
 */
internal fun navForward(from: Route, to: Route): Boolean = to.order >= from.order

/**
 * 只装"上一次渲染过的是哪一页"的**普通持有者**（不是快照状态）。
 *
 * 为什么不用 `mutableStateOf`：那是本轮踩过的坑 —— 在 `SideEffect` 里写一个
 * 被组合读到的 `MutableState` 会立刻触发下一轮重组，那一轮里
 * `route == previous`，方向判据就翻回 `true`，遮罩整段失效。
 * 这里只做"记账"，不需要驱动任何 UI，因此**故意**不放进快照系统。
 *
 * @see transitionForward 的注释（`AppNavHost` 内）有完整的失败过程与实测数据。
 */
private class RouteDirectionAnchor(var value: Route)

/** 0.1.65：授权失效提示里的通道中文名（与设置页/授权页同一套文案资源）。 */
private fun grantMethodLabel(
    context: android.content.Context,
    method: com.cufiles.core.GrantMethod,
): String = when (method) {
    com.cufiles.core.GrantMethod.NATIVE -> context.getString(R.string.settings_grant_native_name)
    com.cufiles.core.GrantMethod.SHIZUKU -> context.getString(R.string.settings_grant_shizuku_name)
    com.cufiles.core.GrantMethod.DHIZUKU -> "Dhizuku"
    com.cufiles.core.GrantMethod.ROOT -> context.getString(R.string.settings_grant_root_name)
}

internal fun initialRoute(
    context: android.content.Context,
    currentAgreementVersion: String = AgreementText.VERSION,
): Route {
    val accepted = OnboardingStore.agreementAccepted(context, currentAgreementVersion)
    if (!accepted) return Route.Welcome
    return routeFor(
        agreementAccepted = accepted,
        completed = GrantStateStore.hasCompletedSetup(context),
        pending = OnboardingStore.pendingStep(context, currentAgreementVersion) != null,
        nativeGranted = NativePermissionProbe.read(context) != com.cufiles.core.NativePermission.NONE,
    )
}

/** 原生权限可同步确认。仅有进阶权限时由引导宿主异步验证，不在主线程连接服务。 */
internal fun routeFor(agreementAccepted: Boolean, completed: Boolean, pending: Boolean, nativeGranted: Boolean): Route = when {
    !agreementAccepted -> Route.Welcome
    !completed || pending || !nativeGranted -> Route.Grant
    else -> Route.Browser
}

