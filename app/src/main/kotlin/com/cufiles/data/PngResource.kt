package com.cufiles.data

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/** 仅重压连续的 IDAT，其他数据块原样拷贝。无法核对的图片保留原文件。 */
internal object PngResource {
    private const val IDAT = 0x49444154
    private const val IEND = 0x49454e44
    private const val IHDR = 0x49484452
    private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)

    fun recompress(bytes: ByteArray): ByteArray? {
        if (bytes.size < 45 || !bytes.copyOf(8).contentEquals(signature)) return null
        val buffer = ByteBuffer.wrap(bytes).apply { position(8) }
        val image = ByteArrayOutputStream()
        var start = -1
        var end = -1
        var complete = false
        while (buffer.remaining() >= 12) {
            val offset = buffer.position()
            val length = buffer.int
            val type = buffer.int
            if (length < 0 || length > buffer.remaining() - 4 || offset == 8 && type != IHDR) return null
            if (type == 0x6163544c) return null // APNG
            val crc = CRC32().apply { update(bytes, offset + 4, length + 4) }
            buffer.position(offset + 8 + length)
            if (buffer.int != crc.value.toInt()) return null
            if (type == IDAT) {
                if (start < 0) start = offset else if (offset != end) return null
                end = buffer.position()
                image.write(bytes, offset + 8, length)
            }
            if (type == IEND) { complete = !buffer.hasRemaining() && length == 0; break }
        }
        if (!complete || start < 0) return null
        val packed = ByteArrayOutputStream()
        val deflater = Deflater(9)
        try {
            InflaterInputStream(image.toByteArray().inputStream()).use { input ->
                DeflaterOutputStream(packed, deflater).use { out ->
                    val chunk = ByteArray(32768)
                    var total = 0
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > 16 * 1024 * 1024) return null
                        out.write(chunk, 0, n)
                    }
                }
            }
        } catch (_: IOException) { return null } finally { deflater.end() }
        if (packed.size() + 12 >= end - start) return null
        val payload = packed.toByteArray()
        val crc = CRC32().apply { update(bytes, start + 4, 4); update(payload) }
        val result = ByteArrayOutputStream(bytes.size)
        DataOutputStream(result).use { out ->
            out.write(bytes, 0, start)
            out.writeInt(payload.size); out.writeInt(IDAT); out.write(payload); out.writeInt(crc.value.toInt())
            out.write(bytes, end, bytes.size - end)
        }
        return result.toByteArray()
    }
}
