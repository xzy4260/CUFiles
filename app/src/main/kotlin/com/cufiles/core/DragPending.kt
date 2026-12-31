package com.cufiles.core

import com.cufiles.core.Slot

/**
 * 长按拖放的**待定态状态机**（0.1.24 t14 ②）。
 *
 * ## 用户原话（本文件的全部依据）
 *
 * > 「长按进入**待定状态**，**原地松手显示原菜单**，**移动则开始拖动**。」
 *
 * 并且（队长浓缩的 8 条可断言判据中的前 3 条）：
 *
 * | # | 判据 |
 * |---|---|
 * | 1 | 长按后**不拖动** ⇒ 弹**原文件菜单** |
 * | 2 | **长按前滑动** ⇒ 仍是滚动（**不弹任何东西**） |
 * | 3 | 长按后移动 > `touchSlop` ⇒ 进拖动态 |
 *
 * ## 为什么它是一个独立的状态机，而不是散在 `pointerInput` 里
 *
 * 三条理由，每条都是本轮的既有教训：
 *
 * | 理由 | 对应教训 |
 * |---|---|
 * | **纯函数、JVM 可测** | 手势最难在设备上复现；而"状态转移对不对"完全可以离线穷举 |
 * | **与渲染层解耦** | `PointerInputScope` 里写 `if/else` 无法单测（没有 Compose 测试依赖）|
 * | **一处真值源** | 本轮反复出现"两份判据漂移"；手势判据只该有一份 |
 *
 * ## 三态，而不是"拖 / 不拖"两态
 *
 * 用户明确要求「**长按进入待定状态**」——"待定"是**独立的一态**：
 * 手指还按着、但用户还没决定是"松手看菜单"还是"移动去拖动"。
 * 少了这一态，就只能把长按直接当成"开始拖动"，那样**原地松手会什么都不发生**
 * （用户要的是弹原菜单）。
 */
sealed interface DragPending {

    /** 什么都没发生（未长按）。 */
    data object Idle : DragPending

    /**
     * **待定态**：长按已触发，但手指还没移动超过 `touchSlop`。
     *
     * 此时：
     * - **原地松手** ⇒ 弹原文件菜单（判据 1）
     * - **移动超过 slop** ⇒ 转 [Dragging]（判据 3）
     */
    data class Pending(
        val slot: Slot,
        /** 被长按的条目 id（`FileEntry.id`）。 */
        val entryId: String,
        /** 长按那一刻的按下点（用于算位移）。 */
        val downX: Float,
        val downY: Float,
    ) : DragPending

    /**
     * **拖动态**：已越过 `touchSlop`，手指移动中。
     *
     * 此时**松手不再弹原菜单**，而是进入"投放判定"（判据 4：只在另一栏文件区松手才弹面板）。
     */
    data class Dragging(
        val slot: Slot,
        val entryId: String,
        /**
         * 当前指针位置，**窗口坐标**（不是本节点局部坐标）。
         *
         * ## ⚠️ 为什么必须是窗口坐标
         *
         * `DropZone.fileArea` 也是窗口坐标（见它的 KDoc），而 `resolveDropTarget`
         * 用 `contains(x, y)` **直接比较**这两者 ⇒ **必须同一坐标系**，否则恒 false。
         *
         * ⇒ 换算发生在 `BrowserPane`：
         * `change.position`（**局部**）+ `paneOriginInWindow`（本栏的窗口原点）。
         *
         * ## ⚠️ 这段 KDoc 曾经写"局部坐标"，而实现早已传窗口坐标
         *
         * 两者矛盾会让读代码的人**去"修正"一个本来正确的换算** ——
         * 因为**读代码的人会相信注释，而不是去追踪数据流**。
         */
        val x: Float,
        val y: Float,
    ) : DragPending
}

/**
 * 待定态状态机的**全部状态转移**（纯函数，无副作用）。
 *
 * 每个转移都对着用户的一条判据；注释里写明"这条转移守的是哪一句"。
 */
object DragPendingMachine {

    /**
     * 长按触发（判据：**长按后进入待定态**）。
     *
     * ## 为什么多选态返回 [DragPending.Idle]
     *
     * 队长裁定 + 我的默认：**多选态下长按维持现状**（不进入待定态）。
     * 理由（写进文档）：需求的拖放规则针对**单条目**长按；而"多选态拖放"
     * 的语义（拖全部选中？拖一个？）**未定义** ⇒ 本轮不发明。
     */
    fun onLongPress(
        selectionMode: Boolean,
        slot: Slot,
        entryId: String,
        downX: Float,
        downY: Float,
    ): DragPending =
        if (selectionMode) {
            DragPending.Idle
        } else {
            DragPending.Pending(slot, entryId, downX, downY)
        }

