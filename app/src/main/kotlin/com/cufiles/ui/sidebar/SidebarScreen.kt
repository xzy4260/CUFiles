package com.cufiles.ui.sidebar

import top.yukonga.miuix.kmp.utils.overScrollVertical

import android.content.Context
import android.content.pm.PackageManager
import android.os.StatFs
import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.core.SizeText
import com.cufiles.data.TreeRecord
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnection
import com.cufiles.data.remote.RemoteProtocol
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.CuIconAction
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuRemoteOpenPhase
import com.cufiles.ui.glass.CuGlassMenuTrigger
import com.cufiles.ui.glass.CuGlassMenuTriggerState
import com.cufiles.ui.glass.rememberCuGlassMenuTriggerState
import com.cufiles.ui.remote.CuProtocolMorphMenu
import com.cufiles.ui.remote.RemoteProtocolPickerPopup
import com.cufiles.ui.remote.StorageIcon
import com.cufiles.ui.glass.cuGlassMenuBackdrop
import com.cufiles.ui.glass.rememberCuGlassMenuBackdropHost
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.rememberScrollHeader
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.runtime.saveable.rememberSaveable
import top.yukonga.miuix.kmp.icon.symbol.HtmlViewer
import com.cufiles.ui.remote.protocolMorphMenuAvailable
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.MyDevice
import top.yukonga.miuix.kmp.icon.symbol.Android
import top.yukonga.miuix.kmp.icon.symbol.MiTransfer
import top.yukonga.miuix.kmp.icon.symbol.FolderFill
import top.yukonga.miuix.kmp.icon.symbol.Folder
import top.yukonga.miuix.kmp.squircle.rememberSquircleShape
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 左侧抽屉（**真侧栏**，不是底部弹窗）。
 *
 * ## 用户原话（1.2.0 第 ②③④⑤ 条）
 *
 * > 左上角侧栏开发（**不是底部弹出！就是侧栏**），侧栏内左上角显示软件名字，后面跟上
 * > 版本号，侧栏右上角是设置，侧栏里显示一个折叠分组叫**本地**，里面第一个是**根目录**，
 * > 第二个是**设备存储**
 *
 * ## 为什么必须自绘（不是"没查库就自己写"）
 *
 * 逐类核查过 `miuix-ui 0.9.5-rc03` 的 **346 个 `basic/` 类 + 97 个 `layout/` 类
 * + 4 个 `overlay/` 类**（`javap` 逐条列举，见 `docs/T2-SIDEBAR-TOPBAR.md` §1 的
 * 完整清单），**没有任何 Drawer / ModalDrawer / NavigationDrawer**：
 *
 * | 库里有 | 语义 | 能不能当侧栏 |
 * |---|---|---|
 * | `OverlayBottomSheet` / `GlassBottomSheet` | 从**底部**升起的面板 | ❌ 正是用户明确否决的那个 |
 * | `OverlayDialog` / `GlassDialog` | 居中的模态对话框 | ❌ 不贴左边缘、不占满高度 |
 * | `NavigationRail` | **常驻**的窄条导航 | ❌ 常驻占位，不是"按需滑出" |
 * | `Scaffold` | topBar / bottomBar / fab 三槽 | ❌ 没有 drawer 槽 |
 *
 * `layout/DialogMotionKt` / `layout/SheetMotionKt` 只提供对话框与底部面板的弹簧，
 * 没有"从左侧水平位移"的入口。所以侧栏本体按 MIUI 的观感自绘，**但每一块内容都用
 * miuix 组件**（`Card` 分组卡 + `BasicComponent` 行 + `HorizontalDivider`
 * + `Text` 排版 + `MiuixTheme.colorScheme` 令牌），只有"面板形状 / 位移 / 遮罩"
 * 这三样库里确实没有的东西是自绘的。
 *
 * ## 结构（从上到下）
 *
 * ```
 * ┌──────────────────────────────┐ ← 状态栏安全区
 * │ CUFiles  1.2.0          [⚙]  │ ← 左上角软件名+版本号 / 右上角设置
 * │                              │
 * │ 本地                       ⌄ │ ← 折叠分组（默认展开）
 * │ ┌──────────────────────────┐ │
 * │ │ 🏠 根目录            /    │ │ ← 第一项：/
 * │ │ ──────────────────────── │ │
 * │ │ 💾 设备存储 /storage/…    │ │ ← 第二项：/storage/emulated/0
 * │ └──────────────────────────┘ │
 * │ 网络存储、后台连接、工具        │
 * │                              │
 * └──────────────────────────────┘ ← 导航栏安全区
 * ```
 *
 * ## 交互
 *
 * | 手势 | 行为 | 实现 |
 * |---|---|---|
 * | 点遮罩 | 关闭 | 遮罩层 `clickable(role = Button)` |
 * | 返回键 | 关闭 | **由 `BrowserScreen` 的 `BackHandler` 最高优先级处理** |
 * | 面板上水平拖动 | **什么都不发生**（面板是静态的） | 面板上**没有** `draggable`，见下 |
 * | 从屏幕左边缘横滑打开 | **刻意不做**（见下） | — |
 *
 * ### 为什么面板弹出后**不允许**拖动（0.1.21 用户第 ② 条）
 *
 * 用户原话：
 *
 * > 「**侧拉栏弹出后不允许拖动**（我之前一直没注意，手误了一下发现这玩意还能水平
 * > 拖拽什么鬼）」
 *
 * 1.5.0 曾在面板上加过一条「向左拖跟手位移、松手超 35% 或甩速 > 900px/s 就关闭」
 * 的 `draggable`。用户的实际感受是**这是个 bug**，不是手势：MIUI 的抽屉面板拉出来
 * 之后就是一块**静态面板**，想关就点遮罩 / 按返回；面板本身跟着手指平移读起来像
 * "拿到了一张可以被拖走的纸"，与 miuix 的一切浮层（弹窗 / 底部面板 / 下拉）
 * 都不同 —— 那些只要展示出来就不接受"拖动位移"。
 *
 * 所以本版**整条删掉** `draggable`（连同它需要的 `dragPx` 位移、`onDragStopped`
 * 回弹 / 关闭判定、`SidebarDismissFraction` / `SidebarDismissVelocity` 两个常量）。
 * **保留**的是三样与"拖拽"无关的东西：
 *
 * - **打开时的滑入动画**：那是 `AnimatedVisibility` 的 `enter/exit` 转场
 *   （`slideInHorizontally(Motion.sidebarSlide())`），不是拖拽；
 * - **点遮罩关闭**：遮罩仍然是全屏 `clickable`；
 * - **返回键关闭**：交给调用方的 `BackHandler`。
 *
 * 面板上的 `clickable(onClick = {})` **必须留着**：它不是一个手势，而是在面板矩形
 * 范围内提供一个"什么都不做"的点击消费者，防止点面板空白处**穿透到下方遮罩**把
 * 抽屉关掉（实机踩过的真 bug，见下面 modifier 链里的注释）。删了 `draggable` 之后
 * 这个消费者反而成了**唯一**拦住穿透的东西。
 *
 * ### 为什么不做「左边缘手势打开」
 *
 * 契约里写的是"（如果 miuix 支持）"。库不支持；而**自己加会抢系统返回手势**：
 * 本机（1080×2400，手势导航）的返回热区就是屏幕左右边缘向内约 20dp 那条带，
 * 一个 App 级的横向拖拽挂在根节点上必然与它冲突 —— 要么吞掉返回手势
 * （用户回不去上一级），要么被系统抢走（侧栏永远打不开），两者都比"没有这条手势"更糟。
 * 顶栏左上角那枚侧栏按钮是 MIUI 的标准入口、也是本项目 1.0.0 起就有的入口，
 * 因此**只保留按钮入口**。
 *
 * 手机上约占屏宽的三分之二，窄窗优先保留侧栏外的关闭区域。
 *
 * @param show 是否展开。
 * @param onDismiss 关闭请求（遮罩点击 / 由调用方的返回键处理调用）。**不再有
 *   「拖动关闭」这一路** —— 面板弹出后不接受任何拖拽，见上面「交互」一节。
 * @param onNavigate 选中一个位置；**由调用方决定作用于哪个槽**（本组件只上报目标）。
 * @param onOpenSettings 右上角设置入口。
 */
