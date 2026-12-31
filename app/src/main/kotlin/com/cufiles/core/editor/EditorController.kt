package com.cufiles.core.editor

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.TextFieldValue
import com.cufiles.core.TextEncoding
import com.cufiles.data.SaveOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicLong

/**
 * 编辑器控制器（0.1.27 t21）：打开、保存、另存为、重新解码、冲突、草稿、离开确认。
 *
 * ## 用户原话（逐条对应到实现）
 *
 * > *「**后台结果必须匹配文档 ID 和版本**」*
 *   ⇒ 每次 open/save 都带 [Session.generation]；回包时 generation 不匹配 ⇒ **丢弃回包**
 *   （见 [isCurrent]）。这挡住的是「切到文件 B 后，文件 A 的保存回包把 B 标成已保存」这类串线。
 *
 * > *「若用户保存期间又继续打字，**只能把实际提交的那个版本标成已保存**」*
 *   ⇒ 保存提交的是 [EditorSnapshot.revision]；成功后只 [EditorBuffer.markSaved] 那个版本。
 *
 * > *「外部修改要提示冲突；断网、编码失败、权限变化时**保留原件与草稿**」*
 *   ⇒ [SaveOutcome.Conflict] ⇒ `state.save = CONFLICT`，buffer 原样保留、草稿落盘。
 *
 * > *「只展示了部分内容时必须明确标"部分预览"，**严禁允许用截断文本覆盖原文件**」*
 *   ⇒ `rawBytesLoaded=false` ⇒ [EditorPhase.PARTIAL_PREVIEW]，[save] 直接拒绝。
 *
 * ## 状态写入线程
 *
 * `state` 是 Compose 快照状态（`mutableStateOf` 线程安全），可从 [scope] 的线程写。
 */
