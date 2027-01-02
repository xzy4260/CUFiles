package com.cufiles.ui.settings

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.cufiles.data.AppSettings
import com.cufiles.data.mcp.*
import com.cufiles.ui.Motion
import com.cufiles.ui.ToolPageHost
import com.cufiles.ui.components.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.glass.GlassIconButton
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.PlayFill
import top.yukonga.miuix.kmp.icon.symbol.Settings
import top.yukonga.miuix.kmp.icon.symbol.Stop
import top.yukonga.miuix.kmp.material.RuntimeShader
import top.yukonga.miuix.kmp.material.asBrush
import top.yukonga.miuix.kmp.material.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.squircle.squircleClip
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical

@Composable
internal fun McpDashboard(onBack: () -> Unit) {
    val context = LocalContext.current
    val config by McpPreferences.config.collectAsState()
    val status by McpServer.status.collectAsState()
    val manager = context.getSystemService(NotificationManager::class.java)
    var notifications by remember { mutableStateOf(manager.areNotificationsEnabled()) }
    var settings by rememberSaveable { mutableStateOf(false) }
    val toast = remember { CuToastHostState() }
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val colors = MiuixTheme.colorScheme
    val light = AppSettings.lightRendering
    val entry = remember { Animatable(if (light) 1f else 0f) }
    LaunchedEffect(Unit) { if (!light) entry.animateTo(1f, tween(880, easing = LinearEasing)) }
    val phase = remember { mutableFloatStateOf(.42f) }
    val dark = colors.background.luminance() < .5f
    val background = if (dark) Color(0xff090a0e) else Color(0xfff5f6fa)
    LifecycleResumeEffect(Unit) {
        notifications = manager.areNotificationsEnabled()
        onPauseOrDispose { }
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
        notifications = manager.areNotificationsEnabled()
        if (grants[Manifest.permission.ACCESS_LOCAL_NETWORK] == false) scope.launch { toast.showToast("请允许本地网络访问") }
        else McpServer.start(context)
    }
    fun toggle() {
        if (status.running) { McpServer.stop(context); return }
        val missing = buildList {
            if (Build.VERSION.SDK_INT >= 33 && !notifications) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= 37 && config.address == "0.0.0.0" &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED)
                add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        if (missing.isEmpty()) McpServer.start(context) else permissions.launch(missing.toTypedArray())
    }
    BackHandler(enabled = !settings, onBack = onBack)
    ToolPageHost(Unit.takeIf { settings }, detail = {
        McpSettingsScreen(config, !status.running && !status.busy, notifications) { settings = false }
    }) {
        val bars = if (scroll.canScrollBackward && com.cufiles.ui.glass.isGlassFeatureEnabled()) rememberLayerBackdrop(backgroundColor = background) else null
        val gear by animateFloatAsState(if (settings) 90f else 0f, Motion.panelToggle(), label = "mcpSettings")
        Scaffold(containerColor = background, snackbarHost = { CuToastHost(toast) }, topBar = {
            GlassTopAppBar(title = "MCP", isContentScrolled = scroll.canScrollBackward, expandable = false,
                backdrop = bars, progressiveBlur = bars != null,
                modifier = if (bars == null) Modifier.background(background) else Modifier,
                navigationIcon = { GlassIconButton(onClick = onBack) { CuIcon(CuSymbols.back, "返回", size = 28.dp) } },
                actions = {
                    GlassIconButton(onClick = { settings = true }) {
                        CuIcon(MiuixIcons.Symbol.Settings, "MCP 设置", size = 26.dp, rotation = gear)
                    }
                })
        }) { padding ->
            BoxWithConstraints(Modifier.fillMaxSize().then(if (bars != null) Modifier.layerBackdrop(bars) else Modifier)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)), contentAlignment = Alignment.TopCenter) {
                val compact = maxHeight < 745.dp
                val side = minOf(maxWidth * .86f, (maxHeight * .365f).coerceIn(230.dp, 348.dp))
                Column(Modifier.widthIn(max = 560.dp).fillMaxSize().overScrollVertical()
                    .verticalScroll(scroll, overscrollEffect = null).padding(padding).padding(bottom = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(side), contentAlignment = Alignment.Center) {
                        McpOrbit(status, dark, light, entry, phase)
                        Column(Modifier.enterStage(entry, .12f), horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val pending by McpApproval.prompt.collectAsState()
                            val state = when {
                                pending != null -> "待授权"
                                status.busy -> "启动中"
                                status.running -> "运行中"
                                status.error != null -> "启动失败"
                                else -> "未启动"
                            }
                            AnimatedContent(state, transitionSpec = {
                                (slideInVertically(Motion.panelToggle()) { it / 2 } + fadeIn(Motion.stateChange())) togetherWith
                                    (slideOutVertically(Motion.stateChange()) { -it / 2 } + fadeOut(Motion.stateChange()))
                            }, label = "mcpState") {
                                Text(it, fontSize = if (compact) 22.sp else 25.sp, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
                            }
                            Uptime(status.startedAt)
                        }
                    }
                    val link = status.endpoint ?: "http://${config.address}:${config.port}/mcp"
                    Column(Modifier.enterStage(entry, .23f).padding(horizontal = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        var copied by remember(link) { mutableStateOf(false) }
                        LaunchedEffect(copied) { if (copied) { delay(1400); copied = false } }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                            Text(link, fontFamily = FontFamily.Monospace, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                                color = colors.onSurface, modifier = Modifier.weight(1f, fill = false))
                            IconButton(minWidth = 38.dp, minHeight = 40.dp, onClick = { copyMcpText(context, link); copied = true }) {
                                AnimatedContent(copied, label = "mcpCopy") { done ->
                                    CuIcon(if (done) CuSymbols.check else CuSymbols.copy, if (done) "地址已复制" else "复制服务地址",
                                        size = 18.dp, tint = if (done) colors.primary else colors.onSurfaceVariantSummary)
                                }
                            }
                        }
                        val local = config.address == "127.0.0.1"
                        val auth = config.credential != null
                        Text((if (local) "仅本机" else "所有网络接口") + "  ·  " + (if (auth) "已启用鉴权" else "无需鉴权"),
                            style = MiuixTheme.textStyles.footnote1, color = if (!local && !auth) colors.error else colors.onSurfaceVariantSummary)
                        status.error?.let { Text(it, color = colors.error, style = MiuixTheme.textStyles.body2, textAlign = TextAlign.Center) }
                        Spacer(Modifier.height(if (compact) 16.dp else 23.dp))
                        val actionColor by animateColorAsState(if (status.running) colors.surfaceContainer else colors.onSurface,
                            Motion.panelToggle(), label = "mcpActionColor")
                        Button(onClick = ::toggle, enabled = !status.busy, cornerRadius = 28.dp,
                            modifier = Modifier.widthIn(min = 180.dp), minHeight = 52.dp,
                            colors = ButtonDefaults.buttonColors(color = actionColor, contentColor = if (status.running) colors.error else colors.surface)) {
                            AnimatedContent(status.running, transitionSpec = {
                                (fadeIn(Motion.stateChange()) + scaleIn(Motion.panelToggle(), .84f)) togetherWith
                                    (fadeOut(Motion.stateChange()) + scaleOut(Motion.stateChange(), .86f))
                            }, label = "mcpToggle") { active ->
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    CuIcon(if (active) MiuixIcons.Symbol.Stop else MiuixIcons.Symbol.PlayFill, null, size = 18.dp)
                                    Text(if (active) "停止服务" else "启动服务", style = MiuixTheme.textStyles.button)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(if (compact) 22.dp else 32.dp))
                    DashboardStats(status, McpCatalog.available(config).size, Modifier.enterStage(entry, .36f))
                    RecentCalls(status, Modifier.enterStage(entry, .46f))
                }
            }
        }
    }
}

private fun Modifier.enterStage(entry: Animatable<Float, AnimationVector1D>, start: Float) = graphicsLayer {
    val progress = FastOutSlowInEasing.transform(((entry.value - start) / .54f).coerceIn(0f, 1f))
    alpha = progress
    translationY = (1f - progress) * 18.dp.toPx()
}

@Composable
private fun Uptime(startedAt: Long) {
    val time by produceState(0L, startedAt) {
        if (startedAt == 0L) { value = 0L; return@produceState }
        while (isActive) {
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            value = elapsed / 1000
            delay(1000 - elapsed % 1000)
        }
    }
    Text(String.format(Locale.ROOT, "%02d:%02d:%02d", time / 3600, time / 60 % 60, time % 60),
        style = MiuixTheme.textStyles.footnote1, fontFamily = FontFamily.Monospace, letterSpacing = 1.sp,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
}

@Composable
private fun DashboardStats(status: McpStatus, count: Int, modifier: Modifier) {
    val colors = MiuixTheme.colorScheme
    SettingsCard(modifier) {
        Row(Modifier.fillMaxWidth().padding(vertical = 19.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("请求总数" to status.requests, "工具调用" to status.calls, "可用工具" to count).forEachIndexed { i, (label, value) ->
                if (i > 0) Spacer(Modifier.width(1.dp).height(30.dp).background(colors.onSurface.copy(alpha = .07f)))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    CuRollingText(value.toString(), MiuixTheme.textStyles.title2.copy(fontWeight = FontWeight.SemiBold), colors.onSurface)
                    Text(label, style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary)
                }
            }
        }
    }
}

@Composable
private fun RecentCalls(status: McpStatus, modifier: Modifier) {
    val colors = MiuixTheme.colorScheme
    val muted = colors.onSurfaceVariantSummary
    val clock = remember { SimpleDateFormat("HH:mm:ss", Locale.ROOT) }
    SettingsCard(modifier) {
        Column(Modifier.fillMaxWidth().animateContentSize(Motion.panelToggle()).padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("最近调用", modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium, style = MiuixTheme.textStyles.body1)
                Text("Streamable HTTP", style = MiuixTheme.textStyles.footnote2, color = muted)
            }
            Spacer(Modifier.height(10.dp))
            AnimatedContent(status.recent, contentKey = { it.firstOrNull()?.number }, transitionSpec = {
                (slideInVertically(Motion.panelToggle()) { -it / 3 } + fadeIn(Motion.stateChange())) togetherWith
                    (slideOutVertically(Motion.panelToggle()) { it / 3 } + fadeOut(Motion.stateChange()))
            }, label = "mcpLastTools") { recent ->
                Column(Modifier.fillMaxWidth()) {
                    if (recent.isEmpty()) Text("暂无工具调用", style = MiuixTheme.textStyles.body2, color = muted,
                        modifier = Modifier.padding(vertical = 6.dp))
                    for (event in recent) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            val color by animateColorAsState(when (event.success) {
                                null -> colors.primary
                                true -> if (colors.background.luminance() < .5f) Color(0xff48dbb3) else Color(0xff05966a)
                                false -> colors.error
                            }, Motion.stateChange(), label = "mcpEvent")
                            Box(Modifier.size(7.dp).squircleClip(4.dp).background(color))
                            Text(event.tool, style = MiuixTheme.textStyles.body2, modifier = Modifier.weight(1f))
                            Text(when (event.success) { true -> "完成"; false -> "未完成"; null -> "处理中" },
                                color = muted, style = MiuixTheme.textStyles.footnote1)
                            Text(clock.format(Date(event.time)), color = muted, fontFamily = FontFamily.Monospace,
                                style = MiuixTheme.textStyles.footnote1)
                        }
                    }
                }
            }
        }
    }
}

