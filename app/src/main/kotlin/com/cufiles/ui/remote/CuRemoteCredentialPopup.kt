package com.cufiles.ui.remote

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.cufiles.data.RemoteStoreStore
import com.cufiles.data.remote.RemoteConfig
import com.cufiles.ui.glass.CuSheetPopup
import com.cufiles.ui.glass.SheetPopupHeightFraction

/**
 * 网络存储凭证界面 —— **底部面板（Bottom Sheet）外壳**（0.1.22）。
 *
 * ## 用户原话（这一版直接回答它）
 *
 * > **进入网络存储配置界面进入动画还是不用那个了，换个**
 *
 * "那个" = 1.6.0 / 0.1.21 的「协议行**原地复制** → 放大位移**形变**到屏幕中间」
 * （`CuMorphPopup` + `anchorBounds` 那条链）。用户否掉的是**那一种进入方式**，
 * 所以这里不是调它的参数，而是**换掉机制**：容器从形变浮窗换成
 * [CuSheetPopup]（面板从屏幕底部升起），起点从"被点的那一行"变成"屏幕底边"。
 *
 * ## 分工（与 0.1.21 相同，只有外壳变了）
 *
 * | | 角色 |
 * |---|---|
 * | 本文件 | **外壳**：进入 / 退出动画（[CuSheetPopup]）、顶栏标题、关闭路径、把保存 / 删除接到 handle |
 * | [RemoteCredentialForm] | **内容**：六协议字段、底部三按钮（测试 / 取消 / 保存）、测试悬窗、密钥选择器 |
 *
 * 契约（`form-engineer` 那边保持不变，本文件只依赖它）：
 *
 * ```
 * RemoteCredentialForm(handle, modifier, contentPadding, onDismiss)
 *   └ Column { LazyColumn(weight(1f), contentPadding); FormActionBar }
 * ```
 *
 * 外壳因此**必须给内容一块有界高度** —— [CuSheetPopup] 的 `body` 槽正是
 * `fillMaxWidth().weight(1f)` 的那块（顶栏 / 指示条之外的全部高度）。
 *
 * ## 与协议浮层的生命周期（用户明确要求过，这里逐条对上）
 *
 * 用户原话（两句必须一起读）：
 *
 * > **点击取消后关闭悬窗，此时显示界面应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）**
 * > **点击保存按钮则同时关闭配置悬窗与 6 个选择网络存储协议的悬窗**
 *
 * | 时机 | 配置面板 | 6 项协议浮层 | 实现 |
 * |---|---|---|---|
 * | 点一行协议 | 从屏幕底部升起 | **保持挂载**（一帧都没卸载） | `RemoteStoreController.pickProtocol` 只写 `editing`，不碰 `pickerVisible` |
 * | 取消 / 返回 / 点遮罩 / 顶栏叉 | 平滑降下 → 播完才卸载 | **原地不动**，连**重新组合都没有** | 外壳只 `closing = true`；播完 `onDismissed` → 宿主 `dismissEditing()`（只清 `editing`） |
 * | 保存 | 降下 | **一起关** | `controller.onSaved` 同时清 `editing` 与 `pickerVisible` |
 *
 * **为什么这条要求把"全屏路由推入"方案否决掉了**：路由推入是 `AnimatedContent`
 * 换页，协议浮层属于上一页的子树 ⇒ 它会被整体卸载；取消时"回来"只能是**重新组合**
 * 一次，那 6 项会**重播一遍进场动画**（用户会看到"取消 → 六项闪一下又出现"）。
 * 组合内浮层（本文件）不存在这个问题：协议浮层从头到尾没被卸载，取消时它就是原样在那儿。
 * 完整评估见 `docs/T2-ENTER-ANIM.md` §1。
 *
 * ## 为什么这里自己拿一个 `closing` 标记，而不是把开关交给宿主
 *
 * 宿主（`RemoteStoreHost`）用 `controller.editing?.let { … }` 决定挂不挂这个组合：
 * **卸载即关闭**。若外壳把"关闭"直接报给宿主，组合会在同一帧被拆掉 ——
 * 降下动画一帧都播不出来（这正是 0.1.21 修掉的"返回时直接消失"的成因，
 * 换动画不改变这条机制，所以照搬）。
 * 所以外壳自己先记 `closing = true` → 动画播完 → 才回调宿主卸载。
 *
 * @param anchorBounds **0.1.22 起不再参与任何动画，保留只为调用点兼容**。
 *   形变那一版用它当"展开起点 / 收回终点"（被点的协议行矩形）；底部面板的起点是
 *   **屏幕底边**（一个常量），不需要锚点。留着它是因为 `RemoteStoreHost` 仍在传
 *   `controller.credentialAnchor`（那个字段本身也在给协议浮层当兜底起点用），
 *   删掉参数会让一份**不在本任务可改范围**内的文件编译不过。
 *   ⚠️ **不要**再往这个值上加新的动画语义：它是历史遗留，不是"起点"。
 * @param initial 初始配置（新建 = `RemoteConfig.draft(protocol)`；编辑 = 已保存那条）。
 * @param isNew 是否新建（决定标题与是否显示删除）。
 * @param onDismiss 降下动画**播完**后调用。
 * @param onSaved 保存成功。
 */
