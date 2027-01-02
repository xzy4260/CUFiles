package com.cufiles.data.remote

/**
 * 协议特有条目的**类型化**表示（1.6.0 用户五份协议字段规格表）。
 *
 * ## 为什么从「一个大 data class 装所有协议字段」改成 sealed 层级
 *
 * 1.5.0 的 [RemoteConfig] 是一个 22 字段的扁平类，注释里给的理由是
 * 「切协议时 Compose 状态不会重建」。1.6.0 用户把五份规格表拍下来之后，
 * 这个理由不再成立 —— 因为**字段数量与语义差异**已经大到扁平模型会制造真 bug：
 *
 * | 扁平模型的真 bug | 后果 |
 * |---|---|
 * | `share` 对 SFTP 也有值 | 换协议后旧值残留，保存时写进存档，下次编辑时"幽灵字段"回来 |
 * | `tlsMode` 同时被 FTP / WebDAV 读 | WebDAV 的 https 与 FTPS 的显式 TLS 是**两件事**，共用一枚枚举必然有一边被解释错 |
 * | `secretKey` 与 `password` 平级 | 凭证统一进 Keystore 时无法区分"这条协议到底要哪几份凭证" |
 * | 端口只有一个 `port` | FTPS 隐式 990 / WebDAV 从 URL 解析 / SMB 139 回退，三种来源混在一个字段里 |
 *
 * 因此这里改成 `sealed interface ProtocolSpec` + 每种协议一个 **不可变 data class**。
 * 「UI 状态重建」的问题用 [RemoteConfig.applySpec] 解决：换协议时**只**重建
 * spec 对象，公共字段（[RemoteCommon]）原地保留，Compose 的 `remember` key 是
 * 公共字段而非整条配置。
 *
 * ## 与存档的关系
 *
 * spec 的每个字段都写进存档（键名带协议前缀，见 [RemoteConfig.encode]）。
 * **凭证不在这里** —— 密码 / 私钥 / secret / token 全在
 * [RemoteCredentials] + [SecureCredentialStore]，spec 里只有
 * `hasPrivateKey` 这类**布尔事实**（用来让 UI 显示"已保存"而不必把密钥读出来）。
 */
sealed interface ProtocolSpec {

    /** 这份 spec 属于哪个协议（用于存档校验：脏数据里的 spec 与 protocol 不符时按 protocol 兜底）。 */
    val protocol: RemoteProtocol

    // ─────────────────────────────── FTP / FTPS ───────────────────────────────

    /**
     * FTP 与 FTPS（用户规格表第 1 条）。
     *
     * ## 加密不是"另一个协议"，而是 FTP 的一个选项
     *
     * 用户表格把「加密方式三选一：无 / 显式 FTPS（AUTH TLS）/ 隐式 FTPS」
     * 放在 **FTP** 那一栏里，并注明「切换时自动改端口」。因此
     * [FtpEncryption] 是 spec 的主字段，[RemoteProtocol.FTP] 与
     * [RemoteProtocol.FTPS] 只是它的两个投影（见 [RemoteProtocol.ofFtpEncryption]）——
     * 存档里 `protocol=ftps` 的老记录会被解成 `encryption=explicit`。
     *
     * @property encryption 加密方式（决定 `AUTH TLS` / 隐式 TLS / 明文）。
     * @property anonymous 匿名登录。**打开后用户名密码在 UI 里被隐藏**，
     *   连接时用 `anonymous` / `anonymous@`（见 [anonymousUser]）。
     * @property passive 被动模式（PASV）。默认开 —— NAT 后面主动模式连不上。
     * @property epsv 是否使用 EPSV（RFC 2428）。默认开：IPv4 下 EPSV 能绕开
     *   "PASV 回了内网地址"这类服务器 bug；老服务器不支持时自动退回 PASV。
     * @property encoding 文件名编码（UTF-8 / GBK / 自动探测）。
     * @property listing 列目录方式（MLSD 优先，不支持降级 LIST）。
     * @property dataChannel 数据通道加密（PROT P / PROT C）。
     * @property keepAliveSeconds NOOP 保活间隔（0 = 关）。默认 30 秒 ——
     *   家用 NAT 的空闲映射超时通常在 60~120 秒，30 秒一次是不会被静默踢掉的下限。
     * @property acceptInvalidCert 允许自签名 / 过期证书（FTPS 的 NAS 常见）。
     * @property certFingerprint 用户确认过的证书 SHA-256 指纹（大写十六进制，可空）。
     *   自签场景下第一次连接把实际指纹显示出来，之后每次比对；不一致就强告警。
     */
    data class Ftp(
        val encryption: FtpEncryption = FtpEncryption.NONE,
        val anonymous: Boolean = false,
        val passive: Boolean = true,
        val epsv: Boolean = true,
        // 规格 `网络存储配置.txt` 的 FTP / FTPS 都写着「编码（用选择器，**默认 UTF-8**）」。
        // 与 1.6.0 的 AUTO 相比，UTF-8 是"确定值"：AUTO 会在列目录时**试探**再退回 GBK
        // （见 `FtpRemoteClient` 的 encodingDowngraded），代价是首次列目录多一趟往返，
        // 且"自动改了我没让他改的编码"不是每个用户都能接受。用户明确要 UTF-8，
        // 因此默认值改成 UTF-8；AUTO 仍作为可选项保留（中文乱码极多的老 NAS 用它）。
        val encoding: FileNameEncoding = FileNameEncoding.UTF8,
        val listing: FtpListingStrategy = FtpListingStrategy.MLSD_FIRST,
        val dataChannel: FtpDataChannel = FtpDataChannel.PROT_P,
        val keepAliveSeconds: Int = DEFAULT_KEEP_ALIVE_SECONDS,
        val acceptInvalidCert: Boolean = false,
        val certFingerprint: String = "",
    ) : ProtocolSpec {
        override val protocol: RemoteProtocol
            get() = RemoteProtocol.ofFtpEncryption(encryption)

        /** 匿名登录固定用的用户名（RFC 1635 约定 `anonymous`）。 */
        val anonymousUser: String get() = "anonymous"
    }

