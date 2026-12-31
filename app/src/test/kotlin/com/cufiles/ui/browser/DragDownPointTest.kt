package com.cufiles.ui.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerId
import com.cufiles.core.GrantMethod
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **拖放接线层守门**（0.1.27 t20 重写：从 `DragSession` 迁到 `CrossPaneDragHost`）。
 *
 * ## 为什么必须迁而不是删
 *
 * 本文件守的是**用户判据 1+2**：
 * - 长按成立那一刻**副本当场出现**（`arm()` 立即置 `Armed`）
 * - **2px 抖动不得进拖动态**（否则用户"轻轻一抖"就再也长按不出菜单）
 *
 * t14 那版测的是 `DragSession`；t20 把 `DragSession` 退役（用户要求"一个手势所有者"）——
 * ⇒ **同一个语义必须在新实现上继续被守**，否则判据就没人守了。
 *
 * ## 与新实现的对应
 *
 * | 旧（`DragSession`）| 新（`CrossPaneDragHost`）|
 * |---|---|
 * | `recordDownPoint()` + `onLongPress(downX = bounds.left)` | `arm(pointer, hit, downPx, fingerPx)` —— **按下点就是参数**，不再有"传错边界"的可能 |
 * | `pending is DragPending.Pending` | `state is DragState.Armed` |
 * | `onMove(...)` 后判 `Pending` | `move(...)` 后判 `Armed` |
 * | `onRelease` 返回 `ReleaseOutcome` | `release()` 返回 `ReleaseResult` |
 *
 * **⭐ 而新实现在**类型上**消灭了旧缺陷**：`arm()` 收的是 `downPx: Offset`（真坐标），
 * 不再有"行矩形边界"这个概念 —— 旧版本正是因为把 `bounds.left` 当按下点才误进拖动。
 */
class DragDownPointTest {

    private val entry = FileEntry(
        id = "/sdcard/a.txt",
        name = "a.txt",
        path = "/sdcard/a.txt",
        isDirectory = false,
        size = 10,
        lastModified = 0L,
        hidden = false,
    )

    /** 行矩形：`Rect(0, 200, 1000, 300)` —— 用户按在中心 `(500, 250)`。 */
    private val row = CrossPaneDragHost.RowRegistration(
        paneId = Slot.LEFT,
        entryId = entry.id,
        entry = entry,
        boundsInHost = Rect(0f, 200f, 1000f, 300f),
    )

    private fun host(): CrossPaneDragHost = CrossPaneDragHost().apply {
        // 左栏文件区 [0,100..900]，右栏 [1000,100..1900]
        registerDropTarget(
            CrossPaneDragHost.DropTarget(
                paneId = Slot.LEFT,
                directory = FileLocation.LocalPath.of("/sdcard"),
                directoryLabel = "内部存储",
                fileAreaInHost = Rect(0f, 100f, 900f, 1900f),
            ),
        )
        registerDropTarget(
            CrossPaneDragHost.DropTarget(
                paneId = Slot.RIGHT,
                directory = FileLocation.LocalPath.of("/sdcard/target"),
                directoryLabel = "目标",
                fileAreaInHost = Rect(1000f, 100f, 1900f, 1900f),
            ),
        )
    }

    private val pointer = PointerId(1)

    /**
     * 副本的"实际像素尺寸"。
     *
     * ⚠️ 真实值由渲染层用 `with(density) { DragTileMetrics.MaxWidth.toPx() }` 算 ——
     * 这里只是给测试一个**固定值**（2x 密度下 `168dp × 44dp` ≈ `336 × 88`），
     * 用来验证 `grabPx` 的夹取逻辑，不验证 density 换算本身。
     */
    private val previewSize = androidx.compose.ui.geometry.Size(336f, 88f)

