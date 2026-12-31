package com.cufiles.core

import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ShizukuPermission
import com.cufiles.data.ShizukuPermissionDetail
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权策略探测测试。
 *
 * 核心要求有两条：
 * 1. 在没有 Shizuku / Root / Device Owner 的普通设备（含模拟器）上，
 *    `probe()` 必须返回 `Unavailable` 而**不崩溃**、不阻塞、不联网；
 * 2. 三种特权通道的 `repository()` 必须是**真正走该通道**的仓库
 *    （[com.cufiles.data.ShellFileRepository]），而不是「授权成功但仍走原生权限」
 *    的占位实现。
 *
 * 注意：这些是 JVM 单测，没有真实 Android 运行时。`Shizuku.pingBinder()` 等
 * 调用在本环境下会抛异常（stub 实现返回默认值 / 抛
 * `RuntimeException("Stub!")`），而 `probe()` 的契约就是「永不抛」——
 * 因此这里同时也在验证这个契约。
 */
class GrantStrategiesTest {

    @Test
    fun `native strategy is available when all-files access is granted`() = runBlocking {
        val strategy = NativeGrantStrategy(33) { NativePermission.MANAGE_ALL }
        assertEquals(GrantAvailability.Available, strategy.probe())
        assertEquals(GrantResult.Granted, strategy.requestGrant())
        assertEquals(GrantMethod.NATIVE, strategy.method)
        assertNotNull(strategy.repository())
    }

    @Test
    fun `native strategy needs a request when permission is missing`() = runBlocking {
        val strategy = NativeGrantStrategy(33) { NativePermission.NONE }
        assertEquals(GrantAvailability.NeedsRequest, strategy.probe())
        assertTrue(strategy.probe().isUsable)
        assertTrue(strategy.requestGrant() is GrantResult.Denied)
    }

    @Test
    fun `native strategy accepts the legacy channel on old sdk`() = runBlocking {
        val strategy = NativeGrantStrategy(29) { NativePermission.LEGACY_READ }
        assertEquals(GrantAvailability.Available, strategy.probe())
    }

    @Test
    fun `native policy requires all-files access on api 30 plus`() {
        assertTrue(NativePermissionPolicy.usesManageAllChannel(30))
        assertFalse(NativePermissionPolicy.usesManageAllChannel(29))
        assertFalse(NativePermissionPolicy.granted(33, NativePermission.LEGACY_READ))
        assertTrue(NativePermissionPolicy.granted(33, NativePermission.MANAGE_ALL))
        assertTrue(NativePermissionPolicy.granted(29, NativePermission.LEGACY_READ))
        assertFalse(NativePermissionPolicy.granted(29, NativePermission.NONE))
        assertEquals("所有文件访问权限", NativePermissionPolicy.requiredPermissionLabel(33))
        assertEquals("存储读写权限", NativePermissionPolicy.requiredPermissionLabel(29))
    }

    @Test
    fun `shizuku probe never throws without context`() = runBlocking {
        // 没有 Context：探测链第一档就走不下去，必须返回 Unavailable 而不是抛异常。
        val strategy = ShizukuGrantStrategy(context = null)
        val availability = strategy.probe()
        assertTrue(availability is GrantAvailability.Unavailable)
        assertFalse(availability.isUsable)
        assertTrue(strategy.requestGrant() is GrantResult.Denied)
    }

    @Test
    fun `shizuku repository is a real shell repository`() {
        val repository = ShizukuGrantStrategy(context = null).repository()
        // 关键断言：**不是**占位实现。授权通道必须真的有自己的文件通道。
        assertTrue(
            "Shizuku 的 repository 必须是 ShellFileRepository，实际是 $repository",
            repository is com.cufiles.data.ShellFileRepository,
        )
        assertTrue(repository.toString().contains("Shizuku"))
    }

