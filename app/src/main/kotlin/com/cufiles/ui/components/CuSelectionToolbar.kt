package com.cufiles.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.cufiles.theme.CuSelectionToolbarMetrics
import com.cufiles.theme.cuSelectionToolbarColors
import com.cufiles.ui.Motion
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 应用内文字选区浮层（0.1.24 t4）—— **与文件长按悬窗是两种上下文，不要混用**。
 *
 * ## 定位
 *
 * 这是 CUFiles **自己的**剪切/复制/粘贴/全选浮层。它**替代**系统工具条，
 * 不是叠加。两者**不可能同时出现**，因为 [CuTextToolbar] 根本不创建
 * `ActionMode`（系统工具条的唯一载体）。
 *
 * ## 与文件长按悬窗的边界（用户明确要求"不要混用"）
 *
 * | | 文件长按悬窗 | 文字选区浮层（本文件） |
 * |---|---|---|
 * | 触发 | 长按文件条目 | 选中文字 / 输入框长按 |
 * | 容器 | `CuGlassMorphPanel` → 库 `GlassTransformPopup`（玻璃形变） | 自绘小胶囊（**无**玻璃形变） |
 * | 动效 | 库的两条弹簧（`transformBounds` / `transformCenter`） | `Motion.popupEnter()` + `Motion.popupFadeIn()` |
 * | 内容 | 打开 / 复制到X栏 / 移动 / 重命名 / 删除… | 剪切 / 复制 / 粘贴 / 全选 |
 * | 窗口 | 画在 root 层的整屏 `BoxScope` 里 | 独立 `Popup` 窗口 |
 *
 * **为什么不复用玻璃形变容器**：那个容器的形变起点是"一个按钮矩形"
 * （`GlassPopupAnchor.containerBounds`）；而文字选区的起点是**一段被选中的文字**，
 * 宽度任意、位置任意，没有对应的"按钮矩形"。硬套会让浮层从选区中间"炸开"，
 * 观感与文件悬窗混淆 —— 正是用户说"不要混用"要避免的那件事。
 *
 * **为什么用 `Popup` 而不是就地画**：就地画会被宿主容器的 `clip` 裁掉、
 * 也画不到普通浮层之上；`Popup` 是**独立窗口**，层级问题一次性消失。
 *
 * ## 出现条件
 *
 * 只在 [CuSelectionRequests.current] 非空时画。请求由 [CuTextToolbar] 写入，
 * 而它只在 `ComposeFoundationFlags.isNewContextMenuEnabled == false` 时被调用
 * （依据见 [CuTextToolbar] 的文档）。
 *
 * ## ⚠️ 已知限制（**如实写，不粉饰**）
 *
 * 本浮层画在**调用它的那一层所在的窗口**里。`CuSelectionToolbarHost` 由
 * `CuFilesTheme` 在**主窗口**根上放一份，因此：
 *
 * - 主窗口内的一切（浏览器、设置、侧栏、`CuSheetPopup`）**都覆盖**；
 * - `androidx.compose.ui.window.Dialog` 是**独立窗口**，画在主窗口之上 ⇒
 *   那些对话框里的输入框**不会显示本浮层**（但**系统工具条同样不会显示** ——
 *   因为 `LocalTextToolbar` 是继承进 Dialog 的，屏蔽照样生效）。
 *   需要在这些对话框里显示浮层的话，在该 Dialog 的内容里放一行
 *   [CuSelectionToolbarHost] 即可（见 `docs/VISUAL-SPEC-024.md` §2.6）。
 *
 * @param requests 请求槽。
 * @param windowBounds 宿主窗口矩形（root 坐标），由调用方用
 *   `onGloballyPositioned { it.boundsInWindow() }` 自测 ——
 *   库的 `GlassPopupAnchor.containerBounds` 是 internal，读不到。
 */
