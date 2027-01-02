package com.cufiles.ui.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.draw.drawBehind
import com.cufiles.data.AppSettings
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import com.cufiles.core.DirectorySizeCache
import com.cufiles.core.FileLocation
import com.cufiles.core.PathBreadcrumb
import com.cufiles.core.SizeText
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationError
import com.cufiles.data.PrivilegeLog
import com.cufiles.ui.Dimens
import com.cufiles.ui.DirectoryPushHost
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuCompactFileRow
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.SymlinkBadgeSlot
import com.cufiles.ui.components.symlinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 文件名 / 文件夹名在列表里**最多占几行**（1.2.0 用户第 ⑥ 条）。
 *
 * ## 谁写、谁读
 *
 * - **写**：`BrowserScreen` 顶层，值来自 `data/AppSettings.fileNameMaxLines`
 *   （`StateFlow<Int>`，1..5，默认 2），用法：
 *   ```kotlin
 *   val maxLines by AppSettings.fileNameMaxLines.collectAsState()
 *   CompositionLocalProvider(LocalFileNameMaxLines provides maxLines) { … }
 *   ```
 * - **读**：只有 [ParentDirectoryRow] 的标题与 [FileRow] 的标题两处。
 *
 * ## 为什么是 CompositionLocal 而不是一路传参数
 *
 * `BrowserPane → PaneList → FileRow` 中间隔着 `AnimatedContent`、`PullToRefresh`
 * 与 `LazyColumn`；把 `maxLines` 变成参数要穿过 4 层、并且会让
 * `itemsIndexed` 的 item lambda 多一个捕获 —— 那是**每一行**都要重新比较的参数。
 * 用 local：读取发生在 `FileRow` 内部，Compose 只在 local **真的变了**的时候
 * 让读过它的组合作用域失效，滚动期间零成本。
 *
 * ## 为什么默认值是 2（而不是 1）
 *
 * 用户 1.2.0 明确"默认 2"。这个默认值**只在没人提供 local 时**生效
 * （单测、`@Preview`、将来某个只嵌 `BrowserPane` 的宿主）——
 * 生产路径上一定由 `BrowserScreen` 显式提供，不会"用着用着回落到默认"。
 *
 * ## 为什么**只**改标题，摘要保持 1 行
 *
 * 用户原话是"**文件名**最大行数""主界面**文件夹/文件名**显示的最大行数"——
 * 主语是名字。摘要是"文件夹 / 12.3 MB · 12-05 11:00"这类**派生信息**：
 * - 让它跟着折行，一个长路径的 3 行摘要会吃掉整屏行数，而它每一行的信息密度都很低；
 * - 摘要本来就可以在末尾省略（用户读完"12.3 MB · 12-05…"就知道够用了）；
 * - 更重要的是**行高**：标题 2 行 + 摘要 3 行 = 5 行文字，`BasicComponent` 的
 *   `heightIn(min = 56.dp)` 只是下限，实际行高会到 ~110dp —— 一屏只剩 8 行，
 *   与"双栏文件管理器"的信息密度直接冲突。
 *
 * 所以口径是：**「名字」按设置折行，「摘要」永远 1 行 + 省略号**。
 * 这条口径写在 `docs/T2-SIDEBAR-TOPBAR.md` §3.2 里。
 */
val LocalFileNameMaxLines = compositionLocalOf { 2 }

/**
 * 单栏（左 / 右任一侧）。
 *
 * ```
 * ┌ 栏头（仅按需占高）：已选 N/M · 清除 / 读取中细进度条 ┐
 * ├ 下拉刷新器（PullToRefresh）                          ┤
 * │   ├ 「..」行（进上级）                                │
 * │   └ 文件行 …                                          │
 * └ 空态 / 错误态                                        ┘
 * ```
 *
 * 栏头**没有**「L 内部存储 / 72 项」那一行——目录名由顶栏面包屑表达；没有选择、
 * 也没有在读取时，栏头高度为 0，列表紧贴顶栏。
 *
 * 激活槽的视觉有四层，且**全部平滑过渡、不硬切**：
 * 1. 整栏底色在 `background` / `surfaceContainerHigh` 之间 `animateColorAsState`；
 * 2. 顶栏的 L/R 槽位徽标从灰胶囊过渡到主色胶囊（弹簧）；
 * 3. 非激活栏内容轻微下沉 1dp（`animateDpAsState`），激活栏视觉上「抬起」；
 * 4. 非激活栏整体 alpha 0.72，与色块叠加形成明确的层次。
 *
 * 点栏内**任意位置**（包括空处与任意行）都切换激活槽：激活手势挂在最外层，且用
 * [PointerEventPass.Initial] 只**观察**手指按下、**不消费**事件 —— 因此按下的一瞬间
 * 就切好了槽位，子节点（文件行、Miuix `Card` 的按压反馈、列表滚动、下拉刷新）照常
 * 收到这一串事件，行为与"没挂这个手势"完全一致。
 *
 * @param slot 本栏槽位。
 * @param state 浏览器状态。
 * @param onRefresh 下拉刷新回调。
 */
