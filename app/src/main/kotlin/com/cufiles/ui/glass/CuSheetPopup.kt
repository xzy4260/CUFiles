package com.cufiles.ui.glass

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * **底部面板（Bottom Sheet）容器** —— 0.1.22 换掉"行级形变"之后的配置界面进入方式。
 *
 * ## 用户原话（这一版就是为它而做）
 *
 * > **进入网络存储配置界面进入动画还是不用那个了，换个**
 *
 * "那个"指 1.6.0 / 0.1.21 的「协议行**原地复制** → 放大位移**形变**到屏幕中间」
 * （[CuMorphPopup] + `anchorBounds` 那条链）。用户否掉的是**那一种进入方式**，
 * 不是它的参数。所以这里不是调 `heightFraction` / 换弹簧，而是**换机制**：
 *
 * | | 0.1.21（被否） | 0.1.22（本文件） |
 * |---|---|---|
 * | 起点 | **被点的那一行协议**的矩形（`Rect`） | **屏幕底边**（无 anchor，没有"起点矩形"这个概念） |
 * | 位移路径 | 中心 + 尺寸两条弹簧，从一行的中心长到屏幕中间 | 整块面板沿 **y 轴**从底边升起，尺寸恒定 |
 * | 依赖 | 每行要 `onGloballyPositioned` 上报矩形；`Rect.Zero` 时退化成"原地淡入" | **零依赖**：不需要任何锚点矩形 |
 * | 观感 | "从这一行里长出来" | "面板从下面推上来"（移动端表单的通行做法） |
 *
 * ## 为什么是这个方案（完整评估见 `docs/T2-ENTER-ANIM.md` §1）
 *
 * 四条候选（底部升起 / 全屏路由推入 / 中心缩放淡入 / 从加号展开）里选**底部升起**，
 * 三条理由，按重要性排序：
 *
 * 1. **它保住了用户明说过的生命周期要求**。用户原话是
 *    *「点击取消后关闭悬窗，此时显示界面应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）」*。
 *    这一条把方案 B（全屏路由推入）**排除掉了** —— 路由推入是一个 `AnimatedContent`
 *    换页，协议浮层属于上一页的子树，换页时它会**随页面一起离场**，取消时"回来"
 *    只能是**重新组合一次**，于是那 6 项会**重新播一遍进场动画**（用户看到的会是
 *    "取消 → 六项闪一下又出现"）。本文件是**组合内浮层**，协议浮层在整个过程中
 *    **一帧都没被卸载**，取消时它就在原地 ⇒ 逐字满足原话。
 * 2. **它不再需要"起点矩形"**。形变那套的复杂度全在 `anchorBounds`：谁上报、
 *    什么时候上报、拿不到时怎么退化。底部升起只需要"屏幕底边"这一条**常量**，
 *    于是"从加号进来"和"长按已保存项进来"两条路径**动画完全相同**（0.1.21 里后者
 *    只能退化成淡入，因为那条链上没有"被点的协议行"）。
 * 3. **方向感来自真实的空间关系**：面板从下面来、被遮罩压住的是后面的 6 项，
 *    用户一眼知道"这是叠在选协议上面的一层表单"，而不是"我跳到另一页了"。
 *
 * ## 关于"用户 1.0.0 否决过底部弹出"—— 我判断过，且认为不适用
 *
 * 用户 1.0.0 的原话是（`docs/T2-SIDEBAR-TOPBAR.md:28` 逐字引用）：
 *
 * > **不是底部弹出！就是侧栏**
 *
 * 那一句针对的是**侧栏**：当时把 `OverlayBottomSheet` 当侧栏用，用户要的是
 * "从左边滑出来的抽屉"（导航控件，随叫随到、承载整棵目录树）。
 * 本文件承载的是**一张要填十条字段的表单**：它是"从当前上下文里升起的一块工作区"，
 * 填完就消失，与"导航"完全不是一类东西。MIUI/HyperOS 自己的表单页（新建日程、
 * 编辑联系人）也是这个形态。
 *
 * 结论：那条否决**只约束侧栏**（`ui/sidebar` 那个目录现在就是自绘左抽屉，本文件一个像素
 * 都没碰它），**不能**外推成"全应用禁止底部面板"。理由与反例写在文档 §1.3。
 *
 * ## 与 miuix 的关系：几何/时长/曲线全部来自库，不自造
 *
 * | 维度 | 取值 | miuix 出处 |
 * |---|---|---|
 * | 滑动弹簧 | `folmeSpring(0.9f, 0.38f)` + 阈值 `0.00005f` | `layout/SheetMotion.kt` `slideSpec()` / `SHEET_PROGRESS_THRESHOLD` |
 * | 遮罩淡入 | `tween(300, DecelerateEasing(1.5f))` | `SheetMotion.dimEnterSpec()` |
 * | 遮罩淡出 | `tween(250, DecelerateEasing(1.5f))` | `SheetMotion.dimExitSpec()` |
 * | 顶部圆角 | **28dp**（底部两角为直角） | `BottomSheetDefaults.cornerRadius` |
 * | 行程 | **面板自身高度**（`distance = sheetHeight`） | `SheetMotion.slideOffset()` 的 `isGlass` 分支 |
 *
 * **为什么行程取"自身高度"而不是"容器高度"**：miuix 两个预设的区别就在这里 ——
 * `Default`（HyperOS 系统面板）走满容器高，`Glass` 走自身高。
 * 我们是"占 80% 高度、底边对齐屏幕底"的面板：走自身高时，`progress = 0` 那一帧
 * 面板的**顶边正好落在屏幕底边**（完全不可见），一帧都不浪费；走容器高则是
 * 按比例多推 20% 的空行程 —— 同样时长里每帧位移变小，"推上来"的力量感反而弱。
 *
 * ## 退出动画：**与进入完全对称**（同一条弹簧，同一条行程）
 *
 * `progress: 1 → 0`，用**同一个** `Motion.sheetSlideProgress()` 反向跑，播完才
 * `onDismissed()`。有意保留的三处**不对称**（都是 miuix 自己的选择，不是我调的）：
 *
 * | | 进入 | 退出 | 为什么不对称 |
 * |---|---|---|---|
 * | 面板位移 | 同一条 0.9/0.38 | 同一条 0.9/0.38 | **对称** —— 上下是同一个手势的正反两向，速度必须一样（这条正是 0.1.21 在文件区转场上被用户投诉过的坑） |
 * | 遮罩 | 300ms | 250ms | miuix `dimEnterSpec` / `dimExitSpec`：关闭要利落，画面先亮回 |
 *
 * 三条关闭路径（底栏「取消」/ 返回键 / 点遮罩 / 顶栏叉）**全部走 `onDismissRequest`**，
 * 只"请求关闭"，真正卸载在收拢**播完之后** —— 所以任何一帧都还是一块正在缩下去的面板，
 * 不会出现"面板消失、页面突然露出来"的硬切（0.1.21 的 `CuMorphPopup` 也是这个口径，
 * 这条经验照搬，与"换动画"不冲突）。
 *
 * ## 键盘
 *
 * 安全区是 `WindowInsets.ime ∪ systemBars`（与 `AppNavHost` / `CuMorphPopup` 同一口径）。
 * 面板高度 = `min(主机高 × heightFraction, 安全区高)`，且底边**永远贴安全区底边**
 * ⇒ 键盘一弹，`safeBottom` 变大、面板自动变矮并整体上移，正在输入的字段不会被压到
 * 键盘后面。高度变化本身也走 [Motion.sheetSlideProgress] 那条弹簧（不是硬跳）。
 *
 * @param show 是否展开。首次组合若已是 `true`，会从 `progress = 0` 播一次完整升起
 *   （见下方 `Animatable` 处的注释：这一处 0.1.21 踩过"一帧不播"的坑）。
 * @param onDismissRequest 用户请求关闭（返回键 / 点遮罩 / 顶栏叉 / 底栏取消）。
 * @param onDismissed 收拢动画**播完**、面板已从组合移除时调用（清业务状态用）。
 * @param title 面板标题（顶栏那一行）。
 * @param heightFraction 面板占**宿主高度**的比例（默认 [SheetPopupHeightFraction] = 0.84；
 *   由实测余量反推，理由见该常量的文档）。
 * @param maxWidth 面板宽度上限（大屏 / 平板不铺满）。
 * @param showHandle 顶部那条拖拽指示条（`BottomSheetDefaults.dragHandleColor()` 同色）。
 * @param body 面板内容。参数是给内容用的内边距；内容自己负责滚动与底部动作条。
 */
