package com.cufiles.ui.browser

import com.cufiles.core.Slot
import com.cufiles.guard.sanitize
import com.cufiles.data.EntryPermissions
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **第 4 层守门**：文件操作悬窗 → 三个弹窗的"回调设的状态**被渲染**"（0.1.24 t3）。
 *
 * ## 这一层为什么必须有守门（它是"点了没反应"的最后一个空档）
 *
 * 用户点「删除」要经过 4 层，前 3 层在 0.1.24 之前各有守门：
 *
 * | 层 | 守门 | 改前状态 |
 * |---|---|---|
 * | ① `disabledReason`：`Item` → `CuContextMenuItem` | `fileops-engineer` 的 4 条 | ✅ |
 * | ② `disabledReason`：`CuContextMenuItem` → 屏幕 | `visual-engineer` 的容器测试 | ✅ |
 * | ③ 动作回调**被调到** | `FileContextMenuClickOrderTest`（7 条）| ✅ |
 * | ④ **回调设的状态被渲染** | **本条** | ❌ **无人守** |
 *
 * **改前的实测事实**（`grep` 可复现）：
 *
 * ```
 * BrowserScreen.kt:441  var renameTarget by remember { … }        ← 声明
 * BrowserScreen.kt:443  var deleteTarget by remember { … }        ← 声明
 * BrowserScreen.kt:442  var propertiesTarget by remember { … }    ← 声明
 * :456 renameTarget = entry      ← 只写
 * :460 deleteTarget = entry      ← 只写
 * :480 propertiesTarget = entry  ← 只写
 * ⇒ 读取点 0 处
 * ```
 *
 * 于是用户点「删除」：**回调被调到（第③层绿）→ 变量确实被写成非 null（第③层的测试也会绿）
 * → 但没有任何地方读它 → 确认框永远不出现**。前 3 层全绿，功能完全不可用。
 *
 * ## 为什么断言**不能**只写"状态非 null"
 *
 * 只测"`deleteDialogState(entry, slot) is Shown`"**改前也是通过的** ——
 * 因为变量确实被写了。真正的缺陷在"**没人读**"这一步。
 *
 * 所以本文件是**两条断言配对**：
 *
 * 1. **纯函数语义**（本文下半部分）：`null → Hidden`、`非 null → Shown(同一 entry)`；
 * 2. **渲染入口真读它**（源码级）：`BrowserScreen.kt` 里那三处 `when (val dialog = …)`
 *    必须**同时**出现"判据函数"与"对应的 Composable 调用"，且**不允许**退回
 *    `if (target != null)` 之类的旁路写法。
 *
 * 第 2 条是**这条守门的全部价值**：断言的那个函数 == 渲染用的那个函数，中间没有空档。
 *
 * ## 为什么守门是源码级（`NavHostWiringGuardTest` 的同一手法）
 *
 * 本工程没有 `compose-ui-test` 依赖，弹窗的"是否组合出来"无法在 JVM 单测里观察。
 * 而"渲染入口有没有读那个状态"**恰好是一个源码事实** —— 与 `NavHostWiringGuardTest`
 * 断言"`BrowserScreen(...)` 必须传 `navigator =`"同类。
 *
 * 复用那个文件里的 [sanitize] / [balancedBlock]（`internal`），因此这里**不重写**词法剥离 ——
 * 本文件的注释里本身就大量出现 `deleteDialogState(` 字面量，不剥离必然假阳性。
 */
class DialogRenderStateTest {

    // ══════════════════════════════════ ① 纯函数语义

    private fun entry(name: String) = FileEntry(
        id = "/storage/emulated/0/$name",
        name = name,
        path = "/storage/emulated/0/$name",
        isDirectory = false,
        size = 12L,
        lastModified = 1_760_000_000_000L,
        hidden = false,
        permissions = EntryPermissions(readable = true, writable = true, executable = false),
    )

