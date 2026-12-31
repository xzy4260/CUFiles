package com.cufiles.core

/**
 * 与 `java.io.File` 无关的纯字符串路径工具，可被 JVM 单元测试直接覆盖。
 *
 * 所有函数都只做词法处理，不访问磁盘。
 */
object Paths {

    /** Android 共享存储的主存储根。 */
    const val PRIMARY_STORAGE: String = "/storage/emulated/0"

    /** 旧设备上的同一目录别名，需要映射到 [PRIMARY_STORAGE]。 */
    private const val LEGACY_SDCARD: String = "/sdcard"

    /** `/storage/self/primary` 是系统提供的符号链接别名。 */
    private const val SELF_PRIMARY: String = "/storage/self/primary"

    /**
     * 规整绝对路径：去掉多余的 `/`、解析 `.` 与 `..`，并把
     * `/sdcard`、`/storage/self/primary` 映射到 `/storage/emulated/0`。
     *
     * ```
     * normalize("/storage/emulated/0//Download/../DCIM/") == "/storage/emulated/0/DCIM"
     * normalize("/sdcard/Download") == "/storage/emulated/0/Download"
     * normalize("/") == "/"
     * ```
     */
    fun normalize(rawPath: String): String {
        var path = rawPath.trim()
        if (path.isEmpty()) return "/"
        if (path == LEGACY_SDCARD || path.startsWith("$LEGACY_SDCARD/")) {
            path = PRIMARY_STORAGE + path.removePrefix(LEGACY_SDCARD)
        } else if (path == SELF_PRIMARY || path.startsWith("$SELF_PRIMARY/")) {
            path = PRIMARY_STORAGE + path.removePrefix(SELF_PRIMARY)
        }
        val absolute = path.startsWith("/")
        val resolved = ArrayList<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (resolved.isNotEmpty() && resolved.last() != "..") {
                    resolved.removeAt(resolved.size - 1)
                }
                else -> resolved.add(segment)
            }
        }
        val joined = resolved.joinToString("/")
        return when {
            absolute -> if (joined.isEmpty()) "/" else "/$joined"
            joined.isEmpty() -> "."
            else -> joined
        }
    }

    /** 拼接路径段并规整。 */
    fun join(parent: String, child: String): String = normalize("$parent/$child")

    /**
     * 父目录；根目录没有父目录，返回 `null`。
     *
     * ```
     * parentOrNull("/storage/emulated/0/DCIM") == "/storage/emulated/0"
     * parentOrNull("/") == null
     * ```
     */
    fun parentOrNull(path: String): String? {
        val normalized = normalize(path)
        if (normalized == "/") return null
        val index = normalized.lastIndexOf('/')
        return if (index <= 0) "/" else normalized.substring(0, index)
    }

    /**
     * 文件管理器语义下的「上一级」：在词法父目录之外，还把共享存储卷根
     * （`/storage/emulated/0`、`/sdcard`、`/storage/self/primary`）视为最顶层，
     * 避免用户一路退到 `/storage/emulated` 或 `/` 这类对普通用户无意义的系统目录。
     *
     * 卷根或 `/` 返回 `null`。
     */
    fun volumeParentOrNull(path: String): String? {
        val normalized = normalize(path)
        if (normalized == PRIMARY_STORAGE || normalized == "/") return null
        return parentOrNull(normalized)
    }

    /** 路径的最后一段名称；根目录返回 `/`。 */
    fun name(path: String): String {
        val normalized = normalize(path)
        if (normalized == "/") return "/"
        return normalized.substring(normalized.lastIndexOf('/') + 1)
    }

    /** 从根到末段的每一段（不含根 `/`），根目录返回空列表。 */
    fun segments(path: String): List<String> {
        val normalized = normalize(path)
        if (normalized == "/") return emptyList()
        return normalized.removePrefix("/").split('/')
    }

    /**
     * 扩展名（小写、不含点）；没有扩展名返回空串。
     * 以点开头的隐藏文件（如 `.nomedia`）视为无扩展名。
     */
    fun extension(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase()
    }

    /** 是否隐藏条目：以 `.` 开头（类 Unix 约定），`.nomedia` 这类单点文件也算。 */
    fun isHidden(name: String): Boolean = name.startsWith(".") && name != "." && name != ".."
}
