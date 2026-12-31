package com.cufiles.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 选区浮层与文件悬窗的**避让几何**测试（0.1.24 t4）。
 *
 * ## 为什么这两条必须被钉住
 *
 * 用户要求「靠近屏幕边缘时避让」。避让如果不写成公式、只靠实机调，
 * 下一个人改坏了也没法判定 —— 而"悬窗被裁掉一半"或"悬窗长到屏幕外"
 * 在截图上一眼可见、在单测里却需要精确的坐标断言。
 *
 * 这里的断言全部是**几何事实**（"浮层完整落在窗口内"），不是实现细节。
 */
class CuPlacementGeometryTest {

    // 1080×2400 @420dpi（1dp = 2.625px）上的典型窗口。
    private val window = Rect(0f, 0f, 1080f, 2400f)

    private val margin = 12f * 2.625f // 12dp
    private val gap = 8f * 2.625f // 8dp

    // ── 选区浮层 ──────────────────────────────────────────────────────────

    @Test
    fun `selection toolbar sits above the selection when there is room`() {
        val selection = Rect(100f, 800f, 600f, 900f)
        val panel = Size(400f, 130f)
        val offset = cuSelectionToolbarOffset(selection, window, panel, margin, gap)

        assertEquals("水平中心对齐选区中心", 150f, offset.x, 0.5f)
        assertEquals("上方放得下 ⇒ 贴选区顶边之上 gap", 800f - gap - 130f, offset.y, 0.5f)
    }

    @Test
    fun `selection toolbar flips below when the selection is near the top`() {
        // 选区贴着窗口顶边：上方放不下 ⇒ 必须翻到下方。
        val selection = Rect(100f, 60f, 600f, 160f)
        val panel = Size(400f, 130f)
        val offset = cuSelectionToolbarOffset(selection, window, panel, margin, gap)

        assertEquals("翻到选区底边之下 gap", 160f + gap, offset.y, 0.5f)
    }

    @Test
    fun `selection toolbar clamps horizontally at the right edge`() {
        // 选区靠右：中心对齐会把浮层推出右边界 ⇒ 必须夹回来。
        val selection = Rect(900f, 800f, 1060f, 900f)
        val panel = Size(400f, 130f)
        val offset = cuSelectionToolbarOffset(selection, window, panel, margin, gap)

        assertEquals("右边界夹取", window.right - margin - 400f, offset.x, 0.5f)
        assertTrue("浮层右边缘不越过窗口", offset.x + 400f <= window.right)
    }

    @Test
    fun `selection toolbar clamps horizontally at the left edge`() {
        val selection = Rect(0f, 800f, 40f, 900f)
        val panel = Size(400f, 130f)
        val offset = cuSelectionToolbarOffset(selection, window, panel, margin, gap)

        assertEquals("左边界夹取", window.left + margin, offset.x, 0.5f)
        assertTrue("浮层左边缘不越过窗口", offset.x >= window.left)
    }

    @Test
    fun `selection toolbar stays fully inside the window for a full-screen selection`() {
        // 两侧都放不下 ⇒ 贴窗口顶边 + margin（而不是消失或被裁一半）。
        val selection = Rect(0f, 0f, 1080f, 2400f)
        val panel = Size(400f, 130f)
        val offset = cuSelectionToolbarOffset(selection, window, panel, margin, gap)

        assertEquals("两侧都放不下 ⇒ 贴顶", window.top + margin, offset.y, 0.5f)
        assertTrue("浮层完整在窗口内", panelFits(offset, panel, window))
    }

    @Test
    fun `selection toolbar never crashes when the window is narrower than the panel`() {
        // `coerceIn(min, max)` 在 max < min 时会抛 —— 这一档必须退化为贴左。
        val narrow = Rect(0f, 0f, 200f, 2400f)
        val panel = Size(400f, 130f)
        val offset = cuSelectionToolbarOffset(Rect(0f, 800f, 200f, 900f), narrow, panel, margin, gap)

        assertEquals("窗口比浮层窄 ⇒ 贴左边", narrow.left + margin, offset.x, 0.5f)
    }

    // ── 文件长按悬窗 ──────────────────────────────────────────────────────

    @Test
    fun `context menu opens below the anchor when there is room`() {
        val anchor = Rect(40f, 600f, 520f, 752f)
        val panel = Size(525f, 600f)
        val offset = cuContextMenuOffset(anchor, window, panel, margin, gap = 4f * 2.625f)

        assertEquals("左对齐条目", anchor.left, offset.x, 0.5f)
        assertEquals("贴条目底边之下", anchor.bottom + 4f * 2.625f, offset.y, 0.5f)
    }

    @Test
    fun `context menu flips above when the anchor is near the bottom`() {
        val anchor = Rect(40f, 1900f, 520f, 2052f)
        val panel = Size(525f, 600f)
        val offset = cuContextMenuOffset(anchor, window, panel, margin, gap = 4f * 2.625f)

        assertEquals("翻到条目顶边之上", anchor.top - 4f * 2.625f - 600f, offset.y, 0.5f)
        assertTrue("浮层完整在窗口内", panelFits(offset, panel, window))
    }

    @Test
    fun `context menu clamps at the right edge`() {
        // 条目左对齐会把悬窗推出右边界（双栏布局里右栏每行都是这种情况）。
        val anchor = Rect(560f, 600f, 1060f, 752f)
        val panel = Size(525f, 600f)
        val offset = cuContextMenuOffset(anchor, window, panel, margin, gap = 4f * 2.625f)

        assertEquals("右边界夹取", window.right - margin - 525f, offset.x, 0.5f)
        assertTrue("浮层完整在窗口内", panelFits(offset, panel, window))
    }

