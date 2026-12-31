package com.cufiles.ui.editor

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.cufiles.ui.Dimens

/** 系统栏已经由页面处理，键盘只占用超出导航栏的部分。 */
internal fun editorImeBottom(ime: Int, systemBars: Int) = (ime - systemBars).coerceAtLeast(0)

internal fun imeLift(caretBottom: Float?, scroll: Int, height: Int, covered: Int): Int {
    if (caretBottom == null || covered <= 0) return 0
    return (caretBottom.toInt() - scroll - (height - covered)).coerceIn(0, covered)
}

/** 动画进行时保留两端中较大的正文视口，额外被覆盖的部分仅在图层里裁剪。 */
internal fun measuredImeBottom(current: Int, source: Int, target: Int): Int =
    if (current == target || source == target) current else minOf(source, target, current)

@Stable
internal class EditorIme(
    density: Density, ime: WindowInsets, bars: WindowInsets, source: WindowInsets, target: WindowInsets,
) {
    val bottom by derivedStateOf(structuralEqualityPolicy()) {
        editorImeBottom(ime.getBottom(density), bars.getBottom(density))
    }
    val reserved by derivedStateOf(structuralEqualityPolicy()) {
        val nav = bars.getBottom(density)
        measuredImeBottom(bottom, editorImeBottom(source.getBottom(density), nav),
            editorImeBottom(target.getBottom(density), nav))
    }
    val covered get() = bottom - reserved
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberEditorIme(): EditorIme {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val bars = WindowInsets.systemBars
    val source = if (Build.VERSION.SDK_INT >= 30) WindowInsets.imeAnimationSource else ime
    val target = if (Build.VERSION.SDK_INT >= 30) WindowInsets.imeAnimationTarget else ime
    return remember(density, ime, bars, source, target) { EditorIme(density, ime, bars, source, target) }
}

internal data class EditorClip(val covered: Int) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val bottom = (size.height - covered).coerceAtLeast(0f)
        val radius = minOf(with(density) { Dimens.paneCardCornerRadius.toPx() }, bottom / 2, size.width / 2)
        return Outline.Rounded(RoundRect(0f, 0f, size.width, bottom, radius, radius))
    }
}
