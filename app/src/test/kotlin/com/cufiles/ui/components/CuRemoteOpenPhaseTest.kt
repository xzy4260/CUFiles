package com.cufiles.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CuRemoteOpenPhase] 的状态语义测试（0.1.24 t9）—— 纯 JVM，不需要设备。
 *
 * ## 为什么这个文件存在
 *
 * 用户要求两段文案：「正在连接…」/「正在读取目录…」，
 * 且「反馈要**持续到成功、失败或取消**，不能只靠按压波纹或一闪而过的 Toast」。
 *
 * 三条判据必须被钉住（它们都是"写错了编译得过、实机也像个正常界面"的类型）：
 *
 * 1. **两段文案不串**（`Connecting` 不能显示成"正在读取目录…"）；
 * 2. **Idle 不画任何东西**（否则空闲行也会转圈）；
 * 3. **加载态没有"自动消失"的时间**（它是状态驱动的，不是定时器）。
 *
 * ## 为什么"下一帧可见"不在这里测
 *
 * 那条判据是**渲染时序**（连续帧第 1 帧必须有指示器），
 * 只能靠**连续帧截图**验证，JVM 单测测不了。
 * 这里测的是"该画的时候状态语义是对的"，
 * 时序证据在 `docs/VISUAL-SPEC-024b.md` §2。
 */
class CuRemoteOpenPhaseTest {

    @Test
    fun `idle is not loading`() {
        assertFalse("空闲行不许转圈", CuRemoteOpenPhase.Idle.loading)
    }

    @Test
    fun `connecting and listing are both loading`() {
        assertTrue(CuRemoteOpenPhase.Connecting.loading)
        assertTrue(CuRemoteOpenPhase.Listing.loading)
    }

    @Test
    fun `connecting shows the connecting text`() {
        assertEquals("正在连接…", CuRemoteOpenPhase.Connecting.label)
    }

    @Test
    fun `listing shows the listing text`() {
        assertEquals("正在读取目录…", CuRemoteOpenPhase.Listing.label)
    }

    @Test
    fun `the two phases never show the same text`() {
        // 两段文案必须可分 —— 否则用户分不出"还在建连"与"已连上卡在列目录"，
        // 而这正是 remote-engineer 分段定位要区分的两段。
        assertFalse(
            "两段文案相同 ⇒ 用户无法区分卡在哪一段",
            CuRemoteOpenPhase.Connecting.label == CuRemoteOpenPhase.Listing.label,
        )
    }

    @Test
    fun `idle has no status text`() {
        // 空闲态的 label 必须是空串：调用点用它做 `text = phase.label`，
        // 若这里返回了文案，空闲行会多出一行字。
        assertEquals("", CuRemoteOpenPhase.Idle.label)
    }

    @Test
    fun `exactly three states exist`() {
        // 防止有人加第四个态却忘了处理（比如 `Cancelling`）。
        assertEquals(3, CuRemoteOpenPhase.entries.size)
    }

    @Test
    fun `every non-idle state is loading and has text`() {
        // 不变式：任何非 Idle 态都既要转圈、也要有文案。
        CuRemoteOpenPhase.entries.filter { it != CuRemoteOpenPhase.Idle }.forEach { phase ->
            assertTrue("$phase 必须是加载态", phase.loading)
            assertTrue("$phase 必须有文案", phase.label.isNotBlank())
        }
    }
}
