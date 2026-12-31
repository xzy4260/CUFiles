package com.cufiles.ui.glass

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import kotlin.math.abs

/**
 * 长按悬窗退场交接时，对**真实玻璃面板外框**的一次测量快照。
 *
 * ## 为什么不能再用 `cuGlassEntryPanelRect(entryElapsedNanos)`
 *
 * 0.1.54 的实测（`artifacts/t1-054-verify/`）证明：
 * `entryClock` 在菜单组合的第一帧就开始计时，而库的 `GlassTransformPopup`
 * 要等 `CuGlassMorphPanel` 的 `entered` 闭锁翻转后的下一帧才真正开始入场
 * （`GlassMenu.kt:651-655`）。两者相差至少一帧；模拟器首帧慢时差距可达
 * 190ms。于是 `entryElapsedNanos` 描述的是**未来**的面板状态，
 * 直接当 `fromRect` 会让幽灵首帧比真实面板大一圈。
 *
 * ⇒ 本文件改为从**实际发生 `graphicsLayer` 变换的面板布局节点**读
 * `boundsInWindow()`，持续保存最后有效矩形；关闭时冻结快照。
 *
 * @property rect window 坐标系下的**完整面板外框**（不是内部 Content Column）。
 * @property capturedAtNanos 该矩形被测量到的 `System.nanoTime()`。
 */
internal data class CuGlassPanelSnapshot(
    val rect: Rect,
    val capturedAtNanos: Long,
)

/**
 * 关闭瞬间冻结下来的快照 + 采样元数据（用于验收日志与过期检查）。
 *
 * @property frozenAtNanos 调用 [CuGlassPanelBoundsTracker.freeze] 的 `System.nanoTime()`。
 * @property ageNanos 冻结时刻 − 最后采样时刻（0 表示同一次主线程任务内刚采到）。
 * @property lastSampleIntervalNanos 最近两次采样之间的间隔；`0` = 样本不足两次。
 * @property stale 是否超过「最近一次采样间隔的 2 倍」；详见 [CuGlassPanelBoundsTracker.freeze]。
 */
internal data class CuGlassPanelFreeze(
    val snapshot: CuGlassPanelSnapshot,
    val frozenAtNanos: Long,
    val ageNanos: Long,
    val lastSampleIntervalNanos: Long,
    val stale: Boolean,
    val source: CuGlassPanelFreezeSource,
)

/** 冻结时矩形来自哪里：关闭瞬间重新量，还是只能沿用最后一帧样本。 */
internal enum class CuGlassPanelFreezeSource {
    /** 关闭瞬间对保存的面板 `LayoutCoordinates` 重新 `boundsInWindow()`（最准）。 */
    FreshRemeasure,

    /** 面板坐标已不可用，只能沿用最后一次逐帧采样（可能有采样间隔延迟）。 */
    LastSample,
}

/**
 * 长按悬窗真实面板外框的**最后有效测量** + 关闭时冻结。
 *
 * 只在主线程读写（`onGloballyPositioned` 在布局阶段、dismiss 在主线程）⇒ 不需要同步。
 * 冻结后 [record] 不再改写；重新打开菜单时必须显式 [reset]。
 *
 * @param nowNanos 测试可注入的单调时钟；生产用 `System.nanoTime()`。
 */
