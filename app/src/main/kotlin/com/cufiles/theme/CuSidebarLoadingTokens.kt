package com.cufiles.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp

/**
 * 侧栏网络行**加载反馈**的尺寸令牌（0.1.24 t9）。
 *
 * ## 登记（本文件头）
 *
 * 本文件是 0.1.24 t9 **新增**的令牌文件。约定与 `CuSelectionToolbarTokens.kt` /
 * `CuSymlinkBadgeTokens.kt` / `CuContextMenuTokens.kt` 相同：
 *
 * - 全部令牌都有默认值，不存在"忘了提供就崩"的路径；
 * - `ui/` 层不得出现字面尺寸（与"颜色走 theme 令牌"同一条纪律的尺寸版）；
 * - **本文件不含任何颜色** —— 颜色全部取 `MiuixTheme.colorScheme` 现成槽位，
 *   因为用户要求「与既有行高、字号、色板一致」，**新造色号会破坏这一条**。
 *
 * ## 取值口径：**全部复用既有档位，不新造**
 *
 * | 令牌 | 值 | 出处 |
 * |---|---|---|
 * | [SpinnerSize] | 20dp | `Motion.SkeletonSpinnerSize`（与下拉刷新圆环、骨架指示器同档） |
 * | [StatusFontSize] | `body2` | 与 `SidebarNetworkRowContent` 的 `addressLine` 同一个字号来源 |
 * | [StatusGap] | 8dp | 与 `PickerPane` 的既有调用点同值（`Arrangement.spacedBy(8.dp)`） |
 * | [RetryIconSize] | 18dp | 与 `RemoteFormInlineAction` 的行内图标同档 |
 *
 * ## ⚠️ 为什么 spinner 尺寸**不**在这里给一个"新值"
 *
 * 用户要求「加载指示用 Miuix 的既有 spinner 组件（**不要自造**）」。
 * 工程里已有**唯一真实调用点**（`PickerPane.kt:379`）：
 *
 * ```kotlin
 * InfiniteProgressIndicator(
 *     modifier = Modifier.size(Motion.SkeletonSpinnerSize),
 *     color = colors.primary,
 * )
 * ```
 *
 * 所以这里只是**把那个既用值登记下来**，不是发明一个新尺寸 ——
 * 三个加载指示器（骨架 / 下拉刷新 / 侧栏行）尺寸一致，才不会让其中之一
 * 看起来"更重要"。
 */
object CuSidebarLoadingMetrics {

    /**
     * 加载指示器直径。
     *
     * 取 `Motion.SkeletonSpinnerSize`（20dp）—— 与骨架指示器、下拉刷新圆环同档。
     *
     * ⚠️ **不是**在行高里"硬塞"一个更大的环：侧栏网络行的 `BasicComponent`
     * 有 56dp 最小高度，20dp 的环上下各留 18dp，不会撑高行。
     */
    val SpinnerSize: Dp = 20.dp

    /**
     * 状态文字（`正在连接…` / `正在读取目录…` / 失败原因）的字号。
     *
     * **与 `addressLine` 同一档**（`MiuixTheme.textStyles.body2`）。
     *
     * ## 为什么必须是同一档
     *
     * 加载/失败态是**替换** `addressLine` 那一行（保持行高不变），
     * 如果字号不同，行高会跳 —— 而用户要求"与既有行高、字号、色板一致"。
     *
     * ⚠️ 调用点应写 `MiuixTheme.textStyles.body2.fontSize`（与 `addressLine`
     * 逐字同源），而不是直接用这个常量 —— **这个常量只是登记与文档**，
     * 真正的真值源是 `textStyles.body2`。
     */
    val StatusFontSize: TextUnit = TextUnit(14f, TextUnitType.Sp)

    /** 指示器与状态文字之间的间距（与 `PickerPane` 既有调用点同值）。 */
    val StatusGap: Dp = 8.dp

    /** 重试图标边长（`endActions` 里那一枚）。 */
    val RetryIconSize: Dp = 18.dp

    /** 重试图标的触达边长（比图标大，符合可访问性下限）。 */
    val RetryHitSize: Dp = 30.dp
}

/**
 * 侧栏加载反馈的**文案**（0.1.24 t9）—— 集中一处，避免各调用点各写一遍。
 *
 * ## 两段文案的依据（用户原话）
 *
 * > 「点击后，下一帧就在被点击的存储项上显示加载指示和"正在连接…"；
 * > 如果已经连上、正在等目录列表，可显示"正在读取目录…"。」
 *
 * ⚠️ **"正在读取目录…"不是可选的装饰** —— 它区分了"还在建连"与"已连上、卡在列目录"，
 * 这正是 `remote-engineer` 分段定位要区分的两段。
 */
object CuSidebarLoadingText {

    /** 第一段：正在建连 / 认证。 */
    const val Connecting: String = "正在连接…"

    /** 第二段：已连上、正在等目录列表。 */
    const val Listing: String = "正在读取目录…"

    /** 失败前缀（后接 `failureOf(id)` 给的原因）。 */
    const val FailurePrefix: String = "连接失败："

    /** 重试入口的无障碍描述。 */
    const val RetryLabel: String = "重试连接"

    /** 失败原因与地址之间的分隔符（同一行内，原因在前、地址在后）。 */
    const val FailureSeparator: String = " · "
}
