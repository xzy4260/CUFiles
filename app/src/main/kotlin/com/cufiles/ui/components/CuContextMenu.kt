package com.cufiles.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import android.util.Log
import com.cufiles.theme.CuContextMenuMetrics
import com.cufiles.ui.Motion
import com.cufiles.ui.glass.GlassPreferences
import com.cufiles.ui.glass.GlassSupport
import com.cufiles.ui.glass.CuGlassMenuBackdropHost
import com.cufiles.ui.glass.CuGlassMenuRegistrar
import com.cufiles.ui.glass.CuGlassMenuTriggerState
import com.cufiles.ui.glass.CuGlassMorphPanel
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.LocalCuGlassMenus
import com.cufiles.ui.glass.cuGlassPopupAnchorProxy
import com.cufiles.ui.glass.glassMenuAvailable
import com.cufiles.ui.glass.isGlassFeatureEnabled
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 0.1.58 t5 诊断包专用 tag（本轮只用于定位"入场期跳到左上角"那一帧）。
 *
 * 清理条件：0.1.58 验收闭环后可删除（保留用于后续取证时一并移除 [`CuGlassDiag`] 日志与 allow 登记）。
 */
private const val CuGlassDiagTag: String = "CuGlassDiag"

/**
 * 文件长按操作悬窗（0.1.24 t4）—— **外观 + 动效**，不含业务逻辑。
 *
 * ## 用户要求（逐条对应）
 *
 * > 「长按文件或文件夹，弹出操作悬窗。**复用主界面右上角按钮现有的悬窗容器和进出动效**，
 * > 而非另写一个大致相似的菜单。锚点改为被长按的条目或位置，**靠近屏幕边缘时避让**。
 * > **删除等危险动作与常用动作分隔**。」
 *
 * | 要求 | 落点 |
 * |---|---|
 * | 复用现有容器与进出动效 | 面板是 [CuGlassMorphPanel]（→ 库 `GlassTransformPopup`），**与三点按钮同一个函数**；形变 / 50px 模糊 / 80ms 溶解全部由库提供，本文件**没有一行动画代码** |
 * | 锚点改为被长按条目 | [CuContextMenuAnchor] 用自测 `boundsInWindow()` 的矩形当形变起点 |
 * | 靠近屏幕边缘避让 | [cuContextMenuOffset]（纯函数，有单测）+ 库自己的 `placeGlassPopup` |
 * | 危险动作与常用动作分隔 | [CuContextMenuGroup] 分两组；中间一条**真分隔线** + 上下留白 |
 *
 * ## 容器：与三点按钮**逐字同一个**
 *
 * `CuGlassMorphPanel` 内部就是库 `GlassTransformPopup`，参数与三点按钮那条
 * `CuGlassMenuButton` 逐项一致（`visuals = GlassPopupDefaults.visuals(
 * containerColor = colorScheme.surfaceContainer)`、`contentPadding`、
 * `anchorContent`）。因此"玻璃材质 / 圆角插值 / 两条弹簧"完全同源 ——
 * 改任何一个参数都会让它变成"一个大致相似的菜单"，所以本文件**不覆盖任何视觉参数**。
 *
 * ## ⚠️ 三个必须写清的坑（都是这轮踩过或核实过的）
 *
 * 1. **`GlassPopupAnchor.containerBounds` 是 internal**（方法名带
 *    `$top_yukonga_miuix_kmp_miuix_glass` 后缀），Kotlin 侧**读不到**。
 *    所以锚点矩形**必须自测**（`boundsInWindow()`）。
 * 2. **必须登记到 root 层**（[CuGlassMenuRegistrar] + `CuGlassMenuLayer`）：
 *    `GlassTransformPopup` 按 **window 坐标**绝对定位，若就地画在列表里，
 *    外层的 `clip` / `translationX` 会把坐标**再解释一次**，面板长到别处去
 *    （侧栏加号"从设置按钮开始"就是这个问题）。
 * 3. **`onDismissRequest` 绝不能进 `DisposableEffect` 的 key**
 *    （见 `CuGlassMenuRegistrar` 里那段注释）：每次重组都是新 lambda ⇒
 *    每帧 dispose + register ⇒ 登记表永远是空的 ⇒ **面板一帧都不渲染**。
 *
 * @param show 是否展开。
 * @param anchorBounds 被长按条目在 **window** 里的矩形（自测）。
 * @param groups 动作分组（常用 / 危险）。
 * @param onDismiss 请求关闭。
 * @param modifier 外部修饰符。
 * @param state 锚点触发状态（`GlassPopupAnchor` 的宿主）。**锚点代理由调用方组合**
 *   （见 [CuContextMenuAnchorHost]），本组件只把它交给面板 —— 这样锚点可以与面板
 *   **不同寿命**（0.1.58 t7：面板退场那一帧需要锚点仍有效，否则库回退 `Rect.Zero`）。
 */
