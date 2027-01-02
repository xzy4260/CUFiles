package com.cufiles.ui.glass

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.DropdownEntry
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassMotion
import top.yukonga.miuix.kmp.glass.GlassPopupAnchor
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.glass.GlassPopupItem
import top.yukonga.miuix.kmp.glass.GlassPopupSizing
import top.yukonga.miuix.kmp.glass.GlassSecondaryPopup
import top.yukonga.miuix.kmp.glass.GlassTopAppBarDefaults
import top.yukonga.miuix.kmp.glass.GlassTransformPopup
import top.yukonga.miuix.kmp.glass.glassPopupAnchor
import top.yukonga.miuix.kmp.glass.glassPopupAnchorContent
import top.yukonga.miuix.kmp.glass.rememberGlassPopupAnchor
import top.yukonga.miuix.kmp.menu.OverlayIconDropdownMenu
import top.yukonga.miuix.kmp.theme.LocalContentColor
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.SinkFeedback
import top.yukonga.miuix.kmp.utils.pressable

/**
 * 右上角「更多操作」三点按钮 —— **Miuix `GlassIconDropdownMenu` 版**（Melox 同款）。
 *
 * ## 为什么是"用库组件"而不是"照着做动画"
 *
 * 用户第 2 条：*「右上角那个按钮还是单独用跟 Melox 那个控件一样的效果」*。
 * Melox 那个控件的整条调用链是：
 *
 * ```
 * MusicSortButton（只有一行 Icon(Tune)）
 *   → OverlayIconDropdownMenu（纯转发）
 *   → GlassMenuHost（内部建 GlassIconButton + 把面板登记到 root 层）
 *   → top.yukonga.miuix.kmp.glass.GlassIconDropdownMenu
 * ```
 *
 * **Melox 自己没写一行动画**：面板"从按钮矩形长出来、图标被复制一份放大搬进面板、
 * 50px 模糊、80ms 溶解、`folmeSpring(0.95f, 0.35f)`"全部在库里
 * （`GlassIconDropdownMenu` → `GlassTransformPopup` 的 `renderAnchorContent`）。
 * 所以"一样"的唯一正解是**直接用同一个组件**，而不是在我们这边的弹出层上模仿参数。
 *
 * ## 与 Melox 的一处源码级差异（必须写清楚，不能假装一样）
 *
 * 上游 `miuix-glass 0.9.5-rc03` 的 `GlassIconButton` **没有按压变淡**：
 * `GlassTopAppBarDefaults.PressedContentAlpha = 0.6f` 这个**常量**在
 * `GlassTopAppBarDefaults` 里公开存在，但上游 `GlassIconButton` 内部**没有**用它
 * （整个类里没有任何 `collectIsPressedAsState`）。"按下时内容 alpha → 0.6"是 Melox
 * **fork** 出来的 `com.melox.player.ui.glass.GlassIconButton` 自己加的逻辑：
 *
 * ```kotlin
 * // Melox fork，GlassIconButton.kt:73 / 171 / 249
 * val pressed by interactionSource.collectIsPressedAsState()
 * val contentAlpha = pressTransition.animateFloat(
 *     transitionSpec = { if (targetState) GlassMotion.pressDown() else GlassMotion.pressUp() },
 * ) { down -> if (down) GlassTopAppBarDefaults.PressedContentAlpha else 1f }
 * ```
 *
 * 我们不能 fork 库，所以在这里**补上同一条**：外层用 [observePress] 旁听按压
 * （`PointerEventPass.Initial` + **不消费**，因此不影响按钮自己的点击/无障碍），
 * 用**同两个公开符号**（`GlassMotion.pressDown()/pressUp()` 与
 * `GlassTopAppBarDefaults.PressedContentAlpha`）驱动内容 alpha。
 * 数值与弹簧都和 Melox fork 同源，不是"看起来差不多"。
 *
 * ## 0.8.0：触发按钮改为**自绘**，只留图标、无圆形遮罩
 *
 * 用户原话：*「右上角那个按钮不要带圆形遮罩，可以修改其组件」*。
 *
 * 上游 `GlassIconButton` 的圆底**无法通过参数关掉**（逐行核实 `GlassButtonSurface`）：
 * `fill` / `stroke` / `shadow` 三个参数只能擦掉**静态**的圆底与边缘光，而按压时那枚
 * `MiuixIndication(buttonPressedOverlay())` 外面还套着 `.clip(shape)`，它由组件内部
 * 自建的 `MutableInteractionSource` 驱动、**不接受外部替换** —— 按下就会闪出一枚
 * 圆形遮罩。因此本轮改成自绘触发按钮（`pressable(SinkFeedback)` + `clickable`），
 * 面板仍由**同一个** `GlassIconDropdownMenu` 提供。
 *
 * **不能退化的两条能力**（这是方案 B 成立的前提，已在 [CuGlassMenuButton] 里逐条标注）：
 * `glassPopupAnchor` 挂在最外层 → 面板仍从按钮矩形长出；`glassPopupAnchorContent`
 * 挂在图标层 → `GlassTransformPopup` 仍把图标复制放大搬进面板。
 * 详见 `docs/T2-BROWSER-080.md` §1。
 *
 * ## 为什么面板要登记到 root 层（[LocalCuGlassMenus]）
 *
 * `GlassIconDropdownMenu` 是 `BoxScope` 扩展，且按 **window 坐标**绝对定位
 * （`placeGlassPopup` + `Modifier.layout` 平移）。若把它放在顶栏那条 `Row` 里，
 * 宿主只有 56dp 高，面板会被裁在顶栏矩形内。Melox 的解法是把面板登记进
 * `Scaffold` 的 `popupHost`（整屏、绘制顺序最上面），这里照抄同一个结构。
 *
 * ## 退化
 *
 * 没有宿主 / 设备不支持 RuntimeShader / 用户关掉 glass 时，自动退回 Miuix 原生
 * `OverlayIconDropdownMenu`：五项功能一项不少，只是没有玻璃形变。
 */

/**
 * 一份登记到 root 层的三点面板。
 *
 * 字段都是取值函数而不是快照值，是为了让**注册方**（顶栏按钮）继续持有真值源：
 * 面板自己不改状态，只读"现在展开吗 / 还在退场吗"来决定要不要渲染。
 */
@Stable
class CuGlassMenuEntry internal constructor(
    /** 按钮锚点（几何 + 收起态外观）。 */
    internal val anchor: GlassPopupAnchor,
    /** 面板是否仍需渲染（展开中；退场期间由库自己维持可见性）。 */
    internal val isPresent: () -> Boolean,
    /** 请求关闭。 */
    internal val dismiss: () -> Unit,
    /** 实际渲染（在 root 层的整屏 `BoxScope` 里调用）。 */
    internal val render: @Composable BoxScope.() -> Unit,
)

