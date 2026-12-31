package com.cufiles.ui.font

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.FontVariationAxis
import android.os.Build
import com.cufiles.data.FileEntry
import com.cufiles.data.humanSize
import com.cufiles.ui.open.copyForDelivery
import com.cufiles.ui.open.toEditorRef
import com.cufiles.ui.open.uniqueCopy
import com.cufiles.ui.picker.PickerRoots
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal object FontEngine {
    init { System.loadLibrary("cufiles_font") }
    external fun probe(path: String, index: Int, output: String?, names: ByteArray, enumerate: Boolean): IntArray?
    external fun mask(path: String, index: Int, characters: IntArray, pixels: Int, width: Int, axes: FloatArray, center: Boolean): IntArray?
}

internal fun fontWorkspace(context: Context): File {
    val root = File(context.cacheDir, "font-viewer").apply { mkdirs() }
    val expired = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    root.listFiles()?.filter { it.name.startsWith("view-") && it.lastModified() < expired }?.forEach { it.deleteRecursively() }
    return File(root, "view-${java.util.UUID.randomUUID()}").also {
        if (!it.mkdir()) throw FontProblem("无法准备字体缓存")
    }
}

internal fun fontSignature(head: ByteArray): String? {
    if (head.size < 12) return null
    val data = ByteBuffer.wrap(head)
    val tables = data.getShort(4).toInt() and 0xffff
    return when (data.int) {
        0x00010000, 0x74727565 -> "font/ttf".takeIf { tables in 1..1024 }
        0x4f54544f -> "font/otf".takeIf { tables in 1..1024 }
        0x74746366 -> "font/collection".takeIf { data.getInt(4) in listOf(0x10000, 0x20000) && data.getInt(8) in 1..65535 }
        0x774f4646 -> "font/woff".takeIf { head.size >= 44 }
        0x774f4632 -> "font/woff2".takeIf { head.size >= 48 }
        else -> null
    }
}

internal fun fontCandidate(entry: FileEntry) = !entry.isDirectory && (entry.extension.lowercase() in setOf(
    "ttf", "otf", "ttc", "otc", "sfnt", "vf", "woff", "woff2", "eot", "pfb", "pfa", "cff", "t1", "t42",
    "bdf", "pcf", "fon", "fnt", "dfont", "pfr", "cid") || entry.mimeType?.startsWith("font/") == true)

internal fun numeric(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString()
    else String.format(Locale.ROOT, "%.3f", v).trimEnd('0').trimEnd('.')

private fun ByteArray.field(at: Int) = String(this, at, 256, Charsets.UTF_8).substringBefore('\u0000').trim()

internal data class FontFace(val source: File, val member: Int, val family: String, val style: String,
    val container: String, val index: Int, val count: Int, val glyphs: Int, val unicode: Boolean,
    val points: IntArray, val details: Map<String, String>, val sfnt: OpenType?) {
    val variation get() = sfnt?.variation ?: Variation()
    val names get() = sfnt?.names?.values.orEmpty()
    val label get() = "$family · $style"
    fun typeface(values: List<Float>): Typeface? {
        if (sfnt == null || !unicode) return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= 26) {
                val builder = Typeface.Builder(source).setTtcIndex(member)
                if (values.isNotEmpty()) builder.setFontVariationSettings(Array(values.size) { i ->
                    FontVariationAxis(variation.axes[i].tag, values[i])
                })
                builder.build()
            } else if (member == 0 && values.isEmpty()) Typeface.createFromFile(source) else null
        }.getOrNull()
    }
}

private fun header(file: File): ByteArray {
    val bytes = ByteArray(minOf(96L, file.length()).toInt())
    RandomAccessFile(file, "r").use { it.readFully(bytes) }
    return bytes
}

private fun unwrapEot(file: File, head: ByteArray, directory: File): File {
    val data = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN)
    val size = data.getInt(4).toLong()
    val flags = data.getInt(12)
    if (data.int.toLong() != file.length() || size !in 12..file.length() - 82 || flags and 4 != 0) {
        throw FontProblem("仅支持未压缩的 EOT 字体")
    }
    val output = File(directory, "embedded.sfnt")
    RandomAccessFile(file, "r").use { input ->
        input.seek(file.length() - size)
        output.outputStream().use { stream ->
            val block = ByteArray(65536)
            while (true) {
                val n = input.read(block)
                if (n < 0) break
                if (flags and 0x10000000 != 0) for (i in 0 until n) block[i] = (block[i].toInt() xor 0x50).toByte()
                stream.write(block, 0, n)
            }
        }
    }
    return output
}

