package com.cufiles.ui.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerId
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.ui.components.stackFlightPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DragAdditionTest {
    private val host = CrossPaneDragHost()
    private val files = (0..7).map { i ->
        FileEntry("/dir/$i", "$i", "/dir/$i", i == 4, 10L, 0L, false)
    }
    private val primary = PointerId(40)
    private val secondary = PointerId(80)
    private val start = Offset(60f, 50f)
    private val target = Offset(700f, 450f)
    private val size = Size(150f, 60f)

    init {
        for (pane in listOf(Slot.LEFT, Slot.RIGHT)) {
            val x = if (pane == Slot.LEFT) 0f else 500f
            host.registerDropTarget(CrossPaneDragHost.DropTarget(
                pane, FileLocation.LocalPath.of("/dir"), pane.name, Rect(x, 0f, x + 490f, 900f),
            ))
            files.forEachIndexed { i, file ->
                host.upsertRow(CrossPaneDragHost.RowRegistration(
                    pane, file.id, file, Rect(x, i * 100f, x + 490f, i * 100f + 95f),
                ))
            }
        }
    }

    @Test fun `moving row is resolved at touch time and detached rows stop matching`() {
        val hit = host.hitTest(start)!!
        var current: CrossPaneDragHost.RowRegistration? = hit
        var reads = 0
        host.upsertRow(Slot.LEFT, hit.entryId) { reads++; current }
        assertEquals(0, reads)
        assertEquals(hit, host.hitTest(start))
        current = hit.copy(boundsInHost = Rect(5f, 835f, 400f, 890f))
        assertNull(host.hitTest(start))
        assertEquals(current, host.hitTest(Offset(44f, 862f)))
        current = null
        assertNull(host.hitTest(Offset(44f, 862f)))
        assertEquals(files.first(), host.hitTest(Offset(556f, 55f))?.entry)
    }

    private fun begin() {
        host.arm(primary, host.hitTest(start)!!, start, start, size)
        host.move(target, 8f)
    }

    private fun event(p: Offset, down: Boolean, pressed: Boolean, ms: Long, id: PointerId = secondary) =
        host.handleAdditionalPointer(id, p, down, pressed, ms, slop = 10f, tapTimeout = 500L)

    private fun tap(i: Int, x: Float = 150f): Boolean {
        val point = Offset(x, 50f + i * 100f)
        event(point, true, true, 500L)
        return event(point, false, false, 575L)
    }

    @Test fun `same pane taps append once and retain primary folder target on release`() {
        begin()
        assertFalse(tap(0))
        assertFalse(tap(2, 650f))
        assertTrue(tap(2))
        assertFalse(tap(2))
        assertTrue(tap(5))
        val expected = listOf(files[0], files[2], files[5])
        assertEquals(expected.map { it.id }.toSet(), host.temporarySelection(Slot.LEFT))
        assertTrue(host.temporarySelection(Slot.RIGHT).isEmpty())
        val result = host.release() as ReleaseResult.OpenDropChoice
        assertEquals(expected, result.selectionEntries)
        assertEquals(target, result.releasePx)
        assertEquals(files[4], result.folderUnderFinger?.entry)
        assertTrue(host.temporarySelection(Slot.LEFT).isEmpty())
        assertNull(host.selectionDragEntries)
    }

    @Test fun `primary movement long touch blank space and dragged touches are not additions`() {
        begin()
        val point = Offset(170f, 150f)
        event(point, true, true, 0, primary)
        assertFalse(event(point, false, false, 100, primary))
        event(point, true, true, 0)
        assertFalse(event(point, false, false, 600))
        event(point, true, true, 0)
        event(point + Offset(20f, 0f), false, true, 40)
        assertFalse(event(point, false, false, 80))
        assertFalse(tap(8))
        assertNull(host.selectionDragEntries)
        assertTrue((host.release() as ReleaseResult.OpenDropChoice).selectionEntries.isEmpty())
    }

    @Test fun `preselection is immutable and its flight starts at real row coordinates`() {
        val row = host.hitTest(start)!!
        val selected = listOf(files[1], files[3], files[6])
        host.armSelection(primary, row, start, start, size, selected)
        assertFalse(host.showsPreview)
        host.move(target, 8f)
        assertFalse(tap(0))
        val visible = host.previewRows(row, selected)
        assertEquals(listOf(147.5f, 347.5f, 647.5f), visible.map { it.boundsInHost.center.y })
        assertEquals(selected, (host.release() as ReleaseResult.OpenDropChoice).selectionEntries)
    }

    @Test fun `newest five cards preview but all eight transfer and cancellation clears the next drag`() {
        begin()
        for (i in 1..7) assertTrue(tap(i))
        assertEquals(files.takeLast(5), host.previewRows(host.hitTest(start)!!, host.selectionDragEntries!!).map { it.entry })
        assertEquals(files, (host.release() as ReleaseResult.OpenDropChoice).selectionEntries)
        begin()
        assertTrue(tap(1))
        event(Offset(150f, 250f), true, true, 0)
        host.cancel()
        begin()
        assertFalse(event(Offset(150f, 250f), false, false, 60))
        assertNull(host.selectionDragEntries)
    }

    @Test fun `flight starts at the row and lands at the moving fingertip with a lifted midpoint`() {
        val end = Offset(550f, 400f)
        assertEquals(start, stackFlightPosition(start, end, 0f, 25f))
        assertEquals(Offset(305f, 200f), stackFlightPosition(start, end, 0.5f, 25f))
        assertEquals(target, stackFlightPosition(start, target, 1f, 25f))
    }

    @Test fun `offscreen selections use pane edges while visible rows retain their own origins`() {
        val row = host.hitTest(start)!!
        val selected = listOf(files[0], files[2], files[7])
        host.armSelection(primary, row, start, start, size, selected)
        host.removeRow(Slot.LEFT, files[0].id)
        host.removeRow(Slot.LEFT, files[7].id)
        host.move(target, 8f)
        val origins = host.previewRows(row, selected).associate { it.entryId to it.boundsInHost.center.y }
        assertEquals(mapOf(files[0].id to 0f, files[2].id to 247.5f, files[7].id to 900f), origins)
    }

    @Test fun `rejected release keeps only a visual return and a later gesture supersedes it`() {
        begin()
        val last = Offset(240f, 470f)
        host.move(last, 8f)
        assertEquals(ReleaseResult.Rejected, host.release())
        host.cancel() // 手势宿主 finally
        val old = requireNotNull(host.returning)
        assertEquals(last, old.drag.fingerPx)
        assertEquals(files[0], old.drag.source.entry)
        assertFalse(host.isDragging)
        assertFalse(host.showsPreview)
        host.beginGesture()
        assertNull(host.returning)
        begin()
        assertTrue(tap(3))
        host.move(last, 8f)
        host.release()
        host.finishReturn(old.drag.token)
        val next = requireNotNull(host.returning)
        assertEquals(listOf(files[0], files[3]), next.entries)
        host.finishReturn(next.drag.token)
        assertNull(host.returning)
    }

    @Test fun `valid drop and stationary press never start a return`() {
        begin()
        assertTrue(host.release() is ReleaseResult.OpenDropChoice)
        assertNull(host.returning)
        host.arm(primary, host.hitTest(start)!!, start, start, size)
        assertTrue(host.release() is ReleaseResult.OpenFileActions)
        assertNull(host.returning)
    }
}
