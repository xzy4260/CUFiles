package com.cufiles.data

import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import com.cufiles.core.GrantMethod
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRemoteProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import moe.shizuku.server.IShizukuService
import rikka.shizuku.Shizuku
import java.io.File

/**
 * 一条「能执行 shell 命令」的特权通道。
 *
 * Shizuku / Dhizuku / Root 三种授权的本质是同一个东西：**拿一个比自己权限更高的
 * shell 去跑命令**。差别只在「怎么拿到那个 shell」：
 *
 * - Root：`Runtime.exec("su ...")`，本地 fork，su 二进制给自己提权；
 * - Shizuku：把命令交给 Shizuku server（adb 或 root 起的进程）执行，结果通过
 *   `ParcelFileDescriptor` 回传；
 * - Dhizuku：把命令交给 Device Owner 的 Dhizuku 应用执行。
 *
 * 因此文件访问只需要一个实现：[ShellFileRepository]。它只面向本接口，
 * 不关心命令是谁跑的 —— 这样三条通道的**文件访问语义完全一致**，
 * 不会出现「Shizuku 能列目录但 Dhizuku 不能」这类分叉。
 *
 * 契约：
 * - [exec] **必定在 IO 上执行**，调用方不需要自己切线程；
 * - 通道失效（binder 死了、su 提权被拒）时抛 [ShellException]，由仓库层
 *   统一翻译成 [FileOperationError]；
 * - 命令的 **stderr 会合并进 stdout**（见各实现），避免调用方为了防死锁
 *   去并发读两条流。
 */
interface ShellTransport {

    /** 这条通道对应的授权方式。 */
    val method: GrantMethod

    /** 面向用户的通道描述（出现在错误信息里，便于定位问题）。 */
    val describe: String

    /**
     * 执行一条 `sh -c` 形式的命令。
     *
     * @param command 已经拼好、**参数已由 [Quoting] 转义**的命令串。
     * @param timeoutMs 超时；超时抛 [ShellException]。
     * @return 退出码与合并后的输出。**退出码非 0 不抛异常** ——
     *   `test -e` 这类命令的正常失败就是退出码 1，需要调用方自己判定。
     */
    suspend fun exec(command: String, timeoutMs: Long = DEFAULT_TIMEOUT_MS): ShellResult

    companion object {
        /** 默认单命令超时。列一个上万条目的目录也足够。 */
        const val DEFAULT_TIMEOUT_MS: Long = 15_000
    }
}

/** 一条命令的执行结果。 */
data class ShellResult(
    val exitCode: Int,
    val stdout: String,
) {
    /** 是否成功（退出码 0）。 */
    val isSuccess: Boolean get() = exitCode == 0

    /** 输出是否为空。 */
    val isEmpty: Boolean get() = stdout.isBlank()
}

/**
 * 通道级故障（**不是**命令级失败）。
 *
 * 出现它意味着「这条通道现在用不了」：su 拒绝提权、Shizuku binder 断开、
 * Dhizuku 未授权…… 与「命令执行了但返回 1」是两件事，绝不能混为一谈 ——
 * 混了就会把「文件不存在」误报成「授权失效」，用户会被引导去重装 Shizuku。
 */
open class ShellException(message: String) : Exception(message)

/**
 * **暂时**不可用的通道（不是故障，等一下就好）。
 *
 * ## 为什么必须与 [ShellException] 分开（用户反馈 ⑨「重开后显示未授权」）
 *
 * 这一族异常的共同点是：**通道本身是好的、授权也是有效的**，只是 Shizuku 的
 * 握手还没走完。把它当成普通 [ShellException]，仓库层会翻成
 * `IoFailure("Shizuku：…")`，界面显示「读取目录失败：Shizuku 尚未授权本应用」——
 * 用户看到的就是期反馈里那句「读取目录失败，未授权」。
 *
 * 而它其实是**可自愈**的：等几十毫秒再跑一次就好。因此它单独成类，
 * 由 [ResilientFileRepository] 识别并重试，**绝不**直接摆到用户面前。
 *
 * @property reason 面向诊断的原因（写进日志，必要时也进最终错误文案）。
 */
class ChannelNotReadyException(message: String) : ShellException(message)

/**
 * shell 参数转义。
 *
 * 文件名里可能出现空格、引号、`$`、反引号、换行；**任何**一处漏转义，
 * 轻则命令失败，重则被执行任意命令。统一走单引号包裹 + `'\''` 收尾，
 * 这是 POSIX shell 下唯一稳妥的写法。
 */
object Quoting {

    /** 把 [value] 转义成一个可安全嵌入 `sh -c` 命令串的参数。 */
    fun shQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    /** 把多个参数拼成命令行（逐个转义）。 */
    fun join(vararg args: String): String = args.joinToString(" ") { shQuote(it) }

    /**
     * 把 `sh -c` 收到的命令包成「stderr 合并到 stdout」的形式。
     *
     * 为什么必须合并：shizuku / dhizuku 的远端进程把 out/err 拆成两条
     * `ParcelFileDescriptor`，如果只读 out，err 塞满管道就会让远端进程卡在
     * `write()` 上，**永远不退出**，表现为「列目录一直转圈」。
     */
    fun mergeStderr(command: String): String = "{ $command ; } 2>&1"
}

/**
 * Root 通道：`su` 本地提权。
 *
 * `su` 的调用形式在不同实现之间**不统一**（这是本通道最容易踩的坑）：
 * - MagiskSU / SuperSU：`su -c "cmd"`；
 * - AOSP / toybox 的 su：`su 0 cmd`（`-c` 会被当成 uid 参数，直接报
 *   `invalid uid/gid '-c'` —— 我们在 Android 16 模拟器上实测过这一条）。
 *
 * 因此本类在 [probe] / 首次执行时**逐个试候选形式**，记住能用的那一种，
 * 后续命令直接用。这样真机（多半是 MagiskSU）与本机（toybox su）都能跑。
 */
