package com.cufiles.ui.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.core.SizeText
import com.cufiles.data.ftp.FtpConfig
import com.cufiles.data.ftp.FtpStatus
import com.cufiles.data.ftp.LocalFtp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.glass.CuGlassMenuBackdropHost
import com.cufiles.ui.picker.LocalDirectoryPicker
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

private const val LanPermission = "android.permission.ACCESS_LOCAL_NETWORK"
private val encodings = listOf("UTF-8", "GBK", "Big5")

@Composable
internal fun LocalFtpPanel(host: CuGlassMenuBackdropHost?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    val status by LocalFtp.status.collectAsState()
    var config by remember { mutableStateOf(FtpConfig(LocalFtp.defaultPath)) }
    var draft by remember { mutableStateOf(config) }
    var port by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(true) }
    var settings by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) LocalFtp.start(context) else error = "请授予本地网络权限后重试"
    }
    LaunchedEffect(Unit) {
        try { config = withContext(Dispatchers.IO) { LocalFtp.load(context) } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.message }
        ready = true
    }
    if (picking) {
        LocalDirectoryPicker(null, draft.path, onCancel = { picking = false }) {
            draft = draft.copy(path = it.path)
            picking = false
        }
        return
    }
    DisposableEffect(host) {
        val token = Any()
        host?.request(token)
        onDispose { host?.release(token) }
    }
    fun dismiss() {
        if (saving) return
        focus.clearFocus(force = true)
        if (settings) { settings = false; error = null } else visible = false
    }
    fun save() {
        if (saving) return
        focus.clearFocus(force = true)
        val next = draft.copy(user = draft.user.trim(), port = port.toIntOrNull() ?: 0)
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { LocalFtp.save(context, next) }
                config = next
                error = null
                settings = false
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message ?: "保存失败" }
            finally { saving = false }
        }
    }
    Scaffold(Modifier.fillMaxSize(), containerColor = Color.Transparent) {
        GlassDialog(show = visible, backdrop = host?.backdrop, renderInRootScaffold = false, largeScreen = true,
            onDismissRequest = ::dismiss, onDismissFinished = { if (!visible) onDismiss() },
            insideMargin = DpSize(18.dp, 18.dp), containerColor = colors.surfaceContainerHigh) {
            AnimatedContent(settings, transitionSpec = {
                val direction = if (targetState) 1 else -1
                (slideInHorizontally(Motion.panelToggle()) { direction * it / 3 } + fadeIn(Motion.stateChange())) togetherWith
                    (slideOutHorizontally(Motion.panelToggle()) { -direction * it / 3 } + fadeOut(Motion.stateChange()))
            }, label = "ftpSettings") { editing ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (editing) {
                        Column(Modifier.weight(1f, fill = false).fillMaxWidth().overScrollVertical()
                            .verticalScroll(rememberScrollState(), overscrollEffect = null),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("FTP 设置", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface, modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 3.dp))
                            FtpSettings(draft, port, { draft = it; error = null }, { port = it; error = null },
                                browse = { focus.clearFocus(force = true); picking = true })
                            if (status.running) Caption("服务正在运行，保存的配置将在下次启动时生效。")
                        }
                        error?.let { Text(it, color = colors.error) }
                        ToolActions(if (saving) "保存中…" else "保存", !saving, ::dismiss, ::save)
                    } else {
                        Column(Modifier.weight(1f, fill = false).fillMaxWidth().overScrollVertical()
                            .verticalScroll(rememberScrollState(), overscrollEffect = null),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            FtpDashboard(status, status.config ?: config, ready,
                                settings = {
                                    draft = config
                                    port = config.port.toString()
                                    error = null
                                    settings = true
                                })
                            (error ?: status.error)?.let { Text(it, color = colors.error, style = MiuixTheme.textStyles.body2) }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            GlassDialogButton(onClick = ::dismiss, modifier = Modifier.weight(1f), minWidth = 0.dp) { Text("取消") }
                            GlassDialogButton(onClick = {
                                error = null
                                if (status.running) LocalFtp.stop(context)
                                else if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(LanPermission) != PackageManager.PERMISSION_GRANTED)
                                    permission.launch(LanPermission)
                                else LocalFtp.start(context)
                            }, enabled = ready && !status.busy && visible, modifier = Modifier.weight(1f), minWidth = 0.dp,
                                role = if (status.running) GlassDialogButtonRole.Destructive else GlassDialogButtonRole.Primary) {
                                Text(if (status.running) "停止" else if (status.busy) "启动中…" else "启动")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Caption(value: String) = Text(value, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(horizontal = 4.dp))

@Composable
private fun FtpDashboard(status: FtpStatus, config: FtpConfig, ready: Boolean, settings: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    val dark = colors.background.luminance() < .5f
    val green = if (dark) Color(0xFF3FE5AD) else Color(0xFF008962)
    val blue = if (dark) Color(0xFF72B4FF) else Color(0xFF176DE4)
    val accent by animateColorAsState(if (status.running) green else blue, Motion.stateChange(), label = "ftpState")
    var copied by remember(status.address) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1400); copied = false } }
    val seconds = status.seconds
    val duration = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    Row(Modifier.fillMaxWidth().padding(start = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)) {
        Box(Modifier.size(46.dp).squircleClip(15.dp).background(Brush.linearGradient(
            listOf(if (status.running) Color(0xFF05BA9F) else Color(0xFF318FFF), Color(0xFF6359F6)))), contentAlignment = Alignment.Center) {
            CuIcon(MiuixIcons.Symbol.Router, null, tint = Color.White, size = 28.dp)
        }
        Column(Modifier.weight(1f)) {
            Text("本地 FTP", style = MiuixTheme.textStyles.title3, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(7.dp).squircleClip(4.dp).background(if (status.running) green else colors.onSurfaceVariantSummary))
                Text(when {
                    status.running -> "运行中 · ${status.connections} 个连接"
                    status.busy -> "正在启动"
                    else -> "未启动"
                }, color = if (status.running) green else colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
            }
        }
        IconButton(enabled = ready && !status.busy, onClick = settings) {
            CuIcon(MiuixIcons.Symbol.Settings, "FTP 设置", tint = colors.onSurface, size = 23.dp)
        }
    }
    Column(Modifier.fillMaxWidth().squircleClip(20.dp).background(Brush.linearGradient(listOf(
        accent.copy(alpha = if (dark) .20f else .13f), blue.copy(alpha = .075f)))).padding(14.dp)
        .animateContentSize(Motion.stateChange()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("服务器地址", style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
            Text(if (status.running) duration else "端口 ${config.port}", color = accent, style = MiuixTheme.textStyles.footnote1)
        }
        if (status.running) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (copied) "地址已复制" else status.address, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface, modifier = Modifier.weight(1f), maxLines = 2)
                IconButton(minWidth = 36.dp, minHeight = 36.dp, onClick = {
                    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FTP", status.address))
                    copied = true
                }) { CuIcon(CuSymbols.copy, "复制地址", tint = accent, size = 20.dp) }
            }
        } else Text("启动后可在同一局域网访问", color = colors.onSurface, style = MiuixTheme.textStyles.body1)
        HorizontalDivider(color = colors.onSurface.copy(alpha = .08f))
        Row(Modifier.fillMaxWidth().padding(top = 3.dp)) {
            Speed(Modifier.weight(1f), "发送", MiuixIcons.Symbol.UploadCloud, blue, status.sentPerSecond, status.sent, seconds)
            Speed(Modifier.weight(1f), "接收", MiuixIcons.Symbol.CloudDownload, green, status.receivedPerSecond, status.received, seconds)
        }
    }
    GlassCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp, insideMargin = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CuIcon(CuSymbols.folderFill, null, size = 22.dp, tint = Color(0xFFFFAA22))
            Column(Modifier.weight(1f)) {
                Text("共享目录", color = colors.onSurface, style = MiuixTheme.textStyles.body1)
                Text(config.path, color = colors.onSurfaceVariantSummary, maxLines = 2,
                    overflow = TextOverflow.MiddleEllipsis, style = MiuixTheme.textStyles.footnote1)
            }
            Text(config.access, color = accent, style = MiuixTheme.textStyles.body2, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CuIcon(MiuixIcons.Symbol.PrivacySecurity, null, size = 22.dp, tint = accent)
            Text(config.user.ifBlank { "匿名用户" }, modifier = Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = colors.onSurface, style = MiuixTheme.textStyles.body2)
            Text("${config.mode} · ${config.encoding}", color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
        }
    }
    Caption(if (status.running) "取消仅关闭面板，文件传输将继续。" else "FTP 使用明文传输，请在可信的局域网内使用。")
}

