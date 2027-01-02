package com.cufiles.data.remote

import java.io.IOException
import java.io.InputStream
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject

internal class OneDriveClient(
    override val config: RemoteConfig,
    private val http: OkHttpClient = driveHttp,
    private val refresh: () -> String = { OneDriveLogin.refresh(config, http) },
) : RemoteClient {
    private val drive = (OneDriveLogin.GRAPH + "/drives").toHttpUrl().newBuilder()
        .addPathSegment((config.spec as ProtocolSpec.OneDrive).driveId).build().toString()
    @Volatile private var active: Call? = null
    @Volatile private var access = ""
    override fun isAlive() = access.isNotBlank()
    override fun abandonOperation() { active?.cancel() }
    override fun close() { abandonOperation(); access = "" }

    private suspend fun <T> operation(write: Boolean = false, block: suspend () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            if (write && !config.allowsWrites) throw RemoteError.Denied("网盘处于只读模式")
            Result.success(block())
        } catch (e: CancellationException) { throw e }
        catch (e: RemoteError) { Result.failure(e) }
        catch (_: Exception) { Result.failure(RemoteError.Io("OneDrive 连接中断或响应异常，请重试")) }
    }

    private fun item(path: String, action: String = ""): String {
        if (path == "/") return "$drive/root$action"
        val url = "$drive/root:".toHttpUrl().newBuilder()
        for (part in path.trim('/').split('/')) {
            if (part.isBlank() || part == "." || part == "..") throw RemoteError.Denied("无效的网盘路径")
            url.addPathSegment(part)
        }
        return url.build().toString() + if (action.isEmpty()) "" else ":$action"
    }

    private fun execute(request: Request, graph: Boolean = true): Response {
        val url = request.url
        if (!url.isHttps || (graph && (url.host != "graph.microsoft.com" || url.port != 443))) {
            throw RemoteError.Denied("OneDrive 返回无效地址")
        }
        for (attempt in 0..1) {
            val signed = if (graph) request.newBuilder().header("Authorization", "Bearer $access").build() else request
            val call = http.newCall(signed)
            active = call
            val response = call.execute()
            if (graph && response.code == 401 && attempt == 0) {
                response.close()
                access = refresh()
                continue
            }
            if (response.isSuccessful || request.method == "GET" && response.isRedirect) return response
            response.close()
            throw driveError(response.code, url.encodedPath)
        }
        throw RemoteError.Auth("请重新登录 OneDrive")
    }

    private fun json(url: String, method: String = "GET", body: JSONObject? = null): JSONObject {
        val payload = body?.toString()?.toRequestBody("application/json".toMediaType())
        return execute(Request.Builder().url(url).method(method, payload).build()).use {
            if (!it.isSuccessful) throw driveError(it.code, "网盘")
            JSONObject(it.body!!.string())
        }
    }

    private fun entry(data: JSONObject, path: String) = RemoteEntry(
        name = data.getString("name"), path = path, isDirectory = data.has("folder") || data.has("package"),
        size = data.optLong("size", -1), writable = config.allowsWrites,
        lastModified = runCatching { Instant.parse(data.getString("lastModifiedDateTime")).toEpochMilli() }.getOrDefault(0),
    )

    override suspend fun connect() = operation {
        access = refresh()
        json("$drive/root?\$select=id").getString("id")
        "/"
    }

    override suspend fun list(path: String) = operation {
        val result = mutableListOf<RemoteEntry>()
        val seen = mutableSetOf<String>()
        var next = item(path, "/children") + "?\$select=id,name,size,folder,package,lastModifiedDateTime"
        while (next.isNotBlank()) {
            currentCoroutineContext().ensureActive()
            if (!seen.add(next)) throw RemoteError.Io("网盘返回重复分页地址")
            val page = json(next)
            val items = page.getJSONArray("value")
            for (i in 0 until items.length()) {
                val data = items.getJSONObject(i)
                result.add(entry(data, RemoteConfig.joinRemote(path, data.getString("name"))))
            }
            next = page.optString("@odata.nextLink", "")
        }
        result.toList()
    }

    override suspend fun stat(path: String) = operation { entry(json(item(path)), path) }

    private fun parent(path: String) = RemoteConfig.parentOfRemote(path) ?: throw RemoteError.Denied("不能修改网盘根目录")
    private fun newItem(path: String) = JSONObject().put("name", RemoteConfig.nameOfRemote(path))
        .put("@microsoft.graph.conflictBehavior", "fail")

    override suspend fun createDirectory(path: String) = operation(true) {
        entry(json(item(parent(path), "/children"), "POST", newItem(path).put("folder", JSONObject())), path)
    }

    override suspend fun createFile(path: String) = operation(true) {
        writeFile(path, 0, ByteArray(0).inputStream()).getOrThrow()
        stat(path).getOrThrow()
    }

    override suspend fun delete(path: String) = operation(true) {
        parent(path)
        execute(Request.Builder().url(item(path)).method("DELETE", null).build()).close()
    }

    override suspend fun rename(from: String, to: String) = operation(true) {
        val change = JSONObject().put("name", RemoteConfig.nameOfRemote(to))
        if (parent(from) != parent(to)) {
            val id = json(item(parent(to)) + "?\$select=id").getString("id")
            change.put("parentReference", JSONObject().put("id", id))
        }
        json(item(from), "PATCH", change)
        Unit
    }

    override suspend fun openRead(path: String): Result<InputStream> = operation {
        var response = execute(Request.Builder().url(item(path, "/content")).build())
        // Graph's download link is preauthenticated. Never forward the Graph token to the CDN.
        repeat(5) {
            if (!response.isRedirect) return@operation response.body!!.byteStream()
            val link = response.use { it.header("Location") } ?: throw IOException()
            response = execute(Request.Builder().url(link).build(), graph = false)
        }
        response.close()
        throw IOException()
    }

    override suspend fun writeFile(path: String, size: Long, body: InputStream) = operation(true) {
        parent(path)
        when {
            size < 0 -> throw RemoteError.Io("无法获取上传文件的大小")
            size == 0L -> {
                val url = item(path, "/content") + "?@microsoft.graph.conflictBehavior=fail"
                execute(Request.Builder().url(url).header("If-None-Match", "*").put(ByteArray(0).toRequestBody()).build()).close()
            }
            else -> upload(path, size, body)
        }
    }

    private suspend fun upload(path: String, size: Long, input: InputStream) {
        val session = json(item(path, "/createUploadSession"), "POST", JSONObject().put("item", newItem(path)))
        val link = session.getString("uploadUrl")
        val buffer = ByteArray(minOf(10 * 320 * 1024L, size).toInt())
        var start = 0L
        try {
            while (start < size) {
                currentCoroutineContext().ensureActive()
                val length = minOf(size - start, buffer.size.toLong()).toInt()
                var offset = 0
                while (offset < length) {
                    val read = input.read(buffer, offset, length - offset)
                    if (read <= 0) throw RemoteError.Io("上传时源文件长度发生变化")
                    offset += read
                }
                val end = start + length
                val request = Request.Builder().url(link).header("Content-Range", "bytes $start-${end - 1}/$size")
                    .put(buffer.toRequestBody(null, 0, length)).build()
                execute(request, graph = false).use {
                    if (end == size) {
                        if (it.code !in 200..201 || JSONObject(it.body!!.string()).getLong("size") != size) throw IOException()
                    } else if (it.code != 202) throw IOException()
                }
                start = end
            }
        } finally {
            if (start < size) runCatching { execute(Request.Builder().url(link).delete().build(), graph = false).close() }
        }
    }
}
