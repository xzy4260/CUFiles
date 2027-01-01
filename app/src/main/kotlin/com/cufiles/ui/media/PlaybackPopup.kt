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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.glass.CuGlassMenuEntry
import com.cufiles.ui.glass.CuGlassMenuRegistrar
import com.cufiles.ui.glass.CuGlassMenuTrigger
import com.cufiles.ui.glass.CuGlassMorphPanel
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.rememberCuGlassMenuTriggerState
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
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

internal enum class Adjustment(val title: String) { VOLUME("视频音量"), SPEED("播放速度") }

@Stable
internal class PlaybackPopupState {
    val menus = mutableStateMapOf<Any, CuGlassMenuEntry>()
    var active by mutableStateOf<Adjustment?>(null)
    val visible get() = active != null
    fun close() { active = null }
}

private fun speedLabel(value: Float): String = "${value.toString().removeSuffix(".0")}×"

@Composable
internal fun PlaybackAdjustment(kind: Adjustment, popup: PlaybackPopupState, session: VideoSession, touch: () -> Unit) {
    val trigger = rememberCuGlassMenuTriggerState()
    val host = LocalCuGlassMenuBackdropHost.current
    val expanded = popup.active == kind
    val volume = kind == Adjustment.VOLUME
    val label = kind.title
    fun dismiss() { if (popup.active == kind) popup.close() }

    // The resting button and its moving copy must stay identical, including after a slider change.
    val button: @Composable () -> Unit = {
        if (volume) {
            val icon = when {
                session.volumePercent == 0 -> MiuixIcons.Symbol.VolumeOff
                session.volumePercent < 50 -> MiuixIcons.Symbol.VolumeLow
                else -> MiuixIcons.Symbol.VolumeHigh
            }
            CuIcon(icon, null, size = 24.dp, tint = Color.White)
        } else {
            Text(speedLabel(session.speed), color = Color.White, fontSize = 15.sp, maxLines = 1)
        }
    }
    CuGlassMenuTrigger(
        state = trigger, expanded = expanded, size = 48.dp,
        modifier = Modifier.width(if (volume) 46.dp else 58.dp).semantics {
            contentDescription = label
            stateDescription = if (volume) "${session.volumePercent}%" else speedLabel(session.speed)
        },
        onExpandedChange = { open ->
            touch()
            if (open) popup.active = kind else dismiss()
        },
        content = button,
    )
    CuGlassMenuRegistrar(trigger, expanded, ::dismiss, host) {
        CuGlassMorphPanel(
            modifier = Modifier, state = trigger, show = expanded, onDismissRequest = ::dismiss,
            backdrop = host?.backdrop, anchorContent = button, anchorAlpha = 0f,
            horizontalAlignment = if (volume) Alignment.Start else Alignment.End,
            sizing = GlassPopupSizing(minWidth = 280.dp, maxWidth = 320.dp),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        ) {
            AdjustmentSlider(kind, session, expanded)
        }
    }
}

@Composable
private fun AdjustmentSlider(kind: Adjustment, session: VideoSession, enabled: Boolean) {
    val volume = kind == Adjustment.VOLUME
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        val label = kind.title
        val value = if (volume) session.volumePercent.toFloat() else session.speed
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CuIcon(if (volume) MiuixIcons.Symbol.VolumeHigh else MiuixIcons.Symbol.PlaybackSpeed,
                null, size = 20.dp, tint = colors.onSurface)
            Spacer(Modifier.width(8.dp))
            Text(label, style = MiuixTheme.textStyles.body1, modifier = Modifier.weight(1f))
            Text(if (volume) "${session.volumePercent}%" else speedLabel(value),
                color = colors.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
            IconButton(onClick = { if (volume) session.setLevel(100) else session.speed(1f) },
                enabled = enabled, minWidth = 40.dp, minHeight = 42.dp) {
                CuIcon(MiuixIcons.Symbol.Reset, "恢复默认$label", size = 19.dp, tint = colors.onSurface)
            }
        }
        Slider(
            value = value, valueRange = if (volume) 0f..200f else .25f..8f,
            onValueChange = { v ->
                if (enabled) {
                    if (volume) session.setLevel(v.roundToInt())
                    else session.speed((v * 4f).roundToInt() / 4f)
                }
            },
            enabled = enabled, height = 27.dp,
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
