package com.cufiles.ui.grant

import android.content.Context
import android.os.Build
import com.cufiles.core.AccessModes
import com.cufiles.core.GrantAvailability
import com.cufiles.core.GrantMethod
import com.cufiles.core.GrantResult
import com.cufiles.core.NativePermission
import com.cufiles.core.NativePermissionPolicy
import com.cufiles.data.GrantStateStore
import com.cufiles.data.NativePermissionProbe
import com.cufiles.data.RootAvailabilityCache
import com.cufiles.data.ShizukuBinderBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 授权方式的**运行时事实探测**与**真实授权发起**。
 *
 * 这条路径在 0.3.0 之前是「查包名 / 查路径 → 填字段 → 策略读字段」的假探测：
 * 装没装、有没有 root 与「能不能真的用」被混为一谈，`requestGrant()` 又恒返回
 * Denied。现在的分工是：
 *
 * - **探测**：直接调各策略的 [com.cufiles.core.GrantStrategy.probe]，让通道自己
 *   去问系统（Shizuku 查 binder、Dhizuku 查 Device Owner + 授权、Root 真跑一次
 *   `su ... id`）。这里**不读任何缓存字段做判定**，只把结果摘要写回 [AccessModes]
 *   供 UI 展示原因。
 * - **授权**：直接调各策略的 [com.cufiles.core.GrantStrategy.requestGrant]，
 *   该弹窗的弹窗（Shizuku / Dhizuku）、该提权的提权（su）。
 *
 * 硬约束（对应需求里的"不许崩溃"）：
 * - 全部包在 try/catch 里，任何一步抛异常都退化成「不可用 + 原因」，
 *   绝不让探测异常冒泡到 UI；
 * - 所有探测走 [Dispatchers.IO]，不阻塞首帧；
 * - **不伪造**：拿不到就是不可用，原因写到 [GrantAvailability.Unavailable.reason]。
 */
object GrantProbe {

    /**
     * 重新探测四种授权，返回各自的可用性。
     *
     * 同时把每项的状态摘要写进 [AccessModes]。首次请求 Root 由用户主动触发。
     *
     * @param context 任意 Context（内部只取 applicationContext，不会泄漏 Activity）。
     */
    suspend fun refresh(context: Context): Map<GrantMethod, GrantAvailability> =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val sdkInt = Build.VERSION.SDK_INT

            AccessModes.sdkInt = sdkInt
            // 特权通道必须拿到真实 Context 才能连 binder / 查包。
            AccessModes.appContext = appContext
            AccessModes.nativePermission = NativePermissionProbe.read(appContext, sdkInt)

            val results = GrantMethod.entries.associateWith { method ->
                accessStatus(method)
            }

            AccessModes.shizukuSummary = results[GrantMethod.SHIZUKU]?.describe() ?: "未探测"
            AccessModes.dhizukuSummary = results[GrantMethod.DHIZUKU]?.describe() ?: "未探测"
            AccessModes.rootSummary = results[GrantMethod.ROOT]?.describe() ?: "未探测"
            // 0.1.65：Root 降级链读的是 RootAvailabilityCache；此前生产路径从未
            // 把探测结论写回它（恒 false ⇒ Root 级永远跳过）。这里接线。
            RootAvailabilityCache.update(results[GrantMethod.ROOT] is GrantAvailability.Available)
            // 0.1.65：授权健康度对账（曾授权 / 失效）；设置页订阅 invalidMethods。
            GrantStateStore.recordHealth(appContext, results)

