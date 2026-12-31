package com.cufiles.ui.glass

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **面板进场 / 退场形变的接线守门**（0.1.33 t56）。
 *
 * ## 它守的缺陷（用户原话）
 *
 * > 「无论是长按还是拖动弹出的悬浮面板**都无动画**，加上，优先使用组件库里的」
 *
 * ## 根因（已由字节码 + 源码双向核实，不是推测）
 *
 * 库 `GlassTransformPopup` 的**唯一**动画驱动是：
 * ```kotlin
 * val transition = updateTransition(show, "glassTransformPopup")   // javap 偏移 1299~1319
 * // 尺寸 / 中心 / 圆角三条都由 createTransitionAnimation(transition, …) 驱动
 * ```
 * **`Transition` 的首帧 `currentState` 直接等于 `targetState`**（Compose 语义：
 * 初次组合不播动画）。
 *
 * 于是：
 *
 * | 使用点 | 首次组合时的 `show` | 结果 |
 * |---|---|---|
 * | 三点按钮 `CuGlassMenuButton` | **false**（`expanded` 初值）⇒ 点开是 false→true | ✅ 有形变 |
 * | 长按面板 `FileContextMenuHost` | **true**（`if (menu == null) return` ⇒ 只在已展开时组合）| ❌ 硬切 |
 * | 拖放面板 `BrowserScreen` | **true**（`if (shown != null)` ⇒ 同上）| ❌ 硬切 |
 *
 * **⇒ 同一个组件、同一份参数，三点按钮有动画而这两个没有 —— 唯一差异就是
 * "首次组合时的 `show` 值"。**
 *
 * ## 所以本守门钉两件事
 *
 * 1. **进场**：`CuGlassMorphPanel` 必须把 `show` 与一个**首帧为 false** 的闭锁相与
 *    （否则首次组合即 `show=true` 时没有边沿）。且闭锁必须在 `LaunchedEffect` 里置位
 *    —— 若写在组合体内（`entered = true` 直接赋值）会在**同一帧**生效 ⇒ 两帧都是 true
 *    ⇒ **仍然没有边沿**，守门必须能抓住这种"看起来加了其实没用"的写法。
 * 2. **退场**：`FileContextMenuHost` 不得在 `openFor == null` 时**立刻** `return`
 *    （那会让组件离开组合 ⇒ 登记项被摘 ⇒ 退场形变一帧都不播）。
 *
 * ## 为什么用源码级而不是行为测试
 *
 * 形变是 `Popup` + 库内部 `Transition` 驱动的像素动画，**纯 JVM 单测拿不到帧**；
 * 而这两条缺陷的形态**恰好都是"结构上少了一个东西"**（少一个边沿 / 少一段组合保持），
 * 正是源码级断言能钉住、行为测试反而测不出的那类。
 */
class CuGlassMorphPanelEntranceTest {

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

