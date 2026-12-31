package com.cufiles.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 主题与玻璃特效的最低版本独立验证。
 */
class ThemeDispatchTest {

    @Test
    fun `sdk below minSdk maps to md2`() {
        assertEquals(ThemeKind.MD2, ThemeDispatch.kindForSdk(21))
        assertEquals(ThemeKind.MD2, ThemeDispatch.kindForSdk(23))
    }

    @Test
    fun `android 7 through 12L use the full Miuix UI without runtime shaders`() {
        for (sdk in 24..32) {
            assertEquals(ThemeKind.MIUIX, ThemeDispatch.kindForSdk(sdk))
            assertFalse(com.cufiles.ui.glass.GlassSupport.isEnabled(sdk, true))
        }
    }

    @Test
    fun `sdk 33 and above maps to miuix`() {
        assertEquals(ThemeKind.MIUIX, ThemeDispatch.kindForSdk(33))
        assertEquals(ThemeKind.MIUIX, ThemeDispatch.kindForSdk(34))
        assertEquals(ThemeKind.MIUIX, ThemeDispatch.kindForSdk(36))
        assertEquals(ThemeKind.MIUIX, ThemeDispatch.kindForSdk(37))
    }

    @Test
    fun `the miuix minimum is android 7`() {
        assertEquals(24, ThemeDispatch.MIUIX_MIN_SDK)
    }

    @Test
    fun `only the miuix engine is implemented`() {
        assertTrue(ThemeDispatch.engineFor(ThemeKind.MIUIX).isImplemented)
        assertFalse(ThemeDispatch.engineFor(ThemeKind.MD3E).isImplemented)
        assertFalse(ThemeDispatch.engineFor(ThemeKind.MD2).isImplemented)
    }

    @Test
    fun `engine kind matches the requested family`() {
        ThemeKind.entries.forEach { kind ->
            assertEquals(kind, ThemeDispatch.engineFor(kind).kind)
        }
    }

    @Test
    fun `all installable versions share the Miuix engine`() {
        assertEquals(MiuixThemeEngine, ThemeDispatch.engineForSdk(33))
        assertEquals(MiuixThemeEngine, ThemeDispatch.engineForSdk(36))
        assertEquals(MiuixThemeEngine, ThemeDispatch.engineForSdk(32))
        assertEquals(MiuixThemeEngine, ThemeDispatch.engineForSdk(24))
        assertTrue(ThemeDispatch.engineForSdk(23) is Md2ThemeEngine)
    }

    @Test
    fun `rendering does not depend on the glass setting`() {
        for (sdk in 24..37) {
            assertTrue(ThemeDispatch.engineForSdk(sdk).isImplemented)
            assertFalse(com.cufiles.ui.glass.GlassSupport.isEnabled(sdk, false))
        }
    }

    @Test
    fun `miuix capabilities follow the sdk generation`() {
        assertFalse(MiuixCapabilities.supportsOn(MiuixCapability.BACKGROUND_BLUR, 30))
        assertTrue(MiuixCapabilities.supportsOn(MiuixCapability.BACKGROUND_BLUR, 31))
        assertFalse(MiuixCapabilities.supportsOn(MiuixCapability.MONET_DYNAMIC_COLORS, 30))
        assertTrue(MiuixCapabilities.supportsOn(MiuixCapability.MONET_DYNAMIC_COLORS, 31))
        assertTrue(MiuixCapabilities.supportsOn(MiuixCapability.VARIABLE_SYMBOLS, 24))
        assertTrue(MiuixCapabilities.supportsOn(MiuixCapability.OVERSCROLL_STRETCH, 24))
    }

    @Test
    fun `capability min sdk constants are centralized`() {
        assertEquals(31, MiuixCapabilities.BACKGROUND_BLUR_MIN_SDK)
        assertEquals(31, MiuixCapabilities.MONET_MIN_SDK)
        assertEquals(
            MiuixCapabilities.MONET_MIN_SDK,
            MiuixCapabilities.minSdkOf(MiuixCapability.MONET_DYNAMIC_COLORS),
        )
    }
}
