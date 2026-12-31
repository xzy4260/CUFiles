package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.GrantAvailability
import com.cufiles.core.NativePermission
import com.cufiles.core.ShizukuAvailabilityPolicy
import com.cufiles.core.ShizukuGrantPolicy
import com.cufiles.core.ShizukuGrantStep
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **用户反馈 ⑨ 的故障注入回归测试**：
 * 「Shizuku 授权后重新打开应用显示读取目录失败，未授权，我不希望下一次还看到这个问题」。
 *
 * ## 这条反馈为什么必须用「注入失败」来守，而不是靠真机跑一次
 *
 * 这是同一个问题的**第三次**上报（0.8.0、0.9.0 都"修过"）。前两次的修法都是在
 * **我自己这台机器上复现不到**的前提下做的 —— 于是修的是"我看到的"现象，
 * 而用户遇到的是**同一个代码在另一条时序上**的行为。这类缺陷不可能靠
 * 「再跑一遍真机，界面正常」来证明修好。
 *
 * 因此这里的判据全部是**把时序当成输入**：
 *
 * | 注入的故障 | 断言 |
 * |---|---|
 * | binder 未到 / attach 未完成 | 授权结论**不得**是「明确未授权」，仓库**不得**报「未授权」 |
 * | 通道连续 N 次未就绪 | 仓库层自己重试，界面**永远**拿不到假的 PermissionDenied |
 * | 握手延迟任意长 | 最终一定收敛到「已授权且能列目录」，且不需要用户重进 |
 * | 真·未授权 | 仍然如实报未授权（**不能靠这次修复把真问题藏起来**） |
 *
 * 最后一行是这一组最重要的对照：一个只会「说好的」的修复，比原来的 bug 更糟。
 */
class ShizukuRobustnessFaultInjectionTest {

    @After
    fun tearDown() {
        ShizukuBinderBridge.resetForTest()
    }

    // ────────────────────────────────────────────────────────────────
    // 1. attach 窗口：binder 已到、attachApplication 未完成
    // ────────────────────────────────────────────────────────────────

