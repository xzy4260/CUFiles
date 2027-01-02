package com.cufiles.ui.picker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cufiles.applyHighestRefreshRateMode
import com.cufiles.core.AccessModes
import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.AppSettings
import com.cufiles.data.BrowserRepositoryFactory
import com.cufiles.data.NativePermissionProbe
import com.cufiles.provider.DocumentRoot
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.ExitConfirmation
import com.cufiles.ui.ExitOutcome
import com.cufiles.ui.browser.BrowserState
import com.cufiles.ui.components.CuToastHost
import com.cufiles.ui.components.CuToastHostState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 系统的应用入口与第三方显式调用共用这个单栏选择器。 */
class CuFilePickerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyHighestRefreshRateMode()
        setResult(RESULT_CANCELED, PickerResult.cancelled())
        val authority = PickerContract.resolveAuthority(this)
        val roots = PickerRoots.load(this)
        val root = PickerRoots.primary(roots)
        if (root == null || intent?.action == Intent.ACTION_CREATE_DOCUMENT) {
            finish()
            return
        }
        val request = PickerRequest.of(
            action = intent?.action,
            type = intent?.type,
            allowMultiple = intent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) == true,
            extraTitle = intent?.getStringExtra(Intent.EXTRA_TITLE),
            prompt = intent?.getStringExtra(DocumentsContract.EXTRA_PROMPT),
            initialUriText = PickerRoots.initialLocation(initialUriTextOf(intent), authority, roots),
        )
        val start = PickerRoots.startPath(roots, request.initialPath) ?: root.path
        setContent {
            val themeMode by AppSettings.themeMode.collectAsState()
            CuFilesTheme(darkTheme = themeMode.resolveDarkTheme(isSystemInDarkTheme())) {
                com.cufiles.ui.SystemBarAppearance(MiuixTheme.colorScheme.surfaceContainer)
                PickerScreen(request, root, start, onCancel = { finish() }, resolve = { paths ->
                    if (request.mode == PickerRequest.Mode.PICK_DIRECTORY) {
                        PickerResult.encodeTree(root, paths.first(), authority)
                    } else {
                        PickerResult.encode(root, paths, authority)
                    }
                }) { encoded ->
                    if (!isFinishing) {
                        setResult(RESULT_OK, encoded.intent)
                        finish()
                    }
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun initialUriTextOf(intent: Intent?): String? {
        if (intent == null) return null
        val key = DocumentsContract.EXTRA_INITIAL_URI
        val uri = runCatching { intent.getParcelableExtra<Uri>(key) }.getOrNull()
        return uri?.toString() ?: intent.getStringExtra(key)
    }
}

/** Internal tools return local directories without sending grants across an Activity boundary. */
@Composable
internal fun SaveDirectoryPicker(name: String, onCancel: () -> Unit, onPicked: (File) -> Unit) {
    LocalDirectoryPicker(name, null, onCancel, onPicked)
}

@Composable
internal fun LocalDirectoryPicker(name: String?, initial: String?, onCancel: () -> Unit, onPicked: (File) -> Unit) {
    val context = LocalContext.current
    val roots = remember(context) { PickerRoots.load(context) }
    val root = remember(roots) { PickerRoots.primary(roots) }
    if (root == null) {
        LaunchedEffect(Unit) {
            android.widget.Toast.makeText(context, "无法访问本机存储", android.widget.Toast.LENGTH_SHORT).show()
            onCancel()
        }
        return
    }
    val request = remember(name) { PickerRequest.of(Intent.ACTION_OPEN_DOCUMENT_TREE, null, false,
        if (name == null) "选择共享目录" else "选择保存目录") }
    val start = remember(initial, roots) { PickerRoots.startPath(roots, initial) ?: root.path }
    PickerScreen(request, root, start, onCancel, saveName = name, resolve = { paths ->
        val path = paths.single()
        if (name == null) File(path).takeIf { PickerRoots.readable(root, path, directory = true) }
        else PickerRoots.writableDirectory(root, path)
    }, onPicked = onPicked)
}

@Composable
private fun <T : Any> PickerScreen(
    request: PickerRequest,
    root: DocumentRoot,
    startPath: String,
    onCancel: () -> Unit,
    saveName: String? = null,
    resolve: (List<String>) -> T?,
    onPicked: (T) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val toast = remember { CuToastHostState() }
    fun message(text: String) {
        toast.dismissCurrent()
        scope.launch { toast.showToast(text, durationMillis = ExitConfirmation.DEFAULT_WINDOW_MS) }
    }

    val context = LocalContext.current
    val appContext = context.applicationContext
    val rootOnlySaved by AppSettings.rootOnlyMode.collectAsState()
    val repository = remember(appContext) {
        BrowserRepositoryFactory.build(
            nativeFactory = {
                BrowserRepositoryFactory.nativeRepository(
                    sdkInt = AccessModes.sdkInt,
                    livePermission = { NativePermissionProbe.read(appContext) },
                )
            },
            sdkInt = AccessModes.sdkInt,
            rootOnly = { BrowserRepositoryFactory.resolveRootOnly(rootOnlySaved) },
        )
    }
    val browser = remember(startPath, repository) {
        val initial = FileLocation.LocalPath.of(startPath)
        BrowserState(
            navigator = DualPaneNavigator(initial, initial, activePane = Slot.LEFT),
            repository = repository,
            scope = scope,
            onMessage = ::message,
            contextProvider = { context },
            retention = null,
        )
    }
    val state = remember(browser, request) { PickerState(browser, request, rootPath = root.path) }
    val current = state.current
    val pane = browser.pane(state.slot)
    LaunchedEffect(browser.loadKey(state.slot), repository) { browser.load(state.slot) }
    LaunchedEffect(current) {
        state.resetExit()
        toast.dismissCurrent()
    }
    LaunchedEffect(pane.location, pane.entries, pane.loading, pane.error) {
        if (pane.location == state.current && !pane.loading && pane.error == null) state.reconcile(pane.entries)
    }
    BackHandler {
        when (state.back(SystemClock.uptimeMillis())) {
            ExitOutcome.EXIT -> onCancel()
            ExitOutcome.PROMPT -> message("再按一次关闭选择器")
            null -> Unit
        }
    }

    // 目录改变或勾选改变时丢弃旧结果。检查完成前不写文件。
    var checking by remember { mutableStateOf(false) }
    fun confirm(paths: List<String>) {
        if (checking || paths.isEmpty() || pane.location != state.current || pane.error != null) return
        val location = state.current
        checking = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { resolve(paths) }
            checking = false
            if (state.current != location || paths != state.confirmPaths()) return@launch
            if (result != null) onPicked(result) else {
                message(if (saveName != null) "无法写入此目录，请检查存储权限或选择其他目录" else "无法读取所选内容，请检查存储权限或重新选择")
                browser.refreshPane(state.slot)
            }
        }
    }

    var scrolled by remember(current) { mutableStateOf(false) }
    val surface = MiuixTheme.colorScheme.surfaceContainer
    val header = com.cufiles.ui.glass.rememberScrollHeader(scrolled, surface)
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = surface,
        snackbarHost = { CuToastHost(toast) },
        topBar = {
            header.Bar {
                PickerTopBar(
                    title = request.title,
                    selectedCount = state.selectedCount,
                    pathText = PickerRoots.displayPath(current),
                    showsConfirm = state.showsConfirm,
                    confirmEnabled = state.confirmEnabled && !checking && pane.location == current && pane.error == null,
                    onClose = onCancel,
                    onConfirm = { confirm(state.confirmPaths()) },
                )
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth()) {
                if (saveName != null) {
                    Text("保存为  $saveName", style = MiuixTheme.textStyles.body2, maxLines = 1,
                        overflow = TextOverflow.MiddleEllipsis, color = MiuixTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp))
                }
                PickerBottomBar(state)
            }
        },
    ) { padding ->
        PickerPane(
            state = state,
            modifier = Modifier.fillMaxSize().then(header.content()).padding(bottom = padding.calculateBottomPadding()),
            topInset = padding.calculateTopPadding(),
            onScrolled = { scrolled = it },
            onRefresh = { browser.refreshPane(state.slot) },
            onRowClicked = { entry ->
                if (!request.multiSelect && !entry.isDirectory) confirm(listOf(entry.path))
            },
        )
    }
}
