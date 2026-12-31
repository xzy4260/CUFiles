package com.cufiles.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「设置页下拉走不走进玻璃浮层」的判据测试（1.4.0 用户第 ① 条返工）。
 *
 * ## 为什么这条判据必须被测试钉住
 *
 * 它决定的是**用户点开设置项之后看到什么**。三种失败模式都不会崩，但都很难查：
 *
 * - **该退化却没退化**：设备不支持 RuntimeShader（Android 12L 及以下）时仍然去组合
 *   `GlassDropdownPreference` —— 那条路径的玻璃采样跑在 AGSL shader 上（API 33 才有），
 *   在 `minSdk 24` 的工程里我们靠 `tools:overrideLibrary` 放行了 manifest 检查，
 *   **没有第二道防线**，只能靠这个闸门。
 * - **没有录制宿主却渲染玻璃浮层**：`GlassPopupSurface(backdrop = null)` 会走
 *   "不透明填充"分支 —— 观感是 1.3.0 那块实心弹层，却白多一次录制开销。
 * - **用户关掉却还开**：`GlassPreferences.enabled` 是这条动效唯一的逃生口。
 *
 * 判据做成纯函数就是为了这三条能在 JVM 上逐条断言，而不是靠实机截图"看起来没事"。
 */
class GlassDropdownTest {

    @Test
    fun `unavailable without a recording host`() {
        // 页面没提供 backdrop 宿主（或能力不足时 remember 返回 null）→ 必须退回原生弹层。
        assertFalse(glassDropdownAvailable(hasHost = false, capability = true))
    }

    @Test
    fun `unavailable when the capability gate is closed`() {
        // 设备不支持 / 用户关掉：不组合玻璃浮层。
        assertFalse(glassDropdownAvailable(hasHost = true, capability = false))
    }

    @Test
    fun `unavailable when nothing is satisfied`() {
        assertFalse(glassDropdownAvailable(hasHost = false, capability = false))
    }

    @Test
    fun `available only when both hold`() {
        // 唯一走玻璃浮层的组合。
        assertTrue(glassDropdownAvailable(hasHost = true, capability = true))
    }

    @Test
    fun `capability gate follows the shared glass predicate`() {
        // 判据必须与 `GlassSupport.isEnabled` 同源，不能在两处各写一套 SDK 比较。
        assertFalse(glassDropdownAvailable(hasHost = true, capability = GlassSupport.isEnabled(32, true)))
        assertTrue(glassDropdownAvailable(hasHost = true, capability = GlassSupport.isEnabled(36, true)))
        assertFalse(glassDropdownAvailable(hasHost = true, capability = GlassSupport.isEnabled(36, false)))
    }

    @Test
    fun `runtime shader floor is Android 13`() {
        // 玻璃浮层的采样是 AGSL（`android.graphics.RuntimeShader`，API 33）。
        // 这条断言防的是"有人把 33 改成 31 让更多设备走新路径"——
        // 那会在 Android 12 上拿到一个不采样的纯色块，比不做还糟。
        assertEquals(33, GlassSupport.RUNTIME_SHADER_MIN_SDK)
    }
}

/**
 * **源码结构守门**：设置页四个「点开有选项」的项必须全部走玻璃浮层，
 * 不许留一处旧的普通弹层（这正是用户骂的那件事复发的方式 —— 改了三处、漏了一处）。
 *
 * ## 为什么用源码扫描而不是 Compose 测试
 *
 * 本工程没有 `compose-ui-test` 依赖（也不打算为这一条引入），而"这四行点了会弹出
 * 什么组件"在运行时只能靠实机截图分辨 —— 那正是上一版漏掉的地方。
 * 直接断言源码里的**调用点计数**是唯一能在 JVM 上把这条需求钉死的办法。
 *
 * 扫描对象是 `src/main/kotlin` 下的真源码（`user.dir` 在单测里是 `app/`，
 * 与 `SettingsSubscriptionGuardTest` 同一口径）。为了防止"扫到 0 个文件就通过"，
 * 这里先断言至少读到 N 个文件、且文件里确实含有被断言的符号。
 */