@Composable
private fun Speed(modifier: Modifier, label: String, icon: VariableSymbol, color: Color, rate: Long, total: Long, seconds: Long) {
    var history by remember { mutableStateOf(List(12) { 0L }) }
    LaunchedEffect(seconds, total) {
        history = if (total == 0L) List(12) { 0L } else history.drop(1) + rate
    }
    val peak = (history.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val latest by animateFloatAsState(rate.toFloat() / peak, Motion.stateChange(), label = "ftpSpeed")
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            CuIcon(icon, null, size = 17.dp, tint = color)
            Text(label, color = color, style = MiuixTheme.textStyles.footnote1)
            Canvas(Modifier.padding(start = 5.dp).width(54.dp).height(16.dp)) {
                val step = size.width / history.size
                history.forEachIndexed { index, value ->
                    val ratio = if (index == history.lastIndex) latest.coerceIn(0f, 1f) else value.toFloat() / peak
                    val x = step * (index + .5f)
                    drawLine(color.copy(alpha = if (value > 0) .9f else .22f), Offset(x, size.height - 2.dp.toPx()),
                        Offset(x, (size.height - 3.dp.toPx()) * (1f - ratio) + 1.dp.toPx()),
                        strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }
        Text("${SizeText.formatSize(rate)}/s", color = MiuixTheme.colorScheme.onSurface, fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text("累计 ${SizeText.formatSize(total)}", color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote2)
    }
}

@Suppress("DEPRECATION")
@Composable
private fun FtpSettings(config: FtpConfig, port: String, change: (FtpConfig) -> Unit,
                        setPort: (String) -> Unit, browse: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    var reveal by remember { mutableStateOf(false) }
    val padding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
    GlassCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        ArrowPreference(title = "默认路径", summary = config.path, insideMargin = padding, onClick = browse,
            startAction = { CuIcon(CuSymbols.folderFill, null, tint = Color(0xFFFFAA22)) })
    }
    GlassTextField(value = config.user, onValueChange = { change(config.copy(user = it)) },
        label = "用户（可空）", singleLine = true, insideMargin = DpSize(14.dp, 12.dp), modifier = Modifier.fillMaxWidth())
    GlassTextField(value = config.password, onValueChange = { change(config.copy(password = it)) },
        label = "密码（可空）", singleLine = true, modifier = Modifier.fillMaxWidth(), insideMargin = DpSize(14.dp, 12.dp),
        visualTransformation = if (reveal) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        trailingIcon = { IconButton(onClick = { reveal = !reveal }) {
            CuIcon(CuSymbols.eye, if (reveal) "隐藏密码" else "显示密码", tint = if (reveal) colors.primary else colors.onSurfaceVariantSummary)
        } })
    GlassTextField(value = port, onValueChange = { if (it.length <= 5 && it.all(Char::isDigit)) setPort(it) },
        label = "端口", singleLine = true, insideMargin = DpSize(14.dp, 12.dp), modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    Caption("传输模式")
    TabRowWithContour(tabs = listOf("被动", "主动"), selectedTabIndex = if (config.passive) 0 else 1,
        onTabSelected = { change(config.copy(passive = it == 0)) }, minWidth = 1.dp, height = 40.dp, modifier = Modifier.fillMaxWidth())
    Caption("文件名编码")
    TabRowWithContour(tabs = encodings, selectedTabIndex = encodings.indexOf(config.encoding).coerceAtLeast(0),
        onTabSelected = { change(config.copy(encoding = encodings[it])) }, minWidth = 1.dp, height = 40.dp, modifier = Modifier.fillMaxWidth())
    GlassCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SwitchPreference(checked = config.read, onCheckedChange = { change(config.copy(read = it)) }, title = "读取",
                modifier = Modifier.weight(1f), insideMargin = padding)
            SwitchPreference(checked = config.write, onCheckedChange = { change(config.copy(write = it)) }, title = "写入",
                modifier = Modifier.weight(1f), insideMargin = padding)
        }
    }
}