@Composable
fun CuFileContextMenu(
    show: Boolean,
    anchorBounds: Rect,
    groups: List<CuContextMenuGroup>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * 悬窗的锚点触发状态（由调用方 `rememberCuGlassMenuTriggerState()` 创建）。
     *
     * ## 为什么锚点代理不在这里组合（0.1.58 t7）
     *
     * dismiss 那一帧 `phase` 从 Open 变 Exiting ⇒ 本函数**整块离开组合**。
     * 若锚点代理 Box 在本函数里，它会被 detach ⇒ 库 `containerCoordinates = null`
     * ⇒ 多活一帧的面板读到 `Rect.Zero` ⇒ 跳到屏幕左上角（t5 实测
     * `(32.0, 136.0, 382.5, 954.0)`，与 `placeGlassPopup(Rect.Zero)` 逐位吻合）。
     * 所以锚点由调用方在面板之外组合（见 [CuContextMenuAnchorHost] 与
     * `FileContextMenuHost`），与 `shown` 同寿命。
     */
    state: CuGlassMenuTriggerState,
    /**
     * 长按悬窗玻璃路径的真实面板外框上报（window 坐标 + `System.nanoTime()`）。
     *
     * ## 为什么从这里上报，而不是让 `CuGlassExitGhost` 自己算
     *
     * 退场幽灵层要接住的是**关闭瞬间真实画出来的面板**；而
     * `cuGlassEntryPanelRect(entryElapsedNanos)` 的入场计时起点比库的
     * `GlassTransformPopup` 实际动画早至少一帧（见 `CuGlassPanelHandover.kt`）。
     * ⇒ 只能从**库面板自身发生 `graphicsLayer` 变换的布局节点**实测。
     *
     * 本回调只在玻璃分支、且 `CuFileContextMenu` 的生命周期内被调用；
     * 长按悬窗由 `FileContextMenuHost` 传入。`null` = 不测量（退化路径 / 测试）。
     */
    onGlassPanelCoordinates: ((LayoutCoordinates) -> Unit)? = null,
) {
    val menus = LocalCuGlassMenus.current
    val host = LocalCuGlassMenuBackdropHost.current
    val colors = MiuixTheme.colorScheme

    // 形变起点：把锚点（整行）压成"行开头那 44dp"。
    // 见 [CuContextMenuMetrics.StartHeight] 的推导。
    //
    // ⚠️ 0.1.58 t7：这个换算已收进 [CuContextMenuAnchorHost]（由调用方组合），
    // 本组件不再自己算 `startRect` —— 锚点代理必须与面板**不同寿命**（见下方注释）。
    //
    // 0.1.58 t5 diag：每次成功组合一条 —— 用于判断面板是否被重挂载。
    // 0.1.58 t7：所有 diag 日志都由 `Log.isLoggable` 门控（默认零开销）。
    SideEffect {
        if (Log.isLoggable(CuGlassDiagTag, Log.DEBUG)) {
            Log.d(
                CuGlassDiagTag,
                "cufileCompose show=$show anchorBounds=$anchorBounds " +
                    "state=${System.identityHashCode(state)} " +
                    "anchor=${System.identityHashCode(state.anchor)}",
            )
        }
    }

    // 锚点矩形自测：库的 `containerBounds` 读不到，由调用方组合的
    // [CuContextMenuAnchorHost] 用一枚**不可见**的代理 Box 上报同一个矩形 ——
    // 面板因此仍然"从被长按的位置长出来"。
    //
    // ## 为什么锚点代理不在本组件里（0.1.58 t7）
    //
    // dismiss 那一帧 `phase` 从 Open 变 Exiting ⇒ 本函数**整块离开组合**。
    // 锚点代理若在本函数里，会与库面板**同一帧**被 detach ⇒ 库
    // `containerCoordinates = null` ⇒ 多活一帧的面板读到 `Rect.Zero` ⇒ 摆到
    // 屏幕左上角（t5 实测 `(32.0, 136.0, 382.5, 954.0)`，与
    // `placeGlassPopup(Rect.Zero)` 逐位吻合）。
    //
    // ⇒ 锚点必须由调用方在**面板之外**组合，与 `shown = menu ?: lastMenu` 同寿命
    // （见 `FileContextMenuHost` 与 [CuContextMenuAnchorHost]）。

    // ── 三态判据（**不**用 `glassMenuAvailable` 的单一布尔）──────────────────
    //
    // ## 为什么必须自己判
    //
    // `glassMenuAvailable(hasHost, capability) = hasHost && capability` 把三件事
    // 压成一个 `&&`，而**它的语义随调用点变化**：
    //
    // | 调用点 | `false` 的含义 |
    // |---|---|
    // | 三点按钮（`CuGlassTopBarMenu`） | **换个容器**（退到 `OverlayIconDropdownMenu`，功能一项不少） |
    // | 本组件（第一版） | **直接 `return` ⇒ 长按静默无反应** |
    //
    // 「同一个布尔，在不同调用点语义不同」是共享判据的经典陷阱：
    // 判据本身没写错，但语义随调用点变化，而调用方看不到这个变化。
    //
    // 所以这里显式拆成三态（见 [cuContextMenuGlassEnv]）。
    val env = cuContextMenuGlassEnv(
        hasHost = menus != null,
        userPrefersGlass = GlassPreferences.enabled,
        deviceSupportsShader = GlassSupport.runtimeShaderSupported(),
    )

    // `MissingHost` 是**接线漏了**，不是"这台设备不能用玻璃"。
    // 它必须**可见**，但不能把构建打崩（`fileops-engineer` 正在接线中，
    // 用 `error()` 会把"接线中"和"接线断了"混成同一个崩溃）。
    //
    // ⚠️ 这里**不用 `BuildConfig.DEBUG`**：`app/build.gradle.kts` 不在我的 in-scope
    // （开 `buildConfig = true` 要改它）。改用纯函数 [cuContextMenuShouldWarn]
    // —— 顺带让它**可单测**，比 `BuildConfig` 更强（见 `CuContextMenuEnvTest`）。
    if (cuContextMenuShouldWarn(env, isDebug = cuContextMenuIsDebugBuild())) {
        Log.e(
            CuContextMenuLogTag,
            "CuFileContextMenu: 没有 CuGlassMenuLayer 宿主 ⇒ 走退化面板（功能正常）。" +
                "如果这不是预期，说明接线漏了 provide LocalCuGlassMenus。" +
                "退化面板会掩盖这个问题，所以这里必须留痕。",
        )
    }

    if (env == CuGlassEnv.Available) {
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
                // 形变里被"复制一份搬进面板"的那一份内容。
                // 长按悬窗**没有**可搬运的图标（锚点是一行文字），
                // 传一个空的 lambda —— 库会跳过图标搬运（`iconRect()` 拿到空矩形
                // 时退回 `containerBounds`，见 `GlassTransformPopup$iconRect` 字节码），
                // 只保留尺寸 + 中心 + 圆角三条形变。
                anchorContent = {},
                // 0.1.27 t23：面板与卡片**有色差**，不必靠 1px 近黑描边区分
                // （实测原为白底压白底 ⇒ 描边必须够重 ⇒ 用户觉得「框重」）。
                containerColorOverride = colors.surfaceContainerHigh,
            ) {
                // **内容只有一份定义**（[CuContextMenuContent]），玻璃与退化两条路径都调它。
                // 不许复制一份菜单项清单 —— 那会让两条路径的分组/分隔线/危险色悄悄分叉。
                //
                // 0.1.55 t1：测量节点用 `Column` 包住内容（**不能换 Box**：
                // `CuContextMenuContent` 画出一串 Row，Box 会让它们叠在一起）。
                // 这样既保持原纵向排版，又能从 `onGloballyPositioned` 的父链拿到
                // 真正带 `graphicsLayer` 的库面板 Layout 节点。
                if (onGlassPanelCoordinates != null) {
                    Column(
                        modifier = Modifier.onGloballyPositioned { coordinates ->
                            // 祖父 = 库的完整面板 Layout 节点（见 CuGlassPanelHandover.kt）。
                            com.cufiles.ui.glass.cuGlassPanelAncestorFromContentCoordinates(coordinates)
                                ?.let(onGlassPanelCoordinates)
                        },
                    ) {
                        CuContextMenuContent(groups = groups, onDismiss = onDismiss)
                    }
                } else {
                    CuContextMenuContent(groups = groups, onDismiss = onDismiss)
                }
            }
        }
    } else {
        // ── 退化面板：非玻璃容器，**同一份内容** ──────────────────────────
        //
        // ## 为什么它不是"可选的优雅降级"
        //
        // `minSdk = 24`，而玻璃形变需要 API 33+（`RuntimeShader`）。
        // ⇒ **API 24~32 的设备根本不存在玻璃渲染路径** ——
        //   在那些设备上，本分支是**这个功能的唯一实现**。
        //
        // ## 为什么仍算"复用现有容器"而不是"另写一个相似的菜单"
        //
        // 用户要求复用的是**容器 / 进出动效 / 锚点 / 避让 / 分组 / 分隔线**，
        // 而**玻璃材质与三轴形变**是可降级的一层：
        // - 内容：[CuContextMenuContent]（**同一份**）
        // - 尺寸：`CuContextMenuMetrics`（**同一组令牌**）
        // - 避让：[cuContextMenuOffset]（**同一个纯函数**）
        // - 动效：`Motion.popupEnter()` / `Motion.popupFadeIn()`（**`Motion.kt` 令牌**）
        // 只有"玻璃材质 + 形变"这一层退化。
        CuContextMenuFallbackPanel(
            show = show,
            anchorBounds = anchorBounds,
            groups = groups,
            onDismiss = onDismiss,
            modifier = modifier,
        )
    }
}

