package com.cufiles.ui.browser

import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import com.cufiles.ui.components.CuDragPreview
import com.cufiles.ui.components.SelectionDragStack
import com.cufiles.ui.components.CuSymbols
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerId
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry

/**
 * 0.1.81：松手到另一栏时的目标失效校验（与松手面板 `performDrop` 共用
 * `core.dropTargetInvalid` 这一份判据；压缩包条目直接复制分支从这里调用，
 * 不把第二份比较内联进 `BrowserScreen`）。
 */
internal fun staleDropTargetSnapshot(snapshot: com.cufiles.core.FileLocation, current: com.cufiles.core.FileLocation): Boolean =
    com.cufiles.core.dropTargetInvalid(snapshot, current)

/**
 * 跨栏拖放的**唯一手势所有者**（0.1.27 t20）。
 *
 * ## 为什么必须"唯一"
 *
 * 用户原话（这是整个重做的理由）：
 *
 * > 「不要让 `combinedClickable(onLongClick)`、另一个 `detectDragGesturesAfterLongPress`、
 * >  列表项的 `Popup` 再加最外层手势**同时争抢同一根手指**。
 * >  **如果长按时先打开了可获焦的 Popup，再想靠原列表接着跟踪拖动，这个设计就错了。**」
 *
 * 改前正是那样：`FileRow` 的 `Card(onLongPress=)` 起拖 + `BrowserPane` 的
 * `pointerInput(dragSession)` 跟踪移动 + `DragSession` 自己的状态机 ——
 * **三处都在同一根手指上，于是"点复制又弹长按面板"（两个交互串线）。**
 *
 * ## 本类的职责边界
 *
 * | 做 | 不做 |
 * |---|---|
 * | **持有**手势状态（Idle / Armed / Dragging）| 画任何东西（视觉由 `DragPreviewOverlay` 读状态后画）|
 * | **接收**行登记（哪一行在哪）| 量布局（行边界由两栏上报，见 [registerRows]）|
 * | **判定**命中与落点 | 执行传输（由 `startDropTransfer` 负责）|
 *
 * **⇒ 判据与视觉与执行三者分离** —— 这是本轮"让错误不可表示"的一贯做法。
 *
 * ## 坐标系（用户明确要求）
 *
 * > 「手势、行边界和预览**统一用 host 局部像素坐标**；定位窗口级 Popup 时才转换一次到窗口坐标。
 * >  **禁止混用 dp、屏幕坐标、列表行局部坐标。**」
 *
 * ⇒ 本类里**所有**坐标都是 `host 局部像素`：
 * - 行边界：栏上报 `boundsInWindow()`，**减去 host 的 window 原点**后交进来
 * - 手指位置：`PointerInputChange.position` 本来就是 host 节点的局部坐标
 * - 预览偏移：直接用 host 局部坐标
 * - **唯一**的转换点在 `DragPreviewOverlay` 定 Popup 时（一次）
 */
@Stable
class CrossPaneDragHost() {
    // ── 0.1.37 t2：**删掉构造参数 `longPressMillis`**（曾是 `private val … = 500L`）──
    //
    // ## 它为什么该删（这不是清洁癖，是一个**陷阱**）
    //
    // 那个参数**零引用**（`tools/grep-code.sh 'longPressMillis'` 命中 1 行 = 它自己的声明；
    // 真正的读者一律是 `CrossPaneDragHost.LongPressMillis` 这个 `companion` 常量）。
    // ⇒ 它构成一个「**改了等于没改**」的陷阱：
    // ```
    // CrossPaneDragHost(longPressMillis = 800L)   // ← 编译通过、看起来在配置阈值
    //   ⇒ 但没有任何代码读它 ⇒ 实际阈值仍是 LongPressMillis
    // ```
    // 而本工程的既有教训里，"参数有默认值 ⇒ 漏传与故意不传长得一样"是同族问题的另一面：
    // **这里更进一步 —— 参数根本不被读，于是"看起来受控"而实际不受控。**
    //
    // ⇒ 阈值只有一个真值源：[companion] 里的 `LongPressMillis` / `MenuHoldMillis`。
    //   谁将来真的需要按实例注入阈值，**改成被真正读取的形参**，不要恢复这个死参数。


    /**
     * 一行在 **host 局部坐标**里的登记信息。
     *
     * @property paneId 这一行属于哪一栏。
     * @property entryId **稳定 ID**（`FileEntry.id`，不是列表下标 —— 用户明确要求）。
     * @property entry 条目本体（副本要画它的图标与名称）。
     * @property boundsInHost host 局部坐标里的行矩形。
     */
    data class RowRegistration(
        val paneId: Slot,
        val entryId: String,
        val entry: FileEntry,
        val boundsInHost: Rect,
    )

    /** 一栏可投放的目录（用户要求：目标是**该栏当前目录**，不是某一行的子目录）。 */
    data class DropTarget(
        val paneId: Slot,
        val directory: com.cufiles.core.FileLocation,
        val directoryLabel: String,
        /** 该栏**文件区**在 host 局部坐标里的矩形（不含顶栏/底栏）。 */
        val fileAreaInHost: Rect,
    )

    /**
     * 松手点落在的**某个文件夹行**（0.1.31 t52）。
     *
     * ## 为什么它是独立于 [DropTarget] 的一层
     *
     * [DropTarget] 的语义是**「栏」**（该栏当前目录），`targetAt()` 刻意**不知道行**
     * —— 那是判据 4「不擅自投进那一行」的**结构性保证**（靠类型，不靠记得）。
     *
     * 而用户新要求（0.1.31 第 ③ 条）要「拖到文件夹上时**多给两个选项**」——
     * 注意是**多给选项让用户选**，不是"自动投进去"：
     * ```
     * 拖到 folder1 行上松开 ⇒
     *   复制到「folder1」        ← 只有用户**明确点**了才进 folder1
     *   移动到「folder1」
     *   复制到「右栏」当前目录    ← 默认/安全选项仍在
     *   移动到「右栏」当前目录
     * ```
     * ⇒ 安全内核（不擅自投进）**保留**：默认组仍是当前目录，进文件夹必须用户点。
     *
     * ## 所以它是「行」这一层
     *
     * 与 [RowRegistration] 不同：这里只关心"这一行是文件夹吗 + 它的完整位置"，
     * 不关心矩形（矩形用于命中，已在 `hitTest` 里用完）。
     *
     * @property entry 该文件夹条目。
     * @property targetLocation 该文件夹**本身**的位置。用 `entry.toLocation()` 产出
     *   （**不是** `RemotePaths.join` —— 那会丢 `configId`，两条配置 chroot 到同一根时会误判）。
     * @property label 显示用名词（「folder1」）。
     */
    data class FolderHit(
        val entry: FileEntry,
        val targetLocation: com.cufiles.core.FileLocation,
        val label: String,
    )

    /**
     * 拖放状态机（用户原话的三态）。
     *
     * ```
     * Idle ──长按成立──▶ Armed ──原地抬起──▶ FileActions（由 overlay 表达）
     *                      └──移动>阈值──▶ Dragging ──异栏有效抬起──▶ DropChoice
     *                                                 └──其他──▶ Idle
     * ```
     *
     * ## ⚠️ 0.1.37 t2：`Armed` **不再画副本**（用户裁决变更，见 [Armed] 的 KDoc）
     *
     * 「`Armed` 会画出副本」是 0.1.27~0.1.36 的行为；本轮用户明确要求相反。
     * ⇒ 副本的渲染条件收窄为 **`Dragging`**（由派生只读 [showsPreview] 表达），
     *   而 `Armed` 仍然承担"手势已接管 / 源行已标识 / 滚动已锁"这三件事 ——
     *   **状态机本身没有变化**，只是"谁画副本"变了。
     *
     * **⚠️ `FileActions` / `DropChoice` 不在这里** —— 它们是 `Overlay` 的态（互斥），
     * 由 `BrowserScreen` 持有。本类只管**手指**。
     */
    sealed interface DragState {
        data object Idle : DragState

        /**
         * **长按已成立**（手势已被拖放接管），但**屏幕上不浮出任何副本**。
         *
         * ## 🔴 0.1.37 t2：用户裁决变更 —— 本分支**不再**画副本，这不是回归
         *
         * 本文件的 KDoc 曾经写着（0.1.27 t20 的用户原话）：
         * > 「`c.arm()` 当场发布预览状态；**这一步不能只记 ID 而不画**。」
         *
         * **0.1.37 用户第 2 条把这条推翻**，原话：
         * > 「能拖动的时候**不要自己浮出来**，**必须拖出来才浮出来**」
         *
         * ⇒ 两个要求方向相反，**以本轮为准**：
         * ```
         * 0.1.27~0.1.36：长按成立 ⇒ 副本当场浮出（用户当时要"立刻看到抓起来了"）
         * 0.1.37 起    ：长按成立 ⇒ **什么都不浮出**；越过 slop 进 [Dragging] 才浮出
         * ```
         *
         * ## ⚠️ 为什么这**不是**"把 0.1.27 的 bug 改回来了"
         *
         * 后人看到"`arm()` 置了 `Armed` 却不画副本"，**很可能以为是漏画而"修回去"**
         * —— 那正是本轮最危险的回归。判据在这两条上：
         * ```
         * ① 长按成立、未移动 ⇒ 屏幕上**没有任何副本**（元素不变，用户看得见"没浮出"）
         * ② 越过 slop ⇒ 副本**当场**浮出且跟手（不经过第二次长按）
         * ```
         * 守门：`DragPreviewShowsOnMoveGuardTest` 钉住这两条 + `showsPreview` 的读法。
         *
         * ## 那么 `Armed` 现在**还剩什么职责**（三条，都不能丢）
         *
         * | 职责 | 由谁读 | 丢了会怎样 |
         * |---|---|---|
         * | 手势已接管（UP 不得当点击） | [`wasLongPressConsumed`] | 长按文件夹 ⇒ 松手**跳进去**（0.1.31 t54 修过） |
         * | **源行**的"被抓起"标识 | [`draggedEntryId`] | 300ms 长按那一下**毫无可见反馈** ⇒ 用户以为"长按没反应" |
         * | 列表滚动锁 | [`isDragging`] | 判据 ⑤ 退化：长按后第一帧还能滚，目标行从指下溜走 |
         *
         * ⇒ **"不浮出副本" ≠ "什么都不发生"**：源行会变暗/描边（行内、非浮层），
         *   滚动会停、UP 会被吃掉 —— 用户仍然读得到"抓起来了"。
         */
        data class Armed(
            val token: Long,
            val source: RowRegistration,
            /** 按下点（host 局部）。 */
            val downPx: Offset,
            /** 手指当前位置（host 局部）。 */
            val fingerPx: Offset,
        ) : DragState

