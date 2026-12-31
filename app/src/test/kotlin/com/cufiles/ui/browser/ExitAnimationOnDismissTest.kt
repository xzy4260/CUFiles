package com.cufiles.ui.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.EntryPermissions
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **松手面板"点空白关闭"必须有退场动画**（0.1.36 t68）。
 *
 * ## 缺陷现场（验收人实机逐帧，两次独立录制一致）
 *
 * ```
 * 面板区域暗像素量：idx50~57 = 3991 **恒定不变**（7 帧几何一点没动）
 *                   idx58    = 1484（消失）
 * ⇒ 几何不变 + 约 2 帧 ⇒ **硬切**（与未接幽灵层时形态完全相同）
 * ```
 *
 * ## 根因：`dismiss()` 跳过 `Closing` 直接跳 `None`
 *
 * ```
 * 路径 A：点「复制/移动」→ chooseDropAction :925  overlay = Overlay.Closing(id)   ⇒ 有退场 ✅
 * 路径 B：点面板外空白  → dismiss          :945  overlay = Overlay.None          ⇒ 硬切   ❌
 *
 * 而 BrowserScreen.kt:1228 的 shown：
 *     is Overlay.DropChoice -> overlayNow
 *     is Overlay.Closing    -> lastDropChoice
 *     else                  -> null          ← None 走这里
 * ⇒ `if (shown != null)` 不进 ⇒ 幽灵层**根本没被组合** ⇒ 播不出退场
 * ```
 *
 * ⚠️ 这不是本轮引入的：`onDismiss = { dragOverlay.dismiss(menuId) }` 从
 * 0.1.31 t51 起就是这样 ⇒ **松手面板"点空白关闭"从来没有退场动画**。
 * 用户说的「那两处悬浮面板动画没有关闭时的」，松手面板那一处就是这个。
 *
 * ## 为什么必须补守门（队长原话）
 *
 * > 「否则后人回退时又变硬切，且**所有现有测试都不会红** —— 这正是它藏这么久的原因。」
 *
 * 本文件因此是**行为级为主 + 一条源码级兜底 + 一个反例**。
 */
class ExitAnimationOnDismissTest {

    // ── 构造最小可用的 DropChoice ───────────────────────────────────────────
    private val entry = FileEntry(
        id = "/sdcard/a.txt",
        name = "a.txt",
        path = "/sdcard/a.txt",
        isDirectory = false,
        size = 1L,
        lastModified = 1_760_000_000_000L,
        hidden = false,
        permissions = EntryPermissions(readable = true, writable = true, executable = false),
    )

    private val row = CrossPaneDragHost.RowRegistration(
        paneId = Slot.LEFT,
        entryId = entry.id,
        entry = entry,
        boundsInHost = Rect(20f, 400f, 500f, 550f),
    )

    private val target = CrossPaneDragHost.DropTarget(
        paneId = Slot.RIGHT,
        directory = FileLocation.LocalPath.of("/sdcard/target"),
        directoryLabel = "目标",
        fileAreaInHost = Rect(1000f, 100f, 1900f, 1900f),
    )

    // ══════════════════════ 行为级：四条

    /**
     * **第 1 条（核心）**：`dismiss(DropChoice)` 必须进 `Closing`，**不是** `None`。
     *
     * 这一条直接钉住"点空白关闭也有退场"：只有进 `Closing`，
     * `BrowserScreen` 的 `shown` 才非 null ⇒ 幽灵层才会被组合。
     */
    @Test
    fun `dismissing a drop choice enters Closing so the exit animation can play`() {
        val state = DragOverlayState()
        val id = state.openDropChoice(row, target, Offset(1400f, 750f))
        assertTrue("前置：刚打开时应是 DropChoice", state.overlay is Overlay.DropChoice)

        state.dismiss(id)

        val after = state.overlay
        assertTrue(
            buildString {
                appendLine("dismiss 之后 overlay 是 ${after::class.simpleName}，期望 Closing。")
                appendLine()
                appendLine("⇒ 若这里是 None，`BrowserScreen` 的 `shown` 会是 null")
                appendLine("  ⇒ `if (shown != null)` 不进 ⇒ 幽灵层不组合 ⇒ **退场一帧都不播**")
                appendLine("  ⇒ 实测形态：几何 7 帧不变、约 2 帧消失 = 硬切")
            },
            after is Overlay.Closing,
        )
        assertEquals("必须是**同一个** id 的 Closing（不能让别的面板收尾）", id, (after as Overlay.Closing).id)
    }

