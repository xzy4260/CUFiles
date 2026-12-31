package com.cufiles.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import top.yukonga.miuix.kmp.basic.SwitchColors
import top.yukonga.miuix.kmp.basic.SwitchDefaults
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 开关（`SwitchPreference` / `Switch`）的**轨道配色约定** —— 跨界面共用。
 *
 * ## 为什么需要它（这不是"调色偏好"，是一条可读性缺陷的修复）
 *
 * `ui-auditor` 实测：0.1.21 的深色界面里，开关**未选中轨道几乎不可见**。
 *
 * 根因链（每一步都能核对）：
 *
 * 1. miuix `SwitchDefaults.switchColors()` 的 `uncheckedTrackColor` 默认取
 *    `MiuixTheme.colorScheme.secondary`；
 * 2. 而 CUFiles 的 `secondary` 是**中性填充**令牌（`PureBlackNeutralContainer = #222226`），
 *    它被压到"略高于卡片"是为了当**复选框 / 圆形按钮底**用；
 * 3. 卡片底是 `surfaceContainer = PureBlackSurfaceContainer = #1F1F22`；
 * 4. ⇒ 轨道 vs 卡片 = **1.037:1**，等于看不见。
 *
 * ## 同一个令牌被两个目的使用，而两个目的对对比度的要求不同
 *
 * | 用途 | 要求 | 1.037:1 够不够 |
 * |---|---|---|
 * | 中性**填充**（复选框底、圆按钮底） | "看得出比卡片高一层" | 够（而且不该更亮，否则抢内容） |
 * | 开关**轨道** | "看得出这条轨道有多长、开还是关" | **远远不够** |
 *
 * 所以修法**不是**把 `secondary` 提亮（那会波及复选框与圆按钮底，
 * 且会让中性填充抢内容），而是**在开关这一处覆盖轨道色**。
 *
 * ## 取值与实测对比度
 *
 * | 主题 | 轨道 | 卡片底 | 轨道 vs 卡片 | 白拇指 vs 轨道 |
 * |---|---|---|---|---|
 * | 深色 | `#6E6E76` | `#1F1F22` | **3.253:1** | **5.054:1** |
 * | 浅色 | `#A4A4AE` | `#FFFFFF` | **2.471:1** | 2.471:1 |
 *
 * 目标线：轨道 vs 卡片 **≥ 2:1**（理想 3:1）。
 *
 * ### 浅色为什么只到 2.471:1，不硬压到 3:1
 *
 * 轨道越深，轨道里的**白拇指**越糊 —— 白 vs `#94949A` 就分不开了。
 * **2.471:1 是两条约束的交点**：槽看得出来、白点也看得出来。
 * 深色没有这个矛盾（白拇指 vs `#6E6E76` = 5.054:1），所以直接取到 3.253:1。
 *
 * **而拇指才是"当前是开还是关"的主信号** —— 轨道可见是次要的。
 * 为了"让轨道达到 3:1"去压深轨道，会让拇指看不见，那是拿主信号换次信号。
 *
 * ## 深浅判据为什么不用 `isSystemInDarkTheme()`
 *
 * 本应用的主题是**应用内独立设置**的（设置页那一行写着
 * 「深色 / 浅色会立即应用，**并覆盖系统的夜间模式**」）。
 * 跟着系统走会在「**应用浅色 + 系统深色**」这个组合下取错色 ——
 * 那正是本应用**特有**的状态。所以判据取 `surfaceContainer` 的亮度：
 * 它与 miuix 自己判定"是否深色"用的是同一个函数（`luminance() < 0.5f`）。
 *
 * ## 为什么放在 `ui/components`
 *
 * 它是"跨界面复用的**组件级约定**"，与同目录的 `CuIcons` / `CuIndication` 同类。
 * 不放 `theme`：配色表只存"语义槽位 → 静态色值"，而这里需要读
 * `surfaceContainer` 做分支计算，塞进去等于给 miuix 的 8 槽 `SwitchColors`
 * 再造一套真值源。不放 `ui/glass`：那是浮层 / 毛玻璃一族，
 * 放进去会让"glass = 浮层"这条边界失效。
 *
 * ## 接口故意收窄
 *
 * 对外只有 [colors] 一个 `@Composable`，加上两个**纯值** [darkTrack] / [lightTrack]
 * （后者是给单测做 WCAG 计算用的 —— 纯 JVM 可算，不依赖设备）。
 * 这样：
 * - 调用点一行 `switchColors = CuSwitchTrack.colors()`；
 * - 单测可以直接拿色值算对比度，**不需要跑 Compose、不需要设备**。
 */
internal object CuSwitchTrack {

    /**
     * 深色未选中轨道。
     *
     * 比卡片 `#1F1F22` 亮 **3.253:1**；白色拇指在其上 **5.054:1**。
     */
    internal val darkTrack = Color(0xFF6E6E76)

    /**
     * 浅色未选中轨道。
     *
     * 比白卡片深 **2.471:1**（见类注释「浅色为什么只到 2.471」）。
     */
    internal val lightTrack = Color(0xFFA4A4AE)

    /**
     * 按当前配色取轨道色。
     *
     * @param surfaceContainer 当前配色的卡片底色（默认取 `MiuixTheme.colorScheme.surfaceContainer`）。
     *   显式传参是为了让单测能在**不进入组合**的情况下验证分支逻辑。
     */
    internal fun trackFor(surfaceContainer: Color): Color =
        if (surfaceContainer.luminance() < 0.5f) darkTrack else lightTrack

    /** 组合中的便捷入口。 */
    @Composable
    fun track(): Color = trackFor(MiuixTheme.colorScheme.surfaceContainer)

    /**
     * 组装 miuix 的 `SwitchColors`：**只换未选中轨道**，其余保持库默认。
     *
     * 选中态不动的理由：选中走 `primary`（品牌蓝），深浅两套下对卡片都在
     * 4.5:1 以上，本来就是可辨的。只修那条看不见的，改动面最小。
     */
    @Composable
    fun colors(): SwitchColors = SwitchDefaults.switchColors(
        uncheckedTrackColor = track(),
    )
}