@Composable
@Suppress("UNUSED_PARAMETER")
fun BoxScope.CuRemoteCredentialPopup(
    anchorBounds: Rect,
    initial: RemoteConfig,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSaved: (RemoteConfig) -> Unit,
    onToast: (String) -> Unit = {},
) {
    val handle = rememberRemoteFormHandle(initial = initial, isNew = isNew)

    // 一次打开 = 一次升起。外套挂载时 `show` 从 false → true 打出"升起"那一拍，
    // 用户请求关闭时置 false，降下播完由 `onDismissed` 通知宿主卸载。
    var closing by remember(initial) { mutableStateOf(false) }

    // ── 关闭后要区分「保存」还是「取消」（用户对协议浮层的要求不同）──────────
    //
    // 用户原话：
    //   · 取消 ⇒「显示界面应仍是那 6 个选择网络存储协议的悬窗（本来就没关闭）」
    //   · 保存 ⇒「同时关闭配置悬窗与 6 个选择网络存储协议的悬窗」
    //
    // 两条路在**表单那一侧是同一个回调**（`RemoteCredentialForm` 的 `onDismiss`，
    // 它的保存按钮是 `handle.save { saved -> onDismiss() }`），表单不告诉我们
    // "这是保存还是取消"。而外壳持有 `onSaved` / `onDismiss` 这一对，正是要在这里分流。
    //
    // 判据取**存档**而不是某个 UI 标志：`handle.save` 的唯一落盘路径是
    // `RemoteStoreStore.upsertWithCredentials`（先写 Keystore 再 upsert），
    // 所以"挂载时的存档快照 → 现在这条记录变了"**等价于**"刚刚保存成功"。
    //
    // | 场景 | 挂载快照 | 关闭时 | 判定 |
    // |---|---|---|---|
    // | 新建（从协议浮层进来） | `null`（新 id 还不在存档里） | 已 upsert | **保存** ✅ |
    // | 编辑 + 改了东西 | 旧配置 | 新配置 | **保存** ✅ |
    // | 编辑 + 一个字都没改就点保存 | 旧配置 | 旧配置 | 判成**取消**（见下） |
    // | 取消（任何路径） | 旧配置 / `null` | 没变 | **取消** ✅ |
    //
    // 第三行是唯一判不准的角落，且**没有可见后果**：从「长按已保存项 → 编辑」
    // 进来的那条链上协议浮层**本来就没开**（`RemoteStoreController.edit` 走的是
    // `actionTarget`），所以"没关浮层"这件事看不见。反过来若为此把判据放宽
    // （例如看 `credentialRef` 存不存在），编辑态会**每次取消**都误判成保存、
    // 把浮层关掉 —— 那才是真的违反用户要求。宁可漏判，不可误判。
    //
    // 判据本体抽成纯函数 [credentialCloseWasSaved]（`CredentialCloseDecision.kt`），
    // 好让 JVM 单测把四条场景逐个钉死 —— 这一处**没有任何编译期或运行期的提示**
    // 会告诉你"取消时浮层被一起关了"，只有测试能守住。
    val mountSnapshot = remember(initial.id) { RemoteStoreStore.get(initial.id) }

    val requestClose: () -> Unit = { closing = true }

    /**
     * 降下动画播完之后的分流（[CuSheetPopup] 的 `onDismissed`）。
     *
     * - **保存过** ⇒ `onSaved(persisted)`：宿主 `RemoteStoreController.onSaved`
     *   同时清 `editing` 与 `pickerVisible` ⇒ 配置面板与 6 项浮层**一起关**。
     * - **没保存** ⇒ `onDismiss()`：宿主 `dismissEditing()` **只清 `editing`**，
     *   协议浮层保持挂载 ⇒ 用户看到的仍是那 6 项（一个像素都没动过）。
     */
    val finishClose: () -> Unit = {
        val storedNow = RemoteStoreStore.get(handle.config.id)
        if (credentialCloseWasSaved(mountSnapshot, storedNow)) {
            onSaved(storedNow!!)
        } else {
            onDismiss()
        }
    }

    CuSheetPopup(
        show = !closing,
        onDismissRequest = requestClose,
        onDismissed = finishClose,
        title = handle.title,
        // ── 高度：0.66 → 0.80 → **0.84**（0.1.22，两次上调的理由见下）──────────
        //
        // 0.1.21 把形变浮窗收到 0.66（当时的要求是"悬窗不要占满屏幕"）。但那一版
        // 的表单是**自绘 Row + TextField** 的长表单，0.66 在 411×914dp 上只有约
        // 600dp，实机结果是**内容被裁切、底部溢出**（用户本次批评的第一条）。
        //
        // 换成底部面板 + 表单按 miuix 分组行重做（`form-engineer` 并行）之后，
        // 一屏要放的是"分组标题 + 卡片行"，行高比自绘框更矮，但行数更多；
        // 与 `form-engineer` 对齐的实测区间是 **0.78~0.82**，取 **0.80**：
        //
        // | 比例 | 411×914dp 上的可用高（扣掉状态栏/导航栏） | 结论 |
        // |---|---|---|
        // | 0.66 | ≈ 505dp | 六协议任一表单都放不下第二屏 → 裁切（用户上版截图） |
        // | **0.80** | ≈ 610dp | 表单正常滚动，动作条在底栏固定可见 |
        // | 0.88 | ≈ 672dp | 面板顶到状态栏下沿，"从下面升起来"的层次感消失 |
        //
        // ## 0.80 → 0.84 的第二次上调（实测驱动，不是"再大一点")
        //
        // 按 `docs/T2-ENTER-ANIM.md` §10 的实测：六份表单滚到底后距离固定动作条的余量
        // 是 154~176 px，**最紧的 SMB 只有 154 px**；而一个"带说明行"（标题+灰字）是
        // **158 px** ⇒ 0.80 下**连给某一行补一句灰字都会贴底**（差 4 px）。
        //
        // 0.84 把面板从 1920 px 抬到 2016 px，SMB 余量 154 → **250 px**，
        // 于是"纯行 1 个（余 103px）+ 带说明行 1 个（余 92px）"都放得下。
        // 天花板是 0.904（`safeHeight 2169.5 / 2400`，再大完全无效且不报错）；
        // 0.86 虽然能多塞，但纯行只剩 4 px —— 那是运气不是预算。
        //
        // 常量本身在 [SheetPopupHeightFraction]（`ui/glass/CuSheetPopup.kt`），
        // 这里显式传一次是为了让"配置界面用 0.84"这件事**在本文件里可读**，
        // 而不是藏在容器默认值里。
        heightFraction = SheetPopupHeightFraction,
        // 表单只有一列字段，560dp 已够宽（更宽会让眼睛在左右之间来回扫行尾）。
        maxWidth = 560.dp,
        // ⚠️ 这里**不能**把顶栏高度加进 top：顶栏是容器自己画的、与内容**并排**
        // 在同一个 Column 里（`CuSheetPopup` 的 handle + header + body），
        // 内容区起点本来就在顶栏下面。再补一次 top 会在标题与第一项之间留出空白。
        // 只留底部一点点安全区（最后一项不要贴到面板下沿）。
        contentPadding = PaddingValues(bottom = 8.dp),
        // ── 顶栏**不放**保存 ────────────────────────────────────────────────
        //
        // 规格第一条：「所有添加界面统一都带测试…取消，保存按钮」——
        // 三个动作固定在**底部动作条**里（`RemoteCredentialForm` 的 `FormActionBar`）。
        // 顶栏只留「标题 + 叉」，理由与 0.1.21 相同：
        // - 三个动作必须成组出现，分开会让"测试"和"保存"隔着整张表单；
        // - 同一动作两个入口（顶栏 + 底栏）会让 enabled 判据必须手工同步。
        //
        // 叉仍然只 `closing = true`（与底栏「取消」完全同一条路径 ⇒ 同一段降下动画）。
    ) { padding ->
        RemoteCredentialForm(
            handle = handle,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = padding,
            onDismiss = requestClose,
            onToast = onToast,
        )
        // ⚠️ 删除入口**不在这里**。
        //
        // 0.1.21 的形变外壳在表单一旁另画了一条 `CredentialDeleteBar`，而表单自身
        // 的滚动内容末尾**也**有一个「删除这条网络存储」（编辑态）。两个入口同时存在
        // 会出现两条一模一样的红色按钮。
        //
        // 本版收敛到**一处**：删除跟着表单走（它是"这条记录的最后一个字段"，
        // 滚到底才看得到，也符合"危险动作不该在拇指区随手可点"）。
        // 保存 / 取消 / 叉仍然由外壳接管（它们改的是"这个浮层"的状态，不是记录本身）。
    }
}
