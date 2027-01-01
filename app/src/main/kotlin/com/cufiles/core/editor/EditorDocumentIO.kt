package com.cufiles.core.editor

import com.cufiles.core.FileLocation
import com.cufiles.core.LineEndingInfo
import com.cufiles.core.LineEndingStyle
import com.cufiles.core.TextEncoding
import com.cufiles.core.TextEncodingException
import com.cufiles.data.LocalTextSaveTarget
import com.cufiles.data.SaveOutcome
import com.cufiles.data.SaveProgress
import com.cufiles.data.TextSaveTarget
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.nio.charset.Charset
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap

/**
 * 编辑器的文档 I/O：有界读取、探测编码、取得原文件版本、暂存写入、验证与提交
 * （0.1.27 t21）。**本地/远端的差异全部收在这一层**，控制器与页面不感知。
 *
 * ## 用户原话（逐条对应到实现）
 *
 * > *「有界读取、探测编码、取得原文件版本、临时写入、验证和提交；**本地/远端差异在这一层处理**」*
 *
 * > *「按真实读取量而不只信文件声明大小」* ⇒ [load] 按实际读到的字节数判定预算
 *   （见 [LoadedDocument.rawBytesLoaded]）。
 *
 * > *「编码器必须报告无法表示的字符，不能把用户输入悄悄写成问号」*
 *   ⇒ [writeTextToStaging] 用 `CodingErrorAction.REPORT`，写不动就失败。
 *
 * > *「**BOM 优先，UTF-32 签名在 UTF-16 前判**」* ⇒ 复用 [TextEncoding.detectByBom]。
 *
 * > *「**未改内容的打开/保存，应避免重写**」* ⇒ [save] 在正文未变时直接返回 [SaveOutcome.Saved]
 *   且**不发起任何写入**（[SaveStats.unchangedSkipped] 计数供测试断言）。
 *
 * > *「**混合换行不能一次保存就无提示全量规范化**」* ⇒ 原文是 [LineEndingStyle.Mixed] 时
 *   保存**逐字保留**每个换行（不转换）；控制器通过 [LoadedDocument.lineEndings] 给出提示。
 *
 * ## 读取策略（本地）
 *
 * 1. 先读 `previewMax + 1` 字节：读满 ⇒ 文件更大 ⇒ 只给部分预览（`rawBytesLoaded = false`）；
 * 2. 实际字节数 > [EditorLimits.editableBytes] 且 ≤ degraded ⇒ 可编辑但建议降级高亮；
 * 3. > previewMax ⇒ 只读部分预览，**严禁**用截断文本覆盖原文件（由 [save] 二次校验）。
 *
 * ## 远端
 *
 * 远端读取通过 [RemoteReadSource]（由 remote-engineer 用 `OperationLease` 实现），
 * 远端写回通过 [RemoteWriteSink]。两者都按 [FileLocation] 的 key 注册；
 * 未注册 ⇒ 该位置只读（[SaveOutcome.ReadOnly]），**不假装支持**。
 */
interface EditorDocumentIO {

    /** 打开：有界读 + 探测编码 + 取版本。 */
    suspend fun load(ref: EditorDocumentRef, knownHead: ByteArray?): Result<LoadedDocument>

    /**
     * 保存：把 [text] 用 [doc] 的编码/BOM/换行策略严格编码，暂存后提交。
     *
     * @param expectedVersion 打开时取得的版本；`null` 表示该后端给不出可靠版本标记（无法做冲突检测）。
     */
    suspend fun save(
        doc: LoadedDocument,
        text: String,
        expectedVersion: String?,
        encoding: EditorEncoding,
    ): SaveOutcome

    /** 「按编码重新解释原始字节」—— **不写盘**，只是换一副眼镜看同一份字节。 */
    suspend fun reinterpret(doc: LoadedDocument, charset: Charset): Result<LoadedDocument>

