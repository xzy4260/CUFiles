package com.cufiles.ui.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import top.yukonga.miuix.kmp.preference.WindowDropdownPreference
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDropdownPreference
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.preference.OverlayDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 设置页「点开有选项」那一行的**玻璃浮层**版本（1.4.0 用户第 ① 条返工）。
 *
 * ## 用户到底在骂什么
 *
 * > **那个点击选项后弹出的悬浮面板他妈效仿了吗**
 *
 * 上一版设置页用的是 miuix-preference 自带的 `OverlayDropdownPreference` —— 一个
 * **普通弹层**：从屏幕底部/中央升起一块实心面板、带暗色遮罩、没有背景采样。
 * Melox 用的是它自己封装的 `GlassDropdownPreference`：一块**从触发项的"当前值"文本
 * 位置长出来**的玻璃面板，面板背后是页面本身被实时模糊采样的样子。
 *
 * 所以这一版不再手写动画，而是**直接用同一个上游组件**。
 *
 * ## 上游到底有没有这个组件（先查，不猜）
 *
 * 有。`miuix-glass:0.9.5-rc03`（本工程 `gradle/libs.versions.toml` 的 `miuix` 版本，
 * 落在 `gradle/local-repo/top/yukonga/miuix/kmp/miuix-glass-android/0.9.5-rc03/`）的
 * classes.jar 里 `top/yukonga/miuix/kmp/glass/GlassDropdownPreferenceKt` 存在，
 * 逐参数 javap 核对过：
 *
 * ```text
 * javap -p .../top/yukonga/miuix/kmp/glass/GlassDropdownPreferenceKt.class
 *   public static final void GlassDropdownPreference(
 *     Function1<Integer,Unit> onSelectedIndexChange, List<String> items, int selectedIndex,
 *     String title, Backdrop backdrop, Modifier modifier, boolean enabled, boolean showValue,
 *     boolean renderInRootScaffold, BasicComponentColors titleColor, String summary,
 *     BasicComponentColors summaryColor, Function2 startAction, Function2 bottomAction,
 *     PaddingValues insideMargin, GlassPopupSizing sizing, GlassPopupVisuals visuals,
 *     Function1<Boolean,Unit> onExpandedChange, ...)
 * ```
 *
 * **没有 vendored 差异**：Melox 的 `GlassDropdownPreference.kt`（194 行）只多了
 * `itemEnabled` / `itemIcons` / `itemSummaries` 三个可选参数（四个下拉都用不到图标与
 * 禁用项），其余参数名与语义逐字同上游。因此本轮**用上游、不 fork**，避免
 * "我们自己抄一遍、下一轮跟着库漂移"。
 *
 * ## 玻璃浮层的四个"必须像 Melox"的点，分别由谁保证
 *
 * | 要点 | 由谁保证 | javap 核对点 |
 * |---|---|---|
 * | 浮层**从触发项位置**长出 | 上游 `rememberGlassPopupAnchor()` + 行尾 `glassPopupAnchorValue(anchor, trackBounds)` 采样 `dropdownValueBounds` | `GlassDropdownPreferenceKt` 对 `GlassPopupAnchor.getDropdownValueBounds` 与 `GlassTransformPopupKt.glassPopupAnchorValue` 的引用 |
 * | 玻璃材质（背后内容模糊透出） | 上游 `GlassPopupSurfaceKt.GlassPopupSurface(backdrop = …)` | 传进去的 `backdrop` 是本文件 [CuGlassDropdownBackdrop] 的录制层 |
 * | squircle 形状 | 上游 `GlassPopupDefaults.shape(cornerRadius)` → `material.GlassShape` | 由 `GlassPopupVisuals.style` 决定，本文件**不覆写** `style` |
 * | 展开/收起有过渡（几何 / 位置 / 淡出 / 清晰度四条通道） | 上游 `GlassDropdownPopupKt` 的 `geometryProgress` / `positionProgress` / `fadeProgress` / `sharpnessProgress`，弹簧走 `GlassMotion.arcBounds/arcPosition/arcFade/arcBlur` | 这四个函数名在 `GlassDropdownPopupKt` 里逐一存在 |
 *
 * ## 触发项**不是玻璃按钮**
 *
 * 用户明确要求"不要按钮"。触发项仍是 **`BasicComponent` 普通列表行**
 * （`GlassDropdownPreference` 内部就是 `BasicComponent` + `DropdownArrowEndAction`），
 * 没有圆形按压遮罩、没有玻璃圆底。它和 0.8.0 顶栏那枚"自绘裸图标按钮"是两回事：
 * 那一枚是按钮，这一行是列表项。
 *
 * ## backdrop 从哪来（本文件自己写的部分只有这个"按需录制层"）
 *
 * 上游组件要一个 `Backdrop`。Melox 给的是它页面级的 `LocalBottomSheetBlurBackdrop`
 * （`ui/component/MiuixBlur.kt` 的 `rememberBlurBackdrop()`），并用
 * `TrackRootOverlayBackdrop` + `captureRootOverlayBackdrop` 做到**只在浮层展开的那几帧录制**。
 *
 * 本工程同一套机制在 `ui/glass/GlassMenu.kt`（三点面板）里已经存在
 * （`CuGlassMenuBackdropHost` + `Modifier.cuGlassMenuBackdrop`）。这里给它一个
 * **同构但独立**的实现（[CuGlassDropdownBackdrop] + [Modifier.cuGlassDropdownBackdrop]），原因：
 * - 设置页与浏览器页是两个 Scaffold，各自的录制层必须挂在自己的内容区上
 *   （挂错位置 → 浮层采样不到，或采到自己出现鬼影）；
 * - 一个 host 被同一页的**多个**下拉共享，同一时刻只会有一个展开，
 *   所以用引用计数而不是布尔量（见下）。
 *
 * 录制层挂在 `Scaffold` 的 **content**（列表）上，而不是整屏：
 * 浮层由 `PopupLayout(renderInRootScaffold = true)` 画在 Scaffold 的 Popup 槽
 * （`ScaffoldLayoutContent.Popup`，绘制顺序在 content **之后**），因此 content 先录、
 * 浮层后画 —— 既采得到页面，也不会采到自己。
 *
 * 顶栏那 56dp 不在录制区里：`rememberLayerBackdrop(backgroundColor = surface)` 会在
 * 录制那一遍先铺一层 `surface`，于是浮层顶部若压到顶栏，采到的是顶栏同一色，
 * 不会出现"更亮一圈"的鬼影（与 `GlassMenu.kt` 里那条注释同一个理由）。
 *
 * ## 退化
 *
 * 设备不支持 RuntimeShader / 用户关掉 glass / 页面没提供宿主时，
 * [CuGlassDropdownPreference] 自动退回**上一版那个** `OverlayDropdownPreference`：
 * 功能一项不少，只是没有玻璃浮层。
 */

