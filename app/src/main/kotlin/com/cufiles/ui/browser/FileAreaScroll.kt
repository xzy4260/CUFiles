package com.cufiles.ui.browser

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

/**
 * 0.1.71：文件区域上下滑动灵敏度。
 *
 * 用户要求：「提升文件区域上下滑动灵敏度，拉高一点点」。
 *
 * 默认 Compose `LazyColumn` 的拖拽位移与手指是 1:1。这里只对**用户手指拖拽**
 * （[NestedScrollSource.UserInput]）做轻微放大：列表实际消费 `consumed.y` 之后，
 * 再补 `|consumed.y| × (Sensitivity - 1)` 的同向滚动位移。取 1.15 = 只快 15%，
 * 符合「拉高一点点」；惯性 fling / 滚轮 / 下拉刷新不经过这条路径，行为保持不变。
 *
 * ## ⚠️ 符号：nested-scroll 的 y 与 `dispatchRawDelta` **相反**
 *
 * 实测（0.1.71 debug 首版）：直接 `dispatchRawDelta(consumed.y * 0.15f)` 会让列表
 * **少滚 15%**（旧版 600px 拖拽约滚 577px，首版只剩 496px ≈ 0.85×）。
 * 原因：手指上滑时 nested-scroll 的 `consumed.y` 为负（约定与手指位移同向），
 * 而 `LazyListState.dispatchRawDelta` 正数才是向前滚动（内容上移）。
 * ⇒ 补量必须取**相反号**（见 [amplifiedScrollDelta]）。
 *
 * 为什么补在 `onPostScroll` 而不是 `onPreScroll`：
 * - `onPreScroll` 只能先截走位移（会让列表更慢），不能凭空多滚；
 * - `onPostScroll` 拿到的 `consumed` 是列表**这一帧真实滚动过的量**；
 *   用 `LazyListState.dispatchRawDelta` 补同一方向的余量不会再次派发嵌套滚动
 *   （raw delta 旁路嵌套滚动），因此不会递归，也不会把下拉刷新误判成列表滚动
 *   （列表在顶部没消费时 `consumed.y == 0`，不补）。
 */
internal const val FileAreaScrollSensitivity: Float = 1.15f

/**
 * 列表消费 `consumedY` 之后，传给 `LazyListState.dispatchRawDelta` 的额外 raw delta。
 *
 * **与 `consumedY` 符号相反**（原因见文件顶 KDoc）：`consumedY` 为负（上滑）时返回正，
 * `consumedY` 为正（下滑）时返回负。
 */
internal fun amplifiedScrollDelta(
    consumedY: Float,
    sensitivity: Float = FileAreaScrollSensitivity,
): Float = if (consumedY == 0f || sensitivity <= 1f) 0f else -consumedY * (sensitivity - 1f)

internal fun fileAreaScrollConnection(
    listState: LazyListState,
    sensitivity: Float = FileAreaScrollSensitivity,
): NestedScrollConnection = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset {
        if (source == NestedScrollSource.UserInput && consumed.y != 0f) {
            val extra = amplifiedScrollDelta(consumed.y, sensitivity)
            if (extra != 0f) listState.dispatchRawDelta(extra)
        }
        return Offset.Zero
    }
}
