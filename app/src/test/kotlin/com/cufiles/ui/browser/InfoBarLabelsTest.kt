package com.cufiles.ui.browser

import com.cufiles.data.EntryPermissions
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.cufiles.ui.Dimens
import org.junit.Test

/**
 * 信息栏的守门（0.1.34 t65 立，**0.1.41 t3 按用户新裁决重写**）。
 *
 * ## 🔴 本轮是"用户推翻上一轮"，先说清哪些断言变了、哪些没变
 *
 * ### 用户原话（0.1.41 第 4 条，语气很重）
 *
 * > 「还有**文件夹，文件和大小只显示一份就行**你怎么加个 **|** 然后**重复显示**，
 * >  **有病吗**，**空着的地方不显示就行**」
 *
 * ### 断言清单（← 表示"本轮被用户否掉"）
 *
 * | 判据 | 断言 |
 * |---|---|
 * | 只显示**一份**（无第二组、无竖线） | [the row renders exactly one group and no separator] |
 * | 某计数为 0 ⇒ **那一项不出现** | [a zero count is omitted instead of rendered as zero] |
 * | 两个都 0 ⇒ 「空目录」 | [an empty directory says empty rather than omitting the whole line] |
 * | 目录大小无数据 ⇒ **整段省略**（0.1.34 起，**不得退化**） | [no size data omits the whole size label] |
 * | 计数从输入算出来 | [counts follow the entries they are computed from] |
 * | 大小算完就显示 | [the label appears as soon as the size text arrives] |
 * | 「..」不计入 | [a parent link entry is never counted as a folder] |
 * | 格式仍是"标签 空格 数字"、无冒号 | [the compact format is exactly label space number pairs] |
 * | 无全角/半角冒号 | [no fullwidth colon survives into either label] |
 * | 行内**一条**字符串、**组间两个空格**、不含逗号 | [the row text joins counts and size with two spaces and no comma] |
 * | ← ~~溢出时逐级省目录大小~~ | **已删**（见 [the width degradation was removed only after proving it dead]） |
 * | ← ~~单栏有大小放得下~~ | 同上（删） |
 * | ← ~~刚好放得下~~ | 同上（删） |
 * | ← ~~缺大小段不加间距~~ | 同上（删） |
 * | 拖动源行标识 | [the dragged source row is wired and styled with tokens] |
 *
 * ## 为什么这几条仍是纯函数断言
 *
 * 本工程没有 `compose-ui-test` 依赖，"这一行画出来长什么样"无法在 JVM 里观察。
 * 但"给定条目与大小文本，该产出什么文本"**恰好是纯函数** —— 把它抽出来之后，
 * 测试断言的那个函数**就是**渲染调用的那一个（`InfoBar.kt` 里的 `infoBarLabels`）。
 * 这与队长在 t60 上要求的口径一致：**钉行为，不钉代码长相**。
 */
class InfoBarLabelsTest {

    private fun entry(name: String, dir: Boolean = false) = FileEntry(
        id = "/storage/emulated/0/$name",
        name = name,
        path = "/storage/emulated/0/$name",
        isDirectory = dir,
        size = if (dir) 0L else 12L,
        lastModified = 1_760_000_000_000L,
        hidden = false,
        permissions = EntryPermissions(readable = true, writable = false, executable = false),
    )

    // ═════════════════ 0.1.41 t3：只显示一份、无竖线

    /**
     * **判据①**：整行只有**一份**计数，且**不得**出现分隔符 `｜`。
     *
     * ## 这条钉的正是用户骂的那一处
     *
     * ```text
     * 改前：文件夹 34, 文件 582, 目录大小 612B ｜ 文件夹 0, 文件 0
     *                                          ↑ 用户："你怎么加个 | 然后重复显示，有病吗"
     * 改后：文件夹 34, 文件 582, 目录大小 612B
     * ```
     *
     * ## 为什么同时断言源码里没有 `｜`
     *
     * 文案层不出现 `｜` 还不够 —— 0.1.40 的竖线是**另一个独立的 `Text`**
     * （`InfoBar.kt` 里 `text = "｜"`）。只断言"文案里没有"的话，
     * 有人把竖线留着、只是不再拼进字符串，这条测试仍绿而用户仍会看到竖线。
     * ⇒ 必须同时钉住**渲染文件里根本没有那个字面量**。
     */
    @Test
    fun `the row renders exactly one group and no separator`() {
        val labels = infoBarLabels(
            InfoBarCounts(folderCount = 34, fileCount = 582, sizeText = "612B"),
        )
        assertEquals("文件夹 34  文件 582  目录大小 612B", labels.text)
        // 竖线（全角 U+FF5C 与半角 |）都不得出现在**产出**里。
        assertFalse(
            "产出里出现了全角竖线 U+FF5C —— 用户明确要求去掉分隔符",
            labels.text.contains('\uFF5C'),
        )
        assertFalse("产出里出现了半角竖线 |", labels.text.contains('|'))

        // 源码级：渲染文件里不得再有那个 `Text("｜")`（防"留着但不拼进字符串"）。
        val infoBar = stripComments(readMain("ui/browser/InfoBar.kt"))
        assertFalse(
            buildString {
                appendLine("`InfoBar.kt` 里仍有竖线字面量 —— 用户 0.1.41 第 4 条要求去掉：")
                appendLine("  「你怎么加个 | 然后重复显示，有病吗」")
                appendLine("  注意：它在 0.1.40 是一个**独立的 Text**，光从字符串里去掉不够。")
            },
            infoBar.contains("\uFF5C"),
        )
        // 也不得再引用那个被删掉的"两栏之间间距"令牌。
        assertFalse(
            "`InfoBar.kt` 仍引用 `infoBarGroupGap`（那是竖线两侧的间距，已随竖线删除）",
            infoBar.contains("infoBarGroupGap"),
        )
    }

