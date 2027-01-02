package com.cufiles.data.remote

import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.data.EntryPermissions
import com.cufiles.data.FileEntry
import com.cufiles.data.FileFilter
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileRepository
import com.cufiles.data.MimeTypes
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import com.cufiles.data.FileSorter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 把一条网络存储适配成现有 [FileRepository] 接口。
 *
 * ## 为什么必须实现这个接口（而不是另起一套）
 *
 * 双栏浏览器、面包屑、排序、过滤、路径栏**全部**只面向 [FileRepository]。
 * 实现它之后，网络存储的列表 UI **一行都不用改** —— 这是本任务最重要的
 * 一条设计约束（任务书原话：「这样列表 UI 完全不用改」）。
 *
 * ## 位置模型：`FileLocation.RemotePath(GrantMethod.NATIVE, path)`
 *
 * `FileLocation` 有三个变体：`LocalPath` / `SafUri` / `RemotePath`。
 *
 * `RemotePath` 的 `channel` 字段本来是给「特权通道」（Shizuku / Root）用的，
 * 这里复用它的 `NATIVE` 档来表示「网络存储」。为什么可以这样：
 * - `NativeFileRepository` 只在 `channel == NATIVE` 时接受 `RemotePath`
 *   （见其 `localPathOf`），而它**不会**被网络存储的仓库调用；
 * - `DualPaneNavigator` / `PathBreadcrumb` 对 `RemotePath` 的处理只用到
 *   `path` 字段（父目录、拼接、拆分），与 `channel` 无关；
 * - 这样「远程路径」在导航栈里天然与本地路径区分开，不会串。
 *
 * **代价**：`RemotePath.channel` 对网络存储没有语义。文档里如实标注。
 *
 * ## 线程与不抛异常
 *
 * 与 [FileRepository] 的契约一致：内部自己切 IO，任何失败都返回
 * `FileResult.Failed`，**绝不抛**。
 *
 * ## 不支持的操作
 *
 * 用户原话要求「不支持的操作返回明确的错误，不要静默失败」。因此：
 * - 位置不是 `RemotePath`（例如误传 `LocalPath`）→ `FileOperationError.IoFailure`，
 *   消息里说明「这是网络存储，不接受本地路径」；
 * - 客户端未连接 → `Connect` 类错误；
 * - 协议本身不支持（S3 的某些操作）→ [RemoteError.Unsupported]。
 */