        /** 已越过拖动阈值，副本跟手（0.1.37 起**只有**这一态画副本，见 [showsPreview]）。 */
        data class Dragging(
            val token: Long,
            val source: RowRegistration,
            val downPx: Offset,
            val fingerPx: Offset,
            /** 当前手指下**可接收**的栏；`null` = 没有有效目标。 */
            val hoverTarget: DropTarget?,
        ) : DragState
    }

    /** 当前状态（Compose 可观察）。 */
    var state: DragState by mutableStateOf(DragState.Idle)
        private set

    /**
     * 0.1.83：本次拖动的**多选快照**（空 / null = 普通单条拖动）。
     *
     * 由 `armSelection` 写入，`release` / `cancel` 清空；只用于拖动预览堆叠与松手后
     * 携带到 `ReleaseResult`（选择集合本身仍由 `BrowserState` 持有，**不在这里维护**）。
     */
    var selectionDragEntries: List<FileEntry>? by mutableStateOf(null)
        private set

    /**
     * **拖动是否已接管手势**（0.1.35 t63）——
     * `Armed`（长按成立、副本已画出）与 `Dragging` 都算。
     *
     * ## 它为什么存在（用户第 1 条后半）
     *
     * > 「还有拖动后文件区域**不要跟随上下滑动**」
     *
     * 拖动时手指在列表上移动，若列表跟着滚，用户读到的就是"副本在原地、内容在流"
     * —— 目标行会从手指下面滑走。所以拖动期间列表必须**停下**。
     *
     * ## ⚠️ 它是**派生只读**属性，不是新状态
     *
     * 判据"该不该让列表滚"与"谁持有手势"是**同一件事**，不该有第二个真值源
     * （否则会出现"状态是 Idle 但列表仍被锁住"这类不同步）。
     *
     * ## 为什么 `Armed` 也要算进来（而不是只算 `Dragging`）
     *
     * `Armed` = 长按已成立、手势已被拖放接管（0.1.37 起**副本不再浮出**，见 [showsPreview]）。
     * 此刻用户已经在"拖"了（手指一动就转 `Dragging`），列表若此时还能滚，
     * 就会在"长按成立 → 首次移动"这一帧里把内容推走。
     *
     * ⚠️ **0.1.37 的"副本不浮出"与"滚动仍要锁"是两件事，不许合并**：
     * ```
     * showsPreview = 只算 Dragging    ← 用户要的：不浮出副本
     * isDragging   = Armed + Dragging ← 不能丢的：长按一成立列表就得停下
     * ```
     * 若为了"没副本所以不算在拖"而把 `Armed` 从本属性里去掉，判据 ⑤ 立刻退化
     * （长按成立后第一帧手指一动，列表还会先滚一截）。
     *
     * ## 与判据 ⑥（拖动结束后滚动恢复）的关系
     *
     * 它只读 `state`：`release()` / `cancel()` 都把 `state` 置回 `Idle`
     * ⇒ 本属性自动变 `false` ⇒ 列表恢复滚动。**不需要任何额外的复位逻辑。**
     */
    val isDragging: Boolean
        get() = state !is DragState.Idle

    /**
     * **现在该不该浮出拖动副本**（0.1.37 t2）—— 只有 [DragState.Dragging] 为 `true`。
     *
     * ## 它存在的唯一理由（用户第 2 条，原话）
     *
     * > 「**能拖动的时候不要自己浮出来，必须拖出来才浮出来**」
     *
     * 改前（0.1.27~0.1.36）：`DragPreviewOverlay` 的 `when (state)` **同时**认
     * `Armed` 与 `Dragging` ⇒ 长按一成立（500ms）副本就浮出 ⇒ 用户看到"还没拖，
     * 一个半透明副本先自己冒出来了"。
     *
     * 改后：**只有真的越过 slop 才浮出**。
     *
     * ## ⚠️ 为什么用**派生只读**，而不是在 `arm()` 里不置 `Armed`
     *
     * 两个候选都试过（写在 t2 的方案里）：
     * ```
     * 候选 B：arm() 先不置态、等 move 时才置 Armed
     *   ⇒ 但 `Armed` 还承载三条职责（手势接管 / 源行标识 / 滚动锁，见 [DragState.Armed]）
     *   ⇒ 不置态 = 这三条全丢 ⇒ 长按后松手会**跳进文件夹**、300ms 那一下**毫无反馈**
     * 候选 C（本实现）：状态机**原样**，只把"谁画副本"收窄到 [showsPreview]
     *   ⇒ 职责三条全保留，只改渲染 ⇒ 也**不新增第二个真值源**
     * ```
     *
     * ## 谁读它（**必须有人读，否则就是零接线**）
     *
     * `DragPreviewOverlay` 的副本段开头：
     * ```
     * if (!host.showsPreview) return   ← 唯一生产读点
     * ```
     * 守门 `DragPreviewShowsOnMoveGuardTest` 同时钉住「本属性在」与「渲染层真的按它短路」，
     * 因为本工程已出现过 8 次"状态算出来、零消费"。
     */
    val showsPreview: Boolean
        get() = state is DragState.Dragging

    /**
     * **正在被拖动的那一行**（0.1.35 t63 建立；**0.1.48 t2 由 `draggedEntryId` 升级**）
     * —— `Idle` 时为 `null`。
     *
     * 值是 `(paneId, entryId)`：**哪一栏** + **哪一条**。
     *
     * ## 它为什么存在（用户要求：「拖动时原按钮要有被选中的标识」）
     *
     * 用户说的"原按钮"= **被抓起的那一行**（拖动只从文件行发起，与底栏按钮无关）。
     * 他要的是"抓起来的那一项看起来被选中了"。
     *
     * ## 为什么是派生值而不是新状态
     *
     * `Armed` / `Dragging` 两个状态里都已有 `source: RowRegistration`
     * （含 `paneId` + `entryId`）⇒ "哪一行"是**已存在的真值**。
     * 再加一份状态就会出现两处不同步（本轮已踩过"标志残留"的坑，见 `longPressTookOver`）。
     *
     * ## 谁读它
     *
     * 渲染层（`BrowserPane` 的行）读它决定"这一行要不要显示被抓起标识"。
     * **视觉**（变暗 / 描边 / 缩放）归 visual-029，本类只保证值在、且拖动全程稳定。
     *
     * ## 🔴 0.1.48 t2：为什么**必须**是 `Pair` 而不是单个 `String`
     *
     * 这里曾经返回 `String`（只 `entryId`），KDoc 写着「拖动只发生在**一个**源栏内
     * ⇒ 单值足够。**若将来跨栏同 id 冲突，再升级成 `Pair`**」。
     *
     * **那个"将来"就是 0.1.48** —— 用户实测报出：
     * > 「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识
     * >  （右栏被拖动时也是）」
     *
     * 根因链（**只比 id、不含栏**）：
     * ```
     * 双栏指向同一目录 ⇒ 同一个文件在两栏各有一行，两行的 FileEntry.id **完全相同**
     *   ⇒ 只比 id 的判据在两栏都命中
     *   ⇒ 右栏那个"同一个文件"也压暗 + 描边（用户看到的"重复标识"）
     * ```
     * 实测（emulator-5554，两栏都在 `/`，拖左栏 `apex`）：
     * ```
     *                     基线      拖动中
     * LEFT  apex 行 mean  40.37  →  39.11    ← 应该变（源行）
     * RIGHT apex 行 mean  29.81  →  24.95    ← **不该变却变了**（0.837×，压暗 0.45 生效）
     * RIGHT 下一行(对照)  40.65  →  40.65    ← 不变 ⇒ 只影响同 id 那一行
     * ```
     *
     * ⇒ 判据必须绑定「**来源栏 + 条目**」而不是仅「条目」。`paneId` 本来就躺在
     *   `RowRegistration` 里（本属性一直在读 `source`）⇒ **升级是零新增状态**。
     *
     * ## 为什么用 `Pair` 而不是新定义一个 data class
     *
     * 判据只需要"相等比较"，`Pair` 的 `equals` 就是逐元素相等 —— 语义刚好。
     * 新类会多一层"这又是个什么类型"的阅读成本，而收益为零。
     *
     * ⚠️ **不要改回单值 `String`** —— 那正是用户本轮报的缺陷。
     * 守门见 `CrossPaneSameDirMarkerGuardTest`（纯 JVM，两栏同 id 各登记一行）。
     */
    val draggedRow: Pair<Slot, String>?
        get() = when (val s = state) {
            is DragState.Armed -> s.source.paneId to s.source.entryId
            is DragState.Dragging -> s.source.paneId to s.source.entryId
            is DragState.Idle -> null
        }

    /**
     * 副本的抓取偏移（host 局部像素）。
     *
     * ## 为什么必须单独存（用户明确点出这个坑）
     *
     * > 「`grabPx` 要按**实际预览尺寸**计算，防止从宽文件行按下、切到窄预览后副本跳到手指外。」
     *
     * 行很宽（整行宽度），而副本很窄（图标 + 名称）。
     * 若用"手指 - 行左上"作偏移，副本左上会被推到手指左边很远；
     * ⇒ 必须用"手指 - 行左上"**按预览尺寸夹住**，让手指落在副本的合理位置。
     */
    var grabPx: Offset by mutableStateOf(Offset.Zero)
        private set

    /** 行登记表（两栏各自上报；键是 `paneId` + `entryId`）。 */
    // 布局坐标只在命中测试和提取拖动预览时读取，滚动期间不改写整张登记表。
    private val rows = mutableMapOf<Pair<Slot, String>, () -> RowRegistration?>()

    /** 可投放目标（两栏各自上报）。 */
    private val dropTargets = mutableMapOf<Slot, DropTarget>()

    /** 当前持有手势的指针 id（用于 `finally` 里只清自己的状态）。 */
    private var heldPointer: PointerId? = null

    private var nextToken: Long = 1L

    /**
     * **本次手势是否已经弹过普通长按面板**（0.1.31 t50）。
     *
     * ## 为什么必须有它
     *
     * 长按 500ms 成立 ⇒ **立刻**弹面板（不等抬手）。之后用户原地抬手时，
     * `release()` 仍会返回 `OpenFileActions` —— 若调用方照旧再弹一次，
     * 面板会**闪一下重开**（用户判据 ④「不重复弹、不闪」）。
     *
     * ## 生命周期
     *
     * 由调用方在**每次手势开始时**清零（`arm()` 会重置它），
     * `release()` 读出后放进 `OpenFileActions.menuAlreadyShown`。
     */
    private var menuShownThisGesture: Boolean = false