    /**
     * 用户反馈 ②「已授权仍报 Permission Denial」的守卫契约。
     *
     * 截图 002.jpg 的原文是
     * `Permission Denial: newProcess from pid=… requires permission`，
     * 由 Shizuku **服务端**（`rikka.shizuku.server.c.J`）在 `newProcess` 开头抛出。
     *
     * 本测试钉死两件事：
     * 1. 在 JVM 单测环境（没有真实 binder）下，`exec` 必须**失败得干净**：
     *    抛 `ShellException` 而不是让 `SecurityException` 冒泡 —— 仓库层只认
     *    `ShellException` 才会把它翻译成可读的 `FileOperationError`。
     * 2. 失败文案里**不能**出现服务端那句英文原文。用户看到的不该是
     *    `Permission Denial: newProcess from pid=…`，而是一句能行动的中文。
     *
     * 真机上的正向路径（授权后真的列出目录）见 docs/T1-SHIZUKU-FIX.md 的实机证据 ——
     * 那一条 JVM 单测无法覆盖。
     */
    @Test
    fun `shizuku transport surfaces authorization problems as ShellException not raw binder text`() =
        runBlocking {
            val transport = com.cufiles.data.ShizukuShellTransport()
            val failure = runCatching { transport.exec("id") }.exceptionOrNull()
            assertNotNull("通道不可用时必须抛异常而不是返回结果", failure)
            assertTrue(
                "仓库层只翻译 ShellException，实际抛出 ${failure!!::class.java.name}",
                failure is com.cufiles.data.ShellException,
            )
            val message = failure.message ?: ""
            assertFalse(
                "不得把服务端原文 'Permission Denial' 透传给用户：$message",
                message.contains("Permission Denial", ignoreCase = true),
            )
            assertFalse(
                "不得把 'requires permission' 透传给用户：$message",
                message.contains("requires permission", ignoreCase = true),
            )
        }

    @Test
    fun `dhizuku probe never throws without context`() = runBlocking {
        val strategy = DhizukuGrantStrategy(context = null)
        val availability = strategy.probe()
        assertTrue(availability is GrantAvailability.Unavailable)
        assertTrue(strategy.requestGrant() is GrantResult.Denied)
    }

    @Test
    fun `dhizuku repository is a real shell repository`() {
        val repository = DhizukuGrantStrategy(context = null).repository()
        assertTrue(
            "Dhizuku 的 repository 必须是 ShellFileRepository，实际是 $repository",
            repository is com.cufiles.data.ShellFileRepository,
        )
        assertTrue(repository.toString().contains("Dhizuku"))
    }

    @Test
    fun `root probe reports a concrete reason instead of a generic one`() = runBlocking {
        // 用一个**不存在**的 su 路径，模拟「设备没有 root」。
        val strategy = RootGrantStrategy(suPath = "/nonexistent/su-does-not-exist")
        val availability = strategy.probe()
        assertTrue(availability is GrantAvailability.Unavailable)
        // 原因必须具体到路径，而不是笼统的「不可用」。
        assertTrue(
            "原因应包含路径，实际：${availability.describe()}",
            availability.describe().contains("/nonexistent/su-does-not-exist"),
        )
        assertTrue(strategy.requestGrant() is GrantResult.Denied)
    }

    @Test
    fun `root repository is a real shell repository`() {
        val repository = RootGrantStrategy().repository()
        assertTrue(
            "Root 的 repository 必须是 ShellFileRepository，实际是 $repository",
            repository is com.cufiles.data.ShellFileRepository,
        )
        assertTrue(repository.toString().contains("su"))
    }

    @Test
    fun `probe all never throws and covers every method`() = runBlocking {
        AccessModes.resetForTest(
            sdkInt = 36,
            nativePermission = NativePermission.MANAGE_ALL,
        )
        val results = AccessModes.probeAll()
        assertEquals(GrantMethod.entries.size, results.size)
        assertEquals(GrantAvailability.Available, results[GrantMethod.NATIVE])
        // 没有 Context 时三条特权通道都必须如实报「不可用」。
        assertTrue(results[GrantMethod.SHIZUKU] is GrantAvailability.Unavailable)
        assertTrue(results[GrantMethod.DHIZUKU] is GrantAvailability.Unavailable)
        assertTrue(results[GrantMethod.ROOT] is GrantAvailability.Unavailable)
    }

    @Test
    fun `every access mode yields a non-null repository`() {
        AccessModes.resetForTest(sdkInt = 36)
        GrantMethod.entries.forEach { method ->
            val repository: FileRepository = AccessModes.create(method).repository()
            assertNotNull(repository)
        }
    }

