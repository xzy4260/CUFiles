package com.cufiles.ui.settings

import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * 「关于」页光效背景的**纯数据 + 纯数学**部分（1.4.0 用户第 ② 条）。
 *
 * ## 为什么要与绘制分开
 *
 * 绘制那一半（`AboutEffectBackground.kt`）要用 `android.graphics.RuntimeShader`，
 * 而 RuntimeShader **只在 Android 13+ 的设备上存在**，JVM 单测里连类都加载不到。
 * 于是把"预设色组 / 颜色插值 / 控制点漂移 / 有效区域"这些**决定画面长什么样**的
 * 计算抽到这里：它们是纯 `FloatArray` 运算，单测能直接覆盖（见
 * `src/test/kotlin/com/cufiles/ui/settings/AboutEffectPresetTest.kt`）。
 *
 * 这样做不是为了"测试覆盖率好看"，而是因为这几处**最容易悄悄错**且**肉眼难发现**：
 *
 * | 计算 | 错了的表现 |
 * |---|---|
 * | [AboutEffectMath.colorsForIndex] 的 `index mod 4` 映射 | 颜色循环顺序反了 —— 只有慢慢盯 30 秒才看得出"颜色往回走" |
 * | [AboutEffectMath.interpolateColors] 的整数/小数部分 | 颜色**跳变**而不是插值过渡（弹簧动画就白做了） |
 * | [AboutEffectMath.animatedPoints] 的相位 | 控制点静止 —— 背景成了静态渐变，与"光在动"完全不像 |
 * | [AboutEffectMath.boundsFor] 的宽高分支 | 竖屏下光斑被压成一条、或横屏下跑出屏幕 |
 *
 * ## 与 Melox 的对应关系
 *
 * 逐行对照 `app/src/main/java/com/melox/player/ui/component/effect/AboutEffectBackground.kt`
 * 的 `AboutEffectConfig` / `AboutEffectPainter`：
 *
 * | Melox | 这里 |
 * |---|---|
 * | `AboutEffectConfig.Config` | [AboutEffectPreset]（同 8 个字段，同顺序） |
 * | `AboutEffectConfig.light` / `dark` | [AboutEffectConfig.Light] / [AboutEffectConfig.Dark]（**数值逐字抄**） |
 * | `forTheme(isDark)` | [AboutEffectConfig.forTheme] |
 * | `AboutEffectPainter.colorsForIndex` | [AboutEffectMath.colorsForIndex] |
 * | `AboutEffectPainter.updateColors` | [AboutEffectMath.interpolateColors] |
 * | `AboutEffectPainter.updatePoints` | [AboutEffectMath.animatedPoints] |
 * | `AboutEffectPainter.updateBounds` | [AboutEffectMath.boundsFor] |
 * | `LaunchedEffect` 里的 `delay(period * 500)` | [AboutEffectMath.colorCycleDelayMillis] |
 *
 * ## 色值为什么是裸 float 数组（不受"禁止 `Color(0x…)` 散落"约束）
 *
 * 这些数组**不是 UI 颜色**，而是 AGSL 着色器的 `uniform vec4 uColors[4]` 输入：
 * 4 个控制点 × RGBA，且**线性分量是预乘（premultiplied）前的原始值** ——
 * 着色器里自己会做 `pointColor.rgb *= pointColor.a`。
 *
 * 换句话说：它们无法用 `Color` 表达（`Color` 是 16 位线性 + 色彩空间，
 * 写进 uniform 需要一轮转换，且会丢掉"同一组里 alpha 各不相同"这种预设语义），
 * 也没有任何语义令牌可以对应 —— 「浅色主题下那个粉紫渐变」不是配色表里的槽位，
 * 它就是这一个背景效果的配方。所以放在这里、并在这个注释里说明来历（Melox 原值）。
 */

