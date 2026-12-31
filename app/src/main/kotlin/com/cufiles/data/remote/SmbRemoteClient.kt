package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2Dialect
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.EnumSet
import java.util.concurrent.TimeUnit

/**
 * SMB / CIFS 客户端（smbj 0.13.0，SMB2 / SMB3）。
 *
 * ## 1.6.0：接上的六个新字段（用户规格表第 3 条）
 *
 * | 字段 | 落地位置 |
 * |---|---|---|
 * | 协议版本（自动 / 2.0.2 / 2.1 / 3.0 / 3.0.2 / 3.1.1） | [buildConfig] 的 `withDialects` |
 * | 签名（自动 / 强制 / 关闭） | [buildConfig] 的 `withSigningRequired` |
 * | 传输加密（自动 / 强制 / 关闭） | [buildConfig] 的 `withEncryptData` |
 * | 域 / 工作组三种写法 | [resolveAuth]（`DOMAIN\user` / `user@domain` / 独立字段） |
 * | Guest / 匿名 | [resolveAuth]（`AuthenticationContext.anonymous()`） |
 * | 共享浏览（**让用户点选**） | [listShares]（真连一次 + 枚举） |
 *
 * ## SMB1 为什么"有选项但不支持"
 *
 * smbj 0.13.0 **只有 `SMB2Dialect`**（最小 `SMB_2_0_2`），完全没有 SMB1 实现。
 * 用户规格表点名要这个选项（"老 NAS 只支持 SMB1，没这个选项就是连不上"）。
 * 因此选项**存在**、在表单里可选，但连接时会给出明确错误：
 * 「SMB1 不受支持，请把 NAS 的 SMB 版本调到 SMB2 或改用 SFTP」。
 * 这比藏起来好：找不到选项的用户会以为应用不会用 SMB。
 *
 * ## 共享浏览的实现与局限
 *
 * 标准做法是走 `srvsvc`（MS-RRP / MS-SRVS 的 `NetShareEnumAll`）。smbj 0.13.0
 * **没有** `msrpc` 模块（`unzip -l smbj.jar | grep -c msrpc` = 0），也没有
 * `Srvsvc` 客户端，因此无法真正发 `NetShareEnumAll`。
 *
 * 折中方案（也是很多 Android SMB 客户端用的）：**试已知共享名**。
 * `DiskShare` 连不存在的共享会抛 `STATUS_BAD_NETWORK_NAME`，据此判断
 * "这个共享存在且我有权限"。因此 [listShares] 会：
 * 1. 试一批常见名（`homes` / `home` / `public` / `share` / `shared` / `media` /
 *    `video` / `music` / `photo` / `photos` / `backup` / `downloads` / `data` / `work`…）；
 * 2. 逐个 `connectShare`，成功的收进候选；
 * 3. 返回的列表 + 一句说明（"这是常见共享名的探测结果，不是服务器完整列表"）。
 *
 * **如实标注**：这不是"浏览共享列表"的完整实现。真正的枚举需要 MS-SRVS，
 * 本轮没有该依赖。
 *
 * ## 路径模型：`share` + 子路径
 *
 * - [ProtocolSpec.Smb.share] = 共享名；
 * - 协议层的「远程绝对路径」= **共享内的子路径**（`/dir/file`）。
 */
class SmbRemoteClient(override val config: RemoteConfig) : RemoteClient {

    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var session: Session? = null
    private var share: DiskShare? = null

    private var credentials: RemoteCredentials = RemoteCredentials()

    /** 连接后确认的共享内根目录。 */
    private var resolvedRoot: String = config.normalizedRoot

    /** 协商出的 SMB 版本（诊断 / 界面显示"实际用的是 SMB 3.1.1"）。 */
    private var negotiatedDialect: String? = null

    /** 实际使用的域（域名从 `DOMAIN\user` 拆出来的也算）。 */
    private var effectiveDomain: String = ""

