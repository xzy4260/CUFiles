package com.cufiles.data

import android.system.Os
import android.system.StructStat
import java.io.File

/**
 * 单次 `stat` 就能拿到的条目元数据。
 *
 * @property isDirectory 是目录。
 * @property size 字节数；目录为 `-1`（与 [FileEntry.size] 的约定一致）。
 * @property lastModified epoch millis。
 * @property permissions 权限位（来源见 [EntryStat.readWithLiveAccess]）。
 */
internal data class EntryStat(
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
    val permissions: EntryPermissions,
)

/**
 * `st_mode` 位运算工具（**纯函数，可被 JVM 单测完整覆盖**）。
 *
 * 刻意不复用 `android.system.OsConstants`：那些字段在 JVM 单测里是桩，取值不可靠；
 * 而 `S_IFMT` / `S_IFDIR` / 权限位是 POSIX 固定常量。这里的字面量已与
 * `OsConstants` 在 Android 16（API 36）上逐一核对：
 *
 * | 常量 | 取值 |
 * |---|---|
 * | `S_IFMT` | `0xF000`（0o170000） |
 * | `S_IFDIR` | `0x4000`（0o040000） |
 * | `S_IFREG` | `0x8000`（0o100000） |
 * | 读位 / 写位 / 执行位 | `0o444` / `0o222` / `0o111` |
 */
object ModeBits {

    /** 文件类型掩码（`S_IFMT`）。 */
    const val TYPE_MASK: Int = 0xF000

    /** 目录（`S_IFDIR`）。 */
    const val TYPE_DIR: Int = 0x4000

    /** 普通文件（`S_IFREG`）。 */
    const val TYPE_REGULAR: Int = 0x8000

    /** 符号链接（`S_IFLNK`）。`Os.stat` 会跟随链接，只有 `lstat` 才返回它。 */
    const val TYPE_SYMLINK: Int = 0xA000

    /** owner / group / other 的读位（0o444）。 */
    const val READ_BITS: Int = 0b100_100_100

    /** owner / group / other 的写位（0o222）。 */
    const val WRITE_BITS: Int = 0b010_010_010

    /** owner / group / other 的执行位（0o111）。 */
    const val EXEC_BITS: Int = 0b001_001_001

    /** `st_mode` 是否表示目录。 */
    fun isDirectory(mode: Int): Boolean = (mode and TYPE_MASK) == TYPE_DIR

    /**
     * 由 `st_mode` 推权限位。
     *
     * **口径与 [ShellListingParser.modeToPermissions] 完全一致**：任一身份位成立
     * 即视为成立（`ls -l` 的「mode 位」语义），而不是「当前进程此刻能否读写」。
     */
    fun permissions(mode: Int): EntryPermissions = EntryPermissions(
        readable = mode and READ_BITS != 0,
        writable = mode and WRITE_BITS != 0,
        executable = mode and EXEC_BITS != 0,
    )

    /** 由 `st_mode` / size / mtime 组装 [EntryStat]；目录的 size 统一成 `-1`。 */
    internal fun toEntryStat(mode: Int, size: Long, mtimeMillis: Long): EntryStat {
        val directory = isDirectory(mode)
        return EntryStat(
            isDirectory = directory,
            // 目录的 size 在文件管理器里没有意义（ext4 常见 4096），沿用 FileEntry 的约定。
            size = if (directory) -1L else size,
            lastModified = mtimeMillis,
            permissions = permissions(mode),
        )
    }
}

