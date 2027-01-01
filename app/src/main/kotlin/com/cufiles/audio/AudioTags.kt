package com.cufiles.audio

import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale

internal data class LyricLine(val timeMs: Long, val text: String)

internal data class Lyrics(val lines: List<LyricLine>, val estimated: Boolean = false) {
    fun currentIndex(ms: Long): Int {
        val index = lines.binarySearchBy(ms) { it.timeMs }
        return if (index >= 0) index else -index - 2
    }

    companion object {
        private val stamp = Regex("""\[(\d{1,4}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
        private val shift = Regex("""\[offset\s*:\s*([+-]?\d+)]""", RegexOption.IGNORE_CASE)
        private val annotation = Regex("""^\[[a-zA-Z]+:.*]$""")
        private val wordTime = Regex("""<\d{1,4}:\d{1,2}(?:[.:]\d{1,3})?>""")

        /** LRC 可以有多个时间戳，正 offset 表示提前显示。同一时刻的译文合并为一行。 */
        fun parse(text: String, duration: Long): Lyrics {
            val offset = shift.find(text)?.groupValues?.get(1)?.toLongOrNull()?.coerceIn(-3600000, 3600000) ?: 0L
            val timed = ArrayList<LyricLine>()
            val plain = ArrayList<String>()
            for (raw in text.removePrefix("\uFEFF").lineSequence().take(12000)) {
                val line = raw.trim().take(4096)
                if (line.isEmpty() || annotation.matches(line)) continue
                val marks = stamp.findAll(line).take(64).toList()
                if (marks.isEmpty()) { plain += line; continue }
                val words = wordTime.replace(stamp.replace(line, ""), "").trim()
                if (words.isEmpty()) continue
                for (mark in marks) {
                    val (minutes, seconds, fraction) = mark.destructured
                    if (seconds.toInt() > 59) continue
                    val time = (minutes.toLong() * 60 + seconds.toInt()) * 1000 + fraction.padEnd(3, '0').toInt()
                    timed += LyricLine((time - offset).coerceAtLeast(0), words)
                }
                if (timed.size >= 12000) break
            }
            if (timed.isNotEmpty()) return Lyrics(timed.groupBy { it.timeMs }.toSortedMap().map { (time, items) ->
                LyricLine(time, items.map { it.text }.distinct().take(3).joinToString(" / "))
            })
            val estimatedDuration = if (duration > 0) duration else plain.size * 4000L
            return Lyrics(plain.mapIndexed { i, s -> LyricLine(estimatedDuration * i / plain.size, s) }, true)
        }

        fun decodeText(bytes: ByteArray): String {
            if (bytes.size >= 2 && (bytes[0] == (-1).toByte() && bytes[1] == (-2).toByte() ||
                    bytes[0] == (-2).toByte() && bytes[1] == (-1).toByte())) return String(bytes, Charsets.UTF_16)
            val utf8 = String(bytes, Charsets.UTF_8)
            return if ('\uFFFD' !in utf8) utf8 else runCatching { String(bytes, Charset.forName("GB18030")) }.getOrDefault(utf8)
        }

        /** ID3v2.3 / v2.4 SYLT 使用毫秒时间基时优先使用原来的时间。 */
        fun synchronizedId3(input: InputStream): Lyrics? {
            fun bytes(n: Int): ByteArray? {
                val b = ByteArray(n)
                var at = 0
                while (at < n) {
                    val count = input.read(b, at, n - at)
                    if (count <= 0) return null
                    at += count
                }
                return b
            }
            fun int(b: ByteArray, at: Int, safe: Boolean): Long {
                var n = 0L
                repeat(4) { n = (n shl if (safe) 7 else 8) or (b[at + it].toLong() and if (safe) 127 else 255) }
                return n
            }
            val id3 = bytes(10) ?: return null
            if (String(id3, 0, 3, Charsets.US_ASCII) != "ID3" || id3[3].toInt() !in 3..4 || id3[5].toInt() and 0xc0 != 0) return null
            var remaining = int(id3, 6, true).coerceAtMost(16L * 1024 * 1024)
            while (remaining >= 10) {
                val h = bytes(10) ?: return null
                val n = int(h, 4, id3[3].toInt() == 4)
                if (n !in 1..remaining - 10) return null
                remaining -= n + 10
                if (String(h, 0, 4, Charsets.US_ASCII) != "SYLT" || n !in 7..524288 || h[9].toInt() != 0) {
                    var left = n
                    while (left > 0) { val skipped = input.skip(left); if (skipped <= 0) return null; left -= skipped }
                    continue
                }
                val data = bytes(n.toInt()) ?: return null
                if (data[4].toInt() != 2) continue
                val encoding = when (data[0].toInt()) {
                    0 -> Charsets.ISO_8859_1
                    1 -> Charsets.UTF_16
                    2 -> Charsets.UTF_16BE
                    3 -> Charsets.UTF_8
                    else -> continue
                }
                val width = if (data[0].toInt() in 1..2) 2 else 1
                var pos = 6
                fun string(): String {
                    val start = pos
                    while (pos + width <= data.size) {
                        if (data[pos].toInt() == 0 && data[pos + width - 1].toInt() == 0) break
                        pos += width
                    }
                    return String(data, start, pos - start, encoding).trim().also { pos += width }
                }
                string() // 描述字段
                val lines = ArrayList<LyricLine>()
                while (pos < data.size && lines.size < 12000) {
                    val words = string()
                    if (pos + 4 > data.size) break
                    if (words.isNotEmpty()) lines += LyricLine(int(data, pos, false), words)
                    pos += 4
                }
                if (lines.isNotEmpty()) return Lyrics(lines.sortedBy { it.timeMs })
            }
            return null
        }
    }
}

internal enum class AudioQuality { SQ, HI_RES }

internal data class AudioTags(
    val title: String, val artist: String?, val album: String?, val duration: Long,
    val details: List<Pair<String, String>>, val lyrics: Lyrics,
    val quality: AudioQuality?,
) {
    companion object {
        private val lossless = setOf("flac", "alac", "ape", "tak", "tta", "wmalossless", "mlp", "truehd")

        // JEITA's PCM examples include 44.1/24 and 96/16. A high rate alone cannot qualify a lossy codec.
        private fun quality(codec: String?, rate: Long, bits: Long, dsd: Boolean): AudioQuality? {
            if (dsd) return AudioQuality.HI_RES.takeIf { rate >= 2_822_400 }
            if (codec == null || rate < 44_100 || bits < 16) return null
            val linearPcm = codec.startsWith("pcm_s") || codec.startsWith("pcm_u") ||
                codec.startsWith("pcm_f") || codec == "pcm_bluray" || codec == "pcm_dvd"
            // WavPack also has a lossy hybrid mode. Its codec name alone is inconclusive.
            if (!linearPcm && codec !in lossless) return null
            return if (rate > 48_000 || bits > 16) AudioQuality.HI_RES else AudioQuality.SQ
        }

        fun parse(data: ByteArray, name: String, sidecar: String? = null, synced: Lyrics? = null): AudioTags {
            val tags = String(data, Charsets.UTF_8).split('\u0000').chunked(2).filter { it.size == 2 && it[1].isNotBlank() }
                .associate { it[0].lowercase(Locale.ROOT) to it[1].trim() }
            fun number(key: String) = tags[key]?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
            val duration = number("@ms").coerceAtMost(Int.MAX_VALUE.toLong())
            val source = tags["@codec"]?.lowercase(Locale.ROOT)
            val dsd = source?.startsWith("dsd_") == true || source == "dst"
            // FFmpeg's DSF and DSDIFF demuxers report the rate of packed bytes per channel.
            val rate = number("@hz") * if (dsd) 8 else 1
            val bits = if (dsd) 1L else number("@bits")
            val embedded = tags.filterKeys { it.startsWith("lyrics") || it in setOf("unsyncedlyrics", "syncedlyrics", "lrc", "lyric", "unsynced lyrics") }
                .values.map { Lyrics.parse(it, duration) }
            val other = sidecar?.let { Lyrics.parse(it, duration) }
            val lyrics = synced ?: embedded.firstOrNull { !it.estimated } ?: other?.takeIf { !it.estimated }
                ?: embedded.firstOrNull { it.lines.isNotEmpty() } ?: other ?: Lyrics(emptyList())
            val details = buildList {
                val format = name.substringAfterLast('.', "").uppercase(Locale.ROOT)
                val codec = when {
                    !dsd -> source?.uppercase(Locale.ROOT)?.removePrefix("PCM_")?.replace('_', ' ')
                    rate > 0 && rate % 44_100L == 0L -> "DSD${rate / 44_100L}"
                    else -> "DSD"
                }
                add("编码" to listOfNotNull(format.takeIf { it.isNotBlank() }, codec).distinct().joinToString(" · "))
                if (rate > 0) add("采样率" to "$rate Hz")
                number("@bps").takeIf { it > 0 }?.let { add("比特率" to "${(it + 500) / 1000} kbps") }
                number("@channels").takeIf { it > 0 }?.let { add("声道" to when (it) { 1L -> "单声道"; 2L -> "立体声"; else -> "$it 声道" }) }
                if (bits > 0) add("位深" to "$bits bit")
                for ((key, label) in listOf("date" to "日期", "genre" to "流派", "track" to "曲目", "disc" to "碟号",
                    "album_artist" to "专辑艺术家", "composer" to "作曲", "lyricist" to "作词", "copyright" to "版权", "comment" to "备注")) {
                    tags[key]?.let { add(label to it.take(512)) }
                }
            }
            return AudioTags(tags["title"]?.take(256) ?: name, (tags["artist"] ?: tags["album_artist"])?.take(256),
                tags["album"]?.take(256), duration, details, lyrics,
                quality(source, rate, bits, dsd))
        }
    }
}

internal fun audioTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds < 3600) String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
}
