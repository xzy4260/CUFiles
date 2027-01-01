package com.cufiles.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.FitToScreen
import kotlin.math.abs
import kotlin.math.roundToInt

@Stable
internal class VideoViewport(private val scope: CoroutineScope) {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var touching by mutableStateOf(false)
        private set
    private var resetJob: Job? = null

    fun reset() {
        resetJob?.cancel()
        val from = scale
        val start = offset
        resetJob = scope.launch {
            animate(0f, 1f, animationSpec = Motion.folme(damping = .96f, response = .32f)) { fraction, _ ->
                val remaining = 1f - fraction.coerceIn(0f, 1f)
                scale = 1f + (from - 1f) * remaining
                offset = start * remaining
            }
        }
    }

    private fun transform(focus: Offset, pan: Offset, factor: Float, frame: Size, window: Size) {
        if (!factor.isFinite() || !focus.x.isFinite() || !focus.y.isFinite()) return
        val next = (scale * factor).coerceIn(.5f, 5f)
        val pivot = focus - Offset(window.width / 2f, window.height / 2f)
        val target = pivot + (offset - pivot) * (next / scale) + pan
        val limitX = ((frame.width * next - window.width) / 2f).coerceAtLeast(0f)
        val limitY = ((frame.height * next - window.height) / 2f).coerceAtLeast(0f)
        scale = next
        offset = Offset(target.x.coerceIn(-limitX, limitX), target.y.coerceIn(-limitY, limitY))
    }

    fun gestures(frame: Size, window: Size): Modifier = Modifier.pointerInput(this, frame, window) {
        transform(Offset.Zero, Offset.Zero, 1f, frame, window)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var captured = false
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.size >= 2 || (scale > 1f && pressed.size == 1 &&
                            (pressed[0].position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                        if (!captured) {
                            captured = true
                            resetJob?.cancel()
                            touching = true
                        }
                    }
                    if (captured) {
                        if (pressed.isNotEmpty()) {
                            transform(event.calculateCentroid(useCurrent = false), event.calculatePan(),
                                event.calculateZoom(), frame, window)
                        }
                        // Claim the gesture before tap/double-tap detection sees the second pointer.
                        event.changes.forEach { it.consume() }
                    }
                } while (pressed.isNotEmpty())
            } finally {
                touching = false
                if (captured && abs(scale - 1f) < .035f) reset()
            }
        }
    }
}

@Composable
internal fun BoxScope.RestoreVideo(viewport: VideoViewport, chrome: Boolean) {
    val changed by remember(viewport) { derivedStateOf { abs(viewport.scale - 1f) > .001f } }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(changed, viewport.touching) {
        expanded = changed
        if (!viewport.touching) { delay(1700); expanded = false }
    }
    val opacity by animateFloatAsState(if (expanded || chrome) 1f else .46f, Motion.standard(240), label = "restoreOpacity")
    AnimatedVisibility(changed, modifier = Modifier.align(Alignment.TopEnd)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
        .padding(top = 64.dp, end = 12.dp).graphicsLayer { alpha = opacity },
        enter = fadeIn() + scaleIn(Motion.slotActivate(), initialScale = .72f),
        exit = fadeOut() + scaleOut(targetScale = .8f)) {
        IconButton(onClick = viewport::reset, enabled = !viewport.touching, minWidth = 42.dp, minHeight = 42.dp,
            backgroundColor = Color.Black.copy(alpha = .52f), cornerRadius = 22.dp) {
            Row(Modifier.padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                CuIcon(MiuixIcons.Symbol.FitToScreen, "恢复原始比例", size = 20.dp, tint = Color.White)
                AnimatedVisibility(expanded) {
                    Text("${(viewport.scale * 100).roundToInt()}% · 复位", fontSize = 12.sp, color = Color.White,
                        modifier = Modifier.padding(start = 6.dp), maxLines = 1)
                }
            }
        }
    }
}