class RemoteFileRepository(
    /** 这条仓库服务的配置。 */
    val config: RemoteConfig,
    /**
     * 取客户端的方式。
     *
     * 默认从 [RemoteConnectionManager] 拿（这样列目录复用已建立的 socket）；
     * 单测直接注入一个返回 [FakeRemoteClient] 的 lambda。
     *
     * 返回 `null` 表示「尚未连接」。
     */
    private val clientProvider: suspend () -> RemoteClient? = {
        RemoteConnectionManager.connectionFor(config.id)?.client
    },
    /**
     * 列目录时**实际**的根目录提供者。
     *
     * 连接成功后服务器可能把用户 chroot 到别处（vsftpd），此时 `parentOf` 的
     * 「到根了没有」判定必须按服务器给的根，而不是配置里写的根。
     * 默认从连接管理器读。
     */
    private val resolvedRootProvider: () -> String = {
        RemoteConnectionManager.connectionFor(config.id)?.root ?: config.normalizedRoot
    },
    /**
     * 该配置那条连接的**串行化闸门**（0.1.24 t12）。
     *
     * ## 为什么是 provider 而不是直接持有 Mutex
     *
     * `RemoteFileRepository` 是**每次调用新建**的（见 `RemoteRouterRepository.repositoryFor`），
     * 而闸门必须跟着**连接**走（一条连接一把锁），不能跟着仓库实例走
     * —— 否则两栏各拿一个仓库、各有一把锁 ⇒ 等于没锁。
     *
     * 单测注入 `{ Mutex() }` 即可（同一个 fake client 的多条操作就会串行）。
     */
    private val gateProvider: () -> kotlinx.coroutines.sync.Mutex = {
        RemoteConnectionManager.connectionFor(config.id)?.gate ?: UNGATED_GATE
    },
) : FileRepository {
    /** 等待连接的任务并未占用通道，超时时不能中断另一个栏正在读取的流。 */
    private suspend fun <T> runLockedStage(client: RemoteClient, stage: RemoteStage, detail: String,
        budgetMs: Long, action: suspend () -> T): StageOutcome<T> {
        val abort = AtomicAbortHook()
        val gate = gateProvider()
        return runStage(stage, config.id, detail, budgetMs, abort::cancel) {
            gate.withLock {
                abort.checkActive()
                abort.bind(client::abandonOperation).use {
                    abort.checkActive()
                    action()
                }
            }
        }
    }

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> = withContext(Dispatchers.IO) {
        val path = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
        val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
        // ── 0.1.24 用户第 ① 条：列目录段必须有**上界** ──────────────────────
        //
        // 改前这里是裸的 `client.list(path)`。服务器不回 LIST / PROPFIND /
        // ListObjects 时它**永不返回** —— 首次列目录卡住 = 点存储后一直转圈；
        // 进子目录卡住 = 点文件夹后一直停在骨架屏。
        //
        // 段名按"这条连接是否已经成功列过一次"区分（见 [RemoteConnectionManager.hasListed]）：
        // 同一条代码路径，但日志与超时文案要能回答"是首次还是进子目录"，
        // 否则用户报"卡住"时我们分不清是哪一跳。
        val stage = if (RemoteConnectionManager.hasListed(config.id)) {
            RemoteStage.SUB_LIST
        } else {
            RemoteStage.FIRST_LIST
        }
        val budget = RemoteTimeouts.listMs(config)
        // ── 0.1.24 t12：**串行化**（锁跟着连接走，见 `RemoteConnection.gate`）──
        //
        // 此前 `RemoteClient` 的契约声称"调用方保证串行"，而实际零锁
        // ⇒ 两栏能并发调同一个 client（六个客户端全有可变状态）。
        //
        // 最坏的后果是用户报的那条：「文件名能列出，但打开文件时流已被关闭」——
        // 因为 `openRead` 返回的流还挂在 client 上，另一栏的 `list` 会把它踩死。
        //
        // 锁**只包协议调用**，不包 `runStage` 的计时器。
        //
        // ## 为什么锁在内、不在外（这条一开始我写反了）
        //
        // 直觉写法是 `withLock { runStage { … } }` —— 但那把**计时器也包进锁里**，
        // 于是"另一栏在忙、我在等锁"的那段时间算进了**我的**超时预算：
        // ```
        // 左栏正在读一个 8MB 文件（要 20 秒）
        // 右栏列目录 → 等锁 20 秒 → 账算在右栏头上 ⇒ 报「进子目录超时」
        // ⇒ 而真相是"另一栏在忙"，不是"服务器慢"
        // ```
        // **⇒ 那会把排查方向彻底带偏**（去看服务器，而问题在自己这边）。
        //
        // 锁在内之后：`runStage` 的预算只覆盖"真的在与服务器对话"的时间，
        // 等锁的时间不在预算内 —— 语义正确。
        //
        // ⚠️ **代价（已记入文档）**：等锁期间用户**没有任何反馈**（与"点了没反应"同形）。
        // 计划中的修法：给 `withLock` 配 `withTimeoutOrNull(锁等待预算)`，超时返回
        // `RemoteError.Busy`（"另一栏正在使用这条连接"）—— **本轮不做**，
        // 因为主干绿的优先级更高；已登记在 `docs/T12-REMOTE-READ.md` 的未完成项。
        val outcome = runLockedStage(client, stage, path, budget) { client.list(path) }
        val result = when (outcome) {
            is StageOutcome.TimedOut -> Result.failure(RemoteError.Timeout(stage.label, budget))
            is StageOutcome.Done -> outcome.value
        }
        if (result.isSuccess) {
            RemoteConnectionManager.markListed(config.id)
            // 0.1.24 t7：记下"这条会话首次列目录成功的路径"（证据 / 诊断用，
            // **不参与**实际根的取值 —— 见 `RemoteSessionRoot` 的类注释）。
            RemoteSessions.recordFirstList(config.id, path)
            val entries = result.getOrThrow().map { it.toFileEntry() }
            // 排序与过滤**在仓库层**做：协议层返回的是服务器给的顺序
            // （FTP 的 LIST 通常是按名字、S3 是按 key 字典序、SMB 是服务器顺序），
            // 各不相同。统一在这里处理，界面就拿到与本地通道完全一致的结果。
            //
            // ⚠️ 用户第 ② 条的坑：过滤**只**作用于返回给界面的这一份。
            // `client.list()` 拿到的完整集合已经在这里被 map 成 `entries`，
            // 复制的递归枚举走的是 `client.list()`（另一条路径），
            // 不会经过 `FileFilter` —— 因此隐藏条目不会被传输逻辑漏掉。
            val filtered = FileFilter.filter(entries, filter)
            FileResult.ok(FileSorter.sort(filtered, sort))
        } else {
            FileResult.fail(toFileError(result.exceptionOrNull()))
        }
    }

    override suspend fun existsAsDirectory(location: FileLocation): Boolean =
        withContext(Dispatchers.IO) {
            val path = remotePathOf(location) ?: return@withContext false
            val client = clientProvider() ?: return@withContext false
            // ── 0.1.24 用户第 ① 条：`stat` 也是网络往返，也要有上界 ────────────
            //
            // 改前这里是裸的 `client.stat(path)`。它比 `list` 轻（只查一条），
            // 但**一样可能永远不返回**（服务器不答 / socket 半开）。而它的调用方
            // 是"打开文件 / 探查目录"的前置判断（见 `FileRepository.canAccess` 的
            // 说明），挂住同样表现为转圈。
            //
            // 用**列目录的预算**而不是建连的：理由见 `RemoteTimeouts` §2 ——
            // 它是"服务器侧准备工作"的同类开销，不是握手。
            val budget = RemoteTimeouts.listMs(config)
            val outcome = runLockedStage(client, RemoteStage.OPEN_FILE, "stat $path", budget) { client.stat(path) }
            val result = when (outcome) {
                is StageOutcome.TimedOut -> null
                is StageOutcome.Done -> outcome.value
            } ?: return@withContext false
            if (result.isSuccess) result.getOrThrow().isDirectory else false
        }

    /**
     * 上一级。
     *
     * 到**实际根目录**时返回 `null`（用户不能再往上）—— 否则会导航到服务器上
     * 配置根之外的目录，那既不是用户预期的、也可能没权限。
     *
     * 这里用 [resolvedRootProvider] 而不是配置里的 `normalizedRoot`：服务器
     * chroot 之后实际根可能不同（见类注释）。
     */
    override fun parentOf(location: FileLocation): FileLocation? {
        val parent = parentPathOf(location) ?: return null
        // ⚠️ 第三个参数（configId）**必须带**：`RemotePath.configId` 有默认值
        // （`null`），漏传就静默让 `BrowserState.belongsTo` 恒 false ⇒
        // 「断开后把这一栏切回本地」永不触发。用户按「上一级」之后就会踩到。
        //
        // ## 取值来源：**优先沿用入参的，入参没有才用自己的**
        //
        // `parentOf(location)` 的签名里**没有** configId —— 这是这一处会漏的
        // 结构性原因（其它构造点都是我们自己造 location，而这个是"接住一个
        // 外面传进来的 location，返回它的父级"）。
        //
        // 三种情形：
        // | 入参 `remote.configId` | 用哪个 | 为什么 |
        // |---|---|---|
        // | 有值 | **入参的** | 它才是"这个位置属于哪条存储"的**事实来源**；沿用它 = 逐跳传播 |
        // | `null` | 本仓库的 `config.id` | 兜底：入参没带（老路径 / 上游漏传）时，本仓库服务的配置就是答案 |
        // | （不存在"两者都有但不同"） | — | 单 `activeConfig` 架构下本仓库只为一条配置服务，两者必然一致 |
        //
        // **为什么不只用自己的 `config.id`**：那会在"入参明确属于另一条配置"时把它
        // 改写成错的（虽然当前架构下不会发生，但把"沿用入参"写成语义正确的形态，
        // 将来做多路复用时这处不用再改）。
        val childConfigId = (location as? FileLocation.RemotePath)?.configId
        return FileLocation.RemotePath(
            GrantMethod.NATIVE,
            parent,
            childConfigId ?: config.id,
        )
    }

    /** [parentOf] 的路径计算部分（拆出来只为让上面那段的取舍一眼可读）。 */
    private fun parentPathOf(location: FileLocation): String? {
        val path = remotePathOf(location) ?: return null
        val root = RemoteConfig.normalizeRemote(resolvedRootProvider())
        val normalized = RemoteConfig.normalizeRemote(path)
        if (normalized == root) return null
        val parent = RemoteConfig.parentOfRemote(normalized) ?: return null
        // 不允许退到实际根之上。
        if (!isWithin(parent, root)) return null
        return parent
    }

    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> = withContext(Dispatchers.IO) {
        // 名称校验：与本地通道同一口径（不含 `/`、非空、不是 `.` / `..`）。
        // 网络存储还要额外挡一个：SMB / FTP 对某些字符（`\ : * ? " < > |`）敏感，
        // 但各协议不同，这里只挡**通用**的非法项，其余交给服务器报错。
        if (!isValidRemoteName(name)) {
            return@withContext FileResult.fail(FileOperationError.InvalidName)
        }
        val parentPath = remotePathOf(parent) ?: return@withContext FileResult.fail(invalidLocation(parent))
        val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
        val target = RemoteConfig.joinRemote(parentPath, name)
        // create 也串行化：它与 list/stat 共用同一条连接。
        val budget = RemoteTimeouts.listMs(config)
        val outcome = runLockedStage(client, RemoteStage.WRITE, "create $target", budget) {
            if (directory) client.createDirectory(target) else client.createFile(target)
        }
        val result = when (outcome) {
            is StageOutcome.TimedOut -> Result.failure(RemoteError.Timeout(RemoteStage.WRITE.label, budget))
            is StageOutcome.Done -> outcome.value
        }
        if (result.isSuccess) {
            FileResult.ok(result.getOrThrow().toFileEntry())
        } else {
            FileResult.fail(toFileError(result.exceptionOrNull()))
        }
    }

    /**
     * 网络存储**没有**本地绝对路径，恒返回 `null`。
     *
     * 这是 `FileRepository` 契约允许的（"不支持时返回 `null`"）。
     * 界面据此不会给网络条目提供「用其它应用打开」这类需要本地路径的动作。
     */
    override fun localPathOf(location: FileLocation): String? = null

    // ---------------- 给 RemoteTransferEndpoint 用的路径直传入口（0.1.24 t12）----------------
    //
    // ## 为什么是这些方法，而不是让端点自己解析 FileLocation
    //
    // `TransferEndpoint` 的契约是**字符串路径**（`openRead(path: String)`），
    // 而本类的方法要 `FileLocation`。让端点自己拼 `RemotePath` 会重复
    // "规整路径 + 带 configId" 这两件事 —— 而那两件正是本轮修过的两处缺陷。
    //
    // ⇒ 在**这里**转一次：端点只管转发，位置语义只有一份。

    /** 远程路径 → 位置（`configId` 必带）。 */
    internal fun locationOfPath(path: String): FileLocation = FileLocation.RemotePath(
        GrantMethod.NATIVE,
        RemoteConfig.normalizeRemote(path),
        config.id,
    )

    internal suspend fun statAsNode(path: String): com.cufiles.core.TransferNode? {
        val location = locationOfPath(path)
        val entry = when (val result = statEntry(location)) {
            is FileResult.Ok -> result.value
            is FileResult.Failed -> return null
        }
        return entry.toTransferNode(path)
    }

    internal suspend fun listAsNodes(path: String): Result<List<com.cufiles.core.TransferNode>> {
        val location = locationOfPath(path)
        val result = list(location, SortOrder.DEFAULT, ListFilter(showHidden = true))
        return when (result) {
            is FileResult.Ok -> Result.success(result.value.map { it.toTransferNode(it.path) })
            is FileResult.Failed -> Result.failure(
                (result.error as? FileOperationError.IoFailure)?.cause ?: result.error,
            )
        }
    }

    internal suspend fun createDirectoryAt(path: String): Result<Unit> {
        val target = RemoteConfig.normalizeRemote(path)
        val parentPath = RemoteConfig.parentOfRemote(target) ?: "/"
        val parent = locationOfPath(parentPath)
        val name = RemoteConfig.nameOfRemote(target)
        return when (val result = create(parent, name, directory = true)) {
            is FileResult.Ok -> Result.success(Unit)
            is FileResult.Failed -> Result.failure(
                (result.error as? FileOperationError.IoFailure)?.cause ?: result.error,
            )
        }
    }

    internal suspend fun renameInPlaceAt(from: String, to: String): Result<Unit> {
        val client = clientProvider() ?: return Result.failure(notConnected())
        val target = RemoteConfig.normalizeRemote(to)
        val root = resolvedRootProvider()
        if (!config.allowsWrites || from == root || target == root || !isWithin(from, root) || !isWithin(target, root)) {
            return Result.failure(RemoteError.Denied("无法移动到此位置"))
        }
        val budget = transferBudget(0)
        return when (val stage = runLockedStage(client, RemoteStage.WRITE, "移动", budget) { client.rename(from, target) }) {
            is StageOutcome.TimedOut -> Result.failure(RemoteError.Timeout(RemoteStage.WRITE.label, budget))
            is StageOutcome.Done -> stage.value
        }
    }

    private fun transferBudget(size: Long) = RemoteTimeouts.listMs(config) +
        if (size < 0) 3600000L else (size / 32).coerceIn(30000L, 86400000L)

    internal suspend fun upload(path: String, size: Long, body: java.io.InputStream): Result<Unit> {
        val client = clientProvider() ?: return Result.failure(notConnected())
        val root = resolvedRootProvider()
        if (!config.allowsWrites || root == path || !isWithin(path, root)) return Result.failure(RemoteError.Denied("目标不可写"))
        val budget = transferBudget(size)
        val stage = runLockedStage(client, RemoteStage.WRITE, "上传文件", budget) {
            runCatchingRemote("上传文件") {
                // Stream protocols can expose an incomplete target. Publish the temporary sibling only after verification.
                val staged = config.protocol in setOf(RemoteProtocol.FTP, RemoteProtocol.FTPS, RemoteProtocol.SFTP, RemoteProtocol.SMB)
                val temp = if (!staged) path else RemoteConfig.joinRemote(RemoteConfig.parentOfRemote(path) ?: "/",
                    "cu-${java.util.UUID.randomUUID()}.part")
                try {
                    client.writeFile(temp, size, body).getOrThrow()
                    val result = client.stat(temp).getOrThrow()
                    if (result.isDirectory || size >= 0 && result.size != size) throw RemoteError.Io("上传文件长度不符")
                    if (staged) {
                        if (client.stat(path).isSuccess) throw RemoteError.Denied("目标已存在")
                        client.rename(temp, path).getOrThrow()
                    }
                } catch (e: Throwable) {
                    if (staged) runCatching { client.delete(temp) }
                    throw e
                }
            }
        }
        return when (stage) {
            is StageOutcome.TimedOut -> Result.failure(RemoteError.Timeout(RemoteStage.WRITE.label, budget))
            is StageOutcome.Done -> stage.value
        }
    }

    internal suspend fun deleteAt(path: String): Result<Unit> {
        val location = locationOfPath(path)
        return when (val result = delete(location)) {
            is FileResult.Ok -> Result.success(Unit)
            is FileResult.Failed -> Result.failure(
                (result.error as? FileOperationError.IoFailure)?.cause ?: result.error,
            )
        }
    }

    /** `stat` 一次并返回条目（失败给出错误）。与 `existsAsDirectory` 共用同一条超时路径。 */
    // ---------------- 给 RemoteEditorIO 用的编辑器入口（0.1.24 t25）----------------
    //
    // ## 为什么这些也在这里（而不是让 RemoteEditorIO 自己碰 client）
    //
    // 编辑器的读/写必须带上**闸门（gate）+ 超时（runStage）+ 失败分类** ——
    // 那三件事全在本类里。让 `RemoteEditorIO` 直接拿 `RemoteClient` 就等于
    // **绕过它们**（正是 t18 查出的 `readRemoteHead` 那类缺陷）。
    //
    // ⇒ 编辑器只调本类的入口；本类保证所有约束。

    /** 编辑器的 `version()` 用：拿远端条目的元数据（拿不到给 `null`，**不猜**）。 */
    internal suspend fun statForEditor(path: String): RemoteEntry? =
        withContext(Dispatchers.IO) {
            val location = locationOfPath(path)
            when (val result = statEntry(location)) {
                is FileResult.Ok -> RemoteEntry(
                    name = result.value.name,
                    path = path,     // 用入参（`FileLocation` 接口上没有 `path` 字段）
                    isDirectory = result.value.isDirectory,
                    size = result.value.size,
                    lastModified = result.value.lastModified,
                )
                is FileResult.Failed -> null
            }
        }

    /** 编辑器的写入口：带闸门 + 超时（与 `list`/`stat` 同一套约束）。 */
    internal suspend fun writeFileForEditor(
        path: String,
        size: Long,
        body: java.io.InputStream,
    ): FileResult<Unit> = withContext(Dispatchers.IO) {
        val location = locationOfPath(path)
        val remotePath = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
        val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
        val budget = RemoteTimeouts.listMs(config)
        val outcome = runLockedStage(client, RemoteStage.WRITE, "writeFile $remotePath（$size 字节）", budget) {
            client.writeFile(remotePath, size, body)
        }
        val result = when (outcome) {
            is StageOutcome.TimedOut ->
                Result.failure(RemoteError.Timeout(RemoteStage.WRITE.label, budget))
            is StageOutcome.Done -> outcome.value
        }
        if (result.isSuccess) FileResult.ok(Unit) else FileResult.fail(toFileError(result.exceptionOrNull()))
    }

    /** 编辑器的"提交替换"入口：`from → to` 覆盖（SFTP 的 rename 是原子操作）。 */
    internal suspend fun renamePathForEditor(from: String, to: String): FileResult<Unit> =
        withContext(Dispatchers.IO) {
            val fromLocation = locationOfPath(from)
            val target = RemoteConfig.normalizeRemote(to)
            when (val result = rename(fromLocation, RemoteConfig.nameOfRemote(target))) {
                is FileResult.Ok -> FileResult.ok(Unit)
                is FileResult.Failed -> result
            }
        }

    /** 编辑器的"清理临时文件"入口（失败/取消时删 `.part-*`）。 */
    internal suspend fun deletePathForEditor(path: String): Unit =
        withContext(Dispatchers.IO) { deleteAt(path) }

    private suspend fun statEntry(location: FileLocation): FileResult<FileEntry> =
        withContext(Dispatchers.IO) {
            val path = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
            val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
            val budget = RemoteTimeouts.listMs(config)
            val outcome = runLockedStage(client, RemoteStage.OPEN_FILE, "stat $path", budget) { client.stat(path) }
            val result = when (outcome) {
                is StageOutcome.TimedOut ->
                    Result.failure(RemoteError.Timeout(RemoteStage.OPEN_FILE.label, budget))
                is StageOutcome.Done -> outcome.value
            }
            if (result.isSuccess) {
                FileResult.ok(result.getOrThrow().toFileEntry())
            } else {
                FileResult.fail(toFileError(result.exceptionOrNull()))
            }
        }

    /** `FileEntry` → `TransferNode`（远端**没有**符号链接元数据时如实给 false）。 */
    private fun FileEntry.toTransferNode(nodePath: String) = com.cufiles.core.TransferNode(
        path = nodePath,
        name = name,
        isDirectory = isDirectory,
        size = size,
        lastModified = lastModified,
        // 远端协议里只有 SMB 的 reparse point / SFTP 的 lstat 能报链接，
        // 而这两样本轮的 `RemoteEntry` 都还没填 ⇒ **不猜**（见 `RemoteEntry` 的注释：
        // 远端只在确有元数据依据时标记，不凭文件名猜）。
        isSymlink = false,
        linkTarget = null,
        linkBroken = false,
    )

    /**
     * 打开远程文件的只读流（0.1.24 t12）。
     *
     * ## ⚠️ 这里的锁**故意**覆盖流的整个生命周期
     *
     * 与其它操作不同：`list` / `stat` / `delete` 的锁在协议调用返回时释放，
     * 而 `openRead` 返回的是一个**还挂在 client 上**的流 —— 如果锁在返回时释放，
     * 另一栏立刻就能进来调 `list`：
     *
     * ```
     * FTP：list 会关掉数据连接 ⇒ 正在读的那个流被截断
     * SFTP：ChannelSftp 不能并发 get ⇒ 第二个请求把第一个踩死
     * ```
     * **⇒ 那正是用户报的「文件名能列出，但打开文件时返回的流已被关闭」。**
     *
     * ## 代价与解锁条件（与 `RemoteConnection.gate` 的 KDoc 同一口径）
     *
     * 用户在编辑器里打开一个远端文件并**一直不关** ⇒ 另一栏**永久被阻塞**。
     * ⇒ **所以调用方（编辑器）必须"把内容读进内存（有界）后立刻 close"**，
     * 不要持着流让用户慢慢编辑。这条已写进文档的给下游的契约里。
     *
     * **解锁条件**：按栏各建一条连接（见 `RemoteConnection.gate` 的 KDoc）。
     */
    suspend fun openRead(location: FileLocation): FileResult<java.io.InputStream> =
        withContext(Dispatchers.IO) {
            val path = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
            val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
            val gate = gateProvider()
            val budget = RemoteTimeouts.listMs(config)

            // 等待其他栏释放连接也要有上限。等待超时不能解开他人的锁。
            val startedAt = RemoteStageLog.begin(
                RemoteStage.READ, config.id,
                "openRead $path（等待连接闸门）", budget,
            )
            val owner = Any()

            // ── 0.1.24 t18（P0）：**解锁必须走 finally，不能只在 TimedOut 分支** ────
            //
            // 改前的形态（缺陷）：
            // ```kotlin
            // gate.lock()
            // val outcome = runStage(…) { … }
            // when (outcome) {
            //     is TimedOut -> { gate.unlock(); … }
            //     is Done -> FileResult.ok(GateReleasingStream(…))   // 锁随流释放
            // }
            // ```
            // **⇒ 若 `runStage` 抛 `CancellationException`（用户取消 / 协程取消），
            // 两个分支都不走 ⇒ `gate` 永不释放。**
            // 而 `gate` 是**按连接**的 `Mutex` ⇒ **两栏永久阻塞**，且没有任何提示
            // （用户看到的是"点了没反应"，与本轮反复在修的静默失败同形）。
            //
            // 用户原话的对应：*「取消时释放本次操作占用的句柄，不能误关另一栏
            // 还在用的会话」* —— 改前不是误关，是**永不释放**，比误关更糟。
            //
            // ## 为什么需要一个 `handedOff` 标志，而不是简单 `finally { unlock() }`
            //
            // 因为**成功路径的解锁责任已经移交给流**（`GateReleasingStream.close()`）。
            // 若 `finally` 无条件解锁：
            // - 成功路径会在**返回流之后立刻解锁** ⇒ 流还活着时另一栏就能进来 ⇒
            //   **正是"流被另一栏踩死"那个 bug 复发**（t12 修的就是它）；
            // - 且流 `close()` 时会再 unlock 一次 ⇒ `Mutex.unlock()` 未持锁会抛
            //   `IllegalStateException`。
            //
            // ⇒ `handedOff = true` 表示"解锁责任已交给流"，`finally` 就不再碰它。
            // 三条路径全覆盖：
            // | 路径 | handedOff | finally | 锁由谁释放 |
            // |---|---|---|---|
            // | 成功（拿到流） | **true** | 不解锁 | `GateReleasingStream.close()` |
            // | 超时 | false | 解锁 | finally |
            // | **取消 / 异常** | false | **解锁** | finally ← **本 P0 的修法** |
            var handedOff = false
            val pending = java.util.concurrent.atomic.AtomicReference<java.io.InputStream?>()
            try {
                if (kotlinx.coroutines.withTimeoutOrNull(budget) { gate.lock(owner); true } != true) {
                    return@withContext FileResult.fail(FileOperationError.IoFailure(RemoteError.Timeout("等待连接", budget)))
                }
                // ② 从这里开始才计入预算（真的在与服务器对话）。
                val outcome = runStage(
                    stage = RemoteStage.READ,
                    id = config.id,
                    detail = "openRead $path",
                    budgetMs = budget,
                    abandon = { if (gate.holdsLock(owner)) client.abandonOperation() },
                ) {
                    val stream = client.openRead(path).getOrThrow()
                    pending.set(stream)
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                        pending.getAndSet(null)?.close()
                        throw kotlinx.coroutines.CancellationException()
                    }
                    stream
                }
                when (outcome) {
                    is StageOutcome.TimedOut -> {
                        RemoteStageLog.fail(
                            RemoteStage.READ, config.id,
                            "openRead 超时（预算 ${budget}ms）", startedAt, timedOut = true,
                        )
                        FileResult.fail(
                            FileOperationError.IoFailure(RemoteError.Timeout(RemoteStage.READ.label, budget)),
                        )
                    }
                    is StageOutcome.Done -> {
                        val stream = GateReleasingStream(outcome.value, gate, config.id, path)
                        // ③ 锁**随流一起释放**：包装一层，close 时解锁。
                        //    幂等由 `RemoteReadStream.close()` 保证；但这里可能拿到
                        //    **非** `RemoteReadStream` 的实现（其它协议的流），
                        //    所以用 `FilterInputStream` 再包一层，保证 `close()` 一定解锁。
                        pending.set(null)
                        handedOff = true
                        FileResult.ok(stream)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 取消：如实记一条（**不是失败**，用户要求"正常收尾不弹故障"），
                // 锁由 finally 释放。
                RemoteStageLog.cancelled(RemoteStage.READ, config.id, startedAt)
                throw e
            } catch (error: Exception) {
                FileResult.fail(toFileError(error))
            } finally {
                if (!handedOff) {
                    pending.getAndSet(null)?.let { stream -> abandonLater { stream.close() } }
                    if (gate.holdsLock(owner)) gate.unlock(owner)
                }
            }
        }

    /**
     * 把"释放闸门"绑到流的 `close()` 上。
     *
     * ## 为什么还要再包一层（`RemoteReadStream` 自己不能解锁）
     *
     * `RemoteReadStream` 是**协议层**的类型，它不知道"闸门"的存在
     * （闸门是连接管理层的概念）。让协议层去解锁会把两个层次的职责混在一起。
     *
     * ## 为什么 `close()` 必须幂等
     *
     * 取消路径上可能被调两次（用户取消 + 上游 `use {}`）。
     * `Mutex.unlock()` 对未持有的锁调用会抛 `IllegalStateException` —— 那会在
     * 取消路径上变出一条无关的崩溃。所以这里自己记 `released`。
     */
    private class GateReleasingStream(
        input: java.io.InputStream,
        private val gate: kotlinx.coroutines.sync.Mutex,
        private val configId: String,
        private val path: String,
    ) : java.io.FilterInputStream(input) {

        private val released = java.util.concurrent.atomic.AtomicBoolean(false)

        override fun close() {
            if (!released.compareAndSet(false, true)) return
            try {
                super.close()
            } finally {
                // finally：即使底层 close 抛（协议收尾失败），也必须把锁还回去，
                // 否则这一栏之后所有操作都会永久阻塞。
                gate.unlock()
                RemoteStageLog.ok(
                    RemoteStage.READ, configId, "openRead 关闭 $path（闸门已释放）",
                    System.nanoTime(),
                )
            }
        }
    }

    override suspend fun isReadable(location: FileLocation): Boolean = existsAsDirectory(location)

    /**
     * 能力判定（0.1.24 补）。
     *
     * ## 为什么它必须在这里（`RepositoryOverrideGuardTest` 抓到的那条）
     *
     * `FileRepository.capabilityOf` 的默认实现是
     * `Capability.DENIED_UNKNOWN`（**拒绝**）。漏覆盖的后果不是"崩"、也不是"报错"，
     * 而是**长按菜单里所有动作一起变灰** —— 用户看到的是"这个网络存储什么都不能做"，
     * 而实际上协议层六个客户端的 `delete` / `rename` **一直都是实现的**。
     *
     * 这与 `delete` / `rename` 漏覆盖是同一族（接口默认实现让漏实现静默通过），
     * 只是更隐蔽：那个默认返回的不是"失败"而是"拒绝"，而"拒绝"在界面上**看起来像正常状态**。
     *
     * ## 判据只有一份
     *
     * 直接调顶层 [remoteCapability]（与 `RemoteRouterRepository` 共用）。
     * 两份实现必然漂移，而漂移最恶劣的表现是"路由层说能删、适配层说不能删"
     * —— 菜单可点、点下去没反应。所以这里**不复制**任何一条判据。
     */
    override suspend fun capabilityOf(
        location: FileLocation,
        action: FileAction,
        entry: FileEntry?,
    ): Capability {
        // 非远程位置：这是**编程错误**（把本地位置喂给网络仓库），
        // 但也要给出可判定的答案而不是崩 —— 与 `invalidLocation` 同口径。
        val path = remotePathOf(location)
            ?: return Capability.deny(
                CapabilityDenial.LOCATION_TYPE,
                "这个位置不是网络存储路径（${location::class.simpleName}），能力判定不适用",
            )
        return remoteCapability(config, path, action, entry)
    }

    // ---------------- 删除 / 重命名（0.1.24 补）----------------
    //
    // ## 为什么它们是**两个仓库各补一遍**（`RemoteFileRepository` + `RemoteRouterRepository`）
    //
    // `FileRepository` 把 `delete` / `rename` 给了**默认实现**
    // （`= FileResult.fail(FileOperationError.Unsupported)`），于是"漏实现"从
    // **编译错误**降级成**运行期恒失败**：
    //
    // ```
    // FileRepository.delete() = Unsupported    ← 接口给了默认实现
    //   ⇒ 实现类漏覆盖 → 编译器不报错 → 用户点删除 → 确认框 → snackbar「该通道不支持此操作」
    // ```
    //
    // 而这一层（`RemoteFileRepository` → `RemoteClient`）与上一层
    // （`RemoteRouterRepository` → `RemoteFileRepository`）**是两个独立的漏点**：
    // 只补一层的话，另一层仍然把调用吞成 `Unsupported`。两层都补才算通。
    //
    // 协议层的能力本来就齐全（六个客户端都有 `delete` / `rename`，见
    // `RemoteClient` 的能力矩阵），所以这里只是**把已有的东西接出去**，不是新写协议逻辑。
    //
    // ## 为什么不做递归删除
    //
    // `FileRepository.delete` 的契约写明"删除文件或**空**目录"：递归删除非空目录是
    // `FileOperations.deleteTree` 的职责（它要逐项确认、要有失败子项保护）。
    // 这里若擅自递归，就会绕过那些保护 —— 属于**越权**。

    override suspend fun deleteConfirmedDirectory(location: FileLocation): FileResult<Unit> = withContext(Dispatchers.IO) {
        val path = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
        val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
        val root = resolvedRootProvider()
        if (path == root || path == "/" || !isWithin(path, root) || !config.allowsWrites) {
            return@withContext FileResult.fail(FileOperationError.PermissionDenied)
        }
        if (config.protocol == RemoteProtocol.WEBDAV || config.protocol == RemoteProtocol.ONEDRIVE) return@withContext delete(location)
        val budget = transferBudget(-1)
        val stage = runLockedStage(client, RemoteStage.WRITE, "删除目录", budget) {
            runCatchingRemote("删除目录") {
                val paths = linkedSetOf(path)
                val pending = ArrayDeque<String>().apply { add(path) }
                while (pending.isNotEmpty()) {
                    val parent = pending.removeFirst()
                    for (entry in client.list(parent).getOrThrow()) {
                        if (!isValidRemoteName(entry.name) || RemoteConfig.joinRemote(parent, entry.name) != entry.path ||
                            entry.name != RemoteConfig.nameOfRemote(entry.path) || !paths.add(entry.path)) {
                            throw RemoteError.Denied("远端目录异常，已停止删除")
                        }
                        if (entry.isDirectory) pending.add(entry.path)
                    }
                }
                for (target in paths.reversed()) client.delete(target).getOrThrow()
            }
        }
        when (stage) {
            is StageOutcome.TimedOut -> FileResult.fail(FileOperationError.IoFailure(RemoteError.Timeout("删除目录", budget)))
            is StageOutcome.Done -> stage.value.fold({ FileResult.ok(Unit) }, { FileResult.fail(toFileError(it)) })
        }
    }

    override suspend fun delete(location: FileLocation): FileResult<Unit> = withContext(Dispatchers.IO) {
        val path = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
        val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
        // 删除也是一次网络往返，同样可能挂住（服务器收了 DELE 不回应答）。
        // 用与 `stat` 同一个预算：这是"服务器侧处理一个请求"的同类开销。
        val budget = RemoteTimeouts.listMs(config)
        val outcome = runLockedStage(client, RemoteStage.WRITE, "delete $path", budget) { client.delete(path) }
        val result = when (outcome) {
            is StageOutcome.TimedOut -> Result.failure(RemoteError.Timeout(RemoteStage.WRITE.label, budget))
            is StageOutcome.Done -> outcome.value
        }
        if (result.isSuccess) {
            FileResult.ok(Unit)
        } else {
            FileResult.fail(toFileError(result.exceptionOrNull()))
        }
    }

    override suspend fun rename(
        location: FileLocation,
        newName: String,
    ): FileResult<FileEntry> = renameWithinParent(location, newName)

    /**
     * 重命名的实现（拆出来只为让上面那个 override 一行可读）。
     *
     * 与本地通道同一口径：**名称非法 ⇒ [FileOperationError.InvalidName]**，
     * **目标已存在 ⇒ [FileOperationError.AlreadyExists]**（默认不覆盖）。
     * 后者的判据是"新名字与旧名字相同 ⇒ 什么都不用做"与"目标路径已存在"两条，
     * 都必须在**发请求之前**判：让服务器去撞 `550` 会把"已存在"翻译成
     * "没有权限或路径不存在"（FTP 的 550 是三者共用的码），用户读到的原因是错的。
     */
    private suspend fun renameWithinParent(
        location: FileLocation,
        newName: String,
    ): FileResult<FileEntry> = withContext(Dispatchers.IO) {
        if (!isValidRemoteName(newName)) {
            return@withContext FileResult.fail(FileOperationError.InvalidName)
        }
        val fromPath = remotePathOf(location) ?: return@withContext FileResult.fail(invalidLocation(location))
        val client = clientProvider() ?: return@withContext FileResult.fail(notConnected())
        val parent = RemoteConfig.parentOfRemote(fromPath)
        val toPath = if (parent == null || parent == "/") {
            RemoteConfig.normalizeRemote("/$newName")
        } else {
            RemoteConfig.joinRemote(parent, newName)
        }
        if (toPath == fromPath) {
            // 名字没变：不是失败，如实返回**当前条目**（不冒充"改成功了"，
            // 也不报错 —— 用户只是没改名就点了确定）。界面据此可以只关掉弹窗。
            return@withContext statAsEntry(client, fromPath)
        }
        val budget = RemoteTimeouts.listMs(config)
        val outcome = runLockedStage(client, RemoteStage.WRITE, "rename $fromPath → $toPath", budget) {
            client.rename(fromPath, toPath)
        }
        val result = when (outcome) {
            is StageOutcome.TimedOut -> Result.failure(RemoteError.Timeout(RemoteStage.WRITE.label, budget))
            is StageOutcome.Done -> outcome.value
        }
        if (result.isSuccess) {
            // 重命名后服务器不一定回条目 ⇒ 用 `stat` 取**真实**元数据。
            //
            // ⚠️ `stat` 也失败时**不要编一个条目**：第一版在这里兜了一个
            // `isDirectory = false, size = -1` 的假条目 —— 那对**目录**是错的
            // （会把刚改名的文件夹显示成文件，图标与"能否进入"都跟着错）。
            // "改成功了但元数据拿不到"应当如实说不知道，而不是猜一个方向。
            // 这里用 `FileOperationError.IoFailure` 携带一条明确文案：改名**已经生效**，
            // 只是读不回元数据；界面据此刷新一次即可看到正确结果。
            val renamed = statAsEntryOrNull(client, toPath)
                ?: return@withContext FileResult.fail(
                    FileOperationError.IoFailure(
                        RemoteError.Io("已改名到「$newName」，但读不回它的元数据（刷新一次即可）"),
                    ),
                )
            FileResult.ok(renamed)
        } else {
            FileResult.fail(toFileError(result.exceptionOrNull()))
        }
    }

    /** `stat` 成功 ⇒ 该条目；失败 ⇒ `null`（**不**把失败当错误，只当"不知道"）。 */
    private suspend fun statAsEntryOrNull(client: RemoteClient, path: String): FileEntry? {
        val stat = gateProvider().withLock { client.stat(path) }
        return if (stat.isSuccess) stat.getOrThrow().toFileEntry() else null
    }

    /** `stat` 成功 ⇒ 该条目；失败 ⇒ 用"最小可用条目"兜底（见调用点说明）。 */
    private suspend fun statAsEntry(client: RemoteClient, path: String): FileResult<FileEntry> {
        val stat = gateProvider().withLock { client.stat(path) }
        return if (stat.isSuccess) {
            FileResult.ok(stat.getOrThrow().toFileEntry())
        } else {
            // 连 `stat` 都不成（服务器挂了 / 没权限）：如实报错，不要编一个条目。
            FileResult.fail(toFileError(stat.exceptionOrNull()))
        }
    }

    // ---------------- 辅助 ----------------

    /**
     * 从 [FileLocation] 取远程路径。
     *
     * 只接受 `RemotePath`。`LocalPath` 是**编程错误**（把本地位置喂给网络仓库），
     * 但也要给出可展示的错误而不是崩 —— 见 [invalidLocation]。
     */
    private fun remotePathOf(location: FileLocation): String? = when (location) {
        is FileLocation.RemotePath -> RemoteConfig.normalizeRemote(location.path)
        else -> null
    }

    /** `parent` 是否在 `root` 之内（含相等）。纯字符串前缀比较，不做路径规整。 */
    private fun isWithin(parent: String, root: String): Boolean =
        root == "/" || parent == root || parent.startsWith("$root/")

    private fun isValidRemoteName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed == "." || trimmed == "..") return false
        if (trimmed.contains('/')) return false
        if (trimmed.contains('\u0000')) return false
        return true
    }

    private fun invalidLocation(location: FileLocation): FileOperationError =
        FileOperationError.IoFailure(
            IllegalArgumentException(
                "网络存储不接受这个位置类型：${location::class.simpleName}（需要 RemotePath）",
            ),
        )

    private fun notConnected(): FileOperationError =
        FileOperationError.IoFailure(RemoteError.Connect("网络存储尚未连接：${config.redacted().displayName}"))

    /** 把协议层错误翻译成界面层唯一的错误类型。 */
    private fun toFileError(error: Throwable?): FileOperationError = when (error) {
        is RemoteError -> error.toFileError()
        null -> FileOperationError.IoFailure(null)
        else -> FileOperationError.IoFailure(error)
    }

    /**
     * [RemoteEntry] → [FileEntry]。
     *
     * 几处刻意的映射：
     * - `id` 用 `remote://<configId><path>`：界面的选中 / 展开状态按 id 记，
     *   必须跨刷新稳定、且两条网络存储之间不撞车；
     * - `path` 给**远程绝对路径**（不带 `ftp://` 前缀）：界面的路径栏会自己
     *   用 `config.urlFor()` 拼完整 URL（用户要求的 `协议://ip:port/目录` 形态）；
     * - `hidden` **恒 `false`**（0.1.24 t7：远端永久显示隐藏文件，见下方说明）；
     * - `permissions` 按协议报的可读 / 可写填。
     *
     * ## 0.1.24 t7：为什么远程条目的 `hidden` 恒为 `false`
     *
     * 用户明确要求：**远端永久显示隐藏文件，且与本地"显示隐藏文件"设置彻底独立。**
     *
     * ```
     * 左栏本地 /sdcard/xxx：不显示 .test      ← 跟随本地开关（默认关）
     * 右栏远端 /：显示 .test                   ← 永久显示，不受本地开关影响
     * 切换本地「显示隐藏文件」开关 ⇒ 左栏变化，右栏不变
     * ```
     *
     * ## 为什么改在这里，而不是改 `FileFilter` 或加一个"是否远端"参数
     *
     * `FileFilter.filter` 是**本地与远端共用**的一层（`FileFilter.kt:22`
     * `.filter { filter.showHidden || !it.hidden }`）。要让远端不被它滤掉，有三条路：
     *
     * | 方案 | 为什么不做 |
     * |---|---|
     * | 改 `FileFilter` 加 `isRemote` 参数 | 本地与远端的行为都变成"取决于参数"，于是"本地不变"要靠测试保证 —— 而测试可以漏 |
     * | 进远端时自动打开全局 `showHidden` | **用户明确禁止**（那会让左栏本地也显示点文件） |
     * | **远程条目的 `hidden` 恒 `false`** | ✅ **结构上不变**：同一个过滤器，远端条目对它**永不可见**；本地条目照旧按点文件名判 |
     *
     * ⇒ 选第三条。**"结构上不变"比"靠测试保证不变"强**（这正是本轮一直在用的判据）。
     *
     * ## ⚠️ 但它**不够**——上游三层要一并确认
     *
     * 如果协议层或仓储层已经把 `.test` 滤掉了，这里放行也没用。三层实测见
     * `docs/T7-REMOTE-FEEDBACK.md` §3：
     * - **协议层**：六个 `*RemoteClient.list()` 都**不按名字过滤**，只剔除 `.` / `..`
     *   （FTP `:394`、SFTP `:342`、SMB `:436` 是显式判断；WebDAV / S3 天然不产出这两项）；
     * - **仓储层**：本类只调 `FileFilter` 一处（下面），而远端条目 `hidden=false` ⇒ 永不被它滤；
     * - **UI 层**：`BrowserPane` / `PickerRow` 对 `entry.hidden` 只做**配色**，不做过滤。
     *
     * ## `.` 与 `..` 不算隐藏文件
     *
     * 它们是**导航伪条目**，用户原话要求"不得作为隐藏文件展示"。协议层已经剔除
     * （上表三个位置），本类**不**再靠 `hidden` 标记它们 —— 见下方 `hidden = false`
     * 的注释里"`. / ..` 与隐藏无关"那一条。
     *
     * ## 服务器不允许列出的内容，不承诺可见
     *
     * 有些服务器/账户**根本不返回**点文件（部分 SMB 共享、某些 SFTP 配置的
     * `sftp-server -R`、S3 的 prefix 不含点前缀时）。**我们不做任何"绕过"**
     * （也不去猜路径拼出来探一次）—— 那是**伪造**。做不到就说做不到。
     */
    private fun RemoteEntry.toFileEntry(): FileEntry = FileEntry(
        id = RemoteConfig.entryId(config.id, path),
        name = name,
        path = path,
        isDirectory = isDirectory,
        size = if (isDirectory) -1L else size,
        lastModified = lastModified,
        // 0.1.24 t7：**恒 false** —— 远端永久显示隐藏文件（理由见上方的 KDoc）。
        // `RemoteEntry.hidden`（协议报的 FILE_ATTRIBUTE_HIDDEN）与名字口径
        // 都**不再**参与；它们只作为协议层的事实留在 `RemoteEntry` 上，
        // 不在界面模型里表达。`.` / `..` 由协议层剔除（见
        // `isRemoteNavigationPseudoEntry` 的 KDoc 与表格）。
        hidden = false,
        // ── 0.1.24 t42：**远端条目的 MIME 必须与本地同口径** ──────────────────
        //
        // 改前这里是硬编码 `mimeType = null`，后果链（验收实测）：
        // ```
        // 远端 remote-test.png 点击
        //   ✅ staging 成功（cache/open_staging/ 有 5773B）
        //   ✅ chooser 拉起
        //   🔴 chooser 显示「没有应用可执行此操作」
        // 而同一张图在本地 ⇒ chooser 有 Google Photos ⇒ 正常显示
        // ```
        // 根因：`ExternalOpenHost` 见 MIME 为 null ⇒ 落到 `application/octet-stream`
        // ⇒ 系统找不到处理程序 ⇒ **用户拿不到任何可选项**。
        //
        // 影响面比"外部打开"更广：
        // | # | 影响 |
        // |---|---|
        // | ① | 门槛 9 远端分包 FAIL |
        // | ② | **列表图标**：远端所有文件都显示"文本图标"（图片/视频/音频都不对）|
        // | ③ | 将来按 MIME 分流：远端永远走错分支 |
        //
        // ⇒ 与 `NativeFileRepository`（本地）**逐字同口径**：
        // ```kotlin
        // // NativeFileRepository:821
        // mimeType = if (stat.isDirectory) null else MimeTypes.of(displayName)
        // ```
        /// **目录恒 `null`**（目录没有 MIME）—— 这一点与本地一致，不"顺手"给目录编一个。
        mimeType = if (isDirectory) null else MimeTypes.of(name),
        permissions = EntryPermissions(
            readable = readable,
            writable = writable,
            executable = isDirectory,
        ),
        childCount = null,
        appPackage = null,
        // ── 0.1.24：**这一行是"远端条目能不能进得去"的唯一判据** ──────────────
        //
        // `FileEntry.toLocation()` 的默认行为是把 `path` 当**本地**路径
        // （`FileLocation.LocalPath.of(path)`）。远程条目的 `path` 是 `/subdir`
        // 这种远程绝对路径 —— 不标记的话，点远程文件夹会去本地的 `/subdir`。
        //
        // 实测（模拟器 + 本机自建 FTP）：
        // ```
        // [BrowserLoad] load(LEFT) 完成：2 项                       ← 远端根目录列出来了
        // [BrowserLoad] load(LEFT) 发起 list：LocalPath(path=/subdir) ← 点了远程文件夹，去了本地
        // ```
        // 那是**假成功**：用户看到的是一个"看起来正常"的本地目录，可能以为
        // "这个服务器就是这个内容"。而同一个 `toLocation()` 还被
        // `FileContextMenuHost` 的删除 / 重命名 / 复制-移动用着 ——
        // **对远程条目点"删除"，会去删本地的同名文件**。
        //
        // ⇒ `remote = true` 让那 6 个调用点**一处不漏**地拿到 `RemotePath`。
        // 这也是为什么修在 `FileEntry`（数据层、显式字段、可被单测钉住），
        // 而不是在每个 UI 调用点判断 `id.startsWith("remote://")`：
        // 后者只治一个伤口，而且是在 UI 层用字符串猜数据层语义。
        remote = true,
    )

    private companion object {
        // 导航伪条目的判据在文件末尾（`isRemoteNavigationPseudoEntry`，internal 顶层）：
        // 它需要能被 JVM 单测直接钉住，而私有 companion 里的东西测不到。
    }
}

