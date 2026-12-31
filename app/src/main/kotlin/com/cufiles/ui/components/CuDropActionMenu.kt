package com.cufiles.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import com.cufiles.theme.CuContextMenuMetrics
import com.cufiles.ui.glass.CuGlassExitGhost
import com.cufiles.ui.glass.GlassExitGhostMenuContent
import com.cufiles.ui.glass.CuGlassMenuRegistrar
import com.cufiles.ui.glass.CuGlassMenuTriggerState
import com.cufiles.ui.glass.CuGlassMorphPanel
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.LocalCuGlassMenus
import com.cufiles.ui.glass.cuGlassPopupAnchorProxy
import com.cufiles.ui.glass.rememberCuGlassMenuTriggerState
import com.cufiles.ui.glass.GlassPreferences
import com.cufiles.ui.glass.GlassSupport
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 0.1.82：松手面板的分组构造（纯函数，独立于 Compose 才能被 JVM 单测直接钉住）。
 *
 * - [copyOnly] = false（普通条目）：文件夹命中时 4 项（文件夹组 复制/移动 + 当前目录组 复制/移动）；
 * - [copyOnly] = true（压缩包内只读条目）：文件夹命中时 2 项（复制到文件夹 + 复制到目标栏当前目录），
 *   且文件夹组仍排在当前目录组之前（保留 0.1.31 t52 的上下顺序）。
 */
internal fun buildDropActionGroups(
    targetLabel: String,
    folderLabel: String?,
    copyOnly: Boolean,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onCopyIntoFolder: () -> Unit,
    onMoveIntoFolder: () -> Unit,
): List<CuContextMenuGroup> {
    val currentDirCopy = CuContextMenuItem(
        title = "复制到$targetLabel",
        symbol = CuSymbols.copy,
        onClick = onCopy,
    )
    val currentDirItems = if (copyOnly) {
        listOf(currentDirCopy)
    } else {
        listOf(
            currentDirCopy,
            CuContextMenuItem(
                title = "移动到$targetLabel",
                symbol = CuSymbols.moveFile,
                onClick = onMove,
            ),
        )
    }
    val groups = if (folderLabel != null) {
        val folderCopy = CuContextMenuItem(
            title = "复制到「$folderLabel」",
            symbol = CuSymbols.copy,
            onClick = onCopyIntoFolder,
        )
        val folderItems = if (copyOnly) {
            listOf(folderCopy)
        } else {
            listOf(
                folderCopy,
                CuContextMenuItem(
                    title = "移动到「$folderLabel」",
                    symbol = CuSymbols.moveFile,
                    onClick = onMoveIntoFolder,
                ),
            )
        }
        listOf(
            CuContextMenuGroup(items = folderItems),
            CuContextMenuGroup(items = currentDirItems),
        )
    } else {
        listOf(CuContextMenuGroup(items = currentDirItems))
    }
    return groups
}

