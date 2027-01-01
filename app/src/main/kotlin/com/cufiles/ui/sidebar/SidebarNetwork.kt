package com.cufiles.ui.sidebar

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnection
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuRemoteFailureLine
import com.cufiles.ui.components.CuRemoteLoadingStatus
import com.cufiles.ui.components.CuRemoteOpenPhase
import com.cufiles.ui.components.CuRemoteRetryHitSize
import com.cufiles.ui.components.CuRemoteRetryIconSize
import com.cufiles.theme.CuSidebarLoadingText
import com.cufiles.ui.browser.CuIconAction
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.remote.RemoteProtocolBadge
import com.cufiles.ui.remote.networkRowAddressLine
import com.cufiles.ui.remote.networkRowTitle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import com.cufiles.ui.settings.CuSmallTitle
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Add
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Close1
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.icon.symbol.Edit
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 侧栏的**网络分组**与**「后台连接」动态分组**（1.5.0 用户第 ⑩ 条，0.1.21 第 ④⑤ 条重做行）。
 *
 * ## 用户原话（0.1.21 第 ④ 条，逐条对应到下面的结构）
 *
 * > 「**图标用 6 个选择网络存储协议的悬窗前面显示的图标**，后面标题显示连接地址
 * > （**若备注了显示备注内容**），标题下显示灰色小字为 `协议名://user@连接地址`
 * > （**若打开了在侧拉栏隐藏地址则不显示，直接显示标题**，不影响标题因没填备注而也
 * > 显示地址的情况，**注意灰色小字去掉后标题位置也要对应变化以居中**），
 * > **向右滑**网络存储显示删除与编辑图标，编辑就又打开那个配置界面就行（里面填充当前
 * > 数据），向右滑**视觉上先滑出编辑，再是删除**，**从左到右顺序先是删除，再是编辑**」
 *
 * ### ⑤ 图标：与协议浮层**同一个** [RemoteProtocolBadge]
 *
 * 用户要求"用 6 个选择网络存储协议的悬窗前面显示的图标"。所以两侧**共用一个函数**：
 * 浮层行里画的是它，列表行里画的也是它 —— 缩写规则（`WebDAV → DAV`）因此不可能漂移。
 *
 * ### ⑥ 标题 / 灰色小字 / 垂直居中
 *
 * | 情形 | 标题 | 灰色小字 | 标题位置 |
 * |---|---|---|---|
 * | 有备注 + 未隐藏地址 | 备注 | `协议://user@地址` | 两行 |
 * | 有备注 + 隐藏地址打开 | 备注 | **无** | **垂直居中** |
 * | 无备注 | 地址 | **无**（否则与标题重复） | **垂直居中** |
 *
 * 第三行是用户那句话的关键："**不影响标题因没填备注而也显示地址的情况**" ——
 * 隐藏地址开关只该掐掉小字，不该把标题里的地址一起灭掉。
 *
 * ### ⑦ 右滑动作：视觉顺序 vs 排列顺序（这两件事不矛盾，但要讲清楚）
 *
 * 用户同时说了两句看起来相反的话：
 *
 * > 「向右滑**视觉上先滑出编辑，再是删除**，**从左到右顺序先是删除，再是编辑**」
 *
 * 两者可以同时成立，取决于动作条**藏在哪里**：
 *
 * ```
 * 静止（offset = 0）：                                  [ 内容 ................ ]
 *                         ↑ 动作条整体在内容**左侧的负区**，被容器裁掉看不见
 *                         [删除][编辑][ 内容 ................ ]
 *                          ←负区→  ↑ 右边缘正好贴内容左沿
 *
 * 滑到一半（offset = W）：        [编辑][ 内容 ................ ]
 *                                  ↑ 先出现的必然是**靠内容最近**的那个 = 编辑
 *
 * 全滑开（offset = 2W）：    [删除][编辑][ 内容 ................ ]
 *                             ↑ 第二个出现的是更外面的那个 = 删除
 * ```
 *
 * 也就是说：动作条放在**负偏移区**（右边缘贴内容左沿），随内容位移一起向右被"拖出来"，
 * 于是**先露出编辑、后露出删除**（视觉顺序 ✓），而**排满时左到右正好是删除、编辑**
 * （排列顺序 ✓）。如果反过来把动作条摆在 `[0, 2W]`，那么一滑就先露出最左边那个 ——
 * 视觉顺序会变成"先删除"，与用户描述相反。
 *
 * ### ⑧ 为什么用 `draggable` 而不是 miuix 的某个 swipe 组件
 *
 * 逐包核对过 `miuix-ui 0.9.5-rc03`：`basic/` 里只有 `SnackbarSwipeToDismissValue`
 * （那是给 Snackbar 用的，不是"列表行右滑出动作"），没有任何 swipe-action 组件。
 * AndroidX 的 `SwipeToDismissBox` 在 `material3` 里、语义是"滑走即删除"（不是"滑出两个
 * 按钮"），而且它不带"先编辑后删除"的分段露出。所以这一块必须自绘 ——
 * 但**位移与回弹全部走 `Motion` 令牌**，观感与抽屉、分组折叠同一套物理。
 */

// ═══════════════════════ 0.1.23：行内核换成 miuix 骨架 ═══════════════════════
//
// ## 这一版删掉了什么（不是风格调整，是骨架换掉）
//
// | | 0.1.21 / 0.1.22（被审计判 REDO） | **0.1.23（本文件）** |
// |---|---|---|
// | 行高 | 硬编码 `NetworkRowHeight = 48dp`（两行时 56dp） | **不写死**，由 `BasicComponent` 的 56dp 下限 + 内容决定 |
// | 行容器 | 自绘 `Row` + 自接 `combinedClickable` + `pressable(SinkFeedback)` | **`Card(Transparent, Sink)`**（与「本地」组同一个 `Card`） |
// | 行内容 | 自己 `Column { Row { Text + Text } }` 排两段 | **`BasicComponent`** 的 `startAction` / 内容槽 / `endActions` |
// | 标题字号 | `body2`(14sp) | **`headline1.fontSize`(17sp)** —— 与「本地」组同一档 |
// | 摘要 | `onSurfaceVariantSummary` + **额外 `alpha 0.9`** | `onSurfaceVariantSummary`（令牌原值，不再乘 alpha） |
// | 行内水平内边距 | `14dp` | **`16dp`** —— 与「本地」组的 `SidebarRowHorizontalPadding` 同值 |
//
// 依据：`docs/T3-SKELETON-AUDIT.md` §10.0.1 判定这是**结构错**而不是缺属性 ——
// 只改三个常量（48→56、body2→headline1、去掉 alpha）之后 `BasicComponent` 仍是 0 处，
// 按压反馈仍是两套实现，下一轮 grep 会再报一次。所以三个常量一起消失，
// 由 `Card` + `BasicComponent` 接管行高、行内边距、按压反馈与内容色。
//
// ## 右滑手势**保留**（用户 0.1.21 第 ④ 条，不能因为换骨架就丢）
//
// 结构从「自绘 Row + 自绘动作条」变成：
//
// ```
// Box(裁切)
// ├── Card(Transparent, 动作条):  [删除][编辑]     ← 在内容之下、左移出可视区（§⑦）
// └── Card(Transparent, Sink, onClick/onLongPress) ← 内容层，随 dragPx 平移
//       └── BasicComponent(startAction = 协议徽标, endActions = 临时徽标)
// ```
//
// `BasicComponent` 不提供"行内容可横向平移"的能力（这是审计承认的真实技术约束），
// 所以位移仍由外层 `Modifier.draggable` + `offset` 承担 —— **手势在行外，行内核是 miuix**。
// 两者的分工写在这里，避免后来的人以为"draggable 还在 = 骨架没换"。

