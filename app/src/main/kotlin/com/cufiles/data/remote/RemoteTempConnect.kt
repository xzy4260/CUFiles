package com.cufiles.data.remote

/**
 * 面包屑里**直接输协议地址临时连接**（用户 1.7.x 第 ⑪ 条）。
 *
 * ## 用户原话（逐字）
 *
 * > **支持文件面包屑变为输入框时直接输入协议名://user@连接地址或协议名://连接地址
 * > （不带用户名）临时连接**，点击勾勾后弹出悬窗显示尝试与服务器通信，**连通后显示与
 * > 网络存储编辑配置界面风格一致的界面，区别是只有用户名，密码输入框显示**（若部分
 * > 网络存储还要求别的就加上），**如果是 `协议名://user@连接地址` 则用户名自动填充 user，
 * > `协议名://连接地址` 就不填充**，给出**测试，取消，连接**按钮，**取消就返回到面包屑的
 * > 输入框界面**，**连接就连过去，并也同步显示在侧拉栏的后台连接分组，并标注临时连接**。
 *
 * ## 为什么解析单独放在这里（而不是塞进 UI）
 *
 * 这条链上有三条**必须能测**的规则：
 *
 * 1. **只认"协议名://…"**：`/sdcard/Download`、`smb://` 之外的裸路径都不能被误判成
 *    临时连接（否则用户输个普通路径就弹窗）。
 * 2. **用户名预填规则**：`ftp://alice@nas` ⇒ 预填 `alice`；`ftp://nas` ⇒ **不填**
 *    （不是填 `anonymous`，也不是填空串以外的任何东西 —— 用户明确否定了"猜一个"）。
 * 3. **协议 → 必填项**：临时连接的"精简配置界面"要按协议**补足**必要字段
 *    （SFTP 要密钥、SMB 要域、S3 要 AccessKey/Bucket…）。哪几个字段该出现是**数据**，
 *    不是排版自由，所以它在这里以 [RemoteTempConnect.extraFields] 的形式被钉住。
 *
 * ## 与 [RemoteUrlParser] 的关系
 *
 * [RemoteUrlParser] 负责"把一整条 URL 拆成配置字段"（表单地址框用它，它对裸 host、
 * UNC、scp 形态都宽容）。本类负责"判断这条输入**是不是**一次临时连接请求"，
 * 然后把拆解工作**转交给**它 —— 不重复实现一遍解析（两份解析器必然漂移）。
 *
 * 区别只有两处，都是临时连接特有的：
 * - **必须**带 `协议名://`（[RemoteUrlParser] 允许裸 host，这里不允许）；
 * - scheme 必须在白名单里（[Supported]），未知 scheme 不当成临时连接。
 */
object RemoteTempConnect {

    /**
     * 临时连接**认领**的 scheme —— **只有这六个协议自己的 scheme**。
     *
     * | scheme | 协议 |
     * |---|---|
     * | `ftp` | FTP |
     * | `ftps` | FTPS（按端口判显式 21 / 隐式 990） |
     * | `sftp` | SFTP |
     * | `smb` | SMB（第一段是共享名） |
     * | `webdav` / `webdavs` | WebDAV（`s` 结尾 = https） |
     * | `s3` | S3 |
     *
     * ## 刻意**不认**的 scheme（每一条都是"会误伤普通路径"的真实风险）
     *
     * - **`http` / `https`**：面包屑里粘一条 `https://…` 完全可能只是用户想打开
     *   某个路径字符串，而它同时又能指 WebDAV **和** S3 endpoint —— 二义性无法消解。
     *   认领它就等于"用户输了个网页地址，界面却弹出网络存储表单"。
     * - `ssh` / `cifs` / `dav` / `davs`：虽然与 `sftp` / `smb` / `webdav` 同义，
     *   但它们不是本项目**协议选择器里显示的六个名字**。多认一个不会多任何能力，
     *   只会让"哪些输入会被弹出悬窗"这件事更难解释（用户看到的是 FTP/FTPS/SFTP/
     *   SMB/WebDAV/S3 六个词）。要连就照那六个写。
     *
     * 判据是"**精确**的六种协议 URL"，因此 `C:\Users\a`、`/sdcard/x`、`https://x`
     * 都不会被认领，一律走原有的路径提交逻辑。
     */
    private val Supported: Map<String, RemoteProtocol> = mapOf(
        "ftp" to RemoteProtocol.FTP,
        "ftps" to RemoteProtocol.FTPS,
        "sftp" to RemoteProtocol.SFTP,
        "smb" to RemoteProtocol.SMB,
        "webdav" to RemoteProtocol.WEBDAV,
        "webdavs" to RemoteProtocol.WEBDAV,
        "s3" to RemoteProtocol.S3,
    )