    @Test
    fun `every access mode yields a repository that can actually be used`() {
        // 0.3.0 的底线：四条通道**没有一个**是 UnsupportedFileRepository。
        // 早先 Shizuku / Dhizuku / Root 都返回占位实现，授权成功后依然读不到文件。
        AccessModes.resetForTest(sdkInt = 36)
        GrantMethod.entries.forEach { method ->
            val repository = AccessModes.create(method).repository()
            assertFalse(
                "$method 仍然是占位仓库，授权不会真的生效",
                repository is com.cufiles.data.UnsupportedFileRepository,
            )
        }
    }

    @Test
    fun `availability describe covers all three states`() {
        assertEquals("已授权", GrantAvailability.Available.describe())
        assertEquals("待授权", GrantAvailability.NeedsRequest.describe())
        assertEquals("未安装", GrantAvailability.Unavailable("未安装").describe())
    }

    @Test
    fun `unsupported repository fails gracefully instead of throwing`() = runBlocking {
        // 占位实现仍被保留（供将来新增通道时先用），行为契约不变。
        val repository = com.cufiles.data.UnsupportedFileRepository(GrantMethod.SHIZUKU)
        val result = repository.list(FileLocation.LocalPath("/"))
        assertTrue(result.isFailure)
        assertEquals(com.cufiles.data.FileOperationError.PermissionDenied, result.errorOrNull)
        assertFalse(repository.existsAsDirectory(FileLocation.LocalPath("/")))
        assertTrue(repository.list(FileLocation.LocalPath("/")) is FileResult.Failed)
    }

    // -----------------------------------------------------------------
    // Shizuku 包可见性回归（用户反馈：装了 Shizuku 却显示「未安装」）
    // -----------------------------------------------------------------

    /**
     * 用户反馈的原 bug：Android 11+ 上 `getPackageInfo("moe.shizuku.privileged.api")`
     * 在 manifest 缺 `<queries>` 时**必然**抛 NameNotFoundException，
     * 旧判定链把「包不可见」当成「没装」，于是装了且在跑的 Shizuku 也显示「未安装」。
     *
     * 这里钉死不变式：**binder 活着时，`installed` 的值不影响任何结论。**
     */
    @Test
    fun `package visibility failure can never turn a live binder into not installed`() {
        listOf(true, false).forEach { installed ->
            val available = ShizukuAvailabilityPolicy.decide(
                binderAlive = true,
                installed = installed,
                version = 13,
                permissionGranted = true,
            )
            assertEquals("installed=$installed 时 binder 通必须判为可用", GrantAvailability.Available, available)

            val needsRequest = ShizukuAvailabilityPolicy.decide(
                binderAlive = true,
                installed = installed,
                version = 13,
                permissionGranted = false,
            )
            assertEquals(
                "installed=$installed 时 binder 通必须判为待授权",
                GrantAvailability.NeedsRequest,
                needsRequest,
            )

            val badVersion = ShizukuAvailabilityPolicy.decide(
                binderAlive = true,
                installed = installed,
                version = -1,
                permissionGranted = true,
            )
            // 0.8.0 改口：**已授权 + binder 通 ⇒ 可用**，不管版本号能不能读到。
            //
            // 旧断言要求这里报「服务未运行」，那正是「每次都请求授权」的成因
            // （详见 ShizukuAvailabilityPolicy 的类注释第 2 条：服务端 getVersion
            // 是权限门控的，未授权必然 -1，所以它无法区分"服务没跑"与"没授权"）。
            assertEquals(
                "installed=$installed 时已授权必须判为可用（版本号不参与判定）：${badVersion.describe()}",
                GrantAvailability.Available,
                badVersion,
            )
        }
    }