internal fun readFont(file: File, directory: File, index: Int, enumerate: Boolean = true): FontFace {
    if (file.length() !in 1..FONT_LIMIT) throw FontProblem("文件为空或超过 128 MiB")
    val head = header(file)
    val signature = fontSignature(head)
    val web = signature == "font/woff" || signature == "font/woff2"
    if (web && (head.size < 44 || ByteBuffer.wrap(head).getInt(16).toLong() !in 12..FONT_LIMIT)) {
        throw FontProblem("Web 字体大小无效或解压后超过 128 MiB")
    }
    val eot = signature == null && head.size >= 82 && head[34].toInt() == 0x4c && head[35].toInt() == 0x50
    val input = if (eot) unwrapEot(file, head, directory) else file
    val unpacked = if (web) File(directory, "decoded-$index.sfnt") else null
    val tags = ByteArray(768)
    val stats = FontEngine.probe(input.path, index, unpacked?.path, tags, enumerate)
        ?: throw FontProblem("无法解析字体，文件可能已损坏或格式不受支持")
    val source = unpacked ?: input
    val member = if (web) 0 else index
    val open = if (fontSignature(header(source)) != null) OpenType(source, member) else null
    val names = open?.names?.values.orEmpty()
    val family = names[16] ?: names[1] ?: tags.field(0).ifBlank { "未命名字体" }
    val style = names[17] ?: names[2] ?: tags.field(256).ifBlank { "常规" }
    val container = when {
        eot -> "EOT"
        web -> signature.substringAfter('/').uppercase(Locale.ROOT)
        signature == "font/collection" -> if (open?.format == "OTF") "OTC" else "TTC"
        else -> open?.format ?: tags.field(512).ifEmpty { "其他字体" }
    }
    val details = linkedMapOf("字体家族" to family, "样式" to style, "格式" to container,
        "字形数量" to stats[1].toString(), "文件大小" to humanSize(file.length()))
    if (stats[0] > 1) details["字款"] = "${index + 1} / ${stats[0]}"
    if (enumerate) details[if (stats[5] == 1) "Unicode 字符" else "编码字符"] = (stats.size - 6).toString()
    if (stats[2] > 0) details["每 em 单位数"] = stats[2].toString()
    details["上升 / 下降"] = "${stats[3]} / ${stats[4]}"
    if (open != null) {
        details["轮廓"] = open.outline
        open.weight?.let { details["OS/2 字重"] = it.toString() }
        open.width?.let { details["字宽等级"] = it.toString() }
        open.fixedPitch?.let { details["等宽"] = if (it) "是" else "否" }
        if (open.colorTables.isNotEmpty()) details["彩色字形"] = open.colorTables.joinToString()
        if (open.variation.axes.isNotEmpty()) {
            details["可变轴"] = open.variation.axes.joinToString { it.tag }
            details["预设样式"] = open.variation.presets.size.toString()
        }
    }
    return FontFace(source, member, family, style, container, index, stats[0], stats[1], stats[5] == 1,
        stats.copyOfRange(6, stats.size), details, open)
}

internal suspend fun snapshotFont(context: Context, entry: FileEntry, dir: File): File {
    if (entry.size > FONT_LIMIT) throw FontProblem("字体文件超过 128 MiB")
    val copy = File(dir, "source")
    val budget = dir.usableSpace - 16L * 1024 * 1024
    if (entry.size > budget) throw FontProblem("存储空间不足，无法预览字体")
    copyForDelivery(context, entry.toEditorRef(), entry.size, copy) { n ->
        if (n > FONT_LIMIT || n > budget) throw FontProblem("文件过大或可用空间不足")
    }
    return copy
}

internal suspend fun saveFont(context: Context, face: FontFace, folder: File, filename: String, edits: Map<Int, String>): File {
    val font = face.sfnt ?: throw FontProblem("此格式不支持名称编辑")
    val root = PickerRoots.primary(PickerRoots.load(context)) ?: throw FontProblem("无法访问本机存储")
    val dir = PickerRoots.writableDirectory(root, folder.path) ?: throw FontProblem("所选目录不可写，请重新选择")
    if (dir.usableSpace < face.source.length() + 16L * 1024 * 1024) throw FontProblem("存储空间不足")
    val job = currentCoroutineContext()
    val target = uniqueCopy(dir, filename)
    var done = false
    try {
        font.export(target, edits) { job.ensureActive() }
        val written = OpenType(target, 0)
        if (written.variation != font.variation || edits.any { (id, text) -> written.names?.values?.get(id).orEmpty() != text.trim() }) {
            throw FontProblem("导出校验失败，请检查修改内容")
        }
        job.ensureActive()
        done = true
        return target
    } finally { if (!done) target.delete() }
}

internal fun fontError(error: Throwable): String = when (error) {
    is FontProblem -> error.message.orEmpty()
    is LinkageError -> "此设备无法加载字体引擎"
    is SecurityException -> "文件访问被拒绝，请检查存储权限"
    is IOException -> error.message?.takeIf { it.any { c -> c.code > 127 } } ?: "文件读写失败，请检查权限和可用空间"
    else -> "无法读取字体，请检查文件格式及完整性"
}
