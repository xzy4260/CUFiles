package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.Paths
import com.cufiles.data.remote.RemoteConfig

/** 文件或目录的权限位。 */
data class EntryPermissions(
    val readable: Boolean,
    val writable: Boolean,
    val executable: Boolean,
) {
    companion object {
        /** 全不可用，用作缺省值。 */
        val NONE: EntryPermissions = EntryPermissions(readable = false, writable = false, executable = false)
    }
}

/**
 * 列表中的一个文件系统条目。
 *
 * @property id 稳定标识：本地文件为真实绝对路径，SAF 为 documentId。
 * @property name 文件名。
 * @property path 绝对路径（SAF 条目时可能为空）。
 * @property isDirectory 是否为目录。
 * @property size 字节数；目录为 `-1`。
 * @property lastModified 最后修改时间（epoch millis）。
 * @property hidden 是否隐藏条目（名称以 `.` 开头）。
 * @property mimeType MIME 类型；目录或未知时为 `null`。
 * @property permissions 可读 / 可写 / 可执行。
 * @property childCount 子项数量；仅目录且已统计时有值。
 * @property appPackage 该条目对应的应用包名；**只有** `Android/data/<包名>` 与
 *   `Android/obb/<包名>`
 *   这一层的子目录才有值（目录名就是包名）。UI 据此异步加载并显示对应应用的图标，
 *   加载中 / 加载失败都回退到文件夹图标。
 *
 *   `null` 表示「不是应用数据目录」——绝大多数条目都是 `null`，因此它是最后一个
 *   带默认值的参数，不破坏任何既有构造点。
 *
 * ## 符号链接三件套（0.1.24 / T2 新增，全部带默认值）
 *
 * 用户原话：*「删除/重命名符号链接应作用于链接本身，不递归伤及目标」*、
 * *「无法安全复制链接时明确提示」*。要满足它，界面与数据层都必须能**知道**
 * 一个条目是链接、指向哪里、以及链接是否已经失效。
 *
 * @property isSymlink 该条目本身是符号链接（`lstat` 的 `S_IFLNK` / SMB 的
 *   reparse point）。
 *
 *   ⚠️ **只在确有元数据依据时标记**：SFTP（`lstat`）与 SMB（reparse point）
 *   能给出依据；**FTP / FTPS / WebDAV / S3 没有符号链接概念，这三条通道的
 *   `isSymlink` 恒为 `false`** —— 绝不凭文件名或"看着像"去猜。
 * @property linkTarget 链接指向的目标（相对路径保持原样，绝对路径也保持原样）。
 *   `null` = 不知道 / 不是链接。**只有 `isSymlink == true` 时才可能有值。**
 * @property linkBroken 链接指向的目标已经不存在（失效链接）。
 *
 *   `isSymlink == true && linkBroken == true` 的条目在界面上要明确标出来 ——
 *   它既不能被打开，**也不能**被"跟随"着复制（复制目标必然失败）。
 *   注意它**仍然可以删除/重命名**（那两个动作作用于链接本身，是安全的）。
 *
 * 三个字段都有默认值，因此**不破坏任何既有构造点**（包括测试里的 fake 条目）。
 */
