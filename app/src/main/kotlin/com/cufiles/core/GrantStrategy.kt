package com.cufiles.core

import com.cufiles.data.FileRepository

/** 原生通道当前的权限状态。 */
enum class NativePermission {
    /** 没有任何权限。 */
    NONE,

    /** 仅持有 API 23–29 的 `READ_EXTERNAL_STORAGE` / `WRITE_EXTERNAL_STORAGE`。 */
    LEGACY_READ,

    /** 持有 `MANAGE_EXTERNAL_STORAGE`（所有文件访问权限，API 30+）。 */
    MANAGE_ALL,
}

/** 某种授权方式在当前设备上的可用性。 */
sealed interface GrantAvailability {
    /** 已授权，可直接使用。 */
    data object Available : GrantAvailability

    /** 尚未授权，但可以通过 [GrantStrategy.requestGrant] 申请。 */
    data object NeedsRequest : GrantAvailability

    /**
     * **服务正在连接中**（binder 尚未到达），既不是已授权也不是未授权。
     *
     * ## 为什么必须有这一档（0.9.0，用户反馈「软件内一直显示未授权、用不了」）
     *
     * Shizuku 的 binder 是服务通过 provider **异步反投**到本进程的（实测 ~4ms）。
     * 在那之前 `Shizuku.checkSelfPermission()` 会抛
     * `IllegalStateException("binder haven't been received")`。
     *
     * 旧代码把任何异常都折成 `false`，于是冷启动的最初几毫秒里，
     * 「已授权」与「真没授权」拿到**同一个**结论 → UI 只能显示「未授权」。
     * 用户看到「未授权」的自然反应就是再点一次「授权」—— 而这一步在直觉上
     * 就等价于「每次都要授权」。
     *
     * 这一档的存在意义是**语义诚实**：
     * - 它 `isUsable` 为 `true`（用户可以先选中它，连接好后直接能用）；
     * - 但它**不是** [Available]，所以「授权」按钮不会被点亮成「重新授权」；
     * - UI 的文案是「正在连接服务」，明确告诉用户「等」而不是「去点授权」。
     *
     * 它**绝不会**长期存在：宽限窗口（3 秒）一过就落回 [NeedsRequest] 或
     * [Unavailable] —— [com.cufiles.data.ShizukuBinderBridge.isPending] 负责这个判定。
     */
    data object Connecting : GrantAvailability

    /** 当前设备 / 系统不支持，附带用户可读原因。 */
    data class Unavailable(val reason: String) : GrantAvailability

    /** 是否可用（含需要申请 / 正在连接）。 */
    val isUsable: Boolean get() = this is Available || this is NeedsRequest || this is Connecting

    /** 面向用户的短描述。 */
    fun describe(): String = when (this) {
        is Available -> "已授权"
        is NeedsRequest -> "待授权"
        is Connecting -> "正在连接服务"
        is Unavailable -> reason
    }
}

/** 一次授权请求的结果。 */
sealed interface GrantResult {
    /** 授权成功。 */
    data object Granted : GrantResult

    /** 用户拒绝或系统拒绝，附带原因。 */
    data class Denied(val reason: String) : GrantResult

    /** 用户取消了授权流程（与拒绝区分，UI 文案更温和）。 */
    data object Cancelled : GrantResult
}

/**
 * 授权方式策略：探测、申请、提供文件通道。
 *
 * UI（授权方式选择页、浏览器）只面向这个接口；四种方式各有一个实现，
 * 新增通道无需改 UI。
 *
 * 契约：
 * - [probe] **不得抛异常**，不可用时返回 [GrantAvailability.Unavailable]；
 * - [requestGrant] 在尚未实现 / 不可用的通道上返回 [GrantResult.Denied]；
 * - [repository] 永远返回一个可用的对象（未接入的通道返回
 *   `UnsupportedFileRepository`），这样 UI 不需要 `null` 分支。
 */
