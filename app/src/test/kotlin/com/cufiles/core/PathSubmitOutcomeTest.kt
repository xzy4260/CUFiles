package com.cufiles.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **D7 守门**：远端栏里输入**本地绝对路径** ⇒ 不猜，交用户确认。
 *
 * ## 缺陷（0.1.26 第二版用户可见）
 *
 * 左栏在远端时，路径栏输入 `/sdcard/xxx` 提交 ⇒
 * `远程路径不存在：/storage/emulated/0/xxx` ⇒ **用户从远端栏回不到本地**。
 *
 * ## 根因（一次正确修复的**过度修正**）
 *
 * 0.1.24 t8 在这条分支补了 `current.configId`（修"断开花落不回落"）——
 * 那是对的。但它**无条件**：只要当前栏是远端，输入什么都变 `RemotePath`。
 *
 * ⚠️ 这是本轮第 4 次「修 A 造 B」。而它的判据是：
 * **任何"给某个参数补值"的修复，都要同时问"什么情况下**不该**补"。**
 *
 * ## 为什么是"问用户"而不是"猜"
 *
 * `/srv/x` 在某些服务器上也是合法路径 —— 猜就会错。而用户明确反对猜测。
 * ⇒ 第三态把决定权交回用户：**不猜、也不拒绝**。
 */
class PathSubmitOutcomeTest {

    private val remoteCurrent = FileLocation.RemotePath(
        channel = GrantMethod.NATIVE,
        path = "/srv/ftp",
        configId = "cfg-1",
    )

    private val localCurrent = FileLocation.LocalPath.of("/storage/emulated/0/Download")

    // ══════════════════════════ D7 的核心：本地路径要确认

    /**
     * **`/sdcard/t16` 在远端栏提交 ⇒ `ConfirmLocalSwitch`**（不是硬造 RemotePath）。
     *
     * 这正是用户报的那条：他输入本地路径，系统把它当远端 ⇒ 报"远程路径不存在"。
     */
    @Test
    fun `a local absolute path typed in a remote pane needs confirmation`() {
        val outcome = PathBreadcrumb.submitOutcome("/sdcard/t16", remoteCurrent)

        assertTrue(
            "⚠️ 远端栏输入本地路径**必须**返回确认态，而不是硬造成 RemotePath" +
                "（那正是 D7：用户会看到「远程路径不存在」且回不到本地）。实际=$outcome",
            outcome is PathSubmitOutcome.ConfirmLocalSwitch,
        )
        outcome as PathSubmitOutcome.ConfirmLocalSwitch
        assertEquals(
            "确认框里要给出**本地**目标（`/sdcard` 已展开成主存储）",
            "/storage/emulated/0/t16",
            outcome.localPath,
        )
    }

    /** `/storage/emulated/0/…` 同样触发确认（它是主存储的规范写法）。 */
    @Test
    fun `the canonical primary storage path also needs confirmation`() {
        val outcome = PathBreadcrumb.submitOutcome("/storage/emulated/0/DCIM", remoteCurrent)
        assertTrue(
            "/storage/emulated/0/… 也必须走确认（与 /sdcard 同一目标）",
            outcome is PathSubmitOutcome.ConfirmLocalSwitch,
        )
    }

    /** 其他本机卷（`/storage/<卷>/…`）同样触发确认。 */
    @Test
    fun `other local volumes also need confirmation`() {
        val outcome = PathBreadcrumb.submitOutcome("/storage/1A2B-3C4D/music", remoteCurrent)
        assertTrue(
            "/storage/ 下的其他卷也是本机卷 ⇒ 确认",
            outcome is PathSubmitOutcome.ConfirmLocalSwitch,
        )
    }

    // ══════════════════════════ 回归：**不能把 t8 的修复撤掉**

