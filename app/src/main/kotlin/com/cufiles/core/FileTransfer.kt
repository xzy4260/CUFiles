package com.cufiles.core

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * 传输进度（大文件后台流式 I/O 的可见状态）。
 *
 * ## 为什么是"阶段 + 字节"而不是一个百分比
 *
 * 用户对复制/移动的抱怨通常不是"没有进度条"，而是**"它到底在干什么"**：
 * 一个 3GB 目录的复制会经历「扫一遍算总量 → 逐文件写 → 回读校验 → 删源」四段，
 * 每段的耗时性质完全不同。只给百分比会让用户在第 3 段（校验）看着 100% 卡住
 * 五分钟，以为程序死了。
 *
 * 因此进度带 [phase]，界面按阶段换文案（`校验中…` / `删除源…`），
 * 而 [bytesDone] / [bytesTotal] 只描述**当前阶段**的字节数。
 *
 * ## `bytesTotal` 可能是 `-1`
 *
 * 远端目录的"总字节数"要先递归列一遍才知道（S3 的 ListObjects 是分页的，
 * FTP 的 LIST 没有总大小）。这一趟扫描本身可能比复制还贵，所以：
 * - **本地源**：扫描便宜，一定给出总数；
 * - **远端源**：给出 `-1`（未知），界面显示"已复制 X"而不是"X / Y"。
 *
 * 编一个假的总数（比如先全扫一遍再开始）看起来更"完整"，但那会让用户在
 * 一个 20 万文件的目录上先等 30 秒才看到任何进展 —— 那才是真的像卡死。
 */
data class TransferProgress(
    /** 当前阶段。 */
    val phase: TransferPhase,
    /** 当前阶段已完成的字节数。 */
    val bytesDone: Long = 0L,
    /** 当前阶段的总字节数；`-1` = 未知。 */
    val bytesTotal: Long = -1L,
    /** 已完成的条目数（文件 + 目录）。 */
    val entriesDone: Int = 0,
    /** 已知的条目总数；`-1` = 未知。 */
    val entriesTotal: Int = -1,
    /** 正在处理的条目名（界面显示"正在复制 xxx"）。 */
    val currentName: String = "",
) {
    /** 当前阶段的百分比；未知总量时为 `-1`。 */
    val percent: Int
        get() = if (bytesTotal <= 0) -1 else ((bytesDone * 100) / bytesTotal).toInt().coerceIn(0, 100)
}

/** 传输阶段。 */
enum class TransferPhase(
    /** 面向用户的中文短句。 */
    val label: String,
) {
    /** 扫描源树、算总量（本地才给总数）。 */
    SCANNING("正在统计"),

    /** 复制字节。 */
    COPYING("正在复制"),

    /** 回读校验（大小比对）。 */
    VERIFYING("正在校验"),

    /** 删除源（只在移动且全部成功时发生）。 */
    DELETING_SOURCE("正在删除源"),

    /** 完成。 */
    DONE("完成"),
}

/** 一个条目被**跳过**的原因（跳过 ≠ 失败：跳过是有意的、可解释的）。 */
enum class SkipReason(
    val label: String,
) {
    /** 目标已存在。**默认不覆盖、不删源**（用户要求）。 */
    TARGET_EXISTS("目标已存在，已跳过（未覆盖）"),

    /** 读不了（权限 / 通道失败）。 */
    UNREADABLE("读不到内容，已跳过"),

    /** 符号链接：无法在不伤及目标的前提下安全复制。 */
    SYMLINK_UNSAFE("符号链接无法安全复制，已跳过"),

    /** 目标目录已被本次操作之外的改动占用。 */
    TARGET_BLOCKED("目标位置不可用，已跳过"),

    /** 名字在目标侧非法（协议清洗后为空等）。 */
    INVALID_NAME("名称在该协议下非法，已跳过"),
}

/** 一条跳过记录（界面汇总展示，不是错误）。 */
data class SkipNote(
    val path: String,
    val reason: SkipReason,
    val detail: String = "",
) {
    /** 面向用户的一行说明。 */
    fun userLine(): String = if (detail.isBlank()) reason.label else "${reason.label}：$detail"
}

/** 一条失败记录（与跳过分开：失败意味着"我们试了但没成功"）。 */
data class FailureNote(
    val path: String,
    val detail: String,
)

/**
 * 一次复制/移动的结果。
 *
 * ## 为什么需要区分 `copied` / `skipped` / `failures` 三个集合
 *
 * 移动的**删源判据**完全依赖它们：只要有**任何一个**子项被跳过或失败，
 * 源目录就**绝不能删**（用户原话：*「目录里有跳过/失败/未复制的子项 ⇒
 * 绝不能删掉整个源目录」*）。把它做成三个显式集合，而不是一个 `Boolean`，
 * 就是为了让那条判据不可能被"顺手"绕过。
 */
