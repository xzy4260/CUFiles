package com.cufiles.ui.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.ArchivePasswords
import com.cufiles.data.ArchiveReader
import com.cufiles.data.FileEntry
import com.cufiles.data.PackRequest
import com.cufiles.data.PackingFormat
import com.cufiles.data.PackingLevel
import com.cufiles.ui.components.CuTransferDetailContent
import com.cufiles.ui.components.TransferDetailSnapshot
import com.cufiles.ui.glass.CuGlassDialog
import com.cufiles.ui.glass.CuGlassDropdownPreference
import com.cufiles.ui.glass.CuGlassDropdownBackdrop
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.CheckboxDefaults
import top.yukonga.miuix.kmp.basic.SwitchDefaults
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TextFieldDefaults
import top.yukonga.miuix.kmp.preference.CheckboxPreference
import top.yukonga.miuix.kmp.preference.CheckboxLocation
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/** 密码只存在于非持久化输入状态与已验证的内存会话中。 */
internal class ArchivePrompt(private val scope: CoroutineScope) {
    class Question(val path: String, val cancel: (() -> Unit)?, val resume: () -> Unit)
    var question by mutableStateOf<Question?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var checking: Job? = null
    private val reader = ArchiveReader()

    fun beforeCopy(path: String, resume: () -> Unit) {
        val ref = ArchivePaths.parse(path) ?: return resume()
        scope.launch {
            if (withContext(Dispatchers.IO) { reader.needsPassword(ref.archivePath) }) ask(ref.archivePath, null, resume)
            else resume()
        }
    }

    fun ask(path: String, onCancel: (() -> Unit)?, resume: () -> Unit) {
        checking?.cancel()
        busy = false
        error = null
        question = Question(path, onCancel, resume)
    }

    fun dismiss() {
        val old = question ?: return
        question = null
        checking?.cancel()
        busy = false
        old.cancel?.invoke()
    }

    fun submit(value: String) {
        val pending = question ?: return
        if (value.isEmpty() || busy) return
        busy = true
        error = null
        checking = scope.launch {
            val result = withContext(Dispatchers.IO) {
                val secret = value.toCharArray()
                try { ArchivePasswords.unlock(pending.path, secret) } finally { secret.fill('\u0000') }
            }
            if (question !== pending) return@launch
            busy = false
            if (result.isSuccess) {
                question = null
                pending.resume()
            } else error = "密码不正确或压缩包已改变，请重试"
        }
    }
}

@Composable
internal fun ArchivePasswordDialog(prompt: ArchivePrompt) {
    val current = prompt.question
    var held by remember { mutableStateOf<ArchivePrompt.Question?>(null) }
    SideEffect { if (current != null) held = current }
    val shown = current ?: held ?: return
    var value by remember(shown) { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    fun dismiss() { value = ""; keyboard?.hide(); prompt.dismiss() }
    CuGlassDialog(
        show = current != null,
        title = "输入压缩包密码",
        summary = File(shown.path).name,
        onDismissRequest = ::dismiss,
        onDismissFinished = { if (prompt.question == null) held = null },
    ) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            PasswordField(value, "密码", !prompt.busy) { value = it }
            prompt.error?.let { Text(it, color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.footnote1) }
            Text("密码仅在本次使用期间保留", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = ::dismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                Button(
                    enabled = value.isNotEmpty() && !prompt.busy,
                    onClick = { keyboard?.hide(); prompt.submit(value); value = "" },
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColorsPrimary(),
                ) { Text(if (prompt.busy) "正在验证" else "确定") }
            }
        }
    }
}

