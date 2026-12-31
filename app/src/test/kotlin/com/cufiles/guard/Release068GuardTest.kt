package com.cufiles.guard

import com.cufiles.theme.CuCopyPathHintTokens
import com.cufiles.ui.Dimens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.68 守门：面包屑文字间隙、复制路径小提示、任务管理器原按钮隐藏、信息栏再压矮。
 */
class Release068GuardTest {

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
    fun `breadcrumb visual gap is reduced to a pinch while text size is untouched`() {
        val top = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserTopBar.kt"))
        assertTrue(
            "面包屑段内边距必须收至 3dp（只留一捏捏）",
            Regex("""BreadcrumbItemPadding\s*=\s*3\.dp""").containsMatchIn(top),
        )
        val sepStart = top.indexOf("CuSymbols.chevronForward")
        assertTrue("找不到面包屑分隔符", sepStart >= 0)
        val sepEnd = top.indexOf(')', top.indexOf("tint =", sepStart)).let { if (it > 0) it else sepStart + 700 }
        val sep = top.substring(sepStart, minOf(sepEnd + 1, top.length))
        assertTrue("分隔符必须缩到 8dp", sep.contains("size = 8.dp"))
        assertFalse("分隔符两侧不得再加 padding（会重新撑大间隙）", sep.contains("padding(horizontal = 2.dp)"))
        assertTrue("面包屑文字仍是正文 body2（不缩小）", top.contains("fontSize = MiuixTheme.textStyles.body2.fontSize"))
    }

    @Test
    fun `copy path hint is smaller and rounder`() {
        assertEquals("小提示必须缩到 24dp 高", 24f, CuCopyPathHintTokens.Height.value, 0.01f)
        assertEquals("圆角必须更圆（24dp 高配 12dp 圆角 = 胶囊）", 12f, CuCopyPathHintTokens.Corner.value, 0.01f)
        assertEquals("与笔图标的距离必须只有 2dp", 2f, CuCopyPathHintTokens.Gap.value, 0.01f)
        assertEquals("字号缩小到 11sp", 11f, CuCopyPathHintTokens.TextSize.value, 0.01f)

        val hint = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuCopyPathHint.kt"))
        assertTrue("必须继续用非焦点 Popup", hint.contains("focusable = false"))
    }

    @Test
    fun `task status visible row itself is the glass anchor so it hides like the three dot`() {
        val task = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        val funIdx = task.indexOf("fun CuTaskStatusBar")
        val rowIdx = task.indexOf("Row(", funIdx)
        val anchorIdx = task.indexOf("cuGlassPopupAnchorFixed", rowIdx)
        assertTrue("找不到任务状态栏的可见 Row", rowIdx >= 0)
        assertTrue(
            "锚点必须直接挂在显示「✓ 空闲」的 Row 上（库展开时才会把原按钮隐藏）",
            anchorIdx > rowIdx,
        )
        assertFalse(
            "不得再有独立的 CuTaskPanelAnchor 代理 —— 它被 contentHidden 后 Row 仍然可见，就是本次缺陷",
            task.contains("CuTaskPanelAnchor("),
        )
        assertFalse("不得再使用 matchParentSize 的独立锚点代理", task.contains("matchParentSize"))
        assertTrue("固定锚点仍须 floating=true（0.1.66 契约）", task.contains("cuGlassPopupAnchorFixed("))
        assertTrue("任务面板仍须传 anchorAlpha = 0f", task.contains("anchorAlpha = 0f"))
    }

    @Test
    fun `info bar is shorter without shrinking either side text`() {
        assertEquals("信息栏整体高度必须进一步缩短", 16f, Dimens.infoBarHeight.value, 0.01f)
        assertEquals("任务块垂直内边距归零（不再额外占高）", 0f, Dimens.infoBarTaskVerticalPadding.value, 0.01f)
        assertEquals("左侧计数文字字号不得缩小", 10f, Dimens.infoBarFontSize.value, 0.01f)
        assertTrue("任务文案仍须用 footnote2（11sp）", Dimens.infoBarTaskIconSize.value <= 14f)

        val task = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        assertTrue(
            "任务文案字号必须仍是 footnote2（不得为了压高而缩小文字）",
            Regex("""taskStatusLabel\(count\)[\s\S]{0,120}?footnote2""").containsMatchIn(task),
        )
        val info = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/InfoBar.kt"))
        assertTrue("InfoBarRow 必须继续读 Dimens.infoBarHeight", info.contains("height(Dimens.infoBarHeight)"))
    }
}
