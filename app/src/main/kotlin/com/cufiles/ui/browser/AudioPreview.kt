package com.cufiles.ui.browser

import top.yukonga.miuix.kmp.utils.overScrollVertical

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.Animatable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import kotlin.math.abs
import kotlin.math.floor
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.cufiles.audio.AudioQuality
import com.cufiles.audio.AudioSession
import com.cufiles.audio.AudioTags
import com.cufiles.audio.Lyrics
import com.cufiles.audio.audioTime
import com.cufiles.data.FileEntry
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.operationHandle
import com.cufiles.ui.media.MediaLoadingIndicator
import com.cufiles.ui.glass.CuGlassBottomSheet
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.isGlassFeatureEnabled
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 退出动画只保留最后一帧，播放任务在请求关闭时即取消。 */
@Composable
internal fun AudioPreview(entry: FileEntry?, dismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var held by remember { mutableStateOf<AudioSession?>(null) }
    val current = remember(entry) { entry?.let { AudioSession(context, it) } }
    SideEffect { if (current != null) held = current }
    val player = current ?: held ?: return
    val latest by rememberUpdatedState(current)
    if (current != null) {
        LaunchedEffect(current) { current.run() }
        LifecycleEventEffect(Lifecycle.Event.ON_STOP) { current.foreground(false) }
        LifecycleEventEffect(Lifecycle.Event.ON_START) { current.foreground(true) }
        DisposableEffect(current) {
            val headset = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) { current.pause() }
            }
            ContextCompat.registerReceiver(context, headset, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            onDispose { current.close(); context.unregisterReceiver(headset) }
        }
    }
    fun close() { player.close(); dismiss() }
    fun finished() { if (latest == null) held = null }
    val host = LocalCuGlassMenuBackdropHost.current
    Box {
        if (isGlassFeatureEnabled() && host != null) {
            CuGlassBottomSheet(show = current != null, title = "音频预览", backdrop = host.backdrop,
                modifier = Modifier.operationHandle(), handleColor = Color.White, onDismissRequest = ::close, onDismissed = ::finished) { padding ->
                Box(Modifier.padding(padding)) { AudioBody(player) }
            }
        } else {
            OverlayBottomSheet(show = current != null, title = "音频预览", onDismissRequest = ::close,
                modifier = Modifier.operationHandle(), onDismissFinished = ::finished, dragHandleColor = Color.White,
                backgroundColor = MiuixTheme.colorScheme.surfaceVariant) { AudioBody(player) }
        }
    }
}

@Composable
private fun QualityBadge(quality: AudioQuality) {
    val gold = quality == AudioQuality.HI_RES
    val fill = remember(gold) {
        Brush.linearGradient(if (gold) listOf(Color(0xFFFFDF88), Color(0xFFFFF1BC), Color(0xFFE7AD47))
            else listOf(Color(0xFFCAB0FF), Color(0xFFEADFFF), Color(0xFFB492F5)))
    }
    Box(Modifier.padding(start = 7.dp).clip(RoundedCornerShape(5.dp)).background(fill)
        .padding(horizontal = 6.dp, vertical = 2.dp)) {
        Text(if (gold) "Hi-Res" else "SQ", color = if (gold) Color(0xFF553503) else Color(0xFF4A1B82),
            fontWeight = FontWeight.Bold, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1)
    }
}

