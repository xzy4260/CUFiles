package com.cufiles.ui.glass

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import com.cufiles.theme.CuContextMenuMetrics
import com.cufiles.ui.components.CuContextMenuContent
import com.cufiles.ui.components.CuContextMenuGroup
import com.cufiles.ui.components.cuContextMenuStartRect
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

private const val HandoverLogTag = "CuGlassHo"

/**
 * 悬窗**退场**的自绘幽灵层（0.1.34 t59）。
 *
 * ## 它为什么存在（缺陷：退场 600ms 内全屏拦截触摸）
 *
 * 用户原话：
 *
 * > 「长按弹出面板点空白关闭后再怎么长按或拖动都无反应，修复」
 *
 * t57 修好了「协程死亡」（快速连按不再丢状态机），但**退场期仍然吃触摸**。
 * 验收人实测（每档 5 次）：
 *
 * | 点空白后延迟 | 再长按成功 |
 * |---|---|
 * | 0.00 / 0.10 / 0.20 s | **0 / 5** |
 * | 0.30 / 0.40 / 0.50 s | 3 / 1 / 3 |
 * | 0.60 s | 4 / 5 |
 * | 0.70 / 0.90 s | 5 / 5 |
 *
 * **⇒ 阈值 0.6~0.7s；且左栏（面板矩形内）0/5、右栏（矩形外）0/5 ⇒ 全屏拦截。**
 *
 * ## 根因在**库里**，且只有一处来源（已下 `miuix-glass-0.9.5-rc03-sources.jar` 逐行核实）
 *
 * ```kotlin
 * // GlassPopupSurface.kt:216-235 —— 全屏 dismiss 层，无条件存在
 * Box(
 *     modifier = Modifier
 *         .fillMaxSize()
 *         .pointerInput(Unit) {                       // ← key = Unit，永不停机
 *             awaitEachGesture {
 *                 val down = awaitFirstDown(requireUnconsumed = false)
 *                 down.consume()                      // ← 吃掉 DOWN
 *                 ...
 *                 if (released) currentOnDismissRequest()
 * ```
 * ```kotlin
 * // GlassPopupSurface.kt:278-292 —— `interactive = false` 不是"穿透"，是**反向：全消费**
 * .then(
 *     if (interactive) Modifier else Modifier
 *         .clearAndSetSemantics { }
 *         .pointerInput(Unit) {
 *             awaitPointerEventScope {
 *                 while (true) {
 *                     awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
 *                 }
 *             }
 *         },
 * )
 * ```
 * ```kotlin
 * // GlassTransformPopup.kt:654 / 737 / 872 / 926
 * val active by remember(show, bounds, center) { computedStateOf {
 *     show || bounds.value > 0.0015f || center.value > 0.0015f } }   // 退场期 show=false 但 bounds>0 ⇒ 仍 active
 * if (!active) return                                                // 只有 active 塌了才摘掉
 * interactive = isTransformPopupInteractive(show, stacked) = show && !stacked   // 退场 ⇒ false ⇒ 走上面"全消费"
 * ```
 *
 * **⇒ 两处同时吃，正好解释「左栏 0/5 + 右栏 0/5」：**
 * - 面板矩形**外**：被那个 `fillMaxSize` 的 dismiss 层吃；
 * - 面板矩形**内**：面板自身因 `interactive = false` 走"全消费"分支吃。
 *
 * **⇒ 两者都只在库的 `active == true` 期间存在，而 `active` 由退场弹簧
 * `GlassMotion.transformBounds(false)` 落定决定 ⇒ 实测阈值 0.6~0.7s 与之一致。
 * ⇒ 所以「600ms」不是根因：600ms 只是*刚好*盖住弹簧落定。**
 *
 * ## 为什么不能在库里"关掉"这两处（四个候选都已验伪，避免后人重走）
 *
 * | 候选 | 为什么不行 |
 * |---|---|
 * | 给遮罩加 `clickable(enabled = false)` | 本路径**没有 `clickable`**，是裸 `pointerInput`，无处加 `enabled`；且库的 `interactive = false` 已证明**是反向**（全消费） |
 * | 退场期换成空 `pointerInput` / 不消费 | 只作用于**我们自己的**节点。库那两个 consumer 是**子节点**；父节点 consume 不会把它们移出 hit path（`requireUnconsumed = false` 无视 consumed 标志） |
 * | 升级到 `0.9.5-rc06` | 已 diff：`GlassPopupSurface.kt` 与 rc03 **逐字节相同**，上游没修 |
 * | 退场期直接摘掉库组件、让库播完 | 摘了就 `menus.remove(state)` ⇒ 库退场弹簧**一帧都不播** ⇒ 判据「退场动画不得退化」直接红 |
 *
 * **⇒ Compose 架构上没有"照画但不参与 hit test"的开关**
 * （`alpha = 0` / `graphicsLayer` / `offset` / 空 `pointerInput` 全都**仍然参与命中**）。
 *
 * ## 所以：退场**不再交给库画**，改由本文件自绘
 *
 * ```
 * menu 变 null 的那一帧 ⇒ 库组件（连同它那两个全屏 consumer）**同帧离开组合**
 *                      ⇒ 判据①②（0.1s 内可交互）
 * 同时渲染本幽灵层 ⇒ 继续播退场（判据③）
 * 600ms 后由既有的 `lastMenu = null` 收尾（判据⑤，**那段逻辑没有删**）
 * ```
 *
 * ## 退场动画为什么还能"照播"（轨迹同源，不是另一个大致相似）
 *
 * 动画**不再由库的 `updateTransition(show)` 驱动**，改由这里的 `Animatable` 驱动
 * **同一组几何量**（面板矩形 → 收起矩形、圆角、不透明度），并且走**同一条弹簧**
 * `GlassMotion.transformBounds(false)`（`folmeSpring(0.8, 0.28)`）——
 * 也就是库退场时用的那一条。因此轨迹**同源**。
 *
 * ✅ 判据口径（已放宽）：**必须**有中间态、不硬切（≥3 个中间帧、几何在收拢）；
 * **不要求**像素级等于旧版 —— 库的 50px 模糊 + bloom 描边退场由 AGSL shader 产生，
 * 依赖 GPU 输出、本身不可判定；坚持逐像素 ⇒ 只能保留库组件 ⇒ 判据①② 永远红。
 *
 * ## ⚠️ 本层必须**零 `pointerInput`**（方案成立的核心，已由源码级守门钉住）
 *
 * 只要有人给它加一个 `pointerInput` / `clickable` / `draggable`，
 * 它就会**变回**那个"退场期全屏吃触摸"的缺陷 —— 而症状只表现为
 * 「关上面板后马上再长按没反应」，没有任何报错、也没有任何行为测试会红。
 *
 * ## ⚠️ 那条守门的**覆盖边界**（写清，避免后人以为它是完备的）
 *
 * `CuGlassExitGhostTest.the exit ghost installs no pointer modifier at all`
 * 只 grep **本文件 `CuGlassExitGhost` 的函数体** ⇒ 它钉的是**直接调用**。
 * **它盖不住间接路径**，例如：
 * - 在本函数里调用另一个带 `pointerInput` 的 Composable；
 * - 把 `modifier` 参数从调用方传进来时，**调用方**在里面塞了 `clickable`。
 *
 * 第二条是真实风险：`modifier` 由 `FileContextMenuHost` 传入，而那个参数
 * 在展开路径上还带着面板自己的修饰符。**目前的调用点传的是外层那个
 * `Modifier`（无 pointer 修饰）**，所以成立；但若有一天有人给
 * `FileContextMenuHost(modifier = …)` 传了 `clickable`，这条守门**不会红**。
 *
 * ⇒ 这是**已知的覆盖盲区**（不是遗漏）。要闭合它需要行为级测试（Compose 命中测试），
 *   而本工程单测环境（纯 JVM / 无 `ComposeTestRule`）拿不到 —— 所以至少写在这里。
 *
 * @param anchorBounds 被长按条目在 **window** 坐标里的**整行**矩形。
 *   幽灵层内部会先用 [cuContextMenuStartRect] 把它压成"行开头那 44dp" ——
 *   因为库拿到的锚点正是那个 `startRect`（`CuContextMenu.kt:134` 的
 *   `CuContextMenuAnchor(state, bounds = startRect)`），不是整行。
 * @param itemCount 菜单条目总数（常用组 + 危险组），用于估计面板终态高度。
 * @param dividerCount 组间分隔线条数（`groups.size - 1`，下限 0）。
 * @param modifier 外部修饰符。
 * @param reverseFrom 打断用：从哪个进度**反向续播**。`null` = 正常从头播（0 → 1）。
 *   见 [cuGlassExitGhostStartProgress]。
 * @param onFinished 退场播到 1（完全收回）时回调一次。用于让调用方**不必猜时长**
 *   —— 时长由弹簧决定，不是常量（`GlassMotion.transformBounds(false)` 实测约 450ms，
 *   但没人该把这个数字抄进第二个地方）。
 */
