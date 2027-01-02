package com.cufiles.data.mcp

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal fun json(vararg pairs: Pair<String, Any?>) = JSONObject().apply {
    for ((key, value) in pairs) put(key, value ?: JSONObject.NULL)
}

/** Android's JSONObject(String) also accepts JavaScript comments and duplicate keys. Reject both on the wire. */
internal fun parseJson(text: String): Any = JsonReader(StringReader(text)).use { reader ->
    fun read(depth: Int): Any {
        require(depth <= 24)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    require(!has(key))
                    put(key, read(depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray()
                while (reader.hasNext()) put(read(depth + 1))
                reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble().also { n -> require(n.isFinite()) } }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("JSON 无效")
        }
    }
    read(0).also { require(reader.peek() == JsonToken.END_DOCUMENT) }
}

internal data class Arg(val type: String = "string", val note: String, val required: Boolean = true, val choices: List<String>? = null) {
    fun schema() = json("type" to type, "description" to note).apply { choices?.let { put("enum", JSONArray(it)) } }
}

internal data class McpTool(val name: String, val title: String, val note: String, val readOnly: Boolean, val args: Map<String, Arg>) {
    fun schema(): JSONObject {
        val props = JSONObject()
        args.forEach { (key, arg) -> props.put(key, arg.schema()) }
        return json("name" to name, "title" to title, "description" to "$title。$note",
            "inputSchema" to json("type" to "object", "properties" to props,
                "required" to JSONArray(args.filterValues { it.required }.keys), "additionalProperties" to false),
            "annotations" to json("readOnlyHint" to readOnly, "destructiveHint" to (name == "delete" || name == "run_code" || name == "call_tool"),
                "openWorldHint" to false))
    }

    fun validate(input: JSONObject) {
        require(input.keys().asSequence().all { it in args }) { "包含未声明的参数，请查看 $name 的输入格式" }
        for ((key, arg) in args) {
            if (!input.has(key) && !arg.required) continue
            val value = input.opt(key)
            require(when (arg.type) {
                "integer" -> value is Number && value.toDouble() == value.toInt().toDouble()
                "boolean" -> value is Boolean
                "object" -> value is JSONObject
                else -> value is String && value.isNotBlank() && value.length <= (if (key == "code") 16384 else 2048) &&
                    (arg.choices == null || value in arg.choices)
            }) { "参数 $key 缺失、类型或取值无效" }
        }
    }
}

internal object McpCatalog {
    private val path = "path" to Arg(note = "根目录内的绝对路径或相对于当前目录的路径")
    private val destination = "destination" to Arg(note = "新目标的完整路径，必须包含名称，禁止覆盖")
    private val newName = "name" to Arg(note = "新名称，不含路径分隔符")
    private val offset = "offset" to Arg("integer", "起始位置，默认 0", false)
    private val limit = "limit" to Arg("integer", "每页项目数，默认 200，最多 500", false)
    private val directory = "path" to path.second.copy(required = false)
    private fun tool(name: String, title: String, note: String, readOnly: Boolean, vararg args: Pair<String, Arg>) =
        McpTool(name, title, note, readOnly, mapOf(*args))

