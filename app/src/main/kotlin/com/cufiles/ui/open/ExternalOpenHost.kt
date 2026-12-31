package com.cufiles.ui.open

import com.cufiles.core.FileLocation
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.data.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

fun FileEntry.toEditorRef() = EditorDocumentRef(toLocation(), name)

/** Prepare every stream before the single launch. A failed batch must not leak a partial selection. */
class ExternalOpenHost(
    private val opener: ExternalOpener,
    private val staging: RemoteStagingCache,
    private val onProgress: (StagedProgress) -> Unit = {},
) {
    suspend fun openBlocking(ref: EditorDocumentRef, mimeType: String?) = openBatch(listOf(ref), mimeType)

    suspend fun openBatch(refs: List<EditorDocumentRef>, mimeType: String?): OpenAttempt {
        if (refs.isEmpty()) return OpenAttempt.StagingFailed("请先选择文件")
        val mime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val prepared = ArrayList<EditorDocumentRef>()
        val temporary = ArrayList<File>()
        var launched = false
        try {
            for (ref in refs) {
                currentCoroutineContext().ensureActive()
                if (ref.location is FileLocation.SafUri) {
                    prepared += ref
                    continue
                }
                when (val result = staging.stage(ref, mime, onProgress)) {
                    is StagingResult.Staged -> {
                        temporary += result.file
                        prepared += ref.copy(location = FileLocation.LocalPath.of(result.file.absolutePath))
                    }
                    is StagingResult.TooLarge -> return OpenAttempt.StagingTooLarge(result.limit, result.actual)
                    is StagingResult.NoSpace -> return OpenAttempt.StagingFailed(
                        "缓存空间不足，需要 ${result.required} 字节，可用 ${result.available} 字节")
                    is StagingResult.Failed -> return OpenAttempt.StagingFailed("无法准备「${ref.displayName}」：${result.reason}")
                    StagingResult.Cancelled -> return OpenAttempt.StagingFailed("操作已取消")
                }
            }
            currentCoroutineContext().ensureActive()
            val result = if (prepared.size == 1) opener.open(prepared.single(), mime) else opener.openAll(prepared, mime)
            launched = result == OpenAttempt.Launched
            return result
        } finally {
            if (!launched) withContext(NonCancellable + Dispatchers.IO) { temporary.forEach { it.delete() } }
        }
    }
}

private suspend fun copyStream(input: InputStream, output: OutputStream, expected: Long, tick: (Long) -> Unit): Long {
    val context = currentCoroutineContext()
    val block = ByteArray(64 * 1024)
    var bytes = 0L
    while (true) {
        context.ensureActive()
        val count = input.read(block)
        if (count < 0) break
        if (count == 0) throw IOException("读取中断，请重试")
        bytes += count
        tick(bytes)
        output.write(block, 0, count)
    }
    if (expected >= 0 && bytes != expected) throw IOException("文件大小已变化或读取不完整，请刷新后重试")
    return bytes
}

internal suspend fun copyForDelivery(context: android.content.Context, ref: EditorDocumentRef, size: Long,
                                     file: File, tick: (Long) -> Unit): Long {
    val input = when (val loc = ref.location) {
        is FileLocation.LocalPath -> {
            if (com.cufiles.core.ArchivePaths.isArchiveLocation(loc)) {
                com.cufiles.data.ArchiveTransferEndpoint().openRead(loc.path).getOrElse {
                    throw IOException("压缩包条目读取失败，请检查密码及文件完整性")
                }
            } else {
                val local = File(com.cufiles.data.StoragePaths.canonical(loc.path))
                if (!local.isFile || !local.canRead()) throw IOException("文件不存在或没有读取权限")
                local.inputStream()
            }
        }
        is FileLocation.RemotePath -> remoteEndpoint(loc).openRead(loc.path).getOrElse {
            throw IOException("网络文件读取失败，请检查连接和权限")
        }
        is FileLocation.SafUri -> {
            val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(android.net.Uri.parse(loc.treeUri), loc.docId)
            context.contentResolver.openInputStream(uri) ?: throw IOException("文档授权已失效")
        }
    }
    return input.use { source -> file.outputStream().use { copyStream(source, it, size, tick) } }
}

private fun remoteEndpoint(location: FileLocation.RemotePath): TransferEndpoint {
    val config = com.cufiles.data.RemoteStoreStore.stores.value.firstOrNull { it.id == location.configId }
        ?: throw IOException("网络存储配置已失效，请重新连接")
    return com.cufiles.data.remote.RemoteTransferEndpoint.of(config)
        ?: throw IOException("网络存储已断开，请重新连接")
}

internal suspend fun zipFolder(entry: FileEntry, target: File, tick: (Long) -> Unit): Long {
    val location = entry.toLocation()
    val endpoint = when {
        location is FileLocation.RemotePath -> remoteEndpoint(location)
        com.cufiles.core.ArchivePaths.isArchiveLocation(location) -> com.cufiles.data.ArchiveTransferEndpoint()
        else -> com.cufiles.data.LocalTransferEndpoint()
    }
    return writeFolderZip(endpoint, entry, target, tick)
}

internal suspend fun writeFolderZip(endpoint: TransferEndpoint, entry: FileEntry, target: File, tick: (Long) -> Unit): Long {
    var written = 0L
    var count = 0
    val stream = object : FilterOutputStream(target.outputStream().buffered()) {
        override fun write(b: Int) { tick(++written); out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { written += len; tick(written); out.write(b, off, len) }
    }
    stream.use {
        ZipOutputStream(it).use { zip ->
            suspend fun append(node: TransferNode, prefix: String, depth: Int) {
                currentCoroutineContext().ensureActive()
                if (node.isSymlink || node.linkBroken) throw IOException("目录中含符号链接「${node.name}」，请单独选择普通文件")
                if (node.name in setOf("", ".", "..") || node.name.any { c -> c == '/' || c == '\\' || c == '\u0000' }) {
                    throw IOException("文件名无效，无法安全打包")
                }
                if (depth > 128 || ++count > 100_000) throw IOException("目录层级过深或条目过多，请分批分享")
                if (endpoint is com.cufiles.data.LocalTransferEndpoint) {
                    val file = File(com.cufiles.data.StoragePaths.canonical(node.path))
                    if (file.canonicalFile != file.absoluteFile || !(if (node.isDirectory) file.isDirectory else file.isFile)) {
                        throw IOException("「${node.name}」已变化或不是普通文件，请刷新目录")
                    }
                }
                val name = prefix + node.name + if (node.isDirectory) "/" else ""
                val part = ZipEntry(name)
                node.lastModified?.let { time -> if (time > 0) part.time = time }
                zip.putNextEntry(part)
                if (node.isDirectory) {
                    zip.closeEntry()
                    val children = endpoint.list(node.path).getOrElse { throw IOException("无法列出目录「${node.name}」，请检查访问权限和连接") }
                    for (child in children) append(child, name, depth + 1)
                } else {
                    endpoint.openRead(node.path).getOrElse { throw IOException("无法读取「${node.name}」，请检查权限或连接") }
                        .use { source -> copyStream(source, zip, node.size) {} }
                    zip.closeEntry()
                }
            }
            append(TransferNode(entry.path, entry.name, true, isSymlink = entry.isSymlink, lastModified = entry.lastModified), "", 0)
        }
    }
    return written
}
