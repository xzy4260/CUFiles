package com.cufiles.ui.browser

import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.pagerGestureOverride
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.cufiles.ui.Dimens
import com.cufiles.ui.Motion
import com.cufiles.core.FileLocation
import com.cufiles.core.SizeText
import com.cufiles.core.Slot
import com.cufiles.data.*
import com.cufiles.ui.components.*
import com.cufiles.ui.glass.CuGlassBottomSheet
import com.cufiles.ui.glass.CuGlassDialog
import com.cufiles.ui.glass.LocalCuGlassMenuBackdropHost
import com.cufiles.ui.glass.isGlassFeatureEnabled
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled
import top.yukonga.miuix.kmp.glass.GlassPopup
import top.yukonga.miuix.kmp.glass.GlassPopupDefaults
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.PopupLayout

/** 从点击时开始解析，不等 Glass 面板首次测量。退场期间仍可读取同一份快照。 */
private class PreviewSession(val entry: FileEntry) {
    var file: File? = null
    var info by mutableStateOf<ApkPreviewData?>(null)
    var signature by mutableStateOf<ApkSignature?>(null)
    var error by mutableStateOf<String?>(null)
    var handedOff = false

    suspend fun load(context: android.content.Context) {
        try {
            signature = withContext(Dispatchers.IO) {
                val folder = File(context.cacheDir, "open_staging").apply { mkdirs() }
                val snapshot = File.createTempFile("apk-preview-", ".apk", folder)
                file = snapshot
                ApkInspector.snapshot(context, entry, snapshot)
                withApkFiles(snapshot, entry.extension, folder) { files ->
                    val details = ApkInspector.inspect(context, files)
                    withContext(Dispatchers.Main.immediate) { info = details }
                    val result = ApkInspector.signing(context, files.base)
                    if (files.split == null) result else result.copy(status = "主包 · ${result.status}")
                }
            }
            awaitCancellation()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message?.take(120) ?: "无法读取此 APK"
        } finally {
            // 安装器可能在 Activity 返回后才读取 URI，交接的副本由暂存目录清理。
            if (!handedOff) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { file?.delete() }
        }
    }
}

@Composable
internal fun ApkPreview(entry: FileEntry?, browser: BrowserState?, onDismiss: () -> Unit, message: (String) -> Unit) {
    var held by remember { mutableStateOf<FileEntry?>(null) }
    SideEffect { if (entry != null) held = entry }
    val shown = entry ?: held ?: return
    val latest by rememberUpdatedState(entry)
    val host = LocalCuGlassMenuBackdropHost.current
    fun dismissed() { if (latest == null) held = null }
    key(shown) {
        val context = LocalContext.current.applicationContext
        val session = remember { PreviewSession(shown) }
        val hint = remember { CuCopyPathHintState() }
        LaunchedEffect(session) { session.load(context) }
        val content: @Composable () -> Unit = {
            // Miuix 的轻量圆角模式减少滑动时相邻页和菜单的离屏图层。
            CompositionLocalProvider(LocalSquircleEnabled provides false, LocalCopyHint provides hint) {
                ApkBody(session, browser, message)
            }
        }
        Box {
            if (isGlassFeatureEnabled() && host != null) {
                CuGlassBottomSheet(show = entry != null, title = null, backdrop = host.backdrop, enableNestedScroll = false,
                    modifier = Modifier.operationHandle(), handleColor = Color.White,
                    onDismissRequest = onDismiss, onDismissed = ::dismissed) { padding ->
                    Box(Modifier.padding(padding)) { content() }
                }
            } else {
                OverlayBottomSheet(show = entry != null, title = null, enableNestedScroll = false, onDismissRequest = onDismiss,
                    modifier = Modifier.operationHandle(), onDismissFinished = ::dismissed,
                    backgroundColor = MiuixTheme.colorScheme.surfaceVariant, dragHandleColor = Color.White) {
                    content()
                }
            }
            CuCopyPathHintHost(hint, message = "已复制")
        }
    }
}

private val LocalCopyHint = staticCompositionLocalOf<CuCopyPathHintState?> { null }

@Suppress("DEPRECATION")
@Composable
private fun Modifier.copyOnHold(value: String): Modifier {
    val hint = LocalCopyHint.current ?: return this
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    fun copy(point: Offset) {
        clipboard.setText(androidx.compose.ui.text.AnnotatedString(value))
        coordinates?.takeIf { it.isAttached }?.let { hint.show(Rect(it.localToWindow(point), 1f)) }
    }
    return onGloballyPositioned { coordinates = it }.semantics {
        onLongClick("复制") { copy(Offset.Zero); true }
    }.pointerInput(value) { detectTapGestures(onLongPress = { copy(it) }) }
}