class RootShellTransport(
    private val suPath: String = DEFAULT_SU_PATH,
) : ShellTransport {

    override val method: GrantMethod = GrantMethod.ROOT

    override val describe: String get() = "su（$suPath）"

    /** 已验证可用的调用形式；`null` 表示尚未探测成功。 */
    @Volatile
    private var invocation: List<String>? = null

    override suspend fun exec(command: String, timeoutMs: Long): ShellResult =
        withContext(Dispatchers.IO) {
            val style = invocation ?: discoverInvocation()
            // `currentCoroutineContext().isActive == false` ⇒ 调用方已经不要结果了
            // （行滚走 / 换目录）。`runProcess` 在每个 100ms 时间片回来时会问一次，
            // 问到了就 kill 掉 `su` 子进程 —— 见 `RemoteExit.WAIT_SLICE_MS`。
            runProcess(style + Quoting.mergeStderr(command), timeoutMs, cancelledCheck())
        }

    /**
     * 探测本机的 su 路径与调用形式，并**真正验证能否提到 root**。
     *
     * 判定顺序刻意是「**先实际执行，再用文件事实解释失败**」，而不是反过来：
     *
     * - 本机 `/system/xbin/su` 存在且带 setuid 位，看起来"有 root"，但权限是
     *   `4750 root:shell`，应用 uid 不在 shell 组，执行直接 `Permission denied`；
     * - 反过来，某些设备上 `/system/xbin/su` 不存在（Magisk 装在
     *   `/debug_ramdisk/su`），但文件存在性判定会因为目录不可读而**误报"没有"**。
     *
     * 只有真的跑一次 `id` 看输出里有没有 `uid=0`，才是唯一可信的判据。
     * 文件事实只用来**解释**失败原因（让用户知道该去改什么）。
     *
     * @return 可用的调用形式；拿不到 root 时抛 [ShellException]，消息里
     *   带上「su 存在但无权执行」这类**具体**原因。
     */
    suspend fun discoverInvocation(): List<String> = withContext(Dispatchers.IO) {
        invocation?.let { return@withContext it }

        // 先把所有候选路径 × 调用形式都试一遍。
        //
        // 注意要把**每一个**错误都记下来，而不是只留最后一个：候选路径表里既有
        // 「存在但无权执行」的（本机的 /system/xbin/su），也有「压根不存在」的
        // （/debug_ramdisk/su 等）。若只留最后一个，最后一条通常是"不存在"，
        // 于是"存在但被拒绝"这个**关键事实会被覆盖**，用户看到的就成了
        // 「未找到 su，设备未 Root」—— 恰好是最没用的那句。
        var lastOutput = ""
        val launchErrors = ArrayList<String>()
        for (path in candidatePaths()) {
            for (style in candidateStyles(path)) {
                val probe = try {
                    runProcess(style + "id", PROBE_TIMEOUT_MS)
                } catch (e: ShellException) {
                    e.message?.let { launchErrors.add(it) }
                    continue
                }
                if (probe.isSuccess && probe.stdout.contains("uid=0")) {
                    invocation = style
                    return@withContext style
                }
                if (probe.stdout.isNotBlank()) lastOutput = probe.stdout.trim()
            }
        }

        throw ShellException(explainFailure(suPath, lastOutput, launchErrors))
    }

    /** 候选 su 路径（按常见程度排序）。 */
    private fun candidatePaths(): List<String> = buildList {
        add(suPath)
        DEFAULT_SU_PATHS.forEach { if (it != suPath) add(it) }
    }

    /** 给定路径下的候选调用形式：`-c`（MagiskSU/SuperSU）与 `0`（toybox su）。 */
    private fun candidateStyles(path: String): List<List<String>> = listOf(
        listOf(path, "-c"),
        listOf(path, "0"),
    )

    /**
     * 把一次失败的探测翻译成**能指导下一步**的原因。
     *
     * 这是本通道对用户体验最重要的部分：笼统的「未 Root」会让用户以为软件不支持
     * Root，而实际情况可能是「su 在那儿，只是没给本应用权限」。
     */
    private fun explainFailure(
        primaryPath: String,
        lastOutput: String,
        launchErrors: List<String>,
    ): String {
        val joinedErrors = launchErrors.joinToString(" | ")
        val lower = (lastOutput + " " + joinedErrors).lowercase()

        // 1) 执行被拒：su 在，但当前 uid 无权 — 本机就是这种（4750 root:shell）。
        //    这一档必须排在最前：它是**唯一**能让用户知道"该去授权"的信息，
        //    被后面的"文件不存在"覆盖掉就彻底失去指导价值。
        if (lower.contains("permission denied") || lower.contains("inaccessible") ||
            lower.contains("eacces") || lower.contains("error=13")
        ) {
            return "检测到 $primaryPath，但当前应用无权执行它（该文件仅 root:shell 可访问）"
        }
        // 2) 找不到可执行文件：设备上没有 su。
        if (lower.contains("no such file") || lower.contains("cannot run") ||
            lower.contains("error=2")
        ) {
            return "未找到 su（已查找 ${candidatePaths().joinToString("、")}），设备未 Root"
        }
        // 3) su 跑了但拒绝提权：用户没在 root 管理器里允许本应用。
        if (lastOutput.isNotBlank()) {
            return "su 拒绝提权：${lastOutput.take(120)}"
        }
        // 4) 什么都没拿到：目录不可读导致连启动都失败，或 su 静默退出。
        val parent = primaryPath.substringBeforeLast('/', "/")
        val parentReadable = try {
            File(parent).canRead()
        } catch (_: SecurityException) {
            false
        }
        return if (!parentReadable) {
            "检测到 $parent，但当前应用无权访问（无法确认 su 是否存在，也未获得 root）"
        } else {
            "su 存在但未能获得 root（可能未在 root 管理器中授权本应用）"
        }
    }

    /** 用一条命令验证通道，供 [com.cufiles.core.RootGrantStrategy] 的 probe 使用。 */
    suspend fun verify(): String {
        discoverInvocation()
        return suPath
    }

    private fun runProcess(
        argv: List<String>,
        timeoutMs: Long,
        cancelled: () -> Boolean = { false },
    ): ShellResult {
        val process = try {
            ProcessBuilder(argv)
                .redirectErrorStream(true)
                .start()
        } catch (e: Exception) {
            throw ShellException("无法启动 ${argv.firstOrNull()}: ${e.message ?: e::class.java.simpleName}")
        }
        // 先并发把输出读干，再等退出：否则输出超过管道缓冲区时子进程写不进去，
        // waitFor 会一直等到超时（列大目录时的经典死锁）。
        //
        // 等待/取退出码走 [RemoteCommand]（与 Shizuku / Dhizuku 共用同一份实现），
        // 保证三条通道在「超时」「进程没退出」这两件事上的行为完全一致。
        return RemoteCommand.run(
            handle = LocalProcessHandle(process),
            timeoutMs = timeoutMs,
            cancelled = cancelled,
            openStream = { process.inputStream },
        )
    }

    private companion object {
        const val DEFAULT_SU_PATH = "/system/xbin/su"
        const val PROBE_TIMEOUT_MS = 5_000L

        /**
         * `su` 的常见落点。
         *
         * Magisk 在部分版本装在 `/debug_ramdisk/su`，KernelSU 在
         * `/data/adb/ksu/bin/su`，老式 SuperSU 在 `/system/xbin/su`。
         * 逐个试比写死一个路径可靠得多 —— 而且**顺序无关正确性**，
         * 因为每个候选都要真的跑一次 `id` 验证。
         */
        val DEFAULT_SU_PATHS = listOf(
            "/system/xbin/su",
            "/system/bin/su",
            "/sbin/su",
            "/su/bin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/magisk/su",
            "/system/sd/xbin/su",
            "/system/bin/failsafe/su",
            "/data/local/xbin/su",
            "/data/local/bin/su",
        )
    }
}