data class TransferReport(
    val copied: List<String> = emptyList(),
    val skipped: List<SkipNote> = emptyList(),
    val failures: List<FailureNote> = emptyList(),
    /** 源是否被删除（移动成功且**全部**条目校验通过）。 */
    val sourceDeleted: Boolean = false,
    /** 是否被用户取消。 */
    val cancelled: Boolean = false,
    /** 是否走了后端原地移动（`rename(2)` / 协议 `rename`），而不是复制+删除。 */
    val inPlace: Boolean = false,
) {
    /** 全部成功（复制 + 校验），没有跳过也没有失败。 */
    val isClean: Boolean get() = skipped.isEmpty() && failures.isEmpty() && !cancelled

    /**
     * 这条结果**是否可以删源**。
     *
     * 判据刻意写得非常窄 —— 只有「干净成功」才允许删源。理由：跳过（同名已存在）
     * 意味着那个子项**没有**被复制到目标，删源就是**数据丢失**。
     *
     * 空目录的移动也走这条：`copied` 为空、`isClean` 为真 ⇒ 允许删源（源本来就没内容）。
     */
    val safeToDeleteSource: Boolean get() = isClean

    /** 面向用户的一句话摘要。 */
    fun summary(): String = buildString {
        if (inPlace) {
            append(if (sourceDeleted) "已移动" else "已移动（源未能删除）")
        } else {
            append("已复制 ${copied.size} 项")
            if (sourceDeleted) append("，已删除源")
        }
        if (skipped.isNotEmpty()) append("，跳过 ${skipped.size} 项")
        if (failures.isNotEmpty()) append("，失败 ${failures.size} 项")
        if (cancelled) append("，已取消")
    }

    companion object {
        /** 被取消。 */
        fun cancelled(): TransferReport = TransferReport(cancelled = true)
    }
}

/** 传输端点上的一个节点（本地 / 远端共用的中立表示）。 */
data class TransferNode(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
    val isSymlink: Boolean = false,
    val linkTarget: String? = null,
    val linkBroken: Boolean = false,
    val lastModified: Long? = null,
)

/**
 * 一个可读可写的传输端点（本地卷 / 某条网络存储）。
 *
 * ## 契约
 *
 * - **不抛异常**：所有方法返回 [Result]，失败带上可展示的消息；
 * - **自己切线程**（实现内部 `withContext(Dispatchers.IO)`）；
 * - [list] **必须返回完整集合**（含隐藏条目）：传输不能走"界面可见集合" ——
 *   用户明确点出的坑就是"移动时隐藏文件没跟着走"。隐藏只是**显示**层的过滤，
 *   见 `FileFilter`；传输层拿到的永远是不过滤的列表；
 * - [renameInPlace] 只在**同一条连接 / 同一个卷**内语义成立，调用方负责判定。
 */
interface TransferEndpoint {

    /** 诊断名（日志 / 错误文案用）。 */
    val label: String

    /**
     * 这个端点是不是**网络存储**（0.1.24 P0：数据丢失修复）。
     *
     * ## 为什么必须显式声明，而不是让传输层去猜
     *
     * 防自身 / 自身子目录的判据**本地与远程完全不同**：
     *
     * | | 本地 | 远程 |
     * |---|---|---|
     * | 算法 | `PathSafety.assess`（**别名映射** + 符号链接等价 + 段级祖先） | `PathSafety.assessRemote`（纯前缀比较） |
     * | 为什么 | `/sdcard/x` 与 `/storage/emulated/0/x` 是**同一个目录** | 远程路径**没有**别名，且 `/sdcard` 是服务器真实目录名 |
     *
     * **反过来用会丢数据**：把本地的 `/sdcard/parent` 交给"远程纯前缀比较"，
     * 它会认为 `/storage/emulated/0/parent/sub` **不在** `/sdcard/parent` 之内
     * —— 于是"把目录移动进自己的子目录"**被放行**，然后 `deleteTree` 删掉了源，
     * 连同刚拷进去的那一份。实测该路径会让 4 个条目（含 2 个文件）不可恢复地消失。
     *
     * 缺省 `false`（本地）：既有端点是本地语义，且**保守方向是"更严格的判据"**
     * —— 见 [FileTransfer.safetyCheck]。
     */
    val isRemote: Boolean get() = false
    val remoteId: String? get() = null

    /** 查询节点；不存在返回 `null`。 */
    suspend fun stat(path: String): TransferNode?

    /** 列出直接子项（**完整**集合，含隐藏项）。 */
    suspend fun list(path: String): Result<List<TransferNode>>

    /** 打开只读流（调用方负责 close）。 */
    suspend fun openRead(path: String): Result<InputStream>

    /** 新建目录（已存在视为成功）。 */
    suspend fun createDirectory(path: String): Result<Unit>

    /** 写一个新文件；[size] 为 `-1` 表示长度未知（流式写直到 EOF）。 */
    suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit>

    /** 原地重命名（同一卷 / 同一连接内）。跨卷时必须失败，**不能**降级成复制。 */
    suspend fun renameInPlace(from: String, to: String): Result<Unit>

    /** 删除文件或**空**目录。 */
    suspend fun delete(path: String): Result<Unit>
}

