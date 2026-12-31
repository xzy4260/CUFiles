package com.cufiles.ui.components

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus

/**
 * 「最后一次 `showMenu` 的请求」—— 应用内选区浮层的**唯一输入**。
 *
 * ## 为什么需要它（而不是在 `showMenu` 里直接画）
 *
 * `TextToolbar.showMenu` 是一个**普通函数**（不是 `@Composable`），它拿到的
 * `Rect` 与四个回调必须**立刻**存下来，再由浮层那一层在下一帧渲染。
 * 若直接在 `showMenu` 里触发重组，调用点会落在文本控件的内部协程里，
 * 状态写入时机与组合时机不同步，实机表现为"长按后第一帧没有浮层"。
 *
 * 因此这里只做**记录**，绘制由 [CuSelectionToolbarHost] 在组合里读。
 *
 * @property rect 选区在 **root 坐标**里的矩形（库给的就是 root 坐标）。
 * @property onCopy 复制回调；`null` = 这一项不该出现。
 * @property onPaste 粘贴回调；`null` = 这一项不该出现。
 * @property onCut 剪切回调；`null` = 这一项不该出现。
 * @property onSelectAll 全选回调；`null` = 这一项不该出现。
 *
 * ⚠️ **参数顺序是库契约，不要按直觉重排**：`showMenu(rect, onCopy, onPaste,
 * onCut, onSelectAll)`。从 `androidx.compose.foundation 1.13.0` 的
 * `BasicTextField$textToolbarHandler$1$1.showTextToolbar` 字节码逐条核实
 * （见 `docs/VISUAL-SPEC-024.md` §2.3），**不是**很多资料里说的
 * "cut 在前"。
 */
data class CuSelectionRequest(
    val rect: Rect,
    val onCopy: (() -> Unit)?,
    val onPaste: (() -> Unit)?,
    val onCut: (() -> Unit)?,
    val onSelectAll: (() -> Unit)?,
) {
    /**
     * 这次请求里**至少有一个**动作。全部为 `null` 时浮层不该出现 ——
     * 这正是"只读文字不出现剪切/粘贴"在只读 + 无选区时落到"一个动作都没有"的
     * 情况（只剩全选，而全选在空文本上也是 null）。
     */
    val hasAnyAction: Boolean
        get() = onCopy != null || onPaste != null || onCut != null || onSelectAll != null
}

/**
 * 屏蔽系统工具条的自定义 [TextToolbar]（0.1.24 t4）。
 *
 * ## 它做什么 / 不做什么
 *
 * **不做**：`startActionMode`。也就是说系统那条剪切/复制/粘贴工具条
 * （`AndroidTextToolbar` 走 `ActionMode`，SDK≥23 走
 * `FloatingTextActionModeCallback`）**根本不会被创建** ——
 * 这就是"不使用系统弹出的工具条"的实现方式，也是"不能两套菜单同时出现"的
 * 结构性保证（只有一套可能存在）。
 *
 * **做**：把这次请求记进 [requests]，交给 [CuSelectionToolbarHost] 画。
 *
 * ## ⚠️ 它只有在 `ComposeFoundationFlags.isNewContextMenuEnabled == false` 时才会被调用
 *
 * 这是本轮最关键的一条，**不是**防御性说明：
 *
 * `androidx.compose.foundation 1.13.0` 里 `TextFieldSelectionState.showTextToolbar()` 的
 * 第一条指令是读 `ComposeFoundationFlags.isNewContextMenuEnabled`，为 `true` 时
 * 走 `toolbarRequester.show()`（新 context menu 体系），**根本不碰**
 * `TextToolbar`；为 `false` 才走 `textToolbarHandler.showTextToolbar(...)`
 * → 也就是 [TextToolbar.showMenu]。
 * `SelectionManager.updateSelectionToolbar()` 同构。
 * 而该 flag 的默认值由 `ComposeFoundationFlags_androidKt
 * .isNewContextMenuInitiallyEnabled()` 给出，字节码是 `iconst_1; ireturn` ⇒ **默认 true**。
 *
 * ⇒ **不关这个开关，本类永远不会被调用，写得再对也是零效果。**
 * 开关在 `App.onCreate` 里设一次（见那里的注释）。
 *
 * @param requests 请求槽（由 [CuSelectionToolbarHost] 提供并观察）。
 * @param onShow 每次 `showMenu` 时额外通知（用于打点 / 测试判据）。
 */
class CuTextToolbar(
    private val requests: CuSelectionRequests,
    private val onShow: ((CuSelectionRequest) -> Unit)? = null,
) : TextToolbar {

    private var currentStatus: TextToolbarStatus = TextToolbarStatus.Hidden

    /**
     * `TextToolbar` 的抽象成员（javap 实测：只有 `showMenu(5 参)` / `hide()` / `getStatus()`
     * 三个是 abstract；6 参那一个是**带默认实现**的 default 方法）。
     */
    override val status: TextToolbarStatus
        get() = currentStatus

    /**
     * **`TextToolbar` 的唯一抽象 `showMenu`**（rect + 4 个可空回调）。
     *
     * ## 参数顺序（库契约，**不要按直觉重排**）
     *
     * `showMenu(rect, onCopyRequested, onPasteRequested, onCutRequested, onSelectAllRequested)`
     *
     * 从 `androidx.compose.foundation 1.13.0` 的
     * `BasicTextField$textToolbarHandler$1$1.showTextToolbar` 字节码逐条核实：
     * 五个 `menuItem` lambda 依次是
     * `$1 = canShowCopyMenuItem → copy`、`$2 = canShowPasteMenuItem → paste`、
     * `$3 = canShowCutMenuItem → cut`、`$4 = canShowSelectAllMenuItem → selectAll`、
     * `$5 = canShowAutofillMenuItem → autofill`；
     * 再由 `AndroidTextToolbar.showMenu` 的字节码把第 2/3/4/5/6 个实参分别
     * `setOnCopyRequested` / `setOnPasteRequested` / `setOnCutRequested` /
     * `setOnSelectAllRequested` / `setOnAutofillRequested` —— 与上面的顺序一致。
     *
     * **很多资料说"cut 在前"，那是错的。**
     *
     * @param onCopyRequested 复制；`null` = 这一项不该出现。
     * @param onPasteRequested 粘贴；`null` = 这一项不该出现。
     * @param onCutRequested 剪切；`null` = 这一项不该出现。
     * @param onSelectAllRequested 全选；`null` = 这一项不该出现。
     */
    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        val request = CuSelectionRequest(
            rect = rect,
            onCopy = onCopyRequested,
            onPaste = onPasteRequested,
            onCut = onCutRequested,
            onSelectAll = onSelectAllRequested,
        )
        // 没有任何动作 ⇒ 不弹浮层（否则会是一枚空的玻璃条）。
        if (!request.hasAnyAction) {
            requests.clear()
            currentStatus = TextToolbarStatus.Hidden
            return
        }
        requests.show(request)
        currentStatus = TextToolbarStatus.Shown
        onShow?.invoke(request)
    }

    override fun hide() {
        requests.clear()
        currentStatus = TextToolbarStatus.Hidden
    }
}
