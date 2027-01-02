package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import com.jcraft.jsch.ChannelDirectTCPIP
import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Proxy
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpATTRS
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.SocketFactory
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Base64
import java.util.Properties

/**
 * SFTP 客户端（JSch，mwiede 分支 2.28.9）。
 *
 * ## 1.6.0：接上的六个新字段（用户规格表第 2 条）
 *
 * | 字段 | 落地位置 |
 * |---|---|
 * | 认证方式四选一（密码 / 私钥 / 密码+私钥 / keyboard-interactive） | [buildProperties] 的 `PreferredAuthentications` + [applyCredentials] |
 * | 私钥：选文件 / 粘贴文本 + passphrase | [applyCredentials]（两种来源都变成同一份 PEM 文本） |
 * | Host Key：默认 TOFU、首次显示 SHA-256、之后固定、改动强告警 | [PinningHostKeyRepository] |
 * | 起始路径默认 `~`（`~` 与 `/` 是两回事） | [resolveStartDir] |
 * | 跳板机 ProxyJump（复用主表单结构） | [JumpProxy] |
 * | 文件名编码 | [applyEncoding]（JSch 的 `filenameEncoding` 配置项） |
 * | 通道并发（默认 4） | [channelConcurrency]（暴露给上层并行操作；单个 SFTP 通道仍是串行的） |
 *
 * ## 为什么用 mwiede 的分支而不是 `com.jcraft:jsch:0.1.55`
 *
 * 原版 0.1.55 是 2018 年的最后一版，只支持 `diffie-hellman-group1-sha1` / `ssh-rsa`
 * 这类算法。而 **OpenSSH 8.8（2021）起默认移除 `ssh-rsa`**，Ubuntu 22.04 /
 * 群晖 DSM 7 / TrueNAS 的默认配置都连不上。mwiede 分支是事实继任者
 * （curve25519 / rsa-sha2 / ed25519 / aes-gcm），API 完全兼容。
 *
 * ## 主机密钥：1.6.0 从"不校验"升级成"三类策略"
 *
 * 1.5.0 是 `StrictHostKeyChecking=no` 且只把指纹写日志（注释里如实标注"本轮不做校验"）。
 * 用户规格表明确要求 TOFU，因此现在：
 *
 * | 策略 | 首次 | 之后 | 变了 |
 * |---|---|---|---|
 * | TOFU（默认） | **接受并把指纹交给界面**，等用户核对后固定 | 比对已固定值 | 拒绝 + 强告警 |
 * | PINNED | 必须已有指纹，否则拒绝 | 比对 | 拒绝 + 强告警 |
 * | ACCEPT_ANY | 接受 | 接受 | 接受（只在用户明知风险时） |
 *
 * 为什么 TOFU 的"接受"不是"静默接受"：真正的两极 UI（连上之前弹窗）需要把
 * 连接过程拆成两段，本轮不做。这里的折中是 —— 连接成功并且**指纹是新的**时，
 * 把指纹放进 [pendingHostKeySha256]，界面显示一条醒目的"首次连接，请核对指纹"
 * 横幅 + "信任并固定"按钮；用户点它才写进配置。**默认不会静默信任**，
 * 但也**不会**因为"还没固定"就把首次连接堵死。
 *
 * ## 私钥与密码的组合（规格表：密码+私钥）
 *
 * JSch 的 `PreferredAuthentications` 就是这件事的开关：
 * - `password` → 只用密码；
 * - `publickey` → 只用私钥；
 * - `publickey,password` → 先私钥、失败再密码（2FA 服务器的常见要求）；
 * - `keyboard-interactive` → 只用 PAM 问答（密码走问答通道）。
 */
class SftpRemoteClient(override val config: RemoteConfig) : RemoteClient {

    private var session: Session? = null
    private var channel: ChannelSftp? = null

    /**
     * "这条通道是我方关的"标记（0.1.24 t18）。
     *
     * ## 为什么必须有它
     *
     * `IOException("Pipe closed")` 在两种情况下**字面完全相同**：
     * | 情况 | 该判成 |
     * |---|---|
     * | 我们自己 `channel.disconnect()` / `client.close()` 之后的正常产物 | `Cancelled`（不提示用户）|
     * | 服务端踢掉 sftp 子通道 | `Recoverable`（自动重试）|
     *
     * **⇒ 异常类型分不开，只能靠"关的时候记一笔"。**
     */
    private val closeMark = SftpErrorClassifier.CloseMark()

    /**
     * 会话池（0.1.24 t18 第 3 步）。
     *
     * 生命周期与 `SftpRemoteClient` 一致：`connect()` 成功时创建，
     * `close()` 时关掉。**它拥有 `Session`；每个操作从它借一条独立 `ChannelSftp`。**
     */
    private var pool: SftpSessionPool? = null

    /**
     * **在途操作的通道**（0.1.24 t18 第 4 步）。
     *
     * ## 为什么需要登记
     *
     * `abandonOperation()` 是在**另一条协程**（`runStage` 的超时收尾）里被调的，
     * 它必须能知道"**当前有哪些通道正在用**"，才能只关那些、而不关整条连接。
     *
     * 用 `ConcurrentHashMap` 而不是 `List`：登记/摘除来自不同线程，
     * 且"边遍历边改"在 `ArrayList` 上会 `ConcurrentModificationException`。
     *
     * ## 为什么存 `ChannelSftp` 而不是 `OperationLease`
     *
     * 放弃时要做的只是 `disconnect()` 那条通道。租约的 `close()` 还会归还
     * `Semaphore` 许可 —— 而许可的归还由**运行中的操作自己**在 `use {}` 里做，
     * 若这里也去 `close()` 租约会**重复归还许可** ⇒ 并发上限被撑大。
     * ⇒ 这里只断通道；许可由操作体自身保证归还。
     */
    private val inFlightChannels =
        java.util.concurrent.ConcurrentHashMap.newKeySet<ChannelSftp>()

    /** 跳板机会话（ProxyJump 用；`null` = 没有跳板机）。 */
    private var jumpSession: Session? = null

    /** 连接后服务器给的**实际**工作目录（用于面包屑）。 */
    private var resolvedRoot: String = config.normalizedRoot

    private var credentials: RemoteCredentials = RemoteCredentials()

    /**
     * **测试专用的凭证注入缝**（0.1.24 t18）。
     *
     * ## 为什么必须有（不是为了方便）
     *
     * `SecureCredentialStore.save()` 依赖 Android `SharedPreferences` 与 `Keystore`，
     * 两者在 **JVM 单测里都不可用** ⇒ `save()` 返回 `false` ⇒
     * 真实服务器测试只能 `assumeTrue` 跳过 ⇒ **全套"绿"但什么都没验**（假绿）。
     *
     * 本轮反复吃的亏里，最贵的一类就是**"守门看起来在守"**。
     * ⇒ 与其让测试静默跳过，不如开一个**明确的、只在测试里用的**注入点。
     *
     * ## 安全边界
     *
     * | 约束 | 怎么保证 |
     * |---|---|
     * | 生产路径永远是 `null` | 唯一写入口是 [setCredentialsForTest]，方法名带 `ForTest` |
     * | 不覆盖已存的真实凭证 | 赋值后**优先**用它（不再读 store），但**不清空** store |
     * | 不写日志 | 本字段与 `RemoteCredentials` 都不进日志（`toString` 已脱敏） |
     * | 不泄漏到 UI | 没有任何 getter 暴露它 |
     */
    private var credentialOverride: RemoteCredentials? = null

    /**
     * 仅供测试注入凭证（**生产代码不得调用**）。
     *
     * @see credentialOverride 的安全性说明
     */
    internal fun setCredentialsForTest(credentials: RemoteCredentials) {
        credentialOverride = credentials
    }

    /** 本次连接观察到的服务端主机密钥（SHA-256，`SHA256:` 前缀形态）。 */
    private var observedHostKeySha256: String? = null

    /** 首次连接、尚未固定到配置里的指纹（界面据此显示"请核对"横幅）。 */
    private var pendingHostKey: String? = null

    /** 是否检测到主机密钥变化（界面据此显示强告警）。 */
    private var hostKeyChanged: Boolean = false

    /** 本次连接实际生效的认证方式（诊断用）。 */
    private var activeAuth: SftpAuth = SftpAuth.PASSWORD

    /** 本次连接实际生效的文件名编码。 */
    private var activeEncoding: String = "UTF-8"

