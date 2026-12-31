package com.cufiles.ui.glass

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `GlassPreferences` 开关语义的测试。
 *
 * ## 为什么这条测试必须存在（它防的是一个**已经踩过的**坑）
 *
 * `enabled` 最初写成普通的 `@Volatile var`。后果不是崩溃，而是**更隐蔽的错误**：
 *
 * - `GlassScene` 在 `if (!active)` 里走**完全不同的分支**（建不建 backdrop、
 *   提供哪个 environment）。普通字段改变**不会让任何 Composable 失效**，
 *   于是运行时切换 `enabled` "看起来什么都没发生"；
 * - 用它做 A/B 性能对比时，两组测的其实是**同一份代码路径**，
 *   会得出「glass 完全免费」的错误结论 —— 而这个结论会直接导致
 *   "没问题，默认开着吧"，把一个真实的性能风险放进发布版。
 *
 * 所以这里钉住三点：
 * 1. 开关**能改**（setter 生效、getter 读回新值）；
 * 2. 开关背后是 **Compose State**（`enabledState` 可观察）—— 这是重组的必要条件；
 * 3. 默认值是 **true**（用户装了就该看到玻璃，而不是先看到素颜）。
 */
class GlassPreferencesTest {

    @After
    fun restoreDefault() {
        // 测试之间不能互相污染：这个对象是全局单例。
        GlassPreferences.enabled = true
    }

    @Test
    fun `default is enabled`() {
        // 新装用户默认应该看到 glass。改成 false 会静默丢掉整个 0.6.0 的视觉改造。
        assertTrue(GlassPreferences.enabled)
    }

    @Test
    fun `can be turned off and back on`() {
        GlassPreferences.enabled = false
        assertFalse(GlassPreferences.enabled)

        GlassPreferences.enabled = true
        assertTrue(GlassPreferences.enabled)
    }

    @Test
    fun `backing state is observable so the toggle drives recomposition`() {
        // 关键断言：底层必须是 Compose State，而不是普通字段。
        // 普通字段也能通过上面那条 `can be turned off and back on` —— 但它不驱动重组，
        // 于是 A/B 对比会失效。这条把"可观察"这件事单独钉住。
        GlassPreferences.enabled = false
        assertFalse(GlassPreferences.enabledState.value)

        GlassPreferences.enabled = true
        assertTrue(GlassPreferences.enabledState.value)
    }

    @Test
    fun `toggling through the state is visible through enabled`() {
        // 反向一致性：将来若有地方直接写 enabledState（例如从 settings 恢复），
        // `enabled` 读到的必须是同一个值，不能出现两个真值源。
        GlassPreferences.enabledState.value = false
        assertFalse(GlassPreferences.enabled)

        GlassPreferences.enabledState.value = true
        assertTrue(GlassPreferences.enabled)
    }

    @Test
    fun `preference is independent from device capability`() {
        // 偏好（用户意图）与能力（设备能不能）是两个维度，测试里用纯函数版本验证：
        // 偏好开 + 能力不足 → 仍然不启用；偏好关 + 能力足够 → 也不启用。
        assertFalse(GlassSupport.isEnabled(sdkInt = 30, userPrefersGlass = true))
        assertFalse(GlassSupport.isEnabled(sdkInt = 36, userPrefersGlass = false))
        assertTrue(GlassSupport.isEnabled(sdkInt = 36, userPrefersGlass = true))
    }

    @Test
    fun `degraded environment carries no backdrop`() {
        // 退化路径必须是"真的没有 backdrop"，而不是"有 backdrop 但不用" ——
        // 否则每帧仍会付一遍离屏录制，性能对比就没有意义了。
        assertFalse(NoGlassEnvironment.enabled)
        assertEquals(null, NoGlassEnvironment.backdrop)
    }
}
