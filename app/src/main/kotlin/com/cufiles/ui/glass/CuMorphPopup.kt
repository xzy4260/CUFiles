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
import androidx.compose.ui.geometry.Rect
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
import androidx.compose.ui.util.lerp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

/**
 * **形变浮窗**：从某个"选项矩形"长成一块悬浮面板，返回时再收回去。
 *
 * ## 用户原话（1.6.0 第 ② 条）
 *
 * > **那个新增界面不要弹出新界面，用浮窗的形式，过渡动画从选的协议那个选项形变为
 * > 悬窗界面，注意处理返回动画等**
 *
 * 三件事分别对应下面的三段实现：
 *
 * 1. **"不要弹出新界面"** —— 不再用 `Dialog`（独立 window，整屏铺开，动画由系统给）。
 *    改成**组合内的浮层**：一块 `scrim` + 一块面板，画在同一个 `Box` 里，
 *    位置按 window 坐标绝对摆放。观感是"主界面上浮起一张卡片"，
 *    而不是"跳到了另一页"。
 * 2. **"从选的协议那个选项形变"** —— 起始矩形就是**被点的那一行协议**在 window 里的
 *    `Rect`（`RemoteProtocolPicker` 每行上报）。位置 / 尺寸 / 圆角三者同时插值：
 *
 *    | 维度 | 起点 | 终点 | 弹簧 |
 *    |---|---|---|---|
 *    | 尺寸 | 选项行尺寸 | 浮窗尺寸 | `GlassMotion.transformBounds(entering)` |
 *    | 中心 | 选项行中心 | 浮窗中心 | `GlassMotion.transformCenter(entering)` |
 *    | 圆角 | 选项行 15dp | 浮窗 20dp | 跟随尺寸进度 |
 *
 *    尺寸与中心用**两条不同速度**的弹簧 —— 这是 miuix `GlassTransformPopup` 的做法：
 *    中心先到位、尺寸后长大，读起来是"从这一行里长出来"而不是"整体放大"。
 *    两条弹簧的取值也照抄库：
 *    `transformBounds(true) = folmeSpring(0.8, 0.4)` /
 *    `transformCenter(true) = folmeSpring(0.8, 0.25)`（中心更快）；
 *    收回时两者对调（`(false)` 分别是 `0.28` / `0.4`）—— 收的时候先缩、再归位。
 * 3. **"注意处理返回动画"** —— 关闭时换成 `entering = false` 那一组弹簧，
 *    把上面三项**反向插值回起始矩形**，**播完才**从组合里移除（[onDismissed]）。
 *    所以"叉 / 返回键 / 点遮罩"三条路径都是**收回到那一行**，不是"啪一下消失"。
 *
 * ## 内容怎么跟着变（不做逐帧重排）
 *
 * 面板**按终态尺寸排版一次**，再用 `graphicsLayer` 的 `scaleX/scaleY` 把整块映射到
 * 当前插值矩形上 —— 与 `GlassTransformPopup` 的 `contentLayer` 同一手法。
 * 文字因此不会因为"每帧重新排版"而抖动（那是形变动画里最容易翻车的地方）；
 * 面板自己的**圆角是实时插值**的（`graphicsLayer.shape + clip`），
 * 所以边缘看起来是真的在"变圆"，不是一张图片被拉伸。
 *
 * 内容不透明度走 `GlassMotion.transformContentMaterial(entering)`（80ms 线性 +
 * 50ms 错峰）—— miuix 对浮层的明确取舍是"不透明度不做弹簧"，
 * 于是"面板已经能读了、但还在长"。
 *
 * ## 键盘（用户"注意处理返回动画**等**"里的"等"）
 *
 * 舱内是表单，键盘一定会弹。窗口是 `adjustResize`（`AndroidManifest.xml`），
 * 所以可用高度会变小。这里把 `WindowInsets.ime` 与 `systemBars` 取并集当安全区，
 * 浮窗终点只在安全区内求解 ⇒ 键盘弹出时面板**整体上移**并让出底部，
 * 不会把正在输入的那一行压到键盘后面。移动本身也走弹簧（不是硬跳）。
 *
 * ## 为什么遮罩只铺 `windowDimming` 的 0.55 倍
 *
 * 全屏 `Dialog` 的默认遮罩会让人误以为"跳页了"。浮窗要的是"页面还在、上面浮起一张卡片"：
 * 主界面必须仍然读得出来，所以遮罩比常规对话框浅，并且**随浮窗一起淡入**
 * （`Motion.scrimEnter()`，300ms 减速曲线 —— 面板先到、画面随后暗下来）。
 *
 * @param show 是否展开。
 * @param anchorBounds **起始 / 收回的矩形**（window 坐标，通常是被点的那一行协议）。
 * @param onDismissRequest 用户请求关闭（点遮罩 / 返回键 / 顶栏叉）。
 * @param onDismissed 收回动画**播完**、浮层已从组合移除时调用（清业务状态用）。
 * @param title 浮窗标题。
 * @param actions 顶栏右侧动作（保存按钮）。
 * @param body 面板内容。参数是**给内容用的内边距**（顶栏已经占了
 *   [MorphPopupHeaderHeight]，本外壳会把它加进去；body 里**不要**再套
 *   `imePadding()` / `statusBarsPadding()`）。
 */