/**
 * 条目元数据读取器：**一次 `stat` 取全部字段**，替代 `java.io.File` 的六次系统调用。
 *
 * ## 为什么值得换（实测，API 36 / emulator-5554）
 * `java.io.File` 的每个访问器都是一次独立系统调用：
 *
 * | 调用 | 系统调用 | 实测单价（200 条目） |
 * |---|---|---|
 * | `isDirectory` / `length` / `lastModified` | `stat` | ≈ 0.017 ms/次 |
 * | `canRead` / `canWrite` / `canExecute` | **`access`** | ≈ 0.12 ms/次 |
 *
 * 也就是说原实现里 **3 次 `access` 占了约 70% 的时间**（`access` 在 FUSE 上不走
 * 属性缓存，每走一次都要回 MediaProvider 判权限）。改成「1 次 `stat` + 读 mode 位」后，
 * 200 条目 **96 ms → 3.7 ms**。
 *
 * ## 什么时候不能用 mode 位（这一点必须守住）
 * `mode` 位与「当前进程能否读写」在**共享存储**（`/storage/emulated/0` 等所有主卷路径）上实测完全一致，
 * 但在两类路径上会撒谎：
 *
 * 1. **共享存储之外**（`/system`、`/vendor`、`/data`… root 拥有的路径）：
 *    mode 位明显高报可写（`/vendor` 12 条全错）。这些路径能通过路径栏输入到达，
 *    所以这里**保留精确的 `access` 判定**，不为省时间而说谎。
 * 2. **`Android/data`、`Android/obb` 子树**：属主是各应用 uid、mode 是 `drwxrws--x`，
 *    看着可读可写，实际被 Android 11+ 的 FUSE 挡住。这里同样改用实时的 `access`。
 *
 * 判定用的是**前缀比较**（无规整、无分配），不在每个条目上跑
 * [StoragePaths.canonical] —— 后者本身就要 27 ms / 2000 条目。
 */
internal object EntryStatReader {

    /**
     * 是否启用「单次 stat」快路径。
     *
     * 关掉即退回 `java.io.File` 的逐项调用（与 0.4.0 行为完全一致），
     * 供单测与极端环境对照。
     */
    internal var useFastPath: Boolean = true

    /** `Os.stat` 一个路径；取不到（不存在 / 无权限 / 单测桩）返回 `null`。 */
    fun statOrNull(path: String): StructStat? = try {
        Os.stat(path)
    } catch (_: Throwable) {
        // 单测里 android.system.Os 是桩（isReturnDefaultValues 下返回 null）；
        // 真机上是 ENOENT / EACCES。两种都退化为「这一条走慢路径」。
        null
    }

    /**
     * 读一个条目。整个方法**不抛异常**。
     *
     * @param file 条目（通常来自 `File.listFiles()`）。
     * @param parentPath 父目录**已规整**的绝对路径；非 null 时用它拼子路径，
     *   省掉每条目一次 [StoragePaths.canonical]。
     * @param trustModeBits 该目录下的条目能否信任 mode 位（由
     *   [trustsModeBits] 按目录算一次）；为 false 时权限走实时 `access`。
     */
    fun read(file: File, parentPath: String?, trustModeBits: Boolean): EntryStat {
        if (useFastPath) {
            val fast = readFast(file, parentPath, trustModeBits)
            if (fast != null) return fast
        }
        return readSlow(file)
    }

    /**
     * 某个目录下的条目能否只信 `st_mode`。
     *
     * 只有共享存储主卷（且不在 `Android/data`、`Android/obb` 子树里）可以 —— 这是
     * 实测 1328 个条目零差异的那个集合。其它一律实时 `access`，宁慢不说谎。
     */
    fun trustsModeBits(parentPath: String): Boolean =
        isFastSharedStorage(parentPath) && !StoragePaths.isRestrictedAndroidPath(parentPath)

    @Suppress("ReturnCount")
    private fun readFast(file: File, parentPath: String?, trustModeBits: Boolean): EntryStat? {
        val path = childPath(file, parentPath)
        val st = statOrNull(path) ?: return null
        val base = ModeBits.toEntryStat(
            mode = st.st_mode,
            size = st.st_size,
            // struct stat 的 mtime 精度是秒；FileEntry 的约定是 epoch millis。
            mtimeMillis = st.st_mtime * 1000L,
        )
        // 目录级判过「这一层能不能信 mode 位」，但**还要**单独挡一下
        // `Android/data` / `Android/obb` 这两个目录本身：列 `Android/` 时它们
        // 属于「可信任的父目录」，而它们的 mode 位恰好是 `drwxrws--x` 看着可读、
        // 实际 EACCES。这里用**纯前缀比较**（不规整、不分配）补救，
        // 绝不能换成 StoragePaths.isRestrictedAndroidPath —— 后者内部做完整
        // 路径规整，2000 条目上会白烧 60+ ms。
        if (trustModeBits && !isRestrictedRaw(path)) return base
        // 不可信时只补一次权限判定：类型 / 大小 / 时间仍来自同一次 stat。
        return base.copy(permissions = livePermissions(file))
    }