/**
 * 设置页（以及同构页面）的**按需录制** backdrop。
 *
 * 引用计数用 `mutableStateMapOf`：谁展开谁 `acquire(锚点)`，收起（退场结束）再 `release`。
 * [isActive] 读的是那张快照表的尺寸，因此在组合里读它会**登记依赖**，
 * 挂/摘 `Modifier.layerBackdrop` 会驱动重组 —— 这正是"稳态零开销"能成立的前提。
 *
 * 为什么不是布尔量：同一页有四个下拉，用户完全可能"关掉主题、立刻点开语言"。
 * 布尔量会在那一刻被前一个的 `release` 关掉，后一个的浮层就采到空白，表现为
 * 玻璃突然变成一块纯色。计数天然正确。
 */
@Stable
class CuGlassDropdownBackdrop internal constructor(
    /** 录制目标（`rememberLayerBackdrop` 分配）。 */
    val backdrop: LayerBackdrop,
) {

    /** 当前登记要录制的下拉键集合（同一键重复 acquire 幂等）。 */
    private val consumers = mutableStateMapOf<Any, Unit>()

    /** 现在是否需要录制（驱动页面挂/摘 `layerBackdrop`）。 */
    val isActive: Boolean
        get() = consumers.isNotEmpty()

    /** 开始录制。**幂等**。 */
    fun acquire(key: Any) {
        consumers[key] = Unit
    }

    /** 结束录制。**幂等**。 */
    fun release(key: Any) {
        consumers.remove(key)
    }
}

