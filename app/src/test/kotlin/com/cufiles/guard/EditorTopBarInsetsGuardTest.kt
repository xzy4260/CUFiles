package com.cufiles.guard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 编辑器顶栏必须避让系统栏（0.1.27 t36，验收阻断 N5 / N4 的根因）。
 *
 * ## 实测
 *
 * `enableEdgeToEdge()` 下 `EditorScreen` 的根 `Column` 没有 `windowInsetsPadding`：
 * 顶栏画在 y∈[11,137]，而状态栏 inset=136 ⇒ 「保存 / 返回 / 撤销 / 查找」全部压在状态栏底下。
 * `uiautomator` 能看到节点（`clickable=true enabled=true`），但点中心落在状态栏窗口 ⇒
 * Compose **收不到点击** ⇒ `controller.save()` 根本没被调用 ⇒ 不写盘、零日志、零提示（N5）；
 * 顶栏返回按钮同一根因（N4）。
 *
 * ## 判据（源码级）
 *
 * `ui/editor/EditorScreen.kt` 的根布局必须同时引用 `WindowInsets.systemBars` 与
 * `windowInsetsPadding`（或等价的 `systemBarsPadding`）。
 *
 * ## 反例验证
 *
 * 把根 `Column` 的 `.windowInsetsPadding(WindowInsets.systemBars)` 删掉 ⇒ 本测试变红。
 */
class EditorTopBarInsetsGuardTest {

    @Test
    fun `editor screen pads the system bars so the top bar is not under the status bar`() {
        val src = source("ui/editor/EditorScreen.kt")
        val body = src.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("//.*"), "")
        val pads = "windowInsetsPadding" in body || "systemBarsPadding" in body || "safeDrawingPadding" in body
        val usesSystemBars = "WindowInsets.systemBars" in body || "safeDrawing" in body
        assertTrue(
            "EditorScreen 根布局必须用 windowInsetsPadding/systemBarsPadding 避让系统栏（N5：保存按钮压在状态栏底下收不到点击）",
            pads,
        )
        assertTrue("避让的 inset 必须是 WindowInsets.systemBars（或 safeDrawing），否则顶栏仍会在状态栏下", usesSystemBars)
    }

    private fun source(rel: String): String {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val roots = listOf(File(cwd, "app/src/main/kotlin"), File(cwd, "src/main/kotlin"))
        val root = roots.firstOrNull { it.isDirectory }
        assertTrue("找不到 app/src/main/kotlin（user.dir=${cwd.absolutePath}）", root != null)
        val f = File(root, "com/cufiles/$rel")
        assertTrue("找不到 $rel", f.isFile)
        return f.readText()
    }
}
