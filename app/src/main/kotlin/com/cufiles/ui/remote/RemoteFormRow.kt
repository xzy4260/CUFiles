package com.cufiles.ui.remote

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.cufiles.ui.Motion
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.*
import com.cufiles.ui.settings.SettingsCard
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.glass.*
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
internal fun RemoteFormCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    SettingsCard(modifier) {
        Column(Modifier.fillMaxWidth().animateContentSize(Motion.panelToggle()).padding(vertical = 8.dp)) { content() }
    }
}

@Composable
internal fun RemoteFormDivider() = Spacer(Modifier.height(2.dp))

@Suppress("DEPRECATION")
@Composable
internal fun RemoteFormRow(title: String, value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier,
                           hint: String = "", summary: String? = null, keyboardType: KeyboardType = KeyboardType.Text,
                           imeAction: ImeAction = ImeAction.Next, masked: Boolean = false, onFocusLost: (() -> Unit)? = null,
                           trailing: (@Composable () -> Unit)? = null) {
    val colors = MiuixTheme.colorScheme
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    val fill = androidx.compose.animation.animateColorAsState(colors.onSurface.copy(alpha = if (focused) .035f else .055f),
        Motion.fade(), label = "fieldFill")
    GlassTextField(value, onValueChange, modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
        .onFocusChanged {
            if (focused && !it.hasFocus) onFocusLost?.invoke()
            focused = it.hasFocus
        }, label = title, singleLine = true, insideMargin = DpSize(14.dp, 12.dp), cornerRadius = 16.dp,
        colors = GlassTextFieldDefaults.textFieldColors(backgroundColor = fill.value),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
        visualTransformation = if (masked) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = trailing)
    val help = summary ?: hint.takeIf { it.isNotBlank() && it != "可空" && it != "必填" && focused && value.isEmpty() }
    if (!help.isNullOrBlank()) RemoteFormNote(help)
}

@Composable
internal fun RemoteFormSecretRow(title: String, value: String, isVisible: Boolean, onToggleVisible: () -> Unit,
                                 onValueChange: (String) -> Unit, hint: String = "", onClear: (() -> Unit)? = null) {
    RemoteFormRow(title, value, onValueChange, hint = hint, keyboardType = KeyboardType.Password,
        imeAction = ImeAction.Done, masked = !isVisible, trailing = {
            Row {
                IconButton(onClick = onToggleVisible, minWidth = 36.dp) {
                    androidx.compose.animation.Crossfade(isVisible, animationSpec = Motion.fade(), label = "reveal") { visible ->
                        CuIcon(if (visible) CuSymbols.eyeOff else CuSymbols.eye,
                            if (visible) "隐藏$title" else "显示$title", size = 20.dp)
                    }
                }
                AnimatedVisibility(value.isNotEmpty() && onClear != null) {
                    IconButton(onClick = { onClear?.invoke() }, minWidth = 36.dp) { CuIcon(CuSymbols.cancel, "清除$title", size = 17.dp) }
                }
            }
        })
}

internal val LocalPickerBackdrop = staticCompositionLocalOf<CuGlassDropdownBackdrop?> { null }

@Composable
internal fun RemotePickerHost(content: @Composable BoxScope.() -> Unit) {
    Scaffold(containerColor = Color.Transparent, contentWindowInsets = WindowInsets(0)) {
        Box(Modifier.fillMaxSize(), content = content)
    }
}

@Composable
internal fun RemoteFormPickerRow(title: String, items: List<String>, selectedIndex: Int,
                                 onSelectedIndexChange: (Int) -> Unit, summary: String? = null) {
    val focus = LocalFocusManager.current
    CuGlassDropdownPreference(title = title, items = items, selectedIndex = selectedIndex.coerceIn(items.indices),
        onSelectedIndexChange = onSelectedIndexChange, summary = summary, backdropHost = LocalPickerBackdrop.current,
        inWindow = true, onExpandedChange = { if (it) focus.clearFocus() })
}

@Composable
internal fun RemoteFormSwitchRow(title: String, checked: Boolean, summary: String? = null, onCheckedChange: (Boolean) -> Unit) {
    SwitchPreference(title = title, checked = checked, onCheckedChange = onCheckedChange, summary = summary,
        switchColors = CuSwitchTrack.colors())
}

@Composable
internal fun RemoteFormActionRow(title: String, summary: String? = null, symbol: VariableSymbol = CuSymbols.folder,
                                 symbolRotation: Float = 0f, enabled: Boolean = true, onClick: () -> Unit) {
    val angle by animateFloatAsState(symbolRotation, Motion.panelToggle(), label = "expand")
    BasicComponent(title = title, summary = summary, enabled = enabled, onClick = onClick,
        endActions = { CuIcon(symbol, null, size = 20.dp, tint = MiuixTheme.colorScheme.primary,
            modifier = Modifier.graphicsLayer { rotationZ = angle }) })
}

@Composable
internal fun RemoteFormNote(text: String, modifier: Modifier = Modifier, isWarning: Boolean = false) {
    Text(text, modifier = modifier.padding(horizontal = 20.dp, vertical = 4.dp), style = MiuixTheme.textStyles.footnote1,
        color = if (isWarning) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary)
}
