package com.cufiles.ui.media

import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import com.cufiles.audio.audioTime
import com.cufiles.data.humanSize
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun fileInformation(entry: com.cufiles.data.FileEntry, media: PreparedMedia?): MediaInfoGroup {
    val doc = media?.document
    val bytes = doc?.byteSize ?: entry.size
    val fields = linkedMapOf("名称" to entry.name)
    val ext = doc?.extension ?: entry.extension
    if (ext.isNotBlank()) fields["格式"] = ext.uppercase(Locale.ROOT).take(40)
    (doc?.mimeType ?: entry.mimeType)?.let { fields["MIME 类型"] = it }
    if (bytes >= 0) fields["大小"] = if (bytes < 1024) "$bytes 字节" else "${humanSize(bytes)}（%,d 字节）".format(bytes)
    entry.lastModified.takeIf { it > 0 }?.let { fields["修改时间"] = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(it)) }
    if (doc != null) fields["来源"] = doc.source
    media?.location?.let { fields["位置"] = it }
    return MediaInfoGroup("文件", fields)
}

private fun imageInformation(media: PreparedMedia): Map<String, String> {
    val exif = ExifInterface(requireNotNull(media.file))
    val fields = linkedMapOf<String, String>()
    fun tag(key: String, label: String, suffix: String = "") {
        exif.getAttribute(key)?.trim()?.takeIf(String::isNotBlank)?.take(400)?.let { fields[label] = it + suffix }
    }
    tag(ExifInterface.TAG_DATETIME_ORIGINAL, "拍摄时间")
    tag(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "时区")
    tag(ExifInterface.TAG_MAKE, "厂商")
    tag(ExifInterface.TAG_MODEL, "相机型号")
    tag(ExifInterface.TAG_LENS_MODEL, "镜头")
    tag(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "ISO")
    tag(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, "等效焦距", " mm")
    fun number(key: String) = exif.getAttributeDouble(key, Double.NaN).takeIf(Double::isFinite)
    number(ExifInterface.TAG_FOCAL_LENGTH)?.let { fields["焦距"] = "$it mm" }
    number(ExifInterface.TAG_F_NUMBER)?.let { fields["光圈"] = "ƒ/$it" }
    number(ExifInterface.TAG_EXPOSURE_TIME)?.takeIf { it > 0 }?.let {
        fields["曝光时间"] = if (it <= .25) "1/${Math.round(1 / it)} s" else "$it s"
    }
    number(ExifInterface.TAG_EXPOSURE_BIAS_VALUE)?.let { fields["曝光补偿"] = "$it EV" }
    number(ExifInterface.TAG_X_RESOLUTION)?.let { x -> number(ExifInterface.TAG_Y_RESOLUTION)?.let { y ->
        val unit = when (exif.getAttributeInt(ExifInterface.TAG_RESOLUTION_UNIT, 0)) { 2 -> " dpi"; 3 -> " px/cm"; else -> "" }
        fields["像素密度"] = "${x.toInt()} × ${y.toInt()}$unit"
    } }
    exif.getAttribute(ExifInterface.TAG_ORIENTATION)?.let {
        fields["方向"] = "${exif.rotationDegrees}°" + if (exif.isFlipped) " · 镜像" else ""
    }
    tag(ExifInterface.TAG_SOFTWARE, "软件")
    tag(ExifInterface.TAG_ARTIST, "作者")
    tag(ExifInterface.TAG_COPYRIGHT, "版权")
    tag(ExifInterface.TAG_IMAGE_DESCRIPTION, "描述")
    exif.latLong?.let { fields["经纬度"] = "%.6f, %.6f".format(Locale.ROOT, it[0], it[1]) }
    exif.getAltitude(Double.NaN).takeIf(Double::isFinite)?.let { fields["海拔"] = "%.1f m".format(it) }
    return fields
}

private fun videoInformation(media: PreparedMedia): Map<String, String> {
    val reader = MediaMetadataRetriever()
    val fields = linkedMapOf<String, String>()
    try {
        if (media.file == null) return emptyMap()
        reader.setDataSource(media.file.path)
        fun tag(id: Int) = reader.extractMetadata(id)?.trim()?.takeIf(String::isNotBlank)?.take(400)
        tag(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.let { fields["时长"] = audioTime(it) }
        tag(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.let { fields["容器类型"] = it }
        tag(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.let { fields["总比特率"] = "${it / 1000} kbps" }
        if (Build.VERSION.SDK_INT >= 28) tag(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.let { fields["帧数"] = it }
        tag(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.let { fields["采集帧率"] = "$it fps" }
        for ((id, key) in listOf(MediaMetadataRetriever.METADATA_KEY_TITLE to "标题",
            MediaMetadataRetriever.METADATA_KEY_ARTIST to "作者", MediaMetadataRetriever.METADATA_KEY_ALBUM to "专辑",
            MediaMetadataRetriever.METADATA_KEY_DATE to "录制时间", MediaMetadataRetriever.METADATA_KEY_LOCATION to "拍摄位置",
            MediaMetadataRetriever.METADATA_KEY_WRITER to "编写者", MediaMetadataRetriever.METADATA_KEY_GENRE to "类型")) {
            tag(id)?.let { fields[key] = it }
        }
    } finally { runCatching { reader.release() } }
    return fields
}

internal suspend fun additionalInformation(media: PreparedMedia, providers: List<MediaInfoProvider>,
                                           properties: MediaProperties = MediaProperties()): List<MediaInfoGroup> {
    val groups = mutableListOf<MediaInfoGroup>()
    val image = media.document.kind == MediaKind.IMAGE
    val fields = try { if (image) imageInformation(media) else videoInformation(media) }
        catch (_: Exception) { emptyMap() } catch (_: OutOfMemoryError) { emptyMap() }
    if (fields.isNotEmpty()) groups += MediaInfoGroup(if (image) "拍摄与 EXIF" else "媒体标签", fields)
    val doc = media.document.withProperties(properties)
    for (provider in providers.distinctBy { it.id }) {
        currentCoroutineContext().ensureActive()
        try {
            if (provider.supports(doc)) groups += provider.inspect(doc).filter { it.fields.isNotEmpty() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* An unavailable extension cannot interrupt playback. */ }
    }
    return groups
}
