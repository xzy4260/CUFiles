package com.cufiles.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import com.cufiles.ui.Motion
import top.yukonga.miuix.kmp.basic.Text

/**
 * 0.1.69：数字/短文本变更时的**向上滑动**动画（信息栏所有数字共用）。
 *
 * 行为：
 * - 旧值向上滑出（`targetOffsetY = -height`），新值从下方滑入（`initialOffsetY = +height`）；
 * - 透明度同步 100ms 淡出/淡入，避免两行数字在滑动途中重叠难读；
 * - `SizeTransform(clip = true)` 裁在自身矩形内，并平滑跟随数字宽度变化（9 → 10）。
 *
 * 用在：
 * - 顶栏下信息栏左半：文件夹数、文件数、目录大小；
 * - 信息栏右半任务状态：`运行 N` 的数字 N（0↔1 时「空闲」/数字也走同一滑动）。
 */
@Composable
fun CuRollingText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    AnimatedContent(
        targetState = text,
        modifier = modifier,
        transitionSpec = {
            (
                slideInVertically(
                    animationSpec = Motion.standard(Motion.StateChange),
                    initialOffsetY = { height -> height },
                ) + fadeIn(animationSpec = Motion.standard(Motion.StateChange / 2))
                ).togetherWith(
                slideOutVertically(
                    animationSpec = Motion.standard(Motion.StateChange),
                    targetOffsetY = { height -> -height },
                ) + fadeOut(animationSpec = Motion.standard(Motion.StateChange / 2))
            ).using(SizeTransform(clip = true))
        },
        label = "cuRollingText",
    ) { value ->
        Text(
            text = value,
            style = style,
            color = color,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
        )
    }
}
