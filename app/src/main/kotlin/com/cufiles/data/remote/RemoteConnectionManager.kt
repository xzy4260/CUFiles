package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * 一次已建立的后台连接。
 *
 * @property config 连接用的配置（**已 redact 过的副本**不在这里 —— 这里需要真凭证去发请求）。
 * @property client 协议客户端（持有 socket / session）。
 * @property root 连接成功后服务器给的**实际**根目录（用于面包屑）。
 * @property connectedAt 建立时间（epoch millis），仅用于诊断。
 */
data class RemoteConnection(
    val config: RemoteConfig,
    val client: RemoteClient,
    val root: String,
    val connectedAt: Long,
    /**
     * **这条连接的串行化闸门**（0.1.24 t12）。
     *
     * ## 为什么必须有它（契约与实现不符）
     *
     * `RemoteClient` 的类契约写着（`:169-173`）：
     * > 它**不是**线程安全的：内部通常持有一个 socket / session。
     * > **调用方（`RemoteFileRepository`）保证同一实例上的操作串行执行。**
     *
     * **而改前的 `RemoteFileRepository` 里 `Mutex|withLock|synchronized` 计数 = 0**
     * —— 那条保证**是假的**。而两栏共用一个 router，`repositoryFor(config)`
     * 每次新建仓库但 `clientProvider` 拿到的是**同一个 `RemoteClient`**：
     *
     * ```
     * 左栏 list(/a)  ┐
     *                ├─ 并发调同一个 client（六个客户端全有可变状态：client/channel/
     * 右栏 list(/b)  ┘   accessor/resolvedRoot/digestChallenge…）
     * ```
     *
     * 用户 P0 的第二个特别检查项正好描述了它的后果：
     * > 「文件名能列出，但打开文件时返回的**流已被关闭**、读取卡住」
     *
     * 机制：`openRead` 返回一个**还挂在那个 client 上**的流，而另一栏同时调
     * `list` —— FTP 的 `list` 会关掉数据连接、SFTP 的 `ChannelSftp` 不能并发 `get`
     * ⇒ **流被另一栏踩死**。
     *
     * ## 代价与解锁条件（如实写明）
     *
     * 两栏看**同一条存储**时会串行：右栏等左栏读完一个文件。**这是正确的语义**
     * —— 一条连接就是一条管道，不是两条。
     *
     * **解锁条件**：将来要真并发 ⇒ **按栏各建一条连接**（`RemoteConnectionManager`
     * 已支持多条连接，只需把 key 从 `config.id` 换成 `(config.id, slot)`）。
     * 那时这把锁可以去掉，但**必须同时**确认六个客户端在"两条独立连接"下互不影响
     * —— 而现在的实现（共用 session 内的可变字段）不是那样的。
     *
     * ## 为什么不把它做成 `RemoteClient` 内部的事
     *
     * 因为契约说"调用方保证"。在客户端里加锁，六个实现各写一遍，而且
     * `openRead` 返回的**流**在锁外还活着（锁在 `openRead` 返回时就释放了），
     * 那样等于没锁。**锁必须由持有流生命周期的那一层持有**（见
     * `RemoteFileRepository.openRead`）。
     */
    val gate: kotlinx.coroutines.sync.Mutex = kotlinx.coroutines.sync.Mutex(),
)

/** 一次连接尝试的结果。 */
sealed interface RemoteConnectResult {
    /**
     * 连接成功。
     *
     * @property root 服务器给的**实际**根目录。面包屑按它显示（用户原话：
     *   *「面包屑按实际获取到的远程根目录显示」*）—— 注意它可能与配置里的
     *   `rootDir` 不同：vsftpd 的 `chroot_local_user` 会把用户关在自己的家目录，
     *   此时服务器回的 `pwd` 是 `/` 而配置里写的是 `/sdcard`。
     */
    data class Ok(val root: String) : RemoteConnectResult

    /** 连接失败，[message] 是面向用户的中文短句。 */
    data class Failed(val message: String) : RemoteConnectResult
}

