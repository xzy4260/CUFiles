package com.cufiles.guard

import com.cufiles.theme.CuCopyPathHintTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.70 守门：
 * - 复制路径提示的 L 范围收紧到紧贴笔图标（边缘只相隔 2..10dp）；
 * - 虚拟兜底文件夹 / 信息全无的文件夹不显示灰色小字，文件夹名垂直居中。
 */
class Release070GuardTest {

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
    fun `copy path hint L region is tightened to hug the pen within four dp`() {
        assertEquals("最小间隙仍是 2dp", 2f, CuCopyPathHintTokens.Gap.value, 0.01f)
        assertEquals("0.1.73 额外散布再收紧到 2dp ⇒ 提示边缘距图标最多 4dp", 2f, CuCopyPathHintTokens.NearGap.value, 0.01f)

        val tokens = stripComments(read("src/main/kotlin/com/cufiles/theme/CuToastTokens.kt"))
        assertFalse("旧的 128dp 左臂范围必须删除", tokens.contains("RegionLeft"))
        assertFalse("旧的 56dp 下臂范围必须删除", tokens.contains("RegionBottom"))

        val hint = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuCopyPathHint.kt"))
        assertTrue("落点必须读取 NearGap", hint.contains("t.NearGap.toPx()"))
        assertTrue("左臂 x 必须按图标左沿减 gap/宽度/nearGap 计算", hint.contains("leftMaxX - nearGapPx"))
        assertTrue("下臂 y 必须按图标底 + gap + nearGap 计算", hint.contains("anchor.bottom + gapPx + nearGapPx"))
        assertTrue("仍保持 L 形面积加权随机", hint.contains("leftArea") && hint.contains("bottomArea") && hint.contains("ra * totalArea"))
    }

    @Test
    fun `virtual fallback folders drop the gray subtitle and center their name`() {
        val entry = read("src/main/kotlin/com/cufiles/data/FileEntry.kt")
        assertTrue("FileEntry 必须新增 virtualFallback 标记（默认 false）", entry.contains("val virtualFallback: Boolean = false"))

        val repo = stripComments(read("src/main/kotlin/com/cufiles/data/HybridFileRepository.kt"))
        assertTrue("虚拟兜底条目必须设置 virtualFallback = true", repo.contains("virtualFallback = true"))

        val pane = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue("虚拟兜底条目不读取副标题（也就没有灰色小字）", pane.contains("if (entry.virtualFallback)"))
        assertTrue("空白副标题不得渲染空 Text 占据第二行", pane.contains("if (subtitle.isNotEmpty())"))
        val shell = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuCompactFileRow.kt"))
        assertTrue("行壳必须仍垂直居中（只有标题时文件夹名落在行正中）",
            shell.contains("verticalAlignment = Alignment.CenterVertically") &&
                shell.contains("verticalArrangement = Arrangement.Center"),
        )
    }
}
