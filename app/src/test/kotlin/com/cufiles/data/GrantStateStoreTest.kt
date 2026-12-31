package com.cufiles.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.cufiles.core.GrantAvailability
import com.cufiles.core.GrantMethod

/**
 * 授权持久化 / binder 时序的**纯函数**不变式测试。
 *
 * ## 这些用例为什么值得写（对应两条用户反馈）
 *
 * 用户原话：「Shizuku 每次都要授权，而且每次软件内都显示未收取（未授权），用不了，
 * 实在不行参考 MPManager 实现」。这句话里藏了**两个**独立缺陷：
 *
 * | 现象 | 真根因 | 由哪条测试守住 |
 * |---|---|---|
 * | 「软件内显示未授权、用不了」 | `activeMethod` 是纯内存字段，进程回收后回落默认 `NATIVE` | [GrantStateStoreTest]（uid 校验 + 恢复语义） |
 * | 「每次都要授权」 | binder 异步反投，窗口内的 `checkSelfPermission` 抛异常被折成 `false` | [ShizukuAvailabilityPolicyTest]（`Connecting` 档） |
 *
 * 两者都在 JVM 上**纯静态可判**，不需要设备、不需要 Context、不需要真 Shizuku。
 * 这正是把它们抽成纯函数的目的：线上偶发、真机才复现的缺陷，必须有一层能在
 * 每次构建里跑起来的判据。
 */
class GrantStateStoreTest {

    /**
     * **核心不变式**：存档的 uid 与当前 uid 不一致时，**绝不**恢复。
     *
     * 卸载重装后 Android 会分配新 uid，Shizuku 的授权记录是按 uid 存的
     * （`shizuku.json` 的 `packages[].uid`）。此时旧存档指向的是一个服务端
     * **不认识的** uid —— 若还据此把通道设成 Shizuku，用户会看到「已授权」
     * 却每条命令都被拒，比不恢复更糟。
     */
    @Test
    fun `uid mismatch invalidates the saved method`() {
        assertNull(
            "uid 变了（重装）必须视为没有存档",
            GrantStateStore.legacyMethod(
                methodName = GrantMethod.SHIZUKU.name,
                savedUid = 10245,
                currentUid = 10246,
            ),
        )
    }

    @Test
    fun `same uid restores the saved privileged method`() {
        assertEquals(
            GrantMethod.SHIZUKU,
            GrantStateStore.legacyMethod(
                methodName = GrantMethod.SHIZUKU.name,
                savedUid = 10246,
                currentUid = 10246,
            ),
        )
        assertEquals(
            GrantMethod.ROOT,
            GrantStateStore.legacyMethod(
                methodName = GrantMethod.ROOT.name,
                savedUid = 10246,
                currentUid = 10246,
            ),
        )
    }

    /**
     * 非法 uid（≤ 0）一律视为无效。
     *
     * 这是**防御性**的一档：`SharedPreferences.getInt(KEY_UID, -1)` 在键缺失时
     * 返回 -1。若把 -1 当成合法 uid，只要有人手动清了 prefs 里的一条 key，
     * 就会得到一个「uid=-1 的存档」，而 `Process.myUid()` 永远不为 -1，
     * 于是这条记录永远「有效但匹配不上」—— 属于静默的坏数据。
     */
    @Test
    fun `non positive uid is never accepted`() {
        listOf(-1, 0).forEach { uid ->
            assertNull(
                "uid=$uid 必须视为无效存档",
                GrantStateStore.legacyMethod(GrantMethod.SHIZUKU.name, uid, uid),
            )
        }
    }

    /**
     * 存档里的枚举名不认（改名 / 删枚举 / 手改 prefs）时必须退化成「没有存档」。
     *
     * 不能抛：这是冷启动路径上的读盘，抛一次就是启动崩溃。
     */
    @Test
    fun `unknown method name degrades to no saved state`() {
        assertNull(GrantStateStore.legacyMethod(null, 10246, 10246))
        assertNull(GrantStateStore.legacyMethod("", 10246, 10246))
        assertNull(GrantStateStore.legacyMethod("NOT_A_METHOD", 10246, 10246))
        assertNull(GrantStateStore.legacyMethod(GrantMethod.DHIZUKU.name, 10246, 10246))
    }

    @Test
    fun `old native setup migrates even though native used to be the default`() {
        assertEquals(GrantMethod.NATIVE, GrantStateStore.legacyMethod("NATIVE", 10246, 10246))
    }