internal class PackingDraft(
    val slot: Slot,
    val entries: List<FileEntry>,
    val source: FileLocation.LocalPath,
    val other: FileLocation,
) {
    var name by mutableStateOf(if (source.path == com.cufiles.data.StoragePaths.PRIMARY) "内部存储" else File(source.path).name.ifBlank { "归档" })
    var format by mutableStateOf(PackingFormat.ZIP)
    var level by mutableStateOf(PackingLevel.NORMAL)
    var remove by mutableStateOf(false)
    var hideNames by mutableStateOf(false)
    var toOther by mutableStateOf(false)
    var taskId by mutableStateOf<Long?>(null)
    val allowOther = other is FileLocation.LocalPath && !ArchivePaths.isArchiveLocation(other)
    val formats = PackingFormat.entries.filter { !it.single || entries.singleOrNull()?.isDirectory == false }
    fun request(): PackRequest {
        val folder = if (toOther) other else source
        require(folder is FileLocation.LocalPath && !ArchivePaths.isArchiveLocation(folder)) { "请选择可写的本地目录" }
        return PackRequest(entries.map { File(it.path) }, File(folder.path, format.fileName(name)), format, level, remove,
            hideNames = format.canHideNames && hideNames)
    }
}

@Composable
private fun PasswordField(value: String, label: String, enabled: Boolean, onChange: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    val focus = LocalFocusManager.current
    TextField(
        value = value, onValueChange = onChange, enabled = enabled,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        label = label, useLabelAsPlaceholder = true, insideMargin = DpSize(16.dp, 14.dp),
        colors = TextFieldDefaults.textFieldColors(backgroundColor = colors.surfaceContainer, labelColor = colors.onSurfaceVariantSummary),
        textStyle = MiuixTheme.textStyles.body1.copy(color = colors.onSurface), singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        visualTransformation = PasswordVisualTransformation(),
    )
}

/** 删除、压缩都在当前面板内换下方的内容，避免弹窗先退场再入场。 */
@Composable
private fun TaskBodyTransition(running: Boolean, content: @Composable (Boolean) -> Unit) {
    AnimatedContent(
        targetState = running,
        transitionSpec = {
            (fadeIn(tween(215, 95)) + slideInVertically(tween(330)) { it / 6 }) togetherWith
                (fadeOut(tween(140)) + slideOutVertically(tween(220)) { -it / 8 })
        }, label = "operationTaskBody",
    ) { task -> content(task) }
}

@Composable
internal fun DeleteBody(
    target: FileEntry, selection: List<FileEntry>?, slotLabel: String, snapshot: TransferDetailSnapshot?,
    dismiss: () -> Unit, confirm: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val running = snapshot != null
    val latest by rememberUpdatedState(snapshot)
    val title = if (selection == null) target.name else "已选 ${selection.size} 项"
    val morph by animateFloatAsState(if (running) 1f else 0f, tween(330), label = "deletionMorph")
    val style = MiuixTheme.textStyles.body1.copy(color = colors.onSurface, fontSize = (16 + 2 * morph).sp)
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = remember(title, textMeasurer, density) {
        with(density) { textMeasurer.measure(title, style.copy(fontSize = 18.sp), maxLines = 1).size.width.toDp() }
    }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().animateContentSize(tween(330))) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val offset = ((maxWidth - width - 2.dp) / 2).coerceAtLeast(0.dp) * morph
            Text(title, style = style, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(start = offset, bottom = 8.dp))
        }
        TaskBodyTransition(running) { task ->
            if (task) {
                latest?.let { CuTransferDetailContent(it, hasPackingHeader = true) }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    if (selection != null) {
                        Text(selection.take(3).joinToString("、") { it.name } + if (selection.size > 3) " 等" else "",
                            style = MiuixTheme.textStyles.body2, color = colors.onSurfaceVariantSummary,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 8.dp))
                    }
                    val warning = when {
                        selection == null && target.isSymlink -> "仅删除链接，保留目标内容"
                        (selection ?: listOf(target)).any { it.isDirectory && !it.isSymlink } -> "将删除文件夹及其全部内容"
                        else -> "将删除所选文件"
                    }
                    Text("$slotLabel · $warning，无法撤销", style = MiuixTheme.textStyles.footnote1, color = colors.error)
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = dismiss, modifier = Modifier.weight(1f)) { Text("取消") }
                        Button(onClick = confirm, enabled = !running, modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(color = colors.error, contentColor = colors.onError)) { Text("删除") }
                    }
                }
            }
        }
    }
}

