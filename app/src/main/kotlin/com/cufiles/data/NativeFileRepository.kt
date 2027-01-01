package com.cufiles.data

import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.LocalCapabilities
import com.cufiles.core.NativePermission
import com.cufiles.core.Paths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 原生通道仓库：`java.io.File` 直接列目录。
 *
 * - 支持 [FileLocation.LocalPath]；`RemotePath` 仅当通道为 [GrantMethod.NATIVE] 时接受；
 * - 路径先经 [StoragePaths.canonical] 规整，`/sdcard`、`/storage/self/primary`
 *   自动映射到 `/storage/emulated/0`；
 * - 权限与 SDK 差异由 [StoragePaths.canReadNatively] 判定，不可读时返回
 *   [FileOperationError.PermissionDenied] 而不是抛异常；
 * - 实际 I/O 在 [ioDispatcher] 上执行，默认 `Dispatchers.IO`。
 *
 * **权限事实的来源（F-01 修复的关键）**：优先用 [livePermission] **每次直查系统**，
 * 而不是读构造时拍下的布尔值或任何全局缓存。进程被系统回收后重建时，
 * `AccessModes.nativePermission` 可能仍停在默认 `NONE`（授权页没跑过），
 * 若仓库信这个缓存，就会出现「appops 明明是 allow、UI 却报没权限」的两栏 0 项。
 * 直查 `Environment.isExternalStorageManager()` 是纯读，代价可忽略，却从根上
 * 消灭了「缓存陈旧」这一整类问题。
 *
 * @param sdkInt 当前 SDK，默认 `Build.VERSION.SDK_INT`。
 * @param hasLegacyRead 是否持有 `READ_EXTERNAL_STORAGE`（[livePermission] 为 null 时的兜底）。
 * @param hasManageStorage 是否持有 `MANAGE_EXTERNAL_STORAGE`（同上，API 30+）。
 * @param ioDispatcher IO 调度器，单测可注入。
 * @param permissionOverride 覆盖权限判定（单测用）：返回 `null` 表示走默认判定。
 * @param livePermission 实时权限读取器；非 null 时**每次**判定都以它为准。
 * @param mountTypes 挂载表（`挂载点 → fstype`）提供者，1.7.2 新增。
 *   **生产上不要传**（缺省真的读 `/proc/self/mountinfo`）；单测必须传一个显式表 ——
 *   理由见 [pseudoFilesystemMounts]。
 */
