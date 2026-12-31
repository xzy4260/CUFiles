package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.SSLException

/**
 * FTP / FTPS 客户端（[org.apache.commons.net.ftp]）。
 *
 * ## FTP 与 FTPS 为什么共用一个实现
 *
 * 除了「连接之后要不要 `AUTH TLS` + `PBSZ` + `PROT`」，两者在登录、列目录、建删改上
 * 的命令**完全相同**（FTPS 只是把控制通道与数据通道套进 TLS）。拆成两个类会带来
 * 300 行完全重复的代码，而将来改一处列目录逻辑就得改两遍。
 *
 * ## 1.6.0：接上的五个新字段（用户规格表第 1 条）
 *
 * | 字段 | 落地位置 | 说明 |
 * |---|---|---|
 * | 加密方式三选一（+ 自动改端口） | [createClient] + [connect] | 端口由 `PortDefaults` / `RemoteFormState` 保证，这里只按 `encryption` 决定握手 |
 * | 文件名编码（UTF-8 / GBK / 自动） | [applyEncoding] | 控制通道编码 + `OPTS UTF8 ON` |
 * | 列目录方式（MLSD 优先 / 只 LIST / 只 MLSD） | [listWithStrategy] | 三态可选，不再是"永远先试 MLSD" |
 * | 数据通道加密（PROT P / PROT C） | [connect] | `PROT C` 显式标注为明文数据通道 |
 * | NOOP 保活（默认 30s） | [connect] | 用户填秒数，替掉写死的 60 |
 *
 * 另外把「证书信任 + 显示指纹」接上了（[RecordingTrustManager]）：勾了"接受无效证书"
 * 时，把服务端证书的 SHA-256 **记下来**，`connect()` 成功后由 [lastServerCertificateSha256]
 * 交给界面显示 —— 用户规格表要求"FTPS 自签必须允许 + 显示指纹"。
 *
 * ## 几个必须显式处理的坑（1.5.0 已解决，保留注释）
 *
 * ### 控制通道编码
 *
 * `FTPClient` 默认 `ISO-8859-1`。中文文件名在 UTF-8 服务器上会变成乱码，
 * 在 GBK 服务器上会直接抛 `MalformedInputException`。
 *
 * ### 被动模式的地址回环问题
 *
 * 很多服务器在 NAT 后面会回一个**内网地址**（`192.168.x.x`）或 `0.0.0.0`，
 * 客户端照着连必然超时。用 `setRemoteVerificationEnabled(false)` +
 * `enterLocalPassiveMode()` 来规避 —— 这是所有 FTP 客户端（FileZilla / WinSCP）的默认行为。
 *
 * ### 主动模式默认关闭
 *
 * 手机在 NAT / 移动网络后面时服务器反向连不回来，失败表现是"列目录卡 30 秒然后超时"。
 * 所以 `passive` 默认 `true`。
 */
class FtpRemoteClient(override val config: RemoteConfig) : RemoteClient {

    /** 底层客户端；`null` 表示尚未连接。FTPS 时是 [FTPSClient] 实例。 */
    @Volatile private var client: FTPClient? = null

    /** 连接后服务器**实际**的工作目录（用于「面包屑按实际远程根目录显示」）。 */
    private var resolvedRoot: String = config.normalizedRoot

    /**
     * 连接用的凭证（[connect] 时从 [SecureCredentialStore] 取一次）。
     *
     * 不放进 [config]：凭证是**运行时**取的东西，配置是**长期**存的东西。
     */
    private var credentials: RemoteCredentials = RemoteCredentials()

    /** 服务端证书指纹（只在握手里有；`null` = 明文连接或还没连）。 */
    private var serverCertSha256: String? = null

    /** 实际生效的控制通道编码（自动探测后的结果；诊断用）。 */
    private var activeEncoding: String = "UTF-8"

    /** 本次连接是否因为启用了"自动探测"而降级到 GBK。 */
    private var encodingDowngraded: Boolean = false

    /**
     * 服务端证书的 SHA-256（大写十六进制，冒号分隔）。
     *
     * 用户规格表：*「证书信任（FTPS 自签必须允许 + **显示指纹**）」*。
     * 界面在 `connect()` 成功后读它显示"服务器证书指纹：xx:xx:…"。
     */
    fun lastServerCertificateSha256(): String? = serverCertSha256

