package com.cufiles.data.remote

import com.cufiles.data.FileOperationError

/**
 * 一个远程条目（协议层的中立表示）。
 *
 * ## 为什么不用 `FileEntry` 直接穿过协议层
 *
 * `FileEntry` 是**界面模型**：它带 `appPackage`（Android 应用图标）、
 * `childCount`（本地目录的子项数）这类只对本地文件系统有意义的东西。
 * 协议层若直接产出 `FileEntry`，就得在六个客户端里各写一遍
 * `appPackage = null, childCount = null, permissions = …`，而且将来界面模型
 * 一改就要动六处。
 *
 * 这里用最小的 `RemoteEntry`，由 [RemoteFileRepository] **一处**翻译成 `FileEntry`。
 *
 * @property name 条目名（不含路径）。
 * @property path 远程绝对路径（已规整、以 `/` 开头）。
 * @property isDirectory 是否目录。
 * @property size 字节数；目录为 `-1`（与 `FileEntry.size` 的约定一致）。
 * @property lastModified epoch millis；未知为 `0`。
 * @property readable 是否可读（**协议能报就报**，报不了给 `true` —— 见下）。
 * @property writable 是否可写。
 * @property hidden **协议自己报的**隐藏属性（0.1.24 用户第 ② 条）。
 *
 *   ## 为什么它必须是协议字段，而不是"名字以点开头"
 *
 *   六个协议里只有一个能给出"隐藏"这个**元数据**：SMB 的
 *   `FILE_ATTRIBUTE_HIDDEN`（就是 Windows 资源管理器里"隐藏"那个复选框）。
 *   其余五个协议没有隐藏位 —— FTP / SFTP 只有 dotfile 这一个**约定**，
 *   WebDAV / S3 连约定都没有（S3 的 `x-amz-meta-` 是各家自定义，不可移植）。
 *
 *   所以：
 *   - **能报就报真值**（SMB 填它；将来 WebDAV 若遇到 `Win32FileAttributes`
 *     这样的扩展属性也填它）；
 *   - **报不了默认 `false`**，不要在这里假装"名字带点就是隐藏"——
 *     名字是**另一条**判据，两处各判一次会在"名字带点但属性不隐藏"的条目上
 *     给出两个不同答案（谁来解释这个差异？）。合并在
 *     `RemoteFileRepository.isHidden(name, hidden)` **一处**做。

 *
 * ## `readable` / `writable` 的默认值为什么是 `true`
 *
 * FTP 的 `LIST` 输出里没有权限位（`MLSD` 才有 `perm` 字段，但不是所有服务器都支持），
 * S3 的 ListObjects 也没有。这种情况下**报 `true`** 比报 `false` 诚实：
 * 报 `false` 会让界面把整个列表画成灰色的"不可读"，而实际上大部分条目是可读的；
 * 真去读的时候如果失败，会拿到一条明确的错误（那才是准确的信息）。
 *
 * 这与本地通道的 `EntryPermissions.NONE` 口径不同 —— 那里 `stat` 拿得到 mode 位，
 * 报 `false` 是有依据的；这里没有依据。
 */
data class RemoteEntry(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long = -1L,
    val lastModified: Long = 0L,
    val readable: Boolean = true,
    val writable: Boolean = true,
    /** 协议自带隐藏属性（SMB 的 `FILE_ATTRIBUTE_HIDDEN`）。默认 `false`＝协议没提供。 */
    val hidden: Boolean = false,
)

/**
 * 远程操作失败。
 *
 * ## 为什么不复用 `FileOperationError`
 *
 * 那个类型是**本地通道**的错误词汇表：`SystemRestricted` 说的是 FUSE 挡
 * `Android/data`，`ChannelConnecting` 说的是 Shizuku 握手 —— 对一台 FTP 服务器
 * 都没有意义。硬塞进去会让界面文案出现「网络存储读取失败：系统限制：原生通道无法读取
 * 其他应用的数据目录」这种荒谬的组合。
 *
 * 因此协议层有自己的错误类型；[RemoteFileRepository] 负责把它翻译成
 * `FileOperationError.IoFailure(message)`，界面因此**完全不用改**（它只认
 * `FileOperationError`）。
 *
 * @property message 面向用户的中文短句（不含堆栈、不含凭证）。
 */
sealed class RemoteError(message: String) : Exception(message) {