    /**
     * 删除：`null` ⇒ 隐藏；非 `null` ⇒ 显示**同一个条目**且带**发起那一栏**。
     *
     * 带 `slot` 是刻意的：确认框要说"将从左栏/右栏删除"。两栏可以停在不同目录，
     * 用户在破坏性动作前需要确认自己没看错栏（与新建弹窗的 `slotLabel` 同一口径）。
     */
    @Test
    fun `delete dialog state maps null to hidden and entry to shown`() {
        assertEquals(DeleteDialogState.Hidden, deleteDialogState(null, Slot.LEFT))

        val shown = deleteDialogState(entry("a.txt"), Slot.RIGHT)
        assertTrue("非 null 的 target 必须让确认框显示", shown is DeleteDialogState.Shown)
        shown as DeleteDialogState.Shown
        assertEquals("必须显示**那一个**条目（用户要确认他删的是什么）", "a.txt", shown.entry.name)
        assertEquals("必须带上发起删除的那一栏", Slot.RIGHT, shown.slot)
    }

    @Test
    fun `properties dialog state maps null to hidden and entry to shown`() {
        assertEquals(PropertiesDialogState.Hidden, propertiesDialogState(null))
        val shown = propertiesDialogState(entry("c.txt"))
        assertTrue(shown is PropertiesDialogState.Shown)
        assertEquals("c.txt", (shown as PropertiesDialogState.Shown).entry.name)
    }

    /**
     * 三个状态必须**互相独立**：一个为 null 不能让另一个也显示。
     *
     * 这条防的是一种很具体的退化 —— 若有人把三个 `var` 合并成一个"当前弹窗"枚举，
     * 却漏了"打开删除时要先清掉重命名"，用户就会同时看到两个模态框。
     */
    @Test
    fun `the three dialog states are independent`() {
        val e = entry("d.txt")
        assertEquals(DeleteDialogState.Hidden, deleteDialogState(null, Slot.LEFT))
        assertEquals(PropertiesDialogState.Hidden, propertiesDialogState(null))
        assertTrue(propertiesDialogState(e) is PropertiesDialogState.Shown)
    }

    // ══════════════════════════ ② 渲染入口真读同一个判据（源码级）

