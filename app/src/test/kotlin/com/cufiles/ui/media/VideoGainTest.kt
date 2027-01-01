package com.cufiles.ui.media

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class VideoGainTest {
    private fun processor() = VideoGain().apply {
        configure(AudioProcessor.AudioFormat(48000, 2, C.ENCODING_PCM_16BIT))
        flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    private fun VideoGain.process(vararg samples: Int): List<Int> {
        val buffer = ByteBuffer.allocateDirect(samples.size * 2).order(ByteOrder.nativeOrder())
        samples.forEach { buffer.putShort(it.toShort()) }
        buffer.flip()
        queueInput(buffer)
        assertFalse(buffer.hasRemaining())
        val result = output
        return List(samples.size) { result.short.toInt() }
    }

    @Test fun `boost doubles quiet PCM without wrapping peaks or affecting another session`() {
        val plain = processor()
        val boosted = processor()
        plain.queueInput(AudioProcessor.EMPTY_BUFFER)
        assertFalse(plain.output.hasRemaining())
        boosted.setBoost(200)
        boosted.flush(AudioProcessor.StreamMetadata.DEFAULT)
        val samples = intArrayOf(-32768, 32767, -7431, 8432, 0, 1)
        val out = boosted.process(*samples)
        assertEquals(samples.toList(), plain.process(*samples))
        assertEquals(listOf(-14862, 16864, 0, 2), out.drop(2))
        assertTrue(out[0] in -32768..-28000 && out[1] in 28000..32767)
    }

    @Test fun `gain transitions keep stereo balanced and return to bit exact unity`() {
        val gain = processor()
        gain.setBoost(150)
        val block = gain.process(*IntArray(1024) { 6000 })
        assertTrue(block.chunked(2).all { it[0] == it[1] })
        assertTrue(block.first() in 6000..6100)
        assertEquals(9000, block.last())
        gain.setBoost(100)
        assertEquals(6000, gain.process(*IntArray(1024) { 6000 }).last())
    }
}