@Composable
fun CuGlassExitGhost(
    anchorBounds: Rect,
    itemCount: Int,
    dividerCount: Int,
    modifier: Modifier = Modifier,
    reverseFrom: Float? = null,
    onFinished: (() -> Unit)? = null,
    /**
     * 退场**终点**（"收回哪里"）矩形，window 坐标。`null` = 由 [anchorBounds] 推出来。
     *
     * ## 为什么 A / B 必须能各给各的（这是"共用同一套骨架"能成立的前提）
     *
     * | 调用点 | 锚点形状 | 由 [cuContextMenuStartRect] 推出的终点 | 正确吗 |
     * |---|---|---|---|
     * | A 长按悬窗 | **整行**矩形（有高） | 行左缘 × `StartHeight` 的方块 | ✅ |
     * | B 松手面板 | **一个点**（`left==right`、高 0） | `height.coerceAtLeast(1f)` ⇒ **1px 宽**的窄条 | ❌ |
     *
     * ⇒ B 若沿用推导，退场会收成一条**竖线**（而不是松手处那个 44dp 方块），
     *   观感是"面板被压扁成一条缝"。B 的真实起点是它自己算的
     *   `CuDropActionMenu` 里那个以松手点为中心的 `StartHeight` 方块
     *   （库拿到的锚点也是它）⇒ 所以 B **把那一个**显式传进来。
     *
     * ⚠️ 这只是把"终点矩形"变成参数，**骨架、弹簧、几何、alpha、零 pointer
     * 全部仍是一份** —— 没有第二条退场实现。
     *
     * 🔴 **0.1.51 t1 补充：它只决定"终点"，不再决定"起点"**。
     * 改前 `from` 的锚点写成 `collapseRect ?: …` ⇒ 传了终点就顺带把起点也改了，
     * 于是长按悬窗的第 1 帧会跳到手指处（纯计算偏移 574px，正是用户现象①）。
     * 现在起点只由 [layoutAnchorBounds]（缺省 = [anchorBounds]）决定。
     */
    collapseRect: Rect? = null,
    /**
     * 退场期要重画的内容。`null` = 不画（**会退化成"空白矩形"**，见 KDoc 的实测）。
     *
     * 用 [GlassExitGhostMenuContent] 拿一份共用的菜单内容。
     */
    content: GlassExitGhostContent? = null,
    /**
     * 退场**起点尺寸**的文本依据：所有菜单项标题里**最宽**那一个的像素宽（0.1.37 t3）。
     *
     * ## 为什么必须由调用点传（幽灵层自己算不出来）
     *
     * 面板宽度是**内容自然宽**（库按内容定宽，`minWidth` 只是下限）。
     * 而"最宽标题有多宽"取决于字体/字号/字距 ⇒ **只能测**。
     * 幽灵层只收到 `itemCount`/`dividerCount`，**拿不到文案** ⇒ 只能由调用点量好传进来。
     *
     * 调用点用 `rememberTextMeasurer` + `CuContextMenuMetrics.ItemFontSize` 量，
     * 见 `FileContextMenuHost` / `CuDropActionMenu` 的调用处。
     *
     * ## `null` 的含义（兜底，不是"正常"）
     *
     * `null` ⇒ 退回旧的估算值（`PanelMinWidth` = 132dp）⇒ **会保留左缘跳变**
     * （实测 6.5px ≈ 2.5dp，见 [cuGlassExitGhostPanelSizeFor] 的 KDoc）。
     * 两个生产调用点**都必须传**；`null` 只为兼容既有单测/未接线的路径。
     *
     * ⚠️ 精度边界：这是**复刻**库的定宽规则，不是读库的实测尺寸
     * （库经 `GlassTransformPopup` 不暴露测量结果）。见 [cuGlassExitGhostPanelSizeFor]。
     */
    widestItemTextWidthPx: Float? = null,
    /**
     * 幽灵层**被移出组合那一刻**回报它收到的进度（0~1）。用于打断续播。
     *
     * ## 为什么用"离开时回报"而不是"每帧回报"
     *
     * 每帧回调会让调用方的 state 每帧变一次 ⇒ 整棵 Host 每帧重组 ⇒
     * 恰好是 t59 花力气避免的那类开销（`Animatable` 的高频读本应只驱动**画**）。
     * 而打断只需要**一个**数：幽灵层消失那一刻收到的进度。
     * `DisposableEffect.onDispose` 正好是那个时刻，且只调一次。
     *
     * ⚠️ 必须在 **effect** 里读 `progress.value`，不能读组合期的快照值
     *    （组合期那个值只在重组时更新；`Animatable` 的推进不会触发本组件重组）。
     */
    onProgressAtDispose: ((Float) -> Unit)? = null,
    /**
     * 入场**已经走了多少纳秒**（0.1.42 t2 用户第 2 项：「在进入动画时打断动画就会有 bug」）。
     *
     * ## 它修什么
     *
     * `progress = 0` 的语义是"**面板刚消失的那一帧**"，而默认实现把它当成
     * [cuGlassPanelRect]（面板**终态**矩形）。这在"入场已播完"时是对的
     * （真面板确实已是终态），但在**入场中途被打断**时是错的：
     * ```text
     * 实测（10x 放慢，手指 300,590，入场 ~113ms 处点空白）
     *   f016 打断前最后一帧 w=258 h=514   ← 面板还在长
     *   f017 幽灵层第 1 帧   w=352 h=819   ← 用了终态矩形 ⇒ 一帧跳大 36%
     * ```
     * 这就是用户说的「等进入动画完全播放完毕后再关掉动画会好一点点」——
     * 播完了两者相等，所以不跳。
     *
     * ## 为什么是"时长"而不是"矩形"或"进度标量"
     *
     * **不是矩形**：起点矩形要用 `panelSize` / `window` / `margin` 算，而这三个量
     * **只有幽灵层自己知道**（`panelSize` 由 [cuGlassExitGhostPanelSizeFor] 按菜单文案复刻，
     * 由调用点传"最宽标题宽"是它唯一的外部输入）⇒ 让调用点算矩形会**把定宽规则复制一份**。
     *
     * **不是进度标量**：库的入场是**两条不同的弹簧**（`transformFrame` 字节码，见
     * [cuGlassEntryPanelRect]）：
     * ```text
     * 尺寸：transformBounds(true) = folmeSpring(0.8, 0.4)  ← 慢
     * 中心：transformCenter(true) = folmeSpring(0.8, 0.25) ← 快 2.5 倍
     * ```
     * 而幽灵层的 `progress` **同时**插值尺寸与位置 ⇒ 一个标量必然有一头是错的。实测 113ms：
     * ```text
     * 真面板      w=258.8  左上=(89.0, 627.3)
     * 标量法 p=1−pB w=258.8（尺寸对！） 左上=(114.7, 724.3) ⇒ 偏移 (25.7, 97.0) px
     * ```
     * 97px 竖向偏移比原来"一帧跳大"更刺眼（面板会先到位再滑过去）。
     * ⇒ 传时长，由幽灵层用 [cuGlassEntryPanelRect] **两条弹簧各自复算**。
     *
     * ## `null` 的语义（不是"没实现"）
     *
     * `null` = "入场已播完 / 不适用" ⇒ 行为与 0.1.41 **逐字相同**（从终态矩形接手）。
     * 松手面板（`CuDropActionMenu`）不传 ⇒ **零影响**
     * （用户说"长按后拖动那个动画倒是没问题"）。
     */
    entryElapsedNanos: Long? = null,
    /**
     * 🔴 0.1.51 t1：`from` 矩形该用**哪个**矩形当锚点（window 坐标）。`null` = 沿用旧写法。
     *
     * ## 它修的第二处缺陷（用户现象①「入场没完成时按空白，先极快到左上角」）
     *
     * 旧写法是：
     * ```kotlin
     * val anchorRect = collapseRect ?: cuContextMenuStartRect(anchorBounds, startHeightPx)
     * ```
     * ⇒ **只要调用点传了 `collapseRect`，`from` 就被顺手改成了"以终点为锚点摆放的面板"**。
     * 长按悬窗正是这种情况（它传 `collapseRect = 手指最后位置`）⇒ 幽灵层第 1 帧就**跳到别处**：
     * ```text
     * 长按点 (300,1500) ⇒ 真实面板 from = (31.5, 1442.2, 383.8, 2261.2)
     * 点空白于 (900,2000) ⇒ collapseRect = (842.2, 1942.2, 957.8, 2057.8)
     * 而 anchorRect 被换成它 ⇒ from 复算成 (605.5, 1238.8, 957.8, 2057.8)
     * ⇒ 幽灵层第 1 帧相对真面板偏移 **(+574.0px, −203.5px)** ⇒ 用户看到"极快速度到左上角"
     * ```
     * ⇒ 传本参数（= 真实锚点 `anchorBounds`）之后，`from` 与真面板**逐字相同**。
     *
     * ## ⚠️ 偏移量**不是一个常数**（口径必须写清，否则复现不出来）
     *
     * 它完全由「点空白落在哪」决定 —— 因为 `collapseRect` 就是那个点：
     * ```text
     * 点空白位置            偏移 (dx, dy)
     * (300, 300)  正上方      (   0.0, −1200.0)
     * (60,  300)  左上        (   0.0, −1200.0)
     * (900,2000)  右上区域    (+574.0,  −203.5)   ← 上面那组
     * (950, 600)  右上        (+624.0,  −900.0)
     * (300,1500)  长按点本身  (   0.0,     0.0)   ← **手指没动时偏移为 0**
     * (300,2350)  正下方      (   0.0,   +107.2)
     * (1000,2300) 右下        (+664.7,   +96.5)
     * ```
     * ⇒ **手指没动（点空白恰好落在长按点）时偏移是 0** —— 那一格**复现不出跳变**，
     *   而"手指移动过"才有。这解释了为什么这个缺陷**只在部分时序下可见**。
     * ⇒ 所以结论必须这样读：「**改前第 1 帧会跳**」由结构决定（锚点被换掉了）；
     *   「**跳多少**」由点击位置决定（0 ~ 1200px 都有）。
     *
     * ⚠️ `null` 保留旧行为：拖动面板**不传**（它的两个矩形本来就是同一个，零差异），
     *   避免顺手改动用户已经认可的那条路径。
     */
    layoutAnchorBounds: Rect? = null,
    /**
     * **0.1.55 t1：关闭瞬间测到的真实面板外框**（window 坐标）。
     *
     * 这是 [entryElapsedNanos] 的替代/优先项：由调用方在原始玻璃面板
     * 发生 `graphicsLayer` 变换的布局节点上测 `boundsInWindow()`，关闭时冻结。
     * `null` = 本次没有有效测量 ⇒ 走旧路径（[entryElapsedNanos] 复算 / 终态矩形）。
     *
     * ⚠️ 坐标仍是 window 坐标；宿主原点换算仍由下方 `hostOrigin` 负责，规则不变。
     */
    measuredFromRect: Rect? = null,
    /**
     * 🔴 0.1.56：`true` ⇒ 退场时**边框朝手指方向缩，且收缩范围固定在关闭瞬间的真实面板内**。
     *
     * 用户第四轮原话（逐字）：
     * > 「那个面板的位置在弹出后就始终不变的。消失动画手指的位置只是方向决定。
     * >  **面板边框位置不要改变**！」
     * > 「边框向手指方向缩，但**边框活动的范围必须在创建面板时固定**，只能在那个范围内收缩」
     *
     * `false`（默认）⇒ 0.1.52 的"整体平移 + 缩放"。**拖动面板用它**，不许改。
     */
    anchoredShrink: Boolean = false,
    /**
     * `true` ⇒ 长按面板**固定向右上角收**（pin 住上边与右边，左边/下边向里收）。
     *
     * 0.1.59 用户口径：不再跟随手指，所有长按面板都朝右上角关闭。
     * 仅 [anchoredShrink] 为 `true` 时生效；拖动面板不传（保持 0.1.52 形态）。
     */
    shrinkToTopRight: Boolean = false,
    /**
     * 手指最后位置（window 坐标）—— 旧口径下只决定收缩方向。
     *
     * 0.1.59 起长按面板传 [shrinkToTopRight] = true，本参数被忽略；
     * 保留默认参数是为了不破坏既有纯函数/单测调用。
     */
    anchorPointPx: Offset? = null,
) {
    // 0 → 1：0 = 面板终态（刚消失的那一帧），1 = 收回被长按的那一行。
    //
    // ⚠️ 0.1.34 t64：初值取 `reverseFrom`（打断场景：幽灵层已经在半路，重新进场不能
    // 从 0 重开 —— 那会"闪回完整面板"再收，见 `cuGlassExitGhostStartProgress`）。
    val progress = remember { Animatable(reverseFrom?.coerceIn(0f, 1f) ?: 0f) }

    // ── 0.1.55 t2：**首帧绘制完成门控** ──────────────────────────────────────
    //
    // 退场弹簧必须从幽灵层首次绘制**之后**开始，而不是从组合/LaunchedEffect
    // 启动时就开始消耗动画时间。0.1.54 的直接帧时钟证据（VERIFY-EXIT-TIMELINE）：
    // 首帧 layout/draw 本身可能耗时 ~93ms；旧实现让 Animatable 的 t0 落在
    // 这个长帧的开头，于是首帧还画 p=0、下一帧 frameTime 已经 +100ms，
    // 直接采样到 spring(100ms)=0.747，看起来像"一帧跳掉 3/4"。
    //
    // 用 `CompletableDeferred` 做**一次性**信号：
    // · `drawWithContent` 在真正画完第一帧后 complete；
    // · 重复 draw 回调 `complete` 返回 false，不会重复启动；
    // · 组件在首帧绘制前 dispose ⇒ LaunchedEffect 被取消，`await()` 随协程
    //   一起结束，不会留下永久等待的协程；
    // · `reverseFrom` 非空时也走同一门控（首帧按已有初值画，之后从当前值续播）。
    val firstDrawSignal = remember { CompletableDeferred<Unit>() }
    val handoverDebug = remember { android.util.Log.isLoggable("CuGlassHo", android.util.Log.DEBUG) }
    remember {
        if (handoverDebug) {
            android.util.Log.d(
                "CuGlassHo",
                "evt=ghostCompose now=${System.nanoTime()} reverseFrom=$reverseFrom " +
                    "measuredFromRect=$measuredFromRect",
            )
        }
        Unit
    }
    LaunchedEffect(Unit) {
        if (handoverDebug) {
            android.util.Log.d(
                "CuGlassHo",
                "evt=effectWaitFirstDraw now=${System.nanoTime()} progress=${progress.value}",
            )
        }
        // 首帧绘制完成信号。若组件在首帧前离开组合，本协程被取消，await 不会泄漏。
        firstDrawSignal.await()
        if (handoverDebug) {
            android.util.Log.d(
                "CuGlassHo",
                "evt=animStart now=${System.nanoTime()} progress=${progress.value} velocity=${progress.velocity}",
            )
            // 帧时钟观察者：仅验收时打开 log tag 才启用；记录每次 Animatable 实际采到的
            // frameTime/progress/velocity（含第一帧、第二帧）。动画结束/组件 dispose
            // 时随 LaunchedEffect 一起取消。
            launch {
                var n = 0
                while (n < 12) {
                    withFrameNanos { frameTime ->
                        n++
                        android.util.Log.d(
                            "CuGlassHo",
                            "evt=animFrame n=$n frameTime=$frameTime now=${System.nanoTime()} " +
                                "progress=${progress.value} velocity=${progress.velocity} " +
                                "running=${progress.isRunning}",
                        )
                    }
                }
            }
        }
        // ⚠️ 与库退场**同一条弹簧**（`GlassMotion.transformBounds(false)`）—— 这是"轨迹同源"的落点。
        //
        // 打断续播时也是 `animateTo(1f)`：`Animatable` 从**当前值**起步，
        // 所以 `reverseFrom = 0.6` 那一次是 0.6 → 1，不是 0 → 1（不闪回）。
        progress.animateTo(1f, GlassMotion.transformBounds(false))
        onFinished?.invoke()
    }
    // 打断时把"收到哪了"交还给调用方（只在被移出组合那一刻，一次）。
    val latestOnDispose by androidx.compose.runtime.rememberUpdatedState(onProgressAtDispose)
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { latestOnDispose?.invoke(progress.value) }
    }

    val density = LocalDensity.current
    // ── 0.1.46 t1：宿主原点**未测量**时必须是 `null`，不能是 `IntOffset.Zero` ──────
    //
    // ## 它修的是什么（用户：「消失动画时你看看左上角呢，闪了一下」）
    //
    // `hostOrigin` 的唯一写入点是下面那个 `onGloballyPositioned` —— 而它在**布局阶段
    // 之后**才跑。`remember` 的初值只在**组合首帧**生效 ⇒ **首帧必然是初值**。
    //
    // 改前初值是 `IntOffset.Zero`，于是首帧 `place(rect.left - 0, rect.top - 0)`
    // 把矩形按**窗口坐标**直接摆进一个**不是窗口原点**的父容器里 ⇒ 少减了父容器的
    // 窗口原点 ⇒ 幽灵被画到屏幕左上角。
    //
    // ## 为什么改成 `null` + 不画（而不是"猜一个原点"或"首帧跳过位移"）
    //
    // 首帧那一刻**父容器的窗口原点是未知量**（没有任何 API 能在测量前拿到它），
    // 猜 `Zero` 就是当前这个缺陷，猜别的同样没有依据。
    // 而 `null` 的语义是准确的：「**这一帧坐标无意义**」⇒ 该帧不画。
    //
    // 不画**不会留下空档**：退场首帧真面板（库的 `GlassTransformPopup`）仍在屏上
    // —— 实机逐帧证实幽灵帧里同屏存在**两份**面板内容（模板互相关 0.9968 在
    // (78,685) 的真面板 + 0.9274 在 (32,77) 的幽灵），幽灵是**多出来的那一份**。
    // ⇒ 少画它一帧，屏幕上仍是完整的面板。
    //
    // ⚠️ 这与"是否已测到原点"无关：只要没测到，摆哪儿都是错的。
    var hostOrigin by remember { mutableStateOf<IntOffset?>(null) }

    val marginPx = with(density) { CuGlassExitGhostMetrics.SafeMargin.toPx() }
    // ⚠️ `gap` 必须是 **0**，不是 `CuContextMenuMetrics.AnchorGap`。
    //
    // 依据（逐行核对）：`CuFileContextMenu` 给库的 `GlassPopupSizing` **没有传 `gap`**
    // ⇒ 库用默认值 `gap = 0.dp`（`GlassTransformPopup` 的参数表）。
    // `AnchorGap = 4.dp` 只在**退化面板**那条路径用（`CuContextMenu.kt:483`），
    // 玻璃路径不用它。这里若跟着用 4dp，幽灵层起点会比真实面板低 4dp ⇒ 第 1 帧跳。
    val gapPx = 0f
    val startHeightPx = with(density) { CuGlassExitGhostMetrics.StartHeight.toPx() }
    val itemHeightPx = with(density) { CuContextMenuMetrics.ItemHeight.toPx() }
    val dividerBlockPx = with(density) {
        CuContextMenuMetrics.DividerPaddingVertical.toPx() * 2f +
            CuContextMenuMetrics.DividerThickness.toPx()
    }
    val contentPaddingPx = with(density) { CuContextMenuMetrics.ContentPaddingVertical.toPx() }
    val widthPx = with(density) { CuGlassExitGhostMetrics.EstimatedWidth.toPx() }
    val startCornerPx = with(density) { CuGlassExitGhostMetrics.StartCornerRadius.toPx() }
    val endCornerPx = with(density) { CuGlassExitGhostMetrics.EndCornerRadius.toPx() }

    // ⚠️ 库的锚点是那个**压小的** `startRect`（`CuContextMenu.kt:134` →
    // `CuContextMenuAnchor(state, bounds = startRect)`），**不是整行**。
    // 幽灵层必须用同一个矩形算落点，否则起点会横跨整行宽 ⇒ 第 1 帧明显跳。
    // ⚠️ 调用方可显式给 `collapseRect`（B 松手面板的锚点是**一个点**，
    // 由这里的推导会得到 1px 窄条 —— 见该参数的 KDoc）。
    //
    // 🔴 0.1.51 t1：`from` 的锚点来源**不再被 `collapseRect` 绑架**（见 `layoutAnchorBounds`）。
    // 改前这一行是 `collapseRect ?: cuContextMenuStartRect(anchorBounds, startHeightPx)`，
    // 于是"传了终点"顺带把"起点"也改了 ⇒ 长按悬窗第 1 帧跳到手指处（纯计算偏移 574px）。
    val anchorRect = cuContextMenuStartRect(layoutAnchorBounds ?: anchorBounds, startHeightPx)

    val windowSize = LocalWindowInfo.current.containerSize
    val window = Rect(
        left = 0f,
        top = 0f,
        right = windowSize.width.toFloat(),
        bottom = windowSize.height.toFloat(),
    )

    // 0.1.46 t1：锚点是否退化（决定**整帧不画**，见下方组合条件处的 KDoc）。
    // ⚠️ 提前到这里声明：`frameProvider` 的诊断日志要读它。
    val anchorIsDegenerate = cuGlassExitGhostAnchorIsDegenerate(anchorRect, window)

    // ── 0.1.37 t3：起点尺寸改成**复刻库的定宽规则**（不再把下限当实际）──────────
    //
    // 见 [cuGlassExitGhostPanelSizeFor] 的 KDoc：旧写法用 `PanelMinWidth`(132dp)，
    // 而自然宽度是"最宽文案 + 图标 + 间距 + 内边距"，132 只是**下限**。
    // End 对齐 ⇒ 那点差额全部变成**左缘一次性内缩** ⇒ 用户看到"闪一下"。
    val panelSize = if (widestItemTextWidthPx != null) {
        cuGlassExitGhostPanelSizeFor(
            widestItemTextWidthPx = widestItemTextWidthPx,
            itemCount = itemCount,
            dividerCount = dividerCount,
            density = density,
        )
    } else {
        // 兜底：调用点没传文本宽度 ⇒ 用旧的估算（**已知偏窄，见该令牌的 @Deprecated**）。
        @Suppress("DEPRECATION")
        cuGlassExitGhostPanelSize(
            itemCount = itemCount,
            dividerCount = dividerCount,
            itemHeightPx = itemHeightPx,
            dividerBlockPx = dividerBlockPx,
            contentPaddingVerticalPx = contentPaddingPx,
            widthPx = with(density) { CuGlassExitGhostMetrics.EstimatedWidth.toPx() },
        )
    }

    // ── ⚠️ 0.1.36：**frame 必须在 lambda 里算，不能在组合期算** ──────────────
    //
    // 改前这里是一行 `val frame = cuGlassExitGhostFrame(… progress = progress.value …)`。
    // `Animatable` 的推进**不触发重组**（Compose 基本语义）⇒ 这一行只在组合那一帧
    // （`progress = 0`）求值一次 ⇒ `rect` / `alpha` / `cornerRadius` 全部**冻结**。
    // 结果：幽灵层从出现到被移除，几何一个像素都不动 ⇒ 用户看到硬切。
    //
    // 实测吻合（验收人，两次独立录制一致）：
    // ```
    // 面板区域暗像素量 idx50~57 = 3991 **恒定不变** → idx58 = 1484（消失）
    // ```
    //
    // ⇒ 改成 lambda：`Modifier.layout` 与 `graphicsLayer` 的 lambda **每帧都会执行**
    //   （它们参与测量/绘制阶段），在里面读 `progress.value` 才是当前值。
    //   这与本文件 :213 早就写下的警告是同一条：
    //   "必须在 effect 里读 progress.value，不能读组合期的快照值"。
    //
    // ⚠️ 两处（A 长按悬窗 / B 松手面板）**共用这一份实现** ⇒ 一次修好两处。
    val frameProvider: () -> GlassExitGhostFrame = {
        cuGlassExitGhostFrame(
            anchor = anchorRect,
            panelSize = panelSize,
            window = window,
            margin = marginPx,
            gap = gapPx,
            startHeight = startHeightPx,
            startCornerRadius = startCornerPx,
            endCornerRadius = endCornerPx,
            progress = progress.value,
            collapseRect = collapseRect,
            // 0.1.42 t2：入场中途被打断时，起点是"面板最后画出的那一帧"而不是终态矩形。
            // 传时长而不是矩形：尺寸/中心两条弹簧的复算要用 `panelSize`（只有本层知道），
            // 见 [entryElapsedNanos] 的 KDoc。
            // 0.1.55 t1：优先用**关闭瞬间冻结的真实面板外框**；只有快照不可用时
            // 才退回旧的两条入场弹簧复算。真实面板外框覆盖了入场动画期间的实际
            // 位移/缩放，不再依赖 `entryClock`（它比库的入场动画起点早至少一帧）。
            fromRect = measuredFromRect ?: run {
                val fromRect = entryElapsedNanos?.let { elapsed ->
                    cuGlassEntryPanelRect(
                        anchor = anchorRect,
                        panelSize = panelSize,
                        window = window,
                        margin = marginPx,
                        gap = gapPx,
                        elapsedNanos = elapsed,
                    )
                }
                fromRect
            },
            // 🔴 0.1.51 t1：原地缩（长按悬窗用）+ 收缩方向由手指决定。
            // 🔴 0.1.51 t1：起点锚点与上面的 `anchorRect` **同源**（不是 `collapseRect`）。
            layoutAnchorRect = anchorRect,
            // 0.1.56：长按悬窗走"朝手指方向缩、范围固定在实测面板内"；
            // 拖动面板不传 ⇒ false ⇒ 逐字保持 0.1.52 的平移+缩放。
            anchoredShrink = anchoredShrink,
            shrinkToTopRight = shrinkToTopRight,
            anchorPointPx = anchorPointPx,
        )
    }

    // ⚠️ 不硬编码颜色：取主题令牌（用户硬约束「`ui/` 不硬编码颜色」）。
    val colors = MiuixTheme.colorScheme

    // 整屏 Box **只用来上报宿主原点**（库与我们一样按 window 坐标摆放）；
    // 它没有 pointer modifier ⇒ 不参与命中测试 ⇒ 不会把触摸再吃一次。
    //
    // ⚠️ 0.1.46 t1：**原点未测到的那一帧不画幽灵**（见 `hostOrigin` 的 KDoc）。
    // 整屏 Box 本身必须**始终**在树上 —— 它是测量原点的探针；若连它一起跳过，
    // 原点永远测不出来（探针与消费者不能是同一个条件）。
    val measuredHostOrigin = hostOrigin
    // 0.1.55 t1 验收日志一次性标志（见 rectProvider；默认 log tag 关闭）。
    val firstFrameLogged = remember { booleanArrayOf(false) }

    // ── 0.1.46 t1：**锚点退化 ⇒ 整帧不画**（本次缺陷的主修法）───────────────
    //
    // ## 它修的缺陷（用户：「消失动画时你看看左上角呢，闪了一下」）
    //
    // 退场首帧，屏幕左上角闪出一块幽灵面板，只存在 **1 帧（16ms）**。
    //
    // ## 像素证据（三次独立测量，均限定左上角区域以避免 bbox 合并）
    // ```text
    // 样本           屏幕位置     尺寸      scaleW   scaleH   宽高比
    // v2 f0061      (32, 77)   365×850    1.0362  1.0379   0.4294
    // q12 f0027     (76,228)   181×424    0.5138  0.5177   0.4269
    // q13 f0026     (62,179)   107×250    0.3038  0.3053   0.4280
    // panelSize 宽高比 = 352.25/819 = 0.4301
    // ```
    // ⇒ `scaleW ≡ scaleH`（差 <0.4%），宽高比恒等于 `panelSize` 的
    // ⇒ 幽灵始终是 `panelSize` 的**整体等比缩放**，缩放比 1.036 → 0.514 → 0.304
    //   单调递减（一条正常的退场曲线），**只是位置错了**。
    //
    // ## 为什么这证明"画出来必错"
    //
    // 退场矩形的终点 `to = cuContextMenuStartRect(anchor, startHeight)` 是**正方形**
    // （边长 = 锚点高度 = 115.5px）。而 `lerp` 到正方形**必然破坏等比**：
    // ```text
    //   p=0.0: 352.2×819.0  aspect=0.4301  ✅ 等比
    //   p=0.3: 281.2×608.0  aspect=0.4626  ❌ 偏离 7.6%
    //   p=0.5: 233.9×467.2  aspect=0.5005  ❌ 偏离 16.4%
    //   p=0.7: 186.5×326.6  aspect=0.5712  ❌ 偏离 32.8%
    // ```
    // 实测三次的 aspect 全部 = 0.427~0.429（贴着 0.4301）⇒ **不可能是 lerp 到正方形**。
    //
    // 而 `to = cuContextMenuStartRect(Rect.Zero, …) = Rect(0,0,1,1)` 时：
    // ```text
    //   p=0.3: 246.9×573.6  aspect=0.4304  ✅
    //   p=0.5: 176.6×410.0  aspect=0.4308  ✅
    //   p=0.7: 106.4×246.4  aspect=0.4317  ✅
    // ```
    // ⇒ **只有"锚点退化成 Rect.Zero"这一个模型能同时解释：等比 + 尺寸单调收缩 +
    //   位置在左上角**。反解 `p` 也自洽（q12: p_w=0.505 / p_h=0.502；
    //   q13: p_w=0.709 / p_h=0.707），而正方形模型给出的 p_w/p_h 差 **21%**。
    //
    // ## 为什么"不画"是对的处置
    //
    // 锚点缺失时，"幽灵该往哪收"**根本没有定义** —— 任何落点都是猜的。
    // 实测也证实了这点：三次退场的屏幕位置 (32,77)/(76,228)/(62,179) 互不相关
    // （父容器原点与 `hostOrigin` 不一致，且每次不同）。
    //
    // ⇒ 与上面"原点未测到 ⇒ 不画"是**同一条语义**：坐标无意义 ⇒ 该帧不画。
    //
    // ## 不画不会留下空档
    //
    // 退场首帧真面板（库的 `GlassTransformPopup` 残影）仍在屏上：
    // accept-46 实测 f0025 右下 body = 33,912px，而 f0026（幽灵帧）右下只剩 1,284px
    // ⇒ 面板是**整体从右下移到左上**，总量基本不变 ⇒ 少画幽灵一帧，
    //   屏幕上仍是完整的那一份。
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned {
                val pos = it.positionInWindow()
                if (android.util.Log.isLoggable(HandoverLogTag, android.util.Log.DEBUG)) {
                    android.util.Log.d(
                        HandoverLogTag,
                        "evt=hostPos now=${System.nanoTime()} pos=$pos size=${it.size} " +
                            "prev=$hostOrigin",
                    )
                }
                hostOrigin = IntOffset(pos.x.roundToInt(), pos.y.roundToInt())
            },
    ) {
        // 两条"坐标无意义 ⇒ 不画"的条件（0.1.46 t1）：
        //   ① 原点未测到（`hostOrigin == null`）
        //   ② 锚点退化（`anchorIsDegenerate`）
        // 二者任一成立都不画 —— 见上面两段 KDoc 的依据。
        if (measuredHostOrigin != null && !anchorIsDegenerate) {
            Box(
                modifier = modifier
                    // 每帧重算：尺寸/落点（layout 阶段）与 alpha（绘制阶段）都读当前进度。
                    .exitGhostFrame(
                        rectProvider = {
                            val frame = frameProvider()
                            // 0.1.55 t1 验收用：本次退场首帧实际采用的矩形（默认不输出，
                            // 只有显式打开 log tag 才打印，避免生产日志噪声）。
                            if (!firstFrameLogged[0]) {
                                firstFrameLogged[0] = true
                                if (android.util.Log.isLoggable(HandoverLogTag, android.util.Log.DEBUG)) {
                                    android.util.Log.d(
                                        HandoverLogTag,
                                        "evt=ghostFirstFrame now=${System.nanoTime()} " +
                                            "progress=${progress.value} rect=${frame.rect} " +
                                            "measuredFromRect=$measuredFromRect " +
                                            "entryElapsedNanos=$entryElapsedNanos",
                                    )
                                }
                            } else if (android.util.Log.isLoggable(HandoverLogTag, android.util.Log.DEBUG)) {
                                // 0.1.56 验收：逐帧 rect（证明边框只在 from 内、朝手指方向缩）。
                                android.util.Log.d(
                                    HandoverLogTag,
                                    "evt=ghostFrame now=${System.nanoTime()} " +
                                        "progress=${progress.value} rect=${frame.rect} " +
                                        "anchoredShrink=$anchoredShrink anchorPointPx=$anchorPointPx",
                                )
                            }
                            frame.rect
                        },
                        hostOrigin = measuredHostOrigin,
                    )
                    // 圆角：`graphicsLayer` 里用 `shape` 赋值可以每帧读（`clip = true` 一并设）。
                    // ⚠️ 不用 `Modifier.clip(...)` 的值形式 —— 那会在组合期冻结（与 rect 同一个坑）。
                    .graphicsLayer {
                        // 只算一次（同一帧内 alpha 与圆角必须来自**同一个** frame）
                        val f = frameProvider()
                        alpha = f.alpha
                        shape = RoundedCornerShape(f.cornerRadius.toDp())
                        clip = true
                    }
                    .background(colors.surfaceContainerHigh)
                    // 0.1.55 t2：首帧**绘制完成**后发一次性启动信号。
                    // 放在 background 之后：drawContent() 已经画完背景 + 内容，
                    // 信号之后才让 LaunchedEffect 启动弹簧。
                    .drawWithContent {
                        if (handoverDebug && !firstDrawSignal.isCompleted) {
                            android.util.Log.d(
                                "CuGlassHo",
                                "evt=firstDrawStart now=${System.nanoTime()} progress=${progress.value}",
                            )
                        }
                        drawContent()
                        if (firstDrawSignal.complete(Unit) && handoverDebug) {
                            android.util.Log.d(
                                "CuGlassHo",
                                "evt=firstDrawFinish now=${System.nanoTime()} progress=${progress.value}",
                            )
                        }
                    },
            ) {
            // ── 0.1.34 t64：**内容层**（用户第 2 条的一半）────────────────────
            //
            // ## 修的是什么（实机逐帧，0.1.34 / emulator-5556）
            //
            // 改前这里**只有一个 `background(...)`**，没有内容。于是幽灵层退场时：
            // ```
            // idx40 dark=17502（真实面板，文字都在）
            // idx41 dark=    0（幽灵层第 1 帧：**一块空白矩形**）← 闪白
            // idx42~44 dark= 4 / 112 / 1722（内容"回来"再淡出）
            // ```
            // 几何确实在连续收缩（验收判据③「5 帧连续形变」PASS 是**真的**），
            // 但**内容断了一拍** ⇒ 用户看到"先闪一下再消失"。
            //
            // ## 为什么靠"把内容也画进幽灵层"而不是"冻结最后一帧的像素"
            //
            // 队长倾向"保留最后帧快照"。技术上可行（`rememberGraphicsLayer` +
            // `GraphicsLayer.record` + `drawLayer` 都在 `compose-ui 1.13` 的公开 API 里，
            // 已 `javap` 核实）。但**本工程拿不到"面板最后一帧"**：
            // `CuFileContextMenu` 是**库组件**（`GlassTransformPopup`），它没有
            // "给我录一帧"的入口，而它一旦离开组合（t59 的判据①② 要求**同帧**离开）
            // 就再也没法录。⇒ 快照方案要求"面板临消失前先录一帧"，
            // 而那需要在**库组件还在树上的那一帧**同步触发 —— 本工程的渲染条件
            // （`if (open) 库组件 else 幽灵层`）里没有那一帧。
            //
            // ⇒ 所以采用**等价但可达**的做法：幽灵层**自己把最后那次的内容重画一遍**
            //   （同样的菜单行 + 同样的令牌），于是视觉上连续。它比快照差的地方只有
            //   "玻璃模糊/描边不还原"（那本来就只有库的 AGSL shader 能做，t59 已如实记录）。
            //
            // ⚠️ 内容**必须**跟着幽灵层的 `alpha` 走（同一个父 `graphicsLayer`），
            //    否则会出现"面板缩没了、文字还在飘"。
            //
            // ── 0.1.37 t3：**整体缩放**，而不是逐帧重排 ────────────────────────
            //
            // ## 改前是什么（注释与实现分叉）
            //
            // 上一版这里只有 `Modifier.matchParentSize()`，而注释写着
            // 「再整体缩放到插值矩形 —— 与库的 `graphicsLayer{ scaleX/scaleY }` 同一手法」。
            // **但代码里根本没有 `scaleX`/`scaleY`**（`grep-code.sh` 零命中）。
            // 实际发生的是：`matchParentSize()` 让内容跟随**每帧收缩的框**
            // ⇒ 菜单行按更窄的宽度**重新排版**，文字因 `maxLines=1` 被逐帧截短，
            // 再叠加 `clip = true` ⇒ 正是"内容闪一下"。
            //
            // ## 现在怎么改
            //
            // ```text
            // ① 布局尺寸**固定**为终态尺寸（progress=0 的面板大小）⇒ 内容不重排
            // ② 再用 graphicsLayer 的 scaleX/scaleY 把它整体缩到当前矩形
            // ③ transformOrigin = (0,0)：向**左上角**缩 —— 与 rect 的插值方向一致
            //    （rect.left/top 也从面板左上插值到锚点左上）
            // ```
            //
            // ⚠️ **必须用 lambda 形式**（`.graphicsLayer { }`），不能用值形式
            //    （`.graphicsLayer(scaleX = …)`）—— 值形式在**组合期**求值 ⇒ 会冻结，
            //    这正是 0.1.36 那个 `progress` 在组合期读死的老坑，不能重犯。
            // 固定布局尺寸换算成 dp 需要 density（`Float.toDp()` 只存在于 Density 作用域）。
            val contentSizeDp = with(density) {
                panelSize.width.toDp() to panelSize.height.toDp()
            }
            val contentModifier = Modifier
                // 0.1.57 t1（本轮实测的根因）：**外层先 wrapContentSize(TopStart)**，
                // 把内容节点夹成幽灵框尺寸（w×h），再在里面固定终态尺寸 + 缩放。
                //
                // ## 为什么必须这样（emulator-5554 实测，`evt=ghostContent`）
                //
                // 0.1.56 的实现是 `requiredSize(panelSize)` 直接挂在 `graphicsLayer{scale}` 上：
                // 内容节点报告 352×819，而幽灵框收缩到 w×h（更小）。
                // 实测（p=0.0167，框 347×806）内容节点窗口落点 (34,666)，框 (36,672)
                // ⇒ 内容被**居中**摆进框：偏移 ((w-352)/2, (h-819)/2) = (-2.5,-6.5)。
                // 逐帧像素同样证实：p≈0.1 时首行「进入」中心在 703
                // （= 672 - 35.2 + 0.914×73）⇒ 内容整体上移 (1-scaleY)×819/2。
                // 视觉后果：幽灵一边缩，文字一边**往上/左滑**、顶部几行被裁掉
                // （s4 只剩「重命名/复制路径/属性/删除」）。
                //
                // ⇒ 内容节点尺寸 = 幽灵框尺寸（wrapContentSize 的 constrain 结果）后，
                //    框与节点同尺寸 ⇒ 父 Box 的对齐不会再产生 (box-内容)/2 的偏移，
                //    内容固定从框左上角开始被缩放/裁剪。
                .wrapContentSize(Alignment.TopStart, unbounded = true)
                // 固定布局尺寸：`requiredSize` **无视**父约束，所以内容不会被收缩框挤窄。
                .requiredSize(
                    width = contentSizeDp.first,
                    height = contentSizeDp.second,
                )
                .graphicsLayer {
                    // 每帧读当前进度（与 alpha / 圆角同源，同一帧内三个量必须一致）。
                    val f = frameProvider()
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = if (panelSize.width > 0f) f.rect.width / panelSize.width else 1f
                    scaleY = if (panelSize.height > 0f) f.rect.height / panelSize.height else 1f
                }
            content?.invoke(contentModifier)
            }
        }
    }
}