/** Two intersecting ribbons. Evaluate the apparent width and thread spacing in polar coordinates.
 * The four angular harmonics use complex multiplication rather than per-pixel trigonometry. */
private const val OrbitShader = """
uniform float4 frame;
uniform float4 motion;
uniform float2 pointer;
uniform float dark;

float2 product(float2 a, float2 b) {
    return float2(a.x*b.x-a.y*b.y, a.x*b.y+a.y*b.x);
}
float silk(float x, float width, float strands, float pixel) {
    float t = abs(x) / width;
    float edge = abs(abs(x) - width);
    float lane = t * strands;
    float distance = abs(fract(lane + 0.5) - 0.5) * width / strands;
    float fine = 1.0 - smoothstep(0.0, pixel * 1.8, distance);
    float rim = 1.0 - smoothstep(0.0, pixel * 2.8, edge);
    float alpha = 1.0 - smoothstep(width - pixel, width + pixel, abs(x));
    float core = 0.08 + fine * (0.24 + 0.23 * min(1.0, t*t));
    return alpha * core + 0.42 * rim + 0.15 / (1.0 + 2600.0 * edge * edge);
}
half4 main(float2 coord) {
    float2 p = (coord - frame.xy) / frame.z;
    float r = length(p);
    if (r < 0.46 || r > 1.45) return half4(0.0);
    float2 n = p / r;
    float2 a = product(n, motion.xy);
    float2 b = product(a, a);
    float2 c = product(b, a);
    float2 d = product(c, a);
    float2 e = product(d, a);
    float2 phase = motion.zw;
    float2 rev = phase * float2(1.0, -1.0);
    float2 twice = product(phase, phase);
    float push = clamp(dot(pointer, n), 0.0, 1.0);
    float mid = 1.0 + 0.052 * product(c, phase).y + 0.022 * product(e, rev).x + 0.05 * push;
    float fold = 0.131 * product(b, rev).y + 0.052 * product(c, twice).x;
    float skew = 0.094 * product(b, rev).x + 0.038 * product(d, phase).y;
    float px = 1.0 / frame.z;
    float first = silk(r - mid - skew * 0.65, 0.012 + abs(fold + 0.32 * skew), 12.0, px);
    float second = silk(r - mid + skew * 0.72, 0.008 + abs(fold - 0.43 * skew), 10.0, px);
    float falloff = 1.0 - smoothstep(0.04, 0.42, abs(r - mid));
    float glow = falloff * falloff * (0.15 + 0.14 * dark);
    float blend = clamp(first + second * 0.83, 0.0, 1.0);
    float3 blue = mix(float3(0.14,0.46,1.0), float3(0.28,0.6,1.0),dark);
    float3 iris = mix(float3(0.52,0.26,0.98), float3(0.72,0.48,1.0),dark);
    float3 cyan = mix(float3(0.0,0.75,0.86), float3(0.16,0.95,1.0),dark);
    float3 color = mix(blue, iris, smoothstep(-0.9, 0.8, -a.x + 0.33 * b.y));
    color = mix(color, cyan, smoothstep(0.52, 1.0, dot(a, float2(0.8,0.6))));
    float shine = smoothstep(0.6, 1.0, product(c,rev).y);
    color = mix(color, float3(0.94,0.99,1.0), dark * (0.23 * shine + 0.25 * blend));
    float alpha = min(1.0, (glow + blend) * (0.73 + 0.26 * frame.w + 0.08 * shine));
    return half4(color * alpha, alpha);
}
"""