/**
 * 悬窗的**内容**（0.1.24 t4）—— **唯一一份定义**。 *
 * 玻璃路径（`CuGlassMorphPanel` 的内容槽）与退化路径（[CuContextMenuFallbackPanel]）
 * 都调这一个函数。
 *
 * ## 为什么必须是"一份定义"
 *
 * 如果两条路径各写一遍 `groups.forEachIndexed { … }`，那么分组顺序、
 * 分隔线、危险色、`onDismiss` 时机**都会各自漂移** ——
 * 而漂移是不可见的：两条路径在不同设备上，**没有人会同时看它们**。
 */
@Composable
internal fun CuContextMenuContent(
    groups: List<CuContextMenuGroup>,
    onDismiss: () -> Unit,
    /**
     * 点击条目后是否**自动**关面板。
     *
     * ## 🔴 0.1.31 t51：这个参数是为了修「点复制/移动无作用」
     *
     * 原来这里写死 `onClick = { onDismiss(); item.onClick() }` —— **先关面板，再执行动作**。
     * 而松手面板（`CuDropActionMenu`）的 `onDismiss` 是
     * `dragOverlay.dismiss(menuId)` ⇒ 它把 `overlay` 置成 `Overlay.None`。
     * 于是 `item.onClick()` 走到 `DragOverlayState.chooseDropAction` 时：
     * ```kotlin
     * val menu = overlay as? Overlay.DropChoice ?: return false   // ← 已 None ⇒ 立即返回
     * ```
     * ⇒ **传输从未入队**。用户看到的是"面板关了，但什么都没发生"。
     *
     * ## 所以
     *
     * | 调用方 | dismissOnClick | 为什么 |
     * |---|---|---|
     * | 三点菜单 / 长按面板 | `true`（默认，行为不变）| 它们靠 `onDismiss` 收尾 |
     * | **松手面板**（`CuDropActionMenu`）| **`false`** | 它自己的动作会切 `Overlay.Closing`，面板由那个态关 |
     *
     * ⚠️ 顺序也一并改成**先动作、后 dismiss**：
     * 即使 `dismissOnClick = false`，别的调用方若"先关后动作"仍会埋同样的雷
     * （只是它们没有 `chooseDropAction` 那种守卫，所以没暴露出来）。
     */
    dismissOnClick: Boolean = true,
) {
    groups.forEachIndexed { index, group ->
        if (index > 0) {
            // 危险组与常用组之间的**真分隔线**（用户要求的"视觉分隔"）。
            //
            // 库的 `GlassPopupDefaults.DividerPaddingHorizontal = 20dp` /
            // `DividerThickness = 0.5dp` / `DividerPaddingVertical = 7.75dp`
            // 三个数全部照用（javap 实测值见 `CuContextMenuMetrics`），
            // 因此这条线与三点面板里条目之间的线是同一根。
            CuContextMenuDivider()
        }
        group.items.forEach { item ->
            CuContextMenuRow(
                item = item,
                onClick = {
                    // ⚠️ 顺序：**先执行动作，再关面板**（见 `dismissOnClick` 的 KDoc）。
                    item.onClick()
                    if (dismissOnClick) onDismiss()
                },
            )
        }
    }
}