    /**
     * 0.8.0（用户反馈「每次都请求授权」）的核心回归。
     *
     * 旧判定链是 `version <= 0 → Unavailable("服务未运行（版本读取失败）")`，
     * 而服务端 `getVersion` 是**权限门控**的（`rikka.shizuku.server.c.w()` 第一句
     * 就是 `requirePermission("getVersion")`），所以「未授权」在客户端**必然**
     * 表现为 `getVersion() == -1`。旧代码把 -1 当成「服务没跑」，于是：
     * - 给用户的诊断是错的（叫他去重启一个正常的服务）；
     * - `requestGrant()` 里 `probe() == Available` 永远不成立 → **每次都弹窗**。
     *
     * 现在钉死：**未授权 + binder 通 ⇒ NeedsRequest**，无论版本号是多少。
     * NeedsRequest 正是「该弹窗」的唯一合法状态 —— 其它状态都不该触发弹窗。
     */
    @Test
    fun `binder alive without permission is always needs-request regardless of version`() {
        listOf(-1, 0, 13, 99).forEach { version ->
            val availability = ShizukuAvailabilityPolicy.decide(
                binderAlive = true,
                installed = true,
                version = version,
                permissionGranted = false,
            )
            assertEquals(
                "version=$version 时未授权必须判为 NeedsRequest（否则授权页无从发起）：${availability.describe()}",
                GrantAvailability.NeedsRequest,
                availability,
            )
        }
    }

    /**
     * 已授权时 `probe()` 的结论必须是 `Available` —— 这是「已授权就直接用、
     * 不再弹窗」在**判定层**的保证。
     *
     * 这里覆盖所有会让版本号读不到的输入，因为那正是线上"每次都弹窗"的触发条件。
     */
    @Test
    fun `granted binder is available even when version is unreadable`() {
        listOf(-1, 0).forEach { version ->
            val availability = ShizukuAvailabilityPolicy.decide(
                binderAlive = true,
                installed = true,
                version = version,
                permissionGranted = true,
            )
            assertEquals(
                "version=$version 时已授权必须是 Available：${availability.describe()}",
                GrantAvailability.Available,
                availability,
            )
            // Available 的文案就是「已授权」，UI 据此点亮勾选并允许直接下一步。
            assertEquals("已授权", availability.describe())
        }
    }

    @Test
    fun `binder alive with unreadable version and no permission never claims service is stopped`() {
        // binder 通 = 服务一定在跑。此时报「服务未运行」是**事实错误**，
        // 会把用户引去重启服务，而真正要做的只是点一下授权。
        val availability = ShizukuAvailabilityPolicy.decide(
            binderAlive = true,
            installed = true,
            version = -1,
            permissionGranted = false,
        )
        assertFalse(
            "binder 通时不得报「服务未运行」/「未运行」：${availability.describe()}",
            availability.describe().contains("未运行"),
        )
        assertFalse("binder 通时不得报「未安装」：${availability.describe()}", availability.describe().contains("未安装"))
        assertEquals(GrantAvailability.NeedsRequest, availability)
    }

    // -----------------------------------------------------------------
    // 0.9.0：binder 到达时序 —— 「软件内显示未授权」的真根因
    // -----------------------------------------------------------------

    /**
     * **核心回归**：binder 还在投递路上（窗口内）时，**不得**报「服务未运行」。
     *
     * Shizuku 的 binder 由服务通过 provider **异步反投**到本进程，实测约 4ms
     * （见 [com.cufiles.data.ShizukuBinderBridge] 的类注释）。冷启动首帧正好落在
     * 这个窗口里，而旧代码在这里给出的是
     * `Unavailable("Shizuku 已安装但服务未运行")` —— **两处都不对**：
     *
     * 1. 服务明明在跑（只是 binder 还没到本进程），说「未运行」是事实错误；
     * 2. 用户被引向「重启 Shizuku」，而他真正要做的只是等几毫秒。
     *
     * 现在这一档必须是 [GrantAvailability.Connecting]：文案是「正在连接服务」，
     * 并且 UI 会把「授权」按钮置灰（连接中再发一次 requestPermission
     * 会额外拉一个毫无意义的弹窗 —— 那正是「每次都要授权」的观感）。
     */
    @Test
    fun `pending binder is connecting not service-stopped`() {
        val availability = ShizukuAvailabilityPolicy.decide(
            binderAlive = false,
            installed = true,
            version = 0,
            permissionGranted = false,
            binderPending = true,
        )
        assertEquals(
            "binder 在投递窗口内时必须报「正在连接」，不能报「未运行」：${availability.describe()}",
            GrantAvailability.Connecting,
            availability,
        )
        assertEquals("正在连接服务", availability.describe())
        // 用户可以先选中它（连接好后直接可用），但状态文案不是「已授权」。
        assertTrue("连接中应当允许用户选中（isUsable）", availability.isUsable)
        assertFalse(
            "连接中不得显示「未授权」之类会引导重复授权的文案：${availability.describe()}",
            availability.describe().contains("未授权"),
        )
    }