    /** 丢弃已加载字节、重新有界读（用于 `重新加载` / 冲突后刷新）。 */
    suspend fun reload(doc: LoadedDocument): Result<LoadedDocument>

    /**
     * 另存为 / 转换编码另存为：用 [encoding] 严格编码 [text]，写到 [target]。
     * **不改变当前文档**的编码、版本与脏标记。
     */
    suspend fun saveAs(text: String, encoding: EditorEncoding, target: EditorSaveTarget): SaveOutcome

    /** 保存统计（供测试断言「未改内容不重写」）。 */
    val stats: SaveStats
}

/** 文档位置（不含密码/私钥；远端只带 configId + 逻辑路径）。 */
data class EditorDocumentRef(
    val location: FileLocation,
    val displayName: String,
    val readOnly: Boolean = false,
)

/** 保存时的编码选择。 */
data class EditorEncoding(val charset: Charset, val withBom: Boolean, val onCommitted: ((ByteArray) -> Unit)? = null)

/**
 * 三档预算（字节）。**按真实读取量判定**，不信文件声明大小。
 *
 * | 档 | 上限 | 行为 |
 * |---|---|---|
 * | 可编辑 | [editableBytes]（默认 1 MiB）| 正常编辑 + 完整高亮 |
 * | 降级高亮 | [degradedHighlightBytes]（默认 2 MiB）| 可编辑，建议降级高亮 |
 * | 只读预览 | [previewMaxBytes]（默认 8 MiB）| 超过 ⇒ 只读「部分预览」，**严禁覆盖** |
 */
data class EditorLimits(
    val editableBytes: Int = 1 * 1024 * 1024,
    val degradedHighlightBytes: Int = 2 * 1024 * 1024,
    val previewMaxBytes: Int = 8 * 1024 * 1024,
) {
    init {
        require(editableBytes >= 0 && editableBytes <= degradedHighlightBytes && degradedHighlightBytes <= previewMaxBytes) {
            "预算必须单调：editable ≤ degraded ≤ preview"
        }
    }

    /** 真实读取量落在哪一档。 */
    fun tierFor(actualBytes: Int): SizeTier = when {
        actualBytes <= editableBytes -> SizeTier.EDITABLE
        actualBytes <= degradedHighlightBytes -> SizeTier.DEGRADED_HIGHLIGHT
        else -> SizeTier.PREVIEW_ONLY
    }

    companion object {
        val DEFAULT = EditorLimits()
    }
}

enum class SizeTier { EDITABLE, DEGRADED_HIGHLIGHT, PREVIEW_ONLY }

/**
 * 已加载文档（原始字节 + 解码结果 + 版本 + 换行信息）。
 *
 * @property rawBytes **解出正文的原始字节**（含 BOM）。重新解释编码时复用它，**不重新读盘**。
 * @property rawBytesLoaded `false` ⇒ 只读了预览上限 ⇒ 页面必须标「部分预览」且只读。
 * @property encodingCertain `false` ⇒ 编码是手选/猜测，页面标「（推测）」。
 */