    /** 标记"本次手势已弹过面板"（`BrowserScreen` 在长按成立、弹完面板后调用）。 */
    fun markMenuShown() {
        menuShownThisGesture = true
    }

    /**
     * **本次手势是否已被长按接管**（0.1.31 t54）。
     *
     * ## 它解决的缺陷
     *
     * 长按 500ms 成立后，面板正确弹出 —— **但松手（UP）时 `Card` 的 `onClick` 仍然触发**
     * ⇒ 用户长按文件夹 ⇒ **跳进那个文件夹**；长按文件 ⇒ **直接打开编辑器**。
     * 这比"长按无反应"更糟：发生了用户没要的事。
     *
     * ## 根因（为什么 `down.consume()` 挡不住）
     *
     * ```
     * host 的 pointerInput 用 **Final** pass
     * Card 的 combinedClickable 在 **Main** pass 处理点击
     * ⇒ Final 在 Main **之后** ⇒ host 的 consume() 挡不住 Main 已发生的 onClick
     * ```
     * ⇒ 所以只能**在回调里判断**"本次手势是否已被长按接管"。
     *
     * ## ⚠️ 为什么不复用 [menuShownThisGesture]
     *
     * 两者语义**不同**：
     * | 标志 | 语义 | 置真时机 |
     * |---|---|---|
     * | [menuShownThisGesture] | **面板是否已经弹过**（防重复弹） | 弹完面板后 |
     * | [longPressTookOver] | **手势是否已被长按接管**（防误点击） | `arm()` 成立时 |
     *
     * 复用会让"弹面板"与"接管手势"耦合 —— 将来改一个会破坏另一个。
     * 而置真时机也不同：接管发生在 `arm()`（~500ms），弹面板在其后；
     * 若用户 500~510ms 立即抬手，用 `menuShownThisGesture` 会漏（竞态）。
     *
     * ## ⚠️ 局限：它是"在回调里 return"，不是"阻止回调被调用"
     *
     * `Card` 的 ripple / 按压反馈仍会出现。若将来用户抱怨「长按后有涟漪」，
     * 那需要改成 A 类方案（用 `Initial` pass 真正 `consume`）——
     * 但那与"弹面板后提前结束手势"互斥（见 `BrowserScreen` 的方案 A 注释）。
     */
    private var longPressTookOver: Boolean = false

    /** 本次手势是否已被长按接管 ⇒ 调用方据此**跳过点击处理**（0.1.31 t54）。 */
    fun wasLongPressConsumed(): Boolean = longPressTookOver

    /**
     * **新一次手势开始**（`BrowserScreen` 在收到 DOWN 时调用）⇒ 清掉上一次的接管标志。
     *
     * ## 为什么清除必须放在这里（而不是 `cancel()` 或 `release()`）
     *
     * ```
     * 长按路径：DOWN → arm(置真) → 弹面板 → return（协程结束，finally 调 cancel）
     *                                    ↑ 此时 UP **还没发生**
     * UP 时 Card.onClick 读标志 ⇒ 必须仍是 true
     * ⇒ 任何"本次手势结束时清"的做法都会让 onClick 读到 false ⇒ 修复失效
     * ```
     * **⇒ 只能在"下一次 DOWN"清 —— 那时上一次手势的 UP 早已处理完。**
     *
     * ## 时序为什么安全
     *
     * host 的 DOWN 在 **Final** pass；Card 的 onClick 在 **UP** 的 Main pass。
     * ⇒ 同一次手势里，host 的 DOWN 处理**必然早于**那次手势的 onClick。
     * ⇒ 所以"DOWN 清、arm 置真"能覆盖两种情形：
     *    · 普通点击：DOWN 清 → 未 arm → UP 时读到 false ⇒ **正常点击** ✅
     *    · 长按：DOWN 清 → arm 置真 → UP 时读到 true ⇒ **跳过点击** ✅
     */
    fun beginGesture() {
        returning = null
        longPressTookOver = false
    }

    // ────────────────────────────── 登记（两栏 → host）

    /**
     * **批量**登记某一栏**全部可见行** —— 语义是「这一栏现在**只有**这些行」。
     *
     * ⚠️ **它会把该栏已有登记整个清空**（见实现）。所以：
     * - 一次上报**整栏**（例如栏级的 `LazyListState` 变化回调）用它；
     * - **逐行上报**（`onGloballyPositioned` 每行各一次）必须用 [upsertRow]。
     *
     * ## 🔴 0.1.28 t47：这两个语义混用曾让「长按只对每栏最后一行生效」
     *
     * 事故形态（实测 5 个目录 × 3 遍稳定复现）：
     * ```
     * 每行 onGloballyPositioned 各调一次 registerRows(paneId, listOf(自己这一行))
     *   ⇒ 每次先 removeAll { it.first == paneId } 把整栏清空
     *   ⇒ 再写回自己这一行
     *   ⇒ 最后一次调用（= 最后触发布局的那一行）独占整栏登记
     *   ⇒ hitTest 查不到其它行
     *   ⇒ BrowserScreen.kt:1892 的 `dragHost.hitTest(downPx) ?: continue` 直接跳过
     *   ⇒ 除最后一行外，**永不 arm**（长按无反应、拖动也无从开始）
     * ```
     *
     * **⇒ 计时器修复（`awaitLongPressOrCancellation`）当时是对的** ——
     *   实测最后一行 3/3 能 arm 就是证据；但它被这个登记缺陷挡住了其余 99% 的行。
     *
     * **⇒ 这是"批量语义被当成单条语义用"**，与"参数有默认值 ⇒ 漏传与故意不传长得一样"
     *   同族：**API 的语义边界没写清，调用方就用错了。**
     *
     * @param paneId 哪一栏。
     * @param rowsInHost 该栏**全部**可见行，**已换算到 host 局部坐标**。
     *   **不是**"要新增的行" —— 不在这个列表里的已有登记会被删除。
     */
    fun registerRows(paneId: Slot, rowsInHost: List<RowRegistration>) {
        rows.keys.removeAll { it.first == paneId }
        rowsInHost.forEach { upsertRow(it) }
    }

    /**
     * **单行**登记（0.1.28 t47）：只写/覆盖这一行，**不碰同栏其它行**。
     *
     * 这是 `onGloballyPositioned` 那种「每行各触发一次」场景的**正确接口** ——
     * 与 [registerRows] 的批量语义严格区分（见那边的 🔴 说明）。
     *
     * ## 为什么用 upsert 而不是 insert
     *
     * 同一行会**反复**上报（滚动、重组、选中态变化都会重新布局）。
     * 键是 `(paneId, entryId)`，`FileEntry.id` 是稳定 ID（不是下标），
     * 所以覆盖写是正确的：**最后一次上报的 bounds 才是这一刻的真实位置**。
     *
     * ## 行的回收必须配 [removeRow]
     *
     * `LazyColumn` 会把滚出屏幕的行**销毁**（`onGloballyPositioned` 不再触发）。
     * 若不删，旧 bounds 会留在表里 ⇒ 长按空白处可能命中**已经滚走的行**
     * （`hitTest` 只查坐标，不知道那行还在不在屏上）。
     * ⇒ 由 `BrowserPane` 在每行的 `DisposableEffect` 里调 [removeRow]。
     */
    fun upsertRow(row: RowRegistration) {
        upsertRow(row.paneId, row.entryId) { row }
    }

    internal fun upsertRow(pane: Slot, entryId: String, read: () -> RowRegistration?) {
        rows[pane to entryId] = read
    }

    /**
     * 删除某一行的登记（0.1.28 t47：行被 `LazyColumn` 回收 / 换目录时调用）。
     *
     * 只删这一个键，**不动同栏其它行** —— 这是与 [registerRows] 的关键区别。
     *
     * 不删的后果：滚走后旧 bounds 还在 ⇒ 长按那块空白会命中已滚走的行
     * ⇒ 副本画的是"一个已经不在屏上的条目"。
     */
    fun removeRow(paneId: Slot, entryId: String) {
        rows.remove(paneId to entryId)
    }

    /** 某栏当前登记了多少行（诊断 / 守门用）。 */
    fun registeredRowCount(paneId: Slot): Int = rows.keys.count { it.first == paneId }

    /**
     * 登记某一栏的可投放目录（该栏当前目录）。
     *
     * 0.1.59：**只在内容真的变化时写**。调用点是栏级 `onGloballyPositioned`，
     * 布局阶段会被高频调用；`dropTargets` 不是快照状态，但重复构造/覆盖同一对象
     * 仍是纯浪费（滚动时每帧都在做）。
     */
    fun registerDropTarget(target: DropTarget) {
        if (dropTargets[target.paneId] == target) return
        dropTargets[target.paneId] = target
    }

    // ────────────────────────────── 手势（host 的 pointerInput 调用）

    /**
     * 长按成立（`c.arm()` 的对应物）。
     *
     * **必须当场把状态置为 [DragState.Armed]**（不是"只记 ID 等下一次移动再说"）——
     * 因为 `Armed` 承载三条**当帧**就要生效的职责：手势接管（UP 不得当点击）、
     * 源行标识（[draggedEntryId]）、滚动锁（[isDragging]）。详见 [DragState.Armed]。
     *
     * ## 🔴 0.1.37 t2：`arm()` **不再**画副本 —— 这是用户裁决变更，不是回归
     *
     * 本函数的 KDoc 曾经写着（0.1.27 的用户原话）：
     * > 「`c.arm()` 当场发布预览状态；**这一步不能只记 ID 而不画**。」
     *
     * **本轮用户第 2 条把它推翻了**：
     * > 「能拖动的时候**不要自己浮出来**，**必须拖出来才浮出来**」
     *
     * ⇒ 现在 `arm()` 只置 `Armed`，副本由 [showsPreview]（= `Dragging` 才真）决定。
     * **⚠️ 后人不要"修回去"** —— 判据与守门见 [DragState.Armed] 的 KDoc。
     *
     * @return `true` = 接管成功（调用方应消费后续事件）；`false` = 这一行不该拖。
     */
    fun arm(
        pointer: PointerId,
        hit: RowRegistration,
        downPx: Offset,
        fingerPx: Offset,
        /**
         * 副本的**实际尺寸**（像素）—— 由渲染层用 `with(density) { DragTileMetrics.…toPx() }` 算好传入。
         *
         * ## ⚠️ 为什么必须由调用方传入，而不是本类写常量
         *
         * 旧实现用 `const PreviewMaxWidthPx = 360f` / `PreviewHeightPx = 72f` —— **那是 dp 的臆测**。
         * 不同 density 下（2x / 3x / 3.5x）同一个 `168dp` 对应不同像素 ⇒ **常量必然错**。
         *
         * ⇒ 用户原话：「`grabPx` 要按**实际预览尺寸**计算，防止从宽文件行按下、
         *   切到窄预览后副本**跳到手指外**。」—— 而"实际尺寸"只有在渲染层才知道。
         */
        previewSizePx: androidx.compose.ui.geometry.Size,
    ): Boolean = armInternal(
        pointer = pointer,
        hit = hit,
        downPx = downPx,
        fingerPx = fingerPx,
        previewSizePx = previewSizePx,
        selectionEntries = emptyList(),
    )

