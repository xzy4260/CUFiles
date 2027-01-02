package com.cufiles.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.cufiles.data.mcp.*
import com.cufiles.ui.ToolPageHost
import com.cufiles.ui.browser.ServiceParticles
import com.cufiles.ui.browser.ToolActions
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.*
import com.cufiles.ui.picker.LocalDirectoryPicker
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

private enum class Edit(val title: String) {
    PORT("监听端口"), TYPES("删除白名单"), DEPTH("递归限制"), TIMEOUT("授权超时"), TOKEN("鉴权令牌")
}

@Composable
internal fun McpSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val config by McpPreferences.config.collectAsState()
    val status by McpServer.status.collectAsState()
    val colors = MiuixTheme.colorScheme
    val unlocked = !status.running && !status.busy
    val scope = rememberCoroutineScope()
    val toast = remember { CuToastHostState() }
    val host = rememberCuGlassMenuBackdropHost()
    val dropdown = rememberCuGlassDropdownBackdrop(colors.background)
    val scroll = MiuixScrollBehavior()
    val list = rememberLazyListState()
    var child by rememberSaveable { mutableStateOf<String?>(null) }
    var edit by rememberSaveable { mutableStateOf<Edit?>(null) }
    var notifications by remember { mutableStateOf(true) }
    fun message(text: String) { scope.launch { toast.showToast(text) } }
    fun save(next: McpConfig) = McpPreferences.save(context, next)
    val manager = context.getSystemService(NotificationManager::class.java)
    LifecycleResumeEffect(Unit) {
        notifications = manager.areNotificationsEnabled()
        onPauseOrDispose { }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        notifications = manager.areNotificationsEnabled()
        if (grants[Manifest.permission.ACCESS_LOCAL_NETWORK] == false) message("请允许本地网络访问")
        else McpServer.start(context)
    }
    fun toggle() {
        if (status.running) { McpServer.stop(context); return }
        val missing = buildList {
            if (Build.VERSION.SDK_INT >= 33 && !notifications) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= 37 && config.address == "0.0.0.0" &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        if (missing.isEmpty()) McpServer.start(context) else permissions.launch(missing.toTypedArray())
    }
    BackHandler(enabled = child == null, onBack = onBack)
    ToolPageHost(child, detail = { screen ->
        if (screen == "tools") ToolManagement(config, ::save) { child = null }
        else LocalDirectoryPicker(null, config.root, onCancel = { child = null }) {
            save(config.copy(root = it.path))
            child = null
        }
    }) {
        CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides host) {
            Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
                CuSettingsPageScaffold("MCP", scroll, Modifier.cuGlassMenuBackdrop(host).cuGlassDropdownBackdrop(dropdown),
                    navigationIcon = { IconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回") } },
                    snackbarHost = { CuToastHost(toast) }) { padding ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize().settingsPageScroll(scroll), state = list,
                            contentPadding = PaddingValues(top = padding.calculateTopPadding() + 8.dp,
                                bottom = padding.calculateBottomPadding() + 20.dp), overscrollEffect = null) {
                            item { McpDashboard(config, status, ::toggle) { copyText(context, it); message("已复制服务地址") } }
                            if (!notifications) item {
                                SettingsCard {
                                    ArrowPreference(title = "开启通知", summary = "后台授权需要通知权限。关闭时，未处理的请求将在超时后拒绝。",
                                        onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            android.net.Uri.parse("package:${context.packageName}"))) })
                                }
                            }
                            item { CuSmallTitle(if (unlocked) "连接" else "连接 · 停止服务后可修改") }
                            item {
                                SettingsCard {
                                    CuGlassDropdownPreference(items = listOf("127.0.0.1", "0.0.0.0"),
                                        selectedIndex = if (config.address == "127.0.0.1") 0 else 1,
                                        title = "监听地址", enabled = unlocked, backdropHost = dropdown,
                                        summary = if (config.address == "127.0.0.1") "仅限本机" else "所有 IPv4 接口 · HTTP 明文传输，请使用可信网络",
                                        onSelectedIndexChange = { index -> save(config.copy(address = if (index == 0) "127.0.0.1" else "0.0.0.0",
                                            authenticate = index == 1 || config.authenticate)) })
                                    ArrowPreference(title = "监听端口", enabled = unlocked, onClick = { edit = Edit.PORT },
                                        endActions = { Text(config.port.toString(), color = colors.onSurfaceVariantSummary) })
                                    ArrowPreference(title = "访问根目录", summary = config.root, enabled = unlocked,
                                        onClick = { child = "directory" })
                                    SwitchPreference(checked = config.authenticate, title = "鉴权", switchColors = CuSwitchTrack.colors(),
                                        summary = if (config.address == "0.0.0.0") "局域网连接必须使用 Bearer 令牌" else "使用 Bearer 令牌验证客户端",
                                        enabled = unlocked && config.address == "127.0.0.1", onCheckedChange = { save(config.copy(authenticate = it)) })
                                    if (config.authenticate) ArrowPreference(title = "鉴权令牌", summary = "查看、复制或重新生成",
                                        onClick = { edit = Edit.TOKEN })
                                }
                            }
                            item { CuSmallTitle("工具与权限") }
                            item {
                                SettingsCard {
                                    CuGlassDropdownPreference(items = Consent.entries.map { it.label }, selectedIndex = config.consent.ordinal,
                                        title = "默认授权", summary = when (config.consent) {
                                            Consent.ASK -> "每次使用工具都询问"
                                            Consent.SAFE -> "只读操作直接允许，其他操作询问"
                                            Consent.ALLOW -> "自动同意，受保护的删除仍需确认"
                                        }, backdropHost = dropdown, onSelectedIndexChange = { save(config.copy(consent = Consent.entries[it])) })
                                    ArrowPreference(title = "工具管理", summary = "${McpCatalog.available(config).size} 个已启用 · 可单独设置权限",
                                        onClick = { child = "tools" })
                                    ArrowPreference(title = "授权超时", summary = "未选择时拒绝并返回授权超时", onClick = { edit = Edit.TIMEOUT },
                                        endActions = { Text("${config.timeout} 秒", color = colors.onSurfaceVariantSummary) })
                                    SwitchPreference(title = "按需加载工具", checked = config.onDemand, switchColors = CuSwitchTrack.colors(),
                                        summary = "先查找工具定义，再按名称调用。更改后请刷新客户端工具列表。",
                                        onCheckedChange = { save(config.copy(onDemand = it)) })
                                    SwitchPreference(title = "代码模式", checked = config.codeMode, switchColors = CuSwitchTrack.colors(),
                                        summary = "允许 run_code 串联最多 16 次调用，逐步检查授权",
                                        onCheckedChange = { save(config.copy(codeMode = it)) })
                                }
                            }
                            item { CuSmallTitle("删除保护 · 优先于全部同意") }
                            item {
                                SettingsCard {
                                    ArrowPreference(title = "删除白名单", titleColor = BasicComponentDefaults.titleColor(color = colors.error),
                                        summary = config.protectedTypes.joinToString("、").ifEmpty { "未指定扩展名" }, onClick = { edit = Edit.TYPES })
                                    ArrowPreference(title = "递归限制", summary = "超过 ${config.depth} 层强制确认，包含隐藏文件",
                                        onClick = { edit = Edit.DEPTH })
                                }
                            }
                        }
                    }
                }
                edit?.let { field -> key(field) { EditMcp(field, config, unlocked, ::save, ::message) { edit = null } } }
            }
        }
    }
}

