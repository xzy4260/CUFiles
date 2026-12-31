package com.cufiles.ui.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.core.PathBarMode
import com.cufiles.core.Slot
import com.cufiles.theme.cuFilesBreadcrumbBarColors
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.Dimens
import com.cufiles.ui.glass.CuGlassTopBarMenu
import top.yukonga.miuix.kmp.basic.BreadcrumbBarColors
import top.yukonga.miuix.kmp.basic.BreadcrumbBarDefaults
import top.yukonga.miuix.kmp.basic.BreadcrumbItem
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollHorizontal

/**
 * 浏览器顶栏（**单行**）。
 *
 * 布局顺序固定为
 * `[侧栏] [面包屑 ⇄ 路径栏] [勾（仅编辑态）] [笔 ⇄ 叉] [小悬窗]`：
 * 笔贴在面包屑区域右端，小悬窗是最右侧的独立触发器。
 *
 * 两种形态的切换用 [AnimatedContent] + [SizeTransform] 做原地变形：胶囊面包屑淡出、
 * 圆角输入框淡入，宽度随内容形变，整行高度不变。方向是**从左往右**的"替换"：
 * 面包屑向右退出、输入框从左推入，读起来像同一块区域被"擦掉重写"。
 *
 * @param state 浏览器状态（激活槽、排序/过滤摘要都在这里）。
 * @param pathMode 当前路径栏模式。
 * @param pathText 路径栏文本（编辑态，由调用方持有 TextFieldState）。
 * @param onBeginEdit 点笔：进入路径编辑并自动唤起输入法。
 * @param onCancelEdit 点叉：取消编辑回到面包屑。
 * @param onSubmitPath 点勾 / 键盘完成：提交路径。
 * @param onBreadcrumbClick 面包屑分段点击（下标相对**当前显示层级**）。
 * @param onOpenSidebar 侧栏占位按钮。
 * @param onMenuAction 小悬窗五项动作。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BrowserTopBar(
    state: BrowserState,
    pathMode: PathBarMode,
    pathText: TextFieldState,
    onBeginEdit: () -> Unit,
    onCancelEdit: () -> Unit,
    onSubmitPath: () -> Unit,
    onBreadcrumbClick: (Int) -> Unit,
    /**
     * 长按笔图标：复制当前激活栏的路径（1.5.0 用户第 ⑥ 条）。
     *
     * 默认空实现 ⇒ 预览 / 旧调用点不需要改（也就不会因为"忘了传"而崩）。
     * 真正的剪贴板写入与提示在 `BrowserScreen` 里（那里才有 Context 与专属小提示）。
     * 回调参数是笔图标在 window 中的矩形 —— 复制路径的蓝底小提示据此在触发位置附近随机落点。
     */
    onCopyPath: ((Rect) -> Unit)? = null,
    onOpenSidebar: () -> Unit,
    onMenuAction: (BrowserMenuAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val editing = pathMode == PathBarMode.EDITING
    val pathFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    // 面包屑的「显示层级」与「高亮段」**分开**取自状态层（用户第 ⑤ 条）：
    // - segments：可能是「点面包屑前的那条完整路径」，所以点「1」之后仍是 /0/1/2/3/；
    // - highlightIndex：当前实际所在目录在该路径中的位置，点「1」之后就落在「1」上。
    // 早先这里是 `PathBreadcrumb.split(state.current(...))` + 组件默认的
    // `highlightIndex = items.lastIndex`，等于「显示路径永远等于实际位置、高亮永远在末段」，
    // 所以一点面包屑路径就被截断 —— 正是用户要改掉的行为。
    val breadcrumb = state.breadcrumb()
    val items = remember(breadcrumb.segments) {
        breadcrumb.segments.map { segment ->
            BreadcrumbItem(path = segment.location.toString(), text = segment.name)
        }
    }
    var pathFieldLaidOut by remember { mutableStateOf(false) }
    // 0.1.67：笔图标的 window 矩形 —— 长按复制路径后，小提示在它附近随机位置出现。
    var penBounds by remember { mutableStateOf(Rect.Zero) }
    // 0.1.83：顶栏手指向右滑打开侧栏（仅面包屑态；编辑路径时不抢输入框手势）。
    val sidebarSwipeThresholdPx = with(LocalDensity.current) { 48.dp.toPx() }
    val latestOpenSidebar by rememberUpdatedState(onOpenSidebar)
    // 只观察本次路径编辑。刚点笔时 IME 尚未弹起，硬件键盘也可能全程没有 IME。
    if (editing) {
        val visible = WindowInsets.isImeVisible
        val window = LocalWindowInfo.current
        var wasVisible by remember { mutableStateOf(false) }
        val cancel by rememberUpdatedState(onCancelEdit)
        LaunchedEffect(visible) {
            if (wasVisible && !visible && window.isWindowFocused) cancel()
            wasVisible = visible
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(editing, sidebarSwipeThresholdPx) {
                if (editing) return@pointerInput
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial,
                    )
                    val pointerId = down.id
                    val start = down.position
                    var triggered = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        val dx = change.position.x - start.x
                        val dy = change.position.y - start.y
                        if (!triggered && dx > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy)) {
                            // 横向右滑占优 ⇒ 吃掉事件（避免误点按钮 / 拉开面包屑横滚）
                            change.consume()
                            if (isSidebarOpenSwipe(dx, dy, slop, sidebarSwipeThresholdPx)) {
                                triggered = true
                                latestOpenSidebar()
                            }
                        } else if (triggered) {
                            change.consume()
                        }
                    }
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 0.7.0：整条 bar 的玻璃面已撤销（用户要求"恢复原效果"）。
                // 顶栏的底色由 `Scaffold(containerColor = colors.surface)` 提供 ——
                // 与 0.5.0 逐像素相同，这里不再铺任何材质。
                //
                // **1.1.0 用户第 ⑤ 条「顶栏紧凑一点：L 左边去一点，右边按钮间距缩小一点」**：
                // 整条 Row 的水平内边距 4dp → 0dp，左侧那点留白改由下面显式的
                // [Dimens.pathBarLeadingGap] 式负空间承担。实测顶上「侧栏」图标到
                // 屏幕左沿由 38px 收到 24px（`CuIconAction` 的 40dp 盒里图标居中，
                // 图标本身左侧还有 8dp 内缩）。
                .statusBarsPadding()
                .heightIn(min = Dimens.topBarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CuIconAction(
                symbol = CuSymbols.sidebar,
                contentDescription = "侧栏",
                onClick = onOpenSidebar,
                tint = colors.onSurface,
                size = Dimens.topBarIconButtonSize,
                iconSize = Dimens.topBarIconSize,
            )

            // 激活槽 L / R 徽标：让「底栏五个动作作用于哪一栏」在顶栏也一眼可见。
            //
            // ## 1.2.0：**编辑态不渲染**（用户第 ① 条的"输入框长一点"）
            //
            // 用户原话：「顶栏变为输入框时右侧的勾勾，叉叉和三个点按钮再紧凑些
            // （**输入框长一点**）」。
            //
            // 三枚按钮的节距最多只能挤出 2~4dp（而且会被 48dp 热区吃掉，见
            // `Dimens.editingActionPitch` 的说明）—— 那点宽度用户根本看不出来。
            // 真正有量的是这枚徽标：实测它的盒子 **[66,147]→[168,273] = 102px 宽**
            // （徽标本身 47px + 两侧 padding），是顶栏里第三宽的常驻元素。
            //
            // 编辑态下它**不提供任何信息**：用户正在输入路径，既看不到列表、
            // 也不会在这一刻切栏；而"这些操作作用于哪一栏"这个问题在他退出编辑、
            // 回到面包屑态时仍然由这枚徽标回答（那一态**原样保留**）。
            //
            // 收起的代价是**一次离散的布局变化**：切进编辑态时徽标让位、路径区左界
            // 从 x=168 跳到 x=66。这正是用户要的"输入框长一点"，而且跳变被
            // 外层 `AnimatedContent` 的 `SizeTransform(clip = false)` 平滑掉了 ——
            // 输入框自己是从左侧滑入 + 缩放进场的，读者看到的是一次"推开"，
            // 不是"徽标突然消失"。
            //
            // 收起后输入框宽度：**587px → 689px（+102px = +17.4%）**，
            // 420dpi 下 222dp → 262dp。实测几何见 `docs/T2-SIDEBAR-TOPBAR.md` §2.2。
            if (!editing) {
                ActiveSlotBadge(
                    slot = state.activeSlot,
                    onClick = { state.activate(state.activeSlot.opposite) },
                )
            }

            // 中间：面包屑 ⇄ 路径栏，同一个 weight(1f) 槽位内做原地变形。
            //
            // 用 SizeTransform(clip = false) 让宽度随内容形变（面包屑通常比输入框宽），
            // 同时**不裁剪**子内容，否则退出中的面包屑会被切掉一截。
            // `start = pathBarLeadingGap`（用户第 ② 条）：
            //
            // 改前 L 徽标盒子的右边界与路径区左边界**同为 x=178px**（0 间隙），
            // 切成输入框之后那个 14dp 圆角就直接压在徽标的直角边上 —— 用户看到的是
            // "输入框贴住了 L"。这里给路径槽位统一留 6dp（15.75px）的缝：
            // **面包屑与输入框一起右移**，两种形态的左边线因此始终对齐，不会出现
            // "切一次形态、左边界跳一下"。
            //
            // 代价与核对：面包屑可用宽度少 6dp（148dp 的段宽上限没变，只是可视区窄了
            // 15.75px）。实测长路径（`/sdcard/1/rapid/p01/s01`）在切形态前后**都不截断**，
            // 因为面包屑本来就靠 LazyRow 横向滚动 + 自动居中承载长度，
            // 与视口少 16px 无关（见 docs/T3-UI-FINE-TUNE.md §2）。
            // 右边界不受影响：右侧三枚按钮的盒子边长本轮同时收小（见 [Dimens.topBarIconButtonSize]），
            // 反而比改前多出 4dp 余量。
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = Dimens.pathBarLeadingGap),
            ) {
                AnimatedContent(
                    targetState = editing,
                    transitionSpec = {
                        (
                            fadeIn(Motion.standard(Motion.PathBarMorph)) +
                                slideInHorizontally(Motion.shift()) { full -> -full / 10 } +
                                scaleIn(
                                    Motion.shift(),
                                    initialScale = 0.97f,
                                    transformOrigin = TransformOrigin(0f, 0.5f),
                                )
                            ).togetherWith(
                            fadeOut(Motion.standard(Motion.PathBarMorph / 2)) +
                                slideOutHorizontally(Motion.shift()) { full -> full / 14 },
                        ).using(SizeTransform(clip = false))
                    },
                    label = "pathBarMorph",
                ) { isEditing ->
                    if (isEditing) {
                        PathTextField(
                            state = pathText,
                            onSubmit = onSubmitPath,
                            focusRequester = pathFocusRequester,
                            onLaidOut = { pathFieldLaidOut = true },
                        )
                    } else {
                        // 1.0.0：从 Miuix `BreadcrumbBar` 换成自绘的 [CuBreadcrumbBar]。
                        // 原因见该函数的注释：Miuix 那版的**高亮是硬切**（逐帧实测
                        // 高亮蓝像素中心在一帧之内从 x=692 跳到 x=269，没有任何过渡）。
                        CuBreadcrumbBar(
                            items = items,
                            onItemClick = onBreadcrumbClick,
                            enabled = items.isNotEmpty(),
                            // **显式**传高亮下标：组件默认是 `items.lastIndex`，那样点面包屑
                            // 之后高亮会停在末段，用户就看不到"激活色改到前面"。
                            highlightIndex = breadcrumb.highlightIndex,
                            // 面包屑配色收到 `theme/CuFilesColorSchemes.kt`：
                            // 非当前段**无底色**（纯文字链接），只有当前位置带淡蓝高亮。
                            // 早先两段都铺胶囊底，用户分不清"当前位置"与"禁用态"（F-05）。
                            colors = cuFilesBreadcrumbBarColors(),
                            // 1.5.0（用户第 ⑧ 条后半「减小之间的间距（更紧凑些）」）：
                            // 这里不传库默认的 `InsideMargin`（12dp 水平），也不传 1.4.0 的
                            // `horizontal = 2dp` —— 用 `Dimens.breadcrumbInsideHorizontal`。
                            insideMargin = PaddingValues(
                                horizontal = Dimens.breadcrumbInsideHorizontal,
                                vertical = Dimens.breadcrumbInsideVertical,
                            ),
                            // 段宽上限同步从 148dp 收到 `Dimens.breadcrumbItemMaxWidth`。
                            // **必须一起收**：段内左右 padding 变小之后，同一个 148dp 上限
                            // 能装下更长的名字 —— 不收的话"更紧凑"只体现在间隙上，
                            // 长名字仍然会把整条面包屑顶宽（用户抱怨的那半条修不到）。
                            itemMaxWidth = Dimens.breadcrumbItemMaxWidth,
                        )
                    }
                }
            }

            // 编辑态自动唤起输入法：等输入框**真正上屏**之后再请求焦点，
            // 否则焦点会被吞掉（这与新建弹窗 H-02 是同一类时序问题）。
            LaunchedEffect(editing) {
                if (!editing) pathFieldLaidOut = false
            }
            LaunchedEffect(editing, pathFieldLaidOut) {
                if (!editing || !pathFieldLaidOut) return@LaunchedEffect
                withFrameNanos { }
                runCatching { pathFocusRequester.requestFocus() }
                keyboardController?.show()
            }

            // ── 编辑态「勾 · 叉」（用户第 ④ 条后半：**勾要挪到叉的左边**）──────────
            //
            // ## 用户的原话与它指的到底是哪两个控件
            // 「编辑状态的面包屑的勾勾挪到叉叉左边」。改前这两个控件是：
            //   勾 = 「提交路径」，在**面包屑左边**（Row 的第三个子节点）；
            //   叉 = 「取消编辑」，在**面包屑右边**（兼作"笔"的那个按钮）。
            // 也就是说它们被整个路径区域隔开，视觉上根本不成对。
            //
            // ## 改法：不是把勾再往左挪，而是把它**挪到叉的紧左边**
            // 把勾从"面包屑左侧"移到"面包屑右侧、叉之前"，于是编辑态读到的是
            //   `[路径输入框] [勾] [叉]`
            // 这正是 MIUI / 系统文件管理器的编辑态顺序：确认（主操作）在内侧、
            // 取消（次操作）在外侧，两者相邻。非编辑态勾不出现（AnimatedContent 里是
            // 0 宽 Spacer），所以那一态的布局与之前**逐像素相同**。
            //
            // ## a11y 朗读顺序（必须跟着调，否则等于只改了一半）
            // TalkBack 的遍历顺序 = 组合顺序（本 Row 没有显式 `traversalIndex`），
            // 所以控件一移动，朗读顺序**自动**变成：
            //   「侧栏」→「左栏」→「面包屑/路径」→「提交路径」→「取消编辑」→「更多操作」
            // 改前是「提交路径」→ 路径全文 →「取消编辑」，读屏用户听到"取消"时
            // 已经忘了自己刚才在看哪条路径。现在路径先读、它的两个动作连读，语义成对。
            //
            // 两个按钮的 `contentDescription` 保持既有文案（已有明确动词，不再改），
            // 并**不**把图标名（Ok / Close1）塞进描述 —— 读屏若读出"关闭"会与
            // "放弃本次编辑"不等价，是更糟的语义。
            //
            // ── 1.2.0：三枚动作收进一个 `Row`，编辑态用**负间距**做紧凑 ──────────
            //
            // 用户第 ① 条：「顶栏变为输入框时右侧的勾勾，叉叉和三个点按钮**再紧凑些**」。
            //
            // 做法是 Dimens 里那两条令牌的算术：**热区 48dp、节距 36dp**，
            // 于是三枚盒子之间的间距是 `36 − 48 = −12dp`（`editingActionOverlap`）。
            // 负间距在 Compose 的 `Row` 里是合法且语义明确的：它让相邻的 48dp 触控盒
            // **重叠 12dp**，而重叠区归属**后绘制**的那一枚（命中测试取最后命中的子节点），
            // 因此没有任何死区；同时三枚的**总宽**变成 `48 × 3 − 12 × 2 = 120dp`
            // （改前 `40 + 40 + 44 = 124dp`），反而给输入框让出 4dp。
            //
            // 非编辑态 `editingActionOverlap` 不参与（spacing = 0）：
            // 勾是 0 宽的 `Spacer`，笔与三点仍是 40dp 盒，**与改前逐像素相同**。
            //
            // 这里的 spacing 不做动画：`editing` 本身就是本 Row 的输入参数，
            // 若把它做成 `animateDpAsState`，整个顶栏会在切换的那 240ms 里**每帧重组**
            // （间距是组合期参数，读它就得重组）。而切换的观感已经由下面三处承担：
            // 勾的 `AnimatedContent` 缩放滑入、笔⇄叉的旋转、路径区的 `SizeTransform`。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(
                    if (editing) -Dimens.editingActionOverlap else 0.dp,
                ),
            ) {
            AnimatedContent(
                targetState = editing,
                transitionSpec = {
                    (
                        fadeIn(Motion.standard(Motion.StateChange)) +
                            scaleIn(Motion.panelToggle(), initialScale = 0.5f) +
                            slideInHorizontally(Motion.panelToggle()) { full -> -full / 2 }
                        ).togetherWith(
                        fadeOut(Motion.standard(Motion.StateChange / 2)) +
                            scaleOut(Motion.panelToggle(), targetScale = 0.5f),
                    )
                },
                label = "pathSubmitIcon",
            ) { isEditing ->
                if (isEditing) {
                    CuIconAction(
                        symbol = CuSymbols.check,
                        contentDescription = "提交路径",
                        onClick = onSubmitPath,
                        // 1.1.0：勾仍是**唯一**带品牌色的顶栏动作（它是"确认"这一主操作）。
                        // 用户第 ④ 条要"顶栏主色调改白"，说的是顶栏的**底色 / 主色**
                        // 与面包屑，不是把确认按钮也刷成中性色 —— 否则编辑态里
                        // 「提交」与「取消」两枚并排按钮完全同色，用户得逐个辨认图标。
                        tint = colors.primary,
                        size = Dimens.editingActionHitSize,
                        iconSize = Dimens.topBarIconSize,
                    )
                } else {
                    Spacer(Modifier.width(0.dp))
                }
            }

            // 「笔 ⇄ 叉」：同一个按钮。**勾已在它左边**（见上方 pathSubmitIcon），
            // 因此这里只剩"进编辑 / 取消编辑"这一个开关。
            //
            // 旧图标一边缩小淡出、一边转出去，新图标反向转进来 —— 不用两个独立按钮做
            // 交叉淡入，那样看起来像"两个东西"，而这里语义上是"同一个开关"。
            val iconRotation by animateFloatAsState(
                targetValue = if (editing) 90f else 0f,
                animationSpec = Motion.panelToggle(),
                label = "pathEditIconRotation",
            )
            val iconTint by animateColorAsState(
                targetValue = if (editing) colors.onSurfaceVariantActions else colors.onSurface,
                animationSpec = Motion.stateChange(),
                label = "pathEditIconTint",
            )
            val copyPathLongClick: (() -> Unit)? = if (editing) {
                null
            } else {
                onCopyPath?.let { copy -> { copy(penBounds) } }
            }
            CuIconAction(
                symbol = if (editing) CuSymbols.cancel else CuSymbols.pencil,
                contentDescription = if (editing) "取消编辑" else "编辑路径",
                onClick = if (editing) onCancelEdit else onBeginEdit,
                // ── 1.5.0 用户第 ⑥ 条：**长按复制当前目录路径** ────────────────
                //
                // 用户原话：*「顶栏那个笔的图标支持长按复制当前目录路径」*。
                //
                // ## 为什么长按只在**面包屑态**生效（编辑态传 `null`）
                //
                // 编辑态那枚图标已经变成"叉"（取消编辑），它当前的内容是用户正在
                // 敲的、还没提交的路径 —— 长按它去复制"当前目录"是**错位**的：
                // 用户此刻关心的正是输入框里的那条，而不是列表所在的目录。
                // 而且 `combinedClickable` 会引入约 500ms 的长按判定，编辑态里
                // 那枚按钮是"点错了要撤销"的高频动作，多一层判定只会让它更迟钝。
                // `null` ⇒ modifier 链与改动前**逐字相同**（连 `combinedClickable` 都不加）。
                //
                // ## 短按行为一个字都没变
                //
                // `combinedClickable(onClick = …)` 的 `onClick` 就是原来那个
                // `if (editing) onCancelEdit else onBeginEdit`，没有改写成别的分支。
                onLongClick = copyPathLongClick,
                onLongClickLabel = if (editing) null else "复制当前路径",
                tint = iconTint,
                modifier = Modifier
                    .graphicsLayer { rotationZ = iconRotation }
                    .onGloballyPositioned { penBounds = it.boundsInWindow() },
                // 编辑态三枚统一落到 48dp 可访问性下限；面包屑态仍是 40dp
                // （那一态只有笔与三点两枚，40dp 盒与 1.1.0 的选择逐像素一致）。
                size = if (editing) Dimens.editingActionHitSize else Dimens.topBarIconButtonSize,
                iconSize = Dimens.topBarIconSize,
            )

            // 小悬窗：独立触发器，永远是最右一个。
            //
            // 图标用**纵向三点 More**（不是 `MoreCircle`，也不是 `Tune`）：三点是
            // 「更多操作」的通用约定，用户能一眼认出这里还有东西；`Tune` 在 MIUI 里读作
            // 「调节/设置」，会让人以为点开是设置页，而这里打开的是五项动作小悬窗。
            // 直接画组件原生形态：`MiuixIcons.Symbol.More` 本身就是纵向三点（⋮，实机
            // 8× 放大确认），这正是用户要的那一版。**不要再加 90° 旋转**把它掰成横向
            // 三点（…）—— 旋转出来的横向三点点距被拉长、笔画也偏，且与 MIUI 系统应用的
            // 「更多」不一致；原生纵向才是 MIUI 里"还有更多"的视觉习惯。
            //
            // ── 0.7.0：改用 Miuix `GlassIconDropdownMenu`（Melox 同款） ────────────
            //
            // 用户第 2 条：*「右上角那个按钮还是单独用跟 Melox 那个控件一样的效果」*。
            // Melox 的调用链是 `MusicSortButton` → `OverlayIconDropdownMenu` →
            // `GlassMenuHost` → Miuix `GlassIconDropdownMenu`，**Melox 自己没写动画** ——
            // 「面板从按钮矩形长出来 / 图标被复制放大搬进面板 / 50px 模糊 / 80ms 溶解 /
            // folmeSpring(0.95, 0.35)」全在库的 `GlassTransformPopup` 里。
            // 所以这里**直接用同一个组件**（见 `ui/glass/GlassMenu.kt` 的
            // `CuGlassTopBarMenu`），而不是在我们自己的弹出层上模仿参数。
            //
            // 0.6.0 那套"手写 alpha 0.6 + 收拢 0.92"的自研动画**整条删除**：
            // 用户已明确接受放弃它。现在按压变淡直接取
            // `GlassTopAppBarDefaults.PressedContentAlpha`（0.6f）与
            // `GlassMotion.pressDown()/pressUp()` —— 与 Melox fork 的那两个符号同源。
            //
            // 语义与功能完全不变：entries 仍是 `browserMenuEntry` 的五项
            // （刷新 / 搜索 / 全选 / 过滤 / 排序），顺序、摘要、回调一字未动。
            // 玻璃不可用（SDK<33 / 用户关闭 / 无宿主）时 `CuGlassTopBarMenu` 会自动
            // 退回原生 `OverlayIconDropdownMenu` —— 即 0.5.0 的观感与行为。
            // 三点的盒子**显式收小**（用户第 ⑤ 条「右边按钮间距缩小一点」）：
            // 库默认 `GlassTopAppBarDefaults.ButtonSize` 在这台机器上是 48dp，
            // 比旁边的 40dp 动作按钮还大一圈，三个按钮连起来就"越往右越松散"。
            // 传 `.size(...)` 进 `modifier` 参数即可收小 —— 它在链上位于库内部的
            // `.size(buttonSize)` **之外**，固定约束会向下传递（实测 dump：
            // 三点盒子由 126px 收到 105px = 40dp）。
            // 面板的锚点矩形随之小一圈，但 `glassPopupAnchorContent` 仍上报图标矩形，
            // 所以"面板从按钮长出来 / 图标被搬进面板"的动画性质不变。
            CuGlassTopBarMenu(
                entries = listOf(browserMenuEntry(state = state, onAction = onMenuAction)),
                // 编辑态同样落到 48dp：它与勾、叉是**同一组**动作，
                // 三枚热区必须同档，否则"最右那枚更小"会让整组的节距读起来不齐。
                modifier = Modifier.size(
                    if (editing) Dimens.editingActionHitSize else Dimens.topBarIconButtonSize,
                ),
                content = {
                    CuIcon(
                        symbol = CuSymbols.more,
                        contentDescription = "更多操作",
                    )
                },
            )
            }
        }
    }
}

