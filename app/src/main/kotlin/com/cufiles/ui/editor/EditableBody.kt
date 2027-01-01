package com.cufiles.ui.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.core.editor.EditorBuffer
import com.cufiles.theme.cuSyntaxColors
import com.cufiles.ui.Motion
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 行号只绘制可见范围。软换行共享同一逻辑行号，文字与行号共用基线。 */
@Composable
private fun LineNumbers(layout: State<TextLayoutResult?>, firstOffsets: IntArray, positioned: State<DocumentWindow>,
                        scroll: ScrollState, buffer: EditorBuffer, modifier: Modifier) {
    val palette = MiuixTheme.colorScheme
    val marker = palette.primary.toArgb()
    val muted = palette.onSurface.copy(alpha = .42f).toArgb()
    val hairline = palette.onSurface.copy(alpha = .08f)
    val density = LocalDensity.current
    val paint = remember(density) {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = with(density) { 12.sp.toPx() }
            textAlign = android.graphics.Paint.Align.RIGHT
        }
    }
    Canvas(modifier) {
        val result = layout.value ?: return@Canvas
        val window = positioned.value
        val text = buffer.text
        if (!window.matches(result, text)) return@Canvas
        val inset = 12.dp.toPx()
        val top = scroll.value - inset - window.top
        val from = result.getLineForVerticalPosition(top.coerceAtLeast(0f))
        val to = result.getLineForVerticalPosition((top + size.height).coerceAtLeast(0f))
        val x = size.width - 9.dp.toPx()
        drawLine(hairline, Offset(size.width - 1, 0f), Offset(size.width - 1, size.height), 1.dp.toPx())
        for (line in from..to) {
            val offset = window.start + result.getLineStart(line)
            val index = firstOffsets.binarySearch(offset)
            if (index < 0) continue
            val end = firstOffsets.getOrNull(index + 1) ?: Int.MAX_VALUE
            val selected = buffer.selection.end in offset until end
            paint.color = if (selected) marker else muted
            paint.isFakeBoldText = selected
            drawContext.canvas.nativeCanvas.drawText((index + 1).toString(), x, result.getLineBaseline(line) - top, paint)
        }
    }
}

internal fun logicalLineOffsets(text: String) = com.cufiles.core.editor.documentLineStarts(text)

// BasicTextField requests the old selection on focus and on every replacement of
// transformed text. A window swap during a fling is not a change of selection.
// Only the editor knows the global line position and the actual IME occlusion.
internal object EditorViewport : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/** 以视口为坐标系。视口缩小时只补偿键盘实际遮住的距离，展开时保留手动滚动位置。 */
internal fun revealTarget(scroll: Int, start: Float, end: Float, viewport: Int, inset: Int, max: Int): Int {
    if (viewport <= 0) return scroll
    return when {
        start < scroll -> start.toInt() - inset
        end + 2 * inset > scroll + viewport -> end.toInt() + 2 * inset - viewport
        else -> scroll
    }.coerceIn(0, max)
}

