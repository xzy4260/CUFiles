package com.cufiles.data.remote

/**
 * 「一个输入框吃掉整条 URL，自动拆解」的实现（用户规格表第 0 节）。
 *
 * 用户原话要点：*「主机/URL —— **一个输入框吃掉整条 URL，自动拆解**」*、
 * 端口*「用户一般不该看到它」*。因此这个解析器是表单里**唯一**的地址入口：
 * 用户粘 `ftp://user@host:2121/sdcard/` 进来，表单要变成
 * `protocol=FTP(显式?)  host=host  port=2121  user=user  startDir=/sdcard`，
 * 而不是让用户自己拆成四个框。
 *
 * ## 支持的全部形态（每一条都对应真实用户会粘的东西）
 *
 * | 输入 | 拆解结果 |
 * |---|---|
 * | `ftp://user@host:2121/sdcard/` | FTP / host / 2121 / user / `/sdcard` |
 * | `ftps://host/` | FTP+显式 TLS（21） |
 * | `ftps://host:990/` | **隐式** TLS（990 → 隐式，这是协议事实） |
 * | `sftp://user@host:22/home/u` | SFTP / user / `/home/u` |
 * | `user@host:/path`（scp 形态） | SFTP / user / host / `/path` |
 * | `smb://host/share/dir` | SMB / share=`share` / 子路径 `/dir` |
 * | `\\\\host\\share\\dir`（UNC） | SMB / host / share / `/dir` |
 * | `https://nas/remote.php/dav/files/alice/` | WebDAV / secure / basePath |
 * | `https://s3.amazonaws.com` | S3（无 path-style 前缀） |
 * | `http://192.168.0.1:9000` | S3（MinIO endpoint） |
 * | `s3://bucket/prefix` | S3 / bucket / prefix |
 * | `192.168.0.1` | 只有 host（协议取当前选中的） |
 * | `host:2121` | host + 端口 |
 *
 * ## 设计约束
 *
 * 1. **纯函数、零依赖**：不碰 `java.net.URI`（它对 `smb:` / `s3:` 这类非标准
 *    scheme 的行为不稳定，且 `URI("\\\\host\\share")` 直接抛）。手写解析，
 *    因此能在 JVM 单测里逐条钉死。
 * 2. **绝不猜错协议**：`https` 既可能是 WebDAV 也可能是 S3 endpoint —— 这里
 *    按"当前表单选中的协议"决定：选的是 WebDAV 就拆成 WebDAV，选的是 S3
 *    就拆成 S3 endpoint。**只有 scheme 明确点名了别的协议时才改协议**。
 * 3. **拆解不吞错**：解析不出 host 时返回 [Parsed] 但 `host` 为空 +
 *    [Parsed.warnings] 里有说明，UI 可以把提示画出来（用户输错了要知道错在哪）。
 */
object RemoteUrlParser {

    /**
     * 解析结果。
     *
     * @property protocol 解析出的协议；`null` 表示"沿用当前选中的协议"。
     * @property host 主机名 / IP / S3 endpoint 主机（不含 scheme、不含端口）。
     * @property port 端口；`0` = 输入里没写（用协议默认）。
     * @property user 用户名（`user@host` 形态）。
     * @property password 内联密码（`ftp://user:pass@host`）。**调用方必须把它
     *   写进 Keystore，不能留在配置里**。
     * @property path 路径部分（已规整、恒以 `/` 开头）。
     * @property secure 是否 https / ftps（WebDAV 与 S3 用）。
     * @property ftpEncryption FTP 系从 scheme 推出的加密方式。
     * @property smbShare SMB 从 URL 第一段解析出的共享名。
     * @property s3Bucket `s3://bucket/...` 形态里的 bucket。
     * @property warnings 解析过程中的可疑之处（面向用户的中文短句）。
     */
    data class Parsed(
        val protocol: RemoteProtocol? = null,
        val host: String = "",
        val port: Int = 0,
        val user: String = "",
        val password: String = "",
        val path: String = "/",
        val secure: Boolean = false,
        val ftpEncryption: FtpEncryption? = null,
        val smbShare: String = "",
        val s3Bucket: String = "",
        val warnings: List<String> = emptyList(),
    ) {
        /** 是否解析出了可用的主机。 */
        val hasHost: Boolean get() = host.isNotBlank()
    }

