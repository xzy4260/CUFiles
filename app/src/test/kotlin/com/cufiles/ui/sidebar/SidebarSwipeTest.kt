package com.cufiles.ui.sidebar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **0.1.21 用户第 ④ 条**「右滑显示删除与编辑」的几何与顺序（纯函数，无 Compose）。
 *
 * ## 用户原话（这一条里两句看起来相反的话，正是本文件的全部内容）
 *
 * > 「**向右滑**网络存储显示删除与编辑图标……向右滑**视觉上先滑出编辑，再是删除**，
 * > **从左到右顺序先是删除，再是编辑**」
 *
 * 两者能同时成立，只取决于动作条**藏在哪里**。本文件把那个几何关系钉死：
 * 动作条的整体位移是 `dragPx - 总宽`（即以"右边缘贴内容左沿"为静止态），
 * 于是滑开过程中**先露出的是贴着内容的那个**（编辑），而排满时左到右是
 * **删除、编辑**。改动其中任何一个参数都会让这两条断言之一失败。
 */
class SidebarSwipeTest {

    private val total = 128f // 两个 64dp 动作在本机上的 px 量级（数值本身不敏感）

    /**
     * **排列顺序**：索引 0 = 最左 = 删除。
     *
     * 这条断言防的是"有人觉得先删除更直观"而把顺序调换 —— 那会让滑开时
     * **先露出删除**（危险动作先露，误触成本最高）。
     */
    @Test
    fun `swipe actions are ordered delete then edit left to right`() {
        assertEquals(
            listOf(NetworkSwipeAction.DELETE, NetworkSwipeAction.EDIT),
            networkSwipeActionOrder(),
        )
    }

    /**
     * **静止态**：动作条整体左移一个总宽 ⇒ 右边缘正好贴内容左沿 ⇒ **完全看不见**。
     *
     * 如果这里不是 `-total`（例如有人写成 `0f`），静止时两个动作会直接盖在内容上。
     */
    @Test
    fun `actions are hidden entirely when not swiped`() {
        assertEquals(-total, networkSwipeActionsOffsetPx(dragPx = 0f, totalWidth = total), 0.001f)
        // 右边缘 = 左移量 + 总宽 = 0 ⇒ 与内容左沿重合，一个像素都不露。
        assertEquals(
            0f,
            networkSwipeActionsOffsetPx(dragPx = 0f, totalWidth = total) + total,
            0.001f,
        )
    }

    /**
     * **视觉顺序**：滑到一半时，**只有编辑可见**；滑到底才同时看见两个。
     *
     * 逐点验证（`x` 是屏幕横向坐标，内容左沿为 0）：
     *
     * | dragPx | 删除占 `[x-128, x-64]` | 编辑占 `[x-64, x]` | 可见的 |
     * |---|---|---|---|
     * | 0 | `[-128,-64]` | `[-64,0]` | 无（都被裁掉） |
     * | 64 | `[-64,0]` | `[0,64]`（在内容下面，被盖住） | 编辑 |
     * | 128 | `[0,64]` | `[64,128]` | 两个 |
     *
     * 所以"先滑出编辑、再是删除"是**几何结果**，不是靠动画时序凑出来的。
     */
    @Test
    fun `editing appears before delete while swiping`() {
        fun visibleRight(actionIndex: Int, dragPx: Float): Float {
            // 动作 index 的右边缘（相对内容左沿）；内容占 x>=0，所以只有 x<0 的部分露出来。
            val left = networkSwipeActionsOffsetPx(dragPx, total) + actionIndex * (total / 2)
            return left + total / 2
        }

        // 滑到一半：编辑（index 1）的右边缘已经越过 0 ⇒ 可见；
        // 删除（index 0）的右边缘还在 -32 ⇒ 仍不可见。
        val half = total / 2
        assertTrue(
            "滑到一半时编辑还没有露出来（视觉顺序错了）",
            visibleRight(1, half) > 0f,
        )
        assertTrue(
            "滑到一半时删除已经露出来了（会变成「先删除」，与用户描述相反）",
            visibleRight(0, half) <= 0f,
        )

        // 滑到底：两个都露出来，且左到右是 删除、编辑。
        assertEquals("滑到底时删除的左边缘应贴着内容左沿", 0f, networkSwipeActionsOffsetPx(total, total), 0.001f)
        assertTrue(visibleRight(0, total) > 0f)
        assertTrue(visibleRight(1, total) > visibleRight(0, total))
    }

