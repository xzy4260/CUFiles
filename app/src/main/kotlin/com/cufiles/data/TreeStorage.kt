package com.cufiles.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.database.Cursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.cufiles.core.*
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** The numeric path is a browser alias. It is never a directory on the underlying volume. */
data class TreeRecord(val number: Long, val uri: String, val rootId: String, val original: String, val alias: String = "") {
    val title get() = alias.ifBlank { original }
    val location get() = FileLocation.SafUri(uri, rootId, number, listOf(FileLocation.DocumentStep(rootId, title)))
    fun marker() = FileEntry("tree:$number", number.toString(), location.displayPath, true, -1, 0, false,
        permissions = EntryPermissions(true, false, true), document = location, recordSummary = original)
}

internal fun FileLocation.SafUri.uri(): Uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(treeUri), docId)

internal class TreeStorage private constructor(private val context: Context) {
    private val prefs = context.getSharedPreferences("document-trees", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val current = MutableStateFlow(read())
    val records = current.asStateFlow()

    private fun read(): List<TreeRecord> = runCatching {
        val rows = JSONArray(prefs.getString("trees", "[]"))
        List(rows.length()) { i ->
            val v = rows.getJSONObject(i)
            TreeRecord(v.getLong("id"), v.getString("uri"), v.getString("root"), v.getString("name"), v.optString("alias"))
        }
    }.getOrDefault(emptyList())

    private fun commit(next: List<TreeRecord>, last: Long = prefs.getLong("last", 0)) {
        val data = JSONArray()
        for (r in next) data.put(JSONObject().put("id", r.number).put("uri", r.uri).put("root", r.rootId)
            .put("name", r.original).put("alias", r.alias))
        if (!prefs.edit().putString("trees", data.toString()).putLong("last", last).commit()) throw IOException("无法保存文件夹记录")
        current.value = next
    }

    @Synchronized fun add(uri: Uri, flags: Int): TreeRecord {
        require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) { "系统未返回有效的文件夹" }
        val mode = flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (mode and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0) throw IOException("未获得文件夹读取权限")
        val old = current.value.firstOrNull { it.uri == uri.toString() }
        val previous = resolver.persistedUriPermissions.any { it.uri == uri }
        resolver.takePersistableUriPermission(uri, mode)
        try {
            val id = DocumentsContract.getTreeDocumentId(uri)
            val doc = DocumentsContract.buildDocumentUriUsingTree(uri, id)
            val name = resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE), null, null, null)?.use {
                if (!it.moveToFirst() || it.getString(1) != Document.MIME_TYPE_DIR) throw IOException("所选位置不是可读取的文件夹")
                it.getString(0)?.trim()?.takeIf(String::isNotEmpty)
            } ?: throw IOException("提供方没有返回文件夹名称")
            var number = old?.number ?: (prefs.getLong("last", 0) + 1)
            if (old == null) while (File("/storage/$number").exists()) number++
            val record = TreeRecord(number, uri.toString(), id, name, old?.alias.orEmpty())
            val next = if (old == null) current.value + record else current.value.map { if (it == old) record else it }
            commit(next, maxOf(number, prefs.getLong("last", 0)))
            return record
        } catch (e: Exception) {
            if (!previous) runCatching { resolver.releasePersistableUriPermission(uri, mode) }
            throw e
        }
    }

    @Synchronized fun rename(record: TreeRecord, name: String) {
        val alias = name.trim()
        require(validName(alias)) { "请输入有效的记录名称" }
        require(current.value.any { it.number == record.number }) { "记录已删除" }
        require(current.value.none { it.number != record.number && it.title == alias }) { "已有同名记录" }
        commit(current.value.map { if (it.number == record.number) it.copy(alias = alias) else it })
    }

    @Synchronized fun remove(record: TreeRecord) {
        val next = current.value.filterNot { it.number == record.number }
        if (next.size == current.value.size) return
        commit(next)
        val uri = Uri.parse(record.uri)
        runCatching {
            val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return@runCatching
            val mode = (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
                (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
            resolver.releasePersistableUriPermission(uri, mode)
        }
    }

    fun record(location: FileLocation.SafUri) = current.value.firstOrNull {
        it.number == location.number && it.uri == location.treeUri
    } ?: throw IOException("文件夹记录已删除")

    fun fromPath(path: String): TreeRecord? {
        if (!path.startsWith("/storage/")) return null
        val segment = path.removePrefix("/storage/").substringBefore('/')
        return current.value.firstOrNull { it.number.toString() == segment }
    }

    fun resolve(root: FileLocation.SafUri, names: List<String>): FileLocation.SafUri {
        var folder = root
        for (name in names) {
            val child = children(folder).singleOrNull { it.name == name && it.isDirectory }
                ?: throw IOException("找不到子目录「$name」")
            folder = requireNotNull(child.document)
        }
        return folder
    }

    fun stopped(record: TreeRecord): Boolean {
        val provider = provider(record) ?: return false
        return provider.flags and ApplicationInfo.FLAG_STOPPED != 0
    }

    @Suppress("DEPRECATION")
    private fun provider(record: TreeRecord) = context.packageManager.resolveContentProvider(
        Uri.parse(record.uri).authority ?: "", 0)?.applicationInfo

    fun launchIntent(record: TreeRecord): Intent? = provider(record)?.let {
        if (it.packageName == context.packageName) null
        else context.packageManager.getLaunchIntentForPackage(it.packageName)?.apply {
            // A new task would immediately deliver RESULT_CANCELED before the provider has started.
            flags = flags and Intent.FLAG_ACTIVITY_NEW_TASK.inv()
        }
    }

    fun writable(loc: FileLocation.SafUri): Boolean = resolver.persistedUriPermissions.any {
        it.uri.toString() == loc.treeUri && it.isWritePermission
    }

    private val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)

    private fun Cursor.entry(parent: FileLocation.SafUri): FileEntry {
        val id = getString(getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)) ?: throw IOException("无效的文档标识")
        val name = getString(getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)) ?: throw IOException("文件缺少名称")
        val type = getString(getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE))
        val flags = getColumnIndex(Document.COLUMN_FLAGS).takeIf { it >= 0 }?.let { getInt(it) } ?: 0
        val size = getColumnIndex(Document.COLUMN_SIZE).takeIf { it >= 0 && !isNull(it) }?.let { getLong(it) } ?: -1L
        val modified = getColumnIndex(Document.COLUMN_LAST_MODIFIED).takeIf { it >= 0 }?.let { getLong(it) } ?: 0L
        val directory = type == Document.MIME_TYPE_DIR
        val loc = parent.child(id, name)
        val write = flags and (if (directory) Document.FLAG_DIR_SUPPORTS_CREATE else Document.FLAG_SUPPORTS_WRITE) != 0
        return FileEntry("tree:${parent.number}:$id", name, loc.displayPath, directory,
            if (directory) -1L else size, modified, name.startsWith('.'), type,
            EntryPermissions(true, write, directory), document = loc, documentFlags = flags)
    }

    fun children(loc: FileLocation.SafUri): List<FileEntry> {
        record(loc)
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(Uri.parse(loc.treeUri), loc.docId)
        return resolver.query(uri, projection, null, null, null)?.use { cursor ->
            cursor.extras.getString(DocumentsContract.EXTRA_ERROR)?.let {
                if (it == ProviderUnavailable.MESSAGE) throw ProviderUnavailable()
                throw IOException(it)
            }
            if (cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) throw IOException("提供方正在加载，请稍后重试")
            val seen = loc.trail.mapTo(hashSetOf()) { it.id }
            buildList {
                while (cursor.moveToNext()) {
                    val entry = cursor.entry(loc)
                    if (seen.add(requireNotNull(entry.document).docId) && validName(entry.name)) add(entry)
                }
            }
        } ?: throw ProviderUnavailable()
    }

    fun info(loc: FileLocation.SafUri): FileEntry {
        record(loc)
        return resolver.query(loc.uri(), projection, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) throw IOException("文件已移动或不存在")
            val row = cursor.entry(loc.parent() as? FileLocation.SafUri ?: loc)
            if (loc.isRecord) row.copy(document = loc, path = loc.displayPath) else row
        } ?: throw IOException("无法读取文件信息")
    }

    fun create(parent: FileLocation.SafUri, name: String, directory: Boolean): FileEntry {
        record(parent)
        require(validName(name)) { "名称无效" }
        if (children(parent).any { it.name == name }) throw FileOperationError.AlreadyExists
        val type = if (directory) Document.MIME_TYPE_DIR else MimeTypes.of(name) ?: "application/octet-stream"
        val uri = DocumentsContract.createDocument(resolver, parent.uri(), type, name) ?: throw IOException("提供方拒绝创建")
        return info(parent.child(DocumentsContract.getDocumentId(uri), name))
    }

    fun renameChild(loc: FileLocation.SafUri, name: String): FileEntry {
        val parent = loc.parent() as? FileLocation.SafUri ?: throw IOException("不能重命名授权根目录")
        require(validName(name)) { "名称无效" }
        if (children(parent).any { it.name == name && it.document?.docId != loc.docId }) throw FileOperationError.AlreadyExists
        val uri = DocumentsContract.renameDocument(resolver, loc.uri(), name) ?: throw IOException("文件提供方拒绝重命名")
        val actual = info(parent.child(DocumentsContract.getDocumentId(uri), name))
        if (actual.name != name) throw IOException("提供方未采用新名称")
        return actual
    }

    fun deleteChild(loc: FileLocation.SafUri) {
        val root = record(loc)
        if (loc.isRecord || loc.docId == root.rootId) throw IOException("不能删除授权根目录")
        if (!DocumentsContract.deleteDocument(resolver, loc.uri())) throw IOException("文件提供方拒绝删除")
    }

    fun input(loc: FileLocation.SafUri) = resolver.openInputStream(loc.uri()) ?: throw IOException("无法读取文件")
    fun output(loc: FileLocation.SafUri) = resolver.openOutputStream(loc.uri(), "wt") ?: throw IOException("无法写入文件")

    companion object {
        fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\u0000' !in name
        private var instance: TreeStorage? = null
        @Synchronized fun get(context: Context): TreeStorage = instance ?: TreeStorage(context.applicationContext).also { instance = it }
    }
}

