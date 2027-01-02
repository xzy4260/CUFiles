package com.cufiles.ui.editor

import android.os.Build
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.editor.*
import com.cufiles.data.FileEntry
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.ui.browser.FileEntryIcon
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.glass.CuGlassTopBarMenu
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val LineEndingStyle.shortName get() = when (this) {
    LineEndingStyle.Crlf -> "CRLF"
    LineEndingStyle.Cr -> "CR"
    LineEndingStyle.Mixed -> "混合"
    else -> "LF"
}

@Composable
internal fun EditorScreen(
    entry: FileEntry, page: EditorPageState?, state: EditorUiState, canSave: Boolean,
    onBack: () -> Unit, onSave: () -> Unit, onInfo: () -> Unit, onCloseSearch: () -> Unit,
    body: @Composable (EditorIme) -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val ime = rememberEditorIme()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val format = remember(entry.name) { previewFormat(entry.extension) }
    val previewing = page?.previewing == true && format != null
    val searching = page?.find?.expanded == true
    val header = com.cufiles.ui.glass.rememberScrollHeader(!previewing && page?.textScrolled == true, pinned = true)
    val useBlur = Build.VERSION.SDK_INT >= 31 && !com.cufiles.data.AppSettings.lightRendering
    var toolbarHeight by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().background(colors.background).windowInsetsPadding(WindowInsets.systemBars)) {
        Column(Modifier.fillMaxSize()) {
            // The toolbar and summary share one sample of the editor, excluding both controls.
            header.Bar {
                Column {
                    AnimatedContent(searching, modifier = Modifier.fillMaxWidth().onSizeChanged { toolbarHeight = it.height },
                        label = "editorToolbar", transitionSpec = {
                            val direction = if (targetState) 1 else -1
                            ((fadeIn(Motion.standard(Motion.ContentFade)) + slideInVertically(Motion.standard()) { direction * it / 7 }) togetherWith
                                (fadeOut(Motion.standard(Motion.ItemExit)) + slideOutVertically(Motion.standard()) { -direction * it / 7 }))
                                .using(SizeTransform { _, _ -> Motion.standard(Motion.StateChange) })
                        }) { inSearch ->
                        val blur by transition.animateFloat(transitionSpec = { Motion.standard(Motion.StateChange) }, label = "toolbarBlur") {
                            if (it == EnterExitState.Visible) 0f else 1f
                        }
                        Column(Modifier.fillMaxWidth().graphicsLayer {
                            if (useBlur) {
                                val px = blur * 4.dp.toPx()
                                renderEffect = if (px < .15f) null else BlurEffect(px, px, TileMode.Clamp)
                            }
                        }) {
                            if (inSearch && page != null) FindReplacePanel(page, onCloseSearch)
                            else {
                                DocumentToolbar(page, state.phase == EditorPhase.EDITABLE, state.save is SaveState.Saving,
                                    canSave, onBack, onSave, format, state.phase != EditorPhase.NEEDS_CHARSET) {
                                    keyboard?.hide()
                                    focus.clearFocus(force = true)
                                    page?.previewing = !previewing
                                }
                            }
                        }
                    }
                    if (!searching) {
                        if (page != null && state.format != null) DocumentSummary(entry, page.buffer, state.format, onInfo)
                        else Spacer(Modifier.height(34.dp))
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth().then(header.content())
                .then(if (previewing) Modifier.clearAndSetSemantics {} else Modifier)) {
                EditorWorkspace(page, state, ime, searching, onInfo, body)
            }
        }
        // WebView stays outside every recorded layer and reveals from the top of the summary.
        if (format != null && page != null) {
            Box(Modifier.fillMaxSize().padding(top = with(LocalDensity.current) { toolbarHeight.toDp() })) {
                androidx.compose.animation.AnimatedVisibility(visible = previewing,
                    enter = expandVertically(Motion.standard(Motion.PageEnter), expandFrom = Alignment.Top),
                    exit = shrinkVertically(Motion.standard(Motion.ContentFade), shrinkTowards = Alignment.Top),
                    label = "editorPreviewReveal") {
                    EditorPreview(entry, format, page.buffer.text, state.phase == EditorPhase.PARTIAL_PREVIEW, page.previewFind)
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.EditorWorkspace(page: EditorPageState?, state: EditorUiState, ime: EditorIme,
    searching: Boolean, onInfo: () -> Unit, body: @Composable (EditorIme) -> Unit) {
    val colors = MiuixTheme.colorScheme
    DocumentNotice(state, onInfo) { page?.conflictPrompt = true }
    Box(Modifier.weight(1f).fillMaxWidth().padding(Dimens.paneCardInset)
        .layout { measurable, constraints ->
            // 中间帧只调整卡片的可见范围。输入框、行号和选区继续使用同一份测量结果。
            val full = constraints.maxHeight
            val childHeight = (full - ime.reserved).coerceAtLeast(0)
            val child = measurable.measure(constraints.copy(minHeight = childHeight, maxHeight = childHeight))
            layout(child.width, full) { child.place(0, 0) }
        }
        .graphicsLayer {
            clip = true
            shape = EditorClip(ime.covered)
        }.background(colors.surfaceContainer), contentAlignment = Alignment.Center) {
        when {
            page != null -> body(ime)
            state.phase == EditorPhase.FAILED -> Text(state.error ?: "打开失败", color = colors.error, modifier = Modifier.padding(20.dp))
            else -> {
                val show by produceState(false) {
                    kotlinx.coroutines.delay(Motion.LoadingBarDelay)
                    value = true
                }
                if (show) CircularProgressIndicator(size = 24.dp)
            }
        }
    }
    // 打开时预留固定高度，避免符号栏从零展开导致正文在进场期间反复测量。
    AnimatedVisibility(!searching && state.phase in KeyBarPhases,
        modifier = Modifier.graphicsLayer { translationY = -ime.bottom.toFloat() },
        enter = expandVertically(Motion.standard()) + fadeIn(Motion.standard()),
        exit = shrinkVertically(Motion.standard(Motion.StateChange)) + fadeOut(Motion.standard(Motion.ItemExit))) {
        ProgrammingKeys(page)
    }
}

@Composable
private fun DocumentToolbar(page: EditorPageState?, editable: Boolean, saving: Boolean, canSave: Boolean,
                            back: () -> Unit, save: () -> Unit, format: PreviewFormat?, ready: Boolean, togglePreview: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val narrow = format != null && with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() < 394.dp }
    AnimatedContent(targetState = page?.previewing == true && page.previewFind.open,
        transitionSpec = {
            val sign = if (targetState) 1 else -1
            (fadeIn(Motion.standard(Motion.ContentFade)) + slideInVertically(Motion.panelToggle()) { -sign * it / 2 }) togetherWith
                (fadeOut(Motion.standard(Motion.ItemExit)) + slideOutVertically(Motion.standard()) { sign * it / 2 })
        }, label = "previewSearchToolbar") { showFind ->
        if (showFind && page != null) {
            PreviewFindBar(page.previewFind)
            return@AnimatedContent
        }
        Row(Modifier.fillMaxWidth().height(Dimens.topBarHeight).padding(horizontal = Dimens.paneCardInset),
            verticalAlignment = Alignment.CenterVertically) {
            EditorAction(CuSymbols.back, "返回", compact = narrow, onClick = back)
            Text("文本编辑器", style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold,
                color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 4.dp))
            if (format != null) {
                val active = page?.previewing == true
                EditorAction(CuSymbols.eye, if (active) "退出预览" else "预览", page != null && ready,
                    compact = narrow, accented = active, active = active, onClick = togglePreview)
            }
            EditorAction(CuSymbols.undo, "上一步", editable && page?.canUndo == true, compact = narrow) { page?.undo() }
            EditorAction(CuSymbols.redo, "下一步", editable && page?.canRedo == true, compact = narrow) { page?.redo() }
            if (saving) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(size = 19.dp) }
            else EditorAction(CuSymbols.save, "保存", canSave, compact = narrow, accented = true, onClick = save)
            // AnimatedContent keeps the outgoing toolbar alive. Remove its popup and
            // anchor together as soon as search takes the slot, keeping row width stable.
            if (page?.find?.expanded == true) {
                Spacer(Modifier.size(44.dp))
            } else if (page?.previewing == true) {
                EditorMore(listOf(DropdownItem(text = "搜索", onClick = { page.previewFind.open = true },
                    icon = { CuIcon(CuSymbols.search, null, modifier = it, size = 20.dp) })),
                    compact = narrow, description = "更多操作", preview = true)
            } else if (page != null) {
                EditorMore(buildList {
                    add(DropdownItem(text = "搜索", onClick = { page.search(false) }))
                    add(DropdownItem(text = "自动换行", selected = page.wrap, onClick = page::toggleWrap))
                    if (editable) add(DropdownItem(text = "查找和替换", onClick = { page.search(true) }))
                    add(DropdownItem(text = "跳转到行", onClick = { page.previewing = false; page.gotoPrompt = true }))
                }, compact = narrow, description = "更多操作")
            }
        }
    }
}

@Composable
internal fun EditorAction(symbol: VariableSymbol, description: String, enabled: Boolean = true,
                          rotation: Float = 0f, compact: Boolean = false, accented: Boolean = false,
                          active: Boolean? = null, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val alphaValue by animateFloatAsState(if (enabled) 1f else .4f, Motion.standard(Motion.ItemExit), label = "actionAvailability")
    val side = if (compact) 36.dp else 44.dp
    val tint by animateColorAsState(if (accented && enabled) colors.primary else colors.onSurface,
        Motion.standard(Motion.StateChange), label = "actionColor")
    val selection = if (active == null) Modifier else Modifier.semantics { selected = active }
    IconButton(onClick = onClick, modifier = Modifier.size(side).then(selection), minWidth = side, minHeight = side, enabled = enabled) {
        if (active == true) Box(Modifier.size(side - 6.dp).background(colors.primaryContainer, RoundedCornerShape(12.dp)))
        CuIcon(symbol, description, modifier = Modifier.graphicsLayer { alpha = alphaValue }, rotation = rotation,
            tint = tint, size = if (compact) 17.dp else Dimens.bottomBarIconSize)
    }
}

@Composable
internal fun EditorMore(items: List<DropdownItem>, compact: Boolean = false, description: String = if (compact) "搜索选项" else "更多操作",
                        preview: Boolean = false) {
    CuGlassTopBarMenu(entries = listOf(DropdownEntry(items = items)), morphWithoutBlur = preview,
        modifier = Modifier.size(if (compact) 36.dp else 44.dp)) {
        CuIcon(CuSymbols.more, description, size = if (compact) 19.dp else Dimens.topBarIconSize)
    }
}

@Composable
private fun DocumentSummary(entry: FileEntry, buffer: EditorBuffer, format: EditorFormat, onClick: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val cursor = buffer.selection.end
    val text = buffer.text
    val position = remember(text, cursor) {
        val starts = buffer.lineStarts()
        val line = lineIndex(starts, cursor)
        (line + 1) to (text.codePointCount(starts[line], cursor) + 1)
    }
    val secondary = colors.onSurface.copy(alpha = .61f)
    val caption = MiuixTheme.textStyles.footnote2.copy(fontSize = 12.sp)
    Row(Modifier.fillMaxWidth().padding(horizontal = Dimens.paneCardInset).clip(RoundedCornerShape(10.dp))
        .clickable(onClick = onClick).semantics { contentDescription = "文件信息" }
        .heightIn(min = 34.dp).padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        FileEntryIcon(entry, 16.dp)
        Text(if (buffer.dirty) "*${entry.name}" else entry.name, style = caption.copy(fontSize = 13.sp),
            color = if (buffer.dirty) colors.primary else colors.onSurface, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 6.dp, end = 8.dp).weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${position.first}:${position.second}", style = caption, color = secondary, maxLines = 1)
        Spacer(Modifier.padding(horizontal = 10.dp).size(1.dp, 11.dp).background(secondary.copy(alpha = .2f)))
        Text(format.ending.shortName, style = caption, color = secondary, maxLines = 1)
        Text(format.charset.name(), modifier = Modifier.padding(start = 10.dp, end = 5.dp).widthIn(max = 105.dp),
            style = caption, maxLines = 1, overflow = TextOverflow.Ellipsis, color = secondary)
        CuIcon(CuSymbols.forward, null, tint = secondary, size = 11.dp)
    }
}

@Composable
private fun DocumentNotice(state: EditorUiState, info: () -> Unit, conflict: () -> Unit) {
    val message = when {
        state.phase == EditorPhase.PARTIAL_PREVIEW -> "部分预览，当前只读"
        state.phase == EditorPhase.NEEDS_CHARSET -> "选择编码以读取文件"
        state.phase == EditorPhase.READ_ONLY -> "只读文件"
        state.save is SaveState.Conflict -> "原文件已更改，点此处理冲突"
        state.save is SaveState.Failed -> state.save.reason
        state.save is SaveState.ReadOnly -> state.save.reason
        else -> return
    }
    Text(message, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().clickable(onClick = if (state.save is SaveState.Conflict) conflict else info)
            .padding(horizontal = Dimens.screenHorizontalPadding, vertical = 5.dp))
}

private val KeyBarPhases = setOf(EditorPhase.IDLE, EditorPhase.LOADING, EditorPhase.EDITABLE)
private val keys = listOf("{", "}", "(", ")", "[", "]", ";", "=", "<", ">", "/", "\\", "\"", "'", "`", ":", ".", ",", "_", "-", "+", "*", "!", "?", "&", "|", "#", "$", "@", "%", "^", "~")

@Composable
private fun ProgrammingKeys(page: EditorPageState?) {
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(Dimens.bottomBarHeight).padding(start = Dimens.paneCardInset, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { page?.insert("\t") }, enabled = page != null, backgroundColor = colors.primaryContainer, cornerRadius = 11.dp,
            modifier = Modifier.size(45.dp, 37.dp), minWidth = 40.dp, minHeight = 36.dp) {
            Text("⇥", color = colors.onPrimaryContainer, fontSize = 21.sp, modifier = Modifier.semantics { contentDescription = "制表符" })
        }
        BoxWithConstraints(Modifier.weight(1f).padding(horizontal = Dimens.paneCardInset)) {
            val density = LocalDensity.current
            val count = (maxWidth / 42.dp).toInt().coerceIn(1, keys.size)
            val spacing = 5.dp
            val pixels = constraints.maxWidth - (count - 1) * with(density) { spacing.roundToPx() }
            val state = rememberLazyListState()
            val snap = rememberSnapFlingBehavior(state, snapPosition = androidx.compose.foundation.gestures.snapping.SnapPosition.Start)
            LazyRow(Modifier.fillMaxWidth(), state = state, flingBehavior = snap,
                horizontalArrangement = Arrangement.spacedBy(spacing), verticalAlignment = Alignment.CenterVertically) {
                itemsIndexed(keys, key = { _, value -> value }) { index, value ->
                    val width = with(density) { (pixels / count + if (index % count < pixels % count) 1 else 0).toDp() }
                    IconButton(onClick = { page?.insert(value) }, enabled = page != null, backgroundColor = colors.surfaceContainer, cornerRadius = 11.dp,
                        modifier = Modifier.size(width, 37.dp), minWidth = 36.dp, minHeight = 36.dp) {
                        Text(value, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = 17.sp, color = colors.onSurface)
                    }
                }
            }
        }
    }
}

@Composable
private fun DialogActions(positive: String, confirm: () -> Unit, cancel: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(modifier = Modifier.weight(1f), onClick = cancel) { Text("取消") }
        Button(modifier = Modifier.weight(1f), enabled = enabled, onClick = confirm, colors = ButtonDefaults.buttonColorsPrimary()) { Text(positive) }
    }
}

@Composable
internal fun EditorSaveDialog(show: Boolean, title: String, cancel: () -> Unit, save: () -> Unit) {
    com.cufiles.ui.glass.CuGlassDialog(show = show, title = "是否保存修改？", summary = title, centered = true,
        onDismissRequest = cancel, onDismissFinished = {}) { DialogActions("保存", save, cancel) }
}

@Composable
internal fun EditorLeaveDialog(allowSave: Boolean, title: String, cancel: () -> Unit, discard: () -> Unit, save: () -> Unit) {
    var visible by remember { mutableStateOf(true) }
    com.cufiles.ui.glass.CuGlassDialog(show = visible, title = "是否保存修改？", summary = title, centered = true,
        onDismissRequest = { visible = false }, onDismissFinished = { if (!visible) cancel() }) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = discard, modifier = Modifier.fillMaxWidth()) { Text("不保存并退出", color = MiuixTheme.colorScheme.error) }
            DialogActions("保存", save, { visible = false }, allowSave)
        }
    }
}

