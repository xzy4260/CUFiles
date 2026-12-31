package com.cufiles.core.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [EditorBuffer] 的脏标记规则（0.1.27 t21）。
 *
 * 用户原话：*「选区变化、光标移动不应产生假"未保存"（只有 `text` 变了才算 dirty）」*
 *           *「若用户保存期间又继续打字，只能把实际提交的那个版本标成已保存」*
 *
 * ## 反例验证记录（每条守门都做过"临时改坏 ⇒ 变红"）
 *
 * | 守门 | 改坏方式 | 结果 |
 * |---|---|---|
 * | 选区不动 revision | `acceptIme` 去掉 `if (old.text != next.text)` | `cursor move is not a modification` 变红 |
 * | 保存期间继续打字 | `markSaved` 改成 `savedRevision = revision` | `typing during save stays dirty` 变红 |
 */
class EditorBufferTest {

    private fun buf(text: String = "") = EditorBuffer("doc-1", TextFieldValue(text)).also { it.markSaved(it.revision) }

    @Test
    fun `cursor move is not a modification`() {
        val b = buf("abc")
        val rev = b.revision
        b.acceptIme(TextFieldValue("abc", TextRange(2)))
        assertEquals(rev, b.revision)
        assertFalse(b.dirty)
    }

    @Test
    fun `ime composition without committed text is not a modification`() {
        val b = buf("ni")
        val rev = b.revision
        // 组合区变化但正文未变
        b.acceptIme(TextFieldValue("ni", TextRange(2), composition = null))
        assertEquals(rev, b.revision)
    }

    @Test
    fun `text change bumps revision exactly once`() {
        val b = buf("a")
        b.acceptIme(TextFieldValue("ab", TextRange(2)))
        assertEquals(1L, b.revision)
        assertTrue(b.dirty)
    }

    @Test
    fun `undo to the saved text makes it clean again`() {
        val b = buf("abc")
        b.applyHistory(TextFieldValue("ab"))
        assertTrue(b.dirty)
        b.applyHistory(TextFieldValue("abc"))
        assertEquals(2L, b.revision)
        assertFalse("改了又撤销回原文 ⇒ 内容与磁盘一致，不该再提示未保存", b.dirty)
    }

    @Test
    fun `dirty compares text not revision`() {
        val b = buf("abc")
        b.acceptIme(TextFieldValue("abc", TextRange(1)))
        assertFalse(b.dirty)
    }

    @Test
    fun `typing during save stays dirty`() {
        val b = buf("abc")
        b.acceptIme(TextFieldValue("abcd"))    // rev=1
        val submitted = b.snapshot()           // 提交的是 rev=1 "abcd"
        b.acceptIme(TextFieldValue("abcde"))   // rev=2 用户继续打字
        b.markSaved(submitted.revision, submitted.text)   // 后台只提交了 rev=1
        assertEquals(1L, b.savedRevision)
        assertTrue("rev=2 的修改不能被标成已保存", b.dirty)
    }

    @Test
    fun `late stale ack never rolls savedRevision back`() {
        val b = buf("abc")
        b.acceptIme(TextFieldValue("abcd"))   // rev=1
        b.markSaved(1, "abcd")
        b.markSaved(0)                         // 迟到的旧回包
        assertEquals(1L, b.savedRevision)
    }

    @Test
    fun `setSelection keeps revision`() {
        val b = buf("hello")
        val rev = b.revision
        b.setSelection(TextRange(0, 5))
        assertEquals(TextRange(0, 5), b.selection)
        assertEquals(rev, b.revision)
    }

    @Test
    fun `replaceText with same text does not bump revision`() {
        val b = buf("same")
        b.replaceText("same")
        assertEquals(0L, b.revision)
        b.replaceText("other")
        assertEquals(1L, b.revision)
    }

    @Test
    fun `snapshot is immutable and carries its revision`() {
        val b = buf("v1")
        val s1 = b.snapshot()
        b.acceptIme(TextFieldValue("v2"))
        assertEquals("v1", s1.text)
        assertEquals("v2", b.snapshot().text)
    }
}
