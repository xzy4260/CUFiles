package com.cufiles.ui.editor

import androidx.compose.ui.geometry.Offset
import com.cufiles.data.defaultLightRendering
import org.junit.Assert.*
import org.junit.Test

class CaretAndRenderingTest {
    @Test fun `repeat deletion retargets without losing the in-flight velocity`() {
        val path = CaretMotion(Offset(500f, 12f))
        path.aim(Offset(480f, 12f), 40f)
        path.advance(14f)
        val first = path.position
        path.aim(Offset(460f, 12f), 40f)
        assertEquals(first, path.position)
        val restarted = CaretMotion(first)
        restarted.aim(Offset(460f, 12f), 40f)
        restarted.advance(4f)
        path.advance(4f)
        assertTrue(path.position.x < restarted.position.x)
        repeat(18) { i ->
            val x = 440f - i * 20f
            path.aim(Offset(x, 12f), 40f)
            repeat(3) {
                val before = path.position
                path.advance(8f)
                assertTrue(path.position.x in x..before.x)
                assertEquals(12f, path.position.y, .001f)
            }
        }
        path.advance(240f)
        assertEquals(Offset(100f, 12f), path.position)
        assertFalse(path.moving)
    }

    @Test fun `cross line reversal stays inside the new path and zero scale finishes immediately`() {
        val path = CaretMotion(Offset(120f, 12f))
        path.aim(Offset(20f, 36f), 24f)
        path.advance(28f)
        val intermediate = path.position
        val target = Offset(145f, 12f)
        path.aim(target, 24f)
        path.advance(9f)
        assertTrue(path.position.x > intermediate.x && path.position.x < target.x)
        assertTrue(path.position.y < intermediate.y && path.position.y > target.y)
        path.advance(0f, 0f)
        assertEquals(target, path.position)
        assertFalse(path.moving)
    }

    @Test fun `equal elapsed motion survives different refresh rates and frame gaps`() {
        fun travel(interval: Float, frames: Int): Offset {
            val path = CaretMotion(Offset(12f, 40f))
            path.aim(Offset(325f, 82f), 42f)
            repeat(frames) { path.advance(interval) }
            return path.position
        }
        val expected = travel(50f, 1)
        for (count in listOf(3, 6, 9)) {
            val result = travel(50f / count, count)
            assertEquals(expected.x, result.x, .002f)
            assertEquals(expected.y, result.y, .002f)
        }
    }

    @Test fun `same line typing responds faster than carriage return`() {
        val start = Offset(180f, 20f)
        val single = caretDuration(start, Offset(192f, 20f), 22f)
        val newline = caretDuration(start, Offset(0f, 42f), 22f)
        assertTrue(single in 70..120)
        assertTrue(newline in single + 1..220)
    }

    @Test fun `direction changes retain cross line motion in both directions`() {
        val from = Offset(350f, 70f)
        val to = Offset(0f, 102f)
        assertEquals(caretDuration(from, to, 32f), caretDuration(to, from, 32f))
        assertTrue(caretDuration(from, to, 32f) > 100)
        assertTrue(caretDuration(from, from.copy(y = 102f), 32f) > 100)
    }

    @Test fun `distance is relative to line height on different density screens`() {
        val a = Offset(0f, 2f)
        val b = Offset(33f, 24f)
        assertEquals(caretDuration(a, b, 22f), caretDuration(a * 3f, b * 3f, 66f))
    }

    @Test fun `long jumps have a bounded duration without skipping motion`() {
        assertTrue(caretDuration(Offset.Zero, Offset(0f, 700_000f), 18f) in 120..220)
        assertTrue(caretDuration(Offset.Zero, Offset(1f, 0f), 0f) in 1..220)
    }

    @Test fun `window selection maps between global and local offsets including boundaries`() {
        val mapping = WindowMapping(50, 100)
        assertEquals(0, mapping.originalToTransformed(45))
        assertEquals(50, mapping.originalToTransformed(205))
        for (i in 50..100) assertEquals(i, mapping.transformedToOriginal(mapping.originalToTransformed(i)))
        val offsets = logicalLineOffsets("ab\n\n😀\n")
        assertEquals(1, lineIndex(offsets, 3))
        assertEquals(2, lineIndex(offsets, 5))
        assertEquals(3, lineIndex(offsets, 7))
    }

    @Test fun `wrapped blocks update scroll extents and can be measured again`() {
        val heights = ParagraphHeights(WindowLines * 3 + 1, 20)
        assertEquals(WindowLines * 60 + 20, heights.top(heights.blocks))
        heights.measure(1, WindowLines * 40)
        assertEquals(WindowLines * 60, heights.top(2))
        assertEquals(1, heights.at(WindowLines * 60 - 1))
        assertEquals(2, heights.at(WindowLines * 60))
        heights.measure(1, WindowLines * 20)
        assertEquals(WindowLines * 60 + 20, heights.top(heights.blocks))
        assertEquals(3, heights.at(500_000))
    }

    @Test fun `Galaxy A60 matches both model and custom ROM identifiers`() {
        assertTrue(defaultLightRendering("SM-A6060", "", null))
        assertTrue(defaultLightRendering("SM-A606Y", "", null))
        assertTrue(defaultLightRendering("Android", "a60q", ""))
        assertTrue(defaultLightRendering(null, null, "lineage_a60q"))
    }

    @Test fun `unrelated devices retain full graphics`() {
        assertFalse(defaultLightRendering("Redmi K40", "alioth", "alioth_global"))
        assertFalse(defaultLightRendering("SM-A605F", "a6plte", "a6pltexx"))
        assertFalse(defaultLightRendering("SM-A60601", "testa60q", ""))
        assertFalse(defaultLightRendering(null, null, null))
    }
}