/**
 * 玻璃可用性的**三态**（0.1.24 t4）。
 *
 * ## 为什么不是一个布尔
 *
 * `glassMenuAvailable(hasHost, capability)` 把三件事压成一个 `&&`，
 * 而**同一个 `false` 在不同调用点的含义不同**：
 * 三点按钮那里是"换个容器"，本组件第一版那里是"功能消失"。
 *
 * 拆成三态后，退化决策才可判定：
 *
 * | 状态 | 含义 | 处理 |
 * |---|---|---|
 * | [Available] | 有宿主 ∧ 用户没关 ∧ 设备支持 | 走玻璃形变 |
 * | [UnsupportedDevice] | 设备不支持 `RuntimeShader`（API < 33） | **必须退化** |
 * | [DisabledByUser] | 用户关掉了 glass | **应该退化**（用户的选择不该让功能消失） |
 * | [MissingHost] | 接线漏了 provide | **是 bug，不是退化条件** —— 仍走退化面板 + debug `Log.e` |
 *
 * @param hasHost 当前是否在 `LocalCuGlassMenus` 提供的宿主作用域内。
 * @param userPrefersGlass 用户是否没关掉 glass（`GlassPreferences.enabled`）。
 * @param deviceSupportsShader 设备是否支持 `RuntimeShader`。
 */
enum class CuGlassEnv {
    Available,
    UnsupportedDevice,
    DisabledByUser,
    MissingHost,
}

/**
 * 把三个独立事实归约成 [CuGlassEnv]（**纯函数**，可单测）。
 *
 * ## 判定顺序为什么是这样
 *
 * `MissingHost` **优先**于其它两项：它不是"环境不满足"，而是**代码漏了**。
 * 即使设备支持、用户没关，只要没宿主就必须标记出来（否则会被当成"设备问题"而放过）。
 *
 * @return 玻璃可用性的三态归约结果。
 */
fun cuContextMenuGlassEnv(
    hasHost: Boolean,
    userPrefersGlass: Boolean,
    deviceSupportsShader: Boolean,
): CuGlassEnv = when {
    // 接线漏了 —— 最高优先级，因为它会被退化面板掩盖。
    !hasHost -> CuGlassEnv.MissingHost
    !deviceSupportsShader -> CuGlassEnv.UnsupportedDevice
    !userPrefersGlass -> CuGlassEnv.DisabledByUser
    else -> CuGlassEnv.Available
}

