package com.cufiles.data

/**
 * 纯函数排序器，不依赖 Android 框架，可被 JVM 单测完整覆盖。
 *
 * 规则：
 * 1. [SortOrder.foldersFirst] 为 `true`（默认）时目录恒置顶，与字段、方向无关；
 *    目录之间按名称升序。
 * 2. [SortOrder.foldersFirst] 为 `false` 时目录与文件一起按
 *    [SortOrder.field] / [SortOrder.direction] 排序。
 * 3. [SortField.TYPE] 先比扩展名再比名称；任何字段相等时回退到名称（升序）作为稳定次序。
 * 4. [SortOrder.direction] 为 `DESC` 时反转比较结果，但不改变目录段内部的名称升序。
 */
object FileSorter {

    /** 返回排好序的新列表，不修改入参。 */
    fun sort(entries: List<FileEntry>, order: SortOrder): List<FileEntry> {
        if (entries.size < 2) return entries.toList()
        if (!order.foldersFirst) return entries.sortedWith(fileComparator(order))
        val folders = entries.filter { it.isDirectory }.sortedWith(compareByName())
        val files = entries.filter { !it.isDirectory }.sortedWith(fileComparator(order))
        return folders + files
    }

    /** 名称比较器（大小写不敏感）。 */
    fun compareByName(): Comparator<FileEntry> = compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }

    private fun fileComparator(order: SortOrder): Comparator<FileEntry> {
        val base: Comparator<FileEntry> = when (order.field) {
            SortField.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            SortField.SIZE -> compareBy<FileEntry> { it.size }.then(compareByName())
            SortField.TIME -> compareBy<FileEntry> { it.lastModified }.then(compareByName())
            SortField.TYPE -> compareBy<FileEntry> { it.extension }.then(compareByName())
        }
        return if (order.direction == SortDirection.DESC) base.reversed() else base
    }
}
