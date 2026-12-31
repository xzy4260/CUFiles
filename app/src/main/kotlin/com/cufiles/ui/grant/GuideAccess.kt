package com.cufiles.ui.grant

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.cufiles.core.*
import com.cufiles.data.FileNotices
import com.cufiles.data.GrantStateStore
import com.cufiles.data.BrowserRepositoryFactory
import com.cufiles.data.RootAvailabilityCache
import com.cufiles.data.ShizukuBinderBridge
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.settings.SettingsCard
import com.cufiles.ui.Motion
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.squircle.squircleSurface
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal val GRANT_METHODS_IN_UI = listOf(GrantMethod.NATIVE, GrantMethod.SHIZUKU, GrantMethod.ROOT)
internal val ADVANCED_METHODS_IN_UI = GRANT_METHODS_IN_UI.drop(1)
internal fun shouldRequestGrantOnClick(availability: GrantAvailability?) =
    availability != null && availability !is GrantAvailability.Available

internal val GrantMethod.displayTitle: String get() = when (this) {
    GrantMethod.NATIVE -> "系统原生"
    GrantMethod.SHIZUKU -> "Shizuku"
    GrantMethod.ROOT -> "Root"
    GrantMethod.DHIZUKU -> "Dhizuku"
}

/** 授权互不排斥。按文件管理器的顺序复核，前一项失效后继续尝试其余已授权项。 */
internal suspend fun canReadFiles(
    statuses: Map<GrantMethod, GrantAvailability>,
    rootOnly: Boolean,
    verify: suspend (GrantMethod) -> Boolean,
): Boolean = GRANT_METHODS_IN_UI.any { method ->
    (!rootOnly || method == GrantMethod.ROOT) && statuses[method] is GrantAvailability.Available && verify(method)
}

@Stable
internal class GuideAccess(private val context: Context) {
    private val checks = Mutex()
    private val states = mutableStateMapOf<GrantMethod, GrantAvailability>()
    private val messages = mutableStateMapOf<GrantMethod, String>()
    private val native = GrantMethod.NATIVE
    var requesting by mutableStateOf<GrantMethod?>(null)
        private set
    var verifying by mutableStateOf(false)
        private set
    var refreshing by mutableStateOf(false)
        private set
    var grantEvent by mutableIntStateOf(0)
        private set
    val busy get() = requesting != null || verifying
    val canContinue get() = states.values.any { it is GrantAvailability.Available }
    val connecting get() = states[GrantMethod.SHIZUKU] is GrantAvailability.Connecting
    fun status(method: GrantMethod) = states[method]
    fun message(method: GrantMethod) = messages[method]

    private fun update(method: GrantMethod, state: GrantAvailability) {
        val old = states.put(method, state)
        if (state is GrantAvailability.Available || method == GrantMethod.SHIZUKU &&
            old is GrantAvailability.Unavailable && state !is GrantAvailability.Unavailable) messages.remove(method)
        if (state is GrantAvailability.Available && old != null && old !is GrantAvailability.Available) grantEvent++
        if (method == GrantMethod.ROOT) RootAvailabilityCache.update(state is GrantAvailability.Available)
        if (old != state) GrantStateStore.recordHealth(context, mapOf(method to state))
    }

    private fun readNative() {
        val permission = GrantProbe.probeNativePermission(context)
        AccessModes.nativePermission = permission
        update(native, NativePermissionPolicy.availability(Build.VERSION.SDK_INT, permission))
    }

    fun startNativeRequest(): Boolean {
        if (busy || states[native] is GrantAvailability.Available) return false
        messages.remove(native)
        requesting = native
        return true
    }

    fun nativeResult(error: String? = null) {
        readNative()
        if (states[native] !is GrantAvailability.Available) {
            messages[native] = error ?: "尚未授权，可再次申请存储权限。"
        }
        requesting = null
    }

    suspend fun refresh(waitForService: Boolean = false, shizukuOnly: Boolean = false) = checks.withLock {
        refreshing = true
        try {
            if (!shizukuOnly) readNative()
            for (method in ADVANCED_METHODS_IN_UI) {
                if (shizukuOnly && method != GrantMethod.SHIZUKU) continue
                val state = GrantProbe.accessStatus(method, waitForService)
                currentCoroutineContext().ensureActive()
                update(method, state)
            }
        } finally { refreshing = false }
    }