    /** 稳定的用户文案。 */
    val userMessage: String = message

    /**
     * **连不上服务器**（DNS 失败、拒绝连接、超时、TLS 握手失败）。
     *
     * 它与 [Auth] 的区别决定用户该去改什么：改网络/地址 vs 改账号。
     */
    data class Connect(val detail: String) : RemoteError(detail)

    /** **认证失败**（用户名密码错、密钥不被接受、S3 签名不匹配）。 */
    data class Auth(val detail: String) : RemoteError(detail)

    /** 路径不存在 / 不是目录。 */
    data class NotFound(val path: String) : RemoteError("远程路径不存在：$path")

    /** 权限不足（认证成功，但该路径 / 该操作不被允许）。 */
    data class Denied(val detail: String) : RemoteError(detail)

    /** 该协议不支持这个操作（**明确拒绝**，绝不静默失败）。 */
    data class Unsupported(val operation: String, val protocol: RemoteProtocol) :
        RemoteError("${protocol.displayName} 不支持「$operation」")

    /**
     * 其它 I/O 失败（协议层的意外、被服务端断开等）。
     *
     * ## 0.1.24 t18：为什么要带 [cause]
     *
     * 用户原话：*「调试日志保留真正的首个异常」*。
     *
     * 改前这里**只有 message** ⇒ 上层（`RemoteFileRepository` / `OperationResult` 分类）
     * **拿不回原始异常** ⇒ 无法区分这几种**字符串完全相同**的失败：
     *
     * | 真因 | 表面文案 |
     * |---|---|
     * | 我方 `abandon`/取消关掉了通道 | `网络错误：Pipe closed` |
     * | 服务端踢掉了 sftp 子通道 | `网络错误：Pipe closed` |
     * | 真网络断了 | `网络错误：Pipe closed` |
     *
     * ⇒ **`Pipe closed` 在类型上不可区分**，而 UI 会一律说成「网络错误」
     * —— 把人引向查网络，而真因可能在我们自己这边（这正是用户报的那个缺陷）。
     *
     * **带 `cause` 之后**，分类逻辑能看 `cause` 的类型与来源标记
     * （见 `OperationResult` 的四分类与 `SftpPipeClosedClassifier`）。
     *
     * `cause` 有默认值 `null` ⇒ **22 处既有构造点零改动**。
     */
    data class Io(
        val detail: String,
        /**
         * 原始异常（**不进 UI 文案**，只用于分类与调试日志）。
         *
         * ⚠️ 名字是 `original` 而不是 `cause`：`Throwable` 已有 `cause` 成员，
         * 用同名会要求 `override`（而 `override val cause` 在 data class 里
         * 与 `super(message, cause)` 的初始化顺序纠缠）。用独立名字更清楚：
         * **`original` 是"协议层抓到的那个异常"，`throwable.cause` 是 JDK 的链**。
         */
        val original: Throwable? = null,
    ) : RemoteError(detail)

    /**
     * **这一段的预算用完了**（0.1.24 用户第 ① 条：*「网络存储一直转圈」*）。
     *
     * 为什么要单列一类而不是复用 [Connect]：两者的**用户动作完全不同**。
     * [Connect] 是"服务器说连不上"（改地址 / 改端口 / 查网络），
     * 而本类是"服务器没在预算内答话"（重试、或把「连接超时」调大）。
     * 把超时混进 [Connect] 会让跨公网 NAS 的用户去改一个其实正确的地址。
     *
     * @property stage 卡住的那一段（[RemoteStage] 的中文名）。
     * @property budgetMs 那一段的预算。
     */
    data class Timeout(val stage: String, val budgetMs: Long) : RemoteError(
        "「$stage」超时：${budgetMs}ms 内服务器没有响应（可以重试；跨公网 NAS 可把「连接超时」调大）",
    )

