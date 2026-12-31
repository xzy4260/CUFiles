package com.cufiles.ui.picker

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.CuIconAction
import com.cufiles.ui.browser.cuPressFeedback
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 选择器顶栏。
 *
 * ============================================================================
 * ## 布局（0.1.23 用户第 ⑪ 条改版后的形状）
 *
 * ```
 * ┌─────────────────────────────────────────────────────────────┐
 * │  ✕  选择文件（可多选） 已选 2 项                     （✓）   │
 * │     /storage/emulated/0/DCIM                                 │
 * └─────────────────────────────────────────────────────────────┘
 * ```
 *
 * | 位置 | 元素 | 用户原话 |
 * |---|---|---|
 * | 左上 | **叉叉（✕）** = 关闭选择器，返回 `RESULT_CANCELED` | 「顶栏左上角显示叉叉（关闭选择器）」 |
 * | 标题 | **左对齐**，紧贴叉叉右侧 | 「顶栏那个**标题左对齐**」 |
 * | 标题下 | **灰色小字 = 当前路径**，左对齐、与标题**同一左沿** | 「下面的地址是以**灰色小字**显示在标题下的，**不要新开一行**」 |
 * | 右上 | **对勾（✓）** —— **只在多选与文件夹选择时显示** | 「右上角显示对勾表示确认选择（只在多选与文件夹选择时显示）」 |
 *
 * ============================================================================
 * ## 0.1.23（用户第 ⑪ 条）：从"两行居中"改成"一个左对齐文本块"
 *
 * 用户原话：
 *   「还有顶栏那个标题左对齐，下面的地址是以灰色小字显示在标题下的，不要新开一行」
 *
 * ### 改前（本文件的上一版）
 *
 * ```
 * ┌─────────────────────────────────────────────────────────────┐
 * │  ✕          选择文件                                  （✓） │  ← 标题**居中**
 * │         /storage/emulated/0/DCIM                              │  ← 居中、且是**独立一行**
 * └─────────────────────────────────────────────────────────────┘
 * ```
 *
 * 当时的两条理由是「路径可能很长，单行放不下标题 + 路径」与「用户说的是'标题下面'」。
 * **第二条把用户的"下面"读成了"另起一行"** —— 用户这次明确否认了这个读法
 * （"不要新开一行"）。而第一条其实**不成立**：标题与路径各自 `maxLines = 1` +
 * ellipsis 已经保证它们永远放得下，`Column` 本来就不会让它们互相挤压。
 *
 * ### 改后的结构
 *
 * ```
 * Row(verticalAlignment = CenterVertically)
 *  ├ CuIconAction(✕)                       ← 40dp 触控盒，位置不变
 *  ├ Column(weight = 1f, **左对齐**)        ← 「一个文本块」：标题 + 路径
 *  │   ├ Text(title)      ── 17sp, onSurface
 *  │   └ Text(pathText)   ── 12sp, onSurfaceVariantSummary（灰）
 *  └ 确认按钮（✓）                       ← 只在多选与选文件夹时显示
 * ```
 *
 * **"不要新开一行"的落点**：路径从"`Column` 的第二个直接子项（横跨整宽）"变成
 * "标题那个 `Column` 里的第二行"。它因此：
 * - 左沿与标题**严格对齐**（同一个 `Column` 的同一条 start 边）；
 * - 不再横跨整宽（改前它的 `start` padding 取 `topBarIconButtonSize`，为了不与 ✕ 撞）；
 * - 不再居中（改前是 `TextAlign.Center`）。
 *
 * ### 为什么路径**紧凑**地贴着标题（不额外 spacing）
 *
 * 两者都是单行文本，默认 `lineHeight` 已经把行盒撑到字号之上。再叠一个
 * `Arrangement.spacedBy` 会让"标题 + 地址"读起来像两个独立元素 —— 用户要的是
 * **一个**标题块（"地址…显示在标题**下**"）。所以这里 0 间距，靠行高自然分开。
 *
 * ### 高度：改后**总高不变**
 *
 * 改前顶栏有 `heightIn(min = Dimens.topBarHeight)` 且路径行在 `Row` **之外**，
 * 于是顶栏总高 ≈ `max(topBarHeight, 图标盒) + 路径行高`。改后两者在同一个 `Row` 里，
 * 顶栏高 = `max(topBarHeight, 图标盒, 文本块高)`。文本块高 ≈ 17sp 行高 + 12sp 行高
 * ≈ 44dp < `topBarHeight`（48dp），因此**行数少了一行，但顶栏高度由
 * `topBarHeight` 兜住，列表不会跳**。这一点由 [PickerTopBarBlocksHeight] 表达。
 *
 * ============================================================================
 * 请求模式在本次选择期间固定。只过渡确认键颜色，数量变化时保留标题及路径的起点。
 */