    @Test
    fun `negative timestamp is treated as corrupt`() {
        assertNull(
            GrantStateStore.legacyMethod(GrantMethod.SHIZUKU.name, 10246, 10246, atMillis = -1L),
        )
        assertEquals(
            GrantMethod.SHIZUKU,
            GrantStateStore.legacyMethod(GrantMethod.SHIZUKU.name, 10246, 10246, atMillis = 1L),
        )
    }

    @Test
    fun `legacy grants are limited to supported file access methods`() {
        for (method in GrantStateStore.TRACKED_METHODS) {
            assertEquals(method, GrantStateStore.legacyMethod(method.name, 10246, 10246))
        }
    }

    // ------------------------------------------- 0.1.65：授权健康度（曾授权/失效）

    /** uid 变化（重装）后「曾授权 / 失效」集合也必须一并作废。 */
    @Test
    fun `health uid mismatch discards authorized and invalid sets`() {
        val (authorized, invalid) = GrantStateStore.selectHealth(
            authorizedNames = setOf(GrantMethod.SHIZUKU.name, GrantMethod.ROOT.name),
            invalidNames = setOf(GrantMethod.SHIZUKU.name),
            savedUid = 10246,
            currentUid = 20001,
        )
        assertTrue("uid 不一致时曾授权集合必须为空", authorized.isEmpty())
        assertTrue("uid 不一致时失效集合必须为空", invalid.isEmpty())
    }

    /** 曾授权但明确探测为未授权/不可用 ⇒ 标记失效（只对曾授权过的通道）。 */
    @Test
    fun `explicit failure marks previously authorized channels invalid`() {
        val update = GrantStateStore.reconcileHealth(
            authorized = setOf(GrantMethod.SHIZUKU, GrantMethod.ROOT),
            invalid = emptySet(),
            results = mapOf(
                GrantMethod.SHIZUKU to GrantAvailability.NeedsRequest,
                GrantMethod.ROOT to GrantAvailability.Unavailable("su 被拒绝"),
                GrantMethod.NATIVE to GrantAvailability.NeedsRequest,
            ),
        )
        assertEquals(
            "曾授权集合保持不变（下次进入 app 仍会再检查并提示）",
            setOf(GrantMethod.SHIZUKU, GrantMethod.ROOT),
            update.authorized,
        )
        assertEquals(
            "明确失效的曾授权通道必须进入失效集合",
            setOf(GrantMethod.SHIZUKU, GrantMethod.ROOT),
            update.invalid,
        )
        assertEquals(
            "本次新失效集合",
            setOf(GrantMethod.SHIZUKU, GrantMethod.ROOT),
            update.newlyInvalid,
        )
        assertFalse("从未授权过的 NATIVE 不该被标成失效", GrantMethod.NATIVE in update.invalid)
    }

    /** 重新授权成功（Available）⇒ 记入曾授权并清除失效标记。 */
    @Test
    fun `available clears invalid and records authorization`() {
        val update = GrantStateStore.reconcileHealth(
            authorized = setOf(GrantMethod.SHIZUKU),
            invalid = setOf(GrantMethod.SHIZUKU),
            results = mapOf(
                GrantMethod.SHIZUKU to GrantAvailability.Available,
                GrantMethod.NATIVE to GrantAvailability.Available,
            ),
        )
        assertEquals(
            setOf(GrantMethod.SHIZUKU, GrantMethod.NATIVE),
            update.authorized,
        )
        assertTrue("重新授权成功后必须清除失效标记", update.invalid.isEmpty())
        assertTrue(update.newlyInvalid.isEmpty())
    }

    /** Connecting 是 binder 投递中的瞬态：既不算失效，也不应清掉已有失效状态。 */
    @Test
    fun `connecting is neutral for health reconciliation`() {
        val keep = GrantStateStore.reconcileHealth(
            authorized = setOf(GrantMethod.SHIZUKU),
            invalid = setOf(GrantMethod.SHIZUKU),
            results = mapOf(GrantMethod.SHIZUKU to GrantAvailability.Connecting),
        )
        assertEquals(setOf(GrantMethod.SHIZUKU), keep.invalid)
        assertTrue(keep.newlyInvalid.isEmpty())

        val fresh = GrantStateStore.reconcileHealth(
            authorized = setOf(GrantMethod.SHIZUKU),
            invalid = emptySet(),
            results = mapOf(GrantMethod.SHIZUKU to GrantAvailability.Connecting),
        )
        assertTrue("连接中不能被误判为授权失效", fresh.invalid.isEmpty())
    }
}

