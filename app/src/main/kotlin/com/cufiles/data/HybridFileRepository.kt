package com.cufiles.data

import com.cufiles.core.AccessModes
import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantAvailability
import com.cufiles.core.GrantMethod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * **混合读取架构**（1.5.0 用户第 7 条的核心）。
 *
 * ## 用户原话
 *
 * > *「并采取**混合读取架构**（开启仅 Root 除外），**默认系统原生读取，读不到或未授权
 * > 用 Shizuku 读，读不到或未授权用 Root 读，都读取失败显示读取失败，请检查授权器设置，
 * > 注意不要重复授权（尤其是 Shizuku）」*
 *
 * ## 降级链
 *
 * ```
 * 仅用 Root 开？ ── 是 ──→ [Root] ──失败──→ 统一失败文案
 *        │
 *        否
 *        ↓
 *   [原生] ──成功──→ 返回
 *        │失败
 *        ↓
 *   [Shizuku] ──成功──→ 返回        ← 降级前先 hasPermission()，已授权就直接用
 *        │失败 / 未授权 / 正在连接
 *        ↓
 *   [Root] ──成功──→ 返回           ← 同样先探测，不触发提权
 *        │失败 / 未授权
 *        ↓
 *   统一失败：「读取失败，请检查授权器设置」
 * ```
 *
 * ## ⚠️ 两条硬约束（用户明确点出）
 *
 * ### 1. 绝不重复授权（尤其 Shizuku）
 *
 * 每一级降级之前都**先问权限**，只有「确定已授权」才真的去用它：
 *
 * | 级别 | 判据 | 绝不做什么 |
 * |---|---|---|
 * | 原生 | `NativePermissionProbe.read(context)`（纯读，无副作用） | — |
 * | Shizuku | `ShizukuShellTransport.permissionDetail()` 的 `explicit && Granted` | **不调 `requestGrant()`**、不弹授权窗 |
 * | Root | `RootGrantStrategy.probe() is GrantAvailability.Available` | **不跑 `su` 提权**（`probe` 内部会试，但只在真正需要时；见下） |
 *
 * 关键细节：Shizuku 的 `permissionDetail()` 有 `explicit` 字段 ——
 * `explicit == false` 意味着「这次查询没问出结果」（binder 刚断开 / attach 未完成），
 * **不是**「未授权」。这种情况下我们**跳过**这一级继续往下降，而**不是**把它
 * 当成"需要授权"去弹窗。这正是 `ShizukuPermissionDetail` 那个字段存在的意义
 * （见 `data/ShellTransport.kt` 的长注释）。
 *
 * ### 2. 全失败时给一句明确的话
 *
 * 不是「读取失败」，也不是把三级的错误拼起来（用户看不懂三个技术名词），
 * 而是用户原话那一句：[ALL_FAILED_MESSAGE]。
 *
 * ## 为什么是「装饰器」而不是「新的仓库实现」
 *
 * [HybridFileRepository] 实现 [FileRepository]，内部持三级仓库。这样：
 * - 界面层**一行都不用改**（它只认 `FileRepository`）；
 * - 每一级的真实实现仍然是 `NativeFileRepository` / `ShellFileRepository`，
 *   它们的全部既有行为（Shizuku 握手重试、Root 的 su 形式探测）原样保留；
 * - 单测可以注入三个 fake 仓库，把整条降级链穷举验证，**不碰网络也不碰 shell**。
 *
 * ## 失败时的错误分类（决定界面给不给「去授权」按钮）
 *
 * 全部失败时返回 [FileOperationError.IoFailure]，而**不是** `PermissionDenied`：
 * 后者会让界面挂一个「去授权」按钮，而此刻用户已经三级都试过了 ——
 * 他需要的是"检查授权器设置"，不是一个把他带去系统设置页的按钮。
 *
 * @property native 原生通道仓库工厂（惰性：只有真要用时才建，避免每帧都 new）。
 * @property shizuku Shizuku 通道仓库工厂。
 * @property root Root 通道仓库工厂。
 * @property rootOnly 「仅使用 Root 权限」的**生效值**提供者。
 *   必须是 `resolveRootOnlyMode(AppSettings.rootOnlyMode.value, rootAvailable)`
 *   而不是存档原值 —— 否则会出现「设置页显示关、读取却只走 Root」（见
 *   `data/AppSettings.kt` 的 `resolveRootOnlyMode`）。
 *   缺省 `{ false }`（= 混合模式）。
 * @property shizukuPermission Shizuku 是否已授权（`explicit && Granted`）。
 *   缺省实现真的问 Shizuku；单测注入假结论。
 * @property rootAvailable Root 是否可用。缺省实现**只读缓存**，不 fork `su` ——
 *   见 [RootAvailabilityCache] 的说明。
 * @property nativeAvailable 原生是否已授权。缺省 `NativePermissionProbe`。
 * @property onFallback 每次降级时的回调（诊断 / 日志用；`null` 表示不关心）。
 */
