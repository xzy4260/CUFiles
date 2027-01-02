package com.cufiles.data.remote

import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.data.FileOperationError
import com.cufiles.data.FileResult
import java.io.InputStream

/** 将跨栏操作映射到当前存储的文件仓库。读流在关闭前持有会话锁，远端互传使用独立读会话。 */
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

    override val isRemote: Boolean = true
    override val remoteId: String get() = config.id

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

    override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> =
        repository.upload(path, size, body)

    /** A read holds its session gate until close. Never wait for a second gate while retaining the first. */
    suspend fun <T> withTransferReader(block: suspend (RemoteTransferEndpoint) -> T): T {
        val client = RemoteConnectionManager.clientFactory.create(config)
        try {
            val budget = RemoteTimeouts.connectMs(config)
            val root = when (val stage = runStage(RemoteStage.CONNECT, config.id, "建立传输连接", budget,
                client::abandonOperation) { client.connect() }) {
                is StageOutcome.Done -> stage.value.getOrThrow()
                is StageOutcome.TimedOut -> throw RemoteError.Timeout("传输连接", budget)
            }
            val gate = kotlinx.coroutines.sync.Mutex()
            val isolated = RemoteFileRepository(config, { client }, { root }, { gate })
            return block(RemoteTransferEndpoint(config, isolated))
        } finally {
            abandonLater { client.close() }
        }
    }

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
