package com.cufiles.ui.remote

import com.cufiles.data.remote.RemoteConfig
import com.cufiles.data.remote.RemoteProtocol
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「关闭配置面板后，**那 6 个协议悬窗**关不关」的判据测试（0.1.22）。
 *
 * ## 用户原话（两句必须一起读，任何一句单独读都会实现错）
 *
 * > **点击取消后关闭悬窗，此时显示界面应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）**
 * >
 * > **点击保存按钮则同时关闭配置悬窗与 6 个选择网络存储协议的悬窗**
 *
 * ## 为什么必须由单测守（这一处没有别的护栏）
 *
 * - **编译器不看语义**：`onDismiss` 与 `onSaved` 都是 `() -> Unit` / `(RemoteConfig) -> Unit`，
 *   把两条路径接反照样编译通过、照样跑。
 * - **实机也看不出反例**：如果判据写错成"一律当保存"，取消之后浮层被关掉 ——
 *   那看起来就像"取消回到了主界面"，是个**功能正常**的界面，只是不符合要求。
 * - 这正是 0.1.21 那个 bug 的形状（`pickProtocol` 里顺手 `pickerVisible = false`），
 *   当时也没有任何测试变红。
 *
 * 所以四条场景逐个钉死，其中**两条是"必须不关"**（取消）、**两条是"必须关"**（保存），
 * 成对断言防止"修过头"。
 */
class CredentialCloseDecisionTest {

    private fun cfg(id: String, host: String = "") =
        RemoteConfig.draft(protocol = RemoteProtocol.FTP, id = id).copy(host = host)

    /**
     * **新建 + 保存** ⇒ 判为保存（浮层要关）。
     *
     * 挂载快照是 `null`（这个 id 还没进存档），保存后存档里有它。
     * 这是"从加号 → 选协议 → 填表 → 保存"那条最常走的路径。
     */
    @Test
    fun `new entry saved must close the protocol popup`() {
        val saved = cfg("id-1", host = "192.168.1.10")
        assertTrue(
            "新建保存后必须判为『保存过』—— 否则协议浮层不会关，违反「保存则同时关闭」",
            credentialCloseWasSaved(mountSnapshot = null, storedNow = saved),
        )
    }

    /**
     * **新建 + 取消** ⇒ 判为取消（浮层要留）。
     *
     * 存档里根本没这条 id，`storedNow` 是 `null`。
     * 这是用户那句「取消后应仍是那 6 个悬窗」的**主场景**（从协议浮层进来又退出去）。
     */
    @Test
    fun `new entry cancelled must keep the protocol popup`() {
        assertFalse(
            "新建后取消必须判为『没保存』—— 否则用户取消后会回到主界面，看不到那 6 项",
            credentialCloseWasSaved(mountSnapshot = null, storedNow = null),
        )
    }

    /**
     * **编辑 + 改了东西 + 保存** ⇒ 判为保存（浮层要关）。
     *
     * 走的是"长按已保存项 → 编辑"那条链（此时浮层本来没开，但判据仍必须对，
     * 否则将来若有别的入口在浮层打开时进入编辑，行为会不一致）。
     */
    @Test
    fun `edited entry saved must close the protocol popup`() {
        val before = cfg("id-2", host = "10.0.0.1")
        val after = cfg("id-2", host = "10.0.0.2")
        assertTrue(
            "编辑后保存（存档内容变了）必须判为『保存过』",
            credentialCloseWasSaved(mountSnapshot = before, storedNow = after),
        )
    }

    /**
     * **编辑 + 取消** ⇒ 判为取消（浮层要留）。
     *
     * 取消路径一个字节都不写存档，所以"挂载快照 == 关闭时存档"。
     *
     * ⚠️ 这条是**防止把判据放宽**的关键：若有人为了修「编辑态点保存但没改动」那个角落，
     * 改成"`credentialRef` 非空就算保存"，那么**编辑态的每一次取消**都会误判成保存、
     * 把协议浮层关掉 —— 正是用户明令禁止的行为。这条断言会立刻变红。
     */
    @Test
    fun `edited entry cancelled must keep the protocol popup`() {
        val before = cfg("id-3", host = "10.0.0.1")
        val same = cfg("id-3", host = "10.0.0.1")
        assertFalse(
            "编辑后取消必须判为『没保存』（存档没变）—— 放宽判据会让编辑态的取消也关掉浮层",
            credentialCloseWasSaved(mountSnapshot = before, storedNow = same),
        )
    }

    /**
     * **无法从存档判断时一律按取消处理**（宁可漏判，不可误判）。
     *
     * `storedNow == null` 只可能出现在"这条记录在面板打开期间被删掉了"
     * （删除路径在表单里，删完就 `onDismiss`）。此时**不能**判成保存 ——
     * 那会让宿主拿一个 `null` 配置去调 `onSaved`（`RemoteStoreController.onSaved`
     * 需要 `RemoteConfig`，且会弹一条"已保存"的提示，而用户其实刚删掉）。
     */
    @Test
    fun `missing store record is never reported as saved`() {
        assertFalse(
            "存档里没有这条记录时不能报『保存过』（删除路径也走这里）",
            credentialCloseWasSaved(mountSnapshot = null, storedNow = null),
        )
        assertFalse(
            "挂载时存在、关闭时被删掉 —— 也不是保存",
            credentialCloseWasSaved(mountSnapshot = cfg("id-4"), storedNow = null),
        )
    }
}
