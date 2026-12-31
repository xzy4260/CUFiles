package com.cufiles.guard

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **拖放视觉与松手分派的接线守门**（0.1.27 t20 重写）。
 *
 * ## 为什么这条在 t20 被重写
 *
 * t14 那版断言的是「`DragSession` 的 `onRelease` 锚点回调不得恒返回 null」——
 * 而 **t20 把 `DragSession` 退役了**（用户要求"一个手势所有者"）。
 * ⇒ 守门随实现退役，**必须改成断言新实现**，不能删 ——
 *   因为它守的是用户判据 1+2+5（**副本必须真的画出来**、松手面板必须弹）。
 *
 * ## 新实现下要守的三件事
 *
 * | # | 断言 | 对应用户原话 |
 * |---|---|---|
 * | 1 | `DragPreviewOverlay` **真的调 `CuDragPreview`** | 「长按成立那一刻…出现一份带原图标/名称的轻量视觉副本」<br>（`auditor` 发现 `CuDragPreview` 生产**零调用点** ⇒ 这就是"没有跟手副本"的根因）|
 * | 2 | `arm()` 在 host 里**当场**置 `Armed` 状态 | 0.1.27：「`c.arm()` 当场发布预览状态」（**0.1.37 起"画副本"已改判**，见下）|
 * | 3 | 松手点来自**真实指针**（`fingerPx`），不是常量 | 「松手面板锚定**实际松手点**」|
 *
 * ## 🔴 0.1.37 t2：第 2 条的**语义已变更**（断言没放宽，依据变了）
 *
 * 用户第 2 条：「能拖动的时候**不要自己浮出来**，必须**拖出来才浮出来**」
 * ⇒ 「`arm()` 当场画副本」被推翻；但「`arm()` 当场置 `Armed`」**仍然必须**
 *   （`Armed` 还承载"UP 不当点击 / 源行标识 / 滚动锁"三条当帧职责）。
 * ⇒ 副本判据改由 `showsPreview` 表达，守门在 `DragPreviewShowsOnMoveGuardTest`。
 *
 * ## ⚠️ 本文件（以及 app/src/test 目录下的任何文件）改动**不需要重出 APK**
 *
 * 测试代码不进 APK ⇒ 生产字节码不变 ⇒ 已出的包仍然有效。
 *
 * **但这条结论有一个前提，写在这里免得下一个人误用：**
 *
 * - 前提①：改的文件在 `app/src/test/` 下（不在 `app/src/main/` 下）
 * - 前提②：没有触发任何 main 侧的条件编译
 *   （例如将来若有 `buildConfigField` / build type 分支由测试配置影响，
 *    改测试就可能改到 main 的产物 —— 那时这条结论失效）
 *
 * ⇒ 本工程当前满足两条前提。若哪天引入 `buildConfigField`，请回来改掉这段。
 */
class DragReleaseAnchorWiringGuardTest {