    @Test
    fun `context menu start rect is the leading corner of the row not the whole row`() {
        // 形变起点若取整行，第一帧会盖住整行文字。
        val anchor = Rect(40f, 600f, 520f, 752f)
        val start = cuContextMenuStartRect(anchor, startHeight = 44f * 2.625f)

        assertEquals("左上角对齐条目", anchor.left, start.left, 0.5f)
        assertEquals("左上角对齐条目", anchor.top, start.top, 0.5f)
        assertEquals("高度取 startHeight", 44f * 2.625f, start.height, 0.5f)
        assertTrue("宽度不超过行高（是一枚按钮大小的圆角矩形）", start.width <= anchor.height)
    }

    @Test
    fun `context menu start rect never exceeds the anchor height`() {
        val anchor = Rect(40f, 600f, 520f, 700f) // 只有 100px 高
        val start = cuContextMenuStartRect(anchor, startHeight = 44f * 2.625f)

        assertTrue("起点不能比条目还高", start.height <= anchor.height)
    }

    // ── 不变式：一组随机落点，浮层必须永远完整可见 ─────────────────────────

    @Test
    fun `every anchor position yields a fully visible context menu`() {
        val panel = Size(525f, 600f)
        var checked = 0
        for (x in listOf(0f, 200f, 560f, 900f)) {
            for (y in listOf(0f, 300f, 1200f, 1800f, 2200f)) {
                val anchor = Rect(x, y, x + 480f, y + 152f)
                val offset = cuContextMenuOffset(anchor, window, panel, margin, gap = 10.5f)
                assertTrue(
                    "锚点 ($x,$y) 的悬窗越界了：$offset",
                    panelFits(offset, panel, window),
                )
                checked++
            }
        }
        assertEquals(20, checked)
    }

    /** 浮层是否完整落在窗口内（允许 0.5px 的浮点误差）。 */
    private fun panelFits(offset: Offset, panel: Size, window: Rect): Boolean =
        offset.x >= window.left - 0.5f &&
            offset.y >= window.top - 0.5f &&
            offset.x + panel.width <= window.right + 0.5f &&
            offset.y + panel.height <= window.bottom + 0.5f

    // ── 0.1.42 t2：手指锚点（用户第 2 项「位置根据手指位置」）──────────────

    /** 44dp 起点边长（px）—— 与生产调用点同一个令牌。 */
    private val startSide = 44f * 2.625f

    @Test
    fun `finger anchor rect is centred on the finger`() {
        val finger = Offset(300f, 1200f)
        val r = cuFingerAnchorRect(finger, side = startSide)

        assertEquals("中心 x 必须等于手指 x", finger.x, r.center.x, 0.01f)
        assertEquals("中心 y 必须等于手指 y", finger.y, r.center.y, 0.01f)
        assertEquals("边长 = side", startSide, r.width, 0.01f)
        assertEquals("边长 = side（正方形）", startSide, r.height, 0.01f)
    }

    /**
     * **判据 ① 的反例**：手指在同一行内移动 ⇒ 锚点矩形**必须跟着移动**。
     *
     * ## 为什么这条是本次修复的核心断言
     *
     * 实机实证（0.1.41，`artifacts/t42-t2-evidence/`）：同一行手指 x=80 与 x=450
     * （跨 370px），面板终态**一个像素都没变** —— 因为改前锚点是"整行矩形"，
     * 而 `cuContextMenuStartRect` 只取 `anchor.left/top`（行左上角）。
     *
     * ⇒ 这条断言在**错误实现**下必然失败（两个不同手指会得到同一个锚点），
     *   在正确实现下必然成立。这正是"这个断言，在错误实现下会不会也成立"的自检。
     */
    @Test
    fun `different fingers inside one row yield different anchors`() {
        val left = cuFingerAnchorRect(Offset(80f, 1500f), side = startSide)
        val right = cuFingerAnchorRect(Offset(450f, 1500f), side = startSide)

        assertTrue(
            "手指在同一行内移动 370px，锚点必须跟着移动（改前恒为行左上角）",
            right.left - left.left > 300f,
        )
        // 纵向：同一 y ⇒ 同一条水平线。
        assertEquals(left.top, right.top, 0.01f)
    }

    /**
     * 手指方块经 [cuContextMenuStartRect] 之后**近似恒等**。
     *
     * ## 为什么这条重要（它决定"要不要改调用链"）
     *
     * 生产链是 `anchor → cuContextMenuStartRect(anchor) → 库的形变起点`。
     * 对**整行**矩形，它把行压成"行左上角 44dp"（那是改前的行为，对整行是对的）；
     * 对**手指方块**（已是 44dp），它必须**不再移动** —— 否则手指锚点会被二次搬到别处。
     *
     * ⇒ 这条成立，`cuContextMenuStartRect` 就**一行都不用改**。
     */
    @Test
    fun `start rect of a finger anchor is the finger anchor itself`() {
        val finger = Offset(300f, 1200f)
        val anchor = cuFingerAnchorRect(finger, side = startSide)
        val start = cuContextMenuStartRect(anchor, startHeight = startSide)

        assertEquals("左缘不得被搬走", anchor.left, start.left, 0.01f)
        assertEquals("顶缘不得被搬走", anchor.top, start.top, 0.01f)
        assertEquals("宽 = 边长", startSide, start.width, 0.01f)
        assertEquals("高 = 边长", startSide, start.height, 0.01f)
    }

    @Test
    fun `non positive side falls back to a one pixel box instead of collapsing`() {
        // 零面积锚点会让库的宽高插值从 0 起（"凭空炸开"），所以必须有下限。
        val r = cuFingerAnchorRect(Offset(100f, 100f), side = 0f)
        assertTrue("边长必须为正", r.width > 0f && r.height > 0f)
    }
}
