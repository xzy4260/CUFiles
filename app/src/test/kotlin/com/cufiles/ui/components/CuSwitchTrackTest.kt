package com.cufiles.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.cufiles.theme.cuFilesDarkColorScheme
import com.cufiles.theme.cuFilesLightColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CuSwitchTrack] 的**可读性**守门测试 —— **纯 JVM，不需要设备、不需要组合**。
 *
 * ## 为什么这条测试必须存在（而不是"实机看一眼"）
 *
 * 开关轨道那条缺陷（0.1.21，深色 1.037:1）有两个"实机看不出来"的性质：
 *
 * 1. **它在禁用态下是好的**：本机没有 Root ⇒ 设置页那枚开关是 disabled ⇒
 *    miuix 取 `disabledUncheckedTrackColor`（默认 `disabledSecondary`，
 *    我们从未覆盖）⇒ 实测 3.78:1，**看着完全正常**。
 *    只有**装上 Root 让它变成启用态**才会掉到 1.037:1。
 * 2. **它在浅色下只是"勉强"**：浅色 1.205:1 —— 白卡片上的浅灰槽，
 *    截图压缩一下就看不出差别。
 *
 * ⇒ 「等有 Root 的机器上实机验证」是不可靠的（可能永远等不到，也可能
 * 验证时又恰好是禁用态）。**把判定写成纯计算，才是可重复的。**
 *
 * ## 断言的是"效果"不是"写法"
 *
 * 队长给的取舍是对的：断言"每个 `SwitchPreference` 都传了 `switchColors`"
 * 可以被"传了但传错值"绕过。这里直接断言**算出来的对比度**——
 * 只要色值被改坏，无论调用点写得多规范，这条测试都会红。
 *
 * ## 为什么这个文件能跑在 JVM 上
 *
 * `Color` / `luminance()` 是 Compose UI 的**纯计算**部分（不需要 Android 运行时，
 * 也不需要 `@Composable`）。配色表 `cuFilesDarkColorScheme()` / `cuFilesLightColorScheme()`
 * 返回的是纯数据。同一套做法已由 `theme/DarkPaletteTest.kt` 验证过（那个文件
 * 几千次跑过，从没因"不是 Android 环境"失败）。
 *
 * ## 判据的出处
 *
 * | 断言 | 判据来源 |
 * |---|---|
 * | 轨道 vs 卡片 ≥ 2:1 | 本轮任务给的验收线（"目标 ≥ 2:1，理想 ≥ 3:1"） |
 * | 白拇指 vs 轨道 ≥ 2:1 | **本轮补充**：拇指是"开/关"的主信号，轨道是次信号；主信号不能被次信号换掉 |
 * | 深色轨道 vs 卡片 ≥ 3:1 | 深色没有"拇指糊掉"的约束（白拇指 5.054:1），应当取到理想线 |
 * | 选中态沿用 primary | 选中态本来就可辨，不该被本次覆盖波及 |
 */
class CuSwitchTrackTest {

    private val dark = cuFilesDarkColorScheme()
    private val light = cuFilesLightColorScheme()

    // ───────────────────────── ① 轨道 vs 卡片：本轮的核心验收线

    @Test
    fun `dark switch track separates from the card`() {
        val ratio = contrast(CuSwitchTrack.darkTrack, dark.surfaceContainer)
        assertTrue(
            "深色开关轨道 ${hex(CuSwitchTrack.darkTrack)} 与卡片 " +
                "${hex(dark.surfaceContainer)} 的对比度只有 ${"%.3f".format(ratio)}:1 —— " +
                "低于本轮验收线 2:1。0.1.21 这里曾经是 1.037:1（等于看不见）。",
            ratio >= 2.0f,
        )
    }

    @Test
    fun `dark switch track reaches the ideal line`() {
        // 深色没有"白拇指会被糊掉"这个约束（见下一条测试：白拇指 5.054:1），
        // 所以它不应该停在最低线 2:1，而应当取到理想线 3:1。
        val ratio = contrast(CuSwitchTrack.darkTrack, dark.surfaceContainer)
        assertTrue(
            "深色开关轨道与卡片的对比度 ${"%.3f".format(ratio)}:1 低于理想线 3:1 —— " +
                "深色不存在「拇指糊掉」的约束，没有理由不取到理想线。",
            ratio >= 3.0f,
        )
    }

    @Test
    fun `light switch track separates from the card`() {
        val ratio = contrast(CuSwitchTrack.lightTrack, light.surfaceContainer)
        assertTrue(
            "浅色开关轨道 ${hex(CuSwitchTrack.lightTrack)} 与卡片 " +
                "${hex(light.surfaceContainer)} 的对比度只有 ${"%.3f".format(ratio)}:1 —— " +
                "低于验收线 2:1。0.1.21 这里是 1.205:1。",
            ratio >= 2.0f,
        )
    }