    /**
     * 映射到界面层唯一的错误类型。
     *
     * 全部折成 [FileOperationError.IoFailure]，因为它是唯一"携带任意原因"的类型。
     * **不**映射成 `PermissionDenied` —— 那个类型在浏览器里会挂一个「去授权」按钮，
     * 而网络存储的认证问题要去改**这条配置的凭证**，不是系统权限页。
     *
     * ## 为什么用 `RemoteCause` 包一层
     *
     * `IoFailure.userMessage()` 的实现是 `"${errorMessage}：${cause.message}"`，
     * 即它会给 cause 的消息**加前缀「读取目录失败：」**。而我们的 [userMessage]
     * 已经是完整的用户文案（「认证失败：用户名或密码不正确」），再套一层就变成：
     *
     * ```
     * 读取目录失败：认证失败：用户名或密码不正确
     * ```
     *
     * 前缀「读取目录失败」在**新建**失败时是错的（那时根本没在读目录）。
     * 因此这里用 [RemoteCause]（`message` 就是完整文案、`toString` 也只给文案）
     * 承载，`IoFailure` 的 `cause` 字段仍然可查（`is RemoteCause` 能拿回原始
     * [RemoteError] 分类，供 UI 决定是否显示「编辑凭证」按钮）。
     */
    fun toFileError(): FileOperationError = FileOperationError.IoFailure(RemoteCause(this))
}

/**
 * 把 [RemoteError] 包成 `FileOperationError.IoFailure` 的 cause。
 *
 * 存在的唯一理由是**控制 `userMessage()` 的拼接结果**（见 [RemoteError.toFileError]）。
 * `message` 刻意就是完整用户文案，因此 `IoFailure.userMessage()` 得到的是
 * `"读取目录失败：<文案>"` —— 这个前缀是 `FileOperationError` 既有的统一形态，
 * 界面里所有通道（原生 / Shizuku / 网络）都长这样，保持一致比"给网络存储特殊化"更好。
 *
 * UI 若需要区分错误类型（例如给「编辑凭证」按钮），用：
 * ```kotlin
 * (error as? FileOperationError.IoFailure)?.cause as? RemoteCause   // → .error
 * ```
 */
class RemoteCause(val error: RemoteError) : Exception(error.userMessage) {
    override fun toString(): String = error.userMessage
}

/**
 * 一种协议的文件访问客户端。
 *
 * ## 生命周期
 *
 * 一个 [RemoteClient] 实例对应**一次连接**（见 [RemoteConnectionManager] 的说明）。
 * 它**不是**线程安全的：内部通常持有一个 socket / session。
 * 调用方（[RemoteFileRepository]）保证同一实例上的操作串行执行。
 *
 * ## 契约（六个实现都必须遵守）
 *
 * 1. **不抛异常**：所有失败返回 [RemoteError]（`Result.failure`）；
 * 2. **自己切线程**：实现内部用 `withContext(Dispatchers.IO)`；
 * 3. **路径用远程绝对路径**（`/sdcard/Download`），不接受 `ftp://` 前缀；
 * 4. [close] **幂等**且不抛。
 *
 * ## 能力矩阵（哪些操作是真的实现了）
 *
 * | 操作 | FTP | FTPS | SFTP | SMB | WebDAV | S3 |
 * |---|---|---|---|---|---|---|
 * | [list] | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
 * | [stat] | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
 * | [createDirectory] | ✅ | ✅ | ✅ | ✅ | ✅ | ⚠️ 见下 |
 * | [createFile] | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
 * | [delete] | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
 * | [rename] | ✅ | ✅ | ✅ | ✅ | ✅ | ⚠️ 见下 |
 *
 * ⚠️ **S3 的两个例外**（对象存储没有目录，这是协议本质不是偷懒）：
 * - `createDirectory`：S3 的「目录」是零字节对象 + `/` 后缀，能建，但列出来时
 *   要自己从 key 前缀合成（[S3RemoteClient] 已处理）；
 * - `rename`：S3 没有原子 rename，只能 copy + delete。**实现它**（两个请求），
 *   但在文档里标注「非原子：copy 成功、delete 失败时会留下副本」。
 */
interface RemoteClient : AutoCloseable {

    /** 这条连接对应的配置（[RemoteFileRepository] 用它生成 URL 与条目 id）。 */
    val config: RemoteConfig

    /**
     * 建立连接并**验证凭证**。
     *
     * 「验证连接」按钮调的就是它：它必须真的走一次网络往返（登录 / 列一次根目录），
     * 而不是只检查字段是否填全 —— 用户要的是「这个凭证能不能连上」。
     *
     * @return 成功时返回该连接**实际**的根目录（服务器给的，可能被 chroot 到别处）；
     *   失败返回 [RemoteError]。
     */
    suspend fun connect(): Result<String>

    /** 列出 [path] 下的直接子项（**不**排序、**不**过滤，由仓库层统一做）。 */
    suspend fun list(path: String): Result<List<RemoteEntry>>

