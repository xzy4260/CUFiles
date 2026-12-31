package com.cufiles.ui.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.cufiles.core.Capability
import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileOperationsLauncher
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.PaneSideRef
import com.cufiles.data.SortOrder
import com.cufiles.ui.components.SelectionDragPreviewTokens
import com.cufiles.ui.components.selectionStackPosition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** 0.1.83：右滑多选规则、连续右滑、分组边框、底栏/信息栏与多选拖动接线。 */
class SelectionFeatureTest {

    private fun entry(name: String, dir: Boolean = false) = FileEntry(
        id = "/storage/emulated/0/$name",
        name = name,
        path = "/storage/emulated/0/$name",
        isDirectory = dir,
        size = if (dir) -1L else 10L,
        lastModified = 0L,
        hidden = false,
    )

    private fun paneWith(vararg entries: FileEntry): PaneUiState {
        val pane = PaneUiState()
        pane.setResult(FileLocation.LocalPath.of("/storage/emulated/0"), entries.toList())
        return pane
    }

    // ---------------------------------------------------------------- 纯规则

    @Test
    fun `one icon activates immediately and retreat can be repeated before lifting`() {
        val folder = entry("docs", dir = true)
        val pane = paneWith(folder)
        var crossings = 0
        val swipe = RightSwipeSelection(45) {
            crossings++
            pane.applyRightSwipeSelection(folder)
        }
        swipe.move(44)
        assertFalse(pane.hasSelection)
        swipe.move(45)
        assertTrue(pane.isSelected(folder))
        swipe.move(260)
        swipe.move(46)
        assertEquals(1, crossings)
        swipe.move(44)
        assertFalse(pane.hasSelection)
        assertEquals(null, pane.swipeAnchorId)
        swipe.move(45)
        assertEquals(2, crossings)
        assertTrue(pane.hasSelection)
        swipe.cancel()
        assertFalse(pane.hasSelection)
    }

    @Test
    fun `retreat restores the prior anchor and preserves existing selections inside and outside a range`() {
        val rows = (0..6).map { entry("$it.txt") }
        val pane = paneWith(*rows.toTypedArray())
        pane.toggleSelection(rows[0].id)
        pane.toggleSelection(rows[3].id)
        pane.applyRightSwipeSelection(rows[5])
        val before = pane.selectedIds
        val swipe = RightSwipeSelection(17) { pane.applyRightSwipeSelection(rows[1]) }
        swipe.move(19)
        assertEquals(rows.take(6), pane.selectedEntries())
        swipe.move(0)
        assertEquals(before, pane.selectedIds)
        assertEquals(rows[5].id, pane.swipeAnchorId)
        pane.applyRightSwipeSelection(rows.last())
        assertEquals(before + rows.last().id, pane.selectedIds)
    }

    @Test
    fun `late cancellation cannot restore stale selection after a different action or navigation`() {
        val a = entry("a")
        val b = entry("b")
        val pane = paneWith(a, b)
        pane.applyRightSwipeSelection(a)
        val swipe = RightSwipeSelection(17) { pane.applyRightSwipeSelection(b) }
        swipe.move(36)
        pane.toggleSelection(a.id)
        swipe.cancel()
        assertEquals(setOf(b.id), pane.selectedIds)
        assertEquals(null, pane.swipeAnchorId)
        swipe.move(30)
        pane.setResult(FileLocation.LocalPath.of("/other"), emptyList())
        swipe.cancel()
        assertFalse(pane.hasSelection)
        assertEquals(null, pane.swipeAnchorId)
    }

