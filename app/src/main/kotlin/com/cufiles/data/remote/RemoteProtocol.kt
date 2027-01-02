package com.cufiles.data.remote

import com.cufiles.core.RemoteProtocolRef

/**
 * 网络存储协议（1.5.0 用户第 10 条）。
 *
 * 用户原话：*「有 FTP，FTPS，SFTP，SMB，WebDav，S3 的选项」*。
 *
 * ## 枚举顺序 = 协议选择菜单的顺序，**不要重排**
 *
 * 顺序刻意按「用户熟悉度」而不是字母序：FTP 是最普及的、S3 是最小众的。
 * `RemoteProtocolPickerDialog` 直接遍历 [entries]，所以这里的顺序就是用户看到的顺序。
 *
 * ## 为什么 `key` 与 `name` 分开
 *
 * 存档里存的是 [key]（小写、稳定），不是 Kotlin 的枚举名 —— 后者一旦重命名
 * （例如将来想叫 `WebDAV` → `Webdav`）就会让所有已保存的配置**静默失效**。
 * 这与 `AppSettings` 里 `ThemeMode.key` 的做法一致。
 *
 * ## `defaultPort` 是**建议值**，不是强制值
 *
 * 用户在凭证界面可以改。取默认值时要注意两处与直觉不同：
 * - **FTPS 的 21**：显式 FTPS（`AUTH TLS`）复用 FTP 的 21 端口；
 *   隐式 FTPS 才是 990。所以 [FTPS] 的默认值是 21，隐式模式由
 *   [TlsMode.IMPLICIT] 在连接时把端口换成 990（见 [RemoteConfig.effectivePort]）。
 * - **WEBDAV 的 80**：WebDAV 常常跑在 80 上（`http://`），HTTPS 版本是 443。
 *   默认给 80，因为 `https` 需要用户显式知道；但 [RemoteConfig.scheme] 会按
 *   `tlsMode` / 端口自动给出 `https`（见那里）。
 * - **S3 的 443**：AWS 的 endpoint 恒为 HTTPS。
 */
enum class RemoteProtocol(
    /** 存档用的稳定键（小写）。 */
    val key: String,
    /** 界面显示名。 */
    val displayName: String,
    /** 默认端口。 */
    val defaultPort: Int,
) {
    /** FTP（明文）。 */
    FTP("ftp", "FTP", 21),

    /** FTPS（FTP over TLS，显式 `AUTH TLS` / 隐式）。 */
    FTPS("ftps", "FTPS", 21),

    /** SFTP（SSH 文件传输，**不是** FTP over SSH）。 */
    SFTP("sftp", "SFTP", 22),

    /** SMB / CIFS（Windows 共享，SMB2/3）。 */
    SMB("smb", "SMB", 445),

    /** WebDAV / WebDAVS。 */
    WEBDAV("webdav", "WebDAV", 80),

    /** S3 与 S3 兼容对象存储（MinIO / 阿里云 OSS 的 S3 兼容端点等）。 */
    S3("s3", "S3", 443),
    ONEDRIVE("onedrive", "OneDrive", 443),
    ;

    /** 该协议是否需要「根目录」字段（SMB 用共享名 + 子路径，S3 用 bucket + 前缀）。 */
    val usesRootDir: Boolean
        get() = when (this) {
            SMB, S3, ONEDRIVE -> false
            else -> true
        }

    /**
     * 该协议**是否支持只读模式**（用户规格表第 0 节的公共字段）。
     *
     * 所有协议都支持 —— 只读是应用侧的行为（挡写操作），不依赖服务器能力。
     * 这个属性存在只是为了让 UI 不必到处写 `true`，将来若有协议不支持（例如纯
     * 只读的公开 WebDAV），改这里一处即可。
     */
    val supportsReadOnly: Boolean get() = true

    /**
     * 该协议是否**有真目录**（决定界面要不要提示"删除文件夹 = 批量删对象"）。
     *
     * 只有 S3 没有：对象存储的「目录」是 key 前缀（用户规格表 S3 陷阱第 ① 条）。
     */
    val hasRealDirectories: Boolean get() = this != S3

    /** 该协议是否支持「重命名」是原子操作（S3 是 copy + delete）。 */
    val renameIsAtomic: Boolean get() = this != S3

    /** 该协议是否保证条目有真实的修改时间（S3 的合成目录没有）。 */
    val entriesHaveReliableMtime: Boolean get() = this != S3

    /** 该协议是否支持被动 / 主动模式选择（只有 FTP 系）。 */
    val supportsPassiveMode: Boolean
        get() = this == FTP || this == FTPS

    /** 该协议是否用 TLS（决定凭证界面是否显示 TLS 相关字段）。 */
    val usesTls: Boolean
        get() = this == FTPS || this == WEBDAV || this == S3 || this == ONEDRIVE

    /**
     * 凭证界面里「主机」字段的提示文案。
     *
     * 不同协议对 host 的期望不一样，提示写错会让用户填成 URL：
     * - FTP / FTPS / SFTP / SMB：**只要主机名或 IP**，不要 `ftp://` 前缀、不要路径；
     * - WebDAV：同样只要主机，路径在 [RemoteConfig.basePath] 里；
     * - S3：是 endpoint（`s3.amazonaws.com` 或自建 `minio.example.com:9000`）。
     */
    val hostHint: String
        get() = when (this) {
            FTP, FTPS -> "192.168.0.1"
            SFTP -> "192.168.0.1"
            SMB -> "192.168.0.1 或 nas.local"
            WEBDAV -> "dav.example.com"
            S3 -> "s3.amazonaws.com 或 http://192.168.0.1:9000"
            ONEDRIVE -> "graph.microsoft.com"
        }

    /** 面向用户的协议一句话说明（协议选择菜单的副标题）。 */
    val description: String
        get() = when (this) {
            FTP -> "明文文件传输；可在表单里切换为显式 / 隐式 FTPS"
            FTPS -> "FTP over TLS，加密传输（显式 21 / 隐式 990）"
            SFTP -> "SSH 文件传输，端口 22；支持私钥与跳板机"
            SMB -> "Windows 共享 / NAS，端口 445；需要共享名"
            WEBDAV -> "基于 HTTP 的 WebDAV；直接填完整 URL"
            S3 -> "S3 及兼容对象存储（MinIO / R2 / B2 / 阿里 OSS）"
            ONEDRIVE -> "登录 Microsoft 帐户，访问 OneDrive 文件"
        }

    companion object {
        /** 按存档键还原；无法识别（老版本 / 手工改坏）时返回 `null`，由调用方决定兜底。 */
        fun fromKey(key: String?): RemoteProtocol? =
            key?.let { k -> entries.firstOrNull { it.key == k } }

        /**
         * 按存档键还原，无法识别时退回 [FTP]。
         *
         * 只在「配置已经确定是一条记录、必须给个协议」的场景用（例如存档解析）。
         * 需要区分「解析失败」的地方用 [fromKey]。
         */
        fun fromKeyOrDefault(key: String?): RemoteProtocol = fromKey(key) ?: FTP

        /**
         * FTP 加密方式 → 存档用的协议键。
         *
         * 用户规格表把「不加密 / 显式 FTPS / 隐式 FTPS」放在 **FTP** 那一栏，
         * 因此两者是同一个协议的两个投影：`NONE` → [FTP]，其余 → [FTPS]。
         * 反过来 [TlsMode] 只能表达"显式/隐式"，无法表达"不加密"，所以
         * 存档里必须分开记（见 `RemoteConfig.K_FTP_TLS`）。
         */
        fun ofFtpEncryption(encryption: FtpEncryption): RemoteProtocol =
            if (encryption == FtpEncryption.NONE) FTP else FTPS
    }
}

