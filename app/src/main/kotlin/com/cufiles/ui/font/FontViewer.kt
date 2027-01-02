package com.cufiles.ui.font

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.data.FileEntry
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.*
import com.cufiles.ui.picker.SaveDirectoryPicker
import com.cufiles.ui.settings.CuSmallTitle
import com.cufiles.ui.settings.SettingsCard
import kotlinx.coroutines.*
import java.io.File
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.pagerGestureOverride

@Composable
internal fun FontViewer(entry: FileEntry, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var index by rememberSaveable(entry.id) { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var face by remember { mutableStateOf<FontFace?>(null) }
    var work by remember { mutableStateOf<File?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(entry, retry) {
        var dir: File? = null
        error = null
        try {
            work = withContext(Dispatchers.IO) {
                val folder = fontWorkspace(context).also { dir = it }
                snapshotFont(context, entry, folder)
            }
            awaitCancellation()
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = fontError(e) }
        finally { withContext(NonCancellable + Dispatchers.IO) { dir?.deleteRecursively() } }
    }
    LaunchedEffect(work, index) {
        val snapshot = work ?: return@LaunchedEffect
        error = null
        try {
            face = withContext(Dispatchers.IO) { readFont(snapshot, snapshot.parentFile!!, index) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = fontError(e) }
        catch (e: LinkageError) { error = fontError(e) }
    }
    val current = face
    var editing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var askDiscard by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf<Job?>(null) }
    val fields = remember(face, editing) {
        if (!editing) emptyMap() else nameFields.keys.associateWith { TextFieldState(face?.names?.get(it).orEmpty()) }
    }
    val edits by remember(fields) { derivedStateOf {
        fields.mapValues { it.value.text.toString() }.filter { (id, text) -> text != face?.names?.get(id).orEmpty() }
    } }
    val scope = rememberCoroutineScope()
    val toast = remember { CuToastHostState() }
    val focus = LocalFocusManager.current
    val ime = LocalSoftwareKeyboardController.current
    val keyboard = WindowInsets.isImeVisible
    val pages = rememberPagerState { 3 }
    val editScroll = rememberLazyListState()
    val previewScroll = rememberLazyListState()
    val characterScroll = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val infoScroll = rememberLazyListState()
    LaunchedEffect(editing) { if (editing) editScroll.scrollToItem(0) }
    val preview = rememberTextFieldState()
    var pixels by rememberSaveable(entry.id) { mutableFloatStateOf(36f) }
    var axes by remember(current) { mutableStateOf(current?.variation?.axes.orEmpty().map { it.initial }) }
    val name = remember(entry, current) {
        val base = entry.name.substringBeforeLast('.').ifBlank { "字体" }
        val suffix = if ((current?.count ?: 0) > 1) "-${index + 1}" else ""
        "$base$suffix-编辑.${current?.sfnt?.format?.lowercase() ?: "ttf"}"
    }
    fun closeEditor() { focus.clearFocus(); editing = false; askDiscard = false }
    fun back() {
        when {
            writing != null -> writing?.cancel()
            keyboard -> { focus.clearFocus(); ime?.hide() }
            editing && edits.isNotEmpty() -> askDiscard = true
            editing -> closeEditor()
            else -> onBack()
        }
    }
    fun save(folder: File) {
        picking = false
        if (current == null || writing != null) return
        val changes = edits.toMap()
        writing = scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { saveFont(context, current, folder, name, changes) }
                closeEditor()
                scope.launch { toast.showToast("已保存 ${saved.name}", tone = CuToastTone.Success) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { scope.launch { toast.showToast(fontError(e), tone = CuToastTone.Error) } }
            finally { writing = null }
        }
    }
    BackHandler(enabled = !picking) { back() }
    if (picking) {
        SaveDirectoryPicker(name, onCancel = { picking = false }, onPicked = ::save)
        return
    }
    val colors = MiuixTheme.colorScheme
    val host = rememberCuGlassMenuBackdropHost()
    val scrolled = when {
        editing -> editScroll.canScrollBackward
        pages.currentPage == 0 -> previewScroll.canScrollBackward
        pages.currentPage == 1 -> false // The grid scrolls below its fixed search and filter controls.
        else -> infoScroll.canScrollBackward
    }
    val header = com.cufiles.ui.glass.rememberScrollHeader(scrolled && current != null)
    CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides host) {
        Scaffold(modifier = Modifier.fillMaxSize(), containerColor = colors.background,
            snackbarHost = { CuToastHost(toast) },
            popupHost = {
                CuGlassDialog(show = askDiscard, centered = true, title = "放弃字体信息修改？", summary = "尚未保存的修改将丢失。",
                    onDismissRequest = { askDiscard = false }, onDismissFinished = {}) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(modifier = Modifier.weight(1f), onClick = { askDiscard = false }) { Text("继续编辑") }
                        Button(modifier = Modifier.weight(1f), onClick = ::closeEditor) { Text("放弃修改", color = colors.error) }
                    }
                }
                MiuixPopupHost()
            },
            topBar = {
                header.Bar {
                    SmallTopAppBar(color = androidx.compose.ui.graphics.Color.Transparent,
                        title = if (editing) "编辑字体信息" else "字体查看器", navigationIcon = {
                        IconButton(onClick = ::back) { CuIcon(CuSymbols.back, "返回") }
                    }, actions = {
                        if (editing) IconButton(enabled = edits.isNotEmpty() && writing == null, onClick = {
                            focus.clearFocus(); ime?.hide()
                            try {
                                current?.sfnt?.names?.rewrite(edits)
                                picking = true
                            } catch (e: FontProblem) { scope.launch { toast.showToast(fontError(e)) } }
                        }) { CuIcon(CuSymbols.saveAs, "保存副本", tint = if (edits.isEmpty()) colors.onSurfaceVariantSummary else colors.primary) }
                        else if (current?.sfnt?.editable == true) IconButton(onClick = {
                            focus.clearFocus(); editing = true
                        }) { CuIcon(CuSymbols.pencil, "编辑字体信息") }
                    }, bottomContent = {
                        if (!editing && current != null && writing == null && error == null) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                                Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 12.dp)) {
                                    Box(Modifier.padding(vertical = 6.dp)) {
                                        CuInfoTabs(listOf("预览", "字符表", "字体信息"), pages, 42.dp)
                                    }
                                    if (current.count > 1) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        fun change(i: Int) { focus.clearFocus(); face = null; index = i }
                                        IconButton(enabled = index > 0, onClick = { change(index - 1) }) { CuIcon(CuSymbols.back, "上一个字款") }
                                        Text("${index + 1} / ${current.count}   ${current.family}", style = MiuixTheme.textStyles.body2,
                                            modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                                        IconButton(enabled = index + 1 < current.count, onClick = { change(index + 1) }) { CuIcon(CuSymbols.forward, "下一个字款") }
                                    }
                                }
                            }
                        }
                    })
                }
            }) { padding ->
            Box(Modifier.fillMaxSize().cuGlassMenuBackdrop(host)
                .padding(bottom = padding.calculateBottomPadding())
                .then(header.content()).consumeWindowInsets(padding).imePadding(),
                contentAlignment = Alignment.TopCenter) {
                val area = Modifier.widthIn(max = 760.dp).fillMaxSize()
                when {
                    error != null -> Column(Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        CuIcon(CuSymbols.statusError, null, size = 44.dp, tint = colors.error)
                        Text(entry.name, style = MiuixTheme.textStyles.title3, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(error.orEmpty(), textAlign = TextAlign.Center, color = colors.onSurfaceVariantSummary)
                        Button(onClick = {
                            if (index != 0) index = 0 else { work = null; retry++ }
                        }) { Text(if (index == 0) "重试" else "返回首个字款") }
                    }
                    current == null || writing != null -> Column(Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(size = 30.dp)
                        Text(if (writing != null) "正在保存副本…" else "正在读取字体…")
                        if (writing != null) TextButton(text = "取消", onClick = { writing?.cancel() })
                    }
                    editing -> LazyColumn(area.overScrollVertical(), state = editScroll, overscrollEffect = null,
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = padding.calculateTopPadding() + 8.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { Text("修改会应用到相应字段的各语言记录。保存为独立的 ${current.sfnt?.format} 副本，原文件保持不变。",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = colors.onSurfaceVariantSummary,
                            style = MiuixTheme.textStyles.footnote1) }
                        items(nameFields.keys.toList(), key = { it }) { id ->
                            TextField(state = fields.getValue(id), inputTransformation = InputTransformation.maxLengthReject(8192),
                                label = nameFields.getValue(id), colors = TextFieldDefaults.textFieldColors(
                                    backgroundColor = colors.surfaceContainer, labelColor = colors.onSurfaceVariantSummary),
                                lineLimits = if (id in listOf(0, 10, 13)) TextFieldLineLimits.MultiLine(maxHeightInLines = 6) else TextFieldLineLimits.SingleLine,
                                modifier = Modifier.fillMaxWidth(), insideMargin = DpSize(16.dp, 12.dp))
                        }
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                    else -> {
                        val top = padding.calculateTopPadding()
                        val type = rememberFontType(current, axes)
                        val fling = PagerDefaults.flingBehavior(state = pages, snapAnimationSpec = PagerNavigationSpringSpec)
                        LaunchedEffect(pages.currentPage) { focus.clearFocus() }
                        HorizontalPager(state = pages, flingBehavior = fling, userScrollEnabled = false,
                            pageNestedScrollConnection = PagerGestureNestedScrollConnection,
                            modifier = area.pagerGestureOverride(pages, fling),
                            verticalAlignment = Alignment.Top) { page ->
                            when (page) {
                                0 -> PreviewPage(current, type, preview, pixels, { pixels = it }, axes, { axes = it }, previewScroll, top)
                                1 -> Box(Modifier.fillMaxSize().padding(top = top)) { CharacterPage(current, type, characterScroll) }
                                2 -> InformationPage(entry.name, current, infoScroll, top) { editing = true }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InformationPage(filename: String, face: FontFace, scroll: androidx.compose.foundation.lazy.LazyListState,
                            top: androidx.compose.ui.unit.Dp, edit: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize().overScrollVertical(), state = scroll, overscrollEffect = null,
        contentPadding = PaddingValues(top = top + 8.dp, bottom = 8.dp)) {
        item {
            SettingsCard {
                if (face.sfnt?.editable == true) ArrowPreference(title = "编辑字体信息", summary = "将当前字款另存为 ${face.sfnt.format} 副本",
                    startAction = { CuIcon(CuSymbols.pencil, null, tint = colors.primary) }, onClick = edit)
                else BasicComponent(title = "只读字体信息", summary = "此字款没有可编辑的 OpenType 名称表")
            }
        }
        item {
            SettingsCard {
                InfoLine("文件名", filename)
                for ((title, value) in face.details) InfoLine(title, value)
            }
        }
        if (face.variation.axes.isNotEmpty()) item {
            CuSmallTitle("可变轴范围")
            SettingsCard {
                for (axis in face.variation.axes) InfoLine(axis.tag, "${numeric(axis.min)} – ${numeric(axis.max)}  ·  默认 ${numeric(axis.initial)}")
            }
        }
        if (face.names.isNotEmpty()) {
            item { CuSmallTitle("名称与许可") }
            items(nameFields.keys.filter { it in face.names }, key = { it }) { id ->
                SettingsCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(nameFields.getValue(id), style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
                        SelectionContainer { Text(face.names.getValue(id), style = MiuixTheme.textStyles.body2) }
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoLine(title: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(title, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        SelectionContainer(Modifier.weight(1f)) { Text(value, style = MiuixTheme.textStyles.body2, textAlign = TextAlign.End,
            fontWeight = FontWeight.Medium, modifier = Modifier.fillMaxWidth()) }
    }
}