@Composable
fun CuSidebar(
    onHtmlPreview: () -> Unit,
    onExtractApk: () -> Unit,
    onLocalFtp: () -> Unit,
    treeRecords: List<TreeRecord>,
    onPickTree: () -> Unit,
    onOpenTree: (TreeRecord) -> Unit,
    onTreeActions: (TreeRecord) -> Unit,
    onEditTree: (TreeRecord) -> Unit,
    onDeleteTree: (TreeRecord) -> Unit,
    show: Boolean,
    onDismiss: () -> Unit,
    onNavigate: (FileLocation) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    // ── 0.1.24 t9 P0 修复：加载 / 失败态（**刻意不给默认值**）──────────────
    //
    // ## ⚠️ 为什么这三个参数**不能**有默认值
    //
    // 本轮 `mountTypes = { null }` 那个默认值**静默关掉了防自身判据，导致 P0 数据丢失**。
    // 这里若给默认值（`= { CuRemoteOpenPhase.Idle }`），就是**同一个坑**：
    // 漏传时编译照过、界面照常 —— 而指示器**永远不会出现**，
    // 表现为"点了完全没反应"。
    //
    // **本轮 `acceptance-engineer` 实测到的正是这个**：真延迟场景下 4 秒内零帧指示器，
    // 因为 phase 从 host 到行**从未被传过**。
    //
    // **不给默认值 ⇒ 漏传变编译错误**，由编译器守，而不是靠人记得。
    /** 这个 id 当前处于哪个打开阶段（真值源：`RemoteStoreHost.phaseOf`）。 */
    openPhaseOf: (String) -> CuRemoteOpenPhase,
    /** 这个 id 上一次失败的原因（真值源：`RemoteStoreHost.failureOf`）；空串 = 没有失败。 */
    openFailureOf: (String) -> String,
    /** 失败态的重试动作。 */
    onRetryRemote: (RemoteConfig) -> Unit,
    // ── 1.5.0 用户第 ⑩ 条（**全部带默认值**，现有调用点一字不改）──────────────
    /** 已保存的网络存储（`RemoteStoreStore.stores` 的当前值）。默认空 = 只显示提示行。 */
    networkStores: List<RemoteConfig> = emptyList(),
    loadingDrive: Boolean = false,
    /** 当前**已连接**的网络存储（`RemoteConnectionManager.active` 的当前值）。空 ⇒ 不显示那一组。 */
    backgroundConnections: List<RemoteConnection> = emptyList(),
    /** 点一条已保存的网络存储：连接 + 把激活栏切到它的远程根目录。 */
    onOpenRemoteStore: (RemoteConfig) -> Unit = {},
    /** 长按一条已保存的网络存储：打开动作面板（编辑 / 删除 / 连接）。 */
    onEditRemoteStore: (RemoteConfig) -> Unit = {},
    /**
     * 右滑露出「编辑」：**直接**打开配置界面并预填当前数据（0.1.21 用户第 ④ 条）。
     *
     * 用户原话：*「编辑就又打开那个配置界面就行（里面填充当前数据）」*。
     * 与 [onEditRemoteStore] 的关系是**备用**不是替代：右滑是快手径，长按动作面板
     * 仍是"发现不了手势"时的入口。两者由 `BrowserScreen` 接到同一个控制器的
     * `edit()` / `showActions()` 两个方法上。
     *
     * ## ⚠️ 0.1.23：这里**故意不给默认值**（用户第 ③ 条的事故现场）
     *
     * 用户原话：*「向右滑动点击编辑图标后**直接弹出编辑网络存储**，去掉中间页」*。
     *
     * 上一版写的是 `= onEditRemoteStore`，作者意图是好的（"忘了接线的话至少退化到
     * 动作面板，总比点了没反应好"）。但后果是用户报的那条 bug：
     *
     * | 特征 | 后果 |
     * |---|---|
     * | 编译通过 | 少传一个参数不是错误 |
     * | 运行不报错 | 默认值是个**合法且能干活的**回调 |
     * | **行为替换** | 右滑「编辑」→ 弹动作面板 → 用户还得再点一次 = 他说的"中间页" |
     *
     * 而它对调用点是**完全不可见**的：`BrowserScreen` 里一个字符都没提
     * `onEditRemoteStore`，但右滑「编辑」实际跑的就是它。
     *
     * **所以这个默认值被删掉了**：现在漏传是**编译错误**，编译器替测试守这条线
     * （比任何守门测试都早、都便宜）。
     * `DefaultCallbackGuardTest.hostParametersDoNotDefaultToAnotherParameter` 会拦住
     * "以后有人再写回 `= 另一个参数`"。
     *
     * ⚠️ 不要为了"方便预览/单测"把它加回来：预览可以直接传 `{}`，
     * 那至少是"点了没反应"，而不是"点了做了别的事"。
     */
    onEditRemoteStoreDirect: (RemoteConfig) -> Unit,
    /** 右滑露出「删除」：直接删除这条网络存储（不弹动作面板）。 */
    onDeleteRemoteStore: (RemoteConfig) -> Unit = {},
    /** 「后台连接」里点一行：切到它（已经连着，不会再握手）。 */
    onOpenBackgroundConnection: (RemoteConfig) -> Unit = {},
    /** 「后台连接」里取消连接。 */
    onDisconnectRemoteStore: (RemoteConfig) -> Unit = {},
    /**
     * 加号 → 协议浮层里选中一种协议。
     *
     * 第二个参数是**被点的那一行协议**在 window 里的矩形（1.6.0 用户第 ② 条：
     * "过渡动画从选的协议那个选项形变为悬窗界面"）。调用方应把它交给
     * `RemoteStoreController.pickProtocol(protocol, rect)`，凭证浮窗会拿它当
     * 展开起点 / 收回终点。
     */
    onPickProtocol: (RemoteProtocol, Rect) -> Unit = { _, _ -> },
) {
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val panelWidth = sidebarPanelWidth(screenWidthDp)

    val colors = MiuixTheme.colorScheme

    // ── 协议浮层的两条状态：**提到这一层**（0.1.21 用户第 ① 条）─────────────
    //
    // ## 为什么不能留在 `SidebarContent` 里
    //
    // 面板必须画在**这一个** `Box`（`CuSidebar` 的根，整屏、无裁剪、无位移）上，
    // 而不是画进 `Scaffold.popupHost`：
    //
    // ```
    // Box(BrowserScreen 的根)
    // ├── Scaffold            ← popupHost 在它内部，绘制顺序在 body 之后、但仍在 Scaffold 这一层
    // └── CuSidebar            ← 声明在 Scaffold **之后** ⇒ 整个抽屉画在 popupHost**之上**
    // ```
    //
    // 所以把面板登记到 `popupHost` 的后果是：面板**被抽屉那层不透明的 `surface` 盖住**
    // （抽屉宽 320dp、占满高度，而面板正好长在抽屉里的加号旁边）——
    // 实机看到的就是"点加号什么都没发生"（或只看到齿轮被按了一下）。
    //
    // 画在 `CuSidebar` 根 `Box` 上同时满足三件事：
    // 1. **window 坐标只解释一次**（这层是 `fillMaxSize`、没有 `clip`、没有 `translationX`）；
    // 2. **在抽屉之上**（它是抽屉的兄弟且声明在其后）；
    // 3. **不被抽屉圆角裁掉**（面板会横跨到抽屉右边界之外）。
    //
    // 这也正是三点按钮那一套成立的前提：它的 `popupHost` 本身就在整屏坐标里、
    // 且没有被任何不透明层盖住。我们这里只是换了一个"同样是整屏、同样无裁剪"的宿主。
    // **侧栏自己的** root 登记表（不借用页面那份）。
    //
    // ## 为什么必须是"侧栏自己的一份"
    //
    // `LocalCuGlassMenus` 默认是页面 `BrowserScreen` 提供的那张表，它的面板由
    // `Scaffold.popupHost` 渲染 —— 而 `CuSidebar` 是 `Scaffold` 的**兄弟节点且声明在后**，
    // 整个抽屉（不透明、320dp 宽、占满高度）画在 `popupHost` **之上**。
    // 所以把加号的面板登记到页面那张表 = 面板被抽屉盖住（实机看到的就是"点了没反应"，
    // 只有加号图标消失）。
    //
    // 这里给侧栏**单独一张表**，并在本组件根 `Box` 的**最后**渲染它 —— 于是：
    // 1. 面板是本 `Box` 的最后一个子节点 ⇒ **画在抽屉之上**；
    // 2. 本 `Box` 是 `fillMaxSize`、无 `clip`、无 `translationX` ⇒ **window 坐标只解释一次**；
    // 3. 面板用的仍是**同一个** `CuGlassMorphPanel`（→ 库 `GlassTransformPopup`）
    //    与同一个 `CuGlassMenuTrigger` ⇒ 与三点按钮零实现差异。
    val sidebarMenus = remember { androidx.compose.runtime.snapshots.SnapshotStateMap<Any, com.cufiles.ui.glass.CuGlassMenuEntry>() }

    val addTrigger = rememberCuGlassMenuTriggerState()
    val menuBackdrop = rememberCuGlassMenuBackdropHost()
    var protocolMenuVisible by remember { mutableStateOf(false) }
    // 加号在 window 里的矩形 —— **只给退化路径当起点**（glass 可用时用不到）。
    var addAnchorBounds by remember { mutableStateOf(Rect.Zero) }

    // ⚠️ 0.1.21 用户第 ② 条「侧拉栏弹出后不允许拖动」：这里**不再有** `dragPx`
    // 位移状态、`rememberDraggableState`、`onDragStopped` 回弹，以及
    // `SidebarDismissFraction` / `SidebarDismissVelocity` 两个判定常量 ——
    // 整条拖拽路径删干净了。理由与保留项见 `CuSidebar` 的 KDoc「交互」一节。
    //
    // 删掉之后 `panelWidth` 只剩**一个**用途：`Modifier.width(panelWidth)`（面板宽度）。
    // 它不再需要换算成 px（原来只有拖动位移与遮罩 alpha 用得到 px），
    // 因此 `LocalDensity` 也一并去掉了 —— 少一个"屏宽变了但 px 没重算"的隐患。

    Box(modifier = modifier.fillMaxSize()) {
    CompositionLocalProvider(
        com.cufiles.ui.glass.LocalCuGlassMenus provides sidebarMenus,
        LocalCuGlassMenuBackdropHost provides menuBackdrop,
    ) {
        // ── 遮罩 ────────────────────────────────────────────────────────────
        //
        // 淡入淡出用 `AnimatedVisibility`（`enter = fadeIn` / `exit = fadeOut`）。
        //
        // 1.5.0 这里还叠过一层 `graphicsLayer { alpha = 1 - dragPx/panelWidthPx }`
        // 让遮罩"跟着面板被拖走而变淡"。面板不能再拖之后那一层没有输入源了
        // （`dragPx` 恒为 0 ⇒ alpha 恒为 1），留着只会是一个"看起来在联动、
        // 实际是死代码"的假象 —— 所以一并删掉，遮罩的明暗完全交给两条 dim 曲线。
        AnimatedVisibility(
            visible = show,
            // 1.5.0（用户第 ③ 条）：遮罩换成 miuix 的两条 dim 曲线
            // （`SheetMotion.dimEnterSpec` / `dimExitSpec` = tween 300/250 +
            //  `DecelerateEasing(1.5f)`），见 `Motion.scrimEnter/scrimExit` 的出处表。
            enter = fadeIn(Motion.scrimEnter()),
            exit = fadeOut(Motion.scrimExit()),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.windowDimming)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "关闭侧栏",
                        onClick = onDismiss,
                    ),
            )
        }

        // ── 面板 ────────────────────────────────────────────────────────────
        //
        // ⚠️ 0.1.21 用户第 ② 条：**面板本身现在完全没有拖拽**。
        // 下面这条 `AnimatedVisibility` 只负责**打开 / 关闭的滑入滑出转场**
        // （那是"面板从屏幕外进场"，不是"面板能被手指拖走"），
        // 面板一旦进场就静止不动 —— 水平拖它不会产生任何位移。
        AnimatedVisibility(
            visible = show,
            // 1.5.0（用户第 ③ 条）：面板滑入/滑出不再用匀速 tween 240ms，
            // 改用 miuix 的 `GlassMotion.navShowHide()` = `folmeSpring(1f, 0.3f)`
            // （临界阻尼、不过冲 ⇒ 滑到底是"贴住"而不是"撞一下再弹回来"）。
            // 这条弹簧以前还被 `onDragStopped` 的松手回弹复用；拖拽删掉后
            // 它只剩"点开 / 关闭"这一个入口，行为因此更可预测（同一条曲线、
            // 同一个起点终点）。
            enter = slideInHorizontally(Motion.sidebarSlide()) { full -> -full },
            exit = slideOutHorizontally(Motion.sidebarSlide()) { full -> -full },
            modifier = Modifier.align(Alignment.CenterStart),
        ) {
            // 面板形状：**只有右侧两角圆**。贴屏幕左沿的那一侧必须是直角 ——
            // 否则会从圆角里漏出一条底色缝，MIUI 的抽屉也不是那样。
            val shape = rememberSquircleShape(RoundedCornerShape(
                topEnd = SidebarPanelCornerRadius,
                bottomEnd = SidebarPanelCornerRadius,
            ))
            Box(
                modifier = Modifier
                    .width(panelWidth)
                    .fillMaxHeight()
                    // ⚠️ **必须吞掉面板范围内的点击**（实机发现的真 bug）。
                    //
                    // 遮罩（负责"点空白处关闭"）是**全屏**的、且绘制在面板**之下**。
                    // 面板本体原来有一条 `draggable`（拖拽），而 `draggable` 在
                    // **没有超过触摸斜率**时不消费事件 —— 于是"点一下面板的空白区域"
                    // 会穿透到遮罩，把抽屉关掉。实测表现：点分组标题下方那片空白，
                    // 抽屉直接消失（用户会以为"点一下就没了"，而 MIUI 的抽屉点空白
                    // 是没有任何反应的）。
                    //
                    // `clickable(onClick = {})` 是最小修法：它在面板矩形范围内提供一个
                    // **什么都不做**的点击消费者。行内的 `Card`/`BasicComponent`
                    // 是它的子节点，命中测试优先取子节点，因此"点根目录 / 设备存储 /
                    // 设置 / 分组头"照常生效 —— 只有落在真正空白处的点击被吃掉。
                    //
                    // 0.1.21 删掉 `draggable` 之后，**这个消费者成了唯一**拦住
                    // "点面板空白 ⇒ 穿透关闭"的东西（拖拽不再承担任何事件消费）。
                    // 所以它必须留着，且必须留在 `shadow/clip/background` **之前**
                    // （后方这几个只是绘制，不影响命中测试，但保持"事件在形状之前"
                    // 这个顺序与 miuix 的组件一致）。
                    //
                    // 元件序：`indication = null`（不要水波纹）+ 单独一个
                    // `MutableInteractionSource`（不与任何子节点共享，避免互相干扰）。
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .shadow(elevation = SidebarPanelElevation, shape = shape, clip = false)
                    .clip(shape)
                    .cuGlassMenuBackdrop(menuBackdrop)
                    .background(colors.background),
            ) {
                SidebarContent(
                    onHtmlPreview = onHtmlPreview,
                    onExtractApk = onExtractApk,
                    onLocalFtp = onLocalFtp,
                    treeRecords = treeRecords,
                    onOpenTree = onOpenTree,
                    onTreeActions = onTreeActions,
                    onEditTree = onEditTree,
                    onDeleteTree = onDeleteTree,
                    // 0.1.24 t9 P0：透传（无默认值 ⇒ 漏传编译报错）
                    openPhaseOf = openPhaseOf,
                    openFailureOf = openFailureOf,
                    onRetryRemote = onRetryRemote,
                    onDismiss = onDismiss,
                    onNavigate = onNavigate,
                    onOpenSettings = onOpenSettings,
                    networkStores = networkStores,
                    loadingDrive = loadingDrive,
                    backgroundConnections = backgroundConnections,
                    onOpenRemoteStore = onOpenRemoteStore,
                    onEditRemoteStore = onEditRemoteStore,
                    onEditRemoteStoreDirect = onEditRemoteStoreDirect,
                    onDeleteRemoteStore = onDeleteRemoteStore,
                    onOpenBackgroundConnection = onOpenBackgroundConnection,
                    onDisconnectRemoteStore = onDisconnectRemoteStore,
                    addTrigger = addTrigger,
                    protocolMenuVisible = protocolMenuVisible,
                    onProtocolMenuVisibleChange = { protocolMenuVisible = it },
                    onAddButtonBounds = { addAnchorBounds = it },
                )
            }
        }

        // ── 协议浮层（**必须是这个 Box 的最后一个子节点**：绘制顺序最上）───────
        //
        // 位置与理由见上面 `addTrigger` 那一段：这一层是整屏、无裁剪、无位移，
        // 且**在抽屉之上**。把它留在这里，`GlassTransformPopup` 的 window 坐标
        // 只被解释一次 —— 与三点按钮同一条路径（区别只是宿主从 `popupHost`
        // 换成这个 `Box`，因为三点按钮所在的页面没有"盖住 popupHost 的不透明层"）。
        if (protocolMorphMenuAvailable()) {
            CuProtocolMorphMenu(
                onPickTree = onPickTree,
                state = addTrigger,
                show = protocolMenuVisible,
                // **两个矩形、两个用途**（不要混）：
                // - `anchorBounds` = **加号按钮**矩形 ⇒ 浮层"从加号长出来"的起点；
                // - `onPick` 的 `optionRect` = **被点的那一行协议**矩形 ⇒ §③ 行级形变起点。
                anchorBounds = addAnchorBounds,
                onDismiss = { protocolMenuVisible = false },
                onPick = { protocol, optionRect ->
                    // §③：起点是**那一行**（用户原话括号里的"不是整个悬窗"）。
                    //
                    // 这里**不关**协议浮层：用户原话「点击取消后关闭悬窗，此时显示界面
                    // 应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）」——
                    // 协议浮层在配置界面打开期间**一直开着**。保存时才一起关
                    // （`RemoteStoreController.onSaved`）。
                    if (protocol == RemoteProtocol.ONEDRIVE) protocolMenuVisible = false
                    onPickProtocol(protocol, optionRect)
                },
            )
        } else if (protocolMenuVisible) {
            // 退化路径（无 root 宿主 / 设备不支持 RuntimeShader / 用户关掉 glass）：
            // 库 `GlassPopup`，功能一项不少，只是没有形变。
            RemoteProtocolPickerPopup(
                onPickTree = onPickTree,
                show = true,
                anchorBounds = addAnchorBounds,
                onDismiss = { protocolMenuVisible = false },
                onPick = { protocol, optionRect ->
                    protocolMenuVisible = false
                    onPickProtocol(protocol, optionRect)
                },
            )
        }
    }

        // ── 侧栏的面板层：**本 Box 的最后一个子节点**（绘制顺序最上）───────────
        //
        // 与 `BrowserScreen` 的 `Scaffold.popupHost = { CuGlassMenuLayer(glassMenus) }`
        // 逐字同构，区别只是这张表属于侧栏自己 —— 于是面板画在抽屉之上，
        // 而不是被抽屉那块不透明的 `surface` 盖住。
        com.cufiles.ui.glass.CuGlassMenuLayer(sidebarMenus)
    }
}