    suspend fun request(method: GrantMethod) {
        if (busy || method !in ADVANCED_METHODS_IN_UI || states[method] is GrantAvailability.Available) return
        requesting = method
        messages.remove(method)
        try {
            checks.withLock {
                if (method == GrantMethod.SHIZUKU) update(method, GrantProbe.accessStatus(method))
                if (!shouldRequestGrantOnClick(states[method])) return@withLock
                val result = GrantProbe.requestGrant(context, method)
                currentCoroutineContext().ensureActive()
                when (result) {
                    GrantResult.Granted -> update(method, GrantAvailability.Available)
                    GrantResult.Cancelled -> messages[method] = "已取消授权，可稍后重试。"
                    is GrantResult.Denied -> {
                        // A service may still be running after a user denies a request.
                        update(method, if (method == GrantMethod.SHIZUKU) GrantProbe.accessStatus(method)
                            else GrantAvailability.Unavailable(result.reason))
                        if (states[method] is GrantAvailability.Available) return@withLock
                        messages[method] = when (method) {
                            GrantMethod.ROOT -> "未获得 Root 权限，请检查设备和授权管理器。"
                            else -> when {
                                "未运行" in result.reason -> "在 Shizuku 中启动服务后，返回此页授权。"
                                "未安装" in result.reason -> "请安装并启动 Shizuku 后再试。"
                                else -> result.reason.take(120).ifBlank { "请检查 Shizuku 服务和授权状态。" }
                            }
                        }
                    }
                }
            }
        } finally { requesting = null }
    }

    suspend fun verify(): Boolean {
        if (busy) return false
        verifying = true
        return try {
            checks.withLock {
                readNative()
                canReadFiles(states.toMap(), BrowserRepositoryFactory.defaultRootOnly()) { method ->
                    val works = GrantProbe.verifyChannel(context, method).isWorking
                    currentCoroutineContext().ensureActive()
                    if (!works) {
                        update(method, GrantAvailability.Unavailable("无法读取目录"))
                        messages[method] = "无法读取共享目录，请检查权限后重试。"
                    }
                    works
                }
            }
        } finally { verifying = false }
    }
}

/** 同一组监听器跨越授权、准备就绪两个步骤，退场中的内容不再接收事件。 */
@Composable
internal fun ObserveGuideAccess(access: GuideAccess) {
    val scope = rememberCoroutineScope()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scope.launch { access.refresh() } }
    DisposableEffect(access) {
        val listener: () -> Unit = { scope.launch { access.refresh(waitForService = true, shizukuOnly = true) } }
        ShizukuBinderBridge.addOnBinderReceived(listener)
        onDispose { ShizukuBinderBridge.removeOnBinderReceived(listener) }
    }
    LaunchedEffect(access.connecting) {
        if (access.connecting) {
            delay(ShizukuBinderBridge.GRACE_WINDOW_MS)
            access.refresh(shizukuOnly = true)
        }
    }
}

/** 注册在引导宿主，系统设置打开时旋转屏幕不会丢失回调。 */
@Composable
internal fun rememberStorageRequest(access: GuideAccess): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val modern = NativePermissionPolicy.usesManageAllChannel(Build.VERSION.SDK_INT)
    var asked by rememberSaveable { mutableStateOf(false) }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { access.nativeResult() }
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked = true
        access.nativeResult()
    }
    val useDetails = !modern && asked && activity?.shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE) == false
    return request@{
        if (!access.startNativeRequest()) return@request
        if (!modern && !useDetails) {
            runCatching { legacy.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)) }
                .onFailure { access.nativeResult("无法请求权限，请在应用信息中开启存储权限。") }
            return@request
        }
        val pkg = Uri.fromParts("package", context.packageName, null)
        val options = buildList {
            if (modern) {
                add(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg))
                add(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
            add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg))
        }
        if (options.none { runCatching { settings.launch(it) }.isSuccess }) {
            access.nativeResult("无法打开系统设置，请在应用信息中开启存储权限。")
        }
    }
}

