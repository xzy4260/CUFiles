package com.cufiles.audio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.data.ArchiveReader
import com.cufiles.data.FileEntry
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.RemoteFileRepository
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** 只接受已打开的文件描述符。每个句柄只由一个播放协程操作并释放。 */
internal object AudioDecoder {
    init { System.loadLibrary("cufiles_audio") }
    external fun open(fd: Int): Long
    external fun info(handle: Long): ByteArray?
    external fun cover(handle: Long): ByteArray?
    external fun read(handle: Long, buffer: ByteBuffer): Int
    external fun seek(handle: Long, position: Long): Boolean
    external fun close(handle: Long)
    external fun muxOpen(input: Int, output: Int, format: String, mode: Int): Long
    external fun muxStep(handle: Long): Int
    external fun muxClose(handle: Long)
}

/** 归档及网络流转为可随机读取的匿名文件，描述符关闭后由系统回收。 */
private suspend fun anonymousFile(context: Context, stream: InputStream): ParcelFileDescriptor = stream.use { input ->
    val file = File.createTempFile("preview-", null, context.cacheDir)
    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)
    try {
        check(file.delete()) { "无法创建临时音频流" }
        val bytes = ByteArray(128 * 1024)
        ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use { out ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = input.read(bytes)
                if (count < 0) break
                out.write(bytes, 0, count)
            }
        }
        Os.lseek(fd.fileDescriptor, 0, OsConstants.SEEK_SET)
        fd
    } catch (t: Throwable) {
        fd.close()
        file.delete()
        throw t
    }
}

private suspend fun openAudio(context: Context, entry: FileEntry): ParcelFileDescriptor {
    return when (val location = entry.toLocation()) {
        is FileLocation.LocalPath -> {
            val ref = ArchivePaths.parse(location)
            if (ref == null) ParcelFileDescriptor.open(File(location.path), ParcelFileDescriptor.MODE_READ_ONLY)
            else anonymousFile(context, ArchiveReader().openEntryStream(ref.archivePath, ref.innerPath).getOrThrow())
        }
        is FileLocation.RemotePath -> {
            val config = RemoteStoreStore.stores.value.firstOrNull { it.id == location.configId }
                ?: throw IOException("未连接网络存储")
            val input = RemoteFileRepository(config).openRead(location).valueOrNull ?: throw IOException("无法读取网络音频")
            anonymousFile(context, input)
        }
        is FileLocation.SafUri -> {
            val uri = DocumentsContract.buildDocumentUriUsingTree(Uri.parse(location.treeUri), location.docId)
            val fd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("无法打开文档")
            if (fd.statSize > 0) fd else anonymousFile(context, ParcelFileDescriptor.AutoCloseInputStream(fd))
        }
    }
}

private fun decodePicture(data: ByteArray): Bitmap? {
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, opts)
    val edge = maxOf(opts.outWidth, opts.outHeight)
    if (edge !in 1..32768) return null
    while (edge / opts.inSampleSize.coerceAtLeast(1) > 512) opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
    opts.inJustDecodeBounds = false
    return BitmapFactory.decodeByteArray(data, 0, data.size, opts)
}

/** 生命周期等于本次面板展示。播放进度和循环开关仅保留在该实例中。 */
internal class AudioSession(private val context: Context, val entry: FileEntry) {
    var tags by mutableStateOf<AudioTags?>(null)
        private set
    var picture by mutableStateOf<Bitmap?>(null)
        private set
    var position by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var loop by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
        private set
    var finished by mutableStateOf(false)
        private set
    private val requested = AtomicLong(-1)
    @Volatile private var released = false
    private var foreground = true
    private val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val listener = AudioManager.OnAudioFocusChangeListener { change -> if (change < 0) pause() }
    private val focus = if (Build.VERSION.SDK_INT >= 26) AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(attrs).setOnAudioFocusChangeListener(listener).setWillPauseWhenDucked(true).build() else null

    @Suppress("DEPRECATION")
    fun pause() {
        playing = false
        if (Build.VERSION.SDK_INT >= 26) manager.abandonAudioFocusRequest(requireNotNull(focus))
        else manager.abandonAudioFocus(listener)
    }

    fun foreground(active: Boolean) {
        foreground = active
        if (!active) pause()
    }