    val tools = listOf(
        tool("current_directory", "查看当前目录", "查看活动栏路径和允许访问的根目录", true),
        tool("list_folders", "列出文件夹", "列出当前或指定目录的子文件夹，包括隐藏文件夹", true, directory, offset, limit),
        tool("enter_directory", "进入目录", "切换 CUFiles 当前活动栏的目录", false, path),
        tool("list_files", "列出全部文件", "列出当前或指定目录的所有项目，包括隐藏文件，按 nextOffset 翻页", true, directory, offset, limit),
        tool("move", "移动", "移动文件或文件夹", false, path, destination),
        tool("copy", "复制", "复制文件或完整目录树", false, path, destination),
        tool("rename_file", "重命名文件", "在原目录更改文件名", false, path, newName),
        tool("rename_folder", "重命名文件夹", "在原目录更改文件夹名称", false, path, newName),
        tool("extract", "解压", "解压归档到新文件夹，最多 4 GiB、50000 个条目", false, path, destination),
        tool("compress", "压缩", "按目标后缀创建 ZIP、7Z、TAR 等归档，保留原文件", false, path, destination),
        tool("delete", "删除", "永久删除。涉及系统或品牌保护目录、超过 2 层或 32 个子项时必须取得本次授权", false, path,
            "recursive" to Arg("boolean", "删除非空目录必须明确传 true", false)),
        tool("apk_info", "APK 信息", "解析 APK 或拆分安装包的清单、版本、权限、架构和签名", true, path),
        tool("image_info", "图片信息", "读取尺寸、格式、色彩和可用的 EXIF 信息", true, path),
        tool("video_info", "视频信息", "读取时长、画幅、轨道和编码信息", true, path),
        tool("audio_info", "音频信息", "读取音频标签、时长、采样率和音质", true, path),
        tool("ffmpeg", "FFmpeg", "探测音轨，解码或截取 WAV，无损转封装音视频、提取音轨、移除音轨，播放或停止音频。输出须指定新文件路径", false,
            "action" to Arg(note = "操作", choices = listOf("probe", "wav", "remux", "extract_audio", "mute_video", "play", "stop")), directory,
            "destination" to destination.second.copy(required = false),
            "startMs" to Arg("integer", "截取起点，毫秒", false), "durationMs" to Arg("integer", "截取长度，毫秒", false)),
        tool("app_settings", "更改应用设置", "可读取和修改主题、语言、轻量渲染和文件名行数，不能修改 MCP", false,
            "theme" to Arg(note = "主题", required = false, choices = listOf("system", "light", "dark")),
            "language" to Arg(note = "语言", required = false, choices = listOf("system", "zh_cn")),
            "lightRendering" to Arg("boolean", "轻量渲染", false), "fileNameMaxLines" to Arg("integer", "文件名最大行数，1 至 5", false)),
        tool("open_source", "查看开源信息", "查看应用版本、源码仓库、提交和第三方许可证", true),
    )
    val search = tool("search_tools", "查找工具", "按中文或英文关键词返回工具定义。留空列出所有可用工具", true,
        "query" to Arg(note = "关键词", required = false))
    val call = tool("call_tool", "调用工具", "使用 search_tools 返回的名称和参数执行工具", false,
        "name" to Arg(note = "工具名称"), "arguments" to Arg("object", "工具参数", false))
    val code = tool("run_code", "代码模式", "顺序调用至多 16 条工具指令。示例 let a = current_directory({}); list_files({\"path\":\"\$a.path\"}); " +
        "参数是 JSON，支持变量字段和数组下标。逐条检查权限，失败即停，不执行系统命令", false,
        "code" to Arg(note = "工具调用脚本"))

    fun available(config: McpConfig) = tools.filterNot { it.name in config.disabled }
    fun advertised(config: McpConfig) = (if (config.onDemand) listOf(search, call) else available(config)) +
        if (config.codeMode) listOf(code) else emptyList()
}

/** A small capability-limited language. Parse the whole script before the first side effect. */
internal object ToolScript {
    private val invocation = Regex("""(?:let\s+([A-Za-z_]\w*)\s*=\s*)?([a-z_]+)\s*\((.*)\)""", RegexOption.DOT_MATCHES_ALL)
    private val reference = Regex("""\$[A-Za-z_]\w*(?:\.\w+)*""")

    private fun statements(code: String): List<String> {
        var quoted = false
        var escaped = false
        var start = 0
        val result = mutableListOf<String>()
        for ((i, c) in (code + ";").withIndex()) {
            if (escaped) { escaped = false; continue }
            if (quoted && c == '\\') escaped = true
            if (c == '"') quoted = !quoted
            if (!quoted && c == ';') {
                code.substring(start, i).trim().takeIf(String::isNotBlank)?.let { result += it }
                start = i + 1
            }
        }
        require(!quoted && result.size in 1..16) { "请提供 1 至 16 条用分号分隔的工具调用" }
        return result
    }

