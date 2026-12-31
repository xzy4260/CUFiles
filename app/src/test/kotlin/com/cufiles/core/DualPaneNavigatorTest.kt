package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 双栏导航状态机测试：单槽历史栈语义 + 双槽隔离 + 同步后 forward 清空。
 */
class DualPaneNavigatorTest {

    private fun loc(path: String): FileLocation = FileLocation.LocalPath.of(path)

    private val home = FileLocation.LocalPath.of("/storage/emulated/0")
    private val dcim = FileLocation.LocalPath.of("/storage/emulated/0/DCIM")
    private val camera = FileLocation.LocalPath.of("/storage/emulated/0/DCIM/Camera")
    private val download = FileLocation.LocalPath.of("/storage/emulated/0/Download")

    @Test
    fun `slot opposite is symmetric`() {
        assertEquals(Slot.RIGHT, Slot.LEFT.opposite)
        assertEquals(Slot.LEFT, Slot.RIGHT.opposite)
        assertEquals("L", Slot.LEFT.badge)
        assertEquals("R", Slot.RIGHT.badge)
    }

    @Test
    fun `navigation stack back and forward traverse history`() {
        val stack = NavigationStack(home)
        assertFalse(stack.canBack)
        assertFalse(stack.canForward)

        assertTrue(stack.navigateTo(dcim))
        assertTrue(stack.navigateTo(camera))
        assertEquals(camera, stack.current)
        assertTrue(stack.canBack)
        assertFalse(stack.canForward)

        assertTrue(stack.back())
        assertEquals(dcim, stack.current)
        assertTrue(stack.canForward)

        assertTrue(stack.forward())
        assertEquals(camera, stack.current)
        assertFalse(stack.canForward)
    }

    @Test
    fun `history snapshots are ordered oldest first with the nearest last`() {
        val stack = NavigationStack(home)
        stack.navigateTo(dcim)
        stack.navigateTo(camera)
        assertEquals("backEntries 从远到近，last() 是栈顶", listOf(home, dcim), stack.backEntries)

        stack.back()
        assertEquals("栈顶在 last()", dcim, stack.current)
        assertEquals(listOf(camera), stack.forwardEntries)
    }

    @Test
    fun `navigateTo clears forward stack`() {
        val stack = NavigationStack(home)
        stack.navigateTo(dcim)
        stack.navigateTo(camera)
        stack.back()
        assertTrue(stack.canForward)

        stack.navigateTo(download)
        assertEquals(download, stack.current)
        assertFalse("新导航必须清空 forward", stack.canForward)
        assertTrue(stack.backEntries.isNotEmpty())
    }

    @Test
    fun `navigateTo same location is a no-op`() {
        val stack = NavigationStack(home)
        assertFalse(stack.navigateTo(home))
        assertFalse(stack.canBack)
        assertEquals(home, stack.current)
    }

    @Test
    fun `back on empty stack returns false and keeps state`() {
        val stack = NavigationStack(home)
        assertFalse(stack.back())
        assertEquals(home, stack.current)
        assertFalse(stack.forward())
    }

