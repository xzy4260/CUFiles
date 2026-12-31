package com.cufiles.provider

import android.database.MatrixCursor
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import java.io.File

/** 遵循调用方请求的列及顺序。DocumentFile 的单列查询直接读取第 0 列。 */
object SafCursors {
    private val documentColumns = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED,
        Document.COLUMN_SUMMARY, Document.COLUMN_ICON,
    )
    private val rootColumns = arrayOf(
        Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
        Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_MIME_TYPES, Root.COLUMN_AVAILABLE_BYTES,
    )

    fun documentCursor(projection: Array<out String>?) = MatrixCursor(projection ?: documentColumns)
    fun rootCursor(projection: Array<out String>?) = MatrixCursor(projection ?: rootColumns)

    fun addDocument(cursor: MatrixCursor, documentId: String, displayName: String, file: File,
                    isDirectory: Boolean = file.isDirectory) {
        val row = cursor.newRow()
        for (column in cursor.columnNames) {
            row.add(when (column) {
                Document.COLUMN_DOCUMENT_ID -> documentId
                Document.COLUMN_DISPLAY_NAME -> displayName
                Document.COLUMN_MIME_TYPE -> DocumentMime.of(displayName, isDirectory)
                Document.COLUMN_SIZE -> if (isDirectory) 0L else file.length()
                Document.COLUMN_LAST_MODIFIED -> file.lastModified()
                Document.COLUMN_FLAGS, Document.COLUMN_ICON -> 0
                else -> null
            })
        }
    }
}
