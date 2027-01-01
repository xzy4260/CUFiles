package com.cufiles.ui

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.anim.DecelerateEasing as MiuixDecelerateEasing
import top.yukonga.miuix.kmp.anim.SinOutEasing as MiuixSinOutEasing
import top.yukonga.miuix.kmp.anim.folmeSpring

/**
 * 全应用统一的动画令牌（时长 / 曲线 / 弹簧）。
 *
 * 界面代码**不允许**散落魔法数，一律从这里取值；这样后续做「全局关闭动效」
 * 只需改动本对象。
 *
 * 弹簧统一用 Miuix 自家的 [folmeSpring]（MIUI Folme 曲线），不要自己造 `spring(...)`：
 * Folme 的刚度由 `response` 反推，与系统手势/过度滚动的物理感受一致。
 */
object Motion {

    // ---------------- 时长（毫秒） ----------------

    // 页面转场的时长（`PageEnter` / `PageExit`）在下面 1.5.0 的 miuix 段落里定义 ——
    // 它们原来是 320 / 220 的两个不同值，而 miuix 用**同一个** 500ms driver 驱动两页。
    // 留在这里会造成"两个真值源"，所以整段搬走了。

    /** 通用内容淡入淡出。 */
    const val ContentFade = 260

    /** 按钮 / 图标的状态切换。 */
    const val StateChange = 200

    /** 槽位激活高亮切换。 */
    const val SlotActivate = 220

    /** 路径栏 ⇄ 面包屑的形态切换。 */
    const val PathBarMorph = 240

    /** 小悬窗的展开 / 收起。 */
    const val FloatingBarToggle = 260

    /** Snackbar 的进出。 */
    const val Snackbar = 200

    /** 列表项逐项进场的基础间隔。 */
    const val StaggerStep = 18L

    /**
     * 列表项进场的最大延迟索引（更靠后的项**不再做错峰动画**）。
     *
     * 12 → 4 的取舍：
     * - 12 的时候，第 13 行要等 12×18=216ms 才开始淡入，加上弹簧收敛总共约 600ms。
     *   这一整段时间里，滚动过程中新组合出来的行都会"闪一下"，用户感受是"列表发黏"。
     * - 收到 4：只有前 5 行错峰（最大 72ms 延迟），"逐条浮现"的节奏照样建立得起来，
     *   但窗口短了一半多，滚动很快就恢复正常。
     * - 第 6 行之后**完全不做进场动画**（不是延迟 0，而是根本不起动画），
     *   省掉每行一个 `LaunchedEffect` + `delay` 协程 + `animateFloatAsState`。
     */
    const val StaggerMaxIndex = 4

    /** 列表项「离开」的淡出时长（比进场快，避免列表看起来发黏）。 */
    const val ItemExit = 160

    /**
     * 目录读取超过这个时长才显示「读取中」指示器，避免快速读取时闪一下。
     *
     * **1.1.0 起这条延迟守的是下拉刷新指示器**（用户第 ⑧ 条：两栏顶部那条蓝色细进度条
     * 删除，所有加载态统一走下拉刷新那套动画）。180ms 是"人眼能确认它出现了"的门槛：
     * 短于它的读取（原生通道实测 8~40ms）整段都不出指示器 —— 用户只看到列表换了一次，
     * 不会看到「动画刚冒头就缩回去」的闪。
     */
    const val LoadingBarDelay = 180L

    /**
     * **骨架 / 「正在加载…」/ 刷新圆环的延迟闸门：500ms**（1.7.1 用户第 ⑥ 条）。
     *
     * ## 用户原话（两次，第二次纠正第一次的理解）
     *
     * > 「进入文件夹时如果加载时间低于 0.5s 不显示刷新动画」
     * >
     * > 「**文件夹进入动画要显示，不显示的是刷新动画**」
     *
     * 所以这一条与 [LoadingBarDelay] 是**两个不同的东西**，不能合并：
     *
     * | 元素 | 门槛 | 为什么 |
     * |---|---|---|
     * | 180ms 推入转场 | **无门槛**（点击当帧开始） | 1.7.0 第 ③ 条「点击文件夹立刻进入」—— 转场是"我点到了"的反馈，去掉就变成"点了没反应" |
     * | 骨架行 + 「正在加载…」+ 下拉圆环 | **500ms** | 用户把"刷新动画"定义为这一类；小目录进入时一帧都不该出现 |
     *
     * ## 为什么是 500 而不是 [LoadingBarDelay] 的 180
     *
     * 实机实测：原生通道进一个几百项的目录常在 **200~450ms**（`/sdcard/1` 这类
     * 1.8 万项的目录要 800ms+）。180ms 的窗口在这个量级里会让圆环"冒头 → 转半圈 →
     * 缩回"，而骨架会实打实地闪一帧 —— 正是用户抱怨的那件事。
     * 取 500ms（用户给的字面门槛）之后，本机绝大多数目录进入时**零骨架帧**。
     *
     * ## 为什么它必须与 `visualLocation` 分开
     *
     * 闸门只作用于"加载态视觉"，**绝不能**作用于 `AnimatedContent` 的 targetState ——
     * 那等于回到 1.6.1 的「I/O 与转场串行」。见 `BrowserPane` 的 `skeletonVisible` 段。
     */
    const val SkeletonGateDelay = 500L

    /**
     * 下拉刷新触发阈值（0f~1f，占满量程下 damped 位移的比例）。
     *
     * **Miuix 默认 0.25 → 0.33**（用户第 ⑥ 条「触发下拉刷新的程度再往下一点」）。
     *
     * ## 这个数字对应多少根手指的距离
     *
     * Miuix 的阻尼公式是 `x − x² + x³/3`（`SpringMath.obtainDampingDistance`），
     * 满量程 `x=1` 时位移是量程的 **1/3**。在本机（1080×2400）上：
     * ```
     * fullDragRangePx = 2400/3 = 800px
     * triggerProgressOffset = threshold × 800px
     * 再由 obtainTouchDistance 反解手指实际走过多少：
     *   threshold 0.25 → drag 200px → 手指 219px =  84dp   （Miuix 默认）
     *   threshold 0.33 → drag 264px → 手指 304px = 116dp   （本轮）
     * ```
     * 也就是说触发所需下拉从 **84dp 加深到 116dp（+38%）**。
     *
     * ## 为什么取 0.33 而不是更深
     *
     * 指示器自身的"长成"阈值是硬编码在库里的 `H × 1/6 × 1/4 = 100px`（不随
     * `refreshThreshold` 变）。触发阈值越深，"圆环已经长成、还得再拉一大截"的空档越长：
     * - 0.25：100 → 200px（空档 100px，Miuix 的默认手感）；
     * - **0.33：100 → 264px（空档 164px）** —— 明显更"沉着"，但仍是"拉一下就出结果"；
     * - 0.45：空档 260px，用户会觉得"卡住了、是不是坏了"，反而更糟。
     *
     * 误触（手指在列表顶部随意一划就刷新）在 84dp 时确实容易发生；116dp 已经超过
     * 一次普通"回顶"手势的行程，同时没有越过"以为没反应"的心理阈值。
     */
    const val PullRefreshThreshold = 0.33f

    /**
     * 下拉刷新指示器整体下移的距离（用户第 ⑦ 条）。
     *
     * 用户原话：「下拉触发的那个动画，往下挪一点点」。
     *
     * Miuix 的 `RefreshHeader` 是 `[圆环][「下拉刷新」]` 的 Column，圆环顶在 header
     * 最上沿（画布内圆心在 `circleSize / 1.8`），也就是**紧贴内容区顶边**。
     * 库没有"指示器内边距"参数，但 `PullToRefresh(contentPadding = …)` 的
     * **top** 分量只被用作 header 的 `offset`（`headerModifier = Modifier.offset
     * { contentPadding.calculateTopPadding().roundToPx() }`），**不影响列表位置**
     * —— 列表的下边界由 header 的**测量高度**决定，与这个 offset 无关。
     *
     * 8dp = 21px 的取值依据：header 满高 = `circleSize(20dp) + 36dp = 56dp`，
     * 圆环 20dp + 文字间距 6dp + 文字约 19dp ≈ 45dp，再下移 8dp 仍在 56dp 内，
     * 因此**不会把指示器压到列表第一行上**，只是让圆环离顶边多出一条可感知的缝。
     * 再大（≥14dp）时圆环会与下方的「下拉刷新」文字一起被挤出 header 矩形，
     * 展开瞬间能看到文字被裁掉半截。
     */
    val PullIndicatorTopInset = 8.dp

