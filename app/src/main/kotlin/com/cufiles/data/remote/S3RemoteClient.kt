package com.cufiles.data.remote

import com.cufiles.data.PrivilegeLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.xml.parsers.DocumentBuilderFactory

/** 兼容 S3 SigV4 的对象客户端。非空前缀改名先复制并核对所有目标对象，再逐个删除原对象。 */
class S3RemoteClient(override val config: RemoteConfig) : RemoteClient {

    /** 连接后确认的根前缀（已规整、无尾斜杠；根为 `""`）。 */
    private var resolvedRoot: String = ""

    private var connected: Boolean = false

    /** S3 的凭证（Secret / Session Token 只在运行时从 Keystore 读一次）。 */
    private var credentials: RemoteCredentials = RemoteCredentials()

    override suspend fun connect(): Result<String> = withContext(Dispatchers.IO) {
        runCatchingRemote("连接") {
            val spec = config.s3 ?: ProtocolSpec.S3()
            if (!spec.signature.supported) {
                throw RemoteError.Unsupported(
                    "Signature V2 已不再支持（本客户端只实现 SigV4）",
                    RemoteProtocol.S3,
                )
            }
            credentials = SecureCredentialStore.load(config.credentialRef) ?: RemoteCredentials()
            if (config.bucket.isBlank()) throw RemoteError.Connect("S3 必须填写 Bucket")
            if (config.accessKey.isBlank()) {
                throw RemoteError.Connect("S3 必须填写 Access Key ID")
            }
            if (credentials.secretKey.isBlank()) {
                throw RemoteError.Connect("S3 必须填写 Secret Access Key（它保存在加密存储里）")
            }
            if (spec.useSessionToken && credentials.sessionToken.isBlank()) {
                throw RemoteError.Connect(
                    "勾选了「使用 STS 临时凭证」，但没有 Session Token。请补填，或取消这个开关",
                )
            }
            // 「验证连接」= ListObjectsV2 拉一个 key（max-keys=1）。
            // 这是权限最小、代价最小的验证方式：只要凭证对且有 ListBucket 权限就能过。
            listObjects(prefix = directoryPrefix(config.normalizedRoot), maxKeys = 1)
            connected = true
            resolvedRoot = config.normalizedRoot
            PrivilegeLog.debug(
                TAG,
                "S3 连接成功 ${config.redacted().urlFor(resolvedRoot)}（bucket=${config.bucket}）",
            )
            resolvedRoot
        }
    }

    override suspend fun list(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatchingRemote("列目录") {
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            val prefix = directoryPrefix(target)
            // `delimiter=/` 让 S3 把「更深层的 key」折叠成 `CommonPrefixes`，
            // 这正是我们要的「列一层」语义。不带它会把整个 bucket 的所有 key 都拉回来。
            val listing = listDirectory(prefix)
            val entries = ArrayList<RemoteEntry>(listing.commonPrefixes.size + listing.contents.size)
            // 子目录来自 CommonPrefixes。
            listing.commonPrefixes.forEach { commonPrefix ->
                val dirPath = RemoteConfig.normalizeRemote("/$commonPrefix")
                // ⚠️ 语义陷阱 ③：合成的"目录"没有真实修改时间。
                // 这里**不给** lastModified（默认 = Timestamps.UNKNOWN），
                // 界面据此显示空而不是 1970-01-01。
                entries += RemoteEntry(
                    name = RemoteConfig.nameOfRemote(dirPath),
                    path = dirPath,
                    isDirectory = true,
                    lastModified = Timestamps.UNKNOWN,
                )
            }
            // 文件来自 Contents；跳过「目录占位对象」（零字节 + 以 / 结尾）。
            listing.contents.forEach { object_ ->
                val key = object_.key
                if (key.endsWith("/")) return@forEach
                val entryPath = RemoteConfig.normalizeRemote("/$key")
                entries += RemoteEntry(
                    name = RemoteConfig.nameOfRemote(entryPath),
                    path = entryPath,
                    isDirectory = false,
                    size = object_.size,
                    lastModified = object_.lastModified,
                )
            }
            entries
        }
    }