    // ─────────────────────────────── SFTP ───────────────────────────────

    /**
     * SFTP（用户规格表第 2 条）。
     *
     * @property auth 认证方式四选一。`PASSWORD_AND_KEY` = 先私钥再密码
     *   （键盘交互式 2FA 服务器常见）；`KEYBOARD_INTERACTIVE` = 服务器要求
     *   PAM 问答（密码走问答通道）。
     * @property privateKeySource 私钥来源（未配置 / 粘贴文本 / 文件）。
     *   **私钥内容与口令都不在这里**，它们在 [RemoteCredentials]；本字段只回答
     *   "用户选了哪种录入方式"以及"要不要显示已保存"。
     * @property privateKeyPath 私钥文件路径（`privateKeySource == FILE` 时有意义）。
     * @property hostKeyPolicy 主机密钥策略。默认 [HostKeyPolicy.TOFU]：
     *   首次连接弹 SHA-256 让用户确认，之后固定；改动时强告警。
     * @property hostKeySha256 已固定的指纹（SHA-256，`SHA256:xxxx` 形态可带前缀）。
     * @property jump 跳板机（ProxyJump）。复用主表单结构（见 [JumpHost]）。
     *
     * **起始路径不在这里**：用户规格表第 0 节把「初始路径/起始目录」列为**公共字段**，
     * 所以它在 [RemoteCommon.startDir]。SFTP 只是**默认值**不同（`~` 而不是 `/`）——
     * 两处各存一份必然漂移（改了这个忘了那个），因此只在公共字段里存。
     * @property encoding 文件名编码（同上）。
     * @property channelConcurrency 通道并发数（SFTP 单通道很慢，4~8 是甜点）。
     */
    data class Sftp(
        val auth: SftpAuth = SftpAuth.PASSWORD,
        val privateKeySource: KeySource = KeySource.NONE,
        val privateKeyPath: String = "",
        val hostKeyPolicy: HostKeyPolicy = HostKeyPolicy.TOFU,
        val hostKeySha256: String = "",
        val jump: JumpHost? = null,
        // 同上：规格要求默认 UTF-8。
        val encoding: FileNameEncoding = FileNameEncoding.UTF8,
        val channelConcurrency: Int = DEFAULT_SFTP_CONCURRENCY,
    ) : ProtocolSpec {
        override val protocol: RemoteProtocol get() = RemoteProtocol.SFTP

        /** 是否声明了私钥（决定 UI 是否显示口令框 / 是否提示"请先选择私钥"）。 */
        val hasPrivateKey: Boolean get() = privateKeySource != KeySource.NONE
    }

    // ─────────────────────────────── SMB ───────────────────────────────