    // ---------------- 转场几何 ----------------

    // `PageEnterScale` / `PageExitScale`（0.94 / 0.98）在 1.5.0 **已删除**：miuix 的
    // `NavTransitions.MiuixDefault` 是**纯位移**的（新页整屏推入、旧页 1/4 视差 +
    // 0.9 alpha），不含任何整页缩放。把缩放留着会与"整屏推入"叠成一种既不是
    // miuix、也不是我们 1.4.0 观感的第三种东西（用户说的"不统一"正是这种叠加）。
    // 需要的调用点改用 [NavPageParallax] / [NavPageCoveredAlpha] / [NavPageDim]。

    /** 目录切换时整列的起始缩放：位移之外再叠一点点「推进」。 */
    const val DirectoryShiftScale = 0.985f

    /** 图标切换时的起始 / 目标缩放。 */
    const val IconSwapScale = 0.72f

    /** 列表项进场时上浮的像素量（dp 值，供 graphicsLayer 使用需乘 density）。 */
    const val ItemRevealTravelPx = 10f

    // ---------------- 曲线 ----------------

    /** 强调曲线：用于页面转场与入场。 */
    val Emphasized: Easing = FastOutSlowInEasing

    /** 标准曲线：用于状态切换。 */
    val Standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    /** 减速曲线：用于「进入」类过渡（比 FastOutSlowIn 更软）。 */
    val Decelerate: Easing = CubicBezierEasing(0f, 0f, 0.2f, 1f)

    /** MIUI 正弦输出曲线：Miuix 官方缓动，用于柔和的进入过渡。 */
    val SinOut: Easing = MiuixSinOutEasing

    // ---------------- 规格工厂 ----------------

    /** 标准 tween。 */
    fun <T> standard(durationMillis: Int = ContentFade): TweenSpec<T> =
        tween(durationMillis = durationMillis, easing = Standard)

    /** 强调 tween。 */
    fun <T> emphasized(durationMillis: Int = PageEnter): TweenSpec<T> =
        tween(durationMillis = durationMillis, easing = Emphasized)

    /** 减速 tween。 */
    fun <T> decelerate(durationMillis: Int = ContentFade): TweenSpec<T> =
        tween(durationMillis = durationMillis, easing = Decelerate)

    /** Miuix 正弦输出 tween。 */
    fun <T> sinOut(durationMillis: Int = ContentFade): TweenSpec<T> =
        tween(durationMillis = durationMillis, easing = SinOut)

    /**
     * MIUI「Folme」弹簧：Miuix 官方动效曲线。
     *
     * @param damping 阻尼比，0.8–0.9 为「柔和不过冲」；1.0 为临界阻尼（无过冲）。
     * @param response 响应时间（秒），越小越快。
     */
    fun <T> folme(
        damping: Float = Damping.Soft,
        response: Float = Response.Standard,
    ): SpringSpec<T> = folmeSpring(damping = damping, response = response)

    // ---------------- 语义化规格 ----------------

    // `pageEnter()` / `pageExit()` 的实现已搬到下方 1.5.0 的 miuix 段落
    // （返回 `TweenSpec`，不再返回 `SpringSpec`）。原因与 `PageEnter/PageExit` 相同：
    // 一个语义只留一个定义，避免"旧弹簧还在、新 tween 也进来了"的两套打架。

    /** 按钮 / 图标状态切换。 */
    fun <T> stateChange(): FiniteAnimationSpec<T> =
        tween(durationMillis = StateChange, easing = Standard)

    /**
     * 面板 / 小悬窗 / 图标形态切换的弹簧。
     *
     * ## 1.5.0（用户第 ③ 条）：`folme(0.72, 0.4)` → `folmeSpring(0.95, 0.35)`
     *
     * 改前是**欠阻尼 0.72**（明显回弹、约 2 个周期的过冲）。它被用在三种地方：
     * 顶栏笔⇄叉的旋转、底栏「同步到右栏」箭头的探出、搜索条的滑入。
     *
     * miuix 对口的、语义最近的取值是 `GlassMotion.popupEnter()`（0.8 / 0.28）与
     * 分段指示器的 `GlassMotion.default()`（**0.95 / 0.35**）。这里取后者：
     *
     * | | 改前 | 改后 |
     * |---|---|---|
     * | damping | 0.72（明显回弹） | 0.95（几乎不过冲） |
     * | response | 0.4s | 0.35s（略快） |
     * | 过冲量 | ≈ 19%（`e^{-πζ/√(1-ζ²)}`，ζ=0.72） | ≈ 0.4%（ζ=0.95） |
     *
     * 为什么必须压下过冲：这三个调用点都是**图标级**的小位移（旋转 90°、横移 8dp）。
     * 小位移下 19% 的过冲在像素上是 1~2px，但**在时间上是完整的"冲过头再回来"**——
     * 逐帧看就是"图标抖了一下"。miuix 在同类位置（底栏指示条、分段落点）用的都是
     * ζ ≥ 0.95，正是这个原因。
     *
     * 保留弹簧（而不是换成 tween）是因为它们都是**图标形态**的过渡，需要"跟手"的
     * 物理感；miuix 在这类落点上同样用 `folmeSpring` 而不是 tween。
     */
    fun <T> panelToggle(): SpringSpec<T> = folmeSpring(damping = 0.95f, response = 0.35f)

    /** 槽位激活高亮：一次轻微的缩放回弹。 */
    fun <T> slotActivate(): SpringSpec<T> = folme(damping = Damping.Crisp, response = Response.Fast)

    /** 位移（dp/px 均为 Float）。 */
    fun <T> shift(): SpringSpec<T> = folme(damping = Damping.Soft, response = Response.Standard)

    /** 整数像素偏移（用于 AnimatedContent 的 slideIn 等）。 */
    fun intOffset(): SpringSpec<IntOffset> = folme(damping = Damping.Soft, response = Response.Standard)

    /** 列表项进场的延迟（毫秒）。 */
    fun staggerDelayMillis(index: Int): Int =
        (index.coerceIn(0, StaggerMaxIndex) * StaggerStep).toInt()

    /** 列表项进场：淡入 + 轻微上浮。 */
    fun <T> itemEnter(): SpringSpec<T> = folme(damping = Damping.Soft, response = Response.Fast)

    // ---------------- 顶栏菜单触发图标（0.7.0：改由库驱动，此处已清空） ----------------

    /*
     * 0.6.0 这里放过三个手工镜像 Melox 的常量/弹簧：
     * `MenuIconOpenAlpha = 0.6f`、`MenuIconOpenScale = 0.92f`、`menuIconHandoff()`
     * = folmeSpring(0.95, 0.35)。
     *
     * **0.7.0 全部删除**，原因不是"调参不满意"，而是**它们本来就是替代品**：
     * 当时 CUFiles 用的是 Miuix 原生 `OverlayListPopup`，没有 glass 面板可挂，
     * 只能拿"图标淡到 0.6 + 收拢到 0.92"去近似 Melox 的"图标被搬进面板"。
     * 现在三点按钮直接用了 Miuix 的 `GlassIconDropdownMenu`（Melox 用的就是它），
     * 真正的动画在库里跑：
     *
     * | 这里曾手写的东西 | 现在由谁提供 |
     * |---|---|
     * | 图标按压 / 展开时 alpha → 0.6 | `GlassTopAppBarDefaults.PressedContentAlpha` |
     * | 那条弹簧 | `GlassMotion.pressDown()` / `pressUp()` |
     * | 图标"收拢"的替代感 | `GlassTransformPopup.renderAnchorContent`（复制放大搬进面板） |
     * | 面板形变 / 50px 模糊 / 80ms 溶解 | 同上 + `GlassMotion.transformBounds/transformContentMaterial` |
     *
     * 实现见 `ui/glass/GlassMenu.kt` 的 `CuGlassTopBarMenu`。
     * **不要**在这里重新加回近似参数：一旦两边同时存在，就会出现"两套动画打架"
     * （0.6.0 用户反馈的正是这种观感）。
     */

    /** 列表项离场：单纯的快速淡出（不要弹簧，避免消失的项"赖"在屏幕上）。 */
    fun <T> itemExit(): TweenSpec<T> = tween(durationMillis = ItemExit, easing = Standard)

    /** 目录切换的整列位移：比 [shift] 更快一点，避免两栏同时切目录时显得拖沓。 */
    fun <T> directoryShift(): SpringSpec<T> = folme(damping = Damping.Crisp, response = Response.Fast)