    /**
     * 精简配置界面里**除用户名 / 密码之外还要出现**的字段。
     *
     * 用户原话：*「若部分网络存储还要求别的就加上」*。逐条依据：
     *
     * | 字段 | 哪些协议 | 依据 |
     * |---|---|---|
     * | 域 | SMB | 域账号（`DOMAIN\user`）不带域**必然认证失败**，而它不属于"用户名密码" |
     * | 登录方式 + 密钥 + 导入密钥 | SFTP | 密钥登录时**根本没有密码**，只有密码框等于把用户挡在门外 |
     * | 加密模式 | FTPS | 隐式 FTPS（990）与显式（21）是两套握手，猜错就是"连不上" |
     * | Access Key / Bucket | S3 | S3 的"用户名"就是 Access Key，且没有 Bucket 无从定位 |
     */
    enum class ExtraField {
        /** SMB 的域 / 工作组。 */
        DOMAIN,

        /** SFTP 的登录方式（密码 / 密钥）+ 密钥录入。 */
        LOGIN_METHOD,

        /** FTPS 的加密模式（显示 / 隐式）。 */
        ENCRYPTION,

        /** S3 的 Access Key 与 Bucket。 */
        S3_IDENTITY,
    }

    /** 该协议在精简界面里额外需要哪些字段（空 = 只要用户名 + 密码）。 */
    fun extraFields(protocol: RemoteProtocol): List<ExtraField> = when (protocol) {
        RemoteProtocol.ONEDRIVE -> emptyList()
        RemoteProtocol.FTP -> emptyList()
        RemoteProtocol.FTPS -> listOf(ExtraField.ENCRYPTION)
        RemoteProtocol.SFTP -> listOf(ExtraField.LOGIN_METHOD)
        RemoteProtocol.SMB -> listOf(ExtraField.DOMAIN)
        RemoteProtocol.WEBDAV -> emptyList()
        RemoteProtocol.S3 -> listOf(ExtraField.S3_IDENTITY)
    }

    /**
     * 一次临时连接请求（= 面包屑里那串文本拆出来的结果）。
     *
     * @property protocol 解析出的协议（白名单内）。
     * @property host 主机（已去掉 scheme / 端口 / 路径）。
     * @property port 端口；`0` = 输入里没写（用协议默认）。
     * @property user 用户名；**空串 = 输入里没有 `user@`，界面不得预填**。
     * @property password 内联密码（`proto://user:pass@host`）；**调用方必须进 Keystore**。
     * @property path 路径部分（`/` 或用户输入的目录）。
     * @property raw 原始输入（用于界面回显"你要连的是哪一条"）。
     * @property secure 是否 https（WebDAV / S3）。
     * @property smbShare SMB 的共享名（`smb://host/share/dir` 的第一段）。
     *   **必须单独带出来**：`RemoteUrlParser` 已经把它从 path 里摘走了，
     *   若这里只用 path，`smb://nas/public/photos` 会把 `photos` 当成共享名
     *   （实机/单测都踩到过）。
     * @property bucket `s3://bucket/prefix` 里的 bucket。
     *   S3 的"地址"是 Endpoint，而 `s3://` 形态里 host 位置放的是 bucket ——
     *   即使 Endpoint 留空（AWS 默认），这条请求也仍然有意义，不能因为
     *   "没有 host"就整条丢掉。
     */
    data class Request(
        val protocol: RemoteProtocol,
        val host: String,
        val port: Int,
        val user: String,
        val password: String,
        val path: String,
        val raw: String,
        val secure: Boolean,
        /** 输入里是否**显式**给了用户名（决定要不要预填，见 [Request.user]）。 */
        val hasExplicitUser: Boolean,
        val smbShare: String = "",
        val bucket: String = "",
    )

