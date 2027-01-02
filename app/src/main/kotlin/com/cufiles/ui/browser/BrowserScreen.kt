package com.cufiles.ui.browser

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.cufiles.ui.remote.RemoteStoreHost as RemoteStoreHostInBox
import com.cufiles.core.AccessModes
import com.cufiles.core.DirectorySizeCache
import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.GrantMethod
import com.cufiles.data.NativePermissionProbe
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.RemoteConnectionManager
import com.cufiles.core.ArchivePaths
import com.cufiles.core.ArchivePathRef
import com.cufiles.core.SizeText
import com.cufiles.data.ArchiveReader
import com.cufiles.data.ArchiveProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.cufiles.core.PathBreadcrumb
import com.cufiles.core.dropTargetInvalid
import com.cufiles.core.Paths
import com.cufiles.core.PathBarMode
import com.cufiles.core.PathBarStateMachine
import com.cufiles.core.Slot
import com.cufiles.ui.open.BuiltIn
import com.cufiles.ui.open.FileActionSheet
import com.cufiles.ui.open.FileRequest
import com.cufiles.data.AppSettings
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.core.FileLocation
import com.cufiles.data.remote.remoteUrlOf
import com.cufiles.data.NativeFileRepository
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.ShizukuBinderBridge
import com.cufiles.data.ShizukuPermission
import com.cufiles.data.StoragePaths
import com.cufiles.ui.ExitConfirmation
import com.cufiles.ui.Motion
import kotlinx.coroutines.isActive
import com.cufiles.ui.ExitOutcome
import com.cufiles.ui.glass.CuGlassMenuEntry
import com.cufiles.ui.glass.CuGlassMenuLayer
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.LocalCuGlassMenus
import com.cufiles.ui.glass.cuGlassMenuBackdrop
import com.cufiles.ui.glass.rememberCuGlassMenuBackdropHost
import com.cufiles.ui.sidebar.CuSidebar
import kotlinx.coroutines.launch
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.async
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import com.cufiles.ui.components.CuCopyPathHintHost
import com.cufiles.ui.components.CuCopyPathHintState
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.CuToastHost
import com.cufiles.ui.components.CuToastHostState
import com.cufiles.ui.components.CuToastTone
import com.cufiles.ui.components.CuTaskPanelHost
import com.cufiles.ui.components.CuTaskStatusBar
import com.cufiles.ui.components.toCuRemoteOpenPhase
import com.cufiles.ui.glass.CuGlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost

/**
 * 双栏文件浏览器 —— onboarding 与浏览器之间的**唯一**接口。
 *
 * 由 `ui/AppNavHost.kt` 调用：
 * ```kotlin
 * BrowserScreen(onExitToOnboarding = { navHost.resetToWelcome() })
 * ```
 *
 * 结构（**全界面只有一个 Miuix [Scaffold]**，所有 Overlay 弹窗都挂在它的 content 槽内）：
 * ```
 * Scaffold
 *  ├ topBar      : 侧栏 · 勾 · 面包屑⇄路径栏 · 笔⇄叉 · 小悬窗       ← 单行
 *  ├ bottomBar   : 回退 · 前进 · ＋ · 同步双箭头 · 上级              ← 只作用于激活槽
 *  ├ snackbarHost: 文件「暂不支持打开」/ 同步结果 / 新建结果
 *  └ content     : 左右等宽文件卡片，各自支持 PullToRefresh
 * ```
 *
 * **状态真值源**：所有导航（当前目录、back / forward、同步）都委托
 * [DualPaneNavigator]；本 Composable 不持有任何路径栈，只持有 UI 偏好
 * （排序 / 过滤 / 路径栏模式 / 弹窗显隐）。
 *
 * @param onExitToOnboarding 返回欢迎页（清空引导栈）。
 * @param repository 目录数据源；`null`（默认）表示按当前权限与 binder 代次
 *   自动构造（见 [rememberDefaultRepository]）。单测/预览可注入假仓库。
 * @param navigator 双栏导航器；`null`（默认）表示本页自己 `remember` 一个，
 *   从主存储根起步。**导航图会传它自己的实例进来**，见下一条。
 *
 * ## 1.4.0（用户第 ④ 条）：导航器为什么会从外面传进来
 *
 * 用户要求「设置页返回回**上一次界面**」。对浏览器来说，"上一次界面"不只是
 * "同一页"，还得是**同一个目录**：在 `/storage/emulated/0/DCIM` 打开侧栏 →
 * 设置 → 返回，必须还在 `DCIM`，两栏的历史也不该被清。
 *
 * 但浏览器在本页被路由换下时**整块回收**（`AppNavHost` 的 `AnimatedContent`），
 * 内部 `remember { DualPaneNavigator(...) }` 随之丢失；返回时重建一个"从主存储
 * 根起步"的新实例 —— 观感就是"返回把我踢回内部存储"。
 *
 * 所以导航图（`ui/AppNavHost.kt`）在自己的 `remember` 里持有导航器并传进来。
 * 默认 `null` 保留原行为，单测 / `@Preview` / 只嵌一个浏览器的宿主无需改动。
 */
