package com.cufiles.ui.browser

import com.cufiles.guard.sanitize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 底栏「面板打开期间 inert」守门（0.1.34 t60）。
 *
 * ## 这条守门修的是什么缺陷（真机实测，不是推测）
 *
 * 用户关长按面板时习惯点"面板外的空白"，而底栏五枚按钮的 **48dp 热区就在那片空白里**。
 * 0.1.33 / emulator-5554 实测（`clickable="true"` 的节点，w=126px=48dp、y∈[2209,2335]）：
 *
 * ```
 * [75,2209][201,2335]  [276,..][402,..]  [477,2209][603,2335]  [678,..][804,..]  [879,..][1005,..]
 * ```
 * 队长习惯的"点空白"坐标 `(540,2300)` **正落在「新建」热区中部**。跑出来的时序：
 *
 * | 面板打开时点 (540,2300) | 结果 |
 * |---|---|
 * | 第一下 | 面板关闭、**不**开新建（被面板自己的遮罩吃掉）3/3 |
 * | 间隔 0.15s 第二下 | 仍在退场（面板还在），6px 缝隙外的行被吃掉 |
 * | 间隔 0.45s / 0.70s 第二下 | **打开新建对话框** ← 用户要再按一次 BACK |
 *
 * ⇒ 所以第一下是安全的，"面板关掉之后那片空白仍然落在按钮上"才是缺陷。
 *
 * ## 修法（队长批的 A+C）
 *
 * `inert = fileMenu.openFor != null` ⇒ 面板开着时五枚按钮 `enabled=false`
 * （视觉走既有禁用档，触摸不响应），面板一关**由状态驱动**立刻恢复。
 *
 * ## 本文件钉四件事
 *
 * | # | 断言 | 防的是 |
 * |---|---|---|
 * | ① | `bottomBarActionEnabled` 的真值表（inert × functional 四种组合） | 判据写错（漏掉某一维） |
 * | ② | **五枚**调用点全部经过这个判据 | 漏改一枚 = 那一枚仍然可点（而"另外四枚都对"会让人以为全对） |
 * | ③ | 调用点传的是 `inert = fileMenu.openFor != null` 这个**完整形态** | 用本地 `remember` ⇒ "面板关掉后仍 inert"抓不到，且会**永久禁用**底栏 |
 * | ④ | 两个方向的**反例**（恒 inert / 恒非 inert 都必须判红） | 判据"永真"或"永假"的空转（只测一个方向不够） |
 *
 * ## 为什么断言的是**纯函数**而不是"截图/状态"
 *
 * 本工程没有 `compose-ui-test` 依赖，Compose 的 `enabled` 无法在 JVM 单测里观察。
 * 而"渲染用的是哪个判据"**恰好是一个源码事实**。把判据抽成 `internal` 纯函数
 * （`BrowserBottomBar.kt`）之后，测试断言的函数**就是**渲染调用的那一个 ——
 * 这正好避开 0.1.24 那条 P0 的形态（判据算了、渲染没用它）。
 */
class BottomBarInertTest {

    // ══════════════════════════ ① 判据的真值表

    /**
     * 判据必须**同时**看两个维度：`inert`（面板开着）与 `functional`（按钮自己能不能用）。
     *
     * ## 两个方向都写出来（少一个方向就会漏一种错法）
     *
     * ```
     * 写成 enabled = !inert          ⇒ functional 被覆盖：面板一开，"已在远端根目录"也变"能点"
     * 写成 enabled = functional      ⇒ inert 失效：本轮缺陷完全没修（面板开着仍能点新建）
     * 写成 enabled = !inert || functional ⇒ 同上，面板开着时 functional=true 的按钮仍可点
     * ```
     */
    @Test
    fun `the predicate ANDs inert with functional instead of overriding it`() {
        // 面板开着 ⇒ 无论按钮自己能不能用，都不可点
        assertFalse(
            "面板开着时「功能可用」的按钮也必须不可点（否则新建热区仍会误开对话框）",
            bottomBarActionEnabled(inert = true, functional = true),
        )
        assertFalse(
            "面板开着 + 功能不可用 ⇒ 不可点",
            bottomBarActionEnabled(inert = true, functional = false),
        )

        // 面板关着 ⇒ 恢复由 functional 决定（**不得永久禁用**）
        assertTrue(
            "面板关掉后「功能可用」的按钮必须恢复可点 —— 判据不得永久禁用底栏",
            bottomBarActionEnabled(inert = false, functional = true),
        )
        assertFalse(
            "面板关着时「功能不可用」的按钮仍然不可点（inert 不能覆盖 functional）",
            bottomBarActionEnabled(inert = false, functional = false),
        )
    }

