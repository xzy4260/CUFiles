package com.cufiles.data.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * **在租约有效期内完整消费远端输入**（0.1.24 t18 第 5 步，用户给的 `pullOnce` 示范）。
 *
 * ## 为什么不返回裸流（用户第 3 条约束的落地）
 *
 * 用户原话：
 * > *「**谁创建远端流，谁保证消费完成前通道仍活着**。优先提供 `readInto`、
 * > `downloadTo` 或"在租约内消费"的接口，**不返回一个生命周期不明的裸流**」*
 *
 * **⇒ 裸流的两个具体事故**（正是候选 ①）：
 * ```
 * ① 仓储返回流 → 外层 finally 执行 channel.disconnect() → 调用方读流 ⇒ Pipe closed
 * ② 流返回后租约归还 ⇒ 另一栏借到同一条通道 ⇒ 读流 ⇒ 串台 / Pipe closed
 * ```
 * 两者都**不是远端故障**，而被报成故障。
 *
 * ⇒ 本文件提供**两个消费型接口**，把"通道有效"这件事**封装在租约内部**：
 *
 * | 接口 | 用途 | 内存 |
 * |---|---|---|
 * | [readInto]（本文件 `OffsetSink`）| 边读边写（编辑器有界预览、暂存下载）| **不整文件进内存** |
 * | [downloadTo] | 下到 `.part` 临时文件，成功才提交 | 同上 |
 *
 * ## `.part` 纪律（用户示范里最容易被忽略的一条）
 *
 * > *「**只写本次请求的私有临时文件，不写最终目标**；外层负责遇错清理 `.part`，
 * > 重试使用新的临时目标。」*
 * > *「**不能一边把前半段交给调用者，一边重试后从第 0 字节继续往同一输出追加**。」*
 *
 * 落地：
 * - [downloadTo] 写 `目标名.part-<requestId>`（**每次请求独立**，重试不复用）；
 * - 只有**完整读完且长度校验通过**才 `renameTo(最终目标)`；
 * - 任何失败 ⇒ 删掉自己的 `.part`，**最终目标保持原样**（不留下半截文件）。
 */
internal object SftpPull {

    /** 读块的默认大小（64 KiB —— 与 `core/FileTransfer` 的 `chunkSize` 同口径）。 */
    const val CHUNK_SIZE: Int = 64 * 1024

    /**
     * 一次读取的长度上限（字节）。
     *
     * `null` = 不限（复制整文件）；给值时超额抛 [SizeLimitExceeded]。
     * 用途：编辑器"有界探测头"只读前 N 字节，**不该把 500MB 的文件读进来**。
     */
    class SizeLimitExceeded(val limit: Long) : IOException("超过本次读取上限（$limit 字节）")

    /**
     * **把远端文件读进一个 `OutputStream`**，在租约内完成。
     *
     * ## 三条纪律
     *
     * 1. **每块之间 `abort.checkActive()`** —— 这是"用户取消"能在**块边界**生效的地方。
     *    只靠 `channel.disconnect()` 打断阻塞读是**不够**的：已读进内存的那块仍会被写出，
     *    而且顺序不可控。⇒ 每轮检查，才能在下一块开始前干净退出。
     * 2. **长度校验**：协议给出 `size`（`SftpATTRS.size`）时，**实读必须相等**；
     *    不等就抛 —— 否则会**静默产生截断/多余内容**（用户最不能接受的失败形态）。
     * 3. **不 close 调用方的 `OutputStream`** —— 它可能还要继续写（例如多文件拼接）。
     *
     * @param declaredSize 协议给的期望长度（`-1`/`null` = 服务器没给，跳过校验）
     * @return 实际写出的字节数
     */
    suspend fun readInto(
        channel: ChannelSftp,
        remotePath: String,
        sink: OutputStream,
        abort: AbortHook,
        byteLimit: Long? = null,
        declaredSize: Long? = null,
        onProgress: ((Long) -> Unit)? = null,
    ): Long {
        abort.checkActive()
        val input = try {
            channel.get(remotePath)
        } catch (e: SftpException) {
            throw e.toRemoteError(remotePath)
        }

        var total = 0L
        val buffer = ByteArray(CHUNK_SIZE)
        try {
            while (true) {
                // ① 每轮先查取消（块边界生效）
                abort.checkActive()

                val read = input.read(buffer)
                if (read < 0) break

                total += read
                // ② 上限：编辑器的"有界探测头"用它，避免把大文件读进内存
                val limit = byteLimit
                if (limit != null && total > limit) {
                    throw SizeLimitExceeded(limit)
                }
                sink.write(buffer, 0, read)
                onProgress?.invoke(total)
            }
        } finally {
            // 无论成功/取消/失败，**必须关远端流**（它挂在通道上）
            runCatching { input.close() }
        }

        // ③ 长度校验：只在协议给了期望值时做
        val expected = declaredSize?.takeIf { it >= 0 }
        if (expected != null && total != expected) {
            throw IOException(
                "远端文件长度与声明不符（声明 $expected 字节，实读 $total 字节）" +
                    "—— 可能是传输中断或服务器端文件被改动；**未补零**",
            )
        }
        return total
    }

