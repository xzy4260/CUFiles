package com.cufiles.data

import com.cufiles.core.Paths

/**
 * 特权通道目录列表的解析器（纯函数，可被 JVM 单测完整覆盖）。
 *
 * ## 为什么单独抽出来
 * 这套解析踩过两个坑，都只有实测才发现：
 * 1. **toybox 的 `find -printf` 不支持 `%y` / `%F`**（Android 16 实测只认
 *    `%f` `%s` `%T@` `%m`），所以文件类型只能靠 `stat -c %F` 另外拿；
 * 2. **文件名里可能有换行**。用 `ls` 或任何「一行一个文件」的格式，
 *    一条 `a\nb.txt` 会被切成两条，解析出根本不存在的文件。
 *
 * 因此协议固定为「**NUL 结尾的完整路径** + 一行 4 字段元数据」交错流：
 *
 * ```
 * /storage/emulated/0/Download/a.txt \0 directory|4096|1796361212|777 \n
 * /storage/emulated/0/Download/b|c.txt \0 regular empty file|0|1796361212|666 \n
 * ```
 *
 * 路径用 `\0` 分隔（文件名里唯一不可能出现的字节），元数据行不含路径、
 * 不含换行，两个流互不干扰。文件名里有什么字符都不影响解析。
 *
 * ## 权限位的口径（诚实说明）
 * `%a` 是 **mode 位**，不是「当前进程此刻能否读写」。root 身份下这两者本来就
 * 不同（root 能写任何 mode 的文件）。因此特权通道下 UI 的「可读/可写」图标反映
 * 的是文件 mode，与 `ls -l` 语义一致；真正的访问能力以**命令退出码**为准。
 */
object ShellListingParser {

    /** 元数据字段分隔符。文件名不参与这个格式，所以可以安全用 `|`。 */
    private const val SEPARATOR = '|'

    /** `stat -c` 的格式串（不含文件名，避免二次解析）。 */
    const val STAT_FORMAT: String = "%F|%s|%Y|%a"

    /**
     * `find -printf` 的格式串，与 [ShellFileRepository.LIST_COMMAND] 里的**必须一致**。
     *
     * 字段顺序：`%M` 类型+权限串、`%m` octal mode、`%s` 字节数、`%T@` mtime、`%f` basename。
     * 记录之间用 `\0` 分隔。
     */
    const val PRINTF_FORMAT: String = "%M|%m|%s|%T@|%f"

    /** [PRINTF_FORMAT] 的字段个数（`%f` 可能自带 `|`，因此按这个数做 limit 切分）。 */
    private const val PRINTF_FIELDS = 5

    /**
     * 解析 `find -printf '%M|%m|%s|%T@|%f\0'` 的输出流。
     *
     * ## 为什么换掉旧的「路径 \0 + 元数据行」双流
     * 旧协议要先打一遍**完整路径**再打元数据行 —— 每个条目两次 `printf`、且每条
     * 路径都重复一遍父目录。更致命的是它必须**为每个条目 fork 一次 `toybox stat`**
     * 才能拿到元数据（实测 209 条目 4.72 s）。新版把「取元数据 + 格式化」全交给
     * find 进程自己完成，一次 fork 都没有（同目录 **0.02 s**）。
     *
     * ## 类型判定的等价性
     * `%M` 是 `ls -l` 风格串，首字符即类型：
     * - `d` → 目录（== 旧实现的 `%F == "directory"`）；
     * - `-` → 普通文件；`l` → 符号链接（旧实现的 `%F == "symbolic link"`，
     *   同样**不**跟随链接，两者一致）；其余（`b`/`c`/`p`/`s`）都不是目录。
     *
     * 因此 `isDirectory = %M[0] == 'd'` 与旧实现逐条等价，单测钉死。
     *
     * ## 为什么不用 `find -L`
     * `-L` 会让 find 跟随符号链接，语义就变了（链接目录会被当成目录）；
     * 更糟的是**遇到链接环时 find 会静默丢掉那一条**并只在 stderr 报
     * `loop detected` —— 实测 `a/selfloop` 与 `toplink` 直接消失。
     * 所以这里刻意用**不带 `-L`** 的 find，与旧实现的 lstat 口径完全一致。
     *
     * @param raw 命令的 stdout（记录以 `\0` 分隔）。
     * @param parentPath 被列的目录（父路径**已规整**；子路径直接拼，不再 canonical）。
     */
    fun parsePrintfStream(raw: String, parentPath: String): List<FileEntry> {
        val entries = ArrayList<FileEntry>()
        var index = 0
        val length = raw.length
        while (index < length) {
            val nul = raw.indexOf('\u0000', index)
            val end = if (nul < 0) length else nul
            if (end > index) {
                parsePrintfRecord(raw, index, end, parentPath)?.let { entries.add(it) }
            }
            if (nul < 0) break
            index = nul + 1
        }
        return entries
    }