/**
 * 一套光效预设（Melox `AboutEffectConfig.Config` 的等价物）。
 *
 * 所有数组的**布局**必须与着色器里的 uniform 声明严格对齐，改动前先读
 * `ABOUT_BACKGROUND_SHADER` 的 uniform 段：
 *
 * ```
 * uniform vec3 uPoints[4];      // 12 float = 4 点 × (x, y, radius)
 * uniform vec4 uColors[4];      // 16 float = 4 点 × RGBA
 * ```
 *
 * @param points 4 个控制点，每点 `(x, y, radius)`，共 12 个 float；取值 0..1 的归一化坐标。
 * @param colors1 / [colors2] / [colors3] 三组颜色，每组 4 点 × RGBA = 16 float。
 *   着色器每 [colorInterpPeriod] 秒把当前颜色从一组插值到下一组（顺序：2 → 1 → 2 → 3）。
 * @param colorInterpPeriod 颜色插值周期（秒），实际等待 = 它 × 0.5 秒。
 * @param lightOffset 加在亮度上的偏移（`color.rgb += oppositeNoise * uLightOffset`）。
 * @param saturateOffset 以噪声为权重往灰度方向拉的比例（0 = 不拉，1 = 完全去色）。
 * @param pointOffset 控制点随时间的漂移幅度（归一化坐标，0.2 = 半径的 20%）。
 */
internal class AboutEffectPreset(
    val points: FloatArray,
    val colors1: FloatArray,
    val colors2: FloatArray,
    val colors3: FloatArray,
    val colorInterpPeriod: Float,
    val lightOffset: Float,
    val saturateOffset: Float,
    val pointOffset: Float,
)

/**
 * 深浅两套预设 —— **数值逐字照抄 Melox**（`AboutEffectConfig.light` / `dark`）。
 *
 * 为什么不能"按我们的配色表重新配一套"：用户这次的批评正是「melox 里那个光效，
 * 摆放你都效仿了吗」。光效的**观感**由这些具体色值决定（浅色是"晨雾粉紫"、
 * 深色是"深蓝紫星云"），换成品牌蓝系就变成另一个东西了。品牌色仍然通过
 * 前景文字 / 卡片描边体现，不通过这个背景。
 */
internal object AboutEffectConfig {

    /** 浅色主题：粉 / 紫 / 蓝的高亮柔光（Melox `light`）。 */
    val Light: AboutEffectPreset = AboutEffectPreset(
        points = floatArrayOf(
            0.8f, 0.2f, 1.0f,
            0.8f, 0.9f, 1.0f,
            0.2f, 0.9f, 1.0f,
            0.2f, 0.2f, 1.0f,
        ),
        colors1 = floatArrayOf(
            1.0f, 0.9f, 0.94f, 1.0f,
            1.0f, 0.84f, 0.89f, 1.0f,
            0.97f, 0.73f, 0.82f, 1.0f,
            0.64f, 0.65f, 0.98f, 1.0f,
        ),
        colors2 = floatArrayOf(
            0.58f, 0.74f, 1.0f, 1.0f,
            1.0f, 0.9f, 0.93f, 1.0f,
            0.74f, 0.76f, 1.0f, 1.0f,
            0.97f, 0.77f, 0.84f, 1.0f,
        ),
        colors3 = floatArrayOf(
            0.98f, 0.86f, 0.9f, 1.0f,
            0.6f, 0.73f, 0.98f, 1.0f,
            0.92f, 0.93f, 1.0f, 1.0f,
            0.56f, 0.69f, 1.0f, 1.0f,
        ),
        colorInterpPeriod = 5f,
        lightOffset = 0.1f,
        saturateOffset = 0.2f,
        pointOffset = 0.2f,
    )

    /** 深色主题：深蓝紫星云（Melox `dark`；alpha 0.4–0.6，靠页面底色压暗）。 */
    val Dark: AboutEffectPreset = AboutEffectPreset(
        points = Light.points,
        colors1 = floatArrayOf(
            0.2f, 0.06f, 0.88f, 0.4f,
            0.3f, 0.14f, 0.55f, 0.5f,
            0.0f, 0.64f, 0.96f, 0.5f,
            0.11f, 0.16f, 0.83f, 0.4f,
        ),
        colors2 = floatArrayOf(
            0.07f, 0.15f, 0.79f, 0.5f,
            0.62f, 0.21f, 0.67f, 0.5f,
            0.06f, 0.25f, 0.84f, 0.5f,
            0.0f, 0.2f, 0.78f, 0.5f,
        ),
        colors3 = floatArrayOf(
            0.58f, 0.3f, 0.74f, 0.4f,
            0.27f, 0.18f, 0.6f, 0.5f,
            0.66f, 0.26f, 0.62f, 0.5f,
            0.12f, 0.16f, 0.7f, 0.6f,
        ),
        colorInterpPeriod = 8f,
        lightOffset = 0f,
        saturateOffset = 0.17f,
        pointOffset = 0.4f,
    )