            results
        }

    /** 单条通道探测：异常折成 Unavailable，绝不外抛。 */
    private suspend fun probeOne(method: GrantMethod): GrantAvailability = try {
        AccessModes.create(method).probe()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        GrantAvailability.Unavailable(
            "探测失败：${t.message ?: t::class.java.simpleName}",
        )
    }

    /** 原生和 Shizuku 可直接询问。首次进入引导不能为了显示状态主动请求 Root。 */
    internal suspend fun accessStatus(method: GrantMethod, waitForService: Boolean = false): GrantAvailability =
        withContext(Dispatchers.IO) {
            if (method == GrantMethod.ROOT && method !in GrantStateStore.authorizedMethods.value) {
                return@withContext GrantAvailability.NeedsRequest
            }
            var state = probeOne(method)
            if (method == GrantMethod.SHIZUKU && waitForService && state is GrantAvailability.Connecting) {
                withTimeoutOrNull(ShizukuBinderBridge.GRACE_WINDOW_MS) {
                    ShizukuBinderBridge.awaitBinder(ShizukuBinderBridge.GRACE_WINDOW_MS)
                    ShizukuBinderBridge.awaitAttach(ShizukuBinderBridge.GRACE_WINDOW_MS)
                }
                state = probeOne(method)
            }
            state
        }

    /**
     * 0.1.65：**每次进入 app** 对「已授权」通道各尝试一次，返回明确失效的通道。
     *
     * 只探测 `GrantStateStore.authorizedMethods` 里记录的通道（不认识的/未授权过的
     * 不打扰，也不做全量探测，避免每次进 app 都 fork 一轮 `su`）。
     *
     * - `Available` → 保持有效并清除失效标记；
     * - `NeedsRequest` / `Unavailable` → 该通道曾授权而现在明确不可用 ⇒ 返回它，
     *   调用方负责提示；同时写入 invalid 集合，设置页对应卡片显示「授权失效」；
     * - `Connecting`（Shizuku binder 还在投递）→ 等一次宽限窗口再复探，仍无法确认
     *   时不误报失效。
     */
    suspend fun checkAuthorizedOnStart(context: Context): Set<GrantMethod> =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            val sdkInt = Build.VERSION.SDK_INT
            AccessModes.sdkInt = sdkInt
            AccessModes.appContext = appContext
            AccessModes.nativePermission = NativePermissionProbe.read(appContext, sdkInt)

            val tracked = GrantStateStore.authorizedMethods.value.intersect(GrantStateStore.TRACKED_METHODS)
            if (tracked.isEmpty()) return@withContext emptySet()

            val results = LinkedHashMap<GrantMethod, GrantAvailability>()
            for (method in tracked) {
                results[method] = accessStatus(method, waitForService = true)
            }
            results[GrantMethod.SHIZUKU]?.let { AccessModes.shizukuSummary = it.describe() }
            results[GrantMethod.DHIZUKU]?.let { AccessModes.dhizukuSummary = it.describe() }
            results[GrantMethod.ROOT]?.let {
                AccessModes.rootSummary = it.describe()
                RootAvailabilityCache.update(it is GrantAvailability.Available)
            }
            GrantStateStore.recordHealth(appContext, results)
            results.filterValues {
                it is GrantAvailability.NeedsRequest || it is GrantAvailability.Unavailable
            }.keys
        }

    /**
     * 真的发起一次授权。
     *
     * 与 [refresh] 相同，这里不作任何伪造：Shizuku / Dhizuku 会在对方 App 里
     * 弹授权框，Root 会触发 root 管理器的提权请求，用户拒绝就返回 Denied。
     *
     * @return 授权结果；异常一律翻译成 [GrantResult.Denied]，绝不抛。
     */
    suspend fun requestGrant(context: Context, method: GrantMethod): GrantResult =
        withContext(Dispatchers.IO) {
            val appContext = context.applicationContext
            AccessModes.appContext = appContext
            val result = try {
                AccessModes.create(method).requestGrant()
            } catch (t: Throwable) {
                GrantResult.Denied("授权失败：${t.message ?: t::class.java.simpleName}")
            }
            // 0.1.65：授权成功后立即记为已授权并清除失效态；Root 结论同步进降级链缓存。
            if (result is GrantResult.Granted) {
                GrantStateStore.markAuthorized(appContext, method)
            }
            if (method == GrantMethod.ROOT) {
                RootAvailabilityCache.update(result is GrantResult.Granted)
            }
            result
        }

    /**
     * 通道自检：真的跑一条命令并回传 `id` 输出。
     *
     * 这是「授权是否真的生效」的唯一可信判据 —— 能跑出 `uid=0`（Root）或
     * Shizuku/Dhizuku 服务的身份，才说明文件访问真的走了特权通道。
     * 失败时返回 `null`，调用方如实展示失败原因。
     */
    suspend fun verifyChannel(context: Context, method: GrantMethod): ChannelCheck =
        withContext(Dispatchers.IO) {
            AccessModes.appContext = context.applicationContext
            try {
                when (method) {
                    GrantMethod.ROOT -> {
                        val strategy = com.cufiles.core.RootGrantStrategy()
                        ChannelCheck(identity = strategy.verifyChannel(), readPath = probeRead(method))
                    }

                    GrantMethod.SHIZUKU -> {
                        val strategy = com.cufiles.core.ShizukuGrantStrategy(context.applicationContext)
                        ChannelCheck(identity = strategy.verifyChannel(), readPath = probeRead(method))
                    }

                    GrantMethod.DHIZUKU -> {
                        val strategy = com.cufiles.core.DhizukuGrantStrategy(context.applicationContext)
                        ChannelCheck(identity = strategy.verifyChannel(), readPath = probeRead(method))
                    }

                    GrantMethod.NATIVE -> ChannelCheck(
                        identity = "uid=${android.os.Process.myUid()}",
                        readPath = probeRead(method),
                    )
                }
            } catch (t: Throwable) {
                ChannelCheck(identity = null, readPath = null, failure = t.message ?: "自检失败")
            }
        }

    /**
     * 自检用的「读一次真实目录」。
     *
     * 用主存储根（`/storage/emulated/0`）而不是随便一个路径：它正是用户最关心、
     * 也最容易被 Scoped Storage 挡住的位置。返回条目数，读不到返回 `null`。
     */
    private suspend fun probeRead(method: GrantMethod): Int? = try {
        val repository = AccessModes.create(method).repository()
        val result = repository.list(com.cufiles.core.FileLocation.LocalPath("/storage/emulated/0"))
        result.valueOrNull?.size
    } catch (_: Throwable) {
        null
    }

    /**
     * 原生通道当前的权限状态。
     *
     * 判定口径与 [NativePermissionPolicy] 完全一致，这里只负责"取事实"。
     * 实际实现已抽到 [NativePermissionProbe] —— 启动补探测、
     * 仓库直查、授权页刷新三处共用同一份实现，避免出现第二个真值源（F-01 的教训）。
     */
    fun probeNativePermission(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): NativePermission =
        NativePermissionProbe.read(context, sdkInt)
}

/**
 * 一次通道自检的结果。
 *
 * @property identity `id` 命令的输出（能证明通道以什么身份在跑）；`null` 表示命令没跑成。
 * @property readPath 用该通道真实列 `/storage/emulated/0` 得到的条目数；`null` 表示读失败。
 * @property failure 失败原因（成功时为 `null`）。
 */
data class ChannelCheck(
    val identity: String?,
    val readPath: Int?,
    val failure: String? = null,
) {
    /** 这条通道是否真的可用（身份与目录读取都成功）。 */
    val isWorking: Boolean get() = identity != null && readPath != null
}
