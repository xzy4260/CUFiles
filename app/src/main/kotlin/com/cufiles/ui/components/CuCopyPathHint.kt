package com.cufiles.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.cufiles.theme.CuCopyPathHintTokens
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.material.GlassShape
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt
import kotlin.random.Random

/** 一次「已复制文件路径」小提示的触发数据。 */
internal data class CuCopyPathHint(
    val id: Long,
    val anchor: Rect,
    /** 三个独立 [0,1) 随机数：L 形区域面积加权选择 + 区域内 X/Y 坐标。 */
    val randomA: Float,
    val randomB: Float,
    val randomC: Float,
)

/**
 * 顶栏笔图标长按复制路径后的专属小提示状态（0.1.67，0.1.69 改为 L 形区域完全随机）。
 */
@Stable
class CuCopyPathHintState {
    internal var current by mutableStateOf<CuCopyPathHint?>(null)
        private set
    private var nextId = 0L

    /** 在 [anchor]（笔图标的 window 矩形）左/下 L 形区域内随机位置显示一次。 */
    fun show(anchor: Rect, random: Random = Random.Default) {
        current = CuCopyPathHint(
            id = ++nextId,
            anchor = anchor,
            randomA = random.nextFloat(),
            randomB = random.nextFloat(),
            randomC = random.nextFloat(),
        )
    }

    internal fun dismiss(id: Long) {
        if (current?.id == id) current = null
    }
}

/**
 * 计算小提示**左上角**在窗口里的落点（纯函数，可单测）。
 *
 * 0.1.69 用户要求：「在它的左侧和下侧形成的 L 状内完全随机位置显示，必须划定范围！
 * 必须随机，不要固定两个位置随机，在这个范围内随机」；0.1.70 追加：「左下 L 范围过大，
 * 要求在离那个笔极近的位置」。
 *
 * 因此 L 形收紧为紧贴笔图标的两条**窄带**（按提示实际边缘计，不是从图标向外画一大块）：
 *
 * ```text
 *             ┌──── 左臂：提示右沿距图标左沿 ∈ [gap, gap + nearGap]
 *             │       竖直方向从图标上沿延伸到图标底边以下 10dp
 *        ┌────┴────┐
 *        │  hint   │  ← 宽度可变，始终紧贴图标左侧
 *        └─────────┘  ┌───────┐
 *                     │  pen  │
 *                     └───────┘
 *                     ┌────────────── 下臂：提示上沿距图标下沿 ∈ [gap, gap + nearGap]
 *                     │   hint       （x 从图标左侧一直延伸到图标右沿）
 *                     └──────────────
 * ```
 *
 * - 左臂矩形：`x ∈ [icon.left - gap - width - nearGap, icon.left - gap - width]`，
 *   `y ∈ [icon.top, icon.bottom + gap + nearGap]`；
 * - 下臂矩形：`x ∈ [左臂右界, icon.right - width]`，
 *   `y ∈ [icon.bottom + gap, icon.bottom + gap + nearGap]`；
 * - 两臂在 x 上不重叠；按面积加权用 `randomA` 选臂，再用 `randomB/randomC` 在选中
 *   矩形内均匀取 X/Y ⇒ 整个 L 形面积上的连续均匀随机（不是两个固定点二选一）；
 * - 提示矩形永不压住图标、不越过图标右沿、不高于图标上沿；边缘离图标的距离始终只有
 *   2..4dp（默认 420dpi 下约 5..26px），不再出现远距离落点。
 */
