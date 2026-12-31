package com.cufiles.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Dimens
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 拖动预览（0.1.26 t15）—— **轻量**：图标 + 文件名。
 *
 * ## 用户原话
 *
 * > 「拖动时显示**轻量预览**，例如**图标与名称**」
 *
 * ## ⚠️ 签名层面**杜绝**缩略图
 *
 * 本函数**不接收** `FileEntry`，也**没有** `thumbnail` / `ImageBitmap` 形参。
 *
 * **理由**：用户要求「**不给缩略图/不进内存**」（因为不能预下载远端内容）。
 * **⇒ 签名里不存在这个参数，就不可能有人传** —— 这比"注释里写不要传"强一个层次：
 * 它让"顺手加个缩略图"这个错误路径**根本不存在**。
 *
 * ## 为什么 `tint` / `symbol` / `nameWeight` 由调用点算好传入
 *
 * - `symbol` / `tint`：来自既有纯函数 `fileTypeSymbol(entry)` / `fileTypeTint(entry)`
 *   （`CuIcons.kt:189` / `:211`）。**我不重复实现一份映射** —— 两份会漂移。
 * - `nameWeight`：目录用 `Medium`、文件用 `Normal`（与 `BrowserPane.FileRow` 一致）。
 *   **传"结果"不传"状态"** —— 调用点用 `entry.isDirectory` 判断，
 *   我这边**不引入第二个真值源**（不接 `isDirectory` 形参）。
 *
 * ## 为什么尺寸不可调
 *
 * 图标 `Dimens.listItemIconSize`（19dp）、标题 `Dimens.listItemTitleFontSize`（15sp）
 * —— 与列表行**同一组令牌**。**预览必须与它拖出来的那一行"看起来是同一个东西"**，
 * 所以尺寸不是调用点可调的参数。
 *
 * ## 透明度与阴影
 *
 * **半透明 + 阴影**（`alpha` / `shadow` 由拖动源决定，见 [CuDragPreviewDefaults]）——
 * 与既有 `GlassMenu` 材质协调：预览是"浮起来的一小片"，不是一张新卡片。
 *
 * @param symbol 已算好的类型图标。
 * @param name 文件名。
 * @param tint 已算好的图标色。
 * @param nameWeight 文件名字重（目录 `Medium` / 文件 `Normal`）。
 * @param modifier 外部修饰符（拖动源负责定位与阴影）。
 */
@Composable
fun CuDragPreview(
    symbol: VariableSymbol,
    name: String,
    tint: androidx.compose.ui.graphics.Color,
    nameWeight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = modifier
            // 预览宽度有上限：长文件名**省略**而不是把预览撑成一条横幅
            // （横幅会盖住下面的内容，用户看不到要投到哪）。
            .widthIn(max = CuDragPreviewDefaults.MaxWidth),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CuDragPreviewDefaults.IconTextGap),
    ) {
        CuIcon(
            symbol = symbol,
            contentDescription = null,
            size = Dimens.listItemIconSize,
            tint = tint,
        )
        Text(
            text = name,
            fontSize = Dimens.listItemTitleFontSize,
            fontWeight = nameWeight,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 拖动预览的**尺寸与材质常量**（0.1.26 t15）。
 *
 * ## 为什么单独一个 object
 *
 * 这些值会被**拖动源**（定位与阴影）和**预览本身**（内边距）共用，
 * 放一处避免两处各写一遍而漂移。
 */
object CuDragPreviewDefaults {

    /** 预览内边距（让它与被拖的那一行"脱开"一点，读作"浮起来"）。 */
    val ContentPadding = 8.dp

    /** 图标与文件名之间的间距（与列表行同档）。 */
    val IconTextGap = 6.dp

    /** 预览最大宽度（超长文件名省略，不撑成横幅）。 */
    val MaxWidth = 220.dp

    /**
     * 拖动中的不透明度。
     *
     * **为什么是 0.92 而不是更低**：
     * 预览要"明显是浮起来的"，但**不能淡到看不清文件名** ——
     * 用户要靠它确认"我拖的是哪一个"。
     * 0.92 保留了几乎全部可读性，同时与底下内容有可辨的层次差。
     */
    const val DraggingAlpha: Float = 0.92f

    /** 拖动中的阴影高度（与选区浮层 / 退化面板同档）。 */
    val DraggingElevation = 6.dp
}