@Composable
fun PickerTopBar(
    title: String,
    selectedCount: Int?,
    /** 灰色小字：当前路径。空串时该行不占高度。 */
    pathText: String,
    /** 对勾是否显示（`PickerRequest.showsConfirm`）。 */
    showsConfirm: Boolean,
    /** 对勾是否可点。**不可点时仍然显示**（那正是"我现在不能确认"的表达）。 */
    confirmEnabled: Boolean,
    onClose: () -> Unit,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MiuixTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 8.dp)
            .heightIn(min = Dimens.topBarHeight),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // ── 左上：叉叉（关闭） ──
        // 图标取 `CuSymbols.cancel`（Miuix 的 `Close1`），与主界面路径栏的"叉"
        // 是**同一个符号** —— 用户对"叉就是取消"这件事的肌肉记忆在两处一致。
        CuIconAction(
            symbol = CuSymbols.cancel,
            contentDescription = "关闭选择器",
            onClick = onClose,
            tint = colors.onSurface,
            size = Dimens.topBarIconButtonSize,
            iconSize = Dimens.topBarIconSize,
        )

        // ── 标题 + 地址：**一个**左对齐的文本块（用户第 ⑪ 条） ──
        //
        // `weight(1f)` 让它吃掉 ✕ 与 ✓ 之间的全部宽度；`Column` 的默认
        // `horizontalAlignment = Alignment.Start` 就是"左对齐" ——
        // **不要**再给标题加 `textAlign = Center`（改前那个居中是本轮要删掉的东西）。
        Column(
            modifier = Modifier
                .weight(1f)
                // 左边留 4dp：✕ 的图标在 40dp 盒里居中 ⇒ 图标墨迹左沿距盒左约 8dp；
                // 这里 4dp 让标题墨迹起点与图标墨迹起点接近齐平，同时不贴死
                // （贴死会让标题读起来像叉叉的一部分）。
                .padding(start = 4.dp, end = 4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = PickerTitleFontSize,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selectedCount != null) {
                    Text(
                        text = "已选 ${selectedCount} 项",
                        modifier = Modifier.padding(start = 8.dp),
                        color = if (selectedCount > 0) colors.primary else colors.onSurfaceVariantSummary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
            if (pathText.isNotEmpty()) {
                Text(
                    text = pathText,
                    fontSize = PickerPathFontSize,
                    color = colors.onSurfaceVariantSummary,
                    maxLines = 1,
                    // `MiddleEllipsis`：路径的**尾部**才是用户最需要看的（当前在哪一层），
                    // 从中间省略能同时保住 `/storage/emulated/0` 前缀与最后一段目录名。
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
        }

        // ── 右上：对勾（只在多选与文件夹选择时出现） ──
        if (showsConfirm) {
            val interaction = remember { MutableInteractionSource() }
            val tint by animateColorAsState(
                if (confirmEnabled) colors.primary else colors.onSurfaceVariantSummary.copy(alpha = .42f),
                Motion.stateChange(), label = "pickerCheckTint",
            )
            Box(
                Modifier.size(Dimens.topBarIconButtonSize)
                    .cuPressFeedback(interactionSource = interaction, enabled = confirmEnabled)
                    .clickable(interaction, indication = null, enabled = confirmEnabled, role = Role.Button, onClick = onConfirm)
                    .semantics { contentDescription = "确认选择" },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(Modifier.size(26.dp)) {
                    val mark = Path().apply {
                        moveTo(size.width * .14f, size.height * .52f)
                        lineTo(size.width * .40f, size.height * .77f)
                        lineTo(size.width * .86f, size.height * .23f)
                    }
                    drawPath(mark, tint, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
        }
    }
}

/**
 * 顶栏在"底栏上方"那一条分隔线（与主界面 `BrowserBottomBar` 的
 * `HorizontalDivider(color = colors.dividerLine)` 同一个色令牌）。
 *
 * 抽出来是因为选择器的顶栏是**自己拼的 Row**（不是 Miuix `TopAppBar` ——
 * 后者只支持单行标题 + 动作，塞不下"标题下灰色路径"），所以那条分隔线也得自己画。
 */
@Composable
fun PickerTopBarDivider(modifier: Modifier = Modifier) {
    top.yukonga.miuix.kmp.basic.HorizontalDivider(
        modifier = modifier,
        color = MiuixTheme.colorScheme.dividerLine,
    )
}

/**
 * 顶栏标题字号。
 *
 * 取 **17sp**：这是 Miuix `headline1` 的标准档（MIUI 的顶栏标题就是这一档）。
 * 选择器的标题是这一页的**名字**（"选择文件"），不是列表内容 —— 它应该比
 * 列表标题（`Dimens.listItemTitleFontSize` = 15sp）**大一号**，否则整页读起来没有层级。
 *
 * ## 为什么不用 `MiuixTheme.textStyles.headline1.fontSize`
 *
 * 本工程 1.0.0 起把列表字号从 `headline1 / body2` 收到 `Dimens` 令牌，就是为了
 * "一处可调"。顶栏标题也走同一套。**但令牌定义在本包内**，不写进 `ui/Dimens.kt`：
 * 那一轮有另一条任务在按审计统一令牌表，往里加"只被新增模块使用"的条目会让
 * 那次统一多出一次合并冲突（同 `PickerCheckboxGap` 的说明）。
 */
internal val PickerTitleFontSize = 17.sp

/**
 * 顶栏下面那行灰色路径的字号。
 *
 * 取 **12sp**：与列表摘要（`Dimens.listItemSummaryFontSize` = 12sp）**同档**。
 * 理由：它是一条"辅助说明"，与列表摘要的信息层级相同（都是正文之外的次要文字）。
 *
 * ⚠️ 颜色必须用 `onSurfaceVariantSummary`（Miuix 给"次要文字"的令牌），
 * **不能**用半透明白/黑 —— 那在纯黑主题下会变成一层灰雾（本工程踩过）。
 */
internal val PickerPathFontSize = 12.sp

/**
 * 顶栏那块"标题 + 地址"文本块的最小高度（dp）。
 *
 * ============================================================================
 * ## 这个值为什么存在（0.1.23 第 ⑪ 条）
 * ============================================================================
 *
 * 改版把路径从"`Column` 的第二个直接子项"收进"标题那个 `Column` 里"。**行数少了一行**，
 * 于是顶栏有**变矮**的风险 —— 而顶栏高度一变，列表内容会在转场之外**自己跳一下**
 * （用户没做任何操作，只是打开选择器）。
 *
 * 这里把这个风险变成一个**可断言的数**：
 *
 * ```
 * 标题行高   ≈ 17sp × 1.4 ≈ 23.8dp
 * 地址行高   ≈ 12sp × 1.4 ≈ 16.8dp
 * ─────────────────────────────────
 * 文本块高   ≈ 40.6dp   <  Dimens.topBarHeight (48dp)  ⇒  顶栏高度由 min 兜住
 * ```
 *
 * 也就是说：`heightIn(min = Dimens.topBarHeight)` 在**有地址**时仍然生效，
 * 顶栏总高与改前一致（改前 = 图标盒 40dp vs `topBarHeight` 48dp 取大 + 地址行；
 * 实际上改前是 48 + 16.8 = 64.8dp，改后是 **48dp**）。
 *
 * ⚠️ **改后确实比改前矮了约 17dp**，这是"不要新开一行"的直接结果，是**要求**不是回归：
 * 地址不再独占一行，那 17dp 就该还给列表。本文档把这个差值写下来，免得后来的人
 * 看到"顶栏变矮了"以为是 bug 又把它加回去。
 */
internal val PickerTopBarBlocksHeight = 41.dp