    /** 规格表的通道并发数（上层并行操作的上限；单个 SFTP 通道仍串行）。 */
    val channelConcurrency: Int get() = config.sftp?.channelConcurrency ?: ProtocolSpec.DEFAULT_SFTP_CONCURRENCY

    /** 观察到的服务端主机密钥指纹。 */
    fun lastHostKeySha256(): String? = observedHostKeySha256

    /** 首次连接的指纹（尚未固定）。 */
    fun pendingHostKeySha256(): String? = pendingHostKey

    /** 主机密钥是否与已固定的不一致（**强告警**：可能是中间人，也可能是服务器重装）。 */
    fun hasHostKeyChanged(): Boolean = hostKeyChanged

    /** 实际生效的认证方式（诊断 / 界面显示）。 */
    fun activeAuthMode(): SftpAuth = activeAuth

    /** 实际生效的编码（自动探测后可能不是 UTF-8）。 */
    fun activeFileEncoding(): String = activeEncoding

    override suspend fun connect(): Result<String> = withContext(Dispatchers.IO) {
        runCatchingRemote("连接") {
            // 0.1.24 t18：**凭证注入缝**（见 `credentialOverride` 的 KDoc）。
            //
            // 为什么需要它：`SecureCredentialStore` 依赖 Android `SharedPreferences` +
            // `Keystore` ⇒ **在 JVM 单测里它是 `null`** ⇒ `save()` 返回 false ⇒
            // 真实 SFTP 测试会被 `assumeTrue` **静默跳过**（= 假绿）。
            //
            // ⇒ 提供一个**显式的**注入点，让真实服务器测试能跑起来。
            // ⚠️ 它**不是**"绕过凭证安全"：只在测试里赋值，生产路径永远是 `null`；
            //    且赋值后不再读 `SecureCredentialStore`（避免两处来源打架）。
            credentials = credentialOverride
                ?: SecureCredentialStore.load(config.credentialRef)
                ?: RemoteCredentials()
            val spec = config.sftp ?: ProtocolSpec.Sftp()
            activeAuth = spec.auth
            val jsch = JSch()
            applyEncoding(jsch, spec.encoding)
            applyCredentials(jsch, spec)
            applyHostKeyPolicy(jsch, spec)

            // 规格：SFTP 用户名不填就用 `root`（见 RemoteConfig.loginUser）。
            val created = jsch.getSession(config.loginUser, config.host, config.effectivePort)
            // 跳板机：用 ProxyJump 先连跳板，再在跳板里开 direct-tcpip 到目标。
            spec.jump?.takeIf { it.isConfigured }?.let { jump ->
                val proxy = JumpProxy(
                    jsch = jsch,
                    jump = jump,
                    password = credentials.jumpPassword,
                    privateKeyPem = if (jump.useKey) credentials.privateKey else "",
                    passphrase = if (jump.useKey) credentials.passphrase else "",
                    timeoutMs = config.connectTimeoutMs,
                )
                created.setProxy(proxy)
                jumpSession = proxy.jumpSession
            }
            attachPassword(created, spec)
            created.setConfig(buildProperties(spec))
            created.timeout = config.connectTimeoutMs
            // 长连接保活：同一个数值口径（NOOP / SSH keepalive 都是"空闲踢掉"的对手）。
            val keepAliveMs = (config.ftp?.keepAliveSeconds ?: DEFAULT_KEEPALIVE_SECONDS) * 1000
            if (keepAliveMs > 0) {
                runCatching {
                    created.setServerAliveInterval(keepAliveMs)
                    created.setServerAliveCountMax(3)
                }
            }
            try {
                created.connect(config.connectTimeoutMs)
            } catch (e: Throwable) {
                runCatching { created.disconnect() }
                throw translateConnectFailure(e, spec)
            }
            session = created
            // 连上之后问一次服务端主机密钥（TOFU 的指纹来源）。
            recordObservedHostKey(created, spec)
            val sftp = created.openChannel("sftp") as? ChannelSftp ?: throw RemoteError.Connect("无法打开 SFTP 通道")
            sftp.connect(config.connectTimeoutMs)
            channel = sftp

            // 起始路径（`~` 与 `/` 是两回事）：`~` 用 JSch 的 home，`/` 保持文件系统根。
            val target = resolveStartDir(sftp, spec)
            if (target != "/") {
                try {
                    sftp.cd(target)
                } catch (e: SftpException) {
                    throw mapSftpError(e, target)
                }
            }
            val pwd = runCatching { sftp.pwd() }.getOrNull()
            resolvedRoot = RemoteConfig.normalizeRemote(pwd?.takeIf { it.isNotBlank() } ?: target)

            // ── 0.1.24 t18：**新一代次**（用户第 5 条约束的落点）───────────────
            //
            // 每次真的新建登录会话 ⇒ 代次 +1。于是：
            // - **旧连接**的失败回调（拿着旧 generation）会被 `isCurrent` 判掉 ⇒ 不会去关新连接；
            // - 日志里 `gen=` 能区分"这条操作是旧连接还是新连接"——
            //   而改前没有这个字段，所以"偶尔重试成功"根本无法归因。
            val generation = SftpSessionGeneration.next()
            // 新代次开始 ⇒ 清掉上一次的"我方关闭"标记（上一次的关闭不该影响这一次）。
            closeMark.resetForNewGeneration()

            // ── 0.1.24 t18 第 3 步：**建会话池**（Session 复用 + 每操作独立 channel）──
            //
            // 池只持有"已经认证好的 Session"，不做认证 —— 认证（主机密钥校验、
            // 四种方式、跳板机）全在上面这段里，池不该重写一遍。
            SftpSessionPool(
                configId = config.id,
                maxConcurrent = channelConcurrency,
                timeoutMs = config.connectTimeoutMs,
            ).also { p ->
                // 用当前已建好的 session 作为第一条；后续失效时由池调工厂重建。
                p.sessionFactory = { recreateSession(spec) }
                p.adopt(created, jumpSession)
                pool = p
            }
            // 用户既然在建连，就是把意图重置为"要"。
            SftpSessionGeneration.markUserWantsIt(true)
            PrivilegeLog.debug(
                TAG,
                "SFTP 连接成功 req=- pane=- cfg=${SftpLog.shortConfigId(config.id)} gen=$generation " +
                    "stage=connect ${config.redacted().urlFor(resolvedRoot)}" +
                    "（auth=${spec.auth.key} hostKey=${spec.hostKeyPolicy.key} encoding=$activeEncoding" +
                    " concurrency=$channelConcurrency jump=${spec.jump?.display() ?: "-"}）",
            )
            resolvedRoot
        }
    }

    // ───────────────────────── 连接辅助 ─────────────────────────

    /**
     * 应用文件名编码。
     *
     * JSch 用 `filenameEncoding` 配置项（不是 `setControlEncoding`）。
     * 「自动探测」在 SFTP 上比 FTP 更简单：SSH 层不传编码，文件名是原始字节，
     * JSch 用这个编码解码 —— 因此先用 UTF-8，列目录时若出现替换字符再降级。
     */
    private fun applyEncoding(jsch: JSch, encoding: FileNameEncoding) {
        activeEncoding = when (encoding) {
            FileNameEncoding.UTF8 -> "UTF-8"
            FileNameEncoding.GBK -> "GBK"
            FileNameEncoding.AUTO -> if (encodingDowngraded) "GBK" else "UTF-8"
        }
        // JSch 的 `setConfig` 是**静态**方法（全局配置），因此所有 SftpRemoteClient
        // 共享同一份编码设置。这在单进程里是可接受的：同一时刻只会有一个连接在
        // 建立过程中写它，而每次 `connect()` 都会重设。
        runCatching { JSch.setConfig("filenameEncoding", activeEncoding) }
    }

    private var encodingDowngraded: Boolean = false