@Composable
fun BrowserScreen(
    onExitToOnboarding: () -> Unit,
    browserTasks: BrowserTasks,
    directorySearch: DirectorySearch,
    htmlDraft: String,
    onPreviewHtml: (String) -> Unit,
    onLocalFtp: () -> Unit,
    modifier: Modifier = Modifier,
    // binder 代次：**必须在本函数体外算出来**，再显式传进 `rememberDefaultRepository`。
    // 默认参数的求值顺序在 Compose 里是「按声明顺序、在函数体内」，
    // 若把它写进默认参数里，`rememberDefaultRepository()` 会先于它求值 ——
    // 于是 binder 到达那一刻拿到的是**旧代次**，仓库不重建，反馈 ② 原样复现。
    repository: FileRepository? = null,
    // 1.2.0：侧栏右上角的设置入口。
    //
    // **带默认值**是刻意的：现有调用点（`ui/AppNavHost.kt` 的
    // `Route.Browser -> BrowserScreen(...)`）与将来的预览 / 单测都不必立刻改；
    // 路由由导航层（另一位同事的 in-scope）接上，本文件只负责把这个点击
    // 变成一次回调。默认 `{}` 意味着"没接路由时点了没反应"——
    // 而不是崩溃，也不是把一个假的空设置页推上来。
    onOpenSettings: () -> Unit = {},
    /** 已探测的头部字节随条目交给编辑器，全文只读一次。 */
    onRequestOpenEditor: (com.cufiles.data.FileEntry, ByteArray?) -> Unit = { _, _ -> },
    onRequestOpenFont: (com.cufiles.data.FileEntry) -> Unit,
    onRequestOpenMedia: (com.cufiles.ui.media.MediaRequest) -> Unit,
    // 1.4.0：由导航图传进来的导航器（见函数注释最后一段）。`null` = 本页自己建。
    navigator: DualPaneNavigator? = null,
    fileOrigin: com.cufiles.ui.FileOrigin? = null,
    // ── 1.5.0（用户第 ⑤ 条）：侧栏展开态的**受控入口** ──────────────────────
    //
    // 用户原话：
    // > 「从设置页返回回到的不是**侧边栏展开时**而是主界面，修复」
    //
    // ## 为什么侧栏展开态必须由外面控制
    //
    // 本页在 `AppNavHost` 的 `AnimatedContent` 里是**按路由整块回收**的：切到设置页
    // 时组合树被销毁，`var sidebarVisible by remember` 随之丢失；返回时它是一个
    // **从 false 起步的新实例** —— 于是"侧栏 → 设置 → 返回"回到的是关着侧栏的主界面。
    // 这与 1.4.0 修的「返回被踢回内部存储」是**同一类缺陷**（局部状态活不过路由切换），
    // 修法也一样：把状态提到导航层（`AppNavHost`）`remember`，经这两个参数进出。
    //
    // ## 为什么是两个可选参数，而不是一个必填的 `sidebarVisible: Boolean`
    //
    // `BrowserScreen` 有三个调用方：导航图、`@Preview`、以及将来的分屏宿主。
    // 必填参数会逼所有调用点都维护一份状态（预览里还得自己 `remember` 一个）。
    // 这两个参数默认 `null` ⇒ **本页自己 `remember`**，语义与改动前**逐字一致**；
    // 导航图传了 ⇒ 用外面的那份，跨页保活。
    //
    // 换句话说：这不是"新增一个功能开关"，而是"把一个已有的局部状态变成可注入"。
    // @param sidebarOpen 侧栏是否展开；`null`（默认）= 本页自持。
    // @param onSidebarOpenChange 展开态变化回调（点击侧栏按钮 / 点遮罩 / 选中位置 /
    //   进入设置前主动关闭）；`null`（默认）= 只写本页局部状态。
    sidebarOpen: Boolean? = null,
    onSidebarOpenChange: ((Boolean) -> Unit)? = null,
    // ── 1.7.1（用户第 ⑦ 条）：文件夹大小的口径 ────────────────────────────────
    //
    // 它**必须**能由宿主替换（单测 / 预览），也必须能由本页绑定到「当前生效的仓库」——
    // 见下面 `directorySizes.bind(activeRepository)` 那一段。
    // 默认 `DirectorySizeCache.shared`：两栏共用一份缓存与同一个并发闸门。
    directorySizes: DirectorySizeCache = DirectorySizeCache.shared,
) {
    // Shizuku binder 代次：每到达 / 断开一次 +1。
    //
    // 用 `mutableIntStateOf` 而不是 `mutableStateOf<Int>`：后者会装箱，
    // 且 `Int` 的 `equals` 在快照系统里会走 `structuralEqualityPolicy`，
    // 行为虽然一致，但每次读都拆箱；这个值在重组路径上被读很多次。
    var shizukuEpoch by remember { mutableIntStateOf(0) }
    // 已经为哪个代次做过「兜底复问」。见下面 LaunchedEffect 的第 3 条硬约束。
    var settledEpoch by remember { mutableIntStateOf(-1) }
    val defaultRepository = rememberDefaultRepository(shizukuEpoch)
    val treeContext = LocalContext.current.applicationContext
    val trees = remember(treeContext) { com.cufiles.data.TreeStorage.get(treeContext) }
    val treeRecords by trees.records.collectAsState()
    val treeUi = remember { TreeActions() }
    val activeRepository = remember(trees, repository, defaultRepository) {
        com.cufiles.data.TreeRepository(trees, repository ?: defaultRepository)
    }

    val colors = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val toastHostState = remember { CuToastHostState() }
    val copyPathHintState = remember { CuCopyPathHintState() }
    // ── 0.1.42 t2：手指锚点方块的边长（px）────────────────────────────────
    //
    // 两条弹面板入口分处**两个不同的 composable**（本函数的 `onDragRelease` 闭包 /
    // `DualPaneBody` 的 pointerInput 协程）⇒ 边长必须从**同一个** `@Composable`
    // 取值点来（`rememberFingerAnchorSidePx`），否则就是同一个常量两份副本。
    // 令牌 `CuContextMenuMetrics.StartHeight`（44dp）与松手面板 `CuDropActionMenu.startRect`
    // 完全同源（用户说那个动画没问题 ⇒ 照它做）。
    val fingerAnchorSidePx = com.cufiles.ui.components.rememberFingerAnchorSidePx()
    // 剪贴板（用户第 ⑥ 条：笔图标长按复制路径）。取 Compose 的 `ClipboardManager`
    // 而不是 `android.content.ClipboardManager`：前者在 API 28+ 会走
    // `ClipDescription.EXTRA_IS_SENSITIVE` 那条更安全的写入路径，且不受
    // `getSystemService` 在预览/单测里返回桩的影响。
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current

    // 导航真值源：左右两栏都从主存储根起步。
    //
    // 1.4.0：优先用**导航图传进来的**那个实例（跨设置页进出保活，见函数注释）。
    // 拿不到（单测 / 预览 / 其他宿主）时才自己建一个 —— 语义与改动前完全一致。
    // 是否由**导航层**传入导航器（见上面那段注释）：决定要不要启用跨页内容保留区。
    // 必须在 `navigator` 被局部变量遮蔽之前记下来。
    val navigatorWasPassed = navigator != null
    val navigator = navigator ?: remember {
        DualPaneNavigator(
            leftInitial = StoragePaths.DEFAULT_HOME,
            rightInitial = StoragePaths.DEFAULT_HOME,
            activePane = Slot.LEFT,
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
    // 权限自救 / 回前台复探所需的 Context 与实时探测函数。
    //
    // **两个 Context 分工明确**（N-01 修复）：
    // - [appContext] 只用于 `NativePermissionProbe.read`（纯读，不持有界面），
    //   在 `remember` 里长期缓存也不会泄漏 Activity；
    // - [hostContext] 是 Activity Context，专门给会 `startActivity` 的
    //   「去授权」按钮用 —— 早先这里错传了 applicationContext，导致
    //   `startActivity` 缺 `FLAG_ACTIVITY_NEW_TASK` 直接抛异常，
    //   按钮点了毫无反应。
    //
    // 安全的引用方式：不用 `remember` 缓存 hostContext（避免 Activity 被闭包长期持有），
    // 每次重组都从 `LocalContext.current` 现取；`BrowserState` 本身由
    // `remember(repository)` 持有，这里通过 [androidx.compose.runtime.rememberUpdatedState]
    // 把最新的 Activity Context 传进去，既拿得到当前 Activity，又不会钉住旧实例。
    val appContext = LocalContext.current.applicationContext

    val hostContext = LocalContext.current
    val latestHostContext = rememberUpdatedState(hostContext)
    val permissionProbe = remember(appContext) { { NativePermissionProbe.read(appContext) } }

    // 重建键里**必须**包含 `activeRepository`：binder 每变一次代次，仓库就是新对象，
    // `BrowserState` 与它的两栏 `PaneUiState` 一起重建 —— 这是反馈 ②「自动恢复」的落点。
    // 只调 `reloadBoth()` 不够：它保留错误态，重读仍失败时用户看到的还是同一个错误。
    // 1.7.1 用户第 ⑤ 条：已加载内容的**跨实例保留区**（见 `BrowserContentRetention`）。
    //
    // 宿主要换一份（单测 / 预览）时可以传进来；默认用进程级实例。
    val retainedContent = fileOrigin?.retention ?: BrowserContentRetention.shared
    val openEditor by rememberUpdatedState(onRequestOpenEditor)

    var fileRequest by remember { mutableStateOf<FileRequest?>(null) }
    val fileMenuPassword = remember(scope) { ArchivePrompt(scope) }
    fun present(request: FileRequest) {
        if (fileRequest != null) return
        val archive = request.entries.firstOrNull { ArchivePaths.isArchiveLocation(it.toLocation()) }
        if (archive == null) fileRequest = request
        else fileMenuPassword.beforeCopy(archive.path) {
            if (fileRequest == null) fileRequest = request
        }
    }
    fun showTargets(entry: FileEntry, slot: Slot = navigator.activePane) {
        present(FileRequest(listOf(entry), slot, sharing = false))
    }
    var audioEntry by remember { mutableStateOf<FileEntry?>(null) }
    var apkEntry by remember { mutableStateOf<FileEntry?>(null) }

    /**
     * 上报宿主进入编辑器，`onOpenInEditor` 与「作为文本打开」共用。
     *
     * ## ⚠️ 本函数**不经 `route()`** —— 这正是「作为文本打开」不会死循环的唯一理由
     *
     * `route()` 把类型不明的文件判成 `OpenRoute.AskUser`；若「作为文本打开」再走一遍 `route()`，
     * 就又回到 `AskUser`。这里直接交给编辑器完成解码和编码选择。
     *
     * @param knownHead 判定时已读到的文件头（`OpenRoute.Editor.sniff.head`）；`null` = 从头读。
     */
    fun openInEditor(entry: com.cufiles.data.FileEntry, knownHead: ByteArray?) {
        // 仅编辑器读取全文。未知编码由信息面板选择，避免在导航前反复解码。
        openEditor(entry, knownHead)
    }

    val openFont by rememberUpdatedState(onRequestOpenFont)
    val openMedia by rememberUpdatedState(onRequestOpenMedia)
    val state = remember(activeRepository) {
        BrowserState(
            navigator = navigator,
            search = directorySearch,
            repository = activeRepository,
            scope = scope,
            onMessage = { message ->
                // Snackbar 通过协程排队，重复文案不会互相覆盖。
                scope.launch { toastHostState.showToast(message) }
            },
            contextProvider = { latestHostContext.value },
            permissionProbe = permissionProbe,
            // ⚠️ 只在**导航层传了自己的 navigator** 时才启用保留区。
            //
            // 为什么：保留区是**进程级**的，而"这块内容对哪一行有效"的真值源是
            // `navigator`。`@Preview` / 单测 / 未来的分屏宿主可能各自建一个从
            // 主存储根起步的导航器（`navigator == null` 那一支）—— 那时若也去读
            // 保留区，就会拿到**另一个宿主**留下的列表（同一个槽位、同一个目录）。
            // 生产路径一定由 `AppNavHost` 传 navigator，因此保留区在生产上**总是**生效；
            // 其他宿主默认**不共享**，行为与 1.7.0 逐字一致。
            retention = if (navigatorWasPassed) retainedContent else null,
            // ── 0.1.24 t14 ①：点击分派的两个出口（**必填，不给默认值**）────────
            //
            // 与 `onOpenSettings` / `onOpenAbout` 同构：状态机只上报"用户要做什么"，
            // 具体落点（路由 / 别的应用）由宿主决定。
            //
            // 编辑器与外部打开都已真实接通（0.1.27）；两个入口的**共用读法**见 [openInEditor]。
            onOpenInEditor = { entry, knownHead -> openInEditor(entry, knownHead) },
            onOpenExternal = { entry -> showTargets(entry) },
            onPreviewAudio = { entry -> audioEntry = entry },
            onPreviewApk = { entry -> apkEntry = entry },
            onOpenTree = { treeUi.pending = it },
            onPreviewFont = { entry -> openFont(entry) },
            onPreviewMedia = { entry, entries -> openMedia(com.cufiles.ui.media.MediaRequest.browser(entry, entries)) },
            onOpenUnknown = { entry -> showTargets(entry) },
        )
    }
    val mainBrowser = LocalActivity.current is com.cufiles.MainActivity
    androidx.compose.runtime.DisposableEffect(state, mainBrowser) {
        if (mainBrowser) com.cufiles.data.mcp.McpDirectory.show(state)
        onDispose { com.cufiles.data.mcp.McpDirectory.hide(state) }
    }


    // ── 文件操作悬窗（0.1.24 t5）────────────────────────────────────────
    //
    // 长按条目弹出的操作悬窗：动作清单与能力判定全部在
    // `ui/browser/FileContextMenu.kt` 与 `FileContextMenuHost.kt` 里，
    // 这里只把「两栏的目录读法 / 刷新 / 进入条目 / 提示通道」四件事接给它。
    //
    // ⚠️ 三个 `slot -> …` 的 lambda **必须**走 `state` 而不是各自缓存：
    // `state.current(slot)` 与 `state.refreshPane(slot)` 是既有语义的唯一入口，
    // 另写一份就会与浏览器自身的导航/刷新逻辑漂移。
    LaunchedEffect(state, fileOrigin) {
        if (fileOrigin != null && !fileOrigin.revealed) {
            fileOrigin.revealed = true
            fileOrigin.filename?.let { state.revealIncoming(fileOrigin.directory, it) }
        }
    }
    val fileMenu = rememberFileContextMenuState(
        repository = activeRepository,
        tasks = browserTasks,
        onMessage = { message ->
            // 与 `BrowserState.onMessage` 同一个口径：先 dismiss 再 show，
            // 连按两次不会把两条提示叠成一摞。
            scope.launch { toastHostState.showToast(message) }
        },
        dirOf = { slot -> state.current(slot) },
        // 0.1.71：操作后的自动重读保留「刚变更条目」的品牌色高亮；手动下拉刷新走
        // `state.refreshPane(slot)` 默认参数（清除高亮）。
        refreshPane = { slot -> state.refreshPane(slot, preserveHighlights = true) },
        openEntry = { slot, entry -> state.onEntryClick(slot, entry) },
        onEntriesChanged = { slot, directory, names -> state.markChanged(slot, directory, names) },
        selectedEntriesOf = { slot -> state.selectedEntries(slot) },
    )

    // ── 0.1.34 t60：底栏 inert 的**退场窗口** ────────────────────────────────
    //
    // 判据② 与 ③ 必须同时成立，而它们看起来矛盾：
    //   ② 面板关闭后 ⇒ 点「新建」⇒ 正常打开（不得永久禁用）
    //   ③ 关面板 ⇒ 立刻点(540,2300)，0.15s / 0.45s 两档 ⇒ 无对话框
    //
    // 0.1.33 实测（`clickable="true"` 热区、w=126px=48dp、y∈[2209,2335]）：
    //   首次点击            ⇒ 面板关闭、无对话框（被面板遮罩吃掉，安全）
    //   间隔 0.15s 第二下   ⇒ 仍在退场
    //   间隔 0.45s / 0.70s  ⇒ **弹出新建对话框**  ← 缺陷
    //
    // ⇒ 只看 `openFor != null` 时，关掉那一刻它就变 false、底栏立刻可点
    //   ⇒ ③ 在 0.45s 档红。而"永久 inert"则 ② 红。
    // ⇒ 唯一同时满足两判据的口径：**inert 与面板退场时长同长**。
    //
    // 窗口长度取 `BackdropReleaseDelayMillis`（600ms，与 `FileContextMenuHost`
    // 的退场保留、`GlassMenu` 的录制层释放**同源**）—— 不新造时长常量。
    //
    // ⚠️ 由**边沿**驱动（开→关时才起窗口），不是"关闭状态下恒为 true"：
    // 因此窗口一定自己结束 ⇒ 「永久禁用底栏」在结构上不可能发生（判据②）。
    var panelClosing by remember { mutableStateOf(false) }
    LaunchedEffect(fileMenu.openFor != null) {
        if (fileMenu.openFor != null) {
            // 打开：退场窗口作废（快速连按不会让上一次的定时器把新面板的底栏放出来）
            panelClosing = false
            return@LaunchedEffect
        }
        // 关掉：起窗。若这期间又重新打开，本 effect 重启并走上面的 return，
        // 协程取消 ⇒ 旧的清除动作不会迟到把新窗口清掉。
        panelClosing = true
        kotlinx.coroutines.delay(com.cufiles.ui.glass.BackdropReleaseDelayMillis)
        panelClosing = false
    }

    // 回到前台时复探原生权限（F-01 第 2 层）：
    // 用户可能刚在系统设置里授予/撤销了「所有文件访问权限」，也可能本进程是被系统
    // 回收后重建的（授权页没跑过、缓存仍是默认 NONE）。这里补一次**纯读**探测，
    // 只有事实真的变了才触发重读两栏，避免每次切前台都白刷一遍列表。
    var wasInBackground by remember { mutableStateOf(false) }
    val owner = LocalActivity.current as? androidx.lifecycle.LifecycleOwner
        ?: androidx.lifecycle.compose.LocalLifecycleOwner.current
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE, lifecycleOwner = owner) {
        treeUi.onPause()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP, lifecycleOwner = owner) {
        wasInBackground = true
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = owner) {
        state.recheckNativePermission()
        val returningFromProvider = treeUi.resumeProvider(state::current)
        if (wasInBackground && !returningFromProvider) state.onForeground()
        wasInBackground = false
    }

    // Shizuku binder 到达 / 断开时**重建仓库并重读两栏**（1.0.0，用户反馈 ②）。
    //
    // ## 为什么浏览器必须自己听这个事件
    //
    // 走 Shizuku 通道时，首帧很可能落在 **binder 还在投递路上** 的那几毫秒里
    // （实测 ~4ms）。此时 `newProcess` 前的守卫会给出「正在连接服务」，
    // 仓库层把它翻成一次失败 —— 两栏就会停在错误态。
    //
    // 而 binder **几毫秒后一定就到**（除非服务真的没跑）。不听这个事件的话，
    // 用户看到的就是「Shizuku 显示未授权/读不出来，下拉刷新一下又好了」——
    // 这正是「每次都要授权、用不了」里那个「用不了」的观感来源。
    //
    // 反过来 binder 断开时也要重读：让两栏如实落到「服务未运行」，
    // 而不是继续显示上一次的陈旧列表（用户会以为还能操作）。
    //
    // ## 0.9.0 的写法为什么不够（反馈 ② 的真根因）
    //
    // 旧写法是 `state.reloadBoth()` —— 它只 `refreshTick++`，**保留两栏的错误态**。
    // 于是「首帧拿到『正在连接』」这一次失败会一直留在界面上：后续重读若仍失败
    // （例如 binder 到达那一刻服务端 client 记录还没 attach），
    // 用户看到的还是同一个错误；而**没有任何东西会再重试第三次**。
    // 这就是「一直显示未授权，刷后台重进才好」——刷后台 = 进程重建 =
    // `BrowserState` 从头来一遍，而我们的修复就是让这件事**自动发生**。
    //
    // 现在改 `shizukuEpoch++`：`rememberDefaultRepository(shizukuEpoch)` 的 key 变了
    // → 仓库是新对象 → `remember(activeRepository)` 的 `BrowserState` 重建 →
    // `LaunchedEffect(loadKey)` 从**干净的「读取中」状态**重跑一次读取。
    // 不依赖「binder 回调那一刻权限刚好就绪」这个巧合。
    // `DisposableEffect(Unit)` 的 lambda 会**捕获首帧那个 `state`**。binder 到达时
    // `shizukuEpoch++` 会重建 `BrowserState`，此时闭包里的 `state` 已经是旧实例 ——
    // 对它调 `reloadBoth()` 只会刷新一个**已被丢弃**的对象（实测：日志里 binder
    // 到达了，但两栏还是空的）。用 `rememberUpdatedState` 取当前实例。
    val latestState = rememberUpdatedState(state)
    DisposableEffect(Unit) {
        val onBinderChanged: () -> Unit = {
            // 代次一变，仓库与 `BrowserState` 一起重建，`LaunchedEffect(loadKey, repository)`
            // 会重新发起读取 —— 这是「自动恢复」的主路径。
            shizukuEpoch++
            // 再对**当前**实例补一次显式重读：重建依赖重组发生，若此刻恰好
            // 没有其他状态变化，这一句能保证列表立刻重读，不必等下一帧。
            latestState.value.reloadBoth()
        }
        ShizukuBinderBridge.addOnBinderReceived(onBinderChanged)
        onDispose { ShizukuBinderBridge.removeOnBinderReceived(onBinderChanged) }
    }

    // binder **已到达但授权结论仍未知**时的兜底重试（1.0.0，反馈 ② 的最后一环）。
    //
    // ## 为什么光有 binder 回调还不够
    //
    // 上面的 `DisposableEffect` 只在 binder **到达 / 断开**那两个瞬间被调用。
    // 但反馈 ② 的真实现场里，binder 到达那一刻**服务端的 client 记录可能还没 attach**
    // （`attachApplication` 是到达之后的第二次往返），于是：
    //
    // ```
    // t0   binder 到达   → 回调触发 → 重建 + 重读 → checkSelfPermission 抛异常 → 两栏「未授权」
    // t1   client attach 完成（几十 ms 后）→ 授权其实已经完全可用
    //      ✗ 没有任何东西会再试
    // ```
    //
    // 用户看到的就是「一直未授权」，直到他手动下拉刷新或把应用划掉重进。
    //
    // ## 修法（三条硬约束，缺一不可）
    //
    // 1. **只问一次，不轮询**：`delay` 一次 + 复问一次，足够覆盖 attach；
    // 2. **只在「由坏变好」时才重建**：进入时若已经是明确已授权，直接返回 ——
    //    否则每次进浏览器都会白重建一次（用户会看到列表闪一下）；
    // 3. **绝不自触发**：`settledEpoch` 记住已结算的代次，`shizukuEpoch++` 之后
    //    立刻把 `settledEpoch` 也推到新值，下一次 effect 直接返回。
    //    没有这条，`shizukuEpoch++` 会让 effect 重跑 → 再 ++ → 无限重建。
    val knownGrants by com.cufiles.data.GrantStateStore.authorizedMethods.collectAsState()
    LaunchedEffect(shizukuEpoch, GrantMethod.SHIZUKU in knownGrants) {
        if (GrantMethod.SHIZUKU !in knownGrants) return@LaunchedEffect
        if (settledEpoch >= shizukuEpoch) return@LaunchedEffect
        settledEpoch = shizukuEpoch

        val before = probeShizukuPermission()
        // 已经是明确已授权：这次 binder 事件没造成「未授权」观感，不必兜底。
        if (before.explicit && before.state == ShizukuPermission.Granted) return@LaunchedEffect

        // ── 1.0.0（用户反馈 ⑨）：**先等 attachApplication 走完**，再去复问。
        //
        // 旧写法直接 `delay(400)` 然后复问。但真正需要等的不是「一个固定时长」，
        // 而是「SDK 的 attachApplication 往返返回」—— 在那之前
        // `checkSelfPermission()` 会**假报 DENIED**（服务端 client 记录还没建立，
        // 见 ShellTransport.permissionDetail 的字节码注释）。400ms 有时不够，
        // 有时又白等；而判错一次的代价就是用户看到「未授权」并去点一个无效的授权。
        //
        // `awaitAttach` 的事件语义在字节码上是精确的（sticky 回调 ⟺ attach 完成），
        // 且有上限（ATTACH_WINDOW_MS），绝不会把界面挂住。
        val attached = kotlinx.coroutines.withTimeoutOrNull(SHIZUKU_ATTACH_WAIT_MS) {
            ShizukuBinderBridge.awaitAttach(SHIZUKU_ATTACH_WAIT_MS)
        } ?: false
        if (!attached) {
            PrivilegeLog.warn("Shizuku", "兜底复问：等待 attachApplication 超时，稍后再试")
        }

        val after = probeShizukuPermission()
        if (after.explicit && after.state == ShizukuPermission.Granted) {
            PrivilegeLog.debug("Shizuku", "兜底复问：授权已就绪，重建仓库并重读两栏")
            shizukuEpoch++
            // 同步推进结算水位：否则下一次 effect 会为这个新代次再跑一遍（自触发）。
            settledEpoch = shizukuEpoch
        }
    }

    // ── 1.0.0（用户反馈 ⑨）：关于「为什么这里**刻意没有**一个定时重试循环 ──
    //
    // 这一块我写过三版，全部在真机上被证伪，最终**删掉**。留下这段是为了让下一个人
    // 不要重走这三步，也说明「自愈」到底由谁负责。
    //
    // ## 三个被我自己的真机数据否掉的版本
    //
    // 1. `LaunchedEffect(...)` + 计数器 `remember(activeRepository)`：
    //    重建会让计数器跟着重建 → 每次都打「自动重试第 **1** 次」→ 上限永远达不到
    //    → 两栏**周期性闪「正在刷新」**（ui-engineer 观察到的 3.1s 一轮正是这个）。
    //    证据：`failed-attempts/02-old-build-infinite-refreshing.png`。
    // 2. 计数器移出重建：仍然每次「第 1 次」。因为重建那一帧新 `BrowserState` 的
    //    `error` 是 `null`，「看起来好了」把计数清零了。
    // 3. 改成「一条协程跑到底」+ 健康判据：又踩到 `PaneUiState.setError()` **也**写
    //    `location`，以及首帧 `error == null` 被误判成「健康」——一次都没重试。
    //
    // ## 结论：**这个循环本来就是多余的**
    //
    // 「最终一定能列目录」这条路已经有三个**各自独立、且都实测过**的触发点，
    // 不需要再加第四个（多一个就多一处时序 bug）：
    //
    // | 触发点 | 位置 | 作用 |
    // |---|---|---|
    // | 通道暂时未就绪时**在仓库层**重试 | `ShellFileRepository.list` | 吃掉毫秒级握手抖动 |
    // | binder **到达/断开**回调 → 重建仓库与状态 | 本文件上面的 `DisposableEffect` | 服务被重启后自动恢复 |
    // | binder 已到但 attach 未完成 → 等一次再复问 | 上面的兜底 `LaunchedEffect` | 覆盖 attach 窗口 |
    // |
    // |
    // 实机反证（我自己的验收）：`pkill shizuku_server` → 冷启动 → 两栏如实显示
    // 「Shizuku 正在连接中，请稍候片刻（无需重新授权）」→ **零用户输入**重启服务 →
    // **2 秒内**两栏自动列出 `/storage/emulated/0`。
    // 证据：`05-FI-before-restart.png` → `06-FI-autoheal-zero-input.png`。
    //
    // 服务**真的没跑**时界面就停在「正在连接」——这是**如实**的终态（不是错误，
    // 也没有「去授权」按钮），用户去启动服务即自愈。定时重试在这里只会把静止的
    // 诚实文案变成闪烁的、看起来像卡死的界面。
    //
    // 单元测试层由 `ShizukuRobustnessFaultInjectionTest` 的
    // `after the channel settles the very next read succeeds without a restart`
    // 守住这条契约（同一进程、同一仓库，通道就绪后下一次读取必成功）。

    // 路径栏状态机（面包屑 ⇄ 编辑）与它绑定的输入框内容。
    val pathBarMachine = remember { PathBarStateMachine() }
    var pathMode by remember { mutableStateOf(pathBarMachine.mode) }
    val pathTextState = rememberTextFieldState("")
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // 弹窗显隐。
    val newEntry = androidx.compose.runtime.saveable.rememberSaveable(saver = NewEntryDraft.Saver) { NewEntryDraft() }
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    var restoreNewEntryFocus by remember { mutableStateOf(false) }
    LaunchedEffect(newEntry.target) {
        if (newEntry.target != null) restoreNewEntryFocus = true
        else if (restoreNewEntryFocus) {
            restoreNewEntryFocus = false
            if (inputMode.inputMode == androidx.compose.ui.input.InputMode.Keyboard) {
                runCatching { newEntry.trigger.requestFocus() }
            }
        }
    }
    // 文件操作悬窗引出的三个弹窗（0.1.24 t5）。
    //
    // 与 `newEntry` 同一层（本页局部状态）：它们是这一次交互的临时 UI，
    // 不该活过页面重建 —— 重建后菜单本身也已经关了，留着确认框只会指向一个
    // 已经不存在的条目（那条已被刷新掉的 `FileEntry`）。
    // ── 0.1.35 t66：任务面板展开态（信息栏右半）────────────────────
    //
    // ⚠️ 与 `renameTarget` / `deleteTarget` / `unknownEntry` **同一形态**：
    //    都是"由 UI 层持有的一个可空/布尔状态"，不是业务真值。
    //    任务本身的真值在 `fileMenu.runningOperations`（数据层），这里只管"面板开没开"。
    var tasksPanelOpen by remember { mutableStateOf(false) }
    val taskPanelAnchorState = com.cufiles.ui.glass.rememberCuGlassMenuTriggerState()

    // ── 0.1.71：长按菜单「重命名」改成**原地输入框**（不再弹重命名对话框）──────
    //
    // `inlineRename` = 正在改哪一栏/哪个目录/哪一条；输入内容与光标在
    // `inlineRenameValue`；输入框窗口矩形用于「点空白即保存」的命中判定。
    // 扩展名变化时不直接提交，先进入 `pendingExtensionRename` 等确认弹窗。
    var inlineRename by remember { mutableStateOf<InlineRenameTarget?>(null) }
    val inlineRenameState = rememberTextFieldState("")
    var inlineRenameBounds by remember { mutableStateOf<Rect?>(null) }
    var pendingExtensionRename by remember { mutableStateOf<PendingExtensionRename?>(null) }
    var extensionConfirmShow by remember { mutableStateOf(false) }
    var browserRootOrigin by remember { mutableStateOf(Offset.Zero) }
    var propertiesTarget by remember { mutableStateOf<com.cufiles.data.FileEntry?>(null) }
    var propertiesSelection by remember { mutableStateOf<List<FileEntry>>(emptyList()) }
    // 0.1.75：属性弹窗的显隐与「退出期间保留内容」分开：
    // 点关闭只把 show 置 false，target 继续保留到 onDismissFinished 播完退场动画后才清空。
    var propertiesShow by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<com.cufiles.data.FileEntry?>(null) }
    var deleteTargetSlot by remember { mutableStateOf(Slot.LEFT) }
    // 0.1.83：多选删除确认 / 手势说明弹窗。
    var deleteSelection by remember { mutableStateOf<List<FileEntry>?>(null) }
    var selectionHelpShow by remember { mutableStateOf(false) }
    // 0.1.77：底部弹窗全部换 GlassDialog；show 与 target 分开，退场动画播完才清 target。
    var deleteShow by remember { mutableStateOf(false) }

    /** 结束原地重命名（无论保存/取消）：收起键盘、清掉焦点与命中矩形。 */
    fun finishInlineRename() {
        inlineRename = null
        inlineRenameBounds = null
        focusManager.clearFocus()
        keyboardController?.hide()
    }

    /** 打开某一栏某一条的原地重命名，并预填当前名（光标放在末尾）。 */
    fun startInlineRename(slot: Slot, entry: FileEntry) {
        finishInlineRename()
        inlineRename = InlineRenameTarget(slot = slot, directory = state.current(slot), entry = entry)
        inlineRenameState.setTextAndPlaceCursorAtEnd(entry.name)
        inlineRenameBounds = null
    }

    /**
     * 0.1.71：用户点输入框外空白 / 按键盘完成 ⇒ 保存原地重命名。
     *
     * 空名称保持输入态并提示；未改名直接结束；扩展名变化先弹确认框，确认后才真正
     * 调 `fileMenu.rename`；其余直接提交。
     */
    fun submitInlineRename() {
        val target = inlineRename ?: return
        when (val decision = decideInlineRename(target.entry, inlineRenameState.text.toString())) {
            RenameDecision.EmptyName -> {
                scope.launch { toastHostState.showToast("名称不能为空") }
            }
            RenameDecision.Unchanged -> {
                finishInlineRename()
                scope.launch { toastHostState.showToast("名称未改变") }
            }
            is RenameDecision.Apply -> {
                finishInlineRename()
                fileMenu.rename(target.slot, target.entry, decision.newName, target.directory)
            }
            is RenameDecision.ConfirmExtension -> {
                pendingExtensionRename = PendingExtensionRename(
                    target = target,
                    newName = decision.newName,
                    oldExtension = decision.oldExtension,
                    newExtension = decision.newExtension,
                )
                extensionConfirmShow = true
                finishInlineRename()
            }
        }
    }

    // 需要弹 UI 的动作（输入框 / 确认框 / 属性页 / 复制路径）—— 由本页决定怎么弹。
    //
    // ⚠️ `remember` 而非每帧新建：`FileContextMenuHost` 读它，新建实例会让
    // 菜单每次重组都拿到新 lambda（与 `FileRow` 的 `onRowClick` 同一个口径）。
    val fileMenuCallbacks = remember(state, fileMenu) {
        object : FileContextMenuState.ActionCallbacks {
            override fun onRename(slot: Slot, entry: FileEntry) {
                startInlineRename(slot, entry)
            }

            override fun onDeleteConfirm(slot: Slot, entry: FileEntry) {
                if (entry.isTreeRecord) {
                    treeUi.remove(trees.records.value.filter { it.number == entry.document?.number })
                    return
                }
                deleteSelection = null
                deleteTarget = entry
                deleteTargetSlot = slot
                deleteShow = true
            }

            override fun onDeleteSelectionConfirm(slot: Slot, entries: List<FileEntry>) {
                if (entries.any { it.isTreeRecord }) {
                    treeUi.remove(trees.records.value.filter { record -> entries.any { it.document?.number == record.number } })
                    return
                }
                deleteTarget = entries.firstOrNull() ?: return
                deleteTargetSlot = slot
                deleteSelection = entries.toList()
                deleteShow = true
            }

            override fun onCopyPath(entry: FileEntry) {
                val location = entry.toLocation()
                val config = if (location is FileLocation.RemotePath) {
                    location.configId?.let(RemoteStoreStore::get) ?: RemoteStoreStore.activeConfig.value
                } else {
                    null
                }
                val text = copyPathTextFor(
                    location = location,
                    remoteUrl = remoteUrlOf(location, config),
                )
                clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                scope.launch { toastHostState.showToast(message = "已复制路径：$text", tone = CuToastTone.Success) }
            }

            override fun onOpenWith(slot: Slot, entry: FileEntry) = showTargets(entry, slot)
            override fun onShare(entries: List<FileEntry>) {
                if (entries.isNotEmpty() && fileRequest == null) {
                    present(FileRequest(entries.toList(), null, sharing = true))
                }
            }
            override fun onProperties(entry: FileEntry) {
                propertiesSelection = emptyList()
                propertiesTarget = entry
                propertiesShow = true
            }

            override fun onArchiveSelectionProperties(entries: List<FileEntry>) {
                propertiesTarget = entries.firstOrNull() ?: return
                propertiesSelection = entries.toList()
                propertiesShow = true
            }

            override fun onCreate(slot: Slot, parent: FileLocation, directory: Boolean) {
                newEntry.open(slot, parent, directory)
            }
        }
    }


    // ── t14 ②：拖放会话（**宿主持有**，两栏共用）───────────────────────────
    //
    // ## 为什么在宿主这一层
    //
    // 「只在**另一栏**文件区松手才弹面板」需要的三件事，栏自己都拿不到：
    // | 需要什么 | 为什么栏拿不到 |
    // |---|---|
    // | 另一栏的文件区矩形 | 栏只知道自己那一半布局 |
    // | 松手点是否落在那一栏 | 同上 |
    // | 面板要画在**全屏** | 栏的坐标系只有自己那一块 |
    //
    // ⇒ 与 1.5.0 `sidebarOpen` 提到 `AppNavHost` 同一个道理：**跨栏状态只有宿主能持有。**
    //
    // ## 两栏的文件区矩形怎么来
    //
    // 由两栏在 `onGloballyPositioned` 里上报到 `dropFileAreas`。
    // 用 `mutableStateMapOf`：栏重新布局（旋转 / 分屏 / 侧栏动画）时自动刷新。
    val dropFileAreas = remember { androidx.compose.runtime.mutableStateMapOf<Slot, androidx.compose.ui.geometry.Rect>() }

    // ── D7：远端栏输入本地路径的确认框（0.1.26 第二版）────────────────────────
    //
    // 非 null ⇒ 弹一个二选一：「在本栏打开本地目录」/「取消」。
    //
    // ## 为什么是"问用户"而不是"猜"
    //
    // `/srv/x` 在某些服务器上也是合法路径 —— 猜就会错，而用户明确反对猜测。
    // ⇒ 第三态把决定权交回用户：**不猜、也不拒绝**。
    var localSwitchConfirm by remember {
        androidx.compose.runtime.mutableStateOf<com.cufiles.core.PathSubmitOutcome.ConfirmLocalSwitch?>(null)
    }

    // ── 0.1.27 t20：**互斥浮层状态**（`FileActions` / `DropChoice` 二选一）──────
    //
    // 用户原话：「`FileActions` 与 `DropChoice` **用同一个互斥状态**，
    //            **不准用两个独立 Boolean** 分别控制。」
    // ⇒ `DragOverlayState` 内部是**一个 sealed 字段** ⇒ 非法态（两个同时开）**在类型上不存在**。
    val dragOverlay = remember { DragOverlayState() }

    // host 的窗口原点 —— 面板锚点要用它把 host 局部坐标转成窗口坐标（**只转这一次**）。
    val hostOriginInWindow = remember {
        androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    }

    // ⚠️ `DragSession` 已退役（t20「一个手势所有者」）：拖放状态现在由
    // `CrossPaneDragHost` 持有，浮层由 `DragOverlayState` 持有。
    // 侧栏展开态（1.5.0 用户第 ⑤ 条：可由导航层控制）。
    //
    // 三件事在这里收敛成一个写入口 [setSidebarOpen]：
    // - 有 `sidebarOpen` 参数 ⇒ **受控**：只上报，由导航层决定（跨页保活的关键）；
    // - 没有 ⇒ **自持**：写本页的 `remember`，行为与 1.4.0 完全一致。
    //
    // 受控时**仍然**保留一个局部 `remember`：它只在"参数为 null"的分支被读，
    // 但它让 `setSidebarOpen` 的两种分支形状一致，不必写两套调用点。
    var localSidebarVisible by remember { mutableStateOf(false) }
    val sidebarVisible = sidebarOpen ?: localSidebarVisible
    val setSidebarOpen: (Boolean) -> Unit = { open ->
        // 先写局部（无回调时这就是唯一落点），再上报（有回调时以导航层为准）。
        // 顺序刻意如此：上报是**异步语义**的（导航层下一帧才重组回来），
        // 若只写上报，参数为 null 的分支下这一帧读到的还是旧值 —— 抽屉会"点了没反应"。
        localSidebarVisible = open
        onSidebarOpenChange?.invoke(open)
    }

    // 首帧读取两栏。
    //
    // ## 为什么 key 里**必须**带 `activeRepository`（1.0.0，反馈 ② 的实测教训）
    //
    // `loadKey` 是个 data class（位置 + 排序 + 过滤 + `refreshTick`）。重建
    // `BrowserState` 之后，新实例的 `refreshTick` 又回到 0 —— 于是
    // `loadKey(Slot.LEFT)` 算出来的值与重建前**完全相等**。
    //
    // `LaunchedEffect(key)` 只在 key **变化**时重启。key 相等 ⇒ 新的
    // `BrowserState` **一次 load 都不会发** ⇒ 两栏是全新的空 `PaneUiState`
    // ⇒ 界面显示「此目录为空」。
    //
    // 这正是我在真机上抓到的现象：`pkill shizuku_server` 后 binder 回来了
    // （logcat 有「binder 已到达」），但两栏从「有内容」变成「此目录为空」——
    // 比原来的「未授权」更糟，因为空目录**看起来像是真的空**。
    //
    // 修法：把仓库身份也放进 key。仓库一换（= binder 代次变了），
    // 即使 `loadKey` 数值相同，也强制重新读一次。
    val leftKey = state.loadKey(Slot.LEFT)
    val rightKey = state.loadKey(Slot.RIGHT)
    androidx.compose.runtime.LaunchedEffect(leftKey, activeRepository) { state.load(Slot.LEFT) }
    androidx.compose.runtime.LaunchedEffect(rightKey, activeRepository) { state.load(Slot.RIGHT) }

    // ── 1.7.1（用户第 ⑦ 条）：**文件夹大小也走授权链** ────────────────────────
    //
    // 用户原话：
    //
    // > *「文件夹大小读取失败或不读时什么都不显示，不要显示 -，还有你没有对这个读取
    // > 也做授权里的读取顺序（注意开启仅 root 则全部用 root 读取，反正就是行为完全
    // > 跟随授权分组里的逻辑）」*
    //
    // 1.7.0 的文件夹大小由 `core/DirectorySize.kt` 自己 `File.listFiles()` 递归 ——
    // 与列目录**不是**同一条通道：选 Shizuku 的用户大小走原生、开「仅使用 Root」的用户
    // 大小也走原生。现在 `FileRepository.statTree` 把这个操作下沉到仓库接口，而
    // `HybridFileRepository` 用与 `list()` **逐字相同**的 `runChain` 实现它。
    //
    // ## 为什么还要 `bind(...)`
    //
    // `DirectorySizeCache.shared` 是**进程级**单例（两栏共用一份缓存 + 一个并发闸门）。
    // 它不知道"当前生效的是哪条通道"，而同一个目录在原生与「仅 Root」两种口径下
    // 可能算出**完全不同的数字**（Root 能进 `Android/data`）。
    //
    // 所以每次仓库对象变化时绑一次，缓存里旧口径的数字随之丢弃 ——
    // 否则用户拨完「仅使用 Root」会看到"设置没生效"。
    //
    // ⚠️ `bind` 是纯同步操作（`tryLock` + `clear`），不挂起、不碰磁盘，
    // 放在 `SideEffect` 里（每次成功重组后执行一次）是安全的：它内部按 `===` 判重，
    // 仓库不变时是**一次引用比较**，零开销。
    androidx.compose.runtime.SideEffect {
        directorySizes.bind(activeRepository)
    }

    // ── 系统返回（1.4.0 用户第 ④ 条：**语义整体重写**）─────────────────────────
    //
    // ## 用户原话（逐条对应到下面的分支）
    //
    // > 主界面时返回**作用于双栏中激活栏的上一级操作而不是回退**，返回至顶层时
    // > **提示再按一次退出程序**（而不是回到初始页）
    //
    // 三处行为变化，都不是小调整：
    //
    // | | 改动前 | 改动后 |
    // |---|---|---|
    // | 列表/目录 | `state.back()`（**历史回退**） | `state.goUp()`（**上一级**） |
    // | 顶层 | `onExitToOnboarding()`（**回欢迎页**） | 第一次提示「再按一次退出」，第二次 `finish()` |
    // | 内部存储 | 视为顶层 ⇒ 直接回欢迎页 | 可以继续退到 `/storage/emulated`、`/storage`、`/` |
    //
    // ### a) 为什么是 `goUp()` 而不是 `back()`
    //
    // 这是用户最在意的一条，而且旧行为确实反直觉：在 `/` 下进 `DCIM`、再从面包屑
    // 跳到 `/Download`，按返回会沿**历史**回到 `DCIM`（back 栈），而不是回到
    // `/`。「返回上一级」是文件管理器的肌肉记忆 —— 底栏的 ↑ 就是它，
    // 返回键必须同义（用户原话：「作用于…上一级操作」）。历史回退仍有入口：
    // 底栏的「←」按钮。
    //
    // ### b) 顶层为什么是「再按一次退出」而不是回初始页
    //
    // 旧实现的 `onExitToOnboarding()` 会把用户送回**欢迎页**，而欢迎页又会
    // （或又会让人以为会）重新走一遍协议 / 授权 —— 与"退出"完全不同。
    // 现在走 [ExitConfirmation]（2 秒时间窗、单调时钟），第一次只给提示文案，
    // 第二次才 `finish()`。
    //
    // **用 `finish()` 而不是 `moveTaskToBack(true)`**：后者只是把任务退到后台，
    // 进程还在、状态还在，用户从最近任务点回来会看到**离开时那一屏**（还在 `/`），
    // 观感是"退出没生效"。用户说「退出程序」，那就是真的结束这个 Activity。
    // （`finish()` 之后由系统回收进程，这与 `adb shell am force-stop` 的冷启动
    // 路径一致，而冷启动有 `initialRoute` 兜底，不会回到欢迎页。）
    //
    // ### c) 顶层到底是哪一层
    //
    // **`/`（文件系统根）**，不是 `/storage/emulated/0`。依据是用户同一句话里的
    // 「位于内部存储时仍可返回上一级，不要置灰」—— 内部存储还能退 ⇒ 它**不是**顶层。
    // 判定一律走 `state.canGoUp(activeSlot)`（真值源是
    // `DualPaneNavigator.canGoUp → Paths.parentOrNull`），界面不另算一套。
    //
    // ### 弹层优先级保持 1.2.0 的顺序（这一步**不能**挪到 `goUp` 之后）
    //
    // 侧栏是覆盖整页的模态层，用户在那一刻的世界里只有抽屉；搜索条 / 路径编辑
    // 同理。若把它们排在「上一级」之后，用户按返回会看到"抽屉还开着，但背后的
    // 列表先退了一级" —— 那是明确的错。顺序：**侧栏 → 搜索 → 路径编辑 → 上一级
    // → 再按一次退出**。
    //
    // 不做 `BackHandler(enabled = …)` 的条件注册：那会多一个 `OnBackPressedCallback`
    // 的生命周期（每次开关抽屉都重建），也会引入"两处 state 短暂不一致时返回键
    // 失灵"的时序问题。一个恒 `enabled` 的分支更简单。
    val activity = LocalActivity.current
    val exitConfirmation = remember { ExitConfirmation() }
    // 离开顶层（退回某个目录）就复位：否则用户会带着"刚提示过一次"的水位进目录，
    // 再从顶层按一下返回就直接退出，中间没有任何提示。
    LaunchedEffect(state.current(state.activeSlot)) {
        if (state.canGoUp(state.activeSlot)) exitConfirmation.reset()
    }

    BackHandler(enabled = true) {
        when {
            newEntry.target != null -> newEntry.dismiss()
            sidebarVisible -> setSidebarOpen(false)
            state.searchVisible -> state.closeSearch()
            pathMode == PathBarMode.EDITING -> cancelEditing(pathMode, keyboardController, pathBarMachine) { pathMode = it }
            fileOrigin != null && state.pane(state.activeSlot).hasSelection -> state.exitSelectionOnActive()
            fileOrigin != null && fileOrigin.atBoundary(state.current(state.activeSlot)) -> fileOrigin.close()
            state.canGoUp(state.activeSlot) -> state.goUp()
            fileOrigin != null -> fileOrigin.close()
            else -> when (exitConfirmation.press(SystemClock.uptimeMillis())) {
                ExitOutcome.EXIT -> activity?.finish()
                ExitOutcome.PROMPT -> {
                    // 先结束当前提示再发「再按一次退出」，连按三下不会排队叠三条。
                    scope.launch {
                        toastHostState.dismissCurrent()
                        toastHostState.showToast("再按一次退出")
                    }
                }
            }
        }
    }

    // 三点面板的 root 层登记表（Melox 的 `GlassMenuHost` 用的就是这个结构）。
    // 用 `remember` 持有：一张表活到页面销毁，菜单进出一律"登记 / 注销"，不重建。
    val glassMenus = remember { SnapshotStateMap<Any, CuGlassMenuEntry>() }
    // 三点面板采样用的**按需** backdrop。不在面板展开期间它是 null 级别的开销：
    // 不挂 `layerBackdrop` 就没有任何离屏录制，0.6.0 的满屏录制已经删掉了。
    val glassMenuBackdropHost = rememberCuGlassMenuBackdropHost()
    val sidebarDialogs = rememberCuGlassMenuBackdropHost()
    var apkPage by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    // 文件名最大行数（1.2.0 用户第 ⑥ 条）：`data/AppSettings` 是唯一真值源，
    // 这里只是把它搬进组合。
    //
    // ## 为什么把 `collectAsState` 放在**这一层**
    //
    // 放在 `BrowserPane` 里也能工作，但那样**两栏各订阅一次**（两个收集协程）——
    // 而它的值只有一份。放在这里：一个收集点、一个 `CompositionLocalProvider`，
    // 两栏通过 `LocalFileNameMaxLines.current` 读同一个值。
    //
    // `collectAsState()` 用的是 `SharingStarted.Eagerly` 之外的默认策略
    // （`StateFlow` 本身是热流，`collectAsState` 对它是"订阅即取当前值"），
    // 因此首帧读到的就是磁盘里恢复出来的值，不会先闪一下默认值。
    val fileNameMaxLines by AppSettings.fileNameMaxLines.collectAsState()

    // ── 1.5.0 用户第 ⑩ 条：网络存储的三条数据线 ────────────────────────────
    //
    // ## 为什么在 `BrowserScreen` 这一层订阅（而不是在侧栏里）
    //
    // 三个消费点：侧栏（网络 / 后台连接两组）、两栏的仓库路由（`RemoteRouterRepository`
    // 读 `RemoteStoreStore.activeConfig`）、以及凭证对话框（`RemoteStoreController`）。
    // 订阅放在这里 ⇒ **一个收集点**，侧栏与对话框拿到的都是同一份值，
    // 不会出现"侧栏显示两条、对话框说三条"这种两处各自收集导致的漂移。
    //
    // `collectAsState()`（默认 `SharingStarted.Eagerly` 之外的策略，StateFlow 是热流
    // ⇒ 订阅即取当前值）：首帧就是磁盘里恢复出来的列表，不会先闪一个空分组。
    val remoteStores by RemoteStoreStore.stores.collectAsState()
    val remoteConnections by RemoteConnectionManager.active.collectAsState()

    // 网络存储的界面控制器（加号 → 协议选择 → 凭证 → 保存 / 长按编辑 / 连接 / 断开）。
    //
    // `remember` 的 key 是那三个回调 —— 因此这里必须传**稳定引用**，
    // 否则每次重组都会新建控制器、对话框状态被重置（表现是"刚打开就自己关了"）。
    // `state` 是 `remember` 持有的稳定对象，`onMessage` / `onDisconnected` 用
    // `remember` 过的 lambda（捕获 `state` / `toastHostState` 都是稳定的）。
    val messageSink = remember(state, toastHostState, scope) {
        { text: String ->
            scope.launch { toastHostState.showToast(text) }
            Unit
        }
    }
    val pickTree = rememberTreePicker(trees, treeUi, state, messageSink) { setSidebarOpen(false) }
    // 取消连接后把对应栏位切回设备存储（用户原话「取消后对应栏位切到设备存储」）。
    //
    // **两栏都查**，而不只是激活栏：用户可能把左栏切到 NAS、右栏仍在本机，
    // 然后取消那个连接 —— 此时该被拉回来的是**左栏**（它正停在一个已经断掉的
    // 远程路径上，不拉回来就会显示"读取失败"）。`state.current(slot)` 是导航真值源，
    // 只对"确实停在这条存储的远程路径上"的栏做一次导航。
    // ── 网络存储断开后的栏位回落（0.1.24 t8 用户第 ④ 条）─────────────────────
    //
    // ## 改前（本文件上一版）的两个独立缺陷
    //
    // ```kotlin
    // if (remotePath != null && targetPath != null && remotePath.path == targetPath.path) { 回落 }
    // ```
    // | # | 错误 | 后果 |
    // |---|---|---|
    // | ① | 只比 `path`，不比配置 | 两条配置 chroot 到同一根 ⇒ **必然误伤另一栏** |
    // | ② | **要求"当前 path == 配置根"** | 停在子目录 `/share/sub` 断开 ⇒ **根本不回落**，栏卡在已断开会话上（显示"读取失败"）|
    //
    // ## 改后：一个纯函数调用
    //
    // 判据与 reset 全在 `BrowserState.fallbackAfterDisconnect(config)` 里（**单一真值源**）：
    // 它按 `RemotePath.configId` 判断（不是 path / channel / 主机），
    // 命中则**整栏 reset** 到 `/storage/emulated/0`（清 back/forward/logical，保证"回不去"），
    // 未命中的栏**一个字节都不动**。
    //
    // 这里只负责"把配置对象递进去" —— 不在 UI 层重复任何判据
    // （那正是缺陷 ①② 的成因：判据写在 UI 层、数据层拿不到 configId）。
    val handleDisconnected = remember(state) {
        { config: com.cufiles.data.remote.RemoteConfig ->
            // 返回值（受影响的槽位）UI 层不需要 —— Snackbar 文案由 state 自己发，
            // 这样"哪一栏被回落"只有一个真值源（`BrowserState`）。
            state.fallbackAfterDisconnect(config)
            Unit
        }
    }
    val remote = com.cufiles.ui.remote.rememberRemoteStoreController(
        // 连接成功后把**当前激活栏**切到服务器给的实际根目录（不是 config.rootDir：
        // vsftpd 的 chroot 会让两者不同，用户要求面包屑按实际根显示）。
        onOpenLocation = { location -> state.navigateTo(state.activeSlot, location) },
        onMessage = messageSink,
        onDisconnected = handleDisconnected,
        // ── t3（导航侧栏状态）：连接成功后**收尾关栏** ──────────────────────
        //
        // 用户第 ① 条：*「侧栏先保持打开并显示"正在连接"；成功且取得可展示的
        // 目标目录后才自动关栏」*。`onOpened` 的语义正是「已经取得可展示的目标
        // 目录之后」（见 `RemoteStoreHost.kt` 该形参的 KDoc），所以这一行**不是**
        // "点了就关"，而是"成功了才关" —— 连接失败时侧栏留在原地让用户重试。
        //
        // 为什么写在这里而不是 `ui/remote/` 目录：`setSidebarOpen` 是 `BrowserScreen`
        // 内部的受控写入口（受控时只上报给导航层），`ui/remote` 拿不到它。
        // 这与侧栏齿轮那条 `onOpenSettings` 的分工完全同构：**谁能改侧栏，谁接回调**。
        onOpened = { setSidebarOpen(false) },
    )

    // ── 1.7.x 用户第 ⑪ 条：面包屑临时连接 ──────────────────────────────────
    //
    // 用户原话：「…直接输入协议名://user@连接地址或协议名://连接地址（不带用户名）
    // **临时连接**，点击勾勾后弹出悬窗显示尝试与服务器通信，连通后显示…三按钮，
    // 取消就返回到面包屑的输入框界面，**连接就连过去，并也同步显示在侧拉栏的
    // 后台连接分组，并标注临时连接**」
    //
    // 这一层只做三件事：
    // 1. `begin(...)`：解析 + 打开探测悬窗（**不碰**路径栏状态 ⇒ 取消天然回到输入框）；
    // 2. 连接成功后把**当前激活栏**导航到服务器给的实际根目录（与其他入口同一口径）；
    // 3. 什么都不写进 `RemoteStoreStore`（临时连接不是一条已保存的网络存储）。
    val temporaryConnect = com.cufiles.ui.remote.TemporaryConnectController.remember(
        onConnected = { _, target -> state.navigateTo(state.activeSlot, target) },
        onMessage = messageSink,
    )

    com.cufiles.ui.ToolPageHost(child = Unit.takeIf { apkPage }, detail = {
        ApkExtractorPage(fileMenu, toastHostState, onBack = { setSidebarOpen(true); apkPage = false }, onVisit = { file ->
            setSidebarOpen(false)
            apkPage = false
            val slot = state.activeSlot
            val target = FileLocation.LocalPath.of(file.parentFile!!.path)
            if (state.current(slot) != target) state.navigateTo(slot, target)
            state.revealIncoming(target, file.name, slot)
        })
    }) {
    CompositionLocalProvider(
        LocalCuGlassMenus provides glassMenus,
        LocalCuGlassMenuBackdropHost provides glassMenuBackdropHost,
        LocalFileNameMaxLines provides fileNameMaxLines,
    ) {
        // 外层 Box 只为一件事：**把侧栏排在 Scaffold 之上**。
        //
        // ## 为什么不能在 `Scaffold` 的 content 槽里画侧栏（1.2.0 实机抓到的 bug）
        //
        // `Scaffold` 的绘制顺序是 `topBar → bottomBar → snackbar → floatingToolbar →
        // fab → popup → MainContent`（`ScaffoldLayoutContent` 枚举就是那个顺序，
        // 已 `javap` 核对）。content 槽在**最后**绘制，但它**只占内容区**：
        // 顶栏与底栏是另外两个 placeable，尺寸与位置都由 Scaffold 决定。
        //
        // 第一版把侧栏放在 content 槽里，实测（`sidebar-v1-bug.png`）：
        // 抽屉面板确实从左滑了进来，但**顶栏的「CUFiles」文字与齿轮压在了抽屉上**，
        // 底栏五枚按钮也盖在抽屉底部 —— 因为那两条 bar 在 content **之后**绘制。
        // 这正是"看起来像两张图叠在一起"的那种廉价感。
        //
        // 修法：把侧栏提到 `Scaffold` 的**兄弟节点**、且在它**之后**绘制
        // （Compose 的 Box 按声明顺序绘制，后者在上）。这样抽屉真正是全屏模态层。
        //
        // 副作用与核对：
        // - 侧栏不再被 `scaffoldPadding` 裁剪 —— 它本来就要全屏（遮罩要盖住两条 bar）；
        // - `CuGlassMenuLayer` 仍在 `Scaffold.popupHost` 里，因此**三点面板画在抽屉之下**。
        //   这是对的：抽屉展开时三点面板必然已经收起（点侧栏按钮不会同时开面板），
        //   而万一两者同时为 true，让"全屏模态层"盖住"局部面板"也符合层级直觉。
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    val origin = coords.boundsInWindow().topLeft
                    if (browserRootOrigin != origin) browserRootOrigin = origin
                }
                // ── 0.1.71/0.1.73：原地重命名期间，**点**输入框外空白 ⇒ 保存；
                // **上下滑动文件区域** ⇒ 正常滚动、不关闭输入框。 ──────────────────
                //
                // 关键区别：不能一按下就保存/消费（那会把滚动也变成"关闭"）。
                // 只观察 Initial pass：按下时不消费；若位移超过 touchSlop ⇒ 认定是滚动手势，
                // 直接放手让 LazyColumn 正常滚动；若原地上抬 ⇒ 才消费 up 并提交。
                .pointerInput(inlineRename) {
                    if (inlineRename == null) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val down = event.changes.firstOrNull { it.changedToDownIgnoreConsumed() } ?: continue
                            val bounds = inlineRenameBounds ?: continue
                            val point = Offset(
                                down.position.x + browserRootOrigin.x,
                                down.position.y + browserRootOrigin.y,
                            )
                            // 点在输入框内：交给输入框自己处理（移动光标/选字）。
                            if (bounds.contains(point)) continue

                            val start = down.position
                            var moved = false
                            var upChange: androidx.compose.ui.input.pointer.PointerInputChange? = null
                            while (true) {
                                val next = awaitPointerEvent(PointerEventPass.Initial)
                                val change = next.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    upChange = change
                                    break
                                }
                                val dx = change.position.x - start.x
                                val dy = change.position.y - start.y
                                if (!moved && dx * dx + dy * dy > touchSlop * touchSlop) {
                                    // 这是一次滑动（用户要看列表）⇒ 不再追踪、绝不提交/消费。
                                    moved = true
                                    break
                                }
                            }
                            if (!moved && upChange != null) {
                                upChange.consume()
                                submitInlineRename()
                            }
                        }
                    }
                },
        ) {
        Box(Modifier.fillMaxSize().cuGlassMenuBackdrop(sidebarDialogs)) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            // 顶栏 / 底栏是**白条**（surface），中间内容区是**浅灰底**（background）。
            // 这是 MIUI/HyperOS 的标准骨架：上下两条白边把画面框住，中间那片灰让白卡片浮起来。
            // 若整屏统一用 background，顶栏会跟着变灰、和底栏割裂；若统一用 surface，
            // 内容区就白茫茫一片、卡片层次全丢了。
            //
            // **0.7.0**：容器色恢复成 `colors.surface`。0.6.0 那段"glass 生效时改透明"
            // 的 hack 随全站 glass 一起删除 —— 顶栏 / 底栏现在就是普通 surface 白条。
            containerColor = colors.surface,
            // 0.1.67：全应用统一「轻墨 Ink Capsule」Toast（方向 B，底部居中悬浮于底栏上方）。
            snackbarHost = { CuToastHost(toastHostState) },
            // popupHost 是 `Scaffold` 里**绘制顺序最上面**的一层，与 body / 两条 bar
            // 都是平级 placeable。三点面板必须挂在这里：
            // - 面板按 window 坐标绝对定位（`placeGlassPopup`），宿主不够大会被裁；
            // - 面板若画在它自己的采样 backdrop 之内，玻璃会采到自己（鬼影）。
            // 顺序：先 glass 面板、再普通弹窗宿主 —— 与 Melox 的 `popupHost` 一致。
            popupHost = {
                CuGlassMenuLayer(glassMenus)
                if (newEntry.target != null) {
                    NewEntryDialog(newEntry, onDismissFinished = newEntry::finished, onConfirm = { newEntry.submit(state) })
                }
                ArchivePasswordDialog(state.archivePrompt)
                state.pendingRemoteOpen?.let { (_, entry) ->
                    val size = if (entry.size < 0L) "大小未知" else com.cufiles.core.SizeText.formatSize(entry.size)
                    com.cufiles.ui.remote.StoragePrompt("打开网络文件", "「${entry.name}」$size，打开可能需要下载文件并占用本机缓存。",
                        "继续打开", onDismiss = { state.confirmRemoteOpen(false) }, onConfirm = { state.confirmRemoteOpen(true) })
                }
                ArchivePasswordDialog(fileMenuPassword)
                ArchivePasswordDialog(fileMenu.archivePrompt)
                fileRequest?.let { request ->
                    androidx.compose.runtime.key(request) {
                        FileActionSheet(request) { tool ->
                            if (fileRequest !== request) return@FileActionSheet
                            fileRequest = null
                            val entry = request.entry
                            val slot = request.slot ?: return@FileActionSheet
                            when (tool) {
                                BuiltIn.TEXT -> openInEditor(entry, knownHead = null)
                                BuiltIn.AUDIO -> audioEntry = entry
                                BuiltIn.IMAGE, BuiltIn.VIDEO -> openMedia(com.cufiles.ui.media.MediaRequest.browser(
                                    entry, state.pane(slot).entries, video = tool == BuiltIn.VIDEO))
                                BuiltIn.APK -> apkEntry = entry
                                BuiltIn.FONT -> openFont(entry)
                                BuiltIn.BROWSE -> state.openEntry(slot, entry)
                                BuiltIn.ARCHIVE -> state.openEntry(slot, entry, asArchive = true)
                                BuiltIn.OTHER_PANE -> state.openEntry(slot.opposite, entry)
                                null -> Unit
                            }
                        }
                    }
                }
                AudioPreview(audioEntry) { audioEntry = null }
                ApkPreview(apkEntry, state, { apkEntry = null }, messageSink)
                // 文件操作长按悬窗（0.1.24 t5）—— 与 `CuGlassMenuLayer` **同级**：
                // 两者都是按 window 坐标绝对定位的浮层，就地画进栏里会被 `clip` 再解释一次
                // （见 `CuContextMenu` 的坑 ②）。同级之后"侧栏展开时长按条目" ⇒ 悬窗在抽屉之上。
                FileContextMenuHost(state = fileMenu, callbacks = fileMenuCallbacks)

                // ── t14 ②：拖放面板（用户要的"能复制/移动"）──────────────────
                //
                // 与 `CuGlassMenuLayer` / `FileContextMenuHost` **同级**：
                // 三者都是按 window 坐标绝对定位的浮层，就地画进栏里会被 `clip` 再解释一次。
                //
                // ## 判据 7：面板出现**不代表任何 I/O 已开始**
                //
                // `onCopy` / `onMove` 里才真正执行，且执行前先做判据 8 的失效比对。
                // ── 0.1.27 t20：松手面板（**只由 DropChoice 驱动**）──────────────
                //
                // 用户判据 5：「点『复制/移动』：**只发出一次**相应传输命令，
                //              **绝不出现普通长按面板**。」
                //
                // ⇒ 本块的 `onCopy` / `onMove` **只调 `dragOverlay.chooseDropAction`**，
                //   **不碰 `fileMenu.openForEntry`**（上轮串线正是因为转调了它）。
                //
                // ⚠️ 判据 8（目标失效 ⇒ 取消）已合并进 `DragOverlayState.chooseDropAction` 的
                //   冻结比对：`menu.frozenTarget` 与当前目录不一致时不入队。
                val overlayNow = dragOverlay.overlay

                // ── 退场缓存（0.1.27 退出动画修复）──────────────────────────
                //
                // ## 为什么需要它
                //
                // `Overlay.Closing` **只有 `id`**（其余字段已随 `DropChoice` 一起丢弃）——
                // 而退场动画期间面板**仍在组合树里**，它需要 `anchorBoundsInWindow`。
                //
                // ⇒ 若 `Closing` 时传 `Rect.Zero`，面板会**从屏幕原点开始收** ⇒ 观感是"闪一下"。
                // ⇒ 所以缓存退场前的完整状态（锚点 / 标签），退场期间从它读。
                //
                // ⚠️ 用户原话：「如果一设 `visible=false` 就从组合树移除，**退出动画永远不会播放**。」
                // 而"保留在树里"就必须**保留它的参数**。
                var lastDropChoice by remember {
                    androidx.compose.runtime.mutableStateOf<Overlay.DropChoice?>(null)
                }
                if (overlayNow is Overlay.DropChoice) lastDropChoice = overlayNow

                // ⚠️ 渲染条件必须**同时接受 `Closing`** —— 否则退场期间面板被移除，动画永不播放。
                val shown = when (overlayNow) {
                    is Overlay.DropChoice -> overlayNow
                    // 退场：用缓存的快照（锚点保持退场前的值）
                    is Overlay.Closing -> lastDropChoice
                    else -> null
                }
                // ⚠️ 退场结束后必须**真的**回到 `None`，否则 `Overlay.Closing` 会永远停留
                //（面板一直留在树里、`blocksTouches()` 恒真 ⇒ 底层永远点不动）。
                //
                // 延迟取 600ms：库的 `transformBounds(false)` ≈ 450ms 落定，
                // `GlassMenu.BackdropReleaseDelayMillis = 600` 是同源约定
                // ⇒ 动画播完再移除，不多留也不少留。
                if (overlayNow is Overlay.Closing) {
                    LaunchedEffect(overlayNow.id) {
                        kotlinx.coroutines.delay(600)
                        dragOverlay.finishClosing(overlayNow.id)
                    }
                }

                if (shown != null) {
                    // `show = true` 只在**不是**退场时；退场时 `show = false` 让库播退出动画。
                    val stillOpen = overlayNow is Overlay.DropChoice
                    val menuId = shown.id
                    val targetLabel = "「" + state.slotLabel(shown.target.paneId) + "」当前目录"
                    // ⭐ 0.1.31 t52：松手点落在文件夹行上时，面板多一组「复制/移动到「folder」」。
                    val folderHit = shown.folderUnderFinger
                    // 把「选动作 → 校验 → 执行」抽成一个本地函数，供 4 个回调共用
                    // （文件夹组 / 当前目录组 × 复制 / 移动）—— 避免 4 份重复逻辑各自漂移。
                    //
                    // ⚠️ 目标失效校验（判据 8）仍然比的是**目标栏的当前目录**
                    // （`shown.target.directory` vs `state.current(...)`）—— 因为
                    // 「栏目录变了」意味着"这个文件夹是不是还在"也失效了，取消是对的。
                    val performDrop: (TransferKind, com.cufiles.core.FileLocation) -> Unit = { kind, targetDir ->
                        dragOverlay.chooseDropAction(menuId, kind) {
                            // ⚠️ 0.1.58 t10：这里**不得**再调 `dragOverlay.dismiss(menuId)`。
                            //
                            // `chooseDropAction` 在调本回调**之前**已经无条件把 overlay 切到
                            // `Overlay.Closing(menu.id)`（CrossPaneDragHost.kt:1142）。失效分支
                            // 若再同步 dismiss ⇒ dismiss 看到 `current is Closing` ⇒ 立刻
                            // `Overlay.None`（同文件 :1201-1205）⇒ 同一帧 `shown == null`
                            // ⇒ `CuDropActionMenu` 与锚点 `CuDropMenuAnchor` 同帧 detach，但
                            // `CuGlassMenuLayer` 仍用旧 entry 多渲染一帧 ⇒ 库 anchor 已清空
                            // ⇒ `placeGlassPopup(Rect.Zero)` 把全尺寸面板画到屏幕左上角
                            // (31.5,136) 一帧后硬切消失（t9 AUDIT / t10 证据）。
                            //
                            // 改后：失效分支只弹 snackbar 并返回 false；退场动画由
                            // `Closing` 的 600ms 收尾（下方 `LaunchedEffect(overlayNow.id)`
                            // 的 `delay(600)` + `finishClosing`）正常播完。
                            if (dropTargetInvalid(
                                    shown.target.directory,
                                    state.current(shown.target.paneId),
                                )
                            ) {
                                // ⚠️ 0.1.31 t51：失败时**给原因**；关面板已由 chooseDropAction
                                // 切好的 `Overlay.Closing` 驱动（见上，不在此处 dismiss）。
                                scope.launch {
                                    toastHostState.showToast(
                                        message = "目标目录已改变，操作已取消（未改投新目录）",
                                        tone = CuToastTone.Error,
                                    )
                                }
                                false
                            } else {
                                if (shown.selectionEntries.isNotEmpty()) {
                                    fileMenu.startDropTransferSelection(
                                        sourceSlot = shown.source.paneId,
                                        entries = shown.selectionEntries,
                                        sourceDir = state.current(shown.source.paneId),
                                        targetSlot = shown.target.paneId,
                                        targetDir = targetDir,
                                        move = kind == TransferKind.MOVE,
                                    )
                                } else {
                                    fileMenu.startDropTransfer(
                                        sourceSlot = shown.source.paneId,
                                        entry = shown.source.entry,
                                        sourceDir = state.current(shown.source.paneId),
                                        targetSlot = shown.target.paneId,
                                        // **冻结的**目标目录（松手那一刻的，不是"当前"）
                                        targetDir = targetDir,
                                        move = kind == TransferKind.MOVE,
                                    )
                                }
                            }
                        }
                    }
                    com.cufiles.ui.components.CuDropActionMenu(
                        // ⚠️ 退场时 `show = false`（让库播退出动画），但**仍在组合树里**。
                        show = stillOpen,
                        // 锚点 = **实际松手点**（host 局部 ⇒ 窗口坐标，**只转这次**）
                        // ⚠️ 用 `shown`（退场时来自缓存）—— 保持退场前的值，不从原点开始收。
                        anchorBoundsInWindow = androidx.compose.ui.geometry.Rect(
                            left = shown.releasePx.x + hostOriginInWindow.value.x,
                            top = shown.releasePx.y + hostOriginInWindow.value.y,
                            right = shown.releasePx.x + hostOriginInWindow.value.x,
                            bottom = shown.releasePx.y + hostOriginInWindow.value.y,
                        ),
                        targetLabel = targetLabel,
                        // ⭐ 文件夹组（t52）：`folderLabel = null` ⇒ 只渲染 2 项（不退化）。
                        folderLabel = folderHit?.label,
                        // 0.1.82：压缩包内条目拖到文件夹上时只给复制两项。
                        copyOnly = shown.copyOnly,
                        onCopyIntoFolder = { folderHit?.let { performDrop(TransferKind.COPY, it.targetLocation) } },
                        onMoveIntoFolder = { folderHit?.let { performDrop(TransferKind.MOVE, it.targetLocation) } },
                        // 当前目录组：targetDir = 该栏当前目录（安全默认）。
                        onCopy = { performDrop(TransferKind.COPY, shown.target.directory) },
                        onMove = { performDrop(TransferKind.MOVE, shown.target.directory) },
                        // 用户原话：「旧面板的 onDismissRequest **只能关闭自己的 ID**」
                        onDismiss = { dragOverlay.dismiss(menuId) },
                    )
                }
                // ── 0.1.59：任务面板 root 层宿主 ────────────────────────────
                // 直接组合 `CuGlassMorphPanel`（不再经 `CuGlassMenuRegistrar`）：
                // `show` 是普通组合参数，退场时同一棵库组件会收到 false 并播弹簧。
                CuTaskPanelHost(
                    state = fileMenu,
                    anchorState = taskPanelAnchorState,
                    tasksOpen = tasksPanelOpen,
                    onOpenChange = { tasksPanelOpen = it },
                    // 入口 B：点任务行 ⇒ 打开同一个传输详情组件。
                    onOpenDetail = { id -> fileMenu.openDetail(id) },
                )
                MiuixPopupHost()
            },
            topBar = {
                BrowserTopBar(
                    state = state,
                    modifier = newEntry.background,
                    pathMode = pathMode,
                    pathText = pathTextState,
                    onBeginEdit = {
                        state.closeSearch()
                        val current = state.current(state.activeSlot)
                        val text = pathBarMachine.beginEditing(current)
                        // ── 1.5.0 用户第 ⑩ 条：远程位置在输入框里显示成
                        // `协议://ip:port/目录`（用户例子：`ftp://192.168.0.1:22/sdcard/`）──
                        //
                        // 状态机给的 `text` 是**裸路径**（`/sdcard`）。直接显示它会让用户
                        // 以为自己在编辑本机目录 —— 而这一栏其实在 NAS 上。
                        // `remoteUrlOf(location, config)` 把两者拼成完整地址
                        // （端口恒显示、路径以 `/` 结尾、不含凭证）。
                        //
                        // 只在**能拼出 URL**（= 确实是远程位置且能找到对应配置）时覆盖；
                        // 否则原样用裸路径（本地位置永远走这一支）。
                        val displayText = com.cufiles.data.remote.remoteUrlOf(
                            location = current,
                            config = if (current is com.cufiles.core.FileLocation.RemotePath) {
                                current.configId?.let(RemoteStoreStore::get) ?: RemoteStoreStore.activeConfig.value
                            } else {
                                null
                            },
                        ) ?: text
                        pathTextState.setTextAndPlaceCursorAtEnd(displayText)
                        pathMode = pathBarMachine.mode
                    },
                    // 用户第 ⑤ 条：点叉**立即**收键盘。顺序由 [cancelEditing] 保证
                    // （先 `keyboardController.hide()`，再切状态）。
                    onCancelEdit = {
                        cancelEditing(pathMode, keyboardController, pathBarMachine) { pathMode = it }
                    },
                    onSubmitPath = submitPath@{
                        // ── 1.7.x 用户第 ⑪ 条：面包屑里粘协议 URL ⇒ 临时连接 ──────────
                        //
                        // 用户原话：「支持文件面包屑变为输入框时直接输入协议名://user@连接地址
                        // 或协议名://连接地址（不带用户名）临时连接，点击勾勾后弹出悬窗…」
                        //
                        // ## 为什么这段只能写在这里
                        //
                        // 「勾勾」是 `BrowserTopBar` 的 `onSubmitPath`，`ui/remote` 里
                        // 没有任何入口能拦到它 —— 不在这里判断，用户粘 `ftp://nas` 点勾，
                        // `PathBarStateMachine.submit` 会把它当相对路径拼成
                        // `/sdcard/ftp:/nas` 这种垃圾目录，然后"连接失败"地跳过去。
                        //
                        // ## 为什么"取消回到输入框"是天然结果而不是额外状态
                        //
                        // `beginTemporaryConnect` 命中时**只**打开悬窗，**不**碰
                        // `pathBarMachine`、**不**收键盘、**不**改 `pathTextState`
                        // ⇒ 关掉悬窗后编辑态仍在，输入框里的文本还在。这正是用户要的
                        // 「取消就返回到面包屑的输入框界面」。
                        //
                        // ## 未命中（普通路径）时**一个字节都没动**
                        //
                        // `RemoteTempConnect.parse` 是纯函数；返回 false 就往下走原有逻辑。
                        // 协议白名单只认 ftp/ftps/sftp/smb/webdav/webdavs/s3 七种 scheme，
                        // 因此 `/sdcard/Download`、`C:\Users`、`https://…` 都不会被误认。
                        if (temporaryConnect.begin(pathTextState.text.toString(), appContext)) {
                            return@submitPath
                        }
                        val accepted = submitPath(
                            machine = pathBarMachine,
                            raw = pathTextState.text.toString(),
                            state = state,
                            // D7：远端栏输入本地路径 ⇒ 弹确认（不猜、也不拒绝）
                            onConfirmLocalSwitch = { localSwitchConfirm = it },
                        )
                        // 提交成功时 `PathBarStateMachine.submit` 已经把 mode 切回
                        // BREADCRUMB，输入框随之离场；这里同样**先**收键盘再让
                        // 状态机的结果生效（否则与「叉」一样要等焦点丢失才收）。
                        if (accepted) keyboardController?.hide()
                        pathMode = pathBarMachine.mode
                    },
                    onBreadcrumbClick = { index ->
                        // 走**面包屑专用**入口：只移高亮、不截断显示路径（用户第 ⑤ 条）。
                        // 这里不能再自己 `PathBreadcrumb.split(current)` 再 navigateTo ——
                        // 那样下标会相对"实际位置"算，而用户点的是"显示层级"里的一段，
                        // 两者在点过一次面包屑之后就不一样了。
                        state.navigateFromBreadcrumb(state.activeSlot, index)
                    },
                    onOpenSidebar = { state.closeSearch(); setSidebarOpen(true) },
                    // ── 1.5.0 用户第 ⑥ 条：长按笔图标复制当前路径 ─────────────
                    //
                    // ## 复制的是"当前激活栏的路径"，而且是它**在界面上显示的那一条**
                    //
                    // 三种位置各有自己的"正确文本"：
                    // - **本地**：`/storage/emulated/0/Download`（规整后的绝对路径）；
                    // - **远程**（网络存储）：用户第 ⑩ 条要求输入框显示
                    //   `协议://ip:port/目录` —— 复制出来的也必须是这样，否则用户
                    //   粘到浏览器里会得到一条本机根本不存在的路径；
                    // - **SAF**：`docId`（没有别的可表达形式）。
                    //
                    // 因此这里**不**直接用 `state.current(slot).toString()`，而是走
                    // `PathBreadcrumb.editableText(...)`（与"点笔进入编辑态时预填的
                    // 那段文字"**同一个函数**）—— 于是"复制到的"与"进入编辑看到"
                    // 永远是同一条字符串，不存在两套格式化。远程位置再用
                    // `remoteUrlOf(...)` 升格成 URL。
                    //
                    // ## 0.1.67 专属小提示（不用 Toast / Snackbar）
                    //
                    // 用户原话：「长按顶栏里的项复制文件路径那个不用toast，这个提示单独做，
                    // 直接在触发位置附近随机位置显示蓝底白字已复制文件路径即可，注意这个
                    // 单独的要有圆角设计，以及小一点，不要像toast一样那么大」。
                    //
                    // 笔图标把自身 window 矩形作为参数传进来，[CuCopyPathHintHost] 在它
                    // 附近随机落点显示蓝底白字小胶囊，不占用页面底部的 Toast 位置。
                    onCopyPath = { anchor ->
                        val slot = state.activeSlot
                        val location = state.current(slot)
                        val config = if (location is com.cufiles.core.FileLocation.RemotePath) {
                            location.configId?.let(RemoteStoreStore::get) ?: RemoteStoreStore.activeConfig.value
                        } else {
                            null
                        }
                        val text = com.cufiles.data.remote.remoteUrlOf(location, config)
                            ?: com.cufiles.core.PathBreadcrumb.editableText(location)
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                        copyPathHintState.show(anchor)
                    },
                    onMenuAction = { action ->
                        when (action) {
                            BrowserMenuAction.REFRESH -> state.refreshBoth(showHint = true)
                            BrowserMenuAction.SEARCH -> {
                                if (pathMode == PathBarMode.EDITING) {
                                    cancelEditing(pathMode, keyboardController, pathBarMachine) { pathMode = it }
                                }
                                state.openSearch()
                            }
                            BrowserMenuAction.SELECT_ALL -> state.toggleSelectAllOnActive()
                        }
                    },
                )
            },
            bottomBar = {
                BrowserBottomBar(
                    state = state,
                    modifier = newEntry.background,
                    newEntryFocus = newEntry.trigger,
                    onNewEntry = {
                        newEntry.open(state.activeSlot, state.current(state.activeSlot), true)
                    },
                    // ── 0.1.34 t60：面板打开期间整条底栏 inert（视觉保留、触摸不响应）──
                    //
                    // ## 为什么必须有这一行（真机实测的可用性缺陷）
                    //
                    // 底栏五枚按钮的 48dp 热区 y∈[2209,2335]、全宽分布
                    // （`[75,..][201,..] … [879,..][1005,..]`），而用户关长按面板时
                    // 习惯点"面板外的空白" —— **那片空白正是底栏按钮**。
                    // 0.1.33 实测：面板关掉之后再点 (540,2300) = 一次**真实的**「新建」点击
                    // ⇒ 弹新建对话框 ⇒ 用户要再按 BACK。
                    //
                    // ## 为什么读 `fileMenu.openFor`（而不是本地 remember）
                    //
                    // 它是**唯一真值源**：面板开着 ⇔ `openFor != null`。由状态驱动，
                    // "面板关掉后立刻恢复"是**结构上成立**的（不需要任何清除逻辑），
                    // 也就不可能出现"永久禁用底栏"。`BottomBarInertTest` 断言的就是
                    // 这一行的**完整形态**。
                    //
                    // ## 为什么不是"把遮罩改成不含底栏"
                    //
                    // 那样第一次点击就直接命中「新建」热区 ⇒ 从"关面板"变成"开对话框"，
                    // 比现状更糟（现状第一次点击被遮罩吃掉、是安全的）。
                    // 详见 `BrowserBottomBar` 的 `inert` 参数文档。
                    //
                    // ⚠️ `bottomBarInert(开, 正在退场)` 是**纯函数**：测试断言的
                    // 就是渲染调用的那一个（判据②③ 的取舍写在它的 KDoc 里）。
                    inert = bottomBarInert(
                        panelOpen = fileMenu.openFor != null,
                        panelClosing = panelClosing,
                    ),
                    onShowSelectionHelp = { selectionHelpShow = true },
                )
            },
        ) { scaffoldPadding ->
            // 录制层的位置：**只覆盖内容区**（body），不含两条 bar、也不含 popupHost。
            //
            // 为什么这次可以挂在内容区上（0.6.0 必须挂满屏）：
            // 0.6.0 的玻璃面是**两条 bar 自己**，bar 又在 body 之上、与 body 平级，
            // 所以录制层必须与屏幕同坐标，否则 bar 采样时算出的局部坐标落到录制层外。
            // 0.7.0 只剩三点面板用 backdrop，而面板画在 `popupHost`（在 body **之后**
            // 绘制），所以只要录制层是 body 的祖先就满足"先录后画"，且录制面积从
            // 整屏缩到内容区（顶栏 56dp + 底栏 ~72dp 不再被录）。
            //
            // 面板展开时 `cuGlassMenuBackdrop` 才挂上 `layerBackdrop`；收起后立刻摘掉，
            // 稳态零开销（这正是用户"不要全局 glass"的落点）。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .cuGlassMenuBackdrop(glassMenuBackdropHost),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(scaffoldPadding)
                        .then(newEntry.background)
                        // 内容区自己铺灰底：顶/底栏的白条到此为止，卡片从这里开始浮。
                        .background(colors.background),
                ) {
                    BrowserSearchBar(state)

                    // ── 0.1.35 t66：信息栏（任务状态，右半）─────────────────────
                    //
                    // ## ⚠️ 这是**临时位置**，待 visual-029 的整行规格
                    //
                    // 用户第 3 条要的是"最右侧为任务"的一整行信息栏（左半 = 文件夹数/文件数/
                    // 目录大小，由 visual-029 的 t65 做）。整行规格还没到，所以这里先只挂右半、
                    // 靠 `End` 对齐把它放在最右 —— **这不是设计决定，规格到了要整行替换。**
                    //
                    // ## 为什么挂在"顶栏之下、文件区之上"
                    //
                    // ① 用户在描述整体布局时的顺序是"顶栏 → 路径 → 文件区 → … → 最右侧为任务"，
                    //    信息栏属于**文件区之上的一条**；
                    // ② 挂在这里**不碰手势段**（`DualPaneBody` 里的 pointerInput，t63 刚改完）
                    //    —— 队长明确要求不许动那一段。
                    //
                    // ## 为什么 `onOpenDetail` 现在还是空实现
                    //
                    // 用户第 3 条："点击具体的任务可以打开详细信息（见下）"，
                    // 而"见下"= 第 5 条（移动/复制弹窗）。两者约定用**同一个**详情组件（t67），
                    // 那个组件还没做 ⇒ 这里先留入口 + 明确注释，等 t67 接上。
                    // ⚠️ **不留空 lambda 也行的替代**：传 null 让入口消失 —— 但那会让
                    //    "点任务行"变成死区（假沉默），比"暂时什么都不做"更糟。
                    //    所以留入口，并在 t67 里补实现（守门会盯这个 TODO）。
                    // ── 0.1.34 t65：**信息栏左半**与右半**同一行** ─────────────
                    //
                    // 用户第 3 条：「在顶栏与文件区域之间新增**矮矮的一行**，最左侧显示
                    // 文件夹/文件/目录大小 …… 最右侧为任务」。
                    // ⇒ **一行两块**，不是两行。左半是 `InfoBarRow`（含左半计数），
                    //   右半由 `right` 槽放进 `CuTaskStatusBar`。
                    //
                    // ⚠️ 高度由 `InfoBarRow` 统一给 `Dimens.infoBarHeight`（**真值见该令牌**），
                    //    两块必然同高；右半**不设 weight** ⇒ 永不被挤到第二行（判据⑥）。
                    // ⚠️ 此处**不写具体 dp**：本注释曾写"(32dp)"，而令牌早已不是 32dp
                    //    （0.1.37→24dp、0.1.41→更小）。注释里的数字必然漂移，只留令牌名。
                    //
                    // ⚠️ 目录大小是**异步**的（`DirectorySizeCache.sizeText` 是 suspend，
                    //    走 statTree + 并发闸门）。这里用 `produceState` 订阅：
                    //    算完 ⇒ 状态变 ⇒ 自动重组 ⇒ 判据⑤（不得要求刷新页面）。
                    //    `sizeText` 返回 null（没算完 / 算不出来 / 未绑定）⇒ 整段省略（判据③）。
                    //
                    // ── 0.1.41 t3：**只订阅激活栏**（用户第 4 条"只显示一份"）──────
                    //
                    // 改前这里有两个 `produceState`（leftSizeText / rightSizeText），
                    // 分别订阅两栏的目录大小。用户 0.1.41 第 4 条明确否掉了"两栏各一组"：
                    // > 「文件夹，文件和大小**只显示一份**就行…你怎么加个 | 然后重复显示」
                    // ⇒ 只有激活栏那一份还会被渲染 ⇒ 另一栏的目录大小**不该再被计算**
                    //   （那是白扫一棵树：`statTree` 是递归且带并发闸门的真实 I/O）。
                    //
                    // ⚠️ `activeSlot` 变化时 `produceState` 会重启（它是 key）⇒ 切栏后
                    //    信息栏跟着换成新激活栏的数据，不会显示"上一栏的旧值"。
                    // 0.1.83：独立成子组合，只让信息栏随多选数量/目录大小重组，
                    // 不把整页 BrowserScreen 拖进每次选择变化的无效重组。
                    BrowserInfoBar(
                        state = state,
                        directorySizes = directorySizes,
                        fileMenu = fileMenu,
                        taskPanelAnchorState = taskPanelAnchorState,
                        tasksPanelOpen = tasksPanelOpen,
                        onTasksPanelOpenChange = { tasksPanelOpen = it },
                    )

                    DualPaneBody(
                        state = state,
                        modifier = Modifier.fillMaxSize(),
                        // 1.7.1 第 ⑦ 条：两栏共用**同一份**大小缓存与同一个并发闸门
                        // （见 `DirectorySizeCache.shared` 的说明：两栏各建一份会让
                        // 同一个目录被扫两遍，闸门也失效）。
                        directorySizes = directorySizes,
                        onEntryLongPress = fileMenu::openForEntry,
                        onSelectionLongPress = { slot, anchor -> fileMenu.openForSelection(slot, anchor) },
                        dropFileAreas = dropFileAreas,
                        // host 的窗口原点上报给本层（面板锚点换算要用）
                        onHostOriginChanged = { hostOriginInWindow.value = it },
                        // 0.1.71：原地重命名状态与提交/命中矩形往两栏传。
                        inlineRename = inlineRename,
                        inlineRenameState = inlineRenameState,
                        onInlineRenameCommit = { submitInlineRename() },
                        onInlineRenameBounds = { bounds ->
                            if (inlineRenameBounds != bounds) inlineRenameBounds = bounds
                        },
                        // ⭐ t20：松手后的分派（**唯一出口**）
                        onDragRelease = { result, _, hostOrigin ->
                            when (result) {
                                // 原地松手 ⇒ 普通长按面板（唯一来源：既有的 `openForEntry`）
                                is ReleaseResult.OpenFileActions -> {
                                    // ⚠️ 0.1.28 t48：这里原来还有一行
                                    // 一行「置浮层态」的调用 —— 已删。
                                    //
                                    // 那个态**没有任何渲染读取点**（普通长按面板由 `fileMenu`
                                    // 自己渲染），而 `dismiss()` 只有 `DropChoice` 会调
                                    // ⇒ 置了之后**永久回不到 `None`**。
                                    // 而 `blocksTouches()` 的实现是 `overlay != None`
                                    // ⇒ 谁哪天把它接上做"面板挡底层"，就是「长按一次之后列表点不动」。
                                    //
                                    // ⇒ 「原地松手弹面板」这条需求**只由下面这一次调用完成**。
                                    //
                                    // ⭐ 0.1.31 t50：但**长按 500ms 成立时已经弹过了**
                                    // （`menuAlreadyShown = true`）⇒ 这里不能再弹，
                                    // 否则面板会「闪一下重开」（用户判据 ④）。
                                    if (!result.menuAlreadyShown) {
                                        val fingerAnchorRect = com.cufiles.ui.components.cuFingerAnchorRect(
                                            fingerPx = androidx.compose.ui.geometry.Offset(
                                                result.fingerPx.x + hostOrigin.x,
                                                result.fingerPx.y + hostOrigin.y,
                                            ),
                                            side = fingerAnchorSidePx,
                                        )
                                        if (result.selectionEntries.isNotEmpty()) {
                                            fileMenu.openForSelection(result.source.paneId, fingerAnchorRect)
                                        } else fileMenu.openForEntry(
                                            result.source.paneId,
                                            result.source.entry,
                                            // ── 0.1.42 t2：锚点 = **手指位置**，不是整行矩形 ──
                                            //
                                            // ## 用户原话（第 2 项）
                                            //
                                            // > 「**要求弹出的面板位置根据手指位置**，并且**动画也从手指开始**，
                                            // >  **关闭动画时从哪出来就从哪回去**，**不要固定左上角动画出去**」
                                            //
                                            // ## 改前是什么（实机逐帧实证，0.1.41）
                                            //
                                            // 改前这里传的是 `result.source.boundsInHost`（**整行**），
                                            // 而 `cuContextMenuStartRect` 只取 `anchor.left/top`
                                            // ⇒ 形变起点恒为**那一行的左上角**。
                                            // 实测：同一行手指 x=80 与 x=450（跨 370px），
                                            // 面板终态**一个像素都没变**；退场连续 10 帧收向行左上角 (30,1122)。
                                            // 证据：`artifacts/t42-t2-evidence/`。
                                            //
                                            // ## 现在为什么用 `result.fingerPx`
                                            //
                                            // `fingerPx` 由 `CrossPaneDragHost.releaseInner()` 在
                                            // **置 Idle 之前**带出来（host 局部坐标）⇒ 与 `hostOrigin`
                                            // 相加即 window 坐标，正是锚点要的坐标系。
                                            //
                                            // ⚠️ **必须用 `result.fingerPx`，不能回头读 `dragHost.state`**：
                                            //    那一刻 `state` 已被置回 `Idle`，`fingerPx` 已经没了
                                            //    （见 `OpenFileActions.fingerPx` 的 KDoc）。
                                            //
                                            // ## 为什么方块边长是 `StartHeight`
                                            //
                                            // 与松手面板 `CuDropActionMenu` 的 `startRect` **同一个令牌、同一个构造**
                                            // （用户说"长按后拖动那个动画倒是没问题" ⇒ 照它做）。
                                            com.cufiles.ui.components.cuFingerAnchorRect(
                                                fingerPx = androidx.compose.ui.geometry.Offset(
                                                    result.fingerPx.x + hostOrigin.x,
                                                    result.fingerPx.y + hostOrigin.y,
                                                ),
                                                side = fingerAnchorSidePx,
                                            ),
                                        )
                                    }
                                }
                                // 异栏有效位置松手 ⇒ 普通条目弹出复制/移动选择面板；
                                // 0.1.81：压缩包内条目**直接复制**到目标栏当前目录，不再询问复制/移动。
                                is ReleaseResult.OpenDropChoice -> {
                                    val selectionEntries = result.selectionEntries
                                    val archiveEntry = ArchivePaths.isVirtualPath(result.source.entry.path)
                                    if (selectionEntries.isNotEmpty()) {
                                        // 0.1.83：多选拖动到另一栏 ⇒ 与普通拖动一致的两级/四项目标面板；
                                        // 若选中项含压缩包虚拟条目（只读）则只给复制项。
                                        dragOverlay.openDropChoice(
                                            source = result.source,
                                            target = result.target,
                                            releasePx = result.releasePx,
                                            folderUnderFinger = result.folderUnderFinger,
                                            copyOnly = selectionEntries.any {
                                                ArchivePaths.isVirtualPath(it.path)
                                            },
                                            selectionEntries = selectionEntries,
                                        )
                                    } else if (archiveEntry) {
                                        if (result.folderUnderFinger != null) {
                                            // 0.1.82：压缩包内条目拖到文件夹上 ⇒ 仍弹两级目标面板，
                                            // 但只给复制项（复制到该文件夹 / 复制到目标栏当前目录）。
                                            dragOverlay.openDropChoice(
                                                source = result.source,
                                                target = result.target,
                                                releasePx = result.releasePx,
                                                folderUnderFinger = result.folderUnderFinger,
                                                copyOnly = true,
                                            )
                                        } else if (staleDropTargetSnapshot(
                                                result.target.directory,
                                                state.current(result.target.paneId),
                                            )
                                        ) {
                                            scope.launch {
                                                toastHostState.showToast(
                                                    message = "目标目录已改变，操作已取消（未改投新目录）",
                                                    tone = CuToastTone.Error,
                                                )
                                            }
                                        } else {
                                            // 空白区 / 文件行松手：直接复制到目标栏当前目录，不弹选择面板。
                                            fileMenu.startDropTransfer(
                                                sourceSlot = result.source.paneId,
                                                entry = result.source.entry,
                                                sourceDir = state.current(result.source.paneId),
                                                targetSlot = result.target.paneId,
                                                targetDir = result.target.directory,
                                                move = false,
                                            )
                                        }
                                    } else {
                                        dragOverlay.openDropChoice(
                                            source = result.source,
                                            target = result.target,
                                            releasePx = result.releasePx,
                                            // ⭐ 0.1.31 t52：把"松手点落在的文件夹行"带进面板。
                                            folderUnderFinger = result.folderUnderFinger,
                                        )
                                    }
                                }
                                // 无效位置 ⇒ 不执行，但说明原因
                                ReleaseResult.Rejected -> {
                                    scope.launch {
                                        toastHostState.showToast("请拖到另一栏的文件区域再松手")
                                    }
                                }
                                ReleaseResult.Nothing -> Unit
                            }
                        },
                    )
                }
            }

            // ---------------- Overlay：全部挂在 Scaffold content 槽内 ----------------

            // ── 文件操作悬窗的三个弹窗（0.1.24 t3：把"只写不读"的三个变量接上）──
            //
            // 挂在 `NewEntryDialog` 旁边是刻意的：它们是同一层、同一批"这一次交互的
            // 临时 UI"，且**必须与写入点在同一个文件里**（这次 P0 的教训就是
            // "写入点在这里、读取点在别的文件 ⇒ 没人发现读了 0 次"）。
            // ⚠️ 渲染入口**必须**用下面这三个纯函数（详见各自 KDoc）：
            // 测试断言的就是它们，渲染用的也是它们 —— 中间没有空档。
            when (val dialog = deleteDialogState(deleteTarget, deleteTargetSlot)) {
                is DeleteDialogState.Hidden -> Unit
                is DeleteDialogState.Shown -> DeleteConfirmDialog(
                    target = dialog.entry,
                    selection = deleteSelection,
                    fileMenu = fileMenu,
                    show = deleteShow,
                    slot = dialog.slot,
                    slotLabel = state.slotLabel(dialog.slot),
                    onDismiss = { deleteShow = false },
                    onDismissFinished = {
                        deleteShow = false
                        deleteTarget = null
                        deleteSelection = null
                    },
                    onConfirm = { slot, entry ->
                        val entries = deleteSelection
                        if (entries == null) fileMenu.deleteConfirmed(slot, entry)
                        else fileMenu.deleteSelectionConfirmed(slot, entries)
                    },
                )
            }

            // 0.1.71：原地重命名遇到「扩展名变化」时的确认弹窗（用户要求注意弹窗设计）。
            RenameExtensionConfirmDialog(
                pending = pendingExtensionRename,
                show = extensionConfirmShow,
                onDismiss = { extensionConfirmShow = false },
                onDismissFinished = {
                    extensionConfirmShow = false
                    pendingExtensionRename = null
                },
                onConfirm = { pending ->
                    extensionConfirmShow = false
                    fileMenu.rename(
                        slot = pending.target.slot,
                        entry = pending.target.entry,
                        newName = pending.newName,
                        directory = pending.target.directory,
                    )
                },
            )

            when (val dialog = propertiesDialogState(propertiesTarget)) {
                is PropertiesDialogState.Hidden -> Unit
                is PropertiesDialogState.Shown -> PropertiesDialog(
                    target = dialog.entry,
                    selection = propertiesSelection,
                    show = propertiesShow,
                    onDismiss = { propertiesShow = false },
                    onDismissFinished = {
                        propertiesShow = false
                        propertiesTarget = null
                        propertiesSelection = emptyList()
                    },
                )
            }

            SelectionHelpDialog(
                show = selectionHelpShow,
                onDismiss = { selectionHelpShow = false },
                onDismissFinished = { selectionHelpShow = false },
            )

        }

            // 侧栏（1.2.0 第 ②③④⑤ 条）：**从左边缘滑入的真抽屉**，
            // 替代 1.1.0 那个 `SidebarSheet`（`OverlayBottomSheet`，从底部升起）。
            //
            // 位置：`Scaffold` 的**兄弟节点**、且在它之后声明（见外层 Box 的说明）。
            // 它必须是**全屏模态层**：遮罩要盖住顶栏与底栏，面板要能吃掉
            // 左侧 ~78% 屏宽的整条高度。
            //
            // 两层 backdrop 的关系也一并交代（避免后来的人以为"抽屉是玻璃"）：
            // 抽屉面板是**不透明**的 `colorScheme.surface`，它不参与
            // `cuGlassMenuBackdrop` 的录制（那个录制层挂在 Scaffold 的 content 槽上，
            // 而抽屉是它的**祖先节点的兄弟**）。所以抽屉展开时三点面板的玻璃
            // 采不到抽屉的内容 —— 但这两者不可能同时展开（点侧栏按钮时面板已收起），
            // 因此不构成可见问题。
            CuSidebar(
                onExtractApk = { apkPage = true },
                onLocalFtp = onLocalFtp,
                onHtmlPreview = { treeUi.show(SidebarDialog.Html(htmlDraft)) },
                treeRecords = treeRecords,
                onPickTree = pickTree,
                onOpenTree = { setSidebarOpen(false); treeUi.open(state.activeSlot, it.location) },
                onTreeActions = { treeUi.show(SidebarDialog.Actions(it)) },
                onEditTree = { treeUi.show(SidebarDialog.Rename(it)) },
                onDeleteTree = { treeUi.remove(listOf(it)) },
                show = sidebarVisible,
                onDismiss = { setSidebarOpen(false) },
                onNavigate = { target -> state.navigateTo(state.activeSlot, target) },
                // ── 1.5.0 用户第 ⑩ 条：网络分组 / 后台连接 / 加号 ────────────────
                //
                // 数据源是**两条 StateFlow**（`RemoteStoreStore.stores` /
                // `RemoteConnectionManager.active`），上面 `collectAsState` 一次、
                // 侧栏只读值 —— 于是"加一条 → 立刻出现在侧栏""断开 → 分组自己消失"
                // 都不需要侧栏持有任何网络状态，也不会出现侧栏与设置页不一致。
                networkStores = remoteStores,
                loadingDrive = remote.loadingDrive,
                backgroundConnections = remember(remoteConnections, remoteStores) {
                    remoteConnections.map { connection ->
                        remoteStores.firstOrNull { it.id == connection.config.id }?.let { connection.copy(config = it) } ?: connection
                    }
                },
                onOpenRemoteStore = { config -> remote.openStore(config) },
                // ── 长按：动作面板（备用入口）──────────────────────────────────
                onEditRemoteStore = { config -> remote.showActions(config) },
                // ── 右滑「编辑」：**直接**打开编辑表单（0.1.23 用户第 ③ 条后半句）──
                //
                // 用户原话：*「向右滑动点击编辑图标后**直接弹出编辑网络存储**，去掉中间页」*。
                //
                // ## 之前那个"中间页"是什么
                //
                // 不是协议选择页、也不是详情页 —— 是**长按用的那个动作面板**
                // （`RemoteStoreActionsSheet`：「连接并打开 / 编辑 / 删除这条网络存储」）。
                //
                // 根因不是侧栏写错了，而是**这里从来没接 `onEditRemoteStoreDirect`**：
                // `CuSidebar` 的那个参数默认值是 `onEditRemoteStore`（"行为退化到动作面板，
                // 总比点了没反应好"），于是右滑点「编辑」→ 落到默认值 → 弹出动作面板
                // → 用户还要在里面再点一次「编辑」。两次点击、一个多余的面板 = 用户说的
                // "中间页"。
                //
                // 现在显式接到 `remote.edit(config)`（`RemoteStoreController.edit`），
                // 它做三件事：清掉 `actionTarget`（保证面板不会同时挂着）、置
                // `editingIsNew = false`（编辑态：标题与动作条按"已保存项"渲染）、
                // 把 `credentialAnchor` 清空（`Rect.Zero` ⇒ 底部面板原地升起，
                // 不做行级形变）—— 最后这条正是"直接弹编辑界面"要的效果。
                onEditRemoteStoreDirect = { config -> remote.edit(config) },
                // ── 右滑「删除」：直接删（不弹动作面板）────────────────────────
                //
                // 0.1.23 用户第 ③ 条里"编辑弹窗去除删除项"之后，**这里是删除的唯一入口**，
                // 所以必须接上。用户 0.1.21 原话是「向右滑网络存储显示删除与编辑图标」，
                // 两者的分工是：右滑 = 快手径（删除 / 编辑），长按 = 动作面板（备用）。
                onDeleteRemoteStore = { config -> remote.delete(config) },
                // ── t9 第 ④ 步：把"打开阶段 / 失败原因 / 重试"三根线接到侧栏 ────────
                //
                // ## 为什么必须接（P0：用户"点了完全没反应"）
                //
                // `acceptance-engineer` 用真延迟场景（服务端 sleep 4s）实测：
                // **点击后 4 秒内侧栏零帧变化**。根因不是指示器写错，而是
                // `RemoteStoreController.phaseOf` → 组件的**参数链断了**：
                //
                // ```
                // phaseOf(id) ──✗──> CuSidebar ──✗──> SidebarNetworkGroup ──✗──> 行
                // ⇒ 行上的 phase 永远走默认 Idle ⇒ `phase.loading` 恒假 ⇒ 指示器永不渲染
                // ```
                //
                // ## 为什么这三个参数**没有默认值**（`visual-engineer` 刻意不留）
                //
                // 若给 `= { CuRemoteOpenPhase.Idle }`：漏传时**编译照过、界面照常**，
                // 而指示器永远不出现 —— 表现与"这个功能没做"完全一样。
                // 本轮已有同族事故：`mountTypes = { null }` 的默认值静默关掉了
                // 防自身判据，导致 P0 数据丢失。
                //
                // **⇒ 不给默认值 = 漏传变编译错误，由编译器守。**
                // 而这三个参数此刻正是"必须传"的形态（我这次编译失败就是证据）。
                //
                // ## 三根线的来源（全部来自 `RemoteStoreController`，不另造状态）
                //
                // | 参数 | 来源 | 语义 |
                // |---|---|---|
                // | `openPhaseOf` | `remote.phaseOf(id)` → `toCuRemoteOpenPhase()` | `null` = 不在打开流程里 = 空闲 |
                // | `openFailureOf` | `remote.failureOf(id) ?: ""` | 空串 = 没有失败 |
                // | `onRetryRemote` | `remote.retryOpen()` | **无参**：重试"当前失败的那一条" |
                //
                // ⚠️ `toCuRemoteOpenPhase()` 是 `visual-engineer` 写的**唯一映射点**，
                // 这里**必须**调它、**不要**自己再写一遍 `when` ——
                // 两份判据 = 迟早漂移（本轮最高修复形态就是"把两份判据合成一份"）。
                onOpenBackgroundConnection = { config -> remote.openStore(config) },
                onDisconnectRemoteStore = { config -> remote.disconnect(config) },
                onPickProtocol = { protocol, optionRect -> remote.pickProtocol(protocol, optionRect) },
                onOpenSettings = {
                    // ── 1.5.0（用户第 ⑤ 条）+ 0.1.24 t3（用户第 ① 条）：侧栏**不收起** ──
                    //
                    // 用户 1.5.0 原话：「从设置页返回回到的不是**侧边栏展开时**而是主界面，修复」；
                    // 用户 0.1.24 原话：「**不要在进入动画前或动画底下看见侧栏自行收起**」。
                    //
                    // ## 改前（1.5.0~0.1.23）：先上报、**再**关抽屉
                    //
                    // ```kotlin
                    // onOpenSettings()          // 导航层记下"从侧栏进来的"
                    // setSidebarOpen(false)     // ← 这一行就是用户看见的「侧栏自行收起」
                    // ```
                    //
                    // 那一刻 `CuSidebar` 的两条 `AnimatedVisibility(visible = show)` 开始播
                    // **退出转场**（面板 `slideOutHorizontally(Motion.sidebarSlide())` + 遮罩
                    // `fadeOut(scrimExit)`），而同一个 `AnimatedContent` 里新页正从 `+1.0w`
                    // 推进来。`AnimatedContent` 的退出页只往左退 `0.25w`，**它整块还露在
                    // 新页左边**，于是那 300ms 的"抽屉自己缩回屏幕外"是**看得见的**。
                    //
                    // 实测（10× 慢放 + 逐帧读 `AnimatedVisibility` 的面板右沿 x，见
                    // `docs/T3-NAV-SIDEBAR.md` §2）：
                    //
                    // ```
                    // 面板右沿: 842(全开) → 416 → 165 → 49 → 12 → 2(缩没)   ← 自己收起了 ❌
                    // 同期新页左沿: 928 → 656 → 440 → 360 → 320(到位)        ← 覆盖层推进来
                    // ```
                    //
                    // 两者的**时序重叠**正是用户说的"在动画底下看见侧栏自行收起"。
                    //
                    // ## 改后：**一个字节都不改侧栏的展开态**
                    //
                    // 侧栏的展开态在 `AppNavHost` 里（`sidebarOpen`，1.5.0 提上去的），
                    // 这里**不再关它**。于是：
                    //
                    // | 时刻 | 侧栏 | 观感 |
                    // |---|---|---|
                    // | 点齿轮那一帧 | 仍是全开 | 无任何转场启动 ✅ |
                    // | 设置页推入期间 | 随旧页做**整页**的 0.25w 视差（这是页面转场，不是抽屉收起） | 设置页**盖住**它 ✅ |
                    // | 返回时 | 一直是全开的 | 「侧栏本来就那儿」✅ |
                    //
                    // ## 为什么这不会让"返回后侧栏是关的"复现（1.5.0 那条）
                    //
                    // 返回时的展开态由 `AppNavHost.restoreSidebarAfterSettings()` 决定，
                    // 它读的是 `sidebarWasOpen`……而这里**不再把它写成 false**，两条口径
                    // 因此仍然一致：
                    //
                    // - `sidebarWasOpen = sidebarOpen`（= `true`）照旧在 `onOpenSettings` 里记；
                    // - 返回时 `restoreSidebarAfterSettings()` 把 `sidebarOpen` 写成 `true`
                    //   —— 与改前的**结果**逐位相同，只是不再经过"先关后开"那一趟。
                    //
                    // 反过来说：若这里继续 `setSidebarOpen(false)`，导航层就得在返回时
                    // **再把它打开一次**；而 `AnimatedVisibility` 在**首次组合**时
                    // `show` 已是 `true` 虽然不播进场（`updateTransition` 的初值即目标态），
                    // 用户仍会在推入阶段看到那次收起 —— 这就是本轮要删掉的东西。
                    //
                    // 「返回后看不到侧栏」的真正防线没有一处依赖这一行：`sidebarWasOpen`
                    // 的写入与恢复顺序由 `SettingsGrantWiringGuardTest` 钉着，本行删除后
                    // 那两条断言仍然成立（它们断言的是**导航层**的写法，不是这里）。
                    onOpenSettings()
                },
                // 三根线（见上方长注释）：阶段 / 失败原因 / 重试
                openPhaseOf = { id -> remote.phaseOf(id).toCuRemoteOpenPhase() },
                openFailureOf = { id -> remote.failureOf(id) ?: "" },
                // ⚠️ `retryOpen()` **无参**（它重试 `openState.Failed` 里存的那条配置），
                // 不是 `retryOpen(config)`。签名已 `grep` 确认：`RemoteStoreHost.kt:573`。
                onRetryRemote = { remote.retryOpen() },
            )

        }
            // Record the file page and drawer together. Keep sheets, dialogs and scrims out of that layer.
            CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides sidebarDialogs) {
                RemoteStoreHostInBox(remote)
                // Scaffold tracks pointer input. An empty host above the file page would consume its taps.
                if (temporaryConnect.phase != null) {
                    Scaffold(containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0)) {
                        com.cufiles.ui.remote.TemporaryConnectDialog(
                            controller = temporaryConnect,
                            onDismiss = { temporaryConnect.cancel() },
                        )
                    }
                }
            }

            // 0.1.67：长按顶栏笔图标复制路径的专属小提示（蓝底白字、圆角、小尺寸，
            // 在笔图标附近随机位置显示）。Popup 独立于页面布局，盖在侧栏与浮层之上。
            CuCopyPathHintHost(state = copyPathHintState)
            TreeStorageHost(trees, treeUi, state, messageSink, sidebarDialogs, onPreviewHtml) { setSidebarOpen(false) }
        }
    }
    }
}

