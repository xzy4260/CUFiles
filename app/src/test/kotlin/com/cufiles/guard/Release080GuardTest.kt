package com.cufiles.guard

import com.cufiles.ui.components.taskProgressLabel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.80 守门：
 * - 进度条必须丝滑：数据层 32ms 原始字节采样（不再只在整数百分比变化时上报），
 *   UI 用 LinearEasing 的 animateFloatAsState 补间（任务面板 + 详情弹窗）；
 * - 任务面板状态文案和详情弹窗都不再显示数字百分比。
 */
class Release080GuardTest {

    private fun repoRoot(): File {
        val cwd = File(System.getProperty("user.dir"))
        return listOf(cwd, File(cwd, "..")).firstOrNull {
            File(it, "app/src/main/kotlin/com/cufiles/core/FileTransfer.kt").isFile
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
    fun `progress updates use 32ms raw bytes and smooth linear animation`() {
        val ft = stripComments(read("app/src/main/kotlin/com/cufiles/core/FileTransfer.kt"))
        assertTrue("tick 必须收紧到 32ms（约 30fps）", ft.contains("const val PROGRESS_TICK_MILLIS: Long = 32L"))
        assertTrue("按原始字节变化上报（不再看整数百分比）", ft.contains("var lastDone = -1L") && ft.contains("done == lastDone") && !ft.contains("lastPercent"))

        val task = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        assertTrue("任务面板进度条用 animateFloatAsState 补间", task.contains("animateFloatAsState(") && task.contains("label = \"taskProgress\""))
        assertTrue("任务补间为 140ms 线性（无弹簧抖动）", task.contains("ProgressAnimationMillis: Int = 140") && task.contains("easing = LinearEasing"))
        assertTrue("任务进度条消费补间值 animatedProgress", task.contains("progress = animatedProgress"))

        val detail = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        assertTrue("详情弹窗进度条用 animateFloatAsState 补间", detail.contains("animateFloatAsState(") && detail.contains("label = \"transferDetailProgress\""))
        assertTrue("详情补间为 140ms 线性", detail.contains("ProgressAnimationMillis: Int = 140") && detail.contains("easing = LinearEasing"))
        assertTrue("详情进度条消费补间值 animatedProgress", detail.contains("progress = animatedProgress"))
    }

    @Test
    fun `neither task status nor transfer detail shows numeric percentage`() {
        assertFalse("taskProgressLabel 任意输入都不得出现 %", taskProgressLabel("正在复制", "big.bin").contains("%"))
        assertFalse("taskProgressLabel 无文件名也不得出现 %", taskProgressLabel("正在统计", "").contains("%"))
        assertFalse("详情标题/进度区不得包含 PercentChip 或 percentText", run {
            val detail = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
            val content = detail.substringAfter("internal fun CuTransferDetailContent(")
                .substringBefore("internal const val TransferDetailHoldMillis")
            content.contains("percentText") || content.contains("PercentChip") ||
                content.contains("transferDetailPercentText") || content.contains("%")
        })
        val task = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        val labelFn = task.substringAfter("internal fun taskProgressLabel(").substringBefore("internal fun taskProgressFraction(")
        assertFalse("taskProgressLabel 不得拼接 \"\$percent%\"", labelFn.contains("%"))
        assertTrue("taskProgressLabel 只保留阶段 + 当前文件名", labelFn.contains("\"\$phase · \$currentName\""))
    }
}
