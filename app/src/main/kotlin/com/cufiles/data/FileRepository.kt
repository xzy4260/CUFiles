package com.cufiles.data

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod

/**
 * 文件系统数据源。UI 只面向这个接口；每个授权通道提供一个实现。
 *
 * 契约（所有实现都必须遵守）：
 * - **不抛异常**：任何失败都以 [FileResult.Failed] 返回；
 * - **自己切线程**：实现内部在 IO 调度器上执行，调用方（UI / 状态机）无需
 *   `withContext(Dispatchers.IO)`；
 * - **list 已应用排序与过滤**：调用方传 [SortOrder] / [ListFilter]，拿到的就是
 *   最终顺序，不需要再排一次。
 */
interface FileRepository {

    /** 列出 [location] 下的直接子项（已应用 [sort] 与 [filter]）。 */
    suspend fun list(
        location: FileLocation,
        sort: SortOrder = SortOrder.DEFAULT,
        filter: ListFilter = ListFilter.DEFAULT,
    ): FileResult<List<FileEntry>>

    /** 判断位置是否存在且为目录。 */
    suspend fun existsAsDirectory(location: FileLocation): Boolean

    /** 该位置的上一级；根目录 / 不支持时返回 `null`。 */
    fun parentOf(location: FileLocation): FileLocation?

    /**
     * 在 [parent] 下创建名为 [name] 的文件夹（[directory] = true）或空文件。
     *
     * @return 创建成功后的条目；失败时返回 [FileOperationError.InvalidName] /
     *   [FileOperationError.AlreadyExists] / [FileOperationError.PermissionDenied] 等。
     */
    suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry>

    /** 把 [location] 解析成仓库能处理的本地绝对路径；不支持时返回 `null`。 */
    fun localPathOf(location: FileLocation): String?

    /**
     * 该位置是否可读（用于导航前的预检）。
     *
     * 缺省实现只判定「存在且是目录」，具体通道可覆盖为更严格的权限判定。
     */
    suspend fun isReadable(location: FileLocation): Boolean = existsAsDirectory(location)

    /**
     * 本通道对 [location] **有没有访问权限**（不代表它存在、也不代表它是目录）。
     *
     * ## 为什么这个方法必须存在（1.6.1 混合读取的第二处硬伤）
     *
     * [existsAsDirectory] / [isReadable] 只返回布尔，**没有"我读不了"这个取值**。
     * 于是 `HybridFileRepository` 拿到一个 `false` 时无法区分两种情况：
     *
     * | 情况 | 真实含义 | 降级链该怎么办 |
     * |---|---|---|
     * | 位置确实不存在 / 不是目录 | 关于路径的**确定结论** | 停在当前级，不要把"不存在"变成"换通道再试" |
     * | 本通道**没有权限**去判断 | 关于通道的**不确定结论** | 必须降级（Shizuku / Root 能给出真答案） |
     *
     * 早先把 `false` 一律当成前者，结果就是「原生没权限 → 说"不是目录" →
     * 降级链不触发 → 用户在一个其实能读的目录上被拒绝进入」。这是用户报的
     * 「Shizuku 取消授权后内部存储读不了」在**布尔方法**上的同一根因。
     *
     * 默认 `true`（= 「我的结论是确定的」）：对不涉及权限的通道（网络存储、
     * 原生实现已经能自行分级的 Shell 通道）保持改动前的语义。
     *
     * **注意**：本方法只判权限，不做 I/O、不起进程、不同步查 binder ——
     * `NativeFileRepository` 的实现是纯读 `Environment` / `checkSelfPermission`
     * 的结果（与 `list` 里那次判定同源）。
     */
    suspend fun canAccess(location: FileLocation): Boolean = true

    /**
     * **递归统计** [location] 这棵树的总体积（1.7.1 用户第 ⑦ 条）。
     *
     * ## 为什么它是 [FileRepository] 的方法（而不是 core 里的一次独立遍历）
     *
     * 1.7.0 的文件夹大小由 `core/DirectorySize.kt` 直接 `java.io.File` 递归 ——
     * 于是"算大小"与"读目录"是**两条互不相干的通道**：选 Shizuku 的用户，列表走
     * Shizuku、大小走原生；开「仅使用 Root」的用户，列表只用 Root、大小仍走原生。
     *
     * 用户原话（1.7.1 第 ⑦ 条）：
     *
     * > *「还有你没有对这个读取也做授权里的读取顺序（注意开启仅 root 则全部用 root
     * > 读取，反正就是行为完全跟随授权分组里的逻辑）」*
     *
     * 把这件事**下沉到仓库接口**之后，通道的选择只发生在 `HybridFileRepository`
     * 一处（与 `list()` 共用同一条 `runChain`）—— 于是"行为完全跟随授权分组"是
     * **结构性**成立的，而不是两处各写一遍碰巧一致。
     *
     * ## 契约
     *
     * - **不抛异常**：读不到 / 通道失败 ⇒ [FileResult.Failed]；
     * - **自己切线程**（与 [list] 同）；
     * - **默认不限条目 / 时间**（1.7.2 用户第 ③ 条）：[limits] 的默认值就是
     *   `Int.MAX_VALUE` / `Long.MAX_VALUE`，只有显式传入的有限值才会提前收工；
     * - **读不到 ⇒ 下界**：有子目录读不了时 `DirectorySizeResult.unreadable > 0`，
     *   界面显示 `>X`（**唯一**触发 `>` 的条件）；
     * - **根目录读不到 ⇒ 没有结果**：返回 [FileResult.Failed]，**不要**编一个 `0B`
     *   （界面此时什么都不显示 —— 用户第 ⑦ 条「读取失败或不读时什么都不显示」）；
     * - **可取消**：调用方协程被取消时抛 `CancellationException`（与 [list] 同）。
     *
     * ## 默认实现
     *
     * 返回 [FileOperationError.Unsupported]，即"这条通道不做递归统计"。会走到它的是
     * 网络存储（`RemoteFileRepository`：递归列出整棵 FTP/S3 树没有语义上的上界）
     * 与占位实现。界面拿到失败 ⇒ 副标题只剩日期。
     *
     * @param location 目标目录。
     * @param limits 遍历上限。
     */
    suspend fun statTree(
        location: FileLocation,
        limits: DirectorySizeLimits = DirectorySizeLimits(),
    ): FileResult<DirectorySizeResult> = FileResult.fail(FileOperationError.Unsupported)

