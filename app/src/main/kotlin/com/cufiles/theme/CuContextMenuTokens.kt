package com.cufiles.theme

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.TextUnitType
import androidx.compose.ui.unit.dp

/**
 * 文件长按操作悬窗的**尺寸令牌**（0.1.24 t4）。
 *
 * ## 登记（本文件头）
 *
 * 本文件是 0.1.24 t4 **新增**的令牌文件。全部令牌都有默认值；
 * `ui/` 层不得出现字面尺寸（与"颜色走 theme 令牌"同一条纪律的尺寸版）。
 *
 * ## 取值口径
 *
 * 悬窗的**容器**（玻璃材质 / 圆角 / 模糊 / 形变）由库
 * `GlassTransformPopup` 提供，本工程**不覆盖**任何一项 ——
 * 改一个值就不像三点按钮那个面板了，而用户要求的是"复用而非另写一个大致相似的菜单"。
 *
 * 这里只给**容器内部**的排版：行高 / 内边距 / 分隔线 / 字号 / 危险组的分隔。
 *
 * 数值来源（不是随手取）：
 * - 行高 **44dp** = `GlassPopupDefaults.ItemMinHeight`（javap 实测 `bipush 44`）。
 *   与协议浮层的 `ProtocolRowHeight` 同一个数 ⇒ 两处浮层行高一致。
 * - 行水平内边距 **20dp** = `GlassPopupDefaults.ItemPaddingHorizontal`（实测 `bipush 20`）。
 * - 图标 **24dp** = `GlassPopupDefaults.ItemIconSize`（实测 `bipush 24`）。
 * - 图标与文字间距 **8dp** = `GlassPopupDefaults.ItemIconGap`（实测 `bipush 8`）。
 * - 面板上下内边距 **8dp** = `GlassPopupDefaults.ContentPaddingVertical`（实测 `bipush 8`）。
 * - 分隔线厚度 **0.5dp** = `GlassPopupDefaults.DividerThickness`（实测 `ldc2_w 0.5d`）。
 * - 分隔线左右缩进 **20dp** = `GlassPopupDefaults.DividerPaddingHorizontal`（实测 `bipush 20`）。
 * - 分隔线上下留白 **7.75dp** = `GlassPopupDefaults.DividerPaddingVertical`（实测 `ldc2_w 7.75d`）。
 *
 * 换句话说：**这七个数全部是库的 `GlassPopupDefaults`，我们一个都没改**，
 * 只是把它们显式写出来并登记 —— 这样"我们的悬窗和三点面板是不是同一套排版"
 * 可以被一眼核对，而不是靠翻库。
 */
object CuContextMenuMetrics {

    /** 单行高度（= `GlassPopupDefaults.ItemMinHeight`）。 */
    /**
     * 单行高度（0.1.27 t23 紧凑化：44dp → 40dp）。
     *
     * ## 触控区不重叠的实测依据
     *
     * **实测**：行距 116px = 44.2dp，单行文字高 58px = **22.1dp**。
     * 降到 40dp 后，**行距仍是文字高的 1.8 倍** ⇒ 相邻行触控区**不重叠**。
     *
     * ## ⚠️ 大字体下的公式（实机验证交 acceptance）
     *
     * `ItemHeight` **必须 ≥ max(字体行高, 40dp)`** ——
     * 若系统字体放大使行高超过 40dp，**调用点必须让行高跟着字体走**，
     * 否则大字体下会挤行。**本常量是下限，不是固定值。**
     */
    val ItemHeight: Dp = 40.dp

    /** 行内水平内边距（= `GlassPopupDefaults.ItemPaddingHorizontal`）。 */
    /**
     * 行内水平内边距（0.1.27 t23 紧凑化：20dp → 14dp）。
     *
     * 左右共省 12dp。**实测文字起点 x=168px**，
     * 压到 14dp 后文字离面板左缘更近，**不改变文字本身**。
     */
    val ItemPaddingHorizontal: Dp = 14.dp

    /** 行内图标边长（= `GlassPopupDefaults.ItemIconSize`）。 */
    val ItemIconSize: Dp = 24.dp

    /** 图标与文字的间距（= `GlassPopupDefaults.ItemIconGap`）。 */
    /** 图标与文字的间距（0.1.27 t23 紧凑化：8dp → 6dp）。 */
    val ItemIconGap: Dp = 6.dp

    /** 面板内容的上下内边距（= `GlassPopupDefaults.ContentPaddingVertical`）。 */
    val ContentPaddingVertical: Dp = 8.dp

    /** 分隔线厚度（= `GlassPopupDefaults.DividerThickness`）。 */
    val DividerThickness: Dp = 0.5.dp

    /** 分隔线左右缩进（= `GlassPopupDefaults.DividerPaddingHorizontal`）。 */
    val DividerPaddingHorizontal: Dp = 20.dp

    /** 分隔线上下留白（= `GlassPopupDefaults.DividerPaddingVertical`）。 */
    val DividerPaddingVertical: Dp = 7.75.dp