    override suspend fun stat(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("查询") {
            requireConnected()
            val target = RemoteConfig.normalizeRemote(path)
            if (target == config.normalizedRoot) {
                return@runCatchingRemote RemoteEntry(
                    name = RemoteConfig.nameOfRemote(target),
                    path = target,
                    isDirectory = true,
                )
            }
            val key = keyOf(target)
            // 先试 HEAD object（文件）；404 再试「是不是一个前缀」（目录）。
            val head = headObject(key)
            if (head != null) {
                return@runCatchingRemote RemoteEntry(
                    name = RemoteConfig.nameOfRemote(target),
                    path = target,
                    isDirectory = false,
                    size = head.first,
                    lastModified = head.second,
                )
            }
            // 目录判定：拉一次 `prefix = "$key/"`，有任何一个 key 就说明这个"目录"存在。
            val child = listObjects(prefix = "$key/", maxKeys = 1)
            if (child.commonPrefixes.isNotEmpty() || child.contents.isNotEmpty()) {
                return@runCatchingRemote RemoteEntry(
                    name = RemoteConfig.nameOfRemote(target),
                    path = target,
                    isDirectory = true,
                )
            }
            throw RemoteError.NotFound(target)
        }
    }

    override suspend fun createDirectory(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件夹") {
            requireConnected()
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            if (target == "/" || target == config.normalizedRoot) throw RemoteError.Denied("不能覆盖存储根目录")
            // 目录占位对象：零字节、key 以 `/` 结尾。这是 S3 控制台的标准做法。
            val key = keyOf(target) + "/"
            putObject(key, ByteArray(0))
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = true)
        }
    }

    override suspend fun createFile(path: String): Result<RemoteEntry> = withContext(Dispatchers.IO) {
        runCatchingRemote("新建文件") {
            requireConnected()
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            if (target == "/" || target == config.normalizedRoot) throw RemoteError.Denied("不能覆盖存储根目录")
            val key = keyOf(target)
            // 先 HEAD 挡住已存在 —— PutObject 是**无条件覆盖**，静默清空用户文件是数据丢失。
            if (headObject(key) != null) {
                throw RemoteError.Denied("目标已存在：$target")
            }
            putObject(key, ByteArray(0))
            RemoteEntry(name = RemoteConfig.nameOfRemote(target), path = target, isDirectory = false, size = 0L)
        }
    }

    override suspend fun delete(path: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("删除") {
            requireConnected()
            requireWritable()
            val target = RemoteConfig.normalizeRemote(path)
            if (target == "/" || target == config.normalizedRoot) throw RemoteError.Denied("不能删除存储根目录")
            val key = keyOf(target)
            if (headObject(key) != null) deleteObject(key) else {
                val remaining = listObjects("$key/", maxKeys = 2)
                if (remaining.contents.any { it.key != "$key/" } || remaining.nextToken != null) {
                    throw RemoteError.Denied("目录仍有内容，请刷新后重试")
                }
                deleteObject("$key/")
            }
        }
    }

    override suspend fun rename(from: String, to: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatchingRemote("重命名") {
            requireConnected()
            requireWritable()
            val source = keyOf(from)
            val dest = keyOf(to)
            if (source.isBlank() || dest.isBlank() || from == config.normalizedRoot || to == config.normalizedRoot || dest.startsWith("$source/")) {
                throw RemoteError.Denied("不能移动根目录或移入自身")
            }
            if (headObject(dest) != null || isDirectoryKey(to)) throw RemoteError.Denied("目标已存在")
            val file = headObject(source)
            val objects = if (file != null) listOf(S3Object(source, file.first, file.second)) else {
                val pages = mutableListOf<S3Object>()
                val seen = mutableSetOf<String>()
                var token: String? = null
                do {
                    val page = listObjects("$source/", token = token)
                    if (page.contents.any { !it.key.startsWith("$source/") }) throw RemoteError.Io("S3 返回范围外的对象")
                    pages.addAll(page.contents)
                    token = page.nextToken
                    if (token != null && !seen.add(token)) throw RemoteError.Io("S3 返回重复分页标记")
                } while (token != null)
                pages
            }
            if (objects.isEmpty()) throw RemoteError.NotFound(from)
            for (obj in objects) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val target = dest + obj.key.removePrefix(source)
                if (obj.size > SINGLE_COPY_LIMIT_BYTES) multipart(target, obj.size, null, obj.key)
                else copyObject(obj.key, target)
                if (headObject(target)?.first != obj.size) throw RemoteError.Io("无法确认复制结果，已保留源对象")
            }
            for (obj in objects) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val original = headObject(obj.key)
                if (original == null || original.first != obj.size || (obj.lastModified > 0 && original.second / 1000 != obj.lastModified / 1000)) {
                    throw RemoteError.Io("源对象已变更，已停止删除")
                }
                deleteObject(obj.key)
            }
        }
    }

    override suspend fun openRead(path: String): Result<InputStream> = withContext(Dispatchers.IO) {
        runCatchingRemote("读取对象") {
            requireConnected()
            val key = keyOf(path)
            val (host, urlPath) = endpointFor(key)
            val conn = signedConnection("GET", "${config.scheme}://$host$urlPath", host, urlPath, "", null, emptyMap())
            try {
                conn.setRequestProperty("Accept-Encoding", "identity")
                if (conn.responseCode !in HTTP_OK_RANGE) throw httpError(conn.responseCode, key)
                object : RemoteReadStream(conn.inputStream) {
                    override fun onClosed() = conn.disconnect()
                }
            } catch (e: Throwable) { conn.disconnect(); throw e }
        }
    }

    override suspend fun writeFile(path: String, size: Long, body: InputStream) = withContext(Dispatchers.IO) {
        runCatchingRemote("上传对象") {
            requireWritable()
            requireConnected()
            val key = keyOf(path)
            if (size < 0) throw RemoteError.Io("无法确定对象大小")
            if (size <= PART_SIZE) putObject(key, body.readPart(size.toInt()))
            else multipart(key, size, body, null)
        }
    }

    private fun InputStream.readPart(length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = read(bytes, offset, length - offset)
            if (n <= 0) throw RemoteError.Io("读取源文件时提前结束")
            offset += n
        }
        return bytes
    }

    private suspend fun multipart(key: String, size: Long, body: InputStream?, copyFrom: String?) {
        val partSize = if (copyFrom != null) 1024L * 1024 * 1024 else PART_SIZE
        if (size > partSize * 10000L) throw RemoteError.Io("超出 S3 的 10000 个分片限制")
        fun check(result: S3Response): S3Response {
            if (result.code !in HTTP_OK_RANGE) throw httpError(result.code, key)
            return result
        }
        val init = check(execute("POST", key, "uploads=", ByteArray(0)))
        val id = s3Root(init.body.orEmpty(), "InitiateMultipartUploadResult").getElementsByTagName("UploadId").item(0).textContent
        val query = "uploadId=${percentEncode(id)}"
        var done = false
        try {
            var offset = 0L
            var number = 0
            val xml = StringBuilder("<CompleteMultipartUpload>")
            while (offset < size) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                val length = minOf(size - offset, partSize)
                val part = "partNumber=${++number}&$query"
                val tag = if (copyFrom == null) {
                    check(execute("PUT", key, part, body!!.readPart(length.toInt()))).etag
                } else {
                    val copied = check(execute("PUT", key, part, ByteArray(0), mapOf(
                        "x-amz-copy-source" to "/${config.bucket}/${percentEncode(copyFrom)}",
                        "x-amz-copy-source-range" to "bytes=$offset-${offset + length - 1}")))
                    s3Root(copied.body.orEmpty(), "CopyPartResult").getElementsByTagName("ETag").item(0)?.textContent
                } ?: throw RemoteError.Io("S3 未返回分片标识")
                xml.append("<Part><PartNumber>$number</PartNumber><ETag>")
                    .append(tag.replace("&", "&amp;").replace("<", "&lt;")).append("</ETag></Part>")
                offset += length
            }
            val response = check(execute("POST", key, query, xml.append("</CompleteMultipartUpload>").toString().toByteArray(),
                mapOf("If-None-Match" to "*", "Content-Type" to "application/xml")))
            s3Root(response.body.orEmpty(), "CompleteMultipartUploadResult")
            done = true
        } finally {
            if (!done) runCatching { execute("DELETE", key, query, null) }
        }
    }

    override fun close() {
        // HttpURLConnection 每条请求独立，无会话可关。
        connected = false
        credentials = RemoteCredentials()
    }

    override fun isAlive(): Boolean = connected

    // ---------------- S3 操作 ----------------

    /** 远程路径 → S3 key（去掉前导 `/`）。 */
    internal fun keyOf(remotePath: String): String = RemoteConfig.normalizeRemote(remotePath).trim('/')

    internal fun directoryPrefix(path: String): String = keyOf(path).let { if (it.isEmpty()) it else "$it/" }

    /** 该远程路径是不是「目录」（用于 delete 决定要不要补 `/`）。 */
    private fun isDirectoryKey(remotePath: String): Boolean {
        val listing = listObjects(prefix = keyOf(remotePath) + "/", maxKeys = 1)
        return listing.commonPrefixes.isNotEmpty() || listing.contents.isNotEmpty()
    }

    /** `ListObjectsV2` 的结果。 */
    private data class Listing(
        val commonPrefixes: List<String>,
        val contents: List<S3Object>,
        val nextToken: String? = null,
    )

    private data class S3Object(val key: String, val size: Long, val lastModified: Long)

    private suspend fun listDirectory(prefix: String): Listing {
        val seen = mutableSetOf<String>()
        val directories = ArrayList<String>()
        val files = ArrayList<S3Object>()
        var token: String? = null
        do {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val page = listObjects(prefix, delimiter = "/", token = token)
            directories.addAll(page.commonPrefixes)
            files.addAll(page.contents)
            token = page.nextToken
            if (token != null && !seen.add(token)) throw RemoteError.Io("S3 返回重复分页标记，目录不完整")
        } while (token != null)
        return Listing(directories, files)
    }

    private fun listObjects(
        prefix: String,
        delimiter: String? = null,
        maxKeys: Int = MAX_KEYS,
        token: String? = null,
    ): Listing {
        val query = s3ListQuery(prefix, delimiter, maxKeys, token)
        val response = execute(
            method = "GET",
            key = "",
            query = query,
            body = null,
        )
        if (response.code !in HTTP_OK_RANGE) throw httpError(response.code, prefix)
        val xml = response.body ?: throw RemoteError.Io("ListObjects 返回空响应")
        return parseListing(xml)
    }

    /** `HEAD /{key}`：返回 `(size, lastModified)`；不存在返回 `null`。 */
    private fun headObject(key: String): Pair<Long, Long>? {
        val response = execute(method = "HEAD", key = key, query = "", body = null)
        if (response.code == HTTP_NOT_FOUND) return null
        if (response.code !in HTTP_OK_RANGE) throw httpError(response.code, key)
        return (response.contentLength) to (response.lastModified)
    }

    /** `PUT /{key}`。 */
    private fun putObject(key: String, body: ByteArray) {
        val response = execute(method = "PUT", key = key, query = "", body = body, extraHeaders = mapOf("If-None-Match" to "*"))
        if (response.code == 412) throw RemoteError.Denied("目标已存在：$key")
        if (response.code !in HTTP_OK_RANGE) throw httpError(response.code, key)
    }

    /** `DELETE /{key}`。 */
    private fun deleteObject(key: String) {
        val response = execute(method = "DELETE", key = key, query = "", body = null)
        // S3 的 DELETE 对不存在的 key 也返回 204（幂等）。因此 204/200 都算成功。
        if (response.code !in HTTP_OK_RANGE && response.code != HTTP_NOT_FOUND) {
            throw httpError(response.code, key)
        }
    }

    /** `PUT /{destination}` + `x-amz-copy-source`。 */
    private fun copyObject(sourceKey: String, destinationKey: String) {
        val copySource = "${config.bucket}/${percentEncode(sourceKey)}"
        val response = execute(
            method = "PUT",
            key = destinationKey,
            query = "",
            body = ByteArray(0),
            extraHeaders = mapOf("x-amz-copy-source" to "/$copySource"),
        )
        if (response.code !in HTTP_OK_RANGE) throw httpError(response.code, destinationKey)
        // CopyObject 即使 HTTP 状态为 200，正文也可能是 Error。只有明确成功才允许删除源对象。
        val result = s3Root(response.body.orEmpty(), "CopyObjectResult")
        if (result.getElementsByTagName("ETag").item(0)?.textContent.isNullOrBlank()) {
            throw RemoteError.Io("无法确认对象复制成功，已保留源文件")
        }
    }

    /** 一次已签名的请求结果。 */
    private data class S3Response(
        val code: Int,
        val etag: String?,
        val body: String?,
        val contentLength: Long,
        val lastModified: Long,
    )

    /**
     * 发一次 SigV4 签名的请求。
     *
     * ## endpoint 的两种寻址方式
     *
     * - **virtual-hosted**（默认，AWS）：`https://bucket.s3.region.amazonaws.com/key`；
     * - **path-style**（[RemoteConfig.pathStyle]）：`https://endpoint/bucket/key`。
     *
     * MinIO / Ceph / 阿里云 OSS 的 S3 兼容端点通常需要 path-style（它们没有
     * 通配 DNS）。AWS 自己在 2020 年后也**仍然支持** path-style，所以默认用
     * virtual-hosted、需要时让用户勾选 —— 这是与 AWS 控制台一致的口径。
     */
    private fun execute(
        method: String,
        key: String,
        query: String,
        body: ByteArray?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): S3Response {
        val (host, urlPath) = endpointFor(key)
        val urlString = "${config.scheme}://$host$urlPath" + if (query.isEmpty()) "" else "?$query"
        return signedRequest(method, urlString, host, urlPath, key, query, body, extraHeaders)
    }

    /**
     * 对任意 URL 发一个 SigV4 签名的请求（[execute] 与 [listBuckets] 共用）。
     *
     * `host` 必须**与 URL 里的 authority 完全一致**（含端口规则）——
     * 签名里的 `host` 头与服务端实际收到的不一致就是 `SignatureDoesNotMatch`。
     */
    private fun signedRequest(
        method: String,
        urlString: String,
        host: String,
        urlPath: String,
        key: String,
        query: String,
        body: ByteArray?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): S3Response {
        val conn = signedConnection(method, urlString, host, urlPath, query, body, extraHeaders)
        try {
            if (body != null) {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(body.size)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val contentLength = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L
            val lastModified = parseHttpDate(conn.getHeaderField("Last-Modified") ?: "")
            val stream: InputStream? = if (code in HTTP_OK_RANGE) conn.inputStream else conn.errorStream
            val text = stream?.use { readAll(it) }
            return S3Response(code, conn.getHeaderField("ETag"), text, contentLength, lastModified)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /**
     * 计算 `(host, path)`。
     *
     * virtual-hosted 模式下 host 变成 `bucket.` 前缀；path-style 下 bucket 是路径第一段。
     * 两种情况下**参与签名的 host 必须与实际 Host 头一致** —— 这是 SigV4 最常见的失败原因
     * （`SignatureDoesNotMatch`，而 AWS 不会告诉你是 host 的问题）。
     */
    private fun signedConnection(method: String, urlString: String, host: String, urlPath: String, query: String,
                                 body: ByteArray?, extraHeaders: Map<String, String>): HttpURLConnection {
        val payloadHash = if (body == null) EMPTY_SHA256 else S3Signer.sha256Hex(body)

        // SigV4 的时间戳必须是 UTC、格式 `yyyyMMdd'T'HHmmss'Z'`。
        val now = System.currentTimeMillis()
        val amzDate = S3Signer.formatAmzDate(now)
        val dateStamp = amzDate.substring(0, 8)

        // 参与签名的 header 必须**全部小写**且按字典序排列（AWS 规范）。
        val headers = sortedMapOf<String, String>()
        headers["host"] = host
        headers["x-amz-content-sha256"] = payloadHash
        headers["x-amz-date"] = amzDate
        // STS 临时凭证：必须带 `x-amz-security-token`，且它**参与签名**。
        // 用户规格表点名要求支持 ST S —— 不带它的表现是签名看起来对但被拒（403）。
        val spec = config.s3 ?: ProtocolSpec.S3()
        if (spec.useSessionToken && credentials.sessionToken.isNotBlank()) {
            headers["x-amz-security-token"] = credentials.sessionToken
        }
        extraHeaders.forEach { (name, value) -> headers[name.lowercase(Locale.ROOT)] = value }
        if (body != null) {
            headers["content-length"] = body.size.toString()
            headers.putIfAbsent("content-type", "application/octet-stream")
        }

        // 列表参数已按键排序并逐个编码，和实际 URL 共用，避免将 %2F 重复编码。
        val canonicalQuery = query
        val signedHeaders = headers.keys.joinToString(";")
        val canonicalHeaders = headers.entries.joinToString("") { (name, value) ->
            "$name:${value.trim().replace(Regex("\\s+"), " ")}\n"
        }
        val canonicalRequest = listOf(
            method,
            urlPath.ifEmpty { "/" },
            canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadHash,
        ).joinToString("\n")

        val scope = "$dateStamp/${config.region.ifBlank { "us-east-1" }}/s3/aws4_request"
        val stringToSign = listOf(
            "AWS4-HMAC-SHA256",
            amzDate,
            scope,
            S3Signer.sha256Hex(canonicalRequest.toByteArray(StandardCharsets.UTF_8)),
        ).joinToString("\n")

        val signingKey = S3Signer.deriveSigningKey(
            secretKey = credentials.secretKey,
            dateStamp = dateStamp,
            region = config.region.ifBlank { "us-east-1" },
            service = "s3",
        )
        val signature = S3Signer.hmacSha256Hex(signingKey, stringToSign.toByteArray(StandardCharsets.UTF_8))
        val authorization = "AWS4-HMAC-SHA256 Credential=${config.accessKey}/$scope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        val conn = URL(urlString).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = config.connectTimeoutMs
        conn.readTimeout = config.connectTimeoutMs
        conn.instanceFollowRedirects = false
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        conn.setRequestProperty("Authorization", authorization)
        if (config.acceptInvalidCert && conn is javax.net.ssl.HttpsURLConnection) {
            conn.sslSocketFactory = insecureSslContext().socketFactory
            conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true }
        }
        return conn
    }

    private fun endpointFor(key: String): Pair<String, String> {
        val encodedKey = key.split('/').joinToString("/") { percentEncode(it) }
        val addressing = (config.s3?.addressing ?: S3Addressing.AUTO).resolve(config.host)
        // 端口只在非默认端口时出现在 Host 头里 —— **Host 头必须与签名里的一致**
        // （SigV4 最常见的 `SignatureDoesNotMatch` 就是这里不一致）。
        val portPart = endpointPort()
        return if (addressing == S3Addressing.PATH) {
            val host = endpointHost() + portPart
            val path = "/${config.bucket}" + if (encodedKey.isEmpty()) "" else "/$encodedKey"
            host to path
        } else {
            val host = "${config.bucket}.${endpointHost()}$portPart"
            val path = if (encodedKey.isEmpty()) "/" else "/$encodedKey"
            host to path
        }
    }

    /**
     * 列出 Bucket（用户规格表：**「提供'列出 Bucket'按钮」**）。
     *
     * `GET /` 对 AWS 是"列出我有权限的 bucket"。对 MinIO / Ceph 同样有效
     * （它们的 S3 兼容层实现了 `ListBuckets`）。**path-style 与 virtual-hosted
     * 都发同一个请求** —— ListBuckets 永远是 endpoint 级（不带 bucket）。
     *
     * @return bucket 名列表；失败返回 [RemoteError]（调用方据此显示"列不出来，请手填"）。
     */
    suspend fun listBuckets(): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatchingRemote("列出 Bucket") {
            val spec = config.s3 ?: ProtocolSpec.S3()
            if (!spec.signature.supported) {
                throw RemoteError.Unsupported("Signature V2（本客户端只实现 SigV4）", RemoteProtocol.S3)
            }
            credentials = SecureCredentialStore.load(config.credentialRef) ?: RemoteCredentials()
            if (config.accessKey.isBlank() || credentials.secretKey.isBlank()) {
                throw RemoteError.Connect("列 Bucket 需要先填 Access Key 与 Secret Key")
            }
            // ListBuckets 不需要 bucket：临时把 bucket 置空来拼 URL。
            val portPart = endpointPort()
            val host = endpointHost() + portPart
            val urlString = "${config.scheme}://$host/"
            val response = signedRequest(
                method = "GET",
                urlString = urlString,
                host = host,
                urlPath = "/",
                key = "",
                query = "",
                body = null,
            )
            if (response.code !in HTTP_OK_RANGE) throw httpError(response.code, "")
            parseBucketList(response.body ?: throw RemoteError.Io("ListBuckets 返回空响应"))
        }
    }

    /** 解析 `ListAllMyBucketsResult`。 */
    private fun endpointHost() = config.host.ifBlank { "s3.${config.region}.amazonaws.com" }

    private fun endpointPort(): String {
        val default = if (config.scheme == "https") PortDefaults.HTTPS else PortDefaults.HTTP
        return if (config.effectivePort == default) "" else ":${config.effectivePort}"
    }

    private fun parseBucketList(xml: String): List<String> {
        return try {
            val nodes = s3Root(xml, "ListAllMyBucketsResult").getElementsByTagName("Bucket")
            buildList {
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i)
                    val children = node.childNodes
                    for (j in 0 until children.length) {
                        val child = children.item(j)
                        if (child.nodeName == "Name") {
                            child.textContent?.takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            PrivilegeLog.warn(TAG, "ListBuckets 响应解析失败", e)
            throw RemoteError.Io("S3 响应无法解析：${e.message ?: e::class.java.simpleName}")
        }
    }

    /** 只读模式检查（用户规格表公共字段：只读防误删）。 */
    private fun requireWritable() {
        if (!config.allowsWrites) {
            throw RemoteError.Denied("这条网络存储处于只读模式，写操作已被阻止")
        }
    }

    /** 解析 `ListBucketResult`。 */
    private fun parseListing(xml: String): Listing {
        return try {
            // DOM 在这里是合适的：单个 ListObjectsV2 响应最多 1000 条，
            // 不像 WebDAV 的 PROPFIND 那样可能有几 MB 的属性。
            val root = s3Root(xml, "ListBucketResult")
            val commonPrefixes = ArrayList<String>()
            val contents = ArrayList<S3Object>()
            val prefixes = root.getElementsByTagName("CommonPrefixes")
            for (i in 0 until prefixes.length) {
                val node = prefixes.item(i)
                val children = node.childNodes
                for (j in 0 until children.length) {
                    val child = children.item(j)
                    if (child.nodeName == "Prefix") {
                        commonPrefixes += child.textContent ?: ""
                    }
                }
            }
            val objects = root.getElementsByTagName("Contents")
            for (i in 0 until objects.length) {
                val node = objects.item(i)
                var key = ""
                var size = 0L
                var lastModified = 0L
                val children = node.childNodes
                for (j in 0 until children.length) {
                    val child = children.item(j)
                    when (child.nodeName) {
                        "Key" -> key = child.textContent ?: ""
                        "Size" -> size = child.textContent?.toLongOrNull() ?: 0L
                        "LastModified" -> lastModified = parseIso8601(child.textContent ?: "")
                    }
                }
                if (key.isNotEmpty()) contents += S3Object(key, size, lastModified)
            }
            val truncated = root.getElementsByTagName("IsTruncated").item(0)?.textContent?.trim() == "true"
            val token = root.getElementsByTagName("NextContinuationToken").item(0)?.textContent
            if (truncated && token.isNullOrEmpty()) throw RemoteError.Io("S3 目录未列完且缺少分页标记")
            Listing(commonPrefixes, contents, token.takeIf { truncated })
        } catch (e: Throwable) {
            PrivilegeLog.warn(TAG, "ListObjects 响应解析失败", e)
            throw RemoteError.Io("S3 响应无法解析：${e.message ?: e::class.java.simpleName}")
        }
    }

    private fun httpError(code: Int, key: String): RemoteError = when (code) {
        HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> RemoteError.Auth(
            "认证失败：Access Key / Secret Key 不正确，或该账户没有 Bucket 权限",
        )
        HTTP_NOT_FOUND -> RemoteError.NotFound(key.ifEmpty { config.bucket })
        HTTP_BAD_REQUEST -> RemoteError.Io("请求被拒绝（Bucket 或 Region 可能不正确）")
        else -> RemoteError.Io("S3 返回 HTTP $code（${key.ifEmpty { config.bucket }}）")
    }

    private fun requireConnected() {
        if (!connected) throw RemoteError.Connect("尚未连接服务器")
    }

    private companion object {
        const val PART_SIZE = 8L * 1024 * 1024
        const val TAG = "RemoteS3"

        /** 单次 ListObjectsV2 的条数上限（S3 的硬上限就是 1000）。 */
        const val MAX_KEYS = 1000

        /** `CopyObject` 单次的大小上限（5GB）——超过必须 `UploadPartCopy` 分片拷贝。 */
        const val SINGLE_COPY_LIMIT_BYTES: Long = 5L * 1024 * 1024 * 1024

        const val HTTP_OK = 200
        const val HTTP_NOT_FOUND = 404
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_BAD_REQUEST = 400

        val HTTP_OK_RANGE = 200..299

        /** 空 body 的 SHA256（SigV4 里是常量）。 */
        const val EMPTY_SHA256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        const val STREAM_READ_TIMEOUT_FACTOR = 8

        fun readAll(stream: InputStream): String {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) return out.toString("UTF-8")
                if (count == 0 || out.size() + count > 16 * 1024 * 1024) throw RemoteError.Io("S3 响应过大或不完整")
                out.write(buffer, 0, count)
            }
        }
    }
}

