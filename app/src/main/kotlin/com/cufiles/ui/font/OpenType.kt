package com.cufiles.ui.font

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import kotlin.math.min

internal const val FONT_LIMIT = 128L * 1024 * 1024
internal class FontProblem(message: String) : IOException(message)

internal data class Axis(val tag: String, val name: String, val min: Float, val initial: Float, val max: Float)
internal data class Preset(val name: String, val values: List<Float>)
internal data class Variation(val axes: List<Axis> = emptyList(), val presets: List<Preset> = emptyList())

internal val nameFields = linkedMapOf(1 to "字体家族", 2 to "样式", 4 to "完整名称", 6 to "PostScript 名称",
    5 to "版本", 8 to "厂商", 9 to "设计师", 10 to "说明", 11 to "厂商网址", 12 to "设计师网址",
    0 to "版权", 7 to "商标", 13 to "许可说明", 14 to "许可网址", 3 to "唯一标识符")

private val axisNames = mapOf("wght" to "字重", "wdth" to "字宽", "slnt" to "倾斜角度", "ital" to "斜体",
    "opsz" to "光学尺寸", "GRAD" to "笔画粗细", "XTRA" to "字腔宽度", "YOPQ" to "横画粗细", "YTLC" to "小写高度")

private fun checkFont(valid: Boolean, message: String = "字体数据不完整或格式无效") {
    if (!valid) throw FontProblem(message)
}

private fun ByteBuffer.u16(at: Int): Int = getShort(at).toInt() and 0xffff
private fun ByteBuffer.fixed(at: Int) = getInt(at) / 65536f
private fun ByteBuffer.tag(at: Int) = String(array(), at, 4, Charsets.ISO_8859_1)

internal fun readVariation(bytes: ByteArray, names: Map<Int, String>): Variation {
    val data = ByteBuffer.wrap(bytes)
    checkFont(bytes.size >= 16 && data.u16(0) == 1)
    val offset = data.u16(4)
    val count = data.u16(8)
    val stride = data.u16(10)
    val instances = data.u16(12)
    val size = data.u16(14)
    checkFont(offset >= 16 && count in 1..64 && stride >= 20 && instances <= 4096)
    val start = offset + count * stride
    checkFont(start <= bytes.size && (instances == 0 || size >= 4 + count * 4 && start + size * instances <= bytes.size))
    val axes = List(count) { i ->
        val at = offset + i * stride
        val tag = data.tag(at)
        val low = data.fixed(at + 4)
        val initial = data.fixed(at + 8)
        val high = data.fixed(at + 12)
        checkFont(tag.all { it in ' '..'~' } && initial in low..high)
        Axis(tag, axisNames[tag] ?: names[data.u16(at + 18)] ?: tag, low, initial, high)
    }
    checkFont(axes.distinctBy { it.tag }.size == axes.size)
    val presets = List(instances) { i ->
        val at = start + size * i
        Preset(names[data.u16(at)] ?: "样式 ${i + 1}", axes.mapIndexed { j, axis ->
            data.fixed(at + 4 + j * 4).coerceIn(axis.min, axis.max)
        })
    }
    return Variation(axes, presets)
}

private data class NameRecord(val platform: Int, val encoding: Int, val language: Int, val id: Int, val raw: ByteArray) {
    val unicode get() = platform == 0 || platform == 3 && encoding in listOf(0, 1, 10)
    fun text(): String? {
        val charset = when {
            unicode -> Charsets.UTF_16BE
            platform == 1 && encoding == 0 -> runCatching { Charset.forName("x-MacRoman") }.getOrDefault(Charsets.ISO_8859_1)
            else -> return null
        }
        return String(raw, charset).replace("\u0000", "").trim().ifBlank { null }
    }
    val priority get() = when {
        platform == 3 && language == 0x0804 -> 5
        platform == 3 && language == 0x0409 -> 4
        platform == 0 -> 3
        platform == 3 -> 2
        else -> 1
    }
}

/** Rebuild storage, including format 1 language tags. Keep unknown IDs and variation names byte-for-byte. */
internal class FontNames(bytes: ByteArray) {
    private val records: List<NameRecord>
    private val languages: List<ByteArray>
    private val version: Int
    val values: Map<Int, String>

    init {
        val data = ByteBuffer.wrap(bytes)
        checkFont(bytes.size >= 6)
        version = data.u16(0)
        val count = data.u16(2)
        val start = data.u16(4)
        val end = 6 + count * 12
        checkFont(version in 0..1 && start in end..bytes.size)
        var decoded = 0
        fun string(at: Int): ByteArray {
            val length = data.u16(at)
            val offset = start + data.u16(at + 2)
            decoded += length
            checkFont(offset + length <= bytes.size && decoded <= 4 * 1024 * 1024)
            return bytes.copyOfRange(offset, offset + length)
        }
        records = List(count) { i ->
            val at = 6 + i * 12
            NameRecord(data.u16(at), data.u16(at + 2), data.u16(at + 4), data.u16(at + 6), string(at + 8))
        }
        languages = if (version == 1) {
            checkFont(end + 2 <= start)
            val n = data.u16(end)
            checkFont(end + 2 + n * 4 <= start)
            List(n) { string(end + 2 + it * 4) }
        } else emptyList()
        values = buildMap {
            for (record in records.sortedBy { it.priority }) record.text()?.let { put(record.id, it) }
        }
    }

