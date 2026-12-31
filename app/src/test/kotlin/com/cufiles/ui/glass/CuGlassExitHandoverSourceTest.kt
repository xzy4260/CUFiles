package com.cufiles.ui.glass

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 0.1.55 长按悬窗退场交接的**源码级守门**。
 *
 * 这两类缺陷都是"时序/接线"型：纯 JVM 算不出帧时钟与绘制完成信号，
 * 而删掉一行 `await()` / 换回 `progress.value` 伪造后，现有行为测试也可能全绿。
 * 所以用源码断言钉住三个不可退化的结构：
 * 1. 退场弹簧必须等首帧绘制完成信号后再 `animateTo`；
 * 2. 面板测量必须走父链到完整面板节点，不能直接拿内容 Column 当外框；
 * 3. dismiss 必须先冻结快照，再清 `openFor`。
 */
class CuGlassExitHandoverSourceTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String =
        File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative").readText()

    @Test
    fun `exit spring waits for the first actual draw`() {
        val source = readSource("ui/glass/CuGlassExitGhost.kt")

        assertTrue(source.contains("val firstDrawSignal = remember { CompletableDeferred<Unit>() }"))
        assertTrue(source.contains("firstDrawSignal.await()"))
        assertTrue(source.contains("firstDrawSignal.complete(Unit)"))

        val awaitIndex = source.indexOf("firstDrawSignal.await()")
        val animateIndex = source.indexOf("progress.animateTo(1f, GlassMotion.transformBounds(false))", awaitIndex)
        assertTrue("animateTo must appear after firstDrawSignal.await()", awaitIndex >= 0 && animateIndex > awaitIndex)
    }

    @Test
    fun `panel outer rect is measured from the transformed panel node, not content column`() {
        val handover = readSource("ui/glass/CuGlassPanelHandover.kt")
        val menu = readSource("ui/components/CuContextMenu.kt")

        assertTrue(handover.contains("content.parentCoordinates"))
        assertTrue(handover.contains("contentRow.parentCoordinates"))
        assertTrue(handover.contains("panel.boundsInWindow()"))
        assertTrue(menu.contains("cuGlassPanelAncestorFromContentCoordinates(coordinates)"))
        assertTrue(menu.contains("onGlassPanelCoordinates"))
    }

    @Test
    fun `dismiss freezes the panel snapshot before clearing openFor`() {
        val host = readSource("ui/browser/FileContextMenuHost.kt")
        val dismissStart = host.indexOf("    fun dismiss() {")
        assertTrue(dismissStart >= 0)
        val dismissEnd = host.indexOf("    }", dismissStart)
        val body = host.substring(dismissStart, dismissEnd)

        val freezeIndex = body.indexOf("onBeforeDismiss?.invoke()")
        val clearIndex = body.indexOf("openFor = null")
        assertTrue("onBeforeDismiss must run before openFor = null", freezeIndex >= 0 && clearIndex > freezeIndex)
    }
}
