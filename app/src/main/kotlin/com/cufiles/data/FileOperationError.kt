package com.cufiles.data

/**
 * 文件操作统一错误。仓库层遇到任何失败都返回这些类型，UI 层映射到 Snackbar，
 * **绝不抛异常**。
 */
sealed class FileOperationError(message: String) : Exception(message) {

    /** 稳定的错误文案（[Exception.message] 是可空的，这里固定为非空）。 */
    val errorMessage: String = message


    /** 没有读取权限（运行时权限未授予、Scoped Storage 限制等）。 */
    data object PermissionDenied : FileOperationError("没有访问该目录的权限")

    /**
     * **原生通道的系统限制**：路径存在、也确实属于「可读范围」，但 FUSE 不允许
     * **普通应用 uid** 读它。
     *
     * 目前唯一的来源是 `Android/data` / `Android/obb` 下**其他应用**的目录：
     * Android 11+ 起，即使持有 `MANAGE_EXTERNAL_STORAGE`，FUSE 也会把
     * `readdir` 挡成 EACCES（实测 API 36 确认）。它与 [PermissionDenied] 的区别很重要：
     *
     * - [PermissionDenied] 有解：去系统设置把「所有文件访问权限」打开即可；
     * - [SystemRestricted] 在**原生通道**下无解：给多少权限都打不开。
     *
     * 混为一谈的后果是用户会反复去授权页，而那个开关无论如何都修不好它
     * —— 这是「空目录 vs 读不到」之后同一类诚实性问题的第二处。
     *
     * ## 它**只**对原生通道成立（0.6.0 更正）
     * 早先这里的文案写的是「授予权限也无法打开」，暗示「任何文件管理器都读不到」。
     * 那是**错的**：FUSE 挡的是**普通应用 uid**，不是所有访问方式。
     * Shizuku / Root 通道以 shell（uid 2000）或 root（uid 0）身份执行 `readdir`，
     * 实测**能正常列出** `Android/data`：
     *
     * ```
     * # 应用 uid（原生通道）
     * stat("/storage/emulated/0/Android/data") → mode=0o42771
     * File.listFiles()                          → null        ← FUSE 挡住
     *
     * # shell uid 2000（= Shizuku 拿到的身份）
     * toybox find /storage/emulated/0/Android/data -maxdepth 1
     *   → com.google.android.gms / com.android.chrome / .nomedia   ← 正常列出
     * ```
     *
     * 因此本错误只在**原生通道**下返回；界面文案必须给出「换 Shizuku 通道」这条路，
     * 而不是断言「无解」。
     */
    data object SystemRestricted :
        FileOperationError("系统限制：原生通道无法读取其他应用的数据目录")

    /** 目录或文件不存在（拔出 SD 卡、被删除等）。 */
    data object NotFound : FileOperationError("路径不存在")

    /** 路径存在但不是目录。 */
    data object NotDirectory : FileOperationError("路径不是目录")

    /** 目标已存在（新建文件 / 文件夹时）。 */
    data object AlreadyExists : FileOperationError("目标已存在")

    /** 名称非法（空、含 `/` 或 NUL 等）。 */
    data object InvalidName : FileOperationError("名称无效")

    /** 底层 I/O 异常（含未知错误），附带原因。 */
    data class IoFailure(override val cause: Throwable?) : FileOperationError("读取目录失败")

    /**
     * **通道正在自愈**（Shizuku 握手/attach 未完成）。这不是权限问题，等一下就好。
     *
     * ## 为什么必须单独一类（用户反馈 ⑨「重开后显示读取目录失败，未授权」）
     *
     * 旧实现把「binder 已到、但 `attachApplication` 还没完成」这个**假**未授权
     * 一路翻译成 `IoFailure("Shizuku：Shizuku 尚未授权本应用…")`，界面显示：
     *
     * ```
     * 读取目录失败：Shizuku 尚未授权本应用：请在「授权方式」页点 Shizuku 的「授权」并允许
     * ```
     *
     * 用户拿着这句话只会做一件事：去点一个**已经有效**的授权。这就是他第三次
     * 报同一个问题的原因 —— 不是权限失效，是我们把时序说成了权限。
     *
     * 现在这类失败在仓库层已经重试过（见 [ShellFileRepository]）；重试仍未就绪时
     * 以本错误呈现，文案只说「正在连接」，**不含「未授权」「去授权」任何字样**，
     * 而且界面不会给它「去授权」按钮（那个按钮只挂 [PermissionDenied]）。
     *
     * 它是**自愈**的：binder 回调、`BrowserScreen` 的兜底复问、以及用户下拉刷新
     * 三条路径都会重新发起读取。
     */
    data object ChannelConnecting :
        FileOperationError("Shizuku 正在连接中，请稍候片刻（无需重新授权）")