/**
 * 记住一份"按需录制"的 backdrop；能力不足或用户关掉时返回 `null`（下拉自动退化）。
 *
 * ## `containerColor` 必须传**页面自己的容器色**（1.7.1 用户第 ② 条）
 *
 * 用户原话：
 *
 * > 「设置里点击选项弹出悬浮面板时**背景不一致**，修复」
 *
 * ### 复现（1.7.0 实测，像素级）
 *
 * 在设置页点「语言」展开浮层，同一帧前后取同一批像素：
 *
 * | 采样点 | 收起（正常） | 展开 | 差 |
 * |---|---|---|---|
 * | 页面底（卡片之间的缝，x=15） | **(242,243,245)** | **(255,255,255)** | 整页底色被换掉 |
 * | 卡片内部（x=120） | (255,255,255) | (236,236,236) | 浮层的阴影晕染（正常） |
 *
 * 也就是说：**只要浮层展开，整页的背景就从 `background` 令牌的 (242,243,245)
 * 变成纯白 (255,255,255)**，收起后又变回去。这就是"背景不一致"。
 *
 * ### 根因：录制层的 `backgroundColor` 用了 `surface`，而页面容器是 `background`
 *
 * `rememberLayerBackdrop(backgroundColor = …)` 的这层底色是画在**录制层内部**的
 * （`onDrawUnderlay` / 默认录制块先 `drawRect` 再画内容），因此录制层是**不透明**的：
 * 内容里透明的地方，画出来看到的就是这层底色，而不再透出页面自己的
 * `Scaffold(containerColor = …)`。
 *
 * 1.7.0 传的是 `MiuixTheme.colorScheme.surface`（本工程 = `#FFFFFF`），
 * 但设置页的容器色是 `colors.background`（本工程 = `#F2F3F5`）—— 两者**不是同一个颜色**。
 * 于是"展开浮层"这个动作顺带把整页底色从灰白换成了纯白。
 *
 * > 为什么 Melox 没有这个问题：Melox 的页面容器色就是 `MiuixTheme.colorScheme.surface`
 * > （`PageScaffold` 里 `containerColor = if (surfaceColor.alpha == 1f) Color.Unspecified else surfaceColor`，
 * > 而 `PageWallpaper` 铺的也是 `surface`），所以它传 `surface` 当底色**恰好**等于页面底色，
 * > 像素上完全一致。我们照抄了颜色、没照抄"它等于页面底色"这个前提 —— 这是本轮要修的偏差。
 *
 * ### 修法：底色必须是**这一页真正铺在内容后面的那个颜色**
 *
 * 默认参数保留 `surface`（浏览器页的容器色就是它，行为不变），设置页显式传
 * `colors.background`。修完效果（实测）：展开与收起时 x=15 都是 (242,243,245)，
 * 逐点相等 —— 浮层不再改变页面底色。
 *
 * ### 为什么不需要再铺第二条"顶栏色"
 *
 * 浮层的锚点是**触发行里那段值文本**（`glassPopupAnchorValue`），永远落在内容区里，
 * 因此浮层矩形不会越到顶栏那条上去 —— 录制区（内容区）刚好覆盖它能采到的全部像素。
 *
 * @param containerColor 这一页 `Scaffold(containerColor = …)` 用的那个颜色。
 */
@Composable
fun rememberCuGlassDropdownBackdrop(
    containerColor: Color = MiuixTheme.colorScheme.surface,
): CuGlassDropdownBackdrop? {
    if (!isGlassFeatureEnabled()) return null
    val backdrop = rememberLayerBackdrop(backgroundColor = containerColor)
    return remember(backdrop) { CuGlassDropdownBackdrop(backdrop) }
}