data class LoadedDocument(
    val ref: EditorDocumentRef,
    val charset: Charset,
    val bom: ByteArray,
    val bomLength: Int,
    val text: String,
    val lineEndings: LineEndingInfo,
    val version: String?,
    val rawBytes: ByteArray,
    val rawBytesLoaded: Boolean,
    val encodingCertain: Boolean,
    val sizeTier: SizeTier,
    /** `true` ⇒ 自动解码失败且编码不确定 ⇒ 页面必须让用户手选编码并预览（正文暂为空）。 */
    val needsCharsetChoice: Boolean = false,
) {
    /** 当前编码是否能在保存时保留原 BOM。 */
    val keepsBom: Boolean get() = bom.isNotEmpty()

    /** 混合换行 ⇒ 页面必须提示（用户原话）。 */
    val hasMixedLineEndings: Boolean get() = lineEndings.style == LineEndingStyle.Mixed

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LoadedDocument) return false
        return ref == other.ref && charset == other.charset && bom.contentEquals(other.bom) &&
            bomLength == other.bomLength && text == other.text && lineEndings == other.lineEndings &&
            version == other.version && rawBytes.contentEquals(other.rawBytes) &&
            rawBytesLoaded == other.rawBytesLoaded && encodingCertain == other.encodingCertain &&
            sizeTier == other.sizeTier && needsCharsetChoice == other.needsCharsetChoice
    }

    override fun hashCode(): Int {
        var r = ref.hashCode()
        r = 31 * r + charset.hashCode()
        r = 31 * r + bom.contentHashCode()
        r = 31 * r + bomLength
        r = 31 * r + text.hashCode()
        r = 31 * r + lineEndings.hashCode()
        r = 31 * r + (version?.hashCode() ?: 0)
        r = 31 * r + rawBytes.contentHashCode()
        r = 31 * r + rawBytesLoaded.hashCode()
        r = 31 * r + encodingCertain.hashCode()
        r = 31 * r + sizeTier.hashCode()
        r = 31 * r + needsCharsetChoice.hashCode()
        return r
    }
}

/** 保存统计（测试用：钉「未改内容不重写」）。 */
class SaveStats {
    /** 正文未变而跳过写入的次数。 */
    @Volatile var unchangedSkipped: Int = 0; private set

    /** 真正发起暂存写入的次数。 */
    @Volatile var stagedWrites: Int = 0; private set

    fun onUnchangedSkipped() { unchangedSkipped += 1 }
    fun onStaged() { stagedWrites += 1 }
}

// ─────────────────────────────────────────────────────────────────────────────
// 远端边界：由 remote-engineer 用 OperationLease 实现；本层只定义契约
// ─────────────────────────────────────────────────────────────────────────────

/** 每次从偏移 0 打开远端，返回最多 limit 字节及是否存在未读内容。 */
fun interface RemoteReadSource {
    suspend fun read(ref: EditorDocumentRef, limit: Int): Result<RemoteReadResult>
}

data class RemoteReadResult(val bytes: ByteArray, val reachedLimit: Boolean)

/** 远端写回（按真实后端能力暂存、核对、提交）。 */
interface RemoteWriteSink {
    val atomicReplace: Boolean
    val writable: Boolean get() = true
    suspend fun version(ref: EditorDocumentRef): String?
    suspend fun stageAndCommit(
        ref: EditorDocumentRef,
        bytes: ByteArray,
        expectedVersion: String?,
        onProgress: (SaveProgress) -> Unit,
    ): SaveOutcome
}

/** 远端读写注册表：按 configId 注册；未注册 ⇒ 只读。 */
object RemoteEditorIORegistry {
    private val readers = ConcurrentHashMap<String, RemoteReadSource>()
    private val writers = ConcurrentHashMap<String, RemoteWriteSink>()

    fun registerReader(configId: String, source: RemoteReadSource) { readers[configId] = source }
    fun registerWriter(configId: String, sink: RemoteWriteSink) { writers[configId] = sink }
    fun unregisterWriter(configId: String) { writers.remove(configId) }
    fun unregisterReader(configId: String) { readers.remove(configId) }
    fun readerFor(configId: String?): RemoteReadSource? = configId?.let { readers[it] }
    fun writerFor(configId: String?): RemoteWriteSink? = configId?.let { writers[it] }
    fun clearForTest() { readers.clear(); writers.clear() }
}

// ─────────────────────────────────────────────────────────────────────────────
// 本地实现
// ─────────────────────────────────────────────────────────────────────────────

/**
 * 本地文件系统 + 注册的远端读写。远端未注册时**只读**（用户原话：「不能安全写回时明确只读」）。
 */
