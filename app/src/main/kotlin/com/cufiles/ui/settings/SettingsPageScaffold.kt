package com.cufiles.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.glass.CuProgressiveBlurTopBar
import com.cufiles.ui.glass.isGlassFeatureEnabled
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/** 列表和正文都把顶栏内边距放在滚动内容里，让正文从透明顶栏下经过。 */
@Composable
internal fun ReadingScaffold(
    title: String,
    onBack: () -> Unit,
    scrollBehavior: ScrollBehavior = MiuixScrollBehavior(),
    content: @Composable (PaddingValues, ScrollBehavior) -> Unit,
) {
    CuSettingsPageScaffold(title, scrollBehavior, navigationIcon = {
        IconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回") }
    }) { padding -> content(padding, scrollBehavior) }
}

@Composable
internal fun Modifier.settingsPageScroll(behavior: ScrollBehavior): Modifier =
    cuOverScrollVertical(behavior).nestedScroll(behavior.nestedScrollConnection).scrollEndHaptic()

/**
 * 顶栏背后那层"玻璃带"的 backdrop（Melox `LocalGlassTopBackdrop` 的同位物）。
 *
 * ## 为什么要有这个 CompositionLocal，而不是直接把 backdrop 传给 `TopAppBar`
 *
 * Melox 的顶栏是 `TopBarBackdrop { TopAppBar(...) }`：`TopBarBackdrop` 本身**不画任何东西**，
 * 它只把"这一页顶栏可用的 backdrop"放进 `LocalGlassTopBackdrop`，由顶栏内部
 * （`GlassTopAppBar`）决定要不要采样它。
 *
 * 我们的顶栏是普通 `TopAppBar`（见 [CuSettingsPageScaffold] 的说明：用户 0.7.0 明确
 * 「不用全局 glass」），所以这层 backdrop 目前**没有消费者** —— 但调用形状保留下来
 * 是必要的：它与 Melox 的 `PlayerPage`/`PageScaffold` 逐字同构，将来若要接上玻璃顶栏，
 * 只改 `TopAppBar` 那一处，不必动页面骨架。
 */
val LocalCuTopBarBackdrop = compositionLocalOf<LayerBackdrop?> { null }

/**
 * Melox `TopBarBackdrop` 的等价物：把顶栏可用的 backdrop 放进组合局部。
 *
 * @param backdrop 可采样的录制层；`null`（能力不足 / 无 backdrop）时顶栏保持纯色。
 */
@Composable
fun CuTopBarBackdrop(
    backdrop: LayerBackdrop? = null,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalCuTopBarBackdrop provides backdrop, content = content)
}

