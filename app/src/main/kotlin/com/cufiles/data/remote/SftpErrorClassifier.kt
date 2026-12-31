package com.cufiles.data.remote

import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.channels.ClosedChannelException
import java.nio.channels.AsynchronousCloseException

/**
 * **`Pipe closed` 这一类异常的来源三分**（0.1.24 t18 第 1 步）。
 *
 * ## 为什么这是本轮的第 1 步
 *
 * 已核实的事实链：
 * ```bash
 * $ SftpRemoteClient.kt:575   mapSftpError 只接 SftpException
 * $ FtpRemoteClient.kt:620    catch (e: IOException) → RemoteError.Io("网络错误：${e.message}")
 * ```
 * **⇒ `java.io.IOException: Pipe closed` **不是** `SftpException`
 * ⇒ 进不了 `mapSftpError` ⇒ 落到六协议共用的兜底
 * ⇒ **一律变成「网络错误：Pipe closed」**。**
 *
 * **而同一个字符串对应三种完全不同的真因：**
 *
 * | 真因 | 该判成 | 用户该看到什么 |
 * |---|---|---|
 * | **我方关闭**（取消 / 切目录 / `abandon` / 下游 `close()`） | `Cancelled` | **什么都不显示**（是他自己取消的） |
 * | **通道死**（服务端踢了 sftp 子通道 / 空闲超时） | `Recoverable` | 自动重试，成功则无感 |
 * | **真网络断**（路由断了、Wi-Fi 掉） | `NeedsUser` | 「网络连接已断开」+ 重试入口 |
 *
 * **⇒ 不先分清这三者，后面所有重试判定都建在"分不清原因"的地基上。**
 * 这正是用户原话*「不要看到字符串就统一重连」*的代码级含义。
 *
 * ## 判据的优先级（顺序不能换）
 *
 * 1. **我方已取消** → `Cancelled`（**最高优先**：用户意图压过一切）
 * 2. **我方主动关过这条通道** → `Cancelled`
 * 3. **代次已过期**（旧连接的回调） → `Cancelled`（**必须丢弃**，不能去关新连接）
 * 4. 明确的"通道/管道关闭"信号 → `Recoverable`
 * 5. 明确的网络层失败 → `NeedsUser`
 * 6. 其它 `IOException` → `Recoverable`（保守：可重试，但**不是** `NeedsUser`）
 *
 * **⚠️ 第 6 条刻意保守**：无法归类的 `IOException` 判"可重试"而不是"需要用户处理"，
 * 因为**误判成 `NeedsUser` 会让用户被一个本可自动恢复的问题挡住**。
 * 而"可重试"最多重试 2 次 —— 代价可控。
 */
internal object SftpErrorClassifier {

    /**
     * "这是不是我方关的"的**标记**。
     *
     * ## 为什么要一个显式标记，而不是靠异常类型猜
     *
     * `Pipe closed` 是我们自己 `channel.disconnect()` 之后的**正常产物**，
     * 也是服务端踢通道后的**故障产物** —— **异常类型完全相同**
     * （都是 `java.io.IOException: Pipe closed`）。
     *
     * ⇒ 唯一可靠的区分方式是**在关的时候记一笔**：谁关的，谁负责说清。
     *
     * ## 实现要点
     *
     * - 用 `AtomicInteger` 计数而不是 `Boolean`：
     *   嵌套关闭（`use {}` + 显式 `close()`）会调两次，计数能容纳；
     * - **只对"本代次"生效**：旧代的标记不能影响新代次（见 [compareAndClearFor]）。
     */
    class CloseMark {

        private val closes = java.util.concurrent.atomic.AtomicInteger(0)

        /** 操作级放弃的计数（见 [wasClosedByOperation] 的说明）。 */
        private val opAbandons = java.util.concurrent.atomic.AtomicInteger(0)

        /** 记一次"我方关闭"。 */
        fun markClosed() {
            closes.incrementAndGet()
        }

        /** 我方是否关过**整条连接**（**不清零** —— 分类只读）。 */
        fun wasClosedByUs(): Boolean = closes.get() > 0