    @Test
    fun `consecutive right swipes select the continuous range and any click resets the anchor`() {
        val entries = listOf(entry("a.txt"), entry("b.txt"), entry("c.txt"), entry("d.txt"), entry("e.txt"))
        val pane = paneWith(*entries.toTypedArray())

        // 第一次右滑：只选中自己。
        pane.applyRightSwipeSelection(entries[0])
        assertEquals(setOf(entries[0].id), pane.selectedIds)

        // 紧接着第二次右滑：两项之间全部选中。
        pane.applyRightSwipeSelection(entries[3])
        assertEquals(entries.take(4).map { it.id }.toSet(), pane.selectedIds)

        // 点击属于非右滑操作：打断连续右滑锚点。之后右滑只选中该项。
        pane.toggleSelection(entries[1].id) // 取消 b，同时 reset anchor
        pane.applyRightSwipeSelection(entries[4])
        assertEquals(
            "点击后锚点失效：再次右滑不会把 c/d 重新带进来",
            setOf(entries[0].id, entries[2].id, entries[3].id, entries[4].id),
            pane.selectedIds,
        )

        // 从选中的 e 再右滑 c：连续两项，c..e 全选（b 仍未被选中）。
        pane.applyRightSwipeSelection(entries[2])
        assertEquals(
            setOf(entries[0].id, entries[2].id, entries[3].id, entries[4].id),
            pane.selectedIds,
        )
    }

    @Test
    fun `contiguous selected rows share one border group`() {
        val e = listOf(entry("a"), entry("b"), entry("c"), entry("d"), entry("e"))
        val selected = setOf(e[0].id, e[1].id, e[3].id)
        assertEquals(listOf(OutlineBand(1f, 3f), OutlineBand(4f, 5f)), outlineBands(e, selected))

        val all = e.map { it.id }.toSet()
        assertEquals(listOf(OutlineBand(1f, 6f)), outlineBands(e, all))
        assertTrue(outlineBands(e, emptySet()).isEmpty())
    }

    @Test fun `swiping beyond the icon stops the row but retreat responds without consuming overshoot`() {
        val folder = entry("folder", true)
        val pane = paneWith(folder)
        val swipe = RightSwipeSelection(45) { pane.applyRightSwipeSelection(folder) }
        var x = 0f
        for (delta in listOf(25f, 20f, 300f, 150f)) {
            x = swipe.displacement(x, delta)
            swipe.move(x.toInt())
            assertTrue(x <= 45f)
        }
        assertTrue(pane.hasSelection)
        x = swipe.displacement(x, -8f)
        assertEquals(37f, x, 0f)
        swipe.move(x.toInt())
        assertFalse(pane.hasSelection)
        assertEquals(0f, swipe.displacement(x, -100f), 0f)
    }

    @Test fun `adding and removing adjacent rows moves only the changing edge`() {
        val old = listOf(OutlineBand(4f, 6f))
        val down = listOf(OutlineBand(4f, 9f))
        val up = listOf(OutlineBand(1f, 6f))
        assertEquals(OutlineBand(4f, 7.5f), outlineChanges(old, down).single().at(0.5f))
        assertEquals(OutlineBand(2.5f, 6f), outlineChanges(old, up).single().at(0.5f))
        assertEquals(OutlineBand(4f, 7.5f), outlineChanges(down, old).single().at(0.5f))
        val fade = outlineChanges(old, emptyList()).single().at(0.5f)
        assertTrue(fade.top > 4f && fade.bottom < 6f && fade.opacity == 0.5f)
    }

    @Test fun `filling and clearing a gap follows the same two edges in reverse`() {
        val ends = listOf(OutlineBand(1f, 2f), OutlineBand(3f, 5f))
        val whole = listOf(OutlineBand(1f, 5f))
        val join = outlineChanges(ends, whole)
        val split = outlineChanges(whole, ends)
        assertEquals(2, join.size)
        assertEquals(2.5f, join.first().to.bottom, 0f)
        assertEquals(join.first().to.bottom, join.last().to.top, 0f)
        val midway = join.map { it.at(0.5f) }
        assertEquals(midway, split.map { it.at(0.5f) })
        assertEquals(midway, outlineChanges(midway, ends).map { it.at(0f) })
        assertEquals(ends, split.map { it.at(1f) })
    }