/**
 * Shizuku 授权状态的**三态**（而不是布尔）。
 *
 * ## 为什么布尔不够（0.9.0）
 *
 * 用户反馈「Shizuku 每次都要授权，软件内显示未授权、用不了」里，
 * 「未授权」这个词实际上盖住了**两种完全不同**的处境：
 *
 * | 真实处境 | 用户该做什么 | 旧代码怎么说 |
 * |---|---|---|
 * | binder 还没投递到本进程（冷启动最初几毫秒） | **什么都别做**，等一下就好 | 「未授权」（← 骗他去重新授权） |
 * | binder 到了，但确实没授权 / 已被撤销 | 去 Shizuku 里点「允许」 | 「未授权」（← 这次是对的） |
 *
 * 两者都给「未授权」，必然导致用户反复点授权 —— 这正是「每次都要授权」的观感来源。
 * 引入 [Pending] 之后，UI 能如实说「正在连接服务」，用户就不会误以为自己没授权。
 *
 * ## 取值纪律
 *
 * - [Granted] 只在 `checkSelfPermission() == PERMISSION_GRANTED` 时给出；
 * - [Pending] **只**在「binder 确实不在」且「仍在启动宽限窗口内」时给出 ——
 *   绝不用它掩盖真正的失败（窗口一过立刻落回 [Denied]）；
 * - [Denied] 是默认落点：任何说不清的情况都归到这里（保守方向：不放行注定被拒的调用）。
 */
enum class ShizukuPermission {
    /** 已明确授权，可以发 `newProcess`。 */
    Granted,

    /** binder 仍在投递中（启动竞速窗口内）；**不是**未授权，不要引导用户去授权。 */
    Pending,

    /** 明确未授权 / 已失效。 */
    Denied,
}

/**
 * [ShizukuPermission] 的**带因**版本：除了三态，还回答「这个结论是问出来的，还是猜出来的」。
 *
 * ## 为什么三态还不够（1.0.0，用户反馈 ①「更新后已授权却重新弹授权窗」）
 *
 * [ShizukuPermission.Denied] 现在是**两个完全不同事实的合流点**：
 *
 * | 真实事实 | 来源 | 允许弹授权窗吗 |
 * |---|---|---|
 * | 服务端**明确答复**「本应用没有 API 权限」 | `checkSelfPermission()` 返回 `PERMISSION_DENIED` | **允许**（用户确实要授权） |
 * | 查询**失败**了（binder 刚断开 / 服务端 client 记录还没 attach / 远端抛异常） | `catch` 分支 | **绝不允许** |
 *
 * 两者在 0.9.0 里拿到同一个 `Denied`，而 `requestGrant()` 只判「是不是 Granted」——
 * 于是「不知道」被当成「没授权」，一路走到 `Shizuku.requestPermission()`。
 * 而那个调用**没有任何幂等短路**（SDK 字节码：`requireService().requestPermission(code)`
 * 无条件转发；服务端 `ShizukuService.R(...)` 直接构造并启动
 * `moe.shizuku.manager.authorization.RequestPermissionActivity`，**不查已有授权**）——
 * 用户看到的就是一个毫无意义的「要允许 CUFiles 使用 Shizuku 吗？」弹窗。
 *
 * `explicit = false` 的那一档必须被上层当成「暂时无法判断」：
 * **等**，或者如实说「正在连接」，而不是把用户拽进授权流程。
 *
 * @property state 三态结论（供既有调用方与 UI 复用）。
 * @property explicit `true` = 服务端给出了明确答复；`false` = 这次查询没问出结果。
 * @property cause `explicit = false` 时的异常（仅用于日志，不展示给用户）。
 */
data class ShizukuPermissionDetail(
    val state: ShizukuPermission,
    val explicit: Boolean,
    val cause: Throwable? = null,
) {
    companion object {
        /** 服务端明确答复「已授权」。 */
        val Granted = ShizukuPermissionDetail(ShizukuPermission.Granted, explicit = true)

        /** 服务端明确答复「未授权」。 */
        val Denied = ShizukuPermissionDetail(ShizukuPermission.Denied, explicit = true)

        /** 暂时问不出来（binder 还在路上，且仍在宽限窗口内）。 */
        val Pending = ShizukuPermissionDetail(ShizukuPermission.Pending, explicit = false)

        /**
         * binder 已到、但 `attachApplication` 往返还没完成（见
         * [com.cufiles.data.ShizukuBinderBridge.isAttachPending]）。
         *
         * 这个状态下 `checkSelfPermission()` 会**假报 DENIED**（服务端 client 记录还没建立），
         * 而那个 DENIED 和「用户真的撤销了授权」在取值上完全一样。因此必须单独一档，
         * 让上层「等」而不是把用户拽去重新授权。
         *
         * `explicit = false` 是关键：它保证 [com.cufiles.core.ShizukuGrantPolicy.nextStep]
         * 走 `Await` 分支（**绝不弹授权窗**），也保证 `ShizukuGrantStep.Granted` 不会
         * 被这条假 DENIED 否掉。
         */
        val Attaching = ShizukuPermissionDetail(ShizukuPermission.Denied, explicit = false)

        /** 暂时问不出来（binder 不在 / 查询抛异常，窗口已过）。 */
        fun unknown(cause: Throwable? = null): ShizukuPermissionDetail =
            ShizukuPermissionDetail(ShizukuPermission.Denied, explicit = false, cause = cause)
    }
}

/**
 * Shizuku 通道。
 *
 * 命令**不是**本地执行，而是交给 Shizuku server（用户用 adb 或 root 拉起的进程）
 * 执行，结果通过 `ParcelFileDescriptor` 回传。因此它能在**没有 root** 的设备上
 * 拿到 adb 级权限。
 *
 * 为什么用 [IShizukuService] 而不是 `Shizuku.newProcess(...)`：后者在 API 13.1.5
 * 里是 `private`（官方只对自家 user service 开放）。而 `aidl` 构件里的
 * `IShizukuService` / `IRemoteProcess` 是**公开**接口，属于官方 AIDL 契约，
 * 不是猜协议 —— 与 `Shizuku.getBinder()` + `Stub.asInterface` 组合即可。
 */
