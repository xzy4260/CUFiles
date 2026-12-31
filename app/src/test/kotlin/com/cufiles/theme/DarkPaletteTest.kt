package com.cufiles.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **深色 = 纯黑** 的令牌约束测试（0.1.21 用户第 ③ 条）。
 *
 * ## 用户原话
 *
 * > 「**取消使用纯黑背景配置，深色直接用纯黑就行**」
 *
 * ## 这一版与 1.5.0 那一版的区别（为什么整份测试被重写）
 *
 * 1.5.0 的 `DarkPaletteTest` 钉的是「**非纯黑**深色要比 `#141519` 更黑、
 * 但**不能**压到纯黑（否则『使用纯黑背景』那个开关会看不出变化）」。
 * 那个开关在 0.1.21 **被用户取消了** —— 于是"非纯黑深色"这个概念整体消失，
 * 旧断言的前提（"必须与纯黑差 ≥10/255 才看得出开关变化"）不再成立，
 * 留着它只会把一份**已经不存在的配色**钉住。
 *
 * 现在钉的是三条新的不变式：
 *
 * 1. **页面底就是纯黑**（亮度严格 0，`#000000`）；
 * 2. **层级没塌**（页面 < 条状容器 < 非激活栏 < 卡片 < 输入框 严格递增）；
 * 3. **卡片不能也是纯黑**（与页面差 ≥ 8/255 的绿色分量），否则卡片会"消失"。
 *
 * 外加两条护栏：正文对比度仍达标、浅色侧一个字节都没动。
 *
 * ## 为什么这些断言能跑在纯 JVM 单测里
 *
 * 配色表是 `internal fun cuFilesDarkColorScheme()`（**已无参数**），返回纯数据
 * （`Colors` 的一堆 `Color`）。`Color` / `luminance()` 都是 Compose UI 的
 * **纯计算**部分（不需要 Android 运行时，也不需要 `@Composable`）。
 */
class DarkPaletteTest {

    private val dark = cuFilesDarkColorScheme()

    // --------------------------------------------------------- ① 页面底是纯黑

    /**
     * **核心断言**：页面底必须是真的 `#000000`。
     *
     * 用 `luminance() == 0f` 而不是比较 ARGB 整数：`luminance()` 是 Compose 判定
     * 深浅用的**同一个**函数（`MiuixTheme` 的 `isDark = background.luminance() < 0.5f`），
     * 而且它会抓出任何"看起来黑、其实某个分量不为 0"的取值
     * （例如 `#010101` 的 ARGB 整数与 `#000000` 差 65793，肉眼却完全分不出）。
     */
    @Test
    fun `the dark page background is true black`() {
        assertEquals(
            "深色页面底 ${hex(dark.background)} 不是纯黑 —— 用户第 ③ 条要的是" +
                "「深色直接用纯黑」",
            0f,
            dark.background.luminance(),
            1e-6f,
        )
        assertEquals(0xFF000000L, argb(dark.background))
    }

    /**
     * 条状容器（顶栏 / 底栏）也必须是纯黑。
     *
     * 若它比页面亮一档，滚动列表时会看到"上方一条黑、中间一条浅灰、下方又黑"的
     * 横向色带 —— 那是 Miuix 默认 `surface` 的观感，不是 MIUI 纯黑模式的做法。
     */
    @Test
    fun `the top and bottom bars are black too`() {
        assertEquals(
            "条状容器 ${hex(dark.surface)} 不是纯黑 —— 会与页面底形成一条横向色带",
            0xFF000000L,
            argb(dark.surface),
        )
    }

    // ------------------------------------------------------ ② 层级没有塌

    /**
     * 五档必须**严格递增**：页面 < 条状容器 < 非激活栏 < 卡片 < 输入框。
     *
     * 这是"整片纯黑"的反面约束：把每一档都取 `#000000` 也能满足"深色是纯黑"，
     * 但那样卡片与页面糊成一片、双栏分不清焦点、输入框看不出边界。
     * 本测试要求每一档**都比前一档亮**，方向不许反、也不许相等。
     *
     * 注意 `surface` 与 `background` **刻意相等**（都是纯黑，见上一条测试），
     * 所以它不在这个阶梯里 —— 阶梯从"非激活栏"开始。
     */
    @Test
    fun `the dark elevation ladder still ascends`() {
        val ladder = listOf(
            "background" to dark.background,
            "surfaceVariant" to dark.surfaceVariant,
            "surfaceContainer" to dark.surfaceContainer,
            "surfaceContainerHigh" to dark.surfaceContainerHigh,
        )
        ladder.zipWithNext().forEach { (lower, upper) ->
            assertTrue(
                "${upper.first} ${hex(upper.second)} 不比 ${lower.first} ${hex(lower.second)} 亮 —— " +
                    "层级方向被改坏了",
                upper.second.luminance() > lower.second.luminance(),
            )
        }
        // 输入框与卡片同一档（两者在纯黑配色里本来就是同一条"卡片之上的填充"）。
        assertEquals(
            "surfaceContainerHighest 与 surfaceContainerHigh 必须同档",
            argb(dark.surfaceContainerHigh),
            argb(dark.surfaceContainerHighest),
        )
    }