class NativeFileRepository(
    private val sdkInt: Int = Companion.currentSdk(),
    private val hasLegacyRead: Boolean = false,
    private val hasManageStorage: Boolean = false,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val permissionOverride: ((String) -> Boolean?)? = null,
    private val livePermission: (() -> NativePermission)? = null,
    /**
     * 挂载表提供者（1.7.2，见 [StoragePaths.isPseudoFilesystem]）。
     *
     * ## 为什么必须可注入（这是被一次**测试失败**逼出来的）
     *
     * 伪文件系统判据读的是 `/proc/self/mountinfo` —— 那是**运行环境**的事实。
     * 在真机上它描述 Android；在 JVM 单测里它描述**开发机**。而开发机的临时目录
     * （`TemporaryFolder`）通常落在宿主机 `/tmp` 上，很多发行版把 `/tmp` 挂成
     * `tmpfs` —— 于是"造一棵临时目录树来验证求和"会**莫名其妙**被判成伪文件系统、
     * 直接返回 `Unsupported`。
     *
     * 那次失败本身是对的（判据在工作），但它说明：**测试不能依赖宿主的挂载表**。
     * 所以判据的来源做成可注入，测试传 `{ emptyMap() }`（= 不过滤），
     * 而过滤逻辑本身由 `T2PseudoFilesystemTest` 用显式构造的挂载表逐条钉住。
     *
     * 缺省 `null` ⇒ 真的读 `/proc/self/mountinfo`（生产路径）。
     */
    private val mountTypes: (() -> Map<String, String>)? = null,
) : FileRepository {

    /**
     * 本次调用要用哪份挂载表：注入了就用注入的，否则真读一次。
     *
     * 刻意**每次现读**而不是构造时缓存：`/proc` 只在启动早期挂好，但用户可能
     * 在 App 运行期间挂载/卸载（SD 卡、`adb shell mount`）。一次读 156 行文本
     * 是微秒级，而统计本身动辄几十毫秒。
     */
    private fun pseudoFilesystemMounts(): Map<String, String> =
        mountTypes?.invoke() ?: StoragePaths.mountTypes()

    /**
     * 当前生效的原生权限事实。
     *
     * 有 [livePermission] 就直查（[NativePermissionProbe.read]），否则退回构造时传入的布尔值。
     * 每次判定都重新取，**不做任何跨调用缓存**。
     */
    private fun effectivePermission(): NativePermission {
        livePermission?.let { return it() }
        return when {
            hasManageStorage -> NativePermission.MANAGE_ALL
            hasLegacyRead -> NativePermission.LEGACY_READ
            else -> NativePermission.NONE
        }
    }

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> = withContext(ioDispatcher) {
        val path = localPathOf(location) ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        listLocal(path, sort, filter)
    }

    override suspend fun existsAsDirectory(location: FileLocation): Boolean = withContext(ioDispatcher) {
        val path = localPathOf(location) ?: return@withContext false
        try {
            File(path).isDirectory
        } catch (_: SecurityException) {
            false
        }
    }

    override suspend fun isReadable(location: FileLocation): Boolean = withContext(ioDispatcher) {
        val path = localPathOf(location) ?: return@withContext false
        // 1.7.2：共享存储之外的路径不再被权限位提前判死，改为**真的试一次**
        // `isDirectory` + `listFiles()` 的可见性 —— 见 [permissionAllowsRaw]。
        if (!permissionAllowsRaw(path)) return@withContext false
        try {
            val dir = File(path)
            dir.isDirectory && canListChildren(dir)
        } catch (_: SecurityException) {
            false
        }
    }

    /** 真的能不能列（`listFiles()` 返回非 null）。纯读，已取消/失败都算 `false`。 */
    private fun canListChildren(dir: File): Boolean = try {
        // `listFiles()` 在 EACCES 上返回 null；不该在这里为了"探测"而读整层，
        // 但 `File.list()`（只要名字）在多数 ROM 上等价且更轻 —— 仍用 listFiles
        // 是因为它与真正的列目录走**同一条**系统调用语义（踩过 FUSE 上 `list()`
        // 能与 `listFiles()` 不一致的 ROM）。
        dir.listFiles() != null
    } catch (_: SecurityException) {
        false
    } catch (_: RuntimeException) {
        // 个别 ROM 在 EACCES 时抛的不是 SecurityException（与 LocalDirectoryChildren 同口径）。
        false
    }

    /**
     * 原生通道对 [location] 有没有**权限**（1.6.1 混合读取的降级判据）。
     *
     * ## 它与 `list()` 里那次判定**同源**
     *
     * `listLocal` 第一件事就是 [permissionAllowsRaw]，不合格直接返回
     * `PermissionDenied`。这里用**完全相同的表达式**，因此不会出现
     * 「canAccess 说行、list 说不行」的双真值源。
     *
     * ## 为什么必须有它
     *
     * [isReadable] / [existsAsDirectory] 返回的是布尔，`false` 有两种含义：
     * 「路径不存在」与「我没权限判断」。`HybridFileRepository` 靠本方法把两种情况
     * 分开，否则无权限会被当成"确定不存在"，降级链不触发 —— 用户在一个
     * Shizuku/Root 明明能读的目录上被拒绝。
     *
     * ## 1.7.2：共享存储之外**恒为 true**（"我可以试"，用户第 ④ 条）
     *
     * `/system` 能列、`/data` 不能列，这个区别**只有真的去 `opendir` 才知道**，而
     * `canAccess` 的语义是"我有没有权限**判断**"—— 对系统路径，答案永远是
     * "有，我去试"。判成 `false` 会让 `HybridFileRepository` 把原生的真实结论
     * 当成"不可信"，白白降级到 Shizuku / Root（每级一次 binder 往返 / `su` 冷启动），
     * 最终在没配特权通道的设备上给出一句「读取失败，请检查授权器设置」。
     *
     * 注意：只判权限 / 路径归属，**不**判 `File(path).exists()`。后者是会走一次
     * `stat` 的 I/O，把它放进降级判据里会让"目录不存在"也触发一次特权通道尝试
     * （每条路径多一次 `su` / binder 往返）。目录存不存在由各级自己的
     * `existsAsDirectory` 回答。
     */
    override suspend fun canAccess(location: FileLocation): Boolean = withContext(ioDispatcher) {
        val path = localPathOf(location) ?: return@withContext false
        permissionAllowsRaw(path)
    }

    override fun parentOf(location: FileLocation): FileLocation? {
        val path = localPathOf(location) ?: return null
        val parent = Paths.volumeParentOrNull(path) ?: return null
        return when (location) {
            // 本地仓库**刻意接受** `RemotePath(channel = NATIVE)`（见 `localPathOf` 的
            // 同一条判据）：它把这种位置当本地路径处理，所以 `parentOf` 也保持类型不变、
            // 只把路径换成父级 —— 这是**配套设计**，不是笔误。
            //
            // ⚠️ 但必须**沿用 `configId`**（0.1.24 t10）：
            // 降级链（`HybridFileRepository`）会把任意 location 先交给本地仓库这一级，
            // 于是"远端位置从这里中转一次"是真实路径。若不传，`configId` 会在中转处
            // 静默丢成 null ⇒ 产出的父级位置进入导航后，按 `configId` 做的判据
            // （`RemoteSessionRoot.isAtRoot(configId, path)`）全部失效。
            //
            // 注意：这不是在掩盖"路由错误"。路由错误的可观测症状是**路径算错**，
            // 而不是 `configId` 丢 —— 两者独立，补这个不会遮住那个。
            is FileLocation.RemotePath ->
                FileLocation.RemotePath(location.channel, parent, location.configId)
            else -> FileLocation.LocalPath.of(parent)
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // 能力判定 + 删除 / 重命名（0.1.24 / T2）
    // ═══════════════════════════════════════════════════════════════════

    /**
     * 本地通道的能力判定。
     *
     * ## 判据来源（三件事，逐条都有依据）
     *
     * 1. **虚拟根**：`/`、`/storage`、`/storage/emulated/0`。它们是"容器"而不是
     *    真实条目 —— `rm -rf /storage/emulated/0` 是灾难，而界面上把卷根当普通
     *    文件夹的菜单项画出来正是通往那个灾难的路；
     * 2. **只读 / 权限不足**：`File.canWrite()`。注意它在这一层**不用 mode 位**：
     *    mode 位在共享存储之外会高报可写（`/vendor` 实测 12 条全错），
     *    而删除/改名是**破坏性**动作，宁可多一次 `access` 系统调用；
     * 3. **符号链接**：`Files.isSymbolicLink`（`lstat`，不跟随）。链接可以
     *    删除/改名（作用于链接本身），但**不能**往里写内容。
     *
     * ## 为什么 `COPY` / `MOVE` 总是允许
     *
     * 它们是"从读出发"的动作：源侧只需要可读，目标侧的可写性由
     * [com.cufiles.core.LocalCapabilities.forTargetOf] 在**发起时**对另一栏判定。
     * 在这里按源侧拒绝会让"只读目录里的文件复制出去"变成一个做不到的操作。
     */
    override suspend fun capabilityOf(
        location: FileLocation,
        action: FileAction,
        entry: FileEntry?,
    ): Capability = withContext(ioDispatcher) {
        val path = localPathOf(location)
            ?: return@withContext Capability.deny(CapabilityDenial.LOCATION_TYPE, "这不是本地路径")
        val scope = try {
            probeLocal(path)
        } catch (_: SecurityException) {
            null
        } ?: return@withContext Capability.deny(CapabilityDenial.PERMISSION_DENIED)
        // unlink 取决于父目录，尤其是只读文件或指向只读目标的链接。
        val writable = if (action == FileAction.DELETE) {
            try { File(path).parentFile?.canWrite() == true } catch (_: SecurityException) { false }
        } else scope.writable
        LocalCapabilities.of(
            writable = writable,
            isVirtualRoot = scope.virtualRoot,
            isSymlink = scope.symlink,
            isDirectory = scope.directory,
        )[action] ?: Capability.DENIED_UNKNOWN
    }

    /**
     * 删除文件 / 空目录 / **符号链接本身**。
     *
     * ## 链接：删的是链接，不是目标（硬约束）
     *
     * `java.io.File.delete()` 在符号链接上调用 `unlink(2)`，**不**跟随 ——
     * 这正是我们要的语义。因此这里刻意**不**用任何递归删除工具：
     * 已确认删除整棵目录时，由 [deleteConfirmedDirectory] 负责逐项处理。
     */
    override suspend fun delete(location: FileLocation): FileResult<Unit> = withContext(ioDispatcher) {
        val path = localPathOf(location)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        if (isVirtualRootPath(path)) {
            return@withContext FileResult.fail(FileOperationError.IoFailure(VirtualRootFailure(path)))
        }
        val file = File(path)
        val exists = try {
            file.exists() || isSymlinkPath(path)
        } catch (_: SecurityException) {
            return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        }
        if (!exists) return@withContext FileResult.fail(FileOperationError.NotFound)
        // 非空目录：拒绝（递归删除不在本方法的语义里，见上）。
        if (file.isDirectory && !isSymlinkPath(path)) {
            val children = try {
                file.listFiles()
            } catch (_: SecurityException) {
                null
            } ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
            if (children.isNotEmpty()) {
                return@withContext FileResult.fail(FileOperationError.IoFailure(DirectoryNotEmptyFailure(path)))
            }
        }
        val deleted = try {
            file.delete()
        } catch (e: SecurityException) {
            return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        } catch (e: IOException) {
            return@withContext FileResult.fail(FileOperationError.IoFailure(e))
        }
        if (deleted) {
            FileResult.ok(Unit)
        } else {
            FileResult.fail(FileOperationError.PermissionDenied)
        }
    }

    /**
     * 只有确认框批准的本地目录走这里。按后序删除，直接枚举磁盘条目（含隐藏项），
     * 不使用搜索结果或浏览器过滤器。遇到链接只删除链接本身，不进入其他挂载点。
     */
    override suspend fun deleteConfirmedDirectory(location: FileLocation): FileResult<Unit> = withContext(ioDispatcher) {
        if (location !is FileLocation.LocalPath) return@withContext FileResult.fail(FileOperationError.Unsupported)
        val path = StoragePaths.canonical(location.path)
        val root = File(path)
        val mounts = pseudoFilesystemMounts().keys
        if (path != location.path || !root.isAbsolute) return@withContext FileResult.fail(FileOperationError.InvalidName)
        if (isVirtualRootPath(path) || path in mounts ||
            root.parent == "/storage" || root.parent == "/storage/emulated"
        ) return@withContext FileResult.fail(FileOperationError.IoFailure(VirtualRootFailure(path)))
        if (!permissionAllowsRaw(path)) return@withContext FileResult.fail(deniedError(path, listing = true))

        // 用显式栈避免深目录递归溢出。每层在子项处理完毕后只尝试一次 rmdir。
        val pending = ArrayDeque<Pair<File, Boolean>>()
        pending.addLast(root to false)
        var current = root
        var removed = 0
        try {
            while (pending.isNotEmpty()) {
                ensureActive()
                val (file, visited) = pending.removeLast()
                current = file
                if (!visited && directoryWithoutFollowingLinks(file)) {
                    if (file.path in mounts) throw IOException("不能删除挂载点")
                    if (file != root && !permissionAllowsRaw(file.path)) throw IOException("没有读取权限")
                    val children = file.listFiles() ?: throw IOException("无法列出文件夹内容")
                    pending.addLast(file to true)
                    for (child in children) pending.addLast(child to false)
                } else {
                    if (!file.delete()) throw IOException("条目受保护或目录内容有变化")
                    removed++
                }
            }
            FileResult.ok(Unit)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // 一个子项也未动过时才允许权限回退。部分删除后保留实际失败项。
            val failure = when {
                removed == 0 && current == root && !root.exists() && !isSymlinkPath(path) -> FileOperationError.NotFound
                removed == 0 && current == root && !root.canRead() -> FileOperationError.PermissionDenied
                else -> FileOperationError.IoFailure(DirectoryDeletionFailure(current.name, removed, e))
            }
            FileResult.fail(failure)
        }
    }

    private fun directoryWithoutFollowingLinks(file: File): Boolean =
        if (currentSdk() in 24..25) {
            ModeBits.isDirectory(android.system.Os.lstat(file.path).st_mode)
        } else {
            Files.readAttributes(
                file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
                java.nio.file.LinkOption.NOFOLLOW_LINKS,
            ).isDirectory
        }

    /**
     * 重命名为 [newName]（同一父目录内）。
     *
     * 目标已存在 ⇒ [FileOperationError.AlreadyExists]：**默认不覆盖**。
     * 用户对"同名默认跳过并提示，不覆盖"的要求同样适用于改名 ——
     * 静默覆盖一个同名文件是不可恢复的。
     *
     * 符号链接的改名同样作用于链接本身（`Files.move` 的 `NOFOLLOW` 语义）。
     */
    override suspend fun rename(location: FileLocation, newName: String): FileResult<FileEntry> =
        withContext(ioDispatcher) {
            val trimmed = newName.trim()
            if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\u0000') ||
                trimmed == "." || trimmed == ".."
            ) {
                return@withContext FileResult.fail(FileOperationError.InvalidName)
            }
            val path = localPathOf(location)
                ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
            if (isVirtualRootPath(path)) {
                return@withContext FileResult.fail(FileOperationError.IoFailure(VirtualRootFailure(path)))
            }
            val source = File(path)
            if (!source.exists() && !isSymlinkPath(path)) {
                return@withContext FileResult.fail(FileOperationError.NotFound)
            }
            val parentPath = Paths.parentOrNull(path) ?: return@withContext FileResult.fail(FileOperationError.NotFound)
            // 新名字与旧名字相同 ⇒ 幂等成功（界面可能重复触发）。
            if (trimmed == source.name) {
                return@withContext FileResult.ok(source.toEntry(parentPath))
            }
            val target = File(parentPath, trimmed)
            if (target.exists() || isSymlinkPath(target.path)) return@withContext FileResult.fail(FileOperationError.AlreadyExists)
            try {
                Files.move(source.toPath(), target.toPath())
            } catch (_: FileAlreadyExistsException) {
                return@withContext FileResult.fail(FileOperationError.AlreadyExists)
            } catch (e: SecurityException) {
                return@withContext FileResult.fail(FileOperationError.PermissionDenied)
            } catch (e: IOException) {
                return@withContext FileResult.fail(FileOperationError.IoFailure(e))
            }
            FileResult.ok(target.toEntry(parentPath))
        }

    /** 一次 `lstat` 风格的本地探测（只读，不抛）。 */
    private fun probeLocal(path: String): LocalProbe? {
        val symlink = isSymlinkPath(path)
        val file = File(path)
        val exists = try {
            file.exists() || symlink
        } catch (_: SecurityException) {
            return null
        }
        if (!exists) return null
        val directory = if (symlink) {
            // 链接本身不是目录 —— 它的**类型**是"符号链接"。但在浏览器里
            // 它通常要表现成它所指向的东西（可进入），因此这里按目标判。
            try {
                file.isDirectory
            } catch (_: SecurityException) {
                false
            }
        } else {
            try {
                file.isDirectory
            } catch (_: SecurityException) {
                false
            }
        }
        val writable = try {
            file.canWrite()
        } catch (_: SecurityException) {
            false
        }
        return LocalProbe(
            directory = directory,
            writable = writable,
            symlink = symlink,
            virtualRoot = isVirtualRootPath(path),
        )
    }

    /** 符号链接判定（用 `java.nio` 的 `NOFOLLOW` 语义；API 26+，低版本优雅退化）。 */
    private fun isSymlinkPath(path: String): Boolean = try {
        if (currentSdk() in 24..25) {
            (android.system.Os.lstat(path).st_mode and ModeBits.TYPE_MASK) == ModeBits.TYPE_SYMLINK
        } else Files.isSymbolicLink(File(path).toPath())
    } catch (_: Throwable) {
        false
    }

    /**
     * 虚拟根：文件系统根与共享存储卷根。
     *
     * 为什么把 `/storage/emulated/0` 也算进来：用户眼里它就是"内部存储"这个
     * **位置**，不是可以改名/删除的文件夹。允许对它 rename 会让整个内部存储
     * 从一个路径下消失（而所有应用都还指着旧路径）。
     */
    private fun isVirtualRootPath(path: String): Boolean {
        val normalized = StoragePaths.canonical(path)
        return normalized == "/" ||
            normalized == "/storage" ||
            normalized == StoragePaths.PRIMARY ||
            normalized == "/storage/emulated"
    }

    /** 探测结果（内部用）。 */
    private data class LocalProbe(
        val directory: Boolean,
        val writable: Boolean,
        val symlink: Boolean,
        val virtualRoot: Boolean,
    )

    /**
     * 递归统计这棵树的总体积（1.7.1 用户第 ⑦ 条）。
     *
     * 原生通道的实现就是 `java.io.File` 遍历 —— 但**上限 / 可取消 / 部分结果诚实**
     * 三条性质由 [com.cufiles.core.DirectorySizeSampler.measure] 提供，与 1.7.0 逐条一致。
     *
     * ## 为什么先判权限（而不是直接开扫）
     *
     * 无权限时 `File.listFiles()` 返回 `null`，遍历会把每棵子树都当成"读不到"跳过，
     * 最终得到一个 `0B` —— 而用户第 ⑦ 条明确要求：**读不到就什么都不显示**。
     * 判据与 [list] 里那次判定**同源**（[permissionAllowsRaw]），因此不会出现
     * 「list 说没权限、statTree 却给了一个数字」。
     *
     * 注意：无权限时返回 [FileOperationError.PermissionDenied]（而不是 `Ok(0B)`）——
     * `HybridFileRepository` 靠它**触发降级**（与 `list` 完全同一条链）。
     *
     * ## 1.7.2：这条前置判定只对**共享存储**有意义
     *
     * 见 [permissionAllowsRaw]：系统路径（`/`、`/system`、`/vendor`…）不受
     * `MANAGE_EXTERNAL_STORAGE` 约束，直接开扫，读不到的子树由
     * `DirectorySizeSampler` 逐棵如实计入 `unreadable`。
     */
    override suspend fun statTree(
        location: FileLocation,
        limits: DirectorySizeLimits,
    ): FileResult<DirectorySizeResult> = withContext(ioDispatcher) {
        val path = localPathOf(location)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        // 判据与 [list] 里那次**同源**（[permissionAllowsRaw]）—— 1.7.2 起它对
        // 共享存储之外的路径恒为 true（"允许尝试"），由真实 I/O 给答案。
        if (!permissionAllowsRaw(path)) {
            return@withContext FileResult.fail(deniedError(path, listing = true))
        }
        // ── 1.7.2 修订（captain 拍板）：伪文件系统**不显示大小** ──────────────
        //
        // `/proc`、`/sys`、`/dev` 这类文件系统里 `st_size` 不是"占用空间"：
        // 实测 `/proc` 我们算出 4.47GB，而 `du -sk /proc` 是 **0**，
        // `/proc` 里最大的单文件只有 44969 字节。对文件管理器来说那个数字**是错的**。
        //
        // 返回 `Unsupported`（而不是 0B）⇒ 界面什么都不显示（副标题只剩日期），
        // 这正是"没有这个语义"的正确表达 —— 与网络存储同一条口径。
        // 判据走 fstype（`/proc/self/mountinfo`），不是路径名猜测。
        if (StoragePaths.isPseudoFilesystem(path, pseudoFilesystemMounts())) {
            PrivilegeLog.debug(
                "Native",
                "统计大小：$path 位于伪文件系统（st_size 不是占用空间），不显示大小",
            )
            return@withContext FileResult.fail(FileOperationError.Unsupported)
        }
        try {
            // 遍历本身在 `DirectorySizeSampler.measure` 里（它不碰 `java.io.File`，
            // 只吃 `DirectoryChildrenLister`），因此上限 / 取消 / 跳过四条分支
            // 被 `DirectorySizeTest` 用假树逐条钉住。
            //
            // `realPath` 传的是 `File.canonicalPath` —— 1.7.2 取消条目上限后，
            // **软链成环**不再有"6 万次迭代"这个天然刹车，见 `measure` 的环检测说明。
            // 代价是每个**目录**一次 `realpath`（不是每个文件）。
            val result = com.cufiles.core.DirectorySizeSampler.measure(
                root = path,
                lister = com.cufiles.core.LocalDirectoryChildren,
                limits = limits,
                realPath = com.cufiles.core.LocalDirectoryChildren::realPathOf,
            )
            // 根目录读不到 ⇒ **没有结果**（不是 0B）。
            if (result.rootUnreadable) {
                FileResult.fail(deniedError(path, listing = true))
            } else {
                FileResult.ok(result)
            }
        } catch (e: SecurityException) {
            FileResult.fail(deniedError(path, listing = true))
        }
    }

    override fun localPathOf(location: FileLocation): String? = when (location) {
        is FileLocation.LocalPath -> StoragePaths.canonical(location.path)
        is FileLocation.RemotePath -> if (location.channel == GrantMethod.NATIVE) {
            StoragePaths.canonical(location.path)
        } else {
            null
        }
        is FileLocation.SafUri -> null
    }

    /**
     * 在 [parent] 下创建文件夹或空文件。整个操作在 [ioDispatcher] 上执行。
     *
     * 错误映射：权限不足 → [FileOperationError.PermissionDenied]；父目录不存在 →
     * [FileOperationError.NotFound]；父路径不是目录 → [FileOperationError.NotDirectory]；
     * 名称非法 → [FileOperationError.InvalidName]；目标已存在 →
     * [FileOperationError.AlreadyExists]；其余 → [FileOperationError.IoFailure]。
     */
    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> = withContext(ioDispatcher) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\u0000') || trimmed == "." || trimmed == "..") {
            return@withContext FileResult.fail(FileOperationError.InvalidName)
        }
        val parentPath = localPathOf(parent)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        val dir = try {
            File(parentPath)
        } catch (e: SecurityException) {
            return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        }
        if (!dir.exists()) return@withContext FileResult.fail(FileOperationError.NotFound)
        if (!dir.isDirectory) return@withContext FileResult.fail(FileOperationError.NotDirectory)
        val writable = try {
            dir.canWrite()
        } catch (_: SecurityException) {
            false
        }
        if (!writable) return@withContext FileResult.fail(FileOperationError.PermissionDenied)

        val target = File(dir, trimmed)
        val exists = try {
            target.exists()
        } catch (_: SecurityException) {
            return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        }
        if (exists) return@withContext FileResult.fail(FileOperationError.AlreadyExists)
        val created = try {
            if (directory) target.mkdir() else target.createNewFile()
        } catch (e: SecurityException) {
            return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        } catch (e: IOException) {
            return@withContext FileResult.fail(FileOperationError.IoFailure(e))
        }
        if (!created) return@withContext FileResult.fail(FileOperationError.IoFailure(null))
        FileResult.ok(target.toEntry())
    }

    private fun listLocal(
        rawPath: String,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> {
        val path = StoragePaths.canonical(rawPath)
        // ── 1.7.2 用户第 ④ 条：**先试 I/O，只有共享存储才用权限位提前判死** ──
        //
        // 旧实现是"`canReadNatively` 说不行就立刻 PermissionDenied"，而那一条判据
        // 只描述**共享存储**。于是 `/`、`/system`、`/vendor` 这些与
        // `MANAGE_EXTERNAL_STORAGE` 毫无关系的路径，在没授那个权限时被整页判死 ——
        // 用户报的「不要因为没 root 完全不读」就是这个。
        //
        // 现在：共享存储内维持原有语义（没授权 ⇒ PermissionDenied，降级链照常触发）；
        // 之外一律**真的去 listFiles()**，读不了再按真实错误上报。见
        // [StoragePaths.requiresStorageGrant] 与 `docs/T2-SIZE-NOROOT.md` §2。
        if (!permissionAllowsRaw(path)) {
            return FileResult.fail(deniedError(path, listing = true))
        }

        val dir = File(path)
        val exists = try {
            dir.exists()
        } catch (_: SecurityException) {
            return FileResult.fail(FileOperationError.PermissionDenied)
        }
        if (!exists) return FileResult.fail(FileOperationError.NotFound)
        if (!dir.isDirectory) return FileResult.fail(FileOperationError.NotDirectory)

        val listed = try {
            dir.listFiles()
        } catch (e: SecurityException) {
            null
        } catch (e: IOException) {
            return FileResult.fail(FileOperationError.IoFailure(e))
        }
        // ── 1.7.2 用户第 ④ 条：`/` 的"尽可能读" ────────────────────────────
        //
        // 实测（API 36，无 root，`untrusted_app`）：`stat("/")` 成功，但
        // `File("/").listFiles()` 返回 null —— SELinux 允许 stat、不允许 readdir。
        // 1.7.1 到这里就直接 `PermissionDenied`，整页「读取失败」。
        //
        // 现在：**只有真正的文件系统根**走兜底名单（名字来自 `/proc/self/mountinfo`
        // + 固定软链/文件，见 [StoragePaths.rootFallbackNames]），其余路径照旧如实失败。
        // 兜底出来的条目**逐条**判可读，读不了的照样列出、由界面挂锁图标。
        val children = listed ?: rootFallbackChildren(path) ?: run {
            return FileResult.fail(deniedError(path, listing = true))
        }

        // 目录级一次性算好「这一层的 mode 位能不能信」，避免每条目重复判断。
        val trustModeBits = EntryStatReader.trustsModeBits(path)
        // 同理，`Android/data` / `Android/obb` 这一层的子目录名就是包名：
        // 判定一次、整层复用，而不是每条目再跑一遍后缀比较。
        val appDataRoot = AndroidAppDirs.isAppDataRoot(path)
        val entries = entriesOf(children, path, trustModeBits, appDataRoot)
        return FileResult.ok(FileSorter.sort(FileFilter.filter(entries, filter), sort))
    }

    /**
     * `/` 的兜底子项（只在 `listFiles("/")` 真的失败时调用）。
     *
     * 名字来自 [StoragePaths.rootFallbackNames]；这里把它们变成 `File` 并**逐个**
     * 让后续 `entriesOf` 去 stat / 判权限 —— 于是"读不了的条目"照样出现在列表里，
     * 只是 `permissions.readable == false`（界面显示锁图标）。
     *
     * @return 非根路径、或连兜底名单都拿不到时返回 `null`（调用方按普通失败处理）。
     */
    private fun rootFallbackChildren(path: String): Array<File>? {
        if (path != "/") return null
        val names = StoragePaths.rootFallbackNames()
        if (names.isEmpty()) return null
        val out = ArrayList<File>(names.size)
        for (name in names) {
            // `exists()` 会走一次 stat：它正是"这个名字真的存在吗"的判据。
            // 不存在（被裁掉的系统 / 老版本没有该文件）就跳过 —— 名单只提供候选。
            val child = File(path, name)
            val exists = try {
                child.exists()
            } catch (_: SecurityException) {
                false
            }
            if (exists) out.add(child)
        }
        return out.toTypedArray().takeIf { it.isNotEmpty() }
    }

    /**
     * 权限位是否**允许尝试**读取 [path]（1.7.2）。
     *
     * 与 [StoragePaths.canReadNatively] 的差别只有一处：**共享存储之外的路径不受
     * 存储权限约束**（那些路径的可读性由真实 I/O 决定，`MANAGE_EXTERNAL_STORAGE`
     * 对它们没有任何作用）。
     *
     * `permissionOverride` 仍然优先 —— 单测靠它把"有没有权限"钉成一个确定值。
     */
    private fun permissionAllowsRaw(path: String): Boolean {
        permissionOverride?.invoke(path)?.let { return it }
        if (!StoragePaths.requiresStorageGrant(path)) return true
        return StoragePaths.canReadNatively(
            path = path,
            sdkInt = sdkInt,
            hasLegacyRead = hasLegacyRead,
            hasManageStorage = hasManageStorage,
            permission = effectivePermission(),
        )
    }

    /**
     * 把 `listFiles()` 的数组转成 [FileEntry] 列表。
     *
     * ## 串行 vs 并行（实测得出的门限）
     * 取元数据是**纯系统调用、每一条互相独立**的工作，天然可并行。但线程池不是白来的：
     * 小目录（几十条）串行更快，只有条目多起来并行才划算。实测（API 36，共享存储）：
     *
     * | 条目数 | 串行 | 2 线程 | 4 线程 | 8 线程 |
     * |---|---|---|---|---|
     * | 200 | 14 ms | — | ~5 ms | ~5 ms |
     * | 2000 | 110 ms | 22 ms | 25 ms | 19 ms |
     *
     * 门限取 [PARALLEL_THRESHOLD]：低于它直接串行，避免给"打开一个只有 5 个文件的
     * 文件夹"凭空加一次线程调度。线程数按可用核数取，封顶 [MAX_PARALLELISM]，
     * 并**复用同一个池**（[MetadataPool]）——绝不为每次列目录新建线程。
     *
     * 注意：这条路径只并行 `stat`，**不并行** UI 回调；返回顺序由 [FileSorter] 决定，
     * 因此并行不改变任何用户可见的语义。
     */
    private fun entriesOf(
        children: Array<File>,
        parentPath: String,
        trustModeBits: Boolean,
        appDataRoot: Boolean = false,
    ): List<FileEntry> {
        val count = children.size
        if (count < PARALLEL_THRESHOLD) {
            val entries = ArrayList<FileEntry>(count)
            for (child in children) collect(entries, child, parentPath, trustModeBits, appDataRoot)
            return entries
        }
        val workers = minOf(Runtime.getRuntime().availableProcessors().coerceAtLeast(1), MAX_PARALLELISM)
        if (workers <= 1) {
            val entries = ArrayList<FileEntry>(count)
            for (child in children) collect(entries, child, parentPath, trustModeBits, appDataRoot)
            return entries
        }
        val chunk = (count + workers - 1) / workers
        val futures = ArrayList<Future<MutableList<FileEntry>>>(workers)
        for (index in 0 until workers) {
            val from = index * chunk
            val to = minOf(from + chunk, count)
            if (from >= to) break
            futures.add(
                MetadataPool.submit(
                    Callable {
                        val slice = ArrayList<FileEntry>(to - from)
                        for (position in from until to) {
                            collect(slice, children[position], parentPath, trustModeBits, appDataRoot)
                        }
                        slice
                    },
                ),
            )
        }
        val entries = ArrayList<FileEntry>(count)
        for (future in futures) {
            // 分片任务内部只做 stat，不抛受检异常；get() 的包装异常按"整片无条目"处理，
            // 宁可少显示也比让整次列目录失败好（与 0.4.0 的 mapNotNull 语义一致）。
            entries.addAll(
                try {
                    future.get()
                } catch (_: Exception) {
                    emptyList()
                },
            )
        }
        return entries
    }

    private fun collect(
        into: MutableList<FileEntry>,
        child: File,
        parentPath: String,
        trustModeBits: Boolean,
        appDataRoot: Boolean = false,
    ) {
        val entry = try {
            child.toEntry(parentPath = parentPath, trustModeBits = trustModeBits, appDataRoot = appDataRoot)
        } catch (_: SecurityException) {
            null
        }
        if (entry != null) into.add(entry)
    }

    /** 元数据并行池：守护线程、按核数，进程级复用一份。 */
    private object MetadataPool {
        private val executor: ExecutorService = Executors.newFixedThreadPool(
            minOf(Runtime.getRuntime().availableProcessors().coerceAtLeast(1), MAX_PARALLELISM),
        ) { runnable ->
            Thread(runnable, "cufiles-meta").apply { isDaemon = true }
        }

        fun submit(task: Callable<MutableList<FileEntry>>): Future<MutableList<FileEntry>> =
            executor.submit(task)
    }

    /**
     * 列表读不出来时的错误。`Android/data`、`Android/obb` 子树里的 EACCES 是
     * **系统限制**而不是「权限没授够」，必须如实区分 —— 否则用户会一遍遍去点
     * 「去授权」，而那个开关无论如何都打不开这些目录。
     */
    private fun deniedError(path: String, listing: Boolean): FileOperationError =
        if (listing) FileOperationError.forUnreadableListing(path) else FileOperationError.PermissionDenied

    /**
     * 把一个 `File` 转成 [FileEntry]。
     *
     * 元数据走 [EntryStatReader]：**一次 `stat`** 拿齐类型 / 大小 / 时间 / 权限，
     * 而不是像 0.4.0 那样 6 次系统调用（其中 3 次 `access` 占了约 70% 的耗时）。
     * 行为等价性见 `FileStat.kt` 的说明与 `ModeBitsTest` / `NativeFileRepositoryTest`。
     */
    private fun File.toEntry(
        parentPath: String? = null,
        trustModeBits: Boolean = EntryStatReader.trustsModeBits(parentPath ?: absolutePath),
        appDataRoot: Boolean = false,
    ): FileEntry {
        val stat = EntryStatReader.read(this, parentPath, trustModeBits)
        // 父目录已规整时，子项路径天然规整：直接拼，不再跑 canonical（省 1 次字符串规整/条目）。
        val path = if (parentPath != null && name.isNotEmpty()) {
            if (parentPath.endsWith("/")) parentPath + name else "$parentPath/$name"
        } else {
            StoragePaths.canonical(absolutePath)
        }
        val displayName = name ?: Paths.name(path)
        // ── 符号链接（0.1.24 / T2，用户硬要求）────────────────────────────
        //
        // **本地通道**能给出确定性依据：`Files.isSymbolicLink` 走 `lstat`，不跟随。
        // 这项判定刻意**只在这里**做一次（不做第二次 `stat`）：代价是一次
        // `readlink` 等价调用，而条目级的 `lstat` 已经由 `EntryStatReader` 付过了。
        //
        // ⚠️ 注意 `stat`（`EntryStatReader.read`）**跟随**链接，所以一个指向目录的
        // 链接会得到 `isDirectory = true` —— 那是浏览器要的行为（能点进去）。
        // 而 `isSymlink` 单独告诉界面"它其实是链接"，两者不矛盾：
        // `isDirectory` 描述**行为**，`isSymlink` 描述**条目本身的性质**。
        val symlink = isSymlinkPath(path)
        val linkTarget = if (symlink) readLinkRaw(path) else null
        // 失效判定：链接目标不存在。`File.exists()` **跟随**链接，所以对
        // "链接存在但目标没了"它返回 false —— 正是我们要的语义。
        val linkBroken = symlink && !try {
            File(path).exists()
        } catch (_: SecurityException) {
            true
        }
        return FileEntry(
            id = path,
            path = path,
            name = displayName,
            isDirectory = stat.isDirectory,
            size = stat.size,
            lastModified = stat.lastModified,
            hidden = Paths.isHidden(displayName),
            mimeType = if (stat.isDirectory) null else MimeTypes.of(displayName),
            permissions = stat.permissions,
            childCount = null,
            // 只有 `Android/data|obb` 这一层的**目录**才是「应用数据目录」；
            // 同层若混进一个文件（少见但存在），名字不是包名，不算。
            appPackage = if (appDataRoot && stat.isDirectory) {
                AndroidAppDirs.packageNameFor(parentPath ?: "", displayName)
            } else {
                null
            },
            isSymlink = symlink,
            linkTarget = linkTarget,
            linkBroken = linkBroken,
        )
    }

    /**
     * 读链接目标（`readlink` 的等价物）。
     *
     * `java.nio.file.Files.readSymbolicLink` 在 API 26+ 可用；更老的系统上
     * 优雅退回 `null`（此时 `isSymlink` 仍为 `true`，只是目标未知 ——
     * 界面据此只画"是链接"，不画"失效"）。
     */
    private fun readLinkRaw(path: String): String? = try {
        Files.readSymbolicLink(File(path).toPath()).toString()
    } catch (_: Throwable) {
        null
    }

    companion object {
        /**
         * 条目数达到这个值才值得并行取元数据。
         *
         * 实测：2000 条串行 110 ms、并行 20 ms；200 条串行 14 ms、并行 5 ms。
         * 门限定在 32 —— 更小的目录里线程调度本身就把收益吃掉了。
         */
        internal const val PARALLEL_THRESHOLD: Int = 32

        /** 并行取元数据最多用几个线程（stat 是 IO 型，但共享存储上核数再多也无益）。 */
        internal const val MAX_PARALLELISM: Int = 4

        /** 读取真实 SDK；在纯 JVM 单测环境下安全退化为 0。 */
        fun currentSdk(): Int = try {
            android.os.Build.VERSION.SDK_INT
        } catch (_: Throwable) {
            0
        }
    }
}

