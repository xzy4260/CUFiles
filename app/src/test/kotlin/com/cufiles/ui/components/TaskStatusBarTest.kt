package com.cufiles.ui.components

import com.cufiles.ui.Dimens
import com.cufiles.ui.browser.FileContextMenuState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 任务状态栏的**纯函数** + 状态模型守门（0.1.35 t66 立，**0.1.41 t3 按用户新裁决改断言**）。
 *
 * ## 🔴 0.1.41：用户**改了口径**，断言跟着改（不是放宽，是换判据）
 *
 * | 轮次 | 用户原话 | 文案 |
 * |---|---|---|
 * | 0.1.35 t66 | 「**当前运行 x 个任务**」「**当前没有任务在运行**」 | 旧 |
 * | **0.1.41 第 4 条** | 「**任务那个你修改下文案，简写点**」 | **新：`运行 N` / `空闲`** |
 *
 * **⇒ 0.1.35 那两条"逐字一致"的断言已被用户显式推翻。**
 * 同一用户、更晚的指令、明确的变更动词（"修改下文案，简写点"）。
 * 若有人拿旧断言来质疑，请让他读 `taskStatusLabel` 的 KDoc（那里记了两轮原话）。
 *
 * ⚠️ 断言**没有变松**：仍然逐字比对两个状态的完整字符串，
 * 只是期望值换成了用户这一轮要的那一版。用例**条数不减**。
 *
 * ## 为什么这些必须是纯函数断言
 *
 * 文案是用户**逐字给过又逐字改过**的东西。若写成内联三元表达式，
 * "文案是否与用户要求一致"就无法自动检查 —— 而这类偏差**不会报错**，
 * 只会让用户觉得"我要的不是这个"。⇒ 抽成纯函数后可以直接比对字符串。
 *
 * ## 另一半：多任务状态模型
 *
 * 改前 `running` 是单值，两次传输互相覆盖；第一个跑完还会把第二个的记录一起清空。
 * 这些是**纯数据行为**，不依赖 Compose ⇒ 可以在这里直接钉住。
 */
class TaskStatusBarTest {

    // ═══════════════════════ 判据①②：两种状态的文案

    /**
     * 无任务 ⇒ **「空闲」**（0.1.41 用户"简写点"）。
     *
     * 为什么"空闲"比"无任务"好：用户想知道的是"**有没有在忙**"——那是**状态**，
     * 不是计数；"无任务"读起来像"任务不存在/功能没做"。
     */
    @Test
    fun `no tasks shows the exact wording the user asked for`() {
        assertEquals(
            "⚠️ 无任务时的文案必须是 0.1.41 用户要的「空闲」" +
                "（0.1.35 的「当前没有任务在运行」已被 0.1.41「简写点」推翻）",
            "空闲",
            taskStatusLabel(0),
        )
    }

    /**
     * 有任务 ⇒ **「运行 N」**（0.1.41 用户"简写点"）。
     *
     * 为什么保留动词「运行」：只留数字（`2`）会丢掉"这是任务数"这个信息，
     * 而图标（refresh）本身不足以说明那几个是什么。
     */
    @Test
    fun `one or more tasks shows the running count`() {
        assertEquals("「运行 1」", "运行 1", taskStatusLabel(1))
        assertEquals("「运行 2」", "运行 2", taskStatusLabel(2))
        assertEquals("「运行 5」", "运行 5", taskStatusLabel(5))
    }

    @Test
    fun `the label switches exactly at zero`() {
        // 边界：0 与 1 之间必须换文案（否则"运行 0"这种病态文案会出现）
        assertFalse(
            "0 个任务时渲染了「运行 0」—— 病态文案（应显示「空闲」）",
            taskStatusLabel(0).contains("运行 0"),
        )
        assertEquals("0 与 1 之间必须换文案", "空闲", taskStatusLabel(0))
        assertEquals("1 个任务必须是「运行 1」", "运行 1", taskStatusLabel(1))
        // 极端：多任务时数字必须跟着变，不能是常量。
        assertEquals("运行 12", taskStatusLabel(12))
        assertTrue(
            "「运行 N」里的 N 必须来自参数（否则文案是常量）",
            taskStatusLabel(12) != taskStatusLabel(1),
        )
    }

    // ═══════════════════════ 进度文案：不得显示假进度

    @Test
    fun `task status never renders numeric percentage`() {
        // 0.1.80：用户要求不显示数字百分比；只显示阶段 + 当前文件名（无文件名只显示阶段）。
        val label = taskProgressLabel(phase = "扫描中", currentName = "a.txt")
        assertFalse("⚠️ 任务状态不得出现数字百分比", label.contains("%"))
        assertEquals("扫描中 · a.txt", label)

        val copying = taskProgressLabel(phase = "正在复制", currentName = "b.txt")
        assertFalse("正在复制状态也不得显示数字百分比", copying.contains("%"))
        assertEquals("正在复制 · b.txt", copying)
    }