    /**
     * **卡片不能也是纯黑**：卡片与页面必须差出可感知的一档（≥ 8/255 绿色分量）。
     *
     * 8/255 的依据：14/255（`#141416 − #000000`）是 1.7.0 那套纯黑令牌定的台阶，
     * 远高于"看得见"的门槛；把下限定在 8 是留一点余量给未来的微调，
     * 但**绝不允许归零** —— 归零就是"深色下卡片消失"，那正是本轮最容易做坏的观感。
     */
    @Test
    fun `the card still separates from the pure black page`() {
        val gap = (dark.surfaceContainer.green * 255f) - (dark.background.green * 255f)
        assertTrue(
            "卡片 ${hex(dark.surfaceContainer)} 与页面 ${hex(dark.background)} 只差 ${gap}/255 —— " +
                "纯黑底下卡片会「消失」",
            gap >= 8f,
        )
    }

    /**
     * 非激活栏必须比页面亮、又比卡片暗 —— 它是"哪一栏有焦点"的**唯一线索**。
     *
     * 双栏界面里两张卡挨在一起；若两栏同色，用户分不清当前操作的是哪一栏。
     * 所以它必须夹在页面与卡片**之间**。
     *
     * ⚠️ 这里**不断言具体色号/具体差值**（那种断言会在有人重排层级时假红，
     * 而且等于把真值复制到测试里）。检的是**关系**：`page < pane < card`。
     */
    @Test
    fun `the inactive pane sits between the page and the card`() {
        val page = dark.background.luminance()
        val pane = dark.surfaceVariant.luminance()
        val card = dark.surfaceContainer.luminance()
        assertTrue("非激活栏不比页面亮，双栏分不出激活态", pane > page)
        assertTrue("非激活栏比卡片还亮，会把「非激活」读成「更靠前」", pane < card)
    }

    /**
     * **`secondary` 必须落在"中性填充带"里**（卡片之上、输入框之下）。
     *
     * ## 为什么单独钉这一条（0.1.21 实测抓到的真缺陷）
     *
     * 深色底压到真黑之后，中性填充的 5 个槽位里有 4 个被统一到同一个
     * `PureBlackNeutralContainer`，**只有 `secondary` 漏了**，还留着旧值
     * `#2E2F33` —— 它亮到**越过了输入框那一档**，在纯黑页面上是一块"发灰的凸起"。
     *
     * 而 `secondary` **不是没人用的死槽位**：`javap -c` 反编译
     * `miuix-ui-android-0.9.5-rc03` 确认
     * `SwitchDefaults` 与 `CheckboxDefaults` 都会 `invokevirtual Colors.getSecondary()`
     * ——也就是**开关的未选中轨道**与**复选框的未选中态**。
     *
     * ## 判据为什么是「带」而不是「≤ 卡片」
     *
     * 一开始我按"中性填充不该比卡片亮"来钉，**结果这条断言当场失败** ——
     * 因为**这个配色表的设计本来就让中性填充停在卡片之上**：
     *
     * | | 页面 | 卡片 | 中性填充 | 输入框 |
     * |---|---|---|---|---|
     * | 1.7.0 原设计 | 0 | `#141416` | `#1A1A1D`（更高） | `#1C1C1F` |
     * | 现在 | 0 | `#1F1F22` | `#222226`（更高） | `#262629` |
     *
     * 两代都是「卡片 < 中性填充 < 输入框」——**"比卡片亮"是设计，不是缺陷**。
     * 真正的缺陷是 `#2E2F33` **冲出了上面那条边界**（比输入框还亮）。
     *
     * 所以判据改成**带**：`card < secondary <= surfaceContainerHigh`。
     * 这个不变量反而更准 —— 它在 1.7.0 与当前两代配色上都成立，
     * 而旧值 `#2E2F33` 在**两代都**判红。也就是说它抓的是"真正越界"，
     * 不是"和某一代具体数值不同"。
     *
     * ## 为什么不用「== PureBlackNeutralContainer」这种等值断言
     *
     * 等值断言会把实现细节复制进测试：将来若有人给 `secondary` 一个
     * **仍在带内、但不同于其它中性槽位**的合理取值（比如为了压出开关轨道的层次），
     * 等值断言会假红。**带内**才是真不变量。
     */
    @Test
    fun `the secondary fill stays inside the neutral band`() {
        val card = dark.surfaceContainer.luminance()
        val secondary = dark.secondary.luminance()
        val high = dark.surfaceContainerHigh.luminance()

        assertTrue(
            "`secondary`（中性填充）没有比卡片亮，读不出「这层填充浮在卡片之上」：" +
                "secondary=${"%.6f".format(secondary)} <= card=${"%.6f".format(card)}",
            secondary > card,
        )
        assertTrue(
            "`secondary`（中性填充）冲出了中性带、比输入框还亮：" +
                "secondary=${"%.6f".format(secondary)} > high=${"%.6f".format(high)} —— " +
                "开关未选中轨道 / 复选框未选中态会在纯黑页面上显形为一块发灰的凸起" +
                "（0.1.21 实测抓到 `#2E2F33` 就是这样越界的）",
            secondary <= high,
        )
    }

