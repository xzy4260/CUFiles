package com.cufiles.core

/**
 * 一个压缩包内的虚拟路径解析结果（0.1.81）。
 *
 * 压缩包在内部被编码成一个普通的 [FileLocation.LocalPath]：
 * ```
 * /storage/emulated/0/Download/books.zip!:/folder/sub
 * └────────── 真实压缩包路径 ──────────┘└──── 包内路径（空 = 根）────┘
 * ```
 * 这样导航栈、历史、列表缓存、双栏同步等既有路径类型**不需要新增 sealed 分支**；
 * 只有「怎么列目录 / 怎么取文件 / 上一级去哪 / 面包屑怎么显示」这几处按本对象分流。
 *
 * `!:` 只存在于内部位置字符串里，**不会展示给用户**（顶栏面包屑显示压缩包名 + 包内目录，
 * 路径编辑态只显示 [archivePath]，复制路径也只复制压缩包真实路径）。
 */
data class ArchivePathRef(
    /** 真实压缩包文件的本地绝对路径（已规范化）。 */
    val archivePath: String,
    /** 压缩包内目录/条目的路径，不含首尾 `/`；空串 = 压缩包根。 */
    val innerPath: String,
) {
    val isRoot: Boolean get() = innerPath.isEmpty()

    /** 压缩包内路径的逐段名称（根为空列表）。 */
    val innerSegments: List<String>
        get() = if (innerPath.isEmpty()) emptyList() else innerPath.split('/')

    /** 压缩包真实文件的位置（用于路径编辑显示 / 复制路径）。 */
    val archiveLocation: FileLocation.LocalPath get() = FileLocation.LocalPath.of(archivePath)

    /** 压缩包根对应的虚拟位置。 */
    val rootLocation: FileLocation.LocalPath get() = ArchivePaths.rootLocation(archivePath)

    /** 当前虚拟位置。 */
    val virtualLocation: FileLocation.LocalPath get() = ArchivePaths.location(archivePath, innerPath)

    /** 面向用户展示的包内路径（例如 `/Download/books.zip!/folder/sub`）。 */
    val displayPath: String
        get() = if (isRoot) archivePath else "$archivePath!/$innerPath"
}

/**
 * 压缩包虚拟路径的编码 / 解析 / 父子关系（0.1.81，纯字符串无 I/O）。
 */
object ArchivePaths {

    /** 压缩包真实路径与包内路径之间的内部标记。 */
    const val MARKER: String = "!:"

    /** 包内路径段规范化：`/` 分隔、去掉 `.`/空段、`..` 不越过压缩包根；不做 `/sdcard` 别名映射。 */
    fun normalizeInner(raw: String): String {
        val out = ArrayList<String>()
        for (part in raw.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (out.isNotEmpty()) out.removeAt(out.size - 1)
                else -> out.add(part)
            }
        }
        return out.joinToString("/")
    }

    /** 拼接包内路径。 */
    fun joinInner(parent: String, child: String): String {
        val p = normalizeInner(parent)
        val c = normalizeInner(child)
        return when {
            p.isEmpty() -> c
            c.isEmpty() -> p
            else -> "$p/$c"
        }
    }

    /** 把真实压缩包路径 + 包内路径编码为虚拟本地路径字符串。 */
    fun encode(archivePath: String, innerPath: String = ""): String {
        val archive = Paths.normalize(archivePath)
        val inner = normalizeInner(innerPath)
        return if (inner.isEmpty()) "$archive$MARKER" else "$archive$MARKER/$inner"
    }

    /** 压缩包根位置。 */
    fun rootLocation(archivePath: String): FileLocation.LocalPath =
        FileLocation.LocalPath.of(encode(archivePath, ""))

    /** 压缩包内某目录 / 条目的虚拟位置。 */
    fun location(archivePath: String, innerPath: String = ""): FileLocation.LocalPath =
        FileLocation.LocalPath.of(encode(archivePath, innerPath))

    /**
     * 解析虚拟路径；不是压缩包虚拟路径时返回 `null`。
     *
     * 只接受 `真实路径 + !:` 或 `真实路径 + !:/inner` 形态；普通文件名里的 `!:` 不会被误判，
     * 因为标记后要么结束、要么紧跟 `/`。
     */
    fun parse(path: String): ArchivePathRef? {
        val index = path.indexOf(MARKER)
        if (index <= 0) return null
        val rest = path.substring(index + MARKER.length)
        if (rest.isNotEmpty() && !rest.startsWith("/")) return null
        val archive = Paths.normalize(path.substring(0, index))
        if (!archive.startsWith("/") || archive == "/") return null
        return ArchivePathRef(archive, normalizeInner(rest))
    }

    /** 解析位置；非虚拟压缩包位置返回 `null`。 */
    fun parse(location: FileLocation): ArchivePathRef? =
        (location as? FileLocation.LocalPath)?.let { parse(it.path) }

    /** 字符串是否是压缩包虚拟路径。 */
    fun isVirtualPath(path: String): Boolean = parse(path) != null

    /** 位置是否是压缩包虚拟位置。 */
    fun isArchiveLocation(location: FileLocation): Boolean = parse(location) != null

    /** 该字符串/位置是否已经是某个压缩包内部的位置（而不只是真实压缩包文件本身）。 */
    fun isInsideArchive(path: String): Boolean = isVirtualPath(path)

    /** 真实压缩包路径转虚拟根位置。 */
    fun archiveRootOf(archivePath: String): FileLocation.LocalPath = rootLocation(archivePath)

    /** 包内某一级目录的位置。 */
    fun child(archivePath: String, innerPath: String, childName: String): FileLocation.LocalPath =
        location(archivePath, joinInner(innerPath, childName))

    /**
     * 虚拟位置的上一级（用户点列表 `..` / 底栏 ↑ / 系统返回）。
     *
     * - 包内还有目录 ⇒ 包内上一级目录；
     * - 已在压缩包根 ⇒ **关闭压缩包**，回到压缩包所在的真实目录（不是压缩包文件本身）。
     */
    fun parentLocation(ref: ArchivePathRef): FileLocation? {
        if (!ref.isRoot) {
            val parentInner = ref.innerPath.substringBeforeLast('/', missingDelimiterValue = "")
            return location(ref.archivePath, parentInner)
        }
        return Paths.parentOrNull(ref.archivePath)?.let(FileLocation.LocalPath::of)
    }

    /** 虚拟位置的上一级。 */
    fun parentOf(location: FileLocation): FileLocation? =
        parse(location)?.let(::parentLocation)

    /** 压缩包库内路径的展示形式（`!:` → `!/`，供传输详情等只读展示）。 */
    fun displayPath(path: String): String = parse(path)?.displayPath ?: path
}