    // ═════════════════ 0.1.41 t3：空着的项不显示

    /**
     * **判据②**：某一项计数为 0 ⇒ **那一项整段不出现**（不是写「0」）。
     *
     * ## 用户原话
     *
     * > 「**空着的地方不显示就行**」
     *
     * ## 队长核实到的具体缺陷（他复现的那一屏）
     *
     * ```text
     * 文件夹 0, 文件 0   [42,302][225,339]   ← 空目录写了两个 0
     * ```
     * ⇒ 用户骂的"空着的地方不显示"**直接对象**就是这两个 0。
     *
     * ## 这张表就是判据本身（三种"只有一半"的形态）
     *
     * | 输入 | 期望 |
     * |---|---|
     * | 文件夹 3 / 文件 0 | `文件夹 3`（**不写**「文件 0」） |
     * | 文件夹 0 / 文件 12 | `文件 12`（**不写**「文件夹 0」） |
     * | 文件夹 5 / 文件 7 | `文件夹 5, 文件 7`（两项都有 ⇒ 都要） |
     */
    @Test
    fun `a zero count is omitted instead of rendered as zero`() {
        assertEquals(
            "文件数为 0 ⇒ 那一项整段不出现（用户：空着的地方不显示就行）",
            "文件夹 3",
            infoBarCountsText(folderCount = 3, fileCount = 0),
        )
        assertEquals(
            "文件夹数为 0 ⇒ 那一项整段不出现",
            "文件 12",
            infoBarCountsText(folderCount = 0, fileCount = 12),
        )
        assertEquals(
            "两项都 > 0 ⇒ 两项都要出现（不能只留一项）",
            "文件夹 5  文件 7",
            infoBarCountsText(folderCount = 5, fileCount = 7),
        )
        // 反例：任何一个"0"都不该被画出来。
        listOf(
            infoBarCountsText(3, 0),
            infoBarCountsText(0, 12),
        ).forEach { text ->
            assertFalse("产出里出现了「0」这个计数：「$text」", text.contains("0"))
        }
    }

    /**
     * **判据②的边界**：两个都 0（空目录）⇒ 显示「空目录」，**不是**空字符串、不是两个 0。
     *
     * ## 为什么这条不是"空着就不显示"的直接推论 —— 而是它的**例外**，理由如下
     *
     * ```text
     * 用户说的是「空着的地方」不显示（某一项为 0 时不要写 0）
     * 而不是「整行消失」
     * ⇒ 若两个 0 都不写、结果是空串，用户读到的是一段**不知所谓的空带**
     *   （本工程反复踩的"假沉默"同族）
     * ⇒ 「空目录」三个字既诚实又短（实测 30dp @10sp），
     *   而且它回答的正是用户此刻的问题："这个文件夹里有什么" → "什么都没有"
     * ```
     *
     * ⚠️ F-03（0.1.35 的教训）：**空 ≠ 读不到**。这条只覆盖"读到了、确实是 0"，
     * 不覆盖"还没读到" —— 后者由骨架/加载态表达，不归信息栏。
     */
    @Test
    fun `an empty directory says empty rather than omitting the whole line`() {
        val labels = infoBarLabels(infoBarCountsOf(entries = emptyList(), sizeText = null))
        assertEquals(
            "空目录必须显示「空目录」—— 不能是两个 0，也不能是空串（那会变成一条空带）",
            "空目录",
            labels.counts,
        )
        assertEquals("无大小数据 ⇒ 整行就是「空目录」这一项", "空目录", labels.text)
        assertFalse("空目录不该写「文件夹 0」", labels.counts.contains("0"))
        assertNull(labels.sizeLabel)

        // 空目录**有**大小数据时：仍显示「空目录, 目录大小 X」（大小与计数是独立数据源）。
        val withSize = infoBarLabels(infoBarCountsOf(entries = emptyList(), sizeText = "5.66KB"))
        assertEquals("空目录  目录大小 5.66KB", withSize.text)
    }

    // ══════════════════════ 判据③：无数据整段省略（0.1.34 起，不得退化）

