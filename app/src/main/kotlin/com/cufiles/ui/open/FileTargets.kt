package com.cufiles.ui.open

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.core.OpenKind
import com.cufiles.core.Slot
import com.cufiles.core.TextHint
import com.cufiles.core.TextOpenPolicy
import com.cufiles.core.TextSniffer
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.data.ArchiveFormats
import com.cufiles.data.FileEntry
import com.cufiles.data.MimeTypes
import com.cufiles.data.StoragePaths
import com.cufiles.provider.DocumentIds
import com.cufiles.provider.DocumentMime
import com.cufiles.ui.editor.SyntaxLanguage
import com.cufiles.ui.picker.PickerRoots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal fun hasTextHandler(entry: FileEntry): Boolean =
    TextOpenPolicy.decideByName(entry.name, entry.mimeType) == OpenKind.TEXT ||
        TextSniffer.byMetadata(entry.name, entry.mimeType) == TextHint.LikelyText ||
        SyntaxLanguage.fromFileName(entry.name) != SyntaxLanguage.Plain ||
        entry.extension.lowercase() in setOf("txt", "text", "md", "log", "srt", "vtt", "asc")

internal enum class BuiltIn(val title: String) {
    TEXT("文本编辑器"), AUDIO("音乐播放器"), APK("APK 信息"), ARCHIVE("压缩包浏览"),
    IMAGE("图片查看器"), VIDEO("视频播放器"), FONT("字体查看器"),
    BROWSE("在当前栏打开"), OTHER_PANE("在另一栏打开"),
}

internal fun builtIns(entry: FileEntry, format: FileFormat? = null): List<BuiltIn> = buildList {
    if (entry.isDirectory) {
        add(BuiltIn.BROWSE)
        add(BuiltIn.OTHER_PANE)
    } else {
        if (format?.kind == com.cufiles.ui.components.FileKind.FONT ||
            format == null && com.cufiles.ui.font.fontCandidate(entry)) add(BuiltIn.FONT)
        val kind = format?.kind ?: com.cufiles.ui.components.fileKind(entry)
        if (kind == com.cufiles.ui.components.FileKind.IMAGE) add(BuiltIn.IMAGE)
        if (kind == com.cufiles.ui.components.FileKind.VIDEO) add(BuiltIn.VIDEO)
        if (format != null) {
            if (format.apk) add(BuiltIn.APK)
            if (format.archive) add(BuiltIn.ARCHIVE)
        } else {
            if (com.cufiles.data.isApkFile(entry.extension)) add(BuiltIn.APK)
            if (entry.document == null && !entry.remote && !ArchivePaths.isVirtualPath(entry.path) && ArchiveFormats.isSupportedName(entry.name)) add(BuiltIn.ARCHIVE)
        }
        if (format?.kind == com.cufiles.ui.components.FileKind.AUDIO) add(BuiltIn.AUDIO)
        add(BuiltIn.TEXT)
        if (BuiltIn.AUDIO !in this) add(BuiltIn.AUDIO)
        if (entry.extension.equals("ts", true) && BuiltIn.VIDEO !in this) add(BuiltIn.VIDEO)
        if (kind == com.cufiles.ui.components.FileKind.UNKNOWN) {
            add(BuiltIn.IMAGE)
            add(BuiltIn.VIDEO)
        }
    }
}

internal fun fileMime(entry: FileEntry): String {
    val declared = entry.mimeType?.substringBefore(';')?.trim()?.lowercase()
    if (!declared.isNullOrBlank() && '/' in declared && '*' !in declared && declared != DocumentMime.OCTET_STREAM) return declared
    return MimeTypes.of(entry.name)?.lowercase() ?: if (hasTextHandler(entry)) "text/plain" else DocumentMime.OCTET_STREAM
}

internal fun combinedMime(types: List<String>): String {
    val first = types.first()
    if (types.all { it == first }) return first
    val group = first.substringBefore('/')
    return if (types.all { it.substringBefore('/') == group }) "$group/*" else "*/*"
}

