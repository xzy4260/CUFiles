package com.cufiles.ui.components

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect

/**
 * 应用内选区浮层的**请求槽**（0.1.24 t4）。
 *
 * ## 为什么单独一个类（而不是把 `MutableState` 散在 Host 里）
 *
 * [CuTextToolbar] 是**非 Composable** 的普通对象，而浮层要靠**组合**读它。
 * 两者之间唯一的桥就是这个槽：toolbar 只写、Host 只读。
 *
 * 把它抽出来还有一个好处：**它可以被单测直接驱动** ——
 * 不需要组合、不需要设备，就能验证"show 之后读得到、hide 之后读不到"
 * 这条时序（这是"两套菜单不共存"的另一半判据）。
 */
@Stable
class CuSelectionRequests {

    /** 当前挂起的请求；`null` = 没有浮层。 */
    var current: CuSelectionRequest? by mutableStateOf(null)
        private set

    /** 挂起一次请求。 */
    fun show(request: CuSelectionRequest) {
        current = request
    }

    /** 收起浮层。幂等。 */
    fun clear() {
        current = null
    }

    /** 浮层当前是否可见。 */
    val isShown: Boolean get() = current != null
}

/**
 * **浮层位置的几何**（纯函数，0.1.24 t4）。
 *
 * ## 规则（可判定，下一个人可逐条验证）
 *
 * 输入是库给的**选区矩形**（root 坐标）与**窗口矩形**，输出是浮层左上角。
 *
 * 1. **水平**：浮层中心对齐选区中心，随后**夹在窗口内**：
 *    `x = clamp(selectionCenterX - w/2, windowLeft + margin, windowRight - margin - w)`
 * 2. **垂直 · 首选上方**：浮层底边贴在选区顶边之上 `gap` 处
 *    （手指在下方，选区手柄在下方，浮层在上方最不容易被遮）。
 * 3. **垂直 · 放不下就翻到下方**：若上方放不下（会越过窗口顶边 + margin），
 *    改贴选区底边之下 `gap` 处。
 * 4. **两侧都放不下**（选区几乎占满全屏）：**贴窗口顶边 + margin**，
 *    而不是消失或被裁一半 —— 浮层必须永远完整可见。
 *
 * 全部数值取 [CuSelectionToolbarMetrics]（单一真值源）。
 *
 * @param selection 选区矩形（root 坐标）。
 * @param window 窗口矩形（root 坐标）。
 * @param panelSize 浮层自身尺寸。
 * @param margin 浮层与窗口边缘的最小距离。
 * @param gap 浮层与选区之间的竖向间隙。
 * @return 浮层左上角（root 坐标）。**保证整个浮层在 [window] 内**（当窗口够大时）。
 */
fun cuSelectionToolbarOffset(
    selection: Rect,
    window: Rect,
    panelSize: androidx.compose.ui.geometry.Size,
    margin: Float,
    gap: Float,
): androidx.compose.ui.geometry.Offset {
    val width = panelSize.width
    val height = panelSize.height

    // ── 水平：中心对齐 + 夹在窗口内 ────────────────────────────────────
    val minX = window.left + margin
    val maxX = window.right - margin - width
    val centered = selection.center.x - width / 2f
    // 窗口比浮层还窄时 maxX < minX，此时 `coerceIn` 会抛；退化为贴左边。
    val x = if (maxX >= minX) centered.coerceIn(minX, maxX) else minX

    // ── 垂直：上方优先，放不下翻下方，两侧都放不下贴顶 ──────────────────
    val above = selection.top - gap - height
    val below = selection.bottom + gap
    val minY = window.top + margin
    val maxY = window.bottom - margin - height
    val y = when {
        above >= minY -> above
        below <= maxY -> below
        else -> minY
    }
    return androidx.compose.ui.geometry.Offset(x, y)
}