class ShizukuShellTransport : ShellTransport {

    override val method: GrantMethod = GrantMethod.SHIZUKU

    override val describe: String get() = "Shizuku"

    /**
     * 连续多少次「binder 在拿到之后、用之前断开」才判定为通道故障。
     *
     * 为什么要有重试：`Shizuku.pingBinder()` 与真正 `newProcess` 之间有一段时间窗。
     * Shizuku 服务被系统回收 / 用户主动重启的瞬间，`pingBinder` 可能返回 true 而
     * 紧接着的 `newProcess` 抛 `DeadObjectException`（属于 `RemoteException`）。
     * 这个窗口极短、且**下一次会自愈**（`Shizuku.getBinder()` 会在服务重新起来后
     * 由 provider 重新投递 binder）。不重试的话，用户看到的就是「小概率报错」：
     * 同一台设备、同一个目录，重进一次就好了。
     *
     * 取 1 次重试：足够覆盖「刚好卡在重启窗口内」，又不会把真正的授权失效
     * （`SecurityException`，**不**重试）拖成两倍延迟。
     */
    private companion object {
        const val BINDER_RECONNECT_ATTEMPTS = 2

        /**
         * 单次命令在「binder 可能还在路上」时最多等多久。
         *
         * 不再用 [ShizukuBinderBridge.GRACE_WINDOW_MS]（3 秒）：那会让
         * 「服务真的没跑」的每一次读取都白等 3 秒，再乘上仓库层与界面层的重试
         * 就是几十秒的「正在刷新」（实测踩到）。投递实测 ~4ms，600ms 已是
         * 两个数量级的余量；等不到就交给仓库层的**短**预算重试。
         */
        const val ATTEMPT_WAIT_MS = 600L
    }