/**
 * 后台连接管理器（用户第 10 条的「后台连接」分组）。
 *
 * ## 用户原话
 *
 * > *「连接上时**侧栏动态新增分组「后台连接」**，里面有当前后台连接的网络存储，
 * > **可以取消连接**，取消后对应栏位切到设备存储」*
 *
 * ## 职责
 *
 * 1. **持有连接**：一条网络存储在浏览器里被打开时，[connect] 建立并**保持**连接，
 *    后续的列目录 / 新建 / 删除都复用同一个 socket（FTP 每次重新登录要 200~800ms，
 *    每次都重连的话「进目录」会明显卡顿）。
 * 2. **暴露可观察列表**：[active] 是 `StateFlow<List<RemoteConnection>>`，
 *    侧栏的「后台连接」分组直接 `collectAsState()`。分组是**动态的**：
 *    列表空 → 分组不存在（侧栏不渲染它）。
 * 3. **取消连接**：[disconnect] 关闭 socket 并从 [active] 移除。
 *
 * ## 为什么是 `object`（单例）而不是随界面创建
 *
 * 「后台连接」的语义就是**跨界面存活**：用户从网络存储退出到设备存储、
 * 甚至关掉浏览器再打开，连接仍然应该在那儿（否则「后台」二字没有意义）。
 * 单例是这个语义最直接的表达。
 *
 * 单例的代价是**必须**有 [disconnectAll]，否则测试之间会串状态。
 * 见 [resetForTest]。
 *
 * ## 线程
 *
 * [connect] / [disconnect] 都可以从任意线程调用；内部用 [mutex] 串行化对
 * [active] 的修改。[connect] 内部在 IO 上跑真正的网络往返。
 */
object RemoteConnectionManager {

    /**
     * 客户端工厂。测试可替换成返回 [FakeRemoteClient] 的实现。
     *
     * `@Volatile` 是因为它可能在测试线程里被替换、在协程里被读取。
     */
    @Volatile
    var clientFactory: RemoteClientFactory = DefaultRemoteClientFactory

    private val _active = MutableStateFlow<List<RemoteConnection>>(emptyList())

    /**
     * 当前**已连接**的网络存储。
     *
     * 侧栏的「后台连接」分组观察它；为空时那个分组应当**整体不显示**
     * （用户说的是「连接上时动态新增分组」，不是"永远显示一个空分组"）。
     */
    val active: StateFlow<List<RemoteConnection>> = _active.asStateFlow()

