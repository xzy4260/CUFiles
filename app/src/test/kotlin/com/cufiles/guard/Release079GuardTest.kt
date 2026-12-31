package com.cufiles.guard

import com.cufiles.R
import com.cufiles.data.FileEntry
import com.cufiles.ui.components.fileTypeIconRes
import com.cufiles.ui.components.taskProgressFraction
import com.cufiles.ui.sidebar.storageUsageSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.79 守门：
 * - 任务面板进度不用不确定态循环动画，改用真实字节/百分比确定的进度条；
 * - Toast 背景去掉阴影；
 * - 侧边栏「设备存储」副标题改为「XX 已用，XX 可用」（StatFs 在 IO 线程读取）；
 * - 文件图标再审查：APK 用 Android 机器人，其它安装包用包装盒，网页地球、字体 A、数据库圆柱。
 */
class Release079GuardTest {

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

    private fun entry(name: String, mime: String? = null): FileEntry = FileEntry(
        id = name,
        name = name,
        path = "/tmp/$name",
        isDirectory = false,
        size = 1L,
        lastModified = 0L,
        hidden = false,
        mimeType = mime,
    )

    @Test
    fun `task progress bar is always deterministic and uses real bytes`() {
        assertEquals(0.5f, taskProgressFraction(bytesDone = 50L, bytesTotal = 100L, percent = 50), 0.001f)
        assertEquals(0.25f, taskProgressFraction(bytesDone = 1L, bytesTotal = 4L, percent = 99), 0.001f)
        assertEquals(1f, taskProgressFraction(bytesDone = 200L, bytesTotal = 100L, percent = 0), 0.001f)
        assertEquals(0f, taskProgressFraction(bytesDone = 0L, bytesTotal = -1L, percent = -1), 0.001f)
        assertEquals(0.42f, taskProgressFraction(bytesDone = 0L, bytesTotal = -1L, percent = 42), 0.001f)

        val task = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTaskStatusBar.kt"))
        assertTrue("任务面板必须用 taskProgressFraction", task.contains("taskProgressFraction("))
        assertTrue("CuTaskRow 进度条参数必须为确定态 progress: Float", task.contains("progress: Float"))
        assertTrue("行内进度条必须传确定态动画值 animatedProgress", task.contains("progress = animatedProgress"))
        assertFalse("不得再传 null 触发不确定态循环动画", task.contains("else null") || task.contains("progress = null"))
        assertFalse("不得再按 percent >= 0 才画真实进度", task.contains("if (percent >= 0) percent.coerceIn(0, 100) / 100f else null"))

        val detail = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuTransferDetailPanel.kt"))
        assertTrue("详情进度条同样映射为确定态 0f（未知/删除不再循环）", detail.contains("targetValue = (fraction ?: 0f)") && detail.contains("progress = animatedProgress"))

        val ft = stripComments(read("app/src/main/kotlin/com/cufiles/core/FileTransfer.kt"))
        assertTrue("FileTransfer 必须用计数 InputStream 上报真实字节进度", ft.contains("FilterInputStream(input)") && ft.contains("AtomicLong(0"))
        assertTrue("周期性 COPYING 进度必须带真实 bytesDone", ft.contains("PROGRESS_TICK_MILLIS") && ft.contains("bytesDone = doneBytes + done"))
    }

    @Test
    fun `toast card has no drop shadow`() {
        val toast = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuToast.kt"))
        assertFalse("Toast 不得再使用 dropShadow 背景阴影", toast.contains("dropShadow"))
        assertFalse("Toast 不得再构造 Shadow", toast.contains("Shadow("))
        val tokens = read("app/src/main/kotlin/com/cufiles/theme/CuToastTokens.kt")
        val toastTokens = tokens.substringAfter("object CuToastTokens").substringBefore("object CuCopyPathHintTokens")
        assertFalse("CuToastTokens 不再保留阴影令牌", toastTokens.contains("Shadow"))
    }