@Composable
private fun McpDashboard(config: McpConfig, status: McpStatus, toggle: () -> Unit, copy: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val dark = colors.background.luminance() < .5f
    val green = if (dark) Color(0xff52deb0) else Color(0xff047857)
    val link = status.endpoint ?: "http://${config.address}:${config.port}/mcp"
    val muted = colors.onSurfaceVariantSummary
    var pulse by remember { mutableStateOf(false) }
    LaunchedEffect(status.requests) { if (status.requests > 0) { pulse = true; delay(1000); pulse = false } }
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    Box(Modifier.size(7.dp).squircleClip(4.dp).background(if (status.running) green else muted))
                    Text(if (status.running) "运行中" else if (status.busy) "启动中…" else "未启动",
                        style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.Medium)
                }
                Text(link, fontFamily = FontFamily.Monospace, style = MiuixTheme.textStyles.body2, color = muted)
            }
            IconButton(onClick = { copy(link) }) { CuIcon(CuSymbols.copy, "复制服务地址", size = 20.dp) }
        }
        ServiceParticles(status.running, pulse, pulse, colors.primary, green)
        status.error?.let { Text(it, modifier = Modifier.padding(horizontal = 16.dp), color = colors.error) }
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Streamable HTTP", style = MiuixTheme.textStyles.body2)
                Text("${status.requests} 次请求", style = MiuixTheme.textStyles.footnote1, color = muted)
            }
            Button(onClick = toggle, enabled = !status.busy, colors = ButtonDefaults.buttonColors(
                color = if (status.running) colors.error.copy(alpha = .12f) else colors.onSurface,
                contentColor = if (status.running) colors.error else colors.surface)) {
                Text(if (status.running) "停止服务" else "启动服务")
            }
        }
    }
}

