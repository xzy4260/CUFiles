package com.cufiles.ui.open

import com.cufiles.core.editor.EditorDocumentRef

/**
 * 「使用其他应用打开」的结果。
 *
 * ## 用户要求：**每种失败都要给真实原因**
 *
 * > *「没有可用处理程序、授权失败、空间不足各给**真实原因**，
 * > 不能统称『当前版本未实现』」*
 *
 * **⇒ 五态各自对应一个用户能理解、且能据此行动的原因。**
 * 把它们合并成一个"打开失败"会让用户既不知道发生了什么，也不知道该做什么。
 */
sealed interface OpenAttempt {

    /** chooser 已启动。**⚠️ 这只证明"系统接受了请求"，不证明接收方能读。** */
    data object Launched : OpenAttempt

    /**
     * **没有应用能处理这个类型**。
     *
     * ## ⚠️ 怎么判定"没有"，比判定本身更容易错
     *
     * 用户原话：*「**也不要因 Android 包可见性造成的空查询，就错误宣告"没有应用"**」*
     *
     * Android 11+ 的包可见性会让 `queryIntentActivities` 返回**空**，
     * 即使设备上有能打开它的应用 —— 因为我们的 manifest 没有声明
     * `<queries>` 去"看得见"它。
     *
     * **⇒ 所以本态只应在"`ActivityNotFoundException` 真的抛了"时才返回**，
     * 而不是在"查询结果为空"时返回。
     *
     * 查询为空只用于**提前给提示**（"可能没有应用能打开它"），**不能据此阻止启动 chooser**。
     */
    data object NoReceiver : OpenAttempt

    /** 授权失败（`SecurityException`）—— 通常是 URI 不在 provider 的 paths 白名单里。 */
    data class GrantFailed(val reason: String) : OpenAttempt

    /** 暂存失败（下载/写入出错）。 */
    data class StagingFailed(val reason: String) : OpenAttempt

    /**
     * **空间不足**（用户明确要求单独一态）。
     *
     * 与 [StagingFailed] 分开，因为**用户能采取的行动不同**：
     * - 空间不足 ⇒ 去清理磁盘 / 换一个更大的文件位置；
     * - 其它暂存失败 ⇒ 网络或远端问题，重试可能有用。
     */
    data class StagingTooLarge(val limit: Long, val actual: Long) : OpenAttempt
}

/**
 * 把准备好的文件交给用户刚在底部面板选中的组件。
 *
 * ## 为什么它必须是接口，而不是一个顶层函数
 *
 * 用户给的示范是一个直接调 `activity.startActivity` 的函数。那在真实代码里
 * **无法单测** —— 而任务书要求「**必须验证无接收方和有接收方两条路径**」。
 *
 * **⇒ 抽成接口后**：
 * - 生产实现走真实 `Intent`；
 * - **单测用一个记录型假实现**，可以精确断言"有没有真的尝试启动"、
 *   "传的是 `content://` 还是 `file://`"、"有没有带 grant flag"。
 *
 * **⇒ 这样"两条路径"真的能被验证，而不是只能靠手点。**
 */
interface ExternalOpener {

    /**
     * 打开 [ref] 对应的文件。
     *
     * **不抛异常**：所有失败走 [OpenAttempt]。
     *
     * @param mimeType 尽量准确；未知用 `application/octet-stream`。
     */
    suspend fun open(ref: EditorDocumentRef, mimeType: String): OpenAttempt

    suspend fun openAll(refs: List<EditorDocumentRef>, mimeType: String): OpenAttempt =
        refs.singleOrNull()?.let { open(it, mimeType) } ?: OpenAttempt.StagingFailed("目标不支持多文件分享")

    /**
     * **`queryIntentActivities` 是否为空**（仅用于提前提示，**不用于判定"没有应用"**）。
     *
     * ⚠️ 返回 `true` **不代表**真的没有应用 —— 包可见性会让查询返回空。
     * **⇒ 调用方拿到 `true` 时应提示"可能没有应用"，但仍允许用户尝试。**
     */
    suspend fun mayHaveNoReceiver(mimeType: String): Boolean
}