    @Test
    fun `known progress only shows phase without numeric percent`() {
        val label = taskProgressLabel(phase = "写入中", currentName = "b.txt")
        assertEquals("写入中 · b.txt", label)
        assertFalse("不得显示 42% 之类的数字百分比", label.contains("42%") || label.contains("%"))
    }

    @Test
    fun `blank current name falls back to the phase alone`() {
        assertEquals("扫描中", taskProgressLabel(phase = "扫描中", currentName = ""))
    }

    // ═══════════════════════ 文案常量

    @Test
    fun `the terminating label is wording that does not claim cancellation is done`() {
        // 队长裁决：`job.cancel()` 是协作式的，会有"点了但还在跑一会儿"的窗口。
        // ⇒ 文案必须是「正在终止…」（进行时），**不能**是「已终止」（完成时）。
        //   后者会在窗口期内**说谎**。
        assertTrue(
            "⚠️ 终止中的文案必须是进行时「正在终止…」。",
            TaskStatusMetrics.TerminatingLabel.contains("正在"),
        )
        assertFalse(
            "⚠️ 终止中的文案不能声称已完成（「已终止」会在协作式窗口内说谎）。",
            TaskStatusMetrics.TerminatingLabel.contains("已终止"),
        )
    }

    // ═══════════════════════ 图标缩小（用户两次强调）

    @Test
    fun `the status icon is smaller than the icon default`() {
        // 用户原话两次强调「注意缩小处理」。`CuIcon` 默认 24dp。
        assertTrue(
            "⚠️ 图标 ${TaskStatusMetrics.IconSize} 不小于 CuIcon 默认的 24dp —— " +
                "用户要求「注意缩小处理」，24dp 会抢过文案。",
            TaskStatusMetrics.IconSize.value < 24f,
        )
    }

    // ═══════════════════════ 源码级：两态图标 + 可点