/** 路径栏输入框：Miuix TextField（单行），回车提交。 */
@Composable
private fun PathTextField(
    state: TextFieldState,
    onSubmit: () -> Unit,
    focusRequester: FocusRequester,
    onLaidOut: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    TextField(
        state = state,
        modifier = modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .onGloballyPositioned { onLaidOut() },
        insideMargin = DpSize(12.dp, 8.dp),
        cornerRadius = 14.dp,
        colors = TextFieldDefaults.textFieldColors(
            backgroundColor = colors.surfaceContainerHigh,
            labelColor = colors.onSurfaceVariantSummary,
            borderColor = colors.primary,
        ),
        textStyle = MiuixTheme.textStyles.body2.copy(color = colors.onSurface),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Go,
        ),
        // 提交成功后由 BrowserScreen 收起输入法，非法路径仍可继续修改。
        onKeyboardAction = { onSubmit() },
        lineLimits = TextFieldLineLimits.SingleLine,
    )
}

/**
 * 顶栏上的激活槽徽标。
 *
 * 点它等价于「把焦点切到另一栏」，与点栏本身互为补充：底栏操作目标永远能在顶栏读到。
 * 切换时徽标文字用 [AnimatedContent] 做一次缩放淡入，不用硬切。
 *
 * ## 1.1.0：徽标底色**不再是品牌蓝**（用户第 ④ 条「顶栏主色调改白」）
 *
 * 改前这个徽标是整条顶栏里**唯一**带品牌蓝的东西：`primaryContainer`(#E6EFFF) 的
 * 胶囊 + `onPrimaryContainer`(#2A72F0) 的蓝字。逐像素扫过顶栏（浅色，y=210）：
 * `x=127..178` 全是 `#E6EFFF` / `#2A72F0`，其余 900 多像素是 `#FFFFFF` ——
 * 也就是说"顶栏主色调"在视觉上就是这一小块蓝。
 *
 * 用户要"白"，所以徽标改成**中性**：底色 `surfaceContainerHigh`（浅色 #EBEDF0 /
 * 深色 #2C2D33），文字 `onSurface`（浅色 #0F0F0F / 深色 #F2F2F2）。
 * - **L / R 的区分不靠颜色**，靠字母本身（11sp SemiBold，对比度 19.4:1 / 14.9:1），
 *   这与底栏「＋号不要蓝色、靠位置区分」是同一套口径；
 * - 深色主题下这一档就是用户说的"白"（浅字深底）；浅色主题下必须是近黑
 *   ——**这就是不能写 `Color.White` 的全部理由**：白字压在白顶栏上等于把徽标抹掉。
 * - 保留 `animateColorAsState` 与 `Motion.slotActivate()`：容器/文字色**只随主题**
 *   变化，过渡仍在（切深浅主题时是渐变，不是硬切）。
 */