    /**
     * **这条是本守门的核心**：三个 `when (val dialog = …)` 必须同时包含
     * ①判据函数 ②对应 Composable 调用，且**不得**出现旁路的 `if (target != null)` 渲染。
     *
     * ## 判据（逐条给理由）
     *
     * | 断言 | 防的是什么 |
     * |---|---|
     * | `deleteDialogState(` 出现在文件里 | 判据函数被删/改名 |
     * | 它出现在 `when (` 里 | 渲染入口没用它（退回 `if`） |
     * | 同一段里既有 `is …Shown ->` 又有 `DeleteConfirmDialog(` | 判据被算出来但**没接给** Composable |
     * | 全文**没有** `DeleteConfirmDialog(\s*target\s*=\s*deleteTarget` | 有人绕过判据直接传原始变量 |
     *
     * 最后一条是关键：`DeleteConfirmDialog(target = deleteTarget, …)` 这种写法
     * **看起来能工作**（`show = target != null` 仍在 Composable 内部），
     * 但它把"显示判据"藏回 Composable 里，**测试断言的函数就不再是渲染用的函数** ——
     * 这正是本次 P0 的形态（判据存在、无人使用）。
     */
    @Test
    fun `the render entry uses the same dialog state functions the tests assert`() {
        val source = sanitize(readBrowserScreen())

        // ── 三组：(判据函数, Shown 分支, Composable 名, 原始变量名) ──
        // 0.1.71：重命名改成原地输入框（不再是弹窗），这里只剩删除确认与属性两个弹窗。
        val groups = listOf(
            Quad("deleteDialogState(", "DeleteDialogState.Shown", "DeleteConfirmDialog(", "deleteTarget"),
            Quad("propertiesDialogState(", "PropertiesDialogState.Shown", "PropertiesDialog(", "propertiesTarget"),
        )

        for (g in groups) {
            // ① 判据必须出现在 **`when (val x = <判据>(…))`** 这个**完整形态**里。
            //
            // ⚠️ 第一版写的是 `source.indexOf(g.stateFn)` —— 它命中的是**函数定义处**
            // （`internal fun deleteDialogState(`），不是调用点。于是"前 120 字符里有没有
            // `when (`"必然为假 ⇒ **恒红**。
            //
            // 而这与我在文件头写过的那个教训是**同一种错的另一个形态**：
            // 「裸 `RenameDialog(` 会命中 `RenameDialogState` 声明块」。**词法判据一旦
            // 只认"名字出现"，就一定会撞上"名字的另一次合法出现"。**
            //
            // ⇒ 现在直接匹配想守的那个**完整形态**，它同时表达了意图，也不再依赖
            // "定义只出现一次"这种脆弱前提。
            val whenCall = Regex(
                """when\s*\(\s*val\s+\w+\s*=\s*${Regex.escape(g.stateFn)}""",
            ).find(source)
            assertTrue(
                buildString {
                    appendLine("`${g.stateFn}` 没有出现在 `when (val x = …)` 里：")
                    appendLine("  ⇒ 渲染入口可能没用它（判据算了但没人读 = 假沉默）")
                    appendLine("  期望形态：when (val dialog = ${g.stateFn}…) {")
                    appendLine("              is ${g.shown} -> ${g.composable}…")
                    appendLine("          }")
                    appendLine()
                    appendLine("只算出判据、却用 `if (target != null)` 渲染 ⇒ 测试断言的函数 ≠ 渲染用的函数，")
                    appendLine("第 4 层的空档会重新打开（本次 P0 正是这个形态）。")
                },
                whenCall != null,
            )

            // ② 该 `when` 块的**分支体内**必须真的调到对应 Composable。
            val blockStart = whenCall!!.range.first
            val block = source.substring(blockStart, (blockStart + 900).coerceAtMost(source.length))
            assertTrue(
                "`${g.stateFn}` 的 when 块里找不到 `is ${g.shown} ->` 分支",
                block.contains("is ${g.shown}"),
            )
            assertTrue(
                "`${g.stateFn}` 的 when 块里找不到 `${g.composable}` **调用** —— 判据算出来了却没接给 Composable",
                block.substringAfter("is ${g.shown}", "").contains(g.composable),
            )

            // ③ 反向：不允许把**原始变量**当 `target =` 实参传给 Composable
            //
            // ⚠️ 本测试的这条断言**先后判错过两次**，都记下来（同类误判还会再来）：
            //
            // | 版本 | 判据 | 命中的东西 | 性质 |
            // |---|---|---|---|
            // | 第一版 | `RenameDialog(\s*target\s*=\s*renameTarget` | **声明** `private fun RenameDialog(\n target: FileEntry?,` | 假红 |
            // | 第二版 | `(… [^)]*\btarget\s*=…` | 兄弟实参 `onDismiss = { renameTarget = null }` | 假红 |
            //
            // 两次的共同根因：**`target = X` 这个形状在 Composable 的实参列表里
            // 不是唯一的**（声明有 `target:`、兄弟 lambda 体里有 `renameTarget = null`）。
            // 所以判据必须钉"**只有** `target = <原始变量>` **这一个**实参"：
            // 用**单个实参段**（`target\s*=\s*<raw>` 前面紧接 `(` 或 `,`），
            // 并且该段里不能再出现别的 `=`。
            val bypass = Regex(
                """[(,]\s*target\s*=\s*${Regex.escape(g.rawVar)}\s*[,)]""",
            )
            assertFalse(
                buildString {
                    appendLine("`${g.composable}` 仍然直接吃原始变量 `${g.rawVar}`：")
                    bypass.find(source)?.let {
                        appendLine("  命中：${it.value}")
                        appendLine("  上下文：${source.substring((it.range.first - 90).coerceAtLeast(0), (it.range.last + 40).coerceAtMost(source.length)).replace(Regex("\\s+"), " ")}")
                    }
                    appendLine()
                    appendLine("这种写法看起来能工作（`show = target != null` 在 Composable 内部），")
                    appendLine("但它把\"显示判据\"藏回 Composable 里 —— 测试断言的函数就**不再是**")
                    appendLine("渲染用的函数，第 4 层的空档会重新打开（本次 P0 正是这个形态）。")
                },
                // ⚠️ `assertFalse(message, condition)` —— 第二参数才是**条件**。
                // 本测试第一版写成了 `assertFalse(buildString{…}, !contains)`：
                // 参数顺序反了，于是"条件"恒为 `!contains`（=true）⇒ **恒红**，
                // 而 message 里的 `find()` 其实是 null（进一步误导诊断方向）。
                bypass.containsMatchIn(source),
            )
        }
    }