    override suspend fun exec(command: String, timeoutMs: Long): ShellResult =
        withContext(Dispatchers.IO) {
            // ── newProcess 前的**权限守卫**（用户反馈 ②，截图 002.jpg）
            //
            // 用户看到的原文：
            //   读取目录失败：Shizuku: Shizuku 拒绝执行命令：Permission Denial:
            //   newProcess from pid=27622 requires permission
            //
            // 那句话是 Shizuku **服务端**抛的。13.5.4 `classes.dex` 里
            // `rikka.shizuku.server.c.J(String)`：
            //
            // ```java
            // void J(String op) {                       // requirePermission(op)
            //     int uid = Binder.getCallingUid(), pid = Binder.getCallingPid();
            //     if (uid == Process.myUid()) return;   // 服务自己调自己，放行
            //     zc client = yc.c(uid, pid);           // 查 client 记录
            //     if (!I(op, uid, pid, client)) {       // 校验不通过
            //         String msg = client != null && client.f ? "<silent>" :
            //             "Permission Denial: " + op + " from pid=" + pid + " requires permission";
            //         if (client == null || !client.f) throw new SecurityException(msg);
            //     }
            // }
            // ```
            //
            // 它由 `newProcess`（server `c.p(...)`）第一句调用。也就是说：
            // **binder 是通的、服务是活的，只是本应用没被授权**。
            //
            // 旧代码没有这道守卫，直接把注定被拒的调用发出去，于是：
            // - 用户看到的是一句英文的 binder 异常，而不是「去授权」的指引；
            // - 它被 `ShellFileRepository` 翻译成 `IoFailure`，UI 显示成
            //   「读取目录失败：…」——**把授权问题伪装成了 I/O 失败**。
            //
            // 现在先在本地拦一次：一次本地 binder 往返，比一次注定失败的
            // 远端调用便宜，而且能给出**能行动**的原因。
            //
            // **0.9.0**：这里区分「正在连接」与「未授权」。旧写法只有
            // `if (!hasPermission())` 一条分支，于是冷启动最初几毫秒（binder
            // 还在路上）也会报「尚未授权本应用：请在授权页点授权」——
            // 用户照着做就是「每次都授权」。现在 Pending 单独给一句话，
            // 并且**先等一下** binder：实测投递只要 4ms，等一次非常划算。
            when (val permission = permissionSettled()) {
                ShizukuPermission.Granted -> Unit
                ShizukuPermission.Pending -> {
                    // 给 binder 一点时间，**但只在值得等的时候**。
                    //
                    // ## 为什么必须加上「只在值得等时等」（实测踩到，本轮自修）
                    //
                    // 旧写法无条件 `awaitBinder()`（预算 = 宽限窗口 3 秒）。服务真的
                    // 没跑时，**每一次**读取都要白等 3 秒；仓库层重试 3 次 ⇒ 每次
                    // 读取 ~9 秒，界面级再重试 5 次 ⇒ 用户盯着「正在刷新」几十秒。
                    // 这比原来那句「未授权」更糟：原来至少是**立刻**给出结论。
                    //
                    // 判据用 `isPending()`：它表示「binder 可能还在投递路上」。
                    // 窗口已过（服务确实没跑）⇒ 不等，立刻抛可重试的 NotReady，
                    // 让仓库层用**短**预算重试，界面在 ~500ms 内稳定到「正在连接」。
                    // ⚠️ 拆成三步，**绝不能用 `!worth` 短路成「已到达」**。
                    //
                    // 我自己在这里踩过一次，代价是把用户那句「读取目录失败：未授权」
                    // 原样复现到了自己的验收截图上（见
                    // docs/t1-shizuku-robust/03-FI-settled-connecting.png 的失败版）：
                    // 写成 `arrived = !worthWaiting || awaitBinder()` 之后，
                    // 「不值得等」（= 服务确实没跑）会让 `arrived` 直接为 true，
                    // 于是紧接着那句 `permissionSettled() != Granted` 就把
                    // 「连不上」翻译成了「未授权」。
                    //
                    // 正确口径：**值不值得等**只决定「要不要等」，与「到没到」无关。
                    val worthWaiting = ShizukuBinderBridge.isPending() ||
                        ShizukuBinderBridge.isAttachPending()
                    if (worthWaiting) {
                        // 等一次（预算 600ms）。等到了就重新问授权。
                        val arrived = ShizukuBinderBridge.awaitBinder(ATTEMPT_WAIT_MS)
                        if (arrived && permissionSettled() == ShizukuPermission.Granted) {
                            // binder 到了且确认已授权：放行。
                        } else {
                            throw ChannelNotReadyException(
                                "Shizuku 服务正在连接中，请稍候片刻（若持续如此，请确认 Shizuku 服务已启动）",
                            )
                        }
                    } else {
                        // 宽限窗口已过、binder 确实不在 = **服务没跑**。
                        // 这是「通道没就绪」，不是「没授权」——用户要做的是启动服务/等待，
                        // 而不是去点一个已经有效的授权。✗ 绝不能报「未授权」。
                        PrivilegeLog.warn(
                            "Shizuku",
                            "binder 未到达且窗口已过（服务未运行），命令暂缓执行：" +
                                summarizeCommand(command),
                        )
                        throw ChannelNotReadyException(
                            "Shizuku 服务正在连接中，请稍候片刻（若持续如此，请确认 Shizuku 服务已启动）",
                        )
                    }
                }

                ShizukuPermission.Denied -> {
                    // 能走到这里的 DENIED 都经过了 `permissionSettled()` 的抹平：
                    // 它已把「binder 已到但 attach 未完成」那一档折成 Pending（并等待），
                    // 因此这是**确定**的未授权 —— 用户确实要去 Shizuku 里点允许。
                    //
                    // 这里**不再**加启发式兜底：把「确定未授权」说成「正在连接」会让
                    // 用户一直等一个永远不会到的结果，比如实说更糟。
                    PrivilegeLog.warn(
                        "Shizuku",
                        "newProcess 前守卫拦截：未授权，命令=${summarizeCommand(command)}",
                    )
                    throw ShellException(
                        "Shizuku 尚未授权本应用：请在「授权方式」页点 Shizuku 的「授权」并允许",
                    )
                }
            }

            var lastBinderError: Throwable? = null
            var attempt = 0
            while (attempt < BINDER_RECONNECT_ATTEMPTS) {
                attempt++
                val service = service()
                val process = try {
                    service.newProcess(
                        arrayOf("sh", "-c", Quoting.mergeStderr(command)),
                        null,
                        "/",
                    )
                } catch (e: SecurityException) {
                    // 授权被拒：重试没有意义，如实报（用户要去 Shizuku 里点允许）。
                    //
                    // **注意这里会同时覆盖两种情形**，而它们对用户的意义不同：
                    // - 真没授权（守卫那次 checkSelfPermission 之后被撤销了）；
                    // - 已授权但服务端的 client 记录还没 attach（`zc == null`）。
                    // 后者是**瞬时**的：binder 投递与 attachApplication 之间有那么一瞬。
                    // 两种情况都给同一句可行动的文案，因为用户动作相同（重试 / 去授权），
                    // 而区分它们需要读服务端私有状态 —— 我们拿不到。
                    PrivilegeLog.warn(
                        "Shizuku",
                        "newProcess 被拒绝（权限/授权问题），命令=${summarizeCommand(command)}",
                        e,
                    )
                    throw ShellException(describeSecurityDenial(e))
                } catch (e: Exception) {
                    // RemoteException / DeadObjectException / IllegalStateException
                    // （`binder haven't been received`）都落在这里：binder 在拿到之后断开了。
                    lastBinderError = e
                    PrivilegeLog.warn(
                        "Shizuku",
                        "newProcess 失败（第 $attempt/$BINDER_RECONNECT_ATTEMPTS 次），命令=${
                            summarizeCommand(command)
                        }",
                        e,
                    )
                    if (attempt < BINDER_RECONNECT_ATTEMPTS) continue
                    throw ShellException("Shizuku 拒绝执行命令：${e.message ?: e::class.java.simpleName}")
                }
                try {
                    // 1.7.2：把"调用方已取消"传下去 —— 统计的硬超时现在是 180s，
                    // 用户滚走时必须能真的杀掉远端 `find`（见 `RemoteExit.WAIT_SLICE_MS`）。
                    return@withContext readRemoteProcess(process, timeoutMs, cancelledCheck())
                } catch (e: ShellException) {
                    // 读/等阶段的失败**不重试**：命令可能已经产生了副作用（mkdir/touch），
                    // 重放一次会在「命令其实成功了、只是取退出码失败」时把结果搞错。
                    // 这里只补日志，原来的分类信息（超时 / 进程消失）原样上抛。
                    PrivilegeLog.warn(
                        "Shizuku",
                        "命令执行失败，命令=${summarizeCommand(command)}",
                        e,
                    )
                    throw e
                }
            }
            throw ShellException(
                "Shizuku 通道不可用：${lastBinderError?.message ?: "binder 反复断开"}",
            )
        }

    /**
     * 拿到可用的 binder；不可用时抛 [ShellException]（附带具体原因）。
     *
     * **0.9.0**：binder 不在时先等一个宽限窗口（[ShizukuBinderBridge.awaitBinder]），
     * 再决定报什么。原因见 [permission]：binder 是服务异步反投过来的，
     * 冷启动时它可能还在路上（实测 ~4ms）。旧写法直接抛「服务未运行」，
     * 而那既不是事实、也把用户引向「重启 Shizuku」这个无用动作。
     *
     * 区分两种失败，因为它们对用户的意义不同：
     * - 窗口内没等到 → 「正在连接」（**暂时**，等一下就好）；
     * - 窗口过了还没到 → 「服务未运行」（**持久**，要用户去启动服务）。
     */
    suspend fun service(): IShizukuService {
        if (!Shizuku.pingBinder() && ShizukuBinderBridge.isPending()) {
            // 还在启动竞速窗口内：先等，别急着下结论。
            // 用**有界**的单次预算（不是整个宽限窗口）：服务真的没跑时，
            // 白等 3 秒会让界面级重试叠加成几十秒的「正在刷新」（实测踩到）。
            ShizukuBinderBridge.awaitBinder(ATTEMPT_WAIT_MS)
        }
        // binder 已到、但 attach 未完成时，`getBinder()` 返回的 binder 虽然 ping 得通，
        // 拿它 `newProcess` 会被服务端以「client 记录不存在」拒绝（SecurityException）。
        // 那次拒绝的文案与「真没授权」完全一样，会把用户引向一个多余的重新授权 ——
        // 因此这里先等 attach 走完（有上限），而不是先去撞一次注定被拒的调用。
        if (ShizukuBinderBridge.isAttachPending()) {
            val attached = ShizukuBinderBridge.awaitAttach(ATTEMPT_WAIT_MS)
            PrivilegeLog.debug("Shizuku", "service() 等待 attachApplication：完成=${attached}")
        }
        if (!Shizuku.pingBinder()) {
            val pending = ShizukuBinderBridge.isPending()
            PrivilegeLog.warn(
                "Shizuku",
                "pingBinder 失败：${if (pending) "仍在连接中（窗口内）" else "服务未运行或 binder 未投递"}",
            )
            throw ShellException(
                if (pending) {
                    "Shizuku 服务正在连接中，请稍候片刻"
                } else {
                    "Shizuku 服务未运行（binder 无法连接）"
                },
            )
        }
        val binder = Shizuku.getBinder() ?: run {
            PrivilegeLog.warn("Shizuku", "pingBinder 通过但 getBinder 为空（binder 刚断开）")
            throw ShellException("Shizuku binder 为空")
        }
        if (!binder.pingBinder()) {
            PrivilegeLog.warn("Shizuku", "binder.pingBinder 失败：binder 已断开")
            throw ShellException("Shizuku binder 已断开")
        }
        return IShizukuService.Stub.asInterface(binder)
            ?: run {
                PrivilegeLog.warn("Shizuku", "Stub.asInterface 返回 null：接口不可用")
                throw ShellException("Shizuku 服务接口不可用")
            }
    }

    /**
     * 当前是否已拿到 Shizuku 授权。
     *
     * 直接问 SDK：`Shizuku.checkSelfPermission()`（字节码是
     * `permissionGranted ? PERMISSION_GRANTED
     *   : (permissionGranted = requireService().checkSelfPermission())`）。
     *
     * 与服务端的对应关系（13.5.4）：`ShizukuService.V()` →
     * `checkCallingPermission("moe.shizuku.manager.permission.API_V23", pid, uid)`，
     * 也就是这道检查与服务端 `requirePermission()` 检查的是**同一件事**
     * （本应用是否被授予 Shizuku 的 API 权限）。因此它作为 `newProcess` 的前置守卫
     * 是可靠的；不通过时那次远端调用必然被拒，本地拦下只是省掉一次注定失败的往返。
     *
     * ## 异常为什么不再一律折成 `false`（0.9.0）
     *
     * 旧写法是 `catch { false }`。那在**binder 还没投递到本进程**时会说谎：
     * `checkSelfPermission()` 走 `requireService()`，而 `requireService()` 在
     * `service == null` 时抛 `IllegalStateException("binder haven't been received")`
     * （已反编译 api-13.1.5 确认）。这条路径在**每一次冷启动的最初几毫秒**都会走到 ——
     * Shizuku 的 binder 是服务通过 provider **异步反投**过来的，实测约 4ms
     * （见 [ShizukuBinderBridge] 的类注释）。
     *
     * 于是「已授权的用户冷启动」与「真没授权的用户」拿到了**同一个** `false`，
     * UI 只能显示「未授权」，用户于是去点授权 —— 这就是他说的「每次都要授权」。
     *
     * 现在把三种情形分开（见 [ShizukuPermission]）：
     *
     * | 情形 | 判据 | 用户该做什么 |
     * |---|---|---|
     * | [ShizukuPermission.Granted] | `checkSelfPermission() == GRANTED` | 什么都不用做 |
     * | [ShizukuPermission.Pending] | binder 还没到，且仍在宽限窗口内 | 等（显示「正在连接服务」） |
     * | [ShizukuPermission.Denied] | binder 到了但没授权 / 窗口已过 | 去授权 |
     *
     * **仍然保守**：只有「还没到」这一种情况给 Pending，窗口一过就落回 Denied。
     * 绝不会因为连不上就假装已授权（那会放行一次注定被拒的调用）。
     *
     * ## 1.0.0：区分「明确拒绝」与「问不出来」（用户反馈 ①）
     *
     * 三态里 `Denied` 仍然是**两个事实的合流点**：服务端明确答「没授权」，与
     * 「这次查询根本没问出结果」。授权流程对它们的处置必须不同 —— 前者该弹窗，
     * 后者**绝不能**弹窗（用户明明已授权，弹出来的窗毫无意义）。
     * 需要这个区分时用 [permissionDetail]；本函数保持原签名与语义（三态），
     * 避免破坏既有调用方与测试。
     */
    fun permission(): ShizukuPermission = permissionDetail().state

    /**
     * [permission] 的**带因**版本：三态 + 「这个结论是不是服务端明确答复的」。
     *
     * 判据与 [permission] **完全同源**（同一段 `checkSelfPermission` 调用），
     * 唯一差别是异常分支不再把「问不出来」伪装成「明确未授权」。
     * 两处**不会**分叉成两个真值源 —— [permission] 就是本函数取 `.state`。
     */
    fun permissionDetail(): ShizukuPermissionDetail = try {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            ShizukuPermissionDetail.Granted
        } else {
            // 走到这里说明 binder 通了、SDK 也答了。**但**：SDK 的
            // `checkSelfPermission()` 有两条互相冲突的语义，必须分开
            // —— 否则「重开应用显示未授权」（用户反馈 ⑨）会原样复现。
            //
            // 字节码（api-13.1.5，`javap -c rikka.shizuku.Shizuku`）：
            //
            // ```
            // 0: getstatic permissionGranted        // 缓存
            // 3: ifeq 8                             // 未命中缓存
            // 8: requireService()                   // ⚠ binder 在就**不**抛
            // 11: IShizukuService.checkSelfPermission()
            // 16: putstatic permissionGranted       // ← 把这次结果**永久缓存**
            // 28-39: PERMISSION_DENIED / PERMISSION_GRANTED
            // ```
            //
            // 服务端在「本进程的 client 记录还没 attach」时（`onBinderReceived` 里
            // `binder` 已赋值、`attachApplicationV13` 那趟同步往返尚未返回）
            // **不抛异常、直接返回 false**。客户端于是拿到 `PERMISSION_DENIED`，
            // 并把它写进 `permissionGranted` 缓存 —— 之后连 `checkSelfPermission()`
            // 都会一直返回 DENIED，直到进程重启或用户重新授权。这就是那句
            // 「明明授权了，重开却说未授权」的**真实机制**。
            //
            // 因此：**binder 已到但 attach 未完成时，这个 DENIED 不可信**。
            // 判据由 [ShizukuBinderBridge.isAttachPending] 给出（sticky 回调未触发
            // ⟺ attach 未完成，这在字节码上是等价的，不是启发式）。
            if (ShizukuBinderBridge.isAttachPending()) {
                PrivilegeLog.warn(
                    "Shizuku",
                    "checkSelfPermission 返回 DENIED，但 attachApplication 尚未完成" +
                        "（binder 已到、client 记录未建立）—— 该 DENIED 不可信，判为未知",
                )
                ShizukuPermissionDetail.Attaching
            } else {
                ShizukuPermissionDetail.Denied
            }
        }
    } catch (e: Throwable) {
        // 关键区分：异常到底是「binder 还没到」还是「别的什么坏了」。
        //
        // 只有「还没有 binder」才可能是**暂时**的。用 Shizuku.pingBinder() 作为
        // 二判：它为 false 就说明 binder 确实不在（而不是在、只是查询失败）。
        val binderMissing = !runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        if (binderMissing && ShizukuBinderBridge.isPending()) {
            // 启动竞速窗口内：如实说「正在连接」，不要谎称「未授权」。
            PrivilegeLog.debug(
                "Shizuku",
                "checkSelfPermission 时 binder 尚未到达（仍在宽限窗口内），判为 Pending",
            )
            ShizukuPermissionDetail.Pending
        } else {
            // **1.0.0**：这里**不再**把它说成「明确未授权」。
            //
            // 两件事都会落到这里：
            // - binder 刚断开（服务被回收 / 用户停掉 Shizuku）；
            // - binder 在，但服务端 client 记录还没 attach（`zc == null`），
            //   于是 `checkSelfPermission` 抛 `SecurityException`。
            // 后者尤其危险：`attachApplication` 与 `checkSelfPermission` 之间存在
            // 一个极短窗口，此时**授权是有效的**，只是还没被登记。把这种瞬时状态
            // 当成「没授权」去弹窗，正是用户反馈 ① 的成因。
            //
            // 上层（`ShizukuGrantStrategy.requestGrant`）会按 `explicit = false`
            // 走「等一次 / 如实说连接中」的分支，而不是弹授权窗。
            PrivilegeLog.warn(
                "Shizuku",
                "checkSelfPermission 抛异常（结论未知，不能当作「未授权」）",
                e,
            )
            ShizukuPermissionDetail.unknown(e)
        }
    }

    /** [hasPermission] 的布尔口径：只有**明确已授权**才算 true。 */
    fun hasPermission(): Boolean = permission() == ShizukuPermission.Granted

    /**
     * **等 attach 走完再回答**的授权判定 —— 命令路径必须用它，不能用 [permission]。
     *
     * ## 为什么命令路径不能直接信 `permission()`
     *
     * 用户反馈 ⑨ 的原话是「Shizuku 授权后重新打开应用显示读取目录失败，未授权」。
     * 界面显示这句的链路是：
     *
     * ```
     * ShellFileRepository.list → transport.exec → 守卫 → permission()
     *   → checkSelfPermission() 假报 DENIED（attach 未完成，见 permissionDetail）
     *   → 守卫抛 ShellException("Shizuku 尚未授权本应用…")
     *   → 仓库翻成 IoFailure("Shizuku：…")
     *   → 界面：「读取目录失败：Shizuku 尚未授权本应用…」
     * ```
     *
     * 也就是说**一次握手时序**直接变成了用户可见的「未授权」。
     * 这一档必须被「等」掉，而不是被如实展示 —— 因为它是**假**的：
     * 授权在服务端一直有效，只是本进程还没来得及登记。
     *
     * ## 策略（有上限，绝不死等）
     *
     * 1. 先问一次；拿到明确的 Granted / Denied **且不在 attach 窗口内**，直接返回；
     * 2. 处于 attach 窗口（binder 已到、sticky 未触发）→ 等 [ShizukuBinderBridge.awaitAttach]；
     * 3. 等到了再问一次；仍问不出来就返回 Pending（= 「正在连接」，交给仓库层重试）。
     *
     * 语义与 [permission] **完全同源**（都走 `permissionDetail`），不是第二个真值源。
     */
    suspend fun permissionSettled(): ShizukuPermission {
        val first = permissionDetail()
        // `Attaching` 是唯一需要等的档：binder 在、但客户端记录没建好。
        if (first.state != ShizukuPermission.Denied || first.explicit) return first.state
        // ⚠️ 只有**真的**处在 attach 窗口里才值得等。
        //
        // 若 binder 根本不在（服务没跑），`isAttachPending()` 为 false —— 此时等 2 秒
        // 毫无意义，只会让每一次读取都白等（实测：仓库层 3 次重试 × 2 秒 = 6 秒，
        // 叠加界面级重试就是几十秒的「正在刷新」，比报错更糟）。
        // 这一条是「有界」真正成立的前提。
        if (!ShizukuBinderBridge.isAttachPending()) return ShizukuPermission.Pending
        if (!ShizukuBinderBridge.awaitAttach()) {
            PrivilegeLog.warn("Shizuku", "等待 attachApplication 超时，授权结论仍未知")
            return ShizukuPermission.Pending
        }
        val settled = permissionDetail()
        PrivilegeLog.debug(
            "Shizuku",
            "attach 完成后复问授权：state=${settled.state} explicit=${settled.explicit}",
        )
        // `explicit=false` ⇒ 结论未知 ⇒ 报 Pending（仓库层重试），**绝不**报 Denied。
        return if (settled.explicit) settled.state else ShizukuPermission.Pending
    }

    /**
     * 把服务端的 `SecurityException` 翻译成**用户能行动**的一句话。
     *
     * 服务端原文（`rikka.shizuku.server.c.J`）是
     * `"Permission Denial: newProcess from pid=<pid> requires permission"`。它是给
     * 开发者看的 binder 异常，直接摆到文件管理器的错误条上（截图 002.jpg）有三个问题：
     *
     * 1. 英文、且带一个对用户毫无意义的 pid；
     * 2. 没说要做什么 —— 用户不知道这是「没授权」还是「Shizuku 坏了」；
     * 3. 被仓库层归到 I/O 失败后，界面写的是「**读取目录失败**」，
     *    把授权问题伪装成磁盘问题，用户会去怀疑文件系统。
     *
     * 因此这里**不**透传原文（只写进日志），而是给一句指明动作的话。
     * 原始文本仍保留在 [PrivilegeLog] 里，`adb logcat -s CUFilesPrivilege:W` 可查。
     */
    private fun describeSecurityDenial(e: SecurityException): String {
        val raw = e.message ?: ""
        // 服务端明确说「requires permission」时，就是授权问题（我们的守卫通常已经拦住了，
        // 走到这里意味着守卫通过之后权限又变了 —— 例如用户在 Shizuku 里撤销）。
        return if (raw.contains("requires permission", ignoreCase = true) ||
            raw.contains("permission denial", ignoreCase = true)
        ) {
            "Shizuku 尚未授权本应用：请在「授权方式」页点 Shizuku 的「授权」并允许"
        } else {
            "Shizuku 拒绝执行命令：$raw"
        }
    }

    /** 把远端进程的 stdout 读干并等退出，语义与本地 [Process] 一致。 */
    private fun readRemoteProcess(
        process: moe.shizuku.server.IRemoteProcess,
        timeoutMs: Long,
        cancelled: () -> Boolean = { false },
    ): ShellResult = RemoteCommand.run(
        handle = ShizukuRemoteHandle(process),
        timeoutMs = timeoutMs,
        cancelled = cancelled,
        // AutoCloseInputStream 会在读完/关闭时把 ParcelFileDescriptor 一起关掉，
        // 否则每跑一条命令就泄漏一个 fd。
        openStream = {
            ParcelFileDescriptor.AutoCloseInputStream(
                process.inputStream,
            )
        },
    )
}