    /**
     * **下到 `.part` 临时文件**，成功才提交到最终目标（用户示范的严格落地）。
     *
     * ## 为什么必须用 `.part` 而不是直接写目标
     *
     * | 直接写目标 | 写 `.part` 再提交 |
     * |---|---|
     * | 中途失败 ⇒ **目标变成半截文件**（用户以为下载成功） | 失败 ⇒ 删 `.part`，**目标原样不动** |
     * | 重试要从头覆盖（且无法区分"旧的"和"新的"） | 重试用**新** `.part`，互不干扰 |
     * | 另一栏可能读到写了一半的内容 | 目标只在完整时出现 |
     *
     * @param partSuffix 每次请求独立（用 `requestId`），**重试不复用同一个 `.part`**
     * @return 实际字节数
     */
    suspend fun downloadTo(
        channel: ChannelSftp,
        remotePath: String,
        target: File,
        abort: AbortHook,
        requestId: Long,
        byteLimit: Long? = null,
        declaredSize: Long? = null,
        onProgress: ((Long) -> Unit)? = null,
    ): Long {
        val part = File(target.parentFile, "${target.name}.part-$requestId")
        // 极端情况：上一次同 id 的残留（不该有，但要能自愈）
        runCatching { if (part.exists()) part.delete() }

        var written = 0L
        try {
            written = part.outputStream().use { out ->
                readInto(
                    channel = channel,
                    remotePath = remotePath,
                    sink = out,
                    abort = abort,
                    byteLimit = byteLimit,
                    declaredSize = declaredSize,
                    onProgress = onProgress,
                )
            }
            // ⚠️ 提交前再查一次取消：下载"完成"与"提交"之间用户仍可能取消，
            // 而提交是不可逆的（目标被替换）。
            abort.checkActive()
            if (!part.renameTo(target)) {
                // rename 失败（跨卷 / 目标被占用）：退化成"复制 + 删临时"
                part.copyTo(target, overwrite = true)
                if (!part.delete()) {
                    // 删不掉临时文件不该让整个下载失败（目标已经正确了）
                    com.cufiles.data.PrivilegeLog.warn(
                        SftpLog.TAG,
                        "下载已提交，但临时文件未能删除：${SftpLog.redactedPath(part.name)}",
                    )
                }
            }
            return written
        } catch (t: Throwable) {
            // 失败/取消：**清掉自己的 `.part`**，目标保持原样
            runCatching { if (part.exists()) part.delete() }
            throw t
        }
    }

    /**
     * `SftpException` → [RemoteError]（保留 `original`）。
     *
     * ⚠️ 与 `SftpRemoteClient.mapSftpError` **不是重复**：
     * 那个是 `private` 且覆盖的是"操作类"错误码；这里是"读文件"路径上的
     * 最小子集（`NO_SUCH_FILE` / `PERMISSION_DENIED` / 其它）。
     * **⇒ 若两处口径漂移，以 `mapSftpError` 为准** —— 已登记在文档的未完成项里。
     */
    fun SftpException.toRemoteError(path: String): RemoteError = when (id) {
        ChannelSftp.SSH_FX_NO_SUCH_FILE -> RemoteError.NotFound(path)
        ChannelSftp.SSH_FX_PERMISSION_DENIED -> RemoteError.Denied("没有权限：$path")
        ChannelSftp.SSH_FX_OP_UNSUPPORTED ->
            RemoteError.Unsupported("该操作", RemoteProtocol.SFTP)
        else -> RemoteError.Io(
            "SFTP 读取错误：${message ?: "id=$id"}",
            original = this,
        )
    }

    /** 读一次 `stat` 拿长度（拿不到给 `null`，**不猜**）。 */
    fun sizeOrNull(channel: ChannelSftp, remotePath: String): Long? = try {
        val attrs: SftpATTRS = channel.stat(remotePath)
        if (attrs.isDir) null else attrs.size
    } catch (e: Throwable) {
        null
    }
}