/**
 * 设置类页面的骨架 —— **Melox `ui/PlayerPage.kt` + `ui/component/CustomPageBackground.kt`
 * 的 `PageScaffold` 的等价物**（1.7.1 用户第 ③ 条「设置顶栏设计完全参考 Melox 的设置顶栏」）。
 *
 * ## Melox 那边到底是什么结构（先读源码，再照做）
 *
 * 用户说的"Melox 的设置顶栏"不是 `SettingsScreen.kt` 里的东西 —— 那个文件里**只有
 * `LazyColumn`**（它的签名收 `scrollBehavior` + `contentPadding` 两个参数就结束了）。
 * 顶栏在上一层 `PlayerPage`：
 *
 * ```kotlin
 * PageScaffold(topBar = {
 *     TopBarBackdrop {
 *         if (!isRootPage) {                    // ← 设置是**次级页**，走这支
 *             TopAppBar(title, scrollBehavior, navigationIcon, actions, bottomContent)
 *         } else if (useSmallTopAppBar) {
 *             SmallTopAppBar(...)               // ← 只有"根页 + 宽屏"才用小的
 *         } else {
 *             TopAppBar(...)
 *         }
 *     }
 * })
 * ```
 *
 * 也就是说：**设置页的顶栏是大标题可折叠顶栏**（`TopAppBar` + `MiuixScrollBehavior`），
 * 返回箭头在折叠后的那一行、标题在它下面单独一大行；往上滚时标题收起、只剩箭头的
 * 紧凑条。Melox 的截图（`screenshot/10.png`「主题设置」）就是这个形态：左上角 `<`
 * 在其一行，下面一整个大号「主题设置」。
 *
 * ## 我们 1.7.0 差在哪
 *
 * 1.7.0 的设置页用的是 `SmallTopAppBar`（固定 52dp、**不接受 scrollBehavior**）：
 * 标题永远居中一行，滚动时顶栏一动不动，内容从顶栏**下面**滑过而不是被顶栏盖住。
 * 三个可观察差异：
 *
 * | | Melox | 1.7.0 | 1.7.1 |
 * |---|---|---|---|
 * | 标题 | 大标题（`title1`）+ 折叠后的小标题 | 只有一行居中标题 | 同 Melox |
 * | 滚动行为 | 上滚折叠、下拉展开（`heightOffset` 走 nested scroll） | 固定不动 | 同 Melox |
 * | 内容与顶栏 | 列表 `contentPadding` 里带顶栏高度，折叠时**跟着缩短** → 内容从下面穿过 | `padding` 一次性给死 | 同 Melox |
 *
 * ## `TopBarBackdrop`
 *
 * Melox 顶栏外面包一层 `TopBarBackdrop`，它的唯一作用是 provide `LocalGlassTopBackdrop`
 * —— 顶栏内部（`GlassTopAppBar`）据此决定是否采样玻璃带。我们的顶栏是纯色
 * `TopAppBar`（用户 0.7.0「不用全局 glass」的口径），所以这里**照样包一层**，
 * 只是当前没有任何消费者：形状对齐，行为诚实。
 *
 * @param title 顶栏标题（折叠后显示在大标题位置之上）。
 * @param scrollBehavior 由调用点持有 —— Melox 也是页面持有，因为列表与顶栏必须共用同一个。
 * @param navigationIcon 返回按钮等。
 * @param actions 右侧动作。
 * @param snackbarHost 提示条宿主（设置页的「暂未开发」提示走它）。
 * @param backdrop 顶栏可采样的录制层（当前无消费者，见 [CuTopBarBackdrop]）。
 * @param content 页面内容；收到的是**含顶栏高度的 PaddingValues**（与 Melox 的
 *   `innerPadding` 同义）。
 */
