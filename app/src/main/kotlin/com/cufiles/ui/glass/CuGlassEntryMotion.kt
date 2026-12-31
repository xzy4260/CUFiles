package com.cufiles.ui.glass

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.lerp
import top.yukonga.miuix.kmp.glass.GlassMotion

/**
 * **入场形变的平行复算**（0.1.42 t2 Step 6）。
 *
 * ## 它修什么（用户第 2 项原话）
 *
 * > 「长按文件夹/文件弹出的面板**如果在进入动画时打断动画就会有 bug**，你可以自己试试抓帧，
 * >  **等进入动画完全播放完毕后再关掉动画会好一点点**」
 *
 * ### 实测的缺陷形态（0.1.42 / emulator-5554 / 10x 放慢 / `artifacts/t42-t2-evidence/`）
 *
 * ```text
 * f016（打断前最后一帧） w=258 h=514   ← 入场只播到约 60%（宽）
 * f017（打断后第一帧）   w=352 h=819   ← 🔴 一帧内跳成**完整面板尺寸**（+36%）
 * f018..f020           351→350→350    ← 之后逐帧正常收缩
 * ```
 *
 * ### 根因：幽灵层只知道"退场收到哪了"，不知道"入场长到哪了"
 *
 * `CuGlassExitGhost` 的 `progress = 0` 恒等于**面板终态矩形**（见
 * [cuGlassExitGhostFrame] 的 `from`）。入场播完时两者相等 ⇒ 无缝（这正是用户说的
 * "播完了会好一点点"）；入场没播完时真面板才 258 宽，而幽灵层第 1 帧画 352 宽 ⇒ **跳**。
 *
 * ## 为什么必须"平行复算"，不能用 `elapsed / 时长` 估算
 *
 * 库的入场是**弹簧**（`GlassMotion.transformBounds(true)` = `folmeSpring(0.8, 0.4)`），
 * 弹簧是非线性的：`t=0.113s` 时进度已经到 **0.601**，而 `0.113/0.258 = 0.438`。
 * 用线性估算会差 **16 个百分点**（≈38px 宽）⇒ 比不修还糟。
 *
 * ## 复算的依据（`javap -c` 反编译 `miuix-glass-android-0.9.5-rc03`，逐条可查）
 *
 * | 字节码位点 | 结论 |
 * |---|---|
 * | `GlassTransformPopup.kt:627` → `GlassMotion.transformBounds(Z)` | 尺寸弹簧 = 入场 `folmeSpring(0.8, 0.4)` / 退场 `(0.8, 0.28)` |
 * | `GlassTransformPopup.kt:631` → `GlassMotion.transformCenter(Z)` | 中心弹簧 = 入场 `folmeSpring(0.8, 0.25)` / 退场 `(0.8, 0.4)` |
 * | `transformFrame-ky2qf0Q`（`private static`） | `w = anchorW + (panelW − anchorW)·pB`；`center = anchorCenter + (panelCenter − anchorCenter)·pC`；`rect = center ± size/2` |
 * | `folmeSpring(a, b)`（`MiuixEasingKt`） | `stiffness = (2π / b)²`，`dampingRatio = a` |
 *
 * ⇒ **尺寸与中心走两条不同的弹簧**（中心快得多：入场 0.25 vs 0.4）。
 *   所以"只用一个标量进度去接手"在几何上是不完整的 —— 见
 *   [cuGlassExitGhostStartProgress] 的 KDoc 里那段算术。
 *
 * ## 模型与实机帧的吻合度（本文件 `cuGlassEntryPanelRect` 就是那个模型）
 *
 * 37 帧（入场全过程的 `screencap` 逐帧，锚点 = 手指处 44dp 方块，面板终态 354×824 @ (30,529)）：
 * ```text
 * 矩形四边最大误差：**5 px**（平均 3.0 px）
 * 中心进度误差：**≤ 0.015**（归一化）
 * ```
 * ⇒ 这不是"看起来差不多"，是**逐帧定量吻合**。测试 `CuGlassEntryMotionTest` 里
 *   把其中若干帧的实测值钉成了数据点（回归守门）。
 *
 * ## ⚠️ 覆盖边界（如实写清，别让后人以为它万能）
 *
 * 本模型假设"入场是从锚点**第一次**长出来"。若面板是在**退场被打断后重新打开**
 * （`exitResumeFrom != null`），库的 `Transition` 是从**当前值**续播的，而不是从 0
 * ⇒ 本模型的相位就不对了。那种情形由调用点**主动不启用**精确接手（退回标量近似），
 * 见 `FileContextMenuHost` 里 `useExactEntryRect` 的判定与说明。
 */
internal object CuGlassEntryMotionMetrics {