@Composable
private fun ActiveSlotBadge(
    slot: Slot,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val container by animateColorAsState(
        targetValue = colors.surfaceContainerHigh,
        animationSpec = Motion.slotActivate(),
        label = "topSlotBadgeContainer",
    )
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(Dimens.slotBadgeCornerRadius))
            .background(container)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(
                horizontal = Dimens.slotBadgeHorizontalPadding,
                vertical = 2.dp,
            ),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = slot,
            transitionSpec = {
                (
                    fadeIn(Motion.standard(Motion.StateChange)) +
                        scaleIn(Motion.slotActivate(), initialScale = 0.7f)
                    ).togetherWith(
                    fadeOut(Motion.standard(Motion.StateChange / 2)) +
                        scaleOut(Motion.slotActivate(), targetScale = 0.7f),
                )
            },
            label = "topSlotBadge",
        ) { current ->
            Text(
                text = current.badge,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
            )
        }
    }
}

/**
 * 单个面包屑段的左右内边距。
 *
 * 0.1.68（用户：「面包屑可点击组件的文字间隙进一步缩小，只留一捏捏就行」）：
 * 8dp → **3dp**，同时分隔符两侧 padding 2dp → **0dp**、分隔符 10dp → **8dp**。
 * 两个文字墨迹之间的总间隙因此是 **3 + 8 + 3 = 14dp**（0.1.41 是 30dp），
 * 只留下一个能分辨"这是两段"的极小呼吸量。
 *
 * 段仍是可点控件（`Role.Button`）：3dp 只是视觉内边距，ItemHeight 与整段
 * 点击热区不变；文字本身不缩小。
 */
