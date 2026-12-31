package com.cufiles.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import com.cufiles.theme.CuContextMenuMetrics

/**
 * 文件长按悬窗的**边缘避让规则**（0.1.24 t4）。
 *
 * ## 为什么必须是一个纯函数
 *
 * 用户的原话是「锚点改为被长按的条目或位置，**靠近屏幕边缘时避让**」。
 * "避让"如果不写成公式，就只能靠"实机看着调" —— 而下一个改它的人无法判断
 * 自己改坏没有。这里把规则写成**纯几何**，`CuContextMenuPlacementTest` 逐条钉住。
 *
 * ## 规则（逐条）
 *
 * 设窗口矩形 `W`、被长按条目的矩形 `A`、悬窗最终尺寸 `P`、安全边距 `m`。
 * 悬窗是 `GlassTransformPopup`，它自己会做一次 `placeGlassPopup` 避让
 * （`safeMargin`），但**那是库的规则，我们读不到它的内部状态**，
 * 所以这里给的是**我们这一侧**要保证的东西：
 *
 * ### 1. 首选位置：从锚点**下方**长出
 *
 * ```
 * x = A.left                      ← 左对齐条目（与三点按钮"从按钮长出来"同源）
 * y = A.bottom + gap
 * ```
 *
 * 为什么是"左对齐 + 下方"而不是"居中 + 上方"：悬窗的**起点**就是锚点矩形，
 * 左对齐时形变是"向下一长条展开"，与三点按钮的观感一致；
 * 居中会让形变左右各扩一半，在窄栏里容易顶到屏幕边。
 *
 * ### 2. 水平避让
 *
 * ```
 * x = clamp(A.left, W.left + m, W.right - m - P.width)
 * ```
 *
 * 即"先按左对齐算，再夹进窗口"。**当窗口比悬窗还窄**（`maxX < minX`）时
 * `coerceIn` 会抛，所以那一档退化为 `W.left + m`（贴左），而不是崩溃。
 *
 * ### 3. 垂直避让：下方放不下就翻到上方
 *
 * ```
 * if (A.bottom + gap + P.height <= W.bottom - m)  → 用下方
 * else if (A.top - gap - P.height >= W.top + m)   → 用上方
 * else                                            → 贴窗口顶边 + m
 * ```
 *
 * 第三档（条目几乎占满全屏、上下都放不下）**必须**给一个落点 ——
 * 否则悬窗会消失或被裁一半，那比"位置不理想"更糟。
 *
 * @param anchor 被长按条目在 **window** 坐标里的矩形。
 * @param window 窗口矩形（window 坐标）。
 * @param panelSize 悬窗最终尺寸（内容实测出来的）。
 * @param margin 安全边距（`GlassPopupDefaults.SafeMargin` = 12dp 的同档）。
 * @param gap 悬窗与锚点之间的竖向间隙。
 * @return 悬窗左上角（window 坐标）。
 */
fun cuContextMenuOffset(
    anchor: Rect,
    window: Rect,
    panelSize: androidx.compose.ui.geometry.Size,
    margin: Float,
    gap: Float,
): androidx.compose.ui.geometry.Offset {
    val width = panelSize.width
    val height = panelSize.height

    // ── 水平：左对齐 + 夹进窗口 ────────────────────────────────────────
    val minX = window.left + margin
    val maxX = window.right - margin - width
    val x = if (maxX >= minX) anchor.left.coerceIn(minX, maxX) else minX

    // ── 垂直：下方优先，放不下翻上方，两侧都放不下贴顶 ────────────────
    val below = anchor.bottom + gap
    val above = anchor.top - gap - height
    val minY = window.top + margin
    val maxY = window.bottom - margin - height
    val y = when {
        below + height <= maxY + height && below <= maxY -> below
        above >= minY -> above
        else -> minY
    }
    return androidx.compose.ui.geometry.Offset(x, y)
}

/**
 * 悬窗的**形变起点矩形**（0.1.24 t4）。
 *
 * ## 为什么需要单独算一个"起点"
 *
 * `CuGlassMorphPanel`（库 `GlassTransformPopup`）的形变起点是
 * `GlassPopupAnchor.containerBounds` —— 那是**触发按钮自己**的矩形，
 * 由 `glassPopupAnchor(anchor, …)` 这个 modifier 上报。
 * 而长按的"锚点"是**一个已经存在的列表行**，它不是按钮：
 *
 * - 给每一行都挂 `glassPopupAnchor` ⇒ 每行多一个 modifier 节点（1.8 万项的目录里
 *   `LazyColumn` 只组合可见行，但每行都要多一次上报），且 `rememberGlassPopupAnchor()`
 *   是**每行一个对象**；
 * - 更关键的是：长按时那一行**可能已经滚出可见区**（用户按住后滑动），
 *   挂在行上的 anchor 会跟着走，而面板需要"长按那一刻的位置"。
 *
 * 因此这里采用**一个共享的 anchor 对象 + 一次性上报**：
 * 长按发生时把那一行的 `boundsInWindow()` 写进共享 anchor 的容器矩形，
 * 面板从那里长出来。
 *
 * ## 起点的高度怎么取
 *
 * 取锚点矩形的**前 `height` dp**：把整行的高度压成一枚"按钮大小"的圆角矩形，
 * 形变的第一帧读起来就是"从这一行的左上角长出来"，而不是"从一整条长条长出来"
 * —— 后者会在第一帧盖住整行文字。
 *
 * @param anchor 被长按条目的矩形（window 坐标）。
 * @param startHeight 起点矩形的高度（px）。默认取 [CuContextMenuMetrics.StartHeight]。
 */