    fun rewrite(edits: Map<Int, String>): ByteArray {
        val changes = edits.mapValues { (id, value) ->
            val v = value.trim()
            checkFont(id in nameFields && v.length <= 8192 && '\u0000' !in v, "字体信息过长或包含无效字符")
            checkFont(id !in listOf(1, 2, 4, 5, 6) || v.isNotEmpty(), "${nameFields[id]}不能为空")
            if (id == 6) checkFont(v.length <= 63 && v.all { it in '!'..'~' && it !in "[](){}<>/%" },
                "请使用 1–63 个 ASCII 字符，去掉空格和保留符号")
            v
        }.toMutableMap()
        // Modern clients prefer typographic / WWS names over legacy family and subfamily IDs.
        for ((target, from) in listOf(16 to 1, 17 to 2, 21 to 1, 22 to 2)) {
            if (target in values && from in changes) changes[target] = changes.getValue(from)
        }
        val rows = records.filterNot { it.id in changes }.toMutableList()
        for ((id, text) in changes) {
            if (text.isEmpty()) continue
            val raw = text.toByteArray(Charsets.UTF_16BE)
            val originals = records.filter { it.id == id }
            for (record in originals) {
                if (record.unicode) rows.add(record.copy(raw = raw))
                else if (record.platform == 1 && record.encoding == 0 && text.all { it.code < 128 }) {
                    rows.add(record.copy(raw = text.toByteArray(Charsets.US_ASCII)))
                }
            }
            if (originals.none { it.platform == 3 && it.unicode }) rows.add(NameRecord(3, 1, 0x0409, id, raw))
        }
        val start = 6 + 12 * rows.size + if (version == 1) 2 + languages.size * 4 else 0
        val header = ByteArrayOutputStream()
        val pool = ByteArrayOutputStream()
        val offsets = HashMap<ByteBuffer, Int>()
        val out = DataOutputStream(header)
        fun u16(n: Int) {
            checkFont(n in 0..65535, "名称表超出 OpenType 上限，请缩短输入")
            out.writeShort(n)
        }
        fun add(raw: ByteArray) {
            u16(raw.size)
            u16(offsets.getOrPut(ByteBuffer.wrap(raw)) { pool.size().also { pool.write(raw) } })
        }
        u16(version); u16(rows.size); u16(start)
        for (record in rows.sortedWith(compareBy({ it.platform }, { it.encoding }, { it.language }, { it.id }))) {
            u16(record.platform); u16(record.encoding); u16(record.language); u16(record.id); add(record.raw)
        }
        if (version == 1) { u16(languages.size); languages.forEach(::add) }
        pool.writeTo(header)
        return header.toByteArray()
    }
}

private data class Table(val tag: String, val offset: Long, val size: Int)

/** Table offsets in a collection are absolute. Copy just the selected face to a standalone SFNT. */
internal class OpenType(val file: File, val index: Int) {
    private val tables: Map<String, Table>
    private val flavor: Int
    val names: FontNames?
    val variation: Variation
    val weight: Int?
    val width: Int?
    val fixedPitch: Boolean?
    val format get() = if (flavor == 0x4f54544f) "OTF" else "TTF"
    val outline get() = when {
        "CFF2" in tables -> "CFF2"
        "CFF " in tables -> "CFF"
        "glyf" in tables -> "TrueType"
        else -> "位图"
    }
    val colorTables get() = listOf("COLR", "CBDT", "sbix", "SVG ").filter { it in tables }
    val editable get() = names != null && (tables["head"]?.size ?: 0) >= 54

