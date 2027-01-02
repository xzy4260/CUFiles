package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID

/**
 * 一条已保存的网络存储配置（1.5.0 用户第 10 条，1.6.0 按五份协议规格表重做）。
 *
 * ## 1.6.0 的结构：**公共 + 类型化 spec + 凭证引用**
 *
 * ```
 * RemoteConfig
 * ├── id / protocol / host / port / user / accessKey   ← 寻址（每条协议都要）
 * ├── common: RemoteCommon                            ← 公共字段（别名/颜色/只读/起始目录/超时/并发/代理）
 * ├── spec:   ProtocolSpec（sealed）                   ← 协议特有字段（Ftp/Sftp/Smb/WebDav/S3）
 * ├── credentialRef: String?                          ← 凭证在 Keystore 里的名字
 * └── credentialState: CredentialState                ← 只告诉 UI「哪几份凭证已保存」，不含值
 * ```
 *
 * 1.5.0 是 22 字段的扁平 data class，注释里给的理由是「切协议时 Compose 状态不重建」。
 * 那条理由**不再成立**：用户把五份规格表拍下来之后，字段的数量与语义差异
 * （SMB 的共享名、S3 的寻址方式、WebDAV 的认证方式…）已经大到扁平模型会制造
 * 真 bug —— 典型的是「换协议后旧协议的字段残留、并且照样被写进存档」。
 * 现在换协议 = 换一个 `spec` 对象，公共字段原地保留，`remember` 的 key 是公共字段。
 *
 * ## 凭证**不在**这里
 *
 * 用户规格表原话：*「保存到 Keychain/Keystore，别放明文 config」*。
 * 因此本类只有 [credentialRef]（一个没有密钥就毫无意义的随机串）与
 * [credentialState]（几个布尔）。真正的密文在 [SecureCredentialStore]。
 *
 * ## 可序列化：**百分号编码的 key=value 记录**
 *
 * 沿用 1.5.0 的方案（理由见 `docs/T1-REMOTE-STORAGE.md`）：`URLEncoder`/`URLDecoder`
 * 在 JVM 与 Android 上都是真实实现（不是桩），因此编码/解码能被单测完整往返验证；
 * 而 `org.json` 在 JVM 单测里是桩（实测 7 条断言 NPE）。
 *
 * **前向兼容**：解码时任何缺失字段都取默认值、任何无法识别的枚举退回默认、
 * 任何类型不符都吞掉 —— 一条坏记录绝不能让整个网络分组消失。
 *
 * @property id 稳定标识（UUID）。侧栏长按编辑、后台连接取消都按它定位。
 * @property protocol 协议（由 spec 推导，但**显式存一份**：老存档里没有 spec 时
 *   只有它可用，且解码后要校验 spec 与它是否一致）。
 * @property host 主机名 / IP / S3 endpoint 主机。**不含** scheme 与路径。
 * @property port 端口；`0` = 用协议默认端口（见 [effectivePort]）。
 * @property user 用户名（SMB 的 `DOMAIN\user` 形态由 spec 拆解，这里存原样）。
 * @property accessKey S3 的 Access Key ID。它**不是**密钥（AWS 文档明确它是标识符），
 *   所以留在配置里便于展示"用哪个 key 连的"；Secret / Session Token 在 Keystore。
 * @property credentialRef 凭证在 Keystore 里的引用；`null` = 还没存过凭证。
 * @property credentialState 已保存的凭证种类（只有布尔，没有值）。
 */
