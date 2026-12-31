package com.cufiles.data.remote

/**
 * 一次远端操作的**结局分类**（0.1.24 t18）。
 *
 * ## 为什么不能只用 `Result<T>` / `RemoteError`
 *
 * 用户原话：
 * > 「**不要看到字符串就统一重连。**」
 * > 「用户取消、切目录、主动断开、外部应用停止读取，导致下游管道正常关闭，
 * > **不能当成远端故障**。」
 *
 * 而现有类型做不到这件事 —— 已核实的三个事实：
 *
 * | 事实 | 证据 |
 * |---|---|
 * | `mapSftpError` 只接 `SftpException` | `SftpRemoteClient.kt:575` |
 * | **`IOException: Pipe closed` 根本不是 `SftpException`** | 它是 `java.io.IOException` |
 * | 于是它落到六协议共用的 `runCatchingRemote` 的 `catch (e: IOException)` | `FtpRemoteClient.kt:620-622` |
 * | 被翻成 `RemoteError.Io("网络错误：Pipe closed")` | 同上 |
 *
 * **⇒ 所以现在 `Pipe closed` 在类型上与"真网络断了"**完全不可区分**，
 * 而 UI 会把它说成「网络错误」—— 把人引向"查网络"，而真因可能是
 * "我们自己关掉了通道"（`abandon` / 取消 / 切目录）。
 *
 * ## 四类 + 一个特例
 *
 * | 类 | 用户动作 | 自动化行为 |
 * |---|---|---|
 * | [Success] | — | — |
 * | [Cancelled] | **正常收尾** | **不重试、不弹错误、不复活会话** |
 * | [Recoverable] | 无需动作 | **自动重试（最多 2 次）**，短退避，受代次/取消约束 |
 * | [NeedsUser] | 改配置 / 查主机密钥 / 回目录 | **不盲目重试** |
 * | [ResultUnknown] | 需核对 | **写类专用**：服务器可能已执行，**不得无条件重放** |
 * | [LocalFailure] | 清缓存 / 换目录 | **本地原因**，不让 SFTP 重连背锅 |
 *
 * ## `Cancelled` 与 `NeedsUser` 的边界（最容易混的一对）
 *
 * - **`Cancelled`**：**是我方/下游主动结束**的（用户点取消、切目录、断开、下游 `close()`）。
 *   ⇒ 用户**不期望**看到任何提示（他刚才是自己取消的）。
 * - **`NeedsUser`**：**服务器拒绝了**，且用户能动手改（密码错 / 主机密钥变 / 无权限 / 路径不存在）。
 *   ⇒ 必须给入口。
 *
 * **判据**：`Cancelled` 的 `reason` 永远是"我方动作"的描述；`NeedsUser` 的永远是"服务器/环境"的描述。
 */
internal sealed interface OperationResult<out T> {

    /** 完成。 */
    data class Success<T>(val value: T) : OperationResult<T>

    /**
     * **正常收尾**：用户取消 / 切目录 / 主动断开 / 下游关闭读取端。
     *
     * **不得**：重试、弹「连接故障」、复活会话。
     */
    data class Cancelled(val reason: String) : OperationResult<Nothing>

    /**
     * **可自动恢复**：旧通道失效、读之前断线、短暂网络中断。
     *
     * 只对**安全读操作**（列目录 / `stat` / 尚未发布结果的读取）自动重试，
     * 最多额外 2 次，短退避，受总预算 / 取消 / 请求代次三重约束。
     */
    data class Recoverable(
        val reason: String,
        val cause: Throwable? = null,
    ) : OperationResult<Nothing>

    /**
     * **需要用户处理**（不盲目重试）：密码错 / 主机密钥变化 / 权限不足 / 路径不存在。
     *
     * @property action 建议的入口（UI 据此给按钮 / 提示）。
     */
    data class NeedsUser(
        val reason: String,
        val action: SuggestedAction,
        val cause: Throwable? = null,
    ) : OperationResult<Nothing>

    /**
     * **写类操作结果未知**（上传 / 覆盖 / 移动 / 重命名 / 删除途中断线）。
     *
     * **不得无条件重放** —— 服务器可能已经执行。调用方应先核对源 / 目标 / 临时对象，
     * 不能确认就报"结果待核对"，并**保留源文件与编辑草稿**。
     *
     * ## ⚠️ 只有**写类**能产生它（读类永不产生）
     *
     * 队长裁决的硬边界，理由是不对称：
     *
     * | 类 | 失败后重放 | 后果 |
     * |---|---|---|
     * | **读**（列目录 / stat / 读内容） | **安全** | 从头重读即可，最坏是多花一次流量 |
     * | **写**（上传 / 覆盖 / 移动 / 重命名 / 删除） | **不安全** | 服务器**可能已经执行** ⇒ 重放会变成"执行两次" |
     *
     * ⇒ **读类操作不得返回 [ResultUnknown]**（否则调用方会以为"需要核对"，
     * 而其实重读就行 —— 那是把一个可自动恢复的情形说成了需要人工介入）。
     *
     * 该边界由 `SftpLeaseTest.readOperationsNeverProduceResultUnknown` 钉住。
     */
    data class ResultUnknown(val reason: String) : OperationResult<Nothing>

    /**
     * **本地原因**（缓存满 / 大小超限 / 本地写失败）。
     *
     * 提示本地原因，**不要让 SFTP 重连背锅**。
     */
    data class LocalFailure(val reason: String, val cause: Throwable? = null) : OperationResult<Nothing>
}

/** 建议的下一步入口（UI 用；不包含任何凭证信息）。 */
internal enum class SuggestedAction(val label: String) {
    /** 密码 / 密钥不对 ⇒ 去编辑这条网络存储的凭证。 */
    EDIT_CREDENTIALS("检查账号与密码"),

    /** 主机密钥变了 ⇒ 去核对指纹（**绝不**自动信任新的）。 */
    CHECK_HOST_KEY("核对服务器主机密钥指纹"),

    /** 无权限 ⇒ 换目录 / 找管理员要权限。 */
    CHECK_PERMISSIONS("检查该路径的访问权限"),

    /** 路径不存在 ⇒ 返回上一级。 */
    GO_BACK("返回上一级目录"),

    /** 服务端断开且自动恢复失败 ⇒ 重试。 */
    RETRY("重试"),

    /** 结果待核对（写类）。 */
    VERIFY_RESULT("核对源与目标后重试"),
}
