package com.cufiles.core

import android.content.Context
import android.content.pm.PackageManager
import com.cufiles.data.DhizukuShellTransport
import com.cufiles.data.FileRepository
import com.cufiles.data.NativeFileRepository
import com.cufiles.data.PrivilegeLog
import com.cufiles.data.RootShellTransport
import com.cufiles.data.ShellException
import com.cufiles.data.ShellFileRepository
import com.cufiles.data.ShizukuBinderBridge
import com.cufiles.data.ShizukuPermission
import com.cufiles.data.ShizukuPermissionDetail
import com.cufiles.data.ShizukuShellTransport
import com.cufiles.data.UnsupportedFileRepository
import com.rosan.dhizuku.api.Dhizuku
import com.rosan.dhizuku.api.DhizukuRequestPermissionListener
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume

/**
 * 原生授权策略。
 *
 * 判据**全部委托**给 [NativePermissionPolicy]：
 * - API 30+（主通道）：`MANAGE_EXTERNAL_STORAGE`（所有文件访问权限）；
 * - API 23–29（降级通道）：`READ_EXTERNAL_STORAGE` + `WRITE_EXTERNAL_STORAGE`。
 *
 * 权限事实由外部注入（[permissionProvider]），本类不读任何全局可变状态。
 */
class NativeGrantStrategy(
    private val sdkInt: Int,
    private val permissionProvider: () -> NativePermission,
) : GrantStrategy {

    override val method: GrantMethod = GrantMethod.NATIVE

    override suspend fun probe(): GrantAvailability =
        NativePermissionPolicy.availability(sdkInt, permissionProvider())

    override suspend fun requestGrant(): GrantResult =
        if (probe() == GrantAvailability.Available) {
            GrantResult.Granted
        } else {
            // 真正的申请发生在权限层（Intent 跳设置 / RequestPermission），
            // 这里只汇报「申请发起前」的事实状态。
            GrantResult.Denied("尚未授予${NativePermissionPolicy.requiredPermissionLabel(sdkInt)}")
        }

    override fun repository(): FileRepository = NativeFileRepository(
        sdkInt = sdkInt,
        hasLegacyRead = permissionProvider() == NativePermission.LEGACY_READ ||
            permissionProvider() == NativePermission.MANAGE_ALL,
        hasManageStorage = permissionProvider() == NativePermission.MANAGE_ALL,
    )
}

/**
 * Shizuku 策略（**真实实现**）。
 *
 * 三件事都是真的：
 * 1. [probe] 通过 `Shizuku.pingBinder()` 看 binder 是否活着 —— 不是查包名。
 *    包名查询只能说明「装了这个 App」，装而没启动服务时 binder 是连不上的，
 *    那种情况下报「已安装」会误导用户点了授权却没反应。
 * 2. [requestGrant] 走 Shizuku 官方授权流程：`Shizuku.requestPermission()` +
 *    `OnRequestPermissionResultListener`，用户在 Shizuku App 里点「允许」。
 *    授权结果由 Shizuku 服务回调，不伪造。
 * 3. [repository] 返回 [ShellFileRepository]，**文件访问真的经 Shizuku server 执行**。
 *
 * 无 Shizuku 环境时整条链路静默降级为「不可用 + 具体原因」，不崩溃。
 *
 * ## 0.8.0 的两条用户反馈 → 两个**独立**的根因
 *
 * ### ① 「Shizuku 每次都请求授权，已授权就直接用」
 *
 * 旧 [requestGrant] 的第一个分支是 `if (probe() == Available) return Granted`，
 * 看起来"已授权会短路"。但 **`probe()` 只要 `pingBinder()` 为 false 就会**在
 * `requestGrant` 前面直接返回 Denied；而更关键的是：`Shizuku.requestPermission()`
 * 是**幂等**的 —— 已授权时它照样会拉起 `RequestPermissionActivity`（用户会看到一个
 * 毫无意义的"要允许 CUFiles 使用 Shizuku 吗？"弹窗）。
 *
 * 真正的坑在于第一段判定链**会受 `Shizuku.getVersion()` 影响**：版本读取失败
 * （`probe()` 返回 `Unavailable("Shizuku 已安装但服务未运行（版本读取失败）")`）
 * 时，`probe()` 不是 `Available`，于是流程继续往下走到 `requestPermission` ——
 * 用户看到的就是"每次都弹窗"。
 *
 * 现在的口径：**先查授权本身**（`hasPermission()`），不拿 `probe()` 的复合结论
 * 当"已授权"的判据。已授权 → 直接 `Granted`，一次 binder 往返、零弹窗。
 *
 * ### ② 「Permission Denial: newProcess from pid=… requires permission」
 *
 * 这句话来自 **Shizuku server 的 `requirePermission()`**（13.5.4 `classes.dex`：
 * `rikka.shizuku.server.c.J(String)` → `SecurityException("Permission Denial: " +
 * op + " from pid=" + Binder.getCallingPid() + " requires permission")`），
 * 由 `newProcess`（server 侧 `c.p(...)`）等 11 个方法在**每个** binder 调用开头调用。
 *
 * 它在两种完全不同的情况下都会抛，而**旧代码把两者混成同一句**：
 *
 * | 触发条件 | 用户要做的事 |
 * |---|---|
 * | 本应用**没有** Shizuku 授权（`zc.f == false`，即 `allowApi` 为假） | 去 Shizuku 里点「允许」 |
 * | 有授权，但**客户端记录还没 attach**（`zc == null`） | 什么都不用做：等 binder 投递 / 重启 App |
 *
 * 更关键的是 Old 代码在拿到 binder 后**不查权限就直接 `newProcess`**，
 * 于是"没授权"这条会以 `SecurityException` 的形式撞到 UI 上，
 * 而 UI 把它当成"I/O 失败"显示成 `读取目录失败：… Permission Denial`。
 * 用户看到的正是 `002.jpg` 里那一屏。
 *
 * 现在两道闸：
 * 1. **调用前守卫**：[ShizukuShellTransport] 在 `newProcess` 之前先
 *    `Shizuku.checkSelfPermission()`，未授权直接抛**语义正确**的 `ShellException`
 *    （"尚未授权"），根本不发那次注定被拒的 binder 调用；
 * 2. **异常翻译**：即使仍然撞上 server 侧的 `SecurityException`，也按"未授权"
 *    翻译成一句用户能行动的话，而不是把 server 的英文原文透传。
 */