    /**
     * 判断这段面包屑输入是不是一次临时连接请求。
     *
     * ## 纯函数（这条是硬约束，不是风格偏好）
     *
     * 调用方（`BrowserScreen.onSubmitPath`）会这样写：
     *
     * ```kotlin
     * if (remote.beginTemporaryConnect(text)) return@submitPath
     * val accepted = submitPath(...)   // 原有逻辑，一个字节都没被改过
     * ```
     *
     * 因此"**不认领**"这条路径上不允许留下任何副作用：不弹窗、不清输入框、
     * 不碰 `PathBarStateMachine`。本函数与 [buildConfig] 都是**纯**的
     * （不读全局、不写文件、不改入参），所以"false ⇒ 什么都没动"是结构保证，
     * 而不是靠调用方小心。
     *
     * @return 命中时返回 [Request]；不是协议地址（普通路径 / 空 / 未知 scheme /
     *   缺主机 / `http(s)://`）时返回 `null` —— 调用方应当继续走原有的路径提交逻辑。
     */
    fun parse(raw: String): Request? {
        val input = raw.trim()
        if (input.length < 8) return null // 最短的合法形态：`a://h.x`
        val schemeEnd = input.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = input.substring(0, schemeEnd).lowercase()
        val protocol = Supported[scheme] ?: return null

        // scheme → 实际协议（`ftps` 按端口决定显隐式，交给 RemoteUrlParser）。
        val parsed = RemoteUrlParser.parse(input, protocol)
        // 必须至少解析出"要连哪儿"：主机（绝大多数协议）或 bucket（`s3://bucket`）。
        // SMB 的 `smb://host` 没有共享名也仍然可连（共享名可以在随后的界面里填），
        // 所以 `smbShare` 为空**不是**拒绝理由。
        if (!parsed.hasHost && parsed.s3Bucket.isBlank()) return null

        // 用户名"显式给出"的判据：`@` 之前**真的有一个非空用户名**。
        //
        // 不能用 `parsed.user.isNotBlank()` —— 它会让"有 `@` 但用户名为空"的
        // `ftp://:pass@host` 走到"没有显式用户名"那一支（看似正确），却也能在
        // 别处被误读。这里直接把判据写死成"`@` 前的非空串"，
        // 于是 `ftp://:pass@host` ⇒ false（不预填）、`ftp://alice@host` ⇒ true。
        val authority = input.substring(schemeEnd + 3).substringBefore('/').substringBefore('?')
        val userInfo = if (authority.contains('@')) authority.substringBeforeLast('@') else ""
        // userInfo 可能是 `alice` 或 `alice:pass`。判据是 **`:` 之前**那段
        // （真正的用户名），所以 `ftp://:pass@host` 里的 `:pass` 不算用户名。
        val hasExplicitUser = userInfo.substringBefore(':').trim().isNotEmpty()

        val resolvedProtocol = when {
            // `ftps://host:990` ⇒ 隐式（RemoteUrlParser 已按端口判过）。
            protocol == RemoteProtocol.FTPS -> RemoteProtocol.FTPS
            else -> parsed.protocol ?: protocol
        }
        return Request(
            protocol = resolvedProtocol,
            host = parsed.host,
            port = parsed.port,
            user = if (hasExplicitUser) parsed.user else "",
            password = parsed.password,
            path = parsed.path,
            raw = input,
            secure = parsed.secure || scheme == "webdavs",
            hasExplicitUser = hasExplicitUser,
            smbShare = parsed.smbShare,
            bucket = parsed.s3Bucket,
        )
    }