    suspend fun run(code: String, available: List<McpTool>, invoke: suspend (McpTool, JSONObject) -> JSONObject): JSONObject {
        val calls = statements(code).map { line ->
            val parts = invocation.matchEntire(line)?.groupValues ?: error("代码格式应为 tool_name({...})")
            val tool = available.firstOrNull { it.name == parts[2] } ?: error("工具不存在或已禁用")
            val args = parseJson(parts[3].ifBlank { "{}" }) as? JSONObject ?: error("需要 JSON 对象参数")
            Triple(parts[1], tool, args)
        }
        val bindings = mutableMapOf<String, JSONObject>()
        val results = JSONArray()
        var outputSize = 0
        for ((index, call) in calls.withIndex()) {
            val (key, tool, args) = call
            try {
                for (name in args.keys().asSequence().toList()) {
                    val ref = args.get(name) as? String ?: continue
                    if (!reference.matches(ref)) continue
                    val fields = ref.drop(1).split('.')
                    var value: Any = bindings[fields.first()] ?: error("未定义的变量")
                    for (field in fields.drop(1)) value = when (value) {
                        is JSONObject -> value.get(field)
                        is JSONArray -> value.get(field.toInt())
                        else -> error("没有该字段")
                    }
                    args.put(name, value)
                }
                val result = invoke(tool, args)
                outputSize += result.toString().length
                check(outputSize <= 2_000_000) { "脚本结果过大，请缩小分页数量" }
                results.put(result)
                if (key.isNotEmpty()) bindings[key] = result
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { error("第 ${index + 1} 步 ${tool.name} 失败，前 $index 步已执行。${e.message}") }
        }
        return json("results" to results)
    }
}

internal class McpProtocol(private val config: McpConfig, private val version: String,
                          private val invoke: suspend (McpTool, JSONObject) -> JSONObject) {
    private val available = McpCatalog.available(config)
    private val advertised = McpCatalog.advertised(config)

    private suspend fun call(params: JSONObject): JSONObject {
        val name = params.opt("name")
        val tool = advertised.firstOrNull { it.name == name } ?: error("工具不存在、未加载或已禁用")
        val args = if (params.has("arguments")) params.getJSONObject("arguments") else JSONObject()
        tool.validate(args)
        return when (tool) {
            McpCatalog.search -> {
                val query = args.optString("query").trim()
                json("tools" to JSONArray(available.filter { "${it.name} ${it.title} ${it.note}".contains(query, true) }.map { it.schema() }))
            }
            McpCatalog.call -> {
                val selected = available.firstOrNull { it.name == args.getString("name") } ?: error("工具不存在或已禁用")
                invoke(selected, args.optJSONObject("arguments") ?: JSONObject())
            }
            McpCatalog.code -> ToolScript.run(args.getString("code"), available, invoke)
            else -> invoke(tool, args)
        }
    }

    suspend fun respond(text: String): String? {
        fun fail(code: Int, message: String, id: Any? = null) = json("jsonrpc" to "2.0", "id" to id,
            "error" to json("code" to code, "message" to message)).toString()
        val request = try { parseJson(text) as? JSONObject } catch (_: Exception) { return fail(-32700, "Parse error") }
        if (request == null || request.opt("jsonrpc") != "2.0" || request.opt("method") !is String) return fail(-32600, "Invalid Request")
        if (!request.has("id")) return null // Notifications must never invoke a tool.
        val id = request.get("id")
        if (id !is Number && id !is String) return fail(-32600, "Invalid request id")
        val params = if (request.has("params")) request.optJSONObject("params") ?: return fail(-32602, "Invalid params", id) else JSONObject()
        val result = when (request.getString("method")) {
            "initialize" -> json("protocolVersion" to (params.optString("protocolVersion").takeIf { it in versions } ?: versions.first()),
                "capabilities" to json("tools" to json("listChanged" to false)), "serverInfo" to json("name" to "CUFiles", "version" to version),
                "instructions" to "路径相对于 CUFiles 活动栏，范围为 ${config.root}。写入不覆盖现有文件。授权超时或拒绝后请勿自行重试。")
            "ping" -> JSONObject()
            "tools/list" -> json("tools" to JSONArray(advertised.map { it.schema() }))
            "tools/call" -> try {
                val data = call(params)
                json("content" to JSONArray().put(json("type" to "text", "text" to data.toString())),
                    "structuredContent" to data, "isError" to false)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                json("content" to JSONArray().put(json("type" to "text", "text" to (e.message ?: "操作失败").take(4096))), "isError" to true)
            }
            else -> return fail(-32601, "Method not found", id)
        }
        return json("jsonrpc" to "2.0", "id" to id, "result" to result).toString()
    }

    companion object { val versions = listOf("2025-11-25", "2025-06-18", "2025-03-26", "2024-11-05") }
}