/** The list is captured on long press. Later changes of pane or selection cannot retarget a transfer. */
internal class FileRequest(val entries: List<FileEntry>, val slot: Slot?, val sharing: Boolean,
                           val sourceUri: Uri? = null, val incoming: IncomingInfo? = null) {
    init { require(entries.isNotEmpty() && (sharing || entries.size == 1 && slot != null)) }
    init { require(sourceUri == null || !sharing && sourceUri.scheme == "content") }
    val entry = entries.first()
    val title = if (sharing) "分享" else "使用其他应用打开"
    val directory = !sharing && entry.isDirectory && !entry.remote && !entry.isSymlink && !ArchivePaths.isVirtualPath(entry.path)
    val action = when {
        !sharing -> Intent.ACTION_VIEW
        entries.size > 1 -> Intent.ACTION_SEND_MULTIPLE
        else -> Intent.ACTION_SEND
    }
    val types = entries.map {
        when {
            incoming != null -> incoming.format.mime
            directory -> DocumentMime.MIME_TYPE_DIR
            it.isDirectory -> "application/zip"
            else -> fileMime(it)
        }
    }
    val mime = combinedMime(types)
    val zipped = !directory && entries.any { it.isDirectory }
}

internal data class AppTarget(val component: ComponentName, val label: String, val info: ResolveInfo)

private fun FileRequest.intent(uri: Uri): Intent = Intent(action).apply {
    if (sharing) type = mime else setDataAndType(uri, mime)
}

@Suppress("DEPRECATION")
internal suspend fun FileRequest.targets(context: Context): List<AppTarget> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    // Query with the same scheme, authority and MIME as the eventual delivery. No grant or copy here.
    val probe = sourceUri ?: documentUri(context, entry, directory)
        ?: Uri.Builder().scheme("content").authority("${context.packageName}.fileprovider")
            .appendPath("open_staging").appendPath(entry.name).build()
    val matches = pm.queryIntentActivities(intent(probe), PackageManager.MATCH_DEFAULT_ONLY).mapNotNull { info ->
        val a = info.activityInfo ?: return@mapNotNull null
        if (!a.exported || !a.enabled || !a.applicationInfo.enabled || a.packageName == context.packageName ||
            a.applicationInfo.uid == context.applicationInfo.uid ||
            a.packageName == "android" || a.packageName == "com.android.intentresolver" ||
            a.name.endsWith(".ChooserActivity") || a.name.endsWith(".ResolverActivity") ||
            a.permission?.let { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } == true
        ) return@mapNotNull null
        val label = runCatching { info.loadLabel(pm).toString().filterNot(Char::isISOControl).trim().take(80) }
            .getOrNull()?.takeIf { it.isNotBlank() } ?: a.packageName
        AppTarget(ComponentName(a.packageName, a.name), label, info)
    }.distinctBy { it.component }.sortedBy { it.label.lowercase() }
    val repeated = matches.groupingBy { it.label }.eachCount()
    matches.map { app ->
        if (repeated[app.label] == 1) app else app.copy(label = app.label + "\n" + app.component.packageName)
    }
}

/** Reuse the picker's read-only provider for shared storage. No root paths are added to FileProvider. */
private fun documentUri(context: Context, entry: FileEntry, tree: Boolean): Uri? {
    if (entry.document != null || entry.remote || entry.isSymlink || ArchivePaths.isVirtualPath(entry.path) || entry.isDirectory != tree) return null
    val path = StoragePaths.canonical(entry.path)
    val root = PickerRoots.rootOf(PickerRoots.load(context), path) ?: return null
    val id = DocumentIds.encode(root, path) ?: return null
    val authority = "${context.packageName}.documents"
    return if (tree) DocumentsContract.buildTreeDocumentUri(authority, id)
    else DocumentsContract.buildDocumentUri(authority, id)
}