    /**
     * SMB（用户规格表第 3 条）。
     *
     * @property share 共享名（必填）。`\\host\share` 与 `smb://host/share`
     *   在 [RemoteUrlParser] 里被拆掉，落到这里的是**纯共享名**。
     * @property subPath 共享内子路径（对应协议层远程路径的根）。
     * @property domain 域 / 工作组。**三种写法都要认**（见 [SmbDomain]）：
     *   `DOMAIN\user`、`user@domain.com`、独立 domain 字段。
     * @property drillDownDomain 从用户名里解析出的域名（`DOMAIN\user` 形态）。
     * @property dialect 协议版本。老 NAS 只支持 SMB1（**本版本不支持**，
     *   这里保留取值只为"如实告诉用户"而不是静默失败）。
     * @property signing 签名策略（自动 / 强制 / 关闭）。
     * @property encryption 传输加密（自动 / 强制）。
     * @property guest 匿名 / Guest 登录（用户名密码留空）。
     */
    data class Smb(
        val share: String = "",
        val subPath: String = "/",
        val domain: String = "",
        val drillDownDomain: String = "",
        val dialect: SmbDialect = SmbDialect.AUTO,
        val signing: SmbSigning = SmbSigning.AUTO,
        val encryption: SmbEncryption = SmbEncryption.AUTO,
        val guest: Boolean = false,
    ) : ProtocolSpec {
        override val protocol: RemoteProtocol get() = RemoteProtocol.SMB

        /** 连接时真正要用的域名（独立字段优先，其次从用户名里拆出来的）。 */
        val effectiveDomain: String get() = domain.ifBlank { drillDownDomain }
    }

    // ─────────────────────────────── WebDAV ───────────────────────────────

    /**
     * WebDAV（用户规格表第 4 条）。
     *
     * **完整 URL 是唯一入口**：scheme + host + port + 路径全在那一条框里，
     * 因此这里**没有**独立端口字段（端口由 [RemoteCommon.port] 承载，但 UI 不显示它，
     * 它只作为 URL 解析的结果存在）。
     *
     * @property basePath URL 里的路径部分（`/remote.php/dav/files/alice`）。
     * @property secure 是否 https（从 URL 的 scheme 解析）。
     * @property auth 认证方式（Basic / Digest / Bearer / 自动嗅探 401）。
     * @property followRedirects 跟随重定向（默认开 —— 反代 + 尾斜杠跳转很常见）。
     * @property depth 属性深度（`Depth: 1` 默认；大目录用 `0` 快很多）。
     * @property chunkThresholdBytes 分块上传阈值（字节，0 = 不分块）。
     *   Nextcloud / ownCloud 的大文件必须走 chunked upload，否则会被反代
     *   或 `client_max_body_size` 拦掉。**本版本的协议层只有零字节 PUT**
     *   （见 WebDavRemoteClient 的类注释），因此这个值当前只被保存与展示，
     *   真正接线留给上传功能 —— 文档里如实标注。
     * @property acceptInvalidCert 允许自签名证书。
     */
    data class WebDav(
        val basePath: String = "",
        val secure: Boolean = false,
        val auth: DavAuth = DavAuth.AUTO,
        val followRedirects: Boolean = true,
        val depth: Int = DEFAULT_DAV_DEPTH,
        val chunkThresholdBytes: Long = 0L,
        val acceptInvalidCert: Boolean = false,
        val preset: DavPreset? = null,
    ) : ProtocolSpec {
        override val protocol: RemoteProtocol get() = RemoteProtocol.WEBDAV
    }

    // ─────────────────────────────── S3 ───────────────────────────────

    /**
     * S3 / S3 兼容对象存储（用户规格表第 5 条）。
     *
     * @property endpoint 自定义 endpoint（AWS 留空；MinIO `http://ip:9000`、
     *   R2 / B2 / 阿里 OSS 各自的域名）。落在 [RemoteCommon.host] 的是**主机名**，
     *   scheme 由 [secureEndpoint] 承载。
     * @property secureEndpoint endpoint 是否 https（MinIO 常常是 http）。
     * @property region 区域（默认 `us-east-1`；AWS 留空也按它签）。
     * @property bucket bucket 名（必填，可用「列出 Bucket」按钮挑）。
     * @property prefix 前缀（对象存储没有真目录，这里只是 key 前缀）。
     * @property addressing 访问方式。**MinIO / 自建必须 path-style，选错就是 404**。
     * @property signature 签名版本（SigV4 / SigV2）。
     * @property presignValiditySeconds 预签名有效期（秒）。
     * @property multipartSizeMb 分片大小（MB）。
     * @property concurrency 并发分片数。
     * @property tlsVerify 是否校验 endpoint 的 TLS 证书。
     * @property useSessionToken 是否使用 STS 临时凭证（Session Token 在
     *   [RemoteCredentials] 里，本字段只表示"要带"）。
     */
    data class S3(
        val endpoint: String = "",
        val secureEndpoint: Boolean = true,
        val region: String = "us-east-1",
        val bucket: String = "",
        val prefix: String = "/",
        val addressing: S3Addressing = S3Addressing.AUTO,
        val signature: S3Signature = S3Signature.V4,
        val presignValiditySeconds: Int = DEFAULT_PRESIGN_SECONDS,
        val multipartSizeMb: Int = DEFAULT_MULTIPART_MB,
        val concurrency: Int = DEFAULT_S3_CONCURRENCY,
        val tlsVerify: Boolean = true,
        val useSessionToken: Boolean = false,
    ) : ProtocolSpec {
        override val protocol: RemoteProtocol get() = RemoteProtocol.S3
    }