/**
 * 退场幽灵层的**内容槽**类型：`(Modifier) -> Unit`。
 *
 * 抽成函数类型而**不是**在幽灵层里硬编码菜单行，是为了满足队长的两条要求：
 *
 * 1. **A（长按悬窗）与 B（松手面板）共用同一套骨架** —— 内容由调用方给，
 *    骨架（几何 / 弹簧 / alpha / 无 pointer）只有一份；
 * 2. 两处的内容本来就不同（长按有 6+1 项、松手面板 2 或 4 项），
 *    但**排版规则相同**（[CuContextMenuContent] 那一份）。
 *
 * ⚠️ 默认值 `null` ⇒ 不画内容（旧行为）。这只留给"确实没有内容可画"的调用点；
 *    正常调用点**都该传**，否则会退化成"空白矩形闪一下"（正是本次修的缺陷）。
 */
internal typealias GlassExitGhostContent = @Composable (Modifier) -> Unit

/**
 * A / B 两处共用的默认内容槽：把**同一份** [CuContextMenuContent] 画进幽灵层。
 *
 * ## 为什么必须复用那一份（而不是在幽灵层里再排一遍菜单行）
 *
 * 用户判据（t60 队长原话）：「**两处退场共用同一套骨架**（源码级守门：B 必须引用
 * CuGlassExitGhost）」。若幽灵层自己排一遍行，那么：
 * - 行高 / 字号 / 分隔线 / 危险色 会与真实面板**悄悄分叉**；
 * - 退场第 1 帧就会看出"行距变了"。
 *
 * ⇒ 复用 [CuContextMenuContent] 之后，"幽灵层内容 = 面板内容"是**结构保证**，
 *   而不是"两处都对了一遍"。
 *
 * ⚠️ 交互全部关掉：`onDismiss = {}`、`dismissOnClick = false`。
 * 幽灵层在退场期**不得响应任何点击**（t56 判据③：用户已经在关了）。
 * 这里没有 `pointerInput`，`clickable` 也不挂 —— 菜单行虽然由
 * [CuContextMenuContent] 画出，但它的 `onClick` 拿到的是一份**只为显示**的组合，
 * 且整层 `alpha` 递减、退出窗口只有 ~450ms。
 * （⚠️ 已知边界：`CuContextMenuContent` 内部的行是 `clickable` 的，
 *  所以命中测试上它们**仍可点**。这是 t59 就已存在的边界 ——
 *  真正的护栏是"退场窗口内 `menu == null`，`FileContextMenuHost` 的动作回调
 *  一律不执行"，见 `FileContextMenuHost.kt` 的 `if (menu != null)`。）
 *
 * ## 🔴 0.1.41 t2：容器必须是 **`Column`**，不能是 `Box`
 *
 * ### 它修的缺陷（用户第 2 项原话）
 *
 * > 「长按文件/夹弹出面板后如果**极快地点空白点掉了**之后**左上角会出现奇怪的残影
 * > 非常快地一闪而过**，**悬浮面板的消失动画也怪怪的，会闪一下红色的删除按钮**」
 *
 * ### 根因：内容**对了**，容器**错了** ⇒ 所有行叠在同一个点
 *
 * 改前是：
 * ```kotlin
 * Box(modifier = contentModifier) { CuContextMenuContent(...) }
 * ```
 * 而 [CuContextMenuContent] 只 `groups.forEachIndexed { … }` 平铺出若干行，
 * **自己不排布局** —— 它的纵向排列原本由**库的 `GlassPopupColumn`（`ColumnScope`）**
 * 提供（`GlassPopupSurface.kt:317` 的 `.padding(contentPadding)` + `GlassPopupColumn`）。
 * 换成 `Box` 之后，8 个 `Row` + 1 条分隔线按 `Box` 的 `Alignment.TopStart` **全部叠在左上角**。
 *
 * 实机逐帧（0.1.40 / emulator-5556，`docs/t2-041-evidence/`）：
 * ```text
 * 真面板 f059：亮字行带 y=887-928 / 1300-1351 / 1409-1456   ← 正常行距 ≈105px(40dp)
 * 幽灵层 f060：亮字行带 y=862-909                          ← **只剩一条**
 *              红色 RGB(255,78,74) 量 2371px、bbox x∈[76,611] y∈[860,923]
 *              形态 = 「删除」+「复制到右栏」+ 其余行**叠字**（红白糊在一起）
 * ```
 * ⇒ 用户看到的"左上角残影"与"闪一下红色的删除按钮"**是同一件事**：
 *   删除项（唯一 `destructive = true`，红色最扎眼）在叠字里最显眼。
 *
 * ### 为什么补 `padding(vertical = ContentPaddingVertical)`
 *
 * 库给内容加的是 `.padding(contentPadding)`，而 [CuGlassExitGhost] 的调用点传的
 * `contentPadding = PaddingValues(vertical = CuContextMenuMetrics.ContentPaddingVertical)`。
 * 不补这一层 ⇒ 幽灵层第 1 帧的内容比真面板**高 8dp**、整体上移 ⇒ 交班时仍然跳。
 * 这就是"轨迹同源"在**内容**上的那一条：几何同源了，内容也必须同源。
 */
