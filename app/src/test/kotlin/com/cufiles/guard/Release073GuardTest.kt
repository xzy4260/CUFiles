package com.cufiles.guard

import com.cufiles.theme.CuCopyPathHintTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.73 守门：
 * - 原地重命名输入框只留很小空隙；编辑时可上下滚动列表且不关闭输入框；
 * - 复制路径提示范围进一步收紧（NearGap 2dp ⇒ 边缘距图标 2..4dp）；
 * - 删除/复制/移动中间弹窗有最小目标区域（280×360dp）并有最大上限；
 * - 任务管理器变更动效（整组列表切换 + 行内状态文案滑动淡换）；
 * - 属性弹窗使用 GlassDialog；所有底部弹出走 GlassBottomSheet。
 */
class Release073GuardTest {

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
                } else {
                    i++
                }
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
    fun `inline rename input leaves only a tiny gap and list can scroll without closing it`() {
        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        val field = pane.substringAfter("private fun InlineRenameField(")
            .substringBefore("private fun LockedBadge(")
        assertTrue("边框宽度 = 文字宽 + 左右各 3dp", field.contains("(measuredTextDp + 6.dp).coerceIn(40.dp, maxWidth)"))
        assertTrue("很小空隙：左右 3dp / 上下 2dp", field.contains(".padding(horizontal = 3.dp, vertical = 2.dp)"))
        assertTrue("不再强制 30dp 高度导致文字顶在上方、下方空一截", !field.contains(".heightIn(min = 30.dp)"))
        assertTrue("圆角 6dp", field.contains("RoundedCornerShape(6.dp)"))

        val screen = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        val gesture = screen.substringAfter(".pointerInput(inlineRename)").take(4000)
        assertTrue("按抬起位置与 touchSlop 区分点按/滑动", gesture.contains("val touchSlop = viewConfiguration.touchSlop"))
        assertTrue("位移超过阈值认定滚动，不再追踪也不消费", gesture.contains("touchSlop * touchSlop") && gesture.contains("moved = true") && gesture.contains("break"))
        assertTrue("只有未滑动的点击才提交", gesture.contains("if (!moved && upChange != null)") && gesture.contains("upChange.consume()") && gesture.contains("submitInlineRename()"))
        assertTrue("重命名期间列表仍可滚动（不禁用 userScrollEnabled）", pane.contains("userScrollEnabled = scrollEnabled"))
    }

    @Test
    fun `copy path hint range is tightened again to two to four dp from the pen`() {
        assertEquals("最小间隙 2dp", 2f, CuCopyPathHintTokens.Gap.value, 0.01f)
        assertEquals("额外散布收紧到 2dp ⇒ 边缘距图标 2..4dp", 2f, CuCopyPathHintTokens.NearGap.value, 0.01f)
    }

    @Test
    fun `operation details use draggable glass sheet and white handle`() {
        val panel = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        val surface = panel.substringAfter("internal fun CuTransferDetailSurface(").substringBefore("internal fun CuTransferDetailContent(")
        assertTrue(surface.contains("CuGlassBottomSheet(") && surface.contains("backdrop = host.backdrop"))
        assertTrue(surface.contains("handleColor = Color.White"))
        assertTrue(surface.contains("OverlayBottomSheet(") && surface.contains("dragHandleColor = Color.White"))
        assertFalse(panel.contains("GlassPopupSizing("))
        assertFalse(panel.contains("cuGlassPopupAnchorProxy("))
    }

    @Test
    fun `task manager animates list changes and status text updates`() {
        val task = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        assertTrue("任务列表变更用 AnimatedContent", task.contains("label = \"cuTaskPanelList\""))
        assertTrue("contentKey 按任务 id ⇒ 只有增删任务播整组转场", task.contains("contentKey = { list -> list.map { it.id } }"))
        assertTrue("列表转场带 clip 尺寸动画", task.contains("SizeTransform(clip = true)") && task.contains("animateContentSize("))
        assertTrue("行内状态文案变更也做滑动淡换", task.contains("label = \"cuTaskStatusText\"") && task.contains("slideInVertically(") && task.contains("slideOutVertically("))
        assertTrue("列表增删与状态文案有时长令牌", task.contains("RowEnterMillis") && task.contains("RowExitMillis") && task.contains("StatusEnterMillis") && task.contains("StatusExitMillis"))
    }

    @Test
    fun `properties dialog and all bottom panels use glass components`() {
        val screen = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        val props = screen.substringAfter("private fun PropertiesDialog(")
        assertTrue("属性弹窗调用 CuGlassDialog", props.contains("CuGlassDialog("))
        assertFalse("属性弹窗不得继续用普通 CuDialog", props.substringBefore("internal fun PropertyRow(").contains("CuDialog("))

        val overlays = stripComments(read("src/main/kotlin/com/cufiles/ui/glass/GlassOverlays.kt"))
        assertTrue("CuGlassDialog 使用库 GlassDialog", overlays.contains("GlassDialog("))
        assertTrue("底部面板包装 CuGlassBottomSheet 使用库 GlassBottomSheet", overlays.contains("fun BoxScope.CuGlassBottomSheet(") && overlays.contains("GlassBottomSheet("))
        assertTrue("CuBottomSheet 也走统一玻璃底部面板", overlays.substringAfter("fun BoxScope.CuBottomSheet(").contains("CuGlassBottomSheet("))

        val sheet = stripComments(read("src/main/kotlin/com/cufiles/ui/glass/CuSheetPopup.kt"))
        assertTrue("CuSheetPopup 在 glass 可用时转接 CuGlassBottomSheet", sheet.contains("if (isGlassFeatureEnabled() && glassBackdropHost != null)") && sheet.contains("CuGlassBottomSheet("))
    }
}
