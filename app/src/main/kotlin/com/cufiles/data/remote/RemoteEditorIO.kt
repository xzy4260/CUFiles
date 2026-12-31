package com.cufiles.data.remote

import com.cufiles.core.FileLocation
import com.cufiles.core.editor.EditorDocumentRef
import com.cufiles.core.editor.RemoteEditorIORegistry
import com.cufiles.core.editor.RemoteReadResult
import com.cufiles.core.editor.RemoteReadSource
import com.cufiles.core.editor.RemoteWriteSink
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.SaveOutcome
import com.cufiles.data.SaveProgress
import com.cufiles.data.SavePhase
import com.jcraft.jsch.ChannelSftp
import java.io.ByteArrayOutputStream
import java.io.InputStream

/**
 * **远端编辑器 IO**：把编辑器的读/写接到 `data/remote` 目录 上（0.1.24 t25）。
 *
 * ## 它补的那个洞（用户原话）
 *
 * `editor-core` 早就定义好了 `RemoteEditorIORegistry`（`core/editor/EditorDocumentIO.kt:226`），
 * 而 **`data/remote` 目录 从来没有注册过实现**：
 * ```bash
 * $ grep -rn "RemoteEditorIORegistry.register" app/src/main/kotlin
 *   （空 —— 全仓零处注册）
 * ```
 * **⇒ 远端文档一律 `FAILED`/只读。而用户明确禁止这件事：**
 * > **「远端不能一律降级成只读来躲避实现。」**
 *
 * ## 只注册**有真实环境验过**的协议
 *
 * | 协议 | 注册？ | 为什么 |
 * |---|---|---|
 * | **SFTP** | ✅ **读 + 写** | 有真实 sshd（@2174）+ 已验过读（`SftpLeaseLiveTest`）|
 * | FTP / WebDAV / S3 / SMB | ❌ **不注册** | **没有真实服务器验过** ⇒ 注册了就是"假可用" |
 *
 * **未注册 ⇒ `writerFor(configId)` 返回 `null` ⇒ 编辑器按只读处理** ——
 * **那是诚实的只读**（它知道"我没验过"），不是"假装支持然后失败"。
 *
 * ## 与 `OpenRead` / `SftpPull` 的关系
 *
 * 本类**不自己碰 channel** —— 全部走 `RemoteFileRepository.openRead`（带 gate + 超时）
 * 与 `SftpPull`（租约内消费）。理由：
 * - 编辑器读的是"有界探测头"（1~8 MiB），**必须能被取消**；
 * - 而 `SftpPull.readInto` 的**块边界 `checkActive()`** 正是取消的生效点。
 *
 * ## 写回的流程（用户要求"按真实后端能力暂存、核对、提交"）
 *
 * ```
 * ① version(ref)         stat 拿 lastModified + size 拼版本串
 * ② 冲突检测             expectedVersion != 当前 ⇒ SaveOutcome.Conflict（**不静默覆盖**）
 * ③ 写 <target>.part-<id>  租约内流式写临时名
 * ④ 核对长度             写的字节数必须等于期望
 * ⑤ rename 覆盖          SFTP 的 rename 是**服务端原子操作** ⇒ atomicReplace = true
 * ⑥ 失败分类             写途中失败 ⇒ Failed(draftKept = true) + "结果待核对"
 * ```
 */
internal object RemoteEditorIO {

    /**
     * 这条配置的协议是否**支持写回**（且我们验过）。
     *
     * 只有 SFTP 为真。**它不是能力探测**，而是"我们已经用真实服务器验过这个协议的写"。
     */
    private fun supportsWrite(protocol: RemoteProtocol): Boolean =
        protocol == RemoteProtocol.SFTP