/** 保留标题和两个操作按钮所需的空间，横屏时限制最大宽度。 */
internal fun sidebarPanelWidth(screenWidthDp: Int): Dp {
    val desired = (screenWidthDp * SidebarWidthFraction)
        .coerceIn(SidebarMinPanelWidthDp, SidebarMaxPanelWidthDp)
    // 硬约束在最后一步：任何屏宽下都必须留出 SidebarMinScrimDp 的遮罩。
    val maxByScrim = (screenWidthDp - SidebarMinScrimDp).coerceAtLeast(0f)
    return minOf(desired, maxByScrim).dp
}

/** 面板内容：软件名 + 版本号 / 设置入口 / 折叠分组「本地」/ 扩展位 / 目标槽提示。 */
@Composable
private fun SidebarContent(
    onHtmlPreview: () -> Unit,
    onExtractApk: () -> Unit,
    onLocalFtp: () -> Unit,
    treeRecords: List<TreeRecord>,
    onOpenTree: (TreeRecord) -> Unit,
    onTreeActions: (TreeRecord) -> Unit,
    onEditTree: (TreeRecord) -> Unit,
    onDeleteTree: (TreeRecord) -> Unit,
    onDismiss: () -> Unit,
    onNavigate: (FileLocation) -> Unit,
    onOpenSettings: () -> Unit,
    networkStores: List<RemoteConfig>,
    loadingDrive: Boolean,
    backgroundConnections: List<RemoteConnection>,
    onOpenRemoteStore: (RemoteConfig) -> Unit,
    onEditRemoteStore: (RemoteConfig) -> Unit,
    onEditRemoteStoreDirect: (RemoteConfig) -> Unit,
    onDeleteRemoteStore: (RemoteConfig) -> Unit,
    onOpenBackgroundConnection: (RemoteConfig) -> Unit,
    onDisconnectRemoteStore: (RemoteConfig) -> Unit,
    /** 协议浮层的触发按钮状态（**由 [CuSidebar] 持有**，见那里的说明）。 */
    addTrigger: CuGlassMenuTriggerState,
    /** 协议浮层是否展开。 */
    protocolMenuVisible: Boolean,
    onProtocolMenuVisibleChange: (Boolean) -> Unit,
    /** 加号在 window 里的矩形（只给退化路径当起点）。 */
    onAddButtonBounds: (Rect) -> Unit,
    // ── 0.1.24 t9 P0：加载 / 失败态（**刻意不给默认值**）─────────────────
    //
    // ⚠️ 这一层是 `CuSidebar → SidebarContent → SidebarNetworkGroup → 行`
    // 链条的**中间一环**。P0 的成因正是 phase 在这条链上**从未被传过**
    // （`acceptance-engineer` 实测：真延迟下 4 秒零帧指示器）。
    //
    // **不给默认值** ⇒ 任何一环漏传都变编译错误，由编译器守。
    // （本轮 `mountTypes = { null }` 那个默认值就是静默关掉判据导致 P0 数据丢失。）
    openPhaseOf: (String) -> CuRemoteOpenPhase,
    openFailureOf: (String) -> String,
    onRetryRemote: (RemoteConfig) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    // 「网络」分组：与「本地」一样**默认展开**（它是用户新加的存储，第一眼要看得见）。
    var networkExpanded by rememberSaveable { mutableStateOf(true) }
    androidx.compose.runtime.LaunchedEffect(loadingDrive, networkStores.size) {
        if (loadingDrive || networkStores.isNotEmpty()) networkExpanded = true
        if (protocolMenuVisible) onProtocolMenuVisibleChange(false)
    }
    // 折叠分组的展开态：**默认展开**。用户要"折叠分组「本地」里面第一个是根目录"，
    // 首次打开就该看得见那两项；折叠是"用户自己收起来"的手势，
    // 不是"默认藏起来等你去发现"。
    var localExpanded by rememberSaveable { mutableStateOf(true) }
    var toolsExpanded by rememberSaveable { mutableStateOf(true) }
    // 0.1.79：设备存储副标题从灰色路径改为「已用 / 可用」容量摘要（StatFs 读盘放 IO，
    // 不阻塞首帧；侧栏每次重新组合/打开时统计一次）。
    val storageSummary by produceState(initialValue = "正在统计存储空间…") {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val stat = StatFs(Paths.PRIMARY_STORAGE)
                storageUsageSummary(stat.totalBytes, stat.availableBytes)
            }.getOrDefault("存储空间不可用")
        }
    }
    // 展开 → `ChevronForward` 转 90° = `⌄`（"点我收起"）；
    // 收起 → 转 0° = `>`（"点我展开"）。与 `CuSymbols.upRotation` 同一套口径。
    val scroll = rememberScrollState()
    // A short drawer can rebound under the header without changing scroll.value at all.
    var bounce by remember { mutableFloatStateOf(0f) }
    val overlapped by remember(scroll) { derivedStateOf { scroll.value - bounce > 1f } }
    val header = rememberScrollHeader(overlapped)
    val headHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() +
        SidebarHeaderTopPadding + SidebarHeaderActionSize + SidebarHeaderBottomPadding
    Box(Modifier.fillMaxSize().navigationBarsPadding()) {
        Column(Modifier.fillMaxSize().then(header.content()).overScrollVertical(onOffsetChanged = { bounce = it })
            .verticalScroll(scroll, overscrollEffect = null).padding(top = headHeight)) {
            SidebarGroupHeader("本地存储", localExpanded, { localExpanded = !localExpanded })
            AnimatedVisibility(
                visible = localExpanded,
                enter = expandVertically(Motion.standard(Motion.StateChange)) +
                    fadeIn(Motion.standard(Motion.ContentFade)),
                exit = shrinkVertically(Motion.standard(Motion.StateChange)) +
                    fadeOut(Motion.standard(Motion.ContentFade / 2)),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = SidebarGroupHorizontalPadding),
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.defaultColors(color = colors.surfaceContainer, contentColor = colors.onSurface),
                        cornerRadius = SidebarGroupCornerRadius,
                        insideMargin = PaddingValues(0.dp),
                    ) {
                        SidebarLocationRow(
                            symbol = SidebarSymbols.root,
                            title = SidebarRootTitle,
                            summary = SidebarRootPath,
                            onClick = {
                                onNavigate(FileLocation.LocalPath.of(SidebarRootPath))
                                onDismiss()
                            },
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = SidebarDividerInset),
                            color = colors.dividerLine,
                        )
                        SidebarLocationRow(
                            symbol = SidebarSymbols.storage,
                            title = SidebarStorageTitle,
                            summary = storageSummary,
                            onClick = {
                                onNavigate(FileLocation.LocalPath.of(Paths.PRIMARY_STORAGE))
                                onDismiss()
                            },
                        )
                        val treeSwipes = remember { SidebarSwipeState() }
                        for (record in treeRecords) androidx.compose.runtime.key(record.number) {
                            HorizontalDivider(Modifier.padding(start = SidebarDividerInset), color = colors.dividerLine)
                            SidebarSwipeActions("tree:${record.number}", treeSwipes, 0,
                                onClick = { onOpenTree(record) }, onEdit = { onEditTree(record) },
                                onDelete = { onDeleteTree(record) }) { modifier, click ->
                                SidebarLocationRow(MiuixIcons.Symbol.Folder, record.title,
                                    "${record.location.displayPath} · ${record.original}", click,
                                    modifier = modifier, onLongClick = { onTreeActions(record) })
                            }
                        }
                    }
                }
            }

            // ── 1.5.0 用户第 ⑩ 条：「网络」分组（在「本地」下方）─────────────
            //
            // 用户原话：*「新增网络分组……添加后显示在网络分组，长按网络分组的选项
            // 支持编辑，点击网络分组保存的网络存储后当前激活栏位切到那个网络存储分组」*。
            //
            // 位置：**紧跟在「本地」之后**。理由是侧栏从上到下读作
            // "本机存储 → 网络存储 → 现在连着谁"，本机永远在最上面（它是用户
            // 打开 App 时的默认视角），网络存储是"我另外配置的"，后台连接是
            // "此刻正在后台跑着的" —— 逐层从静态到动态。
            Spacer(Modifier.height(SidebarSectionSpacing))
            SidebarNetworkGroup(
                stores = networkStores,
                loadingDrive = loadingDrive,
                expanded = networkExpanded,
                onToggle = { networkExpanded = !networkExpanded },
                onOpen = { config -> onOpenRemoteStore(config) },
                // 0.1.21（用户第 ④ 条）：右滑露出的「删除 / 编辑」要**直接**生效
                // （用户原话："编辑就又打开那个配置界面就行（里面填充当前数据）"），
                // 而长按那条旧路径仍走动作面板 —— 两者是备用关系，不是替代关系。
                onEdit = { config -> onEditRemoteStoreDirect(config) },
                onDelete = { config -> onDeleteRemoteStore(config) },
                onLongPress = { config -> onEditRemoteStore(config) },
                emptyHint = SidebarNetworkEmptyHint,
                // 0.1.24 t9 P0：把 host 的真值传到底（无默认值 ⇒ 漏传会编译报错）
                openPhaseOf = openPhaseOf,
                openFailureOf = openFailureOf,
                onRetryRemote = onRetryRemote,
            )

            // ── 「后台连接」动态分组（用户：「连接上时侧栏动态新增分组」）────────
            //
            // 只在 `backgroundConnections` 非空时出现；出现/消失的动画在
            // `SidebarConnectionsGroup` 内部（`expandVertically + fadeIn`）。
            // 这里**不做** `if (...)` 包裹：那个 `if` 会让 AnimatedVisibility
            // 在"从有到无"的那一帧被整体移出组合树，退场动画根本没机会播。
            SidebarConnectionsGroup(
                connections = backgroundConnections,
                onOpen = { config -> onOpenBackgroundConnection(config) },
                onDisconnect = { config -> onDisconnectRemoteStore(config) },
            )
            Spacer(Modifier.height(SidebarSectionSpacing))
            SidebarGroupHeader("工具", toolsExpanded, { toolsExpanded = !toolsExpanded })
            AnimatedVisibility(visible = toolsExpanded,
                enter = expandVertically(Motion.standard(Motion.StateChange)) + fadeIn(Motion.standard(Motion.ContentFade)),
                exit = shrinkVertically(Motion.standard(Motion.StateChange)) + fadeOut(Motion.standard(Motion.ItemExit))) {
                Card(modifier = Modifier.fillMaxWidth().padding(horizontal = SidebarGroupHorizontalPadding),
                    cornerRadius = SidebarGroupCornerRadius, insideMargin = PaddingValues(0.dp),
                    colors = CardDefaults.defaultColors(color = colors.surfaceContainer, contentColor = colors.onSurface)) {
                    SidebarLocationRow(MiuixIcons.Symbol.HtmlViewer, "单文件 HTML 预览", null, onHtmlPreview,
                        accent = Color(0xFFFF7530))
                    HorizontalDivider(Modifier.padding(start = SidebarDividerInset), color = colors.dividerLine)
                    SidebarLocationRow(MiuixIcons.Symbol.Android, "APK 提取", null, onExtractApk,
                        accent = Color(0xFF10B981))
                    HorizontalDivider(Modifier.padding(start = SidebarDividerInset), color = colors.dividerLine)
                    SidebarLocationRow(MiuixIcons.Symbol.MiTransfer, "本地 FTP", null, onLocalFtp,
                        accent = Color(0xFF8161FF))
                }
            }
            Spacer(Modifier.height(10.dp))

        }
        header.Bar {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(
                        start = SidebarHeaderHorizontalPadding,
                        end = SidebarHeaderHorizontalPadding - SidebarHeaderIconInset,
                        top = SidebarHeaderTopPadding,
                        bottom = SidebarHeaderBottomPadding,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val config = LocalConfiguration.current
                if (sidebarPanelWidth(config.screenWidthDp) >= 260.dp && config.fontScale <= 1.1f) {
                    Image(painterResource(com.cufiles.R.drawable.ic_about_logo), null, modifier = Modifier.size(25.dp))
                    Spacer(Modifier.width(6.dp))
                }
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        maxLines = 1,
                        text = SidebarAppName,
                        style = MiuixTheme.textStyles.title3.copy(fontSize = 17.sp),
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                    )
                    Spacer(Modifier.width(SidebarNameVersionGap))
                    Text(
                        text = appVersionName(),
                        fontSize = SidebarVersionFontSize,
                        color = colors.onSurfaceVariantSummary,
                        maxLines = 1,
                    )
                }
                CuGlassMenuTrigger(
                    state = addTrigger,
                    expanded = protocolMenuVisible,
                    onExpandedChange = onProtocolMenuVisibleChange,
                    modifier = Modifier.trackWindowBounds(onAddButtonBounds),
                    size = SidebarHeaderActionSize,
                    content = {
                        CuIcon(
                            symbol = SidebarNetworkSymbols.add,
                            contentDescription = "添加存储",
                            size = SidebarHeaderIconSize,
                            tint = colors.primary,
                        )
                    },
                )
                CuIconAction(
                    symbol = SidebarSymbols.settings,
                    contentDescription = "设置",
                    onClick = onOpenSettings,
                    tint = colors.primary,
                    size = SidebarHeaderActionSize,
                    iconSize = SidebarHeaderIconSize,
                )
            }
        }
    }
}