    /** 查询 [path] 的元数据。 */
    suspend fun stat(path: String): Result<RemoteEntry>

    /** 创建目录。 */
    suspend fun createDirectory(path: String): Result<RemoteEntry>

    /** 创建空文件。 */
    suspend fun createFile(path: String): Result<RemoteEntry>

    /** 删除文件或**空**目录。 */
    suspend fun delete(path: String): Result<Unit>

    /** 重命名 / 移动。 */
    suspend fun rename(from: String, to: String): Result<Unit>

    /**
     * 打开 [path] 的**只读流**（0.1.24 t12）。调用方负责 `close()`。
     *
     * ## 为什么签名是 `Result<InputStream>` 而不是自定义句柄
     *
     * `fileops-engineer` 的 `core/FileTransfer.kt:217` 已经把契约钉成
     * `suspend fun openRead(path: String): Result<InputStream>`，且 `:630` **已经在消费它**。
     * 这里用同一个形状 ⇒ `RemoteTransferEndpoint` 是**纯转发**，不会出现两套读法。
     *
     * 实现内部返回 [RemoteReadStream]（`InputStream` 的子类），它额外提供
     * `size` / `bytesRead` / 幂等 `close()` —— 需要的人可以 `as? RemoteReadStream`。
     *
     * ## 三条实现契约（六个协议都必须遵守）
     *
     * 1. **流式**：绝不整文件读进内存（大文件会 OOM，且用户明确要求）；
     * 2. **`close()` 幂等**，且**只释放本次句柄** —— 绝不能关掉共享连接
     *    （同一条 `RemoteClient` 可能正被另一栏使用）；
     * 3. **失败要分类**：[RemoteError] 的子类型要能区分
     *    认证 / 证书或主机密钥 / 无权限 / 不存在 / 超时 / 取消
     *    —— 界面文案靠它区分"该改凭证"还是"该重试"。
     *
     * ## ⚠️ `size` 的取值纪律（t12，用户最怕的那条）
     *
     * `RemoteReadStream.size` **未知时必须给 `null`**，**不许用 `-1` 或 `0` 顶替**：
     * 上层会把它传给 `writeFile(path, size, body)`（非空 `Long`），
     * 而 `0` 会被当成"空文件"⇒ **写出一个长度为零但报告成功的文件**。
     *
     * **⇒ 本轮 FTP 实现的做法**：先 `stat()` 拿 size；**拿不到就明确失败**
     * （`"无法确定文件大小"`），不走"未知大小流式写到 EOF"那条路
     * —— 那条路要等真的需要它的协议出现时**单独设计**（例如 `writeFileToEof`）。
     *
     * ## 默认实现：**明确拒绝**，不是抽象方法
     *
     * 接口已发布，六个实现 + `FakeRemoteClient` 都要动；做成抽象方法会导致大面积编译失败。
     * 而默认值**必须是"明确的拒绝"**（带协议名），不能是"假成功"
     * —— 与 `capabilityOf` 那次的教训一致。
     *
     * **⚠️ 代价**：漏实现会**静默降级成"该协议不支持读"**。因此配了两条守门测试
     * （`RemoteReadGuardTest`）：六个实现逐个数 `override`，且"不支持"必须给出原因。
     */
    suspend fun openRead(path: String): Result<java.io.InputStream> = Result.failure(
        RemoteError.Unsupported("读取文件内容", config.protocol),
    )

