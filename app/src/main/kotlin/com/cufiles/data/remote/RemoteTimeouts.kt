package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog

/**
 * 网络存储链路上**每一段**的超时真值源（0.1.24 用户第 ① 条：*「网络存储一直转圈」*）。
 *
 * ## 为什么需要一个单独的对象（而不是各调用点各写一个 `withTimeout(30_000)`）
 *
 * 「一直转圈」的根因不是"没有超时"，而是**三段各自都可能挂住，而三段都没有上界**：
 *
 * | 段 | 挂住的真实原因 | 谁在等 |
 * |---|---|---|
 * | 建连（含认证） | 服务器不回 banner / TCP 半开 / TLS 或 SSH 握手停在中途 | `RemoteConnectionManager.connect()` |
 * | 首次列目录 | `LIST` / `MLSD` / PROPFIND / ListObjects 不返回 | `RemoteStoreHost.openStore()` |
 * | 进子目录 | 同上，但发生在用户已经"进去"之后 | `RemoteRouterRepository.list()` |
 *
 * 三处各写一个数字，**必然漂移**（有人调了一处、忘了另两处），而漂移的表现就是
 * 用户报的那句话："有时候转圈，有时候不转" —— 因为他撞上的是不同的段。
 * 所以数字全部收在**这一个文件**里，三处都从这里取。
 *
 * ## 超时值是怎么定的（每一档都要有理由，否则下一个人会问"为什么是 30 秒"）
 *
 * ### 1. 建连 = [RemoteConfig.connectTimeoutMs]（默认 10 秒，用户可改 1~120 秒）
 *
 * 这个值**已经存在**且**已经进了配置界面**（六协议高级里的「连接超时」，
 * 见 `ui/remote/RemoteCredentialForm.kt` 的 `连接超时` 行）。它不是我们新造的：
 * 六个协议客户端本来就把 `config.connectTimeoutMs` 交给各自的库
 * （FTP `ftp.connectTimeout` / SFTP `session.connect(ms)` / SMB `withTimeout` /
 * WebDAV·S3 `conn.connectTimeout`）。这里做的只是**在协程层再兜一层**，因为：
 *
 * - 库层的超时只管**它自己那一步**（TCP 已建立之后的读，有的库不设上限）；
 * - 有的路径**根本不走库的 socket**（例如 FTP 的 `sendNoOp()` 探活、SMB 的
 *   后台线程），它们挂住时库层超时压根不参与；
 * - 协程层的超时是**唯一能覆盖"整段建连 + 认证 + 切根目录"的上界**。
 *
 * 10 秒的依据：家用 NAS 局域网 RTT < 5ms，公网 NAS 一般 30~80ms，
 * TLS/SSH 握手 + 认证 + `pwd` 合计在 1 秒内；10 秒是"明显不正常"的界线，
 * 同时给跨公网 / 首包慢的服务器留足余量。**用户可改**这条很关键 ——
 * 跨公网 NAS 的用户把它调到 30 秒是**正确用法**，不是绕过超时。
 *
 * ### 2. 列目录 = 建连值 × [LIST_MULTIPLIER]（默认 10s × 3 = **30 秒**），
 *     并夹在 [LIST_MIN_MS]（15 秒）~ [LIST_MAX_MS]（120 秒）之间
 *
 * 为什么不能等于建连值：**列目录比建连重**。差别不在网络往返次数（通常 1~2 次），
 * 而在**服务器侧的准备成本**：
 * - FTP `LIST` 在几万项的目录上要遍历并格式化整张表，老服务器几百毫秒到几秒；
 * - SFTP 的 `ls` 是**逐个条目**发 `SSH_FXP_READDIR`，条目多时线性增长；
 * - WebDAV 的 PROPFIND 要服务端组装 XML（群晖在 5000 项目录上实测 3~8 秒）；
 * - S3 ListObjects 有 1000 条分页，前缀很宽时也不快。
 *
 * 拿建连值（10 秒）当列目录上限，会在**又大又慢但正常**的目录上误报超时 ——
 * 那比"转圈"更糟：用户会以为存储坏了，其实只是目录大。3 倍是"握手 1 份、
 * 服务器忙起来 3 份"的经验倍数，也正好是常见 NAS 的大目录耗时上界。
 *
 * 为什么有 15 秒下限：用户可以把「连接超时」调到 1 秒（合法），
 * 但 1 秒的列目录上限**在所有服务器上都会误报**。下限保护"用户调小连接超时"这个
 * 合法操作不要顺带把列目录弄坏。
 *
 * 为什么有 120 秒上限：与 [RemoteConfig.MAX_CONNECT_TIMEOUT_MS] 同一个数字 ——
 * 超过它就是"没有上界"，而这正是本任务要消灭的东西。
 *
 * ### 3. 进子目录 = 与列目录同一个值
 *
 * 两者是同一种工作（一次 LIST），只是发起点不同。分开设两个值只会让人以为
 * "进子目录更快"，而实际上它可能撞上更大的目录。
 *
 * ## 可配置性（以及为什么**没有**新增一个存档字段）
 *
 * [listTimeoutOverrideMs] 是给测试与"未来的每存储配置项"留的唯一开关。
 * 本轮**没有**往 `RemoteCommon` 加 `listTimeoutMs` 字段，理由三条：
 *
 * 1. 存档格式一改，`ProtocolSpecRulesTest` 的键白名单测试要跟着改（那份白名单是
 *    "凭证绝不落盘"的守卫，不该为了一个超时数字去动它）；
 * 2. 六份配置界面已经很长，再加一行「列目录超时」的收益远低于它的理解成本
 *    （用户不知道"列目录超时"该填多少，而「连接超时」他至少能类比）；
 * 3. 派生关系（= 建连 × 3，夹在区间内）**让用户已有的那一个旋钮同时管住两段** ——
 *    跨公网用户把连接超时调到 30 秒，列目录自然得到 90 秒，这正是他要的。
 *
 * 如果将来确实需要每存储独立设置，**唯一**要改的地方是这里加一个
 * `RemoteCommon.listTimeoutMs` + `K_LIST_TIMEOUT`，三处调用点不用动。
 */
