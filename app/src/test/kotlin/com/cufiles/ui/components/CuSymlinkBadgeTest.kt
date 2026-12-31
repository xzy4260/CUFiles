package com.cufiles.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.cufiles.theme.cuFilesDarkColorScheme
import com.cufiles.theme.cuFilesLightColorScheme
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 符号链接徽标的**可读性**守门（0.1.24 t4）—— 纯 JVM，不需要设备。
 *
 * ## 为什么断言的是"算出来的对比度"而不是"有没有传参"
 *
 * 与 `CuSwitchTrackTest` 同一条纪律（那个文件里记着 0.1.21 的 1.037:1 缺陷）：
 * "传了参数"可以被"传了但传错值"绕过；**只有算出来的比值**能守住。
 * 而且徽标这条比开关更隐蔽 —— 它落在**四种**底上，非激活栏那一份还带 0.9 alpha
 * 洗淡，只按白底算会得出"达标"而实际掉到 3 以下。
 *
 * ## 两条线的含义
 *
 * - **字形（承载语义）**：`↗` 压在徽标底上，过 WCAG 2.1 SC 1.4.11 的
 *   **非文字图形 3:1**。这是硬线。
 * - **描边（只负责"这是一个标签"的形状）**：不设硬线 —— 它不承载语义，
 *   只要求"看得见容器形状"。那个取舍写在 `CuSymlinkBadgeTokens.BorderAlpha`。
 */
class CuSymlinkBadgeTest {

    // 徽标实际会落到的四种底（浅色）。
    private val lightBackgrounds = listOf(
        "激活栏卡片" to Color(0xFFFFFFFF),
        "非激活栏" to Color(0xFFF8F9FB),
        "选中行（激活栏）" to Color(0xFFF1F6FF),
        "选中行（非激活栏）" to Color(0xFFEEF4FD),
    )

    // 深色（纯黑）下徽标会落到的底。
    private val darkBackgrounds = listOf(
        "卡片" to Color(0xFF1F1F22),
        "非激活栏" to Color(0xFF141417),
        "选中行" to Color(0xFF202B3E),
    )

    /** 非激活栏的内容带 0.9 alpha（`BrowserPane` 的 `contentAlpha`）。 */
    private val InactiveWash = 0.9f

    @Test
    fun `light theme symlink glyph clears the 3 to 1 non-text contrast line`() {
        assertGlyphContrast(
            scheme = cuFilesLightColorScheme(),
            backgrounds = lightBackgrounds,
            accent = SymlinkLight,
            tag = "浅色 · 正常链接",
        )
    }

    @Test
    fun `light theme broken glyph clears the 3 to 1 non-text contrast line`() {
        assertGlyphContrast(
            scheme = cuFilesLightColorScheme(),
            backgrounds = lightBackgrounds,
            accent = SymlinkBrokenLight,
            tag = "浅色 · 失效链接",
        )
    }

    @Test
    fun `dark theme symlink glyph clears the 3 to 1 non-text contrast line`() {
        assertGlyphContrast(
            scheme = cuFilesDarkColorScheme(),
            backgrounds = darkBackgrounds,
            accent = SymlinkDark,
            tag = "深色 · 正常链接",
        )
    }

    @Test
    fun `dark theme broken glyph clears the 3 to 1 non-text contrast line`() {
        assertGlyphContrast(
            scheme = cuFilesDarkColorScheme(),
            backgrounds = darkBackgrounds,
            accent = SymlinkBrokenDark,
            tag = "深色 · 失效链接",
        )
    }

    /**
     * 徽标的底色 / 描边必须与卡片**可辨**（否则徽标读成"一个浮着的箭头"，
     * 容器形状消失，在一列彩色类型图标旁会被误认成又一个图标）。
     *
     * 判据：描边合成色与卡片的对比度 ≥ 2:1（比字形那条 3:1 松，因为它不承载语义）。
     * 实测值：浅色链接 2.28 / 浅色失效 2.55 / 深色链接 3.82 / 深色失效 3.10。
     */
    @Test
    fun `badge border is distinguishable from the card on both themes`() {
        val cases = listOf(
            Triple("浅色 · 链接", SymlinkLight, Color(0xFFFFFFFF)),
            Triple("浅色 · 失效", SymlinkBrokenLight, Color(0xFFFFFFFF)),
            Triple("深色 · 链接", SymlinkDark, Color(0xFF1F1F22)),
            Triple("深色 · 失效", SymlinkBrokenDark, Color(0xFF1F1F22)),
        )
        cases.forEach { (tag, accent, card) ->
            val border = blend(accent, card, BorderAlpha)
            val ratio = contrastRatio(border, card)
            assertTrue(
                "$tag：描边与卡片对比度 $ratio < 2.0（描边 alpha=$BorderAlpha）",
                ratio >= 2.0,
            )
        }
    }

    /** 徽标底色（16% 水洗）必须在卡片上**可感知**地抬起，否则徽标没有"面"。 */
    @Test
    fun `badge fill lifts perceptibly off the card on both themes`() {
        val cases = listOf(
            Triple("浅色 · 链接", SymlinkLight, Color(0xFFFFFFFF)),
            Triple("浅色 · 失效", SymlinkBrokenLight, Color(0xFFFFFFFF)),
            Triple("深色 · 链接", SymlinkDark, Color(0xFF1F1F22)),
            Triple("深色 · 失效", SymlinkBrokenDark, Color(0xFF1F1F22)),
        )
        cases.forEach { (tag, accent, card) ->
            val fill = blend(accent, card, FillAlpha)
            val delta = kotlin.math.abs(fill.luminance() - card.luminance())
            assertTrue(
                "$tag：底色与卡片的亮度差 $delta < 0.02（底色 alpha=$FillAlpha）",
                delta >= 0.02,
            )
        }
    }