/**
 * 三点面板的 root 层登记表。
 *
 * `null`（默认）表示**当前没有宿主** —— 此时 [CuGlassTopBarMenu] 退回原生弹出层。
 * 刻意不用 Melox 的 `error(...)`：CuFiles 的 `WelcomeScreen` / `AgreementScreen` /
 * `GrantScreen` 也各有自己的 Scaffold，若某天有人在这些页面里放一个三点按钮，
 * 直接崩溃是不可接受的退化。
 */
val LocalCuGlassMenus = compositionLocalOf<SnapshotStateMap<Any, CuGlassMenuEntry>?> { null }

/**
 * root 层面板宿主：把登记进来的面板逐个渲染在整屏 `BoxScope` 里。
 *
 * 放在 `Scaffold(popupHost = …)` 里，与 `MiuixPopupHost()` 平级且排在它前面 ——
 * glass 面板画在所有普通弹窗之下、页面之上。
 */
@Composable
fun CuGlassMenuLayer(menus: Map<Any, CuGlassMenuEntry>) {
    if (menus.isEmpty()) return
    Box(Modifier.fillMaxSize()) {
        menus.forEach { (id, entry) ->
            key(id) { entry.render(this) }
        }
    }
}

/**
 * 三点面板采样用的**局部** backdrop 持有者。
 *
 * ## 与 0.6.0 的满屏 backdrop 的差别（这是本文件存在的主要理由之一）
 *
 * 0.6.0 的 `GlassScene` 给整页挂了一份**常驻**录制层 —— 每一帧都多一遍离屏录制，
 * 那正是 0.5.0 花大力气优化掉的开销，也是用户要求"不用全局 glass"的直接原因。
 *
 * 这里改成**按需**：
 * - `rememberLayerBackdrop()` 只分配一个 `GraphicsLayer`（不录制，成本≈0）；
 * - 真正的录制靠 `Modifier.layerBackdrop(...)`，而挂不挂由 [isActive] 决定；
 * - [isActive] 只在**点了三点按钮之后的那几帧**为 true，面板退场动画结束后立刻摘掉。
 *
 * 收起状态下的开销是**零**（连 modifier 都不在树上），因此不需要拿 0.5.0 的帧时间
 * 去做妥协。
 *
 * ## 为什么录制层挂在内容区、而不是整屏
 *
 * 面板绘制在 `Scaffold.popupHost` 里，与 body 是**平级 placeable**（body 先放、
 * popup 后放）。如果录制层是 `Scaffold` 的祖先，面板就会把自己录进去 ——
 * 玻璃采样到自己，边缘会出现一圈鬼影（miuix 文档明确禁止）。挂在 body 上则
 * 录制先于面板绘制完成，采到的是"页面当前这一帧"，与 Melox 一致。
 */
@Stable
class CuGlassMenuBackdropHost internal constructor(
    /** 录制目标。 */
    val backdrop: LayerBackdrop,
) {

    /**
     * 当前持有录制请求的消费者（owner token → Unit）。
     *
     * 0.1.63：从布尔开关改为**按 token 计数的多消费者表**。
     *
     * 根因（用户：「右上角三个点在刚刚进入软件时点击会从正常背景迅速变为透明背景」）：
     * 三点按钮、任务面板、长按/拖放/协议浮层**共用同一个 host**。改前 `isActive`
     * 是单个布尔值，任何一个消费者的收尾 `release()` 都会把整个录制层摘掉。
     * `CuTaskPanelHost` 在页面进入时即便 `tasksOpen=false` 也会启动
     * `LaunchedEffect(false) { delay(600); backdropHost.release() }`：
     * 如果用户在进入后约 600ms 内点开三点菜单，任务面板那条定时器到点后把
     * `isActive` 置回 false ⇒ `Modifier.layerBackdrop` 被摘掉 ⇒ 面板 backdrop
     * 失去录制内容 ⇒ 面板在展开后的下一帧突然变成透明。
     *
     * 现在每个消费者持有自己的 token：`request(token)` / `release(token)` 只增删
     * 自己的那一项，`isActive` 派生为表非空。互不干扰。
     */
    private val tokens = CuGlassBackdropTokens()

    /** 当前是否需要录制（驱动 `BrowserScreen` 挂/摘 `layerBackdrop`）。 */
    val isActive: Boolean get() = tokens.isActive

    /** 开始录制。**幂等**：同一 token 重复 request 不会增加计数。 */
    fun request(token: Any) = tokens.request(token)

    /** 结束录制。**幂等**：只移除自己的 token，不影响其它消费者。 */
    fun release(token: Any) = tokens.release(token)
}

/**
 * 共享录制层的**多消费者 token 表**（0.1.63）。
 *
 * 抽成独立类是为了能被 JVM 单测直接钉住：三点按钮、任务面板、长按/拖放/协议浮层
 * 共用同一个 host，任何一个消费者的 600ms 收尾 `release` 都只能摘掉自己的 token，
 * 不能把别人的录制层一起摘掉（否则刚进入软件时点三点，面板会突然变透明）。
 */
@Stable
internal class CuGlassBackdropTokens {
    private val consumers = androidx.compose.runtime.mutableStateMapOf<Any, Unit>()

    val isActive: Boolean get() = consumers.isNotEmpty()

    fun request(token: Any) {
        consumers[token] = Unit
    }

    fun release(token: Any) {
        consumers.remove(token)
    }
}

/**
 * 记住一份"按需录制"的 backdrop；能力不足或用户关掉时返回 `null`（菜单自动退化）。
 *
 * `backgroundColor = colorScheme.surface` 这一行**不是可省的**：
 * `rememberLayerBackdrop(backgroundColor = …)` 会在录制时先铺一层不透明底，这解决两件事
 *
 * 1. **面板会盖到顶栏上**：`placeGlassPopup` 让面板顶部对齐按钮顶部，因此面板上面
 *    那几十 dp 落在顶栏里 —— 而录制层录的是内容区（body 先画），顶栏区域没有内容。
 *    不铺底色就采到透明，玻璃上沿会出现"更亮一圈"的鬼影。铺 surface 之后，
 *    那里采到的正是顶栏自己的白条色，观感连续。
 * 2. **单遍录制**：底色是在录制那一遍里画的（`defaultRecordBlock`），
 *    不会额外多一层离屏。
 *
 * Melox 的 `rememberBlurBackdrop` 里就是同一条 `drawRect(surfaceColor)`
 * （见 `ui/component/MiuixBlur.kt`），这里取同一个值 `colorScheme.surface`。
 */
