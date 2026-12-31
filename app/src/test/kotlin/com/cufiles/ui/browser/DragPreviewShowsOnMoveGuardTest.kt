package com.cufiles.ui.browser

import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **「长按成立不浮出副本、必须拖出来才浮出」的守门**（0.1.37 t2）。
 *
 * ## 它守的用户原话（第 2 条，逐字）
 *
 * > 「长按拖动的长按时间**减小一些**，只长按**一小会**就能拖动，
 * >  **能拖动的时候不要自己浮出来，必须拖出来才浮出来**，
 * >  长按弹出面板时间也**缩小点**」
 *
 * ## 为什么这条特别容易"被修回去"
 *
 * 0.1.27~0.1.36 的正确行为**恰好相反**（那时用户要的是「`c.arm()` 当场发布预览状态；
 * 这一步**不能只记 ID 而不画**」）。本轮用户改主意了。
 *
 * ⇒ 后人看到 `arm()` 置了 `Armed` 却不画副本，**极可能以为是漏画而"修回去"**
 * ⇒ 那会把用户刚提的第 2 条要求直接推翻，而且**不会报任何错**。
 *
 * ## 两层判据（缺一不可）
 *
 * | 层 | 断言 | 为什么必须有这一层 |
 * |---|---|---|
 * | **行为层**（纯 JVM） | `arm` 后 `showsPreview == false`；越 slop 后 `true`；`release` 后 `false` | 直接用状态机验证语义，不依赖文本 |
 * | **渲染层**（源码） | `DragPreviewOverlay` **真的按 `showsPreview` 短路**，且**不再**认 `Armed` | 本工程已出现 8 次"状态算出来、零消费"；属性在 ≠ 有人读 |
 *
 * ⇒ 只有行为层：属性可能是对的一切，但渲染层仍画 `Armed`（用户照样看到"自己浮出来"）。
 * ⇒ 只有渲染层：没人保证 `showsPreview` 真的跟着状态走。
 */
class DragPreviewShowsOnMoveGuardTest {

    private val entry = FileEntry(
        id = "/sdcard/a.txt",
        name = "a.txt",
        path = "/sdcard/a.txt",
        isDirectory = false,
        size = 10,
        lastModified = 0L,
        hidden = false,
    )

    /** 行矩形：`Rect(0, 200, 1000, 300)` —— 按下点在中心 `(500, 250)`。 */
    private val row = CrossPaneDragHost.RowRegistration(
        paneId = Slot.LEFT,
        entryId = entry.id,
        entry = entry,
        boundsInHost = Rect(0f, 200f, 1000f, 300f),
    )