/**
 * 行内水平内边距 —— **与「本地」组的 `SidebarRowHorizontalPadding` 同值（16dp）**。
 *
 * 0.1.21 这里是 14dp。审计 §4.3 说明这条差异在实机上几乎看不出（网络的徽标略小，
 * 把 2dp 吃掉了），但既然是"两个分组要读起来一样"，就统一成 16dp：
 * 它同时是 `BasicComponentDefaults.InsideMargin` 的水平值，不再是一个自造的例外。
 */
private val NetworkRowInsidePadding = 16.dp

/**
 * 行内垂直内边距 —— **与「本地」组的 `SidebarRowVerticalPadding` 同值（10dp）**。
 *
 * 行高因此不再写死：`10 + 标题行 + 摘要行 + 10`（两行时实测 61.3dp，与「本地」组同档），
 * 只有标题时由 `BasicComponent` 的 `heightIn(min = 56.dp)` 兜住。
 */
private val NetworkRowInsideVerticalPadding = 10.dp

/**
 * 行与行之间那条分隔线的左缩进（**16dp**，与「本地」组的分隔线同一条竖线）。
 *
 * 审计 §10.1 的草图写的是「16 + 徽标 22 + 12」，但同一个抽屉里「本地」组的分隔线是
 * `SidebarDividerInset = 16dp`（不越过图标）。两者不一致时，用户看到的是**同一个抽屉里
 * 两种缩进**，那是比"缩进多少"更明显的问题。所以这里取与「本地」组相同的 16dp。
 */
private val NetworkDividerInset = 58.dp

/** 右滑动作的单个动作宽度。 */
private val NetworkSwipeActionWidth = 64.dp

/** 右滑动作总宽度（两个动作）。 */
private val NetworkSwipeActionsWidth = NetworkSwipeActionWidth * 2

/**
 * 右滑动作条的高度（**不是行高**）。
 *
 * 它只是两个动作按钮的盒子高度，取 miuix 行高下限 56dp，于是与内容层的
 * `BasicComponent` 在视觉上同高。**行高本身不再由它决定**（0.1.21 的
 * `NetworkRowHeight = 48dp` 同时管这两件事，正是"行高硬编码"的来源）。
 */
private val NetworkSwipeActionHeight = 56.dp

/**
 * 「同一时刻只允许一行展开」的**组内共享状态**（0.1.23 用户第 ③ 条）。
 *
 * ## 为什么需要一个显式的状态对象，而不是每行各管各的
 *
 * 每行都有自己的一份 `Animatable`，这在"拖动自己"时完全够用；但**收起别人**
 * 必须有一个跨行的通信点 —— 打开 B 的那一刻要通知 A 去播收起动画。
 * 用一个 `mutableStateOf` 记住"当前展开的是哪一行"，每行在自己的
 * `LaunchedEffect(openId)` 里检查"不是我 ⇒ 收起"，收起的动画仍然走各自的弹簧
 * （不是硬置 0），于是两行之间的交接是**两段弹簧同时跑**，读起来是
 * "这一行滑开、那一行同时收回去"。
 *
 * ## 为什么在 `SidebarNetworkGroup` 里 `remember` 而不是放在 `SidebarScreen`
 *
 * 作用域只应该是**同一张分组卡片**：跨分组（网络 / 后台连接）不存在"同时展开"
 * 的问题（后台连接那一组根本没有右滑动作）。放在这一层还有一个好处：
 * 折叠分组 → 再展开时状态随组合一起重建，不会留一个"幽灵展开行"。
 */
@Stable
internal class SidebarSwipeState {
    /** 当前展开的那一行（`null` = 全部收起）。 */
    var openId: String? by mutableStateOf(null)
        private set

    /** 记一行展开（自动收起别人 —— 别人靠读 [openId] 自己播收起动画）。 */
    fun open(id: String) {
        openId = id
    }

    /** 把 [id] 从"展开"里摘掉；只有它确实是当前展开行时才清（避免误清别人的账）。 */
    fun clearIf(id: String) {
        if (openId == id) openId = null
    }
}

/**
 * 「网络」分组：已保存的网络存储列表。
 *
 * @param stores 已保存的配置（顺序即显示顺序）。
 * @param expanded 分组是否展开。
 * @param onToggle 折叠 / 展开。
 * @param onOpen 点击一行：连接并把激活栏切到它的远程根目录（由 controller 做）。
 * @param onEdit 右滑露出的「编辑」：打开配置界面并**预填当前数据**（用户第 ④ 条）。
 * @param onDelete 右滑露出的「删除」。
 * @param onLongPress 长按一行：打开动作面板（编辑 / 删除 / 连接），右滑的备用入口。
 * @param emptyHint 没有已保存项时的一行说明（不是假按钮，只是提示去哪加）。
 */