/**
 * 「长按 500ms」与「移动超阈值」**谁先到**的三态结果（0.1.31 t50）。
 *
 * ## 为什么不用 `null` 承载"提前结束"
 *
 * `withTimeoutOrNull { … }` 的 `null` 只该表示**超时**（= 按住不动满 500ms）。
 * 若 block 在"抬手"时也 `return null`，两者就分不开 ——
 * 而它们的行为**相反**：超时 ⇒ 弹面板；抬手 ⇒ 什么都不做（普通点击）。
 *
 * ⇒ 用密封三态，让 `null` **只**表示超时，语义不会串。
 */
private sealed interface Early {
    /** 手指在 500ms 内移动超过 slop ⇒ **直接进拖放**（面板永不弹）。 */
    data class Moved(val change: androidx.compose.ui.input.pointer.PointerInputChange) : Early

    /** 500ms 内**正常抬手** ⇒ 普通点击（打开文件 / 进目录）。 */
    data object Up : Early

    /**
     * 指针**消失**（没有 UP，只有 change 不见）。
     *
     * 与 [Up] 行为相同（都不 arm），但**必须分开** —— 它可能是异常路径
     * （Activity 被遮挡、窗口失焦），日志要能区分，否则"长按偶尔失灵"查不出来。
     */
    data object Gone : Early
}