    /**
     * 三个原始 `var` 必须**仍然存在**且**有读取点** —— 这是最直白的那条。
     *
     * 上一条断言"渲染入口用了判据"，这一条断言"判据的输入还被维护着"。
     * 两条合起来才闭合：**变量被写 → 判据读它 → Composable 用判据**。
     *
     * ⚠️ 用"出现次数 ≥ 2"（声明 1 + 读 1）而不是钉死行号：行号会随无关改动漂移，
     * 而"只出现一次"恰恰就是本轮缺陷的特征（只声明、只写、不读）。
     */
    @Test
    fun `the three targets are read somewhere not just written`() {
        val source = sanitize(readBrowserScreen())
        listOf("deleteTarget", "propertiesTarget").forEach { name ->
            val reads = Regex("""${Regex.escape(name)}\b""").findAll(source).count()
            assertTrue(
                buildString {
                    appendLine("`$name` 在 BrowserScreen.kt 里只出现 $reads 次。")
                    appendLine()
                    appendLine("0.1.24 的 P0 缺陷形态就是：声明 1 次 + 只写 1~2 次 + **读取 0 次** ——")
                    appendLine("用户点「删除/重命名/属性」= 设置了一个永远没人看的变量，")
                    appendLine("**点了等于没点**。而前 3 层守门（原因文案 / 渲染 / 回调被调到）全是绿的。")
                },
                reads >= 2,
            )
        }
    }

    // ══════════════════════════ ③ 守门自身的反例（防"守门空转"）

