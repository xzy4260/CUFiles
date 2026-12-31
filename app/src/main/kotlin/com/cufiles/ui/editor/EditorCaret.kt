package com.cufiles.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** 用实际行高归一化移动距离。同一行、回车、自动折行和反向跨行走同一条连续曲线。 */
internal fun caretDuration(from: Offset, to: Offset, lineHeight: Float): Int {
    val delta = to - from
    val lines = delta.getDistance() / lineHeight.coerceAtLeast(1f)
    val vertical = (abs(delta.y) / lineHeight.coerceAtLeast(1f)).coerceAtMost(1f)
    return (78f + 26f * sqrt(lines) + 24f * vertical).toInt().coerceIn(78, 205)
}

/** 临界阻尼的解析解。位置以像素计，速度以像素/毫秒计，与屏幕刷新率无关。 */
internal class CaretMotion(start: Offset) {
    var position = start
        private set
    private var velocity = Offset.Zero
    private var target = start
    private var duration = 0f
    private var elapsed = 0f
    val moving get() = position != target

    fun aim(next: Offset, lineHeight: Float) {
        if (next == target) return
        // 连续按键在一个行高内换目标时延长减速段，避免每个字都先刹停再起步。
        val continuing = moving && next.y == target.y && abs(next.x - target.x) <= lineHeight &&
            (next.x - target.x) * (target.x - position.x) > 0f
        duration = if (continuing) 148f else caretDuration(position, next, lineHeight).toFloat()
        elapsed = 0f
        target = next
        // 同向连删保留已有速度。反向、跨行或点按时去掉偏离新路径的分量。
        val delta = next - position
        val squared = delta.getDistanceSquared()
        val projection = if (squared > 0f) (velocity.x * delta.x + velocity.y * delta.y) / squared else 0f
        velocity = delta * projection.coerceIn(0f, 7f / duration)
    }

    fun advance(millis: Float, scale: Float = 1f) {
        if (!moving) return
        val dt = if (scale > 0f) millis.coerceAtLeast(0f) / scale else duration
        elapsed += dt
        if (elapsed >= duration) {
            position = target
            velocity = Offset.Zero
            return
        }
        val omega = 7f / duration
        val decay = exp(-omega * dt)
        val error = position - target
        val slope = velocity + error * omega
        position = target + (error + slope * dt) * decay
        velocity = (velocity - slope * (omega * dt)) * decay
    }
}

/** 实际选区由输入控件维护。只动画绘制坐标，重定向时从上一帧可见位置开始。 */
@Composable
internal fun EditorCaret(modifier: Modifier, target: () -> Rect?, translation: Density.() -> Offset) {
    if (!LocalWindowInfo.current.isWindowFocused) return
    val readRect by rememberUpdatedState(target)
    val tint = MiuixTheme.colorScheme.primary
    var position by remember { mutableStateOf(Offset.Zero) }
    var height by remember { mutableFloatStateOf(0f) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val scale = coroutineContext[MotionDurationScale]
        var motion: CaretMotion? = null
        var frames: Job? = null
        var blink: Job? = null
        fun startBlink() {
            blink = launch {
                delay(600)
                while (isActive) { visible = !visible; delay(510) }
            }
        }
        snapshotFlow { readRect() }.filterNotNull().collect { next ->
            val path = motion ?: CaretMotion(next.topLeft).also { motion = it }
            path.aim(next.topLeft, next.height)
            blink?.cancel()
            visible = true
            height = next.height
            if (scale?.scaleFactor == 0f) path.advance(0f, 0f)
            position = path.position
            // 整串按键共享一条帧循环。更新目标不会取消正在等待的下一帧。
            if (frames?.isActive != true) {
                if (!path.moving) startBlink() else frames = launch {
                    var previous = System.nanoTime()
                    while (path.moving) {
                        withFrameNanos { now ->
                            path.advance((now - previous) / 1_000_000f, scale?.scaleFactor ?: 1f)
                            previous = now
                            position = path.position
                        }
                    }
                    startBlink()
                }
            }
        }
    }
    Canvas(modifier.graphicsLayer { clip = true }) {
        if (!visible || height <= 0f) return@Canvas
        val width = 1.85.dp.toPx()
        val origin = position + translation()
        val inset = height * .055f
        drawRoundRect(tint, topLeft = Offset(origin.x - width / 2, origin.y + inset),
            size = Size(width, height - inset * 2), cornerRadius = CornerRadius(width / 2))
    }
}
