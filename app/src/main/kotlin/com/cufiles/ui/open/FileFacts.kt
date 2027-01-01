package com.cufiles.ui.open

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.ExifInterface
import android.os.Build
import android.os.ParcelFileDescriptor
import com.cufiles.audio.AudioDecoder
import com.cufiles.audio.AudioTags
import com.cufiles.audio.audioTime
import com.cufiles.core.CharsetGuess
import com.cufiles.core.DefaultFileOpenRouter
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.OpenRoute
import com.cufiles.core.Paths
import com.cufiles.core.TextEncoding
import com.cufiles.core.TextHint
import com.cufiles.core.TextSniffer
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.data.ApkInspector
import com.cufiles.data.ArchiveFormat
import com.cufiles.data.ArchiveFormats
import com.cufiles.data.FileEntry
import com.cufiles.data.MimeTypes
import com.cufiles.data.humanSize
import com.cufiles.ui.components.FileKind
import com.cufiles.ui.components.FileTypeCatalog
import com.cufiles.ui.editor.SyntaxLanguage
import com.cufiles.ui.font.FONT_LIMIT
import com.cufiles.ui.font.fontSignature
import com.cufiles.ui.font.readFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.Locale
import java.util.zip.ZipFile

internal data class IncomingInfo(val entry: FileEntry, val file: File?, val format: FileFormat,
                                 val source: String, val head: ByteArray)

internal data class FileFormat(val kind: FileKind, val mime: String, val extension: String, val inferredText: Boolean = false) {
    val label: String get() = when (kind) {
        FileKind.IMAGE -> "图片"
        FileKind.VIDEO -> "视频"
        FileKind.AUDIO -> "音频"
        FileKind.CODE -> "源代码"
        FileKind.DOCUMENT -> if (mime.startsWith("text/")) "文本" else "文档"
        FileKind.PRESENTATION -> "演示文稿"
        FileKind.ARCHIVE -> "压缩包"
        FileKind.PACKAGE -> "安装包"
        FileKind.WEB -> "网页"
        FileKind.EBOOK -> "电子书"
        FileKind.KEY -> "密钥或证书"
        FileKind.SUBTITLE -> "字幕"
        FileKind.PLAYLIST -> "播放列表"
        FileKind.EMAIL -> "邮件"
        FileKind.CONTACTS -> "联系人或日历"
        FileKind.LINK -> "链接"
        FileKind.FONT -> "字体"
        FileKind.DATABASE -> "数据库"
        FileKind.DIRECTORY -> "文件夹"
        FileKind.UNKNOWN -> "未知格式"
    }
    val apk get() = com.cufiles.data.isApkFile(extension)
    val archive get() = (kind == FileKind.ARCHIVE || extension in com.cufiles.data.splitApkExtensions) && ArchiveFormats.isSupportedName("file.$extension")
}

private val formats = mapOf(
    "font/ttf" to "ttf", "font/otf" to "otf", "font/collection" to "ttc", "font/woff" to "woff", "font/woff2" to "woff2",
    "image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp", "image/gif" to "gif",
    "image/heic" to "heic", "image/avif" to "avif", "audio/wav" to "wav", "audio/x-wav" to "wav",
    "image/tiff" to "tiff", "image/svg+xml" to "svg", "image/bmp" to "bmp", "image/x-icon" to "ico",
    "image/vnd.adobe.photoshop" to "psd", "image/qoi" to "qoi", "image/jp2" to "jp2",
    "video/x-msvideo" to "avi", "video/x-flv" to "flv", "video/mp2t" to "m2ts", "video/ogg" to "ogv",
    "audio/mpeg" to "mp3", "audio/mp4" to "m4a", "audio/flac" to "flac", "audio/ogg" to "ogg",
    "video/mp4" to "mp4", "video/webm" to "webm", "video/x-matroska" to "mkv", "video/quicktime" to "mov",
    "application/pdf" to "pdf", "application/zip" to "zip", "application/x-7z-compressed" to "7z",
    "application/vnd.android.package-archive" to "apk", "application/vnd.sqlite3" to "sqlite",
    "application/vnd.rar" to "rar", "application/gzip" to "gz", "application/x-tar" to "tar",
    "application/json" to "json", "text/plain" to "txt", "text/html" to "html",
)