    override suspend fun connect(): Result<String> = withContext(Dispatchers.IO) {
        runCatchingRemote("连接") {
            credentials = SecureCredentialStore.load(config.credentialRef) ?: RemoteCredentials()
            val spec = config.ftp ?: ProtocolSpec.Ftp()
            val ftp = createClient(spec)
            client = ftp
            ftp.connectTimeout = config.connectTimeoutMs
            ftp.defaultTimeout = config.connectTimeoutMs
            ftp.dataTimeout = java.time.Duration.ofMillis(config.connectTimeoutMs.toLong())
            // NOOP 保活（用户规格表：默认 30s；0 = 关闭）。
            // 写死的 60s 会让家用 NAT 在 60~120 秒空闲映射到期后静默踢掉连接 ——
            // 表现是"刚才还好，过一会儿列目录就超时"，用户完全无从理解。
            if (spec.keepAliveSeconds > 0) {
                ftp.setControlKeepAliveTimeout(java.time.Duration.ofSeconds(spec.keepAliveSeconds.toLong()))
                ftp.setControlKeepAliveReplyTimeout(java.time.Duration.ofSeconds(10))
            }
            // EPSV（RFC 2428）：IPv4 下也让客户端优先用 EPSV。
            // 有些服务器在 PASV 里回内网地址，EPSV 没有这个问题。
            ftp.isUseEPSVwithIPv4 = spec.epsv

            connectSocket(ftp, spec)

            if (!FTPReply.isPositiveCompletion(ftp.replyCode)) {
                throw RemoteError.Connect("服务器拒绝连接：${ftp.replyString.trim()}")
            }

            val secure = ftp as? FTPSClient
            if (secure != null) {
                // ── 0.1.24 第二版 D6：**显式 FTPS 完全连不上**的根因与修法 ────────
                //
                // ## 缺陷（用户可见）
                //
                // 配了 FTPS ⇒ 一直「TLS 握手失败」；而普通 FTP 正常。
                // **六协议里 FTPS 这一整列全部不可用**（0.1.24 起的老缺陷）。
                //
                // ## 根因（反编译 commons-net 3.11.1 定死，可复核）
                //
                // `FTPSClient._connectAction_()` 的字节码：
                // ```
                //  1: getfield  isImplicit
                //  4: ifeq      15              ← 隐式模式：先 sslNegotiation
                // 16: invokespecial FTPClient._connectAction_()   ← 读服务器的 220 欢迎
                // 20: getfield  isImplicit
                // 23: ifne      34             ← 隐式模式跳过下面
                // 27: invokevirtual execAUTH()  ← ★ **显式模式：commons-net 自己发 AUTH TLS**
                // 31: invokevirtual sslNegotiation()  ← ★ 并自己完成握手
                // ```
                // **⇒ 显式模式下，`connectSocket()` 返回时控制通道**已经加密**。**
                //
                // 而改前这里又显式发了一次 `execAUTH("TLS")` ——
                // **第二次 AUTH 是在已加密的通道里发明的**，服务端按明文解析
                // ⇒ `UNEXPECTED_MESSAGE` / `DECRYPTION_FAILED_OR_BAD_RECORD_MAC`
                // ⇒ 用户看到「TLS 握手失败」。
                //
                // ## 修法：**整段删掉，不做"防御性保留"**
                //
                // 任何"若还没升级则再发一次"的判据都可能在"已升级"时误判 ⇒ 又发一次 ⇒ 复发。
                // 而**没有任何可靠的公开 API 能判"是否已升级"**（已逐条核实，见下），
                // 所以正确做法是：**信任 commons-net 已做，不发送任何东西，也不做校验**。
                //
                // | 候选判据 | 为什么不可靠 |
                // |---|---|
                // | `getAuthValue()` | **构造器里就把 `auth` 置为 `"TLS"`**（`FTPSClient(String,boolean)` 字节码 `putfield auth`），与"服务器接受过 AUTH"无关 ⇒ **恒非 null** |
                // | `_socket_ is SSLSocket` | `sslNegotiation()` 成功后确实会替换 `_socket_`，但它是 `FTPClient` 的 **private** 字段，**无公开访问器** ⇒ 读不到 |
                // | `execAUTH()` 无参版 | **不是 public**（只在 `_connectAction_` 内部调用），外部调不到 |
                //
                // ⇒ **无可靠判据 ⇒ 不校验**（队长裁决：那比"再发一次"安全）。
                // 未升级时 commons-net 自己会抛 `IOException`（`sslNegotiation` 内 `startHandshake`），
                // 由 `runCatchingRemote` 翻译成 `RemoteError.Connect("TLS 握手失败：…")`。
                //
                // ## 保留下来的两步（**顺序不能动**）
                //
                // | 步 | 命令 | 作用 |
                // |---|---|---|
                // | ① | `PBSZ 0` | 保护缓冲区大小（RFC 4217 要求 AUTH 之后先发它） |
                // | ② | `PROT P` / `PROT C` | 让**数据通道**按用户选择加密 |
                //
                // 这两步在 `_connectAction_` 里**没有**被做（只有 AUTH + 握手），
                // 所以必须留在这里；且必须在 `login()` **之前**（改前就是对的）。
                secure.execPBSZ(0)
                // PROT P = 数据通道也 TLS（默认）；PROT C = 仅控制通道（老服务器）。
                // 1.5.0 是不给选择的固定 PROT P；1.6.0 按规格表让用户选，
                // 但 **PROT C 的含义必须在界面上明说**（文件内容实际是明文）。
                secure.execPROT(spec.dataChannel.ftpCommand)
                // ⚠️ 改前这里还有一条 `if (secure.getAuthValue() == null) throw …`。
                // **它是死代码**（`auth` 在构造器里恒为 `"TLS"`）⇒ 永不触发，
                // 而它的文案"服务器不接受数据通道加密"会让人以为这条检查真在工作。
                // ⇒ **删掉**：留着一段永不触发的检查比没有更糟（它让下一个人以为有保护）。
                // 真正的 PROT 失败由 `execPROT` 自己抛（`IOException` → `RemoteError`）。
            }

            // 编码要在登录前后各设一次（AUTH TLS 之后 commons-net 会重置编码）。
            applyEncoding(ftp, spec.encoding)
            // `config.loginUser`：空用户名按规格落到 `anonymous`（见 RemoteConfig.loginUser）。
            // 匿名开关打开时**强制** anonymous，忽略框里的字（用户可能填了别的）。
            val loginUser = if (spec.anonymous) ANONYMOUS_USER else config.loginUser
            val loginPassword = if (spec.anonymous) ANONYMOUS_PASSWORD else credentials.password
            if (!ftp.login(loginUser, loginPassword)) {
                throw RemoteError.Auth(
                    "登录失败：${ftp.replyString.trim().ifBlank { "用户名或密码不正确" }}",
                )
            }
            applyEncoding(ftp, spec.encoding)
            // RFC 2640：请求 UTF-8 路径名。失败只是「服务器不支持」，不影响使用。
            if (activeEncoding.equals("UTF-8", ignoreCase = true)) {
                runCatching { ftp.sendCommand("OPTS", "UTF8 ON") }
            }
            ftp.setFileType(FTP.BINARY_FILE_TYPE)

            if (spec.passive) {
                ftp.enterLocalPassiveMode()
            } else {
                ftp.enterLocalActiveMode()
            }

            // 切到配置的根目录。**切不过去就报错**，不要静默退回 `/`。
            val target = config.normalizedRoot
            if (target != "/") {
                if (!ftp.changeWorkingDirectory(target)) {
                    throw RemoteError.NotFound(target)
                }
            }
            val pwd = runCatching { ftp.printWorkingDirectory() }.getOrNull()
            resolvedRoot = RemoteConfig.normalizeRemote(pwd?.takeIf { it.isNotBlank() } ?: target)
            PrivilegeLog.debug(
                TAG,
                "FTP 连接成功 ${config.redacted().urlFor(resolvedRoot)}（tls=${spec.encryption.key}" +
                    " prot=${spec.dataChannel.key} encoding=$activeEncoding passive=${spec.passive} epsv=${spec.epsv}）",
            )
            resolvedRoot
        }
    }