@Composable
internal fun AccessOptions(access: GuideAccess, compact: Boolean, requestStorage: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MiuixTheme.colorScheme
    val modern = NativePermissionPolicy.usesManageAllChannel(Build.VERSION.SDK_INT)
    val entrance = remember { Animatable(0f) }
    val lightweight = com.cufiles.data.AppSettings.lightRendering
    LaunchedEffect(Unit) {
        if (lightweight) entrance.snapTo(1f)
        else entrance.animateTo(1f, tween(610, easing = LinearEasing))
    }
    fun Modifier.arrive(offset: Float) = graphicsLayer {
        val fraction = ((entrance.value - offset) / .74f).coerceIn(0f, 1f)
        val remaining = 1f - FastOutSlowInEasing.transform(fraction)
        translationY = 28.dp.toPx() * remaining
        scaleX = 1f - .035f * remaining
        scaleY = scaleX
    }
    val nativeDescription = when {
        access.status(GrantMethod.NATIVE) is GrantAvailability.Available && !modern &&
            context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED -> "仅可读取共享存储"
        modern -> "管理共享存储中的文件"
        else -> "读取和写入共享存储"
    }
    SettingsCard(Modifier.arrive(0f)) {
        GrantRow(GrantMethod.NATIVE, nativeDescription, access, compact, requestStorage)
    }
    SettingsCard(Modifier.arrive(.13f)) {
        for (method in ADVANCED_METHODS_IN_UI) {
            if (method == GrantMethod.ROOT) HorizontalDivider(Modifier.padding(start = 68.dp, end = 16.dp), color = colors.dividerLine)
            val status = access.status(method)
            val summary = when {
                method == GrantMethod.ROOT -> "访问受保护的系统目录"
                status is GrantAvailability.Connecting -> "正在连接服务…"
                status is GrantAvailability.Unavailable -> when {
                    "未安装" in status.reason -> "需要先安装 Shizuku"
                    "未运行" in status.reason -> "需要先启动 Shizuku"
                    else -> "服务暂不可用"
                }
                else -> "访问部分受限目录"
            }
            GrantRow(method, summary, access, compact) { scope.launch { access.request(method) } }
        }
    }
    val rootOnly by com.cufiles.data.AppSettings.rootOnlyMode.collectAsState()
    val exclusive = rootOnly && access.status(GrantMethod.ROOT) is GrantAvailability.Available
    Text(if (exclusive) "已开启「仅使用 Root 权限」，可在设置中关闭。" else
        "优先使用系统原生权限。遇到受限目录，会依次尝试已授权的 Shizuku 和 Root。",
        style = MiuixTheme.textStyles.footnote1, color = colors.onSurfaceVariantSummary,
        modifier = Modifier.fillMaxWidth().arrive(.25f).padding(horizontal = 24.dp, vertical = 4.dp))
}

@Composable
private fun GrantRow(method: GrantMethod, description: String, access: GuideAccess, compact: Boolean, request: () -> Unit) {
    val colors = MiuixTheme.colorScheme
    val state = access.status(method)
    val granted = state is GrantAvailability.Available
    val pending = access.requesting == method
    val failure = access.message(method)
    val tight = compact || LocalDensity.current.fontScale > 1.15f
    val buttonState = when {
        pending -> ActionState.Requesting
        granted -> ActionState.Granted
        else -> ActionState.Request
    }
    Column(Modifier.animateContentSize(Motion.shift())) {
        BasicComponent(title = method.displayTitle, summary = description,
            insideMargin = PaddingValues(horizontal = if (tight) 13.dp else 16.dp, vertical = if (compact) 12.dp else 17.dp),
            startAction = {
                Box(Modifier.size(if (tight) 34.dp else 40.dp).squircleSurface(colors.primary.copy(alpha = .11f), 13.dp),
                    contentAlignment = Alignment.Center) {
                    GrantMethodIcon(method, null, size = if (tight) 21.dp else 24.dp, tint = colors.primary)
                }
            },
            endActions = {
                Box(Modifier.widthIn(min = if (tight) 64.dp else 76.dp).heightIn(min = 40.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }, contentAlignment = Alignment.Center) {
                    AnimatedContent(targetState = buttonState, contentAlignment = Alignment.Center,
                        transitionSpec = {
                            (scaleIn(Motion.folme(damping = .72f, response = .38f), initialScale = .65f) + fadeIn(tween(125))) togetherWith
                                (scaleOut(tween(125), targetScale = .7f) + fadeOut(tween(100)))
                        }, label = "permissionResult") { action ->
                        when (action) {
                            ActionState.Granted -> Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                CuIcon(CuSymbols.check, null, tint = colors.primary, size = 18.dp)
                                Text("已授权", color = colors.primary, style = MiuixTheme.textStyles.body2)
                            }
                            ActionState.Requesting -> CircularProgressIndicator(size = 20.dp,
                                modifier = Modifier.semantics { contentDescription = "正在请求${method.displayTitle}权限" })
                            ActionState.Request -> GrantActionButton(
                                text = if (failure == null) "授权" else "重试",
                                modifier = Modifier.semantics { contentDescription = "授予${method.displayTitle}权限" },
                                compact = true, enabled = !access.busy && state != null,
                                emphasis = if (method == GrantMethod.NATIVE) GrantActionEmphasis.Primary else GrantActionEmphasis.Secondary,
                                onClick = request,
                            )
                        }
                    }
                }
            })
        if (failure != null) Text(failure, color = colors.error, style = MiuixTheme.textStyles.footnote1,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite })
    }
}

private enum class ActionState { Request, Requesting, Granted }

@Composable
internal fun OptionalNotifications() {
    if (Build.VERSION.SDK_INT < 33) return
    val context = LocalContext.current
    fun allowed() = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var enabled by remember { mutableStateOf(allowed()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        enabled = it
        asked = true
        FileNotices.markPermissionAsked(context)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { enabled = allowed() }
    SettingsCard {
        ArrowPreference(title = "任务通知（可选）", summary = when {
            enabled -> "已允许显示文件操作进度与结果"
            asked -> "通知未开启，可稍后在系统设置中调整"
            else -> "显示文件操作进度与结果，可稍后开启"
        }, enabled = !enabled && !asked, onClick = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) })
    }
}