@Suppress("DEPRECATION")
@Composable
private fun ApkBody(session: PreviewSession, browser: BrowserState?, message: (String) -> Unit) {
    val context = LocalContext.current
    val colors = MiuixTheme.colorScheme
    val scope = rememberCoroutineScope()
    val info = session.info
    val signing = session.signature
    val error = session.error
    var saving by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(ApkPage.INFO) }
    var radialMenu by remember { mutableStateOf(false) }
    val tabs = rememberPagerState { if (info?.split == null) ApkSection.PARTS.ordinal else ApkSection.entries.size }
    val sectionScroll = List(ApkSection.entries.size) { rememberScrollState() }
    val menuScroll = rememberScrollState()
    val permissionList = rememberLazyListState()
    var filter by remember { mutableStateOf("") }
    fun back() {
        radialMenu = page == ApkPage.MENU
        page = page.parent
    }
    // 在库的面板内注册，比外层的下拉关闭处理更靠近内容。手柄不使用系统返回回调。
    NavigationBackHandler(state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = page != ApkPage.INFO && !conflict, onBackCompleted = ::back)
    var installing by remember { mutableStateOf(false) }
    val downloads = remember { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }

    fun launchInstaller() {
        val source = session.file ?: return
        try {
            context.startActivity(ApkInspector.installIntent(context, source))
            session.handedOff = true
        } catch (_: Exception) {
            message("无法启动系统安装器")
        } finally { installing = false }
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()) launchInstaller()
        else { installing = false; message("未获得安装授权") }
    }
    fun install() {
        if (installing || info?.split != null) return
        installing = true
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            try {
                settings.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
            } catch (_: Exception) { launchInstaller() }
        } else launchInstaller()
    }

    fun export(policy: IconConflict) {
        val bitmap = info?.icon ?: return
        if (saving) return
        conflict = false
        saving = true
        scope.launch {
            try {
                val target = withContext(Dispatchers.IO) {
                    IconExport.save(downloads, info.label, policy) { out ->
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "无法编码图标" }
                    }
                }
                if (target == null) { conflict = true; return@launch }
                FileNotices.result("提取应用图标", "Download/${target.name}")
                MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf("image/png"), null)
                val parent = FileLocation.LocalPath.of(downloads.path)
                for (slot in Slot.entries) if (browser != null && browser.current(slot) == parent) {
                    browser.markChanged(slot, parent, setOf(target.name))
                    browser.refreshPane(slot, preserveHighlights = true)
                }
                message("已保存到 Download/${target.name}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FileNotices.result("提取应用图标", "无法保存到 Download", failed = true)
                message("图标保存失败，请检查 Download 目录和存储权限")
            } finally { saving = false }
        }
    }

    val density = LocalDensity.current
    val permissions by produceState<List<ApkPermission>?>(null, info) {
        if (info != null) value = withContext(Dispatchers.IO) { ApkInspector.permissions(context, info.permissions) }
    }
    // 进场即使用最终尺寸，解析结束、签名回填、切换页签都不推动底部操作区。
    BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp)) {
        val scale = density.fontScale.coerceIn(1f, 1.65f)
        val panelHeight = (514.dp + 215.dp * (scale - 1f)).coerceAtMost(maxHeight * .93f)
        val panelWidthPx = constraints.maxWidth.coerceAtLeast(1)
        val buttonOrigin = remember { mutableStateOf(TransformOrigin(.25f, .95f)) }
        val panelOrigin = remember { mutableStateOf(Offset.Zero) }
        val frame = Modifier.fillMaxWidth().height(panelHeight).clipToBounds()
        if (info == null) {
            val indicator = remember { Animatable(0f) }
            LaunchedEffect(error) {
                if (error == null) kotlinx.coroutines.delay(Motion.LoadingBarDelay)
                indicator.animateTo(1f, Motion.standard(Motion.ItemExit))
            }
            Column(frame.graphicsLayer { alpha = indicator.value }.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                if (error == null) CircularProgressIndicator(size = 26.dp)
                else CuIcon(CuSymbols.statusError, null, tint = colors.error, size = 34.dp)
                Spacer(Modifier.height(14.dp))
                Text(error ?: "正在读取安装包…", style = MiuixTheme.textStyles.body1, textAlign = TextAlign.Center)
                Text(session.entry.name, modifier = Modifier.padding(top = 6.dp), style = MiuixTheme.textStyles.footnote1,
                    color = colors.onSurfaceVariantSummary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        } else {
            val arrival = remember { Animatable(0f) }
            LaunchedEffect(Unit) { arrival.animateTo(1f, Motion.standard(Motion.StateChange)) }
            AnimatedContent(page, modifier = frame.onGloballyPositioned { panelOrigin.value = it.positionInWindow() }
                .graphicsLayer {
                    alpha = arrival.value
                    translationY = (1f - arrival.value) * 12.dp.toPx()
                },
                transitionSpec = {
                    // 两页同轨移动，避免半透明的正文重叠穿透。子页仅做横向过渡。
                    val motion = Motion.standard<androidx.compose.ui.unit.IntOffset>(Motion.ContentFade)
                    when {
                        initialState == ApkPage.INFO && targetState == ApkPage.MENU ->
                            EnterTransition.None togetherWith fadeOut(Motion.standard(Motion.ItemExit))
                        initialState == ApkPage.MENU && targetState == ApkPage.INFO -> {
                            // 菜单始终在上层收回。先让菜单文字淡出，再让底下的详情显现。
                            val restore = tween<Float>(Motion.StateChange, delayMillis = Motion.ContentFade / 4, easing = Motion.Standard)
                            (fadeIn(restore) togetherWith ExitTransition.None).apply { targetContentZIndex = -1f }
                        }
                        else -> {
                            val direction = if (targetState == initialState.parent) -1 else 1
                            slideInHorizontally(motion) { direction * it } togetherWith
                                slideOutHorizontally(motion) { -direction * it }
                        }
                    }.using(null)
                }, label = "apkPage") { current ->
                val menuReveal = current == ApkPage.MENU && radialMenu
                val visible = if (menuReveal) transition.animateFloat(transitionSpec = {
                    Motion.standard(if (targetState == EnterExitState.Visible) Motion.PageEnter else Motion.ContentFade)
                }, label = "apkReveal") { if (it == EnterExitState.Visible) 1f else 0f } else null
                Column(Modifier.fillMaxSize().then(if (menuReveal) Modifier.graphicsLayer {
                    val progress = visible?.value ?: 1f
                    transformOrigin = buttonOrigin.value
                    scaleX = .42f + progress * .58f
                    scaleY = scaleX
                    alpha = (progress * 3f).coerceIn(0f, 1f)
                } else Modifier).padding(horizontal = Dimens.screenHorizontalPadding)) {
                    if (current != ApkPage.INFO) ApkPageTitle(current, ::back)
                    when (current) {
                        ApkPage.INFO -> ApkOverview(info, signing, saving, tabs, sectionScroll,
                            permissions = { page = ApkPage.PERMISSIONS },
                            exportIcon = { export(IconConflict.ASK) },
                            buttonPosition = { point ->
                                val local = point - panelOrigin.value
                                buttonOrigin.value = TransformOrigin((local.x / panelWidthPx).coerceIn(0f, 1f),
                                    (local.y / with(density) { panelHeight.toPx() }).coerceIn(0f, 1f))
                            }, openTools = { radialMenu = true; page = ApkPage.MENU },
                            installing = installing, install = ::install)
                        ApkPage.PERMISSIONS -> ApkPermissions(permissions, permissionList, filter) { filter = it }
                        ApkPage.MENU -> ApkMenu(menuScroll, { visible?.value ?: 1f }, { radialMenu = false; page = it })
                        else -> ApkToolPage(current, info, signing, requireNotNull(session.file), downloads, browser, message)
                    }
                }
            }
        }
    }
    if (info != null) {
        CuGlassDialog(show = conflict, centered = true, title = "文件已存在",
            summary = "Download 中已有「${IconExport.name(info.label)}」",
            onDismissRequest = { conflict = false }, onDismissFinished = { }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { export(IconConflict.KEEP_BOTH) }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary()) { Text("共存") }
                Button(onClick = { export(IconConflict.REPLACE) }, modifier = Modifier.fillMaxWidth()) { Text("覆盖", color = colors.error) }
                Button(onClick = { conflict = false; message("已跳过") }, modifier = Modifier.fillMaxWidth()) { Text("跳过") }
            }
        }
    }
}