internal fun s3ListQuery(prefix: String, delimiter: String?, limit: Int, token: String?): String = buildList {
    if (token != null) add("continuation-token=${percentEncode(token)}")
    if (delimiter != null) add("delimiter=${percentEncode(delimiter)}")
    add("list-type=2")
    add("max-keys=$limit")
    add("prefix=${percentEncode(prefix)}")
}.joinToString("&")

internal fun s3Root(xml: String, expected: String): org.w3c.dom.Element {
    if (xml.isBlank() || "<!DOCTYPE" in xml) throw RemoteError.Io("S3 响应格式错误")
    val reader = DocumentBuilderFactory.newInstance().newDocumentBuilder()
    reader.setEntityResolver { _, _ -> throw org.xml.sax.SAXException("不支持的 XML 引用") }
    val root = reader.parse(org.xml.sax.InputSource(xml.reader())).documentElement
    if (root.nodeName != expected) throw RemoteError.Io("S3 未确认操作成功")
    return root
}

/**
 * AWS Signature V4 的**纯函数**实现（不依赖 Android，可被 JVM 单测完整覆盖）。
 *
 * 抽成 object 而不是塞进 [S3RemoteClient] 的私有方法，是为了让
 * `S3SignerTest` 能用 **AWS 官方文档给出的测试向量**逐字节验证 ——
 * 签名算错的表现是 `SignatureDoesNotMatch`，而 AWS 从不告诉你差在哪一位。
 *
 * 规范：<https://docs.aws.amazon.com/IAM/latest/UserGuide/create-signed-request.html>
 */