    /**
     * **核心**：按在行中间 + 2px 抖动 ⇒ **必须仍在 `Armed`**。
     *
     * 旧实现（`DragSession`）的缺陷是"按下点用行矩形左边界 `bounds.left`"⇒
     * `dx = 500` ⇒ 立刻进 `Dragging`。
     *
     * **新实现在类型上不可能犯这个错**：`arm(downPx = …)` 收的就是真实坐标，
     * 没有"从行矩形推按下点"这一步。
     */
    @Test
    fun `a tiny jitter during long press does not start dragging`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)

        assertTrue("长按成立后应进入 Armed", h.state is CrossPaneDragHost.DragState.Armed)

        // 2px 抖动（slop = 8）
        h.move(Offset(502f, 251f), touchSlop = 8f)

        assertTrue(
            "⚠️ 2px 抖动**不得**让 Armed 变成 Dragging（slop=8）。" +
                "若这里是 Dragging，用户「轻轻一抖」就再也长按不出菜单。实际=${h.state}",
            h.state is CrossPaneDragHost.DragState.Armed,
        )
    }

    /**
     * **核心**：长按后**原地松手** ⇒ `OpenFileActions`（普通长按面板）。
     *
     * 用户判据 3 前半：「长按后原地松手：显示普通文件长按面板。」
     */
    @Test
    fun `a long press followed by release in place opens file actions`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(503f, 252f), touchSlop = 8f)   // slop 内

        val outcome = h.release()

        assertTrue(
            "⚠️ 原地松手必须返回 `OpenFileActions`（普通长按面板）。实际=$outcome",
            outcome is ReleaseResult.OpenFileActions,
        )
        outcome as ReleaseResult.OpenFileActions
        assertEquals("必须带发起长按的那一行", Slot.LEFT, outcome.source.paneId)
        assertEquals("必须带被长按的条目", entry.id, outcome.source.entryId)
    }

    /**
     * **拖过阈值 + 异栏有效位置松手** ⇒ `OpenDropChoice`，且**锚点是实际松手点**。
     *
     * 用户判据 3 后半 + 判据 4：「松手面板锚定**实际松手点**」。
     */
    @Test
    fun `dragging to the other pane opens the drop choice at the release point`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(1400f, 800f), touchSlop = 8f)   // 拖到右栏

        assertTrue("应进入 Dragging", h.state is CrossPaneDragHost.DragState.Dragging)

        val outcome = h.release()

        assertTrue(
            "⚠️ 异栏有效位置松手必须返回 `OpenDropChoice`（只弹松手面板）。实际=$outcome",
            outcome is ReleaseResult.OpenDropChoice,
        )
        outcome as ReleaseResult.OpenDropChoice
        assertEquals("目标栏必须是右栏", Slot.RIGHT, outcome.target.paneId)
        assertEquals(
            "⚠️ 锚点必须是**实际松手点**（不是常量、不是行矩形）",
            Offset(1400f, 800f),
            outcome.releasePx,
        )
        assertEquals(
            "目标目录必须是该栏**当前目录**（不是某一行）",
            FileLocation.LocalPath.of("/sdcard/target"),
            outcome.target.directory,
        )
    }

    /**
     * **同栏松手 ⇒ `Rejected`**（不执行）。
     *
     * 用户判据：「同栏松手或拖出有效区域 **均不执行**」。
     */
    @Test
    fun `releasing inside the source pane is rejected`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(600f, 900f), touchSlop = 8f)   // 仍在左栏文件区

        val outcome = h.release()

        assertEquals(
            "同栏松手必须 `Rejected`（不执行）。实际=$outcome",
            ReleaseResult.Rejected,
            outcome,
        )
    }

    /**
     * **判据 4 结构性保证**：落在目标栏某个**文件夹行**上，目标仍是**该栏当前目录**。
     *
     * ## 为什么这条能证明"不擅自投进那一行"
     *
     * `targetAt()` 的入参**只有坐标与源栏** —— 它**不接收任何行**，
     * 内部也只查 `dropTargets`（栏当前目录）。
     * ⇒ 「不擅自投进那一行」**不是靠记得不去查行，是根本查不到行**。
     */
    @Test
    fun `dropping on a folder row still targets that pane's current directory`() {
        val h = host()
        // 在右栏登记一行（模拟"目标栏里有个文件夹行"）
        val folderRow = CrossPaneDragHost.RowRegistration(
            paneId = Slot.RIGHT,
            entryId = "/sdcard/target/sub",
            entry = entry.copy(id = "/sdcard/target/sub", name = "sub", path = "/sdcard/target/sub", isDirectory = true),
            boundsInHost = Rect(1000f, 700f, 1900f, 800f),
        )
        h.registerRows(Slot.RIGHT, listOf(folderRow))

        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        // 松手点**正落在那个文件夹行上**
        h.move(Offset(1400f, 750f), touchSlop = 8f)
        val outcome = h.release() as ReleaseResult.OpenDropChoice

        assertEquals(
            "⚠️ 落在文件夹行上 ⇒ 目标仍是**该栏当前目录**，不是那一行。" +
                "这是判据 4 的结构性保证（`targetAt` 不知道行）。",
            FileLocation.LocalPath.of("/sdcard/target"),
            outcome.target.directory,
        )
    }

    /**
     * **0.1.31 t52：拖到文件夹行上 ⇒ `folderUnderFinger` 必须带上这个文件夹。**
     *
     * 判据 ①：面板应显示 4 项（前两项是「复制/移动到「folder1」」）。
     * 这里只验数据层（`folderUnderFinger`），面板项数由 `DropActionMenuGroupsTest` 守。
     */
    @Test
    fun `dropping on a folder row exposes that folder as the folder hit`() {
        val h = host()
        val folderRow = CrossPaneDragHost.RowRegistration(
            paneId = Slot.RIGHT,
            entryId = "/sdcard/target/folder1",
            entry = entry.copy(id = "/sdcard/target/folder1", name = "folder1", path = "/sdcard/target/folder1", isDirectory = true),
            boundsInHost = Rect(1000f, 700f, 1900f, 800f),
        )
        h.registerRows(Slot.RIGHT, listOf(folderRow))

        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(1400f, 750f), touchSlop = 8f)   // 松手点正落在文件夹行上
        val outcome = h.release() as ReleaseResult.OpenDropChoice

        val hit = outcome.folderUnderFinger
        assertTrue("拖到文件夹行上时 `folderUnderFinger` 必须非 null（否则面板只有 2 项）", hit != null)
        assertEquals("文件夹名必须进 label（用于「复制到「folder1」」）", "folder1", hit!!.label)
        assertEquals(
            "targetLocation 必须是**该文件夹本身**的路径（用 entry.toLocation()）",
            FileLocation.LocalPath.of("/sdcard/target/folder1"),
            hit.targetLocation,
        )
    }

    /**
     * **判据 ⑤：拖到文件行上（非文件夹）⇒ 视为空白区 ⇒ 2 项（`folderUnderFinger == null`）。**
     */
    @Test
    fun `dropping on a plain file row exposes no folder hit`() {
        val h = host()
        val fileRow = CrossPaneDragHost.RowRegistration(
            paneId = Slot.RIGHT,
            entryId = "/sdcard/target/note.txt",
            entry = entry.copy(id = "/sdcard/target/note.txt", name = "note.txt", path = "/sdcard/target/note.txt", isDirectory = false),
            boundsInHost = Rect(1000f, 700f, 1900f, 800f),
        )
        h.registerRows(Slot.RIGHT, listOf(fileRow))

        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(1400f, 750f), touchSlop = 8f)
        val outcome = h.release() as ReleaseResult.OpenDropChoice

        assertNull(
            "落在**文件行**上应当作空白区（`isDirectory == false`）⇒ folderHit 必须为 null。",
            outcome.folderUnderFinger,
        )
    }

    /**
     * **判据 ②：拖到空白区 ⇒ `folderUnderFinger == null` ⇒ 面板仍 2 项（不退化）。**
     */
    @Test
    fun `dropping on empty area exposes no folder hit`() {
        val h = host()
        // 右栏只登记一个文件夹行，但松手点**不在**它上面
        val folderRow = CrossPaneDragHost.RowRegistration(
            paneId = Slot.RIGHT,
            entryId = "/sdcard/target/folder1",
            entry = entry.copy(id = "/sdcard/target/folder1", name = "folder1", path = "/sdcard/target/folder1", isDirectory = true),
            boundsInHost = Rect(1000f, 700f, 1900f, 800f),
        )
        h.registerRows(Slot.RIGHT, listOf(folderRow))

        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(1400f, 1500f), touchSlop = 8f)   // 空白区（不在任何行上）
        val outcome = h.release() as ReleaseResult.OpenDropChoice

        assertNull("空白区松手 ⇒ folderHit 必须为 null ⇒ 面板 2 项。", outcome.folderUnderFinger)
    }

    /**
     * **源栏的文件夹行绝不能被当成投放目标**（target == null 或源栏）。
     *
     * ## 为什么这条重要
     *
     * `hitTest(px, paneId)` 若传 `paneId = null` 会**全局搜**
     * ⇒ 可能命中**源栏**的行。所以实现里必须 `target?.let { hitTest(px, it.paneId) }`
     * —— `target` 为 null（松手在栏外）时 `folderHit` 必须为 null。
     *
     * 这里构造"源栏有一行文件夹"，但松手在**同栏**（被拒），断言 `Rejected`
     * （不产生 DropChoice）—— 从侧面钉住"不会拿源栏行冒充目标"。
     */
    @Test
    fun `a source pane folder row is never used as a drop target`() {
        val h = host()
        // 源栏（左栏）里的文件夹行，矩形正好在"同栏松手点"上
        val sourceFolder = CrossPaneDragHost.RowRegistration(
            paneId = Slot.LEFT,
            entryId = "/sdcard/srcfolder",
            entry = entry.copy(id = "/sdcard/srcfolder", name = "srcfolder", path = "/sdcard/srcfolder", isDirectory = true),
            boundsInHost = Rect(400f, 850f, 700f, 950f),
        )
        h.registerRows(Slot.LEFT, listOf(sourceFolder))

        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.move(Offset(600f, 900f), touchSlop = 8f)   // 同栏、正落在源栏文件夹行上
        val outcome = h.release()

        assertEquals(
            "同栏松手必须 `Rejected` —— 即使同栏有个文件夹行，也不能拿它当投放目标。实际=$outcome",
            ReleaseResult.Rejected,
            outcome,
        )
    }

    /**
     * **0.1.31 t50 判据 ④：长按成立时已弹过面板 ⇒ 原地松手必须报告 `menuAlreadyShown = true`。**
     *
     * ## 为什么这条重要
     *
     * 长按 500ms 成立 ⇒ **立刻**弹面板（不等抬手）。之后用户原地抬手时，
     * `release()` 仍返回 `OpenFileActions` —— 若调用方照旧再弹一次，
     * 面板会「**闪一下重开**」。
     *
     * ⇒ `arm()` 每次手势重置标记；`markMenuShown()` 置真；`release()` 带出去。
     */
    @Test
    fun `release reports that the menu was already shown`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.markMenuShown()   // 模拟：长按成立时已经弹过面板
        h.move(Offset(503f, 252f), touchSlop = 8f)

        val outcome = h.release() as ReleaseResult.OpenFileActions

        assertTrue(
            "⚠️ 长按成立时已弹过面板 ⇒ `menuAlreadyShown` 必须为 true，" +
                "否则 BrowserScreen 会再弹一次 ⇒ 面板闪一下重开（判据 ④）。",
            outcome.menuAlreadyShown,
        )
    }

    /**
     * **判据 ④ 反向**：没有弹过面板时，`menuAlreadyShown` 必须为 `false`（默认行为不变）。
     *
     * ⇒ 防"永远 true"（那会让原地松手**永远不弹**面板）。
     */
    @Test
    fun `release reports not shown when nothing was shown`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        // 刻意不调 markMenuShown
        h.move(Offset(503f, 252f), touchSlop = 8f)

        val outcome = h.release() as ReleaseResult.OpenFileActions

        assertFalse(
            "⚠️ 没弹过面板时 `menuAlreadyShown` 必须为 false —— " +
                "若恒 true，原地松手将**永远不弹**面板（回归到 0.1.30 之前的行为）。",
            outcome.menuAlreadyShown,
        )
    }

    /**
     * **每次手势都重置标记**（`arm()` 里清零）。
     *
     * ⇒ 否则第二次长按不会弹面板（判据 ④ 的"每次都能弹"）。
     */
    @Test
    fun `the menu shown flag resets on every new gesture`() {
        val h = host()
        // 第一次手势：弹过面板
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        h.markMenuShown()
        h.release()

        // 第二次手势：没弹
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        val outcome = h.release() as ReleaseResult.OpenFileActions

        assertFalse(
            "⚠️ 上一次手势的 `menuShown` 泄漏到了这一次 ⇒ 第二次长按不会弹面板。" +
                "`arm()` 必须在每次手势开始时清零。",
            outcome.menuAlreadyShown,
        )
    }

    /**
     * **长按阈值住在状态机上，且值确实是 300ms**（0.1.31 t50 建立；**0.1.37 t2 下调**）。
     *
     * ## 0.1.37 为什么从 500 改成 300
     *
     * 用户第 2 条原话：「长按拖动的长按时间**减小一些**，只长按**一小会**就能拖动」。
     * ⇒ 300ms = launcher 拖拽手感区间；**这不是放宽断言，是需求变了**。
     *
     * ## ⚠️ 这条断言的**强度边界**（必须说清，否则它会看起来比实际强）
     *
     * `LongPressMillis` 是 `const val` ⇒ **编译期被内联**。测试代码里的
     * `CrossPaneDragHost.LongPressMillis` 同样会被内联成 `300L`
     * ⇒ 这条断言实际是在验证「`300 == 300`」= **同义反复（a == a）**。
     *
     * **它守不住**：「生产代码是否真的用了这个常量」（那是源码级守门 +
     * `dexdump` 一次性取证负责的）。
     *
     * ## 那它还有用吗
     *
     * 有一条微弱的用处：若有人把 `const val LongPressMillis` **改成非 const 的
     * 运行时值**（如 `val LongPressMillis get() = viewConfiguration…`），
     * 这条会从"自证"变回"真断言"，从而红。
     * ⇒ 也就是说它守的是「**它必须是编译期常量**」这个形态，不是它的值。
     *
     * ## 值本身由谁守
     *
     * ```
     * ① 源码级：DragReleaseAnchorWiringGuardTest 断言使用点引用
     *    `withTimeoutOrNull(CrossPaneDragHost.LongPressMillis)`（不是写死数字）
     * ② 源码级：LongPressThenDragGuardTest 直接解析常量数值（300 / 600 / 2 倍关系）
     * ③ 一次性取证：dexdump 里该常量紧跟 `AwaitPointerEventScope;.withTimeoutOrNull`
     * ```
     * ⇒ 三者合起来才覆盖"值是 300 且使用点用了它"。
     */
    @Test
    fun `the long press threshold is a compile time constant of 300`() {
        assertEquals(
            "长按阈值必须是 300ms（0.1.37 用户要求的「只长按一小会就能拖动」；" +
                "0.1.35 的 500ms 已被本轮下调）。" +
                "⚠️ 本条因 const 内联而近似自证 —— 强度边界见 KDoc。",
            300L,
            CrossPaneDragHost.LongPressMillis,
        )
    }

    // ═══════════════ t54：长按接管后，松手不得再当点击 ═══════════════

    /**
     * **判据 ②③ 的数据层保证**：`arm()` 成立后 `wasLongPressConsumed()` 必须为 true。
     *
     * ## 它修的缺陷（accept-028 实测 6/6）
     *
     * 长按文件夹 500ms ⇒ 面板弹出 ✅ **但松手时跳进了那个文件夹**；
     * 长按文件 ⇒ 面板弹出 **但直接打开了编辑器**。
     * ⇒ 比"长按无反应"更糟：发生了用户没要的事。
     */
    @Test
    fun `arming marks the gesture as consumed by long press`() {
        val h = host()
        assertFalse(
            "未 arm 时 `wasLongPressConsumed()` 必须为 false（否则普通点击全被吃掉）。",
            h.wasLongPressConsumed(),
        )

        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)

        assertTrue(
            "⚠️ arm 成立 ⇒ 本次手势已被长按接管 ⇒ `wasLongPressConsumed()` 必须为 true，" +
                "否则 UP 时 Card 的 onClick 照旧触发 ⇒ 长按文件夹会跳进去。",
            h.wasLongPressConsumed(),
        )
    }

    /**
     * **判据 ④ 不得退化**：未 arm（普通点击 / 300ms 内抬手）时标志必须为 false。
     *
     * ⇒ 防"永远 true"（那会让**所有点击都失效**，比原 bug 更糟）。
     */
    @Test
    fun `a gesture that never armed is not marked as consumed`() {
        val h = host()
        // 只有 DOWN（beginGesture），没有 arm
        h.beginGesture()

        assertFalse(
            "⚠️ 没有 arm 的手势不得被标记为已接管 —— 否则**所有普通点击都会失效**。",
            h.wasLongPressConsumed(),
        )
    }

    /**
     * **清除时机**：标志必须在下一次手势的 DOWN 时清，**不能**在 `cancel()` 里清。
     *
     * ## 为什么这条是关键（t54 修法能否成立的前提）
     *
     * ```
     * ① 长按 500ms 成立 ⇒ arm() ⇒ longPressTookOver = true
     * ② 弹面板后 `return@awaitPointerEventScope` ⇒ 协程结束
     * ③ ⇒ `finally { dragHost.cancel() }` **立即执行**（而 UP 还在 ~350ms 之后）
     * ④ UP 时 Card 的 onClick 读 wasLongPressConsumed()
     *    ⇒ 若 cancel() 清过 ⇒ 读到 false ⇒ **照旧导航**（修复失效）
     * ```
     * ⇒ 所以 `cancel()` 里**不许**清；只能 `beginGesture()` 清。
     */
    @Test
    fun `cancel must not clear the long press takeover flag`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)

        // 模拟"弹面板后 return ⇒ finally 调 cancel()"，而用户的 UP 还没到
        h.cancel()

        assertTrue(
            "⚠️ `cancel()` **不得**清掉接管标志 —— 它在 `finally` 里执行，而那时 UP 还没发生。\n" +
                "  若清了，UP 时 onClick 读到 false ⇒ 长按文件夹仍然会跳进去（t54 未修）。",
            h.wasLongPressConsumed(),
        )
    }

    /**
     * **下一次手势开始时必须清**（否则长按一次后，后续所有点击都失效）。
     */
    @Test
    fun `a new gesture clears the takeover flag`() {
        val h = host()
        h.arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = Offset(500f, 250f), previewSizePx = previewSize)
        assertTrue("前提：arm 后标志应为 true", h.wasLongPressConsumed())

        // 下一次手势的 DOWN
        h.beginGesture()

        assertFalse(
            "⚠️ 新一次手势开始时必须清掉标志 —— 否则**长按过一次之后，所有点击都失效**。",
            h.wasLongPressConsumed(),
        )
    }

    /** 无人登记任何行 ⇒ `hitTest` 返回 null（不接管。这是"没登记就拖不动"的直接表现）。 */
    @Test
    fun `hit testing returns null when nothing is registered`() {
        val h = CrossPaneDragHost()
        assertNull(
            "没登记行时 `hitTest` 必须返回 null —— 否则会拖到不存在的东西",
            h.hitTest(Offset(500f, 250f)),
        )
    }

    // ═══════════════════ 0.1.28 t47：行登记（P0「长按只对最后一行生效」）

    /**
     * 造一行：`entryId` + 纵向位置（每行 100px 高、整行宽 1000px）。
     */
    private fun rowAt(entryId: String, top: Float, paneId: Slot = Slot.LEFT) =
        CrossPaneDragHost.RowRegistration(
            paneId = paneId,
            entryId = entryId,
            entry = entry.copy(
                id = entryId,
                name = entryId.substringAfterLast('/'),
                path = entryId,
            ),
            boundsInHost = Rect(0f, top, 1000f, top + 100f),
        )

    private fun centerOf(r: CrossPaneDragHost.RowRegistration) = Offset(
        (r.boundsInHost.left + r.boundsInHost.right) / 2f,
        (r.boundsInHost.top + r.boundsInHost.bottom) / 2f,
    )

    /**
     * **行为级守门（P0）：逐行 `upsertRow` 登记 3 行后，3 行都必须能被 `hitTest` 命中。**
     *
     * ## 它守的真实缺陷（0.1.28 实测，5 个目录 × 3 遍稳定复现）
     *
     * `BrowserPane` 原来在**每行**的 `onGloballyPositioned` 里调 `registerRows(paneId, listOf(自己))`，
     * 而 `registerRows` 的语义是「这一栏**只有**这些行」（先 `removeAll { it.first == paneId }`）。
     * ⇒ 每次清空整栏、只写回自己 ⇒ **最后触发布局的那一行独占整栏登记**
     * ⇒ 其余行 `hitTest` 返回 null ⇒ `BrowserScreen` 的 `hitTest(downPx) ?: continue` 直接跳过
     * ⇒ **除最后一行外永不 arm**（长按无反应、拖动也无从开始）。
     *
     * 实测症状：`src/`(2 行) 第 1 行 0/3、最后一行 3/3；`three/`(3 行) c1/c2 0/3、c3 3/3。
     * **与"文件 vs 文件夹"无关，只与行位置有关。**
     *
     * ## 为什么必须是行为级而不是源码级
     *
     * 源码级只能断言"调用的是 upsertRow 而不是 registerRows"。那**挡不住**另一种写法：
     * 有人把 `upsertRow` 内部改成"先清空整栏"——源码级照绿，功能照坏。
     * 本条直接问**最终行为**：三行登记完，三个坐标都得命中。
     *
     * ## 反例（已实测）
     *
     * 把这三行改成逐行调 `registerRows(paneId, listOf(r))`（= 修复前的生产形态）
     * ⇒ 本条**红**，且报的正是第 1 行（`/sdcard/a`）未命中。
     */
    @Test
    fun `every row stays hittable after row by row registration`() {
        val h = CrossPaneDragHost()
        val rows = listOf(rowAt("/sdcard/a", 100f), rowAt("/sdcard/b", 200f), rowAt("/sdcard/c", 300f))

        // 这就是修好后的生产形态：每行各上报一次，**单行接口**
        rows.forEach { h.upsertRow(it) }

        rows.forEachIndexed { i, r ->
            assertEquals(
                "第 ${i + 1} 行（${r.entryId}）必须能命中 —— 逐行登记不得清掉同栏其它行。" +
                    "若这里为 null，就是「长按只对最后一行生效」的 P0 复发。",
                r.entryId,
                h.hitTest(centerOf(r))?.entryId,
            )
        }
        assertEquals(
            "登记 3 行后该栏应有 3 条登记（不是 1 条）。",
            3,
            h.registeredRowCount(Slot.LEFT),
        )
    }

    /**
     * **反例自测：`registerRows` 的批量语义必须保持"整栏替换"**。
     *
     * 这是给上一条做**对照**的：上一条证明"单行接口不清整栏"，
     * 这一条证明"批量接口仍然清整栏" —— 两者语义必须**同时**成立。
     *
     * 若有人为了修 P0 把 `registerRows` 也改成"只追加不清空"，
     * 那么"滚出屏幕的行"会永远留在表里（`LazyColumn` 复用时旧 bounds 命中错行）。
     * ⇒ 这条钉住：批量接口 = 整栏替换。
     */
    @Test
    fun `batch registration still replaces the whole pane`() {
        val h = CrossPaneDragHost()
        h.upsertRow(rowAt("/sdcard/a", 100f))
        h.upsertRow(rowAt("/sdcard/b", 200f))

        // 一次性上报整栏：只剩 c 一行
        val c = rowAt("/sdcard/c", 300f)
        h.registerRows(Slot.LEFT, listOf(c))

        assertEquals("批量上报后该栏只应有 1 条登记。", 1, h.registeredRowCount(Slot.LEFT))
        assertEquals("c 必须命中", "/sdcard/c", h.hitTest(centerOf(c))?.entryId)
        assertNull(
            "⚠️ a 已被批量上报替换掉，**不得**再命中 —— 否则滚出屏幕的行会留在表里，" +
                "长按空白处会命中已滚走的条目。",
            h.hitTest(Offset(500f, 150f)),
        )
    }

    /**
     * **行回收必须删登记**（`LazyColumn` 滚出屏幕 ⇒ 旧 bounds 不能留）。
     *
     * 不删的后果：`hitTest` 只查坐标、不知道那行还在不在屏上 ⇒
     * 长按那块空白会命中**已经滚走的条目**，副本画的是一个不在屏上的东西。
     *
     * 生产侧的接线：`BrowserPane` 在每行的 `DisposableEffect { onDispose { removeRow(...) } }` 里删。
     */
    @Test
    fun `removing a row stops it from being hittable`() {
        val h = CrossPaneDragHost()
        val a = rowAt("/sdcard/a", 100f)
        val b = rowAt("/sdcard/b", 200f)
        h.upsertRow(a)
        h.upsertRow(b)

        h.removeRow(Slot.LEFT, a.entryId)

        assertNull(
            "a 已被回收 ⇒ 它的旧 bounds 不得再命中（否则长按空白处会命中已滚走的行）。",
            h.hitTest(centerOf(a)),
        )
        assertEquals("b 不受影响（removeRow 只删一个键）。", "/sdcard/b", h.hitTest(centerOf(b))?.entryId)
        assertEquals("该栏应只剩 1 条登记。", 1, h.registeredRowCount(Slot.LEFT))
    }

    /**
     * **两栏互不干扰**：左栏的行登记不得影响右栏。
     *
     * `rows` 的键是 `(paneId, entryId)`，而 `hitTest(fingerPx)` 默认**跨栏**查
     * （`paneId = null`）⇒ 必须靠**坐标**区分两栏，而不是靠"先登记谁"。
     */
    @Test
    fun `rows in one pane do not clobber the other pane`() {
        val h = CrossPaneDragHost()
        val left = rowAt("/sdcard/left", 100f, Slot.LEFT)
        val right = CrossPaneDragHost.RowRegistration(
            paneId = Slot.RIGHT,
            entryId = "/sdcard/right",
            entry = entry.copy(id = "/sdcard/right", name = "right", path = "/sdcard/right"),
            boundsInHost = Rect(1000f, 100f, 1900f, 200f),
        )
        h.upsertRow(left)
        h.upsertRow(right)

        assertEquals("/sdcard/left", h.hitTest(centerOf(left))?.entryId)
        assertEquals("/sdcard/right", h.hitTest(centerOf(right))?.entryId)
        assertEquals(1, h.registeredRowCount(Slot.LEFT))
        assertEquals(1, h.registeredRowCount(Slot.RIGHT))
    }

    /**
     * **源码级守门：生产代码的逐行登记不得调 `registerRows`**（0.1.28 t47）。
     *
     * ## 与上面那条行为级守门的分工
     *
     * | 守门 | 挡什么 |
     * |---|---|
     * | 行为级（`every row stays hittable…`）| `upsertRow` **实现**被改坏（例如内部又清整栏）|
     * | **本条（源码级）** | **调用点**被改回 `registerRows` —— 那正是本 P0 的原始形态 |
     *
     * 两者都要：行为级看不见"调用点用错了哪个 API"（只要 API 行为对，测试就绿），
     * 源码级看不见"API 实现被改坏"。**只留一个都挡不住这次事故。**
     *
     * ## 判据
     *
     * 在 `BrowserPane.kt` 里，`rowRegistrar` 那个 lambda 体内必须是 `upsertRow(`，
     * **不得**出现 `registerRows(`（后者清空整栏 ⇒ 只有最后一行能长按）。
     */
    @Test
    fun `production row registration must not use the batch api`() {
        val cwd = java.io.File(System.getProperty("user.dir"))
        val src = listOf(
            java.io.File(cwd, "src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"),
            java.io.File(cwd, "app/src/main/kotlin/com/cufiles/ui/browser/BrowserPane.kt"),
        ).firstOrNull { it.isFile }?.readText()
        assertTrue("找不到 BrowserPane.kt（本守门需要读生产源码）", src != null)

        // 剥注释后再判：否则解释性注释里的 `registerRows(` 会造成假红
        val code = stripComments(src!!)

        // rowRegistrar 的 lambda 体：从 `val rowRegistrar` 到 `DisposableEffect`
        val i = code.indexOf("val rowRegistrar")
        assertTrue("找不到 `val rowRegistrar`（行登记接线被改名了？本守门需同步更新）", i >= 0)
        val j = code.indexOf("DisposableEffect", i)
        assertTrue("找不到 rowRegistrar 之后的 `DisposableEffect`（行回收接线缺失）", j > i)
        val block = code.substring(i, j)

        assertTrue(
            buildString {
                appendLine("⚠️ `rowRegistrar` 的 lambda 体内没有 `upsertRow(`：")
                appendLine("  ⇒ 逐行登记必须用**单行接口**（不清整栏）。")
            },
            block.contains("upsertRow("),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ `rowRegistrar` 的 lambda 体内出现了 `registerRows(`：")
                appendLine("  ⇒ 它的语义是「这一栏**只有**这些行」（先清空整栏），")
                appendLine("    而本回调是**每行各触发一次**、每次只带自己")
                appendLine("  ⇒ 最后触发布局的那一行独占整栏登记 ⇒ **只有最后一行能长按**。")
                appendLine("  ⇒ 实测症状：src/(2 行) 第 1 行 0/3、最后一行 3/3；three/ c1/c2 0/3、c3 3/3。")
                appendLine("  必须改用 `upsertRow(row)`（单行、不碰同栏其它行）。")
            },
            block.contains("registerRows("),
        )

        // 行回收也必须接：否则滚走的行留在表里，长按空白处会命中已滚走的条目
        assertTrue(
            "⚠️ 找不到 `onDispose { dragHost.removeRow(` —— 行被 `LazyColumn` 回收后" +
                "旧 bounds 仍留在登记表里 ⇒ 长按空白处会命中**已滚走的条目**。",
            Regex("""onDispose\s*\{[^}]*removeRow\s*\(""").containsMatchIn(code),
        )
    }

    /** 极简注释剥离（`//` 与 `/* */`）—— 只为让上面的源码断言不受解释性注释干扰。 */
    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        while (i < source.length) {
            val c = source[i]
            val n = if (i + 1 < source.length) source[i + 1] else '\u0000'
            when {
                c == '/' && n == '/' -> {
                    while (i < source.length && source[i] != '\n') { out.append(' '); i++ }
                }
                c == '/' && n == '*' -> {
                    while (i < source.length && !(source[i] == '*' && i + 1 < source.length && source[i + 1] == '/')) {
                        out.append(if (source[i] == '\n') '\n' else ' '); i++
                    }
                    repeat(2) { if (i < source.length) { out.append(' '); i++ } }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }
}