    /**
     * 建立连接（或复用已有连接）。
     *
     * 同一个 [RemoteConfig.id] 已经有连接时**直接复用**，不重新握手 ——
     * 用户点两次同一个网络存储不该产生两个 socket。
     *
     * 但如果已有连接**已死**（`isAlive()` 为 false，例如手机切了网络、
     * NAS 重启），这里会静默重连一次：用户看到的是"点一下就进去了"，
     * 而不是"连接已断开，请重试"。
     *
     * ## 0.1.24 用户第 ① ③ 条：**复用判定本身也必须有上界**
     *
     * 上面那句"`isAlive()` 为 false 就重连"藏着一个**第二处转圈**，而且它恰好
     * 出现在用户第 ③ 条那条路径上（点**已连接**的项）：
     *
     * - FTP 的 `isAlive()` 是 `sendNoOp()`（`FtpRemoteClient.kt:370`），
     *   那是一次**真的网络往返**；
     * - socket 半开（手机切了 Wi-Fi→4G、NAT 映射过期）时，`sendNoOp()` 会一直
     *   等对端回话 —— 而它**不是挂起点**，`withContext(IO)` 也不会被打断。
     *
     * 也就是说：「点一条**已经连上**的存储」在坏网络下同样会一直转圈，
     * 而改前它连"重连"都还没走到。所以探活也要放到 [runStage] 里计时。
     *
     * 探活的预算用**建连预算的一半**（下限 3 秒）：它只是一次 NOOP / 状态位读取，
     * 不该跟完整握手一样慢。超时 = 当作"已死"→ 走重建路径（重建自己还有完整预算），
     * 这对用户是正确行为：连接不可用时点一下就该重连，不该干等。
     */
    suspend fun connect(config: RemoteConfig): RemoteConnectResult = withContext(Dispatchers.IO) {
        // 已有连接：复用或替换。
        val existing = _active.value.firstOrNull { it.config.id == config.id }
        if (existing != null) {
            val probeBudget = (RemoteTimeouts.connectMs(config) / 2).coerceAtLeast(PROBE_MIN_MS)
            val aliveOutcome = runStage(
                stage = RemoteStage.CONNECT,
                id = config.id,
                detail = "探活 isAlive()（复用判定）",
                budgetMs = probeBudget,
                // 探活超时**不**关连接：它可能只是这一秒网络抖，
                // 而紧接着的重建会自己 closeQuietly。在这里关掉还得处理
                // `closedIds` 记账（closeQuietly 会把 id 记进已关闭集合，
                // 重建后 `closedIds.remove` 才清 —— 多一条容易写错的路径）。
                abandon = {},
            ) {
                // A live data stream owns the control connection. Never interleave a probe with it.
                if (!existing.gate.tryLock()) true else try { existing.client.isAlive() } finally { existing.gate.unlock() }
            }
            val alive = when (aliveOutcome) {
                is StageOutcome.Done -> aliveOutcome.value
                // 探活超时 ⇒ 视为已死（见上面的文档）。
                is StageOutcome.TimedOut -> false
            }
            if (alive) {
                // 「点已连接项」走这条：**不重新登录**（用户第 ③ 条）。
                // 日志单独一行，验收时能直接证实"复用而不是重连"。
                val startedAt = RemoteStageLog.begin(
                    RemoteStage.CONNECT, config.id,
                    "复用已有连接（不重复登录）root=${existing.root}",
                    0L,
                )
                RemoteStageLog.ok(RemoteStage.CONNECT, config.id, "复用会话", startedAt)
                return@withContext RemoteConnectResult.Ok(existing.root)
            }
            // 死连接：先清掉再重建，避免 socket 泄漏。
            PrivilegeLog.debug(TAG, "已有连接已失效，重建：${config.redacted().displayName}")
            closeQuietly(existing)
            removeActive(config.id)
        }

        val client = clientFactory.create(config)
        // ── 0.1.24 用户第 ① 条：建连段必须有**上界** ────────────────────────
        //
        // 改前这里是裸的 `client.connect()`。服务器不回 banner / TCP 半开 /
        // TLS 或 SSH 握手停在半路时，它**永不返回** —— 用户看到的是"一直转圈"。
        //
        // 现在：协程层给一个覆盖"连接 + 认证 + 切根目录"整段的上界，取值就是
        // 用户配的「连接超时」（推导见 `RemoteTimeouts.connectMs`）。
        // 超时后 `abandon` 关掉客户端 —— 那不只是清理：它让被抛弃的阻塞线程
        // **立刻**从 socket 读里退出（见 `RemoteStageRunner` 的说明）。
        val budget = RemoteTimeouts.connectMs(config)
        val outcome = runStage(
            stage = RemoteStage.CONNECT,
            id = config.id,
            detail = config.redacted().urlFor(config.normalizedRoot),
            budgetMs = budget,
            abandon = { runCatching { client.close() } },
        ) {
            client.connect()
        }
        val connectResult = when (outcome) {
            is StageOutcome.TimedOut ->
                Result.failure(RemoteError.Timeout(RemoteStage.CONNECT.label, budget))
            is StageOutcome.Done -> outcome.value
        }
        val root = if (connectResult.isSuccess) {
            connectResult.getOrThrow()
        } else {
            // 连接失败：必须关掉客户端，否则 socket / session 泄漏
            // （SMB 的 SMBClient 会持有后台线程）。
            //
            // ⚠️ 用 `abandonLater` 而不是同步 `close()`：**失败**这条路径上客户端
            // 往往正好停在"半死 socket"上（读超时过、握手断在中途），此时
            // `close()` 里的 `logout()` / 断开握手**又是一次 socket 读**，
            // 会在调用方协程里再挂一次 —— 于是"超时救回来的转圈"被收尾拖回去。
            // 详见 `RemoteStageRunner` 类注释里"收尾本身可能是阻塞的"那一节。
            //
            // 超时那条路径**已经**由 `runStage` 的 `abandon` 发起关闭了，
            // 这里不要再来一次（`close()` 契约上是幂等的，但"两处各关一次"
            // 会让将来加日志的人分不清是谁关的）。
            if (outcome !is StageOutcome.TimedOut) {
                abandonLater { client.close() }
            }
            val error = connectResult.exceptionOrNull()
            val message = (error as? RemoteError)?.userMessage
                ?: error?.message
                ?: "连接失败"
            PrivilegeLog.warn(TAG, "连接失败 ${config.redacted().displayName}：$message", error)
            return@withContext RemoteConnectResult.Failed(message)
        }
        val connection = RemoteConnection(
            config = config,
            client = client,
            root = root,
            connectedAt = System.currentTimeMillis(),
        )
        connectionMutex.withLock {
            // 二次检查：并发 connect 同一个 id 时，先到的那个胜出。
            if (_active.value.any { it.config.id == config.id }) {
                runCatching { client.close() }
            } else {
                // ⚠️ 必须把 id 从「已关闭」集合里移除。
                //
                // `closedIds` 是防止**同一个连接**被并发 close 两次的。但它如果
                // 永久保留 id，就会出现这个序列：
                //   connect("nas") → disconnect("nas")   // closedIds += "nas"
                //   connect("nas") → disconnect("nas")   // closeQuietly 直接 return
                // 第二次 disconnect **不会真的 close** 新客户端 —— socket / session
                // 泄漏（SMB 的 SMBClient 还会留下后台线程）。
                //
                // 新连接登记时清掉它，语义就恢复成"每个连接对象只关一次"。
                closedIds.remove(config.id)
                // 新建的连接还没列过目录 ⇒ 它下一次 list 是"首次列目录"。
                listedIds.remove(config.id)
                _active.value = _active.value + connection
            }
        }
        // ── 0.1.24 t25：把这条配置注册给编辑器 ──────────────────────────
        //
        // 用户原话：「**远端不能一律降级成只读来躲避实现。**」
        // 而改前 `data/remote` **从未注册** ⇒ 远端文档一律只读。
        //
        // ⚠️ 注册**只对验过的协议**开写（当前只有 SFTP）：
        // 未验过的协议不注册 writer ⇒ `writerFor` 返回 null ⇒ 编辑器**诚实地只读**，
        // 而不是"假装能写然后在保存时炸"。
        runCatching {
            RemoteEditorIO.registerFor(
                config = config,
                repository = RemoteFileRepository(
                    config = config,
                    clientProvider = { client },
                    resolvedRootProvider = { root },
                ),
            )
        }.onFailure { t ->
            // 注册失败不该让连接失败（编辑器只读仍可用）。
            PrivilegeLog.warn(TAG, "编辑器 IO 注册失败（该配置将只读）", t)
        }
        PrivilegeLog.debug(TAG, "后台连接已建立：${config.redacted().displayName} → $root")
        RemoteConnectResult.Ok(root)
    }

