package com.cufiles.data

import com.cufiles.core.AccessModes
import com.cufiles.core.GrantMethod
import com.cufiles.data.remote.RemoteClientFactory
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteConnectionManager
import com.cufiles.data.remote.RemoteConnectResult
import com.cufiles.data.remote.RemoteRouterRepository
import com.cufiles.data.remote.DefaultRemoteClientFactory

/**
 * 把「混合读取架构」与「网络存储路由」接到浏览器上所需的**全部装配逻辑**。
 *
 * ## 为什么单独一个文件（而不是散在 `BrowserScreen` 里）
 *
 * 浏览器那一侧需要的东西只有两件：**一个** `FileRepository` 实例。
 * 但那个实例背后要拼三样东西：
 *
 * ```
 * RemoteRouterRepository(            ← 按位置类型路由：本地 / 远程
 *     local = HybridFileRepository(  ← 降级链：原生 → Shizuku → Root
 *         native, shizuku, root,
 *     ),
 * )
 * ```
 *
 * 如果这段装配写在 `BrowserScreen` 里，它就会同时依赖
 * `HybridFileRepository` / `RemoteRouterRepository` / `RootAvailabilityCache` /
 * `AppSettings.resolveRootOnlyMode` / `RemoteStoreStore` 五个东西 —— 而
 * `BrowserScreen` 是 anim-engineer 正在改的文件，我不想在里面塞 40 行装配。
 *
 * 放在这里的好处：`BrowserScreen` 只需把
 * `rememberDefaultRepository(...)` 的返回改成 `rememberBrowserRepository(...)`，
 * **一行**改动。
 *
 * ## 线程 / 时机
 *
 * [build] 是**纯构造**（不连网、不探测、不读盘），可以在 `remember` 里直接调用。
 * 真正的探测发生在第一次 `list()` 时（由 `HybridFileRepository` 的降级链触发），
 * 因此不会拖慢首帧。
 */
object BrowserRepositoryFactory {

    /**
     * 降级链**第一级**的仓库：系统原生（`java.io.File` + 每次直查权限）。
     *
     * ## 1.6.1：为什么它被提到工厂里、并且**不接受** `GrantMethod`
     *
     * 用户报的真 bug：选了 Shizuku 之后，第一级拿到的是 `ShellFileRepository`
     * （`AccessModes.create(method).repository()` 的返回值），于是 Shizuku
     * 授权一取消，连**内部存储**都读不到 —— 而内部存储本来不需要任何授权，
     * 真正的 `NativeFileRepository` 从头到尾没被尝试过。
     *
     * 根因是「第一级用哪个仓库」被写成了一个**依赖用户选择**的表达式
     * （`when (method) { … }`）。只要那个表达式还在 `BrowserScreen` 里，
     * 下次重构就可能再写一遍。
     *
     * 所以这里把它变成一个**没有通道参数**的函数：
     * 签名上就不存在"按 method 换成 shell 仓库"的可能。
     * 单测 `HybridReadChainTest` 直接钉死"activeMethod=SHIZUKU 时第一级仍是
     * `NativeFileRepository`"。
     *
     * ## 为什么可能抛异常时要不带 `sdkInt` 重试一次
     *
     * `NativeFileRepository(sdkInt = AccessModes.sdkInt, …)` 在主线程读
     * `android.os.Build.VERSION.SDK_INT`。极少数 ROM / 预览环境里这一步会抛；
     * 退化成默认参数（`currentSdk()` 内部自带 try/catch）仍然能得到一个可用的仓库。
     * **兜底不能退回"某个特权仓库"**——那是这个 bug 的原始形态。
     *
     * @param sdkInt 设备 SDK（调用方从 `AccessModes.sdkInt` 取，便于测试注入）。
     * @param livePermission 实时权限读取器；**必须**传，否则权限判定会退回构造时的
     *   布尔值（F-01 的缓存陈旧问题）。
     */
    fun nativeRepository(
        sdkInt: Int = AccessModes.sdkInt,
        livePermission: () -> com.cufiles.core.NativePermission,
    ): FileRepository = runCatching {
        NativeFileRepository(sdkInt = sdkInt, livePermission = livePermission)
    }.getOrElse {
        NativeFileRepository(livePermission = livePermission)
    }