/**
 * 试图删除 / 改名 / 移动一个**虚拟根**（`/`、`/storage`、`/storage/emulated/0`）。
 *
 * 单独一个异常类型而不是 `IllegalStateException`：`IoFailure.userMessage()` 会拼上
 * `cause.message`，因此 message 必须**恰好**是给用户的那句话。
 */
class VirtualRootFailure(path: String) : Exception(
    "「$path」是存储的根目录，不能删除或改名",
)

internal class DirectoryDeletionFailure(name: String, removed: Int, cause: Exception) : IOException(
    (if (removed > 0) "已删除 $removed 个条目，" else "") + "无法删除「$name」" +
        if (cause.javaClass == IOException::class.java) "，${cause.message}" else "",
    cause,
)

/**
 * 试图用 `delete` 删一个非空目录（递归删除必须走 `FileOperations.deleteTree`）。
 *
 * ## ⚠️ 0.1.41 t1：文案曾经指向一个**不存在的功能**
 *
 * 原话是「目录不为空：$path（**递归删除需要逐项确认，请使用删除目录的动作**）」。
 * 而**界面层从来没有"删除目录（递归）"这个动作** —— 长按菜单的危险分组里只有
 * 一个「删除」，它走的就是本方法。于是那句话把用户指向一个点不到的东西：
 * 他照着提示找"删除目录的动作"，找不到，于是只能认为"这软件删不掉文件夹"。
 *
 * 「引导用户去操作一个不存在的东西」比不给提示更糟：它让用户怀疑的是
 * **整个功能**，而不是这一个边界。
 *
 * ⇒ 改成一句**只陈述事实、不给假指引**的话。真正的"递归删除"是一个独立的
 * 产品决策（要不要逐项确认？要不要先显示将删多少个？），**不在本次改动范围**，
 * 已记为下一轮待办 —— 届时这段话术会随那个功能一起重写。
 */
