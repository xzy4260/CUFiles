package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 高刷新率模式选择策略的纯 JVM 测试（0.1.61）。
 *
 * 这里钉住的是「高刷屏应该选哪个模式」：必须同分辨率、取最高刷新率、已在高档
 * 不重复写窗口属性、并兼容只把可变刷新率挂在 `alternativeRefreshRates` 的机型。
 */
class RefreshRatePolicyTest {

    private fun mode(
        id: Int,
        w: Int = 1080,
        h: Int = 2400,
        rate: Float,
        alternatives: List<Float> = emptyList(),
    ) = RefreshRatePolicy.Mode(
        modeId = id,
        width = w,
        height = h,
        refreshRate = rate,
        alternativeRefreshRates = alternatives,
    )

    @Test
    fun `picks the highest refresh rate at the current resolution`() {
        val current = mode(id = 1, rate = 60f)
        val supported = listOf(
            mode(id = 1, rate = 60f),
            mode(id = 2, rate = 90f),
            mode(id = 3, rate = 120f),
        )
        val choice = RefreshRatePolicy.choose(current, supported)
        assertEquals(RefreshRatePolicy.Choice(modeId = 3, refreshRate = 120f), choice)
    }

    @Test
    fun `never trades resolution for a higher refresh rate`() {
        val current = mode(id = 1, w = 1440, h = 3200, rate = 60f)
        val supported = listOf(
            mode(id = 1, w = 1440, h = 3200, rate = 60f),
            mode(id = 2, w = 1440, h = 3200, rate = 120f),
            mode(id = 3, w = 1080, h = 2400, rate = 144f),
        )
        val choice = RefreshRatePolicy.choose(current, supported)
        assertEquals(RefreshRatePolicy.Choice(modeId = 2, refreshRate = 120f), choice)
    }

    @Test
    fun `returns null when the display is already at its highest rate`() {
        val current = mode(id = 2, rate = 120f)
        val supported = listOf(
            mode(id = 1, rate = 60f),
            mode(id = 2, rate = 120f),
        )
        assertNull(RefreshRatePolicy.choose(current, supported))
    }

    @Test
    fun `uses alternative refresh rates on the current mode`() {
        val current = mode(id = 1, rate = 60f, alternatives = listOf(90f, 120f))
        val supported = listOf(current)
        val choice = RefreshRatePolicy.choose(current, supported)
        assertEquals(RefreshRatePolicy.Choice(modeId = 1, refreshRate = 120f), choice)
    }

    @Test
    fun `falls back to the current mode when supported modes are empty`() {
        val current = mode(id = 1, rate = 60f, alternatives = listOf(120f))
        val choice = RefreshRatePolicy.choose(current, emptyList())
        assertEquals(RefreshRatePolicy.Choice(modeId = 1, refreshRate = 120f), choice)
    }

    @Test
    fun `returns null without mode information`() {
        assertNull(RefreshRatePolicy.choose(null, listOf(mode(id = 1, rate = 120f))))
        assertNull(RefreshRatePolicy.choose(mode(id = 1, rate = 60f), emptyList()))
    }

    @Test
    fun `ignores tiny float noise when already at the top rate`() {
        val current = mode(id = 1, rate = 119.995f)
        val supported = listOf(mode(id = 1, rate = 119.995f), mode(id = 2, rate = 120f))
        assertNull(RefreshRatePolicy.choose(current, supported))
    }
}