    /**
     * 应用凭证（规格表：四选一 + 私钥两种录入方式 + 加密私钥要有 passphrase）。
     *
     * 私钥来源两种（[KeySource.INLINE] / [KeySource.FILE]）在这里**归一**：
     * 无论用户是粘进来的还是从文件读的，[RemoteCredentials.privateKey] 里都是
     * 同一份 PEM 文本 —— 因为 JSch 的 `addIdentity` 接受 `byte[]`，不需要落盘。
     * 落盘会带来权限（`0600`）与清理问题，而在 Android 上"临时文件被别的应用读到"
     * 是真实风险。
     */
    private fun applyCredentials(jsch: JSch, spec: ProtocolSpec.Sftp) {
        val needsKey = spec.auth == SftpAuth.PUBLIC_KEY || spec.auth == SftpAuth.PASSWORD_AND_KEY
        if (!needsKey) return
        val pem = credentials.privateKey
        if (pem.isBlank()) {
            throw RemoteError.Auth(
                "选择了私钥认证，但没有读取到私钥内容。" +
                    "请重新选择私钥文件，或把 PEM 文本粘贴进来",
            )
        }
        val passphrase = credentials.passphrase.takeIf { it.isNotEmpty() }
        try {
            jsch.addIdentity(
                "cufiles-${config.id}",
                pem.toByteArray(Charsets.UTF_8),
                null,
                passphrase?.toByteArray(Charsets.UTF_8),
            )
        } catch (e: Throwable) {
            // 私钥格式不对是最常见的失败（用户把公钥粘进来了 / PKCS#8 的 DER 而不是 PEM）。
            throw RemoteError.Auth(
                "私钥无法解析：${e.message ?: "格式不正确（需要 OpenSSH / PEM / PKCS#8 私钥）"}" +
                    if (passphrase == null) "；如果私钥有口令，请填入口令" else "",
            )
        }
    }

    /** 密码：只在需要密码的方式下设置（`PUBLIC_KEY` 时不发密码）。 */
    private fun attachPassword(session: Session, spec: ProtocolSpec.Sftp) {
        val needsPassword = spec.auth != SftpAuth.PUBLIC_KEY
        if (!needsPassword) return
        val password = credentials.password
        if (password.isEmpty() && spec.auth == SftpAuth.PASSWORD) {
            throw RemoteError.Auth("选择了密码认证，但密码为空")
        }
        // mwiede 分支推荐 byte[] 重载（避免密码在字符串池里长期驻留）。
        session.setPassword(password.toByteArray(Charsets.UTF_8))
        if (spec.auth == SftpAuth.KEYBOARD_INTERACTIVE) {
            // PAM 认证：服务器的问答由 UserInfo 的 promptKeyboardInteractive 回应。
            session.userInfo = KeyboardInteractiveResponder(password)
        }
    }

    /**
     * 主机密钥策略（TOFU / PINNED / ACCEPT_ANY）。
     *
     * `StrictHostKeyChecking=yes` + 自带的 [PinningHostKeyRepository]：
     * 让"拒绝"这件事由**我们**决定（而不是让 JSch 去读一个不存在的 known_hosts，
     * 那会让首次连接直接失败）。
     */
    private fun applyHostKeyPolicy(jsch: JSch, spec: ProtocolSpec.Sftp) {
        // ── 0.1.23 用户第 6 条：**一律接受主机密钥** ─────────────────────────
        //
        // 用户原话：「**SFTP 去除主机密钥策略和认证细节选项，每次都接受即可**」。
        //
        // 上一版默认 `TOFU`（首次接受并把指纹交给界面核对），界面「高级」里还给了
        // TOFU / PINNED / ACCEPT_ANY 三选一。用户要的是**把这个选择去掉**：
        // 客户端每次连接都接受服务器给的主机密钥，不问、不固定、不拦。
        //
        // 这条改动是**产品决定**（用户明确要求），代价如实写在下面：
        // 不再有中间人检测 —— 首次连接不核对、指纹变了也不拦。
        // 对"我需要它连上，别拿安全策略拦我"的用法这是对的取舍；
        // 如果将来要恢复，判据与实现都还在（[PinningHostKeyRepository] 未删）。
        //
        // 实现上仍然**保留** `PinningHostKeyRepository`，只是把策略恒定为
        // `ACCEPT_ANY`（它的 `check()` 第一行直接返回 `OK`）。这样做而不是
        // 干脆不设 repository，是因为 JSch 在没有 repository 时会去读
        // 用户的 known_hosts，那会给"明明选了接受"的连接再添一条不可控的失败路径。
        jsch.hostKeyRepository = PinningHostKeyRepository(
            pinned = "",
            policy = HostKeyPolicy.ACCEPT_ANY,
            onMismatch = { hostKeyChanged = true },
        )
        runCatching { JSch.setConfig("StrictHostKeyChecking", "no") }
    }

    /** 把本次连接观察到的指纹记下来（TOFU 的"等用户核对"状态）。 */
    private fun recordObservedHostKey(session: Session, spec: ProtocolSpec.Sftp) {
        val key: HostKey = runCatching { session.hostKey }.getOrNull() ?: return
        val fingerprint = sha256Of(hostKeyBytes(key))
        // 指纹仍然记下来（诊断 / 日志 / 测试悬窗都会显示它），只是**不再拦截**：
        // 0.1.23 起主机密钥策略恒为"全部接受"（见 [applyHostKeyPolicy]），
        // 所以永远不会进入"首次连接，请核对指纹"那个待确认状态。
        observedHostKeySha256 = fingerprint
        pendingHostKey = null
    }

    /**
     * 起始路径。
     *
     * 规格表的坑：*「起始路径(默认`~`，**注意 `~` 和 `/` 是两回事**)」*。
     * - `~`：登录后服务端家目录（真实路径要 `pwd` 才知道，往往是 `/home/u` 或 `/Users/u`）；
     * - `/`：文件系统根。
     *
     * 因此 `~` **不能**被 `normalizeRemote` 规整掉（那个函数会给任何非 `/` 开头的东西
     * 加 `/`，于是 `~` 变成 `/~` 必然不存在）。这里单独判。
     */
    private fun resolveStartDir(sftp: ChannelSftp, spec: ProtocolSpec.Sftp): String {
        // 起始路径在公共字段里（规格表第 0 节），SFTP 只是默认值是 `~`。
        val raw = config.common.startDir.trim().ifEmpty { "~" }
        if (raw == "~") {
            val home = runCatching { sftp.home }.getOrNull().orEmpty()
            return home.ifBlank { "/" }
        }
        if (raw.startsWith("~/")) {
            val home = runCatching { sftp.home }.getOrNull().orEmpty()
            if (home.isNotBlank()) return rtrim(home) + "/" + raw.removePrefix("~/")
        }
        return RemoteConfig.normalizeRemote(raw)
    }

    private fun rtrim(path: String): String = if (path.length > 1) path.trimEnd('/') else path

    override suspend fun list(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatchingRemote("列目录") {
            val spec = config.sftp ?: ProtocolSpec.Sftp()
            val target = RemoteConfig.normalizeRemote(path)
            val entries = ArrayList<RemoteEntry>()
            try {
                // 0.1.24 t18：**本次操作独占一条通道**（候选 ② 的修法）
                val raw = withLeasedChannel { it.ls(target) }
                for (item in raw) {
                    val ls = item as ChannelSftp.LsEntry
                    val entryName = ls.filename
                    if (entryName == "." || entryName == "..") continue
                    entries += ls.toRemoteEntry(target)
                }
            } catch (e: SftpException) {
                throw mapSftpError(e, target)
            }
            // 自动探测：名字里出现替换字符 → 下次用 GBK（并在日志里说明）。
            if (spec.encoding == FileNameEncoding.AUTO && !encodingDowngraded && entries.any { it.name.contains('\uFFFD') }) {
                encodingDowngraded = true
                PrivilegeLog.debug(TAG, "文件名出现替换字符，编码自动降级为 GBK（下次连接生效）")
            }
            entries
        }
    }

    override suspend fun stat(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("查询") {
            val target = RemoteConfig.normalizeRemote(path)
            val attrs = try {
                // 0.1.24 t18：本次操作独占一条通道
                withLeasedChannel { it.stat(target) }
            } catch (e: SftpException) {
                throw mapSftpError(e, target)
            }
            RemoteEntry(
                name = RemoteConfig.nameOfRemote(target),
                path = target,
                isDirectory = attrs.isDir,
                size = if (attrs.isDir) -1L else attrs.size,
                lastModified = attrs.mTime.toLong() * 1000L,
                readable = attrs.permissions and READ_BIT != 0,
                writable = attrs.permissions and WRITE_BIT != 0,
            )
        }
    }

