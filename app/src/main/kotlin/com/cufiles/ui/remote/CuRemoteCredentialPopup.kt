package com.cufiles.ui.remote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.glass.*
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun BoxScope.CuRemoteCredentialPopup(anchorBounds: Rect, initial: RemoteConfig, isNew: Boolean,
                                    onDismiss: () -> Unit, onSaved: (RemoteConfig) -> Unit, onToast: (String) -> Unit = {}) {
    val handle = rememberRemoteFormHandle(initial, isNew)
    val focus = LocalFocusManager.current
    var saved by remember { mutableStateOf<RemoteConfig?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val close = { focus.clearFocus(force = true); leaving = true }
    BackHandler { close() }
    val progress = remember { Animatable(0f) }
    var origin by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    LaunchedEffect(leaving) {
        if (leaving) {
            progress.animateTo(0f, Motion.navPageExit(false))
            saved?.let(onSaved) ?: onDismiss()
        } else progress.animateTo(1f, Motion.navPageEnter())
    }
    val colors = MiuixTheme.colorScheme
    val dropdown = rememberCuGlassDropdownBackdrop(colors.background)
    val list = rememberLazyListState()
    val bar = rememberScrollHeader(list.canScrollBackward)
    val mask = remember { Path() }
    // Clip a fully measured page. Resizing a lazy list on every animation frame jumps the focused field.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        .onGloballyPositioned { origin = it.positionInWindow() }.drawWithContent {
            val t = progress.value.coerceIn(0f, 1f)
            if (t >= 1f) drawContent() else if (t > 0f) {
                val end = Rect(0f, 0f, size.width, size.height)
                val from = if (anchorBounds.isEmpty) Rect(0f, size.height * .7f, size.width * .75f, size.height * .8f)
                    else anchorBounds.translate(-origin)
                val frame = lerp(from, end, t)
                mask.reset()
                mask.addRoundRect(RoundRect(frame, CornerRadius(26.dp.toPx() * (1f - t * t))))
                clipPath(mask) { this@drawWithContent.drawContent() }
            }
        }.background(colors.background)) {
        CompositionLocalProvider(LocalPickerBackdrop provides dropdown) {
            Box(Modifier.fillMaxSize().cuGlassDropdownBackdrop(dropdown).windowInsetsPadding(WindowInsets.safeDrawing
                .only(WindowInsetsSides.Horizontal)).imePadding().navigationBarsPadding().graphicsLayer {
                val t = progress.value
                alpha = ((t - .12f) / .88f).coerceIn(0f, 1f)
                translationY = (1f - t) * 30.dp.toPx()
                scaleX = .965f + t * .035f
                scaleY = scaleX
            }, contentAlignment = Alignment.TopCenter) {
                val header = 54.dp + WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
                RemoteCredentialForm(handle, list, Modifier.widthIn(max = 720.dp).fillMaxSize().then(bar.content()),
                    PaddingValues(top = header, bottom = 16.dp), close, onToast, onSaved = { saved = it; close() })
                bar.Bar {
                    SmallTopAppBar(title = handle.title, color = Color.Transparent,
                        navigationIcon = { IconButton(onClick = close) { CuIcon(CuSymbols.back, "返回") } })
                }
            }
        }
    }
}