@Composable
private fun ApkPageTitle(page: ApkPage, back: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 46.dp), contentAlignment = Alignment.Center) {
        if (page != ApkPage.INFO) IconButton(onClick = back, modifier = Modifier.align(Alignment.CenterStart)) {
            CuIcon(CuSymbols.back, "返回上页", size = 21.dp)
        }
        Text(page.title, style = MiuixTheme.textStyles.title4, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 42.dp))
    }
}

@Composable
internal fun apkCardColors() = with(MiuixTheme.colorScheme) {
    CardDefaults.defaultColors(color = if (surface.luminance() < .5f) Color(0xFF424242) else surfaceContainer,
        contentColor = onSurface)
}

private enum class ApkSection(val label: String) {
    SUMMARY("基本信息"), DETAILS("详细信息"), CERTIFICATES("签名证书"), PARTS("分包清单")
}

@Composable
private fun ColumnScope.ApkOverview(
    info: ApkPreviewData, signing: ApkSignature?, saving: Boolean, tabs: PagerState, sectionScroll: List<ScrollState>,
    permissions: () -> Unit, exportIcon: () -> Unit,
    buttonPosition: (Offset) -> Unit, openTools: () -> Unit, installing: Boolean, install: () -> Unit,
) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    val small = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() < 520.dp }
    val spacing = if (small) 6.dp else 12.dp
    val iconSize = if (small) 42.dp else 64.dp
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = spacing),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        if (info.icon != null) ApkIcon(info.icon, iconSize, !saving, exportIcon)
        else CuIcon(CuSymbols.file, null, size = iconSize, tint = colors.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(info.label, modifier = Modifier.copyOnHold(info.label), style = if (small) styles.title4 else styles.title3, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (saving) "正在保存图标…" else info.packageName, modifier = Modifier.copyOnHold(info.packageName), style = styles.body2,
                color = if (saving) colors.primary else colors.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        CopyApkValue(info.packageName, "复制包名")
    }
    CuInfoTabs(remember(info.split) {
        if (info.split != null) listOf("概览", "详情", "证书", "分包")
        else ApkSection.entries.take(ApkSection.PARTS.ordinal).map { it.label }
    }, tabs, if (small) 38.dp else 44.dp)
    // 三页内容都很短，切到中间页时无需临时创建或销毁最远一页。
    val fling = PagerDefaults.flingBehavior(state = tabs, snapAnimationSpec = PagerNavigationSpringSpec)
    HorizontalPager(state = tabs, flingBehavior = fling, userScrollEnabled = false,
        pageNestedScrollConnection = PagerGestureNestedScrollConnection,
        modifier = Modifier.weight(1f).fillMaxWidth().padding(vertical = spacing).pagerGestureOverride(tabs, fling)
        .clip(RoundedCornerShape(Dimens.paneCardCornerRadius)),
        verticalAlignment = Alignment.Top, pageSpacing = Dimens.screenHorizontalPadding, beyondViewportPageCount = 2,
        key = { ApkSection.entries[it].name }) { index ->
        if (ApkSection.entries[index] == ApkSection.PARTS) {
            val split = info.split ?: return@HorizontalPager
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { InfoCard { ApkRow("主包", split.baseName) } }
                items(split.names.size) { i -> InfoCard { ApkRow("分包 ${i + 1}", split.names[i]) } }
                if (split.skipped > 0) item {
                    Text("另有 ${split.skipped} 个 APK 未计入本组", style = styles.footnote1, color = colors.onSurfaceVariantSummary)
                }
            }
            return@HorizontalPager
        }
        Column(Modifier.fillMaxSize().overScrollVertical().verticalScroll(sectionScroll[index], overscrollEffect = null), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (ApkSection.entries[index]) {
                ApkSection.SUMMARY -> {
                    InfoCard {
                        info.split?.let { ApkRow("分包格式", "${it.type} · ${it.names.size + 1} 个 APK") }
                        ApkRow("版本名称", info.version)
                        ApkRow("版本代码", info.versionCode.toString())
                        ApkRow("目标 SDK", info.targetSdk.toString())
                        ApkRow("最小 SDK", info.minSdk.toString())
                        ApkRow("安装包大小", remember(info.bytes) { SizeText.formatSize(info.bytes).replace(Regex("(?<=\\d)(?=[A-Za-z])"), " ") })
                    }
                    InfoCard {
                        SignatureRow(signing)
                        ApkRow("加固状态", info.protection)
                    }
                }
                ApkSection.DETAILS -> {
                    Card(Modifier.fillMaxWidth(), insideMargin = PaddingValues(0.dp), colors = apkCardColors()) {
                        ArrowPreference(title = "声明权限", onClick = permissions,
                            startAction = { CuIcon(CuSymbols.lock, null, tint = colors.primary, size = 21.dp) },
                            endActions = { Text("${info.permissions.size} 项", style = styles.body2, color = colors.primary) })
                    }
                    InfoCard {
                        ApkRow("可调试", if (info.debuggable) "是" else "否")
                        ApkRow("DEX 文件", "${info.dexCount} 个")
                        ApkRow("精确大小", remember(info.bytes) {
                            java.text.NumberFormat.getIntegerInstance(java.util.Locale.US).format(info.bytes) + " 字节"
                        })
                        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.onSurface.copy(alpha = .1f))
                        val abis = info.abis.joinToString("  ·  ").ifBlank { "未包含原生库" }
                        Text("处理器架构", modifier = Modifier.copyOnHold(abis), style = styles.body2, color = colors.onSurface.copy(alpha = .74f))
                        Text(abis, style = styles.body2, modifier = Modifier.copyOnHold(abis).padding(top = 6.dp, bottom = 5.dp))
                    }
                }
                ApkSection.CERTIFICATES -> Certificates(signing)
                ApkSection.PARTS -> Unit
            }
        }
    }
    if (info.split != null) {
        Text("仅查看分包信息 · 签名核验范围为主包", style = styles.footnote1,
            color = colors.onSurfaceVariantSummary, modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 6.dp))
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = openTools, modifier = Modifier.weight(1f).onGloballyPositioned {
            buttonPosition(it.positionInWindow() + Offset(it.size.width / 2f, it.size.height / 2f))
        }) {
            CuIcon(CuSymbols.gridView, null, size = 18.dp)
            Spacer(Modifier.width(7.dp))
            Text("功能", style = styles.button)
        }
        Button(onClick = install, enabled = !installing, modifier = Modifier.weight(1f),
            colors = ButtonDefaults.buttonColorsPrimary()) { Text("安装", style = styles.button) }
    }
}