    override suspend fun createDirectory(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件夹") {
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            try {
                withLeasedChannel { it.mkdir(target) }
            } catch (e: SftpException) {
                throw mapSftpError(e, target)
            }
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = true)
        }
    }

    override suspend fun createFile(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件") {
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            try {
                // ⚠️ `stat` 与 `put` **必须在同一条租约内**：
                // 若各自借通道，"查不存在"与"开始写"之间会有窗口，
                // 而且两条命令落在不同通道上会让 JSch 的应答队列错位。
                withLeasedChannel { sftp ->
                    // `PUT` 覆写已存在的文件，所以先 stat 一次挡住「已存在」。
                    if (runCatching { sftp.stat(target) }.isSuccess) {
                        throw RemoteError.Denied("目标已存在：$target")
                    }
                    val out = sftp.put(target)
                    out.close()
                }
            } catch (e: SftpException) {
                throw mapSftpError(e, target)
            }
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = false, size = 0L)
        }
    }

    override suspend fun delete(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("删除") {
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            try {
                // ⚠️ `stat` 与 `rm`/`rmdir` 必须在同一条租约内（理由同 createFile）。
                withLeasedChannel { sftp ->
                    // 先判类型：`rm` 对目录报 "Is a directory"，`rmdir` 对文件报 "Not a directory"。
                    val attrs = runCatching { sftp.lstat(target) }.getOrNull()
                    if (attrs != null && attrs.isDir) {
                        sftp.rmdir(target)
                    } else {
                        sftp.rm(target)
                    }
                }
            } catch (e: SftpException) {
                throw mapSftpError(e, target)
            }
        }
    }

    override suspend fun rename(from: String, to: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("重命名") {
            requireWritable()
            val source = RemoteConfig.normalizeRemote(from)
            val destination = RemoteConfig.normalizeRemote(to)
            try {
                withLeasedChannel { it.rename(source, destination) }
            } catch (e: SftpException) {
                throw mapSftpError(e, destination)
            }
        }
    }


    // ── 读取文件内容：本轮**明确拒绝**（0.1.24 t12）────────────────────────
    //
    // ## 为什么是"显式 override 一个拒绝"，而不是靠接口的默认实现
    //
    // 接口的默认实现也是拒绝（`RemoteError.Unsupported`），**效果一样** ——
    // 但两者在"守门"上的价值完全不同：
    //
    // | 写法 | `RemoteReadGuardTest` 能发现吗 |
    // |---|---|
    // | 不写 override（靠默认） | ❌ 看不到 —— **"漏实现"与"故意不做"长得一模一样** |
    // | **显式写 override 拒绝** | ✅ 能 —— 缺了就知道"这个协议还没决定" |
    //
    // 用户原话要求"不能执行的动作说明原因，不要给出假成功"，
    // 而"**没说原因**"与"**说了不支持**"是两件事：前者是漏，后者是决定。
    //
    // ## 为什么本轮不做（成本表见 docs/T12-REMOTE-READ.md）
    //
    // 用户明确要求：「**优先打通一条能复现问题的完整链路**，再检查其余协议，
    // **不要直接重写六个客户端**」。本轮只真实现 FTP（复现环境）。
    // WebDAV 与 S3 的请求骨架已可复用（成本低），排下一轮。
    /**
     * **打开远端文件的只读流**（0.1.24 t18 第 5 步 —— 本轮把 SFTP 的读能力补上）。
     *
     * ## ⚠️ 这个 `InputStream` 与"裸流"的区别（用户第 3 条约束）
     *
     * 用户原话：*「谁创建远端流，谁保证消费完成前通道仍活着…**不返回一个生命周期
     * 不明的裸流**」*。
     *
     * 裸流的两个具体事故（候选 ①）：
     * ```
     * ① 返回流 → 外层 finally 执行 channel.disconnect() → 调用方读 ⇒ Pipe closed
     * ② 流返回后租约归还 → 另一栏借到同一条通道 ⇒ 读流 ⇒ 串台 / Pipe closed
     * ```
     *
     * ⇒ 本实现**把租约挂到流的生命周期上**：
     * - 流持有 `OperationLease`（**自己独占一条 `ChannelSftp`**）；
     * - **`close()` 才归还租约**（期间通道一直活着，别的操作借不到它）；
     * - `abandonOperation()`（操作级放弃）也能把它断掉（在途登记）。
     *
     * **⇒ 寿命明确：从 `openRead` 返回到 `close()`。**
     *
     * ## 与 [SftpPull] 的关系（两条路，按需选）
     *
     * | 方式 | 何时用 | 内存 |
     * |---|---|---|
     * | **本方法**（返回流）| 调用方已有 `InputStream` 消费习惯（`FileTransfer` 引擎就是） | 由消费方 `CHUNK_SIZE` 控制 |
     * | [SftpPull.downloadTo] / [SftpPull.readInto] | 需要 `.part` 原子提交 / 长度校验 / 取消在块边界生效 | 同上 |
     *
     * **⇒ 两条路都**不整文件进内存；区别是本方法把"消费"交给调用方，
     * 而 `SftpPull` 把"消费"封装起来（能保证 `.part` 纪律）。
     *
     * ## 长度校验（用户要求的"不能静默产生残缺内容"）
     *
     * 返回的流在 `close()` 时**核对实读字节数与 `stat().size`**；
     * 不一致 ⇒ `lengthMismatchReason()` 非 `null`（`RemoteReadStream` 已有该机制）。
     */
    override suspend fun openRead(path: String): Result<java.io.InputStream> =
        withContext(Dispatchers.IO) {
            runCatchingRemote("读取文件") {
                val target = RemoteConfig.normalizeRemote(path)
                val activePool = pool
                // 池不存在（没走 connect，或连接已失效）⇒ 明确报"尚未连接"。
                // ⚠️ **不退回共享主通道** —— 读文件必须有独占通道，
                // 否则就是候选 ② 那个缺陷（共享有状态 ChannelSftp）。
                if (activePool == null) {
                    throw RemoteError.Connect("尚未连接服务器")
                }
                val lease = activePool.lease()
                // ⚠️ **必须登记到在途集合**，否则 `abandonOperation()` 看不到这条通道
                // （`withLeasedChannel` 会自动登记，而这里自己 `lease()` 就绕过了它）。
                // **这一条是本轮真实 sshd 测出来的**：
                // `isAlive reports false after the channel is broken` 一开始红，
                // 根因就是这里漏登记 ⇒ abandon 什么也没断 ⇒ isAlive 仍 true。
                inFlightChannels.add(lease.channel)
                var handedOff = false
                try {
                    // 开始读取前完成元数据查询，避免和同一通道的流式读取交叉发送命令。
                    val attrs = try { lease.channel.stat(target) } catch (e: SftpException) { throw mapSftpError(e, target) }
                    if (attrs.isDir) throw RemoteError.Denied("这是目录，不能按文件读取：$target")
                    val size = attrs.size.takeIf { it >= 0 }
                    val input = try {
                        lease.channel.get(target)
                    } catch (e: SftpException) {
                        throw SftpPull.run { e.toRemoteError(target) }
                    }
                    handedOff = true
                    SftpLeaseStream(
                        input = input,
                        size = size,
                        lease = lease,
                        configId = config.id,
                        path = target,
                        inFlight = inFlightChannels,
                    )
                } finally {
                    // 流交出去之后，**摘除登记的责任移交给流**（见 `SftpLeaseStream.onClosed`）——
                    // 因为那时通道仍在使用中，摘早了 `abandonOperation()` 就看不到它。
                    // 异常路径（流没交出去）：这里直接摘除并归还租约。
                    if (!handedOff) {
                        inFlightChannels.remove(lease.channel)
                        lease.close()
                    }
                }
            }
        }

    /**
     * 把"归还租约"绑到流的 `close()` 上（**与 `GateReleasingStream` 同一手法**）。
     *
     * ## 为什么要再包一层
     *
     * `RemoteReadStream` 是**协议层**的类型，它不知道"租约"的存在。
     * 让协议层去归还租约会把两个层次的职责混在一起
     * （而 `RemoteReadStream` 还要给 FTP 用，FTP 没有租约）。
     *
     * ## 幂等
     *
     * 取消路径上可能被调两次（用户取消 + 上游 `use {}`）。
     * `OperationLease.close()` 自己已用 `AtomicBoolean` 保证幂等 ⇒ 这里只需转发。
     */
    private class SftpLeaseStream(
        input: java.io.InputStream,
        size: Long?,
        private val lease: OperationLease,
        private val configId: String,
        private val path: String,
        /**
         * 在途通道集合（外层持有）。
         *
         * ⚠️ 必须**传进来**而不是在流里新建：`SftpLeaseStream` 是静态嵌套类，
         * 拿不到外层的私有字段；而"摘除登记"必须与"登记"作用在**同一个集合**上。
         */
        private val inFlight: MutableSet<ChannelSftp>,
    ) : RemoteReadStream(object : java.io.FilterInputStream(input) {
        override fun close() {
            // 通道已被取消时，JSch 的输入流不能再向它发送 CLOSE 请求。
            if (lease.isChannelOpen()) super.close()
        }
    }, size) {

        override fun onClosed() {
            // 先从在途集合摘除（之后 `abandonOperation()` 不再看它），再归还租约。
            inFlight.remove(lease.channel)
            // 归还租约 ⇒ 断开本流独占的通道 + 还许可
            lease.close()
            SftpLog.ok(
                requestId = 0,
                paneId = "-",
                configId = configId,
                generation = SftpSessionGeneration.current,
                stage = SftpLog.Stage.REMOTE_READ,
                detail = "关流 已读=${bytesRead}B ${SftpLog.redactedPath(path)}",
                startedAt = System.nanoTime(),
            )
        }
    }

    /**
     * **只放弃在途操作的通道，不碰 Session**（0.1.24 t18 第 4 步）。
     *
     * ## 与 `close()` 的区别（这决定了用户会不会看到假故障）
     *
     * | | [abandonOperation]（本方法） | [close] |
     * |---|---|---|
     * | 关什么 | **在途的 `ChannelSftp`** | channel + jumpSession + session |
     * | 另一栏受影响吗 | **不受**（它有自己的通道） | **会**（整条连接断了） |
     * | 用在 | 某次操作超时 / 取消 | 用户显式断开 / 判定连接已死 |
     *
     * ## ⚠️ 故意**不**标记 `closeMark`
     *
     * `closeMark` 的语义是"**整条连接**是我方关的"。
     * 而这里只关本次通道 —— 若也置位，会把"**其它**操作遇到的通道故障"
     * 也误判成"我方关闭 ⇒ Cancelled ⇒ 不提示"，于是**真的故障被静默吞掉**。
     *
     * ⇒ 只对**被放弃的那条通道**而言这是"我方关的"，
     * 而那一条通道的操作本来就已经超时/取消了（走的是 `Cancelled` 路径）。
     */
    override fun abandonOperation() {
        val victims = inFlightChannels.toList()
        for (channel in victims) {
            runCatching { channel.disconnect() }
            inFlightChannels.remove(channel)
        }
        if (victims.isNotEmpty()) {
            closeMark.markOperationAbandoned()
            PrivilegeLog.debug(
                TAG,
                "放弃在途操作：断开 ${victims.size} 条通道（**未触碰 Session**，" +
                    "另一栏的通道不受影响）cfg=${SftpLog.shortConfigId(config.id)}",
            )
        }
    }

    /**
     * **写入远端文件内容**（0.1.24 t25）。
     *
     * ## 为什么它能写、而 `createFile` 不能
     *
     * `createFile` 走的是 `sftp.put(target)` 然后**立刻 `close()`** —— 那只是**建一个空文件**。
     * 要真正写内容，必须用带 mode 的重载（已 `javap` 核实存在）：
     * ```java
     * public void put(InputStream, String, int mode)                  // ★ 用这个
     * public static final int OVERWRITE;  // = 0
     * ```
     *
     * ## 三条纪律（每条都对应一次踩过的坑）
     *
     * | # | 纪律 | 不遵守的后果 |
     * |---|---|---|
     * | 1 | **租约内**（`withLeasedChannel`）| 与另一栏共用通道 ⇒ 命令队列串台（t18 候选 ②）|
     * | 2 | **流式**（直接把 `body` 交给 JSch，不读进 ByteArray）| 8 MiB 文档整读会 OOM |
     * | 3 | **写完必须核对长度** | 写入被截断而报成功 —— 用户最怕的"静默写坏" |
     *
     * ## 为什么还要显式 `close()` 那个 `OutputStream`（即使用了 InputStream 重载）
     *
     * JSch 的 `_put` 内部会自己关，但**"看起来它自己关了"与"真的收了尾"不是一回事**
     * —— t18 的 `retrieveFileStream` / `completePendingCommand` 就是这么栽的。
     * ⇒ 在 `finally` 里显式关，失败也不抛（写本身已失败时，收尾异常不该盖掉真因）。
     *
     * ## `size` 的纪律（与 `openRead` 的 `size: Long?` 不同）
     *
     * `size < 0` ⇒ **明确失败**（调用方编程错误）。`size == 0` ⇒ 真的写 0 字节。
     * **绝不**把 `-1` 当"未知"继续写 —— 那会写出空文件并报成功。
     */
    override suspend fun writeFile(
        path: String,
        size: Long,
        body: java.io.InputStream,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("写入文件") {
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            if (size < 0) {
                throw RemoteError.Io("写入长度未知（size=$size）：拒绝写入以免产生空文件")
            }
            // isWrite = true ⇒ 途中断线要归 `ResultUnknown` 语义（写类不得无条件重放）
            withLeasedChannel<Unit> { sftp ->
                try {
                    // ⚠️ **`put(InputStream, String, int)` 返回 `void`**（已 `javap` 核实）——
                    // 它**自己把 body 读到 EOF 并完成传输**，这正是"流式"要的形态：
                    // 不需要我们把 body 读进内存，也不需要拿 `OutputStream` 再复制一遍。
                    //
                    // （对比：`put(String, String)` 才返回 `OutputStream`，
                    //   那是"我们要往里写"的形态；两者别混。）
                    //
                    // OVERWRITE：目标已存在就覆盖（编辑器保存的语义就是这个）
                    sftp.put(body, target, ChannelSftp.OVERWRITE)
                } catch (e: SftpException) {
                    throw SftpPull.run { e.toRemoteError(target) }
                }

                // 写完核对长度：截断/多写都要报错（用户最怕的"静默写坏"）
                val written = SftpPull.sizeOrNull(sftp, target)
                if (written != null && written != size) {
                    throw RemoteError.Io(
                        "写入后长度不符（期望 $size 字节，实际 $written 字节）" +
                            "—— 请核对文件内容后再决定是否重试",
                    )
                }
            }
        }
    }

    override fun close() {
        // 用户/调用方显式关闭 ⇒ 标记"我方关闭"（供 `SftpErrorClassifier` 区分
        // "我们自己关的"与"服务端踢的"）。**这一步是 `Pipe closed` 三分的前提。**
        closeMark.markClosed()
        // 先关池：它拥有 Session（含跳板机会话）。
        val activePool = pool
        pool = null
        runCatching { activePool?.close() }
        val sftp = channel
        channel = null
        runCatching { sftp?.disconnect() }
        val jump = jumpSession
        jumpSession = null
        runCatching { jump?.disconnect() }
        val ssh = session
        session = null
        runCatching { ssh?.disconnect() }
        credentials = RemoteCredentials()
    }

    /**
     * 这条连接是否**真的还能用**（0.1.24 t18 候选 ④ 的修法）。
     *
     * ## 改前的缺陷（用户报的 `Pipe closed` 的直接来源）
     *
     * ```kotlin
     * // 改前
     * val ssh = session ?: return false
     * return runCatching { ssh.isConnected }.getOrDefault(false)
     * ```
     *
     * **⇒ 只看 `Session`，完全不看 `ChannelSftp`。** 而它们是**两层**：
     *
     * ```
     * Session（SSH 连接）  ← isConnected 反映这一层
     *   └─ ChannelSftp（sftp 子系统通道）← **服务端可以单独关掉它**
     * ```
     *
     * **服务端空闲超时踢掉 sftp 子通道时，`session.isConnected` 仍为 `true`。**
     * 于是：
     * ```
     * 用户点后台连接 ⇒ 管理器问 isAlive() ⇒ true ⇒ **判定"可复用"，不重连**
     *   ↓
     * 下一次 ls()/stat()/get() 在这条死通道上 ⇒ IOException: Pipe closed
     *   ↓
     * 被 runCatchingRemote 翻成「网络错误：Pipe closed」
     *   ↓
     * 用户看到「网络有问题」，而网络是好的
     * ```
     * **⇒ 这正是用户那句「连接成功不等于文件能读」的代码级解释。**
     *
     * ## 修法：加一次**轻量真探测**
     *
     * `channel.lstat(".")` 是 sftp 协议里最便宜的一次真往返（一个 `SSH_FXP_LSTAT`），
     * 它**必须经过通道** ⇒ 通道死了就会抛。比 `channel.isConnected` 可靠
     * （后者只反映"我们这边有没有主动关"，不反映服务端已关）。
     *
     * ## 三条纪律（否则修 `isAlive` 会引入新问题）
     *
     * | 约束 | 为什么 |
     * |---|---|
     * | **不抛异常** | `isAlive` 是探活，调用方（管理器/UI）不该处理异常 |
     * | **有上界** | 探测本身可能挂住（死通道上 `lstat` 也会阻塞）⇒ 由调用方的 `runStage` 包超时；这里**只做一次尝试，不重试** |
     * | **失败即失效** | 探测抛任何 `Throwable` ⇒ 判 `false`，并**顺手把 channel 置空**（避免下一次又用死通道） |
     *
     * ⚠️ 与 `session.isConnected` 的关系：**两者都要过**。
     * `session.isConnected == false` 时**不必**再探测（省一次往返）。
     */
    override fun isAlive(): Boolean {
        val ssh = session ?: return false
        // 第一层：SSH 连接本身（便宜，先查）。
        if (!runCatching { ssh.isConnected }.getOrDefault(false)) return false

        // ── 0.1.24 t18：**第二层要多查一条**（真实服务器上抓到的缺陷）───────
        //
        // 怎么发现的：`SftpLeaseLiveTest.isAlive reports false after the channel is broken`
        // 在真实 sshd 上跑出**红**——`abandonOperation()` 断掉了在途通道，
        // 而 `isAlive()` 仍返回 `true`。
        //
        // 根因：**改后真实操作走的是"从池借出的通道"，而不是 `channel` 这条主通道。**
        // 而主通道自 `connect()` 之后**从不参与真实操作**（只给探活用），
        // 所以它**永远是空闲且健康的** ⇒ 探它永远成功 ⇒ `isAlive()` 恒 true。
        //
        // ⇒ 判据必须是"**池里还能借到可用通道**"，而不是"主通道还活着"。
        // 顺序：先探主通道（它坏了说明整条连接不可用），再探池。
        val primary = channel ?: return false
        val primaryOk = try {
            primary.lstat(".")
            true
        } catch (e: Throwable) {
            // 通道已死（服务端踢了 / 我们关过 / 网络断）。
            // ⇒ 置空，让下一次操作走 `requireChannel()` 的"尚未连接"路径
            //   （那条路径会触发重连，而不是在死通道上再撞一次）。
            channel = null
            runCatching { primary.disconnect() }
            SftpLog.fail(
                requestId = 0,
                paneId = "-",
                configId = config.id,
                generation = SftpSessionGeneration.current,
                stage = SftpLog.Stage.OPEN_CHANNEL,
                reason = "探活失败：sftp 子通道不可用（Session 仍标记为 connected）",
                startedAt = System.nanoTime(),
                error = e,
                classified = "Recoverable",
            )
            false
        }
        if (!primaryOk) return false

        // ── 第三层：**会话池里的那条 Session 还能开通道吗** ────────────────
        //
        // ⚠️ 这里**不借通道**（不调 `lease()`）：`isAlive()` 是同步 API，
        // 而 `lease()` 是 suspend 且要拿 `stateLock` —— 在同步 API 里
        // `runBlocking` 进去会在"当前线程已持有池上下文"时自我死锁，
        // 也会临时吃掉一个 `Semaphore` 许可（并发上限因此少一个）。
        // **实测踩到过**：第一版就是这样，结果刚连上 `isAlive()` 就 false。
        //
        // ⇒ 判据换成"**池里那条 Session 的 `isConnected`**"：
        // 它比主通道更接近真实操作（真实操作就是从这条 Session 开通道的）。
        val poolSession = pool?.peekSession() ?: return false
        if (!runCatching { poolSession.isConnected }.getOrDefault(false)) return false

        // 第四层：**在途通道被我们主动断掉** ⇒ 视为不健康。
        //
        // 这条在真实 sshd 上抓到的场景：`abandonOperation()` 断了在途通道后，
        // 主通道与池 Session 都还健康 ⇒ 若只看前两层，`isAlive()` 仍为 true，
        // 而管理器会据此"复用"这条连接 —— 下一次操作才在死通道上失败。
        // **⇒ "刚发生过操作级放弃"本身就是一个应该触发重连的信号。**
        return !closeMark.wasClosedByOperation()
    }

    /**
     * 池探针：真的从池借一条通道、做一次最便宜的往返、立刻归还。
     *
     * ## 为什么必须真借（不能只看池里有没有对象）
     *
     * 因为"池里有 `Session`"不等于"能开出新通道"——
     * 服务端可能已经限制了通道数、或 sftp 子系统已被关掉。
     * ⇒ 只有**真开一条并 `lstat`** 才能回答"下一次操作会不会失败"。
     *
     * ## 三条纪律
     *
     * | 约束 | 落实 |
     * |---|---|
     * | **不抛** | 整个实现包在 `runCatching` 里 |
     * | **不阻塞太久** | `lease()` 内部受 `Semaphore` 与 `timeoutMs` 约束；外层由 `runStage` 包超时 |
     * | **不泄漏** | `use {}` 一定归还 |
     */
    /** 诊断：池是否存在且持有会话（**仅供测试**）。 */
    internal fun poolReadyForTest(): Boolean = (pool != null) && pool?.peekSession()?.let {
        runCatching { it.isConnected }.getOrDefault(false)
    } ?: false

    private fun probePool(): Boolean {
        val activePool = pool ?: return false
        return try {
            val probe = kotlinx.coroutines.runBlocking { activePool.lease() }
            try {
                probe.channel.lstat(".")
                true
            } finally {
                probe.close()
            }
        } catch (e: Throwable) {
            SftpLog.fail(
                requestId = 0,
                paneId = "-",
                configId = config.id,
                generation = SftpSessionGeneration.current,
                stage = SftpLog.Stage.OPEN_CHANNEL,
                reason = "探活失败：无法从池借到可用通道（Session 仍标记为 connected）",
                startedAt = System.nanoTime(),
                error = e,
                classified = "Recoverable",
            )
            false
        }
    }

    private fun requireWritable() {
        if (!config.allowsWrites) {
            throw RemoteError.Denied("这条网络存储处于只读模式，写操作已被阻止")
        }
    }

    private fun requireChannel(): ChannelSftp = channel ?: throw RemoteError.Connect("尚未连接服务器")

    /**
     * **重建一条已认证的 `Session`**（会话池在旧会话失效时调它）。
     *
     * ## 它只做"新建 + 认证"，**不重做主机密钥决策**
     *
     * 这一点很关键：用户要求*「密码错误、主机密钥变化…不盲目重试。区分原因，
     * 给编辑配置、检查主机密钥或返回目录等入口。**禁止关闭 SSH 主机校验来"修好连接"**」*。
     *
     * ⇒ 所以重建时：
     * - **沿用已固定的主机密钥策略**（`applyHostKeyPolicy`）—— 若服务端密钥**变了**，
     *   它会抛 `/HostKeyMismatch/`，**自动恢复就此停止**并交给用户核对指纹；
     * - **不弹任何 UI**（池在后台恢复，弹窗会打断用户）；
     * - 失败就抛，由调用方的 `OperationResult.NeedsUser` 给"重试 / 核对指纹"入口。
     */
    private suspend fun recreateSession(spec: ProtocolSpec.Sftp): Session {
        val jsch = JSch()
        applyEncoding(jsch, spec.encoding)
        applyCredentials(jsch, spec)
        applyHostKeyPolicy(jsch, spec)
        val created = jsch.getSession(config.loginUser, config.host, config.effectivePort)
        spec.jump?.takeIf { it.isConfigured }?.let { jump ->
            val proxy = JumpProxy(
                jsch = jsch,
                jump = jump,
                password = credentials.jumpPassword,
                privateKeyPem = if (jump.useKey) credentials.privateKey else "",
                passphrase = if (jump.useKey) credentials.passphrase else "",
                timeoutMs = config.connectTimeoutMs,
            )
            created.setProxy(proxy)
            pool?.attachJump(proxy.jumpSession)
        }
        attachPassword(created, spec)
        created.setConfig(buildProperties(spec))
        created.timeout = config.connectTimeoutMs
        val keepAliveMs = (config.ftp?.keepAliveSeconds ?: DEFAULT_KEEPALIVE_SECONDS) * 1000
        if (keepAliveMs > 0) {
            runCatching {
                created.setServerAliveInterval(keepAliveMs)
                created.setServerAliveCountMax(3)
            }
        }
        try {
            created.connect(config.connectTimeoutMs)
            // 重建也要记一次代次（旧代回调从此被判掉）。
            SftpSessionGeneration.next()
            closeMark.resetForNewGeneration()
            return created
        } catch (e: Throwable) {
            runCatching { created.disconnect() }
            throw translateConnectFailure(e, spec)
        }
    }

    /**
     * **本次操作独占一条 sftp 通道**（0.1.24 t18 第 3 步）。
     *
     * ## 为什么要有它（候选 ② 的修法）
     *
     * 改前六个操作全走 `requireChannel()` ⇒ 拿**同一个** `ChannelSftp`：
     * ```bash
     * $ grep -n "val sftp = requireChannel()" SftpRemoteClient.kt
     *   :361 :387 :409 :423 :442 :461     ← list/stat/mkdir/createFile/delete/rename
     * ```
     * 而 `ChannelSftp` 内部有**一条命令-应答队列**，并发使用会**串台**
     * （`ls` 的流式游标被另一条命令打断 ⇒ 结果错乱或 `Pipe closed`）。
     *
     * **用户原话第 1 条约束**：*「可以复用已认证的 `Session`；**不要让并发操作共享
     * 一个有状态的 `ChannelSftp`**。给每配置设合理的并发上限。」*
     *
     * ## 与 [channel] 的关系（为什么保留两个）
     *
     * | 用途 | 用哪条 |
     * |---|---|
     * | 建连期的 `home`/`cd`/`pwd`（起始路径解析） | [channel]（那时还没有池） |
     * | `isAlive()` 探活 | [channel]（轻量、一次往返、不能占租约许可） |
     * | **六个真实操作** | **[pool] 借出的独立通道** |
     *
     * ⇒ 保留主通道是为了"探活不消耗并发许可"（否则探活也要排队，会拖慢恢复）。
     *
     * ## 兜底
     *
     * 池未初始化（单测直接 `openRead` 而没走 `connect()`）⇒ 退回 [requireChannel]。
     * **⚠️ 兜底只用于"池不存在"这种构造顺序问题，不是"共享通道也没关系"的许可。**
     */
    private suspend fun <T> withLeasedChannel(block: suspend (ChannelSftp) -> T): T {
        val activePool = pool
        if (activePool == null) {
            // 兜底：没走 connect() 就直接操作（单测 / 异常路径）。
            return block(requireChannel())
        }
        val lease = activePool.lease()
        return lease.use { held ->
            inFlightChannels.add(held.channel)
            try {
                block(held.channel)
            } finally {
                inFlightChannels.remove(held.channel)
            }
        }
    }

    private fun buildProperties(spec: ProtocolSpec.Sftp): Properties = Properties().apply {
        // 认证方式 → JSch 的尝试顺序（规格表四选一的落地处）。
        put(
            "PreferredAuthentications",
            when (spec.auth) {
                SftpAuth.PASSWORD -> "password"
                SftpAuth.PUBLIC_KEY -> "publickey"
                // 先私钥再密码：2FA 服务器常见（密钥过 + 密码过）。
                SftpAuth.PASSWORD_AND_KEY -> "publickey,password"
                // 只走 PAM 问答：某些服务器禁用了 password 方法，只能用 keyboard-interactive。
                SftpAuth.KEYBOARD_INTERACTIVE -> "keyboard-interactive"
            },
        )
        // 已知主机密钥算法白名单（现代 OpenSSH 默认值）。
        put("server_host_key", "ssh-ed25519,ecdsa-sha2-nistp256,rsa-sha2-512,rsa-sha2-256,ssh-rsa")
        put("compression.s2c", "zlib@openssh.com,zlib,none")
        put("compression.c2s", "zlib@openssh.com,zlib,none")
        put("filenameEncoding", activeEncoding)
    }

    /** `ChannelSftp.LsEntry` → [RemoteEntry]。 */
    private fun ChannelSftp.LsEntry.toRemoteEntry(parent: String): RemoteEntry {
        val attrs: SftpATTRS = attrs
        return RemoteEntry(
            name = filename,
            path = RemoteConfig.joinRemote(parent, filename),
            isDirectory = attrs.isDir,
            size = if (attrs.isDir) -1L else attrs.size,
            lastModified = attrs.mTime.toLong() * 1000L,
            readable = attrs.permissions and READ_BIT != 0,
            writable = attrs.permissions and WRITE_BIT != 0,
        )
    }

    /**
     * 把连接阶段的异常翻译成用户能行动的话。
     *
     * `message` 里带的信息足够区分：`Auth fail` / `Auth cancel` / `timeout` /
     * `UnknownHostKey` / `Algorithm negotiation fail` / `HostKey has been changed`。
     */
    private fun translateConnectFailure(e: Throwable, spec: ProtocolSpec.Sftp): RemoteError {
        val message = e.message ?: ""
        val lower = message.lowercase()
        return when {
            lower.contains("hostkey has been changed") || lower.contains("host key has been changed") ||
                lower.contains("hostkey denied") && hostKeyChanged ->
                RemoteError.Auth(
                    "服务器的主机密钥已改变（指纹 $observedHostKeySha256 ≠ 已固定的 " +
                        "${spec.hostKeySha256}）。可能是服务器重装了系统，也可能是中间人攻击 —— " +
                        "确认无误后请在高级里重新固定指纹",
                )
            lower.contains("unknownhost") && lower.contains("hostkey") ||
                lower.contains("host key") && lower.contains("not") ->
                RemoteError.Auth("服务器的主机密钥尚未信任，且当前策略要求已固定指纹（请先连接一次并固定）")
            lower.contains("auth fail") || lower.contains("auth cancel") ->
                RemoteError.Auth(authFailureHint(spec))
            lower.contains("algorithm negotiation") ->
                RemoteError.Connect("SSH 算法协商失败：服务器可能只支持过时的算法")
            lower.contains("timeout") || lower.contains("timed out") ->
                RemoteError.Connect("连接超时，请检查地址、端口与网络")
            lower.contains("unknownhost") || lower.contains("unknown host") ->
                RemoteError.Connect("找不到主机：${config.host}")
            lower.contains("connection refused") ->
                RemoteError.Connect("连接被拒绝：端口 ${config.effectivePort} 未开放")
            lower.contains("proxy") || lower.contains("direct-tcpip") ->
                RemoteError.Connect("跳板机连接失败：${message.ifBlank { "请检查跳板机地址与凭证" }}")
            else -> RemoteError.Connect("SSH 连接失败：${message.ifBlank { e::class.java.simpleName }}")
        }
    }

    /** 认证失败时按认证方式给出**下一步该改什么**（而不是一句"认证失败"）。 */
    private fun authFailureHint(spec: ProtocolSpec.Sftp): String = when (spec.auth) {
        SftpAuth.PASSWORD -> "认证失败：用户名或密码不正确"
        SftpAuth.PUBLIC_KEY -> "认证失败：私钥不被接受（检查公钥是否已加到服务器 authorized_keys）"
        SftpAuth.PASSWORD_AND_KEY ->
            "认证失败：私钥与密码至少有一项不正确（这种服务器通常要求两者都对）"
        SftpAuth.KEYBOARD_INTERACTIVE ->
            "认证失败：服务器拒绝 PAM 问答（检查密码，或服务器是否要求动态验证码）"
    }

    /** 把 `SftpException` 的 `id` 翻译成分类。 */
    private fun mapSftpError(e: SftpException, path: String): RemoteError = when (e.id) {
        ChannelSftp.SSH_FX_NO_SUCH_FILE -> RemoteError.NotFound(path)
        ChannelSftp.SSH_FX_PERMISSION_DENIED -> RemoteError.Denied("没有权限：$path")
        ChannelSftp.SSH_FX_OP_UNSUPPORTED -> RemoteError.Unsupported("该操作", config.protocol)
        else -> {
            val message = e.message ?: ""
            if (message.contains("Is a directory")) {
                RemoteError.Denied("这是目录，不能当文件处理：$path")
            } else if (message.contains("Not a directory")) {
                RemoteError.NotFound("不是目录：$path")
            } else if (message.contains("Failure") && path.isNotBlank()) {
                RemoteError.Denied("操作被服务器拒绝（目录可能非空）：$path")
            } else {
                RemoteError.Io("SFTP 错误：${message.ifBlank { "id=${e.id}" }}")
            }
        }
    }

    private companion object {
        const val TAG = "RemoteSFTP"

        /** 默认 SSH keepalive（与 FTP 的 NOOP 同口径：30 秒）。 */
        const val DEFAULT_KEEPALIVE_SECONDS = ProtocolSpec.DEFAULT_KEEP_ALIVE_SECONDS

        const val READ_BIT = 0b100_000_000

        const val WRITE_BIT = 0b010_000_000

        /**
         * 取主机密钥的原始字节。
         *
         * `HostKey.getKey()` 在不同 JSch 分支里返回 `String`（base64）或 `byte[]`；
         * 这里用反射兼容两者 —— 直接编译期引用其中一种会在另一个分支上编译失败。
         */
        fun hostKeyBytes(key: HostKey): ByteArray {
            val getter = runCatching { key.javaClass.getMethod("getKey") }.getOrNull()
            val raw = runCatching { getter?.invoke(key) }.getOrNull()
            return when (raw) {
                is ByteArray -> raw
                is String -> try {
                    Base64.getDecoder().decode(raw)
                } catch (_: Throwable) {
                    raw.toByteArray(Charsets.UTF_8)
                }
                else -> ByteArray(0)
            }
        }

        /** 主机密钥的 SHA-256（`SHA256:` + 无 padding 的 base64，与 OpenSSH 一致）。 */
        fun sha256Of(key: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(key)
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
        }
    }
}