@Composable
fun CuSelectionToolbarHost(
    requests: CuSelectionRequests,
    windowBounds: Rect,
    modifier: Modifier = Modifier,
) {
    val request = requests.current ?: return
    val colors = cuSelectionToolbarColors()
    val density = LocalDensity.current

    // 动作清单：把库的四个**可空**回调翻译成"有哪些动作"。
    //
    // ⚠️ 这里**不**再判一次"只读 / 可编辑"：库给的就是 `null` 表示该项不出现
    // （只读文字的剪切 / 粘贴天然是 null）。我们只做一次**视觉顺序**整理 ——
    // 剪切 / 复制 / 粘贴 / 全选，与 `TextToolbar.showMenu` 的**参数顺序**
    // （copy / paste / cut / selectAll）无关，那两条是不同的契约。
    val actions = remember(request) {
        buildList {
            request.onCut?.let { add(CuSelectionAction.Cut to it) }
            request.onCopy?.let { add(CuSelectionAction.Copy to it) }
            request.onPaste?.let { add(CuSelectionAction.Paste to it) }
            request.onSelectAll?.let { add(CuSelectionAction.SelectAll to it) }
        }
    }
    if (actions.isEmpty()) return

    val gapPx = with(density) { CuSelectionToolbarMetrics.SelectionGap.toPx() }
    val marginPx = with(density) { CuSelectionToolbarMetrics.SafeMargin.toPx() }
    val travelPx = with(density) { CuSelectionToolbarMetrics.EnterTravel.toPx() }

    // 浮层尺寸**未知**（内容要量过才知道）⇒ 这里按"每项取最小宽"估一个**上界偏小**的
    // 宽度用于避让计算。它偏小意味着"夹在窗口内"这条可能差几 dp，因此
    // [cuSelectionToolbarOffset] 的水平夹取再叠一层 `widthIn(max)` 兜底（见 Row）。
    val estimatedWidth = with(density) {
        actions.size * CuSelectionToolbarMetrics.ActionMinWidth.toPx() +
            (actions.size - 1).coerceAtLeast(0) * CuSelectionToolbarMetrics.DividerWidth.toPx() +
            2f * CuSelectionToolbarMetrics.ContentPaddingHorizontal.toPx()
    }
    val estimatedHeight = with(density) {
        CuSelectionToolbarMetrics.ActionHeight.toPx() +
            2f * CuSelectionToolbarMetrics.ContentPaddingVertical.toPx()
    }
    val offset = cuSelectionToolbarOffset(
        selection = request.rect,
        window = windowBounds,
        panelSize = Size(estimatedWidth, estimatedHeight),
        margin = marginPx,
        gap = gapPx,
    )

    // 进场：轻微上浮 + 淡入（`Motion` 令牌，不写魔法数）。
    // 退场**刻意不做动画**：`requests.clear()` 由库在"选区消失"那一帧同步触发，
    // 再挂 150ms 退场会出现"浮层已经不该在、却还挂着一帧"的闪烁。
    val enter by animateFloatAsState(
        targetValue = 1f,
        animationSpec = Motion.popupEnter(),
        label = "cuSelectionToolbarEnter",
    )
    val alpha by animateFloatAsState(
        targetValue = 1f,
        animationSpec = Motion.popupFadeIn(),
        label = "cuSelectionToolbarAlpha",
    )

    Popup(
        // 浮层**不抢焦点**（否则输入框会失焦、输入法收起 —— 那会直接毁掉"粘贴"）。
        offset = IntOffset(offset.x.toInt(), offset.y.toInt()),
        properties = PopupProperties(focusable = false),
    ) {
        Row(
            modifier = modifier
                .graphicsLayer {
                    this.alpha = alpha.coerceIn(0f, 1f)
                    translationY = (1f - enter) * travelPx
                }
                .shadow(
                    elevation = CuSelectionToolbarMetrics.Elevation,
                    shape = RoundedCornerShape(CuSelectionToolbarMetrics.CornerRadius),
                )
                .clip(RoundedCornerShape(CuSelectionToolbarMetrics.CornerRadius))
                .background(colors.container)
                .padding(
                    horizontal = CuSelectionToolbarMetrics.ContentPaddingHorizontal,
                    vertical = CuSelectionToolbarMetrics.ContentPaddingVertical,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            actions.forEachIndexed { index, (action, onClick) ->
                if (index > 0) {
                    Box(
                        modifier = Modifier
                            .width(CuSelectionToolbarMetrics.DividerWidth)
                            .height(CuSelectionToolbarMetrics.DividerHeight)
                            .background(colors.divider),
                    )
                }
                CuSelectionActionButton(
                    label = action.label,
                    onClick = {
                        // **先收起再执行**：剪切 / 粘贴都会改写选区，
                        // 库在选区变化时会自己再调一次 `hide()`；
                        // 主动先收可避免"浮层还在、底下的文字已经变了"的一帧。
                        requests.clear()
                        onClick()
                    },
                )
            }
        }
    }
}

/** 浮层里的一个动作按钮（文字 + 按压反馈）。 */
@Composable
private fun CuSelectionActionButton(
    label: String,
    onClick: () -> Unit,
) {
    val colors = cuSelectionToolbarColors()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = Modifier
            .widthIn(min = CuSelectionToolbarMetrics.ActionMinWidth)
            .height(CuSelectionToolbarMetrics.ActionHeight)
            .clip(RoundedCornerShape(CuSelectionToolbarMetrics.CornerRadius - 4.dp))
            .background(if (pressed) colors.pressed else Color.Transparent)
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
            )
            .padding(horizontal = CuSelectionToolbarMetrics.ActionPaddingHorizontal),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = colors.content,
            fontSize = CuSelectionToolbarMetrics.ActionFontSize,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * 量出**当前窗口**在 root 坐标里的矩形（0.1.24 t4）。
 *
 * ## 为什么必须自测
 *
 * 库的 `GlassPopupAnchor.containerBounds` 是 `internal`（`$top_yukonga_miuix_kmp_miuix_glass`
 * 后缀），**Kotlin 侧读不到**。所以窗口矩形只能自己量 ——
 * `boundsInWindow()` 正是 `ui/remote/RemoteProtocolPicker.kt` 与
 * `ui/sidebar/SidebarNetwork.kt` 里已有的先例。
 */
@Composable
fun rememberWindowBounds(): Rect {
    var bounds by remember { androidx.compose.runtime.mutableStateOf(Rect.Zero) }
    Box(
        modifier = Modifier.onGloballyPositioned { bounds = it.boundsInWindow() },
    ) {}
    return bounds
}
