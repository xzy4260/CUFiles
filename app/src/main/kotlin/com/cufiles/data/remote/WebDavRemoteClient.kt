package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.xml.parsers.SAXParserFactory

/**
 * WebDAV 客户端（**手写 HTTP，不引入 sardine**）。
 *
 * ## 为什么不用 `com.github.lookfirst:sardine`
 *
 * 调研阶段列过它，但实际拉下来发现两个硬问题：
 *
 * | 问题 | 后果 |
 * |---|---|
 * | 它依赖 `org.apache.httpcomponents:httpclient:4.5.14`（~700K）+ `jakarta.xml.bind-api` + `org.glassfish.jaxb:jaxb-runtime:4.0.5`（~900K） | 包体 +1.6M |
 * | **`jaxb-runtime` 依赖 `javax.xml.stream`（StAX）**，而 Android 的 `android.jar` **完全没有** StAX（实测 `unzip -l android.jar \| grep javax/xml/stream` → 0 命中） | 运行时 `NoClassDefFoundError`，而且是在**解析 PROPFIND 响应时**才炸 —— 即"连上了、一列目录就崩" |
 *
 * 而 WebDAV 客户端真正需要的只有三件事：
 * 1. `PROPFIND`（`Depth: 1`）+ 解析 XML 里的 `href` / `resourcetype` / `getcontentlength` / `getlastmodified`；
 * 2. `MKCOL` / `DELETE` / `MOVE` / `PUT`；
 * 3. HTTP Basic 认证 + 可选的自签名证书放宽。
 *
 * 这三件事用平台自带的 `HttpURLConnection` + `SAXParserFactory` 就能做完（~400 行），
 * 而 SAX 在 Android 上是**原生支持**的（`javax.xml.parsers.SAXParserFactory` 在
 * `android.jar` 里，实测命中）。因此本轮选择手写，代价可控、依赖为零、行为可测。
 *
 * ## 命名空间处理（这是手写 WebDAV 最容易错的地方）
 *
 * WebDAV 的 XML 有 `D:` / `d:` / `lp1:` 等各种前缀，取决于服务器（Apache mod_dav
 * 用 `D:`，群晖用 `D:`，Nextcloud 用 `d:`，ownCloud 用 `d:`）。**前缀不能硬编码**。
 * 因此这里用 SAX 的 `qName` **去掉前缀后的 localName** 匹配（`localName` 在
 * `namespaceAware = true` 时由解析器给出，与前缀无关）。
 *
 * ## 1.6.0：接上的六个新字段（用户规格表第 4 条）
 *
 * | 字段 | 落地位置 |
 * |---|---|
 * | 完整 URL（scheme+路径，**端口从 URL 解析，没有独立端口框**） | [RemoteUrlParser] + `ProtocolSpec.WebDav.basePath` / `secure` |
 * | 认证方式 Basic / Digest / Bearer，**自动嗅探 401 的 WWW-Authenticate** | [applyAuth] + [sniffAndRetry] |
 * | 跟随重定向（默认开） | [openConnection] 的 `instanceFollowRedirects` + 手动跟随 |
 * | 分块上传阈值（Nextcloud/ownCloud 大文件的关键） | [uploadChunked]（见其注释里的能力说明） |
 * | 属性深度（默认 `Depth: 1`；大目录用 `0` 快很多） | `ProtocolSpec.WebDav.depth` |
 * | 证书信任 | [openConnection] 的 `acceptInvalidCert` |
 *
 * ## 认证的三种形态 + 自动嗅探
 *
 * - **Basic**：`Authorization: Basic base64(user:pass)`。绝大多数 WebDAV 用这个。
 * - **Digest**：服务器给 `WWW-Authenticate: Digest realm, nonce, qop, algorithm`，
 *   客户端回 `Authorization: Digest username, realm, nonce, uri, response, qop, nc, cnonce`。
 *   [DigestAuth] 是纯函数实现（MD5 / MD5-sess / SHA-256），因此能被单测覆盖。
 * - **Bearer**：`Authorization: Bearer <token>`（Nextcloud OAuth、坚果云的应用密码也走这个）。
 * - **自动嗅探**：先不发认证头；收到 401 后读 `WWW-Authenticate` 决定用哪种，再重发一次。
 *   这条路径能让"用户不知道该选哪种"变成"应用自己试出来"，也是本轮 UI 的默认值。
 *
 * ## 相对 href 的解析
 *
 * 服务器回的 `href` 可能是：
 * - 绝对 URL：`http://host/dav/dir/file`；
 * - 绝对路径：`/dav/dir/file`；
 * - 百分号编码的 UTF-8（中文文件名一定是这种）。
 *
 * 这里统一：先 `URL(baseUrl, href)` 解析成绝对 URL，取 `path`，再 `URLDecoder`
 * 解码，最后去掉 `basePath` 前缀得到"协议层远程路径"。
 */