    /**
     * **这是本任务最容易做错的一条。**
     *
     * 用户原话括号里那句「如无数据则不显示"目录大小"四个字」有两种实现：
     * ```
     * ❌ "目录大小 "（或 0.1.36 的 "目录大小："）  ← 标签在、值空着（用户明确否掉的就是这个）
     * ✅ （整段不存在）   ← 本实现
     * ```
     * 所以断言必须是 `null`（= Composable 根本不产生那段文字），
     * 而不是"等于空串"（空串会被画成一段空白，正是被否掉的形态）。
     *
     * ⚠️ 0.1.41 删掉了"溢出降级"那套逻辑，但**这一条判据没有删** ——
     * 它是用户 0.1.34 的逐字要求，与"只显示一份"无关。
     */
    @Test
    fun `no size data omits the whole size label`() {
        assertNull(
            "无数据时必须返回 null（整段不显示），不能是空串 —— 空串会被画成一段空白",
            infoBarLabels(InfoBarCounts(1, 2, sizeText = null)).sizeLabel,
        )
        // 退化防护：若将来有人把失败分支改成 ""，仍必须不显示。
        assertNull(
            "空串也必须当成无数据（否则会出现「目录大小 」后面什么都没有）",
            infoBarLabels(InfoBarCounts(1, 2, sizeText = "")).sizeLabel,
        )
        assertNull(
            "全空白同样当无数据",
            infoBarLabels(InfoBarCounts(1, 2, sizeText = "   ")).sizeLabel,
        )
        // 有数据时**必须**有标签（防"永远不显示"的另一种退化）
        assertEquals(
            "目录大小 6.73MB",
            infoBarLabels(InfoBarCounts(1, 2, sizeText = "6.73MB")).sizeLabel,
        )
    }

    // ══════════════════════ 判据④⑤：跟随更新

    /**
     * 计数必须**从输入算出来**，不是缓存的常量。
     *
     * 用同一组函数喂两组不同条目 ⇒ 结果必须不同。若有人把计数写成 `remember { }`
     * 或固定值，这条会红。
     */
    @Test
    fun `counts follow the entries they are computed from`() {
        val a = infoBarCountsOf(
            entries = listOf(entry("d1", dir = true), entry("d2", dir = true), entry("f1")),
            sizeText = null,
        )
        assertEquals(2, a.folderCount)
        assertEquals(1, a.fileCount)

        val b = infoBarCountsOf(
            entries = listOf(entry("f1"), entry("f2"), entry("f3")),
            sizeText = null,
        )
        assertEquals("换了一组条目，文件夹数必须跟着变", 0, b.folderCount)
        assertEquals(3, b.fileCount)
        assertFalse(
            "两组输入必须产出不同结果（否则计数是常量）",
            infoBarLabels(a).text == infoBarLabels(b).text,
        )
    }

    /**
     * 判据⑤：目录大小**算完后**从不显示变成显示 —— 不得要求刷新页面。
     *
     * 这条在纯函数层面的形态是："同一组条目，`sizeText` 从 null 变成有值 ⇒
     * 标签从 null 变成非 null"。Composable 侧由 `produceState` 保证重组
     * （见 `BrowserScreen` 的挂载点），这里钉住的是**数据契约**。
     */
    @Test
    fun `the label appears as soon as the size text arrives`() {
        val entries = listOf(entry("d1", dir = true))
        val before = infoBarLabels(infoBarCountsOf(entries, sizeText = null))
        val after = infoBarLabels(infoBarCountsOf(entries, sizeText = "6.73MB"))

        assertNull("算完之前不显示", before.sizeLabel)
        assertEquals("算完之后必须显示（不得要求刷新页面）", "目录大小 6.73MB", after.sizeLabel)
        assertEquals(
            "计数不受大小到达影响（两者是独立数据源）",
            before.counts,
            after.counts,
        )
    }

    // ══════════════════════ 防御：「..」不得被计数

    /**
     * **反例**：「..」若出现在 entries 里，**不得**被算成文件夹。
     *
     * ## 背景（我先写错、核实后改）
     *
     * 我第一版以为"列表首项恒是「返回上一级」"，于是写了个 `filterNot { it.isParentLink }`。
     * 核实后发现**那个假设是错的**：
     * ```
     * BrowserPane.kt:1019  item(key = "pane-parent") { ParentRow(...) }   ← 独立 item
     * BrowserPane.kt:1087  itemsIndexed(items = pageEntries)              ← 真条目从这里开始
     * ⇒ 「..」是 LazyColumn 里独立的一项，由路径派生，**不是 FileEntry**
     * ⇒ `pane.entries` 里从来没有它
     * ```
     * ⇒ 所以保留剔除，并用**这条反例**钉住它 —— 而不是靠"现在不会发生"。
     */
    @Test
    fun `a parent link entry is never counted as a folder`() {
        val withParent = infoBarCountsOf(
            entries = listOf(
                entry("..", dir = true),
                entry("d1", dir = true),
                entry("f1"),
            ),
            sizeText = null,
        )
        assertEquals(
            "「..」不是当前目录里的条目 —— 算进去会让每个目录都多 1 个文件夹",
            1,
            withParent.folderCount,
        )
        assertEquals(1, withParent.fileCount)

        // 对照：没有「..」时结果相同（说明剔除只影响它自己）
        val withoutParent = infoBarCountsOf(
            entries = listOf(entry("d1", dir = true), entry("f1")),
            sizeText = null,
        )
        assertEquals(withoutParent.folderCount, withParent.folderCount)
        assertEquals(withoutParent.fileCount, withParent.fileCount)
    }

    // ═════════════════ 0.1.37 t1 紧凑格式（0.1.42：分隔符 → 两个空格）

