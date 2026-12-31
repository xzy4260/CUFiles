package com.cufiles.data.remote

import java.io.FilterInputStream
import java.io.InputStream

/**
 * 远程文件只读流的**基类**（0.1.24 t12）。
 *
 * ## 为什么需要一个子类，而不是直接用 `InputStream`
 *
 * 三个理由，每个都对应一条真实约束：
 *
 * | # | 约束 | 为什么 `InputStream` 裸用做不到 |
 * |---|---|---|
 * | 1 | **`size` 要能区分"未知"与"0"** | `InputStream` 没有长度；而 `-1`/`0` 会被上层当成**真实长度**写进 `writeFile`，于是复制出**截断或补零的文件却不报错** |
 * | 2 | **`close()` 必须能"收尾"** | FTP 的 `retrieveFileStream` **必须 `completePendingCommand()`**，否则第一个文件能读、**下一次操作卡住**。那个收尾只能在 `close()` 里做 |
 * | 3 | **`close()` 必须幂等** | 取消路径上可能被调两次（用户取消 + 上游 `use {}`），第二次不能炸、也不能再发一次 `completePendingCommand`（那会把下一条命令的应答吃掉） |
 *
 * ## 为什么名字叫 `ReadStream` 而不是 `ReadHandle`
 *
 * `fileops-engineer` 的 `core/FileTransfer.kt:217` 已经把契约定成
 * `suspend fun openRead(path: String): Result<InputStream>`，且 `:630` 已经在消费它。
 * 这里做成 `InputStream` 的子类 ⇒ **既是 `InputStream`（与他兼容，零适配层），
 * 又能携带 `size` 与"收尾语义"**。
 *
 * ## 与共享连接的关系（**关键**）
 *
 * [close] 只释放**本次**句柄，**绝不**关掉底层连接 —— 因为同一条 `RemoteClient`
 * 可能正被另一栏使用。详见 `RemoteConnection` 的锁说明。
 */
abstract class RemoteReadStream(
    input: InputStream,
    /**
     * 文件的**真实**大小；`null` = 未知。
     *
     * ## 为什么未知是 `null` 而不是 `-1` 或 `0`
     *
     * 上层（`FileTransfer`）会把它传给 `writeFile(path, size, body)`。
     * 若用 `-1` 表示"未知"，任何一处忘了判 `-1` 就会把 `-1` 当长度 ——
     * 而 `0` 更糟：那是"空文件"，会写出一个**长度为零但报告成功**的文件。
     *
     * **`null` 无法被误当成数字** ⇒ 漏判会变成**编译错误**（Kotlin 的 `Long?`）
     * 而不是"静默写坏"。这是本轮反复用的那条判据：**让错误状态不可表示**。
     */
    val size: Long? = null,
) : FilterInputStream(input) {

    /** `close()` 是否已经执行过（幂等的前提）。 */
    @Volatile
    private var closed: Boolean = false

    /** 实际读出的字节数（`close()` 时用来核对与 [size] 是否一致）。 */
    @Volatile
    var bytesRead: Long = 0L
        private set

    final override fun read(): Int {
        val value = super.read()
        if (value >= 0) bytesRead++
        return value
    }

    final override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) bytesRead += n
        return n
    }

    final override fun skip(n: Long): Long {
        val skipped = super.skip(n)
        if (skipped > 0) bytesRead += skipped
        return skipped
    }

    /**
     * 幂等的 `close()`。
     *
     * 第二次调用**什么都不做**（不重复 `close` 底层流、不重复发收尾命令）。
     */
    @Synchronized
    final override fun close() {
        if (closed) return
        closed = true
        // 释放顺序由具体协议决定，数据关闭前后的回调各执行一次。
        var firstError: Throwable? = null
        try {
            onClosingBeforeStreamClose()
        } catch (t: Throwable) {
            firstError = t
        }
        try {
            super.close()
        } catch (t: Throwable) {
            if (firstError == null) firstError = t
        }
        try {
            onClosed()
        } catch (t: Throwable) {
            if (firstError == null) firstError = t
        }
        // 收尾失败**不抛**：`close()` 在取消路径上被调用，抛异常会盖掉
        // 真正的取消原因（那正是"取消变报错"的成因）。
        if (firstError != null) {
            com.cufiles.data.PrivilegeLog.warn(
                "RemoteRead",
                "关闭远程读流时有收尾失败（已忽略，不影响已读数据）",
                firstError,
            )
        }
    }

    /** 是否已经关闭（诊断 / 测试用）。 */
    fun isClosed(): Boolean = closed

    /**
     * 协议特有的关流前收尾。FTP 要等待数据连接关闭，在 [onClosed] 里收取应答。
     * 默认什么都不做。
     */
    protected open fun onClosingBeforeStreamClose() {}

    /** 收尾之后的动作（释放句柄引用等）。默认什么都不做。 */
    protected open fun onClosed() {}

    /**
     * 与 [size] 核对的**实际长度**；不一致时上层必须报错而不是静默成功。
     *
     * @return `null` 表示无法核对（[size] 未知）。
     */
    fun verifyLengthOrNull(): Long? = size?.takeIf { it >= 0 }

    /** 长度是否与声明一致（`size` 未知 ⇒ `true`，因为无从判错）。 */
    fun lengthMatches(): Boolean = verifyLengthOrNull()?.let { bytesRead == it } ?: true

    /** 长度不一致时的用户可读原因；一致或未知时为 `null`。 */
    fun lengthMismatchReason(): String? {
        val expected = verifyLengthOrNull() ?: return null
        if (bytesRead == expected) return null
        return "文件长度与服务器声明的不同（声明 $expected 字节，实读 $bytesRead 字节）" +
            "—— 可能是传输中断或服务器端文件被改动；已按实际读到的内容处理，未补零"
    }
}
