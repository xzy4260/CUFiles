package com.cufiles.ui.glass

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.BackdropEffectScope
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.ProgressiveBlur
import top.yukonga.miuix.kmp.blur.blendColors
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.progressiveBlur
import top.yukonga.miuix.kmp.material.isRenderEffectSupported
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * **渐进模糊顶栏** —— 用户 0.1.23 第 ① 条要求"设置页与编辑网络存储的顶栏都用
 * Nexio 同款模糊"。
 *
 * ## 用户原话
 *
 * > 「对于**设置页**和**编辑网络存储**界面的顶栏，都采用 **Nexio 一样的模糊效果**」
 *
 * ## 参数全部来自 `NexioUI` 的 `ProgressiveBlurTopBar`，不自造
 *
 * | 参数 | 值 | 出处 |
 * |---|---|---|
 * | 最大模糊半径 | **10.8dp** | `nexioui/.../progressiveblurtopbar/ProgressiveBlurTopBar.kt:66-76`（`BlurMaxRadius`）；同一文件里 `CouiReferenceBlurRadius` 也是 10.8dp —— 两处互相印证，不是抄错 |
 * | 顶部渐隐参考高度 | **96dp** | 同上 `CouiFadeHeight`（COUI 原生顶栏 `TopAppBarSurface` 的值） |
 * | 无状态栏时额外收窄 | **8dp** | 同上 `NoStatusBarBlurReduction` |
 * | 渐隐起点 | **0.88** | 同上 `edgeFadeStart` 默认值 |
 * | 叠色浓度 | **0.2** | 同上 `tintIntensity` 默认值 |
 * | 方向 | 上浓下淡（`ProgressiveBlur.Top`） | 同上（顶栏的糊"从顶边最强、向下收到 0"） |
 *
 * `docs/NEXIO-UI-SPEC.md` §5.4 与 §3.4 记的是同一组数（10.8dp / 96dp / 8dp）。
 *
 * ## 为什么**只能**做模糊，不能做液态玻璃
 *
 * `GlassPopupVisuals` 只有 **6 个字段**（`style / alpha / stroke / shadow / material /
 * containerColor`，见 `GlassSupport.kt` 与 NEXIO-UI-SPEC 附录 B 的 `javap`），
 * **没有** `refractIOR` / `lightIntensity` / `lightDirection` / `bodyDensity` 这类旋钮。
 * 所以"Nexio 同款"在这里的**可达范围**就是这条渐进模糊带本身 —— 那是它顶栏视觉的
 * 主体（用户看到的"内容从顶栏下面糊穿过去"），而折射/方向光那一层在本库内做不到。
 * 这条差距写在 `docs/T2-GESTURE-AND-BLUR.md` §3，不假装做到了。
 *
 * ## 三级降级（与 Nexio 的 `ProgressiveBlurTopBar` 同一条梯子）
 *
 * ```
 * ① RuntimeShader 可用（API 33+） → 真渐进：backdrop + progressiveBlur(10.8dp)
 * ② 只有 RenderEffect（API 31/32） → 均匀模糊 10.8dp（做不出渐变，但不退成纯色）
 * ③ 都没有                     → 纯色渐变遮罩（Brush.verticalGradient，不模糊）
 * ```
 *
 * 第 ③ 档不是"偷懒"：`GlassSupport` 的能力判据要求**模糊 ∧ 着色**双条件
 * （NEXIO-UI-SPEC §5.5 第 4 条），只有模糊没有着色会画出"透明块"，比纯色更糟。
 * 而"顶栏完全不透明"会让用户在滚动时看不到内容从下面穿过 —— 那正是这一条要修的
 * 观感，所以兜底也要给一条**渐变**（模拟"内容被顶栏吃掉"的视觉层次）。
 *
 * ## 为什么 `backdrop` 由调用方给，而不是本组件自己录
 *
 * 录制层必须挂在**内容区**上（`Modifier.layerBackdrop`），且**不能包含顶栏自己**
 * （采到自己会在边缘出现一圈鬼影 —— NEXIO-UI-SPEC §5.5 第 3 条）。这两件事只有页面
 * 骨架知道该往哪儿挂，所以本组件只**消费** backdrop（与 `CuTopBarBackdrop` 的
 * `LocalCuTopBarBackdrop` 同一个口径）。
 *
 * @param backdrop 内容区的录制层。`null` ⇒ 直接走第 ③ 档（纯色渐变）。
 * @param modifier 修饰符（通常只用来定位）。
 * @param height 模糊带高度。默认按 Nexio 的规则算：`72dp + 状态栏高 − 8dp`。
 * @param tintIntensity 叠在模糊层上的表面色浓度（0 = 纯模糊）。
 * @param tintColor 叠色，默认 `colorScheme.surface`。
 * @param content 顶栏内容（标题 / 返回 / 动作）。**画在模糊层之上**，不受模糊影响。
 */
