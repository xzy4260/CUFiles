package com.cufiles.ui.browser

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.cufiles.core.SizeText
import com.cufiles.data.*
import com.cufiles.ui.Motion
import com.cufiles.ui.ToolPageHost
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.*
import com.cufiles.ui.picker.SaveDirectoryPicker
import com.cufiles.ui.remote.StorageIcon
import com.cufiles.ui.settings.CuSmallTitle
import com.cufiles.ui.settings.SettingsCardHorizontalOutset
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Android
import top.yukonga.miuix.kmp.icon.symbol.ChevronBackward
import top.yukonga.miuix.kmp.material.GlassCapsule
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost
import top.yukonga.miuix.kmp.utils.overScrollVertical
import java.io.File

/** Uses the browser's operation owner so that leaving this page does not detach an extraction. */
@Composable
internal fun ApkExtractorPage(tasks: FileContextMenuState, toast: CuToastHostState,
                              onBack: () -> Unit, onVisit: (File) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val colors = MiuixTheme.colorScheme
    val host = rememberCuGlassMenuBackdropHost()
    val menus = remember { mutableStateMapOf<Any, CuGlassMenuEntry>() }
    val anchor = rememberCuGlassMenuTriggerState()
    var taskPanel by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var refreshOnResume by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<ApkCatalog?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<InstalledApk?>(null) }
    var picker by remember { mutableStateOf<ApkExport?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val search = rememberTextFieldState()
    val userList = rememberLazyListState()
    val systemList = rememberLazyListState()
    val list = if (tab == 0) userList else systemList
    val bars = if (isGlassFeatureEnabled()) rememberLayerBackdrop(backgroundColor = colors.background) else null
    var bounce by remember(list) { mutableFloatStateOf(0f) }
    val scrolled by remember(list) { derivedStateOf { list.canScrollBackward || bounce < -1f } }
    val threshold = with(LocalDensity.current) { 48.dp.toPx() }
    val armed by remember(list, threshold) { derivedStateOf { bounce <= -threshold } }
    var refreshing by remember { mutableStateOf(false) }
    var refreshed by remember { mutableStateOf(false) }
    fun refresh() {
        if (!refreshing) {
            refreshing = true
            refreshed = false
            reload++
        }
    }
    // The library reports the damped overscroll including spring frames. Only a real release can reload.
    LaunchedEffect(list, threshold) {
        list.interactionSource.interactions.collect { event ->
            if (event is DragInteraction.Stop && armed && !list.canScrollForward) refresh()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (refreshOnResume) { refreshOnResume = false; refresh() }
    }
    LaunchedEffect(reload) {
        error = null
        try {
            catalog = InstalledApks.list(context.applicationContext)
            refreshed = refreshing
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "无法读取应用列表" }
        finally { refreshing = false }
        if (refreshed) { delay(900); refreshed = false }
    }
    val query = search.text.toString().trim()
    val data = catalog
    val groups = remember(data) { data?.apps.orEmpty().partition { !it.system } }
    val entries = remember(groups, tab, query) {
        (if (tab == 0) groups.first else groups.second).filter {
            it.label.contains(query, true) || it.packageName.contains(query, true)
        }
    }
    LaunchedEffect(query) {
        if (query.isNotEmpty()) { userList.scrollToItem(0); systemList.scrollToItem(0) }
    }
    val output = tasks.apkDestination
    fun back() {
        when {
            taskPanel -> taskPanel = false
            tasks.detailFor != null -> tasks.closeDetail()
            output != null -> tasks.dismissApkDestination()
            selected != null -> selected = null
            search.text.isNotEmpty() -> { search.clearText(); focus.clearFocus() }
            else -> onBack()
        }
    }
    BackHandler(enabled = picker == null) { back() }
    ToolPageHost(child = picker, detail = { request ->
        SaveDirectoryPicker(request.fileName, onCancel = { picker = null }) { folder ->
            if (picker === request) {
                picker = null
                tasks.extractApk(request, folder)
            }
        }
    }) {
    CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides host, LocalCuGlassMenus provides menus) {
        // Overlay sampling includes the title and both controls. The bar itself only samples the list.
        Scaffold(contentWindowInsets = WindowInsets(0), containerColor = Color.Transparent, popupHost = {
            CuGlassMenuLayer(menus)
            Box(Modifier.fillMaxSize()) { CuTaskPanelHost(tasks, anchor, taskPanel, { taskPanel = it }, tasks::openDetail) }
            FileTransferDetailHost(tasks)
            selected?.let { item ->
                key(item) { AppInfoDialog(item, onDismiss = { selected = null }, onPick = { picker = it }) }
            }
            if (output != null) {
                var visible by remember(output) { mutableStateOf(true) }
                var open by remember(output) { mutableStateOf(false) }
                CuGlassDialog(show = visible, centered = true, title = "提取完成", summary = "是否跳转至保存目录？",
                    onDismissRequest = { visible = false }, onDismissFinished = {
                        tasks.dismissApkDestination()
                        if (open) onVisit(output)
                    }) {
                    Text(output.path, style = MiuixTheme.textStyles.body2, color = colors.onSurfaceVariantSummary,
                        textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp))
                    ToolActions("打开目录", visible, { visible = false }, { open = true; visible = false })
                }
            }
            MiuixPopupHost()
        }) {
        Scaffold(Modifier.fillMaxSize().cuGlassMenuBackdrop(host), containerColor = colors.background,
            snackbarHost = { CuToastHost(toast) }, popupHost = {}, topBar = {
                GlassTopAppBar(title = "APK 提取", expandable = false, isContentScrolled = scrolled,
                    backdrop = bars, progressiveBlur = bars != null,
                    modifier = if (bars == null) Modifier.background(colors.background) else Modifier,
                    navigationIcon = {
                        GlassIconButton(onClick = ::back) {
                            CuIcon(MiuixIcons.Symbol.ChevronBackward, "返回", size = 28.dp)
                        }
                    }, actions = { CuTaskStatusBar(tasks, anchor, { taskPanel = it }) },
                    bottomContent = {
                        ApkFilters(search, listOf("用户应用 ${groups.first.size}", "系统应用 ${groups.second.size}"),
                            tab, bars, scrolled) { focus.clearFocus(); tab = it }
                    })
            }) { padding ->
            Box(Modifier.fillMaxSize().then(if (bars != null) Modifier.layerBackdrop(bars) else Modifier)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).imePadding(),
                contentAlignment = Alignment.TopCenter) {
                if (data == null && error == null) {
                    InfiniteProgressIndicator(color = colors.primary, modifier = Modifier.align(Alignment.Center))
                } else key(tab) {
                    LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize().consumeWindowInsets(padding)
                        .overScrollVertical(onOffsetChanged = { bounce = it })
                        .semantics { customActions = listOf(CustomAccessibilityAction("刷新应用列表") { refresh(); true }) },
                        state = list,
                        contentPadding = PaddingValues(top = padding.calculateTopPadding() + 4.dp,
                            bottom = padding.calculateBottomPadding() + 18.dp), overscrollEffect = null) {
                        item {
                            CuSmallTitle(text = "${data?.channel ?: "应用列表"} · ${entries.size} 项")
                        }
                        if (data?.restricted == true || error != null) item {
                            Card(Modifier.fillMaxWidth().padding(horizontal = SettingsCardHorizontalOutset, vertical = 6.dp)) {
                                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(error ?: "请授予获取应用列表权限", color = colors.onSurface, style = MiuixTheme.textStyles.body1)
                                    TextButton(text = "打开应用设置", onClick = {
                                        refreshOnResume = true
                                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                                    })
                                }
                            }
                        }
                        if (entries.isEmpty() && data?.restricted != true && error == null) item {
                            Text(if (query.isBlank()) "暂无应用" else "没有匹配的应用", color = colors.onSurfaceVariantSummary,
                                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(28.dp))
                        }
                        itemsIndexed(entries, key = { _, app -> app.packageName }) { _, app ->
                            Card(modifier = Modifier.fillMaxWidth().padding(horizontal = SettingsCardHorizontalOutset, vertical = 3.dp),
                                cornerRadius = 18.dp, onClick = { focus.clearFocus(); selected = app }) {
                                BasicComponent(startAction = { AppBadge(app, 42.dp) },
                                    insideMargin = PaddingValues(horizontal = 14.dp, vertical = 11.dp)) {
                                    Text(app.label, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(app.packageName, style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary,
                                        maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                                }
                            }
                        }
                    }
                    val pulling by remember(list) { derivedStateOf { bounce < -12f } }
                    androidx.compose.animation.AnimatedVisibility(pulling || refreshing || refreshed,
                        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = padding.calculateBottomPadding() + 6.dp),
                        enter = androidx.compose.animation.fadeIn(Motion.stateChange()),
                        exit = androidx.compose.animation.fadeOut(Motion.stateChange())) {
                        Card(cornerRadius = 22.dp, insideMargin = PaddingValues(0.dp)) {
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                if (refreshing) InfiniteProgressIndicator(size = 16.dp, color = colors.primary)
                                Text(when {
                                    refreshing -> "正在刷新"
                                    refreshed -> "刷新完成"
                                    armed -> "松开刷新"
                                    else -> "上滑刷新"
                                }, style = MiuixTheme.textStyles.footnote1, color = if (armed) colors.primary else colors.onSurface)
                            }
                        }
                    }
                }
            }
        }
        }
    }
    }
}