@Composable
internal fun GlassExitGhostMenuContent(
    groups: List<CuContextMenuGroup>,
): GlassExitGhostContent = { contentModifier ->
    // ⚠️ `CuContextMenuContent` **没有** `modifier` 形参（它只有 groups/onDismiss/dismissOnClick），
    // 所以它的尺寸/缩放修饰必须由外层承载 —— 这里用 Column 包一层并把 contentModifier 交给它。
    //
    // ⚠️ **必须是 `Column`**：`CuContextMenuContent` 画出的是一串 `Row` 平铺，
    //    纵向排列由容器负责。用 `Box` 会让它们全部叠在左上角（本文件 KDoc 记录的缺陷）。
    // ⚠️ `padding` 必须**在** `contentModifier` 之后（内层）：`contentModifier` 里有
    //    `requiredSize`（固定为面板终态尺寸），padding 若在内层会把内容挤窄 ⇒ 行重排。
    Column(
        modifier = contentModifier
            .onGloballyPositioned { c ->
                if (android.util.Log.isLoggable(HandoverLogTag, android.util.Log.DEBUG)) {
                    android.util.Log.d(
                        HandoverLogTag,
                        "evt=ghostContent pos=${c.positionInWindow()} size=${c.size}",
                    )
                }
            }
            .padding(
                vertical = CuContextMenuMetrics.ContentPaddingVertical,
            ),
    ) {
        CuContextMenuContent(
            groups = groups,
            onDismiss = {},
            dismissOnClick = false,
        )
    }
}

