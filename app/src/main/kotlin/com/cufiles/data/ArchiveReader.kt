package com.cufiles.data

import com.cufiles.core.ArchivePaths
import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import com.cufiles.core.Paths
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * 只读支持的压缩格式（0.1.81）。
 *
 * 目前读取（浏览 + 解压到其他位置）支持：
 * - ZIP 家族：zip / zipx / jar / war / ear / sar / aar
 * - RAR4、RAR5、7Z（支持目录加密）及 ISO 9660 / Joliet
 * - TAR 家族：tar / tar.gz / tgz / tar.bz2 / tbz / tbz2 / tar.xz / txz
 * - 单文件压缩流：gz / gzip / bz2 / bzip2 / xz（打开后显示为一个文件）
 *
 * ACE / ZSTD / LZ4 等暂不支持读取。
 */
enum class ArchiveFormat(val label: String) {
    ZIP("ZIP"),
    RAR("RAR"),
    SEVEN_Z("7Z"),
    TAR("TAR"),
    TAR_GZ("TAR.GZ"),
    TAR_BZ2("TAR.BZ2"),
    TAR_XZ("TAR.XZ"),
    GZIP("GZIP"),
    BZIP2("BZIP2"),
    XZ("XZ"),
    ISO("ISO"),
}

/** 压缩格式识别（0.1.81，纯字符串）。 */
object ArchiveFormats {

    private val zipExtensions = setOf("zip", "zipx", "jar", "war", "ear", "sar", "aar") + splitApkExtensions

    /** 当前明确不支持读取、但属于「压缩包」的常见扩展名（点击时给出明确原因）。 */
    private val unsupportedExtensions = setOf(
        "cab", "img", "vhd", "vhdx", "vmdk", "vdi", "qcow", "qcow2",
        "wim", "esd", "swm", "arj", "ace", "arc", "lha", "lzh", "sit", "sitx", "sea",
        "zst", "zstd", "lz4", "lz", "lzo", "z", "xpi", "crx", "lzma",
    )

    /** 根据文件名（含多段后缀）判断是否可读，并给出格式；不支持返回 `null`。 */
    fun formatOf(name: String): ArchiveFormat? {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".tbz") ->
                ArchiveFormat.TAR_BZ2
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> ArchiveFormat.TAR_XZ
            lower.endsWith(".tar") -> ArchiveFormat.TAR
            lower.endsWith(".7z") -> ArchiveFormat.SEVEN_Z
            lower.endsWith(".rar") -> ArchiveFormat.RAR
            lower.endsWith(".iso") -> ArchiveFormat.ISO
            lower.endsWith(".gz") || lower.endsWith(".gzip") -> ArchiveFormat.GZIP
            lower.endsWith(".bz2") || lower.endsWith(".bzip2") -> ArchiveFormat.BZIP2
            lower.endsWith(".xz") -> ArchiveFormat.XZ
            lower.substringAfterLast('.', "").let { it in zipExtensions } -> ArchiveFormat.ZIP
            else -> null
        }
    }

    /** 是否支持直接读取。 */
    fun isSupportedName(name: String): Boolean = formatOf(name) != null

    /** 是否是压缩包候选（支持读取的，或已知但不支持的压缩格式）。 */
    fun isCandidateName(name: String): Boolean {
        if (isSupportedName(name)) return true
        val ext = Paths.extension(name)
        // Paths.extension 只认最后一段；多段名（如 .tar.zst）不在支持列表里。
        return ext in unsupportedExtensions
    }

    /** 明确不支持的压缩包提示。 */
    fun unsupportedMessage(name: String): String {
        val ext = Paths.extension(name).ifEmpty { "该格式" }
        return "暂不支持读取 .$ext 压缩包（目前支持 ZIP / ZIPX / RAR / TAR / 7Z / ISO / GZ / BZ2 / XZ 及常见组合）"
    }
}