@Composable
private fun ToolManagement(config: McpConfig, save: (McpConfig) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val colors = MiuixTheme.colorScheme
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val host = rememberCuGlassMenuBackdropHost()
    val scroll = MiuixScrollBehavior()
    val sections = listOf("文件与目录" to McpCatalog.tools.take(11), "解析与处理" to McpCatalog.tools.slice(11..15),
        "应用" to McpCatalog.tools.drop(16))
    CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides host) {
        Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
            CuSettingsPageScaffold("工具管理", scroll, Modifier.cuGlassMenuBackdrop(host), navigationIcon = {
                IconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回") }
            }) { padding ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize().settingsPageScroll(scroll),
                        contentPadding = padding, overscrollEffect = null) {
                        sections.forEach { (title, tools) ->
                            item { CuSmallTitle(title) }
                            item {
                                SettingsCard {
                                    for (tool in tools) {
                                        val name = tool.name
                                        val dangerous = name == "delete"
                                        val muted = if (dangerous) colors.error else colors.onSurfaceVariantSummary
                                        val rule = if (name in config.disabled) "已禁用" else config.overrides[name]?.label ?: "默认 · ${config.consent.label}"
                                        ArrowPreference(title = tool.title, summary = if (dangerous) "永久删除 · 受保护项目强制询问" else name,
                                            titleColor = BasicComponentDefaults.titleColor(color = if (dangerous) colors.error else colors.onSurface),
                                            summaryColor = BasicComponentDefaults.summaryColor(color = muted),
                                            endActions = { Text(rule, color = muted, style = MiuixTheme.textStyles.footnote1) },
                                            onClick = { selected = name })
                                        if (name == "ffmpeg") SwitchPreference(title = "允许播放音频", checked = config.audio,
                                            summary = "仅影响 FFmpeg 播放，关闭后停止本次播放", enabled = name !in config.disabled,
                                            switchColors = CuSwitchTrack.colors(), onCheckedChange = { save(config.copy(audio = it)) })
                                    }
                                }
                            }
                        }
                    }
                }
            }
            McpCatalog.tools.firstOrNull { it.name == selected }?.let { tool ->
                val name = tool.name
                var show by remember(name) { mutableStateOf(true) }
                val rule = if (name in config.disabled) 4 else config.overrides[name]?.let { it.ordinal + 1 } ?: 0
                CuGlassDialog(show, tool.title, tool.note, onDismissRequest = { show = false }, centered = true,
                    onDismissFinished = { selected = null }) {
                    GlassCard(Modifier.fillMaxWidth().selectableGroup(), insideMargin = PaddingValues(0.dp)) {
                        (listOf("跟随默认") + Consent.entries.map { it.label } + "禁用").forEachIndexed { index, label ->
                            RadioButtonPreference(title = label, selected = index == rule, onClick = {
                                if (show) {
                                    save(config.copy(disabled = if (index == 4) config.disabled + name else config.disabled - name,
                                        overrides = if (index in 1..3) config.overrides + (name to Consent.entries[index - 1]) else config.overrides - name))
                                    show = false
                                }
                            })
                        }
                    }
                }
            }
        }
    }
}

