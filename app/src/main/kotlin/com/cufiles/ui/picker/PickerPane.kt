package com.cufiles.ui.picker

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationError
import com.cufiles.ui.Dimens
import com.cufiles.ui.DirectoryPushHost
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.PullToRefresh
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.rememberPullToRefreshState
import top.yukonga.miuix.kmp.basic.verticalScrollBar
import top.yukonga.miuix.kmp.interfaces.ExperimentalScrollBarApi
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * **单栏**文件区域 —— 选择器的核心。
 *
 * ============================================================================
 * ## 「单栏占全部空间，不是双栏置空一栏」（用户反复强调的那一条）
 * ============================================================================
 *
 * 差别不在"画了几栏"，而在**宽度怎么分配**：
 *
 * ```
 * ❌ 双栏置空（错）                        ✅ 单栏占满（对）
 * Row(fillMaxSize) {                       Box(fillMaxSize) {
 *   BrowserPane(weight = 1f)   ← 真的有内容      PickerPane(fillMaxSize = 1.0)
 *   VerticalDivider(width = 1dp)              ← 没有第二栏、没有分隔线、没有 weight
 *   Box(weight = 1f) {}        ← 空的            }
 * }
 * ```
 *
 * 左边那种做法在 1080px 屏上会把列表压到 **539px**（一半），右边留一整块灰 ——
 * 用户看到的是"文件都挤在左边、右边什么都没有"。用户的原话正是
 * 「**单栏占全部空间，不要做成另一栏直接置空！**」。
 *
 * 因此本函数**不接收** slot / weight / 兄弟节点：它是一个 `fillMaxSize()` 的独立
 * 组合，调用点（[CuFilePickerActivity] 的 Scaffold content）直接铺满。
 *
 * ============================================================================
 * ## 与主界面「逻辑一致」指的是哪些逻辑
 *
 * 一致的是**数据与导航**，它们全部来自同一个 [PickerState.browser]（= `BrowserState`）：
 *
 * | 行为 | 实现 |
 * |---|---|
 * | 读目录 / 过期回包丢弃 / 保留区接管 | `BrowserState.load()`（**未改动**） |
 * | 进目录 / 上级 / 回退 / 前进 | `BrowserState.onEntryClick / goUp / back / forward` |
 * | 排序 / 隐藏文件 | `BrowserState.sortOrder / listFilter` |
 * | 目录转场方向（进右出左） | 本文件 `forwardTransition`（与主界面同一条判据） |
 * | 0.5s 闸门（短读取不闪骨架） | `Motion.SkeletonGateDelay`（**同一个常量**） |
 * | 下拉刷新 | `PullToRefresh` + `Motion.PullRefreshThreshold`（同一条路径） |
 *
 * 改的是**渲染**：没有栏头「已选 N/M」（选择器的已选数在顶栏）、没有激活槽概念
 * （只有一栏，不存在"操作哪一栏"）、复选框在左侧（见 [PickerRow]）。
 *
 * ============================================================================
 * ## 骨架 / 加载指示的 0.5s 闸门（与主界面同一条口径）
 * ============================================================================
 *
 * 主界面 1.7.1 第 ⑥ 条定下的口径是「**进入文件夹时如果加载低于 0.5s，不显示刷新动画**」。
 * 选择器必须一致 —— 否则用户从主界面点开选择器会觉得"这里卡一下"。
 * 所以这里完整照抄那套三段式（见 `BrowserPane` 的 `skeletonVisible`）：
 *
 * | 元素 | < 0.5s | ≥ 0.5s |
 * |---|---|---|
 * | 180ms 推入转场 | 照常 | 照常 |
 * | 骨架行 / 「正在加载…」 | **不显示** | 显示 |
 * | 下拉刷新圆环 | **不显示** | 显示 |
 */
