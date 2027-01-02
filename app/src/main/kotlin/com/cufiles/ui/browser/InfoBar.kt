package com.cufiles.ui.browser

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import top.yukonga.miuix.kmp.basic.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.cufiles.ui.Dimens
import com.cufiles.ui.components.CuRollingText
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 浏览器信息栏（0.1.34 t65 立，**0.1.41 t3 去重**）——
 * 「文件夹 N, 文件 M, 目录大小 X」**只一份**。
 *
 * ## 🔴 0.1.41 t3：用户推翻 0.1.34 的"左右各一组"
 *
 * ### 用户原话（第 4 条，语气很重）
 *
 * > 「还有**文件夹，文件和大小只显示一份就行**你怎么加个 **|** 然后**重复显示**，
 * >  **有病吗**，**空着的地方不显示就行**」
 *
 * ### 改前 → 改后
 *
 * ```text
 * 改前（0.1.40，被否掉）：
 *   文件夹 34, 文件 582, 目录大小 612B ｜ 文件夹 0, 文件 0
 *                                         ↑ 竖线  ↑ 重复的第二组
 *
 * 改后（0.1.41）：
 *   文件夹 34, 文件 582, 目录大小 612B
 * ```
 *
 * **只保留一份 = 当前激活栏**（`state.activeSlot`）。理由：
 * - "合计"会让「左 34/582 + 右 1/3」显示成 35/585 —— 用户不知道这个数指哪；
 * - "恒显示左栏"会造成"读的和看的不一致"（用户切到右栏时信息栏还说左栏）；
 * - 激活栏是**航行点**，顶栏面包屑已经是它的路径、L/R 徽标已经标着它 ⇒ 不引入新真值源。
 *
 * **已确认的代价**：两栏停在不同目录时，用户看不到另一栏有几个。
 * 取舍依据：这一行是 10sp 次级信息条，**不是对比面板**；"哪一栏是激活的"
 * 由 L/R 徽标 + 卡片色差回答，不必让信息栏再答一遍。
 *
 * ## 为什么它自己**不**画整行的背景/高度
 *
 * 这一行是**左右两块**共用的一条（右半是 `CuTaskStatusBar`）。本组件只画**自己的内容**，
 * 高度由**调用点的同一个 `Row`** 统一给（`Dimens.infoBarHeight`），两块因此必然同高、同一行。
 *
 * @param counts 激活栏的计数（含可选的目录大小文本）。
 * @param modifier 外部修饰符。
 */
