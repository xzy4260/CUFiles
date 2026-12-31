package com.cufiles.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 符号链接标识的**主题令牌**（0.1.24 t4）。
 *
 * ## 登记（本文件头）
 *
 * 本文件是 0.1.24 t4 **新增**的令牌文件，约定与 `CuSelectionToolbarTokens.kt` 相同：
 *
 * - 全部令牌都有默认值，不存在"忘了提供就崩"的路径；
 * - `ui/` 层不得出现字面色值 —— 这里允许；
 * - 浅色 / 深色（纯黑）各一套。
 *
 * ## 对比度是**算出来的**，不是估的
 *
 * 徽标会落在**四种**底上，而且非激活栏的内容还带 0.9 alpha
 * （`BrowserPane` 的 `contentAlpha`），会把徽标整体洗淡。校验口径取**最差的那一档**：
 *
 * | 场景 | 浅色底 | 深色底 |
 * |---|---|---|
 * | 激活栏卡片 | `#FFFFFF` | `#1F1F22` |
 * | 非激活栏（徽标 90% 洗淡） | `#F8F9FB` | `#141417` |
 * | 选中行（激活栏） | `#F1F6FF` | `#202B3E` |
 * | 选中行（非激活栏） | `#EEF4FD` | — |
 *
 * 浅色取 `#0C7A80`（最差 3.91:1）、深色取 `#62D6D6`（最差 8.20:1）——
 * 都过 WCAG 2.1 SC 1.4.11 的**非文字图形 3:1**。约束由
 * `ui/components/CuSymlinkBadgeTest` 逐档钉住（断言的是**算出来的比值**，
 * 改坏色值立刻红，而不是断言"有没有传参"）。
 *
 * ⚠️ 与 `CuFilesIconTints.kt` 同一条纪律：**不在注释里复述"抬了多少"** ——
 * 数值会漂移，注释不会。唯一真值源是下面的定义行。
 */
@Immutable
data class CuSymlinkBadgeColors(
    /** 正常链接的徽标色（青）。 */
    val link: Color,
    /** 失效链接的徽标色。 */
    val broken: Color,
)

/** 浅色：正常链接（最差 3.91:1，见文件头）。 */
private val SymlinkLight = Color(0xFF0C7A80)

/** 浅色：失效链接（与 `error` 同色相，但取更沉的一档，避免与"出错"提示抢）。 */
private val SymlinkBrokenLight = Color(0xFFB4362C)

/** 深色（纯黑）：正常链接（最差 8.20:1）。 */
private val SymlinkDark = Color(0xFF62D6D6)

/** 深色（纯黑）：失效链接。 */
private val SymlinkBrokenDark = Color(0xFFFF8A7A)

/**
 * 符号链接徽标配色 —— 判深浅必须看**当前渲染的配色**
 * （与 `CuFilesIconTints` / `CuSwitchTrack` 同一口径：配色引擎可以独立于系统主题）。
 */
@Composable
fun cuSymlinkBadgeColors(): CuSymlinkBadgeColors {
    val dark = MiuixTheme.colorScheme.background.luminance() < 0.5f
    return if (dark) {
        CuSymlinkBadgeColors(link = SymlinkDark, broken = SymlinkBrokenDark)
    } else {
        CuSymlinkBadgeColors(link = SymlinkLight, broken = SymlinkBrokenLight)
    }
}

/**
 * 徽标尺寸令牌（0.1.24 t4）。
 *
 * ## 每一档的取值依据
 *
 * - **高度 14dp**：行内已有一枚 12dp 的锁标记（`LockedBadge`）。徽标是**文字**，
 *   需要比图标多一圈内边距才读得出字形；14dp 是"两枚状态标记并排时锁仍不显小"的
 *   最紧一档。再小（12dp）时 9sp 的 `↗` 会贴到上下边框。
 * - **宽度 16dp**：`↗` 在 9sp 下宽约 8dp，加左右各 4dp 内边距。
 *   固定宽（而不是 `wrapContent`）是为了**失效态换成两字符 `↗̸` 时不抖** ——
 *   列表里"宽度跳一下"比"多两个字"更抢眼。
 * - **圆角 5dp**：行内选中胶囊是 12dp。徽标要读作"小标签"而不是"第二个胶囊"。
 * - **字号 9sp**：420dpi 上约 24px 字高。8sp（21px）时 `↗` 的箭头尖开始糊。
 * - **描边 1dp @ 55% / 底色 @ 16%**：见 `SymlinkBadge` 与 [CuSymlinkBadgeTokens.BorderAlpha]
 *   的推导（描边比实心块更"不抢眼"，但 34% 实测看不见容器形状）。
 */
object CuSymlinkBadgeTokens {
    val Height: Dp = 14.dp
    val Width: Dp = 16.dp
    val CornerRadius: Dp = 5.dp
    val BorderWidth: Dp = 1.dp
    val FontSize: TextUnit = TextUnit(9f, TextUnitType.Sp)

    /** 底色 = 徽标色 @ 这个 alpha。 */
    const val FillAlpha: Float = 0.16f

    /**
     * 描边 = 徽标色 @ 这个 alpha。
     *
     * ## 为什么是 0.55 而不是"再淡一点"
     *
     * 这条是**实测扫出来的**，不是审美选择。扫 0.34 / 0.45 / 0.55 / 0.70 四档后
     * 描边（合成后）相对卡片的对比度是：
     *
     * | 档 | 浅色链接 | 浅色失效 | 深色链接 | 深色失效 |
     * |---|---|---|---|---|
     * | 0.34 | 1.62 | 1.73 | 2.26 | 1.96 |
     * | 0.45 | 1.94 | 2.11 | 2.98 | 2.50 |
     * | **0.55** | **2.28** | **2.55** | **3.82** | **3.10** |
     * | 0.70 | 2.96 | 3.43 | 5.32 | 4.20 |
     *
     * 0.34 在浅色只有 **1.62:1** —— 描边几乎看不见，徽标读成"一个浮着的箭头"，
     * 容器形状消失，在一列彩色类型图标旁边容易被误认成"又一个图标"。
     * 0.70 则开始抢眼（深色 5.32:1 已经接近正文档）。
     * **0.55 是"容器形状明确可辨、但仍不与文字/图标抢"的档位。**
     *
     * 注意：承载**语义**的是 `↗` 字形本身（浅色最差 3.91:1 / 深色 8.20:1，
     * 过 WCAG 1.4.11 的 3:1），描边只负责"这是一个标签"的形状。
     */
    const val BorderAlpha: Float = 0.55f

    /** 徽标与相邻元素（锁标记 / 勾选框）之间的间距。 */
    val SlotGap: Dp = 4.dp
}
