package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.67 守门：轻墨 Toast 全面替换 + 顶栏复制路径专属小提示。
 */
class Release067GuardTest {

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
    fun `all app pages and editor use CuToast instead of library Snackbar or system Toast`() {
        val files = listOf(
            "src/main/kotlin/com/cufiles/ui/guide/FirstRun.kt",
            "src/main/kotlin/com/cufiles/ui/grant/GuideAccess.kt",
            "src/main/kotlin/com/cufiles/ui/settings/SettingsScreen.kt",
            "src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt",
            "src/main/kotlin/com/cufiles/ui/AppNavHost.kt",
        )
        files.forEach { rel ->
            val code = stripComments(read(rel))
            assertFalse("$rel 仍在使用库 SnackbarHostState", code.contains("SnackbarHostState"))
            assertFalse("$rel 仍在使用库 SnackbarHost", code.contains("SnackbarHost("))
            assertFalse("$rel 仍在使用 showSnackbar", code.contains("showSnackbar("))
            assertFalse("$rel 仍在使用系统 android.widget.Toast", code.contains("android.widget.Toast"))
            assertFalse("$rel 仍在使用 Toast.makeText", code.contains("Toast.makeText"))
        }
        listOf(
            "src/main/kotlin/com/cufiles/ui/guide/FirstRun.kt",
            "src/main/kotlin/com/cufiles/ui/settings/SettingsScreen.kt",
            "src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt",
        ).forEach { rel ->
            val code = stripComments(read(rel))
            assertTrue("$rel 必须挂 CuToastHost", code.contains("CuToastHost("))
            assertTrue("$rel 必须使用 CuToastHostState", code.contains("CuToastHostState()"))
        }
        val nav = stripComments(read("src/main/kotlin/com/cufiles/ui/AppNavHost.kt"))
        assertTrue("编辑器 / 启动提示必须走导航层 CuToastHost", nav.contains("CuToastHost("))
        assertTrue("导航层必须持有 appToastState", nav.contains("appToastState.showToast("))
    }

    @Test
    fun `toast visuals follow approved direction B with neutral gray action and frost position`() {
        val tokens = read("src/main/kotlin/com/cufiles/theme/CuToastTokens.kt")
        val toast = read("src/main/kotlin/com/cufiles/ui/components/CuToast.kt")
        assertTrue("方向 B：固定高 40dp", tokens.contains("val Height = 40.dp"))
        assertTrue("方向 B：20dp 圆角胶囊", tokens.contains("val Corner = 20.dp"))
        assertTrue("方向 B：最大宽 320dp", tokens.contains("val MaxWidth = 320.dp"))
        assertTrue("动作胶囊必须中性灰", tokens.contains("val ActionFill = Color(0x24FFFFFF)"))
        assertTrue("位置沿用霜纸：底栏上方 12dp", tokens.contains("val HostBottomPadding = 12.dp"))
        assertTrue("进/退场沿用轻墨设计稿", toast.contains("Motion.folme(damping = 0.9f, response = 0.28f)"))
        assertTrue("必须使用 GlassShape 连续超椭圆", toast.contains("GlassShape(t.Corner)"))
        assertTrue("必须支持中性灰动作胶囊", toast.contains("t.ActionFill"))
        assertTrue("退场只淡出 + 缩放，不缩高度", !toast.contains("shrinkVertically"))
        assertTrue("Toast 不得含品牌蓝动作文字", !toast.contains("ActionContent"))
    }

    @Test
    fun `top bar long press copy path uses dedicated small blue hint instead of toast`() {
        val topBar = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserTopBar.kt"))
        val browser = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        val hint = stripComments(read("src/main/kotlin/com/cufiles/ui/components/CuCopyPathHint.kt"))
        val tokens = read("src/main/kotlin/com/cufiles/theme/CuToastTokens.kt")

        assertTrue("笔图标长按回调必须带触发位置 Rect", topBar.contains("onCopyPath: ((Rect) -> Unit)? = null"))
        assertTrue("必须采集笔图标 window 矩形", topBar.contains("penBounds = it.boundsInWindow()"))
        assertTrue("长按必须把触发位置传给宿主", topBar.contains("copy(penBounds)"))

        assertTrue("复制路径回调必须显示专属小提示", browser.contains("copyPathHintState.show(anchor)"))
        assertTrue("复制路径必须挂载专属提示宿主", browser.contains("CuCopyPathHintHost(state = copyPathHintState)"))
        val copyBlockStart = browser.indexOf("onCopyPath = { anchor ->")
        assertTrue("找不到复制路径回调", copyBlockStart >= 0)
        val copyBlockEnd = browser.indexOf("onMenuAction =", copyBlockStart)
        val copyBlock = browser.substring(copyBlockStart, if (copyBlockEnd > copyBlockStart) copyBlockEnd else browser.length)
        assertFalse("顶栏复制路径不得再发 Toast", copyBlock.contains("showToast("))

        assertTrue("专属提示文案必须是已复制文件路径", tokens.contains("const val Text = \"已复制文件路径\""))
        assertTrue("专属提示必须是蓝底白字", tokens.contains("val Background = Color(0xFF2568E6)") && tokens.contains("val Content = Color(0xFFFFFFFF)"))
        assertTrue("专属提示必须圆角且明显小于 Toast", tokens.contains("val Corner = 12.dp") && tokens.contains("val Height = 24.dp"))
        assertTrue("专属提示必须在触发位置附近随机落点", hint.contains("cuCopyPathHintPosition(") && hint.contains("randomA") && hint.contains("randomB") && hint.contains("randomC"))
        assertTrue("专属提示必须以 Popup 显示且不抢焦点", hint.contains("PopupProperties(") && hint.contains("focusable = false"))
        assertTrue("专属提示必须短时自动消失", hint.contains("delay(t.VisibleMillis)") && hint.contains("state.dismiss(hint.id)"))
    }

    @Test
    fun `copy path hint state is mounted after sidebar and overlays`() {
        val browser = stripComments(read("src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"))
        val hostIdx = browser.indexOf("CuCopyPathHintHost(state = copyPathHintState)")
        val tempIdx = browser.indexOf("TemporaryConnectDialog(")
        val sidebarIdx = browser.indexOf("CuSidebar(")
        assertTrue("找不到 CuCopyPathHintHost", hostIdx >= 0)
        assertTrue("小提示宿主必须在侧栏与临时连接浮层之后声明（画在最上层）", hostIdx > sidebarIdx && hostIdx > tempIdx)
    }
}
