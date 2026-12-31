package com.cufiles.data

import com.github.junrar.crypt.Rar5Crypt
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream

/** RAR 5.0 的 Store 模式。数据写入后回填条目 CRC，避免多读一遍源文件。 */
internal object StoredRar {
    private fun ByteArrayOutputStream.vint(value: Long) {
        var n = value
        while (n >= 128) { write(128 or (n.toInt() and 127)); n = n ushr 7 }
        write(n.toInt())
    }

    private fun le32(n: Long) = ByteArray(4) { (n ushr (it * 8)).toByte() }
    private fun RandomAccessFile.block(body: ByteArray, key: ByteArray? = null) {
        val header = ByteArrayOutputStream().apply { vint(body.size.toLong()); write(body) }.toByteArray()
        val plain = le32(CRC32().apply { update(header) }.value) + header
        if (key == null) return write(plain)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        write(cipher.iv)
        write(cipher.doFinal(plain.copyOf((plain.size + 15) / 16 * 16)))
    }

    fun write(file: File, entries: List<PackItem>, password: CharArray?, hideNames: Boolean, copy: (PackItem, OutputStream) -> Unit) {
        val random = SecureRandom()
        // 同包共用一次标准 RAR5 密钥派生，每个文件使用独立随机 IV。
        val salt = ByteArray(Rar5Crypt.SIZE_SALT50).also(random::nextBytes)
        fun derive(salt: ByteArray) = password?.let {
            val utf8 = Rar5Crypt.passwordToUtf8(it)
            try { Rar5Crypt.deriveKey(utf8, salt, 16) } finally { utf8.fill(0) }
        }
        val keys = derive(salt)
        RandomAccessFile(file, "rw").use { out ->
            out.write(byteArrayOf(82, 97, 114, 33, 26, 7, 1, 0))
            // RAR5 加密头单独使用随机盐。之后每个块头前写独立 IV，数据流仍由文件头描述。
            val headerKey = if (hideNames) {
                val headerSalt = ByteArray(Rar5Crypt.SIZE_SALT50).also(random::nextBytes)
                val headerKeys = requireNotNull(derive(headerSalt))
                out.block(ByteArrayOutputStream().apply {
                    vint(4); vint(0); vint(0); vint(1); write(16); write(headerSalt)
                    write(headerKeys.pswCheck)
                    write(MessageDigest.getInstance("SHA-256").digest(headerKeys.pswCheck), 0, 4)
                }.toByteArray())
                headerKeys.aesKey
            } else null
            out.block(byteArrayOf(1, 0, 0), headerKey)
            val bytes = object : OutputStream() {
                override fun write(b: Int) = out.write(b)
                override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
            }
            for (entry in entries) {
                val name = entry.name.toByteArray()
                val iv = ByteArray(Rar5Crypt.SIZE_INITV)
                val encrypt = keys != null && !entry.dir
                val pad = if (encrypt) ((16 - entry.size % 16) % 16).toInt() else 0
                val extra = if (keys != null && encrypt) {
                    random.nextBytes(iv)
                    val data = ByteArrayOutputStream().apply {
                        vint(1); vint(0); vint(3); write(16)
                        write(salt); write(iv); write(keys.pswCheck)
                        write(MessageDigest.getInstance("SHA-256").digest(keys.pswCheck), 0, 4)
                    }.toByteArray()
                    ByteArrayOutputStream().apply { vint(data.size.toLong()); write(data) }.toByteArray()
                } else ByteArray(0)
                fun header(crc: Long) = ByteArrayOutputStream().apply {
                    vint(2); vint(if (encrypt) 3 else 2)
                    if (encrypt) vint(extra.size.toLong())
                    vint(entry.size + pad)
                    vint(if (entry.dir) 3 else 6)
                    vint(entry.size); vint(if (entry.dir) 0x41edL else 0x81a4L)
                    write(le32(entry.time / 1000))
                    if (!entry.dir) write(le32(if (keys == null) crc else Rar5Crypt.convertCrc32ToMac(crc.toInt(), keys.hashKey).toLong()))
                    vint(0); vint(1); vint(name.size.toLong()); write(name)
                    write(extra)
                }.toByteArray()
                val start = out.filePointer
                out.block(header(0), headerKey)
                val crc = CRC32()
                if (keys != null && encrypt) {
                    val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys.aesKey, "AES"), IvParameterSpec(iv))
                    CipherOutputStream(bytes, cipher).use { stream ->
                        copy(entry, CheckedOutputStream(stream, crc))
                        if (pad > 0) stream.write(ByteArray(pad))
                    }
                } else copy(entry, CheckedOutputStream(bytes, crc))
                if (!entry.dir) {
                    val end = out.filePointer
                    out.seek(start); out.block(header(crc.value), headerKey); out.seek(end)
                }
            }
            out.block(byteArrayOf(5, 4, 0), headerKey)
        }
    }
}

