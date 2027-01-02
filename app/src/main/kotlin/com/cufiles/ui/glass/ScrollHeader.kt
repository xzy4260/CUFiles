package com.cufiles.ui.glass

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Density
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

/** WebView and editor content starts below its controls. Sample it once, in the bar's coordinates. */
private class ViewportEdge(private val layer: LayerBackdrop) : Backdrop by layer {
    override fun DrawScope.drawBackdrop(density: Density, coordinates: LayoutCoordinates?,
        layerBlock: (GraphicsLayerScope.() -> Unit)?, downscaleFactor: Float) {
        val origin = layer.backdropCoordinates ?: return
        if (coordinates == null || !coordinates.isAttached || !origin.isAttached) return
        val delta = origin.localPositionOf(coordinates).y.coerceAtMost(0f)
        translate(top = delta / downscaleFactor.coerceAtLeast(1f)) {
            with(layer) { drawBackdrop(density, coordinates, layerBlock, downscaleFactor) }
        }
    }
}

@Stable
internal class ScrollHeader(private val source: LayerBackdrop?, private val color: Color, private val reveal: State<Float>,
                            private val pinned: Boolean) {
    private val sample = if (source != null && pinned) ViewportEdge(source) else source
    // Keep a WebView on the same recording layer when it crosses the top of the page.
    fun content(stableLayer: Boolean = false): Modifier =
        if (source != null && (stableLayer || reveal.value > 0f)) Modifier.layerBackdrop(source) else Modifier

    @Composable
    fun Bar(modifier: Modifier = Modifier, html: Boolean = false, content: @Composable () -> Unit) {
        Box(modifier.fillMaxWidth().pointerInput(Unit) {
            // This layer also prevents a tap on empty header space from reaching a row underneath.
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        }) {
            if (reveal.value > 0f) {
                // Settings draws a 64dp blur behind its 52dp collapsed toolbar. Extend only the
                // rendering, so the bottom 12dp remain part of the scrollable hit area.
                val band = if (sample == null || pinned) Modifier.matchParentSize() else Modifier.matchParentSize().layout { child, size ->
                    val height = size.maxHeight + 12.dp.roundToPx()
                    val layer = child.measure(size.copy(minHeight = height, maxHeight = height))
                    layout(size.maxWidth, size.maxHeight) { layer.place(0, 0) }
                }
                CuProgressiveBlurTopBar(sample, fallbackColor = color, modifier = band, reveal = reveal.value,
                    fixedViewport = pinned)
            }
            // HTML controls its own colors. Contrast the foreground against the actual blurred page
            // without dimming the backdrop or reading WebView pixels back to the CPU.
            val invertInk = if (html && source != null && color.luminance() > .5f) remember {
                ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
                    -1f, 0f, 0f, 0f, 255f,
                    0f, -1f, 0f, 0f, 255f,
                    0f, 0f, -1f, 0f, 255f,
                    0f, 0f, 0f, 1f, 0f,
                )))
            } else null
            val foreground = if (html && source != null && reveal.value > 0f) Modifier.graphicsLayer {
                blendMode = BlendMode.Difference
                colorFilter = invertInk
            } else Modifier
            Box(foreground.fillMaxWidth()) { content() }
        }
    }
}

@Composable
internal fun rememberScrollHeader(scrolled: Boolean, color: Color = MiuixTheme.colorScheme.background,
                                  pinned: Boolean = false): ScrollHeader {
    val backdrop = if (isGlassFeatureEnabled()) rememberLayerBackdrop(backgroundColor = color) else null
    val reveal = animateFloatAsState(if (scrolled) 1f else 0f, Motion.stateChange(), label = "headerBlur")
    return remember(backdrop, color, reveal, pinned) { ScrollHeader(backdrop, color, reveal, pinned) }
}

/** WebView owns its viewport and handles scroll events internally. */
@Composable
internal fun WebPreviewScaffold(
    title: String, onBack: () -> Unit, scrolled: Boolean,
    content: @Composable () -> Unit,
) {
    val header = rememberScrollHeader(scrolled, pinned = true)
    Scaffold(containerColor = MiuixTheme.colorScheme.background, topBar = {
        header.Bar(modifier = Modifier.statusBarsPadding(), html = true) {
            SmallTopAppBar(title = title, color = Color.Transparent, defaultWindowInsetsPadding = false, navigationIcon = {
                IconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回") }
            })
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).then(header.content(stableLayer = true))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).consumeWindowInsets(padding),
            contentAlignment = androidx.compose.ui.Alignment.TopCenter) {
            content()
        }
    }
}