    /**
     * 注册这条配置的读写实现。
     *
     * @param repository 用来读（带 gate + 超时）；写走 [RemoteWriteSink] 自己的租约
     * @return 是否注册了**写**（`false` = 只注册了读 ⇒ 编辑器只读）
     */
    fun registerFor(
        config: RemoteConfig,
        repository: RemoteFileRepository,
    ): Boolean {
        val configId = config.id
        // 读：所有注册进来的协议都支持（`openRead` 六协议都有实现路径，未实现的会明确拒绝）
        RemoteEditorIORegistry.registerReader(
            configId,
            SftpEditorReadSource(config, repository),
        )
        // 写：只注册**验过**的协议
        if (!supportsWrite(config.protocol) || !config.allowsWrites) {
            RemoteEditorIORegistry.unregisterWriter(configId)
            PrivilegeLog.debug(
                SftpLog.TAG,
                "编辑器写回未注册（协议 ${config.protocol.key} 不可写或已设为只读）" +
                    "⇒ 该配置只读 cfg=${SftpLog.shortConfigId(configId)}",
            )
            return false
        }
        RemoteEditorIORegistry.registerWriter(
            configId,
            SftpEditorWriteSink(config, repository),
        )
        PrivilegeLog.debug(
            SftpLog.TAG,
            "编辑器读写已注册 cfg=${SftpLog.shortConfigId(configId)} 协议=${config.protocol.key}",
        )
        return true
    }

    /** 断开后释放旧仓储。已打开的文档再次保存时仍能得到明确的只读原因。 */
    fun revokeWrite(configId: String) {
        RemoteEditorIORegistry.registerWriter(configId, ReadOnlySink)
        RemoteEditorIORegistry.unregisterReader(configId)
    }

    /** 断开后用的"明确只读"实现。 */
    private object ReadOnlySink : RemoteWriteSink {
        override val writable = false
        override val atomicReplace: Boolean = false
        override suspend fun version(ref: EditorDocumentRef): String? = null
        override suspend fun stageAndCommit(
            ref: EditorDocumentRef,
            bytes: ByteArray,
            expectedVersion: String?,
            onProgress: (SaveProgress) -> Unit,
        ): SaveOutcome = SaveOutcome.ReadOnly(
            "这条网络存储已断开：请重新连接后再保存，或用「另存为」保存到本机",
        )
    }
}

/**
 * 远端**有界读**（编辑器的探测头）。
 *
 * 走 `RemoteFileRepository.openRead`（带 gate + 超时）⇒ `SftpPull.readInto`（租约内消费）。
 *
 * ## 为什么"有界"（用户要求的三档预算）
 *
 * | 档 | 上限 | 行为 |
 * |---|---|---|
 * | 可编辑 | 1 MiB | 正常编辑 + 完整高亮 |
 * | 降级高亮 | 2 MiB | 可编辑，建议降级高亮 |
 * | 只读预览 | 8 MiB | 只读部分预览，**严禁覆盖** |
 *
 * 读到上限时再探一字节，确认确实还有未读内容才标为部分预览。
 * **绝不能为了"判断是不是文本"就把 500 MiB 读进来。**
 */
