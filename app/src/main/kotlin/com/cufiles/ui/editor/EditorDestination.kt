package com.cufiles.ui.editor

import android.content.Context
import android.content.SharedPreferences
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.TextEncoding
import com.cufiles.core.editor.*
import com.cufiles.data.FileEntry
import com.cufiles.ui.glass.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.utils.MiuixPopupUtils.Companion.MiuixPopupHost

@Stable
internal class EditorPageState(val buffer: EditorBuffer, private val prefs: SharedPreferences? = null) {
    val find = EditorFindPanelState(prefs = prefs)
    val requester = FocusRequester()
    val inputInteraction = androidx.compose.foundation.interaction.MutableInteractionSource()
    var wrap by mutableStateOf(prefs?.getBoolean("wrap", true) ?: true)
        private set
    var leavePrompt by mutableStateOf<EditorLeave.Verdict.Ask?>(null)
    var conflictPrompt by mutableStateOf(false)
    var gotoPrompt by mutableStateOf(false)
    var savePrompt by mutableStateOf(false)
    var infoOpen by mutableStateOf(false)
    var previewing by mutableStateOf(false)
    var textScrolled by mutableStateOf(false)
    val previewFind = PreviewFindState()
    var infoMounted by mutableStateOf(false)
    var saveMounted by mutableStateOf(false)
    var conflictMounted by mutableStateOf(false)
    var gotoMounted by mutableStateOf(false)
    var leaveAfterSave by mutableStateOf(false)
    private val undo = ArrayDeque<TextFieldValue>()
    private val redo = ArrayDeque<TextFieldValue>()
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    private var storedChars = 0

    fun toggleWrap() { wrap = !wrap; prefs?.edit()?.putBoolean("wrap", wrap)?.apply() }
    fun search(replace: Boolean) { previewing = false; find.replacing = replace; find.expanded = true }
    fun pushHistory(previous: TextFieldValue) {
        if (undo.lastOrNull()?.text == previous.text) return
        undo.addLast(previous.copy(composition = null))
        storedChars += previous.text.length
        while (undo.size > 1 && (undo.size > 200 || storedChars > 8_000_000)) storedChars -= undo.removeFirst().text.length
        redo.clear()
        canUndo = true; canRedo = false
    }
    fun resetHistory() {
        undo.clear(); redo.clear(); storedChars = 0; canUndo = false; canRedo = false
    }
    fun undo() {
        val target = undo.removeLastOrNull() ?: return
        storedChars -= target.text.length
        redo.addLast(buffer.value.copy(composition = null))
        buffer.applyHistory(target)
        canRedo = true; canUndo = undo.isNotEmpty()
    }
    fun redo() {
        val target = redo.removeLastOrNull() ?: return
        storedChars += buffer.text.length
        undo.addLast(buffer.value.copy(composition = null))
        buffer.applyHistory(target)
        canRedo = redo.isNotEmpty(); canUndo = true
    }
    fun insert(symbol: String) {
        val sel = buffer.selection
        val result = buffer.text.replaceRange(sel.min, sel.max, symbol)
        if (result != buffer.text) pushHistory(buffer.value)
        buffer.replaceText(result, TextRange(sel.min + symbol.length))
    }
    fun replace(all: Boolean) {
        val current = find.current ?: return
        val matches = find.matches
        if (find.busy || !find.matchesText(buffer.text) || current.max > buffer.text.length) return
        val value = find.replacement
        var nextCursor = current.min + value.length
        val source = buffer.text
        if (all) {
            var length = source.length.toLong()
            for (i in 0 until matches.count) {
                val delta = value.length - matches[i].length
                length += delta
                if (i < find.index) nextCursor += delta
            }
            // 预留构造器、结果字符串与撤销快照所需的空间，避免大批量扩展时耗尽堆。
            val runtime = Runtime.getRuntime()
            val available = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
            if (length > Int.MAX_VALUE || length * 6L > available) {
                find.error = "替换结果过大，请分批替换"
                return
            }
        }
        val result = if (!all) buffer.text.replaceRange(current.min, current.max, value) else buildString {
            var last = 0
            for (i in 0 until matches.count) {
                val range = matches[i]
                append(source, last, range.min); append(value); last = range.max
            }
            append(source, last, source.length)
        }
        if (result == buffer.text) return
        pushHistory(buffer.value)
        find.clear()
        buffer.replaceText(result, TextRange(nextCursor.coerceIn(0, result.length)))
    }
}