internal object S3Signer {

    /** `yyyyMMdd'T'HHmmss'Z'`（UTC）。 */
    fun formatAmzDate(epochMillis: Long): String {
        val format = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(java.util.Date(epochMillis))
    }

    /** `yyyyMMdd`（UTC），用于 credential scope。 */
    fun formatDateStamp(epochMillis: Long): String {
        val format = SimpleDateFormat("yyyyMMdd", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(java.util.Date(epochMillis))
    }

    /**
     * 规范化 query：按 key 的字典序排序，key 与 value 都做 SigV4 的百分号编码。
     *
     * SigV4 的编码规则与 `URLEncoder` **不同**：空格要编成 `%20`（不是 `+`），
     * `~` 不编码，`*` 要编码成 `%2A`。因此这里自己实现，不用 `URLEncoder`。
     */
    fun canonicalizeQuery(query: String): String {
        if (query.isEmpty()) return ""
        return query.split('&')
            .filter { it.isNotEmpty() }
            .map { pair ->
                val key = pair.substringBefore('=')
                val value = pair.substringAfter('=', "")
                percentEncode(key) to percentEncode(value)
            }
            .sortedBy { it.first }
            .joinToString("&") { "${it.first}=${it.second}" }
    }

    /** 派生签名密钥：`HMAC(HMAC(HMAC(HMAC("AWS4"+secret, date), region), service), "aws4_request")`。 */
    fun deriveSigningKey(
        secretKey: String,
        dateStamp: String,
        region: String,
        service: String,
    ): ByteArray {
        val kDate = hmacSha256(("AWS4$secretKey").toByteArray(StandardCharsets.UTF_8), dateStamp.toByteArray(StandardCharsets.UTF_8))
        val kRegion = hmacSha256(kDate, region.toByteArray(StandardCharsets.UTF_8))
        val kService = hmacSha256(kRegion, service.toByteArray(StandardCharsets.UTF_8))
        return hmacSha256(kService, "aws4_request".toByteArray(StandardCharsets.UTF_8))
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hmacSha256Hex(key: ByteArray, data: ByteArray): String = hex(hmacSha256(key, data))

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256")
        return hex(digest.digest(data))
    }

    fun hex(bytes: ByteArray): String {
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            if (value < 0x10) builder.append('0')
            builder.append(Integer.toHexString(value))
        }
        return builder.toString()
    }
}

