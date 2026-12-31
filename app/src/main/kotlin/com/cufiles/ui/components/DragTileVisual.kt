package com.cufiles.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Dimens
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 拖动**跟手副本**的尺寸与材质常量（0.1.27 t23）。
 *
 * ## ⚠️ `navigation-engineer` 用它算 `grabPx`
 *
 * `CrossPaneDragHost.PreviewMaxWidthPx` / `PreviewHeightPx` 现在是**占位值**
 * （`360f` / `72f`，注释里写着"等 `DragTileVisual` 定稿后应对齐"）。
 *
 * **本对象给出定稿尺寸**：
 *
 * | 令牌 | dp | px @420dpi | 说明 |
 * |---|---|---|---|
 * | [MaxWidth] | 168dp | 441px | 「图标 + 名称」的自然宽度上限 |
 * | [Height] | 44dp | 115.5px | 单行 tile（**含**上下内边距） |
 * | [ContentPaddingHorizontal] | 12dp | 31.5px | 左右内边距 |
 * | [ContentPaddingVertical] | 8dp | 21px | 上下内边距 |
 * | [IconSize] | 28dp | 73.5px | 图标 / 缩略图边长 |
 * | [IconTextGap] | 8dp | 21px | 图标与名称间距 |
 *
 * ## ⚠️ 为什么 `MaxWidth` 是 168dp 而不是更大
 *
 * **实测依据**（长按面板同一轮实测）：最宽文案「复制到右栏」**76.2dp**。
 * 拖动副本的文案是**文件名**（通常 8~12 个字符），按 15sp 中文字宽约 12dp/字：
 * - 8 字 ≈ 96dp；12 字 ≈ 144dp
 *
 * **⇒ 168dp 能容纳 12 字以内的文件名而不省略**；
 * 更长的名字**省略**而不是把副本撑成横幅（横幅会盖住投放目标）。
 *
 * ## ⚠️ `grabPx` 的建议（给 `navigation-engineer`）
 *
 * ```kotlin
 * // 副本左上角相对手指的偏移：让手指落在副本的**偏左上方**，
 * // 这样手指不会遮住名称（用户要能看见自己拖的是什么）。
 * val grabPx = Offset(
 *     x = (previewWidthPx * 0.35f).coerceAtMost(previewWidthPx - iconPx),
 *     y = previewHeightPx * 0.5f,
 * )
 * ```
 *
 * **⚠️ 关键**：**`grabPx` 必须按本对象的实际尺寸算，不能按"被拖的那一行"的尺寸算** ——
 * 用户原话：「`grabPx` 要按实际预览尺寸计算（防止从宽文件行按下、切到窄预览后副本跳到手指外）」。
 */
object DragTileMetrics {

    /** 副本最大宽度（超长文件名省略，不撑成横幅）。 */
    val MaxWidth: Dp = 168.dp

    /** 副本高度（单行，**含**上下内边距）。 */
    val Height: Dp = 44.dp

    /** 左右内边距。 */
    val ContentPaddingHorizontal: Dp = 12.dp

    /** 上下内边距。 */
    val ContentPaddingVertical: Dp = 8.dp

    /** 图标 / 缩略图边长（比列表行的 19dp 大一档 —— 副本是"被拿起的东西"，要更醒目）。 */
    val IconSize: Dp = 28.dp

    /** 图标与名称的间距。 */
    val IconTextGap: Dp = 8.dp

    /** 圆角。 */
    val CornerRadius: Dp = 12.dp

    /**
     * 拖动中的不透明度。
     *
     * **0.94 而不是更低**：副本要"明显是浮起来的"，但**不能淡到看不清文件名** ——
     * 用户靠它确认"我拖的是哪一个"。
     */
    const val DraggingAlpha: Float = 0.94f

    /** 拖动中的阴影高度（与选区浮层 / 面板同档）。 */
    val Elevation: Dp = 6.dp
}

