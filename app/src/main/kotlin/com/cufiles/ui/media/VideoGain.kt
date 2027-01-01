package com.cufiles.ui.media

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** The processor belongs to one player. Leave normal volume bit-exact and soften boosted peaks. */
internal class VideoGain : BaseAudioProcessor() {
    @Volatile private var target = 1f
    private var gain = 1f
    private var previousTarget = 1f
    private var rampFrames = 0

    fun setBoost(percent: Int) { target = percent.coerceIn(100, 200) / 100f }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        gain = target
        previousTarget = gain
        rampFrames = 0
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // Media3 also offers the shared EMPTY_BUFFER when draining earlier processors.
        if (!inputBuffer.hasRemaining()) return
        val end = target
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (end != previousTarget) {
            previousTarget = end
            rampFrames = (inputAudioFormat.sampleRate / 125).coerceAtLeast(1)
        }
        if (gain == 1f && end == 1f) {
            output.put(inputBuffer).flip()
            return
        }
        val channels = inputAudioFormat.channelCount
        while (inputBuffer.remaining() >= channels * 2) {
            if (rampFrames > 0) {
                gain += (end - gain) / rampFrames
                rampFrames--
            }
            repeat(channels) { output.putShort(amplify(inputBuffer.short, gain)) }
        }
        output.flip()
    }

    private fun amplify(sample: Short, factor: Float): Short {
        if (factor == 1f) return sample
        val value = sample * factor
        val magnitude = abs(value)
        // Smooth knee above 85%. At unity it recedes to full scale, so no jump at 100%.
        val headroom = 4915f * (factor - 1f)
        val threshold = 32767f - headroom
        if (magnitude <= threshold) return value.roundToInt().toShort()
        val excess = magnitude - threshold
        val limited = threshold + headroom * excess / (headroom + excess)
        return (if (value < 0) -limited else limited).roundToInt().toShort()
    }
}

/** Bitstream passthrough and hardware offload skip both PCM gain and software speed control. */
internal class VideoRenderers(context: Context, private val boost: VideoGain) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                                enableAudioOutputPlaybackParameters: Boolean): AudioSink {
        val sink = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(false)
            .setAudioProcessors(arrayOf(boost))
            .build()
        return object : ForwardingAudioSink(sink) {
            override fun supportsFormat(format: Format): Boolean =
                format.sampleMimeType == MimeTypes.AUDIO_RAW && super.supportsFormat(format)

            override fun getFormatSupport(format: Format): Int =
                if (format.sampleMimeType == MimeTypes.AUDIO_RAW) super.getFormatSupport(format)
                else AudioSink.SINK_FORMAT_UNSUPPORTED

            override fun getFormatOffloadSupport(format: Format) = AudioOffloadSupport.DEFAULT_UNSUPPORTED
        }
    }
}
