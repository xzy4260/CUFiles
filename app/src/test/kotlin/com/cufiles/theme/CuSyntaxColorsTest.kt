package com.cufiles.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 语法高亮配色的**可读性**守门（0.1.26 t15）—— 纯 JVM。
 *
 * ## 断言的是**算出来的对比度**，不是"有没有传参"
 *
 * 与 `CuSwitchTrackTest` / `CuSymlinkBadgeTest` 同一条纪律：
 * "传了参数"可以被"传了但传错值"绕过；**只有算出来的比值**能守住。
 *
 * ## ⚠️ 五个底色（不是四个）
 *
 * 高亮文字会落在：
 *
 * | 场景 | 浅色 | 深色 |
 * |---|---|---|
 * | **页面底** | `#F2F3F5` | `#000000` |
 * | 激活栏卡片 | `#FFFFFF` | `#1F1F22` |
 * | 非激活栏 | `#F8F9FB` | `#141417` |
 * | 选中行（激活） | `#F1F6FF` | `#202B3E` |
 * | 选中行（非激活） | `#EEF4FD` | — |
 *
 * **⚠️ 页面底这一档是必需的**：第一版只按四个卡片态算，
 * 浅色注释得 3.01「看起来压线」；**加入页面底 `#F2F3F5` 后实测 2.997（已掉线）**。
 * 换成 `#7F8288` 后 3.470（余量 0.470）。
 *
 * **⇒ 教训：不能只按"纯白底"算对比度。** 本工程页面底是浅灰，比纯白暗 ⇒
 * 浅色文字的对比度更低。
 */
class CuSyntaxColorsTest {

    private val lightBackgrounds = listOf(
        "页面底" to Color(0xFFF2F3F5),
        "激活栏卡片" to Color(0xFFFFFFFF),
        "非激活栏" to Color(0xFFF8F9FB),
        "选中行（激活）" to Color(0xFFF1F6FF),
        "选中行（非激活）" to Color(0xFFEEF4FD),
    )

    private val darkBackgrounds = listOf(
        "页面底" to Color(0xFF000000),
        "卡片" to Color(0xFF1F1F22),
        "非激活栏" to Color(0xFF141417),
        "选中行" to Color(0xFF202B3E),
    )

    // 与 `theme/CuSyntaxTokens.kt` 的定义行同值。
    // 重复一份是**故意的**：测试要能在"令牌被改坏"时仍然表达"应该是什么"。
    private val light = CuSyntaxColors(
        keyword = Color(0xFF8E24AA),
        string = Color(0xFF2E7D32),
        number = Color(0xFF8A5A00),
        comment = Color(0xFF7F8288),
        typeName = Color(0xFF01579B),
        functionName = Color(0xFF1565C0),
        annotation = Color(0xFF8D4A00),
        plain = Color(0xFF0F0F0F),
    )

    private val dark = CuSyntaxColors(
        keyword = Color(0xFFC678DD),
        string = Color(0xFF98C379),
        number = Color(0xFFD19A66),
        comment = Color(0xFF8B9099),
        typeName = Color(0xFF4FC3D9),
        functionName = Color(0xFF7AA2F7),
        annotation = Color(0xFFE5C07B),
        plain = Color(0xFFF2F2F2),
    )

    // ── 对比度：8 类 × 2 主题 × 5 底色 = 80 次断言 ───────────────────────

    @Test
    fun `light theme tokens meet their contrast requirements`() {
        assertAllTokens(light, lightBackgrounds, "浅色")
    }

    @Test
    fun `dark theme tokens meet their contrast requirements`() {
        assertAllTokens(dark, darkBackgrounds, "深色")
    }

    /** 注释的达标线是 3.0（故意低对比），其余是 4.5 —— 由 `cuSyntaxContrastRequirement` 给。 */
    @Test
    fun `the comment requirement is lower than the rest`() {
        assertTrue(cuSyntaxContrastRequirement("comment") < cuSyntaxContrastRequirement("keyword"))
        assertTrue(cuSyntaxContrastRequirement("keyword") >= 4.5)
    }

    @Test
    fun `the comment keeps a real margin on the page background`() {
        // 这条专门钉住"余量"：第一版在页面底上只有 2.997（已掉线）。
        // 断言 3.0 是真标准（不放宽），但**实现必须给出余量**。
        val pageBg = Color(0xFFF2F3F5)
        val ratio = contrastRatio(light.comment, pageBg)
        assertTrue(
            "浅色注释在页面底上对比度 $ratio < 3.2（余量不足，抖动会误报）",
            ratio >= 3.2,
        )
    }

    // ── 纯黑主题两两可分（28 对）────────────────────────────────────────

    @Test
    fun `dark theme tokens are pairwise distinguishable`() {
        // 对比度达标 ≠ 分得清。纯黑下 8 类 token 容易撞成一片深灰。
        val pairs = dark.asPairs()
        var checked = 0
        for (i in pairs.indices) {
            for (j in i + 1 until pairs.size) {
                val (nameA, a) = pairs[i]
                val (nameB, b) = pairs[j]
                val hueOk = hueDistance(a, b) >= 30.0
                val lumOk = kotlin.math.abs(a.luminance() - b.luminance()) >= 0.05
                assertTrue(
                    "纯黑下 $nameA 与 $nameB 撞色：" +
                        "Δhue=%.1f° 亮度差=%.4f（需 Δhue≥30° 或 亮度差≥0.05）"
                            .format(hueDistance(a, b), kotlin.math.abs(a.luminance() - b.luminance())),
                    hueOk || lumOk,
                )
                checked++
            }
        }
        assertTrue("必须检查 28 对（8 取 2），实际 $checked", checked == 28)
    }

    @Test
    fun `all eight token kinds are covered`() {
        // 防"漏写一类 token 的断言"：asPairs 必须正好 8 项。
        assertTrue("必须正好 8 类 token", light.asPairs().size == 8)
        assertTrue("必须正好 8 类 token", dark.asPairs().size == 8)
    }

    @Test
    fun `no token is pure black or pure white`() {
        // 本工程纪律：不出现绝对色（AMOLED 对比过剩 / LCD 脏边）。
        listOf("浅色" to light, "深色" to dark).forEach { (tag, colors) ->
            colors.asPairs().forEach { (name, color) ->
                assertTrue(
                    "$tag $name 是纯白",
                    color != Color(0xFFFFFFFF),
                )
                assertTrue(
                    "$tag $name 是纯黑",
                    color != Color(0xFF000000),
                )
            }
        }
    }

    // ── 工具 ─────────────────────────────────────────────────────────────

    private fun assertAllTokens(
        colors: CuSyntaxColors,
        backgrounds: List<Pair<String, Color>>,
        tag: String,
    ) {
        colors.asPairs().forEach { (name, color) ->
            val need = cuSyntaxContrastRequirement(name)
            backgrounds.forEach { (bgName, bg) ->
                val ratio = contrastRatio(color, bg)
                assertTrue(
                    "$tag「$name」在「$bgName」上对比度 %.3f < %.1f".format(ratio, need),
                    ratio >= need,
                )
            }
        }
    }

    private fun contrastRatio(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }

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

    private fun hueDistance(a: Color, b: Color): Double {
        val d = kotlin.math.abs(hueOf(a) - hueOf(b))
        return minOf(d, 360.0 - d)
    }
}
