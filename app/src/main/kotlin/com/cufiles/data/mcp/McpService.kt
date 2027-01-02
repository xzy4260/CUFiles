package com.cufiles.data.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import com.cufiles.MainActivity
import com.cufiles.R
import com.cufiles.data.ftp.LocalFtp
import java.io.File
import java.io.IOException
import java.net.BindException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class McpEvent(val number: Int, val tool: String, val time: Long, val success: Boolean? = null)

internal data class McpStatus(val running: Boolean = false, val busy: Boolean = false, val error: String? = null,
                             val requests: Int = 0, val endpoint: String? = null, val startedAt: Long = 0,
                             val calls: Int = 0, val recent: List<McpEvent> = emptyList())

internal object McpServer {
    internal val current = MutableStateFlow(McpStatus())
    val status = current.asStateFlow()

    // Only the tool name and outcome are visible for the current run, never paths, arguments or tokens.
    fun toolActivity(tool: String, success: Boolean?) {
        current.update { status ->
            if (!status.running) status
            else if (success == null) {
                val event = McpEvent(status.calls + 1, tool, System.currentTimeMillis())
                status.copy(calls = event.number, recent = listOf(event) + status.recent.take(2))
            } else status.copy(recent = status.recent.map { if (it.success == null) it.copy(success = success) else it })
        }
    }

    fun start(context: Context) {
        if (current.value.running || current.value.busy) return
        current.value = McpStatus(busy = true)
        try {
            val intent = Intent(context, McpService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        } catch (_: Exception) { current.value = McpStatus(error = "启动失败，请允许后台运行后重试") }
    }

    fun stop(context: Context) {
        if (!context.stopService(Intent(context, McpService::class.java))) current.value = McpStatus()
    }
}

class McpService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clients = java.util.Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val media by lazy { McpMedia(applicationContext, scope) }
    private val server = ServerSocket()
    private var started = false
    private var failure: String? = null
    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    private fun notice(text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "MCP 服务", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else Notification.Builder(this)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val stop = Intent(this, McpService::class.java).setAction(STOP)
        return builder.setSmallIcon(R.drawable.ic_file_operation).setContentTitle("CUFiles · MCP")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, ID, open, flags))
            .addAction(Notification.Action.Builder(null, "停止", PendingIntent.getService(this, ID, stop, flags)).build()).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (started) return START_NOT_STICKY
        started = true
        val config = McpPreferences.config.value
        startForeground(ID, notice("正在启动…"))
        scope.launch {
            try {
                val primary = Environment.getExternalStorageDirectory().canonicalFile
                val root = File(config.root)
                require(root == root.canonicalFile && (root == primary || root.path.startsWith(primary.path + "/"))) {
                    "请选择设备共享存储中的目录"
                }
                val tools = McpTools(applicationContext, McpFiles(root, primary), media)
                launch(Dispatchers.Main.immediate) {
                    McpPreferences.config.collect { if (!it.audio || "ffmpeg" in it.disabled) media.stop() }
                }
                val http = McpHttp(McpPreferences.token(config)) { body, peer ->
                    McpServer.current.update { if (it.running) it.copy(requests = it.requests + 1) else it }
                    tools.respond(body, peer)
                }
                server.reuseAddress = true
                server.bind(InetSocketAddress(config.address, config.port), 8)
                val display = if (config.address == "0.0.0.0") LocalFtp.lanAddress()?.hostAddress ?: "127.0.0.1" else config.address
                val endpoint = "http://$display:${config.port}/mcp"
                withContext(Dispatchers.Main.immediate) {
                    startForeground(ID, notice(endpoint))
                    McpServer.current.value = McpStatus(running = true, endpoint = endpoint, startedAt = SystemClock.elapsedRealtime())
                }
                while (isActive) {
                    val socket = server.accept()
                    if (clients.size >= 8 || !isActive) { socket.close(); continue }
                    clients.add(socket)
                    launch {
                        try {
                            socket.use { http.serve(it) }
                        } catch (e: CancellationException) { throw e }
                        catch (_: IOException) { /* Client left or timed out. */ }
                        catch (_: RuntimeException) { /* A malformed request must not bring down the foreground service. */ }
                        finally { clients.remove(socket) }
                    }.invokeOnCompletion { runCatching { socket.close() }; clients.remove(socket) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (isActive) withContext(Dispatchers.Main.immediate) {
                    failure = when (e) {
                        is BindException -> "端口已被占用，请修改端口"
                        is SecurityException -> "请检查本地网络权限和目录授权"
                        else -> e.message ?: "MCP 服务启动失败"
                    }
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        failure = "系统已结束后台服务，请重新启动"
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        media.stop()
        runCatching { server.close() }
        for (socket in clients) runCatching { socket.close() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        McpServer.current.value = McpStatus(error = failure)
        super.onDestroy()
    }

    private companion object {
        const val ID = 22815
        const val CHANNEL = "mcp_service"
        const val STOP = "com.cufiles.mcp.STOP"
    }
}