@Composable
fun CuSettingsPageScaffold(
    title: String,
    scrollBehavior: ScrollBehavior,
    modifier: Modifier = Modifier,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    snackbarHost: @Composable () -> Unit = {},
    backdrop: LayerBackdrop? = null,
    containerColor: Color = MiuixTheme.colorScheme.background,
    // 0.1.21（NEXIO-UI-SPEC §3.4）：默认 28dp（Miuix 是 26dp）。
    // 与 [com.cufiles.ui.settings.CuSmallTitle] 的 28dp 起始位对齐 ⇒
    // 大标题 / 分组标题 / 行文字 三级左边界是一条竖线。
    titlePadding: Dp = CuTopBarTitlePadding,
    content: @Composable (PaddingValues) -> Unit,
) {
    // ── 0.1.23（用户第 ① 条）：顶栏**渐进模糊**（Nexio 同款）─────────────
    //
    // 用户原话：*「对于设置页和编辑网络存储界面的顶栏，都采用 Nexio 一样的模糊效果」*。
    //
    // ## 录制层：**只在玻璃真的可用时才分配**
    //
    // `rememberLayerBackdrop()` 本身只分配一个 `GraphicsLayer`（成本≈0），但真正挂在
    // 内容上的 `layerBackdrop` 会**每帧离屏录制**。设置页常驻、且是用户会长时间停留
    // 的页面，所以这里用 [isGlassFeatureEnabled] 先判能力：不支持 RuntimeShader /
    // 用户关掉 glass 时 `backdrop` 为 `null`，顶栏使用页面底色，
    // **一次录制都不发生**（与 `GlassDropdown.kt` 那条"稳态零开销"同一口径）。
    //
    // ## 为什么不用调用点传进来的 [backdrop]
    //
    // 那个参数是 Melox `TopBarBackdrop` 的同位物，语义是"顶栏**浮层**的 backdrop"，
    // 而这里要的是"**内容区**的 backdrop"（顶栏从下面采样）。两者不是同一个东西：
    // 前者由 `rememberCuGlassDropdownBackdrop` 管（只在有下拉展开时才录制），
    // 后者必须常驻（滚动时一直要采）。所以单独 remember 一份，互不干扰。
    val glassEnabled = isGlassFeatureEnabled()
    val topBarBackdrop = if (glassEnabled) {
        // 底色必须等于本页容器色，否则采出来的顶栏比页面亮一档（1.7.1 的原始事故）。
        rememberLayerBackdrop(backgroundColor = containerColor)
    } else {
        null
    }
    // 糊带的**淡入**：静止时 alpha = 0（顶栏区域原样露出页面底，与改前逐像素一致），
    // 内容开始滚过顶栏才淡入。取 `Motion.StateChange`（200ms）—— 与顶栏折叠
    // 是同一档时长，读起来是"滚起来了，顶栏材质跟着出现"，而不是"闪一下出现"。
    // 阈值 10dp ⇒ px（`heightOffset` 是 px）。`density` 只在这里读一次。
    val density = androidx.compose.ui.platform.LocalDensity.current
    val materialThresholdPx = with(density) { CuTopBarMaterialThresholdDp.dp.toPx() }
    val scrolled by remember(scrollBehavior, materialThresholdPx) {
        derivedStateOf {
            scrollBehavior.state.heightOffset < -materialThresholdPx
        }
    }
    val blurReveal by animateFloatAsState(
        targetValue = if (scrolled) 1f else 0f,
        animationSpec = Motion.stateChange(),
        label = "settingsTopBarBlurReveal",
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = containerColor,
        snackbarHost = snackbarHost,
        topBar = {
            CuTopBarBackdrop(backdrop = backdrop) {
                // Melox `!isRootPage` 那一支：标准可折叠 `TopAppBar`。
                // 1. 先铺**渐进模糊带**（在顶栏内容之下，高度 = 状态栏 + 72 − 8，Nexio 同款）。
                // 2. 顶栏自己**透明**（`color = Color.Transparent`）—— 否则那条实色会把
                //    刚铺好的糊带完全盖住，等于没做。
                Box(modifier = Modifier.fillMaxWidth()) {
                    CuProgressiveBlurTopBar(
                        backdrop = topBarBackdrop,
                        fallbackColor = containerColor,
                        reveal = blurReveal,
                    )
                    top.yukonga.miuix.kmp.basic.TopAppBar(
                        title = title,
                        scrollBehavior = scrollBehavior,
                        navigationIcon = navigationIcon,
                        actions = actions,
                        // 0.1.21（NEXIO-UI-SPEC §3.4）：标题水平内边距 26 → **28dp**。
                        // 参考项目刻意偏离 Miuix 的 26dp，取 28 —— 与 `CuSmallTitle` 的
                        // 28dp 起始位（卡片 12 + 行内 16）落在同一条竖线上，所以
                        // "大标题 / 分组标题 / 行文字"三级左边界是一条线。
                        titlePadding = titlePadding,
                        // ── 1.7.2（用户第 ① 条）：顶栏必须与页面底色**同色** ──────────
                        //
                        // 用户原话：「设置页**顶栏区域与下方背景有差异**，统一」。
                        //
                        // ## 改前的实测（1080×2400，`screencap` 逐点采样）
                        //
                        // | 位置 | 实测 RGB | 对应令牌 |
                        // |---|---|---|
                        // | 顶栏区（y=40..280，x=1070 与 x=540） | **(255,255,255)** | `MiuixTheme.colorScheme.surface` |
                        // | 下方页面底（y=300..900，卡片外的 x=8 / x=1072） | **(242,243,245)** | `MiuixTheme.colorScheme.background` |
                        //
                        // 分界线在 `y≈283`（折叠态）/ `y≈405`（展开态）—— 也就是
                        // **顶栏那条白，与它下面的灰，一眼就能分出来**。
                        //
                        // ## 根因：`TopAppBar` 的 `color` 默认是 `surface`，而本页容器是 `background`
                        //
                        // `Scaffold(containerColor = containerColor)` 这里传的是
                        // `MiuixTheme.colorScheme.background`（见上面的默认参数），
                        // 但 `TopAppBar` **没有传 `color`** ⇒ 走库的默认 `surface`。
                        // 本工程这两个令牌**不是同一个值**：
                        //
                        // ```
                        // background = #F2F3F5   （设置页 / 浏览器的页面底）
                        // surface    = #FFFFFF   （卡片、浅色玻璃面）
                        // ```
                        //
                        // 所以"顶栏一条白 + 下面一片灰"不是设计，是两个默认值没对齐。
                        //
                        // ## 为什么是 `containerColor` 而不是写死 `background`
                        //
                        // 这个骨架函数是通用的（设置页当前是唯一调用点，但签名允许别的页面
                        // 用它并传自己的容器色）。顶栏要跟的是**这一页真正铺在内容后面的颜色**
                        // —— 那正是 `containerColor` 参数。写死 `background` 会在第二个调用点
                        // 传了别的容器色时重新制造同一个 bug。
                        //
                        // 这与 1.7.1 `rememberCuGlassDropdownBackdrop(containerColor = …)`
                        // 那条修法是**同一个口径**（见 `GlassDropdown.kt` 的长注释：
                        // 录制层底色必须等于页面底色，否则展开浮层时整页换色）。
                        // 现在顶栏、录制层、`Scaffold` 三者是同一个令牌，下拉展开时
                        // 顶栏那条也不会再和采样区出现色差。
                        //
                        // ## 关于页为什么不受影响
                        //
                        // `AboutScreen` **显式**传了 `color = Color.Transparent`（它要让
                        // `AboutEffectBackground` 的光效从屏幕最上方开始铺）。那是另一条
                        // 有意的取值，不该被这里的统一动作覆盖 —— 所以本文件只改
                        // `CuSettingsPageScaffold` 的这一处，不动 `AboutScreen` 的顶栏。
                        //
                        // ── 0.1.23 用户第 ① 条：这里从 `containerColor` 改成**透明** ────
                        //
                        // 改成渐进模糊之后，顶栏底色不能再由 `TopAppBar` 自己铺：
                        // 它是一块**不透明的实色**，会把刚铺好的糊带整块盖掉。
                        // 透明之后，糊带（静止时 alpha=0 ⇒ 页面底 `background`；
                        // 滚动时 alpha=1 ⇒ 仅模糊）成为顶栏区域**唯一**的背景，
                        // 与 1.7.2 定下的"顶栏与页面底色同色"**不冲突**：
                        // 静止时露出的正是 `containerColor`，一个像素都没变。
                        color = Color.Transparent,
                    )
                }
            }
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                // ── 顶栏糊带的**采样源**（NEXIO-UI-SPEC §5.5 第 3 条）────────────
                //
                // 录制层必须挂在**内容区**、且**不能包含顶栏自己** —— 否则玻璃采到
                // 自己，边缘会出现一圈鬼影。这里挂的就是内容 `Box`，而顶栏是它的
                // **兄弟节点**（`Scaffold` 的 topBar 槽），天然不在录制范围内。
                //
                // `topBarBackdrop == null`（能力不足 / 用户关掉）时**原样返回** ⇒
                // 稳态零开销（连 modifier 都不在树上），与 `GlassDropdown` 同一条纪律。
                //
                // ⚠️ **不能常驻挂**：`layerBackdrop` 会**每一帧离屏录制**一遍内容区。
                // 设置页是用户会长停的页面，常驻录制等于平白多一次全屏离屏渲染。
                // 所以只在"糊带真的开始出现"之后才挂（`blurReveal > 0` 即滚动已过 10dp）；
                // 滚回顶部、糊带淡完（`blurReveal` 回到 0）后自动摘掉。
                //
                // 首帧安全性：`blurReveal` 从 0 起、200ms 才到 1，而录制在挂上的**当帧**
                // 就已经完成（`layerBackdrop` 的 draw 在内容绘制里），所以糊带**可见时**
                // 采到的一定是真实内容，不会闪一帧空白。
                .then(
                    if (topBarBackdrop != null && blurReveal > 0f) {
                        Modifier.layerBackdrop(topBarBackdrop)
                    } else {
                        Modifier
                    },
                ),
        ) {
            content(padding)
        }
    }
}

