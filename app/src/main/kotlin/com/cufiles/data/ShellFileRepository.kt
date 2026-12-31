package com.cufiles.data

import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.LocalCapabilities
import com.cufiles.core.GrantMethod
import com.cufiles.core.Paths
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * 特权通道的文件仓库：**所有文件操作都通过 [ShellTransport] 执行**。
 *
 * 这是「授权真的生效」的落点。早先的 `UnsupportedFileRepository` 让三条通道
 * 授权成功后仍然什么都读不到；换成这个实现后，`GrantMethod.ROOT / SHIZUKU /
 * DHIZUKU` 的 [com.cufiles.core.GrantStrategy.repository] 返回的对象**真的**用
 * 那条特权 shell 去列目录、建文件，与原生通道完全等价。
 *
 * ## 列目录：一条 `find -printf`，零 fork
 *
 * 早期实现是「`find -exec sh -c` 里对每个文件跑一次 `toybox stat`」：
 *
 * ```
 * find <dir> -mindepth 1 -maxdepth 1 -exec sh -c '
 *   for f in "$@"; do printf "%s\0" "$f"; toybox stat -c "%F|%s|%Y|%a" "$f"; done
 * ' sh {} +
 * ```
 *
 * 它**正确但极慢**：每个条目都要 `fork+exec` 一次 `toybox stat`。实测
 * （Android 16 / toybox 0.8.12，`/storage/emulated/0` 209 条目）：
 *
 * | 写法 | 耗时 |
 * |---|---|
 * | 逐条 `toybox stat`（旧） | **4.72 s** |
 * | 单条 `find -printf`（现在） | **0.02 s** |
 *
 * 差 230 倍 —— 特权通道下「点开文件夹要等 4 秒」，这是用户能直接感觉到的。
 * 本轮性能修复的核心就是：**用 `find -printf` 在 find 进程内部直接格式化，
 * 一次都不 fork**。
 *
 * 格式串 `%M|%m|%s|%T@|%f\0`：
 * - `%M` 是 `ls -l` 风格的类型+权限串（首字符 `-` / `d` / `l`），一次拿到**类型**。
 *   这一点很关键：toybox 的 `-printf` **不支持** `%y`（实测报
 *   `find: bad -printf %y`），但 `%M` 一直支持 —— 早期文档因此误判成
 *   "必须另外 stat 一次拿类型"，多花了整整 230 倍的代价；
 * - `%m` octal mode、`%s` 字节数、`%T@` 秒级 mtime、`%f` **basename**；
 * - 记录之间用 `\0` 分隔（唯一不可能出现在文件名里的字节）。`%f` 里可能有
 *   `|`、空格、引号甚至换行，都不影响解析 —— 不用再把完整路径打一遍，
 *   basename 由我们拼父路径即可（省一半输出字节）。
 *
 * 顺带把 `test -d` 探活并进同一条命令（`test -d … || exit 4`），
 * 一次进程启动同时完成「确认是目录」与「列目录」，见 [LIST_COMMAND]。
 *
 * ## 权限位的口径（诚实说明）
 * `%m` 是 **mode 位**，不是「当前进程能否读写」的实时判定。root 身份下这两者
 * 本来就不同（root 能写任何 mode 的文件）。因此 UI 上的「可读/可写」图标在特权
 * 通道下反映的是 **文件的 mode**，与 `ls -l` 的语义一致；真正的访问能力以每次
 * 命令的退出码为准（失败会翻译成 [FileOperationError]）。
 */