@Composable
private fun AudioBody(player: AudioSession) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val tags = player.tags
    val art = player.picture
    val entry = player.entry
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val scroll = rememberScrollState()
    var details by remember(player) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 22.dp, vertical = 8.dp)
        .heightIn(max = (height - 155.dp).coerceAtLeast(125.dp)).overScrollVertical().verticalScroll(scroll, overscrollEffect = null)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(15.dp)) {
            Card(modifier = Modifier.size(76.dp), insideMargin = PaddingValues(0.dp), cornerRadius = 16.dp,
                colors = CardDefaults.defaultColors(color = colors.primaryContainer, contentColor = colors.primary)) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (art != null) Image(art.asImageBitmap(), "内嵌封面", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else CuIcon(CuSymbols.audio, null, tint = colors.primary, size = 38.dp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(tags?.title ?: entry.name, style = styles.title4, color = colors.onSurface, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    AnimatedVisibility(tags?.quality != null, enter = fadeIn() + scaleIn(initialScale = .85f)) {
                        tags?.quality?.let { QualityBadge(it) }
                    }
                }
                val credits = listOfNotNull(tags?.artist, tags?.album).distinct().joinToString(" · ")
                if (credits.isNotBlank()) Text(credits, style = styles.body2, color = colors.onSurfaceVariantSummary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val technical = remember(tags) {
                    tags?.let {
                        val fields = it.details.toMap()
                        val keys = if (it.quality != null) listOf("编码", "采样率", "位深") else listOf("编码", "采样率", "比特率")
                        keys.mapNotNull(fields::get).joinToString(" · ")
                    }
                }
                Text(technical ?: entry.displaySize(), style = styles.footnote1, color = colors.onSurfaceVariantSummary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(18.dp))
        val error = player.error
        when {
            error != null -> Text(error, color = colors.error, style = styles.body2, modifier = Modifier.padding(vertical = 18.dp))
            tags == null -> Row(Modifier.fillMaxWidth().padding(vertical = 22.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                MediaLoadingIndicator(size = 18.dp)
                Spacer(Modifier.width(10.dp))
                Text("正在读取音频…", color = colors.onSurfaceVariantSummary, style = styles.body2)
            }
            else -> PlaybackControls(player, tags)
        }
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("单曲循环", style = styles.body2, color = colors.onSurface)
            Spacer(Modifier.width(10.dp))
            Switch(checked = player.loop, onCheckedChange = { player.loop = it }, enabled = error == null, colors = panelSwitchColors(),
                modifier = Modifier.semantics { contentDescription = "单曲循环开关" })
            Spacer(Modifier.weight(1f))
            val angle by animateFloatAsState(if (details) -90f else 90f, tween(145), label = "infoChevron")
            Button(onClick = { details = !details }, insideMargin = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("音频信息", style = styles.body2)
                    Spacer(Modifier.width(5.dp))
                    CuIcon(CuSymbols.forward, null, size = 12.dp, rotation = angle)
                }
            }
        }
        AnimatedVisibility(details,
            enter = expandVertically(tween(165), expandFrom = Alignment.Top) + fadeIn(tween(85), initialAlpha = .45f),
            exit = shrinkVertically(tween(135), shrinkTowards = Alignment.Top) + fadeOut(tween(95)),
        ) {
            Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp), insideMargin = PaddingValues(14.dp)) {
                DetailRow("文件名", entry.name)
                if (entry.size >= 0) DetailRow("文件大小", entry.displaySize())
                tags?.artist?.let { DetailRow("艺术家", it) }
                tags?.album?.let { DetailRow("专辑", it) }
                tags?.details?.forEach { (label, value) -> DetailRow(label, value) }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.width(72.dp))
        Text(text, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

@Composable
private fun PlaybackControls(player: AudioSession, tags: AudioTags) {
    val colors = MiuixTheme.colorScheme
    var dragging by remember(player) { mutableStateOf<Float?>(null) }
    val duration = tags.duration
    val position = dragging?.toLong() ?: player.position
    if (tags.lyrics.lines.isNotEmpty()) {
        LyricWindow(tags.lyrics, tags.lyrics.currentIndex(position))
        Spacer(Modifier.height(16.dp))
    }
    val fraction = if (duration > 0L) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val smooth by animateFloatAsState(fraction, tween(if (dragging != null) 0 else 95), label = "audioProgress")
    Slider(value = if (dragging != null) fraction else smooth, onValueChange = { dragging = it * duration },
        onValueChangeFinished = { dragging?.let { player.seek(it.toLong()) }; dragging = null },
        enabled = duration > 0, height = 16.dp, hapticEffect = SliderDefaults.SliderHapticEffect.None,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "播放进度" })
    Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(audioTime(position), style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
        Text(if (duration > 0) audioTime(duration) else "--:--", style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly) {
        for (step in listOf(-1, 0, 1)) {
            if (step == 0) {
                IconButton(onClick = player::toggle, backgroundColor = colors.primary, cornerRadius = 32.dp,
                    minWidth = 60.dp, minHeight = 60.dp) {
                    AnimatedContent(player.playing, transitionSpec = {
                        (scaleIn(tween(185), .7f) + fadeIn(tween(150))) togetherWith
                            (scaleOut(tween(135), .7f) + fadeOut(tween(115)))
                    }, label = "playPause") { playing ->
                        CuIcon(if (playing) CuSymbols.pause else CuSymbols.play, if (playing) "暂停" else "播放",
                            tint = colors.onPrimary, size = 28.dp)
                    }
                }
            } else IconButton(onClick = { player.seek(player.position + step * 10000L) }, enabled = duration > 0,
                minWidth = 56.dp, minHeight = 48.dp) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CuIcon(if (step < 0) CuSymbols.undo else CuSymbols.redo, if (step < 0) "后退 10 秒" else "前进 10 秒",
                        tint = if (duration > 0) colors.onSurface else colors.onSurfaceVariantSummary, size = 24.dp)
                    Text("10 秒", style = MiuixTheme.textStyles.footnote2, color = colors.onSurfaceVariantSummary)
                }
            }
        }
    }
}

@Composable
private fun LyricWindow(lyrics: Lyrics, index: Int) {
    val colors = MiuixTheme.colorScheme
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (lyrics.estimated) Text("歌词未标时，按时长估算", style = MiuixTheme.textStyles.footnote2, color = colors.onSurfaceVariantSummary)
        val cursor = remember(lyrics) { Animatable(index.toFloat()) }
        LaunchedEffect(index, cursor) {
            if (abs(index - cursor.value) > 2f) cursor.snapTo(index.toFloat())
            else cursor.animateTo(index.toFloat(), tween(315))
        }
        val row = with(LocalDensity.current) { 30.sp.toDp() }
        val whole = floor(cursor.value).toInt()
        Box(Modifier.fillMaxWidth().height(row * 3).clipToBounds()) {
            // The fourth line enters from outside the viewport. All lines share one translation.
            Column(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).graphicsLayer {
                translationY = (whole - cursor.value) * row.toPx()
            }) {
                for (n in whole - 1..whole + 2) key(n) {
                    val emphasis = (1f - abs(cursor.value - n)).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth().height(row), contentAlignment = Alignment.Center) {
                        Text(lyrics.lines.getOrNull(n)?.text ?: " ", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.graphicsLayer { scaleX = .92f + .08f * emphasis; scaleY = scaleX },
                            style = MiuixTheme.textStyles.body1, textAlign = TextAlign.Center,
                            color = lerp(colors.onSurfaceVariantSummary, colors.primary, emphasis))
                    }
                }
            }
        }
    }
}
