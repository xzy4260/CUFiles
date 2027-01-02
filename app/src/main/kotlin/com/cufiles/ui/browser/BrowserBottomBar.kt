package com.cufiles.ui.browser

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.ui.graphics.graphicsLayer
import com.cufiles.ui.components.CuIcon
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cufiles.core.Slot
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.cuPressFeedback
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 底栏某枚按钮**现在能不能点** —— 纯函数，由渲染与测试**共用**（0.1.34 t60）。
 *
 * ## 为什么要有这个函数（而不是直接把 `!inert && …` 写在五个调用点）
 *
 * 本轮要守的是「面板打开时五枚按钮**全部**不可点，关掉后**全部**恢复」。
 * 如果把判据直接内联成五处布尔表达式：
 * - 五处**各自**是判据（漏改一枚 = 那一枚仍然可点，而测试不知道该看哪一处）；
 * - 测试只能读源码正则（脆弱），**断言的不是渲染用的那个东西** ——
 *   这正是 0.1.24 那条 P0（判据算了但没人用）的形态。
 *
 * 收成一个纯函数之后：**测试断言的就是渲染调用的那一个**，中间没有空档。
 * 对应地，五处调用点必须**全部**经过它（`BottomBarInertTest` 有源码级守门）。
 *
 * ## 两个独立原因用 `&&` 合并，不是覆盖
 *
 * | 原因 | 来源 | 面板关掉后 |
 * |---|---|---|
 * | `inert` | 长按/拖放面板正开着 | 立刻变回 `false`（`openFor` 变 null） |
 * | `functional` | 按钮**自己**能不能用（能不能回退 / 到根了 / 选择器里没有同步对象） | 不变 |
 *
 * ⚠️ 写成 `enabled = !inert` 会**覆盖**掉 `functional` ⇒ 面板一开，"已在远端根目录"
 * 也会变成"能点"；改成 `enabled = functional` 则 `inert` 完全失效（本轮缺陷不修）。
 * 两者必须**同时**为真才可点。
 *
 * @param inert 面板正开着（整条底栏暂不可交互）。
 * @param functional 该按钮自己的可用性判定。
 */
internal fun bottomBarActionEnabled(inert: Boolean, functional: Boolean): Boolean =
    !inert && functional

/**
 * 整条底栏是否应该 inert —— 纯函数（0.1.34 t60）。
 *
 * ## 为什么是"开着 **或** 刚关掉"两个条件，而不是只看"开着"
 *
 * 判据②和③**必须同时成立**，而它们看起来是矛盾的：
 * ```
 * ② 面板关闭后 ⇒ 点「新建」⇒ **正常打开**（不得永久禁用）
 * ③ 关面板 ⇒ **立刻**点 (540,2300)，间隔 0.15s / 0.45s 两档 ⇒ **无对话框**
 * ```
 * 若只看 `panelOpen`：关掉那一刻它立刻变 false ⇒ 底栏立刻可点 ⇒ ③ 在 0.15s
 * 那一档就红（**实测**：0.1.33 上 0.45s / 0.70s 两档确实弹出了新建对话框）。
 *
 * 若永久 inert：② 红，底栏死掉。
 *
 * ⇒ 真正能同时成立的口径只有一个：**inert 与"面板的退场时长"同长**。
 * 退场结束后立刻恢复（实测弹簧约 450ms 落定、保留到 600ms，与
 * `GlassMenu.BackdropReleaseDelayMillis` 同源）⇒ ①③ 覆盖退场窗口，② 覆盖退场之后。
 *
 * ## 为什么 `panelClosing` 必须是**状态**而不是这里的 `remember`
 *
 * 真值源在 `BrowserScreen`：它由 `fileMenu.openFor` 的**边沿**驱动（开→关时起一个
 * 600ms 的窗口），因此"永久禁用"在结构上不可能发生 —— 窗口一定会自己结束。
 * 若在这个 Composable 内部 `remember` 一个布尔，那个窗口就与 `openFor` 脱钩了。
 *
 * @param panelOpen 面板正开着（`fileMenu.openFor != null`）。
 * @param panelClosing 面板**刚关掉**、退场动画还没走完。
 */