@Composable
fun BoxScope.CuSheetPopup(
    show: Boolean,
    onDismissRequest: () -> Unit,
    onDismissed: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    heightFraction: Float = SheetPopupHeightFraction,
    maxWidth: Dp = SheetPopupMaxWidth,
    cornerRadius: Dp = SheetPopupCornerRadius,
    contentPadding: PaddingValues = PaddingValues(bottom = 8.dp),
    showHandle: Boolean = true,
    body: @Composable (PaddingValues) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current

    // 0.1.73：所有底部弹出统一使用库的 **GlassBottomSheet**（玻璃组件）。
    // 无 glass 能力 / 无 root 录制宿主时退回下面的原实现，功能与键盘/退场语义不变。
    val glassBackdropHost = LocalCuGlassMenuBackdropHost.current
    if (isGlassFeatureEnabled() && glassBackdropHost != null) {
        CuGlassBottomSheet(
            show = show,
            onDismissRequest = onDismissRequest,
            onDismissed = onDismissed,
            title = title,
            backdrop = glassBackdropHost.backdrop,
            modifier = modifier,
            maxWidth = maxWidth,
            cornerRadius = cornerRadius,
            showHandle = showHandle,
            contentPadding = contentPadding,
            body = body,
        )
        return
    }

    // ── 0.1.41 t4（用户第 5 条「从屏幕底部向上弹出的那个界面…纯黑太丑了」）─────
    //
    // ## 改的是什么：**面板体从"页面层"令牌换到"面板层"令牌**（不是"把黑调亮"）
    //
    // 改前面板体是 `colors.surface`。而本工程的 `surface` **在两套主题里都恰好等于
    // `background`**（浅色同 `#F2F3F5`、深色同"页面的纯黑"，见 `theme/CuFilesColorSchemes`
    // 里 `LightSurface`/`PureBlackSurface` 的定义行，与 `theme/DarkPaletteTest`
    // 里那条「`surface` 与 `background` 刻意相等」的注释）⇒ **面板体从来没有自己那一档色，
    // 它一直是"页面底色"**。
    //
    // | | 浅色 | 深色 | 后果 |
    // |---|---|---|---|
    // | 面板体 = 页面 | 同 `#F2F3F5` | 同"纯黑" | 面板与页面**无分层** |
    // | 浅色下为什么"看起来还行" | 遮罩把页面压暗一档，边界靠**遮罩**给出来 | — | 巧合，不是设计 |
    // | 深色下为什么"纯黑一片" | — | 遮罩是"黑压黑" ⇒ **差分 = 0** | 巧合消失 ⇒ 用户报的那个观感 |
    //
    // 实测（emulator-5556 / 0.1.40 / 1080×2400 / 420dpi，`adb exec-out screencap -p` 逐像素）：
    // ```
    // 深色  面板体 #000000（占面板 42.1%） == 面板外页面 #000000
    //       面板内 Card #1F1F22（52.2%）、chip #262629 ⇒ **面板这层确实在画**（不是"没画背景"）
    // 浅色  面板体 #F2F3F5、Card #FFFFFF、面板外（遮罩后）#CACBCD
    // ```
    // ⇒ 三条证据合起来排除的正是最容易误判的两个解释：
    // **① 子卡片比面板体亮 ⇒ 不是"背景没画、透出窗口底色"**；
    // **② 面板体的值等于令牌本身（不是 alpha 算出来的）⇒ 不是"遮罩把面板压没了"**；
    // **③ 遮罩"黑压黑"后差分仍为 0 ⇒ 也不是"遮罩太黑"**。
    //
    // ## 为什么是 `surfaceVariant` 而不是"写死一个深灰"
    //
    // `surfaceVariant` 在本工程的层级台阶里**正好夹在页面与卡片之间**
    // （`theme/DarkPaletteTest` 的 `the inactive pane sits between the page and the card`
    // 就在守这条关系；深色下它是"非激活栏"那一档）。
    // ⇒ 改完之后两个主题都成立、且**四级递亮**：
    // ```
    // 浅色：遮罩后页面 < 面板体 < Card < 二级填充
    // 深色：页面 < 面板体 < Card < 二级填充
    // ```
    // ⇒ 而"写死深灰"会留下同一个坑：**下一个新面板若还用 `surface` ⇒ 又黑一次**。
    // 换成令牌之后，"面板体用 `surfaceVariant`"成为一个**可复制的做法**，不是一次性补丁。
    //
    // ## ⚠️ 三处必须**同时**用这同一个值（这是本改动的完整面）
    //
    // | 位置 | 为什么它会跟着变 |
    // |---|---|
    // | 面板体 `background` | 主体 |
    // | `rememberLayerBackdrop(backgroundColor = …)` | 采样层的**兜底色**：面板还没录制到内容时它先铺这一层 |
    // | `CuProgressiveBlurTopBar(tintColor = …)` | 糊带的**叠色**：它与面板同色才"静止时融进面板" |
    // ⇒ 只改第一处 ⇒ **顶栏会浮出一条比面板暗的带子**（糊带还在叠旧的 `surface`）。
    // 所以这里抽一个 `panelColor` 局部量做**唯一真值源**，三处都读它 ——
    // 与"镜像实现 ⇒ 对称缺口"同族的教训：能用一个值表达的事，不要写三遍。
    val panelColor = colors.surfaceVariant

    // ── 进度：**固定从 0 起** ────────────────────────────────────────────────
    //
    // 与 `CuMorphPopup` 同一个坑、同一个解法：写成
    // `remember { Animatable(if (show) 1f else 0f) }` 时，首次组合若 `show = true`，
    // Animatable 直接以终点值诞生，`animateTo(1f)` 等于"从 1 到 1" ⇒ **整段升起一帧都不播**
    // （1.6.0 实机抓到的就是"点一下协议 → 面板整块闪出来"）。
    // 现在恒从 0 起，`LaunchedEffect(show)` 负责 0→1。
    val progress = remember { Animatable(0f) }
    var composed by remember { mutableStateOf(show) }
    val latestDismissed by rememberUpdatedState(onDismissed)

    LaunchedEffect(show) {
        if (show) {
            composed = true
            progress.animateTo(1f, Motion.sheetSlideProgress())
        } else {
            // 收拢：同一条 0.9/0.38 弹簧反向跑；0.1.69 起用退出专用阈值
            // [Motion.SheetSlideExitCutoff]（0.02）提前收尾，避免 0.02→0.00005 的
            // 弹簧尾段让面板贴底后还停顿约 0.4s 才移除（用户反馈的「到最底下停顿一下」）。
            // 下方 graphicsLayer 把 [0.02,1] 映射回 [0,1]，因此到 0.02 时面板已完全在
            // 安全区底边以下；这里再 snapTo(0) 后卸载，无可见跳变。
            progress.animateTo(0f, Motion.sheetSlideExitProgress())
            progress.snapTo(0f)
            composed = false
            latestDismissed()
        }
    }

    if (!composed) return

    // 遮罩：进入 300ms / 退出 250ms（miuix `SheetMotion.dimEnterSpec/dimExitSpec`）。
    val scrimAlpha by animateFloatAsState(
        targetValue = if (show) 1f else 0f,
        animationSpec = if (show) Motion.scrimEnter() else Motion.scrimExit(),
        label = "cuSheetPopupScrim",
    )

    // 返回键与"点遮罩 / 顶栏叉 / 底栏取消"走**同一条**路径：只请求关闭。
    BackHandler(enabled = true, onBack = onDismissRequest)

    val hostOrigin = remember { mutableStateOf(IntOffset.Zero) }
    var hostSize by remember { mutableStateOf(IntSize.Zero) }

    // ── 0.1.23（用户第 ① 条）：顶栏糊带的**采样层** ────────────────────────
    //
    // `rememberLayerBackdrop()` 只分配一个 `GraphicsLayer`（成本≈0）；真正录制靠
    // `Modifier.layerBackdrop`，本文件里挂在**内容那一层**（见下面结构图 ① 的说明）。
    // 能力不足 / 用户关掉 glass 时给 `null` ⇒ 糊带走纯色渐变兜底，一次录制都不发生。
    val sheetBackdrop = if (isGlassFeatureEnabled()) {
        // 兜底色 = 面板体色（`panelColor`，0.1.41 t4）：采样层在"还没录到内容"的那几帧
        // 先铺这一层，若与面板体不同色，面板刚升起的头一帧会闪一下另一档底色。
        rememberLayerBackdrop(backgroundColor = panelColor)
    } else {
        null
    }

    // 0.1.65：IME 底部安全区也必须与面板高度用**同一条弹簧**同步动画。
    //
    // 改前 `safeBottomPx` 是未动画的即时值，而 `heightAnim` 在追目标：
    // 部分系统切到安全键盘时 IME 高度会瞬时变化（中间还可能先掉到 0 再长回来），
    // `topPx = hostHeight - safeBottomPx - heightAnim` 的减数瞬间跳、被减数慢慢追，
    // 面板就上下抖一下。现在二者取同一个 `Motion.sheetSlideProgress()` 弹簧，
    // 且 `targetHeight` 用**目标**安全区计算（两条弹簧目标固定、互不嵌套），
    // 键盘切换时顶边 / 底边沿同一条曲线平稳过渡。
    val targetSafeBottomPx = with(density) {
        WindowInsets.ime.union(WindowInsets.systemBars).getBottom(this).toFloat()
    }
    val safeBottomPx by animateFloatAsState(
        targetValue = targetSafeBottomPx,
        animationSpec = Motion.sheetSlideProgress(),
        label = "cuSheetPopupSafeBottom",
    )
    val safeTopPx = with(density) {
        WindowInsets.systemBars.getTop(this) + SheetPopupSafeTopInset.toPx()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                val pos = it.positionInWindow()
                hostOrigin.value = IntOffset(pos.x.roundToInt(), pos.y.roundToInt())
                hostSize = it.size
            },
    ) {
        // ── 遮罩：点它关闭 ──────────────────────────────────────────────────
        //
        // 0.55 倍 `windowDimming`（与 `CuMorphPopup` 同档）：后面的 6 个协议项
        // **必须还看得见** —— 用户那句"取消后应仍是那 6 个悬窗"的前提就是
        // 它们在整段交互里一直可读（而且**没有被卸载**）。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    colors.windowDimming.copy(
                        alpha = colors.windowDimming.alpha * SheetPopupScrimFraction * scrimAlpha.coerceIn(0f, 1f),
                    ),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest,
                ),
        )

        val hostWidth = hostSize.width.toFloat()
        val hostHeight = hostSize.height.toFloat()
        if (hostWidth <= 0f || hostHeight <= 0f) return@Box

        // ── 终点几何（每帧按最新安全区重算，高度变化走弹簧）──────────────────
        val sideMarginPx = with(density) { SheetPopupSideMargin.toPx() }
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val targetWidth = minOf(hostWidth - sideMarginPx * 2f, maxWidthPx).coerceAtLeast(0f)
        // 目标高度用**目标**安全区（而不是正在动画的 safeBottomPx）计算，
        // 让 safeBottomPx 与 heightAnim 各自朝固定目标走同一条弹簧；
        // 若用动画值算 targetHeight，会变成 target 追动画值的嵌套弹簧，产生迟滞。
        val targetSafeHeight = (hostHeight - safeTopPx - targetSafeBottomPx).coerceAtLeast(0f)
        // 比例夹进 (0, 1]：0 会让面板塌成一条线；>1 会超出安全区（把上面的夹取作废）。
        val targetHeight = minOf(hostHeight * heightFraction.coerceIn(0.05f, 1f), targetSafeHeight)
            .coerceAtLeast(0f)

        // 首次组合直接取目标值（`animateFloatAsState` 的初值 = target，不会先画一帧 0 高），
        // 之后（键盘弹起 / 旋转 / 分屏）才走弹簧 —— 这就是"键盘弹起时面板平滑让位"的来源。
        val widthAnim by animateFloatAsState(
            targetValue = targetWidth,
            animationSpec = Motion.sheetSlideProgress(),
            label = "cuSheetPopupWidth",
        )
        val heightAnim by animateFloatAsState(
            targetValue = targetHeight,
            animationSpec = Motion.sheetSlideProgress(),
            label = "cuSheetPopupHeight",
        )

        val leftPx = hostOrigin.value.x + (hostWidth - widthAnim) / 2f
        // **底边贴安全区底边**：键盘 / 导航栏一涨，top 自动上移。
        val topPx = hostOrigin.value.y + hostHeight - safeBottomPx - heightAnim

        // 0.1.69：退出时把 [SheetSlideExitCutoff, 1] 映射回 [0, 1]；进入仍保留
        // 弹簧过冲（coerceIn 0..1.2）。这样退出在 0.02 处已完全滑出屏幕，可立即卸载。
        val rawProgress = progress.value
        val p = if (show) {
            rawProgress.coerceIn(0f, 1.2f)
        } else {
            ((rawProgress - Motion.SheetSlideExitCutoff) / (1f - Motion.SheetSlideExitCutoff))
                .coerceAtLeast(0f)
        }
        val radiusPx = with(density) { cornerRadius.toPx() }

        Box(
            modifier = modifier
                // 面板按"终态尺寸 + 终态位置"布局；下面的 graphicsLayer 只做位移与裁剪，
                // 因此**内容一帧都不会重新排版**（文字不会因动画抖动）。
                .sheetPanelFrame(
                    widthPx = widthAnim,
                    heightPx = heightAnim,
                    leftPx = leftPx,
                    topPx = topPx,
                    hostOrigin = hostOrigin.value,
                )
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0.5f, 0f)
                    // 行程 = **面板自身高度**（`SheetMotion.slideOffset` 的 isGlass 分支）：
                    // p = 0 时顶边正好落在安全区底边 ⇒ 完全不可见；p = 1 时 0。
                    translationY = heightAnim * (1f - p)
                    shape = RoundedCornerShape(
                        topStart = radiusPx,
                        topEnd = radiusPx,
                        bottomStart = 0f,
                        bottomEnd = 0f,
                    )
                    clip = true
                }
                // 面板体色（0.1.41 t4）：与采样层 / 糊带叠色**同一个** `panelColor`。
                .background(panelColor)
                // 面板吃掉触摸（否则手指按在输入框上会先点到遮罩、把面板关掉）。
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    }
                },
        ) {
            // ── 0.1.23（用户第 ① 条）：顶栏**渐进模糊** ────────────────────────────
            //
            // 用户原话：*「设置页和**编辑网络存储**界面的顶栏，都采用 Nexio 一样的模糊效果」*。
            //
            // ## 为什么这里必须改结构（不是"加一层糊带"就行）
            //
            // 改前是 `Column { handle; SheetHeader; Box(weight(1f)){ body } }` ——
            // 顶栏与内容是**上下排开**的兄弟，内容**永远不会**滚到顶栏下面。
            // 在那个结构上铺一条糊带，它采到的永远是空气（面板底色是纯 `surface`），
            // 也就是"看起来像做了、其实什么都没有"。
            //
            // 所以要先把顶栏变成**覆盖层**（`Box` 叠在内容之上），内容才会从它下面
            // 穿过去 —— 那正是 Nexio `ProgressiveBlurTopBar` 成立的前提
            // （`DocumentPageScaffold.kt:214-240`：内容在下面滚、糊带在上面采）。
            //
            // ## 代价与补偿
            //
            // 顶栏不再占布局高度 ⇒ 内容会顶到面板最上沿。因此把
            // **`headerOverlayHeight` 加进给 `body` 的 `contentPadding.top`**，
            // 内容首帧仍然从顶栏下沿开始（与改前同一个视觉位置），滚动时才往上穿。
            val headerHeight = (if (showHandle) SheetDragHandleHeight else 0.dp) + SheetPopupHeaderHeight
            Box(modifier = Modifier.fillMaxSize()) {
                // ① 内容（在**下**层）
                //
                // `sheetBackdrop` 挂在这一层（内容），**不挂整块面板**：
                // 顶栏是它的兄弟且在其后绘制 ⇒ 录制结果里没有顶栏自己，
                // 不会出现"玻璃采到自己"的鬼影（NEXIO-UI-SPEC §5.5 第 3 条）。
                // 本组合只在面板打开期间存在 ⇒ 录制也是按需的，关掉即结束。
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (sheetBackdrop != null) {
                                Modifier.layerBackdrop(sheetBackdrop)
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    // 内容区**有界**：表单自己是 `Column { LazyColumn(weight(1f)); ActionBar }`，
                    // 拿到有界高度后才会"中间滚、动作条固定"。
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                            body(
                                PaddingValues(
                                    top = contentPadding.calculateTopPadding() + headerHeight,
                                    bottom = contentPadding.calculateBottomPadding(),
                                    // start/end 原样透传（本容器只有垂直方向的语义）；
                                    // `calculateStartPadding` 需要显式 LayoutDirection，
                                    // 而面板的左右内边距恒为调用方给的值、与方向无关，
                                    // 所以直接读 `paddingValues` 的原始分量即可。
                                    start = contentPadding.calculateLeftPadding(
                                        androidx.compose.ui.unit.LayoutDirection.Ltr,
                                    ),
                                    end = contentPadding.calculateRightPadding(
                                        androidx.compose.ui.unit.LayoutDirection.Ltr,
                                    ),
                                ),
                            )
                        }
                    }
                }

                // ② 顶栏（在**上**层）：糊带 + 指示条 + 标题行
                Box(modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // 糊带铺在 handle + 标题行**之下**：滚动时内容从这条带子下面
                        // 糊着穿过去（Nexio 同款 10.8dp 渐进半径）。
                        Box(modifier = Modifier.fillMaxWidth()) {
                            CuProgressiveBlurTopBar(
                                backdrop = sheetBackdrop,
                                height = headerHeight,
                                // 叠色 = 面板体色（0.1.41 t4 的 `panelColor`）—— 与面板自身同色，
                                // 于是糊带只在"有内容穿过来"时可见，静止时完全融进面板。
                                // ⚠️ 这一处**必须**跟着面板体一起改：只改 `background` 而漏了它，
                                // 顶栏会浮出一条比面板暗一档的带子（糊带还在叠旧令牌）。
                                tintColor = panelColor,
                                // **不需要**像设置页那样做"滚动才淡入"的门控：
                                //
                                // 设置页要门控是因为**静止时它下面是空的**，糊带会叠在
                                // `background` 上、把顶栏提亮一档（1.7.2 的老 bug）。
                                // 而本面板的糊带叠的是**面板体色**（`panelColor`，面板自己的底色），
                                // 静止时下面没有任何内容 ⇒ **模糊一块纯色 = 同一块纯色**，
                                // 渲染结果与不铺糊带逐像素相同。所以恒为 1f 是对的，
                                // 而且省掉一个"怎么知道表单滚没滚"的跨文件耦合
                                // （表单的 `LazyListState` 在 `ui/remote/**`，不是本容器的）。
                                reveal = 1f,
                            )
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (showHandle) SheetDragHandle()
                                SheetHeader(title = title, onClose = onDismissRequest)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 面板占宿主高度的比例：**0.84**（0.1.22 由 0.80 上调）。
 *
 * ## 为什么是 0.84 —— 由实测余量反推，不是"调大一点试试"
 *
 * 判据（详见 `docs/T2-ENTER-ANIM.md` §10）：**最紧的一份表单滚到底后，
 * 距离固定动作条还剩多少像素**。实测六份里最紧的是 SMB / S3：
 *
 * | `heightFraction` | 面板高 | SMB 余量 | 能塞下的行 |
 * |---|---|---|---|
 * | 0.80（原值） | 1920 px | **154 px** | 纯行（147px）1 个；**带说明行（158px）0 个** ❌ |
 * | **0.84（现值）** | **2016 px** | **250 px** | 纯行 1 个（余 103px）；**带说明行 1 个（余 92px）** ✅ |
 * | 0.86 | 2064 px | 298 px | 纯行 2 个只余 4px —— 那不是预算，是运气 |
 *
 * **为什么必须跳过 0.80**：`form-engineer` 重做表单时，"给某一行补一句灰色说明"
 * 是常态（规格里每个字段都带灰字）。而带说明行 158px **装不进 154px 的余量**
 * （差 4px）⇒ 0.80 下**连改文案都会让 SMB 贴底**。这不是"加字段"才有的风险。
 *
 * ## 上限：0.904（再大完全无效，且**不会报错**）
 *
 * 面板高 = `min(hostHeight × fraction, safeHeight)`，本机 `safeHeight = 2169.5px`
 * ⇒ `fraction ≥ 2169.5/2400 = 0.904` 之后恒定 2170px，**调大等于没调**。
 * 判据：**量面板顶边（不是卡片顶边！深色下两者差 268px），一旦稳定在 168px
 * （= safeTop）就是被夹死了**。
 *
 * ## 为什么不再往上（0.86+）
 *
 * 那是**语义**上限而不是技术上限：面板上沿会逼近状态栏，
 * "从下面推上来的一张卡片"读不出来（变成"另一页"），
 * 与用户 0.1.21 说的「悬窗不要占据整个屏幕过大的空间」相悖。
 */
internal const val SheetPopupHeightFraction: Float = 0.84f

/** 面板宽度上限。 */
internal val SheetPopupMaxWidth: Dp = 560.dp

/** 顶部圆角（`BottomSheetDefaults.cornerRadius` = 28dp；底部两角为直角）。 */
internal val SheetPopupCornerRadius: Dp = 28.dp

/** 左右安全边距。 */
internal val SheetPopupSideMargin: Dp = 12.dp

/** 距状态栏的额外距离。 */
internal val SheetPopupSafeTopInset: Dp = 12.dp

/** 遮罩取 `windowDimming` 的这个比例（后面的协议浮层必须还看得见）。 */
internal const val SheetPopupScrimFraction: Float = 0.55f

/** 顶部顶栏高度（标题 + 叉）。 */
internal val SheetPopupHeaderHeight: Dp = 52.dp

/**
 * 顶部拖拽指示条占用的高度（`SheetDragHandle` 的 padding 8 + 4 + 2）。
 *
 * 顶栏改成**覆盖层**之后，内容需要这个高度来算首个可见位置
 * （见 `CuSheetPopup` 里 `headerHeight` 的推导）。
 */
internal val SheetDragHandleHeight: Dp = 14.dp

/**
 * 把面板**布局**到终态矩形上（之后由 `graphicsLayer` 的 translation 映射到插值位置）。
 *
 * 为什么不用 `Alignment.BottomCenter` + `padding`：面板必须以 **window 坐标**落位
 * （安全区底边决定它的底边），而父 `Box` 的对齐只认自身尺寸。这里与
 * `CuMorphPopup.morphPanelFrame` 同一手法。
 */
private fun Modifier.sheetPanelFrame(
    widthPx: Float,
    heightPx: Float,
    leftPx: Float,
    topPx: Float,
    hostOrigin: IntOffset,
): Modifier = this.layout { measurable, _ ->
    val w = widthPx.roundToInt().coerceAtLeast(0)
    val h = heightPx.roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, h) {
        placeable.place(
            IntOffset(
                (leftPx - hostOrigin.x).roundToInt(),
                (topPx - hostOrigin.y).roundToInt(),
            ),
        )
    }
}

/**
 * 顶部拖拽指示条（4dp 高、36dp 宽）。
 *
 * 颜色用 `colorScheme.onSurfaceVariantSummary` 的 0.2 alpha —— 与
 * `BottomSheetDefaults.dragHandleColor()` 逐字相同（不写字面色值）。
 *
 * ## ⚠️ 它只是"指示条"，本面板**不支持拖拽关闭**（有意）
 *
 * miuix 的 `OverlayBottomSheet` 支持拖动把手往下拽关闭。本容器**故意不做**：
 * 面板里是一张**可滚动**的表单（`LazyColumn`），拖拽手势与列表滚动在同一个
 * 竖直轴上，误判会让"想滚到下一个字段"变成"把整张填了一半的表单拽没了"。
 * MIUI 自己的表单类面板（新建日程 / 编辑联系人）同样只保留指示条、不做拖拽关闭；
 * 关闭的三个入口（叉 / 取消 / 返回键 / 点遮罩）已经足够。
 *
 * 指示条仍然要画：它是"这层东西是从下面推上来的、可以退回去"的**静态语义**，
 * 与"能不能拖"是两件事。
 */
@Composable
private fun SheetDragHandle() {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 36.dp, height = 4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(colors.onSurfaceVariantSummary.copy(alpha = 0.2f)),
        )
    }
}

