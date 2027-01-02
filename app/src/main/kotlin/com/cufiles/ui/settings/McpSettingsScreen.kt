package com.cufiles.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.cufiles.data.mcp.*
import com.cufiles.ui.ToolPageHost
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.*
import com.cufiles.ui.picker.LocalDirectoryPicker
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.Delete
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

internal fun copyMcpText(context: Context, value: String, secret: Boolean = false) {
    val clip = ClipData.newPlainText("CUFiles MCP", value)
    if (secret) clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}

private val timeoutLabels = McpConfig.timeouts.map { if (it < 60) "${it}s" else "${it / 60}min" }
private val ruleLabels = listOf("跟随默认") + Consent.entries.map { it.label } + "禁用"

@Composable
internal fun McpSettingsScreen(config: McpConfig, unlocked: Boolean, notifications: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val toast = remember { CuToastHostState() }
    val scroll = MiuixScrollBehavior()
    val list = rememberLazyListState()
    val dropdown = rememberCuGlassDropdownBackdrop()
    var child by rememberSaveable { mutableStateOf<String?>(null) }
    var port by rememberSaveable { mutableStateOf(config.port.toString()) }
    // Never place the token in a saved-state Bundle. Keep this draft alive across tool and picker pages.
    var original by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var edited by remember { mutableStateOf(false) }
    fun save(next: McpConfig) = McpPreferences.save(context, next)
    fun message(text: String) { scope.launch { toast.showToast(text) } }
    LaunchedEffect(Unit) {
        try {
            token = withContext(Dispatchers.IO) { McpPreferences.token(config).orEmpty() }
            original = token
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val validPort = port.toIntOrNull()?.takeIf { it in 1024..65535 }
    val tokenError = token.length > 512 || token.any { it !in ' '..'~' }
    val changed = port != config.port.toString() || (edited && token.trim() != original)
    fun commit(leave: Boolean) {
        if (saving) return
        focus.clearFocus(force = true)
        if (!changed || !unlocked) { if (leave) onBack(); return }
        if (validPort == null || tokenError || (failed && !edited)) {
            message(when {
                validPort == null -> "端口范围为 1024 至 65535"
                tokenError -> "请使用 512 个以内的英文字符、数字或符号"
                else -> "请重新输入鉴权令牌"
            })
            scope.launch { list.animateScrollToItem(0) }
            return
        }
        saving = true
        scope.launch {
            try {
                val value = token.trim()
                McpPreferences.saveConnection(context, validPort, value, edited && original != value)
                original = value
                token = value
                port = validPort.toString()
                failed = false
                edited = false
                if (leave) onBack() else message("已保存连接设置")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(e.message ?: "无法保存连接设置") }
            finally { saving = false }
        }
    }
    BackHandler(enabled = child == null) { commit(true) }
    ToolPageHost(child, detail = { screen ->
        if (screen == "tools") ToolManagement(config, ::save) { child = null }
        else LocalDirectoryPicker(null, config.root, onCancel = { child = null }) {
            save(config.copy(root = it.path))
            child = null
        }
    }) {
        Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
            CuSettingsPageScaffold("MCP 设置", scroll, Modifier.cuGlassDropdownBackdrop(dropdown),
                navigationIcon = { IconButton(onClick = { commit(true) }) { CuIcon(CuSymbols.back, "返回") } },
                actions = {
                    androidx.compose.animation.AnimatedVisibility(changed) {
                        Row {
                            IconButton(enabled = !saving, onClick = {
                                focus.clearFocus(force = true)
                                port = config.port.toString()
                                token = original.orEmpty()
                                edited = false
                            }) { CuIcon(CuSymbols.cancel, "放弃输入") }
                            IconButton(enabled = !saving, onClick = { commit(false) }) {
                                CuIcon(CuSymbols.check, "保存连接设置", tint = MiuixTheme.colorScheme.primary)
                            }
                        }
                    }
                }, snackbarHost = { CuToastHost(toast) }) { padding ->
                Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize().settingsPageScroll(scroll), state = list,
                        contentPadding = padding, overscrollEffect = null) {
                        item { CuSmallTitle(if (unlocked) "连接" else "连接 · 停止服务后可修改") }
                        item {
                            SettingsCard {
                                CuGlassDropdownPreference(items = listOf("127.0.0.1", "0.0.0.0"),
                                    selectedIndex = if (config.address == "127.0.0.1") 0 else 1,
                                    title = "监听地址", enabled = unlocked && !saving, backdropHost = dropdown,
                                    summary = if (config.address == "127.0.0.1") "仅限本机" else "所有 IPv4 接口 · HTTP 明文传输",
                                    onExpandedChange = { if (it) focus.clearFocus() },
                                    onSelectedIndexChange = { save(config.copy(address = if (it == 0) "127.0.0.1" else "0.0.0.0")) })
                                ConnectionFields(port, token, unlocked && !saving && (original != null || failed),
                                    invalidPort = validPort == null, failed = (failed && !edited) || tokenError,
                                    setPort = { port = it }, setToken = { token = it; edited = true },
                                    onCopy = { copyMcpText(context, token.trim(), true); message("已复制鉴权令牌") },
                                    onDone = { commit(false) })
                                ArrowPreference(title = "访问根目录", summary = config.root, enabled = unlocked && !saving,
                                    onClick = { focus.clearFocus(); child = "directory" })
                            }
                        }
                        item { CuSmallTitle("工具与权限") }
                        item {
                            SettingsCard {
                                CuGlassDropdownPreference(items = Consent.entries.map { it.label }, selectedIndex = config.consent.ordinal,
                                    title = "默认授权", summary = when (config.consent) {
                                        Consent.ASK -> "每次使用工具都询问"
                                        Consent.SAFE -> "浏览、查询和普通单文件复制自动允许"
                                        Consent.ALLOW -> "受保护目录和批量删除仍需确认"
                                    }, backdropHost = dropdown, onExpandedChange = { if (it) focus.clearFocus() },
                                    onSelectedIndexChange = { save(config.copy(consent = Consent.entries[it])) })
                                ArrowPreference(title = "工具管理", summary = "${McpCatalog.available(config).size} 个已启用 · 可单独设置权限",
                                    onClick = { focus.clearFocus(); child = "tools" })
                                CuGlassDropdownPreference(items = timeoutLabels, selectedIndex = McpConfig.timeouts.indexOf(config.timeout),
                                    title = "授权超时", summary = "到期自动拒绝", backdropHost = dropdown,
                                    onExpandedChange = { if (it) focus.clearFocus() },
                                    onSelectedIndexChange = { save(config.copy(timeout = McpConfig.timeouts[it])) })
                                SwitchPreference(title = "按需加载工具", checked = config.onDemand, switchColors = CuSwitchTrack.colors(),
                                    summary = "先查找工具，再按名称调用。更改后请刷新客户端工具列表。",
                                    onCheckedChange = { save(config.copy(onDemand = it)) })
                                SwitchPreference(title = "代码模式", checked = config.codeMode, switchColors = CuSwitchTrack.colors(),
                                    summary = "允许 run_code 串联最多 16 次调用，逐步检查授权",
                                    onCheckedChange = { save(config.copy(codeMode = it)) })
                                if (!notifications) ArrowPreference(title = "开启通知", summary = "用于在后台处理授权请求",
                                    onClick = { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                        android.net.Uri.parse("package:${context.packageName}"))) })
                            }
                        }
                    }
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun ConnectionFields(port: String, token: String, enabled: Boolean, invalidPort: Boolean, failed: Boolean,
                             setPort: (String) -> Unit, setToken: (String) -> Unit, onCopy: () -> Unit, onDone: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    var reveal by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) { onPauseOrDispose { reveal = false } }
    val field = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)
    val fill = GlassTextFieldDefaults.textFieldColors(backgroundColor = colors.onSurface.copy(alpha = .055f))
    GlassTextField(value = port, onValueChange = { if (it.length <= 5 && it.all { c -> c in '0'..'9' }) setPort(it) },
        label = "监听端口", modifier = field, enabled = enabled, singleLine = true, colors = fill,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
        insideMargin = DpSize(14.dp, 12.dp), cornerRadius = 15.dp)
    if (invalidPort) Text("端口范围为 1024 至 65535", color = colors.error, style = MiuixTheme.textStyles.footnote1,
        modifier = Modifier.padding(start = 20.dp))
    GlassTextField(value = token, onValueChange = setToken, label = "鉴权", modifier = field, singleLine = true,
        readOnly = !enabled, colors = fill, insideMargin = DpSize(14.dp, 12.dp), cornerRadius = 15.dp,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            Row {
                if (token.isNotBlank()) {
                    IconButton(onClick = { reveal = !reveal }, minWidth = 40.dp) {
                        CuIcon(if (reveal) CuSymbols.eyeOff else CuSymbols.eye, if (reveal) "隐藏令牌" else "显示令牌", size = 20.dp)
                    }
                    IconButton(onClick = onCopy, minWidth = 40.dp) { CuIcon(CuSymbols.copy, "复制令牌", size = 18.dp) }
                    if (enabled) IconButton(onClick = { setToken("") }, minWidth = 40.dp) { CuIcon(CuSymbols.cancel, "清空令牌", size = 18.dp) }
                }
            }
        })
    Text(if (failed) "请重新输入有效的 Bearer 令牌" else "使用 Bearer 令牌，留空时无需鉴权",
        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MiuixTheme.textStyles.footnote1,
        color = if (failed) colors.error else colors.onSurfaceVariantSummary)
}