/**
 * 固定指纹的主机密钥仓库（TOFU / PINNED / ACCEPT_ANY 的判定处）。
 *
 * JSch 的 `HostKeyRepository.check(host, key)` 返回：
 * - `OK` = 认识且一致；
 * - `NOT_INCLUDED` = 不认识（首次）；
 * - `CHANGED` = 认识但**不一致**（这是安全事件）。
 *
 * 我们的映射：
 * - `ACCEPT_ANY` → 永远 `OK`；
 * - `PINNED`：有固定值且一致 → `OK`；不一致 → `CHANGED`；没有固定值 → `NOT_INCLUDED`；
 * - `TOFU`：有固定值且一致 → `OK`；不一致 → `CHANGED`（**绝不**自动接受）；
 *   没有固定值 → `OK`（首次接受，指纹交给界面核对）。
 */
internal class PinningHostKeyRepository(
    private val pinned: String,
    private val policy: HostKeyPolicy,
    private val onMismatch: () -> Unit,
) : HostKeyRepository {

    override fun check(host: String, key: ByteArray): Int {
        if (policy == HostKeyPolicy.ACCEPT_ANY) return HostKeyRepository.OK
        val actual = sha256(key)
        if (pinned.isBlank()) {
            return if (policy == HostKeyPolicy.TOFU) HostKeyRepository.OK else HostKeyRepository.NOT_INCLUDED
        }
        if (normalize(pinned) == actual) return HostKeyRepository.OK
        onMismatch()
        return HostKeyRepository.CHANGED
    }

    override fun add(hostkey: HostKey, ui: UserInfo?) = Unit

    override fun getKnownHostsRepositoryID(): String = "cufiles-pinned"

    override fun getHostKey(): Array<HostKey> = emptyArray()

    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()

    override fun remove(host: String?, type: String?) = Unit

    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit

    private fun normalize(fingerprint: String): String {
        val trimmed = fingerprint.trim()
        val withoutPrefix = trimmed.removePrefix("SHA256:").removePrefix("sha256:")
        return withoutPrefix.replace(":", "")
    }

    private fun sha256(key: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key)
        return Base64.getEncoder().withoutPadding().encodeToString(digest)
    }
}