@Composable
internal fun SidebarNetworkGroup(
    stores: List<RemoteConfig>,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpen: (RemoteConfig) -> Unit,
    onEdit: (RemoteConfig) -> Unit,
    onDelete: (RemoteConfig) -> Unit,
    onLongPress: (RemoteConfig) -> Unit,
    emptyHint: String,
    modifier: Modifier = Modifier,
    // ── 0.1.24 t9 P0 修复：加载 / 失败态（**刻意不给默认值**）──────────────
    //
    // ## ⚠️ 为什么**不**给默认值
    //
    // 本轮 `mountTypes = { null }` 那个默认值**静默关掉了防自身判据，导致 P0 数据丢失**。
    // 这里若给 `= { CuRemoteOpenPhase.Idle }` 默认值，就是**同一个坑**：
    // 漏传时编译照过、界面照常 —— 而指示器**永远不会出现**，
    // 表现为"点了完全没反应"（本轮 `acceptance-engineer` 实测到的正是这个）。
    //
    // **不给默认值 ⇒ 漏传变编译错误**，由编译器守，而不是靠人记得。
    openPhaseOf: (String) -> CuRemoteOpenPhase,
    openFailureOf: (String) -> String,
    onRetryRemote: (RemoteConfig) -> Unit,
) {
    val colors = MiuixTheme.colorScheme

    // ── 新增进场的**记账**（用户第 ③ 条末句）──────────────────────────────
    //
    // 用户原话：
    //
    // > 「然后侧栏的网络分组下**从上至下动画多出这个选项**（**若未展开先展开再显示这个动画过程**）」
    //
    // 两件事要在正确的顺序上发生：
    //
    // 1. 分组折叠时先**展开**（那是父级 `AnimatedVisibility` 的 `expandVertically`）；
    // 2. 展开之后再让**新那一条**从上至下长出来（`expandVertically + fadeIn`）。
    //
    // 所以需要记账：哪些 id 是"已经显示过的"。第一次组合时把当时**所有** id 都记为
    // 已显示（**不播进场** —— 否则打开抽屉时六条会一起从 0 高度长出来，像加载抖动）；
    // 之后新增的 id 不在表里 ⇒ 它自然成为唯一一个 `visible = false → true` 的节点，
    // `AnimatedVisibility` 就会为它播一次进场。**不需要维护"谁是新加的"这个显式状态。**
    //
    // 用 `mutableStateListOf` 而不是 `Set`：它变化时要驱动重组（`AnimatedVisibility`
    // 的 `visible` 读的就是它）。
    val revealedIds = remember { mutableStateListOf<String>() }
    // 「同一时刻只允许一行展开」的组内共享状态（见 [SidebarSwipeState]）。
    val swipeState = remember { SidebarSwipeState() }
    LaunchedEffect(stores.map { it.id }, expanded) {
        val ids = stores.map { it.id }
        if (ids.isEmpty()) {
            // 全删光 ⇒ 退化成空列表提示；下次再加时仍按"首次"处理（不播进场）。
            revealedIds.clear()
            return@LaunchedEffect
        }
        if (revealedIds.isEmpty()) {
            revealedIds.addAll(ids)
            return@LaunchedEffect
        }
        val fresh = ids.filterNot { it in revealedIds }
        if (fresh.isEmpty()) {
            // 只是删除了某条（或顺序变了）：把已经不存在的 id 清掉，不播任何进场。
            revealedIds.retainAll(ids.toSet())
            return@LaunchedEffect
        }
        // 先让父级展开动画走起来（`Motion.StateChange` = 200ms），再放新行进场。
        // 折叠 → 展开时等一档；本来就展开着就立刻播。
        if (!expanded) delay(SidebarNetworkRevealDelayWhenCollapsedMillis)
        // 除最后一条外全部直接显示（一次保存只新增一条；若历史数据一次到位，
        // 只让最新的那条播，避免整块列表抖动）。
        revealedIds.addAll(fresh.dropLast(1))
        delay(SidebarNetworkRevealFirstFrameMillis)
        revealedIds.add(fresh.last())
    }
    SidebarGroupHeader(
        title = "网络存储",
        expanded = expanded,
        onToggle = onToggle,
        modifier = modifier,
    )
    // 折叠动画与「本地」分组同一套（`expandVertically + fadeIn`），
    // 这样两个分组展开/收起的手感一致 —— 用户在第 ③ 条里要求"过渡统一"。
    AnimatedVisibility(
        visible = expanded,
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
            if (stores.isEmpty()) {
                // 空分组**不画空卡片**：一张什么都没有的白卡会被读成"加载失败"。
                // 这里是一行提示 + 一枚图标，告诉用户加号在哪、能加哪六种协议。
                SidebarNetworkEmptyHint(emptyHint)
                return@Column
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.defaultColors(color = colors.surfaceContainer, contentColor = colors.onSurface),
                cornerRadius = SidebarGroupCornerRadius,
                insideMargin = PaddingValues(0.dp),
            ) {
                stores.forEachIndexed { index, config ->
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = NetworkDividerInset),
                            color = colors.dividerLine,
                        )
                    }
                    // 新增的那一条走一次「从上至下长出来」；其余行 `visible` 恒为 true
                    // ⇒ `AnimatedVisibility` 首帧就是终态，**一帧动画都不播**。
                    AnimatedVisibility(
                        visible = config.id in revealedIds,
                        enter = expandVertically(Motion.standard(Motion.StateChange)) +
                            fadeIn(Motion.standard(Motion.ContentFade)),
                        exit = fadeOut(Motion.standard(Motion.ContentFade / 2)) +
                                shrinkVertically(Motion.standard(Motion.StateChange)),
                    ) {
                        SidebarSwipeableNetworkRow(
                            config = config,
                            swipeState = swipeState,
                            onClick = { onOpen(config) },
                            onEdit = { onEdit(config) },
                            onDelete = { onDelete(config) },
                            onLongClick = { onLongPress(config) },
                            revealKey = stores.size,
                            // 0.1.24 t9 P0：把 host 的真值传到底（见签名处的"为什么不给默认值"）
                            phase = openPhaseOf(config.id),
                            failureReason = openFailureOf(config.id),
                            onRetry = { onRetryRemote(config) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 空列表提示：一枚加号图标 + 一行文案（用户第 ⑤ 条：**补上 FTPS，同时加个图标**）。
 *
 * 文案本身在 [SidebarNetworkEmptyHint]（`SidebarScreen.kt` 的常量，与侧栏其余文案放一起），
 * 这里只负责"图标 + 文字"的排版。
 */
@Composable
private fun SidebarNetworkEmptyHint(hint: String) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        CuIcon(
            symbol = SidebarNetworkSymbols.add,
            contentDescription = null,
            size = 16.dp,
            tint = colors.onSurfaceVariantSummary,
            modifier = Modifier.padding(top = 1.dp, end = 6.dp),
        )
        Text(
            text = hint,
            style = MiuixTheme.textStyles.footnote1,
            color = colors.onSurfaceVariantSummary,
            modifier = Modifier.weight(1f),
        )
    }
}

/**
 * 「后台连接」动态分组 —— **只在有连接时出现**（用户原话"连接上时动态新增分组"）。
 *
 * ## 出现 / 消失必须有动画（这是本组的验收点）
 *
 * 用户在同一条里把「动态新增」与「可以取消连接」写在一起，意味着这一组会**频繁地**
 * 出现与消失（每次点一条网络存储就长出来，取消一个连接就缩回去）。硬切的话，
 * 下面「网络」分组会在同一帧里突然上跳/下窜一整块 —— 那正是第 ③ 条要消灭的观感。
 *
 * 因此：分组头 + 卡片整体包在**同一个** `AnimatedVisibility` 里，
 * 用 `expandVertically(shrinkVertically) + fadeIn/fadeOut`，时长取
 * `Motion.StateChange`（200ms）。**高度与透明度同步**，读起来是"这块地方腾出来了"。
 */
@Composable
internal fun SidebarConnectionsGroup(
    connections: List<RemoteConnection>,
    onOpen: (RemoteConfig) -> Unit,
    onDisconnect: (RemoteConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val visible = connections.isNotEmpty()
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(Motion.standard(Motion.StateChange)) +
            fadeIn(Motion.standard(Motion.ContentFade)),
        exit = shrinkVertically(Motion.standard(Motion.StateChange)) +
            fadeOut(Motion.standard(Motion.ContentFade / 2)),
        modifier = modifier,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(Modifier.height(10.dp))
            // 分组头**不做折叠**：这一组的存在本身就是"现在连着什么"，
            // 且条目通常只有 1~2 条，折叠它没有收益（反而藏掉"怎么断开"）。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CuSmallTitle(
                    text = "后台连接",
                    insideMargin = PaddingValues(0.dp),
                    modifier = Modifier.weight(1f),
                )
                // 一个不喧哗的计数：多连一个存储时用户能立刻看出多了。
                Text(
                    text = connections.size.toString(),
                    style = MiuixTheme.textStyles.footnote2,
                    color = colors.onSurfaceVariantSummary,
                )
            }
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
                    connections.forEachIndexed { index, connection ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = NetworkDividerInset),
                                color = colors.dividerLine,
                            )
                        }
                        SidebarConnectionRow(
                            connection = connection,
                            onClick = { onOpen(connection.config) },
                            onDisconnect = { onDisconnect(connection.config) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * 分组头（组名 + 会旋转的箭头）。
 *
 * 抽出来的唯一理由是**两个分组要用同一套**：折叠的旋转口径（展开 90°、收起 0°）、
 * 内边距、字重全部只写一次，避免"网络分组的箭头转得跟本地不一样"。
 */
@Composable
internal fun SidebarGroupHeader(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 90f else 0f,
        animationSpec = Motion.stateChange(),
        label = "sidebarHeaderChevron-$title",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = if (expanded) "收起$title" else "展开$title",
                onClick = onToggle,
            )
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CuSmallTitle(text = title, modifier = Modifier.weight(1f), insideMargin = PaddingValues(0.dp))
        CuIcon(
            symbol = SidebarNetworkSymbols.chevron,
            contentDescription = null,
            size = 18.dp,
            tint = colors.onSurfaceVariantSummary,
            modifier = Modifier.graphicsLayer { rotationZ = chevronRotation },
        )
    }
}

