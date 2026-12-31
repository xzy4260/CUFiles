package com.cufiles.data

import android.content.Context
import kotlinx.coroutines.delay
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Shizuku binder 的**到达时序**观测器。
 *
 * ## 为什么需要它（用户反馈 ②「软件内显示未授权、用不了」的真根因之一）
 *
 * Shizuku 的 binder **不是**在进程启动那一刻就在的。它由 Shizuku 服务通过
 * **content provider 反向投递**（`ShizukuProvider.call(METHOD_SEND_BINDER, …)`）：
 *
 * 1. 本进程启动 → 系统实例化本应用 manifest 里的 `ShizukuProvider`；
 * 2. provider 在 `attachInfo` 里向 Shizuku 服务注册；
 * 3. 服务把 `IShizukuService` 的 binder 推回来 → `Shizuku.onBinderReceived()`。
 *
 * 这一串是**异步**的。在它完成之前：
 *
 * - `Shizuku.pingBinder()` → `false`（静态字段 `binder` 仍是 `null`）；
 * - `Shizuku.checkSelfPermission()` → 走 `requireService()` → 抛
 *   `IllegalStateException("binder haven't been received")`
 *   （已反编译确认：`requireService()` 里 `service == null` 就 `new IllegalStateException`）。
 *
 * 而 0.8.0 的 `hasPermission()` 会把任何异常**保守地**折成 `false`。
 * 于是冷启动最初那几毫秒里，一个**明明已授权**的用户看到的是「未授权」——
 * 用户据此去点「授权」，这就是他说的「每次都要授权」。
 *
 * 实测（emulator-5554 / API 36）：
 * ```
 * 06:49:57.450 ShizukuProvider: Initialize Sui: false
 * 06:49:57.454 ShizukuProvider: binder received    ← 进程起来之后 4ms
 * 06:49:57.455 ShizukuApplication: attachApplication
 * ```
 * 窗口虽短，但「首帧渲染」正好落在它中间 —— 首帧显示什么，用户就记住什么。
 *
 * ## 与 MP-Manager 的关系（用户说的「实在不行参考 MP-Manager」）
 *
 * MP-Manager 的 `ShizukuShell.warmUp(context)` 做两件我们没有的事：
 *
 * ```java
 * Shizuku.addBinderReceivedListenerSticky(() -> { … });         // ① 粘性监听
 * ShizukuProvider.requestBinderForNonProviderProcess(context);   // ② 主动要 binder
 * ```
 *
 * ② 是关键：服务的「推送」与「我们的进程启动」是一次**竞速**。若推送发生在
 * provider 注册之前，这次推送就丢了，binder 不会再来 —— 表现就是
 * 「Shizuku 明明在跑、授权明明有效，但 App 一直说连不上」。
 * `requestBinderForNonProviderProcess` 让本进程**主动**向 provider 要一次
 * （`ShizukuProvider` 13.1.5 的 `handleGetBinder` 会把当前 binder 回给我们）。
 *
 * 本对象把这两件事收敛到一处，并承担「窗口是否还没过」的判定：
 * [isPending] 为 true 时 UI 必须显示「正在连接服务」，**不得**显示「未授权」。
 *
 * ## 硬约束
 *
 * - **任何 SDK 调用都包 try/catch**：本对象在 JVM 单测里也会被加载，
 *   那时 `Shizuku.*` 是桩，可能直接抛 `RuntimeException("Stub!")`；
 * - **不阻塞主线程**：[installListeners] 只做 `List.add`，可在 `onCreate` 同步调；
 *   真正昂贵的 provider 往返在 [requestBinder] 里，由调用方放到后台线程；
 * - **不改 SDK 状态**：只读 + 注册监听，绝不替用户做授权决定。
 */
object ShizukuBinderBridge {

