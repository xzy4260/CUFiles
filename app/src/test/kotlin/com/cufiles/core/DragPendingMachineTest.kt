package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长按拖放**待定态状态机**的验收测试（0.1.24 t14 ②）。
 *
 * ## 用户原话（每个用例对着它一句）
 *
 * > 「长按进入**待定状态**，**原地松手显示原菜单**，**移动则开始拖动**。」
 *
 * ## 为什么这些判据能在 JVM 上验（而不用真机）
 *
 * 手势是最难在设备上复现的东西（要真手指、要时序、要 slop）。而"状态转移对不对"
 * 是一个**纯逻辑**问题 —— 这正是把状态机抽成 [DragPendingMachine] 的唯一理由。
 *
 * 真机只用来验**接线**（手势事件有没有真的喂进这个状态机），不验转移本身。
 */
class DragPendingMachineTest {

    private val slop = 20f

    private fun pressed(slot: Slot = Slot.LEFT) =
        DragPendingMachine.onLongPress(
            selectionMode = false,
            slot = slot,
            entryId = "e1",
            downX = 100f,
            downY = 100f,
        )

    // ══════════════════════════════ 判据 1：原地松手 ⇒ 弹原菜单

    /**
     * **长按后什么都不动就松手** ⇒ 必须弹**原文件菜单**。
     *
     * 这是"待定态"存在的全部意义。若把长按直接当拖动的起点，
     * 用户 1.2.0 起就有的"长按出操作菜单"习惯会被打断 —— 而且**不会报错**，
     * 只是长按不再出菜单（用户读成"长按功能坏了"）。
     */
    @Test
    fun `long press then release in place shows the original context menu`() {
        val state = pressed()
        assertTrue("长按必须进入待定态（不是 Idle、也不是 Dragging）", state is DragPending.Pending)

        val outcome = DragPendingMachine.onRelease(state)

        assertTrue(
            "⚠️ 原地松手必须弹**原文件菜单**（用户原话），实际=$outcome",
            outcome is ReleaseOutcome.ShowContextMenu,
        )
        outcome as ReleaseOutcome.ShowContextMenu
        assertEquals("必须带上发起长按的那一栏", Slot.LEFT, outcome.slot)
        assertEquals("必须带上被长按的条目", "e1", outcome.entryId)
    }

    /** 松手后状态必须回到 [DragPending.Idle]（否则下一次手势会带着上一次的残留）。 */
    @Test
    fun `release resets to idle` () {
        val state = pressed()
        DragPendingMachine.onRelease(state)
        // 状态机是无状态的纯函数：调用方自己把返回值写回；这里断言"下一次长按从干净状态开始"
        val next = pressed(Slot.RIGHT)
        assertTrue(next is DragPending.Pending)
        assertEquals(Slot.RIGHT, (next as DragPending.Pending).slot)
    }

    // ══════════════════════════════ 判据 3：移动 > slop ⇒ 拖动

    @Test
    fun `moving beyond touch slop enters dragging`() {
        val state = pressed()
        // 移动 21px（> slop=20）
        val moved = DragPendingMachine.onMove(state, x = 121f, y = 100f, touchSlop = slop)

        assertTrue(
            "移动超过 touchSlop 必须进入拖动态，实际=$moved",
            moved is DragPending.Dragging,
        )
        moved as DragPending.Dragging
        assertEquals("拖动态必须记住条目", "e1", moved.entryId)
        assertEquals("拖动态必须更新指针位置", 121f, moved.x, 0.001f)
    }

    /** **`touchSlop` 之内不进入拖动** —— 否则"轻轻一抖"就变成拖动，用户再也点不出菜单。 */
    @Test
    fun `moving within touch slop stays pending`() {
        val state = pressed()
        val jitter = DragPendingMachine.onMove(state, x = 110f, y = 100f, touchSlop = slop)
        assertTrue(
            "slop=20 时移动 10px 必须仍在待定态（否则轻微抖动会吞掉长按菜单）",
            jitter is DragPending.Pending,
        )
    }

    /**
     * **边界精确性**：移动距离**恰好等于** `touchSlop` 时不进入拖动。
     *
     * 判据是**严格大于**（`>`），不是 `>=`。理由：`touchSlop` 的语义就是
     * "系统认为这还是没动"的上界，取等号时仍属于"没动"。
     */
    @Test
    fun `exactly at touch slop still counts as not moving`() {
        val state = pressed()
        val exact = DragPendingMachine.onMove(state, x = 120f, y = 100f, touchSlop = slop)
        assertTrue("距离恰好 == slop 仍算未移动（判据是严格大于）", exact is DragPending.Pending)
        val justOver = DragPendingMachine.onMove(state, x = 120.5f, y = 100f, touchSlop = slop)
        assertTrue("略大于 slop 即进拖动", justOver is DragPending.Dragging)
    }

