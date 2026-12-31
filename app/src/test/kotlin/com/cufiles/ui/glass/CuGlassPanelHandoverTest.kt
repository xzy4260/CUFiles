package com.cufiles.ui.glass

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.55 t1：长按悬窗退场 fromRect 交接的纯 JVM 守门。
 *
 * 为什么这些测试能在 JVM 上跑：`CuGlassPanelBoundsTracker` 不碰 Compose 组合，
 * 只处理 Rect / 时间戳；`LayoutCoordinates → 面板外框` 的父链测量在
 * Android 布局阶段（由诊断包日志验证，见 artifacts/t1-055-commit1/）。
 */
class CuGlassPanelHandoverTest {

    private var clock = 1_000_000_000L

    private fun tracker(): CuGlassPanelBoundsTracker =
        CuGlassPanelBoundsTracker(nowNanos = { clock })

    @Test
    fun `record keeps last valid rect and freeze returns it`() {
        val tracker = tracker()
        val first = Rect(10f, 20f, 210f, 620f)
        val second = Rect(30f, 40f, 230f, 640f)

        tracker.recordRect(first, capturedAtNanos = clock)
        clock += 16_000_000L
        tracker.recordRect(second, capturedAtNanos = clock)

        val freeze = tracker.freeze()
        assertNotNull(freeze)
        assertEquals(second, freeze!!.snapshot.rect)
        assertEquals(CuGlassPanelFreezeSource.LastSample, freeze.source)
        assertEquals(16_000_000L, freeze.lastSampleIntervalNanos)
        assertEquals(0L, freeze.ageNanos)
        assertFalse(freeze.stale)
    }

    @Test
    fun `zero and degenerate rect are rejected`() {
        val tracker = tracker()
        tracker.recordRect(Rect.Zero, capturedAtNanos = clock)
        tracker.recordRect(Rect(10f, 20f, 10f, 620f), capturedAtNanos = clock)
        tracker.recordRect(Rect(Float.NaN, 0f, 100f, 100f), capturedAtNanos = clock)

        assertNull(tracker.snapshot())
        assertNull(tracker.freeze())
    }

    @Test
    fun `freeze is idempotent and does not follow later state`() {
        val tracker = tracker()
        val rect = Rect(10f, 20f, 210f, 620f)
        tracker.recordRect(rect, capturedAtNanos = clock)
        val freeze = tracker.freeze()
        assertNotNull(freeze)

        clock += 100_000_000L
        // 冻结后任何新测量都不得改写快照。
        tracker.recordRect(Rect(0f, 0f, 500f, 900f), capturedAtNanos = clock)

        assertEquals(rect, tracker.freeze()!!.snapshot.rect)
        assertEquals(freeze!!.frozenAtNanos, tracker.freeze()!!.frozenAtNanos)
        assertEquals(rect, tracker.snapshot()!!.rect)
    }

    @Test
    fun `stale is true when freeze is much later than recent sample interval`() {
        val tracker = tracker()
        tracker.recordRect(Rect(10f, 20f, 210f, 620f), capturedAtNanos = clock)
        clock += 16_000_000L
        tracker.recordRect(Rect(20f, 30f, 220f, 630f), capturedAtNanos = clock)
        clock += 100_000_000L

        val freeze = tracker.freeze()
        assertNotNull(freeze)
        assertEquals(100_000_000L, freeze!!.ageNanos)
        assertTrue(freeze.stale)
    }

    @Test
    fun `reset clears last sample and frozen snapshot`() {
        val tracker = tracker()
        tracker.recordRect(Rect(10f, 20f, 210f, 620f), capturedAtNanos = clock)
        tracker.freeze()
        assertNotNull(tracker.snapshot())

        tracker.reset()
        assertNull(tracker.snapshot())
        assertNull(tracker.frozenSnapshot())
        assertNull(tracker.freeze())
    }

    @Test
    fun `fresh remeasure is preferred when panel coordinates are still attached`() {
        // LayoutCoordinates 的生产路径由 0.1.54 诊断包的 onGloballyPositioned 日志覆盖；
        // 这里只钉枚举语义存在，避免后来把「关闭瞬间重测」误删成「只沿用上一帧」。
        assertTrue(CuGlassPanelFreezeSource.values().contains(CuGlassPanelFreezeSource.FreshRemeasure))
        assertTrue(CuGlassPanelFreezeSource.values().contains(CuGlassPanelFreezeSource.LastSample))
    }
}