    /** 窗口过了仍是 binder 不在 ⇒ 落回「装了没启动」，不再假装在连接。 */
    @Test
    fun `expired window falls back to installed-but-stopped`() {
        val availability = ShizukuAvailabilityPolicy.decide(
            binderAlive = false,
            installed = true,
            version = 0,
            permissionGranted = false,
            binderPending = false,
        )
        assertTrue(availability is GrantAvailability.Unavailable)
        assertTrue(
            "窗口过了必须如实说「已安装但服务未运行」：${availability.describe()}",
            availability.describe().contains("已安装") && availability.describe().contains("未运行"),
        )
    }

    /**
     * `binderPending` **不能**污染 binder 已通时的任何结论。
     *
     * 这是一条防御性断言：将来若有人在 `probe()` 里把 pending 的来源接错
     * （例如接到「是否刚启动」而不是「binder 是否缺失」），这条会立刻失败。
     */
    @Test
    fun `pending flag never affects a live binder`() {
        listOf(true, false).forEach { pending ->
            assertEquals(
                "binder 通 + 已授权 ⇒ Available（pending=$pending 不得干扰）",
                GrantAvailability.Available,
                ShizukuAvailabilityPolicy.decide(
                    binderAlive = true,
                    installed = true,
                    version = 13,
                    permissionGranted = true,
                    binderPending = pending,
                ),
            )
            assertEquals(
                "binder 通 + 未授权 ⇒ NeedsRequest（pending=$pending 不得干扰）",
                GrantAvailability.NeedsRequest,
                ShizukuAvailabilityPolicy.decide(
                    binderAlive = true,
                    installed = true,
                    version = 13,
                    permissionGranted = false,
                    binderPending = pending,
                ),
            )
        }
    }

    /**
     * 0.1.66：binder 已通但 attach 尚未完成时，授权结论是「正在连接」而不是
     * 「待授权」—— 否则启动健康检查会把明明已授权的 Shizuku 误报成「授权失效」。
     */
    @Test
    fun `attach window with a live binder is reported as connecting`() {
        val availability = ShizukuAvailabilityPolicy.decide(
            binderAlive = true,
            installed = true,
            version = 13,
            permissionGranted = false,
            binderPending = false,
            attachPending = true,
        )
        assertEquals(GrantAvailability.Connecting, availability)
        assertTrue(availability.isUsable)
        assertFalse(availability is GrantAvailability.Available)
    }

    /** 「正在连接」不得被判成「未安装」—— 那会让用户去重装 Shizuku。 */
    @Test
    fun `connecting is never reported as not installed`() {
        val availability = ShizukuAvailabilityPolicy.decide(
            binderAlive = false,
            installed = false,
            version = 0,
            permissionGranted = false,
            binderPending = true,
        )
        assertEquals(GrantAvailability.Connecting, availability)
        assertFalse(
            "连接中不得说「未安装」：${availability.describe()}",
            availability.describe().contains("未安装"),
        )
    }

    @Test
    fun `installed but not running is distinguished from truly absent`() {
        val installedOnly = ShizukuAvailabilityPolicy.decide(
            binderAlive = false,
            installed = true,
            version = 0,
            permissionGranted = false,
        )
        assertTrue(installedOnly is GrantAvailability.Unavailable)
        assertTrue(
            "应明确说「装了但没启动」：${installedOnly.describe()}",
            installedOnly.describe().contains("已安装") && installedOnly.describe().contains("未运行"),
        )

        val absent = ShizukuAvailabilityPolicy.decide(
            binderAlive = false,
            installed = false,   // 包不可见 / 真没装，两种情况文案相同
            version = 0,
            permissionGranted = false,
        )
        assertEquals("未安装 Shizuku", absent.describe())
    }