    @Test fun `all five row changes keep ordered boundaries and correct coverage at both ends`() {
        val files = (0..4).map { entry("$it") }
        val states = (0..31).map { mask ->
            outlineBands(files, files.filterIndexed { index, _ -> mask and (1 shl index) != 0 }.map { it.id }.toSet())
        }
        for (before in states) for (after in states) {
            val transitions = outlineChanges(before, after)
            for (fraction in listOf(0f, 0.4f, 1f)) {
                val frame = transitions.map { it.at(fraction) }.filter { it.opacity > 0f }
                assertTrue(frame.zipWithNext().all { (a,b) -> a.bottom <= b.top + 0.001f })
                if (fraction == 0.4f) continue
                val expected = if (fraction == 0f) before else after
                for (row in 1..5) {
                    assertEquals(expected.any { row + 0.5f in it.top..it.bottom }, frame.any { row + 0.5f in it.top..it.bottom })
                }
            }
        }
    }

    @Test
    fun `bottom bar invert and same suffix or folders rules`() {
        val folder1 = entry("folder1", dir = true)
        val folder2 = entry("folder2", dir = true)
        val aTxt = entry("a.txt")
        val bTxt = entry("b.TXT")
        val cMd = entry("c.md")
        val noExt = entry("README")
        val entries = listOf(folder1, folder2, aTxt, bTxt, cMd, noExt)

        // 反选：取消当前选中，当前未选中全部选中。
        assertEquals(
            setOf(folder1.id, aTxt.id, cMd.id),
            invertSelectionIds(entries, setOf(folder2.id, bTxt.id, noExt.id)),
        )
        assertTrue(invertSelectionIds(entries, entries.map { it.id }.toSet()).isEmpty())

        // 同后缀：大小写不敏感；选中有文件夹时追加全部文件夹。
        assertEquals(
            setOf(folder1.id, folder2.id, aTxt.id, bTxt.id),
            sameSuffixAndFolderSelection(entries, setOf(folder1.id, aTxt.id)),
        )
        // 只选文件时不带文件夹。
        assertEquals(
            setOf(aTxt.id, bTxt.id),
            sameSuffixAndFolderSelection(entries, setOf(aTxt.id)),
        )
        // 只选文件夹时全选文件夹。
        assertEquals(
            setOf(folder1.id, folder2.id),
            sameSuffixAndFolderSelection(entries, setOf(folder1.id)),
        )
        // 无后缀也按同组匹配。
        assertEquals(
            setOf(noExt.id),
            sameSuffixAndFolderSelection(entries, setOf(noExt.id)),
        )
    }

    // ---------------------------------------------------------------- 两栏互不影响

