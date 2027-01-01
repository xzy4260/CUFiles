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
        val names = compareByName()
        val byField = fileComparator(order, names)
        if (!order.foldersFirst) return entries.sortedWith(byField)
        val (folders, files) = entries.partition { it.isDirectory }
        return folders.sortedWith(if (order.field == SortField.NAME) byField else names) + files.sortedWith(byField)
    }

    /** Each sort owns its collator. Both panes can load concurrently. */
    fun compareByName(): Comparator<FileEntry> {
        val chinese by lazy(LazyThreadSafetyMode.NONE) {
            Collator.getInstance(Locale.SIMPLIFIED_CHINESE).apply { strength = Collator.SECONDARY }
        }
        return Comparator { a, b ->
            val first = a.name
            val second = b.name
            val differentGroup = group(first) - group(second)
            when {
                differentGroup != 0 -> differentGroup
                else -> natural(first, second, if (group(first) == 3) chinese else null)
            }
        }
    }

    /** Compare digit runs by magnitude without parsing unbounded file names into integers. */
    private fun natural(a: String, b: String, chinese: Collator?): Int {
        var i = 0
        var j = 0
        var padding = 0
        while (i < a.length && j < b.length) {
            val digitA = a[i] in '0'..'9'
            val digitB = b[j] in '0'..'9'
            if (digitA != digitB) return if (digitA) -1 else 1
            val startA = i
            val startB = j
            while (i < a.length && (a[i] in '0'..'9') == digitA) i++
            while (j < b.length && (b[j] in '0'..'9') == digitB) j++
            if (digitA) {
                var x = startA
                var y = startB
                while (x < i && a[x] == '0') x++
                while (y < j && b[y] == '0') y++
                val digits = (i - x) - (j - y)
                if (digits != 0) return digits
                while (x < i) {
                    val delta = a[x++] - b[y++]
                    if (delta != 0) return delta
                }
                if (padding == 0) padding = (i - startA) - (j - startB)
            } else {
                val first = a.substring(startA, i)
                val second = b.substring(startB, j)
                val result = chinese?.compare(first, second) ?: first.compareTo(second, ignoreCase = true)
                if (result != 0) return result
            }
        }
        return ((a.length - i) - (b.length - j)).takeUnless { it == 0 } ?: padding
    }

    // Keep digit and Latin prefixes before Han names even on ROMs that collate Han before Latin.
    private fun group(name: String): Int = when (val c = name.firstOrNull() ?: ' ') {
        in '0'..'9' -> 1
        in 'a'..'z', in 'A'..'Z' -> 2
        else -> if (c.isLetterOrDigit()) 3 else 0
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