data class FileEntry(
    val id: String,
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val hidden: Boolean,
    val mimeType: String? = null,
    val permissions: EntryPermissions = EntryPermissions.NONE,
    val childCount: Int? = null,
    val appPackage: String? = null,
    /** 该条目本身是符号链接。**只有 SFTP / SMB 会给出 `true`**，见上。 */
    val isSymlink: Boolean = false,
    /** 链接指向的目标；`null` = 不是链接或未知。 */
    val linkTarget: String? = null,
    /** 链接已失效（目标不存在）。只在 [isSymlink] 为 `true` 时有意义。 */
    val linkBroken: Boolean = false,
    /**
     * 该条目来自**网络存储**（0.1.24 t5，`remote-engineer` 实机发现的真缺陷）。
     *
     * ## 它修的是什么
     *
     * 实机 logcat（模拟器 + 本机 FTP）：
     * ```
     * 02:45:42 [BrowserLoad] load(LEFT) 完成：2 项          ← 远端根目录列出来了
     * 02:46:30 [BrowserLoad] load(LEFT) 发起 list：LocalPath(path=/subdir)
     *                                                        ↑ 点了**远程**文件夹，却去了**本地**
     * ```
     *
     * 根因就是 [toLocation]：它恒返回 `LocalPath(path)`，而远程条目的 `path` 是
     * 服务端路径（`/subdir`）—— 于是"进子目录"这一跳从远端掉回了本机。
     *
     * ## 为什么是**字段**而不是 `id.startsWith("remote://")`
     *
     * 把"是不是远程"编码进 id 的字符串前缀，任何一次 id 格式调整（例如将来
     * 按 id 编码多路复用）都会**静默**打破它，而且没有任何类型或单测能守住。
     * 字段 + 默认值则是编译器与测试都能守的。
     *
     * 默认 `false`（= 本地）：既有构造点（含全部测试 fake）零改动，
     * 而**只有** `RemoteFileRepository` 会填 `true` —— 那正是唯一知道这件事的地方。
     */
    val remote: Boolean = false,
    /**
     * 0.1.70：是否为**容器加载失败时注入的虚拟可点子文件夹**。
     *
     * 目前只有 `/storage` 失败显示 `emulated`、`/storage/emulated` 失败显示 `0`
     * 这两条兜底（[HybridFileRepository]）会设为 `true`。这类条目没有真实
     * `lastModified` / 大小元数据，行内不得显示灰色摘要小字，名称在行内垂直居中。
     *
     * 默认 `false`：既有构造点与真实条目行为不变。
     */
    val virtualFallback: Boolean = false,
    val document: FileLocation.SafUri? = null,
    val documentFlags: Int = 0,
    val recordSummary: String? = null,
) {
    val isTreeRecord get() = document?.isRecord == true
    /** 小写扩展名，不含点；无扩展名或目录为空串。 */
    val extension: String
        get() = if (isDirectory) "" else Paths.extension(name)

    /**
     * 该条目对应的 [FileLocation]。
     *
     * ⚠️ 远程条目**必须**转成 `RemotePath`：否则 `BrowserState.openEntry` 会拿一条
     * 服务端路径去本地文件系统里找，症状是"点远程文件夹跳回本机"（见 [remote]）。
     *
     * `channel` 用 `GrantMethod.NATIVE`：与 `RemoteFileRepository` 的既有约定一致
     * （网络存储复用 `RemotePath` 这个变体，`channel` 对它没有语义，见那里的类注释）。
     */
    fun toLocation(): FileLocation = document ?: if (remote) {
        // ── 0.1.24 t8：带上 configId ────────────────────────────────────────
        //
        // 不带它，导航层就无法回答"这一栏属于哪条网络存储"，于是"断开配置 A 时
        // 该让哪一栏回落"只能拿 `path` 去比 —— 两条配置 chroot 到同一个根时
        // `path` 完全相同 ⇒ **必然误伤另一栏**（用户原话禁的就是这一条）。
        //
        // ⚠️ `configIdOf` 返回 `null` 时，本层**必须**把它原样传下去，**不得**在这里
        // 当作"没有配置"而提前返回 / 抛异常。理由：能走到 `remote == true` 这一支，
        // 就说明它**确实是**远程路径（类型已经表达了这一点），所以 `configId == null`
        // 只可能是"解析不出来"（异常存档：`id` 里含 `/` 之类）。
        // 这个 `null` 的语义由 `FileLocation.RemotePath.configId` 的 KDoc 定义：
        // **"不知道"，不是"没有"**。调用方（断开花落）遇到它应当**不动这一栏** ——
        // 宁可不回落，也绝不错误地踢掉别的栏。
        FileLocation.RemotePath(GrantMethod.NATIVE, path, RemoteConfig.configIdOf(id))
    } else {
        FileLocation.LocalPath.of(path)
    }

    /** 便于界面显示的大小文本（目录返回空串）。 */
    fun displaySize(): String = if (isDirectory || size < 0) "" else humanSize(size)
}

/** 列表排序字段。 */
enum class SortField {
    NAME,
    SIZE,
    TIME,
    TYPE,
    ;

    /** 用于界面菜单展示的名称。 */
    val label: String
        get() = when (this) {
            NAME -> "名称"
            SIZE -> "大小"
            TIME -> "时间"
            TYPE -> "类型"
        }
}

/** 排序方向。 */
enum class SortDirection {
    ASC,
    DESC,
    ;

    /** 反方向。 */
    val flipped: SortDirection
        get() = if (this == ASC) DESC else ASC

    /** 用于界面菜单展示的名称。 */
    val label: String
        get() = if (this == ASC) "升序" else "降序"
}

/**
 * 排序配置。
 *
 * @property field 排序字段。
 * @property direction 升 / 降序。
 * @property foldersFirst 目录是否恒置顶（默认 `true`，文件管理器惯例）。
 */
data class SortOrder(
    val field: SortField = SortField.NAME,
    val direction: SortDirection = SortDirection.ASC,
    val foldersFirst: Boolean = true,
) {
    /** 切换字段；同字段再点一次则翻转方向。 */
    fun toggle(field: SortField): SortOrder =
        if (this.field == field) copy(direction = direction.flipped) else copy(field = field, direction = SortDirection.ASC)

    companion object {
        /** 默认：按名称升序、目录置顶。 */
        val DEFAULT: SortOrder = SortOrder()
    }
}

/**
 * 列表过滤配置。
 *
 * @property keyword 名称关键词（大小写不敏感）；空串表示不过滤。
 * @property extensions 只显示这些扩展名（小写、不含点）；空集表示不过滤。
 * @property showHidden 是否显示隐藏条目。
 * @property directoriesOnly 仅显示目录（「只看文件夹」开关）。
 */
data class ListFilter(
    val keyword: String = "",
    val extensions: Set<String> = emptySet(),
    val showHidden: Boolean = false,
    val directoriesOnly: Boolean = false,
) {
    /** 是否存在任何生效的过滤条件。 */
    val isActive: Boolean
        get() = keyword.isNotBlank() || extensions.isNotEmpty() || !showHidden || directoriesOnly

    companion object {
        /** 默认配置：不过滤、不显示隐藏条目。 */
        val DEFAULT: ListFilter = ListFilter()
    }
}

/** 把字节数格式化成人类可读文本（B / KB / MB / GB / TB）。 */
fun humanSize(bytes: Long): String {
    if (bytes < 0) return ""
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble() / 1024.0
    var index = 0
    while (value >= 1024.0 && index < units.lastIndex) {
        value /= 1024.0
        index++
    }
    return if (value >= 100) {
        "${value.toInt()} ${units[index]}"
    } else {
        val rounded = kotlin.math.round(value * 10) / 10
        "$rounded ${units[index]}"
    }
}