    @Test
    fun `selection operations in one pane never alter the other pane`() {
        val repo = object : FileRepository {
            override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter) =
                FileResult.ok(emptyList<FileEntry>())
            override suspend fun existsAsDirectory(location: FileLocation) = true
            override fun parentOf(location: FileLocation): FileLocation? = null
            override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
                FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)
            override fun localPathOf(location: FileLocation): String? =
                (location as? FileLocation.LocalPath)?.path
            override suspend fun capabilityOf(location: FileLocation, action: FileAction, entry: FileEntry?) =
                Capability.allow()
        }
        val state = BrowserState(
            navigator = DualPaneNavigator(
                FileLocation.LocalPath.of("/storage/emulated/0"),
                FileLocation.LocalPath.of("/storage/emulated/0"),
                Slot.LEFT,
            ),
            repository = repo,
            scope = CoroutineScope(Dispatchers.Unconfined),
            onMessage = {},
        )
        val leftEntries = listOf(entry("l1"), entry("l2"), entry("l3"))
        val rightEntries = listOf(entry("r1"), entry("r2"))
        state.pane(Slot.LEFT).setResult(FileLocation.LocalPath.of("/storage/emulated/0"), leftEntries)
        state.pane(Slot.RIGHT).setResult(FileLocation.LocalPath.of("/storage/emulated/0"), rightEntries)

        state.onRowRightSwipeSelect(Slot.LEFT, leftEntries[0])
        state.onRowRightSwipeSelect(Slot.LEFT, leftEntries[2])
        assertEquals(leftEntries.map { it.id }.toSet(), state.pane(Slot.LEFT).selectedIds)
        assertTrue("另一栏选择必须保持为空", state.pane(Slot.RIGHT).selectedIds.isEmpty())
        assertFalse(state.pane(Slot.RIGHT).hasSelection)

        // 操作另一栏不会清掉左栏选择。
        state.onRowRightSwipeSelect(Slot.RIGHT, rightEntries[1])
        assertEquals(setOf(rightEntries[1].id), state.pane(Slot.RIGHT).selectedIds)
        assertEquals(leftEntries.map { it.id }.toSet(), state.pane(Slot.LEFT).selectedIds)
        assertEquals(Slot.RIGHT, state.activeSlot)

        // 底栏动作只作用于激活栏（右栏反选），左栏仍不受影响。
        state.invertSelectionOnActive()
        assertEquals(setOf(rightEntries[0].id), state.pane(Slot.RIGHT).selectedIds)
        assertEquals(leftEntries.map { it.id }.toSet(), state.pane(Slot.LEFT).selectedIds)

        state.exitSelectionOnActive()
        assertFalse(state.pane(Slot.RIGHT).hasSelection)
        assertTrue("退出右栏多选不能影响左栏", state.pane(Slot.LEFT).hasSelection)
    }

    // ---------------------------------------------------------------- 菜单 / 底栏 / 信息栏

    @Test
    fun `selection menu exposes copy move compression and delete`() {
        val selection = listOf(entry("a.txt"), entry("folder", dir = true))
        val items = FileContextMenu.forSelection(selection, PaneSideRef.RIGHT)
        assertEquals(listOf("复制到右栏", "移动到右栏", "分享", "压缩"), items.map { it.title })
        assertEquals(
            listOf(FileContextMenu.Action.COPY_TO_OTHER_PANE, FileContextMenu.Action.MOVE_TO_OTHER_PANE, FileContextMenu.Action.SHARE, FileContextMenu.Action.COMPRESS),
            items.map { it.action },
        )
        val danger = FileContextMenu.dangerousGroupForSelection(selection)
        assertEquals(listOf("删除"), danger.map { it.title })
        assertTrue(danger.single().destructive)

        // 任一项能力被拒绝 ⇒ 对应项禁用并带原因。
        val denied = FileContextMenu.forSelection(
            selection,
            PaneSideRef.RIGHT,
            caps = mapOf(
                FileAction.MOVE to Capability.deny(com.cufiles.core.CapabilityDenial.READ_ONLY, "只读"),
            ),
        )
        assertTrue(denied.first { it.action == FileContextMenu.Action.COPY_TO_OTHER_PANE }.enabled)
        val moveItem = denied.first { it.action == FileContextMenu.Action.MOVE_TO_OTHER_PANE }
        assertFalse(moveItem.enabled)
        assertEquals("只读", moveItem.disabledReason)
    }

    @Test
    fun `info bar adds selected count only in selection mode`() {
        assertEquals(
            "文件夹 1  文件 2  已选 2 项  目录大小 3B",
            infoBarLabels(InfoBarCounts(1, 2, sizeText = "3B", selectedCount = 2)).text,
        )
        assertEquals(
            "文件夹 1  文件 2  目录大小 3B",
            infoBarLabels(InfoBarCounts(1, 2, sizeText = "3B", selectedCount = 0)).text,
        )
        val entries = listOf(entry("a.txt"), entry("b.txt"), entry("dir", dir = true))
        assertEquals(2, infoBarCountsOf(entries, null, selectedCount = 2).selectedCount)
    }

    @Test
    fun `top bar right swipe predicate recognizes horizontal right drags only`() {
        val slop = 10f
        val threshold = 48f
        assertTrue(isSidebarOpenSwipe(dx = 50f, dy = 8f, slop = slop, threshold = threshold))
        assertFalse(isSidebarOpenSwipe(dx = 40f, dy = 2f, slop = slop, threshold = threshold))
        assertFalse(isSidebarOpenSwipe(dx = -60f, dy = 0f, slop = slop, threshold = threshold))
        assertFalse(isSidebarOpenSwipe(dx = 60f, dy = 70f, slop = slop, threshold = threshold))
        assertFalse(isSidebarOpenSwipe(dx = 5f, dy = 0f, slop = slop, threshold = threshold))
    }

    @Test
    fun `bottom bar selection mode switches the five controls`() {
        val bar = stripComments(readMain("ui/browser/BrowserBottomBar.kt"))
        assertTrue("按激活栏是否多选分流", bar.contains("val selecting = activePane.hasSelection") && bar.contains("if (selecting) selectionAction else normalAction"))
        listOf(
            "\"全选\"" to "state::selectAllOnActive",
            "\"反选\"" to "state::invertSelectionOnActive",
            "\"退出多选\"" to "state::exitSelectionOnActive",
            "\"选中同后缀（含文件夹）\"" to "state::selectSameSuffixOnActive",
            "\"手势说明\"" to "onShowSelectionHelp",
        ).forEach { (needle, wiring) ->
            assertTrue("底栏多选模式缺少 $needle", bar.contains(needle))
            assertTrue("底栏多选按钮未接线 $wiring", bar.contains(wiring))
        }
        val screen = stripComments(readMain("ui/browser/BrowserScreen.kt"))
        assertTrue("BrowserScreen 必须把 onShowSelectionHelp 接入手势说明弹窗", screen.contains("onShowSelectionHelp = { selectionHelpShow = true }"))
        assertTrue("BrowserScreen 必须渲染手势说明弹窗", screen.contains("SelectionHelpDialog("))
    }

    // ---------------------------------------------------------------- 拖动与菜单接线

    @Test
    fun `rotated card corners and count badge stay inside the host even at the bottom right`() {
        val host = IntSize(1080, 1850)
        val tile = IntSize(441, 116)
        val density = Density(2.625f)
        val tokens = SelectionDragPreviewTokens
        for (count in listOf(1, 2, 3, 4, 5, 12)) {
            val layers = minOf(count, 5)
            val center = (layers - 1) / 2f
            for (finger in listOf(Offset.Zero, Offset(1079f, 0f), Offset(1079f, 1849f), Offset(0f, 1849f))) {
                val origin = selectionStackPosition(finger, host, tile, count, density)
                for (layer in 0 until layers) {
                    val rel = layer - center
                    val angle = Math.toRadians((rel * tokens.TiltStepDegrees).toDouble())
                    val x = origin.x + tile.width / 2f + with(density) { tokens.StackShiftX.toPx() } * rel
                    val y = origin.y + tile.height / 2f + with(density) { tokens.StackShiftY.toPx() } * rel
                    for (u in listOf(-tile.width / 2f, tile.width / 2f)) {
                        for (v in listOf(-tile.height / 2f, tile.height / 2f)) {
                            val px = x + u * kotlin.math.cos(angle) - v * kotlin.math.sin(angle)
                            val py = y + u * kotlin.math.sin(angle) + v * kotlin.math.cos(angle)
                            assertTrue("$count / $layer at $finger: $px, $py", px in 0.0..host.width.toDouble() && py in 0.0..host.height.toDouble())
                        }
                    }
                }
                with(density) {
                    assertTrue(origin.x + tile.width + tokens.BadgeRight.toPx() + center * tokens.StackShiftX.toPx() <= host.width)
                    assertTrue(origin.y >= tokens.BadgeTop.toPx())
                }
            }
        }
    }

    @Test
    fun `multi select drag carries selection snapshot and draws up to five tilted cards with count badge`() {
        val host = CrossPaneDragHost()
        host.registerDropTarget(
            CrossPaneDragHost.DropTarget(
                paneId = Slot.LEFT,
                directory = FileLocation.LocalPath.of("/a"),
                directoryLabel = "左栏",
                fileAreaInHost = Rect(0f, 0f, 500f, 1000f),
            ),
        )
        assertEquals(Slot.LEFT, host.paneAt(Offset(100f, 100f)))
        assertEquals(null, host.paneAt(Offset(600f, 100f)))

        val entries = listOf(entry("a.txt"), entry("b.txt"), entry("c.txt"), entry("d.txt"), entry("e.txt"), entry("f.txt"))
        val row = CrossPaneDragHost.RowRegistration(
            paneId = Slot.LEFT,
            entryId = "\u0000selection",
            entry = entries.first(),
            boundsInHost = Rect(100f, 100f, 101f, 101f),
        )
        assertTrue(
            host.armSelection(
                pointer = androidx.compose.ui.input.pointer.PointerId(1),
                hit = row,
                downPx = Offset(100f, 100f),
                fingerPx = Offset(100f, 100f),
                previewSizePx = androidx.compose.ui.geometry.Size(168f, 44f),
                selectionEntries = entries,
            ),
        )
        assertEquals(entries, host.selectionDragEntries)
        // 移动进入 Dragging 后预览按多选快照绘制。
        host.move(Offset(300f, 300f), 10f)
        assertTrue(host.showsPreview)
        host.release()
        assertEquals(null, host.selectionDragEntries)
    }

    @Test
    fun `multi select drag preview wiring and bulk action wiring exist`() {
        val drag = stripComments(readMain("ui/browser/CrossPaneDragHost.kt"))
        assertTrue("DragState 需保存多选快照", drag.contains("selectionDragEntries"))
        assertTrue("需要 armSelection 入口", drag.contains("fun armSelection("))
        assertTrue("预览层独立于单项 alpha 图层，按手指坐标绘制堆叠", drag.indexOf("SelectionDragStack(") in 0 until drag.indexOf("alpha = 0.94f *"))
        assertTrue("OpenDropChoice 需携带 selectionEntries", drag.contains("selectionEntries: List<FileEntry>"))

        val preview = readMain("ui/components/SelectionDragPreview.kt")
        assertTrue("最多显示 5 层堆叠", preview.contains("entries.take(tokens.MaxVisibleStack)"))
        assertEquals(5, com.cufiles.ui.components.SelectionDragPreviewTokens.MaxVisibleStack)
        assertTrue("有倾斜效果", preview.contains("rotationZ = level * tokens.TiltStepDegrees * p"))
        assertTrue("右上角显示总数角标", preview.contains("total.toString()") && preview.contains("count.placeWithLayer("))

        val screen = stripComments(readMain("ui/browser/BrowserScreen.kt"))
        assertTrue("多选拖动落点走多选入口", screen.contains("fileMenu.startDropTransferSelection("))
        assertTrue("多选拖放携带 selectionEntries 到落点面板", screen.contains("selectionEntries = selectionEntries"))
        assertTrue("多选拖动预览传递", screen.contains("onSelectionLongPress"))

        val host = stripComments(readMain("ui/browser/FileContextMenuHost.kt"))
        assertTrue("多选菜单入口", host.contains("fun openForSelection("))
        assertTrue("多选批量执行", host.contains("private fun runBulkTransfer("))
        assertTrue("多选删除确认", host.contains("fun deleteSelectionConfirmed("))
    }

    // ---------------------------------------------------------------- 批量复制真实执行

    private class LocalLikeRepo : FileRepository {
        override suspend fun list(location: FileLocation, sort: SortOrder, filter: ListFilter) =
            FileResult.ok(emptyList<FileEntry>())
        override suspend fun existsAsDirectory(location: FileLocation) = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(parent: FileLocation, name: String, directory: Boolean) =
            FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)
        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path
        override suspend fun capabilityOf(location: FileLocation, action: FileAction, entry: FileEntry?) =
            Capability.allow()
    }

    @Test
    fun `bulk drop copy copies all selected entries and preserves folders`() = runBlocking {
        val src = Files.createTempDirectory("cufiles-sel-src").toFile()
        val dst = Files.createTempDirectory("cufiles-sel-dst").toFile()
        try {
            val a = File(src, "a.txt").apply { writeText("AAA") }
            val b = File(src, "b.txt").apply { writeText("BBB") }
            val folder = File(src, "folder").apply { mkdirs() }
            File(folder, "c.txt").writeText("CCC")
            fun fe(file: File, dir: Boolean = false) = FileEntry(
                id = file.absolutePath,
                name = file.name,
                path = file.absolutePath,
                isDirectory = dir,
                size = if (dir) -1L else file.length(),
                lastModified = file.lastModified(),
                hidden = false,
            )
            val entries = listOf(fe(a), fe(b), fe(folder, dir = true))
            val state = FileContextMenuState(
                repository = LocalLikeRepo(),
                launcher = FileOperationsLauncher(
                    repository = LocalLikeRepo(),
                    remoteEndpointOf = { null },
                    mountTypes = { emptyMap() },
                ),
                scope = CoroutineScope(Dispatchers.Default),
                onMessage = {},
                dirOf = { FileLocation.LocalPath.of(src.absolutePath) },
                refreshPane = {},
                openEntry = { _, _ -> },
                onEntriesChanged = { _, _, _ -> },
                selectedEntriesOf = { entries },
            )
            val started = state.startDropTransferSelection(
                sourceSlot = Slot.LEFT,
                entries = entries,
                sourceDir = FileLocation.LocalPath.of(src.absolutePath),
                targetSlot = Slot.RIGHT,
                targetDir = FileLocation.LocalPath.of(dst.absolutePath),
                move = false,
            )
            assertTrue(started)
            withTimeout(10_000) {
                while (
                    !File(dst, "a.txt").isFile ||
                    !File(dst, "b.txt").isFile ||
                    !File(dst, "folder/c.txt").isFile
                ) {
                    delay(20)
                }
            }
            assertEquals("AAA", File(dst, "a.txt").readText())
            assertEquals("BBB", File(dst, "b.txt").readText())
            assertEquals("CCC", File(dst, "folder/c.txt").readText())
            assertTrue("源文件仍在（复制不是移动）", a.isFile && b.isFile)
        } finally {
            src.deleteRecursively()
            dst.deleteRecursively()
        }
    }

    @Test
    fun `selection long press menu dispatches delete confirmation callback`() = runBlocking {
        val entries = listOf(entry("a.txt"), entry("b.txt"))
        val repo = LocalLikeRepo()
        val state = FileContextMenuState(
            repository = repo,
            launcher = FileOperationsLauncher(repo, remoteEndpointOf = { null }, mountTypes = { emptyMap() }),
            scope = CoroutineScope(Dispatchers.Unconfined),
            onMessage = {},
            dirOf = { FileLocation.LocalPath.of("/storage/emulated/0") },
            refreshPane = {},
            openEntry = { _, _ -> },
            onEntriesChanged = { _, _, _ -> },
            selectedEntriesOf = { entries },
        )
        var confirmed: List<FileEntry>? = null
        val callbacks = object : FileContextMenuState.ActionCallbacks {
            override fun onRename(slot: Slot, entry: FileEntry) = Unit
            override fun onDeleteConfirm(slot: Slot, entry: FileEntry) = Unit
            override fun onCopyPath(entry: FileEntry) = Unit
            override fun onProperties(entry: FileEntry) = Unit
            override fun onOpenWith(slot: Slot, entry: FileEntry) = Unit
            override fun onShare(entries: List<FileEntry>) = Unit
            override fun onCreate(slot: Slot, parent: FileLocation, directory: Boolean) = Unit
            override fun onDeleteSelectionConfirm(slot: Slot, entries: List<FileEntry>) {
                confirmed = entries
            }
        }
        state.openForSelection(Slot.LEFT, Rect.Zero)
        delay(50)
        val menu = state.openFor
        assertNotNull(menu)
        assertTrue(menu!!.isSelectionMenu)
        assertEquals(entries, menu.selection)
        state.dismiss()
        state.onActionFor(menu, FileContextMenu.Action.DELETE, callbacks)
        assertEquals(entries, confirmed)
    }

    private fun readMain(rel: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val root = listOf(cwd, File(cwd, ".."), File(cwd, "../.."))
            .firstOrNull { File(it, "app/src/main/kotlin").isDirectory }
            ?: error("找不到仓库根目录：$cwd")
        return File(root, "app/src/main/kotlin/com/cufiles/$rel").readText()
    }

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inBlock = false
        while (i < source.length) {
            if (inBlock) {
                if (source.startsWith("*/", i)) {
                    inBlock = false
                    i += 2
                } else i++
            } else if (source.startsWith("/*", i)) {
                inBlock = true
                i += 2
            } else if (source.startsWith("//", i)) {
                val nl = source.indexOf('\n', i)
                if (nl < 0) break
                out.append('\n')
                i = nl + 1
            } else {
                out.append(source[i])
                i++
            }
        }
        return out.toString()
    }
}
