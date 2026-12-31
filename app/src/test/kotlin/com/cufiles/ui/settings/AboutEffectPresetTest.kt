package com.cufiles.ui.settings

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「关于」页光效背景的**配方与数学**测试（1.4.0 用户第 ② 条）。
 *
 * ## 为什么这些断言值得写
 *
 * 光效本身无法在 JVM 单测里渲染（`android.graphics.RuntimeShader` 在 API 33 才有，
 * 单测里连类都加载不到 —— 见 `AboutEffectBackground.kt` 头的降级说明）。但**喂给
 * 着色器的数字**全部是纯 `FloatArray` 运算，而这几处的错误恰恰是"肉眼要盯 30 秒
 * 才看得出来"的那一类：
 *
 * | 若这里错了 | 界面上的表现 |
 * |---|---|
 * | 颜色组映射顺序错 | 颜色循环**倒着走**，或者 1 → 3 直接跳过 |
 * | 插值忘了小数部分 | 颜色**硬切**而不是过渡（弹簧动画白做） |
 * | 控制点相位错 | 光斑**静止**，背景成了一张静态渐变 |
 * | 有效区域分支错 | 竖屏光斑被压成一条 / 横屏跑出屏幕 |
 * | 等待时长写成 `period * 1000` | 颜色每隔 5~8 秒才动一下，观感是"卡住了" |
 *
 * ## 断言里的具体数字从哪来
 *
 * 全部来自 Melox 的源码（`app/src/main/java/com/melox/player/ui/component/effect/
 * AboutEffectBackground.kt`），并且**逐条标了行号范围**。这不是"抄来的巧合值"，
 * 而是"用户要求效仿的那个东西的真实取值" —— 它们一旦漂移，就不是 Melox 的观感了。
 */
class AboutEffectPresetTest {

    // ------------------------------------------------- 预设：与 Melox 逐值一致

    /**
     * 浅色预设：`colorInterpPeriod = 5f`、`lightOffset = 0.1f`、`saturateOffset = 0.2f`、
     * `pointOffset = 0.2f`（Melox `AboutEffectConfig.light`）。
     *
     * 这四个标量决定"多快变色 / 亮多少 / 去色多少 / 光点游多远"，是最容易
     * 被"顺手调一下"的四个值，所以钉死。
     */
    @Test
    fun `light preset matches the Melox recipe`() {
        val preset = AboutEffectConfig.Light
        assertEquals(5f, preset.colorInterpPeriod, 1e-6f)
        assertEquals(0.1f, preset.lightOffset, 1e-6f)
        assertEquals(0.2f, preset.saturateOffset, 1e-6f)
        assertEquals(0.2f, preset.pointOffset, 1e-6f)
    }

    /**
     * 深色预设：`colorInterpPeriod = 8f`、`lightOffset = 0f`、`saturateOffset = 0.17f`、
     * `pointOffset = 0.4f`（Melox `AboutEffectConfig.dark`）。
     *
     * 注意深色的 `lightOffset` 是 **0** —— 深色底上再加亮度会把光斑糊成一片白雾，
     * 所以它只靠颜色本身的 alpha（0.4~0.6）与 noise 去色出层次。把这里改成 0.1
     * 是最容易犯的"顺手对齐浅色"错误。
     */
    @Test
    fun `dark preset matches the Melox recipe`() {
        val preset = AboutEffectConfig.Dark
        assertEquals(8f, preset.colorInterpPeriod, 1e-6f)
        assertEquals(0f, preset.lightOffset, 1e-6f)
        assertEquals(0.17f, preset.saturateOffset, 1e-6f)
        assertEquals(0.4f, preset.pointOffset, 1e-6f)
    }

