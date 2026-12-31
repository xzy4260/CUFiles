package com.cufiles.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **「先长按再拖」语义的守门**（0.1.35 t63）。
 *
 * ## 它守的缺陷（用户原话）
 *
 * > 「文件/文件夹拖动有问题，**任何滑动直接生效**，要求要**长按一小会**拖动才生效，
 * >  还有拖动后文件区域**不要跟随上下滑动**」
 *
 * 改前的形态：`BrowserScreen` 里 500ms 计时循环中，**移动一旦超 slop 就
 * `arm()` + `move()` + `consume()` 立刻进拖放** ⇒ 手指一动就开始拖 ⇒
 * 「任何滑动直接生效」，而列表再也收不到事件（被 consume）。
 *
 * ## 用户第二次裁决（双阈值）
 *
 * > 「面板要求**更长的按住时间**，与**长按拖动不冲突**」+ 触感 + 源行标识
 *
 * ```text
 * 按住 300ms ⇒ 进入可拖态（arm，触感 LongPress）—— 仍可拖，但**副本还不浮出**
 * 按住 600ms 且未移动 ⇒ 弹面板（触感 ContextClick）
 * < 300ms 移动超 slop ⇒ 放弃长按、**不 consume**、把手势让给列表滚动
 * ```
 *
 * ## ⚠️ 0.1.37 t2 的数值变更（500/900 → 300/600）
 *
 * 用户第 2 条：
 * > 「长按拖动的长按时间**减小一些**，只长按**一小会**就能拖动，
 * >  **能拖动的时候不要自己浮出来，必须拖出来才浮出来**，
 * >  长按弹出面板时间也**缩小点**」
 *
 * ⇒ 本文件里所有写死 500/900 的断言都**已同步改成 300/600**，
 *   并在各自处注明「本轮覆盖 0.1.35」—— **不是放宽断言，是需求变了**。
 * ⇒ 「副本不浮出」那一半由 `DragPreviewShowsOnMoveGuardTest` 守（另一个文件）。
 *
 * ## 为什么必须是源码级守门
 *
 * 这几条全是**手势时序**语义：纯 JVM 单测拿不到 `PointerEvent` 流，
 * 而它们的退化形态**都不会报错**——只表现为"一滑就拖"或"列表滚不动"，
 * 是用户在真实手感里才会发现的类型。
 */
class LongPressThenDragGuardTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String {
        val f = File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    /** 剥掉注释（避免"注释里的反例"让判据误报）。 */
    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    // ═══════════════════════ 判据①：未满 300ms 的移动不得进拖动

