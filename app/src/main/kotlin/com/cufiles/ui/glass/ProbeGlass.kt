package com.cufiles.ui.glass

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun BoxScope.ProbePanel(show: Boolean, anchor: GlassPopupAnchor) {
    GlassTransformPopup(
        show = show,
        onDismissRequest = {},
        anchor = anchor,
        backdrop = null,
        anchorContent = { },
        sizing = GlassPopupSizing(
            minWidth = GlassPopupDefaults.MinWidth,
            maxWidth = GlassPopupDefaults.MaxWidth,
            maxHeight = GlassPopupDefaults.MaxHeight,
            safeMargin = GlassPopupDefaults.SafeMargin,
        ),
        visuals = GlassPopupDefaults.visuals(containerColor = MiuixTheme.colorScheme.surfaceContainer),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp),
    ) {
        androidx.compose.foundation.layout.Box(modifier = androidx.compose.ui.Modifier.dp0()) { }
    }
}

private fun androidx.compose.ui.Modifier.dp0(): androidx.compose.ui.Modifier = this

@Composable
fun ProbeAnchorHost() {
    val anchor = rememberGlassPopupAnchor()
    androidx.compose.foundation.layout.Box(
        modifier = androidx.compose.ui.Modifier.glassPopupAnchor(anchor, cornerRadius = 22.dp, floating = false),
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = androidx.compose.ui.Modifier.glassPopupAnchorContent(anchor),
        ) { }
    }
    // 引用更高的默认项，确认可访问
    val itemH = GlassPopupDefaults.ItemMinHeight
    val itemPad = GlassPopupDefaults.ItemPaddingHorizontal
    val itemGap = GlassPopupDefaults.ItemIconGap
    val itemIcon = GlassPopupDefaults.ItemIconSize
    println("$itemH $itemPad $itemGap $itemIcon")
}
