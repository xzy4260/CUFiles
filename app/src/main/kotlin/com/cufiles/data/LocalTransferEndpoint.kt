package com.cufiles.data

import com.cufiles.core.FileTransfer
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.core.pumpStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * 本地文件系统上的 [TransferEndpoint]（双栏复制/移动的本地一侧）。
 *
 * ## 它为什么独立于 [NativeFileRepository]
 *
 * 仓库接口回答的是"给界面看什么"（带 `FileEntry`、排序、过滤、权限位）；
 * 传输端点回答的是"怎么把字节搬过去"。两者混在一起会让**每个**通道都要同时
 * 实现两套语义，而复制/移动的决策树（跨卷 / 校验 / 删源）只应该写一遍。
 *
 * 因此 `NativeFileRepository` / `RemoteFileRepository` 各自只提供一个**薄适配**
 * （本类 / `RemoteTransferEndpoint`），决策树在 `core.FileTransfer` 里。
 *
 * ## 两条硬约束的落点
 *
 * 1. **隐藏文件必须一起走**：`list()` 用 `listFiles()` 的**完整**结果，
 *    **不看** `Paths.isHidden` —— 隐藏只是显示层（`FileFilter`）的事；
 * 2. **不整文件读进内存**：[writeFile] 用 [pumpStream]，固定 64 KiB 缓冲。
 */