    /**
     * 装配浏览器要用的仓库。
     *
     * @param sdkInt 设备 SDK（由调用方从 `AccessModes.sdkInt` 取，便于测试注入）。
     * @param nativeFactory 原生仓库工厂（`BrowserScreen` 传
     *   [nativeRepository] 的返回值）。**它必须是系统原生**，与用户选过哪条
     *   通道无关 —— 见 [nativeRepository] 的注释。
     * @param remoteClientFactory 网络存储的客户端工厂（测试注入 fake）。
     * @param rootOnly 「仅使用 Root」的生效值；默认读
     *   `resolveRootOnlyMode(AppSettings.rootOnlyMode.value, RootAvailabilityCache.isAvailable)`。
     *   **必须**用 `resolveRootOnlyMode` 而不是存档原值 —— 否则会出现
     *   「设置页显示关、读取却只走 Root」（见 `resolveRootOnlyMode` 的注释）。
     * @param shizukuAccess Shizuku 授权结论；默认真的问 transport。
     */
    fun build(
        nativeFactory: () -> FileRepository,
        sdkInt: Int = AccessModes.sdkInt,
        remoteClientFactory: RemoteClientFactory = DefaultRemoteClientFactory,
        rootOnly: () -> Boolean = ::defaultRootOnly,
        shizukuAccess: () -> ShizukuAccess = ::defaultShizukuAccess,
        rootAvailable: () -> Boolean = { RootAvailabilityCache.isAvailable },
    ): FileRepository {
        // ── 降级链 ──
        val hybrid = HybridFileRepository(
            native = nativeFactory,
            // Shizuku / Root 仓库都走 `ShellFileRepository`（`AccessModes.create`
            // 内部就是那个），因此这两级的**文件访问语义完全一致**。
            shizuku = { AccessModes.create(GrantMethod.SHIZUKU).repository() },
            root = { AccessModes.create(GrantMethod.ROOT).repository() },
            rootOnly = rootOnly,
            shizukuPermission = shizukuAccess,
            rootAvailable = rootAvailable,
            nativeAvailable = {
                // 原生通道的可用性：有「所有文件访问权限」/ 旧版存储权限才算。
                // 注意这里**不**阻止原生尝试 —— 没有权限时 `NativeFileRepository`
                // 会返回 `PermissionDenied`，正好触发降级。这里返回 true 让原生
                // 先试一次，是为了照顾「权限刚被授予、缓存还没刷新」的情况。
                //
                // 1.6.1 复核（这一条**不能**改成 `NativePermissionProbe`）：
                // 用户报的 bug 是"Shizuku 取消授权后内部存储读不到"，若这里
                // 按权限探测去挡原生，恰恰会把"权限刚授予、探针还没跑"的用户
                // 挡在第一级门外 —— 又退回那个 bug。让原生**先试一次**、
                // 失败了由仓库层给 `PermissionDenied` 才是正确的分工：
                // 判定权限是原生仓库自己的事（它每次都直查），不是链的事。
                true
            },
        )
        // ── 两栏路由 ──
        val routed = RemoteRouterRepository(
            local = hybrid,
            clientFactory = remoteClientFactory,
        )
        // 0.1.81：压缩包只读浏览 / 解压复制（虚拟本地路径 → ArchiveReader；其余原样委托）。
        return ArchiveAwareFileRepository(routed)
    }

    /**
     * 「仅使用 Root」的生效值。
     *
     * 与设置页显示的口径**同源**（同一个 [resolveRootOnlyMode] 纯函数）：
     * 存档里可能是 `true`（用户上次有 root 时勾的），但此刻设备没有 root ——
     * 设置页显示的是**关**，读取也必须走混合模式，否则就是"UI 说关、实际只走 Root"。
     *
     * ## 为什么把 `savedValue` 做成参数，而不是在函数里直读 `AppSettings`
     *
     * `SettingsSubscriptionGuardTest` 会扫全树禁止 `AppSettings.<flow>.value`
     * 直读（那条规则防的是"UI 订阅了但没走 `collectAsState()`"）。
     * 本函数确实**不是** UI 消费者，直读在语义上是正确的 —— 但与其把它登记进
     * 那个测试的白名单（多一处需要人工维护的例外），不如把读值这一步留在
     * **调用点**（`BrowserScreen`，那里本来就在 Composable 里，
     * 可以用 `collectAsState()` 顺带订阅）。
     *
     * 好处不只是"绕过检查"：调用点订阅之后，用户**改开关时列表会立刻按新模式重读**
     * —— 直读做不到这一点（普通字段不驱动重组）。
     *
     * @param savedValue 存档里的开关值（由调用方从
     *   `AppSettings.rootOnlyMode.collectAsState()` 取）。
     * @param rootAvailable Root 当前是否可用（默认读缓存，不 fork `su`）。
     */
    fun resolveRootOnly(
        savedValue: Boolean,
        rootAvailable: Boolean = RootAvailabilityCache.isAvailable,
    ): Boolean = resolveRootOnlyMode(enabled = savedValue, rootAvailable = rootAvailable)

    /**
     * 「仅使用 Root」的生效值，**不订阅**设置。
     *
     * 只给"不在组合树里"的调用方用（例如后台任务、测试）。
     * UI 侧请用 [resolveRootOnly] 并把 `collectAsState()` 的值传进来 ——
     * 那样改开关才会立刻生效。
     */
    fun defaultRootOnly(): Boolean = resolveRootOnly(savedValue = AppSettings.rootOnlyMode.value)

    private const val TAG = "BrowserRepo"