    /**
     * **内容口径签名**：同一份"读出来的内容"在这条通道下是否仍然有效（1.7.1 用户第 ⑤ 条）。
     *
     * ## 它解决的具体问题
     *
     * 用户要求「进入设置然后退出后**不要重新刷新主界面文件**」。修法是把已加载的
     * `entries` 留在进程级（见 `ui/browser/BrowserContentRetention.kt`），页面重建后接管它。
     *
     * 但"接管"必须有一个**判据**：那份列表是在**什么口径**下读出来的？
     * 用户在设置页里可能把「仅使用 Root」拨开、或换了授权通道 —— 那时旧列表是
     * 另一条通道读的，绝不能当成新口径的答案（`Android/data` 在原生下读不到、
     * 在 Root 下读得到，同一路径的**同一份 `entries` 长度都可能不同**）。
     *
     * ## 为什么不是"仓库对象身份"
     *
     * `BrowserScreen` 在路由切换时会整块回收，`rememberDefaultRepository()` 随之重建 ——
     * **仓库对象一定是新的**。用身份判据会让保留形同虚设（每次都 miss）。
     * 所以这里返回的是**口径**（配置），不是身份：同配置重建 ⇒ 签名相同 ⇒ 可以接管。
     *
     * ## 默认实现
     *
     * 用类名（不含 `identityHashCode`）：对"没有可配置口径"的通道（原生 / 占位）足够。
     * 会随配置变化的通道（`HybridFileRepository` 的「仅使用 Root」）必须覆盖它。
     */
    fun contentSignature(): String = this::class.java.simpleName

    // ═══════════════════════════════════════════════════════════════════
    // 文件操作（0.1.24 / T2）：能力判定 + 删除 / 重命名 / 复制 / 移动
    // ═══════════════════════════════════════════════════════════════════

    /**
     * 这个位置**能不能做** [action]（可判定的能力模型）。
     *
     * ## 默认值是**拒绝**，不是允许
     *
     * `Capability.DENIED_UNKNOWN`（原因 = 该通道尚未接入）。这与
     * `canAccess()` 那个遗留的 `= true` 默认值**方向相反**，而且是刻意的：
     *
     * - `canAccess` 的错误默认会让界面**假成功**（菜单画出来、点了才失败）；
     * - 能力模型的错误默认必须让界面**不给入口**，并在需要时说得清为什么。
     *
     * 因此任何没有覆盖本方法的仓库（`UnsupportedFileRepository`、测试里的
     * 假仓库）都自动得到"不行"，而不是"看起来行"。
     *
     * @param location 被操作的位置。
     * @param entry 已知的条目元数据（`null` = 调用方还没列过它，实现可自行 stat）。
     */
    suspend fun capabilityOf(location: FileLocation, action: FileAction, entry: FileEntry? = null): Capability =
        Capability.DENIED_UNKNOWN

    /**
     * 删除 [location]（文件或空目录）。
     *
     * ## 「作用于链接本身」是硬约束
     *
     * 符号链接被删时删的是**链接**，绝不跟随到目标。这条约束由实现保证
     * （本地用 `File.delete()` 而不是 `IOUtils.deleteDirectory`；远端用
     * `unlink` / `rm` 而不是递归删）。确认删除目录内容另走 [deleteConfirmedDirectory]。
     */
    suspend fun delete(location: FileLocation): FileResult<Unit> = FileResult.fail(FileOperationError.Unsupported)

    /** 仅用于用户已确认删除文件夹及其内容。未实现目录遍历的通道仍只删除空目录。 */
    suspend fun deleteConfirmedDirectory(location: FileLocation): FileResult<Unit> = delete(location)

    /**
     * 把 [location] 重命名为 [newName]（同一父目录内）。
     *
     * 名字非法 ⇒ [FileOperationError.InvalidName]；目标已存在 ⇒
     * [FileOperationError.AlreadyExists]（**默认不覆盖**）。
     */
    suspend fun rename(location: FileLocation, newName: String): FileResult<FileEntry> =
        FileResult.fail(FileOperationError.Unsupported)
}

/**
 * 尚未接入的通道使用的占位仓库：所有操作都返回「权限不足」。
 *
 * 它让 Shizuku / Dhizuku / Root 三条通道在未实现时也能拿到一个合法的
 * [FileRepository]，从而 UI 不需要 `null` 分支。
 */
class UnsupportedFileRepository(private val method: GrantMethod) : FileRepository {

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> = FileResult.fail(FileOperationError.PermissionDenied)

    override suspend fun existsAsDirectory(location: FileLocation): Boolean = false

    override fun parentOf(location: FileLocation): FileLocation? = null

    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> = FileResult.fail(FileOperationError.PermissionDenied)

    override fun localPathOf(location: FileLocation): String? = null

    override fun toString(): String = "UnsupportedFileRepository($method)"
}