    /**
     * 目录切换的整列位移（1.0.0 起改用 tween）。
     *
     * ## 为什么从弹簧换成 tween（用户第 ③ 条：快速连点动画表现不好）
     *
     * 60fps 逐帧实测（`docs/T2-UI-POLISH.md` §3）拿着 `folme(damping=0.92,
     * response=0.25)` 在 100~300ms 内连点两个文件夹时，第二下几乎一定落在第一段
     * 转场**还没收敛**的位置。弹簧在那一刻有两个问题：
     *
     * 1. **阻尼 0.92 会过冲**。位移只有 `full/14`（≈36px，全分辨率 1080 下），
     *    过冲量相对位移是 4% 量级 —— 但**相对"已完成的距离"是 100%**：用户看到的
     *    是内容先冲过头、再弹回来一格。连点两次就是两次冲+回。
     * 2. **中途 retarget 时初速度不连续**。弹簧的目标值一变，它带着上一段的速度
     *    继续跑（这是弹簧的性质），于是第二段的起始速度可能是"上一段的过冲速度"，
     *    方向甚至与第二段相反 —— 逐帧差分里就是一次 `diff` 尖峰（实测 12.35）。
     *
     * tween 没有这两件事：它是位置关于时间的函数，retarget 时从当前值重新计时，
     * 速度归一，且**永不过冲**（[Decelerate] 单调逼近目标）。
     *
     * 180ms 的取值：`Response.Fast`=0.25s 的 spring 实测收敛点大约在 150~170ms
     * （`response` 是 Miuix 对刚度的一种反推表达，不等同于时长）。取 180ms 让
     * 「一次转场 = 11 帧」，既看得见方向，又不至于让连点的第二下等太久。
     */
    fun <T> directoryPush(): TweenSpec<T> = tween(durationMillis = DirectoryPush, easing = Decelerate)

    /**
     * 旧页在可见推入结束后继续保留组合的时长（毫秒）。
     *
     * 0.1.63：可见转场固定为 [DirectoryPush]（180ms），旧页被新的不透明页盖住后
     * 原地保留到本时长再卸载，把整列 `FileRow` 的卸载成本挪出可见动画帧。
     * **不再**延长退场位移或让旧页全宽扫过：那会让 0.5s 内返回打断
     * `AnimatedContent` 并触发另一套返回动画。
     */
    const val DirectoryOldPageRetention = 420

    /**
     * 目录推入的位移比例：新内容从右侧（返回时从左侧）推入 **1/6 栏宽**。
     *
     * `1/14 → 1/6` 是本轮针对用户第 ③ 条的核心改动。1/14 ≈ 7% 栏宽在 60fps 下
     * 每帧只走 4px，人眼读不到"两块内容在推"，只读到"闪了一下"——
     * 这就是「动画表现不好」。1/6 ≈ 17% 栏宽每帧走 ~8px，方向一眼可辨。
     *
     * **为什么加大位移不会退回"内容没了又回来"**：0.9.0 的结论是
     * 「新内容自己铺不透明底色 + 不做 fadeIn ⇒ 任何一帧都有可读内容」，
     * 那条性质由**底色**保证，与位移大小无关。而且进出两段位移现在取**同一个比例**
     * （见 `DirectoryPushHost`），两块内容移动速度相等 ⇒ 它们在任何一帧
     * 都恰好拼满整栏，连"边缘窄缝"都不会出现。
     */
    const val DirectoryPushFraction = 1f / 6f

    /** 目录推入的时长（毫秒）。见 [directoryPush]。 */
    const val DirectoryPush = 180

    /**
     * 点击文件夹后开始推入前，最多等待目标目录数据到手的宽限（毫秒）。
     *
     * 只作用于**快目录**：数据在宽限内到达就带着完整列表开始推入，把「组合 13 行」
     * 的重活放在动画起步前；超过宽限仍未就绪则照旧立即推入（占位页），不回到
     * 「点了没反应」。数值取 32ms：常见本地目录读取到手约 5~25ms，120Hz 下 4 帧以内。
     */
    const val DirectoryEnterGraceMillis = 32L

    /**
     * 文件夹行开始后台统计总大小的延迟（毫秒）。
     *
     * 0.1.62：从 150ms 调到 260ms —— 150ms 落在 180ms 进入转场内，新页一屏文件夹
     * 统计结果会在转场尾部集中回写副标题，造成连续重组 + 文本重排。260ms 时可见
     * 转场已经结束（[DirectoryPush]=180ms），只从静止画面开始补大小。
     */
    const val DirectorySizeStartDelay = 260L

    /**
     * 0.1.83：滚动期间轮询「是否仍在滚动」的间隔（毫秒）。
     * 初次启动进来上下滑动时，新进入视口的文件夹等滚动停下后再启动 statTree。
     */
    const val DirectorySizeScrollPollMillis = 48L

    /** 面包屑高亮迁移：颜色 / 字重从一段过渡到另一段。 */
    const val BreadcrumbHighlight = 220

    // =========================================================================
    // 1.7.0（用户第 ③ 条）：文件夹"立刻进入 + 渐进加载"的骨架尺寸
    // =========================================================================
    //
    // 用户原话：
    //
    // > 流畅优化，优化打断动画，确保动画完整不被打断，**点击文件夹立刻进入**，
    // > **进入后加载完成就完成**，**没完成就显示刷新动画等加载**，
    // > **加载出文件时间就立刻显示**，大小可以等加载出来后再加上
    //
    // 转场本身的令牌（[DirectoryPush] / [DirectoryPushFraction]）**一个都没动** ——
    // 它们是 1.0.0 按「快速连点」逐帧调出来的，1.7.0 只是把 targetState 提前到
    // 点击那一刻（`BrowserPane` 的 `visualLocation`），转场的形状与时长不变。
    // 新增的只有"内容还没到时画什么"这几个尺寸。

    /**
     * 骨架行里「名字条」的高度。
     *
     * 取 `listItemTitleFontSize`(15sp) 的行高量级，取整到 **14dp**：
     * - 太薄（≤10dp）读起来像分隔线，不像"一行文字的占位"；
     * - 太厚（≥18dp）会让人以为那是一块图片/缩略图占位，与真行的 15sp 字高对不上，
     *   数据到达时会有明显的"缩下去"。
     *
     * 这个值**不需要**与真行逐像素相等（骨架的意义是"这里会有一行"），
     * 但要让"骨架 → 真行"的切换看起来是**填充**而不是**替换**。
     */
    val SkeletonTitleHeight = 14.dp

    /** 骨架行里「副标题条」的高度：比名字条薄一档，对应 12sp 的副标题。 */
    val SkeletonSummaryHeight = 10.dp

    /** 骨架行里两条之间的竖向缝隙（真行里标题与副标题的间距量级）。 */
    val SkeletonBarGap = 5.dp

    /**
     * 骨架列表头部那个「无限旋转」指示器的直径。
     *
     * 20dp 与下拉刷新圆环同档（Miuix `RefreshHeader` 的 `circleSize = 20dp`）：
     * 两个指示器都出现在加载窗口里，尺寸一致才不会让其中一个看起来"更重要"。
     */
    val SkeletonSpinnerSize = 20.dp

    /** 顶部「读取中」细进度条：平滑推进，不抢注意力。 */
    fun <T> loadingBar(): TweenSpec<T> = tween(durationMillis = 420, easing = SinOut)

    /** 通用淡入淡出的 tween。 */
    fun <T> fade(): TweenSpec<T> = tween(durationMillis = ContentFade, easing = Standard)