    /**
     * 这条通道**不支持**这次操作（不是失败，是"没有这个语义"）。
     *
     * 目前唯一的来源是 [FileRepository.statTree]（文件夹递归总大小）：网络存储没有
     * "递归列出整棵树"的意义（永远没有上界，一条 FTP 目录可能就是整个服务器）。
     *
     * ## 为什么它必须是单独一类，而不是复用 [IoFailure]
     *
     * 界面层对这两者的处置必须不同：`IoFailure` 会让用户看到「读取目录失败」这类**错误**，
     * 而"这条通道不算体积"是**正常行为** —— 用户第 ⑦ 条要的正是「读取失败或不读时
     * **什么都不显示**」（副标题只剩日期）。混成 `IoFailure` 就会在副标题旁边塞一句错误。
     */
    data object Unsupported : FileOperationError("该通道不支持此操作")

    /** 面向用户的短文案；[IoFailure] 会附上底层异常消息。 */
    fun userMessage(): String = when (this) {
        is IoFailure -> cause?.message?.takeIf { it.isNotBlank() }?.let { "$errorMessage：$it" } ?: errorMessage
        else -> errorMessage
    }

    companion object {
        /**
         * 「这个路径列不出来」该报哪种错误。
         *
         * 纯函数，因此可以被 JVM 单测钉死 —— 这条判据直接决定 UI 给不给「去授权」按钮，
         * 判错了就是让用户去点一个已知无效的开关。
         *
         * - `Android/data`、`Android/obb` 子树 → [SystemRestricted]（原生通道下无解，
         *   但**有别的路**：换 Shizuku / Root 通道）；
         * - 其它 → [PermissionDenied]（有解，引导去授权）。
         *
         * 例外：两个受限目录**本身**可读可列，它们读不出来是普通的权限问题。
         *
         * @param path 列不出来的路径。
         * @param viaShell 该次列目录是否走的特权通道（Shizuku / Root / Dhizuku）。
         *   **只有原生通道**才把受限路径判成 [SystemRestricted] —— 特权通道下
         *   `Android/data` 是真的能读的（实测 shell uid 2000 可列出），
         *   在那里报「系统限制 · 无解」会误导用户放弃一条本来可行的手段。
         *   缺省 `false`，与 0.5.0 的调用口径一致。
         */
        fun forUnreadableListing(path: String, viaShell: Boolean = false): FileOperationError = when {
            viaShell -> PermissionDenied
            StoragePaths.isRestrictedAndroidPath(path) -> SystemRestricted
            else -> PermissionDenied
        }
    }
}

/**
 * 仓库操作的结果：成功携带 [value]，失败携带 [error]。
 *
 * 用结果类型替代异常，便于单测与 Compose 状态管理。
 */
sealed interface FileResult<out T> {
    data class Ok<T>(val value: T) : FileResult<T>
    data class Failed(val error: FileOperationError) : FileResult<Nothing>

    /** 成功时的值，失败为 `null`。 */
    val valueOrNull: T?
        get() = (this as? Ok)?.value

    /** 失败时的错误，成功为 `null`。 */
    val errorOrNull: FileOperationError?
        get() = (this as? Failed)?.error

    /** 是否成功。 */
    val isOk: Boolean get() = this is Ok

    /** 是否失败。 */
    val isFailure: Boolean get() = this is Failed

    companion object {
        fun <T> ok(value: T): FileResult<T> = Ok(value)
        fun fail(error: FileOperationError): FileResult<Nothing> = Failed(error)
    }
}

/** 就地对 [FileResult] 做映射，保持失败语义不变。 */
inline fun <T, R> FileResult<T>.map(transform: (T) -> R): FileResult<R> = when (this) {
    is FileResult.Ok -> FileResult.Ok(transform(value))
    is FileResult.Failed -> this
}