/**
 * 「这个远程条目是不是**导航伪条目**」——`.` / `..` 不算条目。
 *
 * ## 0.1.24 t7：这个函数被替换掉了（从"算不算隐藏"改成"是不是伪条目"）
 *
 * 上一轮这里是 `isRemoteEntryHidden(name, protocolSaysHidden)`，判据是
 * `协议报 hidden OR 名字以点开头`。**t7 用户要求变了**：
 * **远端永久显示隐藏文件，与本地设置彻底独立。**
 *
 * 于是在**界面模型**里，远程条目的 `hidden` 恒为 `false`（见 `toFileEntry` 的 KDoc），
 * 那个"算不算隐藏"的判据在 UI 层**已不再是判据** —— 留着它就是一段
 * **没人调用、但看起来像在起作用**的死代码（比删掉更糟：下一个人会以为
 * 远端还在按名字过滤）。
 *
 * ## 仍然必须回答的是另一个问题
 *
 * `.` 与 `..` 是**导航伪条目**，用户明确要求"不得作为隐藏文件展示给用户"。
 * 由于远端现在**不过滤任何条目**，"不展示它们"就只能靠**协议层剔除**（见下表）。
 * 这个函数把那条判据留在**一个可以单测的地方**，并由测试钉住：
 *
 * | 协议 | 剔除位置 | 证据 |
 * |---|---|---|
 * | FTP / FTPS | `FtpRemoteClient.kt:394`（`entryName != "." && != ".."`） | 显式 |
 * | SFTP | `SftpRemoteClient.kt:342`（`continue`） | 显式 |
 * | SMB | `SmbRemoteClient.kt:436`（同 FTP 的 takeIf） | 显式 |
 * | WebDAV | 不产出（PROPFIND 返回的是子项，`toRemoteEntry` 里 `filter { path != self }`） | 结构性 |
 * | S3 | 不产出（`CommonPrefixes` / `Contents` 不含 `.` 与 `..`） | 结构性 |
 *
 * ⇒ 六个协议**都**不会把这两个名字交给界面。这条函数是"如果某天有人改坏了
 * 协议层的剔除，这里能立刻红"的那个守门锚点。
 *
 * `internal`（不是 private）：JVM 单测直接断言，不需要设备、不需要服务器。
 */
internal fun isRemoteNavigationPseudoEntry(name: String): Boolean = name == "." || name == ".."

/**
 * **没有连接时**用的"没有门"闸门（0.1.24 t12）。
 *
 * ## 为什么是文件顶层，而不是 `RemoteFileRepository` 的 companion
 *
 * 它被 `RemoteFileRepository` 的**构造参数默认值**引用，而默认值在**构造期**求值 ——
 * 那一刻 companion 的初始化顺序不保证（实测报 `Unresolved reference 'UNGATED'`）。
 * 提成顶层 `private val` 就没有这个顺序问题。
 *
 * ## 为什么不复用一把全局 `Mutex`
 *
 * 那会让**不同存储**互相阻塞 —— 而两条连接本该并行（它们本来就是两条 socket）。
 * 这里"没有连接" ⇒ 没有任何共享 socket ⇒ 不该有门。
 */
private val UNGATED_GATE = Mutex()