private val BreadcrumbItemPadding = 3.dp

/** 小悬窗五项动作。 */
enum class BrowserMenuAction {
    REFRESH,
    SEARCH,
    SELECT_ALL,
    FILTER,
    SORT,
}

/**
 * 小悬窗的菜单条目（五项，全部真实生效）。
 *
 * 每项都带 [DropdownItem.summary] 把「当前状态」直接写进菜单：过滤显示是显示还是
 * 隐藏隐藏文件、排序显示字段与方向、全选显示已选 / 总数。
 */
@Composable
private fun browserMenuEntry(
    state: BrowserState,
    onAction: (BrowserMenuAction) -> Unit,
): DropdownEntry {
    val pane = state.pane(state.activeSlot)
    val selectSummary = if (pane.hasSelection) {
        "已选 " + pane.selectedIds.size + " / " + pane.entries.size
    } else {
        "选中" + state.slotLabel(state.activeSlot) + "全部条目"
    }
    // ── 远端上下文**不显示**「过滤」项（0.1.24 t10 用户要求）──────────────
    //
    // 用户原话：*「如果当前目录菜单有'显示隐藏文件'，**远端上下文不显示该项**」*。
    //
    // ## 判据来源（**不自己再写一份**）
    //
    // 用 `fileops-engineer` 的 `showHiddenItemVisible(current)`（`FileContextMenu.kt:325`）。
    // 本轮最高修复形态是"把两份判据合并成一份，让漂移不可能" ——
    // 若这里自己写 `is FileLocation.RemotePath`，将来判据改了就有两份会漂。
    //
    // ## 判据必须是**激活栏当前目录**，不是"仓库是不是远端"
    //
    // 两栏可能一本地一远端。用户切栏时，这一项该**出现 / 消失** ——
    // 所以判据跟着 `state.current(state.activeSlot)` 走。
    //
    // ## ⚠️ 为什么要把 `filterable` 放进 `remember` 的 key
    //
    // `items` 是 `remember(...)` 缓存的。若只在 lambda 里读 `filterable` 而不把它
    // 放进 key，**切栏后菜单不会重建** ⇒ 用户从本地栏切到远端栏、再打开菜单，
    // 「过滤」项**还在**（表现为"这个修改没生效"）。
    // 而 `remember` 的 key 里原本只有三个 summary 字符串 —— 切栏时它们**可能不变**
    // （例如两栏都无选择、过滤摘要都是"隐藏隐藏文件"）⇒ 不重建 ⇒ 缺陷静默存在。
    val filterable = showHiddenItemVisible(state.current(state.activeSlot))
    val items = remember(state.sortSummary, state.filterSummary, selectSummary, filterable) {
        // 顺序与用户描述一致（刷新 / 搜索 / 全选 / 过滤 / 排序）；
        // 「过滤」在远端上下文中**整项不出现**（不是置灰 —— 用户要的是"不显示该项"）。
        buildList {
            add(
                DropdownItem(
                    text = "刷新",
                    summary = "重读两栏",
                    icon = { modifier ->
                        CuIcon(symbol = CuSymbols.refresh, contentDescription = null, modifier = modifier)
                    },
                    onClick = { onAction(BrowserMenuAction.REFRESH) },
                ),
            )
            add(
                DropdownItem(
                    text = "搜索",
                    summary = "过滤当前目录",
                    icon = { modifier ->
                        CuIcon(symbol = CuSymbols.search, contentDescription = null, modifier = modifier)
                    },
                    onClick = { onAction(BrowserMenuAction.SEARCH) },
                ),
            )
            add(
                DropdownItem(
                    text = "全选",
                    summary = selectSummary,
                    icon = { modifier ->
                        CuIcon(symbol = CuSymbols.selectAll, contentDescription = null, modifier = modifier)
                    },
                    onClick = { onAction(BrowserMenuAction.SELECT_ALL) },
                ),
            )
            if (filterable) {
                add(
                    DropdownItem(
                        text = "过滤",
                        summary = state.filterSummary,
                        icon = { modifier ->
                            CuIcon(symbol = CuSymbols.filter, contentDescription = null, modifier = modifier)
                        },
                        onClick = { onAction(BrowserMenuAction.FILTER) },
                    ),
                )
            }
            add(
                DropdownItem(
                    text = "排序",
                    summary = state.sortSummary,
                    icon = { modifier ->
                        CuIcon(symbol = CuSymbols.sort, contentDescription = null, modifier = modifier)
                    },
                    onClick = { onAction(BrowserMenuAction.SORT) },
                ),
            )
        }
    }
    return DropdownEntry(items = items)
}

