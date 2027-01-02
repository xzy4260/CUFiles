package com.cufiles.ui.remote

import androidx.compose.animation.*
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.cufiles.data.remote.*
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.settings.CuSmallTitle
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
fun RemoteCredentialForm(handle: RemoteFormHandle, listState: LazyListState = rememberLazyListState(),
                         modifier: Modifier = Modifier, contentPadding: PaddingValues = PaddingValues(bottom = 8.dp),
                         onDismiss: () -> Unit = {}, onToast: (String) -> Unit = {}, onSaved: (RemoteConfig) -> Unit = { onDismiss() }) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val colors = MiuixTheme.colorScheme
    val entry = remember(handle) { Animatable(0f) }
    LaunchedEffect(handle) { entry.animateTo(1f, Motion.emphasized(620)) }
    fun stage(index: Int) = Modifier.graphicsLayer {
        val t = ((entry.value - index * .095f) / .52f).coerceIn(0f, 1f)
        alpha = t
        translationY = 20.dp.toPx() * (1f - t) * (1f - t)
    }
    var keyPicker by remember { mutableStateOf(false) }
    val onKey = rememberKeyImportAction(handle) { keyPicker = false }
    val config = handle.config
    val protocol = config.protocol
    val state = handle.state
    val expanded = state.advancedExpanded
    val web = config.dav != null || config.s3 != null
    var address by remember(handle) { mutableStateOf(config.serverAddress()) }
    var dirty by remember(handle) { mutableStateOf(false) }
    var port by remember(config.effectivePort) { mutableStateOf(config.effectivePort.toString()) }
    var timeout by remember(handle) { mutableStateOf((config.connectTimeoutMs / 1000).toString()) }
    var issue by remember { mutableStateOf<String?>(null) }
    fun applyAddress() {
        if (!dirty) return
        dirty = false
        val text = address.trim()
        val parsed = RemoteUrlParser.parse(text, protocol)
        if (text.isEmpty() && protocol == RemoteProtocol.S3) {
            handle.edit { setHost(""); setS3SecureEndpoint(true) }
        } else if (!parsed.hasHost || parsed.host.any { it.isWhitespace() } || parsed.warnings.any { "端口" in it } ||
            parsed.protocol?.let { it != protocol && !(it.supportsPassiveMode && protocol.supportsPassiveMode) } == true) {
            issue = "请填写有效的 ${protocol.displayName} 地址和端口"
            dirty = true
            return
        } else {
            handle.edit {
                if (protocol == RemoteProtocol.S3) setS3EndpointValue(if ("://" in text) text else "https://$text")
                else {
                    if (protocol == RemoteProtocol.WEBDAV) {
                        setDavBase("")
                    }
                    onAddressChanged(text)
                    commitAddress()
                }
            }
        }
        port = handle.config.effectivePort.toString()
        address = handle.config.serverAddress()
        issue = null
    }
    fun ready(test: Boolean): Boolean {
        focus.clearFocus(force = true)
        applyAddress()
        if (dirty) return false
        if (!web) port.toIntOrNull()?.takeIf { it in 1..65535 }?.let { handle.edit { setPort(it) } }
        issue = when {
            !web && port.toIntOrNull() !in 1..65535 -> "端口范围为 1 至 65535"
            timeout.toIntOrNull() !in 1..120 -> "连接超时范围为 1 至 120 秒"
            handle.unsupportedReason != null -> handle.unsupportedReason
            !test && !handle.canSave -> "请填写" + handle.missingFields.joinToString("、")
            test && handle.config.host.isBlank() && handle.config.s3 == null -> "请填写服务器地址"
            else -> null
        }
        return issue == null
    }
    LifecycleResumeEffect(handle) { onPauseOrDispose { handle.edit { hideSecrets() } } }
    Column(modifier) {
        LazyColumn(Modifier.fillMaxWidth().weight(1f).overScrollVertical(), state = listState,
            contentPadding = contentPadding, overscrollEffect = null) {
            item("protocol") { ProtocolHero(config, stage(0)) { entry.value } }
            item("server") {
                Column(stage(1)) {
                    CuSmallTitle(if (config.s3 != null) "存储桶" else "连接")
                    RemoteFormCard {
                        RemoteFormRow(when (protocol) {
                            RemoteProtocol.WEBDAV -> "WebDAV 地址"
                            RemoteProtocol.S3 -> "服务地址（AWS 可留空）"
                            else -> "服务器地址"
                        }, address, { address = it; dirty = true; issue = null },
                            hint = if (config.dav != null) "https://dav.example.com/files/" else protocol.hostHint,
                            keyboardType = KeyboardType.Uri, onFocusLost = ::applyAddress)
                        if (!web) RemoteFormRow("端口", port, { raw ->
                            if (raw.length <= 5 && raw.all(Char::isDigit)) {
                                port = raw
                                issue = null
                            }
                        }, keyboardType = KeyboardType.Number, onFocusLost = {
                            port.toIntOrNull()?.takeIf { it in 1..65535 }?.let { handle.edit { setPort(it) } }
                        })
                        if (config.ftp != null) FtpEncryptionRow(handle)
                        if (config.s3 != null) {
                            RemoteFormRow("Bucket", config.bucket, { handle.edit { setS3Bucket(it) } })
                            var region by remember { mutableStateOf(config.region) }
                            RemoteFormRow("区域", region, { region = it; handle.edit { setS3Region(it) } })
                        }
                    }
                }
            }
            item("credentials") {
                Column(stage(2)) {
                    CuSmallTitle(if (protocol == RemoteProtocol.S3) "访问密钥" else "身份验证")
                    RemoteFormCard {
                        when (protocol) {
                            RemoteProtocol.SFTP -> SftpIdentity(handle) { keyPicker = true }
                            RemoteProtocol.WEBDAV -> DavIdentity(handle)
                            RemoteProtocol.S3 -> S3Identity(handle)
                            RemoteProtocol.SMB -> {
                                RemoteFormRow("域（可选）", config.domain, { handle.edit { setSmbDomain(it) } })
                                UsernameRow(handle)
                                PasswordRow(handle)
                            }
                            RemoteProtocol.FTP, RemoteProtocol.FTPS -> {
                                UsernameRow(handle, "anonymous")
                                PasswordRow(handle)
                            }
                            RemoteProtocol.ONEDRIVE -> Unit
                        }
                    }
                }
            }
            if (config.smb != null) item("share") {
                CuSmallTitle("共享")
                RemoteFormCard { SmbShare(handle) }
            }
            item("location") {
                Column(stage(3)) {
                    CuSmallTitle("位置与显示")
                    RemoteFormCard {
                        RemoteFormRow(if (config.s3 != null) "前缀" else "初始路径", config.rootDir,
                            { handle.edit { setStartDir(it) } }, keyboardType = KeyboardType.Uri)
                        RemoteFormRow("显示名称（可选）", config.remark, { handle.edit { setRemark(it) } }, imeAction = ImeAction.Done)
                        RemoteFormSwitchRow("在侧栏隐藏地址", config.hidesAddressInSidebar) { handle.edit { setHideAddressInSidebar(it) } }
                    }
                }
            }
            item("advanced") {
                RemoteFormCard(stage(4)) {
                    RemoteFormActionRow("高级设置", symbol = CuSymbols.chevronForward, symbolRotation = if (expanded) 90f else 0f) {
                        focus.clearFocus()
                        handle.edit { toggleAdvanced() }
                    }
                    AnimatedVisibility(expanded, enter = fadeIn(Motion.fade()) + expandVertically(Motion.panelToggle()),
                        exit = fadeOut(Motion.fade()) + shrinkVertically(Motion.panelToggle())) {
                        Column {
                            when (protocol) {
                                RemoteProtocol.FTP, RemoteProtocol.FTPS -> FtpOptions(handle)
                                RemoteProtocol.SMB -> SmbOptions(handle)
                                RemoteProtocol.SFTP -> EncodingRow(config.sftp!!.encoding) { handle.edit { setSftpEncoding(it) } }
                                RemoteProtocol.S3 -> S3Options(handle)
                                RemoteProtocol.WEBDAV -> if (config.isSecure) CertificateRow(config.acceptInvalidCert) {
                                    handle.edit { setDavAcceptInvalidCert(it) }
                                }
                                RemoteProtocol.ONEDRIVE -> Unit
                            }
                            RemoteFormSwitchRow("只读访问", !config.allowsWrites) { handle.edit { setReadOnly(it) } }
                            RemoteFormRow("连接超时（秒）", timeout, { raw ->
                                if (raw.length <= 3 && raw.all(Char::isDigit)) {
                                    timeout = raw
                                    raw.toIntOrNull()?.let { handle.edit { setConnectTimeoutSeconds(it) } }
                                }
                            }, keyboardType = KeyboardType.Number, imeAction = ImeAction.Done)
                        }
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(colors.background).then(stage(4))) {
            issue?.let { RemoteFormNote(it, isWarning = true) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val testing = handle.probeReport?.running == true
                GlassDialogButton(onClick = { if (ready(true)) handle.testConnection(scope, context, null) },
                    enabled = !testing, minWidth = 0.dp, modifier = Modifier.weight(1.35f), insideMargin = PaddingValues(10.dp)) {
                    Text(if (testing) "测试中…" else "测试连接", style = MiuixTheme.textStyles.button)
                }
                GlassDialogButton(onClick = onDismiss, minWidth = 0.dp, modifier = Modifier.weight(1f), insideMargin = PaddingValues(10.dp)) {
                    Text("取消", style = MiuixTheme.textStyles.button)
                }
                GlassDialogButton(onClick = {
                    if (ready(false)) {
                        handle.save(onSaved)
                        state.saveError?.let { issue = it; onToast(it) }
                    }
                }, enabled = !testing, role = GlassDialogButtonRole.Primary, minWidth = 0.dp, modifier = Modifier.weight(1.35f),
                    insideMargin = PaddingValues(10.dp)) { Text("保存", color = colors.onPrimary, style = MiuixTheme.textStyles.button) }
            }
        }
    }
    RemoteProbeDialog(handle.probeReport, handle::dismissTest, liveReport = { handle.probeReport })
    KeyFilePickerDialog(visible = keyPicker, onPicked = onKey, onDismiss = { keyPicker = false })
}

private fun RemoteConfig.serverAddress(): String {
    if (host.isEmpty()) return ""
    val address = if (':' in host) "[$host]" else host
    if (dav == null && s3 == null) return address
    val portText = if (effectivePort == (if (isSecure) 443 else 80)) "" else ":$effectivePort"
    return "$scheme://$address$portText$basePath"
}

@Composable
internal fun UsernameRow(handle: RemoteFormHandle, hint: String = "") {
    RemoteFormRow("用户名", handle.config.user, { handle.edit { if (config.smb != null) setSmbUser(it) else setUser(it) } }, hint = hint)
}

@Composable
internal fun PasswordRow(handle: RemoteFormHandle) = SecretField(handle, "密码", RemoteFormState.SECRET_PASSWORD,
    handle.credentials.password) { setPassword(it) }

@Composable
internal fun SecretField(handle: RemoteFormHandle, label: String, key: String, value: String, update: RemoteFormState.(String) -> Unit) {
    handle.revision
    RemoteFormSecretRow(label, value, handle.state.isSecretVisible(key), { handle.edit { toggleSecretVisible(key) } },
        { handle.edit { update(it) } }, onClear = { handle.edit { update("") } })
}

@Composable
private fun ProtocolHero(config: RemoteConfig, modifier: Modifier, progress: () -> Float) {
    val protocol = config.protocol
    val colors = MiuixTheme.colorScheme
    val accent by animateColorAsState(protocolColor(protocol), Motion.stateChange(), label = "networkColor")
    val hint = when (protocol) {
        RemoteProtocol.FTP -> "文件传输 · 未加密"
        RemoteProtocol.FTPS -> if (config.forcesImplicitTlsPort) "隐式 TLS" else "显式 TLS"
        RemoteProtocol.SFTP -> "SSH 安全文件传输"
        RemoteProtocol.SMB -> "Windows 共享与 NAS"
        RemoteProtocol.WEBDAV -> "通过 HTTP 或 HTTPS 访问文件"
        RemoteProtocol.S3 -> "Amazon S3 与兼容对象存储"
        RemoteProtocol.ONEDRIVE -> "Microsoft 云存储"
    }
    Box(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).squircleClip(26.dp)
        .background(Brush.horizontalGradient(listOf(accent.copy(.15f), accent.copy(.045f))))) {
        Canvas(Modifier.matchParentSize()) {
            val t = progress().coerceIn(0f, 1f)
            val center = Offset(size.width + 18.dp.toPx(), size.height * .66f)
            repeat(6) { i ->
                val radius = (26 + 17 * i).dp.toPx() * (.35f + t * .65f)
                drawCircle(accent.copy(.19f - .024f * i), radius, center, style = Stroke(1.dp.toPx()))
                val angle = 2.65f + i * .29f + (t - 1f) * 2.2f
                val point = center + Offset(kotlin.math.cos(angle), kotlin.math.sin(angle)) * radius
                if (i % 2 == 0) drawCircle(accent.copy(.6f), 2.5.dp.toPx(), point)
            }
        }
        Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(54.dp).graphicsLayer {
                scaleX = .68f + progress() * .32f; scaleY = scaleX; rotationZ = (progress() - 1) * 12f
            }.squircleClip(18.dp).background(Brush.linearGradient(listOf(accent.copy(.72f), accent))),
                contentAlignment = Alignment.Center) { StorageIcon(protocolSymbol(protocol), 30.dp, Color.White) }
            Column(Modifier.weight(1f)) {
                Text(protocol.displayName, style = MiuixTheme.textStyles.title3)
                AnimatedContent(hint, label = "connectionMode") { detail ->
                    Text(detail, style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
