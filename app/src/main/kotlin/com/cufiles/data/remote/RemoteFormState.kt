package com.cufiles.data.remote

/**
 * 表单的**纯逻辑状态机**（不含 Compose，因此可在 JVM 单测里完整覆盖）。
 *
 * ## 为什么要抽出来
 *
 * 用户规格表把"易错点"写得很细（FTP 切加密方式要改端口、SMB 的三种域写法、
 * SFTP 的 `~` 与 `/`、S3 的 path-style 会 404…）。这些规则**必须被测到**，
 * 而它们如果写在 `@Composable` 里就只能靠人点着试。
 *
 * 所以分工是：
 * - [RemoteFormState]：所有"改一个字段会连带改什么"的规则（纯函数，可测）；
 * - `ui/remote/RemoteCredentialForm.kt`：把 state 画出来 + 动效。
 *
 * ## 一个不变量：**凭证永不进 state 的 config**
 *
 * [draft] 里只有 [RemoteConfig]（不含凭证）+ [credentials]（内存值，落盘必经
 * [SecureCredentialStore]）。保存时先把密码写进 Keystore，再把 ref 写进 config。
 */
class RemoteFormState(
    /** 初始配置（新建传 `RemoteConfig.draft(...)`，编辑传已保存的那条）。 */
    initial: RemoteConfig,
    /** 初始凭证（编辑时从 Keystore 读出来的；新建时为空）。 */
    initialCredentials: RemoteCredentials = RemoteCredentials(),
    /** 这条配置是否新建（决定标题与"删除"入口）。 */
    val isNew: Boolean = true,
    /**
     * 用户上次停留的路径（用户规格表：「记住上次停留的路径优先级更高」）。
     *
     * 非空时表单的「起始目录」一行会显示"上次停留：`/Photos`"，并允许一键采用。
     */
    val lastVisitedPath: String? = null,
) {

    /** 当前编辑值。UI 直接读它渲染。 */
    var config: RemoteConfig = initial
        private set

    /** 当前凭证（内存；`save()` 时才加密落盘）。 */
    var credentials: RemoteCredentials = initialCredentials
        private set

    /** 地址输入框的原始文本（用户正在编辑的 URL，可能还没解析）。 */
    var addressText: String = initialAddress(initial)
        private set

    /** 地址框解析出的提示（"共享名已从 URL 提取"这类）。 */
    var addressWarnings: List<String> = emptyList()
        private set

    /** 高级区是否展开（端口 / 超时 / 并发 / 代理 / 证书）。 */
    var advancedExpanded: Boolean = false
        private set

    /** 密码是否明文显示（用户点眼睛）。主密码框的状态。 */
    var passwordVisible: Boolean = false
        private set

    /**
     * **其余**密码框的明文状态（按字段键，如 `"passphrase"` / `"secretKey"`）。
     *
     * 为什么不是所有密码框共用一个开关：规格要求"**密码框都要带眼睛图标表示是否
     * 显示密码**" —— 但一个表单里可能有 2~3 个密码语义完全不同的框
     * （SFTP 的私钥口令 / S3 的 Session Token / 跳板机密码）。共用一个开关会出现
     * "我为了核对 Secret Key 点了眼睛，结果密码框也变明文了"。
     * 因此每个框一把钥匙；`"password"` 这一格就是 [passwordVisible]（保持旧读法）。
     */
    var secretVisibility: Map<String, Boolean> = emptyMap()
        private set

    /**
     * 「测试」悬窗的报告（用户规格第一条：**测试完成后悬窗显示结果不自动关闭**）。
     *
     * `null` = 悬窗没开。它是**终态对象**：测试跑完后仍然留在这里，直到用户
     * 主动关掉（[dismissProbeReport]）—— 也就是说"不自动关闭"是状态层的语义，
     * 不是靠 UI 碰巧没关。
     */
    var probeReport: RemoteProbe.Report? = null
        private set

    /** 保存时遇到的问题（面向用户的短句）。 */
    var saveError: String? = null
        private set

    /** 是否正在验证连接。 */
    var verifying: Boolean = false
        private set

    /** 上一次验证的结果。 */
    var verifyResult: VerifyOutcome? = null
        private set

    /**
     * 验证连接时**观察到的**服务器指纹（FTPS 证书 SHA-256 / SFTP 主机密钥 SHA-256）。
     *
     * 用户规格表要求"自签证书必须允许 + 显示指纹"、"SFTP 首次连接弹 SHA256 让用户确认"。
     * 指纹只有**连接过一次**才拿得到，因此它由验证流程回填，界面显示成一条
     * "首次连接：服务器指纹 …〔信任并固定〕"的横幅 —— 用户点它才写进配置。
     *
     * 默认**不**自动固定：静默信任指纹等于把中间人检测关掉。
     */
    var observedFingerprint: String? = null
        private set

    /** SMB 共享浏览：候选共享名（`null` = 还没探测过）。 */
    var discoveredShares: List<String>? = null
        private set

    /** SMB 共享浏览是否进行中。 */
    var discoveringShares: Boolean = false
        private set

    /** S3 列 Bucket：候选 bucket（`null` = 还没探测过）。 */
    var discoveredBuckets: List<String>? = null
        private set

    /** S3 列 Bucket 是否进行中。 */
    var discoveringBuckets: Boolean = false
        private set

    /** 最近一次"探测"的失败原因（SMB 共享 / S3 bucket 共用）。 */
    var discoverError: String? = null
        private set

    // ─────────────────────────── 标题 / 校验 ───────────────────────────

    val title: String get() = if (isNew) "添加网络存储" else "编辑网络存储"

    /**
     * 「按当前表单实况」的配置：把**内存里刚输入的凭证**合并进 `credentialState`。
     *
     * 为什么必须这样：`config.credentialState` 是"**上次保存时**存了哪几份"，
     * 而用户刚在框里敲了密码 —— 那个密码还没落 Keystore。不合并的话，
     * 保存按钮会在用户填完密码后仍然灰着（表现是"我明明填了密码却说缺密码"）。
     *
     * 只有布尔，不含值：因此这个合并后的对象可以安全地交给校验逻辑。
     */
    val effectiveConfig: RemoteConfig
        get() = config.copy(
            credentialState = mergeState(config.credentialState, credentials.state()),
        )

    /** 必填项是否齐了（**不**验证连通性 —— 用户明确要求添加时不验证）。 */
    val canSave: Boolean get() = effectiveConfig.isComplete && config.unsupportedReason() == null

    /** 缺哪些必填项（UI 底部小字）。 */
    val missingFields: List<String> get() = effectiveConfig.missingRequiredFields()

    /** "填了也没用"的理由（SMB1 / SigV2）。 */
    val unsupportedReason: String? get() = config.unsupportedReason()

    /** 该配置当前是否需要显式处理证书（显示"接受无效证书"与指纹）。 */
    val showsCertificateSection: Boolean
        get() = config.isSecure || config.protocol == RemoteProtocol.FTPS

    /** 凭证摘要（UI 的"凭证"一行副标题）。 */
    val credentialSummary: String get() = credentials.state().summary()

    // ─────────────────────────── 交互：地址 ───────────────────────────

    /**
     * 用户正在敲地址框（**不**解析，只记文本）。
     *
     * 为什么不在每次按键都解析：`ftp://u` 这种中间态会解析出 host=`u`，
     * 每敲一个字符就改一次 host 会让光标和字段来回跳。解析只在
     * [commitAddress]（失焦 / 回车 / 粘贴完成）时做。
     */
    fun onAddressChanged(text: String) {
        addressText = text
    }

    /**
     * 地址框失焦 / 回车：**一次性拆解**整条 URL。
     *
     * 拆解出的内联密码（`ftp://user:pass@host`）直接进 [credentials]，
     * **不**进 config。
     */
    fun commitAddress() {
        val result = RemoteUrlParser.apply(addressText, config)
        config = result.config
        if (!result.credentials.isEmpty) {
            credentials = credentials.merge(result.credentials)
        }
        addressWarnings = result.warnings
        // 解析后把地址框重写成**规范形态**，让用户看到"我填的到底是哪台机器的哪个路径"。
        addressText = initialAddress(config)
        clearVerifyResult()
    }

    /** 用一条完整 URL 覆盖地址（WebDAV 预设模板 / 粘贴按钮）。 */
    fun applyUrl(url: String) {
        addressText = url
        commitAddress()
    }

    // ─────────────────────────── 交互：协议 ───────────────────────────

    /**
     * 换协议（**重建 spec**，公共字段保留；凭证状态清空）。
     *
     * 端口策略：只有当端口还是旧协议的默认值时才跟着换（用户自定义端口要保住）。
     */
    fun changeProtocol(protocol: RemoteProtocol) {
        if (protocol == config.protocol) return
        config = config.withProtocol(protocol)
        // 换协议 = 换凭证语义：内存里的凭证清空（否则 S3 的 secret 会带到 FTP）。
        credentials = RemoteCredentials()
        addressText = initialAddress(config)
        addressWarnings = emptyList()
        discoveredShares = null
        discoveredBuckets = null
        clearVerifyResult()
    }

    /** FTP：换加密方式（**自动改端口**，用户规格表明确要求）。 */
    fun changeFtpEncryption(encryption: FtpEncryption) {
        val before = config
        config = config.withFtpEncryption(encryption)
        // 端口跟着改了 → 地址框要跟着更新（否则界面显示的 URL 与实际端口不一致）。
        if (config.port != before.port || config.protocol != before.protocol) {
            addressText = initialAddress(config)
        }
        clearVerifyResult()
    }

    // ─────────────────────────── 交互：字段 ───────────────────────────

    fun setHost(value: String) {
        config = config.withHost(value)
        addressText = initialAddress(config)
        clearVerifyResult()
    }

    fun setPort(value: Int) {
        config = config.withPort(value.coerceIn(0, 65535))
        addressText = initialAddress(config)
        clearVerifyResult()
    }

    fun setUser(value: String) {
        config = config.withUser(value)
        clearVerifyResult()
    }

    fun setAccessKey(value: String) {
        config = config.withAccessKey(value)
        clearVerifyResult()
    }

    fun setName(value: String) {
        config = config.withName(value)
    }

    fun setColorKey(value: String) {
        config = config.withColorKey(value)
    }

    fun setReadOnly(value: Boolean) {
        config = config.withReadOnly(value)
    }

    /**
     * 「在侧拉栏隐藏地址」胶囊开关（规格：六个协议都有这一项）。
     *
     * 它**不影响连接**，只影响侧栏那一行要不要显示 `协议名://user@地址` 的灰色小字，
     * 因此不需要 `clearVerifyResult()` —— 改它不该让"刚测通"的结果失效。
     */
    fun setHideAddressInSidebar(value: Boolean) {
        config = config.withHideAddressInSidebar(value)
    }

    /** 「备注」（规格里各协议的最后一项文字字段；与显示名称是同一个字段）。 */
    fun setRemark(value: String) {
        config = config.withRemark(value)
    }

    fun setStartDir(value: String) {
        config = config.withStartDir(value)
        addressText = initialAddress(config)
    }

    /** 采用"上次停留的路径"作为起始目录（规格表：它的优先级更高）。 */
    fun adoptLastVisitedPath() {
        lastVisitedPath?.takeIf { it.isNotBlank() }?.let { setStartDir(it) }
    }

    fun setConnectTimeoutSeconds(seconds: Int) {
        config = config.copy(
            common = config.common.copy(
                connectTimeoutMs = RemoteConfig.coerceTimeout(seconds * 1000),
            ),
        )
    }

    fun setConcurrency(value: Int) {
        config = config.copy(common = config.common.copy(concurrency = RemoteConfig.coerceConcurrency(value)))
    }

    fun setProxy(type: ProxyType, host: String = config.common.proxy.host, port: Int = config.common.proxy.port) {
        config = config.copy(
            common = config.common.copy(
                proxy = ProxyConfig(type = type, host = host.trim(), port = if (PortDefaults.isValid(port)) port else 0),
            ),
        )
    }

    fun toggleAdvanced() {
        advancedExpanded = !advancedExpanded
    }

    fun togglePasswordVisible() {
        passwordVisible = !passwordVisible
    }

    /** 某个密码框当前是否明文（`"password"` 走 [passwordVisible]，其余各自独立）。 */
    fun isSecretVisible(key: String): Boolean =
        if (key == SECRET_PASSWORD) passwordVisible else (secretVisibility[key] ?: false)

    /** 切换某个密码框的明文（每个框互不影响）。 */
    fun toggleSecretVisible(key: String) {
        if (key == SECRET_PASSWORD) {
            togglePasswordVisible()
        } else {
            secretVisibility = secretVisibility + (key to !(secretVisibility[key] ?: false))
        }
    }

    // ─────────────────────────── 交互：测试悬窗 ───────────────────────────

    /** 打开 / 重置测试悬窗（点"测试"那一帧调用，全部步骤显示为待办）。 */
    fun startProbe(target: String, startedAt: Long = System.currentTimeMillis()) {
        probeReport = RemoteProbe.pending(target, config.protocol, startedAt)
    }

    /** 点亮某一步（[RemoteProbe.StepStatus] 由测试流程推进）。 */
    fun updateProbeStep(index: Int, status: RemoteProbe.StepStatus, detail: String = "") {
        probeReport = probeReport?.let { RemoteProbe.withStep(it, index, status, detail) }
    }

    /** 前面某步失败：把它之后的所有步骤标成"跳过"。 */
    fun skipProbeAfter(index: Int) {
        probeReport = probeReport?.let { RemoteProbe.skipAfter(it, index) }
    }

    /** 收尾（**不关闭**悬窗，只打结束时间与结果）。 */
    fun finishProbe(root: String? = null, fingerprint: String? = null) {
        probeReport = probeReport?.let { RemoteProbe.finished(it, root, fingerprint) }
    }

    /**
     * 测试**结束**（0.1.23 用户第 7 条）：把终态报告写回状态。
     *
     * 与 [finishProbe] 的区别：那个只打结束时间、保留已有步骤；这个接收
     * `RemoteProbeRunner` 交回来的**完整终态报告**（含被跳过的步骤），
     * 并**保证** `finishedAt` 非零 —— 按钮的转圈读的就是它。
     *
     * 为什么需要这一条而不是复用 [updateProbeStep]：终态报告里可能包含
     * `runner` 在 `catch` 分支里合成的步骤（协议层抛了未预期异常），
     * 那些步骤没有任何 `onUpdate` 会推上来。只按 `updateProbeStep` 走会让悬窗
     * 停在半路，而用户看到的是"转完了但没有结果"。
     */
    fun applyProbeFinished(report: RemoteProbe.Report) {
        probeReport = report
    }

    /** 用户主动关闭测试悬窗（规格："不自动关闭" ⇒ 只有这一条路径能关）。 */
    fun dismissProbeReport() {
        probeReport = null
    }

    // ─────────────────────────── 交互：凭证 ───────────────────────────

    fun hideSecrets() {
        passwordVisible = false
        secretVisibility = emptyMap()
    }

    fun setSaveFailure(message: String) { saveError = message }

    fun setPassword(value: String) {
        credentials = credentials.copy(password = value)
        clearVerifyResult()
    }

    fun setSecretKey(value: String) {
        credentials = credentials.copy(secretKey = value)
        clearVerifyResult()
    }

    fun setSessionToken(value: String) {
        credentials = credentials.copy(sessionToken = value)
        clearVerifyResult()
    }

    fun setBearerToken(value: String) {
        credentials = credentials.copy(bearerToken = value)
        clearVerifyResult()
    }

    fun setPrivateKey(value: String, source: KeySource = KeySource.INLINE) {
        credentials = credentials.copy(privateKey = value)
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(privateKeySource = source))
        clearVerifyResult()
    }

    fun setPrivateKeyPath(path: String) {
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(privateKeyPath = path, privateKeySource = KeySource.FILE))
    }

    fun setPassphrase(value: String) {
        credentials = credentials.copy(passphrase = value)
        clearVerifyResult()
    }

    fun setJumpPassword(value: String) {
        credentials = credentials.copy(jumpPassword = value)
        clearVerifyResult()
    }

    /** 清除某一类已保存的凭证（UI 的「清除」按钮）。 */
    fun clearCredential(kind: CredentialKind) {
        credentials = when (kind) {
            CredentialKind.PASSWORD -> credentials.copy(password = "")
            CredentialKind.PRIVATE_KEY -> credentials.copy(privateKey = "")
            CredentialKind.PASSPHRASE -> credentials.copy(passphrase = "")
            CredentialKind.SECRET_KEY -> credentials.copy(secretKey = "")
            CredentialKind.SESSION_TOKEN -> credentials.copy(sessionToken = "")
            CredentialKind.BEARER_TOKEN -> credentials.copy(bearerToken = "")
            CredentialKind.JUMP_PASSWORD -> credentials.copy(jumpPassword = "")
        }
        clearVerifyResult()
    }

    /** 凭证种类（UI 用同一套枚举渲染"清除"按钮）。 */
    enum class CredentialKind { PASSWORD, PRIVATE_KEY, PASSPHRASE, SECRET_KEY, SESSION_TOKEN, BEARER_TOKEN, JUMP_PASSWORD }



    // ─────────────────────────── 交互：协议 spec ───────────────────────────

    fun setSftpAuth(auth: SftpAuth) {
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(auth = auth))
        clearVerifyResult()
    }

    fun setHostKeyPolicy(policy: HostKeyPolicy) {
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(hostKeyPolicy = policy))
        clearVerifyResult()
    }

    fun setHostKeySha256(value: String) {
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(hostKeySha256 = value.trim()))
        clearVerifyResult()
    }

    fun setJumpHost(raw: String) {
        val current = config.sftp ?: ProtocolSpec.Sftp()
        val parsed = JumpHost.parse(raw)
        val next = if (parsed.isConfigured) {
            // 保留已填的 useKey（用户可能在表单里点过"用私钥"）。
            parsed.copy(useKey = current.jump?.useKey ?: parsed.useKey)
        } else {
            null
        }
        config = config.withSpec(current.copy(jump = next))
        clearVerifyResult()
    }

    fun setJumpUseKey(useKey: Boolean) {
        val current = config.sftp ?: return
        val jump = current.jump ?: return
        config = config.withSpec(current.copy(jump = jump.copy(useKey = useKey)))
        clearVerifyResult()
    }

    fun setSmbShare(value: String) {
        config = config.withShare(RemoteNameCleaner.clean(value, RemoteProtocol.SMB).name.ifEmpty { value })
        clearVerifyResult()
    }

    fun setSmbDomain(value: String) {
        config = config.withSpec((config.smb ?: ProtocolSpec.Smb()).copy(domain = value.trim()))
        clearVerifyResult()
    }

    /**
     * SMB 用户名输入：**同时**处理 `DOMAIN\user` 形态（规格表三种写法之一）。
     *
     * 用户粘 `WORKGROUP\alice` 时，config.user 存 `alice`，spec.drillDownDomain 存
     * `WORKGROUP`，domain 字段保持用户自己填的（优先）。这样界面上一眼就能看出
     * "域从哪来的"。
     */
    fun setSmbUser(value: String) {
        val (domain, user) = SmbDomain.splitUser(value)
        config = config.withUser(user)
            .withSpec((config.smb ?: ProtocolSpec.Smb()).copy(drillDownDomain = domain))
        clearVerifyResult()
    }

    fun setSmbDialect(dialect: SmbDialect) {
        config = config.withSpec((config.smb ?: ProtocolSpec.Smb()).copy(dialect = dialect))
        clearVerifyResult()
    }

    fun setSmbSigning(signing: SmbSigning) {
        config = config.withSpec((config.smb ?: ProtocolSpec.Smb()).copy(signing = signing))
        clearVerifyResult()
    }

    fun setSmbEncryption(encryption: SmbEncryption) {
        config = config.withSpec((config.smb ?: ProtocolSpec.Smb()).copy(encryption = encryption))
        clearVerifyResult()
    }

    fun setSmbGuest(guest: Boolean) {
        config = config.withSpec((config.smb ?: ProtocolSpec.Smb()).copy(guest = guest))
        if (guest) {
            // Guest 登录不需要凭证：清掉，避免"看起来填了密码但实际上没用"。
            credentials = RemoteCredentials()
            config = config.withUser("")
        }
        clearVerifyResult()
    }

    fun setDavBase(path: String) {
        config = config.withBasePath(path)
    }

    fun setDavAuth(auth: DavAuth) {
        config = config.withSpec((config.dav ?: ProtocolSpec.WebDav()).copy(auth = auth))
        clearVerifyResult()
    }

    fun setDavFollowRedirects(value: Boolean) {
        config = config.withSpec((config.dav ?: ProtocolSpec.WebDav()).copy(followRedirects = value))
        clearVerifyResult()
    }

    fun setDavDepth(depth: Int) {
        config = config.withSpec((config.dav ?: ProtocolSpec.WebDav()).copy(depth = RemoteConfig.coerceDepth(depth)))
        clearVerifyResult()
    }

    /**
     * 分块上传阈值（规格表：Nextcloud/ownCloud 的大文件必须分块）。
     *
     * 输入是 MB，存档是字节（`0` = 不分块）。上限 10GB —— 再大就该提示用户
     * 换成桌面客户端了。
     */
    fun setDavChunkThresholdMb(mb: Int) {
        val bytes = if (mb <= 0) 0L else (mb.toLong() * 1024L * 1024L).coerceAtMost(10L * 1024 * 1024 * 1024)
        config = config.withSpec((config.dav ?: ProtocolSpec.WebDav()).copy(chunkThresholdBytes = bytes))
    }

    /** 点 WebDAV 预设模板：填 URL（含 scheme + 端口 + 路径 + 域名）。 */
    fun applyDavPreset(preset: DavPreset) {
        config = config.withSpec((config.dav ?: ProtocolSpec.WebDav()).copy(preset = preset))
        applyUrl(preset.url(config.host, config.user))
    }

    fun setDavAcceptInvalidCert(value: Boolean) {
        config = config.withSpec((config.dav ?: ProtocolSpec.WebDav()).copy(acceptInvalidCert = value))
    }

    fun setFtpAcceptInvalidCert(value: Boolean) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(acceptInvalidCert = value))
    }

    fun setFtpCertFingerprint(value: String) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(certFingerprint = value.trim().uppercase()))
    }

    fun setFtpAnonymous(value: Boolean) {
        val current = config.ftp ?: return
        config = config.withSpec(current.copy(anonymous = value))
        if (value) {
            // 匿名登录不发送用户填的凭证：清掉，避免"填了但没用"的困惑。
            credentials = credentials.copy(password = "")
            config = config.withUser(current.anonymousUser)
        } else {
            config = config.withUser("")
        }
        clearVerifyResult()
    }

    fun setFtpPassive(value: Boolean) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(passive = value))
        clearVerifyResult()
    }

    fun setFtpEpsv(value: Boolean) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(epsv = value))
        clearVerifyResult()
    }

    fun setFtpDataChannel(value: FtpDataChannel) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(dataChannel = value))
        clearVerifyResult()
    }

    fun setFtpEncoding(value: FileNameEncoding) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(encoding = value))
    }

    fun setFtpListing(value: FtpListingStrategy) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(listing = value))
    }

    fun setFtpKeepAliveSeconds(seconds: Int) {
        config = config.withSpec((config.ftp ?: ProtocolSpec.Ftp()).copy(keepAliveSeconds = RemoteConfig.coerceKeepAlive(seconds)))
    }

    fun setSftpEncoding(value: FileNameEncoding) {
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(encoding = value))
    }

    fun setSftpConcurrency(value: Int) {
        config = config.withSpec((config.sftp ?: ProtocolSpec.Sftp()).copy(channelConcurrency = RemoteConfig.coerceSftpConcurrency(value)))
    }

    fun setS3EndpointValue(raw: String) {
        // Endpoint 是一个完整 URL（用户规格表：MinIO `http://ip:9000`）。复用同一套解析，
        // 但**只**取 host / port / scheme，不碰 bucket 与 prefix。
        val parsed = RemoteUrlParser.parse(raw, RemoteProtocol.S3)
        var next = config
        if (parsed.host.isNotBlank()) next = next.copy(host = parsed.host)
        if (parsed.port > 0) next = next.copy(port = parsed.port)
        val s3 = next.s3 ?: ProtocolSpec.S3()
        next = next.withSpec(
            s3.copy(
                secureEndpoint = parsed.secure,
                endpoint = if (parsed.secure) "https://${parsed.host}:${next.effectivePort}" else "http://${parsed.host}:${next.effectivePort}",
            ),
        )
        config = next
        addressText = initialAddress(config)
        clearVerifyResult()
    }

    fun setS3Region(value: String) {
        config = config.withRegion(value)
        clearVerifyResult()
    }

    fun setS3Bucket(value: String) {
        config = config.withBucket(value)
        clearVerifyResult()
    }

    fun setS3Prefix(value: String) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(prefix = value))
        addressText = initialAddress(config)
    }

    fun setS3Addressing(addressing: S3Addressing) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(addressing = addressing))
        clearVerifyResult()
    }

    fun setS3Signature(signature: S3Signature) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(signature = signature))
        clearVerifyResult()
    }

    fun setS3SecureEndpoint(secure: Boolean) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(secureEndpoint = secure))
        addressText = initialAddress(config)
        clearVerifyResult()
    }

    fun setS3TlsVerify(verify: Boolean) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(tlsVerify = verify))
    }

    fun setS3SessionTokenEnabled(enabled: Boolean) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(useSessionToken = enabled))
        clearVerifyResult()
    }

    fun setS3PresignSeconds(seconds: Int) {
        config = config.withSpec(
            (config.s3 ?: ProtocolSpec.S3()).copy(presignValiditySeconds = seconds.coerceIn(60, 604_800)),
        )
    }

    fun setS3MultipartMb(mb: Int) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(multipartSizeMb = mb.coerceIn(5, 5120)))
    }

    fun setS3Concurrency(value: Int) {
        config = config.withSpec((config.s3 ?: ProtocolSpec.S3()).copy(concurrency = RemoteConfig.coerceConcurrency(value)))
    }

    // ─────────────────────────── 验证 / 探测 ───────────────────────────

    fun markVerifying(verifying: Boolean) {
        this.verifying = verifying
        if (!verifying) return
        verifyResult = null
    }

    fun onVerifyOutcome(outcome: VerifyOutcome) {
        verifying = false
        verifyResult = outcome
        if (outcome is VerifyOutcome.Success) {
            outcome.observedFingerprint?.takeIf { it.isNotBlank() }?.let { observedFingerprint = it }
        }
    }

    /** 把观察到的指纹**固定**进配置（用户点了"信任并固定"）。 */
    fun pinObservedFingerprint() {
        val fingerprint = observedFingerprint ?: return
        when (config.protocol) {
            RemoteProtocol.FTP, RemoteProtocol.FTPS -> setFtpCertFingerprint(fingerprint)
            RemoteProtocol.SFTP -> setHostKeySha256(fingerprint)
            RemoteProtocol.WEBDAV -> {
                // WebDAV 的证书指纹本轮只展示（配置里没有对应字段）——
                // 与其悄悄丢掉，不如留着让界面说明"仅本次会话可见"。
            }
            else -> Unit
        }
    }

    /** 丢弃观察到的指纹（用户核对后认为不对）。 */
    fun dismissObservedFingerprint() {
        observedFingerprint = null
    }

    /** 该指纹是否**已经**被固定进配置（决定还要不要显示"信任并固定"）。 */
    fun pinnedFingerprint(): Boolean {
        val observed = observedFingerprint ?: return false
        return when (config.protocol) {
            RemoteProtocol.FTP, RemoteProtocol.FTPS -> config.ftp?.certFingerprint == observed
            RemoteProtocol.SFTP -> config.sftp?.hostKeySha256 == observed
            else -> false
        }
    }

    /** 改动任何连接字段都让上次验证结论过期。 */
    private fun clearVerifyResult() {
        verifyResult = null
    }

    fun markDiscoveringShares(discovering: Boolean) {
        discoveringShares = discovering
        if (discovering) discoverError = null
    }

    fun onSharesDiscovered(shares: List<String>) {
        discoveringShares = false
        discoveredShares = shares
        discoverError = null
    }

    fun markDiscoveringBuckets(discovering: Boolean) {
        discoveringBuckets = discovering
        if (discovering) discoverError = null
    }

    fun onBucketsDiscovered(buckets: List<String>) {
        discoveringBuckets = false
        discoveredBuckets = buckets
        discoverError = null
    }

    fun onDiscoverFailed(message: String) {
        discoveringShares = false
        discoveringBuckets = false
        discoverError = message
    }

    // ─────────────────────────── 保存 ───────────────────────────

    /**
     * 保存：凭证 → Keystore，config → ref + 状态。
     *
     * @return 真正要落 [com.cufiles.data.RemoteStoreStore] 的配置；`null` = 被拒
     *   （必填不齐 / 不支持的选项）。失败原因写在 [saveError]。
     */
    fun prepareSave(): RemoteConfig? {
        val blocked = config.unsupportedReason()
        if (blocked != null) {
            saveError = blocked
            return null
        }
        // 必填校验要**带上**当前内存里的凭证（见 [effectiveConfig]）。
        val effective = effectiveConfig
        val stillMissing = effective.missingRequiredFields()
        if (stillMissing.isNotEmpty()) {
            saveError = "还需要填写：" + stillMissing.joinToString("、")
            return null
        }
        saveError = null
        return effective
    }

    /**
     * 保存成功之后：把 ref / 状态写进配置并复位"新建"标志。
     *
     * 由 UI 在 [SecureCredentialStore.save] 之后调用。
     */
    fun onSaved(ref: String): RemoteConfig {
        val saved = config.withCredential(ref, mergeState(config.credentialState, credentials.state()))
        config = saved
        return saved
    }

    /** `RemoteConfig.draft` 的便捷包装（新建表单）。 */
    companion object {

        /** 主密码框的可见性键（它就是 [passwordVisible]，保持与旧代码同源）。 */
        const val SECRET_PASSWORD: String = "password"
        const val SECRET_PASSPHRASE: String = "passphrase"
        const val SECRET_KEY_TEXT: String = "privateKey"
        const val SECRET_ACCESS_KEY: String = "secretKey"
        const val SECRET_SESSION_TOKEN: String = "sessionToken"
        const val SECRET_BEARER: String = "bearerToken"
        const val SECRET_JUMP_PASSWORD: String = "jumpPassword"

        /**
         * 地址框的初始文本：**`地址:端口`（不带协议前缀）**，新建显示空。
         *
         * ## 0.1.23 用户第 8 条
         *
         * 用户原话：「**那个地址栏只需要地址加端口就行（或者不加端口），不要保存后
         * 还带个协议前缀在上面**」。
         *
         * 上一版这里返回 `config.urlFor()`（`sftp://host:22/`）—— 于是"保存后再打开
         * 编辑"看到的地址栏里挂着一个 `sftp://`。用户要的是 `host:22`。
         *
         * ⚠️ **只改显示，不改请求**：`urlFor()` 仍然返回完整 URL，它给
         * `RemoteProbeRunner` / 各协议客户端 / 临时连接解析用（见
         * `RemoteConfig.addressDisplay()` 的推导表）。地址栏**输入**也仍然接受
         * 完整 URL（`RemoteUrlParser.parse` 会拆 scheme），所以粘
         * `sftp://root@host:22/` 进来照样能用 —— 只是**回填的规范形态**不带 scheme 了。
         *
         * 新建时不预填 `192.168.0.1:21` —— 空着才看得到 `必填` 灰字。
         */
        fun initialAddress(config: RemoteConfig): String = config.addressFieldText()

        /** 合并两份凭证状态（"已保存的" ∪ "本次新填的"）。 */
        fun mergeState(saved: CredentialState, current: CredentialState): CredentialState = CredentialState(
            hasPassword = saved.hasPassword || current.hasPassword,
            hasPrivateKey = saved.hasPrivateKey || current.hasPrivateKey,
            hasPassphrase = saved.hasPassphrase || current.hasPassphrase,
            hasSecretKey = saved.hasSecretKey || current.hasSecretKey,
            hasSessionToken = saved.hasSessionToken || current.hasSessionToken,
            hasBearerToken = saved.hasBearerToken || current.hasBearerToken,
        )

        /** 新建一个表单状态（新建一条配置）。 */
        fun forNew(protocol: RemoteProtocol, id: String): RemoteFormState =
            RemoteFormState(initial = RemoteConfig.draft(protocol, id = id), isNew = true)
    }
}

/**
 * 一次「验证连接」的结果。
 *
 * 刻意分成 [Success] / [Failure] 两态而不是 `Boolean`：失败必须带上**具体原因**
 * （认证失败 / 连接超时 / 证书问题），否则用户只能盲改。
 */
sealed interface VerifyOutcome {

    /**
     * 成功。
     *
     * @property root 服务器给的**实际**根目录（可能被 chroot 到别处）。
     * @property observedFingerprint 连接时观察到的服务器指纹（FTPS 证书 / SFTP 主机密钥的
     *   SHA-256）。只有"勾了接受自签证书"（FTPS）或 TOFU/PINNED 策略（SFTP）时才有；
     *   界面用它显示"首次连接，请核对指纹"。
     */
    data class Success(
        val root: String,
        val observedFingerprint: String? = null,
    ) : VerifyOutcome

    /** 失败。[message] 是面向用户的中文短句。 */
    data class Failure(val message: String) : VerifyOutcome
}