    init {
        RandomAccessFile(file, "r").use { input ->
            val total = input.length()
            checkFont(total in 12..FONT_LIMIT && index >= 0)
            val magic = input.readInt()
            flavor = if (magic == 0x74746366) {
                input.readInt()
                val count = input.readInt()
                checkFont(count in 1..65535 && index < count && 12L + count * 4 <= total)
                input.seek(12L + index * 4)
                val offset = input.readInt().toLong()
                checkFont(offset in 12..total - 12)
                input.seek(offset)
                input.readInt()
            } else { checkFont(index == 0); magic }
            checkFont(flavor in listOf(0x10000, 0x4f54544f, 0x74727565, 0x74797031))
            val count = input.readUnsignedShort()
            checkFont(count in 1..1024 && input.filePointer + 6 + 16L * count <= total)
            input.skipBytes(6)
            tables = buildMap {
                repeat(count) {
                    val tag = String(ByteArray(4).also { input.readFully(it) }, Charsets.ISO_8859_1)
                    input.readInt()
                    val offset = input.readInt().toLong()
                    val size = input.readInt()
                    checkFont(tag !in this && offset >= 0 && size >= 0 && offset + size <= total)
                    put(tag, Table(tag, offset, size))
                }
            }
            fun table(tag: String, limit: Int = 2 * 1024 * 1024): ByteArray? {
                val t = tables[tag] ?: return null
                if (t.size > limit) return null
                input.seek(t.offset)
                return ByteArray(t.size).also { input.readFully(it) }
            }
            names = table("name")?.let { try { FontNames(it) } catch (_: FontProblem) { null } }
            variation = table("fvar")?.let { readVariation(it, names?.values.orEmpty()) } ?: Variation()
            val os = table("OS/2", 4096)?.takeIf { it.size >= 8 }?.let(ByteBuffer::wrap)
            weight = os?.u16(4)
            width = os?.u16(6)
            fixedPitch = table("post")?.takeIf { it.size >= 16 }?.let { ByteBuffer.wrap(it).getInt(12) != 0 }
        }
    }

    fun export(target: File, changes: Map<Int, String>, checkActive: () -> Unit = {}) {
        checkFont(editable && target.canonicalFile != file.canonicalFile, "无法写入此字体的名称表")
        checkGlyphOffsets()
        val rebuilt = names!!.rewrite(changes)
        val entries = tables.values.filter { it.tag != "DSIG" }.sortedBy { it.tag }
        val count = entries.size
        checkFont(entries.sumOf { it.size.toLong() } + rebuilt.size <= FONT_LIMIT + tables.getValue("name").size,
            "导出文件过大")
        val power = Integer.highestOneBit(count)
        val dir = ByteBuffer.allocate(12 + count * 16)
        dir.putInt(flavor).putShort(count.toShort()).putShort((power * 16).toShort())
            .putShort(Integer.numberOfTrailingZeros(power).toShort()).putShort(((count - power) * 16).toShort())
        // All checksums use addition modulo 2^32, with the adjustment word initially zero.
        fun sum(bytes: ByteArray, length: Int): Int {
            val words = ByteBuffer.wrap(bytes, 0, length).asIntBuffer()
            var result = 0
            while (words.hasRemaining()) result += words.get()
            return result
        }
        RandomAccessFile(file, "r").use { input -> RandomAccessFile(target, "rw").use { out ->
            out.setLength(0)
            out.seek(dir.capacity().toLong())
            var head = 0L
            var checksum = 0
            val buf = ByteArray(65536)
            for (t in entries) {
                val at = out.filePointer
                if (t.tag == "head") head = at
                val replacement = rebuilt.takeIf { t.tag == "name" }
                val size = replacement?.size ?: t.size
                var tableSum = 0
                var copied = 0
                input.seek(t.offset)
                while (copied < size) {
                    checkActive()
                    val n = min(buf.size, size - copied)
                    val padded = (n + 3) and -4
                    if (replacement == null) input.readFully(buf, 0, n) else replacement.copyInto(buf, 0, copied, copied + n)
                    buf.fill(0, n, padded)
                    if (t.tag == "head" && copied == 0) buf.fill(0, 8, 12)
                    tableSum += sum(buf, padded)
                    out.write(buf, 0, padded)
                    copied += n
                }
                dir.put(t.tag.toByteArray(Charsets.ISO_8859_1)).putInt(tableSum).putInt(at.toInt()).putInt(size)
                checksum += tableSum
            }
            out.seek(0); out.write(dir.array())
            out.seek(head + 8); out.writeInt(0xB1B0AFBA.toInt() - checksum - sum(dir.array(), dir.capacity()))
            out.fd.sync()
        } }
    }

    /** Validate the entire location array, including the terminal entry that bounds the last glyph. */
    private fun checkGlyphOffsets() {
        val glyf = tables["glyf"] ?: return
        val loca = tables["loca"] ?: throw FontProblem("字体缺失字形索引")
        val maxp = tables["maxp"] ?: throw FontProblem("字体缺失字形数量")
        RandomAccessFile(file, "r").use { input ->
            input.seek(tables.getValue("head").offset + 50)
            val mode = input.readUnsignedShort()
            checkFont(mode in 0..1 && maxp.size >= 6)
            input.seek(maxp.offset + 4)
            val count = input.readUnsignedShort() + 1
            checkFont(loca.size >= count * (if (mode == 0) 2 else 4))
            input.seek(loca.offset)
            val offsets = ByteBuffer.wrap(ByteArray(count * (if (mode == 0) 2 else 4)).also { input.readFully(it) })
            var last = 0
            repeat(count) {
                val offset = if (mode == 0) (offsets.short.toInt() and 65535) * 2 else offsets.int
                checkFont(offset in last..glyf.size, "字形索引越界，无法保存此字体")
                last = offset
            }
        }
    }
}