interface GrantStrategy {
    /** 本策略对应的授权方式。 */
    val method: GrantMethod

    /** 探测当前是否可用。 */
    suspend fun probe(): GrantAvailability

    /** 发起授权请求。 */
    suspend fun requestGrant(): GrantResult

    /** 授权成功后返回该通道的 [FileRepository]。 */
    fun repository(): FileRepository
}

/**
 * 原生通道权限判定的**唯一实现**（single source of truth）。
 *
 * 判据：
 * - **API 30+（主通道）**：必须持有 `MANAGE_EXTERNAL_STORAGE`（「所有文件访问权限」，
 *   对应 `Environment.isExternalStorageManager()`）。READ/WRITE 在该版本段对
 *   `java.io.File` 列目录没有作用，因此不作为主通道。
 * - **API 23–29（降级通道）**：`MANAGE_EXTERNAL_STORAGE` 是 API 30 才引入的权限，
 *   旧系统无处授予；改为 `READ_EXTERNAL_STORAGE` + `WRITE_EXTERNAL_STORAGE`
 *   运行时授权（含 API 29）。
 *
 * 三个调用方（`data/StoragePaths.canReadNatively`、`NativeGrantStrategy.probe()`、
 * 授权页的可用性展示）都必须经由本对象判定，**禁止**在任何一处重写 SDK 分支，
 * 否则立刻退化成「双真值源」。
 */
object NativePermissionPolicy {

    /** MANAGE_EXTERNAL_STORAGE 的引入版本（Android 11 / R）。 */
    const val API_30: Int = 30

    /** 当前 SDK 是否走「所有文件访问权限」主通道。 */
    fun usesManageAllChannel(sdkInt: Int): Boolean = sdkInt >= API_30

    /** 枚举口径：给定 SDK 与权限状态，原生通道是否已具备列目录能力。 */
    fun granted(sdkInt: Int, permission: NativePermission): Boolean =
        if (usesManageAllChannel(sdkInt)) {
            permission == NativePermission.MANAGE_ALL
        } else {
            permission != NativePermission.NONE
        }

    /** 布尔口径：供 data 层直接传 `checkSelfPermission` / `isExternalStorageManager` 结果。 */
    fun granted(sdkInt: Int, hasLegacyRead: Boolean, hasManageStorage: Boolean): Boolean =
        granted(
            sdkInt,
            when {
                hasManageStorage -> NativePermission.MANAGE_ALL
                hasLegacyRead -> NativePermission.LEGACY_READ
                else -> NativePermission.NONE
            },
        )

    /** 以 [GrantAvailability] 语义表达同一判据。 */
    fun availability(sdkInt: Int, permission: NativePermission): GrantAvailability =
        if (granted(sdkInt, permission)) GrantAvailability.Available else GrantAvailability.NeedsRequest

    /** 该 SDK 上「主通道」对应的权限名，用于授权页文案与 Intent 选择。 */
    fun requiredPermissionLabel(sdkInt: Int): String =
        if (usesManageAllChannel(sdkInt)) "所有文件访问权限" else "存储读写权限"
}

/**
 * 授权方式注册表：集中创建四种策略，并持有跨层共享的少量运行时事实。
 *
 * **设计要点（0.3.0 改动）**：这里**不再**缓存 Shizuku 版本号 / Device Owner
 * 布尔值 / `su` 是否存在 —— 那三个字段就是早先「空壳实现」的根：
 * 探测侧填一个布尔值，策略侧读这个布尔值，于是「装没装」被当成了「能不能用」，
 * 而 `requestGrant()` / `repository()` 又根本没接上，UI 却可以显示「可用」。
 *
 * 现在三条特权通道的可用性一律**现查**（[GrantStrategy.probe] 直接问系统），
 * 本对象只保留：
 * - [appContext]：让 Shizuku / Dhizuku 能连 binder / 查包的入口；
 * - 三个 `*Summary`：最近一次探测结果的**文案**，仅用于 UI 展示原因，
 *   不参与任何判定（判定永远走 `probe()`）；
 * - [sdkInt] / [nativePermission]：原生通道的既有事实（有 F-01 的历史教训，
 *   调用方还会额外用 `NativePermissionProbe` 直查兜底）。
 */
