package com.cufiles.data

import com.cufiles.core.ArchivePaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipMethod
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.BufferedOutputStream
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.CheckedOutputStream

internal enum class PackingLevel(val preset: Int) {
    STORE(-1), ZERO(0), FAST(1), TWO(2), THREE(3), FOUR(4), NORMAL(5), SIX(6), SEVEN(7), EIGHT(8), HIGH(9);

    fun title(format: PackingFormat, encrypted: Boolean): String = when {
        this == STORE -> "仅存储"
        format.usesBzip(encrypted) -> "$preset 级 · ${preset * 100} KB 块"
        this == format.defaultLevel -> "$preset 级 · 标准压缩"
        this == ZERO || (this == FAST && !format.usesLzma) -> "$preset 级 · 最快"
        this == HIGH -> "9 级 · 最高压缩率"
        this == THREE -> "3 级 · 快速压缩"
        else -> "$preset 级"
    }
}

internal enum class PackingFormat(
    val label: String, val suffix: String, val password: Boolean = false,
    val single: Boolean = false,
) {
    ZIP("ZIP", ".zip", true), ZIPX("ZIPX", ".zipx", true), SEVEN("7Z", ".7z", true),
    RAR("RAR", ".rar", password = true), TGZ("TAR.GZ", ".tar.gz"), TBZ("TAR.BZ2", ".tar.bz2"),
    ISO("ISO", ".iso"), TAR("TAR", ".tar"), TXZ("TAR.XZ", ".tar.xz"),
    GZ("GZ", ".gz", single = true), BZ2("BZ2", ".bz2", single = true), XZ("XZ", ".xz", single = true);

    val usesLzma: Boolean get() = this == SEVEN || this == TXZ || this == XZ
    fun usesBzip(encrypted: Boolean) = this == BZ2 || this == TBZ || (this == ZIPX && !encrypted)
    val defaultLevel: PackingLevel get() = when {
        this == RAR || this == ISO || this == TAR -> PackingLevel.STORE
        usesLzma -> PackingLevel.FOUR
        else -> PackingLevel.NORMAL
    }

    /** LZMA2 的预设 0 仍然压缩。BZIP2 的 1..9 对应块大小，没有直存编码。 */
    fun levels(encrypted: Boolean, heap: Long = Runtime.getRuntime().maxMemory()): List<PackingLevel> = when {
        defaultLevel == PackingLevel.STORE -> listOf(PackingLevel.STORE)
        usesLzma -> PackingLevel.entries.filter { it == PackingLevel.STORE ||
            LZMA2Options(it.preset).encoderMemoryUsage * 1024L < heap * 2 / 3 }
        encrypted && (this == ZIP || this == ZIPX) -> listOf(PackingLevel.STORE, PackingLevel.FAST,
            PackingLevel.THREE, PackingLevel.NORMAL, PackingLevel.HIGH)
        this == BZ2 || this == TBZ -> PackingLevel.entries.filter { it.preset > 0 }
        else -> PackingLevel.entries.filter { it != PackingLevel.ZERO }
    }
    val canHideNames: Boolean get() = this == SEVEN || this == RAR
    fun fileName(input: String): String {
        val name = input.trim()
        require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\u0000' !in name && '\\' !in name) { "请输入有效的压缩包名称" }
        return if (name.endsWith(suffix, true)) name else name + suffix
    }
}

internal data class PackRequest(
    val sources: List<File>, val target: File, val format: PackingFormat, val level: PackingLevel,
    val removeOriginals: Boolean,
    val hideNames: Boolean = false,
)

internal data class PackProgress(val phase: String, val name: String, val bytes: Long, val total: Long)
internal data class PackResult(val archive: File, val kept: Int)
internal data class PackItem(val file: File, val name: String, val dir: Boolean, val size: Long, val time: Long) {
    var digest: ByteArray? = null
}

/** 输出写在目标目录内的临时文件。只在封包成功、校验通过并发布后才处理源文件。 */
internal object Compression {
    private const val BUFFER = 128 * 1024