    // ───────────────────────── ② 白拇指 vs 轨道：防止"为了轨道压深而糊掉拇指"

    /**
     * **这条是"交点"那个取舍的守门人。**
     *
     * 浅色只做到 2.471:1 而不是 3:1，理由是"轨道越深，白拇指越糊"。
     * 那个理由必须**可执行**，否则下一个人会为了"让轨道达到 3:1"
     * 把轨道压深，而**拇指才是开/关的主信号**。
     *
     * 所以这里把"白拇指必须仍然可辨"钉死：拇指 vs 轨道 ≥ 2:1。
     */
    @Test
    fun `white thumb stays readable on the light track`() {
        val ratio = contrast(Color.White, CuSwitchTrack.lightTrack)
        assertTrue(
            "白拇指在浅色轨道 ${hex(CuSwitchTrack.lightTrack)} 上的对比度只有 " +
                "${"%.3f".format(ratio)}:1 —— 低于 2:1。" +
                "拇指是「当前是开还是关」的主信号，不能为了抬高轨道对比度而牺牲它。",
            ratio >= 2.0f,
        )
    }

    @Test
    fun `white thumb stays readable on the dark track`() {
        val ratio = contrast(Color.White, CuSwitchTrack.darkTrack)
        assertTrue(
            "白拇指在深色轨道 ${hex(CuSwitchTrack.darkTrack)} 上的对比度只有 " +
                "${"%.3f".format(ratio)}:1 —— 低于 2:1。",
            ratio >= 2.0f,
        )
    }

    // ───────────────────────── ③ 分支：深浅两套各自取对

    @Test
    fun `trackFor picks the dark value on a dark surface`() {
        assertEquals(
            "深色卡片底应当取深色轨道",
            CuSwitchTrack.darkTrack,
            CuSwitchTrack.trackFor(dark.surfaceContainer),
        )
    }

    @Test
    fun `trackFor picks the light value on a light surface`() {
        assertEquals(
            "浅色卡片底应当取浅色轨道",
            CuSwitchTrack.lightTrack,
            CuSwitchTrack.trackFor(light.surfaceContainer),
        )
    }

    /**
     * **分支判据必须是"卡片亮度"而不是"系统是否深色"。**
     *
     * 本应用的主题是应用内独立设置的（设置页：「深色 / 浅色会立即应用，
     * **并覆盖系统的夜间模式**」）。所以「应用浅色 + 系统深色」是合法状态。
     *
     * 这条测试把这个约束钉在**函数签名**上：[CuSwitchTrack.trackFor] 只接受
     * `surfaceContainer`，**根本拿不到系统主题** —— 想按系统取色就得改签名，
     * 而改签名会立刻让这条测试失去意义（也就暴露了意图）。
     */
    @Test
    fun `the branch follows the surface, not the system theme`() {
        // 同一个函数，两种卡片亮度 ⇒ 两种结果。全程没有系统主题参与。
        assertEquals(CuSwitchTrack.darkTrack, CuSwitchTrack.trackFor(Color(0xFF1F1F22)))
        assertEquals(CuSwitchTrack.lightTrack, CuSwitchTrack.trackFor(Color(0xFFFFFFFF)))
        // 纯黑页面（深色）也应当是深色轨道。
        assertEquals(CuSwitchTrack.darkTrack, CuSwitchTrack.trackFor(Color.Black))
    }

    // ───────────────────────── ④ 回归：0.1.21 的缺陷值

    /**
     * **这条不是"再测一遍新值"，而是把旧缺陷钉成反例。**
     *
     * 它证明："如果我们回到 miuix 默认的 `secondary` 当轨道，对比度确实会塌"。
     * 这样将来有人把 `switchColors` 那行删掉时，上面那些断言会红，
     * 而这一条能立刻告诉他"删掉就是回到这个数"。
     */
    @Test
    fun `the old default secondary track really was unreadable`() {
        val oldDark = contrast(dark.secondary, dark.surfaceContainer)
        val oldLight = contrast(light.secondary, light.surfaceContainer)
        assertTrue(
            "0.1.21 的缺陷值变了？深色 secondary vs 卡片 = ${"%.3f".format(oldDark)}:1 " +
                "（记录值是 1.037:1 —— 若这条变了，说明 secondary 被改过，" +
                "`CuSwitchTrack` 的前提需要重新核对）",
            kotlin.math.abs(oldDark - 1.037f) < 0.01f,
        )
        assertTrue(
            "0.1.21 的浅色缺陷值变了？secondary vs 卡片 = ${"%.3f".format(oldLight)}:1 " +
                "（记录值是 1.205:1）",
            kotlin.math.abs(oldLight - 1.205f) < 0.01f,
        )
    }

    // ───────────────────────── 工具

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
     * 所以这里不需要自己再做一次 gamma 展开 —— 与 `theme/DarkPaletteTest.kt`
     * 用的是同一个口径（那边已验证过几千次）。
     */
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }
}