internal class CuGlassPanelBoundsTracker(
    private val nowNanos: () -> Long = { System.nanoTime() },
) {

    private var last: CuGlassPanelSnapshot? = null
    private var lastPanelCoordinates: LayoutCoordinates? = null
    private var frozen: CuGlassPanelFreeze? = null
    private var lastSampleIntervalNanos: Long = 0L

    /** 最近一次**有效**测量（冻结后也保持冻结值）。 */
    fun snapshot(): CuGlassPanelSnapshot? = frozen?.snapshot ?: last

    /** 已冻结则返回冻结值，否则返回 `null`。 */
    fun frozenSnapshot(): CuGlassPanelFreeze? = frozen

    /**
     * 逐帧更新最后有效矩形（面板内容节点的祖父 = 真实面板 Layout 节点）。
     *
     * **冻结后忽略所有后续调用**；宽/高 <= 0、非有限值、或接近 `Rect.Zero`
     * 的无效值直接忽略 —— **绝不把默认 `Rect.Zero` 当有效面板位置**。
     */
    fun record(panelCoordinates: LayoutCoordinates, capturedAtNanos: Long = nowNanos()) {
        if (frozen != null) return
        if (!panelCoordinates.isAttached) return
        lastPanelCoordinates = panelCoordinates
        recordRect(panelCoordinates.boundsInWindow(), capturedAtNanos)
    }

    /** 纯矩形版本（单测用；生产经 [record] 从 LayoutCoordinates 读）。 */
    internal fun recordRect(rect: Rect, capturedAtNanos: Long = nowNanos()) {
        if (frozen != null) return
        if (!isValidPanelRect(rect)) return
        last?.let { prev ->
            val delta = capturedAtNanos - prev.capturedAtNanos
            if (delta > 0) lastSampleIntervalNanos = delta
        }
        last = CuGlassPanelSnapshot(rect, capturedAtNanos)
    }

    /**
     * 冻结当前面板矩形（幂等：已冻结时原样返回，不刷新时间）。
     *
     * ## 关闭瞬间优先**重新量一次**
     *
     * 逐帧采样可能因为主线程掉帧而超过一帧没更新（首帧尤其明显）。
     * 关闭动作仍发生在主线程、原面板仍在组合树上 ⇒ 直接对保存的
     * 面板 `LayoutCoordinates` 调 `boundsInWindow()` 取**关闭瞬间**的值。
     * 这样快照年龄 = 0，不会出现「用上一帧矩形当当前面板」。
     *
     * 只有坐标已不可附着（已离开组合）时才退回最后一次逐帧样本，
     * 并在 [CuGlassPanelFreeze.source] / `stale` 里如实标注。
     *
     * @return `null` = 从来没有有效测量 ⇒ 调用方必须走**显式回退路径**，
     *   不能拿 `Rect.Zero` 冒充面板位置。
     */
    fun freeze(frozenAtNanos: Long = nowNanos()): CuGlassPanelFreeze? {
        frozen?.let { return it }
        val panel = lastPanelCoordinates
        if (panel != null && panel.isAttached) {
            val freshRect = panel.boundsInWindow()
            if (isValidPanelRect(freshRect)) {
                val fresh = CuGlassPanelSnapshot(freshRect, frozenAtNanos)
                return CuGlassPanelFreeze(
                    snapshot = fresh,
                    frozenAtNanos = frozenAtNanos,
                    ageNanos = 0L,
                    lastSampleIntervalNanos = lastSampleIntervalNanos,
                    stale = false,
                    source = CuGlassPanelFreezeSource.FreshRemeasure,
                ).also {
                    last = fresh
                    frozen = it
                }
            }
        }
        val current = last ?: return null
        val age = (frozenAtNanos - current.capturedAtNanos).coerceAtLeast(0L)
        val stale = lastSampleIntervalNanos > 0L && age > lastSampleIntervalNanos * 2L
        return CuGlassPanelFreeze(
            snapshot = current,
            frozenAtNanos = frozenAtNanos,
            ageNanos = age,
            lastSampleIntervalNanos = lastSampleIntervalNanos,
            stale = stale,
            source = CuGlassPanelFreezeSource.LastSample,
        ).also { frozen = it }
    }

    /** 新一次展开/新一次交接前清空，避免上一轮的面板矩形漏进来。 */
    fun reset() {
        last = null
        lastPanelCoordinates = null
        frozen = null
        lastSampleIntervalNanos = 0L
    }

    private fun isValidPanelRect(rect: Rect): Boolean {
        if (!rect.left.isFinite() || !rect.top.isFinite() ||
            !rect.right.isFinite() || !rect.bottom.isFinite()
        ) {
            return false
        }
        if (rect.width <= 0f || rect.height <= 0f) return false
        // `boundsInWindow()` 的零值/未附着哨兵：宽高都 0 或极小。
        // 用面积和边长双重判断，避免把 1px 的退化值当有效面板。
        if (rect.width < 2f || rect.height < 2f) return false
        return abs(rect.width) < 100_000f && abs(rect.height) < 100_000f
    }
}

/**
 * 从玻璃面板内容根节点的 [LayoutCoordinates] 找到**完整面板外框**。
 *
 * ## 为什么是「祖父」而不是内容节点本身
 *
 * 库的层级（`GlassPopupSurface.kt`，0.9.5-rc03 逐行核对）：
 * ```text
 * Layout(panel)                    ← 尺寸 = 当前动画面板 w×h；placement = 面板 window rect
 *   ├── Box { 背景/阴影 }
 *   └── GlassPopupColumn            ← 内容容器
 *         └── 调用方 content        ← 我们的 onGloballyPositioned 节点
 * ```
 * 所以 `content.parentCoordinates` 是 `GlassPopupColumn`，
 * `content.parentCoordinates.parentCoordinates` 才是**真正带
 * `graphicsLayer` 的面板 Layout 节点**。直接拿内容 Column 的 bounds 会漏掉
 * 面板内边距（上下 `ContentPaddingVertical`），也会在入场缩放的中间态下
 * 得到偏小的矩形，正是本任务要避免的错误。
 *
 * 若未来库层级变化导致祖父节点不是有效面板，返回 `null` ⇒ 调用方走回退路径。
 */
internal fun cuGlassPanelAncestorFromContentCoordinates(content: LayoutCoordinates): LayoutCoordinates? {
    val contentRow = content.parentCoordinates ?: return null
    val panel = contentRow.parentCoordinates ?: return null
    if (!panel.isAttached) return null
    return panel
}
