package com.cufiles.data.remote

import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileResult
import java.io.InputStream

/**
 * **远端**的传输端点（0.1.24 t12）。
 *
 * ## 为什么必须有它（`core/FileTransfer.kt:29` 的注释一直在等它）
 *
 * `LocalTransferEndpoint.kt:29` 的注释写着：
 * > 「…（本类 / **`RemoteTransferEndpoint`**），决策树在 `core.FileTransfer` 里。」
 *
 * **而这个类一直不存在** ⇒ `TransferEndpoint` 只有本地实现 ⇒
 * `FileTransfer` 的复制/移动引擎**只能处理本地↔本地**。
 * 远端一侧在 `FileOperationsLauncher` 里拿到的 `remoteEndpointOf(...)` 是
 * **`{ null }`（默认值）** ⇒ 远端复制/移动**拿不到端点**。
 *
 * ## `isRemote = true` 是本类**最重要的一行**
 *
 * 它决定 `FileTransfer.safetyCheck` 走哪一套防自身/自身子目录判据：
 *
 * | `isRemote` | 判据 | 适用 |
 * |---|---|---|
 * | `false`（默认） | `PathSafety.assess`：**别名映射** + 符号链接等价 + 段级祖先 | 本地 |
 * | **`true`（本类）** | `PathSafety.assessRemote`：纯前缀比较 | 远程 |
 *
 * **反过来用会丢数据**：把本地的 `/sdcard/parent` 交给"远程纯前缀比较"，
 * 它会认为 `/storage/emulated/0/parent/sub` **不在** `/sdcard/parent` 之内
 * —— 于是"把目录移动进自己的子目录"**被放行**，然后 `deleteTree` 删掉了源，
 * 连同刚拷进去的那一份（实测 4 个条目不可恢复地消失）。
 *
 * ⇒ **这一行错了，方向就是"丢数据"。** 因此有一条专门的守门测试
 * （`RemoteTransferEndpointTest.the remote transfer endpoint reports itself as remote`）。
 *
 * ## 本轮实现范围（**明确的能力边界，不假装**）
 *
 * | 方法 | 本轮 | 说明 |
 * |---|---|---|
 * | `openRead` | ✅ **转发给 `RemoteClient.openRead`** | 支持读 → **"远端→本地"复制打通** |
 * | `list` / `stat` | ✅ 转发 | 复制引擎遍历要用 |
 * | `createDirectory` | ✅ 转发 | 复制到远端要建目录 |
 * | `renameInPlace` | ✅ 转发（同连接内） | 同存储移动首选它（原子、零拷贝） |
 * | `delete` | ✅ 转发（**仅文件 / 空目录**） | 递归删是 `FileTransfer.deleteTree` 的事 |
 * | **`writeFile`** | ❌ **明确拒绝** | 见下 |
 *
 * ### 为什么本轮不做 `writeFile`
 *
 * 用户 P0 的原文是「**读出文件内容**」（读）；「远端按真实能力**写回**」是 P2。
 * 而**"本地→远端"复制**需要 `writeFile` ⇒ **本轮不打通那个方向**。
 *
 * **⇒ 但拒绝必须是"明确的"**（用户要求：不能执行的动作说明原因，不要假成功）：
 * 返回 `Unsupported("写入文件内容", protocol)`，界面会说"该协议暂不支持写入"。
 *
 * **⚠️ 而 `fileops-engineer` 需要知道一件事**（已转达）：
 * **"本地→远端"复制必须在开始传输之前就判"目标不可写"**，
 * 不能在写到一半时才发现 —— 那时目标目录里已有残留文件，而源可能已被部分处理。
 *
 * ## 与闸门的关系
 *
 * 本类的每个方法都转发给 `RemoteFileRepository`（或直接 `RemoteClient`），
 * 因此**串行化由 `RemoteConnection.gate` 保证** —— 本类不另加锁。
 * ⚠️ 唯一的例外是 `openRead`：它的锁**随流的生命周期**释放
 * （见 `RemoteFileRepository.openRead`）。**所以复制大文件期间，
 * 同一条连接上的其它操作会等** —— 这是正确的语义（一条连接一条管道），
 * 代价已写在 `RemoteConnection.gate` 的 KDoc 里。
 */
class RemoteTransferEndpoint(
    /** 这条端点服务的配置（`label` / 日志用）。 */
    val config: RemoteConfig,
    /**
     * 真正的读/列/建/删入口。
     *
     * 用 `RemoteFileRepository` 而不是直接用 `RemoteClient`：
     * 前者已经带上了**超时**（`RemoteStageRunner`）与**串行化**（`gate`），
     * 本类不该绕开它们重写一遍。
     */
    private val repository: RemoteFileRepository,
) : TransferEndpoint {

    /**
     * **必须是 `true`**（见类注释里那张"反过来用会丢数据"的表）。
     *
     * 不是 `= true` 的默认值，而是**显式声明**：让读到这里的人必须看到它。
     */
    override val isRemote: Boolean = true

    /** 诊断名：出现在错误文案与日志里。**不含凭证**（`redacted()` 之后才拼）。 */
    override val label: String =
        "网络存储 · ${config.redacted().displayName}（${config.protocol.displayName}）"

    override suspend fun stat(path: String): TransferNode? =
        repository.statAsNode(path)

    override suspend fun list(path: String): Result<List<TransferNode>> =
        repository.listAsNodes(path)

    override suspend fun openRead(path: String): Result<InputStream> =
        when (val result = repository.openRead(repository.locationOfPath(path))) {
            is FileResult.Ok -> Result.success(result.value)
            is FileResult.Failed -> Result.failure(
                (result.error as? FileOperationError.IoFailure)?.cause ?: result.error,
            )
        }

    override suspend fun createDirectory(path: String): Result<Unit> =
        repository.createDirectoryAt(path)

    /**
     * **本轮明确拒绝**（理由见类注释）。
     *
     * ⚠️ 不能让 `TransferEndpoint` 的默认实现代劳 —— 它若哪天被改成"假成功"，
     * 这里就会静默写坏。**显式拒绝 = 把决定写死在这里。**
     */
    override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> =
        Result.failure(RemoteError.Unsupported("写入文件内容", config.protocol))

    /** 同连接内原地改名（同存储移动的首选路径：原子、零拷贝）。 */
    override suspend fun renameInPlace(from: String, to: String): Result<Unit> =
        repository.renameInPlaceAt(from, to)

    /** 删除**文件或空目录**（递归删非空目录是 `FileTransfer.deleteTree` 的职责）。 */
    override suspend fun delete(path: String): Result<Unit> =
        repository.deleteAt(path)

    /**
     * 从一条 `RemoteConfig` 造端点。
     *
     * 返回 `null` 表示"这条配置现在没有连接" —— **调用方必须按"端点缺失"处理**
     * （`FileOperationsLauncher` 会返回 `Refused` 并给出原因），
     * **不能**悄悄退回本地端点（那会让"复制到远端"变成"复制到本地同名路径"）。
     */
    companion object {
        fun of(config: RemoteConfig): RemoteTransferEndpoint? {
            val connection = RemoteConnectionManager.connectionFor(config.id) ?: return null
            return RemoteTransferEndpoint(
                config = config,
                repository = RemoteFileRepository(
                    config = config,
                    clientProvider = { connection.client },
                    resolvedRootProvider = { connection.root },
                    gateProvider = { connection.gate },
                ),
            )
        }
    }
}
