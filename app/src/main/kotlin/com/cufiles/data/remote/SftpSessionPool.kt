package com.cufiles.data.remote

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.Session
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * **按配置管理登录会话 + 为每次操作分配独立 sftp 通道**（0.1.24 t18 第 3 步）。
 *
 * ## 它修的那个缺陷（候选 ②，有结构性证据）
 *
 * ```bash
 * $ grep -n "requireChannel()" SftpRemoteClient.kt
 *   :333 :359 :381 :395 :414 :433      ← 六个操作（list/stat/mkdir/createFile/delete/rename）
 * $ sed -n 492p
 *   private fun requireChannel(): ChannelSftp = channel ?: throw …   ← **全部取同一个实例**
 * ```
 * **⇒ 一个配置 = 一个 `SftpRemoteClient` = **一个 `ChannelSftp`**，两栏 + 目录加载器全用它。**
 *
 * 而 `ChannelSftp` **是有状态的**：
 * - 它内部有**一条命令-应答队列**（同一通道上并发发命令会**串台**）；
 * - `ls()` 返回的是**流式**结果（内部用 `SftpATTRS` 迭代），并发会让游标错乱；
 * - `cd()` 会改它的工作目录（本仓库的 `list` 用绝对路径，这点不致命，但 `get/put` 用相对路径时会影响）。
 *
 * **⇒ 用户原话第 1 条约束**：*「可以复用已认证的 `Session`；**不要让并发操作共享一个有状态的 `ChannelSftp`**。给每配置设合理的并发上限。」*
 *
 * ## 三层所有权（用户给的架构，逐层落地）
 *
 * ```
 * SftpSessionPool（本类）         ← 拥有 Session；按 configId 管理；合并并发重连
 *   └─ OperationLease             ← 拥有**一条** ChannelSftp；close 只关自己
 *        └─ 消费（readInto / list）← 只在租约有效期内使用通道
 * ```
 *
 * | 层 | 谁创建 | 谁关闭 | 关闭时**不得**影响 |
 * |---|---|---|---|
 * | `Session` | [SftpSessionPool] | [SftpSessionPool.close] / 显式断开 | — |
 * | `ChannelSftp` | [OperationLease] | [OperationLease.close] | **其它租约的通道、整个 Session** |
 * | 远端流 | 消费方（`pullOnce`） | 消费方 `use {}` | 同上 |
 *
 * ## 并发上限（用户要求"合理上限"，不给无限）
 *
 * 上限取 `ProtocolSpec.Sftp.channelConcurrency`（默认 **4**，串行契约下的既有字段）。
 * **超过上限就排队**，而不是拒绝 —— 因为排队是"慢"，拒绝是"坏"。
 *
 * ## 锁的用法（用户原话：*「锁用于借还或替换会话，不要拿着全局锁传整份文件」*）
 *
 * 本类的 `Mutex` **只保护"借出 / 归还 / 替换 Session"这几行**，
 * **从不覆盖** `channel.get()` / `list()` 的执行。
 * ⇒ 传输全程不持锁（这是用户明确要求的）。
 */