    data class OneDrive(val clientId: String = "", val driveId: String = "") : ProtocolSpec {
        override val protocol get() = RemoteProtocol.ONEDRIVE
    }

    companion object {
        /** S3 的默认 region（AWS 的签字 scope 必须有一个 region）。 */
        const val S3_DEFAULT_REGION = "us-east-1"

        /** NOOP 保活默认 30 秒（用户规格表）。 */
        const val DEFAULT_KEEP_ALIVE_SECONDS: Int = 30

        /** SFTP 通道并发默认 4（用户规格表「默认 4~8」的下界，流量小的场景更稳）。 */
        const val DEFAULT_SFTP_CONCURRENCY: Int = 4

        /** WebDAV 默认 `Depth: 1`。 */
        const val DEFAULT_DAV_DEPTH: Int = 1

        /** S3 预签名默认有效期 1 小时。 */
        const val DEFAULT_PRESIGN_SECONDS: Int = 3600

        /** S3 分片大小默认 8MB（AWS 最小 5MB，8 是常见的稳妥值）。 */
        const val DEFAULT_MULTIPART_MB: Int = 8

        /** S3 并发默认 4。 */
        const val DEFAULT_S3_CONCURRENCY: Int = 4

        /** 该协议的新建草稿 spec。 */
        fun draftFor(protocol: RemoteProtocol): ProtocolSpec = when (protocol) {
            RemoteProtocol.FTP -> Ftp(encryption = FtpEncryption.NONE)
            RemoteProtocol.FTPS -> Ftp(encryption = FtpEncryption.EXPLICIT_TLS)
            RemoteProtocol.SFTP -> Sftp()
            RemoteProtocol.SMB -> Smb()
            RemoteProtocol.WEBDAV -> WebDav(secure = false)
            RemoteProtocol.S3 -> S3()
            RemoteProtocol.ONEDRIVE -> OneDrive()
        }
    }
}

/**
 * FTP 的加密方式（用户规格表：三选一，切换时自动改端口）。
 *
 * | 取值 | 端口 | 行为 |
 * |---|---|---|
 * | [NONE] | 21 | 明文 FTP（`protocol=FTP`） |
 * | [EXPLICIT_TLS] | 21 | 连上后发 `AUTH TLS`（`protocol=FTPS`，显式） |
 * | [IMPLICIT_TLS] | 990 | 连接即 TLS（`protocol=FTPS`，隐式） |
 */
enum class FtpEncryption(
    val key: String,
    val displayName: String,
    /** 该加密方式的**默认端口**（切换加密方式时 UI 据此改端口）。 */
    val port: Int,
    val summary: String,
) {
    NONE("none", "不加密", 21, "明文 FTP，密码与文件内容都会裸传"),
    EXPLICIT_TLS("explicit", "显式 FTPS", 21, "先明文握手再 AUTH TLS，绝大多数 FTPS 服务器是这种"),
    IMPLICIT_TLS("implicit", "隐式 FTPS", 990, "连接即 TLS，老式 IIS / 老 NAS 常见"),
    ;

    /** 对应的 [TlsMode]（明文时返回 `null`）。 */
    val tlsMode: TlsMode?
        get() = when (this) {
            NONE -> null
            EXPLICIT_TLS -> TlsMode.EXPLICIT
            IMPLICIT_TLS -> TlsMode.IMPLICIT
        }

    companion object {
        /** 按存档键还原（无法识别时退回 [NONE]）。 */
        fun fromKey(key: String?): FtpEncryption =
            entries.firstOrNull { it.key == key } ?: NONE

        /** 从「协议 + TLS 模式」反推（新旧存档互通）。 */
        fun of(protocol: RemoteProtocol, tlsMode: TlsMode): FtpEncryption = when {
            protocol != RemoteProtocol.FTPS -> NONE
            tlsMode == TlsMode.IMPLICIT -> IMPLICIT_TLS
            else -> EXPLICIT_TLS
        }
    }
}

