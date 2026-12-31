package com.cufiles.ui.settings

import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.material.RuntimeShader
import top.yukonga.miuix.kmp.material.asBrush
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 「关于」页的**运行时着色器光效背景** —— Melox `AboutEffectBackground` 的完整复刻。
 *
 * 1.4.0 用户第 ② 条原话：
 *
 * > 「**那个关于页，你还在用那个狗屎关于一样的界面只是挪进了新页面里，有病吗，
 * > melox 里那个光效，摆放你都效仿了吗**」
 *
 * 上一版把旧的内嵌卡片原样挪进独立页面，**既没有光效背景、也没照它的摆放**。
 * 本文件补的是前半句：Melox 关于页那个**缓慢呼吸的粉紫/蓝紫渐变**，是由
 * `android.graphics.RuntimeShader`（AGSL）+ 弹簧驱动的颜色循环画出来的。
 *
 * ## 三层结构（与 Melox 逐层对应）
 *
 * ```
 * Box(fillMaxSize)                       ← 页面
 *  ├─ Spacer(fillMaxSize)  ← 画 surface 底色 + 着色器光效
 *  │    · aboutEffectDraw(...)   绘制节点：每帧推进 uAnimTime
 *  │    · layerBackdrop(backdrop) 把这一层录成 backdrop，供卡片/logo 采样
 *  └─ content()                   ← 头部 + 列表（在上层）
 * ```
 *
 * ## 为什么必须**降级**
 *
 * `RuntimeShader` 是 API 33（T）才有的类。低版本上不仅画不出来，**类都加载不到**
 * （`NoClassDefFoundError`）。因此 [AboutEffectBackground] 先做两道闸门：
 *
 * 1. `Build.VERSION.SDK_INT < TIRAMISU` —— 硬性版本闸；
 * 2. `!isRuntimeShaderSupported()` —— 问 Miuix（它内部是同一个判据，但将来若改成
 *    检测 GPU 是否真支持，我们会自动跟上，不制造第二个真值源，见 `ui/glass/GlassSupport.kt`）。
 *
 * 任一为真 ⇒ 直接画 `MiuixTheme.colorScheme.surface` 纯色，**结构与内容一模一样**
 * （只少了光效），用户不会看到"关于页在某些设备上是另一个界面"。
 *
 * ## 颜色的来源
 *
 * 三组 `vec4 uColors[4]` 是**预乘前的原始 RGBA**，由 `AboutEffect.kt` 的
 * [AboutEffectConfig] 提供（数值逐字抄 Melox），并由 [AboutEffectMath] 做插值与
 * 控制点漂移。这里只管"把算好的数组灌进 uniform"。
 *
 * @param modifier 页面容器修饰符。
 * @param backgroundModifier 追加在**绘制光效那一层**上的修饰符。目前唯一的用途是
 *   挂 `layerBackdrop` —— 卡片与巨型 logo 的 `textureBlur` 要采样这一层。
 * @param alpha 光效整体的不透明度（0..1）。由调用方用滚动进度驱动，
 *   滚动时 `1f - scrollProgress()` 让光效淡出、只留 surface 底色（Melox 同款）。
 * @param content 上层内容。
 */
@Composable
internal fun AboutEffectBackground(
    modifier: Modifier = Modifier,
    backgroundModifier: Modifier = Modifier,
    alpha: () -> Float = { 1f },
    content: @Composable BoxScope.() -> Unit,
) {
    val shaderSupported = !com.cufiles.data.AppSettings.lightRendering && remember { isRuntimeShaderSupported() }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        !AboutEffectMath.usesRuntimeShaderEffect(Build.VERSION.SDK_INT, shaderSupported)) {
        // 降级：低版本 / GPU 不支持 ⇒ 纯色 surface。结构与可用时完全一致。
        Box(
            modifier = modifier.background(MiuixTheme.colorScheme.surface),
            content = content,
        )
        return
    }
    AboutRuntimeEffectBackground(
        modifier = modifier,
        backgroundModifier = backgroundModifier,
        alpha = alpha,
        content = content,
    )
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun AboutRuntimeEffectBackground(
    modifier: Modifier,
    backgroundModifier: Modifier,
    alpha: () -> Float,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(modifier = modifier) {
        val surface = MiuixTheme.colorScheme.surface
        // 深浅判据是**实际渲染出来的** surface 亮度，不是 isSystemInDarkTheme()：
        // 设置页里的「主题」可以覆盖系统夜间模式，也可能被纯黑开关换成 #000000。
        // 两者相反时用系统值会选到反色的预设（浅色粉紫铺在黑底上，或者反过来）。
        val isDark = surface.luminance() < 0.5f
        val preset = remember(isDark) { AboutEffectConfig.forTheme(isDark) }
        val painter = remember { AboutEffectPainter() }
        val colorStage = remember { Animatable(0f) }

        // 颜色循环：等待半个周期 → 把 stage 弹簧式拉向下一个整数。
        // 弹簧的过冲（dampingRatio = 0.9、stiffness = 35）让"停下"与"过渡"之间
        // 没有硬拐点，观感是持续呼吸而不是定时跳色。
        LaunchedEffect(preset) {
            var targetStage = AboutEffectMath.nextColorStage(colorStage.value)
            while (isActive) {
                delay(AboutEffectMath.colorCycleDelayMillis(preset))
                colorStage.animateTo(
                    targetValue = targetStage,
                    animationSpec = spring(dampingRatio = 0.9f, stiffness = 35f),
                )
                targetStage += 1f
            }
        }

        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .then(backgroundModifier)
                .aboutEffectDraw(
                    painter = painter,
                    preset = preset,
                    surface = surface,
                    colorStage = { colorStage.value },
                    alpha = alpha,
                ),
        )
        content()
    }
}

