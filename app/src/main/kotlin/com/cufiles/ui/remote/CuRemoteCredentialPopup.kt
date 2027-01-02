package com.cufiles.ui.remote

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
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
    fun frame(size: Size, t: Float): Rect {
        val target = Rect(0f, 0f, size.width, size.height)
        val source = if (anchorBounds.isEmpty) Rect(0f, size.height * .7f, size.width * .75f, size.height * .8f)
            else anchorBounds.translate(-origin)
        return lerp(source, target, t)
    }

    // Keep layout stable. The mask lives in window coordinates while the entire page travels inside it.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
        .onGloballyPositioned { origin = it.positionInWindow() }.drawWithContent {
            val t = progress.value.coerceIn(0f, 1f)
            if (t >= 1f) drawContent() else if (t > 0f) {
                mask.reset()
                mask.addRoundRect(RoundRect(frame(size, t), CornerRadius(26.dp.toPx() * (1f - t * t))))
                clipPath(mask) { this@drawWithContent.drawContent() }
            }
        }) {
        CompositionLocalProvider(LocalPickerBackdrop provides dropdown) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val t = progress.value.coerceIn(0f, 1f)
                val bounds = frame(size, t)
                val scale = maxOf(bounds.width / size.width.coerceAtLeast(1f), bounds.height / size.height.coerceAtLeast(1f))
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = bounds.left
                translationY = bounds.top
                scaleX = scale
                scaleY = scale
                // Fade the surface with its children, revealing the live protocol row at the end of the return.
                val fade = ((t - .025f) / .38f).coerceIn(0f, 1f)
                alpha = fade * fade * (3f - 2f * fade)
            }.drawBehind {
                drawRect(androidx.compose.ui.graphics.lerp(colors.surfaceContainer, colors.background, progress.value))
            }.cuGlassDropdownBackdrop(dropdown).windowInsetsPadding(WindowInsets.safeDrawing
                .only(WindowInsetsSides.Horizontal)).imePadding().navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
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
