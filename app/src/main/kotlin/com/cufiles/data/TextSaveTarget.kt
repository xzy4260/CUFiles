package com.cufiles.data

import com.cufiles.core.FileLocation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 文本保存的后端能力抽象（0.1.24 t13）。
 *
 * ## 用户原话（逐条对应）
 *
 * > *「本地优先用**同目录临时文件**完成写入后再**安全替换**」*
 * > *「远端按后端**真实能力**实现写回，**不能把所有协议都当作支持原子 rename**」*
 * > *「保存前用可获得的**版本、ETag 或修改信息**检查外部冲突」*
 * > *「上传失败、断网、权限变化时**保留编辑内容**，**不先截断原件**」*
 * > *「**不把"已开始上传"显示成"已保存"**」*
 * > *「不能安全写回时明确**只读**并提供另存为」*
 *
 * ## 为什么 [atomicReplace] 是**类型上的一等事实**，而不是运行时探测
 *
 * 用户点名：*「不能把所有协议都当作支持原子 rename」*。
 *
 * | 后端 | 能原子替换吗 |
 * |---|---|
 * | 本地文件系统（同目录临时文件 + `rename(2)`）| ✅ |
 * | SFTP / SMB / WebDAV（服务端 `rename`）| ✅（多数） |
 * | FTP（`RNFR`/`RNTO`）| ⚠️ 依服务器实现 |
 * | **S3** | ❌ **对象存储没有 rename** —— 只能 copy + delete |
 * | **本轮远端（`writeFile` 未接入）** | ❌ **只读** |
 *
 * **⇒ 让每个实现自己声明 `atomicReplace`，调用方据此选择策略；而不是调用方假设、实现偷偷降级。**
 * 偷偷降级的后果：**保存看起来成功，而文件在失败时被截断**。
 */
interface TextSaveTarget {

    /**
     * 这个后端是否支持**原子替换**。
     *
     * `true` ⇒ 实现会"写临时文件 → rename 覆盖"，失败时原文件**完全不变**。
     * `false` ⇒ 实现只能"直接覆盖"，因此**保存中途失败会留下截断的文件** ——
     * 调用方（UI）必须据此提示风险，或提前告知"该后端不支持安全写回"。
     */
    val atomicReplace: Boolean

    /** 这个后端当前是否**可写**。`false` ⇒ UI 应只读 + 提供「另存为」。 */
    val writable: Boolean

    /**
     * 读当前版本标记（用于冲突检测）。**拿不到就返回 `null`**（不猜）。
     *
     * - 本地：`lastModified` + `length`
     * - 远端：ETag / `Last-Modified`（能拿到时）
     *
     * **⚠️ 返回 `null` 的含义是"这个后端给不出可靠的版本标记"** ——
     * 此时 [save] 的 `expectedVersion` 冲突检测**无法生效**，实现必须如实说明，
     * 不能假装校验过。
     */
    suspend fun versionOf(location: FileLocation): String?

    /**
     * 保存。
     *
     * @param expectedVersion 调用方读到的版本（[versionOf] 的返回值）。
     *   非 `null` 时**必须**在写入前比对；不一致 ⇒ 返回 [SaveOutcome.Conflict]。
     *   为 `null` ⇒ 不做冲突检测（调用方明确接受"覆盖"）。
     * @param onProgress 进度。**⚠️ 没有默认值** —— 一个空的进度回调会让
     *   "保存慢"和"卡死"看起来一样（本轮 `DefaultCallbackGuardTest` 拦的就是这个）。
     */
    suspend fun save(
        location: FileLocation,
        bytes: ByteArray,
        expectedVersion: String?,
        onProgress: (SaveProgress) -> Unit,
    ): SaveOutcome
}