@Composable
private fun DualPaneBody(
    state: BrowserState,
    modifier: Modifier = Modifier,
    directorySizes: DirectorySizeCache = DirectorySizeCache.shared,
    /**
     * 长按条目 → 文件操作悬窗（0.1.24 t5）。默认 `null` = 不接
     * （`@Preview` / 单测 / 其它宿主不必为了长按而拼一个状态对象）。
     */
    onEntryLongPress: ((Slot, com.cufiles.data.FileEntry, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    /** 0.1.83：多选栏任意位置长按 → 多选操作面板（复制/移动/删除）。 */
    onSelectionLongPress: ((Slot, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    /** 拖放会话（t14 ②）。`null` = 未接拖放（长按走旧路径直接弹菜单）。 */
    /**
     * 两栏上报的**文件区窗口矩形**（拖放判据 4 需要"另一栏在哪"）。
     *
     * `null` = 不接拖放（既有 `@Preview` / 单测不用造这个 map）。
     */
    dropFileAreas: MutableMap<Slot, androidx.compose.ui.geometry.Rect>? = null,
    /**
     * 拖放抬手后的分派（0.1.27 t20）。
     *
     * `hostOriginInWindow` 用于把**松手点从 host 局部坐标转成窗口坐标** ——
     * 用户明确要求「定位窗口级 Popup 时才转换**一次**」。
     */
    onDragRelease: (
        result: ReleaseResult,
        host: CrossPaneDragHost,
        hostOriginInWindow: androidx.compose.ui.geometry.Offset,
    ) -> Unit = { _, _, _ -> },
    /**
     * 向上报告 host 的窗口原点（0.1.27 t20）。
     *
     * `BrowserScreen` 的松手面板要把锚点从 host 局部坐标转成窗口坐标
     * （用户要求：「定位窗口级 Popup 时才转换**一次**」）。
     *
     * ## ⚠️ **没有默认值**（`DefaultCallbackGuardTest` 的判据）
     *
     * 它是**业务宿主**回调，不是纯展示组件：
     * 漏传 ⇒ 松手面板锚点恒为窗口原点 ⇒ **面板固定弹在屏幕左上角**（而外面看像"定位坏了"）。
     *
     * ⇒ 删掉 `= {}`，让编译器强制每个调用点接线。
     */
    onHostOriginChanged: (androidx.compose.ui.geometry.Offset) -> Unit,
    // 0.1.71：原地重命名（两栏共用的会话，由 BrowserScreen 持有）。
    inlineRename: InlineRenameTarget? = null,
    inlineRenameState: androidx.compose.foundation.text.input.TextFieldState? = null,
    onInlineRenameCommit: (() -> Unit)? = null,
    onInlineRenameBounds: ((Rect?) -> Unit)? = null,
) {
    // ── 0.1.27 t20：跨栏拖放的**唯一手势所有者**（包住左右两栏的稳定 Box）───
    //
    // ## 为什么必须在这一层
    //
    // 用户原话：「副本**跟手跨过中缝进入另一栏**」+「**一个手势所有者**」——
    // ⇒ 副本若画在某栏的 `LazyColumn` 内，一出栏就被 `clip` 掉（用户明确禁止）；
    // ⇒ 手势若分属两栏，中缝与跨栏移动就断（那正是上轮串线的根）。
    //
    // ## 坐标系
    //
    // 本 Box 的**局部像素**就是 host 坐标系。行的边界由两栏上报时**减去本 Box 的窗口原点**。
    // 只有定窗口级 Popup（松手面板）时才转换一次到窗口坐标。
    val dragHost = remember { CrossPaneDragHost() }
    val hostOriginInWindow = remember { androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }

    /**
     * 触感反馈（0.1.35 t63）——用户要求「记得加触感反馈」。
     *
     * ## 为什么必须在 `Box` **之前**取
     *
     * `LocalHapticFeedback` 是 `@Composable` 的读取，而 `pointerInput { }` 的 lambda
     * **不是组合环境**（它是协程体）⇒ 里面读不到 CompositionLocal。
     * ⇒ 在组合期取出来，协程里用这个已捕获的引用。
     *
     * ## 为什么走 Compose 的 `LocalHapticFeedback` 而不是 `Vibrator`
     *
     * ① 系统/厂商会把它映射到合适的触感通道（不同 ROM 的手感差异由系统负责）；
     * ② 用户可以在系统设置里整体关掉触感 —— 自己 `Vibrator` 会绕过这个意愿；
     * ③ 本工程已有先例（`GlassMenu.kt` 用 `ContextClick`、`CuIconAction.kt` 用 `LongPress`）。
     */
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current

    // ── 0.1.42 t2：手指锚点方块的边长（px）——**与 `haptics` 同一个理由**──────
    //
    // 用它的是 `pointerInput { }` 里的协程体，而那里**不是组合环境**
    // （`@Composable` 不能在 `try/catch` 或协程体里调用 —— 编译器直接报
    //  `ILLEGAL_TRY_CATCH_AROUND_COMPOSABLE`）。⇒ 在组合期取出来，协程里用捕获值。
    //
    // ⚠️ 令牌与松手面板 `CuDropActionMenu.startRect` **同源**
    //   （`CuContextMenuMetrics.StartHeight` = 44dp；用户说那个动画没问题 ⇒ 照它做）。
    val fingerAnchorSidePx = com.cufiles.ui.components.rememberFingerAnchorSidePx()

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                val r = coords.boundsInWindow()
                val o = androidx.compose.ui.geometry.Offset(r.left, r.top)
                if (hostOriginInWindow.value != o) {
                    hostOriginInWindow.value = o
                    onHostOriginChanged(o)
                }
            }
            // ⚠️ **key 不能是不断变化的拖动态**（用户明确要求）：
            // 若写成 `pointerInput(dragHost.state)`，每次移动都会重建协程 ⇒ 刚建立的手势被取消。
            // ⇒ 只用**稳定**的 key（dragHost 对象 + host 原点）。
            .pointerInput(dragHost, hostOriginInWindow.value) {
                val slop = viewConfiguration.touchSlop
                // ⚠️ 0.1.28 t48：这里原来还有一个「500 毫秒长按阈值」的本地常量 ——
                // 改造用官方计时器（0.1.28 用 `awaitLongPressOrCancellation`，
                // 0.1.31 t50 换成 scope 版 `withTimeoutOrNull`）之后，那个常量**零引用**，
                // 是纯残渣，已删。
                // （保留这条注释是为了让下一个人知道"长按阈值不在这里"，
                //   免得他又加一个本地常量、再手写一遍计时判定 —— 那正是 t43 修的 bug。）
                // ⭐ 副本的**实际像素尺寸**（density-aware）。
                //
                // ⚠️ 不能用 `const 360f` 之类的臆测值 —— 那是 dp，不是像素。
                // 用户要求「`grabPx` 按**实际预览尺寸**计算，防止从宽文件行按下、
                // 切到窄预览后副本跳到手指外」。
                val previewSizePx = androidx.compose.ui.geometry.Size(
                    width = com.cufiles.ui.components.DragTileMetrics.MaxWidth.toPx(),
                    height = com.cufiles.ui.components.DragTileMetrics.Height.toPx(),
                )
                // ⭐ 0.1.32 t57：**外层循环** —— 每次"提前结束本轮手势"后重新进入 scope，
                //    而不是让整个 `pointerInput` 协程死掉。
                //
                // ## 修的缺陷（用户原话）
                //
                // > 「长按弹出面板点空白关闭后再怎么长按或拖动都无反应」
                //
                // ## 根因（不是标志残留，是协程被终止）
                //
                // ```
                // awaitPointerEventScope 是 pointerInput lambda 的**全部内容**
                // 而 500ms 超时分支里有 `return@awaitPointerEventScope`（见下）
                // ⇒ 它退出的是**整个 scope**，不是"这一轮 while"
                // ⇒ 而 `while (true)` 在 scope 里面 ⇒ 一起退出
                // ⇒ **整个 pointerInput 协程结束**
                // ⇒ Compose 不会自动重启它（key `dragHost` / `hostOriginInWindow` 没变）
                // ⇒ 之后所有手势都收不到 ⇒ 长按、拖动全部无反应
                // ```
                //
                // ## 为什么加一层 while 就够了
                //
                // `return@awaitPointerEventScope` 的语义变成「结束**本轮** scope」，
                // 外层 while 立刻重新进入 ⇒ 又能收下一次 DOWN。
                // ⇒ **不改变任何事件处理逻辑** ⇒ 不会重新引入"面板刚弹就被 UP 关掉"
                //   （那是 t50 用 `return` 规避的，改 `continue` 会重新引入）
                //
                // ## 两个代价（都已确认可接受）
                //
                // ① `withTimeoutOrNull` 的计时会重置 —— **这是对的**（每次进入都是新手势）
                // ② 协程取消时 `awaitPointerEventScope` 抛 CancellationException
                //    ⇒ 外层 while 一起被取消 ⇒ 不会泄漏
                while (true) {
                    awaitPointerEventScope {
                        while (true) {
                            // 等一次按下（Final 遍：不抢子节点 —— 与"激活栏"那条 Initial 不冲突）
                            val downEvent = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Final)
                            val down = downEvent.changes.firstOrNull {
                                it.changedToDownIgnoreConsumed()
                            } ?: continue
                            // host 局部坐标：Final 遍的 position 已经是本节点局部坐标 ⇒ 直接用。
                            val downPx = down.position
                            // ⭐ 0.1.31 t54 / 0.1.32 t57：新一次手势开始 ⇒ 清掉上一次的"长按接管"标志。
                            //
                            // ## ⚠️ 必须在 `hitTest` **之前**（t57 修正）
                            //
                            // 改前它在 `hitTest` 之后 ⇒ 若 `hitTest` 返回 null（`continue`），
                            // `beginGesture()` 永远不执行 ⇒ 标志可能永久残留。
                            // 而移到前面是**语义正确**的：无论这次 DOWN 有没有命中某一行，
                            // 它都是一次新手势的开始 ⇒ 上一次的接管标志必须清。
                            // （没命中的手势本来就该当普通点击，更不该被旧标志吞掉。）
                            dragHost.beginGesture()
                            // 0.1.83：多选栏内任意位置长按都作用于整组选中项（不改另一栏）。
                            val selectionPane = dragHost.paneAt(downPx)
                            val selectionEntries = selectionPane?.let { paneSlot ->
                                val pane = state.pane(paneSlot)
                                if (pane.hasSelection) pane.selectedEntries() else emptyList()
                            }.orEmpty()
                            val selectionGesture = selectionEntries.isNotEmpty()
                            val hit = if (selectionGesture) {
                                CrossPaneDragHost.RowRegistration(
                                    paneId = selectionPane!!,
                                    entryId = "\u0000selection",
                                    entry = selectionEntries.first(),
                                    // 合成行供拖放状态机计算抓取点。堆叠卡片另按实测尺寸跟手定位。
                                    boundsInHost = Rect(
                                        left = downPx.x - previewSizePx.width / 2f,
                                        top = downPx.y - previewSizePx.height / 2f,
                                        right = downPx.x + previewSizePx.width / 2f,
                                        bottom = downPx.y + previewSizePx.height / 2f,
                                    ),
                                )
                            } else {
                                dragHost.hitTest(downPx) ?: continue
                            }
                            val pointerId = down.id

                            var armed = false
                            var consumed = false
                            try {
                                // ⭐ 0.1.28 修复「长按完全无反应」：
                                //
                                // ## 改前为什么坏
                                // 手写成 `while (true) { awaitPointerEvent(); if (now - down >= 500) arm() }`。
                                // 而 **`awaitPointerEvent` 只在有新事件时才返回** —— 手指按住不动时
                                // 没有任何事件 ⇒ 循环阻塞在那一行 ⇒ 时间判定**永远不执行** ⇒ `arm()` 永不调用。
                                //
                                // ⚠️ 这个 bug 在 adb 上测不出来：`input swipe x y x y 900` 会持续产生
                                //    MOVE 事件让循环转起来，所以"看起来能用"；**真实手指按住不动则完全无反应**。
                                //
                                // ## 0.1.31 t50：改成「**移动超阈值** 与 **500ms 到点** 二者取先」
                                //
                                // 用户新要求：「长按一会就自己弹出悬浮面板，而不是等用户松手」。
                                // 而 `awaitLongPressOrCancellation` **移动超阈值时返回 null** ——
                                // 那样"按住直接移"就永远拖不了。所以必须自己判"谁先到"。
                                //
                                // ## 为什么用 `withTimeoutOrNull` 而不是手写计时
                                //
                                // 0.1.28 的真 bug 就是手写 `while(true){ awaitPointerEvent(); if(now-down>=500) arm() }` ——
                                // `awaitPointerEvent` **只在有新事件时返回**，手指按住不动时循环阻塞
                                // ⇒ 时间判定永不执行 ⇒ 长按完全无反应。
                                //
                                // ⚠️ 而 `AwaitPointerEventScope` 带 `@RestrictsSuspension`：
                                //    **不能**用 `kotlinx.coroutines.withTimeoutOrNull`，
                                //    必须用 scope 自己的成员版（javap 已确认它在接口上）。
                                //
                                // ## 三态而不是 null
                                //
                                // `withTimeoutOrNull` 返回 `null` 只表示"超时"，但 block 里也可能
                                // `return null` —— 那会把「抬手」误判成「按住满 LongPressMillis」⇒ 误进可拖态。
                                // ⇒ 用密封三态承载语义，`null` **只**表示超时。
                                val early: Early? = withTimeoutOrNull(CrossPaneDragHost.LongPressMillis) {
                                    while (true) {
                                        val ev = awaitPointerEvent(
                                            androidx.compose.ui.input.pointer.PointerEventPass.Final,
                                        )
                                        val c = ev.changes.firstOrNull { it.id == pointerId }
                                            ?: return@withTimeoutOrNull Early.Gone
                                        if (!c.pressed) return@withTimeoutOrNull Early.Up
                                        val dx = c.position.x - downPx.x
                                        val dy = c.position.y - downPx.y
                                        if (dx * dx + dy * dy > slop * slop) {
                                            return@withTimeoutOrNull Early.Moved(c)
                                        }
                                    }
                                    // 不可达：上面 `while(true)` 只在 return 时退出。
                                    // ⚠️ 不用 `@Suppress("UNREACHABLE_CODE") null` —— 那会掩盖
                                    // "编译器认为不可达"这个信号；若将来循环被改成有条件退出，
                                    // 那个 null 会变成**真返回**而被当成"超时" ⇒ 误弹面板。
                                    @Suppress("UNREACHABLE_CODE")
                                    throw IllegalStateException("long-press loop must return via Early")
                                }

                                when (early) {
                                    // ① [CrossPaneDragHost.LongPressMillis]（= 300ms，0.1.37）
                                    //    到点、手指没动 ⇒ **进入可拖态**（arm），
                                    //    **不弹面板**，继续等到 [CrossPaneDragHost.MenuHoldMillis]。
                                    //
                                    // ## 0.1.35 t63 双阈值（用户裁决）；0.1.37 t2 两个值都下调
                                    //
                                    // > 「面板要求**更长的按住时间**，与**长按拖动不冲突**」（0.1.35）
                                    // > 「长按拖动的长按时间**减小一些**，只长按**一小会**就能拖动，
                                    // >   能拖动的时候**不要自己浮出来**，必须**拖出来才浮出来**，
                                    // >   长按弹出面板时间也**缩小点**」（0.1.37 t2）
                                    //
                                    // ```text
                                    // 按住 300ms           ⇒ arm（可拖态，**副本还不浮出**，触感 LongPress）—— 仍可拖
                                    // 按住 600ms 且未移动  ⇒ 弹面板（触感 ContextClick）
                                    // ```
                                    // ⇒ 早移动 ⇒ 拖动；一直不动 ⇒ 到 600ms 弹面板。两者不冲突。
                                    // ⇒ 600 = 2 × 300（0.1.35 的 900/500 同样是 2 倍）⇒ 区分度不变，整体变快。
                                    //
                                    // ## 🔴 0.1.37 t2：arm 之后**屏幕上什么副本都没有**（用户裁决变更）
                                    //
                                    // 用户原话：「能拖动的时候**不要自己浮出来**，必须**拖出来才浮出来**」。
                                    //
                                    // ```
                                    // 0.1.27~0.1.36：arm ⇒ state=Armed ⇒ DragPreviewOverlay 读 Armed ⇒ **副本当场浮出**
                                    // 0.1.37 起    ：arm ⇒ state=Armed ⇒ DragPreviewOverlay 读 showsPreview(仅 Dragging)
                                    //                ⇒ **不浮出**；越过 slop 转 Dragging 的那一帧才浮出、且已跟手
                                    // ```
                                    // ⚠️ 这不是"漏画副本" —— 详见 `CrossPaneDragHost.DragState.Armed` 的 KDoc
                                    //    （那里写清了「0.1.27 那句『不能只记 ID 而不画』已被本轮推翻，不是回归」）。
                                    // ⚠️ arm 仍然**必须**当场置态：`Armed` 还承载「UP 不当点击 / 源行标识 /
                                    //    滚动锁（判据⑤）」三条当帧职责。
                                    //
                                    // ## 为什么这里**不再**立刻弹面板
                                    //
                                    // 改前（0.1.31）300~500ms 就弹。而用户要"长按一小会就能拖"
                                    // ⇒ 第一段必须留给**拖动**，否则一按住就被面板截走，永远拖不了。
                                    //
                                    // ## 为什么第二段能收到事件（不被面板截走）
                                    //
                                    // 这 300ms 内**面板还没弹** ⇒ 树里没有 consumer
                                    // ⇒ 事件照常到达 host（Final pass）⇒ 可正常判 Moved / Up。
                                    //
                                    // ## ⚠️ 弹面板之后**仍然** `return@awaitPointerEventScope`
                                    //
                                    // 面板是 GlassTransformPopup（字节码实证：Initial pass 就 consume），
                                    // 它弹出后继续等会收到被它吞过的伪事件 ⇒ 那条 0.1.31 的方案 A 不变。

                                    null -> {
                                        armed = if (selectionGesture) {
                                            dragHost.armSelection(
                                                pointerId, hit, downPx, downPx, previewSizePx,
                                                selectionEntries = selectionEntries,
                                            )
                                        } else {
                                            dragHost.arm(
                                                pointerId, hit, downPx, downPx, previewSizePx,
                                            )
                                        }
                                        if (armed) {
                                            down.consume()
                                            consumed = true
                                            // 触感①：进入可拖态 ⇒ "抓起来了"（系统标准长按反馈）。
                                            haptics.performHapticFeedback(
                                                androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
                                            )

                                            // ── 第二段：等满 MenuHoldMillis 看用户是"拖"还是"弹面板" ──
                                            //
                                            // 剩余时长 = 总阈值 - 已经过去的 [CrossPaneDragHost.LongPressMillis]
                                            // （0.1.37：600 - 300 = 300ms；0.1.35 是 900 - 500 = 400ms）。
                                            // ⚠️ 必须**减去**已过去的，否则总时长会变成 300+600 = 900ms
                                            //    （用户按住 0.6 秒也不弹面板，而且**不会报错**）。
                                            //    ⇒ 守门 `LongPressThenDragGuardTest` 钉的就是这个减法形态。
                                            val holdMore: Early? = withTimeoutOrNull(
                                                CrossPaneDragHost.MenuHoldMillis -
                                                    CrossPaneDragHost.LongPressMillis,
                                            ) {
                                                while (true) {
                                                    val ev2 = awaitPointerEvent(
                                                        androidx.compose.ui.input.pointer.PointerEventPass.Final,
                                                    )
                                                    val c2 = ev2.changes
                                                        .firstOrNull { it.id == pointerId }
                                                        ?: return@withTimeoutOrNull Early.Gone
                                                    if (!c2.pressed) return@withTimeoutOrNull Early.Up
                                                    val dx2 = c2.position.x - downPx.x
                                                    val dy2 = c2.position.y - downPx.y
                                                    if (dx2 * dx2 + dy2 * dy2 > slop * slop) {
                                                        return@withTimeoutOrNull Early.Moved(c2)
                                                    }
                                                }
                                                @Suppress("UNREACHABLE_CODE")
                                                throw IllegalStateException(
                                                    "menu-hold loop must return via Early",
                                                )
                                            }

                                            // 第二段里若移动 ⇒ **仍转拖动**（用户裁可：按住久一点再拖）。
                                            if (holdMore is Early.Moved) {
                                                dragHost.move(holdMore.change.position, slop)
                                                holdMore.change.consume()
                                                // 落到下面的 `while (true)` 继续跟手
                                            } else {
                                                // 到点未动 / 抬手 / 指针消失 ⇒ 弹面板
                                                dragHost.markMenuShown()
                                                val selectionAnchor = com.cufiles.ui.components.cuFingerAnchorRect(
                                                    fingerPx = androidx.compose.ui.geometry.Offset(
                                                        downPx.x + hostOriginInWindow.value.x,
                                                        downPx.y + hostOriginInWindow.value.y,
                                                    ),
                                                    side = fingerAnchorSidePx,
                                                )
                                                if (selectionGesture) {
                                                    onSelectionLongPress?.invoke(hit.paneId, selectionAnchor)
                                                } else {
                                                    onEntryLongPress?.invoke(hit.paneId, hit.entry, selectionAnchor)
                                                }
                                                // 触感②：面板弹出 ⇒ 比①轻一档，读作"展开/确认"。
                                                haptics.performHapticFeedback(
                                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick,
                                                )
                                                // 面板已弹 ⇒ 立刻结束本轮手势（理由见上）。
                                                return@awaitPointerEventScope
                                            }
                                        }
                                    }
                                    // ② 未满 [CrossPaneDragHost.LongPressMillis]（0.1.37 = 300ms）
                                    //    就移动超 slop ⇒ **放弃长按资格，把手势还给列表**
                                    //
                                    // ## 0.1.35 t63：这里是那一轮改动**唯一**的语义变化
                                    //
                                    // 改前：`arm()` + `move()` + `consume()` ⇒ **立刻进拖放**。
                                    // 于是「任何滑动都直接生效」—— 用户原话：
                                    // > 「文件/文件夹拖动有问题，任何滑动直接生效，
                                    // >  要求要**长按一小会**拖动才生效」
                                    //
                                    // 改后：**不 arm、不 move、不 consume**，直接 `continue`。
                                    //
                                    // ## 为什么"不 consume"是这条需求的技术核心
                                    //
                                    // host 的 `pointerInput` 挂在**两栏之外的 Box** 上，
                                    // 而 `LazyColumn` 在**子节点**里 ⇒ 子节点先收到事件。
                                    // 只要 host 不 consume，这次移动就**原样流到列表的 scrollable**
                                    // ⇒ 列表正常滚动（判据 ①）。
                                    // 一旦 consume（哪怕只一次），列表就会漏掉位移 ⇒ 滚动卡顿/不跟手。
                                    //
                                    // ## 为什么"不 arm"同样必须（0.1.37 t2 后理由更强了）
                                    //
                                    // `arm()` 会把 `state` 置为 `Armed` 并接通三条**当帧**职责
                                    // （手势接管 / 源行标识 / 滚动锁 isDragging）。若这里仍 arm 再放弃：
                                    // ```
                                    // ① 源行会**先变暗一帧**再恢复 ⇒ 用户看到闪一下
                                    // ② 滚动锁会在这一帧生效 ⇒ 本次滑动的滚动**被卡一下**
                                    // ⚠️ 而 0.1.36 及以前这里写的是「副本会闪一下」——
                                    //    0.1.37 起 arm **不画副本**（用户第 2 条），所以"闪"的形态
                                    //    从**副本闪**变成了**行楷闪 + 滚动顿**。结论不变：**不要 arm**。
                                    // ```
                                    // ⇒ 移动超 slop = **这次手势不是长按** ⇒ 从头到尾不该有拖动态。
                                    //
                                    // ## 与 0.1.31 的关系（不是回退，是用户改主意）
                                    //
                                    // 0.1.31 用户裁决：「拖放用『按住直接移』触发」⇒ 移动优先。
                                    // 0.1.35 用户要求相反：「要先长按一小会再拖」⇒ 长按优先。
                                    // ⇒ 以最新为准。`Early.Moved` 保留这个**名字与分支**
                                    // （守门与日志都按它判"移动先到"），只是后果从"进拖放"变成"让给列表"。
                                    is Early.Moved -> Unit
                                    // ③ 提前抬手 / 指针消失 ⇒ 普通点击，不 arm
                                    Early.Up, Early.Gone -> Unit
                                }
                                if (!armed) {
                                    // 长按没成立（抬手 / 指针消失）⇒ 本轮结束，不消费
                                    continue
                                }
                                while (true) {
                                    // 主指始终负责预览和落点。先于行点击处理副指，避免追加时打开文件。
                                    val ev = awaitPointerEvent(PointerEventPass.Initial)
                                    val c = ev.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!c.pressed && c.isConsumed) break
                                    for (other in ev.changes) {
                                        if (other.id == pointerId) continue
                                        if (c.pressed && !other.isConsumed && dragHost.handleAdditionalPointer(
                                                pointer = other.id,
                                                position = other.position,
                                                down = other.changedToDownIgnoreConsumed(),
                                                pressed = other.pressed,
                                                time = other.uptimeMillis,
                                                slop = slop,
                                                tapTimeout = viewConfiguration.longPressTimeoutMillis,
                                            )
                                        ) {
                                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick)
                                        }
                                        other.consume()
                                    }
                                    // ⚠️ 0.1.28 t48：这里原来是一个恒真条件壳 + 紧随其后的
                                    // 一条**不可达** break（`c.pressed == false` 时下面的 else 已 break，
                                    // `true` 时条件恒假）。两处都是长按改造后的残渣，已清掉。
                                    //
                                    // 本循环只有**两个出口**：抬手（走 release 分派）/ 指针消失。
                                    if (c.pressed) {
                                        dragHost.move(c.position, slop)
                                        c.consume()
                                    } else {
                                        // 抬手：由 host 决定做什么（原地 ⇒ 普通菜单；异栏 ⇒ 松手面板）
                                        dragHost.move(c.position, slop)
                                        c.consume()
                                        onDragRelease(dragHost.release(), dragHost, hostOriginInWindow.value)
                                        break
                                    }
                                }
                            } finally {
                                // ⚠️ 用户原话：**finally 仅清理同 token 且还停在 Armed/Dragging 的状态**。
                                // `cancel()` 返回 Unit ⇒ **类型上**不可能在这里补开菜单。
                                dragHost.cancel()
                            }
                            @Suppress("UNUSED_EXPRESSION") Pair(armed, consumed)
                        }
                    }
                }
            }
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
        BrowserPane(
            slot = Slot.LEFT,
            state = state,
            onRefresh = { state.refreshPane(Slot.LEFT) },
            modifier = Modifier.weight(1f),
            directorySizes = directorySizes,
            // 长按条目 → 文件操作悬窗（0.1.24 t5）。
            onEntryLongPress = onEntryLongPress,
            dropFileAreas = dropFileAreas,
            dragHost = dragHost,
            hostOriginInWindow = hostOriginInWindow.value,
            // 0.1.35 t63：拖动期间**两栏都不滚**（用户：「拖动后文件区域不要跟随上下滑动」）。
            // ⚠️ 两栏都传，不只是源栏 —— 手指跨过中缝后目标栏若还能滚，
            //    目标行同样会从手指下面滑走（用户复现的就是"另一侧"）。
            scrollEnabled = !dragHost.isDragging,
            inlineRename = inlineRename,
            inlineRenameState = inlineRenameState,
            onInlineRenameCommit = onInlineRenameCommit,
            onInlineRenameBounds = onInlineRenameBounds,
        )
        BrowserPane(
            slot = Slot.RIGHT,
            state = state,
            onRefresh = { state.refreshPane(Slot.RIGHT) },
            modifier = Modifier.weight(1f),
            directorySizes = directorySizes,
            // 长按条目 → 文件操作悬窗（0.1.24 t5）。
            onEntryLongPress = onEntryLongPress,
            dropFileAreas = dropFileAreas,
            dragHost = dragHost,
            hostOriginInWindow = hostOriginInWindow.value,
            // 0.1.35 t63：拖动期间**两栏都不滚**（用户：「拖动后文件区域不要跟随上下滑动」）。
            // ⚠️ 两栏都传，不只是源栏 —— 手指跨过中缝后目标栏若还能滚，
            //    目标行同样会从手指下面滑走（用户复现的就是"另一侧"）。
            scrollEnabled = !dragHost.isDragging,
            inlineRename = inlineRename,
            inlineRenameState = inlineRenameState,
            onInlineRenameCommit = onInlineRenameCommit,
            onInlineRenameBounds = onInlineRenameBounds,
        )
        }
        // ── 副本层：**真正调 `CuDragPreview`**（auditor 发现它生产零调用点）──
        //
        // 用户判据 2：「手指移动，副本**跟手跨过中缝进入另一栏**」
        // 用户明确：不要复用带点击/长按处理的整行；不要放在某栏 LazyColumn 的裁剪区内。
        DragPreviewOverlay(host = dragHost)
    }
}