    /**
     * 用户原话（0.1.37 第 1 条）：
     *
     * > 「顶栏下面那一行栏**减小间距，多减一点，紧凑些，文字也紧凑些，可以使用英文逗号**」
     *
     * ## 这条钉什么
     *
     * 新格式的**逐字**形态：`文件夹 33  文件 582` / `目录大小 >434MB`。
     *
     * ⚠️ 0.1.42 起组间分隔是**两个空格**（用户「不要有逗号，直接空格就行」）；
     *    这一条仍然成立的部分是"**标签␠数字**、没有冒号"。
     *    ⚠️ 0.1.37 原话里那句"可以使用英文逗号"已被 0.1.42 的更新指令覆盖 ——
     *    同一位用户、更晚的一句话，而"不要有逗号"是明确的变更动词。
     *
     * ⚠️ 这里刻意用**大数**（33 / 582）而不是 3 / 12：
     * 真实设备上最常见的正是「33 文件夹 / 582 文件」这一档。
     * 用真实规模做断言，避免"测试里好看、实机上不成立"。
     */
    @Test
    fun `the compact format is exactly label space number pairs`() {
        val labels = infoBarLabels(
            InfoBarCounts(folderCount = 33, fileCount = 582, sizeText = ">434MB"),
        )
        assertEquals(
            "计数文案必须逐字是「文件夹 33  文件 582」（标签与数字 1 空格，两项之间 2 空格）",
            "文件夹 33  文件 582",
            labels.counts,
        )
        assertEquals(
            "目录大小文案必须逐字是「目录大小 >434MB」（去全角冒号）",
            "目录大小 >434MB",
            labels.sizeLabel,
        )
        // 末项**不得**再跟逗号：那会读成"还有下一项"，而其实没有了。
        assertFalse(
            "计数文案末尾不得有逗号（会暗示还有第三项）",
            labels.counts.trimEnd().endsWith(","),
        )
    }

    /**
     * **反例守门**：文案里**不得**出现任何全角冒号 `：`（U+FF1A）。
     *
     * ## 为什么断言"纯函数的输出"而不是 grep 源码
     *
     * 队长裁决（原文）：「"禁止中文冒号"要钉**完整形态**，不能只 grep `：`
     * ⇒ 因为 KDoc 里可能写"不要用中文冒号"（那正是本轮"注释干扰 grep"）
     * ⇒ **或者直接断言"文案输出里不含 U+FF1A"** ⇒ **后者更好**」。
     *
     * ⇒ 本断言直接读 [infoBarLabels] 的**产出**，不碰源码文本。
     * 好处：**注释里怎么写都不会影响它**，而"用户真正会看到的字符串"被钉死。
     */
    @Test
    fun `no fullwidth colon survives into either label`() {
        val fullwidthColon = '\uFF1A'
        // 覆盖"有大小"与"无大小"两条分支 —— 两条都可能各自写错。
        val withSize = infoBarLabels(InfoBarCounts(33, 582, sizeText = "6.73MB"))
        val withoutSize = infoBarLabels(InfoBarCounts(0, 0, sizeText = null))

        assertFalse(
            "计数文案里出现了全角冒号 U+FF1A（本轮要求的是空格分隔）",
            withSize.counts.contains(fullwidthColon),
        )
        assertFalse(
            "目录大小文案里出现了全角冒号 U+FF1A",
            withSize.sizeLabel!!.contains(fullwidthColon),
        )
        assertFalse(
            "空目录分支的计数文案里出现了全角冒号 U+FF1A",
            withoutSize.counts.contains(fullwidthColon),
        )
        // 半角冒号同样不该出现在这一行：那是"标签: 数字"的另一种写法，
        // 用户要求的是空格分隔，不是"把全角冒号换成半角冒号"。
        assertFalse(
            "出现了半角冒号（本条要求的是空格分隔，不是半角冒号写法）",
            withSize.text.contains(':'),
        )
    }

