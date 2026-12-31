package com.cufiles.ui.browser

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 顶栏 / 底栏共用的图标按钮（**无底色**）。
 *
 * ## 为什么没有圆形 / 胶囊底（用户第 ③ 条）
 *
 * 早先这里有 `.clip(CircleShape).background(backgroundColor)`，底栏五枚按钮因此各带
 * 一枚灰圆或蓝圆 —— 一排圆片压在白色底栏上，用户明确要求去掉：「底栏去除圆形边框
 * （含＋号）」。现在按钮只有**图标**，可点区域仍是 44dp（[size]），热区、按压反馈、
 * 无障碍语义一概不变，只是不再画那层形状。因为不画底了，`backgroundColor` 参数也一并
 * 删掉 —— 留着它只会让后来的人以为"还能加个底"。
 *
 * ## 为什么不用 Miuix 的 `IconButton`
 *
 * 它把 `MutableInteractionSource` 关在内部，无法挂按压缩放。这里用
 * `pressable(interactionSource, indication = null)` 只负责**发出按压交互**，
 * 再用 `clickable(indication = null)` 只接管点击——两者共用一个 interactionSource。
 *
 * ## 1.6.0（用户第 ① 条）：按压缩放改成 **Melox 同款**，不再用 `SinkFeedback`
 *
 * 用户原话：*「侧栏那个加号点击的动效是你模仿的吧，不够到位反正，我都看出来了」*。
 *
 * ### 改前到底是什么（实机测出来的，不是猜的）
 *
 * 改前这里挂的是 Miuix UI 库的 `SinkFeedback()`。逐行核实它的源码
 * （`miuix-ui` `utils/PressFeedback.kt`）：
 *
 * ```
 * SinkFeedback(sinkAmount = 0.94f, animationSpec = spring(dampingRatio = 0.8f, stiffness = 600f))
 * 实际缩放 = 1 + (sink - 1) * strength，strength = 2 / (1 + sizeRatio)，sizeRatio = max(1, 边长/160dp)
 * ```
 *
 * 48dp 的按钮 `sizeRatio = 1` ⇒ **strength = 1** ⇒ 缩放 **恒为 0.94**，
 * 弹簧是 `spring(0.8, 600)`。实机实测（1080×2400 / 420dpi，`/tmp/press/` 逐帧）：
 * 加号字形墨迹 `45×45px` → 按下 `43×43px`（0.955，含抗锯齿），**内容 alpha 完全不变**、
 * 也没有任何"变淡"—— 这就是用户说的"不够到位"：动效是**库的默认参数**，
 * 不是照 Melox 的做法来的。
 *
 * ### Melox 到底怎么做的（`/tmp/melox2/Melox-main` 逐文件核实）
 *
 * Melox 的玻璃图标按钮（`third_party/miuix/glass/.../GlassIconButton.kt`）**不用**
 * `SinkFeedback`，而是**两条**叠加：
 *
 * | 维度 | Melox 做法 | 参数出处 |
 * |---|---|---|
 * | 缩放 | `Modifier.glassPress(interactionSource)` | `GlassPress.kt`：`pressScale = max((短边 − 10dp)/短边, 0.90)`，40~48dp 的图标按钮**一律被下限夹到 0.90** |
 * | 缩放弹簧 | 按下 `GlassMotion.pressDown()` / 松开 `pressUp()` | `folmeSpring(0.99, 0.15)` / `folmeSpring(0.99, 0.30)` |
 * | 内容 alpha | `animateFloat` → `GlassTopAppBarDefaults.PressedContentAlpha`（**0.6**） | 同一组 pressDown/pressUp 弹簧 |
 *
 * 注意"分清 miuix 原生 / Melox 自己加的"：`glassPress` 这个修饰符**在 miuix-glass
 * 构件里就有**（当前依赖 `miuix-glass 0.9.5-rc03` 里已 `javap` 确认存在
 * `GlassPressKt.glassPress(Modifier, InteractionSource, boolean, …)`），Melox 只是
 * **调用了它**；而 `PressedContentAlpha = 0.6` 是 `GlassTopAppBarDefaults` 的公开常量，
 * Melox 用它驱动内容变淡。所以这里**两个都直接用官方符号**，不手抄常数。
 *
 * ### 为什么 0.90 / 0.6 是对的，而不是"再深一点更好"
 *
 * - 0.94 → 0.90 在 24dp 图标上是 1.2px 的差异，但**时间上**是两套不同物理：
 *   `spring(0.8, 600)` 收敛约 150ms 且有轻微过冲；`folmeSpring(0.99, 0.15)`
 *   是 MIUI Folme 曲线，约 100ms 内单击到位、几乎不过冲。逐帧看前者"软"，后者"脆"。
 * - 0.6 的内容 alpha 是 Melox 顶栏每一枚图标按钮都在做的第二维。
 *   只缩不变淡，按下时"黑图标在一块白上缩了一点"，读起来像布局抖动；
 *   叠上 0.6 之后才读得清"按下去的是这块玻璃"。
 *
 * **禁用色**：不能用 `colorScheme.disabledOnSurface`。Miuix 的 Monet 配色里
 * `MonetMapping.kt` 把它映射成 `roles.onSurface`，字面上等于正文色 —— 真机上
 * "禁用"与"可用"完全同色（这是实机像素测量抓出来的 M-01）。这里改用
 * `disabledOnSecondaryVariant`（Monet 下是 `onSurface@38%` 叠在浅底上，静态配色下
 * 是 `#B2B2B2` / `#707170`），两种配色下都真正"变灰"。
 *
 * 可用 / 禁用之间的切换**不是硬切**：颜色与字重都走动画，按下与松开也有弹簧。
 */