    /** 按**实际渲染出来的**主题深浅选一套（判据是 `surface.luminance()`，不是 `isSystemInDarkTheme()`）。 */
    fun forTheme(isDark: Boolean): AboutEffectPreset = if (isDark) Dark else Light
}

/**
 * 预设的**纯数学**部分：着色器每一帧要往里灌的那几个 uniform 数组怎么算出来。
 *
 * 全部是 `FloatArray` in / `FloatArray` out，**不分配新对象**（颜色数组每帧都要写，
 * 60fps × 16 float 的临时对象是纯粹的 GC 噪音）—— 这也是 Melox 用"复用一个
 * `colors` / `animatedPoints` 数组 + 缓存上次的值"来写的原因。
 */
internal object AboutEffectMath {

    /** 颜色组数量（`uColors[4]`）。 */
    const val COLOR_SLOTS = 4

    /** 每点分量数（RGBA）。 */
    const val COLOR_COMPONENTS = 4

    /** 控制点数量（`uPoints[4]`）。 */
    const val POINT_SLOTS = 4

    /** 每点分量数（x, y, radius）。 */
    const val POINT_COMPONENTS = 3

    /** `uColors` 需要的 float 数（16）。 */
    const val COLOR_FLOAT_COUNT = COLOR_SLOTS * COLOR_COMPONENTS

    /** `uPointsAnim` 需要的 float 数（8）。 */
    const val ANIMATED_POINT_FLOAT_COUNT = POINT_SLOTS * 2

    /**
     * 颜色槽 → 颜色组的映射：`index mod 4 == 1 → colors1`、`== 3 → colors3`、其余 `colors2`。
     *
     * 这个"2 → 1 → 2 → 3"的顺序是 Melox 的原始配方，**不是笔误**：
     * 它让循环中间那一帧回到 `colors2`，所以观感是"绕一圈回到起点"而不是
     * "1 → 3 直接跳过"。改顺序不会崩，但会让颜色循环看起来反着走。
     */
    fun colorsForIndex(preset: AboutEffectPreset, index: Int): FloatArray =
        when (index.mod(COLOR_SLOTS)) {
            1 -> preset.colors1
            3 -> preset.colors3
            else -> preset.colors2
        }

    /**
     * 按 [stage] 的两组颜色线性插值，写进 [out]。
     *
     * [stage] 是一个"连续递增的整数"：整数部分是颜色组下标，小数部分是插值比例。
     * 弹簧动画（`spring(0.9f, 35f)`）会在两次目标之间产生**过冲**，所以看起来
     * 不是匀速过渡 —— 这正是 Melox 那个"颜色缓慢呼吸"的来源。
     *
     * @param out 长度必须是 [COLOR_FLOAT_COUNT]；返回同一个数组（便于链式/复用）。
     */
    fun interpolateColors(
        preset: AboutEffectPreset,
        stage: Float,
        out: FloatArray = FloatArray(COLOR_FLOAT_COUNT),
    ): FloatArray {
        val base = floor(stage).toInt()
        val fraction = stage - base
        val start = colorsForIndex(preset, base)
        val end = colorsForIndex(preset, base + 1)
        for (index in 0 until COLOR_FLOAT_COUNT) {
            out[index] = start[index] + (end[index] - start[index]) * fraction
        }
        return out
    }