    /**
     * **整行一条字符串、分隔符是两个空格、不含任何逗号**（0.1.42 用户裁决）。
     *
     * ## 🔴 本轮断言口径**变了**（不是放宽，是用户换掉了分隔符）
     *
     * ```
     * 0.1.37/0.1.41：文件夹 3, 文件 12, 目录大小 6.73MB   ← 英文逗号
     * 0.1.42        ：文件夹 3  文件 12  目录大小 6.73MB   ← 两个空格（用户本轮原话）
     * ```
     * 用户原话：「顶栏下面那一行**不要有逗号，直接空格就行**」。
     *
     * ## 这条钉四件事
     *
     * 1. 逐字形态（含**两个**空格的组间分隔 —— 队长补的判据①）；
     * 2. **一个逗号都没有**（`, ` 与 `，` 都不得出现）；
     * 3. 末尾不得有分隔符；
     * 4. 只有一项时**没有任何**分隔符。
     */
    @Test
    fun `the row text joins counts and size with two spaces and no comma`() {
        val withSize = infoBarLabels(InfoBarCounts(3, 12, sizeText = "6.73MB")).text
        assertEquals(
            buildString {
                appendLine("整行逐字形态不对（用户 0.1.42：「不要有逗号，直接空格就行」）。")
                appendLine("  期望：文件夹 3␠␠文件 12␠␠目录大小 6.73MB")
                appendLine("  组内「标签␠数字」是 1 个空格，组间是**两个**空格。")
            },
            "文件夹 3  文件 12  目录大小 6.73MB",
            withSize,
        )
        // ① 判据①：不得有任何逗号（半角与全角）。
        assertEquals(
            "整行不得含半角逗号 ',' —— 用户本轮逐字要求去掉逗号",
            0,
            withSize.count { it == ',' },
        )
        assertEquals(
            "整行不得含全角逗号 '，' (U+FF0C)",
            0,
            withSize.count { it == '\uFF0C' },
        )
        // ② 判据①：组间必须是**两个**空格（不是 1 个 —— 1 个会读成「12 个目录大小」）。
        assertTrue(
            buildString {
                appendLine("整行里找不到「数字 + 两个空格 + 下一个标签」的组间分隔：$withSize")
                appendLine("  ⇒ 组间若只有 1 个空格，`12 目录大小` 会与组内的「文件夹 3」同档，")
                appendLine("    用户读不出「这是两段」⇒ 违反用户「直接空格就行」的可读性前提。")
            },
            Regex("""\d {2}\S""").containsMatchIn(withSize),
        )
        // ③ 组间分隔符**恰好**是常量里那一个（防止有人改成 3 个空格或混入 U+00A0）。
        assertEquals(
            "组间分隔符必须是两个普通空格 U+0020（不是 U+00A0、不是 1 个、不是 3 个）",
            "  ",
            InfoBarGroupSeparator,
        )
        assertFalse(
            "InfoBarGroupSeparator 里混入了 U+00A0（不换行空格）—— 那会让所有找空格的判据失效",
            InfoBarGroupSeparator.contains('\u00A0'),
        )

        // ④ 无大小：恰好一个组间分隔，且仍是两个空格。
        val noSize = infoBarLabels(InfoBarCounts(3, 12, sizeText = null)).text
        assertEquals("文件夹 3  文件 12", noSize)
        assertEquals("无目录大小时同样不得有逗号", 0, noSize.count { it == ',' })

        // ⑤ 只有一项时**一个分隔符都不该有**（否则读成"还有下一项"）。
        assertEquals("文件夹 3", infoBarLabels(InfoBarCounts(3, 0, null)).text)
        assertFalse(
            "只有一项时不得出现组间分隔符",
            infoBarLabels(InfoBarCounts(3, 0, null)).text.contains(InfoBarGroupSeparator),
        )
    }

    // ═════════════════ 0.1.41 t3：删除"溢出降级"这件事本身要有证据

    /**
     * **队长设的前提条件**：删 `infoBarDropPlan` 之前必须先证明它"永不触发"。
     *
     * ## 证明（用系统字体按真实字号量最坏情况）
     *
     * ```
     * 最坏文案「文件夹 99999, 文件 99999, 目录大小 >999GB」 = 196.1dp   (10sp)
     * 右侧任务区最坏「⟳ 运行 99」 = 36.7dp + 图标 14 + 间距 4 + 内边距 16
     * ```
     * | 屏宽 | 左半可用 | 最坏文案 | 余 |
     * |---|---|---|---|
     * | 411.4dp（本机） | 305.6dp | 196.1dp | 109.5dp |
     * | 360dp（小屏） | 254.2dp | 196.1dp | 58.1dp |
     * | 320dp（极窄） | 214.2dp | 196.1dp | **18.1dp** |
     * ⇒ **连 320dp 都放得下** ⇒ 那套"逐级省目录大小"是**死代码**。
     *
     * ## 这条测试钉的是什么
     *
     * 不是"降级函数的行为"（那个已经删了），而是**删除之后仍然成立的性质**：
     * 1. `InfoBarLabelsTest` 里不再有任何 `infoBarDropPlan` 引用（否则编译就红）；
     * 2. `InfoBar.kt` 不再引用它，也**不再有** `BoxWithConstraints` 那套测量
     *    （它的存在理由正是"给降级喂可用宽度"，降级没了就不该留）；
     * 3. **而"无数据不显示大小"这条判据还在**（见 [no size data omits the whole size label]）
     *    —— 这是"删的是复杂度、不是判据"的证据。
     */
    @Test
    fun `the width degradation was removed only after proving it dead`() {
        val infoBar = stripComments(readMain("ui/browser/InfoBar.kt"))
        assertFalse(
            buildString {
                appendLine("`InfoBar.kt` 仍引用 `infoBarDropPlan` —— 它已被删除：")
                appendLine("  ⇒ 只剩一份后最坏文案 196.1dp，连 320dp 窄屏都放得下（余 18.1dp）")
                appendLine("  ⇒ 而且它量的是 `BoxWithConstraints.maxWidth`，")
                appendLine("     在 `weight(1f, fill=false)` 之下那个值已变成**自身内容宽**")
                appendLine("     ⇒ 继续留着它只会量错东西、给出假的「放得下」结论")
            },
            infoBar.contains("infoBarDropPlan"),
        )
        assertFalse(
            "`InfoBar.kt` 仍用 `BoxWithConstraints` —— 那套测量只为给降级喂宽度，降级已删",
            infoBar.contains("BoxWithConstraints"),
        )
        // 但"单行 + 省略号"的兜底必须留着（最后一道防线，不依赖任何测量）。
        assertTrue(
            "`InfoBar.kt` 没有 `maxLines = 1` + `Ellipsis` 兜底 ⇒ 极窄屏上文字会折行（判据⑦）",
            infoBar.contains("maxLines = 1") && infoBar.contains("TextOverflow.Ellipsis"),
        )
    }

    // ═════════════════ 0.1.41 t3：任务区贴右 + 上下间距