/**
 * 流式复制 / 移动的引擎（数据层唯一实现，本地与六协议共用）。
 *
 * ## 它实现的决策树（`docs/T2-FILE-OPS.md` §2 的可执行版本）
 *
 * ```
 * move(src → dst)
 * ├── 同一个端点 && 同一文件系统/连接 ⇒ 原地 rename（原子、零拷贝）
 * └── 否则 ⇒ copy(src → dst) 然后**仅当** report.isClean 才删源
 *      copy 内部:
 *      ├── 同名已存在 ⇒ 跳过 + 记录（不覆盖、不删源）
 *      ├── 符号链接 ⇒ 默认跳过并提示（除非同协议且目标协议也支持链接）
 *      └── 逐文件流式写（chunk），完成后回读校验大小
 * ```
 *
 * ## 三条硬约束（都来自用户的真实抱怨）
 *
 * 1. **绝不整文件读进内存**：固定 [chunkSize] 的缓冲区，`read`/`write` 循环；
 * 2. **隐藏文件必须一起走**：[list] 拿到的是完整集合，本类**不做**任何过滤
 *    （连 `hidden` 这个字段都不看 —— 它只影响界面显示）；
 * 3. **取消是协作式的**：每个 chunk 前 `ensureActive()`，取消后立刻停手，
 *    并把"已经写了几个文件"如实计入 [TransferReport]（**不删源**）。
 */