class HybridFileRepository(
    private val native: () -> FileRepository,
    private val shizuku: () -> FileRepository,
    private val root: () -> FileRepository,
    private val rootOnly: () -> Boolean = { false },
    private val shizukuPermission: () -> ShizukuAccess = { ShizukuAccess.Unknown },
    private val rootAvailable: () -> Boolean = { RootAvailabilityCache.isAvailable },
    private val nativeAvailable: () -> Boolean = { true },
    private val onFallback: (HybridStep, FileOperationError) -> Unit = { _, _ -> },
) : FileRepository {

    /** 每一级的仓库都**惰性创建一次**并复用（`ShellFileRepository` 会持有 transport）。 */
    private val nativeRepo: FileRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { native() }
    private val shizukuRepo: FileRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { shizuku() }
    private val rootRepo: FileRepository by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { root() }

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> = withContext(Dispatchers.IO) {
        val containerPath = when (location) {
            is FileLocation.LocalPath -> location.path
            is FileLocation.RemotePath ->
                if (location.channel == GrantMethod.NATIVE) location.path else null
            is FileLocation.SafUri -> null
        }
        // 0.1.69：容器路径不再只有 `/storage/emulated`：
        // `/storage` 全链失败 ⇒ 显示虚拟 `emulated` 文件夹；`/storage/emulated`
        // 全链失败 ⇒ 显示虚拟 `0` 文件夹（用户要求「起码可以调回去」）。
        val fallbackChildName = containerPath?.let { StoragePaths.storageVirtualChildName(it) }
        val fallbackChildPath = containerPath?.let { StoragePaths.storageVirtualChildPath(it) }
        val container = fallbackChildName != null && fallbackChildPath != null

        fun virtualFallback(): FileResult<List<FileEntry>> = FileResult.ok(
            listOf(
                FileEntry(
                    id = fallbackChildPath!!,
                    name = fallbackChildName!!,
                    path = fallbackChildPath,
                    isDirectory = true,
                    size = -1L,
                    lastModified = 0L,
                    hidden = false,
                    permissions = EntryPermissions(
                        readable = true,
                        writable = false,
                        executable = true,
                    ),
                    // 0.1.70：虚拟兜底目录没有真实元数据 ⇒ 行内不显示灰色摘要、名称居中。
                    virtualFallback = true,
                ),
            ),
        )

        suspend fun readChain(): FileResult<List<FileEntry>> = runChain("列目录") { repository, step ->
            val result = repository.list(location, sort, filter)
            // ── 1.6.1：原生「成功但空列表」且它其实没权限 → 视为失败 ──────────
            //
            // 这是用户那个 bug 的**第二种表现**。若某条通道无权限却返回
            // `Ok(emptyList())`，降级链会认为"原生成功、目录为空"而停下，
            // 界面显示一个**空白目录**（用户看到的是"目录空了"，而不是"读不到"），
            // Shizuku / Root 永远不会被尝试。
            //
            // `NativeFileRepository` 当前实现是无权限直接返回 `PermissionDenied`
            // （见 `listLocal` 的第一段判定），因此这条守卫在正常代码路径上
            // **不会**触发 —— 它是一道结构性保险：任何将来的改动（或某个 ROM 上
            // `File.listFiles()` 返回空数组而不是 null 的行为差异）都不会
            // 把"读不到"悄悄变成"空目录"。
            //
            // 只在**空列表**时多问一次 `canAccess`（纯读权限，无 I/O、无进程），
            // 非空结果零额外开销。
            if (step == HybridStep.NATIVE && result.isOk &&
                result.valueOrNull.isNullOrEmpty() && !repository.canAccess(location)
            ) {
                PrivilegeLog.warn(
                    TAG,
                    "列目录：原生返回空列表但无访问权限（$location），按失败处理以触发降级",
                )
                FileResult.fail(FileOperationError.PermissionDenied)
            } else {
                result
            }
        }
        // ── 0.1.65 / 0.1.69：容器路径加硬超时 + 虚拟子文件夹兜底 ────────────────
        //
        // 容器路径（`/storage`、`/storage/emulated`）不应被特权通道拖死：给整条链
        // 2s 预算，超时也按对应虚拟子文件夹兜底返回（`emulated` / `0`）。
        val result = if (container) {
            try {
                withTimeoutOrNull(CONTAINER_LIST_TIMEOUT_MS) { readChain() } ?: run {
                    PrivilegeLog.warn(
                        TAG,
                        "列目录：$containerPath 读取超时（${CONTAINER_LIST_TIMEOUT_MS}ms），按 $fallbackChildName 文件夹兜底进入",
                    )
                    virtualFallback()
                }
            } catch (e: CancellationException) {
                // 0.1.66：超时取消会把正在跑的 Shizuku/Root 命令一起取消，而
                // RemoteExit 抛的是普通 CancellationException（不是 TimeoutCancellationException）。
                // 若调用方自己仍活着，这只是「容器链超时」的内部取消，必须照样走虚拟子文件夹兜底；
                // 否则它会一路冒到 BrowserState.load，把 loading 永久留在 true（疯狂转圈）。
                if (!currentCoroutineContext().isActive) throw e
                PrivilegeLog.warn(
                    TAG,
                    "列目录：$containerPath 读取被取消（多为 ${CONTAINER_LIST_TIMEOUT_MS}ms 超时），按 $fallbackChildName 文件夹兜底进入",
                )
                virtualFallback()
            }
        } else {
            readChain()
        }
        // ── 0.1.64 / 0.1.69：容器读取失败按虚拟子文件夹兜底 ────────────────────
        //
        // `/storage` 失败 ⇒ 显示虚拟 `emulated` 文件夹；`/storage/emulated` 失败 ⇒
        // 显示虚拟 `0` 文件夹。全链路失败或只拿到空列表时都注入这一个可点子目录，
        // 让用户起码能继续进入 / 调回去。有更高权限通道能读到真实内容时原样采用。
        if (container && (result.isFailure || result.valueOrNull.isNullOrEmpty())) {
            PrivilegeLog.warn(
                TAG,
                "列目录：$containerPath 全链路读取失败，按 $fallbackChildName 文件夹兜底进入",
            )
            return@withContext virtualFallback()
        }
        if (result is FileResult.Ok) {
            // 0.1.66：列表来自原生时，`Android/data` / `Android/obb` 的条目权限是
            // 应用 uid 的 FUSE 视角（EACCES → readable=false → 界面画锁）。但只要
            // 更高级通道（Shizuku/Root）可用，这些目录在降级链里是能进去的；
            // 「能访问时不要显示锁」要求把生效可读性写回条目。
            return@withContext FileResult.ok(decorateEffectiveReadability(result.value))
        }
        result
    }

    /**
     * 把「降级链实际能访问」写回条目的 `permissions.readable`，避免行上显示误导性的锁。
     *
     * 只在条目确实被标成不可读目录时才处理；没有特权通道可用时原样返回，
     * 不改变既有权限语义。`Android/data` / `Android/obb` 是 FUSE 专门按应用 uid
     * 屏蔽、而 shell/root 通道能读的子树；Root 可用时其它目录也按可读处理。
     * 这里的判定与 [runChain] 用同一组可用性条件（`shizukuPermission` / `rootAvailable`），
     * 所以不会出现「显示没锁但点了降级链也不试」的分叉。
     */
    private fun decorateEffectiveReadability(entries: List<FileEntry>): List<FileEntry> {
        if (entries.none { it.isDirectory && !it.permissions.readable }) return entries
        val rootAvailable = rootAvailable()
        val shizukuUsable = when (shizukuPermission()) {
            ShizukuAccess.Granted, ShizukuAccess.Pending -> true
            else -> false
        }
        if (!rootAvailable && !shizukuUsable) return entries
        return entries.map { entry ->
            if (!entry.isDirectory || entry.permissions.readable) return@map entry
            val effective = rootAvailable ||
                (shizukuUsable && StoragePaths.isRestrictedAndroidPath(entry.path))
            if (!effective) entry else entry.copy(
                permissions = entry.permissions.copy(readable = true),
            )
        }
    }

    override suspend fun existsAsDirectory(location: FileLocation): Boolean =
        withContext(Dispatchers.IO) {
            // ── 1.6.1：布尔语义必须靠 `canAccess` 区分「确定不存在」与「没权限判断」 ──
            //
            // 旧实现是 `runChain { FileResult.ok(repository.existsAsDirectory(...)) }`：
            // 它把**任何**布尔都包成 `Ok`，于是原生在无权限时返回的 `false`
            // 被当成"确定不是目录"，`runChain` 立刻 `return`，降级链**根本不触发**。
            // 用户看到的就是「点不进一个 Shizuku/Root 明明能读的目录」。
            //
            // 现在：某级没有权限判断（`canAccess == false`）→ 报 `PermissionDenied`，
            // 由 `runChain` 正常降级；有权限 → 它的 `false` 是**确定结论**，停在这一级。
            // 三级都答不出来时退回 `false`（保守，与改动前一致）。
            runBooleanChain(location, "判断目录") { it.existsAsDirectory(location) }
        }

    override fun parentOf(location: FileLocation): FileLocation? =
        // 父目录是**纯路径运算**，与通道无关。用原生实现（三条通道的
        // parentOf 语义完全一致，都是词法父目录）。空降级链没有意义。
        nativeRepo.parentOf(location)

    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> = withContext(Dispatchers.IO) {
        runChain("新建") { repository, _ -> repository.create(parent, name, directory) }
    }

    // ═══════════════════════════════════════════════════════════════════
    // 能力判定 + 删除 / 重命名（0.1.24 t5，**实机发现的真缺陷**）
    // ═══════════════════════════════════════════════════════════════════
    //
    // ## 为什么这三条必须显式覆盖（否则整个长按菜单一个动作都执行不了）
    //
    // `FileRepository` 的 `capabilityOf` / `delete` / `rename` 在**接口**上都有
    // 默认实现，而且默认是**拒绝**（`Capability.DENIED_UNKNOWN` /
    // `FileOperationError.Unsupported`）—— 那是我在 t2 刻意选的保守方向，
    // 依据是「没覆盖就该说不行，而不是假装行」。
    //
    // 但 `HybridFileRepository` 是**用户实际在用的那个仓库**
    // （`BrowserScreen` → `rememberDefaultRepository` → 原生/Shizuku/Root 三级链）。
    // 它没有覆盖这三条，于是能力判定恒为「该通道尚未接入此操作」、
    // 删除/重命名恒为 `Unsupported`。
    //
    // 实机表现（已由 `fileops-engineer` 在模拟器上实测，见 `docs/T5-FILE-UI.md` §7）：
    // 长按悬窗**正常弹出、七项齐全**，但点「复制到右栏」「删除」**全部静默无效**
    // ——菜单关闭、目标文件不存在、logcat 连一条 FileOps 都没有。
    //
    // **这是"默认拒绝"这条正确原则在一个具体实现上的漏接**：
    // 原则没错（未覆盖 ⇒ 拒绝），错在**这个覆盖必须有人写**，而它被漏掉了。
    //
    // ## 三条各自怎么走降级链
    //
    // | 方法 | 走 `runChain`？ | 理由 |
    // |---|---|---|
    // | [capabilityOf] | **否**（逐级问，任一级说"允许"就返回它） | 能力是**信息**不是动作：原生说"不可写"但 Root 可写时，答案该是"可写" —— 与 `isReadable` 的布尔降级同构 |
    // | [delete] | **是** | 破坏性动作，失败即降级（与 `create` 完全同一条链） |
    // | [rename] | **是** | 同上 |
    //
    // `capabilityOf` 不能直接套 `runChain`：那条链的语义是"任一级**成功**就停"，
    // 而"拒绝"也是成功返回（`FileResult.Ok(拒绝的能力)`）。所以这里**逐级问**
    // 并取第一个"允许"，全都拒绝时**返回最保守的那一份**（原生那一级的原因 ——
    // 它通常是用户最可能修好的那一条：去授权）。

    /**
     * 能力判定：逐级询问三个通道，**任一级允许就允许**。
     *
     * 「允许取并集」而不是「取最后一级」：`/storage/emulated/0/Android/data`
     * 在原生通道下不可写、在 Root 下可写 —— 用户的真实能力是**后者**。
     * 若取原生那一级，界面会对一个其实能删的目录不给删除入口。
     *
     * 全都拒绝时返回**第一级（原生）的那份原因**：它通常是用户能动手修的那条
     * （去开「所有文件访问权限」），而 Shizuku/Root 的"未授权"是更大的前置问题。
     */
    override suspend fun capabilityOf(
        location: FileLocation,
        action: FileAction,
        entry: FileEntry?,
    ): Capability = withContext(Dispatchers.IO) {
        val levels = availableLevels()
        var firstDenial: Capability? = null
        for (level in levels) {
            val capability = level.repository.capabilityOf(location, action, entry)
            if (capability.allowed) return@withContext capability
            if (firstDenial == null) firstDenial = capability
        }
        firstDenial ?: Capability.DENIED_UNKNOWN
    }

    /**
     * 删除：走与 [create] **完全同一条**降级链。
     *
     * 破坏性动作的失败要能触发降级（原生没权限删 → Shizuku 删），
     * 否则用户在 `Android/data` 里永远删不掉东西。
     */
    override suspend fun delete(location: FileLocation): FileResult<Unit> =
        deleteUsingChain { it.delete(location) }

    override suspend fun deleteConfirmedDirectory(location: FileLocation): FileResult<Unit> =
        deleteUsingChain { it.deleteConfirmedDirectory(location) }

    // 删除只在权限不足时切换通道。目录非空、条目消失或遍历中断时保留原错误，
    // 避免把部分完成的删除在另一通道重做，或误报成读取失败。
    private suspend fun deleteUsingChain(
        action: suspend (FileRepository) -> FileResult<Unit>,
    ): FileResult<Unit> = withContext(Dispatchers.IO) {
        var failure: FileOperationError = FileOperationError.PermissionDenied
        for (level in availableLevels()) {
            val result = safeCall("删除", level.repository, level.step) { repo, _ -> action(repo) }
            val error = result.errorOrNull ?: return@withContext result
            if (error !is FileOperationError.PermissionDenied && error !is FileOperationError.SystemRestricted &&
                error !is FileOperationError.ChannelConnecting && error !is FileOperationError.NotFound
            ) return@withContext result
            failure = error
            onFallback(level.step, error)
        }
        FileResult.fail(failure)
    }

    /** 重命名：同 [delete]，走同一条降级链。 */
    override suspend fun rename(location: FileLocation, newName: String): FileResult<FileEntry> =
        withContext(Dispatchers.IO) {
            runChain("重命名") { repository, _ -> repository.rename(location, newName) }
        }

    /**
     * 当前可用的通道（按降级链顺序，**与 [runChain] 的判据同一份**）。
     *
     * 抽出来是为了让 [capabilityOf] 的"逐级问"与 [runChain] 的"逐级试"
     * **不可能分叉** —— 两者若各写一遍"哪些级别可用"，就会出现
     * "能力表说能用、实际链不走那一级"（或反过来）这种最难查的错。
     */
    private fun availableLevels(): List<Level> {
        val levels = ArrayList<Level>(3)
        if (rootOnly()) {
            // 「仅使用 Root」：只认 Root，与 `runChain` 的第一个分支一致。
            if (rootAvailable()) levels += Level(rootRepo, HybridStep.ROOT_ONLY)
            return levels
        }
        if (nativeAvailable()) levels += Level(nativeRepo, HybridStep.NATIVE)
        if (shizukuPermission() == ShizukuAccess.Granted) {
            levels += Level(shizukuRepo, HybridStep.SHIZUKU)
        }
        if (rootAvailable()) levels += Level(rootRepo, HybridStep.ROOT)
        return levels
    }

    /** 降级链上的一个可用级别。 */
    private class Level(val repository: FileRepository, val step: HybridStep)

    override fun localPathOf(location: FileLocation): String? =
        // 本地路径也只有原生通道能给出（Shell 通道走的是 shell，没有可用的绝对路径）。
        nativeRepo.localPathOf(location)

    /**
     * 内容口径签名（1.7.1 用户第 ⑤ 条）：**「仅使用 Root」必须改变签名**。
     *
     * 见 [FileRepository.contentSignature] 的说明。这里是它真正必要的一处：
     * `rootOnly` 是一个 lambda，用户拨开开关时**仓库对象不变**（那是刻意的：
     * 重建仓库会清空两栏列表）。所以"同一路径的列表是否还能复用"不能看身份，
     * 只能看签名 —— 而签名必须把这条 lambda 的**当前值**算进去。
     *
     * 同理把 `nativeAvailable` / Shizuku / Root 的可用性也算进去：Shizuku 授权刚被
     * 撤销 / Root 刚不可用时，旧列表是"当时能读到现在读不到"的结果，不该被当成
     * 新口径的答案（否则用户会看着一份"其实已经失效"的列表去点删除）。
     */
    override fun contentSignature(): String = buildString {
        append("hybrid")
        append("|rootOnly=").append(rootOnly())
        append("|native=").append(nativeAvailable())
        append("|shizuku=").append(shizukuPermission())
        append("|root=").append(rootAvailable())
    }

    override suspend fun isReadable(location: FileLocation): Boolean =
        withContext(Dispatchers.IO) {
            // 与 [existsAsDirectory] 同理：`false` 只有在**本通道有权判断**时
            // 才是确定结论；没权限时必须降级，否则 Shizuku/Root 永远轮不到。
            runBooleanChain(location, "判断可读") { it.isReadable(location) }
        }

    /**
     * 递归统计这棵树的总体积（1.7.1 用户第 ⑦ 条）。
     *
     * ## 这条方法存在的**唯一理由**：让大小统计与列目录走**同一条链**
     *
     * 用户原话：
     *
     * > *「还有你没有对这个读取也做授权里的读取顺序（注意开启仅 root 则全部用 root
     * > 读取，反正就是行为完全跟随授权分组里的逻辑）」*
     *
     * 1.7.0 的大小统计在 `core/DirectorySize.kt` 里自己 `File.listFiles()` —— 于是
     * "选 Shizuku"的用户大小走原生、"开仅 Root"的用户大小也走原生。现在它走
     * [runChain]，与 [list] **逐字相同**的降级逻辑：
     *
     * | 设置 | 链 | 大小统计跟着走？ |
     * |---|---|---|
     * | 混合 | 原生 → Shizuku → Root | ✅ 与列表同一条 |
     * | 仅使用 Root | **只走 Root**，失败即统一失败文案 | ✅ 独占 Root |
     *
     * ## 降级判据为什么要"额外"看 `unreadable`
     *
     * `list()` 用 `FileResult` 表达成败，而树统计**可能"成功但读不全"**：
     * 原生能 stat 根目录、却进不去某些子目录（`Android/data`），于是返回
     * `Ok(unreadable = N)` —— 一个下界（界面显示 `>N`）。
     *
     * 若把这种结果当成"原生成功"，降级链会停在第 1 级，用户永远看不到 Shizuku/Root
     * 能算出的真值。因此这里补一条判据：**根目录能读、但有子目录读不了**时，
     * 只要还有更高级别可用，就当作"本通道读不全"继续降级。
     *
     * ⚠️ 1.7.2：`unreadable > 0` 现在**只剩"读不到"一种含义**（上限已取消，
     * 见 `DirectorySizeResult`），所以这条判据比 1.7.1 更准确 —— 那时
     * "条目超上限"也会让 `unreadable` 之外的字段变化，容易把一次正常的截断
     * 误判成通道能力问题。
     */
    override suspend fun statTree(
        location: FileLocation,
        limits: DirectorySizeLimits,
    ): FileResult<DirectorySizeResult> = withContext(Dispatchers.IO) {
        runChain("统计大小") { repository, step ->
            val result = repository.statTree(location, limits)
            if (result.isFailure) {
                // ── 1.7.2 修订：`Unsupported` **不降级** ────────────────────────
                //
                // 伪文件系统（`/proc`、`/sys`…）与网络存储对"递归体积"没有语义：
                // 换一条通道算出来的仍是同一个没有意义的数。降级下去只会白跑
                // 一次 binder 往返 / `su` 冷启动，最后还可能被统一成
                // 「读取失败，请检查授权器设置」—— 一句话把"这条通道不算体积"
                // 说成了"你授权没配好"。
                //
                result
            } else {
                val value = result.valueOrNull!!
                // 「能读、但读不全」：原生没有权限进某些子目录。
                // 只要还有更高级别可用，就把它当成一次失败交给降级链（见上方说明）。
                if (step == HybridStep.NATIVE && value.unreadable > 0 && canFallBackFromNative()) {
                    PrivilegeLog.debug(
                        TAG,
                        "统计大小：原生读不全（跳过了 ${value.unreadable} 个子目录），尝试更高权限通道",
                    )
                    FileResult.fail(FileOperationError.PermissionDenied)
                } else {
                    // 诊断：哪一级给出了最终数字（验收时 `adb logcat -s CUFilesPrivilege:D`
                    // 里应当能直接读到"统计大小 采用 <通道> <路径> <结果>"）。
                    PrivilegeLog.debug(
                        TAG,
                        "统计大小 采用 " + step.label + "：$location " + value.describe(),
                    )
                    result
                }
            }
        }
    }

    /**
     * 原生之后**还有没有**可用的更高级通道（Shizuku / Root）。
     *
     * 只用于 [statTree] 的"读不全就降级"判据 —— 避免在**明明没有** Shizuku / Root 的
     * 设备上把一次正常的部分结果变成统一失败文案（那会让一个已经能显示下界的地方
     * 变成什么都不显示，属于**过度降级**）。
     */
    private fun canFallBackFromNative(): Boolean = when (shizukuPermission()) {
        ShizukuAccess.Granted -> true
        else -> rootAvailable()
    }

    /**
     * 布尔类方法（[existsAsDirectory] / [isReadable]）的降级链。
     *
     * ## 与 [runChain] 的唯一差别
     *
     * [runChain] 的 `call` 已经给出 `FileResult`，失败与否由调用点显式表达；
     * 这里的通道只回一个 `Boolean`，**没法表达"我读不了"**。因此必须补一次
     * [FileRepository.canAccess] 把"没权限"翻译成失败，才谈得上降级。
     *
     * ## 判定表
     *
     * | `canAccess` | 通道回值 | 结果 |
     * |---|---|---|
     * | `true` | `true` | 成功，`true` |
     * | `true` | `false` | 成功，`false`（**确定**不是 / 不可读，停在当前级） |
     * | `false` | — | 失败，降级（"没权限判断"不等于"不存在"） |
     *
     * ## 为什么不要求 `canAccess` 必须在**每次**降级前都问
     *
     * [runChain] 里的 Shizuku / Root 已经各自先问过授权（`shizukuPermission()` /
     * `rootAvailable()`），那两道闸比 `canAccess` 更强（后者对 Shell 通道恒为
     * `true`，没有信息量）。这里只在**通道自己回 `false` 时**才去问，因此
     * 正常路径（能读到）零额外开销。
     */
    private suspend fun runBooleanChain(
        location: FileLocation,
        operation: String,
        call: suspend (FileRepository) -> Boolean,
    ): Boolean {
        val result = runChain(operation) { repository, _ ->
            val value = call(repository)
            if (value) {
                FileResult.ok(true)
            } else if (repository.canAccess(location)) {
                // 有权判断 → 这个 `false` 是关于路径的**确定结论**。
                // 用 `Ok(false)` 让 `runChain` 停在这一级（不再降级）。
                FileResult.ok(false)
            } else {
                // 没权判断 → 结论不可信，必须让降级链继续往下走。
                FileResult.fail(FileOperationError.PermissionDenied)
            }
        }
        // 三级都失败（谁都答不出来）→ 保守返回 false，与改动前同口径。
        return result.valueOrNull ?: false
    }

    /**
     * 走一遍降级链。
     *
     * ## 返回值语义
     *
     * - 任一级成功 → 返回它的结果（**不再继续降级**，即使后面的级别也能读）；
     * - 全部失败 → 返回 [FileResult.fail]，错误是 [FileOperationError.IoFailure]
     *   且 message 恰好是 [ALL_FAILED_MESSAGE]。
     *
     * ## 为什么不把三级的错误拼起来给用户
     *
     * 用户看到「原生：没有访问该目录的权限 / Shizuku：正在连接 / Root：未找到 su」
     * 只会更困惑。他要的是一个**动作**：去检查授权器设置。
     * 三级的细节写进 [PrivilegeLog]（`adb logcat -s CUFilesPrivilege:W` 可查）。
     */
    // Changing the access channel cannot fix an invalid or occupied name. Preserve that result
    // so creation and rename can ask for another name without retrying a privileged write.
    private fun FileResult<*>.nameConflict() = errorOrNull == FileOperationError.AlreadyExists ||
        errorOrNull == FileOperationError.InvalidName

    private suspend fun <T> runChain(
        operation: String,
        call: suspend (FileRepository, HybridStep) -> FileResult<T>,
    ): FileResult<T> {
        // ── 仅用 Root：只走 Root，不降级 ──
        //
        // 用户原话「（开启仅 Root 除外）」。这一档**不**做任何 fallback：
        // 用户明确要求只用 Root，退回 Shizuku 会违背他的意图
        // （他要的就是"别用 Shizuku"，可能因为隐私 / 稳定性）。
        if (rootOnly()) {
            if (!rootAvailable()) {
                PrivilegeLog.warn(TAG, "$operation：仅 Root 模式，但 Root 不可用")
                return FileResult.fail(allFailed())
            }
            val result = safeCall(operation, rootRepo, HybridStep.ROOT_ONLY, call)
            if (result.nameConflict()) return result
            if (result.isFailure) {
                PrivilegeLog.warn(TAG, "$operation：仅 Root 模式失败（不降级）")
                return FileResult.fail(allFailed())
            }
            return result
        }

        // ── 第 1 级：原生 ──
        //
        // 原生是**默认**通道，也是唯一不需要任何授权的。因此它不需要"先查权限
        // 再决定用不用"—— 直接用，失败再说。权限不足的失败会由
        // NativeFileRepository 返回 PermissionDenied，正好触发降级。
        if (nativeAvailable()) {
            val result = safeCall(operation, nativeRepo, HybridStep.NATIVE, call)
            if (result.isOk || result.nameConflict()) return result
            // ── 1.7.2 修订：`Unsupported` 是**结论**，不是"这条通道失败了" ──────
            //
            // `Unsupported` 的语义是"这条操作在这里没有意义"：
            // - 伪文件系统（`/proc`、`/sys`…）的 `st_size` 不是占用空间（实测
            //   `/proc` 我们算 4.47GB，`du` 报 0）；
            // - 网络存储没有"递归列出整棵树"的上界。
            //
            // 换一条通道算出来的仍是同一个没有意义的数，所以**不降级**。更重要的
            // 是：降级到底后 `runChain` 会把全链失败统一成
            // 「读取失败，请检查授权器设置」—— 一句话把"这条通道不算体积"
            // 说成了"你授权没配好"，用户会去点一个永远修不好它的开关。
            if (result.errorOrNull is FileOperationError.Unsupported) {
                PrivilegeLog.debug(
                    TAG,
                    "$operation：该通道不支持（伪文件系统 / 网络存储），不降级",
                )
                return result
            }
            val error = result.errorOrNull ?: FileOperationError.IoFailure(null)
            onFallback(HybridStep.NATIVE, error)
            PrivilegeLog.debug(TAG, "$operation：原生失败（${error.userMessage()}），尝试 Shizuku")
        }

        // ── 第 2 级：Shizuku ──
        //
        // ⚠️ 降级前**先问权限**。这一条是用户明确点出的「注意不要重复授权（尤其是
        // Shizuku）」的落点：
        // - `Granted`（且 explicit）→ 直接用它，**绝不**调 requestGrant；
        // - `Pending` / `Unknown`（explicit == false）→ **跳过**这一级，
        //   因为"问不出来"不等于"没授权"；
        // - `Denied`（explicit）→ 也跳过，因为要用它就必须弹授权窗，
        //   而用户没要求我们在他浏览目录时弹窗。
        when (shizukuPermission()) {
            ShizukuAccess.Granted -> {
                val result = safeCall(operation, shizukuRepo, HybridStep.SHIZUKU, call)
                if (result.isOk || result.nameConflict()) return result
                val error = result.errorOrNull ?: FileOperationError.IoFailure(null)
                onFallback(HybridStep.SHIZUKU, error)
                PrivilegeLog.debug(TAG, "$operation：Shizuku 失败（${error.userMessage()}），尝试 Root")
            }
            ShizukuAccess.Pending -> {
                // 0.1.66：binder 已到、只是 attachApplication 尚未完成（授权结论暂时问不出来）。
                // 这**不是**未授权：真正去试一次 Shizuku 通道，它内部会等 attach 并在失败时
                // 如实返回 ChannelConnecting；绝不调用 requestGrant / 弹授权窗。
                // 旧实现直接跳过，导致冷启动/attach 窗口内 `Android/data` 明明有 Shizuku
                // 也被判成「读取失败」，与用户「按 原生→Shizuku→Root 顺序」的要求不符。
                val result = safeCall(operation, shizukuRepo, HybridStep.SHIZUKU, call)
                if (result.isOk || result.nameConflict()) return result
                val error = result.errorOrNull ?: FileOperationError.IoFailure(null)
                PrivilegeLog.debug(
                    TAG,
                    "$operation：Shizuku 尚在连接（${error.userMessage()}），继续尝试下一级",
                )
            }
            ShizukuAccess.Denied -> {
                PrivilegeLog.debug(TAG, "$operation：Shizuku 未授权，跳过该级（不触发授权窗）")
            }
            ShizukuAccess.Unknown -> {
                PrivilegeLog.debug(TAG, "$operation：Shizuku 授权状态未知，跳过该级（不触发授权窗）")
            }
        }

        // ── 第 3 级：Root ──
        //
        // 同样先探测。`RootAvailabilityCache` 缓存的是「上次 probe 的结论」，
        // **不会**在每次列目录时 fork 一个 `su`（那样每个目录 200~800ms）。
        if (rootAvailable()) {
            val result = safeCall(operation, rootRepo, HybridStep.ROOT, call)
            if (result.isOk || result.nameConflict()) return result
            val error = result.errorOrNull ?: FileOperationError.IoFailure(null)
            onFallback(HybridStep.ROOT, error)
            PrivilegeLog.warn(TAG, "$operation：Root 也失败（${error.userMessage()}），全链路失败")
        } else {
            PrivilegeLog.debug(TAG, "$operation：Root 不可用，跳过该级")
        }

        return FileResult.fail(allFailed())
    }

    /**
     * 调一级通道，并把**任何异常**折成失败结果（0.1.65）。
     *
     * 仓库接口契约是「不抛异常」，但某条真实通道（Shizuku binder / Root 进程 /
     * 原生文件系统）漏 catch 一个运行时异常时，异常会一路冒到 `BrowserState`
     * 并让 `pane.loading` 永远停在 true（界面永久转圈）。
     * 这里兜住后，异常会像普通失败一样触发下一次降级 / 统一错误 / `/storage/emulated`
     * 的 0 文件夹兜底；`CancellationException` 原样传播以保留取消语义。
     */
    private suspend fun <T> safeCall(
        operation: String,
        repository: FileRepository,
        step: HybridStep,
        call: suspend (FileRepository, HybridStep) -> FileResult<T>,
    ): FileResult<T> = try {
        call(repository, step)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        PrivilegeLog.warn(TAG, "$operation：${step.label} 抛异常，按失败处理", t)
        FileResult.fail(FileOperationError.IoFailure(t))
    }

    /** 统一失败：用户原话那一句。 */
    private fun allFailed(): FileOperationError =
        FileOperationError.IoFailure(HybridFailure(ALL_FAILED_MESSAGE))

    private companion object {
        const val TAG = "HybridRepo"

        /** `/storage/emulated` 容器路径的整链预算，超时按 0 文件夹兜底。 */
        const val CONTAINER_LIST_TIMEOUT_MS = 2_000L
    }
}