    /**
     * 深浅两套**共用同一组控制点**（Melox `dark.points = light.points`）。
     *
     * 共享不是省事：光斑的**位置**是"摆放"的一部分（用户批评的原话里有"摆放"）。
     * 如果深浅各配一套点，切主题时光斑会整体挪一下 —— 那不是 Melox 的效果。
     */
    @Test
    fun `both themes share the same control points`() {
        assertSame(AboutEffectConfig.Light.points, AboutEffectConfig.Dark.points)
    }

    /**
     * 控制点数组必须是 4 点 × 3 分量 = 12 float，颜色数组必须是 4 点 × RGBA = 16 float。
     *
     * 长度不对时 `setFloatUniform("uPoints", …)` 不会抛异常，而是**静默**把错误
     * 长度的数据塞进着色器 —— 结果是光斑全挤在左上角或整屏一个颜色。
     * AGSL 侧的数组声明是 `uniform vec3 uPoints[4]` / `uniform vec4 uColors[4]`，
     * 所以这条断言本质是"Kotlin 侧与着色器声明对得上"。
     */
    @Test
    fun `preset arrays have the sizes the shader declares`() {
        listOf(AboutEffectConfig.Light, AboutEffectConfig.Dark).forEach { preset ->
            assertEquals(
                AboutEffectMath.POINT_SLOTS * AboutEffectMath.POINT_COMPONENTS,
                preset.points.size,
            )
            assertEquals(AboutEffectMath.COLOR_FLOAT_COUNT, preset.colors1.size)
            assertEquals(AboutEffectMath.COLOR_FLOAT_COUNT, preset.colors2.size)
            assertEquals(AboutEffectMath.COLOR_FLOAT_COUNT, preset.colors3.size)
        }
    }

    /** `forTheme` 必须真的分流（写反了会得到"浅色主题铺深蓝星云"）。 */
    @Test
    fun `forTheme picks the matching preset`() {
        assertSame(AboutEffectConfig.Light, AboutEffectConfig.forTheme(isDark = false))
        assertSame(AboutEffectConfig.Dark, AboutEffectConfig.forTheme(isDark = true))
    }

    // ------------------------------------------------- 颜色循环顺序

    /**
     * 颜色组映射必须是 **2 → 1 → 2 → 3**（Melox `colorsForIndex` 的 `mod 4` 分支）。
     *
     * 这个顺序看着像笔误，其实是刻意的：中间那一格回到 `colors2`，所以一圈走下来
     * 是"绕回起点"，而不是 1 → 3 的硬跳。倒过来的话颜色循环会**倒着走** ——
     * 只有盯着看半分钟才发现"颜色在往回退"。
     */
    @Test
    fun `colour slot mapping cycles two one two three`() {
        val preset = AboutEffectConfig.Light
        assertSame(preset.colors2, AboutEffectMath.colorsForIndex(preset, 0))
        assertSame(preset.colors1, AboutEffectMath.colorsForIndex(preset, 1))
        assertSame(preset.colors2, AboutEffectMath.colorsForIndex(preset, 2))
        assertSame(preset.colors3, AboutEffectMath.colorsForIndex(preset, 3))
        // 周期是 4：5 回到 1、6 回到 2、7 回到 3。
        assertSame(preset.colors1, AboutEffectMath.colorsForIndex(preset, 5))
        assertSame(preset.colors2, AboutEffectMath.colorsForIndex(preset, 6))
        assertSame(preset.colors3, AboutEffectMath.colorsForIndex(preset, 7))
    }

    /**
     * 负数下标也不能崩：`Int.mod`（不是 `%`）保证结果恒为非负。
     *
     * 弹簧会**过冲**（dampingRatio = 0.9 时首帧可能略微回摆），虽然 stage 单调递增、
     * 正常不会到负数，但若将来有人把它改成"来回摆动"，`%` 会给出 -1 从而
     * 数组越界崩在渲染线程上。
     */
    @Test
    fun `negative stage indexes stay inside the palette`() {
        val preset = AboutEffectConfig.Light
        assertSame(preset.colors3, AboutEffectMath.colorsForIndex(preset, -1))
        assertSame(preset.colors2, AboutEffectMath.colorsForIndex(preset, -2))
    }