    @Test
    fun `two slots keep independent histories`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = download)
        assertTrue(nav.navigateTo(Slot.LEFT, dcim))
        assertTrue(nav.navigateTo(Slot.LEFT, camera))

        assertEquals(camera, nav.current(Slot.LEFT))
        assertEquals(download, nav.current(Slot.RIGHT))
        assertTrue(nav.canBack(Slot.LEFT))
        assertFalse("右栏历史必须完全独立", nav.canBack(Slot.RIGHT))
        assertTrue(nav.stack(Slot.RIGHT).backEntries.isEmpty())
        assertTrue(nav.stack(Slot.RIGHT).forwardEntries.isEmpty())
        assertEquals(2, nav.stack(Slot.LEFT).backEntries.size)
    }

    @Test
    fun `sync navigates the inactive slot and keeps its history but clears its forward`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home, activePane = Slot.LEFT)

        // 左栏走到 DCIM。
        nav.navigateTo(Slot.LEFT, dcim)

        // 右栏建立一段历史并制造一个可用的 forward。
        nav.navigateTo(Slot.RIGHT, download)
        nav.navigateTo(Slot.RIGHT, camera)
        nav.back(Slot.RIGHT)
        assertEquals(download, nav.current(Slot.RIGHT))
        assertTrue(nav.canForward(Slot.RIGHT))

        val rightBackBefore = nav.stack(Slot.RIGHT).backEntries

        assertTrue(nav.syncFromActiveToOther())

        // 右栏到了左栏的目录。
        assertEquals(dcim, nav.current(Slot.RIGHT))
        // 右栏 forward 被清空。
        assertFalse("同步是一次普通导航，必须清空目标槽位的 forward", nav.canForward(Slot.RIGHT))
        // 右栏原有历史被保留，且被覆盖的位置可以 back 回去。
        assertEquals(rightBackBefore, nav.stack(Slot.RIGHT).backEntries.dropLast(1))
        assertEquals(download, nav.stack(Slot.RIGHT).backEntries.last())
        assertTrue(nav.back(Slot.RIGHT))
        assertEquals(download, nav.current(Slot.RIGHT))
    }

    @Test
    fun `sync never touches the source slot`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = download, activePane = Slot.LEFT)
        nav.navigateTo(Slot.LEFT, dcim)
        val leftSnapshot = nav.snapshotOf(Slot.LEFT)

        nav.syncFromActiveToOther()

        assertEquals(leftSnapshot, nav.snapshotOf(Slot.LEFT))
    }

    @Test
    fun `sync direction follows the active pane`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = download, activePane = Slot.RIGHT)
        nav.navigateTo(Slot.RIGHT, camera)

        assertTrue(nav.sync())
        assertEquals("激活右栏时同步把左栏带到右栏目录", camera, nav.current(Slot.LEFT))
        assertEquals(camera, nav.current(Slot.RIGHT))
    }

    @Test
    fun `sync is a no-op when both panes already match`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        assertFalse(nav.syncFromActiveToOther())
    }

    @Test
    fun `goUp is a new navigation that clears forward`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        nav.navigateTo(Slot.LEFT, dcim)
        nav.navigateTo(Slot.LEFT, camera)
        nav.back(Slot.LEFT)
        assertTrue(nav.canForward(Slot.LEFT))

        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(home, nav.current(Slot.LEFT))
        assertFalse("返回上一级是新导航，必须清空 forward", nav.canForward(Slot.LEFT))
    }

    @Test
    fun `goUp continues above the primary storage volume root`() {
        // 1.4.0 用户第 ④ 条：内部存储**不是**顶层，可以继续退到
        // /storage/emulated → /storage → /（"不要置灰"）。
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        val steps = mutableListOf<String>()
        while (nav.canGoUp(Slot.LEFT)) {
            assertTrue(nav.goUp(Slot.LEFT))
            steps += (nav.current(Slot.LEFT) as FileLocation.LocalPath).path
        }
        assertEquals(listOf("/storage/emulated", "/storage", "/"), steps)
        assertEquals(FileLocation.LocalPath("/"), nav.current(Slot.LEFT))
        // 到 `/` 才是真正的顶层：再按就退不动了。
        assertFalse(nav.canGoUp(Slot.LEFT))
        assertFalse(nav.goUp(Slot.LEFT))
        assertEquals(FileLocation.LocalPath("/"), nav.current(Slot.LEFT))
    }

    @Test
    fun `goUp from the sdcard alias lands on the canonical parent`() {
        // `/sdcard` 是 `/storage/emulated/0` 的别名：往上退必须到
        // `/storage/emulated`，而不是 `/`（别名参与导航是既有口径）。
        val alias = FileLocation.LocalPath.of("/sdcard")
        assertEquals(home, alias)
        val nav = DualPaneNavigator(leftInitial = alias, rightInitial = alias)
        assertTrue(nav.canGoUp(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(FileLocation.LocalPath("/storage/emulated"), nav.current(Slot.LEFT))
    }

    @Test
    fun `enterChild joins names onto the current directory`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        assertTrue(nav.enterChild(Slot.RIGHT, "Download"))
        assertEquals(download, nav.current(Slot.RIGHT))
    }

    @Test
    fun `backOnActive dispatches to the active pane only`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home, activePane = Slot.LEFT)
        nav.navigateTo(Slot.LEFT, dcim)
        nav.navigateTo(Slot.RIGHT, download)

        assertTrue(nav.backOnActive())
        assertEquals(home, nav.current(Slot.LEFT))
        assertEquals("右栏不应被系统返回键影响", download, nav.current(Slot.RIGHT))

        nav.setActivePane(Slot.RIGHT)
        assertTrue(nav.backOnActive())
        assertEquals(home, nav.current(Slot.RIGHT))
    }

    @Test
    fun `snapshot round trip restores both slots`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home, activePane = Slot.RIGHT)
        nav.navigateTo(Slot.LEFT, dcim)
        nav.navigateTo(Slot.LEFT, camera)
        nav.back(Slot.LEFT)
        nav.navigateTo(Slot.RIGHT, download)

        val snapshot = nav.snapshot()

        val restored = DualPaneNavigator(leftInitial = home, rightInitial = home)
        restored.restore(snapshot)

        assertEquals(nav.snapshot(), restored.snapshot())
        assertEquals(Slot.RIGHT, restored.activePane)
        assertEquals(dcim, restored.current(Slot.LEFT))
        assertEquals(camera, restored.snapshotOf(Slot.LEFT).forwardEntries.single())
        assertTrue(restored.canForward(Slot.LEFT))
    }

    @Test
    fun `reset clears history of a single slot`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home)
        nav.navigateTo(Slot.LEFT, dcim)
        nav.navigateTo(Slot.RIGHT, download)

        nav.reset(Slot.LEFT, home)
        assertEquals(home, nav.current(Slot.LEFT))
        assertFalse(nav.canBack(Slot.LEFT))
        assertFalse(nav.canForward(Slot.LEFT))
        assertEquals(download, nav.current(Slot.RIGHT))

        nav.resetBoth(camera)
        assertEquals(camera, nav.current(Slot.LEFT))
        assertEquals(camera, nav.current(Slot.RIGHT))
    }

    @Test
    fun `remote path navigation keeps its channel`() {
        val remoteRoot = FileLocation.RemotePath(GrantMethod.ROOT, "/data/local/tmp")
        val nav = DualPaneNavigator(leftInitial = remoteRoot, rightInitial = home)
        assertTrue(nav.enterChild(Slot.LEFT, "sub"))
        assertEquals(
            FileLocation.RemotePath(GrantMethod.ROOT, "/data/local/tmp/sub"),
            nav.current(Slot.LEFT),
        )
        assertTrue(nav.canGoUp(Slot.LEFT))
        assertTrue(nav.goUp(Slot.LEFT))
        assertEquals(remoteRoot, nav.current(Slot.LEFT))
    }

    @Test
    fun `saf location cannot go up or enter children`() {
        val saf = FileLocation.SafUri("content://tree/1", "doc-1")
        val nav = DualPaneNavigator(leftInitial = saf, rightInitial = home)
        assertFalse(nav.canGoUp(Slot.LEFT))
        assertFalse(nav.goUp(Slot.LEFT))
        assertFalse(nav.enterChild(Slot.LEFT, "child"))
        assertNull(nav.current(Slot.LEFT).let { if (it is FileLocation.SafUri) null else it })
    }

    @Test
    fun `toggleActivePane flips the target`() {
        val nav = DualPaneNavigator(leftInitial = home, rightInitial = home, activePane = Slot.LEFT)
        nav.toggleActivePane()
        assertEquals(Slot.RIGHT, nav.activePane)
        nav.toggleActivePane()
        assertEquals(Slot.LEFT, nav.activePane)
    }

    @Test
    fun `local path equality ignores aliases and trailing slashes`() {
        assertEquals(loc("/storage/emulated/0/DCIM"), FileLocation.LocalPath.of("/sdcard/DCIM/"))
        assertEquals(loc("/storage/emulated/0"), FileLocation.LocalPath.of("/storage/self/primary"))
    }
}