    private val repoRoot: File = File("..").takeIf { File(it, "app/src/main").exists() }
        ?: File(".")

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    private fun readSource(relative: String): String {
        val f = File(repoRoot, "app/src/main/kotlin/com/cufiles/$relative")
        assertTrue("源码文件不存在：${f.absolutePath}", f.exists())
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun `the status row switches icon by whether anything is running`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        // ── 0.1.42 t1：从"两态 if/else"变成"三档 when" ─────────────────────
        //
        // ## 断言口径为什么改（不是放宽，是**用户加了要求**）
        //
        // 0.1.41 及以前：`if (count > 0) refresh else check` —— 两态，静态图标。
        // 0.1.42 用户原话：「任务**进行中时加载图标是动态的**，**完成后勾勾是动画出来的**等」
        // ⇒ 勾勾要"是动画出来的"，就必须能区分「刚完成」与「一直空闲」，
        //   而"结束"有三档（成功/取消/失败）⇒ 图标也必须三档
        //   ⇒ 原来的 `if/else` 在结构上**装不下**这个需求，改成 `when` 是必然。
        //
        // ⚠️ 这条仍然钉"图标由**任务数**切换"这个本质：
        //   `count > 0 -> refresh` 必须逐字在。若有人把转圈去掉，这条会红。
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `count > 0 -> CuSymbols.refresh`：")
                appendLine("  ⇒ 用户要求任务进行中显示**动态的**加载图标（转圈），必须由任务数切换。")
            },
            Regex("""count\s*>\s*0\s*->\s*CuSymbols\.refresh""").containsMatchIn(src),
        )
        // 空闲/完成态仍必须是**勾勾**（不能换成别的符号 —— 用户要的是"勾勾"）。
        assertTrue(
            "⚠️ 找不到 `CuSymbols.check`：用户原话是「完成后**勾勾**是动画出来的」",
            Regex("""CuSymbols\.check""").containsMatchIn(src),
        )
        // 三档结果态必须都在（判据⑧⑨：取消/失败不得与成功共用同一张脸）。
        assertTrue(
            "⚠️ 取消态没有独立图标（应 `CuSymbols.cancel`）—— 判据⑧",
            Regex("""TaskResultPhase\.Cancelled\s*->\s*CuSymbols\.cancel""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 失败态没有独立警示图标（应 `CuSymbols.statusError`）—— 判据⑨",
            Regex("""TaskResultPhase\.Failed\s*->\s*CuSymbols\.statusError""").containsMatchIn(src),
        )
    }

    @Test
    fun `the whole status area is clickable even when idle`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        // 无任务时仍可点：否则是"假沉默"（本工程已踩过四次的形态）。
        assertTrue(
            "⚠️ 状态栏的点击回调不见了 —— 点击区域必须能弹面板（判据③）。",
            Regex("""onClick\s*=\s*\{\s*popupGuard\?\.opened\(\)\s*onOpenChange\(true\)\s*\}""").containsMatchIn(src),
        )
        assertFalse(
            buildString {
                appendLine("⚠️ 状态栏的 clickable 被 `enabled = count > 0` 门控了：")
                appendLine("  ⇒ 无任务时点了没反应 = **假沉默**")
                appendLine("  ⇒ 用户说的是「点击这里弹出悬浮面板」，没说「有任务才弹」。")
            },
            Regex("""enabled\s*=\s*count\s*>\s*0""").containsMatchIn(src),
        )
    }

    @Test
    fun `the panel cancels by id and shows the terminating state`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        assertTrue(
            "⚠️ 终止没有走 `state.cancelOperation(id)` —— 判据⑤「真终止」不成立。",
            Regex("""state\.cancelOperation\(op\.id\)""").containsMatchIn(src),
        )
        assertTrue(
            buildString {
                appendLine("⚠️ 没有读 `state.terminatingIds`：")
                appendLine("  ⇒ 用户点终止后看不到「正在终止…」⇒ 表现为「点了没反应」。")
            },
            Regex("""terminatingIds""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 点任务行没有调 `onOpenDetail(op.id)` —— 判据⑥ 的入口缺失。",
            Regex("""onOpenDetail\(op\.id\)""").containsMatchIn(src),
        )
    }

    @Test
    fun `the panel uses the miuix glass morph panel instead of hand rolling a popup`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))

        // ── 0.1.37 t4：容器从 `CuDialog` 换成 `CuGlassMorphPanel` ────────────────
        //
        // 用户原话：「任务面板重做，**没有 Miuix 感**」。
        //
        // ## 为什么 `CuDialog` 会"没有 Miuix 感"（根因是语义层级，不是配色）
        //
        // | | `CuDialog`（库 `OverlayDialog`） | `CuGlassMorphPanel`（`GlassTransformPopup`） |
        // |---|---|---|
        // | 语汇 | 居中卡片 = **系统对话框** | 从锚点长出来 = **锚点面板** |
        // | 遮罩 | `enableWindowDim = true` ⇒ **整屏压暗** | **无遮罩** |
        // | 材质 | 纯色 background | AGSL 玻璃（模糊 + bloom 描边） |
        //
        // 任务面板只是"看一眼任务"的**次级面板**，把整屏压暗会读成
        // "当前页面被阻塞、要你做个决定" ⇒ **把一个"看一眼"做成"阻塞确认"**。
        //
        // ## 这条守门钉什么
        //
        // 1. 玻璃路径**必须**用 `CuGlassMorphPanel`（与长按面板同源 ⇒ 同族观感）；
        // 2. 面板必须由 root 层宿主直接组合（0.1.59 起不再经
        //    `CuGlassMenuRegistrar` —— 登记项的 render lambda 在 show 翻转时
        //    不会重组合，库收不到 false ⇒ 退场不播）；
        //    因此这里钉 `CuTaskPanelHost`（`Scaffold.popupHost` 的整屏宿主）；
        // 3. **不得**把 `CuDialog` 当主路径 —— 它只允许作为 API≤32 的退化路径。
        assertTrue(
            buildString {
                appendLine("⚠️ 任务面板没有用 `CuGlassMorphPanel`：")
                appendLine("  ⇒ 用户说「没有 Miuix 感」，而本工程已认可的三处面板")
                appendLine("    （长按 / 松手 / 三点菜单）全部是 GlassTransformPopup")
            },
            Regex("""CuGlassMorphPanel\s*\(""").containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 没有 `CuTaskPanelHost`（root 层宿主）⇒ 面板会因坐标被二次解释而长到别处",
            Regex("""CuTaskPanelHost\s*\(""").containsMatchIn(src),
        )
        // 反向：不得出现自绘浮层（会丢掉库的进出场动画）。
        assertFalse(
            buildString {
                appendLine("⚠️ 出现了自绘浮层（`Popup(` / `Dialog(`）：")
                appendLine("  ⇒ 用户明确要求用组件库，自绘会丢掉库的进出场动画")
            },
            Regex("""\b(androidx\.compose\.ui\.window\.)?Popup\s*\(""").containsMatchIn(src),
        )
        // `CuDialog` 只允许出现在**退化路径**里：
        // 判据 = 它必须在 `else` 分支（`CuGlassEnv.Available` 之外）。
        val dialogAt = src.indexOf("CuDialog(")
        val envAt = src.indexOf("CuGlassEnv.Available")
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `CuGlassEnv.Available` 的三态判据：")
                appendLine("  ⇒ API≤32 没有 RuntimeShader，玻璃不可用 ⇒ 必须有退化路径")
                appendLine("  ⇒ 且不能把 `CuDialog` 当主路径（那正是用户报的『没有 Miuix 感』）")
            },
            envAt >= 0,
        )
        assertTrue(
            buildString {
                appendLine("⚠️ `CuDialog` 出现在三态判据**之前**（位置 $dialogAt vs $envAt）：")
                appendLine("  ⇒ 说明它可能是主路径 ⇒ 用户会继续看到那个『没有 Miuix 感』的居中卡片")
            },
            dialogAt < 0 || dialogAt > envAt,
        )
    }

    // ═════════════ 0.1.37 t4：退场走**库弹簧**（不走幽灵层）⇒ 结构上不会闪

    /**
     * **判据⑧（新增）**：退场必须继续组合 600ms，让库自己播退场弹簧。
     *
     * ## 为什么这条是"不闪"的结构保证
     *
     * 0.1.37 t3 的实测结论：`CuGlassExitGhost` 幽灵层的面板尺寸是**推算**的
     * （`itemCount × 行高`），推算与实际不符 ⇒ **交班第 1 帧跳变** ⇒ 用户看到「闪一下」。
     *
     * 而任务面板**恰好推算不了**：
     * ```text
     * · 每行是「标题 + 进度文案」两行文字 + 进度条 ⇒ 行高与菜单行（40dp 单行）不等
     * · 状态文案长度**随进度变化**（"42% · 写入中" vs "扫描中 · a.txt"）
     * · 任务数量**动态**（1~N 条）
     * ```
     * ⇒ 用幽灵层必然估错 ⇒ 必然重蹈 t3 的"闪"。
     * ⇒ 所以这里**继续组合 + show=false**，让库播自己的退场弹簧 —— **没有"交班"那一刻**。
     */
    @Test
    fun `the panel is kept composed during exit so the library plays its own spring`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))

        // ① 必须有"退场后延迟收起"的窗口，且时长与长按悬窗**同源**。
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `BackdropReleaseDelayMillis` 的退场收尾：")
                appendLine("  ⇒ `show` 一置 false 组件就离开组合 ⇒ 库的退场弹簧一帧都不播")
                appendLine("  ⇒ 用户看到硬切（这正是 0.1.33 t56 在长按面板上修过的同一个缺陷）")
            },
            Regex("""BackdropReleaseDelayMillis""").containsMatchIn(src),
        )
        // ② 必须有"继续组合"的开关（keepAlive/canCompose 之类），且被真正使用。
        assertTrue(
            buildString {
                appendLine("⚠️ 没有「退场期继续组合」的开关（keepAlive）：")
                appendLine("  ⇒ 退场期组件会被摘掉 ⇒ 库的弹簧播不了")
            },
            Regex("""keepAlive""").containsMatchIn(src),
        )
        // ③ **不得**走幽灵层（那会重蹈 t3 的尺寸推算缺陷）。
        assertFalse(
            buildString {
                appendLine("⚠️ 任务面板用了 `CuGlassExitGhost` 幽灵层：")
                appendLine("  ⇒ 幽灵层的尺寸是**推算**的（itemCount × 行高）")
                appendLine("  ⇒ 而本面板行是'两行文字 + 进度条'、文案长度随进度变、任务数动态")
                appendLine("  ⇒ 必然估错 ⇒ 交班第 1 帧跳变 ⇒ 就是用户报的「闪一下」")
                appendLine("  ⇒ 应保持'继续组合 + show=false'让库播自己的弹簧")
            },
            Regex("""CuGlassExitGhost\s*\(""").containsMatchIn(src),
        )
    }

    /**
     * 判据⑨（新增）：信息栏右半字号必须与左侧信息栏**落差 ≤1 档**。
     *
     * ## 为什么
     *
     * 0.1.37 t1 把左半压到 **10sp**（`Dimens.infoBarFontSize`），而右半原用
     * `footnote1`(**13sp**) ⇒ 落差 3sp ⇒ 同一行里右半明显偏大。
     *
     * 队长裁决（原话）：「左右在同一行，**字号档位差超过 1 档会破坏"同一行"的读感**」
     * ⇒ 右半降到 `footnote2`(**11sp**)，落差回到 1sp。
     */
    @Test
    fun `the status bar label is one type scale above the left info bar`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        // 右半的状态文案必须用 footnote2（11sp），不再用 footnote1（13sp）。
        assertTrue(
            buildString {
                appendLine("⚠️ 信息栏右半的状态文案没有用 `footnote2`（11sp）：")
                appendLine("  ⇒ 左侧信息栏已被 t1 压到 10sp，右半若仍用 footnote1(13sp)")
                appendLine("  ⇒ 同一行里落差 3sp ⇒ 右半读起来明显偏大，破坏「同一行」的读感")
            },
            Regex("""taskStatusLabel\(count\)[\s\S]{0,120}?footnote2""").containsMatchIn(src),
        )
        assertFalse(
            "⚠️ 状态文案仍用 `footnote1`(13sp) ⇒ 与左侧 10sp 落差 3sp（队长裁决要求 ≤1 档）",
            Regex("""taskStatusLabel\(count\)[\s\S]{0,120}?footnote1""").containsMatchIn(src),
        )
    }

    // ═════════════ 0.1.42 t1：「完成后勾勾是动画出来的」——何时播、播什么

    /**
     * **判据⑤（核心）**：「刚完成」只能由"有任务 → 0"这条**边沿**触发。
     *
     * ## 这条是整项的地基，先说清为什么
     *
     * 勾勾出现在**没有任务**时 —— 那是一个**稳定状态**。而用户要的是
     * 「完成后勾勾是**动画出来**的」，指的是"刚完成"这个**瞬时事件**。
     * 两者若不分开：
     * ```text
     * 把动画绑在 count == 0 上 ⇒ 每次重组都播一遍
     *   （信息栏每点一下、每滚一下都会重组）
     *   ⇒ 勾勾一直在抽搐 ⇒ 比不做动画更糟
     * ```
     * ⇒ 必须绑在边沿上，而且**边沿判定必须能被单测钉住**（这是本类新增的纯函数）。
     */
    @Test
    fun `the celebrate edge fires only when the count drops to zero`() {
        // ① 真正的"刚完成"：有任务 → 0。
        assertTrue(
            "有任务跑完后归零 ⇒ 必须判定为「刚完成」（否则勾勾永远不播动画）",
            taskStatusJustFinished(previousCount = 1, count = 0),
        )
        assertTrue("多任务全部结束同样是一条边沿", taskStatusJustFinished(previousCount = 3, count = 0))

        // ② **一直空闲**必须恒假 —— 这是判据⑤的落点。
        assertFalse(
            "⚠️ 一直空闲（0→0）被判成「刚完成」⇒ 每次重组都会重播勾勾动画 ⇒ 抽搐",
            taskStatusJustFinished(previousCount = 0, count = 0),
        )
        // ③ 只是重组、任务数没变 ⇒ 不得重播。
        assertFalse(
            "任务数没变（1→1）却判定为「刚完成」⇒ 动画会在每个任务运行期间反复播",
            taskStatusJustFinished(previousCount = 1, count = 1),
        )
        // ④ 新任务开始 ⇒ **不庆祝**。
        assertFalse(
            "任务数从 0 变多（0→3）被判成「刚完成」⇒ 新任务刚开始就在庆祝，方向反了",
            taskStatusJustFinished(previousCount = 0, count = 3),
        )
        // ⑤ 两个都在跑但数量变了 ⇒ 也不是"完成"。
        assertFalse(taskStatusJustFinished(previousCount = 1, count = 2))
    }

    /**
     * **判据⑧⑨（队长加严）**：结果态必须**三档**，取消/失败不得与成功共用一份"庆祝"。
     *
     * ## 用户可见的行为差别
     *
     * ```text
     * DONE      → 勾勾 + 弹入（弹簧 0.55→1）           ← 用户要的「勾勾是动画出来的」
     * CANCELLED → 叉号 + 淡入（缩放锁死 1）             ← 用户自己停的，不庆祝
     * FAILED    → 警示图标 + 淡入（缩放锁死 1）         ← 没传成，更不能庆祝
     * ```
     * 若三档压成"成功/成功"两档，取消和失败都会弹一下勾勾 ⇒ **动效在说谎**
     * （它说"成了"，而事实是"你停了"/"它坏了"）。
     */
    @Test
    fun `the result phase keeps done cancelled and failed apart`() {
        assertEquals(
            "DONE ⇒ 成功档",
            TaskResultPhase.Done,
            taskResultPhaseOf(FileContextMenuState.FinishedKind.DONE),
        )
        assertEquals(
            "⚠️ CANCELLED 被归进了成功档 ⇒ 用户主动取消会看到庆祝动画（说谎）",
            TaskResultPhase.Cancelled,
            taskResultPhaseOf(FileContextMenuState.FinishedKind.CANCELLED),
        )
        assertEquals(
            "⚠️ FAILED 被归进了成功档 ⇒ 传输失败会看到庆祝动画（说谎）",
            TaskResultPhase.Failed,
            taskResultPhaseOf(FileContextMenuState.FinishedKind.FAILED),
        )
        // 拿不到快照时按成功处理（绝大多数任务是成功的；见 `taskResultPhaseOf` 的 KDoc）。
        assertEquals(
            "拿不到终态快照时应保守按成功档（否则绝大多数成功都没有动画）",
            TaskResultPhase.Done,
            taskResultPhaseOf(null),
        )
        // 三档必须**互不相同**（防"映射成了同一个值"这种退化）。
        assertEquals(
            "三个结果态必须是三个不同的值",
            3,
            setOf(
                taskResultPhaseOf(FileContextMenuState.FinishedKind.DONE),
                taskResultPhaseOf(FileContextMenuState.FinishedKind.CANCELLED),
                taskResultPhaseOf(FileContextMenuState.FinishedKind.FAILED),
            ).size,
        )
    }

    /**
     * **判据⑩**：结果窗口必须在 1.2s 后**回到常态**。
     *
     * ## 为什么这必须是行为断言（而不是"看起来有 delay"）
     *
     * 若结果态一直挂着：
     * ```text
     * 失败后一直显示警示图标 ⇒ 用户读成"一直在失败" ⇒ 新的谎
     * 完成后一直显示勾勾   ⇒ 与"空闲"无法区分 ⇒ 等于没做
     * ```
     * ⇒ 而"1.2s"这个数与详情弹窗**同源**（`TransferDetailHoldMillis`），
     *   两个界面用同一个节奏，不会出现"详情还在走完的窗口里、信息栏已经说空闲"。
     */
    @Test
    fun `the result window returns to idle after the same hold as the detail panel`() {
        assertEquals(
            "⚠️ 结果窗口时长与详情弹窗的完成态持有时间不同源：用户此刻同时看两个界面，" +
                "节奏不一致会出现「详情还在显示结果、信息栏已说空闲」的自相矛盾",
            TransferDetailHoldMillis,
            TaskStatusMetrics.ResultHoldMillis,
        )
        assertTrue(
            "结果窗口太长（${TaskStatusMetrics.ResultHoldMillis}ms）：结果态会变成常驻，用户读成持续状态",
            TaskStatusMetrics.ResultHoldMillis <= 2000L,
        )
        assertTrue(
            "结果窗口太短（${TaskStatusMetrics.ResultHoldMillis}ms）：弹入动画还没播完就回常态",
            TaskStatusMetrics.ResultHoldMillis >= 600L,
        )
    }

    /**
     * **判据③④**：转圈必须**真的在动**，勾勾必须**真的弹**出来 —— 且都写在**绘制期**。
     *
     * ## 为什么必须钉 `graphicsLayer` 的 lambda
     *
     * 本工程 0.1.40/0.1.41 反复记过同一条：**在组合期读动画值 ⇒ 每帧重组**。
     * 信息栏是**常驻**组件（用户停在某个目录时它也在屏上），若每帧重组整行，
     * 一个是耗电，另一个是会把同一行里其它状态也卷进逐帧重组。
     * `Modifier.graphicsLayer { rotationZ = spin.value }` 的 lambda 是**绘制期**执行
     * ⇒ 只重绘、不重组。
     *
     * ⚠️ 这条是**源码级**断言，但要钉的其实是性能契约（行为层面在 JVM 上测不到）。
     */
    @Test
    fun `the spinner and pop animations are read at draw time not compose time`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        // ① 旋转必须通过 graphicsLayer lambda 读（绘制期）。
        assertTrue(
            buildString {
                appendLine("⚠️ 找不到 `rotationZ = spin.value` 的绘制期读取：")
                appendLine("  ⇒ 用户要求「任务进行中时加载图标是动态的」")
                appendLine("  ⇒ 若改成 CuIcon 的 `rotation = spin.value` 参数（组合期读），")
                appendLine("    每帧都会重组整行信息栏")
            },
            Regex("""rotationZ\s*=\s*spin\.value""").containsMatchIn(src),
        )
        // ② 不能把动画值当**组合期参数**传进 CuIcon（那是逐帧重组）。
        assertFalse(
            buildString {
                appendLine("⚠️ 把动画值传进了 CuIcon 的 `rotation` 参数（组合期读 ⇒ 逐帧重组）：")
                appendLine("  ⇒ 必须写进 `Modifier.graphicsLayer { … }` 才是绘制期")
            },
            Regex("""rotation\s*=\s*(spin|appear|fade|pulse)\.value""").containsMatchIn(src),
        )
        // ③ 弹入：起始缩放必须真的小于 1，且用弹簧（否则读成"硬切"）。
        assertTrue(
            "起始缩放必须 < 1，否则「弹出来」这件事不存在：${TaskStatusMetrics.ResultPopFrom}",
            TaskStatusMetrics.ResultPopFrom < 0.9f,
        )
        assertTrue(
            "⚠️ 弹入动画没有用弹簧（找不到 `animateTo(1f, Motion.slotActivate())`）⇒ 读起来是硬切",
            Regex("""animateTo\(1f,\s*Motion\.slotActivate\(\)\)""").containsMatchIn(src),
        )
        // ④ 转圈必须匀速（LinearEasing）—— 变速会让 14dp 的小图标一顿一顿。
        assertTrue(
            "⚠️ 旋转不是匀速（应 LinearEasing）：14dp 小图标变速旋转会读成「抖」而不是「转」",
            Regex("""easing\s*=\s*LinearEasing""").containsMatchIn(src),
        )
    }

    /**
     * **判据⑦**：图标仍 14dp，且**动画不得改动布局**。
     *
     * ## 这条防的是"动画把行高/文案位置带跑"
     *
     * 缩放若作用在**布局**上（如 `Modifier.size(size * scale)`），图标变 0.55 倍时
     * 它占的位置也变小 ⇒ 右边文案会**左右抽动**，整条信息栏在动画期间像在呼吸。
     * 用户会读成"界面不稳"，而不是"图标在弹"。
     *
     * ⇒ 三个结构条件缺一不可：
     * 1. 图标外面套一个**固定 [TaskStatusMetrics.IconSize]** 的 Box（占位恒定）；
     * 2. 缩放/透明度/旋转都写在 `graphicsLayer`（**不影响测量**）；
     * 3. `IconSize` 仍是 `Dimens.infoBarTaskIconSize`（14dp，0.1.41 不得退化）。
     */
    @Test
    fun `the animated icon keeps a fixed 14dp slot so nothing shifts`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        // ① 固定尺寸的宿主 Box。
        assertTrue(
            buildString {
                appendLine("⚠️ 图标外面没有固定 ${TaskStatusMetrics.IconSize} 的 Box：")
                appendLine("  ⇒ 缩放动画会让图标占位跟着变 ⇒ 右边文案左右抽动")
            },
            Regex("""Box\([\s\S]{0,160}?Modifier\.size\(TaskStatusMetrics\.IconSize\)""")
                .containsMatchIn(src),
        )
        // ② 缩放确实写在 graphicsLayer 里（不是 size/scale 修饰符上）。
        assertTrue(
            "⚠️ 缩放没写在 graphicsLayer 里 ⇒ 会参与测量 ⇒ 布局跟着动",
            Regex("""scaleX\s*=\s*a""").containsMatchIn(src) &&
                Regex("""scaleY\s*=\s*a""").containsMatchIn(src),
        )
        // ③ 图标尺寸令牌不得退化（0.1.41 行为）。
        assertEquals(
            "⚠️ 图标尺寸退化了：必须仍是 Dimens.infoBarTaskIconSize（14dp）",
            Dimens.infoBarTaskIconSize,
            TaskStatusMetrics.IconSize,
        )
        assertTrue(
            "图标尺寸必须仍小于 24dp（用户两次强调「注意缩小处理」）：${TaskStatusMetrics.IconSize}",
            TaskStatusMetrics.IconSize.value < 24f,
        )
    }

    /**
     * **判据⑥**：任务数变化（1→2）要有过渡，且**不能**动布局。
     *
     * 用户这一轮要「细节多一些」。1→2 时整块毫无反应，读起来像"这个数字是死的"。
     * 一次 6% 的轻脉冲既不抢眼，又让用户确认"它确实更新了"。
     *
     * ⚠️ 脉冲同样必须走 `graphicsLayer`（scale 不参与测量）——
     *    否则这一格在 20dp 高的信息栏里会把整行顶高 1dp，上下间距跟着抖。
     */
    @Test
    fun `a count change pulses without moving the layout`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        assertTrue(
            "⚠️ 任务数变化（1→2）时没有任何过渡 —— 用户要「细节多一些」",
            Regex("""pulse\.animateTo\(TaskStatusMetrics\.PulseScale""").containsMatchIn(src),
        )
        assertTrue(
            "脉冲幅度必须在 1f 与 1.2f 之间（既看得出、又不抢眼）：${TaskStatusMetrics.PulseScale}",
            TaskStatusMetrics.PulseScale > 1f && TaskStatusMetrics.PulseScale < 1.2f,
        )
        assertTrue(
            "⚠️ 脉冲的 scale 没写在 graphicsLayer 里 ⇒ 会把行高顶起来",
            Regex("""scaleX\s*=\s*s""").containsMatchIn(src),
        )
    }

    /**
     * **判据⑧⑨的另一半（源码级）**：取消/失败**不得**走"弹入"那条语句。
     *
     * ## 为什么光有纯函数断言不够
     *
     * [the result phase keeps done cancelled and failed apart] 钉住了"映射对不对"，
     * 但**渲染层**完全可以映射对、却仍然对三档都弹一下（`appear.animateTo` 写在
     * 分支外面）。那正是本工程反复出现的"判据在、接线没接上"形态。
     * ⇒ 这条钉的是**分支结构**：弹入只允许出现在 `TaskResultPhase.Done` 分支里。
     */
    @Test
    fun `only the done branch runs the celebration pop`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        val popAt = src.indexOf("appear.animateTo(1f, Motion.slotActivate())")
        val doneAt = src.indexOf("TaskResultPhase.Done ->")
        val cancelledAt = src.indexOf("TaskResultPhase.Cancelled, TaskResultPhase.Failed ->")
        assertTrue("找不到弹入语句 ⇒ 「勾勾是动画出来的」没做", popAt >= 0)
        assertTrue("找不到 Done 分支", doneAt >= 0)
        assertTrue("找不到 取消/失败 分支", cancelledAt >= 0)
        // 弹入必须在 Done 分支之后、取消/失败分支之前（= 它属于 Done 那一段）。
        assertTrue(
            buildString {
                appendLine("⚠️ 庆祝弹入不在 `TaskResultPhase.Done` 分支里（位置 $popAt，")
                appendLine("   Done 在 $doneAt、取消/失败在 $cancelledAt）：")
                appendLine("  ⇒ 极可能对取消/失败也播了庆祝 ⇒ 动效在说谎（判据⑧⑨）")
            },
            popAt > doneAt && popAt < cancelledAt,
        )
        // 反例：取消/失败分支里**不得**再出现一次弹入（分支顺序判断的空子）。
        val tail = src.substring(cancelledAt)
        val nextBranchEnd = tail.indexOf("\n        }\n    }")
        val cancelBody = if (nextBranchEnd > 0) tail.substring(0, nextBranchEnd) else tail
        assertFalse(
            "⚠️ 取消/失败分支里也有 `animateTo(Motion.slotActivate())` 弹入 ⇒ 会庆祝失败",
            cancelBody.contains("Motion.slotActivate()"),
        )
    }

    /**
     * **守门（0.1.46 t1）：玻璃分支与退化分支必须给同一条"不显示就不组合"的守卫。**
     *
     * ## 它钉的缺陷（用户：「消失动画时你看看左上角呢，闪了一下」）
     *
     * 退场期屏幕左上角闪出一块**模糊**面板，只存在 1 帧（16ms）。
     * 逐帧实测（8 次退场，7 次复现）：
     * ```text
     * 左上角物体 grad ≈ 0.9~2.5    ⇒ 模糊 = 库的 AGSL 玻璃面板
     * 我们的幽灵层  grad ≈ 12.8    ⇒ 锐利 = Compose 画的菜单行
     * ⇒ 闪的是**库面板**，不是我们的幽灵层
     * ```
     *
     * ## 缺守卫的因果链
     *
     * ```text
     * ① 本组件常驻组合（BrowserScreen 的 InfoBarRow(right = { CuTaskStatusBar(…) })）
     * ② 玻璃分支没有守卫 ⇒ show=false 时仍然组合 CuGlassMenuRegistrar
     * ③ Registrar 的 DisposableEffect 无条件登记 menus[state]
     * ④ CuGlassMenuLayer 无条件 render（它没消费 isPresent）
     * ⑤ ⇒ 库的 GlassTransformPopup 在 show=false 下播收起形变
     * ⑥ ⇒ 锚点此刻若尚未上报 ⇒ 面板被摆到窗口原点附近 = 左上角
     * ```
     *
     * ## 为什么"两条分支同一条守卫"是必须的
     *
     * 退化分支本来就有这条守卫。若只给一条路径加，
     * "有没有 bug"就取决于设备支不支持 RuntimeShader
     * （API 33+ 走玻璃、32- 走退化）—— 那种"只在部分设备复现"的缺陷最难查。
     */
    @Test
    fun `both the glass and the fallback branch skip composition with the same guard`() {
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))

        // 守卫必须存在，且条件必须是 `!show && !keepAlive`（两个都假才 return）。
        //
        // ⚠️ 不能写成 `!show`：`keepAlive` 是 600ms 的**退场窗口**，
        //    它让"关掉之后"仍继续组合，好让库的收起弹簧播完。
        assertTrue(
            buildString {
                appendLine("找不到 `if (!show && !keepAlive) return` 这条守卫。")
                appendLine("⇒ 玻璃分支会在 show=false 时继续登记 Registrar")
                appendLine("⇒ CuGlassMenuLayer 无条件 render ⇒ 库面板被画到退化锚点（左上角）")
                appendLine("⇒ 用户看到的「左上角闪一下」就回来了")
            },
            Regex("""if\s*\(\s*!\s*show\s*&&\s*!\s*keepAlive\s*\)\s*return""").containsMatchIn(src),
        )

        // 出现**两次**：玻璃分支 + 退化分支。只有一次说明又不对称了。
        val guardCount = Regex("""if\s*\(\s*!\s*show\s*&&\s*!\s*keepAlive\s*\)\s*return""")
            .findAll(src)
            .count()
        assertEquals(
            buildString {
                appendLine("`if (!show && !keepAlive) return` 出现 $guardCount 次，应为 **2** 次。")
                appendLine("⇒ 1 次 = 只有一条分支有守卫 ⇒ 又变成不对称")
                appendLine("⇒ 0 次 = 两条都没有")
                appendLine("⇒ 玻璃路径（API 33+）与退化路径（API 32-）必须同一条守卫，")
                appendLine("   否则缺陷只在部分设备复现，最难查。")
            },
            2,
            guardCount,
        )
    }

    // ═════════════ 0.1.60：勾勾与信息栏周围元素的视觉协调

    @Test
    fun `the check glyph matches the info bar type scale and icon weight`() {
        assertEquals(
            "任务图标槽必须继续引用 Dimens.infoBarTaskIconSize",
            Dimens.infoBarTaskIconSize,
            TaskStatusMetrics.IconSize,
        )
        assertTrue(
            "任务图标不应比信息栏 11sp 文案大一号：${TaskStatusMetrics.IconSize}",
            TaskStatusMetrics.IconSize.value <= 14f,
        )
        val ratio = TaskStatusMetrics.CheckStrokeWidth.value / TaskStatusMetrics.IconSize.value
        assertTrue(
            "勾勾笔画相对图标过粗（${TaskStatusMetrics.CheckStrokeWidth}/${TaskStatusMetrics.IconSize}=$ratio），" +
                "会显得比文字和其它状态图标重一档",
            ratio <= 0.14f,
        )
        assertTrue(
            "勾勾笔画相对图标过细（ratio=$ratio），小尺寸下会读不清",
            ratio >= 0.09f,
        )
        val src = stripComments(readSource("ui/components/CuTaskStatusBar.kt"))
        assertTrue(
            "勾勾必须仍使用圆头 / 圆角笔画（保留柔和感）",
            src.contains("StrokeCap.Round") && src.contains("StrokeJoin.Round"),
        )
        assertTrue(
            "勾勾笔画必须引用 TaskStatusMetrics.CheckStrokeWidth（不得写死数值）",
            Regex("""strokeWidth\s*=\s*TaskStatusMetrics\.CheckStrokeWidth""").containsMatchIn(src),
        )
        assertTrue(
            "任务块必须向右平移一个内边距，使视觉右沿与 16dp 安全边距对齐",
            Regex("""offset\(x\s*=\s*TaskStatusMetrics\.HorizontalPadding\)""").containsMatchIn(src),
        )
    }

}