@Composable
fun rememberCuGlassMenuBackdropHost(): CuGlassMenuBackdropHost? {
    if (!isGlassFeatureEnabled()) return null
    val surface = MiuixTheme.colorScheme.surface
    val backdrop = rememberLayerBackdrop(backgroundColor = surface)
    return remember(backdrop) { CuGlassMenuBackdropHost(backdrop) }
}

/** 把 [host] 暴露给顶栏菜单（谁在读它、谁在写它，见 [CuGlassMenuBackdropHost]）。 */
val LocalCuGlassMenuBackdropHost = compositionLocalOf<CuGlassMenuBackdropHost?> { null }

/**
 * 面板退场动画结束后再摘录制层的等待时长。
 *
 * 退场弹簧是 `GlassMotion.transformBounds(false)`（0.8 / 0.28），视觉上 ~450ms
 * 落定；给 600ms 是为了让最后一帧模糊仍有素材。**这只在用户真的点过面板之后
 * 才会发生一次**，不是常驻开销。
 */
internal const val BackdropReleaseDelayMillis = 600L

/**
 * 0.1.66：固定按钮的常量说明已删除 —— 起点恢复为**按钮自身 44dp 矩形**。
 *
 * 0.1.61~0.1.65 曾把锚点缩成 1dp 来避免 44dp 圆底并传 `floating = true`；
 * 那修好了透明，却让库用 `panelWidth / anchorWidth` 放大 `anchorContent` 副本，
 * 克隆图标被放大成数百倍（巨大三点 / 巨大加号），随后被迫把 `anchorContent`
 * 改成空 lambda —— 也就是用户说的「不是修 bug，是把动画删了」。
 *
 * 正确做法（0.1.66）：
 * - `glassPopupAnchor` 挂回外层触达盒（宽 44dp → 图标副本放大倍数恢复原样）；
 * - `floating = true` + `GlassTransformPopup(anchorAlpha = 0f)`；
 * - 面板层 alpha = `lerp(0f, 1f, geometryProgress)`，与尺寸形变共用同一条弹簧：
 *   首帧 alpha=0（不会闪 44dp 不透明圆底），同时也没有 `floating=false` 时
 *   `iconMaterial` 的 50ms+80ms 延迟淡入（不再是「面板变透明」）。
 */

/**
 * 顶栏三点按钮 + Melox 同款玻璃面板。
 *
 * 两条路径：
 * - **glass 可用**（设备支持 RuntimeShader ∧ 用户没关 ∧ 有 root 宿主）
 *   → **自绘触发按钮**（只有图标，无圆形遮罩）+ `GlassIconDropdownMenu`：
 *     按压时内容 alpha 走 `PressedContentAlpha = 0.6f`，展开时图标被复制放大搬进面板。
 * - **否则** → Miuix 原生 `OverlayIconDropdownMenu`（0.5.0 的观感与行为）。
 *
 * 调用点写法与 `OverlayIconDropdownMenu` 一致（`entries` + `content`），
 * 因此 `BrowserTopBar` 里只需要换一个函数名。
 *
 * @param entries 菜单分组。五项 `DropdownEntry` 原样传入，不合并、不改顺序。
 * @param enabled 是否可点（无条目时不可点，与原组件一致）。
 * @param onExpandedChange 展开态变化回调（与原组件同语义）。
 * @param content 按钮内容。**只放图标** —— 0.8.0 起触发按钮是自绘的，
 *   按钮上不再有任何形状底（用户第 ① 条要求），这里只能看到 `content` 本身。
 */
@Composable
fun CuGlassTopBarMenu(
    entries: List<DropdownEntry>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    keepOpen: (DropdownItem) -> Boolean = { false },
    morphWithoutBlur: Boolean = false,
    content: @Composable () -> Unit,
) {
    val menus = LocalCuGlassMenus.current
    val nonEmptyEntries = remember(entries) { entries.filter { it.items.isNotEmpty() } }
    val actualEnabled = enabled && nonEmptyEntries.isNotEmpty()
    // Cascading menus use opaque surfaces when the shared backdrop is unavailable.
    val nested = nonEmptyEntries.any { group -> group.items.any { !it.children.isNullOrEmpty() } }
    val hostMenus = menus?.takeIf { nested || morphWithoutBlur || isGlassFeatureEnabled() }
    if (hostMenus == null) {
        OverlayIconDropdownMenu(
            entries = nonEmptyEntries,
            modifier = modifier,
            enabled = actualEnabled,
            onExpandedChange = onExpandedChange,
            content = content,
        )
        return
    }
    CuGlassMenuButton(
        entries = nonEmptyEntries,
        modifier = modifier,
        enabled = actualEnabled,
        onExpandedChange = onExpandedChange,
        menus = hostMenus,
        keepOpen = keepOpen,
        content = content,
    )
}

/**
 * 「锚点触发按钮 + 形变面板」的**共享骨架状态**。
 *
 * ## 为什么要把触发按钮抽出来（0.1.21 用户第 ① 条，第三次反馈）
 *
 * 用户原话：
 *
 * > 「侧栏右上角的加号点击动画有问题，**是从设置按钮开始的动画**，并且动画行为
 * > 仍与主界面右上角三个点不太一致，**请能照搬就全部照搬**，反正效果必须完全一致」
 *
 * ### 复现与根因（逐层查过，不是猜的）
 *
 * | | 三点按钮（正确） | 侧栏加号（错误） |
 * * |---|---|---|
 * | 触发按钮 | [CuGlassMenuTrigger]（`pressable` + `clickable` + 内容 alpha 0.6） | `CuIconAction`（另一套按压反馈） |
 * | 形变起点 | `rememberGlassPopupAnchor()` + `glassPopupAnchor(...)` 挂在**按钮自己**身上 | 一个 `Box{trackWindowBounds}` 量出的 `Rect`，只当"摆放锚点" |
 * | 面板实现 | 库 `GlassIconDropdownMenu` → **`GlassTransformPopup`** | 库 **`GlassPopup`**（`GlassPopupSurfaceKt`，**没有形变**） |
 * | 绘制位置 | 登记到 root 层（`Scaffold.popupHost`，整屏坐标） | 侧栏面板**内部**的 Box（被 `clip(shape)` 裁、被 `translationX` 平移） |
 *
 * 四条里**每一条都独立能把动画做错**，其中最后一条解释了"从设置按钮开始"：
 * 面板按 **window 坐标**定位，但它画在侧栏面板的**裁剪区内**并且侧栏自己还有一段
 * 横向位移 —— 于是它算出来的绝对位置被再解释了一次，落点就偏到了旁边那个按钮上。
 *
 * 所以本轮的修法不是"调参数让它看起来像"，而是**把触发按钮也做成同一份代码**：
 * [CuGlassMenuTrigger] 就是三点按钮那一套（连同按压 alpha 0.6、ContextClick 触觉、
 * `glassPopupAnchor(floating = true)` + 1dp 右上角起点、图标层 `glassPopupAnchorContent`），
 * 面板改用 **`GlassTransformPopup`**（`GlassIconDropdownMenu` 内部用的就是它，
 * javap 核对：`GlassIconDropdownMenuKt` 里对 `GlassTransformPopupKt` 的唯一调用），
 * 并把它抬到**整屏宿主**里绘制（见 [CuGlassMorphPanel] 的文档）。
 *
 * @property anchor 窗口坐标系里的锚点（按钮矩形 + 图标矩形）。**同一个对象**要同时
 *   交给触发按钮与面板 —— 面板就是靠它做"从按钮长出来 / 收回去"的。
 */
