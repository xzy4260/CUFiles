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
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cufiles.core.Slot
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.cuPressFeedback
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 浏览器底栏。
 *
 * 五个动作**全部只作用于激活槽**，并且在底栏宽度内**等距分布**：
 * ```
 * [回退]  [前进]  [＋新建]  [同步]  [上级]
 * ```
 *
 * **为什么改成等距**：早先的实现用 `SpaceBetween` + 左右各一个 `Row` 分组，结果是
 * 「回退 / 前进」挤成一簇、「同步 / 上级」挤成一簇，只有＋号前后空出一大片 —— 五枚
 * 按钮读起来是「2 + 1 + 2」三段，而不是一条连贯的操作条。现在五枚按钮**直接是同一个
 * Row 的五个子项**，由 `Arrangement.SpaceEvenly` 在它们之间（**含两端**）插入等宽间隙，
 * 因此屏幕上量出来的六个间隙完全一致。
 *
 * 每枚按钮的**触控**边长统一为 [Dimens.bottomBarButtonSize]（**48dp**），
 * 里面画的图标是 [Dimens.bottomBarIconSize]（**22dp**）。1.1.0 用户第 ③ 条
 * 「底栏高度降低一点点，内部按钮也对应缩小一点点」落地的就是这两条：
 *
 * - **高度**：[Dimens.bottomBarHeight] 56dp → 50dp；
 * - **视觉尺寸**：图标 24dp → 22dp、同步双箭头 26dp → 24dp（等比，造型不变）；
 * - **热区**：44dp → 48dp（这是**变大**的方向，故意的 —— 44dp 本来就在
 *   WCAG 2.5.5 的 48dp 线下，而"按钮缩小"指的是图标，不是可点范围）。
 *
 * ## 五键等距没有被破坏（实测）
 *
 * 五枚盒子是同一个 Row 的平级子项 + `SpaceEvenly`，间隙
 * `(W − 5 × box) / 6`，在 1080px 宽上：
 * ```
 * 改前 盒 44dp = 115.5px → 间隙 (1080 − 577.5)/6 = 83.75px，中心距 199.25px
 * 改后 盒 48dp = 126.0px → 间隙 (1080 − 630.0)/6 = 75.00px，中心距 201.00px
 * ```
 * 六个间隙依旧**完全相等**（`SpaceEvenly` 保证），中心距只差 1.75px（0.9%），
 * 肉眼读不出"间距变了"。实测 `uiautomator dump` 的五个 `content-desc` 盒子见
 * docs/T3-UI-FINE-TUNE.md §3。
 *
 * 视觉上「＋」用主色实心圆突出，但它**不参与任何特殊布局**——突出来自填充色，而不是
 * 额外的外边距，所以不会破坏等距。
 */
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
 * @param state 浏览器状态。
 * @param onNewEntry 点「＋」：打开新建弹窗。
 */