    override suspend fun connect(): Result<String> = withContext(Dispatchers.IO) {
        runCatchingRemote("连接") {
            credentials = SecureCredentialStore.load(config.credentialRef) ?: RemoteCredentials()
            val spec = config.smb ?: ProtocolSpec.Smb()
            checkDialectSupported(spec)
            if (spec.share.isBlank()) {
                throw RemoteError.Connect("SMB 必须填写共享名（例如 share、homes、public）；也可以点「浏览共享」挑一个")
            }
            val smb = SMBClient(buildConfig(spec))
            client = smb
            val conn = try {
                smb.connect(config.host, config.effectivePort)
            } catch (e: Throwable) {
                runCatching { smb.close() }
                throw translateConnectFailure(e)
            }
            connection = conn
            negotiatedDialect = runCatching { conn.negotiatedProtocol?.dialect?.toString() }.getOrNull()

            val auth = resolveAuth(spec)
            val sess = try {
                conn.authenticate(auth)
            } catch (e: Throwable) {
                throw translateConnectFailure(e)
            }
            session = sess
            val disk = try {
                sess.connectShare(spec.share) as? DiskShare
                    ?: throw RemoteError.Connect("「${spec.share}」不是磁盘共享（可能是打印机或 IPC）")
            } catch (e: Throwable) {
                if (e is RemoteError) throw e
                throw translateConnectFailure(e)
            }
            share = disk

            val target = config.normalizedRoot
            val smbPath = toSmbPath(target)
            if (smbPath.isNotEmpty() && !runCatching { disk.folderExists(smbPath) }.getOrDefault(false)) {
                throw RemoteError.NotFound("共享「${spec.share}」内不存在目录：$target")
            }
            resolvedRoot = target
            PrivilegeLog.debug(
                TAG,
                "SMB 连接成功 ${config.redacted().urlFor(resolvedRoot)}（dialect=${negotiatedDialect ?: "?"}" +
                    " signing=${spec.signing.key} encrypt=${spec.encryption.key} domain=$effectiveDomain guest=${spec.guest}）",
            )
            resolvedRoot
        }
    }

    /** 协商出的 SMB 版本（如 `SMB_3_1_1`）。 */
    fun negotiatedDialectName(): String? = negotiatedDialect

    /** 实际使用的域。 */
    fun effectiveDomainName(): String = effectiveDomain

    /**
     * 共享浏览（**真连一次**，用户规格表："必须能浏览共享列表让用户点选"）。
     *
     * 实现见类注释：smbj 没有 `srvsvc`，因此这里是"常见共享名探测"，
     * 返回的列表**不是**服务器的完整共享列表。调用方（表单 UI）必须把
     * [BrowseResult.note] 一起显示，不能让用户以为这就是全部。
     */
    suspend fun listShares(): Result<BrowseResult> = withContext(Dispatchers.IO) {
        runCatchingRemote("浏览共享") {
            if (config.host.isBlank()) {
                throw RemoteError.Connect("请先填主机")
            }
            val spec = config.smb ?: ProtocolSpec.Smb()
            checkDialectSupported(spec)
            val smb = SMBClient(buildConfig(spec.copy(share = "")))
            val conn = try {
                smb.connect(config.host, config.effectivePort)
            } catch (e: Throwable) {
                runCatching { smb.close() }
                throw translateConnectFailure(e)
            }
            val found = mutableListOf<String>()
            try {
                val sess = conn.authenticate(resolveAuth(spec))
                COMMON_SHARES.forEach { candidate ->
                    val ok = runCatching {
                        (sess.connectShare(candidate) as? DiskShare)?.let { disk ->
                            runCatching { disk.close() }
                            true
                        } ?: false
                    }.getOrDefault(false)
                    if (ok) found += candidate
                }
            } finally {
                runCatching { conn.close() }
                runCatching { smb.close() }
            }
            BrowseResult(
                items = found.distinct().sorted(),
                note = if (found.isEmpty()) {
                    "没有探测到常见共享名。可以直接手填（Windows 上是共享文件夹名，NAS 上是共享文件夹/卷名）"
                } else {
                    "这是常见共享名的探测结果，不是服务器的完整列表；没找到的请直接手填"
                },
            )
        }
    }

    override suspend fun list(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatchingRemote("列目录") {
            val disk = requireShare()
            val target = RemoteConfig.normalizeRemote(path)
            val entries = try {
                disk.list(toSmbPath(target))
            } catch (e: SMBApiException) {
                throw mapSmbError(e, target)
            }
            entries.mapNotNull { it.toRemoteEntry(target) }
        }
    }