@Stable
class CuGlassMenuTriggerState internal constructor(
    /** 锚点（按钮矩形 + 图标内容矩形）。 */
    val anchor: GlassPopupAnchor,
) {
    /** 面板是否展开（真值源在触发按钮这一侧，面板只读）。 */
    var expanded: Boolean by mutableStateOf(false)
        internal set

    /** 手指是否按在按钮上（驱动内容 alpha → 0.6，与 Melox fork 同源）。 */
    internal var pressed: Boolean by mutableStateOf(false)

    /** 按压与点击共享的交互源（与 0.8.0 自绘按钮逐字一致）。 */
    internal val interactionSource = MutableInteractionSource()

    /** Miuix 官方按压缩放（`SinkFeedback`）。 */
    internal val sinkFeedback = SinkFeedback()

}

/**
 * 记住一份触发按钮状态（内部 `rememberGlassPopupAnchor()`）。
 *
 * **必须在触发按钮所在的组合里调用**：`glassPopupAnchor` 上报的是"这个节点在
 * window 里的矩形"，锚点对象必须与那个节点一一对应。
 */
@Composable
fun rememberCuGlassMenuTriggerState(): CuGlassMenuTriggerState {
    val anchor = rememberGlassPopupAnchor()
    return remember(anchor) { CuGlassMenuTriggerState(anchor) }
}

/**
 * 自绘的玻璃菜单触发按钮 —— **只有图标、没有任何圆形底 / 按压遮罩**（0.8.0 起）。
 *
 * 这条约束是用户要的：
 *
 * > 「右上角那个按钮不要带圆形遮罩，可以修改其组件」
 *
 * 上游 `GlassIconButton` 的按压遮罩在库内关不掉（`MiuixIndication` + `.clip(shape)`
 * 由组件内部自建 `MutableInteractionSource` 驱动，逐行核实过），所以自绘。
 *
 * ## 必须保住的能力（一条都不能退，逐条对应下面的 modifier）
 *
 * 1. **锚点挂在按钮右上角 1dp 空盒上**（0.1.61）：`glassPopupAnchor(anchor,
 *    cornerRadius = 1.dp, floating = true)` → `placeGlassPopup` 取 right/top，落点不变；
 *    起始矩形只有 1dp，面板从右上角不透明地长出来（不再是 44dp 圆，也不是透明淡入）；
 *    圆角取 1dp 而非 0dp：库的退场弹簧会过冲到负 progress，0 圆角起点会算出负圆角崩溃；
 * 2. **图标矩形仍上报、但不再复制进面板**（0.1.62）：内层保留
 *    `glassPopupAnchorContent(anchor)` 上报图标矩形；传给 `GlassIconDropdownMenu`
 *    的 `anchorContent` 改为空 —— 1dp 锚点会让副本的放大倍数变成数百倍，关闭时
 *    那三个点会从面板大小缩回成原图标（用户报「关闭动画有三个点也缩放回来」）。
 *    触发图标本身一直在原位，面板展开盖住它、收回时露出它即可；
 * 3. **`floating = true`**：面板层 alpha 恒为 1，修 0.1.60 点击后"面板变透明"
 *    （`floating = false` 时 alpha 跟 `iconMaterial` 从 0 溶入）；同时用 1dp 起点
 *    避免 1.5.0 的 44dp 圆形玻璃遮罩回归；
 * 4. **按压 alpha 0.6**：`GlassTopAppBarDefaults.PressedContentAlpha` +
 *    `GlassMotion.pressDown()/pressUp()`（Melox fork 的同两个公开符号）；
 * 5. **触觉只在展开时给** `ContextClick`（与原生 `OverlayIconDropdownMenu` 一致）。
 *
 * @param state 由 [rememberCuGlassMenuTriggerState] 创建；**同一个对象**也要交给面板。
 * @param expanded 当前是否展开（受控 —— 侧栏加号的面板状态在控制器里，见 §③）。
 * @param onExpandedChange 点击请求的**目标态**（不是"切换"，避免两处各自取反）。
 * @param size 触达边长（默认 `GlassTopAppBarDefaults.ButtonSize`）。
 * @param content 按钮内容（**只放图标**）。
 */