data class RemoteConfig(
    val id: String,
    val protocol: RemoteProtocol,
    val host: String = "",
    val port: Int = 0,
    val user: String = "",
    val accessKey: String = "",
    val common: RemoteCommon = RemoteCommon(),
    val spec: ProtocolSpec = ProtocolSpec.draftFor(protocol),
    val credentialRef: String? = null,
    val credentialState: CredentialState = CredentialState(),
) {

    // ───────────────────────────── 派生：寻址 ─────────────────────────────

    /**
     * 实际使用的端口。
     *
     * 四件事在这里一次性处理掉（1.5.0 只处理了第三件）：
     * 1. **协议变体默认值**：隐式 FTPS 恒 990 —— 取决于 spec；
     * 2. **WebDAV / S3 的端口跟着 scheme 走**（用户规格表：WebDAV「端口从 URL 解析，
     *    不要再给单独端口框」）。因此当端口还停留在"另一个 scheme 的默认值"时
     *    （https 却填 80 / http 却填 443），就按 scheme 纠正 —— 否则
     *    `https://host:80` 会去 80 上做 TLS 握手，必然失败；
     * 3. **用户填 0**（或存档坏值）→ 用默认；
     * 4. **越界**（<1 / >65535）→ 用默认。
     */
    val effectivePort: Int
        get() {
            val fallback = PortDefaults.of(protocol, spec)
            if (!PortDefaults.isValid(port)) return fallback
            // WebDAV / S3：端口由 scheme 决定，80/443 是同一个字段的两个取值。
            if (protocol == RemoteProtocol.WEBDAV || protocol == RemoteProtocol.S3) {
                val https = scheme == "https"
                if (https && port == PortDefaults.HTTP) return PortDefaults.HTTPS
                if (!https && port == PortDefaults.HTTPS) return PortDefaults.HTTP
            }
            return port
        }

    /** 隐式 FTPS 必须走 990：对端在 21 上等明文，握手必失败。 */
    val forcesImplicitTlsPort: Boolean
        get() = spec is ProtocolSpec.Ftp && spec.encryption == FtpEncryption.IMPLICIT_TLS

    /** URL scheme（决定 [urlFor] 与 WebDAV / S3 的 endpoint 协议）。 */
    val scheme: String
        get() = when (protocol) {
            RemoteProtocol.FTP, RemoteProtocol.FTPS ->
                if (spec is ProtocolSpec.Ftp && spec.encryption == FtpEncryption.IMPLICIT_TLS) "ftps" else "ftp"
            RemoteProtocol.SFTP -> "sftp"
            RemoteProtocol.SMB -> "smb"
            RemoteProtocol.ONEDRIVE -> "onedrive"
            RemoteProtocol.WEBDAV -> if (spec is ProtocolSpec.WebDav && spec.secure) "https" else "http"
            RemoteProtocol.S3 -> if (spec is ProtocolSpec.S3 && spec.secureEndpoint) "https" else "http"
        }

    /** 界面显示名：用户填了名字就用它，否则退回 `协议 主机` / `协议 bucket`。 */
    val displayName: String
        get() = common.name.ifBlank {
            if (protocol == RemoteProtocol.ONEDRIVE) return user.ifBlank { "OneDrive" }
            val hostPart = when {
                protocol == RemoteProtocol.S3 && spec is ProtocolSpec.S3 && spec.bucket.isNotBlank() ->
                    spec.bucket
                host.isNotBlank() -> host
                else -> "未命名"
            }
            "${protocol.displayName} · $hostPart"
        }

    // ───────────────────────────── 派生：typd spec 便捷访问 ─────────────────────────────

    val ftp: ProtocolSpec.Ftp? get() = spec as? ProtocolSpec.Ftp
    val sftp: ProtocolSpec.Sftp? get() = spec as? ProtocolSpec.Sftp
    val smb: ProtocolSpec.Smb? get() = spec as? ProtocolSpec.Smb
    val dav: ProtocolSpec.WebDav? get() = spec as? ProtocolSpec.WebDav
    val s3: ProtocolSpec.S3? get() = spec as? ProtocolSpec.S3

    /** FTP 的 TLS 模式（明文时 `null`）。 */
    val tlsMode: TlsMode? get() = ftp?.encryption?.tlsMode

    /** 是否走 TLS（FTPS / WebDAV-https / S3-https）。 */
    val isSecure: Boolean
        get() = when (protocol) {
            RemoteProtocol.FTPS, RemoteProtocol.ONEDRIVE -> true
            RemoteProtocol.WEBDAV -> dav?.secure == true
            RemoteProtocol.S3 -> s3?.secureEndpoint == true
            else -> false
        }

    /**
     * 该配置的**协议层根路径**（已规整、恒以 `/` 开头）。
     *
     * SFTP 的 `~` 单独处理：家目录的真实路径要到连接时才知道（`pwd`），
     * 因此在配置层面它退化成 `/` —— 界面上的地址显示 `sftp://host:22/`，
     * 而不是一个看起来像目录名的 `/~`（那是**错误**地址：服务器上真有个叫 `~`
     * 的目录才会那样）。真正的 `~` 由 [ProtocolSpec.Sftp.startDir] 保存并在
     * `SftpRemoteClient.resolveStartDir` 里解析。
     */
    val normalizedRoot: String
        get() = when (protocol) {
            // SMB：共享内子路径。
            RemoteProtocol.SMB -> RemoteConfig.normalizeRemote(smb?.subPath ?: "/")
            // S3：「目录」只是 key 前缀。
            RemoteProtocol.S3 -> RemoteConfig.normalizeRemote(s3?.prefix ?: "/")
            // WebDAV：基路径 + 起始目录。
            RemoteProtocol.WEBDAV -> RemoteConfig.normalizeRemote(
                RemoteConfig.joinRemote(dav?.basePath.orEmpty(), common.startDir),
            )
            // SFTP：`~` 表示"家目录，连上才知道"，配置层按根处理。
            RemoteProtocol.SFTP -> {
                val start = common.startDir
                if (start == "~" || start.startsWith("~/")) "/" else RemoteConfig.normalizeRemote(start)
            }
            else -> RemoteConfig.normalizeRemote(common.startDir)
        }

    /** 只读模式是否**禁止写操作**（用户规格表：只读开关，防误删）。 */
    val allowsWrites: Boolean get() = !common.readOnly

    // ───────────────────────────── 派生：兼容旧口径 ─────────────────────────────

    /**
     * 起始目录 / 根目录（1.5.0 叫 `rootDir`；SMB 下仍是共享内子路径）。
     *
     * 与 [normalizedRoot] 的差别只在 SFTP：这里返回用户填的**原样**
     * （可能是 `~`），而 `normalizedRoot` 是"能拿去做路径运算"的形态。
     */
    val rootDir: String
        get() = when (protocol) {
            RemoteProtocol.SMB -> smb?.subPath ?: "/"
            RemoteProtocol.S3 -> s3?.prefix ?: "/"
            RemoteProtocol.SFTP -> common.startDir.ifBlank { "~" }
            else -> common.startDir
        }

    /** SMB 共享名（其它协议为空串）。 */
    val share: String get() = smb?.share.orEmpty()

    /** S3 bucket（其它协议为空串）。 */
    val bucket: String get() = s3?.bucket.orEmpty()

    /** S3 区域。 */
    val region: String get() = s3?.region ?: ProtocolSpec.S3_DEFAULT_REGION

    /** WebDAV 基路径。 */
    val basePath: String get() = dav?.basePath.orEmpty()

    /** SMB 域（独立字段优先，其次从用户名里拆）。 */
    val domain: String get() = smb?.effectiveDomain.orEmpty()

    /** FTP 被动模式。 */
    val passiveMode: Boolean get() = ftp?.passive ?: true

    /** 是否接受无效证书（FTPS / WebDAV / S3 各自的开关收敛成一个读法）。 */
    val acceptInvalidCert: Boolean
        get() = when (protocol) {
            RemoteProtocol.FTPS -> ftp?.acceptInvalidCert == true
            RemoteProtocol.WEBDAV -> dav?.acceptInvalidCert == true
            RemoteProtocol.S3 -> s3?.tlsVerify == false
            else -> false
        }

    /** 连接超时。 */
    val connectTimeoutMs: Int get() = common.connectTimeoutMs

    /** S3 是否 path-style（兼容 1.5.0 的读法）。 */
    val pathStyle: Boolean
        get() = s3?.addressing?.resolve(host) == S3Addressing.PATH

    // ───────────────────────── 1.7.x：侧栏显示偏好 / 临时连接 ─────────────────────────

    /**
     * 「在侧拉栏隐藏地址」开关（规格 `网络存储配置.txt`：六个协议共同的胶囊开关）。
     *
     * 读法放在这里而不是让界面各自写 `common.hideAddressInSidebar`：
     * 侧栏（列表项）、表单（开关本身）、以及将来的其它消费点都用同一个名字，
     * 避免"一处在读 hideAddress、另一处读 sidebarHidden"这类各改一次的问题。
     */
    val hidesAddressInSidebar: Boolean
        get() = common.hideAddressInSidebar

    /** 备注（规格里各协议的「备注」）。它就是显示名称，不另存一份。 */
    val remark: String
        get() = common.name

    /**
     * 连接时**实际发送**的用户名（用户规格 `网络存储配置.txt` 的"不填就用某某"）。
     *
     * | 协议 | 空用户名时 |
     * |---|---|
     * | FTP / FTPS | `anonymous`（RFC 1635） |
     * | SMB | `anonymous`（来宾/匿名共享） |
     * | SFTP | `root` |
     * | WebDAV | 空（匿名只读目录是合法形态，不要替用户编一个） |
     * | S3 | 空（S3 用 Access Key，不用用户名） |
     *
     * ## 为什么是"连接时"而不是"保存时把默认值写进 config"
     *
     * 写进 config 会让界面上那个框**自己冒出** `anonymous` 四个字：用户明明没填，
     * 却看到一条看不出是"默认值"还是"自己填的"的值；改回来又得先删掉它。
     * 规格的措辞是"**不填则用** anonymous"——默认值是**行为**，不是**数据**。
     * 因此 config 里保持空串，连接前由这里补默认值。
     *
     * ⚠️ 协议层（[FtpRemoteClient] / [SmbRemoteClient] / [SftpRemoteClient]）**必须**
     * 读这个属性而不是 `user`，否则"不填用户名"会在登录时发空串并被服务器拒绝。
     */
    val loginUser: String
        get() = user.ifBlank {
            when (protocol) {
                RemoteProtocol.FTP, RemoteProtocol.FTPS -> ANONYMOUS_USER
                RemoteProtocol.SMB -> ANONYMOUS_USER
                RemoteProtocol.SFTP -> "root"
                RemoteProtocol.WEBDAV, RemoteProtocol.S3, RemoteProtocol.ONEDRIVE -> ""
            }
        }

    /**
     * 这条配置是否来自面包屑的**临时连接**（不落盘、只在「后台连接」分组里出现）。
     *
     * 用户原话：*「并也同步显示在侧拉栏的后台连接分组，并标注**临时连接**」*。
     */
    val isTemporary: Boolean
        get() = common.temporary

    // ───────────────────────────── 地址显示 ─────────────────────────────

    /**
     * 输入框 / 路径栏要显示的完整地址，形如 `ftp://192.168.0.1:22/sdcard/`。
     *
     * 几条刻意保留的 1.5.0 决定（用户当时逐字要求的）：
     * - **端口恒显示**（即使默认）：用户要靠它确认连的是哪台机器的哪个服务；
     * - **路径以 `/` 结尾**（用户例子 `ftp://192.168.0.1:22/sdcard/`）；
     * - SMB 显示成 `smb://host:445/share/子目录`，S3 显示成 `https://host:443/bucket/前缀`；
     * - **不含用户名密码**：这是会显示在界面上的字符串。
     *
     * @param path 要显示的路径；`null`（默认）表示用 [normalizedRoot]。
     */
    fun urlFor(path: String? = null): String {
        val target = path ?: normalizedRoot
        if (protocol == RemoteProtocol.ONEDRIVE) return "onedrive://$id${normalizeRemote(target)}"
        val authority = buildString {
            append(scheme)
            append("://")
            append(host.ifBlank { "<未填写主机>" })
            append(':')
            append(effectivePort)
        }
        val pathPart = when (protocol) {
            RemoteProtocol.SMB -> {
                val base = if (share.isBlank()) "" else "/$share"
                val sub = target.trim().trim('/')
                if (sub.isEmpty()) "$base/" else "$base/$sub/"
            }
            RemoteProtocol.S3 -> {
                val base = if (bucket.isBlank()) "" else "/$bucket"
                val sub = target.trim().trim('/')
                if (sub.isEmpty()) "$base/" else "$base/$sub/"
            }
            else -> target
        }
        val trimmedPath = pathPart.trim('/')
        val normalizedPath = if (trimmedPath.isEmpty()) "/" else "/$trimmedPath/"
        return authority + normalizedPath
    }

    /**
     * **地址栏 / 列表副标题**用的显示形态：只保留 `地址:端口`（可带路径），**不带协议前缀**。
     *
     * ## 0.1.23 用户第 8 条
     *
     * 用户原话：
     *
     * > **那个地址栏只需要地址加端口就行（或者不加端口），不要保存后还带个协议前缀在上面**
     *
     * ## 为什么这不是"把 urlFor() 改掉"
     *
     * [urlFor] 返回的是**完整 URL**（`sftp://root@host:55025/`），它有两个消费者：
     *
     * | 消费者 | 需要什么 | 为什么 |
     * |---|---|---|
     * | 连接 / 请求（`RemoteProbeRunner`、各 `xxxRemoteClient`） | **完整 URL** | 协议层要 scheme 才能决定 TLS / 端口 / 解析路径；临时连接的地址栏输入框也要能接受完整 URL |
     * | 地址输入框（编辑时的**显示值**）、侧栏副标题 | **`地址:端口` 或 `host:port/path`** | 协议已经由上方那个协议徽章 / 当前选中的协议表达了，同一个信息说两遍是噪音 |
     *
     * 所以这里是**新增一个显示用函数**，而不是改 [urlFor] 的语义 ——
     * 这正是"存储/显示"与"请求"的分离。把 `urlFor` 改成不带 scheme 会直接打断
     * SFTP / FTPS / WebDAV / S3 的握手（`RemoteTempConnect.parse` 也靠它判断协议）。
     *
     * ## 形态
     *
     * | 协议 | `urlFor()` | `addressDisplay()` |
     * |---|---|---|
     * | SFTP `root@host:55025/` | `sftp://host:55025/` | `host:55025` |
     * | FTP 默认端口 | `ftp://nas.local:21/` | `nas.local:21` |
     * | FTPS 带路径 | `ftps://nas.local:990/sdcard/` | `nas.local:990/sdcard` |
     * | SMB | `smb://nas:445/share/` | `nas:445/share` |
     * | S3 | `https://host:443/bucket/` | `host:443/bucket` |
     *
     * 尾斜杠去掉（地址栏里它是噪音，路径本身以 `/` 开头已经表达了层级）。
     */
    fun addressDisplay(): String {
        val authority = buildString {
            append(host.ifBlank { "<未填写主机>" })
            append(':')
            append(effectivePort)
        }
        val pathPart = when (protocol) {
            RemoteProtocol.SMB -> {
                val base = if (share.isBlank()) "" else "/$share"
                val sub = normalizedRoot.trim().trim('/')
                if (sub.isEmpty()) base else "$base/$sub"
            }
            RemoteProtocol.S3 -> {
                val base = if (bucket.isBlank()) "" else "/$bucket"
                val sub = normalizedRoot.trim().trim('/')
                if (sub.isEmpty()) base else "$base/$sub"
            }
            else -> normalizedRoot.trimEnd('/')
        }
        return authority + pathPart
    }

    /**
     * 地址输入框的**初始显示值**：`host:port`（不带协议前缀），没有主机时为空。
     *
     * 与 [addressDisplay] 的区别只有一个：主机未填时返回**空串**（而不是
     * `<未填写主机>` 那个占位）—— 输入框空着才看得到 `必填` 灰字。
     */
    fun addressFieldText(): String = if (host.isBlank()) "" else addressDisplay()

    // ───────────────────────────── 变更（换协议 / 改字段）─────────────────────────────

    /** 换协议：**重建 spec**，公共字段与寻址字段原地保留。 */
    fun withProtocol(next: RemoteProtocol): RemoteConfig {
        if (next == protocol) return this
        // 端口：只有当前端口还是"旧协议的默认值"时才跟着换（用户自定义端口要保住）。
        val wasDefault = port == 0 || port == PortDefaults.of(protocol, spec)
        val nextSpec = ProtocolSpec.draftFor(next)
        return copy(
            protocol = next,
            spec = nextSpec,
            port = if (wasDefault) PortDefaults.of(next, nextSpec) else port,
            // 凭证对不同协议意义不同：ref 保留（凭证存储里按协议分槽），但状态要清空，
            // 否则 UI 会在 FTP 上显示"S3 Secret 已保存"。
            credentialState = CredentialState(),
        )
    }

    /** 换 FTP 加密方式（**同时按规格表自动改端口**）。 */
    fun withFtpEncryption(next: FtpEncryption): RemoteConfig {
        val current = ftp ?: return this
        val previousDefault = current.encryption.port
        val nextSpec = current.copy(encryption = next)
        return copy(
            protocol = RemoteProtocol.ofFtpEncryption(next),
            spec = nextSpec,
            port = PortDefaults.portAfterEncryptionChange(port, previousDefault, next),
        )
    }

    /** 替换 spec（同协议内改字段；协议不同则同时更新 protocol）。 */
    fun withSpec(next: ProtocolSpec): RemoteConfig =
        if (next.protocol == protocol) copy(spec = next) else copy(protocol = next.protocol, spec = next)

    fun withHost(value: String): RemoteConfig = copy(host = value.trim())

    fun withPort(value: Int): RemoteConfig = copy(port = value)

    fun withUser(value: String): RemoteConfig = copy(user = value)

    fun withAccessKey(value: String): RemoteConfig = copy(accessKey = value.trim())

    fun withName(value: String): RemoteConfig = copy(common = common.copy(name = value))

    fun withStartDir(value: String): RemoteConfig = when (protocol) {
        RemoteProtocol.SMB -> withSpec((smb ?: ProtocolSpec.Smb()).copy(subPath = value))
        RemoteProtocol.S3 -> withSpec((s3 ?: ProtocolSpec.S3()).copy(prefix = value))
        else -> copy(common = common.copy(startDir = value))
    }

    fun withShare(value: String): RemoteConfig = withSpec((smb ?: ProtocolSpec.Smb()).copy(share = value.trim()))

    fun withBucket(value: String): RemoteConfig = withSpec((s3 ?: ProtocolSpec.S3()).copy(bucket = value.trim()))

    fun withBasePath(value: String): RemoteConfig = withSpec((dav ?: ProtocolSpec.WebDav()).copy(basePath = value))

    fun withRegion(value: String): RemoteConfig =
        withSpec((s3 ?: ProtocolSpec.S3()).copy(region = value.trim().ifBlank { ProtocolSpec.S3_DEFAULT_REGION }))

    fun withReadOnly(value: Boolean): RemoteConfig = copy(common = common.copy(readOnly = value))

    /** 侧栏是否隐藏地址（规格：`在侧拉栏隐藏地址` 胶囊开关）。 */
    fun withHideAddressInSidebar(value: Boolean): RemoteConfig =
        copy(common = common.copy(hideAddressInSidebar = value))

    /** 备注（= 显示名称）。规格里的「备注」与既有「显示名称」是同一个字段。 */
    fun withRemark(value: String): RemoteConfig = withName(value)

    /** 打上 / 去掉「临时连接」标记（只在内存里，不进存档）。 */
    fun withTemporary(value: Boolean): RemoteConfig = copy(common = common.copy(temporary = value))

    fun withColorKey(value: String): RemoteConfig =
        copy(common = common.copy(colorKey = value.takeIf { it in RemoteCommon.COLOR_KEYS } ?: RemoteCommon.DEFAULT_COLOR_KEY))

    fun withCredential(ref: String?, state: CredentialState): RemoteConfig =
        copy(credentialRef = ref, credentialState = state)

    /** 复制并换一个 id（"另存为"用；编码/测试也需要它）。 */
    fun withNewId(id: String = UUID.randomUUID().toString()): RemoteConfig = copy(id = id)

    // ───────────────────────────── 校验 ─────────────────────────────

    /**
     * 该配置是否填够了**连接所必需**的字段。
     *
     * 它**不**验证连通性 —— 用户明确要求「添加时不验证连通性」。
     *
     * 1.6.0 的必填口径按五份规格表重排（每条都能在用户的表格里找到依据）：
     * - 所有协议：主机（S3 是 endpoint，AWS 可留空但 bucket 必填）；
     * - FTP：匿名登录时不需要用户名；否则用户名必填，密码可空（不少服务器允许空密码账户）；
     * - SFTP：用户名必填；**按认证方式**要求密码 / 私钥（`PASSWORD_AND_KEY` 两个都要）；
     *   固定指纹策略下必须有指纹；
     * - SMB：共享名必填；Guest 模式不要求用户名；SMB1 直接判为不可用（如实报错）；
     * - WebDAV：匿名允许（公开只读目录）；
     * - S3：bucket + accessKey + secret（secret 看 [credentialState]）。
     */
    fun missingRequiredFields(): List<String> = buildList {
        if (host.isBlank() && !(protocol == RemoteProtocol.S3 && s3?.endpoint.isNullOrBlank())) {
            add("主机")
        }
        when (protocol) {
            // FTP / FTPS / SFTP / SMB 的**用户名都不是必填**：规格 `网络存储配置.txt`
            // 逐条写着"不填则用 anonymous / root"（见 [loginUser]）。空用户名交给
            // [loginUser] 补默认值，因此这里**不能**再把它算成"缺项" ——
            // 否则用户明明可以匿名登录，保存按钮却是灰的。
            RemoteProtocol.FTP, RemoteProtocol.FTPS -> {}
            RemoteProtocol.SFTP -> {
                val sftpSpec = sftp
                when (sftpSpec?.auth ?: SftpAuth.PASSWORD) {
                    SftpAuth.PASSWORD, SftpAuth.KEYBOARD_INTERACTIVE -> {
                        if (!credentialState.hasPassword) add("密码")
                    }
                    SftpAuth.PUBLIC_KEY -> {
                        if (!credentialState.hasPrivateKey) add("私钥")
                    }
                    SftpAuth.PASSWORD_AND_KEY -> {
                        if (!credentialState.hasPrivateKey) add("私钥")
                        if (!credentialState.hasPassword) add("密码")
                    }
                }
                if (sftpSpec?.hostKeyPolicy == HostKeyPolicy.PINNED && sftpSpec.hostKeySha256.isBlank()) {
                    add("主机指纹")
                }
            }
            RemoteProtocol.SMB -> {
                val smbSpec = smb
                if (smbSpec?.share.isNullOrBlank()) add("共享名")
            }
            // WebDAV 允许匿名（公开只读目录）。
            RemoteProtocol.WEBDAV -> {}
            RemoteProtocol.ONEDRIVE -> if (!credentialState.hasSessionToken) add("Microsoft 登录")
            RemoteProtocol.S3 -> {
                val s3Spec = s3
                if (s3Spec?.bucket.isNullOrBlank()) add("Bucket")
                if (accessKey.isBlank()) add("Access Key")
                if (!credentialState.hasSecretKey) add("Secret Key")
                if (s3Spec?.useSessionToken == true && !credentialState.hasSessionToken) add("Session Token")
            }
        }
    }

    /** 是否填够了连接所需的字段。 */
    val isComplete: Boolean get() = missingRequiredFields().isEmpty()

    /**
     * 连接前的**硬性拒绝**理由（规格表里的"易错点"落地处）。
     *
     * 与 [missingRequiredFields] 的分工：那个是"还没填"，这个是"填了也没用，
     * 而且会给出误导性的错误"。例如选了 SMB1（smbj 没有 SMB1 实现）或
     * S3 SigV2（本客户端只实现 SigV4）—— 与其让用户等一次注定失败的握手，
     * 不如在这里就说清楚。
     */
    fun unsupportedReason(): String? = when (protocol) {
        RemoteProtocol.SMB -> {
            val dialect = smb?.dialect
            if (dialect != null && !dialect.supportedByLibrary) {
                "SMB1 / CIFS 不受支持（smbj 只有 SMB2/3 实现）。请把 NAS 的 SMB 最小版本调到 SMB2，或改用 SFTP"
            } else {
                null
            }
        }
        RemoteProtocol.S3 -> {
            if (s3?.signature == S3Signature.V2) {
                "Signature V2 不受支持（本客户端只实现 SigV4）。请把对象网关的签名版本调到 V4"
            } else {
                null
            }
        }
        else -> null
    }

    /**
     * 去掉凭证的副本（**只用于日志与错误信息**）。
     *
     * 1.6.0 起凭证本来就不在配置里，因此这里只剩：Access Key 打码、
     * credentialRef 打码。凭证值本身若已被调用方解密（连接时），
     * 用 [RemoteCredentials.redacted]。
     */
    fun redacted(): RemoteConfig = copy(
        accessKey = if (accessKey.isEmpty()) "" else maskKey(accessKey),
        credentialRef = if (credentialRef.isNullOrEmpty()) null else "***",
    )

    // ───────────────────────────── 序列化 ─────────────────────────────

    /** 编码成一行 `key=value&…`（存 SharedPreferences 的字符串集合）。**不含任何凭证**。 */
    fun encode(): String = buildList {
        // ── 0.1.24 t7：**写回时也不许出现 `/`**（与 decode 里的替换对称）──────
        //
        // 读取侧（[decode]）已经会把非法 id 的 `/` 替换成 `_`；这里再堵写入侧，
        // 是为了**不让新数据产生**这种 id。两侧都堵，`configIdOf` 的
        // "configId 不含 `/`"这个前提才是**结构上成立**的，而不是"大多数时候成立"。
        //
        // 为什么替换而不是抛异常：抛异常会让"保存一条网络存储"整个失败，
        // 而用户的操作本身是合法的（id 由 [newId] 生成，正常永远是 UUID）。
        // 走到这里的只可能是程序缺陷或外部干预 —— 记一条 warn，把数据救下来。
        val safeId = if (id.contains('/')) {
            id.replace('/', '_').also {
                PrivilegeLog.warn(TAG_CONFIG, "保存时配置 id 含 '/'，已替换：$id → $it")
            }
        } else {
            id
        }
        add(K_ID, safeId)
        add(K_PROTOCOL, protocol.key)
        add(K_HOST, host)
        add(K_PORT, port.toString())
        add(K_USER, user)
        add(K_ACCESS_KEY, accessKey)
        add(K_CRED_REF, credentialRef ?: "")
        // 公共字段
        add(K_NAME, common.name)
        add(K_COLOR, common.colorKey)
        add(K_READ_ONLY, common.readOnly.toString())
        add(K_START_DIR, common.startDir)
        add(K_CONNECT_TIMEOUT, common.connectTimeoutMs.toString())
        add(K_CONCURRENCY, common.concurrency.toString())
        add(K_PROXY_TYPE, common.proxy.type.key)
        add(K_PROXY_HOST, common.proxy.host)
        add(K_PROXY_PORT, common.proxy.port.toString())
        // 侧栏显示偏好（规格 `在侧拉栏隐藏地址`）。缺省 false：老存档没有这个键。
        add(K_HIDE_ADDRESS, common.hideAddressInSidebar.toString())
        // 「临时连接」**恒写 false**：它只在内存里成立（见 [RemoteCommon.temporary] 的说明）。
        add(K_TEMPORARY, "false")
        // 凭证状态（只有布尔）
        add(K_CRED_PASSWORD, credentialState.hasPassword.toString())
        add(K_CRED_PRIVATE_KEY, credentialState.hasPrivateKey.toString())
        add(K_CRED_PASSPHRASE, credentialState.hasPassphrase.toString())
        add(K_CRED_SECRET_KEY, credentialState.hasSecretKey.toString())
        add(K_CRED_SESSION_TOKEN, credentialState.hasSessionToken.toString())
        add(K_CRED_BEARER, credentialState.hasBearerToken.toString())
        // 协议 spec（按当前协议编码）
        encodeSpec(this)
    }.joinToString("&")

    /** 把一个 spec 的字段写进记录（同协议内的字段用带前缀的键）。 */
    private fun encodeSpec(out: MutableList<String>) {
        when (val s = spec) {
            is ProtocolSpec.OneDrive -> {
                out.add("onedrive.client", s.clientId)
                out.add("onedrive.drive", s.driveId)
            }
            is ProtocolSpec.Ftp -> {
                out.add(K_FTP_TLS, s.encryption.key)
                out.add(K_FTP_ANONYMOUS, s.anonymous.toString())
                out.add(K_FTP_PASSIVE, s.passive.toString())
                out.add(K_FTP_EPSV, s.epsv.toString())
                out.add(K_FTP_ENCODING, s.encoding.key)
                out.add(K_FTP_LISTING, s.listing.key)
                out.add(K_FTP_PROT, s.dataChannel.key)
                out.add(K_FTP_KEEPALIVE, s.keepAliveSeconds.toString())
                out.add(K_FTP_ACCEPT_CERT, s.acceptInvalidCert.toString())
                out.add(K_FTP_FINGERPRINT, s.certFingerprint)
            }
            is ProtocolSpec.Sftp -> {
                out.add(K_SFTP_AUTH, s.auth.key)
                out.add(K_SFTP_KEY_SOURCE, s.privateKeySource.key)
                out.add(K_SFTP_KEY_PATH, s.privateKeyPath)
                out.add(K_SFTP_HOSTKEY_POLICY, s.hostKeyPolicy.key)
                out.add(K_SFTP_HOSTKEY_SHA256, s.hostKeySha256)
                // 起始路径存在公共字段里（规格表第 0 节），这里只保留键名以便老存档读取。
                out.add(K_SFTP_ENCODING, s.encoding.key)
                out.add(K_SFTP_CONCURRENCY, s.channelConcurrency.toString())
                out.add(K_SFTP_JUMP_HOST, s.jump?.host ?: "")
                out.add(K_SFTP_JUMP_PORT, (s.jump?.port ?: 0).toString())
                out.add(K_SFTP_JUMP_USER, s.jump?.user ?: "")
                out.add(K_SFTP_JUMP_KEY, (s.jump?.useKey ?: false).toString())
            }
            is ProtocolSpec.Smb -> {
                out.add(K_SMB_SHARE, s.share)
                out.add(K_SMB_SUB_PATH, s.subPath)
                out.add(K_SMB_DOMAIN, s.domain)
                out.add(K_SMB_DRILL_DOMAIN, s.drillDownDomain)
                out.add(K_SMB_DIALECT, s.dialect.key)
                out.add(K_SMB_SIGNING, s.signing.key)
                out.add(K_SMB_ENCRYPTION, s.encryption.key)
                out.add(K_SMB_GUEST, s.guest.toString())
            }
            is ProtocolSpec.WebDav -> {
                out.add(K_DAV_BASE_PATH, s.basePath)
                out.add(K_DAV_SECURE, s.secure.toString())
                out.add(K_DAV_AUTH, s.auth.key)
                out.add(K_DAV_REDIRECTS, s.followRedirects.toString())
                out.add(K_DAV_DEPTH, s.depth.toString())
                out.add(K_DAV_CHUNK, s.chunkThresholdBytes.toString())
                out.add(K_DAV_ACCEPT_CERT, s.acceptInvalidCert.toString())
                out.add(K_DAV_PRESET, s.preset?.key ?: "")
            }
            is ProtocolSpec.S3 -> {
                out.add(K_S3_ENDPOINT, s.endpoint)
                out.add(K_S3_SECURE, s.secureEndpoint.toString())
                out.add(K_S3_REGION, s.region)
                out.add(K_S3_BUCKET, s.bucket)
                out.add(K_S3_PREFIX, s.prefix)
                out.add(K_S3_ADDRESSING, s.addressing.key)
                out.add(K_S3_SIGNATURE, s.signature.key)
                out.add(K_S3_PRESIGN, s.presignValiditySeconds.toString())
                out.add(K_S3_MULTIPART, s.multipartSizeMb.toString())
                out.add(K_S3_CONCURRENCY, s.concurrency.toString())
                out.add(K_S3_TLS_VERIFY, s.tlsVerify.toString())
                out.add(K_S3_SESSION_TOKEN, s.useSessionToken.toString())
            }
        }
    }

    private fun MutableList<String>.add(key: String, value: String) {
        add("$key=${encodeValue(value)}")
    }

    companion object {
        /** 「不填用户名就用它」的匿名用户名（规格：FTP / SMB 的 anonymous）。 */
        const val ANONYMOUS_USER: String = "anonymous"

        /** 默认连接超时：10 秒。 */
        const val DEFAULT_CONNECT_TIMEOUT_MS: Int = 10_000

        /** 允许的最短超时。 */
        const val MIN_CONNECT_TIMEOUT_MS: Int = 1_000

        /** 允许的最长超时。 */
        const val MAX_CONNECT_TIMEOUT_MS: Int = 120_000

        /** 隐式 FTPS 的固定端口（1.5.0 的常量名保留，值指向端口表）。 */
        const val IMPLICIT_FTPS_PORT: Int = PortDefaults.FTPS_IMPLICIT

        // 存档键（一旦发布就不能改）。
        const val K_ID = "id"
        const val K_PROTOCOL = "protocol"
        const val K_HOST = "host"
        const val K_PORT = "port"
        const val K_USER = "user"
        const val K_ACCESS_KEY = "accessKey"
        const val K_CRED_REF = "credentialRef"
        const val K_NAME = "name"
        const val K_COLOR = "colorKey"
        const val K_READ_ONLY = "readOnly"
        const val K_START_DIR = "startDir"
        const val K_CONNECT_TIMEOUT = "connectTimeoutMs"
        const val K_CONCURRENCY = "concurrency"
        const val K_PROXY_TYPE = "proxy.type"
        const val K_PROXY_HOST = "proxy.host"
        const val K_PROXY_PORT = "proxy.port"

        /** 「在侧拉栏隐藏地址」（缺省 false：老存档没有这个键）。 */
        const val K_HIDE_ADDRESS = "common.hideAddress"

        /** 「临时连接」标记。**恒写 false**（临时连接不落盘），见 [RemoteCommon.temporary]。 */
        const val K_TEMPORARY = "common.temporary"
        const val K_CRED_PASSWORD = "cred.password"
        const val K_CRED_PRIVATE_KEY = "cred.privateKey"
        const val K_CRED_PASSPHRASE = "cred.passphrase"
        const val K_CRED_SECRET_KEY = "cred.secretKey"
        const val K_CRED_SESSION_TOKEN = "cred.sessionToken"
        const val K_CRED_BEARER = "cred.bearer"

        const val K_FTP_TLS = "ftp.tls"
        const val K_FTP_ANONYMOUS = "ftp.anonymous"
        const val K_FTP_PASSIVE = "ftp.passive"
        const val K_FTP_EPSV = "ftp.epsv"
        const val K_FTP_ENCODING = "ftp.encoding"
        const val K_FTP_LISTING = "ftp.listing"
        const val K_FTP_PROT = "ftp.prot"
        const val K_FTP_KEEPALIVE = "ftp.keepAlive"
        const val K_FTP_ACCEPT_CERT = "ftp.acceptInvalidCert"
        const val K_FTP_FINGERPRINT = "ftp.fingerprint"

        const val K_SFTP_AUTH = "sftp.auth"
        const val K_SFTP_KEY_SOURCE = "sftp.keySource"
        const val K_SFTP_KEY_PATH = "sftp.keyPath"
        const val K_SFTP_HOSTKEY_POLICY = "sftp.hostKeyPolicy"
        const val K_SFTP_HOSTKEY_SHA256 = "sftp.hostKeySha256"
        const val K_SFTP_START_DIR = "sftp.startDir"
        const val K_SFTP_ENCODING = "sftp.encoding"
        const val K_SFTP_CONCURRENCY = "sftp.concurrency"
        const val K_SFTP_JUMP_HOST = "sftp.jump.host"
        const val K_SFTP_JUMP_PORT = "sftp.jump.port"
        const val K_SFTP_JUMP_USER = "sftp.jump.user"
        const val K_SFTP_JUMP_KEY = "sftp.jump.useKey"

        const val K_SMB_SHARE = "smb.share"
        const val K_SMB_SUB_PATH = "smb.subPath"
        const val K_SMB_DOMAIN = "smb.domain"
        const val K_SMB_DRILL_DOMAIN = "smb.drillDomain"
        const val K_SMB_DIALECT = "smb.dialect"
        const val K_SMB_SIGNING = "smb.signing"
        const val K_SMB_ENCRYPTION = "smb.encryption"
        const val K_SMB_GUEST = "smb.guest"

        const val K_DAV_BASE_PATH = "dav.basePath"
        const val K_DAV_SECURE = "dav.secure"
        const val K_DAV_AUTH = "dav.auth"
        const val K_DAV_REDIRECTS = "dav.followRedirects"
        const val K_DAV_DEPTH = "dav.depth"
        const val K_DAV_CHUNK = "dav.chunkThreshold"
        const val K_DAV_ACCEPT_CERT = "dav.acceptInvalidCert"
        const val K_DAV_PRESET = "dav.preset"

        const val K_S3_ENDPOINT = "s3.endpoint"
        const val K_S3_SECURE = "s3.secure"
        const val K_S3_REGION = "s3.region"
        const val K_S3_BUCKET = "s3.bucket"
        const val K_S3_PREFIX = "s3.prefix"
        const val K_S3_ADDRESSING = "s3.addressing"
        const val K_S3_SIGNATURE = "s3.signature"
        const val K_S3_PRESIGN = "s3.presign"
        const val K_S3_MULTIPART = "s3.multipart"
        const val K_S3_CONCURRENCY = "s3.concurrency"
        const val K_S3_TLS_VERIFY = "s3.tlsVerify"
        const val K_S3_SESSION_TOKEN = "s3.sessionToken"

        /** 1.5.0 的明文凭证键 —— **只用于迁移读取**，新存档不再写入。 */
        const val LEGACY_K_PASSWORD = "password"
        const val LEGACY_K_PRIVATE_KEY = "privateKey"
        const val LEGACY_K_PRIVATE_KEY_PASSPHRASE = "privateKeyPassphrase"
        const val LEGACY_K_SECRET_KEY = "secretKey"

        /** 新建一条配置的空白草稿（已带协议默认端口、默认 spec）。 */
        fun draft(
            protocol: RemoteProtocol,
            id: String = UUID.randomUUID().toString(),
        ): RemoteConfig {
            val spec = ProtocolSpec.draftFor(protocol)
            return RemoteConfig(
                id = id,
                protocol = protocol,
                host = "",
                port = PortDefaults.of(protocol, spec),
                user = "",
                accessKey = "",
                common = RemoteCommon(startDir = draftStartDir(protocol)),
                spec = spec,
                credentialRef = null,
                credentialState = CredentialState(),
            )
        }

        /**
         * 从 `key=value&…` 记录解码。
         *
         * **任何**损坏都退回可用默认值；返回 `null` 仅当记录里没有 `id`。
         */
        fun decode(encoded: String): RemoteConfig? {
            if (encoded.isBlank()) return null
            val f = try {
                parseFields(encoded)
            } catch (_: Throwable) {
                return null
            }
            // ── 0.1.24 t7：id 里**不许有 `/`**（`configIdOf` 的解析前提）──────
            //
            // 改前这里只判非空，于是手工改过的存档（`id=tenant/nas-1`）会被原样接受，
            // 而 `configIdOf` 会从第一个 `/` 切开、把 `tenant` 当成 configId ——
            // 于是"这条条目属于哪条配置"答错，**可能改动错误的栏**。
            //
            // ⚠️ 为什么**替换**而不是**丢弃整条**：
            // 丢弃会让用户的**一整条网络存储配置凭空消失**，而它可能只是被别的工具
            // 改过存档。替换字符是"让后续解析可靠"且"不丢数据"的唯一同时满足两者的做法。
            val rawId = f[K_ID]?.takeIf { it.isNotBlank() } ?: return null
            val id = if (rawId.contains('/')) {
                val fixed = rawId.replace('/', '_')
                PrivilegeLog.warn(
                    TAG_CONFIG,
                    "配置 id 含非法字符 '/'（会破坏 remote:// 条目的解析），已替换为 '_'：$rawId → $fixed",
                )
                fixed
            } else {
                rawId
            }
            val protocol = RemoteProtocol.fromKeyOrDefault(f[K_PROTOCOL])
            val common = RemoteCommon(
                name = f[K_NAME] ?: "",
                colorKey = f[K_COLOR]?.takeIf { it.isNotBlank() } ?: RemoteCommon.DEFAULT_COLOR_KEY,
                readOnly = f[K_READ_ONLY]?.toBooleanStrictOrNull() ?: false,
                // SFTP 的老存档把起始路径存在 `sftp.startDir` 里（1.6.0 的一个中间态），
                // 更老的 1.5.0 存在 `rootDir` 里。两者都要兼容。
                startDir = f[K_START_DIR]
                    ?: f[K_SFTP_START_DIR]
                    ?: f["rootDir"]
                    ?: if (protocol == RemoteProtocol.SFTP) "~" else "",
                connectTimeoutMs = coerceTimeout(f[K_CONNECT_TIMEOUT]?.toIntOrNull() ?: DEFAULT_CONNECT_TIMEOUT_MS),
                concurrency = coerceConcurrency(f[K_CONCURRENCY]?.toIntOrNull() ?: RemoteCommon.DEFAULT_CONCURRENCY),
                proxy = ProxyConfig(
                    type = ProxyType.fromKey(f[K_PROXY_TYPE]),
                    host = f[K_PROXY_HOST] ?: "",
                    port = f[K_PROXY_PORT]?.toIntOrNull()?.let { if (PortDefaults.isValid(it)) it else 0 } ?: 0,
                ),
                // 缺键 ⇒ false（老存档没有这一项）。空串也当 false，避免手工改坏后开关莫名打开。
                hideAddressInSidebar = f[K_HIDE_ADDRESS]?.toBooleanStrictOrNull() ?: false,
                // 临时连接**永远**从存档里读不出来：它在内存里由面包屑流程设置。
                // 即便有人手工把 `common.temporary=true` 写进存档，也强制当 false 读 ——
                // 否则下次启动会凭空多出一条不在「网络」分组里的幽灵连接。
                temporary = false,
            )
            val state = CredentialState(
                hasPassword = f[K_CRED_PASSWORD]?.toBooleanStrictOrNull() ?: false,
                hasPrivateKey = f[K_CRED_PRIVATE_KEY]?.toBooleanStrictOrNull() ?: false,
                hasPassphrase = f[K_CRED_PASSPHRASE]?.toBooleanStrictOrNull() ?: false,
                hasSecretKey = f[K_CRED_SECRET_KEY]?.toBooleanStrictOrNull() ?: false,
                hasSessionToken = f[K_CRED_SESSION_TOKEN]?.toBooleanStrictOrNull() ?: false,
                hasBearerToken = f[K_CRED_BEARER]?.toBooleanStrictOrNull() ?: false,
            )
            val spec = decodeSpec(protocol, f)
            return RemoteConfig(
                id = id,
                protocol = protocol,
                host = f[K_HOST] ?: "",
                port = f[K_PORT]?.toIntOrNull() ?: 0,
                user = f[K_USER] ?: "",
                accessKey = f[K_ACCESS_KEY] ?: "",
                common = common,
                spec = spec,
                credentialRef = f[K_CRED_REF]?.takeIf { it.isNotBlank() },
                credentialState = state,
            )
        }

        /** 按协议还原 spec；缺字段全取默认（同协议的键前缀不一致时整体退化）。 */
        private fun decodeSpec(protocol: RemoteProtocol, f: Map<String, String>): ProtocolSpec {
            // 1.5.0 存档只有 tlsMode / passiveMode / share / bucket / basePath / pathStyle，
            // 因此 spec 的字段要能从老键推出初值 —— 这是"升级不丢配置"的关键。
            val legacyTls = TlsMode.fromKey(f["tlsMode"])
            val legacyPassive = f["passiveMode"]?.toBooleanStrictOrNull() ?: true
            return when (protocol) {
                RemoteProtocol.ONEDRIVE -> ProtocolSpec.OneDrive(f["onedrive.client"].orEmpty(), f["onedrive.drive"].orEmpty())
                RemoteProtocol.FTP, RemoteProtocol.FTPS -> ProtocolSpec.Ftp(
                    encryption = FtpEncryption.fromKey(f[K_FTP_TLS] ?: FtpEncryption.of(protocol, legacyTls).key),
                    anonymous = f[K_FTP_ANONYMOUS]?.toBooleanStrictOrNull() ?: (f[K_USER].isNullOrBlank() && protocol == RemoteProtocol.FTP),
                    passive = f[K_FTP_PASSIVE]?.toBooleanStrictOrNull() ?: legacyPassive,
                    epsv = f[K_FTP_EPSV]?.toBooleanStrictOrNull() ?: true,
                    encoding = FileNameEncoding.fromKey(f[K_FTP_ENCODING]),
                    listing = FtpListingStrategy.fromKey(f[K_FTP_LISTING]),
                    dataChannel = FtpDataChannel.fromKey(f[K_FTP_PROT]),
                    keepAliveSeconds = coerceKeepAlive(f[K_FTP_KEEPALIVE]?.toIntOrNull() ?: ProtocolSpec.DEFAULT_KEEP_ALIVE_SECONDS),
                    acceptInvalidCert = f[K_FTP_ACCEPT_CERT]?.toBooleanStrictOrNull()
                        ?: (f["acceptInvalidCert"]?.toBooleanStrictOrNull() ?: false),
                    certFingerprint = f[K_FTP_FINGERPRINT] ?: "",
                )
                RemoteProtocol.SFTP -> ProtocolSpec.Sftp(
                    auth = SftpAuth.fromKey(f[K_SFTP_AUTH]),
                    privateKeySource = KeySource.fromKey(f[K_SFTP_KEY_SOURCE]),
                    privateKeyPath = f[K_SFTP_KEY_PATH] ?: "",
                    hostKeyPolicy = HostKeyPolicy.fromKey(f[K_SFTP_HOSTKEY_POLICY]),
                    hostKeySha256 = f[K_SFTP_HOSTKEY_SHA256] ?: "",
                    jump = decodeJump(f),
                    encoding = FileNameEncoding.fromKey(f[K_SFTP_ENCODING]),
                    channelConcurrency = coerceSftpConcurrency(
                        f[K_SFTP_CONCURRENCY]?.toIntOrNull() ?: ProtocolSpec.DEFAULT_SFTP_CONCURRENCY,
                    ),
                )
                RemoteProtocol.SMB -> ProtocolSpec.Smb(
                    share = f[K_SMB_SHARE] ?: (f["share"] ?: ""),
                    subPath = f[K_SMB_SUB_PATH] ?: (f["rootDir"] ?: "/"),
                    domain = f[K_SMB_DOMAIN] ?: (f["domain"] ?: ""),
                    drillDownDomain = f[K_SMB_DRILL_DOMAIN] ?: "",
                    dialect = SmbDialect.fromKey(f[K_SMB_DIALECT]),
                    signing = SmbSigning.fromKey(f[K_SMB_SIGNING]),
                    encryption = SmbEncryption.fromKey(f[K_SMB_ENCRYPTION]),
                    guest = f[K_SMB_GUEST]?.toBooleanStrictOrNull() ?: false,
                )
                RemoteProtocol.WEBDAV -> ProtocolSpec.WebDav(
                    basePath = f[K_DAV_BASE_PATH] ?: (f["basePath"] ?: ""),
                    secure = f[K_DAV_SECURE]?.toBooleanStrictOrNull() ?: (f[K_PORT]?.toIntOrNull() == 443),
                    auth = DavAuth.fromKey(f[K_DAV_AUTH]),
                    followRedirects = f[K_DAV_REDIRECTS]?.toBooleanStrictOrNull() ?: true,
                    depth = coerceDepth(f[K_DAV_DEPTH]?.toIntOrNull() ?: ProtocolSpec.DEFAULT_DAV_DEPTH),
                    chunkThresholdBytes = f[K_DAV_CHUNK]?.toLongOrNull() ?: 0L,
                    acceptInvalidCert = f[K_DAV_ACCEPT_CERT]?.toBooleanStrictOrNull()
                        ?: (f["acceptInvalidCert"]?.toBooleanStrictOrNull() ?: false),
                    preset = DavPreset.fromKey(f[K_DAV_PRESET]),
                )
                RemoteProtocol.S3 -> ProtocolSpec.S3(
                    endpoint = f[K_S3_ENDPOINT] ?: "",
                    secureEndpoint = f[K_S3_SECURE]?.toBooleanStrictOrNull() ?: true,
                    region = f[K_S3_REGION] ?: (f["region"] ?: "").ifBlank { ProtocolSpec.S3_DEFAULT_REGION },
                    bucket = f[K_S3_BUCKET] ?: (f["bucket"] ?: ""),
                    prefix = f[K_S3_PREFIX] ?: (f["rootDir"] ?: "/"),
                    addressing = when (val a = S3Addressing.fromKey(f[K_S3_ADDRESSING])) {
                        S3Addressing.AUTO ->
                            // 1.5.0 有 pathStyle 布尔，映射过来。
                            if (f["pathStyle"]?.toBooleanStrictOrNull() == true) S3Addressing.PATH else a
                        else -> a
                    },
                    signature = S3Signature.fromKey(f[K_S3_SIGNATURE]),
                    presignValiditySeconds = (f[K_S3_PRESIGN]?.toIntOrNull() ?: ProtocolSpec.DEFAULT_PRESIGN_SECONDS)
                        .coerceIn(60, 604_800),
                    multipartSizeMb = (f[K_S3_MULTIPART]?.toIntOrNull() ?: ProtocolSpec.DEFAULT_MULTIPART_MB)
                        .coerceIn(5, 5120),
                    concurrency = coerceConcurrency(f[K_S3_CONCURRENCY]?.toIntOrNull() ?: ProtocolSpec.DEFAULT_S3_CONCURRENCY),
                    tlsVerify = f[K_S3_TLS_VERIFY]?.toBooleanStrictOrNull()
                        ?: !(f["acceptInvalidCert"]?.toBooleanStrictOrNull() ?: false),
                    useSessionToken = f[K_S3_SESSION_TOKEN]?.toBooleanStrictOrNull() ?: false,
                )
            }
        }

        private fun decodeJump(f: Map<String, String>): JumpHost? {
            val host = f[K_SFTP_JUMP_HOST]?.trim().orEmpty()
            if (host.isEmpty()) return null
            return JumpHost(
                host = host,
                port = f[K_SFTP_JUMP_PORT]?.toIntOrNull()?.takeIf { PortDefaults.isValid(it) } ?: 22,
                user = f[K_SFTP_JUMP_USER] ?: "",
                useKey = f[K_SFTP_JUMP_KEY]?.toBooleanStrictOrNull() ?: false,
            )
        }

        /**
         * 从 **1.5.0 的旧记录**里挖出明文凭证（迁移用）。
         *
         * 返回 `null` 表示这条记录里没有旧凭证。调用方
         * （`RemoteStoreStore.install`）会把它写进 Keystore，然后**重写存档**
         * —— 那之后明文就不再存在磁盘上。
         */
        fun legacyCredentialsFrom(encoded: String): RemoteCredentials? {
            val f = try {
                parseFields(encoded)
            } catch (_: Throwable) {
                return null
            }
            val password = f[LEGACY_K_PASSWORD].orEmpty()
            val privateKey = f[LEGACY_K_PRIVATE_KEY].orEmpty()
            val passphrase = f[LEGACY_K_PRIVATE_KEY_PASSPHRASE].orEmpty()
            val secretKey = f[LEGACY_K_SECRET_KEY].orEmpty()
            if (password.isEmpty() && privateKey.isEmpty() && passphrase.isEmpty() && secretKey.isEmpty()) {
                return null
            }
            return RemoteCredentials(
                password = password,
                privateKey = privateKey,
                passphrase = passphrase,
                secretKey = secretKey,
            )
        }

        /** 这条记录是否**含**明文凭证（决定要不要迁移 + 重写存档）。 */
        fun hasLegacyCredentials(encoded: String): Boolean = legacyCredentialsFrom(encoded) != null

        internal fun parseFields(encoded: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            encoded.split('&').forEach { segment ->
                if (segment.isEmpty()) return@forEach
                val index = segment.indexOf('=')
                if (index <= 0) return@forEach
                val key = segment.substring(0, index)
                val raw = segment.substring(index + 1)
                result[key] = decodeValue(raw)
            }
            return result
        }

        /** 把超时夹进合法区间。 */
        fun coerceTimeout(raw: Int): Int =
            if (raw <= 0) DEFAULT_CONNECT_TIMEOUT_MS else raw.coerceIn(MIN_CONNECT_TIMEOUT_MS, MAX_CONNECT_TIMEOUT_MS)

        /** 并发数夹进 1..32（超过 32 对手机没有意义，只会打满 fd）。 */
        fun coerceConcurrency(raw: Int): Int = if (raw <= 0) RemoteCommon.DEFAULT_CONCURRENCY else raw.coerceIn(1, 32)

        /** SFTP 通道并发夹进 1..16（用户规格表的 4~8 是甜点，但允许更高的自定义）。 */
        fun coerceSftpConcurrency(raw: Int): Int = if (raw <= 0) ProtocolSpec.DEFAULT_SFTP_CONCURRENCY else raw.coerceIn(1, 16)

        /** NOOP 保活夹进 0..600 秒（0 = 关闭）。 */
        fun coerceKeepAlive(raw: Int): Int = if (raw < 0) 0 else raw.coerceIn(0, 600)

        /** WebDAV 的 Depth 只有 0 与 1 两种（RFC 4918；infinity 一般被禁用）。 */
        fun coerceDepth(raw: Int): Int = if (raw <= 0) 0 else 1

        /** 远程路径规整：恒以 `/` 开头、无尾斜杠（根目录除外）、折叠重复斜杠。 */
        fun normalizeRemote(path: String): String {
            val trimmed = path.trim()
            if (trimmed.isEmpty()) return "/"
            // 远程路径不能用 Paths.normalize（会把 /sdcard 映射成本地别名）。
            val collapsed = trimmed.replace(Regex("/+"), "/")
            val withoutTrailing = if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
            val absolute = if (withoutTrailing.startsWith("/")) withoutTrailing else "/$withoutTrailing"
            return if (absolute.isEmpty()) "/" else absolute
        }

        /** 拼接两段远程路径（任一段为空时返回另一段），结果已规整。 */
        fun joinRemote(parent: String, child: String): String {
            val p = normalizeRemote(parent)
            val c = child.trim()
            if (c.isEmpty()) return p
            return normalizeRemote(if (p == "/") "/$c" else "$p/$c")
        }

        /** 远程路径的父目录；根目录返回 `null`。 */
        fun parentOfRemote(path: String): String? {
            val normalized = normalizeRemote(path)
            if (normalized == "/") return null
            val index = normalized.lastIndexOf('/')
            return if (index <= 0) "/" else normalized.substring(0, index)
        }

        /** 远程路径的最后一段名称；根目录返回 `/`。 */
        fun nameOfRemote(path: String): String {
            val normalized = normalizeRemote(path)
            if (normalized == "/") return "/"
            return normalized.substring(normalized.lastIndexOf('/') + 1)
        }

        /** 给远程条目生成稳定 id。 */
        fun entryId(configId: String, remotePath: String): String =
            "remote://$configId${normalizeRemote(remotePath)}"

        /**
         * [entryId] 的**逆运算**：从条目 id 取回 configId（0.1.24 t7）。
         *
         * ## 为什么需要它
         *
         * `FileLocation.RemotePath(channel: GrantMethod, path: String)` **不携带 configId**
         * （`channel` 是 `GrantMethod`，12 处构造全是 `NATIVE`）。而界面层的某些判断
         * 必须能回答"这一栏属于**哪条**配置"（例如"这条会话的实际根是哪一条"）。
         *
         * **唯一的 configId 载体是 `FileEntry.id`**（由 [entryId] 生成）。
         *
         * ## 为什么从**第一个** `/` 切
         *
         * `configId` 是 UUID（`RemoteStoreStore.newId()` = `UUID.randomUUID()`），
         * **不含 `/`**；而 [normalizeRemote] 的结果**恒以 `/` 开头**。
         * ⇒ `"remote://"` 之后的第一个 `/` 就是 configId 的结束边界。
         *
         * 这个前提由**两处**共同保证（缺一条这个解析就不可靠）：
         * 1. [normalizeRemote] 恒返回以 `/` 开头的路径（见其实现）；
         * 2. **存档读入时把 id 里的 `/` 替换掉**（见 [decode] 里 `rawId.contains('/')`
         *    那一段）—— 老存档 / 手工改过的存档可能有 `id=tenant/nas-1`，
         *    不堵这个口子，`configIdOf` 就会把 `tenant` 当成 configId。
         *
         * ## ⚠️ 调用方拿到 `null` 必须**保守处理**
         *
         * `null` 的含义是"**无法可靠解析**"，**不是**"没有配置"。三种成因：
         * - 前缀不是 `remote://`（本地条目、SAF 条目、或格式变过）；
         * - `remote://` 后直接是 `/`（空 configId）；
         * - 存档里的 id 含 `/`（老数据、被别的工具改过）。
         *
         * **禁止**写成：
         * ```kotlin
         * val configId = RemoteConfig.configIdOf(entry.id) ?: return   // ❌ 静默什么都不做
         * val configId = RemoteConfig.configIdOf(entry.id) ?: knownConfigId  // ❌ 猜一个
         * ```
         * 前者让用户"点了没反应"，后者可能**改动错误的栏**（用户原话要求：
         * 按配置/会话的稳定标识判断受影响栏）。正确做法是**不做任何导航改动**，
         * 并（如果需要反馈）给一条"无法确定这条条目属于哪条存储"的提示。
         *
         * @param entryId 形如 `remote://<configId><规范化远程路径>`。
         * @return configId；无法可靠解析时 `null`。
         */
        fun configIdOf(entryId: String): String? {
            if (!entryId.startsWith(REMOTE_ID_PREFIX)) return null
            val rest = entryId.removePrefix(REMOTE_ID_PREFIX)
            val slash = rest.indexOf('/')
            if (slash <= 0) return null
            return rest.substring(0, slash)
        }

        /** 远程条目 id 的协议前缀（`entryId` / [configIdOf] 共用，避免两处各写一遍）。 */
        const val REMOTE_ID_PREFIX: String = "remote://"

        /** 本文件的日志 tag（存档解析问题）。 */
        private const val TAG_CONFIG: String = "RemoteConfig"

        /** Access Key 打码：保留前 4 位（便于用户认出是哪把钥匙），其余星号。 */
        internal fun maskKey(key: String): String =
            if (key.length <= 4) "***" else key.take(4) + "*".repeat((key.length - 4).coerceAtMost(8))

        /** 一条草稿的默认起始目录（SFTP 是 `~`，其余是 `/`）。 */
        internal fun draftStartDir(protocol: RemoteProtocol): String =
            if (protocol == RemoteProtocol.SFTP) "~" else "/"

        private fun encodeValue(value: String): String = try {
            URLEncoder.encode(value, "UTF-8")
        } catch (_: Throwable) {
            value
        }

        private fun decodeValue(raw: String): String = try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Throwable) {
            raw
        }
    }
}