/**
 * Dhizuku 通道。
 *
 * Dhizuku 自己是 **Device Owner**，把「以系统身份执行命令」的能力借给已授权的应用。
 * 与 Shizuku 的区别：Shizuku 拿到的是 **adb(uid 2000)** 或 root 权限，
 * Dhizuku 拿到的是 **Device Owner 应用**的权限 —— 能做的事更多（改设备策略），
 * 但**前提是设备上 Dhizuku 已被设为 Device Owner**（会清数据）。
 *
 * Dhizuku 的 `newProcess` 在 2.8.0 里是 **public**，不需要反射。
 */
class DhizukuShellTransport : ShellTransport {

    override val method: GrantMethod = GrantMethod.DHIZUKU

    override val describe: String get() = "Dhizuku"

    override suspend fun exec(command: String, timeoutMs: Long): ShellResult =
        withContext(Dispatchers.IO) {
            // 把「不可用」与「未授权」拆成两句话：
            //
            // 旧写法合成一句「Dhizuku 未初始化或未授权」，对用户没有指导价值 ——
            // 这两种情况要做的事完全不同（前者要把 Dhizuku 设成 Device Owner，
            // 后者只要在 Dhizuku App 里点允许）。用户反馈「Dhizuku 仍无法使用」时，
            // 这一句就是他唯一能拿到的线索，必须准确。
            val available = try {
                Dhizuku.isAvailable()
            } catch (e: Throwable) {
                PrivilegeLog.warn("Dhizuku", "isAvailable 抛异常", e)
                false
            }
            if (!available) {
                PrivilegeLog.warn("Dhizuku", "通道不可用：Dhizuku.init() 失败（未安装 / 非设备所有者）")
                throw ShellException(
                    "Dhizuku 不可用：未安装 Dhizuku，或 Dhizuku 不是设备所有者（Device Owner）",
                )
            }
            val granted = try {
                Dhizuku.isPermissionGranted()
            } catch (e: Throwable) {
                PrivilegeLog.warn("Dhizuku", "isPermissionGranted 抛异常", e)
                false
            }
            if (!granted) {
                PrivilegeLog.warn("Dhizuku", "通道未授权：本应用未在 Dhizuku 中获得 API 权限")
                throw ShellException("Dhizuku 未授权本应用（请到授权页点「授权」并在 Dhizuku 弹窗中允许）")
            }
            val process: DhizukuRemoteProcess = try {
                Dhizuku.newProcess(
                    arrayOf("sh", "-c", Quoting.mergeStderr(command)),
                    null,
                    File("/"),
                )
            } catch (e: Throwable) {
                // 2.8.0 的 `newProcess` 在 binder 抛 RemoteException 时包成
                // RuntimeException（见 javap：`new RuntimeException(RemoteException)`），
                // 在服务端拒绝授权时是 SecurityException。两类都要如实记录。
                PrivilegeLog.warn(
                    "Dhizuku",
                    "newProcess 失败，命令=${summarizeCommand(command)}",
                    e,
                )
                throw ShellException("Dhizuku 拒绝执行命令：${e.message ?: e::class.java.simpleName}")
            } ?: run {
                PrivilegeLog.warn("Dhizuku", "newProcess 返回 null，命令=${summarizeCommand(command)}")
                throw ShellException("Dhizuku 未返回进程")
            }

            // 等待与取退出码统一走 [RemoteCommand] / [RemoteExit]。
            //
            // 这里**不能**沿用旧写法：
            //     val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            //     ...
            //     reader.join(1_000)
            //     ShellResult(process.exitValue(), output)
            // 因为 Dhizuku 的 `DhizukuRemoteProcess.waitFor(long, TimeUnit)`
            // 在 binder 已死（`RemoteException`）时**直接返回 true**，
            // 在 remote 为 null 时也返回 true —— 两种情况下进程都没退出，
            // 紧跟其后的 `exitValue()` 立刻抛 `process hasn't exited`，
            // 就是用户看到的那句报错。
            try {
                RemoteCommand.run(
                    handle = DhizukuRemoteHandle(process),
                    timeoutMs = timeoutMs,
                    // 与 Shizuku / Root 同：调用方取消时杀掉远端命令（1.7.2）。
                    cancelled = cancelledCheck(),
                    openStream = { process.inputStream },
                )
            } catch (e: ShellException) {
                // 与 Shizuku 一致：读/等阶段的失败只补日志，不改变分类、不重放命令。
                PrivilegeLog.warn(
                    "Dhizuku",
                    "命令执行失败，命令=${summarizeCommand(command)}",
                    e,
                )
                throw e
            }
        }
}

