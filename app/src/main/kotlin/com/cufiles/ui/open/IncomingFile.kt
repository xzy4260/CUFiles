package com.cufiles.ui.open

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.cufiles.core.ArchivePaths
import com.cufiles.data.EntryPermissions
import com.cufiles.data.FileEntry
import com.cufiles.data.StoragePaths
import com.cufiles.ui.picker.PickerRoots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal fun incomingName(raw: String?): String = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
    .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
    .trim().takeUnless { it.isEmpty() || it == "." || it == ".." } ?: "未命名文件"

// Never interpret metadata supplied by another app as a path or as an archive location.
internal fun publicFilePath(path: String): Boolean {
    if (ArchivePaths.MARKER in path || path.split('/').any { it == ".." || it == "." }) return false
    return path.startsWith(StoragePaths.PRIMARY + "/") ||
        Regex("^/storage/[0-9a-fA-F]{4}-[0-9a-fA-F]{4}/.+").matches(path)
}

internal fun incomingError(error: Throwable): String = when (error) {
    is SecurityException -> "没有读取此文件的权限，请从来源应用重新打开"
    is FileNotFoundException -> "文件已被移动、删除，或来源应用没有提供可读内容"
    is FileProblem -> error.message.orEmpty()
    else -> "无法读取文件，请检查来源应用或稍后重试"
}

internal class FileProblem(reason: String) : IOException(reason)

internal fun uniqueCopy(destination: File, displayName: String): File {
    val safe = incomingName(displayName).replace(Regex("[<>:\"|?*]"), "_")
    val suffix = safe.lastIndexOf('.').takeIf { it > 0 && safe.length - it in 2..17 }?.let { safe.substring(it) }.orEmpty()
    val base = safe.removeSuffix(suffix).take(256).toByteArray()
    for (n in 0..9999) {
        val tail = if (n == 0) suffix else " ($n)$suffix"
        val budget = 255 - tail.toByteArray().size
        var end = minOf(base.size, budget)
        // Keep the extension and counter intact without splitting a UTF-8 character.
        while (end < base.size && base[end].toInt() and 0xc0 == 0x80) end--
        val target = File(destination, String(base, 0, end, Charsets.UTF_8) + tail)
        if (target.createNewFile()) return target
    }
    throw FileProblem("目标目录中的同名文件过多")
}

/** The caller owns a newly created file. A failed or cancelled copy must never leave a partial result. */
internal suspend fun writeIncomingCopy(file: File, size: Long, limit: Long = Long.MAX_VALUE, source: () -> InputStream) {
    var done = false
    try {
        currentCoroutineContext().ensureActive()
        val budget = file.parentFile!!.usableSpace - 16L * 1024 * 1024
        if (size > limit) throw FileProblem("文件过大，无法预览")
        if (size > budget) throw FileProblem("可用空间不足，无法准备副本")
        var total = 0L
        source().use { input ->
            file.outputStream().use { out ->
                val block = ByteArray(128 * 1024)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(block)
                    if (n < 0) break
                    if (n == 0) throw IOException()
                    total += n
                    if (total > limit) throw FileProblem("文件过大，无法预览")
                    if (total > budget) throw FileProblem("可用空间不足，无法准备副本")
                    out.write(block, 0, n)
                }
            }
        }
        currentCoroutineContext().ensureActive()
        if (size >= 0 && total != size) throw FileProblem("文件大小已变化，请重新打开")
        done = true
    } finally { if (!done) file.delete() }
}

/** The Activity owns one source. Only tools which require a real path create a private snapshot. */
internal class IncomingFile(private val context: Context, val uri: Uri, val hint: String?, val writeGrant: Boolean) {
    private val lock = Mutex()
    private var snapshot: File? = null
    private var closed = false
    private val content get() = uri.scheme == "content"

    private fun local(): File {
        if (uri.scheme != "file" || !uri.authority.isNullOrEmpty()) throw FileProblem("仅支持本地文件和内容 URI")
        val file = File(StoragePaths.canonical(uri.path ?: throw FileNotFoundException())).canonicalFile
        if (!publicFilePath(file.path)) throw SecurityException()
        if (!file.exists()) throw FileNotFoundException()
        if (!file.isFile) throw FileProblem("此位置不是普通文件")
        if (!file.canRead()) throw SecurityException()
        return file
    }

    fun stream(): InputStream = if (content) context.contentResolver.openInputStream(uri) ?: throw FileNotFoundException()
        else local().inputStream()