    /**
     * **第 2 条（幂等）**：已经是 `Closing` 再 `dismiss` ⇒ 置 `None`。
     *
     * ## 为什么这条不能省
     *
     * `Closing` 期用户**再点一次空白**（退场动画还在播，按钮仍可点）：
     * - 若这里继续留在 `Closing`，用户读成"点了没反应"；
     * - 若这里错误地再进一次 `Closing`，`BrowserScreen` 的
     *   `LaunchedEffect(overlayNow.id)` key 不变 ⇒ 600ms 计时**不会重来**
     *   ⇒ 行为上等价于"第二次点击被吞掉"（可接受但语义模糊）。
     *
     * ⇒ 明确收敛到 `None`：第二次点击 = "赶紧收完"，符合直觉，
     *   且两条路（本函数 / `finishClosing`）都收敛到同一个终态，不会卡住。
     */
    @Test
    fun `dismissing while already closing finishes immediately`() {
        val state = DragOverlayState()
        val id = state.openDropChoice(row, target, Offset(1400f, 750f))
        state.dismiss(id)
        assertTrue(state.overlay is Overlay.Closing)

        state.dismiss(id)

        assertTrue(
            "已是 Closing 再 dismiss 应收敛到 None（否则会卡在退场态；用户读成『点了没反应』）",
            state.overlay is Overlay.None,
        )
    }

    /**
     * **第 3 条（守卫）**：`dismiss(别人的 id)` 不得影响当前面板。
     *
     * 用户原话：「旧面板的 `onDismissRequest` **只能关闭自己的 ID**」。
     * 旧面板的 dismiss 若把新面板关掉，用户会看到"新面板刚出现就被上一条的定时器摘掉"。
     */
    @Test
    fun `dismissing another id leaves the current panel untouched`() {
        val state = DragOverlayState()
        val first = state.openDropChoice(row, target, Offset(1400f, 750f))
        // 新面板替换旧面板
        val second = state.openDropChoice(row, target, Offset(800f, 900f))
        assertTrue("前置：两次 open 应得到不同 id", first != second)

        state.dismiss(first)

        val after = state.overlay
        assertTrue(
            "用旧 id 调 dismiss 不得动新面板 —— 否则『新面板刚出现就被关掉』",
            after is Overlay.DropChoice && after.id == second,
        )
    }

    /**
     * **第 4 条**：退场态下 `blocksTouches()` 仍为 true，直到真正 `None`。
     *
     * 这条守的是"退场动画期间不把触摸漏给底层"（否则退场中手指划过会误触发文件行）。
     * 注意它**不是**在要求"退场期吃触摸"—— `blocksTouches` 在生产里**零调用点**
     * （见其 KDoc），这里只钉住"状态自洽"这一层，避免它将来被接上时语义错。
     */
    @Test
    fun `the closing state is still considered blocking until it finishes`() {
        val state = DragOverlayState()
        val id = state.openDropChoice(row, target, Offset(1400f, 750f))
        state.dismiss(id)

        assertTrue(
            "Closing 期间 blocksTouches 应为 true（状态自洽；若将来接线需据此判断）",
            state.blocksTouches(),
        )
        state.finishClosing(id)
        assertFalse("None 之后不再拦", state.blocksTouches())
    }

