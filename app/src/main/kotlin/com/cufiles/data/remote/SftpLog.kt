package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import java.util.concurrent.atomic.AtomicLong

/**
 * **SFTP 链路的结构化日志**（0.1.24 t18）。
 *
 * ## 为什么单独一个设施（`RemoteStageLog` 不够）
 *
 * 已核实的现状（这是我先说"日志几乎为零"的那条）：
 * ```bash
 * $ grep -n "PrivilegeLog.(debug|warn)(TAG" SftpRemoteClient.kt
 *   :351  ← 整个 SFTP 客户端只有 1 个日志点，且与连接/所有权无关
 * $ grep -rn "requestId|sessionGeneration|paneId" data/remote/ --include=*.kt
 *   （空）
 * ```
 *
 * **⇒ 而这就是 `Pipe closed` 藏到 0.1.24 都没人定位的**直接原因**：**
 * ```
 * 没有 requestId        ⇒ 不知道是哪个操作
 * 没有 sessionGeneration ⇒ 不知道是旧连接还是新连接
 * 没有 paneId           ⇒ 不知道是左栏还是右栏
 * 没有阶段              ⇒ 不知道卡在 list / remoteRead / openChannel
 * ⇒ 无法回答「是哪端关的」 ⇒ 只能猜 ⇒ 猜成「网络问题」 ⇒ 修不好
 * ```
 *
 * ## 用户要求的字段与阶段（逐条对应）
 *
 * | 要求 | 落点 |
 * |---|---|
 * | `requestId` | [newRequestId]（单调递增；**只做关联，不用来判身份**） |
 * | `paneId` | 由调用方传入（`LEFT` / `RIGHT` / `-` 表示非栏位来源） |
 * | `configId` 的**非敏感**标识 | [shortConfigId]（取前 8 位，**绝不打全量 UUID**） |
 * | `sessionGeneration` | [SftpSessionGeneration]（每次**新建登录会话** +1） |
 * | 操作 / 阶段 / 耗时 | [Stage] 枚举 + 起止时刻 |
 * | 异常因果链 | [fail] 收 `Throwable?`，**打类名 + message + cause 链** |
 *
 * ## 脱敏纪律（用户硬要求）
 *
 * **禁止**：账号、密码、私钥、`Authorization`、文件正文、带凭证 URI。
 * **本文件的每个方法都只接受"已经脱敏"的入参** ——
 * 具体说：调用方传路径时**必须**用 `redactedPath`，传配置时**必须**用 `shortConfigId`。
 * 本文件**不主动**去读 `RemoteConfig` 的任何敏感字段（`host` 也不打全量，
 * 因为它可能是内网域名 —— 用 [shortConfigId] 代替关联即可）。
 */
object SftpLog {

    const val TAG: String = "SftpLease"

    /** 阶段（用户要求的八段，**名字与语义一一对应**）。 */
    enum class Stage(val label: String) {
        /** 建立 TCP + SSH 握手（`session.connect`）。 */
        CONNECT("connect"),

        /** 认证（密码 / 密钥 / 交互）。 */
        AUTH("auth"),

        /** 打开 sftp 子通道（`openChannel("sftp")`）。 */
        OPEN_CHANNEL("openChannel"),

        /** 列目录。 */
        LIST("list"),

        /** 从远端读字节。 */
        REMOTE_READ("remoteRead"),

        /** 写本地文件（`.part` 临时目标）。 */
        LOCAL_WRITE("localWrite"),

        /** 提交（把 `.part` 改名成最终目标）。 */
        COMMIT("commit"),

        /** 用户 / 下游取消。 */
        CANCEL("cancel"),
    }

    private val requestSeq = AtomicLong(0)

    /** 新的请求号（单调递增，**只用于日志关联**）。 */
    fun newRequestId(): Long = requestSeq.incrementAndGet()

    /**
     * `configId` 的**非敏感**短标识（前 8 位）。
     *
     * 为什么需要它：日志里要能"把同一条配置的多次操作串起来"，
     * 但**全量 UUID 是稳定标识符** —— 出现在日志里等于把一个可跨日志关联的
     * 设备指纹写进调试输出。前 8 位足够区分（同一台设备上配置数量级是个位到几十）。
     */
    fun shortConfigId(configId: String): String =
        if (configId.length <= 8) configId else configId.take(8)

    /**
     * 路径的**脱敏**形态：只保留**最后一段**与层数。
     *
     * 用户要求"不记录带凭证 URI"，而完整远端路径也可能含用户名（`/home/alice/…`）。
     * ⇒ 日志里只给 `…/最后一段`（诊断"是哪一跳"够用，不足以还原完整目录结构）。
     */
    fun redactedPath(path: String): String {
        val normalized = RemoteConfig.normalizeRemote(path)
        if (normalized == "/") return "/"
        val name = RemoteConfig.nameOfRemote(normalized)
        val depth = normalized.count { it == '/' }
        return "…/$name（depth=$depth）"
    }

    /**
     * 一条**阶段开始**日志。返回起止用的句柄。
     *
     * @param paneId `LEFT` / `RIGHT` / `-`
     * @param generation 会话代次（见 [SftpSessionGeneration]）
     */
    fun begin(
        requestId: Long,
        paneId: String,
        configId: String,
        generation: Long,
        stage: Stage,
        detail: String,
    ): Long {
        val startedAt = System.nanoTime()
        PrivilegeLog.debug(
            TAG,
            "▸ req=$requestId pane=$paneId cfg=${shortConfigId(configId)} gen=$generation " +
                "stage=${stage.label} $detail",
        )
        return startedAt
    }