/** 降级链上的一个级别（诊断 / 回调用）。 */
enum class HybridStep {
    /** 原生通道。 */
    NATIVE,

    /** Shizuku 通道。 */
    SHIZUKU,

    /** Root 通道。 */
    ROOT,

    /** 「仅使用 Root」模式下唯一的一级。 */
    ROOT_ONLY,
    ;

    /** 面向诊断的名称。 */
    val label: String
        get() = when (this) {
            NATIVE -> "原生"
            SHIZUKU -> "Shizuku"
            ROOT -> "Root"
            ROOT_ONLY -> "仅Root"
        }
}

/**
 * Shizuku 的授权结论（**带 explicit 语义**）。
 *
 * 与 `ShizukuPermission` 的区别：那一档把「明确未授权」与「问不出来」合流成
 * `Denied`；本枚举把它们分开，因为降级链对两者的处置**必须**不同
 * （前者跳过、后者也跳过，但原因与日志不同，且后者不该被当成"用户没授权"）。
 */
enum class ShizukuAccess {
    /** 服务端明确答复「已授权」。可以直接用，**不弹窗**。 */
    Granted,

    /** 服务端明确答复「未授权」。用它就得弹窗 —— 降级链里**跳过**。 */
    Denied,

    /** 正在连接（binder 在路上 / attach 未完成）。等一下就好，**跳过**。 */
    Pending,