@Composable
fun CuGlassMenuTrigger(
    state: CuGlassMenuTriggerState,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = GlassTopAppBarDefaults.ButtonSize,
    content: @Composable () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val latestOnExpandedChange by rememberUpdatedState(onExpandedChange)

    // ── 按压变淡：补上游缺失的那半条，数值与弹簧取自 Melox fork 的同一组公开符号 ──
    val pressTransition = updateTransition(targetState = state.pressed, label = "cuGlassMenuPress")
    val contentAlpha by pressTransition.animateFloat(
        transitionSpec = {
            if (targetState) GlassMotion.pressDown() else GlassMotion.pressUp()
        },
        label = "cuGlassMenuContentAlpha",
    ) { down ->
        if (down) GlassTopAppBarDefaults.PressedContentAlpha else 1f
    }

    // ── 触发按钮：**自绘，只有图标，没有任何圆形底 / 遮罩**（0.8.0） ───────────
    //
    // 用户原话：「右上角那个按钮不要带圆形遮罩，可以修改其组件」。
    //
    // ## 为什么不能继续用 `GlassIconButton`（已逐行核实上游源码，不是猜的）
    //
    // 上游 `miuix-glass 0.9.5-rc03` 的 `GlassIconButton` → `GlassButtonSurface` 里，
    // 圆形底**不是可配参数能关掉的**，而是三样东西**无条件**存在：
    //
    // | 来源 | 代码 | 参数能否关掉 |
    // |---|---|---|
    // | 静态圆底 | `Box(size).glassShadow(shape, shadow)` + `background(fill)` / `glass(...)` | 只能靠 `fill = Transparent` + `stroke = null` + `shadow = null` **逐个擦** |
    // | 圆形边缘光 | `drawEdgeStroke(shape, stroke, opacity)` + `drawGlassMask(shape)` | 同上，`stroke = null` 能关 |
    // | **按压遮罩** | `MiuixIndication(color = buttonPressedOverlay())` + `.clip(shape)` | **关不掉**：`interactionSource` 是内部自建的，`indicators` 也不可换 |
    //
    // 也就是说即使把 fill / stroke / shadow 全擦干净，**按下时仍会闪出一枚圆形遮罩**
    // （`.clip(shape)` 就是那个"圆遮罩"）。用户要的是"只保留图标本身"，所以只能自绘。
    //
    // ## 自绘后哪些能力必须原样保住（一条都不能退）
    //
    // 1. **`glassPopupAnchor`**（0.1.61）：改挂在右上角 1dp 空盒 → 面板从按钮右上角
    //    长出、不透明起手、不会闪圆形遮罩（详见本文件顶部）；
    // 2. **`glassPopupAnchorContent`**（0.1.62）：仍挂在图标层上报图标矩形，但面板
    //    的 `anchorContent` 传空 —— 不再把图标复制缩放，避免关闭时三个点"缩回来"；
    // 3. **按压反馈**：`SinkFeedback`（Miuix 官方按压缩放）+ 原来的"内容 alpha → 0.6"
    //    （`GlassTopAppBarDefaults.PressedContentAlpha`，与 Melox fork 同源），
    //    只是**没有任何形状底**；
    // 4. **触觉**：仍然只在展开时 `ContextClick`；
    // 5. **热区**：仍是 44dp（`GlassTopAppBarDefaults.ButtonSize`），比图标大得多，
    //    手指好点；无障碍 role 显式给 `Button`。
    //
    // 关于面板材质：以前面板的收起态背景由"按钮自己的玻璃面"提供（`anchor.surface`）。
    // 自绘按钮没有 surface，`GlassTransformPopup` 会走 `anchorSurface == null` 分支 ——
    // 面板一开始就是**面板自己的材质**（`visuals.containerColor` / backdrop），从按钮
    // 矩形长到最终尺寸。观感上少了"按钮玻璃面 → 面板玻璃面"的材质溶解，但换来的正是
    // 用户要的"按钮没有圆底"；面板本身仍是玻璃。
    Box(
        modifier = modifier
            // 0.1.66：锚点挂回 44dp 触达盒，`floating = true`（面板不透明起手的开关）。
            // 起始宽 = 按钮宽 ⇒ 库的 anchorContent 放大倍数恢复成「面板宽 / 44dp」，
            // 三个点/加号的形变副本不再被放大数百倍。
            .glassPopupAnchor(
                anchor = state.anchor,
                cornerRadius = size / 2,
                floating = true,
            )
            .size(size)
            // 按压缩放用 Miuix 官方的 SinkFeedback（与底栏五枚按钮同一套物理反馈）。
            .pressable(
                interactionSource = state.interactionSource,
                indication = state.sinkFeedback,
                enabled = enabled,
                role = Role.Button,
                delay = 0L,
            )
            // 点击单独接管（`indication = null`）：既不叠加第二层水波纹，
            // 也**不会**像 `GlassIconButton` 那样画一枚圆形按压遮罩。
            .clickable(
                interactionSource = state.interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = {
                    if (!enabled) return@clickable
                    latestOnExpandedChange(!expanded)
                    // **只在「展开」时**触发触觉，收起不触发 —— 与下面两条既有实现逐字一致：
                    // - Miuix 原生 `OverlayIconDropdownMenu.handleClick`（回退路径）：
                    //     `if (isDropdownExpanded.value) haptic.performHapticFeedback(ContextClick)`
                    // - Melox `GlassMenuHost`：`if (topBarIcon) haptics.performHapticFeedback(ContextClick)`
                    // 这也是 0.5.0 就有、而 0.7.0 我第一版**漏掉**的行为。
                    if (!expanded) haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                },
            )
            // 按下的那半条"变淡"：`PointerEventPass.Initial` 只读不消费，
            // 不影响上面的 clickable / 无障碍点击。
            .observePress { state.pressed = it },
        contentAlignment = Alignment.Center,
    ) {
        // 0.1.66：图标矩形上报点 —— 面板打开时由 `anchor.contentHidden` 隐藏外层节点，
        // 形变层复制这一份图标并把它搬进面板 / 收起时搬回原位（恢复 0.1.60 的原有动画）。
        Box(
            modifier = Modifier
                .glassPopupAnchorContent(state.anchor)
                .graphicsLayer { alpha = contentAlpha.coerceIn(0f, 1f) },
        ) {
            content()
        }
    }
}

/**
 * 玻璃**形变面板** —— 与三点按钮用的是同一个库组件（`GlassTransformPopup`）。
 *
 * ## 为什么不是 `GlassPopup`
 *
 * `GlassPopup`（`GlassPopupSurfaceKt`）是一块"从锚点**摆放**出来的浮层"：它只做
 * 位置插值，**没有**尺寸形变、没有图标搬运、没有圆角插值。
 * `GlassIconDropdownMenu` 内部**一个箭头都没用 `GlassPopup`** —— 它用的是
 * `GlassTransformPopup`（javap：`GlassIconDropdownMenuKt` 对该类的唯一引用），
 * 这就是"三点按钮有形变、加号没有"的**根本原因**。
 *
 * ## 为什么必须画在整屏宿主里（用户"从设置按钮开始"的真正成因）
 *
 * `GlassTransformPopup` 的 `placeGlassPopup` 按 **window 坐标**摆放。它原来被放进
 * `SidebarContent` 那个 `Box`（侧栏面板内部）：那层被 `clip(RoundedCornerShape)` 裁过、
 * 又带 `graphicsLayer { translationX = dragPx }`，于是"window 坐标 → 实际落点"被
 * 再解释了一次 ⇒ 面板长在了隔壁那个按钮的位置。抬到 root 层（`Scaffold.popupHost`
 * 或调用方的整屏 `Box`）之后，坐标只解释一次，才谈得上"完全一致"。
 *
 * @param state 触发按钮的状态（**同一个对象**：`anchor` 就是按钮矩形）。
 * @param backdrop 按需录制层；`null` 时库走不透明兜底（仍然有形变，只是不采背景）。
 * @param anchorContent 展开动画里被"复制一份搬进面板"的内容（与触发按钮的图标一致）。
 * @param content 面板内容（`ColumnScope`）。
 */