/**
 * 一条已保存的网络存储 —— **可右滑露出「删除 / 编辑」**（用户第 ④ 条）。
 *
 * ## 0.1.23：手势从 `draggable` 换成 `pointerInput + detectHorizontalDragGestures`
 *
 * 用户原话（本轮第 ③ 条）：
 *
 * > 「网络存储向**右滑动与向左滑动**有 bug，**不太流畅**，**有时候还滑不动**，修复」
 *
 * 上一版用的是 `Modifier.draggable(orientation = Horizontal)`。它在实机上有两个
 * **结构性**问题（不是参数没调好）：
 *
 * 1. **"有时候滑不动" = 与 `LazyColumn` / `verticalScroll` 抢手势时输掉了。**
 *    `draggable` 只在**自己**这一层做 `awaitTouchSlop`，而父级的纵向滚动容器
 *    （侧栏内容区是 `Column.verticalScroll`，外面还有 `GlassCard`）同样在等
 *    `touchSlop`。手指稍微带一点斜（真机上几乎必然）时，**纵向**先过阈值就把
 *    事件消费掉，横滑再也收不到 delta ⇒ 那一次滑动彻底没反应。
 *    `detectHorizontalDragGestures` 内部是 `awaitHorizontalTouchSlopOrCancellation`，
 *    它**只在水平位移超过 touchSlop 且大于纵向位移时**才认领手势（方向锁定），
 *    于是斜向手势会稳定地判给"更偏的那一轴"，横滑不再被纵向吃掉。
 * 2. **"不太流畅" = 松手后的归位不是弹簧。** 上一版 `onDragStopped` 调
 *    `animateReveal(...)`（`Motion.sidebarSlide()` 弹簧）—— 那一半是对的，但
 *    **拖动过程中**每帧都 `dragPx = dragPx + delta` 再走 `Modifier.offset`，
 *    而 `offset` 是**布局阶段**的位移：每次重组都要重新测量 / 摆放整行
 *    （行内核是 `BasicComponent`，里面有 `RemoteProtocolBadge` + 两行文字）。
 *    60fps 下这条链一旦掉帧，手指与内容就**不同步**（用户说的"跟手感差"）。
 *    现在位移走 `graphicsLayer { translationX }`（**只重绘、不重排**），
 *    手指位移与内容位移严格 **1:1**。
 *
 * ## 同一时刻只允许一行展开
 *
 * 用一个**组合局部的行展开状态**（[SidebarSwipeState]）在同一张分组卡片内共享：
 * 打开新的会自动收起上一个（`accordion`）。这不是"顺手加的"——用户在同一张卡片里
 * 看到两行同时滑开时，无法判断点哪个动作条是对哪一行生效的（尤其两个动作条
 * 颜色完全相同）。
 *
 * ## 为什么**不用** `SwipeToDismissBox`
 *
 * 评估过（`androidx.compose.material3` 1.5.0）：它的语义是"**滑走即删除**"
 * （`confirmValueChange` 返回 false 才弹回），要把它当成"滑出露出两个按钮"
 * 必须把 `backgroundContent` 当动作条、并让 `SwipeToDismissBoxValue.Settled`
 * 永不离开 —— 也就是说**它的整套状态机（EndToStart/StartToEnd 两个方向、
 * 到位即 dismiss）全部要被绕开**，实际只用到它的 `anchoredDraggable`，而
 * `anchoredDraggable` 与 `draggable` 一样是**不带方向锁定**的裸拖拽
 * （问题 1 原样存在）。所以不套。
 *
 * ## 拖动逻辑仍见文件头 §⑦ 的 ASCII 图（动作条藏在负偏移区）
 *
 * ```text
 * Box(裁切)
 * ├── Row(动作条, translationX = dragPx - 2W)：[删除][编辑]   ← 在内容**之下**、左移出可视区
 * └── Card(Transparent, Sink, onClick/onLongPress)             ← 内容层，随 dragPx 平移
 *       └── BasicComponent(startAction = 协议徽标, endActions = 临时徽标)
 * ```
 */
@Composable
private fun SidebarSwipeableNetworkRow(
    config: RemoteConfig,
    swipeState: SidebarSwipeState,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onLongClick: () -> Unit,
    revealKey: Int,
    // 0.1.24 t9 P0：加载 / 失败态 —— **刻意不给默认值**（理由见
    // [SidebarNetworkGroup] 签名处：默认值会静默让指示器永不出现）。
    phase: CuRemoteOpenPhase,
    failureReason: String,
    onRetry: (() -> Unit)?,
) {
    SidebarSwipeActions(config.id, swipeState, revealKey, onClick, onEdit, onDelete) { modifier, click ->
        SidebarNetworkRowContent(config, modifier, click, onLongClick, phase, failureReason, onRetry)
    }
}