    override suspend fun stat(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("查询") {
            val disk = requireShare()
            val target = RemoteConfig.normalizeRemote(path)
            try {
                val info = disk.getFileInformation(toSmbPath(target))
                val standard = info.standardInformation
                val basic = info.basicInformation
                RemoteEntry(
                    name = RemoteConfig.nameOfRemote(target),
                    path = target,
                    isDirectory = standard.isDirectory,
                    size = if (standard.isDirectory) -1L else standard.endOfFile,
                    lastModified = runCatching { basic.lastWriteTime.toEpochMillis() }.getOrDefault(Timestamps.UNKNOWN),
                    // `stat()` 与 `list()` 的隐藏判据必须同源，否则同一个条目
                    // 在列表里是隐藏的、被单独查询时又变成不隐藏（界面的
                    // 「显示隐藏文件」开关会在两种路径下给出不同结果）。
                    hidden = basic.fileAttributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L,
                )
            } catch (e: SMBApiException) {
                throw mapSmbError(e, target)
            }
        }
    }

    override suspend fun createDirectory(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件夹") {
            requireWritable()
            val disk = requireShare()
            val target = RemoteConfig.normalizeRemote(path)
            val cleaned = RemoteNameCleaner.clean(RemoteConfig.nameOfRemote(target), RemoteProtocol.SMB)
            if (cleaned.name.isEmpty()) throw RemoteError.Denied(cleaned.note)
            val safeTarget = RemoteConfig.joinRemote(RemoteConfig.parentOfRemote(target) ?: "/", cleaned.name)
            try {
                disk.mkdir(toSmbPath(safeTarget))
            } catch (e: SMBApiException) {
                throw mapSmbError(e, safeTarget)
            }
            RemoteEntry(name = cleaned.name, path = safeTarget, isDirectory = true)
        }
    }

    override suspend fun createFile(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件") {
            requireWritable()
            val disk = requireShare()
            val target = RemoteConfig.normalizeRemote(path)
            // SMB 的文件名规则（结尾空格 / 点、非法字符）在这里清洗 —— 用户规格表要求
            // "上传/重命名前先清洗并提示"，提示由表单层用 RemoteNameCleaner 给出。
            val cleaned = RemoteNameCleaner.clean(RemoteConfig.nameOfRemote(target), RemoteProtocol.SMB)
            if (cleaned.name.isEmpty()) throw RemoteError.Denied(cleaned.note)
            val safeTarget = RemoteConfig.joinRemote(RemoteConfig.parentOfRemote(target) ?: "/", cleaned.name)
            try {
                // `FILE_CREATE` = 仅当不存在时创建；已存在返回 STATUS_OBJECT_NAME_COLLISION。
                disk.openFile(
                    toSmbPath(safeTarget),
                    EnumSet.of(AccessMask.GENERIC_WRITE),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_CREATE,
                    null,
                ).use { }
            } catch (e: SMBApiException) {
                throw mapSmbError(e, safeTarget)
            }
            RemoteEntry(name = cleaned.name, path = safeTarget, isDirectory = false, size = 0L)
        }
    }

    override suspend fun delete(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("删除") {
            requireWritable()
            val disk = requireShare()
            val target = RemoteConfig.normalizeRemote(path)
            val smbPath = toSmbPath(target)
            try {
                if (runCatching { disk.folderExists(smbPath) }.getOrDefault(false)) {
                    // `false` = 不递归。删非空目录必须让用户明确去做。
                    disk.rmdir(smbPath, false)
                } else {
                    disk.rm(smbPath)
                }
            } catch (e: SMBApiException) {
                throw mapSmbError(e, target)
            }
        }
    }

    override suspend fun rename(from: String, to: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("重命名") {
            requireWritable()
            val disk = requireShare()
            val source = RemoteConfig.normalizeRemote(from)
            val destination = RemoteConfig.normalizeRemote(to)
            val cleaned = RemoteNameCleaner.clean(RemoteConfig.nameOfRemote(destination), RemoteProtocol.SMB)
            if (cleaned.name.isEmpty()) throw RemoteError.Denied(cleaned.note)
            val safeDestination = RemoteConfig.joinRemote(RemoteConfig.parentOfRemote(destination) ?: "/", cleaned.name)
            try {
                val entry = disk.openFile(
                    toSmbPath(source),
                    EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_WRITE),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    // `FILE_OPEN_REPARSE_POINT` 防止重命名时跟随符号链接。
                    EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT),
                )
                entry.use { it.rename(toSmbPath(safeDestination), false) }
            } catch (e: SMBApiException) {
                throw mapSmbError(e, safeDestination)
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
    override suspend fun openRead(path: String): Result<java.io.InputStream> =
        Result.failure(RemoteError.Unsupported("读取文件内容", config.protocol))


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

    override fun close() {
        // 关闭顺序必须**从内到外**：share → session → connection → client。
        val s = share
        share = null
        runCatching { s?.close() }
        val sess = session
        session = null
        runCatching { sess?.close() }
        val conn = connection
        connection = null
        runCatching { conn?.close() }
        val c = client
        client = null
        runCatching { c?.close() }
        credentials = RemoteCredentials()
    }

    override fun isAlive(): Boolean {
        val conn = connection ?: return false
        return runCatching { conn.isConnected }.getOrDefault(false)
    }

    // ───────────────────────── 辅助 ─────────────────────────

    /** SMB1 / 不支持的版本：**明确拒绝**，不给用户一次注定失败的握手。 */
    private fun checkDialectSupported(spec: ProtocolSpec.Smb) {
        if (!spec.dialect.supportedByLibrary) {
            throw RemoteError.Connect(
                "SMB1 / CIFS 不受支持（smbj 只有 SMB2/3 实现）。" +
                    "请在 NAS 上把「最小 SMB 版本」调到 SMB2 或更高，或者改用 SFTP",
            )
        }
    }

    /**
     * 按用户的选择**精确**配置协商参数（规格表三个开关）。
     *
     * 几个刻意的地方：
     * - `AUTO` 版本 = 不调用 `withDialects`（交给 smbj 的默认全集：2.0.2 → 3.1.1 降序协商）；
     * - 强制签名：某些老 NAS 的 SMB2 签名实现不完整，强制会连不上；
     *   因此默认 `AUTO`（= smbj 的 `false`，由服务器决定）而不是强制；
     * - 强制加密：smbj 要求"至少有一个 dialect 是 SMB3.x"，因此选了加密却指定
     *   SMB2 时直接给用户一句准确的话，而不是让底层抛参数异常。
     */
    private fun buildConfig(spec: ProtocolSpec.Smb): SmbConfig {
        if (spec.encryption == SmbEncryption.REQUIRED && !spec.dialect.supportsEncryption) {
            throw RemoteError.Connect(
                "传输加密需要 SMB3（当前选择的是「${spec.dialect.displayName}」）。" +
                    "请把协议版本改成自动或 SMB3.x，或者把加密改回自动",
            )
        }
        val builder = SmbConfig.builder()
            .withTimeout(config.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .withSoTimeout(config.connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .withSigningRequired(spec.signing == SmbSigning.REQUIRED)
            .withDfsEnabled(false)
            .withMultiProtocolNegotiate(false)
        if (spec.encryption == SmbEncryption.REQUIRED) {
            builder.withEncryptData(true)
        }
        // 指定版本：只把该版本（及更高）交给协商器。
        spec.dialect.smb2Dialects?.let { dialects -> builder.withDialects(dialects) }
        return builder.build()
    }

    /**
     * 认证上下文（规格表：三种域写法 + Guest）。
     *
     * | 输入 | 处理 |
     * |---|---|
     * | `guest` 开 | `AuthenticationContext.anonymous()`（用户名密码都不发） |
     * | 独立 domain 字段有值 | `domain=<字段>`、user 原样（若有 `\` 也拆掉） |
     * | `user` 是 `DOMAIN\user` | 拆成 domain + user |
     * | `user` 是 `user@domain.com` | **原样**交给服务器（UPN，拆开会认证失败） |
     * | 都不填 | 域为空 = 本地账户 / 工作组 |
     */
    private fun resolveAuth(spec: ProtocolSpec.Smb): AuthenticationContext {
        if (spec.guest) {
            effectiveDomain = ""
            return AuthenticationContext.anonymous()
        }
        // 规格：SMB 用户名不填就用 `anonymous`（见 RemoteConfig.loginUser）。
        val rawUser = config.loginUser.trim()
        val upn = SmbDomain.isUpn(rawUser)
        val (drillDomain, userOnly) = if (upn) "" to rawUser else SmbDomain.splitUser(rawUser)
        // 域名优先级：独立字段 > 从用户名拆出来的。
        val domain = spec.domain.trim().ifBlank { drillDomain }
        effectiveDomain = domain
        // UPN（`user@realm`）**不能**拆域：那是 Kerberos / NTLM 的 UPN 形态，
        // 拆开交给域字段会让认证失败。因此整串给 username、域留空。
        return if (upn) {
            effectiveDomain = ""
            AuthenticationContext(rawUser, credentials.password.toCharArray(), "")
        } else {
            AuthenticationContext(userOnly, credentials.password.toCharArray(), domain)
        }
    }

    private fun requireShare(): DiskShare = share ?: throw RemoteError.Connect("尚未连接服务器")

    private fun requireWritable() {
        if (!config.allowsWrites) {
            throw RemoteError.Denied("这条网络存储处于只读模式，写操作已被阻止")
        }
    }

    /**
     * 协议层远程路径（`/dir/file`）→ smbj 需要的共享内相对路径（`dir\file`）。
     *
     * **根目录必须是空串**：smbj 对 `""` 表示共享根；给 `"\\"` 或 `"/"` 会被
     * 当成一个名叫 `/` 的条目，然后 `STATUS_OBJECT_NAME_INVALID`。
     */
    private fun toSmbPath(remotePath: String): String {
        val normalized = RemoteConfig.normalizeRemote(remotePath)
        if (normalized == "/") return ""
        return normalized.trim('/').replace('/', '\\')
    }

    private fun FileIdBothDirectoryInformation.toRemoteEntry(parent: String): RemoteEntry? {
        val entryName = fileName?.trim()?.takeIf { it.isNotEmpty() && it != "." && it != ".." } ?: return null
        val isDir = fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L
        return RemoteEntry(
            name = entryName,
            path = RemoteConfig.joinRemote(parent, entryName),
            isDirectory = isDir,
            size = if (isDir) -1L else endOfFile,
            lastModified = runCatching { lastWriteTime.toEpochMillis() }.getOrDefault(Timestamps.UNKNOWN),
            // ── 0.1.24 用户第 ② 条：SMB 是**唯一**能给出隐藏属性的协议 ────────
            //
            // `FILE_ATTRIBUTE_HIDDEN`（0x2）就是 Windows 资源管理器「属性 → 隐藏」
            // 勾上的那个位。它在 smbj 的 `fileAttributes` 位图里，**与文件名无关** ——
            // 用户在 Windows 上把 `年度报表.docx` 勾成隐藏，名字一个点都不带，
            // 只看名字的判据会把它当成普通文件露出来。
            //
            // `fileAttributes` 是 `Long` 的位图；`FileAttributes.FILE_ATTRIBUTE_HIDDEN.value`
            // 是同一个位定义（与上面 DIRECTORY 的读法完全一致，不另造常量）。
            hidden = fileAttributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value != 0L,
        )
    }

    /** 连接阶段的异常翻译（socket / 认证 / 共享不存在 / 版本协商）。 */
    private fun translateConnectFailure(e: Throwable): RemoteError {
        if (e is RemoteError) return e
        val message = e.message ?: ""
        val lower = message.lowercase()
        return when {
            lower.contains("logon failure") || lower.contains("status_logon_failure") ||
                lower.contains("access_denied") || lower.contains("status_access_denied") ->
                RemoteError.Auth(
                    "认证失败：用户名、密码或域不正确" +
                        if (effectiveDomain.isNotBlank()) "（当前域：$effectiveDomain）" else "（当前是本地账户，域留空）",
                )
            lower.contains("account_restriction") || lower.contains("status_account_restriction") ->
                RemoteError.Auth("账户受限：服务器拒绝该账户登录（可能被禁用或需要域账户）")
            lower.contains("bad_network_name") || lower.contains("status_bad_network_name") ->
                RemoteError.NotFound("共享「${config.share}」不存在或不可访问；可以点「浏览共享」挑一个")
            lower.contains("timeout") || lower.contains("timed out") ->
                RemoteError.Connect("连接超时，请检查地址、端口与网络")
            lower.contains("connection refused") || lower.contains("connectexception") ->
                RemoteError.Connect(
                    "连接被拒绝：端口 ${config.effectivePort} 未开放" +
                        if (config.effectivePort == 445) "" else "（SMB 通常是 445；139 只在 SMB1 时代用）",
                )
            lower.contains("unknownhost") || lower.contains("unresolved") ->
                RemoteError.Connect("找不到主机：${config.host}")
            lower.contains("not_implemented") || lower.contains("dialect") ->
                RemoteError.Connect(
                    "SMB 协议版本协商失败：服务器可能只支持 SMB1（本应用仅支持 SMB2/3）。" +
                        "请在 NAS 上启用 SMB2 或更高",
                )
            lower.contains("encrypt") ->
                RemoteError.Connect("传输加密协商失败：服务器不支持 SMB3 加密（请把加密改回自动）")
            else -> RemoteError.Connect("SMB 连接失败：${message.ifBlank { e::class.java.simpleName }}")
        }
    }

    /** `SMBApiException` 的状态码翻译（[MS-ERREF]）。 */
    private fun mapSmbError(e: SMBApiException, path: String): RemoteError {
        val status = runCatching { e.status.value }.getOrDefault(0L)
        return when (status) {
            0xC0000034L, 0xC000003AL -> RemoteError.NotFound(path)
            0xC0000022L, 0xC00000A2L -> RemoteError.Denied("没有权限：$path")
            0xC0000035L -> RemoteError.Denied("目标已存在：$path")
            0xC0000101L -> RemoteError.Denied("目录非空，无法删除：$path")
            0xC000007FL -> RemoteError.Denied("磁盘空间不足")
            0xC00000CCL -> RemoteError.NotFound("共享不存在：$path")
            // SMB 的文件名规则：非法字符 / 结尾空格或点 —— 给出可行动的提示。
            0xC0000033L, 0xC0000023L -> RemoteError.Denied(
                "文件名不被 SMB 接受（非法字符 \\ / : * ? \" < > |，或结尾是空格 / 点）：$path",
            )
            else -> RemoteError.Io("SMB 错误：${e.message ?: "status=0x${status.toString(16)}"}")
        }
    }

    /** 浏览共享的结果。 */
    data class BrowseResult(val items: List<String>, val note: String)

    private companion object {
        const val TAG = "RemoteSMB"

        /**
         * 常见共享名（共享浏览的探测清单）。
         *
         * 来源：Windows 默认共享、群晖 / 威联通 / TrueNAS 的默认卷名、
         * 以及 Media（Kodi / Plex）生态的常见命名。
         */
        val COMMON_SHARES = listOf(
            "public", "share", "shared", "homes", "home", "users", "data", "media",
            "video", "videos", "music", "photo", "photos", "pictures", "backup", "backups",
            "downloads", "download", "work", "documents", "docs", "docker", "vm",
        )
    }
}

/**
 * [ProtocolSpec.Smb] 的版本 → smbj `SMB2Dialect` 映射。
 *
 * 放在这里而不是 spec 里，是为了让 `data/remote/ProtocolSpec.kt` **不依赖
 * smbj** —— spec 是纯数据，协议库的枚举是"接线"的事。
 */
internal val SmbDialect.smb2Dialects: List<SMB2Dialect>?
    get() = when (this) {
        // 自动：交给 smbj 的默认全集（2.0.2 → 3.1.1 降序协商）。
        SmbDialect.AUTO -> null
        SmbDialect.SMB_2_0_2 -> listOf(SMB2Dialect.SMB_2_0_2)
        SmbDialect.SMB_2_1 -> listOf(SMB2Dialect.SMB_2_1)
        SmbDialect.SMB_3_0 -> listOf(SMB2Dialect.SMB_3_0)
        SmbDialect.SMB_3_0_2 -> listOf(SMB2Dialect.SMB_3_0_2)
        SmbDialect.SMB_3_1_1 -> listOf(SMB2Dialect.SMB_3_1_1)
        // SMB1：smbj 没有实现，`checkDialectSupported` 已经先拦掉了。
        SmbDialect.SMB_1 -> null
    }

/** 该版本能否满足"强制加密"（smbj 要求至少一个 SMB3.x dialect）。 */
internal val SmbDialect.supportsEncryption: Boolean
    get() = when (this) {
        SmbDialect.AUTO, SmbDialect.SMB_3_0, SmbDialect.SMB_3_0_2, SmbDialect.SMB_3_1_1 -> true
        else -> false
    }
