package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.74 守门：
 * - 属性玻璃弹窗传入真实 root backdrop（不是 null）且容器色用 surfaceContainerHigh，
 *   深色下不会退回纯黑；
 * - 原地重命名输入框不再用 heightIn(min=30dp) 强制撑高导致文字贴顶、下方空一截，
 *   垂直间隙由单行文本自身 + 上下 2dp 内边距决定。
 */
class Release074GuardTest {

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
    fun `property glass dialog uses real backdrop and non black container color`() {
        val overlays = stripComments(read("src/main/kotlin/com/cufiles/ui/glass/GlassOverlays.kt"))
        val glassDialog = overlays.substringAfter("fun CuGlassDialog(")
            .substringBefore("fun BoxScope.CuBottomSheet(")
        assertTrue("取 root backdrop host", glassDialog.contains("val host = LocalCuGlassMenuBackdropHost.current"))
        assertTrue("无 host 时回退 CuDialog", glassDialog.contains("if (!isGlassFeatureEnabled() || host == null)"))
        assertTrue("请求/释放 backdrop 录制 token", glassDialog.contains("host.request(token)") && glassDialog.contains("host.release(token)"))
        assertTrue("GlassDialog 必须拿到真实 Backdrop（不是 null）", glassDialog.contains("backdrop = host.backdrop"))
        assertFalse("不得再传 backdrop = null", glassDialog.contains("backdrop = null"))
        assertTrue("容器色用 surfaceContainerHigh（深色 #262629 非纯黑）", glassDialog.contains("containerColor = colors.surfaceContainerHigh"))
    }

    @Test
    fun `inline rename field no longer forces tall min height that leaves extra bottom gap`() {
        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        val field = pane.substringAfter("private fun InlineRenameField(")
            .substringBefore("private fun LockedBadge(")
        assertFalse("不得再 heightIn(min = 30dp) 撑高输入框", field.contains(".heightIn("))
        assertTrue("上下只留 2dp 内边距", field.contains(".padding(horizontal = 3.dp, vertical = 2.dp)"))
        assertTrue("保留按文字实测宽度收缩", field.contains("(measuredTextDp + 6.dp).coerceIn(40.dp, maxWidth)"))
    }
}