/**
 * 是否该打那条"接线漏了"的警告（**纯函数**，可单测）。
 *
 * ## 为什么只有 `MissingHost` 会触发
 *
 * `UnsupportedDevice` / `DisabledByUser` 是**正常的退化**（设备/用户选择），
 * 打警告是噪音；只有 `MissingHost` 是**代码漏了**。
 *
 * @param env 玻璃可用性三态。
 * @param isDebug 是否 debug 构建（release 里不打日志，避免给用户看内部术语）。
 */
fun cuContextMenuShouldWarn(env: CuGlassEnv, isDebug: Boolean): Boolean =
    isDebug && env == CuGlassEnv.MissingHost

/**
 * 当前是否为 debug 构建。
 *
 * ## 为什么不用 `BuildConfig.DEBUG`
 *
 * `app/build.gradle.kts` 的 `buildFeatures` 里只开了 `compose = true`，
 * **没有 `buildConfig = true`** ⇒ `BuildConfig` 类不存在；而那个文件**不在我的
 * in-scope**（改它要队长批准）。
 *
 * 用 `ApplicationInfo.FLAG_DEBUGGABLE` 达到同一判据，**不需要改构建脚本**。
 */
private fun cuContextMenuIsDebugBuild(): Boolean = try {
    val ctx = com.cufiles.core.AccessModes.appContext
    ctx != null &&
        (ctx.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
} catch (_: Throwable) {
    // 拿不到 Context（单测 / 预览）时**不打警告**：宁可少一条日志，
    // 也不要因为一个日志判据抛异常而影响功能。
    false
}

/** 退化日志的 tag（单独常量，避免拼写漂移）。 */
internal const val CuContextMenuLogTag: String = "CuContextMenu"

/**
 * **退化面板**（0.1.24 t4）：非玻璃容器，但**同一份内容 / 同一组尺寸令牌 / 同一个避让函数**。
 *
 * ## 它覆盖哪些设备
 *
 * `minSdk = 24`，玻璃形变需要 API 33+ ⇒ **API 24~32 上它是唯一实现**，
 * 覆盖 Android 7.0 ~ 12L。**它不是"可选的优雅降级"。**
 *
 * ## 与玻璃路径的差异（只有这三条，其余全同）
 *
 * | 项 | 玻璃路径 | 退化路径 |
 * |---|---|---|
 * | 材质 | 玻璃 + backdrop 采样 | `colorScheme.surfaceContainer`（`theme/` 令牌） |
 * | 动效 | 库三轴形变（尺寸/中心/圆角） | `Motion.popupEnter()` 缩放 + `Motion.popupFadeIn()` 淡入 |
 * | 窗口 | 登记到 root 层 | `Popup`（独立窗口接收键盘焦点与返回事件） |
 *
 * ## ⚠️ 为什么用 `Popup`
 *
 * 就地画会被宿主容器的 `clip` 裁掉、也画不到普通浮层之上；
 * `Popup` 是独立窗口，层级问题一次性消失。
 *
 * @param show 是否展开。
 * @param anchorBounds 被长按条目在 window 里的矩形。
 * @param groups 动作分组（**与玻璃路径同一份**）。
 * @param onDismiss 请求关闭。
 */
@Composable
internal fun CuContextMenuFallbackPanel(
    show: Boolean,
    anchorBounds: Rect,
    groups: List<CuContextMenuGroup>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!show) return
    val colors = MiuixTheme.colorScheme
    val density = LocalDensity.current

    val gapPx = with(density) { CuContextMenuMetrics.AnchorGap.toPx() }
    val marginPx = with(density) { CuContextMenuMetrics.SafeMargin.toPx() }

    // 面板尺寸按"每项最小宽 + 分隔线 + 内边距"估一个上界偏小的值，
    // 与选区浮层同一口径（见 `CuSelectionToolbar`）。
    val itemCount = groups.sumOf { it.items.size }
    val estimatedWidth = with(density) {
        CuContextMenuMetrics.PanelMinWidth.toPx()
    }
    val estimatedHeight = with(density) {
        (itemCount * CuContextMenuMetrics.ItemHeight.toPx() +
            (groups.size - 1).coerceAtLeast(0) *
            (CuContextMenuMetrics.DividerPaddingVertical.toPx() * 2f +
                CuContextMenuMetrics.DividerThickness.toPx()) +
            2f * CuContextMenuMetrics.ContentPaddingVertical.toPx())
    }

    // **同一个避让纯函数**（与玻璃路径共用 `cuContextMenuOffset` 的口径）。
    //
    // ## 窗口矩形**必须自测**（0.1.24 t4 修正）
    //
    // 第一版这里写的是 `Rect(0f, 0f, 1080.dp, 2400.dp)` —— **硬编码本机分辨率**。
    // 那是"在本机能跑、但在任何其它分辨率上必然错"的缺陷：
    // **本机正好是 1080×2400，所以接线后跑一次会看起来正常。**
    //
    // 现在改用 `LocalWindowInfo.containerSize`（**真实窗口尺寸**），
    // 与 `boundsInWindow()` 同属 window 坐标 ⇒ 两个坐标系一致。
    val windowSize = LocalWindowInfo.current.containerSize
    val window = Rect(
        left = 0f,
        top = 0f,
        right = windowSize.width.toFloat(),
        bottom = windowSize.height.toFloat(),
    )
    val offset = cuContextMenuOffset(
        anchor = anchorBounds,
        window = window,
        panelSize = androidx.compose.ui.geometry.Size(estimatedWidth, estimatedHeight),
        margin = marginPx,
        gap = gapPx,
    )

    val enter by animateFloatAsState(
        targetValue = 1f,
        animationSpec = Motion.popupEnter(),
        label = "cuContextMenuFallbackEnter",
    )
    val alpha by animateFloatAsState(
        targetValue = 1f,
        animationSpec = Motion.popupFadeIn(),
        label = "cuContextMenuFallbackAlpha",
    )

    Popup(
        // ## ⚠️ 为什么用 `PopupPositionProvider` 而不是 `Popup(offset = …)`
        //
        // **两个坐标系的问题**：
        // - `boundsInWindow()`（也就是 [anchorBounds]）是 **window 坐标**；
        // - 而 `Popup(offset = IntOffset)` 的 `offset` 是**相对锚点/父布局**的。
        //
        // **两者只有在"锚点恰好在窗口原点"时才相等。** 所以直接传
        // `offset = IntOffset(避让结果)` 会让面板整体偏移一个"锚点在窗口中的位置"的量
        // —— 表现就是"面板没从被长按的条目长出来"。
        //
        // `PopupPositionProvider` 收到的 `anchorBounds` / `windowBounds`
        // **本身就是 window 坐标**，语义天然匹配，不需要换算。
        popupPositionProvider = remember(offset) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset = IntOffset(offset.x.toInt(), offset.y.toInt())
            }
        },
        properties = PopupProperties(focusable = true),
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = modifier
                .widthIn(
                    min = CuContextMenuMetrics.PanelMinWidth,
                    max = CuContextMenuMetrics.PanelMaxWidth,
                )
                .graphicsLayer {
                    this.alpha = alpha.coerceIn(0f, 1f)
                    val s = 0.92f + 0.08f * enter
                    scaleX = s
                    scaleY = s
                }
                .shadow(
                    elevation = CuContextMenuMetrics.FallbackElevation,
                    shape = RoundedCornerShape(CuContextMenuMetrics.FallbackCornerRadius),
                )
                .clip(RoundedCornerShape(CuContextMenuMetrics.FallbackCornerRadius))
                .background(colors.surfaceContainer)
                .heightIn(max = minOf(CuContextMenuMetrics.PanelMaxHeight,
                    with(density) { windowSize.height.toDp() * .80f }))
                .overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(vertical = CuContextMenuMetrics.ContentPaddingVertical),
        ) {
            // **同一份内容**（与玻璃路径共用）。
            CuContextMenuContent(groups = groups, onDismiss = onDismiss)
        }
    }
}

