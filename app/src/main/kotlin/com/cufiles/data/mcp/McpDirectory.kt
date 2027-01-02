package com.cufiles.data.mcp

import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.ui.browser.BrowserState
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The primary task owns the active pane. Standalone pickers and incoming documents never replace it. */
internal object McpDirectory {
    private var navigator: DualPaneNavigator? = null
    private var browser: BrowserState? = null
    private var last: File? = null

    fun attach(nav: DualPaneNavigator) { navigator = nav }
    fun detach(nav: DualPaneNavigator) {
        if (nav === navigator) {
            last = path() ?: last
            navigator = null
        }
    }
    fun show(state: BrowserState) { browser = state }
    fun hide(state: BrowserState) { if (browser === state) browser = null }

    private fun path(): File? {
        val nav = navigator ?: return last
        val current = nav.current(nav.activePane) as? FileLocation.LocalPath ?: return null
        return File(current.path)
    }

    suspend fun current(files: McpFiles): File {
        val active = withContext(Dispatchers.Main.immediate) { path() }
        return active?.takeIf { files.contains(it) && it.isDirectory && it.canonicalFile == it } ?: files.root
    }

    suspend fun enter(file: File) = withContext(Dispatchers.Main.immediate) {
        last = file
        val nav = navigator ?: return@withContext
        val target = FileLocation.LocalPath.of(file.path)
        val active = browser
        if (active != null) active.navigateTo(nav.activePane, target) else nav.navigateTo(nav.activePane, target)
    }

    suspend fun refresh() = withContext(Dispatchers.Main.immediate) {
        browser?.let { state -> Slot.entries.forEach { state.refreshPane(it) } }
    }
}
