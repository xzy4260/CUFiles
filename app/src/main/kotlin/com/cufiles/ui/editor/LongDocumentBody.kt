package com.cufiles.ui.editor

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.unit.sp

/** 文本缓冲始终完整。仅给排版器提供可视区及前后预读段落，选区和编辑仍使用全局偏移。 */
internal class WindowMapping(private val start: Int, private val end: Int) : OffsetMapping {
    override fun originalToTransformed(offset: Int) = offset.coerceIn(start, end) - start
    override fun transformedToOriginal(offset: Int) = start + offset.coerceIn(0, end - start)
}

internal data class DocumentWindow(val start: Int, val end: Int, val top: Int, val bottom: Int) {
    val length get() = end - start
    fun matches(layout: TextLayoutResult, text: String): Boolean {
        val visible = layout.layoutInput.text.text
        return visible.length == length && end <= text.length &&
            (visible === text || text.regionMatches(start, visible, 0, length))
    }
}

internal const val WindowLines = 24

internal fun lineIndex(offsets: IntArray, caret: Int): Int {
    val found = offsets.binarySearch(caret)
    return if (found >= 0) found else (-found - 2).coerceAtLeast(0)
}

/** 记录已经过排版的段落实际像素高度；未读区域按逻辑行估算，无需预先排版全文。 */
internal class ParagraphHeights(val lines: Int, val linePx: Int) {
    val blocks = (lines + WindowLines - 1) / WindowLines
    private val extra = IntArray(blocks + 1)
    var revision by mutableIntStateOf(0)
        private set

    fun top(block: Int): Int {
        var i = block.coerceIn(0, blocks)
        var y = minOf(i * WindowLines, lines) * linePx
        while (i > 0) { y += extra[i]; i -= i and -i }
        return y
    }

    fun measure(block: Int, px: Int) {
        if (block !in 0 until blocks || px < 1) return
        val change = px - (top(block + 1) - top(block))
        if (change == 0) return
        var i = block + 1
        while (i <= blocks) { extra[i] += change; i += i and -i }
        revision++
    }

    fun at(y: Int): Int {
        var lo = 0
        var hi = blocks
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (top(mid) <= y) lo = mid else hi = mid
        }
        return lo
    }
}

@Composable
internal fun rememberDocumentWindow(text: String, offsets: IntArray, vertical: ScrollState, caret: Int,
                                    width: Int, height: Int, wrap: Boolean, layout: State<TextLayoutResult?>): DocumentWindow {
    if (offsets.size <= WindowLines * 3) return DocumentWindow(0, text.length, 0, 0)
    val lineHeight = with(LocalDensity.current) { 22.sp.roundToPx().coerceAtLeast(1) }
    val metrics = remember(width, lineHeight, wrap, offsets.size) { ParagraphHeights(offsets.size, lineHeight) }
    val viewBlock by remember(metrics, vertical) {
        derivedStateOf {
            metrics.revision
            metrics.at(vertical.value)
        }
    }
    val pageCount = (height / lineHeight / WindowLines + 3).coerceAtMost(metrics.blocks)
    val requested = remember(caret, text, metrics) { lineIndex(offsets, caret) / WindowLines }
    // 光标在屏幕外跳转（搜索、跳行、撤销）时先排版目标段。手动滚动不拉回光标。
    val visibleStart = (viewBlock - 1).coerceAtLeast(0)
    val far = requested !in visibleStart until (viewBlock + pageCount - 1)
    var seeking by remember(caret, metrics) { mutableStateOf(far) }
    val center = if (seeking) requested else viewBlock
    // 首屏没有上方预读区，少排版一整块。末页同理，无需向上补满。
    val first = (center - 1).coerceAtLeast(0)
    val last = (center + pageCount - 1).coerceAtMost(metrics.blocks)
    val start = offsets[first * WindowLines]
    val end = if (last == metrics.blocks) text.length else offsets[last * WindowLines] - 1
    if (seeking && !far) SideEffect { seeking = false }
    val window = remember(text, metrics, first, last, metrics.revision) {
        DocumentWindow(start, end, metrics.top(first), metrics.top(metrics.blocks) - metrics.top(last))
    }
    val result = layout.value
    LaunchedEffect(result, metrics, first, last) {
        if (result == null || !window.matches(result, text)) return@LaunchedEffect
        var previous = 0
        for (block in first until last) {
            val next = if (block == last - 1) result.size.height else {
                val index = offsets[(block + 1) * WindowLines] - start
                result.getLineTop(result.getLineForOffset(index)).toInt()
            }
            metrics.measure(block, next - previous)
            previous = next
        }
    }
    return window
}