/**
 * 悬窗**锚点代理的宿主**（0.1.58 t7）：把「被长按矩形 → 形变起点方块」的换算
 * 收在这一个地方，供调用方在**面板之外**组合锚点。
 *
 * ## 为什么需要它
 *
 * 库的 `GlassTransformPopup` 用 `GlassPopupAnchor.containerBounds` 当形变起点。
 * 而 `CuFileContextMenu` 在 dismiss 那一帧就整块离开组合 ⇒ 若锚点代理在它里面，
 * 锚点与面板**同一帧**被 detach ⇒ 库读到 `Rect.Zero` ⇒ 多活一帧的面板跳到屏幕
 * 左上角（0.1.58 t5/t6 实证：`panelCoords=(32,136,382.5,954)`，与
 * `placeGlassPopup(Rect.Zero)` 逐位一致）。
 *
 * ⇒ 锚点必须与 `shown = menu ?: lastMenu` 同寿命（覆盖 Open 与 600ms Exiting），
 * 由调用方（`FileContextMenuHost`）无条件组合；面板则继续按 `phase` 决定去留。
 *
 * ## 为什么换算放在这里（而不是调用方）
 *
 * 调用方只该提供"被长按的矩形"；"压成 44dp 方块"是**悬窗自己的视觉契约**
 * （见 [cuContextMenuStartRect] / [CuContextMenuMetrics.StartHeight]）。
 * 收在一处，host 与面板永远用同一个起点。
 *
 * @param state 与面板**同一个**触发状态对象（`rememberCuGlassMenuTriggerState()`）。
 * @param anchorBounds 被长按条目在 window 里的矩形（自测）。
 */
@Composable
internal fun CuContextMenuAnchorHost(
    state: CuGlassMenuTriggerState,
    anchorBounds: Rect,
) {
    val startHeightPx = with(LocalDensity.current) {
        CuContextMenuMetrics.StartHeight.toPx()
    }
    CuContextMenuAnchor(state = state, bounds = cuContextMenuStartRect(anchorBounds, startHeightPx))
}