    /**
     * 控制点随时间漂移出的实际坐标（`uPointsAnim[4]` 是 vec2）。
     *
     * 与 Melox 逐字一致：
     * ```
     * animatedX = x0 + sin(time + y0) * pointOffset
     * animatedY = y0 + cos(time + animatedX) * pointOffset
     * ```
     * 注意 Y 用的是**已经漂移过的 X**（不是 `x0`）—— 这让 4 个点不会同相位地
     * 画圈，而是各自错开，观感才像"光在慢慢游"。
     *
     * @param out 长度必须是 [ANIMATED_POINT_FLOAT_COUNT]。
     */
    fun animatedPoints(
        preset: AboutEffectPreset,
        time: Float,
        out: FloatArray = FloatArray(ANIMATED_POINT_FLOAT_COUNT),
    ): FloatArray {
        for (index in 0 until POINT_SLOTS) {
            val sourceX = preset.points[index * POINT_COMPONENTS]
            val sourceY = preset.points[index * POINT_COMPONENTS + 1]
            val animatedX = sourceX + sin(time + sourceY) * preset.pointOffset
            out[index * 2] = animatedX
            out[index * 2 + 1] = sourceY + cos(time + animatedX) * preset.pointOffset
        }
        return out
    }

    /**
     * 光效的**有效区域**（`uBound` = `(offsetX, offsetY, scaleX, scaleY)`）。
     *
     * 光效只占屏幕高度的 80%（`effectHeight = height * 0.8`），而且：
     * - **竖屏（宽 ≤ 高）**：横向铺满，纵向从 20% 处开始 —— 顶部留给头部/顶栏；
     * - **横屏（宽 > 高）**：以 80% 高度为中心，按宽高比扩展成"覆盖整宽"的矩形，
     *   此时纵向会超出屏幕（由着色器的 `smoothstep` 自然淡掉）。
     *
     * 这个分支是"横屏下光斑不会被压扁"的唯一保证。
     *
     * @param out 长度必须是 4。
     */
    fun boundsFor(
        width: Float,
        height: Float,
        out: FloatArray = FloatArray(4),
    ): FloatArray {
        val effectHeight = height * 0.8f
        val heightRatio = effectHeight / height
        if (width <= height) {
            out[0] = 0f
            out[1] = 1f - heightRatio
            out[2] = 1f
            out[3] = heightRatio
        } else {
            val aspectRatio = width / height
            val centerY = 1f - heightRatio / 2f
            out[0] = 0f
            out[1] = centerY - aspectRatio / 2f
            out[2] = 1f
            out[3] = aspectRatio
        }
        return out
    }

    /**
     * 两次颜色切换之间的等待毫秒数（Melox `delay((period * 500).toLong())`）。
     *
     * `period` 是秒，× 500 得毫秒 ⇒ `period = 5f` → 2500ms、`8f` → 4000ms。
     * 注意**不是** `period * 1000`：颜色是**提前**开始下一次过渡再让弹簧把它拉过去，
     * 所以每次只等半个周期 —— 这样"过渡中"和"停顿"各占一半，看起来是持续的呼吸，
     * 而不是"停 4 秒、跳一下"。
     */
    fun colorCycleDelayMillis(preset: AboutEffectPreset): Long =
        (preset.colorInterpPeriod * 500f).toLong()

    /**
     * Android 版本闸门：**能不能**走着色器光效。
     *
     * ## 为什么把这个判断写成纯函数
     *
     * `RuntimeShader` 是 API 33（T）才引入的类，低版本上不仅画不出来，**类都加载
     * 不到**（`NoClassDefFoundError`）—— 所以判定必须发生在 `@RequiresApi` 的
     * Composable 之外。但这个"能不能"同时又是一个**可以穷举的布尔函数**：
     * 写成纯函数就能让 JVM 单测覆盖 `API < 33` 那一侧（本机 emulator 是 API 36，
     * 走不到降级分支，没有这个测试就完全没有证据说"降级是好的"）。
     *
     * @param sdkInt 设备的 `Build.VERSION.SDK_INT`。
     * @param runtimeShaderSupported `miuix-material` 的 `isRuntimeShaderSupported()`
     *   —— 当前实现就是同一条 `SDK_INT >= TIRAMISU`，但库将来若改成"检测 GPU
     *   是否真的支持"，我们会自动跟上（见 `ui/glass/GlassSupport.kt` 的同一条口径）。
     */
    fun usesRuntimeShaderEffect(sdkInt: Int, runtimeShaderSupported: Boolean): Boolean =
        runtimeShaderSupported && sdkInt >= RUNTIME_SHADER_MIN_SDK