/** RuntimeShader is optional. The same polar curves also work on older Android renderers. */
private class OrbitMesh(dark: Boolean, light: Boolean) {
    private val shader = if (!light && isRuntimeShaderSupported()) runCatching {
        RuntimeShader(OrbitShader).apply { setFloatUniform("dark", if (dark) 1f else 0f) }
    }.getOrNull() else null
    private val brush = shader?.asBrush()
    private val count = 112
    private val strands = 16
    private val angles = FloatArray(count) { (it * 2 * PI / count).toFloat() }
    private val dx = FloatArray(count) { cos(angles[it]) }
    private val dy = FloatArray(count) { sin(angles[it]) }
    private val axis = FloatArray(count)
    private val twist = FloatArray(count)
    private val depth = FloatArray(count)
    private val path = Path()
    private val palette = if (dark) listOf(0xff8386ff, 0xff36d9ff, 0xff5080ff, 0xffc49aff, 0xff8872ff, 0xff6abaff, 0xff8386ff)
        else listOf(0xff6056f5, 0xff00bbdb, 0xff2c85ff, 0xff8961f6, 0xff6647fb, 0xff46adff, 0xff6056f5)
    private val spectrum = Brush.sweepGradient(palette.map { Color(it) })
    private val halo = Brush.radialGradient(0f to Color.Transparent, .44f to Color.Transparent,
        .71f to Color(0xff7087ff).copy(alpha = if (dark) .24f else .17f), 1f to Color.Transparent)