    // =========================================================================
    // 1.5.0（用户第 ③ 条）：**除文件区外**的界面过渡统一到 miuix 官方动效
    // =========================================================================
    //
    // 用户原话：
    //
    // > **除文件区域外其余界面的过渡动画统一用 miuix 风格，不了解请分析 melox 的
    // > 过渡风格里的 miuix**
    //
    // ## 下面这些数字从哪来（不是"手调得好看"）
    //
    // 全部来自 miuix 官方源码，**逐条标了出处**。调研全文见
    // `docs/T4-MOTION-ABOUT.md` §1；这里只留结论。
    //
    // | 令牌 | miuix 出处 | 原值 |
    // |---|---|---|
    // | [navPageEnter] / [navPageExit] | `miuix-nav` `NavMotion.programmatic` | `NavSettleSpec.Tween(500, NavProgrammaticEasing)` |
    // | [navProgrammaticEasing] | `miuix-nav` `NavSettleEasing(response = 0.8f, damping = 0.95f)` | 弹簧阶跃响应烘成 Easing |
    // | [NavPageParallax] | `miuix-nav` `NavTransitions.MiuixDefault` | 被覆盖页 `translationX = -cover * width * 0.25f` |
    // | [NavPageCoveredAlpha] | 同上 | `alpha = 1f - 0.1f * cover` |
    // | [NavPageDim] | `NavDisplayEffects.Default` | `dimAmount = 0.5f` |
    // | [navContent] | `GlassMotion.navContent()` | `tween(150, CubicBezier(0.33, 0, 0.67, 1))` |
    // | [sidebarSlide] | `GlassMotion.navShowHide()` | `folmeSpring(1f, 0.3f)` |
    // | [scrimEnter] / [scrimExit] | `SheetMotion.dimEnterSpec/dimExitSpec` | `tween(300/250, DecelerateEasing(1.5f))` |
    // | [popupFadeIn] / [popupFadeOut] | `GlassMotion.fadeIn/fadeOut` | `tween(80/150, LinearEasing)` |
    // | [sheetSlide] | `SheetMotion.slideSpec()` | `folmeSpring(0.9f, 0.38f)` |
    // | [dialogEnter] / [dialogExit] | `GlassMotion.dialogEnter/dialogExit` | `folmeSpring(0.95, 0.35) / (0.95, 0.15)` |
    // | [popupEnter] / [popupExit] | `GlassMotion.popupEnter/popupExit` | `folmeSpring(0.8, 0.28) / (0.95, 0.2)` |
    //
    // ## 为什么页面转场要用"把弹簧烘成 Easing 的 tween"，而不是直接 `spring()`
    //
    // miuix 的 `NavSettleEasing` 文档本身给了理由，且与我们 1.0.0 对**文件区**转场
    // 得出的结论完全一致（见 [directoryPush] 的注释）：**活弹簧的收敛时长随距离和
    // 阈值变化，而且中途 retarget 会带着上一段的速度继续跑**。程序化页面跳转必须是
    // 定长 —— 用户点两下，第二下不该被第一段的残余速度甩出去。miuix 的做法是把
    // 欠阻尼弹簧的阶跃响应**烘成一条固定的位置曲线**，再用 500ms 的 tween 播完。
    //
    // 这也解释了为什么它"看起来像弹簧但不会弹"：曲线在 `0..1` 上单调（实测首帧
    // `f(0)=0`、末帧 `f(1)=0.99933`，中间有 48% 在 1/5 时长处 —— 极快的起步 +
    // 长而缓的尾巴），过冲被这一参数组合吃掉了。

    /**
     * miuix 程序化页面转场时长（毫秒）。
     *
     * `NavMotion.programmatic` 的默认值是 `NavSettleSpec.Tween(500, NavProgrammaticEasing)`。
     *
     * ## 比我们原来的 320/220 长很多，为什么可以接受
     *
     * 320/220 是"两段不同时长"（进 320、出 220），两页**不同步**；miuix 是**一个
     * 500ms 的 Tween 同时驱动两页**。500ms 看着长，但那条曲线把 92% 的路程压在
     * 前 250ms（`f(0.5)=0.9232`），所以**观感上的"到位时间"约 250ms**，
     * 剩下 250ms 是几乎看不见的收尾（0.92 → 0.999）。这与 Miuix 页面的实际手感一致。
     */
    /**
     * **前进**（push）一次转场的总时长（毫秒）—— 0.1.21 /第四次。
     *
     * ## 出处：`NexioSchedule` `ui/navigation/AppNavHost.kt:443`
     *
     * ```kotlin
     * internal const val NAV_ENTER_DURATION = 600
     * internal const val NAV_EXIT_DURATION  = 320
     * ```
     *
     * ⚠️ **这两个常量的语义必须先读准**（这里最容易搞错，搞错了就变成 1.4.0 那种
     * "两页两套时长"）：
     *
     * | 常量 | 指的是 | 不是 |
     * |---|---|---|
     * | `NAV_ENTER_DURATION` | **push 这一整段转场**的时长（两页由同一个 `progress` 驱动） | 不是"新页用 600、旧页也单独 600" |
     * | `NAV_EXIT_DURATION` | **pop 这一整段转场**的时长（同样两页同一个 `progress`） | 不是"退出页比进入页快" |
     *
     * 证据是它的调用点（`AppNavHost.kt:186-193`）—— 只有**一个** `LaunchedEffect`
     * 按路由方向二选一：
     *
     * ```kotlin
     * LaunchedEffect(router.current) {
     *     if (router.lastDirection == NavDirection.Pop) settleExit()   // 用 NAV_EXIT_DURATION
     *     else playEnter(...)                                          // 用 NAV_ENTER_DURATION
     * }
     * ```
     *
     * 也就是说：**push 全程 600ms、pop 全程 320ms，各自内部两页同钟**。
     *
     * ## 为什么这给出了"进慢出快"的层次，而 CUFiles 原来没有
     *
     * CUFiles `1.7.2` 是 `NavPage=500` / `NavPagePop=520` —— **两个数几乎相同**。
     * 用户来回四次说"返回不对"，其中一层原因正是：**来回一个速度，没有层次**。
     * 参考实现是 600 vs 320（1.88 倍差），进入长尾慢慢收，返回利落收住。
     *
     * ## ⚠️ 与用户 1.7.0 那句话的关系（必须知道，见 [NavPagePop]）
     *
     * 用户 1.7.0 原话是「返回动画**过快**」。本条把 pop 从 520 压到 320 —— 字面上
     * 与那句话**相反**。完整的裁定依据与实测数字写在 [NavPagePop] 的注释里，
     * **不要**在没有读完那一段的情况下把 320 改回去或改更小。
     */
    // 0.1.59 用户反馈：设置/关于“进入动画偏慢、返回偏快且顿一下”。
    // 进入 600→420（−30%），返回 320→400（+25%）；两页仍同钟同曲线，
    // 进入仍严格长于返回（不变式由 MotionTokensTest 保持）。
    const val NavPagePush = 420

    const val NavPage = NavPagePush