/**
 * **暂存缓存**：远端文件要先落到本地，才能给第三方应用一个 `content://`。
 *
 * ## 用户原话（逐条）
 *
 * > *「可将内容流式下载到**私有、限额、单文件授权**的暂存目录，再给 URI」*
 *
 * > *「暂存要有**进度、取消、错误、空间检查和清理策略**。
 * > **不能启动 chooser 后马上删缓存**，接收应用可能稍后才开始读」*
 *
 * ## 三条设计约束
 *
 * ### ① 私有
 * 落在 `Context.getCacheDir()/open_staging/` —— 外部应用**无法直接浏览**，
 * 只能通过 `FileProvider` 给出的那一个 URI 读。
 *
 * ### ② 限额
 * 超过 [Limits.maxFileBytes] ⇒ 返回 [StagingResult.TooLarge]（**不截断**）。
 * 截断的文件交给第三方，用户会看到"文件损坏"——那是**假成功**的另一种形态。
 *
 * ### ③ **不能启动后马上删**
 * 这是最容易写错的一条。`startActivity(chooser)` 返回时，
 * 接收方**可能还没开始读**（很多应用是先拿到 URI，再异步读）。
 *
 * **⇒ 清理必须由"年龄 + 总配额"驱动**（[cleanupSweep]），
 * **绝不能在 `open()` 返回后立刻删。**
 */
interface RemoteStagingCache {

    /** 阈值。 */
    data class Limits(
        /** 单个暂存文件的上限。超过 ⇒ 拒绝，**不截断**。 */
        val maxFileBytes: Long = 64L * 1024 * 1024,
        /** 暂存区总配额。超过 ⇒ 先按年龄清理，仍超 ⇒ 拒绝。 */
        val maxTotalBytes: Long = 256L * 1024 * 1024,
        /**
         * 一个暂存文件最短保留多久。
         *
         * **⚠️ 这个值的意义是"给接收方留出读取时间"**，不是"缓存有效期"。
         * 取 10 分钟：足够覆盖"用户点了打开 → chooser → 应用慢慢加载"的完整链路，
         * 又不会让废弃文件永久占空间。
         */
        val minRetentionMillis: Long = 10L * 60 * 1000,
    )

    /**
     * 把一个位置的内容暂存到本地，返回可授权的**文件路径**。
     *
     * @param onProgress 进度。**⚠️ 没有默认值** —— 一个空的进度回调会让
     *   "下载慢"和"卡死"看起来一样（本轮 `DefaultCallbackGuardTest` 拦的就是这个）。
     */
    suspend fun stage(
        ref: EditorDocumentRef,
        mimeType: String,
        onProgress: (StagedProgress) -> Unit,
    ): StagingResult

    /**
     * 按"年龄 + 总配额"清理。
     *
     * **⚠️ 清理的判据是"这个文件多久没被访问过"，不是"open 返回了多久"。**
     * 后者会让正在被读取的文件被删掉。
     *
     * @return 删掉的字节数。
     */
    suspend fun cleanupSweep(now: Long = System.currentTimeMillis()): Long
}

/** 暂存进度。 */
data class StagedProgress(
    val bytesDone: Long,
    val bytesTotal: Long,
) {
    val fraction: Float
        get() = if (bytesTotal <= 0) 0f else (bytesDone.toFloat() / bytesTotal).coerceIn(0f, 1f)
}

/** 暂存结果。 */
sealed interface StagingResult {

    /**
     * 成功。
     *
     * @property file 本地暂存文件（**调用方只应把它交给 `FileProvider.getUriForFile`**）。
     */
    data class Staged(
        val file: java.io.File,
        val sizeBytes: Long,
    ) : StagingResult

    /** 超过单文件上限（**不截断**）。 */
    data class TooLarge(val limit: Long, val actual: Long) : StagingResult

    /** 空间不足（清理后仍不够）。 */
    data class NoSpace(val required: Long, val available: Long) : StagingResult

    /** 读源失败 / 写缓存失败。 */
    data class Failed(val reason: String) : StagingResult

    /** 用户取消。 */
    data object Cancelled : StagingResult
}