@Composable
internal fun SidebarSwipeActions(
    id: String, swipeState: SidebarSwipeState, revealKey: Int, onClick: () -> Unit,
    onEdit: () -> Unit, onDelete: () -> Unit, content: @Composable (Modifier, () -> Unit) -> Unit,
) {
    val density = LocalDensity.current
    val actionsWidthPx = with(density) { NetworkSwipeActionsWidth.toPx() }

    // **位移用 Animatable 而不是 `var dragPx`**：
    // - 拖动阶段：`snapTo()`（鼠标/手指跟手，1:1）；
    // - 松手阶段：`animateTo(target, Motion.sidebarSlide())`（弹簧，不跳变）。
    // 用同一个 `Animatable` 承载这两个阶段，保证"拖动结束的那一帧"与
    // "动画开始的那一帧"是**同一个值**（不会有一帧跳回 0 再弹出去）。
    val drag = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()

    // 列表变化（新增/删除一条）时把滑开态收回去：否则"删掉某一行"之后，
    // 顶上来的那一行会继承上一条的位移，看起来像"新加的那条自己滑开了"。
    LaunchedEffect(revealKey) {
        drag.snapTo(0f)
        swipeState.clearIf(id)
    }

    // 「同一时刻只允许一行展开」：**别的行**被打开 ⇒ 本行收起（弹簧，与手动收起同一条）。
    //
    // 判据写成 `openId != null && openId != 本行` 而不是 `openId != 本行`：
    // 后者在"本行自己被收起"（`openId` 变回 `null`）时也会命中，于是同一个
    // `Animatable` 上会叠两条 `animateTo(0f)` —— 第二条取消第一条，虽然目标相同、
    // 观感无差，但那是**无意义的重启**，会把弹簧的初速度抹掉一次。
    LaunchedEffect(swipeState.openId, id) {
        val open = swipeState.openId
        if (open != null && open != id && drag.value > 0f) {
            drag.animateTo(0f, Motion.sidebarSlide())
        }
    }

    /**
     * 收起 / 展开的**唯一**驱动：动画到目标并把账记到 [swipeState]。
     *
     * 手指拖动**不经过**它（拖动直接 `snapTo`，不走弹簧），这一点很关键 ——
     * 拖动阶段如果也走弹簧，手指会"追不上"内容（弹簧有惯性），那就是"不跟手"。
     */
    val settle: (Float) -> Unit = { target ->
        scope.launch {
            if (target > 0f) swipeState.open(id) else swipeState.clearIf(id)
            drag.animateTo(target, Motion.sidebarSlide())
        }
    }

    // 最新值经 `rememberUpdatedState` 取值：`pointerInput` 的 key 只放
    // **稳定**的东西（宽度），否则每次重组都会重启手势协程、丢掉"当前正按着"的状态。
    val latestActionsWidth by rememberUpdatedState(actionsWidthPx)
    val latestOnClick by rememberUpdatedState(onClick)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(0.dp)),
    ) {
        // ── 动作条：压在内容**下面**，整体左移到负区（见文件头 §⑦）──────────
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                // 动作条同样走 `graphicsLayer`（不重排）。它只有两个"图标 + 文字"，
                // 但拖动时每帧重排一样会吃掉主线程预算 —— 而它和内容层必须**同帧**移动，
                // 两层若一层重排、一层只重绘，掉帧时会看到动作条与内容错开一格。
                .graphicsLayer {
                    translationX = networkSwipeActionsOffsetPx(drag.value, actionsWidthPx)
                }
                .height(NetworkSwipeActionHeight),
        ) {
            // 排列顺序：**删除在左、编辑在右**（用户原话）—— 走 `networkSwipeActionOrder()`，
            // 顺序只有那一处真值源（单测也钉的那条）。
            networkSwipeActionOrder().forEach { action ->
                when (action) {
                    NetworkSwipeAction.DELETE -> NetworkActionButton(
                        symbol = SidebarNetworkSymbols.delete,
                        label = "删除",
                        tint = MiuixTheme.colorScheme.error,
                        onClick = {
                            swipeState.clearIf(id)
                            scope.launch { drag.snapTo(0f) }
                            onDelete()
                        },
                    )
                    NetworkSwipeAction.EDIT -> NetworkActionButton(
                        symbol = SidebarNetworkSymbols.edit,
                        label = "编辑",
                        tint = MiuixTheme.colorScheme.primary,
                        onClick = {
                            swipeState.clearIf(id)
                            scope.launch { drag.snapTo(0f) }
                            onEdit()
                        },
                    )
                }
            }
        }

        // ── 内容层：miuix 行（`Card(Transparent) + BasicComponent`）──────────
        //
        // **手势在 `Card` 外面** —— 理由见上面那两段（`draggable` → `pointerInput`）。
        content(
            Modifier
                // 位移走 `graphicsLayer`：**只重绘、不重排**。
                //
                // 这是"跟手"与"不流畅"两条投诉的直接修法：`Modifier.offset { }`
                // 是布局修饰符，每帧位移都会让整行（`BasicComponent` + 徽标 + 两行
                // 文字）重新测量摆放；`graphicsLayer.translationX` 只改绘制矩阵，
                // 布局一次都不重做，而且**自动合成到渲染线程**（不占主线程帧时间）。
                .graphicsLayer { translationX = drag.value }
                .pointerInput(actionsWidthPx) {
                    // 方向锁定：只有**水平位移 > touchSlop 且 > 纵向位移**时才认领手势。
                    // 这正是"滑不动"的根治点 —— 斜向手势不再被判给纵向滚动。
                    //
                    // 速度由 `VelocityTracker` 自己攒（`detectHorizontalDragGestures` 的
                    // `onDragEnd` 是空参回调，不像 `draggable` 那样直接给 `velocity`）：
                    // 每次拖动喂一个 (时间戳, x) 采样点，抬手时用 Compose 官方的一阶
                    // 最小二乘算速度 —— 与 `ViewConfiguration.getScaledMinimumFlingVelocity()`
                    // 同一套算法，不是自己拍的平均值。
                    val tracker = androidx.compose.ui.input.pointer.util.VelocityTracker()
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            tracker.resetTracking()
                            tracker.addPosition(System.nanoTime() / 1_000_000L, offset)
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            // 拖动阶段**不走弹簧**（弹簧有惯性，手指会追不上内容）。
                            // 1:1 跟手 + 夹在 [0, 总宽] 之间。
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val next = (drag.value + dragAmount).coerceIn(0f, latestActionsWidth)
                            scope.launch { drag.snapTo(next) }
                        },
                        onDragCancel = {
                            // 手势被上层抢走（例如纵向滚动真的开始了）：回到**最近的档**，
                            // 不是硬回 0 —— 用户已经把大半行拖出来了，弹回去是"白拖"。
                            settle(
                                if (drag.value > latestActionsWidth * NetworkRevealFraction) {
                                    latestActionsWidth
                                } else {
                                    0f
                                },
                            )
                        },
                        onDragEnd = {
                            // 松手：位移 **或** 速度任一达标就停在展开态，否则弹回。
                            // 速度取"手指抬起那一刻"的水平速度（正 = 向右）。
                            val velocity = tracker.calculateVelocity().x
                            settle(
                                if (networkSwipeShouldReveal(drag.value, latestActionsWidth, velocity)) {
                                    latestActionsWidth
                                } else {
                                    0f
                                },
                            )
                        },
                    )
                },
            {
                // 已经滑开时，点内容 = 先收回去（MIUI 通知的标准行为），
                // 而不是"顺手打开这个存储"（那明显不是用户想要的下一步）。
                if (drag.value > 0.5f) settle(0f) else latestOnClick()
            },
        )
    }
}

/**
 * 折叠状态下新增一条时要等父级展开动画先走完的那一档（ms）。
 *
 * `Motion.StateChange` = 200ms 是父级 `expandVertically` 的全长；等 120ms 让"展开"
 * 先读出来，再让新行出现 —— 用户要求的是"**先**展开**再**显示这个动画过程"。
 * 完全不等等于两件事同时发生（读起来是"整块抖一下"）。
 */
