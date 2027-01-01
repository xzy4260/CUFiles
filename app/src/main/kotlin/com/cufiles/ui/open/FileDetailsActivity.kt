package com.cufiles.ui.open

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.cufiles.applyHighestRefreshRateMode
import com.cufiles.core.ArchivePaths
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.core.editor.EditorDraftStore
import com.cufiles.core.editor.LocalEditorDocumentIO
import com.cufiles.data.AppSettings
import com.cufiles.data.FileEntry
import com.cufiles.theme.CuFilesTheme
import com.cufiles.ui.AppNavHost
import com.cufiles.ui.FileOrigin
import com.cufiles.ui.SystemBarAppearance
import com.cufiles.ui.browser.ApkPreview
import com.cufiles.ui.browser.AudioPreview
import com.cufiles.ui.components.*
import com.cufiles.ui.editor.EditorDestination
import com.cufiles.ui.glass.*
import com.cufiles.ui.picker.SaveDirectoryPicker
import kotlinx.coroutines.*
import java.io.File
import top.yukonga.miuix.kmp.basic.*
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost

/** Each VIEW request gets its own back stack entry, independent of MainActivity. */
class FileDetailsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyHighestRefreshRateMode()
        val uri = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW && it.scheme in setOf("file", "content") }
        val source = uri?.let { IncomingFile(applicationContext, it, intent.type,
            intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0) }
        setContent {
            val mode by AppSettings.themeMode.collectAsState()
            CuFilesTheme(darkTheme = mode.resolveDarkTheme(isSystemInDarkTheme())) {
                SystemBarAppearance()
                DetailsHost(source, ::finish)
            }
        }
    }
}

private sealed interface Destination {
    data class Folder(val origin: FileOrigin) : Destination
    data class Editor(val file: FileEntry) : Destination
    data class Font(val file: FileEntry) : Destination
    data object SaveAs : Destination
    data class Media(val request: com.cufiles.ui.media.MediaRequest) : Destination
}