@Stable
class EditorController(
    private val io: EditorDocumentIO,
    private val drafts: EditorDraftStore,
    private val scope: CoroutineScope,
    private val onFormatSaved: (LoadedDocument, EditorFormat) -> Unit = { _, _ -> },
) {

    /** 一次 `open` 一代；回包必须匹配 generation。 */
    private class Session(
        val generation: Long,
        val docId: String,
        var doc: LoadedDocument,
        val buffer: EditorBuffer,
        var format: EditorFormat = EditorFormat.from(doc),
        var savedFormat: EditorFormat = format,
    )

    private val generationCounter = AtomicLong(0)
    private var session: Session? = null
    private var openJob: Job? = null
    private var decodeJob: Job? = null

    /** 当前文档的缓冲（页面渲染它）；未打开时为 `null`。 */
    val buffer: EditorBuffer? get() = session?.buffer

    var state: EditorUiState by mutableStateOf(EditorUiState())
        private set

    // ═══════════════════════════════════════════════════════════════
    // 打开
    // ═══════════════════════════════════════════════════════════════

    /**
     * 打开文档。有草稿且草稿正文 ≠ 磁盘正文 ⇒ 恢复草稿正文（提示「已恢复未保存内容」）。
     */
    fun open(request: EditorOpenRequest) {
        openJob?.cancel()
        saveJob?.cancel()
        decodeJob?.cancel()
        session = null
        val generation = generationCounter.incrementAndGet()
        state = EditorUiState(phase = EditorPhase.LOADING)
        openJob = scope.launch {
            val readDraft = async(Dispatchers.IO) { if (request.ref.readOnly) null else drafts.load(request.ref) }
            var loaded = io.load(request.ref, request.knownHead).getOrElse { e ->
                readDraft.cancel()
                if (isCurrent(generation)) {
                    state = EditorUiState(phase = EditorPhase.FAILED, error = e.message ?: "打开失败")
                }
                return@launch
            }
            if (!isCurrent(generation)) return@launch

            if (request.suggestedCharset != null && ((!loaded.encodingCertain && request.formatVersion == null) ||
                    (loaded.version != null && request.formatVersion == loaded.version && !loaded.keepsBom))) {
                loaded = io.reinterpret(loaded, request.suggestedCharset).getOrDefault(loaded)
            }

            val docId = "${loaded.ref.location.hashCode()}-$generation"
            val draft = readDraft.await()
            var initial = EditorFormat.from(loaded)
            if (loaded.version != null && request.formatVersion == loaded.version && request.ending != null &&
                loaded.lineEndings.style == com.cufiles.core.LineEndingStyle.None) initial = initial.copy(ending = request.ending)
            val format = if (draft?.ending != null) EditorFormat(draft.charset, draft.ending, draft.withBom) else initial
            val buffer = withContext(Dispatchers.Default) {
                val logical = EditorFormat.logicalText(loaded.text)
                EditorBuffer(docId, TextFieldValue(logical)).apply {
                    formatChanged = initial != format
                    if (draft != null && draft.text != logical) replaceText(EditorFormat.logicalText(draft.text))
                    lineStarts()
                }
            }
            if (!isCurrent(generation)) return@launch
            val restoreDraft = draft != null && buffer.dirty
            val mixed = loaded.hasMixedLineEndings
            session = Session(generation, docId, loaded, buffer, format, initial)
            state = EditorUiState(
                phase = phaseFor(loaded),
                doc = loaded,
                format = format,
                notice = when {
                    restoreDraft -> EditorNotice.DRAFT_RESTORED
                    mixed -> EditorNotice.MIXED_LINE_ENDINGS
                    else -> null
                },
            )
        }
    }

    /**
     * 旧回包判定：`generation` 不是最新 ⇒ 丢弃。
     *
     * ⚠️ **不能**同时要求 `session.generation == generation`：`open()` 期间 `session` 还是
     * 上一份（或 `null`），那样第一次打开的回包永远被判成"过期"⇒ 永远停在 LOADING
     * （0.1.27 实测：16 条控制器用例全部 5s 超时，根因就是这一句）。
     * 会话身份由 [Session] 实例本身保证：保存回包用的是 `s === session`。
     */
    private fun isCurrent(generation: Long): Boolean = generationCounter.get() == generation

    private fun phaseFor(doc: LoadedDocument): EditorPhase {
        if (doc.needsCharsetChoice) return EditorPhase.NEEDS_CHARSET
        if (!doc.rawBytesLoaded) return EditorPhase.PARTIAL_PREVIEW
        if (doc.ref.readOnly) return EditorPhase.READ_ONLY
        val loc = doc.ref.location
        if (com.cufiles.core.ArchivePaths.isArchiveLocation(loc)) return EditorPhase.READ_ONLY
        if (loc is com.cufiles.core.FileLocation.RemotePath &&
            RemoteEditorIORegistry.writerFor(loc.configId)?.writable != true) return EditorPhase.READ_ONLY
        return EditorPhase.EDITABLE
    }

    fun changeFormat(format: EditorFormat) {
        val s = session ?: return
        if (state.phase != EditorPhase.EDITABLE || state.save is SaveState.Saving) return
        s.format = format
        s.buffer.formatChanged = s.savedFormat != format
        state = state.copy(format = format, notice = null, save = if (state.save is SaveState.Failed) SaveState.Idle else state.save)
    }

    // ═══════════════════════════════════════════════════════════════
    // 保存
    // ═══════════════════════════════════════════════════════════════

    private var saveJob: Job? = null

    /**
     * 保存。提交**点保存那一刻**的快照；期间继续打字的内容保持 dirty。
     * 冲突 ⇒ 不覆盖，进入 [SaveState.Conflict]；失败 ⇒ 草稿落盘 + 保留原件。
     */
    fun save() {
        val s = session
        // ── 全链日志 ①：入口（ref/dirty/phase/allowed）──────────────────────────
        val refText = s?.doc?.ref?.location?.toString() ?: "<no session>"
        EditorLog.debug(
            "cufiles/editor/save enter | ref=$refText | phase=${state.phase} | dirty=${s?.buffer?.dirty} " +
                "| saveState=${state.save::class.simpleName} | rawBytesLoaded=${s?.doc?.rawBytesLoaded} " +
                "| needsCharset=${s?.doc?.needsCharsetChoice}",
        )
        if (s == null) {
            EditorLog.warn("cufiles/editor/save skip | reason=no-session")
            return
        }
        if (state.save is SaveState.Saving) {
            EditorLog.debug("cufiles/editor/save skip | reason=already-saving")
            return
        }
        if (state.phase == EditorPhase.READ_ONLY) {
            state = state.copy(save = SaveState.ReadOnly("此文件为只读，无法写回"))
            return
        }
        if (!s.doc.rawBytesLoaded) {
            EditorLog.warn("cufiles/editor/save refuse | reason=partial-preview")
            state = state.copy(save = SaveState.Failed(PARTIAL_PREVIEW_REFUSAL, draftKept = true))
            return
        }
        if (s.doc.needsCharsetChoice) {
            EditorLog.warn("cufiles/editor/save refuse | reason=needs-charset-choice")
            state = state.copy(save = SaveState.Failed(NEEDS_CHARSET_REFUSAL, draftKept = true))
            return
        }
        val snapshot = s.buffer.snapshot()
        val inConflict = state.save is SaveState.Conflict
        if (!s.buffer.dirty && !inConflict) {
            EditorLog.debug("cufiles/editor/save skip | reason=not-dirty (未修改，不写盘)")
            return
        }
        saveSnapshot(s, snapshot, s.doc.version, overwrite = false)
    }

    /** 冲突后用户明确选「强制覆盖」⇒ 不带版本校验。 */
    private fun saveOverwrite() {
        val s = session ?: return
        saveSnapshot(s, s.buffer.snapshot(), expectedVersion = null, overwrite = true)
    }

    private fun saveSnapshot(s: Session, snapshot: EditorSnapshot, expectedVersion: String?, overwrite: Boolean) {
        if (state.save is SaveState.Saving) {
            EditorLog.debug("cufiles/editor/save skip | reason=already-saving(snapshot)")
            return
        }
        if (s !== session) {
            EditorLog.warn("cufiles/editor/save skip | reason=session-switched")
            return
        }
        val generation = s.generation
        EditorLog.debug(
            "cufiles/editor/save dispatch | gen=$generation | rev=${snapshot.revision} | chars=${snapshot.text.length} " +
                "| expectedVersion=$expectedVersion | overwrite=$overwrite | charset=${s.doc.charset.name()}",
        )
        val format = s.format
        val original = s.doc
        state = state.copy(save = SaveState.Saving(0f), notice = null)
        saveJob = scope.launch {
            val serialized = withContext(Dispatchers.Default) { format.serialize(snapshot.text, original.text) }
            var committed: ByteArray? = null
            val outcome = try {
                com.cufiles.data.FileNotices.perform("正在保存", s.doc.ref.displayName, ::saveFailure) { io.save(
                    doc = original,
                    text = serialized,
                    expectedVersion = if (overwrite) null else expectedVersion,
                    encoding = EditorEncoding(format.charset, format.withBom) { committed = it },
                ) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // I/O 实现抛了未预期异常 ⇒ 当作失败（保留草稿），并记日志
                EditorLog.warn("cufiles/editor/save threw", e)
                com.cufiles.data.SaveOutcome.Failed(
                    userReason = "保存失败（原文件未改动）：${e.message ?: e::class.java.simpleName}",
                    draftKept = true,
                    cause = e,
                )
            }
            if (!isCurrent(generation)) {
                EditorLog.warn(
                    "cufiles/editor/save result dropped | reason=stale-generation result=${outcome::class.simpleName} " +
                        "| nowGen=$generationCounter",
                )
                return@launch
            }
            EditorLog.debug(
                "cufiles/editor/save result | gen=$generation | rev=${snapshot.revision} | outcome=${outcome::class.simpleName}" +
                    (outcome as? com.cufiles.data.SaveOutcome.Failed)?.let { " | reason=${it.userReason}" }.orEmpty() +
                    (outcome as? com.cufiles.data.SaveOutcome.Conflict)?.let { " | expected=${it.expectedVersion} actual=${it.actualVersion}" }.orEmpty() +
                    (outcome as? com.cufiles.data.SaveOutcome.ReadOnly)?.let { " | reason=${it.userReason}" }.orEmpty(),
            )
            when (outcome) {
                is SaveOutcome.Saved -> {
                    EditorLog.debug(
                        "cufiles/editor/save done | rev=${snapshot.revision} | dirtyAfter=${s.buffer.text != snapshot.text} " +
                            "| newVersion=${outcome.newVersion}",
                    )
                    val updated = withContext(Dispatchers.Default) {
                        val bom = if (format.withBom) TextEncoding.bomFor(format.charset) ?: byteArrayOf() else byteArrayOf()
                        original.copy(charset = format.charset, text = serialized, version = outcome.newVersion,
                            rawBytes = committed ?: format.bytes(serialized).getOrThrow(), lineEndings = TextEncoding.detectLineEndings(serialized),
                            bom = bom, bomLength = bom.size, encodingCertain = true)
                    }
                    if (s !== session) return@launch
                    s.buffer.markSaved(snapshot.revision, snapshot.text)
                    s.savedFormat = format
                    s.buffer.formatChanged = s.format != format
                    s.doc = updated
                    onFormatSaved(updated, format)
                    persistDraft(s)
                    state = state.copy(
                        save = SaveState.Idle,
                        doc = s.doc,
                        notice = null,
                    )
                }
                is SaveOutcome.Conflict -> {
                    persistDraft(s)
                    state = state.copy(save = SaveState.Conflict(outcome.expectedVersion, outcome.actualVersion))
                }
                is SaveOutcome.ReadOnly -> {
                    persistDraft(s)
                    state = state.copy(save = SaveState.ReadOnly(outcome.userReason))
                }
                is SaveOutcome.Failed -> {
                    persistDraft(s)
                    state = state.copy(save = SaveState.Failed(outcome.userReason, outcome.draftKept))
                }
            }
        }
    }

    /** 另存为 / 「转换编码另存为」：不改当前文档的编码与脏标记。 */
    private fun saveFailure(outcome: SaveOutcome): String? = when (outcome) {
        is SaveOutcome.Saved -> null
        is SaveOutcome.Conflict -> "文件内容已更改，需要处理冲突"
        is SaveOutcome.ReadOnly -> outcome.userReason
        is SaveOutcome.Failed -> outcome.userReason
    }

    fun saveAs(target: EditorSaveTarget, encoding: EditorEncoding) {
        val s = session ?: return
        if (state.save is SaveState.Saving) return
        if (s.doc.needsCharsetChoice) {
            state = state.copy(save = SaveState.Failed(NEEDS_CHARSET_REFUSAL, draftKept = true))
            return
        }
        if (!s.doc.rawBytesLoaded) {
            state = state.copy(save = SaveState.Failed(PARTIAL_PREVIEW_REFUSAL, draftKept = true))
            return
        }
        val snapshot = s.buffer.snapshot()
        val generation = s.generation
        val original = s.doc
        val format = s.format
        state = state.copy(save = SaveState.Saving(0f))
        saveJob = scope.launch {
            val outcome = try {
                val output = withContext(Dispatchers.Default) { format.serialize(snapshot.text, original.text) }
                com.cufiles.data.FileNotices.perform("正在另存为", original.ref.displayName, ::saveFailure) {
                    io.saveAs(output, encoding, target)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SaveOutcome.Failed(e.message ?: "另存为失败", draftKept = true, cause = e)
            }
            if (!isCurrent(generation) || s !== session) return@launch
            state = state.copy(
                save = when (outcome) {
                    is SaveOutcome.Saved -> SaveState.Idle
                    is SaveOutcome.Conflict -> SaveState.Failed("另存目标已被修改，请重新选择目标", draftKept = true)
                    is SaveOutcome.ReadOnly -> SaveState.ReadOnly(outcome.userReason)
                    is SaveOutcome.Failed -> SaveState.Failed(outcome.userReason, outcome.draftKept)
                },
            )
        }
    }

    /** 冲突处理。 */
    fun resolveConflict(choice: ConflictChoice) {
        if (state.save !is SaveState.Conflict) return
        when (choice) {
            ConflictChoice.RELOAD_DISCARD_MINE -> reload()
            ConflictChoice.SAVE_AS -> state = state.copy(notice = EditorNotice.CHOOSE_SAVE_AS)
            ConflictChoice.OVERWRITE -> saveOverwrite()
        }
    }

    /** 重新加载（丢弃我的修改；冲突后刷新）。 */
    fun reload() {
        val s = session ?: return
        if (state.save is SaveState.Saving) return
        val generation = s.generation
        val revision = s.buffer.revision
        val original = s.doc
        val format = s.format
        fun stillCurrent() = isCurrent(generation) && s === session && s.doc === original &&
            s.buffer.revision == revision && s.format == format && state.save !is SaveState.Saving
        decodeJob?.cancel()
        decodeJob = scope.launch {
            val fresh = io.reload(original).getOrElse { e ->
                if (isActive && stillCurrent()) {
                    state = state.copy(save = SaveState.Failed(e.message ?: "重新加载失败", draftKept = true))
                }
                return@launch
            }
            val logical = withContext(Dispatchers.Default) { EditorFormat.logicalText(fresh.text) }
            if (!stillCurrent()) return@launch
            s.buffer.replaceText(logical)
            s.format = EditorFormat.from(fresh)
            s.savedFormat = s.format
            s.buffer.formatChanged = false
            s.buffer.markSaved(s.buffer.revision)
            // 「重新加载（丢弃我的修改）」⇒ 草稿随之清理（用户原话：放弃后清理）
            drafts.clear(fresh.ref)
            s.doc = fresh
            state = state.copy(
                doc = fresh,
                phase = phaseFor(fresh),
                format = s.format,
                save = SaveState.Idle,
                notice = if (fresh.hasMixedLineEndings) EditorNotice.MIXED_LINE_ENDINGS else null,
            )
        }
    }

    /** 「按编码重新解释原始字节」—— **不写盘、不产生修改**（解释后仍是已保存基线）。 */
    fun reinterpret(charset: Charset, ending: com.cufiles.core.LineEndingStyle? = null) {
        val s = session ?: return
        if (s.buffer.textChanged || state.save is SaveState.Saving) return
        val revision = s.buffer.revision
        val generation = s.generation
        val original = s.doc
        val format = s.format
        fun stillCurrent() = isCurrent(generation) && s === session && s.doc === original &&
            s.buffer.revision == revision && s.format == format && state.save !is SaveState.Saving
        decodeJob?.cancel()
        decodeJob = scope.launch {
            val re = io.reinterpret(original, charset).getOrElse { e ->
                if (isActive && stillCurrent()) {
                    state = state.copy(notice = EditorNotice.REINTERPRET_FAILED(e.message ?: "无法按该编码解码"))
                }
                return@launch
            }
            val logical = withContext(Dispatchers.Default) { EditorFormat.logicalText(re.text) }
            if (!stillCurrent()) return@launch
            s.buffer.replaceText(logical, androidx.compose.ui.text.TextRange.Zero)
            s.buffer.markSaved(s.buffer.revision)
            s.savedFormat = EditorFormat.from(re)
            s.format = s.savedFormat.copy(ending = ending ?: s.savedFormat.ending)
            s.buffer.formatChanged = s.format != s.savedFormat
            onFormatSaved(re, s.savedFormat)
            s.doc = re
            drafts.clear(re.ref)
            state = state.copy(
                doc = re,
                format = s.format,
                notice = null,
                phase = phaseFor(re),
            )
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 草稿 / 离开
    // ═══════════════════════════════════════════════════════════════

    private fun persistDraft(s: Session) {
        if (s.buffer.dirty) {
            drafts.save(s.doc.ref, s.format.charset, s.format.withBom, s.buffer.revision, s.buffer.text, s.format.ending)
        } else {
            drafts.clear(s.doc.ref)
        }
    }

    /** 放弃草稿（用户明确选「不要」）。 */
    fun discardDraft() {
        val s = session ?: return
        drafts.clear(s.doc.ref)
    }

    /** 切后台 / 旋转前由页面调用：把未保存内容落盘；没有修改则清理草稿。 */
    fun persistDraftNow() {
        val s = session ?: return
        persistDraft(s)
    }

    /** 离开确认：`true` ⇒ 可直接离开；`false` ⇒ 有未保存内容，页面先弹确认。 */
    fun requestClose(): Boolean = buffer?.dirty != true

    val canClose: Boolean get() = buffer?.dirty != true

    /** 用户选「保留草稿离开」。 */
    fun confirmCloseKeepDraft() {
        session?.let { persistDraft(it) }
    }

    /** 用户选「放弃修改离开」。 */
    fun confirmCloseDiscard() {
        generationCounter.incrementAndGet()
        openJob?.cancel()
        decodeJob?.cancel()
        saveJob?.cancel()
        session?.let { drafts.clear(it.doc.ref) }
        session = null
        state = EditorUiState()
    }

    private companion object {
        const val PARTIAL_PREVIEW_REFUSAL = "只加载了部分内容（部分预览），不能用截断文本覆盖原文件"
        const val NEEDS_CHARSET_REFUSAL = "尚未确定编码，请先手选编码并预览，再编辑保存"
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// 公共类型
// ─────────────────────────────────────────────────────────────────────────────

/** 打开请求。 */
data class EditorOpenRequest(
    val ref: EditorDocumentRef,
    /** 探测阶段读到的文件头，作为正式读取的容量提示。 */
    val knownHead: ByteArray? = null,
    /** 用户手选/猜测的编码（用于「不能确定的旧编码允许手选并预览」）。 */
    val suggestedCharset: Charset? = null,
    val formatVersion: String? = null,
    val ending: com.cufiles.core.LineEndingStyle? = null,
)

/** 另存为目标（与 [EditorDocumentIO] 解耦：页面只传位置）。 */
data class EditorSaveTarget(val ref: EditorDocumentRef)

enum class ConflictChoice { RELOAD_DISCARD_MINE, SAVE_AS, OVERWRITE }

/** 页面阶段。 */
enum class EditorPhase {
    IDLE,
    LOADING,

    /** 可编辑（含「降级高亮」档，页面据 [LoadedDocument.sizeTier] 决定高亮策略）。 */
    EDITABLE,

    /** 只加载了部分内容 ⇒ **只读**，必须标「部分预览」，严禁覆盖。 */
    PARTIAL_PREVIEW,

    /** 自动解码失败且编码不确定 ⇒ 让用户手选编码并预览（正文暂空，不可保存）。 */
    NEEDS_CHARSET,

    /** 后端不可写（远端未接入 / SAF）。 */
    READ_ONLY,

    FAILED,
}

/** 保存子状态。 */
sealed interface SaveState {
    data object Idle : SaveState
    data class Saving(val progress: Float) : SaveState
    data class Conflict(val expectedVersion: String?, val actualVersion: String?) : SaveState
    data class ReadOnly(val reason: String) : SaveState
    data class Failed(val reason: String, val draftKept: Boolean) : SaveState
}

/** 一次性提示（页面以 Snackbar/横幅显示后可清掉）。 */
sealed interface EditorNotice {
    /** 原文混合换行：保存不会自动归一化。 */
    data object MIXED_LINE_ENDINGS : EditorNotice

    /** 保存时正文变成了混合换行（未自动归一化，请用另存为统一风格）。 */
    data object MIXED_LINE_ENDINGS_ON_SAVE : EditorNotice

    /** 恢复了上次未保存的草稿。 */
    data object DRAFT_RESTORED : EditorNotice

    /** 冲突后用户选了「另存为」。 */
    data object CHOOSE_SAVE_AS : EditorNotice

    /** 重新解释编码失败。 */
    data class REINTERPRET_FAILED(val reason: String) : EditorNotice
}

/** 页面状态。 */
data class EditorUiState(
    val phase: EditorPhase = EditorPhase.IDLE,
    val doc: LoadedDocument? = null,
    val format: EditorFormat? = null,
    val save: SaveState = SaveState.Idle,
    val notice: EditorNotice? = null,
    val error: String? = null,
)