/**
 * 拖动**跟手副本**（0.1.27 t23）—— **无手势的纯视觉 Composable**。
 *
 * ## 用户原话
 *
 * > 「一份带原图标或缩略图、原名称的轻量视觉副本，**跟手跨过中缝进入另一栏**」
 *
 * ## ⚠️ 为什么必须是"无手势的纯视觉"
 *
 * 用户明确要求：「**不要复用带点击/长按处理的整行作为副本**」。
 *
 * **理由**：副本会**跨过中缝**进入另一栏 —— 如果它带手势，
 * 它会**抢掉另一栏的点击/长按**，用户松手时点到的是副本而不是目标。
 * 所以本组件**没有任何 `clickable` / `pointerInput` / `semantics` 动作**。
 *
 * ## 与 `CuDragPreview` 的关系
 *
 * `CuDragPreview`（上轮做的）只有「图标 + 名称」，**没有缩略图参数**（签名层面杜绝）。
 * 本组件是它的**升级版**：允许传**已经加载好的** `thumbnail`。
 *
 * **⚠️ 但缩略图必须由调用方先加载好再传** ——
 * 本组件**不做任何 I/O**（不读文件、不预下载远端内容）。
 * **若调用方没有缩略图，传 `null` 即可**（退回图标）。
 *
 * ## 表面材质
 *
 * - 底色 `surfaceContainer`（**浮在两栏之上**，与卡片同档但有阴影区分）
 * - **只有一层表面轮廓**（阴影），**不画边框** ——
 *   用户原话：「禁止『外框一层、每个按钮再一层、里面图标又套边框』」
 * - 名称 `onSurface`，`maxLines = 1` + `Ellipsis`
 *
 * @param symbol 类型图标（`fileTypeSymbol(entry)` 的结果）。
 * @param name 文件名。
 * @param tint 图标色（`fileTypeTint(entry)` 的结果）。
 * @param thumbnail **已加载好的**缩略图；`null` ⇒ 用图标。
 * @param nameWeight 文件名字重（目录 `Medium` / 文件 `Normal`）。
 * @param modifier 外部修饰符（调用方负责定位与 `alpha`）。
 */
@Composable
fun DragTileVisual(
    symbol: VariableSymbol,
    name: String,
    tint: Color,
    thumbnail: ImageBitmap? = null,
    nameWeight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
    /** 0.1.79：专属矢量资源（APK/网页/字体/数据库），非空时优先于 [symbol]。 */
    iconRes: Int? = null,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = modifier
            // **不画边框**：只有阴影这一层表面轮廓（用户原话）。
            .shadow(
                elevation = DragTileMetrics.Elevation,
                shape = RoundedCornerShape(DragTileMetrics.CornerRadius),
            )
            .clip(RoundedCornerShape(DragTileMetrics.CornerRadius))
            .background(colors.surfaceContainer)
            .widthIn(max = DragTileMetrics.MaxWidth)
            .padding(
                horizontal = DragTileMetrics.ContentPaddingHorizontal,
                vertical = DragTileMetrics.ContentPaddingVertical,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DragTileMetrics.IconTextGap),
    ) {
        // 图标或缩略图（缩略图**必须已加载好**，本组件不做 I/O）。
        Box(
            modifier = Modifier.size(DragTileMetrics.IconSize),
            contentAlignment = Alignment.Center,
        ) {
            if (thumbnail != null) {
                androidx.compose.foundation.Image(
                    bitmap = thumbnail,
                    contentDescription = null,
                    modifier = Modifier
                        .size(DragTileMetrics.IconSize)
                        .clip(RoundedCornerShape(6.dp)),
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                )
            } else if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(DragTileMetrics.IconSize),
                    tint = tint,
                )
            } else {
                CuIcon(
                    symbol = symbol,
                    contentDescription = null,
                    size = DragTileMetrics.IconSize,
                    tint = tint,
                )
            }
        }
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
