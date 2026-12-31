package com.cufiles.guard

import com.cufiles.data.FileEntry
import com.cufiles.data.PaneSideRef
import com.cufiles.ui.browser.FileContextMenu
import com.cufiles.ui.browser.amplifiedScrollDelta
import com.cufiles.ui.browser.FileAreaScrollSensitivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.71 守门：
 * - 文件区域上下滑动灵敏度轻微放大（1.15x，只放大用户拖拽消费量）；
 * - 长按文件夹菜单不再有「进入」；
 * - 重命名改为原地输入框（无旧重命名对话框），点空白保存，扩展名变更走确认弹窗；
 * - 删除外的文件变更（改名/新建/复制/移动）名字标小米品牌色，目录刷新后恢复。
 */
class Release071GuardTest {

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
    fun `file area vertical scroll sensitivity is only nudged up and wired to nested scroll`() {
        assertEquals(1.15f, FileAreaScrollSensitivity, 0.0001f)
        assertEquals("补量取相反号，否则会少滚 15%", -15f, amplifiedScrollDelta(100f), 0.001f)
        val scroll = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/FileAreaScroll.kt"))
        assertTrue("只放大用户拖拽", scroll.contains("NestedScrollSource.UserInput"))
        assertTrue("补位移走 raw delta，不递归嵌套滚动", scroll.contains("listState.dispatchRawDelta(extra)"))
        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue("列表必须挂上灵敏度连接", pane.contains(".nestedScroll(scrollSensitivityConnection)"))
        assertTrue("连接由当前 listState 建立", pane.contains("fileAreaScrollConnection(listState)"))
    }

    @Test
    fun `long press folder menu drops the enter item`() {
        val menu = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/FileContextMenu.kt"))
        assertFalse("ENTER 动作必须删除", menu.contains("ENTER(\"enter\")"))
        val folder = FileEntry("id", "DCIM", "/storage/emulated/0/DCIM", true, -1L, 0L, false)
        val titles = FileContextMenu.forEntry(folder, PaneSideRef.RIGHT).map { it.title }
        assertFalse("文件夹长按菜单不提供进入", "进入" in titles || "打开" in titles)
        assertEquals(listOf("复制到右栏", "移动到右栏"), titles.take(2))
        assertEquals(listOf("分享", "使用其他应用打开"), titles.takeLast(2))
        val host = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/FileContextMenuHost.kt"))
        assertFalse("动作分派不得再引用 ENTER", host.contains("FileContextMenu.Action.ENTER"))
    }

    @Test
    fun `rename is inline in the row with tap-blank save and extension confirmation dialog`() {
        val screen = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        assertFalse("旧重命名弹窗状态必须删除", screen.contains("renameTarget"))
        assertFalse("旧 RenameDialogState 必须删除", screen.contains("RenameDialogState"))
        assertFalse("旧 RenameDialog composable 必须删除", screen.contains("private fun RenameDialog("))
        assertTrue("菜单重命名进入原地编辑", screen.contains("startInlineRename(slot, entry)"))
        assertTrue("点空白/键盘完成统一提交", screen.contains("fun submitInlineRename()"))
        assertTrue("扩展名变化先走确认判定", screen.contains("decideInlineRename("))
        assertTrue("根手势用 pointerInput 监听输入框外点击", screen.contains(".pointerInput(inlineRename)"))
        assertTrue("点在输入框内交给输入框本身", screen.contains("if (bounds.contains(point)) continue"))
        assertTrue("0.1.73：区分滑动与点击（超过 touchSlop 不提交）", screen.contains("touchSlop * touchSlop") && screen.contains("moved = true"))
        assertTrue("只有原地点击的抬笔才提交并消费 up", screen.contains("if (!moved && upChange != null)") && screen.contains("upChange.consume()"))
        assertTrue("扩展名确认弹窗已渲染", screen.contains("RenameExtensionConfirmDialog("))
        assertTrue("确认弹窗标题明确", screen.contains("更改文件扩展名？"))
        assertTrue("确认弹窗展示原/新扩展名对照", screen.contains("原扩展名") && screen.contains("新扩展名"))
        assertTrue("确认弹窗说明不会转换内容", screen.contains("不会转换文件内容"))
        assertTrue("确认按钮文案明确", screen.contains("仍要更改"))

        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue("行内标题位置换成 BasicTextField", pane.contains("private fun InlineRenameField("))
        assertTrue("原地输入框用 TextFieldState 避免整页逐字重组", pane.contains("state: TextFieldState"))
        assertTrue("原地输入框上屏后请求焦点并唤起输入法", pane.contains("focusRequester.requestFocus()") && pane.contains("keyboardController?.show()"))
        assertTrue("原地改名行点击不导航、长按不弹菜单", pane.contains("onClick = if (inlineRenameActive) ({}) else onClick") && pane.contains("if (inlineRenameActive) {\n            null"))
    }

    @Test
    fun `changed names use Xiaomi brand blue and reset on directory refresh`() {
        // 0.1.72 用户改口：变更后的名字改用小米品牌蓝 —— 直接走主题 primary（不是独立橙色令牌）。
        val theme = stripComments(read("src/main/kotlin/com/cufiles/theme/CuFilesColorSchemes.kt"))
        assertFalse("旧的橙色令牌必须删除", theme.contains("XiaomiBrandColor"))

        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue("标题色使用主题品牌蓝 primary", pane.contains("recentlyChanged && !inlineRenameActive -> colors.primary"))
        assertTrue("列表读取当前目录的变更名字", pane.contains("state.changedNames(slot, location)"))
        assertTrue("高亮按条目名匹配", pane.contains("recentlyChanged = entry.name in changedNames"))

        val state = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserState.kt"))
        assertTrue("提供 markChanged / changedNames", state.contains("fun markChanged(slot: Slot") && state.contains("fun changedNames(slot: Slot"))
        assertTrue("下拉刷新默认清除高亮", state.contains("fun refreshPane(slot: Slot, preserveHighlights: Boolean = false)"))
        assertTrue("操作后的自动重读保留高亮", state.contains("if (!preserveHighlights) clearChanged(slot)"))
        assertTrue("两栏刷新清除高亮", state.contains("fun refreshBoth(showHint: Boolean = false)") && state.contains("clearAllChanged()"))
        assertTrue("换目录清掉旧目录高亮", state.contains("if (pane.location != null && pane.location != target) clearChanged(slot)"))
        assertTrue("底栏新建也登记品牌色", state.contains("markChanged(slot, parent, setOf(created))"))

        val host = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/FileContextMenuHost.kt"))
        assertTrue("改名成功登记新名字", host.contains("onEntriesChanged(slot, directory, setOf(result.value.name))"))
        assertTrue("新建成功登记新名字", host.contains("onEntriesChanged(slot, parent, setOf(result.value.name))"))
        assertTrue("复制/移动成功登记目标名字", host.contains("onEntriesChanged(targetSlot, changedDir, setOf(changedName))"))
        val deleteBlock = host.substringAfter("fun deleteConfirmed(slot: Slot, entry: FileEntry)").substringBefore("fun rename(")
        assertFalse("删除不得登记高亮", deleteBlock.contains("onEntriesChanged"))
        val remember = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        assertTrue("操作回调使用保留高亮的刷新", remember.contains("state.refreshPane(slot, preserveHighlights = true)"))
    }
}