    /**
     * 用一个**显式指定**的工厂建立连接（[RemoteRouterRepository] 用）。
     *
     * 与 [connect] 的唯一差别是工厂来源：单测注入 fake 时，路由仓库也要用同一个
     * fake，否则「自动重连」会去建真实客户端 —— 那在 JVM 单测里会立刻失败。
     */
    suspend fun connectWith(
        factory: RemoteClientFactory,
        config: RemoteConfig,
    ): RemoteConnectResult {
        val previous = clientFactory
        return try {
            clientFactory = factory
            connect(config)
        } finally {
            clientFactory = previous
        }
    }

    /**
     * 取消连接（用户原话「**可以取消连接**」）。
     *
     * 关闭 socket 并从 [active] 移除。**调用方**（侧栏 / 浏览器）负责把对应栏位
     * 导航回设备存储 —— 本对象不知道界面结构，不该替它做导航。
     *
     * @return 被取消的连接；`null` 表示本来就没有这个 id 的连接。
     */
    suspend fun disconnect(id: String): RemoteConnection? {
        val target = _active.value.firstOrNull { it.config.id == id } ?: return null
        removeActive(id)
        closeQuietly(target)
        listedIds.remove(id)
        PrivilegeLog.debug(TAG, "后台连接已取消：${target.config.redacted().displayName}")
        return target
    }