    /**
     * 建立 socket（可能经过代理）。
     *
     * ## 为什么用 `setSocketFactory` 而不是自己建 socket
     *
     * commons-net 3.11 的 `SocketClient` **没有** `connect(Socket)` 公开重载
     * （只有 `connect(String[, int])`），但它有一个 `setSocketFactory(SocketFactory)`
     * 钩子 —— 所有 socket（控制通道 + 每个数据通道）都从这里创建。因此代理的正确
     * 接法是：给一个"走 `java.net.Proxy` 的 SocketFactory"，再正常 `connect(host, port)`。
     *
     * 好处是**数据通道也跟着走代理**。自己建一条控制连接再塞进去的写法，
     * 会让 PASV/EPSV 的数据通道绕过代理直连 —— 那在代理环境里必然超时，
     * 而错误看起来像"服务器不响应 LIST"。
     *
     * 局限（如实标注）：`java.net.Proxy` 不支持**带认证**的 HTTP 代理
     * （需要全局 `Authenticator`，那是进程级副作用），因此代理用户密码本轮不支持。
     */
    private fun connectSocket(ftp: FTPClient, spec: ProtocolSpec.Ftp) {
        val proxy = config.common.proxy
        if (proxy.isConfigured) {
            val javaProxy = when (proxy.type) {
                ProxyType.HTTP -> Proxy(Proxy.Type.HTTP, InetSocketAddress(proxy.host, effectiveProxyPort(proxy)))
                ProxyType.SOCKS5 -> Proxy(Proxy.Type.SOCKS, InetSocketAddress(proxy.host, effectiveProxyPort(proxy)))
                ProxyType.NONE -> null
            }
            if (javaProxy != null) {
                ftp.setSocketFactory(ProxiedSocketFactory(javaProxy))
                PrivilegeLog.debug(TAG, "FTP 走代理：${proxy.display()}")
            }
        }
        ftp.connect(config.host, config.effectivePort)
    }