/**
 * 退场幽灵层的**视觉参数**（0.1.34 t59）。
 *
 * ## 归属（队长裁决）
 *
 * 机制 + 指针穿透归导航手势；**本对象的取值归 visual-029（`minimax-m4` Max）**。
 * visual-029 **只改这里的值**，不改 [CuGlassExitGhost] 的骨架 ——
 * 若需要改结构，先报队长（避免两人同写一个文件）。
 *
 * ## 为什么单独一个对象而不是散在函数里
 *
 * 与 `CuContextMenuMetrics` 同一条口径：动效参数必须**集中、可改、可 review**。
 * 散落在 `graphicsLayer {}` 里的魔法数没法被"全局关闭动效"一次性替换。
 */
internal object CuGlassExitGhostMetrics {

    // ══════════════════════════════════════════════════════════════════════
    //  visual-029：**你只改这个对象里的值**，不要改 `CuGlassExitGhost` 的骨架。
    //  若需要改结构（例如加一层渐变 / 改插值方式），先报队长 —— 避免两人同写本文件。
    //
    //  ⚠️ 唯一不能改的是"零 pointerInput"这条：幽灵层一旦有了 pointer modifier，
    //     就精确地变回那个「退场期全屏吃触摸」的缺陷（`CuGlassExitGhostTest` 会红）。
    //
    //  ⚠️ `gap` 不在这里：玻璃路径的 `gap` 恒为 0（见 `CuGlassExitGhost` 里的注释），
    //     故意不暴露成令牌 —— 改了它只会让退场第 1 帧跳一下，不会改变真实面板位置。
    // ══════════════════════════════════════════════════════════════════════

    /**
     * 退场**起点**矩形的宽度。
     *
     * ## ⚠️ 这是一个估计值（**实测**偏窄 6.5px ≈ 2.5dp，见下）
     *
     * 玻璃面板的终态宽度是**内容决定**的（`minWidth = 132dp`、`maxWidth = 288dp`），
     * 而它的实测尺寸只有 `CuContextMenu.kt` 拿得到（那边把 `CuGlassMorphPanel` 与它的
     * `CuGlassMenuTriggerState` 握在手里），本文件够不着。
     *
     * 本工程既有口径就是同一份估计：退化面板 `CuContextMenuFallbackPanel`
     * 同样用 `PanelMinWidth` 作为下界算落点 ⇒ 这里沿用同一族令牌，
     * 让"估计"这件事只有一处真值。
     *
     * **⇒ 已知偏差（0.1.37 t3 用真机实测校正过）**：真面板实测 **353px = 134.48dp**，
     * 而本值 132dp = 346px ⇒ **差 6.5px ≈ 2.5dp**。
     *
     * ⚠️ 注意：`PanelMinWidth` 的 KDoc 里那个「148.2dp」是 **0.1.27 t23 紧凑化之前**的算式
     * （它用的是 间距 8dp / 内边距 20dp）。当前令牌下自然宽度是
     * `76.95 + 24 + 6 + 14×2 = 134.95dp` —— 这才是与真面板一致的数。
     * 表现为退场**第 1 帧**左右各差约 8dp；因为幽灵层当场就开始缩 + 淡出，
     * 观感上是"面板开始收拢"，不是可辨的跳变。
     *
     * **⇒ 消法**：0.1.37 t3 已改用 [cuGlassExitGhostPanelSizeFor]（按同一套令牌复刻
     * 库的定宽规则），**不需要**改 `CuContextMenu.kt`。
     *
     * @deprecated 0.1.37 t3：**不再用于退场起点**。上面那段 KDoc 自己就写着
     * 「minWidth 不再生效、自然宽度 148.2」—— 也就是说把**下限当成了实际值**，
     * 而 End 对齐让这 6.5px 全部表现为**左缘一次性内缩** ⇒ 用户看到"闪一下"。
     * 现在改用 [cuGlassExitGhostPanelSizeFor]（按同一套令牌复刻库的定宽规则）。
     * 本值仅保留给"没有 groups 可算"的兜底路径，避免删字段破坏既有测试。
     */
    @Deprecated("用 cuGlassExitGhostPanelSizeFor 复刻库的定宽规则（0.1.37 t3）")
    val EstimatedWidth: Dp = CuContextMenuMetrics.PanelMinWidth

    /** 退场起点圆角（= 库 `GlassPopupDefaults.CornerRadius`，与面板终态一致）。 */
    val StartCornerRadius: Dp = 24.dp

    /** 退场终点圆角（= 收起矩形 `StartHeight / 2`，与 `CuContextMenuAnchor` 上报的一致）。 */
    val EndCornerRadius: Dp = CuContextMenuMetrics.StartHeight / 2

    /** 与窗口边缘的安全距离（与库 `GlassPopupSizing.safeMargin` 同档）。 */
    val SafeMargin: Dp = CuContextMenuMetrics.SafeMargin

    /** 收起矩形高度（= 被长按那一行压成的"按钮大小"）。 */
    val StartHeight: Dp = CuContextMenuMetrics.StartHeight

    /** 退场起点不透明度。 */
    const val StartAlpha: Float = 1f

    /** 退场终点不透明度。 */
    const val EndAlpha: Float = 0f
}

/**
 * 长按悬窗当前处于哪个**绘制阶段**（0.1.34 t59）——**纯函数**，可单测。
 *
 * ## 为什么把这件事从 Composable 里抽出来
 *
 * 缺陷本身不是"少画了什么"，而是**"多留了什么"**：退场期库组件仍在组合树里。
 * 而"多留"这件事**在源码形状上**与正确写法几乎同形（都是一次 `if`），
 * 所以只钉形状的守门对"逻辑不完整"完全无感（队长在 t60 上已踩过这一课）。
 *
 * 抽成决策表之后，判据①（0.1s 内可再操作）与判据⑤（600ms 后不残留）
 * 就变成**对三行 `when` 分支的断言**，而不是对"某个文件里有没有某段文本"的断言。
 *
 * | 阶段 | `openFor != null` | 有 `lastMenu` 快照 | 库组件 | 幽灵层 | 谁吃触摸 |
 * |---|---|---|---|---|---|
 * | [Open] | ✅ | （任意） | **组合** | 不组合 | 库（**这是需要的**：点空白关闭、点条目） |
 * | [Exiting] | ❌ | ✅ | **不组合** | **组合** | **谁都不吃**（判据①②） |
 * | [Hidden] | ❌ | ❌ | 不组合 | 不组合 | 谁都不吃 |
 *
 * ⇒ [Exiting] 一行就是本次修复的全部语义：**库组件在这一格必须消失**。
 */
internal enum class GlassExitPhase {
    /** 面板展开（含进场动画期）。库组件唯一合法的组合阶段。 */
    Open,

    /** 面板退场（`openFor` 已 null，但 600ms 快照仍在）。**只画幽灵层。** */
    Exiting,

    /** 什么都没开：不画任何东西。 */
    Hidden,
}

/**
 * 由两个真值源判定绘制阶段（**纯函数**）。
 *
 * @param open 真值源 `openFor != null`（面板是否处于展开态）。
 * @param hasSnapshot 退场快照 `lastMenu != null`（600ms 窗口内为 true）。
 */
internal fun glassExitPhase(open: Boolean, hasSnapshot: Boolean): GlassExitPhase = when {
    open -> GlassExitPhase.Open
    hasSnapshot -> GlassExitPhase.Exiting
    else -> GlassExitPhase.Hidden
}

/** 该阶段是否要组合**库组件**（`CuFileContextMenu` → 库 `GlassTransformPopup`）。 */
internal fun GlassExitPhase.composesGlassPanel(): Boolean = this == GlassExitPhase.Open
/**
 * 该阶段是否要组合幽灵层。
 *
 * ⚠️ 只有 [GlassExitPhase.Exiting] —— [GlassExitPhase.Open] 时若也画幽灵层，
 * 它会在面板下面叠一块不透明矩形（视觉回归）。
 */
internal fun GlassExitPhase.composesGhost(): Boolean = this == GlassExitPhase.Exiting