private const val SidebarNetworkRevealDelayWhenCollapsedMillis = 120L

/**
 * 让 `AnimatedVisibility` **先以 `visible = false` 组合一帧**的等待（ms）。
 *
 * 少了这一帧，`visible` 从首次组合就是 true ⇒ `AnimatedVisibility` 直接把内容摆在终态，
 * 进场动画**一帧都不播**（这正是 1.6.0 `CuMorphPopup` 踩过的同一个坑：
 * "`remember { Animatable(if (show) 1f else 0f) }` 让形变一帧都没播"）。
 */
private const val SidebarNetworkRevealFirstFrameMillis = 16L

/** 滑开阈值（占总动作宽度的比例）。 */
internal const val NetworkRevealFraction = 0.40f

/**
 * **快速轻扫**判定的速度下限（px/s）。
 *
 * ## 为什么慢速阈值之外还需要一条速度判定（0.1.23 用户第 ③ 条）
 *
 * 用户原话：*「网络存储向右滑动与向左滑动有bug，不太流畅，有时候还滑不动，修复」*。
 *
 * 只有"过半程才展开"这一条时，**快速轻扫**（手指只走了 1/4 就抬手）会被判成
 * "没过阈值 ⇒ 弹回"，用户读到的是"我明明甩了一下，它没反应"。MIUI 通知的滑动
 * 与 `SwipeToDismiss` 的 `positionalThreshold`/`velocityThreshold` 都是**两条并联**：
 * 位移**或**速度任一达标就认。这里照同一套口径。
 *
 * ## 取值依据
 *
 * `ViewConfiguration.getScaledMinimumFlingVelocity()` 在 1080×2400@420dpi 上是
 * **50 dp/s × 2.625 = 131 px/s**，那是系统"这算一次 fling"的**下限**，用来判定
 * "要不要认这次手势"太松（慢到几乎没动也能算）。
 *
 * 取 **900 px/s**：在本机上一次"正常甩动"手指速度实测 1800~3500 px/s，
 * 一次"犹豫着慢慢拖"是 200~500 px/s。900 落在这两档之间 —— 慢拖**不会**被误判成
 * 轻扫（仍然走 40% 位移判据），而"明显甩了一下"一定认。折成 dp 是 **343 dp/s**，
 * 与 Compose `SwipeToDismiss` 默认的 `velocityThreshold = 125.dp`（在**每帧位移**
 * 语义下）同一量级。
 */
internal const val NetworkSwipeFlingVelocityPx = 900f

/**
 * 松手后"要不要停在展开态"的**完整判定**：位移**或**速度任一达标即展开。
 *
 * 拆成纯函数是为了让 JVM 单测把它钉死 —— 这一条**没有任何编译期提示**，
 * 改错了表现是"甩一下没反应"（用户报的"滑不动"就是一种）。
 *
 * | 松手时 | 位移判据 | 速度判据 | 结果 |
 * |---|---|---|---|
 * | 慢慢拖过 40% | ✅ | ❌ | **展开** |
 * | 只拖了 1/5 但甩得很快（向右） | ❌ | ✅ | **展开** |
 * | 只拖了 1/5 且慢慢抬手 | ❌ | ❌ | 弹回 |
 * | 已经全开、向左轻扫 | 反向速度 ✅ | — | **收起** |
 *
 * @param dragPx 松手时的位移（px，0..totalWidth）。
 * @param totalWidth 动作条总宽（px）。
 * @param velocityPxPerSecond 手指水平速度（px/s，**正 = 向右**）。
 * @return `true` = 停在展开态（`totalWidth`），`false` = 弹回 0。
 */
internal fun networkSwipeShouldReveal(
    dragPx: Float,
    totalWidth: Float,
    velocityPxPerSecond: Float,
): Boolean = when {
    // 反向快速轻扫：即使还没滑满，也立刻收起（"滑回去"的手感）。
    velocityPxPerSecond <= -NetworkSwipeFlingVelocityPx -> false
    // 正向快速轻扫：不过阈值也认。
    velocityPxPerSecond >= NetworkSwipeFlingVelocityPx -> true
    // 都没有明显速度 ⇒ 退回纯位移判据（慢速但过半程也展开）。
    else -> dragPx > totalWidth * NetworkRevealFraction
}

/**
 * 右滑动作条的**排列顺序**（从左到右）—— 纯函数，被单测钉住。
 *
 * ## 为什么这条要单独抽出来
 *
 * 用户第 ④ 条同时说了两句看起来相反的话：
 *
 * > 「向右滑**视觉上先滑出编辑，再是删除**，**从左到右顺序先是删除，再是编辑**」
 *
 * 两者能同时成立，全靠**动作条藏在负偏移区**（右边缘贴内容左沿）：
 *
 * ```
 * 静止：        [删除][编辑]│[ 内容 ................ ]   ← 动作条整块在可视区左侧之外
 * 滑到一半：          [编辑]│[ 内容 ................ ]   ← 先露出的必然是贴着内容的那个
 * 全滑开：      [删除][编辑]│[ 内容 ................ ]
 * ```
 *
 * 若有人把返回的顺序改成 `EDIT, DELETE`（"更直观"），滑开时会先露出**删除** ——
 * 与用户描述相反，而且删除是危险动作，先露出来更容易误触。
 *
 * @return 动作键，**索引 0 = 最左**。
 */
internal fun networkSwipeActionOrder(): List<NetworkSwipeAction> =
    listOf(NetworkSwipeAction.DELETE, NetworkSwipeAction.EDIT)

/**
 * 右滑动作条的坐标偏移（px）—— 纯函数，被单测钉住。
 *
 * 动作条**整体**平移 `dragPx - 总宽`：
 * - `dragPx = 0` ⇒ 平移 `-总宽` ⇒ 右边缘正好贴内容左沿，**完全不可见**；
 * - `dragPx = 总宽` ⇒ 平移 `0` ⇒ 两个动作全部露出，且左到右是 [networkSwipeActionOrder]。
 *
 * @param dragPx 当前滑开位移（px，0..totalWidth）。
 * @param totalWidth 两个动作的总宽度（px）。
 */
internal fun networkSwipeActionsOffsetPx(dragPx: Float, totalWidth: Float): Float =
    dragPx - totalWidth

/**
 * 松手后要停在哪一档（px）：过 [NetworkRevealFraction] 就到底，否则弹回 0。
 *
 * **0.1.23 起这只是"零速度"的特例**：真正生效的判据是
 * [networkSwipeShouldReveal]（位移 **或** 速度任一达标）。保留这个单参数版本是因为
 * 单测用它表达"纯位移判据"这条边界（`SidebarSwipeTest` 四条断言逐条钉住），
 * 而实现里走的是带速度的那一条。
 *
 * @param dragPx 松手时的位移（px）。
 * @param totalWidth 两个动作的总宽度（px）。
 */
internal fun networkSwipeSettlePx(dragPx: Float, totalWidth: Float): Float =
    if (networkSwipeShouldReveal(dragPx, totalWidth, velocityPxPerSecond = 0f)) totalWidth else 0f