@Composable
fun EditorDestination(
    ref: EditorDocumentRef, entry: FileEntry, knownHead: ByteArray?, io: EditorDocumentIO, drafts: EditorDraftStore,
    onPop: () -> Unit, onMessage: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val prefs = remember { context.getSharedPreferences("editor", Context.MODE_PRIVATE) }
    val key = remember(ref) { lazy { java.util.UUID.nameUUIDFromBytes(drafts.keyFor(ref).toByteArray()).toString() } }
    val controller = remember(ref) {
        EditorController(io, drafts, scope) { doc, format ->
            val id = key.value
            prefs.edit().putString("$id.encoding", format.charset.name()).putString("$id.version", doc.version)
                .putString("$id.ending", format.ending.name).apply()
        }
    }
    LaunchedEffect(controller) {
        val request = withContext(Dispatchers.IO) {
            val id = key.value
            val encoding = prefs.getString("$id.encoding", null)?.let(TextEncoding::charsetOrNull)
            val endingName = prefs.getString("$id.ending", null)
            val ending = LineEndingStyle.entries.find { it.name == endingName }
            EditorOpenRequest(ref, knownHead, encoding, prefs.getString("$id.version", null), ending)
        }
        controller.open(request)
    }
    DisposableEffect(controller) { onDispose { controller.persistDraftNow() } }
    val menus = remember { mutableStateMapOf<Any, CuGlassMenuEntry>() }
    val host = rememberCuGlassMenuBackdropHost()
    val focus = LocalFocusManager.current
    val state = controller.state
    val buffer = controller.buffer
    val page = remember(buffer) { buffer?.let { EditorPageState(it, prefs) } }
    val dirty by remember(buffer) { derivedStateOf { buffer?.dirty == true } }
    fun closeSearch() {
        focus.clearFocus()
        page?.find?.apply { expanded = false; clear() }
    }
    fun requestLeaveEditor() {
        menus.values.lastOrNull { it.isPresent() }?.let { it.dismiss(); return }
        val p = page ?: run { onPop(); return }
        if (p.infoOpen) { p.infoOpen = false; return }
        if (p.savePrompt) { p.savePrompt = false; return }
        if (p.gotoPrompt) { p.gotoPrompt = false; return }
        if (p.conflictPrompt) { p.conflictPrompt = false; return }
        if (p.leavePrompt != null) { p.leavePrompt = null; return }
        if (p.find.expanded) { closeSearch(); return }
        if (p.previewFind.open) { focus.clearFocus(); p.previewFind.close(); return }
        if (p.previewing) { focus.clearFocus(); p.previewing = false; return }
        // Android 已经先处理了输入法的返回事件。焦点可能仍在编辑区，不再消耗一次返回。
        if (state.save is SaveState.Saving) { p.leaveAfterSave = true; return }
        focus.clearFocus()
        val v = EditorLeave.decide(p.buffer.dirty, state.phase, state.save is SaveState.Conflict)
        when (v) {
            EditorLeave.Verdict.Pop -> onPop()
            EditorLeave.Verdict.Conflict -> p.conflictPrompt = true
            is EditorLeave.Verdict.Ask -> p.leavePrompt = v
        }
    }
    BackHandler(enabled = true) { requestLeaveEditor() }
    val saveAllowed = EditorLeave.saveAllowedIn(state.phase) && state.phase == EditorPhase.EDITABLE && state.save !is SaveState.Saving
    // Toggling a backdrop recording around an AndroidView can blank its hardware layer for a frame.
    // Keep the WebView in its original layer for the whole preview, including menu transitions.
    val menuHost = host.takeUnless { page?.previewing == true }
    CompositionLocalProvider(LocalCuGlassMenus provides menus, LocalCuGlassMenuBackdropHost provides menuHost,
        top.yukonga.miuix.kmp.theme.LocalContentColor provides top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme.onSurface) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().cuGlassMenuBackdrop(menuHost)) {
                EditorScreen(entry = entry, page = page, state = state, canSave = saveAllowed && dirty,
                    onBack = { requestLeaveEditor() },
                    onSave = {
                        focus.clearFocus()
                        if (state.save is SaveState.Conflict) page?.conflictPrompt = true else page?.savePrompt = true
                    },
                    onInfo = { focus.clearFocus(); page?.infoOpen = true }, onCloseSearch = { closeSearch() }) { ime ->
                    if (buffer != null && page != null) {
                        val language = remember(ref.displayName) { SyntaxLanguage.fromFileName(ref.displayName) }
                        EditableBody(buffer, page.previewing || state.phase != EditorPhase.EDITABLE, page.wrap, language, page.requester, page.find,
                            interaction = page.inputInteraction, ime = ime, onBeforeTextChange = page::pushHistory,
                            onScrolled = { page.textScrolled = it })
                    }
                }
            }
            CuGlassMenuLayer(menus)
            if (buffer != null && page != null && state.doc != null && state.format != null) {
                SearchDocument(page.find, buffer)
                LaunchedEffect(state.phase) { if (state.phase == EditorPhase.NEEDS_CHARSET) page.infoOpen = true }
                // 首次使用时挂载。保留已经挂载的弹窗，交给 Miuix 执行退场动画。
                if (page.infoOpen || page.infoMounted) {
                    SideEffect { page.infoMounted = true }
                    EditorInfoSheet(entry, page, state.doc, state.format, state.phase, state.save is SaveState.Saving) { next, reinterpret ->
                        if (reinterpret || state.phase == EditorPhase.NEEDS_CHARSET) {
                            page.resetHistory()
                            controller.reinterpret(next.charset, next.ending.takeIf { it != state.format.ending })
                        } else controller.changeFormat(next)
                    }
                }
                if (page.savePrompt || page.saveMounted) {
                    SideEffect { page.saveMounted = true }
                    EditorSaveDialog(page.savePrompt, ref.displayName, { page.savePrompt = false }) {
                        page.savePrompt = false; controller.save()
                    }
                }
                page.leavePrompt?.let { ask ->
                    EditorLeaveDialog(ask.allowSave, ref.displayName, { page.leavePrompt = null },
                        discard = { controller.confirmCloseDiscard(); onPop() },
                        save = { page.leavePrompt = null; page.leaveAfterSave = true; controller.save() })
                }
                if (page.conflictPrompt || page.conflictMounted) {
                    SideEffect { page.conflictMounted = true }
                    EditorConflictDialog(page.conflictPrompt, { page.conflictPrompt = false; page.leaveAfterSave = false },
                        reload = { page.conflictPrompt = false; page.resetHistory(); controller.resolveConflict(ConflictChoice.RELOAD_DISCARD_MINE) },
                        overwrite = { page.conflictPrompt = false; controller.resolveConflict(ConflictChoice.OVERWRITE) })
                }
                if (page.gotoPrompt || page.gotoMounted) {
                    SideEffect { page.gotoMounted = true }
                    EditorGotoLineDialog(page.gotoPrompt, page)
                }
                LaunchedEffect(state.save, page.leaveAfterSave) {
                    if (state.save is SaveState.Conflict) page.conflictPrompt = true
                    if (page.leaveAfterSave && state.save !is SaveState.Saving) {
                        page.leaveAfterSave = false
                        if (!buffer.dirty && state.save == SaveState.Idle) onPop()
                    }
                }
                LaunchedEffect(state.notice) {
                    when (val notice = state.notice) {
                        EditorNotice.DRAFT_RESTORED -> onMessage("已恢复未保存的草稿")
                        is EditorNotice.REINTERPRET_FAILED -> { onMessage(notice.reason); page.infoOpen = true }
                        else -> Unit
                    }
                }
            }
            MiuixPopupHost()
        }
    }
}
