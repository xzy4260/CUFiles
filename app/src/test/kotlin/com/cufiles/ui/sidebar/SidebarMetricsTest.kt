package com.cufiles.ui.sidebar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SidebarMetricsTest {
    @Test
    fun `phone drawer keeps room for tool names and leaves the other pane visible`() {
        for (screen in listOf(360, 393, 411, 432)) {
            val fraction = sidebarPanelWidth(screen).value / screen
            assertTrue("$screen dp drawer fills $fraction of the screen", fraction in 0.70f..0.72f)
        }
    }

    @Test
    fun `wide screens cap the drawer and narrow screens keep both header actions accessible`() {
        assertEquals(320f, sidebarPanelWidth(800).value, 0.01f)
        assertEquals(320f, sidebarPanelWidth(2400).value, 0.01f)
        assertEquals(254f, sidebarPanelWidth(320).value, 0.01f)
        assertEquals(224f, sidebarPanelWidth(280).value, 0.01f)
    }

    /** 任何屏宽下都必须留下 ≥56dp 遮罩（这是"能点掉"的唯一保证）。 */
    @Test
    fun `scrim is never narrower than the minimum on any width`() {
        for (screen in listOf(240, 280, 300, 320, 360, 411, 480, 600, 800, 1080)) {
            val width = sidebarPanelWidth(screen).value
            val scrim = screen - width
            assertTrue(
                "屏宽 ${screen}dp 时侧栏 ${width}dp、遮罩只剩 ${scrim}dp",
                scrim >= 56f - 0.01f,
            )
        }
    }

    // ---------------------------------------------------------------- 顶栏紧凑

    /**
     * 编辑态三枚动作的**热区必须是 48dp**（WCAG 2.5.5 / MIUI 下限）。
     *
     * 用户要"更紧凑"，正确的做法是**缩节距、不缩热区**。实机 dump 证实：
     * 编辑态三枚的 `android.widget.Button` 盒子都是 **126×126px = 48dp**，
     * 而改前是 105×105px = 40dp（低于下限）。
     */
    @Test
    fun `editing action hit target reaches the accessibility floor`() {
        val hit = com.cufiles.ui.Dimens.editingActionHitSize.value
        assertTrue("编辑态热区 ${hit}dp 低于 48dp 可访问性下限", hit >= 48f)
    }

    /**
     * 节距必须**小于热区**（否则不成其为"紧凑"），且不能小到让语义相反的
     * 勾 / 叉糊在一起。
     *
     * 实机 dump：勾 [764,147]-[890,273]、叉 [859,147]-[985,273]、
     * 三点 [954,147]-[1080,273] ⇒ 盒子宽 126px（48dp），相邻**起点**差
     * 95px / 95px = **36.2dp** ⇒ 节距 36dp、重叠 12dp。
     */
    @Test
    fun `editing action pitch is tighter than the hit target but still readable`() {
        val pitch = com.cufiles.ui.Dimens.editingActionPitch.value
        val hit = com.cufiles.ui.Dimens.editingActionHitSize.value
        assertTrue("节距 ${pitch}dp 不小于热区 ${hit}dp，谈不上紧凑", pitch < hit)
        // 图标 24dp、节距 36dp ⇒ 相邻图标之间露出 12dp 空隙。
        // 低于 8dp 时勾与叉的图标会视觉粘连（它们语义相反，误触不可撤销）。
        assertTrue("节距 ${pitch}dp 太小，勾/叉图标会粘连", pitch >= 32f)
    }

    /** 重叠量必须**正好**等于 热区 − 节距（写在布局里的负间距就是这个数）。 */
    @Test
    fun `overlap equals hit size minus pitch`() {
        val hit = com.cufiles.ui.Dimens.editingActionHitSize.value
        val pitch = com.cufiles.ui.Dimens.editingActionPitch.value
        val overlap = com.cufiles.ui.Dimens.editingActionOverlap.value
        assertEquals("重叠量必须由 hit−pitch 推出，不能各写一个数", hit - pitch, overlap, 0.001f)
    }

    /**
     * 三枚的总宽（`节距×2 + 热区`）**不得大于改前的 120dp + 4dp**。
     *
     * 这一条是"输入框不能被挤窄"的守门员。改前总宽 = `40×3 = 120dp`；
     * 改后 = `36×2 + 48 = 120dp` —— 相等（热区变大恰好吃掉节距省下的宽度）。
     * 给 4dp 余量是因为 1.1.0 的三点盒子实际是 44dp（库默认被外层 `.size` 夹过），
     * 所以改前的真实总宽是 124dp。
     */
    @Test
    fun `compact group does not steal width from the path field`() {
        val pitch = com.cufiles.ui.Dimens.editingActionPitch.value
        val hit = com.cufiles.ui.Dimens.editingActionHitSize.value
        val total = pitch * 2 + hit
        assertTrue("编辑态三枚总宽 ${total}dp 反而比改前更宽了", total <= 124f)
    }
}