    private fun host(): CrossPaneDragHost = CrossPaneDragHost().apply {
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
    private val previewSize = androidx.compose.ui.geometry.Size(336f, 88f)

    private fun CrossPaneDragHost.armInPlace(finger: Offset = Offset(500f, 250f)) =
        arm(pointer, row, downPx = Offset(500f, 250f), fingerPx = finger, previewSizePx = previewSize)

    // ═══════════════════ 行为层：判据 ①②

    /**
     * **判据 ①：长按成立但未移动 ⇒ 屏幕上没有任何副本浮出。**
     *
     * 这是用户第 2 条的**正面要求**，也是本文件存在的理由。
     */
    @Test
    fun `arming without moving does not float a preview`() {
        val h = host()
        h.armInPlace()

        assertTrue(
            "arm 后状态应是 Armed（手势已被接管）。实际=${h.state}",
            h.state is CrossPaneDragHost.DragState.Armed,
        )
        assertFalse(
            "⚠️ 长按成立、**尚未移动** ⇒ `showsPreview` 必须为 false。\n" +
                "  用户原话：「能拖动的时候**不要自己浮出来**」。\n" +
                "  若这里是 true，`DragPreviewOverlay` 会立刻画副本 ⇒ 用户看到" +
                "「我还没拖，一个副本自己冒出来了」（0.1.27~0.1.36 的旧行为，本轮被推翻）。",
            h.showsPreview,
        )
    }

    /**
     * **判据 ②：越过 slop ⇒ 副本浮出且跟手。**
     *
     * 注意 `Dragging` 里带的是**这一帧的** `fingerPx` ⇒ 副本出现在手指当前位置，
     * 不需要等下一次 move 事件（否则会有"拖出来却晚一帧"的顿挫）。
     */
    @Test
    fun `moving past the slop floats the preview at the finger`() {
        val h = host()
        h.armInPlace()

        // slop = 8 ⇒ 位移 40px 必然越过
        val finger = Offset(540f, 250f)
        h.move(finger, touchSlop = 8f)

        assertTrue(
            "越过 slop 后状态应是 Dragging。实际=${h.state}",
            h.state is CrossPaneDragHost.DragState.Dragging,
        )
        assertTrue(
            "⚠️ 越过 slop ⇒ `showsPreview` 必须为 true（用户：「**必须拖出来才浮出来**」）。",
            h.showsPreview,
        )
        val dragging = h.state as CrossPaneDragHost.DragState.Dragging
        assertEquals(
            "⚠️ `Dragging` 必须携带**本次 move 的**手指位置 —— 否则副本会画在按下点、" +
                "或要等下一帧才跟上（用户看到「拖出来了但副本慢半拍」）。",
            finger,
            dragging.fingerPx,
        )
    }

    /**
     * **`release()` 之后副本必须消失**（判据：松手就不能还浮着一份）。
     *
     * 与判据⑥（滚动恢复）同源：`release()` 把 `state` 置 `Idle` ⇒ 两个派生值同时变 `false`。
     */
    @Test
    fun `releasing hides the preview`() {
        val h = host()
        h.armInPlace()
        h.move(Offset(540f, 250f), touchSlop = 8f)
        assertTrue("前提：此时应有副本", h.showsPreview)

        h.release()

        assertFalse(
            "⚠️ 松手后 `showsPreview` 必须为 false —— 否则副本会永久浮在屏幕上。",
            h.showsPreview,
        )
        assertFalse("松手后不应仍在拖（滚动要恢复，判据⑥）", h.isDragging)
    }

    /**
     * **`cancel()` 之后副本也必须消失**（返回键 / 系统手势 / 页面切走）。
     *
     * `cancel()` 是独立路径（不是 `release()`），漏了它就只在"正常松手"时消失，
     * 而"切走再回来"会看到副本残留。
     */
    @Test
    fun `cancelling hides the preview`() {
        val h = host()
        h.armInPlace()
        h.move(Offset(1400f, 800f), touchSlop = 8f)
        assertTrue("前提：此时应有副本", h.showsPreview)

        h.cancel()

        assertFalse("⚠️ `cancel()` 后 `showsPreview` 必须为 false（否则切回来还有副本残留）。", h.showsPreview)
    }

    /**
     * **slop 以内的抖动仍然不浮出**（`DragDownPointTest` 那条的 0.1.37 配套断言）。
     *
     * 用户「轻轻一抖」不该触发副本 —— 那是"还没决定要拖"的时刻。
     */
    @Test
    fun `a jitter inside the slop still does not float the preview`() {
        val h = host()
        h.armInPlace()
        h.move(Offset(502f, 251f), touchSlop = 8f)

        assertTrue(
            "⚠️ slop 内的抖动（2px < slop 8px）不得浮出副本 —— 否则用户「轻轻一抖」就冒出一份。",
            !h.showsPreview,
        )
        assertTrue("slop 内应仍在 Armed。实际=${h.state}", h.state is CrossPaneDragHost.DragState.Armed)
    }

    // ═══════════════════ 判据：另两条**不能丢**的职责（防"为了不浮出而砍掉它们"）

    /**
     * **`isDragging` 仍必须覆盖 `Armed`** ⇒ 长按一成立列表就要停（判据 ⑤）。
     *
     * ## 为什么单独守这条
     *
     * 本轮把"画副本"的判据从 `Armed+Dragging` 收窄成 `Dragging` 之后，
     * **很容易顺手把 `isDragging` 也收窄**（"既然没副本，算不算在拖？"）——
     * 那会让"长按成立 → 首次移动"这一帧里列表先滚一截，目标行从指下溜走。
     *
     * ⇒ `showsPreview`（要不要画）与 `isDragging`（要不要锁滚动）是**两个问题**。
     */
    @Test
    fun `the scroll lock still covers the armed state`() {
        val h = host()
        h.armInPlace()

        assertTrue(
            "⚠️ `Armed`（长按成立、未移动）时 `isDragging` 必须仍为 true ——\n" +
                "  否则列表在「长按成立 → 首次移动」这一帧里还能滚 ⇒ 目标行从手指下面滑走（判据⑤退化）。\n" +
                "  ⚠️ 不要因为「此时没有副本」就把 `Armed` 从 `isDragging` 里去掉：\n" +
                "     showsPreview（画不画）与 isDragging（锁不锁滚）是两个问题。",
            h.isDragging,
        )
    }

    /**
     * **`draggedRow` 仍必须覆盖 `Armed`** ⇒ 300ms 那一刻有可见反馈。
     *
     * ## 为什么它比以往更重要了
     *
     * 改前：长按一成立就有副本 ⇒ "抓起来了"的反馈是**副本**。
     * 改后：副本要等移动才出现 ⇒ 若源行标识也丢了，用户按住 300ms 后
     * **屏幕上什么都没变** ⇒ 会以为"长按没反应"（正是 0.1.28 修过的那个缺陷形态）。
     *
     * ⇒ 现在"抓起来了"的反馈**只剩源行变暗/描边**（行内，不是浮层）。
     *
     * ## 🔴 0.1.48 t2：值升级成 `Pair<Slot, String>`
     *
     * 断言从「id 是那一行」升级成「**栏 + id 都是那一行**」。
     * 双栏同目录时，右栏那个"同一个文件"必须**不**命中 —— 见
     * `CrossPaneSameDirMarkerGuardTest`。
     */
    @Test
    fun `the grabbed row marker still covers the armed state`() {
        val h = host()
        h.armInPlace()

        assertEquals(
            "⚠️ `Armed`（长按成立、未移动）时 `draggedRow` 必须仍是那一行 ——\n" +
                "  改后副本要等移动才浮出 ⇒ 源行标识是用户**唯一**能看到的「抓起来了」反馈。\n" +
                "  丢了它，用户按住长按阈值后屏幕上什么都没变 ⇒ 以为「长按没反应」。\n" +
                "  ⚠️ 且必须是 `(LEFT, id)` 而**不是**仅 id —— 否则双栏同目录时右栏也命中。",
            Slot.LEFT to entry.id,
            h.draggedRow,
        )
    }

    // ═══════════════════ 渲染层：属性必须真的被读（防零接线）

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

    /** `DragPreviewOverlay` 的函数体（剥注释后）。 */
    private fun overlayBody(): String {
        val src = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))
        val start = src.indexOf("fun DragPreviewOverlay(")
        assertTrue("⚠️ 找不到 `fun DragPreviewOverlay(` —— 若改名，本守门需同步。", start >= 0)
        var depth = 0
        var seen = false
        var end = src.length
        for (j in start until src.length) {
            when (src[j]) {
                '{' -> { depth++; seen = true }
                '}' -> { depth--; if (seen && depth == 0) { end = j; break } }
            }
        }
        return src.substring(start, end + 1)
    }

    /**
     * **渲染层必须按 `showsPreview` 短路**（完整形态，不是"名字出现过"）。
     *
     * ## ⚠️ 这条的断言形态是刻意的（本轮教训）
     *
     * 只 grep `showsPreview` 会**假绿**：属性可能只出现在一个不影响渲染的地方
     * （日志、局部变量）而副本照旧按 `Armed` 画 —— 那正是"零接线"。
     * ⇒ 0.1.87 仅在无效落点的视觉返回阶段额外保留副本。
     */
    @Test
    fun `the overlay short circuits on showsPreview`() {
        val body = overlayBody()
        assertTrue(
            buildString {
                appendLine("⚠️ 不在拖动或返回动画中时必须停止绘制预览")
                appendLine("  ⇒ 用户第 2 条「必须拖出来才浮出来」在**渲染层**没有落地")
                appendLine("    （状态机算得再对，副本该画还是画）。")
                appendLine()
                appendLine("  ⚠️ 不要只 grep 属性名 —— 必须钉住**短路形态**，")
                appendLine("     否则属性出现在别处（日志/局部变量）也会让本断言假绿。")
            },
            Regex("""if\s*\(\s*!\s*host\.showsPreview\s*&&\s*returning\s*==\s*null\s*\)\s*return""").containsMatchIn(body),
        )
    }

    /**
     * **渲染层不得再按 `Armed` 取 source**（那是本轮被用户推翻的行为）。
     *
     * 0.1.27~0.1.36 的写法是：
     * ```kotlin
     * is DragState.Armed -> state.source to state.fingerPx   // ← 长按一成立就浮出
     * ```
     * 若有人"修回去"，这一条会红，并直接指向对应用户原话。
     */
    @Test
    fun `the overlay no longer draws from the armed state`() {
        val body = overlayBody()
        assertFalse(
            buildString {
                appendLine("⚠️ `DragPreviewOverlay` 里又出现了 `Armed -> …source…`：")
                appendLine("  ⇒ 长按一成立副本就浮出 = **用户 0.1.37 第 2 条明确推翻的行为**")
                appendLine("    （「能拖动的时候不要自己浮出来，必须拖出来才浮出来」）。")
                appendLine()
                appendLine("  这不是「修好了一个漏画」—— 这是**把用户要的行为改回去了**。")
                appendLine("  判据与守门见 `DragState.Armed` 的 KDoc 与 `showsPreview`。")
            },
            Regex("""Armed\s*->\s*state\.source""").containsMatchIn(body),
        )
        assertFalse(
            "⚠️ `DragPreviewOverlay` 里出现了 `DragState.Armed` —— 副本层不该再关心 Armed（它不画副本）。",
            Regex("""DragState\.Armed""").containsMatchIn(body),
        )
    }

    /**
     * **`showsPreview` 必须是派生只读**（不是第二个真值源）。
     *
     * 若写成独立的 `var showsPreview`，就要在 arm/move/release/cancel 四处同步，
     * 漏一处 = "副本永久浮着"或"永远不浮出"（本轮已踩过同类坑，见 `longPressTookOver`）。
     */
    @Test
    fun `showsPreview is derived from the state not stored separately`() {
        val host = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ `showsPreview` 不是从 `state` 派生的：")
                appendLine("  ⇒ 独立布尔要在 arm/move/release/cancel 四处同步，漏一处就")
                appendLine("    「副本永久浮着」或「永远不浮出」，而且**两边都不报错**。")
                appendLine("  ⇒ 必须是 `val showsPreview: Boolean get() = state is DragState.Dragging`。")
            },
            Regex(
                """val\s+showsPreview\s*:\s*Boolean\s*\n?\s*get\(\)\s*=\s*state\s+is\s+DragState\.Dragging""",
            ).containsMatchIn(host),
        )
        assertFalse(
            "⚠️ `showsPreview` 被写成了可变状态（`var`）—— 必须是派生只读。",
            Regex("""var\s+showsPreview""").containsMatchIn(host),
        )
    }
}
