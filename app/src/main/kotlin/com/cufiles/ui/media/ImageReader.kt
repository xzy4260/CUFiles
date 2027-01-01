package com.cufiles.ui.media

import android.content.res.Resources
import android.graphics.*
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.exifinterface.media.ExifInterface
import com.caverock.androidsvg.SVG
import com.cufiles.ui.open.FileProblem
import com.cufiles.ui.open.prefix
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.*

internal object StillDecoder {
    init { System.loadLibrary("cufiles_image") }
    external fun decode(fd: Int, codec: String, maxPixels: Int, dimensions: IntArray): Bitmap?
}

internal data class Photo(
    val drawable: Drawable,
    val width: Int,
    val height: Int,
    val fields: Map<String, String>,
    val regionFile: File? = null,
)

private fun extraDecoder(ext: String, head: ByteArray): String? = when (ext) {
    "tif", "tiff" -> "tiff"
    "tga" -> "targa"
    "j2k", "jp2", "jpc", "jpf", "jpx" -> "jpeg2000"
    "ras" -> "sunrast"
    "pnm" -> when (head.getOrNull(1)?.toInt()?.toChar()) {
        '1', '4' -> "pbm"
        '2', '5' -> "pgm"
        '7' -> "pam"
        else -> "ppm"
    }
    "psd", "qoi", "pcx", "exr", "hdr", "dds", "pbm", "pgm", "ppm", "pam", "pfm", "xbm", "xpm" -> ext
    else -> null
}

