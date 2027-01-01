package com.cufiles.ui.browser

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.Slot
import com.cufiles.data.StoragePaths

/** Owned by the browser, including during the dialog's exit animation. */
@Stable
internal class NewEntryDraft {
    var target by mutableStateOf<Pair<Slot, FileLocation>?>(null)
        private set
    var visible by mutableStateOf(false)
        private set
    var directory by mutableStateOf(true)
        private set
    val name = TextFieldState()
    val trigger = FocusRequester()
    var submitting by mutableStateOf(false)
        private set
    private var failure by mutableStateOf<Pair<String, String>?>(null)
    val trimmed get() = name.text.toString().trim()
    val error: String? get() = when {
        trimmed == "." || trimmed == ".." -> "不能使用 . 或 .. 作为名称"
        '/' in trimmed || '\u0000' in trimmed -> "名称不能包含斜杠或空字符"
        name.text.isNotEmpty() && trimmed.isEmpty() -> "名称不能全是空格"
        else -> failure?.takeIf { it.first == trimmed }?.second
    }
    val ready get() = visible && !submitting && trimmed.isNotEmpty() && (error == null || failure?.first == trimmed)
    val destination get() = target?.let { (slot, location) ->
        val folder = when (location) {
            is FileLocation.LocalPath -> when (location.path) {
                StoragePaths.PRIMARY -> "内部存储"
                "/" -> "根目录"
                else -> location.path.substringAfterLast('/')
            }
            is FileLocation.RemotePath -> location.path.substringAfterLast('/').ifBlank { "网络存储" }
            is FileLocation.SafUri -> location.trail.lastOrNull()?.name ?: location.docId.substringAfterLast('/').substringAfterLast(':').ifBlank { "授权目录" }
        }
        "${slot.displayName()} · $folder"
    }.orEmpty()

    val background: Modifier get() = if (target == null) Modifier else Modifier
        .focusProperties { onEnter = { cancelFocusChange() } }.focusGroup().clearAndSetSemantics { }

    fun open(slot: Slot, parent: FileLocation, folder: Boolean) {
        if (submitting || visible) return
        target = slot to parent
        name.setTextAndPlaceCursorAtEnd("")
        directory = folder
        failure = null
        visible = true
    }

    fun select(folder: Boolean) {
        if (visible && !submitting && directory != folder) {
            directory = folder
            failure = null
        }
    }

    fun dismiss() { if (!submitting) visible = false }

    fun finished() {
        if (visible || target == null) return
        target = null
        name.setTextAndPlaceCursorAtEnd("")
        failure = null
    }

    fun submit(state: BrowserState) {
        val (slot, parent) = target ?: return
        if (!ready) return
        val value = trimmed
        submitting = true
        state.createEntry(value, directory, slot, parent) { problem ->
            submitting = false
            if (problem == null) dismiss() else failure = value to problem
        }
    }

    fun edited() { if (failure?.first != trimmed) failure = null }

    companion object {
        // Only store the target identity and draft. Never replay a pending filesystem action.
        val Saver = listSaver<NewEntryDraft, String>(save = { draft ->
            val (slot, location) = draft.target?.takeIf { draft.visible } ?: return@listSaver emptyList()
            val destination = when (location) {
                is FileLocation.LocalPath -> listOf("local", location.path)
                is FileLocation.SafUri -> listOf("saf", location.treeUri, location.docId, location.number.toString()) +
                    location.trail.flatMap { listOf(it.id, it.name) }
                is FileLocation.RemotePath -> listOf("remote", location.path, location.channel.name, location.configId.orEmpty())
            }
            listOf(slot.name, draft.directory.toString(), draft.name.text.toString().take(4096)) + destination
        }, restore = { saved ->
            NewEntryDraft().apply {
                if (saved.isNotEmpty()) {
                    val parent = when (saved[3]) {
                        "local" -> FileLocation.LocalPath.of(saved[4])
                        "saf" -> FileLocation.SafUri(saved[4], saved[5], saved.getOrNull(6)?.toLongOrNull() ?: 0,
                            saved.drop(7).chunked(2).map { FileLocation.DocumentStep(it[0], it[1]) })
                        else -> FileLocation.RemotePath(GrantMethod.valueOf(saved[5]), saved[4], saved[6].ifBlank { null })
                    }
                    open(Slot.valueOf(saved[0]), parent, saved[1].toBoolean())
                    name.setTextAndPlaceCursorAtEnd(saved[2])
                }
            }
        })
    }
}