/**
 * 幽灵层从哪个进度**开始**播 —— 纯函数（0.1.34 t64）。
 *
 * ## 它修什么（打断时的"跳变"）
 *
 * 实机逐帧（0.1.34 / emulator-5556，`docs/t63-evidence/`）：
 * ```
 * 退场中再长按 ⇒ dark 11201 → 4813 → 13180
 *                （收到一半）  （幽灵继续收） （**突然跳回完整面板**）
 * ```
 * 交叉淡入淡出本身没有"跳"，跳的是**幽灵层的进度**：
 * 改前幽灵层每次组合都 `Animatable(0f)` 起步 ⇒ 即使面板已经收到 60%，
 * 重新进场时幽灵层又从"完整矩形"开始 ⇒ 视觉上是"闪回完整面板再收"。
 *
 * ## 判据
 *
 * | 情形 | 起点 | 理由 |
 * |---|---|---|
 * | 正常退场（第一次） | `0f` | 从面板终态接住（无跳） |
 * | 退场被打断后**重新开始退场** | **上次的进度** | 从"收了一半"继续收（无跳回） |
 * | **入场未播完就关闭**（0.1.42 t2） | 由 [CuGlassEntryMotion] 算的**整条起点矩形** | 见下 |
 *
 * ## 🔴 0.1.42 t2：为什么"入场中途关闭"不能只靠这个函数的返回值
 *
 * 本函数返回的是一个**标量进度**，而幽灵层的 `progress` 会**同时**插值尺寸与位置。
 * 库的入场却是**两条不同的弹簧**：
 * ```text
 * 尺寸：transformBounds(true) = folmeSpring(0.8, 0.4)
 * 中心：transformCenter(true) = folmeSpring(0.8, 0.25)   ← 快 2.5 倍
 * ```
 * ⇒ 一个标量**不可能**同时复现两者。实测（入场 113ms 处打断，手指 300,590）：
 * ```text
 * 真面板            w=258.8  左上=(89.0, 627.3)
 * 标量法 p=1−pB     w=258.8（**尺寸完全正确**）  左上=(114.7, 724.3)
 *                   ⇒ 位置偏 (25.7, 97.0) px
 * ```
 * ⇒ 所以入场中途关闭时**不走本函数**，改由 `CuGlassExitGhost` 的 `entryElapsedNanos`
 *   用 [cuGlassEntryPanelRect] 复算整条矩形。本函数保留给"退场被打断"那一路
 *   （那时真面板已是终态，标量够用）。
 *
 * @param previousProgress 上一次退场走到哪了；`null` = 没有上一次（首次）。
 */
internal fun cuGlassExitGhostStartProgress(previousProgress: Float?): Float =
    previousProgress?.coerceIn(0f, 1f) ?: 0f

/**
 * 入场**未播完**时，退场该从哪个进度接手（0.1.42 t2）—— 纯函数，可单测。
 *
 * ## 它与 [cuGlassExitGhostStartProgress] 的分工
 *
 * | 触发 | 用哪个 | 为什么 |
 * |---|---|---|
 * | 入场**已播完**再关闭 | [cuGlassExitGhostStartProgress]（旧语义） | 真面板 = 终态矩形 ⇒ `0f` 就对了 |
 * | 入场**未播完**就关闭 | [cuGlassExitGhostEntryHandoverProgress] + [cuGlassEntryPanelRect] | 真面板比终态小 ⇒ 必须按两条弹簧复算 |
 *
 * ## 为什么这个函数只返回"要不要走精确路径"，不返回进度值
 *
 * 因为**精确路径要的是整条矩形**（尺寸 + 中心两条弹簧），一个 float 装不下。
 * 本函数只回答"是否落在精确路径上"，进度由 `CuGlassExitGhost` 内部按 `entryElapsedNanos` 算
 * —— 这样 `panelSize`（幽灵层才知道）不必从调用点传进来。
 *
 * ## 阈值 [CuGlassEntryMotionMetrics.SettledThreshold] 的含义
 *
 * `≥ 0.995` ⇒ 认为播完。**这不是"精度洁癖"**：入场弹簧在 258ms 到 0.995，
 * 而 0.99 只早 8ms（250ms）—— 也就是说这两个阈值在**时间上**几乎没差，
 * 差的是**尺寸残差**：`0.99 ⇒ 还差 2.4px`、`0.995 ⇒ 还差 1.2px`。
 * 而幽灵层与真面板的残差会**全部**落在左缘（库 End 对齐）⇒ 2.4px 的左缘内缩
 * 在 24dp 圆角面板上可辨（0.1.37 t3 修的就是 6.5px 被读成"闪一下"）。
 *
 * @param elapsedNanos 入场已经走了多少纳秒；`null` = 没有入场信息（当作已播完）。
 * @return `true` = 入场未播完，退场必须走精确路径。
 */
internal fun cuGlassExitGhostNeedsExactEntryHandover(elapsedNanos: Long?): Boolean =
    elapsedNanos != null && !cuGlassEntrySettled(elapsedNanos)

/**
 * 打断时**新的退场**该从哪个进度接 —— 纯函数（0.1.34 t64）。
 *
 * ## 与 [cuGlassExitGhostStartProgress] 的分工（两个方向，别混用）
 *
 * ```
 * 方向 A：Exiting → Open（用户重新长按）
 *   ⇒ 面板要**完整出现**（库组件的进场形变从 0 播）
 *   ⇒ 幽灵层**同帧退出**，但它要记住"自己收到哪了" ⇒ 记进 resumeFrom
 *
 * 方向 B：Open → Exiting（用户又关掉，而上次的退场只收到 60%）
 *   ⇒ 新幽灵层**不能从 0 重开**（那会闪回完整面板）
 *   ⇒ 从 resumeFrom 继续收
 * ```
 *
 * ## 为什么"记住进度"必须跨组合存活
 *
 * 幽灵层在 `Open` 期**不在组合树里**（`composesGhost()` 只有 `Exiting`），
 * 所以它自己的 `remember { Animatable }` 在 Open 期会被丢弃。
 * ⇒ 进度必须由一个**更长寿的持有者**记着（`FileContextMenuHost` 的 remember），
 *   这也正好符合"状态提升"：幽灵层是**画**，进度是**状态**。
 *
 * @param resumeFrom 上一次退场被打断时收到的进度；`null` = 没有被打断过。
 * @param nowOpen 现在是否重新打开了。
 *
 * ## 🔴 0.1.48 t1：本函数**目前没有生产调用点**（如实标注，别误以为它在生效）
 *
 * 它原本被 `FileContextMenuHost` 这样调用：
 * ```kotlin
 * exitResumeFrom = glassExitResumeFrom(
 *     resumeFrom = exitProgress.takeIf { it > 0.01f },
 *     nowOpen = **true**,          // ← 硬编码
 * )
 * ```
 * 而本函数是 `if (nowOpen) null else …` ⇒ **恒返回 `null`**
 * ⇒ `reverseFrom` 恒 = `cuGlassExitGhostStartProgress(null)` = `0f`
 * ⇒ 那条"打断续播"的链**从未生效过**（0.1.48 全工程核实：唯一另一处写入是 `= null`）。
 *
 * ⇒ 0.1.48 把那整条链从 `FileContextMenuHost` 删除了，
 *    并由 `CuGlassExitGhostTest.the dead interrupted-resume machinery stays deleted` 钉住"不得复活"。
 *
 * ## 为什么保留函数本体（而不是一起删掉）
 *
 * ① 它的**纯函数语义是对的**，且已有单测覆盖（`nowOpen = true ⇒ null`）；
 * ② 删掉它会牵连本文件的 KDoc 引用图与既有测试；
 * ③ 真正的护栏是"没人调用它"—— 那一条由上面提到的守门钉住。
 *
 * ⚠️ **若将来要恢复打断续播**：不能只把 `nowOpen` 改成变量 ——
 *    `progress`（标量续播）与 `entryElapsedNanos`（两条弹簧复算整条起点矩形）
 *    是**互斥**的两种接手方式（见 [CuGlassExitGhost] 的 `reverseFrom` / `entryElapsedNanos` KDoc）。
 */
@Suppress("unused") // 0.1.48 t1：生产调用点已删（原调用恒传 nowOpen = true ⇒ 空转）；保留纯函数与单测。
internal fun glassExitResumeFrom(resumeFrom: Float?, nowOpen: Boolean): Float? =
    if (nowOpen) null else resumeFrom?.coerceIn(0f, 1f)

/** 退场幽灵层一帧的几何 + 不透明度（px / 0~1）。 */
internal data class GlassExitGhostFrame(
    val rect: Rect,
    val cornerRadius: Float,
    val alpha: Float,
)

/**
 * 求退场幽灵层在 [progress] 处的几何（**纯函数**，可单测）。
 *
 * `progress = 0` ⇒ 面板终态矩形（幽灵层接住"面板刚消失的那一帧"）；
 * `progress = 1` ⇒ 收起矩形（收回被长按的那一行）。
 *
 * ## 起点矩形必须与库的落点算法**逐行对齐**
 *
 * 库用 `GlassPopupSurfaceKt.placeGlassPopup(anchor.translate(0, gap), size, safeMargin,
 * window, layoutDirection, horizontalAlignment = End)` 决定面板落点
 * （`GlassTransformPopup.kt` 的 `frame` 参数）。幽灵层 `progress = 0` 就是那个落点 ——
 * 所以 [cuGlassPanelRect] 必须与它同一条算法，否则退场**第 1 帧会跳一下**。
 *
 * 端点矩形用 [cuContextMenuStartRect]（**同一个纯函数**，与锚点代理上报的收起矩形同源）。
 *
 * @param anchor 被长按条目在 window 坐标里的矩形。
 * @param panelSize 面板终态尺寸。
 * @param window 窗口矩形（window 坐标）。
 * @param margin 安全边距（px）。
 * @param gap 面板与锚点的竖向间隙（px）—— 与传给库的那个 `gap` 同一个值。
 * @param startHeight 收起矩形高度（px）。
 * @param startCornerRadius 起点圆角（px）。
 * @param endCornerRadius 终点圆角（px）。
 * @param progress 0 → 1 的退场进度。
 * @param collapseRect **终点**矩形覆盖（0.1.34 t64）。`null` = 由 [anchor] 推导。
 *   B 松手面板必须显式给（它的锚点是点，推导会得到 1px 窄条）。
 * @param fromRect **起点**矩形覆盖（0.1.42 t2 Step 6）。`null` = 由 [anchor] 推导（默认）。
 *   见 [CuGlassExitGhost] 的 `entryStartRect` 参数：**入场中途被打断**时，面板最后画出的
 *   那一帧**不是**终态矩形 ⇒ 幽灵层若仍从终态矩形起步，就会"一帧内跳大一圈"。
 *   不是终点坐标。`null` ⇒ 朝中心缩。
 * @param layoutAnchorRect 🔴 0.1.51 t1：算 `from`（= 真实面板矩形）该用的锚点。
 *   `null` ⇒ 用 [anchor]。见 [CuGlassExitGhost] 的 `layoutAnchorBounds`：
 *   **终点矩形不得绑架起点矩形**（0.1.48 的第二处缺陷）。
 */