/** FTP 列目录策略（用户规格表：默认 MLSD 优先，不支持降级 LIST）。 */
enum class FtpListingStrategy(val key: String, val displayName: String) {
    /** 先 `MLSD`，空结果或不支持时退回 `LIST`（默认）。 */
    MLSD_FIRST("mlsd", "MLSD 优先（推荐）"),

    /** 只用 `LIST`（老服务器：`MLSD` 会返回 500，且每次都白跑一次）。 */
    LIST_ONLY("list", "只用 LIST"),

    /** 只用 `MLSD`（严格：不支持就报错，便于诊断）。 */
    MLSD_ONLY("mlsd_only", "只用 MLSD"),
    ;

    companion object {
        fun fromKey(key: String?): FtpListingStrategy = entries.firstOrNull { it.key == key } ?: MLSD_FIRST
    }
}

/** FTP 数据通道加密（`PROT P` / `PROT C`）。 */
enum class FtpDataChannel(val key: String, val displayName: String, val summary: String) {
    /** `PROT P`：数据通道也加密（默认，唯一安全的取值）。 */
    PROT_P("protp", "加密数据通道（PROT P）", "文件内容与列目录都在 TLS 里"),

    /** `PROT C`：仅控制通道加密。**只在服务器不支持 PROT P 时用**。 */
    PROT_C("protc", "仅加密控制通道（PROT C）", "少数老服务器必须这样，文件内容实际是明文"),
    ;

    val ftpCommand: String get() = if (this == PROT_P) "P" else "C"

    companion object {
        fun fromKey(key: String?): FtpDataChannel = entries.firstOrNull { it.key == key } ?: PROT_P
    }
}

/**
 * 文件名编码（FTP 与 SFTP 共用，用户规格表两处都要求）。
 *
 * - [AUTO]：先按 UTF-8 解码，出现替换字符（`U+FFFD`）就有把握地退回 GBK；
 * - [UTF8]：RFC 2640 的现代默认；
 * - [GBK]：老国产 NAS / vsftpd 在中文 Windows 上常见的设置。
 */
enum class FileNameEncoding(val key: String, val displayName: String, val charset: String?) {
    AUTO("auto", "自动探测", null),
    UTF8("utf8", "UTF-8", "UTF-8"),
    GBK("gbk", "GBK", "GBK"),
    ;