object RemoteTimeouts {

    /** 列目录超时 = 建连超时 × 这个倍数（见类注释的推导）。 */
    const val LIST_MULTIPLIER: Int = 3

    /** 列目录超时的下限：保护"用户把连接超时调到 1 秒"这个合法操作。 */
    const val LIST_MIN_MS: Long = 15_000L

    /** 列目录超时的上限（= `RemoteConfig.MAX_CONNECT_TIMEOUT_MS`）：超过就是没有上界。 */
    const val LIST_MAX_MS: Long = 120_000L

    /**
     * 列目录超时的**显式覆盖**（毫秒）。`null` = 按公式派生。
     *
     * 只给两类调用方用：
     * - **单元测试**：要验证"超时真的会返回失败"，就必须能在毫秒级触发它，
     *   而不是等 15 秒；
     * - **将来**每存储独立配置（见类注释末段）。
     *
     * `@Volatile`：测试线程写、协议协程读。
     */
    @Volatile
    var listTimeoutOverrideMs: Long? = null

    /** 建连（含认证 + 切根目录）的超时：就是用户配的那一项。 */
    fun connectMs(config: RemoteConfig): Long =
        config.connectTimeoutMs.toLong().coerceIn(
            RemoteConfig.MIN_CONNECT_TIMEOUT_MS.toLong(),
            RemoteConfig.MAX_CONNECT_TIMEOUT_MS.toLong(),
        )

    /** 列目录 / 进子目录的超时（见类注释 §2 的推导）。 */
    fun listMs(config: RemoteConfig): Long {
        listTimeoutOverrideMs?.let { return it.coerceAtLeast(1L) }
        return (connectMs(config) * LIST_MULTIPLIER).coerceIn(LIST_MIN_MS, LIST_MAX_MS)
    }

    /** 测试收尾：把覆盖清掉，否则会串到下一条测试。 */
    fun resetForTest() {
        listTimeoutOverrideMs = null
    }
}

/**
 * 链路的**分段**（用户第 ⑤ 条：*分别判断是建连 / 认证 / 首次列目录 / 进子目录 /
 * 打开文件哪一段卡住*）。
 *
 * 它不是给用户看的文案，而是**日志与失败结果的结构化字段**：每一条阶段日志都带
 * 这个名字，于是"卡在哪一段"可以靠 `adb logcat -s RemoteStage` 直接读出来，
 * 不需要读代码、也不需要复现时猜。
 */
enum class RemoteStage(val label: String) {

    /** 建立传输连接 + 握手 + 认证 + 切到配置的根目录（协议客户端的 `connect()` 整体）。 */
    CONNECT("建连"),

    /** 连接成功之后的**第一次**列目录（侧栏点存储 → 进入列表这一跳）。 */
    FIRST_LIST("首次列目录"),

    /** 已经进去了之后的列目录（用户点文件夹 / 面包屑 / 上级）。 */
    SUB_LIST("进子目录"),

