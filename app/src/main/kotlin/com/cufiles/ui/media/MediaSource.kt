package com.cufiles.ui.media

import android.content.Context
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import androidx.compose.runtime.staticCompositionLocalOf
import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.data.FileEntry
import com.cufiles.data.StoragePaths
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.components.fileKind
import com.cufiles.ui.open.*
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class MediaKind { IMAGE, VIDEO }

/** Nullable values mean the container or decoder did not provide that property. */
data class MediaProperties(
    val width: Int? = null,
    val height: Int? = null,
    val durationMillis: Long? = null,
    val animated: Boolean? = null,
    val tracks: List<MediaTrack> = emptyList(),
)

data class MediaTrack(
    val type: String,
    val mimeType: String?,
    val codecs: String?,
    val language: String?,
    val frameRate: Float?,
    val bitrate: Int?,
    val sampleRate: Int?,
    val channelCount: Int?,
)

/** Stable, read-only document contract. No raw storage credentials, writable path or provider grant. */
class MediaDocument internal constructor(
    val kind: MediaKind,
    val displayName: String,
    val mimeType: String,
    val extension: String,
    val byteSize: Long,
    val lastModifiedMillis: Long?,
    val source: String,
    val properties: MediaProperties = MediaProperties(),
    private val read: () -> InputStream,
) {
    val schemaVersion: Int get() = 1
    internal fun withProperties(value: MediaProperties) = MediaDocument(kind, displayName, mimeType,
        extension, byteSize, lastModifiedMillis, source, value, read)

    /** The stream belongs to the caller. Only open it while this viewer is active. */
    fun openStream(): InputStream = read()
}

/** Local, explicitly registered extensions can supply extra groups in the information sheet. */
data class MediaInfoGroup(val title: String, val fields: Map<String, String>)

interface MediaInfoProvider {
    val id: String
    fun supports(document: MediaDocument): Boolean
    suspend fun inspect(document: MediaDocument): List<MediaInfoGroup>
}

val LocalMediaInfoProviders = staticCompositionLocalOf<List<MediaInfoProvider>> { emptyList() }

internal fun mediaKind(entry: FileEntry): MediaKind? = when {
    entry.isDirectory || entry.linkBroken -> null
    entry.extension.equals("ts", true) && entry.mimeType?.startsWith("video/") == true -> MediaKind.VIDEO
    else -> when (fileKind(entry)) {
        FileKind.IMAGE -> MediaKind.IMAGE
        FileKind.VIDEO -> MediaKind.VIDEO
        else -> null
    }
}

/** Preserve the order visible in the originating pane. Never scan a provider's parent folder. */
class MediaRequest private constructor(
    internal val selected: FileEntry,
    internal val kind: MediaKind,
    internal val entries: List<FileEntry>,
    internal val incoming: IncomingFile? = null,
    internal val info: IncomingInfo? = null,
) {
    companion object {
        internal fun browser(entry: FileEntry, entries: List<FileEntry>, video: Boolean = mediaKind(entry) == MediaKind.VIDEO): MediaRequest {
            val kind = if (video) MediaKind.VIDEO else MediaKind.IMAGE
            // Each encrypted archive member needs its own authorization in the browser.
            val peers = if (ArchivePaths.isArchiveLocation(entry.toLocation()) || mediaKind(entry) != kind) listOf(entry) else entries
            return MediaRequest(entry, kind, peers)
        }

        internal fun external(source: IncomingFile, info: IncomingInfo, video: Boolean) =
            MediaRequest(info.entry, if (video) MediaKind.VIDEO else MediaKind.IMAGE, listOf(info.entry), source, info)
    }

    internal fun playlist(): List<FileEntry> {
        if (entries.size < 2) return listOf(selected)
        val files = entries.filter { !it.linkBroken && mediaKind(it) == kind &&
            (it.id == selected.id || !it.remote || it.size in 1L..com.cufiles.ui.browser.REMOTE_THUMBNAIL_LIMIT) }
        return if (files.any { it.id == selected.id }) files else listOf(selected)
    }
}

internal class PreparedMedia(val file: File?, val document: MediaDocument, val location: String?,
                            val contentUri: Uri? = null)

private fun seekable(context: Context, uri: Uri): Boolean = try {
    context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
        Os.lseek(asset.fileDescriptor, 0, OsConstants.SEEK_CUR) >= 0L
    } == true
} catch (_: Exception) { false }

/** Caller runs on IO and owns any staged file from the moment it is created. */
internal suspend fun prepareMedia(
    context: Context, request: MediaRequest, entry: FileEntry,
    onStaged: (File) -> Unit, onProgress: (Long) -> Unit,
): PreparedMedia {
    val incoming = request.info
    val local = entry.toLocation() as? FileLocation.LocalPath
    val archive = local?.let(ArchivePaths::parse)
    val source = when {
        incoming != null -> incoming.source
        archive != null -> "压缩包"
        entry.remote -> "网络存储"
        else -> "本地存储"
    }
    val input = request.incoming
    if (request.kind == MediaKind.VIDEO && incoming != null && incoming.file == null && input != null &&
        input.uri.scheme == "content" && seekable(context, input.uri)) {
        val doc = MediaDocument(request.kind, entry.name, incoming.format.mime, incoming.format.extension,
            entry.size, entry.lastModified.takeIf { it > 0 }, source, read = input::stream)
        return PreparedMedia(null, doc, null, input.uri)
    }
    val file = when {
        incoming != null -> incoming.file ?: requireNotNull(request.incoming).materialize(incoming, "")
        local != null && archive == null -> File(StoragePaths.canonical(local.path))
        else -> {
            val dir = File(context.cacheDir, "media-viewer").apply { mkdirs() }
            val cutoff = System.currentTimeMillis() - 86_400_000L
            dir.listFiles()?.filter { it.name.startsWith("view-") && it.lastModified() < cutoff }?.forEach { it.delete() }
            val budget = dir.usableSpace - 32L * 1024 * 1024
            if (entry.size > budget) throw FileProblem("缓存空间不足，无法打开此文件")
            val suffix = entry.extension.takeIf { it.length in 1..12 && it.all(Char::isLetterOrDigit) } ?: "bin"
            val target = File.createTempFile("view-", ".$suffix", dir)
            onStaged(target)
            var next = 0L
            copyForDelivery(context, entry.toEditorRef(), entry.size, target) { bytes ->
                if (bytes > budget) throw FileProblem("缓存空间不足")
                if (bytes >= next) { onProgress(bytes); next = bytes + 1024 * 1024 }
            }
            target
        }
    }
    currentCoroutineContext().ensureActive()
    if (!file.isFile || !file.canRead()) throw FileProblem("文件不存在或没有读取权限")
    if (file.length() == 0L) throw FileProblem("文件为空")
    val detected = incoming?.format ?: identifyFile(entry.name, entry.mimeType, null,
        file.inputStream().use { it.prefix(8192) })
    val document = MediaDocument(request.kind, entry.name, detected.mime, detected.extension.lowercase(),
        file.length(), entry.lastModified.takeIf { it > 0 }, source) { file.inputStream() }
    val location = when {
        incoming != null -> incoming.file?.absolutePath
        archive != null -> File(archive.archivePath).name + "/" + archive.innerPath
        entry.remote -> null
        else -> entry.path
    }
    return PreparedMedia(file, document, location)
}
