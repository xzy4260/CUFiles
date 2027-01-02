package com.cufiles.data.remote

/**
 * 所有协议共用的字段（用户规格表第 0 节「统一抽象」）。
 *
 * 与 [ProtocolSpec] 的分工：这里放**与协议无关**的东西（别名、颜色、只读、
 * 超时、并发、代理、起始目录），协议特有的东西一律进 spec。这条边界是
 * 1.6.0 重构的核心 —— 1.5.0 的扁平 `RemoteConfig` 把它糊在一起，导致
 * 「SMB 的共享名跟着 FTP 配置一起存」这类语义污染。
 *
 * @property name 显示名称 / 别名。默认用 host 或 bucket 自动生成（见
 *   [RemoteConfig.displayName]），可改。
 * @property colorKey 颜色 / 图标标识（NAS 用户挂多个存储，靠它区分）。
 *   存的是**令牌键**而不是色值：色值由 `CuFilesIconTints` / 主题层解析，
 *   这样深色模式换配色时已保存的配置不会变成瞎眼的旧色。
 * @property readOnly 只读模式（防误删）。**协议层的写操作要被挡掉**，
 *   不是只把按钮变灰 —— 见 [RemoteConfig.allowsWrites]。
 * @property startDir 初始路径 / 起始目录。
 *   **优先级：上次停留路径 > 这里的 startDir > 协议默认根**。
 *   「记住上次停留的路径」由 `RemoteLastPathStore` 负责。
 * @property connectTimeoutMs 连接超时（毫秒）。
 * @property concurrency 并发数（协议层的并行请求上限；SFTP / S3 各自有默认值，
 *   这里的值在用户显式设置时覆盖它们）。
 * @property proxy 代理。
 * @property hideAddressInSidebar 「在侧拉栏隐藏地址」胶囊开关（用户规格表
 *   `网络存储配置.txt`：**六个协议的配置界面里都有这一项**，且文案完全一样）。
 *   打开后侧栏的网络列表项只显示标题（备注优先；没备注时标题仍是地址），
 *   不再显示 `协议名://user@地址` 那行灰色小字。
 *   语义是"公共的显示偏好"，不是协议字段，所以放在这里而不是各 spec 里
 *   （六份 spec 各存一份会漂移，而且换协议时该值必须保留）。
 * @property temporary 「临时连接」标记（面包屑里直接输 `ftp://user@host` 连上的那条）。
 *   由 `RemoteConnection` 带进侧栏「后台连接」分组，界面据此标注「临时连接」。
 *   **不落盘**：临时连接不进 [RemoteStoreStore]，所以这个字段只在内存里为 true；
 *   [RemoteConfig.encode] 恒写 `false`，解码时也强制当 `false` 读 ——
 *   即使某条记录被误写进存档，也不会在下次启动时"复活"成一个假存储。
 */
data class RemoteCommon(
    val name: String = "",
    val colorKey: String = DEFAULT_COLOR_KEY,
    val readOnly: Boolean = false,
    val startDir: String = "",
    val connectTimeoutMs: Int = RemoteConfig.DEFAULT_CONNECT_TIMEOUT_MS,
    val concurrency: Int = DEFAULT_CONCURRENCY,
    val proxy: ProxyConfig = ProxyConfig(),
    val hideAddressInSidebar: Boolean = false,
    val temporary: Boolean = false,
) {
    companion object {
        /** 默认颜色键（UI 侧解析成第一个令牌）。 */
        const val DEFAULT_COLOR_KEY: String = "blue"

        /** 默认并发数。 */
        const val DEFAULT_CONCURRENCY: Int = 4

        /**
         * 可选的颜色键（UI 用它们渲染一排色点）。
         *
         * 键名与 `com.cufiles.theme.CuFilesIconTints` 的类型色**不是**一一对应 ——
         * 这里是"用户给存储挑的标记色"，取主题里的 accent 系列，保证在任何
         * 主题下都有足够的对比度。
         */
        val COLOR_KEYS: List<String> = listOf("blue", "gold", "green", "purple", "coral", "gray")
    }
}

/**
 * 端口默认值表（用户规格表要求「按协议自动填默认值」）。
 *
 * 单独抽出来的理由：**端口默认值有三个来源**，混在 `RemoteProtocol.defaultPort`
 * 里必然有一边被解释错：
 *
 * | 来源 | 例子 |
 * |---|---|
 * | 协议默认 | FTP 21 / SFTP 22 / SMB 445 / S3 443 |
 * | 协议**变体**默认 | 隐式 FTPS 990、WebDAV 的 https 443 |
 * | 用户从 JSON/规格表里看到的建议值 | SMB 的旧 NetBIOS 139、群晖 5006 |
 *
 * 因此这里是**唯一**的端口真值源；[RemoteConfig.effectivePort] 与
 * [RemoteUrlParser] 都读它。
 */