    /**
     * 入场进度 ≥ 这个值就认为"已经播完"。
     *
     * ## 为什么是 0.995 而不是 0.99（队长裁决，这里复述理由）
     *
     * 面板终态宽 **354px**（实测），起点宽 115.5px ⇒ 尺寸行程 238.5px。
     * ```text
     * 0.99  ⇒ 还差 1% 行程 = 2.4px   ← 勉强
     * 0.995 ⇒ 还差 0.5% 行程 = 1.2px ← 与逐帧测量的 1px 量化误差同档
     * ```
     * 而幽灵层与真面板的尺寸残差会**全部**落在左缘（库 `horizontalAlignment = End`
     * 右缘对齐）⇒ 3px 的左缘内缩在 24dp 圆角面板上是**可辨**的
     * （0.1.37 t3 修的就是"6.5px 左缘内缩被读成闪一下"）。
     * ⇒ 取 0.995。
     */
    const val SettledThreshold: Float = 0.995f
}

/** 入场**尺寸**弹簧（= 库 `GlassMotion.transformBounds(true)`，`folmeSpring(0.8, 0.4)`）。 */
private val cuGlassEntryBoundsSpec: SpringSpec<Float> = GlassMotion.transformBounds(true)

/** 入场**中心**弹簧（= 库 `GlassMotion.transformCenter(true)`，`folmeSpring(0.8, 0.25)`）。 */
private val cuGlassEntryCenterSpec: SpringSpec<Float> = GlassMotion.transformCenter(true)

/**
 * 在 [spec] 这条弹簧上、从 0 播到 1、走了 [elapsedNanos] 时的**归一化进度**。
 *
 * ⚠️ 用 `TargetBasedAnimation` 而不是自己写阻尼振子公式：这是**同一个库的同一个类**，
 *    库自己也是用它推进的 ⇒ "轨迹同源"是结构保证，不是"我算的公式恰好一样"。
 *    （实测两条路一致：解析解 257.0ms vs `TargetBasedAnimation` 258.0ms，差 1ms = 采样步长。）
 *
 * ⚠️ 每次新建实例：`TargetBasedAnimation` 内部有 `mutableTargetValue` 可变字段，
 *    跨调用复用没有收益（一次调用只有几个 float 运算），却引入了不必要的共享状态。
 */
private fun cuGlassSpringProgress(
    spec: SpringSpec<Float>,
    elapsedNanos: Long,
): Float {
    if (elapsedNanos <= 0L) return 0f
    val converter: TwoWayConverter<Float, AnimationVector1D> = Float.VectorConverter
    val anim = TargetBasedAnimation(spec, converter, 0f, 1f, null)
    return anim.getValueFromNanos(elapsedNanos).coerceIn(0f, 1f)
}

/** 入场**尺寸**进度（0 = 还是锚点方块，1 = 面板终态）。 */
internal fun cuGlassEntryBoundsProgress(elapsedNanos: Long): Float =
    cuGlassSpringProgress(cuGlassEntryBoundsSpec, elapsedNanos)

/** 入场**中心**进度（比尺寸快：`folmeSpring(0.8, 0.25)` vs `(0.8, 0.4)`）。 */
internal fun cuGlassEntryCenterProgress(elapsedNanos: Long): Float =
    cuGlassSpringProgress(cuGlassEntryCenterSpec, elapsedNanos)

/**
 * 入场**播完**需要多少纳秒（尺寸进度达到 [CuGlassEntryMotionMetrics.SettledThreshold]）。
 *
 * ## 为什么是"扫出来"而不是写死 258ms
 *
 * 258ms 是**库 0.9.5-rc03 的行为**，不是本工程的常量。写死一个数会让"库升级后弹簧变了"
 * 这件事**静默**发生 —— 而我们的接手逻辑依赖它。扫出来则：
 * ```text
 * 库升级改弹簧 ⇒ 本值自动跟着变 ⇒ 接手仍然正确
 * 而 CuGlassEntryMotionTest 里钉的那个"≈257ms"会红 ⇒ **提醒"前提变了，请复核"**
 * ```
 * 两者是**一对**：一个自适应，一个报警。
 *
 * 扫描步长 0.1ms、上限 1s（弹簧在 1s 内必然落定，否则测试会红而不是死循环）。
 */
internal val cuGlassEntrySettleNanos: Long by lazy {
    val converter: TwoWayConverter<Float, AnimationVector1D> = Float.VectorConverter
    val anim = TargetBasedAnimation(cuGlassEntryBoundsSpec, converter, 0f, 1f, null)
    var t = 0L
    val step = 100_000L // 0.1ms
    val limit = 1_000_000_000L
    while (t < limit) {
        if (anim.getValueFromNanos(t) >= CuGlassEntryMotionMetrics.SettledThreshold) return@lazy t
        t += step
    }
    limit
}

/** 入场是否已经播完（可以按"面板终态"接手退场）。 */
internal fun cuGlassEntrySettled(elapsedNanos: Long): Boolean =
    elapsedNanos >= cuGlassEntrySettleNanos