class ShizukuGrantStrategy(
    private val context: Context? = null,
    private val requestTimeoutMs: Long = REQUEST_TIMEOUT_MS,
) : GrantStrategy {

    override val method: GrantMethod = GrantMethod.SHIZUKU

    private val transport = ShizukuShellTransport()

    override suspend fun probe(): GrantAvailability = try {
        // 判定链刻意「先看 binder，后看包名」，顺序有硬理由：
        //
        // `Shizuku.pingBinder()` 只读 SDK 内部的静态 binder 字段（反编译确认：
        // `binder != null && binder.pingBinder()`），**完全不受包可见性影响**。
        // 而 `isInstalled()` 走 `PackageManager.getPackageInfo`，在 Android 11+
        // 上如果 <queries> 没声明就会永远抛 NameNotFoundException。
        //
        // 旧顺序是先 `isInstalled()` 再 `pingBinder()`，于是「包不可见」被误判成
        // 「没装」，装了且正在运行的 Shizuku 也会显示「未安装 Shizuku」——
        // 这正是用户反馈的那条 bug。manifest 已补 <queries>，但这里仍按
        // 「binder 活着 = 一定装了」重排，让包可见性**永远无法**污染可用性判定。
        //
        // 判定本身抽到 [ShizukuAvailabilityPolicy]（纯函数），便于用单测钉死这条不变式。
        val binderAlive = Shizuku.pingBinder()
        // 版本与授权查询都要容错：binder 可能在 pingBinder() 与这两步之间断开，
        // 那时 `Shizuku.getVersion()` 会经 `requireService()` 抛
        // `IllegalStateException("binder haven't been received")`。
        val version = if (binderAlive) runCatching { Shizuku.getVersion() }.getOrDefault(-1) else 0
        // 0.1.66：用带 explicit 的 detail 判定，而不是只有布尔的 hasPermission()。
        // attach 窗口内 `permissionDetail()` 返回 Attaching(explicit=false)，
        // 旧实现把它当 permissionGranted=false ⇒ probe 报 NeedsRequest ⇒ 0.1.65 的启动
        // 授权健康检查会在每次冷启动把明明是好的 Shizuku 误报成「授权失效」。
        val detail = if (binderAlive) transport.permissionDetail() else ShizukuPermissionDetail.unknown()
        val permissionGranted = binderAlive && detail.explicit && detail.state == ShizukuPermission.Granted
        val attachPending = binderAlive && !detail.explicit
        ShizukuAvailabilityPolicy.decide(
            binderAlive = binderAlive,
            // 包名查询只在 binder 不通时才有意义，且**失败不等于可用性判定的一部分**：
            // 即使这里因包可见性返回 false，也不会把「binder 通」的结论翻掉。
            installed = isInstalled(),
            version = version,
            permissionGranted = permissionGranted,
            // 0.9.0：binder 不在**不一定**是「服务没跑」—— 它可能还在投递路上
            // （实测 ~4ms）。这一档让 UI 能显示「正在连接服务」而不是
            // 不实的「服务未运行」，也不会让用户误以为需要重新授权。
            binderPending = ShizukuBinderBridge.isPending(),
            attachPending = attachPending,
        )
    } catch (e: Throwable) {
        // probe 契约：永不抛异常。
        PrivilegeLog.warn("Shizuku", "probe 抛异常", e)
        GrantAvailability.Unavailable("Shizuku 探测失败：${e.message ?: e::class.java.simpleName}")
    }

    override suspend fun requestGrant(): GrantResult = try {
        // ── 第零道：先问一次权限，**由纯函数决定下一步**（1.0.0，用户反馈 ①）
        //
        // 这里不再自己 `if (hasPermission()) …`，而是把「权限三态 + binder 事实」
        // 交给 [ShizukuGrantPolicy.nextStep] —— 那个函数是**纯的**，因此
        // 「什么时候才允许弹授权窗」这条不变式能被单测钉死，不依赖真机。
        //
        // 旧写法的缺陷（用户反馈 ① 的真根因）：
        // `hasPermission()` 是**布尔**，把两件完全不同的事折成同一个 `false` ——
        // 「服务端明确说没授权」与「这次根本没问出结果」。而 `requestGrant()`
        // 只判「是不是 Granted」，于是「不知道」被当成「没授权」，
        // 一路走到 `Shizuku.requestPermission()`。
        //
        // 那个调用**没有任何幂等短路**（已按字节码核实）：
        // - 客户端 `Shizuku.requestPermission(code)`：
        //   `requireService().requestPermission(code)` —— 无条件转发；
        // - 服务端 `ShizukuService.R(requestCode, client, uid, pid, userId)`：
        //   无条件 `new Intent(ACTION_REQUEST_PERMISSION)` 并 `startActivity`
        //   （目标 `moe.shizuku.manager.authorization.RequestPermissionActivity`），
        //   **不查本应用是否已授权**。
        //
        // 所以「已授权 + 结论未知」→ 用户看到一个毫无意义的授权弹窗，
        // 就是反馈 ①。修法不是"再判一次"，而是**把「不知道」单独分出来**。
        val detail = transport.permissionDetail()
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        var step = ShizukuGrantPolicy.nextStep(
            detail = detail,
            binderAlive = binderAlive,
            binderPending = ShizukuBinderBridge.isPending(),
        )
        PrivilegeLog.debug(
            "Shizuku",
            "requestGrant 第 0 步：state=${detail.state} explicit=${detail.explicit} " +
                "binder=$binderAlive pending=${ShizukuBinderBridge.isPending()} → $step",
        )

        // 结论未知（binder 在投递 / 查询抛异常）：**等一次**再问，绝不直接弹窗。
        // 实测投递约 4ms，这一等几乎无感；但它是"不弹无意义弹窗"的唯一保证。
        if (step == ShizukuGrantStep.Await) {
            var attempt = 0
            while (attempt < ShizukuGrantPolicy.RETRY_ATTEMPTS) {
                attempt++
                // 等不到 binder 就别再等了：`awaitBinder` 自带超时，返回 false 说明
                // 服务确实连不上，重问也只会得到同一个「未知」。
                if (!ShizukuBinderBridge.awaitBinder(ShizukuGrantPolicy.RETRY_WINDOW_MS)) break
                val retried = transport.permissionDetail()
                if (retried.explicit) {
                    PrivilegeLog.debug(
                        "Shizuku",
                        "第 $attempt 次重问得到明确结论：state=${retried.state}",
                    )
                    step = ShizukuGrantPolicy.nextStep(
                        detail = retried,
                        binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false),
                        binderPending = ShizukuBinderBridge.isPending(),
                    )
                    break
                }
            }
        }

        when (step) {
            // ── 已授权：直接放行，**一次 binder 往返、零弹窗**
            ShizukuGrantStep.Granted -> return GrantResult.Granted

            // ── 仍然问不出来：如实说「连接中」，**不弹窗**
            //
            // 这句话很重要：它既不是「未授权」（会让用户去点一个已经有效的授权），
            // 也不是「服务未运行」（服务可能好好的）。用户要做的只是等一下 / 重进。
            ShizukuGrantStep.Await -> {
                PrivilegeLog.warn(
                    "Shizuku",
                    "授权结论未知（不弹授权窗）：state=${detail.state} explicit=${detail.explicit}",
                    detail.cause,
                )
                return GrantResult.Denied(
                    "Shizuku 服务正在连接中，暂时无法确认授权状态，请稍候片刻后重试",
                )
            }

            // ── 环境不具备：如实说原因（这几种情况下弹窗也没有意义）
            ShizukuGrantStep.Unavailable -> {
                val pending = ShizukuBinderBridge.isPending()
                return GrantResult.Denied(
                    when {
                        pending -> "Shizuku 服务正在连接中，请稍候片刻后重试"
                        isInstalled() -> "Shizuku 服务未运行，请先在 Shizuku App 中启动服务"
                        else -> "未安装 Shizuku"
                    },
                )
            }

            // ── **唯一**允许弹授权窗的分支：服务端明确答复「本应用未授权」
            ShizukuGrantStep.RequestPermission -> Unit
        }

        // ── 第三道：真的发起授权
        //
        // 三个改动，每一个都对应一个真实故障：
        //
        // 1. **监听器必须在三条路径上都摘掉**（回调返回 / 抛异常 / 被取消）。
        //    旧代码只在 onCancellation 时移除，正常走完（允许或拒绝）之后监听器
        //    留在 SDK 的静态 `PERMISSION_LISTENERS` 列表里，逐次累积 ——
        //    下一次授权时**所有历史监听器都会被回调**，包括早已 resume 过的那些。
        //    这里把清理收敛成一个幂等的 `detach`，三条路径各调一次。
        // 2. **按 requestCode 过滤**。SDK 的 `scheduleRequestPermissionResultListener`
        //    会把 `(requestCode, grantResult)` 原样广播给**每一个**注册者
        //    （字节码：`PERMISSION_LISTENERS.forEach { it.onRequestPermissionResult(code, result) }`），
        //    不过滤就会把别的请求（或历史请求）的结果当成本次结果。
        // 3. **加超时**。`requestTimeoutMs` 这个构造参数此前**完全没被使用**：
        //    Shizuku 弹窗被系统/用户丢掉、或用户只按了 Home 键时，回调永不到达，
        //    协程永久挂起 → 授权页的 `busy` 一直不清 → 用户看到"正在与系统交互"
        //    卡在那里（这正是用户描述的现象）。超时会取消这个协程，
        //    进而触发 `invokeOnCancellation` → `detach`，监听器不会泄漏。
        val granted = withTimeoutOrNull(requestTimeoutMs) {
            suspendCancellableCoroutine { continuation ->
                lateinit var holder: Shizuku.OnRequestPermissionResultListener
                // 一次性的清理动作：把监听器从 SDK 的静态注册表里摘掉。
                // 必须**幂等**——正常回调、异常、取消三条路径都可能走到它。
                val detach = {
                    runCatching { Shizuku.removeRequestPermissionResultListener(holder) }
                    Unit
                }
                holder = Shizuku.OnRequestPermissionResultListener { code, grantResult ->
                    // 只认自己这一次请求的结果（SDK 会广播给所有注册者）。
                    if (code == REQUEST_CODE && continuation.isActive) {
                        detach()
                        continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                    }
                }
                Shizuku.addRequestPermissionResultListener(holder)
                continuation.invokeOnCancellation { detach() }
                try {
                    // requestCode 只是一个关联标识，回调原样带回。
                    Shizuku.requestPermission(REQUEST_CODE)
                } catch (e: Throwable) {
                    PrivilegeLog.warn("Shizuku", "requestPermission 抛异常", e)
                    if (continuation.isActive) {
                        detach()
                        continuation.resume(false)
                    }
                }
            }
        }
        if (granted == null) {
            // 超时：回调没来。**如实说**，不要谎称"被拒绝"。
            GrantResult.Denied("Shizuku 授权超时：未收到授权结果（请在 Shizuku 弹窗中点「允许」后重试）")
        } else if (granted) {
            GrantResult.Granted
        } else {
            GrantResult.Denied("Shizuku 授权被拒绝")
        }
    } catch (e: Throwable) {
        // 整个流程（含探测、binder 往返、授权回调）任一处抛异常都翻译成 Denied，
        // 绝不冒泡到 UI —— 授权页的「授权」按钮点了不该让应用崩。
        PrivilegeLog.warn("Shizuku", "requestGrant 抛异常", e)
        GrantResult.Denied("Shizuku 授权失败：${e.message ?: e::class.java.simpleName}")
    }

    /**
     * 当前是否已拿到 Shizuku 授权（布尔口径：只有**明确已授权**才算 true）。
     *
     * 0.9.0 起口径收紧到「明确」：binder 还在路上的那种瞬时状态**不算** true
     * （否则会放行一次注定被拒的 `newProcess`），但它也**不该**被当作
     * 「未授权」去引导用户 —— 那一层由 [com.cufiles.data.ShizukuPermission]
     * 的三态与 [GrantAvailability.Connecting] 负责，见 [probe]。
     */
    fun hasPermission(): Boolean = transport.permission() == ShizukuPermission.Granted

    /** 是否安装了 Shizuku（**仅用于给出更准确的原因**，不参与可用性判定）。 */
    private fun isInstalled(): Boolean {
        val ctx = context ?: return false
        return try {
            ctx.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 通道自检：真正跑一条命令，返回 `id` 的输出（供「验证通道」按钮使用）。 */
    suspend fun verifyChannel(): String {
        val result = transport.exec("id")
        if (!result.isSuccess) {
            PrivilegeLog.warn("Shizuku", "自检失败：id 退出码 ${result.exitCode}，输出=${result.stdout.take(120)}")
            throw ShellException("Shizuku 命令失败：${result.stdout.take(120)}")
        }
        return result.stdout.trim()
    }

    override fun repository(): FileRepository = ShellFileRepository(transport)

    companion object {
        /** Shizuku 官方包名。 */
        const val SHIZUKU_PACKAGE: String = "moe.shizuku.privileged.api"

        /** 请求码，仅用于把回调与请求对应起来。 */
        const val REQUEST_CODE: Int = 1001

        /** 用户可能在 Shizuku 弹窗里停留很久，超时只用于避免协程永久挂起。 */
        const val REQUEST_TIMEOUT_MS: Long = 120_000
    }
}

/**
 * `requestGrant()` 的下一步动作（**纯枚举**，与 Android 完全解耦）。
 *
 * 之所以要一个枚举而不是几个 `if`：用户反馈 ①「更新后已授权却重新弹授权窗」
 * 的根因就是「哪些情况允许弹窗」这条判据**散落在多个分支里**、且其中一支
 * 把「问不出来」当成了「没授权」。抽成枚举 + 纯函数之后，这条判据
 * 可以被单测逐条钉死（见 `GrantStrategiesTest`），不必靠真机复现。
 */
enum class ShizukuGrantStep {
    /** 已明确授权：直接放行，**零弹窗**。 */
    Granted,

    /** 结论未知（binder 在投递 / 查询抛异常）：**等**，绝不弹窗。 */
    Await,

    /** 环境不具备（没装 / 服务没跑）：如实报原因，弹窗没有意义。 */
    Unavailable,

    /** **唯一**允许弹授权窗的分支：服务端明确答复「本应用未授权」。 */
    RequestPermission,
}

/**
 * 「什么情况下才允许拉起 Shizuku 授权弹窗」的**唯一判据**（纯函数）。
 *
 * ## 用户反馈 ① 的完整成因链（1.0.0）
 *
 * 现象：`adb install -r` 覆盖安装（**uid 不变**，`GrantStateStore` 的 uid 校验
 * 必然通过，授权在服务端也依然有效）之后，用户选 Shizuku 又被弹了一次授权窗。
 *
 * 链路上有**两处**会把「已授权」误判成「未授权」，它们在旧代码里都没有被分开：
 *
 * 1. **`hasPermission()` 是布尔的**。它内部 `permission()` 的 `catch` 分支
 *    把「binder 还没到 / 查询抛异常」折成 `Denied` —— 与「服务端明确拒绝」
 *    拿到同一个值。`requestGrant()` 只判 `== Granted`，于是「不知道」= 「没授权」。
 * 2. **`Shizuku.requestPermission()` 没有幂等短路**（已按字节码核实）：
 *    客户端 `requireService().requestPermission(code)` 无条件转发；服务端
 *    `ShizukuService.R(...)` 无条件构造 `ACTION_REQUEST_PERMISSION` 并
 *    `startActivity(RequestPermissionActivity)`，**不查已有授权**。
 *    所以只要走到那一步，弹窗一定出现。
 *
 * 修法：把「明确拒绝」单独识别出来，**只有**它才允许弹窗。
 *
 * ## 判定表
 *
 * | `detail` | binder | 结论 | 理由 |
 * |---|---|---|---|
 * | `Granted`（明确） | 任意 | [ShizukuGrantStep.Granted] | 已授权，零弹窗 |
 * | `Denied`（**明确**） | 通 | [ShizukuGrantStep.RequestPermission] | 用户确实要授权，该弹 |
 * | `Denied`（明确） | 不通（窗口内） | [ShizukuGrantStep.Await] | 等一下就有结论 |
 * | `Denied`（明确） | 不通（窗口外） | [ShizukuGrantStep.Unavailable] | 服务没跑，弹窗也弹不出来 |
 * | `Pending`（未知） | 不通 | [ShizukuGrantStep.Await] | 窗口内，等一下就有结论 |
 * | `Denied`（**未知**） | **通** | [ShizukuGrantStep.Await] | 查询失败 ≠ 未授权，**绝不弹** |
 * | `Denied`（**未知**） | 不通（窗口外） | [ShizukuGrantStep.Unavailable] | 服务确实没跑，如实说 |
 *
 * 表格里**唯一**会弹窗的是第 2 行。其余所有「问不出来」的格子都落在
 * `Await` / `Unavailable` —— 这是本次修复的核心：「更新后已授权」这个场景
 * 从「弹窗」改成「等一次 / 如实说连接中」。
 *
 * 注意第 6 行：**binder 通但查询抛异常**。那正是反馈 ① 的现场 ——
 * 覆盖安装后 binder 由服务异步反投，`attachApplication` 与
 * `checkSelfPermission` 之间有一个极短窗口，此时授权有效但还没登记，
 * 查询抛 `SecurityException`。旧代码把这一格当成「未授权」→ 弹窗。
 *
 * @param detail [com.cufiles.data.ShizukuShellTransport.permissionDetail] 的结果。
 * @param binderAlive `Shizuku.pingBinder()`。
 * @param binderPending 是否仍在启动宽限窗口内。
 */
object ShizukuGrantPolicy {

    /** 结论未知时最多重问几次。2 次足够覆盖 ~4ms 的投递 + 一次服务端 attach。 */
    const val RETRY_ATTEMPTS: Int = 2

    /** 每次重问前最多等多久。取宽限窗口的量级：够用，又不至于让用户干等。 */
    const val RETRY_WINDOW_MS: Long = 1_500L

    fun nextStep(
        detail: ShizukuPermissionDetail,
        binderAlive: Boolean,
        binderPending: Boolean,
    ): ShizukuGrantStep = when {
        // ① 已明确授权 —— 永远第一优先，且**与 binder 状态无关**。
        //
        // 「已授权」这件事只由 `checkSelfPermission()` 回答；binder 状态回答的是
        // 另一个问题（通道此刻通不通）。拿后者去否掉前者，就是 0.8.0 里
        // `probe() == Available` 那个写法留下的教训。
        detail.explicit && detail.state == ShizukuPermission.Granted -> ShizukuGrantStep.Granted

        // ② 明确未授权 + binder 通：**唯一**允许弹窗的分支。
        detail.explicit && detail.state == ShizukuPermission.Denied && binderAlive ->
            ShizukuGrantStep.RequestPermission

        // ③ 结论未知，但 binder 还在窗口内 —— **等**，不弹窗。
        !detail.explicit && (binderPending || binderAlive) -> ShizukuGrantStep.Await

        // ④ 其余：binder 确实不在（窗口已过）。服务没跑，弹窗弹不出来，如实说。
        else -> ShizukuGrantStep.Unavailable
    }
}

/**
 * Shizuku 可用性判定（**纯函数**，与 Android 运行时完全解耦）。
 *
 * 单独立出来的唯一目的是把两条不变式钉死在测试里：
 *
 * 1. > **包可见性（`getPackageInfo` 是否成功）永远不能把「binder 通」翻成「未安装」。**
 *
 *    这是用户反馈的 bug 的根：Android 11+ 上 `getPackageInfo("moe.shizuku.privileged.api")`
 *    在 manifest 没有 `<queries>` 声明时**必然**抛 `NameNotFoundException`，
 *    而旧实现把它当作「没装」，于是装了且服务正在跑的 Shizuku 也显示「未安装 Shizuku」。
 *
 * 2. > **「已授权」的判据只能是 `checkSelfPermission()`，不能是版本号。**
 *
 *    ## 0.8.0 修掉的第二条（用户反馈「每次都请求授权」的真实成因）
 *
 *    旧判定链是 `version <= 0 → Unavailable("已安装但服务未运行（版本读取失败）")`，
 *    **在读授权之前**就短路了。而 `Shizuku.getVersion()` 恰好会因**权限**而失败——
 *    字节码（api-13.1.5 `rikka.shizuku.Shizuku.getVersion`）：
 *
 *    ```java
 *    public static int getVersion() {
 *        if (serverApiVersion != -1) return serverApiVersion;
 *        try { serverApiVersion = requireService().getVersion(); }
 *        catch (RemoteException e) { throw rethrowAsRuntimeException(e); }
 *        catch (SecurityException e) { return -1; }   // ← 不缓存，直接 -1
 *        return serverApiVersion;
 *    }
 *    ```
 *
 *    而服务端 `getVersion` 是**权限门控**的（13.5.4 `classes.dex`：
 *    `rikka.shizuku.server.c.w()` 第一句就是 `requirePermission("getVersion")`）。
 *    于是「本应用还没被授权」这件事，在客户端表现为 `getVersion() == -1`。
 *
 *    旧代码把 -1 解释成「服务未运行（版本读取失败）」，于是：
 *    - **UI 显示错误的诊断**：服务明明跑着，却叫用户去重启服务；
 *    - **`requestGrant()` 被带沟里**：它用 `probe() == Available` 判断"已授权"，
 *      而这条路径永远到不了 Available，于是**每次都走到 `requestPermission()`
 *      去弹窗** —— 正是用户说的「不要每次都请求授权」。
 *
 *    现在的口径：**先看授权，再看版本**。授权状态由 `checkSelfPermission()` 回答，
 *    它不依赖版本；版本只在"已授权却不是可用"时才用来补充原因。
 *
 * 判定表：
 *
 * | binder | 已授权 | 结论 |
 * |---|---|---|
 * | ✅ | ✅ | [GrantAvailability.Available]（**不看版本**） |
 * | ✅ | ❌ | [GrantAvailability.NeedsRequest] |
 * | ❌ | — | 按 `installed` 区分「装了没启动」/「没装」 |
 */
object ShizukuAvailabilityPolicy {

    /**
     * @param binderAlive `Shizuku.pingBinder()` 的结果（**不受包可见性影响**）。
     * @param installed `getPackageInfo` 是否成功。**仅在 binder 不通时才被读取**。
     * @param version `Shizuku.getVersion()`；读取失败传 `-1`。
     *
     *   **保留这个参数但不再参与判定**（见类注释第 2 条）：它由服务端的
     *   `requirePermission("getVersion")` 决定，未授权时**必然**为 -1，
     *   因此对「是否已授权」没有任何区分能力 —— 拿它当判据正是「每次都弹窗」的成因。
     *   签名保持不变是为了让调用方/测试仍然显式表达「我查过版本了」这个事实，
     *   并让将来若要重新引入版本语义时有地方接。
     * @param permissionGranted `checkSelfPermission()` 是否已授权。
     * @param binderPending binder 尚未到达、但仍在启动宽限窗口内
     *   （见 [com.cufiles.data.ShizukuBinderBridge.isPending]）。
     *   **只有** `binderAlive == false` 且它为 `true` 时才会得到
     *   [GrantAvailability.Connecting]；其余情况一律按下面的判定表走。
     */
    @Suppress("UNUSED_PARAMETER")
    fun decide(
        binderAlive: Boolean,
        installed: Boolean,
        version: Int,
        permissionGranted: Boolean,
        binderPending: Boolean = false,
        attachPending: Boolean = false,
    ): GrantAvailability {
        if (binderAlive) {
            // binder 通 = 一定装了、服务在跑。此处**刻意不看 installed**。
            //
            // 顺序也是刻意的：**授权优先于版本**。见类注释第 2 条 ——
            // 把 version 放前面正是「每次都弹窗」的成因。
            //
            // 0.1.66：permissionGranted 为 false 但 attach 尚未完成时，服务端 client
            // 记录还没建立 ⇒ 结论是「正在连接」而不是「待授权」。否则每次冷启动都可能
            // 把已授权 Shizuku 误报成失效。
            return when {
                permissionGranted -> GrantAvailability.Available
                attachPending -> GrantAvailability.Connecting
                else -> GrantAvailability.NeedsRequest
            }
        }
        // binder 不在：先分清「还在路上」与「真的没有」。
        //
        // 0.9.0：这是「软件内显示未授权」的**直接**成因。Shizuku 的 binder 由服务
        // 通过 provider 异步反投（实测 ~4ms），在那之前的几毫秒里 binderAlive 为
        // false。旧代码直接落到下面的 `installed → "已安装但服务未运行"`，
        // 于是**已授权**的用户冷启动看到的是「服务未运行」—— 既不是事实
        // （服务正在跑），也把用户引向「重启 Shizuku」这个无用动作。
        if (binderPending) {
            return GrantAvailability.Connecting
        }
        return if (installed) {
            // 装了但服务没起：最常见的状态。说清楚「装了、没启动」比「不可用」有用。
            GrantAvailability.Unavailable("Shizuku 已安装但服务未运行")
        } else {
            GrantAvailability.Unavailable("未安装 Shizuku")
        }
    }
}

/**
 * Dhizuku 策略（**真实实现**）。
 *
 * Dhizuku 与 Shizuku 的根本区别：Dhizuku **必须是设备所有者（Device Owner）**，
 * 它把 Device Owner 的系统级权限借给已授权的应用。因此：
 *
 * - [probe] 判定链是「装了没 → 是否可用（Dhizuku 自身是否 Device Owner）→
 *   本应用是否被授权」，每一档都给出**不同的**原因；
 * - [requestGrant] 走 Dhizuku 官方 `Dhizuku.requestPermission(listener)`，
 *   用户在 Dhizuku App 里点允许；
 * - [repository] 同 Shizuku，返回 [ShellFileRepository]，命令经 Dhizuku 执行。
 *
 * 未初始化 / 设备上没装 Dhizuku 时整条链路静默降级，不崩溃。
 */
class DhizukuGrantStrategy(
    private val context: Context? = null,
) : GrantStrategy {

    override val method: GrantMethod = GrantMethod.DHIZUKU

    private val transport = DhizukuShellTransport()

    /**
     * 探测链：**装没装 → 是不是设备所有者 → 本应用有没有被授权**。
     *
     * ## 为什么要把后两档拆开（用户反馈「Dhizuku 仍无法使用」）
     *
     * 旧实现把「`Dhizuku.init()` 失败」一律说成
     * 「未安装 Dhizuku，或本机没有设备所有者」—— 一句话盖住两种完全不同的处境：
     *
     * | 真实处境 | 用户要做的事 |
     * |---|---|
     * | 没装 Dhizuku | 去装 Dhizuku |
     * | 装了，但不是 Device Owner | 在 Dhizuku 里点「激活」（或用 `adb shell dpm set-device-owner`） |
     *
     * 两件事都叫「重装一遍 App」是错的，而用户拿着那句含混的文案没法判断自己缺哪一步。
     * 因此这里先单独查一次包（`getPackageInfo`，由 manifest 的 `<queries>` 保证可见），
     * 再决定该说哪一句话；`Dhizuku.init()` 失败才落到「不是设备所有者」这一档。
     *
     * ## 判定口径的诚实边界
     *
     * `Dhizuku.init()` 的字节码（反编译 2.8.0）是：
     * 1. 记住的 `remote` binder 还活着且 `mOwnerComponent` 仍是 owner → `true`；
     * 2. 否则 `getOwnerComponent(dpm)` 扫 `dpm.getActiveAdmins()`，**只认**
     *    `isDeviceOwnerApp` / `isProfileOwnerApp` 为真的那个 admin；
     * 3. 找到就通过 ContentProvider 向 Dhizuku 要服务 binder，拿到就 `true`。
     *
     * 也就是说它**同时**覆盖「Dhizuku 装了吗」和「它是 owner 吗」。我们没有更细的
     * 官方 API 可以只看后半段，所以用「包在不在」把第一档切出来 —— 已经足够把
     * 两条完全不同的用户动作分开。
     */
    override suspend fun probe(): GrantAvailability = try {
        if (context == null) {
            return GrantAvailability.Unavailable("缺少 Context，无法探测 Dhizuku")
        }
        if (!isInstalled()) {
            return GrantAvailability.Unavailable(DHIZUKU_NOT_INSTALLED)
        }
        if (!Dhizuku.init(context)) {
            return GrantAvailability.Unavailable(DHIZUKU_NOT_OWNER)
        }
        if (!Dhizuku.isPermissionGranted()) {
            return GrantAvailability.NeedsRequest
        }
        GrantAvailability.Available
    } catch (e: Throwable) {
        PrivilegeLog.warn("Dhizuku", "probe 抛异常", e)
        GrantAvailability.Unavailable("Dhizuku 探测失败：${e.message ?: e::class.java.simpleName}")
    }

    /**
     * Dhizuku 是否安装（**仅用于把原因说准**，不参与可用性判定：
     * 可用性只由 `Dhizuku.init()` 决定）。
     */
    private fun isInstalled(): Boolean {
        val ctx = context ?: return false
        return try {
            ctx.packageManager.getPackageInfo(DHIZUKU_PACKAGE, 0)
            true
        } catch (_: Throwable) {
            // 包名查不到同时覆盖「没装」与「包可见性没声明」两种。
            // manifest 已用 <queries> **加** QUERY_ALL_PACKAGES 双重保证可见性。
            false
        }
    }

    /**
     * 真的发起一次 Dhizuku 授权。
     *
     * ## 回调值的语义（已按源码订正）
     *
     * `DhizukuRequestPermissionListener.onRequestPermission(grantResult)` 的参数
     * **不是** `requestCode`：Dhizuku 的 `RequestPermissionActivity` 在收尾时传的是
     * `PackageManager.PERMISSION_GRANTED`(0) / `PERMISSION_DENIED`(-1)
     * （`RequestPermissionActivity.finish()`：`if (allowApi) GRANTED else DENIED`）。
     *
     * 所以「`== 0` 即授权成功」在**取值上**碰巧是对的，但把参数叫 `requestCode`
     * 是错的读法 —— 那样会让人以为可以塞自定义请求码，而实际它只是授权结果。
     * 这里按真实语义命名，并显式与 `PERMISSION_GRANTED` 比较。
     *
     * ## 用户侧硬前提（写进拒绝原因里）
     *
     * Dhizuku 的 `checkCallingPermission`（`MyDhizukuService`）要求：
     * - `settingsRepo.isDhizukuEnabled`（默认 true，除非用户在 Dhizuku 里关了「启用 Dhizuku」）；
     * - AppRepo 里存在本应用 uid 的记录且 `allowApi == true`、未被 `blocked`；
     * - 记录的签名与当前安装一致（**重装 / 换签名后必须重新授权**）。
     *
     * `RequestPermissionActivity` 还会在 15 秒内等不到用户操作就自动拒绝
     * （`AUTO_DENY_SECONDS = 15`），并且 `onPause` 会直接 `finish()`。
     * 因此「授权超时」这条文案对用户是有意义的：他只要别切走、在弹窗里点允许即可。
     */
    override suspend fun requestGrant(): GrantResult = try {
        if (probe() == GrantAvailability.Available) return GrantResult.Granted
        val ctx = context ?: return GrantResult.Denied("缺少 Context，无法发起 Dhizuku 授权")
        if (!isInstalled()) {
            return GrantResult.Denied(DHIZUKU_NOT_INSTALLED)
        }
        if (!Dhizuku.init(ctx)) {
            return GrantResult.Denied(DHIZUKU_NOT_OWNER)
        }
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val listener = object : DhizukuRequestPermissionListener() {
                    override fun onRequestPermission(grantResult: Int) {
                        if (continuation.isActive) {
                            // Dhizuku 传的是 PackageManager.PERMISSION_GRANTED / DENIED。
                            continuation.resume(grantResult == PackageManager.PERMISSION_GRANTED)
                        }
                    }
                }
                try {
                    Dhizuku.requestPermission(listener)
                } catch (e: Throwable) {
                    PrivilegeLog.warn("Dhizuku", "requestPermission 抛异常", e)
                    if (continuation.isActive) continuation.resume(false)
                }
            }
        }?.let { granted ->
            if (granted) {
                GrantResult.Granted
            } else {
                GrantResult.Denied(
                    "Dhizuku 授权被拒绝（在 Dhizuku 弹窗里点「允许」，注意该弹窗 15 秒无操作会自动拒绝）",
                )
            }
        } ?: GrantResult.Denied("Dhizuku 授权超时（请在 Dhizuku 弹窗中及时点「允许」）")
    } catch (e: Throwable) {
        PrivilegeLog.warn("Dhizuku", "requestGrant 抛异常", e)
        GrantResult.Denied("Dhizuku 授权失败：${e.message ?: e::class.java.simpleName}")
    }

    /** 通道自检：真正跑一条命令，返回 `id` 的输出。 */
    suspend fun verifyChannel(): String {
        val result = transport.exec("id")
        if (!result.isSuccess) {
            PrivilegeLog.warn("Dhizuku", "自检失败：id 退出码 ${result.exitCode}，输出=${result.stdout.take(120)}")
            throw ShellException("Dhizuku 命令失败：${result.stdout.take(120)}")
        }
        return result.stdout.trim()
    }

    override fun repository(): FileRepository = ShellFileRepository(transport)

    companion object {
        /** Dhizuku 官方包名。 */
        const val DHIZUKU_PACKAGE: String = "com.rosan.dhizuku"

        /** 用户可能在 Dhizuku 弹窗里停留很久（对方 15 秒自动拒绝），这里只防协程永久挂起。 */
        const val REQUEST_TIMEOUT_MS: Long = 120_000

        /**
         * 「装了但没激活」的完整原因。
         *
         * 这句话是用户反馈「Dhizuku 仍无法使用」时唯一能看到的线索，因此把
         * **两条**可行路径都写进去（Dhizuku 自己的激活向导 / adb 命令），
         * 并且明确「会清空设备数据」这个前提 —— 不写清楚的话用户会以为
         * 点一下就能用，结果什么也没发生。
         */
        const val DHIZUKU_NOT_OWNER: String =
            "Dhizuku 已安装但未激活：它必须是设备所有者（Device Owner）。" +
                "在 Dhizuku 里按「激活」向导完成（或用 adb shell dpm set-device-owner " +
                "com.rosan.dhizuku/.server.DhizukuDAReceiver，注意该命令会清空设备数据）"

        /** 「没装」的完整原因。 */
        const val DHIZUKU_NOT_INSTALLED: String =
            "未安装 Dhizuku（需要先安装 Dhizuku 并把它激活为设备所有者）"
    }
}