internal fun identifyFile(name: String, provider: String?, intent: String?, head: ByteArray): FileFormat {
    val ext = Paths.extension(name)
    val byName = FileTypeCatalog.kindOfExtension(ext)
    val declared = listOfNotNull(provider, intent).map { it.substringBefore(';').trim().lowercase() }
        .firstOrNull { it.matches(Regex("[a-z0-9.+-]+/[a-z0-9.+-]+")) && it != "application/octet-stream" }
    val fallback = MimeTypes.of(name) ?: declared
    val magic = String(head, 0, minOf(head.size, 265), Charsets.ISO_8859_1)
    val signature = fontSignature(head) ?: when {
        magic.startsWith("\u0089PNG\r\n\u001a\n") -> "image/png"
        magic.startsWith("\u00ff\u00d8\u00ff") -> "image/jpeg"
        magic.startsWith("GIF87a") || magic.startsWith("GIF89a") -> "image/gif"
        magic.startsWith("RIFF") && magic.startsWith("WEBP", 8) -> "image/webp"
        magic.startsWith("II*\u0000") || magic.startsWith("MM\u0000*") ->
            if (ext in setOf("cr2", "nef", "dng", "arw", "pef", "srw", "rw2")) fallback else "image/tiff"
        magic.startsWith("8BPS") -> "image/vnd.adobe.photoshop"
        magic.startsWith("qoif") -> "image/qoi"
        magic.startsWith("jP  \r\n\u0087\n", 4) -> "image/jp2"
        magic.startsWith("\u0000\u0000\u0001\u0000") && head.size > 22 && head[5] == 0.toByte() && head[4] != 0.toByte() -> "image/x-icon"
        Regex("(?i)^(?:\\s|<\\?xml[^>]*>)*<svg(?:\\s|>)").containsMatchIn(magic) -> "image/svg+xml"
        magic.startsWith("\u001aE\u00df\u00a3") -> when {
            fallback?.startsWith("audio/") == true -> fallback
            magic.contains("webm", true) -> "video/webm"
            else -> "video/x-matroska"
        }
        magic.startsWith("FLV\u0001") -> "video/x-flv"
        head.size > 376 && head[0] == 0x47.toByte() && head[188] == head[0] && head[376] == head[0] -> "video/mp2t"
        magic.startsWith("RIFF") && magic.startsWith("WAVE", 8) -> "audio/wav"
        magic.startsWith("fLaC") -> "audio/flac"
        magic.startsWith("ID3") -> "audio/mpeg"
        magic.startsWith("\u00ff\u00fb") || magic.startsWith("\u00ff\u00f3") -> "audio/mpeg"
        magic.startsWith("BM") && head.size > 26 && head[6].toInt() == 0 && head[7].toInt() == 0 -> "image/bmp"
        magic.startsWith("RIFF") && magic.startsWith("AVI ", 8) -> "video/x-msvideo"
        magic.startsWith("OggS") -> if (magic.contains("theora") || fallback?.startsWith("video/") == true) "video/ogg" else "audio/ogg"
        magic.startsWith("ftyp", 4) -> when (magic.substring(8).take(4)) {
            "M4A ", "M4B " -> "audio/mp4"
            "avif", "avis" -> "image/avif"
            "heic", "heix", "mif1" -> "image/heic"
            "qt  " -> "video/quicktime"
            else -> fallback?.takeIf { it.startsWith("video/") || it.startsWith("audio/") } ?: "video/mp4"
        }
        magic.startsWith("%PDF-") -> "application/pdf"
        magic.startsWith("SQLite format 3\u0000") -> "application/vnd.sqlite3"
        magic.startsWith("7z\u00bc\u00af'\u001c") -> "application/x-7z-compressed"
        magic.startsWith("Rar!\u001a\u0007") -> "application/vnd.rar"
        magic.startsWith("ustar", 257) -> "application/x-tar"
        magic.startsWith("\u001f\u008b") -> if (ext == "svgz" || declared == "image/svg+xml") "image/svg+xml" else "application/gzip"
        magic.startsWith("PK\u0003\u0004") || magic.startsWith("PK\u0005\u0006") -> when {
            ext in com.cufiles.data.splitApkExtensions -> fallback
            ext == "apk" || declared == "application/vnd.android.package-archive" -> "application/vnd.android.package-archive"
            ext in setOf("docx", "pptx", "xlsx", "docm", "pptm", "xlsm", "epub", "odt", "odp", "ods", "jar", "aar", "cbz") -> fallback
            else -> "application/zip"
        }
        else -> null
    }
    val detectedText = if (signature == null && byName == FileKind.UNKNOWN && head.isNotEmpty())
        TextSniffer.sniff(head, name, null).hint == TextHint.LikelyText else false
    val mime = signature ?: fallback ?: if (detectedText) "text/plain" else "application/octet-stream"
    val kind = when {
        signature?.startsWith("font/") == true -> FileKind.FONT
        signature == null && byName != FileKind.UNKNOWN -> byName
        signature == fallback && byName != FileKind.UNKNOWN -> byName
        else -> FileTypeCatalog.kindOfMime(mime)
    }
    val actual = if (ext.isNotBlank() && byName != FileKind.UNKNOWN && (signature == null || signature == fallback)) ext
        else formats[mime] ?: ext
    return FileFormat(kind, mime, actual, inferredText = detectedText && fallback == null)
}