    /**
     * 把所有 4 种组合与**期望值**逐条列全 —— 防"某一种组合没人想到"。
     *
     * 与上一条的区别：上一条是**有名字的语义断言**（失败信息能指方向），
     * 这一条是**穷举**（防止将来加第三维时漏一组）。
     */
    @Test
    fun `the truth table is exhaustive over both inputs`() {
        val expected = mapOf(
            (true to true) to false,
            (true to false) to false,
            (false to true) to true,
            (false to false) to false,
        )
        for ((inputs, want) in expected) {
            val (inert, functional) = inputs
            assertEquals(
                "bottomBarActionEnabled(inert=$inert, functional=$functional) 的期望值是 $want",
                want,
                bottomBarActionEnabled(inert, functional),
            )
        }
        assertEquals("真值表必须覆盖全部 4 种组合", 4, expected.size)
    }

    // ══════════════════════ ②③ 源码级：五枚调用点 + 状态驱动的接线

    /**
     * **这条是本守门的核心**：五枚按钮必须**全部**经过判据，且传的是
     * `inert = fileMenu.openFor != null` 这个完整形态。
     *
     * ## 为什么"五枚全部"必须单独断言
     *
     * 只改四枚的后果非常具体：**漏掉的那一枚仍然可点**，而其余四枚都正确 ——
     * 从界面/测试上看"大部分都对"，最容易放过。本轮的直接受害者恰好是「新建」
     * （热区压在空白上），漏它等于完全没修。
     *
     * ## 为什么要钉 `fileMenu.openFor != null`（而不是"有个 inert 实参"）
     *
     * 队长原话：inert 必须由**状态**驱动，不能是本地 `remember`。
     * - 本地 `remember` ⇒ "面板关掉后仍 inert"**抓不到**（没有真值源可变） ⇒ 永久禁用；
     * - 传常量 `true` ⇒ 编译通过、界面看起来"变灰了" ⇒ 底栏**永久死掉**。
     *
     * 所以钉的是**完整形态**：实参必须是 `openFor != null` 这个表达式本身。
     * 这与 `DialogRenderStateTest` 的教训一致 —— 判据只认"名字出现"就一定会
     * 撞上"名字的另一次合法出现"，必须钉完整形态。
     */
    @Test
    fun `all five bottom bar buttons go through the predicate with a state driven inert`() {
        val bar = sanitize(read("ui/browser/BrowserBottomBar.kt"))
        val screen = sanitize(read("ui/browser/BrowserScreen.kt"))

        // ── ② 五枚都经过判据 ──
        //
        // 按**调用点的实参形状**数，而不是数 `bottomBarActionEnabled` 出现次数
        // （函数定义自己也含这个名字，裸数会多数一次 —— 那正是"量错了对象"）。
        val callCount = Regex("""\benabled\s*=\s*bottomBarActionEnabled\s*\(""").findAll(bar).count()
        // ⚠️ `assertEquals(message, expected, actual)` —— 三参数版。
        // 写成两参数（`assertEquals(message, actual)`）会变成"期望值 = 那段说明文字"，
        // 于是**永远**报 `expected:<…说明…> but was:<5>`。本测试初版正是这么写的。
        assertEquals(
            buildString {
                appendLine("底栏应有 5 枚按钮的 `enabled =` 走 `bottomBarActionEnabled(`，实测 $callCount 处。")
                appendLine()
                appendLine("改前是 5 处各自内联的布尔表达式，其中：")
                appendLine("  回退/前进/上级 = canXxx(active)      ← 面板开着也能点")
                appendLine("  新建          = 恒定可点            ← **热区正压在空白上**，本轮缺陷的直接受害者")
                appendLine("  同步          = syncEnabled          ← 同上")
                appendLine("漏改一枚 = 那一枚仍然可点；其余四枚正确会让「大部分都对」掩盖它。")
            },
            5,
            callCount,
        )

        // ── ③ 接线是状态驱动（两个真值源都要在） ──
        //
        // ⚠️ 本断言**初版只钉了 `inert = fileMenu.openFor != null`**，那是**不完整**的：
        // 只看"面板开着"时，关掉那一刻 `openFor` 立刻变 null、底栏立刻可点 ——
        // 而实测 0.1.33 上 0.45s / 0.70s 两档**确实弹出了新建对话框**。
        // ⇒ 必须同时有"退场窗口"这一维，否则判据③ 在实测里就是红的。
        //   这正是"判据看着满足、行为不满足"的同族错误（量的是代码形状，不是行为）。
        val wiring = Regex(
            """inert\s*=\s*bottomBarInert\s*\(\s*panelOpen\s*=\s*fileMenu\.openFor\s*!=\s*null""",
        )
        assertTrue(
            buildString {
                appendLine("`BrowserScreen.kt` 里没有把 inert 接到 `bottomBarInert(panelOpen=…, panelClosing=…)`。")
                appendLine()
                appendLine("两个真值源都必须来自状态：")
                appendLine("  · panelOpen    = fileMenu.openFor != null   ← 面板开着")
                appendLine("  · panelClosing = 由 openFor 的**边沿**起的 600ms 窗口")
                appendLine()
                appendLine("只接 panelOpen ⇒ 关掉那一刻底栏立刻可点 ⇒ 判据③ 红")
                appendLine("  （实测 0.1.33：间隔 0.45s / 0.70s 的第二下点击弹出新建对话框）")
                appendLine("用本地 remember 代替 ⇒ 「永久禁用」抓不到，且底栏真的会死掉（判据② 红）")
            },
            wiring.containsMatchIn(screen),
        )

        // ── ③c 退场窗口必须**由边沿驱动**且**自带结束** ──
        //
        // "永久禁用"是判据② 的红线，而它唯一的防线就是"这个窗口会自己结束"。
        // 判据（都是源码事实，不靠改名）：
        //   · 窗口变量存在且被 `delay(BackdropReleaseDelayMillis)` 之后置回 false；
        //   · 起窗口的那段在一个 `LaunchedEffect` 里（协程可被取消 = 重开面板时不留残窗）。
        val closingReset = Regex(
            """panelClosing\s*=\s*true[\s\S]{0,400}?delay\([\s\S]{0,120}?BackdropReleaseDelayMillis[\s\S]{0,200}?panelClosing\s*=\s*false""",
        )
        assertTrue(
            buildString {
                appendLine("找不到「起退场窗口 → 等 BackdropReleaseDelayMillis → 自动置回 false」这一段。")
                appendLine()
                appendLine("没有这一段的后果是判据②：底栏一旦 inert 就再也恢复不了 ——")
                appendLine("用户点不了新建/回退/上级，**永久禁用**。")
                appendLine("窗口必须与退场动画同长（600ms 与 FileContextMenuHost 的退场保留同源），")
                appendLine("短了 ⇒ 判据③ 红（第二下点击落到热区）；长了 ⇒ 用户感知「关了还点不动」。")
            },
            closingReset.containsMatchIn(screen),
        )

        // ── ③b 反向：不许出现"恒 true / 恒 false"的 inert 实参 ──
        //
        // `inert = true` 编译通过、界面"看起来变灰了"，但那是一次永久禁用。
        // `inert = false` 则是本轮缺陷原封不动。
        val constant = Regex("""inert\s*=\s*(true|false)\b""").findAll(screen).toList()
        assertTrue(
            "`BrowserScreen.kt` 把 inert 传成了常量：" +
                constant.joinToString { it.value } +
                " —— 恒 true = 底栏永久死掉；恒 false = 本轮缺陷没修",
            constant.isEmpty(),
        )
    }