/**
 * 取消路径编辑：**先收键盘**，再让状态机回到面包屑模式（1.4.0 用户第 ⑤ 条）。
 *
 * ## 用户原话
 *
 * > 顶栏输入框时点击叉叉**立即关闭输入法**而不是等输入框关闭再关输入法
 *
 * ## 为什么"顺序"是这条需求的全部内容
 *
 * 旧实现只写 `machine.cancelEditing()`：状态一变，`AnimatedContent` 立刻把
 * `PathTextField` 换成面包屑 —— 输入框**从组合里消失**，焦点随之丢失，
 * 系统这时才去收输入法。两者之间隔着一次转场（`Motion.PathBarMorph`，240ms）
 * 加上一帧焦点清理，观感就是"叉都点完了键盘还杵在那儿慢慢缩回去"。
 *
 * 反过来的顺序（本函数）：**在同一帧里**先 `keyboardController.hide()`
 * 发出收起请求，再切状态。输入法退场与面包屑淡入因此并行开始，
 * 用户读到的是一次"点击即收键盘"。
 *
 * ## 为什么只 hide、不 `clearFocus()`
 *
 * `clearFocus()` 会把焦点丢给根节点，返回时焦点归属不确定（部分 ROM 会
 * 顺手把焦点给到第一个可聚焦控件，例如侧栏按钮，TalkBack 的朗读位置会跳）。
 * `hide()` 只要求输入法退场，焦点仍在那个即将被移除的输入框上，
 * 移除后自然回到无焦点状态 —— 这是系统文件管理器的做法。
 *
 * @param mode 当前路径栏模式；**必须**是调用方手里的实时值（不是状态机的旧值）。
 */
