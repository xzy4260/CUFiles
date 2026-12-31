package com.cufiles.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.android.apksig.ApkSigner
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ApkPart(val name: String, val bytes: Long, val packed: Long, val crc: Long)
internal data class DexSummary(val name: String, val bytes: Long, val classes: Int, val methods: Int, val fields: Int)
internal data class ApkText(val key: String, val value: String)

internal object ApkTools {
    private const val ALIAS = "CUFiles.local.apk.signer.v1"

    suspend fun entries(file: File): List<ApkPart> = ZipFile(file).use { zip ->
        val items = ArrayList<ApkPart>()
        for (entry in zip.entries()) {
            currentCoroutineContext().ensureActive()
            if (entry.isDirectory) continue
            if (items.size == 120000) throw IOException("条目过多，无法在移动设备上分析")
            items += ApkPart(entry.name, entry.size, entry.compressedSize, entry.crc)
        }
        items
    }

    fun group(name: String) = when {
        name.startsWith("lib/") -> "原生库"
        name.startsWith("res/") || name == "resources.arsc" -> "RES 资源"
        name.startsWith("assets/") -> "Assets 文件"
        name.endsWith(".dex") -> "DEX 文件"
        name.startsWith("META-INF/") -> "META-INF"
        else -> "其他文件"
    }