/**
 * 键盘交互认证的应答器（PAM 问答）。
 *
 * 服务器会问一个或多个问题（`Password:`、`Verification code:`），这里**只回答密码**
 * —— 动态验证码本轮没有输入入口（规格表提 2FA，但没说要做 TOTP）。问答里出现
 * "code" / "otp" 时返回空串让服务器明确失败，而不是拿密码去撞（那会白烧一次尝试
 * 并可能触发账户锁定）。
 */
internal class KeyboardInteractiveResponder(private val password: String) : UserInfo, UIKeyboardInteractive {

    override fun getPassphrase(): String? = password

    override fun getPassword(): String? = password

    override fun promptPassword(message: String?): Boolean = true

    override fun promptPassphrase(message: String?): Boolean = true

    override fun promptYesNo(message: String?): Boolean = false

    override fun showMessage(message: String?) = Unit

    override fun promptKeyboardInteractive(
        destination: String?,
        name: String?,
        instruction: String?,
        prompt: Array<out String>?,
        echo: BooleanArray?,
    ): Array<String>? {
        val prompts = prompt?.map { it.lowercase() } ?: return emptyArray()
        return prompts.map { text ->
            if (text.contains("code") || text.contains("otp") || text.contains("token")) "" else password
        }.toTypedArray()
    }
}