private fun copyText(context: Context, value: String, secret: Boolean = false) {
    val clip = ClipData.newPlainText("CUFiles MCP", value)
    if (secret) clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
private fun EditMcp(field: Edit, config: McpConfig, unlocked: Boolean, save: (McpConfig) -> Unit,
                    message: (String) -> Unit, done: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var show by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var rotate by remember { mutableStateOf(false) }
    val initial = when (field) {
        Edit.PORT -> config.port.toString()
        Edit.DEPTH -> config.depth.toString()
        Edit.TIMEOUT -> config.timeout.toString()
        Edit.TYPES -> config.protectedTypes.joinToString(", ")
        Edit.TOKEN -> ""
    }
    val help = when (field) {
        Edit.PORT -> "可用范围 1024 至 65535"
        Edit.DEPTH -> "免询问递归上限为 0 至 32 层。0 表示删除非空目录一律询问。"
        Edit.TIMEOUT -> "等待 5 至 300 秒。超时后请求失效。"
        Edit.TYPES -> "删除这些类型时始终询问，包括子目录。用逗号分隔，* 代表所有文件。"
        Edit.TOKEN -> if (rotate) "重新生成后旧令牌立即失效" else "客户端请求头使用 Authorization: Bearer <令牌>"
    }
    val input = rememberTextFieldState(initial)
    fun close() { focus.clearFocus(force = true); show = false }
    suspend fun loadToken(change: Boolean) {
        try { token = withContext(Dispatchers.IO) { McpPreferences.token(change) }; error = null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message }
    }
    if (field == Edit.TOKEN) LaunchedEffect(Unit) { loadToken(false) }
    CuGlassDialog(show, field.title, help, onDismissRequest = ::close, centered = true, onDismissFinished = done) {
        Column(Modifier.fillMaxWidth().overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            error?.let { Text(it, color = MiuixTheme.colorScheme.error) }
            if (field == Edit.TOKEN) {
                if (rotate) ToolActions("重新生成", show, { rotate = false }, {
                    rotate = false; reveal = false; token = ""; scope.launch { loadToken(true) }
                }) else {
                    GlassCard(Modifier.fillMaxWidth(), insideMargin = PaddingValues(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(if (reveal) token else "•••• •••• •••• ••••", fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f), style = MiuixTheme.textStyles.body2)
                            IconButton(onClick = { reveal = !reveal }) { CuIcon(if (reveal) CuSymbols.eyeOff else CuSymbols.eye,
                                if (reveal) "隐藏令牌" else "显示令牌", size = 20.dp) }
                        }
                    }
                    TextButton(text = "重新生成", enabled = unlocked && token.isNotEmpty(), onClick = { rotate = true })
                    ToolActions("复制令牌", token.isNotBlank(), ::close, {
                        copyText(context, token, true); close(); message("已复制令牌")
                    })
                }
            } else {
                GlassTextField(state = input, modifier = Modifier.fillMaxWidth(), label = field.title,
                    keyboardOptions = KeyboardOptions(keyboardType = if (field == Edit.TYPES) KeyboardType.Text else KeyboardType.Number),
                    lineLimits = if (field == Edit.TYPES) TextFieldLineLimits.MultiLine(maxHeightInLines = 4) else TextFieldLineLimits.SingleLine)
                ToolActions("保存", show, ::close, {
                    val value = input.text.toString().trim()
                    val number = value.toIntOrNull() ?: -1
                    try {
                        val next = when (field) {
                            Edit.PORT -> config.copy(port = number)
                            Edit.TIMEOUT -> config.copy(timeout = number)
                            Edit.DEPTH -> config.copy(depth = number)
                            Edit.TYPES -> config.copy(protectedTypes = McpConfig.extensions(value))
                            Edit.TOKEN -> return@ToolActions
                        }
                        save(next); close()
                    } catch (e: IllegalArgumentException) { error = if (field == Edit.TYPES) e.message else "输入值超出可用范围" }
                })
            }
        }
    }
}

@Composable
internal fun McpApprovalHost(host: CuGlassMenuBackdropHost?) {
    val context = LocalContext.current.applicationContext
    val owner = remember { Any() }
    LifecycleResumeEffect(owner) {
        McpApproval.resume(owner)
        onPauseOrDispose { McpApproval.pause(context, owner) }
    }
    val foreground by McpApproval.foreground.collectAsState()
    val prompt by McpApproval.prompt.collectAsState()
    val request = prompt ?: return
    if (foreground !== owner) return
    key(request.id) {
        DisposableEffect(host, owner) {
            host?.request(owner)
            onDispose { host?.release(owner) }
        }
        val colors = MiuixTheme.colorScheme
        var remaining by remember { mutableIntStateOf(0) }
        LaunchedEffect(request.id) {
            while (isActive) {
                remaining = ((request.expires - SystemClock.elapsedRealtime() + 999) / 1000).toInt().coerceAtLeast(0)
                delay(200)
            }
        }
        fun decide(allow: Boolean) = McpApproval.decide(request.id, allow)
        Scaffold(Modifier.fillMaxSize(), containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
            // The nav host supplies null over WebView and video surfaces.
            GlassDialog(show = true, backdrop = host?.backdrop, renderInRootScaffold = false, largeScreen = true,
                title = request.title, titleColor = if (request.destructive) colors.error else colors.onSurface,
                onDismissRequest = { decide(false) }, insideMargin = DpSize(20.dp, 18.dp)) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassCard(Modifier.fillMaxWidth().weight(1f, fill = false), insideMargin = PaddingValues(14.dp)) {
                        Column(Modifier.overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null)) {
                            if (request.destructive) Row(verticalAlignment = Alignment.CenterVertically) {
                                CuIcon(MiuixIcons.Symbol.Delete, null, tint = colors.error, size = 20.dp)
                                Text(" 删除后无法撤销", color = colors.error, style = MiuixTheme.textStyles.body2)
                            }
                            Text(request.body, style = MiuixTheme.textStyles.body2, color = colors.onSurface)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        GlassDialogButton(onClick = { decide(false) }, modifier = Modifier.weight(1f), minWidth = 0.dp) { Text("拒绝") }
                        GlassDialogButton(onClick = { decide(true) }, enabled = remaining > 0, modifier = Modifier.weight(1f), minWidth = 0.dp,
                            role = if (request.destructive) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary) {
                            Text("同意 ($remaining)")
                        }
                    }
                }
            }
        }
    }
}
