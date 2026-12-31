package com.cufiles.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** 首次使用引导和文件管理共用导航宿主。 */
@Composable
fun AppRoot(modifier: Modifier = Modifier) {
    AppNavHost(modifier = modifier)
}