    @Test
    fun `not installed path is never marked usable`() {
        // 「未安装」必须是 Unavailable（isUsable == false），否则 UI 会让用户点一个
        // 永远不会有反应的授权按钮。
        val absent = ShizukuAvailabilityPolicy.decide(
            binderAlive = false,
            installed = false,
            version = 0,
            permissionGranted = false,
        )
        assertFalse(absent.isUsable)
    }
}

/**
 * 用户反馈 ①「更新后 Shizuku 已授权却重新弹授权窗」的**唯一判据**。
 *
 * ## 为什么必须用纯函数钉死
 *
 * 这个 bug 只在真机上、且只在「binder 还没 attach 完」的那几毫秒里出现。
 * 靠人眼复现几乎不可能，靠 `adb install -r` 也不稳定。但它**不是**竞态本身的错 ——
 * 竞态是 binder 的固有属性，任何客户端都消不掉。真正错的是**我们的判定**：
 * 把「问不出来」当成了「没授权」。
 *
 * 因此这里把判定抽成 `ShizukuGrantPolicy.nextStep`，逐格断言。
 * 只要这些格子不变，弹窗就**不可能**在已授权的设备上出现。
 *
 * ## 判定表的完整覆盖
 *
 * 每个 `(detail, binderAlive, binderPending)` 组合都要断言。特别关注
 * **「未知」的两种来源**（`Pending` 与 `unknown`）—— 它们都不得落到
 * `RequestPermission`。
 */
class ShizukuGrantPolicyTest {

    private fun detail(state: ShizukuPermission, explicit: Boolean) =
        ShizukuPermissionDetail(state, explicit)

    /**
     * **核心不变式**：已明确授权时，无论 binder 处于什么状态，都必须 `Granted`。
     *
     * 这是反馈 ① 的正面表述。覆盖安装后 binder 会重新投递，此时
     * `binderAlive=false` + `binderPending=true` 是最常见的组合 ——
     * 旧代码在那一瞬间会判成「未授权」并弹窗。
     */
    @Test
    fun `explicitly granted always wins regardless of binder state`() {
        listOf(
            true to true,
            true to false,
            false to true,
            false to false,
        ).forEach { (binderAlive, binderPending) ->
            assertEquals(
                "已明确授权时（binderAlive=$binderAlive, pending=$binderPending）必须直接放行，零弹窗",
                ShizukuGrantStep.Granted,
                ShizukuGrantPolicy.nextStep(
                    detail = detail(ShizukuPermission.Granted, explicit = true),
                    binderAlive = binderAlive,
                    binderPending = binderPending,
                ),
            )
        }
    }

    /**
     * **反馈 ① 的真根因**：`checkSelfPermission` 抛异常 → 结论未知。
     *
     * 旧代码把这一档折成 `Denied`（布尔口径），于是「不知道」= 「没授权」，
     * 一路走到 `Shizuku.requestPermission()` —— 而那个调用**没有幂等短路**
     * （服务端无条件 `startActivity(RequestPermissionActivity)`）。
     *
     * 这里钉死：**结论未知时，只要 binder 还在（或仍在宽限窗口内），就必须 `Await`。**
     * 宁可让用户等 1.5 秒，也不能弹一个毫无意义的授权窗。
     */
    @Test
    fun `unknown verdict with a live binder must never request permission`() {
        listOf(
            "binder 通" to (true to false),
            "binder 在窗口内" to (false to true),
        ).forEach { (label, binder) ->
            val step = ShizukuGrantPolicy.nextStep(
                detail = ShizukuPermissionDetail.unknown(),
                binderAlive = binder.first,
                binderPending = binder.second,
            )
            assertEquals("$label 时结论未知必须等待，不得弹窗", ShizukuGrantStep.Await, step)
        }
    }

