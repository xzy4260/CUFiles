package com.cufiles.core.editor

import com.cufiles.core.LineEndingStyle
import com.cufiles.core.TextEncoding
import java.nio.charset.Charset

/** 编辑区使用逻辑换行，写回时按文档格式序列化。 */
data class EditorFormat(val charset: Charset, val ending: LineEndingStyle, val withBom: Boolean) {
    fun bytes(text: String) = TextEncoding.encodeWithOptionalBom(text, charset, withBom)

    fun serialize(text: String, original: String): String {
        val logical = logicalText(text)
        return when (ending) {
            LineEndingStyle.Crlf -> logical.replace("\n", "\r\n")
            LineEndingStyle.Cr -> logical.replace('\n', '\r')
            LineEndingStyle.Mixed -> {
                var pos = 0
                buildString(logical.length) {
                    for (ch in logical) {
                        if (ch != '\n') { append(ch); continue }
                        while (pos < original.length && original[pos] != '\r' && original[pos] != '\n') pos++
                        if (pos == original.length) append('\n') else {
                            val first = original[pos++]
                            append(first)
                            if (first == '\r' && original.getOrNull(pos) == '\n') { pos++; append('\n') }
                        }
                    }
                }
            }
            else -> logical
        }
    }

    companion object {
        fun from(doc: LoadedDocument) = EditorFormat(doc.charset,
            doc.lineEndings.style.takeUnless { it == LineEndingStyle.None } ?: LineEndingStyle.Lf, doc.keepsBom)
        fun logicalText(text: String): String = if ('\r' in text) text.replace("\r\n", "\n").replace('\r', '\n') else text
    }
}

data class EditorStatistics(val bytes: Int?, val characters: Int, val words: Int, val han: Int, val lines: Int)

/** Unicode 码点计数，CRLF 视为一个逻辑换行，汉字独立计数。 */
fun editorStatistics(text: String, format: EditorFormat, original: String): EditorStatistics {
    val logical = EditorFormat.logicalText(text)
    var words = 0
    var chinese = 0
    var chars = 0
    var lines = 1
    var inWord = false
    var index = 0
    while (index < logical.length) {
        val c = logical.codePointAt(index)
        index += Character.charCount(c)
        chars++
        if (c == 10) lines++
        val han = Character.isIdeographic(c)
        if (han) chinese++
        val word = !han && (Character.isLetterOrDigit(c) || c == '_'.code)
        if (word && !inWord) words++
        inWord = word
    }
    return EditorStatistics(format.bytes(format.serialize(logical, original)).getOrNull()?.size, chars, words, chinese, lines)
}