    /**
     * **判据⑤**：任务区必须**紧贴最右**（不是"顺次排在左半后面"）。
     *
     * ## 用户原话
     *
     * > 「**任务那个挪到最右侧**（紧贴右侧，**不要顺次排在后面**）」
     *
     * ## 实测证据（改前）
     *
     * `uiautomator dump`：任务文案右边界 `x=997`，屏幕右沿 `1080` ⇒ **还剩 83px**。
     * 根因是 `Row` 里左半 `fill = false` 后**没有任何元素吃掉富余**，而 `Row`
     * 默认把剩余空间留在末尾 ⇒ 右半被贴在左半后面。
     *
     * ## 这条钉的是"吃掉富余的那一个 Spacer"
     *
     * ⚠️ 为什么必须钉源码而不是"看起来对"：这是**布局属性**，纯函数测不到；
     * 而少了这行代码不会有任何编译错误、也不会有运行时异常 —— 只是"没贴右"。
     */
    @Test
    fun `the task area is pushed to the far right by a filler spacer`() {
        val infoBar = stripComments(readMain("ui/browser/InfoBar.kt"))
        // ── 正确形态：**只有一个** `weight(1f)`，且它在左半上 ────────────────
        //
        // ## ⚠️ 这里钉的判据被我实机证伪过一次，先看反例
        //
        // 我第一版写的是 `weight(1f, fill=false)` + `Spacer(weight(1f))`，理由
        // "左半只吃自身宽、Spacer 吃剩余 ⇒ 右半贴右"。**实测不成立**：
        // ```text
        // 任务区右边界 998px ⇒ 距屏 103px = 39.2dp，而 0.1.40 是 83px
        // ⇒ 改后比改前**还差 20px**
        // ```
        // 根因：`weight` 按**比例分配**剩余空间，两个 `1f` 各得 50% ⇒ 左半只需 381px
        // 而分到 442px、`fill=false` 就**放弃 61px**，那 61px 落在末尾。
        assertTrue(
            buildString {
                appendLine("`InfoBarRow` 的左半没有 `weight(1f)`（fill 须为默认 true）：")
                appendLine("  ⇒ 左半撑不满剩余宽 ⇒ 任务区不会紧贴右侧（用户判据⑤）")
                appendLine("  ⇒ 实测正确形态：右边界 1059px = 距屏 16dp（= infoBarHorizontal）")
            },
            Regex("""InfoBarLine\([\s\S]{0,200}?weight\(1f\)""").containsMatchIn(infoBar),
        )
        // **反例**：不得再出现第二个 weight（它们会平分空间 —— 就是那个 bug）。
        assertFalse(
            buildString {
                appendLine("`InfoBarRow` 里有**两个** `weight(...)`：")
                appendLine("  ⇒ Compose 的 weight 按**比例分配**剩余空间，两个 1f 各得 50%")
                appendLine("  ⇒ 左半只需 381px 却分到 442px，fill=false 会放弃 61px")
                appendLine("  ⇒ 那 61px 落在末尾 ⇒ 任务区距屏 39.2dp（实测），比改前还差")
                appendLine("  ⇒ 正确做法：**只留左半那一个** weight，固定宽 Spacer 只留最小缝")
            },
            Regex("""weight\(\s*1f\s*\)""").findAll(infoBar).count() > 1,
        )
        // 左半不得是 `fill = false`（那正是上一版 bug 的一半）。
        assertFalse(
            "左半仍写 `fill = false` ⇒ 会放弃分到的富余宽度，任务区贴不到右",
            Regex("""weight\(1f,\s*fill\s*=\s*false\)""").containsMatchIn(infoBar),
        )
        // 但左半的 weight 必须存在（防"两个都删了 ⇒ 任务区跟着文字走"）。
        assertTrue(
            "左半与右半之间必须留一条**固定宽**的最小缝（不是 weight，否则又平分）",
            Regex("""Spacer\(Modifier\.width\(Dimens\.infoBarItemGap\)\)""").containsMatchIn(infoBar),
        )
    }