/**
 * 悬窗的**锚点代理**：一枚 1×1 的不可见 Box，只负责把 [bounds] 上报给库的 anchor。
 *
 * ## 为什么它必须在树里（而不能只改状态）
 *
 * `GlassPopupAnchor` 的容器矩形是由 `GlassPopupAnchorNode.onGloballyPositioned`
 * 上报的（字节码：`anchor.updateContainerCoordinates(coordinates)`）。
 * 也就是说**库自己量** —— 我们改不了它的字段，只能让一个真实节点坐在那里。
 *
 * 这枚 Box 用 `Modifier.offset` 摆到 [bounds] 的位置，因此库量到的就是它。
 *
 * ⚠️ 0.1.58 t7：它只应由 [CuContextMenuAnchorHost] 组合（由宿主在面板之外调用），
 * 不要再放回 `CuFileContextMenu` 内部 —— 否则 dismiss 那一帧会被 detach。
 */
@Composable
private fun CuContextMenuAnchor(
    state: CuGlassMenuTriggerState,
    bounds: Rect,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    // 0.1.58 t5 diag：普通 var（用 remember 托管，不用 mutableStateOf —— 不让日志触发重组）。
    // 不用裸局部 var：每次重组会重置它，而 `LaunchedEffect(state)` 捕获的是**首次组合**
    // 的那份局部变量 ⇒ 重组后读到旧值/空值。用 1 元素数组保持跨重组可写。
    val lastCoordsRef = remember { arrayOfNulls<LayoutCoordinates>(1) }
    SideEffect {
        if (Log.isLoggable(CuGlassDiagTag, Log.DEBUG)) {
            Log.d(
                CuGlassDiagTag,
                "anchorCompose state=${System.identityHashCode(state)} " +
                    "anchor=${System.identityHashCode(state.anchor)} bounds=$bounds",
            )
        }
    }
    DisposableEffect(state) {
        onDispose {
            if (Log.isLoggable(CuGlassDiagTag, Log.DEBUG)) {
                Log.d(
                    CuGlassDiagTag,
                    "anchorDispose state=${System.identityHashCode(state)}",
                )
            }
        }
    }
    LaunchedEffect(state) {
        // 0.1.58 t7：默认关闭 ⇒ 连逐帧循环都不启动（零每帧开销）。
        if (!Log.isLoggable(CuGlassDiagTag, Log.DEBUG)) return@LaunchedEffect
        while (true) {
            withFrameNanos { frameNanos ->
                val coordinates = lastCoordsRef[0]
                val boundsText = if (coordinates != null && coordinates.isAttached) {
                    runCatching { coordinates.boundsInWindow() }.getOrNull()
                } else {
                    null
                }
                if (Log.isLoggable(CuGlassDiagTag, Log.DEBUG)) {
                    Log.d(
                        CuGlassDiagTag,
                        // 0.1.58 t7：这是 **app 代理 Box 最后已知坐标的缓存**
                        //（由 `onGloballyPositioned` 写入），**不是库内 anchor 状态** ——
                        // 库的 `containerCoordinates` 失效不会让这里变 null。
                        "anchorFrame n=$frameNanos attached=${coordinates?.isAttached} " +
                            // ⚠️ Compose 1.13.0 的 LayoutCoordinates 没有 `isPlaced`
                            //（只在 LayoutInfo / 内部 NodeCoordinator 上有），故此处只报
                            // isAttached；bounds 为 null 即表示"已 detach / 量不到"。
                            "bounds=$boundsText",
                    )
                }
            }
        }
    }
    Box(
        modifier = Modifier
            .offset {
                androidx.compose.ui.unit.IntOffset(
                    bounds.left.toInt(),
                    bounds.top.toInt(),
                )
            }
            .size(
                width = with(density) { bounds.width.toDp() },
                height = with(density) { bounds.height.toDp() },
            )
            .onGloballyPositioned { coordinates ->
                lastCoordsRef[0] = coordinates
                if (Log.isLoggable(CuGlassDiagTag, Log.DEBUG)) {
                    Log.d(
                        CuGlassDiagTag,
                        "anchorGlobal attached=${coordinates.isAttached} " +
                            "size=${coordinates.size} " +
                            "bounds=${runCatching { coordinates.boundsInWindow() }.getOrNull()}",
                    )
                }
            }
            .cuGlassPopupAnchorProxy(state, cornerRadius = CuContextMenuMetrics.StartHeight / 2),
    )
}

/** 组内分隔线（照库的三档数值）。 */
@Composable
private fun CuContextMenuDivider() {
    val colors = MiuixTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = CuContextMenuMetrics.DividerPaddingHorizontal,
                vertical = CuContextMenuMetrics.DividerPaddingVertical,
            )
            .height(CuContextMenuMetrics.DividerThickness)
            .background(colors.dividerLine),
    )
}