    /**
     * **返回**（pop）的时长（毫秒）—— 1.7.0 用户第 ① 条。
     *
     * 用户原话：
     *
     * > 「设置页的过渡风格的**返回动画过快**（进入动画没问题），调整」
     *
     * ## 改前：进 / 出共用 500ms，而这不是"返回飞快"的原因（实测排除）
     *
     * 改前 `PageExit` 就是 `NavPage = 500`，`navPageExit()` 与 `navPageEnter()` 返回
     * **完全相同**的 `TweenSpec`。也就是说**时长本来就不对称地短**这条假设不成立 ——
     * 逐帧实测（`docs/T1-BACK-ANIM-GRANT.md` §1）同样确认两侧 motion window 同量级。
     *
     * ## 真正的原因：**返回时用户盯着的那一页只走 1/4 屏**
     *
     * `NavTransitions.MiuixDefault` 的几何里有**两个**位移量：
     *
     * | | 前进（push） | 返回（pop） |
     * |---|---|---|
     * | 正在离开的那一页 | 0 → -w/4（被盖住） | 0 → +w（整屏飞出） |
     * | **用户接下来要用的那一页** | +w → 0（**整屏推入**） | -w/4 → 0（**只走 1/4**） |
     *
     * 前进时，用户盯着的是"新进来那一页"，它走满整屏 1080px；
     * 返回时，用户盯着的是"被揭开的那一页"（他要回去的地方），它**只走 270px**。
     * 同样的 500ms 里，眼睛追踪的那块内容位移只有前进的 **1/4** ⇒ 读起来就是
     * "一闪而过"。这才是"进入没问题、返回过快"的机制。
     *
     * ## 所以改两处（都只作用于返回，进入一行不动）
     *
     * 1. **时长**：500 → [NavPagePop]（720ms）。让"飞出去"的那一页慢 30%
     *    （2.16 → 1.50 px/ms）。
     * 2. **几何**：被揭开的那一页从 -w/[NavPagePopRevealInv] 归位（0.5 ⇒ 半屏 540px），
     *    见 [NavPagePopReveal]。
     *
     * ## 为什么 720 而不是更大
     *
     * 720/500 = 1.44×。再往上（≥800）时，那条曲线的"快起长尾"特性会让用户觉得
     * "点完返回之后还要等一下才动完"，从"过快"变成"发黏" —— 那正是 1.0.0 在文件区
     * 已经被否掉的另一头。720 是"能明确感到慢了一档、但不到拖沓"的档位。
     *
     * ## ⚠️ 1.7.2（用户第三次报修）：720 的**补偿前提已经消失**，回到 520
     *
     * 用户原话（两个**不同**的症状，不许当成一件事修）：
     *
     * > 「返回动画依然怪怪的，关于页返回和设置页返回都很奇怪，其中**设置页是触发返回
     * > 有延迟**，**关于页是观感不太对，不够丝滑**」
     *
     * ### 720 当初补的是什么，以及它为什么现在变成了负担
     *
     * [NavPagePop] 在 1.7.0 是**为几何补偿而加**的：当时返回时"用户盯着的那一页"
     * （被揭开页）只走 `w/4`，行程短 4 倍，所以用更长的时长去"追"回可读性
     * （见上面 1.7.0 那段推导）。
     *
     * **1.7.1 已经把退出页改回整屏 `1.0w`**（[NavPagePopCover]），行程完全恢复。
     * 也就是说：**时长补偿的对象已经不存在了，补偿却还留着。**
     *
     * 用数字把这句"补偿过量"说清楚（行程 = 1080px，哲学同一条曲线
     * `navProgrammaticEasing`，只换时长）：
     *
     * | | 前进（用户三次说"没问题"） | 返回 @720 | 返回 @**520** |
     * |---|---|---|---|
     * | 行程 | 1080px | 1080px | 1080px |
     * | 平均速度 | 2.16 px/ms | **1.50 px/ms** | **2.08 px/ms** |
     * | 首帧位移（16.7ms） | 31.4px | **15.9px** | 22.1px |
     * | 前 50ms 走过的比例 | 18.97% | **10.59%** | 14.5% |
     * | 到 99% 行程 | 375ms | **540ms** | 390ms |
     * | 尾段"每帧 <3px"的帧数 | 7（117ms） | **13（217ms）** | 7（117ms） |
     *
     * 三处可感知的后果，精确对应用户这两句话：
     *
     * 1. **首帧只走 15.9px**（前进是 31.4px）⇒ 按下后头两帧"几乎没动" ⇒
     *    用户读成 **「触发返回有延迟」**。注意这**不是**代码里有什么耗时操作 ——
     *    是同一个 `v(0)=0` 的曲线被拉长 44% 后，**可见起步被压掉一半**。
     * 2. **末段 217ms 只走最后 1%**（每帧 <3px，人眼判为静止）⇒ 动画"停住了
     *    一下才到位" ⇒ 用户读成 **「不够丝滑」**。
     * 3. 峰值速度 107px/帧 → 当 500ms 时是 107px/帧，720ms 时掉到 75px/帧 ⇒
     *    整个动作**发软**，没有 MIUI 那种"一把推到位"的干脆。
     *
     * ### 为什么是 520 而不是直接回到 500
     *
     * 520 只比前进多 4%：**严格长于** `NavPage`（`MotionTokensTest` 的
     * "返回不许比进入快"那条不变式仍然成立），但差距已经回到"同一条手感"的量级。
     * 0.96 的速度比在观感上等于相等，而它保留了用户 1.7.0 那句话的字面语义
     * （「返回不要比进入快」）—— 用户在 1.7.0 说"过快"时，**行程只有 1/4**；
     * 行程恢复后，同速度就是同体感。
     *
     * ## ⚠️ 0.1.21（用户第四次）：520 → **320**，并把"进慢出快"的层次补上
     *
     * 用户第 1.7.2 轮之后**仍然**说「返回动画依然没做好，不流畅，改进」。本轮
     * 参考 `NexioSchedule`（`AppNavHost.kt:443-444`）：
     *
     * | 方向 | 参考实现 | CUFiles 1.7.2 | CUFiles 0.1.21 |
     * |---|---|---|---|
     * | push（一次转场） | **600ms** | 500ms | **600ms**（[NavPagePush]） |
     * | pop（一次转场） | **320ms** | 520ms | **320ms** |
     *
     * 参考实现是 **1.88 倍的"进慢出快"**；CUFiles 原来是 500/520 ——
     * **来回一个速度**，没有层次。这正是"不流畅"在**时间维度**上的残余：
     * 同一对页面来回一次，两个方向的节奏完全一样，读起来像同一段动画放了两次。
     *
     * ### 为什么这**不**与用户 1.7.0 那句「返回过快」冲突 —— 以及它为什么有风险
     *
     * 用户 1.7.0 说"过快"时，被揭开页的行程只有 **0.25w**（当时的 `MiuixDefault` 原值）；
     * 1.7.0 把行程补到 0.5w、时长补到 720，**两个补偿叠在了一起**。1.7.2 撤掉了
     * 时长补偿（720→520），本轮又把行程补偿撤掉（0.5w→0.25w）——
     *
     * ⚠️ **也就是说：本轮之后，"返回更快"的两条补偿全部消失了。** 320ms 在
     * 1080px 屏上的首帧位移是 **70.2px**（比 push 的 22.5px 大 3.1 倍），
     * 到 99% 行程只需 **240ms**（push 是 449ms）。
     *
     * 这是**有意为之**（参考实现就是这样：退出要利落），但它与用户 1.7.0 那句话
     * 字面相反。**如果用户第五次说"返回太快"，唯一正确的处置是把本值往回调
     * （400~520 区间），绝不要再去动 [NavPagePopReveal] 或时长以外的东西** ——
     * 几何（0.25 = 对称）是结构性的，时长长的只是手感。
     *
     * ### 为什么不是"enter 600 / exit 320"（一个容易犯的误读）
     *
     * `NAV_ENTER_DURATION` / `NAV_EXIT_DURATION` **不是**"同一次转场里两页各自的时长"，
     * 而是"push 这一整段 / pop 这一整段"的时长（见 [NavPagePush] 的调用点证据）。
     * 若理解反了，写成 enter=600 + exit=320 同时作用于**同一次**转场，两页会脱节
     * （先到的那页在另一页还在动时定住）—— 那正是 1.4.0 的病。
     * 所以本工程保持"一次转场 = 一个时长 + 两页同钟"，由 [navPageEnter] /
     * [navPageExit] 的 `forward` 参数统一取 [NavPagePush] 或本值。
     */
    /**
     * ## ⚠️ 0.1.64（用户第五次）：400 → **480**，返回明确放慢一档但仍不拖沓
     *
     * 用户原话：*「进入设置，然后进入关于，又一路返回去，这个返回动画过快，
     * 但注意也不要过慢（主要视觉上不是很连贯），修复」*。
     *
     * 0.1.59 把 push 从 600ms 压到 420ms、pop 从 320ms 提到 400ms 后，
     * 返回只比前进快 20ms：用户在设置/关于一路返回时明显感到"回来过快、
     * 衔接不连贯"。本值取 480ms：
     * - 比 push（420ms）长 **14%**，返回有可感知的节奏差，不再"一闪而过"；
     * - 仍远低于 720ms 那种"发黏"的档位，不会从"过快"滑成"过慢"；
     * - 曲线与几何一个字都不改，只调这一处时长（两页仍共用同一个 driver）。
     *
     * ## 不要再把返回调回 320/400
     *
     * 若再收到"返回太快"，按本节的 480ms 再往上最多到 520ms；再长就会重新出现
     * 长尾停滞、触发延迟的观感。**不要**去动几何（`NavPagePopReveal` 0.25）或曲线。
     */
    const val NavPagePop = 480
    const val AboutPop = 530

    /** [NavPage] 的别名，供旧调用点（`PageEnter`）平滑迁移。 */
    const val PageEnter = NavPage

    /**
     * 旧的"退出时长"别名 —— **1.7.0 起指向 [NavPagePop]**。
     *
     * 保留这个名字（而不是删掉）是因为 `UiPolishTokensTest` 用 `PageExit` 表达
     * "文件区转场必须比页面转场短"这条边界；它现在自然更成立了（vs 720 而不是 500）。
     */
    const val PageExit = NavPagePop

    /**
     * miuix 页面转场的位移比例：**整屏宽**。
     *
     * `NavTransitions.MiuixDefault`：`translationX = sign * (-d) * width`（`d` 从 -1 到 0）。
     * 也就是说新页**从屏幕右边缘整页推入**，而不是我们原来的 1/8 屏宽轻推。
     *
     * ⚠️ **这条只用于"整页"转场（设置 / 关于 / 授权 / 引导）**。文件区的双栏推入
     * 用的是 [DirectoryPush]（180ms + 1/6 栏宽 + 不透明推入），**不要**把这条
     * 混进 `BrowserPane` —— 那里一栏只有半屏宽，整栏推入会变成"内容消失又回来"。
     */
    const val NavPageFullWidth = 1f