/**
 * 一行下拉**走不走玻璃浮层**的纯函数判据。
 *
 * 两个条件必须同时成立，拆成纯函数是为了能被 JVM 单测钉住（`GlassDropdownTest`）：
 *
 * | 条件 | 不成立时 |
 * |---|---|
 * | 设备支持 RuntimeShader（SDK≥33）∧ 用户没关 glass | 库里那张 AGSL 采样根本跑不了，浮层会退化成一块纯色 —— 不如干脆用原生弹层 |
 * | 页面提供了录制宿主（[CuGlassDropdownBackdrop] 非 null） | 没有 backdrop，`GlassPopupSurface` 会走"不透明填充"分支，看起来像 1.3.0 那块实心弹层，但还多了一次录制开销 |
 *
 * `capability` 由 [isGlassFeatureEnabled] 给（能力 ∧ 偏好），`hasHost` 是
 * `backdropHost != null`。两者分开传，测试才能分别覆盖。
 */
fun glassDropdownAvailable(hasHost: Boolean, capability: Boolean): Boolean =
    hasHost && capability

/**
 * 把"按需录制"的 backdrop 挂到页面的**内容区**上（`Modifier.layerBackdrop`）。
 *
 * `host == null` 或当前没有下拉展开时**原样返回**，所以调用点不需要写 `if`，
 * 也不会因为"忘了挂"而少一层录制。
 */
@Composable
fun Modifier.cuGlassDropdownBackdrop(host: CuGlassDropdownBackdrop?): Modifier {
    if (host == null) return this
    if (!host.isActive) return this
    return this.layerBackdrop(host.backdrop)
}

/**
 * 浮层收起后，**等退场动画走完**再摘录制层的等待时长。
 *
 * 上游收起走 `GlassMotion.arcBounds(false)` 一类弹簧，视觉上 ~400ms 落定；
 * 给 600ms 是为了让最后一帧模糊仍有素材。**只在用户真的点过下拉之后**发生一次，
 * 不是常驻开销（与 `GlassMenu.kt` 的 `BackdropReleaseDelayMillis` 同一条口径）。
 */
private const val DropdownBackdropReleaseDelayMillis = 600L

/**
 * 一行「点开有选项」的设置项 —— **Melox `OverlayDropdownPreference` 的等价物**。
 *
 * 两种形态二选一，调用点无感：
 * - **glass 可用**（设备支持 RuntimeShader ∧ 用户没关 ∧ 页面提供了 [backdropHost]）
 *   → 上游 [GlassDropdownPreference]：玻璃浮层从本行右侧的值文本位置长出，
 *     背后内容被实时模糊采样透出；
 * - **否则** → Miuix 原生 [OverlayDropdownPreference]（1.3.0 的观感与行为）。
 *
 * @param items 选项文案（顺序即索引）。
 * @param selectedIndex 当前选中项。
 * @param title 行标题。
 * @param summary 行下方的说明文字（可选）。
 * @param backdropHost 页面级按需录制层；`null` 直接走退化路径。
 * @param modifier 行修饰符。
 * @param enabled 是否可点。
 * @param onSelectedIndexChange 选中回调（索引语义与 [items] 对齐）。
 */
