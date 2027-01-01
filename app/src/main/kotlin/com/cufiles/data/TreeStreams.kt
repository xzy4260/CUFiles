package com.cufiles.data

import android.content.Context
import com.cufiles.core.FileLocation
import com.cufiles.core.TransferEndpoint
import com.cufiles.core.TransferNode
import com.cufiles.core.editor.LocalEditorDocumentIO
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.*

internal fun treeEditor(context: Context): LocalEditorDocumentIO {
    val store = TreeStorage.get(context)
    val target = object : TextSaveTarget {
        override val atomicReplace = false
        override val writable = true
        override suspend fun versionOf(location: FileLocation): String {
            val info = store.info(location as FileLocation.SafUri)
            return "${info.id}:${info.lastModified}:${info.size}"
        }

        override suspend fun save(location: FileLocation, bytes: ByteArray, expectedVersion: String?,
                                  onProgress: (SaveProgress) -> Unit): SaveOutcome {
            if (location !is FileLocation.SafUri || location.isRecord) return SaveOutcome.ReadOnly("目标不是可写文档")
            return try {
                val current = versionOf(location)
                if (expectedVersion != null && expectedVersion != current) return SaveOutcome.Conflict(expectedVersion, current)
                store.output(location).use { it.write(bytes) }
                val written = store.info(location)
                if (written.size >= 0 && written.size != bytes.size.toLong()) throw IOException("提供方写入的文件大小不符")
                SaveOutcome.Saved(versionOf(location), false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { SaveOutcome.Failed("保存失败：${e.message ?: "请检查文件授权"}", true, e) }
        }
    }
    return LocalEditorDocumentIO(saveTarget = target, treeInput = store::input)
}

/** Transfer paths are display names. Resolve them only by walking the granted tree, never as local files. */
internal class TreeEndpoint(private val store: TreeStorage, private val start: FileLocation.SafUri) : TransferEndpoint {
    override val label = "本地存储"
    override val isRemote = true
    private val ids = mutableMapOf(start.displayPath to start)

    private fun locate(path: String): FileLocation.SafUri? {
        ids[path]?.let { return it }
        if (!path.startsWith(start.displayPath + "/")) return null
        val parent = ids[path.substringBeforeLast('/')] ?: return null
        val matches = store.children(parent).filter { it.path == path }
        if (matches.size > 1) throw IOException("文件提供方返回了多个同名条目")
        return matches.singleOrNull()?.document?.also { ids[path] = it }
    }

    private fun node(entry: FileEntry) = TransferNode(entry.path, entry.name, entry.isDirectory, entry.size,
        lastModified = entry.lastModified)
    private fun required(path: String) = locate(path) ?: throw IOException("文档不存在或已移动")
    private suspend fun <T> io(block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try { Result.success(block()) } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
    }
    override suspend fun stat(path: String): TransferNode? = withContext(Dispatchers.IO) {
        locate(path)?.let { node(store.info(it)) }
    }
    override suspend fun list(path: String) = io {
        val parent = required(path)
        store.children(parent).map { entry ->
            val child = requireNotNull(entry.document)
            if (parent.trail.any { it.id == child.docId }) throw IOException("目录中存在循环引用")
            ids[entry.path] = child
            node(entry)
        }
    }
    override suspend fun openRead(path: String) = io { store.input(required(path)) }
    private fun new(path: String, directory: Boolean): FileLocation.SafUri {
        val parent = required(path.substringBeforeLast('/'))
        val entry = store.create(parent, path.substringAfterLast('/'), directory)
        if (entry.path != path) throw IOException("提供方将目标命名为「${entry.name}」")
        return requireNotNull(entry.document).also { ids[path] = it }
    }
    override suspend fun createDirectory(path: String) = io {
        if (locate(path) == null) new(path, true)
        else if (!store.info(required(path)).isDirectory) throw IOException("存在同名文件")
        Unit
    }
    override suspend fun writeFile(path: String, size: Long, body: InputStream) = io {
        val loc = new(path, false)
        try {
            store.output(loc).use { output ->
                val bytes = ByteArray(65536)
                var total = 0L
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = body.read(bytes)
                    if (count < 0) break
                    output.write(bytes, 0, count)
                    total += count
                }
                if (size >= 0 && size != total) throw IOException("传输大小不符")
            }
        } catch (e: Exception) { runCatching { store.deleteChild(loc) }; throw e }
    }
    override suspend fun renameInPlace(from: String, to: String) = Result.failure<Unit>(IOException("不支持跨目录原地移动"))
    override suspend fun delete(path: String) = io { store.deleteChild(required(path)) }
}
