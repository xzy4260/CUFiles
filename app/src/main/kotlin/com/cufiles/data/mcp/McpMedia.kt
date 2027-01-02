package com.cufiles.data.mcp

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import com.cufiles.audio.AudioDecoder
import com.cufiles.audio.AudioSession
import com.cufiles.audio.AudioTags
import com.cufiles.data.ApkInspector
import com.cufiles.data.FileEntry
import com.cufiles.data.isApkFile
import com.cufiles.data.withApkFiles
import com.cufiles.ui.media.MediaRequest
import com.cufiles.ui.media.additionalInformation
import com.cufiles.ui.media.prepareMedia
import com.cufiles.ui.media.readPhoto
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private fun File.entry() = FileEntry(path, name, path, false, length(), lastModified(), isHidden)

internal class McpMedia(private val context: Context, private val scope: CoroutineScope) {
    private var playing: AudioSession? = null
    private var playback: Job? = null

    fun stop() {
        playing?.close()
        playing = null
        playback?.cancel()
        playback = null
    }

    suspend fun play(file: File): JSONObject = withContext(Dispatchers.Main.immediate) {
        stop()
        val session = AudioSession(context, file.entry())
        playing = session
        playback = scope.launch(Dispatchers.Main.immediate) {
            val player = launch { session.run() }
            try {
                while (player.isActive && !session.finished && session.error == null) delay(200)
            } finally {
                session.close()
                player.cancel()
                if (playing === session) playing = null
            }
        }
        withTimeoutOrNull(8000) {
            while (session.tags == null && session.error == null && playing === session) delay(50)
        }
        if (!session.playing && !session.finished) {
            stop()
            error(session.error ?: "未获得音频焦点或无法播放")
        }
        json("playing" to session.playing, "path" to file.path)
    }

    suspend fun apk(file: File): JSONObject {
        require(isApkFile(file.extension)) { "需要 APK、APKS、XAPK 或 APKM 文件" }
        return withApkFiles(file, file.extension, context.cacheDir) { files ->
            val info = ApkInspector.inspect(context, files)
            val signature = ApkInspector.verify(files.base)
            json("name" to info.label, "packageName" to info.packageName, "versionName" to info.version,
                "versionCode" to info.versionCode, "bytes" to file.length(), "minSdk" to info.minSdk,
                "targetSdk" to info.targetSdk, "debuggable" to info.debuggable, "permissions" to JSONArray(info.permissions),
                "abis" to JSONArray(info.abis), "dexCount" to info.dexCount, "protection" to info.protection,
                "splits" to JSONArray(info.split?.names.orEmpty()), "baseSignature" to signature.status,
                "verified" to signature.verified, "certificate" to JSONObject(signature.certificates.toMap()))
        }
    }

    suspend fun inspect(file: File, video: Boolean): JSONObject {
        val entry = file.entry()
        val source = prepareMedia(context, MediaRequest.browser(entry, listOf(entry), video), entry, {}, {})
        val result = json("path" to file.path, "bytes" to file.length(), "mime" to source.document.mimeType)
        if (video) {
            result.put("tracks", tracks(file))
            val reader = MediaMetadataRetriever()
            try {
                reader.setDataSource(file.path)
                fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull()
                result.put("width", number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                    .put("height", number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                    .put("rotation", number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION))
                    .put("durationMs", number(MediaMetadataRetriever.METADATA_KEY_DURATION))
                    .put("bitrate", number(MediaMetadataRetriever.METADATA_KEY_BITRATE))
            } finally { reader.release() }
            require(result.has("width") || result.getJSONArray("tracks").length() > 0) { "无法识别视频" }
        } else {
            val photo = readPhoto(source, context.resources)
            result.put("width", photo.width).put("height", photo.height).put("image", JSONObject(photo.fields))
                .put("animated", photo.drawable is android.graphics.drawable.Animatable)
        }
        for (group in additionalInformation(source, emptyList())) result.put(group.title, JSONObject(group.fields))
        return result
    }

    private fun tracks(file: File): JSONArray {
        val result = JSONArray()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            repeat(extractor.trackCount.coerceAtMost(64)) { index ->
                val format = extractor.getTrackFormat(index)
                val track = json("mime" to format.getString(MediaFormat.KEY_MIME))
                for (key in listOf("width", "height", "frame-rate", "sample-rate", "channel-count", "bitrate", "profile", "level")) {
                    if (format.containsKey(key)) runCatching { track.put(key, format.getInteger(key)) }
                }
                if (format.containsKey(MediaFormat.KEY_LANGUAGE)) track.put("language", format.getString(MediaFormat.KEY_LANGUAGE))
                result.put(track)
            }
        } catch (_: Exception) { /* The platform may only expose container metadata. */ }
        finally { extractor.release() }
        return result
    }