    /**
     * 指针移动（判据 3：**长按后移动 > touchSlop ⇒ 进拖动态**）。
     *
     * @param touchSlop 系统的触摸阈值（像素）。**必须由渲染层传入真实值**
     *   （`ViewConfiguration.touchSlop`），不要在这里猜一个常量 ——
     *   不同 dpi 的手感完全不同，而猜出来的值会让"轻轻一抖就变拖动"。
     */
    fun onMove(
        state: DragPending,
        x: Float,
        y: Float,
        touchSlop: Float,
    ): DragPending = when (state) {
        is DragPending.Idle -> state
        is DragPending.Pending -> {
            val dx = x - state.downX
            val dy = y - state.downY
            // ⚠️ 用**欧氏距离**而不是 `max(|dx|,|dy|)`：
            // 后者在 45° 斜向拖动时阈值偏大（√2 倍），会让斜拖比直拖"更难开始"。
            if (dx * dx + dy * dy > touchSlop * touchSlop) {
                DragPending.Dragging(state.slot, state.entryId, x, y)
            } else {
                state
            }
        }
        is DragPending.Dragging -> state.copy(x = x, y = y)
    }

    /**
     * 松手（判据 1：**原地松手 ⇒ 弹原菜单**；判据 4/7：拖动态松手 ⇒ 投放判定）。
     *
     * @return 松手后该做什么。
     */
    fun onRelease(state: DragPending): ReleaseOutcome = when (state) {
        // 未长按 / 多选态：什么都没发生（滚动或点击由别的路径处理）
        is DragPending.Idle -> ReleaseOutcome.Nothing

        // ⭐ 判据 1：**原地松手 ⇒ 弹原文件菜单**
        //
        // 这正是"待定态"存在的意义 —— 若把长按直接当拖动，这里就永远不会弹菜单，
        // 而用户的长按习惯（1.2.0 起就是"长按出操作菜单"）会被打断。
        is DragPending.Pending -> ReleaseOutcome.ShowContextMenu(state.slot, state.entryId)

        // 判据 4：拖动态松手 ⇒ 进入投放判定（**不在同栏 / 不在有效区 ⇒ 什么都不做**）
        is DragPending.Dragging -> ReleaseOutcome.Drop(state.slot, state.entryId, state.x, state.y)
    }

    /**
     * 取消（返回键 / 手势被系统抢走 / 页面切走）。
     *
     * **不产生任何动作** —— 与 [onRelease] 不同：取消不该弹菜单、也不该投放。
     */
    fun onCancel(): DragPending = DragPending.Idle
}

/** 一栏在窗口坐标系里的**投放敏感区**（0.1.24 t14 ② 判据 4/6/8）。 */
data class DropZone(
    /** 这一栏的槽位。 */
    val slot: Slot,
    /** **文件区**的窗口坐标矩形（**不含**顶栏 / 底栏 / 侧栏）。 */
    val fileArea: WidgetRect,
)

/**
 * 窗口坐标系里的矩形（`androidx.compose.ui.geometry.Rect` 的最小等价物）。
 *
 * ## 为什么 `core/` 不直接用 `androidx.compose.ui.geometry.Rect`
 *
 * `core/` 不依赖 Compose（这是 `DualPaneNavigator` / `Paths` 等可 JVM 单测的前提）。
 * 让一个纯判据为了一个矩形类型去依赖整个 `ui` 栈，就会把"可离线穷举"变成"要起设备"。
 * ⇒ 这里用一个 4 个 Float 的 data class；渲染层在边界处转换（那一层本来就依赖 Compose）。
 */
data class WidgetRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    /** 点是否在这个矩形内（**含边界** —— 手指压在列边不算"外面"）。 */
    fun contains(x: Float, y: Float): Boolean =
        x >= left && x <= right && y >= top && y <= bottom
}

/**
 * 松手落点判定（判据 4 / 6 / 7 的**唯一判据**）。
 *
 * ## 用户原话与边界表（队长裁决 A′）
 *
 * > 「**只有在另一栏文件区域松手**」
 *
 * | 落点 | 处理 | 依据 |
 * |---|---|---|
 * | **另一栏文件区**（含空白处、含任意行） | ✅ **投放**，目标是**该栏当前目录** | A′：空白处也表达"丢到这个目录" |
 * | **本栏**任意位置 | ❌ 不投放 | 判据 4 |
 * | **顶栏 / 底栏 / 侧栏 / 悬浮层** | ❌ 不投放 | A：它们不是文件区 |
 * | **屏幕外 / 拖出窗口** | ❌ 不投放 | 判据 4 |
 *
 * ## 为什么"落在某一行上"**不**影响目标（判据 6）
 *
 * 用户原话：「即使手指落在某个文件夹行上，也**不自动改投该子文件夹**」。
 *
 * ⇒ 本函数**只判"落在哪一栏的文件区"**，**完全不知道行** —— 于是判据 6 **结构上成立**，
 * 不是"我记得不去查行"。这与本轮"让错误不可表示"的最高修复形态一致。
 *
 * @param releaseX 松手点的窗口 X。
 * @param releaseY 松手点的窗口 Y。
 * @param sourceSlot 发起拖动的那一栏。
 * @param zones 各栏的投放敏感区（渲染层实测得到）。
 * @return 投放目标栏；**不是有效落点**时返回 `null`（调用方据此"什么都不做"）。
 */