class LocalTransferEndpoint(
    override val label: String = "本地",
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : TransferEndpoint {

    override suspend fun stat(path: String): TransferNode? = withContext(ioDispatcher) {
        val file = File(StoragePaths.canonical(path))
        val exists = try {
            file.exists() || Files.isSymbolicLink(file.toPath())
        } catch (_: Throwable) {
            false
        }
        if (!exists) return@withContext null
        val symlink = isSymlink(file)
        val directory = try {
            file.isDirectory
        } catch (_: SecurityException) {
            false
        }
        TransferNode(
            path = StoragePaths.canonical(path),
            name = file.name,
            isDirectory = directory && !symlink,
            size = if (directory && !symlink) -1L else safeLength(file),
            isSymlink = symlink,
            linkTarget = if (symlink) readLink(file) else null,
            linkBroken = symlink && !safeExists(file),
            lastModified = if (symlink) null else file.lastModified(),
        )
    }

    /**
     * 列出直接子项 —— **完整集合**（含隐藏项）。
     *
     * 这是用户点名的那个坑的落点：界面列表走 `FileFilter.filter(..., showHidden)`
     * 之后只剩可见项，而**传输**必须拿完整集合，否则移动一个含 `.nomedia`
     * 的目录时隐藏文件会留在原地，随后源目录被删 ⇒ 数据丢失。
     */
    override suspend fun list(path: String): Result<List<TransferNode>> = withContext(ioDispatcher) {
        val dir = File(StoragePaths.canonical(path))
        if (!safeIsDirectory(dir)) {
            return@withContext Result.failure(IOException("不是目录：$path"))
        }
        val children = try {
            dir.listFiles()
        } catch (e: SecurityException) {
            return@withContext Result.failure(IOException("没有权限列出 $path"))
        } ?: return@withContext Result.failure(IOException("无法列出 $path"))
        Result.success(
            children.map { child ->
                val symlink = isSymlink(child)
                val directory = safeIsDirectory(child)
                TransferNode(
                    path = StoragePaths.canonical(child.absolutePath),
                    name = child.name,
                    isDirectory = directory && !symlink,
                    size = if (directory && !symlink) -1L else safeLength(child),
                    isSymlink = symlink,
                    linkTarget = if (symlink) readLink(child) else null,
                    linkBroken = symlink && !safeExists(child),
                    lastModified = if (symlink) null else child.lastModified(),
                )
            },
        )
    }

    override suspend fun openRead(path: String): Result<InputStream> = withContext(ioDispatcher) {
        try {
            Result.success(FileInputStream(File(StoragePaths.canonical(path))))
        } catch (e: IOException) {
            Result.failure(e)
        } catch (e: SecurityException) {
            Result.failure(IOException("没有权限读取 $path"))
        }
    }

    override suspend fun createDirectory(path: String): Result<Unit> = withContext(ioDispatcher) {
        val dir = File(StoragePaths.canonical(path))
        if (isSymlink(dir)) return@withContext Result.failure(IOException("目标目录是符号链接：$path"))
        if (safeIsDirectory(dir)) return@withContext Result.success(Unit)
        val created = try {
            dir.mkdirs()
        } catch (_: SecurityException) {
            false
        }
        if (created || safeIsDirectory(dir)) {
            Result.success(Unit)
        } else {
            Result.failure(IOException("无法创建目录：$path"))
        }
    }

    override suspend fun writeFile(path: String, size: Long, body: InputStream): Result<Unit> =
        withContext(ioDispatcher) {
            val target = File(StoragePaths.canonical(path))
            // 父目录不存在时先建：远端传来的相对结构可能跳级（协议侧目录是隐含的）。
            target.parentFile?.let { parent ->
                if (!parent.exists()) parent.mkdirs()
            }
            var created = false
            var complete = false
            try {
                Files.newOutputStream(target.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { output ->
                    created = true
                    val written = pumpStream(
                        input = body,
                        output = output,
                        chunkSize = FileTransfer.DEFAULT_CHUNK_SIZE,
                        // 这里是**端点**而不是作业宿主：进度的消费方在
                        // `FileTransfer`（它按条目/阶段推进），端点只负责搬字节。
                        // 显式写出来是为了让"我不在这里报进度"是一个**决定**，
                        // 而不是一个被默认值兜住的疏漏。
                        onChunk = { _ -> },
                    )
                    if (size >= 0 && written != size) throw IOException("文件长度有变化，已停止复制")
                }
                complete = true
                Result.success(Unit)
            } catch (e: IOException) {
                Result.failure(e)
            } catch (e: SecurityException) {
                Result.failure(IOException("没有权限写入 $path"))
            } finally {
                // 创建失败时目标可能属于另一个任务。只清理本次创建且未完成的文件。
                if (created && !complete) runCatching { target.delete() }
            }
        }

    /**
     * 原地移动（`rename(2)`）。
     *
     * 此入口由同卷判定后调用。使用默认的不替换语义，ATOMIC_MOVE 在目标已存在时可能覆盖。
     */
    override suspend fun renameInPlace(from: String, to: String): Result<Unit> = withContext(ioDispatcher) {
        val source = File(StoragePaths.canonical(from)).toPath()
        val target = File(StoragePaths.canonical(to)).toPath()
        try {
            Files.move(source, target)
            Result.success(Unit)
        } catch (e: IOException) {
            Result.failure(e)
        } catch (e: SecurityException) {
            Result.failure(IOException("没有权限移动 $from"))
        }
    }

    override suspend fun delete(path: String): Result<Unit> = withContext(ioDispatcher) {
        val file = File(StoragePaths.canonical(path))
        val deleted = try {
            // `File.delete()` 对符号链接是 `unlink(2)` —— 删链接本身，不碰目标。
            file.delete()
        } catch (e: SecurityException) {
            false
        }
        if (deleted || !safeExists(file)) {
            Result.success(Unit)
        } else {
            Result.failure(IOException("无法删除：$path"))
        }
    }

    override fun toString(): String = "LocalTransferEndpoint($label)"

    // ---------------- 内部（全部不抛） ----------------

    private fun isSymlink(file: File): Boolean = try {
        Files.isSymbolicLink(file.toPath())
    } catch (_: Throwable) {
        false
    }

    private fun readLink(file: File): String? = try {
        Files.readSymbolicLink(file.toPath()).toString()
    } catch (_: Throwable) {
        null
    }

    private fun safeExists(file: File): Boolean = try {
        file.exists()
    } catch (_: SecurityException) {
        false
    }

    private fun safeIsDirectory(file: File): Boolean = try {
        file.isDirectory
    } catch (_: SecurityException) {
        false
    }

    private fun safeLength(file: File): Long = try {
        file.length()
    } catch (_: SecurityException) {
        -1L
    }
}
