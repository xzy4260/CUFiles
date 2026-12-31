package com.cufiles.data

/**
 * 纯函数过滤器：关键词、扩展名、隐藏条目、仅目录。
 *
 * 与 [FileSorter] 一样不依赖 Android 框架，顺序为「先过滤再排序」，
 * 二者都由 [FileRepository.list] 负责调用。
 */
object FileFilter {

    /**
     * 按 [filter] 过滤。规则：
     * - `!showHidden` 时丢弃名称以 `.` 开头的条目（含目录）；
     * - [ListFilter.extensions] 非空时只保留扩展名命中的**文件**，目录始终保留；
     * - [ListFilter.directoriesOnly] 为 `true` 时只保留目录；
     * - [ListFilter.keyword] 非空时只保留名称包含该关键词的条目（大小写不敏感）。
     */
    fun filter(entries: List<FileEntry>, filter: ListFilter): List<FileEntry> {
        val keyword = filter.keyword.trim()
        val extensions = filter.extensions.map { it.lowercase().removePrefix(".") }.toSet()
        return entries.asSequence()
            .filter { filter.showHidden || !it.hidden }
            .filter { !filter.directoriesOnly || it.isDirectory }
            .filter { entry ->
                extensions.isEmpty() || entry.isDirectory || entry.extension in extensions
            }
            .filter { entry ->
                keyword.isEmpty() || entry.name.contains(keyword, ignoreCase = true)
            }
            .toList()
    }

    /** 关键词是否匹配（大小写不敏感）。 */
    fun matchesKeyword(entry: FileEntry, keyword: String): Boolean =
        keyword.isBlank() || entry.name.contains(keyword.trim(), ignoreCase = true)

    /** 扩展名集合规范化：小写、去掉前导点、丢弃空白项。 */
    fun normalizeExtensions(raw: Collection<String>): Set<String> =
        raw.map { it.trim().lowercase().removePrefix(".") }.filter { it.isNotEmpty() }.toSet()
}