@Composable
internal fun EditableBody(
    buffer: EditorBuffer, readOnly: Boolean, wrap: Boolean, language: SyntaxLanguage,
    requester: FocusRequester, find: EditorFindPanelState, modifier: Modifier = Modifier,
    interaction: MutableInteractionSource, ime: EditorIme,
    onBeforeTextChange: (TextFieldValue) -> Unit,
    onScrolled: (Boolean) -> Unit,
) {
    val text = buffer.text
    val colors = MiuixTheme.colorScheme
    val palette = cuSyntaxColors()
    val layout = remember { mutableStateOf<TextLayoutResult?>(null) }
    val vertical = rememberScrollState()
    LaunchedEffect(vertical, buffer) {
        androidx.compose.runtime.snapshotFlow { vertical.canScrollBackward }.collect(onScrolled)
    }
    val horizontal = rememberScrollState()
    val active = find.current
    val caret = buffer.selection.end
    val selectionColors = LocalTextSelectionColors.current
    val noDrop = remember(selectionColors) { TextSelectionColors(Color.Transparent, selectionColors.backgroundColor) }
    val offsets = buffer.lineStarts()
    val syntax by produceState<AnnotatedString?>(null, text, language, palette) {
        if (language == SyntaxLanguage.Plain || text.length > 160_000) { value = null; return@produceState }
        if (text.length > 8_192) delay(110)
        value = withContext(Dispatchers.Default) { highlightSyntax(text, language, palette) }
    }
    val digits = EditorTextMath.gutterDigits(offsets.size)
    val density = LocalDensity.current
    val numberWidth = with(density) { (7.5f * digits).sp.toDp() } + 17.dp
    val container = LocalWindowInfo.current.containerSize
    val inset = with(density) { 12.dp.roundToPx() }
    // 预读区按实际窗口上限计算。键盘每帧只改变滚动视口，不会触发子组合或重新切段。
    val window = rememberDocumentWindow(text, offsets, vertical, caret,
        container.width - with(density) { numberWidth.roundToPx() }, container.height, wrap, layout)
    val positioned = rememberUpdatedState(window)
    val lastHeight = remember { intArrayOf(0) }
    val cursorBottom = remember(layout, caret, active, window, text, inset) {
        derivedStateOf {
            val result = layout.value
            val at = active?.min ?: caret
            if (result != null && at in window.start..window.end && window.matches(result, text)) {
                result.getCursorRect(at - window.start).bottom + window.top + 2 * inset
            } else null
        }
    }
    val lift by remember(ime, vertical, cursorBottom) {
        derivedStateOf(structuralEqualityPolicy()) {
            val covered = ime.covered
            if (covered > 0) imeLift(cursorBottom.value, vertical.value, vertical.viewportSize, covered) else 0
        }
    }
    Row(Modifier.fillMaxSize().drawWithContent {
        // 只变换已录制的绘制层，保持输入法上报的布局坐标稳定。
        translate(top = -lift.toFloat()) { this@drawWithContent.drawContent() }
    }.graphicsLayer()) {
        LineNumbers(layout, offsets, positioned, vertical, buffer, Modifier.width(numberWidth).fillMaxHeight())
        val annotated = buffer.value.annotatedString
        val transform = remember(syntax, window.start, window.end, annotated) {
            // 选区、焦点和组合区更新不改变语法标记。复用已裁好的片段，避免每帧遍历全文样式。
            val source = syntax?.takeIf { it.text == annotated.text } ?: annotated
            val visible = if (window.start == 0 && window.end == source.length) {
                TransformedText(source, OffsetMapping.Identity)
            } else TransformedText(source.subSequence(window.start, window.end), WindowMapping(window.start, window.end))
            VisualTransformation { input ->
                if (input == annotated) visible else TransformedText(input, OffsetMapping.Identity)
            }
        }
        LaunchedEffect(caret, active, container.width, wrap, text, inset) {
            val visible = positioned.value
            val at = active?.min ?: caret
            if (at !in visible.start..visible.end) return@LaunchedEffect
            // 等待排版时用户可能已经滚过了这段。废弃旧请求，不能等滚回来后再执行。
            val (current, measured) = snapshotFlow { positioned.value to layout.value }.first { (now, result) ->
                now.start != visible.start || now.end != visible.end || result != null && now.matches(result, text)
            }
            if (current.start != visible.start || current.end != visible.end) return@LaunchedEffect
            val rect = (measured ?: return@LaunchedEffect).getCursorRect(at - current.start)
            suspend fun reveal(scroll: ScrollState, start: Float, end: Float) {
                val extent = scroll.viewportSize
                val target = revealTarget(scroll.value, start, end, extent, inset, scroll.maxValue)
                if (target == scroll.value) return
                if (abs(target - scroll.value) > extent * 2) scroll.scrollTo(target)
                else scroll.animateScrollTo(target, Motion.standard(if (active == null) Motion.ItemExit else Motion.StateChange))
            }
            if (!wrap) launch { reveal(horizontal, rect.left, rect.right) }
            reveal(vertical, rect.top + current.top, rect.bottom + current.top)
        }
        Layout(modifier = Modifier.weight(1f).fillMaxHeight(), content = {
            // 只在单光标状态隐藏水滴，选区的两个拖动手柄仍由系统绘制。
            CompositionLocalProvider(
                LocalBringIntoViewSpec provides EditorViewport,
                LocalTextSelectionColors provides if (buffer.selection.collapsed) noDrop else selectionColors,
            ) {
            BasicTextField(
                value = buffer.value,
                onValueChange = { next ->
                    val previous = buffer.value
                    if (next.text != previous.text) onBeforeTextChange(previous)
                    buffer.acceptIme(next)
                },
                readOnly = readOnly, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                textStyle = TextStyle(color = colors.onSurface, fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp, lineHeight = 22.sp, letterSpacing = 0.sp),
                cursorBrush = remember { SolidColor(Color.Unspecified) }, visualTransformation = transform,
                interactionSource = interaction,
                onTextLayout = { layout.value = it },
                modifier = modifier.fillMaxSize().onSizeChanged { size ->
                    // 最终高度确定时，父级测量已经更新了滚动范围。在放置前接管刚才的图层位移，
                    // 避免异步 scrollTo 在下一帧才完成时光标闪回原位。
                    val previous = lastHeight[0]
                    lastHeight[0] = size.height
                    if (previous > size.height && size.height > 0) {
                        val delta = imeLift(cursorBottom.value, vertical.value, previous, previous - size.height)
                        if (delta > 0) vertical.dispatchRawDelta(delta.toFloat())
                    }
                }.verticalScroll(vertical)
                    .layout { measurable, constraints ->
                        val windowed = window.top != 0 || window.bottom != 0
                        val child = measurable.measure(if (windowed) constraints.copy(minHeight = 0) else constraints)
                        val extent = (child.height + window.top + window.bottom).coerceAtLeast(constraints.minHeight)
                        layout(child.width, extent) { child.place(0, window.top) }
                    }
                    .then(if (wrap) Modifier else Modifier.horizontalScroll(horizontal))
                    .graphicsLayer()
                    .padding(horizontal = 10.dp, vertical = 12.dp)
                    .focusRequester(requester)
                    .semantics { contentDescription = "文本编辑区" }
                    .drawBehind {
                        val result = layout.value ?: return@drawBehind
                        if (!window.matches(result, text)) return@drawBehind
                        if (active != null && active.max >= window.start && active.min <= window.end) {
                            val from = (active.min - window.start).coerceIn(0, window.length)
                            val to = (active.max - window.start).coerceIn(0, window.length)
                            if (active.collapsed) {
                                val rect = result.getCursorRect(from)
                                drawRect(colors.primary, rect.topLeft, Size(2.dp.toPx(), rect.height))
                            } else drawPath(result.getPathForRange(from, to), colors.primary.copy(alpha = .28f))
                        } else if (!readOnly && buffer.selection.collapsed && caret in window.start..window.end) {
                            val line = result.getLineForOffset(caret - window.start)
                            val top = result.getLineTop(line)
                            val dx = 5.dp.toPx()
                            drawRoundRect(colors.primary.copy(alpha = .085f), Offset(-dx, top),
                                Size(size.width + 2 * dx, result.getLineBottom(line) - top), CornerRadius(6.dp.toPx()))
                        }
                    },
            )
            }
            if (!readOnly && buffer.selection.collapsed && !find.expanded && interaction.collectIsFocusedAsState().value) {
                EditorCaret(Modifier.fillMaxSize(), target = {
                    val result = layout.value
                    val current = buffer.value
                    val at = current.selection.end
                    if (result == null || at !in window.start..window.end || !window.matches(result, current.text)) null
                    else result.getCursorRect(at - window.start).translate(Offset(0f, window.top.toFloat()))
                }, translation = {
                    Offset(10.dp.roundToPx().toFloat() - (if (wrap) 0 else horizontal.value),
                        12.dp.roundToPx().toFloat() - vertical.value)
                })
            }
        }) { measurables, constraints ->
            val layers = measurables.map { it.measure(constraints) }
            layout(constraints.maxWidth, constraints.maxHeight) { layers.forEach { it.place(0, 0) } }
        }
    }
}
