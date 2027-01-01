package com.cufiles.ui.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.isGlassFeatureEnabled
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassDialogButton
import top.yukonga.miuix.kmp.glass.GlassDialogButtonRole
import top.yukonga.miuix.kmp.glass.GlassSegmentedTabRow
import top.yukonga.miuix.kmp.glass.GlassTextField
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.utils.overScrollVertical
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SearchBar
import top.yukonga.miuix.kmp.basic.InputField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TabRowDefaults
import com.cufiles.ui.glass.CuGlassDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** The browser owns the draft. This layer only manages focus and renders it. */
@Composable
internal fun NewEntryDialog(
    draft: NewEntryDraft,
    onDismissFinished: () -> Unit,
    onConfirm: () -> Unit,
) {
    val show = draft.visible
    val glass = isGlassFeatureEnabled() && LocalCuGlassMenuBackdropHost.current != null
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 480.dp }
    val field = remember { FocusRequester() }
    val cancel = remember { FocusRequester() }
    val confirm = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    var laidOut by remember { mutableStateOf(false) }
    val enabled = show && !draft.submitting
    fun dismiss() {
        if (enabled) {
            keyboard?.hide()
            draft.dismiss()
        }
    }
    LaunchedEffect(show, laidOut, short) {
        if (!show) keyboard?.hide()
        else if (laidOut) {
            withFrameNanos { }
            if (draft.visible) field.requestFocus()
        }
    }
    LaunchedEffect(focused, show) { if (show && focused) keyboard?.show() }
    LaunchedEffect(draft) { snapshotFlow { draft.name.text.toString() }.collect { draft.edited() } }
    CuGlassDialog(
        show = show, title = null, summary = null,
        onDismissRequest = ::dismiss,
        onDismissFinished = onDismissFinished,
        insideMargin = if (short) DpSize(12.dp, 10.dp) else DpSize(22.dp, 22.dp),
    ) {
        val colors = MiuixTheme.colorScheme
        val styles = MiuixTheme.textStyles
        val directory = draft.directory
        val tabs = listOf("文件夹", "文件")
        val index = if (directory) 0 else 1
        val switch: (Int) -> Unit = { if (enabled) draft.select(it == 0) }
        val prompt = if (directory) "文件夹名称" else "文件名称"
        val fieldModifier = Modifier.fillMaxWidth().focusRequester(field).onGloballyPositioned { laidOut = true }
        val ime = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done)
        val submit: () -> Unit = { if (draft.ready) onConfirm() }
        val nameInput: @Composable (Modifier) -> Unit = { modifier ->
            if (glass) {
                GlassTextField(state = draft.name, modifier = modifier.then(fieldModifier), label = prompt,
                    useLabelAsPlaceholder = true, readOnly = !enabled, keyboardOptions = ime,
                    onKeyboardAction = { submit() }, lineLimits = TextFieldLineLimits.SingleLine,
                    interactionSource = interaction, textStyle = styles.body1.copy(color = colors.onSurface))
            } else {
                TextField(state = draft.name, modifier = modifier.then(fieldModifier), label = prompt,
                    useLabelAsPlaceholder = true, readOnly = !enabled, keyboardOptions = ime,
                    onKeyboardAction = { submit() }, lineLimits = TextFieldLineLimits.SingleLine,
                    interactionSource = interaction, textStyle = styles.body1.copy(color = colors.onSurface))
            }
        }
        Column(
            Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
                when {
                    !enabled -> true
                    event.key == Key.Escape -> {
                        if (event.type == KeyEventType.KeyUp) dismiss()
                        true
                    }
                    event.key == Key.Tab -> {
                        if (event.type == KeyEventType.KeyDown) focus.moveFocus(
                            if (event.isShiftPressed) FocusDirection.Previous else FocusDirection.Next)
                        true
                    }
                    else -> false
                }
            }.focusProperties {
                onExit = {
                    if (draft.visible) {
                        val next = when (requestedFocusDirection) {
                            FocusDirection.Next -> field
                            FocusDirection.Previous -> if (draft.ready) confirm else cancel
                            else -> null
                        }
                        if (next?.requestFocus() != true) cancelFocusChange()
                    }
                }
            }.focusGroup().overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null),
            verticalArrangement = Arrangement.spacedBy(if (short) 5.dp else 16.dp),
        ) {
            if (short) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::dismiss, enabled = enabled, modifier = Modifier.focusRequester(cancel)) {
                        CuIcon(CuSymbols.cancel, "取消", size = 21.dp)
                    }
                    IconButton(onClick = { draft.select(!directory) }, enabled = enabled) {
                        CuIcon(if (directory) CuSymbols.folder else CuSymbols.document,
                            if (directory) "文件夹，切换到文件" else "文件，切换到文件夹", tint = colors.primary)
                    }
                    nameInput(Modifier.weight(1f))
                    IconButton(onClick = submit, enabled = draft.ready, modifier = Modifier.focusRequester(confirm)) {
                        CuIcon(CuSymbols.check, "创建", tint = if (draft.ready) colors.primary else colors.disabledOnSurface)
                    }
                }
                Text(draft.error ?: draft.destination, style = styles.footnote1, maxLines = 1,
                    color = if (draft.error != null) colors.error else colors.onSurfaceVariantSummary,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 14.dp))
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
                Box(Modifier.size(46.dp).squircleSurface(colors.primary.copy(alpha = .12f), 15.dp),
                    contentAlignment = Alignment.Center) {
                    AnimatedContent(directory, label = "newEntryType") { folder ->
                        CuIcon(if (folder) CuSymbols.newFolder else CuSymbols.document, null,
                            tint = colors.primary, size = 24.dp)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(if (directory) "新建文件夹" else "新建文件", style = styles.title3,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                    Text(draft.destination, style = styles.footnote1, color = colors.onSurfaceVariantSummary,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (glass) {
                GlassSegmentedTabRow(tabs = tabs, selectedIndex = index, onSelect = switch,
                    backdrop = rememberLayerBackdrop(), surfaceAlpha = 0f, shadow = null,
                    modifier = Modifier.fillMaxWidth(), height = 44.dp)
            } else {
                TabRowWithContour(tabs = tabs, selectedTabIndex = index, onTabSelected = switch,
                    modifier = Modifier.fillMaxWidth(), maxWidth = 600.dp, minWidth = 1.dp, height = 44.dp,
                    colors = TabRowDefaults.tabRowColors(backgroundColor = colors.onSurface.copy(alpha = .07f),
                        selectedBackgroundColor = colors.surfaceContainer, selectedContentColor = colors.onSurface))
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                nameInput(Modifier)
                draft.error?.let { Text(it, color = colors.error, style = styles.footnote1,
                    modifier = Modifier.padding(horizontal = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
            }
            val cancelButton: @Composable (Modifier) -> Unit = { modifier ->
                val m = modifier.focusRequester(cancel)
                if (glass) GlassDialogButton(onClick = ::dismiss, enabled = enabled, modifier = m, minWidth = 0.dp) {
                    Text("取消", style = styles.button)
                } else Button(onClick = ::dismiss, enabled = enabled, modifier = m, minWidth = 0.dp) {
                    Text("取消", style = styles.button)
                }
            }
            val submitButton: @Composable (Modifier) -> Unit = { modifier ->
                val m = modifier.focusRequester(confirm)
                val label = if (draft.submitting) "创建中…" else "创建"
                if (glass) GlassDialogButton(onClick = submit, enabled = draft.ready, role = GlassDialogButtonRole.Primary,
                    modifier = m, minWidth = 0.dp) { Text(label, style = styles.button) }
                else Button(onClick = submit, enabled = draft.ready, colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = m, minWidth = 0.dp) { Text(label, style = styles.button) }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val gap = Arrangement.spacedBy(12.dp)
                if (maxWidth < 218.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
                    Column(verticalArrangement = gap) {
                        submitButton(Modifier.fillMaxWidth())
                        cancelButton(Modifier.fillMaxWidth())
                    }
                } else Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                    cancelButton(Modifier.weight(1f))
                    submitButton(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * 顶栏搜索条：Miuix [SearchBar] + [InputField]，只过滤**当前激活槽**所在目录。
 *
 * 展开时自动聚焦（[InputField] 在 expanded 时自行请求焦点并弹出输入法），
 * 收起时清空关键词，过滤条件随之复位。
 */
@Composable
fun BrowserSearchBar(
    visible: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 展开是"从顶栏底下推下来"：位移 + 淡入 + 轻微缩放，收起时反向加速退出，
    // 让"搜索条出现 / 消失"这件事有明确的物理因果，而不是凭空闪现。
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(Motion.standard(Motion.ContentFade)) +
            slideInVertically(Motion.panelToggle()) { full -> -full } +
            scaleIn(Motion.panelToggle(), initialScale = 0.96f, transformOrigin = TransformOrigin(0.5f, 0f)),
        exit = fadeOut(Motion.standard(Motion.StateChange)) +
            slideOutVertically(Motion.folme(damping = Motion.Damping.Crisp, response = Motion.Response.Fast)) { full ->
                -full / 2
            },
        modifier = modifier,
    ) {
        SearchBar(
            inputField = {
                InputField(
                    query = query,
                    onQueryChange = onQueryChange,
                    onSearch = { onClose() },
                    expanded = visible,
                    onExpandedChange = { expanded -> if (!expanded) onClose() },
                    label = "搜索当前目录",
                )
            },
            onExpandedChange = { expanded -> if (!expanded) onClose() },
            expanded = visible,
        ) {
            // 当前实现不需要搜索结果面板：过滤直接作用于列表本身。
            Spacer(Modifier.height(0.dp))
        }
    }
}