internal fun bottomBarInert(panelOpen: Boolean, panelClosing: Boolean): Boolean =
    panelOpen || panelClosing

/** 0.1.83：多选模式底栏动作是否可点（同样同时受面板 inert 与自身可用性约束）。 */
internal fun selectionBarActionEnabled(inert: Boolean, functional: Boolean = true): Boolean =
    !inert && functional

/**
 * 底栏与文件卡片外侧对齐。普通模式和多选模式共用五个等距的 48dp 触控区域，
 * 切换时只变换图标，全部操作都作用于当前激活栏。
 */
@Composable
fun BrowserBottomBar(
    state: BrowserState,
    onNewEntry: (() -> Unit)?,
    modifier: Modifier = Modifier,
    newEntryFocus: FocusRequester? = null,
    /**
     * 同步双箭头是否可用。
     *
     * ## 为什么这个参数存在（1.7.3 / 0.1.21，文件选择器）
     *
     * 用户对**选择器**底栏的要求是：「底栏与主界面底栏一致，**区别是那个双箭头置灰
     * （不可点）**，其他都生效」。
     *
     * 选择器只有**一栏**（用户原话「单栏占全部空间，不要做成另一栏直接置空」），
     * 因此"把内容同步到另一栏"这件事在选择器里**没有语义上的对象**。
     * 但用户又要求底栏与主界面**一致** —— 所以按钮**要在、要置灰、不能消失**。
     *
     * ## 为什么默认值是 `true`
     *
     * 主界面是唯一的既有调用点，默认值保证它**逐字节不变**（连一次重组都不会多）。
     * 这是"新增可选参数"而不是"改语义"。
     */
    syncEnabled: Boolean = true,
    /**
     * 整条底栏**暂不可交互**（视觉保留、触摸不响应）。0.1.34 t60。
     *
     * ## 它修的是什么（真机实测的可用性缺陷）
     *
     * 用户关长按面板时习惯点"面板外的空白"，而底栏五枚按钮的 48dp 热区**就在那片
     * 空白里**。实测（0.1.33 / emulator-5554）：
     * ```
     * 底栏 clickable=true 的五个带（w=126px=48dp），y∈[2209,2335]：
     *   [75,..][201,..]  [276,..][402,..]  [477,2209][603,2335]  [678,..][804,..]  [879,..][1005,..]
     * (540,2300) 正落在「新建」热区中部
     * ```
     * ⇒ 面板**已经关掉之后**再点这个位置 = 一次**真实的**「新建」点击 ⇒ 弹新建对话框
     * ⇒ 用户要再按一次 BACK。这不是误触，是"面板关掉后面板外的空白仍在按钮上"。
     *
     * ## 为什么是"整条 inert"而不是只挡「新建」
     *
     * 另外四枚（回退/前进/同步/上级）**同样会执行动作** —— 关面板时点到底栏就跳目录或
     * 同步，比弹一个可取消的对话框更糟。同一片空白里不该有两种语义：
     * **要么整条都不响应，要么整条都响应。**
     *
     * ## 为什么不是"改遮罩范围去掉底栏"（那个方案被否掉了）
     *
     * 遮罩若不含底栏 ⇒ **第一次**点击就直接命中「新建」热区 ⇒ 从"关面板"变成"开对话框"，
     * 比修之前更糟（修之前第一次点击是被遮罩吃掉的、是安全的）。
     * ⇒ 那条判据会被"让错误的事不发生"的方式虚假满足，而不是"让正确的事发生"。
     *
     * ## 视觉上怎么表达"现在不能点"
     *
     * 不加新颜色：五枚按钮的 `enabled=false` 会走**既有的**禁用档
     * （`CuIconAction`：`onSurfaceVariantSummary` + 字重 300；`SyncButton`：
     * `disabledOnSecondaryVariant` + 方向高亮归零）。这两个令牌在工程里**已经是**
     * "不可用"的表达（与锁标记、已到根目录的上级按钮同一档），不再造第三档灰。
     *
     * ## 尺寸一个 dp 都不变
     *
     * `enabled` 只影响颜色/字重/触摸，**不进任何 `size` / `padding` / `Arrangement`**。
     * 五枚 48dp 盒子与 `SpaceEvenly` 的六个等宽间隙逐像素不变。
     *
     * ## 必须是**状态驱动**，不能是本地 `remember`
     *
     * 唯一调用点传的是 `fileMenu.openFor != null`。若在这里 `remember` 一个本地态，
     * "面板关掉后底栏仍然 inert"这类 bug 就抓不到 —— 而且它会**永久禁用**底栏。
     * 守门 `BottomBarInertTest` 断言的就是那个完整形态。
     */
    inert: Boolean = false,
    /**
     * 0.1.83：多选模式底栏右 2「手势说明」的弹窗入口。
     * 为 `null`（选择器 / @Preview 等没有该弹窗的调用点）时该按钮禁用。
     */
    onShowSelectionHelp: (() -> Unit)? = null,
    historyEnabled: Boolean = true,
    upEnabled: Boolean = true,
    onUp: () -> Unit = state::goUp,
) {
    val colors = MiuixTheme.colorScheme
    val active = state.activeSlot
    val activePane = state.pane(active)
    // 同步语义：内容从**激活栏**流向**另一栏**。激活左栏 → 目的地是右栏。
    // 这个判定与旧版完全一致（`highlightRight = active == Slot.LEFT`），没有写反。
    val highlightRight = active == Slot.LEFT

    // 方向高亮：高亮侧用**正文色** + 完全不透明，另一侧退到次级文字色 + 半透明。
    //
    // 用户第 ③ 条：激活色要"白"，但纯白在浅色主题的白底栏上根本看不见。用户的纠正
    // 就是"浅色时反过来显示黑色，而且不要纯白与纯黑"。`colors.onSurface` 正是这个
    // 语义的令牌：浅色 `#0F0F0F`（近黑）、深色 `#F2F2F2`（近白），两套都不是纯色，
    // 且**跟着主题自动翻转**，不需要这里再判深浅。
    //
    // 对比度（底栏底色 = `colors.surface`）：
    //   浅色 #0F0F0F on #FFFFFF ≈ 19.4:1；深色 #F2F2F2 on #1A1B1F ≈ 14.9:1
    // 两套都远超 WCAG（图形对象需 3:1），高亮侧与非高亮侧的差异也依然读得出来。
    //
    // 颜色与透明度同时过渡，因此切换激活槽时是「渐变过去」而不是切换瞬间硬跳。
    val highlightColor = colors.onSurface
    val dimColor = colors.onSurfaceVariantActions
    val leftColor by animateColorAsState(
        targetValue = if (highlightRight) dimColor else highlightColor,
        animationSpec = Motion.stateChange(),
        label = "syncLeftColor",
    )
    val rightColor by animateColorAsState(
        targetValue = if (highlightRight) highlightColor else dimColor,
        animationSpec = Motion.stateChange(),
        label = "syncRightColor",
    )
    val leftAlpha by animateFloatAsState(
        targetValue = if (highlightRight) 0.45f else 1f,
        animationSpec = Motion.stateChange(),
        label = "syncLeftAlpha",
    )
    val rightAlpha by animateFloatAsState(
        targetValue = if (highlightRight) 1f else 0.45f,
        animationSpec = Motion.stateChange(),
        label = "syncRightAlpha",
    )
    // 高亮侧再往**它自己的方向**"探"一点：把"内容往这边推"的方向感做进位移里。
    val leftShift by animateFloatAsState(
        targetValue = if (highlightRight) 0f else -SyncArrowProbe,
        animationSpec = Motion.panelToggle(),
        label = "syncLeftShift",
    )
    val rightShift by animateFloatAsState(
        targetValue = if (highlightRight) SyncArrowProbe else 0f,
        animationSpec = Motion.panelToggle(),
        label = "syncRightShift",
    )
    // 激活栏才决定当前模式。改变选择数量不会重播，切换栏和滑回撤销可直接反向。
    val selecting = activePane.hasSelection
    val progress = animateFloatAsState(
        targetValue = if (selecting) 1f else 0f,
        animationSpec = tween(durationMillis = 280),
        label = "bottomBarSelection",
    )
    val normal = listOf(
        BarAction(CuSymbols.back, "回退", state::back,
            enabled = bottomBarActionEnabled(inert, historyEnabled && state.canBack(active))),
        BarAction(CuSymbols.forward, "前进", state::forward,
            enabled = bottomBarActionEnabled(inert, historyEnabled && state.canForward(active))),
        BarAction(CuSymbols.newFile, "新建", onNewEntry ?: {},
            enabled = bottomBarActionEnabled(inert, functional = onNewEntry != null && !state.isInsideArchive(active))),
        BarAction(null, if (highlightRight) "同步到右栏" else "同步到左栏", state::sync,
            enabled = bottomBarActionEnabled(inert, syncEnabled)),
        BarAction(CuSymbols.up, when {
            inert -> "上级目录（面板打开中，暂不可用）"
            !upEnabled -> "已在顶层"
            state.canGoUp(active) -> "上级目录"
            else -> "已在远端根目录"
        }, onUp, enabled = bottomBarActionEnabled(inert, upEnabled && state.canGoUp(active))),
    )
    val multiple = listOf(
        BarAction(CuSymbols.selectAll, "全选", state::selectAllOnActive,
            enabled = selectionBarActionEnabled(inert, activePane.entries.isNotEmpty())),
        BarAction(CuSymbols.replace, "反选", state::invertSelectionOnActive,
            enabled = selectionBarActionEnabled(inert, activePane.entries.isNotEmpty())),
        BarAction(CuSymbols.cancel, "退出多选", state::exitSelectionOnActive,
            enabled = selectionBarActionEnabled(inert)),
        BarAction(CuSymbols.filter, "选中同后缀（含文件夹）", state::selectSameSuffixOnActive,
            enabled = selectionBarActionEnabled(inert)),
        BarAction(CuSymbols.info, "手势说明", { onShowSelectionHelp?.invoke() },
            enabled = selectionBarActionEnabled(inert, onShowSelectionHelp != null)),
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            // 铺满安全区，避免列表从圆角外透出。仅操作行绘制平滑圆角。
            .background(if (onNewEntry == null && !syncEnabled) colors.surfaceContainer else colors.background)
            .navigationBarsPadding()
            .padding(horizontal = Dimens.paneCardInset),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(Dimens.bottomBarHeight)
                .shadow(Dimens.bottomBarElevation, RoundedCornerShape(Dimens.bottomBarCornerRadius), clip = false)
                .squircleSurface(colors.surfaceContainer, Dimens.bottomBarCornerRadius),
            verticalAlignment = Alignment.CenterVertically,
            // 五枚按钮是同一个 Row 的平级子项：SpaceEvenly 让六个间隙（含两端）等宽。
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            normal.forEachIndexed { index, normalAction ->
                val selectionAction = multiple[index]
                val activeAction = if (selecting) selectionAction else normalAction
                val trigger = if (index == 2 && !selecting && newEntryFocus != null) Modifier.focusRequester(newEntryFocus) else Modifier
                BarActionButton(activeAction, trigger) {
                    val normalTint = when {
                        normalAction.enabled -> colors.onSurface
                        onNewEntry == null -> colors.disabledOnSecondaryVariant
                        else -> colors.onSurfaceVariantSummary
                    }
                    val selectedTint = if (selectionAction.enabled) colors.onSurface else colors.onSurfaceVariantSummary
                    if (index == 2) {
                        // 加号的两笔连续旋转成叉号，保持同一个中心点和触控区域。
                        CuIcon(
                            symbol = CuSymbols.newFile,
                            contentDescription = null,
                            tint = if (selecting) selectedTint else normalTint,
                            size = Dimens.bottomBarIconSize,
                            modifier = Modifier.graphicsLayer {
                                val p = progress.value
                                rotationZ = 45f * p
                                scaleX = 1f - 0.12f * (4f * p * (1f - p))
                                scaleY = scaleX
                            },
                        )
                    } else {
                        // 只变换图形。点击和无障碍始终只指向当前模式的一个动作。
                        Box(Modifier.barIconTransition(progress, index, incoming = false)) {
                            if (normalAction.symbol == null) {
                                SyncArrows(
                                    leftAlpha, rightAlpha, leftColor, rightColor, leftShift, rightShift,
                                    normalAction.enabled,
                                )
                            } else {
                                CuIcon(normalAction.symbol, null, tint = normalTint, size = Dimens.bottomBarIconSize)
                            }
                        }
                        CuIcon(
                            symbol = requireNotNull(selectionAction.symbol),
                            contentDescription = null,
                            tint = selectedTint,
                            size = Dimens.bottomBarIconSize,
                            modifier = Modifier.barIconTransition(progress, index, incoming = true),
                        )
                    }
                }
            }
        }
    }
}