/** 压缩包内一个目录/文件（0.1.81）。路径以 `/` 分隔、相对压缩包根，不含首尾 `/`。 */
data class ArchiveEntryNode(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    /** 文件解压后大小；`-1` = 未知（个别单文件压缩流）。目录恒为 `-1`。 */
    val size: Long,
    val lastModified: Long,
    /** 归档内原始条目名（用于回到压缩包读取对应条目；目录 / 推断目录为空）。 */
    val rawName: String? = null,
    val packedSize: Long? = null,
    val method: String? = null,
    val crc32: Long? = null,
    val comment: String? = null,
    val recordedTime: Long? = null,
    val protectedEntry: Boolean? = null,
)

internal data class ArchiveProperties(
    val format: String, val encrypted: Boolean, val archiveBytes: Long,
    val entry: ArchiveEntryNode, val originalBytes: Long?, val contents: ArchiveTreeStats?,
)

/** 压缩包读取失败的专用异常（message 直接面向用户）。 */
class ArchiveReadException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * 压缩包只读引擎（0.1.81）。
 *
 * 列目录、查条目、打开条目输入流，创建归档由 [Compression] 负责。
 * 按文件身份、头尾指纹和密码会话缓存最多 8 棵归档树，文件替换后重新读取。
 *
 * 所有公共方法都返回 [Result]，异常统一折成带中文原因的 [ArchiveReadException]，不向 UI 抛出。
 */
class ArchiveReader {

    private data class CacheKey(val identity: ArchiveIdentity, val generation: Long)