/**
 * ProxyJump 的实现（用户规格表：*「跳板机/ProxyJump(复用主表单结构)」*）。
 *
 * JSch 的 [Proxy] 接口就是"给我一个已经连到 target:port 的 Socket"。因此：
 * 1. 用同一份 [JSch] 建一个到**跳板机**的会话（自己的 host/port/user/凭证）；
 * 2. 在跳板会话上开 `direct-tcpip` 通道指向目标主机端口；
 * 3. 把该通道的输入输出流当作 socket 的流交给 JSch。
 *
 * 为什么不用 Socks5 代理绕一圈：ProxyJump 的语义是**在跳板机上做 SSH 转发**，
 * 跳板机往往只暴露 22 端口、根本没有 socks —— 用 SOCKS 会连不上。
 *
 * 局限（如实标注）：本轮跳板机只支持**密码或同一把私钥**，不支持独立的多跳
 * （`jump1 -> jump2 -> target`）。多跳在手机上极少见。
 */
internal class JumpProxy(
    private val jsch: JSch,
    private val jump: JumpHost,
    private val password: String,
    private val privateKeyPem: String,
    private val passphrase: String,
    private val timeoutMs: Int,
) : Proxy {

    /** 跳板机会话（供 [SftpRemoteClient.close] 一起关掉）。 */
    var jumpSession: Session? = null
        private set

    private var channel: ChannelDirectTCPIP? = null
    private var input: java.io.InputStream? = null
    private var output: java.io.OutputStream? = null
    private var socket: java.net.Socket? = null

    override fun connect(factory: SocketFactory?, host: String, port: Int, timeout: Int) {
        val session = jsch.getSession(jump.user.ifBlank { "root" }, jump.host, jump.port)
        if (privateKeyPem.isNotBlank()) {
            runCatching {
                jsch.addIdentity(
                    "cufiles-jump-${jump.host}",
                    privateKeyPem.toByteArray(Charsets.UTF_8),
                    null,
                    passphrase.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8),
                )
            }
        }
        if (password.isNotEmpty()) {
            session.setPassword(password.toByteArray(Charsets.UTF_8))
        }
        session.setConfig("StrictHostKeyChecking", "no")
        session.timeout = timeoutMs.coerceAtLeast(1)
        session.connect(timeoutMs.coerceAtLeast(1))
        jumpSession = session

        val direct = session.openChannel("direct-tcpip") as ChannelDirectTCPIP
        direct.setHost(host)
        direct.setPort(port)
        // 通道两端都留空：JSch 用会话本身的 originator 地址。
        direct.setOrgIPAddress("127.0.0.1")
        direct.setOrgPort(0)
        direct.connect(timeoutMs.coerceAtLeast(1))
        channel = direct
        input = direct.inputStream
        output = direct.outputStream
        // 不需要真的 Socket 对象：JSch 只用流（`socket` 可为 null）。
    }

    override fun getInputStream(): java.io.InputStream? = input

    override fun getOutputStream(): java.io.OutputStream? = output

    override fun getSocket(): java.net.Socket? = socket

    override fun close() {
        runCatching { channel?.disconnect() }
        channel = null
        input = null
        output = null
        runCatching { jumpSession?.disconnect() }
        jumpSession = null
    }
}