@OptIn(ExperimentalScrollBarApi::class)
@Composable
fun PickerPane(
    state: PickerState,
    topInset: Dp,
    onScrolled: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    /**
     * 点了一行之后交给宿主的钩子。
     *
     * ## 为什么必须回调出去，而不是在 [PickerState] 里 setResult
     *
     * "单选 + 点文件 ⇒ 立刻返回"这一步需要 `setResult()` + `finish()`，那是
     * **Activity 的能力**。状态机里做不了（也不该做 —— 它要能被单测覆盖，
     * 而 `setResult` 需要真实 Activity）。所以分工是：
     *
     * - [PickerState.onRowClick] 只**改状态**（切勾选 / 发起导航），返回"这次点击
     *   有没有被就地消费"；
     * - 本回调拿到那个条目，由宿主决定"要不要现在就把结果交回去"。
     */
    onRowClicked: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val browser = state.browser
    val slot = state.slot
    val pane = browser.pane(slot)

    // 该画哪个页面：与主界面同一条"转场与数据解耦"的口径 ——
    // 点下文件夹的那一帧 `expected` 立刻变，转场马上开始，I/O 在后面跑。
    val visualLocation = pane.expected ?: pane.location ?: browser.current(slot)
    val contentReady = pane.location == visualLocation
    val loadingVisual = pane.loading && !contentReady

    // 0.1.62：与主界面同一套「宽限等数据 + 推入中暂缓放出真行」，避免在 180ms
    // 推入动画里组合整列 PickerRow / 卸载旧页。详见 `BrowserPane` 的同名段。
    var animatedLocation by remember { mutableStateOf(visualLocation) }
    var slideActive by remember { mutableStateOf(false) }
    // 只有"推入开始时数据还没到"的页面才需要把真行压到推入结束再显示；
    // 快目录（宽限内数据已到）让完整列表直接随推入滑入，不在结尾凭空跳出。
    var deferEntryReveal by remember { mutableStateOf(false) }
    LaunchedEffect(visualLocation, pane.location) {
        val target = visualLocation
        if (animatedLocation == target) return@LaunchedEffect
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

    // 0.5s 闸门（逐字同 `BrowserPane` 的三条实现要求：按页重置 / 内容一到就取消 /
    // 写状态不让 effect 重跑）。
    var skeletonVisible by remember(visualLocation) { mutableStateOf(false) }
    LaunchedEffect(visualLocation, contentReady) {
        if (contentReady) {
            if (skeletonVisible) skeletonVisible = false
            return@LaunchedEffect
        }
        if (skeletonVisible) return@LaunchedEffect
        kotlinx.coroutines.delay(Motion.SkeletonGateDelay)
        // 醒来后**实读**当前已加载目录：等待期间内容到达 ⇒ 不许再把骨架点亮。
        if (browser.pane(slot).location != visualLocation) skeletonVisible = true
    }
    val loadingChromeVisible = loadingVisual && skeletonVisible
    val pullState = rememberPullToRefreshState(refreshThreshold = Motion.PullRefreshThreshold)
    val indicatorActive = browser.isRefreshing(slot) || loadingChromeVisible

    Column(
        modifier = modifier
            .fillMaxSize()
            // 单栏是一张**浮在灰底上的卡片**，与主界面每栏同一种材质
            // （`surfaceContainer`：浅色 #FFFFFF / 深色 #232428）。
            // 顺序不能换：clip 必须在 background 之前，否则圆角外漏直角。
            .padding(
                horizontal = Dimens.paneCardInset,
                vertical = Dimens.paneCardInset,
            )
            .clip(RoundedCornerShape(Dimens.paneCardCornerRadius))
            .background(colors.surfaceContainer),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            PullToRefresh(
                isRefreshing = indicatorActive,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
                pullToRefreshState = pullState,
                contentPadding = PaddingValues(top = topInset + Motion.PullIndicatorTopInset),
                refreshTexts = listOf("下拉刷新", "松开刷新", "正在刷新", "刷新完成"),
            ) {
                DirectoryPushHost(
                    target = animatedLocation,
                    forward = ::pickerForwardTransition,
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    // 新内容自己铺一层卡片底色 —— 与主界面**同一个理由**：
                    // 推入过程中新旧两页会重叠，没有这层底会出现两套文件名叠影。
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(colors.surfaceContainer),
                    ) {
                        PickerList(
                            state = state,
                            topInset = topInset,
                            onScrolled = onScrolled,
                            page = page,
                            contentReady = page == pane.location,
                            suppressEntryReveal = slideActive && deferEntryReveal && page == animatedLocation,
                            loading = pane.loading,
                            loadingChrome = loadingChromeVisible,
                            onRowClicked = onRowClicked,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 目录切换方向：新路径更深 = 前进（从右进），更浅 = 返回（从左进），
 * 同深度按前进处理。与主界面 `BrowserPane.forwardTransition` **同一条判据**。
 */
private fun pickerForwardTransition(
    from: com.cufiles.core.FileLocation,
    to: com.cufiles.core.FileLocation,
): Boolean {
    val fromDepth = com.cufiles.core.PathBreadcrumb.split(from).size
    val toDepth = com.cufiles.core.PathBreadcrumb.split(to).size
    return toDepth >= fromDepth
}

/**
 * 列表本体。
 *
 * @param page 这一页代表的位置（转场期间新旧两页并存，`state.loadedLocation` 只有一个值）。
 * @param contentReady [page] 的内容是否已到位。
 * @param loading 是否仍在读取。
 * @param loadingChrome 是否允许画骨架（0.5s 闸门后的 `loading`）。
 */
@OptIn(ExperimentalScrollBarApi::class)
@Composable
private fun PickerList(
    state: PickerState,
    topInset: Dp,
    onScrolled: (Boolean) -> Unit,
    page: com.cufiles.core.FileLocation,
    contentReady: Boolean,
    suppressEntryReveal: Boolean = false,
    loading: Boolean,
    loadingChrome: Boolean,
    onRowClicked: (FileEntry) -> Unit,
) {
    val browser = state.browser
    val slot = state.slot
    val pane = browser.pane(slot)
    // 滚动状态跟着目录走（换目录回到顶部）—— 与主界面同一条口径。
    val listState = key(page) { rememberLazyListState() }
    val visible = remember(contentReady, suppressEntryReveal, pane.entries, page, state.request) {
        if (contentReady && !suppressEntryReveal) state.visibleEntries(pane.entries) else emptyList()
    }
    val pageEntries = if (contentReady && !suppressEntryReveal) visible else null
    val pageIsCurrent = contentReady
    // 「..」行要不要画：选文件夹时它是**唯一的导航手段**（列表里没有文件），
    // 选文件时也一样。只要有上级就给。
    val interactive = contentReady && page == state.current && !suppressEntryReveal
    val latestScrolled by androidx.compose.runtime.rememberUpdatedState(onScrolled)
    LaunchedEffect(listState, interactive) {
        if (interactive) androidx.compose.runtime.snapshotFlow { listState.canScrollBackward }.collect { latestScrolled(it) }
    }
    val canGoUp = interactive && state.canGoUp

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .overScrollVertical()
            .scrollEndHaptic()
            .verticalScrollBar(listState),
        contentPadding = PaddingValues(top = topInset, bottom = Dimens.listBottomInset),
        horizontalAlignment = Alignment.CenterHorizontally,
        overscrollEffect = null,
    ) {
        item(key = "picker-parent", contentType = "parent") {
            PickerParentRow(
                enabled = canGoUp,
                onClick = state::goUp,
            )
        }

        if (pageEntries == null && loadingChrome) {
            // ── 超过 0.5s 的加载：骨架 + 内容区指示器（与主界面同一套） ──
            item(key = "picker-loading-head", contentType = "loading-head") {
                PickerLoadingHeader(loading = loading)
            }
            items(
                count = PICKER_SKELETON_ROWS,
                key = { index -> "picker-skeleton-" + index },
                contentType = { "skeleton" },
            ) { index ->
                PickerSkeletonRow(index = index)
            }
        } else if (pageEntries == null) {
            // 未满 0.5s：**什么都不加**（列表里只有上面那条「..」行 = 真内容）。
            // 与主界面 1.7.1 第 ⑥ 条同一个口径：短读取一帧骨架都不出现。
        } else if (pageEntries.isEmpty() && !(pageIsCurrent && pane.loading)) {
            item(key = "picker-empty", contentType = "empty") {
                PickerEmptyState(
                    error = if (pageIsCurrent) pane.error else null,
                    // 选文件夹时"空"有第二层含义：这个目录里没有**子目录**（只有文件）。
                    // 提示必须区分开 —— 说"此目录为空"而用户明明看到过文件，是错的。
                    directoriesOnly = !state.request.showsFiles,
                    keyword = browser.keywordFor(slot),
                )
            }
        } else {
            itemsIndexed(
                items = pageEntries,
                key = { _, entry -> entry.id },
                contentType = { _, _ -> "entry" },
            ) { _, entry ->
                PickerRow(
                    entry = entry,
                    selected = state.selection.isSelected(entry),
                    showCheckbox = state.showCheckbox(entry),
                    enabled = interactive && state.rowEnabled(entry),
                    onClick = {
                        if (page == state.current && state.onRowClick(entry)) onRowClicked(entry)
                    },
                )
            }
        }
    }
}

/** 骨架行数：一屏可见约 12 行，取 8 行足够表达"内容正在来"。与主界面同一个值。 */
private const val PICKER_SKELETON_ROWS = 8

/**
 * 内容区里的「正在加载」+ 无限旋转指示器。
 *
 * 与主界面 `PaneLoadingHeader` 同一套（同尺寸、同色、同文案）：这里是"这个目录里
 * 有什么，正在读"，而下拉刷新圆环回答的是"这一栏在忙" —— 两个不同问题、两个位置。
 */
@Composable
private fun PickerLoadingHeader(loading: Boolean) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .widthIn(max = PickerListContentMaxWidth)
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

/** 骨架行：图标位 + 名字条 + 大小条（与主界面同尺寸、同错开比例）。 */
@Composable
private fun PickerSkeletonRow(index: Int) {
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
    Row(
        modifier = Modifier
            .widthIn(max = PickerListContentMaxWidth)
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.paneListHorizontalPadding + Dimens.listItemHorizontalPadding,
                vertical = Dimens.listItemVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(Dimens.listItemIconSize)
                .clip(RoundedCornerShape(4.dp))
                .background(colors.surfaceContainerHigh),
        )
        Column(modifier = Modifier.weight(1f)) {
            // 名字条 / 大小条：宽度是**比例**（不是 dp），因此在任意栏宽下都不会溢出；
            // 高度取 `Motion.Skeleton*` 令牌（与主界面同一个值）。
            // 顺序先 height 再 fillMaxWidth(fraction)：`height` 只约束高度方向。
            Box(
                Modifier
                    .height(Motion.SkeletonTitleHeight)
                    .fillMaxWidth(nameFraction)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.surfaceContainerHigh),
            )
            Spacer(Modifier.height(Motion.SkeletonBarGap))
            Box(
                Modifier
                    .height(Motion.SkeletonSummaryHeight)
                    .fillMaxWidth(sizeFraction)
                    .clip(RoundedCornerShape(4.dp))
                    .background(colors.surfaceContainerHigh),
            )
        }
    }
}

/**
 * 空态 / 错误态。
 *
 * 与主界面 `PaneEmptyState` 的口径一致，但**多一条选文件夹专用的文案**（见调用点）：
 * 「选择文件夹时不显示文件」意味着一个只有文件的目录在这里看起来是空的 ——
 * 此时说"此目录为空"会让用户以为自己的文件丢了。
 */
@Composable
private fun PickerEmptyState(
    error: FileOperationError?,
    directoriesOnly: Boolean,
    keyword: String,
) {
    val colors = MiuixTheme.colorScheme
    val icon = if (error != null) CuSymbols.lock else CuSymbols.folder
    val title = when {
        error == FileOperationError.PermissionDenied -> "没有访问该目录的权限"
        error == FileOperationError.SystemRestricted -> "系统限制，无法读取该目录"
        error != null -> "读取失败"
        keyword.isNotBlank() -> "没有匹配的条目"
        directoriesOnly -> "这里没有子文件夹"
        else -> "此目录为空"
    }
    val summary = when {
        error == FileOperationError.PermissionDenied ->
            "请在系统设置里授予「所有文件访问权限」后重试"
        error == FileOperationError.SystemRestricted ->
            "Android 11 起，其他应用的数据目录不对普通应用开放"
        error != null -> "换一个目录试试"
        directoriesOnly -> "只能选择文件夹，所以这里不显示文件"
        else -> ""
    }
    Column(
        modifier = Modifier
            .widthIn(max = PickerListContentMaxWidth)
            .fillMaxWidth()
            .padding(horizontal = Dimens.paneListHorizontalPadding, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CuIcon(
            symbol = icon,
            contentDescription = null,
            size = 28.dp,
            tint = colors.onSurfaceVariantSummary,
        )
        Text(
            text = title,
            fontSize = Dimens.listItemTitleFontSize,
            color = colors.onSurfaceVariantSummary,
        )
        if (summary.isNotEmpty()) {
            Text(
                text = summary,
                fontSize = Dimens.listItemSummaryFontSize,
                color = colors.onSurfaceVariantSummary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