class LocalEditorDocumentIO(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: EditorLimits = EditorLimits.DEFAULT,
    private val saveTarget: TextSaveTarget = LocalTextSaveTarget(ioDispatcher),
    private val treeInput: ((FileLocation.SafUri) -> InputStream)? = null,
) : EditorDocumentIO {

    override val stats = SaveStats()

    override suspend fun load(ref: EditorDocumentRef, knownHead: ByteArray?): Result<LoadedDocument> =
        withContext(ioDispatcher) {
            runCatching {
                readDocument(ref, knownHead, suggested = null)
            }
        }

    override suspend fun reinterpret(doc: LoadedDocument, charset: Charset): Result<LoadedDocument> =
        withContext(ioDispatcher) {
            runCatching { decodeWith(doc, charset, userChosen = true) }
        }

    override suspend fun reload(doc: LoadedDocument): Result<LoadedDocument> = withContext(ioDispatcher) {
        runCatching {
            readDocument(doc.ref, null, suggested = doc.charset)
        }
    }

    override suspend fun save(
        doc: LoadedDocument,
        text: String,
        expectedVersion: String?,
        encoding: EditorEncoding,
    ): SaveOutcome = withContext(ioDispatcher) {
        // ── 全链日志 ②：I/O 入口 ────────────────────────────────────────────
        EditorLog.debug(
            "cufiles/editor/io.save enter | ref=${doc.ref.location} | expectedVersion=$expectedVersion " +
                "| version=${doc.version} | charset=${encoding.charset.name()} | bom=${encoding.withBom} | chars=${text.length}",
        )
        // ── ① 部分预览**严禁**覆盖（用户原话）；待手选编码的文档正文是空的，同样不得写回 ──
        if (doc.ref.readOnly) return@withContext SaveOutcome.ReadOnly("来源应用只提供了读取权限")
        if (com.cufiles.core.ArchivePaths.isArchiveLocation(doc.ref.location)) {
            return@withContext SaveOutcome.ReadOnly("压缩包内的文件只读，请先复制到本地再编辑")
        }
        if (!doc.rawBytesLoaded) {
            EditorLog.warn("cufiles/editor/io.save refuse | reason=partial-preview")
            return@withContext SaveOutcome.ReadOnly("只加载了部分内容（部分预览），不能用截断文本覆盖原文件")
        }
        if (doc.needsCharsetChoice) {
            EditorLog.warn("cufiles/editor/io.save refuse | reason=needs-charset-choice")
            return@withContext SaveOutcome.ReadOnly("尚未确定编码，请先手选编码并预览，再编辑保存")
        }

        // ── ② 未改内容 ⇒ 不重写（字节级不变）──────────────────────────
        if (text == doc.text && encoding.charset == doc.charset && encoding.withBom == doc.keepsBom) {
            stats.onUnchangedSkipped()
            encoding.onCommitted?.invoke(doc.rawBytes)
            EditorLog.debug("cufiles/editor/io.save skip-write | reason=unchanged (未改内容不重写)")
            return@withContext SaveOutcome.Saved(newVersion = doc.version, atomic = true)
        }

        // ── ③ 换行策略：逐字保留原文每个换行；原文「统一风格」且用户没混入新风格时才按原文风格写 ──
        val textToWrite = applyLineEndingPolicy(doc, text)
        val bom = if (encoding.withBom) (TextEncoding.bomFor(encoding.charset) ?: ByteArray(0)) else ByteArray(0)
        val bytes = try {
            encodeStrictly(textToWrite, encoding.charset, bom)
        } catch (e: TextEncodingException) {
            EditorLog.warn("cufiles/editor/io.save encode-failed", e)
            return@withContext SaveOutcome.Failed(
                userReason = e.message,
                draftKept = true,
                cause = e,
            )
        }
        EditorLog.debug("cufiles/editor/io.save encoded | bytes=${bytes.size} | bomBytes=${bom.size}")

        stats.onStaged()
        val outcome = when (refLocation(doc)) {
            is FileLocation.RemotePath -> remoteSave(doc.ref, bytes, expectedVersion)
            else -> saveTarget.save(doc.ref.location, bytes, expectedVersion) { }
        }
        EditorLog.debug("cufiles/editor/io.save outcome | ${outcome::class.simpleName}")
        if (outcome is SaveOutcome.Saved) encoding.onCommitted?.invoke(bytes)
        outcome
    }

    override suspend fun saveAs(text: String, encoding: EditorEncoding, target: EditorSaveTarget): SaveOutcome =
        withContext(ioDispatcher) {
            val bom = if (encoding.withBom) (TextEncoding.bomFor(encoding.charset) ?: ByteArray(0)) else ByteArray(0)
            val bytes = try {
                encodeStrictly(text, encoding.charset, bom)
            } catch (e: TextEncodingException) {
                return@withContext SaveOutcome.Failed(userReason = e.message, draftKept = true, cause = e)
            }
            stats.onStaged()
            when (val loc = target.ref.location) {
                is FileLocation.RemotePath -> remoteSave(target.ref, bytes, expectedVersion = null)
                else -> {
                    // 另存为：目标尚不存在时不做版本校验（版本为 "absent"）
                    val version = saveTarget.versionOf(loc)
                    saveTarget.save(loc, bytes, version) { }
                }
            }
        }

    // ------------------------------------------------------------ 内部：读取

    private data class BoundedRead(val bytes: ByteArray, val reachedLimit: Boolean)

    private suspend fun readDocument(ref: EditorDocumentRef, knownHead: ByteArray?, suggested: Charset?): LoadedDocument {
        val before = versionOf(ref)
        val read = readBounded(ref, limits.previewMaxBytes, knownHead)
        val after = versionOf(ref)
        if (before != after) throw IOException("读取期间文件已更改，请重新打开")
        return decodeLoaded(ref, read.bytes, read.reachedLimit, suggested, after)
    }

    /** 两种后端都会重新从头打开。探测头仅用于预估容量，不能与另一次读取的字节拼接。 */
    private suspend fun readBounded(ref: EditorDocumentRef, limit: Int, knownHead: ByteArray?): BoundedRead {
        val location = ref.location
        val stream: InputStream = when (location) {
            is FileLocation.LocalPath -> {
                val archive = com.cufiles.core.ArchivePaths.parse(location)
                if (archive != null) {
                    com.cufiles.data.ArchiveReader().openEntryStream(archive.archivePath, archive.innerPath).getOrThrow()
                } else {
                    val file = File(com.cufiles.data.StoragePaths.canonical(location.path))
                    if (file.isDirectory) throw IOException("这是目录，不是文本文件")
                    file.inputStream()
                }
            }
            is FileLocation.RemotePath -> {
                val source = RemoteEditorIORegistry.readerFor(location.configId)
                    ?: throw IOException("该远端位置尚未接入编辑器读取")
                val r = source.read(ref, limit)
                    .getOrElse { throw IOException(it.message ?: "远端读取失败", it) }
                return if (r.bytes.size > limit) BoundedRead(r.bytes.copyOf(limit), true)
                else BoundedRead(r.bytes, r.reachedLimit)
            }
            is FileLocation.SafUri -> treeInput?.invoke(location) ?: throw IOException("文件夹授权不可用")
        }
        stream.use { input ->
            // 按实际文件大小分配，小文件不必为预览上限预留数 MB。
            var buf = ByteArray(maxOf(knownHead?.size ?: 0, input.available(), 1024).coerceAtMost(limit))
            var read = 0
            while (read < limit) {
                if (read == buf.size) {
                    val extra = input.read()
                    if (extra < 0) break
                    buf = buf.copyOf(buf.size + minOf(buf.size, limit - buf.size))
                    buf[read++] = extra.toByte()
                    continue
                }
                val n = input.read(buf, read, buf.size - read)
                if (n <= 0) break
                read += n
            }
            // 再探一字节：读到了 ⇒ 文件比上限大 ⇒ 只能给部分预览（正文**最多** limit 字节）
            val more = if (read == limit) input.read() != -1 else false
            return BoundedRead(if (read == buf.size) buf else buf.copyOf(read), more)
        }
    }

    // ------------------------------------------------------------ 内部：解码

    private fun decodeLoaded(
        ref: EditorDocumentRef,
        bytes: ByteArray,
        reachedLimit: Boolean,
        suggested: Charset?,
        version: String?,
    ): LoadedDocument {
        // 「真实读取量」：reachedLimit=true ⇒ 文件比预览上限大 ⇒ 只加载了一部分
        val fullyLoaded = !reachedLimit
        val guess = TextEncoding.detectByBom(bytes)
        val charset: Charset
        val isCertain: Boolean
        when {
            guess != null -> {
                charset = guess.charset
                isCertain = true
            }
            else -> {
                val g = TextEncoding.detectWithoutBom(bytes)
                when {
                    g is com.cufiles.core.CharsetGuess.Certain -> {
                        charset = g.charset; isCertain = true
                    }
                    g is com.cufiles.core.CharsetGuess.Probable -> {
                        charset = g.charset; isCertain = false
                    }
                    suggested != null -> {
                        charset = suggested; isCertain = false
                    }
                    else -> {
                        // 无 BOM、非 UTF-8/16 ⇒ 旧编码不可自动区分 ⇒ 保守按 UTF-8 严格试一次，
                        // 失败就报「需手选」（控制器把它变成 FAILED + 让用户选编码预览）
                        charset = Charsets.UTF_8; isCertain = false
                    }
                }
            }
        }
        return buildDocument(ref, bytes, charset, isCertain, fullyLoaded, version)
    }

    private fun decodeWith(doc: LoadedDocument, charset: Charset, userChosen: Boolean): LoadedDocument {
        // 重新解释：解不动就失败（用户看到了明确原因，而不是乱码）
        return buildDocument(doc.ref, doc.rawBytes, charset, certain = userChosen, doc.rawBytesLoaded, doc.version)
    }

    private fun buildDocument(
        ref: EditorDocumentRef,
        raw: ByteArray,
        charset: Charset,
        certain: Boolean,
        rawBytesLoaded: Boolean,
        version: String?,
    ): LoadedDocument {
        val body = TextEncoding.stripBom(raw)
        // 预览上限可能落在多字节字符中间。解码器只保留末尾不完整的字节，正文中间仍严格报错。
        val decoded = if (rawBytesLoaded) TextEncoding.strictDecode(body, charset) else runCatching {
            val decoder = charset.newDecoder()
            val output = java.nio.CharBuffer.allocate(kotlin.math.ceil(body.size * decoder.maxCharsPerByte()).toInt())
            val result = decoder.decode(java.nio.ByteBuffer.wrap(body), output, false)
            if (!result.isUnderflow) result.throwException()
            output.flip()
            output.toString()
        }
        if (decoded.isFailure) {
            // 首次打开且编码不确定（GBK/Big5/Shift_JIS 之间无法区分）⇒ 不猜、不乱码、不崩：
            // 给一份「待手选编码」的文档（正文为空、needsCharsetChoice=true），页面让用户手选并预览。
            if (!certain) {
                val bomGuess = TextEncoding.detectByBom(raw)?.bom ?: ByteArray(0)
                return LoadedDocument(
                    ref = ref, charset = charset, bom = bomGuess, bomLength = bomGuess.size, text = "",
                    lineEndings = TextEncoding.detectLineEndings(""), version = version, rawBytes = raw,
                    rawBytesLoaded = rawBytesLoaded, encodingCertain = false,
                    sizeTier = limits.tierFor(raw.size), needsCharsetChoice = true,
                )
            }
            throw TextEncodingException("无法按 ${charset.name()} 解码：${decoded.exceptionOrNull()?.message}")
        }
        val text = decoded.getOrThrow()
        val bom = raw.copyOf(minOf(raw.size, TextEncoding.detectByBom(raw)?.bom?.size ?: 0))
        return LoadedDocument(
            ref = ref,
            charset = charset,
            bom = bom,
            bomLength = bom.size,
            text = text,
            lineEndings = TextEncoding.detectLineEndings(text),
            version = version,
            rawBytes = raw,
            rawBytesLoaded = rawBytesLoaded,
            encodingCertain = certain,
            sizeTier = limits.tierFor(raw.size),
        )
    }

    private suspend fun versionOf(ref: EditorDocumentRef): String? = when (val loc = ref.location) {
        is FileLocation.LocalPath -> saveTarget.versionOf(com.cufiles.core.ArchivePaths.parse(loc)?.archiveLocation ?: loc)
        is FileLocation.RemotePath -> RemoteEditorIORegistry.writerFor(loc.configId)?.version(ref)
        is FileLocation.SafUri -> saveTarget.versionOf(loc)
    }

    private fun refLocation(doc: LoadedDocument): FileLocation = doc.ref.location

    // ------------------------------------------------------------ 内部：写入

    /**
     * 换行策略（用户原话：「保留原 BOM、LF/CRLF、末尾有无换行」+「混合换行不能一次保存就无提示全量规范化」）。
     *
     * 缓冲里的正文**就是原文逐字节解码后的字符串**（[buildDocument] 不做任何换行归一化），
     * 所以「保留」的实现就是**不碰它**：原 CRLF 仍是 CRLF、原 LF 仍是 LF、
     * 原文混合仍然逐字混合、末尾有无换行也逐字一致。
     *
     * **⇒ 本层不做任何静默规范化。** 若保存时正文变成了混合（用户粘贴进另一种换行），
     * 由控制器通过 [EditorController] 的 `notice` 提示，用户可选择另存为统一风格。
     */
    internal fun applyLineEndingPolicy(@Suppress("UNUSED_PARAMETER") doc: LoadedDocument, text: String): String = text

    /** 严格编码（用户示范）：只写暂存目标；有字符表示不了 ⇒ 抛 [TextEncodingException]。 */
    internal fun encodeStrictly(text: String, charset: Charset, bom: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        writeTextToStaging(out, charset, bom, text).getOrThrow()
        return out.toByteArray()
    }

    // ------------------------------------------------------------ 内部：远端写

    private suspend fun remoteSave(ref: EditorDocumentRef, bytes: ByteArray, expectedVersion: String?): SaveOutcome {
        val loc = ref.location as FileLocation.RemotePath
        val sink = RemoteEditorIORegistry.writerFor(loc.configId)
            ?: return SaveOutcome.ReadOnly("该远端位置尚未接入编辑器写回（远端只读）")
        return sink.stageAndCommit(ref, bytes, expectedVersion) { }
    }

    companion object {
        /**
         * 严格编码并写入暂存目标（用户给的示范，逐字对应）。
         *
         * **⚠️ 这个函数成功不等于文件已保存** —— 它只写 [staging]，提交由调用方完成。
         */
        fun writeTextToStaging(
            staging: OutputStream,
            explicitCharset: Charset,
            originalBom: ByteArray,
            textWithChosenLineEndings: String,
        ): Result<Unit> = try {
            val encoder = explicitCharset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            staging.use { out ->
                out.write(originalBom)
                OutputStreamWriter(out, encoder).use { writer -> writer.write(textWithChosenLineEndings) }
            }
            Result.success(Unit)
        } catch (e: CharacterCodingException) {
            // 「编码器必须报告无法表示的字符」⇒ **报告**（Result.failure），不让异常飞到调用方；
            // 关闭/刷新时的编码异常也由此统一算作保存失败。
            Result.failure(
                TextEncodingException(
                    "有字符无法用 ${explicitCharset.name()} 表示，换一种编码或删掉该字符",
                    e,
                ),
            )
        }
    }
}