    /** 问不出来（查询抛异常）。**跳过**，且不当作"未授权"。 */
    Unknown,
}

/**
 * 全链路失败的标记异常。
 *
 * 单独一个类型而不是 `IllegalStateException`：`FileOperationError.IoFailure`
 * 的 `userMessage()` 会拼上 `cause.message`，因此 message 必须**恰好**是
 * 用户要的那句话，不能带任何技术前缀。
 */
class HybridFailure(message: String) : Exception(message)

/**
 * 用户原话的失败文案。
 *
 * 单独成常量是因为**三处**要用它：仓库层（本文件的 `allFailed`）、
 * 设置页的授权分组说明、以及 `docs/T1-REMOTE-STORAGE.md` 的验收记录。
 * 三处各写一遍必然漂移。
 */
const val ALL_FAILED_MESSAGE: String = "读取失败，请检查授权器设置"

/**
 * Root 可用性的**缓存**。
 *
 * ## 为什么必须缓存（性能 + 用户体验）
 *
 * `RootGrantStrategy.probe()` 的实现是**真的跑一次 `su ... id`** —— 在真机上
 * 那意味着一次 IPC 到 root 管理器、可能要 200~800ms，而首次还会弹提权框。
 * 如果每次 `list()` 都 probe：
 * - 进一个目录 800ms 起，完全不可用；
 * - 每次都可能弹提权框（用户会以为软件坏了）。
 *
 * 因此这里缓存「最近一次的结论」，由**设置页每次进入时**（用户要求的
 * 「每次进入设置时刷新检测一遍授权状态」）通过 [refresh] 更新。
 *
 * ## 缓存过期
 *
 * 默认 [TTL_MS] = 60 秒。超过就返回上次结论（**不**自动重新 probe）——
 * 因为自动 probe 会在用户毫无预期时弹提权框。过期只影响"结论新鲜度"，
 * 而真正的授权变化会在下次进设置页时被刷新。
 *
 * ## 单测
 *
 * [setForTest] 直接注入结论，不碰 `su`。
 */
