package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.61 高刷新率 + 全应用顺滑优化的接线守门。
 *
 * 用户反馈「软件整体不够丝滑，完全没有发挥高帧屏幕应有的效果」。
 * 这里钉住五处结构性修复，防止以后被悄悄改回去：
 * 1. 两个 Activity 都显式请求当前分辨率的最高刷新率模式；
 * 2. 关于页着色器不再硬压 60fps；
 * 3. 选择器行去掉每行动画对象；
 * 4. 选择器去掉恒 0 的 `contentShift` 死动画；
 * 5. 侧栏分组头去掉恒等 `alpha = 1f` 的无意义图层；
 * 6. 发布包走非 debuggable release + R8，且沿用 debug 签名可覆盖升级。
 */
class HighRefreshAndSmoothnessGuardTest {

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

    @Test
    fun `both activities request the highest refresh mode for the current resolution`() {
        val main = stripComments(read("app/src/main/kotlin/com/cufiles/MainActivity.kt"))
        val picker = stripComments(
            read("app/src/main/kotlin/com/cufiles/ui/picker/CuFilePickerActivity.kt"),
        )
        assertTrue("MainActivity 必须调用 applyHighestRefreshRateMode()", main.contains("applyHighestRefreshRateMode()"))
        assertTrue("选择器 Activity 也必须调用 applyHighestRefreshRateMode()", picker.contains("applyHighestRefreshRateMode()"))
        assertTrue(
            "apply 必须在 setContent 之前调用（避免首帧按 60Hz 渲染后再切模式）",
            main.indexOf("applyHighestRefreshRateMode()") < main.indexOf("setContent {"),
        )
        assertTrue(
            "窗口属性必须写 preferredDisplayModeId 与 preferredRefreshRate 两项",
            main.contains("preferredDisplayModeId") && main.contains("preferredRefreshRate"),
        )
        assertTrue("模式选择必须走 RefreshRatePolicy.choose", main.contains("RefreshRatePolicy.choose"))
    }

    @Test
    fun `about shader frame loop no longer caps at 60fps`() {
        val src = stripComments(
            read("app/src/main/kotlin/com/cufiles/ui/settings/AboutEffectBackground.kt"),
        )
        assertFalse(
            "AboutEffectBackground 的 60fps 上限必须删除（高刷屏应逐帧推进）",
            src.contains("minimumDeltaNanos") || src.contains("1_000_000_000L / 60L"),
        )
        val loopStart = src.indexOf("animationJob = coroutineScope.launch")
        val loopEnd = src.indexOf("private fun stopAnimation", loopStart)
        assertTrue("找不到光效帧循环", loopStart >= 0 && loopEnd > loopStart)
        val loop = src.substring(loopStart, loopEnd)
        assertTrue("帧循环必须用 withFrameNanos", loop.contains("withFrameNanos"))
        assertTrue("每帧必须 invalidateDraw", loop.contains("invalidateDraw()"))
        assertFalse("帧循环不得再跳过帧", loop.contains("continue"))
    }

    @Test
    fun `picker row drops per row color and checkbox animations`() {
        val src = stripComments(read("app/src/main/kotlin/com/cufiles/ui/picker/PickerRow.kt"))
        val start = src.indexOf("fun PickerRow(")
        val end = src.indexOf("fun PickerParentRow(")
        assertTrue("找不到 PickerRow / PickerParentRow", start >= 0 && end > start)
        val row = src.substring(start, end)
        assertFalse("PickerRow 每行不得再有 animateColorAsState", row.contains("animateColorAsState"))
        assertFalse("PickerRow 每行不得再有 animateFloatAsState", row.contains("animateFloatAsState"))
        assertFalse("PickerRow 每行不得再有 unused checkboxScale", row.contains("checkboxScale"))
        assertFalse("PickerRow 不得为恒显示复选框挂 AnimatedVisibility", row.contains("AnimatedVisibility"))
        assertTrue("复选框应改为普通条件渲染", row.contains("if (showCheckbox)"))
    }

    @Test
    fun `picker pane drops the dead contentShift animation`() {
        val src = stripComments(read("app/src/main/kotlin/com/cufiles/ui/picker/PickerPane.kt"))
        assertFalse("PickerPane 不得再有恒 0 的 contentShift 动画", src.contains("contentShift"))
        assertFalse("PickerPane 不得再 import/使用 animateDpAsState", src.contains("animateDpAsState"))
    }

    @Test
    fun `sidebar group header drops the no-op alpha layer`() {
        val src = stripComments(read("app/src/main/kotlin/com/cufiles/ui/sidebar/SidebarScreen.kt") +
            read("app/src/main/kotlin/com/cufiles/ui/sidebar/SidebarNetwork.kt"))
        assertFalse(
            "分组头不得再挂 .graphicsLayer { alpha = 1f } 这种无意义图层",
            Regex("""\.graphicsLayer\s*\{\s*alpha\s*=\s*1f\s*}""").containsMatchIn(src),
        )
        // 有真实动画的箭头 layer 不能误删。
        assertTrue("箭头 rotationZ layer 必须保留", src.contains("graphicsLayer { rotationZ = chevronRotation }"))
    }

