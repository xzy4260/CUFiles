package com.cufiles.ui.open

import android.content.Context
import androidx.core.content.FileProvider
import com.cufiles.core.editor.EditorDocumentRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** 仅对无法直接授予只读 URI 的来源建立私有、限额、彼此隔离的临时副本。 */
class CacheRemoteStagingCache(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: RemoteStagingCache.Limits = RemoteStagingCache.Limits(),
    private val readInto: suspend (EditorDocumentRef, (Long) -> Unit, File) -> Long,
) : RemoteStagingCache {

    /** 暂存根目录。 */
    private fun stagingRoot(): File = File(context.cacheDir, DIR_NAME).apply { mkdirs() }

    override suspend fun stage(
        ref: EditorDocumentRef,
        mimeType: String,
        onProgress: (StagedProgress) -> Unit,
    ): StagingResult = withContext(ioDispatcher) {
        stagingLock.withLock {
            val root = stagingRoot()
            sweep(root, System.currentTimeMillis())
            stageDocument(root, ref, limits, onProgress, readInto)
        }
    }

    /** 保留期内的 URI 可能仍在使用。清理和暂存互斥，配额不足时拒绝新请求。 */
    override suspend fun cleanupSweep(now: Long): Long = withContext(ioDispatcher) {
        stagingLock.withLock { sweep(stagingRoot(), now) }
    }

    private fun sweep(root: File, now: Long): Long {
        var freed = 0L
        root.listFiles()?.forEach { f ->
            if (f.isFile && now - f.lastModified() > limits.minRetentionMillis) {
                val len = f.length()
                if (runCatching { f.delete() }.getOrDefault(false)) freed += len
            }
        }
        return freed
    }

    /**
     * 把一个暂存文件变成**可授权的 `content://` URI**。
     *
     * ## 用户原话
     * > *「**不传 `file://`**，不为省事暴露存储根目录」*
     *
     * `FileProvider.getUriForFile` 会：
     * 1. 用 `<paths>` 校验这个文件**在允许的根之内**（不在 ⇒ 抛异常，那正是我们要的）；
     * 2. 生成一个 `content://<authority>/open_staging/<name>` 形式的 URI。
     *
     * **⇒ 然后用 `FLAG_GRANT_READ_URI_PERMISSION` 授权**，
     * 接收方只能读**这一个** URI（"单文件授权"）。
     */
    fun uriFor(file: File): android.net.Uri =
        FileProvider.getUriForFile(context, authority(), file)

    /** FileProvider 的 authority，与 Manifest 里的 `${applicationId}.fileprovider` 一致。 */
    fun authority(): String = "${context.packageName}.fileprovider"

    private companion object {
        val stagingLock = Mutex()
        /** 必须与 `res/xml/file_provider_paths.xml` 的 `path=` 一致。 */
        const val DIR_NAME = "open_staging"
    }
}

private class StagingLimit(val bytes: Long) : IOException()

/** 每次分享产生独立的文件，即便连续打开同一路径也不会改写之前授予的 URI。 */
internal suspend fun stageDocument(root: File, ref: EditorDocumentRef, limits: RemoteStagingCache.Limits,
    onProgress: (StagedProgress) -> Unit,
    readInto: suspend (EditorDocumentRef, (Long) -> Unit, File) -> Long,
): StagingResult {
    val budget = limits.maxTotalBytes - (root.listFiles()?.sumOf { it.length() } ?: 0L)
    val available = minOf(budget, root.usableSpace - 4L * 1024 * 1024).coerceAtLeast(0L)
    val context = currentCoroutineContext()
    val name = ref.displayName.take(64).map { if (it.isLetterOrDigit() || it in "._-") it else '_' }.joinToString("")
    var pending: File? = null
    return try {
        val suffix = ref.displayName.substringAfterLast('.', "").takeIf {
            it.length in 1..16 && it.all(Char::isLetterOrDigit)
        } ?: "bin"
        val target = File.createTempFile("cu-$name-", ".$suffix", root)
        pending = target
        fun checkSize(done: Long) {
            context.ensureActive()
            if (done > limits.maxFileBytes || done > available) throw StagingLimit(done)
        }
        var nextReport = 0L
        val written = readInto(ref, { done ->
            checkSize(done)
            if (done >= nextReport) {
                nextReport = done + 256 * 1024L
                onProgress(StagedProgress(done, -1))
            }
        }, target)
        checkSize(written)
        if (target.length() != written) throw IOException("暂存文件长度不符")
        target.setLastModified(System.currentTimeMillis())
        pending = null
        StagingResult.Staged(target, written)
    } catch (limit: StagingLimit) {
        if (limit.bytes > limits.maxFileBytes) StagingResult.TooLarge(limits.maxFileBytes, limit.bytes)
        else StagingResult.NoSpace(limit.bytes, available)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        StagingResult.Failed(e.message ?: "暂存失败")
    } finally {
        pending?.delete()
    }
}
