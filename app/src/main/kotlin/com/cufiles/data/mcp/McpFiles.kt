package com.cufiles.data.mcp

import com.cufiles.data.ArchiveReader
import com.cufiles.data.Compression
import com.cufiles.data.PackRequest
import com.cufiles.data.PackingFormat
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class McpItem(val file: File, val folder: Boolean, val length: Long, val modified: Long, val depth: Int)

/** Relative to the device volume, never to the client-selected subdirectory. See docs/MCP.md. */
internal object McpProtection {
    const val MAX_DEPTH = 2
    const val MAX_CHILDREN = 32
    const val MAX_COPY_BYTES = 64L shl 20

    // Protect public collections themselves without asking for every download or user document.
    private val collections = setOf("download", "downloads", "documents", "pictures", "movies", "music", "podcasts",
        "alarms", "audiobooks", "notifications", "ringtones", "bluetooth", "miui", "huawei", "honor", "samsung")
    // Match whole path components. A transferred phone backup still matters on another brand's phone.
    private val trees = listOf(
        "Android", ".android_secure", "LOST.DIR", "DCIM", "Pictures/Screenshots", "Pictures/Camera",
        "Recordings", "Record", "Sounds", "Music/Recordings", "Music/Sound_recorder", "Music/Recorder",
        "MIUI/backup", "MIUI/sound_recorder", "MIUI/Gallery", "MIUI/theme", "download_rom",
        "Huawei/Backup", "HuaweiBackup", "Honor/Backup", "HonorBackup", "Backup", "opbackup",
        "Samsung/SmartSwitch", "SmartSwitchBackup", "vivo/Backup", "ColorOS/Backup",
        "Tencent/MicroMsg", "Tencent/MobileQQ", "WhatsApp/Databases", "WhatsApp/Backups",
    )

    fun protectedPath(relative: String, directory: Boolean): String? {
        val path = relative.trim('/')
        if (directory && path.lowercase(Locale.ROOT) in collections) return path
        return trees.firstOrNull { prefix ->
            (directory && path.equals(prefix, true)) || path.startsWith("$prefix/", true) ||
                (directory && prefix.startsWith("$path/", true))
        }
    }

    fun safeOperation(name: String, action: String, changesSettings: Boolean, ordinaryCopy: Boolean): Boolean = when (name) {
        "current_directory", "list_files", "list_folders", "enter_directory", "open_source",
        "apk_info", "image_info", "video_info", "audio_info" -> true
        "ffmpeg" -> action == "probe" || action == "stop"
        "app_settings" -> !changesSettings
        "copy" -> ordinaryCopy
        else -> false
    }
}

internal data class Removal(val items: List<McpItem>, val protectedPath: String?) {
    val depth = items.maxOf { it.depth }
    val protected get() = protectedPath != null || depth > McpProtection.MAX_DEPTH || items.size - 1 > McpProtection.MAX_CHILDREN
    val details get() = buildString {
        append("永久删除 · ${items.count { !it.folder }} 个文件，${items.count { it.folder }} 个文件夹")
        if (depth > McpProtection.MAX_DEPTH) append("\n递归深度 $depth 层，超过 ${McpProtection.MAX_DEPTH} 层")
        if (items.size - 1 > McpProtection.MAX_CHILDREN) append("\n子项超过 ${McpProtection.MAX_CHILDREN} 个")
        protectedPath?.let { append("\n受保护目录 $it") }
    }
}

/** All MCP paths are confined to one shared-storage tree, including archive members and output files. */
internal class McpFiles(val root: File, private val volume: File = root) {
    init {
        require(root.isAbsolute && root == root.canonicalFile && root.isDirectory && root.canRead() &&
            (root == volume || root.path.startsWith(volume.path + File.separator))) { "不可访问的 MCP 根目录" }
    }

    fun protectedPath(target: File, directory: Boolean = target.isDirectory) =
        McpProtection.protectedPath(target.relativeTo(volume).invariantSeparatorsPath, directory)

    fun ordinaryCopy(from: File, to: File): Boolean {
        if (!from.isFile || from.length() > McpProtection.MAX_COPY_BYTES) return false
        return listOf(from, to).all { item ->
            protectedPath(item, false) == null && item.relativeTo(volume).invariantSeparatorsPath.split('/').none { it.startsWith('.') }
        }
    }

    fun contains(file: File) = file == root || file.path.startsWith(root.path + File.separator)