    // ------------------------------------------------- 插值

    /**
     * `stage` 为整数时必须**精确等于**该组的原始值（插值比例 = 0）。
     *
     * 这条防的是"插值写成 `start + (end - start)`"这种把比例漏掉的手滑 ——
     * 那会让每一帧都停在过渡的终点，颜色永远不回到预设。
     */
    @Test
    fun `integer stage reproduces the palette exactly`() {
        val preset = AboutEffectConfig.Light
        assertArrayEquals(
            preset.colors2,
            AboutEffectMath.interpolateColors(preset, 0f),
            1e-6f,
        )
        assertArrayEquals(
            preset.colors1,
            AboutEffectMath.interpolateColors(preset, 1f),
            1e-6f,
        )
        assertArrayEquals(
            preset.colors3,
            AboutEffectMath.interpolateColors(preset, 3f),
            1e-6f,
        )
    }

    /**
     * 半分位必须是两组的中值 —— 也就是**真的在过渡**，不是硬切。
     *
     * 取 0.5：当前组 = `colors2`、下一组 = `colors1`，所以每个分量应当等于
     * 两组的算术平均。逐分量断言（16 个）比"抽查一个"更能抓住"只插了 alpha"
     * 或"rgb 用错组"这两种半吊子实现。
     */
    @Test
    fun `half way stage is the midpoint of the two palettes`() {
        val preset = AboutEffectConfig.Light
        val out = AboutEffectMath.interpolateColors(preset, 0.5f)
        for (index in 0 until AboutEffectMath.COLOR_FLOAT_COUNT) {
            val expected = (preset.colors2[index] + preset.colors1[index]) / 2f
            assertEquals("component $index", expected, out[index], 1e-6f)
        }
    }

    /**
     * 插值**复用**调用方给的数组（不每帧新建 16 float）。
     *
     * 60fps 下每帧一个 `FloatArray(16)` 是每小时约 200 万次短命分配，纯 GC 噪音。
     * Melox 也是复用同一个 `colors` 数组的。
     */
    @Test
    fun `interpolation writes into the supplied buffer`() {
        val buffer = FloatArray(AboutEffectMath.COLOR_FLOAT_COUNT)
        val returned = AboutEffectMath.interpolateColors(AboutEffectConfig.Light, 1f, buffer)
        assertSame(buffer, returned)
    }

    // ------------------------------------------------- 控制点漂移

    /**
     * 控制点**必须动**，且幅度等于 `pointOffset`（Melox `updatePoints`）。
     *
     * 断言用"每个分量都落在 `源值 ± pointOffset` 之内"+"至少有一个分量真的变了"：
     * - 前者抓"幅度算错"（比如漏乘 pointOffset ⇒ 光斑跑出屏幕）；
     * - 后者抓"忘了加动画项"（那背景就是一张静态渐变，用户会说"光效没有"）。
     */
    @Test
    fun `control points drift within the configured offset`() {
        val preset = AboutEffectConfig.Light
        val out = AboutEffectMath.animatedPoints(preset, time = 1.234f)

        var moved = false
        for (index in 0 until AboutEffectMath.POINT_SLOTS) {
            val sourceX = preset.points[index * AboutEffectMath.POINT_COMPONENTS]
            val sourceY = preset.points[index * AboutEffectMath.POINT_COMPONENTS + 1]
            val x = out[index * 2]
            val y = out[index * 2 + 1]

            assertTrue(
                "point $index x=$x 超出 [${sourceX - preset.pointOffset}, ${sourceX + preset.pointOffset}]",
                x >= sourceX - preset.pointOffset - 1e-5f &&
                    x <= sourceX + preset.pointOffset + 1e-5f,
            )
            assertTrue(
                "point $index y=$y 超出 [${sourceY - preset.pointOffset}, ${sourceY + preset.pointOffset}]",
                y >= sourceY - preset.pointOffset - 1e-5f &&
                    y <= sourceY + preset.pointOffset + 1e-5f,
            )
            if (x != sourceX || y != sourceY) moved = true
        }
        assertTrue("四个控制点一个都没动 —— 光效会是静态渐变", moved)
    }