@Composable
fun InfoBarLine(
    counts: InfoBarCounts,
    modifier: Modifier = Modifier,
    searchStatus: String? = null,
) {
    val color = MiuixTheme.colorScheme.onSurfaceVariantSummary
    if (searchStatus != null) {
        Text(searchStatus, modifier = modifier, fontSize = Dimens.infoBarFontSize, color = color,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    val labels = infoBarLabels(counts)
    val sizeText = counts.sizeText?.takeIf { it.isNotBlank() }

    // 0.1.69（用户：「顶栏下面的那一小栏的所有数字变更时用向上滑动的动画」）：
    // 不再把整行拼成一条静态 Text，而是拆成「静态标签 + CuRollingText 数字槽」：
    // - 文件夹数、文件数、目录大小文本（含数字）各自独立向上滑动；
    // - 标签（"文件夹 " / "文件 " / "目录大小 "）与两个空格分隔符保持静止；
    // - 行内文案规则仍与 `infoBarLabels` 完全一致（单测继续守纯函数口径）。
    Row(
        modifier = modifier.semantics { contentDescription = labels.text },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val folder = counts.folderCount
        val file = counts.fileCount
        if (counts.encrypted) {
            Text("已加密  ", fontSize = Dimens.infoBarFontSize, color = MiuixTheme.colorScheme.primary, maxLines = 1)
        }
        if (folder > 0) {
            Text(
                text = "文件夹 ",
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            CuRollingText(
                text = folder.toString(),
                style = androidx.compose.ui.text.TextStyle(fontSize = Dimens.infoBarFontSize),
                color = color,
            )
        }
        if (folder > 0 && file > 0) {
            Text(
                text = InfoBarGroupSeparator,
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }
        if (file > 0) {
            Text(
                text = "文件 ",
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            CuRollingText(
                text = file.toString(),
                style = androidx.compose.ui.text.TextStyle(fontSize = Dimens.infoBarFontSize),
                color = color,
            )
        }
        if (folder == 0 && file == 0 && !counts.encrypted) {
            Text(
                text = "空目录",
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
        }
        // 0.1.83：多选模式下额外显示「已选 N 项」（数字走滚动文本，与其它计数同源）。
        val lastSelected = remember { mutableIntStateOf(counts.selectedCount) }
        SideEffect { if (counts.selectedCount > 0) lastSelected.intValue = counts.selectedCount }
        AnimatedVisibility(
            visible = counts.selectedCount > 0,
            enter = expandHorizontally(tween(240), expandFrom = Alignment.Start) + fadeIn(tween(190)),
            exit = shrinkHorizontally(tween(200), shrinkTowards = Alignment.Start) + fadeOut(tween(145)),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = InfoBarGroupSeparator,
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            Text(
                text = "已选 ",
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            CuRollingText(
                text = (counts.selectedCount.takeIf { it > 0 } ?: lastSelected.intValue).toString(),
                style = androidx.compose.ui.text.TextStyle(fontSize = Dimens.infoBarFontSize),
                color = color,
            )
            Text(
                text = " 项",
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            }
        }
        if (sizeText != null) {
            Text(
                text = InfoBarGroupSeparator,
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            Text(
                text = "目录大小 ",
                fontSize = Dimens.infoBarFontSize,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                softWrap = false,
            )
            CuRollingText(
                text = sizeText,
                style = androidx.compose.ui.text.TextStyle(fontSize = Dimens.infoBarFontSize),
                color = color,
            )
        }
    }
}

/**
 * 信息栏**整行**的外壳：左半（[InfoBarLine]）与右半（[right] 槽）放进**同一个 `Row`**。
 *
 * ## 判据⑤：右侧任务区必须**紧贴最右**（0.1.41 第 4 条）
 *
 * > 「**任务那个挪到最右侧**（紧贴右侧，**不要顺次排在后面**）」
 *
 * ### 改前为什么"顺次排在后面"（实测证据）
 *
 * 0.1.40 的 `Row` 是 `[左半 weight(1f, fill=false)] [Spacer(3dp)] [右半]`。
 * `fill = false` 让左半**只吃自身宽度**，而 `Row` 的剩余空间默认落在**末尾** ——
 * 于是右半被"贴"在左半后面，右边留一大片空白。
 * 实测（`uiautomator dump`，1080×2400）：任务文案右边界 `x=997`，屏幕右沿 `1080`
 * ⇒ **还剩 83px = 31.6dp**，用户看到的就是"跟在后面"。
 *
 * ### 改后（⚠️ 第一版写法被实机证伪，见下方"两个 weight 是错的"）
 *
 * ```kotlin
 * InfoBarLine(..., modifier = Modifier.weight(1f))  // fill 默认 true ⇒ 撑满剩余
 * Spacer(Modifier.width(Dimens.infoBarItemGap))      // 最小缝，固定宽
 * right()                                             // ⇒ 紧贴内侧边界
 * ```
 *
 * ## 🔴 「两个 weight(1f)」是错的（我第一版踩了，实机证伪）
 *
 * 第一版写的是 `weight(1f, fill = false)` + `Spacer(weight(1f))`，并在注释里论证它
 * "语义精确"。**实测反证**：任务区右边界 998px ⇒ 距屏 103px = **39.2dp**，
 * 比 0.1.40 的 83px **还差 20px**。
 *
 * **根因**：`weight` 按比例**分配**剩余空间，两个 `1f` 就各得 50% —— 不是
 * "左半先拿自身宽、Spacer 再吃剩下"。代入实测数字（Row 可用 1038px、未加权 154px、
 * 剩余 884px）⇒ 各 442px；左半只需 381px 且 `fill=false` ⇒ 放弃 61px，
 * 而那 61px 落在末尾 ⇒ 右边界 998px，**与实测逐像素吻合**。
 *
 * ⇒ **只保留一个 weight**：左半撑满 ⇒ 右边界 1059px ⇒ 距屏 21px = **16dp**（正确）。
 *
 * ⚠️ 仍然必须保证"右半不被推到第二行"：这一行是 `Row`（**横向**），
 *    右半永远在同一行；`height` 由外层 `Box` 固定为 `Dimens.infoBarHeight`，两块同高。
 *
 * ## 上下间距（0.1.41 第 3 条）
 *
 * 用户原话：
 * > 「顶栏下面那一行**间距缩放得不够**，要求**挨在顶栏的文字下面一点点**
 * >  （不要完全挨到顶栏文字），然后**与下方文件区域的间距也缩小**」
 *
 * ### ⚠️ 队长批的是「`offset` 上提 8dp」，我核实后**没有用 offset**，理由是可算的
 *
 * `Modifier.offset` **不改变布局占位**，它把"画出来的内容"整体上移。于是：
 * ```text
 * 上间距 a 会减小多少，下间距 b 就增大多少（一对一的零和搬运）
 * ```
 * 用本机实测坐标代入（420dpi，2.625px/dp；顶栏文字墨迹底 y=228、信息栏墨迹 308..334、
 * 卡片顶 y=372，行高 24dp、行内上下余量各 18px）：
 * ```text
 * offset = 8dp = 21px ⇒ a = 80−21 = 59px = 22.5dp ✓（批的值）
 *                    ⇒ b = 38+21 = 59px = 22.5dp ✗（比改前的 14.5dp **更大**）
 * ```
 * ⇒ **offset 单独用会让用户抱怨的另一半变糟**，而用户要的是两头都小。
 *
 * ### 所以改用"压真实占位"：行高 + 上下 padding
 *
 * 生效的量只有三个，全部落在 `Dimens`（可 review）。
 * 下表是 **0.1.41 这一轮的变更记录**（历史，不是"当前值"；当前值只以 `Dimens` 为准）：
 * | 令牌 | 0.1.41 改前 | 0.1.41 改后 |
 * |---|---|---|
 * | `infoBarHeight` | 24dp | 20dp |
 * | `infoBarTopGap`（挂载点原用 `paneListHorizontalPadding`=2dp） | 2dp | 0dp |
 * | `infoBarBottomGap`（新增，原先没有这条令牌） | 2dp | 0dp |
 *
 * ⚠️ 读这张表时**不要把它当现状**：本工程的行高已被调整过三次
 * （0.1.34 → 0.1.37 → 0.1.41），表里的"改后"随时会变成下一轮的"改前"。
 * 真值源永远是 `Dimens`。
 *
 * **20dp 是怎么定的（不是拍的）**：11sp 任务文案的**行框高 16.38dp**
 * （实测 ascent 12.95 + descent 3.43）**比 14dp 图标还高** —— 所以行高要按**文字**算，
 * 不能按图标算。0.1.40 的 24dp 扣掉 `VerticalPadding` 上下各 4dp ⇒ 文字预算 **16dp**。
 * 本轮 padding 同步压到 2dp ⇒ `20 − 2×2 = 16dp`，**与 0.1.40 的文字预算完全一致**
 * ⇒ 收紧间距但**不引入任何裁字风险**。
 *
 * ⚠️ 我先取过 18dp（按 `14dp 图标 + 2×2dp` 算的下限），那是**算错了对象**：
 *    18 − 4 = 14dp 预算 < 16.38dp 行框 ⇒ 11sp 文字会被裁（破坏判据⑦"仍是一行"）。
 *
 * **实测预测**（上面的坐标 + 行内余量）：
 * ```text
 * a: 55（顶栏余量）+ 0 + (20×2.625−27)/2 = 67.8px = 25.8dp（改前 30.5dp，−15%）
 * b: (20×2.625−27)/2 + 0 + 15.75（卡片自己的 6dp inset）= 28.5px = 10.9dp（改前 14.5dp，−25%）
 * ```
 *
 * ## 为什么 offset 与 padding 都**不能**盖住文件区的点击热区（队长要求验证的那条）
 *
 * 本组件**只在自己的布局槽里**加 padding（`top`/`bottom`），且**不用负值**、
 * **不用 offset** ⇒ 上边界的起点不高于顶栏的下边界、下边界的终点不越过卡片的上边界
 * ⇒ 文件区第一行（在卡片内、卡片带 6dp inset）的触摸区域与信息栏的触摸区域
 * **几何上不相交**。这是"不重叠"的**结构性**保证，不是靠数值凑的。
 *
 * @param counts 激活栏的计数。
 * @param right 右半槽（`CuTaskStatusBar`）。
 * @param modifier 外部修饰符。
 */
@Composable
fun InfoBarRow(
    counts: InfoBarCounts,
    modifier: Modifier = Modifier,
    searchStatus: String? = null,
    right: @Composable RowScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            // 上下间距（0.1.41 第 3 条）：两条令牌，默认 0 —— 见 KDoc 的账。
            .padding(
                top = Dimens.infoBarTopGap,
                bottom = Dimens.infoBarBottomGap,
            )
            .height(Dimens.infoBarHeight)
            .padding(horizontal = Dimens.infoBarHorizontal),
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // ── 左半 `weight(1f)`（**fill 保持默认 true**）────────────────────
            //
            // ## 🔴 0.1.41 t3 实机证伪：我上一版用「`weight(fill=false)` + `Spacer(weight(1f))`」是**错的**
            //
            // 我当时的推理是"左半只吃自身宽、Spacer 吃掉全部富余 ⇒ 右半被顶到最右"。
            // **实测不成立**（emulator-5556，1080×2400）：
            // ```text
            // 任务可点区右边界 = 998px ⇒ 距屏幕右沿 103px = 39.2dp
            // 而 0.1.40（改前）= 83px = 31.6dp  ⇒ **改后反而更差 20px**
            // ```
            // **根因**：Compose 的 `weight` 是**按权重比例分配剩余空间**，不是"先到先得、
            // 后者吃剩"。两个 `weight(1f)` ⇒ **各分 50%**：
            // ```text
            // Row 可用 = 1080 − 2×16dp(42px) = 1038px
            // 未加权   = Button 146px + Spacer(3dp=8px) = 154px
            // 剩余 R   = 884px ⇒ 每个 weight 目标 = R/2 = 442px
            // · InfoBarLine 只需 381px（≤442）⇒ fill=false ⇒ 只取 381px，**放弃 61px**
            // · Spacer 取满 442px ⇒ 那 61px 白扔在末尾
            // ⇒ 右边界 = 998px   ← 与实测 998 **逐像素吻合**
            // ```
            //
            // ## 正确写法：**只留一个 `weight(1f)`**（fill 用默认 true）
            //
            // 左半把"剩余全部"撑满 ⇒ 任务区必然紧贴内侧边界：
            // ```text
            // 左半槽位 = R = 884px ⇒ 右边界 = 1038 + 21 = 1059px
            // ⇒ 距屏幕右沿 21px = **16.0dp**（= infoBarHorizontal，正确值）
            // ```
            // 而 `InfoBarLine` 里是 `Text(maxLines=1, Ellipsis)`：槽位比文字宽时文字**左对齐、
            // 空白在右** ⇒ 视觉仍是"计数在左、任务在最右"，同时**点击热区不再有多余空隙**。
            //
            // ⚠️ 这里**不留** `Spacer(weight(1f))`：它与左半的 weight 会平分空间（就是上一版的 bug）。
            InfoBarLine(
                counts = counts,
                modifier = Modifier.weight(1f),
                searchStatus = searchStatus,
            )
            // 左半与右半之间的**最小**呼吸（固定宽，不参与分配）。
            Spacer(Modifier.width(Dimens.infoBarItemGap))
            right()
        }
    }
}
