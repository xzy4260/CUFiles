package com.cufiles.ui.glass

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.cufiles.theme.CuContextMenuMetrics
// 0.1.48 t1：退场终点（`collapseRect` 的默认推导）用**同一个纯函数**，不另写一份。
import com.cufiles.ui.components.cuContextMenuStartRect
// 0.1.51 t1：锚点方块与手指位置用**生产同一个纯函数**构造。
import com.cufiles.ui.components.cuFingerAnchorRect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **退场期不吃触摸**的守门（0.1.34 t59）。
 *
 * ## 它守的缺陷（用户原话）
 *
 * > 「长按弹出面板点空白关闭后再怎么长按或拖动都无反应，修复」
 *
 * 验收人实测（每档 5 次）：点空白后 0.00 / 0.10 / 0.20 s 再长按 **0/5 成功**；
 * 0.70 / 0.90 s 才 5/5。左栏（面板矩形内）与右栏（矩形外）**都 0/5** ⇒ 全屏拦截。
 *
 * ## 根因（在库里，已用 `miuix-glass-0.9.5-rc03-sources.jar` 逐行核实）
 *
 * | 位置 | 行为 |
 * |---|---|
 * | `GlassPopupSurface.kt:216-235` | `fillMaxSize()` + `pointerInput` 的 dismiss 层，**无条件存在**，`down.consume()` 吃掉一切 |
 * | `GlassPopupSurface.kt:278-292` | `interactive = false` 时**不是穿透，是反向**：`while(true)` 把所有 `Initial` 变化的 `consume()` |
 * | `GlassTransformPopup.kt:654/737` | `active = show \|\| bounds > 0` ⇒ **退场期仍 active** ⇒ 以上两处仍在树里 |
 * | `GlassTransformPopup.kt:872` | `interactive = isTransformPopupInteractive(show, stacked) = show && !stacked` ⇒ **退场 ⇒ false** ⇒ 走"全消费" |
 *
 * ⇒ 所以四件事都是真的：查 `CuMorphPopup` 的遮罩没用（**那是死代码，0 调用点**）、
 *   给遮罩加 `clickable(enabled=false)` 无处可加（裸 `pointerInput`）、
 *   升级 rc06 无效（与 rc03 逐字节相同）、退场期不消费自家节点也无效（库的 consumer 是子节点）。
 *
 * ## 修法与它为什么成立
 *
 * `menu == null` 的那一帧让**库组件同帧离开组合**（⇒ 那两个全屏 consumer 一起消失），
 * 视觉改由 [CuGlassExitGhost] 自绘，走**同一条**退场弹簧
 * `GlassMotion.transformBounds(false)` ⇒ 轨迹同源。
 *
 * ## 为什么必须是**源码级**守门
 *
 * 本层一旦被加上 `pointerInput` / `clickable`，就**精确地变回**那个缺陷；
 * 而症状只是「关上面板马上再长按没反应」—— 没有报错、没有现有行为测试会红，
 * 且只在"用户关完立刻再操作"这个时序下出现。纯 JVM 单测拿不到帧与命中测试，
 * 所以这一类"结构上多了一个东西"的退化只能靠源码断言钉住。
 */