    /**
     * **`Early.Moved` 分支不得 `arm` / `move` / `consume`**。
     *
     * 这是"任何滑动直接生效"的**唯一**成因所在。
     * 只要有人在那个分支里加回 `arm(` / `move(` / `.consume()`，
     * 用户就会回到"一滑就拖、列表滚不动"。
     */
    @Test
    fun `a move before the long press gives the gesture back to the list`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))

        // 取 `is Early.Moved ->` 到下一个分支标记之间那一小段
        val branch = Regex(
            """is\s+Early\.Moved\s*->\s*(.*?)(?=//|\bEarly\.Up\b|\bEarly\.Gone\b|\n\s*\})""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(src)
        assertTrue(
            "⚠️ 找不到 `is Early.Moved ->` 分支 —— 若分支被改名/合并，本守门需同步更新。",
            branch != null,
        )
        val body = branch!!.groupValues[1]

        for (forbidden in listOf("arm(", ".move(", "consume()")) {
            assertFalse(
                buildString {
                    appendLine("⚠️ `Early.Moved` 分支里出现了 `$forbidden`：")
                    appendLine("  ⇒ 未满 300ms 的移动又会**直接进拖动**")
                    appendLine("  ⇒ 用户原话的缺陷回归：「任何滑动直接生效」。")
                    appendLine("  ⇒ 该分支必须**什么都不做**（不 arm、不 move、不 consume）——")
                    appendLine("    不 consume 才能让位移流到 LazyColumn 的 scrollable（判据①）。")
                },
                body.contains(forbidden),
            )
        }
    }

    /**
     * **`Early.Moved` 分支必须仍然存在**（不能被整段删掉）。
     *
     * 删掉它会让 `when (early)` 不穷尽（编译期其实会挡），但更危险的是
     * 有人把 Moved 合并进 `Up` ⇒ 语义变成"移动 = 抬手"⇒ 长按再也不能拖。
     */
    @Test
    fun `the moved case still exists as its own branch`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))
        assertTrue(
            "⚠️ `Early.Moved` 不再有独立分支 —— 移动若被并进 Up/Gone，长按后再也拖不了。",
            Regex("""is\s+Early\.Moved\s*->""").containsMatchIn(src),
        )
    }

    // ═══════════════════════ 判据③：双阈值必须都来自状态机常量

    /**
     * **两个阈值必须是两个不同的常量**（0.1.37 起：300 拖动 / 600 面板）。
     *
     * 合并成一个常量 = 回到"要么拖、要么弹"的二选一 —— 那正是 0.1.35 之前的缺陷。
     *
     * ## ⚠️ 0.1.37 t2 改了数值，理由（用户原话）
     *
     * > 「长按拖动的长按时间**减小一些**，只长按**一小会**就能拖动，
     * >  …长按弹出面板时间也**缩小点**」
     *
     * ⇒ **覆盖** 0.1.35 的 500 / 900（那时用户给的是 800~1000ms 区间）。
     * 本轮用户要"更短"，所以 `menu in 800..1000` 这条断言本身**已失效** ——
     * 不是放宽，是**需求变了**。新的关系判据是：
     * ```
     * ① 拖动 < 面板（结构关系，永远成立 —— 否则面板会在能拖之前弹出来）
     * ② 面板 = 拖动的 2 倍（0.1.35 是 900/500，同样是 2 倍 ⇒ 区分度不变）
     * ③ 拖动仍在"可感知的长按"区间（≥ 250ms，不贴近普通点击）
     * ```
     */
    @Test
    fun `the drag and menu thresholds are two distinct constants`() {
        val host = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))

        assertTrue(
            "⚠️ 找不到 `LongPressMillis` —— 拖动阈值没了。",
            Regex("""const\s+val\s+LongPressMillis\s*:\s*Long\s*=\s*(\d+)L""").containsMatchIn(host),
        )
        assertTrue(
            "⚠️ 找不到 `MenuHoldMillis` —— 面板阈值没了 ⇒ 双阈值退化回单阈值。",
            Regex("""const\s+val\s+MenuHoldMillis\s*:\s*Long\s*=\s*(\d+)L""").containsMatchIn(host),
        )

        val drag = Regex("""const\s+val\s+LongPressMillis\s*:\s*Long\s*=\s*(\d+)L""")
            .find(host)!!.groupValues[1].toLong()
        val menu = Regex("""const\s+val\s+MenuHoldMillis\s*:\s*Long\s*=\s*(\d+)L""")
            .find(host)!!.groupValues[1].toLong()

        assertEquals(
            "⚠️ 拖动阈值必须是 300ms（0.1.37 用户：「只长按**一小会**就能拖动」；" +
                "0.1.35 的 500ms 已被本轮用户裁决下调）。实际 $drag。",
            300L, drag,
        )
        assertEquals(
            "⚠️ 面板阈值必须是 600ms（0.1.37 用户：「长按弹出面板时间也**缩小点**」；" +
                "0.1.35 的 900ms 已被本轮下调）。实际 $menu。",
            600L, menu,
        )
        assertTrue(
            "⚠️ 面板阈值（$menu）必须**大于**拖动阈值（$drag）—— 否则面板会在能拖之前就弹出来，" +
                "用户永远拖不了（0.1.35 之前的原始缺陷就是这个）。",
            menu > drag,
        )
        assertTrue(
            "⚠️ 面板阈值 $menu 应仍是拖动阈值 $drag 的 **2 倍** —— " +
                "0.1.35 的 900/500 同样是 2 倍；比值不变才能保住「拖 vs 弹」的区分度，只是整体变快。",
            menu == 2 * drag,
        )
        assertTrue(
            "⚠️ 拖动阈值 $drag 太短 —— 低于 250ms 会贴近「普通点击」的体感，" +
                "用户还没意识到自己在长按就已经进了拖动态。",
            drag >= 250L,
        )
    }

    /**
     * **第二段等待必须减去已经过去的时长**。
     *
     * 若写成 `withTimeoutOrNull(MenuHoldMillis)`，总时长会变成 300+600=900ms
     * —— 用户按住 1 秒也不会弹面板，且这个错误**不会报错**。
     */
    @Test
    fun `the second wait subtracts the elapsed long press`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ 第二段等待没有减去已过去的 LongPressMillis：")
                appendLine("  ⇒ 总按住时长会变成 300 + 600 = 900ms（用户按住 0.6 秒也不弹面板）")
                appendLine("  ⇒ 且不报错、不失败，只是「手感不对」。")
            },
            // ⚠️ 允许换行/缩进：实际源码里这个表达式跨了两行
            // （`CrossPaneDragHost.MenuHoldMillis -` 换行再 `CrossPaneDragHost.LongPressMillis`）。
            // 第一版正则没写 `\s*` 跨行 ⇒ **假红**，已修。
            Regex(
                "withTimeoutOrNull\\s*\\(\\s*CrossPaneDragHost\\.MenuHoldMillis\\s*-\\s*" +
                    "CrossPaneDragHost\\.LongPressMillis\\s*,?\\s*\\)",
            ).containsMatchIn(src),
        )
    }

    // ═══════════════════════ 判据⑦：触感

    /**
     * **两次触感都要有，且用可区分的类型**。
     *
     * 用户要求：「记得加触感反馈」。若只有一处（或两处同类型），
     * 用户无法从手感判断"是抓起来了还是弹面板了"。
     */
    @Test
    fun `both haptics exist and use distinguishable types`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))

        assertTrue(
            "⚠️ 没有 `performHapticFeedback` —— 用户要求的触感反馈缺失。",
            src.contains("performHapticFeedback"),
        )
        assertTrue(
            "⚠️ arm 成立时缺少 `HapticFeedbackType.LongPress`（「抓起来了」的反馈）。",
            Regex("""HapticFeedbackType\.LongPress""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 面板弹出时缺少 `HapticFeedbackType.ContextClick`（「展开/确认」的反馈）。",
            Regex("""HapticFeedbackType\.ContextClick""").containsMatchIn(src),
        )

        // ⚠️ 必须走 Compose 的 LocalHapticFeedback（不是 Vibrator）——
        // 用户的系统"关闭触感"意愿必须被尊重。
        assertTrue(
            buildString {
                appendLine("⚠️ 没有用 `LocalHapticFeedback`：")
                appendLine("  ⇒ 若改用 `Vibrator`，会**绕过用户在系统里关掉的触感**")
                appendLine("  ⇒ 本工程既有先例（GlassMenu / CuIconAction）都走 Compose 的触感通道。")
            },
            Regex("""LocalHapticFeedback""").containsMatchIn(src),
        )
        assertFalse(
            "⚠️ 出现了 `Vibrator` —— 绕过系统触感开关，用户关掉触感后仍会震。",
            Regex("""\bVibrator\b""").containsMatchIn(src),
        )
    }

    /**
     * **触感必须在 `pointerInput` 之外取**（`LocalHapticFeedback` 是 `@Composable`）。
     *
     * 写在 `pointerInput { }` 里面**编译不过**，但若有人用别的手段硬取
     * （例如传 `View` 进来自己调），就绕过了 Compose 的正确通道。
     */
    @Test
    fun `the haptics handle is captured in composition not inside pointerInput`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))
        val boxIdx = src.indexOf(".pointerInput(dragHost")
        assertTrue("找不到手势的 pointerInput —— 若改写，本守门需同步。", boxIdx > 0)

        val hapticIdx = src.indexOf("LocalHapticFeedback.current")
        assertTrue(
            "⚠️ 找不到 `LocalHapticFeedback.current`。",
            hapticIdx > 0,
        )
        assertTrue(
            buildString {
                appendLine("⚠️ `LocalHapticFeedback.current` 出现在 `pointerInput { }` **之后**：")
                appendLine("  ⇒ 它是 `@Composable` 读取，必须写在**组合期**（`Box` 之前）")
                appendLine("  ⇒ 协程体里读不到 CompositionLocal。")
            },
            hapticIdx < boxIdx,
        )
    }

    // ═══════════════════════ 判据⑤⑥：拖动期间列表不滚动

    /**
     * **`isDragging` 必须是派生只读值**（不是第二个真值源）。
     *
     * 若写成独立的 `var isDragging`，就必须在 arm/release/cancel 三处同步，
     * 漏一处 = "拖完列表永久滚不动"（判据⑥ 退化）。本轮已踩过同类坑
     * （`longPressTookOver` 标志残留 ⇒ 长按全部无反应）。
     */
    @Test
    fun `isDragging is derived from the drag state not stored separately`() {
        val host = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ `isDragging` 不是从 `state` 派生的：")
                appendLine("  ⇒ 独立布尔要在 arm/move/release/cancel 四处同步，漏一处就")
                appendLine("    「拖完列表永久滚不动」（判据⑥ 退化）。")
                appendLine("  ⇒ 必须是 `val isDragging get() = state !is DragState.Idle`。")
            },
            Regex("""val\s+isDragging\s*:\s*Boolean\s*\n?\s*get\(\)\s*=\s*state\s*!is\s*DragState\.Idle""")
                .containsMatchIn(host),
        )
        assertFalse(
            "⚠️ `isDragging` 被写成了可变状态（`var`）—— 必须是派生只读。",
            Regex("""var\s+isDragging""").containsMatchIn(host),
        )
    }

    /**
     * **两栏都要拿到 `scrollEnabled`，且由 `isDragging` 取反驱动**。
     *
     * 只锁源栏是不够的：手指跨过中缝后，**目标栏**若还能滚，
     * 目标行同样会从手指下面滑走（用户复现的正是"另一侧"）。
     */
    @Test
    fun `both panes receive the derived scroll lock`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))
        val drives = Regex("""scrollEnabled\s*=\s*!dragHost\.isDragging""").findAll(src).count()
        assertEquals(
            buildString {
                appendLine("⚠️ `scrollEnabled = !dragHost.isDragging` 只出现 $drives 次（要求 2 次）。")
                appendLine("  ⇒ 左右两栏都必须传：只锁源栏时，手指跨过中缝后目标栏仍会滚")
                appendLine("    ⇒ 目标行从手指下面滑走（用户报的就是「另一侧」）。")
            },
            2, drives,
        )
    }

    /**
     * **`LazyColumn` 必须真的读 `userScrollEnabled`**。
     *
     * 参数加了、传了，但底下的 `LazyColumn` 没接 ⇒ 整条链是空转
     * （本轮反复出现的"零接线"形态）。
     */
    @Test
    fun `the lazy column actually consumes the scroll flag`() {
        val pane = stripComments(readSource("ui/browser/BrowserPane.kt"))
        assertTrue(
            "⚠️ `LazyColumn` 没有 `userScrollEnabled = scrollEnabled` —— 参数是空转的。",
            Regex("""userScrollEnabled\s*=\s*scrollEnabled""").containsMatchIn(pane),
        )
        // 默认值必须是 true：既有调用点（单测 / 预览）行为不得改变
        assertTrue(
            "⚠️ `scrollEnabled` 的默认值不是 `true` —— 既有调用点会被意外锁住滚动。",
            Regex("""scrollEnabled\s*:\s*Boolean\s*=\s*true""").containsMatchIn(pane),
        )
    }

    // ═══════════════════════ 判据⑨：蓝色边框不得再把 px 当 dp

    /**
     * **高亮尺寸必须经过 px→dp 转换**。
     *
     * 改前：`.size(width = (right - left).coerceAtLeast(0f).dp, …)`
     * 而 `fileAreaInHost` 是**像素** ⇒ 尺寸被放大 density 倍
     * （本机 420dpi ⇒ ×2.625 ⇒ 535px 的栏画出 1404px 的框）。
     *
     * 用户原话：「拖动时另一侧的**蓝色边框定位有误**」——
     * 因为起点（`absoluteOffset`，收 px）是对的，只有尺寸错 ⇒ "从正确位置向右下溢出"。
     */
    @Test
    fun `the drop highlight converts pixels to dp instead of treating them as dp`() {
        val host = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))

        assertFalse(
            buildString {
                appendLine("⚠️ 高亮尺寸仍把像素直接当 dp 用（`.coerceAtLeast(0f).dp`）：")
                appendLine("  ⇒ `fileAreaInHost` 是**像素**（来自 `boundsInWindow()`）")
                appendLine("  ⇒ 尺寸被放大 density 倍（本机 420dpi ⇒ ×2.625）")
                appendLine("  ⇒ 535px 的栏会画出 1404px 的框 ⇒ 用户看到「蓝色边框定位有误」。")
                appendLine("  ⇒ 必须 `with(density) { px.toDp() }`。")
            },
            Regex("""fileAreaInHost\.(right|bottom)\s*-\s*hover\.fileAreaInHost\.(left|top)\)\s*\.coerceAtLeast\(0f\)\.dp""")
                .containsMatchIn(host),
        )
        assertTrue(
            "⚠️ 高亮尺寸没有经过 `toDp()` 转换 —— px 当 dp 的缺陷未修。",
            Regex("""\.toDp\(\)""").containsMatchIn(host),
        )
        // ⚠️ absoluteOffset 那段本来是**对的**（它收像素），不许"顺手改掉"
        assertTrue(
            "⚠️ `absoluteOffset` 不再传 `fileAreaInHost.left.toInt()` —— 它本来收像素、是对的，不要改它。",
            Regex("""absoluteOffset""").containsMatchIn(host),
        )
    }

    // ═══════════════════════ 判据⑧：源行标识

    /**
     * **`draggedRow` 必须从 `Armed` 与 `Dragging` 都取到**（判据⑧）。
     *
     * 用户要求：「拖动时**原按钮要有被选中的标识**」。
     * 若只从 `Dragging` 取，`Armed`（长按成立、副本已画出）那一段就没有标识
     * —— 而那段恰恰是用户「刚抓起来」的时刻。
     *
     * ## 🔴 0.1.48 t2：值从 `String` 升级成 `Pair<Slot, String>`
     *
     * 用户原话：
     * > 「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识
     * >  （右栏被拖动时也是）」
     *
     * 本断言因此同时钉住两件事：
     * 1. 两个状态**都**取值（原有判据，防 `Armed` 段标识缺失）；
     * 2. 取值形态**必须带 `paneId`**（`s.source.paneId to s.source.entryId`）
     *    —— 只取 `s.source.entryId` 会让双栏同目录时两栏都命中。
     */
    @Test
    fun `the dragged row id is exposed for both armed and dragging`() {
        val host = stripComments(readSource("ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            "⚠️ 找不到 `draggedRow` —— 用户要求的「原按钮要有被选中的标识」没有数据来源。",
            Regex("""val\s+draggedRow\s*:\s*Pair<Slot,\s*String>\?""").containsMatchIn(host),
        )
        // ⚠️ 取值必须**带 paneId**（`paneId to entryId`），否则双栏同目录会重复。
        val armed = Regex(
            """is\s+DragState\.Armed\s*->\s*s\.source\.paneId\s+to\s+s\.source\.entryId""",
        ).containsMatchIn(host)
        val dragging = Regex(
            """is\s+DragState\.Dragging\s*->\s*s\.source\.paneId\s+to\s+s\.source\.entryId""",
        ).containsMatchIn(host)
        assertTrue(
            buildString {
                appendLine("⚠️ `draggedRow` 没有同时覆盖 Armed 与 Dragging（Armed=$armed, Dragging=$dragging）：")
                appendLine("  ⇒ `Armed` 是「长按成立、副本已画出」那一刻，正是用户「刚抓起来」")
                appendLine("  ⇒ 漏掉它，源行标识会在拖动开始前 0~50ms 缺失（用户看到「闪一下」）。")
                appendLine("  ⚠️ 且两个分支都必须取 `paneId to entryId` —— 只取 entryId 会让")
                appendLine("     双栏同目录时右栏也命中（0.1.48 t2 用户报的缺陷）。")
            },
            armed && dragging,
        )
        // 反向：不得残留只取 entryId 的旧形态。
        assertTrue(
            buildString {
                appendLine("⚠️ 源码里还有 `s.source.entryId` 作为**整个**返回值（`-> s.source.entryId`）。")
                appendLine("  ⇒ 那是只比 id 的旧形态 ⇒ 双栏同目录时右栏重复显示标识。")
            },
            !Regex("""is\s+DragState\.(Armed|Dragging)\s*->\s*s\.source\.entryId\s*$""", RegexOption.MULTILINE)
                .containsMatchIn(host),
        )
    }
}