fun resolveDropTarget(
    releaseX: Float,
    releaseY: Float,
    sourceSlot: Slot,
    zones: List<DropZone>,
): Slot? {
    for (zone in zones) {
        // 判据 4：**本栏不投放**（用户只允许跨栏）。
        if (zone.slot == sourceSlot) continue
        if (zone.fileArea.contains(releaseX, releaseY)) return zone.slot
    }
    return null
}

/** [DragPendingMachine.onRelease] 的结果。 */
sealed interface ReleaseOutcome {

    /** 什么都没发生（未长按 / 多选态 / 已取消）。 */
    data object Nothing : ReleaseOutcome

    /**
     * 弹**原文件菜单**（判据 1）。
     *
     * @property slot 发起长按的那一栏。
     * @property entryId 被长按的条目。
     */
    data class ShowContextMenu(val slot: Slot, val entryId: String) : ReleaseOutcome

    /**
     * 进入**投放判定**（判据 4/6/7/8）。
     *
     * ⚠️ 这个 [x]/[y] 是**窗口坐标**（与 `DropZone.fileArea` 同源），
     * 而"是否落在另一栏文件区"由 [resolveDropTarget] 判 —— **状态机不知道布局**，
     * 也不该知道（它的可测性正建立在这一分工上）。
     *
     * **⚠️ 此处曾写"局部坐标"，与实现矛盾** —— 那会让读代码的人以为
     * `resolveDropTarget` 在比较两个不同坐标系，从而去"修正"正确的换算。
     */
    data class Drop(val slot: Slot, val entryId: String, val x: Float, val y: Float) : ReleaseOutcome
}

/**
 * 投放面板打开期间，目标是否**仍然有效**（0.1.26 判据 8）。
 *
 * ## 用户原话
 *
 * > 「面板显示期间若目标**失效**，取消并提示，**不得悄悄改投新目录**」
 *
 * ## ⚠️ 「失效」= **执行时不可用**，不是「中间变过」
 *
 * 用户切到别处又切回**同一目录** ⇒ 目标**仍然可用** ⇒ **应当允许执行**。
 * ⇒ 若按"中间不能变过"去实现，会**多拦一个用户允许的场景**。
 *
 * 这与 [DragPendingMachine] 那条"判据要比需求宽"相反：**这条恰好等于需求，不多不少。**
 *
 * ## ⚠️ 前提：`FileLocation` 的判等是**结构化**的，而 `LocalPath.of()` 会 `Paths.normalize`
 *
 * | 前提 | 若前提不成立 |
 * |---|---|
 * | 两个 `FileLocation` 都经 `of()` / 规范化构造 | **同一目录会不相等 ⇒ 本判据误报"目标已改变"** |
 *
 * 当前全仓仅 **3 处**绕过 `of()` 直接构造 `LocalPath(...)`
 *（`GrantProbe.kt:135`、`PathBreadcrumb.kt:257/260/267`），**传的都是已规范化的常量** ⇒ 不会失配。
 *
 * **这条风险不是猜测**：`DropTargetInvalidTest` 用双斜杠输入（`"/…//x"` vs `of("/…//x")`）
 * **证明了"绕过 `of()` 会失配"是真的**。
 *
 * ## 为什么它在 `core/` 而不是 `ui/browser/`
 *
 * | 先例 | 返回类型 | 归属 |
 * |---|---|---|
 * | `deleteDialogState` / `renameDialogState` | 密封接口的 **UI 状态** | `ui/` |
 * | **[dropTargetInvalid]** | **`Boolean`（纯判据）** | **`core/`** |
 * | [resolveDropTarget] | 纯判据 | `core/` |
 *
 * ⇒ 它只依赖 `FileLocation`，**不需要 UI 层的任何东西**；
 * 且与 [resolveDropTarget] 同族 —— 放一起才看得出
 * 「`DropZone` → `resolveDropTarget` → `dropTargetInvalid` → 执行」这条链。
 *
 * @param snapshot 松手那一刻目标栏的目录。
 * @param current 用户点动作那一刻目标栏的目录。
 * @return `true` = 目标已失效（调用方**取消并提示**）；`false` = 可以执行。
 */
internal fun dropTargetInvalid(snapshot: FileLocation, current: FileLocation): Boolean =
    snapshot != current