/**
 * 过卷（overscroll）联动顶栏 —— Melox `ui/component/TopBarScrollContent.kt:100-110` 的逐字移植。
 *
 * ## 为什么不能直接用库里的 `Modifier.overScrollVertical()`
 *
 * `miuix-ui 0.9.5-rc03` 的 `overScrollVertical` 只有两个参数
 * （`onOffsetChanged: ((Float) -> Unit)?` / `isEnabled`），**不认识 `ScrollBehavior`**：
 *
 * ```kotlin
 * fun Modifier.overScrollVertical(
 *     onOffsetChanged: ((Float) -> Unit)? = null,
 *     isEnabled: () -> Boolean = { true },
 * ): Modifier
 * ```
 *
 * 顶栏折叠需要的是"把过卷位移写进 `TopAppBarState.overscrollOffset`"这一步 ——
 * 库留了回调口子，Melox 就是在自己的 wrapper 里把它接上的：
 *
 * ```kotlin
 * val state = scrollBehavior?.state
 * val onOffsetChanged = remember(state) { state?.let { { it.overscrollOffset = it } } }
 * return miuixOverScrollVertical(onOffsetChanged = onOffsetChanged, isEnabled = isEnabled)
 * ```
 *
 * 不接这一步的后果是：下拉到顶再继续拉时，顶栏不会跟着"露出来一点"
 * （Melox 的观感是顶栏随过卷一起长出来），而我们只是内容回弹。
 *
 * @param scrollBehavior 与本页列表 / 顶栏共用的那一个。
 */
