package com.cufiles.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.cufiles.MainActivity
import com.cufiles.R
import com.cufiles.core.SizeText
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** 每个任务独立替换同一条通知，避免并发任务互相覆盖。仅在有任务时请求通知权限。 */
internal object FileNotices {
    private const val CHANNEL = "file_operations"
    private const val PREFIX = "cu.operation."
    private val next = AtomicInteger((System.nanoTime() and 0x3fffffff).toInt())
    private val worker by lazy { Handler(HandlerThread("FileNotices").apply { start() }.looper) }
    private val request = MutableStateFlow(false)
    private val waiting = linkedMapOf<Int, Update>()
    private val completed = ArrayDeque<Int>()
    @Volatile private var app: Context? = null

    fun install(context: Context) {
        app = context.applicationContext
        worker.post {
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                if (Build.VERSION.SDK_INT >= 26) {
                    manager.createNotificationChannel(NotificationChannel(CHANNEL, "文件操作", NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = "复制、移动、删除、保存、压缩和解压等文件任务的进度与结果"
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    })
                }
                // 上一个进程结束时未结算的运行通知不能继续显示为进行中。
                manager.activeNotifications.filter { it.tag?.startsWith(PREFIX) == true }.sortedBy { it.postTime }
                    .forEach { if (it.isOngoing) manager.cancel(it.tag, it.id) else completed.addLast(it.id) }
            }
        }
    }

    fun markPermissionAsked(context: Context) {
        context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE).edit().putBoolean("asked", true).apply()
    }

    fun bind(activity: ComponentActivity) {
        if (Build.VERSION.SDK_INT < 33) return
        val launcher = activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            request.value = false
            worker.post {
                val pending = waiting.values.toList()
                waiting.clear()
                if (granted) pending.forEach(::post)
            }
        }
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                request.collect { needed ->
                    if (needed && request.compareAndSet(true, false)) {
                        markPermissionAsked(activity)
                        launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }
    }

    private data class Update(val id: Int, val title: String, val text: String, val ongoing: Boolean, val percent: Int?)

    class Task internal constructor(private val name: String, private val label: String) {
        private val id = next.incrementAndGet()
        private var last = -1L
        private var ended = false

        @Synchronized fun progress(current: String = name, stage: String = "", done: Long = 0L, total: Long = -1L) {
            if (app == null || ended) return
            val now = SystemClock.elapsedRealtime()
            // 批量操作可能在一秒内遍历数百个文件，限流进度，终态不延迟。
            if (last >= 0 && now - last < 500) return
            last = now
            val pct = if (total > 0) (done.toDouble() / total * 100).toInt().coerceIn(0, 100) else null
            val bytes = if (total > 0) "${SizeText.formatSize(done.coerceAtLeast(0))} / ${SizeText.formatSize(total)}" else ""
            val title = if (stage.isNotBlank() && stage != label && stage != "已完成") "$label · $stage" else label
            send(Update(id, title, listOf(current, bytes).filter(String::isNotBlank).joinToString("  "), true, pct))
        }

        @Synchronized fun finish(text: String, failed: Boolean = false, cancelled: Boolean = false) {
            if (ended || app == null) return
            ended = true
            val verb = label.removePrefix("正在")
            val result = when { cancelled -> "已停止"; failed -> "未完成"; else -> "完成" }
            val summary = text.ifBlank { name }
            val body = if (name.isNotBlank() && !summary.contains(name) && summary.length < 100) "$name · $summary" else summary
            send(Update(id, "$verb$result", body, false, null))
        }
    }

    fun start(label: String, name: String) = Task(name, label).also { it.progress() }

    fun result(label: String, text: String, failed: Boolean = false) = Task("", label).finish(text, failed)

    /** 用于无逐字节回调的短操作，同步失败和协程取消也必须收尾。 */
    inline fun <T> perform(label: String, name: String, error: (T) -> String?, action: () -> T): T {
        val task = start(label, name)
        try {
            val result = action()
            val failure = error(result)
            task.finish(failure ?: name, failed = failure != null)
            return result
        } catch (t: Throwable) {
            task.finish(name, failed = true, cancelled = t is CancellationException)
            throw t
        }
    }

    private fun send(update: Update) {
        worker.post {
            val context = app ?: return@post
            if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                val asked = context.getSharedPreferences(CHANNEL, Context.MODE_PRIVATE).getBoolean("asked", false)
                if (!asked || waiting.isNotEmpty()) {
                    waiting[update.id] = update
                    if (waiting.size > 16) waiting.remove(waiting.keys.first())
                    if (!asked) request.value = true
                }
            } else post(update)
        }
    }

    @SuppressLint("MissingPermission", "NewApi")
    @Suppress("DEPRECATION")
    private fun post(update: Update) {
        val context = app ?: return
        // 通知开关、即时通知授权或 OEM 实现不能影响文件操作本身。
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) return
            val open = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            fun builder(): Notification.Builder {
                val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, CHANNEL) else Notification.Builder(context)
                return b.setSmallIcon(R.drawable.ic_file_operation).setContentTitle(update.title)
                    .setContentText(update.text.take(260)).setOngoing(update.ongoing).setAutoCancel(!update.ongoing)
                    .setCategory(if (update.ongoing) Notification.CATEGORY_PROGRESS else Notification.CATEGORY_STATUS)
                    .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            }
            val tag = PREFIX + update.id
            // 防止连续短操作占尽系统给单个应用的通知配额。只淘汰已结束的记录。
            if (!update.ongoing) {
                completed.addLast(update.id)
                while (completed.size > 12) {
                    val old = completed.removeFirst()
                    manager.cancel(PREFIX + old, old)
                }
            }
            if (Build.VERSION.SDK_INT >= 36 && update.ongoing) {
                val promoted = runCatching {
                    val b = builder().setStyle(Notification.ProgressStyle().setProgressIndeterminate(update.percent == null)
                        .setProgress(update.percent ?: 0))
                    if (manager.canPostPromotedNotifications()) {
                        b.setShortCriticalText(update.percent?.let { "$it%" } ?: update.title.substringBefore(" · ").take(6))
                        if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) b.setRequestPromotedOngoing(true)
                        else b.extras.putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
                    }
                    manager.notify(tag, update.id, b.build())
                }
                if (promoted.isSuccess) return
            }
            val b = builder()
            if (update.ongoing) b.setProgress(100, update.percent ?: 0, update.percent == null)
            manager.notify(tag, update.id, b.build())
        }
    }
}