    /**
     * 时间不同 ⇒ 坐标不同（这就是"光在游"的可观测定义）。
     *
     * 取 0s 与 1s 两个点，只要有任何分量变化即可 —— 不写死具体数值，
     * 因为 sin/cos 的具体值不是契约，**"会随时间变化"才是**。
     */
    @Test
    fun `control points move over time`() {
        val preset = AboutEffectConfig.Light
        val first = AboutEffectMath.animatedPoints(preset, 0f)
        val later = AboutEffectMath.animatedPoints(preset, 1f)
        assertFalse(
            "time=0 与 time=1 的控制点完全相同：动画时间没有进 uniform",
            first.contentEquals(later),
        )
    }

    /**
     * Y 用的是**已经漂移过的 X**（Melox 原式：`cos(time + animatedX)`）。
     *
     * 这条不是吹毛求疵：如果改成 `cos(time + sourceX)`，4 个点的 X/Y 相位会完全
     * 同步，光斑会像一块整体在画圈 —— 而不是"各自游动"。用 time=0 与
     * pointOffset 不同的两个预设对比即可区分：
     * 这里直接重算一遍原式并比对，是最诚实的做法。
     */
    @Test
    fun `y uses the drifted x as its phase`() {
        val preset = AboutEffectConfig.Light
        val time = 2.5f
        val out = AboutEffectMath.animatedPoints(preset, time)
        for (index in 0 until AboutEffectMath.POINT_SLOTS) {
            val sourceY = preset.points[index * AboutEffectMath.POINT_COMPONENTS + 1]
            val driftedX = out[index * 2]
            val expectedY = sourceY + kotlin.math.cos(time + driftedX) * preset.pointOffset
            assertEquals("point $index", expectedY, out[index * 2 + 1], 1e-6f)
        }
    }

    // ------------------------------------------------- 有效区域

    /**
     * 竖屏（宽 ≤ 高）：横向铺满、纵向从 20% 处开始、高度占 80%。
     *
     * `bounds = (0, 1 - 0.8, 1, 0.8) = (0, 0.2, 1, 0.8)`。
     * 这条决定"光效不会盖住顶部 20% 的头部区域"—— 竖屏是本应用的主形态，
     * 一旦这里变成 `(0, 0, 1, 1)`，光效就会糊到状态栏和顶栏标题上。
     */
    @Test
    fun `portrait bounds cover the lower eighty percent`() {
        val out = AboutEffectMath.boundsFor(width = 1080f, height = 2400f)
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(0.2f, out[1], 1e-6f)
        assertEquals(1f, out[2], 1e-6f)
        assertEquals(0.8f, out[3], 1e-6f)
    }

    /**
     * 横屏（宽 > 高）：以"80% 高度"为中心，纵向按宽高比扩展 ⇒ 高度扩散比 = 宽高比。
     *
     * 1080×800 时 `aspect = 1.35`；`centerY = 1 - 0.8/2 = 0.6`；
     * `offsetY = 0.6 - 1.35/2 = -0.075`。此时纵向范围是 -0.075 ~ 1.275，
     * 也就是**超出屏幕上下各一点**（由着色器 `smoothstep` 自然淡掉，
     * 视觉上是"光从屏幕外渗进来"）。
     *
     * 若这里错写成竖屏分支，横向会被拉伸比值裁切，光斑变成两条竖条。
     */
    @Test
    fun `landscape bounds expand along the aspect ratio`() {
        val width = 2400f
        val height = 1080f
        val out = AboutEffectMath.boundsFor(width = width, height = height)
        val aspect = width / height
        assertEquals(0f, out[0], 1e-6f)
        assertEquals(1f - 0.8f / 2f - aspect / 2f, out[1], 1e-6f)
        assertEquals(1f, out[2], 1e-6f)
        assertEquals(aspect, out[3], 1e-6f)
    }