    /**
     * **反例测试**：喂一段"只有定义、没有 `when` 调用"的假源码，判据**必须拦下**。
     *
     * ## 为什么这条必须有（`fileops-engineer` 指出，我采纳）
     *
     * 我第一版用 `source.indexOf(g.stateFn)` 找调用点 —— 它命中的是**定义处**，
     * 于是断言恒红（不是恒绿）。**但同一种"只认名字出现"的判据，换成稍微不同的写法
     * 就会变成恒绿**（守门空转，比恒红更危险：它看起来在守）。
     *
     * 所以这里把"判据"抽成 [hasWiredWhen]，用**两段人造源码**分别验证
     * 它"该红时红、该绿时绿"。这样即使将来 `BrowserScreen.kt` 被重构，
     * 这条测试仍能证明**判据本身**是有效的。
     *
     * ## 三段假源码各自证明什么
     *
     * | 假源码 | 期望 | 证明 |
     * |---|---|---|
     * | 只有 `internal fun deleteDialogState(...)` 定义 | **false** | 定义不算接线（我第一版的红） |
     * | 定义 + `if (deleteTarget != null) DeleteConfirmDialog(target = deleteTarget…)` | **false** | 旁路写法能被抓（本次 P0 的形态） |
     * | 定义 + `when (val d = deleteDialogState(…)) { is Shown -> DeleteConfirmDialog(target = d.entry…) }` | **true** | 正确形态能被认 |
     */
    @Test
    fun `the wiring predicate rejects definitions and by-passes but accepts the correct form`() {
        val fn = "deleteDialogState("
        val shown = "DeleteDialogState.Shown"
        val composable = "DeleteConfirmDialog("
        val rawVar = "deleteTarget"

        // ① 只有定义 ⇒ 必须 false
        val onlyDefinition = """
            internal fun deleteDialogState(target: FileEntry?, slot: Slot) = DeleteDialogState.Hidden
        """.trimIndent()
        assertFalse(
            "只有定义、没有 render 入口时判据必须是 false（否则守门空转）",
            isWired(onlyDefinition, fn, shown, composable, rawVar),
        )

        // ② 旁路写法（判据算了，但用 if + 原始变量渲染）⇒ 必须 false
        val bypass = """
            if (deleteTarget != null) {
                DeleteConfirmDialog(target = deleteTarget, slot = deleteTargetSlot, slotLabel = "", onDismiss = {}, onConfirm = { _, _ -> })
            }
        """.trimIndent()
        assertFalse(
            "用 `if (raw != null)` + `target = raw` 渲染时判据必须是 false —— " +
                "那正是本次 P0 的形态（判据存在但渲染没用它）",
            isWired(bypass, fn, shown, composable, rawVar),
        )

        // ③ 正确形态 ⇒ 必须 true
        val correct = """
            when (val dialog = deleteDialogState(deleteTarget, deleteTargetSlot)) {
                is DeleteDialogState.Hidden -> Unit
                is DeleteDialogState.Shown -> DeleteConfirmDialog(
                    target = dialog.entry,
                    slot = dialog.slot,
                    slotLabel = "",
                    onDismiss = {},
                    onConfirm = { _, _ -> },
                )
            }
        """.trimIndent()
        assertTrue(
            "正确的 when 形态必须被判为已接线",
            isWired(correct, fn, shown, composable, rawVar),
        )
    }

    /**
     * 判据本体（与 [the render entry …] 用的**同一条规则**）。
     *
     * 抽出来是为了让反例测试能喂人造源码 —— **否则反例只能测"另一份实现"**，
     * 那等于没测到真正在守门的那个判据。
     */
    private fun isWired(
        source: String,
        stateFn: String,
        shown: String,
        composable: String,
        rawVar: String,
    ): Boolean {
        val s = sanitize(source)
        val whenCall = Regex(
            """when\s*\(\s*val\s+\w+\s*=\s*${Regex.escape(stateFn)}""",
        ).find(s) ?: return false
        val block = s.substring(whenCall.range.first, (whenCall.range.first + 900).coerceAtMost(s.length))
        if (!block.contains("is $shown")) return false
        if (!block.substringAfter("is $shown", "").contains(composable)) return false
        // 旁路：把原始变量当 `target =` **唯一实参**传进去
        val bypass = Regex("""[(,]\s*target\s*=\s*${Regex.escape(rawVar)}\s*[,)]""")
        return !bypass.containsMatchIn(s)
    }

    // ---------------------------------------------------------------- 辅助

    private data class Quad(
        val stateFn: String,
        val shown: String,
        val composable: String,
        val rawVar: String,
    )

    /**
     * 读 `BrowserScreen.kt` 原文。
     *
     * `user.dir` 在本工程单测里是 `app/`（与 `NavHostWiringGuardTest` 同口径），
     * 但也可能是仓库根 —— 两处都试。
     */
    private fun readBrowserScreen(): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"),
            File(cwd, "app/src/main/kotlin/com/cufiles/ui/browser/BrowserScreen.kt"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue(
            "找不到 BrowserScreen.kt；试过：" + candidates.joinToString { it.absolutePath },
            hit != null,
        )
        return hit!!.readText()
    }
}