@Composable
fun BoxScope.CuGlassMorphPanel(
    modifier: Modifier,
    state: CuGlassMenuTriggerState,
    show: Boolean,
    onDismissRequest: () -> Unit,
    backdrop: LayerBackdrop?,
    sizing: GlassPopupSizing = GlassPopupSizing(),
    contentPadding: PaddingValues = PaddingValues(vertical = GlassPopupDefaults.ContentPaddingVertical),
    anchorContent: @Composable () -> Unit,
    /**
     * 面板层起始透明度（仅 `floating = true` 的固定锚点生效；行级 `floating = false`
     * 仍走库的 `iconMaterial`，行为不变）。
     *
     * 固定按钮/任务条传 `0f`：`transformPanelAlpha = lerp(0f, 1f, geometryProgress)`，
     * 随尺寸弹簧一起从 0 长到 1 —— 既没有 `floating=false` 的延迟淡入（透明面板），
     * 也没有 `floating=true + anchorAlpha=1` 的 44dp 不透明圆底闪帧。
     */
    anchorAlpha: Float = 1f,
    /**
     * 面板容器色的**可选覆盖**（0.1.27 t23）。
     *
     * ## 为什么需要它（而不是改下面的默认）
     *
     * `CuGlassMorphPanel` 被**右上角三点按钮**与**长按/松手面板**共用。
     * 用户对**三点按钮**的观感没有抱怨，**不能因为面板要改就把三点按钮一起改掉**。
     *
     * 默认 `null` ⇒ **三点按钮行为一字不变**。
     *
     * ## 面板为什么需要覆盖
     *
     * 实测：面板底色与栏卡片底色**都是 `(255,255,255)`** ⇒
     * **白底压白底**，只能靠描边区分 ⇒ 描边必须够重（实测 1px 近黑 `(15,15,15)`）
     * ⇒ 用户觉得「框重 / 边框多」。
     *
     * 传 `surfaceContainerHigh`（浅色 `#EBEDF0`）让面板与卡片**有色差**，
     * 描边就可以压淡 —— 这是**治本**（用户原话：「只保留主题已有的一层表面轮廓或阴影」）。
     */
    containerColorOverride: androidx.compose.ui.graphics.Color? = null,
    horizontalAlignment: Alignment.Horizontal = Alignment.End,
    onMeasured: ((androidx.compose.ui.geometry.Size) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // ── 0.1.33 t56：**首帧闭锁** —— 让"首次组合时 show 已经是 true"也能播进场形变 ──
    //
    // ## 它修的缺陷（用户原话：「无论是长按还是拖动弹出的悬浮面板都无动画」）
    //
    // 库的 `GlassTransformPopup` 只有一个动画驱动：
    // ```kotlin
    // val transition = updateTransition(show, "glassTransformPopup")   // javap 偏移 1299~1319
    // // 尺寸 / 中心 / 圆角三条都由 createTransitionAnimation(transition, …) 驱动
    // ```
    // **`Transition` 的首帧 `currentState` 直接等于 `targetState`**（Compose 语义：
    // 初次组合不播动画）⇒ 组件"该出现的那一刻才第一次进入组合"时，
    // `show` 一上来就是 `true` ⇒ **没有 false→true 边沿** ⇒ 形变从"已完成"开始
    // ⇒ 用户看到的是**瞬间出现**。
    //
    // ## 为什么三点按钮有动画、这两个面板没有（唯一差异就是这一条）
    //
    // | 使用点 | 首次组合时的 `show` | 结果 |
    // |---|---|---|
    // | 三点按钮 `CuGlassMenuButton` | **false**（`expanded` 初值）⇒ 点开是 false→true | ✅ 有形变 |
    // | 长按面板 `FileContextMenuHost` | **true**（`if (menu == null) return` ⇒ 只在已展开时组合）| ❌ 硬切 |
    // | 拖放面板 `BrowserScreen` | **true**（`if (shown != null)` ⇒ 同上）| ❌ 硬切 |
    //
    // ## 闭锁怎么构成边沿
    //
    // `entered` 初值 `false`；`LaunchedEffect(Unit)` 在**组合应用之后、下一帧组合之前**
    // 置 `true`。于是：
    // ```text
    // 第 1 帧：entered=false ⇒ 传给库 show=false   ← Transition 的 initialState
    // 第 2 帧：entered=true  ⇒ 传给库 show=true    ← false→true 边沿 ⇒ 播形变
    // ```
    // **⚠️ 这正是方案成立的关键**：`LaunchedEffect` 不是"同一帧内"执行的，
    // 否则两帧都是 true、仍然没有边沿。（已由 `CuGlassMorphPanelEntranceTest` 钉住
    // "闭锁必须在 LaunchedEffect 里、且 show 必须与 entered 相与"。）
    //
    // ## 为什么不会让三点按钮退化（判据⑤）
    //
    // 三点按钮首次组合时 `show` 本就是 `false` ⇒ `show && entered` 也还是 `false`
    // ⇒ 它看到的边沿位置**一字未变**。`entered` 只是把"面板第一次真的被要求显示"
    // 推迟一帧 —— 对本来就是 false 的调用点没有任何可观察差别。
    //
    // ## 为什么不是"自己写 Animatable"
    //
    // 形变（尺寸 / 中心 / 圆角 / 图标搬运 / 50px 模糊）全部由库的
    // `GlassMotion.transformBounds` 弹簧驱动。自己插值只会得到"另一个大致相似的动效"，
    // 而用户要求的是**与三点按钮同源**。这里只负责把**边沿**造出来。
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }

    GlassTransformPopup(
        show = show && entered,
        onDismissRequest = onDismissRequest,
        anchor = state.anchor,
        backdrop = backdrop,
        anchorContent = anchorContent,
        modifier = modifier,
        sizing = sizing,
        horizontalAlignment = horizontalAlignment,
        onMeasured = onMeasured,
        // 兜底色换成主题令牌：库默认在非动态取色下会落到 `Color.White` / `0xFF2C2C2C`
        // 两个字面色值，那样纯黑模式下浮层会比卡片亮一档。材质 / 描边 / 阴影 /
        // 形状（squircle）**全部走库默认** —— 改一个值就不像库自己了。
        visuals = GlassPopupDefaults.visuals(
            containerColor = containerColorOverride
                ?: MiuixTheme.colorScheme.surfaceContainer,
        ),
        anchorAlpha = anchorAlpha,
        contentPadding = contentPadding,
        content = content,
    )
}