    fun draw(scope: DrawScope, phase: Float, live: Float, pulse: Float, opening: Float, touch: Offset?) = with(scope) {
        val radius = size.minDimension * (.337f + live * .009f + .005f * sin(phase * 2) + pulse * .010f)
        val turn = phase - (1f - opening) * 1.66f
        val tilt = touch?.minus(center)?.div(radius) ?: Offset.Zero
        if (shader != null && brush != null) {
            shader.setFloatUniform("frame", center.x, center.y, radius, live)
            shader.setFloatUniform("motion", cos(turn), sin(turn), cos(phase), sin(phase))
            shader.setFloatUniform("pointer", tilt.x, tilt.y)
            drawRect(brush)
        } else {
            drawCircle(halo, size.minDimension / 2, alpha = .7f + live * .3f)
            rotate(-turn * 180f / PI.toFloat()) { curves(radius, phase, tilt) }
        }
        if (pulse > 0f) drawCircle(Color(0xff5aabff), radius * (1.40f - .42f * pulse), alpha = .5f * pulse,
            style = Stroke(1.15.dp.toPx()))
        rotate(phase * 360f / PI.toFloat()) {
            for (j in 0..2) rotate(120f * j) {
                val point = center + Offset(radius * (1.21f + .046f * sin(phase * 3 + j)), 0f)
                val color = if (j == 1) Color(0xff20b8e3) else Color(0xff8073ff)
                drawCircle(color, 6.dp.toPx(), point, .12f * live)
                drawCircle(color, (1.4f + live * 1.1f).dp.toPx(), point, alpha = .42f + .58f * live)
                drawCircle(Color.White, 1.dp.toPx(), point, live)
            }
        }
    }