    /**
     * 0.1.83：多选栏长按拖动 —— 与 [arm] 同一套 timing/状态机，只额外携带
     * 选中条目的快照（用于堆叠预览与松手后的批量复制/移动）。
     */
    fun armSelection(
        pointer: PointerId,
        hit: RowRegistration,
        downPx: Offset,
        fingerPx: Offset,
        previewSizePx: androidx.compose.ui.geometry.Size,
        selectionEntries: List<FileEntry>,
    ): Boolean = armInternal(
        pointer = pointer,
        hit = hit,
        downPx = downPx,
        fingerPx = fingerPx,
        previewSizePx = previewSizePx,
        selectionEntries = selectionEntries,
    )

    private fun armInternal(
        pointer: PointerId,
        hit: RowRegistration,
        downPx: Offset,
        fingerPx: Offset,
        previewSizePx: androidx.compose.ui.geometry.Size,
        selectionEntries: List<FileEntry>,
    ): Boolean {
        returning = null
        selectionDragEntries = selectionEntries.takeIf { it.isNotEmpty() }
        val token = nextToken++
        heldPointer = pointer
        // 每次手势开始都重置 —— 否则第二次长按不会弹面板（0.1.31 t50）。
        menuShownThisGesture = false
        // ⭐ 0.1.31 t54：arm 成立 = 本次手势已被长按接管 ⇒ 后续 UP 不得再当点击。
        //    ⚠️ 置真放在 arm()（~500ms）而不是"弹面板时"，避免 500~510ms 立即抬手的竞态。
        longPressTookOver = true
        // 抓取偏移：手指相对行左上的位置，但**按预览尺寸夹住**（见 grabPx 的 KDoc）。
        // 抓取偏移：手指相对行左上，**按预览实际尺寸夹住**（详见 `arm` 的 KDoc 与 `grabPx` 的说明）。
        grabPx = Offset(
            x = (downPx.x - hit.boundsInHost.left).coerceIn(0f, previewSizePx.width),
            y = (downPx.y - hit.boundsInHost.top).coerceIn(0f, previewSizePx.height),
        )
        state = DragState.Armed(token, hit, downPx, fingerPx)
        // ⚠️ **临时诊断日志**（0.1.27 t33 恢复；**0.1.28 清**）。
        //
        // ## 为什么保留到现在
        //
        // 验收人指出：0.1.27 一度只剩 1 条 `DragDiag`（`dropArea`）⇒
        // **下次再坏只能逐帧看截图**（本轮就是这样连拍 54 帧才判出"中缝恒 0"）。
        // ⇒ 留着供实机验收判状态；**清理条件：拖放在实机上稳定通过后**。
        //
        // `arm` 是"长按成立、**手势被接管**"的那一刻（0.1.37 起副本不在此刻浮出）。
        // ⇒ 这条日志出现 ≠ 副本该出现（副本要等 `move` 越 slop 转 `Dragging`）。
        //   判"副本该不该在屏上"请看 `showsPreview`，不要看这条日志 ——
        //   0.1.37 之前两者等价，现在不等价了。
        com.cufiles.data.PrivilegeLog.debug(
            "DragDiag",
            "onLongPress(arm) token=" + token + " pane=" + hit.paneId +
                " entry=" + hit.entry.name + " grab=" + grabPx + " preview=false",
        )
        startedWithSelection = selectionEntries.isNotEmpty()
        additionTap = null
        return true
    }

    /**
     * 指针移动。
     *
     * ## 0.1.37 t2：**首次越过 slop 的那一帧就是副本浮出的时刻**
     *
     * [moveInner] 在 `Armed` 里发现位移超 slop 时**当场**转 [DragState.Dragging]
     * 并把这一帧的 `fingerPx` 一起带进去 ⇒ `showsPreview` 同帧变 `true`
     * ⇒ `DragPreviewOverlay` 在**手指当前位置**画出副本，中间没有"空一帧"。
     *
     * @param touchSlop 系统阈值（像素）。**由调用方从 `viewConfiguration` 取真实值**，
     *   不在状态机里猜常量（不同 dpi 手感不同）。
     */
    fun move(fingerPx: Offset, touchSlop: Float) {
        // ⚠️ **临时诊断日志**（t33 恢复；**0.1.28 清**）。
        // **只在状态真的变化时打** —— 否则一次拖动会刷几百行。
        val before = state::class.simpleName
        moveInner(fingerPx, touchSlop)
        if (state::class.simpleName != before) {
            com.cufiles.data.PrivilegeLog.debug(
                "DragDiag",
                "onMove " + before + " -> " + state::class.simpleName +
                    " finger=" + fingerPx + " preview=" + showsPreview,
            )
        }
    }

    /** [move] 的实际状态转移（拆出来只为让上面的诊断不干扰可读性）。 */
    private fun moveInner(fingerPx: Offset, touchSlop: Float) {
        when (val s = state) {
            is DragState.Idle -> Unit
            is DragState.Armed -> {
                val dx = fingerPx.x - s.downPx.x
                val dy = fingerPx.y - s.downPx.y
                // 欧氏距离（与 `DragPendingMachine` 同一判据：斜拖不该比直拖难开始）
                if (dx * dx + dy * dy > touchSlop * touchSlop) {
                    state = DragState.Dragging(
                        token = s.token,
                        source = s.source,
                        downPx = s.downPx,
                        fingerPx = fingerPx,
                        hoverTarget = targetAt(fingerPx, s.source.paneId),
                    )
                } else {
                    state = s.copy(fingerPx = fingerPx)
                }
            }
            is DragState.Dragging -> {
                state = s.copy(
                    fingerPx = fingerPx,
                    hoverTarget = targetAt(fingerPx, s.source.paneId),
                )
            }
        }
    }

    /** 无效落点的视觉快照。手势和滚动锁照常在抬手当帧释放。 */
    internal data class ReturnPreview(val drag: DragState.Dragging, val entries: List<FileEntry>?)

    internal var returning: ReturnPreview? by mutableStateOf(null)
        private set

    internal fun finishReturn(token: Long) {
        if (returning?.drag?.token == token) returning = null
    }

    /**
     * 抬手。
     *
     * @return 松手后该做什么（调用方据此设置 `Overlay`）。
     */
    fun release(): ReleaseResult {
        additionTap = null
        val result = releaseInner()
        // ⚠️ **临时诊断日志**（t33 恢复；**0.1.28 清**）。松手时的状态决定走哪条分支 ——
        // `OpenFileActions`（原地松手弹菜单）/ `OpenDropChoice`（异栏松手弹面板）/ `Rejected`。
        com.cufiles.data.PrivilegeLog.debug(
            "DragDiag",
            "onRelease state=" + state::class.simpleName + " result=" + result::class.simpleName,
        )
        return result
    }

    private fun releaseInner(): ReleaseResult = when (val s = state) {
        is DragState.Idle -> ReleaseResult.Nothing

        // ⭐ 用户判据 3 前半：**长按后原地松手 ⇒ 普通文件长按面板**
        is DragState.Armed -> {
            // ⚠️ 手指位置必须在 `state = Idle` **之前**取（0.1.42 t2）。
            //    置 Idle 之后 `state` 里就没有 `fingerPx` 了，调用方回头读会读到空
            //    （详见 `OpenFileActions.fingerPx` 的 KDoc）。
            val fingerAtRelease = s.fingerPx
            val selection = selectionDragEntries.orEmpty()
            state = DragState.Idle
            selectionDragEntries = null
            heldPointer = null
            // ⭐ 0.1.31 t50：面板若在长按成立时已弹过，这里告诉调用方**别再弹**。
            ReleaseResult.OpenFileActions(
                source = s.source,
                menuAlreadyShown = menuShownThisGesture,
                fingerPx = fingerAtRelease,
                selectionEntries = selection,
            )
        }

        // ⭐ 用户判据 3 后半：**拖过阈值后在另一栏松手 ⇒ 只显示松手面板**
        is DragState.Dragging -> {
            val target = targetAt(s.fingerPx, s.source.paneId)
            // ⭐ 0.1.31 t52：行级命中（**必须 target?.let** —— target 为 null 时
            //    `hitTest(px, null)` 会全局搜、可能命中**源栏**的行 ⇒ 误把源栏某个文件夹
            //    当成投放目标。所以 target 为 null 时 folderHit 必须为 null）。
            val folderHit = target?.let { t ->
                hitTest(s.fingerPx, t.paneId)
                    ?.takeIf { it.entry.isDirectory }
                    ?.let { row ->
                        FolderHit(
                            entry = row.entry,
                            // ⚠️ 用 toLocation()（带 configId），**不是** RemotePaths.join。
                            targetLocation = row.entry.toLocation(),
                            label = row.entry.name,
                        )
                    }
            }
            val selection = selectionDragEntries.orEmpty()
            state = DragState.Idle
            selectionDragEntries = null
            heldPointer = null
            if (target != null) {
                ReleaseResult.OpenDropChoice(
                    source = s.source,
                    target = target,
                    // 用户判据 4：面板**锚定实际松手点**（贴边避让由组件负责）
                    releasePx = s.fingerPx,
                    folderUnderFinger = folderHit,
                    selectionEntries = selection,
                )
            } else {
                // 用户判据：「同栏松手或拖出有效区域 ⇒ 均不执行」
                returning = ReturnPreview(s, selection.takeIf { it.isNotEmpty() })
                ReleaseResult.Rejected
            }
        }
    }

