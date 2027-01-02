package com.cufiles.data

import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.FileTransfer
import com.cufiles.core.PathSafety
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferIntent
import com.cufiles.core.TransferPhase
import com.cufiles.core.TransferProgress
import com.cufiles.core.TransferReport
import com.cufiles.core.Volumes
import com.cufiles.data.remote.RemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers

/**
 * 文件操作的**调用层**：把 t2 的数据层能力接到 UI 动作上（0.1.24 t5）。
 *
 * ## 它为什么存在（而不是让 UI 直接调 `FileTransfer`）
 *
 * UI 关心的是「我长按了哪一条、用户点了哪个动作」，数据层关心的是
 * 「字节怎么搬、什么时候能删源」。两者之间有一段**只有 UI 知道的信息**：
 *
 * 1. **源是哪一栏、目标栏此刻在哪**（§3.2 的发起时刻快照）；
 * 2. **两端是不是同一个端点**（决定能不能原地 rename）；
 * 3. **两端是不是同一条网络存储**（决定能不能用协议内 move）；
 * 4. **操作结束后该刷哪一栏**（只刷受影响的，不重置另一栏的浏览位置）。
 *
 * 这四件事在这里一次算清，`FileTransfer` 因此保持纯粹（它只认端点与路径）。
 *
 * ## 三条硬约束的落点
 *
 * | 约束（用户原话） | 落点 |
 * |---|---|
 * | 目标 = **点击动作那一刻**另一栏的目录 | [snapshotIntent] 在**动作被点击时**调用，之后 [TransferIntent] 不可变 |
 * | 同名默认跳过、不覆盖、不删源 | t2 的 `TransferReport.safeToDeleteSource` |
 * | 网络配置项不是远端文件夹 | [isRemoteFolderEntry] —— 见那里的说明 |
 *
 * ## 线程
 *
 * 传输本身在 IO 上进行（`TransferEndpoint` 各自 `withContext`），本类**不**
 * 切换调度器去包整次操作 —— 否则进度回调会跑在错误的线程上。
 * 进度与结果的观察点由调用方（UI）决定。
 */
