package com.cufiles.ui.picker

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.cufiles.core.SizeText
import com.cufiles.data.FileEntry
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.FileEntryIcon
import com.cufiles.ui.browser.LocalFileNameMaxLines
import com.cufiles.ui.components.CuCompactFileRow
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType

/**
 * 选择器里的一行。
 *
 * ============================================================================
 * ## 为什么这是**另一份**行壳，而不是主界面 `FileRow` 加开关
 *
 * 用户要求「文件区域与原来双栏的界面逻辑一致」。一致的是**读目录 / 导航 / 排序 /
 * 转场**（那些全部复用 `BrowserState`，一行没抄）；[FileRow] 是**第四种用法**：
 *
 * | 用法 | 复选框位置 | 复选框何时出现 |
 * |---|---|---|
 * | 主界面（浏览） | **右**（`endActions`） | 有任意选择时 |
 * | 选择器·多选 | **左**（`startAction`） | 仅文件行显示 |
 * | 选择器·单选文件 | 无 | — |
 * | 选择器·选文件夹 | 无 | 通过顶栏确认当前目录 |
 *
 * 用户原话是「**如果支持多选就在每个文件前面加复选框**」——**前面**是硬要求。
 * 给主界面 `FileRow` 加 `leadingCheckbox` 参数能做到，但那样它内部就有**两个互斥的
 * Checkbox 分支**，而那个函数同时还在被另一处改动（大小显示）。
 * 两份独立实现各自简单，比一份带互斥分支的共用实现更不容易长期腐化
 * （`docs/T2-FILE-PICKER.md` §6 记录了这条裁决）。
 *
 * ============================================================================
 * ## 「视觉必须与主界面一致」怎么保证
 *
 * 每一处尺寸 / 字号 / 圆角 / 动效都取**同一批令牌**，不写字面量：
 *
 * | 元素 | 令牌 | 与主界面 |
 * |---|---|---|
 * | 行外距 | `Dimens.paneListHorizontalPadding` × `Dimens.listItemSpacing` | 同一对 |
 * | 行圆角 | `Dimens.listItemSelectedCornerRadius` | 同一个 |
 * | 行内距 | `Dimens.listItemHorizontalPadding` × `Dimens.listItemVerticalPadding` | 同一对 |
 * | 图标 | `Dimens.listItemIconSize` + `FileEntryIcon`（同一个函数） | **同一个组件** |
 * | 标题字号 | `Dimens.listItemTitleFontSize` + `FontWeight.Medium` | 同一个 |
 * | 摘要字号 | `Dimens.listItemSummaryFontSize` | 同一个 |
 * | 摘要内容 | `SizeText.formatEntrySubtitle` | **同一个纯函数** |
 * | 选中底色 | `primaryContainer` @ 0.55 alpha | 同一个表达式 |
 * | 选中标题色 | `colors.primary` | 同一个 |
 * | 按压缩放 | `Card(pressFeedbackType = Sink)` | 同一条路径 |
 * | 复选框出现动效 | `Motion.stateChange` / `Motion.slotActivate` 缩放 0.6 | 同一组 |
 *
 * 唯一的差别是**复选框的位置**与**它恒显示**——这两条正是需求要求的。
 *
 * ============================================================================
 * ## 摘要为什么是同步的（不挂 `DirectorySizeCache`）
 *
 * 主界面的文件夹摘要会异步统计总大小（走授权链递归），那是一件很重的事
 * （`DirectorySizeCache` 并发=1、可能跑几十秒）。选择器里：
 * 1. 用户是来**选东西**的，不是来核大小的；
 * 2. 选文件夹模式下连文件都不显示，目录大小更没有意义；
 * 3. 异步统计会让行高在"统计出来之后"变一次（摘要从"只有日期"变成"日期 + 大小"），
 *    而选择器里的行高变化会直接干扰点击（行移位 = 点错）。
 *
 * 所以这里只显示**日期**（`SizeText.formatEntrySubtitle(epochMillis, sizeText)` 的
 * `sizeText` 传空串 —— 那是与主界面**同一个**纯函数，只是少传一半）。
 * 文件的大小仍然显示（那个是同步可得的）。
 */
