package com.cufiles.ui.glass

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import top.yukonga.miuix.kmp.glass.glassPopupAnchor

/**
 * `glassPopupAnchor` 的**薄封装**（0.1.24 t4）。
 *
 * ## 为什么需要它
 *
 * 文件长按悬窗的锚点是**一个已经存在的列表行**，不是触发按钮。
 * `GlassMenu.kt` 里既有的 [CuGlassMenuTrigger] 是为"固定按钮"设计的
 * （它把按压 alpha / SinkFeedback / ContextClick 触觉 / 44dp 热区全绑在按钮上），
 * 长按场景**一条都用不上**，而它的核心逻辑已被多人动过 —— 所以**不改它**，
 * 另开一个只做"上报矩形"的入口。
 *
 * 本函数保留 `floating = false`：长按 / 松手面板的锚点是一整行或整块投放区，
 * 若是 `floating = true`，第一帧会有一块行大小的实色面板闪出来。固定按钮的
 * [CuGlassMenuTrigger] 在 0.1.61 改为「右上角 1dp 锚点 + `floating = true`」
 * （解决点击后透明淡入，同时不闪圆底）；本函数服务的是行级锚点，不跟改。
 *
 * ## `floating = false` 的依据（复述不得省略）
 *
 * ```
 * transformPanelAlpha(floating, anchorAlpha, geometryProgress, iconMaterial)
 *   = if (floating) lerp(anchorAlpha, 1f, geometryProgress) else iconMaterial
 * ```
 *
 * `floating = true` 时第一帧 `geometryProgress ≈ 0` ⇒ `alpha = 1`，
 * 面板以**完全不透明**出现在锚点位置；对固定按钮若仍以 44dp 圆角盒为起点，
 * 读起来是一枚"玻璃圆形遮罩"（1.5.0 用户第 ⑨ 条）；行级锚点则是一整行底。
 * 固定按钮 0.1.61 通过缩小起点解决，行级锚点仍保留 `floating = false`。
 *
 * @param state 由 [rememberCuGlassMenuTriggerState] 创建的**同一个**状态对象。
 * @param cornerRadius 锚点矩形的圆角（面板形变起点用它插值到面板圆角）。
 */
fun Modifier.cuGlassPopupAnchorProxy(
    state: CuGlassMenuTriggerState,
    cornerRadius: Dp,
): Modifier = this.glassPopupAnchor(
    anchor = state.anchor,
    cornerRadius = cornerRadius,
    floating = false,
)

/**
 * 固定功能的锚点（0.1.66）—— 与上面的**行级**代理刻意分开。
 *
 * 行级锚点（长按行 / 松手位置 / 拖放）仍用 `floating = false`（上面那个函数
 * 一字未改：第一帧靠 `iconMaterial` 透明起手，不会闪一整行大小实色块）。
 * 而**固定按钮 / 任务状态条**的锚点本身就是被点的那个控件，起始矩形就是它自己：
 * - `floating = true` + 面板 `anchorAlpha = 0f` ⇒ 面板层 alpha =
 *   `lerp(0, 1, geometryProgress)`，随尺寸弹簧一起从 0 长到 1：
 *   既不会像 `floating = false` 那样先透明 50ms+ 再淡入（「面板变透明」），
 *   也不会像 `floating = true + anchorAlpha = 1` 那样第一帧就出现一块
 *   44dp 不透明圆底（1.5.0 的圆形遮罩回归）。
 */
fun Modifier.cuGlassPopupAnchorFixed(
    state: CuGlassMenuTriggerState,
    cornerRadius: Dp,
): Modifier = this.glassPopupAnchor(
    anchor = state.anchor,
    cornerRadius = cornerRadius,
    floating = true,
)