    /**
     * 「binder 可能还在路上」的宽限窗口。
     *
     * 取值依据：实测投递耗时约 4ms（见类注释），3 秒是**两个数量级**的余量 ——
     * 足够覆盖低端机 / 系统繁忙时的延迟，又不至于把「服务真的没跑」长时间
     * 伪装成「正在连接」（那会让用户干等）。
     */
    const val GRACE_WINDOW_MS: Long = 3_000L

    /**
     * 等待 `attachApplication` 往返完成的上限。
     *
     * 依据：这是一次普通 binder 往返（`attachApplicationV13` 一次 `transact`），
     * 实测与 binder 投递同量级（毫秒级）；取 2 秒是**两个数量级**的余量。
     *
     * 它比 [GRACE_WINDOW_MS] 短，是刻意的：等 attach 的前提是 **binder 已经到了**
     * （见 [isAttachPending]），此时服务确实在跑，没有理由让用户干等 3 秒。
     *
     * 超时不会导致误报「未授权」：调用方会回落到 [isPending] / 如实报「正在连接」，
     * 并靠 binder 回调与兜底重试继续自愈。
     */
    const val ATTACH_WINDOW_MS: Long = 2_000L

    /** 首次观测到「binder 尚未到达」的时刻；0 表示还没开始观测。 */
    @Volatile
    private var armedAtMillis: Long = 0L

    /** binder 到达的时刻；0 表示还没到达。 */
    @Volatile
    private var receivedAtMillis: Long = 0L

    /** 是否已注册过粘性监听（避免重复注册导致回调叠加）。 */
    @Volatile
    private var listening: Boolean = false

    /** binder 到达 / 断开时的回调（浏览器用它触发一次重读）。 */
    private val onReceivedCallbacks = CopyOnWriteArrayList<() -> Unit>()

    /** 单测可注入的时钟（默认真实单调时钟），避免用例依赖 wall clock。 */
    @Volatile
    private var clock: () -> Long = { System.nanoTime() / 1_000_000L }

    /** 记录「开始等待 binder」的时刻，用于 [isPending] 的窗口判定。 */
    fun markArmed() {
        if (armedAtMillis == 0L) armedAtMillis = clock()
    }

    /** binder 是否已经到达本进程。 */
    fun hasReceived(): Boolean = receivedAtMillis != 0L

    /**
     * 现在是「服务还在连接」还是「服务真的连不上」。
     *
     * 只有**注册过监听**（说明我们知道有个 binder 在路上）且**窗口未过**时才算 pending。
     * 没注册过监听就一律不 pending —— 不能凭空把「服务没跑」说成「正在连接」。
     */
    fun isPending(now: Long = clock()): Boolean {
        if (receivedAtMillis != 0L) return false
        if (!listening) return false
        if (armedAtMillis == 0L) return false
        return now - armedAtMillis < GRACE_WINDOW_MS
    }

