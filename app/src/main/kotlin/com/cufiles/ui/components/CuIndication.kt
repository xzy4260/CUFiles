package com.cufiles.ui.components

import androidx.compose.foundation.Indication
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixIndication

/**
 * CUFiles 的按压指示器：**Miuix 的实现，参考项目的浓度**。
 *
 * ## 为什么需要覆盖
 *
 * `MiuixTheme` 内部会把 `LocalIndication` 换成
 * `MiuixIndication(color = buttonPressedOverlay())`，它的默认浓度是
 * **`pressAlpha = 0.078431375f`（= 20/255 = 0.0784）**。
 *
 * 这个数字不是猜的 —— 从本地构件的字节码里读出来的
 * （`miuix-ui 0.9.5-rc03`，`MiuixIndication` 的默认参数构造器）：
 *
 * ```
 * ldc  float 0.078431375f     // pressAlpha（20/255）
 * ldc  float 0.06f            // hoverAlpha
 * ldc  float 0.08f            // focusAlpha
 * ```
 *
 * 参考项目（`NexioSchedule`）改成 **0.10**：
 *
 * | 状态 | NexioUI | Miuix（现状） |
 * |---|---|---|
 * | press | **0.10f** | 0.0784 |
 * | hold-down | **0.10f** | 0.0784 |
 * | hover | 0.06f | 0.06f（相同，不动） |
 * | focus | 0.08f | 0.08f（相同，不动） |
 *
 * ### 为什么本工程更该取 0.10
 *
 * 0.0784 是 Miuix 为了压"叠加态上限"（hover 0.06 + press 0.0784 = 0.138）调低的。
 * 但 CUFiles 的 `clickable` **大量挂在整行 / 整卡**上（文件行、设置项、授权卡），
 * 这些行的底色是 `surfaceContainer`：
 *
 * | 底色 | 0.0784 叠加后的差 | 0.10 叠加后的差 |
 * |---|---|---|
 * | 浅色 `#FFFFFF` | 20/255 × 0.0784 ≈ **1.6/255** | ≈ **2.0/255** |
 * | 深色 `#1F1F22` | 更小（底本身很暗，叠上去的淡色也暗） | 略大 |
 *
 * 逐点取色时 0.0784 在一整行白卡上只有 1~2 个灰阶 —— 读不出"按下了"。
 * 0.10 稍好，但**真正让按压可读的是 `CuPressFeedback`（缩放 0.90 + 内容 alpha 0.6，
 * 见 `ui/browser/CuPressFeedback.kt`）** —— 指示器只是"整行/整卡"这类没有缩放的
 * 落点上的兜底。这里取 0.10 是"与参考项目对齐 + 形状一个字不改"的最小改动。
 *
 * ## 为什么只换浓度、不换实现
 *
 * 参考项目的 `NexioIndication` 是它自己写的一套（连弹簧都不同：
 * 按下 `damping 1.0 / response 0.2`）。整套换掉会让**全站按压手感**变一次，
 * 而本轮的问题是"返回动画"与"配色/度量"，不是按压弹簧。
 *
 * 所以这里继续用 `MiuixIndication`（绘制路径、弹簧、`hold-down` 的
 * `PRESS_RELEASE_HOLD_MS` 全部不动），**只把 `pressAlpha` 一维提到 0.10**。
 * `hoverAlpha` / `focusAlpha` **显式传 Miuix 原值**，因为它们本来就和参考项目一致；
 * 不显式传的话将来 Miuix 改默认值会静默带走这两个维度（这里要的是"只动一维"）。
 *
 * ## ⚠️ 装配位置：必须包在 `MiuixTheme` **内部**
 *
 * `MiuixTheme` 自己会用 `CompositionLocalProvider` 覆盖 `LocalIndication`。
 * 在它**外面**提供会被它盖掉（这是参考项目也踩过、并在 `NexioTheme.kt:44-56`
 * 写成注释的坑）。装配点在 `theme/ThemeEngines.kt` 的 `MiuixThemeEngine.Content`。
 */
@Composable
fun rememberCuIndication(): Indication {
    // 覆盖层的**颜色**取当前主题的 `onSurface`（与 Miuix 自己的 `buttonPressedOverlay()`
    // 同源口径）：浅色下压深、深色下压亮，方向永远正确。
    //
    // 浓度由 `pressAlpha` 参数单独控制，所以这里不再自己 `copy(alpha = …)` ——
    // 那会**乘两次**（color 的 alpha × pressAlpha），浓度变成 0.10 × 0.10 = 0.01。
    val base = MiuixTheme.colorScheme.onSurface
    return remember(base) {
        MiuixIndication(
            color = base,
            pressAlpha = CuPressedAlpha,
            // 这两个与参考项目一致，显式写出以防 Miuix 换默认值（见上面注释）。
            hoverAlpha = MiuixHoverAlpha,
            focusAlpha = MiuixFocusAlpha,
        )
    }
}

/**
 * 按压覆盖层浓度：**0.10**（Miuix 默认 `0.078431375f` = 20/255）。
 *
 * 取值依据见 [rememberCuIndication]。这是本轮唯一变的一维。
 */
const val CuPressedAlpha = 0.10f

/** hover 浓度：与 Miuix 默认值**相同**（`0.06f`），显式写出只为钉住它。 */
const val MiuixHoverAlpha = 0.06f

/** focus 浓度：与 Miuix 默认值**相同**（`0.08f`），显式写出只为钉住它。 */
const val MiuixFocusAlpha = 0.08f