@Composable
fun BoxScope.CuMorphPopup(
    show: Boolean,
    anchorBounds: Rect,
    onDismissRequest: () -> Unit,
    onDismissed: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = MorphPopupCornerRadius,
    contentPadding: PaddingValues = PaddingValues(bottom = 16.dp),
    /**
     * 面板占**可用高度**的比例（默认 [MorphPopupHeightFraction] = 0.88，改动前的行为）。
     *
     * ## 为什么它是一个参数（0.1.21 用户第 ③ 条）
     *
     * 用户原话：*「悬窗不要占据整个屏幕过大的空间」*。0.88 在 411×914dp 的本机上
     * 是 **~750dp 高**，几乎顶满整屏 —— 那读起来是"跳到了另一页"，不是"浮起一张卡片"。
     *
     * 表单类内容（六协议配置界面，FTP 8 项 / SFTP 8 项 / S3 9 项）用 `0.66f`：
     * ~600dp 的浮窗，上下各留出约 150dp 的页面可读区，"浮"这个语义才立得住。
     *
     * ## 改这个值时有三件事必须一起确认（不是只改一个数）
     *
     * 1. **内容必须能滚到底**：比例变小 ⇒ 更高概率溢出。表单的滚动容器要能滚到
     *    最后一个字段，而**动作按钮（保存）不能在滚动内容里**（否则用户滚到一半就
     *    找不到它了）；
     * 2. **键盘**：本文件只按 `ime ∪ systemBars` 让出安全区，`endHeight` 会随之缩小 ——
     *    这是好事（0.66f + 键盘时面板会自己变矮），但要实测"点密码框 → 键盘弹起 →
     *    面板没有被顶出可视区"；
     * 3. **终点矩形每帧重算**：`endHeight` 由 `safeHeight` 夹住，改比例**不影响**
     *    键盘/系统栏那条链路（见下面 `safeTopPx` / `safeBottomPx` 的求解）。
     */
    heightFraction: Float = MorphPopupHeightFraction,
    /**
     * 浮窗宽度上限（默认 [MorphPopupMaxWidth] = 560dp）。
     *
     * 大屏 / 平板上 560dp 已经收过，但**窄表单**（六协议配置界面只有一列字段）
     * 用 420dp 更贴手：一列输入框拉到 560dp 时眼睛要在左右之间来回扫。
     */
    maxWidth: Dp = MorphPopupMaxWidth,
    actions: @Composable () -> Unit = {},
    body: @Composable (PaddingValues) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current

    // ── 尺寸与中心两条进度 ────────────────────────────────────────────────
    //
    // ⚠️ 两条都**从 0 起**，哪怕首帧就是 `show = true`。
    //
    // 第一版写的是 `remember { Animatable(if (show) 1f else 0f) }` —— 首次组合时
    // `show` 已经是 true，于是 `Animatable` 直接以**终点值**诞生，`LaunchedEffect`
    // 里那句 `animateTo(1f)` 等于"从 1 到 1"，**整段形变一帧都不播**：
    // 实机抓到的就是"点一下协议 → 面板整块闪出来"（`/tmp/press/fs/` 的
    // f_001→f_003 里，面板在第一帧就已经是终态尺寸）。
    //
    // 现在固定从 0 起：首次组合 → `LaunchedEffect(true)` 跑 0→1，形变正常播放；
    // 后续 `show` 变 false → 跑 1→0 收回。两条路径共用同一对 Animatable，
    // 所以中途反转（用户刚点开马上按返回）也是从**当前值**接着走，不会跳。
    val boundsProgress = remember { Animatable(0f) }
    val centerProgress = remember { Animatable(0f) }
    var composed by remember { mutableStateOf(show) }
    val latestDismissed by rememberUpdatedState(onDismissed)

    LaunchedEffect(show) {
        if (show) {
            composed = true
            coroutineScope {
                launch { boundsProgress.animateTo(1f, GlassMotion.transformBounds(true)) }
                launch { centerProgress.animateTo(1f, GlassMotion.transformCenter(true)) }
            }
        } else {
            // 收回：两条弹簧同时反向跑，**都跑完**才允许移除 ——
            // 否则会出现"面板还在缩、背景已经没了"的残影。
            coroutineScope {
                launch { boundsProgress.animateTo(0f, GlassMotion.transformBounds(false)) }
                launch { centerProgress.animateTo(0f, GlassMotion.transformCenter(false)) }
            }
            composed = false
            latestDismissed()
        }
    }

    if (!composed) return

    val contentAlpha by animateFloatAsState(
        targetValue = if (show) 1f else 0f,
        animationSpec = GlassMotion.transformContentMaterial(entering = show),
        label = "cuMorphPopupContent",
    )
    val scrimAlpha by animateFloatAsState(
        targetValue = if (show) 1f else 0f,
        animationSpec = Motion.scrimEnter(),
        label = "cuMorphPopupScrim",
    )

    // 返回键走与"叉"完全相同的路径（只请求关闭，动画在外壳里跑完）。
    BackHandler(enabled = true, onBack = onDismissRequest)

    val hostOrigin = remember { mutableStateOf(IntOffset.Zero) }
    var hostSize by remember { mutableStateOf(IntSize.Zero) }

    // 安全区：键盘 ∪ 系统栏。键盘弹起时 availableHeight 会变小、
    // 这个 inset 会变大，两者叠加让面板上移。
    val safeBottomPx = with(density) {
        WindowInsets.ime.union(WindowInsets.systemBars).getBottom(this).toFloat()
    }
    val safeTopPx = with(density) {
        WindowInsets.systemBars.getTop(this) + MorphPopupSafeTopInset.toPx()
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
        // ── 遮罩：点它关闭（与 miuix 浮层一致）───────────────────────────
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    colors.windowDimming.copy(
                        alpha = colors.windowDimming.alpha * MorphPopupScrimFraction * scrimAlpha,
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

        // 终点矩形（每帧重算，然后交给弹簧追）。
        val sideMargin = with(density) { MorphPopupSideMargin.toPx() }
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val endWidth = minOf(hostWidth - sideMargin * 2f, maxWidthPx).coerceAtLeast(0f)
        val safeHeight = (hostHeight - safeTopPx - safeBottomPx).coerceAtLeast(0f)
        // 比例夹进 (0, 1]：0 会让 `scaleX/scaleY` 直接退化到 0.0001 的兜底、
        // 面板等于消失；>1 会超出安全区（那把 `safeHeight` 的夹取作废）。
        val endHeight = minOf(hostHeight * heightFraction.coerceIn(0.05f, 1f), safeHeight)
            .coerceAtLeast(0f)
        val endLeft = hostOrigin.value.x + (hostWidth - endWidth) / 2f
        val endTop = hostOrigin.value.y + safeTopPx + ((safeHeight - endHeight) / 2f).coerceAtLeast(0f)

        val endLeftAnim = remember { Animatable(endLeft) }
        val endTopAnim = remember { Animatable(endTop) }
        val endWidthAnim = remember { Animatable(endWidth) }
        val endHeightAnim = remember { Animatable(endHeight) }
        LaunchedEffect(endLeft, endTop, endWidth, endHeight) {
            coroutineScope {
                launch { endLeftAnim.animateTo(endLeft, GlassMotion.transformBounds(true)) }
                launch { endTopAnim.animateTo(endTop, GlassMotion.transformBounds(true)) }
                launch { endWidthAnim.animateTo(endWidth, GlassMotion.transformBounds(true)) }
                launch { endHeightAnim.animateTo(endHeight, GlassMotion.transformBounds(true)) }
            }
        }

        val end = Rect(
            endLeftAnim.value,
            endTopAnim.value,
            endLeftAnim.value + endWidthAnim.value,
            endTopAnim.value + endHeightAnim.value,
        )
        // 起点：被点的那一行。拿不到有效矩形就退化成"原地淡入"，
        // 但绝不会把面板放到屏幕外。
        val start = if (anchorBounds.width > 1f && anchorBounds.height > 1f) {
            anchorBounds
        } else {
            Rect(end.center.x - 4f, end.center.y - 2f, end.center.x + 4f, end.center.y + 2f)
        }

        val sizeFraction = boundsProgress.value.coerceIn(0f, 1f)
        val centerFraction = centerProgress.value.coerceIn(0f, 1f)
        val frameWidth = lerp(start.width, end.width, sizeFraction)
        val frameHeight = lerp(start.height, end.height, sizeFraction)
        val frameLeft = lerp(start.center.x, end.center.x, centerFraction) - frameWidth / 2f
        val frameTop = lerp(start.center.y, end.center.y, centerFraction) - frameHeight / 2f
        val frameRadiusPx = lerp(
            with(density) { MorphPopupAnchorCornerRadius.toPx() },
            with(density) { cornerRadius.toPx() },
            sizeFraction,
        ).coerceAtLeast(0f)

        val scaleX = if (end.width > 0f) (frameWidth / end.width).coerceAtLeast(0.0001f) else 1f
        val scaleY = if (end.height > 0f) (frameHeight / end.height).coerceAtLeast(0.0001f) else 1f
        val frameRadiusDp = with(density) { frameRadiusPx.toDp() }

        Box(
            modifier = modifier
                // 面板**按终态尺寸**布局到终态位置；下面的 graphicsLayer 再把它
                // 压到"插值矩形"上。变换原点放在左上角，因此两个轴的缩放
                // 直接对应"宽/高的插值比例"。
                .morphPanelFrame(
                    widthPx = endWidthAnim.value,
                    heightPx = endHeightAnim.value,
                    leftPx = endLeftAnim.value,
                    topPx = endTopAnim.value,
                    hostOrigin = hostOrigin.value,
                )
                .graphicsLayer {
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = frameLeft - end.left
                    translationY = frameTop - end.top
                    this.scaleX = scaleX
                    this.scaleY = scaleY
                    alpha = contentAlpha.coerceIn(0f, 1f)
                    shape = RoundedCornerShape(frameRadiusDp)
                    clip = true
                }
                .background(colors.surface)
                // 面板自己吃掉触摸（不让点击穿透到下面的遮罩），
                // 否则手指按在输入框上会先把浮窗关掉。
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    }
                },
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                MorphPopupHeader(title = title, onClose = onDismissRequest, actions = actions)
                Box(modifier = Modifier.fillMaxSize()) {
                    body(contentPadding)
                }
            }
        }
    }
}