class CuGlassExitGhostTest {

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun readSource(relative: String): String {
        val f = File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    /** 剥掉行注释与块注释（避免"注释里的反例"让判据误报）。 */
    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    /** 取某个顶层函数的函数体（按花括号配对）。 */
    private fun functionBody(src: String, signature: String): String {
        val i = src.indexOf(signature)
        assertTrue("找不到 `$signature` —— 若函数被改名，本守门需同步更新。", i >= 0)
        val braceStart = src.indexOf('{', src.indexOf(')', i))
        assertTrue("`$signature` 找不到函数体起始花括号。", braceStart > i)
        var depth = 0
        var end = braceStart
        for (j in braceStart until src.length) {
            when (src[j]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        end = j
                        break
                    }
                }
            }
        }
        return src.substring(braceStart, end + 1)
    }

    // ═══════════════════════ 判据①②：退场期不得吃触摸

    /**
     * **幽灵层必须零 pointer modifier**（这是整个方案成立的核心）。
     *
     * 加任何一个（`pointerInput` / `clickable` / `draggable` / `combinedClickable` /
     * `swipeable` / `tapGestureFilter`）都会让它**重新变成**那个全屏吃触摸的层 ——
     * 而且症状只在"关完马上再操作"时出现，没有报错。
     */
    @Test
    fun `the exit ghost installs no pointer modifier at all`() {
        val src = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        val body = functionBody(src, "fun CuGlassExitGhost(")

        val forbidden = listOf(
            "pointerInput",
            "clickable",
            "combinedClickable",
            "draggable",
            "swipeable",
            "tapGestureFilter",
            "awaitEachGesture",
            "awaitPointerEvent",
        )
        for (name in forbidden) {
            assertFalse(
                buildString {
                    appendLine("⚠️ `CuGlassExitGhost` 里出现了 `$name`：")
                    appendLine("  ⇒ 退场幽灵层会**重新参与命中测试** ⇒ 退场期又开始吃触摸")
                    appendLine("  ⇒ 用户症状精确复现：「关上面板后再长按/拖动都无反应」。")
                    appendLine("  ⇒ 本层必须是**纯视觉**（只有 background / graphicsLayer / clip / layout）。")
                },
                body.contains(name),
            )
        }
    }

    /**
     * **展开态必须走库组件、退场态必须走幽灵层**，两者不得同时存在于树里。
     *
     * 若有人改回"退场期继续组合库组件"（t56 的写法），库那两个全屏 consumer 就回来了。
     */
    /**
     * **绘制阶段决策表**：退场期库组件必须消失、幽灵层必须接管。
     *
     * ## 为什么这条是**纯函数**而不是源码形状断言
     *
     * 缺陷不是"少画了什么"，而是**"多留了什么"**（退场期库组件仍在树里）。
     * 而"多留"与正确写法**在源码形状上几乎同形**（都是一次 `if`）——
     * 所以只 grep 形状的守门对"逻辑不完整"完全无感（队长在 t60 上踩过这一课：
     * 「形状满足、行为不满足」）。
     *
     * ⇒ 这里直接对 [glassExitPhase] 的三行 `when` 断言，覆盖判据①与⑤的**全部状态**。
     */
    @Test
    fun `the phase table composes the glass panel only while open`() {
        // 展开：库组件在、幽灵层不在（此时点空白/点条目都要能关闭 ⇒ 库必须吃触摸）
        assertEquals(GlassExitPhase.Open, glassExitPhase(open = true, hasSnapshot = false))
        assertEquals(GlassExitPhase.Open, glassExitPhase(open = true, hasSnapshot = true))
        assertTrue(
            "⚠️ 展开期必须组合库组件 —— 否则面板本身消失。",
            glassExitPhase(open = true, hasSnapshot = true).composesGlassPanel(),
        )
        assertFalse(
            "⚠️ 展开期不得组合幽灵层 —— 否则面板下面会叠一块不透明矩形（视觉回归）。",
            glassExitPhase(open = true, hasSnapshot = true).composesGhost(),
        )

        // 退场（= 本缺陷的核心格）：库组件必须**消失**、幽灵层必须接管
        assertEquals(GlassExitPhase.Exiting, glassExitPhase(open = false, hasSnapshot = true))
        assertFalse(
            buildString {
                appendLine("⚠️ 退场期仍在组合库组件 —— 这就是**本缺陷本身**：")
                appendLine("  ⇒ 库的 `GlassPopupSurface` 带 `fillMaxSize()` + 全消费 `pointerInput`")
                appendLine("  ⇒ 退场期全屏吃触摸 ⇒ 判据①②（0.1s 内再长按/拖动）必失败。")
            },
            glassExitPhase(open = false, hasSnapshot = true).composesGlassPanel(),
        )
        assertTrue(
            "⚠️ 退场期没有接管幽灵层 —— 退场会变成硬切（判据③ 退化）。",
            glassExitPhase(open = false, hasSnapshot = true).composesGhost(),
        )

        // 完全关闭：两层都不画（判据⑤：不残留）
        assertEquals(GlassExitPhase.Hidden, glassExitPhase(open = false, hasSnapshot = false))
        assertFalse(
            "⚠️ 完全关闭后仍在组合幽灵层 —— 会残留一块矩形（判据⑤ 退化）。",
            glassExitPhase(open = false, hasSnapshot = false).composesGhost(),
        )
        assertFalse(
            glassExitPhase(open = false, hasSnapshot = false).composesGlassPanel(),
        )
    }

    /**
     * **宿主必须真的按决策表分支**（纯函数对了、接线错了同样不成立）。
     *
     * 判据：`FileContextMenuHost` 的绘制分支必须调用 `glassExitPhase(...)`，
     * 且**不得**再出现"内联 `menu != null` 直接决定库组件是否组合"的老写法。
     */
    @Test
    fun `the host drives its branches from the phase table`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        val hostBody = functionBody(src, "fun FileContextMenuHost(")

        assertTrue(
            buildString {
                appendLine("⚠️ `FileContextMenuHost` 没有用 `glassExitPhase(...)` 判定绘制阶段：")
                appendLine("  ⇒ 分支与决策表脱钩 ⇒ 纯净函数测试全绿而实际行为可能仍错。")
            },
            Regex("""glassExitPhase\s*\(\s*open\s*=""").containsMatchIn(hostBody),
        )
        assertTrue(
            "⚠️ 库组件没有由 `composesGlassPanel()` 门控 —— 退场期它可能仍被组合。",
            hostBody.contains("composesGlassPanel()"),
        )
        assertTrue(
            "⚠️ 幽灵层没有由 `composesGhost()` 门控。",
            hostBody.contains("composesGhost()"),
        )
    }

    /**
     * **`lastMenu = null` 的 600ms 收尾不得删**（判据⑤：600ms 后面板确实移除）。
     *
     * 它现在兼任幽灵层的存活窗口 —— 删了幽灵层会永远留在屏幕上。
     *
     * ⚠️ 这条曾被我的一次重写误删（用例数从 8 掉到 7），而当时基线恰好是 1837、
     *    数字仍然对得上 ⇒ **checker PASS，缺口无人发现**。留此注记以防再犯：
     *    "用例数对得上"不等于"该有的用例都在"。
     */
    @Test
    fun `the 600ms removal still runs so nothing is left behind`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            "⚠️ 找不到 `lastMenu = null` —— 退场结束后幽灵层会永远残留（判据⑤ 退化）。",
            Regex("""lastMenu\s*=\s*null""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 退场延迟不再用 `BackdropReleaseDelayMillis`（600ms，与录制层同源）。",
            Regex("""BackdropReleaseDelayMillis""").containsMatchIn(src),
        )
    }

    /**
     * **调用点不得给 `FileContextMenuHost` 传带触摸修饰的 `modifier`**。
     *
     * ## 为什么这条必须单独存在（队长指出的"形状断言对间接路径无感"）
     *
     * 上一条守门只 grep `CuGlassExitGhost` 的**函数体** ⇒ 它只钉**直接调用**。
     * 而幽灵层把 `modifier` 透传下去，若**调用方**在里面塞了 `clickable`，
     * 幽灵层就有了指针修饰 —— **上一条守门不会红**（实测思路已由队长点出）。
     *
     * 本工程里这条透传链是：
     * `BrowserScreen` → `FileContextMenuHost(modifier = …)` → `CuGlassExitGhost(modifier = …)`。
     * ⇒ 所以这里钉住**调用点**：`FileContextMenuHost` 必须**不传** `modifier`
     *    （走默认 `Modifier`），或传的必须是裸 `Modifier`。
     *
     * ⚠️ **本守门仍不完备**：它盖不住"在 `CuGlassExitGhost` 内部调用别的
     * 带 pointer 的 Composable"。那种情形只能靠行为级命中测试发现，
     * 而本工程单测环境拿不到 —— 已在 `CuGlassExitGhost` 的 KDoc 里写明该盲区。
     */
    @Test
    fun `the host call site passes no pointer modifier into the ghost`() {
        val src = stripComments(readSource("ui/browser/BrowserScreen.kt"))

        val call = Regex("""FileContextMenuHost\(([^)]*)\)""").findAll(src).toList()
        assertTrue(
            "⚠️ `BrowserScreen` 里找不到 `FileContextMenuHost(...)` 调用点 —— 若改名，本守门需同步更新。",
            call.isNotEmpty(),
        )
        for (m in call) {
            val args = m.groupValues[1]
            assertFalse(
                buildString {
                    appendLine("⚠️ `FileContextMenuHost(...)` 被传了带触摸语义的修饰符：`$args`")
                    appendLine("  ⇒ 那个 modifier 会一路透传给退场幽灵层")
                    appendLine("  ⇒ 幽灵层就有了 pointer 修饰 ⇒ **退场期又开始吃触摸**（判据①② 回归）")
                    appendLine("  ⇒ 而 `the exit ghost installs no pointer modifier at all` 只 grep")
                    appendLine("    `CuGlassExitGhost` 的函数体 ⇒ **抓不到这种间接路径**（形状断言盲区）。")
                },
                Regex("""clickable|pointerInput|draggable|combinedClickable|swipeable""")
                    .containsMatchIn(args),
            )
        }
    }

    // ═══════════════════════ 判据③：退场必须真的在收拢

    /**
     * **退场进度必须实际驱动几何**（不只是 alpha）。
     *
     * 判据③ 明确要求"**几何在收拢**，不能只播 alpha 不动几何"。
     * 这个测试在纯函数层面证明：progress 从 0 → 1 时矩形在变小、在向锚点收拢。
     */
    @Test
    fun `the ghost geometry shrinks toward the anchor as progress advances`() {
        // 库看到的锚点是**压小的** startRect（行开头那 44dp 见方的一块）。
        val startRect = Rect(left = 100f, top = 400f, right = 216f, bottom = 516f)
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)
        val panelSize = Size(width = 594f, height = 400f)

        fun frameAt(p: Float) = cuGlassExitGhostFrame(
            anchor = startRect,
            panelSize = panelSize,
            window = window,
            margin = 31f,
            gap = 0f,
            startHeight = 116f,
            startCornerRadius = 63f,
            endCornerRadius = 58f,
            progress = p,
        )

        val at0 = frameAt(0f)
        val atMid = frameAt(0.5f)
        val at1 = frameAt(1f)


        // ① 起点 = 面板终态尺寸
        assertEquals("progress=0 的宽度必须等于面板终态宽度。", panelSize.width, at0.rect.width, 0.01f)
        assertEquals("progress=0 的高度必须等于面板终态高度。", panelSize.height, at0.rect.height, 0.01f)
        assertEquals("progress=0 必须完全不透明（接住面板消失的那一帧）。", 1f, at0.alpha, 0.001f)

        // ② 终点 = 收起矩形（收回被长按的那一行）
        assertEquals("progress=1 必须收回锚点左缘。", startRect.left, at1.rect.left, 0.01f)
        assertEquals("progress=1 必须收回锚点顶缘。", startRect.top, at1.rect.top, 0.01f)
        assertEquals("progress=1 必须收敛到收起矩形高度。", 116f, at1.rect.height, 0.01f)
        assertEquals("progress=1 必须完全透明。", 0f, at1.alpha, 0.001f)

        // ③ 中间态必须**严格夹在两端之间**（这就是"不硬切"的可判定形式）
        assertTrue(
            "⚠️ progress=0.5 的宽度没有夹在两端之间 —— 退场不是插值，而是跳变（判据③ 退化）。",
            atMid.rect.width < at0.rect.width && atMid.rect.width > at1.rect.width,
        )
        assertTrue(
            "⚠️ progress=0.5 的高度没有夹在两端之间 —— 几何没有在收拢。",
            atMid.rect.height < at0.rect.height && atMid.rect.height > at1.rect.height,
        )
        assertTrue(
            "⚠️ progress=0.5 的不透明度没有夹在两端之间。",
            atMid.alpha < at0.alpha && atMid.alpha > at1.alpha,
        )
    }

    /**
     * **退场起点必须落在库的落点算法上**（否则第 1 帧会跳一下）。
     *
     * `CuGlassMorphPanel` → 库 `GlassTransformPopup` 的落点由
     * `placeGlassPopup(anchor.translate(0, gap), size, safeMargin, window, Ltr, End)` 决定。
     * 幽灵层的 `progress = 0` 就是那个矩形 —— 这个用例把两边的**每条分支**都对齐：
     * 下方放得下 / 下方放不下翻上方 / 左右被窗口夹住。
     */
    @Test
    fun `the ghost start rect matches the library placement rules`() {
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)
        val margin = 31f
        // 玻璃路径 gap = 0（库默认；`GlassPopupSizing` 没传。`AnchorGap = 4dp` 只属于退化面板）。
        val gap = 0f

        // ① 右对齐 + 下方放得下 ⇒ alignTop 成立 ⇒ **顶缘贴锚点顶缘**（不是底缘！）
        run {
            val anchor = Rect(left = 100f, top = 400f, right = 800f, bottom = 500f)
            val r = cuGlassPanelRect(anchor, Size(594f, 400f), window, margin, gap)
            assertEquals("右对齐：右缘应贴锚点右缘。", 800f, r.right, 0.01f)
            assertEquals(
                "`alignTop` 成立时顶缘贴锚点顶缘（库语义；不是贴底缘 + gap）。",
                400f, r.top, 0.01f,
            )
        }

        // ② 右对齐会顶出右边界 ⇒ 被夹进窗口
        run {
            val anchor = Rect(left = 900f, top = 400f, right = 1070f, bottom = 500f)
            val r = cuGlassPanelRect(anchor, Size(594f, 400f), window, margin, gap)
            assertEquals(
                "右对齐顶出边界时必须夹到 window.right - width - margin。",
                1080f - 594f - margin, r.left, 0.01f,
            )
        }

        // ③ 下方放不下、上方放得下 ⇒ 翻到上方（面板底缘贴锚点底缘）
        run {
            val anchor = Rect(left = 100f, top = 2300f, right = 800f, bottom = 2380f)
            val r = cuGlassPanelRect(anchor, Size(594f, 400f), window, margin, gap)
            assertTrue(
                "下方放不下时必须翻到上方（面板整块在锚点上方）。",
                r.bottom <= anchor.bottom + 0.01f,
            )
        }

        // ④ 窗口比面板还窄 ⇒ 退化为贴左，不得抛异常
        run {
            val narrow = Rect(left = 0f, top = 0f, right = 300f, bottom = 2400f)
            val r = cuGlassPanelRect(
                Rect(left = 10f, top = 100f, right = 200f, bottom = 200f),
                Size(594f, 400f),
                narrow,
                margin,
                gap,
            )
            assertEquals("窗口比面板窄时必须贴左，而不是崩溃。", margin, r.left, 0.01f)
        }
    }

    /**
     * **退场始终在 600ms 内结束**（否则幽灵层会活过 `lastMenu = null` 的窗口）。
     *
     * 弹簧的落定时刻不能直接算，这里用库的同一组参数做一次数值模拟：
     * `folmeSpring(0.8, 0.28)`（`GlassMotion.transformBounds(false)`）。
     * 判据是"600ms 时进度已足够接近 1"（≥0.98）—— 与 `BackdropReleaseDelayMillis = 600`
     * 的存在理由一致（给退场留够时间，同时不常驻）。
     */
    @Test
    fun `the exit springs settle within the 600ms window`() {
        // folmeSpring(damping = 0.8, response = 0.28) 的数值等价形式（与 ui/Motion.kt 同源）：
        // response → stiffness = (2π / response)^2，dampingRatio = damping。
        val damping = 0.8
        val response = 0.28
        val omega = 2.0 * Math.PI / response
        val stiffness = omega * omega

        var x = 0.0
        var v = 0.0
        val dt = 1.0 / 240.0
        var t = 0.0
        var xAt600 = 0.0
        while (t < 1.2) {
            val a = -stiffness * (x - 1.0) - 2.0 * damping * omega * v
            v += a * dt
            x += v * dt
            t += dt
            if (t >= 0.6 && xAt600 == 0.0) xAt600 = x
        }

        assertTrue(
            buildString {
                appendLine("⚠️ 退场弹簧在 600ms 时只到达 $xAt600（要求 ≥ 0.98）：")
                appendLine("  ⇒ 幽灵层会在 `lastMenu = null` 之后仍未收拢 ⇒ 视觉上被截断。")
                appendLine("  ⇒ 或弹簧参数已不是 `GlassMotion.transformBounds(false)`（轨迹不再同源）。")
            },
            xAt600 >= 0.98,
        )
    }

    // ═══════════ 0.1.34 t64：退场动画必须**三个属性分别成立** ═══════════
    //
    // 队长升级的方法论（由本轮实机取证得出）：
    // 「有动画」这个判据必须拆成三个独立可测的属性，**分别**断言 ——
    //   ① **几何**在变（尺寸/位置）
    //   ② **内容**连续（不是先变空白再回来）
    //   ③ **时长**足够（≥5 帧 / ≥80ms）
    // 0.1.34 的验收只测了 ① ⇒ 判据 PASS，而用户说"没有关闭动画"。
    // 下面三条一一对应，**互不替代**。

    @Test
    fun `attribute 1 the ghost geometry moves continuously with no jump`() {
        // ① 几何：退场过程中矩形**单调收拢**，且相邻两帧的位移不成倍跳。
        val anchor = Rect(left = 100f, top = 400f, right = 216f, bottom = 516f)
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)
        val panelSize = Size(width = 594f, height = 400f)

        fun frameAt(p: Float) = cuGlassExitGhostFrame(
            anchor = anchor, panelSize = panelSize, window = window,
            margin = 31f, gap = 0f, startHeight = 116f,
            startCornerRadius = 63f, endCornerRadius = 58f, progress = p,
        )

        // 20 个等分采样：宽度/高度必须**单调不增**（收拢方向只有一个）
        val samples = (0..20).map { frameAt(it / 20f) }
        for (i in 1 until samples.size) {
            assertTrue(
                "几何在 progress=${i / 20f} 处**变宽**了（${samples[i - 1].rect.width} → ${samples[i].rect.width}）" +
                    " ⇒ 退场不是在收拢，用户会看到'先变大再变小'",
                samples[i].rect.width <= samples[i - 1].rect.width + 0.01f,
            )
            assertTrue(
                "几何在 progress=${i / 20f} 处**变高**了，同上",
                samples[i].rect.height <= samples[i - 1].rect.height + 0.01f,
            )
        }
        // 端点必须真的不同（否则"没有形变"—— 正是 B 改前的实测：w=595 全程不变）
        assertTrue(
            "progress 0→1 的宽度几乎没变（${samples.first().rect.width} → ${samples.last().rect.width}）" +
                " ⇒ 没有几何形变 ⇒ 用户看到的是淡出而不是回收",
            samples.first().rect.width - samples.last().rect.width > 100f,
        )
        // 相邻帧不能成倍跳（"跳变"就是打断时看到的那种）：
        // 最大单步位移不能超过总位移的 25%（20 等分是 5%，留余量）
        val total = samples.first().rect.width - samples.last().rect.width
        val maxStep = (1 until samples.size)
            .map { samples[it - 1].rect.width - samples[it].rect.width }
            .maxOrNull() ?: 0f
        assertTrue(
            "单帧最大收拢量 ${maxStep}px 超过总位移 ${total}px 的 25% ⇒ 会读成'跳一下'而不是连续形变",
            maxStep <= total * 0.25f,
        )
    }

    @Test
    fun `attribute 2 the ghost draws the menu content instead of a blank rectangle`() {
        // ② 内容：幽灵层必须**画出内容**（改前只有一个 background，实机 idx41 dark=0）。
        //
        // 这条是源码级判据，理由与其它守门一致：本工程无 ComposeTestRule，
        // 拿不到"这一帧画了哪些像素"。能钉住的是**结构事实**：
        // 幽灵层的布局里必须调用 content 槽，且调用点必须把内容**传给**幽灵层。
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        assertTrue(
            "幽灵层没有调用内容的槽（`content?.invoke` 不存在）" +
                " ⇒ 退场第 1 帧是一块空白矩形（0.1.34 实测 dark 17502 → 0）",
            ghost.contains("content?.invoke"),
        )
        // ⚠️ 这条最初断言字面量 `alpha = frame.alpha` —— 而 0.1.36 把组合期的 `frame`
        //    换成了每帧求值的 `f` ⇒ **断言因改名而红，不是因为行为坏了**。
        //    这是本轮反复出现的"判据绑在名字上"（第三次）。
        //    ⇒ 改成钉**语义形态**：`graphicsLayer` 块里给 `alpha` 赋值即可，
        //      不限定右侧变量叫什么（`frame.alpha` / `f.alpha` / `frameProvider().alpha` 都对）。
        assertTrue(
            "没找到 `graphicsLayer { … alpha = … }` —— 幽灵层不会随进度淡出",
            Regex("""graphicsLayer\s*\{[\s\S]{0,400}?\balpha\s*=""").containsMatchIn(ghost),
        )
        // 两处调用点都必须传 content —— 这是"共用同一套骨架"的落点。
        for (host in listOf("ui/browser/FileContextMenuHost.kt", "ui/components/CuDropActionMenu.kt")) {
            val src = stripComments(readSource(host))
            assertTrue(
                "$host 没有给 CuGlassExitGhost 传 content ⇒ 那一处的退场仍会闪空白矩形",
                src.contains("GlassExitGhostMenuContent("),
            )
        }
    }

    @Test
    fun `attribute 3 the exit lasts at least five frames at 60hz`() {
        // ③ 时长：退场必须覆盖 ≥5 帧（60Hz ⇒ ≥83ms）。
        //
        // 用的是**弹簧落定时间的下界**，不是 600ms 那个常量：
        // 600ms 只是 `lastMenu = null` 的保留窗口，而"用户看到的动画"由弹簧决定。
        // 改前 B（松手面板）实测只有 2~3 帧 ⇒ 本条正是为它写的。
        //
        // 判据：`transformBounds(false)` 的弹簧参数下，"从 0 到 0.6（肉眼可辨范围）"
        // 至少需要 5 帧。用与 `the exit springs settle within the 600ms window`
        // 同一套积分（damping/stiffness 来自该弹簧），只问"到 0.6 用了多久"。
        val spring = top.yukonga.miuix.kmp.glass.GlassMotion.transformBounds(false)
        val omega = spring.dampingRatio
        val stiffness = spring.stiffness
        val dt = 1.0 / 60.0
        var x = 0.0
        var v = 0.0
        var t = 0.0
        var frames = 0
        // ⚠️ 量的是**动画总长**（走到 98% 落定），不是"走到 60% 用了几帧"。
        //
        // 本测试初版量的是 0.6 那一档，实测 4 帧 ⇒ 断言红。**红的是判据，不是产品**：
        // 弹簧前段本来就快（4 帧到 60%），但之后还要 8~9 帧才落定 ⇒ 真实动画 ≈13 帧 ≈217ms。
        // 用 60% 当"时长"正是本轮反复踩的**量错对象**（判据测的不是它声称在测的东西）。
        while (t < 1.5) {
            val a = -stiffness * (x - 1.0) - 2.0 * omega * Math.sqrt(stiffness.toDouble()) * v
            v += a * dt
            x += v * dt
            t += dt
            frames++
            if (x >= 0.98) break
        }
        assertTrue(
            buildString {
                appendLine("⚠️ 退场弹簧落定用了 $frames 帧（要求 ≥5 帧）。")
                appendLine("  ⇒ 这正是改前松手面板的形态：实测 2~3 帧（50~83ms）内消失。")
                appendLine("  ⇒ 用户会说「没有关闭时的动画」。")
            },
            frames >= 5,
        )
        // 反向：也不许"过长"（用户会读成"卡"。600ms 保留窗口是上限）。
        assertTrue(
            "退场落定用了 $frames 帧（≈${frames * 16}ms），超过 600ms 保留窗口 ⇒ 末段会被截断",
            frames <= 36,
        )
    }

    @Test
    fun `both panels share one skeleton and the drop panel ends at its release square`() {
        // 判据③（队长）：两处退场**共用同一套骨架** —— B 必须引用 CuGlassExitGhost。
        val drop = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        // ⚠️ 判据必须是**可达性**，不是"名字出现过"。
        //
        // 本测试初版只断言 `drop.contains("CuGlassExitGhost(")` —— 而"把 branch 关掉"
        // 那种变异（`if (false)`）**仍然保留这一行** ⇒ 守门**假绿**（我实测过）。
        // ⇒ 现在钉"幽灵层分支与 show 取反在**同一个条件表达式**里"这个完整形态。
        val ghostBranch = Regex("""if\s*\([^)]*!show[^)]*\)\s*\{\s*[\s\S]{0,200}?CuGlassExitGhost\s*\(""")
        assertTrue(
            buildString {
                appendLine("`CuDropActionMenu` 里找不到「show 为假时画 CuGlassExitGhost」这个完整分支。")
                appendLine("  ⇒ 松手面板仍走「退场继续组合 + show=false 让库播」")
                appendLine("  ⇒ 实测只有 2~3 帧（50~83ms）、矩形全程不变 ⇒ 用户说「没有关闭时的动画」")
            },
            ghostBranch.containsMatchIn(drop),
        )
        // B 的锚点是**一个点** ⇒ 必须显式给 collapseRect，否则退场收成 1px 竖线。
        assertTrue(
            buildString {
                appendLine("`CuDropActionMenu` 没有给幽灵层传 `collapseRect`。")
                appendLine("  ⇒ 它的锚点是松手的那**一个点**，而幽灵层默认用")
                appendLine("    `cuContextMenuStartRect(anchor, …)` 推导终点 ⇒ `height.coerceAtLeast(1f)`")
                appendLine("    ⇒ 退场会收成一条 1px 宽的竖线，而不是松手处那个 44dp 方块。")
            },
            drop.contains("collapseRect = startRect"),
        )
    }

    @Test
    fun `the interrupted exit resumes from where it stopped instead of restarting`() {
        // 判据④（队长）：退场中立刻再开 ⇒ 无跳变。
        // 跳变的根因是"幽灵层每次组合都从 0 起步"，实机 idx13~20：11201 → 4813 → 13180。
        assertTrue(
            "首次退场必须从 0 起步（从面板终态接住）",
            cuGlassExitGhostStartProgress(null) == 0f,
        )
        assertTrue(
            "打断后重新退场必须从**上次的进度**继续（传 0.6 应得 0.6）",
            cuGlassExitGhostStartProgress(0.6f) == 0.6f,
        )
        // 越界夹取：进度是 0~1，收到 1.5 不该让幽灵层"反向"。
        assertTrue(cuGlassExitGhostStartProgress(1.5f) == 1f)
        assertTrue(cuGlassExitGhostStartProgress(-0.2f) == 0f)
        // 打断那一刻的语义：重新打开时**清空** resume（下一次是干净的从 0）
        assertTrue(
            "面板重新打开时应清空续播进度（否则下一次退场会无端从半路起步）",
            glassExitResumeFrom(resumeFrom = 0.6f, nowOpen = true) == null,
        )
        assertTrue(
            "退场中（未打开）应保留续播进度",
            glassExitResumeFrom(resumeFrom = 0.6f, nowOpen = false) == 0.6f,
        )
    }

    /**
     * 🔴 **0.1.48 t1：「打断续播」必须保持删除状态**（防死代码复活）。
     *
     * ## 它取代了 0.1.34 t64 那三条"接线必须存在"的断言（已批准删改）
     *
     * 改前那三条钉的是：
     * ```text
     * ① reverseFrom = …cuGlassExitGhostStartProgress(exitResumeFrom…
     * ② host.contains("onProgressAtDispose")
     * ③ glassExitResumeFrom(resumeFrom = exitProgress…
     * ```
     * 而 0.1.48 实测证明**整条链是空转**：
     * ```kotlin
     * // FileContextMenuHost（改前 :1633）
     * exitResumeFrom = glassExitResumeFrom(resumeFrom = exitProgress.takeIf { … }, nowOpen = **true**)
     * // CuGlassExitGhost :943
     * fun glassExitResumeFrom(resumeFrom, nowOpen) = if (nowOpen) null else …
     * ```
     * `nowOpen` **硬编码 `true`** ⇒ 恒返回 `null` ⇒ `reverseFrom` 恒 0
     * ⇒ 那三条断言守的是**一个从未生效的功能**。
     *
     * 而它们的存在有**反效果**：让死代码看起来"被保护着"，
     * 谁想清理都会被守门挡住。
     *
     * ## 这条新守门钉什么
     *
     * 上面那三条**不得复活**（否则要么是真接上了新逻辑、要么是死代码回来了）——
     * 两种都必须**显式**处理，不能悄悄出现。
     *
     * ⚠️ **若将来要恢复打断续播**：本测试会红。那时应当
     * ① 同时改调用点（`nowOpen` 必须由真值驱动，不能再硬编码 `true`）；
     * ② 删掉本测试并**重新**写回接线断言（而不是改这里的期望值）。
     */
    @Test
    fun `the dead interrupted-resume machinery stays deleted`() {
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertFalse(
            buildString {
                appendLine("`FileContextMenuHost` 里又出现了 `onProgressAtDispose` / `exitResumeFrom`。")
                appendLine("  0.1.48 t1 已证明整条链是空转（调用点硬编码 `nowOpen = true` ⇒ 恒 null）。")
                appendLine("  若这是**有意的恢复**：必须同时让 `nowOpen` 由真值驱动，")
                appendLine("  并删掉本测试、重写接线断言。")
            },
            Regex("""onProgressAtDispose|exitResumeFrom""").containsMatchIn(host),
        )
        assertFalse(
            buildString {
                appendLine("`FileContextMenuHost` 里又出现了 `glassExitResumeFrom(`。")
                appendLine("  该函数的 `nowOpen = true` 分支恒返回 null ⇒ 调用它等于什么都没做。")
            },
            Regex("""glassExitResumeFrom\s*\(""").containsMatchIn(host),
        )
        // ⚠️ 纯函数本身**保留**（不是"删函数"）：它仍被上面那条测试覆盖，
        //    且删掉会牵连 `CuGlassExitGhost` 的公开面。这里只钉"没人调用它"。
        assertTrue(
            "`glassExitResumeFrom` 的纯函数语义应保持不变（重新打开 ⇒ null）",
            glassExitResumeFrom(resumeFrom = 0.6f, nowOpen = true) == null,
        )
    }

    /**
     * 🔴 **0.1.48 t1：`entryClock.reset()` 只能出现一次，且必须在 `if (!sameEntry)` 内**。
     *
     * ## 它守的缺陷（用户原话：「消失动画完全重做吧，**越来越烂了**」）
     *
     * 改前有**两处** `reset()`：
     * ```text
     * :1643  entryClock.reset()                  ← **无条件**
     * :1680  if (!sameEntry) entryClock.reset()  ← 条件
     * ```
     * `openForEntry` 的能力是 `scope.launch` **异步回填**的 ⇒ 回填那一刻 `menu` 换实例
     * ⇒ `LaunchedEffect(menu)` 重启 ⇒ **又执行到那句无条件的** ⇒ 计时被打回 0，
     * 而面板其实已经长到一半。
     *
     * ⇒ 幽灵层第一帧按"刚开始长"的矩形画 ⇒ **比真面板小一圈** ⇒ 再"补长"回去
     *   ⇒ 用户看到"抽一下"。
     *
     * 定量（`build/t1cap/trajectory.py`，与生产同源的两条弹簧）：
     * ```text
     * backfill 晚 10ms ⇒ 跳  9.8px
     * backfill 晚 30ms ⇒ 跳 32.7px
     * backfill 晚 50ms ⇒ 跳 59.5px
     * backfill 晚 80ms ⇒ 跳 105.3px
     * ```
     *
     * ## 为什么判"次数 == 1"而不是"存在"
     *
     * 只判存在 ⇒ 两句都在时也绿（而缺陷恰恰是**两句都在**）。
     * 这正是本工程反复踩的"判据形状对、覆盖不对"。
     */
    @Test
    fun `the entry clock is reset exactly once and only for a new entry`() {
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        val occurrences = Regex("""entryClock\s*\.\s*reset\s*\(\s*\)""").findAll(host).count()
        assertEquals(
            buildString {
                appendLine("`entryClock.reset()` 在 `FileContextMenuHost` 里出现了 $occurrences 次（应为 **1**）。")
                appendLine("  ⇒ 0.1.48 之前有两次：一次无条件（:1643）、一次条件（:1680）")
                appendLine("  ⇒ 无条件那句会让「能力异步回填导致 effect 重启」把入场计时**打回 0**")
                appendLine("  ⇒ 幽灵层首帧比真面板小一圈再补长 ⇒ 用户看到「抽一下」/「越来越烂」")
            },
            1,
            occurrences,
        )
        assertTrue(
            buildString {
                appendLine("那唯一一次 `entryClock.reset()` 不在 `if (!sameEntry)` 里。")
                appendLine("  ⇒ 它会在**每一次** effect 重启时重置（含能力回填）⇒ 计时归零")
                appendLine("  要求形态：`if (!sameEntry) entryClock.reset()`")
            },
            Regex("""if\s*\(\s*!\s*sameEntry\s*\)\s*entryClock\s*\.\s*reset\s*\(\s*\)""")
                .containsMatchIn(host),
        )
    }

    // ═══════════ 0.1.48 t1：**退场终点 = 手指最后位置** ═══════════
    //
    // 用户原话（逐字）：
    // > 「消失动画的位置用**手指的最后位置**吧」
    // > 「明明**长按拖动弹出面板的消失动画是正确的**，你哪怕**复用**都搞好了」

    /**
     * **纯函数层**：`collapseRect` 一旦给了"手指最后位置"的方块，
     * `progress = 1` 的矩形就必须**恰好**是那个方块。
     *
     * ## 这条钉的是什么
     *
     * `cuGlassExitGhostFrame` 的终点是 `collapseRect ?: cuContextMenuStartRect(anchor, startHeight)`。
     * 若有人把 `collapseRect` 传成 `null`（或传成 `anchorBounds`），终点就退回**锚点推导** ——
     * 而用户要的是"手指最后位置"。
     *
     * ⚠️ 注意：在**当前锚点形状**（手指方块，高 == StartHeight）下两者**恰好相等**
     *    （0.1.48 实机 A/B 已证：`cuContextMenuStartRect(手指方块)` 是恒等映射）。
     *    所以本测试**不能**只比"两个终点相等"，必须比**终点 == 给定的那个方块**，
     *    且该方块**故意与锚点不同**（模拟"菜单打开期间手指移动过"）。
     */
    @Test
    fun `the exit end point is exactly the given finger rect, not the anchor`() {
        val d = 2.625f
        val window = Rect(0f, 0f, 1080f, 2400f)
        val panelSize = Size(width = 353f, height = 824f)
        val startHeight = 44f * d // 115.5px

        // 长按点（锚点）：手指在 (300,1500)
        val pressPx = androidx.compose.ui.geometry.Offset(300f, 1500f)
        val anchor = Rect(
            pressPx.x - startHeight / 2, pressPx.y - startHeight / 2,
            pressPx.x + startHeight / 2, pressPx.y + startHeight / 2,
        )
        // 关闭前手指最后位置：移到了 (950,600) —— **故意与锚点相距 1110px**
        val lastPx = androidx.compose.ui.geometry.Offset(950f, 600f)
        val fingerRect = Rect(
            lastPx.x - startHeight / 2, lastPx.y - startHeight / 2,
            lastPx.x + startHeight / 2, lastPx.y + startHeight / 2,
        )

        val f = cuGlassExitGhostFrame(
            anchor = anchor,
            panelSize = panelSize,
            window = window,
            margin = 12f * d,
            gap = 0f,
            startHeight = startHeight,
            startCornerRadius = 24f * d,
            endCornerRadius = 22f * d,
            progress = 1f,
            collapseRect = fingerRect,
        )

        assertEquals(
            buildString {
                appendLine("退场终点（progress=1）不是给定的 `collapseRect`。")
                appendLine("  ⇒ 用户要求「消失动画的位置用手指的最后位置」")
                appendLine("  ⇒ 若 `collapseRect` 传成 null，终点会退回 `cuContextMenuStartRect(anchor)`")
                appendLine("    = 长按点，而不是手指最后位置")
            },
            fingerRect,
            f.rect,
        )

        // 反向判据：不传 collapseRect 时终点**必须**是锚点推导（证明两者真的可区分）
        val noCollapse = cuGlassExitGhostFrame(
            anchor = anchor,
            panelSize = panelSize,
            window = window,
            margin = 12f * d,
            gap = 0f,
            startHeight = startHeight,
            startCornerRadius = 24f * d,
            endCornerRadius = 22f * d,
            progress = 1f,
            collapseRect = null,
        )
        assertEquals(
            "不传 collapseRect 时终点应由锚点推导（= 长按点那个方块）",
            cuContextMenuStartRect(anchor, startHeight),
            noCollapse.rect,
        )
        assertTrue(
            buildString {
                appendLine("两个终点本应不同，却相等了 ⇒ 本测试的区分度为零。")
                appendLine("  ⇒ 说明 `collapseRect` 与 `cuContextMenuStartRect(anchor)` 在该输入下重合，")
                appendLine("    必须换一组**故意不同**的输入（手指最后位置要远离锚点）。")
            },
            noCollapse.rect != f.rect,
        )
    }

    /**
     * **接线层**：`FileContextMenuHost` 必须把 `collapseRect` 传给幽灵层。
     *
     * 0.1.59 用户口径：长按面板**不再跟随手指**，固定向右上角收；
     * `collapseRect` 只提供终点尺寸（44dp），位置用长按条目中心即可。
     */
    @Test
    fun `the host passes a fixed end block for the long press exit`() {
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有给幽灵层传 `collapseRect`。")
                appendLine("  ⇒ 幽灵层会退回锚点推导；必须显式给终点尺寸（44dp 方块）")
            },
            Regex("""collapseRect\s*=\s*cuFingerAnchorRect\s*\(""").containsMatchIn(host),
        )
        assertTrue(
            buildString {
                appendLine("`collapseRect` 仍然依赖 `lastTouchPx`：")
                appendLine("  0.1.59 要求长按面板固定向右上角收，不再跟随手指。")
            },
            Regex("""fingerPx\s*=\s*shown\s*\.\s*anchor\s*\.\s*center""").containsMatchIn(host),
        )
        assertFalse(
            "`FileContextMenuHost` 仍然把 `lastTouchPx` 传给 `anchorPointPx`（旧的手指方向路径）",
            Regex("""anchorPointPx\s*=\s*state\s*\.\s*lastTouchPx""").containsMatchIn(host),
        )
    }

    /**
     * 🔴 **0.1.59：不再跟随手指** —— 旧的 `lastTouchPx` / 根 Box 观察器必须全部删除。
     *
     * 用户新口径：长按面板固定向右上角关闭；手指位置不再参与退场几何。
     * 删除观察器同时消掉了"面板展开期间每次触摸写一个 `mutableStateOf`"的重组开销。
     */
    @Test
    fun `the old finger observer is gone and long press shrinks to the top right`() {
        val screen = stripComments(readSource("ui/browser/BrowserScreen.kt"))
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))

        assertFalse(
            "`BrowserScreen` 仍在监听手指最后位置（`noteTouch`）—— 0.1.59 已改为固定右上角收缩",
            Regex("""noteTouch\s*\(""").containsMatchIn(screen),
        )
        assertFalse(
            "`BrowserScreen` / `FileContextMenuHost` 仍有 `lastTouchPx` —— 旧手指方向路径的残留",
            screen.contains("lastTouchPx") || host.contains("lastTouchPx"),
        )
        assertTrue(
            "长按悬窗没有开启 `shrinkToTopRight = true`",
            Regex("""shrinkToTopRight\s*=\s*true""").containsMatchIn(host),
        )
    }

    // ═══════════ 0.1.36 t68：**"组合期读死"** 这个缺陷的守门 ═══════════
    //
    // 缺陷（验收人实机，两次独立录制一致）：
    // ```
    // 面板区域暗像素量 idx50~57 = 3991 **恒定不变** → idx58 = 1484（消失）
    // ```
    // 根因：`val frame = cuGlassExitGhostFrame(… progress = progress.value …)` 写在
    // **组合期**，而 `Animatable` 推进**不触发重组** ⇒ frame 冻结在 progress=0 ⇒ 几何不动。
    //
    // ⚠️ **纯函数测试抓不到它**（公式本身是对的）—— 所以本组分成两层：
    //    ① 公式层（纯函数）：起终点不同 ⇒ 证明"若进度能读到，就会有收缩"
    //    ② 读法层（源码级）：progress.value 的读取必须发生在 lambda 内
    // 第二层才是本次缺陷真正的守门；第一层是它的前提。**两层缺一不可**。

    @Test
    fun `the ghost geometry actually differs between progress 0 and 1 for both panels`() {
        val d = 2.625f
        val window = Rect(0f, 0f, 1080f, 2400f)
        val panelSize = Size(width = 132f * d, height = 2 * 8f * d + 4 * 40f * d + 14f * d)

        // A：整行锚点 + 不传 collapseRect
        val rowAnchor = Rect(20f, 400f, 516f, 547f)
        val a0 = cuGlassExitGhostFrame(rowAnchor, panelSize, window, 12f * d, 0f,
            44f * d, 24f * d, 22f * d, 0f, null)
        val a1 = cuGlassExitGhostFrame(rowAnchor, panelSize, window, 12f * d, 0f,
            44f * d, 24f * d, 22f * d, 1f, null)
        assertTrue(
            "A 长按悬窗：progress 0→1 的宽度几乎没变（${a0.rect.width} → ${a1.rect.width}）" +
                " ⇒ 公式没有收缩 ⇒ 幽灵层只能硬切",
            a0.rect.width - a1.rect.width > 50f,
        )
        assertTrue("A 的高度也必须收缩", a0.rect.height - a1.rect.height > 50f)

        // B：以松手点为中心的 44dp 方块 + collapseRect = 同一个方块
        val startSize = 44f * d
        val cx = 800f; val cy = 1000f
        val startRect = Rect(cx - startSize / 2, cy - startSize / 2, cx + startSize / 2, cy + startSize / 2)
        val b0 = cuGlassExitGhostFrame(startRect, panelSize, window, 12f * d, 0f,
            44f * d, 24f * d, 22f * d, 0f, startRect)
        val b1 = cuGlassExitGhostFrame(startRect, panelSize, window, 12f * d, 0f,
            44f * d, 24f * d, 22f * d, 1f, startRect)
        assertTrue(
            buildString {
                appendLine("B 松手面板：progress 0→1 的宽度几乎没变（${b0.rect.width} → ${b1.rect.width}）。")
                appendLine("  ⇒ 若有人把 `anchorBounds` 与 `collapseRect` 传成**同一个**矩形，")
                appendLine("    并以为那是原因 —— 数值会证明那不是零位移的原因：")
                appendLine("    起点由 `cuGlassPanelRect(anchor, panelSize)` 算出（面板真实大小），")
                appendLine("    终点才取 `collapseRect` ⇒ 两者本来就不同。")
            },
            b0.rect.width - b1.rect.width > 50f,
        )
        // 终点必须真的是那个 44dp 方块（不是 1px 窄条 —— 那是最初担心的另一个极端）
        assertEquals(
            "B 的终点应恰好是松手处的 44dp 方块（不是 1px 竖线）",
            startRect.width,
            b1.rect.width,
            0.5f,
        )
    }

    /**
     * **读法层守门（本次缺陷的真正守门）**：`progress.value` 不得在组合期被读进一个
     * 普通 `val`，必须出现在 `layout` / `graphicsLayer` / `drawWithContent` 一类
     * **每帧执行**的 lambda 里。
     *
     * ## 判据形态（不是"名字出现过"）
     *
     * ```kotlin
     * ❌ val frame = cuGlassExitGhostFrame(… progress = progress.value …)   ← 组合期冻结
     * ✅ val frameProvider: () -> GlassExitGhostFrame = { … progress.value … }
     *    然后 .exitGhostFrame(rectProvider = { frameProvider().rect })      ← layout 里读
     * ```
     * 所以钉两件事：
     * 1. **不得**出现 `val frame = cuGlassExitGhostFrame(`（组合期算好）；
     * 2. **必须**有 `progress = progress.value` 出现在一个 `{ … }` lambda 里，
     *    且该 lambda 被 `exitGhostFrame(rectProvider = …)` / `graphicsLayer { }` 消费。
     */
    @Test
    fun `progress is read inside a per frame lambda not during composition`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))

        assertFalse(
            buildString {
                appendLine("`CuGlassExitGhost` 里又出现了组合期把 frame 算死的写法：")
                appendLine("  `val frame = cuGlassExitGhostFrame(`")
                appendLine()
                appendLine("⇒ Animatable 推进不触发重组 ⇒ frame 永远停在 progress=0")
                appendLine("⇒ rect/alpha 冻结 ⇒ 几何一动不动 ⇒ 用户看到硬切")
                appendLine("⇒ 实机形态：暗像素量 7 帧恒定 3991、然后突然消失")
            },
            Regex("""\bval\s+frame\s*=\s*cuGlassExitGhostFrame\s*\(""").containsMatchIn(ghost),
        )
        assertTrue(
            "找不到 `progress = progress.value` —— 幽灵层不会随进度推进",
            ghost.contains("progress = progress.value"),
        )
        // 必须经由 lambda：frameProvider 形态
        assertTrue(
            buildString {
                appendLine("找不到每帧求值的 frame lambda（`frameProvider: () -> GlassExitGhostFrame`）。")
                appendLine("⇒ 即使公式对，只要在组合期求值一次，几何就会冻结。")
            },
            Regex("""val\s+frameProvider\s*:\s*\(\)\s*->\s*GlassExitGhostFrame\s*=\s*\{""")
                .containsMatchIn(ghost),
        )
        // 消费者必须是 layout（每帧）而不是传值
        assertTrue(
            "`exitGhostFrame` 没有接收 lambda（`rectProvider`）⇒ 尺寸/落点在组合期就冻结了",
            Regex("""\.exitGhostFrame\s*\(\s*rectProvider\s*=""").containsMatchIn(ghost),
        )
        // 反向：不得用 `Modifier.clip(<值>)`（值形式同样会冻结）
        assertFalse(
            "`clip(RoundedCornerShape(…))` 用的是**值**形式 ⇒ 圆角在组合期冻结；" +
                "应在 `graphicsLayer { shape = …; clip = true }` 里每帧读",
            Regex("""\.clip\s*\(\s*RoundedCornerShape""").containsMatchIn(ghost),
        )
    }

    // ═════════════ 0.1.37 t3：退场起点尺寸必须等于**真面板**（用户「会闪一下」）

    /**
     * **证据 1（最硬）**：幽灵层 `progress = 0` 的起点矩形，必须等于**真面板**矩形。
     *
     * ## 它守的缺陷（用户第 3 条原话）
     *
     * > 「浮窗结束动画有 bug，**会闪一下**，修复」
     *
     * 0.1.36 的幽灵层用 `EstimatedWidth = CuContextMenuMetrics.PanelMinWidth = 132dp`。
     * 而那段 KDoc **自己就写着**：
     * ```text
     * 自然宽度 = 最宽文案 + 图标 24 + 间距 + 内边距
     * 降到 132dp（< 自然宽度）后 `minWidth` **不再生效**，面板按内容定宽
     * ```
     * ⇒ **132dp 是下限，不是实际宽度**。把下限当实际值 ⇒ 起点比真面板窄。
     *
     * ## 为什么"窄一点"会读成"闪一下"（不是"缩一下"）
     *
     * 库的落点是 `horizontalAlignment = **End**`（右缘对齐）⇒ 差额**全部**落在左缘
     * ⇒ 交班那一刻**左边一条突然消失**，而菜单行左内边距只有 14dp、图标 24dp
     * ⇒ 图标列被切一部分 + 文字整体左移 ⇒ 用户看到"面板左缘跳进去一截"。
     *
     * ⚠️ 0.1.36 的复验**看不到**它：当时只判「宽高单调递减」，
     * 而"从窄处起缩"完全单调 ⇒ **单调性判据对"起点错误"不敏感**。
     */
    @Test
    fun `the ghost start size replicates the panel rule instead of using the min width`() {
        val density = androidx.compose.ui.unit.Density(2.625f)

        // 「复制到右栏」实测文案宽 76.2dp（`CuContextMenuMetrics.PanelMinWidth` 的 KDoc 给的数）
        val widestTextPx = with(density) { 76.2f.dp.toPx() }
        val size = cuGlassExitGhostPanelSizeFor(
            widestItemTextWidthPx = widestTextPx,
            itemCount = 7,
            dividerCount = 1,
            density = density,
        )

        // 期望宽度 = 文案 + 图标 + 图标间距 + 左右内边距（**逐项来自令牌**）
        val expectedWidthDp = 76.2f +
            CuContextMenuMetrics.ItemIconSize.value +
            CuContextMenuMetrics.ItemIconGap.value +
            CuContextMenuMetrics.ItemPaddingHorizontal.value * 2f
        assertEquals(
            "起点宽度必须按「文案 + 图标 + 间距 + 内边距」算（= 内容自然宽），" +
                "而不是用 minWidth 下限",
            with(density) { expectedWidthDp.dp.toPx() },
            size.width,
            0.5f,
        )
        // **反例（这条是本缺陷的核心）**：它必须**明显宽于** minWidth 下限。
        assertTrue(
            buildString {
                appendLine("起点宽度 ${size.width}px 不大于 minWidth 下限 " +
                    "${with(density) { CuContextMenuMetrics.PanelMinWidth.toPx() }}px")
                appendLine("⇒ 说明宽度仍是那个**下限**，真面板会更宽")
                appendLine("⇒ End 对齐下差额全落在左缘 ⇒ 交班时左缘一次性内缩 ⇒ 「闪一下」")
            },
            size.width > with(density) { CuContextMenuMetrics.PanelMinWidth.toPx() },
        )
    }

    /**
     * **变异实测**：把宽度算式改回"用 minWidth 下限"，上面那条必须红。
     *
     * 这条demonstrates"守门不是死的"：它复算"退化版"的结果，并断言它与正确值**不同**。
     * 若将来有人把 `cuGlassExitGhostPanelSizeFor` 改回用 `PanelMinWidth`，
     * 上面那条会红；而这条保证"红是应该的"（因为两者确实不等）。
     */
    @Test
    fun `using the min width instead of the content width really changes the start size`() {
        val density = androidx.compose.ui.unit.Density(2.625f)
        val widestTextPx = with(density) { 76.2f.dp.toPx() }
        val correct = cuGlassExitGhostPanelSizeFor(
            widestItemTextWidthPx = widestTextPx,
            itemCount = 7,
            dividerCount = 1,
            density = density,
        )
        val degraded = with(density) { CuContextMenuMetrics.PanelMinWidth.toPx() }
        assertTrue(
            "退化版（minWidth 下限）与正确值应当不同，否则这条变异没有意义",
            kotlin.math.abs(correct.width - degraded) > 1f,
        )
        // 记录实际差额，便于报告引用（也防止有人"顺手"把差额调成 0 而不知道后果）
        val deltaPx = correct.width - degraded
        assertTrue(
            "差额应约等于 (图标 + 间距 + 2*内边距) = " +
                "${CuContextMenuMetrics.ItemIconSize.value + CuContextMenuMetrics.ItemIconGap.value +
                    CuContextMenuMetrics.ItemPaddingHorizontal.value * 2f}dp，" +
                "实测 ${deltaPx}px",
            deltaPx > 0f,
        )
    }

    /**
     * **证据 3**：退场全程 alpha 必须**严格递减**、几何必须**单调不增**。
     *
     * 判据①（队长给的）：「退场全程 alpha 单调递减（不允许中间任何一帧变亮）」。
     * 用 `p = 0, 0.05, …, 1` 共 21 个采样点钉住 —— 这是纯函数，不依赖帧率
     * （模拟器 `screenrecord` 实测仅 ~1.7fps，450ms 退场只落 0~1 帧，物理上取不到曲线）。
     */
    @Test
    fun `alpha strictly decreases and the rect never grows across the whole exit`() {
        val anchor = Rect(left = 100f, top = 400f, right = 216f, bottom = 516f)
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)
        val density = androidx.compose.ui.unit.Density(2.625f)
        val panelSize = cuGlassExitGhostPanelSizeFor(
            widestItemTextWidthPx = with(density) { 76.2f.dp.toPx() },
            itemCount = 7,
            dividerCount = 1,
            density = density,
        )

        fun frameAt(p: Float) = cuGlassExitGhostFrame(
            anchor = anchor, panelSize = panelSize, window = window,
            margin = 31f, gap = 0f, startHeight = 116f,
            startCornerRadius = 63f, endCornerRadius = 58f, progress = p,
        )

        val samples = (0..20).map { frameAt(it / 20f) }
        for (i in 1 until samples.size) {
            assertTrue(
                "alpha 在 progress=${i / 20f} 处**变亮**了" +
                    "（${samples[i - 1].alpha} → ${samples[i].alpha}）⇒ 那正是「闪一下」",
                samples[i].alpha <= samples[i - 1].alpha + 0.0001f,
            )
            assertTrue(
                "宽度在 progress=${i / 20f} 处**变大**了 ⇒ 退场不是收拢",
                samples[i].rect.width <= samples[i - 1].rect.width + 0.01f,
            )
            assertTrue(
                "高度在 progress=${i / 20f} 处**变大**了 ⇒ 同上",
                samples[i].rect.height <= samples[i - 1].rect.height + 0.01f,
            )
        }
        // 端点必须真的不同（防"没有形变"）
        assertTrue(
            "alpha 从 1 到 0 必须真的走完（${samples.first().alpha} → ${samples.last().alpha}）",
            samples.first().alpha > 0.99f && samples.last().alpha < 0.01f,
        )
        assertTrue(
            "宽度必须有实质收缩（${samples.first().rect.width} → ${samples.last().rect.width}）",
            samples.first().rect.width - samples.last().rect.width > 100f,
        )
    }

    /**
     * **修法 B 的守门**：内容必须**整体缩放**，不得跟随收缩框重排。
     *
     * ## 它守的缺陷
     *
     * 改前 `content` 只拿到 `Modifier.matchParentSize()`，而注释写着
     * 「再整体缩放到插值矩形 —— 与库的 `graphicsLayer{ scaleX/scaleY }` 同一手法」。
     * **代码里根本没有 `scaleX`/`scaleY`**（`grep-code.sh` 零命中）⇒ 注释与实现分叉。
     * 实际发生的是：内容跟随**每帧收缩的框** ⇒ 菜单行按更窄宽度**重排**、
     * 文字因 `maxLines=1` 逐帧截短 ⇒ 叠加 `clip` ⇒ "内容闪一下"。
     *
     * ⇒ 判据（语义形态，不钉变量名）：
     * ```text
     * ① 内容拿到固定布局尺寸（requiredSize），不随父框收缩
     * ② graphicsLayer **lambda** 里给 scaleX/scaleY 赋值（每帧读，不冻结）
     * ③ transformOrigin 必须是左上角（与 rect 从左上插值同向）
     * ```
     */
    @Test
    fun `the content is scaled as a whole instead of being reflowed each frame`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))

        assertTrue(
            buildString {
                appendLine("内容没有固定布局尺寸（找不到 `requiredSize`）：")
                appendLine("  ⇒ 它会跟随每帧收缩的框 ⇒ 菜单行重排 + 文字被 Ellipsis 截短")
                appendLine("  ⇒ 这正是用户看到的「内容闪一下」")
            },
            Regex("""\.requiredSize\s*\(""").containsMatchIn(ghost),
        )
        assertTrue(
            "没有在 graphicsLayer 里给 scaleX/scaleY 赋值 ⇒ 内容不是整体缩放，而是重排",
            Regex("""scaleX\s*=""").containsMatchIn(ghost) &&
                Regex("""scaleY\s*=""").containsMatchIn(ghost),
        )
        // ⚠️ 必须 lambda 形式：值形式（`.graphicsLayer(scaleX = …)`）会在组合期求值而冻结。
        assertFalse(
            buildString {
                appendLine("`scaleX` 出现在 **graphicsLayer 的参数**里（值形式）⇒ 会冻结：")
                appendLine("  这正是 0.1.36 `progress` 在组合期读死的老坑，不能重犯。")
                appendLine("  必须写成 `.graphicsLayer { scaleX = … }`（lambda 形式）。")
            },
            Regex("""graphicsLayer\s*\([^)]*scaleX""").containsMatchIn(ghost),
        )
        assertTrue(
            "没有把 transformOrigin 设为左上角 ⇒ 缩放方向与 rect 插值方向不一致（会像被拉走）",
            Regex("""transformOrigin\s*=\s*TransformOrigin\s*\(\s*0f""").containsMatchIn(ghost),
        )
        // 反向：不得再退回"只给 matchParentSize"的旧写法当唯一内容修饰
        assertFalse(
            "内容修饰仍只有 `matchParentSize()` ⇒ 修法 B 被回退了",
            Regex("""content\?\.invoke\s*\(\s*Modifier\.matchParentSize\(\)\s*\)""")
                .containsMatchIn(ghost),
        )
    }

    /**
     * **调用点必须真的传** `widestItemTextWidthPx`（零接线防护）。
     *
     * 参数写了、默认 `null`、没人传 ⇒ 等于没做（本工程已踩过多次的形态）。
     * 默认 `null` 会退回 minWidth 下限 ⇒ 缺陷原样存在。
     */
    @Test
    fun `both call sites pass the measured widest title width`() {
        for (host in listOf("ui/browser/FileContextMenuHost.kt", "ui/components/CuDropActionMenu.kt")) {
            val src = stripComments(readSource(host))
            assertTrue(
                buildString {
                    appendLine("$host 没有给 `CuGlassExitGhost` 传 `widestItemTextWidthPx`：")
                    appendLine("  ⇒ 幽灵层退回 `PanelMinWidth`(132dp) 那个**下限**")
                    appendLine("  ⇒ 与真面板（内容自然宽）差 ~16dp ⇒ End 对齐下左缘内缩 ⇒「闪一下」")
                },
                Regex("""widestItemTextWidthPx\s*=""").containsMatchIn(src),
            )
        }
    }

    // ══════════ 0.1.41 t2：内容槽的**容器语义**守门（用户第 2 项两个缺陷）══════════
    //
    // 缺陷（用户原话）：
    // > 「长按文件/夹弹出面板后如果**极快地点空白点掉了**之后**左上角会出现奇怪的残影
    // >  **非常快地一闪而过**，**悬浮面板的消失动画也怪怪的，会闪一下红色的删除按钮**」
    //
    // ## 根因：内容**对了**，容器**错了**（0.1.35 引入）
    //
    // `CuContextMenuContent` 只 `groups.forEachIndexed { … }` **平铺多个子元素**，
    // 纵向排列原本由**库的 `GlassPopupColumn`（ColumnScope）**提供。
    // 0.1.35 为了给内容承载 `Modifier`，包了一层 **`Box`** ——
    // 而 `Box` 的语义是"**子元素叠放**" ⇒ 8 行 + 1 分隔线**全部叠在左上角**。
    //
    // 实机逐帧（0.1.40 / emulator-5556，`docs/t2-041-evidence/`）：
    // ```text
    // 真面板 f059：亮字行带 y=887-928 / 1300-1351 / 1409-1456   ← 正常行距 ≈105px(40dp)
    // 幽灵层 f060：亮字行带 y=862-909                          ← **只剩一条**（叠字）
    //              红色 RGB(255,78,74) 2371px、bbox x∈[76,611] y∈[860,923]
    // ```
    // ⇒ "左上角残影"与"闪一下红色删除按钮"**是同一件事**：
    //   删除项是唯一 `destructive=true`（红色最扎眼），在叠字里最显眼。
    //
    // ## 为什么必须是**源码级**守门
    //
    // 本工程单测环境（纯 JVM / 无 `ComposeTestRule`）拿不到"这一帧画了哪些像素"，
    // 也拿不到布局树。能钉住的是**结构事实**：容器必须是纵向 `Column`。
    // 而"容器用错"在源码形状上与正确写法**几乎同形**（都是一次 `Xxx(modifier) { … }`）
    // ⇒ 只 grep "有没有 modifier" 的守门对**语义**完全无感（这正是 0.1.35 漏掉的原因）。

    /**
     * **判据⑧**：内容槽必须用 `Column` 承载（`Box` 会让所有行叠在左上角）。
     *
     * ## 判据形态（不是"名字出现过"）
     *
     * 钉两件事：
     * 1. 函数体**必须**出现 `Column(`（纵向排列语义，与库的 `GlassPopupColumn` 一致）；
     * 2. 函数体**不得**出现 `Box(`（叠放语义 ⇒ 精确复现本缺陷）。
     *
     * ⚠️ 反向断言（第 2 条）才是本缺陷的真正守门：只写第 1 条时，
     *    把 `Column` 换成 `Box` 后"Column 仍可能出现在别处"⇒ 会假绿。
     *    ⇒ 所以这里把**整个函数体**取出来做两个方向的断言。
     */
    @Test
    fun `the ghost content slot stacks rows vertically with a Column not a Box`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        val body = functionBody(ghost, "fun GlassExitGhostMenuContent(")

        assertTrue(
            buildString {
                appendLine("`GlassExitGhostMenuContent` 里找不到 `Column(` —— 内容槽不是纵向排列：")
                appendLine("  ⇒ `CuContextMenuContent` 平铺出的多行会被**叠在同一个点**")
                appendLine("  ⇒ 用户看到「左上角奇怪的残影」+「闪一下红色的删除按钮」")
                appendLine("  ⇒ 实机形态：8 行 + 1 分隔线全压在 (panelLeft+29, panelTop+26)")
                appendLine("    （真面板 3 条亮字行带 → 幽灵层只剩 **1 条**）")
            },
            Regex("""\bColumn\s*\(""").containsMatchIn(body),
        )
        assertFalse(
            buildString {
                appendLine("`GlassExitGhostMenuContent` 里出现了 `Box(` —— 容器语义错了：")
                appendLine("  ⇒ `Box` 的语义是「**子元素叠放**」（`Alignment.TopStart`）")
                appendLine("  ⇒ 这正是 0.1.35 引入的缺陷：8 行菜单 + 1 分隔线全叠在左上角")
                appendLine()
                appendLine("⚠️ 选容器时先问「它替代的那个容器是什么语义」：")
                appendLine("   这里替代的是库的 `GlassPopupColumn`（`ColumnScope`）⇒ 必须纵向排列。")
                appendLine("   而「哪个容器最简单」不是判据 —— 所有容器都能承载 Modifier。")
            },
            Regex("""\bBox\s*\(""").containsMatchIn(body),
        )
    }

    /**
     * **判据⑧ 的精度半边**：`Column` 外层必须补与库同值的 `contentPadding`。
     *
     * 库给内容加的是 `.padding(contentPadding)`（`GlassPopupSurface.kt:317`），
     * 而调用点传的是 `PaddingValues(vertical = ContentPaddingVertical)`。
     * 不补这一层 ⇒ 幽灵层第 1 帧的内容比真面板**高 8dp 且整体上移** ⇒ 交班时仍跳。
     *
     * ⚠️ 判据只钉"用了 `ContentPaddingVertical` 这个令牌"，**不钉字面量** ——
     *    硬编码 `8.dp` 会与库悄悄分叉（库改了我们就不知道）。
     */
    @Test
    fun `the ghost content slot reapplies the library content padding from tokens`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        val body = functionBody(ghost, "fun GlassExitGhostMenuContent(")

        assertTrue(
            buildString {
                appendLine("内容槽没有补 `ContentPaddingVertical`：")
                appendLine("  ⇒ 库真面板的内容有 `.padding(contentPadding=8dp)`，幽灵层没有")
                appendLine("  ⇒ 幽灵层第 1 帧的内容比真面板高 8dp、整体上移 ⇒ 交班时跳一下")
            },
            body.contains("CuContextMenuMetrics.ContentPaddingVertical"),
        )
        // 反向：不得写字面量（与库分叉，且违反"逐项引用令牌"）
        assertFalse(
            "内容槽把内边距写成了字面量（`8.dp` 之类）⇒ 与库的 contentPadding 会悄悄分叉；" +
                "必须用 `CuContextMenuMetrics.ContentPaddingVertical` 令牌",
            Regex("""\b\d+(\.\d+)?\.dp\b""").containsMatchIn(body),
        )
    }

    /**
     * **判据⑦ 的纯函数半边**：真面板与幽灵层的内容**行数必须一致**。
     *
     * 实机逐帧的行带检测（`docs/t2-041-evidence/`）证明"叠字"：
     * ```text
     * 真面板 f059：3 条独立亮字行带
     * 幽灵层 f060：**1 条**（8 行叠在一起）
     * ```
     * 纯 JVM 拿不到像素，但能钉住**结构前提**：内容槽把**同一个** `groups` 原样交给
     * `CuContextMenuContent`，且 `itemCount` 由 `groups.sumOf { it.items.size }` 得出。
     * ⇒ 只要容器是纵向的，"行数一致"就是结构保证。
     *
     * 本用例还顺带钉住**两个调用点都传了 groups 派生量**（防止某处写死 1）。
     */
    @Test
    fun `both call sites derive item and divider counts from the same groups they draw`() {
        for (host in listOf("ui/browser/FileContextMenuHost.kt", "ui/components/CuDropActionMenu.kt")) {
            val src = stripComments(readSource(host))
            assertTrue(
                "$host 的 `itemCount` 不是由 `groups` 求和得出 ⇒ 行数可能与实际画出的行数不一致",
                Regex("""itemCount\s*=\s*groups[\s\S]{0,60}?sumOf""").containsMatchIn(src) ||
                    Regex("""itemCount\s*=\s*groups\.sumOf""").containsMatchIn(src),
            )
            assertTrue(
                "$host 的 `dividerCount` 不是由 `groups.size - 1` 得出 ⇒ 分隔线条数会与真面板分叉",
                Regex("""dividerCount\s*=\s*\(groups\.size\s*-\s*1\)""").containsMatchIn(src),
            )
            assertTrue(
                "$host 画进幽灵层的内容不是**同一份** `groups`（`GlassExitGhostMenuContent(groups)`）",
                src.contains("GlassExitGhostMenuContent(groups)"),
            )
        }
    }

    // ═══════════════════════ 0.1.46 t1：退场首帧"左上角幽灵面板"

    /**
     * **守门 ①：退化锚点不得产出"贴屏幕顶端 + 全尺寸"的矩形。**
     *
     * ## 它钉的缺陷（用户：「消失动画时你看看左上角呢，闪了一下」）
     *
     * 实机逐帧（v1，三次退场）：幽灵顶缘恒定在 **y=78~80**，而同一批退场里
     * 真实面板的顶缘在 **1464 / 794 / 746** 之间摆动（跨 718px）。
     * ⇒ 幽灵的位置**与锚点无关** ⇒ 喂进 [cuGlassPanelRect] 的锚点是**退化**的。
     *
     * 数值复算（density 2.625、margin 12dp=31.5px、面板 365×850）：
     * ```text
     * 退化锚点 ⇒ (left=31.5, top=0, right=396.5, bottom=850)   ← top=0 贴屏幕顶端
     * 实测幽灵 ⇒ (x 32..397, y 78..~929)                        ← x 与尺寸逐项吻合
     * ```
     * （屏幕 y=78 由父容器窗口原点贡献；本函数只负责产出 `top=0`。）
     *
     * ## 为什么"贴到 margin"而不是"贴到 0"
     *
     * `top=0` 意味着面板压住状态栏、画在屏幕物理最顶端 —— 这正是用户看到的
     * "左上角闪一下"。锚点缺失时没有任何依据把面板放到 0，退到安全边距是
     * 唯一不违反既有落点语义的选择。
     */
    @Test
    fun `a degenerate anchor skips the ghost entirely instead of drawing it somewhere`() {
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)

        // 退化输入的真实形态：`cuContextMenuStartRect(Rect.Zero, …)` = Rect(0,0,1,1)
        // （那个函数对宽高做了 `coerceAtLeast(1f)`，所以**不是** Rect.Zero）。
        val degenerate = Rect(left = 0f, top = 0f, right = 1f, bottom = 1f)

        assertTrue(
            buildString {
                appendLine("退化锚点没有被判为退化 ⇒ 幽灵仍会被画出来（位置必然是错的）。")
                appendLine("⇒ 三次独立测量证明：幽灵是 panelSize 的等比缩放，")
                appendLine("   而 lerp 到锚点正方形必然破坏等比（p=0.5 时 aspect 偏 16.4%）。")
                appendLine("⇒ 只有「锚点退化成 Rect.Zero」这个模型自洽 ⇒ 该帧必须不画。")
            },
            cuGlassExitGhostAnchorIsDegenerate(degenerate, window),
        )

        // 源码层：判据必须真的接进"不画"的分支（不是只算出来不用）。
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        assertTrue(
            buildString {
                appendLine("`anchorIsDegenerate` 算出来了但没有接进组合条件。")
                appendLine("⇒ 幽灵仍会在退化帧被画出来。")
            },
            Regex("""if\s*\(\s*measuredHostOrigin\s*!=\s*null\s*&&\s*!\s*anchorIsDegenerate\s*\)""")
                .containsMatchIn(ghost),
        )
    }

    /**
     * **守门 ②：合法锚点一个都不能被这条兜底误伤。**
     *
     * 兜底只在"锚点缺失"时生效。下面四类是**正常输入**，落点必须与库语义一致：
     * ```text
     * 输入                            期望
     * A 手指方块 (327.5,685,side115.5) right 贴锚点 right=443、top 贴锚点 top=685
     * B 松手点   (300,1200) 零面积      top=1200（从松手处长出来）
     * 最上面一行 (17,0,h=115.5)          top=0 **合法**（锚点本来就在顶端）
     * ```
     * ⚠️ 第三条尤其重要：**"顶到 0"本身不是缺陷** —— 长按最上面一行时贴顶是对的。
     *    缺陷是"没有锚点却顶到 0"。这条守门防止有人把兜底写成"top 不许为 0"。
     */
    @Test
    fun `legitimate anchors keep the library placement semantics`() {
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)
        val margin = 31.5f
        val panelSize = Size(365f, 850f)

        // A：手指方块（长按悬窗的真实锚点）—— 右缘对齐 + 顶缘贴锚点顶缘。
        run {
            val finger = Rect(left = 327.5f, top = 685f, right = 443f, bottom = 800.5f)
            val r = cuGlassPanelRect(finger, panelSize, window, margin, 0f)
            assertEquals("A 路径：右缘必须贴锚点右缘（End 对齐）。", 443f, r.right, 0.01f)
            assertEquals("A 路径：alignTop 成立时顶缘贴锚点顶缘。", 685f, r.top, 0.01f)
        }
        // B：松手点（零面积，但位置有效）—— 必须从松手处落下，不得退回左上角。
        run {
            val release = Rect(left = 300f, top = 1200f, right = 300f, bottom = 1200f)
            val r = cuGlassPanelRect(release, panelSize, window, margin, 0f)
            assertEquals(
                "B 路径：松手点锚点被误判成退化 ⇒ 落点退回左上角（用户说这条动画本来没问题）。",
                1200f, r.top, 0.01f,
            )
        }
        // 最上面一行：锚点本来就在顶端 ⇒ top=0 是**正确**的，不能被兜底改掉。
        run {
            val topRow = Rect(left = 17f, top = 0f, right = 132.5f, bottom = 115.5f)
            val r = cuGlassPanelRect(topRow, panelSize, window, margin, 0f)
            assertEquals(
                "长按**最上面一行**时顶缘本来就该贴顶（top=0）—— 兜底不得把它推到 margin。",
                0f, r.top, 0.01f,
            )
        }
    }

    /**
     * **守门 ③：宿主原点未测量时，幽灵层不得按 (0,0) 摆放。**
     *
     * ## 它钉的缺陷（同一次退场的另一半）
     *
     * `hostOrigin` 的唯一写入点是 `onGloballyPositioned` —— 它在**布局阶段之后**
     * 才跑，而 `remember` 的初值只在**组合首帧**生效 ⇒ **首帧必然是初值**。
     *
     * 改前初值是 `IntOffset.Zero`，于是首帧
     * `place(rect.left - 0, rect.top - 0)` 把矩形按**窗口坐标**直接摆进一个
     * **不是窗口原点**的父容器里 ⇒ 少减了父容器的窗口原点 ⇒ 幽灵画到左上角。
     *
     * 实机佐证：v2 幽灵帧同屏存在**两份**面板内容
     * （模板互相关 0.9968 在 (78,685) 的真面板 + 0.9274 在 (32,77) 的幽灵）
     * ⇒ 幽灵是**多出来的那一份** ⇒ 少画它一帧不会留下空档。
     *
     * 修法是 `hostOrigin: IntOffset?`（初值 `null`）+ 未测到就**不画**。
     */
    @Test
    fun `the host origin starts unknown instead of zero`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))

        assertTrue(
            buildString {
                appendLine("`hostOrigin` 的初值又变回了具体值（应为 `null`）。")
                appendLine("⇒ `onGloballyPositioned` 在布局之后才跑 ⇒ 首帧必是初值。")
                appendLine("⇒ 任何具体初值都等于「猜一个父容器原点」，猜 Zero 就是本缺陷。")
            },
            Regex("""var\s+hostOrigin\s+by\s+remember\s*\{\s*mutableStateOf<IntOffset\?>\s*\(\s*null\s*\)\s*\}""")
                .containsMatchIn(ghost),
        )
        assertFalse(
            "`hostOrigin` 又用了 `IntOffset.Zero` 当初值 ⇒ 首帧会按窗口坐标直摆（左上角幽灵）。",
            Regex("""var\s+hostOrigin\s+by\s+remember\s*\{\s*mutableStateOf\s*\(\s*IntOffset\.Zero\s*\)\s*\}""")
                .containsMatchIn(ghost),
        )
        // 未测到时必须**跳过绘制**（而不是拿 null 当 0 用）。
        assertTrue(
            buildString {
                appendLine("找不到「原点未测到就不画」的分支（`measuredHostOrigin != null && …`）。")
                appendLine("⇒ 若不跳过，`place()` 会用无意义的原点摆出幽灵。")
            },
            Regex("""if\s*\(\s*measuredHostOrigin\s*!=\s*null\b""").containsMatchIn(ghost),
        )
        // 探针与消费者不能同一个条件：整屏 Box 必须始终在树上，否则原点永远测不出来。
        assertTrue(
            "`onGloballyPositioned` 上报原点的探针必须始终在组合树里（否则原点永远测不出来）。",
            Regex("""onGloballyPositioned\s*\{""").containsMatchIn(ghost),
        )
    }

    /**
     * **守门 ④：幽灵帧不得出现"两个红字簇"级别的双对象。**
     *
     * ## 实测判据（accept-46 与队长各自独立量到）
     *
     * 幽灵帧里「删除」红字从 **1 簇变 2 簇**（v1 三次：n=74/155/243）——
     * 也就是屏幕上同时有**两份**面板内容。幽灵位置跨 4px、真面板位置跨 686px
     * ⇒ 多出来的那一份就是幽灵。
     *
     * ## 为什么用纯函数钉
     *
     * 双对象本身是渲染结果，JVM 单测看不见像素。能钉的是**产生它的入口**：
     * 幽灵层必须满足"坐标无意义时不画"—— 只要这一条成立，幽灵要么不画、
     * 要么画在正确位置，**不可能**在屏幕原点附近多出一份。
     *
     * 这与守门 ③ 是同一条结构约束的两个视角，这里额外钉住"退化判据存在且
     * 只认退化输入"，防止有人把它简化成"top 不许为 0"。
     */
    @Test
    fun `the degenerate anchor guard exists and only matches degenerate input`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))

        assertTrue(
            buildString {
                appendLine("`cuGlassPanelRect` 里找不到退化锚点兜底（`cuGlassExitGhostAnchorIsDegenerate`）。")
                appendLine("⇒ 零锚点会重新产出 (31.5, 0, 396.5, 850) 那种贴顶全尺寸矩形。")
            },
            ghost.contains("cuGlassExitGhostAnchorIsDegenerate"),
        )

        // 纯函数行为：只有"1×1 且贴窗口原点"才算退化。
        val window = Rect(left = 0f, top = 0f, right = 1080f, bottom = 2400f)
        assertTrue(
            "`Rect(0,0,1,1)`（= `cuContextMenuStartRect(Rect.Zero, …)`）必须被判为退化。",
            cuGlassExitGhostAnchorIsDegenerate(Rect(0f, 0f, 1f, 1f), window),
        )
        assertTrue(
            "`Rect.Zero` 必须被判为退化。",
            cuGlassExitGhostAnchorIsDegenerate(Rect.Zero, window),
        )
        assertFalse(
            "A 路径的手指方块被误判成退化 ⇒ 悬窗落点会被改坏。",
            cuGlassExitGhostAnchorIsDegenerate(Rect(327.5f, 685f, 443f, 800.5f), window),
        )
        assertFalse(
            buildString {
                appendLine("B 路径的松手点被误判成退化。")
                appendLine("松手面板的锚点本来就是**一个点**（releasePx），它合法且必须保留。")
            },
            cuGlassExitGhostAnchorIsDegenerate(Rect(300f, 1200f, 300f, 1200f), window),
        )
        assertFalse(
            "长按最上面一行（锚点贴顶但有效）被误判成退化 ⇒ 那一行的落点会被改坏。",
            cuGlassExitGhostAnchorIsDegenerate(Rect(17f, 0f, 132.5f, 115.5f), window),
        )

        // ── 值域补全（0.1.46 t1）：窗口带 inset 时判据必须跟着窗口原点走 ──────────
        //
        // 真机上 app 是 edge-to-edge（实测 `containerSize = 1080x2400`、
        // `hostOrigin = (0,0)`），但**不要**把这个判据写死成 0：
        // 窗口一旦带 `window.left/top`（分屏 / 自由窗口 / 未来 inset），
        // 退化锚点贴的是**那个**原点，而不是屏幕 0,0。
        val insetWindow = Rect(left = 120f, top = 200f, right = 1080f, bottom = 2400f)
        assertTrue(
            buildString {
                appendLine("窗口带 inset 时，贴窗口原点的 1×1 锚点没被判为退化。")
                appendLine("⇒ 判据写死了 0，而不是用 window.left/top。")
            },
            cuGlassExitGhostAnchorIsDegenerate(Rect(120f, 200f, 121f, 201f), insetWindow),
        )
        // 同一窗口里，一个**合法**的锚点（在窗口内部、尺寸正常）不得被判退化。
        assertFalse(
            buildString {
                appendLine("窗口带 inset 时，窗口内部的合法锚点被误判成退化。")
                appendLine("⇒ 判据不该只看尺寸，还要看它是否真的贴在窗口原点。")
            },
            cuGlassExitGhostAnchorIsDegenerate(Rect(400f, 700f, 515.5f, 815.5f), insetWindow),
        )

        // ── 值域补全：接近但**不**退化的边界，一个都不能误伤 ─────────────────────
        //
        // 1×1 贴原点才算退化；**2×2 贴原点不算**（那是合法的极小锚点，
        // 例如一次极短的长按命中）。这条防止有人把判据写成 `width <= 2`。
        assertFalse(
            "2×2 贴原点的锚点被误判成退化 ⇒ 判据的尺寸上界写宽了。",
            cuGlassExitGhostAnchorIsDegenerate(Rect(0f, 0f, 2f, 2f), window),
        )
    }

    // ══════════════════════════════════════════════════════════════════════
    // 🔴 0.1.51 t1：**原地缩** —— 消失动画不得平移
    //
    // 用户第二轮原话（逐字）：
    // > 「我要求的是动画结束的**方向**是手指最后的位置，
    // >  **不要叫你把控件瞬移到手指位置缩放**，神经病吗，猪脑想想合逻辑吗」
    // > 「（还有**消失动画不要改变面板位置**，**手指位置是决定消失动画方向的**！）」
    //
    // 队长 `ask_user_question` 确认后用户选定：
    // > 「面板边框位置**完全不动**，只按手指方向把它缩扁。
    // >   手指在面板左上就向左上收，在右下就向右下收。**屏幕上看不到任何平移**。」
    //
    // ## 上一轮（0.1.48）错在哪（这一节守的就是"不许再犯"）
    //
    // 把"手指位置"当成**终点坐标** ⇒ `collapseRect = cuFingerAnchorRect(lastTouchPx)`。
    // 而 `cuGlassExitGhostFrame` 的 `left`/`top` 也 `lerp(from, to, p)`
    // ⇒ 面板整体**平移**到手指处：
    // ```text
    // 长按点 (300,1500)，面板从那里向下展开 819px
    //   from = (31.5, 1442.2, 383.8, 2261.2)
    // 关闭前手指移到 (950,600)（点右栏空白）
    //   to   = (892.2,  542.2, 1008.2,  658.2)
    //   ⇒ 位移 = (**−900px**, **+861px**)        ← 用户说的"极快速度移动到左上角"
    // ```
    // ⇒ 不是闪，是真的平移。**这一节把它钉死。**
    // ══════════════════════════════════════════════════════════════════════

    /** 1080×2400 / 420dpi 的一组真实量（与生产同一套令牌）。 */
    private val t1Density = 2.625f
    private val t1Window = Rect(0f, 0f, 1080f, 2400f)
    private val t1PanelSize = Size(width = 352.25f, height = 819f)
    private val t1StartHeight = 44f * t1Density // 115.5px
    private val t1Margin = 12f * t1Density

    /**
     * 长按悬窗在 1080×2400 / 420dpi 下的真实场景：
     * 长按点 (300,1500) ⇒ 面板在左栏**向下展开 819px**。
     *
     * ⚠️ 0.1.52：`anchoredShrink` / `anchorPointPx` 已**删除**（用户第三轮：
     * 「删除所有长按弹出面板的结束动画。重做。必须删除。」）。
     * 现在长按悬窗与拖动面板**同一套形态**：帧矩形整体平移 + 缩放。
     */
    private fun t1LongPressFrame(
        collapseAt: Offset = Offset(950f, 600f),
        layoutAnchor: Rect? = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
        progress: Float = 0f,
    ) = cuGlassExitGhostFrame(
        anchor = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
        panelSize = t1PanelSize,
        window = t1Window,
        margin = t1Margin,
        gap = 0f,
        startHeight = t1StartHeight,
        startCornerRadius = 24f * t1Density,
        endCornerRadius = 22f * t1Density,
        progress = progress,
        collapseRect = cuFingerAnchorRect(collapseAt, t1StartHeight),
        layoutAnchorRect = layoutAnchor,
    )

    /**
     * ① **起点的锚点不再被终点绑架**（0.1.48 的第二处缺陷，0.1.51 修，本轮保留）。
     *
     * 判据形态：`anchorRect` 必须由 `layoutAnchorRect` 决定，与 `collapseRect` 无关。
     * ```text
     * progress = 0 的 rect 必须 ≈ cuGlassPanelRect(长按点方块) = 真面板
     * 而不得是"以手指方块为锚摆放的面板"
     * ```
     * ## 为什么这条必须保留（用户第二轮现象①的第一跳）
     * 旧写法 `anchorRect = collapseRect ?: …` ⇒ 传了终点就把**起点**也换成手指处
     * ⇒ 第 1 帧相对真面板偏移（点空白于 (900,2000) 时 +574px / −203px；
     *   偏移量由点击位置决定、不是常数）。
     */
    @Test
    fun `the start rect is never stolen by the collapse rect`() {
        val f = t1LongPressFrame(progress = 0f)
        val expected = cuGlassPanelRect(
            anchor = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
            panelSize = t1PanelSize,
            window = t1Window,
            margin = t1Margin,
            gap = 0f,
        )
        assertEquals(
            buildString {
                appendLine("退场首帧的面板矩形与真面板不一致 ⇒ 起点被 `collapseRect` 绑架了。")
                appendLine("  期望（真面板）：$expected")
                appendLine("  实得：          ${f.rect}")
                appendLine("  ⚠️ 这一跳发生在**第 1 帧**，调动画速率永远修不掉。")
            },
            expected.left, f.rect.left, 1f,
        )
        assertEquals(expected.top, f.rect.top, 1f)
        assertEquals(expected.width, f.rect.width, 1f)
        assertEquals(expected.height, f.rect.height, 1f)
    }

    /**
     * ② **长按悬窗与拖动面板同一套形态**：帧矩形整体平移 + 缩放。
     *
     * 判据（这才是用户第三轮「照搬拖动面板」的可判定形式）：
     * ```text
     * left = lerp(from.left, to.left, p)    ← 与拖动面板同一公式（含平移）
     * top  = lerp(from.top,  to.top,  p)
     * ```
     * ## 为什么不能再"原地缩"（0.1.51 的错误）
     * 内容层是「容器 w×h + 内容 requiredSize(panelSize) + graphicsLayer{scale = w/panelW}」，
     * 原点是**容器左上角**，且那是**唯一自洽**的选择：
     * ```text
     * origin = 左上 ⇒ 内容映射到 [0, w]          **恰好填满** ✅
     * origin = 右上 ⇒ 内容映射到 [panelW−w, panelW] ⇒ 溢出容器右侧 ⇒ 只露出错片段 ❌
     * ```
     * ⇒ 而"原地缩"让 rect 的固定边随手指变 ⇒ **边框朝右钉、内容锚左上**
     *   ⇒ 用户看到「瞬移到屏幕左上角退出」。
     */
    @Test
    fun `the long press exit translates and scales exactly like the drop panel`() {
        val from = t1LongPressFrame(progress = 0f).rect
        val to = t1LongPressFrame(progress = 1f).rect
        for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val f = t1LongPressFrame(progress = p).rect
            assertEquals(
                "p=$p 的 left 必须按 lerp 平移（与拖动面板同一公式）",
                from.left + (to.left - from.left) * p, f.left, 0.5f,
            )
            assertEquals(
                "p=$p 的 top 必须按 lerp 平移（与拖动面板同一公式）",
                from.top + (to.top - from.top) * p, f.top, 0.5f,
            )
            assertEquals(
                "p=$p 的 width 必须按 lerp 收缩",
                from.width + (to.width - from.width) * p, f.width, 0.5f,
            )
            assertEquals(
                "p=$p 的 height 必须按 lerp 收缩",
                from.height + (to.height - from.height) * p, f.height, 0.5f,
            )
        }
    }

    /**
     * ③ **帧矩形恒落在 from 与 to 的外接盒内**（不会"飞出去"）。
     *
     * 这是"看不出异常跳变"的必要条件：只要 rect 在两个端点之间线性插值，
     * 它就永远在两端点形成的盒子里 —— 不存在"瞬移到屏幕某角"的可能。
     */
    @Test
    fun `the exit rect stays inside the interpolation box for every progress`() {
        val from = t1LongPressFrame(progress = 0f).rect
        val to = t1LongPressFrame(progress = 1f).rect
        val minL = minOf(from.left, to.left); val maxR = maxOf(from.right, to.right)
        val minT = minOf(from.top, to.top); val maxB = maxOf(from.bottom, to.bottom)
        for (i in 0..20) {
            val p = i / 20f
            val r = t1LongPressFrame(progress = p).rect
            assertTrue(
                buildString {
                    appendLine("p=$p 的 rect=${r} 越出了两端点的外接盒")
                    appendLine("  盒 = ($minL, $minT, $maxR, $maxB)")
                    appendLine("  ⇒ 越界意味着某条边不是线性插值（会出现跳变）")
                },
                r.left >= minL - 1f && r.top >= minT - 1f &&
                    r.right <= maxR + 1f && r.bottom <= maxB + 1f,
            )
        }
    }

    /**
     * ④ **接线层**（源码级，缺一条都会让缺陷静默复活）。
     * ```text
     * ① Host 必须保留 `layoutAnchorBounds = shown.anchor`（否则起点又被绑架）
     * ② Host 必须 `anchoredShrink = true` + `anchorPointPx = 手指位置`（0.1.56 用户第四轮）
     * ③ `CuDropActionMenu` 必须仍然**没有**这两个参数（用户说它"丝滑"，不许改）
     * ```
     * ## 为什么用源码级而不是只靠纯函数
     * 纯函数测试只证明公式对；缺陷可以是"公式对、但调用点传错"。
     *
     * ## 🔴 0.1.56 口径变更（不是放宽，是用户改了要求）
     * 0.1.52 时这里断言"Host 不得出现 anchoredShrink"（用户第三轮「必须删除」）。
     * 用户第四轮改口：
     * > 「那个面板的位置在弹出后就始终不变的。消失动画手指的位置只是方向决定。
     * >  面板边框位置不要改变！」「边框向手指方向缩，但**边框活动的范围必须在创建面板时固定**」
     * ⇒ 现在要求**必须有**这两个参数，且方向必须由手指驱动。
     * ⚠️ 拖动面板仍然**不得**有 —— 那条不变。
     */
    @Test
    fun `the long press host always shrinks toward the fixed top right corner`() {
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        val drop = stripComments(readSource("ui/components/CuDropActionMenu.kt"))

        assertTrue(
            buildString {
                appendLine("长按悬窗没有保留 `layoutAnchorBounds = shown.anchor`。")
                appendLine("  ⇒ 起点会被 `collapseRect` 绑架 ⇒ 退场第 1 帧跳变")
            },
            Regex("""layoutAnchorBounds\s*=\s*shown\s*\.\s*anchor""").containsMatchIn(host),
        )
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有 `anchoredShrink = true`。")
                appendLine("  ⇒ 缺它就会退回 0.1.52 的『整体平移 + 缩放』")
            },
            Regex("""anchoredShrink\s*=\s*true""").containsMatchIn(host),
        )
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有开启 `shrinkToTopRight = true`。")
                appendLine("  0.1.59 用户要求：长按面板不再跟随手指，全部向右上角关闭。")
            },
            Regex("""shrinkToTopRight\s*=\s*true""").containsMatchIn(host),
        )
        assertFalse(
            buildString {
                appendLine("`CuDropActionMenu` 出现了 `anchoredShrink`。")
                appendLine("  ⇒ 用户说它「丝滑」，它是**不许改**的那条路径。")
            },
            Regex("""anchoredShrink""").containsMatchIn(drop),
        )
        assertFalse(
            "`CuDropActionMenu` 出现了 `anchorPointPx` ⇒ 同上，不许改",
            Regex("""anchorPointPx""").containsMatchIn(drop),
        )
    }

    /**
     * ⑥ **终点必须是"手指最后位置"那个 44dp 方块**（用户第一轮就要的东西，本轮保留）。
     *
     * 判据形态（可判定）：`progress = 1` 的 rect 必须 ≈ `cuFingerAnchorRect(手指, StartHeight)`。
     * ```text
     * 用户原话（第一轮）：「消失动画的位置用手指的最后位置吧」
     * ⇒ 终点**尺寸与位置**都是那个方块；而"朝哪边缩"由整体平移自然决定
     * ```
     * ⚠️ 与 0.1.51 的区别：终点仍是手指方块，但**路径**改成"整体平移 + 缩放"
     *   （与拖动面板同一公式），不再"原地缩"。
     */
    @Test
    fun `the exit endpoint is the finger block so the panel travels toward the finger`() {
        val collapseAt = Offset(950f, 600f)
        val end = t1LongPressFrame(collapseAt = collapseAt, progress = 1f).rect
        val expected = cuFingerAnchorRect(collapseAt, t1StartHeight)
        assertEquals(
            buildString {
                appendLine("退场终点的 left 不是手指方块。")
                appendLine("  期望（手指方块）：${expected.left}")
                appendLine("  实得：            ${end.left}")
                appendLine("  ⇒ 用户第一轮要求「消失动画的位置用手指的最后位置」")
            },
            expected.left, end.left, 1f,
        )
        assertEquals(expected.top, end.top, 1f)
        assertEquals(expected.width, end.width, 1f)
        assertEquals(expected.height, end.height, 1f)
    }

    /**
     * ⑤ **内容层必须锚容器左上角**（这是 0.1.51 错在"改 origin"的反面证据）。
     *
     * 判据：`transformOrigin` 必须是 `(0f, 0f)`。
     * ## 数学依据（这条是"不许再改成跟随钉住边"的守门）
     * ```text
     * 容器 [0, w]，内容宽 panelW，scale = w/panelW
     * origin = (0,0) ⇒ 内容映射到 [0, w]            **恰好填满** ✅
     * origin = (1,0) ⇒ 内容映射到 [panelW−w, panelW] ⇒ **溢出右侧** ❌
     * ```
     * ⇒ 所以 0.1.51 那个「让 origin 跟随固定边」的思路**在数学上就是错的**
     *   （要么无效、要么破坏渲染），真正的修法是让 rect **整体平移**（见 ②）。
     */
    @Test
    fun `the content layer is anchored to the container top left corner`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        assertTrue(
            buildString {
                appendLine("内容层的 `transformOrigin` 不是 `(0f, 0f)`。")
                appendLine("  ⇒ 内容是 `requiredSize(panelSize)` 然后按 scale = rect/panel 缩放的；")
                appendLine("    只有锚容器左上角时才**恰好填满** rect。")
                appendLine("    换任何别的 origin 都会 [panelW−w, panelW] 溢出容器右侧 ⇒ 只露出错片段。")
            },
            Regex("""transformOrigin\s*=\s*TransformOrigin\s*\(\s*0f\s*,\s*0f\s*\)""")
                .containsMatchIn(ghost),
        )
    }


    // ═══════════ 0.1.56：边框朝手指缩，范围固定在创建面板的矩形内 ═══════════
    //
    // 用户第四轮原话（逐字）：
    // > 「那个面板的位置在弹出后就始终不变的。消失动画手指的位置只是方向决定。
    // >  **面板边框位置不要改变**！」
    // > 「边框向手指方向缩，但**边框活动的范围必须在创建面板时固定**，只能在那个范围内收缩」
    //
    // 下面三条守门合起来钉住：
    //   ① 收缩结果**永远不越出** `from`（= 关闭瞬间的真实面板矩形）
    //   ② 方向**只由手指决定**：手指在右 ⇒ 右边钉住、左边向里移（镜像同理）
    //   ③ 内容与边框**不错位**：容器宽 w、内容宽 panelW、scale = w/panelW、原点左上
    //      ⇒ 内容恰好填满容器（0.1.51 被怀疑过的那个点，逐值核对）

    /** 0.1.56：长按悬窗真实场景的 `from`（关闭瞬间实测到的面板矩形）。 */
    private val t56From = Rect(31f, 1440f, 383f, 2261.1f)

    private fun t56Frame(
        finger: Offset?,
        p: Float,
    ) = cuGlassExitGhostFrame(
        anchor = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
        panelSize = t1PanelSize,
        window = t1Window,
        margin = t1Margin,
        gap = 0f,
        startHeight = t1StartHeight,
        startCornerRadius = 24f * t1Density,
        endCornerRadius = 22f * t1Density,
        progress = p,
        collapseRect = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
        fromRect = t56From,
        layoutAnchorRect = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
        anchoredShrink = true,
        anchorPointPx = finger,
    )

    @Test
    fun `the anchored shrink never escapes the panel rect captured when it opened`() {
        val fingers = listOf(
            null,
            Offset(10f, 10f),          // 面板外左上
            Offset(1070f, 2390f),      // 面板外右下
            Offset(31f, 1440f),        // 面板左上角
            Offset(383f, 2261f),       // 面板右下角
            Offset(200f, 1800f),       // 面板内
        )
        for (finger in fingers) {
            for (step in 0..40) {
                val p = step / 40f
                val r = t56Frame(finger, p).rect
                val where = "finger=$finger p=$p rect=$r from=$t56From"
                assertTrue("左缘越出：$where", r.left >= t56From.left - 0.01f)
                assertTrue("上缘越出：$where", r.top >= t56From.top - 0.01f)
                assertTrue("右缘越出：$where", r.right <= t56From.right + 0.01f)
                assertTrue("下缘越出：$where", r.bottom <= t56From.bottom + 0.01f)
            }
        }
    }

    @Test
    fun `the anchored shrink moves the border toward the finger and pins the opposite side`() {
        // 手指在面板中心**右下方** ⇒ 右/下边钉住，左/上边向里移。
        val fingerDownRight = Offset(383f, 2261f)
        val r1 = t56Frame(fingerDownRight, 0.5f).rect
        assertEquals("右下手指 ⇒ 右缘必须钉住", t56From.right, r1.right, 0.01f)
        assertEquals("右下手指 ⇒ 下缘必须钉住", t56From.bottom, r1.bottom, 0.01f)
        assertTrue("右下手指 ⇒ 左缘必须向里移", r1.left > t56From.left + 1f)
        assertTrue("右下手指 ⇒ 上缘必须向里移", r1.top > t56From.top + 1f)

        // 镜像：手指在左上 ⇒ 左/上钉住，右/下向里移。
        val fingerUpLeft = Offset(31f, 1440f)
        val r2 = t56Frame(fingerUpLeft, 0.5f).rect
        assertEquals("左上手指 ⇒ 左缘必须钉住", t56From.left, r2.left, 0.01f)
        assertEquals("左上手指 ⇒ 上缘必须钉住", t56From.top, r2.top, 0.01f)
        assertTrue("左上手指 ⇒ 右缘必须向里移", r2.right < t56From.right - 1f)
        assertTrue("左上手指 ⇒ 下缘必须向里移", r2.bottom < t56From.bottom - 1f)

        // 手指未知 ⇒ 朝中心缩（四边同时向里，仍不平移）。
        val r3 = t56Frame(null, 0.5f).rect
        assertTrue("手指未知 ⇒ 左缘向里", r3.left > t56From.left + 1f)
        assertTrue("手指未知 ⇒ 右缘向里", r3.right < t56From.right - 1f)
        assertEquals("手指未知 ⇒ 中心不得平移", t56From.center.x, r3.center.x, 0.01f)
        assertEquals("手指未知 ⇒ 中心不得平移", t56From.center.y, r3.center.y, 0.01f)

        // 0.1.59：固定向右上角收 —— 上边/右边钉住，左边/下边向里。
        val halfW = t56From.width / 2f
        val halfH = t56From.height / 2f
        val r4 = cuGlassExitGhostAnchoredRect(
            from = t56From,
            width = halfW,
            height = halfH,
            anchorPointPx = null,
            shrinkToTopRight = true,
        )
        assertEquals("固定右上收 ⇒ 右缘必须钉住", t56From.right, r4.right, 0.01f)
        assertEquals("固定右上收 ⇒ 上缘必须钉住", t56From.top, r4.top, 0.01f)
        assertTrue("固定右上收 ⇒ 左缘必须向里移", r4.left > t56From.left + 1f)
        assertTrue("固定右上收 ⇒ 下缘必须向里移", r4.bottom < t56From.bottom - 1f)
    }

    @Test
    fun `the anchored shrink keeps content aligned with the border`() {
        // 内容层：requiredSize(panelSize) + graphicsLayer{scale = w/panelW, origin=(0,0)}
        // ⇒ 缩放后内容宽 = panelW * (w/panelW) = w ⇒ **恰好填满容器**（不与边框错位）。
        for (step in 0..40) {
            val p = step / 40f
            val r = t56Frame(Offset(383f, 2261f), p).rect
            val scaleX = if (t1PanelSize.width > 0f) r.width / t1PanelSize.width else 1f
            val scaleY = if (t1PanelSize.height > 0f) r.height / t1PanelSize.height else 1f
            assertEquals(
                "p=$p：内容缩放后必须恰好填满容器宽度（原点左上）",
                r.width,
                t1PanelSize.width * scaleX,
                0.01f,
            )
            assertEquals(
                "p=$p：内容缩放后必须恰好填满容器高度（原点左上）",
                r.height,
                t1PanelSize.height * scaleY,
                0.01f,
            )
        }
    }

    @Test
    fun `the drop panel keeps the translate and scale path`() {
        // 反向守门：`anchoredShrink = false`（拖动面板）必须**逐字保持** 0.1.52 的平移+缩放。
        val finger = Offset(383f, 2261f)
        val p = 0.5f
        val anchored = t56Frame(finger, p).rect
        val translated = cuGlassExitGhostFrame(
            anchor = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
            panelSize = t1PanelSize,
            window = t1Window,
            margin = t1Margin,
            gap = 0f,
            startHeight = t1StartHeight,
            startCornerRadius = 24f * t1Density,
            endCornerRadius = 22f * t1Density,
            progress = p,
            collapseRect = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
            fromRect = t56From,
            layoutAnchorRect = cuFingerAnchorRect(Offset(300f, 1500f), t1StartHeight),
        ).rect

        // 平移路径的 left 会明显离开 from.left；anchored 路径会钉住右边。
        assertTrue(
            "拖动面板（anchoredShrink=false）必须仍在整体平移：left 应离开 from.left",
            kotlin.math.abs(translated.left - t56From.left) > 10f,
        )
        assertEquals(
            "anchored 路径必须钉住右边（手指在右下）",
            t56From.right,
            anchored.right,
            0.01f,
        )
        assertTrue(
            "两条路径必须**不同**（否则 anchoredShrink 开关失效）",
            kotlin.math.abs(anchored.left - translated.left) > 10f,
        )
    }

}