/** ISO 9660 主目录 + Joliet Unicode 补充目录，两种视图共享数据扇区。 */
internal object IsoImage {
    private const val BLOCK = 2048
    private val unicode = Charsets.UTF_16BE
    internal data class Extent(val offset: Long, val size: Long, val directory: Boolean)
    private fun blocks(size: Long) = (size + BLOCK - 1) / BLOCK
    private fun ByteBuffer.both16(v: Int) { order(ByteOrder.LITTLE_ENDIAN).putShort(v.toShort()); order(ByteOrder.BIG_ENDIAN).putShort(v.toShort()) }
    private fun ByteBuffer.both32(v: Long) { order(ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()); order(ByteOrder.BIG_ENDIAN).putInt(v.toInt()) }
    private fun ByteBuffer.text(value: String, n: Int, joliet: Boolean = false) {
        put(if (joliet) value.padEnd(n / 2).take(n / 2).toByteArray(unicode) else value.padEnd(n).take(n).toByteArray(Charsets.US_ASCII))
        if (joliet && n % 2 != 0) put(0)
    }
    private class Node(val item: PackItem?, val name: String, val parent: Node?) {
        val children = mutableListOf<Node>()
        val dir = item?.dir != false
        val length = longArrayOf(item?.size ?: 0L, item?.size ?: 0L)
        val sector = LongArray(2)
        var number = 0
        fun id(view: Int): ByteArray = when {
            parent == null -> byteArrayOf(0)
            view == 1 -> (name + if (dir) "" else ";1").toByteArray(unicode)
            else -> {
                val prefix = name.substringBeforeLast('.').uppercase().replace(Regex("[^A-Z0-9_]"), "_").take(12)
                val extension = name.substringAfterLast('.', "").uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }.take(5)
                (prefix + "_" + number + if (dir) "" else ".$extension;1").toByteArray()
            }
        }
    }

    fun write(file: File, entries: List<PackItem>, copy: (PackItem, OutputStream) -> Unit) {
        val root = Node(null, "", null)
        val paths = linkedMapOf("" to root)
        for (item in entries) {
            val parent = paths.getValue(item.name.substringBeforeLast('/', ""))
            val name = item.file.name
            require(name.length <= 64 && item.size <= 0xffffffffL) { "ISO 每个名称最多 64 字符，单文件须小于 4GB" }
            val node = Node(item, name, parent)
            parent.children += node
            paths[item.name] = node
        }
        val dirs = mutableListOf(root)
        var i = 0
        while (i < dirs.size) {
            val dir = dirs[i++]
            dir.number = i
            dir.children.sortBy { it.name }
            dir.children.forEachIndexed { index, node -> if (node.dir) dirs += node else node.number = index + 1 }
        }
        require(dirs.size <= 65535) { "ISO 目录数量过多" }
        val timestamp = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
        fun record(node: Node, view: Int, id: ByteArray): ByteArray {
            val len = (34 + id.size) and -2
            val b = ByteBuffer.allocate(len)
            b.put(len.toByte()).put(0); b.both32(node.sector[view]); b.both32(node.length[view])
            timestamp.timeInMillis = node.item?.time ?: file.lastModified()
            b.put((timestamp.get(1) - 1900).toByte()).put((timestamp.get(2) + 1).toByte())
            for (field in listOf(5, 11, 12, 13)) b.put(timestamp.get(field).toByte())
            b.put(0).put(if (node.dir) 2.toByte() else 0.toByte()).put(0).put(0); b.both16(1)
            b.put(id.size.toByte()).put(id)
            return b.array()
        }
        fun directory(dir: Node, view: Int): ByteArray {
            val output = ByteArrayOutputStream()
            fun add(record: ByteArray) {
                val remainder = BLOCK - output.size() % BLOCK
                if (record.size > remainder) output.write(ByteArray(remainder))
                output.write(record)
            }
            add(record(dir, view, byteArrayOf(0)))
            add(record(dir.parent ?: dir, view, byteArrayOf(1)))
            for (child in dir.children) add(record(child, view, child.id(view)))
            return output.toByteArray().copyOf(blocks(output.size().toLong()).toInt() * BLOCK)
        }
        var cursor = 19L
        val tableSizes = IntArray(2)
        val tables = LongArray(2)
        for (view in 0..1) {
            val size = dirs.sumOf { 8 + ((it.id(view).size + 1) and -2) }
            tableSizes[view] = size; tables[view] = cursor
            cursor += 2 * blocks(size.toLong())
            for (dir in dirs) {
                dir.sector[view] = cursor
                dir.length[view] = directory(dir, view).size.toLong()
                cursor += blocks(dir.length[view])
            }
        }
        val files = paths.values.filterNot { it.dir }
        for (f in files) { f.sector.fill(cursor); cursor += blocks(f.length[0]) }
        require(cursor <= 0xffffffffL) { "ISO 镜像过大" }
        file.outputStream().buffered(128 * 1024).use { out ->
            out.write(ByteArray(16 * BLOCK))
            for (view in 0..2) {
                val b = ByteBuffer.allocate(BLOCK)
                b.put(if (view == 2) (-1).toByte() else (view + 1).toByte()); b.text("CD001", 5); b.put(1)
                if (view < 2) {
                    val joliet = view == 1
                    b.position(8); b.text("", 32, joliet); b.text("CUFILES", 32, joliet)
                    b.position(80); b.both32(cursor)
                    if (joliet) b.text("%/E", 3)
                    b.position(120); b.both16(1); b.both16(1); b.both16(BLOCK); b.both32(tableSizes[view].toLong())
                    b.order(ByteOrder.LITTLE_ENDIAN).putInt(tables[view].toInt()).putInt(0)
                    b.order(ByteOrder.BIG_ENDIAN).putInt((tables[view] + blocks(tableSizes[view].toLong())).toInt()).putInt(0)
                    b.put(record(root, view, byteArrayOf(0)))
                    repeat(4) { b.text(if (it == 3) "CUFILES" else "", 128, joliet) }
                    repeat(3) { b.text("", 37, joliet) }
                    repeat(4) { b.text("0000000000000000", 16); b.put(0) }
                    b.put(1)
                }
                out.write(b.array())
            }
            for (view in 0..1) {
                for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
                    val buf = ByteBuffer.allocate(blocks(tableSizes[view].toLong()).toInt() * BLOCK).order(order)
                    for (dir in dirs) {
                        val id = dir.id(view)
                        buf.put(id.size.toByte()).put(0).putInt(dir.sector[view].toInt()).putShort((dir.parent?.number ?: 1).toShort()).put(id)
                        if (id.size % 2 != 0) buf.put(0)
                    }
                    out.write(buf.array())
                }
                for (dir in dirs) out.write(directory(dir, view))
            }
            for (f in files) {
                copy(f.item!!, out)
                out.write(ByteArray(((BLOCK - f.length[0] % BLOCK) % BLOCK).toInt()))
            }
        }
    }

    fun read(file: File): Map<String, Extent> = RandomAccessFile(file, "r").use { input ->
        val data = ByteArray(BLOCK)
        val result = linkedMapOf<String, Extent>()
        var root: Extent? = null
        var joliet = false
        fun u32(at: Int): Long = ByteBuffer.wrap(data, at, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        fun extent(at: Int): Extent {
            val pos = u32(at + 2) * BLOCK
            val length = u32(at + 10)
            require(pos + length <= input.length()) { "ISO 条目超出文件范围" }
            return Extent(pos, length, data[at + 25].toInt() and 2 != 0)
        }
        for (sector in 16..79) {
            if ((sector + 1L) * BLOCK > input.length()) break
            input.seek(sector.toLong() * BLOCK); input.readFully(data)
            if (String(data, 1, 5, Charsets.US_ASCII) != "CD001") break
            when (data[0].toInt() and 255) {
                1 -> if (!joliet) root = extent(156)
                2 -> if (String(data, 88, 3, Charsets.US_ASCII) in listOf("%/@", "%/C", "%/E")) {
                    joliet = true; root = extent(156)
                }
                255 -> break
            }
        }
        val queue = ArrayDeque<Pair<String, Extent>>()
        queue.addLast("" to (root ?: throw IOException("无法读取 ISO 9660 目录")))
        val visited = hashSetOf<Long>()
        while (queue.isNotEmpty()) {
            val (prefix, dir) = queue.removeFirst()
            if (!visited.add(dir.offset)) continue
            require(prefix.length < 4096 && dir.size <= 128L * 1024 * 1024) { "ISO 目录过大" }
            input.seek(dir.offset)
            var left = dir.size
            while (left > 0) {
                val n = minOf(left, BLOCK.toLong()).toInt(); input.readFully(data, 0, n); left -= n
                var offset = 0
                while (offset < n) {
                    val len = data[offset].toInt() and 255
                    if (len == 0) break
                    require(len >= 34 && offset + len <= n)
                    val size = data[offset + 32].toInt() and 255
                    require(size + 33 <= len)
                    if (size != 1 || data[offset + 33].toInt() !in 0..1) {
                        val name = String(data, offset + 33, size, if (joliet) unicode else Charsets.US_ASCII).removeSuffix(";1").removeSuffix(".")
                        val e = extent(offset)
                        require(name.isNotEmpty() && name !in listOf(".", "..") && '/' !in name && '\\' !in name && '\u0000' !in name)
                        require(result.size < 500_000 && (data[offset + 25].toInt() and 128) == 0) { "不支持多段 ISO 条目" }
                        val path = prefix + name
                        result[path] = e
                        if (e.directory) queue.addLast("$path/" to e)
                    }
                    offset += len
                }
            }
        }
        result
    }

    fun open(file: File, extent: Extent): InputStream = object : InputStream() {
        private val raw = RandomAccessFile(file, "r").apply { seek(extent.offset) }
        private var left = extent.size
        override fun read(): Int = if (left == 0L) -1 else raw.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 0L) return -1
            return raw.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
        override fun close() = raw.close()
    }
}