    @Test
    fun `release build is non debuggable optimized and upgrade compatible`() {
        val gradle = read("app/build.gradle.kts")
        val releaseStart = gradle.indexOf("        release {")
        val debugStart = gradle.indexOf("        debug {")
        assertTrue("找不到 release buildType", releaseStart >= 0 && debugStart > releaseStart)
        val release = gradle.substring(releaseStart, debugStart)
        assertTrue("release 必须开启 R8", release.contains("isMinifyEnabled = true"))
        assertTrue("release 必须开启资源收缩", release.contains("isShrinkResources = true"))
        assertTrue(
            "release 必须复用 debug 签名，保证与旧版本同证书可直接升级",
            release.contains("signingConfig = signingConfigs.getByName(\"debug\")"),
        )
        assertFalse("release 不得设为 debuggable（否则ART 不 AOT，高刷仍不顺滑）", release.contains("isDebuggable = true"))
    }
    @Test
    fun `directory push retains the old page past the visible slide without a full width exit`() {
        val motion = stripComments(read("app/src/main/kotlin/com/cufiles/ui/Motion.kt"))
        val retention = Regex("""DirectoryOldPageRetention\s*=\s*(\d+)""").find(motion)?.groupValues?.get(1)?.toIntOrNull()
        assertTrue("必须定义 DirectoryOldPageRetention（当前=$retention）", retention != null && retention > 300)
        assertTrue("必须保留 180ms 的可见推入时长", motion.contains("const val DirectoryPush = 180"))
        assertFalse("不得再有第二套全宽退场动画 directoryPushExit", motion.contains("directoryPushExit"))
        val host = stripComments(read("app/src/main/kotlin/com/cufiles/ui/DirectoryPushHost.kt"))
        assertTrue("可见转场只使用 Motion.directoryPush()", host.contains("animationSpec = Motion.directoryPush()"))
        assertTrue("旧页在可见推入结束后延迟卸载", host.contains("Motion.DirectoryOldPageRetention - Motion.DirectoryPush"))
        assertTrue("新页绘制在旧页之上（旧页先声明）", host.indexOf("outgoing?.let") in 0 until host.indexOf("key(current)"))
        val pane = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        val picker = stripComments(read("app/src/main/kotlin/com/cufiles/ui/picker/PickerPane.kt"))
        assertTrue("BrowserPane 必须走 DirectoryPushHost", pane.contains("DirectoryPushHost(") && pane.contains("forward = ::forwardTransition"))
        assertTrue("PickerPane 必须走 DirectoryPushHost", picker.contains("DirectoryPushHost(") && picker.contains("forward = ::pickerForwardTransition"))
        assertFalse("BrowserPane 的目录转场不得再走 AnimatedContent（避免中断路径产生另一套返回动画）", pane.contains("AnimatedContent"))
        assertFalse("PickerPane 的目录转场不得再走 AnimatedContent", picker.contains("AnimatedContent"))
    }

    @Test
    fun `directory enter keeps row composition out of the visible slide`() {
        val pane = stripComments(read("app/src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"))
        val picker = stripComments(read("app/src/main/kotlin/com/cufiles/ui/picker/PickerPane.kt"))
        val motion = stripComments(read("app/src/main/kotlin/com/cufiles/ui/Motion.kt"))
        for ((name, src) in listOf("BrowserPane" to pane, "PickerPane" to picker)) {
            assertTrue("$name 必须用 animatedLocation 作为目录推入目标", src.contains("target = animatedLocation"))
            assertTrue("$name 必须定义 directory enter grace", src.contains("Motion.DirectoryEnterGraceMillis"))
            assertTrue("$name 必须跟踪推入是否仍在进行", src.contains("var slideActive by remember"))
            assertTrue("$name 必须在推入途中暂缓放出真行", src.contains("suppressEntryReveal"))
        }
        assertTrue("宽限时长必须存在且 > 0", Regex("""DirectoryEnterGraceMillis\s*=\s*(\d+)L""").find(motion)?.groupValues?.get(1)?.toLongOrNull()?.let { it > 0 } == true)
        // Compose 1.13 的两个默认值都是 spring，省略参数仍然会启用动画。
        assertTrue("文件行显式关闭淡入", pane.contains("fadeInSpec = null"))
        assertTrue("文件行显式关闭淡出", pane.contains("fadeOutSpec = null"))
        assertTrue("仍保留 animateItem 的 placementSpec（补位动画不退化）", pane.contains("animateItem(") && pane.contains("placementSpec = Motion.itemEnter()"))
        assertTrue("文件夹大小统计必须延后到转场结束（DirectorySizeStartDelay）", pane.contains("delay(Motion.DirectorySizeStartDelay)"))
        val delay = Regex("""DirectorySizeStartDelay\s*=\s*(\d+)L""").find(motion)?.groupValues?.get(1)?.toLongOrNull()
        assertTrue("DirectorySizeStartDelay 必须晚于 180ms 转场（当前=$delay）", delay != null && delay > 180L)
    }

}