/**
 * Shizuku binder 到达时序的窗口判定。
 */
class ShizukuBinderBridgeTest {

    @After
    fun tearDown() {
        ShizukuBinderBridge.resetForTest()
    }

    /**
     * **核心不变式**：没注册过监听时，**永远不**报「正在连接」。
     *
     * 「正在连接」是给用户的承诺（等一会儿就好）。凭空给出这个承诺，
     * 会让「其实根本没装/没启动 Shizuku」的用户一直干等。
     */
    @Test
    fun `not listening is never pending`() {
        ShizukuBinderBridge.resetForTest()
        ShizukuBinderBridge.setStateForTest(
            listening = false,
            armedAtMillis = 100L,
            receivedAtMillis = 0L,
            clockOverride = { 200L },
        )
        assertFalse(ShizukuBinderBridge.isPending())
        assertFalse(ShizukuBinderBridge.hasReceived())
    }

    /** 窗口内：pending = true（这是 UI 显示「正在连接服务」的唯一依据）。 */
    @Test
    fun `within the grace window is pending`() {
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 0L,
            clockOverride = { 1_000L + ShizukuBinderBridge.GRACE_WINDOW_MS - 1 },
        )
        assertTrue(ShizukuBinderBridge.isPending())
    }

    /**
     * **窗口一过必须落回「不 pending」**。
     *
     * 否则「服务真的没跑」会被永久伪装成「正在连接」，用户既不重试也
     * 不去启动服务，只能干等 —— 比直接报错更糟。
     */
    @Test
    fun `window expiry stops claiming pending`() {
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 0L,
            clockOverride = { 1_000L + ShizukuBinderBridge.GRACE_WINDOW_MS },
        )
        assertFalse(ShizukuBinderBridge.isPending())
    }

    /** binder 一旦到达，就**不再**是 pending（即使时钟还停在窗口内）。 */
    @Test
    fun `received binder is never pending`() {
        ShizukuBinderBridge.setStateForTest(
            listening = true,
            armedAtMillis = 1_000L,
            receivedAtMillis = 1_010L,
            clockOverride = { 1_100L },
        )
        assertFalse(ShizukuBinderBridge.isPending())
        assertTrue(ShizukuBinderBridge.hasReceived())
    }

    /** 宽限窗口必须短到用户能接受（否则就是「干等」）。 */
    @Test
    fun `grace window stays short enough to be tolerable`() {
        assertTrue(
            "宽限窗口 ${ShizukuBinderBridge.GRACE_WINDOW_MS}ms 太长：用户会以为卡死",
            ShizukuBinderBridge.GRACE_WINDOW_MS <= 5_000L,
        )
        assertTrue(
            "宽限窗口 ${ShizukuBinderBridge.GRACE_WINDOW_MS}ms 太短：覆盖不了实测 ~4ms 的投递 + 系统繁忙",
            ShizukuBinderBridge.GRACE_WINDOW_MS >= 500L,
        )
    }
}

/**
 * 协议门禁的持久化（「每次都要授权」的另一半）。
 *
 * 实测背景：`am force-stop` + 重启后界面回到「用户协议 · 已读 20%」，
 * 用户必须重新滚完整篇协议、重新勾选、再点一次授权 —— 他把这一整套
 * 重走概括成「每次都要授权」。
 */
class OnboardingStoreTest {

    @Test
    fun `agreement gate passes only for the exact same version`() {
        assertTrue(OnboardingStore.isAgreementAccepted("1.0", "1.0"))
        assertFalse(
            "协议版本变了必须重新展示（应用自己承诺过「修订后重新展示」）",
            OnboardingStore.isAgreementAccepted("1.0", "1.1"),
        )
        assertFalse(OnboardingStore.isAgreementAccepted(null, "1.0"))
        assertFalse(OnboardingStore.isAgreementAccepted("", "1.0"))
        assertFalse(OnboardingStore.isAgreementAccepted("1.0", ""))
    }

    /** 版本比较必须严格：不做前缀 / 大小写 / 去空格的宽容匹配。 */
    @Test
    fun `version comparison is strict`() {
        listOf(" 1.0", "1.0 ", "v1.0", "1.0.0", "1").forEach { weird ->
            assertFalse(
                "「$weird」不得被当成当前版本 1.0 的通过记录",
                OnboardingStore.isAgreementAccepted(weird, "1.0"),
            )
        }
    }
}