    /**
     * 解析一条地址。
     *
     * @param raw 用户输入。
     * @param currentProtocol 表单当前选中的协议（决定"裸 host"与 `https://` 的归属）。
     */
    fun parse(raw: String, currentProtocol: RemoteProtocol): Parsed {
        val input = raw.trim()
        if (input.isEmpty()) return Parsed()

        // ── 1) SMB 的 UNC 形态 `\\host\share\dir` ──
        if (input.startsWith("\\\\") || input.startsWith("//")) {
            return parseUnc(input)
        }

        // ── 2) 带 scheme 的形态 ──
        val schemeEnd = input.indexOf("://")
        // scp 形态 `user@host:/path`：有 `@`、有 `:` 但没有 `://`，且当前是 SFTP
        // （或用户粘了 `ssh` 风格）。放在 scheme 判断之前，因为它的 `:` 后面是路径。
        if (schemeEnd < 0 && looksLikeScp(input) && (currentProtocol == RemoteProtocol.SFTP || currentProtocol == RemoteProtocol.FTP)) {
            return parseScp(input)
        }
        if (schemeEnd > 0) {
            val scheme = input.substring(0, schemeEnd).lowercase()
            val rest = input.substring(schemeEnd + 3)
            return parseWithScheme(scheme, rest, currentProtocol)
        }

        // ── 3) 无 scheme：`user@host:port/path` / `host:port` / `host/path` / `host` ──
        return parseAuthority(input, currentProtocol, assumedScheme = "")
    }

    // ─────────────────────────── 内部 ───────────────────────────

    private fun looksLikeScp(input: String): Boolean {
        val at = input.lastIndexOf('@')
        if (at <= 0) return false
        val afterAt = input.substring(at + 1)
        val colon = afterAt.indexOf(':')
        if (colon <= 0) return false
        // `host:/path` —— 冒号后是 `/` 或空；`host:22` 是端口，不是 scp 形态。
        val afterColon = afterAt.substring(colon + 1)
        return afterColon.startsWith("/") || afterColon.isEmpty()
    }

    private fun parseScp(input: String): Parsed {
        val at = input.lastIndexOf('@')
        val user = input.substring(0, at)
        val rest = input.substring(at + 1)
        val colon = rest.indexOf(':')
        val host = rest.substring(0, colon)
        val path = rest.substring(colon + 1).ifBlank { "/" }
        return Parsed(
            protocol = RemoteProtocol.SFTP,
            host = host,
            port = 0,
            user = user,
            path = RemoteConfig.normalizeRemote(path),
            warnings = emptyList(),
        )
    }

    /** `\\host\share\dir` / `//host/share/dir`。 */
    private fun parseUnc(input: String): Parsed {
        val body = input.removePrefix("\\\\").removePrefix("//")
        val segments = body.split('\\', '/').filter { it.isNotEmpty() }
        if (segments.isEmpty()) return Parsed(warnings = listOf("UNC 路径缺少主机名"))
        val host = segments.first()
        val share = segments.getOrNull(1).orEmpty()
        val subPath = if (segments.size > 2) "/" + segments.drop(2).joinToString("/") else "/"
        return Parsed(
            protocol = RemoteProtocol.SMB,
            host = host,
            port = 0,
            path = RemoteConfig.normalizeRemote(subPath),
            smbShare = share,
            warnings = if (share.isEmpty()) listOf("UNC 路径里没有共享名") else emptyList(),
        )
    }

    private fun parseWithScheme(scheme: String, rest: String, currentProtocol: RemoteProtocol): Parsed {
        // scheme → 协议 + 附加语义
        val mapped: ProtocolGuess = when (scheme) {
            "ftp" -> ProtocolGuess(RemoteProtocol.FTP, FtpEncryption.NONE, secure = false)
            "ftps" -> {
                // `ftps://` 的语义有歧义：传统上指隐式 TLS（990），但很多软件用它
                // 泛指 FTPS。这里按**端口**判：显式给了 990 就是隐式，否则显式。
                val explicitPort = portOf(rest)
                if (explicitPort == PortDefaults.FTPS_IMPLICIT) {
                    ProtocolGuess(RemoteProtocol.FTPS, FtpEncryption.IMPLICIT_TLS, secure = true)
                } else {
                    ProtocolGuess(RemoteProtocol.FTPS, FtpEncryption.EXPLICIT_TLS, secure = true)
                }
            }
            "sftp", "ssh" -> ProtocolGuess(RemoteProtocol.SFTP, null, secure = false)
            "smb", "cifs" -> ProtocolGuess(RemoteProtocol.SMB, null, secure = false)
            "s3" -> ProtocolGuess(RemoteProtocol.S3, null, secure = true)
            "http" -> ProtocolGuess(
                if (currentProtocol == RemoteProtocol.S3) RemoteProtocol.S3 else RemoteProtocol.WEBDAV,
                null,
                secure = false,
            )
            "https", "dav", "davs", "webdav", "webdavs" -> ProtocolGuess(
                if (currentProtocol == RemoteProtocol.S3) RemoteProtocol.S3 else RemoteProtocol.WEBDAV,
                null,
                secure = true,
            )
            // 不认识的 scheme：不猜，只把 host 抽出来并警告。
            else -> ProtocolGuess(null, null, secure = false, unknownScheme = scheme)
        }

        val authorityAndPath = parseAuthority(rest, mapped.protocol ?: currentProtocol, scheme)
        val resolvedProtocol = mapped.protocol ?: currentProtocol
        val warnings = authorityAndPath.warnings.toMutableList()
        mapped.unknownScheme?.let {
            warnings += "不认识的 scheme「$it」，只取出了主机名"
        }

        // SMB：URL 第一段是共享名（`smb://host/share/dir`）。
        var share = ""
        var path = authorityAndPath.path
        if (resolvedProtocol == RemoteProtocol.SMB) {
            val segments = path.trim('/').split('/').filter { it.isNotEmpty() }
            if (segments.isNotEmpty()) {
                share = segments.first()
                path = if (segments.size > 1) "/" + segments.drop(1).joinToString("/") else "/"
            } else {
                warnings += "SMB 的 URL 里没有共享名（形如 smb://host/share）"
            }
        }

        // `s3://bucket/prefix`：bucket 在 host 位置。
        var bucket = ""
        var host = authorityAndPath.host
        if (scheme == "s3" && host.isNotBlank()) {
            bucket = host
            host = ""
            warnings += "s3:// 里的 bucket 已填入 Bucket；还需要填 Endpoint（AWS 可留空）"
        }

        return Parsed(
            protocol = mapped.protocol?.let { if (scheme == "s3") RemoteProtocol.S3 else it },
            host = host,
            port = authorityAndPath.port,
            user = authorityAndPath.user,
            password = authorityAndPath.password,
            path = RemoteConfig.normalizeRemote(path),
            secure = mapped.secure,
            ftpEncryption = mapped.ftpEncryption,
            smbShare = share,
            s3Bucket = bucket,
            warnings = warnings,
        )
    }

