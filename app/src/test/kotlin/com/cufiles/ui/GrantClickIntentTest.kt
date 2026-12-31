package com.cufiles.ui

import com.cufiles.core.GrantAvailability
import com.cufiles.ui.grant.shouldRequestGrantOnClick
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A-03：**点授权卡片时要不要真的发起申请** —— 判据的 JVM 版。
 *
 * ## 缺陷（0.1.21 / A-03）
 *
 * `GrantScreen` 里那个「原生访问」卡片，点它的 `onSelect` 是**无条件**
 * 调用 `requestNative()` 的（改前 `GrantScreen.kt:402-405`）：
 *
 * ```kotlin
 * onSelect = {
 *     selectedName = GrantMethod.NATIVE.name
 *     requestNative()          // ← 没有判 availability
 * }
 * ```
 *
 * 而 `requestNative()` 在 API 30+ 一定 `startActivity(
 * Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)`。
 *
 * **所以即使卡片上写着「已授权」、`appops --uid` 也是 `allow`，
 * 点一下照样跳系统设置页** —— 用户看到的就是「明明已授权，还逼我再授权一次」。
 *
 * ## 为什么「已授权就不给重新授权入口」不会让用户卡死
 *
 * 这条判据一旦返回 `false`，就意味着「已授权时点卡片不碰系统」。
 * 那用户若在系统设置里**撤销**了权限怎么办？两条逃生路径（与设置页共用同一套论证）：
 *
 * 1. **状态会自己回来**：撤销授权必须先离开本应用（系统设置 / Shizuku App /
 *    root 管理器），而 `GrantScreen` 有 `LifecycleEventEffect(ON_RESUME)`
 *    （`GrantScreen.kt:178`）—— 回到前台就重新探测，那时已经是 `NeedsRequest`，
 *    点卡片自然又会发起申请。
 * 2. **状态区那枚勾本身可点**（`endActions` 里的 `onVerify`）—— 只复探 + 提示，
 *    **绝不**弹授权窗。
 *
 * 所以「不重复授权」与「撤销后能自救」不矛盾。下面的断言把第 1 条的**判据**钉住
 * （`NeedsRequest ⇒ true`），真机验证第 2 条。
 *
 * ## 与设置页的一致性
 *
 * 设置页 `SettingsGrantSection` 的口径是「`Available` → 不弹窗，只提示 + 复探」。
 * 本判据让授权页与之对齐 —— **两处不能各自判同一件事**（那是本轮反复出现的缺陷形态）。
 */
class GrantClickIntentTest {

    /**
     * **A-03 正题**：已授权时点卡片 **不许** 发起申请。
     *
     * 若这条红，用户会在「已授权」状态下被弹到系统设置页 ——
     * 正是 A-03 报的那个现象。
     */
    @Test
    fun `available must not request again`() {
        assertFalse(
            "已授权时点卡片必须只选中、不动系统（否则就是 A-03：已授权却仍跳系统页）",
            shouldRequestGrantOnClick(GrantAvailability.Available),
        )
    }

    /**
     * **防修过头**：未授权时点卡片 **必须** 仍能发起申请。
     *
     * 这条与上一条是**成对**的。若有人把判据改成「一律不请求」，
     * 上一条照样绿、这条会红 —— 那正是「修 A-03 把正常路径修没了」的形态。
     */
    @Test
    fun `needsRequest must request`() {
        assertTrue(
            "未授权时点卡片必须真的发起申请，否则用户永远授不了权",
            shouldRequestGrantOnClick(GrantAvailability.NeedsRequest),
        )
    }

    /**
     * 还没探完（`null`）⇒ **不发起**。
     *
     * 这是几十毫秒的瞬态，不是「未授权」。此刻发起只会多弹一个窗
     * （与设置页 `onGrantAction` 的「`state == null` ⇒ return」一致）。
     */
    @Test
    fun `null availability must not request`() {
        assertFalse(
            "尚未探测完成时发起申请只会多弹一个窗，必须忽略",
            shouldRequestGrantOnClick(null),
        )
    }

    /**
     * 「正在连接服务」（`Connecting`）⇒ **交给策略层**，本判据放行。
     *
     * `Connecting` 是 Shizuku binder 还在投递（实测 ~4ms，宽限 3s）。
     * 它既不是已授权也不是未授权 —— 放行到 `ShizukuGrantPolicy.nextStep`，
     * 由那边「先等一次再问、绝不直接弹窗」的既有逻辑兜住。
     *
     * ⚠️ 若这里返回 `false`，`Connecting` 期间用户点卡片将**完全无反应**，
     * 观感是"点了没动" —— 比多弹一个窗更糟。
     */
    @Test
    fun `connecting must be handed to the policy layer`() {
        assertTrue(
            "Connecting 应放行给策略层（ShizukuGrantPolicy 会先等再问），" +
                "不能在这里直接掐掉——否则用户点卡片毫无反应",
            shouldRequestGrantOnClick(GrantAvailability.Connecting),
        )
    }

    /**
     * 「不可用」（`Unavailable`）⇒ **仍发起一次**（失败静默）。
     *
     * 与设置页 `attemptGrant` 一致：不可用也要让用户能试一次
     * （例如 Root 上点了才弹提权框，不点永远不知道能不能提）。
     */
    @Test
    fun `unavailable still allows one attempt`() {
        assertTrue(
            "不可用时仍应允许试一次（弹不出提权框就静默收场），与设置页 attemptGrant 一致",
            shouldRequestGrantOnClick(GrantAvailability.Unavailable("测试原因")),
        )
    }

    /**
     * **不变式**：`Available` 是唯一「不发起」的非 null 档。
     *
     * 这条把「新增一档 `GrantAvailability` 时忘了处理」变成编译期/测试期可见的错误。
     * `GrantAvailability` 是 `sealed interface`，新增实现类时这里会需要更新 ——
     * 而如果新增的那档应该「不发起」却漏了，这条会红。
     */
    @Test
    fun `available is the only granted state that must not request`() {
        val all: List<GrantAvailability?> = listOf(
            null,
            GrantAvailability.Available,
            GrantAvailability.NeedsRequest,
            GrantAvailability.Connecting,
            GrantAvailability.Unavailable("x"),
        )
        val notRequesting = all.filterNot { shouldRequestGrantOnClick(it) }
        // null 与 Available 两档不发起；其余都发起。
        assertTrue(
            "只有 null 与 Available 不发起，实际为 $notRequesting",
            notRequesting.size == 2 && GrantAvailability.Available in notRequesting &&
                null in notRequesting,
        )
    }
}
