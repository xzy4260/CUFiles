package com.cufiles.guard

import androidx.compose.ui.graphics.Color
import com.cufiles.theme.cuFilesDarkColorScheme
import com.cufiles.theme.cuFilesLightColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.72：
 * - 变更条目名的品牌色改为**小米品牌蓝**（主题 primary：#3482FF / 深色 #3D87FF），
 *   删除旧的橙色令牌；
 * - 原地重命名输入框宽度贴合输入文字（不再拉满整行），且保留内边距不贴字。
 */
class Release072GuardTest {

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
    fun `changed file names use Xiaomi brand blue from theme primary`() {
        assertEquals("浅色主题品牌蓝", Color(0xFF3482FF), cuFilesLightColorScheme().primary)
        assertEquals("深色主题品牌蓝", Color(0xFF3D87FF), cuFilesDarkColorScheme().primary)

        val theme = stripComments(read("src/main/kotlin/com/cufiles/theme/CuFilesColorSchemes.kt"))
        assertFalse("0.1.71 的小米橙令牌必须删除", theme.contains("XiaomiBrandColor"))
        assertFalse("不得残留橙色字面量", theme.contains("0xFFFF6900"))

        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue(
            "刚变更条目名必须用主题 primary（小米品牌蓝）",
            pane.contains("recentlyChanged && !inlineRenameActive -> colors.primary"),
        )
    }

    @Test
    fun `inline rename field hugs the text with breathing room instead of filling the row`() {
        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        val field = pane.substringAfter("private fun InlineRenameField(")
            .substringBefore("private fun LockedBadge(")
        val basic = field.substringAfter("BasicTextField(").substringBefore("textStyle = textStyle")
        assertFalse("BasicTextField 本身不得 fillMaxWidth 拉满整行", basic.contains(".fillMaxWidth()"))
        assertTrue("输入框宽度由实测文字宽决定", basic.contains(".width(fieldWidth)"))
        assertTrue("按当前文字实测宽度收缩输入框", field.contains("textMeasurer.measure(") && field.contains("measuredTextPx"))
        assertTrue("宽度 = 文字宽 + 左右各 3dp，最小 40dp 且不超过行宽", field.contains("(measuredTextDp + 6.dp).coerceIn(40.dp, maxWidth)"))
        assertTrue("边框只留很小空隙：左右 3dp / 上下 2dp", field.contains(".padding(horizontal = 3.dp, vertical = 2.dp)"))
        assertTrue("仍有圆角与主色描边", field.contains(".clip(RoundedCornerShape(6.dp))") && field.contains(".border(1.dp, colors.primary, RoundedCornerShape(6.dp))"))
    }
}
