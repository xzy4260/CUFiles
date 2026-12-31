package com.cufiles.ui.browser

import com.cufiles.data.FileEntry

/** 只在本次手势尚未松手时可撤销，包含范围选择的原锚点。 */
fun interface SwipeSelectionUndo {
    fun undo()
}

/** 同一次按住可多次跨过图标边界。只在跨越时改选择，松手时保留最后一次结果。 */
internal class RightSwipeSelection(
    private val iconWidthPx: Int,
    private val select: () -> SwipeSelectionUndo,
) {
    private var pending: SwipeSelectionUndo? = null

    /** 越界以后只忽略向右的增量，手指一往回走就能带动这一行。 */
    fun displacement(previous: Float, delta: Float): Float =
        (previous + delta).coerceIn(0f, iconWidthPx.toFloat())

    fun move(offsetPx: Int) {
        if (offsetPx >= iconWidthPx) {
            if (pending == null) pending = select()
        } else {
            cancel()
        }
    }

    fun cancel() {
        pending?.undo()
        pending = null
    }
}

/** 选区的上下边缘用行号表示，整数为行间界线，小数为行内比例。 */
internal data class OutlineBand(val top: Float, val bottom: Float, val opacity: Float = 1f) {
    fun collapsed(): OutlineBand {
        val inset = (bottom - top).coerceAtMost(1f) * 0.2f
        return OutlineBand(top + inset, bottom - inset, 0f)
    }
}

/** 列表首项是返回上级，占用 LazyColumn 的 0 号位置。 */
internal fun outlineBands(entries: List<FileEntry>, selected: Set<String>): List<OutlineBand> {
    if (selected.isEmpty()) return emptyList()
    val bands = ArrayList<OutlineBand>()
    var first = -1
    var remaining = selected.size
    for (index in entries.indices) {
        if (entries[index].id in selected) {
            if (first < 0) first = index + 1
            if (--remaining == 0) {
                bands += OutlineBand(first.toFloat(), index + 2f)
                return bands
            }
        } else if (first >= 0) {
            bands += OutlineBand(first.toFloat(), index + 1f)
            first = -1
        }
    }
    if (first >= 0) bands += OutlineBand(first.toFloat(), entries.size + 1f)
    return bands
}

internal data class OutlineChange(val from: OutlineBand, val to: OutlineBand) {
    fun at(progress: Float): OutlineBand {
        val p = progress.coerceIn(0f, 1f)
        fun mix(a: Float, b: Float) = a + (b - a) * p
        return OutlineBand(mix(from.top, to.top), mix(from.bottom, to.bottom), mix(from.opacity, to.opacity))
    }
}

/**
 * 以相交区间匹配前后两帧。相邻扩选只移动外沿，合并时两侧在缺口中央相遇，
 * 拆分使用完全相反的路径。独立出现或消失的框单独缩放、淡入淡出。
 */
internal fun outlineChanges(before: List<OutlineBand>, after: List<OutlineBand>): List<OutlineChange> {
    val changes = ArrayList<OutlineChange>()
    var i = 0
    var j = 0
    fun OutlineBand.segment(others: List<OutlineBand>, index: Int): OutlineBand {
        val previous = others.getOrNull(index - 1)
        val next = others.getOrNull(index + 1)
        val other = others[index]
        return copy(
            top = if (previous != null && previous.bottom > top) (previous.bottom + other.top) / 2 else top,
            bottom = if (next != null && next.top < bottom) (other.bottom + next.top) / 2 else bottom,
        )
    }
    while (i < before.size || j < after.size) {
        val old = before.getOrNull(i)
        val new = after.getOrNull(j)
        when {
            new == null || old != null && old.bottom <= new.top -> {
                if (old != null) changes += OutlineChange(old, old.collapsed())
                i++
            }
            old == null || new.bottom <= old.top -> {
                changes += OutlineChange(new.collapsed(), new)
                j++
            }
            else -> {
                changes += OutlineChange(old.segment(after, j), new.segment(before, i))
                val moreNew = after.getOrNull(j + 1)?.top?.let { it < old.bottom } == true
                val moreOld = before.getOrNull(i + 1)?.top?.let { it < new.bottom } == true
                if (!moreNew) i++
                if (!moreOld) j++
            }
        }
    }
    return changes
}

/** 后缀（不含点，case-insensitive）；无后缀 / 隐藏文件无点后缀返回空串。 */
fun selectionSuffixOf(name: String): String {
    val dot = name.lastIndexOf('.')
    if (dot <= 0 || dot == name.lastIndex) return ""
    return name.substring(dot + 1).lowercase()
}

/** 反选：当前选中项取消、当前未选中项全部选中（只作用于当前目录条目）。 */
fun invertSelectionIds(entries: List<FileEntry>, selectedIds: Set<String>): Set<String> =
    entries.asSequence()
        .map { it.id }
        .filter { it !in selectedIds }
        .toHashSet()

/**
 * 「选中当前选择项的所有同后缀文件；若选择里含文件夹则全选所有文件夹」。
 *
 * 结果是在现有选择上**追加**（不取消已选项）；同后缀按大小写不敏感比较，
 * 无后缀文件归入空后缀一组（仅当用户选中了无后缀文件时才会一并选中）。
 */
fun sameSuffixAndFolderSelection(
    entries: List<FileEntry>,
    selectedIds: Set<String>,
): Set<String> {
    val selected = entries.filter { it.id in selectedIds }
    if (selected.isEmpty()) return selectedIds
    val suffixes = selected.asSequence().filter { !it.isDirectory }.map { selectionSuffixOf(it.name) }.toHashSet()
    val includeFolders = selected.any { it.isDirectory }
    val out = selectedIds.toHashSet()
    for (entry in entries) {
        if (entry.isDirectory) {
            if (includeFolders) out += entry.id
        } else if (selectionSuffixOf(entry.name) in suffixes) {
            out += entry.id
        }
    }
    return out
}

/**
 * 连续两次右滑的范围选择：
 * - [anchorId] 为空 / 不在当前列表 ⇒ 只选中 [targetId]；
 * - 否则选中 anchor 与 target 之间（含两端，按当前列表顺序）的全部条目并追加到 [current]。
 */
fun rangeSelectionIds(
    entries: List<FileEntry>,
    anchorId: String?,
    targetId: String,
    current: Set<String>,
): Set<String> {
    val targetIndex = entries.indexOfFirst { it.id == targetId }
    if (targetIndex < 0) return current
    val anchorIndex = anchorId?.let { id -> entries.indexOfFirst { it.id == id } } ?: -1
    if (anchorIndex < 0) return current + targetId
    val from = minOf(anchorIndex, targetIndex)
    val to = maxOf(anchorIndex, targetIndex)
    val out = current.toHashSet()
    for (i in from..to) out += entries[i].id
    return out
}

/** 按当前列表顺序取出选中条目（多选面板/拖动堆叠用它做稳定快照）。 */
fun selectedEntriesInOrder(entries: List<FileEntry>, selectedIds: Set<String>): List<FileEntry> =
    entries.filter { it.id in selectedIds }