    /**
     * Shizuku 授权结论的默认实现。
     *
     * 用 `ShizukuShellTransport.permissionDetail()` 而不是 `hasPermission()`：
     * 后者把「明确未授权」与「问不出来」折成同一个 `false`，而降级链对两者的
     * 处置不同（前者跳过、后者也跳过，但日志与诊断要区分）。
     * 关键是 `explicit` —— 它保证「问不出来」**不会**被当成"需要授权"。
     */
    fun defaultShizukuAccess(): ShizukuAccess {
        // ⚠️ **必须先确认 binder 真的在**。
        //
        // `Shizuku.checkSelfPermission()` 在 binder 不存在时**不一定抛异常**：
        // SDK 的字节码是 `if (permissionGranted) return GRANTED;
        // else return requireService().checkSelfPermission()` —— 而在
        // `requireService()` 返回一个"空"服务时（JVM 单测里 `android.jar` 全是桩，
        // 返回 0；某些 ROM 上服务被裁掉时同理），它会返回 **0**，
        // 而 `PackageManager.PERMISSION_GRANTED == 0` —— 于是"没有 binder"
        // 被误判成"已授权"。
        //
        // 后果非常具体：降级链会拿这个假的 Granted 去真的调用 Shizuku 仓库，
        // 而那一步必然失败并可能触发一次多余的授权交互。这正是用户说的
        // 「不要重复授权（尤其是 Shizuku）」要防的事。
        //
        // 因此这里先问一个**不依赖 SDK 内部状态**的事实：binder 在不在。
        // `Shizuku.pingBinder()` 在 JVM 单测里会抛（`android.os` 是桩），
        // 由下面的 catch 折成 Unknown —— 正是我们想要的保守结论。
        val binderAlive = try {
            rikka.shizuku.Shizuku.pingBinder()
        } catch (t: Throwable) {
            PrivilegeLog.debug(TAG, "Shizuku binder 探测不可用（判为未知，不弹窗）")
            false
        }
        if (!binderAlive) return ShizukuAccess.Unknown

        val detail = try {
            ShizukuShellTransport().permissionDetail()
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "Shizuku 授权查询失败（判为未知，不弹窗）", t)
            return ShizukuAccess.Unknown
        }
        // 0.1.66：binder 已经 ping 通、但结论 explicit=false（attachApplication 尚未完成 /
        // 查询暂时失败）是「连接中」，不是「未授权」。降级链会把它当作可尝试的 Shizuku
        // 级别（其内部 exec 自会等待 attach，且不会触发授权窗）；若折成 Unknown 被跳过，
        // 用户激活了 Shizuku 却在 Android/data 上直接失败。binder 不在时上面已返回 Unknown。
        if (!detail.explicit) return ShizukuAccess.Pending
        return shizukuAccessOf(detail.state.name, detail.explicit)
    }

    /**
     * 点侧栏里的一条网络存储后要执行的完整动作。
     *
     * 抽成函数是为了让**所有入口**（侧栏点击、动作面板的「连接并打开」、
     * 将来的收藏夹）走同一条路径 —— 否则必然出现"从侧栏点能连、从别处点不连"。
     *
     * @param config 目标网络存储。
     * @param factory 客户端工厂（测试注入）。
     * @return 成功时给出应导航到的位置；失败时给出面向用户的文案。
     */
    suspend fun openRemoteStore(
        config: RemoteConfig,
        factory: RemoteClientFactory = DefaultRemoteClientFactory,
    ): Result<com.cufiles.core.FileLocation> {
        // 先记激活项：`RemoteRouterRepository` 靠它决定 RemotePath 归谁。
        // 顺序放在 connect 之前 —— 即使 connect 失败，用户"选中的是这条"
        // 这个事实也是对的（他改完凭证再点一次就会连上）。
        RemoteStoreStore.setActive(config.id)
        return when (val result = RemoteConnectionManager.connectWith(factory, config)) {
            is RemoteConnectResult.Ok ->
                // 用服务器给的**实际**根目录（vsftpd 的 chroot 会让它与配置不同）。
                Result.success(com.cufiles.data.remote.remoteRootLocation(config, result.root))
            is RemoteConnectResult.Failed -> Result.failure(
                IllegalStateException(result.message),
            )
        }
    }

    /**
     * 取消一条后台连接，并返回「该栏位应该切回哪里」。
     *
     * 用户原话：*「可以取消连接，取消后对应栏位切到设备存储」*。
     *
     * @return 取消成功后应导航到的位置（设备存储根）；本来就没有这条连接时返回 `null`
     *   （调用方不必导航）。
     */
    suspend fun closeRemoteStore(config: RemoteConfig): com.cufiles.core.FileLocation? {
        val removed = RemoteConnectionManager.disconnect(config.id) ?: return null
        // 取消的正是激活项时清掉它，否则路由仓库会拿着一个没有连接的配置
        // 去列目录，每次都触发自动重连。
        if (RemoteStoreStore.activeConfig.value?.id == removed.config.id) {
            RemoteStoreStore.setActive(null)
        }
        return com.cufiles.core.FileLocation.LocalPath.of(com.cufiles.core.Paths.PRIMARY_STORAGE)
    }
}
