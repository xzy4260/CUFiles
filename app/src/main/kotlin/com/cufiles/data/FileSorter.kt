package com.cufiles.data

import java.text.Collator
import java.util.Locale

/**
 * 纯函数排序器，不依赖 Android 框架，可被 JVM 单测完整覆盖。
 *
 * 规则：
 * 1. [SortOrder.foldersFirst] 为 `true`（默认）时目录恒置顶，与字段、方向无关；
 *    按名称排序时目录也跟随方向，其他字段下目录按名称升序。
 * 2. [SortOrder.foldersFirst] 为 `false` 时目录与文件一起按
 *    [SortOrder.field] / [SortOrder.direction] 排序。
 * 3. [SortField.TYPE] 先比扩展名再比名称；任何字段相等时回退到名称（升序）作为稳定次序。
 * 4. 中文名称按简体中文拼音排列，拉丁字母不区分大小写。
 */
object FileSorter {

    /** 返回排好序的新列表，不修改入参。 */
    fun sort(entries: List<FileEntry>, order: SortOrder): List<FileEntry> {
        if (entries.size < 2) return entries.toList()
        val names = if (entries.any { entry -> entry.name.any { it.code > 127 } }) compareByName()
            else compareBy<FileEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        val byField = fileComparator(order, names)
        if (!order.foldersFirst) return entries.sortedWith(byField)
        val (folders, files) = entries.partition { it.isDirectory }
        return folders.sortedWith(if (order.field == SortField.NAME) byField else names) + files.sortedWith(byField)
    }

    /** Each sort owns its collator. Both panes can load concurrently. */
    fun compareByName(): Comparator<FileEntry> {
        val chinese = Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply { strength = Collator.SECONDARY }
        return Comparator { a, b ->
            val result = chinese.compare(a.name, b.name)
            if (result == 0) String.CASE_INSENSITIVE_ORDER.compare(a.name, b.name) else result
        }
    }

    private fun fileComparator(order: SortOrder, names: Comparator<FileEntry>): Comparator<FileEntry> {
        val base: Comparator<FileEntry> = when (order.field) {
            SortField.NAME -> names
            SortField.SIZE -> compareBy<FileEntry> { it.size }.then(names)
            SortField.TIME -> compareBy<FileEntry> { it.lastModified }.then(names)
            SortField.TYPE -> compareBy<FileEntry> { it.extension }.then(names)
        }
        return if (order.direction == SortDirection.DESC) base.reversed() else base
    }
}