private class SftpEditorReadSource(
    private val config: RemoteConfig,
    private val repository: RemoteFileRepository,
) : RemoteReadSource {

    override suspend fun read(ref: EditorDocumentRef, limit: Int): Result<RemoteReadResult> {
        val location = ref.location
        if (location !is FileLocation.RemotePath) {
            return Result.failure(
                RemoteError.Io("编辑器读请求给的不是远端路径：$location"),
            )
        }
        if (limit < 0) return Result.failure(IllegalArgumentException("读取上限不能为负数"))
        val remotePath = RemoteConfig.normalizeRemote(location.path)
        val startedAt = SftpLog.begin(
            requestId = SftpLog.newRequestId(),
            paneId = "-",
            configId = config.id,
            generation = SftpSessionGeneration.current,
            stage = SftpLog.Stage.REMOTE_READ,
            detail = "编辑器探测头 limit=$limit ${SftpLog.redactedPath(remotePath)}",
        )
        val requestId = SftpLog.newRequestId()

        return when (val opened = repository.openRead(location)) {
            is com.cufiles.data.FileResult.Failed -> {
                val cause = (opened.error as? com.cufiles.data.FileOperationError.IoFailure)?.cause
                SftpLog.fail(
                    requestId = requestId, paneId = "-", configId = config.id,
                    generation = SftpSessionGeneration.current,
                    stage = SftpLog.Stage.REMOTE_READ,
                    reason = opened.error.userMessage(), startedAt = startedAt,
                    error = cause, classified = "NeedsUser",
                )
                Result.failure(cause ?: IllegalStateException(opened.error.userMessage()))
            }
            is com.cufiles.data.FileResult.Ok -> {
                val stream = opened.value
                try {
                    val buffer = ByteArrayOutputStream(minOf(limit, 64 * 1024))
                    val chunk = ByteArray(SftpPull.CHUNK_SIZE)
                    var total = 0
                    var reachedLimit = false
                    // 与本地读取一致。恰好等于上限时多探一字节，区分完整文档和部分预览。
                    stream.use { input ->
                        while (true) {
                            val allowed = minOf(chunk.size, limit - total)
                            if (allowed <= 0) {
                                reachedLimit = input.read() != -1
                                break
                            }
                            val read = input.read(chunk, 0, allowed)
                            if (read < 0) break
                            buffer.write(chunk, 0, read)
                            total += read
                        }
                    }
                    SftpLog.ok(
                        requestId = requestId, paneId = "-", configId = config.id,
                        generation = SftpSessionGeneration.current,
                        stage = SftpLog.Stage.REMOTE_READ,
                        detail = "读到 $total 字节 reachedLimit=$reachedLimit", startedAt = startedAt,
                    )
                    Result.success(RemoteReadResult(buffer.toByteArray(), reachedLimit))
                } catch (t: Throwable) {
                    SftpLog.fail(
                        requestId = requestId, paneId = "-", configId = config.id,
                        generation = SftpSessionGeneration.current,
                        stage = SftpLog.Stage.REMOTE_READ,
                        reason = "编辑器读中断", startedAt = startedAt,
                        error = t, classified = "Recoverable",
                    )
                    Result.failure(t)
                }
            }
        }
    }
}

/**
 * 远端**写回**（暂存 → 核对 → 提交），只对 SFTP 注册。
 *
 * ## `atomicReplace = true` 的依据（不是猜的）
 *
 * SFTP 的 `rename` 是 **`SSH_FXP_RENAME`** —— 服务端**原子**改名。
 * ⇒ "写临时名 → rename 覆盖" 在整个过程里，目标文件**要么是旧的、要么是新的**，
 * 不会出现"写了一半"的中间态。
 *
 * ## 写途中断线为什么是 `Failed(draftKept = true)` 而不是别的
 *
 * 用户表格：*「上传、覆盖、移动、重命名、删除途中断线 ⇒ **不得无条件重放**。
 * 服务器可能已经执行。先核对源、目标和临时对象；不能确认就报告"结果待核对"」*
 *
 * 而 `SaveOutcome` **没有"结果未知"这个态**（只有 `Saved`/`Conflict`/`ReadOnly`/`Failed`）。
 * ⇒ 用 `Failed(draftKept = true, userReason = "…结果待核对…")`：
 * - `draftKept = true` 保住用户内容（用户硬要求）；
 * - `Failed` **不是** `Conflict` ⇒ UI 不会静默覆盖；
 * - 文案明确说"服务器可能已保存，请重新打开确认"。
 *
 * ## 临时文件用 `<name>.part-<requestId>`
 *
 * 与 `SftpPull.downloadTo` 同一纪律：**每次请求独立**，重试不复用同一个临时名
 * （"不能一边把前半段交给调用者，一边重试后从第 0 字节继续往同一输出追加"）。
 */