    /**
     * 把一次请求变成一条**临时配置**。
     *
     * 三件事在这里一次性定死（都是用户原话的直接落地）：
     *
     * 1. **用户名预填**：`hasExplicitUser` 才写 `user`，否则留空。
     *    留空**不是**"用 anonymous" —— FTP 的空用户名在协议层会落到 anonymous
     *    （见 `FtpRemoteClient`），但界面必须保持空，用户要求"不填充"。
     * 2. **`temporary = true` + 名称"临时连接"**：侧栏「后台连接」分组据此标注
     *    「临时连接」（用户原话最后一句）。它**不**写进 [com.cufiles.data.RemoteStoreStore]。
     * 3. **起始目录**：URL 里给了路径就用它（`ftp://nas/sdcard` ⇒ `/sdcard`），
     *    没给（`/`）则用协议默认（SFTP 是 `~`）。
     *
     * @param id 临时配置的 id（调用方生成；断开连接按它定位）。
     */
    fun buildConfig(request: Request, id: String): RemoteConfig {
        var config = RemoteConfig.draft(request.protocol, id = id)
        config = config.copy(
            host = request.host,
            port = if (request.port > 0) request.port else config.port,
            user = request.user,
        )
        // 协议特化：与 [RemoteUrlParser.apply] 的口径一致（https ⇒ secure、SMB 共享名）。
        when (request.protocol) {
            RemoteProtocol.ONEDRIVE -> error("请从侧栏登录 OneDrive")
            RemoteProtocol.FTP -> Unit
            RemoteProtocol.FTPS -> {
                val implicit = request.port == PortDefaults.FTPS_IMPLICIT
                config = config.withFtpEncryption(
                    if (implicit) FtpEncryption.IMPLICIT_TLS else FtpEncryption.EXPLICIT_TLS,
                )
            }
            RemoteProtocol.SFTP -> Unit
            RemoteProtocol.SMB -> {
                // 共享名由 `RemoteUrlParser` 从 `smb://host/share/dir` 的第一段摘出来
                // （见 [Request.smbShare]），path 里剩下的才是共享内子路径。
                if (request.smbShare.isNotBlank()) config = config.withShare(request.smbShare)
                if (request.path != "/") config = config.withStartDir(request.path)
            }
            RemoteProtocol.WEBDAV -> {
                val dav = config.dav ?: ProtocolSpec.WebDav()
                config = config.withSpec(
                    dav.copy(
                        secure = request.secure,
                        basePath = if (request.path == "/") dav.basePath else request.path,
                    ),
                )
                if (request.secure) config = config.copy(port = PortDefaults.HTTPS)
            }
            RemoteProtocol.S3 -> {
                val s3 = config.s3 ?: ProtocolSpec.S3()
                config = config.withSpec(
                    s3.copy(
                        secureEndpoint = request.secure || request.port == PortDefaults.HTTPS,
                        // `s3://bucket/prefix` 形态没有 host（不代表 AWS 默认 endpoint 不可用）：
                        // endpoint 留空即"由 region 推导"，与配置界面"地址可留空"的口径一致。
                        endpoint = if (request.host.isBlank()) {
                            ""
                        } else {
                            "${if (request.secure) "https" else "http"}://${request.host}:${config.effectivePort}"
                        },
                        bucket = request.bucket.ifBlank { s3.bucket },
                        prefix = if (request.path == "/") s3.prefix else request.path,
                    ),
                )
                if (request.bucket.isNotBlank()) config = config.withBucket(request.bucket)
            }
        }
        if (request.path != "/" && request.protocol in setOf(RemoteProtocol.FTP, RemoteProtocol.SFTP)) {
            config = config.withStartDir(request.path)
        }
        // 用户要求：在「后台连接」分组里**标注临时连接**；标题就写这四个字，
        // 灰字地址由侧栏自己拼（temp 配置也有 urlFor()）。
        config = config.withName(TEMPORARY_LABEL).withTemporary(true)
        return config
    }

    /** 侧栏「后台连接」里那条临时连接的标题（用户原话的"临时连接"四个字）。 */
    const val TEMPORARY_LABEL: String = "临时连接"
}