/**
 * 松手面板（0.1.26 t15）—— 在**实际松手位置**弹出「复制到X / 移动到X」。
 *
 * ## 用户原话
 *
 * > 「在【**实际松手位置**】弹出与**现有右上角悬窗风格、动效一致**的面板，
 * > 提供"复制到左/右栏""移动到左/右栏"」
 *
 * ## ⚠️ 为什么只有**两项**（不是四项）
 *
 * 拖放的语义决定**目标唯一**：源栏固定，目标栏**只可能是另一栏**。
 *
 * 用户原文「复制到左/右栏」是**描述能力**（左→右、右→左都支持），
 * **不是"一次弹四项"** —— 而如果弹四项，用户会看到两个"复制到左栏"与
 * "复制到右栏"，其中一个**必然是他刚拖出来的那一栏**（源栏），
 * **对源栏做"复制到"是荒谬的**。
 *
 * ## 复用面（**四件，全部已在 t4 验证过**）
 *
 * | 复用 | 组件 |
 * |---|---|
 * | 容器与动效 | [CuGlassMorphPanel]（→ 库 `GlassTransformPopup`）—— 「风格一致」的主体 |
 * | root 层登记 | [CuGlassMenuRegistrar] + `CuGlassMenuLayer`（window 坐标只解释一次） |
 * | 锚点 | [rememberCuGlassMenuTriggerState] + [cuGlassPopupAnchorProxy] |
 * | 避让 | [cuContextMenuOffset]（**同一个纯函数**，已被 12 条单测钉住） |
 *
 * ## 不复用（一件，附理由）
 *
 * **❌ `CuGlassMenuTrigger`** —— 它为**固定按钮**设计（`ButtonSize` + 按压态 +
 * `onExpandedChange`），而**松手位置没有按钮**。
 * 这与 t4 的 `CuFileContextMenu` 是**同一条结论**。
 *
 * ## 退化路径（`minSdk = 24`，玻璃需 API 33+）
 *
 * 与 t4 同构：四态判据（[cuContextMenuGlassEnv]）+ [CuContextMenuFallbackPanel]。
 * **⇒ 任何设备上松手都有面板**（t4 已封堵的 P0 形态）。
 *
 * @param show 是否展开。
 *
 * ## ⚠️ 退出动画：调用方必须在退场期间**继续组合**本组件
 *
 * 用户原话：「**退出也必须有完整动画**。如果一设 `visible=false` 就从组合树移除，
 * 退出动画永远不会播放。」
 *
 * **正确用法**（`nav` 的 `Overlay.Closing` 就是这个形态）：
 *
 * ```kotlin
 * // ✅ 退场期间仍组合，只是 show=false ⇒ 库播放退场动画
 * if (overlay is Overlay.DropChoice || overlay is Overlay.Closing) {
 *     CuDropActionMenu(
 *         show = overlay is Overlay.DropChoice,   // Closing 时 false
 *         anchorBoundsInWindow = lastAnchor,       // ⚠️ 必须保留**退场前的**锚点
 *         ...
 *     )
 * }
 *
 * // ❌ 退场即移除 ⇒ 登记项被 onDispose 摘掉 ⇒ 退出动画不播
 * if (overlay is Overlay.DropChoice) { CuDropActionMenu(show = true, ...) }
 * ```
 *
 * **⚠️ 退场期间 `anchorBoundsInWindow` 必须保持退场前的值** ——
 * 若在 `Closing` 时传 `Rect.Zero`，面板会从屏幕原点开始收，观感是"闪一下"。
 *
 * **⚠️ 退场时长**：`GlassMotion.transformBounds(false)` = `folmeSpring(0.8, 0.28)`，
 * 视觉约 450ms 落定。**`nav` 置 `None` 的时机应 ≥ 600ms**
 * （与 `GlassMenu.BackdropReleaseDelayMillis = 600` 同源）。
 * @param anchorBoundsInWindow **实际松手位置**的 `boundsInWindow()`。
 *   ⚠️ **形参名带 `InWindow`**：与 [cuContextMenuOffset] 的 `anchor` 同为 window 坐标，
 *   **不给踩错坐标系的机会**。
 * @param targetLabel 目标栏叫什么（「左栏」/「右栏」/「上栏」）—— **由调用方按实际布局给**，
 *   因为双栏竖屏时"左栏"其实是"上栏"。**动词由本组件拼**（「复制到$targetLabel」），
 *   调用方**不会拼错组合**。
 * @param onCopy 复制到目标栏（当前目录）。
 * @param onMove 移动到目标栏（当前目录）。
 * @param folderLabel **0.1.31 t52**：松手点落在某文件夹行上时的文件夹名（「folder1」）；
 *   `null` = 空白区 / 文件行 ⇒ 只渲染 2 项（不退化）。
 *   非 null 时**上面多一组**「复制/移动到「folder1」」，两组之间由
 *   `CuContextMenuContent` 自动画现有那条分隔线（不硬编码颜色）。
 * @param onCopyIntoFolder 复制到**该文件夹本身**。仅 `folderLabel != null` 时会被调用。
 * @param onMoveIntoFolder 移动到**该文件夹本身**。同上。
 * @param onDismiss 请求关闭。
 */