    /**
     * 取消（返回键 / 系统手势 / 页面切走）。
     *
     * **⚠️ 用户原话**：
     * > 「`finally` 仅清理**同 token 且还停在 Armed/Dragging** 的状态。
     * >  **不准清掉刚打开的 DropChoice，也不准在这里打开 FileActions。**」
     *
     * ⇒ 本函数只清手势态，**不产生任何"补开菜单"的结果**。
     * 它返回 `Unit` 而不是 `ReleaseResult`，就是**类型上禁止**"finally 里补开菜单"。
     */
    fun cancel() {
        additionTap = null
        state = DragState.Idle
        selectionDragEntries = null
        heldPointer = null
        // ⚠️ 0.1.31 t54：**这里绝对不能清 `longPressTookOver`！**
        //
        // 时序（这是 t54 修法能否成立的关键）：
        // ```
        // ① 长按 500ms 成立 ⇒ arm() ⇒ longPressTookOver = true
        // ② 弹面板后 `return@awaitPointerEventScope` ⇒ 协程结束
        // ③ ⇒ `finally { dragHost.cancel() }` **立即执行**
        // ④ 而用户的 UP 还在 ~350ms 之后才发生
        // ⑤ UP 时 Card 的 onClick（Main pass）读 wasLongPressConsumed()
        //    ⇒ 若 cancel() 清过 ⇒ 读到 false ⇒ **照旧导航**（修复失效）
        // ```
        // ⇒ 所以清除时机必须是**下一次手势的 DOWN**（见 [beginGesture]），
        //   而不是本次手势结束时 —— 因为"本次手势"在 UP 之前就已经从我们视野里结束了。
    }

    // ────────────────────────────── 命中与落点

    /** 某点命中了哪一行（host 局部坐标）。 */
    fun hitTest(fingerPx: Offset, paneId: Slot? = null): RowRegistration? {
        for ((key, read) in rows) {
            if (paneId != null && key.first != paneId) continue
            val row = read() ?: continue
            if (row.boundsInHost.contains(fingerPx)) return row
        }
        return null
    }

    /**
     * 某点落在哪个**可投放目录**上。
     *
     * ## 用户判据 4 的关键
     *
     * > 「落在目标栏某个**文件夹行**上，目标仍是**该栏当前目录**，不擅自投进那一行。」
     *
     * ⇒ 本函数**只查 `dropTargets`（栏的当前目录）**，**完全不知道行** ——
     * 于是"不擅自投进那一行"**结构上成立**（不是靠记得不去查行）。
     *
     * @param sourcePane 源栏（**本栏不可投放** —— 用户要求跨栏）。
     */
    fun targetAt(fingerPx: Offset, sourcePane: Slot): DropTarget? =
        dropTargets.values.firstOrNull { t ->
            t.paneId != sourcePane && t.fileAreaInHost.contains(fingerPx)
        }

    /** 0.1.83：某点落在哪一栏的文件区内（多选栏长按任意位置都算在该栏内）。 */
    fun paneAt(fingerPx: Offset): Slot? =
        dropTargets.values.firstOrNull { it.fileAreaInHost.contains(fingerPx) }?.paneId

    // 只有从单项起拖的会话允许追加。拖动临时选区不写入两栏的常驻选择或范围锚点。
    internal var startedWithSelection: Boolean = false
        private set

    private data class AdditionTap(
        val pointer: PointerId,
        val row: RowRegistration,
        val down: Offset,
        val time: Long,
    )
    private var additionTap: AdditionTap? = null

    /** 第二指按下和抬起必须命中同一行。滑动、长按、重复项和跨栏点按都不追加。 */
    internal fun handleAdditionalPointer(
        pointer: PointerId,
        position: Offset,
        down: Boolean,
        pressed: Boolean,
        time: Long,
        slop: Float,
        tapTimeout: Long,
    ): Boolean {
        val dragging = state as? DragState.Dragging ?: return false
        if (startedWithSelection || pointer == heldPointer) return false
        val source = dragging.source
        if (down) {
            if (additionTap != null || paneAt(position) != source.paneId) return false
            val hit = hitTest(position, source.paneId) ?: return false
            if (hit.entry.virtualFallback || hit.entryId == source.entryId ||
                selectionDragEntries?.any { it.id == hit.entryId } == true
            ) return false
            additionTap = AdditionTap(pointer, hit, position, time)
            return false
        }
        val tap = additionTap?.takeIf { it.pointer == pointer } ?: return false
        if (time - tap.time >= tapTimeout || (position - tap.down).getDistanceSquared() > slop * slop) {
            additionTap = null
            return false
        }
        if (pressed) return false
        additionTap = null
        if (paneAt(position) != source.paneId) return false
        val hit = hitTest(position, source.paneId) ?: return false
        if (hit.entryId != tap.row.entryId) return false
        selectionDragEntries = (selectionDragEntries ?: listOf(source.entry)) + hit.entry
        return true
    }

    internal fun temporarySelection(slot: Slot): Set<String> {
        val selection = selectionDragEntries ?: return emptySet()
        if (startedWithSelection || draggedRow?.first != slot) return emptySet()
        return selection.mapTo(LinkedHashSet()) { it.id }
    }

    /** 优先让屏幕上的选中行飞出。追加的条目始终在最上面，实际投放仍包含全部条目。 */
    internal fun previewRows(source: RowRegistration, entries: List<FileEntry>): List<RowRegistration> {
        val limit = com.cufiles.ui.components.SelectionDragPreviewTokens.MaxVisibleStack
        val pane = source.paneId
        val area = dropTargets[pane]?.fileAreaInHost
        fun visible(entry: FileEntry) = rows[pane to entry.id]?.invoke()?.takeIf {
            !it.boundsInHost.isEmpty && (area == null || area.overlaps(it.boundsInHost))
        }
        if (!startedWithSelection) return entries.takeLast(limit).map { entry ->
            visible(entry) ?: source.copy(entryId = entry.id, entry = entry)
        }
        val onscreen = entries.asSequence().mapNotNull { visible(it) }.take(limit).toList()
        if (onscreen.size == limit || onscreen.size == entries.size) return onscreen
        // 少于五行可见时，从源栏上下边缘补入屏外项。可见行始终从自己的位置起飞。
        val first = entries.indexOfFirst { it.id == onscreen.firstOrNull()?.entryId }
        val hidden = entries.asSequence().withIndex().filter { (_, item) -> onscreen.none { it.entryId == item.id } }
            .take(limit - onscreen.size).map { (index, item) ->
                val bounds = if (area == null) source.boundsInHost else {
                    val y = if (index < first) area.top else area.bottom
                    Rect(area.left, y, area.right, y)
                }
                RowRegistration(pane, item.id, item, bounds)
            }.toList()
        return hidden + onscreen
    }

    // ────────────────────────────── 常量

    companion object {
        // ⚠️ 这里**不再有** `PreviewMaxWidthPx` / `PreviewHeightPx` 常量 ——
        // 它们曾是 dp 的臆测，在不同 density 下会错。
        // ⇒ 实际像素尺寸由调用方用 `with(density) { DragTileMetrics.MaxWidth.toPx() }` 传入。

        /**
         * **长按判定阈值（毫秒）= 300** —— 0.1.31 t50 建立；**0.1.37 t2 下调 500 → 300**。
         *
         * ## 为什么放在这里，而不是 `BrowserScreen` 里的私有常量
         *
         * 它和 `touchSlop` 一样是**状态机参数**（决定「长按成立」还是「开始拖动」），
         * 不是某段 UI 的局部细节 ⇒ 放状态机旁边，且**测试能直接引用**（不必再抄一个数字）。
         *
         * ## 0.1.37 为什么从 500 改成 300（用户原话）
         *
         * > 「长按拖动的长按时间**减小一些**，只长按**一小会**就能拖动」
         *
         * 300ms 是 Android launcher 拖拽的常用手感区间 —— 明显短于 500（用户体感"要等"),
         * 又仍然是一个**可感知的"按住"**（不像 150ms 那样接近普通点击）。
         *
         * ## ⚠️ 为什么 300 **不会**与"普通滑动"混淆（判据 ④ 的论证，不是口号）
         *
         * ```
         * 计时语义（BrowserScreen）：先等 slop 内不动满 300ms ⇒ 才 arm
         * 300ms 窗口内越过 slop ⇒ Early.Moved ⇒ **不 arm / 不 move / 不 consume**
         *   ⇒ 位移原样流向子节点 LazyColumn 的 scrollable ⇒ 列表滚动（判据 ④）
         * 而真实滑动越过 slop（8~16px）通常只要 **50~120ms**
         *   ⇒ 300ms 给"这是一次滑动"留了 2.5~6 倍时间余量
         * ```
         * ⇒ 混淆的条件是「手指**按住不动**超过 300ms 后又滑动」—— 那本来就是用户
         *   在要求"进入拖动态"，不是普通滑动。**界面上没有任何副本浮出**（见 [showsPreview]），
         *   所以即使误入 `Armed`，用户看到的也只是"源行变暗"，松手即恢复，代价极低。
         *
         * ## ⚠️ 为什么固定值，**不跟** `viewConfiguration.longPressTimeout`
         *
         * 这是**刻意选择**，不是遗漏：
         * ```
         * ① 用户要求是「长按一小会」—— 固定值更可预期
         * ② 系统值可被用户在"无障碍 / 触摸延迟"里改，且不同 ROM 默认也不同
         *    ⇒ 若跟随，长按手感会在不同机器上漂移
         *    ⇒ 用户会觉得「同一个 App 在别的手机上不一样」
         * ③ 若跟随 ⇒ 本常量就不能是 `const`（得从 viewConfiguration 读）
         *    ⇒ 测试无法引用固定值 ⇒ 得改成参数注入 ⇒ 复杂度上升但收益不明
         * ```
         * **⇒ 若将来确实要跟随**：改成**参数注入**（构造函数 / `arm()` 形参），
         *   **不要**在状态机内部直接读 `viewConfiguration` —— 那样它就不再可测了。
         *   ⚠️ 也**不要**恢复 0.1.37 t2 删掉的那个构造参数 `longPressMillis`：
         *   它当时零引用，属于"改了等于没改"的死参数。
         *
         * ## ⚠️ 它必须有读者
         *
         * t48 刚清掉一个「本地死常量」（`val longPressMs = 500L`，零引用）——
         * 那个残渣的教训是：**常量写完没人读，就等于没有**。
         * ⇒ 现在读者是 `BrowserScreen` 的
         *   `withTimeoutOrNull(CrossPaneDragHost.LongPressMillis)`，
         *   以及守门 `DragReleaseAnchorWiringGuardTest`（断言 UI 与状态机用**同一个**值）。
         */
        const val LongPressMillis: Long = 300L

        /**
         * **弹面板阈值的总按住时长（毫秒）= 600** —— 0.1.35 t63 双阈值建立；
         * **0.1.37 t2 下调 900 → 600**。
         *
         * ## 为什么是**两个**阈值（不是把拖动那个改大）
         *
         * 用户裁决原话（0.1.35）：
         * > 「面板要求**更长的按住时间**，与**长按拖动不冲突**」
         *
         * 于是（数字为 0.1.37 的值）：
         * ```
         * 按住 300ms          ⇒ 进入**可拖态**（arm —— 但**副本还不浮出**，见 showsPreview）—— 仍可拖
         * 按住 600ms 且**未移动** ⇒ **弹面板**
         * ```
         * ⇒ 二者**不冲突**：早移动 ⇒ 拖动；一直不动 ⇒ 到 600ms 弹面板。
         *
         * ## 0.1.37 为什么从 900 改成 600（用户原话）
         *
         * > 「长按弹出面板时间也**缩小点**」
         *
         * 约束是**仍必须大于拖动阈值**，否则面板会在"能拖"之前弹出来 ⇒ 永远拖不了。
         * 600 = 2 × 300 ⇒ **比值与 0.1.35 的 900/500 同样是 2 倍**，
         * 差值 300ms（0.1.35 是 400ms）⇒ 两段都变短，但"拖 vs 弹"的区分度**不变**。
         *
         * ## ⚠️ 不要把这两个常量合并成一个
         *
         * 合并就意味着回到"要么拖、要么弹"的二选一 —— 那正是 0.1.35 之前的缺陷。
         * 所以 [LongPressMillis]（拖动）与它（面板）**必须分开**，且各自有 KDoc。
         *
         * ## 它是"从 DOWN 算起的总时长"，不是"arm 之后再等 600"
         *
         * ⇒ 实现上第二段等待 `MenuHoldMillis - LongPressMillis`（= 300ms）。
         *   若写成 `withTimeoutOrNull(MenuHoldMillis)`，总时长会变成 300+600=900ms，
         *   而**不会报错** —— 守门 `LongPressThenDragGuardTest` 钉的就是这个减法形态。
         */
        const val MenuHoldMillis: Long = 600L
    }
}