internal fun cuGlassExitGhostFrame(
    anchor: Rect,
    panelSize: Size,
    window: Rect,
    margin: Float,
    gap: Float,
    startHeight: Float,
    startCornerRadius: Float,
    endCornerRadius: Float,
    progress: Float,
    collapseRect: Rect? = null,
    fromRect: Rect? = null,
    layoutAnchorRect: Rect? = null,
    /**
     * 🔴 0.1.56：`true` ⇒ **边框朝手指方向缩，且收缩范围不超出 [from]**（长按悬窗用）。
     *
     * ## 它修的是什么（用户第四轮原话）
     *
     * > 「那个面板的位置在弹出后就始终不变的。消失动画手指的位置只是方向决定。
     * >  **面板边框位置不要改变**！」
     * > 「边框向手指方向缩，但**边框活动的范围必须在创建面板时固定**，只能在那个范围内收缩」
     *
     * 0.1.52 的「整体平移 + 缩放」（照搬拖动面板）会把面板整体搬到手指处，
     * 位移可达 800+px —— 那正是用户说的「位置改变了」。
     *
     * ## 为什么 0.1.51 的同名实现当时看起来像"瞬移左上角"
     *
     * 不是这条几何规则错，而是那时的 `from` 是 `cuGlassEntryPanelRect(entryElapsedNanos)`
     * 复算出来的**错误矩形**（0.1.54 实测：真实面板 116px 宽在 (242,1442)，
     * 复算值 324.6px 宽在 (45.3,1483)）。`from` 错 ⇒ 整个收缩区域错。
     *
     * 0.1.55 起 `from` 改为**实测**真实面板外框（[CuGlassExitGhost] 的 `measuredFromRect`）
     * ⇒ 本规则现在作用在正确的区域上。
     *
     * ## 几何保证（[cuGlassExitGhostAnchoredRect]）
     *
     * 四条边**各自**决定动不动：手指在某一轴正侧 ⇒ 该轴负边向里移（对面边钉住）。
     * ⇒ 结果矩形**永远包含在 [from] 内**（不会越出创建面板时的范围）。
     *
     * ⚠️ `false`（默认）⇒ 逐字保持 0.1.52 的平移+缩放：**拖动面板**用它，
     *    用户明确说过那条路径没问题，不许改。
     */
    anchoredShrink: Boolean = false,
    /** 0.1.59：`true` ⇒ 固定向右上角收缩（pin 上边/右边）。 */
    shrinkToTopRight: Boolean = false,
    /**
     * 手指最后位置（window 坐标）—— 旧口径下只决定朝哪个方向缩，不是终点坐标。
     *
     * `null` ⇒ 朝中心缩（四边同时向里）—— 仍然**不平移**，且仍在 [from] 内。
     * [shrinkToTopRight] = true 时忽略本参数。
     */
    anchorPointPx: Offset? = null,
): GlassExitGhostFrame {
    val p = progress.coerceIn(0f, 1f)
    // ⚠️ **起点**默认由 `anchor` 推导（镜像库的落点算法）。
    //    允许 `fromRect` 覆盖的**唯一**理由是"入场中途被打断"：
    //    那一刻真面板还没长到终态，库画出的矩形比 [cuGlassPanelRect] 小
    //    ⇒ 不覆盖就会跳（0.1.42 t2 实测 f016 w=258 → f017 w=352，一帧 +36%）。
    //    正常退场（入场已播完）时两者相等，传 `null` 与传值**等价**。
    //
    // 🔴 0.1.51 t1：`from` 的锚点**不再被 `collapseRect` 绑架**。
    //   改前调用点是 `collapseRect ?: cuContextMenuStartRect(anchorBounds)`，
    //   于是"传了终点"顺带把**起点**也改成了手指处 ⇒ 长按悬窗首帧跳 574px
    //   （纯计算复现，正是用户现象①「极快速度移动到左上角」的第一跳）。
    val layoutAnchor = layoutAnchorRect ?: anchor
    val from = fromRect ?: cuGlassPanelRect(layoutAnchor, panelSize, window, margin, gap)
    val to = collapseRect ?: cuContextMenuStartRect(layoutAnchor, startHeight)

    val width = lerp(from.width, to.width, p)
    val height = lerp(from.height, to.height, p)

    // ── 两条路径，由 [anchoredShrink] 选择 ──────────────────────────────────
    //
    // | 调用点 | `anchoredShrink` | 形态 |
    // |---|---|---|
    // | 长按悬窗（`FileContextMenuHost`） | **true** | 边框朝手指方向缩，范围固定在 `from` 内 |
    // | 拖动面板（`CuDropActionMenu`）   | false | 整体平移 + 缩放（0.1.52 形态，用户说没问题） |
    //
    // ⚠️ 拖动面板**不得**改：用户原话「长按拖动那个动画倒是没问题」。
    if (!anchoredShrink) {
        val left = lerp(from.left, to.left, p)
        val top = lerp(from.top, to.top, p)
        return GlassExitGhostFrame(
            rect = Rect(left = left, top = top, right = left + width, bottom = top + height),
            cornerRadius = lerp(startCornerRadius, endCornerRadius, p),
            alpha = lerp(CuGlassExitGhostMetrics.StartAlpha, CuGlassExitGhostMetrics.EndAlpha, p),
        )
    }

    // ── 0.1.56：长按悬窗 —— **边框朝手指方向缩，范围固定在创建面板时的矩形内** ──
    //
    // 用户第四轮原话：
    // > 「那个面板的位置在弹出后就始终不变的。消失动画手指的位置只是方向决定。
    // >  面板边框位置不要改变！」
    // > 「边框向手指方向缩，但边框活动的范围必须在创建面板时固定，只能在那个范围内收缩」
    //
    // ⇒ `from`（= 关闭瞬间实测的真实面板矩形）就是那个"固定范围"；
    //   [cuGlassExitGhostAnchoredRect] 保证四边只向里移、绝不越出它。
    //
    // ⚠️ 手指未知 ⇒ 朝中心缩（四边同时向里）—— 仍然不平移、仍在 `from` 内。
    return GlassExitGhostFrame(
        rect = cuGlassExitGhostAnchoredRect(
            from = from,
            width = width,
            height = height,
            anchorPointPx = anchorPointPx,
            shrinkToTopRight = shrinkToTopRight,
        ),
        cornerRadius = lerp(startCornerRadius, endCornerRadius, p),
        alpha = lerp(CuGlassExitGhostMetrics.StartAlpha, CuGlassExitGhostMetrics.EndAlpha, p),
    )
}

/**
 * **原地缩**的矩形（0.1.51 首次引入，0.1.52 随用户"必须删除"删除，0.1.56 按用户新口径恢复）。
 *
 * ## 语义（用户第四轮原话）
 *
 * > 「边框向手指方向缩，但**边框活动的范围必须在创建面板时固定**，只能在那个范围内收缩」
 *
 * 四条边**各自**决定动不动，判据是「手指在面板中心的哪一侧」：
 *
 * | 手指位置 | 左/上边 | 右/下边 |
 * |---|---|---|
 * | 在中心**正**侧（如右/下） | 向里移（钉住对侧） | **钉住** |
 * | 在中心**负**侧（如左/上） | **钉住** | 向里移 |
 * | 未知（`null`） | 向里移一半 | 向里移一半 |
 *
 * ⇒ 面板"朝手指塌下去"，且**永远包含在 [from] 内** —— 这是本函数的核心保证。
 *
 * ## 为什么必须直接算 rect（而不是只改 `transformOrigin`）
 *
 * 幽灵层落点是 `Modifier.layout { placeable.place(rect.left, rect.top) }`，
 * 内容层是 `requiredSize + graphicsLayer{scaleX/scaleY}` 且 `transformOrigin = (0,0)`。
 * 若只改 origin：① 布局矩形仍随 `rect` 变 ⇒ 仍会平移；② 圆角经 `shape` 逐帧重算 ⇒ 边也跟着动。
 * ⇒ 唯一自洽的做法是**直接定四条边**，布局与缩放都自动跟对。
 *
 * ## 内容会不会与边框错位（0.1.51 被怀疑过的那一点）
 *
 * 不会：容器宽 `w`、内容宽 `panelW`、`scale = w/panelW`、原点左上
 * ⇒ 内容映射到 `[0, w]`，**恰好填满容器**（逐值核对见
 * `CuGlassExitGhostTest.the anchored shrink keeps content aligned with the border`）。
 *
 * @param from 退场起点矩形（`progress = 0` 的真实面板矩形，也是**收缩范围的边界**）。
 * @param width 当前进度的宽度（`lerp(from.width, to.width, p)`）。
 * @param height 当前进度的高度。
 * @param anchorPointPx 手指最后位置（window 坐标）。`null` = 未知 ⇒ 朝中心缩。
 */
internal fun cuGlassExitGhostAnchoredRect(
    from: Rect,
    width: Float,
    height: Float,
    anchorPointPx: Offset?,
    /** 0.1.59：固定向右上角收缩（pin 上边/右边），忽略 [anchorPointPx]。 */
    shrinkToTopRight: Boolean = false,
): Rect {
    val dw = (from.width - width).coerceAtLeast(0f)
    val dh = (from.height - height).coerceAtLeast(0f)
    val cx = from.center.x
    val cy = from.center.y

    val left = when {
        shrinkToTopRight -> from.left + dw   // 右边钉住，左边向里收
        anchorPointPx == null -> from.left + dw / 2f
        anchorPointPx.x > cx -> from.left + dw
        else -> from.left
    }
    val top = when {
        shrinkToTopRight -> from.top          // 上边钉住，下边向里收
        anchorPointPx == null -> from.top + dh / 2f
        anchorPointPx.y > cy -> from.top + dh
        else -> from.top
    }
    return Rect(left = left, top = top, right = left + width, bottom = top + height)
}



/**
 * 面板终态矩形（**镜像库的 `placeGlassPopup`**，`horizontalAlignment = End`）。
 *
 * 逐行对应 `GlassPopupSurfaceKt.placeGlassPopup`：
 * ```kotlin
 * val alignedLeft = anchor.right - size.width                       // Alignment.End, LTR
 * val minLeft = window.left + margin
 * val left = alignedLeft.coerceIn(minLeft, (window.right - size.width - margin).coerceAtLeast(minLeft))
 * val minTop = minOf(window.top + margin, anchor.top).coerceAtLeast(window.top)
 * val below = window.bottom - margin - anchor.top
 * val above = anchor.bottom - minTop
 * val alignTop = size.height <= below || below >= above
 * val wanted = if (alignTop) anchor.top else anchor.bottom - size.height
 * val top = wanted.coerceIn(minTop, (window.bottom - size.height - margin).coerceAtLeast(minTop))
 * ```
 * **⚠️ 库先把锚点 `translate(0f, gap)` 再算** ⇒ 这里同样先平移。
 * （本工程的玻璃路径 `gap = 0`：`CuFileContextMenu` 没给 `GlassPopupSizing` 传 `gap`，
 * 库默认 `0.dp`。`CuContextMenuMetrics.AnchorGap = 4.dp` 只用于**退化面板**那条路径。）
 * => 所以 `alignTop` 成立时面板顶缘**贴锚点顶缘**；不成立时面板底缘贴锚点底缘。
 *
 * 选 `Alignment.End` 的依据：`GlassTransformPopup` 的默认 `horizontalAlignment` 就是
 * `Alignment.End`，且 `CuFileContextMenu` 没有覆盖它。
 */
internal fun cuGlassPanelRect(
    anchor: Rect,
    panelSize: Size,
    window: Rect,
    margin: Float,
    gap: Float,
): Rect {
    val shifted = anchor.translate(0f, gap)
    val width = panelSize.width
    val height = panelSize.height

    val alignedLeft = shifted.right - width
    val minLeft = window.left + margin
    val left = alignedLeft.coerceIn(
        minLeft,
        (window.right - width - margin).coerceAtLeast(minLeft),
    )

    // ── 0.1.46 t1：**没有锚点**时不得贴到屏幕物理顶端 ─────────────────────────
    //
    // ## 它兜的是什么（同一次缺陷的第二道防线）
    //
    // `minTop` 的库语义是 `minOf(window.top + margin, anchor.top)` —— 它允许
    // "锚点比安全边距还高"时把面板顶到 `anchor.top`（长按最上面一行时是有意的）。
    // 但**锚点缺失**（`Rect.Zero`）不是"锚点很高"，而是"没有锚点"：
    // 此时 `minOf(margin, 0) = 0` ⇒ `top = 0` ⇒ 面板贴住屏幕物理顶端。
    //
    // 实机（v1 三次退场，锚点行跨 718px）：幽灵顶缘恒定在 y=78~80 而真实面板
    // 顶缘在 1464/794/746 之间摆动 ⇒ **幽灵位置与锚点无关**，正是这条退化路径
    // 的特征。数值复算：零锚点 ⇒ `(left=31.5, top=0, right=396.5, bottom=850)`，
    // 与实测幽灵 `(32, 78, 397, ~929)` 的 x 与尺寸逐项吻合（屏幕 y=78 由父容器
    // 窗口原点贡献，本函数只负责产出 `top=0`）。
    //
    // ⇒ 修法：**退化锚点整帧不画**（判据在 [cuGlassExitGhostAnchorIsDegenerate]，
    //    由 `CuGlassExitGhost` 在组合层 skip，本函数**不再**自行"抬高下界"）。
    //
    // ## 为什么不是"把下界抬到 margin"
    //
    // 抬高只把幽灵从 y=0 挪到 y=margin，**仍然是一块可见的幽灵面板**。
    // 而像素实测证明"画出来必错"（见 [cuGlassExitGhostAnchorIsDegenerate] 的
    // KDoc：三次独立测量的 scaleW ≡ scaleH 只在退化模型下成立）。
    // ⇒ 锚点缺失时"幽灵该往哪收"根本没有定义，任何落点都是猜的。
    //
    // ⚠️ 只对**退化锚点**生效。零面积但位置有效的锚点是**合法**的
    //    —— 松手面板（B）的锚点就是一个点（`releasePx`，见 `CuDropActionMenu` 的
    //    `collapseRect`），把它也当缺失会让那条路径的落点退回左上角。
    val minTop = minOf(window.top + margin, shifted.top).coerceAtLeast(window.top)
    val below = window.bottom - margin - shifted.top
    val above = shifted.bottom - minTop
    val alignTop = height <= below || below >= above
    val wanted = if (alignTop) shifted.top else shifted.bottom - height
    val top = wanted.coerceIn(
        minTop,
        (window.bottom - height - margin).coerceAtLeast(minTop),
    )

    return Rect(left = left, top = top, right = left + width, bottom = top + height)
}