    /** `user:pass@host:port/path`。 */
    private fun parseAuthority(raw: String, currentProtocol: RemoteProtocol, assumedScheme: String): Parsed {
        val warnings = mutableListOf<String>()
        var rest = raw
        // 去掉可能的 query / fragment（用户从浏览器地址栏复制时经常带上）。
        val cut = rest.indexOfFirst { it == '?' || it == '#' }
        if (cut >= 0) {
            rest = rest.substring(0, cut)
            warnings += "已忽略 URL 的查询串 / 片段"
        }

        var user = ""
        var password = ""
        val at = rest.lastIndexOf('@')
        if (at > 0) {
            val userInfo = rest.substring(0, at)
            rest = rest.substring(at + 1)
            val colon = userInfo.indexOf(':')
            if (colon >= 0) {
                user = userInfo.substring(0, colon)
                password = userInfo.substring(colon + 1)
            } else {
                user = userInfo
            }
            // `http://user:pass@host` 里 userInfo 可能带百分号编码（`p%40ss`）。
            user = percentDecode(user)
            password = percentDecode(password)
        }

        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val rawPath = if (slash >= 0) rest.substring(slash) else ""

        // IPv6 字面量：`[::1]:2121`
        var host: String
        var port = 0
        if (authority.startsWith("[")) {
            val close = authority.indexOf(']')
            if (close < 0) {
                warnings += "IPv6 地址缺少右方括号"
                host = authority
            } else {
                host = authority.substring(1, close)
                val after = authority.substring(close + 1)
                if (after.startsWith(":")) {
                    port = after.removePrefix(":").toIntOrNull() ?: 0
                    if (port == 0 && after.length > 1) warnings += "端口不是数字"
                }
            }
        } else {
            val colon = authority.lastIndexOf(':')
            if (colon > 0) {
                host = authority.substring(0, colon)
                val portText = authority.substring(colon + 1)
                port = portText.toIntOrNull() ?: 0
                if (portText.isNotEmpty() && port == 0) {
                    warnings += "端口「$portText」不是数字，已忽略"
                    host = authority
                } else if (port > 65535) {
                    warnings += "端口 $port 越界，已忽略"
                    port = 0
                }
            } else {
                host = authority
            }
        }

        // 路径：WebDAV 的路径是 basePath，其余协议是起始目录。
        val path = if (rawPath.isEmpty()) "/" else RemoteConfig.normalizeRemote(percentDecode(rawPath))

        // 判断这一条是不是"看起来像别的协议"（用户把 `ftp://` 粘到了 WebDAV 表单）。
        val effective = when {
            assumedScheme.isNotEmpty() -> currentProtocol
            currentProtocol == RemoteProtocol.SFTP && user.isNotBlank() -> RemoteProtocol.SFTP
            else -> currentProtocol
        }

        if (host.isBlank()) warnings += "没解析出主机名"

        return Parsed(
            protocol = if (assumedScheme.isEmpty()) null else effective,
            host = host,
            port = port,
            user = user,
            password = password,
            path = path,
            warnings = warnings,
        )
    }