@Composable
private fun InfoCard(content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), cornerRadius = Dimens.paneCardCornerRadius, colors = apkCardColors(),
        insideMargin = PaddingValues(horizontal = Dimens.cardInsidePadding, vertical = 9.dp), content = content)
}

@Suppress("DEPRECATION")
@Composable
private fun CopyApkValue(value: String, label: String) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    IconButton(onClick = { clipboard.setText(androidx.compose.ui.text.AnnotatedString(value)) },
        minWidth = 40.dp, minHeight = 40.dp) {
        CuIcon(CuSymbols.copy, label, tint = MiuixTheme.colorScheme.onSurfaceVariantSummary, size = 19.dp)
    }
}

@Composable
private fun SignatureRow(signing: ApkSignature?) {
    Crossfade(signing, animationSpec = Motion.standard(Motion.ItemExit), label = "apkSigning") { current ->
        ApkRow("签名状态", current?.status ?: "验证中…", current?.debug == true)
    }
}

@Composable
private fun Certificates(signing: ApkSignature?) {
    val colors = MiuixTheme.colorScheme
    val styles = MiuixTheme.textStyles
    InfoCard { SignatureRow(signing) }
    if (signing != null && signing.certificates.isEmpty()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            CuIcon(CuSymbols.document, null, tint = colors.onSurfaceVariantSummary, size = 32.dp)
            Text(if (signing.unsigned) "此安装包没有可显示的签名证书" else "未能读取签名证书",
                color = colors.onSurfaceVariantSummary, style = styles.body2)
        }
    }
    signing?.certificates?.forEachIndexed { index, (subject, fingerprint) ->
        InfoCard {
            val label = if (signing.certificates.size > 1) "证书主体 ${index + 1}" else "证书主体"
            Text(label, style = styles.footnote1, color = colors.onSurface.copy(alpha = .72f), modifier = Modifier.padding(top = 4.dp))
            Text(subject, style = styles.body2, modifier = Modifier.copyOnHold(subject).padding(top = 5.dp, bottom = 11.dp))
            HorizontalDivider(color = colors.onSurface.copy(alpha = .1f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("SHA-256", style = styles.footnote1, color = colors.onSurface.copy(alpha = .72f), modifier = Modifier.weight(1f))
                CopyApkValue(fingerprint, "复制证书指纹")
            }
            val lines = remember(fingerprint) { fingerprint.split(':').chunked(8).joinToString("\n") { it.joinToString(":") } }
            Text(lines, style = styles.body2.copy(fontFamily = FontFamily.Monospace, lineHeight = 21.sp),
                modifier = Modifier.copyOnHold(fingerprint).padding(bottom = 5.dp))
        }
    }
}