fun cuContextMenuStartRect(
    anchor: Rect,
    startHeight: Float,
): Rect = Rect(
    left = anchor.left,
    top = anchor.top,
    right = anchor.left + anchor.height.coerceAtLeast(1f),
    bottom = anchor.top + startHeight.coerceAtMost(anchor.height.coerceAtLeast(1f)),
)

/**
 * **手指锚点矩形**：以 [fingerPx] 为心、边长 [side] 的方块（window 坐标）。
 *
 * ## 它修的是什么（0.1.42 用户第 2 项）
 *
 * > 「**要求弹出的面板位置根据手指位置**，并且**动画也从手指开始**，
 * >  **关闭动画时从哪出来就从哪回去**，**不要固定左上角动画出去**」
 *
 * ### 改前：锚点是"被长按那一行的矩形"，与手指无关
 *
 * `BrowserScreen` 的两条入口都传整行矩形：
 * ```
 * :2301  长按成立立刻弹   Rect(hit.boundsInHost.left/top/right/bottom + hostOrigin)
 * :1625  长按后原地松手   Rect(result.source.boundsInHost.left/top/right/bottom + hostOrigin)
 * ```
 * 而 `cuContextMenuStartRect` 把整行压成"**行左上角**的 44dp 方块"
 * （`left = anchor.left, top = anchor.top`）⇒ 入/退场**都从那一行的左上角**来回。
 *
 * 实机逐帧实证（0.1.41 / emulator-5554 / `artifacts/t42-t2-evidence/`）：
 * ```
 * 同一行 A1.png，手指 x=80（行左缘）vs x=450（行右缘），跨 370px：
 *   手指 x=80  ⇒ 面板终态 x 32..380  y 1122..1935
 *   手指 x=450 ⇒ 面板终态 x 32..380  y 1122..1935   ← **一个像素都没变**
 * 退场终点：连续 10 帧收向 (15,561) 全分辨率 (30,1122) = **那一行的左上角**
 * ```
 * ⇒ 用户说的"固定左上角"= **每次收/长到同一行的左上角**（不是屏幕左上角）。
 *   他手指在行中间/右边时，那个点离手指很远 —— 这才是他报的观感。
 *
 * ## 为什么用"方块"而不是"一个点"
 *
 * 形变起点必须**有面积**：库的 `GlassTransformPopup` 从 `anchor` 矩形长成面板，
 * 若锚点是零面积的点，第 1 帧的宽高插值会从 0 开始（`lerp(0, panelW, p)`），
 * 视觉上是"凭空炸开"而不是"从手指长出来"。
 *
 * ## ⚠️ 与松手面板**同一个构造**（这是"照它做"的依据）
 *
 * 用户原话：「（**长按后拖动那个动画倒是没问题**）」——
 * 松手面板 `CuDropActionMenu.kt:215-220` 用的正是这个构造
 * （以松手点为中心、边长 `CuContextMenuMetrics.StartHeight` 的方块）。
 * 本函数就是把那段**抽出来复用**，两处从此是**同一个纯函数**，不会再各自漂移。
 *
 * ## 与 [cuContextMenuStartRect] 的关系（两个都要，别混用）
 *
 * | 输入 | `cuContextMenuStartRect` 输出 | 对吗 |
 * |---|---|---|
 * | **整行**矩形（改前的锚点） | 行左上角的 44dp 方块 | ✅ 对整行是对的（那一行就是"起点"） |
 * | **手指方块**（本函数输出，44dp） | 近似恒等（`left/top` 不变，宽取 `height`） | ✅ 正是"手指处" |
 *
 * ⇒ 所以**调用链不需要改 `cuContextMenuStartRect`**：把锚点换成手指方块之后，
 *   它自然退化成"恒等"，入/退场就都从手指来回。
 *   （`anchor.height` 已是 `side` ⇒ `right = left + height` = `left + side`，与输入同宽。）
 *
 * @param fingerPx 手指在 **window** 坐标里的位置。
 * @param side 方块边长（px）。生产调用点传 `CuContextMenuMetrics.StartHeight`（44dp）。
 */
fun cuFingerAnchorRect(
    fingerPx: Offset,
    side: Float,
): Rect {
    // 边长必须为正：0 或负数会让形变起点退化成"零面积点"（见上面的 KDoc）。
    val half = (if (side > 0f) side else 1f) / 2f
    return Rect(
        left = fingerPx.x - half,
        top = fingerPx.y - half,
        right = fingerPx.x + half,
        bottom = fingerPx.y + half,
    )
}

/**
 * 生产调用点的**唯一入口**：手指位置 → 锚点矩形（px 边长取自主题令牌）。
 *
 * ## 为什么要有这个 `@Composable` 包装（而不是让调用点自己 `with(density){…}`）
 *
 * 两条弹面板入口分处**两个不同的 composable**：
 * ```
 * BrowserScreen 的 onDragRelease 闭包      （原地松手）
 * DualPaneBody   的 pointerInput 协程      （长按成立）
 * ```
 * 若两处各自写 `with(LocalDensity.current) { StartHeight.toPx() }`，就是**同一个常量两份副本**
 * —— 本工程反复吃过"两处各写一遍、悄悄分叉"的亏。
 *
 * ⇒ 边长只在**这一处**从令牌取值，两个调用点都调本函数。
 *   `@ReadOnlyComposable` 让它不产生额外的重组作用域（纯读）。
 *
 * @return 锚点方块边长（px）。
 */
@Composable
@ReadOnlyComposable
fun rememberFingerAnchorSidePx(): Float =
    with(LocalDensity.current) { CuContextMenuMetrics.StartHeight.toPx() }
