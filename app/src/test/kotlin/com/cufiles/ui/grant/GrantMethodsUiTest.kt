package com.cufiles.ui.grant

import com.cufiles.core.GrantMethod
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「UI 移除 Dhizuku、代码保留」这条要求的不变式测试。
 *
 * ## 为什么这条约束必须被测试钉住
 *
 * 用户 0.8.0 第 ④ 条的原话是：
 * > 「授权方式去除 Dhizuku，我查了一下它获取不到任何对文件访问有用的特权，
 * > 但是 Dhizuku 授权代码可以留着，我试了能用，可以看后续接入安装器时用一下
 * > （后续开发，不是本次也不是下次，我到时会说明）」
 *
 * 这句话是**两件事**：UI 上不能出现，代码上不能删。两句都容易被后来的改动破坏，而且是
 * 两个相反的方向：
 *
 * | 破坏方式 | 后果 | 由哪条测试守住 |
 * |---|---|---|
 * | 有人"顺手"把 `DHIZUKU` 加回 UI 列表 | 用户又看到一个他明确要求去掉的选项 | `ui list excludes dhizuku` |
 * | 有人看到 UI 没人用就删掉枚举 / 策略 | 将来接安装器时要重建整条链路，且用户被告知过"留存" | `enum still carries dhizuku` |
 * | 有人把 UI 列表改回 `GrantMethod.entries` | 新增任何通道都会**自动**上架（包括没接通的） | `ui list is not derived from entries` |
 *
 * 这些在 JVM 上**纯静态可判**，不需要设备、不需要 Context。
 */
class GrantMethodsUiTest {

    @Test
    fun `ui list excludes dhizuku`() {
        assertFalse(
            "授权页不应再显示 Dhizuku（用户 0.8.0 第 ④ 条）",
            GrantMethod.DHIZUKU in GRANT_METHODS_IN_UI,
        )
    }

    @Test
    fun `ui list keeps the three remaining methods in order`() {
        // 顺序即页面顺序：原生（推荐）→ 进阶通道里的 Shizuku / Root。
        // 顺序变了用户会以为某个通道消失了，因此也钉住。
        assertEquals(
            listOf(GrantMethod.NATIVE, GrantMethod.SHIZUKU, GrantMethod.ROOT),
            GRANT_METHODS_IN_UI,
        )
    }

    @Test
    fun `advanced section is the ui list minus native`() {
        assertEquals(listOf(GrantMethod.SHIZUKU, GrantMethod.ROOT), ADVANCED_METHODS_IN_UI)
    }

    @Test
    fun `enum still carries dhizuku`() {
        // 代码保留：将来接「安装器」时 Dhizuku 是主力通道（Device Owner 才能 installPackage）。
        // 这条断言一旦失败，说明有人把枚举删了 —— 那会让 `DhizukuGrantStrategy`、
        // `GrantProbe`、manifest 的 <queries> 全部失去锚点。
        assertTrue(
            "GrantMethod.DHIZUKU 必须保留（用户明确要求代码留着，后续接安装器用）",
            GrantMethod.entries.contains(GrantMethod.DHIZUKU),
        )
    }

    @Test
    fun `ui list is not derived from entries`() {
        // 若 UI 列表等于 entries，说明有人把它改回了遍历枚举 —— 那样"移除 Dhizuku"
        // 就失效了，而且未来新增的通道会不经审视地自动上架。
        assertTrue(
            "UI 清单必须是显式子集，不能等于 GrantMethod.entries",
            GRANT_METHODS_IN_UI.size < GrantMethod.entries.size,
        )
        assertTrue(
            "UI 清单的每一项都必须是真实枚举值",
            GrantMethod.entries.containsAll(GRANT_METHODS_IN_UI),
        )
    }
}
