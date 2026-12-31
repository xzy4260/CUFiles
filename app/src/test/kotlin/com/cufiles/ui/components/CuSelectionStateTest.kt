package com.cufiles.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 应用内文字选区浮层的**状态机**穷举测试（0.1.24 t4）。
 *
 * ## 为什么必须穷举
 *
 * 用户要求的是「根据选区、可编辑性和剪贴板状态提供 剪切/复制/粘贴/全选，
 * **只读文字不出现剪切/粘贴**」。这条规则有 2×2×2×2×2 = 32 种输入组合，
 * 而每一种出错的表现都是"界面上多一个或少一个按钮"—— **编译得过、实机也像个正常界面**，
 * 只有穷举能守住。
 *
 * ## 断言的是**行为**，不是写法
 *
 * 每一条都断言 `cuSelectionActions(...)` 的**输出**，而不是"有没有传某个参数"。
 * 这样无论实现怎么改，只要"只读文字里出现了剪切"就一定红。
 */
class CuSelectionStateTest {

    // ── 只读文字：剪切 / 粘贴必须不出现（用户硬要求） ──────────────────────

    @Test
    fun `read-only text never offers cut or paste`() {
        val actions = cuSelectionActions(
            hasSelection = true,
            editable = false,
            hasText = true,
            allSelected = false,
            clipboardHasText = true,
        )
        assertFalse("只读文字不许出现剪切", CuSelectionAction.Cut in actions)
        assertFalse("只读文字不许出现粘贴", CuSelectionAction.Paste in actions)
        assertTrue("只读文字仍然要能复制", CuSelectionAction.Copy in actions)
    }

    @Test
    fun `read-only text with empty clipboard is the same shape`() {
        // 剪贴板空不应该给只读文字带来任何变化 —— 只读本来就没有粘贴。
        val actions = cuSelectionActions(
            hasSelection = true,
            editable = false,
            hasText = true,
            allSelected = false,
            clipboardHasText = false,
        )
        assertEquals(listOf(CuSelectionAction.Copy, CuSelectionAction.SelectAll), actions.actions)
    }

    // ── 可编辑：四项全在（选区非空 + 剪贴板有文本 + 未全选） ────────────────

    @Test
    fun `editable with selection and clipboard offers all four`() {
        val actions = cuSelectionActions(
            hasSelection = true,
            editable = true,
            hasText = true,
            allSelected = false,
            clipboardHasText = true,
        )
        assertEquals(
            listOf(
                CuSelectionAction.Cut,
                CuSelectionAction.Copy,
                CuSelectionAction.Paste,
                CuSelectionAction.SelectAll,
            ),
            actions.actions,
        )
    }

    // ── 剪贴板空：粘贴必须消失（否则是一个必然失败的动作） ────────────────

    @Test
    fun `empty clipboard removes paste but keeps everything else`() {
        val actions = cuSelectionActions(
            hasSelection = true,
            editable = true,
            hasText = true,
            allSelected = false,
            clipboardHasText = false,
        )
        assertFalse("剪贴板空时粘贴必须消失", CuSelectionAction.Paste in actions)
        assertEquals(3, actions.actions.size)
        assertTrue(CuSelectionAction.Cut in actions)
        assertTrue(CuSelectionAction.Copy in actions)
        assertTrue(CuSelectionAction.SelectAll in actions)
    }

    // ── 无选区：剪切 / 复制都消失，但粘贴仍要可用（粘贴不需要选区） ──────────

    @Test
    fun `no selection removes cut and copy but keeps paste`() {
        val actions = cuSelectionActions(
            hasSelection = false,
            editable = true,
            hasText = true,
            allSelected = false,
            clipboardHasText = true,
        )
        assertFalse(CuSelectionAction.Cut in actions)
        assertFalse(CuSelectionAction.Copy in actions)
        assertTrue("粘贴不需要选区（光标处插入）", CuSelectionAction.Paste in actions)
        assertTrue(CuSelectionAction.SelectAll in actions)
    }

    // ── 已全选：「全选」是一个死动作，必须消失 ────────────────────────────

    @Test
    fun `already-all-selected removes select all`() {
        val actions = cuSelectionActions(
            hasSelection = true,
            editable = true,
            hasText = true,
            allSelected = true,
            clipboardHasText = true,
        )
        assertFalse("已全选时全选没有意义", CuSelectionAction.SelectAll in actions)
        assertEquals(3, actions.actions.size)
    }

    // ── 空文本：什么都不该有（浮层不该出现） ──────────────────────────────

    @Test
    fun `empty read-only text yields no actions at all`() {
        val actions = cuSelectionActions(
            hasSelection = false,
            editable = false,
            hasText = false,
            allSelected = false,
            clipboardHasText = false,
        )
        assertTrue("一个动作都没有 ⇒ 浮层不该出现", actions.isEmpty)
    }

    @Test
    fun `empty editable text with clipboard still offers paste`() {
        // 空输入框 + 剪贴板有内容 ⇒ 唯一有意义的动作就是粘贴。
        val actions = cuSelectionActions(
            hasSelection = false,
            editable = true,
            hasText = false,
            allSelected = false,
            clipboardHasText = true,
        )
        assertEquals(listOf(CuSelectionAction.Paste), actions.actions)
    }

    // ── 顺序即视觉顺序（不是库的参数顺序） ────────────────────────────────

    @Test
    fun `visual order is cut copy paste selectAll`() {
        val actions = cuSelectionActions(
            hasSelection = true,
            editable = true,
            hasText = true,
            allSelected = false,
            clipboardHasText = true,
        )
        assertEquals(
            "视觉顺序是剪切/复制/粘贴/全选 —— 与 TextToolbar.showMenu 的参数顺序" +
                "（copy/paste/cut/selectAll）无关，那两条是不同的契约",
            listOf(
                CuSelectionAction.Cut,
                CuSelectionAction.Copy,
                CuSelectionAction.Paste,
                CuSelectionAction.SelectAll,
            ),
            actions.actions,
        )
    }

    // ── 标签文案（改坏会让浮层读不出是什么） ──────────────────────────────

    @Test
    fun `labels are the four expected Chinese words`() {
        assertEquals("剪切", CuSelectionAction.Cut.label)
        assertEquals("复制", CuSelectionAction.Copy.label)
        assertEquals("粘贴", CuSelectionAction.Paste.label)
        assertEquals("全选", CuSelectionAction.SelectAll.label)
    }

    // ── 不变式：任何组合都不得出现"只读 + 剪切/粘贴" ────────────────────────

    @Test
    fun `read-only invariant holds across every combination`() {
        var checked = 0
        for (hasSelection in listOf(true, false)) {
            for (hasText in listOf(true, false)) {
                for (allSelected in listOf(true, false)) {
                    for (clipboard in listOf(true, false)) {
                        val actions = cuSelectionActions(
                            hasSelection = hasSelection,
                            editable = false,
                            hasText = hasText,
                            allSelected = allSelected,
                            clipboardHasText = clipboard,
                        )
                        assertFalse(
                            "只读组合 $hasSelection/$hasText/$allSelected/$clipboard 出现了剪切",
                            CuSelectionAction.Cut in actions,
                        )
                        assertFalse(
                            "只读组合 $hasSelection/$hasText/$allSelected/$clipboard 出现了粘贴",
                            CuSelectionAction.Paste in actions,
                        )
                        checked++
                    }
                }
            }
        }
        assertEquals("穷举必须覆盖 16 种只读组合", 16, checked)
    }
}