/** 保存进度。 */
data class SaveProgress(
    val bytesDone: Long,
    val bytesTotal: Long,
    val phase: SavePhase,
) {
    val fraction: Float
        get() = if (bytesTotal <= 0) 0f else (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
}

/** 保存阶段。 */
enum class SavePhase {
    /** 校验版本 / 预检权限。 */
    CHECKING,

    /** 写临时文件（或直接写目标）。 */
    WRITING,

    /** 原子替换（仅 `atomicReplace = true` 的后端）。 */
    REPLACING,

    /** 已确认落盘。 */
    DONE,
}

/**
 * 保存结果。
 *
 * ## ⚠️ 这个类型里**没有**"进行中 = 已保存"
 *
 * 用户原话：*「**不把"已开始上传"显示成"已保存"**」*。
 *
 * ⇒ [Saved] **只在字节确实落盘且（原子后端）替换成功之后**才返回。
 * 上传中途失败必须走 [Failed]，**不能**因为"已经开始了"就报 [Saved]。
 *
 * ## 为什么 `Failed` 要带 `draftKept`
 *
 * 用户原话：*「上传失败、断网、权限变化时**保留编辑内容**」*。
 *
 * ⇒ "是否保留了草稿"是**实现必须回答的问题**，不是调用方猜的 ——
 * 因为只有实现知道"我是在哪一步失败的、那时编辑内容还在不在内存里"。
 */
sealed interface SaveOutcome {

    /** 已确认落盘。 */
    data class Saved(
        /** 保存后的新版本标记（供下次冲突检测）。 */
        val newVersion: String?,
        /** 是否经原子替换（`false` = 直接覆盖写了）。 */
        val atomic: Boolean,
    ) : SaveOutcome

    /**
     * 检测到**外部冲突**：文件在我们编辑期间被别人改了。
     *
     * **⇒ 不静默覆盖**（用户明确要求）。UI 应让用户选：
     * 「重新加载（丢弃我的修改）」/「另存为」/「强制覆盖」。
     */
    data class Conflict(
        /** 调用方以为的版本。 */
        val expectedVersion: String?,
        /** 磁盘上**实际**的版本。 */
        val actualVersion: String?,
    ) : SaveOutcome

    /** 后端**不可写** ⇒ UI 应只读 + 「另存为」（用户明确要求）。 */
    data class ReadOnly(val userReason: String) : SaveOutcome

    /**
     * 保存失败。
     *
     * @property draftKept **编辑内容是否仍在**（`false` = 丢了，必须告诉用户）。
     *   用户原话要求"失败时保留编辑内容"，所以 `false` 是一个**需要显式上报的严重情况**。
     */
    data class Failed(
        val userReason: String,
        val draftKept: Boolean,
        val cause: Throwable? = null,
    ) : SaveOutcome
}

/**
 * **本地文件系统**的保存实现：同目录临时文件 + 原子 rename。
 *
 * ## 用户要求的"同目录"是**技术必需**，不只是偏好
 *
 * `rename(2)` 只在**同一文件系统内**才是原子的。跨文件系统（`/sdcard` → `/data`）时：
 * - `Files.move(ATOMIC_MOVE)` 抛 `AtomicMoveNotSupportedException`；
 * - 而"复制 + 删除"**不是原子操作** ⇒ 中途失败会留下半个文件。
 *
 * **⇒ 临时文件必须放在目标文件的**同一个目录**里**（同目录必然同文件系统）。
 *
 * ## 失败时的保证
 *
 * | 失败点 | 原文件状态 |
 * |---|---|
 * | 版本冲突检测 | **完全不动**（还没开始写）|
 * | 临时文件写入中途（磁盘满/断电）| **完全不动**（写的是临时文件）|
 * | 临时文件已写完、rename 失败 | **完全不动**（rename 失败不改变原文件）|
 * | rename 成功 | 已替换（这就是成功路径）|
 *
 * **⇒ 任何失败路径下原文件都完好** —— 这是"不先截断原件"的结构性保证。
 */
class LocalTextSaveTarget(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TextSaveTarget {

    /** 本地文件系统支持原子 rename（同目录内）。 */
    override val atomicReplace: Boolean = true

    override val writable: Boolean = true

    override suspend fun versionOf(location: FileLocation): String? = withContext(ioDispatcher) {
        val file = fileOf(location) ?: return@withContext null
        // 与 save() 一致：版本看**解引用后的正文**，不看链接目录项
        versionOfFile(resolveSymlinkChain(file) ?: file)
    }

    override suspend fun save(
        location: FileLocation,
        bytes: ByteArray,
        expectedVersion: String?,
        onProgress: (SaveProgress) -> Unit,
    ): SaveOutcome = withContext(ioDispatcher) {
        val target = fileOf(location)
            ?: return@withContext SaveOutcome.ReadOnly("这不是本地文件位置，无法用本地方式保存")

        // ── ① 冲突检测（在**任何写入之前**）──────────────────────────
        onProgress(SaveProgress(0, bytes.size.toLong(), SavePhase.CHECKING))
        com.cufiles.core.editor.EditorLog.debug(
            "cufiles/editor/local.save enter | path=${target.absolutePath} | exists=${target.exists()} " +
                "| expected=$expectedVersion | actual=${versionOfFile(target)} | bytes=${bytes.size}",
        )
        if (expectedVersion != null) {
            val actual = versionOfFile(target)
            if (actual != expectedVersion) {
                com.cufiles.core.editor.EditorLog.warn("cufiles/editor/local.save conflict | expected=$expectedVersion actual=$actual")
                return@withContext SaveOutcome.Conflict(expectedVersion, actual)
            }
        }

        // ── ①b 符号链接：**替换链接指向的正文，不把链接本身换成普通文件**
        //
        // 用户原话：*「处理符号链接和权限语义，不能把链接意外替换成普通文件」*。
        //
        // `Files.move(tmp, link, ATOMIC_MOVE)` 的 `rename(2)` 作用在**链接自己的目录项**上
        // ⇒ 链接会被整个替换成普通文件，指向关系丢失。
        // ⇒ 先 `readSymbolicLink` 逐级解引用到最终正文（最多 32 级，防成环），
        //    临时文件放在**正文所在目录**（同目录 ⇒ 同文件系统 ⇒ rename 仍原子），
        //    替换的是正文；链接原样保留，仍指向新正文。
        val resolved = resolveSymlinkChain(target)
        if (resolved == null) {
            return@withContext SaveOutcome.Failed(
                userReason = "符号链接层级过深或成环，为保护原文件已放弃保存",
                draftKept = true,
            )
        }
        if (resolved != target) {
            // 版本检测也要看**正文**，而不是链接目录项
            if (expectedVersion != null && versionOfFile(resolved) != expectedVersion) {
                return@withContext SaveOutcome.Conflict(expectedVersion, versionOfFile(resolved))
            }
            // 正文不存在（悬空链接）⇒ 直接创建正文；链接仍然有效
            if (!resolved.exists() && resolved.parentFile?.isDirectory != true) {
                return@withContext SaveOutcome.Failed(
                    userReason = "链接指向的目录不存在：${resolved.parent}",
                    draftKept = true,
                )
            }
        }
        val realTarget = resolved

        // ── ② 父目录必须存在（不自动创建：路径错误时静默建目录更难排查）──
        val parent = realTarget.parentFile
        if (parent == null || !parent.isDirectory) {
            return@withContext SaveOutcome.Failed(
                userReason = "目标目录不存在：${parent?.absolutePath ?: "（未知）"}",
                draftKept = true,   // 还没开始写，内存里的内容当然还在
            )
        }

        // ── ③ 同目录临时文件（同文件系统 ⇒ rename 才是原子的）──────────
        val tmp = try {
            File.createTempFile(".cufiles-tmp-", ".part", parent)
        } catch (e: Exception) {
            return@withContext SaveOutcome.Failed(describeSaveFailure(e, realTarget), draftKept = true, cause = e)
        }
        try {
            onProgress(SaveProgress(0, bytes.size.toLong(), SavePhase.WRITING))
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                // fsync：不 fsync 时"写成功"只代表进了页缓存，掉电会丢
                out.fd.sync()
            }
            // 权限语义：新正文继承**原正文**的权限位，而不是 umask 的默认值
            // （否则 `0600` 的私密文件保存一次就变成 `0644`）
            copyPermissions(realTarget, tmp)
            onProgress(SaveProgress(bytes.size.toLong(), bytes.size.toLong(), SavePhase.WRITING))

            // ── ④ 原子替换 ─────────────────────────────────────────
            onProgress(SaveProgress(bytes.size.toLong(), bytes.size.toLong(), SavePhase.REPLACING))
            // 写入和 fsync 期间其他程序仍可能改动原件，提交前再次确认。
            if (expectedVersion != null) {
                val actual = versionOfFile(realTarget)
                if (actual != expectedVersion || resolveSymlinkChain(target) != realTarget) {
                    return@withContext SaveOutcome.Conflict(expectedVersion, actual)
                }
            }
            try {
                Files.move(tmp.toPath(), realTarget.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                // 同目录内不该发生；真发生了说明挂载点特殊（如某些 FUSE）。
                // ⇒ **不降级成非原子复制**（那会让"失败时原文件完好"的保证失效），
                //   失败时保留原件并清理暂存文件。
                return@withContext SaveOutcome.Failed(
                    userReason = "该文件系统不支持原子替换，为保护原文件已放弃保存",
                    draftKept = true,
                    cause = e,
                )
            }

            val v = versionOfFile(realTarget)
            // 文件已提交。通知回调失败不能将成功保存误报成失败。
            runCatching { onProgress(SaveProgress(bytes.size.toLong(), bytes.size.toLong(), SavePhase.DONE)) }
            com.cufiles.core.editor.EditorLog.debug("cufiles/editor/local.save committed | path=${realTarget.absolutePath} | newVersion=$v")
            SaveOutcome.Saved(newVersion = v, atomic = true)
        } catch (e: Throwable) {
            com.cufiles.core.editor.EditorLog.warn("cufiles/editor/local.save failed | path=${realTarget.absolutePath}", e)
            SaveOutcome.Failed(
                userReason = describeSaveFailure(e, realTarget),
                draftKept = true,       // 内容在内存里，调用方仍能"另存为"
                cause = e,
            )
        } finally {
            runCatching { tmp.delete() }
        }
    }

    // ------------------------------------------------------------ 内部

    /**
     * 逐级解引用符号链接到最终正文；最多 32 级（防成环）。
     * 非链接文件原样返回；超深/成环返回 `null`。
     *
     * ⚠️ `Files.isSymbolicLink` / `readSymbolicLink` 需要 API 26+；在更老的系统上
     * 这两个调用抛 `NoSuchFileException`/`UnsupportedOperationException` 之类 ——
     * 这里按「当作普通文件」处理（保守：那类系统上链接本来就少见，而误判成链接
     * 比误判成普通文件更危险）。
     */
    private fun resolveSymlinkChain(start: File): File? {
        var current = start
        var depth = 0
        while (depth < MAX_SYMLINK_DEPTH) {
            val isLink = try {
                Files.isSymbolicLink(current.toPath())
            } catch (_: Throwable) {
                false
            }
            if (!isLink) return current
            val target = try {
                Files.readSymbolicLink(current.toPath())
            } catch (_: Throwable) {
                return null
            }
            val next = if (target.isAbsolute) target.toFile() else File(current.parentFile, target.toString())
            if (!next.exists() && !Files.isSymbolicLink(next.toPath())) {
                // 悬空链接：返回它**指向的路径**，调用方会在那里创建正文（链接随之生效）
                return next.normalize()
            }
            current = next.normalize()
            depth += 1
        }
        return null
    }

    /** 让 [to] 继承 [from] 的权限位（失败不致命：权限继承是尽力而为，不是保存的前置条件）。 */
    private fun copyPermissions(from: File, to: File) {
        if (!from.exists()) return
        try {
            val perms = Files.getPosixFilePermissions(from.toPath())
            Files.setPosixFilePermissions(to.toPath(), perms)
            return
        } catch (_: Throwable) {
            // 非 POSIX 文件系统（FAT/exFAT/sdcardfs）⇒ 退回 java.io 的可写位
        }
        to.setReadable(from.canRead(), false)
        to.setWritable(from.canWrite(), false)
        to.setExecutable(from.canExecute(), false)
    }

    private companion object {
        const val MAX_SYMLINK_DEPTH = 32
    }

    private fun fileOf(location: FileLocation): File? = when (location) {
        is FileLocation.LocalPath -> File(StoragePaths.canonical(location.path))
        is FileLocation.RemotePath -> null   // 本地实现不处理远端
        is FileLocation.SafUri -> null       // SAF 需要 DocumentFile，另一条路径
    }

    /**
     * 版本标记：`lastModified:length`。
     *
     * ## 为什么不用内容哈希
     *
     * 哈希要**读整个文件** —— 对一个 100 MB 的日志，每次保存前读一遍是不可接受的。
     * `lastModified + length` 在"用户在别的应用里改了内容但大小恰好不变、
     * 且同一毫秒内"这种极端情况下会漏检 —— **但那比"每次读全文件"划算得多**。
     *
     * ⚠️ 文件不存在 ⇒ 返回 `"absent"`（而不是 `null`）：
     * **"文件不存在"本身是一个可比较的版本状态** —— 若调用方读到 `absent`
     * 而后文件被创建，那也是一次冲突。
     */
    private fun versionOfFile(file: File): String =
        if (!file.exists()) "absent" else "${file.lastModified()}:${file.length()}"

    /** 把异常翻译成用户能懂的一句话（不暴露堆栈）。 */
    private fun describeSaveFailure(e: Throwable, target: File): String = when {
        e is IOException && e.message?.contains("ENOSPC", ignoreCase = true) == true ->
            "磁盘空间不足，原文件未改动"
        e is IOException && e.message?.contains("EACCES", ignoreCase = true) == true ->
            "没有写入权限，原文件未改动"
        e is SecurityException ->
            "没有写入权限，原文件未改动"
        else ->
            "保存失败（原文件未改动）：${e.message ?: e::class.java.simpleName}"
    }
}

/**
 * **只读**后端：本轮远端就是这个状态（`writeFile` 未接入）。
 *
 * ## 用户明确允许这种状态
 *
 * > *「不能安全写回时明确**只读**并提供另存为。」*
 *
 * ## 为什么它也要实现 [TextSaveTarget] 而不是返回 null
 *
 * 因为 UI 需要**区分两件事**：
 * - "这个后端不支持保存"（应禁用编辑器或只读打开）；
 * - "这个位置不存在"（应报错）。
 *
 * **⇒ 一个显式的 [ReadOnlyTextSaveTarget] 让第一条变成类型上的事实，
 * 而不是"调用方去猜 null 是什么意思"。**
 */
class ReadOnlyTextSaveTarget(
    private val reason: String = "该位置暂不支持直接保存（远端写入能力尚未接入）",
) : TextSaveTarget {

    override val atomicReplace: Boolean = false

    override val writable: Boolean = false

    override suspend fun versionOf(location: FileLocation): String? = null

    override suspend fun save(
        location: FileLocation,
        bytes: ByteArray,
        expectedVersion: String?,
        onProgress: (SaveProgress) -> Unit,
    ): SaveOutcome {
        onProgress(SaveProgress(0, bytes.size.toLong(), SavePhase.CHECKING))
        return SaveOutcome.ReadOnly(reason)
    }
}