/** 悬窗里的一行。 */
@Composable
private fun CuContextMenuRow(
    item: CuContextMenuItem,
    onClick: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }

    // ── 禁用态：**必须**视觉可辨 + **必须**能说明原因（0.1.24 t4）──────────
    //
    // 用户硬要求：「**不能执行的动作说明原因**」「**不要给出假成功**」。
    //
    // ## 第一版这里是死字段
    //
    // `enabled` 被定义却**从未被读取**，于是禁用项**不灰、照样能点** ⇒
    // 用户点了没反应 —— 那是**假沉默**，比"假成功"更隐蔽：
    // 它连"我做错了"都不告诉用户。
    //
    // ## 为什么"点了才告诉原因"不够
    //
    // 用户要的是"说明原因"，而原因**不该藏在一次失败的点击之后**。
    // 所以这里用 `expanded` 做成"**点一下就展开原因、且不关面板**"：
    // 面板留着（用户还能看到自己刚点的是哪一项），原因就在那一项下面。
    var showReason by remember(item) { mutableStateOf(false) }
    val reason = item.disabledReason.takeIf { it.isNotBlank() }

    // 危险项用 `error` 令牌（不写字面色值）。`error` 在本工程里就是"不可逆 / 出错"的语义，
    // 删除是唯一不可逆的动作，两者正好对应。
    //
    // **禁用项压到 `onSurfaceVariantSummary`**（与"列得出来但进不去"的锁标记同档）——
    // 它是本工程已有的"不可用"表达，不是新造一个灰。
    // ⚠️ 但**不能压到看不见**：用户要的是"清晰但不抢眼"，禁用态同理。
    val tint = when {
        !item.enabled -> colors.onSurfaceVariantSummary
        item.destructive -> colors.error
        else -> colors.onSurface
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(CuContextMenuMetrics.ItemHeight)
                .padding(horizontal = CuContextMenuMetrics.ItemPressInset)
                .clip(RoundedCornerShape(CuContextMenuMetrics.ItemCornerRadius))
                // **禁用项不挂按压反馈**：能点的东西才有"被按下去"的反馈；
                // 给一个点不动的项按下反馈，就是"假成功"的触觉版。
                .then(
                    if (item.enabled) {
                        Modifier.pressable(
                            interactionSource = interactionSource,
                            indication = remember { SinkFeedback() },
                            role = Role.Button,
                            delay = 0L,
                        )
                    } else {
                        Modifier
                    },
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                    // 无障碍：禁用项的 onClickLabel 必须说清"为什么不能点"。
                    onClickLabel = if (item.enabled) {
                        item.title
                    } else {
                        "${item.title}（不可用：${reason ?: "当前不支持此操作"}）"
                    },
                    onClick = {
                        if (item.enabled) {
                            onClick()
                        } else {
                            // **不关面板**（第三点要求）：关了用户就看不到原因了。
                            // 展开原因即可 —— 同一个原因点第二次就收起。
                            showReason = !showReason
                        }
                    },
                )
                .padding(horizontal = CuContextMenuMetrics.ItemPaddingHorizontal - CuContextMenuMetrics.ItemPressInset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CuIcon(
                symbol = item.symbol,
                contentDescription = null,
                size = CuContextMenuMetrics.ItemIconSize,
                tint = tint,
            )
            Spacer(Modifier.width(CuContextMenuMetrics.ItemIconGap))
            Text(
                text = item.title,
                color = tint,
                fontSize = CuContextMenuMetrics.ItemFontSize,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }

        // ── 原因行（点禁用项才展开）────────────────────────────────────
        //
        // 用 `AnimatedVisibility` + `Motion` 令牌（不写魔法数）。
        // 颜色走 `onSurfaceVariantSummary`（与摘要同档，不与标题抢层级）。
        if (reason != null) {
            AnimatedVisibility(
                visible = showReason,
                enter = fadeIn(Motion.stateChange()) + expandVertically(Motion.stateChange()),
                exit = fadeOut(Motion.stateChange()) + shrinkVertically(Motion.stateChange()),
            ) {
                Text(
                    text = reason,
                    color = colors.onSurfaceVariantSummary,
                    fontSize = CuContextMenuMetrics.DisabledReasonFontSize,
                    modifier = Modifier.padding(
                        start = CuContextMenuMetrics.ItemPaddingHorizontal,
                        end = CuContextMenuMetrics.ItemPaddingHorizontal,
                        bottom = CuContextMenuMetrics.DisabledReasonGap,
                    ),
                )
            }
        }
    }
}

/** 悬窗里的一个动作。 */
data class CuContextMenuItem(
    val title: String,
    val symbol: VariableSymbol,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    /**
     * **不可执行的原因**（0.1.24 t4 补）。
     *
     * 用户硬要求：「**不能执行的动作说明原因**」「**不要给出假成功**」。
     *
     * ## ⚠️ 这一条曾经是死字段（两个字段都是死的）
     *
     * 第一版里 `enabled` 被定义却**从未被读取**，`disabledReason` 则**连字段都没有**：
     * - 禁用项**不灰、照样能点** ⇒ 用户点了没反应（**假沉默**，比假成功更隐蔽 ——
     *   它连"我做错了"都不告诉用户）；
     * - `disabledReason` **从来没被显示过**。
     *
     * 这正是 `fileops-engineer` 实测"点了没反应"的根因链条：
     * 能力预检判定不支持 → 原因有值 → **行不读它** → 用户点了 → launcher 再拒一次
     * → **拒绝原因从未显示**。
     *
     * @see CuContextMenuRow 读取它并显示在行内（且**不关闭面板**，否则用户看不到原因）。
     */
    val disabledReason: String = "",
    val onClick: () -> Unit,
)

/** 悬窗里的一个分组（常用 / 危险）。 */
data class CuContextMenuGroup(
    val items: List<CuContextMenuItem>,
)