/** 与网络存储共享行高、字号和对齐方式。大字模式允许摘要换行。 */
@Composable
private fun SidebarLocationRow(
    symbol: VariableSymbol,
    title: String,
    summary: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    accent: Color = Color(0xFFFFAD21),
) {
    val colors = MiuixTheme.colorScheme
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = Color.Transparent,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = true,
        onClick = onClick,
        onLongPress = onLongClick,
    ) {
        BasicComponent(
            modifier = sidebarRowModifier(),
            startAction = { StorageIcon(symbol, SidebarRowIconSize, accent) },
            insideMargin = SidebarRowPadding,
        ) {
            SidebarRowTitle(title)
            if (summary != null) SidebarRowSummary(summary, wrap = LocalDensity.current.fontScale > 1.05f)
        }
    }
}

/** 标准字号下保持 48dp 触控区，系统大字模式交给 Miuix 按内容增高。 */
@Composable
internal fun sidebarRowModifier(): Modifier =
    if (LocalDensity.current.fontScale <= 1.05f) Modifier.height(SidebarRowHeight) else Modifier

@Composable
internal fun SidebarRowTitle(text: String) {
    Text(text, fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium,
        color = MiuixTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun SidebarRowSummary(text: String, wrap: Boolean = false) {
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        maxLines = if (wrap) 2 else 1, overflow = TextOverflow.Ellipsis)
}

/**
 * 读本应用的 `versionName`。
 *
 * 三条约束：
 * 1. **不引 `BuildConfig`**：`app/build.gradle.kts` 没开 `buildConfig` 特性，
 *    开它要改构建脚本（不在本任务 in-scope）；`PackageManager` 是零成本的；
 * 2. **API 33 起用 `PackageInfoFlags` 重载**：`getPackageInfo(String, Int)` 在 33 上
 *    已废弃，直接调用会带一条 `w:` 弃用告警 —— 本项目要求"零告警构建"；
 * 3. **任何异常都折成空串**：包在系统正在安装/卸载的瞬间会抛
 *    `NameNotFoundException`，侧栏不该因此崩。空串在界面上表现为"没有版本号"，
 *    比一个假的 `1.2.0` 诚实。
 */
@Composable
private fun appVersionName(): String {
    val context = LocalContext.current
    return remember(context) { readVersionName(context) }
}

/** [appVersionName] 的纯读取部分（只碰 `PackageManager`，不含 Compose）。 */
internal fun readVersionName(context: Context): String = runCatching {
    val manager = context.packageManager
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        manager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0L))
    } else {
        @Suppress("DEPRECATION")
        manager.getPackageInfo(context.packageName, 0)
    }
    info.versionName.orEmpty()
}.getOrDefault("")