    /** 阶段成功（带耗时）。 */
    fun ok(
        requestId: Long,
        paneId: String,
        configId: String,
        generation: Long,
        stage: Stage,
        detail: String,
        startedAt: Long,
    ) {
        PrivilegeLog.debug(
            TAG,
            "✔ req=$requestId pane=$paneId cfg=${shortConfigId(configId)} gen=$generation " +
                "stage=${stage.label} 耗时=${elapsedMs(startedAt)}ms $detail",
        )
    }

    /**
     * 阶段失败：**打出异常的因果链**（用户要求"保留真正的首个异常"）。
     *
     * ## 为什么要把 `cause` 链逐层打出来
     *
     * `Pipe closed` 这类错误的价值全在**它的上一层**：
     * ```
     * IOException: Pipe closed
     *   ← caused by SocketException: Connection reset      （服务端踢的）
     *   ← caused by SocketException: Broken pipe           （我们自己关的）
     * ```
     * **⇒ 只看最外层那句，永远分不清"谁关的"。**
     *
     * @param classified 分类结果（`Cancelled` / `Recoverable` / `NeedsUser` / …）
     */
    fun fail(
        requestId: Long,
        paneId: String,
        configId: String,
        generation: Long,
        stage: Stage,
        reason: String,
        startedAt: Long,
        error: Throwable? = null,
        classified: String = "-",
    ) {
        PrivilegeLog.warn(
            TAG,
            "✘ req=$requestId pane=$paneId cfg=${shortConfigId(configId)} gen=$generation " +
                "stage=${stage.label} 耗时=${elapsedMs(startedAt)}ms 分类=$classified " +
                "原因=$reason 因果链=${causeChain(error)}",
        )
    }

    /** 取消：**与失败分开记**（用户要求"正常收尾，不弹连接故障"）。 */
    fun cancelled(
        requestId: Long,
        paneId: String,
        configId: String,
        generation: Long,
        stage: Stage,
        startedAt: Long,
        reason: String = "用户/下游取消",
    ) {
        PrivilegeLog.debug(
            TAG,
            "⊘ req=$requestId pane=$paneId cfg=${shortConfigId(configId)} gen=$generation " +
                "stage=${stage.label} 耗时=${elapsedMs(startedAt)}ms 已取消（$reason）",
        )
    }

    /**
     * 异常 → **因果链字符串**（`类名: message ← 类名: message ← …`）。
     *
     * 只取 `类名` 与 `message`，**不打堆栈**（logcat 里堆栈会盖住相邻日志，
     * 这是 `PrivilegeLog` 既有口径）。层数上限 4，防自引用环。
     */
    fun causeChain(error: Throwable?, maxDepth: Int = 4): String {
        if (error == null) return "-"
        val parts = ArrayList<String>(maxDepth)
        var current: Throwable? = error
        var depth = 0
        val seen = HashSet<Throwable>()
        while (current != null && depth < maxDepth && seen.add(current)) {
            val message = current.message?.takeIf { it.isNotBlank() } ?: "-"
            // 脱敏：异常 message 里可能带 URI / 路径，交给调用方保证；
            // 这里只做长度截断（防超长 message 撑爆单条日志）。
            val clipped = if (message.length > 160) message.take(160) + "…" else message
            parts += "${current::class.java.simpleName}: $clipped"
            current = current.cause
            depth++
        }
        return parts.joinToString(" ← ")
    }

    private fun elapsedMs(startedAt: Long): Long = (System.nanoTime() - startedAt) / 1_000_000L
}

/**
 * **会话代次**（用户要求区分"用户是否还需要"与"底层是哪一代物理连接"）。
 *
 * ## 它解决的两个具体事故
 *
 * | 事故 | 后果 |
 * |---|---|
 * | 旧连接的失败回调关掉了**新**连接 | 用户刚恢复，又被打断 |
 * | 用户已点"断开"，自动恢复**又把它登录回来** | 用户的意图被覆盖 |
 *
 * **⇒ 判据是"代次 + 意图"两件事，缺一不可：**
 * - 代次（[current]）：旧代的回调**必须**被丢弃（`generation != current` ⇒ 不处理）；
 * - 意图（[userWantsIt]）：用户说不要了 ⇒ **就算代次匹配也不复活**。
 *
 * 两者分开存，是因为它们**会独立变化**：
 * "用户断开"会让 [userWantsIt] 变 false 但代次不变；
 * "重连成功"会让代次 +1 但用户意图仍是"要"。
 */
internal object SftpSessionGeneration {

    private val seq = AtomicLong(0)

    /** 当前代次（每次**新建登录会话** +1）。 */
    @Volatile
    var current: Long = 0L
        private set

    /**
     * 用户是否还想要这条连接。
     *
     * `false` = 用户显式断开 ⇒ **自动恢复不得把它登录回来**（用户第 6 条约束）。
     */
    @Volatile
    var userWantsIt: Boolean = true

    /** 新一代次（新建会话时调用）。 */
    fun next(): Long {
        current = seq.incrementAndGet()
        return current
    }

    /** 这个回调是否属于当前代次（旧代 → `false` ⇒ **必须丢弃**）。 */
    fun isCurrent(generation: Long): Boolean = generation == current

    /**
     * 用户显式断开 / 重新连接时设置意图。
     *
     * ⚠️ 名字是 `markUserWantsIt` 而不是 `setUserWantsIt` —— 因为 `var userWantsIt`
     * 自动生成的 setter 在 JVM 上就叫 `setUserWantsIt(Z)V`，同名会
     * **平台声明冲突**（实测报 `Platform declaration clash`）。
     */
    fun markUserWantsIt(wants: Boolean) {
        userWantsIt = wants
    }

    /** 测试收尾。 */
    fun resetForTest() {
        seq.set(0)
        current = 0
        userWantsIt = true
    }
}
