package com.cufiles.guard

import com.cufiles.theme.CuCopyPathHintTokens
import com.cufiles.ui.Motion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.69 守门：
 * - 底部网络存储面板退出不再停顿；
 * - 信息栏所有数字变更向上滑动；
 * - 复制路径小提示在笔图标左/下 L 形范围内完全随机；
 * - `/storage` 失败显示 emulated、`/storage/emulated` 失败显示 0。
 */
class Release069GuardTest {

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
    fun `network sheet exit cuts off the spring tail instead of stalling at the bottom`() {
        assertEquals("退出提前收尾阈值必须是 0.02f", 0.02f, Motion.SheetSlideExitCutoff, 0.0001f)
        val sheet = stripComments(read("src/main/kotlin/com/cufiles/ui/glass/CuSheetPopup.kt"))
        assertTrue("退出必须使用 sheetSlideExitProgress()", sheet.contains("Motion.sheetSlideExitProgress()"))
        assertTrue("进入仍保留 miuix 原弹簧（sheetSlideProgress）", sheet.contains("Motion.sheetSlideProgress()"))
        assertTrue("退出进度必须把 [0.02,1] 映射回 [0,1]", sheet.contains("Motion.SheetSlideExitCutoff"))
        assertTrue("退出收尾后必须 snap 到 0 再卸载", sheet.contains("progress.snapTo(0f)"))
        assertTrue("退出动画完成后必须卸载组合", sheet.contains("composed = false"))
    }

    @Test
    fun `all info bar numbers slide upward when changed`() {
        val rolling = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuRollingText.kt"))
        assertTrue("新值必须从下方滑入", rolling.contains("slideInVertically") && rolling.contains("initialOffsetY = { height -> height }"))
        assertTrue("旧值必须向上滑出", rolling.contains("slideOutVertically") && rolling.contains("targetOffsetY = { height -> -height }"))
        assertTrue("必须裁在自身矩形内并平滑宽度", rolling.contains("SizeTransform(clip = true)"))

        val info = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/InfoBar.kt"))
        assertTrue("文件夹数必须走 CuRollingText", info.contains("text = folder.toString()"))
        assertTrue("文件数必须走 CuRollingText", info.contains("text = file.toString()"))
        assertTrue("目录大小（含数字）必须走 CuRollingText", info.contains("text = sizeText"))
        assertTrue("标签必须保持静态（不参与滚动）", info.contains("text = \"文件夹 \"") && info.contains("text = \"目录大小 \""))

        val task = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        assertTrue("任务数 N 必须走 CuRollingText", task.contains("text = if (count > 0) count.toString() else taskLabel"))
        assertTrue("运行标签必须静态", task.contains("text = \"运行 \""))
    }

    @Test
    fun `copy path hint remains uniformly random inside the left-bottom L region`() {
        assertEquals(2f, CuCopyPathHintTokens.NearGap.value, 0.01f)
        assertEquals(2f, CuCopyPathHintTokens.Gap.value, 0.01f)

        val hint = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuCopyPathHint.kt"))
        assertFalse("不得再保留固定方向枚举", hint.contains("enum class CuCopyPathHintSide"))
        assertTrue("必须定义左臂与下臂两个矩形", hint.contains("leftArea") && hint.contains("bottomArea"))
        assertTrue("必须按面积加权选择两臂", hint.contains("ra * totalArea") && hint.contains("pick < leftArea"))
        assertTrue("区域内必须用两个随机数均匀取 X/Y", hint.contains("rb * leftW") && hint.contains("rc * leftH") && hint.contains("rb * bottomW"))
        assertTrue("不得越过笔图标右沿（无右方落点）", hint.contains("anchor.right - popupSize.width"))
        assertTrue("状态必须保存三个独立随机数", hint.contains("randomA") && hint.contains("randomB") && hint.contains("randomC"))
    }

    @Test
    fun `storage and emulated failures expose navigable virtual child folders`() {
        val paths = stripComments(read("src/main/kotlin/com/cufiles/data/StoragePaths.kt"))
        assertTrue("必须定义 /storage -> emulated 映射", paths.contains("\"/storage/emulated\" -> \"0\"") && paths.contains("STORAGE_ROOT -> \"emulated\""))
        val hybrid = stripComments(read("src/main/kotlin/com/cufiles/data/HybridFileRepository.kt"))
        assertTrue("必须按虚拟子文件夹名兜底", hybrid.contains("StoragePaths.storageVirtualChildName") && hybrid.contains("StoragePaths.storageVirtualChildPath"))
        assertTrue("必须注入可点目录 FileEntry（isDirectory = true, readable = true）", hybrid.contains("isDirectory = true") && hybrid.contains("readable = true"))
        assertTrue("容器全链失败或空列表都必须兜底", hybrid.contains("result.isFailure || result.valueOrNull.isNullOrEmpty()"))
        assertTrue("兜底必须包含 emulated/0 路径解析", hybrid.contains("fallbackChildPath"))
    }
}
