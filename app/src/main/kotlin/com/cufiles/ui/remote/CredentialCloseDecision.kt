package com.cufiles.ui.remote

import com.cufiles.data.remote.RemoteConfig

/**
 * 配置面板**降下动画播完之后**要往哪走 —— 纯函数，被 JVM 单测钉住。
 *
 * ## 为什么需要这个判据（用户原话）
 *
 * > **点击取消后关闭悬窗，此时显示界面应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）**
 * >
 * > **点击保存按钮则同时关闭配置悬窗与 6 个选择网络存储协议的悬窗**
 *
 * 两句话对**协议浮层**的要求不同：
 *
 * | 用户动作 | 配置面板 | 6 项协议浮层 |
 * |---|---|---|
 * | 取消 / 返回 / 点遮罩 / 顶栏叉 | 降下 → 卸载 | **必须还在**（`dismissEditing` 只清 `editing`） |
 * | 保存 | 降下 → 卸载 | **一起关**（`onSaved` 同时清 `pickerVisible`） |
 *
 * ## 为什么不能直接看"是哪个按钮点的"
 *
 * `RemoteCredentialForm` 的签名（与 `form-engineer` 对齐的契约）只有一个
 * `onDismiss: () -> Unit`：底栏「取消」直接调它，「保存」是
 * `handle.save { saved -> onDismiss() }` —— **同一份 payload**。
 * 表单层不区分，外壳就必须自己判。
 *
 * ## 判据：**存档变了 ⇔ 保存过**
 *
 * `RemoteFormHandle.save` 的唯一落盘路径是
 * `RemoteStoreStore.upsertWithCredentials`（先加密写 Keystore，再 `upsert`）。
 * 所以"挂载时的快照 → 关闭时这条 id 的存档"一旦不同，就**只可能**是刚刚保存过；
 * 取消路径一个字节都不会写。
 *
 * @param mountSnapshot 面板**刚挂载**时 `RemoteStoreStore.get(id)` 的结果
 *   （新建时是 `null` —— 那个 id 还没进存档）。
 * @param storedNow 关闭那一刻 `RemoteStoreStore.get(id)` 的结果。
 * @return `true` = 走过保存（宿主应调 `onSaved`，两侧一起关）；
 *   `false` = 取消（宿主调 `onDismiss`，**协议浮层保留**）。
 *
 * ## 已知且**有意接受**的一个角落
 *
 * 「编辑一条已保存的配置 → 一个字都没改就点保存」时，存档内容与快照相同（`==`），
 * 本函数会判成 `false`（取消）。后果：协议浮层不关。
 *
 * **但这个角落没有可见后果**：从「长按已保存项 → 编辑 / 右滑编辑」进来的那条链上
 * 协议浮层**本来就没开**（`RemoteStoreController.edit` 走 `actionTarget`，不碰
 * `pickerVisible`），所以"没关浮层"看不见。
 *
 * 反过来若为了覆盖这个角落而放宽判据（例如"`credentialRef` 非空就算保存"），
 * 编辑态的**每一次取消**都会被误判成保存、把浮层关掉 —— 那正是用户明确禁止的
 * 行为。**宁可漏判，不可误判。**
 */
fun credentialCloseWasSaved(mountSnapshot: RemoteConfig?, storedNow: RemoteConfig?): Boolean {
    // 存档里根本没有这条 ⇒ 不可能是保存（取消路径）。
    if (storedNow == null) return false
    // 挂载时没有、现在有 ⇒ 新建后保存成功。
    if (mountSnapshot == null) return true
    // 两边都有：内容变了才算保存。
    return storedNow != mountSnapshot
}
