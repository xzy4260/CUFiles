package com.cufiles.ui.editor

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.editor.*
import org.junit.Assert.*
import org.junit.Test

class EditorInteractionTest {
    @Test fun `markdown renders current unsaved text and leaves undo and selection intact`() {
        val buffer = EditorBuffer("notes", TextFieldValue("# Saved", TextRange(2, 7)))
        val page = EditorPageState(buffer)
        page.insert("Draft")
        page.previewing = true
        val html = MarkdownPreview.render(buffer.text)
        assertTrue(html.contains("<h1>Draft</h1>"))
        assertFalse(html.contains("Saved"))
        assertTrue(buffer.dirty)
        page.previewing = false
        page.undo()
        assertEquals("# Saved", buffer.text)
        assertEquals(TextRange(2, 7), buffer.selection)
        assertFalse(buffer.dirty)
    }

    @Test fun `markdown tables fenced code and tasks render while raw scripts stay inert`() {
        val html = MarkdownPreview.render("a | b\n---|---\n1 | 2\n\n- [x] done\n\n```html\n<i>ok</i>\n```\n\n<script>bad()</script>")
        assertTrue(html.contains("<table>"))
        assertTrue(html.contains("checkbox"))
        assertTrue(html.contains("&lt;i&gt;ok&lt;/i&gt;"))
        assertFalse(html.contains("<script>"))
        assertEquals(PreviewFormat.MARKDOWN, previewFormat("MD"))
        assertEquals(PreviewFormat.HTML, previewFormat("HtMl"))
        assertNull(previewFormat("txt"))
    }

    @Test fun `preview resources stay inside the document folder and never resolve the original document`() {
        val folder = java.nio.file.Files.createTempDirectory("preview").toFile()
        try {
            val root = folder.resolve("pages").apply { mkdir() }
            val css = root.resolve("layout.css").apply { writeText("body{}") }
            val other = folder.resolve("other.jpg").apply { writeBytes(byteArrayOf()) }
            root.resolve("original.html").writeText("on disk")
            assertEquals(css.canonicalFile, previewAsset(root, "layout.css"))
            assertNull(previewAsset(root, "../other.jpg"))
            assertNull(previewAsset(root, "original.html"))
            java.nio.file.Files.createSymbolicLink(root.resolve("outside.jpg").toPath(), other.toPath())
            assertNull(previewAsset(root, "outside.jpg"))
        } finally { folder.deleteRecursively() }
    }

    @Test fun `only explicit navigation reveals an offscreen line after the preview window moves`() {
        val viewport = 940
        val scroll = 23_200
        val oldCaret = 406f
        // Focus can ask for the old caret, the clamped start or the entire field.
        for (request in listOf(oldCaret - scroll, -1392f, -650f, 3100f)) {
            assertEquals(0f, EditorViewport.calculateScrollDistance(request, 58f, viewport.toFloat()), 0f)
        }
        assertEquals(0f, EditorViewport.calculateScrollDistance(-1392f, 5568f, viewport.toFloat()), 0f)
        assertEquals(374, revealTarget(scroll, oldCaret, oldCaret + 58, viewport, 32, 50000))
        assertEquals(scroll, revealTarget(scroll, scroll + 600f, scroll + 658f, viewport, 32, 50000))
    }
    @Test fun `final keyboard scroll takes over the visual lift without a position change`() {
        for (scroll in listOf(0, 775, 4_800)) {
            val bottom = scroll + 1418f
            val lift = imeLift(bottom, scroll, 1760, 840)
            assertEquals(498, lift)
            assertEquals(920f, bottom - scroll - lift, .001f)
            assertEquals(0, imeLift(bottom, scroll + lift, 920, 0))
            assertEquals(0, imeLift(scroll + 500f, scroll, 1760, 840))
            assertEquals(0, imeLift(null, scroll, 1760, 840))
        }
    }
    @Test fun `keyboard navigation bar is subtracted once and a floating keyboard has zero inset`() {
        assertEquals(0, editorImeBottom(0, 76))
        assertEquals(0, editorImeBottom(76, 76))
        assertEquals(704, editorImeBottom(780, 76))
        assertEquals(780, editorImeBottom(780, 0))
    }

    @Test fun `the keyboard animation uses a single fixed viewport between endpoints`() {
        for (px in 0 until 800 step 16) {
            assertEquals(0, measuredImeBottom(px, 0, 800))
            assertEquals(0, measuredImeBottom(px, 800, 0))
            assertEquals(0, measuredImeBottom(px, 330, 0))
        }
        assertEquals(800, measuredImeBottom(800, 0, 800))
        assertEquals(630, measuredImeBottom(630, 630, 630))
        assertEquals(400, measuredImeBottom(550, 400, 700))
        assertEquals(400, measuredImeBottom(550, 700, 400))
    }

    @Test fun `replacing after a text change cannot apply stale ranges to the new text`() {
        val b = EditorBuffer("stale", TextFieldValue("aa aa"))
        val page = EditorPageState(b)
        page.find.apply { expanded = true; editQuery("aa"); update(b.text, b.selection); replacement = "x" }
        b.replaceText("bb")
        page.replace(true)
        assertEquals("bb", b.text)
        assertFalse(page.canUndo)
    }

    @Test fun `replace all adjusts the cursor by earlier length changes`() {
        val b = EditorBuffer("replace", TextFieldValue("a a a", TextRange(2)))
        val page = EditorPageState(b)
        page.find.apply { expanded = true; editQuery("a"); update(b.text, b.selection); replacement = "xyz" }
        page.replace(true)
        assertEquals("xyz xyz xyz", b.text)
        assertEquals(TextRange(7), b.selection)
        page.undo()
        assertEquals("a a a", b.text)
    }