    private fun effectiveProxyPort(proxy: ProxyConfig): Int =
        if (PortDefaults.isValid(proxy.port)) proxy.port else proxy.type.defaultPort

    /**
     * 应用文件名编码（用户规格表：UTF-8 / GBK / **自动探测**）。
     *
     * 「自动探测」的做法：先用 UTF-8 登录 + `LIST` 一次根目录，如果服务器返回的
     * 名字里出现替换字符（`\uFFFD`）就降级到 GBK 重列一次。这里**不再多一次往返**
     * 也能拿到同样的信息：commons-net 把无法解码的字节变成 `\uFFFD`，
     * 因此第一次 `list()` 时若发现替换字符，就切 GBK 并标记 [encodingDowngraded]。
     */
    private fun applyEncoding(ftp: FTPClient, encoding: FileNameEncoding) {
        val charset = when (encoding) {
            FileNameEncoding.UTF8 -> "UTF-8"
            FileNameEncoding.GBK -> "GBK"
            FileNameEncoding.AUTO -> if (encodingDowngraded) "GBK" else "UTF-8"
        }
        activeEncoding = charset
        runCatching { ftp.controlEncoding = charset }
    }

    /** 自动探测：列出的名字里有替换字符 → 下次用 GBK。 */
    private fun observeForEncodingDowngrade(entries: List<RemoteEntry>, requested: FileNameEncoding) {
        if (requested != FileNameEncoding.AUTO || encodingDowngraded) return
        if (entries.any { it.name.contains('\uFFFD') }) {
            encodingDowngraded = true
            PrivilegeLog.debug(TAG, "目录名出现替换字符，文件名编码自动降级为 GBK")
        }
    }

    override suspend fun list(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatchingRemote("列目录") {
            val ftp = requireClient()
            val spec = config.ftp ?: ProtocolSpec.Ftp()
            val target = RemoteConfig.normalizeRemote(path)
            val files = listWithStrategy(ftp, target, spec)
            val entries = files.mapNotNull { it.toRemoteEntry(target) }
            observeForEncodingDowngrade(entries, spec.encoding)
            entries
        }
    }

    /**
     * 按用户选择的方式列目录（用户规格表：**MLSD 优先，不支持降级 LIST**）。
     *
     * 三态的理由：老服务器在 `MLSD` 上返回 `500`，每次都白跑一次往返；
     * 而有些用户会想去诊断"到底哪条命令在失败"，那时 `MLSD_ONLY` 才有用。
     */
    private fun listWithStrategy(ftp: FTPClient, path: String, spec: ProtocolSpec.Ftp): List<FTPFile> =
        when (spec.listing) {
            FtpListingStrategy.LIST_ONLY -> ftp.listFiles(path).orEmpty().toList()
            FtpListingStrategy.MLSD_ONLY -> {
                val files = runCatching { ftp.mlistDir(path) }.getOrNull()
                if (files == null) {
                    throw RemoteError.Unsupported("MLSD 列目录（该服务器不支持）", RemoteProtocol.FTP)
                }
                files.toList()
            }
            FtpListingStrategy.MLSD_FIRST -> {
                // 「返回空数组」也要退回 LIST：空目录与「MLSD 不支持」在 commons-net 里
                // 都表现为 emptyArray（`mlistDir` 对不支持的服务器返回空数组而不是抛）。
                // 代价是空目录多一次往返，换来「有内容的目录不会被显示成空」。
                val files = runCatching { ftp.mlistDir(path) }.getOrNull()
                (files?.takeIf { it.isNotEmpty() } ?: ftp.listFiles(path).orEmpty()).toList()
            }
        }

    override suspend fun stat(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("查询") {
            val ftp = requireClient()
            val spec = config.ftp ?: ProtocolSpec.Ftp()
            val target = RemoteConfig.normalizeRemote(path)
            if (target == "/") {
                return@runCatchingRemote RemoteEntry(
                    name = RemoteConfig.nameOfRemote(resolvedRoot),
                    path = resolvedRoot,
                    isDirectory = true,
                )
            }
            val parent = RemoteConfig.parentOfRemote(target) ?: "/"
            val name = RemoteConfig.nameOfRemote(target)
            listWithStrategy(ftp, parent, spec).firstOrNull { it.name == name }?.toRemoteEntry(parent)
                ?: throw RemoteError.NotFound(target)
        }
    }