    /**
     * 着色器光效要求的最低 API（Android 13 / T）。
     *
     * 与 `android.graphics.RuntimeShader` 的引入版本一致；也与
     * `GlassSupport.RUNTIME_SHADER_MIN_SDK` 同值（那是另一处独立声明，
     * 语义不同：那边管"玻璃"，这边管"关于页光效"，但下限同源）。
     */
    const val RUNTIME_SHADER_MIN_SDK: Int = 33

    /**
     * 颜色循环的**下一个**目标 stage（整数）。
     *
     * 从当前 stage 的整数部分 +1 开始（浮点部分被丢弃，因为弹簧会把
     * 上一次过冲/未完成的部分重新拉向新的整数目标）。
     */
    fun nextColorStage(current: Float): Float = floor(current) + 1f
}

/**
 * 关于页两处玻璃层的**混色配方**（`textureBlur` 的 `colors` 参数）。
 *
 * Melox 里这些 `BlendColorEntry` 直接写在 `AboutScreen.kt` 的 `remember(isDark) {}` 里，
 * 每处 3~2 条。搬到本文件是因为它们与光效预设属于**同一类东西**：
 * 「这套观感的配方数值」，不是任何语义令牌能表达的槽位
 * （`ColorBurn` / `ColorDodge` / `Lab` 这类混合模式本身就是配方的一部分）。
 *
 * ⚠️ 这是本工程**唯一**允许出现字面色值的地方（除 `theme/CuFilesColorSchemes.kt`），
 * 理由见 [AboutEffectPreset] 的注释。**不允许**在 `AboutScreen.kt` 里再写一份 ——
 * 深浅两套 + 两处玻璃 = 4 组配方会散成 10 条字面色值，那就真的失控了。
 *
 * ## 颜色为什么要用 alpha
 *
 * `BlendColorEntry` 的 `color` 是**混合用的涂层**而不是填充色。以浅色 logo 为例：
 * `ColorBurn` 先把底图压暗（0xCC 的 80% 灰），再用 `LinearLight` 把金属高光拉回来 ——
 * 这两步合起来才是 Melox 那个"银灰金属圆盘"。只给一条 `srcOver` 灰会得到一个
 * 没有高光的死板方块。
 */
internal object AboutBlend {

    /**
     * 巨型 logo / 应用名的纹理模糊混色。
     *
     * 浅色用 `ColorBurn + LinearLight + Lab`（压暗 → 拉高光 → 保色相），
     * 深色换成 `ColorDodge + LinearLight + Lab`（提亮而不是压暗，否则在黑底上没层次）。
     */
    fun logo(isDark: Boolean): List<BlendColorEntry> = if (isDark) {
        listOf(
            BlendColorEntry(Color(0xE6A1A1A1), BlurBlendMode.ColorDodge),
            BlendColorEntry(Color(0x4DE6E6E6), BlurBlendMode.LinearLight),
            BlendColorEntry(Color(0xFF1AF500), BlurBlendMode.Lab),
        )
    } else {
        listOf(
            BlendColorEntry(Color(0xCC4A4A4A), BlurBlendMode.ColorBurn),
            BlendColorEntry(Color(0xFF4F4F4F), BlurBlendMode.LinearLight),
            BlendColorEntry(Color(0xFF1AF200), BlurBlendMode.Lab),
        )
    }

    /**
     * 内容卡片的纹理模糊混色。
     *
     * 浅色是 `Overlay(蓝) + HardLight(白)`：蓝色涂层让卡片带一层极淡的品牌蓝，
     * 白 `HardLight` 把胶片高光压出来 —— 所以卡片看起来是"一块磨砂玻璃"而不是灰纸。
     * 深色换成 `Luminosity + PlusDarker`：只借亮度不借色相，再压暗一档。
     */
    fun card(isDark: Boolean): List<BlendColorEntry> = if (isDark) {
        listOf(
            BlendColorEntry(Color(0x4DA9A9A9), BlurBlendMode.Luminosity),
            BlendColorEntry(Color(0x1A9C9C9C), BlurBlendMode.PlusDarker),
        )
    } else {
        listOf(
            BlendColorEntry(Color(0x340034F9), BlurBlendMode.Overlay),
            BlendColorEntry(Color(0xB3FFFFFF), BlurBlendMode.HardLight),
        )
    }
}
