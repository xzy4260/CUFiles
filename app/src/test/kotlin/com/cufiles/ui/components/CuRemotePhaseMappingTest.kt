package com.cufiles.ui.components

import com.cufiles.ui.remote.RemoteStoreController
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * t7 `OpenPhase` → 视觉三态的**映射**测试（0.1.24 t9 P0 修复）。
 *
 * ## 为什么这个映射必须存在且被单测钉住
 *
 * **P0 的成因不是组件写错，而是 phase 从 host 到行从未被传过**
 * （`acceptance-engineer` 实测：真延迟场景下 4 秒零帧指示器）。
 *
 * 修复后链条是：
 * ```
 * RemoteStoreController.phaseOf(id)          ← t7 真值源
 *   → toCuRemoteOpenPhase()                   ← **本测试守的映射**
 *   → CuSidebar(openPhaseOf) → SidebarContent → SidebarNetworkGroup
 *   → SidebarSwipeableNetworkRow(phase) → SidebarNetworkRowContent
 *   → phase.loading -> CuRemoteLoadingStatus(...)
 * ```
 *
 * ## ⚠️ 为什么必须是"一个纯函数"而不是调用点各写一遍 `when`
 *
 * 本轮最高修复形态是「**把两份判据合并成一份，让漂移不可能**」。
 * 若在调用点各写一遍 `when`，将来 t7 给 `OpenPhase` 加第三个态时，
 * **每一处都要跟着改，漏一处就是静默错**。
 *
 * ⚠️ 而 `when` 在这里**必须穷尽**（Kotlin 强制）——
 * **t7 加新态时这个函数会编译失败**，正是我们要的：
 * **让"新增阶段"变成编译错误，而不是"某个调用点忘了处理"。**
 */
class CuRemotePhaseMappingTest {

    @Test
    fun `null phase means idle`() {
        // `phaseOf(id)` 返回 null = 这个 id 当前不在打开流程里。
        assertEquals(CuRemoteOpenPhase.Idle, null.toCuRemoteOpenPhase())
    }

    @Test
    fun `CONNECTING maps to Connecting`() {
        assertEquals(
            CuRemoteOpenPhase.Connecting,
            RemoteStoreController.OpenPhase.CONNECTING.toCuRemoteOpenPhase(),
        )
    }

    @Test
    fun `LISTING maps to Listing`() {
        assertEquals(
            CuRemoteOpenPhase.Listing,
            RemoteStoreController.OpenPhase.LISTING.toCuRemoteOpenPhase(),
        )
    }

    @Test
    fun `every t7 phase maps to a loading state`() {
        // 不变式：t7 的两个阶段**都**是"加载中" ——
        // 若某个阶段被映射成 Idle，指示器会在那个阶段消失（= 假沉默）。
        RemoteStoreController.OpenPhase.entries.forEach { phase ->
            val mapped = phase.toCuRemoteOpenPhase()
            assertEquals(
                "$phase 必须映射到加载态，否则该阶段指示器会消失",
                true,
                mapped.loading,
            )
        }
    }

    @Test
    fun `no t7 phase maps to Idle`() {
        // `Idle` 只应由 `null` 产生 —— 任何真实阶段都不该是空闲。
        RemoteStoreController.OpenPhase.entries.forEach { phase ->
            assertEquals(
                "$phase 不该映射成 Idle",
                false,
                phase.toCuRemoteOpenPhase() == CuRemoteOpenPhase.Idle,
            )
        }
    }

    @Test
    fun `the two t7 phases map to distinct visual states`() {
        // 若两者映射到同一个视觉态，用户分不出"还在建连"与"已连上卡在列目录"。
        assertEquals(
            false,
            RemoteStoreController.OpenPhase.CONNECTING.toCuRemoteOpenPhase() ==
                RemoteStoreController.OpenPhase.LISTING.toCuRemoteOpenPhase(),
        )
    }

    @Test
    fun `mapping covers all t7 phases exactly once`() {
        // 防"漏一个分支"：t7 现在有两个阶段，映射后必须是两个不同的非 Idle 态。
        val mapped = RemoteStoreController.OpenPhase.entries.map { it.toCuRemoteOpenPhase() }.toSet()
        assertEquals(RemoteStoreController.OpenPhase.entries.size, mapped.size)
    }
}