    /**
     * 被覆盖页的视差比例：向起始边退 **1/4 屏宽**。
     *
     * 同上出处。它比"整页也一起横移"轻得多 —— 这正是 MIUI/HyperOS 的"新页盖上来、
     * 旧页往里缩一点"的层次感来源。
     */
    const val NavPageParallax = 0.25f

    /**
     * **下层**那一页的行程（屏宽比例）—— 前进与返回**共用同一个数**。
     *
     * ## 0.1.21（用户第四次「返回动画依然没做好，不流畅」）：0.5 → **0.25**
     *
     * ## 参考实现的几何：一张表说清（`NexioSchedule` `AppNavHost.kt:271-276`）
     *
     * ```kotlin
     * val fraction: () -> Float = when {
     *     isTop         -> ({ 1f - progress.value })          // 栈顶：1 → 0（push）或 0 → 1（pop）
     *     isDirectUnder -> ({ -NAV_PARALLAX * progress.value })  // 直接下层：0 → −0.24 或 −0.24 → 0
     *     else          -> ({ -NAV_PARALLAX })                // 更深层：恒 −0.24
     * }
     * ```
     *
     * `NAV_PARALLAX = 0.24f`（`NavTransitionState.kt:74`，`iosMain` 也直接引用它 ——
     * 唯一真源）。按方向展开：
     *
     * | | 栈顶那页 | 下层那页 |
     * |---|---|---|
     * | **push**（p 0→1） | `+1.00w → 0`（**行程 1.0w**，进入） | `0 → −0.25w`（**行程 0.25w**，被盖住） |
     * | **pop**（p 1→0） | `0 → +1.00w`（**行程 1.0w**，飞出） | `−0.25w → 0`（**行程 0.25w**，被揭开） |
     *
     * **一句话：栈顶那页永远走满 1.0w，下层那页永远只走 0.25w —— 两个方向用的是
     * 同一个数，代码里没有"返回专用"的行程。**
     *
     * ## 为什么 1.7.0 把它改成 0.5 是错的（这就是"改了四次"的残留根因）
     *
     * 1.7.0 的诊断是「返回时用户盯着的那页只走 w/4，读起来一闪而过」，于是把
     * 被揭开页补到 **0.5w**。诊断**是对的**，但结论错了 ——
     *
     * | | push 下层行程 | pop 下层行程 | 同一个手势的正反两向 |
     * |---|---|---|---|
     * | 参考实现 | 0.24w | **0.24w** | **同速** ✅ |
     * | CUFiles 1.7.2 | 0.25w（[NavPageParallax]） | **0.50w** | **返回时下层动得快一倍** ❌ |
     *
     * 一个手势的推入与弹出是**互逆动作**，被覆盖层必须用同一个行程 —— 否则用户
     * 在同一块内容上来回一次，会看到"下层被推开的速度"和"它滑回来的速度"不一样。
     * 这不是口味问题，是**速度不对称**：逐帧看就是返回时下层"抢跑"。
     *
     * ## 为什么回到 0.25 **不会**把 1.7.1 修掉的"终点硬切"带回来
     *
     * 1.7.0 的硬切来自**两页行程之和恒为 w**（`Cover = 1 − Reveal`）—— 那让退出页
     * 在 `t=1` 停在 `+0.5w`，被 `AnimatedContent` 删掉时右半屏一帧换页。
     *
     * **本条与那个等式无关**：退出页（栈顶）的行程由 [NavPagePopCover] 单独决定，
     * 它**仍然是整屏 1.0w**，`t=1` 时完全出屏。现在两者之和是
     * `0.25 + 1.0 = 1.25 > 1`，多出的 **0.25 是重叠**（参考实现的量级也正是 0.25）。
     *
     * | t | 退出页 | 被揭开页 | 屏幕 |
     * |---|---|---|---|
     * | 0 | 0 | −0.25w | 设置页铺满 |
     * | 0.5 | +0.5w | −0.125w | 两页重叠过渡（重叠 0.375w，不露底） |
     * | **1** | **+1.0w（已出屏）** | **0（铺满）** | 浏览器，**无硬切** ✅ |
     *
     * ## 与 [NavPageParallax] 的关系：**刻意是同一个数**
     *
     * `NavPagePopReveal == NavPageParallax == 0.25` 不是巧合，是契约：
     * 一条是"push 时下层退到哪"，一条是"pop 时下层从哪归位"，它们必须是同一个数，
     * 否则就是上面那张表第二行的病。`MotionTokensTest` 有一条断言钉住这个等式。
     *
     * 前进方向**只有这一处变化**（下层 0.25 没动），用户三次说"进入没问题"仍然成立。
     */
    const val NavPagePopReveal = NavPageParallax

    /**
     * 返回时"飞出右边"的那一页的行程（屏宽比例）—— **1.7.1 起是整屏**。
     *
     * ## 为什么 1.7.0 的 `1 - NavPagePopReveal`（0.5）是错的
     *
     * 那条等式只保证**中途**两页拼满屏幕，没管**终点**。`AnimatedContent` 在 `t=1`
     * 把退出的那页移出组合 —— 那一刻它还在 `+0.5w`，也就是**右半屏仍是设置页**；
     * 下一帧它被删掉，右半屏一帧之内换成浏览器 ⇒ **一次硬切**。
     *
     * miuix 的 `MiuixDefault` 里顶位页走的是**整屏**（`translationX = sign*(-d)*width`，
     * `d: 0 → -1` ⇒ `0 → +w`），所以它 `t=1` 时已完全移出视口，删掉它没有任何视觉事件。
     * **"走满整屏"不是口味，是终点干净的充要条件。**
     *
     * | t | 退出页 | 被揭开页 | 屏幕 |
     * |---|---|---|---|
     * | 0 | 0 | −w/2 | 设置页铺满 |
     * | 0.5 | +w/2 | −w/4 | 两页重叠过渡 |
     * | **1** | **+w**（已出屏） | **0**（铺满） | 浏览器，**无硬切** |
     *
     * 与 [NavPagePopReveal] 之和现在是 **1.5 > 1**：多出来的 0.5 是**重叠**，
     * 中途不会露底（miuix 原版也有 0.25 的重叠，这正是它"紧凑"的来源）。
     */
    const val NavPagePopCover = 1f

    /** 被覆盖页的自身透明度衰减：`1 → 0.9`（miuix 原值 `1f - 0.1f * cover`）。 */
    const val NavPageCoveredAlpha = 0.1f

    /**
     * 被覆盖页上那层遮罩的最大不透明度（miuix `NavDisplayEffects.dimAmount` 默认 0.5）。
     *
     * ## 为什么必须真的画一层黑，而不是靠 alpha
     *
     * 我们的每一页都**自己铺了不透明底色**。对一个不透明层调 `alpha`，它下面透出来的
     * 是**同色的窗口底**（`colors.surface`）—— 合成结果与原来**一模一样**，
     * 等于没做（这一点在改前改后的逐帧对比里实测确认过：纯 alpha 方案下被覆盖页的
     * 像素值一帧都没变）。miuix 之所以能用 `alpha = 0.9` 就够，是因为它下面还有一层
     * 独立的 `dimAmount = 0.5` 遮罩在干活。
     *
     * 所以这里照 miuix 的真实做法：在**被盖住的那一页内部**叠一层黑色遮罩
     * （`AppNavHost` 的 `PageScrim`），不是给整页调 alpha。
     */
    const val NavPageDim = 0.5f

    /** 页面进入的位移方向常量（正 = 从右/末尾边进入）。 */
    const val NavForward = 1

    /** 页面返回的位移方向常量。 */
    const val NavBackward = -1