@Composable
fun BrowserBottomBar(
    state: BrowserState,
    onNewEntry: (() -> Unit)?,
    modifier: Modifier = Modifier,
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
    // 字重也跟着走：高亮侧更实、另一侧更轻，是非颜色维度上的第二重提示，
    // 让人在灰度/低对比配色下也能一眼看出「往哪边同步」。
    val leftWeight by animateFloatAsState(
        targetValue = if (highlightRight) SyncArrowDimWeight else SyncArrowLitWeight,
        animationSpec = Motion.stateChange(),
        label = "syncLeftWeight",
    )
    val rightWeight by animateFloatAsState(
        targetValue = if (highlightRight) SyncArrowLitWeight else SyncArrowDimWeight,
        animationSpec = Motion.stateChange(),
        label = "syncRightWeight",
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
            // **底栏容器背景必须保留**（用户第 ③ 条）：列表滚到底时内容会从底栏后面
            // 经过，没有这层不透明底色就会"透出来"。
            //
            // 0.7.0 撤销全站 glass 后，这里从
            // `background(glassBarContainerColor(colors.surface)) + glassBarSurface(...)`
            // 简化成直接的 `colors.surface`：
            // - `glassBarContainerColor` 在无 glass 环境时**恒等于** 传入的 fallback，
            //   而 `LocalGlassEnvironment` 全工程没有任何地方 provides 非默认值，
            //   所以那层调用只是恒等转发；
            // - `glassBarSurface` 已退化为 `= this` 空操作（且带 `@Deprecated(WARNING)`，
            //   留着会产生编译警告）。
            // 直接写容器色，语义相同、不再有死代码与警告。
            .background(colors.surface),
    ) {
        HorizontalDivider(color = colors.dividerLine)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Scaffold 挂了 bottomBar 后不再注入底部安全区，必须自己补。
                .navigationBarsPadding()
                .height(Dimens.bottomBarHeight),
            verticalAlignment = Alignment.CenterVertically,
            // 五枚按钮是同一个 Row 的平级子项：SpaceEvenly 让六个间隙（含两端）等宽。
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            normal.forEachIndexed { index, normalAction ->
                val selectionAction = multiple[index]
                val activeAction = if (selecting) selectionAction else normalAction
                BarActionButton(activeAction) {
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
                                    leftWeight, rightWeight, normalAction.enabled,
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

/**
 * 双箭头画布的宽度。
 *
 * **几何数值全部来自对 `111.jpg`（315×315）的逐像素测量**，不是估的：
 * - 上方箭头（`→`，暗）：bbox x 152..184（宽 33）、y 135..157（高 23）
 *   - 三角头竖边在 x=173，顶点在 x=184 → 头宽 12；箭杆 x 152..172 → 长 21
 *   - 箭杆纵向只占 y 144..149（6px 厚），上下各留 9px 给三角头的斜边
 * - 下方箭头（`←`，亮）：bbox x 131..162（宽 32）、y 153..176（高 24）
 *   - 三角头竖边在 x=142，顶点在 x=131 → 头宽 12；箭杆 x 143..162 → 长 20
 * - 两枚盒子的**相对位移**：dx = 131−152 = −21px、dy = 153−135 = +18px
 * - 合并后整体 bbox：x 131..184（宽 54）、y 135..176（高 42）
 *
 * 两枚箭头本该完全同形（镜像），测出来 33 与 32、21 与 20 的 1px 差是 JPEG 压缩与
 * 阈值分割的噪声，因此**统一取 33 / 21**，让两枚在像素上严格互为镜像。
 *
 * 于是「设计单位」就直接取参考图的像素：整体 54×42，单枚 33×23。绘制时用
 * `size.width / 54` 求单位长度，任何尺寸下比例都与参考图逐像素一致。
 *
 * **26dp → 24dp（1.1.0，用户第 ③ 条「内部按钮也对应缩小一点点」）**：
 * 只改画布宽度、**不改任何设计单位**（`DesignWidth = 54` / `ArrowWidth = 33` /
 * `LeftArrowOriginY = 18` 等全部原样），所以两枚箭头的**造型与错位比例逐像素不变** ——
 * 缩小的只是整体缩放系数 `unit = size.width / 54`（由 0.481dp/单位 变成
 * 0.444dp/单位，−7.7%），与旁边 22dp 的图标同一档。
 *
 * 落位：24dp 画布落在 48dp 的方形热区（[Dimens.bottomBarButtonSize]）内，
 * 左右各余 12dp、上下各余约 13.3dp，留白仍足够容纳高亮侧那 1.5dp 的"探出"位移。
 */
private val SyncArrowsWidth = Dimens.bottomBarSyncArrowsWidth

/**
 * 双箭头画布的高度。
 *
 * 严格跟随参考图 54:42 的宽高比 —— 写死成 20dp 会把两枚箭头压扁
 * （54/42 = 1.2857，而 26/20 = 1.3）。
 */
private val SyncArrowsHeight = SyncArrowsWidth * (DesignHeight / DesignWidth)

/** 参考图整体 bbox 在设计单位下的宽度（像素数）。 */
private const val DesignWidth = 54f

/** 参考图整体 bbox 在设计单位下的高度（像素数）。 */
private const val DesignHeight = 42f

/** 单枚箭头盒子的宽（设计单位）：33 = 箭杆 21 + 三角头 12。 */
private const val ArrowWidth = 33f

/** 单枚箭头盒子的高（设计单位）。 */
private const val ArrowHeight = 23f

/** 箭杆长度（设计单位）：从盒子左缘到三角头竖边。 */
private const val ArrowShaftLength = 21f

/** 箭杆半厚（设计单位）：实测箭杆 6px 厚。 */
private const val ArrowShaftHalf = 3f

/** 指右箭头（`→`）的盒子在整体画布中的左上角偏移，来自上面的相对位移测量。 */
private const val RightArrowOriginX = 21f
private const val RightArrowOriginY = 0f

/** 指左箭头（`←`）的盒子在整体画布中的左上角偏移，来自上面的相对位移测量。 */
private const val LeftArrowOriginX = 0f
private const val LeftArrowOriginY = 18f

/** 高亮侧箭头的可变字重：更实一点。 */
private const val SyncArrowLitWeight = 620f

/** 非高亮侧箭头的可变字重：更轻一点。 */
private const val SyncArrowDimWeight = 340f

/**
 * 字重最轻 / 最重时，箭杆厚度的倍率。
 *
 * 只取 ±10%：既能在灰度（关掉颜色对比）下看出哪一侧被点亮，又不会偏离参考图
 * 「两枚一样粗」的观感。参考图两枚都是 6px，±10% 是 ±0.6px，肉眼只读得出"更实一点"。
 */
private const val SyncArrowWeightThin = 0.9f
private const val SyncArrowWeightThick = 1.1f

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
private fun BarActionButton(action: BarAction, icon: @Composable () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    val enabled = action.enabled
    Box(
        modifier = Modifier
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
    leftWeight: Float,
    rightWeight: Float,
    enabled: Boolean,
) {
    val disabledTint = MiuixTheme.colorScheme.disabledOnSecondaryVariant
    Canvas(
        modifier = Modifier.size(
            width = SyncArrowsWidth,
            height = SyncArrowsHeight,
        ),
    ) {
        // 设计单位 → 像素：宽度方向的缩放即可代表全部（画布宽高比与参考图一致）。
        val unit = size.width / DesignWidth
        // 先画下方那枚（指左），后画上方那枚（指右）：两枚在视觉上不重叠，
        // 但固定绘制顺序可以避免任何抗锯齿叠色的意外。
        // 禁用时两枚箭头**都**换成禁用色、且清掉方向高亮的差异
        // （禁用态下"内容往哪边流"这件事不存在，留着半亮半暗会像"还是能点"）。
        // 位移也归零：禁用时箭头不该还在"往自己方向探"。
        drawArrow(
            originX = LeftArrowOriginX,
            originY = LeftArrowOriginY,
            unit = unit,
            pointingRight = false,
            color = if (enabled) leftColor else disabledTint,
            opacity = if (enabled) leftAlpha else 1f,
            shiftDp = if (enabled) leftShift else 0f,
            weight = if (enabled) leftWeight else SyncArrowDimWeight,
        )
        drawArrow(
            originX = RightArrowOriginX,
            originY = RightArrowOriginY,
            unit = unit,
            pointingRight = true,
            color = if (enabled) rightColor else disabledTint,
            opacity = if (enabled) rightAlpha else 1f,
            shiftDp = if (enabled) rightShift else 0f,
            weight = if (enabled) rightWeight else SyncArrowDimWeight,
        )
    }
}

/**
 * 画一枚「箭杆 + 三角头」的左右箭头。
 *
 * 形状按 `111.jpg` 实测：单枚 33×23（设计单位），箭杆占左侧 21、厚 6，
 * 三角头占右侧 12 且纵向撑满 23。指左那枚是严格的水平镜像。
 *
 * @param originX 箭头盒子在画布中的左上角 X（设计单位）。
 * @param originY 箭头盒子在画布中的左上角 Y（设计单位）。
 * @param unit 一个设计单位对应的像素数。
 * @param pointingRight `true` 画指向右的（`→`），`false` 画指向左的（`←`）。
 * @param color 着色，来自 `MiuixTheme.colorScheme`。
 * @param opacity 0f–1f 的图层不透明度（高亮侧 1f、另一侧 0.45f）。
 * @param shiftDp 沿箭头方向的位移（dp），高亮侧朝自己的方向"探出"一点；
 *   调用方对左箭头传负值、右箭头传正值，因此这里统一按"屏幕 X 方向"相加即可。
 * @param weight 可变字重（150–700），映射成箭杆粗细，作为颜色之外的第二重提示。
 */
private fun DrawScope.drawArrow(
    originX: Float,
    originY: Float,
    unit: Float,
    pointingRight: Boolean,
    color: Color,
    opacity: Float,
    shiftDp: Float,
    weight: Float,
) {
    val resolved = color.copy(alpha = color.alpha * opacity.coerceIn(0f, 1f))
    // 箭头朝哪边，就往哪边探 1.5dp —— 与上一版 `translationX = shift * density` 等价。
    val travel = shiftDp * density
    // 字重映射到箭杆厚度：340 → 0.9×，620 → 1.1×，中点 480 → 1×。
    val weightFraction = ((weight - SyncArrowDimWeight) / (SyncArrowLitWeight - SyncArrowDimWeight))
        .coerceIn(0f, 1f)
    val halfThickness = ArrowShaftHalf * unit *
        (SyncArrowWeightThin + (SyncArrowWeightThick - SyncArrowWeightThin) * weightFraction)

    val boxLeft = originX * unit + travel
    val boxTop = originY * unit
    val boxWidth = ArrowWidth * unit
    val boxHeight = ArrowHeight * unit
    val centerY = boxTop + boxHeight / 2f

    if (pointingRight) {
        // 箭杆：从盒子左缘到三角形底边。
        drawRect(
            color = resolved,
            topLeft = Offset(boxLeft, centerY - halfThickness),
            size = Size(ArrowShaftLength * unit, halfThickness * 2f),
        )
        // 三角头：底边贴箭杆末端，顶点落在盒子右缘中线。
        drawPath(
            path = Path().apply {
                moveTo(boxLeft + ArrowShaftLength * unit, boxTop)
                lineTo(boxLeft + boxWidth, centerY)
                lineTo(boxLeft + ArrowShaftLength * unit, boxTop + boxHeight)
                close()
            },
            color = resolved,
        )
    } else {
        // 指左是水平镜像：箭杆贴盒子右缘，三角头顶点落在盒子左缘中线。
        drawRect(
            color = resolved,
            topLeft = Offset(boxLeft + boxWidth - ArrowShaftLength * unit, centerY - halfThickness),
            size = Size(ArrowShaftLength * unit, halfThickness * 2f),
        )
        drawPath(
            path = Path().apply {
                moveTo(boxLeft + boxWidth - ArrowShaftLength * unit, boxTop)
                lineTo(boxLeft, centerY)
                lineTo(boxLeft + boxWidth - ArrowShaftLength * unit, boxTop + boxHeight)
                close()
            },
            color = resolved,
        )
    }
}