/**
 * 本协议在**核心层能力模型**里的镜像（0.1.24 / T2）。
 *
 * ## 为什么要做这次映射，而不是让 core 直接用 [RemoteProtocol]
 *
 * `core/` 的 `FileCapabilities` 要给界面回答「这里能不能复制/移动」。如果它引用
 * `data.remote.RemoteProtocol`，`core` 就反向依赖数据层 —— 而 `core` 里
 * `DualPaneNavigator` / `PathBreadcrumb` 是纯路径代码，不该被拖上网络协议栈的
 * 编译依赖（那会让"只想改导航"的成员也被迫重新编译协议层）。
 *
 * ## 这个 `when` 必须逐个列全
 *
 * 写 `else` 的后果是：将来新增第七个协议时它**静默**映射到某个已有档位，
 * 能力表于是给出一个**错答案**（"能移动"或"不能移动"，两种都可能是假话）。
 * 列全六项之后，新增协议会让这里编译报错 —— 被迫做决定。
 */
fun RemoteProtocol.toCapabilityRef(): RemoteProtocolRef = when (this) {
    RemoteProtocol.FTP -> RemoteProtocolRef.FTP
    RemoteProtocol.FTPS -> RemoteProtocolRef.FTPS
    RemoteProtocol.SFTP -> RemoteProtocolRef.SFTP
    RemoteProtocol.SMB -> RemoteProtocolRef.SMB
    RemoteProtocol.WEBDAV -> RemoteProtocolRef.WEBDAV
    RemoteProtocol.S3 -> RemoteProtocolRef.S3
    RemoteProtocol.ONEDRIVE -> RemoteProtocolRef.ONEDRIVE
}

/**
 * FTPS 的 TLS 模式。
 *
 * | 模式 | 端口 | 握手时机 | 兼容性 |
 * |---|---|---|---|
 * | [EXPLICIT] | 21 | 连接后发 `AUTH TLS` | 现代服务器的主流，**默认** |
 * | [IMPLICIT] | 990 | 连接即 TLS | 老式服务器（IIS 6 时代） |
 *
 * 只有 [RemoteProtocol.FTPS] 会读这个值；其它协议忽略它。
 */
enum class TlsMode(val key: String, val displayName: String) {
    /** 显式 TLS：先明文连接、再 `AUTH TLS` 升级。 */
    EXPLICIT("explicit", "显式 TLS"),

    /** 隐式 TLS：连接即 TLS，默认端口 990。 */
    IMPLICIT("implicit", "隐式 TLS"),
    ;

    companion object {
        /** 按存档键还原；无法识别时退回 [EXPLICIT]。 */
        fun fromKey(key: String?): TlsMode =
            entries.firstOrNull { it.key == key } ?: EXPLICIT
    }
}
