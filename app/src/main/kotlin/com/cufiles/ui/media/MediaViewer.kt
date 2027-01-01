package com.cufiles.ui.media

import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.C
import com.cufiles.audio.audioTime
import com.cufiles.data.FileEntry
import com.cufiles.data.humanSize
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.operationHandle
import com.cufiles.ui.glass.*
import com.cufiles.ui.open.FileProblem
import java.io.File
import kotlinx.coroutines.*
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.*
import top.yukonga.miuix.kmp.symbol.VariableSymbol
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost
import top.yukonga.miuix.kmp.utils.overScrollVertical

private enum class Panel { INFO, PLAYBACK }

@Composable
internal fun MediaViewer(request: MediaRequest, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val activity = LocalActivity.current
    val view = LocalView.current
    val host = rememberCuGlassMenuBackdropHost()
    val bars = remember(activity, view) { activity?.let { WindowCompat.getInsetsController(it.window, view) } }
    var entries by remember(request) { mutableStateOf(listOf(request.selected)) }
    var current by remember(request) { mutableStateOf(request.selected) }
    var index by remember(request) { mutableIntStateOf(0) }
    var retry by remember(current) { mutableIntStateOf(0) }
    LaunchedEffect(request) {
        val (items, start) = withContext(Dispatchers.Default) {
            val peers = request.playlist()
            peers to peers.indexOfFirst { it.id == request.selected.id }.coerceAtLeast(0)
        }
        entries = items
        index = start
    }
    DisposableEffect(activity, view) {
        val status = bars?.isAppearanceLightStatusBars
        val nav = bars?.isAppearanceLightNavigationBars
        val behavior = bars?.systemBarsBehavior
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            if (behavior != null) bars.systemBarsBehavior = behavior
            if (status != null) bars.isAppearanceLightStatusBars = status
            if (nav != null) bars.isAppearanceLightNavigationBars = nav
        }
    }
    fun change(step: Int) {
        val next = entries.getOrNull(index + step) ?: return
        index += step
        current = next
    }
    key(current, retry) {
        val entry = current
        val isVideo = request.kind == MediaKind.VIDEO
        var media by remember { mutableStateOf<PreparedMedia?>(null) }
        var photo by remember { mutableStateOf<Photo?>(null) }
        var video by remember { mutableStateOf<VideoSession?>(null) }
        var problem by remember { mutableStateOf<String?>(null) }
        var progress by remember { mutableLongStateOf(0L) }
        var panel by remember { mutableStateOf<Panel?>(null) }
        var chrome by remember { mutableStateOf(true) }
        var zoom by remember { mutableFloatStateOf(1f) }
        var reset by remember { mutableIntStateOf(0) }
        var interacting by remember { mutableStateOf(false) }
        var interaction by remember { mutableIntStateOf(0) }
        fun touch() { interaction++; chrome = true }
        fun back() { if (panel != null) panel = null else { video?.pause(); onBack() } }
        BackHandler { back() }
        LaunchedEffect(entry) {
            var staged: File? = null
            try {
                val prepared = withContext(Dispatchers.IO) {
                    prepareMedia(context, request, entry, { staged = it }, { progress = it })
                }
                media = prepared
                if (isVideo) {
                    video = VideoSession(context, prepared)
                } else {
                    photo = withContext(Dispatchers.IO) { readPhoto(prepared, context.resources) }
                }
                awaitCancellation()
            } catch (e: CancellationException) { throw e }
            catch (e: FileProblem) { problem = e.message }
            catch (_: OutOfMemoryError) { problem = "可用内存不足，无法显示此文件" }
            catch (_: LinkageError) { problem = "此设备无法加载解码组件" }
            catch (_: StackOverflowError) { problem = "图片结构过于复杂" }
            catch (_: Exception) { problem = "无法打开此文件，请检查权限、文件完整性和格式" }
            finally { withContext(NonCancellable + Dispatchers.IO) { staged?.delete() } }
        }
        val session = video
        val error = problem ?: session?.error
        if (session != null) {
            DisposableEffect(session) {
                try { session.start() } catch (_: Exception) { session.error = "无法启动视频播放器" }
                onDispose { session.close() }
            }
            LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { session.pause() }
            LaunchedEffect(session.playing, chrome, panel, interacting, interaction) {
                if (session.playing && chrome && panel == null && !interacting) { delay(3500); chrome = false }
                if (!session.playing) chrome = true
            }
        }
        val showControls = chrome || error != null
        LaunchedEffect(showControls, bars) {
            if (showControls) bars?.show(WindowInsetsCompat.Type.systemBars())
            else bars?.hide(WindowInsetsCompat.Type.systemBars())
        }
        CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides host) {
            Scaffold(modifier = Modifier.fillMaxSize(), containerColor = Color.Black, popupHost = {
                MediaPanel(panel, entry, media, photo, session, close = { panel = null; touch() })
                MiuixPopupHost()
            }) { _ ->
                Box(Modifier.fillMaxSize().background(Color.Black).cuGlassMenuBackdrop(host),
                    contentAlignment = Alignment.Center) {
                    when {
                        error != null -> Column(Modifier.padding(horizontal = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            CuIcon(if (isVideo) CuSymbols.video else CuSymbols.image, null, size = 46.dp, tint = SoftWhite)
                            Text(error, color = Color.White, textAlign = TextAlign.Center, style = MiuixTheme.textStyles.body2)
                            TextButton(text = "重新加载", onClick = { retry++ })
                        }
                        session != null -> VideoCanvas(session, showControls, { chrome = !chrome }, ::touch)
                        photo != null -> PhotoCanvas(photo!!, Modifier.fillMaxSize(), { chrome = !chrome },
                            ::change, { zoom = it }, reset)
                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            CircularProgressIndicator(size = 28.dp)
                            val loaded = if (progress == 0L) "正在打开…" else if (entry.size > 0)
                                "${humanSize(progress)} / ${entry.displaySize()}" else "已读取 ${humanSize(progress)}"
                            Text(loaded, color = SoftWhite, style = MiuixTheme.textStyles.footnote1)
                        }
                    }
                    AnimatedVisibility(showControls, modifier = Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
                        Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Scrim, Color.Transparent)))
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
                            .padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 26.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Tool(CuSymbols.back, "返回", onClick = ::back)
                            Column(Modifier.weight(1f).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(entry.name, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis, style = MiuixTheme.textStyles.body1)
                                val counter = if (entries.size > 1) "${index + 1} / ${entries.size}  ·  " else ""
                                Text(counter + if (isVideo) "视频播放器" else "图片查看器", color = SoftWhite, fontSize = 12.sp)
                            }
                            Tool(CuSymbols.info, if (isVideo) "视频信息" else "图片信息") { panel = Panel.INFO }
                        }
                    }
                    AnimatedVisibility(showControls, modifier = Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
                        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Scrim)))
                            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                            .padding(start = 12.dp, end = 12.dp, top = 32.dp, bottom = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            if (session != null && error == null) {
                                VideoControls(session, { panel = Panel.PLAYBACK }, ::touch,
                                    { interacting = it }, index, entries.size, ::change)
                            } else {
                                Row(Modifier.widthIn(max = 550.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    if (entries.size > 1) Tool(CuSymbols.chevronBackward, "上一项", index > 0) { change(-1) }
                                    val summary = listOfNotNull(media?.document?.extension?.uppercase()?.take(10),
                                        photo?.let { it.fields["画布"] ?: "${it.width} × ${it.height}" },
                                        entry.displaySize().takeIf(String::isNotBlank)).joinToString("  ·  ")
                                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                        if (zoom > 1.01f) IconButton(onClick = { reset++ }, minWidth = 112.dp) {
                                            Text("${(zoom * 100).toInt()}%  ·  复位", color = Color.White, fontSize = 14.sp)
                                        } else Text(summary, color = SoftWhite, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (entries.size > 1) Tool(CuSymbols.chevronForward, "下一项", index < entries.lastIndex) { change(1) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val SoftWhite = Color.White.copy(alpha = .82f)
private val Scrim = Color.Black.copy(alpha = .85f)

@Composable
private fun Tool(symbol: VariableSymbol, title: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, minWidth = 46.dp, minHeight = 48.dp) {
        CuIcon(symbol, title, size = 24.dp, tint = if (enabled) Color.White else Color.White.copy(alpha = .34f))
    }
}

@Composable
private fun VideoCanvas(session: VideoSession, chrome: Boolean, toggleChrome: () -> Unit, touch: () -> Unit) {
    val toggle by rememberUpdatedState(toggleChrome)
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        val ratio = session.aspect
        val byWidth = (maxWidth / maxHeight < ratio) != session.crop
        val width = if (byWidth) maxWidth else maxHeight * ratio
        val height = if (byWidth) maxWidth / ratio else maxHeight
        AndroidView(factory = { ctx -> TextureView(ctx).also { session.player.setVideoTextureView(it) } },
            modifier = Modifier.requiredSize(width, height), update = { it.keepScreenOn = session.playing },
            onRelease = { it.keepScreenOn = false })
        Box(Modifier.fillMaxSize().pointerInput(session) {
            detectTapGestures(onTap = { toggle() }, onDoubleTap = { pos ->
                touch()
                when {
                    pos.x < size.width * .33f -> session.seek(session.player.currentPosition - 10_000)
                    pos.x > size.width * .67f -> session.seek(session.player.currentPosition + 10_000)
                    else -> session.toggle()
                }
            })
        })
        if (session.waiting) CircularProgressIndicator(size = 34.dp)
        if (session.subtitle.isNotBlank()) Text(session.subtitle, fontSize = 18.sp, color = Color.White,
            textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(horizontal = 22.dp).padding(bottom = if (chrome) 147.dp else 24.dp)
                .background(Color.Black.copy(alpha = .65f)).padding(horizontal = 6.dp, vertical = 2.dp))
    }
}

@Composable
private fun VideoControls(session: VideoSession, settings: () -> Unit, touch: () -> Unit,
                          interacting: (Boolean) -> Unit, index: Int, count: Int, change: (Int) -> Unit) {
    var dragging by remember(session) { mutableStateOf<Float?>(null) }
    LaunchedEffect(session, session.playing) {
        while (session.playing) { session.position = session.player.currentPosition.coerceAtLeast(0L); delay(250) }
    }
    val duration = session.duration
    val position = dragging?.toLong() ?: session.position
    val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Column(Modifier.widthIn(max = 720.dp).fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Tool(if (session.muted) MiuixIcons.Symbol.VolumeOff else MiuixIcons.Symbol.VolumeHigh,
                if (session.muted) "取消静音" else "静音") { touch(); session.mute() }
            Text("${audioTime(position)}  /  ${if (duration > 0) audioTime(duration) else "--:--"}",
                color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1)
            IconButton(onClick = { touch(); settings() }, minWidth = 52.dp, minHeight = 48.dp,
                modifier = Modifier.semantics { contentDescription = "倍速与音轨" }) {
                Text("${session.speed.toString().removeSuffix(".0")}×", color = Color.White, fontSize = 15.sp)
            }
            Tool(if (session.crop) MiuixIcons.Symbol.FitToScreen else MiuixIcons.Symbol.FullScreen,
                if (session.crop) "适应屏幕" else "填满屏幕") { touch(); session.crop = !session.crop }
        }
        Slider(value = fraction, onValueChange = { interacting(true); dragging = it * duration },
            onValueChangeFinished = { dragging?.let { session.seek(it.toLong()) }; dragging = null; interacting(false); touch() },
            height = 14.dp, enabled = session.seekable, hapticEffect = SliderDefaults.SliderHapticEffect.None,
            colors = SliderDefaults.sliderColors(backgroundColor = Color.White.copy(alpha = .3f)),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 9.dp).semantics { contentDescription = "播放进度" })
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically) {
            if (count > 1) Tool(MiuixIcons.Symbol.PreviousFill, "上一项", index > 0) { change(-1) }
            Tool(CuSymbols.undo, "后退 10 秒", session.seekable) { touch(); session.seek(position - 10_000) }
            IconButton(onClick = { touch(); session.toggle() }, minWidth = 54.dp, minHeight = 54.dp,
                cornerRadius = 27.dp, backgroundColor = Color.White) {
                CuIcon(if (session.playing) MiuixIcons.Symbol.PauseFill else MiuixIcons.Symbol.PlayFill,
                    if (session.playing) "暂停" else if (session.ended) "重播" else "播放", size = 25.dp, tint = Color.Black)
            }
            Tool(CuSymbols.redo, "前进 10 秒", session.seekable) { touch(); session.seek(position + 10_000) }
            if (count > 1) Tool(MiuixIcons.Symbol.NextFill, "下一项", index + 1 < count) { change(1) }
        }
    }
}

@Composable
private fun MediaPanel(
    panel: Panel?, entry: FileEntry, media: PreparedMedia?, photo: Photo?,
    video: VideoSession?, close: () -> Unit,
) {
    val image = photo != null || (media?.document?.kind ?: mediaKind(entry)) == MediaKind.IMAGE
    var held by remember { mutableStateOf(Panel.INFO) }
    if (panel != null) held = panel
    val title = when {
        held == Panel.PLAYBACK -> "播放选项"
        image -> "图片信息"
        else -> "视频信息"
    }
    val providers = LocalMediaInfoProviders.current
    val properties = video?.properties ?: remember(photo) {
        MediaProperties(photo?.width, photo?.height, animated = photo?.let { it.drawable is android.graphics.drawable.Animatable })
    }
    var extras by remember(media, providers, properties) { mutableStateOf<List<MediaInfoGroup>?>(null) }
    LaunchedEffect(panel, media, providers, properties) {
        if (panel == Panel.INFO && media != null && extras == null) {
            extras = withContext(Dispatchers.IO) { additionalInformation(media, providers, properties) }
        }
    }
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    Box {
        CuBottomSheet(show = panel != null, title = title, modifier = Modifier.operationHandle(), onDismissRequest = close) {
            Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
                .only(WindowInsetsSides.Bottom)).heightIn(max = (height * .72f).coerceAtLeast(120.dp))
                .overScrollVertical().verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(start = 22.dp, end = 22.dp, bottom = 20.dp)) {
                if (held == Panel.PLAYBACK && video != null) {
                    val speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
                    PanelHeading("播放速度")
                    for (line in speeds.chunked(4)) {
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (speed in line) {
                                val colors = if (speed == video.speed) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()
                                Button(onClick = { if (panel != null) { video.speed(speed); close() } }, colors = colors,
                                    modifier = Modifier.weight(1f), minWidth = 0.dp, insideMargin = PaddingValues(5.dp)) {
                                    Text(speed.toString().removeSuffix(".0") + "×", fontSize = 14.sp)
                                }
                            }
                            repeat(4 - line.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                    for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
                        val options = video.tracks.filter { it.group.type == type }
                        if (options.isEmpty()) continue
                        PanelHeading(if (type == C.TRACK_TYPE_AUDIO) "音轨" else "字幕")
                        if (type == C.TRACK_TYPE_TEXT) TrackButton("关闭字幕", options.none { it.selected }) {
                            if (panel != null) { video.selectTrack(type, null); close() }
                        }
                        options.forEach { item ->
                            TrackButton(item.title, item.selected) {
                                if (panel != null) { video.selectTrack(type, item); close() }
                            }
                        }
                    }
                } else {
                    val groups = buildList {
                        if (photo != null) add(MediaInfoGroup("图像", photo.fields))
                        if (video != null) {
                            if (video.duration > 0) add(MediaInfoGroup("播放", mapOf("时长" to audioTime(video.duration))))
                            addAll(video.groups)
                        }
                        add(fileInformation(entry, media))
                        addAll(extras.orEmpty())
                    }
                    SelectionContainer {
                        Column(Modifier.fillMaxWidth()) {
                            for (group in groups) {
                                PanelHeading(group.title)
                                for ((key, value) in group.fields) {
                                    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(key, style = MiuixTheme.textStyles.body2,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(.34f))
                                        Text(value, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurface,
                                            textAlign = TextAlign.End, modifier = Modifier.weight(.66f))
                                    }
                                }
                            }
                        }
                    }
                    if (extras == null && media != null) CircularProgressIndicator(size = 18.dp)
                }
                TextButton(text = "完成", enabled = panel != null, onClick = close,
                    modifier = Modifier.padding(top = 16.dp).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PanelHeading(title: String) {
    Text(title, style = MiuixTheme.textStyles.body1, color = MiuixTheme.colorScheme.primary,
        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp).semantics { heading() })
}

@Composable
private fun TrackButton(title: String, selected: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
        colors = if (selected) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()) {
        Text(title, style = MiuixTheme.textStyles.button, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