/**
 * 本协程**是否还活着**的检查器，供 [RemoteCommand.run] 在每个 100ms 时间片回来时
 * 问一次（1.7.2）。
 *
 * ## 为什么是 `suspend`
 *
 * `currentCoroutineContext()` 只能在协程体内读。三条通道的 `exec` 都在
 * `withContext(Dispatchers.IO)` 里，所以这个函数在**调用点**（协程体内）求值一次、
 * 捕获住 `Job`，再把一个**普通 lambda** 传给阻塞式的 [RemoteCommand.run] ——
 * 后者跑在 IO 线程上，不能碰协程 API，但读一个 `Job.isActive` 是线程安全的。
 *
 * ## 为什么必须有它
 *
 * 树统计的硬超时 1.7.2 从 6s 提到 180s（时间预算取消，见
 * `TreeCommands.DEFAULT_TIMEOUT_SECONDS`）。没有这条检查的话，"用户滚走 →
 * 行的协程被取消"只会让**调用方**不再等结果，而远端/本地的 `find` 仍会跑满三分钟。
 * 每次滚动都留下一个这样的进程，正是用户说的"吃性能"。
 */
internal fun cancelledProbeOf(job: kotlinx.coroutines.Job?): () -> Boolean =
    { job?.isActive == false }

private suspend fun cancelledCheck(): () -> Boolean =
    cancelledProbeOf(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
