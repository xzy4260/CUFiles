package com.cufiles.ui.settings

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardColors
import top.yukonga.miuix.kmp.basic.CardDefaults

/**
 * 设置页的一张分组卡片 —— **Melox `ui/component/PageCard.kt` 的最小复刻**。
 *
 * ## 为什么换成 `Card` + `CardDefaults`（1.3.0）
 *
 * 1.2.0 用的是 `miuix-glass` 的 `GlassCard`（无 Backdrop 的"薄玻璃纸"）。用户 1.3.0 的
 * 反馈是「**设置界面非常不满意，参考 Melox 的**」——参考对象 Melox 的设置页
 * 用的正是 `MiuixCard(cornerRadius = CardDefaults.CornerRadius, insideMargin = …,
 * colors = CardDefaults.defaultColors())`，观感是**实心灰纸卡片**，不是半透明玻璃。
 * 玻璃面在白底上会透出底层 `background`，卡片与页面之间的层级被削弱成
 * "一层雾"，这正好是用户觉得"不满意"的那种廉价感。所以本轮对齐 Melox：
 * 实心 `surfaceContainer` + 16dp 圆角，不加阴影、不加描边。
 *
 * ## 三个数值逐条对照 Melox（`Melox SettingsScreen.kt:192-200`）
 *
 * | 项 | Melox | 这里 | 说明 |
 * |---|---|---|---|
 * | 卡片外边距 | `padding(horizontal = 12.dp).padding(bottom = 12.dp)` | 同 | 卡片**自己**带这圈外边距，列表不再给 `contentPadding.horizontal`，否则会变成 12+16=28dp |
 * | 圆角 | `CardDefaults.CornerRadius`（16dp） | 同 | 不写字面值，避免与库漂移 |
 * | 卡片内边距 | `CardDefaults.InsideMargin`（`PaddingValues(0.dp)`，实测见 javap） | 同 | **故意为 0**：preference 行自带左右 16dp，卡片再给一层会让文字离屏幕边 28dp |
 *
 * ## 卡片之间不放分隔线（也是照 Melox）
 *
 * Melox 的 `SettingsCard` 里 `LanguagePreference` / `DefaultHomePagePreference` /
 * `ArrowPreference` 直接相邻，**没有 `HorizontalDivider`**。1.2.0 我们在风格单选项之间
 * 插了分隔线，那是"三个单选项各占一行"才需要的；改成下拉 + 开关之后每行本身就是
 * 一个完整条目，MIUI 的设置卡片在这种形态下同样不画线。
 *
 * ## 纯黑背景（1.3.0 第 ③ 条）
 *
 * 卡片底色取 `CardDefaults.defaultColors()` ⇒ `surfaceContainer`。纯黑模式下
 * `theme/CuFilesColorSchemes.kt` 把 `surfaceContainer` 换成 `#141416`，于是
 * **页面（`background` = `#000000`）与卡片（`#141416`）同时变纯黑体系**，
 * 这里一行都不用改 —— 颜色只有一个真值源。
 */
@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    colors: CardColors = CardDefaults.defaultColors(),
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsCardHorizontalOutset)
            .padding(bottom = SettingsCardBottomOutset),
        cornerRadius = CardDefaults.CornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = colors,
        content = content,
    )
}

/** 卡片与屏幕边缘的水平间距（Melox 同为 12dp）。 */
internal val SettingsCardHorizontalOutset = 12.dp

/** 卡片与下方卡片 / 列表底部的间距（Melox 同为 12dp）。 */
internal val SettingsCardBottomOutset = 12.dp