@Composable
private fun ToolManagement(config: McpConfig, save: (McpConfig) -> Unit, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val dropdown = rememberCuGlassDropdownBackdrop()
    val scroll = MiuixScrollBehavior()
    val sections = remember {
        listOf("文件与目录" to McpCatalog.tools.take(11), "解析与处理" to McpCatalog.tools.slice(11..15),
            "应用" to McpCatalog.tools.drop(16))
    }
    Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
        CuSettingsPageScaffold("工具管理", scroll, Modifier.cuGlassDropdownBackdrop(dropdown),
            navigationIcon = { IconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回") } }) { padding ->
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize().settingsPageScroll(scroll),
                    contentPadding = padding, overscrollEffect = null) {
                    sections.forEach { (title, tools) ->
                        item { CuSmallTitle(title) }
                        item {
                            SettingsCard {
                                for (tool in tools) {
                                    val name = tool.name
                                    val rule = if (name in config.disabled) ruleLabels.lastIndex else config.overrides[name]?.let { it.ordinal + 1 } ?: 0
                                    CuGlassDropdownPreference(title = tool.title, items = ruleLabels, selectedIndex = rule,
                                        summary = if (name == "delete") "受保护目录和超限删除强制询问" else name,
                                        destructive = name == "delete", backdropHost = dropdown, onSelectedIndexChange = { index ->
                                            save(config.copy(disabled = if (index == ruleLabels.lastIndex) config.disabled + name else config.disabled - name,
                                                overrides = if (index in 1..Consent.entries.size) config.overrides + (name to Consent.entries[index - 1])
                                                    else config.overrides - name))
                                        })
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
                            Text(if (remaining >= 60) "同意 (%d:%02d)".format(remaining / 60, remaining % 60) else "同意 ($remaining)")
                        }
                    }
                }
            }
        }
    }
}