class FileTransfer(
    private val safety: PathSafety = PathSafety(),
    /** 每次读写多少字节。64 KiB 是 FUSE / SFTP 上实测吞吐与内存的折中。 */
    private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    /** 进度回调；在 IO 线程上被调用，实现方需自己切回主线程。 */
    private val onProgress: (TransferProgress) -> Unit = {},
) {

    /**
     * 复制 [sourcePath]（在 [source] 端点里）到 [targetDir]（在 [target] 端点里），
     * 目标名默认沿用源名。
     *
     * @param targetName 目标文件名；`null` = 用源的名字。
     * @param sameEndpoint 两端是否是**同一个**端点（同一条连接 / 同一个卷）。
     *   仅用于能力判定与日志；复制路径本身不依赖它。
     */
    suspend fun copy(
        source: TransferEndpoint,
        sourcePath: String,
        target: TransferEndpoint,
        targetDir: String,
        targetName: String? = null,
        sourceIsSymlink: Boolean = false,
        sourceLinkBroken: Boolean = false,
        sameEndpoint: Boolean = false,
        /**
         * 源是否目录。**只有目录才可能"复制/移动进自己的子目录"**
         * —— 这条信息不精确时，防自身判据会被绕过（P0，见 [safetyCheck]）。
         *
         * 缺省 `true`：不确定时按"可能是目录"处理（保守方向 = 更严格的判据）。
         */
        sourceIsDirectory: Boolean = true,
    ): TransferReport = copyPlanned(source, sourcePath, target, targetDir, targetName, sourceIsSymlink,
        sourceLinkBroken, sourceIsDirectory, null)

    private suspend fun copyPlanned(
        source: TransferEndpoint, sourcePath: String, target: TransferEndpoint, targetDir: String,
        targetName: String?, sourceIsSymlink: Boolean, sourceLinkBroken: Boolean,
        sourceIsDirectory: Boolean, movePlan: MutableList<TransferNode>?,
    ): TransferReport {
        val name = targetName?.takeIf { it.isNotBlank() } ?: nameOf(sourcePath)
        val targetPath = RemotePaths.join(targetDir, name)

        // ── 防自身 / 自身子目录 ─────────────────────────────────────────
        //
        // 这条判据必须在**任何 I/O 之前**做：若目标在源之内，先建目录再复制会
        // 造出一条无限增长的路径，而移动时删源会把刚写的那份一起删掉。
        // ⚠️ P0（0.1.24）：**无条件**做这道判据。
        //
        // 它曾经被包在 `if (sameEndpoint) { … }` 里，而 `sameEndpoint` 是
        // "同卷/同连接"的**能力判定结论**（见 `FileOperationsLauncher`），
        // 缺省链路里它对本地路径恒为 `false` ⇒ **整道防自身判据被跳过**
        // ⇒ 把 `parent/` 移动进 `parent/sub/` 放行，`deleteTree` 删源后
        // **实测丢 4 个条目（含 2 个文件），零提示**。
        //
        // ## 为什么不该用 `sameEndpoint` 当开关
        //
        // "是不是同一个端点"回答的是**怎么搬字节**（原地 rename 还是复制+删除）。
        // 而"目标在不在源之内"回答的是**这次搬合不合法** ——
        // **合法性与实现方式无关**：跨卷移动同样可以把目录搬进它自己的子目录
        // （目标在另一卷上也可能落在源的子树里，例如经符号链接）。
        //
        // `safetyCheck` 内部已经按 [TransferEndpoint.isRemote] 分流：
        // 本地走 `assess`（别名 + 链接等价 + 段级祖先），远程走 `assessRemote`（纯前缀）。
        val safety = safetyCheck(
            source = source,
            target = target,
            sourcePath = sourcePath,
            sourceIsDirectory = sourceIsDirectory,
            targetPath = targetPath,
            targetDir = targetDir,
        )
        if (safety is SafetyCheck.Reject) {
            return TransferReport(failures = listOf(FailureNote(sourcePath, safety.detail)))
        }

        // 符号链接：默认**不跟随、不复制**，只跳过并提示。
        // 理由见 `TransferReport` 与 `docs/T2-FILE-OPS.md` §3：
        // 复制一个链接在多数协议上没有"创建链接"语义（FTP/S3/WebDAV 根本没有），
        // 若跟随目标复制，则会变成一个**普通文件/目录**，语义已被悄悄改变。
        if (sourceIsSymlink) {
            return TransferReport(
                skipped = listOf(
                    SkipNote(
                        path = sourcePath,
                        reason = SkipReason.SYMLINK_UNSAFE,
                        detail = if (sourceLinkBroken) "链接已失效（目标不存在）" else "不跟随链接复制",
                    ),
                ),
            )
        }

        val root = source.stat(sourcePath)
            ?: return TransferReport(failures = listOf(FailureNote(sourcePath, "源不存在")))
        if (root.isSymlink) return TransferReport(skipped = listOf(SkipNote(sourcePath, SkipReason.SYMLINK_UNSAFE)))
        movePlan?.add(root)

        // 单个文件：不扫树、直接写。这条快路径必须存在，否则"复制一个文件"会先
        // 建一个同名目录（`root.isDirectory == false` 时下面的 `createDirectory` 不会跑，
        // 但 `plan` 为空会让循环一次都不执行 ⇒ 什么也没复制）。
        if (!root.isDirectory) {
            // ── 同名默认跳过 ──（与目录内子项同一口径）
            if (target.stat(targetPath) != null) {
                return TransferReport(
                    skipped = listOf(SkipNote(sourcePath, SkipReason.TARGET_EXISTS, targetPath)),
                )
            }
            onProgress(
                TransferProgress(
                    phase = TransferPhase.COPYING,
                    bytesTotal = root.size.coerceAtLeast(0),
                    entriesTotal = 1,
                    currentName = root.name,
                ),
            )
            val written = copyFile(source, root, target, targetPath, 0L, root.size.coerceAtLeast(0), 1, 0)
            return when (written) {
                is FileCopy.Ok -> {
                    val actual = target.stat(targetPath)
                    val failure = when {
                        actual == null || actual.isDirectory || actual.isSymlink ->
                            listOf(FailureNote(targetPath, "校验失败：目标文件不存在或类型已改变"))
                        actual.size != written.bytes ->
                            listOf(FailureNote(targetPath, "校验失败：大小不一致（源 ${written.bytes} B，目标 ${actual.size} B）"))
                        else -> emptyList()
                    }
                    onProgress(TransferProgress(phase = TransferPhase.DONE))
                    TransferReport(copied = listOf(targetPath), failures = failure)
                }
                is FileCopy.Skip -> TransferReport(
                    skipped = listOf(SkipNote(sourcePath, written.reason, written.detail)),
                )
                is FileCopy.Fail -> TransferReport(failures = listOf(FailureNote(sourcePath, written.detail)))
            }
        }

        onProgress(TransferProgress(phase = TransferPhase.SCANNING, currentName = root.name))
        val plan = ArrayList<TransferNode>()
        val totalBytes = scan(source, root, plan).getOrElse {
            return TransferReport(failures = listOf(FailureNote(sourcePath, it.message ?: "无法完整读取源目录")))
        }
        movePlan?.addAll(plan)

        onProgress(
            TransferProgress(
                phase = TransferPhase.COPYING,
                bytesTotal = totalBytes,
                entriesTotal = plan.size,
            ),
        )

        val copied = ArrayList<String>()
        val skipped = ArrayList<SkipNote>()
        val failures = ArrayList<FailureNote>()
        val sizes = HashMap<String, Long>()
        val blocked = mutableSetOf<String>()
        var doneBytes = 0L
        var doneEntries = 0

        // 根目录先建出来（否则子项无处可写）。
        if (root.isDirectory) {
            target.createDirectory(targetPath).onFailure {
                return TransferReport(failures = listOf(FailureNote(targetPath, it.message ?: "无法创建目录")))
            }
        }

        for (node in plan) {
            currentCoroutineContext().ensureActive()
            val relative = relativeOf(node.path, sourcePath)
            val destination = if (relative.isEmpty()) targetPath else RemotePaths.join(targetPath, relative)
            if (RemotePaths.parentOf(destination) in blocked) {
                if (node.isDirectory) blocked += destination
                doneEntries++
                continue
            }

            onProgress(
                TransferProgress(
                    phase = TransferPhase.COPYING,
                    bytesDone = doneBytes,
                    bytesTotal = totalBytes,
                    entriesDone = doneEntries,
                    entriesTotal = plan.size,
                    currentName = node.name,
                ),
            )

            if (node.isSymlink) {
                skipped += SkipNote(node.path, SkipReason.SYMLINK_UNSAFE, if (node.linkBroken) "链接已失效" else "不跟随链接复制")
                doneEntries++
                continue
            }
            if (node.isDirectory) {
                target.createDirectory(destination).onFailure {
                    blocked += destination
                    failures += FailureNote(node.path, it.message ?: "无法创建目录")
                }
                doneEntries++
                continue
            }

            // ── 同名默认跳过 ─────────────────────────────────────────
            // 用户要求「同名默认跳过并提示，不覆盖、不删源」。
            // 因此这里**先看目标是否存在**，存在就直接记录跳过 —— 连流都不打开，
            // 免得白白传一遍再覆盖。
            if (target.stat(destination) != null) {
                skipped += SkipNote(node.path, SkipReason.TARGET_EXISTS, destination)
                doneEntries++
                continue
            }

            val written = copyFile(source, node, target, destination, doneBytes, totalBytes, plan.size, doneEntries)
            when (written) {
                is FileCopy.Ok -> {
                    doneBytes += written.bytes
                    copied += destination
                    sizes[destination] = written.bytes
                }
                is FileCopy.Skip -> skipped += SkipNote(node.path, written.reason, written.detail)
                is FileCopy.Fail -> failures += FailureNote(node.path, written.detail)
            }
            doneEntries++
        }

        // ── 校验 ─────────────────────────────────────────────────────
        // 只有真正写了文件的复制才需要校验；跳过/失败的已经在上面被记录，
        // 而"被跳过"本身就意味着目标不完整 ⇒ 不允许删源（见 safeToDeleteSource）。
        //
        // 校验口径是**大小比对**（源 `stat` vs 目标 `stat`）。刻意不做内容哈希：
        // 一趟回读 + 哈希会把一次移动的耗时翻倍，而对文件管理器最典型的
        // 失败模式（写到一半断开、配额不足、协议丢包）来说，大小不等是很可靠的
        // 报警器。内容级校验留给"校验完整性"这种显式动作（不在本轮范围）。
        if (failures.isEmpty() && skipped.isEmpty() && copied.isNotEmpty()) {
            onProgress(TransferProgress(phase = TransferPhase.VERIFYING, entriesTotal = copied.size))
            for ((index, destination) in copied.withIndex()) {
                currentCoroutineContext().ensureActive()
                val expectedSize = sizes[destination]
                val actual = target.stat(destination)
                if (actual == null || actual.isDirectory || actual.isSymlink) {
                    failures += FailureNote(destination, "校验失败：目标文件不存在或类型已改变")
                    continue
                }
                if (expectedSize != null && actual.size != expectedSize) {
                    failures += FailureNote(
                        destination,
                        "校验失败：大小不一致（源 $expectedSize B，目标 ${actual.size} B）",
                    )
                }
                onProgress(
                    TransferProgress(
                        phase = TransferPhase.VERIFYING,
                        entriesDone = index + 1,
                        entriesTotal = copied.size,
                        currentName = nameOf(destination),
                    ),
                )
            }
        }

        onProgress(TransferProgress(phase = TransferPhase.DONE))
        return TransferReport(copied = copied, skipped = skipped, failures = failures)
    }

    /**
     * 移动：优先原地 `rename`，否则复制 + 校验 + **仅在干净成功时**删源。
     *
     * @param inPlaceAllowed 调用方判定的"同卷 / 同连接"结论。`true` 时先试原地移动；
     *   它失败（例如跨卷 `EXDEV`）就**降级**成复制+删除 —— 但这次降级必须是
     *   由调用方明确允许的（见 [FileOperations]），本类不猜。
     */
    suspend fun move(
        source: TransferEndpoint,
        sourcePath: String,
        target: TransferEndpoint,
        targetDir: String,
        targetName: String? = null,
        inPlaceAllowed: Boolean = false,
        sourceIsSymlink: Boolean = false,
        sourceLinkBroken: Boolean = false,
        sameEndpoint: Boolean = false,
    ): TransferReport {
        val name = targetName?.takeIf { it.isNotBlank() } ?: nameOf(sourcePath)
        val targetPath = RemotePaths.join(targetDir, name)

        // ⚠️ P0（0.1.24）：`sourceIsDirectory` **由本方法自己 stat 一次**，
        // 不靠调用方传 —— 因为"移动进自己的子目录"这条判据的**唯一**依赖就是它，
        // 而调用方（UI 层的 `FileContextMenuState`）根本没有这个信息
        // （它只知道 `FileEntry`，而 `FileEntry` 与传输端点之间没有保证一致）。
        //
        // 这次 stat 的代价：一次元数据读取，而移动本身是重 IO 操作 —— 可忽略。
        // 反过来，漏掉它会让防自身判据**完全失效**（实测丢 4 项，见 `docs/T2-FILE-OPS.md`）。
        val sourceIsDirectoryForCheck = source.stat(sourcePath)?.isDirectory ?: true

        // ⚠️ P0（0.1.24）：**无条件**做这道判据（理由见 `copy()` 里同一段注释）。
        //
        // 移动比复制更危险：放行之后的 `deleteTree` 会把**刚搬进去的那一份**
        // 连同源一起删掉，用户看到的是"整个目录凭空消失"。
        val safety = safetyCheck(
            source = source,
            target = target,
            sourcePath = sourcePath,
            sourceIsDirectory = sourceIsDirectoryForCheck,
            targetPath = targetPath,
            targetDir = targetDir,
        )
        if (safety is SafetyCheck.Reject) {
            return TransferReport(failures = listOf(FailureNote(sourcePath, safety.detail)))
        }

        // ── 就地移动（原子、零拷贝） ──────────────────────────────────
        //
        // 符号链接也可以就地移动：`rename(2)` 移动的是链接本身，不碰目标。
        // 这正是用户要的「删除/重命名符号链接应作用于链接本身」。
        if (inPlaceAllowed) {
            if (target.stat(targetPath) != null) {
                return TransferReport(
                    skipped = listOf(SkipNote(sourcePath, SkipReason.TARGET_EXISTS, targetPath)),
                )
            }
            source.renameInPlace(sourcePath, targetPath).onFailure { error ->
                // 原地移动失败**不吞**：把原因如实带回，由调用方决定要不要降级。
                return TransferReport(
                    failures = listOf(FailureNote(sourcePath, error.message ?: "原地移动失败")),
                )
            }
            return TransferReport(
                copied = listOf(targetPath),
                sourceDeleted = true,
                inPlace = true,
            )
        }

        val plan = ArrayList<TransferNode>()
        val report = copyPlanned(
            source = source,
            sourcePath = sourcePath,
            target = target,
            targetDir = targetDir,
            targetName = name,
            sourceIsSymlink = sourceIsSymlink,
            sourceLinkBroken = sourceLinkBroken,
            sourceIsDirectory = sourceIsDirectoryForCheck,
            movePlan = plan,
        )
        // ⚠️ 删源判据：**只有干净成功**才删。任何一个跳过（同名已存在）或失败，
        // 都意味着目标缺东西 —— 此时删源就是不可恢复的数据丢失。
        if (!report.safeToDeleteSource) {
            return report.copy(sourceDeleted = false)
        }
        onProgress(TransferProgress(phase = TransferPhase.DELETING_SOURCE, currentName = nameOf(sourcePath)))
        // 只删除复制时记录的条目。重新遍历后直接递归删除会误删复制期间新建的文件。
        fun failed(node: TransferNode, reason: String) = report.copy(failures = listOf(FailureNote(node.path, reason)))
        val known = plan.associateBy { it.path }
        for (node in plan) {
            currentCoroutineContext().ensureActive()
            if (source.stat(node.path) != node) return failed(node, "移动期间源条目已变化，已保留源文件")
            val relative = relativeOf(node.path, sourcePath)
            val destination = if (relative.isEmpty()) targetPath else RemotePaths.join(targetPath, relative)
            val result = target.stat(destination)
            if (result == null || result.isSymlink || result.isDirectory != node.isDirectory ||
                (!node.isDirectory && (node.size < 0 || result.size != node.size))) {
                return failed(node, "无法确认目标完整，已保留源文件")
            }
            if (node.isDirectory) {
                val children = source.list(node.path).getOrElse { return failed(node, "无法复核源目录") }
                if (children.any { it != known[it.path] }) return failed(node, "源目录内容已变化，已保留源文件")
            }
        }
        for (node in plan.asReversed()) {
            currentCoroutineContext().ensureActive()
            if (!node.isDirectory && source.stat(node.path) != node) return failed(node, "源文件已变化，已停止删除")
            source.delete(node.path).onFailure { return failed(node, it.message ?: "无法删除源条目") }
        }
        return report.copy(sourceDeleted = true)
    }

    /** 扫一遍源树，填充 [plan]（**完整**集合，含隐藏项），返回已知总字节数。 */
    private suspend fun scan(
        endpoint: TransferEndpoint,
        node: TransferNode,
        plan: MutableList<TransferNode>,
    ): Result<Long> {
        var total = 0L
        val directories = ArrayDeque<TransferNode>()
        val visited = hashSetOf(node.path)
        directories.add(node)
        while (directories.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val parent = directories.removeFirst()
            val children = endpoint.list(parent.path).getOrElse { return Result.failure(it) }
            for (child in children) {
                if (!visited.add(child.path)) return Result.failure(IllegalStateException("目录中出现重复路径：${child.path}"))
                plan += child
                if (child.isSymlink) continue
                if (child.isDirectory) directories.add(child) else total += child.size.coerceAtLeast(0)
            }
        }
        return Result.success(total)
    }

    private suspend fun copyFile(
        source: TransferEndpoint,
        node: TransferNode,
        target: TransferEndpoint,
        destination: String,
        doneBytes: Long,
        totalBytes: Long,
        entriesTotal: Int,
        entriesDone: Int,
    ): FileCopy {
        val input = source.openRead(node.path).getOrElse {
            return FileCopy.Skip(SkipReason.UNREADABLE, it.message ?: "")
        }
        // ── 0.1.79：真实字节进度（单文件也上报）────────────────────────────
        //
        // 旧版只在每个条目开始/完成时上报 ⇒ 单文件传输期间 bytesDone 恒 0，
        // 任务弹窗只能画不确定态循环动画。现在在写流外包一层计数流，定期把
        // 「已读取字节数」按当前条目 + 已完成字节折算成真实 COPYING 进度
        // （0.1.80：32ms 节流 + 字节变化即上报，UI 再做 140ms 线性补间；本地与六种远端协议都走同一处）。
        val counted = AtomicLong(0L)
        val counting = object : FilterInputStream(input) {
            override fun read(): Int {
                val b = super.read()
                if (b >= 0) counted.incrementAndGet()
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) counted.addAndGet(n.toLong())
                return n
            }
            override fun skip(n: Long): Long {
                val skipped = super.skip(n)
                if (skipped > 0) counted.addAndGet(skipped)
                return skipped
            }
        }
        try {
            return coroutineScope {
                val ticker = launch {
                    var lastDone = -1L
                    while (isActive) {
                        delay(PROGRESS_TICK_MILLIS)
                        val done = counted.get()
                        if (done <= 0L || done == lastDone) continue
                        lastDone = done
                        onProgress(
                            TransferProgress(
                                phase = TransferPhase.COPYING,
                                bytesDone = doneBytes + done,
                                bytesTotal = totalBytes,
                                entriesDone = entriesDone,
                                entriesTotal = entriesTotal,
                                currentName = node.name,
                            ),
                        )
                    }
                }
                try {
                    target.writeFile(destination, node.size, counting).fold(
                        onSuccess = {
                            ticker.cancel()
                            onProgress(
                                TransferProgress(
                                    phase = TransferPhase.COPYING,
                                    bytesDone = doneBytes + node.size.coerceAtLeast(0),
                                    bytesTotal = totalBytes,
                                    entriesDone = entriesDone,
                                    entriesTotal = entriesTotal,
                                    currentName = node.name,
                                ),
                            )
                            val bytes = counted.get()
                            if (node.size >= 0 && bytes != node.size) FileCopy.Fail("读取字节数与源文件大小不符")
                            else FileCopy.Ok(bytes)
                        },
                        onFailure = {
                            ticker.cancel()
                            FileCopy.Fail(it.message ?: "写入失败")
                        },
                    )
                } catch (t: Throwable) {
                    ticker.cancel()
                    throw t
                }
            }
        } finally {
            if (source.isRemote) {
                // FTP consumes the final 226 reply on close. Hold the session gate through that read.
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable + kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { input.close() }
                }
            } else runCatching { input.close() }
        }
    }

    private sealed interface FileCopy {
        data class Ok(val bytes: Long) : FileCopy
        data class Skip(val reason: SkipReason, val detail: String) : FileCopy
        data class Fail(val detail: String) : FileCopy
    }

    /**
     * 防自身 / 自身子目录的**统一判据**（P0：0.1.24）。
     *
     * ## 为什么要按 `isRemote` 分流，而不能只用一个
     *
     * | 位置 | 正确判据 | 用错会怎样 |
     * |---|---|---|
     * | 本地 | [PathSafety.assess]（别名映射 + 符号链接等价 + 段级祖先） | 用 `assessRemote`：`/sdcard/parent` 与 `/storage/emulated/0/parent/sub` 被当成**不相关** ⇒ 放行"移动进自己的子目录" ⇒ **删源时把刚拷的也删掉（实测丢 4 项）** |
     * | 远程 | [PathSafety.assessRemote]（纯前缀） | 用 `assess`：会把远程的 `/sdcard` 映射成本地共享存储 ⇒ 判到一条**服务器上不存在**的路径 |
     *
     * ## 为什么这条判据此前是"死"的
     *
     * `PathSafety.assess()` 在修复前**零调用点**：`FileTransfer` 的两处都写成了
     * `assessRemote`，于是**本地路径也走了远程前缀比较**。
     * `PathSafetyTest` 的 16 条全绿 —— 因为它测的正是那个**没人调用**的 `assess()`。
     *
     * **"函数写好了但没调用"是本轮第二次出现**（另一次是 `HybridFileRepository`
     * 漏覆盖 `capabilityOf`）。两者都说明：**单测覆盖函数 ≠ 函数被接到调用链上。**
     *
     * @param sourceIsDirectory 源是否目录 —— **只有目录才可能"移动进自己的子目录"**，
     *   传错会让判据形同虚设。
     */
    private fun safetyCheck(
        source: TransferEndpoint,
        target: TransferEndpoint,
        sourcePath: String,
        sourceIsDirectory: Boolean,
        targetPath: String,
        targetDir: String,
    ): SafetyCheck = if (source.remoteId != target.remoteId) {
        // Identical path strings on two different stores identify independent files.
        SafetyCheck.Ok
    } else if (source.isRemote) {
        safety.assessRemote(sourcePath, targetPath, targetDir)
    } else {
        safety.assess(
            sourcePath = sourcePath,
            sourceIsDirectory = sourceIsDirectory,
            targetPath = targetPath,
            targetDir = targetDir,
        )
    }

    companion object {
        /** 64 KiB：FUSE 与 SFTP 上吞吐/内存的折中（SFTP 的包大小上限是 32 KiB 的整数倍）。 */
        const val DEFAULT_CHUNK_SIZE: Int = 64 * 1024

        /**
         * 0.1.80：真实字节进度的采样间隔（ms）—— 80→32（约 30fps 原始字节更新），
         * 不再只在整数百分比变化时上报，配合 UI 线性补间实现丝滑进度条。
         */
        const val PROGRESS_TICK_MILLIS: Long = 32L

        /** 路径最后一段。 */
        fun nameOf(path: String): String = RemotePaths.nameOf(path)

        /**
         * [path] 相对 [root] 的部分（`""` = 就是 root 自己）。
         *
         * 用字符串前缀而不是 `Path.relativize`：传输路径来自两条不同通道，
         * 一个是本地绝对路径、一个是远程路径，语义统一用纯字符串处理。
         */
        /**
         * [path] 相对 [root] 的部分（`""` = 就是 root 自己）。
         *
         * ## ⚠️ 必须先做**别名等价**归一，否则路径会被重复拼接（P0，0.1.24）
         *
         * `RemotePaths.normalize` 刻意**不**做 `/sdcard` 别名映射（远端 `/sdcard`
         * 是服务器真实目录名）。但**本地的 `sourcePath` 可能是别名写法**，
         * 而端点 `stat` 回来的 `TransferNode.path` 是**物理路径**：
         *
         * ```
         * root = /sdcard/rep/parent            （用户从 /sdcard 面板进来的写法）
         * path = /storage/emulated/0/rep/parent/a.txt   （端点 stat 的返回）
         * ⇒ removePrefix("/sdcard/rep/parent/") 匹配不上
         * ⇒ relative 退化成整条物理路径
         * ⇒ 目标变成  …/elsewhere/parent/storage/emulated/0/rep/parent/a.txt
         * ```
         *
         * 实机后果：**复制/移动出来的是一棵路径被重复拼进去的怪树**，
         * 而 `report` 仍然报"成功"（因为它确实写了文件）—— 典型"没错但错了"。
         *
         * 修法：在比较前缀之前，把两边都过一遍**别名等价**归一
         * （[Paths.normalize]，它会把 `/sdcard` 映射到 `/storage/emulated/0`）。
         * 对远程路径这一步是无害的：远程的 `/sdcard` 不含 `/storage/emulated/0`
         * 前缀，`Paths.normalize` 只在**整段相等或前缀匹配**时才映射。
         */
        fun relativeOf(path: String, root: String): String {
            // 先按"别名等价"归一（本地 /sdcard ⇒ /storage/emulated/0；远程无影响）
            val p = RemotePaths.normalize(Paths.normalize(path))
            val r = RemotePaths.normalize(Paths.normalize(root))
            if (p == r) return ""
            if (r == "/") return p.removePrefix("/")
            val prefix = if (r.endsWith("/")) r else "$r/"
            if (p.startsWith(prefix)) return p.removePrefix(prefix)
            // 前缀匹配不上时**不能**退回整条路径（那会拼出重复树）。
            // 保守做法：用路径最后一段当相对名 —— 结构会平铺但**路径不会错到别处**。
            return RemotePaths.nameOf(p)
        }
    }
}