@Composable
private fun CuGlassMenuButton(
    entries: List<DropdownEntry>,
    modifier: Modifier,
    enabled: Boolean,
    onExpandedChange: ((Boolean) -> Unit)?,
    menus: SnapshotStateMap<Any, CuGlassMenuEntry>,
    keepOpen: (DropdownItem) -> Boolean,
    content: @Composable () -> Unit,
) {
    val state = rememberCuGlassMenuTriggerState()
    val host = LocalCuGlassMenuBackdropHost.current
    val iconColor = LocalContentColor.current
    val latestOnExpandedChange by rememberUpdatedState(onExpandedChange)
    var expanded by remember { mutableStateOf(false) }
    var childPath by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var childBounds by remember { mutableStateOf(Rect.Zero) }
    var childOpen by remember { mutableStateOf(false) }
    // 本按钮在共享录制层上的 owner token（0.1.63：按 token 计数，不互相覆盖）。
    val backdropToken = remember { Any() }

    fun setExpanded(value: Boolean) {
        if (expanded == value) return
        expanded = value
        if (!value) childOpen = false
        state.expanded = value
        // **同步**申请录制：点击回调跑在重组之前，因此"开始录制"与"面板出现"
        // 落在同一帧，展开的第一帧就能采到真实画面（不会闪一下平铺底色）。
        if (value) host?.request(backdropToken)
        latestOnExpandedChange?.invoke(value)
    }

    // 收起后不要立刻摘录制层：面板的退场动画还要用它采样。等动画走完再摘。
    LaunchedEffect(expanded, host, backdropToken) {
        if (expanded || host == null) return@LaunchedEffect
        delay(BackdropReleaseDelayMillis)
        host.release(backdropToken)
    }
    DisposableEffect(host, backdropToken) {
        onDispose { host?.release(backdropToken) }
    }

    CuGlassMenuTrigger(
        state = state,
        expanded = expanded,
        onExpandedChange = { setExpanded(it) },
        modifier = modifier,
        enabled = enabled,
        content = content,
    )

    val latestPanel by rememberUpdatedState<@Composable BoxScope.() -> Unit> {
        // 0.1.66：直接用库的 `GlassTransformPopup`（`GlassIconDropdownMenu` 内部唯一
        // 使用的那一个组件），把 `anchorAlpha = 0f` 显式传进去：
        // `GlassIconDropdownMenu` 没有暴露该参数，导致固定按钮要么 floating=false
        // 透明淡入、要么 floating=true 首帧 44dp 不透明圆底。这里保留同一套
        // 面板/行/分隔线实现（`GlassPopupItem`），同时拿回不透明与图标形变两者。
        val parent = childPath?.let { (group, row) -> entries.getOrNull(group)?.items?.getOrNull(row) }
        val stacked = expanded && childOpen && !parent?.children.isNullOrEmpty()
        val arrow = animateFloatAsState(if (stacked) 180f else 0f,
            animationSpec = com.cufiles.ui.Motion.panelToggle(), label = "submenuChevron")
        GlassTransformPopup(
            show = expanded,
            stacked = stacked,
            onDismissRequest = { setExpanded(false) },
            anchor = state.anchor,
            backdrop = host?.backdrop,
            anchorContent = {
                // 展开动画里被"搬运"进面板的那一份内容。颜色要重新提供：
                // 面板在 root 层组合，`LocalContentColor` 已经不是顶栏那一份了。
                CompositionLocalProvider(LocalContentColor provides iconColor) {
                    content()
                }
            },
            // 面板兜底色同样不用库的默认值（与 [CuGlassMorphPanel] 同一条理由）。
            visuals = GlassPopupDefaults.visuals(
                containerColor = MiuixTheme.colorScheme.surfaceContainer,
            ),
            anchorAlpha = 0f,
        ) {
            CuGlassDropdownItems(
                entries = entries,
                childPath = childPath,
                arrowRotation = { arrow.value },
                onDismiss = { setExpanded(false) },
                keepOpen = keepOpen,
                onSubmenu = { group, row, bounds ->
                    if (expanded && !bounds.isEmpty) {
                        childBounds = bounds
                        childPath = group to row
                        childOpen = true
                    }
                },
            )
        }
        if (parent != null) {
            GlassSecondaryPopup(
                show = stacked, onDismissRequest = { childOpen = false },
                anchorBounds = childBounds, materialAnchor = state.anchor, backdrop = host?.backdrop,
                onDismissFinished = { if (!childOpen) childPath = null },
            ) {
                GlassPopupItem(item = parent, showArrow = true, arrowRotation = { arrow.value },
                    onClick = { childOpen = false })
                MenuDivider()
                for (choice in parent.children.orEmpty()) {
                    GlassPopupItem(item = choice, onClick = { if (stacked) choice.onClick?.invoke() })
                }
            }
        }
    }

    DisposableEffect(menus, state) {
        menus[state] = CuGlassMenuEntry(
            anchor = state.anchor,
            isPresent = { expanded },
            dismiss = { if (childOpen) childOpen = false else setExpanded(false) },
            render = {
                latestPanel()
            },
        )
        onDispose { menus.remove(state) }
    }
}

/**
 * 三点菜单的行内容（0.1.66）。
 *
 * 取代不会暴露 `anchorAlpha` 的 `GlassIconDropdownMenu`；排版/交互与库源码
 * (`GlassIconDropdownMenu.kt`) 逐项一致：分组之间一条 `GlassMenuDivider`
 * （同 `GlassPopupDefaults` 的内边距与粗细）、每项一行 `GlassPopupItem`、
 * 点击普通操作后关闭面板，开关项和子菜单可连续操作。
 */
@Composable
private fun ColumnScope.CuGlassDropdownItems(
    entries: List<DropdownEntry>,
    childPath: Pair<Int, Int>?,
    arrowRotation: () -> Float,
    onDismiss: () -> Unit,
    keepOpen: (DropdownItem) -> Boolean,
    onSubmenu: (Int, Int, Rect) -> Unit,
) {
    entries.forEachIndexed { groupIndex, entry ->
        entry.items.forEachIndexed { row, item ->
            val hasChildren = !item.children.isNullOrEmpty()
            var bounds by remember { mutableStateOf(Rect.Zero) }
            GlassPopupItem(
                item = item,
                modifier = if (hasChildren) Modifier.onGloballyPositioned { bounds = it.boundsInWindow() } else Modifier,
                enabled = entry.enabled && item.enabled,
                showArrow = hasChildren,
                arrowRotation = if (hasChildren && childPath == (groupIndex to row)) arrowRotation else { { 0f } },
                onClick = {
                    if (hasChildren) onSubmenu(groupIndex, row, bounds)
                    else {
                        item.onClick?.invoke()
                        if (!keepOpen(item)) onDismiss()
                    }
                },
            )
        }
        if (groupIndex < entries.lastIndex) MenuDivider()
    }
}

@Composable
private fun MenuDivider() = HorizontalDivider(
    modifier = Modifier.padding(horizontal = GlassPopupDefaults.DividerPaddingHorizontal,
        vertical = GlassPopupDefaults.DividerPaddingVertical),
    thickness = GlassPopupDefaults.DividerThickness,
)

