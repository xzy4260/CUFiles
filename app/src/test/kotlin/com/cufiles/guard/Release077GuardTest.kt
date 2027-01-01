package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.77 守门：
 * - 中间详情弹窗宽度固定，路径内缩，0.1.85 起高度随内容自然变化。
 * - 所有底部弹窗（CuDialog 家族：新建/排序/删除确认/扩展名确认/未知类型/属性/编辑器三弹窗）
 *   与网络存储长按动作底部面板统一使用 glass 组件（CuGlassDialog / CuGlassBottomSheet）。
 */
class Release077GuardTest {

    private fun repoRoot(): File {
        val cwd = File(System.getProperty("user.dir"))
        return listOf(cwd, File(cwd, "..")).firstOrNull {
            File(it, "app/src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt").isFile
        } ?: error("找不到仓库根目录")
    }

    private fun read(rel: String): String = File(repoRoot(), rel).readText()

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
    fun `transfer detail fields scroll and leave dismissal to the sheet`() {
        val panel = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        val content = panel.substringAfter("internal fun CuTransferDetailContent(").substringBefore("internal const val TransferDetailHoldMillis")
        assertTrue(content.contains(".heightIn(max = maxBodyHeight)"))
        assertTrue(content.contains("verticalScroll(rememberScrollState())"))
        assertTrue(content.contains("PropertyRow(\"来源\", op.fromPath)"))
        assertTrue(content.contains("PropertyRow(\"目标\", op.toPath)"))
        assertTrue(content.contains("PropertyRow(\"位置\", op.fromPath)"))
        assertFalse(content.contains("PropertyCloseButton("))
        assertTrue(panel.contains("onDismissRequest = onDismiss"))
        assertFalse(content.contains("Arrangement.SpaceBetween"))
    }

    @Test
    fun `all bottom dialogs and remote action sheet use glass components`() {
        val browser = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        assertFalse("BrowserScreen 不得再直接调用非 glass 的 CuDialog", browser.contains("CuDialog("))
        for (fn in listOf("LocalSwitchConfirmDialog(", "RenameExtensionConfirmDialog(", "PropertiesDialog(")) {
            val start = browser.indexOf("private fun $fn")
            assertTrue("找不到 $fn", start >= 0)
            val body = browser.substring(start, minOf(browser.length, start + 2600))
            assertTrue("$fn 必须使用 CuGlassDialog", body.contains("CuGlassDialog("))
            assertTrue("$fn 必须透传 onDismissFinished 播完退场", body.contains("onDismissFinished = onDismissFinished"))
        }
        val delete = browser.substringAfter("private fun DeleteConfirmDialog(").substringBefore("private fun RenameExtensionConfirmDialog(")
        assertTrue("删除确认复用压缩操作的 Glass 任务面板", delete.contains("CuTransferDetailSurface(") && delete.contains("DeleteBody(") && delete.contains("onDismissFinished = onDismissFinished"))
        assertTrue("删除确认与属性一样：显隐与目标分离", browser.contains("var deleteShow by remember") && browser.contains("onDismiss = { deleteShow = false }"))
        assertTrue("删除确认退场完成才清 deleteTarget", browser.contains("deleteTarget = null") && browser.contains("onDismissFinished = {\n                        deleteShow = false\n                        deleteTarget = null"))
        assertTrue("扩展名确认同样保留 pending 退场", browser.contains("var extensionConfirmShow by remember") && browser.contains("onDismiss = { extensionConfirmShow = false }"))
        val targets = stripComments(read("app/src/main/kotlin/com/cufiles/ui/open/FileActionSheet.kt"))
        assertTrue("打开与分享须等待两种 Miuix 面板退场", browser.contains("FileActionSheet(request)") &&
            targets.contains("CuGlassBottomSheet(") && targets.contains("OverlayBottomSheet(") &&
            targets.contains("onDismissed = ::dismissed") && targets.contains("onDismissFinished = ::dismissed"))

        val overlays = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/BrowserOverlays.kt"))
        assertFalse("BrowserOverlays 不得再直接调用 CuDialog", overlays.contains("CuDialog("))
        val newEntry = overlays.substringAfter("fun NewEntryDialog(").substringBefore("fun BrowserSearchBar(")
        assertTrue("新建弹窗走 CuGlassDialog 且带 onDismissFinished", newEntry.contains("CuGlassDialog(") && newEntry.contains("onDismissFinished: () -> Unit") && newEntry.contains("onDismissFinished = onDismissFinished"))
        val menu = stripComments(read("app/src/main/kotlin/com/cufiles/ui/glass/GlassMenu.kt"))
        val topBar = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/BrowserTopBar.kt"))
        assertFalse("排序应在三点菜单中完成", overlays.contains("fun SortDialog("))
        assertTrue("排序子菜单接入 Miuix 二级浮层", menu.contains("GlassSecondaryPopup(") && topBar.contains("children = sortItems"))

        val editor = stripComments(read("app/src/main/kotlin/com/cufiles/ui/editor/EditorScreen.kt"))
        assertFalse("编辑器底部弹窗不得再用 CuDialog", editor.contains("glass.CuDialog("))
        assertTrue("编辑器四个弹窗全部走 CuGlassDialog", Regex("""glass\.CuGlassDialog\(""").findAll(editor).count() == 4)

        val remote = stripComments(read("app/src/main/kotlin/com/cufiles/ui/remote/RemoteProtocolPicker.kt"))
        val sheetStart = remote.indexOf("fun BoxScope.RemoteStoreActionsSheet(")
        assertTrue("RemoteStoreActionsSheet 必须是 BoxScope 扩展（才能挂 glass 底部面板）", sheetStart >= 0)
        val sheet = remote.substring(sheetStart, remote.indexOf("private fun RemoteStoreActionsFallbackSheet("))
        assertTrue("网络存储动作面板优先使用 CuGlassBottomSheet", sheet.contains("CuGlassBottomSheet(") && sheet.contains("backdrop = host.backdrop"))
        assertTrue("仅无 glass 能力 / 无宿主时退回原 Dialog", sheet.contains("if (!useGlass)") && sheet.contains("RemoteStoreActionsFallbackSheet("))
        val fallback = remote.substringAfter("private fun RemoteStoreActionsFallbackSheet(").take(1200)
        assertTrue("退化路径仍保留原 Dialog 实现", fallback.contains("androidx.compose.ui.window.Dialog("))

        val host = stripComments(read("app/src/main/kotlin/com/cufiles/ui/remote/RemoteStoreHost.kt"))
        assertTrue("RemoteStoreHost 保留隐藏后的 actionTarget 以播退场", host.contains("var heldActionTarget by remember") && host.contains("val sheetTarget = actionTargetNow ?: heldActionTarget"))
        assertTrue("退场完成回调才清 heldActionTarget", host.contains("onDismissed = {") && host.contains("if (controller.actionTarget == null) heldActionTarget = null"))
    }
}