@Composable
fun CuProgressiveBlurTopBar(
    backdrop: Backdrop?,
    modifier: Modifier = Modifier,
    height: Dp = Dp.Unspecified,
    tintIntensity: Float = CuTopBarTintIntensity,
    tintColor: Color = MiuixTheme.colorScheme.surface,
    edgeFadeStart: Float = CuTopBarEdgeFadeStart,
    reveal: Float = 1f,
    content: @Composable BoxScope.() -> Unit = {},
) {
    val statusBarHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Nexio 的高度规则（`ProgressiveBlurTopBar.kt` 的 `totalHeight` / `couiHeightReduction`）：
    //
    // - 有状态栏 → `72dp + 状态栏高`，再按 COUI 档收 8dp（`couiHeightReduction`）；
    // - 无状态栏 → `72dp − 8dp`（`NoStatusBarBlurReduction`）；
    // - 都没有 → 120dp 兜底（Nexio 原值，用于分屏/折叠等量不到 inset 的场合）。
    //
    // 不写成"固定 96dp"是因为 10.8dp 的模糊要**收得开**才看不出边界：
    // 糊带太薄时，半径还没降到 0 就被截断，顶栏下沿会出现一条硬线（比不做更糟）。
    val totalHeight = if (height != Dp.Unspecified) {
        height
    } else {
        when {
            statusBarHeight > 0.dp -> CuTopBarBaseHeight + statusBarHeight - CuTopBarHeightReduction
            else -> CuTopBarBaseHeight - CuNoStatusBarBlurReduction
        }
    }

    // `reveal` 直接落到绘制层的 alpha 上（不参与布局、不驱动内容重排）。
    //
    // 为什么要这个参数：设置页在**未滚动**时顶栏下方什么内容都没有，此时糊带
    // 若以 1.0 画出来，叠的是 `surface`(#FFFFFF) 而页面底是 `background`(#F2F3F5)
    // —— 那正是 1.7.2 修掉的「顶栏与下方背景有差异」。所以静止时 alpha = 0
    // （顶栏区域原样露出页面底色，与改前逐像素一致），滚动后才淡入糊带。
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(totalHeight)
            .graphicsLayer { alpha = reveal.coerceIn(0f, 1f) },
    ) {
        when {
            // ① 真渐进模糊（API 33+）
            backdrop != null && isRuntimeShaderSupported() -> ProgressiveBlurLayer(
                backdrop = backdrop,
                tintColor = tintColor,
                tintIntensity = tintIntensity,
                edgeFadeStart = edgeFadeStart,
            )

            // ② 只有 RenderEffect：均匀模糊（做不出渐变，但比纯色接近目标）
            backdrop != null && isRenderEffectSupported() -> UniformBlurLayer(
                backdrop = backdrop,
                tintColor = tintColor,
                tintIntensity = tintIntensity,
            )

            // ③ 兜底：纯色渐变遮罩
            else -> ProgressiveBlurGradientMask(
                tintColor = tintColor,
                tintIntensity = tintIntensity,
            )
        }
        content()
    }
}