    /**
     * **判据③④**：上下间距的两条令牌必须存在、且**上下都收紧**。
     *
     * ## 为什么这条必须存在（用户抱怨的原话）
     *
     * > 「顶栏下面那一行**间距缩放得不够**，要求**挨在顶栏的文字下面一点点**
     * >  （不要完全挨到顶栏文字），然后**与下方文件区域的间距也缩小**」
     *
     * ## ⚠️ 这条钉的是"两条令牌被真的用上"，不是"某个数值"
     *
     * 数值可以再调（用户还会再提），但**必须有可调的落点**，而且
     * **不得为负**（负 margin 会让信息栏侵进顶栏/卡片的点击热区）。
     */
    @Test
    fun `the vertical gaps are real tokens and never negative`() {
        val top = Dimens.infoBarTopGap
        val bottom = Dimens.infoBarBottomGap
        assertTrue("上间距不得为负（负值会让信息栏侵进顶栏的按钮热区）：$top", top.value >= 0f)
        assertTrue("下间距不得为负（负值会压住卡片里「返回上一级」的点击区）：$bottom", bottom.value >= 0f)
        assertTrue("上间距没有收紧（应 < 2dp，改前是挂载点借用的 2dp）：$top", top.value < 2f)
        assertTrue("下间距没有收紧（应 < 2dp，改前是挂载点借用的 2dp）：$bottom", bottom.value < 2f)

        // ── 行高必须容得下文字，且**不得比 0.1.40 已发布的预算更紧** ────────────
        //
        // ## 判据用"不退化"而不是"能装下行框"（两个数字必须分清）
        //
        // ```text
        // 11sp 系统字行框 = ascent 12.95 + descent 3.43 = **16.38dp**（实测）
        // 0.1.40 已发布预算 = 24dp 行高 − 2×4dp padding = **16.00dp**
        // ```
        // ⇒ 16.00 < 16.38，**0.1.40 本身就是"行框略大于预算"**，而它实机没有可见裁字 ——
        //   因为这条路径**没有 `clip`**（我 grep 过：`InfoBar.kt` 与 `CuTaskStatusBar`
        //   的状态行都没有 clip），Compose 的 `Text` 单行不会把行框溢出裁掉。
        //
        // ⇒ 所以我第一版拿 16.38 当阈值是**拿库的边界当自己的判据**，会把 0.1.40
        //   这个"已发货且用户接受"的值判成红。**正确的判据是"不退化"**：
        //   预算 ≥ 已发布的 16.00dp。
        //
        // ⚠️ 但这不影响"18dp 是错的"那个结论：18 − 2×2 = **14dp**，
        //   比已发布的 16dp 少 2dp（−12.5%）⇒ 那才是真的会裁/挤。
        val shippedBudgetDp = 16.0f   // 0.1.40 已发布：24dp − 2×4dp
        val contentBudget = Dimens.infoBarHeight.value - 2 * Dimens.infoBarTaskVerticalPadding.value
        assertTrue(
            buildString {
                appendLine("信息栏的文字预算退化了：${Dimens.infoBarHeight} 行高 − 2×${Dimens.infoBarTaskVerticalPadding} padding")
                appendLine("  = ${contentBudget}dp，而 0.1.40 已发布的是 $shippedBudgetDp dp（24dp − 2×4dp）")
                appendLine("  ⇒ 预算变小 ⇒ 11sp 文案（行框 16.38dp）被挤/被裁 ⇒ 破坏判据⑦「仍是一行」")
                appendLine("  ⇒ 收紧间距**不得**以牺牲文字预算为代价")
            },
            contentBudget >= shippedBudgetDp - 0.01f,
        )
        // 图标同样不得被裁（14dp < 16.38dp，通常被文字覆盖，但单独钉一次防回归）。
        assertTrue(
            "行高装不下 14dp 任务图标（会被裁）",
            contentBudget >= Dimens.infoBarTaskIconSize.value - 0.01f,
        )

        // 渲染文件必须真的读这两条令牌（防"令牌写了、没人用"的零接线形态）。
        val infoBar = stripComments(readMain("ui/browser/InfoBar.kt"))
        assertTrue(
            "`InfoBarRow` 没有读 `Dimens.infoBarTopGap` ⇒ 上间距的令牌是死值",
            infoBar.contains("Dimens.infoBarTopGap"),
        )
        assertTrue(
            "`InfoBarRow` 没有读 `Dimens.infoBarBottomGap` ⇒ 下间距的令牌是死值",
            infoBar.contains("Dimens.infoBarBottomGap"),
        )
    }

    /**
     * **判据①的另一半**：挂载点必须只订阅**激活栏**（不再算两栏的目录大小）。
     *
     * ## 为什么这条重要（不只是"少扫一棵树"）
     *
     * 改前 `BrowserScreen` 有两个 `produceState`（`leftSizeText` / `rightSizeText`），
     * 各订阅一栏的目录大小 —— 而 `DirectorySizeCache.sizeText` 是 `statTree` 递归扫描。
     * 只剩一份之后，另一栏那次扫描的结果**永远不会被渲染** ⇒ 纯浪费 I/O。
     *
     * ⚠️ 若有人把两栏都留着、只是渲染时挑一个，这条会红 —— 而那时用户看到的一样，
     * 但**每次切目录都会多扫一棵树**（在远端/大目录上是能感觉到的卡顿）。
     */
    @Test
    fun `only the active pane is subscribed for directory size`() {
        val screen = stripComments(readMain("ui/browser/BrowserScreen.kt"))
        assertFalse(
            "`BrowserScreen` 仍有 `rightSizeText` ⇒ 还在算非激活栏的目录大小（结果永不被渲染）",
            screen.contains("rightSizeText"),
        )
        assertTrue(
            "`BrowserScreen` 没有订阅激活栏的目录大小 ⇒ 信息栏永远不显示大小（判据⑤退化）",
            screen.contains("activeSizeText"),
        )
        assertTrue(
            "信息栏挂载点没有传 `state.activeSlot` 的那一份计数 ⇒ 可能又变回「两栏各一组」",
            Regex("""infoBarCountsOf\(\s*activeEntries""").containsMatchIn(screen),
        )
    }

    // ══════════════════════ 拖动标识：源行必须留位置痕迹（判据⑧）

