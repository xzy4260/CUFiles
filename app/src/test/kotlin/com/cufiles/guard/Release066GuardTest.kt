package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.66 用户三条反馈的源码级守门。
 *
 * 1. 授权链 / Android/data / 锁图标 / /storage/emulated 转圈；
 * 2. 三点与加号恢复原有形变动画（不是删动画）；
 * 3. 任务管理器点击动画恢复（固定控件锚点与几何联动透明度）。
 *
 * 这里只钉结构上的「不可退化」；行为由 HybridReadChainTest / BrowserStateTest /
 * RemoteProcessWaitTest / GlassMenuTest 等单测覆盖。
 */
class Release066GuardTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun read(relative: String): String {
        val f = File(repoRoot, relative)
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    private fun source(relative: String): String =
        stripComments(read("app/src/main/kotlin/com/cufiles/$relative"))

    @Test
    fun `privileged shell cancellation probe reports cancelled not active`() {
        val transport = source("data/ShellTransport.kt")
        assertTrue(
            "取消探针必须返回「已取消」（job inactive == true），否则每条 Shizuku/Root 命令刚 newProcess 就被杀",
            Regex("""job\?\.isActive\s*==\s*false""").containsMatchIn(transport),
        )
        assertFalse(
            "取消探针不得再返回「仍活跃」（0.1.65 及以前的取反 bug）",
            Regex("""job\?\.isActive\s*!=\s*false""").containsMatchIn(transport),
        )
        assertTrue("所有 ShellTransport 调用点都改走 cancelledCheck()", transport.contains("cancelledCheck()"))
    }

    @Test
    fun `browser state settles repository internal cancellation`() {
        val state = source("ui/browser/BrowserState.kt")
        assertTrue("safeList 必须检查调用方是否仍存活", state.contains("currentCoroutineContext().isActive"))
        assertTrue("仓库内部取消必须落成失败而不是冒泡", state.contains("读取被内部取消"))
        assertTrue("Hybrid 容器超时也必须捕获内部 CancellationException", source("data/HybridFileRepository.kt").contains("读取被取消"))
    }

    @Test
    fun `hybrid chain tries pending shizuku and hides lock when fallback can read`() {
        val repo = source("data/HybridFileRepository.kt")
        assertTrue("Pending 的 Shizuku 级别必须真的尝试而不是跳过", repo.contains("Shizuku 尚在连接"))
        assertTrue("列表成功后必须回写生效可读性（锁图标）", repo.contains("decorateEffectiveReadability("))
        assertTrue("Android/data 子树在有特权通道时可读", repo.contains("StoragePaths.isRestrictedAndroidPath(entry.path)"))
        val factory = source("data/BrowserRepositoryFactory.kt")
        assertTrue("binder 已通但结论未明时必须映射为 Pending 而不是 Unknown", factory.contains("if (!detail.explicit) return ShizukuAccess.Pending"))
        val grant = source("core/GrantStrategies.kt")
        assertTrue("Shizuku probe 必须带 attachPending", grant.contains("attachPending = attachPending"))
    }

    @Test
    fun `fixed trigger anchors keep the full button size for the icon morph`() {
        val menu = source("ui/glass/GlassMenu.kt")
        assertTrue("三点触发锚点必须是完整触达盒 floating=true", Regex("""cornerRadius\s*=\s*size\s*/\s*2""").containsMatchIn(menu))
        assertFalse("禁止退回 1dp 空锚点（会放大图标副本数百倍）", menu.contains("GlassMenuFixedAnchorStartSize"))
        assertTrue("三点面板必须传 anchorAlpha=0f 修透明", Regex("""anchorAlpha\s*=\s*0f""").containsMatchIn(menu))
        assertTrue("三点菜单必须恢复 anchorContent 图标副本", menu.contains("LocalContentColor provides iconColor"))
        assertTrue("CuGlassMorphPanel 必须暴露 anchorAlpha", Regex("""anchorAlpha\s*:\s*Float\s*=\s*1f""").containsMatchIn(menu))
        val picker = source("ui/remote/RemoteProtocolPicker.kt")
        assertTrue("加号 anchorContent 必须恢复", picker.contains("MiuixIcons.Symbol.Add"))
        assertTrue("加号面板必须传 anchorAlpha=0f", picker.contains("anchorAlpha = 0f"))
    }

    @Test
    fun `row level anchor proxy stays floating false and task panel uses fixed anchor`() {
        val proxy = source("ui/glass/CuGlassAnchorProxy.kt")
        val rowStart = proxy.indexOf("fun Modifier.cuGlassPopupAnchorProxy(")
        val fixedStart = proxy.indexOf("fun Modifier.cuGlassPopupAnchorFixed(")
        assertTrue("行级代理与固定锚点必须分开定义", rowStart >= 0 && fixedStart > rowStart)
        val rowBlock = proxy.substring(rowStart, fixedStart)
        assertTrue("行级 CuGlassAnchorProxy 必须保持 floating = false", Regex("""floating\s*=\s*false""").containsMatchIn(rowBlock))
        val fixedBlock = proxy.substring(fixedStart)
        assertTrue("固定锚点必须 floating = true", Regex("""floating\s*=\s*true""").containsMatchIn(fixedBlock))
        val task = source("ui/components/CuTaskStatusBar.kt")
        assertTrue("任务状态条必须使用固定锚点", task.contains("cuGlassPopupAnchorFixed("))
        assertTrue("任务状态条锚点必须跟随 Row 的水平内边距", Regex("""offset\(x\s*=\s*TaskStatusMetrics\.HorizontalPadding\)""").containsMatchIn(task))
        assertTrue("任务面板必须传 anchorAlpha = 0f", task.contains("anchorAlpha = 0f"))
    }
}
