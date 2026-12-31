package com.cufiles.ui.picker

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.cufiles.ui.browser.BrowserBottomBar

/** 与主页共享五键布局。选择器只浏览，不提供创建、同步或跨目录勾选。 */
@Composable
fun PickerBottomBar(state: PickerState, modifier: Modifier = Modifier) {
    BrowserBottomBar(
        state = state.browser,
        modifier = modifier,
        onNewEntry = null,
        syncEnabled = false,
        historyEnabled = !state.directoryLocked,
        upEnabled = state.canGoUp,
        onUp = state::goUp,
    )
}