    /** 宽 == 高走竖屏分支（`width <= height`，「等于」归竖屏）。 */
    @Test
    fun `square viewport takes the portrait branch`() {
        val out = AboutEffectMath.boundsFor(width = 1000f, height = 1000f)
        assertEquals(0.2f, out[1], 1e-6f)
        assertEquals(0.8f, out[3], 1e-6f)
    }

    // ------------------------------------------------- 颜色循环节奏

    /**
     * 等待时长 = `period * 500` 毫秒（Melox `delay((period * 500).toLong())`）。
     *
     * 浅色 5s ⇒ 2500ms、深色 8s ⇒ 4000ms。**不是** `period * 1000`：
     * 颜色是提前开始下一次过渡、再由弹簧把它拉过去，所以每次只等半个周期，
     * "过渡"与"停顿"各占一半才是持续呼吸的感觉。写成 ×1000 的话，
     * 观感是"停 8 秒、跳一下"——用户会以为动画卡住了。
     */
    @Test
    fun `colour cycle waits half a period`() {
        assertEquals(2500L, AboutEffectMath.colorCycleDelayMillis(AboutEffectConfig.Light))
        assertEquals(4000L, AboutEffectMath.colorCycleDelayMillis(AboutEffectConfig.Dark))
    }

    /**
     * 节奏必须在"能看出来在变"与"不闪"之间：1s ≤ 等待 ≤ 10s。
     *
     * 下界 1s：更短的话颜色一直在换，会变成闪烁（60fps 下每秒换一次颜色是刺眼的）。
     * 上界 10s：更长的话一次会话里（进关于页通常看几秒）根本看不到变化，
     * 用户会判定"光效是静态图"。
     */
    @Test
    fun `colour cycle rhythm stays in the readable window`() {
        listOf(AboutEffectConfig.Light, AboutEffectConfig.Dark).forEach { preset ->
            val delayMs = AboutEffectMath.colorCycleDelayMillis(preset)
            assertTrue("$delayMs ms 太短，颜色会闪烁", delayMs >= 1_000L)
            assertTrue("$delayMs ms 太长，用户看不到颜色在变", delayMs <= 10_000L)
        }
    }

    /**
     * 下一个目标 stage 恒为「当前整数部分 + 1」（Melox `floor(colorStage.value) + 1f`）。
     *
     * 关键在**丢掉小数部分**：弹簧过冲时 `colorStage.value` 可能是 1.03，
     * 下一个目标仍是 2f（不是 2.03f），否则目标会随过冲漂移、整体越跑越快。
     */
    @Test
    fun `next colour stage is the next integer`() {
        assertEquals(1f, AboutEffectMath.nextColorStage(0f), 1e-6f)
        assertEquals(2f, AboutEffectMath.nextColorStage(1.4f), 1e-6f)
        assertEquals(2f, AboutEffectMath.nextColorStage(1.97f), 1e-6f)
        assertEquals(4f, AboutEffectMath.nextColorStage(3.5f), 1e-6f)
    }

    // ------------------------------------------------- 玻璃混色配方

    /**
     * logo 混色：浅色 3 条、深色 3 条，且**深浅不是同一组**。
     *
     * 条数相同但模式不同（浅色 `ColorBurn` 压暗拉高光 / 深色 `ColorDodge` 提亮）——
     * 若两边给出同一个列表，深色下 logo 会糊成一块暗斑（在黑底上压暗等于消失）。
     */
    @Test
    fun `logo blend recipes differ between themes`() {
        val light = AboutBlend.logo(isDark = false)
        val dark = AboutBlend.logo(isDark = true)
        assertEquals(3, light.size)
        assertEquals(3, dark.size)
        assertFalse("深浅两套 logo 混色不能相同", light == dark)
    }

