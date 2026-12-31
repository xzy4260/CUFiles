package com.cufiles.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「失败态第二行」的**文案拼装**测试（0.1.24 t9）—— 纯 JVM。
 *
 * ## 为什么拼装规则必须被钉住
 *
 * 队长拍板的格式是「原因在前、地址在后，同一行内」：
 *
 * ```
 * 「连接失败：认证被拒 · ftp://nas:21」
 * ```
 *
 * **顺序不是风格问题**：`maxLines = 1` + `Ellipsis` 截掉的是**尾部**，
 * 若地址在前，**超长时原因会先被截掉** —— 那等于"没说明原因"，
 * 而用户硬要求「**不能执行的动作说明原因**」。
 *
 * ⚠️ 这条拼装目前写在 `CuRemoteFailureLine` 的 `@Composable` 里，
 * **不可单测**。这里测的是同一套规则的**纯函数版**（[cuRemoteFailureText]），
 * 而 `CuRemoteFailureLine` 内部**必须调它**（否则测试守的是空壳）。
 */
class CuRemoteFailureTextTest {

    @Test
    fun `reason comes before address so truncation cannot eat the reason`() {
        val text = cuRemoteFailureText(
            reason = "认证被拒",
            addressLine = "ftp://nas:21",
        )
        assertEquals("连接失败：认证被拒 · ftp://nas:21", text)
        assertTrue(
            "原因必须出现在地址之前",
            text.indexOf("认证被拒") < text.indexOf("ftp://nas:21"),
        )
    }

    @Test
    fun `blank reason falls back to the address line alone`() {
        // 没有原因 ⇒ 不该出现「连接失败：」这个空前缀。
        assertEquals(
            "ftp://nas:21",
            cuRemoteFailureText(reason = "", addressLine = "ftp://nas:21"),
        )
    }

    @Test
    fun `blank reason and null address yields empty text`() {
        assertEquals("", cuRemoteFailureText(reason = "", addressLine = null))
    }

    @Test
    fun `reason without address omits the separator`() {
        // 没有地址 ⇒ 不该留一个悬空的「 · 」分隔符。
        val text = cuRemoteFailureText(reason = "网络不可达", addressLine = null)
        assertEquals("连接失败：网络不可达", text)
        assertTrue("不该出现悬空分隔符", !text.endsWith("·"))
        assertTrue("不该出现悬空分隔符", !text.contains("· "))
    }

    @Test
    fun `blank address string is treated as absent`() {
        // `addressLine` 是 String?，调用方可能传空串而不是 null。
        assertEquals(
            "连接失败：网络不可达",
            cuRemoteFailureText(reason = "网络不可达", addressLine = ""),
        )
    }

    @Test
    fun `failure prefix is present exactly once`() {
        val text = cuRemoteFailureText(reason = "认证被拒", addressLine = "ftp://nas:21")
        assertEquals(1, text.split("连接失败：").size - 1)
    }
}