    /** 松手阈值：**恰好**等于 40% 时不吸过去（需要"超过"），超过才停到底。 */
    @Test
    fun `settle threshold needs strictly more than 40 percent`() {
        val threshold = total * NetworkRevealFraction
        assertEquals(0f, networkSwipeSettlePx(threshold, total), 0.001f)
        assertEquals(total, networkSwipeSettlePx(threshold + 1f, total), 0.001f)
        assertEquals(0f, networkSwipeSettlePx(0f, total), 0.001f)
        assertEquals(total, networkSwipeSettlePx(total, total), 0.001f)
    }

    // ═════════════════ 0.1.23（用户第 ③ 条）：速度判定 ═════════════════
    //
    // 用户原话：「网络存储向右滑动与向左滑动有 bug，不太流畅，有时候还滑不动，修复」。
    //
    // 下面四条把"位移 **或** 速度任一达标就展开"这条并联判据逐格钉死 ——
    // 这一条改错了**没有任何编译期或运行期提示**，表现只是"甩一下没反应"
    // （用户报的"滑不动"里就有这一种）。

    /**
     * **慢速但过半程 ⇒ 展开**（纯位移判据仍然生效）。
     *
     * 这是原来那条 40% 阈值的原样保留：用户"慢慢拖出来"时不能因为速度低就不认。
     */
    @Test
    fun `slow drag past half reveals`() {
        val threshold = total * NetworkRevealFraction
        assertTrue(
            "慢速拖过 40% 却没展开（位移判据被速度判据吃掉了）",
            networkSwipeShouldReveal(threshold + 2f, total, velocityPxPerSecond = 0f),
        )
        // 慢速但**没过**阈值 ⇒ 弹回。
        assertTrue(
            "慢速且没过阈值却展开了",
            !networkSwipeShouldReveal(threshold - 2f, total, velocityPxPerSecond = 100f),
        )
    }

    /**
     * **快速轻扫 ⇒ 展开**，即使位移只有 1/5。
     *
     * 这正是用户"甩了一下没反应"的那一档：手指走得快、但行程短。
     * `velocityPxPerSecond` 取 `NetworkSwipeFlingVelocityPx`（900px/s）本身，
     * 断言用的是 `>=`（"达标即认"），所以恰好等于阈值必须展开。
     */
    @Test
    fun `fast fling reveals even below threshold`() {
        val quarter = total / 5f
        assertTrue(
            "快速轻扫（速度恰好达标）却没展开",
            networkSwipeShouldReveal(
                quarter,
                total,
                velocityPxPerSecond = NetworkSwipeFlingVelocityPx,
            ),
        )
        // 速度只是接近但没达标 ⇒ 退回位移判据 ⇒ 弹回。
        assertTrue(
            "速度没达标却展开了",
            !networkSwipeShouldReveal(
                quarter,
                total,
                velocityPxPerSecond = NetworkSwipeFlingVelocityPx * 0.9f,
            ),
        )
    }

    /**
     * **反向快速轻扫 ⇒ 收起**，即使已经滑过大半。
     *
     * 这是"向左滑动"那一半（用户同一句里的"向左滑动"）：已经把行拖到 90%，
     * 又快速向左一甩 ⇒ 立刻收回，而不是"已经过阈值了所以留在展开态"。
     * 只按位移判据的话这一下会**留在展开**，用户读到的是"想收收不回去"。
     */
    @Test
    fun `fast reverse fling collapses even past threshold`() {
        val nearlyOpen = total * 0.9f
        assertTrue(
            "反向快甩时没有收起（只看了位移判据）",
            !networkSwipeShouldReveal(
                nearlyOpen,
                total,
                velocityPxPerSecond = -NetworkSwipeFlingVelocityPx,
            ),
        )
        // 反向但**慢**（只是手滑了一下）⇒ 仍然按位移判据停在展开态。
        assertTrue(
            "反向慢速却收起了（过灵敏，正常松手会被误收）",
            networkSwipeShouldReveal(nearlyOpen, total, velocityPxPerSecond = -50f),
        )
    }

    /**
     * `networkSwipeSettlePx` 与带速度版本在**零速度**下完全一致。
     *
     * 这条防的是"两条判据各写一份、日后漂移"：单参数版本被单测与文档引用，
     * 实现里走的是三参数版本，两者在 `velocity = 0` 时必须逐值相等。
     */
    @Test
    fun `settle px agrees with the velocity aware decision at zero velocity`() {
        val samples = listOf(0f, total * 0.2f, total * NetworkRevealFraction, total * 0.6f, total)
        samples.forEach { dragPx ->
            val expected = if (networkSwipeShouldReveal(dragPx, total, 0f)) total else 0f
            assertEquals(
                "dragPx=$dragPx 时两条判据不一致",
                expected,
                networkSwipeSettlePx(dragPx, total),
                0.001f,
            )
        }
    }
}
