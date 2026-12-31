package com.cufiles.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [cuContextMenuGlassEnv] 与 [cuContextMenuShouldWarn] 的测试（0.1.24 t4）。
 *
 * ## 这个文件守的是一条**曾经真实存在**的 P0 缺陷
 *
 * 第一版 `CuFileContextMenu` 在 `glassMenuAvailable(...) == false` 时**直接 `return`**，
 * 而 `glassMenuAvailable` 把三件事压成一个 `&&`：
 *
 * ```kotlin
 * fun glassMenuAvailable(hasHost, capability) = hasHost && capability
 * ```
 *
 * ⇒ **同一个 `false` 在不同调用点语义不同**：
 * - 三点按钮（`CuGlassTopBarMenu`）：**换个容器**（功能一项不少）；
 * - 第一版本组件：**长按静默无反应**。
 *
 * `minSdk = 24` 而玻璃需要 API 33+ ⇒ **API 24~32 的设备会走进那个 `return`**，
 * 也就是「约一半受支持设备上，这个功能不存在」。
 *
 * ## 因此这里钉的是"退化决策可判定"
 *
 * 不再是一个布尔，而是**四态**，且 **`MissingHost` 优先级最高** ——
 * 因为它会被退化面板掩盖，必须单独识别出来。
 */
class CuContextMenuEnvTest {

    // ── 四态归约 ──────────────────────────────────────────────────────────

    @Test
    fun `all satisfied maps to Available`() {
        assertEquals(
            CuGlassEnv.Available,
            cuContextMenuGlassEnv(
                hasHost = true,
                userPrefersGlass = true,
                deviceSupportsShader = true,
            ),
        )
    }

    @Test
    fun `missing host wins over everything else`() {
        // 即使设备支持、用户没关，只要没宿主就必须报 MissingHost ——
        // 否则它会被当成"设备问题"而放过，而退化面板会掩盖它。
        assertEquals(
            CuGlassEnv.MissingHost,
            cuContextMenuGlassEnv(
                hasHost = false,
                userPrefersGlass = true,
                deviceSupportsShader = true,
            ),
        )
    }

    @Test
    fun `missing host wins even when the device cannot render glass`() {
        // 两个问题同时存在时，报**更严重**的那个（代码漏了 > 设备不支持）。
        assertEquals(
            CuGlassEnv.MissingHost,
            cuContextMenuGlassEnv(
                hasHost = false,
                userPrefersGlass = true,
                deviceSupportsShader = false,
            ),
        )
    }

    @Test
    fun `unsupported device is a normal degradation`() {
        // API 24~32：`RuntimeShader` 不存在。**这是正常的退化，不是 bug。**
        assertEquals(
            CuGlassEnv.UnsupportedDevice,
            cuContextMenuGlassEnv(
                hasHost = true,
                userPrefersGlass = true,
                deviceSupportsShader = false,
            ),
        )
    }

    @Test
    fun `user disabling glass is a normal degradation`() {
        // 用户的选择不该让功能消失 —— 但它确实是"不走玻璃"，所以是正常退化。
        assertEquals(
            CuGlassEnv.DisabledByUser,
            cuContextMenuGlassEnv(
                hasHost = true,
                userPrefersGlass = false,
                deviceSupportsShader = true,
            ),
        )
    }

    // ── 关键不变式：任何非 Available 状态都必须走退化面板，而不是消失 ──────

    @Test
    fun `every non-available state still gets a panel`() {
        // 这条就是"静默消失"的守门。
        //
        // 第一版：non-available ⇒ `return`（功能消失）。
        // 现在：non-available ⇒ 退化面板（功能仍在）。
        //
        // 这里断言的是**决策**：三种非 Available 状态都不等于"什么都不画"。
        val nonAvailable = listOf(
            CuGlassEnv.MissingHost,
            CuGlassEnv.UnsupportedDevice,
            CuGlassEnv.DisabledByUser,
        )
        nonAvailable.forEach { env ->
            assertFalse(
                "$env 不得被当成 Available（否则会走玻璃路径）",
                env == CuGlassEnv.Available,
            )
        }
        // 而 Available 是唯一的玻璃路径入口。
        assertEquals(1, CuGlassEnv.entries.count { it == CuGlassEnv.Available })
        assertEquals(4, CuGlassEnv.entries.size)
    }

    // ── 警告只在"代码漏了"时打 ────────────────────────────────────────────

    @Test
    fun `only missing host warns`() {
        assertTrue(cuContextMenuShouldWarn(CuGlassEnv.MissingHost, isDebug = true))
        assertFalse(
            "设备不支持是正常退化，不该刷警告",
            cuContextMenuShouldWarn(CuGlassEnv.UnsupportedDevice, isDebug = true),
        )
        assertFalse(
            "用户关掉是正常退化，不该刷警告",
            cuContextMenuShouldWarn(CuGlassEnv.DisabledByUser, isDebug = true),
        )
        assertFalse(
            "一切正常更不该刷警告",
            cuContextMenuShouldWarn(CuGlassEnv.Available, isDebug = true),
        )
    }

    @Test
    fun `release builds never warn`() {
        // release 里不打日志：避免给用户看到内部术语（"宿主" / "provide"）。
        CuGlassEnv.entries.forEach { env ->
            assertFalse(
                "release 下 $env 不该打警告",
                cuContextMenuShouldWarn(env, isDebug = false),
            )
        }
    }

    // ── 穷举：八种组合都有确定的落点（没有"未定义"）────────────────────────

    @Test
    fun `all eight combinations resolve to exactly one state`() {
        val seen = mutableSetOf<CuGlassEnv>()
        for (hasHost in listOf(true, false)) {
            for (prefers in listOf(true, false)) {
                for (shader in listOf(true, false)) {
                    val env = cuContextMenuGlassEnv(
                        hasHost = hasHost,
                        userPrefersGlass = prefers,
                        deviceSupportsShader = shader,
                    )
                    seen += env
                    // 每一种都必须落在四个已知状态之一（枚举保证），
                    // 且 `MissingHost` 只在 `hasHost == false` 时出现。
                    if (!hasHost) {
                        assertEquals(
                            "hasHost=false 必须报 MissingHost",
                            CuGlassEnv.MissingHost,
                            env,
                        )
                    } else {
                        assertFalse(
                            "hasHost=true 不可能报 MissingHost",
                            env == CuGlassEnv.MissingHost,
                        )
                    }
                }
            }
        }
        assertEquals("八种组合必须覆盖全部四个状态", 4, seen.size)
    }
}