    fun resolve(base: File, value: String): File {
        require(value.isNotBlank() && value.length <= 2048 && value.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }) { "路径无效" }
        val input = File(value)
        val file = if (input.isAbsolute) input else File(base, value)
        val normal = file.normalize()
        require(contains(normal) && normal == file.canonicalFile && normal == normal.canonicalFile) { "路径在 MCP 根目录以外或包含符号链接" }
        return normal
    }

    fun folder(base: File, value: String) = resolve(base, value).also {
        require(it.isDirectory && it.canRead()) { "目录不存在或不可读取" }
    }

    fun source(base: File, value: String) = resolve(base, value).also {
        require(it != root && (it.isFile || it.isDirectory)) { "目标不存在或为受保护的根目录" }
    }

    fun destination(base: File, value: String, from: File): File {
        val dest = resolve(base, value)
        require(!dest.exists() && dest.parentFile?.isDirectory == true) { "目标已存在或父目录不存在" }
        require(!dest.path.startsWith(from.path + "/", ignoreCase = true)) { "目标不能在源目录中" }
        return dest
    }

    fun children(dir: File): List<File> = (dir.listFiles() ?: throw IOException("无法读取目录")).sortedBy { it.name }

    suspend fun tree(target: File): List<McpItem> {
        val result = ArrayList<McpItem>()
        suspend fun visit(file: File, depth: Int) {
            currentCoroutineContext().ensureActive()
            require(depth <= 128 && result.size < 50000) { "目录过深或项目超过 50000 个，请分批处理" }
            require(file != root && resolve(root, file.path) == file && (file.isDirectory || file.isFile)) { "目录中有不支持的条目" }
            val dir = file.isDirectory
            result.add(McpItem(file, dir, file.length(), file.lastModified(), depth))
            if (dir) children(file).forEach { visit(it, depth + 1) }
        }
        visit(target, 0)
        return result
    }

    suspend fun removal(target: File, recursive: Boolean): Removal {
        val entries = tree(target)
        require(recursive || entries.size == 1) { "非空目录需显式设置 recursive=true" }
        return Removal(entries, protectedPath(target))
    }

    suspend fun remove(plan: Removal) {
        // A prompt authorizes exactly the tree shown. Never discover and delete new children after consent.
        require(tree(plan.items.first().file) == plan.items) { "等待授权期间目标已变化，请重新请求" }
        for (item in plan.items.asReversed()) {
            currentCoroutineContext().ensureActive()
            val f = resolve(root, item.file.path)
            require(f.isDirectory == item.folder && (item.folder || (f.length() == item.length && f.lastModified() == item.modified))) { "目标已变化" }
            check(f.delete()) { "无法删除 ${f.name}" }
        }
    }

    fun move(from: File, target: File) {
        check(!target.exists() && from.renameTo(target)) { "移动或重命名失败，目标可能重名或跨存储卷" }
    }

    /** A partial copy, extraction or conversion never appears at the requested name. */
    suspend fun publish(target: File, directory: Boolean, write: suspend (File) -> Unit) {
        val parent = requireNotNull(target.parentFile)
        val temp = File(parent, ".cu-mcp-${UUID.randomUUID()}")
        require(if (directory) temp.mkdir() else temp.createNewFile()) { "无法创建临时文件" }
        try {
            write(temp)
            currentCoroutineContext().ensureActive()
            require(resolve(root, target.path) == target && resolve(root, temp.path) == temp) { "目标路径已变化" }
            move(temp, target)
        } finally {
            if (temp.exists()) cleanup(temp)
        }
    }

    private fun cleanup(file: File) {
        if (file.canonicalFile != file || !contains(file)) return
        if (file.isDirectory) file.listFiles()?.forEach(::cleanup)
        file.delete()
    }

    private suspend fun write(source: InputStream, output: File, limit: Long): Long {
        var total = 0L
        source.use { input ->
            output.outputStream().buffered().use { stream ->
                val buffer = ByteArray(65536)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= limit) { "超过可用空间或文件大小已改变" }
                    stream.write(buffer, 0, n)
                }
            }
        }
        return total
    }

    suspend fun copy(from: File, target: File) {
        val entries = tree(from)
        publish(target, from.isDirectory) { tmp ->
            for (entry in entries) {
                currentCoroutineContext().ensureActive()
                val file = entry.file
                val dest = if (file == from) tmp else File(tmp, file.relativeTo(from).path)
                if (entry.folder) {
                    if (dest != tmp) check(dest.mkdir()) { "创建目录失败" }
                } else {
                    if (dest != tmp) check(dest.createNewFile()) { "目标文件重名" }
                    require(resolve(root, file.path) == file && resolve(root, dest.path) == dest)
                    check(write(file.inputStream(), dest, entry.length) == entry.length) { "文件复制不完整" }
                    dest.setLastModified(entry.modified)
                }
            }
        }
    }

    suspend fun compress(from: File, target: File) {
        val format = PackingFormat.entries.sortedByDescending { it.suffix.length }.firstOrNull { target.name.endsWith(it.suffix, true) }
            ?: error("请指定压缩格式，例如 .zip、.7z、.tar.gz")
        tree(from)
        Compression.create(PackRequest(listOf(from), target, format, format.defaultLevel, removeOriginals = false), null) {}
    }

    suspend fun extract(from: File, target: File) {
        require(from.isFile) { "请选择压缩文件" }
        val reader = ArchiveReader()
        var remaining = (target.parentFile!!.usableSpace - (32L shl 20)).coerceAtMost(4L shl 30)
        var count = 0
        publish(target, true) { tmp ->
            suspend fun visit(inner: String, parent: File, depth: Int) {
                currentCoroutineContext().ensureActive()
                require(depth <= 128) { "归档目录过深" }
                for (entry in reader.list(from.path, inner).getOrThrow()) {
                    require(++count <= 50000 && entry.name !in listOf(".", "..") && '/' !in entry.name && '\\' !in entry.name) { "归档条目过多或名称无效" }
                    val file = resolve(parent, entry.name)
                    require(file.parentFile == parent && file.path.startsWith(tmp.path + "/")) { "无效的归档路径" }
                    if (entry.isDirectory) {
                        check(file.mkdir()) { "解压目录重名" }
                        visit(entry.path, file, depth + 1)
                    } else {
                        require(entry.size <= remaining && file.createNewFile()) { "空间不足或归档文件名重复" }
                        val bytes = write(reader.openEntryStream(from.path, entry.path).getOrThrow(), file, remaining)
                        require(entry.size < 0 || entry.size == bytes) { "解压数据不完整" }
                        remaining -= bytes
                    }
                }
            }
            visit("", tmp, 0)
        }
    }
}