    /**
     * 已经规整过的绝对路径上的受限判断（**纯前缀比较，零分配、零规整**）。
     *
     * 必须同时覆盖「目录本身」与「目录之下」：
     * - 列 `Android/` 时，`data` / `obb` 这两个**子项**正是受限目录本身，
     *   它们的 `st_mode` 是 `drwxrws--x`（看着可读），实际 EACCES；
     * - 列 `Android/data/` 时进来的每个条目都在受限子树里。
     *
     * 只比较 4 个完整字符串前缀 / 两个等值，比
     * [StoragePaths.isRestrictedAndroidPath]（内部做完整路径规整）快两个数量级，
     * 因此可以放在每条目上。
     */
    internal fun isRestrictedRaw(path: String): Boolean {
        val primary = StoragePaths.PRIMARY
        val data = "$primary/Android/data"
        val obb = "$primary/Android/obb"
        if (path == data || path == obb) return true
        if (path.length <= data.length) {
            // 比 `…/Android/data` 还短或等长却没命中：不可能是它的子路径。
            return false
        }
        return path.startsWith("$data/") || path.startsWith("$obb/")
    }

    /** 逐项调用 `java.io.File`（0.4.0 的原路径），兜底用。 */
    private fun readSlow(file: File): EntryStat {
        val isDir = try {
            file.isDirectory
        } catch (_: SecurityException) {
            false
        }
        val size = try {
            if (isDir) -1L else file.length()
        } catch (_: SecurityException) {
            -1L
        }
        val modified = try {
            file.lastModified()
        } catch (_: SecurityException) {
            0L
        }
        return EntryStat(
            isDirectory = isDir,
            size = size,
            lastModified = modified,
            permissions = livePermissions(file),
        )
    }

    /** 三次 `access`（`File.canRead/canWrite/canExecute` 的底层就是它们）。 */
    private fun livePermissions(file: File): EntryPermissions = EntryPermissions(
        readable = try {
            file.canRead()
        } catch (_: SecurityException) {
            false
        },
        writable = try {
            file.canWrite()
        } catch (_: SecurityException) {
            false
        },
        executable = try {
            file.canExecute()
        } catch (_: SecurityException) {
            false
        },
    )

    /**
     * 子条目的绝对路径。
     *
     * `File.listFiles()` 给出的 `File`，其 `absolutePath` 就是「父路径 + `/` + 名字」；
     * 父目录已经规整过（不含 `.`/`..`/多余斜杠），子项因此天然规整，
     * 不必再跑 [StoragePaths.canonical]（2000 条目上值 27 ms）。
     */
    private fun childPath(file: File, parentPath: String?): String {
        val name = file.name
        if (parentPath == null || name.isEmpty()) return file.absolutePath
        return if (parentPath.endsWith("/")) parentPath + name else "$parentPath/$name"
    }

    /** 共享存储主卷前缀判断：纯前缀比较，不做 [StoragePaths.canonical]。 */
    private fun isFastSharedStorage(path: String): Boolean {
        val primary = StoragePaths.PRIMARY
        if (path == primary || path.startsWith("$primary/")) return true
        // `/sdcard` 与 `/storage/self/primary` 是别名；它们只在入口处规整一次，
        // 能走到这里的父路径基本都是规整后的主卷路径，这两个分支只作兜底。
        return path == StoragePaths.SDCARD || path.startsWith("${StoragePaths.SDCARD}/")
    }
}