/**
 * 入场过程中，面板**此刻**的矩形（window 坐标）—— 镜像库的 `transformFrame`。
 *
 * ## 逐行对应（字节码 `transformFrame-ky2qf0Q`）
 *
 * ```kotlin
 * w      = anchorW + (panelW − anchorW) · pB      // pB = transformBounds(true)
 * h      = anchorH + (panelH − anchorH) · pB
 * center = anchorCenter + (panelCenter − anchorCenter) · pC   // pC = transformCenter(true)
 * rect   = center ± (w/2, h/2)
 * ```
 *
 * ⚠️ **`pB` 与 `pC` 不是同一个值**：中心弹簧快得多（入场 `(0.8, 0.25)`，尺寸 `(0.8, 0.4)`）。
 * 用一个标量近似两者，在 `t=0.113s` 处会差 `0.879 − 0.601 = 0.278` 的**中心行程**
 * （≈98px 竖向偏移）—— 那正是"只改幽灵层起始进度"这一刀**修不干净**的原因。
 * 所以本函数必须同时用两条弹簧。
 *
 * @param anchor 形变起点矩形（**手指处那个 44dp 方块**，window 坐标）。
 * @param panelSize 面板终态尺寸。
 * @param window 窗口矩形（window 坐标）。
 * @param margin 安全边距（px）—— 与库 `GlassPopupSizing.safeMargin` 同值。
 * @param gap 面板与锚点的竖向间隙（px）—— 玻璃路径恒为 0（见 [CuGlassExitGhost] 的说明）。
 * @param elapsedNanos 从入场开始到现在经过的纳秒。
 * @return 面板此刻的矩形；`elapsedNanos = 0` ⇒ 恰好等于 [anchor]，
 *   `elapsedNanos ≥ cuGlassEntrySettleNanos` ⇒ 恰好等于 [cuGlassPanelRect]。
 */
internal fun cuGlassEntryPanelRect(
    anchor: Rect,
    panelSize: Size,
    window: Rect,
    margin: Float,
    gap: Float,
    elapsedNanos: Long,
): Rect {
    // 终态矩形（与幽灵层 `progress = 0` 的 `from` 是**同一个纯函数**，所以 settled 时零残差）。
    val settled = cuGlassPanelRect(anchor, panelSize, window, margin, gap)
    val pB = cuGlassEntryBoundsProgress(elapsedNanos)
    val pC = cuGlassEntryCenterProgress(elapsedNanos)

    val w = lerp(anchor.width, settled.width, pB)
    val h = lerp(anchor.height, settled.height, pB)
    val cx = lerp(anchor.center.x, settled.center.x, pC)
    val cy = lerp(anchor.center.y, settled.center.y, pC)
    return Rect(
        left = cx - w / 2f,
        top = cy - h / 2f,
        right = cx + w / 2f,
        bottom = cy + h / 2f,
    )
}

/**
 * 入场计时器：**用帧时钟**记"入场开始到现在过了多久"。
 *
 * ## 为什么必须用帧时钟（`withFrameNanos`）而不是 `System.nanoTime()`
 *
 * 库的入场由 `Animatable` / `Transition` 驱动，它们推进用的是 **Compose 的帧时钟**。
 * 用挂钟时间会在"掉帧 / 主线程忙"时与动画的**实际推进量**错开：
 * ```text
 * 掉一帧（16ms 没有新帧）⇒ 挂钟走了 16ms，而动画只推进了 0ms
 * ⇒ 我们以为面板已经长到 0.65，实际还在 0.60 ⇒ 接手时又跳一下
 * ```
 * `withFrameNanos` 给出的正是动画用的那个时间戳 ⇒ 两者**同一个时基**。
 *
 * ## 为什么是普通 `var` 而不是 `mutableStateOf`
 *
 * 它每帧被写一次，而**没有任何 UI 需要因为它重组**（只在 `Open → Exiting` 那一帧读一次）。
 * 用 `mutableStateOf` 会让整棵 Host 每帧重组 ~16 次 —— 那正是 t59 花力气避免的那类开销
 * （与 `CuGlassExitGhost` 里 `onProgressAtDispose` 用"离开时回报"而非"每帧回报"同一条理由）。
 *
 * ⚠️ 只在主线程读写（组合 + `withFrameNanos` 回调都在主线程）⇒ 不需要同步。
 */
internal class CuGlassEntryClock {

    private var startNanos: Long = 0L

    /** 从入场开始经过的纳秒；还没开始计时时为 0。 */
    var elapsedNanos: Long = 0L
        private set

    /** 重新开始计时（面板**第一次**组合那一帧调用）。 */
    fun reset() {
        startNanos = 0L
        elapsedNanos = 0L
    }

    /**
     * 喂一个帧时间戳。
     *
     * @return `true` = 还要继续喂（入场没播完），`false` = 可以停（已播完，再喂没有意义）。
     */
    fun tick(frameNanos: Long): Boolean {
        if (startNanos == 0L) startNanos = frameNanos
        elapsedNanos = (frameNanos - startNanos).coerceAtLeast(0L)
        return elapsedNanos < cuGlassEntrySettleNanos
    }

    /** 现在是否已经播完。 */
    val settled: Boolean get() = elapsedNanos >= cuGlassEntrySettleNanos
}