@Composable
fun CuDropActionMenu(
    show: Boolean,
    anchorBoundsInWindow: Rect,
    targetLabel: String,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    // ⚠️ 这两个回调**没有默认值** —— 刻意如此。
    //
    // 若给 `= onCopy` / `= onMove` 作默认值，调用点忘了接线时编译通过、运行不报错，
    // 但用户点「复制到「folder1」」会**悄悄跑到当前目录**上 —— 正是
    // `DefaultCallbackGuardTest` 防的那类"静默行为替换"。
    // ⇒ 让编译器强制每个调用点表态（本工程只有一个调用点：`BrowserScreen`）。
    onCopyIntoFolder: () -> Unit,
    onMoveIntoFolder: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    folderLabel: String? = null,
    /**
     * 0.1.82：只显示复制项（压缩包内条目拖到文件夹上时的两级面板）：
     * 「复制到「folder」」+「复制到<目标栏>当前目录」，不出现任何移动项。
     */
    copyOnly: Boolean = false,
) {
    val menus = LocalCuGlassMenus.current
    val host = LocalCuGlassMenuBackdropHost.current
    val state: CuGlassMenuTriggerState = rememberCuGlassMenuTriggerState()

    // ── 0.1.37 t3：给幽灵层量"最宽标题"（打算在组合期一次性算好）──────────
    val textMeasurer = rememberTextMeasurer()
    val densityForGhost = LocalDensity.current

    // 两组动作：**动词由我拼**，调用方只给名词。
    //
    // 0.1.31 t52：落到文件夹行上时，**上面多一组**「复制/移动到「folder1」」，
    // 下面仍是「复制/移动到当前目录」。用户原话：「先显示移动/复制到文件夹名里，
    // 下面再显示移动/复制到此窗口」。⇒ 文件夹组在上、当前目录组在下。
    //
    // 0.1.82：压缩包内条目（只读）拖到文件夹上 ⇒ `copyOnly = true`，两组都只保留
    // 「复制到…」一项（没有移动项），供用户选择复制进该文件夹还是复制到目标栏当前目录。
    val groups = remember(targetLabel, folderLabel, copyOnly, onCopy, onMove, onCopyIntoFolder, onMoveIntoFolder) {
        buildDropActionGroups(
            targetLabel = targetLabel,
            folderLabel = folderLabel,
            copyOnly = copyOnly,
            onCopy = onCopy,
            onMove = onMove,
            onCopyIntoFolder = onCopyIntoFolder,
            onMoveIntoFolder = onMoveIntoFolder,
        )
    }

    // ── 0.1.37 t3：给幽灵层量"最宽标题"的像素宽 ─────────────────────────────
    //
    // 幽灵层用它复刻库的定宽规则算**起点尺寸**（见 `cuGlassExitGhostPanelSizeFor`）。
    // 不传 ⇒ 退回 `PanelMinWidth`(132dp) 那个**下限** ⇒ 与真面板（内容自然宽）差 6.5px（实测）
    // ⇒ 库是 `horizontalAlignment = End`（右缘对齐）⇒ 差额全落在左缘
    // ⇒ 交班时左边一条突然消失 ⇒ 用户看到「闪一下」。
    //
    // ⚠️ 在**组合期**算一次（`remember` 按 `groups` 去重 + `TextMeasurer` 自带缓存）：
    //    这类"布局参数"本来就该在组合期定，不需要每帧重测。
    val widestTitlePx = remember(groups, textMeasurer, densityForGhost) {
        groups.asSequence()
            .flatMap { it.items.asSequence() }
            .maxOfOrNull { item ->
                textMeasurer.measure(
                    text = item.title,
                    style = TextStyle(
                        fontSize = CuContextMenuMetrics.ItemFontSize,
                        fontWeight = FontWeight.Medium,
                    ),
                    maxLines = 1,
                    softWrap = false,
                ).size.width.toFloat()
            } ?: 0f
    }

    // 形变起点：松手位置是一个**点**（或很小的矩形），
    // 取一个固定边长的方块当起点，读起来是"从松手处炸开一个小面板"。
    val startSizePx = with(LocalDensity.current) {
        CuContextMenuMetrics.StartHeight.toPx()
    }
    val startRect = Rect(
        left = anchorBoundsInWindow.center.x - startSizePx / 2f,
        top = anchorBoundsInWindow.center.y - startSizePx / 2f,
        right = anchorBoundsInWindow.center.x + startSizePx / 2f,
        bottom = anchorBoundsInWindow.center.y + startSizePx / 2f,
    )

    // 锚点代理（一枚不可见 Box，让库自己量）。
    // 退化路径不需要它，但保留无害且保持两条路径调用形态一致。
    CuDropMenuAnchor(state = state, bounds = startRect)

    val env = cuContextMenuGlassEnv(
        hasHost = menus != null,
        userPrefersGlass = GlassPreferences.enabled,
        deviceSupportsShader = GlassSupport.runtimeShaderSupported(),
    )

    // ── 0.1.27 t23 D：退出动画的**组合保持**（用户原话点名的坑）─────────────
    //
    // 用户原话：「透明度与形变跟随项目现有悬窗。**退出也必须有完整动画**。
    // 如果一设 `visible=false` 就从组合树移除，退出动画永远不会播放。」
    //
    // ## 机制
    //
    // `CuGlassMenuRegistrar` 把 `isPresent = { show }` 登记进 root 层
    // （`GlassMenu.kt:765`）。**若调用方在退场期间不再组合本组件，
    // 那条登记项会被 `onDispose` 摘掉 ⇒ 面板一帧都不再渲染 ⇒ 退出动画不播。**
    //
    // ## 所以本组件的责任
    //
    // **调用方必须在退场态（`Overlay.Closing`）期间继续组合本组件**，
    // 只是把 `show` 置 `false` —— 库据此播放退场动画。
    //
    // ⚠️ 本组件**不能**自己"延长组合"，因为是否还在树上由调用方决定。
    // **⇒ 这条约束写在 KDoc 与 `docs/VISUAL-SPEC-027.md`，由 `nav` 落实。**
    // ── 0.1.34 t64：退场**改由共用骨架 `CuGlassExitGhost` 自绘** ────────────
    //
    // ## 改前为什么"没有关闭动画"（用户原话，实机逐帧）
    //
    // 本组件原来一直沿用 t56 的做法：**退场期间继续组合、把 `show` 置 false 让库播**。
    // 但 0.1.34 的 t59 把**长按悬窗**改成了"库组件立即摘除 + 自绘幽灵"，本处没跟着改。
    // 实测（0.1.34 / emulator-5556，`docs/t63-evidence/`）：
    // ```
    // idx60 area=20881 → 61 area=13559 → 62 area=7841 → 63 area=0
    // 矩形全程 w=595 **不变** ⇒ 没有形变，只有 2~3 帧（≈50~83ms）淡出 ⇒ 接近硬切
    // ```
    // 对比长按悬窗（已接幽灵）：几何连续收缩 + 内容连续 ⇒ 用户看到"收回那一行"。
    //
    // ## 现在的口径：**与 A 共用同一套骨架**
    //
    // 判据③（队长）："两处退场**共用同一套骨架**（源码级守门：B 必须引用 CuGlassExitGhost）"。
    // ⇒ 本处不再让库画退场，改为:
    // · `show` 为 true 时 → 库组件（正常面板）
    // · `show` 为 false 时 → `CuGlassExitGhost`（同一条弹簧 `GlassMotion.transformBounds(false)`）
    //
    // ⚠️ **退场终点必须显式传** `collapseRect`：本面板的锚点是**松手的那一个点**
    //   （`startRect` 是以它为心的 44dp 方块），而幽灵层默认用
    //   `cuContextMenuStartRect(anchor, …)` 推导 ⇒ 对**点**会得到 1px 窄条，
    //   退场会收成一条竖线。传 `startRect` 之后与库拿到的锚点**同一个矩形**。
    //
    // ⚠️ 内容用**同一份** `GlassExitGhostMenuContent(groups)` ——
    //   行高/字号/分隔线/危险色与真实面板是结构相同，不是各排一遍。
    if (env == CuGlassEnv.Available && !show) {
        // 退场：只画幽灵层（它没有任何 pointer modifier ⇒ 不吃触摸）。
        //
        CuGlassExitGhost(
            anchorBounds = startRect,
            itemCount = groups.sumOf { it.items.size },
            dividerCount = (groups.size - 1).coerceAtLeast(0),
            modifier = modifier,
            collapseRect = startRect,
            content = GlassExitGhostMenuContent(groups),
            widestItemTextWidthPx = widestTitlePx,
        )
    } else if (env == CuGlassEnv.Available) {
        CuGlassMenuRegistrar(
            state = state,
            show = show,
            onDismissRequest = onDismiss,
            backdropHost = host,
        ) {
            CuGlassMorphPanel(
                modifier = modifier,
                state = state,
                show = show,
                onDismissRequest = onDismiss,
                backdrop = host?.backdrop,
                sizing = GlassPopupSizing(
                    minWidth = CuContextMenuMetrics.PanelMinWidth,
                    maxWidth = CuContextMenuMetrics.PanelMaxWidth,
                    maxHeight = CuContextMenuMetrics.PanelMaxHeight,
                    safeMargin = CuContextMenuMetrics.SafeMargin,
                ),
                contentPadding = PaddingValues(vertical = CuContextMenuMetrics.ContentPaddingVertical),
                // 松手位置**没有可搬运的图标** ⇒ 传空 lambda（与 t4 的长按悬窗同一条）。
                anchorContent = {},
                // 0.1.27 t23：面板与卡片**有色差**，不必靠 1px 近黑描边区分
                // （实测原为白底压白底 ⇒ 描边必须够重 ⇒ 用户觉得「框重」）。
                containerColorOverride = MiuixTheme.colorScheme.surfaceContainerHigh,
            ) {
                // ⭐ 0.1.31 t51：**`dismissOnClick = false`** —— 本面板的动作自己负责关面板。
                //
                // ## 为什么必须是 false（实测根因）
                //
                // 默认的 `dismissOnClick = true` 会在点击后调 `onDismiss()`，
                // 而本面板的 `onDismiss` 是 `dragOverlay.dismiss(menuId)`
                // ⇒ 把 `overlay` 置成 `Overlay.None`。
                // 于是 `onCopy` / `onMove` 里的 `chooseDropAction` 第一行
                // ```kotlin
                // val menu = overlay as? Overlay.DropChoice ?: return false
                // ```
                // **直接返回 false ⇒ 传输从未入队**。
                //
                // 用户看到的是"面板关了，但文件没复制/移动" —— 即
                // 「拖动文件过去后的移动和复制按钮点了无作用」。
                //
                // ## 关面板由谁负责
                //
                // `chooseDropAction` 成功时会 `overlay = Overlay.Closing(menu.id)`
                // ⇒ 面板进入退场态（`show = false` 播退出动画）⇒ 600ms 后
                // `finishClosing` 回 `None`。**所以面板照样会关，只是由动作驱动。**
                CuContextMenuContent(
                    groups = groups,
                    onDismiss = onDismiss,
                    dismissOnClick = false,
                )
            }
        }
    } else {
        CuContextMenuFallbackPanel(
            show = show,
            anchorBounds = anchorBoundsInWindow,
            groups = groups,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    }
}

/**
 * 松手面板的锚点代理（与 t4 的 [CuContextMenuAnchor] 同构）。
 *
 * `GlassPopupAnchor` 的容器矩形由库**自己量**（`onGloballyPositioned`），
 * 所以必须让一枚真实节点坐在目标位置。
 */
@Composable
private fun CuDropMenuAnchor(
    state: CuGlassMenuTriggerState,
    bounds: Rect,
) {
    val density = LocalDensity.current
    Box(
        modifier = Modifier
            .offset { IntOffset(bounds.left.toInt(), bounds.top.toInt()) }
            .size(
                width = with(density) { bounds.width.toDp() },
                height = with(density) { bounds.height.toDp() },
            )
            .cuGlassPopupAnchorProxy(state, cornerRadius = CuContextMenuMetrics.StartHeight / 2),
    )
}