    // ------------------------------------------------- ③ 前景色仍然可读

    /**
     * 正文压在纯黑上必须**远超** WCAG AA（4.5:1）。
     *
     * `#F2F2F2` on `#000000` 按 WCAG 算出来是 **18.76:1**（`luminance()` 线性化后实测）。这条同时防止有人把正文改成
     * 更暗的灰（"纯黑底上省点对比度"）—— 那会让文件列表在没有环境光时读不清。
     */
    @Test
    fun `the body text keeps its contrast on black`() {
        val ratio = contrast(dark.onSurface, dark.background)
        assertTrue("正文对比度 ${"%.2f".format(ratio)}:1 低于 12:1", ratio >= 12f)
    }

    /** 次级文字仍要过 WCAG AA 的 4.5:1（`#8A8F99` on `#000000` ≈ 6.47:1，实测）。 */
    @Test
    fun `the secondary text still passes wcag aa`() {
        val ratio = contrast(dark.onBackgroundVariant, dark.background)
        assertTrue("次级文字对比度 ${"%.2f".format(ratio)}:1 低于 4.5:1", ratio >= 4.5f)
    }

    // ------------------------------------------------ ④ 浅色侧完全不受影响

    /**
     * 浅色配色除 `surface` 外的既有值一个字节都不该变。
     *
     * 这条是"影响面"的护栏：`cuFilesLightColorScheme()` 与深色共用同一个文件，
     * 一次误改会让所有浅色用户看到完全不同的界面，而深色用户毫无感觉 ——
     * 那种回归最难被发现。
     *
     * ⚠️ 0.1.22 更正：原来这里**也**断言 `surface == 0xFFFFFFFF`。
     * 那条断言把**缺陷当成了不变量** —— `surface`（侧栏等页面的底）与
     * `surfaceContainer`（卡片）同为纯白 ⇒ 浅色下"卡片浮在页面上"根本不存在，
     * 整页是一张纯白纸（`docs/T3-SKELETON-AUDIT.md` §7 实测）。
     * 所以它一直是绿的，且**阻止别人把它改对**。已按真实意图改写：
     * 只钉"其余槽位不变"，`surface` 交给下面那条不变量。
     */
    @Test
    fun `the light palette keeps its established values`() {
        val light = cuFilesLightColorScheme()
        assertEquals(0xFFF2F3F5L, argb(light.background))
        assertEquals(0xFFF8F9FBL, argb(light.surfaceVariant))
        assertEquals(0xFFEBEDF0L, argb(light.surfaceContainerHigh))
    }

    /**
     * **不变量：卡片必须能从它所在的底上分出来**（深浅两套都成立）。
     *
     * 判据用"最小通道差 ≥ 8/255"而不是具体色值 —— 色值可以调，可辨识不能丢。
     * 这条正是 0.1.22 差点漏掉的东西：浅色 `surface == surfaceContainer == #FFFFFF`
     * 时差值为 0，界面看起来"没有分组"。
     */
    @Test
    fun `the card separates from its page surface on both themes`() {
        for ((name, scheme) in listOf(
            "浅色" to cuFilesLightColorScheme(),
            "深色" to cuFilesDarkColorScheme(),
        )) {
            val page = argb(scheme.surface)
            val card = argb(scheme.surfaceContainer)
            val d = (0..2).maxOf { sh ->
                val a = ((page shr (sh * 8)) and 0xFF).toInt()
                val b = ((card shr (sh * 8)) and 0xFF).toInt()
                kotlin.math.abs(a - b)
            }
            assertTrue(
                "$name：卡片与页面底的通道差只有 $d/255（page=${"%08X".format(page)} " +
                    "card=${"%08X".format(card)}）—— 低于 8/255 时肉眼读不出分组，" +
                    "整页会像一张纯色纸。",
                d >= 8,
            )
        }
    }

    // ------------------------------------------------------------------ 工具

    /**
     * `Color` → ARGB 整数。
     *
     * **刻意不用 `android.graphics.Color.argb(...)`**：那是 android.jar 里的
     * 静态桩方法，在本工程的纯 JVM 单测里会抛 `RuntimeException("not mocked")`。
     */
    private fun argb(color: Color): Long {
        fun ch(v: Float): Long = (v * 255f + 0.5f).toLong().coerceIn(0L, 255L)
        return (ch(color.alpha) shl 24) or
            (ch(color.red) shl 16) or
            (ch(color.green) shl 8) or
            ch(color.blue)
    }

    private fun hex(color: Color): String = "#%08X".format(argb(color))

    /**
     * WCAG 2.x 对比度：(L1 + 0.05) / (L2 + 0.05)，L 取 `luminance()`。
     *
     * Compose 的 `luminance()` 就是 WCAG 的相对亮度（sRGB 线性化后加权），
     * 所以这里不需要自己再做一次 gamma 展开。
     */
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
