package com.cufiles.ui.glass

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.cufiles.core.Capability
import com.cufiles.core.CapabilityDenial
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.PaneSideRef
import com.cufiles.ui.browser.FileContextMenuState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.yukonga.miuix.kmp.glass.GlassMotion

/**
 * **入场中途被打断**的守门（0.1.42 t2 用户第 2 项）。
 *
 * ## 它守的缺陷（用户原话）
 *
 * > 「长按文件夹/文件弹出的面板**如果在进入动画时打断动画就会有 bug**，你可以自己试试抓帧，
 * >  **等进入动画完全播放完毕后再关掉动画会好一点点**」
 *
 * ## 实测形态（0.1.42 / emulator-5554 / 10x 放慢 / `artifacts/t42-t2-evidence/`）
 *
 * ```text
 * f016（打断前最后一帧） w=258 h=514   ← 入场只播到约 60%（宽）
 * f017（打断后第一帧）   w=352 h=819   ← 🔴 一帧内跳成完整面板尺寸（+36%）
 * f018..f020           351→350→350    ← 之后逐帧正常收缩
 * ```
 *
 * ## 这个测试文件分三层（缺一层就有"绿但没用"的风险）
 *
 * | 层 | 测什么 | 抓得住什么 |
 * |---|---|---|
 * | ① 常量层 | `cuGlassEntrySettleNanos ≈ 257ms`（用**真库**的 `TargetBasedAnimation` 扫） | 库升级改弹簧 ⇒ 红 ⇒ 提醒"接手前提变了" |
 * | ② 模型层 | `cuGlassEntryPanelRect` 在实测帧上的**逐点误差** | 公式写错（两条弹簧混成一条、插值方向反了） |
 * | ③ 接线层 | Host / 幽灵层源码里真的把入场时长传下去了 | "公式对但没接上"（本轮反复出现的形态） |
 *
 * ## ⚠️ 为什么 ① 断言"当前值"而不是"期望值"
 *
 * 257ms 是**库 0.9.5-rc03 的行为**，不是本工程的常量。写死成"必须等于 257"
 * 会在库升级时红 —— 而**红得对**：我们的接手逻辑依赖这个数，变了就要复核。
 * 所以断言的是"≈257 ± 8ms"，并在失败信息里写清"这意味着什么"。
 */
class CuGlassEntryMotionTest {

    // ═══════════════════ ① 常量层：库的入场弹簧多快 ═══════════════════

    @Test
    fun `the entry bounds spring settles at about 257ms as measured on the real library`() {
        // 依据（javap -c 反编译 miuix-glass-android-0.9.5-rc03）：
        //   GlassTransformPopup.kt:627 → GlassMotion.transformBounds(Z)   ⇒ 尺寸
        //   GlassTransformPopup.kt:631 → GlassMotion.transformCenter(Z)    ⇒ 中心
        //   transformBounds(true) = folmeSpring(0.8, 0.4)  ⇒ stiffness = (2π/0.4)² = 246.74
        val spring = GlassMotion.transformBounds(true)
        assertEquals(
            "`transformBounds(true)` 的 dampingRatio 变了 —— 入场的速度曲线不再是我们复算的那条。",
            0.8f,
            spring.dampingRatio,
            0.001f,
        )
        assertEquals(
            buildString {
                appendLine("`transformBounds(true)` 的 stiffness 变了（期望 ≈246.74 = (2π/0.4)²）。")
                appendLine("  ⇒ 库升级改了入场弹簧 ⇒ `cuGlassEntryPanelRect` 的复算基准不再正确。")
                appendLine("  ⇒ 请复核：① `CuGlassEntryMotion.kt` 的 KDoc 里那串字节码位点是否还有效；")
                appendLine("           ② 下面那个 257ms 的期望值；")
                appendLine("           ③ 实机重跑一次'入场中途打断'的抓帧。")
            },
            (2 * Math.PI / 0.4).let { (it * it).toFloat() },
            spring.stiffness,
            0.5f,
        )

        val settleMs = cuGlassEntrySettleNanos / 1e6
        assertTrue(
            buildString {
                appendLine("入场弹簧到 0.995 用了 ${"%.1f".format(settleMs)}ms，与 257ms 差得太多。")
                appendLine("  ⇒ 这个数是**库的行为**，不是我们的常量：")
                appendLine("    `cuGlassEntryPanelRect` 用它把'入场走到哪了'换算成矩形。")
                appendLine("  ⇒ 若它变了而实机抓帧没跟着变 ⇒ 说明库内部不再用 `transformBounds(true)` 了，")
                appendLine("    那我们的复算基准就**整个错了**（不只是数值差）。")
            },
            settleMs > 249.0 && settleMs < 265.0,
        )
    }