class SettingsGlassDropdownGuardTest {

    private fun settingsSource(): String {
        val file = File("src/main/kotlin/com/cufiles/ui/settings/SettingsScreen.kt")
        assertTrue("找不到设置页源码：${file.absolutePath}", file.isFile)
        val text = file.readText()
        // 防"读到了空文件/读到了错的路径"：这四行标题文案必然存在。
        assertTrue("设置页源码里没有 settings_language", text.contains("R.string.settings_language"))
        assertTrue("设置页源码里没有 settings_theme", text.contains("R.string.settings_theme"))
        return text
    }

    @Test
    fun `all four dropdown rows use the glass preference`() {
        val text = settingsSource()
        // 四个：语言 / 风格 / 主题 / 文件名最大行数。
        assertEquals(
            "设置页应有 4 处 CuGlassDropdownPreference（语言 / 风格 / 主题 / 文件名行数）",
            4,
            Regex("CuGlassDropdownPreference\\(").findAll(text).count(),
        )
    }

    @Test
    fun `no row falls back to the plain overlay dropdown`() {
        val text = settingsSource()
        assertEquals(
            "设置页里不许再直接调用普通 OverlayDropdownPreference（退化成由 CuGlassDropdownPreference 内部处理）",
            0,
            Regex("(?<!CuGlass)[Oo]verlayDropdownPreference\\(").findAll(text).count(),
        )
    }

    @Test
    fun `every dropdown row is wired to the page backdrop host`() {
        val text = settingsSource()
        // 每一行都要显式传宿主，否则那一行会静默退化成普通弹层。
        assertEquals(
            "4 行下拉都要传 backdropHost = glassDropdownBackdrop",
            4,
            Regex("backdropHost = glassDropdownBackdrop").findAll(text).count(),
        )
        // 宿主本身必须从 glass 的按需录制层创建。
        assertTrue(
            "设置页必须用 rememberCuGlassDropdownBackdrop() 创建录制宿主",
            text.contains("rememberCuGlassDropdownBackdrop("),
        )
        // ⚠️ 1.7.1（用户第 ② 条）：底色必须显式等于本页的容器色。
        //
        // 录制层的 `backgroundColor` 是**不透明**的（它先铺一遍再录内容），所以
        // 只要它不等于 `Scaffold(containerColor = …)`，展开浮层就会把整页底色换掉
        // —— 这正是用户报的「背景不一致」。实测 1.7.0 是 (242,243,245) → (255,255,255)。
        //
        // 断言钉的是**绑定关系**（参数真的指向 `colors.background`），不是某个色值：
        // 换主题/换纯黑时两边一起变，这条永远成立。
        assertTrue(
            "录制层的 containerColor 必须等于本页 Scaffold 的容器色（colors.background）",
            Regex("rememberCuGlassDropdownBackdrop\\(containerColor = colors\\.background\\)")
                .containsMatchIn(text),
        )
        // 且真的挂到内容区上。
        assertTrue(
            "录制层必须挂到内容区（Modifier.cuGlassDropdownBackdrop）",
            text.contains(".cuGlassDropdownBackdrop(glassDropdownBackdrop)"),
        )
    }

    @Test
    fun `trigger rows stay plain list rows, not glass buttons`() {
        // 用户明确「不要按钮的玻璃遮罩」。触发项由 `GlassDropdownPreference` 内部的
        // `BasicComponent` 提供；设置页不许自己再套一层玻璃按钮/圆形遮罩。
        val text = settingsSource()
        listOf("GlassIconButton", "glassRoundSurface", "glassBarSurface").forEach { banned ->
            assertFalse(
                "设置页不应出现 $banned —— 触发项是普通列表行，不是玻璃按钮",
                text.contains(banned),
            )
        }
    }
}