    @Suppress("DEPRECATION")
    fun toggle() {
        if (released || tags == null || !foreground || error != null) return
        if (playing) return pause()
        val result = if (Build.VERSION.SDK_INT >= 26) manager.requestAudioFocus(requireNotNull(focus))
            else manager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            if (finished) seek(0)
            playing = true
        }
    }

    fun seek(ms: Long) {
        val max = tags?.duration ?: return
        if (max <= 0 && ms != 0L) return
        val time = ms.coerceIn(0L, (max - 1L).coerceAtLeast(0))
        finished = false
        position = time
        requested.set(time)
    }

    fun close() {
        if (released) return
        released = true
        pause()
    }

    suspend fun run() {
        try {
            withContext(Dispatchers.IO) {
                openAudio(context, entry).use { fd ->
                    currentCoroutineContext().ensureActive()
                    if (released) return@use
                    val handle = try { AudioDecoder.open(fd.fd) } catch (_: LinkageError) { 0L }
                    if (handle == 0L) playPlatform(fd) else try {
                        currentCoroutineContext().ensureActive()
                        val info = AudioDecoder.info(handle) ?: throw IOException()
                        val sylt = if (entry.extension.equals("mp3", true)) runCatching {
                            ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(fd.fileDescriptor)).use { Lyrics.synchronizedId3(it) }
                        }.getOrNull() else null
                        val metadata = AudioTags.parse(info, entry.name, localLyrics(), sylt)
                        val art = AudioDecoder.cover(handle)?.let { runCatching { decodePicture(it) }.getOrNull() }
                        playPcm(handle, metadata, art)
                    } finally { AudioDecoder.close(handle) }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (!released) error = "无法播放此音频，请检查文件是否完整或格式是否受支持"
        } finally { pause() }
    }

    private fun localLyrics(): String? {
        if (entry.document != null || entry.remote || ArchivePaths.isVirtualPath(entry.path)) return null
        val file = File(entry.path)
        val sidecar = listOf("lrc", "LRC").map { File(file.parentFile, file.nameWithoutExtension + "." + it) }
            .firstOrNull { it.isFile && it.length() in 1..524288 } ?: return null
        return runCatching {
            val limit = sidecar.length().coerceIn(0, 524288).toInt()
            val text = ByteArray(limit)
            java.io.DataInputStream(sidecar.inputStream()).use { it.readFully(text) }
            Lyrics.decodeText(text)
        }.getOrNull()
    }

    private suspend fun ready(metadata: AudioTags, art: Bitmap?) = withContext(Dispatchers.Main.immediate) {
        if (!released) { picture = art; tags = metadata; toggle() }
    }

    private suspend fun end() = withContext(Dispatchers.Main.immediate) {
        if (released || requested.get() >= 0) return@withContext
        if (loop) seek(0) else {
            position = tags?.duration?.takeIf { it > 0 } ?: position
            finished = true
            pause()
        }
    }

    private suspend fun playPcm(handle: Long, metadata: AudioTags, art: Bitmap?) {
        val rate = 48000
        val channels = AudioFormat.CHANNEL_OUT_STEREO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val track = AudioTrack.Builder().setAudioAttributes(attrs).setTransferMode(AudioTrack.MODE_STREAM)
            .setAudioFormat(AudioFormat.Builder().setEncoding(format).setSampleRate(rate).setChannelMask(channels).build())
            .setBufferSizeInBytes(maxOf(24576, AudioTrack.getMinBufferSize(rate, channels, format) * 2)).build()
        try {
            check(track.state == AudioTrack.STATE_INITIALIZED)
            val data = ByteBuffer.allocateDirect(32768).apply { limit(0) }
            var base = 0L
            var written = 0L
            var drained = false
            var lastUpdate = 0L
            ready(metadata, art)
            while (currentCoroutineContext().isActive && !released) {
                val jump = requested.getAndSet(-1)
                if (jump >= 0) {
                    track.pause(); track.flush()
                    check(AudioDecoder.seek(handle, jump))
                    base = jump; written = 0; drained = false; data.limit(0)
                }
                if (!playing) {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
                    delay(32); continue
                }
                if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
                val played = track.playbackHeadPosition.toLong() and 0xffffffffL
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - lastUpdate >= 80 && requested.get() < 0) {
                    position = (base + played * 1000 / rate).coerceAtMost(metadata.duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
                    lastUpdate = now
                }
                if (drained) {
                    if (played >= written / 4) {
                        check(written > 0 || base > 0) { "没有可播放的音频帧" }
                        end()
                    } else delay(10)
                    continue
                }
                if (!data.hasRemaining()) {
                    val count = AudioDecoder.read(handle, data)
                    check(count >= 0)
                    if (count == 0) { drained = true; continue }
                    data.clear(); data.limit(count)
                }
                if (released || !playing || requested.get() >= 0) continue
                val count = track.write(data, data.remaining(), AudioTrack.WRITE_NON_BLOCKING)
                check(count >= 0)
                written += count
                if (count == 0) delay(10)
            }
        } finally {
            runCatching { track.pause(); track.flush() }
            track.release()
        }
    }

    /** MIDI 等由系统合成器支持的类型。使用相同的临时会话和控制项。 */
    @Suppress("DEPRECATION")
    private suspend fun playPlatform(fd: ParcelFileDescriptor) {
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(attrs)
            player.setDataSource(fd.fileDescriptor)
            player.prepare()
            val duration = player.duration.coerceAtLeast(0).toLong()
            val info = "@ms\u0000$duration\u0000".toByteArray()
            ready(AudioTags.parse(info, entry.name, localLyrics()), null)
            var started = false
            while (currentCoroutineContext().isActive && !released) {
                val jump = requested.getAndSet(-1)
                if (jump >= 0) player.seekTo(jump.toInt())
                player.isLooping = loop
                if (playing && !started) { player.start(); started = true }
                else if (!playing && started) { player.pause(); started = false }
                else if (started && !player.isPlaying && jump < 0) { started = false; end() }
                if (started && jump < 0) position = player.currentPosition.toLong()
                delay(80)
            }
        } finally { player.release() }
    }
}
