package com.cufiles.data

import com.android.apksig.internal.apk.AndroidBinXmlParser
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal val splitApkExtensions = setOf("apks", "apkm", "xapk")
internal fun isApkFile(extension: String) = extension.equals("apk", true) || extension.lowercase() in splitApkExtensions

internal data class SplitInfo(val type: String, val baseName: String, val names: List<String>, val skipped: Int)

internal data class ApkFiles(
    val base: File, val parts: List<File> = emptyList(), val permissions: Set<String> = emptySet(),
    val split: SplitInfo? = null, val totalBytes: Long = base.length(),
)

private data class Member(
    val file: File, val name: String, val packageName: String, val version: Int?, val split: String?,
    val permissions: Set<String>,
)

/** PackageManager may reject a config APK on its own. Read the manifest without installing it. */
private fun manifest(file: File, name: String): Member? = ZipFile(file).use { apk ->
    val item = apk.getEntry("AndroidManifest.xml") ?: return null
    if (item.size !in 1..8L * 1024 * 1024) return null
    val bytes = ByteArray(item.size.toInt())
    apk.getInputStream(item).use { java.io.DataInputStream(it).readFully(bytes) }
    val xml = AndroidBinXmlParser(ByteBuffer.wrap(bytes))
    var pkg: String? = null
    var version: Int? = null
    var split: String? = null
    val permissions = linkedSetOf<String>()
    while (xml.next() != AndroidBinXmlParser.EVENT_END_DOCUMENT) {
        if (xml.eventType != AndroidBinXmlParser.EVENT_START_ELEMENT) continue
        val root = xml.depth == 1 && xml.name == "manifest"
        val permission = xml.depth == 2 && (xml.name == "uses-permission" || xml.name == "uses-permission-sdk-23")
        if (!root && !permission) continue
        for (i in 0 until xml.attributeCount) {
            val key = xml.getAttributeName(i)
            if (root && key == "versionCode" && xml.getAttributeValueType(i) == AndroidBinXmlParser.VALUE_TYPE_INT) {
                version = xml.getAttributeIntValue(i)
            }
            if (xml.getAttributeValueType(i) != AndroidBinXmlParser.VALUE_TYPE_STRING) continue
            when {
                root && key == "package" -> pkg = xml.getAttributeStringValue(i)
                root && key == "split" -> split = xml.getAttributeStringValue(i).takeIf { it.isNotBlank() }
                permission && key == "name" -> permissions += xml.getAttributeStringValue(i)
            }
        }
    }
    Member(file, name, pkg?.takeIf { it.isNotBlank() } ?: return null, version, split, permissions)
}

// Bundletool also includes standalone alternatives. Prefer the split set's base when both exist.
internal fun apkMemberPriority(path: String): Int {
    val name = path.substringAfterLast('/').lowercase()
    return when {
        name == "base.apk" || name == "base-master.apk" -> 0
        name.startsWith("config.") || name.startsWith("split_") || name.startsWith("base-") -> 3
        name.startsWith("standalone") || name == "universal.apk" -> 2
        else -> 1
    }
}

private suspend fun extract(zip: ZipFile, item: ZipEntry, file: File, available: Long) {
    if (item.size <= 0 || item.size > available) throw IOException("分包过大或可用空间不足")
    zip.getInputStream(item).use { input ->
        file.outputStream().buffered().use { output ->
            var left = item.size
            val buffer = ByteArray(64 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n == -1) break
                left -= n
                if (left < 0) throw IOException("分包大小异常")
                output.write(buffer, 0, n)
            }
            if (left != 0L) throw IOException("分包内容不完整")
        }
    }
}

/** Only generated filenames reach disk. The caller consumes resources and signatures before cleanup. */
internal suspend fun <T> withApkFiles(
    file: File, extension: String, cache: File, iconOnly: Boolean = false, block: suspend (ApkFiles) -> T,
): T {
    if (extension.lowercase() !in splitApkExtensions) return block(ApkFiles(file))
    val temp = mutableListOf<File>()
    try {
        val files = ZipFile(file).use { zip ->
            val entries = zip.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", true) }
                .take(1025).toList().sortedBy { apkMemberPriority(it.name) }
            if (entries.isEmpty()) throw IOException("分包中没有找到 APK 文件")
            if (entries.size > 1024) throw IOException("安装包中的 APK 数量过多")
            var remaining = (cache.usableSpace - 16L * 1024 * 1024).coerceAtMost(if (iconOnly) 96L shl 20 else 4L shl 30)
            val found = mutableListOf<Member>()
            var base: Member? = null
            for (item in entries) {
                currentCoroutineContext().ensureActive()
                val name = item.name.substringAfterLast('/')
                if (base != null && (apkMemberPriority(name) == 2 || (iconOnly && !name.contains("dpi", true)))) continue
                if (iconOnly && (temp.size >= 8 || item.size > remaining)) continue
                val part = File.createTempFile("cu-part-", ".apk", cache).also { temp += it }
                extract(zip, item, part, remaining)
                remaining -= item.size
                val member = try { manifest(part, item.name) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null } ?: continue
                if (member.split == null && base == null) base = member
                else if (member.split != null) found += member
            }
            val main = base ?: throw IOException("未找到有效的主 APK，请检查分包是否完整")
            val selected = found.filter { it.packageName == main.packageName && it.version == main.version }.distinctBy { it.split }
            val split = SplitInfo(extension.uppercase(), main.name, selected.map { it.name }, entries.size - selected.size - 1)
            ApkFiles(main.file, selected.map { it.file }, selected.flatMap { it.permissions }.toSet(), split, file.length())
        }
        return block(files)
    } catch (_: java.util.zip.ZipException) {
        throw IOException("无法读取分包，请检查文件是否完整或已加密")
    } finally {
        temp.forEach { it.delete() }
    }
}