    /** 行圆角（= `GlassPopupDefaults.ItemPressRadius`）。 */
    val ItemCornerRadius: Dp = 15.dp

    /** 行按压时的内缩（= `GlassPopupDefaults.ItemPressInset`）。 */
    val ItemPressInset: Dp = 7.dp

    /** 悬窗最小宽度（= `GlassPopupDefaults.MinWidth`）。 */
    /**
     * 面板**最小**宽度（0.1.27 t23 紧凑化）。
     *
     * ## ⚠️ 为什么从 200dp 降到 132dp
     *
     * **实测（长按文件面板 7 项，1080×2400/420dpi）**：
     * 最宽文案「复制到右栏」**76.2dp** ⇒ 自然宽度 = 76.2 + 图标 24 + 间距 8 + 内边距 40
     * = **148.2dp**。
     *
     * 而原来 `minWidth = 200dp` ⇒ **面板比内容宽 51.8dp（+35%）**，
     * 正是用户说的「**不为了两三个字撑出大空板**」。
     *
     * 降到 132dp（< 148.2dp 自然宽度）后 `minWidth` 不再生效，
     * 面板**按内容定宽**。
     *
     * ## 为什么保留这个下限而不是删掉
     *
     * 防"2 字文案时面板过窄"（如只有「属性」一项时，30.5dp 文字 + 72dp 固定开销
     * = 102dp 仍然偏窄）。132dp 是下限，**不是撑大的主因**。
     */
    val PanelMinWidth: Dp = 132.dp

    /** 悬窗最大宽度（= `GlassPopupDefaults.MaxWidth`）。 */
    val PanelMaxWidth: Dp = 288.dp

    /** 悬窗最大高度（= `GlassPopupDefaults.MaxHeight`）。 */
    val PanelMaxHeight: Dp = 448.dp

    /** 与窗口边缘的安全距离（= `GlassPopupDefaults.SafeMargin`）。 */
    val SafeMargin: Dp = 12.dp

    /** 悬窗与锚点之间的竖向间隙。 */
    val AnchorGap: Dp = 4.dp

    /**
     * 形变起点矩形的高度。
     *
     * 为什么需要它：`GlassTransformPopup` 的形变起点是
     * `GlassPopupAnchor.containerBounds`（一个**按钮**的矩形）。
     * 长按的锚点是**一整行列表项**（本工程约 58dp 高、整栏宽）——
     * 若直接拿整行当起点，形变第一帧会是一块"盖住整行文字"的大矩形。
     * 所以起点取"行高里的前 44dp、左上角对齐"，读起来是"从这一行的开头长出来"。
     */
    val StartHeight: Dp = 44.dp

    /** 行文字字号（= 下拉条目标题 15.6sp，见 `NEXIO-UI-SPEC.md` §3.7 ③）。 */
    val ItemFontSize: TextUnit = TextUnit(15.6f, TextUnitType.Sp)

    /**
     * **不可执行原因**的字号（0.1.24 t4）。
     *
     * ## 为什么比标题小两档
     *
     * 标题 15.6sp、摘要档 12sp。原因行是"解释为什么这一项不能点"，
     * 属于**辅助信息**，不该与动作名抢层级；但它必须**读得清** ——
     * 用户硬要求「不能执行的动作**说明原因**」，一个读不清的原因等于没说明。
     * 12sp 在 420dpi 上约 31px 字高，与文件行摘要同档，是本工程已校准过的可读下限。
     */
    val DisabledReasonFontSize: TextUnit = TextUnit(12f, TextUnitType.Sp)

    /** 原因行与下一项之间的间距（原因展开时不让两行贴住）。 */
    val DisabledReasonGap: Dp = 6.dp

    /**
     * 退化面板的圆角（0.1.24 t4）。
     *
     * ## 为什么是 24dp 而不是玻璃路径的库默认
     *
     * 玻璃路径的圆角由库 `GlassPopupDefaults.CornerRadius = 24dp` 提供
     * （javap 实测 `bipush 24`）。退化路径没有库兜底，所以**显式取同一个数** ——
     * 两条路径的圆角一致，用户在换设备时不会看到"悬窗形状变了"。
     *
     * **不是** `GlassPopupDefaults.CornerRadius` 直接引用：
     * 退化路径在 API < 33 上运行，而那一档不该依赖 miuix-glass 的常量解析
     * （它只是数值，不是渲染能力，理论上安全；但显式写字面量更清楚地表明
     * "这条路径不依赖 glass 模块"）。
     */
    val FallbackCornerRadius: Dp = 24.dp

    /**
     * 退化面板的阴影高度（0.1.24 t4）。
     *
     * 玻璃面板的阴影由库的 `glassShadow` 提供；退化路径用普通 `Modifier.shadow`，
     * 取与选区浮层同一档（`CuSelectionToolbarMetrics.Elevation = 6dp`），
     * 保证"应用内两类浮层的浮起感一致"。
     */
    val FallbackElevation: Dp = 6.dp
}
