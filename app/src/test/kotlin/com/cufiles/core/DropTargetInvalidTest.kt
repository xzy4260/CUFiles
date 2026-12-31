package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 判据 8 的守门（0.1.26）：**投放面板期间目标失效 ⇒ 取消**。
 *
 * ## 用户原话
 *
 * > 「面板显示期间若目标**失效**，取消并提示，**不得悄悄改投新目录**」
 *
 * ## 本文件的三段结构（后两段比第一段更重要）
 *
 * | 段 | 测什么 | 为什么重要 |
 * |---|---|---|
 * | 一 | **[dropTargetInvalid] 本身对不对** | 这是功能 |
 * | 二 | **用户要求的语义边界** | "切走又切回"应当允许 —— 防止将来有人按"中间不能变过"收紧 |
 * | 三 | **我们依赖的前提 / 我们声明的风险** | `LocalPath.of()` 的规范化行为，以及"绕过它就会失配" |
 *
 * **⇒ 后两段不是测这个函数，而是测"它对的前提还在不在"** ——
 * 前提消失时功能会静默错，而只有这两段会红。
 */
class DropTargetInvalidTest {

    private fun local(path: String) = FileLocation.LocalPath.of(path)

    // ══════════════════════════════ 一、函数本身

    /** 同一目录 ⇒ **有效**（不取消）。 */
    @Test
    fun `the same directory keeps the drop valid`() {
        assertFalse(
            "目标目录没变 ⇒ 应当允许执行",
            dropTargetInvalid(
                snapshot = local("/storage/emulated/0/a"),
                current = local("/storage/emulated/0/a"),
            ),
        )
    }

    /**
     * 目录变了 ⇒ **失效**（取消并提示）。这是判据 8 的核心。
     *
     * ## 为什么不能写"换栏"
     *
     * `targetSlot` 在松手时是 `val`（`BrowserScreen` 里计算一次就不再变），
     * ⇒ **"改投另一栏"在实现上不可能发生** ⇒ 用"换栏"当输入是**测一个不可达的场景**。
     *
     * 真正要守的是：**同一栏的目录被人改掉了**。
     */
    @Test
    fun `a different directory invalidates the panel`() {
        assertTrue(
            "目标目录变了 ⇒ 必须取消（不得悄悄改投）",
            dropTargetInvalid(
                snapshot = local("/storage/emulated/0/a"),
                current = local("/storage/emulated/0/b"),
            ),
        )
    }

    // ══════════════════════════════ 二、用户要求的语义边界

    /**
     * **切走又切回同一目录 ⇒ 仍然有效。**
     *
     * ## 这是一个刻意的语义边界，不是缺陷
     *
     * 判据只保证「**执行时目录 == 松手时目录**」，**不保证"中间没动过"**。
     *
     * 而用户原话是「若目标**失效**」—— 「失效」= **执行时不可用**，不是"中间变过"。
     * ⇒ 用户切走又切回 ⇒ 目标此刻**可用** ⇒ **应当允许**。
     *
     * **⚠️ 若将来有人按"中间不能变过"去收紧，这条测试会红** ——
     * 那时请回来看这段 KDoc，而不是删掉这条测试。
     */
    @Test
    fun `returning to the same directory keeps the panel valid`() {
        assertFalse(
            "用户切走又切回同一目录 ⇒ 目标此刻可用 ⇒ 应当允许（判据只保证" +
                "「执行时 == 松手时」，不保证中间没动过）",
            dropTargetInvalid(
                snapshot = local("/storage/emulated/0/a"),
                current = local("/storage/emulated/0/a"),
            ),
        )
    }

    // ═══════════════ 三、前提与风险（这两条不测函数，测它依赖的东西）

    /**
     * **前提**：`LocalPath.of()` 会把 `/sdcard` 展开成 `/storage/emulated/0`。
     *
     * 判据 8 依赖"同一目录 ⇒ 相等"，而别名路径 (`/sdcard/x`) 与规范路径
     * (`/storage/emulated/0/x`) 只有在 `of()` 做规范化时才相等。
     *
     * ⇒ **若哪天 `of()` 不再规范化，判据 8 会对别名路径误报"目标已改变"**（而本文件会红）。
     */
    @Test
    fun `normalisation makes aliases equal`() {
        assertEquals(
            "`LocalPath.of()` 必须把别名展开成主存储 —— 这是判据 8「同一目录相等」的前提",
            local("/storage/emulated/0"),
            local("/sdcard"),
        )
        assertEquals(
            "带子路径的别名同样要展开",
            local("/storage/emulated/0/x"),
            local("/sdcard/x"),
        )
    }

    /**
     * **风险的负面证据**：绕过 `of()` 直接构造**未规范化**的 `LocalPath` ⇒ 与规范化后的**不相等**。
     *
     * ## 为什么必须用双斜杠，不能用 `..`
     *
     * `normalize` 先**展开别名**、再**解析 `..`**：
     * ```
     * of("/sdcard/../x") → "/storage/emulated/0/../x" → "/storage/emulated/x"   ← 跳出 primary 的父级
     * of("/sdcard/x")    → "/storage/emulated/0/x"
     * ```
     * ⇒ **两者语义本来就不同** ⇒ 用它们做反例，`assertNotEquals` 会通过，
     * 但**证明不了"绕过 of() 的后果"**（那只是"两个不同路径不相等"这句废话）。
     *
     * ⇒ 必须用**语义相同、写法不同**的输入：**双斜杠**（空段）。
     */
    @Test
    fun `an unnormalised construction is not equal to a normalised one`() {
        assertNotEquals(
            "直接构造未规范化的 LocalPath 与 of() 的结果**不相等** —— 这就是 " +
                "`dropTargetInvalid` KDoc 里声明的风险是真的证据（误报「目标已改变」）",
            FileLocation.LocalPath("/storage/emulated/0//x"),
            local("/storage/emulated/0//x"),
        )
    }
}