    /**
     * 用户原话：「拖动时**原按钮要有被选中的标识**」。
     *
     * 「原按钮」= 被拖起的那一行。判据：
     * 1. `FileRow` 有 `dragged` 参数；
     * 2. 调用点**真的传了**（`dragHost?.draggedRow == (slot to entry.id)`）——
     *    这是本工程反复出现的"零接线"形态：参数写了、默认 false、没人传 ⇒ 等于没做；
     * 3. 视觉用 `graphicsLayer{alpha}` + `border`，且**颜色走令牌**（`colors.primary`）。
     *
     * ## 🔴 0.1.48 t2：判据从「只比 id」升级成「**栏 + id**」
     *
     * 用户原话：
     * > 「长按拖动左栏时若右栏与左栏是同目录则右栏不要重复有被选中选择的标识
     * >  （右栏被拖动时也是）」
     *
     * 改前调用点是 `draggedEntryId == entry.id`（只比 id）⇒ 双栏同目录时
     * 同一个文件的 id 在两栏完全相同 ⇒ **右栏也命中** ⇒ 重复标识。
     * ⇒ 现在必须带 `slot`。本断言因此**从"属性存在"升级成"栏身份真的参与了判据"**：
     *   若有人改回单值，这里的正则匹配不上 ⇒ **测试会红**。
     */
    @Test
    fun `the dragged source row is wired and styled with tokens`() {
        val pane = stripComments(readMain("ui/browser/BrowserPane.kt"))
        // 1. 参数存在
        assertTrue(
            "`FileRow` 没有 `dragged` 参数 ⇒ 拖动时源行没有任何标识",
            Regex("""dragged\s*:\s*Boolean\s*=\s*false""").containsMatchIn(pane),
        )
        // 2. **调用点真的传了**（零接线防护）+ **栏身份必须参与判据**（0.1.48 t2）
        assertTrue(
            buildString {
                appendLine("`FileRow` 的调用点没有传 `dragged`，或判据退回了「只比 id」。")
                appendLine("  ⇒ 参数默认 false ⇒ 拖动时源行**永远不会有标识**")
                appendLine("  ⇒ 这正是本轮反复出现的形态：参数写了、没人传 ⇒ 等于没做")
                appendLine("  ⚠️ 而若写成 `draggedEntryId == entry.id`（只比 id）：")
                appendLine("     双栏同目录时两行 id 相同 ⇒ **右栏也显示标识**（用户 0.1.48 报的缺陷）")
            },
            Regex("""dragged\s*=\s*dragHost\?\.draggedRow\s*==\s*\(\s*slot\s+to\s+entry\.id\s*\)""")
                .containsMatchIn(pane),
        )
        // 2b. **反向断言**：源码里不得再出现"只比 id"的旧形态。
        //
        // 这条是本轮新增的**退化防护**：只靠上面的正向正则会漏掉"两处都写了、
        // 实际生效的是旧那处"的情形。而 `draggedEntryId` 这个属性已经**不存在**了，
        // 所以任何残留都是编译错误 —— 这里再加一道源码级保险，让意图写在测试里。
        assertTrue(
            buildString {
                appendLine("⚠️ `BrowserPane.kt` 里还有 `draggedEntryId` —— 那是**只比 id** 的旧形态。")
                appendLine("  ⇒ 双栏同目录时会让右栏重复显示标识（用户 0.1.48 报的缺陷）。")
            },
            !pane.contains("draggedEntryId"),
        )
        // 3. 视觉两维度 + 令牌
        assertTrue(
            "源行标识没有压暗（找不到 graphicsLayer{alpha = draggedAlpha}）",
            pane.contains("this.alpha = draggedAlpha"),
        )
        assertTrue(
            "源行标识没有描边（找不到 border(width = Dimens.draggedRowBorderWidth）",
            pane.contains("Dimens.draggedRowBorderWidth"),
        )
        assertTrue(
            "描边颜色不是主题令牌（应为 colors.primary）",
            pane.contains("val outlineColor = MiuixTheme.colorScheme.primary") &&
                pane.contains(".selectionGroupBorder(listState, outlines, outlineColor)") &&
                pane.contains("setOfNotNull(liftedId)"),
        )
    }

    /**
     * 剥掉注释再断言（本工程反复踩的"**注释干扰 grep**"陷阱）。
     *
     * ## 为什么必须有这一步
     *
     * 我第一次写这三条源码级断言时**它们全红**，而源码其实是对的 —— 因为
     * `InfoBar.kt` 的 KDoc 里**逐字引用了用户原话**（`「你怎么加个 | 然后重复显示」`），
     * 还写了"`infoBarDropPlan` 已删除"。于是 `contains("｜")` / `contains("infoBarDropPlan")`
     * 命中的是**注释**，不是代码。
     *
     * 这正是 0.1.37 记录过的同一族问题：**注释里为了讲清历史，必须提到被禁的东西**，
     * 而那会让"源码里有没有它"这类断言变成测注释。
     * ⇒ 钉代码长相的断言，必须先剥注释。
     *
     * ⚠️ 与 `TaskStatusBarTest.stripComments` **同一个实现**（同一条口径）。
     */
    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)^\s*//.*$"""), "")
            .replace(Regex("""(?m)\s+//.*$"""), "")

    private fun readMain(relative: String): String {
        val cwd = java.io.File(System.getProperty("user.dir"))
        val candidates = listOf(
            java.io.File(cwd, "src/main/kotlin/com/cufiles/$relative"),
            java.io.File(cwd, "app/src/main/kotlin/com/cufiles/$relative"),
        )
        val hit = candidates.firstOrNull { it.isFile }
        assertTrue("找不到 $relative；试过：" + candidates.joinToString { it.absolutePath }, hit != null)
        return hit!!.readText()
    }
}