/** 右滑露出的动作（**顺序敏感**，见 [networkSwipeActionOrder]）。 */
internal enum class NetworkSwipeAction { DELETE, EDIT }

/** 一个动作按钮（图标 + 文字，图标在上）。 */
@Composable
private fun NetworkActionButton(
    symbol: VariableSymbol,
    label: String,
    tint: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .width(NetworkSwipeActionWidth)
            .height(NetworkSwipeActionHeight)
            .pressable(
                interactionSource = interactionSource,
                indication = remember { SinkFeedback() },
                role = Role.Button,
                delay = 0L,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CuIcon(
                symbol = symbol,
                contentDescription = null,
                size = 18.dp,
                tint = tint,
            )
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote2,
                color = tint,
                maxLines = 1,
            )
        }
    }
}

/**
 * 行内容：**miuix 行**（`Card(Transparent, Sink)` + `BasicComponent`）。
 *
 * ## 与「本地」组同构（这是 0.1.23 的核心改动）
 *
 * ```
 * Card(Transparent, pressFeedbackType = Sink, onClick, onLongPress)   ← 与 SidebarLocationRow 同一个 Card
 * └── BasicComponent(startAction = 协议徽标, endActions = 临时徽标)
 *       · 标题：headline1.fontSize（17sp）+ Medium —— BasicComponent 的标题档
 *       · 摘要：body2.fontSize（14sp）+ onSurfaceVariantSummary（**令牌原值**）
 * ```
 *
 * 三处"自绘"全部消失：`combinedClickable`、`pressable(SinkFeedback)`、
 * `.background(colors.surface)`。按压反馈与点击语义由 `Card` 负责，
 * 行高由 `BasicComponent` 的 `heightIn(min = 56.dp)` + 内边距负责
 * —— **不再有 `NetworkRowHeight = 48dp` 这种硬编码行高**。
 *
 * ## 为什么标题/摘要走内容槽（自绘两行 `Text`）而不是 `title =` / `summary =` 字符串
 *
 * 与 `BrowserPane` 的文件行同一条理由（那一处的注释把事故写全了）：Miuix 的
 * String 重载在内部渲染 `Text` 时**不传 `maxLines` / `overflow`**，于是文字在
 * 宽度不足时**折行**。网络的标题是备注或 `协议://地址`，在 320dp 的抽屉里很容易
 * 超过一行 —— 折行会把行高从 56dp 顶到 76dp 以上，**同一张卡片里每行高矮不一**。
 *
 * 走内容槽后字号取 `MiuixTheme.textStyles.headline1.fontSize` /
 * `body2.fontSize`（与 String 重载**逐字同值**），颜色取
 * `BasicComponentDefaults` 用的同一组令牌 —— 观感与 String 重载一致，
 * 只多了"恒定单行 + 末尾省略号"这条保证。
 *
 * ## 「灰色小字去掉后标题居中」怎么保证
 *
 * `BasicComponent` 的 `Column(verticalArrangement = Arrangement.Center)` 天然居中：
 * 只有标题时它是行内唯一内容，落在行的垂直中线上；有摘要时两行整体居中。
 * 用户第 ④ 条那句要求因此不需要额外代码。
 */