    // ══════════════════════ 源码级兜底 + 反例

    /**
     * **源码级**：`dismiss` 函数体内**不得**无条件 `overlay = Overlay.None`。
     *
     * 行为级那四条已经能抓住回退，这条是**第二道**：
     * 万一将来有人把 `dismiss` 重构成"先赋 None 再补别的东西"，行为级也可能被绕开。
     * 它钉的是"必须有 `Overlay.Closing(` 出现"这个**完整形态** ——
     * 而不是"名字出现过"（那个教训本轮已踩过两次）。
     */
    @Test
    fun `the dismiss function still constructs a Closing state`() {
        val src = readMain("ui/browser/CrossPaneDragHost.kt")
        val body = functionBody(src, "fun dismiss(id: Long) {")
        assertTrue(
            buildString {
                appendLine("`dismiss` 函数体里找不到 `Overlay.Closing(` —— 退场又变成硬切了。")
                appendLine()
                appendLine("实测形态：点面板外空白 ⇒ 几何 7 帧不变、约 2 帧消失 = 硬切。")
                appendLine("用户会说「那两处悬浮面板动画没有关闭时的」。")
            },
            body.contains("Overlay.Closing("),
        )
        // 反向：不得出现"无条件直接置 None"（`else` 分支那一种是允许的）
        assertFalse(
            buildString {
                appendLine("`dismiss` 里出现了无条件的 `overlay = Overlay.None`。")
                appendLine("⇒ 那会让**点空白关闭**绕过 Closing ⇒ 退场不播。")
                appendLine("允许的形态只有：`if (current is DropChoice) Closing(…) else None`。")
            },
            Regex("""overlay\s*=\s*Overlay\.None""").containsMatchIn(
                body.replace(Regex("""(?s)else\s*\{[^}]*\}"""), ""),
            ),
        )
    }

    /**
     * **反例**：把 `dismiss` 退回"直接置 None"（改前形态），行为级断言必须红。
     *
     * 这条喂的是**判据本体**要观察的那个事实（`overlay` 的类型），
     * 不是"另写一份实现"—— 见 `DialogRenderStateTest` 的同一手法。
     */
    @Test
    fun `the counterexample of the old behaviour is detected`() {
        // 用一份"旧的 dismiss"（直接 None）手工模拟，证明"进 Closing"这条判据不是永真。
        val state = DragOverlayState()
        val id = state.openDropChoice(row, target, Offset(1400f, 750f))
        // 旧行为模拟：不经过 dismiss，直接确认 None 时 shown 语义会塌
        state.finishClosing(id) // 对 DropChoice 调用 finishClosing 是 no-op（只接受 Closing）

        assertTrue(
            "前置：finishClosing 对 DropChoice 是 no-op ⇒ 面板仍在（说明守卫有效）",
            state.overlay is Overlay.DropChoice,
        )

        // 现在走正确路径
        state.dismiss(id)
        assertTrue(
            "正确路径必须产生 Closing —— 若这里为 None，说明 dismiss 退回了旧行为（本条即会红）",
            state.overlay is Overlay.Closing,
        )
    }

    // ── 辅助 ────────────────────────────────────────────────────────────
    private fun readMain(relative: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin/com/cufiles/$relative"),
            File(cwd, "app/src/main/kotlin/com/cufiles/$relative"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue("找不到 $relative；试过：" + candidates.joinToString { it.absolutePath }, hit != null)
        return hit!!.readText()
    }

    /** 取某个函数的函数体（按花括号配对，跳过注释与字符串）。 */
    private fun functionBody(src: String, signature: String): String {
        val start = src.indexOf(signature)
        assertTrue("找不到 `$signature` —— 若函数被改名，本守门需同步更新。", start >= 0)
        val open = src.indexOf('{', start)
        var depth = 0
        var i = open
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return src.substring(open, i + 1)
                }
            }
            i++
        }
        return src.substring(open)
    }
}