/** 高亮侧箭头沿自己方向的"探出"量（dp）：把方向感做进位移里。 */
private const val SyncArrowProbe = 1.5f

/** 每个位置只保留一个点击目标。同步按钮用自绘双箭头，其他按钮用 Miuix 符号。 */
private data class BarAction(
    val symbol: VariableSymbol?,
    val description: String,
    val onClick: () -> Unit,
    val enabled: Boolean,
)

/** 内侧两枚先收拢，外侧两枚稍后跟随。每帧只改变图层，不重排底栏。 */
private fun Modifier.barIconTransition(progress: State<Float>, index: Int, incoming: Boolean): Modifier =
    graphicsLayer {
        val outer = index == 0 || index == 4
        val t = ((progress.value - if (outer) 0.12f else 0f) / 0.88f).coerceIn(0f, 1f)
        val visible = if (incoming) t else 1f - t
        val fold = 1f - visible
        alpha = (visible * 1.4f - 0.2f).coerceIn(0f, 1f)
        scaleX = 1f - 0.72f * fold
        scaleY = 1f - 0.38f * fold
        val sign = if (index < 2) 1f else -1f
        rotationZ = sign * fold * if (incoming) -32f else 32f
        translationX = sign * size.width * 0.20f * fold
    }

@Composable
private fun BarActionButton(action: BarAction, modifier: Modifier, icon: @Composable () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val enabled = action.enabled
    Box(
        modifier = modifier
            .size(Dimens.bottomBarButtonSize)
            .pressable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                delay = 0L,
            )
            .cuPressFeedback(interactionSource = interactionSource, enabled = enabled)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = action.onClick,
            )
            .semantics { contentDescription = action.description },
        contentAlignment = Alignment.Center,
    ) { icon() }
}

