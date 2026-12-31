package com.cufiles.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * glass 闸门的纯函数测试。
 *
 * ## 为什么这些用例必须存在
 *
 * `GlassSupport.isEnabled` 是**唯一的**"glass 到底开不开"的判定。
 * 它错了会有两种都很严重的后果，且都不会被 UI 测试抓到：
 *
 * - **放宽**（把 33 写成 31）：在 API 31/32 设备上 glass 组件会走到
 *   `android.graphics.RuntimeShader` 的代码路径 —— 而那个类从 API 33 才有，
 *   老系统上直接 `NoClassDefFoundError`。我们为了保住 `minSdk 24` 用了
 *   `tools:overrideLibrary`，**manifest merger 不会再替我们检查这件事**，
 *   所以这个闸门就是唯一的防线。
 * - **收紧**（把 33 写成 34）：API 33 设备（Android 13）上玻璃效果整屏消失，
 *   而且没有任何报错 —— 属于"静默功能缺失"，最难发现。
 *
 * 因此这里把边界（32 / 33）逐点钉住，并把"用户偏好"这一维也覆盖到：
 * 关闭偏好必须能让**支持的设备**也走退化路径，这是性能出问题时的逃生口。
 */
class GlassSupportTest {

    @Test
    fun `runtime shader min sdk is 33`() {
        // 与 miuix-material 的 isRuntimeShaderSupported() 同一判据
        // （android.graphics.RuntimeShader 自 Android 13 / TIRAMISU 起可用）。
        assertEquals(33, GlassSupport.RUNTIME_SHADER_MIN_SDK)
    }

    @Test
    fun `sdk 32 is below the runtime shader floor`() {
        // Android 12L：glass 必须整体关闭。
        assertFalse(GlassSupport.isEnabled(sdkInt = 32, userPrefersGlass = true))
    }

    @Test
    fun `sdk 33 enables glass when preferred`() {
        // Android 13：边界内的第一档，必须开。
        assertTrue(GlassSupport.isEnabled(sdkInt = 33, userPrefersGlass = true))
    }

    @Test
    fun `sdk 36 enables glass when preferred`() {
        // 验证用模拟器（emulator-5554）是 API 36。
        assertTrue(GlassSupport.isEnabled(sdkInt = 36, userPrefersGlass = true))
    }

    @Test
    fun `user preference off disables glass even on supported sdk`() {
        // 逃生口：性能不达标时用户/开发者能整体关掉，即使设备支持。
        assertFalse(GlassSupport.isEnabled(sdkInt = 36, userPrefersGlass = false))
    }

    @Test
    fun `user preference off disables glass on unsupported sdk`() {
        // 两个条件都为假：不能因为"偏好关闭"就把能力判断短路成 true。
        assertFalse(GlassSupport.isEnabled(sdkInt = 24, userPrefersGlass = false))
    }

    @Test
    fun `minSdk 24 stays disabled`() {
        // 工程 minSdk=24（Android 7）。这里显式钉住：这是 manifest 用
        // tools:overrideLibrary 放行 miuix-blur 的前提，若哪天闸门被放宽，
        // 这条用例会先红。
        assertFalse(GlassSupport.isEnabled(sdkInt = 24, userPrefersGlass = true))
    }

    @Test
    fun `every sdk below the floor is disabled`() {
        // 穷举 0..32：任何一档都不许漏。
        for (sdk in 0..32) {
            assertFalse(
                "sdk=$sdk 必须禁用 glass",
                GlassSupport.isEnabled(sdkInt = sdk, userPrefersGlass = true),
            )
        }
    }

    @Test
    fun `every sdk at or above the floor is enabled when preferred`() {
        // 穷举 33..40：任何一档都不许误禁。
        for (sdk in 33..40) {
            assertTrue(
                "sdk=$sdk 必须启用 glass",
                GlassSupport.isEnabled(sdkInt = sdk, userPrefersGlass = true),
            )
        }
    }

    @Test
    fun `no glass environment has no backdrop`() {
        // 退化环境必须真正没有 backdrop —— 界面层就是靠这个 null 走平铺兜底的。
        assertFalse(NoGlassEnvironment.enabled)
        assertEquals(null, NoGlassEnvironment.backdrop)
    }
}