@Composable
fun CuGlassDropdownPreference(
    items: List<String>,
    selectedIndex: Int,
    title: String,
    onSelectedIndexChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    backdropHost: CuGlassDropdownBackdrop? = null,
    enabled: Boolean = true,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    inWindow: Boolean = false,
    destructive: Boolean = false,
) {
    val titleColor = if (destructive) BasicComponentDefaults.titleColor(color = MiuixTheme.colorScheme.error)
        else BasicComponentDefaults.titleColor()
    val summaryColor = if (destructive) BasicComponentDefaults.summaryColor(color = MiuixTheme.colorScheme.error)
        else BasicComponentDefaults.summaryColor()
    // 走哪条路径由**同一个纯函数**判据决定（见 [glassDropdownAvailable]）：
    // 测试钉住的那条判据就是这里真正在用的那一条，不存在"测试测 A、生产走 B"。
    if (!glassDropdownAvailable(hasHost = backdropHost != null, capability = isGlassFeatureEnabled())) {
        // 能力/偏好/宿主任一不成立 → 退回上一版那个普通弹层（功能不变，只是没有玻璃）。
        if (inWindow) {
            WindowDropdownPreference(items = items, selectedIndex = selectedIndex, title = title,
                modifier = modifier, summary = summary, enabled = enabled, onExpandedChange = onExpandedChange,
                onSelectedIndexChange = onSelectedIndexChange)
            return
        }
        OverlayDropdownPreference(
            items = items,
            selectedIndex = selectedIndex,
            title = title,
            titleColor = titleColor,
            summaryColor = summaryColor,
            modifier = modifier,
            summary = summary,
            enabled = enabled,
            onExpandedChange = onExpandedChange,
            onSelectedIndexChange = onSelectedIndexChange,
        )
        return
    }

    // 走到这里判据已保证 host 非空（Kotlin 不做智能转型：它是可空参数）。
    val host = backdropHost ?: return


    // 每个下拉一份自己的登记键：同一页共享一个录制层，但各自登记（见类注释的计数理由）。
    val key = remember { Any() }
    var expanded by remember { mutableStateOf(false) }
    val latestHost by rememberUpdatedState(host)

    // 收起后**不要立刻摘录制层**：浮层的退场动画还要采样。等它走完再摘。
    LaunchedEffect(expanded, key) {
        if (expanded) return@LaunchedEffect
        delay(DropdownBackdropReleaseDelayMillis)
        latestHost.release(key)
    }
    DisposableEffect(key) {
        onDispose { latestHost.release(key) }
    }

    GlassDropdownPreference(
        items = items,
        selectedIndex = selectedIndex,
        title = title,
        titleColor = titleColor,
        summaryColor = summaryColor,
        modifier = modifier,
        summary = summary,
        enabled = enabled,
        backdrop = host.backdrop,
        // 一展开就登记录制：`onExpandedChange` 跑在重组之前，因此"开始录制"与
        // "浮层出现"落在同一帧，展开的第一帧就能采到真实画面（不会闪一下平铺底色）。
        onExpandedChange = { next ->
            expanded = next
            if (next) latestHost.acquire(key)
            onExpandedChange?.invoke(next)
        },
        // 浮层画在 Scaffold 的 Popup 槽（`MiuixPopupHost` / root popup states）里：
        // 那一层在全屏坐标上、绘制顺序最上，浮层才不会被 LazyColumn 裁掉。
        // 与 Melox 的 `renderInRootScaffold = true` 逐字一致。
        renderInRootScaffold = !inWindow,
        // 尺寸与 Melox 逐字同：库默认 `GlassPopupSizing`（minWidth 200dp / maxWidth 288dp /
        // maxHeight = `GlassPopupDefaults.MaxHeight` / safeMargin），我们只显式钉住高度上限。
        sizing = GlassPopupSizing(maxHeight = GlassPopupDefaults.MaxHeight),
        // 兜底色换成主题令牌：库默认在非动态取色下会落到 `Color.White` / `0xFF2C2C2C`
        // 两个字面色值（`GlassPopupDefaults.containerColor` 里的常量），那样纯黑模式下
        // 浮层会比卡片亮一档。材质 / 描边 / 阴影 / 形状（squircle）**全部走库默认** ——
        // 改一个值就不像 Melox 了。
        visuals = GlassPopupDefaults.visuals(containerColor = floatContainerToken()),
        onSelectedIndexChange = onSelectedIndexChange,
    )
}

/**
 * 浮层兜底色：一律取主题令牌。
 *
 * 单独抽成一个 `@Composable` 是为了让"这里只允许一个颜色来源"这件事在调用点一眼可见
 * （本文件除 glass 内部之外零字面色值）。
 */
@Composable
private fun floatContainerToken(): Color = MiuixTheme.colorScheme.surfaceContainer
