package com.cufiles.ui.glass

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 三点按钮「走 glass 面板 / 退回原生弹出层」的判据测试。
 *
 * ## 为什么这条判据必须被测试钉住
 *
 * 它决定的是**用户点下三点之后看到什么**。三种失败模式都不会崩、但都很难查：
 *
 * - **该退化却没退化**：设备不支持 RuntimeShader（Android 12L 及以下）时仍然去组合
 *   Miuix 的 glass 面板 —— 那条路径读 `android.graphics.RuntimeShader`（API 33 才有），
 *   在 `minSdk 24` 的工程里我们靠 `tools:overrideLibrary` 放行了 manifest 检查，
 *   **没有第二道防线**，只能靠这个闸门。
 * - **没有宿主却渲染面板**：`GlassIconDropdownMenu` 按 window 坐标绝对定位，宿主只有
 *   顶栏那么高时面板会被裁成一个 44dp 方块 —— 比"干脆不做玻璃"更糟。
 * - **用户关掉却还开**：`GlassPreferences.enabled` 是这条新动效唯一的逃生口
 *   （0.5.0 刚做过性能优化，用户需要一条自己的退路）。
 *
 * 判据做成纯函数就是为了这三条能在 JVM 上逐条断言，而不是靠实机截图"看起来没事"。
 */
class GlassMenuTest {
    @Test fun `a repeated trigger tap cannot select a row moving over it`() {
        val guard = PopupTapGuard()
        val point = Offset(500f, 200f)
        assertFalse(guard.down(point, 100, 18f))
        guard.up(122)
        guard.opened()
        for (i in 1..20) {
            assertTrue(guard.down(point + Offset(7f, -4f), 123L + i * 42, 18f))
            guard.up(136L + i * 42)
        }
        assertFalse(guard.down(point, 1300, 18f))
    }

    @Test fun `ordinary taps and a deliberate choice away from the anchor remain immediate`() {
        val guard = PopupTapGuard()
        val point = Offset(60f, 80f)
        assertFalse(guard.down(point, 100, 8f))
        guard.up(115)
        assertFalse(guard.down(point, 130, 8f))
        guard.up(145)
        guard.opened()
        assertFalse(guard.down(Offset(62f, 124f), 163, 8f))
        guard.up(179)
        assertFalse(guard.down(point, 203, 8f))
    }

    @Test
    fun `unavailable without a host`() {
        // 没有 root 宿主时，即使能力与偏好都允许，也必须退回原生弹出层。
        assertFalse(glassMenuAvailable(hasHost = false, capability = true))
    }

    @Test
    fun `unavailable when the capability gate is closed`() {
        // 设备不支持 / 用户关掉：glass 面板不组合。
        assertFalse(glassMenuAvailable(hasHost = true, capability = false))
    }

    @Test
    fun `unavailable when nothing is satisfied`() {
        assertFalse(glassMenuAvailable(hasHost = false, capability = false))
    }

    @Test
    fun `available only when both hold`() {
        // 唯一走 glass 面板的组合。
        assertTrue(glassMenuAvailable(hasHost = true, capability = true))
    }

    @Test
    fun `capability gate follows the shared glass predicate`() {
        // 判据必须与 `GlassSupport.isEnabled` 同源，不能在两处各写一套 SDK 比较。
        // 这里用纯函数版本交叉验证：Android 12L 一定关，Android 16 在偏好开时一定开。
        assertFalse(glassMenuAvailable(hasHost = true, capability = GlassSupport.isEnabled(32, true)))
        assertTrue(glassMenuAvailable(hasHost = true, capability = GlassSupport.isEnabled(36, true)))
        // 偏好关掉时，即使是支持的设备也走原生弹出层。
        assertFalse(glassMenuAvailable(hasHost = true, capability = GlassSupport.isEnabled(36, false)))
    }

    // ═══════════════════════ 0.1.61：三点面板点击后不再变透明

    private fun menuSourceWithoutComments(): String {
        val root = File("..").takeIf { File(it, "app/src/main").exists() } ?: File(".")
        val src = File(root, "app/src/main/kotlin/com/cufiles/ui/glass/GlassMenu.kt").readText()
        return src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")
    }

    @Test
    fun `the fixed trigger keeps the full button anchor and geometry linked opacity`() {
        val src = menuSourceWithoutComments()
        // 0.1.66：恢复 44dp 外层锚点（否则 anchorContent 放大倍数变成数百倍），
        // 用 floating=true + anchorAlpha=0f 让面板 alpha = lerp(0,1,geometryProgress)：
        // 首帧透明（不闪 44dp 圆底）且没有 floating=false 的 50ms+80ms 透明淡入。
        assertTrue(
            "CuGlassMenuTrigger 的 glassPopupAnchor 必须挂在完整触达盒上并 floating = true",
            Regex(
                """glassPopupAnchor\(\s*anchor\s*=\s*state\.anchor\s*,\s*cornerRadius\s*=\s*size\s*/\s*2\s*,\s*floating\s*=\s*true\s*,?\s*\)""",
            ).containsMatchIn(src),
        )
        assertFalse(
            "固定按钮锚点不得退回 1dp 空盒（会让图标副本被放大数百倍）",
            src.contains("GlassMenuFixedAnchorStartSize") || src.contains("GlassMenuFixedAnchorStartCorner"),
        )
        assertFalse("固定按钮锚点不得再缩到右上角 1dp 空盒", src.contains("Alignment.TopEnd"))
        assertTrue(
            "三点面板必须显式传 anchorAlpha = 0f（alpha 跟随 geometryProgress）",
            Regex("""anchorAlpha\s*=\s*0f""").containsMatchIn(src),
        )
        assertTrue("触发图标仍需上报内容矩形", src.contains("glassPopupAnchorContent(state.anchor)"))
    }