/**
 * ① 真渐进模糊：`progressiveBlur(10.8dp, ProgressiveBlur.Top)`。
 *
 * ## `effects` / `shape` 两个 lambda 必须 `remember`
 *
 * NEXIO-UI-SPEC §5.5 第 1 条：`drawBackdrop` 按**引用**比较 `shape` / `effects`，
 * 每帧新建 lambda 会让节点**重新录制采样层** —— 这是最隐蔽的性能坑（表现为
 * "滚动时掉帧，但看不出哪一步慢"）。所以两个 lambda 都 `remember` 住，
 * 依赖只有真正会变的 `tintColor` / `tintIntensity` / `edgeFadeStart`。
 */
@Composable
private fun ProgressiveBlurLayer(
    backdrop: Backdrop,
    tintColor: Color,
    tintIntensity: Float,
    edgeFadeStart: Float,
) {
    val density = LocalDensity.current
    val maxRadiusPx = with(density) { CuTopBarBlurMaxRadius.toPx() }

    val shapeBlock: () -> Shape = remember { { RectangleShape } }
    val gradient = remember(edgeFadeStart) {
        // 从顶边（强）到底边（0）的线性渐变。`endFraction = edgeFadeStart`
        // （Nexio 默认 0.88）意味着**最后 12%** 才开始真正收到 0 ——
        // 于是顶栏下沿有一条很短的过渡，内容"从糊里浮出来"而不是"啪一下变清"。
        ProgressiveBlur(
            angle = 90f,
            startFraction = 0f,
            endFraction = edgeFadeStart,
            // Nexio 用的是 1f（线性）；这里保持线性，不自造曲线。
            curve = 1f,
        )
    }
    val effects: BackdropEffectScope.() -> Unit =
        remember(maxRadiusPx, tintColor, tintIntensity) {
            {
                // 垂直方向是主方向：顶栏的糊是"上下渐变"，横向不糊。
                // radiusY = 0 ⇒ 每一行内部（横向）是均匀的，只有纵向在收 ——
                // 与 Nexio 的 `maxRadius` 语义一致（它的 AGSL 也是按 Y 收半径）。
                progressiveBlur(
                    radiusX = 0f,
                    radiusY = maxRadiusPx,
                    gradient = gradient,
                )
                // 叠一层表面色：纯模糊会让顶栏看起来"透得过头"，
                // 0.2 是 Nexio 的默认浓度（`tintIntensity = 0.2f`）。
                if (tintIntensity > 0f) {
                    blendColors(tintOverlay(tintColor, tintIntensity))
                }
            }
        }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBackdrop(
                backdrop = backdrop,
                shape = shapeBlock,
                effects = effects,
                // `progressiveGradient` 必须与 effects 里的 `progressiveBlur` **配对**：
                // 库的注释原文是 "Requires a matching [progressiveBlur] in [effects]"，
                // 少了它只是均匀模糊（渐变白设）。
                progressiveGradient = gradient,
            ),
    )
}

/**
 * ② 只有 `RenderEffect` 时的均匀模糊（API 31/32）。
 *
 * 做不出"随 Y 收到 0"，但仍是真模糊 —— 用户至少能看到内容从顶栏下面糊过去，
 * 而不是一堵纯色墙。浓度按 [CuTopBarTintIntensity] 叠色，保证文字仍可读。
 */
@Composable
private fun UniformBlurLayer(
    backdrop: Backdrop,
    tintColor: Color,
    tintIntensity: Float,
) {
    val density = LocalDensity.current
    val radiusPx = with(density) { CuTopBarBlurMaxRadius.toPx() }
    val shapeBlock: () -> Shape = remember { { RectangleShape } }
    val effects: BackdropEffectScope.() -> Unit =
        remember(radiusPx, tintColor, tintIntensity) {
            {
                // 均匀模糊：不传 gradient ⇒ 半径在整块上是常数。
                blur(radiusX = radiusPx, radiusY = radiusPx)
                if (tintIntensity > 0f) {
                    blendColors(tintOverlay(tintColor, tintIntensity))
                }
            }
        }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBackdrop(
                backdrop = backdrop,
                shape = shapeBlock,
                effects = effects,
            ),
    )
}