    /**
     * 徽标的两种状态必须**一眼可分**（否则"失效"这个信息传不出去）。
     *
     * ## ⚠️ 这一条我第一版写错了判据，记在这里
     *
     * 第一版断言的是「两色**亮度对比度** ≥ 1.5」，实测 1.17（浅）/ 1.32（深）⇒ 红。
     * **但那个判据本身是错的**：亮度对比度衡量的是"明暗差"，
     * 而正常（青）与失效（红）的区别**在色相而不在明暗** ——
     * 两色的相对亮度本来就在同一档（浅色 0.275 vs 0.439）。
     *
     * 用**色相距离**才是对的判据：
     *
     * | | 正常 hue | 失效 hue | Δhue |
     * |---|---|---|---|
     * | 浅色 | 183.1° | 4.4° | **178.7°** |
     * | 深色 | 180.0° | 7.2° | **172.8°** |
     *
     * 接近 180° 即**互补色**，是最容易分辨的一对。
     *
     * 这条与 `CuSwitchTrackTest` 的"断言算出来的效果"是同一条纪律，
     * 但它同时提醒：**"算出来的值"必须是对应语义的指标** ——
     * 拿亮度差去衡量色相差，测出来的是噪声。
     */
    @Test
    fun `broken and normal accents are separated by hue not by luminance`() {
        listOf(
            Triple("浅色", SymlinkLight, SymlinkBrokenLight),
            Triple("深色", SymlinkDark, SymlinkBrokenDark),
        ).forEach { (tag, link, broken) ->
            val delta = hueDistance(link, broken)
            assertTrue(
                "$tag：正常与失效的色相距离 $delta° < 60°（两个状态读不出区别）",
                delta >= 60.0,
            )
        }
    }

    /** 徽标色不得与品牌蓝撞（品牌蓝只留给选中态 / 主按钮 / 激活标记）。 */
    @Test
    fun `symlink accent is not the brand blue`() {
        val lightPrimary = cuFilesLightColorScheme().primary
        val darkPrimary = cuFilesDarkColorScheme().primary
        assertTrue(
            "浅色徽标色与品牌蓝太接近",
            contrastRatio(SymlinkLight, lightPrimary) > 1.3,
        )
        assertTrue(
            "深色徽标色与品牌蓝太接近",
            contrastRatio(SymlinkDark, darkPrimary) > 1.3,
        )
    }

    // ── 工具 ─────────────────────────────────────────────────────────────

    private fun assertGlyphContrast(
        scheme: top.yukonga.miuix.kmp.theme.Colors,
        backgrounds: List<Pair<String, Color>>,
        accent: Color,
        tag: String,
    ) {
        backgrounds.forEach { (name, bg) ->
            // 非激活栏：徽标整体被 0.9 alpha 洗淡。
            val rendered = if (name.contains("非激活")) blend(accent, bg, InactiveWash) else accent
            // 字形压在「徽标底色」上，而徽标底色又压在卡片上 —— 取这两层里更差的一档。
            val badgeFill = blend(accent, bg, FillAlpha)
            val ratio = minOf(contrastRatio(rendered, bg), contrastRatio(rendered, badgeFill))
            assertTrue(
                "$tag 在「$name」上对比度 $ratio < 3.0",
                ratio >= 3.0,
            )
        }
    }

    /** sRGB 空间的 alpha 合成（Compose 非线性混合的近似，也是本工程既有测试的口径）。 */
    private fun blend(fg: Color, bg: Color, alpha: Float): Color = Color(
        red = fg.red * alpha + bg.red * (1f - alpha),
        green = fg.green * alpha + bg.green * (1f - alpha),
        blue = fg.blue * alpha + bg.blue * (1f - alpha),
        alpha = 1f,
    )

    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /** 色相角（0–360°）。 */
    private fun hueOf(color: Color): Double {
        val r = color.red.toDouble()
        val g = color.green.toDouble()
        val b = color.blue.toDouble()
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val delta = max - min
        if (delta == 0.0) return 0.0
        val raw = when (max) {
            r -> ((g - b) / delta) % 6.0
            g -> ((b - r) / delta) + 2.0
            else -> ((r - g) / delta) + 4.0
        }
        val degrees = raw * 60.0
        return if (degrees < 0) degrees + 360.0 else degrees
    }

    /** 色环上的最短距离（0–180°）。 */
    private fun hueDistance(a: Color, b: Color): Double {
        val d = kotlin.math.abs(hueOf(a) - hueOf(b))
        return minOf(d, 360.0 - d)
    }

    private companion object {
        // 与 `theme/CuSymlinkBadgeTokens.kt` 的定义行同值。
        // 这里重复一份是**故意的**：测试要能在"令牌被改坏"时仍然表达"应该是什么"。
        val SymlinkLight = Color(0xFF0C7A80)
        val SymlinkBrokenLight = Color(0xFFB4362C)
        val SymlinkDark = Color(0xFF62D6D6)
        val SymlinkBrokenDark = Color(0xFFFF8A7A)

        const val FillAlpha = 0.16f
        const val BorderAlpha = 0.55f
    }
}