@Composable
internal fun EditorConflictDialog(show: Boolean, cancel: () -> Unit, reload: () -> Unit, overwrite: () -> Unit) {
    com.cufiles.ui.glass.CuGlassDialog(show = show, title = "原文件已更改", summary = "重新加载会丢弃当前修改，覆盖会替换磁盘上的版本。",
        centered = true, onDismissRequest = cancel, onDismissFinished = {}) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(modifier = Modifier.fillMaxWidth(), onClick = reload) { Text("重新加载") }
            DialogActions("覆盖", overwrite, cancel)
        }
    }
}

@Composable
internal fun EditorGotoLineDialog(show: Boolean, page: EditorPageState) {
    var number by remember(show) { mutableStateOf("") }
    val lines = if (show) page.buffer.lineStarts().size else 0
    val cancel = { page.gotoPrompt = false }
    val go = {
        number.toIntOrNull()?.takeIf { it in 1..lines }?.let {
            page.buffer.setSelection(TextRange(page.buffer.lineStarts()[it - 1]))
            cancel()
        }
        Unit
    }
    com.cufiles.ui.glass.CuGlassDialog(show = show, title = "跳转到行", summary = null, centered = true,
        onDismissRequest = cancel, onDismissFinished = {}) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            InputField(number, { number = it.filter(Char::isDigit) }, onSearch = { go() }, expanded = false, onExpandedChange = {},
                label = "1 – $lines", leadingIcon = { Spacer(Modifier.width(14.dp)) }, modifier = Modifier.fillMaxWidth().height(46.dp))
            DialogActions("跳转", go, cancel, (number.toIntOrNull() ?: 0) in 1..lines)
        }
    }
}