    /** 解析一条 `%M|%m|%s|%T@|%f` 记录；坏行返回 `null`（宁可少一条也不让整次列目录失败）。 */
    private fun parsePrintfRecord(raw: String, from: Int, to: Int, parentPath: String): FileEntry? {
        // 用 limit：`%f`（basename）里可能出现 `|`，不能被切碎。
        // 前四个字段（`%M`/`%m`/`%s`/`%T@`）都不含 `|`，所以 limit 切分是安全的。
        val fields = ArrayList<String>(PRINTF_FIELDS)
        var start = from
        var scanned = 0
        while (scanned < PRINTF_FIELDS - 1) {
            val bar = raw.indexOf('|', start)
            if (bar < 0 || bar >= to) return null
            fields.add(raw.substring(start, bar))
            start = bar + 1
            scanned++
        }
        fields.add(raw.substring(start, to))

        val typeAndMode = fields[0]
        if (typeAndMode.isEmpty()) return null
        val isDir = typeAndMode[0] == 'd'
        val size = fields[2].toLongOrNull() ?: return null
        // `%T@` 形如 `1796383243.712000000`；旧实现用的 `%Y` 是同一秒的整数，
        // 因此取小数点前的秒数 × 1000，与 0.5.0 的 lastModified 完全一致。
        val seconds = fields[3].substringBefore('.').toLongOrNull() ?: 0L
        val mode = fields[1].toIntOrNull(8) ?: 0
        val name = fields[4]
        if (name.isEmpty()) return null

        val path = if (parentPath.endsWith("/")) parentPath + name else "$parentPath/$name"
        return FileEntry(
            id = path,
            path = path,
            name = name,
            isDirectory = isDir,
            size = if (isDir) -1L else size,
            lastModified = seconds * 1000L,
            hidden = Paths.isHidden(name),
            mimeType = if (isDir) null else MimeTypes.of(name),
            permissions = modeToPermissions(mode),
        )
    }

    /**
     * 解析一次目录列表输出。
     *
     * @param raw 命令的 stdout（含 `\0` 与 `\n`）。
     * @param parentPath 被列的目录，用于兜底规整。
     */
    fun parse(raw: String, parentPath: String): List<FileEntry> {
        val entries = ArrayList<FileEntry>()
        var index = 0
        while (index < raw.length) {
            val nul = raw.indexOf('\u0000', index)
            if (nul < 0) break
            val rawPath = raw.substring(index, nul)
            val newline = raw.indexOf('\n', nul + 1)
            if (newline < 0) break
            val meta = raw.substring(nul + 1, newline)
            index = newline + 1

            val parsed = parseStatLine(meta) ?: continue
            val canonical = StoragePaths.canonical(rawPath.ifEmpty { parentPath })
            val name = Paths.name(canonical)
            entries.add(
                parsed.copy(
                    id = canonical,
                    path = canonical,
                    name = name,
                    hidden = Paths.isHidden(name),
                    mimeType = if (parsed.isDirectory) null else MimeTypes.of(name),
                ),
            )
        }
        return entries
    }

    /**
     * 解析单条 `stat -c '%F|%s|%Y|%a'` 输出。
     *
     * 解析失败（字段数不对、数字解析不出）返回 `null`，由调用方跳过 ——
     * 一条坏行不该让整次列目录失败。
     */
    fun parseStatLine(line: String): FileEntry? {
        val fields = line.trim().split(SEPARATOR)
        if (fields.size < 4) return null
        val type = fields[0]
        val size = fields[1].toLongOrNull() ?: -1L
        // %Y 是秒，FileEntry.lastModified 约定是 epoch millis。
        val modified = fields[2].toLongOrNull()?.times(1000L) ?: 0L
        val mode = fields[3].toIntOrNull(8) ?: 0
        val isDir = type == "directory"
        return FileEntry(
            id = "",
            path = "",
            name = "",
            isDirectory = isDir,
            size = if (isDir) -1L else size,
            lastModified = modified,
            hidden = false,
            mimeType = null,
            // 符号链接单独标一个「可执行」不准确，但 status 里它是独立的类型；
            // 这里只按 mode 位判定，不做额外语义猜测。
            permissions = modeToPermissions(mode),
            childCount = null,
        )
    }

    /** 把 mode 位翻译成 UI 用到的三态权限（任一身份位成立即视为成立）。 */
    fun modeToPermissions(mode: Int): EntryPermissions = EntryPermissions(
        readable = mode and READ_BITS != 0,
        writable = mode and WRITE_BITS != 0,
        executable = mode and EXEC_BITS != 0,
    )

    /**
     * 把命令输出里的错误文本归类成具体错误。
     *
     * 特权通道里 `Permission denied` 与 `No such file` 的处置完全不同：
     * 前者要引导用户去授权，后者只是路径没了。一律报「读目录失败」是最没用的做法。
     */
    fun classifyError(text: String): FileOperationError? {
        val lower = text.lowercase()
        return when {
            lower.contains("permission denied") || lower.contains("inaccessible") ->
                FileOperationError.PermissionDenied

            lower.contains("no such file") || lower.contains("does not exist") ->
                FileOperationError.NotFound

            lower.contains("not a directory") -> FileOperationError.NotDirectory
            lower.contains("file exists") -> FileOperationError.AlreadyExists
            else -> null
        }
    }

    /** owner/group/other 的读位（0o444）。 */
    private const val READ_BITS = 0b100_100_100

    /** owner/group/other 的写位（0o222）。 */
    private const val WRITE_BITS = 0b010_010_010

    /** owner/group/other 的执行位（0o111）。 */
    private const val EXEC_BITS = 0b001_001_001
}