class ShellFileRepository(
    private val transport: ShellTransport,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * 「通道暂时没就绪」时最多再试几次（默认 3 = 首次 + 2 次重试）。
     *
     * 只在 [ChannelNotReadyException] 上生效 —— 那类异常按定义是可自愈的
     * （binder 在投递 / attach 往返未完成）。真正的授权失效（`ShellException`）
     * **不重试**：重试只会把延迟翻倍，而且结果必然相同。
     */
    private val notReadyAttempts: Int = NOT_READY_ATTEMPTS,
    /** 每次重试前的等待；总预算 < [ShizukuBinderBridge.ATTACH_WINDOW_MS]，用户无感。 */
    private val notReadyDelayMs: Long = NOT_READY_DELAY_MS,
) : FileRepository {

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> = withContext(ioDispatcher) {
        val path = localPathOf(location)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        // 1.7.2 修订：伪文件系统的 `st_size` 不是占用空间（`/proc` 我们算 4.47GB、
        // `du` 报 0），不显示大小。与原生通道同一条判据，见 `StoragePaths.isPseudoFilesystem`。
        if (StoragePaths.isPseudoFilesystem(path)) {
            PrivilegeLog.debug(
                "Shell",
                "树统计：$path 位于伪文件系统（st_size 不是占用空间），不显示大小",
            )
            return@withContext FileResult.fail(FileOperationError.Unsupported)
        }
        var attempt = 0
        while (true) {
            attempt++
            try {
                return@withContext listOnce(path, sort, filter)
            } catch (e: ChannelNotReadyException) {
                // 通道**暂时**没就绪（binder 在投递 / attach 往返未完成）。
                //
                // 这类失败按定义可自愈。直接摆给用户看，就是反馈 ⑨ 那句
                // 「读取目录失败：Shizuku 尚未授权本应用…」——而授权其实一直是好的。
                // 因此先在这里**安静重试**：通常第一次重试就成功，用户完全无感。
                //
                // 重试放在**仓库层**而不是界面层，是因为界面只知道「读失败了」，
                // 它无法区分「真没权限」（要引导去授权）与「握手没走完」（只要等）。
                // 判据留在唯一知道异常类型的地方，界面就永远拿不到一个假的「未授权」。
                if (attempt >= notReadyAttempts) {
                    PrivilegeLog.warn(
                        "Shell",
                        "通道重试 $attempt 次仍未就绪，按「正在连接」上报（不是未授权）：${e.message}",
                    )
                    // 如实说「正在连接」——**不含**「未授权」「去授权」任何字样，
                    // 界面也不会给它「去授权」按钮（那只挂 PermissionDenied）。
                    // 自愈路径仍在：binder 回调 / 兜底复问 / 下拉刷新都会重读。
                    return@withContext FileResult.fail(FileOperationError.ChannelConnecting)
                }
                PrivilegeLog.warn(
                    "Shell",
                    "通道暂时未就绪，第 $attempt/$notReadyAttempts 次重试（${notReadyDelayMs}ms 后）：${e.message}",
                )
                kotlinx.coroutines.delay(notReadyDelayMs)
            } catch (e: ShellException) {
                // 通道级故障（su 拒绝提权 / binder 断开 / **真**未授权）→ 通道说明。
                // **不重试**：这些结果重试一次还是同一个，只会把延迟翻倍。
                return@withContext FileResult.fail(
                    FileOperationError.IoFailure(IOException("${transport.describe}：${e.message}")),
                )
            }
        }
        @Suppress("UNREACHABLE_CODE")
        FileResult.fail(FileOperationError.ChannelConnecting)
    }

    /**
     * 列一次目录（不含重试）。失败抛 [ChannelNotReadyException]（可重试）
     * 或 [ShellException]（不可重试）—— 分类由 [ShellTransport.exec] 负责。
     */
    private suspend fun listOnce(
        path: String,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> {
        // 一条命令同时完成「确认是目录」与「列目录」。
        //
        // 为什么合并（实测，209 条目的 /storage/emulated/0）：
        // 旧写法是两条命令 —— `test -d`（第 1 次进程启动）+ `find`（第 2 次）。
        // 特权通道上每次 `exec` 都是一次 `sh -c` 的 fork/exec（Shizuku 还要多
        // 一次 binder 往返），两条命令等于把这笔固定成本付两遍。
        // 合并后 `test -d … || exit 4` 让「不是目录」与「命令失败」共享同一次启动，
        // 退出码 4 单独表示「目录不存在 / 不是目录」。
        val raw = transport.exec(listCommandFor(Quoting.shQuote(path)))
        if (!raw.isSuccess) {
            if (raw.exitCode == EXIT_NOT_DIRECTORY) {
                // 区分「不存在」与「没权限」：授权通道里这两件事的处置完全不同。
                val exists = transport.exec("test -e ${Quoting.shQuote(path)}")
                return if (exists.isSuccess) {
                    FileResult.fail(FileOperationError.NotDirectory)
                } else {
                    FileResult.fail(FileOperationError.NotFound)
                }
            }
            return FileResult.fail(
                ShellListingParser.classifyError(raw.stdout) ?: FileOperationError.IoFailure(null),
            )
        }
        val entries = ShellListingParser.parsePrintfStream(raw.stdout, path).withAppPackages(path)
        // 「空目录」与「读不到」必须区分开 —— 这是本通道最容易骗到用户的一处。
        //
        // 实测踩到：`find` 在某些目录上 opendir 失败时**退出码仍是 0**，
        // 只在 stderr 打印 `find: '...': Permission denied`，stdout 一条都没有。
        // 我们的命令把 stderr 合并进了 stdout，而解析器只认自己的记录格式，
        // 于是错误文本被静默跳过 → 得到 `Ok(空列表)` → UI 显示「此目录为空」。
        // 用户会以为目录真的空了，实际是没权限，**也不会去授权**。
        //
        // 判据：一条条目都没有、却有非空输出 → 输出必然是错误文本。
        // 用 `\0` 而不是长度判断：正常的空目录 stdout 是**完全空**的。
        if (entries.isEmpty() && raw.stdout.isNotBlank() && !raw.stdout.contains('\u0000')) {
            return FileResult.fail(
                ShellListingParser.classifyError(raw.stdout) ?: FileOperationError.IoFailure(null),
            )
        }
        return FileResult.ok(FileSorter.sort(FileFilter.filter(entries, filter), sort))
    }

    override suspend fun existsAsDirectory(location: FileLocation): Boolean = withContext(ioDispatcher) {
        val path = localPathOf(location) ?: return@withContext false
        try {
            transport.exec("test -d ${Quoting.shQuote(path)}").isSuccess
        } catch (e: ChannelNotReadyException) {
            // 握手没走完：**不要**说「不是目录」。导航预检（`isReadable`）会据此
            // 拒绝进入一个其实好的目录，用户看到的就是「点不进去」。
            waitNotReady(e)
            false
        } catch (_: ShellException) {
            false
        }
    }

    override suspend fun isReadable(location: FileLocation): Boolean = withContext(ioDispatcher) {
        val path = localPathOf(location) ?: return@withContext false
        try {
            // 真的去列一次：只看 mode 位会把「能 stat 但不能 readdir」判成可读。
            transport.exec("test -d ${Quoting.shQuote(path)} && toybox ls -a ${Quoting.shQuote(path)}")
                .isSuccess
        } catch (e: ChannelNotReadyException) {
            // 同上：一次握手延迟不该被解释成「不可读」。
            if (waitNotReady(e)) {
                runCatching {
                    transport.exec(
                        "test -d ${Quoting.shQuote(path)} && toybox ls -a ${Quoting.shQuote(path)}",
                    ).isSuccess
                }.getOrDefault(false)
            } else {
                false
            }
        } catch (_: ShellException) {
            false
        }
    }

    /**
     * 等一次「通道就绪」。给只返回布尔值的路径（[existsAsDirectory] / [isReadable]）用。
     *
     * @return 是否值得再试一次。等待预算与 [list] 的重试同量级。
     */
    private suspend fun waitNotReady(e: ChannelNotReadyException): Boolean {
        PrivilegeLog.warn("Shell", "通道暂时未就绪（布尔判定路径），等 ${notReadyDelayMs}ms：${e.message}")
        kotlinx.coroutines.delay(notReadyDelayMs)
        return true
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

    override fun localPathOf(location: FileLocation): String? = when (location) {
        is FileLocation.LocalPath -> StoragePaths.canonical(location.path)
        is FileLocation.RemotePath ->
            if (location.channel == transport.method) StoragePaths.canonical(location.path) else null
        is FileLocation.SafUri -> null
    }

    /**
     * 递归统计这棵树的总体积（1.7.1 用户第 ⑦ 条）—— **一条命令，设备端累加**。
     *
     * ## 为什么它必须是"一条命令"而不是递归 `list()`
     *
     * 1. 递归 `list()` 会为**每一层**付一次 `exec` 的固定成本（Shizuku 还要多一次
     *    binder 往返，实测 30~80ms/次）。`Android/data` 那种 6 层的树就是半秒起步；
     * 2. 每层返回的 `List<FileEntry>` 会为**每个条目**造一个对象（含 mode 位、mime、
     *    隐藏判定），而统计只需要"是不是目录 + 多大"；
     * 3. `list()` 会应用排序与过滤 —— 统计**绝不能**过滤（隐藏文件也是占空间的）。
     *
     * 所以走 [TreeCommands.STAT_COMMAND]：`find -printf '%M|%s\n'` 在 find 进程内部
     * 直接格式化（零 fork），然后用 shell 的 `while read` 在**设备端**累加，
     * 只回传 `bytes|files|dirs` 三个数字。实测 `/storage/emulated/0/1`
     * （18536 文件 / 427 目录）整条命令 **780ms**。
     *
     * ## 失败语义
     *
     * - 通道级故障（[ShellException]）⇒ [FileOperationError.IoFailure]（与 [list] 同口径）；
     * - 通道暂时没就绪（[ChannelNotReadyException]）⇒ 等一次再试（与 [list] 同口径）；
     * - 目录不存在 / 不是目录 ⇒ `NotFound` / `NotDirectory`；
     * - **输出解析不出**（命令被 timeout 杀掉、通道提前退出）⇒ `IoFailure`。
     *   这几条最终都会让界面**什么都不显示**（副标题只剩日期）—— 用户第 ⑦ 条。
     */
    override suspend fun statTree(
        location: FileLocation,
        limits: DirectorySizeLimits,
    ): FileResult<DirectorySizeResult> = withContext(ioDispatcher) {
        val path = localPathOf(location)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        // 1.7.2 修订：伪文件系统的 `st_size` 不是占用空间（`/proc` 我们算 4.47GB、
        // `du` 报 0），不显示大小。与原生通道同一条判据，见 `StoragePaths.isPseudoFilesystem`。
        if (StoragePaths.isPseudoFilesystem(path)) {
            PrivilegeLog.debug(
                "Shell",
                "树统计：$path 位于伪文件系统（st_size 不是占用空间），不显示大小",
            )
            return@withContext FileResult.fail(FileOperationError.Unsupported)
        }
        var attempt = 0
        while (true) {
            attempt++
            try {
                val raw = transport.exec(
                    TreeCommands.statCommandFor(Quoting.shQuote(path), limits),
                    // 命令内部已经有 `toybox timeout` 兜底；这里再套一层是防"通道本身
                    // 不返回"（binder 卡住时 exec 自己的超时是 15s，太宽）。
                    //
                    // 1.7.2：内层硬超时 6s → 180s（时间预算取消，见
                    // `TreeCommands.DEFAULT_TIMEOUT_SECONDS`），外层跟着 +2s ——
                    // 两层都放宽，否则内层放宽了外层仍会在 8 秒处掐断。
                    timeoutMs = (TreeCommands.DEFAULT_TIMEOUT_SECONDS + 2L) * 1_000L,
                )
                if (!raw.isSuccess) {
                    if (raw.exitCode == EXIT_NOT_DIRECTORY) {
                        // 与 listOnce 同一条判定：区分"不存在"与"没权限"。
                        val exists = transport.exec("test -e ${Quoting.shQuote(path)}")
                        return@withContext if (exists.isSuccess) {
                            FileResult.fail(FileOperationError.NotDirectory)
                        } else {
                            FileResult.fail(FileOperationError.NotFound)
                        }
                    }
                    return@withContext FileResult.fail(
                        ShellListingParser.classifyError(raw.stdout) ?: FileOperationError.IoFailure(null),
                    )
                }
                val parsed = TreeCommands.parseStatOutput(raw.stdout, limits)
                PrivilegeLog.debug(
                    "Shell",
                    "树统计 " + shortPath(path) + " exit=" + raw.exitCode +
                        " out=" + raw.stdout.trim().take(60).replace('\n', '/') +
                        " => " + (parsed?.describe() ?: "<parse-failed>"),
                )
                if (parsed == null) {
                    return@withContext FileResult.fail(FileOperationError.IoFailure(null))
                }
                return@withContext FileResult.ok(parsed)
            } catch (e: ChannelNotReadyException) {
                if (attempt >= notReadyAttempts) {
                    PrivilegeLog.warn(
                        "Shell",
                        "树统计：通道重试 $attempt 次仍未就绪（按「正在连接」上报）：${e.message}",
                    )
                    return@withContext FileResult.fail(FileOperationError.ChannelConnecting)
                }
                PrivilegeLog.warn(
                    "Shell",
                    "树统计：通道暂时未就绪，第 $attempt/$notReadyAttempts 次重试：" +
                        "（${notReadyDelayMs}ms 后）${e.message}",
                )
                kotlinx.coroutines.delay(notReadyDelayMs)
            } catch (e: ShellException) {
                return@withContext FileResult.fail(
                    FileOperationError.IoFailure(IOException("${transport.describe}：${e.message}")),
                )
            }
        }
        @Suppress("UNREACHABLE_CODE")
        FileResult.fail(FileOperationError.ChannelConnecting)
    }

    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> = withContext(ioDispatcher) {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\u0000') ||
            trimmed == "." || trimmed == ".."
        ) {
            return@withContext FileResult.fail(FileOperationError.InvalidName)
        }
        val parentPath = localPathOf(parent)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        val target = Paths.join(parentPath, trimmed)
        try {
            if (!transport.exec("test -d ${Quoting.shQuote(parentPath)}").isSuccess) {
                val exists = transport.exec("test -e ${Quoting.shQuote(parentPath)}")
                return@withContext if (exists.isSuccess) {
                    FileResult.fail(FileOperationError.NotDirectory)
                } else {
                    FileResult.fail(FileOperationError.NotFound)
                }
            }
            if (transport.exec("test -e ${Quoting.shQuote(target)}").isSuccess) {
                return@withContext FileResult.fail(FileOperationError.AlreadyExists)
            }
            val command = if (directory) {
                "mkdir -- ${Quoting.shQuote(target)}"
            } else {
                "touch -- ${Quoting.shQuote(target)}"
            }
            val result = transport.exec(command)
            if (!result.isSuccess) {
                return@withContext FileResult.fail(
                    ShellListingParser.classifyError(result.stdout) ?: FileOperationError.IoFailure(null),
                )
            }
            // 建完立刻用同一条通道 stat 回来：拿到的就是新条目的真实元数据，
            // 而不是在内存里拼一个「大概长这样」的对象。
            //
            // 注意 `parseStatLine` 只解析 `%F|%s|%Y|%a` 这 4 个字段 —— 它**不含文件名**，
            // 因此返回的 FileEntry 里 name / path / hidden / mimeType 都是空的，
            // 必须在这里补齐。漏补会得到一个"没有名字的条目"，UI 上直接是空白行
            // （这个 bug 被 ShellFileRepositoryTest 抓到过一次）。
            val stat = transport.exec("toybox stat -c '${ShellListingParser.STAT_FORMAT}' -- ${Quoting.shQuote(target)}")
            val statEntry = if (stat.isSuccess) ShellListingParser.parseStatLine(stat.stdout) else null
            val resolvedName = Paths.name(target)
            // 在 `Android/data|obb` 下新建目录时同样把目录名当包名（与列表路径一致）。
            val appPackage = AndroidAppDirs.packageNameFor(parentPath, resolvedName)
            val entry = statEntry?.copy(
                id = target,
                path = target,
                name = resolvedName,
                hidden = Paths.isHidden(resolvedName),
                mimeType = if (statEntry.isDirectory) null else MimeTypes.of(resolvedName),
                appPackage = appPackage,
            ) ?: FileEntry(
                id = target,
                path = target,
                name = resolvedName,
                isDirectory = directory,
                size = if (directory) -1L else 0L,
                lastModified = System.currentTimeMillis(),
                hidden = Paths.isHidden(resolvedName),
                mimeType = if (directory) null else MimeTypes.of(resolvedName),
                permissions = EntryPermissions(readable = true, writable = true, executable = directory),
                appPackage = appPackage,
            )
            FileResult.ok(entry)
        } catch (e: ChannelNotReadyException) {
            // 新建操作**绝不**因为握手延迟而报「读取目录失败：未授权」。
            // 它是一次写操作，重试是安全的：`mkdir -p` 语义由前面的 `test -e` 守卫，
            // 而这里只在**命令还没发出去**的阶段抛出（守卫在 exec 里、发命令前），
            // 因此重试不会产生重复副作用。
            PrivilegeLog.warn("Shell", "新建时通道暂时未就绪，等 ${notReadyDelayMs}ms 后重试：${e.message}")
            kotlinx.coroutines.delay(notReadyDelayMs)
            runCatching { create(parent, name, directory) }
                .getOrElse { FileResult.fail(FileOperationError.ChannelConnecting) }
        } catch (e: ShellException) {
            FileResult.fail(FileOperationError.IoFailure(IOException("${transport.describe}：${e.message}")))
        }
    }

    /**
     * 能力判定（0.1.24）。
     *
     * ## 为什么这条通道的能力**不能**简单转给 [NativeFileRepository]
     *
     * 特权通道的身份是 `shell`（uid 2000）或 `root`（uid 0），**不是**应用 uid。
     * 最典型的差别就在 `Android/data` / `Android/obb` 上：
     * 原生通道被 FUSE 挡成 EACCES，而 shell uid **实测能正常列出并读写**
     * （见 `FileOperationError.SystemRestricted` 的注释里那组实测数据）。
     * 因此在这条通道下，那些目录的能力**应当由真实 I/O 决定**，而不是被
     * 「原生读不到」这个结论提前判死。
     *
     * ## 判据（三条，都是纯读，不 fork 进程）
     *
     * 1. **虚拟根**：`/`、`/storage`、`/storage/emulated`、`/storage/emulated/0`
     *    —— 改名/删除/移动它没有意义（与 `NativeFileRepository` 同一份口径）；
     * 2. **可写性**：`mode` 位（`%a`）里 owner/group/other 任一有写位即认为可写。
     *    特权通道下**不**用实时 `access` 去判：那要额外一次命令，而 mode 位在这里
     *    是可信的（root 能写任何 mode 的文件，这条判据只会**偏保守**）；
     * 3. **符号链接**：链接可以删除/改名（作用于链接本身），但**不能往里写**。
     *
     * ## 为什么不用 `transport.exec` 现查
     *
     * 菜单一展开就要问 7 个动作。每次 `exec` 都是一次跨进程往返（Shizuku 走 binder、
     * Root 走 su），7 次会让"长按到菜单可用"出现可感知延迟。
     * **因此这里只用调用方已经拿到的 [entry] 元数据 + 纯路径判断。**
     *
     * ## ⚠️ `entry == null` 时**不能**按"可写"放行（0.1.24 复核修正）
     *
     * 第一版写的是 `writable = entry?.permissions?.writable ?: true`，
     * 理由听起来合理（"真失败会在执行时如实上报，提前判死让用户失去入口"）。
     * **但那是「假能删」而不是「保守」** —— 两者的区别：
     *
     * | 方向 | 用户看到什么 | 是否可接受 |
     * |---|---|---|
     * | **保守**（判成不可用） | 菜单项灰 + 说明原因；用户至少知道"这里不让删" | ✅ 可接受 |
     * | **激进**（判成可用，实际删不掉） | 菜单项可点 → 点了失败 → **假成功/假沉默** | ❌ 用户明确禁止 |
     *
     * 用户原话是「**不能执行的动作说明原因，不要给出假成功**」——
     * 「先允许、失败再说」正是"假成功"的一种。
     *
     * **⇒ 缺元数据时的正确答案是 `DENIED_UNKNOWN`（拒绝 + 「该通道尚未接入」），
     * 而不是 `allow()`。** 这与整个能力模型的默认方向一致：
     * **不知道就说不确定，不要替用户猜"大概能行"。**
     */
    override suspend fun capabilityOf(
        location: FileLocation,
        action: FileAction,
        entry: FileEntry?,
    ): Capability {
        val path = localPathOf(location)
            ?: return Capability.deny(CapabilityDenial.LOCATION_TYPE, "这不是本地路径")
        val normalized = Paths.normalize(path)
        val virtualRoot = normalized == "/" ||
            normalized == "/storage" ||
            normalized == "/storage/emulated" ||
            normalized == StoragePaths.PRIMARY
        // ⚠️ 缺元数据 ⇒ 拒绝（见上方「不能按可写放行」的推导）。
        // 这不是"不够友好"：`DENIED_UNKNOWN` 会带「该通道尚未接入此操作」的文案，
        // 用户可以据此判断"是不是还没算完"，而"假能删"什么都不说。
        if (entry == null) return Capability.DENIED_UNKNOWN
        return LocalCapabilities.of(
            // 特权通道下 mode 位可信（root 能写任何 mode 的文件，这条只会偏保守）。
            writable = entry.permissions.writable,
            isVirtualRoot = virtualRoot,
            isSymlink = entry.isSymlink,
            isDirectory = entry.isDirectory,
        )[action] ?: Capability.DENIED_UNKNOWN
    }

    // ═══════════════════════════════════════════════════════════════════
    // 删除 / 重命名（0.1.24，**第三个同族缺陷**：实现类漏覆盖接口新方法）
    // ═══════════════════════════════════════════════════════════════════
    //
    // ## 为什么必须补（用户可感知的功能缺失）
    //
    // `FileRepository.delete()` / `rename()` 在**接口**上都有默认实现，且默认是
    // **拒绝**（`FileResult.fail(Unsupported)`）—— 那是正确的保守方向。
    // 但这条通道（Shizuku / Dhizuku / Root 三个 `GrantMethod` 都用本类）没有覆盖它，
    // 于是 **选了 Shizuku 或 Root 的用户，在本机也删不掉、改不了名**。
    //
    // 四个授权通道里占三个 ⇒ **不是边缘场景**。
    //
    // 同一族的前两处：
    // - `HybridFileRepository` 漏 `capabilityOf/delete/rename` ⇒ 菜单全部动作静默失效；
    // - `RemoteRouterRepository` 漏 `delete/rename` 转发 ⇒ 远端重命名/删除永久禁用。
    // **共同形态**：默认拒绝 + 漏覆盖 = 不报错、不抛异常、静默恒失败。

    /**
     * 删除文件 / **空**目录 / **符号链接本身**。
     *
     * ## 三条必须守住的约束（都对应用户原话）
     *
     * 1. **`--` 必带**：`rm -- /path` 而不是 `rm /path`。否则名字以 `-` 开头的文件
     *    （`-rf`、`--help`）会被当作**命令选项** —— 轻则报错，重则删错东西。
     *    本文件 `create` 里 `mkdir --` / `touch --` 已是同一写法。
     *
     * 2. **不加 `-r`，不跟随链接**（用户硬要求：
     *    *「删除、重命名符号链接应只作用于链接本身，不要顺带改到它指向的目标」*）：
     *    裸 `rm -- <path>` 对符号链接执行的是 `unlink(2)`，**删链接本身**；
     *    而 `rm -r` 会**递归进链接指向的目录**，把目标内容一并删掉 ——
     *    那是数据丢失级错误。**递归删除**不在本方法语义里，
     *    它由 `core/FileOperations.deleteTree` 逐项确认后调用本方法完成。
     *
     * 3. **非空目录明确拒绝**：`rm` 对非空目录会报 `Directory not empty`，
     *    但把它翻译成 `PermissionDenied` 会误导用户去授权。
     *    这里先 `test -d` 判类型、再判是否为空 —— **拒绝时说的是真话**。
     */
    override suspend fun delete(location: FileLocation): FileResult<Unit> = withContext(ioDispatcher) {
        val path = localPathOf(location)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        try {
            val quoted = Quoting.shQuote(path)
            // 存在性：`test -e` **跟随**链接；失效链接 `test -e` 会失败但条目仍在。
            // 因此再补一个 `test -L`（链接本身是否存在），否则"删失效链接"会被报 NotFound。
            val exists = transport.exec("test -e $quoted").isSuccess ||
                transport.exec("test -L $quoted").isSuccess
            if (!exists) return@withContext FileResult.fail(FileOperationError.NotFound)

            // 目录：只允许删**空**目录（`test -L` 优先 —— 链接即使指向目录也不是目录）。
            val isLink = transport.exec("test -L $quoted").isSuccess
            if (!isLink && transport.exec("test -d $quoted").isSuccess) {
                val hasChild = transport.exec("test -n \"\$(ls -A -- $quoted 2>/dev/null)\"").isSuccess
                if (hasChild) {
                    return@withContext FileResult.fail(
                        FileOperationError.IoFailure(DirectoryNotEmptyFailure(path)),
                    )
                }
            }
            // 裸 `rm --`：文件 / 空目录（GNU 的 rm 对空目录需要 -d，toybox 可以；
            // 为兼容两种实现，先试 `rm --`，失败再试 `rmdir --`）。
            val direct = transport.exec("rm -- $quoted")
            if (direct.isSuccess) return@withContext FileResult.ok(Unit)
            val viaRmdir = transport.exec("rmdir -- $quoted")
            if (viaRmdir.isSuccess) return@withContext FileResult.ok(Unit)
            FileResult.fail(
                ShellListingParser.classifyError(viaRmdir.stdout)
                    ?: FileOperationError.IoFailure(null),
            )
        } catch (e: ShellException) {
            FileResult.fail(FileOperationError.IoFailure(IOException("${transport.describe}：${e.message}")))
        }
    }

    /**
     * 重命名（同一父目录内）。
     *
     * ## 「目标已存在」必须在**发请求之前**判
     *
     * `mv` 的失败 stderr 分不清"没权限 / 源不存在 / 目标已存在"三种原因，
     * `ShellListingParser.classifyError` 只能按文本猜 —— 猜错就会把
     * 「同名文件已存在」翻译成「没有权限」，让用户去点一个无关的授权开关。
     *
     * 因此这里先 `test -e` / `test -L` 判目标是否存在，**发请求前就给出准确原因**。
     *
     * ## 链接语义
     *
     * `mv -- <link> <new>` 移动的是**链接本身**（`rename(2)` 语义，不跟随），
     * 与 `delete` 的口径一致。**不加 `-L` / `--follow`。**
     */
    override suspend fun rename(
        location: FileLocation,
        newName: String,
    ): FileResult<FileEntry> = withContext(ioDispatcher) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\u0000') ||
            trimmed == "." || trimmed == ".."
        ) {
            return@withContext FileResult.fail(FileOperationError.InvalidName)
        }
        val path = localPathOf(location)
            ?: return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        val parentPath = Paths.parentOrNull(path)
            ?: return@withContext FileResult.fail(FileOperationError.NotFound)
        // 名字没变 ⇒ 幂等成功（界面可能重复触发），不去碰文件系统。
        if (trimmed == Paths.name(path)) {
            return@withContext reloadEntry(path)
        }
        val target = Paths.join(parentPath, trimmed)
        try {
            val quotedSource = Quoting.shQuote(path)
            val quotedTarget = Quoting.shQuote(target)
            val sourceExists = transport.exec("test -e $quotedSource").isSuccess ||
                transport.exec("test -L $quotedSource").isSuccess
            if (!sourceExists) return@withContext FileResult.fail(FileOperationError.NotFound)
            // ⚠️ 发请求之前判"目标已存在"（见上方说明）。
            val targetExists = transport.exec("test -e $quotedTarget").isSuccess ||
                transport.exec("test -L $quotedTarget").isSuccess
            if (targetExists) return@withContext FileResult.fail(FileOperationError.AlreadyExists)

            val moved = transport.exec("mv -- $quotedSource $quotedTarget")
            if (!moved.isSuccess) {
                return@withContext FileResult.fail(
                    ShellListingParser.classifyError(moved.stdout)
                        ?: FileOperationError.IoFailure(null),
                )
            }
            reloadEntry(target)
        } catch (e: ShellException) {
            FileResult.fail(FileOperationError.IoFailure(IOException("${transport.describe}：${e.message}")))
        }
    }

    /**
     * 用同一条通道 stat 回来，得到**真实的**新条目（而不是在内存里拼一个"大概长这样"）。
     *
     * 与 [create] 末尾那段同一个手法：`parseStatLine` 只解析
     * `%F|%s|%Y|%a` 四个字段（**不含文件名**），所以 name/path/hidden/mimeType 要补齐。
     */
    private suspend fun reloadEntry(path: String): FileResult<FileEntry> {
        val stat = transport.exec(
            "toybox stat -c '${ShellListingParser.STAT_FORMAT}' -- ${Quoting.shQuote(path)}",
        )
        val parsed = if (stat.isSuccess) ShellListingParser.parseStatLine(stat.stdout) else null
        val name = Paths.name(path)
        val entry = parsed?.copy(
            id = path,
            path = path,
            name = name,
            hidden = Paths.isHidden(name),
            mimeType = if (parsed.isDirectory) null else MimeTypes.of(name),
        ) ?: FileEntry(
            id = path,
            path = path,
            name = name,
            isDirectory = false,
            size = -1L,
            lastModified = System.currentTimeMillis(),
            hidden = Paths.isHidden(name),
            mimeType = MimeTypes.of(name),
            permissions = EntryPermissions(readable = true, writable = true, executable = false),
        )
        return FileResult.ok(entry)
    }

    override fun toString(): String = "ShellFileRepository(${transport.describe})"

    /**
     * 给 `Android/data` / `Android/obb` 这一层的子目录补上 `appPackage`
     * （目录名即包名），其余路径原样返回。
     *
     * 为什么放在仓库层而不是解析器里：解析器是**纯字符串协议**的翻译器
     * （`find -printf` 输出 → [FileEntry]），不应该知道「Android 目录语义」；
     * 仓库层已经拿着规整过的父路径，判定只需一次后缀比较。
     */
    private fun List<FileEntry>.withAppPackages(parentPath: String): List<FileEntry> {
        if (isEmpty() || !AndroidAppDirs.isAppDataRoot(parentPath)) return this
        return map { entry ->
            val packageName = if (entry.isDirectory) {
                AndroidAppDirs.packageNameFor(parentPath, entry.name)
            } else {
                null
            }
            if (packageName == null || packageName == entry.appPackage) entry else entry.copy(appPackage = packageName)
        }
    }

    internal companion object {
        /**
         * 列一个目录：**一次进程启动，零 fork**。
         *
         * 结构（`POS` 是已转义的目录路径）：
         * ```sh
         * test -d '<dir>' || exit 4;
         * toybox find '<dir>' -mindepth 1 -maxdepth 1 -printf '%M|%m|%s|%T@|%f\0'
         * ```
         *
         * - 前半段把「确认是目录」并进来，省掉一次 `sh -c` 启动（特权通道上那是一次
         *   fork/exec + 一次 binder 往返）；退出码 [EXIT_NOT_DIRECTORY] 专表
         *   「不存在 / 不是目录」，与「命令本身失败」区分开。
         * - 后半段用 `-printf` 让 **find 自己** 格式化每条记录，不再为每个条目
         *   `fork+exec toybox stat`。实测 209 条目：**4.72 s → 0.02 s**。
         * - `%f` 是 basename（不含目录），父路径由解析器拼 —— 输出字节少一半。
         * - 记录之间用 `\0`：`%f` 里可能有换行，用 `\0` 才能无歧义切分。
         *
         * **不要**把它拆回「每文件一次 stat」：那是 230 倍的代价，实测数据记在
         * docs/T1-PERF-VS-MPMANAGER.md。
         *
         * ## 为什么用 [POS] 占位而不是 `%1$s`
         * 这个串里**本身就含 `%M`/`%m`/`%s`/`%T@`/`%f`** —— 它们是给 `find -printf`
         * 的，不是给 `String.format` 的。用 `String.format` 会直接抛
         * `UnknownFormatConversionException: Conversion = 'M'`（真机上踩到过）。
         * 因此改用显式替换，见 [listCommandFor]。
         */
        /** [LIST_COMMAND] 里的路径占位符（不会是合法路径的一部分）。 */
        const val POS: String = "@@CUFILES_DIR@@"

        /**
         * 「通道暂时未就绪」时的重试次数（首次 + 2 次重试）。
         *
         * 预算 = [NOT_READY_ATTEMPTS] × [NOT_READY_DELAY_MS] ≈ 300ms，比
         * [ShizukuBinderBridge.ATTACH_WINDOW_MS]（2s）小一个数量级：用户只会觉得
         * 「这次读得稍慢」，不会觉得卡住；而绝大多数情况下第一次等待就够了。
         */
        const val NOT_READY_ATTEMPTS: Int = 3

        /** 每次重试前的等待。见 [NOT_READY_ATTEMPTS] 的预算说明。 */
        const val NOT_READY_DELAY_MS: Long = 150L

        const val LIST_COMMAND: String =
            "test -d $POS || exit 4; " +
                "toybox find $POS -mindepth 1 -maxdepth 1 -printf '%M|%m|%s|%T@|%f\\0'"

        /** 把 [LIST_COMMAND] 里的 [POS] 换成已转义的目录路径。 */
        fun listCommandFor(quotedPath: String): String =
            LIST_COMMAND.replace(POS, quotedPath)

        /**
         * [LIST_COMMAND] 里「目标不是目录」的专用退出码。
         *
         * 选 4 而不是 1：`find` 自身失败（权限 / 找不到）通常是 1，两者必须能分开 ——
         * 一个是「路径不对」（报 `NotDirectory` / `NotFound`），
         * 另一个是「通道或权限出了问题」（要归类成 `PermissionDenied`）。
         * 与 MP-Manager 的 `LsListingSupport` 用同一个约定值。
         */
        const val EXIT_NOT_DIRECTORY: Int = 4
    }
}

/** 便于在错误信息里区分的通道标签。 */
internal fun GrantMethod.shellLabel(): String = when (this) {
    GrantMethod.ROOT -> "Root"
    GrantMethod.SHIZUKU -> "Shizuku"
    GrantMethod.DHIZUKU -> "Dhizuku"
    GrantMethod.NATIVE -> "原生"
}