@Composable
internal fun ApkRow(label: String, text: String, debug: Boolean = false) {
    val colors = MiuixTheme.colorScheme
    Row(Modifier.fillMaxWidth().copyOnHold(text).heightIn(min = 36.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MiuixTheme.textStyles.body2, color = colors.onSurface.copy(alpha = .74f))
        Spacer(Modifier.width(12.dp))
        Text(text, style = MiuixTheme.textStyles.body2, color = colors.onSurface, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        if (debug) {
            Spacer(Modifier.width(8.dp))
            Badge(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                Text("debug", color = colors.onPrimaryContainer, style = MiuixTheme.textStyles.footnote2,
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp))
            }
        }
    }
}

@Composable
private fun ApkPermissions(items: List<ApkPermission>?, list: androidx.compose.foundation.lazy.LazyListState,
                           filter: String, onFilter: (String) -> Unit) {
    val colors = MiuixTheme.colorScheme
    if (items == null) { CircularProgressIndicator(size = 22.dp); return }
    if (items.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("此 APK 没有声明所需权限", color = colors.onSurfaceVariantSummary) }
        return
    }
    var focused by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    InputField(query = filter, onQueryChange = { onFilter(it); list.requestScrollToItem(0) },
        label = "搜索 ${items.size} 项权限", expanded = focused, onExpandedChange = { focused = it },
        onSearch = { focus.clearFocus() }, color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    val rows = remember(items, filter) { items.filter { it.name.contains(filter.trim(), true) || it.label.contains(filter.trim(), true) } }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.isEmpty()) item { Text("未找到匹配权限", color = colors.onSurfaceVariantSummary) }
        items(rows, key = { it.name }) { permission ->
            Card(Modifier.fillMaxWidth().animateItem(), colors = apkCardColors(), insideMargin = PaddingValues(Dimens.cardInsidePadding)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(permission.label, style = MiuixTheme.textStyles.body1, modifier = Modifier.weight(1f).copyOnHold(permission.label))
                    permission.protection?.let {
                        Badge(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
                            Text(it, style = MiuixTheme.textStyles.footnote2, color = colors.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 3.dp, vertical = 2.dp))
                        }
                    }
                }
                Text(permission.name, style = MiuixTheme.textStyles.footnote1, color = colors.onSurface.copy(alpha = .7f),
                    modifier = Modifier.copyOnHold(permission.name).padding(top = 4.dp))
                permission.description?.let { Text(it, style = MiuixTheme.textStyles.body2, modifier = Modifier.copyOnHold(it).padding(top = 4.dp)) }
            }
        }
    }
}