    /**
     * 写入 [path] 的文件内容（0.1.24 t25）。调用方负责关 [body]。
     *
     * ## 为什么它与 `openRead` 同形
     *
     * `fileops-engineer` 的 `core/FileTransfer.kt` 里 `TransferEndpoint.writeFile` 就是
     * `(path: String, size: Long, body: InputStream)`，且 `RemoteTransferEndpoint` 要转发。
     * **⇒ 同一个形状，端点是纯转发，不会出现两套写法。**
     *
     * ## 三条硬要求（六个实现都必须遵守）
     *
     * | # | 要求 | 不遵守的后果 |
     * |---|---|---|
     * | 1 | **流式**（不整文件进内存） | 编辑器文档可达 8 MiB，整读会 OOM |
     * | 2 | **`size` 已知且当真** | 把 `0`/未知当"随便写"⇒ **写出空文件并报成功** |
     * | 3 | **收尾必做**（关流 / 收应答） | 下一个操作错位（与 `retrieveFileStream` 同族，t18 栽过） |
     *
     * **⚠️ `size` 的语义（与 `openRead` 的 `size: Long?` 刻意不同）**：
     * 这里 `size` 是**非空 `Long`**，因为写操作**必须**知道要写多少
     * （否则无法核算"写够了没有"）。`size == 0` 表示**真的写 0 字节**，
     * 而 `size < 0` 是**调用方的编程错误** ⇒ 实现应当**明确拒绝**，
     * 不要静默当 0 处理（那会写出空文件并报成功 —— 用户最怕的形态）。
     *
     * ## 默认实现：**明确拒绝**（与 `openRead` 同一理由）
     *
     * 接口已发布，六个实现 + `FakeRemoteClient` 都要动；做成抽象方法会导致大面积编译失败。
     * 而默认值**必须是"明确的拒绝"**（带协议名），不能是"假成功"。
     *
     * **⚠️ 代价**：漏实现会**静默降级成"该协议不支持写"**。
     * 因此配了两条守门测试（`RemoteWriteGuardTest`）：
     * ① 六个实现逐个数 `override`；② "不支持"必须给出带协议名的原因。
     *
     * **⇒ 未实现的协议应当是"显式 override 拒绝"而不是靠这个默认值** ——
     * 那样守门测试才能区分"漏实现"与"故意不做"。
     */
    suspend fun writeFile(
        path: String,
        size: Long,
        body: java.io.InputStream,
    ): Result<Unit> = Result.failure(
        RemoteError.Unsupported("写入文件内容", config.protocol),
    )

    /**
     * **放弃"本次操作"**，但**不关掉整条连接**（0.1.24 t18 第 4 步）。
     *
     * ## 它修的那个 P0（用户报的 `Pipe closed` 的**主因**）
     *
     * 改前：`RemoteFileRepository` 的 6 处超时收尾都是
     * ```kotlin
     * abandon = { runCatching { client.close() } }        // ← 关**整条连接**
     * ```
     * 而 `client.close()` 对 SFTP 是**一次性断开 channel + jumpSession + session**。
     *
     * ⇒ 于是：
     * ```
     * 左栏列目录超时 ⇒ abandon ⇒ 关掉整个 SftpRemoteClient
     *                        ↓
     * 右栏正在用**同一个 client**（同一配置）⇒ 它的 channel/session 已被关
     *                        ↓
     * 右栏抛 IOException: Pipe closed
     *                        ↓
     * 被翻成「网络错误：Pipe closed」⇒ 用户以为网络坏了
     * ```
     * **⇒ 这正是用户第 5 条约束**：
     * > *「取消一个读取，优先取消该操作的通道，**不得顺手断开另一栏正在使用的整个会话**。」*
     *
     * ## 与 [close] 的分工（这是本方法存在的**唯一**理由）
     *
     * | 方法 | 语义 | 影响范围 | 谁来调 |
     * |---|---|---|---|
     * | [close] | **断开这条连接** | 所有使用者 | 用户显式断开 / 判定连接已死 |
     * | **[abandonOperation]** | **放弃这一次操作** | **只有本次** | 某次操作超时 / 取消 |
     *
     * ## 默认实现：什么都不做
     *
     * 对没有"通道"概念的协议（FTP 的数据连接、WebDAV/S3 的 HTTP 请求），
     * 一次操作就是一次请求，**关连接反而是错的**（FTP 要重新登录）。
     * ⇒ 默认 `{}` 是**正确的保守行为**；`SftpRemoteClient` 覆盖它。
     *
     * **⚠️ 为什么默认不是 `close()`**：那会让"修 SFTP"变成"另外五个协议被误关"。
     * 这与本轮反复那条一致：**默认值必须是安全的那个方向**。
     */
    fun abandonOperation() {
        // 默认：本协议没有"操作级通道"，无需单独放弃（详见 KDoc）。
    }

    /** 关闭连接。幂等、不抛。 */
    override fun close()

    /**
     * 该客户端是否还活着（socket / session 未断）。
     *
     * [RemoteConnectionManager] 靠它判断「后台连接」是否仍然有效。
     * 保守实现：拿不准就返回 `true`（宁可让用户手动取消，也不要凭空断开）。
     */
    fun isAlive(): Boolean = true
}