@Composable
fun PickerRow(
    entry: FileEntry,
    selected: Boolean,
    /**
     * 复选框是否显示。
     *
     * 由 [PickerState] 决定：**多选恒显示**、单选一律不显示（单选下"选中"这个状态
     * 没有第二层含义 —— 点一下就直接返回了）。
     */
    showCheckbox: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    // 0.1.61：与主界面 `FileRow` 同一优化口径 —— 静态派生选中底色 / 标题色。
    // 每行 2 个 `animateColorAsState` + 1 个从未被读取的 `checkboxScale`
    // 在滚动时是「可见行数 × 3」的常驻动画状态；而这两个值只在点选时变化，
    // 静态切换对选择器来说已经足够清晰，省下的每帧依赖比较与内存更值钱。
    val selectedContainer = if (selected) {
        colors.primaryContainer.copy(alpha = 0.55f)
    } else {
        Color.Transparent
    }
    val titleColor = when {
        selected -> colors.primary
        entry.hidden -> colors.onSurfaceVariantSummary
        else -> colors.onSurface
    }
    Card(
        modifier = modifier
            // widthIn 在前、fillMaxWidth 在后：先把可用宽度夹到上限，再填满它。
            // 上限与主界面同一个（横屏时内容居中，不贴左留一大片空白）。
            .widthIn(max = PickerListContentMaxWidth)
            .fillMaxWidth()
            .graphicsLayer { alpha = if (enabled) 1f else .36f }
            .semantics {
                if (!enabled) disabled()
                if (showCheckbox) toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
            }
            .padding(
                horizontal = Dimens.paneListHorizontalPadding,
                vertical = Dimens.listItemSpacing,
            ),
        cornerRadius = Dimens.listItemSelectedCornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = selectedContainer,
            contentColor = colors.onSurfaceContainer,
        ),
        // 与主界面同一档按压反馈（`Sink` + `showIndication = false`）：
        // 按下去是整行轻微下沉，不是水波纹。
        pressFeedbackType = if (enabled) PressFeedbackType.Sink else PressFeedbackType.None,
        showIndication = false,
        onClick = onClick.takeIf { enabled },
    ) {
        CuCompactFileRow(
            startAction = {
                // ⚠️ **必须**自己包一层 `Row`。
                //
                // Miuix `BasicComponent` 的 `startAction` 插槽是一个**纵向**容器
                // （实测：把复选框与图标两个子项直接放进去，它们会上下堆叠 ——
                // 截图上表现为"复选框在图标上方"，`docs/picker-evidence/03-*.png`）。
                // 主界面没有暴露这个问题，因为它只往这个槽里放**一个**子项（图标）。
                //
                // 我们这里要放两个（复选框 + 图标），所以显式给一个横排 + 居中。
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 复选框在**前面**（用户原话「每个文件前面加复选框」）。
                    //
                    // `onClick = null`：勾选由**整行**点击驱动（用户原话
                    // 「多选时点击文件也视作点击复选框」）。勾选框自己再挂 onClick
                    // 会让"点勾选框"与"点行"走两条路径，出现"点一次切两次"。
                    // 主界面的 Checkbox 也是 `onClick = null`（同一个口径）。
                    // 0.1.61：`showCheckbox` 在一次选择内是常量；旧的每行
                    // `AnimatedVisibility` 只是白白为可见行各建一份 Transition。
                    // 直接条件渲染，零动画对象、零额外图层。
                    if (showCheckbox) {
                        Checkbox(
                            state = if (selected) ToggleableState.On else ToggleableState.Off,
                            onClick = null,
                        )
                        Spacer(Modifier.width(PickerCheckboxGap))
                    }
                    Box(
                        modifier = Modifier.width(Dimens.listItemIconBoxSize),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!enabled && entry.isDirectory) {
                            CuIcon(CuSymbols.folder, null, tint = colors.onSurfaceVariantSummary, size = Dimens.listItemIconSize)
                        } else FileEntryIcon(entry = entry, size = Dimens.listItemIconSize)
                    }
                }
            },
        ) {
            // 标题 / 摘要自绘（与主界面同一原因：Miuix 的 String 重载不给
            // `maxLines` / `overflow`，长名字会无限折行、行高失控）。
            Text(
                text = entry.name,
                fontSize = Dimens.listItemTitleFontSize,
                fontWeight = FontWeight.Medium,
                color = titleColor,
                maxLines = LocalFileNameMaxLines.current,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = entrySubtitle(entry),
                fontSize = Dimens.listItemSummaryFontSize,
                color = colors.onSurfaceVariantSummary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 「..」行（返回上一级）。
 *
 * **与主界面同一条口径**，但**不带复选框**：它不是一个可以被选中的条目
 * （用户不可能"选择上一级"）。这处差异是语义决定的，不是视觉偷懒。
 */
@Composable
fun PickerParentRow(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    val disabledTint = colors.disabledOnSecondaryVariant
    val titleColor by animateColorAsState(
        targetValue = if (enabled) colors.onSurface else disabledTint,
        animationSpec = Motion.stateChange(),
        label = "pickerParentTitle",
    )
    val iconTint by animateColorAsState(
        targetValue = if (enabled) colors.onSurfaceVariantActions else disabledTint,
        animationSpec = Motion.stateChange(),
        label = "pickerParentIcon",
    )
    val arrowAlpha by animateFloatAsState(
        targetValue = if (enabled) 1f else 0.65f,
        animationSpec = Motion.stateChange(),
        label = "pickerParentArrowAlpha",
    )
    Card(
        modifier = modifier
            .widthIn(max = PickerListContentMaxWidth)
            .fillMaxWidth()
            .padding(
                horizontal = Dimens.paneListHorizontalPadding,
                vertical = Dimens.listItemSpacing,
            ),
        cornerRadius = Dimens.listItemSelectedCornerRadius,
        insideMargin = PaddingValues(0.dp),
        colors = CardDefaults.defaultColors(
            color = Color.Transparent,
            contentColor = colors.onSurfaceContainer,
        ),
        pressFeedbackType = if (enabled) PressFeedbackType.Sink else PressFeedbackType.None,
        showIndication = false,
        onClick = onClick.takeIf { enabled },
    ) {
        CuCompactFileRow(
            startAction = {
                Box(
                    modifier = Modifier.width(Dimens.listItemIconBoxSize),
                    contentAlignment = Alignment.Center,
                ) {
                    CuIcon(
                        symbol = CuSymbols.up,
                        contentDescription = null,
                        size = Dimens.listItemIconSize,
                        tint = iconTint,
                        // alpha 挂在**绘制层**上（`graphicsLayer { }` 的 lambda 重载）：
                        // 与主界面 `ParentDirectoryRow` 同一做法 —— 动画帧只让绘制失效，
                        // 不触发这一行的重组。
                        modifier = Modifier.graphicsLayer { this.alpha = arrowAlpha },
                    )
                }
            },
        ) {
            Text(
                text = "..",
                fontSize = Dimens.listItemTitleFontSize,
                fontWeight = FontWeight.Medium,
                color = titleColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (enabled) "返回上一级" else "已在顶层",
                fontSize = Dimens.listItemSummaryFontSize,
                color = if (enabled) colors.onSurfaceVariantSummary else disabledTint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 行摘要：文件是「日期 + 大小」，目录只有日期。
 *
 * 口径见 [PickerRow] 类文档最后一段。格式由 `core/SizeText` 提供（与主界面同一个
 * 纯函数），因此日期的格式（`26-12-06 12:04`）**逐字符相同**。
 */
private fun entrySubtitle(entry: FileEntry): String {
    val size = if (entry.isDirectory || entry.size < 0L) "" else SizeText.formatSize(entry.size)
    return SizeText.formatEntrySubtitle(epochMillis = entry.lastModified, sizeText = size)
}

/**
 * 列表内容块的宽度上限。
 *
 * 与主界面 `BrowserPane` 的 `ListContentMaxWidth`（360dp）**同一个值、同一个理由**：
 * 横屏时单栏会宽到 900dp+，行内容左对齐后右侧一片空白；夹到 360dp 并居中
 * 能把视觉重心收住。竖屏下 360dp 大于栏宽，等于没有效果。
 *
 * ⚠️ 为什么**不**直接 import `BrowserPane` 里那个 `private val`：它是 `private`
 * （放开可见性要改 `BrowserPane.kt`，那正是我们要避开的东西）。
 * 两处都写 360dp 的代价是"改一处忘另一处"，所以这里显式记录
 * 「值来自 BrowserPane，改动时必须同步」。
 */
internal val PickerListContentMaxWidth = 360.dp

/**
 * 复选框与后面图标之间的缝。
 *
 * ============================================================================
 * ## 为什么这个值是从**像素测量**倒推出来的（4dp → 10dp）
 * ============================================================================
 *
 * 第一版取 4dp，理由听上去很合理（"与主界面 `LockedBadge` 后那个 4dp 同一档"）。
 * 但它在实机上**读起来不对**：`docs/picker-evidence/03-pick-file-multi.png` 里
 * 复选框与文件夹图标看起来像一个被压扁的复合图形，而不是"两个并排的元素"。
 *
 * ### 实测（1080×2400 @420dpi，1dp = 2.625px）
 *
 * 逐像素扫第一行（文件夹「1」）的墨迹横向区间：
 *
 * | 元素 | 横向区间 | 宽度 |
 * |---|---|---|
 * | 复选框（灰圆） | x = **99 … 166** | 67px ≈ 25.5dp（Miuix `Checkbox` 的 20dp 触控盒 + 内缩） |
 * | 文件夹图标 | x = **184 … 221** | 37px ≈ 14.1dp（`listItemIconSize` 19dp 的实际墨迹） |
 * | 标题「1」 | x = **250 … 296** | — |
 *
 * 于是：
 *
 * ```
 * 复选框 → 图标：184 − 166 = 18px ≈ 6.9dp    ← 改前（设的是 4dp，实际被 Checkbox 自身内缩吃掉一部分）
 * 图标   → 标题：250 − 221 = 29px ≈ 11.0dp   ← 同一行的**原生节奏**
 * ```
 *
 * **问题就在这里**：这两个缝**不一样宽**，而且"复选框→图标"比"图标→标题"窄了近 40%。
 * 眼睛会把间距更近的两个东西归成一组 —— 于是复选框被读成图标的一部分，
 * 而不是"和图标并列的另一个前置元素"。这也正是用户/captain 看到的"贴在一起"。
 *
 * ### 结论：让两个缝**同宽**
 *
 * 把这一条从 4dp 提到 **10dp**，目标是把测量值从 18px 拉到约 **44px ≈ 16.8dp**：
 *
 * ```
 * 复选框 → 图标：目标 ≈ 44px
 * 图标   → 标题：29px（不变）
 * ```
 *
 * ⚠️ 这里**刻意让"复选框→图标"略大于"图标→标题"**（44 vs 29），而不是精确相等。
 * 原因：复选框是**状态控件**（它有一个浅灰的圆形底盘），图标是**内容**。
 * 状态控件与内容之间需要比"内容与内容之间"更大的呼吸 —— 这是列表设计的通行做法
 * （对照主界面 `endActions`：右侧复选框之前同样隔着 `LockedBadge` 的 4dp + 行内边距）。
 * 若两缝精确相等，复选框的圆底盘会**压住**图标的视觉起点，反而更像一体。
 *
 * ### 与主界面 `endActions` 的关系（为什么不能直接抄它）
 *
 * 主界面把复选框放在 `endActions`（右侧）：那边是"内容 → 复选框"，
 * 内容本身有 `insideMargin.horizontal = 10dp` 收尾，缝由**行内边距**提供。
 * 我们放在 `startAction`（左侧）：缝必须由**插槽内的显式 Spacer** 提供，
 * 而 `startAction` 的起点紧贴 `insideMargin`，没有可借的余量。
 * 所以两者**不能共用一个数字**，只能"呼吸感相当" —— 本文件的做法是把
 * 复选框与图标之间做成比图标与标题更宽的一档，读起来层级更清楚。
 *
 * ## 为什么不用 `Dimens.` 令牌
 *
 * `ui/Dimens.kt` 是全工程共享文件，而 0.1.21 这一轮有另一条任务在按审计统一令牌表 ——
 * 往里面加"只被一个新增模块使用"的条目，会让那次统一多出一次合并冲突。
 * 选择器专属度量因此留在本包（`docs/T2-FILE-PICKER.md` §6 记录这条边界）。
 */
internal val PickerCheckboxGap = 10.dp