/** 浮窗顶栏高度（标题 + 叉 / 保存）。 */
internal val MorphPopupHeaderHeight: Dp = 56.dp

/** 浮窗圆角（与 `GlassPopupDefaults.CornerRadius` 同一档）。 */
internal val MorphPopupCornerRadius: Dp = 20.dp

/** 起点的圆角：协议选项行本身的圆角。 */
internal val MorphPopupAnchorCornerRadius: Dp = 14.dp

/** 左右安全边距。 */
internal val MorphPopupSideMargin: Dp = 16.dp

/** 浮窗宽度上限（大屏 / 平板上不要铺满）。 */
internal val MorphPopupMaxWidth: Dp = 560.dp

/** 浮窗占可用高度的比例（留出上下呼吸位，才是"浮"在页面上）。 */
internal const val MorphPopupHeightFraction: Float = 0.88f

/** 离状态栏的额外距离。 */
internal val MorphPopupSafeTopInset: Dp = 16.dp

/** 遮罩取 `windowDimming` 的这个比例：浮窗要比全屏对话框**浅**（页面还得看得见）。 */
internal const val MorphPopupScrimFraction: Float = 0.55f

/**
 * 把面板**布局**到终态矩形上（之后由 `graphicsLayer` 的 scale/translation 映射到插值矩形）。
 *
 * 为什么要单独一个 `layout`：面板必须**按终态尺寸**测量，否则每帧重新排版会让文字抖动；
 * 它也不能参与父 `Box` 的对齐 —— 位置完全由我们按 window 坐标指定。
 */
private fun Modifier.morphPanelFrame(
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

/** 浮窗顶栏：左侧叉 + 标题 + 右侧动作（保存）。 */
@Composable
private fun MorphPopupHeader(
    title: String,
    onClose: () -> Unit,
    actions: @Composable () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(MorphPopupHeaderHeight)
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
        Spacer(Modifier.width(4.dp))
        Text(
            text = title,
            style = MiuixTheme.textStyles.title4,
            color = colors.onSurface,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        actions()
        Spacer(Modifier.width(6.dp))
    }
}