object RootAvailabilityCache {

    /** 结论的有效期（毫秒）。 */
    const val TTL_MS: Long = 60_000L

    @Volatile
    private var available: Boolean = false

    @Volatile
    private var updatedAt: Long = 0L

    /** 最近一次探测结论是否可用（**不会**触发探测）。 */
    val isAvailable: Boolean get() = available

    /** 结论是否已经过期（仅诊断用；[isAvailable] 不看它）。 */
    val isStale: Boolean
        get() = updatedAt == 0L || System.currentTimeMillis() - updatedAt > TTL_MS

    /** 写入一次探测结论（由设置页 / 启动探测调用）。 */
    fun update(available: Boolean) {
        this.available = available
        this.updatedAt = System.currentTimeMillis()
    }

    /**
     * **真的**探测一次并写入缓存。
     *
     * 只在明确需要的地方调（设置页进入、授权页刷新），**不要**在列目录路径上调。
     *
     * @return 探测结论。
     */
    suspend fun refresh(): Boolean {
        val result = try {
            AccessModes.create(GrantMethod.ROOT).probe()
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "Root 探测失败", t)
            GrantAvailability.Unavailable("探测失败：${t.message ?: t::class.java.simpleName}")
        }
        val isAvailable = result is GrantAvailability.Available
        update(isAvailable)
        return isAvailable
    }

    /** 仅供测试：直接设结论。 */
    internal fun setForTest(available: Boolean, atMillis: Long = System.currentTimeMillis()) {
        this.available = available
        this.updatedAt = atMillis
    }

    /** 仅供测试：清空。 */
    internal fun resetForTest() {
        available = false
        updatedAt = 0L
    }

    private const val TAG = "RootAvail"
}

/**
 * 从 `ShizukuShellTransport` 的授权结论映射到 [ShizukuAccess]。
 *
 * 抽成**顶层纯函数**而不是内联在 `HybridFileRepository` 的 lambda 里，是为了
 * 让单测能穷举 3×2 = 6 种组合（三态 × explicit），而不必构造一个真 transport。
 *
 * 判据（与 `ShizukuPermissionDetail` 的语义严格对应）：
 * - `explicit == false` → [ShizukuAccess.Unknown]（**不管** state 是什么，
 *   因为那个 state 是猜出来的）；
 * - `explicit && state == Granted` → [ShizukuAccess.Granted]；
 * - `explicit && state == Pending` → [ShizukuAccess.Pending]（理论上前者不会
 *   同时成立，但保守处理）；
 * - `explicit && state == Denied` → [ShizukuAccess.Denied]。
 */
fun shizukuAccessOf(state: String?, explicit: Boolean): ShizukuAccess {
    if (!explicit) return ShizukuAccess.Unknown
    return when (state) {
        "Granted" -> ShizukuAccess.Granted
        "Pending" -> ShizukuAccess.Pending
        "Denied" -> ShizukuAccess.Denied
        else -> ShizukuAccess.Unknown
    }
}