/**
 * 把 [InputStream] 以固定块大小搬到 [OutputStream]，每块前检查取消。
 *
 * 单独抽出来的理由：它是"不整文件读进内存"这条约束的**唯一**落点，
 * 抽成纯函数后可以被单测用两个 `ByteArrayOutputStream` 直接钉住
 * （包括"块大小远小于输入"与"中途取消"两件事）。
 *
 * ## 为什么 [onChunk] **没有默认值**（`= {}` 是被刻意去掉的）
 *
 * 本工程的 `DefaultCallbackGuardTest` 拦下了它，理由完全成立：一个
 * **空的进度回调**意味着「进度条永远不动，而没人报错」—— 那是用户说的
 * 「一直转圈」的另一种形态。因此三个参数全部必填，让编译器强制每个调用点
 * 明确表态：要么接进度，要么显式写 `onChunk = { _ -> }` 说明"我这里故意不要"。
 *
 * 传入 `FileTransfer.DEFAULT_CHUNK_SIZE` 是绝大多数调用点该做的事。
 *
 * @return 实际搬运的字节数。
 */
suspend fun pumpStream(
    input: InputStream,
    output: OutputStream,
    chunkSize: Int,
    onChunk: (Long) -> Unit,
): Long {
    require(chunkSize > 0) { "chunkSize 必须为正" }
    val buffer = ByteArray(chunkSize)
    var total = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read < 0) break
        if (read == 0) throw java.io.IOException("文件流未返回有效数据")
        output.write(buffer, 0, read)
        total += read
        onChunk(total)
    }
    output.flush()
    return total
}