/**
 * 顶栏：标题 + 右侧叉。
 *
 * ## 为什么叉在**右**、而 `CuMorphPopup` 的叉在左
 *
 * 两个容器的语义不同：形变浮窗是"一块飘在页面中间、随时可收回去的卡片"，
 * 左上角叉是 MIUI 弹窗的惯例；底部面板是"页"的延伸，它的顶栏与
 * `TopAppBar` 同构（标题在左、动作在右），而**取消 / 保存已经在底栏**、
 * 且底栏的"取消"是最左那个 —— 若顶栏也把叉放左边，同一屏会出现两个
 * "左边那个退出按钮"，读起来像重复。放右侧后纵向动线是：
 * 顶部（次要退出）→ 底部（测试 / 取消 / 保存，拇指区）。
 *
 * 顶栏**不放保存**：规格第一条要求"测试 / 取消 / 保存"**成组**出现在每个添加界面，
 * 分成"顶栏一个、底栏两个"会让测试与保存隔着整张表单（0.1.21 已按此改，保留）。
 */
@Composable
private fun SheetHeader(title: String, onClose: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(SheetPopupHeaderHeight)
            .padding(start = 24.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MiuixTheme.textStyles.title4,
            color = colors.onSurface,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(4.dp))
        Box(
            modifier = Modifier
                .size(44.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClick = onClose,
                ),
            contentAlignment = Alignment.Center,
        ) {
            CuIcon(
                symbol = CuSymbols.cancel,
                contentDescription = "关闭",
                size = 22.dp,
                tint = colors.onSurface,
            )
        }
    }
}
