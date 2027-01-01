package com.cufiles.ui.media

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.CueGroup
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import java.util.Locale

internal data class SubtitleChoice(val group: Tracks.Group, val index: Int, val title: String, val selected: Boolean)

internal class VideoSession(context: Context, private val media: PreparedMedia) : Player.Listener {
    private val gain = VideoGain()
    val player = ExoPlayer.Builder(context.applicationContext, VideoRenderers(context.applicationContext, gain))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .build()
    private val app = context.applicationContext
    var aspect by mutableFloatStateOf(16f / 9)
    var playing by mutableStateOf(false)
    var waiting by mutableStateOf(true)
    var ended by mutableStateOf(false)
    var seekable by mutableStateOf(false)
    var duration by mutableLongStateOf(0)
    var position by mutableLongStateOf(0)
    var speed by mutableFloatStateOf(1f)
        private set
    var volumePercent by mutableIntStateOf(100)
        private set
    var looping by mutableStateOf(false)
        private set
    var firstFrame by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var subtitle by mutableStateOf("")
    var subtitles by mutableStateOf(emptyList<SubtitleChoice>())
        private set
    var groups by mutableStateOf(emptyList<MediaInfoGroup>())
    var properties by mutableStateOf(MediaProperties())
        private set
    private var closed = false