    /** 打开一个文件条目（`stat` 前置判断 / 取元数据）。 */
    OPEN_FILE("打开文件"),

    /**
     * **一次写操作**（删除 / 重命名 / 新建）。
     *
     * ## 为什么它必须是独立一段（而不是复用 [OPEN_FILE]）
     *
     * 段名要能回答"卡在哪一跳"，而"打开文件超时"与"删除超时"是**两种不同的用户投诉**：
     * - 前者是用户点了一个文件没反应；
     * - 后者是用户点了删除、确认了、**文件还在**（而且他可能以为删掉了）。
     *
     * 复用 `OPEN_FILE` 会让日志打出 `[打开文件] 超时` —— 排查时会把方向带偏
     * （去查"打开"那条链路，而真正挂着的是 `DELE`）。
     *
     * 删除 / 改名与列目录**同预算**（[RemoteTimeouts.listMs]）：三者都是
     * "服务器侧处理一个请求"的同类开销，不是握手。真正重的写（上传大文件）
     * 走的是流式接口、有自己的进度与超时，不在这一段。
     */
    WRITE("删除/重命名"),

    /**
     * **读文件内容**（0.1.24 t12）。
     *
     * ## 为什么它不能复用 [OPEN_FILE]
     *
     * [OPEN_FILE] 现在的语义是"`stat` 前置判断 / 取元数据"（一次轻量往返），
     * 而本段是"**把字节从服务器搬过来**"（可能几十 MB、可能几分钟）。
     * 两者混在一起，日志会打成 `[打开文件] 超时` —— 排查时会把方向带偏：
     * - `OPEN_FILE` 超时 ⇒ 查"服务器为什么不回元数据"；
     * - `READ` 超时 ⇒ 查"传输为什么慢/断"。
     *
     * 这与 [WRITE] 那次同源（当时也是因为"删除超时"被打成"打开文件超时"）。
     */
    READ("读文件内容"),
}

/**
 * 阶段日志（`adb logcat -s RemoteStage:D`）。
 *
 * ## 为什么单独一个 tag
 *
 * 用户报的是"一直转圈"，而转圈时**界面上什么都没有**。排查时唯一能回答
 * "卡在哪一段、卡了多久"的就是这串日志。单独开一个 tag 而不是复用
 * `RemoteConn` / `RemoteConn` 的理由：验收时可以直接 `-s RemoteStage` 只捞这一段，
 * 不被协议层其它调试行淹掉（六个客户端的 `RemoteFTP` / `RemoteSFTP` … 都很吵）。
 *
 * 每条都带**耗时**与**超时预算**：`耗时 10002ms / 预算 10000ms` 一眼看出是
 * "超时返回的"而不是"服务器回了个错误"。
 */
object RemoteStageLog {

    const val TAG: String = "RemoteStage"

    /** 阶段开始。返回开始时刻（`System.nanoTime()`），供 [finish] 算耗时。 */
    fun begin(stage: RemoteStage, id: String, detail: String, budgetMs: Long): Long {
        val startedAt = System.nanoTime()
        PrivilegeLog.debug(
            TAG,
            "[${stage.label}] 开始 id=$id 预算=${budgetMs}ms $detail",
        )
        return startedAt
    }

    /** 阶段成功（用 [startedAt] 报告真实耗时）。 */
    fun ok(stage: RemoteStage, id: String, detail: String, startedAt: Long) {
        PrivilegeLog.debug(
            TAG,
            "[${stage.label}] 成功 id=$id 耗时=${elapsedMs(startedAt)}ms $detail",
        )
    }

    /** 阶段失败（失败原因 + 耗时；[timedOut] 区分"超时"与"服务器报错"）。 */
    fun fail(stage: RemoteStage, id: String, reason: String, startedAt: Long, timedOut: Boolean) {
        val kind = if (timedOut) "超时" else "失败"
        PrivilegeLog.warn(
            TAG,
            "[${stage.label}] $kind id=$id 耗时=${elapsedMs(startedAt)}ms 原因=$reason",
        )
    }

    /** 阶段被**取消**（用户连点了另一条存储 / 离开页面）—— 不是失败，如实分开记。 */
    fun cancelled(stage: RemoteStage, id: String, startedAt: Long) {
        PrivilegeLog.debug(
            TAG,
            "[${stage.label}] 已取消 id=$id 耗时=${elapsedMs(startedAt)}ms",
        )
    }

    private fun elapsedMs(startedAt: Long): Long = (System.nanoTime() - startedAt) / 1_000_000L
}