/** 上方箭头向右、下方箭头向左，沿用同步方向的颜色、位移与粗细动画。 */
@Composable
private fun SyncArrows(
    leftAlpha: Float,
    rightAlpha: Float,
    leftColor: Color,
    rightColor: Color,
    leftShift: Float,
    rightShift: Float,
    enabled: Boolean,
) {
    val disabledTint = MiuixTheme.colorScheme.disabledOnSecondaryVariant
    val arrow = remember { Path() }
    Canvas(Modifier.size(Dimens.bottomBarSyncArrowsWidth)) {
        drawArrow(arrow, false, if (enabled) leftColor else disabledTint,
            if (enabled) leftAlpha else 1f, if (enabled) leftShift else 0f)
        drawArrow(arrow, true, if (enabled) rightColor else disabledTint,
            if (enabled) rightAlpha else 1f, if (enabled) rightShift else 0f)
    }
}

/** 两箭头共用 24 × 24 坐标系。箭杆和箭头一起描边，半透明时交点不会加深。 */
private fun DrawScope.drawArrow(
    path: Path,
    pointingRight: Boolean,
    color: Color,
    opacity: Float,
    shiftDp: Float,
) {
    val unit = size.width / 24f
    val direction = if (pointingRight) 1f else -1f
    val y = center.y - direction * 4f * unit
    val tip = center.x + direction * 8.5f * unit + shiftDp * density
    val wing = tip - direction * 4f * unit
    path.reset()
    path.moveTo(tip - direction * 16f * unit, y)
    path.lineTo(tip, y)
    path.moveTo(wing, y - 4f * unit)
    path.lineTo(tip, y)
    path.lineTo(wing, y + 4f * unit)
    drawPath(
        path = path,
        color = color,
        alpha = opacity.coerceIn(0f, 1f),
        style = Stroke(width = (1.55f + 0.4f * opacity) * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
    )
}