@Composable
fun BrowserPane(
    slot: Slot,
    state: BrowserState,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    directorySizes: DirectorySizeCache = DirectorySizeCache.shared,
    /**
     * 栏内列表滚动位置的跨实例保留区（0.1.21）。
     *
     * 默认 `BrowserScrollMemory.shared`：**生产路径永远有它**（`BrowserScreen` 不传）。
     * 直接构造 `BrowserPane` 的单测 / `@Preview` 可通过参数注入一份独立的，
     * 从而不受跨用例状态影响 —— 与 `directorySizes` 同一口径。
     */
    scrollMemory: BrowserScrollMemory = BrowserScrollMemory.shared,
    /**
     * 长按条目 → 文件操作悬窗（0.1.24 t5）。默认 `null` = 不接。
     *
     * 三参数是**有意**的：`Slot`（哪一栏）+ `FileEntry`（哪一条）+ `Rect`
     * （长按那一刻该行在 window 里的矩形，形变起点）。悬窗需要"从这一行长出来"，
     * 而矩形只能在这一帧可靠地取到。
     */
    onEntryLongPress: ((Slot, FileEntry, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    /**
     * 本栏**文件区**的窗口坐标矩形上报口（0.1.26 D9）。
     *
     * ## 为什么它是"上报口"而不是内部状态
     *
     * 判据 4 要判"松手点落在**哪一栏**"，而**栏自己只知道自己的布局** ——
     * 必须把矩形交给宿主（`DragSession` 由 `BrowserScreen` 持有），
     * 宿主才能同时看到两栏。
     *
     * ## ⚠️ D9：这个口曾经是**零写入**的
     *
     * 声明在、读取在、传参在，**只有赋值没有** ⇒ map 恒空
     * ⇒ `fileAreaOf` 返回 null ⇒ `dropZones()` 空 ⇒ `resolveDropTarget` 恒 null
     * ⇒ **面板永不弹出**（而编译、单测、所有静态检查全绿）。
     *
     * `null` = 不接拖放（既有单测 / `@Preview`）。
     */
    dropFileAreas: MutableMap<Slot, androidx.compose.ui.geometry.Rect>? = null,
    /**
     * 跨栏拖放宿主（0.1.27 t20）。`null` = 不接拖放（既有单测 / `@Preview` 零改动）。
     *
     * ## 本栏要向它登记什么
     *
     * 用户原话：「两栏向它登记**可见行**的稳定 ID、图标/名称、栏 ID、**行边界**和可投放目录。」
     *
     * ⇒ 本栏负责（host 不自己量布局，它不知道 `LazyColumn` 里有什么）：
     * 1. **每一可见行的边界**（`boundsInWindow()` **减去 host 的窗口原点** ⇒ host 局部像素）
     * 2. **本栏当前目录**（可投放目标 —— 用户判据 4：目标永远是"该栏当前目录"）
     */
    dragHost: CrossPaneDragHost? = null,
    /** host 在窗口里的原点（把行边界从窗口坐标换算到 host 局部坐标用）。 */
    hostOriginInWindow: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Zero,
    /**
     * 列表是否**允许用户滚动**（0.1.35 t63，用户第 1 条后半）。
     *
     * ## 用户原话
     *
     * > 「还有拖动后文件区域**不要跟随上下滑动**」
     *
     * 拖动时手指在列表上移动，若列表跟着滚，用户读到的就是"副本在原地、内容在流"
     * —— 目标行会从手指下面滑走。
     *
     * ## ⚠️ 为什么必须由**调用方**传入，而不是本栏自己读 `dragHost.isDragging`
     *
     * 两个理由：
     * ① `dragHost` 在这里是**可空**的（单测 / `@Preview` 传 `null`）⇒ 自己读要处理 null；
     * ② 更重要的是**语义**：`BrowserPane` 是"栏"，它不该知道"全局拖动规则"；
     *    拖动是 host 的概念。由调用方把结论传进来，本栏只负责照做。
     *
     * ## 默认 `true`
     *
     * 既有调用点（单测 / 预览 / 其它宿主）不传 ⇒ 行为**一字不变**。
     * 生产路径由 `DualPaneBody` 传 `!dragHost.isDragging`。
     */
    scrollEnabled: Boolean = true,
    /** 0.1.71：原地重命名会话（由 `BrowserScreen` 持有；`null` = 没有正在改名的行）。 */
    inlineRename: InlineRenameTarget? = null,
    inlineRenameState: TextFieldState? = null,
    onInlineRenameCommit: (() -> Unit)? = null,
    onInlineRenameBounds: ((androidx.compose.ui.geometry.Rect?) -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val active = state.isActive(slot)

    /**
     * **当前被长按的那一行的窗口矩形**（D5 修复）。
     *
     * ## 为什么需要它
     *
     * `DragSession.onRelease` 在"原地松手 ⇒ 弹原文件菜单"这条分支上需要一个锚点
     * （菜单从这一行"长出来"）。而松手发生在**整栏级**的 `pointerInput` 里 ——
     * 那里**不知道是哪一行**（行是 `LazyColumn` 的子项）。
     *
     * ⇒ 长按时把那一行的矩形记在这里，松手时读回来。
     *
     * ## 为什么用可变持有器而不是参数
     *
     * `pointerInput` 的 lambda 在 `remember` 里，捕获的是**创建时**的变量。
     * 用 `remember { mutableStateOf(...) }` 可以跨重组读到最新值。
     *
     * ⚠️ 这是"栏级手势"与"行级数据"之间**唯一**的桥 —— 写清是为了让下一个人
     * 知道**不要在别处再存一份**（两份会漂）。
     */
    val dragRowAnchorHolder = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf<androidx.compose.ui.geometry.Rect?>(null)
    }
    /**
     * 本栏在**窗口坐标**里的原点（D9 配套）。
     *
     * ## 为什么需要它
     *
     * `change.position` 是**本 PointerInput 节点的局部坐标**，而
     * `DropZone.fileArea` 来自 `boundsInWindow()`（**窗口坐标**）。
     * ⇒ 判"松手落在哪一栏"之前，必须 `局部 + 本栏原点 = 窗口`。
     *
     * 少了这一步 ⇒ 落点判据恒 false（面板永不弹），**而它在两栏都从 (0,0) 起的布局里看起来是对的**
     * —— 这正是"坐标系搞错"最难查的地方。
     */
    val paneOriginInWindow = androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(androidx.compose.ui.geometry.Offset.Zero)
    }
    val dragRowAnchor: (Slot) -> androidx.compose.ui.geometry.Rect? = { targetSlot ->
        if (targetSlot == slot) dragRowAnchorHolder.value else null
    }
    // **列表的视觉身份**在 1.7.0 从「已加载的目录」改成了「该画哪个页面」——
    // 见下面 `visualLocation` 的整段说明。这里不再直接读 `loadedLocation`：
    // 转场期间两页并存，一个位置变量表达不了。

    // 「两张白卡片浮在浅灰底上」—— MIUI 设置页的基本层级：
    //   激活栏   surfaceContainer (浅色 #FFFFFF / 深色 #232428) —— 正在操作的这张卡
    //   非激活栏 surfaceVariant   (浅色 #F8F9FB / 深色 #1D1E23) —— 稍旧一点的卡
    // 两者都是卡片、都有圆角，色差只有 7/255：切换时读得到"换了张纸"，但静态看过去
    // 两栏仍是同一种材质，不会切成一灰一白的生硬色块。
    //
    // 方向必须是「激活的更亮」—— 上一版反着来（激活栏铺 #E8E8E8 灰块，比非激活栏还暗），
    // 等于半个屏幕糊了一层脏灰，正是用户说「没有小米的感觉」「廉价」的直接原因之一。
    val containerColor = animateColorAsState(
        targetValue = if (active) colors.surfaceContainer else colors.surfaceVariant,
        animationSpec = Motion.stateChange(),
        label = "paneContainerColor",
    )
    val contentShift = animateDpAsState(
        targetValue = if (active) 0.dp else 1.dp,
        animationSpec = Motion.stateChange(),
        label = "paneContentShift",
    )
    /**
     * 下拉刷新指示器是否要显示。
     *
     * ## 1.1.0 用户第 ⑧ 条：「取消两栏顶部那条蓝色加载动画，统一用下拉刷新动画」
     *
     * 改前每栏顶端有一条 `LinearProgressIndicator`（品牌蓝、2dp 高、420ms 推进），
     * 它在**进目录 / 回退 / 同步 / 下拉**四种场景里各出现一次；而下拉刷新本身又有一套
     * 圆环动画。于是同一栏里存在**两种**告诉用户"在忙"的语言，而且那条蓝条是唯一
     * 横贯整栏宽度、又正好压在最上边的元素 —— 视觉上最抢眼、语义上最含糊
     * （它不说明"能下拉"这件事）。
     *
     * 现在只有一种：**下拉刷新那套圆环 + 文案**。它由两个来源驱动，取并集：
     * 1. `state.isRefreshing(slot)`：下拉 / 小悬窗「刷新」**真的在刷新**这一栏；
     * 2. `loadingChromeVisible`：进目录 / 回退 / 同步这类"整栏换目录"的读取，
     *    **且这次加载已经超过 0.5s**（1.7.1 用户第 ⑥ 条）。
     *
     * ## 延迟窗口：180ms → **500ms**（1.7.1 用户第 ⑥ 条）
     *
     * 用户原话：
     *
     * > 「进入文件夹时如果加载时间低于 0.5s 不显示刷新动画」
     * > 「**文件夹进入动画要显示，不显示的是刷新动画**」
     *
     * 1.1.0 用 180ms 是为了"短读取不闪一下"。但实测原生通道进一个几百项的目录
     * 常在 **200~450ms** 之间 —— 180ms 的窗口在这个量级里会让圆环"冒头 → 旋转半圈
     * → 缩回"，正是用户说的"刷新动画"。0.5s 之后才展开，短读取整段**一帧都不出现**
     * 指示器与骨架（用户只看到列表换了一次 + 那次 180ms 推入），只有真的慢
     * （特权通道冷启动、几千项的目录）才会看到它完整地展开 → 旋转 → 收起。
     *
     * ⚠️ 这个延迟**只管骨架 / 指示器**，`visualLocation`（转场目标）不受影响 ——
     * 见下面 `skeletonVisible` 那一整段。
     *
     * ## 为什么不会闪（关键）
     *
     * 两类来源都落到**同一个** `PullToRefreshState` 上：Miuix 的
     * `showRefreshing()` 从当前 `dragOffset` 连续地弹到阈值、`finishRefreshing()`
     * 从当前高度连续地收回，两者都走同一根弹簧。所以
     * "下拉松手触发刷新" → "读完了" → "收回去"是**一条**连续的曲线，
     * 中间不会出现第二次展开或高度跳变。实测三种场景的逐帧高度见
     * docs/T3-UI-FINE-TUNE.md §8。
     */
    val pane = state.pane(slot)
    val pullState = rememberPullToRefreshState(refreshThreshold = Motion.PullRefreshThreshold)
    // 下拉刷新圆环的驱动见下方 `indicatorActive`（1.7.1 起并入了 0.5s 闸门）。

    // ── 1.7.0 用户第 ③ 条：**点击文件夹立刻进入** ───────────────────────────
    //
    // ## 用户原话（逐句对应到下面三个变量）
    //
    // > 流畅优化，优化打断动画，确保动画完整不被打断，**点击文件夹立刻进入**，
    // > **进入后加载完成就完成**，**没完成就显示刷新动画等加载**，
    // > **加载出文件时间就立刻显示**，大小可以等加载出来后再加上
    //
    // ## 改前的机制与它的代价
    //
    // 1.6.1 的 `AnimatedContent(targetState = loadedLocation)` 挂在**已加载**目录上。
    // 这是 0.8.0 为「闪两次」定下的：`expected`/`location` 二选一必须等数据到手。
    // 代价是**转场与 I/O 串行**：点下文件夹 → `list()` 在跑 → 界面一帧都不动
    // → 数据回来 → 才播一次 180ms 推入。原生通道 8~40ms 勉强看不出来，
    // 特权通道冷启动 / 几千项的目录要 300ms+，用户看到的是「点了没反应，
    // 然后突然换了一屏」—— 就是本轮第 ③ 条说的那句「点击文件夹立刻进入」。
    //
    // ## 现在：**转场与数据解耦**
    //
    // | 变量 | 含义 | 谁写 |
    // |---|---|---|
    // | [visualLocation] | **该画哪个页面**（转场目标） | 点下那一帧由 `expect()` 立刻写 |
    // | `contentReady` | 这个页面的内容到了没有 | `pane.location == visualLocation` |
    // | `loading` | 这个页面还在读 | `pane.loading` |
    //
    // 于是点下文件夹的那一帧：
    // 1. `visualLocation` 立刻变成新目录 ⇒ `AnimatedContent` **当帧**开始 180ms 推入；
    // 2. 新页面还没有内容 ⇒ `PaneList` 画**骨架行**（图标 + 名字位 + 大小位），
    //    同时超过 180ms 还没读完就展开下拉刷新圆环（`indicatorActive`）；
    // 3. 数据回来 ⇒ `pane.location` 追平 `visualLocation`，`contentReady` 变 true，
    //    **同一个页面**里把骨架换成真行 —— 不再有一次转场（用户说的
    //    「加载完成就完成」）。
    //
    // ## 为什么这不会退回 0.8.0 修掉的「闪两次」
    //
    // 0.8.0 那个 bug 的形状是：**新目录标题 + 旧目录内容**同屏，然后内容再换一次。
    // 现在的新页面在数据到达前**没有任何旧内容**（只有骨架），数据到达后内容
    // 原地替换 —— 任何一帧里「页面标识」与「内容」都不矛盾，用户看到的是一次
    // 推入 + 一次填充，而不是两次换页。
    val visualLocation = pane.expected ?: pane.location ?: state.current(slot)
    val contentReady = pane.location == visualLocation
    val loadingVisual = pane.loading && !contentReady

    // ── 0.1.62：转场目标与"新页首屏行"错开，避免把 13 行的组合尖峰砸进动画里 ────
    //
    // 之前 `AnimatedContent` 的 targetState 直接挂 [visualLocation]：点下文件夹当帧
    // 推入开始，目录读取（实测 36~45ms）返回时新页的一个 LazyColumn 在动画中途一次性
    // 组合 13 行 FileRow（模拟器 recompose 15~23ms + 每行 produceState / 主题读取），
    // 于是滑动中间掉一帧；紧接动画结束那帧又要卸载旧页 13 行（onForgotten 5~14ms）。
    //
    // 现在分两段：
    // 1. 点击后最多等 [Motion.DirectoryEnterGraceMillis] 让**快目录**先把数据拿到
    //    （数据一到，`pane.location` 变 ⇒ 本 effect 重启并立刻放行），随后新页带着
    //    完整列表开始推入；慢目录超过宽限仍立即开始推入（不回到"点了没反应"）。
    // 2. 若数据在推入途中才到（`slideActive` 的 180ms 内），新页先保持只有「..」，
    //    等推入结束那一帧才把真行放出来（`suppressEntryReveal`）—— 重组合落在静止
    //    画面，不落在运动帧上。
    var animatedLocation by remember { mutableStateOf(visualLocation) }
    var slideActive by remember { mutableStateOf(false) }
    // 只有"推入开始时数据还没到"的页面才需要把真行压到推入结束再显示；
    // 快目录（宽限内数据已到）让完整列表直接随推入滑入，不在结尾凭空跳出。
    var deferEntryReveal by remember { mutableStateOf(false) }
    LaunchedEffect(visualLocation, pane.location) {
        val target = visualLocation
        if (animatedLocation == target) return@LaunchedEffect
        // 还没拿到目标目录：最多宽限一小段；期间数据一到 key 变化会取消并重启本 effect。
        if (pane.location != target) {
            delay(Motion.DirectoryEnterGraceMillis)
        }
        deferEntryReveal = pane.location != target
        slideActive = true
        animatedLocation = target
    }
    LaunchedEffect(animatedLocation) {
        if (!slideActive) return@LaunchedEffect
        // +16ms：确保内容在 DirectoryPushHost 推入帧结束后才放出（宁可停在静止画面一帧）。
        delay(Motion.DirectoryPush.toLong() + 16L)
        slideActive = false
    }

    // 转场开始的**时间点**（诊断 / 验收用）。
    //
    // 与 `skeletonVisible` 的 500ms 闸门**无关**：这条日志在 `visualLocation` 一变就
    // 打出来，也就是"点下文件夹的那一帧"。逐帧验收时用它对齐 `screenrecord` 的
    // `input tap` 时间戳，证明**转场没有被打上延迟**（用户第 ⑥ 条纠正后的口径：
    // 「文件夹进入动画要显示，不显示的是刷新动画」）。
    LaunchedEffect(visualLocation) {
        PrivilegeLog.debug(
            "PaneAnim",
            "转场目标 → " + slot.badge + " " + visualLocation + "（当帧开始推入，不受 0.5s 闸门影响）",
        )
    }

    // ── 1.7.1 用户第 ⑥ 条：加载**低于 0.5s** 时不显示「刷新动画」 ─────────────
    //
    // ## 用户原话（两次，第二次是对第一次的纠正）
    //
    // > 「进入文件夹时如果加载时间低于 0.5s 不显示刷新动画」
    // >
    // > 「**文件夹进入动画要显示，不显示的是刷新动画**」
    //
    // 也就是说这里有一对**必须分开**的东西：
    //
    // | 元素 | < 0.5s | ≥ 0.5s | 由谁控制 |
    // |---|---|---|---|
    // | 180ms 推入转场 | **照常显示** | 照常显示 | `visualLocation`（点击当帧就变） |
    // | 骨架行 / 「正在加载…」 | **不显示** | 显示 | `skeletonVisible`（本段） |
    // | 下拉刷新圆环 | **不显示** | 显示 | `indicatorActive`（读 `skeletonVisible`） |
    //
    // ⚠️ **绝不能**把这个延迟套到 `visualLocation` 上 —— 那等于回到 1.6.1
    // 「点了没反应，然后突然换了一屏」，与 1.7.0 第 ③ 条「点击文件夹立刻进入」直接冲突。
    //
    // ## 三条实现要求（缺一条就会"闪一下"或"永不出现"）
    //
    // 1. **按 `visualLocation` 重置计时**：换一个目录就是新的一次加载，不能沿用上一个的
    //    剩余时间（否则连点两个文件夹时第二个可能一帧都不等就画骨架）。
    //    用 `remember(visualLocation)` 天然满足。
    // 2. **内容一到就取消**：`contentReady` 也是 `LaunchedEffect` 的 key ——
    //    它变 true 时旧协程被取消、新协程立刻把 `skeletonVisible` 拉回 false。
    //    ⚠️ 光靠 key 还不够：从启动到 `delay(500)` 返回之间，`contentReady` 的**快照**
    //    可能是旧的，所以醒来后再**实读一次**当前已加载目录（见下面那段 `if`）——
    //    否则会出现"0.3s 时内容已经到了，0.5s 时又把骨架设成可见"（= 内容闪成骨架）。
    // 3. **写 `skeletonVisible` 不会让 effect 重跑**：它的两个 key（`visualLocation` /
    //    `contentReady`）都没变，写入只驱动一次重组；`if (skeletonVisible) return`
    //    这道守卫再兜一层，防止任何未来的 key 变化让计时从头再来。
    var skeletonVisible by remember(visualLocation) { mutableStateOf(false) }
    LaunchedEffect(visualLocation, contentReady) {
        if (contentReady) {
            // 内容已经到了：骨架必须立刻消失（包括"已经显示过"的情况 —— 例如慢加载
            // 之后又换回一个缓存目录）。
            if (skeletonVisible) skeletonVisible = false
            return@LaunchedEffect
        }
        if (skeletonVisible) return@LaunchedEffect
        delay(Motion.SkeletonGateDelay)
        // 醒来后**实读**当前已加载目录：等待期间内容到达 ⇒ 不许再把骨架点亮。
        val loadedNow = state.pane(slot).location
        val stillWaiting = loadedNow != visualLocation
        if (stillWaiting) skeletonVisible = true
    }
    /** 骨架 / 「正在加载…」/ 刷新圆环是否允许出现（= 这次加载已经超过 0.5s）。 */
    val loadingChromeVisible = loadingVisual && skeletonVisible

    /**
     * 下拉刷新圆环是否要展开（见上面那段文档）。
     *
     * 两个来源取并集：**真的在刷新**（下拉 / 小悬窗）立即展开；
     * **换目录的读取**要等 0.5s 闸门放行（[loadingChromeVisible]）。
     */
    val indicatorActive = state.isRefreshing(slot) || loadingChromeVisible

    // ── 错峰进场的「窗口」提升到这里（AnimatedContent 之外），0.8.0 ──────────────
    //
    // 用户原话：「文件夹点击后会迅速闪两下（应该是那个动画两下）然后才显示文件，
    // 修复（动画一下）」。
    //
    // ## 为什么必须提到这一层
    //
    // `AnimatedContent` 的 content lambda 是按 targetState 分实例的：换一个目录就新建
    // 一棵子树，里面的 `remember` 是**全新的**。原来 `revealActive` 就写在 `PaneList`
    // 里面（= content lambda 内），于是**每次换目录都会重新置 true**，前 5 行重新按
    // 0/18/36/54/72ms 错峰淡入。
    //
    // 结果是一次点击出现**两段动画**：
    //   ① 容器转场把旧列表淡出（约 130ms）
    //   ② 新列表**逐行**浮现（错峰 72ms + 弹簧，约 200~300ms）
    // 60fps 逐帧实测（改前，`docs/T2-BROWSER-080.md` §2）：第 20 帧整栏 ink 掉到 0.5%
    // （近空白），随后第 25/26/27/28 帧分别是第 0/1/2/3 行依次出现 —— 正是这两段。
    //
    // 现在这个 `introPlayed` 挂在 **BrowserPane** 上（`AnimatedContent` 之外），
    // 只在这一栏**第一次真的显示出内容**时播一次错峰；之后每次换目录都只由容器
    // 转场表达，**不再逐行重播**。
    var introPlayed by remember { mutableStateOf(false) }
    val paneHasContent = state.pane(slot).entries.isNotEmpty()
    LaunchedEffect(paneHasContent) {
        if (!paneHasContent || introPlayed) return@LaunchedEffect
        // 窗口长度 = 最大错峰延迟 + 一次淡入 + 余量。
        delay(Motion.staggerDelayMillis(Motion.StaggerMaxIndex).toLong() + Motion.ContentFade + 80L)
        introPlayed = true
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            // ── D9（0.1.26）：把**本栏文件区**的窗口坐标矩形上报给宿主 ──────────
            //
            // ## 为什么必须在这里写
            //
            // 判据 4「只在另一栏文件区松手才弹面板」需要**两栏的矩形**才能判，
            // 而栏自己只知道自己的布局 ⇒ 必须上报给宿主的 map。
            //
            // ## ⚠️ 用 `boundsInWindow()`，不是局部坐标
            //
            // `DropZone.fileArea` 的 KDoc 写明是「**窗口坐标**矩形」，
            // 而松手点来自 `change.position`（**局部坐标**）——
            // ⇒ 两者必须换算到同一坐标系，否则判据恒 false。
            // 见 `parsePointerToWindow()` 的说明。
            //
            // ## ⚠️ 而这一行曾经**不存在**（D9）
            //
            // 注释承诺"由两栏在 `onGloballyPositioned` 里上报"，而那段代码从未写。
            // ⇒ map 恒空 ⇒ 面板永不弹。由 `DropFileAreaWiringGuardTest` 守住。
            .onGloballyPositioned { coords ->
                val windowRect = coords.boundsInWindow()
                // ⚠️ **只在值真的变了时才写**（0.1.26 D9 配套）。
                //
                // `onGloballyPositioned` 在**每次布局**都会调用，而 `SnapshotStateMap.put`
                // 与 `MutableState.value =` 都会**记录一次快照写** ⇒ 触发重组 ⇒
                // 若布局因此变化，就形成「布局 → 写状态 → 重组 → 布局」的循环。
                //
                // **即使在值相同时也写**（Compose 的 SnapshotStateMap 不按值去重），
                // 所以这里必须自己判等 —— 这是"每帧回调里写可观察状态"的固定动作。
                if (dropFileAreas?.get(slot) != windowRect) {
                    dropFileAreas?.put(slot, windowRect)
                }
                // ⭐ t20：登记**可投放目标** = 本栏的**当前目录**（用户判据 4）。
                //
                // ## 为什么登记"目录"而不是"行"
                //
                // 用户原话：「落在目标栏某个**文件夹行**上，目标仍是**该栏当前目录**，
                //            **不擅自投进那一行**。」
                // ⇒ host 的 `targetAt()` 只查 `dropTargets`（目录），**完全不知道行** ——
                //   于是"不擅自投进那一行"**结构上成立**（不是靠记得不去查行）。
                //
                // ## 为什么在这里登记
                //
                // 这里已经有 `windowRect`（本栏文件区的窗口矩形），减一次 host 原点即可。
                // ⚠️ 而"当前目录"来自 `state.current(slot)` —— 它变化时本栏会重组
                //（`page`/`contentReady` 都跟着变）⇒ 这个 `onGloballyPositioned` 会重跑。
                dragHost?.registerDropTarget(
                    CrossPaneDragHost.DropTarget(
                        paneId = slot,
                        directory = state.current(slot),
                        directoryLabel = state.slotLabel(slot),
                        fileAreaInHost = androidx.compose.ui.geometry.Rect(
                            left = windowRect.left - hostOriginInWindow.x,
                            top = windowRect.top - hostOriginInWindow.y,
                            right = windowRect.right - hostOriginInWindow.x,
                            bottom = windowRect.bottom - hostOriginInWindow.y,
                        ),
                    ),
                )
                val origin = androidx.compose.ui.geometry.Offset(windowRect.left, windowRect.top)
                if (paneOriginInWindow.value != origin) {
                    // 同时记下本栏在窗口里的原点 —— 把 `change.position`（局部）换算成窗口要用它。
                    paneOriginInWindow.value = origin
                }
                // ⚠️ 临时诊断（v4 验收后删）：**投放区到底有没有被登记**。
                //
                // 为什么值得单独加这一条：v4 若拖放仍不弹，"`dropFileAreas` 有没有被写入"
                // 是**最关键的一格** —— 它是 D9 那个缺陷的直接证据，也是落点判定的输入。
                // 没有它，v4 失败后我们要**多跑一轮出包+装机**才能知道。
                //
                // 0.1.59 性能：这里原来每个布局回调都拼一次字符串并写 logcat。
                // 拖放登记已稳定，诊断日志删除（`DragDiag` 只在手势事件里保留）。
            }
            // 只收窄靠中间的一侧。投放区域仍覆盖整栏，拖动跨过中缝时可连续命中。
            .padding(
                start = if (slot == Slot.LEFT) Dimens.paneCardInset else Dimens.paneGutter / 2,
                end = if (slot == Slot.RIGHT) Dimens.paneCardInset else Dimens.paneGutter / 2,
                top = Dimens.paneCardInset,
                bottom = Dimens.paneCardInset,
            )
            .clip(RoundedCornerShape(Dimens.paneCardCornerRadius))
            .drawBehind { drawRect(containerColor.value) }
            // 「碰触即激活」：手指**按下**的瞬间就切换激活槽，不等抬起。
            //
            // 为什么不是 `.clickable { activate(slot) }`：`clickable` 要等按下 + 抬起
            // 才回调 onClick，用户按住右栏不放时左栏还亮着，要等松手才换 —— 而双栏
            // 的语义是"我现在操作的是这一栏"，按下的那一刻就该立刻表态。
            //
            // 实现三要点（少一条就会打断别的交互）：
            // 1. **Initial pass**：`awaitPointerEvent(PointerEventPass.Initial)` 在子节点
            //    之前拿到 down，因此是"立刻"激活，没有 Miuix `Card` 按压反馈那层延迟；
            // 2. **不消费**：这里只读 `event.changes`，既不 `consume()` 也不返回 true，
            //    事件继续流向子节点 —— 文件行 / 「..」/ 滚动 / 下拉刷新全部照常；
            // 3. **只认「按下」那一个边沿**：`changedToDownIgnoreConsumed()` 只在
            //    "由无触点变成按下"时返回 true，按住期间的 move / up / 多指都不算，
            //    因此不存在"滑一下被反复激活"或"滚动被拦"的可能；而且循环**永不
            //    return**（手势结束后继续等下一次按下），不会因为返回而失效。
            //
            // 幂等由 [BrowserState.activate] 保证（已激活时直接 return，不写状态、
            // 不触发重组），所以按住同一栏、或在一栏里连续操作，都不会有多余刷新。
            .pointerInput(slot, state) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (dragHost?.isDragging != true && event.changes.any { it.changedToDownIgnoreConsumed() }) {
                            state.activate(slot)
                        }
                    }
                }
            }
            // 触摸由上面的 pointerInput 接管，但**无障碍节点不能丢**：读屏软件没有
            // "触摸按下"这个概念，只能靠语义树里的 onClick 动作进入这一栏。这里补一份
            // 纯语义的 onClick（只响应无障碍动作，不参与触摸分发），并带上 role=Tab
            // 与 selected，读屏用户听到的就是"第几个标签页、是否已选中"。
            .semantics {
                role = Role.Tab
                selected = active
                onClick(label = "激活此栏") {
                    state.activate(slot)
                    true
                }
            },
    ) {
        // 0.1.83：多选模式的计数改由信息栏展示（「已选 N 项」），
        // 不再在栏顶插入「已选 N/M」行，避免进入/退出多选时列表整列跳动。
        Box(
            // weight 而不是 fillMaxSize：栏头是固定高度，剩余空间才交给列表，
            // 否则列表会按整栏高度测量、把底部内容顶出可视区。
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .graphicsLayer { translationY = contentShift.value.toPx() },
        ) {
            PullToRefresh(
                isRefreshing = indicatorActive,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
                pullToRefreshState = pullState,
                // 用户第 ⑦ 条「下拉触发的那个动画，往下挪一点点」：
                //
                // Miuix 的 `RefreshHeader` 是 `[圆环][「下拉刷新」文字]` 的 Column，
                // 圆环贴着 header 顶端（画布内圆心在 `circleSize/1.8` 处）—— 它离
                // 顶栏/分隔线只有几像素，读起来像"贴在边上"。库没有"指示器内边距"
                // 参数，但 `contentPadding.top` 恰好只作用于 header 的 `offset`
                // （`headerModifier = Modifier.offset { contentPadding.top }`），
                // **不动列表**（列表位置由 header 的测量高度决定，与 offset 无关）。
                //
                // 8dp = 21px 是实测取舍：header 满高 `circleSize + 36dp = 56dp`，
                // 圆环 20dp + 文字（6dp 间距 + 约 19dp）合计 45dp，再往下 8dp 仍在
                // 56dp 之内 ⇒ **不会压到列表第一行**，也不会把指示器推到内容区里去。
                contentPadding = PaddingValues(top = Motion.PullIndicatorTopInset),
                // 触发阈值（用户第 ⑥ 条）：0.25 → 0.33，手指需要拉 84dp → 116dp 才触发。
                // 见 `rememberPullToRefreshState(refreshThreshold = ...)` 那一行的说明。
                refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新", "刷新完成"),
            ) {
                // 进目录 / 回退 / 同步时整列做一次位移 + 缩放，只暗示方向。
                // 方向由「新页从哪一侧进来」表达：进入子目录从右进、返回上级从左进。
                //
                // ## 0.8.0：**唯一**的换目录动画（用户要的「动画一下」）
                //
                // 用户说"闪两下 / 动画两下"。60fps 逐帧测出来的是**两段**：
                // ① 这里的容器 crossfade（旧列表淡出 + 新列表淡入）
                // ② `PaneList` 里每行的错峰进场（0/18/36/54/72ms，且**每次换目录重播**）
                //
                // ② 的窗口已提到 [BrowserPane] 外层（`introPlayed`），换目录时不再重播。
                //
                // ## 为什么连 `fadeIn` 也去掉（因为"淡出 + 淡入"本身就是两次变化）
                //
                // 只去掉 ② 之后仍测到**中间一帧整栏只剩底色**：旧内容淡出到 ~0 与新内容
                // 淡入到 ~0 在时间轴上交叉，那一瞬间两条 alpha 曲线**同时**接近 0
                // （实测 `ink%` 从 2.0 掉到 0.09，见 `docs/T2-BROWSER-080.md` §2）。
                // 用户看到的"闪"就是这个——它不读作"一次转场"，读作"内容没了又回来"。
                //
                // 所以这里改成**不透明的推入（opaque push）**：
                // - 新内容**不做 fadeIn**，并且**自己铺一层与卡片同色的底**（见下方
                //   `Modifier.background(containerColor)`）。它在 `DirectoryPushHost` 中
                //   后绘制，所以从第一帧起就**盖住**旧内容；
                // - 旧内容仍淡出（`ContentFade / 3` ≈ 87ms），但它已经被新内容遮住，
                //   只在推入还没盖到的边缘露出——**任何一帧都有可读内容**；
                // - 位移（`full / 14`）与缩放（`DirectoryShiftScale`）保留，方向感一点
                //   没丢，只是不再靠 alpha 表达。
                //
                // **那层底是这条修法的关键**：`PaneList` 自己画的是透明列表，卡片底色
                // 由外层 `Column.background(containerColor)` 提供。若不给新内容铺底，
                // 推入时新旧两列表会**叠影**（实测帧里能看到两套文件名重在一起），
                // 那比闪一下更糟。底色取同一个 `containerColor` 令牌，静止时与卡片完全同色。
                DirectoryPushHost(
                    // target 走 `animatedLocation`（在上面的宽限 effect 里与 `slideActive`
                    // 同帧更新），而不是直接挂 `visualLocation`：快目录等数据到手再开始推入；
                    // 慢目录最多等宽限时间后照常推入。
                    target = animatedLocation,
                    forward = ::forwardTransition,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .drawBehind { drawRect(containerColor.value) },
                    ) {
                        // `revealActive` 只在「本栏第一次显示出内容」的那 ~400ms 里为 true。
                        // 为 false 时 `FileRow` **不建**进场动画、**不挂** graphicsLayer
                        // （见 `rememberItemReveal` / `itemRevealLayer`）—— 滚动期间每行零图层。
                        //
                        // 1.7.0：`page` 是这一页代表的位置。只有它**就是**当前已加载目录时
                        // 才画真内容；否则画骨架（数据还没到）。这样新页面从第一帧起
                        // 就不是空白 —— 用户看到的是"文件夹已经在打开了，里面正在加载"。
                        PaneList(
                            slot = slot,
                            state = state,
                            revealActive = !introPlayed,
                            page = page,
                            contentReady = page == pane.location,
                            // 推入途中才到的数据先不画真行：把 13 行的组合留到静止画面。
                            suppressEntryReveal = slideActive && deferEntryReveal && page == animatedLocation,
                            loading = pane.loading,
                            // 1.7.1 第 ⑥ 条：骨架 / 「正在加载…」也要过 0.5s 闸门。
                            // `loadingChromeVisible` = 「这次加载还没完成**且**已经等了 0.5s」，
                            // 因此小目录（< 500ms）进入时**一帧骨架都不会出现**。
                            loadingChrome = loadingChromeVisible,
                            directorySizes = directorySizes,
                            scrollMemory = scrollMemory,
                            onEntryLongPress = onEntryLongPress,
                            dragRowAnchorHolder = dragRowAnchorHolder,
                            dragHost = dragHost,
                            hostOriginInWindow = hostOriginInWindow,
                            scrollEnabled = scrollEnabled,
                            inlineRename = inlineRename,
                            inlineRenameState = inlineRenameState,
                            onInlineRenameCommit = onInlineRenameCommit,
                            onInlineRenameBounds = onInlineRenameBounds,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 目录切换的方向判定：新路径比旧路径更深 = 前进（从右进），更浅 = 返回（从左进），
 * 同深度（如面包屑横跳、同步）按"前进"处理——视觉上始终是"新内容推入"。
 */
private fun forwardTransition(from: FileLocation, to: FileLocation): Boolean {
    val fromDepth = PathBreadcrumb.split(from).size
    val toDepth = PathBreadcrumb.split(to).size
    return toDepth >= fromDepth
}

/**
 * 栏内列表本体：每个目录一份独立的滚动状态（进目录自然回到顶部）。
 *
 * @param revealActive 是否允许**首屏错峰进场**。由 [BrowserPane] 的 `introPlayed`
 *   决定，只有这一栏第一次显示出内容时为 true；之后换目录**不再重播**（见
 *   [BrowserPane] 里 `introPlayed` 的说明与 `docs/T2-BROWSER-080.md` §2）。
 * @param page 这一页（`AnimatedContent` 的 content 参数）代表的位置。**不是**
 *   `state.loadedLocation(slot)`：转场期间两者的「出」那一页是旧目录、
 *   「进」那一页是新目录，而 `loadedLocation` 只有一个值。
 * @param contentReady [page] 的内容是否已经到位（= `page == pane.location`）。
 *   `false` 时画骨架行，绝不画别的目录的内容。
 * @param loading 是否仍在读取（决定骨架是"加载中"还是"空/错误"）。
 * @param loadingChrome 是否允许画**加载骨架**（`loading: Boolean` 的 0.5s 闸门版本）。
 *   1.7.1 用户第 ⑥ 条：「进入文件夹时如果加载时间低于 0.5s 不显示刷新动画」。
 *   `false` 时**一帧骨架都不画** —— 这一页只显示「..」行（那是路径派生出来的
 *   **真内容**，不是占位），等数据到达后原地换成真行。
 *   上层已经把它与 [loading] 做过与运算（`loadingChromeVisible`），这里只需照用。
 */
@OptIn(ExperimentalScrollBarApi::class)
@Composable
private fun PaneList(
    slot: Slot,
    state: BrowserState,
    revealActive: Boolean,
    page: FileLocation,
    contentReady: Boolean,
    suppressEntryReveal: Boolean = false,
    loading: Boolean,
    loadingChrome: Boolean,
    directorySizes: DirectorySizeCache,
    scrollMemory: BrowserScrollMemory,
    /**
     * 长按条目 → 记录"哪一栏的哪一条 + 锚点矩形"（0.1.24 t5）。
     *
     * 默认 `null`：`BrowserPane` 的 `@Preview` 与单测不受影响。
     * 真正的接线在 `BrowserScreen`（它把这个回调落到 `BrowserState` 上）。
     *
     * ⚠️ 多选态下**不接**：勾选已经由点按负责，长按再弹菜单会让"勾了三项后
     * 长按某一项"的语义含混（是删这三项，还是只删长按那条？）。
     */
    onEntryLongPress: ((Slot, FileEntry, androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    /** 拖放会话（t14 ②）；`null` = 未接拖放（长按走旧路径直接弹菜单）。 */
    /** 被长按那一行的窗口矩形（D5：松手时 `onRelease` 要用它做菜单锚点）。 */
    dragRowAnchorHolder: androidx.compose.runtime.MutableState<androidx.compose.ui.geometry.Rect?>? = null,
    /** 跨栏拖放宿主（t20）；`null` = 不接。 */
    dragHost: CrossPaneDragHost? = null,
    /** host 的窗口原点（行边界换算用）。 */
    hostOriginInWindow: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Zero,
    /** 列表是否允许用户滚动（0.1.35 t63：拖动期间必须为 `false`）。默认 `true` 保持既有行为。 */
    scrollEnabled: Boolean = true,
    inlineRename: InlineRenameTarget? = null,
    inlineRenameState: TextFieldState? = null,
    onInlineRenameCommit: (() -> Unit)? = null,
    onInlineRenameBounds: ((androidx.compose.ui.geometry.Rect?) -> Unit)? = null,
) {
    val pane = state.pane(slot)
    // 滚动状态与「进度条」都只认**这一页**，不认"当前已加载目录"。
    //
    // 1.7.0 之前这里读的是 `state.loadedLocation(slot)`：转场期间两页共用同一个值，
    // 于是"进"的那一页在数据到达前拿到的是旧目录的滚动状态与内容。现在每页各自
    // 一份（`key(page)`），新页面在数据到达前是**空列表 + 骨架**，不会闪出旧内容。
    val location = page
    // 0.1.71：当前目录里被文件操作改过的条目名（品牌色高亮；刷新/换目录后清空）。
    val changedNames = state.changedNames(slot, location)

    // 【bug fix，非性能改动】滚动位置必须**跟着目录走**。
    //
    // 原来这里是 `rememberLazyListState()`，它按「组合槽位」记忆，与 location 无关：
    // 在 A 目录滚到第 300 项、进 B 目录再返回 A，列表**仍停在 300 项的位置**，
    // 而不是回到顶部。文件管理器换目录后回到顶部是基本预期（也是「进目录看到的是
    // 目录开头」这一语义的前提）。
    //
    // 用 `key(location)` 把「一份滚动状态」绑定到「一个目录」：换目录即换一份新的
    // LazyListState（初始位置 0）。返回上一级时是**新的一份**、同样从顶部开始，
    // 与用户预期一致（不是"恢复上次滚动位置"，那会让返回上级看起来像没刷新）。
    // ── 0.1.21（用户第四次）：滚动位置必须**活过设置页往返** ─────────────────────
    //
    // 1.7.2 修的是"设置页自己的滚动位置在进关于页后丢失"（提到导航层）。
    // 本轮发现**同一个缺陷的第四个受害者**，而且受害者是浏览器：
    //
    // | 时刻 | 左栏首项 | y |
    // |---|---|---|
    // | 上滚后（进设置前） | `26-12-04 07:16 0B` | ≈400 |
    // | 侧栏 → 设置 → 返回（3 次重复） | **`返回上一级`** | **377** ← 回到顶部 |
    //
    // 返回那一帧被揭开的浏览器整列从顶部重新开始 —— 与 1.7.2 那个 323px 跳
    // 是同一类观感问题（"转场平滑，但内容自己在跳"）。
    //
    // ## 为什么 `key(location)` 不够
    //
    // `key(location)` 只解决"同一个组合槽位在**不同目录**之间"的复用，它绑定的是
    // **本页面内部的重组**。但 `BrowserScreen` 在 `AppNavHost` 的 `AnimatedContent`
    // 里是**按路由整块回收**的 —— 进设置页时整棵子树离开组合，整个
    // `LazyListState` 对象被丢弃。返回时 `key(location)` 建的是**全新的一份**，
    // 初始位置 0。`key()` 在这里帮不上任何忙（它管的不是"跨页存活"）。
    //
    // ## 现在：页面销毁时把位置记进进程级保留区，重建时接管
    //
    // 与 [BrowserContentRetention]（存列表内容）同一个模式 —— 那里已经证明
    // "把纯数据留在进程级、页面重建时接管"比"把界面对象提到导航层"更干净
    // （`LazyListState` 带测量管线与 mutex，提到导航层会与 `@Preview` / 分屏宿主抢）。
    //
    // ⚠️ `remember` 的 **key 必须是 `location`**：一个目录一份位置。若不加 key，
    // 从 `/DCIM`（5 项）回到 `/Android`（300 项）会拿 DCIM 的位置去套 —— 那是
    // 另一种错，而且比"回到顶部"更难解释。
    // 加载中的占位列表会把非零索引夹回 0，退场页也不能用空列表覆盖历史位置。
    val searchTerm = if (contentReady) pane.keyword else ""
    val canRestore = contentReady && !suppressEntryReveal && pane.error == null && pane.directoryEntries.isNotEmpty()
    val previousItems = if (!contentReady) pane.entriesFor(location) else null
    val remembered = remember(location, canRestore, previousItems != null) {
        when {
            canRestore -> scrollMemory.resolve(scrollMemory.peek(slot, location), pane.directoryEntries, pane.previousLocation)
            previousItems != null -> scrollMemory.peek(slot, location)
            else -> null
        }
    }
    val directoryList = key(location, canRestore || previousItems != null) {
        rememberLazyListState(
            initialFirstVisibleItemIndex = remembered?.index ?: 0,
            initialFirstVisibleItemScrollOffset = remembered?.offset ?: 0,
        )
    }
    // Retain the original viewport separately so search cannot overwrite the directory's scroll history.
    val listState = if (searchTerm.isEmpty()) directoryList else key(location, searchTerm) {
        rememberLazyListState()
    }
    // 0.1.83：右滑多选的手势状态（一次只位移一行；状态挂在本页，换页自然重置）。
    val swipeSelectState = remember(listState) { RowSwipeSelectState() }
    val created = state.pendingCreated(slot, location)
    LaunchedEffect(listState, created, pane.listingRevision, pane.loading, contentReady) {
        if (created == null || !contentReady || pane.loading || state.current(slot) != location) return@LaunchedEffect
        val index = pane.entries.indexOfFirst { it.name == created }
        if (index < 0) return@LaunchedEffect
        val row = index + 1 // 第一行为“返回上一级”。
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == row && it.offset >= 0 &&
                it.offset + it.size <= listState.layoutInfo.viewportEndOffset }) {
            listState.scrollToItem((row - 2).coerceAtLeast(0))
        }
        state.creationShown(slot)
    }
    val temporarySelection = remember(dragHost, slot, dragHost?.selectionDragEntries) {
        dragHost?.temporarySelection(slot).orEmpty()
    }
    // 主指移动时只更新预览，列表只关心拖起的是哪一行。
    val liftedId by remember(dragHost, slot) {
        derivedStateOf { dragHost?.draggedRow?.takeIf { it.first == slot }?.second }
    }
    val marked = when {
        !contentReady -> emptySet()
        temporarySelection.isNotEmpty() -> temporarySelection
        pane.hasSelection -> pane.selectedIds
        else -> setOfNotNull(liftedId)
    }
    val outlines = remember(listState) { PaneOutlines() }
    val targetBands = remember(pane.entries, marked) { outlineBands(pane.entries, marked) }
    LaunchedEffect(outlines, targetBands) { outlines.moveTo(targetBands) }
    val outlineColor = MiuixTheme.colorScheme.primary
    // 目录大小统计的滚动闸门：滚动/惯性滑动期间不启动新的递归 statTree，
    // 避免初次启动一进来上下滑动时与列表 I/O 抢资源而掉帧。
    val scrollActive: () -> Boolean = remember(listState) { { listState.isScrollInProgress } }
    // 0.1.83：长按拖动已接管本次手势时，行右滑手势让路（避免长按拖动到右栏被误判成右滑多选）。
    val longPressActive: () -> Boolean = remember(dragHost) { { dragHost?.wasLongPressConsumed() == true } }
    // 0.1.83：把本栏滚动状态写进 PaneUiState（只在开始/停止变化时写），
    // 供信息栏目录大小统计在滚动期间暂停/取消递归扫描。
    LaunchedEffect(listState, state, slot) {
        snapshotFlow { listState.isScrollInProgress }.collect { active ->
            state.pane(slot).updateScrolling(active)
            if (!active && searchTerm.isEmpty() && canRestore && state.current(slot) == location) {
                scrollMemory.remember(slot, location, listState)
            }
        }
    }
    DisposableEffect(listState, state, slot) {
        onDispose { state.pane(slot).updateScrolling(false) }
    }
    // 离开组合（= 页面被路由换下）时记下位置。用 `DisposableEffect` 而不是
    // 每帧写入：滚动期间不需要持续记账，只有"要走了"这一刻的值有意义。
    DisposableEffect(slot, location, listState) {
        onDispose {
            if (searchTerm.isEmpty() && canRestore && listState.layoutInfo.totalItemsCount > 1) {
                scrollMemory.remember(slot, location, listState)
            }
        }
    }
    // 0.1.71：只对用户手指拖拽做轻微放大（1.15x），提升上下滑动灵敏度；不会影响下拉刷新。
    val lightweight = AppSettings.lightRendering
    val scrollSensitivityConnection = remember(listState) {
        fileAreaScrollConnection(listState)
    }

    // V1: 移除 contentAlpha（离屏图层）

    // 【0.8.0】错峰进场的窗口**不再**在这里（`LaunchedEffect(location)` + `revealActive`）。
    //
    // 原来那段代码每次 `location` 变化都会 `revealActive = true`，也就是**每次换目录
    // 都重播一次逐行进场**。但 `PaneList` 是在 `AnimatedContent` 的 content lambda 里
    // 组合的，换目录本身就是一次"整棵子树重建"，所以这段"重播"从来不只影响滚动 ——
    // 它和容器 crossfade 叠在一起，就是用户说的「闪两下 / 动画两下」。
    //
    // 现在窗口由 [BrowserPane] 的 `introPlayed` 管：只在这一栏第一次显示出内容时播一次。
    // `revealActive` 作为参数传进来，这里**只读**。

    // ── 列表行**不用** squircle 离屏 shader（1.1.0，反馈 ⑩ 性能修复）─────────────
    //
    // ## 为什么（实测数据，不是推测）
    //
    // Miuix 的 `Card` 背景链是 `Card → BasicCard → squircleSurface → squircleShaderMask`
    // （miuix-squircle 0.9.5-rc03 `SquircleBackground.kt:401-458`）。对**每一个** Card：
    //
    // ```
    // SquircleLayerElement      : graphicsLayer { compositingStrategy = Offscreen }
    // SquircleShaderMaskElement : drawRect + clipPath(四角) + BlendMode.DstIn
    // ```
    //
    // `fitsInOffscreenLayer` 只排除 >4096px 或 >4096×2160 的节点 —— 列表行 496×147
    // **远低于上限，因此每一行都真的建一个离屏 RenderNode**，没有一行走快速路径。
    // trace 里 `drawLayer [graphicsLayer] 496.0x147.0` 出现次数 = 可见行数（每栏 13 行）。
    //
    // ## 代价到底多少（A/B 实测，`docs/T2-RESUME-JANK.md` §9）
    //
    // 测的是「**切回后的第一帧**」—— 那一帧不重组、不测量，纯粹把整棵树重新录一遍绘制，
    // 所以它是"每行离屏图层"这份固定成本最干净的放大器。同进程内切换开关，8 对配对样本：
    //
    // | | 首帧耗时（中位） | `AndroidOwner:draw` |
    // |---|---|---|
    // | squircle ON（原状） | **90.93ms** | 34.19ms |
    // | squircle OFF（本改动） | **54.61ms** | 21.70ms |
    // | 差值 | **−36.3ms（−40%）** | −12.5ms |
    //
    // 8 对里 8 对方向一致（ON 更慢）。`allocateHelper`（约 32–34ms 的缓冲分配）**不受影响** ——
    // 它是 Surface 级别的固定成本，与行数无关，所以这 36ms 是净收益。
    //
    // ## 观感差异：16dp / 12dp 圆角下不可辨
    //
    // 关掉后库走它**自带的** fallback（同文件 230-234 行）：
    // `clip(RoundedCornerShape(r)) + background(color)` —— 正圆弧 vs 连续曲率（squircle）的
    // 差别只发生在四个角的曲率分布上；在本工程的行圆角（[Dimens.listItemSelectedCornerRadius]
    // = 12dp）与卡片圆角（16dp）下，两者肉眼无法区分。**圆角半径、颜色、尺寸一律不变。**
    //
    // ## 为什么作用域只圈在列表上
    //
    // 顶栏 / 底栏 / 弹窗的 squircle 与滚动帧预算无关（它们不随列表滚动重绘），
    // 保持原样可以把改动面压到最小。行之外的视觉一律不动。
    CompositionLocalProvider(
        top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled provides false,
    ) {
    LazyColumn(
        state = listState,
        // ── 0.1.35 t63：拖动期间**不让列表跟随滚动**（用户第 1 条后半）─────────
        //
        // 用户原话：「还有拖动后文件区域**不要跟随上下滑动**」。
        //
        // ## 为什么这一个开关就够（两条独立保障，不是只靠时序运气）
        //
        // ① **时序上互斥**：本轮的"先长按再拖"语义保证了
        //    「<500ms 就移动超 slop ⇒ 放弃长按、不 consume、让给列表」
        //    ⇒ **列表在滚动时，永远不可能已 arm**
        //    ⇒ 所以进入 `Armed`/`Dragging` 的那一刻，列表一定没有正在进行的滚动。
        // ② **兜底**：本开关挡住 arm/Dragging 期间的**新**滚动
        //    （用户移动手指时新发起的滚动手势）。
        //
        // > ⚠️ 单靠本开关是不够的：`userScrollEnabled` 传给 `Scrollable` 的 `enabled`，
        // > 而 `enabled` 是在**建立滚动手势时**读取的 ——
        // > 若列表已在滚，中途置 false 不会让已开始的滚动停下。
        // > ⇒ 所以 ①（时序互斥）不是可选优化，是这条判据成立的前提。
        //
        // ## 恢复：不需要额外代码
        //
        // `scrollEnabled` 由调用方传 `!dragHost.isDragging`；
        // `release()` / `cancel()` 都把 state 置回 `Idle` ⇒ 自动变回 `true`（判据⑥）。
        userScrollEnabled = scrollEnabled,
        modifier = Modifier
            .fillMaxSize()
            // 轻量模式每次手指位移只提交一次滚动，避免额外的 raw delta 和弹性图层。
            .then(if (lightweight) Modifier else Modifier.nestedScroll(scrollSensitivityConnection).overScrollVertical())
            .scrollEndHaptic()
            .selectionGroupBorder(listState, outlines, outlineColor)
            .verticalScrollBar(listState),
        contentPadding = PaddingValues(bottom = Dimens.listBottomInset),
        horizontalAlignment = Alignment.CenterHorizontally,
        overscrollEffect = null,
    ) {
        item(key = "pane-parent", contentType = "parent") {
            ParentDirectoryRow(
                enabled = state.canGoUp(slot) && !pane.hasSelection,
                onClick = {
                    state.activate(slot)
                    state.goUp()
                },
                revealActive = revealActive,
            )
        }

        // 1.7.0（用户第 ③ 条）：**这一页的内容还没有到位**时就画骨架。
        //
        // 三种状态严格互斥，靠 `pageEntries` 区分，因此不会出现「骨架 + 真行」共存：
        //
        // | 条件 | 画什么 | 用户读到 |
        // |---|---|---|
        // | `pageEntries == null && loading` | 骨架行（图标位 + 名字条 + 大小条）+ 加载指示 | 「已经在打开了，里面正在读」 |
        // | `pageEntries == null && !loading` | 骨架行（静态） | 页面已就绪但内容为空（通常只 1 帧） |
        // | `pageEntries != null` 且为空 | 空态 / 错误态 | 正常提示 |
        // | `pageEntries != null` 且非空 | 真行 | 正常浏览 |
        //
        // **骨架而不是空白**是这条需求的落点：用户说「没完成就显示刷新动画等加载」，
        // 一个空白列表会让人以为"这个文件夹是空的"（本工程已经因为"空 vs 读不到"
        // 修过一次同类问题，见 `PaneEmptyState` 的注释）。
        //
        // `pageEntries`（而不是 `pane.entries`）是**按页**取的内容：正在滑出的旧页拿到
        // 的是 `previousEntries`（它的快照），正在滑入的新页在数据到达前是 `null`。
        // 用 `pane.entries` 的话，旧页会在滑出的 180ms 里变成骨架/空 —— 那是"内容先
        // 消失、再从右边推进来"，正是 0.8.0 修掉的观感。
        val pageEntries = if (contentReady) {
            // 0.1.62：推入途中到达的新页先保持「..」占位，转场可见段结束后再放真行。
            if (suppressEntryReveal) null else pane.entries
        } else {
            state.pane(slot).entriesFor(page)
        }
        val pageIsCurrent = contentReady
        if (pageEntries == null && loadingChrome) {
            item(key = "pane-skeleton-head", contentType = "skeleton-head") {
                PaneLoadingHeader(loading = loading)
            }
            items(
                count = SKELETON_ROW_COUNT,
                key = { index -> "pane-skeleton-" + index },
                contentType = { "skeleton" },
            ) { index ->
                SkeletonRow(index = index)
            }
        } else if (pageEntries == null) {
            // ── 1.7.1 第 ⑥ 条：**未满 0.5s 的加载不画骨架** ──────────────────
            //
            // 这一页的数据还没到、但这次加载还不到 500ms ⇒ 这里**什么都不加**。
            // 列表里仍有上面那条「..」行（它是路径派生出来的真内容，不是占位），
            // 于是用户看到的是一次 180ms 推入 + （最多几百毫秒后）真内容原地出现，
            // 中间**没有任何骨架帧** —— 正是用户要的「加载低于 0.5s 不显示刷新动画」。
            //
            // ⚠️ 不能退化成 `pageEntries.isEmpty()` 的空态分支：那会显示
            // 「此目录为空」，而此刻我们**还不知道**它是空还是没读完 —— 那是
            // 本工程已经修过两次的「空 vs 读不到」诚实性问题。
        } else if (pageIsCurrent && pane.filtering) {
            item(key = "pane-filtering", contentType = "loading") { PaneLoadingHeader(loading = true) }
        } else if (pageEntries.isEmpty() && !(pageIsCurrent && pane.loading)) {
            item(key = "pane-empty", contentType = "empty") {
                PaneEmptyState(
                    error = if (pageIsCurrent) pane.error else null,
                    keyword = state.keywordFor(slot),
                    onOpenProvider = if (pageIsCurrent && location is FileLocation.SafUri &&
                        pane.error?.cause is com.cufiles.data.ProviderUnavailable) ({ state.openProvider(slot) }) else null,
                    // 权限失败时的自救入口：用户不能被困死在"两栏 0 项"里。
                    onRequestPermission = state::requestNativePermission,
                )
            }
        } else {
            itemsIndexed(
                items = pageEntries,
                key = { _, entry -> entry.id },
                contentType = { _, _ -> "entry" },
            ) { index, entry ->
                // 行点击回调**按 entry.id 记忆**：不这么做的话每次重组都会 new 一个
                // lambda 实例，`FileRow` 的 `onClick` 参数就恒不相等，Compose 会认为
                // 该行"参数变了"从而跳过重组优化 —— 一屏 20 行就是每帧 20 次失效。
                // 用 `remember(entry.id)` 后，同一个条目在滚动期间拿到的是**同一个**
                // lambda 实例，行可以真正被跳过。
                val onRightSwipeSelect: () -> SwipeSelectionUndo = remember(entry, slot, state) {
                    { state.onRowRightSwipeSelect(slot, entry) }
                }
                val onRowClick = remember(entry, dragHost, listState, state) {
                    {
                        // ⭐ 0.1.31 t54：**长按已接管本次手势 ⇒ 跳过点击。**
                        //
                        // ## 它修的缺陷（用户实测 6/6）
                        //
                        // 长按文件夹 500ms ⇒ 面板正确弹出 ✅ **但松手时跳进了那个文件夹**；
                        // 长按文件 ⇒ 面板弹出 **但直接打开了编辑器**。
                        // ⇒ 比"长按无反应"更糟：发生了用户没要的事。
                        //
                        // ## 为什么必须在这里挡（而不是在 host 里 consume）
                        //
                        // ```
                        // host 的 pointerInput 用 **Final** pass
                        // Card 的 combinedClickable 在 **Main** pass 处理点击
                        // ⇒ Final 在 Main **之后** ⇒ host 的 consume() 挡不住 Main 已发生的 onClick
                        // ```
                        // ⇒ 只能在回调里判断。
                        //
                        // ## ⚠️ 局限：这是"在回调里 return"，不是"阻止回调被调用"
                        //
                        // `Card` 的 ripple / 按压反馈**仍会出现**。
                        // 若将来用户抱怨「长按后有涟漪」，那需要 `Initial` pass 真正 `consume` ——
                        // 但那与"弹面板后提前结束手势"互斥（见 `BrowserScreen` 的方案 A 注释）。
                        if (dragHost?.wasLongPressConsumed() == true) return@remember
                        if (searchTerm.isEmpty() && !pane.hasSelection && entry.isDirectory) scrollMemory.remember(slot, location, listState)
                        state.activate(slot)
                        state.onEntryClick(slot, entry)
                    }
                }
                // ⭐ 行登记（0.1.27 t20；**0.1.28 t47 修 P0**）：把这一行的边界交给 host。
                //
                // ## 为什么是本栏登记，而不是 host 自己量
                //
                // host 在双栏外层，它**不知道 `LazyColumn` 里有哪些行**（那些是懒加载的）。
                // ⇒ 必须由栏在组合期逐个上报（用户原话：「两栏向它登记可见行…」）。
                //
                // ## 坐标换算：窗口 → host 局部（**减一次**）
                //
                // `boundsInWindow()` 是窗口坐标，而 host 的手势用**host 局部像素**。
                // ⇒ 减掉 `hostOriginInWindow`（用户要求：「统一用 host 局部像素坐标」）。
                //
                // ## 🔴 0.1.28 t47：这里原来调的是 `registerRows` ⇒ 长按只对**最后一行**生效
                //
                // `registerRows` 的语义是「这一栏现在**只有**这些行」（它先
                // `removeAll { it.first == paneId }` 清空整栏）。而本回调是**每行各触发一次**，
                // 每次 `listOf` 只带自己 ⇒ 每次清空整栏再写回自己
                // ⇒ **最后触发布局的那一行独占整栏登记** ⇒ `hitTest` 查不到其它行
                // ⇒ `BrowserScreen` 的 `hitTest(downPx) ?: continue` 直接跳过 ⇒ 永不 arm。
                //
                // 实测（accept-028，5 个目录 × 3 遍）：只有每栏**最后一行** 3/3 能 arm，
                // 第一行/中间行 0/3 —— 与"文件 vs 文件夹"无关，只与行位置有关。
                //
                // ⇒ 现在改用**单行接口 `upsertRow`**（不清整栏）。批量语义仍在
                //   `registerRows` 里保留，两者严格区分。
                val bounds = remember(entry.id) { RowBoundsHolder() }
                val rowRegistrar = remember(entry, slot, hostOriginInWindow, dragHost, bounds) {
                    {
                        dragHost?.upsertRow(slot, entry.id) {
                            val window = bounds.value
                            if (window.isEmpty) null else CrossPaneDragHost.RowRegistration(
                                slot, entry.id, entry, window.translate(-hostOriginInWindow),
                            )
                        }
                    }
                }
                // ⭐ 0.1.28 t47：**行回收时必须删登记**。
                //
                // `LazyColumn` 滚出屏幕的行会被销毁（`onGloballyPositioned` 不再触发），
                // 但登记表里那条旧 bounds **不会自己消失** ⇒ 长按那块空白会命中
                // 一个**已经不在屏上的条目**（副本画的是滚走的那行）。
                //
                // `key = entry.id`（见 itemsIndexed）⇒ 每行的组合身份稳定 ⇒
                // 滚出屏幕时这个 `DisposableEffect` 一定被 dispose，滚回来时重新登记。
                //
                // ⚠️ 依赖里带 `dragHost`：host 换了要重新挂（`null` 时整块零开销）。
                if (dragHost != null) {
                    DisposableEffect(rowRegistrar) {
                        rowRegistrar()
                        onDispose { dragHost.removeRow(slot, entry.id) }
                    }
                }
                FileRow(
                    entry = entry,
                    selected = pane.isSelected(entry) || entry.id in temporarySelection,
                    selectionMode = pane.hasSelection,
                    onClick = onRowClick,
                    rowBoundsHolder = bounds,
                    swipeSelectState = swipeSelectState,
                    onRightSwipeSelect = onRightSwipeSelect,
                    scrollActive = scrollActive,
                    longPressActive = longPressActive,
                    // 长按 → 文件操作悬窗。多选态下**不接**（见 `onEntryLongPress` 的说明）。
                    // ── t14 ②：长按**不再直接弹菜单**，而是进入「待定态」─────────────
                    //
                    // ## 用户原话（这是本改动的唯一依据）
                    //
                    // > 「如果现有 Popup 一出现就会截走手势，可改为『**长按进入待定状态，
                    // >  原地松手显示原菜单，移动则开始拖动**』。」
                    //
                    // ⇒ 旧的 `onLongPress = { bounds -> callback(slot, entry, bounds) }`
                    // 是"长按立刻弹菜单" —— 而菜单一出现就**截走后续手势**，
                    // 于是"长按后拖动"永远不可能发生。
                    //
                    // ## 改后：长按只**建立待定态**（不弹任何东西）
                    //
                    // - **原地松手** ⇒ `DragSession.onRelease` 走 `ShowContextMenu` ⇒ 弹原菜单（判据 1）
                    // - **移动 > touchSlop** ⇒ 转 `Dragging`（判据 3）
                    //
                    // ## 长按归属（0.1.27 t33 修正 —— 这里曾是拖放回归的根因）
                    //
                    // | 情形 | 长按归谁 | 为什么 |
                    // |---|---|---|
                    // | **多选态** | **不接**（`null`） | 勾选已由点按负责，长按再弹菜单语义含混 |
                    // | **接了拖放**（`dragHost != null`）| **完全不接**（`null`）| ⭐ 见下 |
                    // | **未接拖放** | 旧行为：直接弹普通菜单 | `@Preview` / 单测零改动 |
                    //
                    // ## ⚠️ 为什么"接了拖放就完全不接"（这是 t33 修的回归）
                    //
                    // 改前这里是 `else -> onEntryLongPress?.let { … }` —— **只要 `dragHost` 存在也照样弹菜单**。
                    // 后果链：
                    // ```
                    // 用户长按 → Card.combinedClickable 触发 onLongPress → **立刻弹菜单**
                    //   → 菜单是可获焦的 Popup ⇒ **截走后续手势**
                    //   → host 的 pointerInput 再也收不到 move/up
                    //   → dragHost.arm() 永远不被调 ⇒ 副本不出现、拖放不开始
                    // ```
                    // **⇒ 用户原话早说过**：「如果长按时先打开了可获焦的 Popup，
                    //   再想靠原列表接着跟踪拖动，**这个设计就错了**。」
                    //
                    // ## 那"原地松手弹普通菜单"去哪了
                    //
                    // 由 **host 自己**实现：`ReleaseResult.OpenFileActions`
                    // ⇒ `BrowserScreen.onDragRelease` 里调 `fileMenu.openForEntry`。
                    // **⇒ 菜单不是"长按立刻弹"，而是"原地松手才弹"** —— 那正是用户要的形态。
                    onLongPress = when {
                        pane.hasSelection -> null
                        // ⭐ 接了拖放 ⇒ **长按交给 host**（它的 pointerInput 检测 500ms 后 arm）
                        dragHost != null -> null
                        // 未接拖放 ⇒ 保留旧行为（既有单测 / @Preview 零改动）
                        else -> onEntryLongPress?.let { callback ->
                            { bounds -> callback(slot, entry, bounds) }
                        }
                    },
                    // ⭐ 0.1.28 t45（审计 N-14 的**接线**）：无障碍的长按动作。
                    //
                    // ## 为什么这里必须传（改前漏传 = 整条无障碍修复是空的）
                    //
                    // `FileRow` 里那段 `semantics { onLongClick }` 挂在
                    // `if (onSemanticLongClick != null)` 上，而**本调用点没传** ⇒
                    // 参数恒 null ⇒ 语义块永远走 else 分支 ⇒ 读屏用户**没有任何长按入口**。
                    // （旧守门只 grep 文件里有没有 `onLongClick(label`，所以它是**绿的** ——
                    //   「零接线」第 9 例，且第一次出现"守门自己也假绿"。）
                    //
                    // ## 三档的取舍（与上面的触摸长按**刻意不同**）
                    //
                    // | 情形 | 触摸长按 | 语义长按 | 为什么不同 |
                    // |---|---|---|---|
                    // | 多选态 | `null` | `null` | 勾选已由点按负责，长按再弹菜单语义含混 |
                    // | **接了拖放** | `null`（归 host） | **必须接** | ⭐ 读屏**没有"按住不动"**，只有"长按"这个语义动作；host 的 `pointerInput` 对手势服务能收，但语义树是另一条路 |
                    // | 未接拖放 | 直接弹菜单 | `null` | `combinedClickable(onLongClick)` 已经挂了语义，再补一份是重复 |
                    //
                    // ⚠️ 锚点用 `bounds`（= `FileRow` 现读的 `rowBoundsProvider()`）——
                    // 与触摸路径**同源**，悬窗才"从那一行长出来"。
                    onSemanticLongClick = when {
                        pane.hasSelection -> null
                        dragHost != null -> onEntryLongPress?.let { callback ->
                            { bounds -> callback(slot, entry, bounds) }
                        }
                        else -> null
                    },
                    revealActive = revealActive,
                    // 索引只用于错峰；前几项依次进场，更靠后的项不再累加延迟。
                    staggerIndex = index,
                    // 列表项进出：新增 / 删除时同一 key 的项平滑补位，新项淡入、旧项淡出。
                    //
                    // 三个 spec 都保留。曾经为了"滚动性能"去掉过 placementSpec，理由是
                    // "每个可见项每帧都要算 placement 动画" —— 那个理由**是错的**，
                    // 没有实测依据（见 docs/PERF-0.3.0.md 第 3.1 节）。
                    //
                    // 实测事实（A/B 各 4 轮，400 条目 FLING×8）：
                    //   去掉 placementSpec：dropped@vsync = 4.2% / 5.0% / 4.2% / 4.2%
                    //   保留 placementSpec：dropped@vsync = 4.2% / 4.2% / 5.0% / 5.0%
                    // 两者差异在测量噪声内（<1%），所以**没有理由为了这点收益动动效**。
                    //
                    // 机制上它也不该有滚动开销：animateItem 挂的是
                    // LazyLayoutAnimationSpecsNode（ParentDataModifierNode），
                    // 只做 modifyParentData；spec 的读取点在 ItemInfo.updateAnimation，
                    // 只对"位置变化且被标记需要动画"的项生效，不是"每个可见项每帧"。
                    //
                    // 用户明确要求过「注重动画与细节效果」，因此保留补位动画。
                    // 0.1.62 性能：**只保留位移补位动画，不再给每个条目挂淡入/淡出**。
                    // 进入目录时新页先只有「..」，数据回来后再一次性加入一屏 13 行；
                    // `fadeInSpec` 会在这 13 行上同时建动画对象 + 图层（与整页推入叠在一起），
                    // 既拖慢新页首次组合，又让页面在滑动途中"软一下"。移除后新行直接
                    // 随推入出现，位移补位（拖动排序 / 增删换位）仍然保留。
                    modifier = if (lightweight) Modifier else Modifier.animateItem(
                        fadeInSpec = null,
                        placementSpec = Motion.itemEnter(),
                        fadeOutSpec = null,
                    ),
                    directorySizes = directorySizes,
                    // ⭐ 0.1.34 t65：**被抓起的那一行**要留一个位置痕迹（用户原话
                    // 「拖动时原按钮要有被选中的标识」）。
                    //
                    // 判据来自 `dragHost.draggedRow`（nav-029 暴露，Idle 时 null、
                    // Armed/Dragging 全程稳定）。**只比 id**，不比较对象 —— 每帧新建
                    // 一个 Boolean 不影响，但传对象会让本行的参数恒不相等（跳过重组失效）。
                    //
                    // ── 🔴 0.1.48 t2：判据从「只比 id」升级成「**栏 + id**」──────────
                    //
                    // ## 改前的缺陷（用户原话）
                    //
                    // > 「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识
                    // >  （右栏被拖动时也是）」
                    //
                    // ## 为什么只比 id 会重复
                    //
                    // 双栏指向同一目录时，同一个文件在两栏各有一行，而
                    // `FileEntry.id`（= 绝对路径）**两行完全相同**：
                    // ```
                    // 改前：dragged = draggedEntryId == entry.id
                    //   ⇒ 左栏 drag 起来后，右栏那个"同一个文件"也命中 ⇒ 也压暗 + 描边
                    // 改后：dragged = draggedRow == (slot to entry.id)
                    //   ⇒ 只有**来源栏**（slot 相同）的那一行命中 ⇒ 右栏不再重复
                    // ```
                    // 实测（emulator-5554，两栏都在 `/`）：改前右栏同一行 mean 29.81→24.95
                    // （0.837×，即 0.45 压暗生效）；改后该行必须**逐像素不变**。
                    //
                    // ## 为什么 `slot` 现成、零成本
                    //
                    // `BrowserPane` 的第一个参数就是 `slot: Slot`（本文件 181 行），
                    // 而 `RowRegistration.paneId` 一直存在 ⇒ **不需要新状态**。
                    //
                    // ⚠️ 双栏**不同**目录时行为一字不变（两行 id 本就不同，栏判断是冗余保险）。
                    dragged = dragHost?.draggedRow == (slot to entry.id) && temporarySelection.isEmpty(),
                    // 0.1.71：文件名临时标小米品牌色（目录刷新时恢复）。
                    recentlyChanged = entry.name in changedNames,
                    // 0.1.71：原地重命名 —— 只有正在改名的那一行把标题换成输入框。
                    inlineRenameActive = inlineRename?.let {
                        it.slot == slot && it.directory == location && it.entry.id == entry.id
                    } == true,
                    inlineRenameState = inlineRenameState,
                    onInlineRenameCommit = onInlineRenameCommit,
                    onInlineRenameBounds = onInlineRenameBounds,
                )
            }
            // 从路径直接进入后返回，即使原文件夹在列表末尾，也能把它对齐视口顶部。
            if (searchTerm.isEmpty() && remembered?.pinChild == true && remembered.index in 1..pageEntries.size) {
                val remaining = pageEntries.size - remembered.index + 1
                item(key = "pane-return-space", contentType = "return-space") {
                    Spacer(Modifier.layout { measurable, constraints ->
                        val viewport = measurable.measure(constraints).height
                        val rowHeight = (Dimens.listItemMinHeight + Dimens.listItemSpacing * 2).roundToPx()
                        val gap = viewport - rowHeight * remaining - Dimens.listBottomInset.roundToPx()
                        layout(0, gap.coerceAtLeast(0)) { }
                    }.fillParentMaxHeight())
                }
            }
        }
    }
    }
}

/**
 * 列表内容的宽度上限。
 *
 * L-02：横屏（2400×1080）时每栏约 457dp 宽，而目录条目名称通常只有十几个字符，
 * 行内容左对齐后右侧留出一大片空白，读起来像"半栏空着"。
 *
 * 这里给内容块加一个上限并**居中**：竖屏每栏约 206dp，低于上限，因此**完全无影响**；
 * 横屏时内容块收成居中的一列，两侧留白对称。上限取 360dp 是实测量出来的 ——
 * 457dp 的栏里放 360dp 的内容，两侧各留约 48dp，既收住了视觉重心，又不至于窄到
 * 让文件名频繁折行。
 */
private val ListContentMaxWidth = 360.dp

/** 骨架行数：一屏可见约 12~13 行，取 8 行足够表达"内容正在来"而不至于白画一堆。 */
private const val SKELETON_ROW_COUNT = 8

/**
 * 骨架列表的头部：「正在加载」+ 一个 Miuix 的无限旋转指示器。
 *
 * ## 为什么这里还要一个指示器（`indicatorActive` 不是已经有下拉刷新圆环了吗）
 *
 * 两个指示器语义不同，位置也不同：
 * - 下拉刷新圆环在**列表顶部之外**（`PullToRefresh` 的 header），且要过
 *   [Motion.LoadingBarDelay] 才展开 —— 它回答"这一栏在忙"；
 * - 这个指示器在**内容区里**，跟着骨架行一起出现，回答"这个文件夹里有什么，正在读"。
 *
 * 用户原话是「没完成就显示**刷新动画**等加载」—— 他要的那个"刷新动画"在
 * 内容区的语义就是这一条。两者同时出现不冲突（一个在顶边，一个在内容里），
 * 而且**都只在这段加载窗口内存在**，加载完立刻消失。
 *
 * 用 `InfiniteProgressIndicator`（Miuix 的无限旋转）而不是 `CircularProgressIndicator`：
 * 前者是"不知道要多久"的语义，后者要一个 0..1 的进度值 —— 我们没有进度可报，
 * 摆一个假的进度环是欺骗（本工程对"诚实性"有明确口径，见 `DirectorySizeSampler`）。
 */
@Composable
private fun PaneLoadingHeader(loading: Boolean) {
    val colors = MiuixTheme.colorScheme
    // 骨架**进入 / 离开组合**的时间点（诊断 / 验收用）。
    //
    // 这是"0.5s 闸门"最直接的证据：小目录（< 500ms）进入时这条日志**一条都不会出现**
    // （= 一帧骨架都没有），大目录则在点击后约 500ms 出现一次。比逐帧看像素更硬：
    // 组合了就是画了。
    LaunchedEffect(Unit) { PrivilegeLog.debug("PaneAnim", "骨架出现（进入组合）") }
    DisposableEffect(Unit) {
        onDispose { PrivilegeLog.debug("PaneAnim", "骨架消失（离开组合）") }
    }
    Row(
        modifier = Modifier
            .widthIn(max = ListContentMaxWidth)
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.paneListHorizontalPadding + Dimens.listItemHorizontalPadding,
                vertical = Dimens.listItemVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        InfiniteProgressIndicator(
            modifier = Modifier.size(Motion.SkeletonSpinnerSize),
            color = colors.primary,
        )
        Text(
            text = if (loading) "正在加载…" else "即将显示…",
            fontSize = Dimens.listItemSummaryFontSize,
            color = colors.onSurfaceVariantSummary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 骨架行：图标位 + 名字条 + 大小条。
 *
 * ## 为什么骨架行**不做**任何动画
 *
 * 一个闪烁的骨架（shimmer）在 60fps 下是"整屏逐帧重绘"，而它出现的那一段
 * 正是我们在等 I/O 的时候 —— 给一笔额外的绘制成本去换"看起来更忙"，不划算，
 * 而且这段通常只有几十毫秒（原生通道 8~40ms），闪烁根本来不及看清就消失了。
 * 静态骨架 + 顶部那条旋转指示器已经足够表达"正在加载"。
 *
 * ## 宽度为什么错开
 *
 * 名字条 / 大小条的宽度按 `index` 做 3 档循环错开，这样一列骨架看起来像"一堆
 * 长短不一的名字"，而不是"一堆等长的灰条"。宽度取的是**比例**（不是 dp），
 * 因此在双栏 / 横屏下都不会溢出。
 */
@Composable
private fun SkeletonRow(index: Int) {
    val colors = MiuixTheme.colorScheme
    val nameFraction = when (index % 3) {
        0 -> 0.72f
        1 -> 0.54f
        else -> 0.63f
    }
    val sizeFraction = when (index % 3) {
        0 -> 0.34f
        1 -> 0.44f
        else -> 0.28f
    }
    // 骨架条的底色：`surfaceContainerHigh` 是 Miuix 给"输入框 / 二级填充"的令牌，
    // 在卡片底色（surfaceContainer）上刚好低一档对比度 —— 读得出"有东西"，
    // 又不至于像正文。**不用半透明白/黑**：那在纯黑主题下会变成一层灰雾。
    val barColor = colors.surfaceContainerHigh
    Row(
        modifier = Modifier
            .widthIn(max = ListContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Dimens.paneListHorizontalPadding, vertical = Dimens.listItemSpacing)
            .padding(
                horizontal = Dimens.listItemHorizontalPadding,
                vertical = Dimens.listItemVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimens.listItemHorizontalPadding),
    ) {
        // 图标位：与真行**同尺寸**（`listItemIconBoxSize`），所以骨架换成真行时
        // 图标不会跳位置。
        Box(
            modifier = Modifier
                .size(Dimens.listItemIconBoxSize)
                .clip(RoundedCornerShape(Dimens.listItemSelectedCornerRadius / 2))
                .background(barColor),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Motion.SkeletonBarGap),
        ) {
            SkeletonBar(fraction = nameFraction, height = Motion.SkeletonTitleHeight, color = barColor)
            SkeletonBar(fraction = sizeFraction, height = Motion.SkeletonSummaryHeight, color = barColor)
        }
    }
}

/** 一根骨架条：宽度按父容器的比例取。 */
@Composable
private fun SkeletonBar(
    fraction: Float,
    height: androidx.compose.ui.unit.Dp,
    color: Color,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth(fraction)
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(color),
    )
}

/**
 * 列表项的进场动画状态。
 *
 * @param revealActive 当前是否处于「刚换完目录」的进场窗口内。
 * @param staggerIndex 该项在列表中的位置，用于错峰。
 * @return `null` 表示**这一行不做进场动画**（立刻就位、不需要图层）；
 *   非 null 是一个 0f（完全隐藏、下移）→ 1f（就位）的进度 [State]。
 *
 * ## 0.9.0：返回值从 `Float` 改成 `State<Float>?` —— 这是本轮最关键的一处改动
 *
 * 改前：函数**无条件**返回 `animateFloatAsState(...).value`，也就是**每一行**
 * （不管在不在进场窗口里、不管是第 1 行还是第 2000 行）都会建一个
 * `animateFloatAsState` 动画对象，并把它的 `.value` 读进 `FileRow` 的组合作用域。
 * 调用方再无条件套一层 `.graphicsLayer { alpha = reveal; translationY = ... }`。
 *
 * 后果有两层，都很贵：
 * 1. **每行一个 RenderNode 图层**（`graphicsLayer` 会强制这一行单独成层）。
 *    2500 项的列表滚动时，每一帧都要为所有可见行更新图层的 alpha / translationY
 *    并重新合成。实测这台模拟器的 GPU 填充地板约 14–18ms，列表再叠 12 层
 *    alpha 图层就顶到 20ms+（`perf/t2_ab.py` 的 `gpu_p50` 列）。
 * 2. **每行一个动画状态**参与组合依赖。虽然 `animateFloatAsState` 收敛后不再
 *    推送新值，但对象本身仍在内存里、仍在快照系统里被观察；24000 项分页滚动时
 *    它们会一直累积（列表项被回收时随组合一起释放，但一次滑过几百项就是几百次
 *    建/销毁）。
 *
 * 改后：**窗口关掉之后根本不起动画，也不建图层**。
 * - `revealActive == false`（滚动期间的绝大多数帧）→ 直接返回 `null`，
 *   调用方拿到 null 就不挂 `graphicsLayer`，这一行是**零图层、零动画对象**的
 *   普通 Compose 行，与"没有进场动画"的实现完全等价；
 * - 只有在**这一栏第一次显示出内容**的那 ~400ms 窗口里、且是**前 5 行**，
 *   才真的有动画与图层 —— 这正是用户能看到"逐条浮现"的那 5 行。
 *
 * 这样既保住了 0.8.0 定下来的观感（`StaggerMaxIndex = 4`，只有前 5 行错峰），
 * 又把滚动期间的每行成本降到了 0。**没有**退回 0.3.0 之前的"整列 alpha 淡入"
 * 方案，也不是"取消进场动画"。
 */
@Composable
private fun rememberItemReveal(revealActive: Boolean, staggerIndex: Int): State<Float>? {
    // 窗口关闭 或 不在前 5 行 → 完全不做动画。
    //
    // 注意这里的顺序：先判这两个条件再 `remember`。Compose 允许在组合里
    // 条件性地不调用 `remember`/`animateFloatAsState`（只要反过来"曾经调用过、
    // 后来不调用"时同一位置的其他状态能正确对齐 —— 而这里条件只依赖参数，
    // 且两个分支都不含 remember 之外的副作用，安全）。
    if (!revealActive || staggerIndex > Motion.StaggerMaxIndex) return null

    var appeared by remember { mutableStateOf(false) }
    LaunchedEffect(staggerIndex) {
        delay(Motion.staggerDelayMillis(staggerIndex).toLong())
        appeared = true
    }
    return animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = Motion.itemEnter(),
        label = "itemReveal-$staggerIndex",
    )
}

/**
 * 把「进场进度」挂成图层：**只有真的要动的时候才挂**。
 *
 * `reveal == null` 时**原样返回 [this]**，不产生任何 modifier 节点 ——
 * 这是本轮消除"每行一个图层"的落点。
 *
 * 另外一点很重要：alpha 与 translationY 都在 `graphicsLayer` 的 **lambda 里**读
 * （`graphicsLayer { }` 的 block 是"绘制阶段才执行"的重载，见 Compose 的
 * `Modifier.graphicsLayer(block: GraphicsLayerScope.() -> Unit)`）。
 * 这样动画每一帧只让**绘制阶段**失效，**不会**触发组合（recomposition）——
 * 前 5 行淡入的这 400ms 里不会每帧重组这 5 行。
 */
private fun Modifier.itemRevealLayer(reveal: State<Float>?): Modifier {
    if (reveal == null) return this
    return this.graphicsLayer {
        val p = reveal.value
        alpha = p
        translationY = (1f - p) * Motion.ItemRevealTravelPx
    }
}

/**
 * 栏头。
 *
 * **不显示「L 内部存储 / 72 项」这一行**（用户明确要求删掉）：目录信息已经由顶栏的
 * 面包屑完整表达，再在每栏顶部重复一遍目录名是冗余的，还白占了列表高度。
 *
 * 1.1.0 起栏头**只剩**「已选 N / M」+ 一键清除，并且仅在 `pane.hasSelection` 时占高度；
 * 没有选择时这个 Composable 的测量高度为 0，面包屑下方直接就是列表第一行。
 *
 * ## 那条「读取中」的蓝色细进度条已经删除（用户第 ⑧ 条）
 *
 * 原来这里有一个 `LinearProgressIndicator`（`colors.primary`，2dp 高），在
 * 进目录 / 回退 / 同步 / 下拉四种场景各闪一次；而下拉刷新自己又有一套圆环。
 * 同一栏里两种"在忙"的语言，用户要求统一，因此：
 * - **这条删掉**（连同它那份 `showLoadingBar` 状态与 `Motion.loadingBar()` 曲线）；
 * - 所有加载态改由 `BrowserPane` 里那个 `PullToRefresh` 的圆环表达
 *   （`indicatorActive` = 刷新中 ∪ 读取中，见该变量的注释）。
 *
 * 栏头因此**不再订阅 `pane.loading`**，只在有选择时组合 —— 少一处每帧读状态。
 *
 * 激活槽的视觉反馈仍在（见调用处的 `containerColor` 色差 + 顶栏 SlotBadge），
 * 只是不再用一行文字重复目录名，因此本函数不再需要 `active` 参数。
 */
@Composable
private fun PaneHeader(
    slot: Slot,
    state: BrowserState,
) {
    val colors = MiuixTheme.colorScheme
    val textStyles = MiuixTheme.textStyles
    val pane = state.pane(slot)

    Column(modifier = Modifier.fillMaxWidth()) {
        // 「已选 N / M」+ 清除：只在有选择时占位，无选择时高度为 0（不留空白）。
        AnimatedVisibility(
            visible = pane.hasSelection,
            enter = fadeIn(Motion.standard(Motion.StateChange)) +
                expandVertically(Motion.slotActivate()),
            exit = fadeOut(Motion.standard(Motion.StateChange / 2)) +
                shrinkVertically(Motion.slotActivate()),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Dimens.paneListHorizontalPadding, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Text(
                    text = "已选 " + pane.selectedIds.size + " / " + pane.entries.size,
                    style = textStyles.footnote2,
                    color = colors.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                ClearSelectionChip(onClick = { pane.clearSelection() })
            }
        }
    }
}

/** 「清除」选择的小胶囊。 */
@Composable
private fun ClearSelectionChip(onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Text(
        text = "清除",
        style = MiuixTheme.textStyles.footnote2,
        color = colors.primary,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(Dimens.slotBadgeCornerRadius))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/**
 * 「..」行：进上级。行高与文件行一致，顶层时禁用。
 *
 * **禁用色不能再用 `colors.disabledOnSurface`**：Miuix 的 Monet 配色把它映射成
 * `roles.onSurface`，与正文色完全相同 —— 真机上顶层「..」看起来和可点行一模一样
 * （实机像素测量抓出的 M-01）。这里改用 `disabledOnSecondaryVariant`（Monet 下
 * `onSurface@38%`，静态配色下 `#B2B2B2` / `#707170`），两种配色下都真的"变灰"。
 * 另外再叠一档透明度，让"不可用"在任何配色下都读得出来。
 */
@Composable
private fun ParentDirectoryRow(
    enabled: Boolean,
    onClick: () -> Unit,
    revealActive: Boolean = false,
) {
    val colors = MiuixTheme.colorScheme
    val reveal = rememberItemReveal(revealActive = revealActive, staggerIndex = 0)
    val disabledTint = colors.disabledOnSecondaryVariant
    // 禁用 / 可用之间的切换是渐变的：从顶层进子目录时，「..」行会"亮起来"而不是跳变。
    //
    // **这里的四个动画刻意保留**（与 [FileRow] 的处理不同）：整个应用里
    // 「..」行**每栏只有一行**，也就是最多 2 个动画对象、2 个动画状态；
    // 而 `FileRow` 是"每个可见行一个"。同样是 `animateColorAsState`，
    // 在这里是"表达状态的必需成本"，在列表行里才是"乘以 12 的纯开销"。
    // 把它删掉会让"多选时「..」行变灰"变成硬切，是明显的观感退化。
    val titleColor by animateColorAsState(
        targetValue = if (enabled) colors.onSurface else disabledTint,
        animationSpec = Motion.stateChange(),
        label = "parentRowTitle",
    )
    val summaryColor by animateColorAsState(
        targetValue = if (enabled) colors.onSurfaceVariantSummary else disabledTint,
        animationSpec = Motion.stateChange(),
        label = "parentRowSummary",
    )
    val iconTint by animateColorAsState(
        targetValue = if (enabled) colors.onSurfaceVariantActions else disabledTint,
        animationSpec = Motion.stateChange(),
        label = "parentRowIcon",
    )
    // 上箭头不做旋转：`PageUp` 本身就是"向上"，转到 -90° 会变成一个指向左边的箭头，
    // 语义从"上级目录"错读成"后退"。禁用态靠颜色 + 透明度表达就够了。
    val arrowAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.65f,
        animationSpec = Motion.stateChange(),
        label = "parentRowArrowAlpha",
    )
    Card(
        modifier = Modifier
            // widthIn 在前、fillMaxWidth 在后：先把可用宽度夹到上限，再填满它。
            // 竖屏下上限大于栏宽，等于没有效果；横屏下内容居中，不再贴左留一大片空白。
            .widthIn(max = ListContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Dimens.paneListHorizontalPadding, vertical = Dimens.listItemSpacing)
            .itemRevealLayer(reveal),
        cornerRadius = Dimens.listItemSelectedCornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = Color.Transparent,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = if (enabled) PressFeedbackType.Sink else PressFeedbackType.None,
        showIndication = false,
        onClick = onClick.takeIf { enabled },
    ) {
        CuCompactFileRow(
            startAction = {
                Box(
                    modifier = Modifier.width(Dimens.listItemIconBoxSize),
                    contentAlignment = Alignment.Center,
                ) {
                    CuIcon(
                        symbol = CuSymbols.up,
                        contentDescription = null,
                        size = Dimens.listItemIconSize,
                        tint = iconTint,
                        modifier = Modifier.graphicsLayer { this.alpha = arrowAlpha },
                    )
                }
            },
        ) {
            // 1.0.0：与 [FileRow] 同样自绘，字号取 [Dimens] 令牌。
            //
            // 原来这条走 `title = ".."` / `summary = ...` 的 String 重载，字号由
            // Miuix 内部固定成 `headline1`(17sp) / `body2`(14sp)。用户第 ⑤ 条把文件行
            // 收到 16sp / 13sp 之后，如果「..」行不跟着收，它就比下面的文件行**大一号**，
            // 一屏之内出现两种行高 —— 那比"不够紧凑"更糟。
            //
            // 单行 + 省略号一并显式声明（与 FileRow 同一理由：避免 String 重载折行）。
            //
            // ## 1.2.0：标题改读 [LocalFileNameMaxLines]（用户第 ⑥ 条）
            //
            // 「..」只有两个字符，**任何 maxLines 下都只占一行** —— 这行的行高因此
            // 与改前**逐像素相同**。仍然接上这个 local 是刻意的：
            // 它保证"列表里所有标题行都遵循同一条设置"，将来若有人把「..」换成
            // 「返回上一级」之类更长的文案，不会漏掉这一处而出现"文件行能折行、
            // 上级行不能"的不一致。
            //
            // 摘要**保持 1 行**（这是"文件名"这条需求的边界，见 [LocalFileNameMaxLines]
            // 的说明：摘要是派生信息，跟着折行会让行高到 ~110dp、一屏只剩 8 行）。
            val titleMaxLines = LocalFileNameMaxLines.current
            Text(
                text = "..",
                fontSize = Dimens.listItemTitleFontSize,
                fontWeight = FontWeight.Medium,
                color = titleColor,
                maxLines = titleMaxLines,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (enabled) "返回上一级" else "已在顶层",
                fontSize = Dimens.listItemSummaryFontSize,
                color = summaryColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 0.1.83：一栏共享的右滑多选位移状态（同一时刻只位移一行）。 */
@androidx.compose.runtime.Stable
private class RowSwipeSelectState {
    var activeEntryId: String? by mutableStateOf(null)
    var offsetPx: Float by mutableFloatStateOf(0f)
    private var rebound: Job? = null

    fun begin(entryId: String) {
        val previous = rebound
        rebound = null
        previous?.cancel()
        activeEntryId = entryId
        offsetPx = 0f
    }

    fun release(scope: CoroutineScope) {
        // 回弹和下一次按下可重叠，避免同一行在动画结束前漏掉新的手势。
        val from = offsetPx
        val job = scope.launch {
            if (from > 0f) {
                animate(
                    initialValue = from,
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.82f, stiffness = 520f),
                ) { value, _ -> offsetPx = value }
            }
        }
        rebound = job
        job.invokeOnCompletion {
            if (rebound === job) {
                offsetPx = 0f
                activeEntryId = null
                rebound = null
            }
        }
    }
}

/**
 * 0.1.83 行右滑多选：
 * - 只在水平向右位移超过 touchSlop 且横向占优时接管（纵向仍交给 LazyColumn 滚动）；
 * - 向右最多移动一个图标宽度，到顶后手指往回走即可撤销；
 * - 图标平移自身宽度即到相邻图标位。保持跟手，滑回界内撤销，抬手才确定。
 */
private fun Modifier.rowRightSwipeToSelect(
    entryId: String,
    state: RowSwipeSelectState,
    longPressActive: () -> Boolean,
    onTriggered: () -> SwipeSelectionUndo,
): Modifier = this.pointerInput(entryId, state) {
    val slop = viewConfiguration.touchSlop
    val iconWidthPx = Dimens.listItemIconSize.roundToPx()
    coroutineScope {
        val animationScope = this
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var swipe: RightSwipeSelection? = null
            var previousX = down.position.x
            var released = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    val dx = change.position.x - down.position.x
                    val dy = change.position.y - down.position.y
                    if (swipe == null) {
                        if (longPressActive()) break
                        if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) >= kotlin.math.abs(dx)) break
                        if (dx <= slop || dx <= kotlin.math.abs(dy)) {
                            if (!change.pressed || dx < -slop) break
                            continue
                        }
                        state.begin(entryId)
                        swipe = RightSwipeSelection(iconWidthPx, onTriggered)
                    }
                    // UP 可能是最后一个携带位移的事件。即使已滑回，也要吞掉这次点击。
                    change.consume()
                    state.offsetPx = swipe.displacement(state.offsetPx, change.position.x - previousX)
                    previousX = change.position.x
                    swipe.move(state.offsetPx.roundToInt())
                    if (!change.pressed) {
                        released = true
                        break
                    }
                }
            } finally {
                if (!released) swipe?.cancel()
                if (swipe != null && state.activeEntryId == entryId) state.release(animationScope)
            }
        }
    }
}

/** 每个列表只用一条动画时间轴。连续点选和右滑撤销从屏幕上当前的轮廓接续。 */
private class PaneOutlines {
    var changes by mutableStateOf(emptyList<OutlineChange>())
        private set
    var progress by mutableFloatStateOf(1f)
        private set

    suspend fun moveTo(target: List<OutlineBand>) {
        val before = changes.map { it.at(progress) }.filter { it.opacity > 0.001f }
        if (before == target) return
        changes = outlineChanges(before, target)
        progress = 0f
        animate(0f, 1f, animationSpec = tween(if (target.isEmpty()) 205 else 255)) { p, _ ->
            progress = p
        }
        // 合并完成后一组只保留一个连续轮廓，同时释放已经淡出的区间。
        changes = target.map { OutlineChange(it, it) }
        progress = 1f
    }
}

/** 在列表层按实时测量的行高绘制，边界可以平滑越过不同高度的多行文件名。 */
private fun Modifier.selectionGroupBorder(
    list: LazyListState,
    outlines: PaneOutlines,
    color: Color,
): Modifier = this.drawWithContent {
    drawContent()
    val changes = outlines.changes
    if (changes.isEmpty()) return@drawWithContent
    val rows = list.layoutInfo.visibleItemsInfo
    if (rows.isEmpty()) return@drawWithContent
    val first = rows.first().index
    val end = rows.last().index + 1
    val p = outlines.progress
    val radius = Dimens.listItemSelectedCornerRadius.toPx()
    val stroke = Dimens.draggedRowBorderWidth.toPx()
    val margin = Dimens.paneListHorizontalPadding.toPx() +
        ((size.width - ListContentMaxWidth.toPx()) / 2f).coerceAtLeast(0f)
    fun edge(at: Float): Float {
        if (at < first) return -2f * radius
        if (at > end) return size.height + 2f * radius
        val row = rows[(at.toInt() - first).coerceIn(0, rows.lastIndex)]
        return row.offset + (at - row.index) * row.size
    }
    // 选区很多时，跳过视口上方所有稳定区间，滚动不必逐行扫描整个目录。
    var lo = 0
    var hi = changes.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        val change = changes[mid]
        if (maxOf(change.from.bottom, change.to.bottom) <= first) lo = mid + 1 else hi = mid
    }
    var index = lo
    while (index < changes.size) {
        val change = changes[index++]
        if (minOf(change.from.top, change.to.top) >= end) break
        val band = change.at(p)
        if (band.opacity <= 0f || band.top >= end || band.bottom <= first) continue
        var bottom = band.bottom
        // 两条边接近时消除内侧接缝，拆分时由同一位置重新打开。
        while (index < changes.size) {
            val next = changes[index].at(p)
            if (next.top - bottom > 0.075f || next.opacity < 0.98f || band.opacity < 0.98f) break
            bottom = next.bottom
            index++
        }
        val pulse = if (change.from == change.to) 0f else 4f * p * (1f - p)
        val line = stroke * (1f + 0.24f * pulse)
        val x = margin + line / 2f + 7.dp.toPx() * (1f - band.opacity)
        val top = edge(band.top) + line / 2f
        val height = edge(bottom) - line / 2f - top
        if (height <= 0f || size.width <= x * 2f) continue
        drawRoundRect(
            color = color,
            topLeft = Offset(x, top),
            size = Size(size.width - x * 2f, height),
            cornerRadius = CornerRadius(radius * (1f + 0.22f * pulse)),
            alpha = band.opacity,
            style = Stroke(width = line),
        )
    }
}

/** 行边界持有器（0.1.59：不参与组合，避免每帧快照写）。 */
private class RowBoundsHolder {
    var coordinates: LayoutCoordinates? = null
    val value: androidx.compose.ui.geometry.Rect
        get() = coordinates?.takeIf { it.isAttached }?.boundsInWindow() ?: androidx.compose.ui.geometry.Rect.Zero
}

/**
 * 文件 / 文件夹行。
 *
 * 点击由外层 [Card] 统一接管（`pressFeedbackType = Sink` 提供按压缩放），内层
 * [BasicComponent] 不挂 onClick —— 避免两层可点击区域抢事件。
 * 多选用蓝框、底色和标题色标识，整行提供选中语义。
 */
@Composable
private fun FileRow(
    entry: FileEntry,
    selected: Boolean,
    selectionMode: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    revealActive: Boolean = false,
    staggerIndex: Int = 0,
    directorySizes: DirectorySizeCache,
    /**
     * 这一行**正被拖起**（0.1.34 t65）。
     *
     * ## 用户原话
     *
     * > 「拖动时**原按钮要有被选中的标识**」
     *
     * 「原按钮」= 最初按下、被拖走的那一行（不是底栏按钮 —— 拖动与底栏无关）。
     * 语义是"原件留下了一个位置痕迹"：它**还在列表里**（没有消失），但明显
     * 不是可点的普通行了。
     *
     * ## 视觉（两个维度，都用令牌，零硬编码颜色）
     *
     * | 维度 | 值 | 理由 |
     * |---|---|---|
     * | 整行不透明度 | `0.45` | 让"原件"退到背景，与跟手的副本（不透明）形成对比 |
     * | 卡片描边 | `primary`，1.5dp | 明确"这是被拿起来的那一个"，而不是"这一行坏了" |
     *
     * ⚠️ 只用 alpha 不够：0.45 的行与"读不进去的目录"（`onSurfaceVariantSummary` 压暗）
     * 观感接近，用户会以为是权限问题。加一圈 `primary` 描边之后语义才唯一。
     * ⚠️ 也不用缩放：行在列表里，缩放会让相邻行跳位。
     *
     * ## 为什么由调用点传 `Boolean` 而不是这里自己读 host
     *
     * `FileRow` 在 `LazyColumn` 里，一屏 20 行。若每行自己去读
     * `dragHost.draggedEntryId`（一个 `mutableStateOf`），拖动期间**每一帧**
     * 20 行都要重组。传 `Boolean` 之后，只有**被拖的那一行**参数变化 ⇒
     * 其余 19 行照常跳过重组。
     */
    dragged: Boolean = false,
    /**
     * 长按回调（0.1.24 t5）：交给 [BrowserState.fileContextMenu] 处理。
     *
     * ## 为什么参数是「条目 + 那一刻的窗口矩形」而不是「条目」
     *
     * 悬窗要"从被长按的那一行长出来"，所以它需要**行在 window 里的矩形**；
     * 而长按那一刻之后用户可能继续滚动，事后去量就错位了。因此矩形必须
     * 在**长按发生的那一帧**取一次并随回调一起交出去。
     *
     * `null` = 这一档不接长按（多选态下长按没有意义，勾选已经由点按负责）。
     */
    onLongPress: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    /**
     * **无障碍的长按动作**（0.1.28 t43 补，审计 N-14）。
     *
     * ## 为什么需要单独一参
     *
     * 接了拖放后 `onLongPress` 被置 `null`（`Card.combinedClickable` 完全放弃长按，
     * 长按交给 `CrossPaneDragHost` 的 `pointerInput` 独占 —— 那是 t33 修的串线）。
     *
     * **⇒ 但读屏（TalkBack）没有"手指按住不动"这个概念** —— 它只会发出
     *   「长按」这个**语义动作**。而 `onLongPress = null` 后 `combinedClickable`
     *   **不再挂 `onLongClick` 语义** ⇒ **读屏用户彻底失去长按入口**。
     *
     * ## 所以
     *
     * `Card` 的触摸长按仍为 `null`（手势归 host），但**语义树里补一份 `onLongClick`** ——
     * 走的是 `fileMenu.openForEntry` 那条既有路径（**不经过拖放**：读屏用户没法拖）。
     *
     * `null` = 不接（多选态 / 未接拖放时 `onLongPress` 已覆盖，不需要额外的语义入口）。
     *
     * ## ⚠️ 参数是 `Rect` 而不是 `()`（0.1.28 t45 修正）
     *
     * 悬窗要"从被长按的那一行长出来"，所以锚点矩形是**必需**的 —— 与触摸路径
     * （`onLongPress` 的 `Rect` 参数）同源，都取 `rowBoundsProvider()`。
     * 改前这里声明成 `() -> Unit`，于是调用方**只能**丢掉锚点；而锚点为 null 时
     * 悬窗会退回默认位置（屏幕中央），读屏用户看到的菜单"不是从那一行长出来的"。
     */
    onSemanticLongClick: ((androidx.compose.ui.geometry.Rect) -> Unit)? = null,
    rowBoundsHolder: RowBoundsHolder,
    /** 0.1.83：本栏共享的右滑位移状态（一次只位移一行）。 */
    swipeSelectState: RowSwipeSelectState? = null,
    /** 0.1.83：右滑越过阈值 ⇒ 触发多选。 */
    onRightSwipeSelect: (() -> SwipeSelectionUndo)? = null,
    /** 0.1.83：目录大小扫描的滚动闸门（滚动中不启动新的 statTree）。 */
    scrollActive: () -> Boolean = { false },
    /** 0.1.83：长按拖动是否已接管本次手势（右滑手势需让路）。 */
    longPressActive: () -> Boolean = { false },
    /** 0.1.71：刚被改名/新建/复制/移动过 ⇒ 标题用小米品牌色，直到目录刷新。 */
    recentlyChanged: Boolean = false,
    /** 0.1.71：这一行正在原地重命名（标题位置换成输入框）。 */
    inlineRenameActive: Boolean = false,
    inlineRenameState: TextFieldState? = null,
    onInlineRenameCommit: (() -> Unit)? = null,
    onInlineRenameBounds: ((androidx.compose.ui.geometry.Rect?) -> Unit)? = null,
) {
    val colors = MiuixTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val reveal = rememberItemReveal(revealActive = revealActive, staggerIndex = staggerIndex + 1)
    // 这一行"此刻"在 window 里的矩形（长按悬窗的形变起点）。
    //
    // 0.1.59 性能：这里原来用 `mutableStateOf`，而 `onGloballyPositioned`
    // 在滚动时每帧都会写入 ⇒ 每行每帧一次快照写 + 一次 Rect 分配。
    // 该值只被长按回调读取，**不参与组合** ⇒ 用普通持有器即可（无失效检查、
    // 无快照系统开销）。写入仍发生在布局阶段，长按事件读取的是最新值。
    val rowBoundsProvider: () -> androidx.compose.ui.geometry.Rect = { rowBoundsHolder.value }
    // 0.1.59 性能：行内选中底色 / 标题色改为**静态派生**。
    // 每行两个 `animateColorAsState` 会为每个可见行创建动画对象并在滚动时
    // 反复参与依赖比较；而这两个值只在用户点选时变化，静态切换足够。
    val selectedContainer = if (selected) {
        colors.primaryContainer.copy(alpha = 0.55f)
    } else {
        Color.Transparent
    }
    // ── 1.7.2 用户第 ④ 条：**列得出来、但读不进去**的条目要能一眼看出来 ──
    //
    // 背景：`/`、`/system`、`/vendor` 在没 root 时现在**都会列出目录名**（它们是
    // 755，能 `opendir`），而 `/data`、`/proc`、`/apex` 这类列表本身能出来、内容
    // 却进不去。用户要的就是"列表要出来，但读不了的要有区分"。
    //
    // 判据来自**数据层**（`EntryPermissions.readable`）：对共享存储信 `mode` 位，
    // 对系统路径走实时 `access`（见 `data/FileStat.kt` 的 `trustsModeBits`）。
    // UI 这里不做任何猜测，也不额外发起系统调用 —— 一行文字的颜色 + 一个锁图标。
    //
    // ⚠️ 只在**非可读**时改色，可读条目保持原样：否则 `/system` 里绝大多数条目都是
    // 可读的，把整页都调暗只会让界面显得坏了。
    val locked = entry.isDirectory && !entry.permissions.readable
    val titleColor = when {
        selected -> colors.primary
        // 0.1.71/0.1.72：除删除外的文件变更（改名/新建/复制/移动）后，条目名临时用
        // **小米品牌蓝**（主题 primary：#3482FF / 深色 #3D87FF）；目录刷新（返回再进入、
        // 手动刷新等）清掉 changedNames 后自动恢复正文色。
        recentlyChanged && !inlineRenameActive -> colors.primary
        // 读不进去：比正文暗一档（与隐藏条目同档），配合锁图标表达"进不去"。
        locked -> colors.onSurfaceVariantSummary
        entry.hidden -> colors.onSurfaceVariantSummary
        else -> colors.onSurface
    }
    // 摘要色（日期 + 大小）：与 Miuix `BasicComponentDefaults.summaryColor()`
    // 的默认值同源（`onSurfaceVariantSummary`），**是个常量**，不需要过渡动画 ——
    // 它只随主题变化，而主题变化本身会让整棵树重组。早先这里也套了
    // `animateColorAsState`，属于纯开销：每行一个动画对象、每帧参与依赖比较，
    // 却永远不会产生可见的过渡。
    val summaryColor = colors.onSurfaceVariantSummary
    // 0.1.70：虚拟兜底目录（/storage 失败后的 emulated、/storage/emulated 失败后的 0）
    // 没有任何真实日期/大小元数据 ⇒ 不读取也不显示灰色小字；下方标题因此垂直居中。
    // 其它真实条目若日期/大小都拿不到（subtitle 为空）同样只画标题并居中。
    val subtitle = if (entry.virtualFallback) {
        ""
    } else {
        rememberEntrySubtitle(entry = entry, directorySizes = directorySizes, scrollActive = scrollActive)
    }
    // 被拖起时整行压暗（`0.45`）+ 一圈 primary 描边。两者都走动画，
    // 于是"拿起 / 放下"是渐变而不是硬切（与工程里其它状态变化同一口径）。
    // 0.1.59 性能：拖起态是**一次性**视觉状态，不再为每一行常驻两个动画对象。
    val draggedAlpha = if (dragged) 0.45f else 1f
    Card(
        modifier = modifier
            // 0.1.83：右滑多选 —— pointerInput 放在 offset 外层，这样行位移后
            // 手指的局部坐标仍相对原行计算；位移只改 placement（不建图层）。
            .then(
                if (!inlineRenameActive && swipeSelectState != null && onRightSwipeSelect != null) {
                    Modifier.rowRightSwipeToSelect(
                        entryId = entry.id,
                        state = swipeSelectState,
                        longPressActive = longPressActive,
                        onTriggered = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onRightSwipeSelect()
                        },
                    )
                } else {
                    Modifier
                },
            )
            // 边框留在原位，使手指尚未松开时整个连续选区也保持闭合。
            .offset {
                val dx = if (swipeSelectState?.activeEntryId == entry.id) swipeSelectState.offsetPx else 0f
                IntOffset(dx.roundToInt(), 0)
            }
            .widthIn(max = ListContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Dimens.paneListHorizontalPadding, vertical = Dimens.listItemSpacing)
            // 0.1.59 性能：只在真的被拖起时挂 `graphicsLayer`。
            // 原实现无条件挂，每一行都会生成一个 RenderNode 图层（滚动时
            // 合成成本随可见行数线性增长）；未拖动时 alpha 恒为 1，这层纯属浪费。
            .then(
                if (dragged) {
                    Modifier.graphicsLayer { this.alpha = draggedAlpha }
                } else {
                    Modifier
                },
            )
            .itemRevealLayer(reveal)
            .onPlaced { rowBoundsHolder.coordinates = it }
            // ⭐ t43（审计 N-14）：**补齐无障碍的长按语义**。
            //
            // 接了拖放后 `Card.onLongPress = null`（手势归 host，见 t33）——
            // 而**读屏没有"按住不动"**，只会发"长按"这个语义动作 ⇒
            // 不补这一份，读屏用户就**彻底失去长按入口**。
            //
            // ⚠️ 只补语义（`semantics { onLongClick }`），**不碰触摸路径**：
            // 触摸长按仍由 host 的 `pointerInput` 独占。
            //
            // ─────────────────────────────────────────────────────────────
            // 🔴 0.1.28 t49：**`mergeDescendants = true` 不是可选项，是必需的**
            //
            // ## 实测症状（accept-028，instrumentation 探针）
            // ```
            // 节点 actions = 64('null'), 32('打开文件操作菜单')   ← 标签可见
            // longClickable = true
            // performAction(ACTION_LONG_CLICK) = **false**        ← 3/3 一致
            // before = NO_MENU   after = NO_MENU                  ← 菜单没弹
            // ```
            // 对照：同一探针对顶栏按钮的 `ACTION_LONG_CLICK` = **true**，
            //      对本行的 `ACTION_CLICK` 也正常 ⇒ 派发链路本身没问题。
            //
            // ## 根因（Compose 源码字节码实证，不是推测）
            //
            // `AndroidComposeViewAccessibilityDelegateCompat.performActionHelper`
            // 的 `ACTION_LONG_CLICK`(32) 分支读的是：
            // ```
            // node.getUnmergedConfig().getOrNull(SemanticsActions.OnLongClick)
            //          ↑ **Unmerged**（未合并）
            // ```
            // 而 `AccessibilityNodeInfo` 里那个 `actions=32('打开文件操作菜单')`
            // 来自**合并后**的 config（`mergeDescendants` 会把后代的语义并进边界节点）。
            //
            // ⇒ 两者看的**不是同一份数据**：
            // ```
            // 边界节点（miuix Card 内部 combinedClickable，shouldMergeDescendantSemantics = true）
            //   ├─ merged   config：含我们的 onLongClick ⇒ **读屏能"看到"这个动作**
            //   └─ unmerged config：**没有**我们的 onLongClick ⇒ performAction 读不到 ⇒ 返回 false
            // ```
            // **⇒ 于是"动作看得见、按了没反应"** —— 比"没有入口"更糟：
            //   读屏用户会听到"打开文件操作菜单"，双击执行却什么都不发生，且没有任何反馈。
            //
            // ## 为什么 `mergeDescendants = true` 能修
            //
            // 置 `true` 后，**我们这个 semantics 节点自己成为合并边界**：
            // 我们的 `onLongClick` 同时出现在它自己的 **unmerged** config 里
            // ⇒ `performAction` 读的就是它 ⇒ 必然读得到 ⇒ 返回 `true`。
            //
            // **这个推理与"我们的语义在 Card 内部还是外部"无关** —— 两种情况都成立，
            // 因为我们不再依赖"别人的边界节点替我们持有动作"。
            //
            // ⚠️ 不要改回 `mergeDescendants = false`（默认值）：那会让本判据重新变假绿。
            //   守门 `the semantic long click must own its merged node` 钉住这一点。
            .then(
                if (onSemanticLongClick != null) {
                    androidx.compose.ui.Modifier.semantics(mergeDescendants = true) {
                        onLongClick(label = "打开文件操作菜单") {
                            // 锚点与触摸长按**同源**（都读这一刻的行矩形）。
                            onSemanticLongClick(rowBoundsProvider())
                            true
                        }
                    }
                } else if (selectionMode) {
                    Modifier.semantics { this.selected = selected }
                } else {
                    androidx.compose.ui.Modifier
                },
            ),
        cornerRadius = Dimens.listItemSelectedCornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = selectedContainer,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = false,
        // 0.1.71：原地改名时点击行本身不导航/不开关；点输入框外由页面根手势保存。
        onClick = if (inlineRenameActive) ({}) else onClick,
        // 长按 → 文件操作悬窗（0.1.24 t5）。
        //
        // 锚点矩形在**长按回调里**现读 `boundsInWindow()`：那是这一行"此刻"的
        // 窗口坐标，正是 `CuFileContextMenu(anchorBounds = …)` 要的形变起点。
        // 用一个 `onGloballyPositioned` 缓存也行，但那会让**每一行**都多一个
        // 布局回调（1.8 万项目录里可见 12 行，滚动时每帧都有新行进场）——
        // 而长按是低频动作，现读一次更划算。
        onLongPress = if (inlineRenameActive) {
            null
        } else {
            onLongPress?.let { handler ->
                { handler(rowBoundsProvider()) }
            }
        },
    ) {
        val symlink = entry.symlinkState()
        val hasEndActions = symlink.visible || locked
        CuCompactFileRow(
            startAction = {
                Box(
                    modifier = Modifier.width(Dimens.listItemIconBoxSize),
                    contentAlignment = Alignment.Center,
                ) {
                // 图标口径统一收在 FileEntryIcon 里：
                // - 普通条目 → 类型色图标（文件夹暖金 / 图片绿 / 视频紫…），见
                //   `theme/CuFilesIconTints.kt`；
                // - `Android/data|obb/<包名>` 子目录 → 该应用自己的图标
                //   （异步 + 缓存加载，加载中 / 失败回退文件夹图标）。
                //
                // 选中时保留原图标类型色，蓝框和标题色表达选中状态。
                FileEntryIcon(entry = entry, size = Dimens.listItemIconSize)
                }
            },
            endActions = if (hasEndActions) {
                {
                    // 右侧只保留链接和权限标识，多选不挤占文件名空间。
                    SymlinkBadgeSlot(state = symlink)
                    // 锁标记：**列得出来、但进不去**（1.7.2 用户第 ④ 条）。
                    if (locked) LockedBadge()
                }
            } else {
                null
            },
        ) {
            // 标题 / 摘要自绘而不走 `title =` 参数：Miuix 的 String 版重载（Component.kt:91-98）
            // 内部渲染 Text 时**没有**传 `maxLines` / `overflow`，于是文字会在可用宽度不足时
            // 折行。走内容重载后按设置限制行数，多选时文本列宽保持一致。
            //
            // ## 1.0.0：字号改取 [Dimens] 令牌（用户第 ⑤ 条「文字缩小一点点」）
            //
            // `MiuixTheme.textStyles.headline1.fontSize` = 17sp、`body2` = 14sp 是 MIUI 的
            // 标准档，但在双栏（一栏 192dp）里偏大。改成 `Dimens.listItemTitleFontSize`
            // (16sp) / `listItemSummaryFontSize` (13sp) **只小 1sp**：
            //
            // - 用户原话是「缩小**一点点**」，15sp / 12sp 会让它明显比系统应用小一号；
            // - **单行 + 省略号的性质没有被改动**（`maxLines = 1` / `overflow = Ellipsis`
            //   原样保留），所以 F-03 的折行 bug 不会因为字号变化而复现 ——
            //   字号只影响"多远开始省略"，不影响"是否折行"。
            //
            // 这两条字号**走令牌、不走字面量**，以便实机比较后一处调节。
            //
            // ## 1.2.0：标题改读 [LocalFileNameMaxLines]（用户第 ⑥ 条）
            //
            // 用户原话：「**文件名**最大行数（1，2，3，4，5，默认 2，顺带把这个做出来，
            // 主界面文件夹/文件名显示的最大行数）」。所以：
            // - **标题**（就是名字）跟着设置折行，`maxLines` 由 local 提供；
            // - **摘要**（大小 · 日期 / 「文件夹」）**仍是 1 行**，理由见
            //   [LocalFileNameMaxLines] 的文档。
            //
            // ## 这一改动**没有**破坏 F-03 与性能结论
            //
            // F-03 的 bug 是「Miuix String 重载不传 `maxLines`/`overflow` ⇒ 名字被
            // 无限折行 ⇒ 行高从 138px 涨到 190px」。现在 `maxLines` 是**明确的
            // 1..5 有限值 + Ellipsis**，折行有上界 —— 这正是用户要的"最多 5 行"，
            // 与"无限折行"是两件事。
            //
            // 性能：「≥3 行同时空白 = 0 帧」那条结论来自 `BrowserPane` 的
            // **不透明推入**转场（新内容自己铺 `containerColor` 底、旧内容淡出），
            // 与行内文字行数**无关** —— 它保证的是"任何一帧都有可读内容"。
            // 多行只会让单行变高、可见行数变少，不会让转场出现空白帧。
            // 逐帧复测见 `docs/T2-SIDEBAR-TOPBAR.md` §3.4。
            //
            // 另外这里**没有**引入任何逐行测量 / `SubcomposeLayout` / 额外的
            // `remember`：读一个 CompositionLocal 是组合期的普通快照读，零成本；
            // 行高变化完全由 `LazyColumn` 的常规测量处理。
            val titleMaxLines = LocalFileNameMaxLines.current
            if (inlineRenameActive && inlineRenameState != null) {
                // 0.1.71：原地重命名 —— 直接在条目名位置换成紧凑输入框（保留图标与行位）。
                InlineRenameField(
                    state = inlineRenameState,
                    onCommit = onInlineRenameCommit ?: {},
                    onBounds = onInlineRenameBounds,
                )
            } else {
                Text(
                    text = entry.name,
                    fontSize = Dimens.listItemTitleFontSize,
                    fontWeight = FontWeight.Medium,
                    color = titleColor,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            // 0.1.70：没有灰色小字时不再渲染空摘要 Text（空串仍会占一行高，把标题顶到
            // 上半部）；直接省略后 CuCompactFileRow 的中心对齐会把文件夹名放在整行正中。
            if (subtitle.isNotEmpty()) {
                Text(
                    text = subtitle,
                    fontSize = Dimens.listItemSummaryFontSize,
                    color = summaryColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 0.1.71：原地重命名输入框。
 *
 * 直接占在条目名的位置：紧凑高度（不把行撑高一截）、主色描边 + 浅填充，明确是输入态。
 * 自己负责「上屏后请求焦点 → 唤起输入法」与把输入框窗口矩形回报给页面根手势
 * （点输入框以外任意空白区域保存）。
 */
@Composable
private fun InlineRenameField(
    state: TextFieldState,
    onCommit: () -> Unit,
    onBounds: ((androidx.compose.ui.geometry.Rect?) -> Unit)?,
) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    var laidOut by remember { mutableStateOf(false) }
    val bodyStyle = MiuixTheme.textStyles.body1
    val textStyle = remember(bodyStyle, colors.onSurface) {
        bodyStyle.copy(
            color = colors.onSurface,
            fontSize = Dimens.listItemTitleFontSize,
            fontWeight = FontWeight.Medium,
        )
    }
    val currentText = state.text.toString()
    val measuredTextPx = remember(currentText, textStyle, textMeasurer) {
        textMeasurer.measure(
            text = currentText.ifEmpty { " " },
            style = textStyle,
            maxLines = 1,
            softWrap = false,
        ).size.width
    }
    val measuredTextDp = with(density) { measuredTextPx.toDp() }
    DisposableEffect(Unit) {
        onDispose { onBounds?.invoke(null) }
    }
    LaunchedEffect(laidOut) {
        if (!laidOut) return@LaunchedEffect
        withFrameNanos { }
        runCatching { focusRequester.requestFocus() }
        keyboardController?.show()
    }
    // 0.1.73：边框只留**很小一丢丢**空隙（文字宽 + 左右各 3dp），仍然不贴字；
    // 最小 40dp、最大不超过行内容宽（超长名在框内横向滚动）。
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val fieldWidth = (measuredTextDp + 6.dp).coerceIn(40.dp, maxWidth)
        BasicTextField(
            state = state,
            modifier = Modifier
                .width(fieldWidth)
                // 0.1.74：不再用 heightIn 强制 30dp 高（那会把文本顶在框上部、下方空一大截）；
                // 高度交给单行文本自身 + 上下 2dp 内边距，文字上下间隙对齐。
                .clip(RoundedCornerShape(6.dp))
                .background(colors.surfaceContainerHigh)
                .border(1.dp, colors.primary, RoundedCornerShape(6.dp))
                .padding(horizontal = 3.dp, vertical = 2.dp)
                .focusRequester(focusRequester)
                .onGloballyPositioned {
                    onBounds?.invoke(it.boundsInWindow())
                    if (!laidOut) laidOut = true
                },
            textStyle = textStyle,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            onKeyboardAction = { onCommit() },
            lineLimits = TextFieldLineLimits.SingleLine,
            cursorBrush = SolidColor(colors.primary),
        )
    }
}

/**
 * 条目行右侧的**锁**标记：这一行**列得出来、但进不去**（1.7.2 用户第 ④ 条）。
 *
 * ## 为什么单独抽出来
 *
 * 判据只有一条（`isDirectory && !permissions.readable`），但要在**两处**一致：
 * 标题变暗（见 [FileRow] 的 `locked`）与这里的锁图标。放一处，避免将来只改一半。
 *
 * ## 为什么只有原生通道会显示它
 *
 * `permissions` 是**本进程以应用 uid** 实测出来的（见 `data/FileStat.kt`：共享存储
 * 读 `mode` 位、系统路径走实时 `access`）。Shizuku / Root 通道列出来的条目在这
 * 一层是 shell / root 的视角，本来就不会把"应用进不去"标成不可读 —— 那正是它们
 * 存在的意义。所以不需要额外判通道：**能读的地方就是可读**。
 *
 * ## 为什么用 12dp 而不是 19dp
 *
 * 12dp 在 420dpi 上约 31px，锁的轮廓仍然清晰，也给文件名留出空间。
 */
@Composable
private fun LockedBadge(modifier: Modifier = Modifier) {
    CuIcon(
        symbol = CuSymbols.lock,
        contentDescription = "此目录没有读取权限",
        size = 12.dp,
        tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = modifier,
    )
}

/**
 * 行副标题：**`26-12-06 12:04 6.73MB`**（1.7.0 用户第 ④ 条）。
 *
 * ## 用户原话
 *
 * > 主界面文件区域的文件夹小字那里区域（包含文件）**不显示文件夹**，改为显示
 * > `26-12-06 12:04 6.73MB` 这样的格式（文件大小自动决定单位 B，KB，MB，GB，TB，
 * > 文件夹大小统计总大小）
 *
 * 所以「文件夹」这三个字**从副标题里彻底消失** —— 文件夹与文件走**同一条格式**，
 * 区别只在大小从哪来：
 *
 * | 条目 | 时间 | 大小 |
 * |---|---|---|
 * | 文件 | `lastModified` | `size`（同步，`FileEntry` 里就有） |
 * | 文件夹 | `lastModified` | **递归统计**（异步，见 [DirectorySizeCache]） |
 *
 * ## 渐进式：先出日期，大小后补
 *
 * 用户说得很清楚：「**大小可以等加载出来后再加上**」。所以这条副标题是**两段式**：
 *
 * 1. **第一帧**：只有日期（`26-12-06 12:04`）。日期是 `lastModified`，`FileEntry`
 *    里现成的，零成本 —— 于是每一行在列表出现的那一帧就有内容，不会是一片 `—`；
 * 2. **统计完**：把大小补上（`26-12-06 12:04 6.73MB`）。
 *
 * 这一条对**文件**同样适用：文件的 `size` 虽然同步可得，但为了口径统一（同一列
 * 里不要"文件立刻有大小、文件夹一直空着"），两者都走"日期先出、大小后到"，
 * 只不过文件在**同一帧**就补齐（`produceState` 的初值）。
 *
 * ## 为什么用 `produceState` 而不是 `LaunchedEffect` + `mutableStateOf`
 *
 * `produceState` 的协程**跟着行的生命周期**走：行滚出屏幕（或列表换页）时组合被
 * 释放 ⇒ 协程被取消 ⇒ `DirectorySizeCache` 里的遍历在下一个目录边界退出，
 * **不会有一堆半截遍历继续吃 IO**。这正是用户第 ③ 条里「流畅」的一半。
 *
 * ## 为什么文件夹读不了时**不再**标「受限」，也不显示任何占位（1.7.1 第 ⑦ 条）
 *
 * 用户明确要求"不显示文件夹"。1.7.0 改成：读不了 ⇒ 大小显示 `—`（`SizeText.UNKNOWN`）。
 * 1.7.1 用户又进一步收紧了口径：
 *
 * > *「文件夹大小读取失败或不读时**什么都不显示，不要显示 -**」*
 *
 * 所以现在读不到（或还没读到）时**连占位符都不画** —— 副标题只剩日期那一半。
 * 信息并没有丢：用户点进去会看到 `PaneEmptyState` 里那段完整的权限解释
 * （那里本来就写着"去授权"或"这是系统限制"），比在副标题里挤一个字更说得清。
 */
@Composable
private fun rememberEntrySubtitle(
    entry: FileEntry,
    directorySizes: DirectorySizeCache,
    scrollActive: () -> Boolean = { false },
): String {
    entry.recordSummary?.let { return it }
    if (entry.document != null && entry.isDirectory) {
        return if (entry.lastModified > 0) SizeText.formatEntrySubtitle(entry.lastModified, "") else ""
    }
    // 文件：大小同步可得，但**日期仍是单独取**（见下面 `timePart` 的说明）。
    if (!entry.isDirectory) {
        // 文件摘要的缓存键：`id + size + lastModified`。条目本身不可变，
        // 这三项就足以判定摘要是否失效（同名文件被覆盖、大小或 mtime 变了自动重算）。
        // 缓存命中时**连 `SizeText` 都不进**，滚动期间零成本。
        val key = entry.id + "|" + entry.size + "|" + entry.lastModified
        fileSubtitleCache[key]?.let { return it }
        // ⚠️ 1.7.1 第 ⑦ 条：大小不可得时**只显示日期**，不显示 `—`。
        // 文件的 `size` 理论上总是可得，但 `-1` 是"没 stat 到"的合法取值 ——
        // 那时宁可少显示一半，也不要塞一个占位符（用户明确要求"不要显示 —"）。
        val text = SizeText.formatEntrySubtitle(
            epochMillis = entry.lastModified,
            sizeText = if (entry.size >= 0L) SizeText.formatSize(entry.size) else "",
        )
        fileSubtitleCache[key] = text
        return text
    }

    // 目录：日期立刻有、总大小异步（**走授权链**，见 `DirectorySizeCache` 的类文档）。
    //
    // `remember(entry.id)` 让"同一行在同一次组合里"只读一次 `peek`（同步、非阻塞）；
    // 真正的统计由 `produceState` 发起，命中缓存时不发协程（直接返回缓存值）。
    //
    // ## 1.7.1 第 ⑦ 条：读不到就**什么都不显示**
    //
    // 初值用空串而不是 `SizeText.UNKNOWN`（`—`）：用户原话是
    // 「文件夹大小读取失败或不读时**什么都不显示，不要显示 -**」。
    // 于是这一行的副标题在统计出来之前、以及统计失败之后，都只有日期。
    val initialSize = remember(entry.id) { directorySizes.peek(entry.path) ?: "" }
    val sizeText by produceState(initialValue = initialSize, entry.path, entry.id) {
        // 每帧都会重进这个协程只在 key 变时发生（换行 / 换目录），因此不会重复统计。
        if (value.isEmpty()) {
            // 0.1.59 性能：不在快速滚动时为一闪而过的文件夹启动递归 statTree。
            // 行被回收时 `produceState` 会取消这个协程（delay 可取消）；
            // 0.1.62：挪到 [Motion.DirectorySizeStartDelay]（260ms）后，统计只从静止画面开始。
            delay(Motion.DirectorySizeStartDelay)
            // 0.1.83：滚动 / 惯性滑动期间不启动新的目录大小统计；扫描途中一旦开始滚动
            // 立即取消这次扫描，避免初次启动一进来上下滑动时与列表读取抢 I/O 掉帧。
            // 滚动停下后如果该行仍在屏上，继续补统计（不因一次滚动永久丢失大小）。
            while (value.isEmpty()) {
                while (scrollActive()) delay(Motion.DirectorySizeScrollPollMillis)
                val measured: String? = coroutineScope {
                    val scan = async { directorySizes.sizeText(entry.path) }
                    val watcher = launch {
                        snapshotFlow { scrollActive() }.collect { active ->
                            if (active) scan.cancel()
                        }
                    }
                    try {
                        scan.await()
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                        null
                    } finally {
                        watcher.cancel()
                    }
                }
                if (measured != null) {
                    value = measured
                    break
                }
                // `null` 且不在滚动 ⇒ 读不到 / 通道失败：放弃本次（副标题只剩日期）。
                if (!scrollActive()) break
            }
        }
    }
    val time = remember(entry.id, entry.lastModified) {
        SizeText.formatTimestamp(entry.lastModified)
    }
    return if (time.isEmpty()) sizeText else if (sizeText.isEmpty()) time else time + " " + sizeText
}

/**
 * 文件副标题的**按条目缓存**。
 *
 * 原来每次重组都会重算一遍：大小格式化要做浮点除法与取整、日期更是每次
 * `SimpleDateFormat.format` + `new Date`。一屏 20 行、每帧重组一次就是每帧 20 次 ——
 * 滚动时这是纯浪费。LRU 上限 512：双栏一屏 26 行 + 来回滚动，够覆盖一轮浏览。
 */
private val fileSubtitleCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
        size > 512
}

/**
 * 空态 / 错误态：一句话 + 图标，居中但不抢列表的视觉重心。
 *
 * **权限失败时必须给出口**（F-01 的第 3 层）：早先这里只有一句「没有访问该目录的权限」，
 * 用户在浏览器里既看不到文件、也找不到任何补救入口，只能退回欢迎页重读协议再进授权页。
 * 现在 [FileOperationError.PermissionDenied] 会额外显示一个「去授权」按钮，
 * 直接跳到系统「所有文件访问权限」页；授权完回到前台会自动重探测并刷新列表。
 *
 * **[FileOperationError.SystemRestricted] 反过来：绝不显示「去授权」。**
 * 它对应 `Android/data`、`Android/obb` 下其他应用的目录 —— Android 11+ 起
 * 给多少权限都读不到（FUSE 层挡死）。这里若还摆一个授权按钮，就是骗用户去点一个
 * 已知没用处的开关；改成一句话解释清楚「这是系统限制，不是权限没开」。
 */
@Composable
private fun PaneEmptyState(
    error: FileOperationError?,
    keyword: String,
    onOpenProvider: (() -> Unit)? = null,
    onRequestPermission: () -> Unit = {},
) {
    val colors = MiuixTheme.colorScheme
    val textStyles = MiuixTheme.textStyles
    val permissionDenied = error is FileOperationError.PermissionDenied
    val systemRestricted = error is FileOperationError.SystemRestricted
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CuIcon(
            symbol = if (error != null) CuSymbols.lock else CuSymbols.folder,
            contentDescription = null,
            size = 28.dp,
            tint = colors.onSurfaceVariantSummary,
        )
        Text(
            text = when {
                error?.cause is com.cufiles.data.ArchivePasswordRequired -> "输入密码后可查看目录"
                error != null -> error.userMessage()
                keyword.isNotEmpty() -> "没有匹配的文件或文件夹"
                else -> "此目录为空"
            },
            style = textStyles.footnote2,
            color = colors.onSurfaceVariantSummary,
            textAlign = TextAlign.Center,
        )
        when {
            onOpenProvider != null -> {
                Spacer(Modifier.height(4.dp))
                Button(onClick = onOpenProvider, colors = ButtonDefaults.buttonColorsPrimary(),
                    minWidth = 0.dp, minHeight = 40.dp, insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp)) {
                    Text("打开软件", style = textStyles.button)
                }
            }
            permissionDenied -> {
                Text(
                    text = "授予「所有文件访问权限」后即可浏览",
                    style = textStyles.footnote2,
                    color = colors.disabledOnSecondaryVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Button(
                    onClick = onRequestPermission,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    minWidth = 0.dp,
                    minHeight = 40.dp,
                    insideMargin = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = "去授权",
                        style = MiuixTheme.textStyles.button,
                    )
                }
            }

            error == null && keyword.isEmpty() -> {
                Text(
                    text = "下拉可刷新",
                    style = textStyles.footnote2,
                    color = colors.disabledOnSecondaryVariant,
                )
            }

            // 原生通道的系统限制。
            //
            // **不给「去授权」** —— `MANAGE_EXTERNAL_STORAGE` 改不了这个结果
            // （FUSE 挡的是应用 uid 本身，不是那个权限）。
            // 但要说清楚**有另一条路**：Shizuku / Root 以 shell 或 root 身份 readdir，
            // 实测能正常列出 `Android/data`。早先这里写「授予权限也无法打开」，
            // 暗示「任何文件管理器都读不到」—— 那是错的，会让用户放弃一个可行的办法。
            //
            // 只留三段：标题（error.userMessage）、为什么、怎么办。
            // 之前多写了一段「在授权页切换通道后回到这里即可」—— 那是把「怎么办」
            // 又说了一遍，实机一看就能感到啰嗦（这段文字占了半屏）。
            systemRestricted -> {
                Text(
                    text = "Android 11 起，应用身份读不了别的应用的数据目录（「所有文件访问权限」也打不开）",
                    style = textStyles.footnote2,
                    color = colors.disabledOnSecondaryVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "改用 Shizuku 或 Root 通道即可浏览（在授权页切换后回到这里）",
                    style = textStyles.footnote2,
                    color = colors.disabledOnSecondaryVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
