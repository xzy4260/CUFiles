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
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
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
import androidx.compose.ui.text.font.FontFamily
import com.cufiles.core.SizeText
import com.cufiles.data.AppSettings
import com.cufiles.data.ftp.FtpConfig
import com.cufiles.data.ftp.FtpStatus
import com.cufiles.data.ftp.LocalFtp
import com.cufiles.ui.Motion
import com.cufiles.ui.ToolPageHost
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.glass.CuGlassMenuBackdropHost
import com.cufiles.ui.picker.LocalDirectoryPicker
import com.cufiles.ui.settings.CuSmallTitle
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.squircle.rememberSquircleShape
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
    ToolPageHost(child = Unit.takeIf { picking }, detail = {
        LocalDirectoryPicker(null, draft.path, onCancel = { picking = false }) {
            draft = draft.copy(path = it.path)
            picking = false
        }
    }) {
    Scaffold(Modifier.fillMaxSize(), containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
        GlassDialog(show = visible, backdrop = host?.backdrop, renderInRootScaffold = false, largeScreen = true,
            onDismissRequest = ::dismiss, onDismissFinished = { if (!visible) onDismiss() },
            maxWidth = 440.dp, cornerRadius = 26.dp, insideMargin = DpSize(18.dp, 18.dp), containerColor = colors.surfaceContainerHigh) {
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
                            FtpSettings(draft, port, host?.backdrop, { draft = it; error = null }, { port = it; error = null },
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
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            GlassDialogButton(onClick = ::dismiss, modifier = Modifier.weight(1f), minWidth = 0.dp,
                                cornerRadius = 14.dp) { Text("取消") }
                            GlassDialogButton(onClick = {
                                error = null
                                if (status.running) LocalFtp.stop(context)
                                else if (Build.VERSION.SDK_INT >= 37 && context.checkSelfPermission(LanPermission) != PackageManager.PERMISSION_GRANTED)
                                    permission.launch(LanPermission)
                                else LocalFtp.start(context)
                            }, enabled = ready && !status.busy && visible, modifier = Modifier.weight(1f), minWidth = 0.dp, cornerRadius = 14.dp,
                                colors = if (status.running) GlassDialogButtonDefaults.buttonColors(GlassDialogButtonRole.Destructive)
                                    else ButtonDefaults.buttonColors(color = colors.onSurface, contentColor = colors.surface),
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
}

@Composable
private fun Caption(value: String) = Text(value, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
    style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(horizontal = 4.dp))

@Composable
private fun FtpDashboard(status: FtpStatus, config: FtpConfig, ready: Boolean, settings: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    val dark = colors.background.luminance() < .5f
    val green = if (dark) Color(0xFF52DEB0) else Color(0xFF047857)
    val blue = if (dark) Color(0xFF7DBAFF) else Color(0xFF2264C5)
    val muted = colors.onSurfaceVariantSummary
    val line = colors.onSurface.copy(alpha = .10f)
    val accent by animateColorAsState(if (status.running) green else muted, Motion.stateChange(), label = "ftpState")
    var copied by remember(status.address) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1400); copied = false } }
    val seconds = status.seconds
    val duration = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    Row(Modifier.fillMaxWidth().padding(start = 3.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("本地 FTP", style = MiuixTheme.textStyles.title3, color = colors.onSurface, fontWeight = FontWeight.SemiBold)
        Row(Modifier.squircleClip(20.dp).background(accent.copy(alpha = .11f)).padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Box(Modifier.size(6.dp).squircleClip(3.dp).background(accent))
            Text(when {
                status.running -> "运行中"
                status.busy -> "正在启动"
                else -> "未启动"
            }, color = accent, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Medium)
        }
        Spacer(Modifier.weight(1f))
        GlassIconButton(onClick = { if (ready && !status.busy) settings() }, size = 40.dp,
            fill = colors.onSurface.copy(alpha = .06f), shadow = null, stroke = null) {
            CuIcon(MiuixIcons.Symbol.Settings, "FTP 设置", tint = colors.onSurface, size = 23.dp)
        }
    }
    val outline = Modifier.fillMaxWidth().border(1.dp, line, rememberSquircleShape(RoundedCornerShape(16.dp)))
    GlassCard(modifier = outline, cornerRadius = 16.dp, insideMargin = PaddingValues(0.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, end = 10.dp).animateContentSize(Motion.stateChange()),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("服务器地址", style = MiuixTheme.textStyles.footnote1, color = muted)
                Text(if (status.running) status.address else "启动后可在同一局域网访问",
                    style = MiuixTheme.textStyles.body1, color = colors.onSurface,
                    fontFamily = if (status.running) FontFamily.Monospace else FontFamily.Default,
                    fontWeight = FontWeight.Medium)
            }
            if (status.running) GlassIconButton(onClick = {
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("FTP", status.address))
                copied = true
            }, size = 40.dp, fill = Color.Transparent, shadow = null, stroke = null) {
                CuIcon(if (copied) CuSymbols.check else CuSymbols.copy, if (copied) "地址已复制" else "复制地址",
                    tint = if (copied) green else colors.onSurface, size = 20.dp)
            }
        }
        ServiceParticles(status.running, status.sentPerSecond > 0, status.receivedPerSecond > 0, blue, green)
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("${status.connections} 个连接", color = muted, style = MiuixTheme.textStyles.footnote1)
            Text(if (status.running) duration else "端口 ${config.port}", color = muted,
                fontFamily = FontFamily.Monospace, style = MiuixTheme.textStyles.footnote1)
        }
        HorizontalDivider(color = line)
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Speed(Modifier.weight(1f), "发送", blue, status.sentPerSecond, status.sent, seconds, upload = true)
            Spacer(Modifier.width(1.dp).fillMaxHeight().background(line))
            Speed(Modifier.weight(1f), "接收", green, status.receivedPerSecond, status.received, seconds, upload = false)
        }
    }
    GlassCard(modifier = outline, cornerRadius = 16.dp, insideMargin = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CuIcon(CuSymbols.folder, null, size = 21.dp, tint = muted)
            Column(Modifier.weight(1f)) {
                Text("共享目录", color = colors.onSurface, style = MiuixTheme.textStyles.body1)
                Text(config.path, color = colors.onSurfaceVariantSummary, maxLines = 2,
                    overflow = TextOverflow.MiddleEllipsis, style = MiuixTheme.textStyles.footnote1)
            }
            Text(config.access, color = colors.onSurface, style = MiuixTheme.textStyles.footnote1, fontWeight = FontWeight.Medium,
                modifier = Modifier.border(1.dp, line, rememberSquircleShape(RoundedCornerShape(8.dp)))
                    .padding(horizontal = 8.dp, vertical = 3.dp))
        }
        HorizontalDivider(Modifier.padding(vertical = 11.dp), color = line)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CuIcon(MiuixIcons.Symbol.Lock, null, size = 21.dp, tint = muted)
            Text(config.user.ifBlank { "匿名用户" }, modifier = Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, color = colors.onSurface, style = MiuixTheme.textStyles.body2)
            Text("${config.mode} · ${config.encoding}", color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
        }
    }
    Caption(if (status.running) "取消仅关闭面板，文件传输将继续。" else "FTP 使用明文传输，请在可信的局域网内使用。")
}