    @Test
    fun `the entry center spring is faster than the bounds spring`() {
        // 这是"必须用两条弹簧"的**前提**：若两者一样快，一个标量就够，整条精确路径是多余的。
        //
        // 依据：GlassTransformPopup.kt:631 用 transformCenter(true) = folmeSpring(0.8, 0.25)
        //       ⇒ stiffness = (2π/0.25)² = 631.65（比尺寸的 246.74 大 2.56 倍）
        val bounds = GlassMotion.transformBounds(true)
        val center = GlassMotion.transformCenter(true)
        assertTrue(
            buildString {
                appendLine("入场中心弹簧（stiffness=${center.stiffness}）不比尺寸弹簧")
                appendLine("（stiffness=${bounds.stiffness}）快 —— 那'两条弹簧'的前提就不成立了。")
                appendLine("  ⇒ 若库真的改成同一条 ⇒ 精确路径可以退化成标量（更简单）")
                appendLine("  ⇒ 但**必须先实机复核**再简化，否则会静默退回 0.1.41 的跳变。")
            },
            center.stiffness > bounds.stiffness * 1.5f,
        )

        // 两条弹簧在同一时刻的进度差：入场 113ms（实测打断点）处必须显著
        val t = 113_000_000L
        val pB = cuGlassEntryBoundsProgress(t)
        val pC = cuGlassEntryCenterProgress(t)
        assertTrue(
            "入场 113ms 处 中心进度($pC) 必须明显领先 尺寸进度($pB) —— " +
                "否则'一个标量同时驱动两者'就够了，本文件的一半测试都是多余的。",
            pC - pB > 0.2f,
        )
    }

    // ═══════════════════ ② 模型层：与实测帧逐点吻合 ═══════════════════

    /**
     * 复算的矩形必须落在**实机抓到的帧**上。
     *
     * ## 数据来源（不是构造出来的）
     *
     * `artifacts/t42-t2-evidence/` 那一轮 1080×2400 全分辨率录制（`ent2.mp4`），
     * 逐帧用"面板背景色行带 + 列范围"量 bbox。锚点 = 手指 (300,590) 处的 44dp 方块
     * （`side = 44dp × 2.625 = 115.5px`），面板终态 = 354×824 @ (30,529)。
     *
     * ## 为什么只钉"中后段"三帧
     *
     * 入场**最初几帧**的面板还是半透明的，量 bbox 会把背景混进来（f020~f023 的 h 明显失真：
     * `pB(h)` 甚至算出负数）⇒ 那些帧**不能**当证据。从 f024（w=289）起 bbox 才稳定，
     * 而那一刻尺寸进度已经 0.73 ⇒ 恰好覆盖"打断最可能发生"的区间（用户是在看到面板
     * 开始出现之后才去点空白的）。
     */
    @Test
    fun `the recomputed rect matches the frames captured on the device`() {
        val anchor = Rect(
            left = 300f - 115.5f / 2f,
            top = 590f - 115.5f / 2f,
            right = 300f + 115.5f / 2f,
            bottom = 590f + 115.5f / 2f,
        )
        val panelSize = Size(354f, 824f)
        val window = Rect(0f, 0f, 1080f, 2400f)
        val margin = 31.5f
        val gap = 0f

        // 实测帧：(入场时刻 ms, x0, y0, x1, y1) —— 全分辨率，取自 ent2 逐帧 bbox
        val measured = listOf(
            Triple(138.2, 289, 630), // f024
            Triple(166.6, 315, 707), // f027
            Triple(206.1, 338, 778), // f032
        )
        // 实测 bbox 的左上角（上面只列了宽高，这里补全四个边）
        val measuredRects = listOf(
            listOf(65, 613, 354, 1243), // f024
            listOf(49, 588, 364, 1295), // f027
            listOf(36, 558, 375, 1335), // f032
        )

        var worst = 0f
        measured.forEachIndexed { i, (ms, w, h) ->
            val rect = cuGlassEntryPanelRect(
                anchor = anchor,
                panelSize = panelSize,
                window = window,
                margin = margin,
                gap = gap,
                elapsedNanos = (ms * 1e6).toLong(),
            )
            val (mx0, my0, mx1, my1) = measuredRects[i]
            val dw = Math.abs(rect.width - w)
            val dh = Math.abs(rect.height - h)
            val dx = Math.abs(rect.left - mx0)
            val dy = Math.abs(rect.top - my0)
            worst = maxOf(worst, dw, dh, dx, dy)
            assertTrue(
                buildString {
                    appendLine("入场 ${ms}ms 处复算的矩形与实机帧差得太多：")
                    appendLine("  复算 w=${rect.width} h=${rect.height} 左上=(${rect.left}, ${rect.top})")
                    appendLine("  实测 w=$w h=$h 左上=($mx0, $my0)")
                    appendLine("  ⇒ 差 dw=$dw dh=$dh dx=$dx dy=$dy（要求每边 <12px）")
                    appendLine()
                    appendLine("  ⚠️ 这个断言钉的是**库的几何模型**（两条弹簧 + 中心/尺寸分别插值）。")
                    appendLine("     若库升级后它红了，不要调大阈值 —— 先核对 `CuGlassEntryMotion.kt`")
                    appendLine("     KDoc 里那串 `javap` 位点是否还对得上。")
                },
                dw < 12f && dh < 12f && dx < 12f && dy < 12f,
            )
        }
        assertTrue("三层数据点里最差的一边是 ${worst}px（实测复算整体误差 ≤5px）", worst < 12f)
    }