@Composable
private fun ApkIcon(bitmap: Bitmap, size: Dp, enabled: Boolean, save: () -> Unit) {
    val visible = remember { mutableStateOf(false) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    var anchor by remember { mutableStateOf(Rect.Zero) }
    val host = LocalCuGlassMenuBackdropHost.current
    val density = LocalDensity.current
    val guard = com.cufiles.ui.glass.LocalPopupTapGuard.current
    fun show(offset: Offset) {
        if (!enabled) return
        guard?.opened()
        anchor = Rect(origin + offset, with(density) { 2.dp.toPx() })
        visible.value = true
    }
    Image(remember(bitmap) { bitmap.asImageBitmap() }, "应用图标", Modifier.size(size).onGloballyPositioned { origin = it.positionInWindow() }
        .semantics {
            role = Role.Button
            onClick("提取应用图标") { val c = with(density) { size.toPx() / 2 }; show(Offset(c, c)); true }
        }.pointerInput(enabled) { detectTapGestures { show(it) } })
    val groups = listOf(CuContextMenuGroup(listOf(CuContextMenuItem("提取应用图标", CuSymbols.save, onClick = save))))
    val hide = { visible.value = false }
    if (host != null && isGlassFeatureEnabled()) {
        PopupLayout(visible, enableWindowDim = false) {
            Box(Modifier.fillMaxSize()) {
                GlassPopup(show = visible.value, onDismissRequest = hide, anchorBounds = anchor, backdrop = host.backdrop,
                    visuals = GlassPopupDefaults.visuals(containerColor = MiuixTheme.colorScheme.surfaceContainerHigh)) {
                    CuContextMenuContent(groups, hide)
                }
            }
        }
    } else CuContextMenuFallbackPanel(visible.value, anchor, groups, hide)
}