    /**
     * `Pending`（binder 在投递、窗口内）同样不得弹窗。
     *
     * 这一档在 0.9.0 已经存在，但当时 `requestGrant()` 并没有用它 ——
     * 它只判 `hasPermission()`（布尔），`Pending` 被 `hasPermission()` 折成了 `false`。
     */
    @Test
    fun `pending is awaited not requested`() {
        assertEquals(
            ShizukuGrantStep.Await,
            ShizukuGrantPolicy.nextStep(
                detail = ShizukuPermissionDetail.Pending,
                binderAlive = false,
                binderPending = true,
            ),
        )
    }

    /** 明确未授权 + binder 通 = **唯一**允许弹窗的组合。 */
    @Test
    fun `explicit denial with a live binder is the only path that may prompt`() {
        assertEquals(
            ShizukuGrantStep.RequestPermission,
            ShizukuGrantPolicy.nextStep(
                detail = detail(ShizukuPermission.Denied, explicit = true),
                binderAlive = true,
                binderPending = false,
            ),
        )
    }

    /**
     * 明确未授权 + binder 不通 + 窗口已过：弹窗弹不出来，如实说「服务未运行」。
     *
     * 这一档必须与 `RequestPermission` 分开：服务真的没跑时，
     * 拉起 `RequestPermissionActivity` 只会失败（或什么也不发生），
     * 用户会以为「点了没反应」。
     */
    @Test
    fun `explicit denial without a binder is unavailable not a prompt`() {
        assertEquals(
            ShizukuGrantStep.Unavailable,
            ShizukuGrantPolicy.nextStep(
                detail = detail(ShizukuPermission.Denied, explicit = true),
                binderAlive = false,
                binderPending = false,
            ),
        )
    }

    /** 结论未知 + binder 确实不在（窗口已过）：如实说不可用，仍**不**弹窗。 */
    @Test
    fun `unknown verdict with a dead binder is unavailable not a prompt`() {
        assertEquals(
            ShizukuGrantStep.Unavailable,
            ShizukuGrantPolicy.nextStep(
                detail = ShizukuPermissionDetail.unknown(),
                binderAlive = false,
                binderPending = false,
            ),
        )
    }

    /**
     * **反向穷举**：整张判定表里，`RequestPermission` 只能由
     * 「明确 Denied + binder 通」这一个格子产生。
     *
     * 这是本条修复的**总闸**。任何人往判定表里加分支时，只要这一条还绿，
     * 就不可能悄悄让「未知」重新变成弹窗 —— 而这正是反馈 ① 复发的唯一途径。
     */
    @Test
    fun `request permission is reachable only from an explicit denial with a live binder`() {
        val details = listOf(
            "Granted/明确" to detail(ShizukuPermission.Granted, explicit = true),
            "Denied/明确" to detail(ShizukuPermission.Denied, explicit = true),
            "Denied/未知" to ShizukuPermissionDetail.unknown(),
            "Pending/未知" to ShizukuPermissionDetail.Pending,
        )
        val binderStates = listOf(
            "通" to (true to false),
            "窗口内" to (false to true),
            "不通" to (false to false),
        )
        val prompting = mutableListOf<String>()
        details.forEach { (detailLabel, d) ->
            binderStates.forEach { (binderLabel, b) ->
                val step = ShizukuGrantPolicy.nextStep(
                    detail = d,
                    binderAlive = b.first,
                    binderPending = b.second,
                )
                if (step == ShizukuGrantStep.RequestPermission) {
                    prompting += "$detailLabel + binder=$binderLabel"
                }
            }
        }
        assertEquals(
            "只有「明确未授权 + binder 通」才允许弹窗，实际会弹的组合：$prompting",
            listOf("Denied/明确 + binder=通"),
            prompting,
        )
    }

    /** 重试预算必须小到用户可接受：总等待不超过宽限窗口的量级。 */
    @Test
    fun `retry budget stays within the grace window`() {
        val total = ShizukuGrantPolicy.RETRY_ATTEMPTS * ShizukuGrantPolicy.RETRY_WINDOW_MS
        assertTrue(
            "重问总预算 ${total}ms 太长：用户会以为卡死",
            total <= com.cufiles.data.ShizukuBinderBridge.GRACE_WINDOW_MS * 2,
        )
        assertTrue("至少要重问一次（单次容易撞上 attach 窗口）", ShizukuGrantPolicy.RETRY_ATTEMPTS >= 1)
    }
}
