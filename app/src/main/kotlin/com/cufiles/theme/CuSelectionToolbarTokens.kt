package com.cufiles.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 应用内文字选区浮层的**主题令牌**（0.1.24 t4）。
 *
 * ## 登记（本文件头）
 *
 * 本文件是 0.1.24 t4 **新增**的令牌文件。约定：
 *
 * - **全部令牌都有默认值**（要么在这里给字面值，要么由 [MiuixTheme.colorScheme] 派生），
 *   不存在"忘记提供就崩"的路径。
 * - `ui/` 层**不得**出现字面色值 —— 这里与 `CuFilesColorSchemes.kt` /
 *   `CuFilesIconTints.kt` 一样，是**允许**出现字面色值的地方。
 * - 浅色 / 深色（纯黑）两套分别给值，取值口径见各自的注释。
 *
 * ## 为什么不直接用 `colorScheme` 的现成槽位
 *
 * 浮层要同时满足三条，恰好落在几个槽位的**交集之外**：
 *
 * 1. **它压在文字之上**，底色必须比"卡片"更明确地与文字区分（否则浮在白卡片上的
 *    白浮层看不见）⇒ 用 `surfaceContainerHigh`（浅色 `#EBEDF0` / 深色 `#262629`）
 *    而不是 `surfaceContainer`；
 * 2. **危险色**（剪切是唯一会"删掉内容"的动作）不能借 `error` ——
 *    `error` 在本工程里是"出错"的语义，用它标"剪切"会让用户以为出错了；
 * 3. **选中项 / 按压态**需要比浮层底再亮/暗一档，`onSurface` 的低 alpha 叠加即可，
 *    不必新增色号。
 *
 * @property container 浮层底色。
 * @property content 文字 / 图标色。
 * @property divider 动作之间的竖向分隔线。
 * @property pressed 按压态叠加（画在底色之上）。
 */
@Immutable
data class CuSelectionToolbarColors(
    val container: Color,
    val content: Color,
    val divider: Color,
    val pressed: Color,
)

/**
 * 选区浮层配色 —— **浅色 / 深色（纯黑）各一套**。
 *
 * 判深浅必须看**当前渲染的配色**（`background.luminance()`），
 * 不能用 `isSystemInDarkTheme()`：本应用「应用浅色 + 系统深色」是合法状态
 * （见 `theme/CuFilesTheme.kt` 与 `CuSwitchTrack` 踩过的同一个坑）。
 */
@Composable
fun cuSelectionToolbarColors(): CuSelectionToolbarColors {
    val scheme = MiuixTheme.colorScheme
    val dark = scheme.background.luminance() < 0.5f
    return if (dark) {
        CuSelectionToolbarColors(
            // 深色（纯黑）下：浮层必须比页面底（#000000）与卡片（#1F1F22）都亮一档，
            // 否则压在纯黑上是"看不见的"。取 `surfaceContainerHigh`。
            container = scheme.surfaceContainerHigh,
            content = scheme.onSurface,
            divider = scheme.dividerLine,
            pressed = scheme.onSurface.copy(alpha = 0.10f),
        )
    } else {
        CuSelectionToolbarColors(
            // 浅色下：卡片是纯白，浮层压在白上必须有灰度差 ⇒ 同样取 `surfaceContainerHigh`
            // （#EBEDF0）。**不是** `surfaceContainer`（纯白）。
            container = scheme.surfaceContainerHigh,
            content = scheme.onSurface,
            divider = scheme.dividerLine,
            pressed = scheme.onSurface.copy(alpha = 0.06f),
        )
    }
}

/**
 * 选区浮层的**尺寸令牌**（0.1.24 t4）。
 *
 * 口径：与 miuix 的浮层家族同档（`GlassPopupDefaults.ItemMinHeight = 44dp`、
 * `CornerRadius = 24dp`），但**不是照抄** —— 文字浮层是"一排文字按钮"，
 * 与"图标 + 文字 + 勾"的菜单行在密度上不同。
 */
object CuSelectionToolbarMetrics {

    /** 浮层圆角。 */
    val CornerRadius: Dp = 18.dp

    /** 浮层上下内边距。 */
    val ContentPaddingVertical: Dp = 6.dp

    /** 浮层左右内边距。 */
    val ContentPaddingHorizontal: Dp = 6.dp

    /** 单个动作的最小宽度（保证四个动作的触达面积）。 */
    val ActionMinWidth: Dp = 56.dp

    /** 单个动作的高度。 */
    val ActionHeight: Dp = 40.dp

    /** 单个动作的左右内边距。 */
    val ActionPaddingHorizontal: Dp = 14.dp

    /** 动作文字字号。 */
    val ActionFontSize: androidx.compose.ui.unit.TextUnit =
        androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)

    /** 动作之间的竖向分隔线宽度。 */
    val DividerWidth: Dp = 1.dp

    /** 分隔线高度（比动作矮，不顶到浮层圆角）。 */
    val DividerHeight: Dp = 18.dp

    /** 浮层与窗口边缘的最小距离。 */
    val SafeMargin: Dp = 12.dp

    /** 浮层与选区之间的竖向间隙。 */
    val SelectionGap: Dp = 8.dp

    /** 浮层阴影高度（miuix 浮层同档）。 */
    val Elevation: Dp = 6.dp

    /** 进场 / 退场的位移量（dp）。 */
    val EnterTravel: Dp = 6.dp
}