internal data class FileFacts(val fields: Map<String, String>, val preview: Bitmap? = null, val note: String? = null,
                              val direct: BuiltIn? = null)

/** Reuse the browser's decision with the header already read for this VIEW request. */
internal suspend fun IncomingInfo.directText(): BuiltIn? {
    val candidate = if (format.inferredText) entry.copy(mimeType = null) else entry
    if (!hasTextHandler(candidate) || format.mime == "application/pdf") return null
    val router = DefaultFileOpenRouter(readHead = { _, limit -> if (head.size <= limit) head else head.copyOf(limit) })
    val ref = EditorDocumentRef(entry.toLocation(), entry.name, readOnly = !entry.permissions.writable)
    return BuiltIn.TEXT.takeIf { router.route(ref, entry.mimeType) is OpenRoute.Editor }
}

/** ZIP uses the parsed directory below. For the other containers require a matching header. */
internal fun IncomingInfo.matchesArchive(): Boolean {
    if (!format.archive || head.isEmpty()) return false
    val type = ArchiveFormats.formatOf(file?.name ?: entry.name) ?: return false
    fun matches(magic: String, at: Int = 0) = at + magic.length <= head.size &&
        magic.indices.all { (head[at + it].toInt() and 255) == magic[it].code }
    return when (type) {
        ArchiveFormat.ZIP -> ArchiveFormats.formatOf("file.${format.extension}") == ArchiveFormat.ZIP
        ArchiveFormat.SEVEN_Z -> matches("7z\u00bc\u00af'\u001c")
        ArchiveFormat.RAR -> matches("Rar!\u001a\u0007")
        ArchiveFormat.GZIP, ArchiveFormat.TAR_GZ -> matches("\u001f\u008b\u0008")
        ArchiveFormat.BZIP2, ArchiveFormat.TAR_BZ2 -> matches("BZh")
        ArchiveFormat.XZ, ArchiveFormat.TAR_XZ -> matches("\u00fd7zXZ\u0000")
        ArchiveFormat.TAR -> matches("ustar", 257)
        ArchiveFormat.ISO -> matches("CD001", 32769)
    }
}