    /**
     * miuix 程序化转场曲线：欠阻尼弹簧的**阶跃响应**，烘成一条固定 Easing。
     *
     * ## 逐字移植（不是近似）
     *
     * 源：`miuix-nav` `top/yukonga/miuix/kmp/nav/runtime/NavSettleEasing.kt`，
     * `NavSettleEasing(response = 0.8f, damping = 0.95f)`，也就是
     * `NavProgrammaticEasing` 那个常量。公式：
     *
     * ```
     * omega = TAU / response
     * k     = omega²
     * c     = damping * 2 * TAU / response
     * w     = sqrt(4k − c²) / 2
     * r     = −c / 2
     * c2    = r / w
     * f(t)  = exp(r·t) · (−cos(w·t) + c2·sin(w·t)) + 1
     * ```
     *
     * ## 为什么自己实现而不是从库里 import
     *
     * `NavProgrammaticEasing` 在 **`miuix-nav`** 构件里，而本工程只依赖
     * `miuix-ui / miuix-preference / miuix-glass / miuix-blur`（见
     * `gradle/libs.versions.toml`）—— 为一条曲线引入整个导航库（它会引入
     * `NavDisplay` 与它自己的一套返回栈语义，会和我们的 `NavBackStack` 抢真值源）
     * 不值得。这里把数学**原样**抄下来，并在 `MotionTokensTest` 里钉住
     * `f(0)=0` / `f(1)≈0.9993` / 单调 / `f(0.2)≈0.479` 四个特征点 ——
     * 抄错了测试会红。
     */
    val navProgrammaticEasing: Easing = run {
        val response = 0.8f
        val damping = 0.95f
        // ⚠️ miuix 源码里的 `TAU` 是 `2π`，而阻尼项的系数是 `2 * TAU`（即 4π）。
        // 这里最容易抄错的一处：写成 `2 * PI`（只等于一个 TAU）会让 c 少一半，
        // 曲线立刻从"0.2 处 0.479"变成"0.2 处 0.66"，并在 0.3 处越过 1 再回落 ——
        // 也就是变成一条**会过冲**的曲线。实装时正是踩了这一处，
        // `MotionTokensTest` 的两条特征点断言当场抓了出来。
        val omega = 2.0 * Math.PI / response
        val k = omega * omega
        val c = damping * 2.0 * (2.0 * Math.PI) / response
        val w = Math.sqrt(4.0 * k - c * c) / 2.0
        val r = -c / 2.0
        val c2 = r / w
        Easing { fraction ->
            val t = fraction.toDouble()
            (Math.exp(r * t) * (-Math.cos(w * t) + c2 * Math.sin(w * t)) + 1.0).toFloat()
        }
    }

    /**
     * 一次整页转场的**时长**（毫秒）—— 两页共用这一个数。
     *
     * 这是"方向 → 时长"的**唯一取值点**：`AppNavHost` 的 `enter` 与 `exit` 两个
     * `slide*Horizontally` 都从这里拿同一个值（同一个 `forward`），因此**不可能**
     * 出现"一页 600、另一页 320"那种脱节。
     *
     * @param forward `true` = 前进（[NavPagePush] 600）；`false` = 返回（[NavPagePop] 320）。
     */
    fun navPageDuration(forward: Boolean): Int = if (forward) NavPagePush else NavPagePop

    fun <T> aboutReturn(): TweenSpec<T> = tween(durationMillis = AboutPop, easing = navProgrammaticEasing)

    /**
     * 整页转场的**进入**曲线（miuix `NavProgrammaticEasing`）。
     *
     * 返回 `TweenSpec` 而不是 `SpringSpec`，见上面"为什么用 tween"的说明。
     *
     * @param forward `true` = 前进（push，用 [NavPagePush]）；`false` = 返回（pop，
     *   用 [NavPagePop]）。**一次转场里两页必须吃同一个 `forward`** —— 它们由
     *   同一次转场驱动，若一页 600ms、另一页 320ms，先到的那页会在另一页还在动的时候
     *   定住，逐帧看就是"两页脱节"（1.4.0 那套"两页两参数"的病，这里不能复发）。
     *   调用点 `AppNavHost` 的 enter / exit 都从同一个 `forward` 取值。
     */
    fun <T> navPageEnter(forward: Boolean = true): TweenSpec<T> =
        tween(
            durationMillis = navPageDuration(forward),
            easing = navProgrammaticEasing,
        )

    /**
     * 整页转场的**退出**曲线。
     *
     * ⚠️ 它**恒与 [navPageEnter] 同长**（同一个 `forward` ⇒ 同一个
     * [navPageDuration]）。**不要**在这里再引入"退出比进入快"的第二套时长：
     * 参考实现里 `NAV_ENTER_DURATION` / `NAV_EXIT_DURATION` 是**整段转场**的时长，
     * 不是同一段里两页各自的时长（证据见 [NavPagePush] 的调用点）。
     *
     * ## 曲线**仍然**是同一条 [navProgrammaticEasing]，本轮（第四次）也不改
     *
     * 1.7.2 曾给人给返回单独配一条"更快起手"的曲线，实测算完就被推翻
     * （首帧从 29px 变 162px = 516%，读起来是"闪一下"）。**那次的否决记录仍然有效**：
     * 若将来要调返回的起手手感，**先改曲线形状再量首帧**，不要直接换 bezier。
     * 本轮动的是**时长**（[NavPagePop] 520 → 320）与**几何**（[NavPagePopReveal]
     * 0.5 → 0.25），曲线一个字没改。
     *
     * @param forward 语义同 [navPageEnter]：一次转场里两页必须传**同一个**值。
     */
    fun <T> navPageExit(forward: Boolean = true): TweenSpec<T> =
        tween(
            durationMillis = navPageDuration(forward),
            easing = navProgrammaticEasing,
        )

    /** 旧名 → 新实现（[pageEnter] 曾经是 `folme(0.85, 0.55)`，见本对象顶部的对照表）。 */
    fun <T> pageEnter(forward: Boolean = true): TweenSpec<T> = navPageEnter(forward)

    /** 旧名 → 新实现（语义同 [navPageExit]）。 */
    fun <T> pageExit(forward: Boolean = true): TweenSpec<T> = navPageExit(forward)

    /**
     * 导航内容的颜色 / 数值渐变：`tween(150, CubicBezier(0.33, 0, 0.67, 1))`。
     *
     * 出处 `GlassMotion.navContent()` / `navContentFloat()`：底栏指示条填充、
     * 被选中的目标项染色 —— "选中态追过去"的那条曲线。
     */
    fun <T> navContent(): TweenSpec<T> =
        tween(durationMillis = 150, easing = CubicBezierEasing(0.33f, 0f, 0.67f, 1f))

    /**
     * 抽屉 / 导航栏的显隐弹簧：`folmeSpring(damping = 1f, response = 0.3f)`。
     *
     * 出处 `GlassMotion.navShowHide()`。**临界阻尼**（damping = 1）⇒ 不过冲，
     * 所以抽屉滑到底是"贴住"而不是"撞一下再弹回来"。
     */
    fun <T> sidebarSlide(): SpringSpec<T> = folmeSpring(damping = 1f, response = 0.3f)

    /**
     * 遮罩（scrim）淡入：`tween(300, DecelerateEasing(1.5f))`。
     *
     * 出处 `SheetMotion.dimEnterSpec()`（`SheetDecelerate = DecelerateEasing(1.5f)`）。
     * 遮罩比面板慢、且是减速曲线：面板先到，画面随后暗下来。
     */
    fun <T> scrimEnter(): TweenSpec<T> = tween(durationMillis = 300, easing = MiuixDecelerateEasing(1.5f))

    /**
     * 遮罩淡出：`tween(250, DecelerateEasing(1.5f))`。
     *
     * 出处 `SheetMotion.dimExitSpec()`。比 [scrimEnter] 短 50ms —— 关闭要利落。
     */
    fun <T> scrimExit(): TweenSpec<T> = tween(durationMillis = 250, easing = MiuixDecelerateEasing(1.5f))

    /**
     * 弹层淡入：`tween(80, LinearEasing)`。
     *
     * 出处 `GlassMotion.fadeIn()`。注释原文值得记下来：**"不透明度不做弹簧"** ——
     * 淡入比它自己的几何收敛更快，于是"面板已经在动了、但已经能读"。
     */
    fun <T> popupFadeIn(): TweenSpec<T> = tween(durationMillis = 80, easing = LinearEasing)

    /** 弹层淡出：`tween(150, LinearEasing)`（`GlassMotion.fadeOut()`）。比淡入慢一倍。 */
    fun <T> popupFadeOut(): TweenSpec<T> = tween(durationMillis = 150, easing = LinearEasing)

    /** 底部弹层滑动：`folmeSpring(0.9f, 0.38f)`（`SheetMotion.slideSpec()`）。 */
    fun <T> sheetSlide(): SpringSpec<T> = folmeSpring(damping = 0.9f, response = 0.38f)

