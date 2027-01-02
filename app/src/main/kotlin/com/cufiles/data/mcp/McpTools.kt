package com.cufiles.data.mcp

import android.content.Context
import com.cufiles.data.AppInfo
import com.cufiles.data.AppSettings
import com.cufiles.data.BuildOrigin
import com.cufiles.data.LanguageMode
import com.cufiles.data.ThemeMode
import com.cufiles.ui.settings.licenseGroups
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal class McpTools(
    private val context: Context,
    private val files: McpFiles, private val media: McpMedia,
) {
    private val operation = Mutex()

    /** Serialize an entire request, including every step of a script, so relative paths stay coherent. */
    suspend fun respond(body: String, peer: String): String? {
        val config = McpPreferences.config.value
        val protocol = McpProtocol(config, AppInfo.versionName(context).orEmpty()) { tool, args ->
            McpServer.toolActivity(tool.title, null)
            var success = false
            try { execute(config, peer, tool, args).also { success = true } }
            finally { McpServer.toolActivity(tool.title, success) }
        }
        if (operation.tryLock()) return try { protocol.respond(body) } finally { operation.unlock() }
        val pending = runCatching { parseJson(body) as JSONObject }.getOrNull()
        if (pending?.opt("method") != "tools/call" || !pending.has("id")) return protocol.respond(body)
        return json("jsonrpc" to "2.0", "id" to pending.opt("id"),
            "error" to json("code" to -32001, "message" to "已有操作正在执行或等待用户确认，请稍后再试")).toString()
    }

    private suspend fun execute(config: McpConfig, peer: String, tool: McpTool, args: JSONObject): JSONObject {
        check(config == McpPreferences.config.value) { "工具权限已更改，请重新请求" }
        tool.validate(args)
        require(tool.name !in config.disabled) { "工具已禁用" }
        val base = McpDirectory.current(files)
        val name = tool.name
        val action = args.optString("action")
        if (name == "ffmpeg") {
            require(action != "play" || config.audio) { "未允许 FFmpeg 播放音频" }
            require((action == "stop") == !args.has("path")) { "请检查音频文件路径" }
            require((action in setOf("wav", "remux", "extract_audio", "mute_video")) == args.has("destination")) { "导出文件需要指定目标路径" }
            require(action == "wav" || (!args.has("startMs") && !args.has("durationMs"))) { "仅 WAV 支持时间范围" }
        }
        val target = when (name) {
            "list_files", "list_folders", "enter_directory" -> files.folder(base, args.optString("path", "."))
            else -> if (args.has("path")) files.source(base, args.getString("path")) else null
        }
        val output = when {
            args.has("destination") -> files.destination(base, args.getString("destination"), requireNotNull(target))
            name == "rename_file" || name == "rename_folder" -> {
                val source = requireNotNull(target)
                require(source.isDirectory == (name == "rename_folder")) { "文件和文件夹类型不匹配" }
                val newName = args.getString("name")
                require('/' !in newName && '\\' !in newName && newName != "." && newName != "..") { "名称不能包含路径" }
                files.destination(source.parentFile!!, newName, source)
            }
            else -> null
        }
        val deletion = if (name == "delete") files.removal(requireNotNull(target), args.optBoolean("recursive")) else null
        val relocation = if (name in setOf("move", "rename_file", "rename_folder")) files.protectedPath(requireNotNull(target)) else null
        val copy = name == "copy" && files.ordinaryCopy(requireNotNull(target), requireNotNull(output))
        val safe = McpProtection.safeOperation(name, action, args.length() > 0, copy)
        val ask = config.needsConsent(name, safe, deletion?.protected == true || relocation != null)
        if (ask) {
            val detail = buildString {
                append("来源 $peer\n")
                if (target != null) append("路径 ${target.path}\n")
                if (output != null) append("目标 ${output.path}\n")
                if (deletion != null) append(deletion.details).append('\n')
                if (relocation != null) append("受保护目录 $relocation\n")
                if (name == "current_directory") append("当前目录 ${base.path}\n")
                for (key in args.keys()) if (key !in setOf("path", "destination", "name", "recursive")) append("$key = ${args.get(key)}\n")
                append("本次有效 · ${config.timeout} 秒内确认")
            }
            McpApproval.ask(context, "MCP · ${tool.title}", detail, deletion != null, config.timeout)
        }
        currentCoroutineContext().ensureActive()
        check(config == McpPreferences.config.value) { "工具权限已更改，请重新请求" }
        if (target != null) files.resolve(base, target.path)
        if (output != null) files.destination(base, output.path, requireNotNull(target))
        return when (name) {
            "current_directory" -> json("path" to base.path, "root" to files.root.path)
            "enter_directory" -> {
                val folder = files.folder(base, target!!.path)
                McpDirectory.enter(folder)
                json("path" to folder.path)
            }
            "list_files", "list_folders" -> list(requireNotNull(target), name == "list_folders", args)
            "open_source" -> {
                val origin = BuildOrigin.current
                val licenses = licenseGroups.values.flatten().map { json("name" to it.name, "license" to it.license) }
                json("name" to "CUFiles", "version" to AppInfo.versionName(context), "repository" to origin.repositoryUrl,
                    "commit" to origin.commitUrl, "license" to "AGPL-3.0", "licenseUrl" to "${origin.repositoryUrl}/blob/main/LICENSE",
                    "licenses" to JSONArray(licenses))
            }
            "app_settings" -> settings(args)
            "apk_info", "image_info", "video_info", "audio_info" -> {
                val file = requireNotNull(target)
                require(file.isFile) { "请指定文件" }
                when (name) {
                    "apk_info" -> media.apk(file)
                    "audio_info" -> media.audio(file)
                    else -> media.inspect(file, name == "video_info")
                }
            }
            "ffmpeg" -> when (action) {
                "stop" -> { withContext(Dispatchers.Main.immediate) { media.stop() }; json("playing" to false) }
                "play" -> media.play(requireNotNull(target))
                "probe" -> media.audio(requireNotNull(target))
                "remux", "extract_audio", "mute_video" -> {
                    val dest = requireNotNull(output)
                    files.publish(dest, false) { media.remux(requireNotNull(target), it, dest.extension, action) }
                    McpDirectory.refresh()
                    json("path" to dest.path, "bytes" to dest.length(), "action" to action)
                }
                else -> {
                    val dest = requireNotNull(output)
                    require(dest.extension.equals("wav", true)) { "输出需要 .wav 扩展名" }
                    var millis = 0L
                    files.publish(dest, false) {
                        millis = media.wav(requireNotNull(target), it, args.optInt("startMs"),
                            if (args.has("durationMs")) args.getInt("durationMs") else null)
                    }
                    McpDirectory.refresh()
                    json("path" to dest.path, "bytes" to dest.length(), "durationMs" to millis, "sampleRate" to 48000)
                }
            }
            else -> {
                val source = requireNotNull(target)
                try {
                    when (name) {
                        "copy" -> {
                            if (!ask && copy) check(files.ordinaryCopy(source, output)) { "复制目标已变化，请重新请求" }
                            files.copy(source, output!!)
                        }
                        "move", "rename_file", "rename_folder" -> files.move(source, output!!)
                        "compress" -> files.compress(source, output!!)
                        "extract" -> files.extract(source, output!!)
                        "delete" -> files.remove(requireNotNull(deletion))
                        else -> error("工具不存在")
                    }
                    if (!base.exists()) McpDirectory.enter(files.root)
                    json("path" to (output ?: source).path, "operation" to name, "completed" to true)
                } finally { McpDirectory.refresh() }
            }
        }
    }

    private fun list(folder: File, onlyFolders: Boolean, args: JSONObject): JSONObject {
        val offset = args.optInt("offset", 0)
        val limit = args.optInt("limit", 200)
        require(offset >= 0 && limit in 1..500) { "offset 必须非负，limit 为 1 至 500" }
        val all = files.children(folder).filter { it.canonicalFile == it && (it.isDirectory || (!onlyFolders && it.isFile)) }
        val page = all.drop(offset).take(limit)
        val items = page.map { json("name" to it.name, "path" to it.path, "directory" to it.isDirectory,
            "hidden" to it.isHidden, "size" to it.length(), "modifiedMs" to it.lastModified()) }
        return json("path" to folder.path, "items" to JSONArray(items), "total" to all.size,
            "nextOffset" to (offset + page.size).takeIf { it < all.size })
    }

    private suspend fun settings(args: JSONObject) = withContext(Dispatchers.Main.immediate) {
        // Explicit public appearance settings only. Never expose arbitrary preference names or permission controls.
        if (args.has("fileNameMaxLines")) {
            val lines = args.getInt("fileNameMaxLines")
            require(lines in AppSettings.MIN_FILE_NAME_MAX_LINES..AppSettings.MAX_FILE_NAME_MAX_LINES) { "文件名行数范围为 1 至 5" }
            AppSettings.setFileNameMaxLines(lines)
        }
        if (args.has("theme")) AppSettings.setThemeMode(ThemeMode.fromKey(args.getString("theme")))
        if (args.has("language")) AppSettings.setLanguageMode(LanguageMode.fromKey(args.getString("language")))
        if (args.has("lightRendering")) AppSettings.updateLightRendering(args.getBoolean("lightRendering"))
        json("theme" to AppSettings.themeMode.first().key, "language" to AppSettings.languageMode.first().key,
            "lightRendering" to AppSettings.lightRendering, "fileNameMaxLines" to AppSettings.fileNameMaxLines.first())
    }
}
