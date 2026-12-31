package com.cufiles.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 投放目标高亮（0.1.26 t15）。
 *
 * ## 用户要求
 *
 * - 「**另一栏可接收时给高亮**（drop target 高亮）—— 高亮态要**明确但不刺眼**」
 * - 「**不可接收时**（只读 / 虚拟根 / 无写权限）要有**不同的视觉**」
 *
 * ## ⚠️ `canReceive` 必须由调用方算
 *
 * 本组件**只负责"两态长什么样"**，**不判断**「只读 / 虚拟根 / 无写权限」——
 * 那是 `fileops-engineer` 的能力模型（`FileRepository.capabilityOf`）。
 *
 * **⇒ 我不接 `FileLocation` / `RemoteConfig` 之类**，只接一个 `Boolean`。
 * 这样"能不能接收"的判据仍然**只有一个真值源**。
 *
 * ## 两态的视觉差异（必须"明显不同"，不只是深浅）
 *
 * | 态 | 边框 | 底色 | 语义 |
 * |---|---|---|---|
 * | **可接收** | `primary` @ 明确 alpha + 2dp | `primary` @ 极淡 | "松手就会发生什么" |
 * | **不可接收** | **`dividerLine`**（中性灰）+ 1dp | **无底色** | "这里不能放" |
 *
 * **⚠️ 不可接收态刻意不用红色** —— 红色在本工程里是 `error`（"出错 / 不可逆"）的语义，
 * 而"这一栏只读"**不是错误**，是**正常状态**。用灰表达"不可用"，与
 * 「列得出来但进不去」的锁标记同一口径（`onSurfaceVariantSummary` 档）。
 *
 * ## 为什么不用 `AnimatedVisibility`
 *
 * 与 t9 的 `CuRemoteLoadingStatus` 同一理由：**高亮必须"下一帧就在"** ——
 * 用户拖到一栏上方时，"能不能放"是**即时反馈**，淡入会让第一帧是空的。
 * 这里用 `animateFloatAsState` 只做**边框/底色强度的过渡**，
 * **但 `isDragging = false` 时整个组件直接 `return`（不画）**，不留残影。
 *
 * @param canReceive 目标栏此刻能否接收（**调用方算**）。
 * @param isDragging 是否正在拖动；`false` ⇒ **不画任何东西**。
 * @param modifier 外部修饰符（调用方负责让它铺满目标栏）。
 */
@Composable
fun CuDropTargetHighlight(
    canReceive: Boolean,
    isDragging: Boolean,
    modifier: Modifier = Modifier,
) {
    // 不拖动时**什么都不画** —— 拖动结束后高亮必须立刻消失，
    // 不能留一帧残影（那会被读成"还在等投放"）。
    if (!isDragging) return

    val colors = MiuixTheme.colorScheme

    // 强度过渡：只在**拖动中**做，颜色/边框粗细跟 `canReceive` 走。
    // 用 `Motion.stateChange()`（200ms）—— 短促，不拖泥带水。
    val strength by animateFloatAsState(
        targetValue = 1f,
        animationSpec = Motion.stateChange(),
        label = "cuDropTargetStrength",
    )

    // 可接收 ⇒ 品牌蓝（明确的"可以"）；不可接收 ⇒ 中性分隔线灰（"这里不行"）。
    // ⚠️ 不可接收**不用 error 红**：只读栏不是错误状态。
    val stroke = if (canReceive) colors.primary else colors.dividerLine
    val strokeAlpha = if (canReceive) {
        CuDropTargetTokens.ReceivableStrokeAlpha
    } else {
        CuDropTargetTokens.RejectedStrokeAlpha
    }
    val strokeWidth = if (canReceive) {
        CuDropTargetTokens.ReceivableStrokeWidth
    } else {
        CuDropTargetTokens.RejectedStrokeWidth
    }
    // 底色：可接收时铺一层极淡的品牌蓝；不可接收时**不铺**（只留灰边框）。
    val fill = if (canReceive) {
        colors.primary.copy(alpha = CuDropTargetTokens.ReceivableFillAlpha * strength)
    } else {
        Color.Transparent
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(RoundedCornerShape(CuDropTargetTokens.CornerRadius))
            .background(fill)
            .border(
                width = strokeWidth,
                color = stroke.copy(alpha = strokeAlpha * strength),
                shape = RoundedCornerShape(CuDropTargetTokens.CornerRadius),
            ),
    )
}

/**
 * 投放高亮的尺寸与强度令牌（0.1.26 t15）。
 *
 * ## 取值依据
 *
 * | 令牌 | 值 | 理由 |
 * |---|---|---|
 * | [CornerRadius] | 16dp | 与栏卡片 `Dimens.paneCardCornerRadius` 同档 —— 高亮必须贴合卡片形状 |
 * | [ReceivableStrokeWidth] | 2dp | 「明确」：1dp 在 420dpi 上只有 2.6px，容易被内容淹没 |
 * | [RejectedStrokeWidth] | 1dp | 「不刺眼」：不可接收要退后 |
 * | [ReceivableStrokeAlpha] | 0.55f | 与符号链接徽标描边同档（实测能看见容器形状且不抢眼） |
 * | [RejectedStrokeAlpha] | 0.9f | 灰边框本身很淡，alpha 高一点才看得见 |
 * | [ReceivableFillAlpha] | 0.08f | 一层水洗，不是实心色块 |
 */
object CuDropTargetTokens {
    val CornerRadius = 16.dp
    val ReceivableStrokeWidth = 2.dp
    val RejectedStrokeWidth = 1.dp
    const val ReceivableStrokeAlpha: Float = 0.55f
    const val RejectedStrokeAlpha: Float = 0.9f
    const val ReceivableFillAlpha: Float = 0.08f
}