    /**
     * 底部弹层滑动进度的**可见性阈值**（0.1.22 新增）。
     *
     * 出处：miuix `layout/SheetMotion.kt`
     *
     * ```kotlin
     * internal const val SHEET_PROGRESS_THRESHOLD = 0.00005f
     * ```
     *
     * 库注释原文：0.9 的滑动弹簧的过冲只有行程的 **0.15%**（手机上是几个像素），
     * 而弹簧默认的 `visibilityThreshold = 0.01f` 会在**过零点**就判定收敛 ——
     * 那一点点过冲会被整段剪掉，于是"落定"变成"停住"。
     *
     * 为什么单独一个常量而不是直接写在 [sheetSlideProgress] 里：`MotionTokensTest`
     * 要能对着 miuix 源码逐字核对（`0.00005f` vs `0.00005f`），而不是核一个
     * 藏在函数体里的字面量。
     */
    const val SheetSlideProgressThreshold = 0.00005f

    /**
     * 底部弹层滑动的弹簧：与 [sheetSlide] 同一条（`folmeSpring(0.9f, 0.38f)`），
     * 但带上 miuix 的 [SheetSlideProgressThreshold]。
     *
     * ## 为什么需要它（而不是复用 [sheetSlide]）
     *
     * [sheetSlide] 给 `OverlayBottomSheet` 这类"库自己驱动"的场景用（库内部会把
     * 阈值补上）。我们 0.1.22 的配置界面是**自己驱动一条 `Animatable<Float>` 进度**
     * （见 `ui/glass/CuSheetPopup.kt`），`animateTo` 用的是我们传进去的那个 spec ——
     * 用 [sheetSlide] 就会以 0.01 收尾，把 miuix 那 0.15% 的过冲剪掉。
     * 逐帧看是"面板最后 2~3 帧静止在那里"（少了一点点"落定"的物理感）。
     */
    /**
     * 底部弹层滑动的弹簧：与 [sheetSlide] 同一条（`folmeSpring(0.9f, 0.38f)`），
     * 但带上 miuix 的 [SheetSlideProgressThreshold]。
     *
     * ## 为什么需要它（而不是复用 [sheetSlide]）
     *
     * [sheetSlide] 给 `OverlayBottomSheet` 这类"库自己驱动"的场景用（库内部会把
     * 阈值补上）。我们 0.1.22 的配置界面是**自己驱动一条 `Animatable<Float>` 进度**
     * （见 `ui/glass/CuSheetPopup.kt`），`animateTo` 用的是我们传进去的那个 spec ——
     * 用 [sheetSlide] 就会以 0.01 收尾，把 miuix 那 0.15% 的过冲剪掉。
     * 逐帧看是"面板最后 2~3 帧静止在那里"（少了一点点"落定"的物理感）。
     */
    fun <T> sheetSlideProgress(): SpringSpec<T> =
        folmeSpring(
            damping = 0.9f,
            response = 0.38f,
            // 阈值只有对 Float 才有意义（miuix 就是在 `AnimationSpec<Float>` 上用它的）；
            // 对别的 T 传 `null` 退回框架默认，语义与 miuix 源码一致。
            visibilityThreshold = SheetSlideProgressThreshold as T?,
        )

    /**
     * 0.1.69：底部面板**退出**时的提前收尾阈值。
     *
     * 用户反馈：「添加网络存储那个面板的关闭动画到最底下时会停顿一下再关掉」。
     *
     * 进入仍用 [sheetSlideProgress]（0.00005f，保留 miuix 的过冲与落定感）；退出时
     * 面板只需要滑出安全区底边，不需要把弹簧尾段（0.02 → 0.00005 约 0.4s）也播完 ——
     * 那段尾段在屏幕上表现为面板已贴底后还剩 1~2% 的细条长时间不动，就是「停顿一下」。
     * 退出改以 0.02f 收敛，配合 [CuSheetPopup] 把进度 [0.02, 1] 映射回 [0, 1]：
     * 到 0.02 时面板已完全在安全区底边以下，随即移除 —— 无停顿、无跳变。
     */
    const val SheetSlideExitCutoff = 0.02f

    /** 底部弹层**退出**用弹簧：与进入同一条 0.9/0.38，但以 [SheetSlideExitCutoff] 提前收尾。 */
    fun <T> sheetSlideExitProgress(): SpringSpec<T> =
        folmeSpring(
            damping = 0.9f,
            response = 0.38f,
            visibilityThreshold = SheetSlideExitCutoff as T?,
        )

    /** 弹窗进入：`folmeSpring(0.95f, 0.35f)`（`GlassMotion.dialogEnter()`）。 */
    fun <T> dialogEnter(): SpringSpec<T> = folmeSpring(damping = 0.95f, response = 0.35f)

    /** 弹窗退出：`folmeSpring(0.95f, 0.15f)`（`GlassMotion.dialogExit()`）。 */
    fun <T> dialogExit(): SpringSpec<T> = folmeSpring(damping = 0.95f, response = 0.15f)

    /** 小浮层进入：`folmeSpring(0.8f, 0.28f)`（`GlassMotion.popupEnter()`）。 */
    fun <T> popupEnter(): SpringSpec<T> = folmeSpring(damping = 0.8f, response = 0.28f)

    /** 小浮层退出：`folmeSpring(0.95f, 0.2f)`（`GlassMotion.popupExit()`）。 */
    fun <T> popupExit(): SpringSpec<T> = folmeSpring(damping = 0.95f, response = 0.2f)

    /**
     * 启动页（欢迎页）入场弹簧：**临界阻尼**。
     *
     * 出处：Melox `WelcomeScreen.kt` 的
     *
     * ```kotlin
     * private fun welcomeSpring(response: Float) = spring<Float>(
     *     dampingRatio = 1f,
     *     stiffness = (2f * PI.toFloat() / response).let { it * it },
     * )
     * ```
     *
     * 展开后与 `folmeSpring(damping = 1f, response)` **完全等价**（同一个刚度公式、
     * 同一个阻尼比）—— 所以这里直接用 Miuix 的 `folmeSpring`，不自己造 `spring()`。
     *
     * ## 为什么是临界阻尼，而不是我们原来那个 `Bouncy = 0.72`
     *
     * 欢迎页的元素是**由小放大**（徽标 `0.86 → 1.0`）。欠阻尼弹簧在"目标就是最终尺寸"
     * 的缩放入场上会**冲过头**（元素先比最终尺寸大一点再缩回来），在深色底 + 文字模糊
     * 的场景里表现为"字形边缘抖一下"。Melox 用 `dampingRatio = 1f` 正是为了这个：
     * 到位即停，不要回弹。
     *
     * 三档 `response` 与 Melox 一致：徽标 / 标题 1.5s、按钮 1.2s（小的先稳、大的后稳）。
     */
    fun <T> welcomeSpring(response: Float): SpringSpec<T> =
        folmeSpring(damping = 1f, response = response)

    /** 欢迎页徽标 / 标题的入场弹震响应（Melox `welcomeSpring(1.5f)`）。 */
    const val WelcomeResponseLarge = 1.5f

    /** 欢迎页按钮 / 提示的入场弹震响应（Melox `welcomeSpring(1.2f)`）。 */
    const val WelcomeResponseSmall = 1.2f

    /** 阻尼比常量。 */
    object Damping {
        /** 灵敏、几乎不过冲（短距离状态切换）。 */
        const val Crisp = 0.92f

        /** 柔和，轻微过冲（页面 / 面板）。 */
        const val Soft = 0.85f

        /** 明显回弹（强调型交互）。 */
        const val Bouncy = 0.72f
    }

    /** 响应时间常量（秒）。 */
    object Response {
        /** 快速：约 0.25s。 */
        const val Fast = 0.25f

        /** 标准：约 0.4s。 */
        const val Standard = 0.4f

        /** 较慢：约 0.55s。 */
        const val Slow = 0.55f
    }
}

/**
 * 便捷的「跟随主题的浮点动画」，默认使用 [Motion.stateChange]。
 *
 * 界面里大量需要的是「数值变化 → 平滑过渡」，这个包装避免每个调用点重复写
 * `animateFloatAsState(targetValue = …, animationSpec = …)`。
 */
@Composable
fun animatedFloat(
    target: Float,
    animationSpec: AnimationSpec<Float> = Motion.stateChange(),
    label: String = "animatedFloat",
): State<Float> = animateFloatAsState(targetValue = target, animationSpec = animationSpec, label = label)