/**
 * 侧栏用到的 Miuix 符号。
 *
 * **为什么就近定义、不加进 `ui/components/CuIcons.kt` 的 `CuSymbols`**：
 * 本次四个图标（设置 / 根目录 / 设备存储 / 展开箭头）只有侧栏用，
 * 往公共 `CuSymbols` 里塞会扩大别人文件的改动面（该文件归 ui 组件层）。
 * 将来若有第二个调用点，再提升到 `CuSymbols` 即可 —— 那时是"三个调用点收口"，
 * 不是"为一个调用点提前抽象"。
 */
private object SidebarSymbols {
    /** 「设置」：Miuix `Settings`（齿轮）。 */
    val settings: VariableSymbol = MiuixIcons.Symbol.Settings

    /**
     * 「根目录」：Miuix `Folder`（与本应用列表行的文件夹图标同一个符号）。
     *
     * **为什么不用 `HomeButton`（房子）**：实测（`sidebar-v2-broken-icons.png`）
     * `HomeButton` 的路径在 `0.9.5-rc03` 里渲染成一个**空心圆角矩形**，
     * 看不出是房子。本工程所有图标都走 `CuIcon → rememberSymbolPainter`，
     * 而 `Folder` / `FolderFill` / `ChevronBackward` 这些在别处都渲染正常，
     * 说明是本符号自身的路径问题（不是我们的绘制链）。
     * 用户要的是"根目录"这个**位置**，文件夹图标在本应用里正是这个语义，
     * 且与列表里的文件夹行视觉同源 —— 比一个画坏了的房子更清楚。
     */
    val root: VariableSymbol = MiuixIcons.Symbol.FolderFill

