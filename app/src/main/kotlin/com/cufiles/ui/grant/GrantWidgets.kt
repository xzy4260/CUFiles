package com.cufiles.ui.grant

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.R
import com.cufiles.core.GrantMethod
import com.cufiles.ui.Motion
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.1.65：三条授权通道的统一图标与操作按钮。
 *
 * 授权页与设置页共用这一份实现，保证：
 * - 图标尺寸 / 着色 / 风格一致（Native = Android 机器人、Shizuku = 官方 logo 反色
 *   单色剪影、Root = 终端提示符；均为单色实心字形 + 主题色 tint）；
 * - 按钮不再是「按状态硬缩到 0.97」的静态缩放，而是真正的按压缩放 + 暖色淡出 +
 *   标签切换淡入的物理反馈，且两个页面视觉完全一致。
 */

/** 通道图标资源（drawable 下的单色矢量字形，由 Compose tint 上主题色）。 */
internal fun GrantMethod.grantIconRes(): Int = when (this) {
    GrantMethod.NATIVE -> R.drawable.ic_grant_native
    GrantMethod.SHIZUKU -> R.drawable.ic_grant_shizuku
    GrantMethod.ROOT -> R.drawable.ic_grant_root
    // 当前不显示在 UI（Dhizuku 保留给后续安装器）；给一个合法资源避免将来漏分支。
    GrantMethod.DHIZUKU -> R.drawable.ic_grant_shizuku
}

/** 渲染一条授权通道的单色图标（与 [CuIcon] 同口径的 tint / 尺寸）。 */
@Composable
internal fun GrantMethodIcon(
    method: GrantMethod,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    size: Dp = 22.dp,
    tint: Color = LocalContentColor.current,
) {
    Icon(
        painter = painterResource(method.grantIconRes()),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        tint = tint,
    )
}

/** 授权按钮的主 / 次样式（设置页三张卡一律 Primary；授权页"验证通道"为 Secondary）。 */
internal enum class GrantActionEmphasis { Primary, Secondary }

/**
 * 0.1.65 重做的授权按钮。
 *
 * - **按压反馈**：`collectIsPressedAsState` 驱动 0.93 的弹簧缩放与内容 alpha 0.78，
 *   松手弹回（[Motion.folme] Soft/Fast）；替换掉旧实现里「非待授权状态恒缩到
 *   0.97」的静态缩放（看着像按钮被压扁了，且点击时没有任何变化）。
 * - **标签切换**：请求中 / 重新授权等文案变化用 `AnimatedContent` 淡换，
 *   不会硬切跳字。
 * - **统一外观**：圆角胶囊、主色令牌；`compact` 用于设置页行内按钮，
 *   授权页使用标准尺寸。
 */
@Composable
internal fun GrantActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = false,
    emphasis: GrantActionEmphasis = GrantActionEmphasis.Primary,
) {
    val colors = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.93f else 1f,
        animationSpec = Motion.folme(
            damping = Motion.Damping.Soft,
            response = Motion.Response.Fast,
        ),
        label = "grantActionButtonPressScale",
    )
    val contentAlpha by animateFloatAsState(
        targetValue = if (pressed) 0.78f else 1f,
        animationSpec = Motion.stateChange(),
        label = "grantActionButtonContentAlpha",
    )
    val buttonColors = when (emphasis) {
        GrantActionEmphasis.Primary -> ButtonDefaults.buttonColorsPrimary()
        GrantActionEmphasis.Secondary -> ButtonDefaults.buttonColors(
            color = colors.secondaryVariant,
            contentColor = colors.onSecondaryVariant,
        )
    }
    Button(
        onClick = onClick,
        modifier = modifier.graphicsLayer {
            scaleX = pressScale
            scaleY = pressScale
        },
        enabled = enabled,
        cornerRadius = if (compact) 17.dp else 22.dp,
        minWidth = if (compact) 64.dp else 88.dp,
        minHeight = if (compact) 34.dp else 44.dp,
        colors = buttonColors,
        insideMargin = if (compact) {
            PaddingValues(horizontal = 14.dp, vertical = 6.dp)
        } else {
            PaddingValues(horizontal = 20.dp, vertical = 11.dp)
        },
        interactionSource = interactionSource,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedContent(
                targetState = text,
                transitionSpec = {
                    fadeIn(animationSpec = Motion.navContent()) togetherWith
                        fadeOut(animationSpec = Motion.navContent())
                },
                label = "grantActionButtonLabel",
            ) { label ->
                Text(
                    text = label,
                    style = MiuixTheme.textStyles.button,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.graphicsLayer { alpha = contentAlpha },
                )
            }
        }
    }
}