    /**
     * **binder 已到、但 Shizuku 的 `attachApplication` 往返还没完成**。
     *
     * ## 为什么这是一个必须单独识别的状态（用户反馈 ⑨「重开后显示读取目录失败/未授权」）
     *
     * 已按字节码核实（`gradle/local-repo/dev/rikka/shizuku/api/13.1.5`，
     * `javap -c rikka.shizuku.Shizuku`）。服务端把 binder 投递过来时，
     * `Shizuku.onBinderReceived(binder, packageName)` 的执行顺序是：
     *
     * ```
     * 57: putstatic binder          ← ① binder 字段被赋值
     * 61: asInterface(binder) → service
     * 92: attachApplicationV13(binder, pkg)   ← ② 一次同步 binder 往返
     * 99: ifne 116 ; preV11 判定
     * 138: if prefixV11 … else
     * 144/148: binderReady = true ; scheduleBinderReceivedListeners()
     * ```
     *
     * 也就是说存在一个**真实的时间窗**：`binder` 已经非空（因此
     * `Shizuku.pingBinder() == true`、`Shizuku.getBinder() != null`、`requireService()`
     * 不再抛「binder haven't been received」），但第 ② 步那趟往返还没回来 ——
     * 服务端的 `client` 记录（`zc`）尚未建立。
     *
     * 在这个窗里调 `checkSelfPermission()` 会发生**最坏的一件事**：
     *
     * ```
     * 0: getstatic permissionGranted     ← 冷启动时它是 false
     * 3: ifeq 8                          ← 未命中缓存
     * 8: requireService()                ← 成功！binder 已在
     * 11: IShizukuService.checkSelfPermission()   ← 服务端查不到 client 记录
     * 16: putstatic permissionGranted
     * 28-39: 返回 PERMISSION_DENIED(-1) 或 PERMISSION_GRANTED(0)
     * ```
     *
     * 服务端在 client 记录缺失时**返回 false 而不是抛异常**，于是客户端拿到
     * `PERMISSION_DENIED` —— 而我们**无法**把它与「用户真的撤销了授权」区分开，
     * 因为两者都是「服务端明确答复 PERMISSION_DENIED」（`explicit = true`）。
     *
     * 这就是「授权明明有效、重开应用却说未授权」的机制：它不是权限问题，
     * 是我们在 attach 完成之前问了那句还不该问的问题，并把「还没登记」当成了「没授权」。
     *
     * ## 判据（精确，不靠计时猜）
     *
     * `sticky` 回调**只在** `scheduleBinderReceivedListeners()` 里被触发，而那个函数
     * 的最后一句才把 `binderReady = true`（字节码 130-131）—— 即：
     *
     * > sticky 回调被调用 ⟺ `attachApplication` 往返已完成 ⟺ `bindApplication`
     * > 已经把我们进程的 client 记录建好。
     *
     * 所以「`ping()` 为真但 sticky 还没触发过」**就是** attach 未完成的定义，
     * 不是启发式。它对「冷启动 provider 先于 Application」与「服务被 pkill 后
     * 重新投递」两种路径同时成立。
     *
     * @return `true` 表示现在**绝对不能**把授权结论当成事实；应等待并重试。
     */
    fun isAttachPending(now: Long = clock()): Boolean {
        // sticky 已触发过 ⇒ attach 完成，不存在这个窗口。
        if (receivedAtMillis != 0L) return false
        if (!listening) return false
        if (armedAtMillis == 0L) return false
        // 宽限窗口之外仍无 binder：那是「服务没跑」，不是「attach 没完成」。
        if (now - armedAtMillis >= GRACE_WINDOW_MS) return false
        // 只有 binder 已经 ping 得通时才叫「attach pending」；
        // binder 根本没到时那是 [isPending] 的语义（「正在连接服务」）。
        return ping()
    }

    /**
     * 挂起等待 `attachApplication` 完成（最多 [timeoutMs]）。
     *
     * 用轮询而不是回调：`sticky` 回调可能在**主线程**上同步派发，而调用方通常
     * 在 IO 线程等待 —— 用「查 [hasReceived]」能避开线程亲和问题，也绝不会
     * 因为一次回调丢失就永久挂住。
     *
     * @return attach 完成返回 `true`；超时返回 `false`（调用方据此如实报「连接中」）。
     */
    suspend fun awaitAttach(timeoutMs: Long = ATTACH_WINDOW_MS): Boolean {
        if (hasReceived()) return true
        val step = 10L
        var waited = 0L
        while (waited < timeoutMs) {
            delay(step)
            waited += step
            if (hasReceived()) return true
        }
        return hasReceived()
    }