/** 输入和任务共用同一个 sheet、文件名文本节点和目标路径。确认时只替换其下方的选项。 */
@Composable
internal fun PackingBody(draft: PackingDraft, state: FileContextMenuState, snapshot: TransferDetailSnapshot?) {
    val colors = MiuixTheme.colorScheme
    val running = snapshot != null
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var secret by remember(draft) { mutableStateOf("") }
    var error by remember(draft) { mutableStateOf<String?>(null) }
    // 格式列表会超过底部面板的上边界，和面板共享整页的背景采样范围。
    val sheetHost = LocalCuGlassMenuBackdropHost.current
    val backdrop = remember(sheetHost) { sheetHost?.let { CuGlassDropdownBackdrop(it.backdrop) } }
    val morph by animateFloatAsState(if (running) 1f else 0f, tween(330), label = "packingMorph")
    val padding by animateDpAsState(if (running) 2.dp else 14.dp, tween(330), label = "packingNamePadding")
    val fill by animateColorAsState(colors.surfaceContainer.copy(alpha = if (running) 0f else 1f), tween(300), label = "packingField")
    val latest by rememberUpdatedState(snapshot)
    val measure = rememberTextMeasurer()
    val nameStyle = MiuixTheme.textStyles.body1.copy(color = colors.onSurface, fontSize = (16f + 2f * morph).sp)
    val density = LocalDensity.current
    val nameWidth = remember(draft.name, measure, density) {
        with(density) { measure.measure(draft.name, nameStyle.copy(fontSize = 18.sp), maxLines = 1).size.width.toDp() }
    }
    val suffix = draft.format.suffix.takeUnless { draft.name.endsWith(it, true) }.orEmpty()
    val suffixWidth = remember(suffix, measure, density) {
        with(density) { measure.measure(suffix, nameStyle.copy(fontSize = 18.sp), maxLines = 1).size.width.toDp() }
    }
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().animateContentSize(tween(330))) {
        AnimatedVisibility(!running) {
            Text("文件名", style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary, modifier = Modifier.padding(bottom = 5.dp))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 输入框两边同时收拢，扩展名向文件名靠拢，两个文本节点全程保留。
            val inset = ((maxWidth - nameWidth - suffixWidth - 8.dp) / 2).coerceAtLeast(0.dp) * morph
            TextField(
                value = draft.name, onValueChange = { draft.name = it; error = null },
                modifier = Modifier.fillMaxWidth().padding(horizontal = inset).semantics { contentDescription = "压缩文件名" },
                textStyle = nameStyle, label = "压缩文件名", useLabelAsPlaceholder = true,
                colors = TextFieldDefaults.textFieldColors(backgroundColor = fill, labelColor = colors.onSurfaceVariantSummary),
                insideMargin = DpSize(padding, padding), readOnly = running, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
                trailingIcon = if (suffix.isEmpty()) null else {
                    { Text(suffix, color = colors.primary, style = nameStyle, modifier = Modifier.padding(end = padding)) }
                },
            )
        }
        val folder = if (draft.toOther) draft.other else draft.source
        Text(parentPathOf(folder), color = colors.onSurfaceVariantSummary, style = MiuixTheme.textStyles.footnote2,
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        TaskBodyTransition(running) { task ->
            if (task) {
                latest?.let { CuTransferDetailContent(snapshot = it, hasPackingHeader = true) }
            } else {
                Column(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().heightIn(max = (height - 300.dp).coerceAtLeast(100.dp)).verticalScroll(rememberScrollState())) {
                        CuGlassDropdownPreference(
                            title = "压缩格式", backdropHost = backdrop,
                            items = draft.formats.map { it.label }, selectedIndex = draft.formats.indexOf(draft.format),
                            summary = when (draft.format) {
                                PackingFormat.RAR -> "存储模式，保留原始体积"
                                PackingFormat.ISO -> "创建 ISO 9660 数据镜像"
                                else -> null
                            },
                            onSelectedIndexChange = { n ->
                                val old = draft.format
                                if (old != draft.formats[n] && draft.name.endsWith(old.suffix, true)) draft.name = draft.name.dropLast(old.suffix.length)
                                draft.format = draft.formats[n]
                                if (old != draft.format) draft.level = draft.format.defaultLevel
                                if (!draft.format.password) secret = ""
                                if (!draft.format.canHideNames) draft.hideNames = false
                                error = null
                            },
                        )
                        val encrypted = secret.isNotEmpty()
                        val levels = remember(draft.format, encrypted) { draft.format.levels(encrypted) }
                        val selectedLevel = draft.level.takeIf { it in levels } ?: draft.format.defaultLevel.takeIf { it in levels } ?: levels.last()
                        SideEffect { if (draft.level !in levels) draft.level = selectedLevel }
                        if (levels.size > 1) {
                            CuGlassDropdownPreference(
                                title = "压缩等级", backdropHost = backdrop,
                                items = levels.map { it.title(draft.format, encrypted) }, selectedIndex = levels.indexOf(selectedLevel),
                                onSelectedIndexChange = { n -> levels.getOrNull(n)?.let { draft.level = it } },
                            )
                        }
                        if (draft.format.password) {
                            PasswordField(secret, if (draft.hideNames) "隐藏文件名需要密码" else "密码（选填）", true) {
                                if (secret.isEmpty() && it.isNotEmpty() && draft.level !in draft.format.levels(true)) {
                                    draft.level = draft.format.defaultLevel
                                }
                                secret = it
                            }
                        }
                        AnimatedVisibility(draft.format.canHideNames) {
                            PackCheck("隐藏文件名", draft.hideNames) { draft.hideNames = it }
                        }
                        SwitchPreference(title = "压缩后删除原始文件", checked = draft.remove,
                            switchColors = panelSwitchColors(), onCheckedChange = { draft.remove = it })
                        SwitchPreference(title = "保存到另一栏目录", checked = draft.toOther, enabled = draft.allowOther,
                            switchColors = panelSwitchColors(), onCheckedChange = { draft.toOther = it })
                        error?.let { Text(it, color = colors.error, style = MiuixTheme.textStyles.footnote1) }
                    }
                    Spacer(Modifier.height(10.dp))
                    Button(
                        enabled = draft.name.isNotBlank() && draft.taskId == null && (!draft.hideNames || secret.isNotEmpty()),
                        onClick = {
                            val req = runCatching { draft.request() }.getOrElse { error = it.message; return@Button }
                            keyboard?.hide(); focus.clearFocus()
                            state.startPacking(draft, req, secret.takeIf { it.isNotEmpty() }?.toCharArray())
                            secret = ""
                        }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColorsPrimary(),
                    ) { Text("确定压缩", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                }
            }
        }
    }
}

@Composable
internal fun panelSwitchColors() = with(MiuixTheme.colorScheme) {
    SwitchDefaults.switchColors(
        uncheckedThumbColor = androidx.compose.ui.graphics.Color.White,
        uncheckedTrackColor = if (surface.luminance() < .5f) onSurface.copy(alpha = .39f) else onSurface.copy(alpha = .19f),
        checkedThumbColor = onPrimary, checkedTrackColor = primary,
    )
}

@Composable
private fun PackCheck(label: String, checked: Boolean, enabled: Boolean = true, toggle: (Boolean) -> Unit) {
    val colors = MiuixTheme.colorScheme
    CheckboxPreference(
        title = label, checked = checked, enabled = enabled, onCheckedChange = toggle,
        checkboxLocation = CheckboxLocation.End, insideMargin = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        checkboxColors = CheckboxDefaults.checkboxColors(
            uncheckedBackgroundColor = colors.onSurface.copy(alpha = if (colors.surface.luminance() < 0.5f) 0.44f else 0.20f),
        ),
    )
}