/**
 * 把"顶栏叠色"包成库的 [BlurColors]。
 *
 * 只有一个 blend 条目、`SrcOver`（默认）—— 也就是"在模糊结果上盖一层半透明表面色"。
 * `brightness/contrast/saturation` 全部取恒等值（0 / 1 / 1）：我们只要叠色，
 * 不要调色（调色会让顶栏与页面其它地方的色调对不上）。
 */
private fun tintOverlay(color: Color, intensity: Float): BlurColors =
    BlurColors(
        blendColors = listOf(BlendColorEntry(color.copy(alpha = intensity))),
        brightness = 0f,
        contrast = 1f,
        saturation = 1f,
    )

/**
 * ③ 兜底：纯色纵向渐变遮罩（**不模糊**）。
 *
 * 色标取自 Nexio 的 `ProgressiveBlurGradientMask`：
 * `0.0 → 0.98` / `0.4 → 0.92` / `0.7 → 0.6` / `1.0 → 0.0`。
 *
 * 为什么兜底也要**渐变**而不是一条实色：实色顶栏会把"内容从下面穿过"这件事
 * 完全遮掉，用户在滚动时看不出列表还在动 —— 那正是用户要改的观感。
 * 渐变至少保留了"内容在顶栏下沿被吃掉"的层次。
 */
@Composable
private fun ProgressiveBlurGradientMask(
    tintColor: Color,
    tintIntensity: Float,
) {
    val base = tintColor.copy(alpha = (tintIntensity + 0.78f).coerceIn(0f, 1f))
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0.0f to base.copy(alpha = 0.98f),
                        0.4f to base.copy(alpha = 0.92f),
                        0.7f to base.copy(alpha = 0.60f),
                        1.0f to base.copy(alpha = 0.00f),
                    ),
                ),
            ),
    )
}

// ═══════════════════════ Nexio 参数（唯一真值源）═══════════════════════

/**
 * 顶部最大模糊半径：**10.8dp**。
 *
 * 出处 `NexioUI/nexioui/src/commonMain/kotlin/com/haooz/nexioui/progressiveblurtopbar/ProgressiveBlurTopBar.kt:66-76`
 * （`BlurMaxRadius`）。同文件 `CouiReferenceBlurRadius` 也是 10.8dp。
 *
 * **为什么不是"更大更糊就好"**：10.8dp 在 2.625 density 上是 28.35px，
 * 大约是顶栏字高（19sp ≈ 50px）的一半 —— 文字边缘刚好糊成"色块"而不是
 * "认不出的斑"。再大（≥16dp）在顶栏这么薄的一层里会用不满，半径还没降完就被裁断。
 */
val CuTopBarBlurMaxRadius: Dp = 10.8.dp

/** 顶栏基准高度（Nexio 的 `72.dp`，不含状态栏）。 */
val CuTopBarBaseHeight: Dp = 72.dp

/**
 * COUI 档的高度收窄量：**8dp**。
 *
 * Nexio 的 `couiHeightReduction` —— 参考项目的顶栏整体比 Miuix 原生收 8dp，
 * 我们照同一档收，否则"同款"只在参数上成立、几何上不一致。
 */
val CuTopBarHeightReduction: Dp = 8.dp

/** 顶部没有状态栏时额外收窄的量：**8dp**（Nexio `NoStatusBarBlurReduction`）。 */
val CuNoStatusBarBlurReduction: Dp = 8.dp

/** 叠在模糊层上的表面色浓度：**0.2**（Nexio `tintIntensity` 默认值）。 */
const val CuTopBarTintIntensity: Float = 0.2f

/** 底端透明淡出起点（相对糊层高度）：**0.88**（Nexio `edgeFadeStart` 默认值）。 */
const val CuTopBarEdgeFadeStart: Float = 0.88f
