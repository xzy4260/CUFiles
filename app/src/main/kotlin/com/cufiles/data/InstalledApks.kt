package com.cufiles.data

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.ParcelFileDescriptor
import com.cufiles.core.GrantMethod
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.Collator
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*

internal data class InstalledApk(
    val packageName: String, val label: String, val version: String, val system: Boolean,
    val base: File, val splits: List<File>, val targetSdk: Int, val channel: ShellTransport?,
)

internal data class ApkCatalog(val apps: List<InstalledApk>, val channel: String, val restricted: Boolean)

internal data class ApkExport(val app: InstalledApk, val files: List<File>) {
    val split get() = files.size > 1
    val fileName get() = app.packageName + if (split) ".apks" else ".apk"
    val bytes = files.sumOf { it.length() }
}

internal object InstalledApks {
    private val userId get() = android.os.Process.myUid() / 100000

    internal fun needsListPermission(packageNames: Set<String>, own: String, native: Boolean) =
        native && packageNames.none { it != own }

    internal fun parsePackages(text: String): Map<String, File> = buildMap {
        for (line in text.lineSequence()) {
            if (!line.startsWith("package:/")) continue
            // Android's /data/app/ paths may themselves contain '='.
            val name = line.substringAfterLast('=', "").trim()
            val path = line.substringAfter(':').substringBeforeLast('=', "")
            if (name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '.' || it == '_' } && path.endsWith(".apk")) {
                put(name, File(path))
            }
        }
    }

    private suspend fun packages(shell: ShellTransport, flag: String): Map<String, File> {
        val result = shell.exec("pm list packages -f $flag --user $userId", 15000)
        check(result.isSuccess) { "无法获取已安装应用" }
        return parsePackages(result.stdout)
    }

    @Suppress("DEPRECATION")
    suspend fun list(context: Context): ApkCatalog = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val sources = linkedMapOf<String, Pair<File, Boolean>>()
        val root = RootShellTransport()
        val shizuku = ShizukuShellTransport()
        var channel: ShellTransport? = null
        for (shell in listOf<ShellTransport>(root, shizuku)) {
            if (shell === root && !RootAvailabilityCache.isAvailable &&
                GrantMethod.ROOT !in GrantStateStore.authorizedMethods.value) continue
            try {
                if (shell === shizuku && !shizuku.hasPermission()) continue
                val users = packages(shell, "-3")
                val system = packages(shell, "-s")
                if (system.isEmpty() || context.packageName !in users && context.packageName !in system) continue
                users.forEach { (name, file) -> sources[name] = file to false }
                system.forEach { (name, file) -> sources[name] = file to true }
                channel = shell
                break
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Fall through to the next authorized channel. */ }
        }

        // A ROM may restrict bulk package queries. Use them only on the native fallback.
        val native = if (channel != null) emptyMap() else try {
            pm.getInstalledPackages(0).associateBy { it.packageName }
        } catch (_: Exception) { emptyMap() }
        if (channel == null) {
            for ((name, info) in native) {
                val app = info.applicationInfo ?: continue
                val path = app.sourceDir ?: continue
                if (path.endsWith(".apk")) sources[name] = File(path) to
                    (app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0)
            }
        }
        val apps = sources.map { (name, source) ->
            ensureActive()
            val (file, system) = source
            val installed = native[name] ?: runCatching { pm.getPackageInfo(name, 0) }.getOrNull()
            val info = installed ?: runCatching { pm.getPackageArchiveInfo(file.path, 0) }.getOrNull()
            val app = info?.applicationInfo
            if (installed == null && app != null) { app.sourceDir = file.path; app.publicSourceDir = file.path }
            val label = runCatching { app?.loadLabel(pm)?.toString()?.trim() }.getOrNull().orEmpty().ifBlank { name }
            val code = info?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() }
            val version = listOfNotNull(info?.versionName?.takeIf { it.isNotBlank() }, code?.let { "($it)" }).joinToString(" ")
            InstalledApk(name, label, version, system, file, app?.splitSourceDirs.orEmpty().map(::File),
                app?.targetSdkVersion ?: 0, channel)
        }
        val order = Collator.getInstance(Locale.CHINA)
        ApkCatalog(apps.sortedWith(compareBy(order) { it.label }), channel?.method?.shellLabel() ?: "系统原生",
            needsListPermission(sources.keys, context.packageName, channel == null))
    }

    suspend fun prepare(app: InstalledApk): ApkExport = withContext(Dispatchers.IO) {
        var files = listOf(app.base) + app.splits
        if (app.channel != null) {
            val result = app.channel.exec("pm path --user $userId ${Quoting.shQuote(app.packageName)}")
            val paths = result.stdout.lineSequence().filter { it.startsWith("package:/") && it.endsWith(".apk") }
                .map { File(it.removePrefix("package:")) }.toList()
            if (result.isSuccess && paths.isNotEmpty()) {
                check(app.base in paths) { "应用已更新，请刷新列表后再试" }
                files = listOf(app.base) + paths
            } else if (app.version.isEmpty()) error("无法获取安装包路径，请刷新列表")
        }
        ApkExport(app, files.distinct())
    }

    private suspend fun read(file: File, shell: ShellTransport?, block: suspend (InputStream) -> Unit) {
        val direct = try { file.inputStream() } catch (_: IOException) { null } catch (_: SecurityException) { null }
        if (direct != null) { direct.use { block(it) }; return }
        when (shell) {
            is RootShellTransport -> {
                val process = ProcessBuilder(shell.discoverInvocation() + "cat ${Quoting.shQuote(file.path)}").start()
                try {
                    process.inputStream.use { block(it) }
                    if (process.waitFor() != 0) throw IOException("Root 无法读取安装包")
                } finally { process.destroy() }
            }
            is ShizukuShellTransport -> {
                val process = shell.service().newProcess(arrayOf("cat", file.path), null, "/")
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(process.inputStream).use { block(it) }
                    if (!process.waitForTimeout(5, "SECONDS") || process.exitValue() != 0) throw IOException("Shizuku 无法读取安装包")
                } finally { runCatching { process.destroy() } }
            }
            else -> throw IOException("无法读取安装包，请检查应用是否仍已安装")
        }
    }

    /** Stage in the destination directory. Publish only complete APKs without replacing an existing file. */
    suspend fun export(request: ApkExport, dir: File, progress: suspend (Long, String) -> Unit): File = withContext(Dispatchers.IO) {
        val temp = File.createTempFile(".cufiles-apk-", ".part", dir)
        val buffer = ByteArray(128 * 1024)
        var done = 0L
        var last = 0L
        suspend fun copy(file: File, output: OutputStream) {
            val expected = file.length()
            val start = done
            read(file, request.app.channel) { input ->
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    done += count
                    val now = System.nanoTime()
                    if (now - last > 80_000_000L) { last = now; progress(done, file.name) }
                }
            }
            if (done == start || expected > 0 && done - start != expected) throw IOException("安装包读取不完整")
        }
        try {
            temp.outputStream().buffered().use { output ->
                if (request.split) ZipOutputStream(output).use { zip ->
                    zip.setLevel(0)
                    request.files.forEachIndexed { i, file ->
                        zip.putNextEntry(ZipEntry(if (i == 0) "base.apk" else file.name))
                        copy(file, zip)
                        zip.closeEntry()
                    }
                } else copy(request.files.single(), output)
            }
            progress(done, request.fileName)
            ensureActive()
            val name = request.fileName
            var target = File(dir, name)
            var n = 1
            while (!target.createNewFile()) {
                ensureActive()
                target = File(dir, "${name.substringBeforeLast('.')} (${n++}).${name.substringAfterLast('.')}")
            }
            if (!temp.renameTo(target)) { target.delete(); throw IOException("无法保存安装包") }
            target
        } finally { temp.delete() }
    }
}
