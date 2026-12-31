package com.cufiles.design

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.squircle.squircleBackground
import top.yukonga.miuix.kmp.squircle.squircleBorder
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.LocalContentColor
import androidx.compose.runtime.CompositionLocalProvider

enum class CuToastKind { Info, Success, Error }

/**
 * 0.1.66 之后的「Miuix Toast」设计原型（仅 debug 设计稿使用，尚未接入生产调用点）。
 *
 * 设计语言：
 * - 墨玉胶囊：沿用 MIUI/Miuix 的「深色浮条 + 浅色文字」；浅色用近黑墨玉，深色抬到
 *   一档石墨色并加 1dp 暖白描边，避免压在纯黑上读不出轮廓。
 * - 连续超椭圆：`squircleBackground` 24dp 圆角，短句自然收成胶囊，长句变成圆润卡片。
 * - 语义徽标：左侧 30dp 小超椭圆色块 + 同色系图标，Info 蓝 / Success 绿 / Error 珊瑚红。
 * - 动作胶囊：可选 action 走 30dp 半透明品牌蓝胶囊 + 浅蓝字，不抢正文但可点。
 * - 自动宽度：按内容收缩，最大 360dp，最多 3 行，避免旧 Snackbar 的长条压迫感。
 */
@Composable
fun CuToastPrototype(
    message: String,
    modifier: Modifier = Modifier,
    kind: CuToastKind = CuToastKind.Info,
    actionLabel: String? = null,
) {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f

    val container = if (dark) Color(0xFF2B2B30) else Color(0xFF1B1B1F)
    val hairline = if (dark) Color(0x2EFFFFFF) else Color(0x26FFFFFF)
    val content = Color(0xFFF5F5F6)
    val accent = when (kind) {
        CuToastKind.Info -> Color(0xFF7FB6FF)
        CuToastKind.Success -> Color(0xFF62DC90)
        CuToastKind.Error -> Color(0xFFFF827A)
    }
    val symbol = when (kind) {
        CuToastKind.Info -> CuSymbols.info
        CuToastKind.Success -> CuSymbols.check
        CuToastKind.Error -> CuSymbols.statusError
    }
    val corner = 24.dp
    val shape = RoundedCornerShape(corner)
    val shadow = if (dark) {
        Shadow(radius = 20.dp, color = Color.Black, alpha = 0.55f)
    } else {
        Shadow(radius = 18.dp, color = Color.Black, alpha = 0.22f)
    }

    CompositionLocalProvider(LocalContentColor provides content) {
        Row(
            modifier = modifier
                .widthIn(max = 360.dp)
                .dropShadow(shape = shape, shadow = shadow)
                .squircleBackground(color = container, cornerRadius = corner)
                .squircleBorder(width = 1.dp, color = hairline, cornerRadius = corner)
                .defaultMinSize(minHeight = 48.dp)
                .padding(start = 9.dp, end = 15.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .squircleBackground(color = accent.copy(alpha = 0.17f), cornerRadius = 10.dp)
                    .squircleBorder(width = 1.dp, color = accent.copy(alpha = 0.22f), cornerRadius = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                CuIcon(
                    symbol = symbol,
                    contentDescription = null,
                    tint = accent,
                    size = 16.dp,
                    weight = if (kind == CuToastKind.Success) 600f else 480f,
                )
            }
            Spacer(Modifier.width(10.dp))
            Text(
                text = message,
                color = content,
                style = MiuixTheme.textStyles.body2.copy(
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    letterSpacing = 0.1.sp,
                ),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!actionLabel.isNullOrEmpty()) {
                Spacer(Modifier.width(10.dp))
                Box(
                    modifier = Modifier
                        .height(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF8AB8FF).copy(alpha = 0.14f))
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = actionLabel,
                        color = Color(0xFF95C0FF),
                        style = MiuixTheme.textStyles.body2.copy(
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            lineHeight = 16.sp,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