    private fun verifiedFile(): File? {
        if (!content) return local()
        // A provider may send a pipe, a slice, or a misleading name. Only a whole, matching descriptor
        // in readable shared storage is a valid way to locate a parent folder.
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { asset ->
                val descriptor = asset.parcelFileDescriptor
                val stat = Os.fstat(descriptor.fileDescriptor)
                if (!OsConstants.S_ISREG(stat.st_mode) || asset.startOffset != 0L ||
                    asset.declaredLength >= 0 && asset.declaredLength != stat.st_size) return@use null
                val file = File(Os.readlink("/proc/self/fd/${descriptor.fd}")).canonicalFile
                if (!publicFilePath(file.path) || !file.isFile || !file.canRead()) return@use null
                val actual = Os.stat(file.path)
                file.takeIf { actual.st_dev == stat.st_dev && actual.st_ino == stat.st_ino }
            }
        }.getOrNull()
    }

    fun describe(): IncomingInfo {
        if (content) {
            val authority = uri.authority ?: throw FileProblem("文件地址缺少来源")
            if (authority.contains('@')) throw SecurityException()
            // An exported activity must never be a proxy for the app's own non-public providers.
            val provider = context.packageManager.resolveContentProvider(authority, 0)
            if (provider?.applicationInfo?.uid == context.applicationInfo.uid && authority != "${context.packageName}.documents") {
                throw SecurityException()
            }
            if (provider?.applicationInfo?.uid != context.applicationInfo.uid &&
                context.checkUriPermission(uri, android.os.Process.myPid(), android.os.Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED && provider?.exported != true) {
                throw SecurityException()
            }
        }
        var label: String? = null
        var bytes: Long? = null
        var modified: Long? = null
        var mime: String? = null
        if (content) {
            val resolver = context.contentResolver
            mime = runCatching { resolver.getType(uri) }.getOrNull()
            val names = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            for (projection in listOf(names, arrayOf(names[0], names[1]), null)) {
                try {
                    resolver.query(uri, projection, null, null, null)?.use { c ->
                        if (!c.moveToFirst()) return@use
                        fun column(name: String) = c.getColumnIndex(name).takeIf { it >= 0 && !c.isNull(it) }
                        label = column(names[0])?.let(c::getString)
                        bytes = column(names[1])?.let(c::getLong)?.takeIf { it >= 0 }
                        modified = column(names[2])?.let(c::getLong)?.takeIf { it > 0 }
                            ?: column("date_modified")?.let(c::getLong)?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000)
                    }
                    if (label != null) break
                } catch (_: Exception) { /* Some providers reject columns they do not implement. */ }
            }
        }
        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) throw FileProblem("这是文件夹，请选择一个文件")
        val file = verifiedFile()
        val name = incomingName(label ?: file?.name ?: uri.lastPathSegment)
        val head = stream().use { it.prefix(64 * 1024) }
        val format = identifyFile(name, mime, hint, head)
        val size = file?.length() ?: bytes ?: if (head.size < 65536) head.size.toLong() else -1L
        val source = if (!content) "本地存储" else runCatching {
            val pm = context.packageManager
            pm.resolveContentProvider(uri.authority!!, 0)?.applicationInfo?.loadLabel(pm)?.toString()
        }.getOrNull() ?: uri.authority.orEmpty()
        val entry = FileEntry(uri.toString(), name, file?.path ?: "/incoming/file", false, size,
            modified ?: file?.lastModified() ?: 0L, name.startsWith('.'), format.mime,
            EntryPermissions(true, file != null && file.canWrite() && (!content || writeGrant), false))
        return IncomingInfo(entry, file, format, source, head)
    }

    suspend fun materialize(info: IncomingInfo, suffix: String = info.format.extension): File = withContext(Dispatchers.IO) {
        val limit = if (info.format.kind == com.cufiles.ui.components.FileKind.FONT) com.cufiles.ui.font.FONT_LIMIT else Long.MAX_VALUE
        if (info.entry.size > limit) throw FileProblem("字体文件超过 128 MiB")
        val local = info.file
        if (local != null && (suffix.isEmpty() || local.extension.equals(suffix, true))) return@withContext local
        lock.withLock {
            if (closed) throw CancellationException()
            snapshot?.takeIf { it.isFile }?.let { return@withLock it }
            val dir = File(context.cacheDir, "incoming").apply { mkdirs() }
            val expired = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
            dir.listFiles()?.filter { it.name.startsWith("view-") && it.lastModified() < expired }?.forEach { it.delete() }
            val ext = suffix.takeIf { it.length in 1..16 && it.all(Char::isLetterOrDigit) } ?: "bin"
            val file = File.createTempFile("view-", ".$ext", dir)
            writeIncomingCopy(file, info.entry.size, limit, ::stream)
            snapshot = file
            file
        }
    }

    suspend fun checksums(): Map<String, String> = withContext(Dispatchers.IO) {
        val digests = listOf("MD5", "SHA-256").associateWith(MessageDigest::getInstance)
        stream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                if (read == 0) throw IOException()
                digests.values.forEach { it.update(buffer, 0, read) }
            }
        }
        digests.mapValues { (_, digest) -> digest.digest().joinToString("") { "%02x".format(it) } }
    }

    suspend fun saveCopy(info: IncomingInfo, archive: Boolean = false, directory: File? = null): File = withContext(Dispatchers.IO) {
        val dir = if (directory == null) {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
        } else {
            val root = PickerRoots.primary(PickerRoots.load(context)) ?: throw FileProblem("无法访问本机存储")
            PickerRoots.writableDirectory(root, directory.path) ?: throw FileProblem("目标目录已失效或不可写，请重新选择")
        }
        val name = if (archive && !com.cufiles.data.ArchiveFormats.isSupportedName(info.entry.name)) {
            info.entry.name + "." + info.format.extension
        } else info.entry.name
        try {
            val target = uniqueCopy(dir, name)
            writeIncomingCopy(target, info.entry.size, source = ::stream)
            target
        } catch (e: FileProblem) { throw e }
        catch (_: IOException) { throw FileProblem("保存失败，请检查源文件、目录权限和可用空间") }
    }

    suspend fun close() = lock.withLock { closed = true; snapshot?.delete(); snapshot = null }
}

internal fun InputStream.prefix(limit: Int): ByteArray {
    val bytes = ByteArray(limit)
    var offset = 0
    while (offset < bytes.size) {
        val n = read(bytes, offset, bytes.size - offset)
        if (n < 0) break
        if (n == 0) throw IOException("无法读取文件头")
        offset += n
    }
    return if (offset == limit) bytes else bytes.copyOf(offset)
}