@Composable
private fun DetailsHost(source: IncomingFile?, exit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var info by remember { mutableStateOf<IncomingInfo?>(null) }
    var facts by remember { mutableStateOf<FileFacts?>(null) }
    var digests by remember { mutableStateOf<Map<String, String>?>(null) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var destination by remember { mutableStateOf<Destination?>(null) }
    var sheet by remember { mutableStateOf<TargetSection?>(null) }
    var audio by remember { mutableStateOf<FileEntry?>(null) }
    var apk by remember { mutableStateOf<FileEntry?>(null) }
    var preparing by remember { mutableStateOf<Job?>(null) }
    var saving by remember { mutableStateOf(false) }
    val toast = remember { CuToastHostState() }
    val message: (String) -> Unit = { text -> scope.launch { toast.showToast(text) } }
    LaunchedEffect(source) {
        try { awaitCancellation() } finally { withContext(NonCancellable + Dispatchers.IO) { source?.close() } }
    }
    LaunchedEffect(source, attempt) {
        if (source == null) { error = "没有收到可读取的文件地址"; return@LaunchedEffect }
        error = null
        digests = null
        try {
            val incoming = withContext(Dispatchers.IO) { source.describe() }
            info = incoming
            facts = withContext(Dispatchers.IO) { inspectFile(context.applicationContext, source, incoming) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = incomingError(e) }
    }
    fun cancelWork() { preparing?.cancel() }
    fun back() {
        when {
            preparing != null -> cancelWork()
            destination != null -> destination = null
            else -> exit()
        }
    }
    fun runAction(save: Boolean = false, action: suspend (IncomingFile, IncomingInfo) -> Unit) {
        val file = info ?: return
        if (source == null || preparing != null || destination != null) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try { action(source, file) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { message(incomingError(e)) }
            finally { if (preparing === coroutineContext[Job]) { preparing = null; saving = false } }
        }
        saving = save
        preparing = job
        job.start()
    }
    fun folder(archive: Boolean) = runAction { origin, incoming ->
        val file = withContext(Dispatchers.IO) {
            val actual = incoming.file
            if (actual != null && !actual.isFile) throw java.io.FileNotFoundException()
            if (actual != null && (archive || actual.parentFile?.canRead() == true)) actual
            else if (actual != null) throw FileProblem("没有读取所在目录的权限")
            else origin.saveCopy(incoming, archive)
        }
        val root = if (archive) ArchivePaths.rootLocation(file.absolutePath) else FileLocation.LocalPath.of(file.parent!!)
        destination = Destination.Folder(FileOrigin(root, if (archive) null else file.name) {
            destination = null
            if (incoming.file != null) { info = null; facts = null; attempt++ }
        })
    }
    fun tool(choice: BuiltIn) {
        if (preparing != null || destination != null || sheet != null || audio != null || apk != null) return
        when (choice) {
            BuiltIn.ARCHIVE -> folder(true)
            BuiltIn.IMAGE, BuiltIn.VIDEO -> {
                val incoming = info ?: return
                destination = Destination.Media(com.cufiles.ui.media.MediaRequest.external(
                    source ?: return, incoming, choice == BuiltIn.VIDEO))
            }
            BuiltIn.AUDIO, BuiltIn.APK, BuiltIn.TEXT, BuiltIn.FONT -> runAction { origin, incoming ->
                val file = incoming.file ?: origin.materialize(incoming)
                val entry = incoming.entry.copy(path = file.path, id = file.path)
                when (choice) {
                    BuiltIn.AUDIO -> audio = entry
                    BuiltIn.APK -> apk = entry
                    BuiltIn.FONT -> destination = Destination.Font(entry)
                    else -> destination = Destination.Editor(entry)
                }
            }
            else -> Unit
        }
    }
    BackHandler(enabled = destination == null) { back() }
    when (val route = destination) {
        is Destination.Folder -> AppNavHost(fileOrigin = route.origin)
        is Destination.Font -> com.cufiles.ui.font.FontViewer(route.file, onBack = ::back)
        Destination.SaveAs -> SaveDirectoryPicker(info!!.entry.name, onCancel = ::back) { directory ->
            destination = null
            runAction(save = true) { origin, incoming ->
                val saved = origin.saveCopy(incoming, directory = directory)
                scope.launch { toast.showToast("已保存 ${saved.name}", tone = CuToastTone.Success) }
            }
        }
        is Destination.Editor -> {
            val entry = route.file
            val ref = remember(entry) { EditorDocumentRef(entry.toLocation(), entry.name, readOnly = !entry.permissions.writable) }
            val io = remember { LocalEditorDocumentIO() }
            val drafts = remember { EditorDraftStore(File(context.filesDir, "editor-drafts")) }
            EditorDestination(ref, entry, null, io, drafts, onPop = {
                destination = null
                if (!ref.readOnly) { info = null; facts = null; attempt++ }
            }, onMessage = { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() })
        }
        is Destination.Media -> com.cufiles.ui.media.MediaViewer(route.request, onBack = ::back)
        null -> {
            val host = rememberCuGlassMenuBackdropHost()
            val menus = remember { mutableStateMapOf<Any, CuGlassMenuEntry>() }
            val current = info
            CompositionLocalProvider(LocalCuGlassMenuBackdropHost provides host, LocalCuGlassMenus provides menus) {
                Scaffold(modifier = Modifier.fillMaxSize(), containerColor = MiuixTheme.colorScheme.background,
                    snackbarHost = { CuToastHost(toast) }, popupHost = {
                        CuGlassMenuLayer(menus)
                        AudioPreview(audio) { audio = null }
                        ApkPreview(apk, null, { apk = null }, message)
                        val section = sheet
                        if (section != null && current != null && source != null) {
                            val request = remember(current, section) {
                                FileRequest(listOf(current.entry), Slot.LEFT, false,
                                    source.uri.takeIf { it.scheme == "content" }, current)
                            }
                            FileActionSheet(request, section) { result ->
                                sheet = null
                                if (result != null) tool(result)
                            }
                        }
                        MiuixPopupHost()
                    }) { _ ->
                    Box(Modifier.fillMaxSize().cuGlassMenuBackdrop(host)) {
                        DetailsPage(current, facts, error, list, preparing != null, saving, onBack = ::back,
                            retry = { attempt++ }, locate = { folder(false) }, cancel = ::cancelWork,
                            open = ::tool, saveAs = {
                                if (preparing == null && sheet == null && current != null) destination = Destination.SaveAs
                            },
                            choose = { if (sheet == null && preparing == null) sheet = it },
                            preview = { tool(if (current?.format?.kind == FileKind.VIDEO) BuiltIn.VIDEO else BuiltIn.IMAGE) }, digests = digests, expanded = expanded,
                            toggle = { expanded = !expanded },
                            calculate = { runAction { origin, _ -> digests = origin.checksums() } })
                    }
                }
            }
        }
    }
}