/** [CrossPaneDragHost.release] 的结果。 */
sealed interface ReleaseResult {

    /** 什么都没发生（未长按 / 已取消）。 */
    data object Nothing : ReleaseResult

    /** **原地松手** ⇒ 普通文件长按面板（用户判据 3 前半）。 */
    data class OpenFileActions(
        val source: CrossPaneDragHost.RowRegistration,
        /**
         * **面板是否已经弹过**（0.1.31 t50）。
         *
         * `true` = 长按 500ms 成立时**已经立刻弹过**面板（不等抬手）——
         * 那么原地松手时**不能再弹一次**（否则面板闪一下重开）。
         *
         * `false`（默认）= 旧行为：长按成立时不弹，等抬手才弹。
         * ⇒ 默认值让既有调用点零改动。
         */
        val menuAlreadyShown: Boolean = false,
        /**
         * **松手那一刻手指的位置**（host 局部坐标）—— 面板的锚点用它（0.1.42 t2）。
         *
         * ## 用户原话（第 2 项）
         *
         * > 「**要求弹出的面板位置根据手指位置**，并且**动画也从手指开始**，
         * >  **关闭动画时从哪出来就从哪回去**，**不要固定左上角动画出去**」
         *
         * ## 为什么必须由这里带出去（而不是调用方自己读 `state`）
         *
         * `releaseInner()` 在 `is DragState.Armed` 分支里**先把 `state` 置回 `Idle`**
         * 再返回本结果 —— 也就是说调用方拿到 `OpenFileActions` 时，
         * `state` 里的 `fingerPx` **已经没了**。若调用方回头去读 `state`，
         * 读到的是 `Idle`（或下一次手势的 `Armed`）⇒ **锚到错的位置**。
         *
         * ⇒ 所以手指位置必须在**置 Idle 之前**、随本结果一起带出去。
         * 这也符合本文件既有的原则：**动作携带自己的数据，不回头读当前 UI 状态**
         * （与 `OpenMenu.targetDir` 的快照语义同一条）。
         *
         * ## ⚠️ 刻意**没有默认值**（与 [menuAlreadyShown] 相反）
         *
         * 给默认值 `Offset.Zero` 会让"忘了传"编译通过、运行不报错，
         * 而症状是**面板锚到屏幕左上角 (0,0)** —— 正是本任务要修的那个缺陷的极端形态。
         * ⇒ 无默认值 ⇒ 编译器强制每个构造点表态（与 `runTransfer` 的
         *   `progressIndivisible` 同一条纪律）。
         */
        val fingerPx: Offset,
        /** 0.1.83：多选拖动松手时携带的选中条目快照（空 = 普通单条拖动）。 */
        val selectionEntries: List<FileEntry> = emptyList(),
    ) : ReleaseResult

    /**
     * **异栏有效位置松手** ⇒ 松手面板（用户判据 3 后半）。
     *
     * @property releasePx **实际松手点**（host 局部）—— 面板锚定它（用户判据 4）。
     */
    data class OpenDropChoice(
        val source: CrossPaneDragHost.RowRegistration,
        val target: CrossPaneDragHost.DropTarget,
        val releasePx: Offset,
        /**
         * 松手点落在的文件夹行（0.1.31 t52）；`null` = 空白区 / 文件行 / target 为 null。
         * ⇒ `null` 时面板只渲染 2 项（当前目录组），不退化。
         */
        val folderUnderFinger: CrossPaneDragHost.FolderHit? = null,
        /** 0.1.83：多选拖动松手时携带的选中条目快照（空 = 普通单条拖动）。 */
        val selectionEntries: List<FileEntry> = emptyList(),
    ) : ReleaseResult

    /**
     * 松手在无效位置（本栏 / 中缝外 / 拖出窗口）。
     *
     * 用户判据：「同栏松手或拖出有效区域 **均不执行**」——
     * 但**不执行 ≠ 不说话**，调用方应给一句轻提示。
     */
    data object Rejected : ReleaseResult
}

/**
 * **互斥的浮层状态**（0.1.27 t20）。
 *
 * ## 用户原话（这是整个重做的目标）
 *
 * > 「`FileActions` 和 `DropChoice` **互斥**。」
 * > 「点『复制/移动』：**只发出一次**相应传输命令，**绝不出现普通长按面板**。」
 *
 * ## 为什么是**一个** sealed 状态，而不是两个 Boolean
 *
 * 用户原话：
 * > 「`FileActions` 与 `DropChoice` **用同一个互斥状态**，
 * >  **不准用两个独立 Boolean 分别控制**。」
 *
 * 两个 Boolean 的可能组合有 4 种，其中 `(true, true)` 是**非法态** ——
 * 而**非法态能被表示，就一定会出现**（那正是上轮"点复制又弹长按面板"的机制）。
 * ⇒ 用一个 sealed 类型 ⇒ **非法态在类型上不存在**。
 */
sealed interface Overlay {

    /** 没有任何浮层。 */
    data object None : Overlay

    // ── ⚠️ 0.1.28 t48：`FileActions` 分支**已删除**（曾经存在，别再把它加回来）──
    //
    // ## 它原来是什么
    //
    // 原地松手（长按后不移动直接抬手）时，`BrowserScreen` 会调
    // 调用方置这个态，**同时**调 `fileMenu.openForEntry(...)`
    // 弹真正的长按面板。
    //
    // ## 为什么删（三条，按强度）
    //
    // 1. **它是个永久卡死的态。** 渲染侧的 `when (overlayNow)` 只认 `DropChoice` / `Closing`
    //    （普通长按面板由 `fileMenu` 自己渲染，与本状态无关）；`dismiss()` 在生产里
    //    只有 `DropChoice` 的 `onDismiss` 会调。⇒ 原地松手**一次**之后，
    //    `overlay` 永久停在 `FileActions`，再也回不到 `None`。
    // 2. **而 `blocksTouches()` 的实现正是 `overlay != Overlay.None`** ——
    //    也就是说这个卡死态会让"是否拦截底层点击"恒为 `true`。
    //    当前无害（`blocksTouches()` 生产调用点 = 0），但**谁哪天把它接上做"面板挡住底层"，
    //    就是「长按一次之后整个列表点不动」** —— 与本轮修的"Popup 截走手势"同族。
    // 3. **删掉之后，类型系统会挡住回归**：谁再写「置这个态」的调用
    //    或构造 `Overlay.FileActions(...)`，**直接编译不过** —— 比任何守门测试都早、都便宜。
    //
    // ## 「原地松手弹普通长按面板」这条需求没有丢
    //
    // 它由 **`ReleaseResult.OpenFileActions`**（另一个类型，松手结果）→
    // `BrowserScreen` 的 `onDragRelease` → `fileMenu.openForEntry(...)` 负责。
    // **⇒ 那个类型不要删，它才是这条需求的唯一真实路径。**
    //
    // ⚠️ 守门：`DropPathIsolationGuardTest` 有一条**反向断言**钉住本分支必须不存在。

    /**
     * 松手面板（异栏有效位置松手）。
     *
     * @property id 本次浮层的唯一 id。
     * @property source **冻结**的源（栏 + 条目 + 源目录）。
     * @property target **冻结**的目标栏与目标目录（不是"当前目录"）。
     * @property releasePx 实际松手点（host 局部）—— 面板锚定它。
     */
    data class DropChoice(
        val id: Long,
        val source: CrossPaneDragHost.RowRegistration,
        val target: CrossPaneDragHost.DropTarget,
        val releasePx: Offset,
        /**
         * 松手点落在的文件夹行（0.1.31 t52）；`null` = 空白区 / 文件行。
         * ⇒ 非 null 时面板多渲染一组「复制/移动到「folder」」。
         */
        val folderUnderFinger: CrossPaneDragHost.FolderHit? = null,
        /**
         * 0.1.82：压缩包内条目拖到文件夹上时仍弹两级目标面板，但压缩包只读 ⇒
         * 只渲染「复制到…」两项（不含移动到文件夹 / 移动到当前目录）。
         */
        val copyOnly: Boolean = false,
        /** 0.1.83：多选拖放携带的选中条目快照（空 = 普通单条拖放）。 */
        val selectionEntries: List<FileEntry> = emptyList(),
    ) : Overlay

    /**
     * **正在关闭**（关闭动画期间）。
     *
     * ## 为什么需要这个态（用户原话）
     *
     * > 「关闭动画期间底下文件行**也不能收到该次按下/抬起**。
     * >  旧面板的 `onDismissRequest` **只能关闭自己的 ID**。」
     *
     * ⇒ 关闭期间仍在 `Overlay` 里（不是 `None`）⇒ 浮层继续拦截点击序列；
     *   而 `onDismissRequest` 比对 `id` ⇒ 旧面板关不掉新面板。
     */
    data class Closing(val id: Long) : Overlay
}