internal fun textFacts(info: IncomingInfo): Map<String, String> {
    val head = info.head
    val guess = TextEncoding.detectByBom(head) ?: TextEncoding.detectWithoutBom(head)
    val charset = when (guess) {
        is CharsetGuess.Certain -> guess.charset
        is CharsetGuess.Probable -> guess.charset
        CharsetGuess.Unknown -> null
    }
    val language = SyntaxLanguage.fromFileName(info.entry.name)
    return buildMap {
        if (language != SyntaxLanguage.Plain) put("语法", language.displayName)
        if (head.isEmpty()) { put("内容", "空文件"); return@buildMap }
        if (charset == null || TextSniffer.sniff(head, info.entry.name, null).hint == TextHint.LikelyBinary) {
            put("编码", "无法确定"); return@buildMap
        }
        put("编码", charset.name() + if (guess is CharsetGuess.Probable) "（推测）" else "")
        val text = String(TextEncoding.stripBom(head), charset)
        val eol = TextEncoding.detectLineEndings(text)
        put("换行符", when (eol.style) {
            LineEndingStyle.Crlf -> "CRLF"
            LineEndingStyle.Cr -> "CR"
            LineEndingStyle.Lf -> "LF"
            LineEndingStyle.Mixed -> "混合"
            LineEndingStyle.None -> "无"
        })
        if (info.entry.size == head.size.toLong()) {
            put("总行数", (1 + eol.lfOnlyCount + eol.crOnlyCount + eol.crlfCount).toString())
            put("字符数", text.codePointCount(0, text.length).toString())
        } else put("分析范围", "文件开头 64 KiB")
    }
}

private fun previewImage(source: IncomingFile, fields: MutableMap<String, String>): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    source.stream().use { BitmapFactory.decodeStream(it, null, opts) }
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    fields["分辨率"] = "${opts.outWidth} × ${opts.outHeight} px"
    fields["方向"] = when { opts.outWidth == opts.outHeight -> "正方形"; opts.outWidth > opts.outHeight -> "横向"; else -> "纵向" }
    if (Build.VERSION.SDK_INT >= 26) opts.outColorSpace?.name?.let { fields["色彩空间"] = it }
    val edge = maxOf(opts.outWidth, opts.outHeight)
    if (opts.outMimeType == "image/jpeg" || opts.outMimeType == "image/heif") {
        runCatching {
            source.stream().use { input ->
                val tags = ExifInterface(input)
                for ((key, label) in listOf("DateTimeOriginal" to "拍摄时间", "Make" to "厂商", "Model" to "相机型号",
                    "FocalLength" to "焦距", "FNumber" to "光圈", "ExposureTime" to "曝光时间", "ISOSpeedRatings" to "ISO")) {
                    tags.getAttribute(key)?.trim()?.take(120)?.takeIf(String::isNotEmpty)?.let { fields[label] = it }
                }
            }
        }
    }
    opts.inJustDecodeBounds = false
    while (edge / opts.inSampleSize.coerceAtLeast(1) > 1024) opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    return source.stream().use { BitmapFactory.decodeStream(it, null, opts) }
}

private data class MediaFacts(val art: Bitmap?, val direct: BuiltIn?)