    @Test
    fun `sidebar device storage shows used and available instead of grey path`() {
        assertEquals("12GB 已用，4GB 可用", storageUsageSummary(
            totalBytes = 16L * 1024 * 1024 * 1024,
            availableBytes = 4L * 1024 * 1024 * 1024,
        ))
        assertEquals("0B 已用，100B 可用", storageUsageSummary(totalBytes = 100L, availableBytes = 200L))
        assertEquals("存储空间不可用", storageUsageSummary(totalBytes = 0L, availableBytes = 0L))

        val sidebar = stripComments(read("app/src/main/kotlin/com/cufiles/ui/sidebar/SidebarScreen.kt"))
        assertTrue("副标题必须改用 storageSummary", sidebar.contains("summary = storageSummary"))
        assertFalse("设备存储行不得再直接显示灰色 PRIMARY_STORAGE 路径", sidebar.contains("summary = Paths.PRIMARY_STORAGE"))
        assertTrue("StatFs 必须在 Dispatchers.IO 读取", sidebar.contains("StatFs(Paths.PRIMARY_STORAGE)") && sidebar.contains("withContext(Dispatchers.IO)"))
        assertTrue("必须调用容量摘要纯函数", sidebar.contains("storageUsageSummary(stat.totalBytes, stat.availableBytes)"))
    }

    @Test
    fun `file icons are audited with recognisable apk and custom special types`() {
        assertEquals(R.drawable.ic_file_android_package, fileTypeIconRes(entry("app.apk")))
        assertEquals(R.drawable.ic_file_android_package, fileTypeIconRes(entry("bundle.xapk")))
        assertEquals(R.drawable.ic_file_android_package, fileTypeIconRes(entry("split.apks")))
        assertEquals(R.drawable.ic_file_android_package, fileTypeIconRes(entry("release.aab")))
        assertEquals(R.drawable.ic_file_package, fileTypeIconRes(entry("app.ipa")))
        assertEquals(R.drawable.ic_file_package, fileTypeIconRes(entry("setup.exe")))
        assertEquals(R.drawable.ic_file_web, fileTypeIconRes(entry("index.html")))
        assertEquals(R.drawable.ic_file_font, fileTypeIconRes(entry("font.ttf")))
        assertEquals(R.drawable.ic_file_database, fileTypeIconRes(entry("data.sqlite")))
        assertNull("普通源码仍走 Miuix 符号", fileTypeIconRes(entry("main.kt")))
        assertNull("普通文档仍走 Miuix 符号", fileTypeIconRes(entry("doc.pdf")))
        assertNull("未知二进制 .bin 不再误用压缩包图标，回退通用文件符号", fileTypeIconRes(entry("disk.bin")))

        for (name in listOf(
            "ic_file_android_package.xml", "ic_file_package.xml",
            "ic_file_web.xml", "ic_file_font.xml", "ic_file_database.xml",
        )) {
            val f = File(repoRoot(), "app/src/main/res/drawable/$name")
            assertTrue("缺少专属图标资源 $name", f.isFile)
            val xml = f.readText()
            assertTrue("$name 必须是 vector drawable", xml.contains("<vector") && xml.contains("android:pathData="))
        }
        val cuIcons = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/CuIcons.kt"))
        assertTrue("代码/网页不再使用不直观的 ViewInDocumentViewer", !cuIcons.contains("FileKind.CODE -> MiuixIcons.Symbol.ViewInDocumentViewer"))
        assertTrue("代码用 HtmlViewer（</>）", cuIcons.contains("FileKind.CODE -> MiuixIcons.Symbol.HtmlViewer"))
        assertFalse("PACKAGE 回退不再用误像代码的 Install 符号", cuIcons.contains("FileKind.PACKAGE -> MiuixIcons.Symbol.Install"))
        val badge = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/AppIconBadge.kt"))
        assertTrue("列表图标优先 fileTypeIconRes", badge.contains("fileTypeIconRes(entry)") && badge.contains("painterResource(res)"))
        val drag = stripComments(read("app/src/main/kotlin/com/cufiles/ui/components/DragTileVisual.kt"))
        assertTrue("拖动副本同样支持专属资源图标", drag.contains("iconRes: Int? = null") && drag.contains("painterResource(iconRes)"))
        val host = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue("拖放宿主传入专属图标资源", host.contains("iconRes = com.cufiles.ui.components.fileTypeIconRes(entry)"))
    }
}