/**
 * SigV4 的百分号编码。
 *
 * 规则（AWS 规范）：只保留 `A-Z a-z 0-9 - _ . ~`，其余全部 `%XX`（大写十六进制）。
 * **空格编成 `%20`**（不是 `+`），`/` 也编成 `%2F`（路径分段时由调用方按段处理）。
 */
internal fun percentEncode(value: String): String {
    val builder = StringBuilder(value.length * 3)
    for (byte in value.toByteArray(StandardCharsets.UTF_8)) {
        val char = byte.toInt() and 0xFF
        val unreserved = char in 0x41..0x5A || // A-Z
            char in 0x61..0x7A || // a-z
            char in 0x30..0x39 || // 0-9
            char == 0x2D || char == 0x5F || char == 0x2E || char == 0x7E // - _ . ~
        if (unreserved) {
            builder.append(char.toChar())
        } else {
            builder.append('%')
            builder.append(HEX_UPPER[char shr 4])
            builder.append(HEX_UPPER[char and 0x0F])
        }
    }
    return builder.toString()
}

private val HEX_UPPER = "0123456789ABCDEF".toCharArray()

/**
 * 解析 S3 的 `LastModified`（ISO 8601：`2024-01-15T08:30:00.000Z`）。
 *
 * 用 `SimpleDateFormat` 是因为 minSdk 24 上没有 `java.time` 的完整实现
 * （`DateTimeFormatter` 要 API 26）。解析失败返回 `0`。
 */
internal fun parseIso8601(value: String): Long {
    if (value.isBlank()) return 0L
    val patterns = arrayOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
    )
    for (pattern in patterns) {
        try {
            val format = SimpleDateFormat(pattern, Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.parse(value)?.time ?: continue
        } catch (_: Throwable) {
            // 换下一种格式。
        }
    }
    return 0L
}
