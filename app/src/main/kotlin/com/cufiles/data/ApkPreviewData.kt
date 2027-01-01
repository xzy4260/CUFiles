package com.cufiles.data

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.os.Build
import android.util.DisplayMetrics
import android.content.res.Configuration
import androidx.core.content.FileProvider
import com.android.apksig.ApkVerifier
import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.data.remote.RemoteFileRepository
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.zip.ZipFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class ApkPreviewData(
    val label: String, val packageName: String, val version: String, val versionCode: Long,
    val bytes: Long, val minSdk: Int, val targetSdk: Int, val debuggable: Boolean, val permissions: List<String>,
    val icon: Bitmap?, val abis: List<String>, val protection: String, val dexCount: Int,
    val split: SplitInfo? = null,
)

internal data class ApkSignature(
    val status: String, val certificates: List<Pair<String, String>> = emptyList(),
    val debug: Boolean = false, val verified: Boolean = false, val unsigned: Boolean = false,
)

internal data class ApkPermission(val name: String, val label: String, val description: String?, val protection: String?)

internal object ApkInspector {
    /** 只读归档目录与清单。特征匹配仅提示可能的加固产品，不能证明是否加固。 */
    private val markers = mapOf(
        "libjiagu.so" to "360 加固", "libjiagu_art.so" to "360 加固", "libjiagu_x86.so" to "360 加固",
        "libshella-2.8.so" to "腾讯乐固", "libshell-super.2019.so" to "腾讯乐固", "libshellx-2.8.so" to "腾讯乐固",
        "libsecmain.so" to "梆梆加固", "libsecexe.so" to "梆梆加固", "libbangcle.so" to "梆梆加固",
        "libexec.so" to "爱加密", "libexecmain.so" to "爱加密", "libmobisec.so" to "阿里加固",
        "libdexhelper.so" to "娜迦加固", "libdexhelper-x86.so" to "娜迦加固",
    )
    internal fun protection(libraries: Set<String>, applicationClass: String?): String {
        val hits = libraries.mapNotNull { markers[it.lowercase()] }.toMutableSet()
        when (applicationClass) {
            "com.stub.StubApp" -> hits += "360 加固"
            "com.tencent.StubShell.TxAppEntry", "com.tencent.StubShell.LegacyTxAppEntry" -> hits += "腾讯乐固"
            "com.secneo.apkwrapper.ApplicationWrapper" -> hits += "梆梆加固"
        }
        return if (hits.isEmpty()) "未发现常见加固特征" else "疑似${hits.joinToString("、")}（特征匹配）"
    }