    val storage: VariableSymbol = MiuixIcons.Symbol.MyDevice

}

// ------------------------------------------------------------------ 尺寸 / 常量

private const val SidebarWidthFraction = 0.71f
private const val SidebarMinPanelWidthDp = 254f
private const val SidebarMaxPanelWidthDp = 320f
private const val SidebarMinScrimDp = 56f

private val SidebarPanelElevation = 8.dp
private val SidebarPanelCornerRadius = 22.dp
private val SidebarHeaderHorizontalPadding = 14.dp
private val SidebarHeaderIconInset = 8.dp
private val SidebarHeaderTopPadding = 3.dp
private val SidebarHeaderBottomPadding = 1.dp
private val SidebarHeaderActionSize = 48.dp
private val SidebarHeaderIconSize = 21.dp
private val SidebarNameVersionGap = 5.dp
private val SidebarVersionFontSize = 11.sp

internal val SidebarSectionSpacing = 6.dp
internal val SidebarGroupHorizontalPadding = 8.dp
internal val SidebarGroupTitlePadding = PaddingValues(horizontal = 18.dp, vertical = 5.dp)
internal val SidebarGroupCornerRadius = 15.dp
internal val SidebarRowHeight = 48.dp
internal val SidebarRowIconSize = 26.dp
internal val SidebarRowPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
// Miuix BasicComponent 在图标列和文字之间留 8dp。
internal val SidebarDividerInset = 10.dp + SidebarRowIconSize + 8.dp