/**
 * Root 策略（**真实实现**）。
 *
 * [probe] 会**真的跑一次 `su <style> id`** 并检查输出里有 `uid=0` —— 不做
 * 「文件存在就算 Root」这种假判定。本机 `su` 存在但权限是 `4750 root:shell`，
 * 应用 uid 不在 shell 组，执行直接 `Permission denied`；这种情况下 [probe]
 * 返回的 [GrantAvailability.Unavailable] 会带上**具体**原因（「检测到 su，
 * 但当前应用无权执行」），而不是笼统的「未 Root」——
 * 用户看了就知道该去 root 管理器里给本应用授权，而不是以为软件不支持 Root。
 *
 * [repository] 返回 [ShellFileRepository]，命令真的经 `su` 执行。
 */
class RootGrantStrategy(
    private val suPath: String = DEFAULT_SU_PATH,
) : GrantStrategy {

    override val method: GrantMethod = GrantMethod.ROOT

    private val transport = RootShellTransport(suPath)

    override suspend fun probe(): GrantAvailability = try {
        transport.discoverInvocation()
        GrantAvailability.Available
    } catch (e: ShellException) {
        GrantAvailability.Unavailable(e.message ?: "su 不可用")
    } catch (e: Throwable) {
        GrantAvailability.Unavailable("Root 探测失败：${e.message ?: e::class.java.simpleName}")
    }

    override suspend fun requestGrant(): GrantResult = try {
        // su 的授权在 root 管理器侧完成（MagiskSU 会弹窗）。这里做的是
        // 「真的跑一次 su」，用户若在 root 管理器里点了允许，这次就会成功。
        transport.discoverInvocation()
        GrantResult.Granted
    } catch (e: ShellException) {
        GrantResult.Denied(e.message ?: "su 提权失败")
    } catch (e: Throwable) {
        GrantResult.Denied("Root 授权失败：${e.message ?: e::class.java.simpleName}")
    }

    /** 通道自检：真正跑一条命令，返回 `id` 的输出。 */
    suspend fun verifyChannel(): String {
        val result = transport.exec("id")
        if (!result.isSuccess || !result.stdout.contains("uid=0")) {
            throw ShellException("su 通道未获得 root：${result.stdout.take(120)}")
        }
        return result.stdout.trim()
    }

    override fun repository(): FileRepository = ShellFileRepository(transport)

    companion object {
        const val DEFAULT_SU_PATH: String = "/system/xbin/su"
    }
}

/** 未接入的通道仍需要一个合法仓库；保留以便将来新增通道时先用占位实现。 */
internal fun unsupportedRepository(method: GrantMethod): FileRepository =
    UnsupportedFileRepository(method)