    /** 取消全部连接（应用退出 / 测试清理）。 */
    suspend fun disconnectAll() {
        val snapshot = _active.value
        _active.value = emptyList()
        snapshot.forEach { closeQuietly(it) }
        listedIds.clear()
        PrivilegeLog.debug(TAG, "已取消全部后台连接（${snapshot.size} 个）")
    }

    /** 按配置 id 找已建立的连接（列目录时用它拿客户端）。 */
    fun connectionFor(id: String): RemoteConnection? =
        _active.value.firstOrNull { it.config.id == id }

    /** 该配置是否已连接。 */
    fun isConnected(id: String): Boolean = _active.value.any { it.config.id == id }

    /**
     * 这条连接**是否已经成功列过一次目录**（0.1.24 分段定位用）。
     *
     * ## 为什么需要它（而不是"数一次 list 调用"）
     *
     * 用户第 ⑤ 条要求分清"**首次列目录**"与"**进子目录**"卡住。两者走的是
     * **同一行代码**（`RemoteFileRepository.list`），唯一能区分它们的事实是
     * "这条连接在此之前有没有成功列过目录"：
     *
     * | 事实 | 用户看到的是 |
     * |---|---|
     * | 还没列过（`false`） | 点了存储 → 一直在转圈，连列表都没出现 |
     * | 列过一次了（`true`） | 列表在，点文件夹 → 停在骨架屏 |
     *
     * 这是两种完全不同的用户投诉，日志里必须能分开（见 [RemoteStage]）。
     *
     * ## 为什么放在管理器而不是仓库里
     *
     * `RemoteFileRepository` 是**每次调用新建**的（见 `RemoteRouterRepository.repositoryFor`），
     * 它自己存不住"列过没有"。管理器是这条连接的宿主，事实放这里才不会被重建丢掉。
     *
     * 连接被断开 / 重建时这个标记会被清掉（见 [connect] 与 [disconnect]）——
     * 重建后的第一次列目录**确实**又是"首次列目录"。
     */
    fun hasListed(id: String): Boolean = listedIds.contains(id)

    /** 记下"这条连接已经成功列过一次目录"。由 `RemoteFileRepository.list` 在成功时调用。 */
    fun markListed(id: String) {
        listedIds.add(id)
    }

    /** 当前连接数（诊断 / 测试用）。 */
    val count: Int get() = _active.value.size

    // ---------------- 内部 ----------------

    /**
     * 串行化 [active] 的写操作。
     *
     * 用 `Mutex` 而不是 `synchronized`：`connect` 里已经有 `withContext(IO)`，
     * 阻塞式锁在协程里会占住线程；`Mutex` 会挂起而不是阻塞。
     */
    private val connectionMutex = Mutex()

    /**
     * 已经被关闭、但仍在 [active] 里的连接 id（防止并发 close 同一个客户端）。
     *
     * 用 `ConcurrentHashMap.newKeySet()` 而不是 `mutableSetOf`：`disconnect` 可能
     * 与 `disconnectAll` 并发，普通 HashSet 会抛 `ConcurrentModificationException`。
     */
    private val closedIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * 已经**成功列过一次目录**的连接 id（见 [hasListed]）。
     *
     * 与 [closedIds] 用同一个并发容器类型：`markListed` 从 IO 线程写，
     * `hasListed` 从任意线程读，而普通 `HashSet` 会在并发下抛
     * `ConcurrentModificationException`（这里只是读-写不同键，但那不是能依赖的事实）。
     */
    private val listedIds = ConcurrentHashMap.newKeySet<String>()

