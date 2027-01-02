package com.cufiles.data.ftp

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
import com.cufiles.data.remote.RemoteCredentials
import com.cufiles.data.remote.SecureCredentialStore
import java.net.BindException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class FtpStatus(
    val address: String = "", val busy: Boolean = false, val error: String? = null,
    val connections: Int = 0, val sentPerSecond: Long = 0, val receivedPerSecond: Long = 0,
    val sent: Long = 0, val received: Long = 0, val seconds: Long = 0,
    val config: FtpConfig? = null,
) { val running get() = address.isNotEmpty() }

internal object LocalFtp {
    const val SHOW_PANEL = "com.cufiles.ftp.SHOW_PANEL"
    private const val PREFS = "local_ftp"
    private val current = MutableStateFlow(FtpStatus())
    val status = current.asStateFlow()
    fun update(value: FtpStatus) { current.value = value }
    val defaultPath: String get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path

    fun load(context: Context): FtpConfig {
        val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = store.getString("key", null)
        val password = if (key == null) "" else SecureCredentialStore.load(key)?.password
            ?: error("密码无法读取，请在设置中重新填写并保存")
        return FtpConfig(store.getString("path", null) ?: defaultPath, store.getString("user", "").orEmpty(),
            password, store.getInt("port", 2121), store.getBoolean("passive", true),
            store.getString("encoding", "UTF-8") ?: "UTF-8", store.getBoolean("read", true), store.getBoolean("write", false))
    }

    fun save(context: Context, config: FtpConfig) {
        config.validate()
        val store = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previous = store.getString("key", null)
        val key = if (config.password.isEmpty()) null else "ftp-server-${UUID.randomUUID()}"
        if (key != null) check(SecureCredentialStore.save(key, RemoteCredentials(password = config.password))) { "无法加密保存密码" }
        val ok = store.edit().putString("path", config.path).putString("user", config.user).putString("key", key)
            .putInt("port", config.port).putBoolean("passive", config.passive).putString("encoding", config.encoding)
            .putBoolean("read", config.read).putBoolean("write", config.write).commit()
        if (!ok) { SecureCredentialStore.remove(key); error("无法保存 FTP 设置") }
        if (previous != null) SecureCredentialStore.remove(previous)
    }

    fun start(context: Context) {
        if (status.value.running || status.value.busy) return
        update(FtpStatus(busy = true))
        val intent = Intent(context, LocalFtpService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        } catch (_: Exception) { update(FtpStatus(error = "无法启动服务，请允许后台运行后重试")) }
    }

    fun stop(context: Context) {
        if (!context.stopService(Intent(context, LocalFtpService::class.java))) update(FtpStatus())
    }

    fun lanAddress(): Inet4Address? = runCatching {
        Collections.list(NetworkInterface.getNetworkInterfaces()).asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint && !it.name.startsWith("rmnet") && !it.name.startsWith("ccmni") }
            .sortedBy { when { it.name.startsWith("wlan") -> 0; it.name.startsWith("ap") -> 1; it.name.startsWith("eth") -> 2; else -> 3 } }
            .flatMap { Collections.list(it.inetAddresses).asSequence() }.filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress || it.isLinkLocalAddress }
    }.getOrNull()
}

class LocalFtpService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var server: FtpServer? = null
    private var worker: Job? = null
    private var failure: String? = null

    override fun onBind(intent: Intent?) = null

    @Suppress("DEPRECATION")
    private fun notice(text: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "本地 FTP", NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else Notification.Builder(this)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = Intent(this, MainActivity::class.java).setAction(LocalFtp.SHOW_PANEL)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val stop = Intent(this, LocalFtpService::class.java).setAction(STOP)
        return builder.setSmallIcon(R.drawable.ic_local_ftp).setContentTitle("CUFiles · 本地 FTP")
            .setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this, ID, open, flags))
            .addAction(Notification.Action.Builder(null, "停止", PendingIntent.getService(this, ID, stop, flags)).build()).build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopSelf(); return START_NOT_STICKY }
        if (worker != null) return START_NOT_STICKY
        worker = scope.launch {
            try {
                startForeground(ID, notice("正在启动…"))
                val config = withContext(Dispatchers.IO) { LocalFtp.load(this@LocalFtpService) }
                val address = withContext(Dispatchers.IO) { LocalFtp.lanAddress() } ?: error("请先连接局域网或开启热点")
                val instance = FtpServer(config, address)
                server = instance
                withContext(Dispatchers.IO) { instance.start() }
                startForeground(ID, notice("${instance.endpoint} · ${config.access}"))
                val started = SystemClock.elapsedRealtime()
                var previous = started
                var sent = 0L
                var received = 0L
                val visible = config.copy(password = "")
                while (isActive && instance.running) {
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = (now - previous).coerceAtLeast(1L)
                    val up = instance.sent.get()
                    val down = instance.received.get()
                    LocalFtp.update(FtpStatus(address = instance.endpoint, connections = instance.connections,
                        sentPerSecond = (up - sent) * 1000 / elapsed, receivedPerSecond = (down - received) * 1000 / elapsed,
                        sent = up, received = down, seconds = (now - started) / 1000, config = visible))
                    sent = up; received = down; previous = now
                    delay(1000)
                    if ((now - started) / 1000 % 5 == 0L && withContext(Dispatchers.IO) { LocalFtp.lanAddress() } != address) {
                        error("局域网地址已更改，请重新启动")
                    }
                }
                stopSelf()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failure = when (e) {
                    is BindException -> "端口已被占用，请修改端口"
                    is SecurityException -> "请授予本地网络权限后重试"
                    else -> e.message?.take(96) ?: "FTP 启动失败"
                }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        failure = "系统已结束本次后台传输，请重新启动"
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        server?.close()
        stopForeground(STOP_FOREGROUND_REMOVE)
        LocalFtp.update(FtpStatus(error = failure))
        super.onDestroy()
    }

    private companion object {
        const val ID = 22813
        const val CHANNEL = "local_ftp"
        const val STOP = "com.cufiles.ftp.STOP"
    }
}
