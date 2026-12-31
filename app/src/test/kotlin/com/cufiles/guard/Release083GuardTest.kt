package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.83 守门：启动/转场性能与手势接线。
 * - 初次启动滑动：目录大小统计在滚动期间不启动，进行中的扫描遇滚动即取消；
 * - 点击文件夹转场：新页先在起始位移组合/布局一帧，再开始 180ms 推入动画；
 * - 顶栏右滑打开侧栏（仅非编辑态，横向右滑占优且达到阈值）；
 * - 右滑多选行只改 placement offset（不逐行建 graphicsLayer），边框与底栏/信息栏接线齐全。
 */
class Release083GuardTest {

    private fun read(rel: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val f = listOf(File(cwd, rel), File(cwd, "app/$rel")).firstOrNull { it.isFile }
            ?: error("找不到 $rel")
        return f.readText()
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

    @Test
    fun `folder push precomposes new page before starting the slide animation`() {
        val host = stripComments(read("src/main/kotlin/com/cufiles/ui/DirectoryPushHost.kt"))
        val snap = host.indexOf("progress.snapTo(0f)")
        val precompose = host.indexOf("withFrameNanos { }")
        val animate = host.indexOf("progress.animateTo(")
        assertTrue("DirectoryPushHost 必须在动画前 snapTo(0f)", snap >= 0)
        assertTrue("DirectoryPushHost 必须先用一帧组合/布局新页", precompose > snap)
        assertTrue("新页首帧预组合必须在 animateTo 之前", animate > precompose)
    }

    @Test
    fun `directory size scanning pauses and cancels while scrolling`() {
        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue("目录大小统计必须先等待转场结束", pane.contains("delay(Motion.DirectorySizeStartDelay)"))
        assertTrue("滚动中不启动新扫描", pane.contains("while (scrollActive()) delay(Motion.DirectorySizeScrollPollMillis)"))
        assertTrue("扫描中开始滚动立即取消", pane.contains("snapshotFlow { scrollActive() }") && pane.contains("scan.cancel()"))
        val motion = stripComments(read("src/main/kotlin/com/cufiles/ui/Motion.kt"))
        assertTrue("滚动轮询常量存在", motion.contains("DirectorySizeScrollPollMillis"))
    }

    @Test
    fun `top bar right swipe is wired to open sidebar`() {
        val bar = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserTopBar.kt"))
        assertTrue("顶栏手势在非编辑态启用", bar.contains("if (editing) return@pointerInput"))
        assertTrue("检测右滑并唤起侧栏", bar.contains("pointerInput(editing, sidebarSwipeThresholdPx)"))
        assertTrue("达到阈值打开侧栏", bar.contains("latestOpenSidebar()"))
        assertTrue("仅横向右滑触发（纯判据）", bar.contains("fun isSidebarOpenSwipe(") && bar.contains("kotlin.math.abs(dx) > kotlin.math.abs(dy)"))
    }

    @Test
    fun `right swipe selection moves row via placement offset and wraps contiguous groups`() {
        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue("右滑使用 rowRightSwipeToSelect", pane.contains("Modifier.rowRightSwipeToSelect("))
        assertTrue("位移通过 offset 布局（不逐行建 graphicsLayer）", pane.contains("IntOffset(dx.roundToInt(), 0)"))
        assertTrue("阈值使用行图标自身宽度", pane.contains("val iconWidthPx = Dimens.listItemIconSize.roundToPx()") &&
            pane.contains("RightSwipeSelection(iconWidthPx, onTriggered)"))
        val gesture = pane.substringAfter("private fun Modifier.rowRightSwipeToSelect(").substringBefore("private fun Modifier.selectionGroupBorder(")
        assertTrue("滑动中先消费事件，再按位移更新选区，避免滑回后误点击", gesture.indexOf("change.consume()") in 0 until gesture.indexOf("swipe.move("))
        assertFalse("文件行不再渲染复选框", pane.contains("Checkbox("))
        assertTrue("选中状态仍提供给读屏服务", pane.contains("this.selected = selected"))
        assertTrue("选中组在列表层连续绘制", pane.contains(".selectionGroupBorder(listState, outlines, outlineColor)") && pane.contains("outlineBands(pane.entries, marked)"))
        assertTrue("滑动位移受图标宽度限制", gesture.contains("swipe.displacement(state.offsetPx, change.position.x - previousX)"))
        assertTrue("右滑触发多选接线", pane.contains("state.onRowRightSwipeSelect(slot, entry)"))
        val screen = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue("多选栏长按任意位置入口", screen.contains("dragHost.paneAt(downPx)") && screen.contains("onSelectionLongPress"))
        assertTrue("多选拖动状态由 host 携带", screen.contains("dragHost.armSelection("))
        val info = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/InfoBarLabels.kt"))
        assertTrue("信息栏支持已选数量", info.contains("selectedCount") && info.contains("已选 \${counts.selectedCount} 项"))
        val bottom = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserBottomBar.kt"))
        assertTrue("底栏多选模式", bottom.contains("val selecting = activePane.hasSelection") && bottom.contains("if (selecting) selectionAction else normalAction"))
        assertFalse("不得为右滑给每行常驻 graphicsLayer", pane.contains("swipeSelectState?.offsetPx") && pane.contains("graphicsLayer { translationX ="))
    }
}