object AccessModes {

    /** 当前设备 SDK 版本（测试可注入）。 */
    @Volatile
    var sdkInt: Int = currentSdkInt()

    /**
     * 应用 Context，供 Shizuku / Dhizuku 真正「问系统」用。
     *
     * 由 [com.cufiles.App] 在 `onCreate` 里写入一次（`applicationContext`，
     * 不会泄漏 Activity）。为 `null` 时这两种通道的 [GrantStrategy.probe]
     * 会退回「不可用 + 原因」，而不是崩溃 —— 单测里就是这个状态。
     */
    @Volatile
    var appContext: android.content.Context? = null

    /**
     * 上次探测到的 Shizuku 状态摘要（用于 UI 展示原因，**不参与可用性判定**）。
     *
     * 可用性一律现算（[GrantStrategy.probe] 直查 binder），这里只是把最近一次
     * 探测结果留一份，避免 UI 为了显示一句话再触发一次 binder 往返。
     */
    @Volatile
    var shizukuSummary: String = "未探测"

    /** 上次探测到的 Dhizuku 状态摘要（同上）。 */
    @Volatile
    var dhizukuSummary: String = "未探测"

    /** 上次探测到的 Root 状态摘要（同上）。 */
    @Volatile
    var rootSummary: String = "未探测"

    /** 原生通道当前的权限状态，由权限层在运行时更新。 */
    @Volatile
    var nativePermission: NativePermission = NativePermission.NONE

    /** 原生通道判定的唯一实现。 */
    val nativePolicy: NativePermissionPolicy get() = NativePermissionPolicy

    /** 按 [GrantMethod] 创建对应策略。 */
    fun create(method: GrantMethod): GrantStrategy = when (method) {
        // 原生通道的权限事实以 provider 形式注入，避免 UI / data 两侧各读一份。
        GrantMethod.NATIVE -> NativeGrantStrategy(sdkInt) { nativePermission }
        // 特权通道需要 Context 才能连 binder / 查包；没有 Context 时它们
        // 内部会退化为「不可用」，不会抛异常。
        GrantMethod.SHIZUKU -> ShizukuGrantStrategy(appContext)
        GrantMethod.DHIZUKU -> DhizukuGrantStrategy(appContext)
        GrantMethod.ROOT -> RootGrantStrategy()
    }

    /** 四种策略，按枚举顺序。 */
    fun all(): List<GrantStrategy> = GrantMethod.entries.map(::create)

    /** 四种策略的探测结果，用于授权选择页一次性渲染。 */
    suspend fun probeAll(): Map<GrantMethod, GrantAvailability> =
        GrantMethod.entries.associateWith { create(it).probe() }

    /** 把运行时事实重置为「全部未授权」，用于单测。 */
    fun resetForTest(
        sdkInt: Int = currentSdkInt(),
        nativePermission: NativePermission = NativePermission.NONE,
    ) {
        this.sdkInt = sdkInt
        this.nativePermission = nativePermission
        // 三条特权通道的可用性**不由缓存决定**：它们各自现查 binder / 跑 su，
        // 没有 Context 时如实报「不可用」。因此这里不需要（也不该）注入假事实 ——
        // 那正是早先「空壳实现」的来源。
        this.appContext = null
        this.shizukuSummary = "未探测"
        this.dhizukuSummary = "未探测"
        this.rootSummary = "未探测"
    }

    private fun currentSdkInt(): Int = try {
        android.os.Build.VERSION.SDK_INT
    } catch (_: Throwable) {
        0
    }
}
