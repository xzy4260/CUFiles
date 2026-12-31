package com.cufiles.ui.browser

import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **「双栏同目录时，拖动一栏的选中标识不得重复出现在另一栏」的守门**（0.1.48 t2）。
 *
 * ## 它守的用户原话（逐字）
 *
 * > 「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识
 * >  （右栏被拖动时也是）」
 *
 * ## 场景（这不是假想，是本轮用户实测报出来的）
 *
 * 双栏文件管理器。当两栏指向**同一个目录**时，同一个文件会在两栏各出现一次：
 * ```
 * ┌──────────────┬──────────────┐
 * │ 左栏 /sdcard │ 右栏 /sdcard │   ← 同目录
 * │  a.txt       │  a.txt       │   ← 同一个文件，两行；FileEntry.id 完全相同
 * │  b.txt       │  b.txt       │
 * └──────────────┴──────────────┘
 * ```
 * 拖动左栏的 `a.txt` ⇒ 右栏的 `a.txt` **也**压暗 + 描边 ⇒ 用户看到"两个都被选中了"。
 *
 * ## 根因（一句话）
 *
 * 判据曾经是 `draggedEntryId == entry.id` —— **只比 id，不含栏**。
 * 两栏同一个文件的 `FileEntry.id`（= 绝对路径）**完全相同** ⇒ 两栏都命中。
 *
 * ## 修法（0.1.48 t2）
 *
 * 派生值升级成 `Pair<Slot, String>`（`draggedRow`），渲染层判据变成
 * `draggedRow == (slot to entry.id)` ⇒ 只有**来源栏**那行命中。
 *
 * ## 为什么这条守门必须是**行为层**（纯 JVM），不能只靠源码级正则
 *
 * 源码级断言只能钉住"代码长什么样"，钉不住"两栏同 id 时到底谁命中"。
 * 而本缺陷的本质正是**数据相等性**（两个 `id` 相同）—— 只有真的构造出
 * "两栏各登记同一 id"的 host，再 arm 其中一栏，才能验证语义。
 *
 * ⇒ 本类**不读源码**，只用 `CrossPaneDragHost` 的公开 API 断言行为。
 *   源码级那半由 `InfoBarLabelsTest` / `LongPressThenDragGuardTest` 负责。
 */
class CrossPaneSameDirMarkerGuardTest {

    /**
     * 同一个文件 —— 注意 [id] 就是**绝对路径**，所以它在两栏里是**同一个字符串**。
     *
     * 这正是缺陷成立的前提：`FileEntry.id` 的 KDoc 写着「本地文件为真实绝对路径」，
     * 而同一个目录在两栏各列一次 ⇒ 同一个文件的两行拿到**相等**的 id。
     */
    private val sharedEntry = FileEntry(
        id = "/sdcard/shared/a.txt",
        name = "a.txt",
        path = "/sdcard/shared/a.txt",
        isDirectory = false,
        size = 10,
        lastModified = 0L,
        hidden = false,
    )

    private val pointer = PointerId(1)
    private val previewSize = androidx.compose.ui.geometry.Size(336f, 88f)

    /** 左栏那一行（host 局部坐标，左半屏）。 */
    private val leftRow = CrossPaneDragHost.RowRegistration(
        paneId = Slot.LEFT,
        entryId = sharedEntry.id,
        entry = sharedEntry,
        boundsInHost = Rect(0f, 200f, 500f, 300f),
    )

    /** 右栏那一行 —— **同一个 entryId**，只是栏不同、x 坐标在右半屏。 */
    private val rightRow = CrossPaneDragHost.RowRegistration(
        paneId = Slot.RIGHT,
        entryId = sharedEntry.id,
        entry = sharedEntry,
        boundsInHost = Rect(600f, 200f, 1100f, 300f),
    )