/** 槽位 → 中文名，供菜单与提示复用。 */
internal fun Slot.displayName(): String = if (this == Slot.LEFT) "左栏" else "右栏"

// ------------------------------------------------------------------ 面包屑（1.0.0 自绘）

/**
 * 面包屑横条 —— **逐段过渡高亮**（用户第 ④ 条前半：面包屑动画不到位）。
 *
 * ## 「不到位」到底是什么：先测，再改
 *
 * 60fps 逐帧录制「在 `/内部存储/1/rapid/p01/s01` 点面包屑的 `1`」（1080×2400，
 * 25 帧），每帧统计顶栏区域里「蓝字像素的质心 x」：
 *
 * ```
 * f00001  t=0.000  centroidX=692.3   ← 高亮在 s01（最右）
 * f00002  t=1.609  centroidX=268.9   ← 一帧之内跳到 1
 * f00003  t=1.637  centroidX=233.5
 * ...
 * f00009  t=1.734  centroidX=357.3   ← 之后恒定（滚动居中收敛）
 * ```
 *
 * 也就是说：**高亮从最右段跳到第 2 段，是一帧完成的硬切**（692→269）。
 * 唯一的"动画"是后续的滚动居中（`centerItem(animate = true)`）。
 * 用户看到的"面包屑动画不到位"，就是"点下去像换了一张图，只有它在滑，颜色是弹的"。
 *
 * ## 判定「到位」的标准（本轮按这个验收）
 *
 * 1. **高亮迁移至少有 4 帧**（60fps 下 ≥60ms）的中间态 —— 肉眼能读出"从 A 挪到 B"；
 * 2. 迁移过程中**任何一帧都不能出现"高亮同时出现在两段"**（那会读成"选中了两个"）；
 * 3. 迁移**不改变布局**：所有段的位置在迁移前后必须逐像素一致
 *    （面包屑是导航控件，跳一下位置就等于让用户重新找目标）。
 *
 * ## 为什么必须自绘（Miuix 那版做不到第 1 条）
 *
 * 上游 `BreadcrumbBar.kt:254-303` 的 `BreadcrumbSegment` 里：
 * ```kotlin
 * backgroundColor = if (highlighted) colors.highlightBackgroundColor else colors.backgroundColor
 * textColor       = if (highlighted) colors.highlightColor             else colors.color
 * fontWeight      = if (highlighted) FontWeight.Medium                else FontWeight.Normal
 * ```
 * 三样都是**当帧现算的常量**，没有任何 `animate*AsState`。库没有暴露"过渡进度"，
 * 我们也没有办法从外面注入 —— 所以只能在**同一份配色 / 同一份度量**上重画一遍。
 *
 * ## 保持不变的东西（这是"不许退化"的清单）
 *
 * - 段间距、分隔符（`MiuixIcons.Symbol.Next`，10×16dp）、`itemMaxWidth = 148dp`、
 *   `insideMargin`、`ItemHeight = 32dp`、`ItemHorizontalPadding = 10dp`：全部从
 *   `BreadcrumbBarDefaults` 取，**不复制数值**；
 * - 配色仍走 [cuFilesBreadcrumbBarColors]（非当前段透明底、当前段也透明底，
 *   只有文字色 + 字重强调，见 `theme/CuFilesColorSchemes.kt` 的说明）；
 * - 点按语义：每段 `Role.Button` + `clickable`，回调下标相对**显示层级**；
 * - 横向滚动 + 越界回弹 + 自动居中到高亮段：沿用库的 `LazyRow` 结构。
 *
 * @param highlightIndex 高亮段下标；`-1` 表示不高亮。
 */