/** 侧栏表头的软件名（与 `res/values/strings.xml` 的 `app_name` 同值）。 */
private const val SidebarAppName = "CUFiles"

/** 分组「本地」的第一项标题（用户原话）。 */
private const val SidebarRootTitle = "根目录"

/**
 * 分组「本地」第一项的路径：文件系统根 `/`（用户原话"根目录"）。
 *
 * 用本地常量而不是往 `core/Paths` 里加一个 `ROOT`：`core/` 不在本任务 in-scope，
 * 而 `"/"` 是文件系统层面**不会变**的常量，没有第二处真值源的风险。
 * `Paths.normalize("/")` 的返回值也确实是 `"/"`（见 `Paths.kt` 的文档示例）。
 */
private const val SidebarRootPath = "/"

/** 分组「本地」的第二项标题（用户原话）。 */
private const val SidebarStorageTitle = "设备存储"

/**
 * 0.1.79：设备存储容量摘要（纯函数，可单测）。
 *
 * 例：total=16GiB、available=4GiB ⇒ 「12GB 已用，4GB 可用」。
 * 无可用总量时显示「存储空间不可用」，不再退回灰色路径。
 */
internal fun storageUsageSummary(totalBytes: Long, availableBytes: Long): String {
    if (totalBytes <= 0L) return "存储空间不可用"
    val available = availableBytes.coerceIn(0L, totalBytes)
    val used = (totalBytes - available).coerceAtLeast(0L)
    return "${SizeText.formatSize(used)} 已用，${SizeText.formatSize(available)} 可用"
}

private const val SidebarNetworkEmptyHint = "点右上角加号添加连接"