    /** 取 `fun BoxScope.CuGlassMorphPanel(` 的函数体（到与之匹配的右花括号）。 */
    private fun morphPanelBody(): String {
        val src = stripComments(readSource("ui/glass/GlassMenu.kt"))
        val i = src.indexOf("fun BoxScope.CuGlassMorphPanel(")
        assertTrue("找不到 `fun BoxScope.CuGlassMorphPanel(` —— 若函数被改名，本守门需同步更新。", i >= 0)
        // 找到参数表之后的第一个 `{`，再配对到函数体结束。
        val braceStart = src.indexOf('{', src.indexOf(')', i))
        assertTrue("`CuGlassMorphPanel` 找不到函数体起始花括号。", braceStart > i)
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

    // ═══════════════════════════ 进场（判据 ①③）

    /**
     * **`show` 必须与首帧闭锁相与**，不能把调用方的 `show` 直连给库。
     *
     * ## 它守的回归
     *
     * 只要有人把 `show = show && entered` 改回 `show = show`（看起来更"干净"），
     * 两个面板立刻退回"瞬间出现"—— 而这在实机上只表现为"没有动画"，
     * **没有任何报错、也没有任何现有测试会红**。
     */
    @Test
    fun `the morph panel latches the first frame so an initial true still animates`() {
        val body = morphPanelBody()

        assertTrue(
            buildString {
                appendLine("⚠️ `CuGlassMorphPanel` 里找不到 `show = show && entered`：")
                appendLine("  ⇒ 调用方首次组合时 `show` 已经是 true（长按 / 拖放面板都是）")
                appendLine("  ⇒ 库的 `updateTransition(show)` 首帧 currentState = targetState")
                appendLine("  ⇒ **没有 false→true 边沿 ⇒ 形变一帧都不播 ⇒ 用户看到「瞬间出现」**。")
                appendLine()
                appendLine("  ⚠️ 三点按钮看不出来：它首次组合时 `show` 本就是 false。")
            },
            Regex("""show\s*=\s*show\s*&&\s*entered""").containsMatchIn(body),
        )

        // 闭锁变量必须**首帧为 false**（写成 true 就等于没闭锁）
        assertTrue(
            buildString {
                appendLine("⚠️ 闭锁变量必须以 `false` 初始化：")
                appendLine("  ⇒ 写成 `mutableStateOf(true)` 时首帧就是 true，")
                appendLine("    与调用方的 `show=true` 相与仍是 true ⇒ **边沿不存在** ⇒ 动画照旧不播。")
            },
            Regex("""var\s+entered\s+by\s+remember\s*\{\s*mutableStateOf\(\s*false\s*\)\s*\}""")
                .containsMatchIn(body),
        )
    }

    /**
     * **闭锁必须在 `LaunchedEffect` 里置位**（不能在组合体内直接赋值）。
     *
     * ## 为什么这条单独一条（它是方案成立的**唯一**前提）
     *
     * `LaunchedEffect` 的语义是"**组合应用之后**、下一帧组合之前"执行。于是：
     * ```text
     * 第 1 帧：entered=false ⇒ 传给库 show=false   ← Transition 的 initialState
     * 第 2 帧：entered=true  ⇒ 传给库 show=true    ← false→true 边沿 ⇒ 播形变
     * ```
     * 若有人图省事写成在组合体里 `entered = true`（**同一帧**生效），
     * 那么第 1 帧就已经是 `show=true` ⇒ **边沿消失、动画回到"瞬间出现"**，
     * 而源码上仍然有 `entered` 这个变量、仍然有 `show && entered` ——
     * **上一条断言抓不住它**，所以这条必须单独存在。
     */
    @Test
    fun `the latch is set from a LaunchedEffect not inline`() {
        val body = morphPanelBody()

        assertTrue(
            buildString {
                appendLine("⚠️ 闭锁没有在 `LaunchedEffect` 里置位：")
                appendLine("  ⇒ 若在组合体内直接 `entered = true`，它会**在同一帧生效**")
                appendLine("  ⇒ 第 1 帧传给库的就是 `show=true` ⇒ **没有边沿** ⇒ 动画照旧不播。")
                appendLine("  ⇒ 必须写成 `LaunchedEffect(Unit) { entered = true }`。")
            },
            Regex("""LaunchedEffect\([^)]*\)\s*\{\s*entered\s*=\s*true\s*\}""").containsMatchIn(body),
        )

        // 反例守卫：不得在 LaunchedEffect 之外出现裸赋值 `entered = true`。
        //
        // 做法：把合法的 `LaunchedEffect(...) { entered = true }` 整段抹掉，
        // 剩下的源码里若还有 `entered = true` ⇒ 说明另有一处内联赋值。
        val withoutEffect = body.replace(
            Regex("""LaunchedEffect\([^)]*\)\s*\{\s*entered\s*=\s*true\s*\}"""),
            "",
        )
        assertFalse(
            buildString {
                appendLine("⚠️ `LaunchedEffect` 之外还有一处 `entered = true`：")
                appendLine("  ⇒ 那一处会在**组合期同一帧**生效 ⇒ 首帧即 true ⇒ 边沿被抹掉。")
            },
            Regex("""entered\s*=\s*true""").containsMatchIn(withoutEffect),
        )
    }

    // ═══════════════════════════ 退场（判据 ②④）

    /**
     * **退场期间必须继续组合**：`openFor == null` 时不得立刻 `return`。
     *
     * ## 它守的缺陷
     *
     * 改前 `FileContextMenuHost` 第一行是 `if (menu == null) return`。用户点空白关闭时
     * `openFor` 立刻变 null ⇒ 组件整块离开组合 ⇒ `CuGlassMenuRegistrar` 的
     * `DisposableEffect.onDispose` 把登记项从 root 表摘掉 ⇒ `CuGlassMenuLayer` 不再渲染
     * ⇒ **库的退场弹簧一帧都不播**（用户看到硬切）。
     *
     * ## 为什么这条不能用"面板还在屏幕上"来验
     *
     * 硬切之后面板**立刻消失**，看起来"也关掉了" —— 行为上无法区分
     * "播完退场动画再消失"与"瞬间消失"。**只有源码结构能区分**。
     */
    @Test
    fun `the long press menu keeps composing during its exit animation`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))

        assertFalse(
            buildString {
                appendLine("⚠️ `FileContextMenuHost` 里仍有 `if (menu == null) return`：")
                appendLine("  ⇒ `openFor` 一置 null 组件就离开组合 ⇒ 登记项被 onDispose 摘掉")
                appendLine("  ⇒ **退场形变一帧都不播**（用户看到硬切）。")
                appendLine()
                appendLine("  ⇒ 应改为：用一份 `lastMenu` 快照继续组合，")
                appendLine("    把 `show` 置 false 让库播退场，延迟 600ms 再真的移除。")
            },
            Regex("""if\s*\(\s*menu\s*==\s*null\s*\)\s*return""").containsMatchIn(src),
        )

        // 必须有一份退场快照
        assertTrue(
            "⚠️ 找不到 `lastMenu` 退场快照 —— 退场期间拿不到几何/分组，面板会塌掉或错位。",
            Regex("""lastMenu""").containsMatchIn(src),
        )

        // `show` 必须由"当前是否真的展开"驱动（退场时为 false），不能恒 true
        assertTrue(
            buildString {
                appendLine("⚠️ `CuFileContextMenu` 的 `show` 不得恒为 `true`：")
                appendLine("  ⇒ 退场期间必须传 `false`，库才会播退场形变。")
            },
            Regex("""show\s*=\s*menu\s*!=\s*null""").containsMatchIn(src),
        )

        // 退场延迟必须与既有常量同源（不新增时长常量）
        assertTrue(
            buildString {
                appendLine("⚠️ 退场延迟必须用 `BackdropReleaseDelayMillis`（600ms，与录制层同源）：")
                appendLine("  ⇒ 硬编码一个新的毫秒数会让「退场多长」出现两个真值。")
            },
            Regex("""BackdropReleaseDelayMillis""").containsMatchIn(src),
        )
    }

    /**
     * **退场期间不得响应点击**（判据 ③「期间不能响应点击」）。
     *
     * ## 除了观感，还有一条正确性理由
     *
     * 退场期间 `shown` 是**上一轮**的快照。若那时还能点「删除」，
     * 就是**用一个已经过期的目标去执行破坏性动作**。宁可什么都不做。
     */
    @Test
    fun `the exiting menu ignores clicks`() {
        val src = stripComments(readSource("ui/browser/FileContextMenuHost.kt"))
        assertTrue(
            buildString {
                appendLine("⚠️ 退场期间的动作回调没有 `menu != null` 门控：")
                appendLine("  ⇒ 面板正在播退场时仍能点到「删除/重命名」")
                appendLine("  ⇒ 而那时 `shown` 是**上一轮快照** ⇒ 可能对过期目标执行破坏性动作。")
            },
            Regex("""if\s*\(\s*menu\s*!=\s*null\s*\)\s*state\.onActionFor\(""").containsMatchIn(src),
        )
    }

    // ═══════════════════════════ 判据⑤：三点按钮不得退化

    /**
     * **三点按钮的登记与 `show` 驱动一字未改**（判据⑤：既有参照不得退化）。
     *
     * 三点按钮走的是 `GlassIconDropdownMenu`（不是 `CuGlassMorphPanel`），
     * 它本来就"首次组合时 `show=false`"，所以本次改动**不应触碰它**。
     * ⇒ 断言它仍在、且仍由 `expanded` 驱动。
     */
    @Test
    fun `the three dot menu keeps its own show driven animation`() {
        val src = stripComments(readSource("ui/glass/GlassMenu.kt"))
        assertTrue(
            "⚠️ 三点按钮必须仍用库 `GlassTransformPopup` 直接渲染形变（判据⑤退化）。",
            Regex("""GlassTransformPopup\s*\(""").containsMatchIn(src),
        )
        // ⚠️ **必须要求 `expanded` 后面是行尾/逗号**，不能用前缀匹配。
        //
        // 我第一版写的是 `show\s*=\s*expanded` —— 而 `show = expanded && entered`
        // **也以它开头** ⇒ 那个"给三点按钮也加闭锁"的退化写法**照样绿**（实测漏判）。
        // ⇒ 前缀匹配在源码级守门里是假绿的经典来源，这里必须钉到分隔符。
        assertTrue(
            "⚠️ 三点按钮的 `show` 不再**恰好**由 `expanded` 驱动 —— 它的 false→true 边沿是动画的来源。",
            Regex("""GlassTransformPopup\(\s*\n?\s*show\s*=\s*expanded\s*(,|\n)""")
                .containsMatchIn(src),
        )
        assertTrue(
            "⚠️ 三点菜单的内容必须由库的 GlassPopupItem 渲染（不能为了传 anchorAlpha 自己画一套）。",
            src.contains("GlassPopupItem("),
        )
    }
}