    @Test fun `zero width searches preserve supplementary characters and word boundaries`() {
        val matches = EditorMatches.scan("😀", "(?=.)", SearchFlags(regex = true))
        assertEquals(1, matches.count)
        assertEquals(1, EditorMatches.scan("𠀀word word word\u0301", "word", SearchFlags(whole = true)).count)
    }
    @Test fun `keyboard follows bottom caret only when covered and never exceeds content bounds`() {
        var offset = 0
        for (height in 1200 downTo 500 step 20) {
            val next = revealTarget(offset, 880f, 940f, height, 30, 1500 - height)
            assertTrue(next - offset in 0..20)
            assertTrue(next + height >= 1000)
            offset = next
        }
        assertEquals(500, offset)
        assertEquals(500, revealTarget(offset, 880f, 940f, 1200, 30, 900))
        assertEquals(0, revealTarget(offset, 0f, 60f, 500, 30, 900))
        assertEquals(900, revealTarget(0, 1400f, 1460f, 500, 30, 900))
    }

    @Test fun `file line index follows undo and replaces but survives cursor moves`() {
        val buffer = EditorBuffer("index", TextFieldValue("a\n😀\n"))
        val original = buffer.value
        val index = buffer.lineStarts()
        assertArrayEquals(intArrayOf(0, 2, 5), index)
        buffer.setSelection(TextRange(4))
        assertSame(index, buffer.lineStarts())
        buffer.acceptIme(TextFieldValue("a\n\n😀\n"))
        assertArrayEquals(intArrayOf(0, 2, 3, 6), buffer.lineStarts())
        buffer.replaceText("abc")
        assertArrayEquals(intArrayOf(0), buffer.lineStarts())
        buffer.applyHistory(original)
        assertArrayEquals(index, buffer.lineStarts())
    }

    @Test fun `line index preserves blank paragraphs without counting visual wraps`() {
        assertArrayEquals(intArrayOf(0), logicalLineOffsets(""))
        assertArrayEquals(intArrayOf(0, 101, 102, 105), logicalLineOffsets("a".repeat(100) + "\n\n😀\n"))
    }

    @Test fun `caret counts a surrogate pair once and restarts after a line break`() {
        assertEquals(1 to 2, EditorTextMath.lineColumnOf("😀", 2))
        assertEquals(2 to 1, EditorTextMath.lineColumnOf("😀\r\n", 4))
        assertEquals(2 to 2, EditorTextMath.lineColumnOf("😀\r\n文", 5))
    }

    @Test fun `case word and regex can be combined`() {
        val text = "foo1 foo10 Foo1 _foo1 foo2"
        assertEquals(2, EditorMatches.scan(text, "foo[12]", SearchFlags(true, true, true)).count)
        assertEquals(3, EditorMatches.scan(text, "foo[12]", SearchFlags(true, true, false)).count)
        assertEquals(4, EditorMatches.scan(text, "foo1", SearchFlags()).count)
        assertEquals(0, EditorMatches.scan(text, "foo[12]", SearchFlags()).count)
    }

    @Test fun `navigation cycles both ways including zero width matches`() {
        val buffer = EditorBuffer("test", TextFieldValue("ab ab ab"))
        val state = EditorFindPanelState("(?=ab)")
        state.expanded = true
        state.configure(SearchFlags(regex = true))
        state.update(buffer.text, buffer.selection)
        state.navigate(buffer, -1)
        assertEquals(TextRange(6), buffer.selection)
        state.navigate(buffer, 1)
        assertEquals(TextRange(0), buffer.selection)
        state.navigate(buffer, 1)
        assertEquals(TextRange(3), buffer.selection)
    }

    @Test fun `undo redo and branching after symbol insertion preserve selection`() {
        val buffer = EditorBuffer("test", TextFieldValue("hello", TextRange(1, 4)))
        val page = EditorPageState(buffer)
        page.insert("{")
        assertEquals("h{o", buffer.text)
        page.undo()
        assertEquals(TextRange(1, 4), buffer.selection)
        assertFalse(buffer.dirty)
        page.redo()
        assertEquals("h{o", buffer.text)
        page.undo(); page.insert("\t")
        assertFalse(page.canRedo)
        assertEquals("h\to", buffer.text)
    }

    @Test fun `statistics count code points and chosen serialized bytes`() {
        val format = EditorFormat(Charsets.UTF_16LE, LineEndingStyle.Crlf, true)
        assertEquals(EditorStatistics(2, 0, 0, 0, 1), editorStatistics("", format, ""))
        val sample = "a_b 中文😀\nx"
        assertEquals(EditorStatistics(24, 9, 2, 2, 2), editorStatistics(sample, format, ""))
        assertNull(editorStatistics(sample, format.copy(charset = Charsets.US_ASCII, withBom = false), "").bytes)
    }

    @Test fun `mixed original line endings survive roundtrip and explicit override`() {
        val mixed = "one\r\ntwo\rthree\n"
        val format = EditorFormat(Charsets.UTF_8, LineEndingStyle.Mixed, false)
        val text = EditorFormat.logicalText(mixed)
        assertEquals(mixed, format.serialize(text, mixed))
        assertEquals("one\rtwo\rthree\r", format.copy(ending = LineEndingStyle.Cr).serialize(text, mixed))
        assertEquals(4, EditorTextMath.lineCount(mixed))
    }
}
