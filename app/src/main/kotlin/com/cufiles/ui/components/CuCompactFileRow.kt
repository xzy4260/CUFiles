package com.cufiles.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.cufiles.ui.Dimens

/**
 * 文件 / 文件夹行共用的**紧凑行壳**（0.1.60）。
 *
 * ## 为什么不继续用 Miuix `BasicComponent`
 *
 * `BasicComponent` 内部硬编码了 `heightIn(min = 56.dp)`（`Component.kt:175`），
 * 且 start / center 之间固定 8dp 间隙。外层 `heightIn` / `padding` 都只能把
 * 行往下限之上推，无法把行压到 56dp 以下 —— 用户要求「文件区域进一步缩小、
 * 紧凑、能排更多内容」时，它直接封死了行高。
 *
 * 这里用同一个 `Row` 布局收口主界面与选择器的全部文件行，尺寸全部取 [Dimens]
 * 令牌（不散落字面量）：图标列 24dp、间隙 5dp、行内边距 8dp × 4dp、
 * 最小行高 44dp。文件名仍可折行，多行标题会自然撑高行而不是被裁掉。
 */
@Composable
fun CuCompactFileRow(
    startAction: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    endActions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Dimens.listItemMinHeight)
            .padding(
                horizontal = Dimens.listItemHorizontalPadding,
                vertical = Dimens.listItemVerticalPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        startAction()
        Spacer(Modifier.width(Dimens.listItemIconGap))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start,
            content = content,
        )
        if (endActions != null) {
            Spacer(Modifier.width(Dimens.listItemEndGap))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Dimens.listItemEndGap),
                content = endActions,
            )
        }
    }
}