internal class ProviderUnavailable : IOException(MESSAGE) {
    companion object { const val MESSAGE = "文件提供方未响应" }
}

internal class TreeRepository(val trees: TreeStorage, private val delegate: FileRepository) : FileRepository by delegate {
    private suspend fun <T> operation(block: () -> T): FileResult<T> = withContext(Dispatchers.IO) {
        try { FileResult.ok(block()) }
        catch (e: CancellationException) { throw e }
        catch (e: FileOperationError) { FileResult.fail(e) }
        catch (_: SecurityException) { FileResult.fail(FileOperationError.PermissionDenied) }
        catch (e: Exception) { FileResult.fail(FileOperationError.IoFailure(e)) }
    }

    override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter): FileResult<List<FileEntry>> {
        if (location is FileLocation.SafUri) return operation { FileSorter.sort(FileFilter.filter(trees.children(location), filter), sort) }
        val result = delegate.list(location, sort, filter)
        if ((location as? FileLocation.LocalPath)?.path != "/storage" || trees.records.value.isEmpty()) return result
        val real = result.valueOrNull.orEmpty()
        val markers = trees.records.value.map { it.marker() }.filterNot { row -> real.any { it.name == row.name } }
        return FileResult.ok(FileSorter.sort(real + FileFilter.filter(markers, filter), sort))
    }

    override fun parentOf(location: FileLocation) = if (location is FileLocation.SafUri) location.parent() else delegate.parentOf(location)
    override suspend fun existsAsDirectory(location: FileLocation) = if (location is FileLocation.SafUri)
        operation { trees.info(location).isDirectory }.valueOrNull == true else delegate.existsAsDirectory(location)
    override suspend fun canAccess(location: FileLocation) = if (location is FileLocation.SafUri)
        operation { trees.info(location) }.isOk else delegate.canAccess(location)
    override suspend fun isReadable(location: FileLocation) = if (location is FileLocation.SafUri) canAccess(location) else delegate.isReadable(location)
    override suspend fun create(parent: FileLocation, name: String, directory: Boolean) = if (parent is FileLocation.SafUri)
        operation { trees.create(parent, name, directory) } else delegate.create(parent, name, directory)
    override suspend fun rename(location: FileLocation, newName: String) = if (location is FileLocation.SafUri)
        operation { trees.renameChild(location, newName) } else delegate.rename(location, newName)
    override suspend fun delete(location: FileLocation) = if (location is FileLocation.SafUri)
        operation { trees.deleteChild(location) } else delegate.delete(location)
    override suspend fun deleteConfirmedDirectory(location: FileLocation) = if (location is FileLocation.SafUri)
        delete(location) else delegate.deleteConfirmedDirectory(location)

    override suspend fun capabilityOf(location: FileLocation, action: FileAction, entry: FileEntry?): Capability {
        if (location !is FileLocation.SafUri) return delegate.capabilityOf(location, action, entry)
        if (location.isRecord && action !in setOf(FileAction.CREATE, FileAction.WRITE_STREAM)) return Capability.deny(CapabilityDenial.VIRTUAL_ROOT)
        if (action in setOf(FileAction.COPY, FileAction.READ_STREAM)) return Capability.allow()
        val flags = entry?.documentFlags ?: operation { trees.info(location).documentFlags }.valueOrNull ?: return Capability.DENIED_UNKNOWN
        val flag = when (action) {
            FileAction.RENAME -> Document.FLAG_SUPPORTS_RENAME
            FileAction.DELETE, FileAction.MOVE -> Document.FLAG_SUPPORTS_DELETE
            else -> Document.FLAG_DIR_SUPPORTS_CREATE
        }
        return if (flags and flag != 0 && withContext(Dispatchers.IO) { trees.writable(location) }) Capability.allow()
            else Capability.deny(CapabilityDenial.READ_ONLY, "文件提供方未授予此操作权限")
    }
}
