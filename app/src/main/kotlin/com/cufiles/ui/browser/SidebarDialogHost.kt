package com.cufiles.ui.browser

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.data.TreeStorage
import com.cufiles.ui.glass.CuGlassMenuBackdropHost
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.glass.GlassDialog
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The drawer is above the browser's popup host. Its local host samples the entire scene below it. */
@Composable
internal fun SidebarDialogHost(
    request: SidebarDialog, backdrop: CuGlassMenuBackdropHost?, ui: TreeActions, trees: TreeStorage,
    state: BrowserState, message: (String) -> Unit, onPreviewHtml: (String) -> Unit,
    onStart: (Intent) -> Unit, onCancelStart: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    val html = request is SidebarDialog.Html
    val input = remember(request) {
        when (request) {
            is SidebarDialog.Html -> TextFieldState(request.draft)
            is SidebarDialog.Rename -> TextFieldState(request.record.title)
            else -> null
        }
    }
    val title = when (request) {
        is SidebarDialog.Html -> "单文件 HTML 预览"
        is SidebarDialog.Actions -> request.record.title
        is SidebarDialog.Rename -> "重命名记录"
        is SidebarDialog.Delete -> if (request.records.size == 1) "删除「${request.records.first().title}」记录？" else "删除 ${request.records.size} 条记录？"
        is SidebarDialog.Start -> "启动提供方应用？"
    }
    val summary = when (request) {
        is SidebarDialog.Html -> null
        is SidebarDialog.Actions -> request.record.location.displayPath
        is SidebarDialog.Rename -> "仅修改侧栏名称，原文件夹和编号保持不变。"
        is SidebarDialog.Delete -> "仅删除记录并移除侧栏入口，不会删除原文件夹及其中的文件。"
        is SidebarDialog.Start -> "该文件夹的提供方尚未启动或暂时无法访问。启动后返回 CUFiles 可继续打开。"
    }
    var visible by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var afterExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    val enabled = visible && !saving
    val compact = input != null && with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 480.dp }
    val valid by remember(input) { derivedStateOf { input == null || input.text.isNotBlank() } }
    DisposableEffect(backdrop) {
        val token = Any()
        backdrop?.request(token)
        onDispose { backdrop?.release(token) }
    }
    fun close(next: (() -> Unit)? = null) {
        if (!visible) return
        keyboard?.hide()
        afterExit = next
        visible = false
    }
    fun cancel() {
        if (visible && !saving) close(if (request is SidebarDialog.Start) onCancelStart else null)
    }
    fun confirm() {
        if (!visible || saving || !valid) return
        when (request) {
            is SidebarDialog.Html -> {
                val source = requireNotNull(input).text.toString()
                close { onPreviewHtml(source) }
            }
            is SidebarDialog.Start -> close { onStart(request.intent) }
            is SidebarDialog.Actions -> close { ui.show(SidebarDialog.Rename(request.record)) }
            is SidebarDialog.Rename -> {
                val name = requireNotNull(input).text.toString()
                saving = true
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { trees.rename(request.record, name) }
                        state.treeRecordsChanged()
                        close()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { error = "重命名失败：${e.message ?: "无法保存记录"}" }
                    finally { saving = false }
                }
            }
            is SidebarDialog.Delete -> {
                saving = true
                scope.launch {
                    val removed = mutableSetOf<Long>()
                    try {
                        for (record in request.records) {
                            withContext(Dispatchers.IO) { trees.remove(record) }
                            removed += record.number
                        }
                        close { message("已删除记录，原文件夹已保留") }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "删除记录失败" }
                    finally { state.treeRecordsChanged(removed); saving = false }
                }
            }
        }
    }
    Scaffold(Modifier.fillMaxSize(), containerColor = Color.Transparent) {
        GlassDialog(show = visible, onDismissRequest = ::cancel, renderInRootScaffold = false,
            backdrop = backdrop?.backdrop, largeScreen = true, containerColor = colors.surfaceContainerHigh,
            title = title.takeUnless { compact }, titleColor = colors.onSurface,
            summary = summary.takeUnless { compact }, summaryColor = colors.onSurfaceVariantSummary,
            insideMargin = if (compact) DpSize(14.dp, 9.dp) else DpSize(22.dp, 20.dp), onDismissFinished = {
                if (!visible && ui.dialog === request) {
                    ui.clear()
                    afterExit?.invoke()
                }
            }) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 14.dp)) {
                if (input != null) {
                    val focus = remember { FocusRequester() }
                    var placed by remember { mutableStateOf(false) }
                    val prompt = if (html) "输入或粘贴 HTML 源码" else "记录名称"
                    LaunchedEffect(placed) {
                        if (placed && visible) { withFrameNanos { }; focus.requestFocus() }
                    }
                    if (error != null) LaunchedEffect(input) {
                        snapshotFlow { input.text }.drop(1).first()
                        error = null
                    }
                    GlassTextField(state = input, modifier = Modifier.fillMaxWidth().focusRequester(focus)
                        .onGloballyPositioned { placed = true }.semantics { contentDescription = prompt },
                        insideMargin = if (compact) DpSize(12.dp, 7.dp) else DpSize(16.dp, 14.dp),
                        label = prompt, useLabelAsPlaceholder = true, readOnly = !enabled,
                        textStyle = MiuixTheme.textStyles.body2.copy(color = colors.onSurface,
                            fontFamily = if (html) FontFamily.Monospace else MiuixTheme.textStyles.body2.fontFamily),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = if (html) ImeAction.Default else ImeAction.Done),
                        onKeyboardAction = if (html) null else { { confirm() } },
                        lineLimits = when {
                            !html -> TextFieldLineLimits.SingleLine
                            compact -> TextFieldLineLimits.MultiLine(maxHeightInLines = 2)
                            else -> TextFieldLineLimits.MultiLine(minHeightInLines = 5, maxHeightInLines = 9)
                        })
                }
                error?.let { Text(it, color = colors.error) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val actions = request is SidebarDialog.Actions
                    val height = if (compact) 38.dp else 48.dp
                    val margins = PaddingValues(horizontal = 8.dp, vertical = if (compact) 4.dp else 8.dp)
                    GlassDialogButton(modifier = Modifier.weight(1f), enabled = enabled, minWidth = 0.dp,
                        minHeight = height, insideMargin = margins,
                        role = if (actions) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Normal,
                        onClick = {
                            if (request is SidebarDialog.Actions) close { ui.remove(listOf(request.record)) } else cancel()
                        }) { Text(if (actions) "删除" else "取消") }
                    GlassDialogButton(modifier = Modifier.weight(1f), enabled = enabled && valid, minWidth = 0.dp,
                        minHeight = height, insideMargin = margins,
                        role = if (request is SidebarDialog.Delete) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary,
                        onClick = ::confirm) {
                        Text(when (request) {
                            is SidebarDialog.Start -> "启动"
                            is SidebarDialog.Actions -> "编辑"
                            is SidebarDialog.Delete -> "仅删除记录"
                            is SidebarDialog.Rename -> "确定"
                            is SidebarDialog.Html -> "确认"
                        })
                    }
                }
            }
        }
    }
}
