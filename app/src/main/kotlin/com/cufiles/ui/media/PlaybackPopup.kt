package com.cufiles.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.glass.BackdropReleaseDelayMillis
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
internal fun MediaLoadingIndicator(size: Dp, color: Color = MiuixTheme.colorScheme.primary) {
    InfiniteProgressIndicator(size = size, color = color,
        modifier = Modifier.semantics { contentDescription = "加载中" })
}

/** Avoid flashing the spinner when a local frame is ready immediately. */
@Composable
internal fun Buffering(loading: Boolean, content: @Composable () -> Unit) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(loading) {
        if (loading) delay(Motion.LoadingBarDelay)
        visible = loading
    }
    AnimatedVisibility(visible, enter = fadeIn() + scaleIn(initialScale = .8f),
        exit = fadeOut(Motion.standard(120)) + scaleOut(targetScale = .9f)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            MediaLoadingIndicator(30.dp, Color.White)
            content()
        }
    }
}

internal enum class Adjustment { VOLUME, SPEED }

@Stable
internal class PlaybackPopupState {
    var visible by mutableStateOf(false)
        private set
    var kind by mutableStateOf(Adjustment.VOLUME)
        private set
    private var volume by mutableStateOf(Rect.Zero)
    private var speed by mutableStateOf(Rect.Zero)
    val bounds get() = if (kind == Adjustment.VOLUME) volume else speed

    fun anchor(type: Adjustment) = Modifier.onGloballyPositioned {
        if (type == Adjustment.VOLUME) volume = it.boundsInWindow() else speed = it.boundsInWindow()
    }
    fun open(type: Adjustment) { kind = type; visible = true }
    fun close() { visible = false }
}

internal fun speedLabel(value: Float): String = "${value.toString().removeSuffix(".0")}×"

@Composable
internal fun BoxScope.PlaybackPopup(state: PlaybackPopupState, session: VideoSession) {
    val host = LocalCuGlassMenuBackdropHost.current
    val token = remember { Any() }
    LaunchedEffect(state.visible, host) {
        if (state.visible) host?.request(token)
        else { delay(BackdropReleaseDelayMillis); host?.release(token) }
    }
    DisposableEffect(host) { onDispose { host?.release(token) } }
    val volume = state.kind == Adjustment.VOLUME
    val colors = MiuixTheme.colorScheme
    GlassPopup(
        show = state.visible, onDismissRequest = state::close, anchorBounds = state.bounds,
        backdrop = host?.backdrop, horizontalAlignment = if (volume) Alignment.Start else Alignment.End,
        sizing = GlassPopupSizing(minWidth = 280.dp, maxWidth = 320.dp),
        visuals = GlassPopupDefaults.visuals(containerColor = colors.surfaceContainer),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
    ) {
        val label = if (volume) "视频音量" else "播放速度"
        val value = if (volume) session.volumePercent.toFloat() else session.speed
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CuIcon(if (volume) MiuixIcons.Symbol.VolumeHigh else MiuixIcons.Symbol.PlaybackSpeed,
                null, size = 20.dp, tint = colors.onSurface)
            Spacer(Modifier.width(8.dp))
            Text(label, style = MiuixTheme.textStyles.body1, modifier = Modifier.weight(1f))
            Text(if (volume) "${session.volumePercent}%" else speedLabel(value),
                color = colors.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            IconButton(onClick = { if (volume) session.setLevel(100) else session.speed(1f) },
                enabled = state.visible, minWidth = 40.dp, minHeight = 42.dp) {
                CuIcon(MiuixIcons.Symbol.Reset, "恢复默认$label", size = 19.dp, tint = colors.onSurface)
            }
        }
        Slider(
            value = value, valueRange = if (volume) 0f..200f else .25f..8f,
            onValueChange = { v ->
                if (state.visible) {
                    if (volume) session.setLevel(v.roundToInt())
                    else session.speed((v * 4f).roundToInt() / 4f)
                }
            },
            enabled = state.visible, height = 27.dp,
            keyPoints = if (volume) listOf(100f) else listOf(1f, 2f, 4f),
            showKeyPoints = true, magnetThreshold = .012f,
            hapticEffect = SliderDefaults.SliderHapticEffect.None,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                .semantics { contentDescription = "调节$label" },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val ticks = if (volume) listOf("0%", "100%", "200%") else listOf("0.25×", "8×")
            for (tick in ticks) Text(tick, style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
        }
    }
}