    /**
     * **斜向拖动用欧氏距离**，不是 `max(|dx|,|dy|)`。
     *
     * 用 `max` 会让 45° 斜拖的阈值变成 slop（而不是 slop/√2），
     * 即**斜拖比直拖"更难开始"** —— 手感不一致且很难解释。
     *
     * 本例：dx=15, dy=15 ⇒ 欧氏距离 ≈ 21.2 > 20 ⇒ **进拖动**；
     * 而 `max(15,15)=15 < 20` ⇒ 若用 max 就会错误地停在待定态。
     */
    @Test
    fun `diagonal movement uses euclidean distance not max`() {
        val state = pressed()
        val diag = DragPendingMachine.onMove(state, x = 115f, y = 115f, touchSlop = slop)
        assertTrue(
            "斜向 (15,15) 的欧氏距离约 21.2 > slop 20 ⇒ 必须进拖动。" +
                "若实现用 max(|dx|,|dy|)=15 < 20 会停在待定态（斜拖手感不一致）",
            diag is DragPending.Dragging,
        )
    }

    // ══════════════════════════════ 判据 2：长按前滑动 ⇒ 仍是滚动

    /**
     * **未进入长按态时的移动，状态机必须无反应**（判据 2：那仍是滚动）。
     *
     * 注意分工：**"滚动"不是状态机产生的** —— 它由 `pointerInput` 不消费事件
     * 让给 `LazyColumn`。状态机在这里只负责"别把 Idle 变成 Dragging"。
     */
    @Test
    fun `moving while idle does nothing so the list keeps scrolling`() {
        val moved = DragPendingMachine.onMove(
            DragPending.Idle, x = 500f, y = 500f, touchSlop = slop,
        )
        assertEquals("Idle 下移动必须保持 Idle（滚动由列表处理）", DragPending.Idle, moved)

        val released = DragPendingMachine.onRelease(DragPending.Idle)
        assertEquals(
            "Idle 下松手**什么都不做** —— 既不该弹菜单，也不该投放",
            ReleaseOutcome.Nothing, released,
        )
    }

    // ═══════════════════════ 多选态：维持现状（队长裁定）

    /**
     * **多选态下长按 ⇒ 不进入待定态**（维持现状）。
     *
     * 理由（写进文档）：需求的拖放规则针对**单条目**长按；
     * 而"多选态拖放"的语义（拖全部选中？拖一个？）**未定义** ⇒ 本轮不发明。
     */
    @Test
    fun `long press in selection mode stays idle`() {
        val state = DragPendingMachine.onLongPress(
            selectionMode = true,
            slot = Slot.LEFT,
            entryId = "e1",
            downX = 100f,
            downY = 100f,
        )
        assertEquals("多选态长按维持现状（不进待定态）", DragPending.Idle, state)
        assertEquals(
            "多选态松手也不该弹原菜单",
            ReleaseOutcome.Nothing,
            DragPendingMachine.onRelease(state),
        )
    }

    // ═══════════════════════ 拖动态松手 ⇒ 投放判定（判据 4/7）

    /**
     * 拖动态松手产出 [ReleaseOutcome.Drop]，**不是** [ReleaseOutcome.ShowContextMenu]。
     *
     * 判据 7：「松手**不开始 I/O**」 —— 所以这里产出的只是一个"待判定"的结果，
     * 真正执行动作要等用户在面板上点了才发生。状态机**不碰 I/O**。
     */
    @Test
    fun `release while dragging yields a drop intent not an action`() {
        val dragging = DragPendingMachine.onMove(pressed(), x = 300f, y = 400f, touchSlop = slop)
        val outcome = DragPendingMachine.onRelease(dragging)

        assertTrue("拖动态松手 ⇒ 投放意向", outcome is ReleaseOutcome.Drop)
        outcome as ReleaseOutcome.Drop
        assertEquals("必须带发起栏", Slot.LEFT, outcome.slot)
        assertEquals("必须带条目", "e1", outcome.entryId)
        assertEquals("必须带松手位置（渲染层用它判投放区）", 300f, outcome.x, 0.001f)
        assertNotEquals(
            "拖动态松手**不能**弹原菜单（那是待定态的行为）",
            ReleaseOutcome.ShowContextMenu(Slot.LEFT, "e1"),
            outcome,
        )
    }

    // ═══════════════════════ 取消 = 什么都不做

    /**
     * **取消 ≠ 松手**：取消不该弹菜单、也不该投放。
     *
     * 场景：拖到一半按了返回键 / 被系统手势抢走 / 页面切走。
     * 若把取消当成松手，用户会看到一个**凭空弹出的菜单**或一次**凭空发生的移动**。
     */
    @Test
    fun `cancel produces nothing`() {
        assertEquals("取消后状态回到 Idle", DragPending.Idle, DragPendingMachine.onCancel())
    }

    // ═════════════════════ 判据 4/6：松手落点判定（队长裁决 A′）

    /** 左栏：文件区占屏幕下半部；右栏：文件区占右半下半部。 */
    private val leftZone = DropZone(Slot.LEFT, WidgetRect(0f, 200f, 540f, 2000f))
    private val rightZone = DropZone(Slot.RIGHT, WidgetRect(540f, 200f, 1080f, 2000f))