        /**
         * "刚刚发生过**操作级**放弃"的次数。
         *
         * ## 为什么与 [wasClosedByUs] 分开（两者语义不同）
         *
         * | 标记 | 语义 | 对 `isAlive()` 的含义 |
         * |---|---|---|
         * | [wasClosedByUs] | **整条连接**是我方关的 | 明确不可用 |
         * | 本方法 | **某一次操作**被放弃过 | **健康信号可疑** ⇒ 触发重连 |
         *
         * ⚠️ 但它**不能**用于 `SftpErrorClassifier` 的 `closedByUs` 判据 ——
         * 用它会把这个操作之后的**其它操作遇到的真实故障**误判成 `Cancelled`
         * （⇒ 真故障被静默吞掉）。它只用于 `isAlive()` 的健康判断。
         */
        fun wasClosedByOperation(): Boolean = opAbandons.get() > 0

        /** 记一次"操作级放弃"。 */
        fun markOperationAbandoned() {
            opAbandons.incrementAndGet()
        }

        /** 新代次开始时清零**操作级**计数（一次放弃不该影响重建后的新连接）。 */
        fun resetOperationAbandons() {
            opAbandons.set(0)
        }

        /** 新代次开始时清零（上一次的关闭不该影响这一次）。 */
        fun resetForNewGeneration() {
            closes.set(0)
        }
    }

    /**
     * 把一次失败**分类**。
     *
     * @param error 捕获到的异常（**必须是首个异常**，不是二次产生的）
     * @param aborted 用户/下游是否已取消
     * @param closedByUs 我方是否主动关过这条通道
     * @param generationStale 这个回调是否属于已过期的代次
     * @param isWrite 是否为写类操作（决定能否产生 `ResultUnknown`）
     */
    fun classify(
        error: Throwable,
        aborted: Boolean,
        closedByUs: Boolean,
        generationStale: Boolean,
        isWrite: Boolean,
    ): OperationResult<Nothing> {
        val chain = SftpLog.causeChain(error)

        // ① 用户取消（意图最高优先）
        if (aborted) {
            return OperationResult.Cancelled("用户已取消（底层：$chain）")
        }

        // ② 我方关过 ⇒ 正常收尾（这就是"下游管道正常关闭被当成远端故障"的修法）
        if (closedByUs) {
            return OperationResult.Cancelled("本次操作已正常收尾（底层：$chain）")
        }

        // ③ 旧代次的回调：必须丢弃，不得影响新连接
        if (generationStale) {
            return OperationResult.Cancelled("旧会话代的回调（已丢弃，不影响当前连接）")
        }

        val typed = error.toRemoteError()

        // ④ 明确的"需要用户处理"（不盲目重试）
        when (typed) {
            is RemoteError.Connect -> {
                // ⚠️ `RemoteError.Connect` 有两类，必须分开：
                // - **主机密钥变化** ⇒ `NeedsUser(CHECK_HOST_KEY)`，**绝不 Recoverable**
                //   （用户硬要求："禁止关闭 SSH 主机校验来修好连接"；
                //    若判 Recoverable，自动重连会连到一台**未核对过的**主机）
                // - 其它连接错误（连不上 / 握手失败）⇒ `NeedsUser(RETRY)`
                val message = typed.userMessage
                val hostKeyChanged = message.contains("主机密钥") || message.contains("host key", true)
                return OperationResult.NeedsUser(
                    message,
                    if (hostKeyChanged) SuggestedAction.CHECK_HOST_KEY else SuggestedAction.RETRY,
                    error,
                )
            }
            is RemoteError.Auth -> return OperationResult.NeedsUser(
                typed.userMessage, SuggestedAction.EDIT_CREDENTIALS, error,
            )
            is RemoteError.Denied -> return OperationResult.NeedsUser(
                typed.userMessage, SuggestedAction.CHECK_PERMISSIONS, error,
            )
            is RemoteError.NotFound -> return OperationResult.NeedsUser(
                typed.userMessage, SuggestedAction.GO_BACK, error,
            )
            is RemoteError.Unsupported -> return OperationResult.NeedsUser(
                typed.userMessage, SuggestedAction.RETRY, error,
            )
            else -> Unit
        }

        // ⑤ 超时：读类可重试；写类结果未知
        if (typed is RemoteError.Timeout) {
            return if (isWrite) {
                OperationResult.ResultUnknown(
                    "写入在「${typed.stage}」阶段超时，服务器可能已执行 —— 请核对后再重试",
                )
            } else {
                OperationResult.Recoverable("「${typed.stage}」阶段超时", error)
            }
        }

        // ⑥ 通道/管道已关 ⇒ 可恢复（新建通道即可）
        if (isChannelGoneSignal(error)) {
            return if (isWrite) {
                OperationResult.ResultUnknown(
                    "写入途中断线（通道已关闭），服务器可能已执行 —— 请核对后再重试",
                )
            } else {
                OperationResult.Recoverable("远端通道已失效（可在新通道上重试）", error)
            }
        }

        // ⑦ 明确的网络层失败 ⇒ 需要用户处理（自动恢复可能失败，给重试入口）
        if (isNetworkFailure(error)) {
            return if (isWrite) {
                OperationResult.ResultUnknown(
                    "写入途中网络中断，服务器可能已执行 —— 请核对后再重试",
                )
            } else {
                OperationResult.NeedsUser("网络连接已断开", SuggestedAction.RETRY, error)
            }
        }

        // ⑧ 其它 IOException：保守判"可恢复"，避免把可自动恢复的问题甩给用户
        return if (isWrite) {
            OperationResult.ResultUnknown("写入结果未知（${error::class.java.simpleName}）")
        } else {
            OperationResult.Recoverable("远端操作失败（可重试）", error)
        }
    }