class FileOperationsLauncher(
    private val repository: FileRepository,
    /** 本地端点的工厂（注入是为了单测能用内存端点替换掉整个文件系统）。 */
    private val localEndpoint: () -> TransferEndpoint = { LocalTransferEndpoint() },
    /**
     * 解析某个位置属于哪条**网络存储配置**（`null` = 本地）。
     *
     * 远端传输端点的建立需要它：`RemotePath` 里没有配置 id（见
     * `RemoteFileRepository` 的类注释），所以要由调用方告诉数据层"这条路径归谁"。
     *
     * ## ⚠️ 为什么**没有默认值**（0.1.24，默认值陷阱第五例）
     *
     * 它曾经默认 `{ null }`，而 `null` 的含义是"这条远端位置拿不到端点"。于是：
     * ```
     * 生产唯一构造点漏传 ⇒ 所有远端复制/移动都走"端点拿不到"分支
     *   ⇒ 用户看到「无法为某位置建立传输端点」
     * ```
     * 而**漏传不会编译报错**。这与相邻的 `mountTypes = { null }`（P0 数据丢失）是**同一形状**：
     * **默认值是"某个合法值"，于是"忘了传"和"故意传 null"无法区分。**
     *
     * ⇒ 改成必填后，**每个构造点必须显式表态**：
     * - 生产：传真实工厂；
     * - 测试：显式写 `{ null }` 或一个假工厂（表意"本测试不涉及远端"）。
     *
     * 代价是"中间会红一段"（生产点要等远端工厂落地），换来的是**结构上不可能再漏传**。
     */
    private val remoteEndpointOf: (FileLocation) -> TransferEndpoint?,
    /**
     * 挂载表提供者（决定本地两端是否同卷）。
     *
     * ## ⚠️ 缺省值**必须是真的去读挂载表**，不能是 `{ null }`（P0，0.1.24）
     *
     * 缺省曾经是 `{ null }`，而 `null` 在 [Volumes.sameVolume] 里表示"判不出来"，
     * 于是 `sameEndpoint` 对**本地→本地**恒为 `false` —— 而它正是
     * `FileTransfer` 里"防自身 / 自身子目录"判据的**开关**：
     *
     * ```kotlin
     * if (sameEndpoint) { … safetyCheck(…) … }   // ← sameEndpoint 恒 false ⇒ 整段被跳过
     * ```
     *
     * 实测后果（隔离目录复现两次）：把 `parent/` 移动进 `parent/sub/`
     * **没有被拦截**，`deleteTree` 删掉源后，**4 个条目（含 2 个文件）不可恢复地消失**，
     * 零提示、零 logcat 报错。
     *
     * ## 为什么不是"把 null 当成同卷"
     *
     * 那是另一个正确方向（保守 = 同卷），但**它只是让"判不出来"不出错**，
     * 而这里的缺省**根本不该是"判不出来"** —— 生产环境完全读得到
     * `/proc/self/mountinfo`（[StoragePaths.mountTypes] 就是读它）。
     *
     * **默认值的语义应当是"我要按真实环境判断"，而不是"我放弃判断"。**
     * 这与 `canAccess() = true` 那个遗留默认值是同一族问题：
     * **一个"看起来能工作"的默认值，把一整条安全判据静默关掉了。**
     */
    private val mountTypes: () -> Map<String, String>? = { StoragePaths.mountTypes() },
) {

    /**
     * **发起时刻快照**：把这个动作此刻的源/目标固化成一份不可变的 [TransferIntent]。
     *
     * ## 为什么必须是一个"现在就调用"的方法，而不是让 UI 传两个路径
     *
     * 用户原话：*「执行中切换焦点或目录不能改变既定目标」*。
     *
     * 如果 UI 写成 `launch { launcher.move(state.left.current, state.right.current) }`，
     * 那两个 `state.*.current` 会在**协程实际开始时**才求值 —— 而 `launch` 默认
     * 不保证立刻执行。用户在 30 GB 的复制期间去右栏点进另一个目录，
     * 目标就在中途变了，而**已经写下去的文件无法撤回**。
     *
     * 所以这个函数的**参数是值不是 lambda**，且必须在点击回调里**同步**调用。
     * 返回的对象之后不再引用任何 UI 状态。
     *
     * @param sourcePane 长按那一栏。
     * @param sourcePath 被长按条目所在目录（不是条目本身 —— 条目名由 [entryName] 给）。
     * @param entryName 被长按条目的名字。
     * @param targetPane 另一栏。
     * @param targetDir **此刻**另一栏正在浏览的目录。
     * @param move `true` = 移动，`false` = 复制。
     * @param sourceIsSymlink / sourceLinkBroken 来自 `FileEntry`（t2 加的字段）。
     */
    fun snapshotIntent(
        sourcePane: PaneSideRef,
        sourcePath: String,
        entryName: String,
        targetPane: PaneSideRef,
        targetDir: String,
        move: Boolean,
        sourceIsSymlink: Boolean = false,
        sourceLinkBroken: Boolean = false,
        sourceLocation: FileLocation? = null,
        targetLocation: FileLocation? = null,
    ): TransferIntent {
        val sameEndpoint = if (sourceLocation != null && targetLocation != null) {
            sameEndpointFor(sourceLocation, targetLocation)
        } else {
            false
        }
        return TransferIntent(
            sourcePane = sourcePane.core(),
            sourcePath = com.cufiles.core.RemotePaths.join(sourcePath, entryName),
            targetPane = targetPane.core(),
            targetDir = targetDir,
            move = move,
            targetName = entryName,
            sourceIsSymlink = sourceIsSymlink,
            sourceLinkBroken = sourceLinkBroken,
            sameEndpoint = sameEndpoint,
            sameStore = sameStoreFor(sourceLocation, targetLocation),
            // ⚠️ **必须传下去**：`execute` 靠它区分"远端 / 本地"。
            // 曾经在这里丢弃 ⇒ 远端复制被当成本地复制（0.1.24 P0）。
            sourceLocation = sourceLocation,
            targetLocation = targetLocation,
        )
    }

    /**
     * 执行一份已快照的意图。
     *
     * **它只读 [intent]，不再向 UI 询问任何"现在在哪"** —— 这就是"执行中切换焦点
     * 或目录不能改变既定目标"从"约定"变成"结构"的地方。
     *
     * ## 复制与移动只差一次调用，不共享分支
     *
     * `copy()` 与 `move()` 是 `FileTransfer` 的两个方法而不是一个带
     * `move: Boolean` 的方法 —— 因为它们的**删源语义**完全不同，共享一个布尔
     * 参数会让"这块代码删不删源"在阅读时依赖调用点上下文。这里按
     * `intent.move` 分派，两个分支各自只有一次调用，**不存在**
     * "复制不小心走了 move"的可能。
     *
     * ## 为什么 [onProgress] **没有默认值**（`= {}` 是被刻意去掉的）
     *
     * 本工程的 `DefaultCallbackGuardTest` 拦下了它，理由成立：一个空进度回调
     * 意味着「复制在跑、进度永远不动、而没人报错」—— 那正是用户说的
     * 「一直转圈」的另一种形态，也正是本任务要消灭的观感。
     * 删掉默认值后，每个调用点必须明确表态：接进度，或显式写 `onProgress = { _ -> }`
     * 说明"我这里故意不要"。
     *
     * @return 结果；失败/跳过/取消都在 [TransferReport] 里，**不抛**。
     */
    suspend fun execute(
        intent: TransferIntent,
        onProgress: (TransferProgress) -> Unit,
    ): OperationOutcome {
        // ⚠️ **优先用意图里带的身份**，只有在老调用方没传时才回退到"按路径猜成本地"。
        //
        // 回退本身是**有损的**：它把 `/share/x.txt` 当成本地路径。
        // 保留它只为兼容既有测试构造点；生产路径（`FileContextMenuHost.startTransfer`）
        // 必然显式传 location。
        val sourceLocation = intent.sourceLocation ?: locationOf(intent.sourcePath)
        val targetDirLocation = intent.targetLocation ?: locationOf(intent.targetDir)

        // ── ① 能力预检（用户要"说明原因"，所以拒绝必须带原因）─────────────
        //
        // 源侧：复制只需可读，移动还要可写（移动 = 复制 + 删源）。
        // 目标侧：两者都要可写。
        val sourceAction = if (intent.move) FileAction.MOVE else FileAction.COPY
        repository.capabilityOf(sourceLocation, sourceAction).denyOrNull()?.let {
            return OperationOutcome.Refused(it)
        }
        repository.capabilityOf(targetDirLocation, FileAction.WRITE_STREAM).denyOrNull()?.let {
            return OperationOutcome.Refused(it)
        }

        val sourceEndpoint = endpointFor(sourceLocation)
            ?: return OperationOutcome.Refused(missingEndpoint(sourceLocation, asSource = true))
        val targetEndpoint = endpointFor(targetDirLocation)
            ?: return OperationOutcome.Refused(missingEndpoint(targetDirLocation, asSource = false))

        val transfer = FileTransfer(safety = PathSafety(), onProgress = onProgress)
        val localMove = intent.move && intent.sameEndpoint && intent.sameStore
        suspend fun run(reader: TransferEndpoint) = if (intent.move) {
            transfer.move(
                source = reader,
                sourcePath = intent.sourcePath,
                target = targetEndpoint,
                targetDir = intent.targetDir,
                targetName = intent.targetName,
                // 只有**同端点且同存储**才允许原地 rename；否则一律 copy+verify+delete。
                inPlaceAllowed = localMove,
                sourceIsSymlink = intent.sourceIsSymlink,
                sourceLinkBroken = intent.sourceLinkBroken,
                sameEndpoint = intent.sameEndpoint && intent.sameStore,
            )
        } else {
            // 复制：`copy()` **没有删源这条路**，所以"复制却把源删了"在结构上不可能。
            transfer.copy(
                source = reader,
                sourcePath = intent.sourcePath,
                target = targetEndpoint,
                targetDir = intent.targetDir,
                targetName = intent.targetName,
                sourceIsSymlink = intent.sourceIsSymlink,
                sourceLinkBroken = intent.sourceLinkBroken,
                sameEndpoint = intent.sameEndpoint && intent.sameStore,
            )
        }
        val report = if (!localMove && sourceEndpoint is com.cufiles.data.remote.RemoteTransferEndpoint && targetEndpoint.isRemote) {
            try {
                sourceEndpoint.withTransferReader { run(it) }
            } catch (error: com.cufiles.data.remote.RemoteError) {
                return OperationOutcome.Refused(Capability.deny(CapabilityDenial.CHANNEL_NOT_READY, error.userMessage))
            }
        } else run(sourceEndpoint)
        return OperationOutcome.Done(report)
    }

    // ------------------------------------------------------------------
    // 单条目动作（重命名 / 删除）：走仓库接口，不涉及跨栏
    // ------------------------------------------------------------------

    /** 删除一个条目（**破坏性**，调用方必须先确认）。 */
    suspend fun delete(location: FileLocation, includeContents: Boolean = false): FileResult<Unit> {
        val capability = repository.capabilityOf(location, FileAction.DELETE)
        if (!capability.allowed) return FileResult.fail(capability.toOperationError())
        return if (includeContents && location !is FileLocation.SafUri) {
            repository.deleteConfirmedDirectory(location)
        } else {
            repository.delete(location)
        }
    }

    /** 重命名一个条目。 */
    suspend fun rename(location: FileLocation, newName: String): FileResult<FileEntry> {
        val capability = repository.capabilityOf(location, FileAction.RENAME)
        if (!capability.allowed) return FileResult.fail(capability.toOperationError())
        return repository.rename(location, newName)
    }

    /** 在当前目录新建。 */
    suspend fun create(parent: FileLocation, name: String, directory: Boolean): FileResult<FileEntry> {
        val capability = repository.capabilityOf(parent, FileAction.CREATE)
        if (!capability.allowed) return FileResult.fail(capability.toOperationError())
        return repository.create(parent, name, directory)
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /**
     * 「拿不到端点」时的**面向用户**的拒绝原因（0.1.24）。
     *
     * ## 为什么不能沿用「无法为某位置建立传输端点」
     *
     * 那是**实现术语** —— 用户看到"建立传输端点"只会困惑（他不知道端点是什么）。
     * 用户原话是「不能执行的动作**说明原因**」，所以文案必须说清**为什么现在做不了**。
     *
     * ## 两种情形要分开说
     *
     * | 情形 | 文案 |
     * |---|---|
     * | 位置是 `RemotePath`（网络存储） | 「该位置的远端写入能力尚未接入」 |
     * | 其它（本地/SAF 却建不出端点） | 「无法读取该位置（不支持的文件位置类型）」 |
     *
     * ## ⚠️ 这是**过渡文案**，不是永久文案
     *
     * 远端 `TransferEndpoint` 工厂落地后，`RemotePath` 这一支应当**不再走到这里**。
     * ⇒ 届时请把第一条文案删掉（或改成"内部错误"），因为**它一旦常驻，
     * 就会掩盖"工厂又坏了"** —— 而那正是"默认值陷阱"的同族：
     * **一句永远正确的解释，会让真实故障看起来像已知限制。**
     */
    private fun missingEndpoint(location: FileLocation, asSource: Boolean): Capability =
        if (location is FileLocation.RemotePath) {
            Capability.deny(
                CapabilityDenial.LOCATION_TYPE,
                "网络存储已断开，请重新连接",
            )
        } else {
            Capability.deny(
                CapabilityDenial.LOCATION_TYPE,
                "无法" + (if (asSource) "读取" else "写入") + "该位置（不支持的文件位置类型）",
            )
        }

    private fun endpointFor(location: FileLocation): TransferEndpoint? {
        // 0.1.81：压缩包内条目走只读归档端点（解压流作为复制源）；真实本地/远端保持原路径。
        if (com.cufiles.core.ArchivePaths.isArchiveLocation(location)) return ArchiveTransferEndpoint()
        return when (location) {
            is FileLocation.RemotePath -> remoteEndpointOf(location)
            is FileLocation.SafUri -> (repository as? TreeRepository)?.let { TreeEndpoint(it.trees, location) }
            else -> localEndpoint()
        }
    }

    private fun locationOf(path: String): FileLocation = FileLocation.LocalPath.of(path)

    /**
     * 两个位置是否**同一个端点**（同一卷 / 同一条网络存储）。
     *
     * 判不出来 ⇒ `false`（按跨端点处理 = 复制 + 校验 + 删源，安全方向）。
     */
    private fun sameEndpointFor(a: FileLocation, b: FileLocation): Boolean = when {
        a is FileLocation.RemotePath && b is FileLocation.RemotePath -> a.configId != null && a.configId == b.configId
        a is FileLocation.RemotePath || b is FileLocation.RemotePath -> false
        else -> {
            val pa = repository.localPathOf(a)
            val pb = repository.localPathOf(b)
            if (pa != null && pb != null) Volumes.sameVolume(pa, pb, mountTypes()) else false
        }
    }

    /**
     * 两个位置是否同一条网络存储。
     *
     * 本地对本地恒 `true`（同一台设备）；跨本地/远端恒 `false`。
     * 远端对远端：当前路由模型里一个 `RemotePath` 只归属**当前激活**的那条存储
     * （见 `RemoteRouterRepository` 的类注释），因此两栏的远端位置在路由层看来
     * 是**同一条**存储 —— 这里返回 `true`，但真正的跨配置判定只有等
     * 多路复用落地后才可能出现。
     */
    private fun sameStoreFor(a: FileLocation?, b: FileLocation?): Boolean = when {
        a == null || b == null -> false
        a is FileLocation.RemotePath && b is FileLocation.RemotePath -> a.configId != null && a.configId == b.configId
        a is FileLocation.RemotePath || b is FileLocation.RemotePath -> false
        else -> true
    }
}

/** 双栏的一栏（`data` 层不需要依赖 `ui` 的 `Slot`）。 */
enum class PaneSideRef {
    LEFT,
    RIGHT,
    ;

    /** 另一栏。 */
    val opposite: PaneSideRef get() = if (this == LEFT) RIGHT else LEFT

    /** 面向用户的名字（菜单文案用：`复制到右栏`）。 */
    val label: String get() = if (this == LEFT) "左栏" else "右栏"

    /**
     * 映射到 t2 的 `PaneSide`（`core/FileOperations.kt`）。
     *
     * 单独一次映射而不是复用 `Slot`：`data/` 不该 import `ui/`，
     * 而 `core/` 已经有了 `PaneSide`。两个枚举各在不同层，边界清晰。
     */
    fun core(): com.cufiles.core.PaneSide = when (this) {
        LEFT -> com.cufiles.core.PaneSide.LEFT
        RIGHT -> com.cufiles.core.PaneSide.RIGHT
    }
}

/**
 * 允许时返回 `null`，拒绝时返回 `this`。
 *
 * 让调用点写成 `capability.denyOrNull()?.let { return Refused(it) }` ——
 * 比 `if (!cap.allowed) return Refused(cap)` 少一层嵌套，而**语义完全一样**：
 * 拒绝必须被处理，不能被忽略。刻意**不**提供 `allowedOr...` 之类的反向助手，
 * 因为"默认放行"正是本轮要消灭的那个方向。
 */
fun Capability.denyOrNull(): Capability? = if (allowed) null else this

/** 一次操作的结果（**永远不抛**，全部体现在这里）。 */
sealed interface OperationOutcome {

    /** 做完了；跳过/失败/取消都在 [report] 里。 */
    data class Done(val report: TransferReport) : OperationOutcome

    /** 没有开始做，原因是 [capability]（**必须展示给用户**）。 */
    data class Refused(val capability: Capability) : OperationOutcome

    /** 面向用户的一句话。 */
    fun userMessage(): String = when (this) {
        is Done -> report.summary()
        is Refused -> capability.userReason()
    }

    /** 是否需要给用户一条提示（拒绝一定有；完成时只有异常情况才提示）。 */
    fun needsAttention(): Boolean = when (this) {
        is Refused -> true
        is Done -> !report.isClean
    }
}

/**
 * `Capability` 的拒绝原因 → `FileOperationError`，供既有 UI 的 Snackbar 直接显示。
 *
 * ## 为什么要做这个翻译，而不是让 UI 认识 `Capability`
 *
 * `FileOperationError.userMessage()` 是界面**唯一**已经在用的错误通道
 * （Snackbar、错误行、锁图标都认它）。新造一条并行的"能力错误通道"会让
 * 每个错误展示点都要写两个 `when`，而漏写一处就是"点了没反应"。
 *
 * 因此这里把它折进既有类型，**文案原样保留** —— 用户看到的仍然是我们
 * 在能力模型里精心写的那个原因（"这条网络存储处于只读模式…"）。
 */
fun Capability.toOperationError(): FileOperationError = when (denial) {
    CapabilityDenial.PERMISSION_DENIED -> FileOperationError.PermissionDenied
    CapabilityDenial.CHANNEL_NOT_READY -> FileOperationError.ChannelConnecting
    CapabilityDenial.NOT_IMPLEMENTED,
    CapabilityDenial.PROTOCOL_UNSUPPORTED,
    -> FileOperationError.Unsupported
    // 其余原因（只读 / 虚拟根 / 自身 / 链接 / 跨存储）在既有词汇表里没有对应项，
    // 但它们**必须带上文案**，所以统一用 `IoFailure` 承载（它是唯一能携带任意
    // 原因的既有类型），并把 message 写成完整的一句话。
    else -> FileOperationError.IoFailure(CapabilityRefusal(userReason()))
}

/**
 * 承载能力拒绝文案的异常（`IoFailure.userMessage()` 会拼 `cause.message`）。
 *
 * `message` 刻意就是**完整的一句话**，因为它会被原样显示给用户 ——
 * 与 `RemoteCause` / `HybridFailure` 完全同一手法。
 */
class CapabilityRefusal(reason: String) : Exception(reason) {
    override fun toString(): String = message.orEmpty()
}

/**
 * **网络配置项不是远端文件夹**（用户硬要求，t5 第 ⑥ 条）。
 *
 * ## 这条判据在防什么
 *
 * 侧栏里的「网络存储」行、以及「后台连接」里的条目，代表的是**一条配置**，
 * 不是服务器上的某个目录。用户在那一行上长按/右滑，得到的是
 * 「编辑 / 断开 / 移除配置」—— **绝不能**被当成"远端目录里的条目"，
 * 否则一次「移除配置」可能被路由成一次**远端的文件删除**。
 *
 * ## 判据：位置层级，不是名字
 *
 * - 远端目录里的条目 ⇒ 它的 `path` **在**远端根**之下**（或等于根，见下）；
 * - 侧栏的配置行 ⇒ 它根本没有 `FileLocation`（没有位置），因此**进不来**这条路径。
 *
 * 换句话说：能进到文件操作这条路径的，**必须已经是一个有位置的条目**。
 * 这个对象存在的意义是把"配置 vs 条目"的判定**写成代码**而不是靠调用方自觉。
 *
 * @param location 被操作的位置。
 * @param remoteRoot 当前激活网络存储的根（`null` = 不是远端）。
 * @return 是否是"远端目录里的一个条目"（= 可以按文件操作处理）。
 */
fun isRemoteFolderEntry(location: FileLocation, remoteRoot: String?): Boolean {
    if (location !is FileLocation.RemotePath) return false
    if (remoteRoot == null) return false
    val root = RemoteConfig.normalizeRemote(remoteRoot)
    val path = RemoteConfig.normalizeRemote(location.path)
    // 根本身也允许被"看到"（列目录 / 作为复制源），但它**不是**可删改的条目 ——
    // 那一条由 `RemoteRouterRepository.capabilityOf` 的 VIRTUAL_ROOT 分支回答。
    if (path == root) return true
    return path.startsWith(if (root == "/") "/" else "$root/")
}