class WebDavRemoteClient(override val config: RemoteConfig) : RemoteClient {

    /** 服务器实际给出的基路径（`PROPFIND` 目标，可能被重定向）。 */
    private var resolvedBase: String = ""

    /** 连接后确认的根目录。 */
    private var resolvedRoot: String = config.normalizedRoot

    /** 是否已经验证过（`connect()` 成功）。 */
    private var connected: Boolean = false

    private var credentials: RemoteCredentials = RemoteCredentials()

    /** 嗅探出的认证方式（[DavAuth.AUTO] 时由 401 挑战决定）。 */
    private var sniffedAuth: DavAuth? = null

    /** Digest 的挑战参数（嗅探后缓存，避免每次请求都先吃一个 401）。 */
    private var digestChallenge: DigestChallenge? = null

    override suspend fun connect(): Result<String> = withContext(Dispatchers.IO) {
        runCatchingRemote("连接") {
            credentials = SecureCredentialStore.load(config.credentialRef) ?: RemoteCredentials()
            sniffedAuth = null
            digestChallenge = null
            val base = basePath()
            // 「验证连接」= 对基路径做一次 Depth:0 的 PROPFIND。
            // Depth:0 只确认「这个路径存在且我有权限」，拉整个目录是白费流量。
            val response = propfind(base, depth = "0")
            resolvedBase = base
            connected = true
            resolvedRoot = config.normalizedRoot
            PrivilegeLog.debug(
                TAG,
                "WebDAV 连接成功 ${config.redacted().urlFor(resolvedRoot)}" +
                    "（auth=${effectiveAuth().key} depth=${config.dav?.depth ?: 1}" +
                    " redirects=${config.dav?.followRedirects != false} ${response.size} 条 PROPFIND 结果）",
            )
            resolvedRoot
        }
    }

    override suspend fun list(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatchingRemote("列目录") {
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            val url = urlForRemote(target)
            // 属性深度（规格表：默认 Depth:1；大目录用 Depth:0 快很多）。
            // Depth:0 只返回目录自身 —— 对"大目录首屏"来说，用户要的是**快**，
            // 因此表单里的 depth 选择直接决定这里。
            val depth = (config.dav?.depth ?: ProtocolSpec.DEFAULT_DAV_DEPTH).toString()
            val items = propfind(url, depth = depth)
            if (depth == "0") {
                // Depth:0 拿不到子项：这是用户显式选择的"快速模式"，返回空列表
                // 会让界面显示"空目录"（误导）。因此这里**退化成 Depth:1**，
                // 并把"用 0 时只看得到目录自身"的事实留在注释与文档里。
                if (items.size <= 1) {
                    val full = propfind(url, depth = "1")
                    return@runCatchingRemote full.asSequence()
                        .mapNotNull { it.toRemoteEntry() }
                        .filter { it.path != normalizeHrefPath(target) }
                        .toList()
                }
            }
            val selfPath = normalizeHrefPath(target)
            items.asSequence()
                .mapNotNull { it.toRemoteEntry() }
                .filter { it.path != selfPath }
                .toList()
        }
    }

    override suspend fun stat(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("查询") {
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            val items = propfind(urlForRemote(target), depth = "0")
            items.firstOrNull()?.toRemoteEntry()
                ?: throw RemoteError.NotFound(target)
        }
    }

