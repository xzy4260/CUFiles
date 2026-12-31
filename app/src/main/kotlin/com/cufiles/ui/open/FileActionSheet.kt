package com.cufiles.ui.open

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.cufiles.core.ArchivePaths
import com.cufiles.ui.browser.FileEntryIcon
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.operationHandle
import com.cufiles.ui.glass.CuGlassBottomSheet
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.isGlassFeatureEnabled
import com.cufiles.ui.settings.CuSmallTitle
import com.cufiles.ui.settings.SettingsCardHorizontalOutset
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassCard
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

internal enum class TargetSection { ALL, INTERNAL, EXTERNAL }

/** Owned by the page's popup host, never by a recycled file row. */
@Composable
internal fun FileActionSheet(request: FileRequest, section: TargetSection = TargetSection.ALL,
                             onClosed: (BuiltIn?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalCuGlassMenuBackdropHost.current
    val glass = isGlassFeatureEnabled() && host != null
    var visible by remember { mutableStateOf(true) }
    var pending by remember { mutableStateOf<BuiltIn?>(null) }
    var finished by remember { mutableStateOf(false) }
    var task by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf<String?>(null) }
    var applications by remember { mutableStateOf<List<AppTarget>?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    val latestClosed by rememberUpdatedState(onClosed)
    val canChoose = visible && task == null
    val sheetTitle = if (section == TargetSection.INTERNAL) "使用内置应用打开" else request.title

    fun close(next: BuiltIn? = null) {
        if (!visible) return
        visible = false
        pending = next
        task?.cancel()
    }
    fun dismissed() {
        if (visible || finished) return
        finished = true
        latestClosed(pending)
    }
    fun choose(target: AppTarget) {
        if (!visible || task != null) return
        failure = null
        progress = if (request.zipped) "正在打包文件夹…" else "正在准备文件…"
        val work = scope.launch(start = CoroutineStart.LAZY) {
            val error = try {
                request.deliver(context, target) { progress = it }
            } catch (e: CancellationException) {
                ensureActive()
                "准备文件时连接已中断，请重新连接后再试"
            } catch (_: Exception) {
                "准备文件失败，请刷新目录后重试"
            }
            ensureActive()
            task = null
            if (error == null) close() else failure = error
        }
        task = work
        work.start()
    }
    LaunchedEffect(request, refresh) {
        if (section == TargetSection.INTERNAL) return@LaunchedEffect
        applications = null
        failure = null
        applications = try {
            request.targets(context)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failure = "无法读取应用列表，请稍后重试"
            emptyList()
        }
    }
    BackHandler(enabled = !visible) { /* consume Back through the exit animation */ }
    val body: @Composable () -> Unit = {
        TargetList(request, section, sheetTitle, glass, applications, canChoose, failure, if (task != null) progress else null,
            onChoose = ::choose, onBuiltIn = { if (visible && task == null) close(it) },
            onRetry = { if (visible && task == null) refresh++ }, onCancel = { close() })
    }
    Box {
        if (glass) {
            CuGlassBottomSheet(show = visible, title = sheetTitle, backdrop = host.backdrop,
                modifier = Modifier.operationHandle(), handleColor = Color.White,
                onDismissRequest = { close() }, onDismissed = ::dismissed) { padding ->
                Box(Modifier.padding(padding)) { body() }
            }
        } else {
            OverlayBottomSheet(show = visible, title = sheetTitle, modifier = Modifier.operationHandle(),
                onDismissRequest = { close() }, onDismissFinished = ::dismissed, dragHandleColor = Color.White,
                backgroundColor = MiuixTheme.colorScheme.surfaceVariant) { body() }
        }
    }
}

@Composable
private fun TargetGroup(glass: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val modifier = Modifier.fillMaxWidth().padding(horizontal = SettingsCardHorizontalOutset)
    if (glass) GlassCard(modifier, insideMargin = PaddingValues(0.dp), content = content)
    else Card(modifier, insideMargin = PaddingValues(0.dp), content = content)
}

@Composable
private fun TargetList(
    request: FileRequest, section: TargetSection, sheetTitle: String, glass: Boolean, apps: List<AppTarget>?,
    enabled: Boolean, error: String?, progress: String?,
    onChoose: (AppTarget) -> Unit, onBuiltIn: (BuiltIn) -> Unit, onRetry: () -> Unit, onCancel: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val entry = request.entry
    val tools = remember(request, section) {
        if (request.sharing || section == TargetSection.EXTERNAL) emptyList() else builtIns(entry, request.incoming?.format)
    }
    val scroll = rememberLazyListState()
    val density = LocalDensity.current
    val max = with(density) { LocalWindowInfo.current.containerSize.height.toDp() * .71f }
    val first = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    LaunchedEffect(error, progress != null) {
        if (error != null || progress != null) scroll.scrollToItem(0)
    }
    LaunchedEffect(Unit) { if (keyboard) { withFrameNanos { }; first.requestFocus() } }
    val safe = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom)
    Column(Modifier.fillMaxWidth().heightIn(max = max).windowInsetsPadding(safe)
        .semantics { paneTitle = sheetTitle }
        .onPreviewKeyEvent { event ->
            when (event.key) {
                Key.Escape -> { if (event.type == KeyEventType.KeyUp) onCancel(); true }
                Key.Tab -> {
                    if (event.type == KeyEventType.KeyDown) {
                        focus.moveFocus(if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                    }
                    true
                }
                else -> false
            }
        }.focusProperties {
            onExit = {
                if (requestedFocusDirection != FocusDirection.Next && requestedFocusDirection != FocusDirection.Previous) {
                    cancelFocusChange()
                }
            }
        }.focusGroup()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f, fill = false)) {
            val columns = ((maxWidth - SettingsCardHorizontalOutset * 2) / (82.dp * density.fontScale.coerceAtLeast(1f)))
                .toInt().coerceIn(2, 6)
            val rows = remember(apps, columns) { apps.orEmpty().chunked(columns) }
            LazyColumn(state = scroll, modifier = Modifier.fillMaxWidth().overScrollVertical(), overscrollEffect = null,
                contentPadding = PaddingValues(bottom = 6.dp)) {
                item("file") {
                    val summary = when {
                        request.zipped && request.sharing -> "文件夹将打包为 ZIP 分享，包含隐藏文件"
                        request.zipped -> "外部应用将以 ZIP 副本打开此文件夹"
                        request.directory -> "文件夹 · 外部应用可临时只读访问此目录"
                        request.entries.size > 1 -> "${request.entries.size} 个文件 · 只读分享"
                        else -> listOf(entry.displaySize(), request.mime).filter { it.isNotBlank() }.joinToString(" · ")
                    }
                    BasicComponent(title = if (request.entries.size == 1) entry.name else "已选择 ${request.entries.size} 项",
                        summary = summary, insideMargin = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                        startAction = { FileEntryIcon(entry, 34.dp) })
                }
                if (error != null || progress != null) item("status") {
                    TargetGroup(glass) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (progress != null) CircularProgressIndicator(size = 20.dp)
                            Text(error ?: progress.orEmpty(), color = if (error != null) colors.error else colors.onSurface,
                                style = styles.body2, modifier = Modifier.weight(1f))
                            if (error != null) TextButton(text = "刷新", enabled = enabled, onClick = onRetry)
                        }
                    }
                }
                if (tools.isNotEmpty()) item("built-in") {
                    CuSmallTitle("内置组件")
                    TargetGroup(glass) {
                        tools.forEachIndexed { index, tool ->
                            if (index > 0) HorizontalDivider(Modifier.padding(start = 52.dp, end = 16.dp), color = colors.dividerLine)
                            val icon = when (tool) {
                                BuiltIn.IMAGE -> CuSymbols.image
                                BuiltIn.VIDEO -> CuSymbols.video
                                BuiltIn.TEXT -> CuSymbols.document
                                BuiltIn.FONT -> CuSymbols.pencil
                                BuiltIn.AUDIO -> CuSymbols.audio
                                BuiltIn.APK -> CuSymbols.gridView
                                BuiltIn.ARCHIVE -> CuSymbols.archive
                                BuiltIn.BROWSE -> CuSymbols.folder
                                BuiltIn.OTHER_PANE -> CuSymbols.sync
                            }
                            ArrowPreference(title = tool.title, enabled = enabled,
                                summary = when {
                                    tool == BuiltIn.ARCHIVE && request.incoming?.file == null && section == TargetSection.INTERNAL -> "保存副本到下载目录后浏览"
                                    tool == BuiltIn.TEXT && ArchivePaths.isArchiveLocation(entry.toLocation()) -> "压缩包内只读"
                                    tool == BuiltIn.TEXT && section == TargetSection.INTERNAL && !entry.permissions.writable -> "只读查看"
                                    else -> null
                                },
                                startAction = { CuIcon(icon, null, tint = colors.primary, size = 26.dp) },
                                onClick = { onBuiltIn(tool) })
                        }
                    }
                }
                if (section == TargetSection.INTERNAL) return@LazyColumn
                item("heading") { CuSmallTitle(if (request.sharing) "分享至" else "外部应用") }
                if (rows.isEmpty()) item("empty") {
                    TargetGroup(glass) {
                        if (apps == null) Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(size = 22.dp)
                        } else if (error == null) BasicComponent(
                            title = when {
                                request.sharing -> "未找到可接收这些内容的应用"
                                request.directory -> "未找到支持打开文件夹的应用"
                                else -> "未找到支持此格式的外部应用"
                            },
                            summary = if (request.directory) "也可以通过分享将文件夹打包为 ZIP" else "安装兼容应用后可刷新列表",
                            endActions = { TextButton(text = "刷新", enabled = enabled, onClick = onRetry) })
                    }
                }
                items(rows, key = { it.first().component.flattenToString() }) { row ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = SettingsCardHorizontalOutset)) {
                        for (target in row) key(target.component) {
                            Button(onClick = { onChoose(target) }, enabled = enabled, modifier = Modifier.weight(1f),
                                minWidth = 0.dp, cornerRadius = 16.dp, insideMargin = PaddingValues(horizontal = 2.dp, vertical = 9.dp),
                                colors = ButtonDefaults.buttonColors(color = Color.Transparent, contentColor = colors.onSurface)) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    TargetIcon(target)
                                    Text(target.label, color = colors.onSurface, style = styles.footnote1, maxLines = 2,
                                        textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
        val button = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().focusRequester(first)
        val cancel = if (progress != null) "取消准备" else "取消"
        if (glass) GlassDialogButton(onClick = onCancel, modifier = button) { Text(cancel, style = styles.button) }
        else Button(onClick = onCancel, modifier = button) { Text(cancel, style = styles.button) }
    }
}

@Composable
private fun TargetIcon(target: AppTarget) {
    val pm = LocalContext.current.packageManager
    val pixels = with(LocalDensity.current) { 46.dp.roundToPx() }
    val icon by produceState<Bitmap?>(null, target, pixels) {
        value = withContext(Dispatchers.IO) {
            runCatching { target.info.loadIcon(pm).toBitmap(pixels, pixels) }.getOrNull()
        }
    }
    val bitmap = icon
    if (bitmap == null) CuIcon(CuSymbols.gridView, null, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 46.dp)
    else Image(bitmap.asImageBitmap(), null, Modifier.size(46.dp).squircleClip(12.dp))
}