private fun cancelEditing(
    mode: PathBarMode,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?,
    machine: PathBarStateMachine,
    onMode: (PathBarMode) -> Unit,
) {
    // 1. 先收输入法（同一帧内发出请求）。
    keyboardController?.hide()
    // 2. 再切状态 —— 输入框离场、面包屑进场。
    if (mode == PathBarMode.EDITING) {
        machine.cancelEditing()
        onMode(machine.mode)
    }
}

/**
 * 提交路径栏输入。
 *
 * 词法层（[PathBarStateMachine]）只做规范化，**不校验目录是否存在**；目标不存在时
 * 列表会显示仓库层返回的错误态，用户可以直接改路径重试——这与桌面文件管理器一致。
 */

private fun submitPath(
    machine: PathBarStateMachine,
    raw: String,
    state: BrowserState,
    /**
     * D7：输入**看起来是本地路径**而当前栏在**远端**时的确认回调。
     *
     * **不传 = 走旧行为**（直接当远端处理）。生产路径**必须传**（下面那处传了）；
     * 默认 `null` 只服务既有单测 / `@Preview` 的构造。
     */
    onConfirmLocalSwitch: ((com.cufiles.core.PathSubmitOutcome.ConfirmLocalSwitch) -> Unit)? = null,
): Boolean {
    // ── D7（0.1.26 第二版）：**本地路径 + 远端栏 ⇒ 不猜，交用户确认** ──────────
    //
    // 走 `submitOutcome` 而不是 `machine.submit`：前者多一个 `ConfirmLocalSwitch` 态。
    // ⚠️ 而 `submitOutcome` **包住**了 `PathBreadcrumb.resolveInput` ——
    // 所以远端相对路径仍然带 `configId`（t8 的修复没被撤，见 `PathSubmitOutcomeTest` 的回归用例）。
    val outcome = PathBreadcrumb.submitOutcome(raw, state.current(state.activeSlot))
    if (outcome == null) {
        // 非法输入（只有空白等）：状态机保持 EDITING，让用户直接改。
        return false
    }
    if (outcome is com.cufiles.core.PathSubmitOutcome.ConfirmLocalSwitch) {
        // 不导航、不改 mode（输入框留在原地，用户确认或取消后再走）。
        onConfirmLocalSwitch?.invoke(outcome)
        return false
    }
    val target = (outcome as com.cufiles.core.PathSubmitOutcome.Navigate).location
    machine.submit(raw, state.current(state.activeSlot))   // 让状态机把 mode 切回 BREADCRUMB
    // 0.1.24 t3：把**用户输入的原文**一起传下去。`machine.submit` 内部已经
    // `Paths.normalize` 过（`/sdcard` 会变成 `/storage/emulated/0`），
    // 若只传 `target`，用户在路径栏敲 `/sdcard` 回车后看到的却是「内部存储」。
    // 逻辑路径必须在**规范化之前**取，所以这里把 `raw` 原样交给状态机的一层。
    state.navigateTo(state.activeSlot, target, logicalHint = raw)
    return true
}