    /**
     * ⚠️ **回归**：远端的**相对路径**仍必须带 `configId`。
     *
     * ## 为什么这条必须有
     *
     * D7 的修法很容易被下一个人理解成"远端栏不该造 RemotePath"⇒ 把整个
     * `configId` 逻辑撤掉 ⇒ **D7 修了，但断开花落又坏了**（那是 t8 花 6 处修的）。
     *
     * ⇒ 本条钉住：**只对"看起来是本地的绝对路径"走确认；其余远端输入照旧带 configId。**
     */
    @Test
    fun `a remote relative path keeps the config id`() {
        val outcome = PathBreadcrumb.submitOutcome("other", remoteCurrent)

        assertTrue("相对路径是明确的远端路径 ⇒ 直接导航", outcome is PathSubmitOutcome.Navigate)
        val location = (outcome as PathSubmitOutcome.Navigate).location
        assertTrue("必须是 RemotePath", location is FileLocation.RemotePath)
        location as FileLocation.RemotePath
        assertEquals("必须拼在远端当前目录下", "/srv/ftp/other", location.path)
        assertEquals(
            "⚠️ **configId 必须还在** —— 撤掉它等于把 t8 的「断开花落」修复一起废了",
            "cfg-1",
            location.configId,
        )
    }

    /** 远端的**非本地形态**绝对路径（如 `/srv/x`）仍按远端处理（不误触发确认）。 */
    @Test
    fun `a remote-looking absolute path is not treated as local`() {
        val outcome = PathBreadcrumb.submitOutcome("/srv/other", remoteCurrent)

        assertTrue(
            "⚠️ `/srv/other` 在服务器上完全合法 ⇒ **不得**误判成需要确认（那是猜测）",
            outcome is PathSubmitOutcome.Navigate,
        )
        val location = (outcome as PathSubmitOutcome.Navigate).location as FileLocation.RemotePath
        assertEquals("/srv/other", location.path)
        assertEquals("configId 仍要带", "cfg-1", location.configId)
    }

    // ══════════════════════════ 本地栏不受影响

    /** **本地栏**输入任何路径都不触发确认（它本来就是本地上下文）。 */
    @Test
    fun `a local pane never asks for confirmation`() {
        val outcome = PathBreadcrumb.submitOutcome("/sdcard/Music", localCurrent)
        assertTrue(
            "本地栏在自己的上下文里输入本地路径 ⇒ 直接导航，不问",
            outcome is PathSubmitOutcome.Navigate,
        )
        assertTrue(
            (outcome as PathSubmitOutcome.Navigate).location is FileLocation.LocalPath,
        )
    }

    /** 非法输入 ⇒ `null`（与 `resolveInput` 同口径，调用方给"路径无效"）。 */
    @Test
    fun `invalid input yields null`() {
        assertEquals(null, PathBreadcrumb.submitOutcome("   ", remoteCurrent))
    }

    // ══════════════════════════ 启发式本身

    /**
     * `looksLikeLocalPath` 的边界 —— 它是**启发式**，只用来决定"要不要问"。
     *
     * ⚠️ 它**不得**被用来"直接改成本地" —— 那正是 D7 的反面（把猜测当结论）。
     */
    @Test
    fun `the local path heuristic covers phone locations only`() {
        assertTrue(PathBreadcrumb.looksLikeLocalPath("/storage/emulated/0"))
        assertTrue(PathBreadcrumb.looksLikeLocalPath("/storage/emulated/0/Download"))
        assertTrue(PathBreadcrumb.looksLikeLocalPath("/sdcard"))
        assertTrue(PathBreadcrumb.looksLikeLocalPath("/sdcard/x"))
        assertTrue(PathBreadcrumb.looksLikeLocalPath("/storage/1A2B/x"))

        // 不猜这些（服务器上更常见）
        assertFalse(PathBreadcrumb.looksLikeLocalPath("/srv/x"))
        assertFalse(PathBreadcrumb.looksLikeLocalPath("/mnt/data"))
        assertFalse(PathBreadcrumb.looksLikeLocalPath("/tmp"))
        assertFalse(PathBreadcrumb.looksLikeLocalPath("other"))     // 相对路径
    }
}
