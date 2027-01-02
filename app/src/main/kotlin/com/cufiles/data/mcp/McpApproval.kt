package com.cufiles.data.mcp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import com.cufiles.MainActivity
import com.cufiles.R
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class McpPrompt(val title: String, val body: String, val destructive: Boolean, val expires: Long,
                              val id: String = UUID.randomUUID().toString())

/** Single owner on Main. Foreground and notification actions answer the same one-shot request. */
internal object McpApproval {
    private const val CHANNEL = "mcp_requests"
    private const val ID = 22816
    private val pending = MutableStateFlow<McpPrompt?>(null)
    val prompt = pending.asStateFlow()
    private val visible = MutableStateFlow<Any?>(null)
    val foreground = visible.asStateFlow()
    private var answer: CompletableDeferred<Boolean>? = null
    private var notifications: NotificationManager? = null

    fun resume(owner: Any) {
        visible.value = owner
        notifications?.cancel(ID)
    }

    fun pause(context: Context, owner: Any) {
        if (visible.value !== owner) return
        visible.value = null
        pending.value?.let { post(context, it) }
    }

    fun decide(id: String, accepted: Boolean) {
        val request = pending.value ?: return
        if (request.id != id || SystemClock.elapsedRealtime() >= request.expires) return
        answer?.complete(accepted)
    }

    suspend fun ask(context: Context, title: String, body: String, destructive: Boolean, seconds: Int) =
        withContext(Dispatchers.Main.immediate) {
            check(answer == null) { "已有一个待确认的 MCP 请求" }
            val request = McpPrompt(title, body, destructive, SystemClock.elapsedRealtime() + seconds * 1000L)
            val response = CompletableDeferred<Boolean>()
            answer = response
            pending.value = request
            try {
                if (visible.value == null) post(context, request)
                when (withTimeoutOrNull(seconds * 1000L) { response.await() }) {
                    null -> error("授权超时，操作未执行")
                    false -> error("用户已拒绝，操作未执行")
                    true -> Unit
                }
            } finally {
                answer = null
                pending.value = null
                notifications?.cancel(ID)
                notifications = null
            }
        }

    @Suppress("DEPRECATION")
    private fun post(context: Context, request: McpPrompt) {
        val manager = context.getSystemService(NotificationManager::class.java)
        notifications = manager
        // When notifications are disabled, the pending request still appears if the user returns in time.
        if (!manager.areNotificationsEnabled()) return
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "MCP 操作授权", NotificationManager.IMPORTANCE_HIGH))
            Notification.Builder(context, CHANNEL).setTimeoutAfter((request.expires - SystemClock.elapsedRealtime()).coerceAtLeast(1))
        } else Notification.Builder(context).setPriority(Notification.PRIORITY_HIGH)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun action(allow: Boolean): Notification.Action {
            val intent = Intent(context, McpDecisionReceiver::class.java)
                .setAction("com.cufiles.mcp.${request.id}.$allow")
                .putExtra("request", request.id).putExtra("allow", allow)
            val pendingIntent = PendingIntent.getBroadcast(context, ID, intent, flags)
            val result = Notification.Action.Builder(null, if (allow) "同意" else "拒绝", pendingIntent)
            if (Build.VERSION.SDK_INT >= 31 && allow) result.setAuthenticationRequired(true)
            return result.build()
        }
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        val summary = if (request.destructive) request.body.lineSequence().firstOrNull { it.startsWith("路径 ") }?.removePrefix("路径 ") else null
        val notification = builder.setSmallIcon(R.drawable.ic_file_operation).setContentTitle(request.title)
            .setContentText(summary ?: request.body).setStyle(Notification.BigTextStyle().bigText(request.body))
            .setContentIntent(PendingIntent.getActivity(context, ID, open, flags)).setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_MESSAGE)
            .addAction(action(false)).addAction(action(true))
        if (request.destructive) notification.setColor(0xffe53935.toInt())
        try { manager.notify(ID, notification.build()) } catch (_: SecurityException) { /* Still wait for foreground or timeout. */ }
    }
}

class McpDecisionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        McpApproval.decide(intent.getStringExtra("request") ?: return, intent.getBooleanExtra("allow", false))
    }
}
