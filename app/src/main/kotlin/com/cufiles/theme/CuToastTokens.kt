package com.cufiles.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 0.1.67 用户拍板的「轻墨 Ink Capsule」Toast 视觉令牌（方向 B）。
 *
 * 用户选择：
 * - 造型选 B「轻墨」：深色、极小、单行、20dp 圆角胶囊；
 * - 动作胶囊用**中性灰**（不用品牌蓝，守住「品牌蓝稀缺」）；
 * - 位置沿用「霜纸」预览里的位置：底部居中、悬浮在底栏上方 12dp。
 *
 * 设计稿：`docs/toast-design-v2/`（B 方向 + 霜纸位置）。
 */
object CuToastTokens {
    /** 20dp 圆角 + 40dp 固定高 ⇒ 胶囊。 */
    val Corner = 20.dp
    val Height = 40.dp
    val MaxWidth = 320.dp

    val PaddingH = 18.dp

    /** 行内符号（成功勾 / 失败感叹号）：16dp。 */
    val IconSize = 16.dp
    val IconGap = 8.dp

    val TextSize = 14.sp
    val TextLine = 20.sp

    /** 可选动作胶囊：28dp 高、14dp 圆角，中性灰底 + 浅色文字。 */
    val ActionHeight = 28.dp
    val ActionCorner = 14.dp
    val ActionPaddingH = 12.dp
    val ActionGap = 10.dp
    val ActionTextSize = 13.sp
    val ActionTextLine = 18.sp

    /** 提示条与底栏（或导航条）之间的间距 —— 与霜纸预览位置一致。 */
    val HostBottomPadding = 12.dp

    /** 窄屏两侧最小安全边距。 */
    val HostHorizontalPadding = 20.dp

    /** 进场：140ms 淡入 + folmeSpring(0.9, 0.28) 0.92→1；退场：120ms 淡出。 */
    const val EnterFadeMillis = 140
    const val ExitMillis = 120
    const val EnterInitialScale = 0.92f
    const val ExitTargetScale = 0.96f

    /** 停留：普通 2.2s；带动作 5s。 */
    const val ShortDurationMillis = 2200L
    const val ActionDurationMillis = 5000L

    /** 墨底：浅色近黑；深色抬到石墨并配 1dp 暖白描边。 */
    val InkLight = Color(0xFF1F1F22)
    val InkDark = Color(0xFF2E2E33)
    val Content = Color(0xFFF2F2F2)
    val HairlineLight = Color(0x1AFFFFFF)
    val HairlineDark = Color(0x24FFFFFF)

    /** 语义符号色：取深色主题档（墨底恒为深色，浅色档压上去会发闷）。 */
    val Success = Color(0xFF57C08A)
    val Error = Color(0xFFF12522)

    /** 中性灰动作胶囊：14% 白叠在墨底上，文字保持与正文同色。 */
    val ActionFill = Color(0x24FFFFFF)

}

/**
 * 0.1.67「长按顶栏笔图标复制路径」专属小提示的令牌。
 *
 * 用户要求：
 * - 不用 Toast / Snackbar；
 * - 在触发位置（顶栏笔图标）附近随机位置显示；
 * - 蓝底白字「已复制文件路径」；
 * - 圆角、小一点（明显小于 Toast）。
 */
object CuCopyPathHintTokens {
    const val Text = "已复制文件路径"

    /**
     * 蓝底：比 `primary`（#3482FF）压深一档，白字对比度约 5.0:1；
     * 0.1.68 文字再小一档（11sp），仍保持可读。
     */
    val Background = Color(0xFF2568E6)
    val Content = Color(0xFFFFFFFF)

    /** 0.1.68：24dp 高 + 12dp 圆角 ⇒ 更圆的胶囊；明显小于 Toast（40dp）。 */
    val Corner = 12.dp
    val Height = 24.dp
    val PaddingH = 8.dp
    val TextSize = 11.sp
    val TextLine = 14.sp

    val ShadowRadius = 6.dp
    val ShadowOffsetY = 1.dp
    const val ShadowAlpha = 0.16f
    val ShadowColor = Color(0xFF000000)

    /**
     * 0.1.70：L 范围收紧到「离笔极近」。
     *
     * 用户反馈：0.1.69 的左下 L 范围过大，要求落在离笔图标极近的位置。
     * 现在 L 形不再是"从图标往左 128dp / 往下 56dp"的大块区域，而是紧贴图标边缘的
     * 两条窄带（按提示**边缘**计）：
     * - 左侧带：提示右沿距图标左沿 ∈ [Gap, Gap + NearGap]；
     * - 下侧带：提示上沿距图标下沿 ∈ [Gap, Gap + NearGap]；
     * - 左臂竖直方向仍覆盖图标上沿到图标底边以下（提示可贴图标左侧任意高度），
     *   下臂水平方向覆盖图标左沿到图标右沿（提示右边永不超过图标右边）。
     *
     * 0.1.73 进一步收紧：[NearGap] = 2dp ⇒ 边缘距离只有 **2..4dp**，几乎贴着笔图标。
     * 两臂区域仍是连续二维随机（面积加权选臂 + 区域内均匀取 X/Y）。
     */
    val NearGap = 2.dp
    val Gap = 2.dp

    /** 距窗口边缘的最小安全边距。 */
    val EdgeMargin = 6.dp

    const val VisibleMillis = 1200L
    const val EnterMillis = 100L
    const val ExitMillis = 100L
    const val EnterScale = 0.9f
}