    suspend fun create(request: PackRequest, password: CharArray?, progress: (PackProgress) -> Unit): PackResult =
        withContext(Dispatchers.IO) {
            val target = request.target
            val folder = target.parentFile ?: throw IOException("目标目录不存在")
            require(folder.isDirectory && folder.canWrite()) { "目标目录不可写" }
            require(request.sources.isNotEmpty()) { "没有选中条目" }
            require(!target.exists()) { "同名文件已存在，请修改名称" }
            require(!request.format.single || request.sources.singleOrNull()?.isFile == true) { "该格式仅支持单个文件" }
            require(password == null || request.format.password) { "所选格式不支持加密" }
            require(!request.hideNames || request.format.canHideNames && password != null && password.isNotEmpty()) {
                "隐藏文件名需要使用 7Z 或 RAR 并输入密码"
            }
            val level = if (request.format.defaultLevel == PackingLevel.STORE) PackingLevel.STORE else request.level
            require(level in request.format.levels(password != null)) { "所选压缩等级不适用于此格式或超出设备内存限制" }
            if (request.format.usesLzma && level != PackingLevel.STORE) {
                val runtime = Runtime.getRuntime()
                val available = runtime.maxMemory() - runtime.totalMemory() + runtime.freeMemory()
                require(LZMA2Options(level.preset).encoderMemoryUsage * 1024L + 16L * 1024 * 1024 < available) {
                    "可用内存不足，请降低压缩等级"
                }
            }
            require(request.format.fileName(target.name) == target.name) { "文件名与格式不匹配" }
            progress(PackProgress("正在统计", target.name, 0, -1))
            val items = ArrayList<PackItem>()
            val pending = ArrayDeque<Pair<File, String>>()
            val dest = folder.canonicalFile
            val mounts = StoragePaths.mountTypes().keys
            request.sources.asReversed().forEach { file ->
                require(file.parent != null && file.absolutePath !in mounts && file.absolutePath != StoragePaths.PRIMARY) { "不能打包存储根目录" }
                val source = file.canonicalFile
                require(!file.isDirectory || (dest != source && !dest.path.startsWith(source.path + "/"))) { "不能把压缩包保存到源文件夹内" }
                pending.addLast(file to file.name)
            }
            val names = HashSet<String>()
            while (pending.isNotEmpty()) {
                ensureActive()
                val (file, name) = pending.removeLast()
                require(file.exists() && file.canRead()) { "无法读取「${file.name}」" }
                require(ArchiveEntryNames.normalize(name) == name && names.add(name)) { "重名或无效条目「$name」" }
                require(!link(file) && file.absolutePath !in mounts) { "不支持打包符号链接或挂载点「$name」" }
                val dir = file.isDirectory
                require(dir || file.isFile) { "不支持的条目「$name」" }
                items += PackItem(file, name, dir, if (dir) 0 else file.length(), file.lastModified())
                if (dir) {
                    val children = file.listFiles() ?: throw IOException("无法读取「$name」的内容")
                    children.forEach { pending.addLast(it to "$name/${it.name}") }
                }
            }
            val total = items.sumOf { it.size }
            require(password == null || items.any { !it.dir && (it.size > 0 || request.format != PackingFormat.SEVEN) }) { "空目录或空数据无法加密" }
            val temp = File.createTempFile(".cufiles-", request.format.suffix, folder)
            val buffer = ByteArray(BUFFER)
            var done = 0L
            var updated = 0L
            fun writeItem(item: PackItem, output: OutputStream) {
                ensureActive()
                if (item.dir) return
                check(!link(item.file)) { "源文件已变化" }
                val digest = if (request.removeOriginals) MessageDigest.getInstance("SHA-256") else null
                val before = done
                item.file.inputStream().use { input ->
                    while (true) {
                        ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest?.update(buffer, 0, n)
                        output.write(buffer, 0, n)
                        done += n
                        val now = System.nanoTime()
                        if (now - updated >= 32_000_000L) {
                            updated = now
                            progress(PackProgress("正在压缩", item.file.name, done, total))
                        }
                    }
                }
                check(done - before == item.size && item.file.lastModified() == item.time) { "源文件已变化，请重试" }
                item.digest = digest?.digest()
            }
            try {
                encode(temp, items, request.format, level, password, request.hideNames, ::writeItem)
                ensureActive()
                progress(PackProgress("正在校验", target.name, done, total))
                val reader = ArchiveReader()
                if (request.hideNames) {
                    check(reader.list(temp.path, "").exceptionOrNull() is ArchivePasswordRequired) { "无法验证文件名加密，已停止保存" }
                }
                if (password != null) ArchivePasswords.unlock(temp.path, password).getOrThrow()
                val root = reader.list(temp.path, "").getOrThrow()
                check(root.isNotEmpty()) { "未能写入压缩包目录" }
                if (request.removeOriginals) {
                    for (item in items) {
                        ensureActive()
                        val key = if (request.format.single) root.single().path else item.name
                        val entry = reader.stat(temp.path, key).getOrThrow()
                        check(entry != null && entry.isDirectory == item.dir) { "压缩包缺少「${item.name}」" }
                        if (!item.dir) {
                            val hash = MessageDigest.getInstance("SHA-256")
                            reader.openEntryStream(temp.path, key).getOrThrow().use { input ->
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    hash.update(buffer, 0, n)
                                }
                            }
                            check(hash.digest().contentEquals(item.digest)) { "校验失败，已保留原始文件" }
                        }
                    }
                }
                ensureActive()
                check(target.createNewFile()) { "同名文件已存在，请修改名称" }
                if (!temp.renameTo(target)) {
                    if (target.length() == 0L) target.delete()
                    throw IOException("无法保存到目标目录")
                }
                var kept = 0
                if (request.removeOriginals) {
                    progress(PackProgress("正在删除源文件", target.name, done, total))
                    // 只删已校验的原始条目，绝不递归删除压缩期间出现的新文件。
                    for (item in items.asReversed()) {
                        ensureActive()
                        val f = item.file
                        val same = !link(f) && f.isDirectory == item.dir && (item.dir ||
                            f.length() == item.size && f.lastModified() == item.time && runCatching {
                                val digest = MessageDigest.getInstance("SHA-256")
                                f.inputStream().use { input ->
                                    while (true) {
                                        ensureActive()
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        digest.update(buffer, 0, n)
                                    }
                                }
                                digest.digest().contentEquals(item.digest)
                            }.getOrDefault(false))
                        if (!same || !target.isFile || !f.delete()) kept++
                    }
                }
                PackResult(target, kept)
            } finally {
                ArchivePasswords.forget(temp.path)
                temp.delete()
            }
        }

    private fun link(file: File): Boolean = if (android.os.Build.VERSION.SDK_INT in 24..25) {
        android.system.OsConstants.S_ISLNK(android.system.Os.lstat(file.path).st_mode)
    } else java.nio.file.Files.isSymbolicLink(file.toPath())

    private fun encode(
        file: File, items: List<PackItem>, format: PackingFormat, level: PackingLevel,
        secret: CharArray?, hideNames: Boolean, write: (PackItem, OutputStream) -> Unit,
    ) {
        if (format == PackingFormat.SEVEN) {
            val out = if (secret == null) SevenZOutputFile(file) else SevenZOutputFile(file, secret)
            out.use { seven ->
                if (level == PackingLevel.STORE) seven.setContentCompression(SevenZMethod.COPY)
                else seven.setContentMethods(listOf(SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(level.preset))))
                val stream = object : OutputStream() {
                    override fun write(b: Int) = seven.write(b)
                    override fun write(b: ByteArray, off: Int, len: Int) = seven.write(b, off, len)
                }
                for (item in items) {
                    seven.putArchiveEntry(SevenZArchiveEntry().apply {
                        name = item.name
                        isDirectory = item.dir
                        lastModifiedDate = java.util.Date(item.time)
                    })
                    write(item, stream)
                    seven.closeArchiveEntry()
                }
            }
            if (hideNames) org.apache.commons.compress.archivers.sevenz.SevenZHeaderEncryption.protect(file, requireNotNull(secret))
            return
        }
        if (format == PackingFormat.RAR) return StoredRar.write(file, items, secret, hideNames, write)
        if (format == PackingFormat.ISO) return IsoImage.write(file, items, write)
        BufferedOutputStream(file.outputStream(), BUFFER).use { raw ->
            if (format == PackingFormat.ZIP || format == PackingFormat.ZIPX) {
                // ZIPX 使用扩展的 BZIP2 方法，写入时只暂存一个条目。加密时用 WinZip AES + Deflate。
                if (format == PackingFormat.ZIPX && secret == null && level != PackingLevel.STORE) {
                    val spool = File.createTempFile(".cufiles-", ".part", file.parentFile)
                    try {
                        ZipArchiveOutputStream(raw).use { zip ->
                            for (item in items) {
                                val crc = CRC32()
                                spool.outputStream().buffered(BUFFER).use { tmp ->
                                    if (!item.dir) BZip2CompressorOutputStream(tmp, level.preset)
                                        .use { bz -> write(item, CheckedOutputStream(bz, crc)) }
                                }
                                val entry = ZipArchiveEntry(item.name + if (item.dir) "/" else "").apply {
                                    time = item.time
                                    size = item.size
                                    compressedSize = spool.length()
                                    this.crc = crc.value
                                    method = if (item.dir) ZipMethod.STORED.code else ZipMethod.BZIP2.code
                                }
                                spool.inputStream().use { zip.addRawArchiveEntry(entry, it) }
                            }
                        }
                    } finally { spool.delete() }
                    return
                }
                if (secret == null && level != PackingLevel.STORE) {
                    ZipArchiveOutputStream(raw).use { zip ->
                        zip.setLevel(level.preset)
                        for (item in items) {
                            zip.putArchiveEntry(ZipArchiveEntry(item.name + if (item.dir) "/" else "").apply {
                                time = item.time
                                size = item.size
                            })
                            write(item, zip)
                            zip.closeArchiveEntry()
                        }
                    }
                    return
                }
                ZipOutputStream(raw, secret).use { zip ->
                    for (item in items) {
                        val parameters = ZipParameters().apply {
                            fileNameInZip = item.name + if (item.dir) "/" else ""
                            lastModifiedFileTime = item.time
                            entrySize = item.size
                            if (level == PackingLevel.STORE) compressionMethod = CompressionMethod.STORE
                            else compressionLevel = CompressionLevel.values().first { it.level == level.preset }
                            if (secret != null && !item.dir) {
                                isEncryptFiles = true
                                encryptionMethod = EncryptionMethod.AES
                                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                            }
                        }
                        zip.putNextEntry(parameters)
                        write(item, zip)
                        zip.closeEntry()
                    }
                }
                return
            }
            val stream = when (format) {
                PackingFormat.GZ, PackingFormat.TGZ -> GzipCompressorOutputStream(raw, GzipParameters().apply {
                    compressionLevel = level.preset.coerceAtLeast(0)
                    if (format.single && items.single().name.all { it.code in 32..126 }) fileName = items.single().name
                })
                PackingFormat.BZ2, PackingFormat.TBZ -> BZip2CompressorOutputStream(raw, level.preset)
                PackingFormat.XZ, PackingFormat.TXZ -> if (level == PackingLevel.STORE) storedXz(raw)
                    else XZOutputStream(raw, LZMA2Options(level.preset))
                else -> raw
            }
            if (format.single) stream.use { write(items.single(), it) }
            else TarArchiveOutputStream(stream, "UTF-8").use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                tar.setAddPaxHeadersForNonAsciiNames(true)
                for (item in items) {
                    tar.putArchiveEntry(TarArchiveEntry(item.name + if (item.dir) "/" else "").apply {
                        size = item.size
                        setModTime(item.time)
                    })
                    write(item, tar)
                    tar.closeArchiveEntry()
                }
            }
        }
    }

    /** XZ for Java 1.10 的无压缩写入跨越 64 KiB 块时不会递增源数组偏移。
     * 在流边界分割每一次写入，TAR 的头、数据和填充也共同计入偏移。 */
    private fun storedXz(raw: OutputStream): OutputStream {
        val xz = XZOutputStream(raw, LZMA2Options(0).apply { mode = LZMA2Options.MODE_UNCOMPRESSED })
        return object : OutputStream() {
            private var used = 0
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                var pos = off
                var remaining = len
                while (remaining > 0) {
                    val count = minOf(remaining, 65536 - used)
                    xz.write(b, pos, count)
                    used = (used + count) % 65536
                    pos += count
                    remaining -= count
                }
            }
            override fun flush() { xz.flush(); used = 0 }
            override fun close() = xz.close()
        }
    }
}
