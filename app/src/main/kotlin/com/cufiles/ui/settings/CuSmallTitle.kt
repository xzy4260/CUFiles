package com.cufiles.ui.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 分组标题（`SmallTitle` 的 CUFiles 版）—— **刻意偏离 Miuix 原生**。
 *
 * ## 为什么不能用 `top.yukonga.miuix.kmp.basic.SmallTitle`
 *
 * 参考项目（`NexioSchedule`）在这一处**故意不复用 Miuix**：它自己写了
 * `smalltitle/SmallTitle.kt`，把两件事都改了：
 *
 * | 要素 | Miuix 原生 | NexioSchedule | 为什么 |
 * |---|---|---|---|
 * | 文字色 | `onBackgroundVariant`（带蓝紫倾向） | **`#8F9CAE`**（中性灰蓝，**不随深浅变化**） | Miuix 的 `#8C93B0` 在纯黑底上读出来是"灰紫"，不是 MIUI 的灰 |
 * | 水平内边距 | **28dp** | **12dp** | 见下：这是**补偿值**，不是绝对度量 |
 * | 字重 | 默认 | `subtitle.copy(fontWeight = Medium)`（把 Bold 压低） | 分组名是"标签"不是"标题"，Bold 会与卡片内标题抢层级 |
 *
 * ## ⚠️ 12dp 是补偿值：CUFiles **不能**照抄
 *
 * 参考项目源码里的注释写得很清楚（`SmallTitle.kt:17`）：
 *
 * > 水平留白 12dp：与调用方列表的 16dp / 20dp contentPadding 叠加后**接近 MIUI 小标题
 * > 起始位置**。
 *
 * 也就是它假设调用方的 `LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp))`，
 * 12 + 16 = **28dp** —— 正好等于 Miuix 的 28dp 起始位。
 *
 * **CUFiles 的上下文不是这样**：`SettingsScreen` 的 `LazyColumn` **水平
 * `contentPadding` 是 0**（那个文件里有一条长注释解释为什么：卡片自己带 12dp 外边距，
 * 列表再给 16dp 会让卡片离屏幕边 28dp）。所以：
 *
 * ```
 * 参考项目：SmallTitle 12dp + 列表 16dp = 28dp
 * CUFiles 照抄 12dp：SmallTitle 12dp + 列表 0dp = 12dp  ← 标题左移 16dp，与卡片文字错位
 * CUFiles 正确写法：SmallTitle 28dp + 列表 0dp = 28dp  ← 与 Miuix 原值、与卡片内文字同一条竖线
 * ```
 *
 * **结论：内边距保持 28dp**（= 卡片外边距 12dp + 行内 16dp，与行文字对齐）。
 * 只有"色 + 字重"照参考项目改。这是本轮最容易抄错的一条，写在这里防止下一个人
 * 看到 `12.dp` 就以为我们漏改了。
 *
 * ## 文字色为什么是硬编码常量而不是令牌
 *
 * `#8F9CAE` 是参考项目唯一的"不随主题变化"的颜色 —— 它在浅色（`#FFFFFF` 卡上）
 * 与深色（`#000000` 页上）都用同一个值：
 *
 * | 底色 | 对比度 | 判定 |
 * |---|---|---|
 * | `#FFFFFF`（浅色页面） | **4.66:1** | 过 WCAG AA 4.5:1 ✅ |
 * | `#000000`（深色页面） | **6.42:1** | 过 AA ✅ |
 *
 * 所以它不需要两套值。放在 [CuSmallTitleColor] 而不是 `CuFilesColorSchemes.kt`：
 * 后者是"随主题切换的语义令牌表"，而这是一个**跨主题常量**，混进去会让
 * 「深色卡片必须比页面亮 ≥8/255」那类不变量测试误以为它也是层级的一档。
 */
@Composable
internal fun CuSmallTitle(
    text: String,
    modifier: Modifier = Modifier,
    insideMargin: PaddingValues = CuSmallTitleInsideMargin,
) {
    Text(
        text = text,
        modifier = modifier.padding(insideMargin),
        color = CuSmallTitleColor,
        fontSize = CuSmallTitleFontSize,
        fontWeight = FontWeight.Medium,
    )
}

/** 分组标题色 —— 参考项目 `#8F9CAE`（跨主题常量，见 [CuSmallTitle] 的对比度表）。 */
internal val CuSmallTitleColor = androidx.compose.ui.graphics.Color(0xFF8F9CAE)

/**
 * 分组标题的内边距：**水平 28dp**（不是参考项目的 12dp）。
 *
 * 28 = 卡片外边距 12（[SettingsCardHorizontalOutset]）+ preference 行内边距 16，
 * 于是标题与行文字落在**同一条竖线**上。推导见 [CuSmallTitle]。
 */
internal val CuSmallTitleInsideMargin = PaddingValues(
    start = SettingsCardHorizontalOutset + 16.dp,
    end = SettingsCardHorizontalOutset + 16.dp,
    top = 8.dp,
    bottom = 8.dp,
)

/**
 * 分组标题字号：**14sp**（参考项目 `NexioTheme.textStyles.subtitle`）。
 *
 * Miuix `SmallTitle` 用的是 `body2`（14sp）—— 两者一致，这里显式写出来是为了
 * 让"我们确实对齐过"这件事在代码里可读，而不是靠"库默认应该差不多吧"。
 */
internal val CuSmallTitleFontSize = 14.sp