/**
 * binder 到达后等待 `attachApplication` 完成的上限（用户反馈 ⑨）。
 *
 * 取 `ShizukuBinderBridge.ATTACH_WINDOW_MS` 本身：这次等待的语义就是「等 SDK 的
 * 那一趟同步往返返回」，没有理由比它自己的预算更长。实测该往返在毫秒级完成，
 * 2 秒是两个数量级的余量。
 *
 * 这个值只在「binder 事件已发生但授权仍判未知」时才被用到（见 `BrowserScreen`
 * 的兜底 `LaunchedEffect`），稳态零开销。
 */
private const val SHIZUKU_ATTACH_WAIT_MS: Long = 2_000L


/** 问一次 Shizuku 授权（带「这个结论是否明确」）。任何异常都折成「未知」，绝不抛。 */
private fun probeShizukuPermission(): com.cufiles.data.ShizukuPermissionDetail = try {
    com.cufiles.data.ShizukuShellTransport().permissionDetail()
} catch (e: Throwable) {
    com.cufiles.data.ShizukuPermissionDetail.unknown(e)
}

/**
 * 默认仓库：**混合读取架构** —— 原生 → Shizuku → Root 逐级降级。
 *
 * 装配交给 [com.cufiles.data.BrowserRepositoryFactory.build]，本函数只提供
 * 第一级的工厂（[NativeFileRepository]）与「仅使用 Root」的生效值。
 *
 * 三条通道的落点：
 * - 原生 → [NativeFileRepository]（`java.io.File` + 权限直查）—— **永远是第一级**；
 * - Shizuku / Root → [com.cufiles.data.ShellFileRepository]，
 *   每次 `list` / `create` 都真的经过那条特权 shell 执行。
 *
 * 只在 binder 代次变化时重建仓库。原生访问权限在读文件时获取，Shizuku 和 Root
 * 由混合仓库各自检查，不保留“当前选中权限”。
 *
 * @param shizukuEpoch binder 代次；每次到达 / 断开都会变（见 [rememberDefaultRepository] 的调用点）。
 */
@Composable
private fun rememberDefaultRepository(shizukuEpoch: Int = 0): FileRepository {
    val context = LocalContext.current.applicationContext
    // ── 1.5.0（用户第 ⑦ ⑩ 条）：两栏的仓库换成**混合读取 + 远程路由** ────
    //
    // 改动点只有一处：不再"直接把某个通道的仓库交给两栏"，而是交给
    // `BrowserRepositoryFactory.build(...)`，由它装配
    //
    // ```
    // HybridFileRepository（原生 → Shizuku → Root，逐级降级）
    //   └─ RemoteRouterRepository（本地路径走上面那条链；远程路径路由到网络存储）
    // ```
    //
    // ## 职责划分（1.6.1 起）
    //
    // 这里只提供**第一级**的工厂与「仅使用 Root」的生效值；**降级链怎么走**
    // 完全由 `BrowserRepositoryFactory.build` 决定。原生通道的重建键里有
    // `shizukuEpoch`（binder 代次），而 Shizuku / Root 两级由工厂内部惰性创建 ——
    // 两者职责不重叠：工厂不知道"binder 换代了要重建原生仓库"，
    // 而这里不需要知道"降级链怎么走"。
    //
    // ## 「仅使用 Root」必须是响应式的
    //
    // `rootOnly` 传的是**读值函数**（不是布尔），因此用户在设置页拨那个开关后，
    // 下一次读取就会走新口径 —— 不需要重建仓库对象（重建会清空两栏列表）。
    // 取的是 `AppSettings.rootOnlyMode` 的 `collectAsState()`，与设置页显示的
    // 是同一个 `resolveRootOnlyMode` 纯函数（见 `BrowserRepositoryFactory.resolveRootOnly`）。
    //
    // 这也是 `SettingsSubscriptionGuardTest` 要求的：UI 里读设置一律走订阅。
    val rootOnlySaved by AppSettings.rootOnlyMode.collectAsState()
    return remember(context, shizukuEpoch) {
        val livePermission = { NativePermissionProbe.read(context) }
        val nativeFactory: () -> FileRepository = {
            com.cufiles.data.BrowserRepositoryFactory.nativeRepository(
                sdkInt = AccessModes.sdkInt,
                livePermission = livePermission,
            )
        }
        com.cufiles.data.BrowserRepositoryFactory.build(
            nativeFactory = nativeFactory,
            sdkInt = AccessModes.sdkInt,
            // 「仅使用 Root」的生效值：**每次读取时**重新算（而不是构造时快照），
            // 于是拨开关立刻生效，且设备有没有 root 这件事也按实时判定。
            rootOnly = { com.cufiles.data.BrowserRepositoryFactory.resolveRootOnly(rootOnlySaved) },
        )
    }
}

// ═══════════════════════════════════════════════════════════════════════════
// 文件操作悬窗引出的三个弹窗（0.1.24 t3 补渲染）
//
// ## 为什么这三个必须存在（P0 缺陷记录）
//
// `fileMenuCallbacks` 把三个动作的"要弹什么"写进三个 `var`：
//
// ```
// onRename   -> renameTarget = entry
// onDeleteConfirm -> deleteTarget = entry; deleteTargetSlot = slot
// onProperties    -> propertiesTarget = entry
// ```
//
// 但**这三个变量原先只有写入点、没有读取点**（`grep` 实测：声明 3 处、写 4 处、读 0 处）。
// 于是用户点「重命名 / 删除 / 属性」= **设置了一个永远没人看的变量**：
//
// | 用户动作 | 改前实际结果 |
// |---|---|
// | 点「删除」 | **什么都没有发生**（没有确认框、也没有删除） |
// | 点「重命名」 | 什么都没有发生 |
// | 点「属性」 | 什么都没有发生 |
//
// ⚠️ **必须写清这一点的性质**：改前"删除"之所以没有误删，**不是因为安全，是因为没实现**。
// 用户明确要求「单独点击删除属于破坏性操作，需要确认」——那个确认**当时根本不存在**。
//
// ## 为什么放在本文件而不是 `BrowserOverlays.kt`
//
// `NewEntryDialog` 确实在 `BrowserOverlays.kt`，但那一层是**通用弹窗
// 组件**（不接业务回调）；这三个直接吃 `fileMenu.deleteConfirmed/rename`，
// 属于**本页的接线**。放在本文件也让"写变量"和"读变量"在同一屏可见 ——
// 正是这次缺陷的教训（写入点与读取点分居两个文件 = 没人发现读了 0 次）。
// ═══════════════════════════════════════════════════════════════════════════