    /**
     * **两栏都指向同一目录**的 host。
     *
     * ⚠️ 两个 `DropTarget.directory` **相等** —— 这就是"同目录"这个条件在
     * 数据层的形态。若这里写成不同目录，就测不到用户报的那个场景。
     */
    private fun sameDirHost(): CrossPaneDragHost = CrossPaneDragHost().apply {
        val sharedDir = FileLocation.LocalPath.of("/sdcard/shared")
        registerDropTarget(
            CrossPaneDragHost.DropTarget(
                paneId = Slot.LEFT,
                directory = sharedDir,
                directoryLabel = "左栏",
                fileAreaInHost = Rect(0f, 100f, 500f, 1900f),
            ),
        )
        registerDropTarget(
            CrossPaneDragHost.DropTarget(
                paneId = Slot.RIGHT,
                directory = sharedDir,
                directoryLabel = "右栏",
                fileAreaInHost = Rect(600f, 100f, 1100f, 1900f),
            ),
        )
        // 两栏各登记一行 —— **同一个 entryId**（同目录的必然结果）
        upsertRow(leftRow)
        upsertRow(rightRow)
    }

    /**
     * 渲染层的判据，**与生产代码逐字同形**：
     * `BrowserPane.kt` 的 `dragged = dragHost?.draggedRow == (slot to entry.id)`。
     *
     * 这里复刻成函数是为了让断言读起来就是"这一行会不会显示标识"，
     * 而不是"某个 Pair 等不等于另一个 Pair"。
     *
     * ⚠️ 它必须与生产代码**同步**。若哪天生产代码的判据改了而这里没改，
     * 本类会变成"测一个不存在的判据"—— 所以 `InfoBarLabelsTest` 里那条
     * 源码级正则（`draggedRow == (slot to entry.id)`）是这条的护栏。
     */
    private fun showsMarker(host: CrossPaneDragHost, slot: Slot, entry: FileEntry): Boolean =
        host.draggedRow == (slot to entry.id)

    // ═══════════════ 判据 ①：拖左栏 ⇒ 右栏不得显示标识（用户原话前半）