class DirectoryNotEmptyFailure(path: String) : Exception(
    "目录不为空：$path（请先删除其中的内容）",
)

/**
 * 基于扩展名的 MIME 类型推断（最小集合）。
 *
 * 不依赖 `MimeTypeMap`（那是 Android 框架 API），因此可被 JVM 单测覆盖，
 * 同时保证同一文件在不同设备上得到同样的类型判断。
 */
object MimeTypes {

    private val MAP: Map<String, String> = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png",
        "gif" to "image/gif", "webp" to "image/webp", "bmp" to "image/bmp",
        "svg" to "image/svg+xml", "heic" to "image/heic", "mp4" to "video/mp4",
        "mkv" to "video/x-matroska", "webm" to "video/webm", "avi" to "video/x-msvideo",
        "mov" to "video/quicktime", "mp3" to "audio/mpeg", "flac" to "audio/flac",
        "wav" to "audio/wav", "ogg" to "audio/ogg", "m4a" to "audio/mp4",
        "pdf" to "application/pdf", "zip" to "application/zip", "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed", "tar" to "application/x-tar", "gz" to "application/gzip",
        "apk" to "application/vnd.android.package-archive", "txt" to "text/plain", "md" to "text/markdown",
        "json" to "application/json", "xml" to "application/xml", "html" to "text/html",
        "doc" to "application/msword", "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "ppt" to "application/vnd.ms-powerpoint", "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "pptm" to "application/vnd.ms-powerpoint.presentation.macroEnabled.12", "pps" to "application/vnd.ms-powerpoint", "ppsx" to "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "pot" to "application/vnd.ms-powerpoint", "potx" to "application/vnd.openxmlformats-officedocument.presentationml.template", "odp" to "application/vnd.oasis.opendocument.presentation",
        "odt" to "application/vnd.oasis.opendocument.text", "ods" to "application/vnd.oasis.opendocument.spreadsheet", "rtf" to "application/rtf",
        "wps" to "application/vnd.ms-works", "xlsm" to "application/vnd.ms-excel.sheet.macroEnabled.12", "xlsb" to "application/vnd.ms-excel.sheet.binary.macroEnabled.12",
        "csv" to "text/csv", "tsv" to "text/tab-separated-values", "epub" to "application/epub+zip",
        "mobi" to "application/x-mobipocket-ebook", "azw3" to "application/vnd.amazon.ebook", "fb2" to "application/x-fictionbook+xml",
        "djvu" to "image/vnd.djvu", "cbz" to "application/vnd.comicbook+zip", "cbr" to "application/vnd.comicbook-rar",
        "ico" to "image/x-icon", "tif" to "image/tiff", "tiff" to "image/tiff",
        "apng" to "image/apng", "svgz" to "image/svg+xml", "qoi" to "image/qoi",
        "jp2" to "image/jp2", "j2k" to "image/j2c", "jpf" to "image/jpx", "jpx" to "image/jpx",
        "tga" to "image/x-tga", "pcx" to "image/x-pcx", "dds" to "image/vnd-ms.dds",
        "ppm" to "image/x-portable-pixmap", "pgm" to "image/x-portable-graymap",
        "pbm" to "image/x-portable-bitmap", "pnm" to "image/x-portable-anymap",
        "exr" to "image/x-exr", "hdr" to "image/vnd.radiance",
        "avif" to "image/avif", "heif" to "image/heif", "jxl" to "image/jxl",
        "psd" to "image/vnd.adobe.photoshop", "raw" to "image/x-dcraw", "dng" to "image/x-adobe-dng",
        "cr2" to "image/x-canon-cr2", "nef" to "image/x-nikon-nef", "arw" to "image/x-sony-arw",
        "orf" to "image/x-olympus-orf", "rw2" to "image/x-panasonic-rw2", "raf" to "image/x-fuji-raf",
        "m4v" to "video/x-m4v", "3gp" to "video/3gpp", "3g2" to "video/3gpp2",
        "flv" to "video/x-flv", "wmv" to "video/x-ms-wmv", "mpg" to "video/mpeg",
        "mpeg" to "video/mpeg", "m2ts" to "video/mp2t", "mts" to "video/mp2t",
        "vob" to "video/dvd", "ogv" to "video/ogg", "rmvb" to "application/vnd.rn-realmedia-vbr",
        "rm" to "application/vnd.rn-realmedia", "asf" to "video/x-ms-asf", "mxf" to "application/mxf",
        "aac" to "audio/aac", "opus" to "audio/opus", "wma" to "audio/x-ms-wma",
        "aiff" to "audio/aiff", "aif" to "audio/aiff", "ape" to "audio/ape",
        "wv" to "audio/wavpack", "tta" to "audio/tta", "dsf" to "audio/dsf",
        "dff" to "audio/dff", "mid" to "audio/midi", "midi" to "audio/midi",
        "amr" to "audio/amr", "awb" to "audio/amr-wb", "mka" to "audio/x-matroska",
        "ac3" to "audio/ac3", "eac3" to "audio/eac3", "dts" to "audio/vnd.dts",
        "au" to "audio/basic", "caf" to "audio/x-caf", "m3u" to "audio/x-mpegurl",
        "m3u8" to "application/vnd.apple.mpegurl", "pls" to "audio/x-scpls", "xspf" to "application/xspf+xml",
        "cue" to "application/x-cue", "bz2" to "application/x-bzip2", "xz" to "application/x-xz",
        "zst" to "application/zstd", "lz4" to "application/x-lz4", "tgz" to "application/gzip",
        "tbz2" to "application/x-bzip2", "txz" to "application/x-xz", "cab" to "application/vnd.ms-cab-compressed",
        "jar" to "application/java-archive", "war" to "application/java-archive", "iso" to "application/x-iso9660-image",
        "img" to "application/octet-stream", "dmg" to "application/x-apple-diskimage", "vhd" to "application/x-vhd",
        "vhdx" to "application/x-vhdx", "vmdk" to "application/x-vmdk", "vdi" to "application/x-virtualbox-vdi",
        "wim" to "application/x-ms-wim", "deb" to "application/x-debian-package", "rpm" to "application/x-rpm",
        "pkg" to "application/x-newton-compatible-pkg", "msi" to "application/x-msi", "appx" to "application/vnd.ms-appx",
        "msix" to "application/msix", "xapk" to "application/xapk-package-archive", "apks" to "application/vnd.android.package-archive",
        "apkm" to "application/vnd.android.package-archive",
        "aab" to "application/x-authorware-bin", "ipa" to "application/octet-stream", "yaml" to "application/yaml",
        "yml" to "application/yaml", "toml" to "application/toml", "ini" to "text/plain",
        "conf" to "text/plain", "cfg" to "text/plain", "properties" to "text/plain",
        "log" to "text/plain", "css" to "text/css", "js" to "text/javascript",
        "mjs" to "text/javascript", "ts" to "text/typescript", "tsx" to "text/typescript",
        "jsx" to "text/javascript", "vue" to "text/plain", "kt" to "text/x-kotlin",
        "kts" to "text/x-kotlin", "java" to "text/x-java-source", "py" to "text/x-python",
        "rb" to "text/x-ruby", "go" to "text/x-go", "rs" to "text/x-rust",
        "c" to "text/x-c", "h" to "text/x-c", "cpp" to "text/x-c++",
        "hpp" to "text/x-c++", "cs" to "text/x-csharp", "swift" to "text/x-swift",
        "dart" to "application/dart", "lua" to "text/x-lua", "pl" to "text/x-perl",
        "r" to "text/x-r", "sql" to "application/sql", "sh" to "application/x-sh",
        "bash" to "application/x-sh", "zsh" to "application/x-sh", "bat" to "application/x-bat",
        "cmd" to "application/x-bat", "ps1" to "text/plain", "gradle" to "text/plain",
        "makefile" to "text/plain", "cmake" to "text/plain", "dockerfile" to "text/plain",
        "xsd" to "application/xml", "xsl" to "application/xslt+xml", "xslt" to "application/xslt+xml",
        "svgz" to "image/svg+xml", "srt" to "application/x-subrip", "ass" to "text/x-ssa",
        "ssa" to "text/x-ssa", "vtt" to "text/vtt", "sub" to "text/plain",
        "lrc" to "text/plain", "eml" to "message/rfc822", "emlx" to "message/rfc822",
        "msg" to "application/vnd.ms-outlook", "mbox" to "application/mbox", "vcf" to "text/vcard",
        "ics" to "text/calendar", "url" to "text/uri-list", "webloc" to "text/uri-list",
        "lnk" to "application/x-ms-shortcut", "desktop" to "application/x-desktop", "ttf" to "font/ttf",
        "otf" to "font/otf", "ttc" to "font/collection", "otc" to "font/collection", "woff" to "font/woff",
        "vf" to "font/sfnt", "sfnt" to "font/sfnt", "pfa" to "font/x-type1", "pcf" to "font/x-pcf", "bdf" to "font/x-bdf",
        "woff2" to "font/woff2", "eot" to "application/vnd.ms-fontobject", "fon" to "font/x-fon",
        "fnt" to "font/x-fnt", "pfb" to "font/x-pfb", "db" to "application/vnd.sqlite3",
        "db3" to "application/vnd.sqlite3", "sqlite" to "application/vnd.sqlite3", "sqlite3" to "application/vnd.sqlite3",
        "mdb" to "application/vnd.ms-access", "accdb" to "application/vnd.ms-access", "dbf" to "application/x-dbf",
        "pem" to "application/x-pem-file", "crt" to "application/x-x509-ca-cert", "cer" to "application/x-x509-ca-cert",
        "der" to "application/x-x509-ca-cert", "p12" to "application/x-pkcs12", "pfx" to "application/x-pkcs12",
        "p7b" to "application/x-pkcs7-certificates", "p8" to "application/pkcs8", "jks" to "application/x-java-keystore",
        "bks" to "application/x-bks-keystore", "keystore" to "application/x-java-keystore", "gpg" to "application/pgp-encrypted",
        "pgp" to "application/pgp-encrypted", "asc" to "application/pgp-signature", "ppk" to "application/x-putty-private-key",
        "pub" to "application/x-ssh-key", "sig" to "application/pgp-signature", "csr" to "application/pkcs10",
        "crl" to "application/pkix-crl", "kdbx" to "application/x-keepass2", "kdb" to "application/x-keepass",
        "key" to "application/x-iwork-keynote-sffkey", "htm" to "text/html", "xhtml" to "application/xhtml+xml",
        "mhtml" to "multipart/related", "wasm" to "application/wasm", "dex" to "application/octet-stream",
        "so" to "application/octet-stream", "dll" to "application/octet-stream", "exe" to "application/vnd.microsoft.portable-executable",
        "bin" to "application/octet-stream", "dat" to "application/octet-stream", "class" to "application/java-vm",
        "o" to "application/x-object", "a" to "application/x-archive",
    )

    /** 推断 MIME 类型；未知返回 `null`。 */
    fun of(name: String): String? {
        val extension = Paths.extension(name)
        if (extension.isEmpty()) return null
        return MAP[extension]
    }

    /** 已知扩展名集合（供过滤菜单展示）。 */
    fun knownExtensions(): Set<String> = MAP.keys
}