    private fun source(rel: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin/$rel"),
            File(cwd, "app/src/main/kotlin/$rel"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue("找不到 $rel", hit != null)
        return hit!!.readText()
    }

    /**
     * **副本必须真的画出来** —— `DragPreviewOverlay` 里得有 `CuDragPreview(...)` 调用。
     *
     * ## 为什么这条最重要
     *
     * `auditor` 链 2 发现：`CuDragPreview` **生产零调用点**（只有源码级测试引用它）。
     * ⇒ 组件写好了，但从没被挂到树上 ⇒ **用户"手指下没有条目副本"**。
     * ⇒ 这条守的就是"真的调它"。
     */
    @Test
    fun `the drag preview is actually drawn`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            "⚠️ `CrossPaneDragHost.kt` 里找不到 `DragTileVisual(` 调用 —— " +
                "用户判据 1 要求「长按成立那一刻…出现一份带原图标或缩略图、原名称的轻量视觉副本」。\n" +
                "  auditor 链 2 已发现旧组件**生产零调用点**，那就是「手指下没有条目副本」的直接根因。",
            Regex("""DragTileVisual\s*\(""").containsMatchIn(src),
        )
    }

    /**
     * **副本必须用条目的真实图标与色**，不得硬编码。
     *
     * ## 用户原话
     *
     * > 「出现一份**带原图标或缩略图**、原名称的轻量视觉副本」
     *
     * ## 为什么单独守这条
     *
     * 旧实现传 `CuSymbols.file`（**所有文件长成同一个图标**）+ `Color.Unspecified`（无色）⇒
     * 用户看到的副本**认不出是什么文件** ⇒ 那正是"没有可辨认的拖动反馈"的一半。
     */
    @Test
    fun `the preview uses the entry's real icon and tint`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            "⚠️ 副本必须用 `fileTypeSymbol(entry)` —— 硬编码 `CuSymbols.file` 会让" +
                "**所有文件长成同一个图标**，用户认不出拖的是什么。",
            Regex("""fileTypeSymbol\s*\(\s*entry\s*\)""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 副本必须用 `fileTypeTint(entry)` —— 不传色会让副本失去类型辨识。",
            Regex("""fileTypeTint\s*\(\s*entry\s*\)""").containsMatchIn(src),
        )
        assertFalse(
            "⚠️ `CrossPaneDragHost.kt` 里不得出现硬编码 `CuSymbols.file`（那是旧实现的缺陷）。",
            Regex("""CuSymbols\.file""").containsMatchIn(src),
        )
        assertFalse(
            "⚠️ 不得传 `Color.Unspecified` 当副本色（旧实现那样做了）。",
            Regex("""Color\.Unspecified""").containsMatchIn(src),
        )
    }

    /**
     * **副本在最上层、且不被栏裁剪** —— 必须用 `zIndex`，且在 host 层而非栏内。
     *
     * 用户原话：「副本不能放在某栏 `LazyColumn` 的裁剪区域内，否则一出栏就消失」
     * ＋ 「双目最上层」。
     */
    @Test
    fun `the preview is drawn above both panes`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            "⚠️ 副本没有 `zIndex` —— 用户要求「副本必须是**真正在双栏最上层**绘制的 Composable」。",
            Regex("""\.zIndex\s*\(""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 副本没有 `absoluteOffset` —— 用户要求它**跟手**（按 `grabPx` 偏移）。",
            Regex("""\.absoluteOffset\s*\{""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 副本必须清空语义（`clearAndSetSemantics`）—— 否则读屏用户会听到两份文件名。",
            Regex("""clearAndSetSemantics""").containsMatchIn(src),
        )
    }

    /**
     * **`arm()` 当场置 `Armed` 状态**（不能只记 ID、等下一次移动才置态）。
     *
     * ## ⚠️ 0.1.37 t2 改了这条的**语义依据**（断言本身没放宽）
     *
     * 本测试名与消息以前写的是「当场发布**预览**状态」，引用的是 0.1.27 的用户原话
     * 「`c.arm()` 当场发布预览状态；这一步**不能只记 ID 而不画**」。
     *
     * **0.1.37 用户第 2 条把"画副本"这半句推翻了**：
     * > 「能拖动的时候**不要自己浮出来**，必须**拖出来才浮出来**」
     *
     * ⇒ 现在 `arm()` **不画副本**（副本判据是 `showsPreview` = `Dragging` 才真，
     *   守门在 `DragPreviewShowsOnMoveGuardTest`）。**但"当场置 `Armed`"仍然必须** ——
     *   因为 `Armed` 另有三条**当帧**就要生效的职责：
     * ```
     * ① 手势已接管 ⇒ UP 不得再当点击（否则长按文件夹会跳进去，0.1.31 t54）
     * ② 源行标识 draggedEntryId ⇒ 副本不浮出时，这是用户唯一看得到的"抓起来了"
     * ③ 滚动锁 isDragging ⇒ 判据⑤（拖动期间列表不滚）
     * ```
     * ⇒ 若这里只记 ID 不置态，上面三条**全部落空**。
     */
    @Test
    fun `arming publishes the armed state immediately`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        // arm() 函数体里必须出现 `state = DragState.Armed(`
        assertTrue(
            buildString {
                appendLine("⚠️ `arm()` 里没有 `state = DragState.Armed(` —— 长按成立必须**当场置态**。")
                appendLine("  ⚠️ 注意区分：0.1.37 起「当场」指的是**置 Armed 状态**，")
                appendLine("     **不是**「当场画副本」（后者已被用户第 2 条推翻：")
                appendLine("     「能拖动的时候不要自己浮出来，必须拖出来才浮出来」）。")
                appendLine()
                appendLine("  但置态仍然不能省 —— `Armed` 承载三条当帧职责：")
                appendLine("    ① 手势接管（UP 不得当点击）  ② 源行标识  ③ 滚动锁")
                appendLine("  ⇒ 只记 ID 不置态，这三条全部落空。")
            },
            Regex("""state\s*=\s*DragState\.Armed\s*\(""").containsMatchIn(src),
        )
    }

    /**
     * **松手点来自真实指针**（`fingerPx`），不是常量。
     *
     * 用户判据 4：「松手面板锚定**实际松手点**，贴边时避让。」
     *
     * ⚠️ 若写成 `Offset.Zero` 或某个固定值，面板会固定在屏幕左上角。
     */
    @Test
    fun `the release point comes from the real pointer`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            "⚠️ `release()` 里没有把 `fingerPx` 传给 `OpenDropChoice` —— " +
                "用户判据 4 要求「面板锚定**实际松手点**」。",
            Regex("""releasePx\s*=\s*s\.fingerPx""").containsMatchIn(src),
        )
        // 防"用常量代替真实点"
        val stateSrc = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))
        assertTrue(
            "⚠️ `releasePx` 不得被写成 `Offset.Zero` 之类的常量（那会让面板固定在左上角）。",
            !Regex("""releasePx\s*=\s*Offset\.Zero""").containsMatchIn(stateSrc),
        )
    }

    // ═══════════════════ t33：拖放回归（长按归属）

    /**
     * **长按归属：接了拖放时 `Card.combinedClickable` 必须完全放弃长按**。
     *
     * ## 它守的回归（验收阻断 N3）
     *
     * 两处都在检测长按，而 `Card` 的先触发：
     * ```
     * 用户长按 → Card.combinedClickable 触发 onLongPress → **立刻弹菜单**
     *   → 菜单是可获焦的 Popup ⇒ **截走后续手势**
     *   ⇒ host 的 pointerInput 收不到 move/up ⇒ arm() 永远不被调
     *   ⇒ **副本不出现、拖放不开始**（验收实测：连拍 54 帧，中缝 mid_dark 恒 0）
     * ```
     *
     * **用户原话早说过**：
     * > 「不要让 `combinedClickable(onLongClick)`…同时争抢同一根手指。
     * >  **如果长按时先打开了可获焦的 Popup，再想靠原列表接着跟踪拖动，这个设计就错了。**」
     *
     * ⇒ 接了 host 时 `onLongPress` 必须是 `null`，长按由 host 独占；
     *   「原地松手弹菜单」改由 `ReleaseResult.OpenFileActions` 分派。
     */
    @Test
    fun `the card gives up long press when the drag host is attached`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))

        // 取 onLongPress = when { … } 块
        val i = src.indexOf("onLongPress = when {")
        assertTrue("找不到 `onLongPress = when {`", i >= 0)
        var depth = 0; var end = i; var seen = false
        for (j in i until src.length) {
            when (src[j]) {
                '{' -> { depth++; seen = true }
                '}' -> { depth--; if (seen && depth == 0) { end = j; break } }
            }
        }
        val block = src.substring(i, end + 1)

        // ⭐ 必须有 `dragHost != null -> null` 这一支
        assertTrue(
            buildString {
                appendLine("⚠️ `onLongPress` 的 when 块里**没有** `dragHost != null -> null`：")
                appendLine("  ⇒ `Card.combinedClickable` 仍会接长按并**立刻弹菜单**")
                appendLine("  ⇒ 菜单截走手势 ⇒ host 的 `arm()` 永远到不了")
                appendLine("  ⇒ **副本不出现、拖放不开始**（验收阻断 N3）。")
                appendLine()
                appendLine("  用户原话：「如果长按时先打开了可获焦的 Popup，")
                appendLine("  再想靠原列表接着跟踪拖动，**这个设计就错了**。」")
            },
            Regex("""dragHost\s*!=\s*null\s*->\s*null""").containsMatchIn(block),
        )
        // 且 `dragHost == null` 时仍保留旧行为（不能把旧入口一起删掉）
        assertTrue(
            "⚠️ `onLongPress` 里找不到 `onEntryLongPress` —— 未接拖放时（@Preview / 单测）" +
                "的旧行为被一起删掉了。",
            block.contains("onEntryLongPress"),
        )
    }

    /**
     * **3 条关键状态日志必须在**（验收人要求）。
     *
     * ## 为什么
     *
     * 验收人指出：0.1.27 只剩 1 条 `DragDiag`（`dropArea`）⇒
     * **下次再坏只能逐帧看截图**（本轮就是这样连拍 54 帧才判出"中缝恒 0"）。
     *
     * ⇒ 三个关键时刻各要一条：
     * | 日志 | 含义 |
     * |---|---|
     * | `onLongPress(arm)` | 长按成立、副本**该**出现了 |
     * | `onMove … -> Dragging` | 状态真的转移了（不是每帧刷） |
     * | `onRelease … result=` | 松手走哪条分支（菜单/面板/拒绝） |
     */
    @Test
    fun `the three critical drag state logs are present`() {
        val src = source("com/cufiles/ui/browser/CrossPaneDragHost.kt")
        assertTrue(
            "⚠️ `CrossPaneDragHost` 里没有 `onLongPress(arm)` 日志 —— 长按成立时无法从 logcat 确认。",
            src.contains("onLongPress(arm)"),
        )
        assertTrue(
            "⚠️ `CrossPaneDragHost` 里没有 `onMove` 日志 —— 状态转移（Armed→Dragging）无法从 logcat 确认。",
            src.contains("\"onMove \""),
        )
        assertTrue(
            "⚠️ `CrossPaneDragHost` 里没有 `onRelease` 日志 —— 松手走哪条分支无法从 logcat 确认。",
            src.contains("\"onRelease state=\""),
        )
    }

    // ═══════════════ t41 N-1：目标栏高亮必须被消费

    /**
     * **`CuDropTargetHighlight` 必须真的被调用，且参数来自 `hoverTarget`**。
     *
     * ## 它守的缺陷（审计 t26/t29/t40 三次记录）
     *
     * `CrossPaneDragHost` **已经算出** `hoverTarget`（每帧 `targetAt(...)` 更新），
     * 而 `CuDropTargetHighlight`（`visual` 写的）**生产零调用** ⇒
     * **状态被算出、零消费** ⇒ 用户原话「有效目标栏给轻量高亮」**没实现**。
     *
     * **⇒ 这是"零接线"的第 8 例**（前七次：`showHiddenItemVisible` / `TextSniffer` /
     * `dropFileAreas` / `remoteEndpointOf` / `CuDragPreview` / `readHead` 远端 / `readInto` 本地）。
     */
    @Test
    fun `the drop target highlight is actually drawn`() {
        val src = sanitize(source("com/cufiles/ui/browser/CrossPaneDragHost.kt"))

        assertTrue(
            buildString {
                appendLine("⚠️ `CrossPaneDragHost.kt` 里找不到 `CuDropTargetHighlight(` 调用：")
                appendLine("  ⇒ `hoverTarget` 被算出但**没人画** ⇒ 用户原话「有效目标栏给轻量高亮」没实现。")
                appendLine("  （审计 t26/t29/t40 三次记录此缺陷；零接线第 8 例。）")
            },
            Regex("""CuDropTargetHighlight\s*\(""").containsMatchIn(src),
        )
        assertTrue(
            buildString {
                appendLine("⚠️ 高亮没有读 `hoverTarget`：")
                appendLine("  ⇒ 画出来的高亮与「手指下是哪一栏」无关（可能是全屏、或恒亮某一栏）。")
            },
            Regex("""hoverTarget""").containsMatchIn(src),
        )
        assertTrue(
            buildMessage@ buildString {
                appendLine("⚠️ 高亮没有 `zIndex(9f)`：")
                appendLine("  ⇒ 它会与副本（10f）抢层级 ⇒ 可能盖住跟手副本。")
            },
            Regex("""zIndex\s*\(\s*9f\s*\)""").containsMatchIn(src),
        )
    }

    // ═══════════════ t43 P0：长按必须自带计时器（不能靠事件驱动）

    /**
     * **长按检测必须用自带计时器的 API**（0.1.28 P0）。
     *
     * ## 它守的缺陷（只有真实手指才暴露）
     *
     * 改前手写：
     * ```kotlin
     * while (true) {
     *     val ev = awaitPointerEvent(Final)              // ← 手指不动时**永久阻塞**
     *     if (now - downTime >= 500) arm(...)            // ← 永不执行
     * }
     * ```
     * **`awaitPointerEvent` 只在有新事件时返回** ⇒ 按住不动 = 零事件 ⇒
     * 循环阻塞在那行 ⇒ 时间判定永不执行 ⇒ **`arm()` 永不调用**
     * ⇒ 用户看到「**长按完全无反应，拖动也是**」。
     *
     * ## ⚠️ 为什么上轮验收没抓到
     *
     * adb 的 `input swipe x y x y 900` 会**持续产生 MOVE 事件**让循环转起来，
     * 所以"看起来能用"；**真实手指按住不动则完全失效**。
     * ⇒ 这是"验收方式与真实使用不一致"导致的漏测。
     */
    @Test
    fun `long press detection uses a timer not event arrival`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))

        // ⚠️ 0.1.31 t50：判据从「必须含某个 API 名」改成「**必须用官方计时器 + 禁止手写计时**」。
        //
        // ## 为什么放宽 API 名、反而更强
        //
        // 旧断言写死 `awaitLongPressOrCancellation(` —— t50 换成 scope 版
        // `withTimeoutOrNull` 后它会**假红**（明明用的是官方计时器）。
        // 而它真正要防的是**手写计时循环**（0.1.28 的真 bug 形态），不是某个 API 名。
        //
        // ⇒ 现在：
        //   ① 必须用**官方计时器**（`awaitLongPressOrCancellation` 或 scope 版 `withTimeoutOrNull` 二选一）
        //   ② **禁止**手写"查时间"判定（那才是依赖事件到达的 bug 形态）
        val usesOfficialTimer =
            Regex("""awaitLongPressOrCancellation\s*\(""").containsMatchIn(src) ||
                Regex("""withTimeoutOrNull\s*\(""").containsMatchIn(src)
        assertTrue(
            buildString {
                appendLine("⚠️ host 的 `pointerInput` 里没有任何**官方计时器**：")
                appendLine("  期望 `awaitLongPressOrCancellation(` 或 scope 版 `withTimeoutOrNull(` 之一。")
                appendLine()
                appendLine("  ⇒ 若改回手写 `while (awaitPointerEvent) + 查时间`，那么")
                appendLine("    **手指按住不动时循环会永久阻塞** ⇒ 时间判定永不执行 ⇒ arm() 永不调用")
                appendLine("  ⇒ 用户看到「**长按完全无反应，拖动也是**」。")
                appendLine()
                appendLine("  ⚠️ 而这个 bug **用 adb 的 `input swipe x y x y 900` 测不出来**：")
                appendLine("    它会持续产生 MOVE 事件让循环转起来 ⇒ 「看起来能用」。")
                appendLine("    只有**真实手指按住不动**才暴露。")
            },
            usesOfficialTimer,
        )

        // 反例守卫：不得再有"手写查时间"的形态（这才是 0.1.28 的真 bug）
        assertFalse(
            buildString {
                appendLine("⚠️ 源码里仍有手写的长按时间判定：")
                appendLine("  ```")
                appendLine("  System.currentTimeMillis() - downTimeMs >= longPressMs")
                appendLine("  ```")
                appendLine("  ⇒ 那个判定依赖 `awaitPointerEvent` 返回，而**手指不动时它不返回**")
                appendLine("  ⇒ 长按永不成立。必须用官方计时器（自带超时，不依赖事件到达）。")
            },
            // ⚠️ 必须覆盖**两种**时钟 API：`System.currentTimeMillis()` 与
            //    `SystemClock.uptimeMillis()` / `SystemClock.elapsedRealtime()`。
            //
            // 我第一版只写 `currentTimeMillis()` —— 反例用 `SystemClock.uptimeMillis()`
            // 写回同样的手写计时，**守门照样绿**（假绿）。
            // ⇒ 与"闸④ 漏检尾部"同族：判据的**范围**没覆盖到该覆盖的地方。
            Regex("""(currentTimeMillis|uptimeMillis|elapsedRealtime)\(\)\s*-\s*\w+\s*>=?\s*""")
                .containsMatchIn(src),
        )

        // ③ 长按阈值必须**只定义一次**、且 UI 与状态机用**同一个值**（0.1.31 t50）
        //
        // ⚠️ 断言的是**使用点引用了常量**，不是"文件里出现过这个字符串"：
        //    `withTimeoutOrNull(CrossPaneDragHost.LongPressMillis)` —— 绑定了调用形态。
        //    只断言"出现过"的话，写在注释里、或写成 `withTimeoutOrNull(500L)` 而
        //    常量在别处被提及，都会假绿。
        assertTrue(
            buildString {
                appendLine("⚠️ 长按判定必须写成 `withTimeoutOrNull(CrossPaneDragHost.LongPressMillis)`：")
                appendLine("  · 用**写死的 500L** ⇒ 与状态机里的常量脱钩 ⇒ 两处迟早漂移")
                appendLine("  · 常量只在别处被提及（注释 / 别行）⇒ 等于没接线")
                appendLine("  ⇒ 阈值只有一个来源，且使用点必须真的引用它。")
            },
            Regex("""withTimeoutOrNull\s*\(\s*CrossPaneDragHost\.LongPressMillis\s*\)""")
                .containsMatchIn(src),
        )
        // 反向：不得在长按判定里写死 500L（那样常量就成了摆设）
        assertFalse(
            "⚠️ `withTimeoutOrNull(500L)` —— 阈值被写死，`LongPressMillis` 变成摆设。",
            Regex("""withTimeoutOrNull\s*\(\s*\d+L?\s*\)""").containsMatchIn(src),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ `BrowserScreen` 里出现了**本地**的长按阈值常量（如 `val longPressMs = 500L`）：")
                appendLine("  ⇒ t48 刚清掉过同样的死常量；两处各写一个 500 迟早漂移。")
                appendLine("  ⇒ 必须用 `CrossPaneDragHost.LongPressMillis`。")
            },
            Regex("""val\s+longPress\w*\s*=\s*\d+L?""").containsMatchIn(src),
        )
    }

    /**
     * **`Card.onLongPress = null` 后要补无障碍语义长按**（审计 N-14）。
     *
     * 接了拖放后 `Card.combinedClickable` 完全放弃长按（t33 修串线）——
     * 而**读屏（TalkBack）没有"手指按住不动"这个概念**，只会发"长按"这个语义动作。
     * ⇒ 不补 `onLongClick` 语义，**读屏用户彻底失去长按入口**。
     *
     * **⚠️ 只补语义，不碰触摸路径**：触摸长按仍由 host 的 `pointerInput` 独占。
     */
    @Test
    fun `the row keeps a semantic long click for screen readers`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))
        assertTrue(
            "⚠️ `FileRow` 里没有 `onLongClick(` 语义 —— `Card.onLongPress = null` 后，" +
                "读屏用户的长按入口丢失（审计 N-14）。",
            Regex("""onLongClick\s*\(\s*label""").containsMatchIn(src),
        )
    }

    /**
     * **语义长按必须真的被接线**（0.1.28 t45；审计 N-14 的**第二半**）。
     *
     * ## 为什么上面那条不够（它当时是**绿的**，而功能是空的）
     *
     * `FileRow` 里的语义块挂在 `if (onSemanticLongClick != null)` 上。t43 只加了
     * 参数与语义块，**调用点没传** ⇒ 参数恒 null ⇒ 语义块永远走 else 分支
     * ⇒ 读屏用户**没有任何长按入口**；而上面那条只 grep 文件里有没有
     * `onLongClick(label`，所以**照样绿**。
     *
     * ⇒ 这是本工程「零接线」第 9 例，而且是**第一次出现"守门自己也假绿"**：
     *   守门断言的是「文件里有这个字符串」，不是「这一行真的挂上了」。
     *
     * ## 本测试钉三件事
     *
     * 1. **调用点真的传了** `onSemanticLongClick =`（不是只有声明）；
     * 2. 该参数在 **`dragHost != null`** 档**不是 null** —— 那正是"Card 放弃长按"
     *    的那一档，也是读屏用户唯一还需要的入口；
     * 3. 语义块把**锚点**传下去（`onSemanticLongClick(rowBoundsProvider())`），
     *    否则悬窗不是"从那一行长出来"的（与触摸路径不同源）。
     */
    @Test
    fun `the semantic long click is actually wired at the call site`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))

        // ── 1. 找 `FileRow(` 的**调用点**（排除 `private fun FileRow(` 声明）
        val callSites = Regex("""FileRow\s*\(""").findAll(src)
            .filter { m ->
                val before = src.substring(maxOf(0, m.range.first - 40), m.range.first)
                !before.contains("fun ")
            }
            .toList()
        assertTrue(
            "⚠️ 找不到 `FileRow(` 的调用点 —— 若函数被改名，本守门需要同步更新。",
            callSites.isNotEmpty(),
        )

        // 实参区间：从调用点的 `(` 起，到 `directorySizes = directorySizes`（本调用最后一个实参）为止
        val args = callSites.mapNotNull { m ->
            val tail = src.substring(m.range.first)
            val end = tail.indexOf("directorySizes = directorySizes")
            if (end < 0) null else tail.substring(0, end)
        }
        assertTrue("⚠️ 找不到 `FileRow(` 的实参表（`directorySizes = directorySizes` 未命中）。", args.isNotEmpty())

        // ── 1. 调用点必须真的传这个参数
        assertTrue(
            buildString {
                appendLine("⚠️ `FileRow(` 的调用点**没有**传 `onSemanticLongClick =`：")
                appendLine("  ⇒ 该参数恒为 null ⇒ `FileRow` 里 `if (onSemanticLongClick != null)`")
                appendLine("    永远走 else ⇒ **语义树里没有 `onLongClick`** ⇒ 读屏用户没有任何长按入口。")
                appendLine()
                appendLine("  ⚠️ 注意：`the row keeps a semantic long click for screen readers`")
                appendLine("    （只 grep 文件里有没有 `onLongClick(label`）在这条漏传时**仍然绿** ——")
                appendLine("    所以那一条不能替代本条。")
            },
            args.any { Regex("""onSemanticLongClick\s*=""").containsMatchIn(it) },
        )

        // ── 2. `dragHost != null` 档必须不是 null
        val wired = args.first { Regex("""onSemanticLongClick\s*=""").containsMatchIn(it) }
        val i = wired.indexOf("onSemanticLongClick =")
        val blockStart = wired.indexOf('{', i)
        assertTrue(
            "⚠️ `onSemanticLongClick =` 右侧不是 `when { … }` 块 —— 无法判定各档取值。",
            blockStart > i,
        )
        var depth = 0; var end = blockStart
        for (j in blockStart until wired.length) {
            when (wired[j]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { end = j; break } }
            }
        }
        val whenBlock = wired.substring(blockStart, end + 1)

        val hostBranch = Regex("""dragHost\s*!=\s*null\s*->\s*([^\n]*)""").find(whenBlock)
        assertTrue(
            buildString {
                appendLine("⚠️ `onSemanticLongClick` 的 when 块里**没有** `dragHost != null ->` 这一支：")
                appendLine("  ⇒ 而 `dragHost != null` 正是 `Card.onLongPress = null` 的那一档")
                appendLine("    （手势归 host，见 t33）⇒ **读屏用户在这一档彻底没有长按入口**。")
            },
            hostBranch != null,
        )
        val hostValue = hostBranch!!.groupValues[1].trim()
        assertFalse(
            buildString {
                appendLine("⚠️ `dragHost != null` 档被写成了 `null`：")
                appendLine("  ⇒ 那一档 `Card.onLongPress` 已经是 null（手势归 host），")
                appendLine("    语义长按也 null ⇒ **读屏用户彻底没有长按入口**。")
                appendLine("  用户判据：接拖放时**语义入口必须保留**（触摸归 host，语义归读屏）。")
            },
            hostValue == "null",
        )

        // ── 3. 锚点必须传下去（与触摸路径同源）
        assertTrue(
            buildString {
                appendLine("⚠️ 语义块调用的是 `onSemanticLongClick()`（无锚点）：")
                appendLine("  ⇒ 悬窗拿不到「那一刻的行矩形」⇒ 不是「从那一行长出来」的，")
                appendLine("    而是退回默认位置。必须传 `rowBoundsProvider()`，与触摸路径同源。")
            },
            Regex("""onSemanticLongClick\s*\(\s*rowBoundsProvider\s*\(\s*\)\s*\)""").containsMatchIn(src),
        )
    }

    /**
     * **语义长按节点必须自己持有 `onLongClick`（`mergeDescendants = true`）**。
     *
     * ## 它守的真实缺陷（0.1.28 t49，accept-028 instrumentation 实测）
     *
     * ```
     * 节点 actions = 64('null'), 32('打开文件操作菜单')   ← 标签可见、longClickable = true
     * performAction(ACTION_LONG_CLICK) = **false**        ← 3/3 一致
     * before = NO_MENU   after = NO_MENU                  ← 菜单没弹
     * ```
     * 对照：同一探针对顶栏按钮 `ACTION_LONG_CLICK` = **true**；对本行 `ACTION_CLICK` 正常
     * ⇒ 派发链路没问题，问题在**语义归属**。
     *
     * ## 根因（Compose 字节码实证）
     *
     * `AndroidComposeViewAccessibilityDelegateCompat.performActionHelper`：
     * ```java
     * case ACTION_LONG_CLICK:   // 32
     *     node.getUnmergedConfig().getOrNull(SemanticsActions.OnLongClick)   // ← **Unmerged**
     * ```
     * 而 `AccessibilityNodeInfo` 里那个 `actions=32(...)` 来自**合并后**的 config。
     *
     * ⇒ 当 miuix `Card` 内部的 `combinedClickable`（`shouldMergeDescendantSemantics = true`）
     *   成为**合并边界**时：我们的 `onLongClick` 只进了 merged config，
     *   没进该边界节点的 unmerged config ⇒ `performAction` 读不到 ⇒ **返回 false**。
     * ⇒ **"动作看得见、按了没反应"** —— 比没有入口更糟（读屏会播报动作，执行却无任何反馈）。
     *
     * ## 为什么 `mergeDescendants = true` 是正解
     *
     * 置 true 后**我们这个节点自己成为合并边界** ⇒ 我们的 `onLongClick` 必然出现在
     * 它自己的 unmerged config 里 ⇒ `performAction` 一定读得到。
     * **⇒ 与"我们的语义在 Card 内部还是外部"无关，因为不再依赖别人的边界节点代持动作。**
     *
     * ## ⚠️ 为什么只能源码级守（本项目没有 Compose UI 测试设施）
     *
     * `performAction` 是 **Android 侧** `AccessibilityNodeInfo` 的派发路径，
     * 需要真实 Compose 树 + Android 框架：
     * - `androidTestImplementation` **零依赖**（`app/build.gradle.kts` 只有 `testImplementation(junit)`）
     * - 离线缓存里**没有** `robolectric` / `ui-test-junit4` / `espresso`
     * - 本项目无 `app/src/androidTest` 目录
     *
     * ⇒ **行为级只能实机验**（accept-028 的 instrumentation 探针即是）。
     *   本条是**源码级代理判据**：钉住"我们的节点必须是合并边界"这个**充要前提**。
     *   它不是等价物 —— 但它能挡住"改回默认 false"这个**唯一的回归方向**。
     */
    @Test
    fun `the semantic long click must own its merged node`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserPane.kt"))

        // 1. 我们的 semantics 必须显式声明 mergeDescendants = true
        assertTrue(
            buildString {
                appendLine("⚠️ `semantics(` 没有显式 `mergeDescendants = true`：")
                appendLine()
                appendLine("  Compose 的 `performActionHelper(ACTION_LONG_CLICK)` 读的是")
                appendLine("  **`node.getUnmergedConfig()`**，而 `AccessibilityNodeInfo` 里那个")
                appendLine("  `actions=32('打开文件操作菜单')` 来自**合并后**的 config。")
                appendLine()
                appendLine("  ⇒ 若我们的 semantics 不是合并边界，动作只会进 merged config")
                appendLine("  ⇒ `performAction` 读不到 ⇒ **返回 false**")
                appendLine("  ⇒ 实测症状：「读屏听到有长按动作，双击执行却什么都不发生」。")
                appendLine()
                appendLine("  修法：`Modifier.semantics(mergeDescendants = true) { onLongClick(...) }`")
                appendLine("  —— 让本节点自己成为合并边界，动作必然出现在自己的 unmerged config 里。")
            },
            Regex("""semantics\s*\(\s*mergeDescendants\s*=\s*true\s*\)""").containsMatchIn(src),
        )

        // 2. 不许写成 mergeDescendants = false（那是"看起来写了参数、实际没生效"）
        assertFalse(
            "⚠️ `semantics(mergeDescendants = false)` —— 那是默认值，等于没设。" +
                "会重新引入「动作看得见、按了没反应」（t49 实测 performAction=false）。",
            Regex("""semantics\s*\(\s*mergeDescendants\s*=\s*false\s*\)""").containsMatchIn(src),
        )

        // 3. onLongClick 必须与 mergeDescendants 在**同一个** semantics 块里
        //    （分开两次 .semantics{} 的话，合并边界是另一个节点 ⇒ 同样失效）
        //
        // ⚠️ 这里必须**大括号配对**取块，不能用"往后 800 字符"的窗口：
        //    我第一版就是窗口版，实测对
        //    `.semantics(mergeDescendants = true) { }.semantics { onLongClick(...) }`
        //    这种**拆成两块**的写法**照样绿** —— 窗口把第二块的内容也扫进来了。
        //    ⇒ 守门的"范围"错，与闸④ 漏检尾部是同一类错误（判据没覆盖到该覆盖的地方）。
        val marker = Regex("""semantics\s*\(\s*mergeDescendants\s*=\s*true\s*\)\s*\{""")
            .find(src)
        assertTrue("找不到 `semantics(mergeDescendants = true) {` 块", marker != null)

        val open = src.indexOf('{', marker!!.range.first)
        var depth = 0
        var close = -1
        for (i in open until src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) { close = i; break } }
            }
        }
        assertTrue("`semantics(mergeDescendants = true) {` 的大括号不配对", close > open)
        val body = src.substring(open + 1, close)

        assertTrue(
            buildString {
                appendLine("⚠️ `mergeDescendants = true` 的那个 semantics 块里没有 `onLongClick(`：")
                appendLine()
                appendLine("  两者必须**在同一个块里**。若写成")
                appendLine("    `.semantics(mergeDescendants = true) { }.semantics { onLongClick(...) }`")
                appendLine("  那么合并边界是**前一个**节点，`onLongClick` 落在**后一个**节点上")
                appendLine("  ⇒ `performAction` 读边界节点的 unmerged config 时依然读不到")
                appendLine("  ⇒ **动作看得见、按了没反应**（t49 实测 performAction=false）。")
            },
            body.contains("onLongClick("),
        )
    }
    /**
     * **`pointerInput` 必须有外层循环包住 `awaitPointerEventScope`**（0.1.32 t57）。
     *
     * ## 它守的缺陷（用户原话）
     *
     * > 「长按弹出面板点空白关闭后再怎么长按或拖动都无反应」
     *
     * ## 根因（不是标志残留，是协程被终止）
     *
     * ```
     * awaitPointerEventScope 是 pointerInput lambda 的**全部内容**
     * 而 500ms 超时分支里有 `return@awaitPointerEventScope`
     * ⇒ 它退出的是**整个 scope**，不是"这一轮 while"
     * ⇒ `while (true)` 在 scope 里面 ⇒ 一起退出 ⇒ **整个 pointerInput 协程结束**
     * ⇒ Compose 不会自动重启（key 未变）⇒ 之后所有手势都收不到
     * ```
     *
     * ## 为什么判据①~⑤ 没抓到
     *
     * 它们**都只测第一次手势**。第一次长按是好的，短按走 `Early.Up` 不 return 也正常。
     * ⇒ 缺少「**连续多次手势**」这条判据 —— 而重复操作才是用户的真实使用方式。
     */
    @Test
    fun `the pointer input restarts its scope instead of dying`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))

        // 断言：`while (true) {` 后紧跟 `awaitPointerEventScope {`（允许中间有注释）
        assertTrue(
            buildString {
                appendLine("⚠️ `pointerInput` 里没有**外层循环**包住 `awaitPointerEventScope`：")
                appendLine("  ⇒ 500ms 超时分支的 `return@awaitPointerEventScope` 会退出整个 scope")
                appendLine("  ⇒ `while (true)` 在 scope 里 ⇒ 一起退出 ⇒ **整个手势协程结束**")
                appendLine("  ⇒ Compose 不会自动重启（key 未变）⇒ 之后**所有手势都无反应**")
                appendLine()
                appendLine("  修法：在 `awaitPointerEventScope {` 外面套一层 `while (true) { … }`")
                appendLine("  ⇒ `return@awaitPointerEventScope` 的语义变成「结束本轮 scope」，外层重新进入")
            },
            Regex("""while\s*\(\s*true\s*\)\s*\{\s*awaitPointerEventScope\s*\{""")
                .containsMatchIn(src),
        )
    }

    /**
     * **`beginGesture()` 必须在 `hitTest()` 之前**（0.1.32 t57）。
     *
     * ## 为什么位置重要
     *
     * ```kotlin
     * // ❌ 改前（0.1.31）
     * val hit = dragHost.hitTest(downPx) ?: continue   // 若这里 continue
     * dragHost.beginGesture()                          // ⇒ 永远不执行
     * ```
     * ⇒ `hitTest` 返回 null 时 `beginGesture()` 不执行 ⇒ 上一次的接管标志**永久残留**。
     *
     * ## 为什么"移到前面"是语义正确的
     *
     * 无论这次 DOWN 有没有命中某一行，**它都是一次新手势的开始**
     * ⇒ 上一次的接管标志必须清。没命中的手势本来就该当普通点击，更不该被旧标志吞掉。
     *
     * ## ⚠️ 这条守门的发现过程
     *
     * 我先写了源码级守门（外层 while），然后做反例 B（把 beginGesture 移回 hitTest 之后）
     * ⇒ **测试仍然绿** ⇒ 说明这个位置改动**没有任何守门覆盖** ⇒ 才补了这一条。
     * ⇒ 教训：反例验证不只验证"守门有效"，还能**发现"没被守门覆盖的改动"**。
     */
    @Test
    fun `the gesture reset runs before hit testing`() {
        val src = sanitize(source("com/cufiles/ui/browser/BrowserScreen.kt"))

        val beginIdx = src.indexOf("dragHost.beginGesture()")
        val hitIdx = src.indexOf("dragHost.hitTest(downPx)")
        assertTrue("找不到 `dragHost.beginGesture()` 调用", beginIdx >= 0)
        assertTrue("找不到 `dragHost.hitTest(downPx)` 调用", hitIdx >= 0)

        assertTrue(
            buildString {
                appendLine("⚠️ `beginGesture()` 在 `hitTest()` **之后**（begin=$beginIdx, hit=$hitIdx）：")
                appendLine("  ⇒ `hitTest` 返回 null 时会 `continue` ⇒ `beginGesture()` 永不执行")
                appendLine("  ⇒ 上一次的「长按接管」标志**永久残留**")
                appendLine("  ⇒ 用户点空白关闭面板后再长按/拖动可能被误判为「已接管」")
                appendLine()
                appendLine("  修法：把 `dragHost.beginGesture()` 移到 `val hit = dragHost.hitTest(...)` 之前。")
            },
            beginIdx < hitIdx,
        )
    }

}
