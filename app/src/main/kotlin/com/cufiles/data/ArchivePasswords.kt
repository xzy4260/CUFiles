package com.cufiles.data

import com.github.junrar.Archive
import com.github.junrar.exception.WrongPasswordException
import net.lingala.zip4j.ZipFile
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.io.OutputStream
import java.security.MessageDigest

/** 路径、文件身份和头尾指纹共同判断替换。同名、同大小、同修改时间也需重新验证。 */
internal data class ArchiveIdentity(
    val path: String, val bytes: Long, val modified: Long, val fileKey: String, val fingerprint: List<Byte>,
) {
    companion object {
        fun of(file: File): ArchiveIdentity {
            val key = try {
                val stat = android.system.Os.stat(file.path)
                "${stat.st_dev}/${stat.st_ino}/${stat.st_ctime}"
            } catch (_: Throwable) {
                runCatching {
                    val a = java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java)
                    "${a.fileKey()}/${a.creationTime()}/${a.lastModifiedTime()}"
                }.getOrDefault("")
            }
            val hash = MessageDigest.getInstance("SHA-256")
            RandomAccessFile(file, "r").use { input ->
                val buffer = ByteArray(4096)
                val count = input.read(buffer)
                if (count > 0) hash.update(buffer, 0, count)
                if (input.length() > buffer.size) {
                    input.seek(input.length() - buffer.size)
                    input.readFully(buffer)
                    hash.update(buffer)
                }
            }
            return ArchiveIdentity(file.absolutePath, file.length(), file.lastModified(), key, hash.digest().toList())
        }
    }
}

internal class ArchivePasswordRequired(val path: String) : IOException("此压缩包已加密，请输入密码")

/** 只在当前应用会话保存已验证密码。读取目录和传输端点共享，退出时抹除。 */
internal object ArchivePasswords {
    private class Record(val id: ArchiveIdentity, val password: CharArray?)
    private val records = LinkedHashMap<String, Record>(16, 0.75f, true)
    @Volatile var generation = 0L
        private set

    @Synchronized fun clear() {
        records.values.forEach { it.password?.fill('\u0000') }
        records.clear()
        generation++
    }

    @Synchronized fun password(id: ArchiveIdentity): CharArray? {
        val existing = records[id.path] ?: return null
        if (existing.id == id) return existing.password?.copyOf()
        forget(id.path)
        return null
    }

    @Synchronized fun forget(path: String) {
        val old = records.remove(path) ?: return
        old.password?.fill('\u0000')
        generation++
    }

    @Synchronized fun marked(path: String) = records.containsKey(path)
    @Synchronized fun hasPassword(id: ArchiveIdentity) = records[id.path]?.let { it.id == id && it.password != null } == true

    @Synchronized fun mark(id: ArchiveIdentity) {
        if (records[id.path]?.id == id) return
        forget(id.path)
        if (records.size >= 24) forget(records.keys.first())
        records[id.path] = Record(id, null)
    }

    /** 检查密码时使用独立 reader。错误密码既不写入缓存，也不创建目标文件。 */
    fun unlock(path: String, input: CharArray): Result<Unit> = runCatching {
        val file = File(path)
        val id = ArchiveIdentity.of(file)
        val session = generation
        val discard = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) = Unit
        }
        when (ArchiveFormats.formatOf(file.name)) {
            ArchiveFormat.ZIP -> ZipFile(file, input).use { zip ->
                val entry = zip.fileHeaders.filter { it.isEncrypted && !it.isDirectory }.minByOrNull { it.uncompressedSize }
                    ?: throw IOException("未找到加密条目")
                zip.getInputStream(entry).use { it.copyTo(discard, 64 * 1024) }
            }
            ArchiveFormat.SEVEN_Z -> SevenZFile(file, input).use { seven ->
                while (true) {
                    val entry = seven.nextEntry ?: break
                    if (entry.hasStream() && entry.contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true) {
                        val buffer = ByteArray(64 * 1024)
                        while (seven.read(buffer) >= 0) { /* 校验完整条目 */ }
                        break
                    }
                }
            }
            ArchiveFormat.RAR -> Archive(file, String(input)).use { rar ->
                val encrypted = rar.fileHeaders.firstOrNull { it.isEncrypted && !it.isDirectory }
                if (encrypted != null) rar.extractFile(encrypted, discard)
                else if (!rar.isEncrypted) throw IOException("未找到加密条目")
            }
            else -> throw IOException("此格式不支持密码")
        }
        check(ArchiveIdentity.of(file) == id) { "压缩包已更换，请重新打开" }
        synchronized(this) {
            check(session == generation) { "会话已更改，请重新打开压缩包" }
            mark(id)
            records[path]?.password?.fill('\u0000')
            records[id.path] = Record(id, input.copyOf())
        }
    }

    fun isMissingPassword(t: Throwable): Boolean = generateSequence(t) { it.cause }.take(8).any {
        it is PasswordRequiredException || it is WrongPasswordException || it is ArchivePasswordRequired
    }
}