@Composable
fun Modifier.cuOverScrollVertical(
    scrollBehavior: ScrollBehavior?,
    isEnabled: () -> Boolean = { true },
): Modifier {
    val state = scrollBehavior?.state
    val onOffsetChanged: ((Float) -> Unit)? = remember(state) {
        state?.let { s -> { offset: Float -> s.overscrollOffset = offset } }
    }
    return this.overScrollVertical(
        onOffsetChanged = onOffsetChanged,
        isEnabled = isEnabled,
    )
}

/**
 * 顶栏标题的水平内边距：**28dp**（Miuix 原生 26dp，参考项目刻意偏离到 28）。
 *
 * ## 为什么是 28 而不是抄参考项目给的数
 *
 * 这一条**与 `CuSmallTitle` 是同一套推导**，不是两个独立的取值：
 *
 * ```
 * 卡片外边距 12dp  +  preference 行内边距 16dp  =  28dp
 * ```
 *
 * 三者（大标题 / 分组标题 / 行文字）落在同一条竖线上，左边界才是"一条线"，
 * 而不是"标题比卡片文字靠左 2dp"这种几乎看不出、但整页都存在的错位。
 *
 * 参考项目 `NexioUI` 的 `TopAppBarDefaults.TitlePadding = 28.dp` 恰好也是 28 ——
 * 但那是它自己的上下文算出来的；这里给出上面的推导，是为了**将来若改了卡片
 * 外边距或行内边距，28 要跟着改**，而不是把它当成一个可以随便抄的魔数。
 */
val CuTopBarTitlePadding = 28.dp

/**
 * 顶栏**材质（渐进模糊）出现**的滚动阈值：**10dp**。
 *
 * 出处 `NexioUI/.../topbarmaterial/TopBarMaterial.kt:21` —— NEXIO-UI-SPEC §3.4 把它记作
 * 「全站唯一阈值：内容滚过 **10.dp** 出现材质」。
 *
 * 为什么不是 0：滚动刚开始那几像素里，内容还完全在顶栏下面，糊带在这个位置
 * 采到的是纯页面底 —— 提前出现等于"什么都没有却先糊了一层"，观感上是一次
 * 无来由的提亮。10dp 之后，被糊的是**确实已经滚进顶栏的内容**。
 */
// 注意类型是 **Float（px）** 而不是 Dp：`heightOffset` 本身是 px，
// 与 Dp 直接比较会编译不过（且就算能编，也会漏掉 density 换算 —— 那才是"阈值在
// 高密度屏上偏小"的来源）。由调用点在 `density` 作用域里换算一次。
private const val CuTopBarMaterialThresholdDp = 10f