    /** 先按大小和 CRC 缩小候选集，再核对内容摘要。只报告完全相同的文件。 */
    suspend fun repeated(file: File, items: List<ApkPart>): List<List<ApkPart>> = ZipFile(file).use { zip ->
        val matches = ArrayList<List<ApkPart>>()
        val buffer = ByteArray(65536)
        var read = 0L
        for (group in items.filter { it.bytes > 0 }.groupBy { it.bytes to it.crc }.values) {
            if (group.size < 2) continue
            val byHash = mutableMapOf<List<Byte>, MutableList<ApkPart>>()
            for (item in group) {
                val digest = MessageDigest.getInstance("SHA-256")
                zip.getInputStream(zip.getEntry(item.name)).use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        read += n
                        if (read > 512L * 1024 * 1024) throw IOException("重复数据超过分析上限")
                        digest.update(buffer, 0, n)
                    }
                }
                byHash.getOrPut(digest.digest().toList()) { mutableListOf() } += item
            }
            matches += byHash.values.filter { it.size > 1 }
        }
        matches.sortedByDescending { group -> group.sumOf { it.packed } - group.maxOf { it.packed } }
    }

    /** 仅取标准 DEX 头部的计数，按文件显示方法引用和类定义数量。 */
    fun dex(file: File): List<DexSummary> = ZipFile(file).use { zip ->
        val regex = Regex("classes[0-9]*\\.dex")
        zip.entries().asSequence().filter { it.name.matches(regex) }.mapNotNull { entry ->
            val header = zip.getInputStream(entry).use { it.exact(112) } ?: return@mapNotNull null
            if (String(header, 0, 4, Charsets.US_ASCII) != "dex\n" || header.int(40) != 0x12345678) return@mapNotNull null
            DexSummary(entry.name, entry.size, header.int(96), header.int(88), header.int(80))
        }.sortedBy { it.name.filter(Char::isDigit).toIntOrNull() ?: 1 }.toList()
    }

    private fun ByteArray.int(at: Int) = (this[at].toInt() and 255) or ((this[at + 1].toInt() and 255) shl 8) or
        ((this[at + 2].toInt() and 255) shl 16) or (this[at + 3].toInt() shl 24)
    private fun InputStream.exact(n: Int): ByteArray? {
        val data = ByteArray(n)
        var offset = 0
        while (offset < n) {
            val count = read(data, offset, n - offset)
            if (count <= 0) return null
            offset += count
        }
        return data
    }

    /** 只遍历资源表的包和 TypeSpec，文本由 Android 自身按当前地区解析。 */
    private fun stringIds(table: ByteArray): List<IntRange> {
        val result = ArrayList<IntRange>()
        fun chunks(from: Int, end: Int, visit: (Int, Int, Int, Int) -> Unit) {
            var at = from
            while (at >= 0 && at <= end - 8) {
                val type = table.int(at) and 0xffff
                val header = table.int(at) ushr 16
                val size = table.int(at + 4)
                if (header < 8 || size < header || size > end - at) return
                visit(type, at, header, at + size)
                at += size
            }
        }
        if (table.size < 12 || table.int(0) and 0xffff != 2) return result
        chunks(table.int(0) ushr 16, table.size) { type, at, header, end ->
            if (type == 0x0200 && header >= 284) {
                val pkg = table.int(at + 8)
                val offset = if (header >= 288) table.int(at + 284) else 0
                if (pkg !in 1..255 || offset !in 0..255) return@chunks
                chunks(at + header, end) { kind, pos, h, bound ->
                    if (kind == 0x0202 && h >= 16 && result.size < 256) {
                        val id = (table[pos + 8].toInt() and 255) + offset
                        val count = table.int(pos + 12)
                        if (count in 1..65536 && id in 1..255 && count <= (bound - pos - h) / 4) {
                            val first = (pkg shl 24) or (id shl 16)
                            result += first..(first + count - 1)
                        }
                    }
                }
            }
        }
        return result
    }

    @Suppress("DEPRECATION")
    suspend fun strings(context: Context, apk: File): List<ApkText> {
        val pm = context.packageManager
        val app = pm.getPackageArchiveInfo(apk.path, 0)?.applicationInfo ?: throw IOException("无法读取资源")
        app.sourceDir = apk.path
        app.publicSourceDir = apk.path
        val res = pm.getResourcesForApplication(app)
        val ranges = ZipFile(apk).use { zip ->
            val entry = zip.getEntry("resources.arsc") ?: return emptyList()
            if (entry.size !in 12..(32L shl 20)) throw IOException("资源表过大或不完整")
            val table = zip.getInputStream(entry).use { it.exact(entry.size.toInt()) } ?: throw IOException("资源表不完整")
            stringIds(table)
        }
        val texts = mutableListOf<ApkText>()
        var chars = 0
        for (range in ranges) {
            currentCoroutineContext().ensureActive()
            val type = range.asSequence().take(128).mapNotNull { runCatching { res.getResourceTypeName(it) }.getOrNull() }.firstOrNull()
            if (type != "string") continue
            for (id in range) {
                currentCoroutineContext().ensureActive()
                val value = res.getText(id, null)?.toString() ?: continue
                val name = runCatching { res.getResourceEntryName(id) }.getOrNull() ?: continue
                chars += value.length
                if (chars > 4_000_000 || texts.size == 30000) throw IOException("字符串资源过多，无法完整导出")
                texts += ApkText(name, value)
            }
        }
        return texts.distinctBy { it.key }.sortedBy { it.key }
    }

    private fun xml(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    fun writeXml(target: File, strings: List<ApkText>, changes: Map<String, String>,
                 replace: Pair<String, String>? = null) {
        target.bufferedWriter().use { out ->
            out.appendLine("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
            out.appendLine("<resources>")
            var length = 0L
            for ((key, original) in strings) {
                val text = if (replace == null) changes[key] ?: original else {
                    val (from, to) = replace
                    require(from.isNotEmpty()) { "请填写查找原文" }
                    var cursor = 0
                    var size = original.length.toLong()
                    while (cursor < original.length) {
                        val index = original.indexOf(from, cursor)
                        if (index < 0) break
                        size += to.length - from.length
                        require(size <= 2_000_000) { "替换后的单条文本过长" }
                        cursor = index + from.length
                    }
                    original.replace(from, to)
                }
                length += text.length
                require(length <= 8_000_000) { "导出文本过长" }
                val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("'", "\\'")
                    .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t")
                out.appendLine("    <string name=\"${xml(key)}\">\"${xml(escaped)}\"</string>")
            }
            out.appendLine("</resources>")
        }
    }

    /** 对无签名的开发包重排存储对齐并重新压缩原有 Deflate 条目，回读核对所有文件。 */
    suspend fun optimize(source: File, output: File, slimPng: Boolean = false) {
        check(ApkInspector.verify(source).unsigned) { "只支持优化未签名的 APK" }
        val hashes = linkedMapOf<String, ByteArray>()
        var reduced = 0
        val block = ByteArray(65536)
        suspend fun copy(input: InputStream, out: ZipArchiveOutputStream? = null): ByteArray {
            val hash = MessageDigest.getInstance("SHA-256")
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(block)
                if (n < 0) return hash.digest()
                hash.update(block, 0, n)
                out?.write(block, 0, n)
            }
        }
        ZipFile(source).use { zip ->
            ZipArchiveOutputStream(output).use { out ->
                out.setLevel(9)
                out.setUseZip64(Zip64Mode.Never)
                for (entry in zip.entries()) {
                    if (entry.isDirectory) continue
                    require(entry.name !in hashes && !entry.name.startsWith('/') && ".." !in entry.name.split('/')) { "安装包条目不可重建" }
                    val png = if (slimPng && entry.name.startsWith("res/") && entry.name.endsWith(".png", true) &&
                        entry.size in 96..(4L shl 20)) {
                        zip.getInputStream(entry).use { input -> input.exact(entry.size.toInt())?.let(PngResource::recompress) }
                    } else null
                    if (png != null) reduced++
                    val stored = entry.method == ZipEntry.STORED || entry.name == "resources.arsc"
                    val target = ZipArchiveEntry(entry.name).apply {
                        time = entry.time
                        method = if (stored) ZipEntry.STORED else ZipEntry.DEFLATED
                        if (stored) {
                            size = png?.size?.toLong() ?: entry.size
                            crc = png?.let { java.util.zip.CRC32().apply { update(it) }.value } ?: entry.crc
                            setAlignment(if (entry.name.startsWith("lib/") && entry.name.endsWith(".so")) 16384 else 4)
                        }
                    }
                    out.putArchiveEntry(target)
                    hashes[entry.name] = (png?.inputStream() ?: zip.getInputStream(entry)).use { copy(it, out) }
                    out.closeArchiveEntry()
                }
            }
        }
        if (slimPng) check(reduced > 0 && output.length() < source.length()) { "没有可进一步精简的 PNG，未生成副本" }
        ZipFile(output).use { zip ->
            check(zip.size() == hashes.size && zip.getEntry("AndroidManifest.xml") != null) { "文件清单校验失败" }
            for ((name, hash) in hashes) {
                val other = zip.getInputStream(zip.getEntry(name)).use { copy(it) }
                check(hash.contentEquals(other)) { "内容校验失败" }
            }
        }
    }

    /** 仅为未签名安装包生成本地测试副本。AndroidKeyStore 的私钥不导出。 */
    fun sign(source: File, output: File, minSdk: Int) {
        check(ApkInspector.verify(source).unsigned) { "只支持对未签名 APK 进行本地签名" }
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048).setCertificateSubject(X500Principal("CN=CUFiles Local Test"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512, KeyProperties.DIGEST_SHA1)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1, KeyProperties.SIGNATURE_PADDING_RSA_PSS).build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(spec); generateKeyPair()
            }
        }
        val key = store.getKey(ALIAS, null) as PrivateKey
        val cert = store.getCertificate(ALIAS) as X509Certificate
        val signer = ApkSigner.SignerConfig.Builder("CUFiles", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(signer)).setInputApk(source).setOutputApk(output)
            .setV1SigningEnabled(minSdk < 24).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .setV4SigningEnabled(false).setLibraryPageAlignmentBytes(16384).build().sign()
        val verified = ApkInspector.verify(output)
        check(verified.verified) { "签名未通过回读验证" }
    }

    /** 先写临时文件，完成后以不覆盖的名称发布。 */
    suspend fun publish(folder: File, stem: String, suffix: String, write: suspend (File) -> Unit): File {
        check(folder.isDirectory || folder.mkdirs()) { "无法访问 Download 目录" }
        val temp = File.createTempFile(".cu-apk-", ".tmp", folder)
        try {
            write(temp)
            currentCoroutineContext().ensureActive()
            check(temp.length() > 0L) { "没有可保存的内容" }
            val base = IconExport.name(stem).removeSuffix(".png")
            var counter = 0
            var dest: File
            do {
                val tag = if (counter == 0) "" else "（$counter）"
                dest = File(folder, base + tag + suffix)
                counter++
            } while (!dest.createNewFile())
            if (!temp.renameTo(dest)) {
                if (dest.length() == 0L) dest.delete()
                throw IOException("无法保存文件")
            }
            return dest
        } finally { temp.delete() }
    }
}