    /**
     * 注册粘性监听。**幂等、廉价**，可以在 `Application.onCreate` 同步调用。
     *
     * Sticky 的语义是「若 binder 在注册**之前**就已到达，回调立刻补发一次」——
     * 这正是「启动竞速」场景需要的，普通监听会漏掉那一次。
     */
    fun installListeners() {
        markArmed()
        if (listening) return
        listening = true
        try {
            Shizuku.addBinderReceivedListenerSticky {
                receivedAtMillis = clock()
                PrivilegeLog.debug("Shizuku", "binder 已到达（sticky 回调）")
                notifyReceived()
            }
            Shizuku.addBinderDeadListener {
                // 服务被回收：把「已到达」清掉，让上层重新回到「连接中」而不是
                // 拿着一个死 binder 一直报 SecurityException。
                receivedAtMillis = 0L
                armedAtMillis = clock()
                PrivilegeLog.warn("Shizuku", "binder 断开（服务被回收或停止）")
                notifyReceived()
            }
        } catch (e: Throwable) {
            // SDK 未加载（JVM 单测）/ 版本不兼容：退回「不 pending」的保守口径。
            listening = false
            PrivilegeLog.warn("Shizuku", "注册 binder 监听失败", e)
        }
    }

    /**
     * **主动**向 provider 要一次 binder（MP-Manager 的
     * `requestBinderForNonProviderProcess`）。
     *
     * 这是一次 provider `call`（binder 往返），**不要放在主线程**：
     * [com.cufiles.App] 在后台线程里调用它。
     *
     * 失败不致命（未安装 / 服务没跑 / provider 不可用都会抛），
     * 上层会按 [isPending] / `Unavailable` 如实展示。
     */
    fun requestBinder(context: Context?) {
        if (context == null) return
        try {
            ShizukuProvider.requestBinderForNonProviderProcess(context)
        } catch (e: Throwable) {
            PrivilegeLog.debug("Shizuku", "requestBinderForNonProviderProcess 失败：${e.message}")
        }
    }

    /**
     * 挂起等待 binder 到达。
     *
     * 用轮询而不是「回调 + 信号量」：Shizuku 的投递可能**既不回调也不失败**
     * （provider 被系统裁掉时），轮询能保证一定在 [timeoutMs] 内返回，
     * 绝不会把调用方永久挂住。调用方须在 IO 上发起。
     *
     * @return 到达返回 `true`；超时返回 `false`（调用方据此给出「正在连接」文案）。
     */
    suspend fun awaitBinder(timeoutMs: Long = GRACE_WINDOW_MS): Boolean {
        if (ping()) return true
        val step = 20L
        var waited = 0L
        while (waited < timeoutMs) {
            delay(step)
            waited += step
            if (ping()) return true
        }
        return ping()
    }

    /** 注册「binder 到达 / 断开」回调（浏览器用来重读列表）。 */
    fun addOnBinderReceived(callback: () -> Unit) {
        onReceivedCallbacks.addIfAbsent(callback)
    }

    /** 注销回调。 */
    fun removeOnBinderReceived(callback: () -> Unit) {
        onReceivedCallbacks.remove(callback)
    }

    private fun notifyReceived() {
        onReceivedCallbacks.forEach { callback ->
            try {
                callback()
            } catch (e: Throwable) {
                // 回调失败绝不能影响 binder 投递本身。
                PrivilegeLog.warn("Shizuku", "binder 到达回调抛异常", e)
            }
        }
    }

    /** 直接问 SDK binder 是否活着；SDK 未加载时返回 false 而不抛。 */
    fun ping(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    /** 单测用：把内部状态清回初始（不改 SDK 侧监听注册）。 */
    internal fun resetForTest(clockOverride: (() -> Long)? = null) {
        armedAtMillis = 0L
        receivedAtMillis = 0L
        listening = false
        onReceivedCallbacks.clear()
        clock = clockOverride ?: { System.nanoTime() / 1_000_000L }
    }

    /** 单测用：直接注入「binder 是否已到达 / 何时 armed」。 */
    internal fun setStateForTest(
        listening: Boolean,
        armedAtMillis: Long,
        receivedAtMillis: Long,
        clockOverride: (() -> Long)? = null,
    ) {
        this.listening = listening
        this.armedAtMillis = armedAtMillis
        this.receivedAtMillis = receivedAtMillis
        clock = clockOverride ?: { System.nanoTime() / 1_000_000L }
    }
}
