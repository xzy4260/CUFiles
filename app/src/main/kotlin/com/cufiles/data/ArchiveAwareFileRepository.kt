package com.cufiles.data

import com.cufiles.core.ArchivePathRef
import com.cufiles.core.ArchivePaths
import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream

/**
 * 0.1.81：给任意 [FileRepository] 增加「压缩包只读浏览」能力的外层仓库。
 *
 * 压缩包在位置层编码为虚拟本地路径（见 [ArchivePaths]），本类只拦截这些虚拟位置：
 * - `list`：读归档目录 → 过滤 / 排序后返回 `FileEntry`；
 * - `capabilityOf`：压缩包内**只允许 COPY / READ_STREAM**，其余动作带原因拒绝；
 * - `statTree` / `existsAsDirectory` / `parentOf`：都按包内结构回答；
 * - 其它真实路径**原样委托**给内层仓库，既有本地 / 远程行为不变。
 *
 * 压缩包写入（新建 / 删除 / 重命名 / 压缩）不在本轮范围，统一返回只读拒绝。
 */
class ArchiveAwareFileRepository(
    private val delegate: FileRepository,
    private val reader: ArchiveReader = ArchiveReader(),
) : FileRepository {

    override suspend fun list(
        location: FileLocation,
        sort: SortOrder,
        filter: ListFilter,
    ): FileResult<List<FileEntry>> {
        val ref = ArchivePaths.parse(location) ?: return delegate.list(location, sort, filter)
        return withContext(Dispatchers.IO) {
            reader.list(ref.archivePath, ref.innerPath).fold(
                onSuccess = { nodes ->
                    val entries = nodes.map { node -> node.toFileEntry(ref) }
                    FileResult.ok(FileSorter.sort(FileFilter.filter(entries, filter), sort))
                },
                onFailure = { FileResult.fail(FileOperationError.IoFailure(it)) },
            )
        }
    }

    override suspend fun existsAsDirectory(location: FileLocation): Boolean {
        val ref = ArchivePaths.parse(location) ?: return delegate.existsAsDirectory(location)
        return withContext(Dispatchers.IO) {
            reader.stat(ref.archivePath, ref.innerPath).getOrNull()?.isDirectory == true
        }
    }

    override fun parentOf(location: FileLocation): FileLocation? {
        ArchivePaths.parse(location)?.let { return ArchivePaths.parentLocation(it) }
        return delegate.parentOf(location)
    }

    override suspend fun create(
        parent: FileLocation,
        name: String,
        directory: Boolean,
    ): FileResult<FileEntry> {
        if (ArchivePaths.isArchiveLocation(parent)) {
            return FileResult.fail(FileOperationError.Unsupported)
        }
        return delegate.create(parent, name, directory)
    }

    override fun localPathOf(location: FileLocation): String? {
        // 虚拟路径不是真实文件系统路径：不能交给外部打开 / 文件传输 launcher 当本地文件。
        if (ArchivePaths.isArchiveLocation(location)) return null
        return delegate.localPathOf(location)
    }

    override suspend fun isReadable(location: FileLocation): Boolean {
        val ref = ArchivePaths.parse(location) ?: return delegate.isReadable(location)
        return withContext(Dispatchers.IO) {
            val result = reader.stat(ref.archivePath, ref.innerPath)
            result.isSuccess && result.getOrNull()?.isDirectory == true
        }
    }

    override suspend fun canAccess(location: FileLocation): Boolean {
        if (ArchivePaths.isArchiveLocation(location)) return true
        return delegate.canAccess(location)
    }

    override suspend fun statTree(
        location: FileLocation,
        limits: DirectorySizeLimits,
    ): FileResult<DirectorySizeResult> {
        val ref = ArchivePaths.parse(location) ?: return delegate.statTree(location, limits)
        return withContext(Dispatchers.IO) {
            reader.treeStats(ref.archivePath, ref.innerPath).fold(
                onSuccess = { stats ->
                    FileResult.ok(
                        DirectorySizeResult(
                            bytes = stats.bytes,
                            files = stats.files,
                            directories = stats.directories,
                            unreadable = 0,
                            rootUnreadable = false,
                        ),
                    )
                },
                onFailure = { FileResult.fail(FileOperationError.IoFailure(it)) },
            )
        }
    }

    override fun contentSignature(): String =
        "ArchiveAware(${delegate.contentSignature()})"

    override suspend fun capabilityOf(
        location: FileLocation,
        action: FileAction,
        entry: FileEntry?,
    ): Capability {
        if (!ArchivePaths.isArchiveLocation(location)) return delegate.capabilityOf(location, action, entry)
        return when (action) {
            FileAction.COPY, FileAction.READ_STREAM -> Capability.allow()
            else -> Capability.deny(
                CapabilityDenial.READ_ONLY,
                "压缩包目前为只读，仅支持读取与复制",
            )
        }
    }

    override suspend fun delete(location: FileLocation): FileResult<Unit> {
        if (ArchivePaths.isArchiveLocation(location)) return FileResult.fail(FileOperationError.Unsupported)
        return delegate.delete(location)
    }

    override suspend fun deleteConfirmedDirectory(location: FileLocation): FileResult<Unit> {
        if (ArchivePaths.isArchiveLocation(location)) return FileResult.fail(FileOperationError.Unsupported)
        return delegate.deleteConfirmedDirectory(location)
    }

    override suspend fun rename(location: FileLocation, newName: String): FileResult<FileEntry> {
        if (ArchivePaths.isArchiveLocation(location)) return FileResult.fail(FileOperationError.Unsupported)
        return delegate.rename(location, newName)
    }

    private fun ArchiveEntryNode.toFileEntry(ref: ArchivePathRef): FileEntry {
        val virtualPath = ArchivePaths.location(ref.archivePath, path).path
        return FileEntry(
            id = virtualPath,
            name = name,
            path = virtualPath,
            isDirectory = isDirectory,
            size = if (isDirectory) -1L else size,
            lastModified = lastModified,
            hidden = name.startsWith("."),
            mimeType = if (isDirectory) null else MimeTypes.of(name),
            permissions = EntryPermissions(
                readable = true,
                writable = false,
                executable = isDirectory,
            ),
            isSymlink = false,
            remote = false,
        )
    }
}

