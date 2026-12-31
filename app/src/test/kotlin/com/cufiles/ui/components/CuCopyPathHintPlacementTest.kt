package com.cufiles.ui.components

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 0.1.70 长按顶栏笔图标复制路径的专属小提示：
 * 左下 L 区域进一步收紧为紧贴笔图标的两条窄带（提示边缘离图标只有 2..4dp），
 * 且仍是 L 形范围内的连续二维随机（不是固定点二选一）。
 */
class CuCopyPathHintPlacementTest {

    private val window = IntSize(1080, 2400)
    private val popup = IntSize(240, 63)
    private val anchor = Rect(860f, 170f, 965f, 275f)
    private val gap = 5.25f      // 2dp @ 420dpi
    private val nearGap = 5.25f  // 2dp @ 420dpi
    private val margin = 15.75f  // 6dp

    private fun place(
        a: Float,
        b: Float,
        c: Float,
        anchorRect: Rect = anchor,
    ): IntOffset = cuCopyPathHintPosition(
        anchor = anchorRect,
        popupSize = popup,
        windowSize = window,
        randomA = a,
        randomB = b,
        randomC = c,
        gapPx = gap,
        nearGapPx = nearGap,
        marginPx = margin,
    )

    @Test
    fun `every random point stays in the tight left-bottom L and stays very close to the pen`() {
        var leftArm = 0
        var bottomArm = 0
        val xsLeft = mutableSetOf<Int>()
        val ysLeft = mutableSetOf<Int>()
        val xsBottom = mutableSetOf<Int>()
        val ysBottom = mutableSetOf<Int>()
        val rnd = Random(42)
        repeat(600) {
            val pos = place(rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat())
            val right = pos.x + popup.width
            val bottom = pos.y + popup.height

            assertTrue("左/上越界: $pos", pos.x >= margin - 0.5f && pos.y >= margin - 0.5f)
            assertTrue("右/下越界: $pos", right <= window.width - margin + 0.5f && bottom <= window.height - margin + 0.5f)
            assertTrue("不得越过图标右沿: $pos", right <= anchor.right + 0.5f)
            assertTrue("不得高于图标上沿: $pos", pos.y >= anchor.top - 0.5f)

            val strictlyLeft = right <= anchor.left - gap + 0.5f
            val strictlyBelow = pos.y >= anchor.bottom + gap - 0.5f
            assertTrue("提示不在左/下 L 内: $pos", strictlyLeft || strictlyBelow)

            if (strictlyLeft) {
                leftArm++
                xsLeft += pos.x
                ysLeft += pos.y
                // 左臂：提示右沿到图标左沿的缝隙只能是 gap..gap+nearGap（2..4dp）。
                val edgeGap = anchor.left - right
                assertTrue(
                    "左臂必须离图标极近（缝隙应在 $gap..${gap + nearGap}px，实际 $edgeGap）: $pos",
                    edgeGap >= gap - 0.5f && edgeGap <= gap + nearGap + 0.5f,
                )
            } else {
                bottomArm++
                xsBottom += pos.x
                ysBottom += pos.y
                // 下臂：提示上沿到图标下沿的缝隙只能是 gap..gap+nearGap（2..4dp）。
                val edgeGap = pos.y - anchor.bottom
                assertTrue(
                    "下臂必须离图标极近（缝隙应在 $gap..${gap + nearGap}px，实际 $edgeGap）: $pos",
                    edgeGap >= gap - 0.5f && edgeGap <= gap + nearGap + 0.5f,
                )
            }
        }
        assertTrue("左臂必须被随机覆盖", leftArm > 100)
        assertTrue("下臂必须被随机覆盖", bottomArm > 100)
        assertTrue("左臂必须是二维连续随机（不能是固定点）", xsLeft.size > 3 && ysLeft.size > 10)
        assertTrue("下臂必须是二维连续随机（不能是固定点）", xsBottom.size > 10 && ysBottom.size > 3)
    }

    @Test
    fun `sampling is area weighted across the tight L rather than two fixed positions`() {
        val rnd = Random(1234)
        val samples = 4000
        var leftCount = 0
        repeat(samples) {
            val pos = place(rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat())
            if (pos.x + popup.width <= anchor.left - gap + 0.5f) leftCount++
        }
        // 两臂面积：左臂 nearGap ×（图标高 + gap + nearGap）；下臂（图标宽 + gap）× nearGap。
        val leftArea = nearGap * (anchor.height + gap + nearGap)
        val bottomArea = (anchor.width + gap) * nearGap
        val expectedLeft = leftArea / (leftArea + bottomArea)
        val observed = leftCount.toFloat() / samples
        assertTrue(
            "左臂占比 $observed 应接近面积比 $expectedLeft（不是固定两点/均等二选一）",
            kotlin.math.abs(observed - expectedLeft) < 0.04f,
        )
        val distinct = mutableSetOf<IntOffset>()
        repeat(200) { distinct += place(rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat()) }
        assertTrue("连续随机应产生大量不同落点（不是只有两个固定位置）：${distinct.size}", distinct.size > 80)
    }

    @Test
    fun `state generates fresh random values per trigger and extreme anchors stay inside window`() {
        val state = CuCopyPathHintState()
        val random = Random(7)
        repeat(24) {
            state.show(anchor, random)
            val hint = state.current!!
            assertTrue(hint.randomA in 0f..1f)
            assertTrue(hint.randomB in 0f..1f)
            assertTrue(hint.randomC in 0f..1f)
            assertEquals(anchor, hint.anchor)
            state.dismiss(hint.id)
        }

        state.show(anchor, Random(1))
        val first = state.current!!
        state.dismiss(first.id + 99)
        assertEquals("过期 dismiss 不能清掉新提示", first.id, state.current?.id)
        state.dismiss(first.id)
        assertNull(state.current)

        listOf(
            Rect(0f, 0f, 20f, 20f),
            Rect(1000f, 2300f, 1080f, 2380f),
        ).forEach { a ->
            repeat(30) {
                val pos = place(random.nextFloat(), random.nextFloat(), random.nextFloat(), anchorRect = a)
                assertTrue("越界: $a -> $pos", pos.x >= margin - 0.5f && pos.y >= margin - 0.5f)
                assertTrue(
                    "越界: $a -> $pos",
                    pos.x + popup.width <= window.width - margin + 0.5f &&
                        pos.y + popup.height <= window.height - margin + 0.5f,
                )
            }
        }
    }
}
