package com.cufiles.ui.picker

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.SortOrder
import com.cufiles.provider.DocumentMime
import com.cufiles.ui.ExitConfirmation
import com.cufiles.ui.ExitOutcome
import com.cufiles.ui.browser.BrowserState

/** 按勾选顺序记录文件，保留独立于双栏管理器的选择状态。 */
@Stable
class PickerSelection {
    private var selected by mutableStateOf<Map<String, String>>(emptyMap())
    val paths: List<String> get() = selected.keys.toList()
    val names: List<String> get() = selected.values.toList()
    val count: Int get() = selected.size
    val isEmpty: Boolean get() = selected.isEmpty()

    fun isSelected(entry: FileEntry) = isSelectedPath(entry.path)
    fun isSelectedPath(path: String) = path in selected

    fun toggle(entry: FileEntry): Boolean {
        if (entry.isDirectory) return false
        if (isSelected(entry)) {
            forget(entry.path)
            return false
        }
        selected = selected + (entry.path to entry.name)
        return true
    }

    fun clear() { selected = emptyMap() }
    fun forget(path: String) { selected = selected - path }
    internal fun retainFiles(available: Set<String>) { selected = selected.filterKeys { it in available } }
}

/** 多选只限当前目录。系统返回始终向上，离开目录时清掉当前勾选。 */
@Stable
class PickerState(
    val browser: BrowserState,
    val request: PickerRequest,
    val selection: PickerSelection = PickerSelection(),
    private val rootPath: String = Paths.PRIMARY_STORAGE,
) {
    val slot: Slot get() = Slot.LEFT
    val current: FileLocation get() = browser.current(slot)
    val sortOrder: SortOrder get() = browser.sortOrder
    private val exit = ExitConfirmation()
    private val currentPath get() = (current as? FileLocation.LocalPath)?.path
    private fun withinRoot(path: String): Boolean = path == rootPath || path.startsWith("$rootPath/")
    val canGoUp: Boolean get() = currentPath?.let { it != rootPath && withinRoot(it) } == true
    val directoryLocked: Boolean get() = request.multiSelect && !selection.isEmpty
    val selectedCount: Int? get() = if (request.multiSelect) selection.count else null
    val showsConfirm: Boolean get() = request.showsConfirm
    val confirmEnabled: Boolean get() = when (request.mode) {
        PickerRequest.Mode.PICK_DIRECTORY -> currentPath?.let(::withinRoot) == true
        PickerRequest.Mode.PICK_FILE -> !selection.isEmpty
    }

    fun showCheckbox(entry: FileEntry) = request.multiSelect && !entry.isDirectory
    fun rowEnabled(entry: FileEntry): Boolean {
        if (entry.isDirectory && directoryLocked) return false
        if (!entry.isDirectory && !request.showsFiles) return false
        return !entry.remote && withinRoot(entry.path) && Paths.parentOrNull(entry.path) == currentPath
    }

    fun goUp() {
        if (!canGoUp) return
        exit.reset()
        selection.clear()
        browser.goUp()
    }

    fun back(now: Long): ExitOutcome? {
        if (!canGoUp) return exit.press(now)
        goUp()
        return null
    }

    fun resetExit() = exit.reset()

    fun reconcile(entries: List<FileEntry>) {
        if (selection.isEmpty) return
        selection.retainFiles(entries.asSequence().filterNot { it.isDirectory }.map { it.path }.toHashSet())
    }

    fun visibleEntries(entries: List<FileEntry>): List<FileEntry> {
        if (!request.showsFiles) return entries.filter { it.isDirectory }
        if (request.mimeFilter == DocumentMime.MIME_WILDCARD) return entries
        return entries.filter { PickerRequest.matchesMime(request.mimeFilter, it) }
    }

    /** 返回 true 时才有文件选择事件交给宿主。禁用行和已离开目录的条目不响应。 */
    fun onRowClick(entry: FileEntry): Boolean {
        if (!rowEnabled(entry)) return false
        exit.reset()
        if (entry.isDirectory) {
            browser.onEntryClick(slot, entry)
            return false
        }
        if (!request.multiSelect) selection.clear()
        selection.toggle(entry)
        return true
    }

    fun confirmPaths(): List<String> = when (request.mode) {
        PickerRequest.Mode.PICK_DIRECTORY -> listOfNotNull(currentPath?.takeIf(::withinRoot))
        PickerRequest.Mode.PICK_FILE -> selection.paths.filter { withinRoot(it) && Paths.parentOrNull(it) == currentPath }
    }
}

/** 无论文件过滤条件如何，子目录始终可见。 */
fun PickerRequest.Companion.matchesMime(filter: String, entry: FileEntry): Boolean {
    if (entry.isDirectory || filter == DocumentMime.MIME_WILDCARD) return true
    val mime = DocumentMime.of(entry.name, false)
    return if (filter.endsWith("/*")) mime.startsWith(filter.dropLast(1)) else mime == filter
}
