package com.cufiles.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.progressiveBlur
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported

/** 模糊只改变清晰度。纯色仅用于没有可用采样层的页面。 */
@Composable
internal fun CuProgressiveBlurTopBar(
    backdrop: Backdrop?,
    fallbackColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 64.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
    fullStrengthUntil: Float = 0f,
    pinned: Boolean = false,
    reveal: Float = 1f,
) {
    val area = modifier.fillMaxWidth().height(height).graphicsLayer { alpha = reveal.coerceIn(0f, 1f) }
    if (backdrop == null || !isRenderEffectSupported()) {
        Box(area.background(fallbackColor))
        return
    }

    // 固定视口的第一行本身仍在顶栏下方可见，整条采样带都要柔化，避免边缘重复显示文字。
    val progressive = !pinned && isRuntimeShaderSupported()
    val gradient = remember(progressive, fullStrengthUntil) {
        if (progressive) ProgressiveBlur(angle = 90f, startFraction = fullStrengthUntil, endFraction = 1f) else null
    }
    val radius = with(LocalDensity.current) { (if (pinned) 20.dp else 14.dp).toPx() }
    val effects: BackdropEffectScope.() -> Unit = remember(gradient, radius) {
        {
            if (gradient == null) blur(radiusX = radius, radiusY = radius)
            else progressiveBlur(radiusX = radius, radiusY = radius, gradient = gradient)
        }
    }
    Box(area.drawBackdrop(backdrop = backdrop, shape = { RectangleShape }, effects = effects,
        progressiveGradient = gradient))
}