/**
 * 把一个 [CuGlassMorphPanel] 登记到 **root 层**（与三点按钮同一个登记表）。
 *
 * ## 为什么必须登记而不是就地画
 *
 * `GlassTransformPopup` 的摆放用的是 **window 坐标**（`placeGlassPopup`）。如果就地画在
 * 触发按钮旁边的某个 `Box` 里，外层容器（侧栏面板的 `clip(shape)`、
 * `graphicsLayer.translationX`、`statusBarsPadding`）会把这个绝对坐标**再解释一次**：
 * 面板于是长在错误的位置 —— 用户看到的"从设置按钮开始的动画"就是这么来的。
 *
 * 登记到 root 层之后：
 * - 绘制在整屏 `BoxScope` 里，坐标只解释一次；
 * - 绘制顺序在页面之上、普通弹窗之下（`CuGlassMenuLayer` 与 `MiuixPopupHost` 的既有顺序）；
 * - 面板不会被抽屉的圆角裁掉（它会横跨到抽屉之外）。
 *
 * ## 与三点按钮共用同一份"录制层借用协议"
 *
 * 展开时 `request()`、收起后等 `BackdropReleaseDelayMillis` 再 `release()`，
 * 稳态零开销。这一条如果不共享，就会出现"打开加号浮层时三点面板的玻璃采不到背景"。
 */
@Composable
fun CuGlassMenuRegistrar(
    state: CuGlassMenuTriggerState,
    show: Boolean,
    onDismissRequest: () -> Unit,
    backdropHost: CuGlassMenuBackdropHost?,
    panel: @Composable BoxScope.() -> Unit,
) {
    // 本面板在共享录制层上的 owner token（0.1.63：按 token 计数，不互相覆盖）。
    val backdropToken = remember { Any() }
    // **同步**申请录制：展开动作与面板出现落在同一帧（否则第一帧采到平铺底色）。
    LaunchedEffect(show, backdropHost, backdropToken) {
        if (show) {
            backdropHost?.request(backdropToken)
            return@LaunchedEffect
        }
        // 收起后不要立刻摘录制层：面板的退场形变还要用它采样。
        delay(BackdropReleaseDelayMillis)
        backdropHost?.release(backdropToken)
    }
    DisposableEffect(backdropHost, backdropToken) {
        onDispose { backdropHost?.release(backdropToken) }
    }

    val latestPanel by rememberUpdatedState(panel)
    // ⚠️ **`onDismissRequest` 绝不能进 `DisposableEffect` 的 key**。
    //
    // 它在我们所有调用点都是一个**字面 lambda**（`{ protocolMenuVisible = false }`），
    // 每次重组都是新实例 ⇒ 把它当 key 会让这个 effect **每一帧都 dispose + 重新
    // register**。而 dispose 那一刻 `menus.remove(state)` 把登记项摘掉了，
    // `CuGlassMenuLayer` 读到的永远是空表 ⇒ **面板一帧都不会被渲染**。
    //
    // 实机症状极具迷惑性：加号图标变成了"被搬运"的那一份（`GlassTransformPopup`
    // 已经起来了、`anchorContent` 在锚点上画出了蓝色加号），但面板本体一个像素都没有。
    // 这正是"effect 每帧重启"的形状 —— 面板对象被创建过、但承载它的登记项从不稳定。
    //
    // 修法与三点按钮那条完全一致：key 只放**稳定**的东西（表 + 状态对象），
    // 回调经 `rememberUpdatedState` 取值。
    val latestDismiss by rememberUpdatedState(onDismissRequest)
    val menus = LocalCuGlassMenus.current ?: return
    DisposableEffect(menus, state) {
        menus[state] = CuGlassMenuEntry(
            anchor = state.anchor,
            isPresent = { show },
            dismiss = { latestDismiss() },
            render = { latestPanel() },
        )
        onDispose { menus.remove(state) }
    }
}

/**
 * 三点按钮走不走 glass 路径的**纯函数**判据。
 *
 * 三个条件必须同时成立，拆成纯函数是为了能被 JVM 单测钉住（`GlassMenuTest`）：
 *
 * | 条件 | 不成立时 |
 * |---|---|
 * | 设备支持 RuntimeShader（SDK≥33） | 库里的 AGSL shader 根本跑不了，必须走原生弹出层 |
 * | 用户没关掉 glass | 这是这条新动效的逃生口（`GlassPreferences.enabled`） |
 * | 存在 root 宿主 | 没有整屏 `BoxScope` 面板会被裁在顶栏里 —— 比不做还糟 |
 *
 * **注意第三条不是防御性代码**：`cuGlassMenuAvailable` 为 false 时会退回
 * `OverlayIconDropdownMenu`，功能一项不少；若强行渲染 glass 面板，用户看到的是
 * 一个贴着顶栏的 44dp 小方块，等于功能坏了。
 *
 * @param hasHost 当前是否在 [LocalCuGlassMenus] 提供的宿主作用域内。
 * @param capability 设备 + 用户偏好是否允许 glass（[isGlassFeatureEnabled] 的结果）。
 */
fun glassMenuAvailable(hasHost: Boolean, capability: Boolean): Boolean = hasHost && capability

/**
 * 观察按压但**不消费**事件。
 *
 * 为什么不能用 `interactionSource`：上游 `GlassIconButton` 在内部自建
 * `MutableInteractionSource` 且不接受外部传入（这正是它少掉按压变淡的原因）。
 * 因此在**祖先节点**上用 `PointerEventPass.Initial` 旁听：Initial 阶段由外向内，
 * 我们只读不 `consume()`，按钮自己的 `clickable`（Main 阶段、由内向外）照常拿到
 * 完整事件流 —— 点击、无障碍点击、长按都没受影响。
 *
 * 回调经 `rememberUpdatedState` 取值：lambda 变了不重启 `pointerInput` 协程，
 * 否则每帧重启会丢掉"当前正按着"的状态。
 */
private fun Modifier.observePress(onPressedChange: (Boolean) -> Unit): Modifier =
    composed {
        val latest by rememberUpdatedState(onPressedChange)
        pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    latest(event.changes.any { it.pressed })
                }
            }
        }
    }

/**
 * 把"按需录制"的 backdrop 挂到某个内容节点上（`Modifier.layerBackdrop`）。
 *
 * `host` 为 `null` 或 [CuGlassMenuBackdropHost.isActive] 为 false 时**返回原 Modifier**，
 * 因此调用点不需要写 `if`，界面也不会因为"忘了挂"而少一层录制。
 */
@Composable
fun Modifier.cuGlassMenuBackdrop(host: CuGlassMenuBackdropHost?): Modifier {
    if (host == null || !host.isActive) return this
    return this.layerBackdrop(host.backdrop)
}