private fun mediaFacts(context: Context, source: IncomingFile, info: IncomingInfo, fields: MutableMap<String, String>): MediaFacts {
    val audio = info.format.kind == FileKind.AUDIO
    var hasAudio = false
    var hasVideo = false
    var art: Bitmap? = null
    if (audio && info.file != null) try {
        ParcelFileDescriptor.open(info.file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            val handle = AudioDecoder.open(descriptor.fd)
            if (handle != 0L) try {
                AudioDecoder.info(handle)?.let { data ->
                    hasAudio = true
                    val tags = AudioTags.parse(data, info.entry.name)
                    if (tags.duration > 0) fields["时长"] = audioTime(tags.duration)
                    fields.putAll(tags.details)
                }
            } finally { AudioDecoder.close(handle) }
        }
    } catch (_: LinkageError) { } catch (_: Exception) { }
    val metadata = MediaMetadataRetriever()
    try {
        metadata.setDataSource(context, source.uri)
        fun tag(id: Int) = metadata.extractMetadata(id)?.trim()?.take(300)?.takeIf { it.isNotBlank() }
        if (tag(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes") hasAudio = true
        if (tag(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes") hasVideo = true
        tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { fields["时长"] = audioTime(it) }
        for ((id, label) in listOf(MediaMetadataRetriever.METADATA_KEY_TITLE to "标题",
            MediaMetadataRetriever.METADATA_KEY_ARTIST to "艺术家", MediaMetadataRetriever.METADATA_KEY_ALBUM to "专辑",
            MediaMetadataRetriever.METADATA_KEY_COMPOSER to "作曲", MediaMetadataRetriever.METADATA_KEY_GENRE to "流派",
            MediaMetadataRetriever.METADATA_KEY_YEAR to "年份")) {
            tag(id)?.let { fields[label] = it }
        }
        tag(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.let { fields["比特率"] = "${(it + 500) / 1000} kbps" }
        if (!audio) {
            val width = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (width != null && height != null) fields["分辨率"] = "$width × $height px"
            tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.let { fields["旋转角度"] = "$it°" }
            tag(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.let { fields["采集帧率"] = "$it fps" }
            if (Build.VERSION.SDK_INT >= 27) art = metadata.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 480, 270)
        } else {
            metadata.embeddedPicture?.let { bytes ->
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                options.inSampleSize = (maxOf(options.outWidth, options.outHeight) / 240).coerceAtLeast(1)
                options.inJustDecodeBounds = false
                art = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            }
        }
    } catch (_: Exception) { /* MediaExtractor can still provide technical metadata. */ }
    finally { runCatching { metadata.release() } }
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, source.uri, null)
        for (i in 0 until minOf(16, extractor.trackCount)) {
            val track = extractor.getTrackFormat(i)
            fun integer(key: String) = runCatching { track.getInteger(key) }.getOrNull()?.takeIf { it > 0 }
            val type = track.getString(MediaFormat.KEY_MIME) ?: continue
            val codec = type.substringAfter('/').uppercase(Locale.ROOT)
            if (type.startsWith("audio/")) {
                hasAudio = true
                if ("编码" !in fields) fields["音频编码"] = codec
                integer(MediaFormat.KEY_SAMPLE_RATE)?.let { fields["采样率"] = "$it Hz" }
                integer(MediaFormat.KEY_CHANNEL_COUNT)?.let { fields["声道"] = when (it) { 1 -> "单声道"; 2 -> "立体声"; else -> "$it 声道" } }
            } else if (type.startsWith("video/")) {
                hasVideo = true
                fields["视频编码"] = codec
                integer(MediaFormat.KEY_FRAME_RATE)?.let { fields["帧率"] = "$it fps" }
            }
        }
    } catch (_: Exception) { } finally { extractor.release() }
    return MediaFacts(art, when {
        audio && hasAudio && !hasVideo && info.entry.extension.lowercase() !in setOf("aup", "aup3") -> BuiltIn.AUDIO
        !audio && hasVideo -> BuiltIn.VIDEO
        else -> null
    })
}

internal suspend fun inspectFile(context: Context, source: IncomingFile, info: IncomingInfo): FileFacts {
    val fields = linkedMapOf<String, String>()
    var preview: Bitmap? = null
    var direct: BuiltIn? = null
    val kind = info.format.kind
    val ext = info.format.extension
    val head = info.head
    try {
        when {
            head.isEmpty() -> {
                fields["内容"] = "空文件"
                direct = info.directText()
            }
            kind == FileKind.FONT -> {
                if (info.entry.size > FONT_LIMIT) throw FileProblem("字体文件超过 128 MiB")
                val file = source.materialize(info, "")
                val dir = com.cufiles.ui.font.fontWorkspace(context)
                try {
                    val face = readFont(file, dir, 0, enumerate = false)
                    fields.putAll(face.details.filterKeys { it != "文件大小" })
                    face.names[5]?.let { fields["版本"] = it }
                    direct = BuiltIn.FONT
                } catch (_: LinkageError) { throw FileProblem("此设备无法加载字体引擎") }
                finally { dir.deleteRecursively() }
            }
            kind == FileKind.IMAGE -> {
                direct = BuiltIn.IMAGE
                if (ext !in setOf("svg", "svgz")) preview = previewImage(source, fields)
            }
            kind == FileKind.AUDIO || kind == FileKind.VIDEO -> {
                val media = mediaFacts(context, source, info, fields)
                preview = media.art
                direct = if (kind == FileKind.VIDEO) BuiltIn.VIDEO else media.direct
            }
            info.format.apk -> {
                val apk = com.cufiles.data.withApkFiles(source.materialize(info, ext), ext, context.cacheDir) {
                    ApkInspector.inspect(context, it)
                }
                direct = BuiltIn.APK
                preview = apk.icon
                fields["应用名称"] = apk.label
                fields["包名"] = apk.packageName
                apk.split?.let {
                    fields["分包格式"] = "${it.type} · ${it.names.size + 1} 个 APK"
                    fields["主包"] = it.baseName
                }
                fields["版本"] = "${apk.version} (${apk.versionCode})"
                fields["最低 / 目标 SDK"] = "${apk.minSdk} / ${apk.targetSdk}"
                fields["声明权限"] = "${apk.permissions.size} 项"
                fields["处理器架构"] = apk.abis.joinToString().ifEmpty { "无原生库" }
                fields["DEX 文件"] = "${apk.dexCount} 个"
                fields["可调试"] = if (apk.debuggable) "是" else "否"
                fields["加固状态"] = apk.protection
            }
            info.format.mime == "application/pdf" -> {
                fields["格式版本"] = String(head, 0, minOf(8, head.size), Charsets.US_ASCII).takeIf { it.startsWith("%PDF-") }?.drop(5) ?: "PDF"
                ParcelFileDescriptor.open(source.materialize(info, "pdf"), ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { renderer ->
                        fields["页数"] = "${renderer.pageCount} 页"
                        if (renderer.pageCount > 0) renderer.openPage(0).use { fields["首页尺寸"] = "${it.width} × ${it.height} pt" }
                    }
                }
            }
            info.format.archive && ArchiveFormats.formatOf("file.$ext") == ArchiveFormat.ZIP -> {
                ZipFile(source.materialize(info)).use { zip ->
                    fields["条目"] = "${zip.size()} 项"
                    var files = 0; var size = 0L
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        currentCoroutineContext().ensureActive()
                        val entry = entries.nextElement()
                        if (!entry.isDirectory) { files++; size = Math.addExact(size, entry.size.coerceAtLeast(0)) }
                    }
                    fields["文件"] = "$files 个"
                    fields["解压后大小"] = humanSize(size)
                    zip.comment?.take(256)?.let { fields["注释"] = it }
                }
            }
            kind == FileKind.DATABASE && head.size >= 100 && String(head, 0, 15, Charsets.US_ASCII) == "SQLite format 3" -> {
                val data = java.nio.ByteBuffer.wrap(head)
                val page = data.getShort(16).toInt() and 65535
                fields["数据库"] = "SQLite 3"
                fields["页大小"] = "${if (page == 1) 65536 else page} 字节"
                fields["页数"] = (data.getInt(28).toLong() and 0xffffffffL).toString()
                fields["用户版本"] = data.getInt(60).toString()
            }
            ext in setOf("docx", "pptx", "xlsx", "odt", "ods", "odp", "epub") -> {
                ZipFile(source.materialize(info)).use { zip ->
                    fields["文档格式"] = ext.uppercase(Locale.ROOT)
                    fields["内部条目"] = "${zip.size()} 项"
                    if (ext == "pptx" || ext == "xlsx") {
                        val pattern = if (ext == "pptx") Regex("ppt/slides/slide[0-9]+\\.xml") else Regex("xl/worksheets/sheet[0-9]+\\.xml")
                        fields[if (ext == "pptx") "幻灯片" else "工作表"] = zip.entries().asSequence().count { pattern.matches(it.name) }.toString()
                    }
                }
            }
            hasTextHandler(info.entry) || kind in setOf(FileKind.CODE, FileKind.SUBTITLE, FileKind.PLAYLIST, FileKind.WEB) -> {
                fields.putAll(textFacts(info))
                direct = info.directText()
            }
            else -> {
                if (kind == FileKind.ARCHIVE) fields["归档格式"] = ArchiveFormats.formatOf(info.entry.name)?.label ?: ext.uppercase()
                fields["文件头"] = head.take(12).joinToString(" ") { "%02X".format(it) }
                fields["内容特征"] = if (TextSniffer.sniff(head, "", null).hint == TextHint.LikelyText) "可能为文本" else "二进制数据"
            }
        }
    } catch (e: CancellationException) { throw e } catch (e: Exception) {
        return FileFacts(fields, preview, if (e is FileProblem) e.message else "无法完整解析${info.format.label}，文件可能已损坏、加密或格式不符")
    }
    if (direct == null && info.matchesArchive()) direct = BuiltIn.ARCHIVE
    return FileFacts(fields, preview, if (fields.isEmpty()) "未读取到更多格式信息" else null, direct)
}