internal class ActivityExternalOpener(
    private val context: Context,
    private val request: FileRequest,
    private val component: ComponentName,
    private val direct: List<Uri?>,
) : ExternalOpener {
    override suspend fun mayHaveNoReceiver(mimeType: String) = request.targets(context).none { it.component == component }

    override suspend fun open(ref: EditorDocumentRef, mimeType: String): OpenAttempt = openAll(listOf(ref), mimeType)

    override suspend fun openAll(refs: List<EditorDocumentRef>, mimeType: String): OpenAttempt {
        val uris = withContext(Dispatchers.IO) {
            refs.mapTo(ArrayList()) { ref ->
                when (val loc = ref.location) {
                    is FileLocation.SafUri -> DocumentsContract.buildDocumentUriUsingTree(Uri.parse(loc.treeUri), loc.docId)
                    is FileLocation.LocalPath -> FileProvider.getUriForFile(context, "${context.packageName}.fileprovider",
                        File(loc.path), ref.displayName)
                    is FileLocation.RemotePath -> throw IOException("网络文件尚未下载完成")
                }
            }
        }
        val staged = uris.iterator()
        return launch(direct.mapTo(ArrayList()) { it ?: staged.next() })
    }

    suspend fun launch(uris: ArrayList<Uri>): OpenAttempt = withContext(Dispatchers.Main.immediate) {
        currentCoroutineContext().ensureActive()
        require(uris.size == request.entries.size && uris.all { it.scheme == "content" })
        val intent = request.intent(uris.first()).apply {
            component = this@ActivityExternalOpener.component
            clipData = ClipData("CUFiles", request.types.distinct().toTypedArray(), ClipData.Item(uris.first())).apply {
                for (i in 1 until uris.size) addItem(ClipData.Item(uris[i]))
            }
            if (request.sharing) {
                if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.first())
                else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (request.directory) addFlags(Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
        }
        try {
            context.startActivity(intent)
            OpenAttempt.Launched
        } catch (_: ActivityNotFoundException) {
            OpenAttempt.NoReceiver
        } catch (_: SecurityException) {
            OpenAttempt.GrantFailed("目标应用拒绝访问，请刷新列表或选择其他应用")
        }
    }
}

internal suspend fun FileRequest.deliver(context: Context, target: AppTarget, progress: (String) -> Unit): String? {
    val byLocation = withContext(Dispatchers.IO) { entries.associateBy { it.toLocation() } }
    val staging = CacheRemoteStagingCache(context.applicationContext, readInto = { ref, tick, file ->
        val item = byLocation.getValue(ref.location)
        if (item.isDirectory) zipFolder(item, file, tick) else copyForDelivery(context, ref, item.size, file, tick)
    })
    return try {
        val direct = withContext(Dispatchers.IO) {
            if (sourceUri != null) listOf(sourceUri) else entries.map { item ->
                currentCoroutineContext().ensureActive()
                val uri = documentUri(context, item, directory)
                if (uri != null) {
                    val file = File(StoragePaths.canonical(item.path))
                    if (!file.exists()) throw FileNotFoundException()
                    val root = PickerRoots.rootOf(PickerRoots.load(context), file.absolutePath)
                    if (root == null || DocumentIds.relativeTo(root, file.canonicalPath) == null) throw SecurityException()
                    if (!file.canRead() || file.isDirectory != item.isDirectory || !item.isDirectory && !file.isFile) {
                        throw SecurityException()
                    }
                }
                uri
            }
        }
        val opener = ActivityExternalOpener(context, this, target.component, direct)
        if (opener.mayHaveNoReceiver(mime)) return "${target.label} 已不可用，请刷新应用列表"
        val host = ExternalOpenHost(opener, staging, onProgress = {
            val label = if (zipped) "正在打包 ZIP" else "正在准备文件"
            progress("$label · ${com.cufiles.data.humanSize(it.bytesDone)}")
        })
        val result = when {
            direct.all { it != null } -> opener.launch(ArrayList(direct.filterNotNull()))
            directory -> return "该目录无法授予其他应用读取权限，可使用分享打包为 ZIP"
            else -> host.openBatch(entries.mapIndexedNotNull { index, item ->
                if (direct[index] != null) return@mapIndexedNotNull null
                val ref = item.toEditorRef()
                if (item.isDirectory) ref.copy(displayName = item.name + ".zip") else ref
            }, mime)
        }
        when (result) {
            OpenAttempt.Launched -> null
            OpenAttempt.NoReceiver -> "${target.label} 已不可用，请选择其他应用"
            is OpenAttempt.GrantFailed -> result.reason
            is OpenAttempt.StagingFailed -> result.reason
            is OpenAttempt.StagingTooLarge -> "临时文件超过 ${com.cufiles.data.humanSize(result.limit)}，请先复制或压缩到本地再试"
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: FileNotFoundException) {
        "文件已被移动或删除，请刷新目录"
    } catch (_: SecurityException) {
        "没有读取权限，请检查存储授权后重试"
    } catch (_: android.os.TransactionTooLargeException) {
        "选择的项目过多，请分批分享或先压缩为一个文件"
    } catch (_: Exception) {
        "无法${if (sharing) "分享" else "打开"}，请检查文件和目标应用后重试"
    }
}
