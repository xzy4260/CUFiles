package com.cufiles.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [symlinkStateOf] 的映射测试（0.1.24 t4）。
 *
 * ## 关键的一条是"自相矛盾"那一档
 *
 * `isSymlink = false && linkBroken = true` 是数据层**不该**产生的状态。
 * 但字段是公开的、带默认值的，**任何人都能构造出它**。
 * 如果映射写成 `if (linkBroken) Broken else if (isSymlink) Link else None`，
 * 那么一个**普通文件**就会被标成"失效链接" —— 用户看到的是"这个文件坏了"，
 * 而它根本没坏。
 *
 * 正确的口径是：**`linkBroken` 只在 `isSymlink` 为真时才有意义**，
 * 矛盾态退回 `None`（"不是链接"比"标错了"安全）。
 */
class CuSymlinkStateTest {

    @Test
    fun `not a symlink maps to None`() {
        assertEquals(SymlinkState.None, symlinkStateOf(isSymlink = false, linkBroken = false))
    }

    @Test
    fun `symlink without evidence of breakage maps to Link`() {
        assertEquals(SymlinkState.Link, symlinkStateOf(isSymlink = true, linkBroken = false))
    }

    @Test
    fun `symlink with evidence of breakage maps to Broken`() {
        assertEquals(SymlinkState.Broken, symlinkStateOf(isSymlink = true, linkBroken = true))
    }

    @Test
    fun `contradictory state falls back to None not Broken`() {
        // 这是本类最重要的一条：普通文件绝不能被标成失效链接。
        assertEquals(
            "isSymlink=false + linkBroken=true 必须退回 None",
            SymlinkState.None,
            symlinkStateOf(isSymlink = false, linkBroken = true),
        )
    }

    @Test
    fun `only None is invisible`() {
        assertEquals(false, SymlinkState.None.visible)
        assertEquals(true, SymlinkState.Link.visible)
        assertEquals(true, SymlinkState.Broken.visible)
    }

    @Test
    fun `every combination maps to exactly one state`() {
        // 穷举四条，确认没有哪一档落到未定义行为。
        val table = listOf(
            (false to false) to SymlinkState.None,
            (false to true) to SymlinkState.None,
            (true to false) to SymlinkState.Link,
            (true to true) to SymlinkState.Broken,
        )
        table.forEach { (input, expected) ->
            assertEquals(
                "输入 $input",
                expected,
                symlinkStateOf(isSymlink = input.first, linkBroken = input.second),
            )
        }
    }
}