@Composable
private fun CuBreadcrumbBar(
    items: List<BreadcrumbItem>,
    onItemClick: (Int) -> Unit,
    modifier: Modifier = Modifier,
    highlightIndex: Int = items.lastIndex,
    enabled: Boolean = true,
    colors: BreadcrumbBarColors = BreadcrumbBarDefaults.breadcrumbBarColors(),
    insideMargin: PaddingValues = BreadcrumbBarDefaults.InsideMargin,
    itemMaxWidth: Dp = BreadcrumbBarDefaults.ItemMaxWidth,
) {
    val currentOnItemClick by rememberUpdatedState(onItemClick)
    val listState = rememberLazyListState()
    val hasHighlight = highlightIndex in items.indices
    var settledIndex by remember { mutableIntStateOf(-1) }

    // 高亮段变化 → 让它居中。**先跳后动**：若目标段还不在可见范围内，直接
    // `scrollToItem` 把它带进来（不做动画，否则会先看到一段空白滑动），
    // 之后才 `animateScrollBy` 把它推到中央 —— 与上游 `centerItem` 一致的策略。
    LaunchedEffect(highlightIndex, items.size) {
        if (!hasHighlight) return@LaunchedEffect
        val animate = settledIndex >= 0 && settledIndex != highlightIndex
        if (listState.layoutInfo.visibleItemsInfo.none { it.index == highlightIndex }) {
            listState.scrollToItem(highlightIndex)
        }
        val item = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == highlightIndex }
        if (item != null) {
            val viewportCenter =
                (listState.layoutInfo.viewportStartOffset + listState.layoutInfo.viewportEndOffset) / 2f
            val delta = (item.offset + item.size / 2f) - viewportCenter
            if (animate) listState.animateScrollBy(delta) else listState.scrollBy(delta)
        }
        settledIndex = highlightIndex
    }

    Box(
        modifier = modifier
            .padding(insideMargin)
            .overScrollHorizontal(isEnabled = { listState.canScrollBackward || listState.canScrollForward }),
    ) {
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .height(BreadcrumbBarDefaults.ItemHeight),
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(0.dp),
            verticalAlignment = Alignment.CenterVertically,
            overscrollEffect = null,
            userScrollEnabled = listState.canScrollBackward || listState.canScrollForward,
        ) {
            itemsIndexed(items) { index, item ->
                // 每一段自己算「高亮强度」：0 = 普通段，1 = 当前段。
                // 用布尔值驱动 animateFloatAsState ⇒ 高亮迁移就是这条曲线，
                // 中间任何一帧两段之和都恒为 1（第 2 条判据）。
                val lit by animateFloatAsState(
                    targetValue = if (hasHighlight && index == highlightIndex) 1f else 0f,
                    animationSpec = Motion.standard(Motion.BreadcrumbHighlight),
                    label = "breadcrumbLit-$index",
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BreadcrumbSegmentAnimated(
                        text = item.text ?: item.path,
                        lit = lit,
                        enabled = enabled,
                        colors = colors,
                        itemMaxWidth = itemMaxWidth,
                        onClick = { currentOnItemClick(index) },
                    )
                    if (index < items.lastIndex) {
                        CuIcon(
                            symbol = CuSymbols.chevronForward,
                            contentDescription = null,
                            // 0.1.68：10dp → 8dp，且两侧不再加 padding。
                            // 两段文字之间的总间隙 = 3dp（段内边距）+ 8dp（图标）+ 3dp
                            // = **14dp**，只留"一捏捏"的呼吸量；分隔符仍是可辨认的箭头，
                            // 只是不再把两段文字推得很开。
                            size = 8.dp,
                            // 分隔符颜色与上游一致：启用态 `separatorColor`、
                            // 禁用态 `disabledColor`。
                            tint = if (enabled) colors.separatorColor else colors.disabledColor,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 单个面包屑段：颜色 / 字重随 [lit] 连续变化。
 *
 * `lit` 在 `graphicsLayer` **之外**读（`color = lerp(a, b, lit)` 必然走组合），
 * 因为颜色是 `Text` 的参数、没法在绘制阶段改。每帧只有两段在变（前一帧的高亮段
 * 与后一帧的高亮段），其余段 `lit` 恒为 0 或 1、参数不变 ⇒ 不重组。
 */
@Composable
private fun BreadcrumbSegmentAnimated(
    text: String,
    lit: Float,
    enabled: Boolean,
    colors: BreadcrumbBarColors,
    itemMaxWidth: Dp,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val textColor = when {
        !enabled -> colors.disabledColor
        else -> lerp(colors.color, colors.highlightColor, lit)
    }
    val background = when {
        !enabled -> colors.disabledBackgroundColor
        else -> lerp(colors.backgroundColor, colors.highlightBackgroundColor, lit)
    }
    // 字重与上游同一档（Normal 400 / Medium 500）：可变字重下可以连续插值，
    // 但这会带来一次全段文字重排（省略号位置抖动），所以按 **0.5 阈值** 切换，
    // 保证布局稳定 —— 判据第 3 条。
    val weight = if (lit >= 0.5f) FontWeight.Medium else FontWeight.Normal
    Box(
        modifier = Modifier
            .height(BreadcrumbBarDefaults.ItemHeight)
            .widthIn(max = itemMaxWidth)
            .clip(CircleShape)
            .background(background)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                onClickLabel = null,
                role = Role.Button,
                onClick = onClick,
            )
            // 0.1.68：段内左右 padding 8dp → **3dp**（见 BreadcrumbItemPadding 的 KDoc）。
            // 与分隔符 10dp→8dp、两侧 padding 2dp→0dp 一起收，文字间隙只剩
            // 3 + 8 + 3 = **14dp**；字号与点击热区高度不变。
            .padding(horizontal = BreadcrumbItemPadding),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = MiuixTheme.textStyles.body2.fontSize,
            fontWeight = weight,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
/**
 * 0.1.83：顶栏右滑打开侧栏的纯判据（可单测）。
 * 横向右滑占优、超过 touchSlop 且达到 48dp 阈值才触发。
 */
internal fun isSidebarOpenSwipe(dx: Float, dy: Float, slop: Float, threshold: Float): Boolean =
    dx > slop && kotlin.math.abs(dx) > kotlin.math.abs(dy) && dx >= threshold