private fun readSvg(file: File, budget: Int, fields: MutableMap<String, String>): Bitmap {
    val limit = 4 * 1024 * 1024
    val bytes = file.inputStream().buffered().use { input ->
        input.mark(2)
        val gzip = input.read() == 31 && input.read() == 139
        input.reset()
        (if (gzip) GZIPInputStream(input) else input).use { it.prefix(limit + 1) }
    }
    if (bytes.size > limit) throw FileProblem("矢量图解压后超过 4 MiB")
    SVG.setInternalEntitiesEnabled(false)
    val svg = SVG.getFromInputStream(ByteArrayInputStream(bytes))
    val box = svg.documentViewBox
    val w = svg.documentWidth.takeIf { it > 0 } ?: box?.width() ?: 512f
    val h = svg.documentHeight.takeIf { it > 0 } ?: box?.height() ?: 512f
    require(w.isFinite() && h.isFinite() && w > 0 && h > 0)
    fields["画布"] = "${w.toInt()} × ${h.toInt()}"
    svg.documentTitle?.takeIf(String::isNotBlank)?.let { fields["标题"] = it.take(200) }
    svg.documentDescription?.takeIf(String::isNotBlank)?.let { fields["描述"] = it.take(512) }
    if (box == null) svg.setDocumentViewBox(0f, 0f, w, h)
    val ratio = min(4096.0 / max(w, h), sqrt(budget / (w.toDouble() * h)))
    val bitmap = Bitmap.createBitmap((w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    svg.setDocumentWidth("100%")
    svg.setDocumentHeight("100%")
    svg.renderToCanvas(Canvas(bitmap))
    return bitmap
}

private fun sample(w: Int, h: Int, budget: Int): Int {
    var n = 1
    while (w / n > 8192 || h / n > 8192 || (w / n).toLong() * (h / n) > budget) n *= 2
    return n
}

private fun orient(bitmap: Bitmap, tags: ExifInterface?): Bitmap {
    if (tags == null || (!tags.isFlipped && tags.rotationDegrees == 0)) return bitmap
    val transform = Matrix().apply {
        if (tags.isFlipped) postScale(-1f, 1f)
        postRotate(tags.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
}

/** Decode one small frame for a file row. Never start an animation or allocate a viewer-sized bitmap. */
internal fun imageThumbnail(file: File, extension: String, size: Int): Bitmap? {
    val budget = size * size * 4
    if (extension == "svg" || extension == "svgz") return readSvg(file, budget, mutableMapOf())
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
        val opts = BitmapFactory.Options().apply { inSampleSize = sample(bounds.outWidth, bounds.outHeight, budget) }
        val frame = BitmapFactory.decodeFile(file.path, opts) ?: return null
        val exif = if (bounds.outMimeType in setOf("image/jpeg", "image/heif", "image/webp", "image/png"))
            runCatching { ExifInterface(file) }.getOrNull() else null
        return orient(frame, exif)
    }
    val codec = extraDecoder(extension, file.inputStream().use { it.prefix(16) }) ?: return null
    if (file.length() > 16L * 1024 * 1024) return null
    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
        StillDecoder.decode(it.fd, codec, budget, IntArray(2))
    }
}

internal fun readPhoto(source: PreparedMedia, resources: Resources): Photo {
    val file = requireNotNull(source.file)
    val ext = source.document.extension
    val head = file.inputStream().use { it.prefix(16) }
    val fields = linkedMapOf<String, String>()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    var width = bounds.outWidth
    var height = bounds.outHeight
    val vector = ext == "svg" || ext == "svgz" || file.extension.equals("svgz", true)
    val tags = if (ext in setOf("jpg","jpeg","jpe","jfif","png","webp","heic","heif","avif","tiff","tif","dng","cr2","arw","nef","raf","orf","rw2","pef","srw"))
        runCatching { ExifInterface(file) }.getOrNull() else null
    val rotated = tags?.rotationDegrees in listOf(90, 270)
    val budget = (Runtime.getRuntime().maxMemory() / 24).coerceIn(2_000_000, 10_000_000).toInt()
    var engine = "Android"
    var bitmap: Bitmap? = null
    var image: Drawable? = null
    if (vector) {
        bitmap = readSvg(file, budget, fields)
        engine = "AndroidSVG"
    } else if (Build.VERSION.SDK_INT >= 28 && width > 0 && height > 0) {
        image = try {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                width = info.size.width
                height = info.size.height
                val limit = if (info.isAnimated) min(budget, 3_500_000) else budget
                decoder.setTargetSampleSize(sample(width, height, limit))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                info.colorSpace?.name?.let { fields["色彩空间"] = it }
            }
        } catch (_: Exception) { null }
    }
    if (image == null && bitmap == null && width > 0 && height > 0) {
        val opts = BitmapFactory.Options().apply { inSampleSize = sample(width, height, budget) }
        bitmap = BitmapFactory.decodeFile(file.path, opts)?.let { orient(it, tags) }
        if (rotated) {
            val originalWidth = width
            width = height
            height = originalWidth
        }
    }
    if (bitmap == null && image == null) {
        val codec = extraDecoder(ext, head)
        if (codec != null) {
            val dimensions = IntArray(2)
            bitmap = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                StillDecoder.decode(it.fd, codec, budget, dimensions)
            }?.let { orient(it, tags) }
            width = dimensions[if (rotated) 1 else 0]
            height = dimensions[if (rotated) 0 else 1]
            engine = "FFmpeg · $codec"
        }
        if (bitmap == null && tags?.hasThumbnail() == true) {
            bitmap = tags.thumbnailBitmap?.let { orient(it, tags) }
            engine = "EXIF 内嵌预览"
            fields["预览来源"] = "内嵌缩略图"
        }
    }
    val displayed = image ?: bitmap?.let { BitmapDrawable(resources, it) }
        ?: throw FileProblem("无法解码此图片，请检查格式和文件完整性")
    val raster = (displayed as? BitmapDrawable)?.bitmap
    if (width <= 0 || height <= 0) { width = displayed.intrinsicWidth; height = displayed.intrinsicHeight }
    if (!vector) fields["分辨率"] = "$width × $height px"
    if (displayed is Animatable) fields["图像类型"] = "动画"
    if (vector) fields["图像类型"] = "矢量图"
    if (ext == "psd") fields["图像类型"] = "合成预览"
    if (raster != null) {
        if (Build.VERSION.SDK_INT >= 26) raster.colorSpace?.name?.let { fields["色彩空间"] = it }
        if (vector || raster.width != width || raster.height != height) fields["解码尺寸"] = "${raster.width} × ${raster.height} px"
        fields["解码透明通道"] = if (raster.hasAlpha()) "有" else "无"
        raster.config?.name?.let { fields["像素格式"] = it }
    }
    fields["解码器"] = engine
    val tile = if (raster != null && raster.width < width && !rotated && tags?.isFlipped != true &&
        tags?.rotationDegrees != 180 && bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp")) file else null
    return Photo(displayed, width, height, fields, tile)
}