    private class ArchiveTree(
        val archivePath: String,
        val format: ArchiveFormat,
        val modified: Long,
        val nodes: Map<String, ArchiveEntryNode>,
        val identity: ArchiveIdentity,
        val encrypted: Boolean,
        val isoEntries: Map<String, IsoImage.Extent>,
    ) {
        val root = ArchiveEntryNode(
            path = "",
            name = Paths.name(archivePath),
            isDirectory = true,
            size = -1L,
            lastModified = modified,
        )

        fun node(inner: String): ArchiveEntryNode? = if (inner.isEmpty()) root else nodes[inner]

        fun children(inner: String): List<ArchiveEntryNode> {
            val prefix = if (inner.isEmpty()) "" else "$inner/"
            return nodes.values.filter { node ->
                node.path.startsWith(prefix) &&
                    node.path.length > prefix.length &&
                    !node.path.substring(prefix.length).contains('/')
            }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    }

    private val lock = Any()
    private val cache = object : LinkedHashMap<CacheKey, ArchiveTree>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, ArchiveTree>?): Boolean =
            size > MAX_CACHED_TREES
    }
    private val measuredSizes = object : LinkedHashMap<String, Long>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > MAX_CACHED_SIZES
    }

    /** 列出压缩包内 [innerPath] 的直接子项（`""` = 压缩包根）。 */
    fun list(archivePath: String, innerPath: String): Result<List<ArchiveEntryNode>> =
        read(archivePath) { file ->
            val tree = treeOf(file)
            val inner = ArchivePaths.normalizeInner(innerPath)
            val node = tree.node(inner)
                ?: throw ArchiveReadException("压缩包内不存在：${inner.ifEmpty { "/" }}")
            if (!node.isDirectory) throw ArchiveReadException("压缩包内不是文件夹：$inner")
            tree.children(inner)
        }

    /** 查压缩包内条目；根永远存在且是目录；不存在返回成功 `null`。 */
    fun stat(archivePath: String, innerPath: String): Result<ArchiveEntryNode?> =
        read(archivePath) { file ->
            val tree = treeOf(file)
            tree.node(ArchivePaths.normalizeInner(innerPath))
        }

    /** 打开包内文件的输入流（调用方负责 close；关闭时释放底层压缩包句柄）。 */
    fun openEntryStream(archivePath: String, innerPath: String): Result<InputStream> =
        read(archivePath) { file ->
            val tree = treeOf(file)
            val inner = ArchivePaths.normalizeInner(innerPath)
            val node = tree.node(inner)
                ?: throw ArchiveReadException("压缩包内不存在：${inner.ifEmpty { "/" }}")
            if (node.isDirectory) throw ArchiveReadException("不能读取文件夹：$inner")
            openStream(file, tree, node, inner)
        }

    /**
     * 文件解压后大小：优先用归档元数据，未知（如单文件 bz2/xz）时才真正解压统计。
     * 结果缓存，避免复制时反复解压同一文件。
     */
    fun entrySize(archivePath: String, innerPath: String): Result<Long> =
        read(archivePath) { file ->
            val tree = treeOf(file)
            val inner = ArchivePaths.normalizeInner(innerPath)
            val node = tree.node(inner)
                ?: throw ArchiveReadException("压缩包内不存在：${inner.ifEmpty { "/" }}")
            if (node.isDirectory) -1L else sizeOf(file, tree, node, inner)
        }

    /** 递归统计包内目录的未压缩大小与条目数。 */
    fun treeStats(archivePath: String, innerPath: String): Result<ArchiveTreeStats> =
        read(archivePath) { file ->
            val tree = treeOf(file)
            val inner = ArchivePaths.normalizeInner(innerPath)
            treeStats(file, tree, inner)
        }

    /** 使用未过滤的目录树。已知大小的加密条目不需要打开内容流。 */
    private fun treeStats(file: File, tree: ArchiveTree, inner: String): ArchiveTreeStats {
        val start = tree.node(inner) ?: throw ArchiveReadException("压缩包内不存在：${inner.ifEmpty { "/" }}")
        if (!start.isDirectory) throw ArchiveReadException("压缩包内不是文件夹：$inner")
        val prefix = if (inner.isEmpty()) "" else "$inner/"
        return sumEntries(file, tree) { it.startsWith(prefix) }
    }

    /** 一次遍历聚合同一个目录下的多选文件和子树，按完整路径段匹配。 */
    internal fun selectionStats(path: String, selected: Set<String>): Result<ArchiveTreeStats> = read(path) { file ->
        val tree = treeOf(file)
        val parent = selected.first().substringBeforeLast('/', "")
        val prefix = if (parent.isEmpty()) "" else "$parent/"
        sumEntries(file, tree) { key ->
            key.startsWith(prefix) && prefix + key.removePrefix(prefix).substringBefore('/') in selected
        }
    }

    private inline fun sumEntries(file: File, tree: ArchiveTree, include: (String) -> Boolean): ArchiveTreeStats {
        var bytes = 0L
        var files = 0
        var dirs = 0
        for (node in tree.nodes.values) {
            if (!include(node.path)) continue
            if (node.isDirectory) dirs++ else {
                files++
                val size = sizeOf(file, tree, node, node.path)
                if (size > 0L) bytes += size
            }
        }
        return ArchiveTreeStats(bytes = bytes, files = files, directories = dirs)
    }

    internal fun properties(path: String, entryPath: String): Result<ArchiveProperties> = read(path) { file ->
        val tree = treeOf(file)
        val inner = ArchivePaths.normalizeInner(entryPath)
        val entry = tree.node(inner) ?: throw ArchiveReadException("没有找到该条目")
        val stats = if (entry.isDirectory) runCatching { treeStats(file, tree, inner) }.getOrNull() else null
        val bytes = if (entry.isDirectory) stats?.bytes else runCatching { sizeOf(file, tree, entry, inner) }.getOrNull()
        ArchiveProperties(if (file.extension.equals("zipx", true)) "ZIPX" else tree.format.label,
            tree.encrypted, tree.identity.bytes, entry, bytes, stats)
    }

    // ────────────────────────────── 内部实现

    /** 复制前重新检查实际文件身份和加密状态。 */
    internal fun needsPassword(archivePath: String): Boolean {
        val result = read(archivePath) { file ->
            val tree = treeOf(file)
            tree.encrypted && !ArchivePasswords.hasPassword(tree.identity)
        }
        return result.getOrElse { it is ArchivePasswordRequired }
    }

    private fun <T> read(archivePath: String, block: (File) -> T): Result<T> {
        val normalized = Paths.normalize(archivePath)
        val file = File(normalized)
        return try {
            if (!file.exists() || !file.isFile) {
                ArchivePasswords.forget(normalized)
                throw ArchiveReadException("压缩包不存在：$normalized")
            }
            Result.success(block(file))
        } catch (e: ArchiveReadException) {
            Result.failure(e)
        } catch (e: Throwable) {
            if (ArchivePasswords.isMissingPassword(e)) return Result.failure(ArchivePasswordRequired(normalized))
            val name = file.name
            val detail = e.message?.takeIf { it.isNotBlank() } ?: "文件损坏或格式不受支持"
            Result.failure(
                ArchiveReadException("无法读取压缩包「$name」：$detail", e),
            )
        }
    }

    private fun treeOf(file: File): ArchiveTree {
        val id = ArchiveIdentity.of(file)
        val key = CacheKey(id, ArchivePasswords.generation)
        synchronized(lock) { cache[key] }?.let { return it }
        val format = resolveFormat(file)
        val password = ArchivePasswords.password(id)
        val tree = try {
            buildTree(file, format, id, password)
        } catch (error: Exception) {
            if (ArchivePasswords.isMissingPassword(error)) ArchivePasswords.mark(id)
            throw error
        } finally { password?.fill('\u0000') }
        if (tree.encrypted) ArchivePasswords.mark(id) else ArchivePasswords.forget(file.absolutePath)
        synchronized(lock) { cache[key] = tree }
        return tree
    }

    private fun resolveFormat(file: File): ArchiveFormat {
        val byName = ArchiveFormats.formatOf(file.name)
            ?: throw ArchiveReadException(ArchiveFormats.unsupportedMessage(file.name))
        // `.gz` 可能其实是 tar.gz（改名后）：嗅探解压后前 512 字节的 TAR 魔数。
        if (byName == ArchiveFormat.GZIP && looksLikeTarGzip(file)) return ArchiveFormat.TAR_GZ
        return byName
    }

    private fun looksLikeTarGzip(file: File): Boolean = runCatching {
        FileInputStream(file).use { raw ->
            GzipCompressorInputStream(BufferedInputStream(raw)).use { gz ->
                val head = ByteArray(TAR_BLOCK)
                var n = 0
                while (n < TAR_BLOCK) {
                    val r = gz.read(head, n, TAR_BLOCK - n)
                    if (r < 0) break
                    n += r
                }
                n == TAR_BLOCK && TarArchiveInputStream.matches(head, n)
            }
        }
    }.getOrDefault(false)

    private fun buildTree(file: File, format: ArchiveFormat, identity: ArchiveIdentity, password: CharArray?): ArchiveTree {
        val builder = TreeBuilder(file.lastModified())
        var iso = emptyMap<String, IsoImage.Extent>()
        when (format) {
            ArchiveFormat.ZIP -> buildZipTree(file, builder)
            ArchiveFormat.RAR -> buildRarTree(file, builder, password)
            ArchiveFormat.SEVEN_Z -> buildSevenZTree(file, builder, password)
            ArchiveFormat.ISO -> {
                iso = IsoImage.read(file)
                iso.forEach { (name, extent) -> builder.add(name, extent.directory, extent.size, file.lastModified()) }
            }
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ ->
                buildTarTree(file, format, builder)
            ArchiveFormat.GZIP, ArchiveFormat.BZIP2, ArchiveFormat.XZ ->
                buildSingleStreamTree(file, format, builder)
        }
        return ArchiveTree(
            archivePath = file.absolutePath,
            format = format,
            modified = file.lastModified(),
            nodes = builder.build(),
            encrypted = builder.encrypted,
            identity = identity,
            isoEntries = iso,
        )
    }

    private fun buildZipTree(file: File, builder: TreeBuilder) {
        ZipFile(file).use { zip ->
            val entries = zip.entries
            while (entries.hasMoreElements()) {
                val entry: ZipArchiveEntry = entries.nextElement()
                if (entry.generalPurposeBit.usesEncryption()) builder.encrypted = true
                builder.add(
                    rawName = entry.name,
                    isDirectory = entry.isDirectory,
                    size = entry.size,
                    modified = entry.time.takeIf { it > 0L } ?: 0L,
                    packedSize = entry.compressedSize.takeIf { it >= 0 },
                    method = when (entry.method) {
                        0 -> "Store"
                        8 -> "Deflate"
                        9 -> "Deflate64"
                        12 -> "BZIP2"
                        14 -> "LZMA"
                        99 -> "WinZip AES"
                        else -> "ZIP #${entry.method}"
                    },
                    crc32 = entry.crc.takeIf { it >= 0 && (it != 0L || entry.method != 99) },
                    comment = entry.comment?.takeIf { it.isNotBlank() },
                    protectedEntry = entry.generalPurposeBit.usesEncryption(),
                )
            }
        }
    }

    private fun buildSevenZTree(file: File, builder: TreeBuilder, password: CharArray?) {
        (if (password == null) SevenZFile(file) else SevenZFile(file, password)).use { sevenZ ->
            for (entry: SevenZArchiveEntry in sevenZ.entries) {
                builder.add(
                    rawName = entry.name,
                    isDirectory = entry.isDirectory,
                    size = if (entry.hasStream()) entry.size else 0L,
                    // 7Z 条目不保证带时间戳：直接取 lastModifiedDate 会抛 UnsupportedOperationException。
                    modified = runCatching { entry.lastModifiedDate?.time ?: 0L }.getOrDefault(0L),
                    crc32 = entry.crcValue.takeIf { entry.hasCrc },
                )
            }
            // 文件名可读时，只查看解码器描述，不展开文件正文。
            try {
                while (true) {
                    val entry = sevenZ.nextEntry ?: break
                    entry.contentMethods?.let { methods ->
                        builder.setMethods(entry.name, methods.joinToString(" + ") { it.method.name },
                            methods.any { it.method == SevenZMethod.AES256SHA256 })
                    }
                    if (entry.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true) {
                        builder.encrypted = true
                        break
                    }
                }
            } catch (e: IOException) {
                if (ArchivePasswords.isMissingPassword(e)) builder.encrypted = true
            }
            if (password != null) builder.encrypted = true
        }
    }

    private fun buildRarTree(file: File, builder: TreeBuilder, password: CharArray?) {
        (if (password == null) Archive(file) else Archive(file, String(password))).use { archive ->
            builder.encrypted = archive.isPasswordProtected
            if (archive.isEncrypted && password == null && archive.fileHeaders.isEmpty()) throw ArchivePasswordRequired(file.path)
            for (header in archive.fileHeaders) {
                val name = header.fileName ?: continue
                builder.add(
                    rawName = name,
                    isDirectory = header.isDirectory,
                    size = header.fullUnpackSize,
                    modified = runCatching { header.mTime?.time ?: 0L }.getOrDefault(0L),
                    packedSize = header.fullPackSize.takeIf { it >= 0 },
                    crc32 = if (header.hasFileCrc() && !header.isEncrypted) header.fileCRC.toLong() and 0xffffffffL else null,
                    protectedEntry = header.isEncrypted,
                )
            }
        }
    }

    private fun buildTarTree(file: File, format: ArchiveFormat, builder: TreeBuilder) {
        openTarStream(file, format).use { tar ->
            while (true) {
                val entry: TarArchiveEntry = tar.nextEntry ?: break
                builder.add(
                    rawName = entry.name,
                    isDirectory = entry.isDirectory,
                    size = entry.size,
                    modified = runCatching { entry.lastModifiedDate?.time ?: 0L }.getOrDefault(0L),
                )
            }
        }
    }

    private fun buildSingleStreamTree(file: File, format: ArchiveFormat, builder: TreeBuilder) {
        val entryName = when (format) {
            ArchiveFormat.GZIP -> gzipEntryName(file)
            else -> stripSingleSuffix(file.name, format)
        }
        val size = if (format == ArchiveFormat.GZIP) gzipUncompressedSize(file) else -1L
        builder.add(
            rawName = entryName,
            isDirectory = false,
            size = size,
            modified = file.lastModified(),
        )
    }

    private fun gzipEntryName(file: File): String {
        val headerName = runCatching {
            FileInputStream(file).use { raw ->
                GzipCompressorInputStream(BufferedInputStream(raw)).use { gz ->
                    gz.metaData.fileName
                }
            }
        }.getOrNull()
        val fromHeader = headerName
            ?.replace('\\', '/')
            ?.substringAfterLast('/')
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "." && it != ".." }
        return fromHeader ?: stripSingleSuffix(file.name, ArchiveFormat.GZIP)
    }

    private fun stripSingleSuffix(name: String, format: ArchiveFormat): String {
        val lower = name.lowercase()
        val suffixes = when (format) {
            ArchiveFormat.GZIP -> listOf(".gzip", ".gz")
            ArchiveFormat.BZIP2 -> listOf(".bzip2", ".bz2")
            ArchiveFormat.XZ -> listOf(".xz")
            else -> emptyList()
        }
        val hit = suffixes.firstOrNull { lower.endsWith(it) }
        val base = if (hit != null) name.dropLast(hit.length) else name
        return base.ifEmpty { name }
    }

    /** GZIP 尾 4 字节是未压缩大小 mod 2^32（小端）；读取失败时返回 -1，交给按需解压统计。 */
    private fun gzipUncompressedSize(file: File): Long = runCatching {
        if (file.length() < 18L) return@runCatching -1L
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(file.length() - 4L)
            val b = ByteArray(4)
            raf.readFully(b)
            (b[0].toLong() and 0xFFL) or
                ((b[1].toLong() and 0xFFL) shl 8) or
                ((b[2].toLong() and 0xFFL) shl 16) or
                ((b[3].toLong() and 0xFFL) shl 24)
        }
    }.getOrDefault(-1L)

    private fun openTarStream(file: File, format: ArchiveFormat): TarArchiveInputStream {
        val raw = FileInputStream(file)
        val base: InputStream = when (format) {
            ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(BufferedInputStream(raw))
            ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(BufferedInputStream(raw))
            ArchiveFormat.TAR_XZ -> XZCompressorInputStream(BufferedInputStream(raw))
            else -> raw
        }
        return TarArchiveInputStream(base)
    }

    private fun openSingleCompressedStream(file: File, format: ArchiveFormat): InputStream {
        val raw = FileInputStream(file)
        val compressed: InputStream = when (format) {
            ArchiveFormat.GZIP -> GzipCompressorInputStream(BufferedInputStream(raw))
            ArchiveFormat.BZIP2 -> BZip2CompressorInputStream(BufferedInputStream(raw))
            ArchiveFormat.XZ -> XZCompressorInputStream(BufferedInputStream(raw))
            else -> raw
        }
        return CloseBothInputStream(compressed, raw)
    }

    private fun openStream(
        file: File,
        tree: ArchiveTree,
        node: ArchiveEntryNode,
        inner: String,
    ): InputStream {
        if (tree.encrypted && !ArchivePasswords.hasPassword(tree.identity)) throw ArchivePasswordRequired(file.path)
        return when (tree.format) {
        ArchiveFormat.ISO -> IsoImage.open(file, tree.isoEntries.getValue(inner))
        ArchiveFormat.ZIP -> if (tree.encrypted) {
            val secret = ArchivePasswords.password(tree.identity) ?: throw ArchivePasswordRequired(file.path)
            val zip = net.lingala.zip4j.ZipFile(file, secret)
            try {
                val header = zip.fileHeaders.first { ArchiveEntryNames.normalize(it.fileName) == inner }
                CloseWithInputStream(zip.getInputStream(header)) { zip.close(); secret.fill('\u0000') }
            } catch (e: Throwable) {
                secret.fill('\u0000'); zip.close(); throw e
            }
        } else openZipStream(file, inner)
        ArchiveFormat.RAR -> openRarStream(file, inner, ArchivePasswords.password(tree.identity))
        ArchiveFormat.SEVEN_Z -> openSevenZStream(file, inner, ArchivePasswords.password(tree.identity))
        ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ ->
            openTarEntryStream(file, tree.format, inner, node.size)
        ArchiveFormat.GZIP, ArchiveFormat.BZIP2, ArchiveFormat.XZ -> {
            if (inner != node.path) throw ArchiveReadException("压缩包内不存在：$inner")
            openSingleCompressedStream(file, tree.format)
        }
        }
    }

    private fun openZipStream(file: File, inner: String): InputStream {
        val zip = ZipFile(file)
        try {
            val entries = zip.entries
            var hit: ZipArchiveEntry? = null
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory && ArchiveEntryNames.normalize(entry.name) == inner) {
                    hit = entry
                    break
                }
            }
            val entry = hit ?: throw ArchiveReadException("压缩包内不存在：$inner")
            val stream = zip.getInputStream(entry)
            return CloseWithInputStream(stream) { runCatching { zip.close() } }
        } catch (t: Throwable) {
            runCatching { zip.close() }
            throw t
        }
    }

    private fun openRarStream(file: File, inner: String, password: CharArray?): InputStream {
        val archive = try { if (password == null) Archive(file) else Archive(file, String(password)) }
            finally { password?.fill('\u0000') }
        try {
            val header: FileHeader = archive.fileHeaders.firstOrNull {
                !it.isDirectory && ArchiveEntryNames.normalize(it.fileName ?: "") == inner
            } ?: throw ArchiveReadException("压缩包内不存在：$inner")
            val stream = archive.getInputStream(header)
            return CloseWithInputStream(stream) { runCatching { archive.close() } }
        } catch (t: Throwable) {
            runCatching { archive.close() }
            throw t
        }
    }

    private fun openSevenZStream(file: File, inner: String, password: CharArray?): InputStream {
        val sevenZ = try { if (password == null) SevenZFile(file) else SevenZFile(file, password) }
            finally { password?.fill('\u0000') }
        try {
            val entry: SevenZArchiveEntry = sevenZ.entries.firstOrNull {
                !it.isDirectory && ArchiveEntryNames.normalize(it.name) == inner
            } ?: throw ArchiveReadException("压缩包内不存在：$inner")
            val stream = sevenZ.getInputStream(entry)
            return CloseWithInputStream(stream) { runCatching { sevenZ.close() } }
        } catch (t: Throwable) {
            runCatching { sevenZ.close() }
            throw t
        }
    }

    private fun openTarEntryStream(
        file: File,
        format: ArchiveFormat,
        inner: String,
        expectedSize: Long,
    ): InputStream {
        val tar = openTarStream(file, format)
        try {
            while (true) {
                val entry: TarArchiveEntry = tar.nextEntry ?: break
                if (!entry.isDirectory && ArchiveEntryNames.normalize(entry.name) == inner) {
                    return BoundedEntryInputStream(tar, expectedSize.takeIf { it >= 0L } ?: entry.size)
                }
            }
            throw ArchiveReadException("压缩包内不存在：$inner")
        } catch (t: Throwable) {
            runCatching { tar.close() }
            throw t
        }
    }

    private fun sizeOf(
        file: File,
        tree: ArchiveTree,
        node: ArchiveEntryNode,
        inner: String,
    ): Long {
        if (node.size >= 0L) return node.size
        val cacheKey = "${tree.identity}|$inner"
        synchronized(lock) { measuredSizes[cacheKey] }?.let { return it }
        val measured = openStream(file, tree, node, inner).use { input ->
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
            }
            total
        }
        synchronized(lock) { measuredSizes[cacheKey] = measured }
        return measured
    }

    /** 构建归档树：显式/隐式目录都补齐，跳过 `..` 等越界条目；重复路径后写覆盖前写。 */
    private class TreeBuilder(private val archiveModified: Long) {
        var encrypted = false
        private val nodes = LinkedHashMap<String, ArchiveEntryNode>()

        fun setMethods(rawName: String?, method: String, encrypted: Boolean) {
            val key = ArchiveEntryNames.normalize(rawName ?: return) ?: return
            val old = nodes[key] ?: return
            if (!old.isDirectory) nodes[key] = old.copy(method = method.takeIf { it.isNotBlank() }, protectedEntry = encrypted)
        }

        fun add(rawName: String, isDirectory: Boolean, size: Long, modified: Long,
                packedSize: Long? = null, method: String? = null, crc32: Long? = null,
                comment: String? = null, protectedEntry: Boolean? = null) {
            val normalized = ArchiveEntryNames.normalize(rawName) ?: return
            val parts = normalized.split('/')
            var cursor = ""
            for ((index, part) in parts.withIndex()) {
                cursor = if (cursor.isEmpty()) part else "$cursor/$part"
                val dir = index < parts.lastIndex || isDirectory
                val existing = nodes[cursor]
                if (dir) {
                    val nextTime = modified.takeIf { it > 0L } ?: existing?.lastModified ?: archiveModified
                    if (existing == null || !existing.isDirectory) {
                        nodes[cursor] = ArchiveEntryNode(
                            path = cursor,
                            name = part,
                            isDirectory = true,
                            size = -1L,
                            lastModified = nextTime,
                            rawName = null,
                        )
                    }
                    if (index == parts.lastIndex) {
                        nodes[cursor] = nodes.getValue(cursor).copy(lastModified = nextTime,
                            recordedTime = modified.takeIf { it > 0 }, comment = comment)
                    }
                } else {
                    nodes[cursor] = ArchiveEntryNode(
                        path = cursor,
                        name = part,
                        isDirectory = false,
                        size = size.coerceAtLeast(-1L),
                        lastModified = modified.takeIf { it > 0L } ?: archiveModified,
                        rawName = rawName,
                        packedSize = packedSize, method = method, crc32 = crc32, comment = comment,
                        recordedTime = modified.takeIf { it > 0 }, protectedEntry = protectedEntry,
                    )
                }
            }
        }

        fun build(): Map<String, ArchiveEntryNode> = nodes
    }

    private class CloseBothInputStream(
        input: InputStream,
        private val raw: InputStream,
    ) : FilterInputStream(input) {
        override fun close() {
            runCatching { super.close() }
            runCatching { raw.close() }
        }
    }

    private class CloseWithInputStream(
        input: InputStream,
        private val onClose: () -> Unit,
    ) : FilterInputStream(input) {
        override fun close() {
            runCatching { super.close() }
            onClose()
        }
    }

    /** 只读到当前 TAR 条目结束，避免解压流在条目边界继续读出下一个文件。 */
    private class BoundedEntryInputStream(
        input: InputStream,
        private var remaining: Long,
    ) : FilterInputStream(input) {
        override fun read(): Int {
            if (remaining == 0L) return -1
            val b = super.read()
            if (b >= 0 && remaining > 0L) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining == 0L) return -1
            val want = if (remaining > 0L) minOf(len.toLong(), remaining).toInt() else len
            val n = super.read(b, off, want)
            if (n > 0 && remaining > 0L) remaining -= n
            return n
        }
    }

    private companion object {
        const val MAX_CACHED_TREES = 8
        const val MAX_CACHED_SIZES = 256
        const val TAR_BLOCK = 512
    }
}

/** 压缩包子树统计结果（供 `FileRepository.statTree` 使用）。 */
data class ArchiveTreeStats(
    val bytes: Long,
    val files: Int,
    val directories: Int,
)

/** 压缩包条目名规范化（0.1.81）：统一 `/`、去掉 `.`/空段，含 `..` 的越界条目直接丢弃。 */
internal object ArchiveEntryNames {
    fun normalize(raw: String): String? {
        val parts = ArrayList<String>()
        for (part in raw.replace('\\', '/').split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> return null
                else -> parts.add(part)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }
}