    fun start() {
        if (closed) return
        // A file manager must not follow network links embedded in a local playlist.
        val item = MediaItem.fromUri(media.contentUri ?: Uri.fromFile(requireNotNull(media.file)))
        val factory = if (media.contentUri == null) FileDataSource.Factory() else DataSource.Factory { ContentDataSource(app) }
        val source = ProgressiveMediaSource.Factory(factory).createMediaSource(item)
        player.addListener(this)
        player.setMediaSource(source)
        player.prepare()
        player.playWhenReady = true
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (closed) return
        playing = player.isPlaying
        waiting = player.playbackState == Player.STATE_BUFFERING
        ended = player.playbackState == Player.STATE_ENDED
        duration = player.duration.coerceAtLeast(0L)
        position = player.currentPosition.coerceAtLeast(0L)
        seekable = player.isCurrentMediaItemSeekable && duration > 0L
        val size = player.videoSize
        if (size.width > 0 && size.height > 0) {
            val ratio = size.width.toFloat() / size.height * size.pixelWidthHeightRatio
            if (ratio.isFinite() && ratio > 0f) aspect = ratio.coerceIn(.05f, 20f)
        }
        if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_TIMELINE_CHANGED) ||
            events.contains(Player.EVENT_MEDIA_METADATA_CHANGED) || events.contains(Player.EVENT_VIDEO_SIZE_CHANGED)) {
            updateTracks(player.currentTracks)
        }
        if (player.playbackState == Player.STATE_READY && !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) {
            error = if (player.currentTracks.containsType(C.TRACK_TYPE_VIDEO)) "设备不支持此视频编码" else "文件中未找到视频轨道"
            player.pause()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        this.error = when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "文件已被移动或删除"
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> "没有读取此视频的权限"
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED -> "无法识别视频容器，文件可能不完整或格式不受支持"
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED -> "设备不支持此视频的编码或分辨率"
            else -> "视频播放失败（${error.errorCode}）"
        }
        waiting = false
    }

    override fun onCues(cueGroup: CueGroup) {
        subtitle = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n").take(1500)
    }

    override fun onRenderedFirstFrame() { firstFrame = true }

    private fun updateTracks(current: Tracks) {
        val choices = mutableListOf<SubtitleChoice>()
        val sections = mutableListOf<MediaInfoGroup>()
        val metadata = mutableListOf<MediaTrack>()
        val counts = mutableMapOf<Int, Int>()
        for (group in current.groups) {
            val type = when (group.type) {
                C.TRACK_TYPE_VIDEO -> "视频"
                C.TRACK_TYPE_AUDIO -> "音频"
                C.TRACK_TYPE_TEXT -> "字幕"
                else -> continue
            }
            for (i in 0 until group.length) {
                if (sections.size >= 64) break
                val f = group.getTrackFormat(i)
                metadata += MediaTrack(when (group.type) {
                    C.TRACK_TYPE_VIDEO -> "video"
                    C.TRACK_TYPE_AUDIO -> "audio"
                    else -> "subtitle"
                }, f.sampleMimeType, f.codecs, f.language, f.frameRate.takeIf { it > 0 },
                    f.bitrate.takeIf { it > 0 }, f.sampleRate.takeIf { it > 0 }, f.channelCount.takeIf { it > 0 })
                val n = (counts[group.type] ?: 0) + 1
                counts[group.type] = n
                val codec = when (f.sampleMimeType) {
                    "audio/mp4a-latm" -> "AAC"
                    "application/x-media3-cues" -> "文本"
                    "video/avc" -> "H.264"
                    "video/hevc" -> "H.265"
                    "video/x-vnd.on2.vp9" -> "VP9"
                    "video/x-vnd.on2.vp8" -> "VP8"
                    else -> f.sampleMimeType?.substringAfter('/')?.removePrefix("x-")?.uppercase(Locale.ROOT)
                }
                val language = f.language?.takeUnless { it == "und" }?.let { Locale.forLanguageTag(it).displayLanguage }.orEmpty()
                val title = listOfNotNull("$type $n", language.takeIf { it.isNotBlank() }, f.label, codec).distinct().joinToString(" · ")
                val supported = group.isTrackSupported(i)
                val selected = group.isTrackSelected(i)
                if (supported && group.type == C.TRACK_TYPE_TEXT) choices += SubtitleChoice(group, i, title, selected)
                val fields = linkedMapOf<String,String>()
                codec?.let { fields["编码"] = it }
                f.sampleMimeType?.let { fields["轨道类型"] = it }
                f.codecs?.let { fields["编码参数"] = it }
                f.containerMimeType?.let { fields["容器"] = it }
                if (f.width > 0 && f.height > 0) fields["分辨率"] = "${f.width} × ${f.height} px"
                if (f.frameRate > 0) fields["帧率"] = "%.3f".format(Locale.ROOT, f.frameRate).trimEnd('0').trimEnd('.') + " fps"
                if (f.rotationDegrees > 0) fields["旋转"] = "${f.rotationDegrees}°"
                if (f.bitrate > 0) fields["比特率"] = "${f.bitrate / 1000} kbps"
                if (f.sampleRate > 0) fields["采样率"] = "${f.sampleRate} Hz"
                if (f.channelCount > 0) fields["声道数"] = f.channelCount.toString()
                if (language.isNotBlank()) fields["语言"] = language
                f.label?.let { fields["名称"] = it.take(200) }
                f.colorInfo?.let { color ->
                    when (color.colorSpace) {
                        C.COLOR_SPACE_BT601 -> "BT.601"
                        C.COLOR_SPACE_BT709 -> "BT.709"
                        C.COLOR_SPACE_BT2020 -> "BT.2020"
                        else -> null
                    }?.let { fields["色彩空间"] = it }
                    when (color.colorTransfer) {
                        C.COLOR_TRANSFER_ST2084 -> "HDR · PQ"
                        C.COLOR_TRANSFER_HLG -> "HDR · HLG"
                        C.COLOR_TRANSFER_SDR -> "SDR"
                        C.COLOR_TRANSFER_SRGB -> "sRGB"
                        else -> null
                    }?.let { fields["传递函数"] = it }
                    if (color.lumaBitdepth > 0) fields["位深"] = "${color.lumaBitdepth} bit"
                }
                fields["状态"] = when { selected -> "正在使用"; supported -> "可用"; else -> "设备不支持" }
                sections += MediaInfoGroup("$type $n", fields)
            }
        }
        subtitles = choices
        groups = sections
        properties = MediaProperties(player.videoSize.width.takeIf { it > 0 }, player.videoSize.height.takeIf { it > 0 },
            duration.takeIf { it > 0 }, tracks = metadata.toList())
    }

    fun selectSubtitle(choice: SubtitleChoice?) {
        if (closed) return
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, choice == null)
        if (choice != null) builder.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, choice.index))
        player.trackSelectionParameters = builder.build()
        subtitle = ""
    }
    fun toggle() {
        if (closed || error != null) return
        if (ended) player.seekTo(0)
        if (player.playWhenReady && !ended) player.pause() else player.play()
    }
    fun pause() { if (!closed) player.pause() }
    fun seek(target: Long) {
        if (!closed && seekable) {
            position = target.coerceIn(0, duration)
            player.seekTo(position)
        }
    }
    fun setLevel(percent: Int) {
        if (closed) return
        volumePercent = percent.coerceIn(0, 200)
        // Media3 clamps player.volume to 1. Boost the decoded samples above that limit.
        gain.setBoost(volumePercent)
        player.volume = volumePercent.coerceAtMost(100) / 100f
    }
    fun speed(value: Float) {
        if (closed || !value.isFinite()) return
        player.setPlaybackSpeed(value.coerceIn(.25f, 8f))
        speed = player.playbackParameters.speed
    }
    fun toggleLoop() {
        if (closed) return
        looping = !looping
        player.repeatMode = if (looping) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        if (looping && ended) { player.seekTo(0); player.play() }
    }
    fun close() {
        if (closed) return
        closed = true
        player.removeListener(this)
        player.release()
    }
}