    @Test
    fun `the recomputed rect starts at the anchor and ends at the settled panel`() {
        val anchor = Rect(100f, 400f, 216f, 516f)
        val panelSize = Size(594f, 400f)
        val window = Rect(0f, 0f, 1080f, 2400f)

        // ① 起点：elapsed = 0 ⇒ 恰好是锚点方块（"从手指长出来"的数学形式）
        val at0 = cuGlassEntryPanelRect(anchor, panelSize, window, 31f, 0f, 0L)
        assertEquals("入场第 0 帧的宽度必须等于锚点宽度（不是 0 —— 零面积会'凭空炸开'）", anchor.width, at0.width, 0.01f)
        assertEquals("入场第 0 帧的高度必须等于锚点高度", anchor.height, at0.height, 0.01f)
        assertEquals("入场第 0 帧必须与锚点重合（左缘）", anchor.left, at0.left, 0.01f)
        assertEquals("入场第 0 帧必须与锚点重合（顶缘）", anchor.top, at0.top, 0.01f)

        // ② 终点：入场**真正播完**（进度 = 1）⇒ **必须逐字等于** `cuGlassPanelRect`
        //    ⚠️ 这一条是"交班零残差"的全部依据：两者若不相等，播完再关也会跳。
        //
        //    ⚠️ 注意用 **1 秒**而不是 `cuGlassEntrySettleNanos`：后者是"到 0.995"的时刻，
        //    按定义还差 0.5% 行程（594px 面板上约 3px）⇒ 拿它当"精确终点"是错的断言。
        //    生产路径也不会那样用：Host 在**播完**（≥ 阈值）时传 `null`
        //    ⇒ 幽灵层直接用 `cuGlassPanelRect` ⇒ 零残差。见 Host 里 `entryElapsedNanos` 的注释。
        val settledRect = cuGlassPanelRect(anchor, panelSize, window, 31f, 0f)
        val atEnd = cuGlassEntryPanelRect(
            anchor, panelSize, window, 31f, 0f, 1_000_000_000L,
        )
        assertEquals("入场播完后的左缘必须与幽灵层 progress=0 完全一致", settledRect.left, atEnd.left, 0.01f)
        assertEquals("入场播完后的顶缘必须与幽灵层 progress=0 完全一致", settledRect.top, atEnd.top, 0.01f)
        assertEquals("入场播完后的宽度必须与幽灵层 progress=0 完全一致", settledRect.width, atEnd.width, 0.01f)
        assertEquals("入场播完后的高度必须与幽灵层 progress=0 完全一致", settledRect.height, atEnd.height, 0.01f)

        // ③ 阈值那一刻的残差必须有界（这是"0.995 够不够"的量化答案）
        val atThreshold = cuGlassEntryPanelRect(
            anchor, panelSize, window, 31f, 0f, cuGlassEntrySettleNanos,
        )
        val residualW = Math.abs(atThreshold.width - settledRect.width)
        val residualH = Math.abs(atThreshold.height - settledRect.height)
        assertTrue(
            "阈值时刻的尺寸残差 (${residualW}, ${residualH})px 超出预期（应 < 0.6% 行程）。" +
                " 若这个数变大 ⇒ 0.995 这个阈值不再够用 ⇒ 幽灵层起点会明显偏小。",
            residualW < settledRect.width * 0.006f && residualH < settledRect.height * 0.006f,
        )
    }

    @Test
    fun `the entry rect grows monotonically in size`() {
        // 尺寸必须**单调增**（入场是"长大"，不是"抖"）。
        // ⚠️ 位置**不**要求单调：两条弹簧的相位不同，中心会先冲过去再回来（过冲），
        //    那是库的真实行为 —— 断言位置单调反而是错的（会红在一个正确的实现上）。
        val anchor = Rect(100f, 400f, 216f, 516f)
        val panelSize = Size(594f, 400f)
        val window = Rect(0f, 0f, 1080f, 2400f)
        val samples = (0..30).map { i ->
            cuGlassEntryPanelRect(
                anchor, panelSize, window, 31f, 0f,
                (i * cuGlassEntrySettleNanos / 30),
            )
        }
        for (i in 1 until samples.size) {
            assertTrue(
                "入场第 ${i}/30 个采样点宽度变小了（${samples[i - 1].width} → ${samples[i].width}）" +
                    " ⇒ 复算方向反了",
                samples[i].width >= samples[i - 1].width - 0.01f,
            )
            assertTrue(
                "入场第 ${i}/30 个采样点高度变小了 ⇒ 同上",
                samples[i].height >= samples[i - 1].height - 0.01f,
            )
        }
    }

    // ═══════════════════ ③ 接线层：真的接上了吗 ═══════════════════

    private val repoRoot: java.io.File = java.io.File("..")
        .takeIf { java.io.File(it, "app/src/main").exists() } ?: java.io.File(".")