    /**
     * 判据②③ 的取舍必须落在**纯函数**里（而不是两处内联的布尔）。
     *
     * 这条测的是 [bottomBarInert] 的语义，而它正是渲染调用的那一个。
     */
    @Test
    fun `the inert decision covers both the open and the closing window`() {
        // 面板开着 ⇒ inert（判据①：点热区不关面板、不开新建）
        assertTrue(
            "面板开着时必须 inert —— 否则底栏热区会在点空白时被命中",
            bottomBarInert(panelOpen = true, panelClosing = false),
        )
        // 刚关掉、退场中 ⇒ **仍然** inert（判据③：0.45s/0.70s 两档实测会弹对话框）
        assertTrue(
            "退场窗口内必须仍然 inert —— 0.1.33 实测间隔 0.45s/0.70s 的第二下点击会弹出新建对话框",
            bottomBarInert(panelOpen = false, panelClosing = true),
        )
        // 退场走完 ⇒ **必须恢复**（判据②：不得永久禁用）
        assertFalse(
            "退场结束后必须恢复可点 —— 否则底栏永久禁用（判据② 红）",
            bottomBarInert(panelOpen = false, panelClosing = false),
        )
        // 两个都为真时也是 inert（不因组合而失效）
        assertTrue(bottomBarInert(panelOpen = true, panelClosing = true))
    }