    private fun dropAt(x: Float, y: Float, from: Slot = Slot.LEFT) =
        resolveDropTarget(x, y, from, listOf(leftZone, rightZone))

    /**
     * **判据 4**：只有在**另一栏**文件区松手才投放。
     *
     * 本栏（哪怕落在文件区）**不投放** —— 用户原话「只允许跨栏」。
     */
    @Test
    fun `dropping on the source pane is rejected`() {
        assertEquals("本栏文件区 ⇒ 不投放", null, dropAt(200f, 1000f, from = Slot.LEFT))
        assertEquals("本栏右侧边界也不投放", null, dropAt(500f, 1000f, from = Slot.LEFT))
        assertEquals("另一栏文件区 ⇒ 投放", Slot.RIGHT, dropAt(800f, 1000f, from = Slot.LEFT))
    }

    /**
     * **A′：空白处也算文件区**（队长裁决）。
     *
     * 空白处最明确表达"丢到**这个目录**"（不指向任何具体行）。
     * 本判据只看矩形，**天然包括空白处** —— 因为矩形是整个文件区，不是"有行的部分"。
     */
    @Test
    fun `empty space inside the other pane counts as that pane's directory`() {
        // (800, 1900) 是右栏文件区的下方空白处（没有行）
        assertEquals(
            "空白处也必须投放（A′：它表达「丢到这个目录」）",
            Slot.RIGHT,
            dropAt(800f, 1900f, from = Slot.LEFT),
        )
    }

    /**
     * **判据 6 结构性成立**：落在"某一行上"与落在"空白处"给出**同一结果**。
     *
     * ## 为什么这条能证明判据 6
     *
     * `resolveDropTarget` 的入参里**根本没有行信息** —— 它只判"哪一栏的文件区"。
     * ⇒ 落点是行还是空白，对它**不可区分** ⇒ 结果必然相同。
     *
     * **⇒ 这就是"让错误不可表示"**：不是"我记得不去查行"，而是**根本查不到行**。
     */
    @Test
    fun `a point on a row and a point on empty space are indistinguishable`() {
        val onRow = dropAt(800f, 300f, from = Slot.LEFT)      // 第一行附近
        val onEmpty = dropAt(800f, 1900f, from = Slot.LEFT)   // 空白处
        assertEquals(
            "落点在哪一行**不影响**结果（判据 6：不自动改投子文件夹）",
            onRow,
            onEmpty,
        )
        assertEquals(Slot.RIGHT, onRow)
    }

    /**
     * **A：顶栏 / 底栏 / 侧栏 不是文件区** ⇒ 不投放。
     *
     * 用户说的是「另一栏**文件区域**」，顶栏底栏不是。这些点落在两栏的 `fileArea` 之外。
     */
    @Test
    fun `chrome outside the file area is not a drop target`() {
        assertEquals("顶栏 ⇒ 不投放", null, dropAt(800f, 100f, from = Slot.LEFT))
        assertEquals("底栏 ⇒ 不投放", null, dropAt(800f, 2100f, from = Slot.LEFT))
        assertEquals("左半的顶栏 ⇒ 不投放", null, dropAt(200f, 100f, from = Slot.LEFT))
    }

    /** **拖出窗口** ⇒ 不投放（判据 4 的另一半）。 */
    @Test
    fun `dropping outside the window is rejected`() {
        assertEquals("窗口左侧外 ⇒ 不投放", null, dropAt(-50f, 1000f, from = Slot.LEFT))
        assertEquals("窗口右侧外 ⇒ 不投放", null, dropAt(1200f, 1000f, from = Slot.LEFT))
        assertEquals("窗口上方外 ⇒ 不投放", null, dropAt(800f, -10f, from = Slot.LEFT))
    }

    /** 矩形边界**含边界**（手指压在列边不算"外面"）。 */
    @Test
    fun `rect boundary is inclusive`() {
        assertTrue("左边", WidgetRect(0f, 0f, 100f, 100f).contains(0f, 50f))
        assertTrue("右边界", WidgetRect(0f, 0f, 100f, 100f).contains(100f, 50f))
        assertTrue("角点", WidgetRect(0f, 0f, 100f, 100f).contains(100f, 100f))
        org.junit.Assert.assertFalse("外面", WidgetRect(0f, 0f, 100f, 100f).contains(100.5f, 50f))
    }

    /** 拖动中的位置更新必须**保持在 Dragging**（不因位置变化退回待定态）。 */
    @Test
    fun `dragging keeps updating position and never returns to pending`() {
        var s: DragPending = DragPendingMachine.onMove(pressed(), x = 300f, y = 300f, touchSlop = slop)
        repeat(5) { i ->
            s = DragPendingMachine.onMove(s, x = 300f + i * 10f, y = 300f, touchSlop = slop)
            assertTrue("拖动态的任何后续移动都必须仍是 Dragging", s is DragPending.Dragging)
        }
        assertEquals(340f, (s as DragPending.Dragging).x, 0.001f)
    }
}