@Composable
private fun ApkFilters(search: TextFieldState, tabs: List<String>, selected: Int, bars: LayerBackdrop?,
                       scrolled: Boolean, onSelect: (Int) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val glass = scrolled && bars != null
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val width = Modifier.widthIn(max = 736.dp).fillMaxWidth()
        val shape = GlassCapsule
        val effect = if (glass) Modifier.glassPanel(backdrop = bars, shape = shape,
            material = GlassSearchOverlayDefaults.material(), stroke = GlassSearchOverlayDefaults.stroke(),
            shadow = GlassSearchOverlayDefaults.shadow(), shading = false) else Modifier
        GlassTextField(state = search, modifier = width.then(effect), label = "搜索应用名或包名",
            useLabelAsPlaceholder = true, lineLimits = TextFieldLineLimits.SingleLine,
            colors = GlassTextFieldDefaults.textFieldColors(
                backgroundColor = if (glass) Color.Transparent else colors.surfaceContainer,
                labelColor = colors.onSurfaceVariantSummary),
            insideMargin = DpSize(14.dp, 0.dp), cornerRadius = 24.dp,
            leadingIcon = { Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                CuIcon(CuSymbols.search, null, size = 21.dp, tint = colors.onSurfaceVariantSummary)
            } }, trailingIcon = { if (search.text.isNotEmpty()) SearchClearButton(
                onClick = { search.clearText() }, modifier = Modifier.size(44.dp), contentDescription = "清空搜索内容") })
        GlassSegmentedTabRow(tabs = tabs, selectedIndex = selected, onSelect = onSelect,
            backdrop = bars ?: rememberLayerBackdrop(), surfaceAlpha = if (glass) 1f else 0f,
            modifier = width, height = 44.dp)
    }
}