/**
 * 用户在松手面板上选的动作（用户原话 `TransferKind`）。
 */
enum class TransferKind {
    COPY,
    MOVE,
}

/**
 * 互斥浮层的**唯一状态持有者**（0.1.27 t20）。
 *
 * ## 它保证的三件事
 *
 * | # | 保证 | 机制 |
 * |---|---|---|
 * | 1 | 松手面板与普通长按面板**不会同时存在** | 单字段 sealed（见 [Overlay] 的说明）|
 * | 2 | 点动作**只发一次**命令 | [chooseDropAction] 先切 `Closing` ⇒ 第二次进入时已不是 `DropChoice` |
 * | 3 | 旧面板**关不掉**新面板 | [dismiss] 比对 `id` |
 *
 * ⚠️ 0.1.28 t48：普通长按面板**不再由本状态表达**（原 `Overlay.FileActions` 已删，理由见 [Overlay]）。
 * 它由 `fileMenu`（`FileContextMenuState`）自己持有与渲染 —— 本状态只管**松手面板**。
 */
@Stable
class DragOverlayState {

    /** 当前浮层（Compose 可观察）。 */
    var overlay: Overlay by mutableStateOf(Overlay.None)
        private set

    private var nextId: Long = 1L

    // ⚠️ 0.1.28 t48：置 `FileActions` 态的那个方法**已删除**（连同该 sealed 分支）。
    //
    // 它置的态从未被渲染侧读取，且会让 `overlay` 永久停在非 None ⇒ `blocksTouches()` 恒真。
    // 「原地松手弹普通长按面板」由 `ReleaseResult.OpenFileActions` → `fileMenu.openForEntry` 负责。
    // ⇒ 谁再需要这个能力，**不要恢复这个态**：那会重新引入"永久卡死 + 截走手势"的结构。

    /**
     * 打开松手面板（**异栏有效位置松手**时调用）。
     *
     * @return 本次浮层的 id。
     */
    fun openDropChoice(
        source: CrossPaneDragHost.RowRegistration,
        target: CrossPaneDragHost.DropTarget,
        releasePx: Offset,
        folderUnderFinger: CrossPaneDragHost.FolderHit? = null,
        copyOnly: Boolean = false,
        selectionEntries: List<FileEntry> = emptyList(),
    ): Long {
        val id = nextId++
        overlay = Overlay.DropChoice(
            id = id,
            source = source,
            target = target,
            releasePx = releasePx,
            folderUnderFinger = folderUnderFinger,
            copyOnly = copyOnly,
            selectionEntries = selectionEntries,
        )
        return id
    }

    /**
     * 用户选了动作 ⇒ **入队一次**并进入 [Overlay.Closing]。
     *
     * ## 用户原话的示范实现
     *
     * > ```kotlin
     * > fun chooseDropAction(menuId: Long, action: TransferKind) {
     * >     val menu = overlay as? Overlay.DropChoice ?: return      // ← 第二次点击时已不是 DropChoice
     * >     if (menu.id != menuId) return
     * >     overlay = Overlay.Closing(menu.id)
     * >     transferQueue.enqueue(TransferCommand(source = menu.frozenSource, …))
     * > }
     * > ```
     *
     * **⇒ 两道守卫**（类型 + id）保证"只发一次"：
     * 第一次调用后 `overlay` 已是 `Closing` ⇒ 第二次 `as? DropChoice` 为 null ⇒ **直接 return**。
     *
     * @param enqueue 真正的入队动作（由宿主传入，指向 [FileContextMenuState.startDropTransfer]）。
     * @return `true` = 已入队；`false` = 被守卫拦下（重复点击 / id 不符 / 不是 DropChoice）。
     */
    fun chooseDropAction(menuId: Long, action: TransferKind, enqueue: (TransferKind) -> Boolean): Boolean {
        val menu = overlay as? Overlay.DropChoice ?: return false
        if (menu.id != menuId) return false
        // ⚠️ **先切 Closing，再入队** —— 顺序不能反：
        // 若先入队再切态，两次快速点击之间两次入队都可能成立。
        overlay = Overlay.Closing(menu.id)
        return enqueue(action)
    }

    /**
     * 关闭浮层。
     *
     * ## 用户原话
     * > 「旧面板的 `onDismissRequest` **只能关闭自己的 ID**。」
     *
     * ⇒ 传自己的 `id`；若当前浮层不是它（已被新面板替换），**什么都不做** ——
     * 否则旧面板的 dismiss 会把新面板关掉。
     */
    fun dismiss(id: Long) {
        val current = overlay
        val currentId = when (current) {
            is Overlay.None -> null
            is Overlay.DropChoice -> current.id
            is Overlay.Closing -> current.id
        }
        if (currentId != id) return
        // ── 0.1.36 t68：**必须进 `Closing`，不能直接 `None`** ──────────────────
        //
        // ## 改前为什么是硬切（验收人实机逐帧，两次独立录制一致）
        //
        // ```
        // 面板区域暗像素量：idx50~57 = 3991 **恒定不变**（7 帧几何一点没动）
        //                   idx58    = 1484（消失）
        // ⇒ 几何不变 + 约 2 帧 ⇒ 硬切（与未接幽灵层时形态完全相同）
        // ```
        //
        // ⇒ 根因：本函数把 `overlay` 直接置 `None`，于是
        // ```
        // BrowserScreen.kt:1228  val shown = when (overlayNow) {
        //     is Overlay.DropChoice -> overlayNow
        //     is Overlay.Closing     -> lastDropChoice
        //     else -> null            ← **None 走这里**
        // }
        // :1253  if (shown != null) { … }   ← 整块**不组合** ⇒ 幽灵层没机会画
        // ```
        //
        // ## 两条关闭路径此前**不对称**（这就是用户说的"没有关闭时的动画"）
        //
        // | 路径 | 走哪 | 有退场吗 |
        // |---|---|---|
        // | 点「复制/移动」动作 → [chooseDropAction] `:925` | `Overlay.Closing` | ✅ 有 |
        // | 点面板外空白 / BACK → **本函数** | 改前 `Overlay.None` | ❌ **没有** |
        //
        // ⚠️ 这不是本轮引入的：`BrowserScreen.kt:1309` 的
        // `onDismiss = { dragOverlay.dismiss(menuId) }` 从 0.1.31 t51 起就是这样
        // ⇒ 松手面板"点空白关闭"**从来没有退场动画**。
        //
        // ## 改法：与 [chooseDropAction] **同源**
        //
        // - `DropChoice` ⇒ `Closing`：交给既有的 600ms 收尾
        //   （`BrowserScreen.kt:1242-1245` 的 `LaunchedEffect < delay(600) < finishClosing`，
        //    **不新增任何时长常量**）；
        // - 已经是 `Closing` ⇒ `None`：幂等收尾，不会把正在播的退场卡在 Closing 上
        //   （那一格 `finishClosing` 也会调，两条路都收敛，不会永远停留）。
        overlay = if (current is Overlay.DropChoice) {
            Overlay.Closing(current.id)
        } else {
            Overlay.None
        }
    }

    /** 关闭动画结束（`Closing` ⇒ `None`）。只接受自己的 id。 */
    fun finishClosing(id: Long) {
        val current = overlay
        if (current is Overlay.Closing && current.id == id) overlay = Overlay.None
    }

    /**
     * 是否应该拦截底层点击。
     *
     * ⚠️ 0.1.28 t48 之前这里还包含 `FileActions` —— 而那个态会**永久卡死**，
     * ⇒ 本函数会恒为 `true` ⇒ "长按一次之后整个列表点不动"。
     * 现已删掉那个态（理由见 [Overlay]），本函数的语义变回"只有真的开着面板才拦"。
     *
     * ⚠️ **生产调用点 = 0**（只有测试用）。谁要接它，先想清楚 `Closing` 的 600ms
     * 延迟期间该不该拦 —— 那时面板正在播退场动画、已经不该再吃点击。
     */
    fun blocksTouches(): Boolean = overlay != Overlay.None
}

/**
 * 拖动副本层（0.1.27 t20）。
 *
 * ## 用户原话的四条硬要求（逐条对应）
 *
 * | 要求 | 本实现 |
 * |---|---|
 * | 「副本必须是真正在**双栏最上层**绘制的 Composable」 | `Modifier.zIndex(10f)` + 画在 host 的 `Box` 里（**不在任何栏的 LazyColumn 内**）|
 * | 「**不要复用带点击/长按处理的整行**作为副本」 | 调 `CuDragPreview(symbol, name, tint)` —— 它**只有图标与名称**，无手势 |
 * | 「副本不能放在某栏 LazyColumn 的裁剪区域内」 | 在 host 层（栏的兄弟节点），**不受栏的 clip** |
 * | 「`grabPx` 按**实际预览尺寸**计算」 | 用 `host.grabPx`（arm 时已按 `PreviewMaxWidthPx/HeightPx` 夹住）|
 *
 * ## 为什么用 `clearAndSetSemantics`
 *
 * 副本是**纯视觉**。若它进了语义树，读屏用户会听到两份"文件名"（原行 + 副本）。
 * ⇒ 清空语义：**看不见的用户不受影响**。
 *
 * ## 🔴 0.1.37 t2：**副本只在 `Dragging` 时画** —— 长按成立那一刻**什么都不浮出**
 *
 * 用户原话：
 * > 「**能拖动的时候不要自己浮出来，必须拖出来才浮出来**」
 *
 * ## 改前为什么违反它（一行代码的全部原因）
 *
 * ```kotlin
 * // 0.1.27~0.1.36（已删）：
 * val source = when (state) {
 *     is DragState.Armed    -> state.source to state.fingerPx   ← 长按一成立就浮出
 *     is DragState.Dragging -> state.source to state.fingerPx
 *     DragState.Idle        -> null
 * } ?: return
 * ```
 *
 * `Armed` 是"长按已成立、**还没移动**"⇒ 用户看到的正是"我还没拖，一个副本先自己冒出来了"。
 *
 * ## 现在：**唯一**的渲染判据是 [CrossPaneDragHost.showsPreview]
 *
 * ```kotlin
 * if (!host.showsPreview) return          // ← 唯一生产读点（守门按这一行的完整形态断言）
 * ```
 *
 * ⇒ `Idle` 与 `Armed` 都在这里返回 ⇒ **没有副本**；
 *   `Dragging` 才往下画，且用它的 `fingerPx` ⇒ 副本出现在**手指当前位置**。
 *
 * ⚠️ **高亮（`CuDropTargetHighlight`）不受这次改动影响** —— 它本来就只读 `Dragging`
 * （`(state as? Dragging)?.hoverTarget`），语义本来就和用户要求一致。
 */