    @Test
    fun `the three dot menu renders the icon copy during the morph transition`() {
        val src = menuSourceWithoutComments()
        // 0.1.66：用户要的是「修复 bug，不是删动画」。恢复 anchorContent 复制内容，
        // 并直接用库的 GlassTransformPopup（可传 anchorAlpha=0f）。
        assertFalse(
            "不再使用无法传 anchorAlpha 的 GlassIconDropdownMenu",
            Regex("""GlassIconDropdownMenu\s*\(""").containsMatchIn(src),
        )
        val buttonStart = src.indexOf("private fun CuGlassMenuButton(")
        assertTrue("找不到 CuGlassMenuButton", buttonStart >= 0)
        val callStart = src.indexOf("GlassTransformPopup(", buttonStart)
        assertTrue("找不到三点菜单的 GlassTransformPopup 调用", callStart > buttonStart)
        val anchorStart = src.indexOf("anchorContent =", callStart)
        val blockStart = src.indexOf("{", anchorStart)
        var depth = 0
        var blockEnd = blockStart
        for (i in blockStart until src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { blockEnd = i; break } }
            }
        }
        assertTrue("找不到 anchorContent 块", anchorStart > callStart && blockEnd > blockStart)
        val block = src.substring(blockStart + 1, blockEnd)
        assertTrue(
            "anchorContent 必须真的绘制触发图标 content()，不能再传空 lambda 删动画",
            block.contains("content()"),
        )
        assertTrue(
            "菜单项必须仍由 GlassPopupItem 渲染",
            src.contains("GlassPopupItem("),
        )
    }

    @Test
    fun `the protocol add menu renders its plus icon copy during the morph transition`() {
        val root = File("..").takeIf { File(it, "app/src/main").exists() } ?: File(".")
        val raw = File(root, "app/src/main/kotlin/com/cufiles/ui/remote/RemoteProtocolPicker.kt").readText()
        val src = raw.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")
        // 0.1.66：恢复加号形变副本，并传 anchorAlpha=0f 修复透明起手。
        val callStart = src.indexOf("CuGlassMorphPanel(")
        assertTrue("找不到 CuGlassMorphPanel( 调用", callStart >= 0)
        val anchorStart = src.indexOf("anchorContent =", callStart)
        val blockStart = src.indexOf("{", anchorStart)
        var depth = 0
        var blockEnd = blockStart
        for (i in blockStart until src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { blockEnd = i; break } }
            }
        }
        assertTrue("找不到 anchorContent 块", anchorStart > callStart && blockEnd > blockStart)
        val block = src.substring(blockStart + 1, blockEnd)
        assertTrue("加号 anchorContent 必须绘制 MiuixIcons.Symbol.Add", block.contains("MiuixIcons.Symbol.Add"))
        val drawer = File(root, "app/src/main/kotlin/com/cufiles/ui/sidebar/SidebarScreen.kt").readText()
        val trigger = drawer.substringAfter("symbol = SidebarNetworkSymbols.add,").substringBefore(")")
        assertTrue("加号图标与触发按钮必须使用相同的主题强调色",
            block.contains("tint = colors.primary") && trigger.contains("tint = colors.primary"))
        assertTrue("协议面板必须传 anchorAlpha = 0f", src.contains("anchorAlpha = 0f"))
    }

    // ═══════════════════════ 0.1.63：录制层按 token 分账，互不摘掉

    @Test
    fun `backdrop tokens stay active until every consumer releases its own token`() {
        val tokens = CuGlassBackdropTokens()
        val menu = Any()
        val taskPanel = Any()
        assertFalse("初始没有消费者时不应录制", tokens.isActive)
        tokens.request(menu)
        tokens.request(taskPanel)
        assertTrue("两个消费者都在时应录制", tokens.isActive)
        // 任务面板的 600ms 收尾先到：只能摘掉它自己，不能把三点菜单的录制层一起摘掉。
        tokens.release(taskPanel)
        assertTrue("任务面板释放后，三点菜单仍应保持录制", tokens.isActive)
        tokens.release(menu)
        assertFalse("所有消费者都释放后才停止录制", tokens.isActive)
    }

    @Test
    fun `backdrop token requests and releases are idempotent`() {
        val tokens = CuGlassBackdropTokens()
        val menu = Any()
        val other = Any()
        tokens.request(menu)
        tokens.request(menu)
        assertTrue("重复 request 幂等，仍处于激活态", tokens.isActive)
        tokens.release(other)
        assertTrue("未知 token 的 release 不得影响已持有者", tokens.isActive)
        tokens.release(menu)
        assertFalse("重复 request 只算一个持有者，释放一次即摘掉", tokens.isActive)
        tokens.request(menu)
        tokens.release(menu)
        tokens.release(menu)
        assertFalse("重复 release 幂等，最终回到未激活", tokens.isActive)
    }
}