@Composable
private fun SidebarNetworkRowContent(
    config: RemoteConfig,
    modifier: Modifier,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    // ── 0.1.24 t9：加载 / 失败态 —— **刻意不给默认值** ──────────────────
    //
    // 真值源在 `remote-engineer`（`phaseOf(id)` / `failureOf(id)`），
    // **本组件只消费**，不自己查网络状态。
    //
    // ⚠️ **不给默认值**是 P0 修复的一部分：默认值会静默让指示器永不出现，
    // 表现为"点了完全没反应"（本轮实测到）。详见 [SidebarNetworkGroup] 签名处。
    phase: CuRemoteOpenPhase,
    failureReason: String,
    onRetry: (() -> Unit)?,
) {
    val colors = MiuixTheme.colorScheme
    val title = networkRowTitle(config)
    val addressLine = networkRowAddressLine(config)
    // 失败态**优先于**加载态：失败时不再转圈（否则用户以为还在重试）。
    val failed = failureReason.isNotBlank()
    Card(
        modifier = modifier.fillMaxWidth(),
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            // **透明**：外层 `GlassCard` 已经把分组卡片的底画好了。再铺一层不透明卡
            // 会把玻璃面白铺（与 `SidebarLocationRow` 同一条理由，见 SidebarScreen.kt）。
            color = Color.Transparent,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = true,
        onClick = onClick,
        onLongPress = onLongClick,
    ) {
        BasicComponent(
            startAction = {
                // 徽标 = 协议浮层里那一枚（用户第 ⑤ 条"用那个图标"），**同一份代码**。
                RemoteProtocolBadge(protocol = config.protocol, size = RemoteProtocolRowBadgeSize)
            },
            endActions = {
                if (config.isTemporary) TemporaryBadge()
                // 0.1.24 t9：失败态的**重试入口**（队长拍板放 `endActions`）。
                //
                // 职责分开：**重试是动作** ⇒ 行尾动作区；
                // **原因是状态文字** ⇒ 内容槽第二行。
                // 不把两者都塞进 `endActions` —— 双栏一栏仅 192dp，会挤压标题列。
                if (failed && onRetry != null) {
                    CuIconAction(
                        symbol = CuSymbols.refresh,
                        contentDescription = CuSidebarLoadingText.RetryLabel,
                        onClick = onRetry,
                        size = CuRemoteRetryHitSize,
                        iconSize = CuRemoteRetryIconSize,
                        tint = colors.primary,
                    )
                }
            },
            insideMargin = PaddingValues(
                horizontal = NetworkRowInsidePadding,
                vertical = NetworkRowInsideVerticalPadding,
            ),
        ) {
            Text(
                text = title,
                // 与 `BasicComponent(title = …)` 同值：headline1(17sp) + Medium。
                fontSize = MiuixTheme.textStyles.headline1.fontSize,
                fontWeight = FontWeight.Medium,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // ── 第二行：三选一（**行高、字号、颜色档三者都不变**）────────────
            //
            // 0.1.24 t9：加载 / 失败态**替换** `addressLine` 那一行，而不是追加第三行
            // —— 追加会让行高从两行变三行 ⇒ 整行跳动。
            // 而用户要求「与既有行高、字号、色板一致」。
            //
            // ⚠️ **不用 `AnimatedVisibility`**：它带进入动画 ⇒ 第一帧是空的，
            // 而用户要求「**下一帧**就在被点击的存储项上显示加载指示」。
            when {
                failed -> CuRemoteFailureLine(
                    reason = failureReason,
                    addressLine = addressLine,
                )
                phase.loading -> CuRemoteLoadingStatus(phase = phase)
                addressLine != null -> Text(
                    text = addressLine,
                    // 与 `BasicComponent(summary = …)` 同值：body2(14sp) + summary 令牌。
                    //
                    // ⚠️ **不再乘 `alpha = 0.9`**（0.1.21 的 `.graphicsLayer { alpha = 0.9f }`）。
                    // 审计实测：那层 alpha 让摘要灰度比「本地」组浅 14/255
                    // （135.5~136.6 vs 119.2~123.3），是"两组不像同一套行"的第三个来源。
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** 列表行里的徽标略小于浮层（20dp 行内 icon 档），但仍是同一枚组件。 */
private val RemoteProtocolRowBadgeSize = SidebarRowIconSize

/** 「临时连接」小徽标（面包屑里直接输 `ftp://user@host` 连上的那条不落盘）。 */
@Composable
private fun TemporaryBadge() {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(colors.primary.copy(alpha = 0.14f))
            .padding(horizontal = 5.dp, vertical = 1.dp),
    ) {
        Text(
            text = "临时",
            fontSize = androidx.compose.ui.unit.TextUnit(9f, androidx.compose.ui.unit.TextUnitType.Sp),
            color = colors.primary,
            maxLines = 1,
        )
    }
}

/**
 * 「后台连接」里的一行：地址 + 一个取消连接的按钮。
 *
 * 0.1.23：与「网络」组一起换成 **miuix 行**（`Card(Transparent, Sink)` + `BasicComponent`）。
 *
 * 理由不是"顺手统一"：后台连接组**就贴在网络组的卡片下面**（`SidebarScreen` 里两句相邻的
 * 调用）。只把网络组换成 miuix 行、留着这一组自绘，等于在同一个抽屉里留了两套行，
 * 而两组的行距会在这个接缝上直接对比出来 —— 那正是审计 §4.3 在说的病。
 *
 * 「取消连接」从自绘 `Box(40dp) + pressable + clickable` 换成 `BasicComponent` 的
 * `endActions` 里一枚 miuix `IconButton`：热区、按压反馈、无障碍角色全部由库负责。
 */
@Composable
private fun SidebarConnectionRow(
    connection: RemoteConnection,
    onClick: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val config = connection.config
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = Color.Transparent,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = PressFeedbackType.Sink,
        showIndication = true,
        onClick = onClick,
    ) {
        BasicComponent(
            startAction = {
                RemoteProtocolBadge(protocol = config.protocol, size = RemoteProtocolRowBadgeSize)
            },
            endActions = {
                IconButton(
                    onClick = onDisconnect,
                    minWidth = NetworkConnectionActionSize,
                    minHeight = NetworkConnectionActionSize,
                    cornerRadius = NetworkConnectionActionSize,
                ) {
                    CuIcon(
                        symbol = SidebarNetworkSymbols.disconnect,
                        contentDescription = "取消连接",
                        size = 18.dp,
                        tint = colors.onSurfaceVariantActions,
                    )
                }
            },
            insideMargin = PaddingValues(
                horizontal = NetworkRowInsidePadding,
                vertical = NetworkRowInsideVerticalPadding,
            ),
        ) {
            Text(
                text = networkRowTitle(config),
                fontSize = MiuixTheme.textStyles.headline1.fontSize,
                fontWeight = FontWeight.Medium,
                color = colors.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 这里显示**服务器实际返回的根目录**（`connection.root`）而不是配置里的
            // `rootDir`：vsftpd 的 chroot 会让两者不同，用户第 ⑩ 条要求
            // "面包屑按实际获取到的远程根目录显示" —— 侧栏与面包屑必须同一口径。
            Text(
                text = connection.root,
                fontSize = MiuixTheme.textStyles.body2.fontSize,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** 「取消连接」按钮的边长（比库默认 40dp 略小，行内不抢标题宽度）。 */
private val NetworkConnectionActionSize = 36.dp

// ── 协议浮层**已搬到** `ui/remote/RemoteProtocolPicker.kt`（1.6.0 / 0.1.21）─────
//
// 原来这里有一个 `BoxScope.SidebarProtocolMenu(...)` + 私有的 `ProtocolMenuItem`。
// 0.1.21（用户第 ①② 条）起它不只是"协议选择"，还是**形变链的起点**：
// 每一行要上报自己在 window 里的矩形（给 §③ 的行级形变当起点），
// 而面板本身必须登记到 root 层才不会被抽屉裁掉 / 被坐标二次解释。
// 这两件事都属于"协议选择"这一层，因此整段留在 `ui/remote/`：
//
// - `CuProtocolMorphMenu(...)`      —— glass 可用时（与三点按钮同一个面板组件）
// - `RemoteProtocolPickerPopup(...)` —— 退化路径（库 `GlassPopup`）
// - `protocolMorphMenuAvailable()`   —— 判据（与三点共用 `glassMenuAvailable`）

/** 空列表常量（避免每次组合都新建一个 `List`）。 */
internal val NoNetworkConnections: List<RemoteConnection> = emptyList()

/** 空列表常量（已保存的网络存储）。 */
internal val NoNetworkStores: List<RemoteConfig> = emptyList()

/**
 * 「后台连接」分组要不要画。
 *
 * 抽成纯函数是为了让"连接上时动态新增分组"这条需求能被 JVM 单测钉住
 * （`SidebarNetworkTest`）：空列表 ⇒ **整体不渲染**（不是画一个空分组）。
 */
internal fun hasBackgroundConnections(connections: List<RemoteConnection>): Boolean =
    connections.isNotEmpty()

/**
 * 把某个节点的 window 矩形报出来。
 *
 * `GlassTransformPopup` 按 **window 坐标**绝对定位，所以锚点必须是 `boundsInWindow()`
 * 而不是 `boundsInRoot()` / 局部坐标 —— 侧栏面板自带 `translationX` 位移与
 * `statusBarsPadding`，用局部坐标会让浮层长在错误的位置。
 *
 * 0.1.21 起加号的那个锚点改由 `rememberGlassPopupAnchor()`（与三点同一个 API）提供；
 * 本函数保留给"需要临时量一个矩形"的地方（协议行的上报就是 `boundsInWindow`）。
 */
internal fun Modifier.trackWindowBounds(onChange: (Rect) -> Unit): Modifier =
    this.onGloballyPositioned { onChange(it.boundsInWindow()) }

/**
 * 侧栏网络相关的 Miuix 符号。
 *
 * 与 `SidebarSymbols` 分开放：那四个（设置 / 根目录 / 设备存储 / 箭头）是 1.2.0 就有的，
 * 这几个是本轮新增/补上的，混在一个对象里会让"哪些是新增的"变得难查。
 */
internal object SidebarNetworkSymbols {
    /** 加号：`Add`（原生 `+`，与底栏新建用的是同一个符号）。 */
    val add: VariableSymbol = MiuixIcons.Symbol.Add

    /** 分组箭头：与「本地」同一枚 `ChevronForward`（旋转口径也一致）。 */
    val chevron: VariableSymbol = MiuixIcons.Symbol.ChevronForward

    /** 取消连接：`Close1`（与顶栏"取消编辑"同一枚，语义都是"停止当前这件事"）。 */
    val disconnect: VariableSymbol = MiuixIcons.Symbol.Close1

    /** 右滑动作「编辑」：`Edit`（铅笔，与顶栏笔图标同一枚）。 */
    val edit: VariableSymbol = MiuixIcons.Symbol.Edit

    /** 右滑动作「删除」：`Delete`（垃圾桶）。 */
    val delete: VariableSymbol = MiuixIcons.Symbol.Delete
}