    /**
     * 卡片混色：浅色 2 条、深色 2 条，且不同。
     *
     * 浅色是 `Overlay(蓝) + HardLight(白)`（磨砂玻璃带一丝品牌蓝），
     * 深色是 `Luminosity + PlusDarker`（只借亮度不借色相）。
     */
    @Test
    fun `card blend recipes differ between themes`() {
        val light = AboutBlend.card(isDark = false)
        val dark = AboutBlend.card(isDark = true)
        assertEquals(2, light.size)
        assertEquals(2, dark.size)
        assertFalse("深浅两套卡片混色不能相同", light == dark)
    }
}

/**
 * 降级路径的**纯函数**测试（用户验收要求"API < 33 降级路径要能工作"）。
 *
 * ## 为什么这样做，而不是"跑一遍低版本模拟器"
 *
 * 本机是 API 36 的模拟器，`RuntimeShader` 一直可用 —— 走到降级分支的唯一办法
 * 是造一台 API 32 的机器（本任务没有第二台设备）。于是把闸门抽成
 * [AboutEffectMath.usesRuntimeShaderEffect]：它是**唯一**决定走哪条路的地方，
 * 穷举它的输入等价于穷举"设备能不能画光效"。
 *
 * 没有这条测试的话，降级分支就只有"代码看起来写对了"这一句保证 —— 而那正是
 * 1.3.0 关于页翻车的模式（"看起来搬对了"）。
 */
class AboutEffectFallbackTest {

    /**
     * **API < 33 必须降级**（无论库怎么回答）。
     *
     * API 32 及以下 `android.graphics.RuntimeShader` 类根本不存在，
     * 哪怕 `isRuntimeShaderSupported()` 因为某种原因返回 true 也不能走 ——
     * 那就是 `NoClassDefFoundError`（崩溃，而不是"没有光效"）。
     */
    @Test
    fun `api below 33 always falls back`() {
        listOf(24, 28, 29, 30, 31, 32).forEach { sdk ->
            assertFalse(
                "API $sdk 不应该走着色器光效（RuntimeShader 不存在）",
                AboutEffectMath.usesRuntimeShaderEffect(sdk, runtimeShaderSupported = true),
            )
            assertFalse(
                "API $sdk 不应该走着色器光效",
                AboutEffectMath.usesRuntimeShaderEffect(sdk, runtimeShaderSupported = false),
            )
        }
    }

    /**
     * **API 33+ 但库说不支持** 也要降级。
     *
     * 这是"GPU 真的跑不了 AGSL"的那一格：版本够、类在，但着色器编译/执行不可用
     * （个别模拟器 GPU、部分 OEM 驱动）。此时 `isRuntimeShaderSupported()` 是
     * 唯一可信来源 —— 我们不许因为"版本够"就硬上。
     */
    @Test
    fun `api 33 and above still defers to the library capability`() {
        listOf(33, 34, 35, 36).forEach { sdk ->
            assertTrue(
                "API $sdk + 库支持 ⇒ 应该走着色器光效",
                AboutEffectMath.usesRuntimeShaderEffect(sdk, runtimeShaderSupported = true),
            )
            assertFalse(
                "API $sdk + 库不支持 ⇒ 必须降级（否则会在驱动上崩/黑屏）",
                AboutEffectMath.usesRuntimeShaderEffect(sdk, runtimeShaderSupported = false),
            )
        }
    }

    /**
     * 闸门常量必须与 Android 的引入版本一致（33 = TIRAMISU）。
     *
     * 写成 34 会让 Pixel 4a / 一批 Android 13 设备白白丢掉光效；
     * 写成 32 会在 Android 12L 上崩。
     */
    @Test
    fun `the runtime shader gate is Android 13`() {
        assertEquals(33, AboutEffectMath.RUNTIME_SHADER_MIN_SDK)
    }
}
