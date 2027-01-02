package com.cufiles.ui.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.cufiles.core.ArchivePaths
import com.cufiles.data.ApkInspector
import com.cufiles.data.FileEntry
import com.cufiles.data.StoragePaths
import com.cufiles.data.isApkFile
import com.cufiles.data.withApkFiles
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.components.fileKind
import com.cufiles.ui.media.imageThumbnail
import com.cufiles.ui.open.copyForDelivery
import com.cufiles.ui.open.toEditorRef
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal const val REMOTE_THUMBNAIL_LIMIT = 2L * 1024 * 1024

internal data class ThumbnailKey(
    val id: String, val path: String, val modified: Long, val bytes: Long, val kind: FileKind, val pixels: Int,
)

internal fun thumbnailKind(entry: FileEntry): FileKind? {
    if (entry.remote && entry.size !in 1L..REMOTE_THUMBNAIL_LIMIT) return null
    if (entry.isDirectory || entry.linkBroken || entry.size == 0L) return null
    return when (val kind = fileKind(entry)) {
        FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO -> kind
        FileKind.PACKAGE -> kind.takeIf { isApkFile(entry.extension) }
        FileKind.DOCUMENT -> kind.takeIf { entry.extension.equals("pdf", true) }
        else -> null
    }
}

/** Shared across panes. Visible rows own their jobs, including cancellation during fast scrolling. */
internal object FileThumbnails {
    private val cache = object : LruCache<ThumbnailKey, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: ThumbnailKey, value: Bitmap) = value.allocationByteCount
    }
    private val slots = Semaphore(2)
    private val locks = Array(32) { Mutex() }
    fun cached(key: ThumbnailKey): Bitmap? = cache.get(key)

    suspend fun load(context: Context, entry: FileEntry, key: ThumbnailKey): Bitmap? = withContext(Dispatchers.IO) {
        locks[key.hashCode() and 31].withLock {
            cached(key) ?: slots.withPermit {
                val frame = try {
                    currentCoroutineContext().ensureActive()
                    read(context, entry, key)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null } catch (_: LinkageError) { null }
                catch (_: OutOfMemoryError) { cache.evictAll(); null }
                catch (_: StackOverflowError) { null }
                currentCoroutineContext().ensureActive()
                frame?.also { cache.put(key, it) }
            }
        }
    }

    private suspend fun read(context: Context, entry: FileEntry, key: ThumbnailKey): Bitmap? {
        var staged: File? = null
        try {
            val file = if (entry.document != null || entry.remote || ArchivePaths.isVirtualPath(entry.path)) {
                // Browsing a directory must not download a movie or unpack a large archive member.
                val limit = if (entry.remote) REMOTE_THUMBNAIL_LIMIT else 16L shl 20
                if (entry.size !in 1..limit) return null
                val tmp = File.createTempFile("thumb-", if (key.kind == FileKind.PACKAGE) ".apk" else ".tmp", context.cacheDir)
                staged = tmp
                copyForDelivery(context, entry.toEditorRef(), entry.size, tmp) { if (it > limit) throw IOException() }
                tmp
            } else File(StoragePaths.canonical(entry.path))
            if (!file.isFile || !file.canRead()) return null
            val ext = entry.extension.lowercase()
            val size = key.pixels
            return when (key.kind) {
                FileKind.PACKAGE -> withApkFiles(file, ext, context.cacheDir, iconOnly = true) {
                    ApkInspector.thumbnail(context, it, size)
                }
                FileKind.IMAGE -> imageThumbnail(file, ext, size)
                FileKind.VIDEO, FileKind.AUDIO -> media(file, size, key.kind == FileKind.VIDEO)
                FileKind.DOCUMENT -> pdf(file, size)
                else -> null
            }
        } finally { staged?.delete() }
    }

    private fun media(file: File, size: Int, video: Boolean): Bitmap? {
        val retriever = MediaMetadataRetriever()
        try {
            file.inputStream().use { retriever.setDataSource(it.fd) }
            if (video) {
                if (Build.VERSION.SDK_INT >= 27) return retriever.getScaledFrameAtTime(-1L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size * 2, size * 2)
                val frame = retriever.frameAtTime ?: return null
                return android.media.ThumbnailUtils.extractThumbnail(frame, size, size)
            }
            val bytes = retriever.embeddedPicture ?: return null
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            opts.inJustDecodeBounds = false
            opts.inSampleSize = Integer.highestOneBit((maxOf(opts.outWidth, opts.outHeight) / size).coerceAtLeast(1))
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } finally { retriever.release() }
    }

    private fun pdf(file: File, size: Int): Bitmap? =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { pdf ->
                if (pdf.pageCount == 0) return null
                pdf.openPage(0).use { page ->
                    val scale = size.toFloat() / maxOf(page.width, page.height).coerceAtLeast(1)
                    Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1),
                        (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also {
                        it.eraseColor(android.graphics.Color.WHITE)
                        page.render(it, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    }
                }
            }
        }
}
