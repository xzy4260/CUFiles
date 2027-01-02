package com.cufiles.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Share Miuix typography and align the heading with the first preference inside its card. */
@Composable
internal fun CuSmallTitle(
    text: String,
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = PaddingValues(horizontal = SettingsCardHorizontalOutset + 16.dp, vertical = 8.dp),
) {
    SmallTitle(text = text, modifier = modifier, textColor = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        insideMargin = insideMargin)
}