    private fun DrawScope.curves(radius: Float, phase: Float, tilt: Offset) {
        for (i in 0 until count) {
            val angle = angles[i]
            val pull = (dx[i] * tilt.x + dy[i] * tilt.y).coerceIn(0f, 1f)
            axis[i] = 1f + .052f * sin(3f * angle + phase) + .026f * cos(5f * angle - phase * 2) + .047f * pull
            twist[i] = sin(angle * 2f - phase) * .15f + .057f * cos(3f * angle + phase * 2f)
            depth[i] = .105f * cos(2f * angle - phase) + .043f * sin(4f * angle + phase)
        }
        for (j in 0..strands) {
            val u = j * 2f / strands - 1f
            val v = sin(3.14f * u + phase * 2f)
            path.rewind()
            for (i in 0 until count) {
                val r = radius * (axis[i] + twist[i] * u + depth[i] * v)
                val x = center.x + dx[i] * r
                val y = center.y + dy[i] * r
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            drawPath(path, spectrum, alpha = .36f + .38f * u * u, style = Stroke(.91.dp.toPx()))
        }
    }
}

@Composable
private fun McpOrbit(status: McpStatus, dark: Boolean, light: Boolean, entry: Animatable<Float, AnimationVector1D>,
                     phase: MutableFloatState) {
    val mesh = remember(dark, light) { OrbitMesh(dark, light) }
    var touch by remember { mutableStateOf<Offset?>(null) }
    var gesture by remember { mutableIntStateOf(0) }
    val live by animateFloatAsState(if (status.running) 1f else 0f, Motion.panelToggle(), label = "mcpConnected")
    val pulse = remember { Animatable(0f) }
    LaunchedEffect(status.requests, status.running, gesture, light) {
        if (light) pulse.snapTo(0f)
        else if (status.running || gesture > 0) {
            pulse.snapTo(1f)
            pulse.animateTo(0f, tween(820, easing = LinearOutSlowInEasing))
        }
    }
    val speed by animateFloatAsState(if (status.busy) 2.1f else if (status.running) .65f else .24f,
        Motion.panelToggle(), label = "mcpOrbitSpeed")
    if (!light) LaunchedEffect(Unit) {
        val scale = coroutineContext[MotionDurationScale]
        var previous = withFrameNanos { it }
        while (isActive) {
            val now = withFrameNanos { it }
            val duration = scale?.scaleFactor ?: 1f
            if (duration == 0f) {
                snapshotFlow { scale?.scaleFactor }.first { it != 0f }
                previous = withFrameNanos { it }
                continue
            }
            phase.floatValue = (phase.floatValue + (now - previous).coerceAtMost(50_000_000) * 1e-9f *
                (speed + pulse.value * 1.55f) / duration) % (2 * PI).toFloat()
            previous = now
        }
    }
    Canvas(Modifier.fillMaxHeight().aspectRatio(1f).graphicsLayer {
        val appear = FastOutSlowInEasing.transform(entry.value)
        alpha = (appear * 2f).coerceAtMost(1f)
        scaleX = .72f + .28f * appear
        scaleY = scaleX
    }.pointerInput(light) {
        if (!light) awaitEachGesture {
            touch = awaitFirstDown(requireUnconsumed = false).position
            gesture++
            do {
                val change = awaitPointerEvent().changes.firstOrNull { it.pressed && !it.isConsumed }
                touch = change?.position
            } while (change != null)
        }
    }) { mesh.draw(this, phase.floatValue, live, pulse.value, entry.value, touch) }
}