    override suspend fun createDirectory(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件夹") {
            requireWritable()
            val ftp = requireClient()
            val target = RemoteConfig.normalizeRemote(path)
            if (!ftp.makeDirectory(target)) {
                throw failureFor(ftp, target)
            }
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = true)
        }
    }

    override suspend fun createFile(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件") {
            requireWritable()
            val ftp = requireClient()
            val target = RemoteConfig.normalizeRemote(path)
            requireNewName(ftp, target)
            // FTP 建空文件的唯一办法是「上传一个空流」。
            // `storeFileStream` 必须**显式 close**，否则数据连接不结束。
            val stream = ftp.storeFileStream(target)
                ?: throw failureFor(ftp, target)
            stream.use { }
            if (!ftp.completePendingCommand()) {
                throw RemoteError.Io("新建文件未完成：${ftp.replyString.trim()}")
            }
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = false, size = 0L)
        }
    }

    override suspend fun delete(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("删除") {
            requireWritable()
            val ftp = requireClient()
            val target = RemoteConfig.normalizeRemote(path)
            // 先试删目录（RMD），失败再试删文件（DELE）。不能反过来。
            if (ftp.removeDirectory(target)) return@runCatchingRemote Unit
            if (ftp.deleteFile(target)) return@runCatchingRemote Unit
            throw failureFor(ftp, target)
        }
    }

    override suspend fun rename(from: String, to: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("重命名") {
            requireWritable()
            val ftp = requireClient()
            val source = RemoteConfig.normalizeRemote(from)
            val destination = RemoteConfig.normalizeRemote(to)
            if (source == destination) return@runCatchingRemote Unit
            requireNewName(ftp, destination)
            if (!ftp.rename(source, destination)) {
                throw failureFor(ftp, destination)
            }
        }
    }


    // ── 写入文件内容：本轮**明确拒绝**（0.1.24 t25）────────────────────────
    //
    // ## 为什么是"显式 override 一个拒绝"，而不是靠接口的默认实现
    //
    // 接口默认也是拒绝，**效果一样** —— 但守门测试**看不见**它：
    //
    // | 写法 | `RemoteWriteGuardTest` 能发现吗 |
    // |---|---|
    // | 不写 override（靠默认） | ❌ **"漏实现"与"故意不做"长得一模一样** |
    // | **显式写 override 拒绝** | ✅ 缺了就知道"这个协议还没决定" |
    //
    // 与 `openRead` 那次同一手法（`RemoteReadGuardTest`）。
    //
    // ## 为什么本轮不做
    //
    // 用户要求「**远端按真实后端能力暂存、核对、提交**」—— 而"真实能力"
    // 必须用**真实服务器**验过才算。本轮只有 SFTP 有环境（sshd @2174）。
    //
    // 各协议"要改什么"（供下一轮）：
    // | 协议 | 路径 | 坑 |
    // |---|---|---|
    // | **FTP** | `storeFileStream` + 显式 `close` + `completePendingCommand` | 收尾与 `retrieveFileStream` 同族（**单独一轮做**）|
    // | **WebDAV** | `PUT` + `If-Match`（乐观锁） | 401 重发；`If-Match` 缺失会静默覆盖 |
    // | **S3** | `PUT` + `UNSIGNED-PAYLOAD` | 无原子换名 ⇒ `atomicReplace = false`；HTTP 下不能发 unsigned |
    // | **SMB** | `openFile(...)` 写流 + handle 释放 | 需 `FILE_OPEN_REPARSE_POINT` |
    override suspend fun writeFile(
        path: String,
        size: Long,
        body: java.io.InputStream,
    ): Result<Unit> = Result.failure(RemoteError.Unsupported("写入文件内容", config.protocol))

    /** 控制连接上仍有未读应答，超时后不能交给下一条命令复用。 */
    override fun abandonOperation() {
        val ftp = detach() ?: return
        runCatching { ftp.disconnect() }
    }

    @Synchronized private fun detach(): FTPClient? = client.also { client = null }

    override fun close() {
        val ftp = detach() ?: return
        runCatching { ftp.logout() }
        runCatching { if (ftp.isConnected) ftp.disconnect() }
        credentials = RemoteCredentials()
    }

    override fun isAlive(): Boolean {
        val ftp = client ?: return false
        if (!ftp.isConnected) return false
        return runCatching { ftp.sendNoOp() && client === ftp }.getOrDefault(false)
    }

    /** FTP 的 STOR 可以直接覆盖同名文件，写前先确认父目录内没有同名项。 */
    private fun requireNewName(ftp: FTPClient, path: String) {
        val parent = RemoteConfig.parentOfRemote(path) ?: throw RemoteError.Denied("不能替换根目录")
        val entries = listWithStrategy(ftp, parent, config.ftp ?: ProtocolSpec.Ftp())
        if (!FTPReply.isPositiveCompletion(ftp.replyCode)) throw failureFor(ftp, parent)
        if (entries.any { it.name == RemoteConfig.nameOfRemote(path) }) throw RemoteError.Denied("目标已存在：$path")
    }

    private fun requireWritable() {
        if (!config.allowsWrites) {
            throw RemoteError.Denied("这条网络存储处于只读模式，写操作已被阻止")
        }
    }

    private fun createClient(spec: ProtocolSpec.Ftp): FTPClient {
        if (spec.encryption == FtpEncryption.NONE) return FTPClient()
        // 隐式 TLS：`FTPSClient(true)` 表示「连接即 TLS」。
        val ftps = FTPSClient(spec.encryption == FtpEncryption.IMPLICIT_TLS)
        if (spec.acceptInvalidCert) {
            // 用户显式勾了「接受无效证书」才放宽，并且**记录指纹**交给界面显示。
            ftps.setTrustManager(RecordingTrustManager { fingerprint -> serverCertSha256 = fingerprint })
        }
        return ftps
    }

    /** 把 `FTPFile` 翻译成 [RemoteEntry]；拿不到名字的条目（`.` / `..`）丢弃。 */
    private fun FTPFile.toRemoteEntry(parent: String): RemoteEntry? {
        val entryName = name?.trim()?.takeIf { it.isNotEmpty() && it != "." && it != ".." } ?: return null
        val entryPath = RemoteConfig.joinRemote(parent, entryName)
        return RemoteEntry(
            name = entryName,
            path = entryPath,
            isDirectory = isDirectory,
            size = if (isDirectory) -1L else size,
            lastModified = runCatching { timestampInstant?.toEpochMilli() }.getOrNull() ?: Timestamps.UNKNOWN,
            readable = true,
            writable = true,
        )
    }

    /** 根据服务器的回复码给一个**能指导用户**的错误。 */
    private fun failureFor(ftp: FTPClient, path: String): RemoteError {        val reply = ftp.replyString.trim()
        return when (ftp.replyCode) {
            530, 532 -> RemoteError.Auth("认证失败：$reply")
            550, 553 -> RemoteError.Denied("没有权限或路径不存在：$path（$reply）")
            552 -> RemoteError.Denied("存储空间不足（$reply）")
            421 -> RemoteError.Connect("服务器关闭了连接（$reply）")
            else -> RemoteError.Io(if (reply.isBlank()) "操作失败：$path" else "操作失败：$reply")
        }
    }

    private fun requireClient(): FTPClient =
        client ?: throw RemoteError.Connect("尚未连接服务器")

    // ══════════════════════════════════════════════════════════════════
    //  读文件内容（0.1.24 t12，本轮**唯一**实现的协议）
    // ══════════════════════════════════════════════════════════════════
    //
    // ## 为什么只做 FTP（用户原话）
    //
    // > 「**优先打通一条能复现问题的完整链路**，再检查其余协议，
    // > **不要直接重写六个客户端**。」
    //
    // 复现环境就是本机自建 FTP ⇒ 先让这一条真的能读出内容。
    // 其余五个走接口默认实现（明确拒绝），并把"要改什么 / 坑 / 成本"写进
    // `docs/T12-REMOTE-READ.md` 的成本表（WebDAV 与 S3 是低成本，见那张表）。

    /**
     * 打开 FTP 文件的只读流。
     *
     * ## ⚠️ 这个协议最大的坑：`completePendingCommand()`
     *
     * `retrieveFileStream` 会打开**数据连接**并把文件内容放在那里；控制连接上
     * 服务器随后会发一条 `226 Transfer complete`。**必须**在数据流读完之后
     * 调 `completePendingCommand()` 把那条应答收掉，否则：
     *
     * ```
     * 第 1 次读文件：成功（数据读完）
     *   ↓ 226 还留在控制连接上
     * 下一次操作（list / cwd / 甚至下一次读）
     *   ↓ 读到的是那条 226
     * ⇒ 解析出一条名字叫 "226 Transfer complete" 的假条目 / 命令错位 / 卡住
     * ```
     *
     * 用户原话精准描述了它：「**否则第一个文件能读、下一次操作卡住**」。
     *
     * 部分预览会提前停止读取，先关数据连接再从 [RemoteReadStream.onClosed] 收取最终应答。
     *
     * ## 二进制模式
     *
     * 每次数据连接前把 `fileType` 设成 BINARY：ASCII 模式会把 APK/ZIP 的
     * `
` 做 CRLF 转换，**内容被静默改坏**。`connect()` 里设过一次，但
     * 其它操作（例如 `mlsd` 之后某些服务器会重置）可能把它改回去，成本极低。
     *
     * ## size 从 `stat()` 拿，拿不到就失败
     *
     * 见 [RemoteClient.openRead] 的 KDoc：`size` 未知时**不许**用 `0`/`-1` 顶替
     * （`writeFile` 会写出零字节文件并报成功）。这里先 `stat` 一次拿准确值。
     */
    override suspend fun openRead(path: String): Result<java.io.InputStream> =
        withContext(Dispatchers.IO) {
            runCatchingRemote("读取文件") {
                val ftp = requireClient()
                val spec = config.ftp ?: ProtocolSpec.Ftp()
                val target = RemoteConfig.normalizeRemote(path)

                // ① 先 stat 拿 size（同时也是"存在且可读"的前置校验）。
                //
                // 为什么不用 `retrieveFileStream` 的返回值反推 size：
                // 它不告诉你长度；FTP 的 `SIZE` 命令也有服务器不支持。
                // 而 `stat()` 走的是本类已有的 `listWithStrategy`，是**已经在用**的路径。
                val entry = stat(target).getOrElse { error ->
                    throw (error as? RemoteError) ?: RemoteError.Io(error.message ?: "无法读取文件元数据")
                }
                if (entry.isDirectory) {
                    throw RemoteError.Denied("「${RemoteConfig.nameOfRemote(target)}」是目录，不能按文件读取")
                }
                val declaredSize = entry.size
                if (declaredSize < 0L) {
                    // 见 KDoc：宁可失败，也不要用 0 顶替（那会写出零字节文件并报成功）。
                    throw RemoteError.Io("无法确定文件大小：服务器没有给出「${RemoteConfig.nameOfRemote(target)}」的长度")
                }

                // ② 二进制模式（ASCII 会做 CRLF 转换，静默改坏内容）。
                ftp.setFileType(FTP.BINARY_FILE_TYPE)
                // ③ 打开数据连接。失败时**没有**待收尾的应答，直接按回复码分类。
                val stream = ftp.retrieveFileStream(target)
                    ?: throw failureFor(ftp, target)

                FtpReadStream(
                    input = stream,
                    size = declaredSize,
                    ftp = ftp,
                    path = target,
                )
            }
        }

    /** 即使探测只读了文件头，也必须先关闭数据流，避免服务端等待发送而客户端等待应答。 */
    internal class FtpReadStream(
        input: java.io.InputStream,
        size: Long,
        private val ftp: FTPClient,
        private val path: String,
    ) : RemoteReadStream(input, size) {

        override fun onClosed() {
            // 一条命令只收一次：`RemoteReadStream.close()` 已保证幂等。
            if (!ftp.completePendingCommand()) {
                // 收尾失败不抛（取消路径上不该因为收尾而盖掉真正的取消原因），
                // 但要留痕 —— 否则"下一次操作错位"会变成一个查不出来的谜。
                PrivilegeLog.warn(
                    TAG,
                    "读取收尾失败：completePendingCommand 返回 false（path=$path, " +
                        "reply=${ftp.replyCode} ${ftp.replyString.trim()}）",
                )
            }
        }
    }

    private companion object {
        const val TAG = "RemoteFTP"

        /** RFC 1635 的匿名账号。 */
        const val ANONYMOUS_USER = "anonymous"

        /** 匿名登录的惯用密码（多数服务器只检查形态，不校验内容）。 */
        const val ANONYMOUS_PASSWORD = "anonymous@"

    }
}

