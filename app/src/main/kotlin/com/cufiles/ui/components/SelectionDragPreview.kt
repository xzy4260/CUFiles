package com.cufiles.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.browser.CrossPaneDragHost.RowRegistration
import com.cufiles.ui.Dimens
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sin
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 坐标均相对双栏宿主。起点固定在源行，终点每帧跟随主指。 */
internal fun stackFlightPosition(start: Offset, end: Offset, progress: Float, lift: Float): Offset {
    val p = progress.coerceIn(0f, 1f)
    return start + (end - start) * p - Offset(0f, 4f * lift * p * (1f - p))
}

/** 登记矩形的左边已经扣除了列表外侧边距。 */
internal fun sourceIconCenter(bounds: Rect, density: Density): Offset = with(density) {
    Offset(bounds.left + Dimens.listItemHorizontalPadding.toPx() + Dimens.listItemIconBoxSize.toPx() / 2f, bounds.center.y)
}

/** 最多五张卡片参与动画，角标及实际投放用完整数量。 */
@Composable
internal fun SelectionDragStack(
    entries: List<RowRegistration>,
    fingerPx: Offset,
    token: Long,
    total: Int,
    originalGrab: Offset?,
    returnProgress: State<Float>,
    returning: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val tokens = SelectionDragPreviewTokens
    val shown = entries.take(tokens.MaxVisibleStack)
    val center = (shown.size - 1) / 2f
    // 只在新卡片进入时飞一次。主指移动、层数改变和第六项挤走最底层都不会重播。
    val flights = shown.mapIndexed { index, row ->
        key(token, row.entryId) {
            val flight = remember { Animatable(0f) }
            LaunchedEffect(returning) {
                if (returning) return@LaunchedEffect
                val fromHand = originalGrab != null && index == 0
                val delay = if (originalGrab == null) index * tokens.StaggerMillis else 0
                flight.animateTo(1f, tween(if (fromHand) 180 else tokens.FlightMillis, delayMillis = delay))
            }
            flight
        }
    }
    val layers = shown.mapIndexed { index, row ->
        key(token, row.entryId) {
            animateFloatAsState(index - center, tween(190), label = "stackLayer")
        }
    }
    val badge = remember(token) { Animatable(0f) }
    LaunchedEffect(token, total, returning) {
        if (returning) return@LaunchedEffect
        if (badge.value > 0f) badge.snapTo(0.82f)
        badge.animateTo(1f, tween(170, delayMillis = if (badge.value == 0f) 185 else 0))
    }
    Layout(
        modifier = modifier.clearAndSetSemantics { },
        content = {
            shown.forEach { row ->
                key(token, row.entryId) {
                    val entry = row.entry
                    DragTileVisual(
                        symbol = fileTypeSymbol(entry),
                        name = entry.name,
                        tint = fileTypeTint(entry),
                        thumbnail = com.cufiles.ui.browser.dragApkIcon(entry),
                        iconRes = fileTypeIconRes(entry),
                    )
                }
            }
            Box(
                modifier = Modifier.height(tokens.BadgeSize).widthIn(min = tokens.BadgeSize)
                    .clip(CircleShape).background(colors.primary).padding(horizontal = 3.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = total.toString(),
                    style = TextStyle(fontSize = tokens.BadgeFontSize, fontWeight = FontWeight.SemiBold, color = colors.onPrimary),
                    maxLines = 1,
                )
            }
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val tiles = children.dropLast(1).map { it.measure(loose) }
        val count = children.last().measure(loose)
        val size = IntSize(tiles.maxOf { it.width }, tiles.maxOf { it.height })
        val host = IntSize(constraints.maxWidth, constraints.maxHeight)
        val origin = selectionStackPosition(fingerPx, host, size, shown.size, this)
        val stackCenter = Offset(origin.x + size.width / 2f, origin.y + size.height / 2f)
        val shift = Offset(tokens.StackShiftX.toPx(), tokens.StackShiftY.toPx())
        val lift = 24.dp.toPx()
        layout(host.width, host.height) {
            tiles.forEachIndexed { index, tile ->
                val fromHand = originalGrab != null && index == 0 && total <= tokens.MaxVisibleStack
                val start = if (fromHand) {
                    fingerPx - requireNotNull(originalGrab) + Offset(tile.width / 2f, tile.height / 2f)
                } else shown[index].boundsInHost.center
                val icon = sourceIconCenter(shown[index].boundsInHost, this@Layout)
                val iconOffset = tokens.iconOffset(tile.width, this@Layout)
                tile.placeWithLayer(0, 0) {
                    val p = flights[index].value
                    val level = layers[index].value
                    val target = stackCenter + shift * level
                    val position = stackFlightPosition(start, target, p, if (fromHand) 0f else lift)
                    val back = returnProgress.value
                    val to = icon + Offset(iconOffset * 0.6f, 0f)
                    val at = stackFlightPosition(position, to, back, lift)
                    translationX = at.x - tile.width / 2f
                    translationY = at.y - tile.height / 2f
                    rotationZ = level * tokens.TiltStepDegrees * p * (1f - back)
                    scaleX = (if (fromHand) 1f else 0.76f + 0.24f * p) * (1f - 0.4f * back)
                    scaleY = scaleX
                    alpha = (if (fromHand) 1f else (p * 4f).coerceAtMost(1f)) * ((1f - back) * 3f).coerceIn(0f, 1f)
                }
            }
            val right = origin.x + size.width + tokens.BadgeRight.toPx() + shift.x * center / 2f
            val top = origin.y + shift.y * center - tokens.BadgeTop.toPx()
            count.placeWithLayer((right - count.width).roundToInt(), top.roundToInt()) {
                alpha = badge.value * (1f - returnProgress.value * 4f).coerceAtLeast(0f)
                scaleX = alpha
                scaleY = scaleX
            }
        }
    }
}

/**
 * 卡片居中叠放。旋转后水平方向最多多出半高 × sin(倾角)，垂直方向同理。
 * 再计入最外层的平移、角标和阴影。只限制预览，实际投放始终用手指坐标。
 */
internal fun selectionStackPosition(
    finger: Offset,
    host: IntSize,
    tile: IntSize,
    count: Int,
    density: Density,
): IntOffset = with(density) {
    val tokens = SelectionDragPreviewTokens
    val outer = (count.coerceIn(1, tokens.MaxVisibleStack) - 1) / 2f
    val sine = sin(Math.toRadians((outer * tokens.TiltStepDegrees).toDouble())).toFloat()
    val shadow = 2 * DragTileMetrics.Elevation.toPx()
    val extraX = outer * tokens.StackShiftX.toPx() + maxOf(tokens.BadgeRight.toPx(), tile.height * sine / 2 + shadow)
    val extraY = maxOf(tokens.BadgeTop.toPx(), outer * tokens.StackShiftY.toPx() + tile.width * sine / 2 + shadow)
    fun origin(point: Float, available: Int, length: Int, extra: Float): Int {
        val space = (available - length).coerceAtLeast(0)
        val inset = ceil(extra).toInt().coerceAtMost(space / 2)
        return (point - length / 2f).roundToInt().coerceIn(inset, space - inset)
    }
    IntOffset(origin(finger.x, host.width, tile.width, extraX), origin(finger.y, host.height, tile.height, extraY))
}

/** 多选拖动堆叠预览的令牌（集中声明，避免魔法数散落）。 */
object SelectionDragPreviewTokens {
    internal fun iconOffset(width: Int, density: Density): Float = with(density) {
        width / 2f - DragTileMetrics.ContentPaddingHorizontal.toPx() - DragTileMetrics.IconSize.toPx() / 2f
    }
    /** 最多显示 5 个堆叠。 */
    const val MaxVisibleStack: Int = 5
    const val FlightMillis = 320
    const val StaggerMillis = 28
    /** 相邻层之间的倾斜角度（度）。 */
    const val TiltStepDegrees: Float = 6f
    /** 相邻层水平错位。 */
    val StackShiftX = 11.dp
    /** 相邻层垂直错位，形成倾斜的阶梯堆叠。 */
    val StackShiftY = 6.dp
    /** 右上角计数角标尺寸。 */
    val BadgeSize = 22.dp
    val BadgeFontSize = 11.sp
    val BadgeRight = 10.dp
    val BadgeTop = 8.dp
}