// ─────────────────────────── 第 4 层守门的判据（纯函数）───────────────────
//
// ## 为什么这三个必须是**纯函数**，而不是在 Composable 里写 `if (target != null)`
//
// 用户点「删除」的链路有 4 层，前 3 层各有守门，**第 4 层原先完全没人守**：
//
// | 层 | 现状 |
// |---|---|
// | `disabledReason`：`Item` → `CuContextMenuItem` | `fileops-engineer` 的测试 |
// | `disabledReason`：`CuContextMenuItem` → 屏幕 | `visual-engineer` 的容器测试 |
// | 动作回调**被调到** | `FileContextMenuClickOrderTest` |
// | **回调设的状态被渲染** | ← **本轮补的就是这里** |
//
// 而第 4 层恰恰是"点了没反应"的最后一个空档：`deleteTarget` 在用户点删除后
// **确实变成了非 null**（前 3 层全绿），但**没有任何地方读它** ⇒ 确认框永远不出现。
//
// ## 关键设计：**渲染与测试共用同一个函数**
//
// 只测"状态非 null"是不够的 —— 那在改前也是"通过"的（变量确实被写了）。
// 必须让"测试断言的那个函数"**就是**"渲染用的那个函数"，中间不留空档：
//
// ```
// when (val dialog = deleteDialogState(deleteTarget, deleteTargetSlot)) {
//     is DeleteDialogState.Shown -> DeleteConfirmDialog(dialog.entry, dialog.slot, …)
//     is DeleteDialogState.Hidden -> Unit
// }
// ```
//
// ⚠️ 上面那段是**示意片段**（说明"渲染入口该长什么样"），**不是第二份实现** ——
// 真正的渲染入口在 `BrowserScreen` 的 overlay 那一层，且**只有一处**。
// （队长按"注释掉的旧实现"要求删掉它；我核对后确认它是 KDoc 示例，
// 删掉会让"为什么必须用判据"失去可读的对照，因此保留并加此标注。）
//
// ⇒ 若哪天有人把渲染改回 `if (deleteTarget != null)` 而忘了同步判据，
// `DialogRenderStateTest`（含反例测试）会红。

/** 删除确认框该不该显示（第 4 层判据；**渲染与测试共用**）。 */
internal sealed interface DeleteDialogState {
    data object Hidden : DeleteDialogState
    data class Shown(val entry: FileEntry, val slot: Slot) : DeleteDialogState
}

/**
 * 删除确认框的状态。
 *
 * @param target `fileMenuCallbacks.onDeleteConfirm` 写入的条目（`null` = 不显示）。
 * @param slot 发起删除的那一栏（决定确认框里说"将从左栏/右栏删除"）。
 */
internal fun deleteDialogState(target: FileEntry?, slot: Slot): DeleteDialogState =
    if (target == null) DeleteDialogState.Hidden else DeleteDialogState.Shown(target, slot)

/** 属性弹窗该不该显示（第 4 层判据；**渲染与测试共用**）。 */
internal sealed interface PropertiesDialogState {
    data object Hidden : PropertiesDialogState
    data class Shown(val entry: FileEntry) : PropertiesDialogState
}

/** 属性弹窗的状态。 */
internal fun propertiesDialogState(target: FileEntry?): PropertiesDialogState =
    if (target == null) PropertiesDialogState.Hidden else PropertiesDialogState.Shown(target)

/**
 * 删除确认框（用户要求：「单独点击删除属于破坏性操作，**需要确认**」）。
 *
 * ## 必须显示文件名
 *
 * 用户要确认的是"**我删的是哪一个**"。只写一句"确定删除吗"会让用户在
 * 列表里滑过几十行之后凭记忆做破坏性决定 —— 那是确认框的失败形态。
 *
 * ## 危险动作的视觉
 *
 * 确认按钮用 `colorScheme.error`（与 `CuContextMenu` 里 `item.destructive -> colors.error`
 * **同一个色**，见 `CuContextMenu.kt:603`），于是"菜单里的删除是红的、确认按钮也是红的"
 * 这条视觉线索连续。**`ui/` 不硬编码颜色** 也因此自动满足。
 *
 * ## 为什么确认后才调 `deleteConfirmed`
 *
 * `FileContextMenuHost.deleteConfirmed` 的 KDoc 第一句就是
 * 「删除（**调用方必须先确认**）」。本弹窗就是那个"必须先确认"。
 */
/**
 * D7 的确认框：**远端栏输入了本地路径**（0.1.26 第二版）。
 *
 * ## 用户看到什么
 *
 * ```
 * 你输入的是本地路径
 *   /storage/emulated/0/t16
 * 而「左栏」正在浏览网络存储。
 *   [ 在本栏打开本地目录 ]   [ 取消 ]
 * ```
 *
 * ## 为什么必须问，而不是猜
 *
 * 改前（D7）：远端栏里输入 `/sdcard/x` 被无条件解释成 `RemotePath`
 * ⇒ 报「远程路径不存在：/storage/emulated/0/x」⇒ **用户回不到本地**。
 *
 * 而反向"猜成是本地"也不行：`/srv/x` 在某些服务器上合法。
 *
 * ⇒ **不猜、也不拒绝**：把两种解释都摆出来，让用户点一次。
 * 这与用户那条「编码不要猜测」是同一个主张。
 *
 * ## 为什么"取消"是安全的默认
 *
 * 用户可能只是输错了一个远端路径。取消让他回到编辑态继续改 ——
 * 而不是被强行切成本地栏（那会丢掉他正在看的远端目录）。
 */
@Composable
private fun LocalSwitchConfirmDialog(
    confirm: com.cufiles.core.PathSubmitOutcome.ConfirmLocalSwitch?,
    show: Boolean,
    slotLabel: String,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (com.cufiles.core.PathSubmitOutcome.ConfirmLocalSwitch) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    CuGlassDialog(
        show = show && confirm != null,
        title = "打开本地目录？",
        summary = "你输入的路径看起来是本机的",
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        insideMargin = DpSize(24.dp, 20.dp),
        content = {
            val target = confirm ?: return@CuGlassDialog
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = target.localPath,
                    style = MiuixTheme.textStyles.body2,
                    color = colors.onSurface,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    // 说明**为什么**要问：当前栏在远端，而这个路径不属于那里。
                    text = "「" + slotLabel + "」正在浏览网络存储，这个路径不在其中",
                    style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Text(
                            text = "取消",
                            style = MiuixTheme.textStyles.button,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = { onConfirm(target) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Text(
                            text = "打开本地",
                            style = MiuixTheme.textStyles.button,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun DeleteConfirmDialog(
    target: FileEntry,
    selection: List<FileEntry>?,
    fileMenu: FileContextMenuState,
    show: Boolean,
    slot: Slot,
    slotLabel: String,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (Slot, FileEntry) -> Unit,
) {
    var id by remember(target, selection) { mutableStateOf<Long?>(null) }
    val running = id?.let { fileMenu.runningOperations[it] }
    val finished = fileMenu.finishedTransfer?.takeIf { it.operation.id == id }
    val operation = running ?: finished?.operation
    val snapshot = operation?.let {
        com.cufiles.ui.components.TransferDetailSnapshot(it, it.id in fileMenu.terminatingIds, finished)
    }
    fun dismiss() {
        if (id != null && id == fileMenu.detailFor) fileMenu.closeDetail()
        onDismiss()
    }
    LaunchedEffect(finished?.operation?.id) {
        if (finished != null) {
            delay(com.cufiles.ui.components.TransferDetailHoldMillis)
            dismiss()
        }
    }
    com.cufiles.ui.components.CuTransferDetailSurface(
        show = show, snapshot = snapshot, packing = null, state = fileMenu,
        onDismiss = ::dismiss,
        onDismissFinished = onDismissFinished,
        deleteContent = {
            DeleteBody(target, selection, slotLabel, snapshot, ::dismiss) {
                if (show && id == null) {
                    onConfirm(slot, target)
                    id = fileMenu.detailFor
                    fileMenu.inlineDeleteId = id
                }
            }
        },
    )
}

/**
 * 0.1.71：**更改文件扩展名确认弹窗**（原地重命名检测到扩展名变化时才出现）。
 *
 * 设计口径：
 * - 标题直接问「更改文件扩展名？」；摘要说明「扩展名改变后打开方式可能改变」；
 * - 中间用一张浅底卡片同时列「原名称 / 新名称」，再用两枚胶囊对照「原扩展名 → 新扩展名」，
 *   让用户一眼看清到底改的是哪一段，而不是只看一个长文件名；
 * - 风险说明用 `colors.error` 图标 + 中性说明文字：只改文件名、不转换文件内容；
 * - 操作为「取消」（中性）与「仍要更改」（品牌主按钮），与新建/删除弹窗同一套
 *   `CuDialog` + `ButtonDefaults`，全部取主题令牌，不写死色值。
 */
@Composable
private fun RenameExtensionConfirmDialog(
    pending: PendingExtensionRename?,
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
    onConfirm: (PendingExtensionRename) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    CuGlassDialog(
        show = show && pending != null,
        title = "更改文件扩展名？",
        summary = "扩展名改变后，文件的打开方式可能随之改变",
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        insideMargin = DpSize(24.dp, 20.dp),
        content = {
            val item = pending ?: return@CuGlassDialog
            Column(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.surfaceContainerHigh)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = "原名称",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                    Text(
                        text = item.target.entry.name,
                        style = MiuixTheme.textStyles.body1,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "新名称",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                    Text(
                        text = item.newName,
                        style = MiuixTheme.textStyles.body1,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ExtensionPill(
                        label = "原扩展名",
                        value = extensionLabel(item.oldExtension),
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "→",
                        style = MiuixTheme.textStyles.title4,
                        color = colors.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                    ExtensionPill(
                        label = "新扩展名",
                        value = extensionLabel(item.newExtension),
                        modifier = Modifier.weight(1f),
                        highlight = true,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    CuIcon(
                        symbol = CuSymbols.info,
                        contentDescription = null,
                        tint = colors.error,
                        size = 18.dp,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "只改文件名，不会转换文件内容；扩展名与实际格式不一致时，文件可能无法正常打开。",
                        style = MiuixTheme.textStyles.footnote1,
                        color = colors.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(),
                    ) {
                        Text(
                            text = "取消",
                            style = MiuixTheme.textStyles.button,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                    Button(
                        onClick = { onConfirm(item) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = "仍要更改",
                            style = MiuixTheme.textStyles.button,
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        },
    )
}

/** 扩展名对照胶囊：标签在上、扩展名在下；新扩展名用品牌色容器强调变化。 */
@Composable
private fun ExtensionPill(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    highlight: Boolean = false,
) {
    val colors = MiuixTheme.colorScheme
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (highlight) colors.primaryContainer.copy(alpha = 0.55f) else colors.surfaceContainerHigh,
            )
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
        )
        Text(
            text = value,
            style = MiuixTheme.textStyles.body1,
            color = if (highlight) colors.primary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 属性弹窗（**纯只读，无动作按钮**）。
 *
 * ## 为什么要显示符号链接状态
 *
 * `FileEntry` 自 0.1.24 起带 `isSymlink` / `linkTarget` / `linkBroken`
 * （由 `fileops-engineer` 在六协议上统一填）。一个"大小 0 B、名字却像目录"的条目，
 * 用户唯一的解释来源就是"它是软链、指向哪儿、是不是已失效" ——
 * 缺了这一项，属性页在最需要它的那类文件上恰好失效。
 *
 * ## 为什么不给任何按钮
 *
 * 属性是**查看**语义。放一个"复制路径"进去会让它变成第二个动作入口，
 * 与悬窗里的「复制路径」重复（那一条已有独立入口且带 Snackbar 回执）。
 */
@Composable
private fun PropertiesDialog(
    target: FileEntry?,
    selection: List<FileEntry>,
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    CuGlassDialog(
        show = show,
        title = "属性",
        summary = if (selection.size > 1) "已选 ${selection.size} 项" else target?.name,
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        insideMargin = DpSize(24.dp, 20.dp),
        content = {
            val entry = target ?: return@CuGlassDialog
            val ref = ArchivePaths.parse(entry.path)
            if (ref != null) {
                if (selection.size > 1) ArchiveSelectionRows(ref, selection, onDismiss)
                else ArchivePropertyRows(ref, entry, onDismiss)
                return@CuGlassDialog
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                // 只读行：`label` 在左、值在右（值与标签可能都很长，值单独一行更稳）。
                PropertyRow("路径", entry.path.ifEmpty { "（无）" })
                PropertyRow(
                    "类型",
                    when {
                        entry.isSymlink -> if (entry.isDirectory) "符号链接 · 目录" else "符号链接 · 文件"
                        entry.isDirectory -> "文件夹"
                        else -> entry.mimeType ?: "文件"
                    },
                )
                // 符号链接的三条：链接本身 / 指向 / 是否失效。
                // **只在 `isSymlink == true` 时显示**（`null` 的 linkTarget 表示"不是链接"，不是未知）。
                if (entry.isSymlink) {
                    PropertyRow("链接目标", entry.linkTarget ?: "（未知）")
                    PropertyRow(
                        label = "链接状态",
                        value = if (entry.linkBroken) "已失效（目标不存在）" else "有效",
                        valueColor = if (entry.linkBroken) colors.error else colors.onSurfaceVariantSummary,
                    )
                }
                if (entry.isDirectory) {
                    PropertyRow("子项数", entry.childCount?.toString() ?: "（未统计）")
                } else {
                    PropertyRow("大小", entry.displaySize().ifEmpty { "（未知）" })
                }
                PropertyRow("修改时间", formatTimestamp(entry.lastModified))
                PropertyRow(
                    "权限",
                    buildString {
                        append(if (entry.permissions.readable) "读" else "—")
                        append(" / ")
                        append(if (entry.permissions.writable) "写" else "—")
                        append(" / ")
                        append(if (entry.permissions.executable) "执行" else "—")
                    },
                )
                if (entry.hidden) PropertyRow("隐藏", "是")
                PropertyCloseButton(onDismiss)
            }
        },
    )
}

/** 属性页的一行：左标签 + 右值（值过长时换行，不省略 —— 属性页的作用就是看全）。 */
@Composable
private fun ArchiveSelectionRows(ref: ArchivePathRef, selection: List<FileEntry>, onDismiss: () -> Unit) {
    val totals by produceState<com.cufiles.data.ArchiveTreeStats?>(null, selection) {
        val paths = selection.mapNotNull { ArchivePaths.parse(it.path)?.innerPath }.toSet()
        value = withContext(Dispatchers.IO) { ArchiveReader().selectionStats(ref.archivePath, paths).getOrNull() }
    }
    Column(Modifier.fillMaxWidth()) {
        PropertyRow("包内目录", "/" + ref.innerPath.substringBeforeLast('/', ""))
        totals?.let {
            PropertyRow("原始大小", "${SizeText.formatSize(it.bytes)}（${it.bytes} 字节）")
            PropertyRow("包含", "${it.files} 个文件，${it.directories} 个文件夹")
        }
        PropertyRow("所在压缩包", ref.archivePath)
        PropertyRow("访问权限", "只读")
        PropertyCloseButton(onDismiss)
    }
}

@Composable
private fun ArchivePropertyRows(ref: ArchivePathRef, entry: FileEntry, onDismiss: () -> Unit) {
    val result by produceState<Result<ArchiveProperties>?>(null, ref) {
        value = withContext(Dispatchers.IO) { ArchiveReader().properties(ref.archivePath, ref.innerPath) }
    }
    val meta = result?.getOrNull()
    val node = meta?.entry
    fun bytes(n: Long) = if (n < 1024) "$n B" else "${SizeText.formatSize(n)}（$n 字节）"
    val height = with(androidx.compose.ui.platform.LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().heightIn(max = (height - 300.dp).coerceIn(100.dp, 500.dp)).verticalScroll(rememberScrollState())) {
            PropertyRow("包内路径", "/" + ref.innerPath)
            PropertyRow("类型", if (entry.isDirectory) "文件夹" else entry.mimeType ?: "文件")
            (meta?.originalBytes ?: entry.size.takeIf { it >= 0 && !entry.isDirectory })?.let { PropertyRow("原始大小", bytes(it)) }
            meta?.contents?.let { PropertyRow("包含", "${it.files} 个文件，${it.directories} 个文件夹") }
            node?.packedSize?.let { PropertyRow("压缩后大小", bytes(it)) }
            node?.method?.let { PropertyRow("压缩方法", it) }
            node?.crc32?.let { PropertyRow("CRC32", "%08X".format(it)) }
            node?.recordedTime?.let { PropertyRow("修改时间", formatTimestamp(it)) }
            node?.comment?.let { PropertyRow("备注", it) }
            if (entry.hidden) PropertyRow("隐藏", "是")
            if (meta != null) {
                PropertyRow("压缩包格式", meta.format)
                PropertyRow("压缩包大小", bytes(meta.archiveBytes))
                PropertyRow("加密状态", when {
                    !meta.encrypted -> "未加密"
                    node?.protectedEntry == true -> "文件已加密"
                    else -> "压缩包已加密"
                })
            }
            PropertyRow("所在压缩包", ref.archivePath)
            PropertyRow("访问权限", "只读")
            if (result == null) Text("正在读取属性…")
            if (result?.isFailure == true) Text("只能显示已读取的属性")
        }
        PropertyCloseButton(onDismiss)
    }
}

@Composable
internal fun PropertyCloseButton(onDismiss: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    Button(
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColorsPrimary(),
    ) {
        Text(
            text = "关闭",
            style = MiuixTheme.textStyles.button,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
internal fun PropertyRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color = MiuixTheme.colorScheme.onSurface,
) {
    val colors = MiuixTheme.colorScheme
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(
            text = label,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            style = MiuixTheme.textStyles.body1,
            color = valueColor,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 时间戳 → `yyyy-MM-dd HH:mm`（本地时区）。
 *
 * 与列表行里的时间文案同源（列表用 `FileRow` 的格式化）；这里**不复用**它是因为
 * 列表那一处是"相对 / 精简"口径（今天只显示时分），而属性页要的是**完整**时间。
 * 未知（`<= 0`）返回「未知」而不是 1970 —— 后者会被读成"这个文件 1969 年改过"。
 */
private fun formatTimestamp(epochMillis: Long): String {
    if (epochMillis <= 0L) return "未知"
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
    return fmt.format(java.util.Date(epochMillis))
}

/** 0.1.83：多选底栏右 2「手势说明」弹窗（文字说明多选/拖动/按钮语义）。 */
@Composable
private fun SelectionHelpDialog(
    show: Boolean,
    onDismiss: () -> Unit,
    onDismissFinished: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val tips = listOf(
        "向右滑动一个图标的宽度即可选中，松手前滑回可撤销本次选择。",
        "连续右滑两项可选中整个区间。点按可切换选中状态，蓝框标出选区。",
        "底栏从左到右为全选、反选、退出多选、选同后缀或文件夹、手势说明。",
        "长按多选栏内任意位置，可复制或移动到另一栏，也可删除所选项。",
        "拖动单个条目时，用另一根手指轻点同栏条目即可追加。拖到另一栏松手，选择复制或移动。",
    )
    CuGlassDialog(
        show = show,
        title = "手势说明",
        summary = "多选模式下的手势与按钮说明",
        onDismissRequest = onDismiss,
        onDismissFinished = onDismissFinished,
        insideMargin = DpSize(24.dp, 20.dp),
        content = {
            Column(modifier = Modifier.fillMaxWidth()) {
                tips.forEach { tip ->
                    Text(
                        text = "· $tip",
                        style = MiuixTheme.textStyles.body2,
                        color = colors.onSurface,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(),
                ) {
                    Text(
                        text = "知道了",
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
    )
}

/** 0.1.83：信息栏独立子组合（目录大小 + 选中数量 + 任务状态），缩小重组范围。 */
@Composable
private fun BrowserInfoBar(
    state: BrowserState,
    directorySizes: DirectorySizeCache,
    fileMenu: FileContextMenuState,
    taskPanelAnchorState: com.cufiles.ui.glass.CuGlassMenuTriggerState,
    tasksPanelOpen: Boolean,
    onTasksPanelOpenChange: (Boolean) -> Unit,
) {
    val activeSlot = state.activeSlot
    val activeDir = state.current(activeSlot)
    val activeEntries = state.pane(activeSlot).entries
    val selectedCount = state.pane(activeSlot).selectedIds.size
    // 0.1.83：信息栏目录大小统计同样延后并在滚动时暂停/取消（初次启动滑动不掉帧）。
    val pane = state.pane(activeSlot)
    val revision = pane.listingRevision
    val searchStatus = if (state.searchVisible) {
        val scopeLabel = state.slotLabel(activeSlot) + " · 当前目录"
        when {
            pane.error != null -> "$scopeLabel · 读取失败"
            pane.loading -> "$scopeLabel · 正在读取"
            pane.filtering -> "$scopeLabel · 正在搜索"
            pane.keyword.isBlank() -> "$scopeLabel · ${activeEntries.size} 项"
            else -> "$scopeLabel · 匹配 ${activeEntries.size} / ${pane.directoryEntries.size} 项"
        } + if (selectedCount > 0) " · 已选 $selectedCount 项" else ""
    } else null
    var activeSizeText by remember(activeDir, activeSlot) { mutableStateOf<String?>(null) }
    LaunchedEffect(activeDir, activeSlot, revision, pane.error) {
        val path = (activeDir as? FileLocation.LocalPath)?.path ?: ""
        if (path.isEmpty()) {
            activeSizeText = null
            return@LaunchedEffect
        }
        val ref = ArchivePaths.parse(activeDir)
        if (ref != null) {
            // 按原始大小汇总未过滤的目录树，包含隐藏项和子目录。
            activeSizeText = if (pane.location != activeDir || pane.error != null) null else state.archiveSizeText(activeDir)
            return@LaunchedEffect
        }
        if (revision > 1) directorySizes.invalidate(path)
        directorySizes.peek(path)?.let {
            activeSizeText = it
            return@LaunchedEffect
        }
        delay(Motion.DirectorySizeStartDelay)
        while (true) {
            while (state.isAnyPaneScrolling()) delay(Motion.DirectorySizeScrollPollMillis)
            val measured = coroutineScope {
                val scan = async {
                    runCatching { directorySizes.sizeText(path) }.getOrNull()
                }
                val watcher = launch {
                    snapshotFlow { state.isAnyPaneScrolling() }.collect { scrolling ->
                        if (scrolling) scan.cancel()
                    }
                }
                try {
                    scan.await()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw e
                    null
                } finally {
                    watcher.cancel()
                }
            }
            if (measured != null) {
                activeSizeText = measured
                break
            }
            if (!state.isAnyPaneScrolling()) break
        }
    }
    InfoBarRow(
        searchStatus = searchStatus,
        counts = if (searchStatus != null) InfoBarCounts(0, 0, null) else infoBarCountsOf(
            activeEntries,
            activeSizeText,
            selectedCount = selectedCount,
        ).copy(encrypted = state.pane(activeSlot).encryptedArchive),
        right = {
            CuTaskStatusBar(
                state = fileMenu,
                panelAnchorState = taskPanelAnchorState,
                onOpenChange = onTasksPanelOpenChange,
            )
        },
    )
}