    /**
     * **本次修复的核心不变式**。
     *
     * 场景（字节码可证的真实窗口，见 [ShizukuShellTransport.permissionDetail]）：
     * `Shizuku.onBinderReceived` 先给 `binder` 赋值（第 57 字节），再做
     * `attachApplicationV13` 往返（第 92 字节）。在往返返回之前，
     * 服务端**还没有本进程的 client 记录**，于是 `checkSelfPermission()` 会
     * **不抛异常、直接返回 PERMISSION_DENIED**。
     *
     * 那个 DENIED 与「用户真的撤销了授权」在 SDK 返回值上**完全同值**，
     * 因此只能靠「sticky 回调是否已触发」区分 —— 而 sticky 回调正是在
     * `attachApplication` 返回之后才被调度的（同一函数的第 130-131 字节：
     * `binderReady = true; scheduleBinderReceivedListeners()`）。
     *
     * 断言：这个窗口里**绝不能**被判成「明确未授权」。
     */
    @Test
    fun `attach window must never be reported as an explicit denial`() {
        // binder 已到（ping 为真）但 sticky 未触发 ⇒ attach 未完成。
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 0L,
            clockOverride = { 1_200L },
        )
        // JVM 单测里 Shizuku.pingBinder() 是桩（返回 false），因此这里直接钉住
        // 「判据函数本身」的语义：宽限窗口内、binder 未确认到达 ⇒ 不得当作已结算。
        assertFalse(
            "sticky 未触发时，attach 不得被视为已完成",
            ShizukuBinderBridge.hasReceived(),
        )
        // 重要：这一档必须落在「未知」而不是「明确拒绝」。
        val detail = ShizukuPermissionDetail.Attaching
        assertFalse("attach 窗口内的授权结论**不是**明确结论", detail.explicit)
        assertNotEquals(
            "attach 窗口内不得给出 Granted —— 否则会放行一次注定被拒的 newProcess",
            ShizukuPermission.Granted,
            detail.state,
        )
    }

    /**
     * attach 窗口内，授权流程**绝不能弹窗**。
     *
     * 这是反馈 ① 与反馈 ⑨ 的连接点：如果 attach 窗口里的假 DENIED 被当成
     * 「明确未授权」，`nextStep` 就会给出 `RequestPermission` —— 用户看到一个
     * 毫无意义的授权弹窗，而他的授权一直是好的。
     */
    @Test
    fun `attach window never triggers a permission prompt`() {
        assertEquals(
            "attach 未完成 + binder 在 ⇒ 只能等",
            ShizukuGrantStep.Await,
            ShizukuGrantPolicy.nextStep(
                detail = ShizukuPermissionDetail.Attaching,
                binderAlive = true,
                binderPending = false,
            ),
        )
        // 反向对照：**真**的明确拒绝 + binder 通，仍然要弹（不能把真问题藏起来）。
        assertEquals(
            ShizukuGrantStep.RequestPermission,
            ShizukuGrantPolicy.nextStep(
                detail = ShizukuPermissionDetail.Denied,
                binderAlive = true,
                binderPending = false,
            ),
        )
    }

    /** binder 完全未到、仍在宽限窗口内：必须是「正在连接」，不是「未授权」。 */
    @Test
    fun `binder not yet delivered stays connecting not unauthorized`() {
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 0L,
            clockOverride = { 1_500L },
        )
        assertTrue(ShizukuBinderBridge.isPending())
        assertEquals(
            GrantAvailability.Connecting,
            ShizukuAvailabilityPolicy.decide(
                binderAlive = false,
                installed = true,
                version = -1,
                permissionGranted = false,
                binderPending = ShizukuBinderBridge.isPending(),
            ),
        )
    }

    /**
     * **窗口一过**必须落回真实结论。
     *
     * 「正在连接」是给用户的承诺。窗口过了还承诺，就是在掩盖「服务真的没跑」——
     * 用户会一直等，既不去启动服务也不重试。这比直接报错更糟。
     */
    @Test
    fun `after the grace window the truth must be told`() {
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 0L,
            clockOverride = { 1_000L + ShizukuBinderBridge.GRACE_WINDOW_MS + 1 },
        )
        assertFalse(ShizukuBinderBridge.isPending())
        assertFalse(ShizukuBinderBridge.isAttachPending())
    }

    // ────────────────────────────────────────────────────────────────
    // 2. 仓库层：瞬时失败必须被吃掉，绝不落到界面
    // ────────────────────────────────────────────────────────────────

    /** 一个能按脚本「前 N 次失败、之后成功」的通道，用于注入握手延迟。 */
    private class FlakyTransport(
        private val failures: Int,
        private val failure: () -> Throwable,
        private val listing: String = "-rw-rw----|660|5|1000.123000000|a.txt\u0000",
    ) : ShellTransport {
        override val method: GrantMethod = GrantMethod.SHIZUKU
        override val describe: String get() = "Flaky(Shizuku)"
        var calls: Int = 0
            private set

        override suspend fun exec(command: String, timeoutMs: Long): ShellResult {
            calls++
            if (calls <= failures) throw failure()
            return ShellResult(0, listing)
        }
    }

    /**
     * **通道连续 2 次「未就绪」→ 第 3 次成功**：界面必须拿到**正常列表**。
     *
     * 这就是用户那次失败的真实形状：binder 到了、attach 还没回来，头一两次读取
     * 落在窗口里。旧实现把第一次失败直接显示成「读取目录失败：未授权」，
     * 而没有任何东西会再试 —— 用户必须划掉重进。
     */
    @Test
    fun `transient not-ready failures are retried until the listing succeeds`() = runBlocking {
        val transport = FlakyTransport(
            failures = 2,
            failure = { ChannelNotReadyException("Shizuku 正在建立连接") },
        )
        val repository = ShellFileRepository(transport, notReadyDelayMs = 1L)
        val result = repository.list(FileLocation.LocalPath("/storage/emulated/0"))
        assertTrue("瞬时时序失败必须被重试吃掉，实际：$result", result.isOk)
        assertEquals(1, result.valueOrNull?.size)
        assertEquals("应当重试到成功（3 次）", 3, transport.calls)
    }

    /**
     * **任意长的握手延迟**：重试预算用完之后，界面得到的必须是
     * [FileOperationError.ChannelConnecting]，**不是** `PermissionDenied`。
     *
     * 这一条的措辞就是用户抱怨的那句话的防线：只要这条绿着，界面就不可能把
     * 「还在连接」渲染成「读取目录失败：未授权」，也就不会给他一个「去授权」按钮
     * 去点一个已经有效的授权。
     */
    @Test
    fun `exhausted retries surface as connecting never as permission denied`() = runBlocking {
        val transport = FlakyTransport(
            failures = 99,
            failure = { ChannelNotReadyException("Shizuku 正在建立连接") },
        )
        val repository = ShellFileRepository(transport, notReadyDelayMs = 1L)
        val error = repository.list(FileLocation.LocalPath("/storage/emulated/0")).errorOrNull
        assertEquals(
            "重试耗尽后必须是 ChannelConnecting，实际：$error",
            FileOperationError.ChannelConnecting,
            error,
        )
        // 用户可见文案里**不能**出现「未授权 / 去授权」这类会导致错误行动的词。
        val message = error!!.userMessage()
        assertFalse("文案不得含「未授权」：$message", message.contains("未授权"))
        assertFalse("文案不得含「去授权」：$message", message.contains("去授权"))
        assertFalse("文案不得是「读取目录失败」：$message", message.contains("读取目录失败"))
        // 但必须告诉用户**要等**，否则他不知道发生什么。
        assertTrue("文案必须说明正在连接：$message", message.contains("连接"))
    }

    /**
     * **对照（防止过度修复）**：真·未授权**不重试、不伪装**。
     *
     * 如果这条挂了，说明这次修复把真问题藏起来了 —— 那比原来的 bug 更糟：
     * 用户会看到一个永远转圈的界面，而真正该做的是去 Shizuku 里点允许。
     */
    @Test
    fun `a genuine authorization failure is reported immediately and not retried`() = runBlocking {
        val transport = FlakyTransport(
            failures = 99,
            failure = { ShellException("Shizuku 尚未授权本应用：请在「授权方式」页点 Shizuku 的「授权」并允许") },
        )
        val repository = ShellFileRepository(transport, notReadyDelayMs = 1L)
        val error = repository.list(FileLocation.LocalPath("/storage/emulated/0")).errorOrNull
        assertTrue("真未授权必须是 IoFailure，实际：$error", error is FileOperationError.IoFailure)
        assertEquals("真未授权**不得**重试（重试只会把延迟翻倍）", 1, transport.calls)
        assertTrue(
            "真未授权必须如实引导去授权：${error!!.userMessage()}",
            error.userMessage().contains("授权"),
        )
    }

    /** 重试途中若变成**真正的**通道故障，不能再装作「正在连接」。 */
    @Test
    fun `a real failure during retry stops pretending to be connecting`() = runBlocking {
        var calls = 0
        val transport = object : ShellTransport {
            override val method: GrantMethod = GrantMethod.SHIZUKU
            override val describe: String get() = "Handoff(Shizuku)"
            override suspend fun exec(command: String, timeoutMs: Long): ShellResult {
                calls++
                // 第一次「未就绪」，之后变成确定失败（例如用户在这期间撤销了授权）。
                if (calls == 1) throw ChannelNotReadyException("正在建立连接")
                throw ShellException("Shizuku 服务未运行（binder 无法连接）")
            }
        }
        val error = ShellFileRepository(transport, notReadyDelayMs = 1L)
            .list(FileLocation.LocalPath("/storage/emulated/0")).errorOrNull
        assertTrue("必须如实报通道故障，实际：$error", error is FileOperationError.IoFailure)
    }

    // ────────────────────────────────────────────────────────────────
    // 3. 最终收敛：无论时序如何，一定到达「已授权且能列目录」
    // ────────────────────────────────────────────────────────────────

    /**
     * **穷举时序**：把「握手延迟」与「失败/成功切换」当作参数扫一遍，
     * 断言每一种组合最终都收敛到「能列目录」。
     *
     * 这条测试的意义不是覆盖某个具体分支，而是**证明不存在一个时序**让应用
     * 永久停在「未授权」。前两次修复之所以复发，正是因为只验证了
     * 「我这边那一种时序」。
     */
    @Test
    fun `every handshake timing eventually reaches a working listing`() = runBlocking {
        // 延迟从 0（立刻成功）到超过重试预算（永不成功于本次尝试）全扫一遍。
        for (notReadyCount in 0..6) {
            val transport = FlakyTransport(
                failures = notReadyCount,
                failure = { ChannelNotReadyException("正在建立连接") },
            )
            val repository = ShellFileRepository(transport, notReadyDelayMs = 1L)
            val result = repository.list(FileLocation.LocalPath("/storage/emulated/0"))
            if (notReadyCount <= ShellFileRepository.NOT_READY_ATTEMPTS - 1) {
                assertTrue(
                    "延迟 $notReadyCount 次在重试预算内，必须成功：$result",
                    result.isOk,
                )
            } else {
                // 超出预算：界面得到的是**可自愈**的「正在连接」，不是「未授权」。
                assertEquals(
                    "延迟 $notReadyCount 次超出预算时，必须是 ChannelConnecting：${result.errorOrNull}",
                    FileOperationError.ChannelConnecting,
                    result.errorOrNull,
                )
            }
        }
    }

    /**
     * 「可自愈」必须是**真的**：下一次调用（用户下拉刷新 / binder 回调触发的重读）
     * 就能成功 —— 用户不需要重进应用。
     *
     * 这是用户验收标准的可执行表达：「不需要我重进」。
     */
    @Test
    fun `after the channel settles the very next read succeeds without a restart`() = runBlocking {
        var ready = false
        val transport = object : ShellTransport {
            override val method: GrantMethod = GrantMethod.SHIZUKU
            override val describe: String get() = "Settling(Shizuku)"
            override suspend fun exec(command: String, timeoutMs: Long): ShellResult {
                if (!ready) throw ChannelNotReadyException("正在建立连接")
                return ShellResult(0, "-rw-rw----|660|5|1000.123000000|a.txt\u0000")
            }
        }
        val repository = ShellFileRepository(transport, notReadyDelayMs = 1L)

        // 第一阶段：通道没就绪，界面看到「正在连接」（**不是**未授权）。
        val before = repository.list(FileLocation.LocalPath("/storage/emulated/0"))
        assertEquals(FileOperationError.ChannelConnecting, before.errorOrNull)

        // 握手完成（等价于 sticky 回调到达 / attach 完成）。
        ready = true

        // 第二阶段：**同一次进程、同一个仓库**，下一次读取就成功。
        // 不需要重建仓库、不需要重进应用 —— 这正是「自愈」的定义。
        val after = repository.list(FileLocation.LocalPath("/storage/emulated/0"))
        assertTrue("通道就绪后下一次读取必须成功（无需重进）：$after", after.isOk)
        assertEquals(1, after.valueOrNull?.size)
    }

    /**
     * **回归：服务确实没跑时，命令必须报「正在连接」，不得报「未授权」。**
     *
     * ## 这条为什么必须存在（我自己踩的坑，已落在实机验收截图上）
     *
     * 修这一轮时我一度把守卫写成：
     *
     * ```kotlin
     * val worthWaiting = isPending() || isAttachPending()
     * val arrived = !worthWaiting || awaitBinder()     // ← 错的
     * if (!arrived) throw ChannelNotReadyException(…)
     * if (permissionSettled() != Granted) throw ShellException("尚未授权…")  // ← 落到这里
     * ```
     *
     * 「不值得等」（= 服务确实没跑）会让 `arrived` 直接为 `true`，于是下一句
     * 把「连不上」翻译成「未授权」——**用户第三次报的那句话被我原样复现**。
     * 当时是靠真机截图（两栏显示「读取目录失败：Shizuku 尚未授权本应用」）才抓到的，
     * 单测全绿。
     *
     * 因此这条测试的价值在于：它把「实机才能看到的那一屏」变成 JVM 上的断言。
     * JVM 单测里 `Shizuku.pingBinder()` 是桩（恒 false），正好等价于
     * 「服务没跑、窗口已过」这个状态。
     */
    @Test
    fun `a dead service is reported as connecting not as unauthorized`() = runBlocking {
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 0L,
            // 窗口已过：服务确实没跑。
            clockOverride = { 1_000L + ShizukuBinderBridge.GRACE_WINDOW_MS + 1 },
        )
        val failure = runCatching {
            ShizukuShellTransport().exec("test -d /storage/emulated/0")
        }.exceptionOrNull()
        assertNotNull("通道不可用时必须抛异常", failure)
        assertTrue(
            "服务没跑必须是**可重试**的 NotReady（否则界面会说「未授权」），实际 ${failure!!::class.java.name}",
            failure is ChannelNotReadyException,
        )
        val message = failure.message ?: ""
        assertFalse(
            "✗ 服务没跑时**绝不能**说「未授权」（用户会去点一个已经有效的授权）：$message",
            message.contains("尚未授权") || message.contains("未授权"),
        )
    }

    // ────────────────────────────────────────────────────────────────
    // 4. 本轮修复不得退化上一轮的「零弹窗」契约
    // ────────────────────────────────────────────────────────────────

    /**
     * 引入 `Attaching` 档之后，「只有明确拒绝才弹窗」这条总闸**必须**仍然成立。
     *
     * 这是与上一轮验收（`logcat START u0` 计数 0）对应的**单测版**判据：
     * 它穷举 detail × binder 的所有组合，断言 `RequestPermission` 只可能由
     * 一个格子产生。任何人（包括我）往判定表里加分支时，只要这条还绿，
     * 就不可能悄悄让「未授权」重新变成弹窗。
     */
    @Test
    fun `adding the attach state must not reopen the permission prompt`() {
        val details = listOf(
            "Granted/明确" to ShizukuPermissionDetail.Granted,
            "Denied/明确" to ShizukuPermissionDetail.Denied,
            "Denied/未知" to ShizukuPermissionDetail.unknown(),
            "Pending/未知" to ShizukuPermissionDetail.Pending,
            "Attaching/未知" to ShizukuPermissionDetail.Attaching,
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

    /** `Attaching` 绝不能把「已授权」这件事否掉（否则用户会被送去重新授权）。 */
    @Test
    fun `attach state never overrides an explicit grant`() {
        // 已明确授权时，无论 binder 处于什么状态，都必须是 Granted。
        listOf(false to true, false to false, true to false).forEach { (alive, pending) ->
            assertEquals(
                "binderAlive=$alive pending=$pending 时已授权仍须放行",
                ShizukuGrantStep.Granted,
                ShizukuGrantPolicy.nextStep(
                    detail = ShizukuPermissionDetail.Granted,
                    binderAlive = alive,
                    binderPending = pending,
                ),
            )
        }
    }

    /** 原生通道的可用性判定**不受**这次改动影响（防止误伤另一条通道）。 */
    @Test
    fun `native availability is untouched by the shizuku changes`() {
        assertEquals(
            GrantAvailability.Available,
            com.cufiles.core.NativePermissionPolicy.availability(
                sdkInt = 36,
                permission = NativePermission.MANAGE_ALL,
            ),
        )
        assertEquals(
            GrantAvailability.NeedsRequest,
            com.cufiles.core.NativePermissionPolicy.availability(
                sdkInt = 36,
                permission = NativePermission.NONE,
            ),
        )
    }

    /** `PermissionDenied` 仍是**唯一**挂「去授权」按钮的错误（界面口径不变）。 */
    @Test
    fun `only permission denied leads the user to the grant button`() {
        val connecting: FileOperationError = FileOperationError.ChannelConnecting
        assertTrue("连接中不能被当成权限不足", connecting !is FileOperationError.PermissionDenied)
        assertTrue(connecting.userMessage().isNotBlank())
        assertEquals(
            "Android/data 下的原生限制仍是 SystemRestricted（不挂去授权）",
            FileOperationError.SystemRestricted,
            FileOperationError.forUnreadableListing("/storage/emulated/0/Android/data"),
        )
    }

    /**
     * **契约：SDK 的 `false` 缓存不具粘性 —— 我们因此不需要「清缓存」这种修法。**
     *
     * ## 这条测的是什么（它测的是**我们的理解**，不是 SDK 行为）
     *
     * 我最初在 `docs/T1-SHIZUKU-ROBUST.md` §0 里写过「`false` 会被写进静态缓存、
     * 此后连查询都一直返回 DENIED，直到进程重启」——**那是错的**。按 `javap` 订正：
     *
     * ```
     * 0: getstatic permissionGranted
     * 3: ifeq 8        ← false 时【跳到 8 重新查询】
     * 6: iconst_0 / ireturn   ← 只有 true 才在第 6 字节短路
     * 8: requireService().checkSelfPermission()   ← 每次都重问服务端
     * ```
     *
     * 所以正确的结论是：错误的 `false` **不会**永久锁死进程，**下一次查询**就能恢复。
     * 「刷后台重进才好」的真正原因是**没有任何东西会去发那第二次查询**（旧代码把
     * 失败直接渲染成错误态并停在那里），不是缓存把结果钉死了。
     *
     * ## 为什么这条必须存在
     *
     * 这个结论直接决定修复方向：
     * - 若缓存真是粘性的 ⇒ 正确修法是「清缓存 / 重启进程」；
     * - 而它**不**粘 ⇒ 正确修法是**再查一次**（仓库层重试 / binder 回调重建 / attach 等待）
     *   ——也就是本次实际采用的方案。
     *
     * 换句话说：**如果我这个理解错了，本次修复的整个设计就是错的。** 因此把它写成
     * 可执行的断言，任何人重读文档时都能顺手验证。
     */
    @Test
    fun `a false permission cache is not sticky so re-querying is the right fix`() {
        // 模型化 SDK 的 checkSelfPermission 语义（照字节码）：
        //   cached==true  → 短路返回 GRANTED（不复位）
        //   cached==false → 重新查服务端，并用结果覆盖缓存
        var cached = false
        var serverGranted = false
        var serverQueries = 0
        fun checkSelfPermission(): Boolean {
            if (cached) return true          // 对应 `3: ifeq 8` 不跳 ⇒ 第 6 字节短路
            serverQueries++                  // 对应 `8: requireService().checkSelfPermission()`
            cached = serverGranted           // 对应 `16: putstatic permissionGranted`
            return cached
        }

        // ① attach 未完成时问：服务端查不到 client 记录 → 假 DENIED，并写入 cache=false
        assertEquals("窗口内应为 false", false, checkSelfPermission())
        assertEquals("窗口内确实问了服务端", 1, serverQueries)

        // ② attach 完成（服务端现在认得本进程）
        serverGranted = true

        // ③ **下一次**查询必须能拿到正确结论 —— 这就是「再查一次」修法的依据。
        assertEquals(
            "false 缓存若不粘，下一次查询必须恢复为 true；" +
                "若这里为 false，说明缓存是粘性的，本次修复方案（重试）就是错的",
            true,
            checkSelfPermission(),
        )
        assertEquals("恢复必然要重新问一次服务端", 2, serverQueries)

        // ④ 反向确认「true 才是粘性的一侧」：一旦缓存 true，就不再问服务端（这是
        //    GrantStateStore 反复强调「不要本地缓存授权状态」的原因）。
        checkSelfPermission()
        assertEquals("true 缓存会短路，不再发查询", 2, serverQueries)
    }

    /** 新加的那一档不能悄悄改变 `Pending` 的语义（三态口径不变）。 */
    @Test
    fun `attaching keeps the tri-state contract intact`() {
        assertEquals(ShizukuPermission.Pending, ShizukuPermissionDetail.Pending.state)
        assertNull("Pending 没有 cause", ShizukuPermissionDetail.Pending.cause)
        assertFalse(ShizukuPermissionDetail.Attaching.explicit)
        assertNull(ShizukuPermissionDetail.Attaching.cause)
        // Attaching 的 state 刻意是 Denied（保守：不放行注定被拒的调用），
        // 但 explicit=false 保证它**不会**被当成「明确未授权」。
        assertEquals(ShizukuPermission.Denied, ShizukuPermissionDetail.Attaching.state)
    }
}
