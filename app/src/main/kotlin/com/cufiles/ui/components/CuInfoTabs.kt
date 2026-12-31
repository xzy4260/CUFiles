package com.cufiles.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.utils.springAnimateToPage

/** 保留库的页签语义、字重和触摸反馈，仅用跟手的弹簧替换线性指示器。 */
@Composable
internal fun CuInfoTabs(labels: List<String>, pager: PagerState, height: Dp = 44.dp) {
    val colors = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val selected by remember(pager) { derivedStateOf { pager.targetPage } }
    if (com.cufiles.ui.glass.isGlassFeatureEnabled()) {
        // A resting in-flow track, not a second recording of the sheet or its scrim.
        GlassSegmentedTabRow(tabs = labels, selectedIndex = selected,
            onSelect = { index -> if (index != pager.targetPage) scope.launch { pager.springAnimateToPage(index) } },
            backdrop = rememberLayerBackdrop(), surfaceAlpha = 0f, shadow = null,
            height = height, modifier = Modifier.fillMaxWidth())
        return
    }
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    val position = remember(pager) { Animatable(pager.currentPage.toFloat()) }
    LaunchedEffect(selected, dragging) {
        if (dragging) {
            snapshotFlow { pager.currentPage + pager.currentPageOffsetFraction }.collect { position.snapTo(it) }
        } else {
            position.animateTo(selected.toFloat(), Motion.folme(damping = .76f, response = .32f))
        }
    }
    val fill = if (colors.surface.luminance() < .5f) colors.onSurface.copy(alpha = .16f) else colors.surfaceContainer
    val track = colors.onSurface.copy(alpha = .065f)
    val radius = 13.dp
    val gap = 5.dp
    TabRowWithContour(
        tabs = labels, selectedTabIndex = selected,
        onTabSelected = { index ->
            if (index != pager.targetPage) scope.launch {
                pager.animateScrollToPage(index, animationSpec = Motion.standard(Motion.ContentFade))
            }
        },
        maxWidth = 600.dp, minWidth = 1.dp, height = height, cornerRadius = radius, itemSpacing = gap,
        modifier = Modifier.fillMaxWidth().drawBehind {
            val pad = gap.roundToPx().toFloat()
            val width = (size.width - pad * (labels.size + 1)) / labels.size
            val step = width + pad
            val index = if (layoutDirection == LayoutDirection.Rtl) labels.lastIndex - position.value else position.value
            val bounce = 3.dp.toPx()
            val left = pad + (index * step).coerceIn(-bounce, labels.lastIndex * step + bounce)
            drawRoundRect(track, cornerRadius = CornerRadius((radius + gap).toPx()))
            drawRoundRect(fill, Offset(left, pad), Size(width, size.height - 2 * pad), CornerRadius(radius.toPx()))
        },
        colors = TabRowDefaults.tabRowColors(backgroundColor = Color.Transparent, selectedBackgroundColor = Color.Transparent,
            contentColor = colors.onSurface.copy(alpha = .72f), selectedContentColor = colors.onSurface),
    )
}
