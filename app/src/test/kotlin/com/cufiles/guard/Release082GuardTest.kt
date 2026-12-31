package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.82 守门：
 * 1. 传输详情弹窗（压缩包内文件复制出来时那个弹窗）：
 *    - 进度内容必须持续收到最新快照（修复「有时候显示进度、有时候停在正在统计 0B」的玻璃层快照陈旧）；
 *    - 左右边框位置固定（水平宽度恒定），只有上下垂直边框（高度）允许随内容变化；
 * 2. 压缩包内文件/文件夹拖到另一栏文件夹上时仍弹出两级目标面板，但只提供「复制到文件夹」
 *    与「复制到目标栏当前目录」两项（压缩包只读，不出现移动）；拖到空白区/文件行仍直接复制。
 */
class Release082GuardTest {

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
    fun `operation details let the properties sheet set the horizontal bounds`() {
        val panel = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        val content = panel.substringAfter("internal fun CuTransferDetailContent(").substringBefore("internal const val TransferDetailHoldMillis")
        assertTrue(content.contains("Modifier.fillMaxWidth().navigationBarsPadding()"))
        assertFalse(content.contains(".widthIn("))
        assertFalse(content.contains(".width("))
        assertFalse(panel.contains("transferDetailAnchorRect("))
    }

    @Test
    fun `glass transfer detail keeps receiving latest snapshot and show state`() {
        val panel = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        val surface = panel.substringAfter("internal fun CuTransferDetailSurface(")
            .substringBefore("internal fun CuTransferDetailContent(")
        assertTrue("表面层用 rememberUpdatedState 持有最新 snapshot", surface.contains("val latestSnapshot by rememberUpdatedState(snapshot)"))
        assertTrue("表面层用 rememberUpdatedState 持有最新 show", surface.contains("val latestShow by rememberUpdatedState(show)"))
        val glass = surface.substringAfter("CuGlassBottomSheet(").substringBefore("OverlayBottomSheet(")
        assertTrue("玻璃面板必须读取最新 show（关闭动画/显示态才会更新）", glass.contains("show = latestShow"))
        assertTrue("普通任务和压缩共用最新快照", glass.contains("body()") && surface.contains("latestSnapshot?.let { CuTransferDetailContent(snapshot = it)") && surface.contains("PackingBody(draft, state, latestSnapshot)"))
        assertFalse(
            "玻璃内容不得继续直接捕获首次组合的 snapshot",
            Regex("""CuTransferDetailContent\(\s*snapshot = snapshot,""").containsMatchIn(glass),
        )
    }

    @Test
    fun `archive entry dropped on folder opens copy only two level popup`() {
        val drag = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue("Overlay.DropChoice 需携带 copyOnly 标记", Regex("""val copyOnly: Boolean = false""").containsMatchIn(drag))
        assertTrue("openDropChoice 需接收 copyOnly", Regex("""fun openDropChoice\([\s\S]*?copyOnly: Boolean = false""").containsMatchIn(drag))
        assertTrue(
            "openDropChoice 需把 copyOnly 存入 DropChoice",
            Regex("""openDropChoice\([\s\S]*?copyOnly = copyOnly,[\s\S]*?selectionEntries = selectionEntries,""").containsMatchIn(drag),
        )

        val screen = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        val archiveBranch = screen.substringAfter("val archiveEntry = ArchivePaths.isVirtualPath(result.source.entry.path)")
            .substringBefore("// 无效位置")
        assertTrue(
            "压缩包内条目拖到文件夹上 ⇒ 仍弹两级目标面板且 copyOnly=true",
            Regex("""if \(result\.folderUnderFinger != null\)[\s\S]*?dragOverlay\.openDropChoice\([\s\S]*?folderUnderFinger = result\.folderUnderFinger,[\s\S]*?copyOnly = true,""")
                .containsMatchIn(archiveBranch),
        )
        assertTrue(
            "压缩包内条目拖到空白区/文件行 ⇒ 仍直接复制（不弹面板）",
            Regex("""else if \(staleDropTargetSnapshot\([\s\S]*?\)\s*\{\s*scope\.launch[\s\S]*?\}\s*else\s*\{\s*fileMenu\.startDropTransfer\([\s\S]*?move = false,""")
                .containsMatchIn(archiveBranch),
        )
        assertTrue("渲染层把 Overlay.DropChoice.copyOnly 传给 CuDropActionMenu", screen.contains("copyOnly = shown.copyOnly"))

        val menu = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuDropActionMenu.kt"))
        assertTrue("CuDropActionMenu 新增 copyOnly 参数", Regex("""copyOnly\s*:\s*Boolean\s*=\s*false""").containsMatchIn(menu))
        assertTrue("copyOnly 时当前目录组只保留复制项", Regex("""val currentDirItems = if \(copyOnly\)\s*\{\s*listOf\(currentDirCopy\)""").containsMatchIn(menu))
        assertTrue("copyOnly 时文件夹组只保留复制项", Regex("""val folderItems = if \(copyOnly\)\s*\{\s*listOf\(folderCopy\)""").containsMatchIn(menu))
        assertTrue("分组构造仍复用 CuContextMenuContent（不另写渲染）", menu.contains("CuContextMenuContent("))
    }
}