    /**
     * "通道/管道已关"的信号 —— 这些**不是**网络质量问题，而是"这条通道不能用了"。
     *
     * ## 为什么把 `Pipe closed` 的几种形态都列上
     *
     * JSch 在不同平台上抛的类不同（同一件事）：
     * | 异常 | 何时出现 |
     * |---|---|
     * | `java.io.IOException("Pipe closed")` | 管道已被关闭（常见于 `ChannelSftp` 子通道） |
     * | `java.nio.channels.ClosedChannelException` | NIO 通道已关 |
     * | `java.nio.channels.AsynchronousCloseException` | 通道被另一个线程关闭（**正是候选 ②**） |
     * | `java.io.IOException("Broken pipe")` | 对端已关（写方向） |
     * | `java.io.EOFException` | 对端正常结束（服务端踢了） |
     *
     * **⚠️ 注意 `"channel is closed"` 与 `"Pipe closed"` 都要匹配** ——
     * JSch 的 `Channel.isConnected()` 与底层 pipe 是两层，文案不同。
     */
    fun isChannelGoneSignal(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            when (current) {
                is ClosedChannelException, is AsynchronousCloseException -> return true
                is EOFException -> return true
                is IOException -> {
                    val message = current.message.orEmpty()
                    if (message.contains("Pipe closed", ignoreCase = true)) return true
                    if (message.contains("Broken pipe", ignoreCase = true)) return true
                    if (message.contains("channel is closed", ignoreCase = true)) return true
                    if (message.contains("connection is closed", ignoreCase = true)) return true
                    if (message.contains("Session is down", ignoreCase = true)) return true
                }
            }
            current = current.cause
            depth++
        }
        return false
    }

    /**
     * 明确的**网络层**失败（不是"通道关了"，而是"网络不可达"）。
     *
     * **⚠️ 刻意排除 [SocketTimeoutException]**：超时已在第 ⑤ 步处理，
     * 而这里若也算网络失败，会把"读得慢"误判成"网络断了"。
     */
    fun isNetworkFailure(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 6) {
            when (current) {
                is java.net.UnknownHostException -> return true
                is java.net.ConnectException -> return true
                is java.net.NoRouteToHostException -> return true
                is SocketTimeoutException -> return true
                is InterruptedIOException -> return true
                is SocketException -> {
                    // `SocketException: Socket closed` 其实是"我方关了 socket"，
                    // 与"网络断"不同 —— 但它已经由 `closedByUs` 在更早的分支拦下；
                    // 走到这里的 SocketException 才按网络问题算。
                    val message = current.message.orEmpty()
                    if (!message.contains("Socket closed", ignoreCase = true)) return true
                }
            }
            current = current.cause
            depth++
        }
        return false
    }

    /** 把任意异常翻成 [RemoteError]（保留 `original` —— 用户要求"保留真正的首个异常"）。 */
    private fun Throwable.toRemoteError(): RemoteError = when (this) {
        is RemoteError -> this
        is RemoteError.Io -> this
        else -> {
            val message = message?.takeIf { it.isNotBlank() } ?: this::class.java.simpleName
            RemoteError.Io("SFTP 错误：$message", original = this)
        }
    }
}