@Composable
private fun Speed(modifier: Modifier, label: String, color: Color, rate: Long, total: Long, seconds: Long, upload: Boolean) {
    var history by remember { mutableStateOf(List(16) { 0L }) }
    LaunchedEffect(seconds, total) {
        history = if (total == 0L) List(16) { 0L } else history.drop(1) + rate
    }
    val peak = (history.maxOrNull() ?: 0L).coerceAtLeast(1L)
    val latest by animateFloatAsState(rate.toFloat() / peak, Motion.stateChange(), label = "ftpSpeed")
    val path = remember { Path() }
    Column(modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            CuIcon(MiuixIcons.Symbol.ArrowDown, null, size = 16.dp, tint = color, rotation = if (upload) 180f else 0f)
            Text(label, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote1)
            Canvas(Modifier.padding(start = 6.dp).weight(1f).height(16.dp)) {
                val step = size.width / history.lastIndex
                path.reset()
                history.forEachIndexed { index, value ->
                    val ratio = if (index == history.lastIndex) latest.coerceIn(0f, 1f) else value.toFloat() / peak
                    val y = size.height * (.85f - ratio * .75f)
                    if (index == 0) path.moveTo(0f, y) else path.lineTo(step * index, y)
                }
                drawPath(path, color, alpha = if (peak > 1) .88f else .22f,
                    style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        Text("${SizeText.formatSize(rate)}/s", color = MiuixTheme.colorScheme.onSurface,
            style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
        Text("累计 ${SizeText.formatSize(total)}", color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.footnote2)
    }
}

/** The phase is read only while drawing. Traffic adds height to each side of the travelling wave. */
@Composable
internal fun ServiceParticles(running: Boolean, sending: Boolean, receiving: Boolean, blue: Color, green: Color) {
    val light = AppSettings.lightRendering
    val angle = if (light) null else rememberInfiniteTransition(label = "ftpParticles").animateFloat(
        0f, (2 * PI).toFloat(), infiniteRepeatable(tween(12500, easing = LinearEasing)), label = "phase")
    val live by animateFloatAsState(if (running) 1f else 0f, Motion.panelToggle(), label = "live")
    val send by animateFloatAsState(if (sending) 1f else 0f, Motion.panelToggle(), label = "send")
    val receive by animateFloatAsState(if (receiving) 1f else 0f, Motion.panelToggle(), label = "receive")
    val idle = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Canvas(Modifier.fillMaxWidth().padding(top = 6.dp).height(72.dp)) {
        val t = angle?.value ?: 0f
        val columns = (size.width / 5.dp.toPx()).toInt().coerceIn(32, 88)
        val radius = 1.22.dp.toPx()
        for (i in 0..columns) {
            val x = i.toFloat() / columns
            val active = send * (1f - x) + receive * x
            val tint = lerp(idle, lerp(blue, green, x), .23f + live * .77f)
            val amplitude = .125f + .055f * live + .09f * active
            for (j in 0..11) {
                val depth = j / 11f
                val wave = sin(x * 8.8f + depth * 2.9f - t) + .32f * sin(x * 14f - depth * 3.1f + t * 2f)
                val y = .32f + depth * .36f + amplitude * wave
                val bloom = .5f + .5f * sin(16f * x - t * 3f + depth)
                drawCircle(tint, radius * (.52f + depth * .43f + bloom * .25f),
                    Offset(x * size.width, y * size.height), alpha = .12f + depth * .49f + bloom * (.12f + live * .24f))
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun FtpSettings(config: FtpConfig, port: String, backdrop: LayerBackdrop?, change: (FtpConfig) -> Unit,
                        setPort: (String) -> Unit, browse: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    var reveal by remember { mutableStateOf(false) }
    val padding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
    GlassCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        ArrowPreference(title = "默认路径", summary = config.path, insideMargin = padding, onClick = browse,
            startAction = { CuIcon(CuSymbols.folder, null, tint = colors.onSurfaceVariantSummary) })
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
    val source = backdrop ?: rememberLayerBackdrop()
    val material = if (backdrop != null) 1f else 0f
    CuSmallTitle("传输模式", insideMargin = PaddingValues(start = 12.dp, top = 4.dp))
    GlassSegmentedTabRow(tabs = listOf("被动", "主动"), selectedIndex = if (config.passive) 0 else 1,
        onSelect = { change(config.copy(passive = it == 0)) }, backdrop = source, surfaceAlpha = material,
        height = 44.dp, modifier = Modifier.fillMaxWidth())
    CuSmallTitle("文件名编码", insideMargin = PaddingValues(start = 12.dp, top = 4.dp))
    GlassSegmentedTabRow(tabs = encodings, selectedIndex = encodings.indexOf(config.encoding).coerceAtLeast(0),
        onSelect = { change(config.copy(encoding = encodings[it])) }, backdrop = source, surfaceAlpha = material,
        height = 44.dp, modifier = Modifier.fillMaxWidth())
    GlassCard(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            SwitchPreference(checked = config.read, onCheckedChange = { change(config.copy(read = it)) }, title = "读取",
                modifier = Modifier.weight(1f), insideMargin = padding)
            SwitchPreference(checked = config.write, onCheckedChange = { change(config.copy(write = it)) }, title = "写入",
                modifier = Modifier.weight(1f), insideMargin = padding)
        }
    }
}