    /**
     * **长按左栏那一行 ⇒ 只有左栏显示标识，右栏不显示。**
     *
     * 这是用户原话前半的直接落地：
     * > 「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识」
     */
    @Test
    fun `dragging the left pane marks only the left row when both panes share a directory`() {
        val h = sameDirHost()

        assertTrue(
            "前提：arm 左栏那一行必须成功（否则本测试测的是「没拖起来」）。",
            h.arm(pointer, leftRow, downPx = Offset(250f, 250f), fingerPx = Offset(250f, 250f), previewSizePx = previewSize),
        )

        assertTrue(
            "⚠️ 来源栏（左栏）那一行**必须**显示标识 —— 用户要求「拖动时原按钮要有被选中的标识」。\n" +
                "  若这里 false，说明判据连源栏都不命中 ⇒ 拖动时源行没有任何痕迹。",
            showsMarker(h, Slot.LEFT, sharedEntry),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 右栏那个「同一个文件」**不得**显示标识 —— 这正是用户 0.1.48 报的缺陷。")
                appendLine("  用户原话：「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识」")
                appendLine("  根因：两栏同目录 ⇒ 同一个文件的 FileEntry.id 完全相同")
                appendLine("  ⇒ 判据若只比 id（不含栏），两栏都命中 ⇒ 右栏也压暗 + 描边。")
                appendLine("  ⇒ 判据必须是 `draggedRow == (slot to entry.id)`，让 slot 参与比较。")
            },
            showsMarker(h, Slot.RIGHT, sharedEntry),
        )
    }

    // ═══════════════ 判据 ②：拖右栏 ⇒ 左栏不得显示标识（用户原话括号里那句）

    /**
     * **反向同理**：长按右栏那一行 ⇒ 只有右栏显示标识，左栏不显示。
     *
     * 用户原话括号里那句：
     * > 「（右栏被拖动时也是）」
     *
     * ⚠️ 这条**不能省**：只测左→右的话，一个"写死 `Slot.LEFT`"的实现也能全绿，
     * 而它在拖右栏时会让左栏重复显示 —— 正是用户要求覆盖的另一半。
     */
    @Test
    fun `dragging the right pane marks only the right row when both panes share a directory`() {
        val h = sameDirHost()

        assertTrue(
            "前提：arm 右栏那一行必须成功。",
            h.arm(pointer, rightRow, downPx = Offset(850f, 250f), fingerPx = Offset(850f, 250f), previewSizePx = previewSize),
        )

        assertTrue(
            "⚠️ 来源栏（右栏）那一行**必须**显示标识（反向同理）。",
            showsMarker(h, Slot.RIGHT, sharedEntry),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 左栏那个「同一个文件」**不得**显示标识。")
                appendLine("  用户原话括号里那句：「（右栏被拖动时也是）」")
                appendLine("  ⚠️ 这条防的是「写死 Slot.LEFT」的实现 —— 那种实现只测左→右会全绿。")
            },
            showsMarker(h, Slot.LEFT, sharedEntry),
        )
    }

    // ═══════════════ 判据 ③：两个状态都要有标识（Armed 与 Dragging）

    /**
     * **`Armed` 与 `Dragging` 两个状态都必须带栏身份**。
     *
     * `Armed` 是"长按成立、还没移动"那一刻 —— 若它不带栏，用户按住 300ms 后
     * 会看到**两栏同时亮**（那正是"还没拖就已经重复了"，比拖动中更刺眼）。
     */
    @Test
    fun `both armed and dragging carry the pane identity`() {
        val h = sameDirHost()
        h.arm(pointer, leftRow, downPx = Offset(250f, 250f), fingerPx = Offset(250f, 250f), previewSizePx = previewSize)

        // Armed 态
        assertEquals(
            "⚠️ `Armed` 态的 `draggedRow` 必须是 (LEFT, id)。",
            Slot.LEFT to sharedEntry.id,
            h.draggedRow,
        )
        assertFalse(
            "⚠️ `Armed` 态下右栏也不得显示标识（长按成立那一刻就会亮，比拖动中更刺眼）。",
            showsMarker(h, Slot.RIGHT, sharedEntry),
        )

        // 越过 slop ⇒ Dragging 态
        h.move(Offset(400f, 250f), touchSlop = 8f)
        assertTrue(
            "前提：位移 150px 应越过 slop 8px ⇒ 应进入 Dragging。实际=${h.state}",
            h.state is CrossPaneDragHost.DragState.Dragging,
        )
        assertEquals(
            "⚠️ `Dragging` 态的 `draggedRow` 必须是 (LEFT, id)。",
            Slot.LEFT to sharedEntry.id,
            h.draggedRow,
        )
        assertFalse(
            "⚠️ `Dragging` 态下右栏也不得显示标识。",
            showsMarker(h, Slot.RIGHT, sharedEntry),
        )
    }

    // ═══════════════ 判据 ④：Idle 时谁都不亮（不得残留）

    /**
     * **松手后两栏都不得显示标识**（`Idle` ⇒ `draggedRow == null`）。
     *
     * 防的是"标志残留"：若 `release()` 没把状态清干净，松手后源行会一直亮着。
     */
    @Test
    fun `no pane shows a marker after release`() {
        val h = sameDirHost()
        h.arm(pointer, leftRow, downPx = Offset(250f, 250f), fingerPx = Offset(250f, 250f), previewSizePx = previewSize)
        h.move(Offset(400f, 250f), touchSlop = 8f)
        h.release()

        assertNull("⚠️ 松手后 `draggedRow` 必须为 null —— 否则标识永久残留。", h.draggedRow)
        assertFalse("⚠️ 松手后左栏不得显示标识。", showsMarker(h, Slot.LEFT, sharedEntry))
        assertFalse("⚠️ 松手后右栏不得显示标识。", showsMarker(h, Slot.RIGHT, sharedEntry))
    }

    // ═══════════════ 判据 ⑤：两栏**不同**目录时行为一字不变（不得过度收窄）

    /**
     * **双栏不同目录时，两栏各自的标识照常工作**（防"为了去重把功能改没了"）。
     *
     * 这条是**过度收窄**的护栏：若有人把判据改成"只认左栏"或"干脆不显示"，
     * 用户报的重复问题确实没了 —— 但「拖动时原按钮要有被选中的标识」也一起没了。
     *
     * 做法：两栏各放**不同**的条目（不同 id），拖左栏那条 ⇒ 左栏亮、右栏不亮，
     * 且右栏那条**本来就不该亮**（它压根不是被拖的那个）。
     */
    @Test
    fun `different directories keep the per-pane behaviour unchanged`() {
        val otherEntry = FileEntry(
            id = "/sdcard/other/b.txt",
            name = "b.txt",
            path = "/sdcard/other/b.txt",
            isDirectory = false,
            size = 20,
            lastModified = 0L,
            hidden = false,
        )
        val h = CrossPaneDragHost().apply {
            registerDropTarget(
                CrossPaneDragHost.DropTarget(
                    paneId = Slot.LEFT,
                    directory = FileLocation.LocalPath.of("/sdcard/shared"),
                    directoryLabel = "左栏",
                    fileAreaInHost = Rect(0f, 100f, 500f, 1900f),
                ),
            )
            registerDropTarget(
                CrossPaneDragHost.DropTarget(
                    paneId = Slot.RIGHT,
                    directory = FileLocation.LocalPath.of("/sdcard/other"),
                    directoryLabel = "右栏",
                    fileAreaInHost = Rect(600f, 100f, 1100f, 1900f),
                ),
            )
            upsertRow(leftRow)
            upsertRow(
                rightRow.copy(entryId = otherEntry.id, entry = otherEntry),
            )
        }

        h.arm(pointer, leftRow, downPx = Offset(250f, 250f), fingerPx = Offset(250f, 250f), previewSizePx = previewSize)

        assertTrue(
            "⚠️ 不同目录时，被拖的那一条在**来源栏**仍必须显示标识（不得为了去重把功能改没了）。",
            showsMarker(h, Slot.LEFT, sharedEntry),
        )
        assertNotEquals(
            "⚠️ 不同目录时，`draggedRow` 不得等于另一栏的 (RIGHT, otherId)。",
            Slot.RIGHT to otherEntry.id,
            h.draggedRow,
        )
    }

    // ═══════════════ 判据 ⑥：源码级 —— 属性类型必须是 Pair（防有人改回单值）

    /**
     * **`draggedRow` 的声明类型必须是 `Pair<Slot, String>?`**。
     *
     * 行为层已经能抓到"改回单值"（`draggedRow` 会变成 `String?`，
     * 上面所有 `(Slot to id)` 比较都恒不等 ⇒ 全红）。
     * 但那条报错信息会很绕（"为什么都不命中"），
     * ⇒ 这里加一条**直说**的断言，让下一个人一眼看到原因。
     */
    @Test
    fun `the marker carries the pane identity not just the entry id`() {
        val src = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ `CrossPaneDragHost` 里找不到 `val draggedRow: Pair<Slot, String>?`。")
                appendLine("  用户 0.1.48：「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识」")
                appendLine("  ⇒ 标识必须绑定「栏 + 条目」，只带 entryId 会让双栏同目录时两栏都命中。")
            },
            Regex("""val\s+draggedRow\s*:\s*Pair<Slot,\s*String>\?""").containsMatchIn(src),
        )
    }

    // ═══════════════ 工具（与 DragPreviewShowsOnMoveGuardTest 同口径）

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String {
        val f = File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    /** 剥掉注释（避免"注释里的反例"让判据误报 —— 本工程已因此错过 10 次）。 */
    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")
}