    private fun readSource(relative: String): String {
        val f = java.io.File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    /** 剥掉注释（避免"注释里的反例"让判据误报）。 */
    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    @Test
    fun `the host passes the entry elapsed time down to the ghost`() {
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        // ⚠️ 必须钉**完整表达式**，不能只钉 `entryElapsedNanos\s*=`。
        //
        // 本测试初版就是后者，而变异「把实参改成 `null`」**照样全绿**（我实测过）：
        // ```
        // entryElapsedNanos = null,                                   ← 匹配到了
        // ⇒ 接线被切断，测试仍然绿 —— 本工程反复出现的"存在但没接上"假绿
        // ```
        // 现钉：右侧必须是 `entryElapsedNanosAtDismiss` 经 `takeIf { exactEntryHandover }`。
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有把入场时长**真正**传给幽灵层。")
                appendLine("  要求形态：`entryElapsedNanos = entryElapsedNanosAtDismiss.takeIf { exactEntryHandover }`")
                appendLine("  ⇒ 若右侧是 `null`（或任何常量），接线等于没接 ⇒ 幽灵层永远按'终态矩形'接手")
                appendLine("  ⇒ 入场中途关闭时**一帧跳大 36%** —— 正是用户报的")
                appendLine("    「在进入动画时打断动画就会有 bug」")
            },
            Regex(
                """entryElapsedNanos\s*=\s*entryElapsedNanosAtDismiss\s*\.\s*takeIf\s*\{\s*exactEntryHandover\s*\}""",
            ).containsMatchIn(host),
        )
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有在入场开始时重置计时器（`entryClock.reset()`）。")
                appendLine("  ⇒ 上一轮残留的 elapsed 会让新一轮入场**一上来就被判成播完**")
                appendLine("  ⇒ 修复静默失效，且实机表现与改前完全一样（最难查的那种）")
                appendLine("  ⚠️ 0.1.48 t1：只能有**一处** reset，且必须在 `if (!sameEntry)` 内")
                appendLine("     （改前还有一处**无条件**的，会把计时打回 0 —— 见 CuGlassExitGhostTest）")
            },
            Regex("""if\s*\(\s*!\s*sameEntry\s*\)\s*entryClock\s*\.\s*reset\s*\(\s*\)""")
                .containsMatchIn(host),
        )
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有用**帧时钟**推进入场计时（`withFrameNanos`）。")
                appendLine("  ⇒ 用挂钟时间会在掉帧时与动画的实际推进量错开")
                appendLine("  ⇒ 接手时又跳一下（而且只在卡顿时出现 —— 最难复现的那一类）")
            },
            host.contains("withFrameNanos"),
        )
        // ⚠️ 反向守门：入场计时**不得**用 System.nanoTime / currentTimeMillis。
        assertFalse(
            buildString {
                appendLine("`FileContextMenuHost` 用挂钟时间给入场计时了（`System.nanoTime` / `currentTimeMillis`）。")
                appendLine("  ⇒ 与库的帧时钟不同源 ⇒ 掉帧时相位错开")
                appendLine("  ⇒ 必须用 `withFrameNanos`")
            },
            Regex("""System\s*\.\s*(nanoTime|currentTimeMillis)""").containsMatchIn(host),
        )
    }

    @Test
    fun `the ghost honours the entry start rect when one is supplied`() {
        val ghost = stripComments(readSource("ui/glass/CuGlassExitGhost.kt"))
        // ⚠️ 必须钉**完整表达式**，不能只钉 `cuGlassEntryPanelRect(` / `fromRect =`。
        //
        // 本测试初版就是后者，而变异「把 `entryElapsedNanos?.let` 改成 `null?.let`」
        // **照样全绿**（我实测过）：
        // ```
        // fromRect = (null as Long?)?.let { elapsed -> cuGlassEntryPanelRect(…) }   ← 两条都匹配
        // ⇒ 精确路径永远不生效，测试仍然绿
        // ```
        // 现钉：`fromRect` 的右侧必须由 `entryElapsedNanos` 驱动。
        assertTrue(
            buildString {
                appendLine("`CuGlassExitGhost` 收到了 `entryElapsedNanos` 却没用它算起点矩形。")
                appendLine("  要求形态：`fromRect = entryElapsedNanos?.let { elapsed -> cuGlassEntryPanelRect(…) }`")
                appendLine("  ⇒ 参数接上了、行为没变 —— 正是本轮反复出现的'接线了但没生效'")
            },
            Regex(
                """fromRect\s*=\s*entryElapsedNanos\s*\?\.\s*let\s*\{[\s\S]{0,120}?cuGlassEntryPanelRect\s*\(""",
            ).containsMatchIn(ghost),
        )
        assertTrue(
            "`cuGlassExitGhostFrame` 的 `fromRect` 形参没有真正参与起点计算（`fromRect ?: cuGlassPanelRect(…)`）",
            Regex("""from\s*=\s*fromRect\s*\?:\s*cuGlassPanelRect\s*\(""").containsMatchIn(ghost),
        )

        // 纯函数层：fromRect 真的会改变 progress=0 的矩形，且 progress=1 不受影响
        val anchor = Rect(100f, 400f, 216f, 516f)
        val panelSize = Size(594f, 400f)
        val window = Rect(0f, 0f, 1080f, 2400f)
        val narrow = Rect(150f, 500f, 400f, 900f)
        val withOverride = cuGlassExitGhostFrame(
            anchor, panelSize, window, 31f, 0f, 116f, 63f, 58f, 0f, null, narrow,
        )
        val withoutOverride = cuGlassExitGhostFrame(
            anchor, panelSize, window, 31f, 0f, 116f, 63f, 58f, 0f, null, null,
        )
        assertEquals("传了 fromRect 之后 progress=0 的宽度必须用它", narrow.width, withOverride.rect.width, 0.01f)
        assertEquals("传了 fromRect 之后 progress=0 的顶缘必须用它", narrow.top, withOverride.rect.top, 0.01f)
        assertTrue(
            "不传 fromRect 时应当仍是终态矩形（否则 0.1.41 的行为被无声改掉）",
            withoutOverride.rect.width > narrow.width,
        )
        val endWith = cuGlassExitGhostFrame(
            anchor, panelSize, window, 31f, 0f, 116f, 63f, 58f, 1f, null, narrow,
        )
        val endWithout = cuGlassExitGhostFrame(
            anchor, panelSize, window, 31f, 0f, 116f, 63f, 58f, 1f, null, null,
        )
        assertEquals(
            "fromRect 只能改**起点**：progress=1（收回哪里）必须完全不受影响",
            endWithout.rect,
            endWith.rect,
        )
    }

    @Test
    fun `the drop action menu keeps the old behaviour with no entry handover`() {
        // 用户原话：「（长按后拖动那个动画倒是没问题）」⇒ 松手面板**不得**受影响。
        val drop = stripComments(readSource("ui/components/CuDropActionMenu.kt"))
        assertFalse(
            buildString {
                appendLine("松手面板（`CuDropActionMenu`）也被接上了入场接手（`entryElapsedNanos`）。")
                appendLine("  ⇒ 用户明确说'长按后拖动那个动画倒是没问题' ⇒ 那一处不该动。")
                appendLine("  ⇒ 若确实需要（它也会被入场打断），必须**先实机抓帧**证明它也有同样的跳变。")
            },
            Regex("""entryElapsedNanos\s*=""").containsMatchIn(drop),
        )
    }

    @Test
    fun `the entry clock is not reset by an async capability refill`() {
        // 🔴 0.1.42 t2：`openForEntry` 的能力是**异步回填**的
        //    （`scope.launch { … openFor = current.copy(caps = …) }`）
        //    ⇒ 回填那一刻 `OpenMenu` 换了实例 ⇒ `LaunchedEffect(menu)` 重启。
        //    若重启时无条件 `reset()`，入场计时归零 ⇒ 面板实际长到 0.8 而系统以为 0.1
        //    ⇒ 打断时按"0.1 的矩形"接手 ⇒ **跳变（方向相反，同样刺眼）**。
        //
        // 这条是**行为层**：直接驱动 `CuGlassEntryClock`，证明"不重置就保留"。
        val clock = CuGlassEntryClock()
        clock.reset()
        clock.tick(1_000_000_000L)
        clock.tick(1_120_000_000L) // 入场走到 120ms
        val before = clock.elapsedNanos
        assertEquals("入场应记为 120ms", 120_000_000L, before)
        // 能力回填：**不调 reset()**，只是继续喂下一帧
        clock.tick(1_136_000_000L)
        assertEquals(
            "能力回填后入场计时必须**连续**（不能被 reset 打回 0）",
            136_000_000L,
            clock.elapsedNanos,
        )

        // 接线层：Host 必须**按身份**决定是否 reset，不能无条件 reset。
        val host = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            buildString {
                appendLine("`FileContextMenuHost` 没有按 entry 身份决定是否重置入场计时。")
                appendLine("  ⇒ 能力异步回填时 `LaunchedEffect(menu)` 会重启并 `reset()`")
                appendLine("  ⇒ 入场计时被打回 0 ⇒ 打断时按'几乎还没长'的矩形接手 ⇒ 反向跳变")
                appendLine("  ⚠️ 0.1.48 t1：必须是**这一种**形态，且全文件只有这一处 reset ——")
                appendLine("     改前还有一处无条件 `entryClock.reset()` 抢在它前面，把它作废了。")
            },
            Regex("""if\s*\(\s*!\s*sameEntry\s*\)\s*entryClock\s*\.\s*reset\s*\(\s*\)""")
                .containsMatchIn(host),
        )
        assertTrue(
            "`OpenMenu` 缺少 `entryKey()` —— 无法区分'新一次入场'与'同一次展开的能力回填'",
            Regex("""fun\s+entryKey\s*\(\s*\)\s*:\s*String""").containsMatchIn(host),
        )
        assertTrue(
            "身份必须含 `slot`（两栏可能有同一个 id）",
            Regex("""append\s*\(\s*slot\s*\.\s*name\s*\)""").containsMatchIn(host),
        )
        assertTrue(
            "身份必须含 `currentDir`（同 id 在不同目录下是不同条目）",
            Regex("""append\s*\(\s*currentDir\s*\)""").containsMatchIn(host),
        )
        // 反向：身份**不得**把 caps 算进去（那是"同一次展开内会变"的字段）
        assertFalse(
            buildString {
                appendLine("`entryKey()` 把 `caps` / `targetCaps` 算进身份了。")
                appendLine("  ⇒ 那正是能力回填会变的字段 ⇒ 每次回填都会被判成'新一次入场'")
                appendLine("  ⇒ 本函数彻底失效（等价于无条件 reset）")
            },
            Regex("""append\s*\(\s*caps\b|append\s*\(\s*targetCaps\b""").containsMatchIn(host),
        )

        // ── 🔴 另一半：**退场窗口内再长按同一条目**也必须重置 ──────────────────
        //
        // 可达时序（我自查发现的，不是验收报的）：
        // ```
        // t=0ms    长按 A ⇒ open 分支 ⇒ reset() ⇒ elapsed 增长
        // t=100ms  点空白 ⇒ menu=null ⇒ 进 null 分支（600ms delay 期间 lastEntryKey 仍非 null）
        // t=200ms  又长按**同一个 A** ⇒ open 分支
        //           · 只按身份判 ⇒ sameEntry=true ⇒ 不 reset ⇒ elapsed 仍 100ms（陈旧）
        //           · 而库的入场是"从退场停在哪重新长"（退场 180ms 已落定 ⇒ 实际从 0 起）
        //           ⇒ 我们以为 40%，实际 0% ⇒ 幽灵层比真面板**大** ⇒ 反向跳变
        // ```
        assertTrue(
            buildString {
                appendLine("`sameEntry` 只判了身份，没有判'这一次 open 之前是否经历过 exit'。")
                appendLine("  ⇒ 退场窗口内（<600ms）再长按**同一条目**会被误判成'能力回填'")
                appendLine("  ⇒ 不重置入场计时 ⇒ 用陈旧 elapsed 接手 ⇒ 反向跳变")
            },
            Regex("""lastEntryKey\s*==\s*menu\s*\.\s*entryKey\s*\(\s*\)\s*&&\s*!\s*sawExitSinceOpen""")
                .containsMatchIn(host),
        )
        assertTrue(
            buildString {
                appendLine("`sawExitSinceOpen` 没有在进退场分支时**立刻**置 true。")
                appendLine("  ⇒ 若等 600ms delay 之后才置，退场窗口内再长按仍会被误判")
            },
            Regex("""sawExitSinceOpen\s*=\s*true""").containsMatchIn(host),
        )
        // ⚠️ 顺序守门：置位必须发生在 `delay(BackdropReleaseDelayMillis)` **之前**
        //    （否则退场窗口内的那次 open 看不到它）
        //
        // ⚠️ 锚点必须是**代码**而不是注释：本测试上面调用了 `stripComments`，
        //    注释全被剥掉了（初版用 `// 退场：` 当锚点 ⇒ 必然找不到）。
        run {
            val setIdx = host.indexOf("sawExitSinceOpen = true")
            val delayIdx = host.indexOf("BackdropReleaseDelayMillis")
            assertTrue(
                buildString {
                    appendLine("找不到 `sawExitSinceOpen = true`（setIdx=$setIdx）。")
                    appendLine("  ⇒ 退场分支的标志没有置位 ⇒ 退场窗口内再长按同一条目会误判成'能力回填'")
                },
                setIdx >= 0,
            )
            assertTrue(
                buildString {
                    appendLine("`sawExitSinceOpen = true` 没有出现在 `delay(BackdropReleaseDelayMillis)` **之前**。")
                    appendLine("  ⇒ 退场窗口内（delay 还没结束）再长按就看不到这个标志")
                    appendLine("  ⇒ 那一整类时序仍然会跳")
                    appendLine("    setIdx=$setIdx delayIdx=$delayIdx")
                },
                delayIdx >= 0 && setIdx < delayIdx,
            )
        }
    }

    @Test
    fun `the settled threshold is 0_995 and not 0_99`() {
        // 队长裁决：阈值取 0.995 而不是 0.99，理由是"1% 的宽度差在 354px 面板上 ≈2.4px 可见"。
        // 这条测试钉住那个决定 —— 否则下一个人会觉得 0.99 "差不多"就改了。
        assertEquals(0.995f, CuGlassEntryMotionMetrics.SettledThreshold, 0.0001f)

        // 且它必须真的在"离终态还差一点点"的位置 —— 不能是 0.5（那会让"播完"变成"播一半"）
        assertTrue(
            "阈值必须贴近 1（否则'已播完'会判得太早，退回跳变）",
            CuGlassEntryMotionMetrics.SettledThreshold > 0.98f,
        )
        assertTrue(
            "阈值必须是**严格小于 1**（否则弹簧的过冲永远达不到，'播完'永不成立 ⇒ 每次关闭都走精确路径）",
            CuGlassEntryMotionMetrics.SettledThreshold < 1f,
        )
    }

    @Test
    fun `the clock freezes at the last frame once ticking stops`() {
        // 关闭那一刻读到的是"最后一帧的 elapsed" —— 这是 `entryElapsedNanosAtDismiss` 的正确性前提。
        val clock = CuGlassEntryClock()
        clock.reset()
        assertEquals("reset 之后必须是 0", 0L, clock.elapsedNanos)
        clock.tick(1_000_000_000L) // 第一帧 = 起点
        assertEquals("第一帧喂进去时 elapsed 应为 0（它定义了起点）", 0L, clock.elapsedNanos)
        clock.tick(1_050_000_000L) // +50ms
        assertEquals("第二帧应记为 50ms", 50_000_000L, clock.elapsedNanos)
        val frozen = clock.elapsedNanos
        // 不再 tick ⇒ 值必须停住（没有后台推进）
        assertEquals("不再喂帧时 elapsed 必须冻结", frozen, clock.elapsedNanos)
        assertFalse("50ms 远未播完", clock.settled)

        // 播完之后 tick 应返回 false（调用点据此停掉帧循环）
        val settled = clock.tick(1_000_000_000L + cuGlassEntrySettleNanos + 1_000_000L)
        assertFalse("入场播完后 `tick` 必须返回 false（否则帧循环永不停止）", settled)
        assertTrue("播完后 `settled` 必须为 true", clock.settled)

        // reset 必须能清干净（否则下一次入场一上来就被判成播完）
        clock.reset()
        assertEquals("reset 必须把 elapsed 清零", 0L, clock.elapsedNanos)
        assertFalse("reset 之后不应再是 settled", clock.settled)
    }

    @Test
    fun `exact handover is chosen only while the entry is still running`() {
        assertTrue(
            "入场没开始时（elapsed=0）必须走精确路径 —— 那正是最坏情形（真面板还是个小方块）",
            cuGlassExitGhostNeedsExactEntryHandover(0L),
        )
        assertTrue(
            "入场 113ms（实测打断点）必须走精确路径",
            cuGlassExitGhostNeedsExactEntryHandover(113_000_000L),
        )
        assertFalse(
            "入场播完后必须**不走**精确路径（走旧的标量语义，保证 0.1.41 行为不退化）",
            cuGlassExitGhostNeedsExactEntryHandover(cuGlassEntrySettleNanos),
        )
        assertFalse(
            "没有入场信息时（null）必须不走精确路径（松手面板等调用点）",
            cuGlassExitGhostNeedsExactEntryHandover(null),
        )
    }

    /**
     * 🔴 **0.1.48 t4：`entryKey()` 的**行为层**守门（不是正则）**。
     *
     * ## 它补的洞（队长 0.1.48 裁决批准加这一条）
     *
     * 上面 `the entry clock is not reset by an async capability refill` 钉的是
     * `entryKey()` 的**源码形态**：`fun entryKey(): String` 存在、含 `slot.name`/`currentDir`、
     * 且**不含** `caps`。但形态断言抓不到下面这类错误 ——
     *
     * ```kotlin
     * append(currentDir)          // ← 若是 FileLocation 的 toString 里带可变字段，恒变
     * append(entry?.id ?: "")     // ← 哨兵值写成 "" ⇒ 目录菜单与"id 恰为空串的条目"撞车
     * ```
     * 它们**全部通过**正则断言，却让 `sameEntry` 在能力回填时判成 `false`
     * ⇒ 又走回"无条件 reset"的老路（根因①原样复现），而测试**全绿**。
     *
     * ## 为什么能做成行为层（JVM 够得着）
     *
     * `OpenMenu` / `Slot` / `FileEntry` / `FileLocation` / `PaneSideRef` **都是 public**
     * ⇒ 不需要 Compose、不需要 Android，直接构造两个实例比 `entryKey()` 即可。
     *
     * ## 判据的来源（不是"我觉得该这样"）
     *
     * `openForEntry` 的回填是 `openFor = current.copy(caps = caps, targetCaps = targetCaps)`
     * ⇒ **只有** `caps` / `targetCaps` 会变。所以"回填前后 entryKey 必须相同"
     * 是那句话的**直接推论**，而不是额外的设计约定。
     */
    @Test
    fun `entryKey is stable across a capability refill and changes for a new entry`() {
        val slot = Slot.LEFT
        val dir = FileLocation.LocalPath("/sdcard/Download")
        val otherDir = FileLocation.LocalPath("/sdcard/Documents")
        val entry = FileEntry(
            id = "id-alpha",
            name = "alpha.bin",
            path = "/sdcard/Download/alpha.bin",
            isDirectory = false,
            size = 1024L,
            lastModified = 0L,
            hidden = false,
        )

        // ⚠️ 形参不能叫 `entry`：会遮蔽外层 `entry`，Kotlin 判成"默认值引用自己"
        //    （实测编译错：Parameter 'entry' is uninitialized here）
        fun menu(
            entryOverride: FileEntry? = entry,
            caps: Map<FileAction, Capability> = emptyMap(),
            targetCaps: Capability? = null,
            currentDir: FileLocation = dir,
            slot: Slot = Slot.LEFT,
        ) = FileContextMenuState.OpenMenu(
            slot = slot,
            entry = entryOverride,
            anchor = Rect(100f, 400f, 216f, 516f),
            caps = caps,
            targetCaps = targetCaps,
            dirCaps = emptyMap(),
            targetPane = PaneSideRef.RIGHT,
            currentDir = currentDir,
            targetDir = otherDir,
        )

        val before = menu()

        // ── 判据①：能力回填（只有 caps / targetCaps 变）⇒ 身份**必须不变** ──────────
        //
        // 这是根因① 的正向守门：若这里变成 false，`sameEntry` 就判错
        // ⇒ `if (!sameEntry) entryClock.reset()` 会把计时打回 0 ⇒ 幽灵层首帧小一圈。
        val refilled = menu(
            caps = mapOf(
                FileAction.COPY to Capability(allowed = true),
                FileAction.DELETE to Capability(allowed = false, denial = CapabilityDenial.NOT_IMPLEMENTED),
            ),
            targetCaps = Capability(allowed = true),
        )
        assertEquals(
            buildString {
                appendLine("能力回填后 `entryKey()` 变了 ⇒ `sameEntry` 判成 false")
                appendLine("  ⇒ `if (!sameEntry) entryClock.reset()` 会把入场计时**打回 0**")
                appendLine("  ⇒ 幽灵层首帧比真面板小一圈再补长 = 用户报的「抽一下」")
                appendLine("  ⚠️ 回填只改 caps / targetCaps（见 openForEntry 的 current.copy）")
            },
            before.entryKey(),
            refilled.entryKey(),
        )

        // ── 判据②：三个身份字段各自**必须**参与（缺一个就会误判成"同一次展开"）──────
        assertTrue(
            "换 slot（另一栏的同一个 id）必须算**新一次**展开 —— 远端/SAF 的 id 不保证全局唯一",
            before.entryKey() != menu(slot = Slot.RIGHT).entryKey(),
        )
        assertTrue(
            "换 currentDir（同 id 在不同目录下是不同条目）必须算**新一次**展开",
            before.entryKey() != menu(currentDir = otherDir).entryKey(),
        )
        assertTrue(
            "换 entry.id 必须算**新一次**展开",
            before.entryKey() != menu(
                entryOverride = entry.copy(id = "id-beta"),
            ).entryKey(),
        )

        // ── 判据③：目录菜单（entry == null）不得与"某个条目"撞车 ────────────────
        //
        // ⚠️ 这条钉的是**哨兵值**：改前若用 `entry?.id ?: ""`，而某个条目的 id 恰为空串，
        //    两者就会得到同一个 key ⇒ 从目录菜单切到该条目时被判成"同一次展开"
        //    ⇒ 不 reset ⇒ 用陈旧 elapsed 接手 ⇒ 反向跳变。
        val dirMenu = menu(entryOverride = null)
        assertTrue(
            "目录菜单的身份与'条目'的身份重合了（哨兵值选得不好）",
            dirMenu.entryKey() != before.entryKey(),
        )
        assertEquals(
            "同一目录的两次目录菜单必须是**同一个**身份（否则每次都会重置计时 ⇒ 入场永远从头播）",
            dirMenu.entryKey(),
            menu(entryOverride = null).entryKey(),
        )
        // 极端情形：id 恰为空串的条目 —— 不得与"目录菜单"撞车
        assertTrue(
            buildString {
                appendLine("`entryKey()` 的哨兵值与「id 为空串的条目」撞车了。")
                appendLine("  ⇒ 从目录菜单切到该条目会被误判成'同一次展开' ⇒ 不重置 ⇒ 反向跳变")
            },
            dirMenu.entryKey() != menu(entryOverride = entry.copy(id = "")).entryKey(),
        )

        // ── 判据④：同一份输入必须**稳定**（不得含 hashCode / 随机 / 时间）────────────
        //
        // `LaunchedEffect(menu)` 重启时会**重新算一次**；若 key 每次不同，
        // 每次重启都会判成"新一次入场" ⇒ 等价于无条件 reset（根因①原样复现）。
        assertEquals(
            "同一份输入的 `entryKey()` 必须可重复（不得含 hashCode / 时间 / 随机）",
            before.entryKey(),
            menu().entryKey(),
        )
    }

    @Test
    fun `the entry rect used at handover is never larger than the settled panel`() {
        // 结构性保证：入场任何时刻的矩形都不能比终态**大** ——
        // 否则"接手"会变成"先长大再收"，即我们本来要修的那个症状。
        val anchor = Rect(100f, 400f, 216f, 516f)
        val panelSize = Size(594f, 400f)
        val window = Rect(0f, 0f, 1080f, 2400f)
        val settled = cuGlassPanelRect(anchor, panelSize, window, 31f, 0f)
        for (i in 0..40) {
            val t = (i * cuGlassEntrySettleNanos / 40)
            val r = cuGlassEntryPanelRect(anchor, panelSize, window, 31f, 0f, t)
            // 允许弹簧过冲（阻尼比 0.8 ⇒ 过冲约 1.5%），但不允许"显著更大"
            assertTrue(
                "入场 ${t / 1_000_000}ms 处的宽度 ${r.width} 比终态 ${settled.width} 大太多 " +
                    "⇒ 接手会变成'先长大再收'（正是要修的症状）",
                r.width <= settled.width * 1.03f,
            )
        }
    }
}