    companion object {
        fun fromKey(key: String?): FileNameEncoding = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/** SFTP 认证方式（用户规格表：四选一）。 */
enum class SftpAuth(val key: String, val displayName: String, val summary: String) {
    PASSWORD("password", "密码", "只用密码"),
    PUBLIC_KEY("key", "私钥", "只用私钥（可选带口令）"),
    PASSWORD_AND_KEY("both", "密码 + 私钥", "先试私钥，失败再试密码"),
    KEYBOARD_INTERACTIVE("kbd", "键盘交互（2FA）", "服务器要求 PAM 问答，密码走问答通道"),
    ;

    companion object {
        fun fromKey(key: String?): SftpAuth = entries.firstOrNull { it.key == key } ?: PASSWORD
    }
}

/** 私钥录入方式（用户规格表：选文件 / 粘贴文本两种入口）。 */
enum class KeySource(val key: String, val displayName: String) {
    /** 未配置私钥。 */
    NONE("none", "未配置"),

    /** 粘贴 PEM 文本。 */
    INLINE("inline", "粘贴文本"),

    /** 从文件选择器读入（内容仍存进 Keystore，只记住路径便于"换一个"）。 */
    FILE("file", "选择文件"),
    ;

    companion object {
        fun fromKey(key: String?): KeySource = entries.firstOrNull { it.key == key } ?: NONE
    }
}

/**
 * 主机密钥策略（用户规格表：默认 TOFU，首次弹 SHA-256，之后固定，改动强告警）。
 *
 * | 取值 | 首次 | 之后 |
 * |---|---|---|
 * | [TOFU]（默认） | 弹窗让用户确认指纹 | 比对，不一致**拒绝连接**并告警 |
 * | [PINNED] | 用已保存的指纹校验，不一致直接拒绝 | 同上 |
 * | [ACCEPT_ANY] | 全部接受 | 全部接受（只在用户明确知道自己做什么时） |
 */
enum class HostKeyPolicy(val key: String, val displayName: String) {
    TOFU("tofu", "首次信任（TOFU）"),
    PINNED("pinned", "已固定指纹"),
    ACCEPT_ANY("any", "不校验（不安全）"),
    ;

    companion object {
        fun fromKey(key: String?): HostKeyPolicy = entries.firstOrNull { it.key == key } ?: TOFU
    }
}

/** SFTP 跳板机（ProxyJump，用户规格表：复用主表单结构）。 */
data class JumpHost(
    val host: String = "",
    val port: Int = 22,
    val user: String = "",
    /** 跳板机是否用私钥（私钥/口令与主机的凭证一起存在 Keystore 里）。 */
    val useKey: Boolean = false,
) {
    val isConfigured: Boolean get() = host.isNotBlank()

    /** `user@host:port` 的展示形态（与 OpenSSH 的 `-J` 一致）。 */
    fun display(): String = buildString {
        if (user.isNotBlank()) append(user).append('@')
        append(host)
        if (port != 22) append(':').append(port)
    }

    companion object {
        /** 解析 `user@host:port`（也接受 `user@host` / `host`）。 */
        fun parse(raw: String, defaultPort: Int = 22): JumpHost {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return JumpHost()
            val at = trimmed.lastIndexOf('@')
            val user = if (at > 0) trimmed.substring(0, at) else ""
            val rest = if (at >= 0) trimmed.substring(at + 1) else trimmed
            val colon = rest.lastIndexOf(':')
            val host = if (colon > 0) rest.substring(0, colon) else rest
            val port = if (colon > 0) rest.substring(colon + 1).toIntOrNull() ?: defaultPort else defaultPort
            return JumpHost(host = host, port = port, user = user)
        }
    }
}

/**
 * SMB 的域 / 工作组三种写法（用户规格表明确要求全部认）。
 *
 * | 用户输入 | NTLM 里的形态 |
 * |---|---|
 * | `DOMAIN\user` | `domain=DOMAIN, user=user`（drill-down） |
 * | `user@domain.com` | `user=user@domain.com`（UPN，域由服务器推断） |
 * | 独立 domain 字段 | `domain=<field>` |
 *
 * 注意 `user@domain.com` **不能**拆成 user + domain：那是 UPN，smbj 会把它整串
 * 交给 Kerberos / NTLM，拆开会认证失败。因此这里只拆反斜杠形态。
 */
object SmbDomain {

    /**
     * 拆 `DOMAIN\user`。
     *
     * @return `(domain, user)`；不含反斜杠时 domain 为空、user 原样返回。
     */
    fun splitUser(rawUser: String): Pair<String, String> {
        val trimmed = rawUser.trim()
        val index = trimmed.indexOf('\\')
        if (index <= 0 || index == trimmed.length - 1) return "" to trimmed
        return trimmed.substring(0, index) to trimmed.substring(index + 1)
    }

    /** 把域与用户名拼成 `DOMAIN\user`（域为空时只给用户名）。 */
    fun joinUser(domain: String, user: String): String =
        if (domain.isBlank()) user else "$domain\\$user"

    /** 是否是需要服务器名字段的 UPN 形态（`user@realm`）。 */
    fun isUpn(rawUser: String): Boolean =
        rawUser.contains('@') && !rawUser.trim().startsWith("@")
}

/** SMB 协议版本（用户规格表：自动 / SMB1 / 2.0 / 2.1 / 3.0 / 3.1.1）。 */
enum class SmbDialect(
    val key: String,
    val displayName: String,
    /** 是否需要/是否被 smbj 支持（SMB1 不支持 —— 见类注释）。 */
    val supportedByLibrary: Boolean,
) {
    AUTO("auto", "自动协商（推荐）", true),
    SMB_2_0_2("smb202", "SMB 2.0.2", true),
    SMB_2_1("smb21", "SMB 2.1", true),
    SMB_3_0("smb30", "SMB 3.0", true),
    SMB_3_0_2("smb302", "SMB 3.0.2", true),
    SMB_3_1_1("smb311", "SMB 3.1.1", true),

    /**
     * SMB1 / CIFS。
     *
     * **smbj 0.13.0 完全没有 SMB1 实现**（它只有 `SMB2Dialect`，最小是
     * `SMB_2_0_2`）。因此这个选项**存在但连接会给出明确错误**：
     * 「SMB1 不受支持，请把 NAS 的 SMB 版本调到 SMB2 或改用 SFTP」。
     * 保留它比藏起来好 —— 老 NAS 用户会去找这个选项，找不到会以为应用不会用。
     */
    SMB_1("smb1", "SMB 1 / CIFS（不受支持）", false),
    ;

    companion object {
        fun fromKey(key: String?): SmbDialect = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/** SMB 签名策略。 */
enum class SmbSigning(val key: String, val displayName: String) {
    /** 由服务器协商（默认）。 */
    AUTO("auto", "自动"),
    REQUIRED("required", "强制签名"),
    DISABLED("disabled", "关闭（不安全）"),
    ;

    companion object {
        fun fromKey(key: String?): SmbSigning = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/** SMB 传输加密。 */
enum class SmbEncryption(val key: String, val displayName: String) {
    AUTO("auto", "自动"),
    REQUIRED("required", "强制加密（需要 SMB3）"),
    DISABLED("disabled", "关闭"),
    ;

    companion object {
        fun fromKey(key: String?): SmbEncryption = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/** WebDAV 认证方式（用户规格表：Basic / Digest / Bearer，自动嗅探 401）。 */
enum class DavAuth(val key: String, val displayName: String) {
    /** 嗅探 `WWW-Authenticate`（默认）：先 Basic，401 后再按挑战重发。 */
    AUTO("auto", "自动嗅探"),

    BASIC("basic", "Basic"),

    DIGEST("digest", "Digest"),

    BEARER("bearer", "Bearer Token"),
    ;

    companion object {
        fun fromKey(key: String?): DavAuth = entries.firstOrNull { it.key == key } ?: AUTO

        /**
         * 从 `WWW-Authenticate` 头猜认证方式（RFC 7616 / 7235）。
         *
         * 头可能长这样：`Digest realm="dav", nonce="…", qop="auth"`、`Basic realm="x"`、
         * `Bearer realm="x"`。也见过一个头里塞多种（`Basic realm="x", Digest …`）——
         * 这种情况下**按顺序取第一个**，服务器通常把偏好的放前面。
         */
        fun sniff(header: String?): DavAuth {
            val value = header?.trim() ?: return BASIC
            // 一个头里可能列多个方案（`Basic realm="x", Digest realm="y"`）。
            // 规范的语义是"按服务器声明的顺序"，因此取**出现位置最靠前**的那个，
            // 而不是"contains 谁就算谁"（后者会让 Digest 永远压过 Basic）。
            val candidates = listOf(
                DavAuth.DIGEST to value.indexOf("Digest", ignoreCase = true),
                DavAuth.BEARER to value.indexOf("Bearer", ignoreCase = true),
                DavAuth.BASIC to value.indexOf("Basic", ignoreCase = true),
            ).filter { it.second >= 0 }
            if (candidates.isEmpty()) return BASIC
            return candidates.minBy { it.second }.first
        }
    }
}

/**
 * WebDAV 预设模板（用户规格表给了四套）。
 *
 * 模板不只是"填一个 URL"：它还要带上**该服务特有的坑**（坚果云必须用应用密码、
 * Nextcloud 路径里含用户名、群晖的端口是 5006…），所以每一项都带 [note]。
 */
enum class DavPreset(
    val key: String,
    val displayName: String,
    /** URL 模板；`{host}` 与 `{user}` 是占位。 */
    val urlTemplate: String,
    val note: String,
    /** 模板自带端口（0 = 用 scheme 默认）。 */
    val defaultPort: Int = 0,
) {
    NEXTCLOUD(
        key = "nextcloud",
        displayName = "Nextcloud",
        urlTemplate = "https://{host}/remote.php/dav/files/{user}/",
        note = "路径里必须带用户名；用户名改了 URL 也要改",
    ),
    OWNCLOUD(
        key = "owncloud",
        displayName = "ownCloud",
        urlTemplate = "https://{host}/remote.php/webdav/",
        note = "老版本 ownCloud 的路径没有用户名段",
    ),
    SYNOLOGY(
        key = "synology",
        displayName = "群晖 WebDAV",
        urlTemplate = "https://{host}:5006/",
        note = "群晖默认 WebDAV 端口是 5005（HTTP）/ 5006（HTTPS），要先去套件中心启用",
        defaultPort = 5006,
    ),
    JIANGUOYUN(
        key = "jianguoyun",
        displayName = "坚果云",
        urlTemplate = "https://dav.jianguoyun.com/dav/",
        note = "必须用「应用密码」（账户信息 → 安全选项 → 添加应用），登录密码不认",
    ),
    ;

    /** 用真实 host / user 填出 URL。 */
    fun url(host: String, user: String): String =
        urlTemplate.replace("{host}", host.ifBlank { "example.com" }).replace("{user}", user.ifBlank { "user" })

    companion object {
        fun fromKey(key: String?): DavPreset? = entries.firstOrNull { it.key == key }
    }
}

/** S3 访问方式（path-style vs virtual-hosted-style）。 */
enum class S3Addressing(val key: String, val displayName: String, val summary: String) {
    /**
     * 自动：AWS 域名走 virtual-hosted，其它（含 IP / `:9000`）走 path-style。
     *
     * 这是最省事的默认：MinIO 用 `http://ip:9000`，自动判成 path-style 就对了；
     * AWS 用 `s3.amazonaws.com`，自动判成 virtual-hosted 也对。
     */
    AUTO("auto", "自动", "AWS 域名走虚拟主机，自建（IP / 自定义端口）走 path-style"),

    /** `https://endpoint/bucket/key` —— MinIO / Ceph / 自建必须用这个，选错就是 404。 */
    PATH("path", "path-style", "「 endpoint/bucket/key 」，MinIO、Ceph、自建必须选这个"),

    /** `https://bucket.endpoint/key` —— AWS 与部分云厂商（R2 走这个）。 */
    VIRTUAL_HOSTED("virtual", "virtual-hosted-style", "「 bucket.endpoint/key 」，AWS / Cloudflare R2"),
    ;

    /** 给定 endpoint 主机名，解析出最终生效的寻址方式。 */
    fun resolve(host: String): S3Addressing = when (this) {
        AUTO -> if (looksLikeAwsEndpoint(host)) VIRTUAL_HOSTED else PATH
        else -> this
    }

    companion object {
        fun fromKey(key: String?): S3Addressing = entries.firstOrNull { it.key == key } ?: AUTO

        /** 是否是 AWS 自家域名（含 region / 中国区 / 双栈）。 */
        fun looksLikeAwsEndpoint(host: String): Boolean {
            val h = host.trim().lowercase()
            if (h.isEmpty()) return true
            return h == "s3.amazonaws.com" ||
                h.endsWith(".amazonaws.com") ||
                h.endsWith(".amazonaws.com.cn")
        }
    }
}

/** S3 签名版本。 */
enum class S3Signature(
    val key: String,
    val displayName: String,
    /** 本客户端是否实现（SigV2 只在极老网关上需要，本轮不实现）。 */
    val supported: Boolean = true,
) {
    /** AWS SigV4（默认，2014 年起唯一受支持的版本）。 */
    V4("v4", "Signature V4"),

    /**
     * SigV2（`AWS AWSAccessKeyId:Signature`）。
     *
     * 只在极老的 S3 兼容网关（Ceph 的旧版本、某些国产对象存储）上需要。
     * 本版本的 S3 客户端**只实现了 SigV4**，选 SigV2 会得到明确的
     * 「不支持」错误而不是一个签名错的请求 —— 见 S3RemoteClient 的注释。
     */
    V2("v2", "Signature V2（旧网关，不受支持）", supported = false),
    ;

    companion object {
        fun fromKey(key: String?): S3Signature = entries.firstOrNull { it.key == key } ?: V4
    }
}

/** 代理（高级字段，用户规格表：SOCKS5 / HTTP）。 */
enum class ProxyType(val key: String, val displayName: String, val defaultPort: Int) {
    NONE("none", "不使用", 0),
    HTTP("http", "HTTP 代理", 8080),
    SOCKS5("socks5", "SOCKS5", 1080),
    ;

    companion object {
        fun fromKey(key: String?): ProxyType = entries.firstOrNull { it.key == key } ?: NONE
    }
}

/**
 * 代理配置。
 *
 * 只支持**无认证**代理：带认证的 `java.net.Proxy` 需要全局 `Authenticator`，
 * 那是进程级的副作用（会污染其它连接），而且 Android 上 `Authenticator` 的
 * 默认行为是弹系统对话框。文档里如实标注为「不支持代理认证」。
 */
data class ProxyConfig(
    val type: ProxyType = ProxyType.NONE,
    val host: String = "",
    val port: Int = 0,
) {
    val isConfigured: Boolean get() = type != ProxyType.NONE && host.isNotBlank()

    /** 存档/UI 展示用的一行形态。 */
    fun display(): String =
        if (!isConfigured) "不使用" else "$type://$host:${if (port > 0) port else type.defaultPort}"
}
