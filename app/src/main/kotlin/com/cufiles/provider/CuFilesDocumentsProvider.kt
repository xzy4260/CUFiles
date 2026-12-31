package com.cufiles.provider

import android.database.Cursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import com.cufiles.R
import java.io.File
import java.io.FileNotFoundException

/**
 * 选择器授予的 content URI 的只读后端。保留 authority、根 ID 和文档 ID 的编码格式。
 * 内部解析根与系统侧栏分开，避免 DocumentsUI 将同一应用的目录和选择动作拼成两段。
 */
class CuFilesDocumentsProvider : DocumentsProvider() {
    private val roots by lazy { DocumentRootsResource.roots(context?.resources, R.xml.documents_provider) }

    override fun onCreate() = true

    override fun queryRoots(projection: Array<out String>?): Cursor = SafCursors.rootCursor(projection)

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val doc = resolveOrThrow(documentId)
        return SafCursors.documentCursor(projection).apply {
            SafCursors.addDocument(this, documentId, doc.displayName, File(doc.absolute))
        }
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val parent = resolveOrThrow(parentDocumentId)
        val directory = File(parent.absolute)
        val children = directory.listFiles() ?: throw FileNotFoundException("无法读取目录：${parent.displayName}")
        val cursor = SafCursors.documentCursor(projection)
        // 预取一次目录类型，排序比较期间不反复调用文件系统。
        val sorted = children.map { it to it.isDirectory }.sortedWith(
            compareBy<Pair<File, Boolean>> { !it.second }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first.name },
        )
        for ((file, directoryEntry) in sorted) {
            val id = DocumentIds.encode(parent.root, file.absolutePath) ?: continue
            SafCursors.addDocument(cursor, id, file.name, file, directoryEntry)
        }
        return cursor
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        if (mode != "r") throw FileNotFoundException("选择器仅支持只读打开")
        val doc = resolveOrThrow(documentId)
        val file = File(doc.absolute)
        if (!file.isFile) throw FileNotFoundException("无法作为文件打开：${doc.displayName}")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getDocumentStreamTypes(documentId: String, mimeTypeFilter: String?): Array<String>? {
        val doc = runCatching { resolveOrThrow(documentId) }.getOrNull() ?: return null
        if (!File(doc.absolute).isFile) return null
        val mime = DocumentMime.of(doc.displayName)
        return if (mimeTypeFilter == null || android.content.ClipDescription.compareMimeTypes(mime, mimeTypeFilter)) {
            arrayOf(mime)
        } else null
    }

    // 不实现 createDocument、renameDocument、deleteDocument。基类会拒绝变更请求。
    override fun findDocumentPath(parentDocumentId: String?, childDocumentId: String): DocumentsContract.Path {
        val child = resolveOrThrow(childDocumentId)
        val path = DocumentIds.pathFrom(parentDocumentId, child)
            ?: throw FileNotFoundException("文档不在该目录内")
        // 目录树请求只能返回授权目录以下的路径，不能附带上层根 ID。
        return DocumentsContract.Path(if (parentDocumentId == null) child.root.id else null, path)
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = DocumentIds.resolve(parentDocumentId, roots) ?: return false
        val child = DocumentIds.resolve(documentId, roots) ?: return false
        if (parent.root.id != child.root.id) return false
        if (parent.relative.isNotEmpty() && child.relative != parent.relative &&
            !child.relative.startsWith(parent.relative + "/")) return false
        return runCatching {
            val dir = File(parent.absolute).canonicalPath
            val file = File(child.absolute).canonicalPath
            file == dir || file.startsWith("$dir/")
        }.getOrDefault(false)
    }

    private fun resolveOrThrow(documentId: String): DocumentIds.Resolved {
        val doc = DocumentIds.resolve(documentId, roots) ?: throw FileNotFoundException("文档地址无效")
        val file = File(doc.absolute)
        if (!file.exists() || !file.canRead() || DocumentIds.relativeTo(doc.root, file.canonicalPath) == null) {
            throw FileNotFoundException("文档不可读：${doc.displayName}")
        }
        return doc
    }
}