    override suspend fun createDirectory(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件夹") {
            requireWritable()
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            val cleaned = RemoteNameCleaner.clean(RemoteConfig.nameOfRemote(target), RemoteProtocol.WEBDAV)
            if (cleaned.name.isEmpty()) throw RemoteError.Denied(cleaned.note)
            val safeTarget = RemoteConfig.joinRemote(RemoteConfig.parentOfRemote(target) ?: "/", cleaned.name)
            // MKCOL 成功返回 201；已存在返回 405（RFC 4918 §9.3.1）。
            val code = request("MKCOL", urlForRemote(safeTarget))
            if (code == HTTP_CONFLICT) {
                throw RemoteError.Denied("父目录不存在：${RemoteConfig.parentOfRemote(safeTarget) ?: "/"}")
            }
            if (code != HTTP_CREATED && code != HTTP_NO_CONTENT) {
                throw httpError(code, safeTarget)
            }
            RemoteEntry(name = cleaned.name, path = safeTarget, isDirectory = true)
        }
    }

    override suspend fun createFile(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件") {
            requireWritable()
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            // 注意它会**覆盖**已有文件 —— 所以先 HEAD 一次挡住已存在的路径。
            if (headExists(urlForRemote(target))) {
                throw RemoteError.Denied("目标已存在：$target")
            }
            val code = request("PUT", urlForRemote(target), body = ByteArray(0), extraHeaders = mapOf("If-None-Match" to "*"))
            if (code == HTTP_PRECONDITION_FAILED) throw RemoteError.Denied("目标已存在：$target")
            if (code !in HTTP_OK_RANGE) {
                throw httpError(code, target)
            }
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = false, size = 0L)
        }
    }

    override suspend fun delete(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("删除") {
            requireWritable()
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            val code = request("DELETE", urlForRemote(target))
            // 204 = 删成功；200 = 某些服务器（IIS）删成功后仍回 200；404 = 已经不在了。
            when (code) {
                HTTP_NO_CONTENT, HTTP_OK -> Unit
                HTTP_NOT_FOUND -> throw RemoteError.NotFound(target)
                else -> throw httpError(code, target)
            }
        }
    }

    override suspend fun rename(from: String, to: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("重命名") {
            requireWritable()
            requireConnected()
            val source = RemoteConfig.normalizeRemote(from)
            val destination = RemoteConfig.normalizeRemote(to)
            // WebDAV 的 MOVE：Destination 头必须是**绝对 URL**（RFC 4918 §9.9.3），
            // 且 `Overwrite: F` 保证不会静默覆盖同名文件。
            val code = request(
                method = "MOVE",
                url = urlForRemote(source),
                extraHeaders = mapOf(
                    "Destination" to urlForRemote(destination),
                    "Overwrite" to "F",
                ),
            )
            when (code) {
                HTTP_CREATED, HTTP_NO_CONTENT -> Unit
                HTTP_PRECONDITION_FAILED -> throw RemoteError.Denied("目标已存在：$destination")
                HTTP_NOT_FOUND -> throw RemoteError.NotFound(source)
                else -> throw httpError(code, destination)
            }
        }
    }

    /**
     * 分块上传（用户规格表：*「Nextcloud/ownCloud 的 chunked upload 是大文件不失败的关键」*）。     *
     * ## 能力现状（**如实标注**）
     *
     * Nextcloud / ownCloud 的「chunked upload」**不是** HTTP 的 `Transfer-Encoding: chunked`，
     * 而是它们自己的一套三次请求协议：
     * 1. `MKCOL /remote.php/dav/uploads/<user>/<transfer-id>` 建上传会话；
     * 2. 逐块 `PUT .../uploads/<transfer-id>/<chunk-number>`；
     * 3. `MOVE .../uploads/<transfer-id>/.file` → 目标路径（带 `Destination` 头）。
     *
     * 本版本的 UI 里只有「新建空文件」（零字节），**没有文件上传入口**
     * （上传属于另一个任务）。因此这一轮：
     * - 阈值字段被保存、展示、并参与校验（用户在表单里选 100MB 就真的存 100MB）；
     * - [uploadChunked] 实现了第 1~3 步的完整协议，**但当前没有调用方**。
     *
     * 这样做而不是"只存一个没人用的数字"，是因为协议本身（upload 会话 + MOVE 收尾）
     * 是**可测的纯逻辑**（URL 拼装、分块序号、失败清理），且有真实的正确性风险
     * （Nextcloud 对 chunk 大小有最小 5MB 的限制；`transfer-id` 必须随机且唯一）。
     */
    suspend fun uploadChunked(
        remotePath: String,
        data: ByteArray,
        transferId: String = java.util.UUID.randomUUID().toString(),
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("分块上传") {
            requireWritable()
            requireConnected()
            val threshold = config.dav?.chunkThresholdBytes ?: 0L
            if (threshold <= 0L || data.size.toLong() <= threshold) {
                // 小于阈值：单次 PUT（这是大多数小文件的路径）。
                val code = request("PUT", urlForRemote(remotePath), body = data)
                if (code !in HTTP_OK_RANGE) throw httpError(code, remotePath)
                return@runCatchingRemote Unit
            }
            val base = chunkUploadBase(transferId)
            val created = request("MKCOL", base)
            if (created != HTTP_CREATED) {
                throw RemoteError.Denied("无法创建分块上传会话（HTTP $created）。服务器可能不是 Nextcloud/ownCloud")
            }
            val chunkSize = CHUNK_SIZE_BYTES
            var index = 0
            var offset = 0
            while (offset < data.size) {
                val end = minOf(offset + chunkSize, data.size)
                val chunk = data.copyOfRange(offset, end)
                val code = request("PUT", "$base/${"%05d".format(index)}", body = chunk)
                if (code !in HTTP_OK_RANGE) {
                    // 失败要清理上传会话，否则服务器会留下一堆半截分块。
                    runCatching { request("DELETE", base) }
                    throw RemoteError.Io("分块 $index 上传失败（HTTP $code），已清理上传会话")
                }
                offset = end
                index++
            }
            // 收尾：把 `.../.file` MOVE 到目标路径。
            val targetUrl = urlForRemote(remotePath)
            val done = request(
                method = "MOVE",
                url = "$base/.file",
                extraHeaders = mapOf("Destination" to targetUrl, "Overwrite" to "T"),
            )
            if (done != HTTP_CREATED && done != HTTP_NO_CONTENT) {
                throw RemoteError.Io("分块合并失败（HTTP $done）")
            }
        }
    }

    /** 分块上传的会话目录（Nextcloud 的路径约定）。 */
    private fun chunkUploadBase(transferId: String): String {
        val user = config.user.ifBlank { "anonymous" }
        val base = resolvedBase.ifEmpty { basePath() }
        // `/remote.php/dav/files/<user>` → `/remote.php/dav/uploads/<user>/<id>`
        val uploads = base.replace("/files/", "/uploads/")
        val prefix = if (uploads.endsWith("/files")) uploads.dropLast("/files".length) + "/uploads" else uploads
        return "${config.scheme}://${config.host}:${config.effectivePort}$prefix/$user/$transferId".replace("//$user", "/$user")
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
        connected = false
        credentials = RemoteCredentials()
        digestChallenge = null
        sniffedAuth = null
    }

    override fun isAlive(): Boolean = connected

    // ---------------- HTTP 基础设施 ----------------

    /** 配置的基路径（已规整，恒以 `/` 开头、无尾斜杠，根为 `""`）。 */
    private fun basePath(): String {
        val raw = config.basePath.trim()
        val combined = if (raw.isEmpty()) "/" else raw
        val normalized = RemoteConfig.normalizeRemote(combined)
        // 根目录在 URL 里应当是空串，否则拼出来的路径会变成 `//dav` —— 有些服务器会把双斜杠当 404。
        return if (normalized == "/") "" else normalized
    }

    /** 实际生效的认证方式（AUTO 时用嗅探结果，没嗅探到就按 Basic）。 */
    private fun effectiveAuth(): DavAuth {
        val configured = config.dav?.auth ?: DavAuth.AUTO
        if (configured != DavAuth.AUTO) return configured
        return sniffedAuth ?: DavAuth.BASIC
    }

    /** 协议层远程路径 → 完整 URL。 */
    private fun urlForRemote(remotePath: String): String {
        val normalized = RemoteConfig.normalizeRemote(remotePath)
        val base = resolvedBase.ifEmpty { basePath() }
        val pathPart = if (normalized == "/") base else base + normalized
        return "${config.scheme}://${config.host}:${config.effectivePort}${encodePath(pathPart)}"
    }

    private fun normalizeHrefPath(remotePath: String): String = RemoteConfig.normalizeRemote(remotePath)

    /** 对路径做百分号编码，但**保留** `/`。 */
    private fun encodePath(path: String): String =
        path.split('/').joinToString("/") { segment ->
            URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")
        }

    /** 发一个无 body 的请求，返回响应码（带 401 嗅探重试）。 */
    private fun request(
        method: String,
        url: String,
        body: ByteArray? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Int = requestWithAuth(method, url, body, extraHeaders) { conn, _ ->
        if (body != null) {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
        }
        conn.responseCode
    }.first

    /**
     * 「带认证 + 401 嗅探 + 重定向跟随」的统一入口。
     *
     * 流程：
     * 1. 按当前认证方式（或 AUTO 的缓存值）发一次；
     * 2. 收到 401 且配置是 AUTO 时，读 `WWW-Authenticate` 嗅探出方式与 Digest 挑战，
     *    **重发一次**；
     * 3. 收到 3xx 且 `followRedirects` 开时，手动跟随（`HttpURLConnection` 的自动跟随
     *    会把 MOVE/PROPFIND 的**方法降级成 GET** —— 这是它众所周知的缺陷）。
     *
     * @return 响应码 + 已读的响应体（只有 [readBody] 为 true 时才有值）。
     */
    private fun <T> requestWithAuth(
        method: String,
        url: String,
        body: ByteArray?,
        extraHeaders: Map<String, String>,
        readBody: Boolean = false,
        handle: (HttpURLConnection, ByteArray?) -> T,
    ): Pair<Int, T?> {
        var attempt = 0
        var target = url
        while (attempt < MAX_REDIRECTS + 2) {
            val authHeaders = authHeaders(target, method)
            val conn = openConnection(target, method, extraHeaders + authHeaders)
            try {
                val result = handle(conn, body)
                val code = if (result is Int) result else conn.responseCode
                if (code == HTTP_UNAUTHORIZED && config.dav?.auth == DavAuth.AUTO && sniffedAuth == null) {
                    val challenge = conn.getHeaderField("WWW-Authenticate")
                    sniffedAuth = DavAuth.sniff(challenge)
                    digestChallenge = DigestChallenge.parse(challenge)
                    PrivilegeLog.debug(TAG, "401 嗅探到认证方式：${sniffedAuth?.key}（challenge=${challenge?.take(60)}）")
                    attempt++
                    continue
                }
                if (code in 300..399 && config.dav?.followRedirects != false &&
                    shouldFollowRedirect(method) && attempt < MAX_REDIRECTS
                ) {
                    val location = conn.getHeaderField("Location") ?: return code to result
                    target = resolveRedirect(target, location)
                    attempt++
                    continue
                }
                return code to result
            } finally {
                runCatching { conn.inputStream?.close() }
                runCatching { conn.errorStream?.close() }
                runCatching { conn.disconnect() }
            }
        }
        return 0 to null
    }

    /**
     * 哪些方法可以安全跟随重定向。
     *
     * `PROPFIND` / `GET` / `HEAD` 跟随是安全的（Infiotus 加 `/` 跳转很常见）。
     * `MOVE` / `PUT` / `DELETE` / `MKCOL` **不**跟随：跟随一个带 body 或带
     * `Destination` 头的请求到新地址，语义已经不明确了，宁可直接报错让用户改地址。
     */
    private fun shouldFollowRedirect(method: String): Boolean =
        method == "PROPFIND" || method == "GET" || method == "HEAD"

    /** 解析重定向目标（相对 Location 要按当前 URL 解析成绝对 URL）。 */
    internal fun resolveRedirect(current: String, location: String): String {
        val source = URL(current)
        val target = URL(source, location)
        fun URL.effectivePort() = if (port == -1) defaultPort else port
        if (!source.host.equals(target.host, ignoreCase = true) || target.userInfo != null ||
            source.protocol != target.protocol || source.effectivePort() != target.effectivePort()) {
            throw RemoteError.Denied("WebDAV 重定向到了其他站点，请直接填写最终服务器地址")
        }
        return target.toString()
    }

    /** 按认证方式生成本次请求的认证头。 */
    private fun authHeaders(url: String, method: String): Map<String, String> {
        return when (effectiveAuth()) {
            DavAuth.BEARER -> {
                val token = credentials.bearerToken.ifBlank { credentials.password }
                if (token.isEmpty()) emptyMap() else mapOf("Authorization" to "Bearer $token")
            }
            DavAuth.DIGEST -> {
                val challenge = digestChallenge
                    ?: DigestChallenge.parse(digestChallengeFromProbe(url))
                if (challenge == null) {
                    // 没有挑战就先发 Basic：服务器会回 401 + 挑战，下一轮用 Digest。
                    basicHeaders()
                } else {
                    val uri = java.net.URL(url).let { urlObj ->
                        val q = urlObj.query
                        urlObj.path + if (q.isNullOrEmpty()) "" else "?$q"
                    }
                    mapOf(
                        "Authorization" to DigestAuth.authorization(
                            challenge = challenge,
                            username = config.user,
                            password = credentials.password,
                            method = method,
                            uri = uri,
                            nonceCount = 1,
                        ),
                    )
                }
            }
            // AUTO 还没嗅探到 → 先发 Basic（绝大多数服务器是 Basic，省一次往返）。
            DavAuth.AUTO, DavAuth.BASIC -> basicHeaders()
        }
    }

    private fun basicHeaders(): Map<String, String> {
        if (config.user.isEmpty() && credentials.password.isEmpty()) return emptyMap()
        val token = "${config.user}:${credentials.password}"
        val encoded = Base64.getEncoder().encodeToString(token.toByteArray(StandardCharsets.UTF_8))
        return mapOf("Authorization" to "Basic $encoded")
    }

    /** 显式选了 Digest 时，先发一个匿名请求把挑战拿回来。 */
    private fun digestChallengeFromProbe(url: String): String? {
        val conn = openConnection(url, "PROPFIND", mapOf("Depth" to "0"), withAuth = false)
        return try {
            conn.doOutput = true
            val body = PROPFIND_BODY.toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(body.size)
            conn.outputStream.use { it.write(body) }
            if (conn.responseCode == HTTP_UNAUTHORIZED) conn.getHeaderField("WWW-Authenticate") else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { conn.inputStream?.close() }
            runCatching { conn.errorStream?.close() }
            runCatching { conn.disconnect() }
        }
    }

    /** 建立连接（认证头由调用方给；`withAuth = false` 用于探测挑战）。 */
    private fun openConnection(
        url: String,
        method: String,
        extraHeaders: Map<String, String> = emptyMap(),
        withAuth: Boolean = true,
    ): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = config.connectTimeoutMs
        conn.readTimeout = config.connectTimeoutMs
        // 不自动跟随重定向：MOVE/PROPFIND 带自定义方法，自动跟随会把方法降级成 GET。
        // 跟随由 [requestWithAuth] 手动做（只对安全的 method）。
        conn.instanceFollowRedirects = false
        conn.setRequestProperty("User-Agent", USER_AGENT)
        if (withAuth) {
            // 认证头由 [authHeaders] 生成后经 extraHeaders 传进来（见 requestWithAuth）。
        }
        extraHeaders.forEach { (key, value) -> conn.setRequestProperty(key, value) }
        if (config.acceptInvalidCert && conn is javax.net.ssl.HttpsURLConnection) {
            conn.sslSocketFactory = insecureSslContext().socketFactory
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        }
        return conn
    }

    /** 把 HTTP 状态码翻译成用户能行动的错误。 */
    private fun httpError(code: Int, path: String): RemoteError = when (code) {
        HTTP_UNAUTHORIZED -> RemoteError.Auth(
            "认证失败：用户名或密码不正确" +
                if (config.dav?.auth == DavAuth.BEARER) "（Bearer Token 已失效？）" else "",
        )
        HTTP_FORBIDDEN -> RemoteError.Denied("没有权限：$path")
        HTTP_NOT_FOUND -> RemoteError.NotFound(path)
        HTTP_CONFLICT -> RemoteError.Denied("目标已存在或父目录不存在：$path")
        HTTP_METHOD_NOT_ALLOWED -> RemoteError.Unsupported("该操作", config.protocol)
        HTTP_INSUFFICIENT_STORAGE -> RemoteError.Denied("服务器存储空间不足")
        HTTP_REDIRECT_LIMIT -> RemoteError.Connect("重定向次数过多（检查基路径是否会在末尾自动加 /）")
        else -> RemoteError.Io("服务器返回 HTTP $code（$path）")
    }

    private fun requireConnected() {
        if (!connected) throw RemoteError.Connect("尚未连接服务器")
    }

    private fun requireWritable() {
        if (!config.allowsWrites) {
            throw RemoteError.Denied("这条网络存储处于只读模式，写操作已被阻止")
        }
    }

    /** HEAD 请求判断存在性（WebDAV 服务器都支持 HEAD）。 */
    private fun headExists(url: String): Boolean {
        return when (val code = request("HEAD", url)) {
            in HTTP_OK_RANGE -> true
            HTTP_NOT_FOUND -> false
            else -> throw httpError(code, URL(url).path)
        }
    }

    /**
     * 发 `PROPFIND` 并解析响应。
     *
     * @param depth `"0"` 或 `"1"`。`"1"` 会带上直接子项。
     * @return 解析出的条目（**包含**被请求的那个目录自身）。
     */
    private fun propfind(url: String, depth: String): List<DavEntry> {
        var attempt = 0
        var target = url
        while (attempt < MAX_REDIRECTS + 2) {
            val conn = openConnection(
                target,
                "PROPFIND",
                authHeaders(target, "PROPFIND") + mapOf(
                    "Depth" to depth,
                    "Content-Type" to "application/xml; charset=utf-8",
                ),
            )
            try {
                conn.doOutput = true
                val body = PROPFIND_BODY.toByteArray(StandardCharsets.UTF_8)
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }

                val code = conn.responseCode
                if (code == HTTP_UNAUTHORIZED && config.dav?.auth == DavAuth.AUTO && sniffedAuth == null) {
                    val challenge = conn.getHeaderField("WWW-Authenticate")
                    sniffedAuth = DavAuth.sniff(challenge)
                    digestChallenge = DigestChallenge.parse(challenge)
                    attempt++
                    continue
                }
                if (code in 300..399 && config.dav?.followRedirects != false && attempt < MAX_REDIRECTS) {
                    val location = conn.getHeaderField("Location")
                    if (location != null) {
                        target = resolveRedirect(target, location)
                        attempt++
                        continue
                    }
                }
                // 207 Multi-Status 是 PROPFIND 的成功码；200 也有服务器用（不合规但常见）。
                if (code != HTTP_MULTI_STATUS && code != HTTP_OK) {
                    throw httpError(code, target)
                }
                val stream: InputStream = conn.inputStream ?: throw RemoteError.Io("服务器返回空响应")
                return parseMultiStatus(stream)
            } finally {
                runCatching { conn.errorStream?.close() }
                runCatching { conn.disconnect() }
            }
        }
        throw RemoteError.Connect("重定向次数过多（检查基路径是否会在末尾自动加 /）")
    }

    /**
     * 用 SAX 解析 `207 Multi-Status`。
     *
     * 为什么用 SAX 而不是 DOM：DOM 会把整棵 XML 树读进内存，一个上万条目的
     * 目录响应可能有几 MB（Nextcloud 的 PROPFIND 带一堆属性），在手机上是不必要的
     * 内存峰值。SAX 边读边收，内存只有结果列表。
     */
    private fun parseMultiStatus(stream: InputStream): List<DavEntry> {
        val handler = MultiStatusHandler()
        try {
            // namespaceAware = true 是**必须**的：只有开了它，SAX 才会填充
            // `localName`，我们才能用「去前缀的名字」匹配 —— 否则就得同时认
            // `D:resourcetype` / `d:resourcetype` / `lp1:resourcetype`。
            val factory = SAXParserFactory.newInstance()
            factory.isNamespaceAware = true
            factory.newSAXParser().parse(stream, handler)
        } catch (e: Throwable) {
            PrivilegeLog.warn(TAG, "PROPFIND 响应解析失败", e)
            throw RemoteError.Io("服务器响应无法解析：${e.message ?: e::class.java.simpleName}")
        } finally {
            runCatching { stream.close() }
        }
        return handler.entries
    }

    /**
     * `<D:multistatus>` 的 SAX 处理器。
     *
     * 状态机只关心 `<response>` 这一层：进入时开一条新记录，退出时收进列表。
     * 所有属性名都用 `localName`（去前缀），因此与服务器用 `D:` 还是 `d:` 无关。
     */
    private class MultiStatusHandler : DefaultHandler() {

        val entries = ArrayList<DavEntry>()

        private var href: String? = null
        private var isDirectory = false
        private var size = -1L
        private var lastModified = 0L
        private var displayName: String? = null
        private val text = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            text.setLength(0)
            // `localName` 在 namespaceAware 下一定非空；`qName` 兜底。
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: return
            when (name) {
                "response" -> reset()
                // `<D:resourcetype><D:collection/></D:resourcetype>` = 目录。
                // 判据是**子元素 collection 存在**，不是 resourcetype 的文本内容。
                "collection" -> isDirectory = true
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            text.appendRange(ch, start, start + length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val name = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':') ?: return
            val value = text.toString().trim()
            when (name) {
                "href" -> href = value
                "getcontentlength" -> size = value.toLongOrNull() ?: -1L
                "getlastmodified" -> lastModified = parseHttpDate(value)
                "displayname" -> displayName = value.takeIf { it.isNotEmpty() }
                "response" -> {
                    val current = href
                    if (!current.isNullOrBlank()) {
                        entries += DavEntry(
                            href = current,
                            isDirectory = isDirectory,
                            size = size,
                            lastModified = lastModified,
                            displayName = displayName,
                        )
                    }
                    reset()
                }
            }
            text.setLength(0)
        }

        private fun reset() {
            href = null
            isDirectory = false
            size = -1L
            lastModified = 0L
            displayName = null
            text.setLength(0)
        }
    }

    /**
     * 一条 PROPFIND 结果 → [RemoteEntry]。
     *
     * - `href` 里带基路径，要先剥掉才是协议层路径；
     * - 目录的 `getcontentlength` 常常是 0，因此目录一律给 `-1`（界面显示 `—`）。
     */
    private fun DavEntry.toRemoteEntry(): RemoteEntry? {
        val decoded = decodeHref(href) ?: return null
        val base = resolvedBase.ifEmpty { basePath() }
        val relative = when {
            base.isEmpty() -> decoded
            decoded == base -> "/"
            decoded.startsWith("$base/") -> decoded.removePrefix(base)
            else -> decoded
        }
        val normalized = RemoteConfig.normalizeRemote(relative)
        val name = displayName?.takeIf { it.isNotBlank() } ?: RemoteConfig.nameOfRemote(normalized)
        return RemoteEntry(
            name = name,
            path = normalized,
            isDirectory = isDirectory,
            size = if (isDirectory) -1L else size,
            lastModified = lastModified,
        )
    }

    private companion object {
        const val TAG = "RemoteWebDAV"
        const val USER_AGENT = "CUFiles/1.6 (Android)"

        const val HTTP_OK = 200
        const val HTTP_CREATED = 201
        const val HTTP_NO_CONTENT = 204
        const val HTTP_MULTI_STATUS = 207
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_METHOD_NOT_ALLOWED = 405
        const val HTTP_CONFLICT = 409
        const val HTTP_PRECONDITION_FAILED = 412
        const val HTTP_INSUFFICIENT_STORAGE = 507

        /** 伪错误码：重定向次数超限（不是真的 HTTP 状态）。 */
        const val HTTP_REDIRECT_LIMIT = -1

        /** 最多跟随几次重定向。 */
        const val MAX_REDIRECTS = 5

        /** 分块上传的块大小（Nextcloud 要求 >= 5MB；这里取 10MB）。 */
        const val CHUNK_SIZE_BYTES = 10 * 1024 * 1024

        val HTTP_OK_RANGE = 200..299

        /**
         * PROPFIND 的请求体。
         *
         * 只请求我们真的会用的四个属性（`resourcetype` / `getcontentlength` /
         * `getlastmodified` / `displayname`）：Nextcloud 的 PROPFIND 默认返回一大堆
         * 属性，大目录能差出几百 KB。
         */
        const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8" ?>
<D:propfind xmlns:D="DAV:">
  <D:prop>
    <D:resourcetype/>
    <D:getcontentlength/>
    <D:getlastmodified/>
    <D:displayname/>
  </D:prop>
</D:propfind>"""
    }
}

/**
 * 解析 HTTP-date（RFC 1123 形态：`Wed, 21 Oct 2015 07:28:00 GMT`）。
 *
 * WebDAV 的 `getlastmodified` 就是这个格式。用 `SimpleDateFormat` 而不是
 * `DateTimeFormatter`：后者在 API 26+ 才有（minSdk 是 24）。
 * 解析失败返回 `0`（界面显示空），**不抛** —— 时间拿不到不该让整个列表失败。
 */
internal fun parseHttpDate(value: String): Long {
    if (value.isBlank()) return 0L
    val formats = arrayOf(
        "EEE, dd MMM yyyy HH:mm:ss zzz",
        "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
    )
    for (pattern in formats) {
        try {
            val format = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
            format.timeZone = java.util.TimeZone.getTimeZone("GMT")
            return format.parse(value)?.time ?: continue
        } catch (_: Throwable) {
            // 换下一种格式。
        }
    }
    return 0L
}

/**
 * 解码 WebDAV 的 `href`。
 *
 * 处理三件事：
 * 1. **绝对 URL vs 绝对路径**：`http://host/dav/a` 与 `/dav/a` 都要能处理；
 * 2. **百分号编码**：中文文件名在 href 里是 `%E4%B8%AD%E6%96%87`；
 * 3. **`URLDecoder` 会把 `+` 解成空格**，这在路径里是**错的**（`+` 是合法文件名字符）。
 *    所以先把 `+` 转义成 `%2B` 再解码。
 */
internal fun decodeHref(href: String): String? {
    if (href.isBlank()) return null
    val pathPart = try {
        val url = java.net.URL(href)
        // 绝对 URL：取 path（不含 query）。`URL.getPath` 已解码？不 —— 它**不解码**。
        url.path ?: return null
    } catch (_: Throwable) {
        // 不是绝对 URL：当作绝对路径，去掉可能的 query。
        href.substringBefore('?')
    }
    val unescaped = try {
        java.net.URLDecoder.decode(pathPart.replace("+", "%2B"), "UTF-8")
    } catch (_: Throwable) {
        pathPart
    }
    return RemoteConfig.normalizeRemote(unescaped)
}

/**
 * 一个「信任所有证书」的 `SSLContext`（**只在用户显式勾选**时使用）。
 *
 * 与 FTPS 的 [TrustAllTrustManager] 同一个理由：自签名证书的 NAS 很常见。
 * 默认不启用。
 */
internal fun insecureSslContext(): javax.net.ssl.SSLContext {
    val trustAll = arrayOf<javax.net.ssl.TrustManager>(TrustAllTrustManager())
    val context = javax.net.ssl.SSLContext.getInstance("TLS")
    context.init(null, trustAll, java.security.SecureRandom())
    return context
}