internal class SftpSessionPool(
    private val configId: String,
    /** 并发上限（每配置）。 */
    private val maxConcurrent: Int = ProtocolSpec.DEFAULT_SFTP_CONCURRENCY,
    /**
     * 通道连接超时（毫秒）。
     *
     * ⚠️ 为什么从外面传，而不是读 `Session.timeout`：
     * JSch 的 `Session.timeout` 是 **`var`（可写）**，但**读取它拿到的可能不是
     * 我们设的那个值**（它同时被 `setServerAliveInterval` 等路径影响）。
     * ⇒ 超时口径由**创建者**持有（`RemoteConfig.connectTimeoutMs`），池只接收。
     */
    private val timeoutMs: Int = 10_000,
) {

    private val permits = Semaphore(maxConcurrent.coerceAtLeast(1))

    /** 保护会话字段的锁 —— **只用于借还/替换，不覆盖传输**。 */
    private val stateLock = Mutex()

    @Volatile private var session: Session? = null
    private val closed = AtomicBoolean(false)
    private var jumpSession: Session? = null

    /** 每次**替换**会话 +1（与 `SftpSessionGeneration` 分开：那是全局代次，这是本池的）。 */
    private val generationCounter = AtomicInteger(0)

    @Volatile
    var generation: Int = 0
        private set

    /**
     * 把"建立一个已认证 Session"这件事委托给客户端。
     *
     * ⚠️ 这是**唯一的**认证入口 —— 池自己不做认证（认证逻辑在 `SftpRemoteClient`，
     * 含主机密钥校验、四种认证方式、跳板机）。池只负责"持有与复用"。
     */
    @Volatile
    var sessionFactory: (suspend () -> Session)? = null

    /**
     * 借出一条**新的** `ChannelSftp`。
     *
     * ## 三条纪律
     *
     * 1. **复用已认证的 `Session`**（不每次重登录 —— 那很贵且会被服务端限速）；
     * 2. **每次借出都新开一条 channel**（用户第 1 条约束）；
     * 3. **超过并发上限就排队**（`Semaphore`），不是拒绝。
     *
     * @return 租约；`close()` 只关自己的 channel 并归还许可。
     */
    suspend fun lease(): OperationLease {
        permits.acquire()
        try {
            val base = currentSessionOrCreate()
            // JSch 在会话刚刚中断时可能返回 null。仅在操作尚未开始前尝试恢复一次。
            val channel = base.openChannel("sftp") as? ChannelSftp ?: run {
                if (base.isConnected) throw RemoteError.Connect("服务器未提供 SFTP 通道")
                currentSessionOrCreate().openChannel("sftp") as? ChannelSftp
                    ?: throw RemoteError.Connect("重连后无法打开 SFTP 通道")
            }
            try {
                channel.connect(timeoutMs.coerceAtLeast(1))
                if (closed.get()) throw RemoteError.Connect("SFTP 连接已关闭")
                return OperationLease(configId, generation, channel, permits)
            } catch (failure: Throwable) {
                runCatching { channel.disconnect() }
                throw failure
            }
        } catch (e: Throwable) {
            permits.release()
            throw e
        }
    }

    /**
     * 取当前会话；失效则**重建一次**。
     *
     * ## 为什么要合并并发重连（用户要求）
     *
     * 两栏同时发现会话失效 ⇒ 若各自重建 ⇒ 会**同时建立两条 SSH 连接**，
     * 其中一条立刻被下一次替换覆盖 ⇒ 泄漏一条连接（且服务端会记两次登录）。
     *
     * ⇒ 用 `stateLock` 把"检查 + 重建"合起来，后来者拿到的是同一条新会话。
     * **⚠️ 锁只覆盖这一段，不覆盖后续的 channel 使用（用户原话）。**
     */
    private suspend fun currentSessionOrCreate(): Session = stateLock.withLock {
        if (closed.get()) throw RemoteError.Connect("SFTP 连接已关闭")
        val existing = session
        if (existing != null && runCatching { existing.isConnected }.getOrDefault(false)) {
            return@withLock existing
        }
        // 旧会话已死：先礼貌关闭，不泄漏文件描述符。
        runCatching { existing?.disconnect() }
        session = null

        val factory = sessionFactory
            ?: throw RemoteError.Connect("SFTP 会话池未配置认证工厂（内部错误）")
        val created = factory()
        session = created
        if (closed.get()) {
            session = null
            runCatching { created.disconnect() }
            throw RemoteError.Connect("SFTP 连接已关闭")
        }
        generation = generationCounter.incrementAndGet()
        created
    }

    /**
     * **接管一条已经建好并认证过的 Session**（`connect()` 成功后调用）。
     *
     * ## 为什么是"接管"而不是"由池来建"
     *
     * 建连那段代码里有四件池不该知道的事：主机密钥策略（TOFU / 固定指纹）、
     * 四种认证方式、跳板机 `ProxyJump`、编码探测。
     * ⇒ 池**只负责持有与复用**；认证留在 `SftpRemoteClient.connect()`。
     *
     * @param jump 跳板机会话（池一并持有，关的时候一起收）
     */
    fun adopt(existing: Session, jump: Session?) {
        session = existing
        jumpSession = jump
        generation = generationCounter.incrementAndGet()
    }

    /** 跳板机会话（供客户端在关闭时一起收）；`null` = 没有跳板机。 */
    fun attachJump(jump: Session?) {
        jumpSession = jump
    }

    /** 当前会话（诊断用；可能为 `null` = 还没建）。 */
    fun peekSession(): Session? = session

    /**
     * 关掉**整条连接**（显式断开 / 探活失败 / 超时放弃）。
     *
     * **⚠️ 这不是"取消一次操作"用的** —— 取消请关 [OperationLease]。
     * 这个方法会断开 Session，影响**所有**正在用它的人。
     * ⇒ 调用点必须是真的要"断开这条存储"（用户显式断开 / 连接判定为死）。
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        SftpSessionGeneration.markUserWantsIt(false)
        runCatching { session?.disconnect() }
        session = null
        runCatching { jumpSession?.disconnect() }
        jumpSession = null
    }
}

/**
 * **一次操作独占的通道租约**（0.1.24 t18 第 3 步）。
 *
 * ## 它存在的唯一目的：**让"关掉本次操作"与"关掉整条连接"分开**
 *
 * 用户原话：*「取消一个读取，优先取消该操作的通道，**不得顺手断开另一栏正在使用的整个会话**」*
 *
 * 这个区分是本轮 P0 的核心：
 * | 操作 | 应有行为 |
 * |---|---|
 * | 用户取消一次读 | `lease.close()` ⇒ 只关那条 channel，**Session 留给别人** |
 * | 用户显式断开这条存储 | `pool.close()` ⇒ 断开 Session（影响所有人，**但这是用户要的**） |
 *
 * ## `close()` 幂等
 *
 * 取消路径上可能被调两次（用户取消 + `use {}` 收尾）。
 * 用 `AtomicBoolean` 保证只关一次、只归还一次许可
 * （`Semaphore.release()` 多调会把上限撑大 ⇒ 并发失控）。
 */
internal class OperationLease(
    val configId: String,
    /** 借出时的池代次（用于判断"这条通道是否属于当前代"）。 */
    val generation: Int,
    /** 本次操作独占的 sftp 通道。 */
    val channel: ChannelSftp,
    private val permits: Semaphore,
) : Closeable {

    private val closed = AtomicBoolean(false)

    /** 是否已关闭（诊断 / 测试用）。 */
    val isClosed: Boolean get() = closed.get()

    /** 这条通道是否仍可用（**便宜检查**：只反映"我们这边有没有关"）。 */
    fun isChannelOpen(): Boolean = !closed.get() && runCatching { channel.isConnected }.getOrDefault(false)

    override fun close() {
        if (!closed.compareAndSet(false, true)) return   // 幂等：只有第一次生效
        // 先断通道（可能抛 —— 它已经是死通道时断开也会异常，必须吞掉，
        // 否则取消路径上会盖掉真正的取消原因）。
        runCatching { channel.disconnect() }
        // 再还许可（必须在 finally 语义上一定执行，否则上限被永久吃掉一个）。
        permits.release()
    }
}