@Composable
fun CuIconAction(
    symbol: VariableSymbol,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    size: Dp = 44.dp,
    iconSize: Dp = 24.dp,
    rotation: Float = 0f,
    /**
     * 长按动作（1.5.0 用户第 ⑥ 条：顶栏笔图标长按复制路径）。
     *
     * `null`（默认）= 没有长按，**行为与改动前逐字节一致**（连
     * `combinedClickable` 都不会被加上去）。非 `null` 时：
     * - **短按仍然走 [onClick]**（`combinedClickable` 的 `onClick` 就是它，
     *   没有改写成别的分支，因此"短按进入编辑态"这件事不受影响）；
     * - 长按触发 [onLongClickLabel] 描述的动作，并给一次触觉反馈
     *   （`HapticFeedbackType.LongPress`，系统对长按的标准反馈 —— 与 `GlassMenu`
     *   展开时用的 `ContextClick` 不是同一个，长按用 LongPress 更准确）。
     */
    onLongClick: (() -> Unit)? = null,
    /** 长按的无障碍描述（读屏会念出来，例如"复制当前路径"）。 */
    onLongClickLabel: String? = null,
) {
    val colors = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }

    val haptics = LocalHapticFeedback.current
    // 0.1.24 t9：禁用色档改用 `onSurfaceVariantSummary` ——
    // **与「列得出来但进不去」的锁标记（`BrowserPane.LockedBadge`）同一档**，
    // 因此"上一级在远端根不可用"与"这个目录进不去"读起来是同一种"不可用"，
    // **不新造一个灰**。
    //
    // ⚠️ 改前是 `disabledOnSecondaryVariant`（库默认），与锁标记不同档 ⇒
    // 用户会看到"有的禁用是这种灰、有的是那种灰"。
    val disabledTint = colors.onSurfaceVariantSummary
    val resolvedTint by animateColorAsState(
        targetValue = if (enabled) tint else disabledTint,
        animationSpec = Motion.stateChange(),
        label = "cuIconActionTint",
    )
    // 字重也跟着走一点：禁用时变细，是 MIUI 里"不可用"的常见暗示，比纯颜色更易读。
    val weight by animateFloatAsState(
        targetValue = if (enabled) symbol.defaultWeight else 300f,
        animationSpec = Motion.stateChange(),
        label = "cuIconActionWeight",
    )

    Box(
        modifier = modifier
            .size(size)
            .pressable(
                interactionSource = interactionSource,
                // 1.6.0：这里**只**负责发出 `PressInteraction`；视觉反馈由
                // `cuPressFeedback`（缩放 + alpha）旁听同一个 source 来驱动。
                // 以前这里传的是 `SinkFeedback()` —— 那是库的默认 0.94，不是 Melox 的做法。
                indication = null,
                enabled = enabled,
                role = Role.Button,
                delay = 0L,
            )
            // Melox 同款按压：缩放 0.90（`glassPress`）+ 内容 alpha 0.6 +
            // 同一组 `pressDown/pressUp` 弹簧。见 `CuPressFeedback.kt` 的完整出处表。
            .cuPressFeedback(interactionSource = interactionSource, enabled = enabled)
            // 短按 / 长按共用一个 `interactionSource`：按压缩放与 alpha
            // 因此在长按期间也保持"按下"，松手才回弹 —— 不会出现
            // "长按到一半按钮先弹回来"的观感。
            .then(
                if (onLongClick == null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier.combinedClickable(
                        interactionSource = interactionSource,
                        indication = null,
                        enabled = enabled,
                        role = Role.Button,
                        onLongClickLabel = onLongClickLabel,
                        onLongClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongClick()
                        },
                        onClick = onClick,
                    )
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        CuIcon(
            symbol = symbol,
            contentDescription = contentDescription,
            tint = resolvedTint,
            size = iconSize,
            rotation = rotation,
            weight = weight,
        )
    }
}

/**
 * 一个"会随状态转起来"的图标动作。
 *
 * 用于笔 ⇄ 叉、菜单展开这类**形态切换**：旧图标一边缩小淡出、一边旋转，
 * 新图标从反方向转进来，读起来像同一个物件被"翻"了一面，而不是两个图标硬换。
 */
@Composable
fun MorphingIconAction(
    symbol: VariableSymbol,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
    size: Dp = 44.dp,
    iconSize: Dp = 24.dp,
    rotation: Float = 0f,
) {
    val motionRotation by animateFloatAsState(
        targetValue = rotation,
        animationSpec = Motion.panelToggle(),
        label = "morphingIconRotation",
    )
    CuIconAction(
        symbol = symbol,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier.graphicsLayer { rotationZ = motionRotation },
        enabled = enabled,
        tint = tint,
        size = size,
        iconSize = iconSize,
    )
}