object PortDefaults {

    /** SMB 的旧 NetBIOS 回退端口（`NetBIOS-ssn`，走 SMB1 才会用到）。 */
    const val SMB_NETBIOS: Int = 139

    /** 隐式 FTPS 的端口（`ftps://` 的隐式 TLS）。 */
    const val FTPS_IMPLICIT: Int = 990

    /** HTTPS 的端口。 */
    const val HTTPS: Int = 443

    /** HTTP 的端口。 */
    const val HTTP: Int = 80

    /** 端口是否在合法区间。 */
    fun isValid(port: Int): Boolean = port in 1..65535

    /**
     * 该协议在**给定 spec** 下的默认端口。
     *
     * @param protocol 协议。
     * @param spec 该协议的 spec（可以为 `null`：解码失败 / 老存档时只有协议）。
     */
    fun of(protocol: RemoteProtocol, spec: ProtocolSpec?): Int = when (protocol) {
        RemoteProtocol.ONEDRIVE -> HTTPS
        RemoteProtocol.FTP, RemoteProtocol.FTPS -> when (spec) {
            is ProtocolSpec.Ftp -> spec.encryption.port
            else -> if (protocol == RemoteProtocol.FTPS) PortDefaults.FTPS_IMPLICIT else RemoteProtocol.FTP.defaultPort
        }
        RemoteProtocol.SFTP -> RemoteProtocol.SFTP.defaultPort
        RemoteProtocol.SMB -> RemoteProtocol.SMB.defaultPort
        RemoteProtocol.WEBDAV -> when (spec) {
            is ProtocolSpec.WebDav -> if (spec.secure) PortDefaults.HTTPS else PortDefaults.HTTP
            else -> RemoteProtocol.WEBDAV.defaultPort
        }
        RemoteProtocol.S3 -> when (spec) {
            is ProtocolSpec.S3 -> if (spec.secureEndpoint) PortDefaults.HTTPS else PortDefaults.HTTP
            else -> RemoteProtocol.S3.defaultPort
        }
    }

    /**
     * 切换加密方式时的目标端口（FTP 那条规格：「切换时自动改端口」）。
     *
     * **只在端口还是旧默认值时才跟着改**：用户填了 2121 这种自定义端口，
     * 切加密方式不该把它抹掉 —— 那是用户自己的决定。
     *
     * @param currentPort 当前端口（0 = 未填）。
     * @param previousDefault 切换**前**的默认端口。
     * @param next 切换后的加密方式。
     * @return 新端口。
     */
    fun portAfterEncryptionChange(currentPort: Int, previousDefault: Int, next: FtpEncryption): Int {
        val wasDefault = currentPort == 0 || currentPort == previousDefault
        return if (wasDefault) next.port else currentPort
    }
}

/**
 * 已保存配置的凭证引用（用户规格表：「保存到 Keychain/Keystore，别放明文 config」）。
 *
 * [RemoteConfig] 里**只**有 `credentialRef: String?`；真正的密文在
 * [SecureCredentialStore]（AES-GCM）。这样一个 ref 字符串落地在
 * `SharedPreferences` 里毫无价值 —— 密钥在 Android Keystore 里，导不出来。
 *
 * 为什么用 String 而不是强类型 id：ref 要能出现在存档里、要能出现在日志里
 * （脱敏后），强类型只会让序列化多一层。它的唯一约束是**非空且稳定**。
 */
object CredentialRef {

    /** 生成一条新配置的凭证 ref（与配置 id 解耦：删了配置可以单独清凭证）。 */
    fun newRef(): String = "cred-" + java.util.UUID.randomUUID().toString()

    /** 该 ref 是否可用（非空）。 */
    fun isValid(ref: String?): Boolean = !ref.isNullOrBlank()
}

/**
 * 远程条目**没有** mtime 时的统一表示（S3 语义陷阱第 ③ 条）。
 *
 * 用户原话要点：*「无 mtime → 列表别显示假时间戳」*。S3 的 `ListObjectsV2`
 * 有 `LastModified`，所以 S3 本身是有时间的；真正没有时间的是
 * **CommonPrefixes 合成的"目录"** 与 **零字节占位目录对象** —— 它们的
 * LastModified 是"那个占位对象被创建的时间"，不是目录内容的修改时间，
 * 显示出来就是假信息。
 *
 * 这里把"没有时间"约定成 `0L`（与 `RemoteEntry.lastModified` 的默认值一致），
 * 由界面层负责**显示空**而不是 `1970-01-01`。
 */
object Timestamps {

    /** 未知时间（界面必须显示为空，不能填 `0`）。 */
    const val UNKNOWN: Long = 0L

    /** 该时间是否可信（界面据此决定显不显示）。 */
    fun isKnown(epochMillis: Long): Boolean = epochMillis > 0L
}