    /** 预览、签名核验和安装读取同一份应用私有副本，避免路径被替换后安装了另一份文件。 */
    suspend fun snapshot(context: Context, entry: FileEntry, target: File) {
        val source = when (val location = entry.toLocation()) {
            is FileLocation.LocalPath -> {
                val ref = ArchivePaths.parse(location)
                if (ref == null) File(location.path).inputStream()
                else ArchiveReader().openEntryStream(ref.archivePath, ref.innerPath).getOrThrow()
            }
            is FileLocation.RemotePath -> {
                val config = RemoteStoreStore.stores.value.firstOrNull { it.id == location.configId } ?: throw IOException("网络存储未连接")
                RemoteFileRepository(config).openRead(location).valueOrNull ?: throw IOException("无法读取网络安装包")
            }
            is FileLocation.SafUri -> {
                val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(android.net.Uri.parse(location.treeUri), location.docId)
                context.contentResolver.openInputStream(uri) ?: throw IOException("无法读取文档")
            }
        }
        source.use { input ->
            val available = target.parentFile!!.usableSpace - 16L * 1024 * 1024
            if (entry.size > available) throw IOException("可用空间不足，无法读取安装包")
            val buffer = ByteArray(128 * 1024)
            var count = 0L
            target.outputStream().use { output ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    count += n
                    if (count > available) throw IOException("可用空间不足，无法读取安装包")
                    output.write(buffer, 0, n)
                }
            }
            if (entry.size > 0 && count != entry.size) throw IOException("安装包内容已变化，请重新打开")
        }
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, files: ApkFiles, flags: Int): android.content.pm.PackageInfo {
        val info = pm.getPackageArchiveInfo(files.base.path, flags)
            ?: throw IOException("无法解析 APK，请检查安装包是否完整")
        val app = info.applicationInfo ?: throw IOException("缺少应用清单")
        app.sourceDir = files.base.path
        app.publicSourceDir = files.base.path
        if (files.parts.isNotEmpty()) {
            app.splitSourceDirs = files.parts.map { it.path }.toTypedArray()
            app.splitPublicSourceDirs = app.splitSourceDirs
        }
        return info
    }

    private fun icon(pm: PackageManager, app: ApplicationInfo, resources: android.content.res.Resources?, size: Int? = null): Bitmap? {
        if (app.icon == 0) return null
        return runCatching {
            val density = if (size == null) DisplayMetrics.DENSITY_XXXHIGH else DisplayMetrics.DENSITY_MEDIUM
            val drawable = resources?.getDrawableForDensity(app.icon, density, null) ?: app.loadIcon(pm)
            renderIcon(drawable, size)
        }.getOrNull()
    }

    fun thumbnail(context: Context, files: ApkFiles, size: Int): Bitmap? {
        val pm = context.packageManager
        val app = packageInfo(pm, files, 0).applicationInfo ?: return null
        return icon(pm, app, runCatching { pm.getResourcesForApplication(app) }.getOrNull(), size)
    }

    @Suppress("DEPRECATION")
    fun inspect(context: Context, files: ApkFiles): ApkPreviewData {
        val pm = context.packageManager
        val info = packageInfo(pm, files, PackageManager.GET_PERMISSIONS)
        val app = requireNotNull(info.applicationInfo)
        val resources = runCatching { pm.getResourcesForApplication(app) }.getOrNull()
        val label = runCatching {
            val raw = app.nonLocalizedLabel ?: app.labelRes.takeIf { it != 0 }?.let { resources?.getText(it) } ?: app.loadLabel(pm)
            raw.toString().filterNot { it.isISOControl() }.trim().take(128)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: info.packageName
        val icon = icon(pm, app, resources)
        val abis = sortedSetOf<String>()
        val libraries = mutableSetOf<String>()
        var dex = 0
        val dexName = Regex("classes[0-9]*\\.dex")
        for (file in listOf(files.base) + files.parts) ZipFile(file).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val path = entries.nextElement().name
                if (path.startsWith("lib/") && path.endsWith(".so")) {
                    val abi = path.substringAfter('/').substringBefore('/')
                    if (abi.length in 1..30 && abis.size < 16) abis += abi
                    val name = path.substringAfterLast('/').lowercase()
                    if (name in markers) libraries += name
                }
                if (dexName.matches(path)) dex++
            }
        }
        return ApkPreviewData(label, info.packageName, info.versionName ?: "未声明",
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(), files.totalBytes,
            app.minSdkVersion, app.targetSdkVersion, app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            (info.requestedPermissions.orEmpty().toList() + files.permissions).distinct(), icon, abis.toList(),
            protection(libraries, app.className), dex, files.split)
    }

    @Suppress("DEPRECATION")
    fun permissions(context: Context, names: List<String>): List<ApkPermission> {
        val locale = Configuration(context.resources.configuration).apply { setLocale(java.util.Locale.SIMPLIFIED_CHINESE) }
        val pm = context.createConfigurationContext(locale).packageManager
        return names.map { name ->
            val info = runCatching { pm.getPermissionInfo(name, 0) }.getOrNull()
            val flags = info?.protectionLevel ?: 0
            val label = runCatching { info?.loadLabel(pm)?.toString() }.getOrNull()
            ApkPermission(name, label?.takeIf { it.isNotBlank() && it != name } ?: name.substringAfterLast('.'),
                runCatching { info?.loadDescription(pm)?.toString()?.takeIf(String::isNotBlank) }.getOrNull(),
                if (info == null) null else when (flags and PermissionInfo.PROTECTION_MASK_BASE) {
                    PermissionInfo.PROTECTION_DANGEROUS -> "运行时"
                    PermissionInfo.PROTECTION_NORMAL -> "普通"
                    PermissionInfo.PROTECTION_SIGNATURE -> if (flags and PermissionInfo.PROTECTION_FLAG_APPOP != 0) "特殊访问" else "签名"
                    PermissionInfo.PROTECTION_SIGNATURE_OR_SYSTEM -> "签名或系统"
                    else -> null
                })
        }
    }

    private fun renderIcon(drawable: Drawable, target: Int?): Bitmap {
        val size = target ?: maxOf(drawable.intrinsicWidth, drawable.intrinsicHeight).coerceIn(192, 1024)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        return bitmap
    }

    internal fun isDebug(subject: String) = Regex("(?:^|,)\\s*CN=Android Debug(?:,|$)", RegexOption.IGNORE_CASE).containsMatchIn(subject)

    private fun signature(status: String, certs: List<X509Certificate>, verified: Boolean = false): ApkSignature {
        val debug = certs.any { isDebug(it.subjectX500Principal.name) }
        return ApkSignature(status, certs.map { cert ->
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString(":") { "%02X".format(it) }
            cert.subjectX500Principal.name to fingerprint
        }, debug, verified)
    }

    internal fun verify(file: File): ApkSignature {
        val result = ApkVerifier.Builder(file).build().verify()
        if (!result.isVerified) {
            val unsigned = result.errors.any { it.issue.name in setOf("JAR_SIG_NO_SIGNATURES", "JAR_SIG_NO_MANIFEST", "JAR_SIG_NO_SIGNERS") }
            return ApkSignature(if (unsigned) "未找到有效签名" else "签名验证未通过", unsigned = unsigned)
        }
        // apksig 按 minSdk 选择验证方案。对含 JAR 签名文件的现代包补查 V1，避免漏掉较低方案。
        val v1 = result.isVerifiedUsingV1Scheme || runCatching {
            val present = ZipFile(file).use { zip -> zip.entries().asSequence().any {
                it.name.startsWith("META-INF/") && it.name.endsWith(".SF", ignoreCase = true)
            } }
            present && ApkVerifier.Builder(file).setMinCheckedPlatformVersion(23).setMaxCheckedPlatformVersion(23)
                .build().verify().isVerifiedUsingV1Scheme
        }.getOrDefault(false)
        val v2 = result.isVerifiedUsingV2Scheme || (result.isVerifiedUsingV3Scheme && runCatching {
            ApkVerifier.Builder(file).setMinCheckedPlatformVersion(24).setMaxCheckedPlatformVersion(27)
                .build().verify().isVerifiedUsingV2Scheme
        }.getOrDefault(false))
        val schemes = listOfNotNull("V1".takeIf { v1 }, "V2".takeIf { v2 },
            "V3".takeIf { result.isVerifiedUsingV3Scheme }, "V3.1".takeIf { result.isVerifiedUsingV31Scheme })
        return signature(schemes.joinToString("+").ifBlank { "验证通过" }, result.signerCertificates, true)
    }

    @Suppress("DEPRECATION")
    fun signing(context: Context, file: File): ApkSignature {
        try { return verify(file) } catch (_: Exception) { /* 部分旧系统缺少 JCA 算法，交由系统读取。 */ }
        catch (_: LinkageError) { /* Android 旧版 Java API */ }
        return runCatching {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners
            } else pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)?.signatures
            val factory = CertificateFactory.getInstance("X.509")
            val certs = signatures.orEmpty().map { factory.generateCertificate(it.toByteArray().inputStream()) as X509Certificate }
            if (certs.isEmpty()) ApkSignature("无法验证签名") else signature("已读取签名 · 未完成独立验证", certs)
        }.getOrElse { ApkSignature("无法验证签名") }
    }

    fun installIntent(context: Context, file: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal enum class IconConflict { ASK, KEEP_BOTH, REPLACE }

internal object IconExport {
    fun name(label: String): String {
        val stem = label.replace(Regex("""[\\/:*?"<>|\p{Cc}\p{Cf}]"""), "_").trim(' ', '.').take(60)
        return "${stem.ifBlank { "应用图标" }}.png"
    }

    /** 原子占用文件名。共存时其他进程抢先写入同名文件就继续递增。 */
    fun save(folder: File, label: String, policy: IconConflict, write: (FileOutputStream) -> Unit): File? {
        check(folder.isDirectory || folder.mkdirs()) { "无法访问 Download 目录" }
        val original = File(folder, name(label))
        if (original.exists() && policy == IconConflict.ASK) return null
        val temp = File.createTempFile(".cufiles-icon-", ".tmp", folder)
        try {
            temp.outputStream().use { write(it); it.fd.sync() }
            check(temp.length() > 0) { "图标保存失败" }
            var target = original
            var reserved = false
            if (policy != IconConflict.REPLACE) {
                var index = 1
                while (!target.createNewFile()) {
                    if (policy == IconConflict.ASK) return null
                    target = File(folder, "${original.nameWithoutExtension}（${index++}）.png")
                }
                reserved = true
            }
            if (!temp.renameTo(target)) {
                if (reserved && target.length() == 0L) target.delete()
                throw IOException("保存图标失败")
            }
            return target
        } finally { temp.delete() }
    }
}
