package com.cufiles.audio

import org.junit.Assert.*
import org.junit.Test

class AudioTagsTest {
    private fun quality(codec: String, rate: Int, bits: Int) = AudioTags.parse(
        "@codec\u0000$codec\u0000@hz\u0000$rate\u0000@bits\u0000$bits\u0000".toByteArray(), "Hi-Res.flac"
    ).quality

    @Test fun `lossless streams get exactly one badge based on original rate and bit depth`() {
        assertEquals(AudioQuality.SQ, quality("flac", 44100, 16))
        assertEquals(AudioQuality.SQ, quality("pcm_s16le", 48000, 16))
        assertEquals(AudioQuality.HI_RES, quality("alac", 44100, 24))
        assertEquals(AudioQuality.HI_RES, quality("flac", 48000, 24))
        assertEquals(AudioQuality.HI_RES, quality("flac", 96000, 16))
        assertEquals(AudioQuality.HI_RES, quality("alac", 88200, 24))
        assertEquals(AudioQuality.HI_RES, quality("pcm_s32le", 192000, 32))
    }

    @Test fun `low resolution lossy and unverified streams have no badge regardless of name`() {
        assertNull(quality("flac", 32000, 24))
        assertNull(quality("flac", 96000, 12))
        assertNull(quality("aac", 96000, 24))
        assertNull(quality("mp3", 48000, 16))
        assertNull(quality("wavpack", 96000, 24))
        assertNull(quality("", 192000, 32))
        assertNull(quality("flac", 96000, 0))
        assertNull(AudioTags.parse(byteArrayOf(), "Hi-Res 24bit 192kHz.flac").quality)
    }

    @Test fun `DSD64 uses the original one bit sample rate`() {
        assertEquals(AudioQuality.HI_RES, quality("dsd_lsbf_planar", 352800, 0))
        assertNull(quality("dsd_msbf", 176400, 8))
        val dsd = AudioTags.parse("@codec\u0000dsd_lsbf_planar\u0000@hz\u0000352800\u0000@bits\u00008\u0000".toByteArray(), "track.dsf")
        assertEquals(AudioQuality.HI_RES, dsd.quality)
        assertEquals("DSF · DSD64", dsd.details.toMap()["编码"])
        assertEquals("2822400 Hz", dsd.details.toMap()["采样率"])
        assertEquals("1 bit", dsd.details.toMap()["位深"])
    }

    @Test fun `multi stamp LRC supports offsets fractions translation and reverse seeks`() {
        val l = Lyrics.parse("[offset:+100]\n[00:03.10][00:01.1]A\n[00:03.100]译文\n[00:02.10]B", 8000)
        assertEquals(listOf(1000L, 2000L, 3000L), l.lines.map { it.timeMs })
        assertEquals(-1, l.currentIndex(999))
        assertEquals("A / 译文", l.lines[l.currentIndex(3000)].text)
        assertEquals(1, l.currentIndex(2999))
        assertEquals(0, l.currentIndex(1000))
    }

    @Test fun `embedded tags retain multiline lyrics and timed text beats estimates`() {
        val bytes = "@ms\u00006000\u0000TITLE\u0000海岸 🌙\u0000artist\u0000作者\u0000lyrics-zho\u0000甲\n乙\n丙\u0000".toByteArray()
        val data = AudioTags.parse(bytes, "track.mp3")
        assertEquals("海岸 🌙", data.title)
        assertEquals("作者", data.artist)
        assertTrue(data.lyrics.estimated)
        assertEquals(2, data.lyrics.currentIndex(4500))
        val timed = AudioTags.parse(bytes, "track.mp3", "[00:00.00]1\n[00:01.00]2")
        assertFalse(timed.lyrics.estimated)
        assertEquals(1, timed.lyrics.currentIndex(1100))
    }

    @Test fun `ID3v24 synchronized lyrics are decoded in milliseconds and truncated frames ignored`() {
        val content = byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(2,1,0) + "海".toByteArray() +
            byteArrayOf(0,0,0,3,-24) + "云".toByteArray() + byteArrayOf(0,0,0,7,-48)
        val frame = "SYLT".toByteArray() + byteArrayOf(0,0,0,content.size.toByte(),0,0) + content
        val bytes = "ID3".toByteArray() + byteArrayOf(4,0,0,0,0,0,frame.size.toByte()) + frame
        val l = Lyrics.synchronizedId3(bytes.inputStream())!!
        assertEquals(listOf(LyricLine(1000, "海"), LyricLine(2000, "云")), l.lines)
        assertNull(Lyrics.synchronizedId3(bytes.copyOf(bytes.size - 3).inputStream()))
    }

    @Test fun `time formats support very short clips and long recordings`() {
        assertEquals("0:00", audioTime(-1))
        assertEquals("3:05", audioTime(185900))
        assertEquals("2:01:00", audioTime(7260000))
        assertTrue(AudioTags.parse(byteArrayOf(), "a.flac").lyrics.lines.isEmpty())
    }
}