/**
 * 0.1.81：压缩包内的只读 [TransferEndpoint]（供 [FileOperationsLauncher] 解压复制用）。
 *
 * 源路径 / list 返回的节点路径都沿用虚拟压缩包路径（`...archive.zip!:/inner/file`），
 * 因此 [FileTransfer] 的防自身检查、相对路径规划、目录递归扫描、同名跳过、进度统计
 * 全部原样工作；它只负责把 `openRead` 变成解压流。写入相关方法一律明确失败。
 */
class ArchiveTransferEndpoint(
    private val reader: ArchiveReader = ArchiveReader(),
) : TransferEndpoint {

    override val label: String = "压缩包"

    override suspend fun stat(path: String): TransferNode? = withContext(Dispatchers.IO) {
        val ref = ArchivePaths.parse(path) ?: return@withContext null
        reader.stat(ref.archivePath, ref.innerPath).getOrNull()?.let { node ->
            val fileSize = if (node.isDirectory) -1L else {
                reader.entrySize(ref.archivePath, ref.innerPath).getOrNull() ?: node.size
            }
            TransferNode(
                path = ArchivePaths.location(ref.archivePath, ref.innerPath).path,
                name = node.name,
                isDirectory = node.isDirectory,
                size = fileSize,
                isSymlink = false,
            )
        }
    }

    override suspend fun list(path: String): Result<List<TransferNode>> = withContext(Dispatchers.IO) {
        val ref = ArchivePaths.parse(path)
            ?: return@withContext Result.failure(IOException("不是压缩包内位置：$path"))
        reader.list(ref.archivePath, ref.innerPath).map { nodes ->
            nodes.map { node ->
                // 0.1.82：个别条目（单文件 bz2/xz、没有大小记录的 zip 等）在归档树里 size=-1；
                // 目录解压复制靠 list 汇总总字节数，若原样把 -1 交出去总进度会变成 0/未知，
                // 弹窗进度条就永远不动。这里按需解析真实大小（ArchiveReader 有测量缓存）。
                val fileSize = if (node.isDirectory) {
                    -1L
                } else if (node.size >= 0L) {
                    node.size
                } else {
                    reader.entrySize(ref.archivePath, node.path).getOrNull() ?: node.size
                }
                TransferNode(
                    path = ArchivePaths.location(ref.archivePath, node.path).path,
                    name = node.name,
                    isDirectory = node.isDirectory,
                    size = fileSize,
                    isSymlink = false,
                )
            }
        }
    }

    override suspend fun openRead(path: String): Result<InputStream> = withContext(Dispatchers.IO) {
        val ref = ArchivePaths.parse(path)
            ?: return@withContext Result.failure(IOException("不是压缩包内位置：$path"))
        reader.openEntryStream(ref.archivePath, ref.innerPath)
    }

    override suspend fun createDirectory(path: String): Result<Unit> = readOnly()

    override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> = readOnly()

    override suspend fun renameInPlace(from: String, to: String): Result<Unit> = readOnly()

    override suspend fun delete(path: String): Result<Unit> = readOnly()

    private fun readOnly(): Result<Unit> =
        Result.failure(IOException("压缩包目前为只读，仅支持读取与复制"))
}