@androidx.compose.runtime.Composable
fun DragPreviewOverlay(host: CrossPaneDragHost) {
    val state = host.state

    // ── 0.1.27 t41 N-1：**目标栏高亮**（用户原话「有效目标栏给轻量高亮」）──────
    //
    // ## 改前为什么是高亮缺失
    //
    // `CrossPaneDragHost` **已经算出** `hoverTarget`（每帧 `targetAt(...)` 更新），
    // 而 `CuDropTargetHighlight`（`visual` 上轮写的）**生产零调用** ⇒
    // **状态被算出、零消费** —— 这是"零接线"的第 8 例。
    //
    // ## 为什么画在这里（双栏外层）
    //
    // 用户明确要求「副本不能放在某栏 `LazyColumn` 的裁剪区域内」——
    // 高亮同理：**它与副本同层**，才能覆盖两栏之间的中缝。
    //
    // ## 为什么 `zIndex(9f)`（副本是 10f）
    //
    // 高亮是**底衬**（目标栏的淡色底 + 边框），副本是**前景**（跟手的 tile）。
    // ⇒ 高亮在下、副本在上，否则副本会被半透明高亮盖住一层。
    //
    // ## ⚠️ `CuDropTargetHighlight` 的签名是 `(canReceive, isDragging, modifier)`
    //
    // **它自己不做定位** —— 位置由调用方用 `modifier` 给。
    // ⇒ 这里用 `absoluteOffset` + 该栏文件区在 **host 局部坐标**里的左上角。
    val hover = (state as? CrossPaneDragHost.DragState.Dragging)?.hoverTarget
    // ⚠️ **临时诊断日志**（t41 加；**0.1.28 清**）—— 验收判据④要"日志里有 hoverTarget 的值"。
    // ⚠️ 只在**变化时**打（每帧打会刷屏）：用 `remember` 记住上一次的值。
    val hoverKey = hover?.paneId?.name
    androidx.compose.runtime.LaunchedEffect(hoverKey) {
        com.cufiles.data.PrivilegeLog.debug(
            "DragDiag",
            "hoverTarget=" + (hoverKey ?: "null"),
        )
    }
    if (hover != null) {
        // ── 🔴 0.1.35 t63：**尺寸必须用 px → dp 转换**（改前是 px 当 dp 用）─────
        //
        // ## 改前的缺陷（用户原话：「拖动时另一侧的蓝色边框定位有误」）
        //
        // ```kotlin
        // .absoluteOffset { IntOffset(hover.fileAreaInHost.left.toInt(), …) }  // ← px，**对**
        // .size(width = (right - left).coerceAtLeast(0f).dp, …)                // ← px→dp，**错**
        // ```
        //
        // `fileAreaInHost` 是**像素**（由 `windowRect.left - hostOriginInWindow.x` 算出，
        // 而 `boundsInWindow()` 返回像素）。把它直接加 `.dp` ⇒ 数值被当成 dp
        // ⇒ 实际尺寸 ×density。
        //
        // **本机实测密度 420dpi ⇒ ×2.625：**
        // ```
        // 屏幕 1080px 宽、双栏各约 535px
        // 高亮宽 = 535.dp = 535 × 2.625 ≈ 1404px   ⇒ 一个 535px 的栏被画成 1404px 的框
        // ```
        // ⇒ 症状正是"**起点像对的、框却向右下溢出盖住大半屏**"
        //   （左上角走 `absoluteOffset` 传 px 是对的 ⇒ 起点正确）。
        //
        // ## 为什么这种缺陷难发现
        //
        // **同一段代码里单位混用**，比"整段用错单位"更难抓：
        // 位置对了会让人以为整段是对的，而错误只体现在尺寸上。
        // 与 `arm()` 里那个 `PreviewMaxWidthPx = 360f`（dp 臆测）是同一族。
        //
        // ## 为什么用 `with(density)` 而不是 `graphicsLayer`
        //
        // `graphicsLayer` 的缩放发生在绘制期，**不改变布局尺寸** ⇒
        // 高亮的描边、圆角、内部留白全都会按错误尺寸计算。必须改**布局期**尺寸。
        val density = androidx.compose.ui.platform.LocalDensity.current
        val highlightWidth = with(density) {
            (hover.fileAreaInHost.right - hover.fileAreaInHost.left).coerceAtLeast(0f).toDp()
        }
        val highlightHeight = with(density) {
            (hover.fileAreaInHost.bottom - hover.fileAreaInHost.top).coerceAtLeast(0f).toDp()
        }
        androidx.compose.foundation.layout.Box(
            modifier = androidx.compose.ui.Modifier
                .zIndex(9f)
                .absoluteOffset {
                    androidx.compose.ui.unit.IntOffset(
                        // ⚠️ 这一段**本来就对**（`absoluteOffset` 收的是像素）—— 不要"顺手改掉"。
                        x = hover.fileAreaInHost.left.toInt(),
                        y = hover.fileAreaInHost.top.toInt(),
                    )
                }
                .size(width = highlightWidth, height = highlightHeight),
        ) {
            com.cufiles.ui.components.CuDropTargetHighlight(
                // 能到这里 ⇒ 它**就是** `targetAt()` 判出的可接收目标 ⇒ 恒 true。
                // （保留这个参数是因为组件用它区分"可接收 / 不可接收"两种视觉；
                //   而 host 只把"可接收"的那栏算进 `hoverTarget`。）
                canReceive = true,
                isDragging = true,
            )
        }
    }

    // ══════════ 🔴 0.1.37 t2：副本**只在真的移动了之后**浮出 ══════════
    //
    // 用户原话：「能拖动的时候**不要自己浮出来**，必须**拖出来才浮出来**」。
    //
    // ## 这一行就是这条需求的**全部实现**（状态机没有改）
    //
    // 改前这里是 `when (state) { Armed -> …; Dragging -> …; Idle -> null }` ——
    // `Armed` 也算"有 source" ⇒ 长按一成立就画副本（= "自己浮出来"）。
    // ⇒ 现在把判据收窄成一个**具名派生属性** `showsPreview`（= `Dragging` 才真）：
    //    · `Idle`    ⇒ false ⇒ 返回，不画
    //    · `Armed`   ⇒ false ⇒ 返回，不画 ← **用户要的就是这一格**
    //    · `Dragging`⇒ true  ⇒ 往下画，用它的 `fingerPx` ⇒ 出现在手指当前位置、跟手
    //
    // ## ⚠️ 为什么用一个具名属性，而不是在这里内联 `state !is Dragging`
    //
    // ① 内联写法在**源码级守门里无法与"Armed 也画"区分**（两者都只是 `when`/`is` 的形状）；
    // ② 具名之后，"谁决定浮出"有**唯一一个名字**，将来若再加一个浮出条件只在那一处改；
    // ③ 本工程已出现 8 次"状态算出来、零消费" ⇒ 守门要能钉住
    //    「属性在 **且** 渲染层真的按它短路」 ⇒ 属性名是这条断言的锚点。
    //
    // ⚠️ **不要**把 `Armed` 加回下面这个分支 —— 那正是本轮被用户推翻的行为。
    val returning = host.returning
    if (!host.showsPreview && returning == null) return
    val dragging = state as? CrossPaneDragHost.DragState.Dragging ?: returning?.drag ?: return
    val returnProgress = androidx.compose.runtime.remember(dragging.token) {
        androidx.compose.animation.core.Animatable(0f)
    }
    androidx.compose.runtime.LaunchedEffect(returning?.drag?.token) {
        if (returning == null) return@LaunchedEffect
        returnProgress.animateTo(1f, androidx.compose.animation.core.tween(300))
        host.finishReturn(returning.drag.token)
    }
    val row = dragging.source
    val fingerPx = dragging.fingerPx
    val entry = row.entry

    val selection = returning?.entries ?: host.selectionDragEntries
    if (!selection.isNullOrEmpty()) {
        // 堆叠预览自行按实际尺寸定位，避开单条预览中会裁切旋转边角的 alpha 图层。
        val preview = androidx.compose.runtime.remember(dragging.token, selection) {
            host.previewRows(row, selection)
        }
        SelectionDragStack(
            entries = preview,
            fingerPx = fingerPx,
            token = dragging.token,
            total = selection.size,
            originalGrab = if (host.startedWithSelection) null else host.grabPx,
            returnProgress = returnProgress.asState(),
            returning = returning != null,
            modifier = Modifier.zIndex(10f),
        )
        return
    }

    androidx.compose.foundation.layout.Box(
        modifier = androidx.compose.ui.Modifier
            // ⭐ 必须在**双栏最上层**
            .zIndex(10f)
            .absoluteOffset {
                // `grabPx` 已在 arm 时按预览尺寸夹住 ⇒ 副本不会跳到手指外
                androidx.compose.ui.unit.IntOffset(
                    x = (fingerPx.x - host.grabPx.x).toInt(),
                    y = (fingerPx.y - host.grabPx.y).toInt(),
                )
            }
            .graphicsLayer {
                val p = returnProgress.value
                val iconX = com.cufiles.ui.components.DragTileMetrics.ContentPaddingHorizontal.toPx() +
                    com.cufiles.ui.components.DragTileMetrics.IconSize.toPx() / 2f
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(iconX / size.width.coerceAtLeast(1f), 0.5f)
                val start = fingerPx - host.grabPx + Offset(iconX, size.height / 2f)
                val origin = com.cufiles.ui.components.sourceIconCenter(row.boundsInHost, this)
                val at = com.cufiles.ui.components.stackFlightPosition(start, origin, p, 18.dp.toPx())
                translationX = at.x - start.x
                translationY = at.y - start.y
                scaleX = 1f - 0.4f * p
                scaleY = scaleX
                alpha = 0.94f * ((1f - p) * 3f).coerceIn(0f, 1f)
            }
            .clearAndSetSemantics { },
    ) {
        com.cufiles.ui.components.DragTileVisual(
            symbol = com.cufiles.ui.components.fileTypeSymbol(entry),
            name = entry.name,
            tint = com.cufiles.ui.components.fileTypeTint(entry),
            thumbnail = dragApkIcon(entry),
            iconRes = com.cufiles.ui.components.fileTypeIconRes(entry),
        )
    }
}