    private fun portOf(rest: String): Int {
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        val at = authority.lastIndexOf('@')
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close < 0) return 0
            return hostPort.substring(close + 1).removePrefix(":").toIntOrNull() ?: 0
        }
        val colon = hostPort.lastIndexOf(':')
        if (colon <= 0) return 0
        return hostPort.substring(colon + 1).toIntOrNull() ?: 0
    }

    private fun percentDecode(value: String): String = try {
        java.net.URLDecoder.decode(value, "UTF-8")
    } catch (_: Throwable) {
        value
    }

    /** scheme 映射的中间结果。 */
    private data class ProtocolGuess(
        val protocol: RemoteProtocol?,
        val ftpEncryption: FtpEncryption?,
        val secure: Boolean,
        val unknownScheme: String? = null,
    )

    // ─────────────────────────── 落到配置上 ───────────────────────────

    /**
     * 把解析结果**写进一条配置**（表单的"地址框失焦/确认"路径）。
     *
     * 要点：
     * - 该改协议就改协议（[RemoteConfig.withProtocol] 会重建 spec）；
     * - 明确给了端口才覆盖，没给就保持（用户可能刚在高级里改过端口）；
     * - WebDAV：`https://host/path` → `secure=true` + `basePath=/path`；
     * - S3：`http://ip:9000` → `host=ip` + `port=9000` + `secureEndpoint=false`；
     * - SMB：共享名与子路径分别落到 spec。
     *
     * **不动凭证**：解析出的内联密码由调用方交给 Keystore（返回值里另外给出）。
     *
     * @return 新配置；无法解析出主机时**原样返回**（不把用户刚填的东西抹掉）。
     */
    fun apply(raw: String, config: RemoteConfig): ApplyResult {
        val parsed = parse(raw, config.protocol)
        if (!parsed.hasHost && parsed.s3Bucket.isBlank() && parsed.smbShare.isBlank()) {
            // 只有一个路径或纯乱码：不改配置，只把警告交回去。
            return ApplyResult(config = config, credentials = RemoteCredentials(), warnings = parsed.warnings)
        }

        var next = config
        val targetProtocol = parsed.protocol ?: config.protocol
        if (targetProtocol != config.protocol) {
            next = next.withProtocol(targetProtocol)
        }

        if (parsed.host.isNotBlank()) next = next.copy(host = parsed.host)
        if (parsed.port > 0) next = next.copy(port = parsed.port)
        if (parsed.user.isNotBlank()) next = next.withUser(parsed.user)

        when (targetProtocol) {
            RemoteProtocol.ONEDRIVE -> return ApplyResult(config, RemoteCredentials(), listOf("请使用 Microsoft 登录"))
            RemoteProtocol.FTP, RemoteProtocol.FTPS -> {
                parsed.ftpEncryption?.let { next = next.withFtpEncryption(it) }
                // FTP 的路径是起始目录。
                if (parsed.path != "/") next = next.withStartDir(parsed.path)
            }
            RemoteProtocol.SFTP -> {
                if (parsed.path != "/") next = next.withStartDir(parsed.path)
            }
            RemoteProtocol.SMB -> {
                if (parsed.smbShare.isNotBlank()) next = next.withShare(parsed.smbShare)
                next = next.withStartDir(parsed.path)
            }
            RemoteProtocol.WEBDAV -> {
                val dav = next.dav ?: ProtocolSpec.WebDav()
                next = next.withSpec(
                    dav.copy(
                        secure = if (raw.trim().startsWith("http://", true)) false else parsed.secure || dav.secure,
                        // URL 的路径就是基路径（用户规格表：完整 URL 含 scheme + 路径）。
                        basePath = if (parsed.path == "/") dav.basePath else parsed.path,
                    ),
                )
            }
            RemoteProtocol.S3 -> {
                val s3 = next.s3 ?: ProtocolSpec.S3()
                next = next.withSpec(
                    s3.copy(
                        secureEndpoint = if (parsed.secure) true else false,
                        bucket = parsed.s3Bucket.ifBlank { s3.bucket },
                        // `http://ip:9000/prefix` 的路径部分当作前缀。
                        prefix = if (parsed.path == "/") s3.prefix else parsed.path,
                    ),
                )
            }
        }
        return ApplyResult(config = next, credentials = RemoteCredentials(password = parsed.password), warnings = parsed.warnings)
    }

    /**
     * [apply] 的结果。
     *
     * @property credentials 解析出的内联凭证（`user:pass@host` 里的密码）——
     *   调用方**必须**写进 [SecureCredentialStore]，不能留在配置里。
     * @property warnings 面向用户的提示。
     */
    data class ApplyResult(
        val config: RemoteConfig,
        val credentials: RemoteCredentials,
        val warnings: List<String>,
    )
}