@Composable
private fun AppBadge(app: InstalledApk, size: Dp) {
    val context = LocalContext.current
    val px = with(androidx.compose.ui.platform.LocalDensity.current) { size.roundToPx() }
    val icon by produceState<android.graphics.Bitmap?>(null, app.packageName, px) {
        value = AppIconResolver.get(context).icon(app.packageName, px)
    }
    val bitmap = icon
    if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.size(size).squircleClip(size * .24f))
    else StorageIcon(MiuixIcons.Symbol.Android, size, Color(0xFF16BC7B))
}

@Composable
private fun AppInfoDialog(app: InstalledApk, onDismiss: () -> Unit, onPick: (ApkExport) -> Unit) {
    val colors = MiuixTheme.colorScheme
    var visible by remember { mutableStateOf(true) }
    var pick by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val request by produceState<ApkExport?>(null, app) {
        try { value = InstalledApks.prepare(app) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message ?: "无法读取安装包" }
    }
    CuGlassDialog(show = visible, centered = true, title = null, summary = null, onDismissRequest = { visible = false },
        onDismissFinished = { onDismiss(); if (pick) request?.let(onPick) }) {
        Column(Modifier.fillMaxWidth().overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppBadge(app, 60.dp)
            Text(app.label, style = MiuixTheme.textStyles.title3, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(app.packageName, style = MiuixTheme.textStyles.body2, color = colors.onSurfaceVariantSummary)
            val files = request
            val rows = listOf("应用类型" to if (app.system) "系统应用" else "用户应用",
                "版本" to app.version.ifBlank { "未知" }, "目标 SDK" to (app.targetSdk.takeIf { it > 0 }?.toString() ?: "未知"),
                "安装包" to when { files == null -> "读取中…"; files.split -> "APKS · ${files.files.size} 个 APK"; else -> "APK" },
                "大小" to (files?.bytes?.takeIf { it > 0 }?.let { SizeText.formatSize(it) } ?: "—"))
            for ((label, value) in rows) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label, color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.body2)
                Text(value, color = colors.onSurface, modifier = Modifier.weight(1f), textAlign = TextAlign.End, style = MiuixTheme.textStyles.body2)
            }
            error?.let { Text(it, color = colors.error) }
            ToolActions("提取", files != null && visible, { visible = false }, { pick = true; visible = false })
        }
    }
}

@Composable
internal fun ToolActions(label: String, enabled: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        GlassDialogButton(modifier = Modifier.weight(1f), minWidth = 0.dp, onClick = onDismiss) { Text("取消") }
        GlassDialogButton(modifier = Modifier.weight(1f), enabled = enabled, minWidth = 0.dp,
            role = GlassDialogButtonRole.Primary, onClick = onConfirm) { Text(label) }
    }
}