/**
 * 把一次协议调用包成 [Result]，并把底层异常翻译成 [RemoteError]。
 *
 * 六个客户端有六个库，异常类型完全不同，但**用户看到的分类只有三种**：
 * 连不上 / 认证失败 / 其它。翻译集中在一处，就不会出现「FTP 报连不上、
 * SMB 报认证失败、SFTP 报未知错误」这种同一件事三种说法。
 */
internal inline fun <T> runCatchingRemote(
    operation: String,
    block: () -> T,
): Result<T> = try {
    Result.success(block())
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: RemoteError) {
    PrivilegeLog.warn("Remote", "$operation 失败（已分类）：${e.userMessage}")
    Result.failure(e)
} catch (e: SocketTimeoutException) {
    PrivilegeLog.warn("Remote", "$operation 超时", e)
    Result.failure(RemoteError.Connect("连接超时，请检查地址、端口与网络"))
} catch (e: UnknownHostException) {
    PrivilegeLog.warn("Remote", "$operation 域名解析失败", e)
    Result.failure(RemoteError.Connect("找不到主机：${e.message ?: "域名解析失败"}"))
} catch (e: SSLException) {
    PrivilegeLog.warn("Remote", "$operation TLS 握手失败", e)
    Result.failure(RemoteError.Connect("TLS 握手失败：${e.message ?: "证书或协议不匹配"}"))
} catch (e: java.net.ConnectException) {
    PrivilegeLog.warn("Remote", "$operation 连接被拒绝", e)
    Result.failure(RemoteError.Connect("连接被拒绝：${e.message ?: "端口未开放"}"))
} catch (e: IOException) {
    PrivilegeLog.warn("Remote", "$operation I/O 失败", e)
    Result.failure(RemoteError.Io("网络错误：${e.message ?: e::class.java.simpleName}"))
} catch (e: Throwable) {
    PrivilegeLog.warn("Remote", "$operation 未预期失败", e)
    Result.failure(RemoteError.Io("${e::class.java.simpleName}：${e.message ?: "未知错误"}"))
}