    /**
     * 反向守门：`inert` 不得被写成**本地可变状态**。
     *
     * `BrowserBottomBar` 内部若出现 `var inert by remember { … }`，参数与真值源就分叉了：
     * 调用方传进来的是状态推导值，而组件自己又能改它 —— 于是"面板关掉后立刻恢复"
     * 不再由 `openFor` 决定。这条断言直接在**参数名与 `remember` 同名**的形状上判。
     */
    @Test
    fun `the inert parameter is not shadowed by a local remembered state`() {
        val bar = sanitize(read("ui/browser/BrowserBottomBar.kt"))
        val shadow = Regex("""\b(var|val)\s+inert\s+by\s+remember""").findAll(bar).toList() +
            Regex("""\b(var|val)\s+inert\s*=\s*remember""").findAll(bar).toList()
        assertTrue(
            "`BrowserBottomBar` 里出现了用 `remember` 遮蔽 `inert` 参数的本地状态：" +
                shadow.joinToString { it.value.replace(Regex("\\s+"), " ") } +
                " —— 参数与真值源分叉后，「面板关掉后恢复」不再由 openFor 决定",
            shadow.isEmpty(),
        )
    }

    // ══════════════════════ ④ 反例：判据不得永真、也不得永假

    /**
     * **两个方向**的反例（队长明确要求，只测一个方向不够）。
     *
     * ## 为什么"恒 inert 必红"不够
     *
     * 它只证明判据**不是永真**。若判据被写成 `return false`（恒不可点），
     * 那条测试**照样绿**（恒 inert 时本来就该红 —— 红对了），可底栏此时已经**永久死掉**。
     * 所以必须补"恒非 inert 必红"，证明判据**也不是永假**。
     *
     * ## 为什么喂的是**同一条判据**而不是另写一份
     *
     * 反例若调"另一份实现"，那它测的就不是真正在守门的那条逻辑
     * （`DialogRenderStateTest` 已踩过：反例必须调**判据本体**）。
     * 这里 [bottomBarActionEnabled] 就是生产代码调用的那一个，因此反例直接调它。
     */
    @Test
    fun `both degenerate predicates fail one direction each`() {
        // 退化形态 1：恒 inert（`return true` 意义上的"永远不可点"）
        //
        // 判据被写成 `!inert && functional` 之外的东西时最可能出现的形状之一。
        val alwaysInert = { _: Boolean, _: Boolean -> false }

        // 退化形态 2：恒非 inert（`!inert` 被丢掉，只剩 functional）
        val alwaysFunctional = { _: Boolean, functional: Boolean -> functional }

        val inputs = listOf(
            true to true,
            true to false,
            false to true,
            false to false,
        )

        // 正确判据：两个方向都"有红有绿"（不是恒真也不是恒假）
        val correctVerdicts = inputs.map { (i, f) -> bottomBarActionEnabled(i, f) }
        assertTrue(
            "正确判据必须在 4 组输入上产生**至少一个 true**（否则它恒不可点 ⇒ 底栏永久死掉）",
            correctVerdicts.any { it },
        )
        assertTrue(
            "正确判据必须在 4 组输入上产生**至少一个 false**（否则它恒可点 ⇒ 本轮缺陷没修）",
            correctVerdicts.any { !it },
        )

        // 恒 inert 判据：在"面板关着 + 功能可用"这一格上**必须**与正确判据不一致
        assertEquals(
            "恒 inert 判据必须在 (inert=false, functional=true) 这一格上与正确判据不同 —— " +
                "否则这条反例什么都没证明",
            bottomBarActionEnabled(false, true),
            !alwaysInert(false, true),
        )

        // 恒非 inert 判据：在"面板开着"那两格上**必须**与正确判据不一致
        assertTrue(
            "恒非 inert 判据必须在面板开着的输入上与正确判据不同 —— 否则它抓不到本轮缺陷",
            inputs.filter { it.first }.any { (i, f) ->
                alwaysFunctional(i, f) != bottomBarActionEnabled(i, f)
            },
        )
    }

    // ---------------------------------------------------------------- 辅助

    /**
     * 读 `src/main/kotlin/...` 下的源文件。
     *
     * `user.dir` 在单测里是 `app/`（与 `NavHostWiringGuardTest` / `DialogRenderStateTest`
     * 同口径），但也可能是仓库根 —— 两处都试。
     */
    private fun read(relativeToKotlin: String): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin/com/cufiles/$relativeToKotlin"),
            File(cwd, "app/src/main/kotlin/com/cufiles/$relativeToKotlin"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue(
            "找不到 $relativeToKotlin；试过：" + candidates.joinToString { it.absolutePath },
            hit != null,
        )
        return hit!!.readText()
    }
}