/**
 * 把一个 [AboutEffectPreset] 换算成着色器 uniform 的**有状态写入器**。
 *
 * 只在值真的变了的时候才 `setFloatUniform`：`setFloatUniform` 会走 JNI 进 Skia
 * 更新 uniform，每帧无差别重灌（分辨率、颜色、控制点全是 24+ 次调用）是白烧 CPU。
 * 缓存判据与 Melox 一致（宽高 / 预设 / colorStage / time 各自一份），**不合并** ——
 * 合并会让"只有颜色在动"的那些帧也重灌控制点。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class AboutEffectPainter {

    /**
     * 惰性编译。**编译失败也要兜住**：AGSL 是逐机型编译器（Mali / Adreno / PowerVR
     * 的 GLSL 前端实现各有差异），个别 OEM 上 `RuntimeShader(source)` 会直接抛
     * `IllegalArgumentException`。那种情况下 [brush] 为 `null`，绘制节点只画 surface，
     * 而不是让整个关于页崩掉 —— 与"SDK 太低"是同一条降级路径。
     */
    private val shader: RuntimeShader? by lazy {
        runCatching {
            RuntimeShader(ABOUT_BACKGROUND_SHADER).also {
                it.setFloatUniform("uTranslateY", 0f)
                it.setFloatUniform("uNoiseScale", 1.5f)
                it.setFloatUniform("uPointRadiusMulti", 1f)
                it.setFloatUniform("uAlphaMulti", 1f)
            }
        }.getOrNull()
    }

    val brush: Brush? get() = shader?.asBrush()

    private val resolution = FloatArray(2)
    private val bounds = FloatArray(4)
    private val colors = FloatArray(AboutEffectMath.COLOR_FLOAT_COUNT)
    private val animatedPoints = FloatArray(AboutEffectMath.ANIMATED_POINT_FLOAT_COUNT)

    private var cachedWidth = Float.NaN
    private var cachedHeight = Float.NaN
    private var cachedPreset: AboutEffectPreset? = null
    private var cachedColorStage = Float.NaN
    private var cachedPointTime = Float.NaN
    private var cachedAnimationTime = Float.NaN

    /** 逐帧把当前状态写进 uniform（值没变的部分跳过）。 */
    fun update(
        width: Float,
        height: Float,
        time: Float,
        preset: AboutEffectPreset,
        colorStage: Float,
    ) {
        val shader = shader ?: return
        if (cachedWidth != width || cachedHeight != height) {
            resolution[0] = width
            resolution[1] = height
            shader.setFloatUniform("uResolution", resolution)
            AboutEffectMath.boundsFor(width, height, bounds)
            shader.setFloatUniform("uBound", bounds)
            cachedWidth = width
            cachedHeight = height
        }
        if (cachedPreset !== preset) {
            shader.setFloatUniform("uPoints", preset.points)
            shader.setFloatUniform("uLightOffset", preset.lightOffset)
            shader.setFloatUniform("uSaturateOffset", preset.saturateOffset)
            cachedPreset = preset
            // 预设变了 ⇒ 颜色与控制点的缓存全部作废（新预设的数组长度可能不同，
            // 更要紧的是"上次写过的是另一套值"）。
            cachedColorStage = Float.NaN
            cachedPointTime = Float.NaN
        }
        if (cachedAnimationTime != time) {
            shader.setFloatUniform("uAnimTime", time)
            cachedAnimationTime = time
        }
        if (cachedColorStage != colorStage) {
            AboutEffectMath.interpolateColors(preset, colorStage, colors)
            shader.setFloatUniform("uColors", colors)
            cachedColorStage = colorStage
        }
        if (cachedPointTime != time) {
            AboutEffectMath.animatedPoints(preset, time, animatedPoints)
            shader.setFloatUniform("uPointsAnim", animatedPoints)
            cachedPointTime = time
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun Modifier.aboutEffectDraw(
    painter: AboutEffectPainter,
    preset: AboutEffectPreset,
    surface: Color,
    colorStage: () -> Float,
    alpha: () -> Float,
): Modifier = this then AboutEffectElement(
    painter = painter,
    preset = preset,
    surface = surface,
    colorStage = colorStage,
    alpha = alpha,
)

/**
 * `ModifierNodeElement` 的三件事：把参数交给节点、参数变了通知节点、
 * 节点上下树时管它的帧循环。
 *
 * 用 `ModifierNodeElement`（而不是 `Modifier.drawBehind {}` + `remember`）的关键理由是
 * **帧循环的生命周期**：绘制节点 `onAttach` 起循环、`onDetach` 撤循环，
 * 与"这一层还在不在树上"精确对齐。用 `LaunchedEffect` + `remember` 也能跑，
 * 但会出现"节点已被回收、协程还在 invalidateDraw"的那几帧。
 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private data class AboutEffectElement(
    val painter: AboutEffectPainter,
    val preset: AboutEffectPreset,
    val surface: Color,
    val colorStage: () -> Float,
    val alpha: () -> Float,
) : ModifierNodeElement<AboutEffectNode>() {
    override fun create(): AboutEffectNode = AboutEffectNode(
        painter = painter,
        preset = preset,
        surface = surface,
        colorStage = colorStage,
        alpha = alpha,
    )

    override fun update(node: AboutEffectNode) {
        node.update(painter, preset, surface, colorStage, alpha)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class AboutEffectNode(
    private var painter: AboutEffectPainter,
    private var preset: AboutEffectPreset,
    private var surface: Color,
    private var colorStage: () -> Float,
    private var alpha: () -> Float,
) : Modifier.Node(), DrawModifierNode {

    private var animationJob: Job? = null

    /**
     * 光效自己的时间轴（秒）。
     *
     * **不能**用 `withFrameNanos` 的绝对时间戳直接当 `uAnimTime`：那样重进制表
     * （切换主题、旋转屏幕）时间会跳变，控制点会瞬移一次。这里记住"这次启动时的
     * 相位"，重新启动后从原处接着走，观感连续。
     */
    private var animationTime = 0f
    private var startOffset = 0f

    override fun onAttach() {
        startAnimation()
    }

    override fun onDetach() {
        stopAnimation()
    }

    fun update(
        painter: AboutEffectPainter,
        preset: AboutEffectPreset,
        surface: Color,
        colorStage: () -> Float,
        alpha: () -> Float,
    ) {
        this.painter = painter
        this.preset = preset
        this.surface = surface
        this.colorStage = colorStage
        this.alpha = alpha
        invalidateDraw()
    }

    private fun startAnimation() {
        stopAnimation()
        startOffset = animationTime
        animationJob = coroutineScope.launch {
            // 0.1.61：不再设 60fps 上限。动画时间直接跟随每一帧的帧时钟，
            // 120Hz / 144Hz 屏上光效的呼吸 / 漂移就以屏幕实际刷新率平滑推进
            // （旧实现硬跳过 16.67ms 以内的帧，把高刷屏强行压回 60Hz）。
            val origin = withFrameNanos { it }
            while (isActive) {
                val frame = withFrameNanos { it }
                animationTime = startOffset + (frame - origin) / 1_000_000_000f
                invalidateDraw()
            }
        }
    }

    private fun stopAnimation() {
        animationJob?.cancel()
        animationJob = null
    }

    override fun ContentDrawScope.draw() {
        // 底色永远先铺：光效是**半透明**的（深色预设 alpha 只有 0.4~0.6），
        // 没有这层 surface，深色下会直接看到聊胜于无的黑。
        drawRect(surface)
        val effectAlpha = alpha()
        if (effectAlpha <= 0f) {
            // 滚动到底时 alpha = 0：直接停掉帧循环，省掉整段"画不可见的东西"。
            stopAnimation()
        } else {
            if (animationJob == null) startAnimation()
            painter.update(
                width = size.width,
                height = size.height,
                time = animationTime,
                preset = preset,
                colorStage = colorStage(),
            )
            painter.brush?.let { brush ->
                drawRect(brush, alpha = effectAlpha)
            }
        }
        drawContent()
    }
}

/**
 * AGSL 着色器源码 —— **逐字取自 Melox**
 * （`AboutEffectBackground.kt` 的 `ABOUT_BACKGROUND_SHADER`）。
 *
 * 不改一个字符的理由：这段代码里的 `perlin` / `gradientNoise` / HSV 往返
 * 一起决定了"光斑边缘有多柔、颗粒有多细、去色有多自然"。任何一处的
 * 公式微调都会让观感变成"另一种滤镜"，而那正是用户说"没效仿"的东西。
 *
 * 几个容易读错的点，标在下面（改之前先看）：
 * - `vUv.y = 1.0 - vUv.y` —— 屏幕坐标左上角是 (0,0)，着色器里 `uv` 的原点在左下；
 *   翻一下才能让 `uPoints` 里的 0.2 / 0.9 与设计稿的"上/下"一致。
 * - `uv -= uBound.xy; uv /= uBound.zw` —— 把 uv 映射进"光效有效区域"（屏高 80%）。
 * - `color.rgb /= color.a` 之后再 `rgb2hsv` —— 因为上面循环里做了
 *   `mix(color.a, pointColor.a, percentage)`，rgb 是**按 alpha 加权的和**，
 *   除回来才是真正的颜色；不除会随着叠加越来越暗。
 * - 最后一行 `+= 10/255 * gradientNoise - 5/255` 是**抖色**（dither），
 *   在 8bit 屏上防止大面积渐变出现色带。
 */
private const val ABOUT_BACKGROUND_SHADER = """
    uniform vec2 uResolution;
    uniform float uAnimTime;
    uniform vec4 uBound;
    uniform float uTranslateY;
    uniform vec3 uPoints[4];
    uniform vec2 uPointsAnim[4];
    uniform vec4 uColors[4];
    uniform float uAlphaMulti;
    uniform float uNoiseScale;
    uniform float uPointRadiusMulti;
    uniform float uSaturateOffset;
    uniform float uLightOffset;

    vec3 rgb2hsv(vec3 c) {
        vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
        vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
        vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
        float d = q.x - min(q.w, q.y);
        float e = 1.0e-10;
        return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
    }

    vec3 hsv2rgb(vec3 c) {
        vec4 K = vec4(1.0, 2.0 / 3.0, 1.0 / 3.0, 3.0);
        vec3 p = abs(fract(c.xxx + K.xyz) * 6.0 - K.www);
        return c.z * mix(K.xxx, clamp(p - K.xxx, 0.0, 1.0), c.y);
    }

    float hash(vec2 p) {
        vec3 p3 = fract(vec3(p.xyx) * 0.13);
        p3 += dot(p3, p3.yzx + 3.333);
        return fract((p3.x + p3.y) * p3.z);
    }

    float perlin(vec2 x) {
        vec2 i = floor(x);
        vec2 f = fract(x);
        float a = hash(i);
        float b = hash(i + vec2(1.0, 0.0));
        float c = hash(i + vec2(0.0, 1.0));
        float d = hash(i + vec2(1.0, 1.0));
        vec2 u = f * f * (3.0 - 2.0 * f);
        return mix(a, b, u.x) + (c - a) * u.y * (1.0 - u.x) +
            (d - b) * u.x * u.y;
    }

    float gradientNoise(in vec2 uv) {
        return fract(52.9829189 * fract(dot(uv, vec2(0.06711056, 0.00583715))));
    }

    vec4 main(vec2 fragCoord) {
        vec2 vUv = fragCoord / uResolution;
        vUv.y = 1.0 - vUv.y;
        vec2 uv = vUv;
        uv -= vec2(0.0, uTranslateY);
        uv.xy -= uBound.xy;
        uv.xy /= uBound.zw;

        vec4 color = vec4(0.0);
        float noiseValue = perlin(vUv * uNoiseScale + vec2(-uAnimTime));

        for (int i = 0; i < 4; i++) {
            vec4 pointColor = uColors[i];
            pointColor.rgb *= pointColor.a;
            vec2 point = uPointsAnim[i];
            float radius = uPoints[i].z * uPointRadiusMulti;
            float distanceToPoint = distance(uv, point);
            float percentage = smoothstep(radius, 0.0, distanceToPoint);
            color.rgb = mix(color.rgb, pointColor.rgb, percentage);
            color.a = mix(color.a, pointColor.a, percentage);
        }

        float oppositeNoise = smoothstep(0.0, 1.0, noiseValue);
        color.rgb /= color.a;
        vec3 hsv = rgb2hsv(color.rgb);
        hsv.y = mix(hsv.y, 0.0, oppositeNoise * uSaturateOffset);
        color.rgb = hsv2rgb(hsv);
        color.rgb += oppositeNoise * uLightOffset;
        color.a = clamp(color.a, 0.0, 1.0) * uAlphaMulti;
        color += (10.0 / 255.0) * gradientNoise(fragCoord.xy) - (5.0 / 255.0);
        return vec4(color.rgb * color.a, color.a);
    }
"""