    private suspend fun removeActive(id: String) {
        connectionMutex.withLock {
            _active.value = _active.value.filterNot { it.config.id == id }
        }
        // ── 0.1.24 t25：断开后**收回编辑器的写权限** ─────────────────────
        //
        // ⚠️ 不收回的话，`writerFor(configId)` 仍返回一个内部 channel 已死的对象
        // ⇒ 用户点保存 ⇒ 抛"尚未连接服务器" ⇒ **而他刚才自己断开的**（像故障）。
        //
        // ⇒ 覆盖注册成一个**明确只读**的 sink：立刻得到 `ReadOnly("已断开…")`
        //   ⇒ UI 只读 + 另存为。这是诚实的（说"现在不能写"，而不是"写时炸了"）。
        runCatching { RemoteEditorIO.revokeWrite(id) }
    }

    /**
     * 关闭客户端；**任何**异常都吞掉（取消连接不能因为 close 失败而失败）。
     *
     * ## 为什么它有一个"上界"版本（0.1.24 用户第 ① 条）
     *
     * `client.close()` 不是"关个 fd"：
     * - FTP 的 `close()` 先 `logout()`（发 `QUIT` 并**读应答**）；
     * - SFTP 的会发 `SSH_MSG_DISCONNECT` 并等关闭报文；
     * - SMB 的要停后台线程。
     *
     * 所以在一个**已经半死**的连接上调它，会在同一个 socket 上再挂一次。
     * 这条路径的两个调用者都不能等：
     * - [disconnect]：用户点了「取消连接」，界面必须马上反映（侧栏分组消失）；
     * - 重建前的清理：用户点了存储，界面正在显示"正在连接"。
     *
     * 因此：**关的动作仍然同步发起**（保证 `isAlive()` 立刻变 false，
     * 也让现有"取消后客户端必须被关闭"的断言稳定成立），但只在
     * [CLOSE_BUDGET_MS] 内等它；超过就放它自己去关（它最终会被 socket 读超时收掉）。
     */
    private suspend fun closeQuietly(connection: RemoteConnection) {
        if (!closedIds.add(connection.config.id)) return
        val done = kotlinx.coroutines.CompletableDeferred<Unit>()
        abandonLater {
            try {
                connection.client.close()
            } catch (e: Throwable) {
                PrivilegeLog.warn(TAG, "关闭连接失败：${connection.config.redacted().displayName}", e)
            } finally {
                done.complete(Unit)
            }
        }
        kotlinx.coroutines.withTimeoutOrNull(CLOSE_BUDGET_MS) { done.await() }
            ?: PrivilegeLog.warn(
                TAG,
                "关闭连接超过 ${CLOSE_BUDGET_MS}ms，已放它自己收尾：" +
                    "${connection.config.redacted().displayName}（socket 读超时会让它退出）",
            )
    }

    /**
     * 清空所有状态（**仅供单测**）。
     *
     * 单例状态会跨测试方法泄漏 —— 上一条测试留下的连接会让下一条的
     * `active.size` 断言失败。测试的 `@Before` 必须调它。
     */
    fun resetForTest() {
        _active.value = emptyList()
        closedIds.clear()
        listedIds.clear()
        clientFactory = DefaultRemoteClientFactory
    }

    private const val TAG = "RemoteConn"

    /**
     * 探活（`isAlive()`）预算的下限（毫秒）。
     *
     * 用户可以把「连接超时」调到 1 秒（[RemoteConfig.MIN_CONNECT_TIMEOUT_MS]），
     * 一半就是 500ms —— 对一次 NOOP / 状态位读取来说太紧，会在健康的连接上
     * 误判"已死"并触发一次不必要的完整重连。3 秒是"局域网一次往返"的宽松上界。
     */
    private const val PROBE_MIN_MS: Long = 3_000L

    /**
     * 等一次 `client.close()` 的上限（毫秒）。
     *
     * 1.5 秒的依据：健康连接上的 `QUIT`/断开握手是一个 RTT（局域网 <5ms、
     * 公网 <200ms），1.5 秒已经宽到不会误判；而半死连接上它会挂到 socket 读超时
     * （默认 10 秒起）—— 用户不可能接受"点取消后转 10 秒"。
     * 超过这个上限就不再等：关闭动作已经在另一个 scope 里跑着了，不会丢。
     */
    private const val CLOSE_BUDGET_MS: Long = 1_500L
}