    private inline fun <T> decode(file: File, block: (Long) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            val decoder = AudioDecoder.open(fd.fd)
            require(decoder != 0L) { "FFmpeg 未找到可解码的音轨" }
            try { block(decoder) } finally { AudioDecoder.close(decoder) }
        }

    fun audio(file: File): JSONObject = decode(file) { decoder ->
        val raw = AudioDecoder.info(decoder) ?: error("无法读取音频信息")
        val tags = AudioTags.parse(raw, file.name)
        json("path" to file.path, "bytes" to file.length(), "title" to tags.title, "artist" to tags.artist,
            "album" to tags.album, "durationMs" to tags.duration, "quality" to tags.quality?.name,
            "details" to JSONObject(tags.details.toMap()), "tracks" to tracks(file))
    }

    suspend fun remux(file: File, output: File, extension: String, action: String) {
        val format = when (extension.lowercase()) {
            "mkv", "mka" -> "matroska"
            "m4a" -> "ipod"
            "aac" -> "adts"
            "mp4", "mov", "webm", "ogg", "mp3", "flac", "wav" -> extension.lowercase()
            else -> error("不支持的输出容器")
        }
        val mode = when (action) { "extract_audio" -> 1; "mute_video" -> 2; else -> 0 }
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
            ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY).use { dest ->
                val handle = AudioDecoder.muxOpen(input.fd, dest.fd, format, mode)
                check(handle != 0L) { "缺少所选轨道或编码与目标容器不兼容" }
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val step = AudioDecoder.muxStep(handle)
                        check(step >= 0) { "FFmpeg 封装失败，请检查文件和目标格式" }
                        if (step == 0) break
                    }
                } finally { AudioDecoder.muxClose(handle) }
            }
        }
    }

    /** The bundled FFmpeg decoder supplies stereo 48 kHz signed 16-bit PCM. No shell or URL inputs. */
    suspend fun wav(file: File, output: File, start: Int, duration: Int?): Long = decode(file) { decoder ->
        require(start >= 0 && (duration == null || duration > 0)) { "时间范围无效" }
        val frame = ByteBuffer.allocateDirect(32768)
        val cap = minOf(0xffffffffL - 36, output.usableSpace - (16L shl 20))
        var skip = start * 192L
        val wanted = duration?.let { it * 192L } ?: Long.MAX_VALUE
        var count = 0L
        RandomAccessFile(output, "rw").use { dest ->
            dest.seek(44)
            while (count < wanted) {
                currentCoroutineContext().ensureActive()
                frame.clear()
                val n = AudioDecoder.read(decoder, frame)
                require(n >= 0) { "FFmpeg 解码失败" }
                if (n == 0) break
                val omit = minOf(skip, n.toLong()).toInt()
                skip -= omit
                val keep = minOf(n - omit.toLong(), wanted - count).toInt()
                require(count + keep <= cap) { "WAV 超出可用空间或格式上限" }
                frame.position(omit)
                frame.limit(omit + keep)
                while (frame.hasRemaining()) dest.channel.write(frame)
                count += keep
            }
            require(count > 0) { "指定范围内没有音频" }
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt((count + 36).toInt()).put("WAVEfmt ".toByteArray()).putInt(16)
                .putShort(1).putShort(2).putInt(48000).putInt(192000).putShort(4).putShort(16)
                .put("data".toByteArray()).putInt(count.toInt())
            dest.seek(0)
            dest.write(header.array())
        }
        count / 192
    }
}
