package com.cufiles.ui.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Pinned editors and panes can't move behind the bar. Sample their leading edge in bar coordinates. */
private class LeadingEdge(private val layer: LayerBackdrop) : Backdrop by layer {
    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?, downscaleFactor: Float) {
        val origin = layer.backdropCoordinates ?: return
        if (coordinates == null || !coordinates.isAttached || !origin.isAttached) return
        val delta = origin.localPositionOf(coordinates).y.coerceAtMost(0f)
        translate(top = delta / downscaleFactor) {
            with(layer) { drawBackdrop(density, coordinates, layerBlock, downscaleFactor) }
        }
    }
}

@Stable
internal class ScrollHeader(private val source: LayerBackdrop?, private val color: Color, private val reveal: State<Float>,
                            private val pinned: Boolean) {
    private val sample = if (source != null && pinned) LeadingEdge(source) else source
    // Keep a WebView on the same recording layer when it crosses the top of the page.
    fun content(stableLayer: Boolean = false): Modifier =
        if (source != null && (stableLayer || reveal.value > 0f)) Modifier.layerBackdrop(source) else Modifier

    @Composable
    fun Bar(modifier: Modifier = Modifier, transparentAtRest: Boolean = false, content: @Composable () -> Unit) {
        Box(modifier.fillMaxWidth().pointerInput(Unit) {
            // This layer also prevents a tap on empty header space from reaching a row underneath.
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        }) {
            val amount = reveal.value
            if (sample != null && amount > 0f) {
                // A compact bar's title sits near the lower edge. Only fade below its baseline.
                CuProgressiveBlurTopBar(sample, modifier = Modifier.matchParentSize(),
                    fullStrengthUntil = if (pinned) .98f else .75f, edgeFadeStart = 1f, tintColor = color, reveal = amount)
            }
            val opacity = if (transparentAtRest) .28f * amount else 1f - (if (pinned) .46f else .72f) * amount
            Box(Modifier.matchParentSize().background(color.copy(alpha = opacity)))
            content()
        }
    }
}

@Composable
internal fun rememberScrollHeader(scrolled: Boolean, color: Color = MiuixTheme.colorScheme.background,
                                  pinned: Boolean = false): ScrollHeader {
    val backdrop = if (isGlassFeatureEnabled()) rememberLayerBackdrop(backgroundColor = color) else null
    val reveal = animateFloatAsState(if (scrolled && backdrop != null) 1f else 0f, Motion.stateChange(), label = "headerBlur")
    return remember(backdrop, color, reveal, pinned) { ScrollHeader(backdrop, color, reveal, pinned) }
}

/** Use top padding inside the scroll, and keep navigation and cutout insets outside it. */
@Composable
internal fun ReadingScaffold(
    title: String, onBack: () -> Unit, scrolled: Boolean,
    webView: Boolean = false,
    content: @Composable BoxScope.(top: Dp) -> Unit,
) {
    val header = rememberScrollHeader(scrolled, pinned = webView)
    Scaffold(containerColor = MiuixTheme.colorScheme.background, topBar = {
        header.Bar {
            SmallTopAppBar(title = title, color = Color.Transparent, navigationIcon = {
                IconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回") }
            })
        }
    }) { padding ->
        val top = padding.calculateTopPadding()
        Box(Modifier.fillMaxSize().padding(top = if (webView) top else 0.dp, bottom = padding.calculateBottomPadding())
            .then(header.content(stableLayer = webView))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).consumeWindowInsets(padding),
            contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
            content(if (webView) 0.dp else top)
        }
    }
}