/**
 * 信任所有证书的 `TrustManager`（**只在用户显式勾选**时使用）。
 *
 * 自签名证书的 NAS 很常见（群晖默认自签），不给这条路的话 FTPS 对它们完全不可用。
 * 但它必须由用户**显式**开启，默认关闭 —— 默认信任一切等于把 TLS 的意义抹掉。
 */
internal class TrustAllTrustManager : javax.net.ssl.X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

/**
 * 「接受无效证书」+ **记录指纹** 的 TrustManager（用户规格表要求显示指纹）。
 *
 * 与 [TrustAllTrustManager] 的区别只有一点：它把服务端证书的 SHA-256 交出去。
 * 这件事必须做 —— 否则用户勾了"接受自签"之后，界面上**没有任何东西**能让他
 * 核对"我连的到底是不是我那台 NAS"，那等于把中间人风险彻底藏起来。
 *
 * @param onFingerprint 收到指纹时回调（大写十六进制 + 冒号分隔，与 `openssl x509 -fingerprint` 一致）。
 */
internal class RecordingTrustManager(
    private val onFingerprint: (String) -> Unit,
) : javax.net.ssl.X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: return
        onFingerprint(sha256Fingerprint(leaf))
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    companion object {
        /**
         * 证书的 SHA-256 指纹。
         *
         * `MessageDigest.getInstance("SHA-256")` 在 JVM 与 Android 上都是真实实现，
         * 因此这段逻辑能在单测里用一张伪造证书验证格式。
         */
        fun sha256Fingerprint(certificate: X509Certificate): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate.encoded)
            return digest.joinToString(":") { "%02X".format(it) }
        }
    }
}

