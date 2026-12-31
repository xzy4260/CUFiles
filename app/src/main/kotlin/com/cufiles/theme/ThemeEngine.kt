package com.cufiles.theme

import androidx.compose.runtime.Composable

/**
 * 每种视觉语言都必须实现的契约。
 *
 * 应用界面**永远不直接**调用 `MiuixTheme` / `MaterialTheme`，而是统一走
 * [CuFilesTheme] → [ThemeDispatch] 选出的引擎。这样以后实现真正的 MD2 / MD3E
 * 渲染时，只需要实现本接口，调用点零改动。
 */
interface ThemeEngine {
    /** 本引擎渲染的视觉语言族。 */
    val kind: ThemeKind

    /** [Content] 是否为真实实现；`false` 表示只是占位 / 扩展点。 */
    val isImplemented: Boolean

    /**
     * 用本引擎的主题包裹 [content]（颜色、字体、按压反馈…）。
     *
     * @param darkTheme 是否使用深色配色。**深色 = 纯黑**（0.1.21 用户第 ③ 条），
     *   不再有"纯黑背景"这个独立开关 —— 1.3.0 加过的 `pureBlack: Boolean` 参数
     *   已删除，因此引擎只需要回答"深还是浅"这一个问题。
     */
    @Composable
    fun Content(
        darkTheme: Boolean,
        content: @Composable () -> Unit,
    )
}
