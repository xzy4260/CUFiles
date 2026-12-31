package org.apache.commons.compress.archivers.sevenz

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Commons Compress 1.27 的 SevenZOutputFile 只加密数据流。这里复用同包的 7z AES
 * 编码器，将刚生成的 Next Header 写成标准 EncodedHeader，数据块偏移不变。
 * 只处理本程序刚写完的临时文件，不改写用户已有的归档。
 */
internal object SevenZHeaderEncryption {
    private fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value.toInt()
    private fun little(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun ByteArrayOutputStream.number(n: Long) {
        require(n >= 0)
        var prefix = 0
        for (i in 0..8) {
            if (i == 8 || n < (1L shl (7 * (i + 1)))) {
                write(if (i == 8) 255 else prefix or (n ushr (8 * i)).toInt())
                repeat(i) { write((n ushr (8 * it)).toInt()) }
                return
            }
            prefix = prefix or (128 ushr i)
        }
    }

    fun protect(file: File, password: CharArray) {
        RandomAccessFile(file, "rw").use { out ->
            val start = little(20)
            out.seek(12)
            out.readFully(start.array())
            val offset = start.long
            val size = start.long
            check(size in 1..Int.MAX_VALUE.toLong() && offset >= 0 && offset + size + 32 == out.length())
            val header = ByteArray(size.toInt())
            out.readFullyAt(32 + offset, header)
            check(header.first().toInt() == 1 && start.int == crc(header))
            val aes = AES256SHA256Decoder()
            val options = AES256Options(password)
            val props = aes.getOptionsAsProperties(options)
            val packed = ByteArrayOutputStream()
            aes.encode(packed, options).use { it.write(header) }
            // StreamsInfo，单个 AES 流，PackPos 相对 32 字节签名头结尾。
            val next = ByteArrayOutputStream().apply {
                write(0x17)
                write(6); number(offset); number(1); write(9); number(packed.size().toLong()); write(0)
                write(7); write(11); number(1); write(0); number(1)
                write(0x24); write(SevenZMethod.AES256SHA256.id); number(props.size.toLong()); write(props)
                write(12); number(size)
                write(10); write(1); write(little(4).putInt(crc(header)).array())
                write(0); write(0)
            }.toByteArray()
            header.fill(0)
            out.seek(32 + offset)
            out.write(packed.toByteArray())
            out.write(next)
            out.setLength(out.filePointer)
            start.clear()
            start.putLong(offset + packed.size()).putLong(next.size.toLong()).putInt(crc(next))
            out.seek(8)
            out.write(little(4).putInt(crc(start.array())).array())
            out.write(start.array())
        }
    }

    private fun RandomAccessFile.readFullyAt(pos: Long, bytes: ByteArray) {
        seek(pos)
        readFully(bytes)
    }
}