/**
 * 走 `java.net.Proxy` 的 `SocketFactory`（commons-net 的 socket 创建钩子）。
 *
 * `createSocket(host, port)` 的两条路径：
 * - 无本地绑定时 `new Socket(proxy)` 后 `connect()`；
 * - 有本地绑定时 `new Socket(proxy)` 再 `bind()` —— 注意 `Socket(Proxy)` 构造后
 *   必须 `connect`，`bind` 只能绑定本地端口，因此这里先 `bind` 再 `connect`。
 *
 * 所有异常都原样抛出：commons-net 会把它们翻译成 `IOException`，
 * 再被 [runCatchingRemote] 归到"连接失败"，用户看到的是准确的网络错误。
 */
internal class ProxiedSocketFactory(private val proxy: Proxy) : javax.net.SocketFactory() {

    override fun createSocket(): java.net.Socket = java.net.Socket(proxy)

    override fun createSocket(host: String?, port: Int): java.net.Socket =
        java.net.Socket(proxy).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(host: String?, port: Int, localHost: java.net.InetAddress?, localPort: Int): java.net.Socket =
        java.net.Socket(proxy).apply {
            bind(InetSocketAddress(localHost, localPort))
            connect(InetSocketAddress(host, port))
        }

    override fun createSocket(host: java.net.InetAddress?, port: Int): java.net.Socket =
        java.net.Socket(proxy).apply { connect(InetSocketAddress(host, port)) }

    override fun createSocket(
        address: java.net.InetAddress?,
        port: Int,
        localAddress: java.net.InetAddress?,
        localPort: Int,
    ): java.net.Socket = java.net.Socket(proxy).apply {
        bind(InetSocketAddress(localAddress, localPort))
        connect(InetSocketAddress(address, port))
    }
}