private class SftpEditorWriteSink(
    private val config: RemoteConfig,
    private val repository: RemoteFileRepository,
) : RemoteWriteSink {

    override val atomicReplace: Boolean = true

    /**
     * 版本标记 = `lastModified` + `size`。
     *
     * ## 为什么是这两个的组合
     *
     * | 单独用 | 缺陷 |
     * |---|---|
     * | 只有 `lastModified` | 同一秒内两次修改**分不出来**（SFTP 的 mtime 精度常是秒）|
     * | 只有 `size` | 改了内容但长度不变（改一个字符）**分不出来** |
     * | **两者组合** | 覆盖绝大多数"被别人改过"的情形；而两者都相同基本意味着没变 |
     *
     * **⚠️ 它不是密码学意义的版本**（没有内容哈希）。要做到"绝对不误判"需要读全文算哈希
     * —— 那对 8 MiB 文档是"每次保存前读一遍"，代价不可接受。
     * **⇒ 这是有意的折中，已记入 `docs/T25-REMOTE-EDITOR-IO.md` 的未完成项。**
     */
    override suspend fun version(ref: EditorDocumentRef): String? {
        val location = ref.location as? FileLocation.RemotePath ?: return null
        val remotePath = RemoteConfig.normalizeRemote(location.path)
        return try {
            val entry = statOf(remotePath) ?: return null
            "${entry.lastModified}:${entry.size}"
        } catch (t: Throwable) {
            // 拿不到版本 ⇒ 返回 null（不猜）。调用方据此的行为是"不做冲突检测"。
            null
        }
    }

    override suspend fun stageAndCommit(
        ref: EditorDocumentRef,
        bytes: ByteArray,
        expectedVersion: String?,
        onProgress: (SaveProgress) -> Unit,
    ): SaveOutcome {
        val location = ref.location
        if (location !is FileLocation.RemotePath) {
            return SaveOutcome.Failed("编辑器保存目标不是远端路径", draftKept = true)
        }
        val remotePath = RemoteConfig.normalizeRemote(location.path)
        val requestId = SftpLog.newRequestId()
        val paneId = "-"
        val generation = SftpSessionGeneration.current

        // ── ① 冲突检测（**在写之前**，用户要求"不静默覆盖"）──────────────
        val startedAt = SftpLog.begin(
            requestId = requestId, paneId = paneId, configId = config.id,
            generation = generation, stage = SftpLog.Stage.COMMIT,
            detail = "保存 ${SftpLog.redactedPath(remotePath)} expected=$expectedVersion",
        )
        onProgress(SaveProgress(0, bytes.size.toLong(), SavePhase.CHECKING))

        if (expectedVersion != null) {
            val current = version(ref)
            if (current != expectedVersion) {
                SftpLog.fail(
                    requestId = requestId, paneId = paneId, configId = config.id,
                    generation = generation, stage = SftpLog.Stage.COMMIT,
                    reason = "版本冲突（期望 $expectedVersion，实际 $current）—— 不覆盖",
                    startedAt = startedAt, classified = "NeedsUser",
                )
                return SaveOutcome.Conflict(expectedVersion = expectedVersion, actualVersion = current)
            }
        }

        // ── ② 写临时名（每次请求独立名，重试不复用）──────────────────────
        val partPath = "$remotePath.part-$requestId"
        onProgress(SaveProgress(0, bytes.size.toLong(), SavePhase.WRITING))
        val wrote = try {
            writeAll(partPath, bytes) { done ->
                onProgress(SaveProgress(done, bytes.size.toLong(), SavePhase.WRITING))
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            // 用户取消 ⇒ **正常收尾**：清掉临时文件、**不弹"连接故障"**。
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { deleteQuietly(partPath) } }
            SftpLog.cancelled(
                requestId = requestId, paneId = paneId, configId = config.id,
                generation = generation, stage = SftpLog.Stage.CANCEL, startedAt = startedAt,
            )
            throw cancelled
        } catch (t: Throwable) {
            // ⚠️ **写途中失败** ⇒ 结果待核对（服务器可能已写下部分内容）
            runCatching { deleteQuietly(partPath) }
            SftpLog.fail(
                requestId = requestId, paneId = paneId, configId = config.id,
                generation = generation, stage = SftpLog.Stage.COMMIT,
                reason = "写入中断（结果待核对）", startedAt = startedAt,
                error = t, classified = "ResultUnknown",
            )
            return SaveOutcome.Failed(
                userReason = "写入中断，服务器可能已保存 —— 请重新打开该文件确认内容后再决定是否重试",
                draftKept = true,
                cause = t,
            )
        }

        // ── ③ 核对长度（写的必须等于期望的）────────────────────────────
        if (wrote != bytes.size.toLong()) {
            runCatching { deleteQuietly(partPath) }
            return SaveOutcome.Failed(
                userReason = "写入长度不符（期望 ${bytes.size} 字节，实际 $wrote 字节）—— 已放弃本次保存",
                draftKept = true,
            )
        }

        // ── ④ 原子提交（rename 覆盖）──────────────────────────────────
        onProgress(SaveProgress(bytes.size.toLong(), bytes.size.toLong(), SavePhase.REPLACING))
        try {
            if (statOf(partPath)?.size != bytes.size.toLong()) {
                runCatching { deleteQuietly(partPath) }
                return SaveOutcome.Failed("无法确认远端临时文件长度，已放弃替换", draftKept = true)
            }
            if (expectedVersion != null) {
                val current = version(ref)
                if (current != expectedVersion) {
                    runCatching { deleteQuietly(partPath) }
                    return SaveOutcome.Conflict(expectedVersion, current)
                }
            }
            renameOver(partPath, remotePath)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { runCatching { deleteQuietly(partPath) } }
            throw cancelled
        } catch (t: Throwable) {
            // rename 失败 ⇒ **目标文件仍是旧的**（rename 要么成功要么没发生）
            runCatching { deleteQuietly(partPath) }
            SftpLog.fail(
                requestId = requestId, paneId = paneId, configId = config.id,
                generation = generation, stage = SftpLog.Stage.COMMIT,
                reason = "提交替换失败（目标未被修改）", startedAt = startedAt,
                error = t, classified = "Recoverable",
            )
            return SaveOutcome.Failed(
                userReason = "已写入临时文件但提交失败，原文件**未被修改**：${userMessageOf(t)}",
                draftKept = true,
                cause = t,
            )
        }

        onProgress(SaveProgress(bytes.size.toLong(), bytes.size.toLong(), SavePhase.DONE))
        val newVersion = version(ref)
        SftpLog.ok(
            requestId = requestId, paneId = paneId, configId = config.id,
            generation = generation, stage = SftpLog.Stage.COMMIT,
            detail = "已保存 ${bytes.size} 字节 新版本=$newVersion", startedAt = startedAt,
        )
        return SaveOutcome.Saved(newVersion = newVersion, atomic = true)
    }

    // ── 内部：全部走租约，绝不自己碰 channel ────────────────────────────

    private suspend fun statOf(remotePath: String): RemoteEntry? =
        repository.statForEditor(remotePath)

    private suspend fun writeAll(
        remotePath: String,
        bytes: ByteArray,
        onProgress: (Long) -> Unit,
    ): Long {
        val stream = java.io.ByteArrayInputStream(bytes)
        return try {
            // 走仓储的写入口（带 gate + 超时 + 分类），不自己借通道
            when (val result = repository.writeFileForEditor(remotePath, bytes.size.toLong(), stream)) {
                is com.cufiles.data.FileResult.Ok -> {
                    onProgress(bytes.size.toLong())
                    bytes.size.toLong()
                }
                is com.cufiles.data.FileResult.Failed -> {
                    val cause = (result.error as? com.cufiles.data.FileOperationError.IoFailure)?.cause
                    throw cause ?: IllegalStateException(result.error.userMessage())
                }
            }
        } finally {
            runCatching { stream.close() }
        }
    }

    private suspend fun renameOver(from: String, to: String) {
        when (val result = repository.renamePathForEditor(from, to)) {
            is com.cufiles.data.FileResult.Ok -> Unit
            is com.cufiles.data.FileResult.Failed -> {
                val cause = (result.error as? com.cufiles.data.FileOperationError.IoFailure)?.cause
                throw cause ?: IllegalStateException(result.error.userMessage())
            }
        }
    }

    private suspend fun deleteQuietly(remotePath: String) {
        repository.deletePathForEditor(remotePath)
    }

    private fun userMessageOf(t: Throwable): String =
        (t as? RemoteError)?.userMessage ?: t.message ?: t::class.java.simpleName
}