internal fun cuCopyPathHintPosition(
    anchor: Rect,
    popupSize: IntSize,
    windowSize: IntSize,
    randomA: Float,
    randomB: Float,
    randomC: Float,
    gapPx: Float,
    nearGapPx: Float,
    marginPx: Float,
): IntOffset {
    val ra = randomA.coerceIn(0f, 1f)
    val rb = randomB.coerceIn(0f, 1f)
    val rc = randomC.coerceIn(0f, 1f)

    val maxLeftEdge = windowSize.width - popupSize.width - marginPx
    val maxBottomEdge = windowSize.height - popupSize.height - marginPx

    // ── 左臂（提示紧贴笔图标左侧；提示右边距图标左边只允许 gap..gap+nearGap）──
    val leftMaxX = (anchor.left - gapPx - popupSize.width)
        .coerceAtMost(maxLeftEdge.toFloat())
    val leftMinX = (leftMaxX - nearGapPx).coerceAtLeast(marginPx)
    val leftMinY = anchor.top.coerceAtLeast(marginPx)
    val leftMaxY = (anchor.bottom + gapPx + nearGapPx)
        .coerceAtMost(maxBottomEdge.toFloat())
    val leftW = (leftMaxX - leftMinX).coerceAtLeast(0f)
    val leftH = (leftMaxY - leftMinY).coerceAtLeast(0f)
    val leftArea = leftW * leftH

    // ── 下臂（提示紧贴笔图标下方；提示上沿距图标下沿只允许 gap..gap+nearGap）──
    // x 从左臂右界延伸到图标右沿（与左臂 x 不重叠，面积加权不重复计数）。
    val bottomMinX = leftMaxX.coerceAtLeast(marginPx)
    val bottomMaxX = (anchor.right - popupSize.width).coerceAtMost(maxLeftEdge.toFloat())
    val bottomMinY = (anchor.bottom + gapPx).coerceAtLeast(marginPx)
    val bottomMaxY = (anchor.bottom + gapPx + nearGapPx)
        .coerceAtMost(maxBottomEdge.toFloat())
    val bottomW = (bottomMaxX - bottomMinX).coerceAtLeast(0f)
    val bottomH = (bottomMaxY - bottomMinY).coerceAtLeast(0f)
    val bottomArea = bottomW * bottomH

    val totalArea = leftArea + bottomArea
    if (totalArea <= 0f) {
        // 极端窄窗兜底：夹到安全边距内（正常手机尺寸不会走到这里）。
        return IntOffset(
            x = leftMinX.coerceIn(marginPx, maxLeftEdge.coerceAtLeast(marginPx)).roundToInt(),
            y = leftMinY.coerceIn(marginPx, maxBottomEdge.coerceAtLeast(marginPx)).roundToInt(),
        )
    }

    val pick = ra * totalArea
    return if (pick < leftArea) {
        IntOffset(
            x = (leftMinX + rb * leftW).roundToInt(),
            y = (leftMinY + rc * leftH).roundToInt(),
        )
    } else {
        IntOffset(
            x = (bottomMinX + rb * bottomW).roundToInt(),
            y = (bottomMinY + rc * bottomH).roundToInt(),
        )
    }
}

/**
 * 专属小提示宿主：`Popup` 画在窗口层，不随父布局裁剪，也不占用布局高度。
 *
 * 0.1.68：24dp 高 / 12dp 圆角胶囊；0.1.69：落点改为笔图标左/下 L 形区域内完全随机；
 * 0.1.70：L 形收紧为紧贴图标边缘的窄带（边缘距离仅 2..4dp）。
 */
@Composable
fun CuCopyPathHintHost(state: CuCopyPathHintState, message: String = CuCopyPathHintTokens.Text) {
    val hint = state.current ?: return
    val density = LocalDensity.current
    val t = CuCopyPathHintTokens

    val gapPx = with(density) { t.Gap.toPx() }
    val nearGapPx = with(density) { t.NearGap.toPx() }
    val marginPx = with(density) { t.EdgeMargin.toPx() }

    val progress = remember(hint.id) { Animatable(0f) }
    LaunchedEffect(hint.id) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(t.EnterMillis.toInt()))
        delay(t.VisibleMillis)
        progress.animateTo(0f, tween(t.ExitMillis.toInt()))
        state.dismiss(hint.id)
    }

    val shape: Shape = remember { GlassShape(t.Corner) }
    val shadow = remember {
        Shadow(
            radius = t.ShadowRadius,
            color = t.ShadowColor,
            offset = DpOffset(0.dp, t.ShadowOffsetY),
            alpha = t.ShadowAlpha,
        )
    }
    val positionProvider = remember(
        hint.id,
        hint.anchor,
        hint.randomA,
        hint.randomB,
        hint.randomC,
        density,
    ) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = cuCopyPathHintPosition(
                anchor = hint.anchor,
                popupSize = popupContentSize,
                windowSize = windowSize,
                randomA = hint.randomA,
                randomB = hint.randomB,
                randomC = hint.randomC,
                gapPx = gapPx,
                nearGapPx = nearGapPx,
                marginPx = marginPx,
            )
        }
    }

    Popup(
        popupPositionProvider = positionProvider,
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    val p = progress.value
                    alpha = p
                    val scale = t.EnterScale + (1f - t.EnterScale) * p
                    scaleX = scale
                    scaleY = scale
                    transformOrigin = TransformOrigin(0.5f, 0.5f)
                }
                .dropShadow(shape = shape, shadow = shadow)
                .background(t.Background, shape)
                .height(t.Height)
                .padding(horizontal = t.PaddingH),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = message,
                color = t.Content,
                style = MiuixTheme.textStyles.body2.copy(
                    fontSize = t.TextSize,
                    lineHeight = t.TextLine,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
            )
        }
    }
}