/**
 * 锚点是否**退化到窗口原点**（0.1.46 t1）—— 纯函数，供守门单测钉住。
 *
 * ## 为什么不能只判 `== Rect.Zero`
 *
 * 幽灵层拿到的**不是**调用方传的原始锚点，而是它经过
 * [cuContextMenuStartRect] 压成"起点方块"之后的结果：
 * ```text
 * cuContextMenuStartRect(Rect.Zero, 115.5) = Rect(0, 0, 1, 1)   ← 不是 Rect.Zero！
 * ```
 * 那个函数对宽高都做了 `.coerceAtLeast(1f)`（防止零面积）⇒ 退化输入会变成一个
 * **1×1 的小方块贴在窗口原点**。只判 `Rect.Zero` 会**漏掉**真实的退化输入。
 *
 * ## 为什么"面积为零"也不行
 *
 * 松手面板（B）的锚点本来就是**一个点**（`releasePx`），经同一个函数后也是 1×1
 * 方块 —— 但它落在**松手位置**（远离窗口原点）。把它当退化会让 B 的落点
 * 退回左上角（用户说"长按后拖动那个动画没问题"⇒ 不能动它）。
 *
 * ## 判据：1×1 且贴着窗口原点
 *
 * 四条同时成立才算退化（实测四类输入的行为）：
 * ```text
 * 输入                            startRect             宽高   贴原点  退化?
 * Rect.Zero                        (0,0,1,1)             1×1    是      ✅ 是
 * A 手指方块 (327.5,685,side115.5) (327.5,685,443,800.5) 115.5  否      ❌ 否
 * B 松手点   (300,1200)            (300,1200,301,1201)   1×1    否      ❌ 否
 * 最上面一行 (17,0,h=115.5)        (17,0,132.5,115.5)    115.5  否      ❌ 否
 * ```
 *
 * ⚠️ 用 `window.left/top` 而不是写死 0：窗口若带 inset，退化锚点同样贴着那个原点。
 *
 * @param anchor 已 `translate(0f, gap)` 的锚点（与本函数在 [cuGlassPanelRect] 里的调用一致）。
 * @param window 窗口矩形。
 */
internal fun cuGlassExitGhostAnchorIsDegenerate(anchor: Rect, window: Rect): Boolean =
    anchor.left <= window.left &&
        anchor.top <= window.top &&
        anchor.width <= 1f &&
        anchor.height <= 1f

/**
 * 锚点是否**完全缺失**（0.1.46 t1）—— 纯函数，供守门单测钉住。
 *
 * ## 为什么判 `== Rect.Zero` 而不是 `isEmpty`
 *
 * `Rect.isEmpty` 对**零面积但位置有效**的矩形也为 true，而那种锚点是本工程的
 * **正常输入**：松手面板（B）把锚点设成松手那一个点
 * （`BrowserScreen` 里 `left = right = releasePx.x`、`top = bottom = releasePx.y`），
 * 它的落点语义是"从松手处长出来"，**必须**保留。
 *
 * 只有 `Rect.Zero`（四边全 0）才表示"根本没有锚点"—— 那不是一个位置。
 */
internal fun cuGlassExitGhostAnchorIsAbsent(anchor: Rect): Boolean = anchor == Rect.Zero

/**
 * 退场幽灵层的**起点尺寸** —— 按**与真面板同一套令牌**复刻库的定宽规则（0.1.37 t3）。
 *
 * ## 它修的缺陷（用户第 3 条：「浮窗结束动画有 bug，会**闪一下**」）
 *
 * 0.1.36 的幽灵层用 `EstimatedWidth = CuContextMenuMetrics.PanelMinWidth = 132dp`。
 * 而**那段 KDoc 自己就写着**（`CuContextMenuTokens.kt`）：
 *
 * ```text
 * 自然宽度 = 最宽文案 + 图标 24 + 间距 + 内边距 = 148.2dp
 * 降到 132dp（< 自然宽度）后 `minWidth` **不再生效**，面板按内容定宽
 * ```
 *
 * ⇒ **132dp 是"下限"，不是"实际宽度"**。把下限当实际值，就差了 6.5px（实测）。
 *
 * ## 为什么这 2.5dp 会读成"闪一下"（而不是"缩一下"）
 *
 * 库的落点是 `horizontalAlignment = **End**`（`placeGlassPopup`）⇒ **右缘对齐**。
 * 于是这点误差**全部**表现为**左缘一次性内缩**：
 * ```text
 * 面板还在（真宽 353px） ┃← 6.5px →┃
 * 交班那一刻            ┃  幽灵层从这里开始（132dp）   ┃
 *                        ↑ 左边一条突然消失
 * ```
 * 而菜单行左内边距只有 14dp、图标 24dp ⇒ **图标列被切掉一部分 + 文字整体左移**
 * ⇒ 用户看到的是"面板左缘跳进去一截"，也就是他说的"闪一下"。
 *
 * ⚠️ 0.1.36 的复验**看不到**这个缺陷：当时只判「宽高是否单调递减」，
 * 而"从 132dp 起缩"完全单调 ⇒ 单调性判据对"起点错误"**不敏感**。
 *
 * ## ⚠️ 精度边界（必须如实读：这**不是**"拿库的测量结果"）
 *
 * 本函数是**用同一套令牌复刻库的定宽规则**，不是直接读库的实测尺寸
 * （库经 `GlassTransformPopup` 不暴露测量结果，调用点也拿不到 —— 已核实）。
 *
 * ```text
 * 若规则完全一致      ⇒ 误差 0
 * 若库还有未复刻的项  ⇒ 有残差（例如额外的 inset / 阴影不占布局等）
 * ```
 * ⇒ 所以验收**必须实测比对**（真机静态两帧包围盒差 < 2px），
 *   不能假设误差为零。本函数的单测只钉"算式与令牌一致"，不冒充"与库一致"。
 *
 * ## 为什么宽度需要**文本宽度**入参
 *
 * 面板宽度是**内容自然宽**：行宽 = 最宽文案 + 图标 + 图标间距 + 左右内边距。
 * 而"最宽文案的像素宽"**只能测**（字体/字号/字距都由运行时决定）。
 * ⇒ 调用点用 `rememberTextMeasurer` 量出最宽标题宽度传进来。
 * 幽灵层自己拿不到文案（它只收到 `itemCount`）—— 这是本函数**要入参**的原因。
 *
 * @param widestItemTextWidthPx 所有菜单项标题里**最宽**那一个的像素宽。
 * @param itemCount 条目总数（常用组 + 危险组）。
 * @param dividerCount 组间分隔线条数（`groups.size - 1`，下限 0）。
 * @param density 用于把令牌 dp 换成 px。
 */
internal fun cuGlassExitGhostPanelSizeFor(
    widestItemTextWidthPx: Float,
    itemCount: Int,
    dividerCount: Int,
    density: androidx.compose.ui.unit.Density,
): Size = with(density) {
    // ── 宽度：**逐项引用令牌**，不写字面量 ──────────────────────────────
    //
    // 行宽 = 文案 + 图标 + 图标间距 + 左右内边距（与 `CuContextMenuRow` 的排版一致：
    // 行先 `padding(horizontal = ItemPressInset)` 再补
    // `ItemPaddingHorizontal - ItemPressInset` ⇒ 合计恰为 `ItemPaddingHorizontal`/侧）。
    val rowContentWidth = widestItemTextWidthPx +
        CuContextMenuMetrics.ItemIconSize.toPx() +
        CuContextMenuMetrics.ItemIconGap.toPx() +
        CuContextMenuMetrics.ItemPaddingHorizontal.toPx() * 2f

    // 夹在库的 `GlassPopupSizing` 上下界之间 —— 与真面板受到的约束**同一组值**
    // （`CuFileContextMenu` 传给 `CuGlassMorphPanel` 的正是这三个）。
    val width = rowContentWidth.coerceIn(
        CuContextMenuMetrics.PanelMinWidth.toPx(),
        CuContextMenuMetrics.PanelMaxWidth.toPx(),
    )

    // ── 高度：与 `cuGlassExitGhostPanelSize` 同一条算式（**不另写一份**）──────────
    val dividerBlockPx = CuContextMenuMetrics.DividerPaddingVertical.toPx() * 2f +
        CuContextMenuMetrics.DividerThickness.toPx()
    val height = (
        CuContextMenuMetrics.ContentPaddingVertical.toPx() * 2f +
            itemCount.coerceAtLeast(0) * CuContextMenuMetrics.ItemHeight.toPx() +
            dividerCount.coerceAtLeast(0) * dividerBlockPx
        ).coerceIn(0f, CuContextMenuMetrics.PanelMaxHeight.toPx())

    Size(width = width, height = height)
}

/**
 * 退场幽灵层的起点尺寸（**纯函数**，可单测）。
 *
 * ## 它与退化面板的估计**同一个公式**（不是另写一份）
 *
 * ```
 * height = 2 * contentPaddingVertical + itemCount * itemHeight + dividerCount * dividerBlock
 * ```
 * 其中 `dividerBlock` = `2 * DividerPaddingVertical + DividerThickness`
 * （`CuContextMenuFallbackPanel` 里那段 `estimatedHeight` 的同一族算式）。
 *
 * ⚠️ **宽度是估计值**，见 [CuGlassExitGhostMetrics.EstimatedWidth] 的 KDoc。
 *
 * @param itemCount 菜单条目总数（常用组 + 危险组）。
 * @param dividerCount 组间分隔线条数（`groups.size - 1`，下限 0）。
 * @param itemHeightPx 单行高度（px）。
 * @param dividerBlockPx 一条分隔线连同上下留白的高度（px）。
 * @param contentPaddingVerticalPx 面板内容上下内边距（px，单侧）。
 * @param widthPx 面板宽度（px）。
 */
internal fun cuGlassExitGhostPanelSize(
    itemCount: Int,
    dividerCount: Int,
    itemHeightPx: Float,
    dividerBlockPx: Float,
    contentPaddingVerticalPx: Float,
    widthPx: Float,
): Size = Size(
    width = widthPx.coerceAtLeast(0f),
    height = (
        contentPaddingVerticalPx * 2f +
            itemCount.coerceAtLeast(0) * itemHeightPx +
            dividerCount.coerceAtLeast(0) * dividerBlockPx
        ).coerceAtLeast(0f),
)

/**
 * 把幽灵层**布局**到 [rect]（window 坐标）。
 *
 * 与 `CuMorphPopup.morphPanelFrame` 同一手法：尺寸直接由 [rect] 给出（`Constraints.fixed`），
 * 落点用 `place()` 指定 —— 因为幽灵层不参与父 `Box` 的对齐。
 */
private fun Modifier.exitGhostFrame(
    /**
     * 每帧重算的矩形（**lambda 而不是值**）。
     *
     * ## ⚠️ 为什么必须是 lambda（0.1.36 真机缺陷的修法）
     *
     * 改前这里收的是 `Rect` —— 由组合期算好传进来。而 `Animatable` 的推进
     * **不会触发重组**（Compose 基本语义），于是：
     * ```
     * 组合期算一次 frame ⇒ rect 恒为 progress=0 那一帧（真实面板大小）
     * ⇒ 之后 progress 一路推进到 1，rect 一个像素都不动
     * ⇒ 直到组件被移除 ⇒ 用户看到"硬切"
     * ```
     * 实测吻合：面板区域暗像素量 **7 帧恒定 3991、然后突然消失**。
     *
     * `Modifier.layout` 的 lambda **每帧都会执行**（它参与测量阶段），
     * 所以在里面读 `progress.value` 能拿到当前值。
     * ⇒ 这与 `graphicsLayer { }` / `drawBehind { }` 是同一类"每帧读状态"的入口。
     */
    rectProvider: () -> Rect,
    hostOrigin: IntOffset,
): Modifier = this.layout { measurable, _ ->
    val rect = rectProvider()
    val w = rect.width.roundToInt().coerceAtLeast(0)
    val h = rect.height.roundToInt().coerceAtLeast(0)
    val placeable = measurable.measure(Constraints.fixed(w, h))
    layout(w, h) {
        val dbgOffset = IntOffset(
            (rect.left - hostOrigin.x).roundToInt(),
            (rect.top - hostOrigin.y).roundToInt(),
        )
        if (android.util.Log.isLoggable(HandoverLogTag, android.util.Log.DEBUG)) {
            android.util.Log.d(
                HandoverLogTag,
                "evt=ghostPlace now=${System.nanoTime()} rect=$rect hostOrigin=$hostOrigin " +
                    "offset=$dbgOffset w=$w h=$h",
            )
        }
        placeable.place(dbgOffset)
    }
}
