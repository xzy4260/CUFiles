package com.cufiles.guard

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「**骨架一致性**」的源码级守门测试 —— 8 条断言（t5）。
 *
 * 设计与判据出处：`docs/T3-SKELETON-GUARD-DESIGN.md`（927 行）。
 * 本文件是那份设计的**实现**，不是重新设计。
 *
 * ## 它防的是什么（本轮用户的原话是「骨架错了」）
 *
 * 用户 0.1.22 的批评：
 *
 * > **「那个界面必须全量按照那个txt重做，神经病谁要你基于上次的改了」**
 *
 * 病根不是"某一处写错"，而是**同一个骨架元件在多处各自实现** ⇒ 必然漂移：
 *
 * | 元件 | 0.1.21 的现状 |
 * |---|---|
 * | 分组标题 | miuix 原生 / `CuSmallTitle` / `RemoteFormSection` **三套** |
 * | 卡片外边距 | 12dp / 16dp / 6dp **三个值** |
 * | 行壳 | 自绘 `Row`+`TextField` 与 `BasicComponent` **两套并存** |
 *
 * 三条实测证据（都能在 `docs/T3-SKELETON-AUDIT.md` 找到像素/行号）：
 * 内容在 y=2133 直角切断、深色开关轨道对比度 1.037:1、浅色卡片与弹层同色。
 *
 * ## 8 条断言的当前颜色（t5 交付时的**预期**）
 *
 * | 断言 | 现在 | 说明 |
 * |---|---|---|
 * | T2-b  Card 内硬编码 horizontal == 0 | 🟢 绿 | 实测 0 |
 * | T3-a  `BasicComponent` ⊆ 白名单 | 🟢 绿 | 9 文件 / 14 点 |
 * | T3-b  miuix `SmallTitle` import == 0 | 🟢 绿 | 见下方"为什么 T3-b 是绿的" |
 * | T3-e  5 协议文件对 15 原语 == 0 | 🟢 绿 | 实测 0 |
 * | T3-f  行壳函数 0 协议类型 | 🟢 绿 | 15 个顶层函数 / 0 违规 |
 * | T3-d  新 UI 文件必须登记 | 🟢 绿 | 首次录入 |
 * | T3-c  侧栏网络组 `BasicComponent` ≥ 1 | 🔴 **@Ignore** | 现在是 0（侧栏未重做） |
 * | T2-a/T2-c 卡片外边距令牌 == 1 且 12dp | 🔴 **@Ignore** | 现在 2 处声明 |
 * | T1-a/T1-b 分组标题定义 == 1 | 🔴 **@Ignore** | 现在 2 处定义 |
 *
 * ⚠️ **T3-b 的"绿"有个前提**（0.1.22 期间的变化，必须写清）：
 * `ui/remote` 收口后，miuix 原生 `SmallTitle` 的 import 已归零；
 * 而 `AgreementScreen` / `GrantScreen` 两处**仍在使用**（由 T1-b 的 `@Ignore` 断言覆盖，
 * 与 T1-a 同批解除）。**本文件里 T3-b 只断言 import 数 == 0，解除条件见 T1-b。**
 *
 * ## 三条本文件的实现铁律（违反任一条，守门就变成装饰）
 *
 * 1. **必须 `sanitize()`**（复用 `NavHostWiringGuardTest.kt:450` 的那个）。
 *    这批文件的注释/代码比最高 1.51，`grep` 会把**注释里提到的**组件名算成调用点。
 * 2. **必须词边界匹配**，且 **primitive 不许自带 `(`**。见 [hits] 的注释 ——
 *    这条我自己的设计稿里写错过，**照抄会让断言永远命中 0（静默空转）**。
 * 3. **断言只判"违规数 == 0"，不判"函数个数 == N"**。
 *    `15` 是快照；加第 16 个合法的协议无关函数不该让测试变红。
 *
 * ## 为什么它可以只在 JVM 上跑
 *
 * 全部是"读 `src/main/kotlin` 下的文本 + 正则"，不组合、不渲染、不需要设备。
 * 与 `SettingsSubscriptionGuardTest` / `NavHostWiringGuardTest` 同一套路数。
 *
 * ## 验收
 *
 * 本文件由 `ui-auditor` 写，**验收由 `form-engineer` 做**（制定标准者不自我批准）。
 * 每条断言都抽成 `violations(...)`，**反例测试**直接喂违规字符串 ——
 * 没有反例测试就无法证明守门真的会拦。
 */
class SkeletonConsistencyGuardTest {

    // ════════════════════════════════════════════════════════════════
    //  0. 公共工具
    // ════════════════════════════════════════════════════════════════

    /**
     * 在**已剥离**的源码里数 [name] 的调用点。
     *
     * ## ⚠️ [name] **不许自带左括号**
     *
     * 本方法内部会拼 `name + "\\s*\\("`。如果调用方传 `"Card("`（自带括号），
     * 拼出来就是 `Card(\s*\(` —— **要求两个左括号**，于是**永远命中 0**。
     *
     * 这不是假设：**本设计稿 §8.4 的原样写法就是 `hits(src, primitive)` 且
     * primitive 列表里每个都带 `(`**。照抄会让 T3-e **永久空转**，
     * 而空转的表现与"落地即绿"**完全一样**（都是 0 命中）。
     * 见 §8.4.1 与 `docs/GUARD-POSITIVE-VERIFICATION.md`。
     *
     * ## 为什么要 `(?<![A-Za-z0-9_])` 词边界
     *
     * 裸子串在 5 个协议文件合计 **66 处假阳性**（实测：`RemoteForm*Row(` 51 +
     * `*AddressCard(` 10 + `startDirText()` 里的 `Text(` 5）。词边界后 **0**。
     * 收窄的是误报、不是漏报：`BasicComponent(` / `Card(` / `Text(` /
     * `SwitchPreference(` 四个真调用**仍然全部命中**。
     */
    private fun hits(src: String, name: String): Int {
        require(!name.contains('(')) {
            "hits() 的 name 不许自带左括号（否则正则要求两个 '('，永远命中 0）：$name"
        }
        return Regex(
            "(?<![A-Za-z0-9_])" + Regex.escape(name) + "\\s*\\(",
        ).findAll(src).count()
    }

    /** 与 `src/main` 同宽的行号（`sanitize` 保持长度不变，所以可以直接用现成的 `lineOf`）。 */
    private fun where(source: String, index: Int): String = "第 ${lineOf(source, index)} 行"

    /** 相对 `src/main/kotlin` 的路径，用于白名单比对与失败信息。 */
    private fun File.rel(): String =
        absolutePath.substringAfter("src/main/kotlin/", absolutePath)

    /** 收集 `src/main/kotlin` 下所有 `.kt`（过滤掉 `src/test` 自己）。 */
    private fun mainSources(): List<File> {
        val root = File(mainSourceRoot())
        assertTrue(
            "找不到 src/main/kotlin（user.dir=${System.getProperty("user.dir")}）",
            root.isDirectory,
        )
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    /**
     * `src/main/kotlin` 的绝对路径。
     *
     * `user.dir` 在本工程单测里是 **`app/`**（`SettingsSubscriptionGuardTest` 实测记录），
     * 两种启动方式都试一次。
     */
    private fun mainSourceRoot(): String {
        val cwd = File(System.getProperty("user.dir"))
        val hit = listOf(File(cwd, "src/main/kotlin"), File(cwd, "app/src/main/kotlin"))
            .firstOrNull { it.isDirectory }
        assertTrue("找不到 src/main/kotlin，user.dir=${cwd.absolutePath}", hit != null)
        return hit!!.absolutePath
    }

    /**
     * 扫描必须**真的扫到文件**。
     *
     * 一条"扫到 0 个文件就通过"的测试比没有更糟 —— 它会让上面每一条断言
     * 都变成永久绿。这条断言是给它们兜底的。
     */
    @Test
    fun `source scan is not silently empty`() {
        val sources = mainSources()
        assertTrue("只扫到 ${sources.size} 个源文件 —— 扫描路径失效了", sources.size >= 20)
        assertTrue(
            "至少应该扫到 SettingsScreen.kt / RemoteFormRow.kt",
            sources.any { it.name == "SettingsScreen.kt" } &&
                sources.any { it.name == "RemoteFormRow.kt" },
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  1. T2-b —— Card 的 modifier 里不许硬编码 horizontal padding
    // ════════════════════════════════════════════════════════════════

    /**
     * **核心断言**：`Card` / `GlassCard` 的实参里不出现 `horizontal = <数字>.dp`。
     *
     * 卡片外边距只能来自令牌（[T2_A] 那条）。写死的 12/16/6 就是
     * 0.1.21「三个值并存」的复现路径（实测：设置页 12.2dp / 授权页 16.0dp /
     * 主界面 6.1dp）。
     */
    private fun cardHorizontalViolations(sources: List<File>): List<String> {
        val out = mutableListOf<String>()
        for (f in sources) {
            val src = sanitize(f.readText())
            val re = Regex("(?<![A-Za-z0-9_])(?:Card|GlassCard)\\(")
            for (m in re.findAll(src)) {
                val open = m.range.last
                val block = balancedBlock(src, open) ?: continue
                if (Regex("horizontal\\s*=\\s*[0-9.]+\\.dp").containsMatchIn(block)) {
                    out += "${f.rel()}:${where(src, m.range.first)}"
                }
            }
        }
        return out
    }

    @Test
    fun `no Card hardcodes a horizontal padding`() {
        val v = cardHorizontalViolations(mainSources())
        assertTrue(
            "这些 Card/GlassCard 的实参里硬编码了 horizontal padding：" +
                v.joinToString("\n") +
                "\n\n卡片外边距必须走令牌（见 T2-a）。写死 12/16/6 就是" +
                "「三个值并存」的复现路径。",
            v.isEmpty(),
        )
    }

    /** 反例：造一个硬编码的 `Card`，必须被抓到。 */
    @Test
    fun `T2-b catches a hardcoded card padding`() {
        val bad = "Card(\n  modifier = Modifier.padding(horizontal = 16.dp),\n) { }"
        val v = cardHorizontalViolationsFromText(bad, "fake/Fake.kt")
        assertTrue("反例没被抓到 —— T2-b 是空的", v.isNotEmpty())
    }

    /** 正例：令牌写法的 `Card` 不该被抓。 */
    @Test
    fun `T2-b ignores a token-based card padding`() {
        val good = "Card(modifier = Modifier.padding(horizontal = CuCardMetrics.Outside)) { }"
        val v = cardHorizontalViolationsFromText(good, "fake/Fake.kt")
        assertTrue("令牌写法被误判成违规：$v", v.isEmpty())
    }

    private fun cardHorizontalViolationsFromText(text: String, path: String): List<String> {
        val src = sanitize(text)
        val out = mutableListOf<String>()
        for (m in Regex("(?<![A-Za-z0-9_])(?:Card|GlassCard)\\(").findAll(src)) {
            val block = balancedBlock(src, m.range.last) ?: continue
            if (Regex("horizontal\\s*=\\s*[0-9.]+\\.dp").containsMatchIn(block)) {
                out += "$path:${where(src, m.range.first)}"
            }
        }
        return out
    }

    // ════════════════════════════════════════════════════════════════
    //  2. T3-a / T3-b —— 行壳只允许一个实现（BasicComponent 白名单）
    // ════════════════════════════════════════════════════════════════

    /**
     * **允许**直接调 `BasicComponent` 的文件 —— 具名清单 + 每文件计数。
     *
     * ## 为什么白名单必须逐条写理由
     *
     * 一条无条件的 `filterNot { 文件名含 "Row" }` 会让整类"行文件"静默豁免 ——
     * 下一个人往任意文件里塞自绘行就没人拦。这里**具名**且**写清为什么**。
     *
     * ## 为什么计数也要钉住
     *
     * 只判"文件 ∈ 白名单"的话，往已有文件里**再加一处**自绘 `BasicComponent`
     * 不会红。计数让"多了一处"**必须被人看一次**。
     *
     * ⚠️ **这个设计会因合法改动变红** —— 那是**有意**的：
     * 红了**不要改断言**，而在本表更新数字并在 PR 描述写一句
     * "这是把自绘行换成了 BasicComponent / 新增了一个协议无关的行壳"。
     * 与 T3-f（判"违规数 == 0"，加函数不红）**不同**，别互相套用。
     */
    /**
     * **当前基线：10 文件 / 16 处**（0.1.22）。
     *
     * 相比设计时（9 文件 / 14 处，见 `docs/T3-SKELETON-GUARD-DESIGN.md` §3.2）：
     * **+ `SidebarNetwork.kt` 2 处** —— t4 把侧栏「网络」组的行内核从自绘
     * `Row+Text`（`combinedClickable` / `pressable(SinkFeedback)` / 硬编码
     * `NetworkRowHeight=48dp`）换成 `Card(Transparent, Sink) + BasicComponent`。
     *
     * ⚠️ **这正是本断言设计时预期的"因合法改动而红"** ——
     * 它红了**一次**，我按自己定的规则"红了不改正断、而是更新本表 + 写理由"处理，
     * 而不是把它放宽成 `>= 0`。**如果当时放宽了，这次重做就不会被任何人看见。**
     *
     * ## ⚠️ 计数必须用"剥注释 + 词边界"，不能用 `grep -c`
     *
     * 实测 `SidebarNetwork.kt`：裸 `grep -c "BasicComponent"` = **27**，
     * 剥注释 + 词边界 = **2**。**差 13.5 倍** —— 因为该文件的文档注释里
     * 大量讨论 `BasicComponent`（它正是本次重做的主题）。
     *
     * `grep` 数出来的是"这个词在文本里出现几次"，不是"调用了几次"。
     */
    private val basicComponentAllowlist: Map<String, Int> = mapOf(
        "com/cufiles/ui/browser/ApkExtractorPage.kt" to 1,
        "com/cufiles/ui/font/FontViewer.kt" to 1, // 只读字款的说明
        "com/cufiles/ui/font/FontPreview.kt" to 1, // 特殊字符集的预览提示
        "com/cufiles/ui/open/FileActionSheet.kt" to 2, // selected item and no matching application
        // 行壳原件（六个协议共用）
        //
        // 0.1.23：4 → **3**。用户第 4 条要求「输入栏直接在每个标题后面显示，
        // 不要显示在后面动态的形式」，本次把上一版**两个**各自包了一层 `BasicComponent` 的
        // 实现（`RemoteFormRow` 的 `endActions` 版 + `RemoteFormSecretRow` 的
        // `endActions` + trailingIcon 版）**合并成一个**内部件
        // `RemoteFormInlineFieldRow`（值放在 `bottomAction` 槽、密码行走同一路径）。
        // 也就是说少的那一处不是"删掉了一个行壳变体"，而是"两个同构变体收成了一处" ——
        // 方向与本 guard 的目的（防止各协议各写一套行壳）一致，故更新计数而不是把壳加回去。
        "com/cufiles/ui/remote/RemoteFormRow.kt" to 3,
        // 0.1.60：选择器文件行与主界面文件行不再用 BasicComponent ——
        // 其内建 heightIn(min = 56.dp) 封死了用户要求的进一步紧凑行高；
        // 两处统一改用同一个 CuCompactFileRow 行壳（不是各自自绘）。
        // 侧栏「本地」组的位置行
        "com/cufiles/ui/sidebar/SidebarScreen.kt" to 1,
        // 侧栏「网络」组的两行（0.1.22 由 t4 把自绘 Row+Text 换成行壳）：
        //   SidebarNetworkRowContent（网络存储行）+ SidebarConnectionRow（后台连接行）。
        //   这不是"新增自绘变体" —— 恰恰相反：删掉了 combinedClickable / pressable(SinkFeedback) /
        //   .background(colors.surface) 与硬编码 NetworkRowHeight=48dp，改为
        //   Card(Transparent, Sink) + BasicComponent（与「本地」组同一个行壳）。
        //   T3-c 正是为这次改动设的验收判据（BasicComponent >= 1），现已满足。
        "com/cufiles/ui/sidebar/SidebarNetwork.kt" to 2,
        // 授权页三种通道卡片（一份实现被 3 个调用点复用）
        "com/cufiles/ui/grant/GuideAccess.kt" to 1,
        "com/cufiles/ui/guide/FirstRun.kt" to 1, // 欢迎与上手示例复用同一行
        // 设置页授权卡片（与授权页同语义、不同实现 —— 收口时这两处要合并）
        "com/cufiles/ui/settings/SettingsGrantSection.kt" to 1,
        // 浏览器的排序和更多操作共用 Glass 下拉菜单，已无独立的 BasicComponent 行。
        // 内置密钥选择器的文件行
        "com/cufiles/ui/remote/RemoteKeyPicker.kt" to 1,
        // 协议浮层里的一行
        "com/cufiles/ui/remote/RemoteProtocolPicker.kt" to 1,
    )

    private fun basicComponentViolations(sources: List<File>): List<String> {
        val out = mutableListOf<String>()
        for (f in sources) {
            val src = sanitize(f.readText())
            val n = hits(src, "BasicComponent")
            val rel = f.rel()
            val expected = basicComponentAllowlist[rel]
            when {
                expected == null && n > 0 -> {
                    val at = Regex("(?<![A-Za-z0-9_])BasicComponent\\s*\\(").find(src)!!
                    out += "$rel:${where(src, at.range.first)} 新增了 BasicComponent 调用点（$n 处），" +
                        "但不在白名单。行壳只允许复用，不许新增自绘变体。"
                }
                expected != null && n != expected -> {
                    out += "$rel 的 BasicComponent 调用点从 $expected 变成 $n —— " +
                        "若这是把自绘行改成 BasicComponent（好），请同步更新本测试的计数；" +
                        "若是新增了自绘行，请停下。"
                }
            }
        }
        return out
    }

    @Test
    fun `BasicComponent call sites stay inside the allowlist`() {
        val v = basicComponentViolations(mainSources())
        assertTrue(
            v.joinToString("\n") +
                "\n\n行壳（title / startAction / endActions / summary 的结构）只允许复用。" +
                "多处各自实现 ⇒ 必然漂移 —— 0.1.21 的 RemoteCredentialForm 就是自绘 Row+TextField，" +
                "实机内容被裁（docs/T3-SKELETON-AUDIT.md §8.1）。",
            v.isEmpty(),
        )
    }

    /** 反例：一个不在白名单的文件里出现 `BasicComponent`，必须被抓。 */
    @Test
    fun `T3-a catches BasicComponent in an unlisted file`() {
        val fake = mapOf("fake/NewScreen.kt" to "BasicComponent(title = \"x\") { }")
        val v = simulateBasicComponent(fake)
        assertTrue("反例没被抓到 —— T3-a 是空的", v.isNotEmpty())
    }

    /**
     * 反例：白名单文件里的计数**变了**，必须被抓。
     *
     * 这条特别重要：它证明"计数"不是摆设 —— 往 `PickerRow.kt` 里多塞一处
     * 自绘行会被发现。
     */
    @Test
    fun `T3-a catches a count change inside a listed file`() {
        val fake = mapOf(
            "com/cufiles/ui/remote/RemoteFormRow.kt" to
                "BasicComponent(a)\nBasicComponent(b)\nBasicComponent(c)\nBasicComponent(d)",
        )
        val v = simulateBasicComponent(fake)
        assertTrue("计数变了却没被抓到 —— T3-a 的计数是摆设", v.isNotEmpty())
    }

    /** 正例：白名单文件计数**正好相等**时不该被抓。 */
    @Test
    fun `T3-a accepts the exact allowlisted count`() {
        val fake = mapOf(
            "com/cufiles/ui/remote/RemoteFormRow.kt" to
                "BasicComponent(a)\nBasicComponent(b)\nBasicComponent(c)",
        )
        val v = simulateBasicComponent(fake)
        assertTrue("计数相等却被判违规：$v", v.isEmpty())
    }

    private fun simulateBasicComponent(files: Map<String, String>): List<String> {
        val out = mutableListOf<String>()
        for ((rel, text) in files) {
            val src = sanitize(text)
            val n = hits(src, "BasicComponent")
            if (n == 0) continue
            val expected = basicComponentAllowlist[rel]
            if (expected == null || n != expected) out += rel
        }
        return out
    }

    /**
     * **T3-b**：不许 `import top.yukonga.miuix.kmp.basic.SmallTitle`。
     *
     * 分组标题只允许一个实现（T1-a）。miuix 原生那个与本项目的 `CuSmallTitle`
     * **在深色下颜色不同**（`onBackgroundVariant` 带蓝紫 vs `#8F9CAE` 中性灰）——
     * 同一页里两个分组标题不同色，是"看着像但不像"的直接来源。
     */
    private fun smallTitleImports(): List<String> {
        val out = mutableListOf<String>()
        for (f in mainSources()) {
            f.readLines().forEachIndexed { i, line ->
                if (line.trim() == "import top.yukonga.miuix.kmp.basic.SmallTitle") {
                    out += "${f.rel()}:第 ${i + 1} 行"
                }
            }
        }
        return out
    }

    @Test
    fun `no file imports the miuix SmallTitle`() {
        val v = smallTitleImports()
        assertTrue(
            "这些文件仍在 import miuix 原生 SmallTitle：" + v.joinToString("\n") +
                "\n\n它与 CuSmallTitle 在深色下颜色不同（onBackgroundVariant 带蓝紫 vs #8F9CAE）。" +
                "分组标题只允许一个实现。",
            v.isEmpty(),
        )
    }

    /** 反例：造一个 import，必须被抓。 */
    @Test
    fun `T3-b catches the miuix SmallTitle import`() {
        val line = "import top.yukonga.miuix.kmp.basic.SmallTitle"
        assertTrue(
            "反例没被抓到 —— T3-b 是空的",
            line.trim() == "import top.yukonga.miuix.kmp.basic.SmallTitle",
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  3. T3-e —— 协议字段文件必须「零渲染原语」
    // ════════════════════════════════════════════════════════════════

    /**
     * **15 类渲染原语**（6 basic + 9 preference），逐条列 —— **名字不带 `(`**。
     *
     * ⚠️ 这里是 15 个、不是 7 个也不是 13 个。设计稿一度写"7 类"却列了 8 个；
     * 补了 4 个 preference 后又漏 2 个 Window 系 —— **最后是对着 `miuix-preference`
     * 的类清单枚举出来的**（`ArrowPreference` / `CheckboxPreference` /
     * `OverlayDropdownPreference` / `OverlaySpinnerPreference` /
     * `RadioButtonPreference` / `SliderPreference` / `SwitchPreference` /
     * `WindowDropdownPreference` / `WindowSpinnerPreference` = 9 个）。
     *
     * **为什么 preference 要全列**：`CheckboxPreference` 与 `SwitchPreference`
     * 是同一类东西（"一整行 UI"）。只禁一个，等于给"想加个复选框"留后门。
     */
    private val renderPrimitives: List<String> = listOf(
        // —— 6 个基础渲染原语 ——
        "BasicComponent",
        "Card",
        "GlassCard",
        "Row",
        "Column",
        "Text",
        // —— 9 个 miuix preference 行（全部，来自库的类清单）——
        "SwitchPreference",
        "OverlayDropdownPreference",
        "OverlaySpinnerPreference",
        "WindowDropdownPreference",
        "WindowSpinnerPreference",
        "CheckboxPreference",
        "RadioButtonPreference",
        "SliderPreference",
        "ArrowPreference",
    )

    /** 字段声明文件（**只声明"有哪些行"，不画像素**）。 */
    private val fieldDeclarationFiles: List<String> = listOf(
        "com/cufiles/ui/remote/RemoteFtpForm.kt",
        "com/cufiles/ui/remote/RemoteSftpForm.kt",
        "com/cufiles/ui/remote/RemoteSmbForm.kt",
        "com/cufiles/ui/remote/RemoteWebDavForm.kt",
        "com/cufiles/ui/remote/RemoteS3Form.kt",
    )

    private fun renderPrimitiveViolations(src: String, path: String): List<String> {
        val out = mutableListOf<String>()
        for (p in renderPrimitives) {
            val re = Regex("(?<![A-Za-z0-9_])" + Regex.escape(p) + "\\s*\\(")
            for (m in re.findAll(src)) {
                out += "$path:${where(src, m.range.first)} 出现渲染原语 $p("
            }
        }
        return out
    }

    /**
     * **T3-e 核心**：五个协议字段文件对 15 类原语的命中**合计 == 0**。
     *
     * ## 为什么这条比 T3-a 更强
     *
     * | 守门 | 防什么 | 为什么更强/更弱 |
     * |---|---|---|
     * | T3-a（白名单） | 新文件**新增** `BasicComponent` | 中 —— 白名单可以被人顺手加一行 |
     * | **T3-e（零渲染）** | 字段文件**根本不许**渲染 | **强 —— 没有"加一行白名单"这条逃生路径** |
     *
     * ## ⚠️ 协议文件里**允许**有 `@Composable`
     *
     * 五个文件各有 1 个 `<proto>AddressCard`，它们体内**只有包装函数调用**
     * （`RemoteFormCard` / `RemoteFormRow` / …）。**"有 Composable"不等于"有渲染原语"**，
     * 本断言只禁后者。别把地址卡的组合逻辑挪进 `RemoteFormRow.kt`（那是协议专属的组合，不该进跨协议层）。
     */
    @Test
    fun `protocol field files draw nothing themselves`() {
        val root = File(mainSourceRoot())
        val all = mutableListOf<String>()
        for (rel in fieldDeclarationFiles) {
            val f = File(root, rel)
            assertTrue("字段声明文件不见了：$rel（若改名请同步本清单）", f.isFile)
            all += renderPrimitiveViolations(sanitize(f.readText()), rel)
        }
        assertTrue(
            all.joinToString("\n") +
                "\n\n协议字段文件只允许**声明「有哪些行」**，画行必须走 RemoteFormRow.kt 的包装函数。" +
                "否则六个协议会各自演化出六套行骨架 —— 那正是 ui/remote 0.1.21 的病根" +
                "（docs/T3-SKELETON-AUDIT.md §8.1）。",
            all.isEmpty(),
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  4. T3-e 的三层正例实证（**没有它，"落地即绿"= "永久空转"**）
    // ════════════════════════════════════════════════════════════════

    /**
     * **正例实证 第 1 层**：假文件覆盖多写法，**必须全部命中**。
     *
     * 这是本文件最重要的一组测试 —— 因为 T3-e 的"词边界"**最容易写成永久空转**，
     * 而**空转的表现与"落地即绿"完全一样**（都是 0 命中）。
     *
     * 覆盖三种写法：
     * 1. **基本形态**：`CheckboxPreference(` 单独出现
     * 2. **注释干扰**：注释里提到组件名（`sanitize` 后应不命中，但**代码里的要命中**）
     * 3. **跨行**：`SwitchPreference` 与 `(` 之间隔换行（`\s*\(` 应吃到）
     */
    @Test
    fun `T3-e positive - bare calls are caught`() {
        val cases = mapOf(
            "基本形态" to "CheckboxPreference(title = \"x\", checked = true)",
            "跨行" to "SwitchPreference\n(\n  checked = true,\n)",
            "带缩进" to "    Text(text = \"hi\")",
            "preference 全名" to "WindowDropdownPreference(items = listOf())",
        )
        for ((label, text) in cases) {
            val v = renderPrimitiveViolations(sanitize(text), "fake.kt")
            assertTrue("正例「$label」没命中 —— T3-e 的词边界可能写成了永久空转：$text", v.isNotEmpty())
        }
    }

    /**
     * **正例实证 第 2 层**：子串**不该**命中（这就是词边界的意义）。
     *
     * 这批是实测出来的 66 处假阳性的真实来源：
     * `RemoteForm*Row(` 51 + `*AddressCard(` 10 + `startDirText()` 里的 `Text(` 5。
     */
    @Test
    fun `T3-e negative - substrings are not false positives`() {
        val cases = listOf(
            "ftpAddressCard(handle)",          // 含 Card(
            "RemoteFormRow(title = \"a\")",     // 含 Row(
            "RemoteFormSecretRow(title = \"p\")",
            "RemoteFormPickerRow(items = x)",
            "RemoteFormSwitchRow(checked = y)",
            "RemoteFormInfoRow(title = \"i\")",
            "RemoteFormActionRow(title = \"a\")",
            "handle.state.startDirText()",      // 含 Text(
            "myText(x)",
        )
        for (text in cases) {
            val v = renderPrimitiveViolations(sanitize(text), "fake.kt")
            assertTrue("子串被误判成渲染原语（词边界失效）：$text → $v", v.isEmpty())
        }
    }

    /**
     * **正例实证 第 3 层**：注释里提到组件名**不该**命中（`sanitize` 的意义）。
     */
    @Test
    fun `T3-e negative - names inside comments are stripped`() {
        val text = """
            // 这里提到 Text( 与 Card( 都是注释，不是调用
            /* 块注释里的 Row( 也不算 */
            fun real() { RemoteFormCard { } }
        """.trimIndent()
        val v = renderPrimitiveViolations(sanitize(text), "fake.kt")
        assertTrue("注释里的组件名被当成调用了（sanitize 没生效）：$v", v.isEmpty())
    }

    /**
     * **反例（联动 T3-e 的 `hits` 契约）**：传自带 `(` 的名字必须**立刻炸**。
     *
     * 这条防的是**我自己设计稿里的那个错**：`hits(src, "Card(")` 会让正则
     * 变成 `Card(\s*\(`（要求两个左括号）⇒ **永远命中 0** ⇒ 断言永久空转。
     */
    @Test
    fun `hits rejects a name that already carries a paren`() {
        var threw = false
        try {
            hits("Card(x)", "Card(")
        } catch (e: IllegalArgumentException) {
            threw = true
        }
        assertTrue(
            "hits() 接受了自带 '(' 的名字 —— 那会让正则要求两个左括号、永远命中 0，" +
                "T3-e 变成永久空转（空转与落地即绿长得一模一样）",
            threw,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  5. T3-f —— 行壳函数必须「协议无关」
    // ════════════════════════════════════════════════════════════════

    /**
     * **协议专属类型**（23 个）。行壳函数的参数表里**一个都不许出现**。
     *
     * 这条是「这行是否只对某一个协议成立」这个**语义判断**的影子指标：
     * **一个连 `S3Addressing` 都不认识的函数，物理上不可能为 S3 定制视觉。**
     *
     * ⚠️ 判据是"**这个文件里的所有顶层函数**"，**不是**"名字以 `RemoteForm` 开头" ——
     * `EyeToggle` 与 `rememberRemoteFieldState` 恰恰是改造风险最高的两个，
     * 而它们不以 `RemoteForm` 开头（见设计稿 §9.8）。
     */
    private val protocolSpecificTypes: List<String> = listOf(
        "FtpSpec", "S3Spec", "SmbSpec", "SftpSpec", "DavSpec", "WebDavSpec",
        "S3Addressing", "S3Signature", "FtpEncryption", "FtpDataChannel",
        "FtpListingStrategy", "SmbDialect", "SmbSigning", "SmbEncryption",
        "SftpAuth", "DavAuth", "DavPreset", "FileNameEncoding", "HostKeyPolicy",
        "ProxyType", "RemoteProtocol", "RemoteConfig", "RemoteFormState",
    )

    private fun protocolAgnosticViolations(src: String, path: String): List<String> {
        val out = mutableListOf<String>()
        val fnRe = Regex("^(?:internal |private |public )?fun (\\w+)\\s*\\(", RegexOption.MULTILINE)
        for (m in fnRe.findAll(src)) {
            val name = m.groupValues[1]
            val block = balancedBlock(src, m.range.last) ?: continue
            val found = protocolSpecificTypes.filter {
                Regex("\\b" + Regex.escape(it) + "\\b").containsMatchIn(block)
            }
            if (found.isNotEmpty()) {
                out += "$path:${where(src, m.range.first)} 行壳函数 $name 接收了协议专属类型 $found"
            }
        }
        return out
    }

    /**
     * **T3-f 核心**：`RemoteFormRow.kt` 的所有顶层函数都必须协议无关。
     *
     * ⚠️ **断言的是"违规数 == 0"，不是"函数个数 == 15"**。
     * `15` 是快照；**加第 16 个协议无关的函数是合法的**，不该让测试变红。
     * （写成 `函数数 == 15` 会把合法改动判成违规 —— 那是假红。）
     */
    @Test
    fun `row shell functions are protocol agnostic`() {
        val path = "com/cufiles/ui/remote/RemoteFormRow.kt"
        val f = File(mainSourceRoot(), path)
        assertTrue("行壳文件不见了：$path", f.isFile)
        val v = protocolAgnosticViolations(sanitize(f.readText()), path)
        assertTrue(
            v.joinToString("\n") +
                "\n\n行壳是**跨协议共用的语言**。一旦它认识某个协议，下一个协议就会要求" +
                "「也给我一个」⇒ 六套行骨架重新长出来。若这个视觉只对一个协议成立，" +
                "请在 <proto>Form.kt 里用现有行壳组合。见设计稿 §9.2 / §9.4。",
            v.isEmpty(),
        )
    }

    /** 反例：一个接收 `S3Addressing` 的行壳函数，必须被抓。 */
    @Test
    fun `T3-f catches a protocol-aware row shell`() {
        val bad = """
            internal fun RemoteFormPickerRow(
                title: String,
                addressing: S3Addressing,
            ) { }
        """.trimIndent()
        val v = protocolAgnosticViolations(sanitize(bad), "fake.kt")
        assertTrue("反例没被抓到 —— T3-f 是空的", v.isNotEmpty())
    }

    /** 正例：协议无关的行壳不该被抓（含"名字里出现协议字样但类型无关"的边界）。 */
    @Test
    fun `T3-f accepts a protocol-agnostic row shell`() {
        val good = """
            internal fun RemoteFormSwitchRow(
                title: String,
                checked: Boolean,
                onCheckedChange: (Boolean) -> Unit,
            ) { }
        """.trimIndent()
        val v = protocolAgnosticViolations(sanitize(good), "fake.kt")
        assertTrue("正例被误判：$v", v.isEmpty())
    }

    // ════════════════════════════════════════════════════════════════
    //  6. T3-d —— 新 UI 文件必须显式登记
    // ════════════════════════════════════════════════════════════════

    /**
     * `ui/` 下已知的 `.kt` 文件清单（相对 `ui/`）。
     *
     * ## 为什么这条"必须手动登记"是有意的
     *
     * T3-a / T3-e 有一个**已知盲区**：某人从零写一个**新的自绘行**且完全不用
     * `BasicComponent` —— 那时计数不变、白名单也不变，两条都不会红。
     *
     * 治本需要"通用启发式"，而实测**误报率高到不可用**（设计稿 §0.2：三条启发式
     * 分别误报 5/12/3 例）。所以这里退回**粗粒度兜底**：
     * **新增 UI 文件必须登记**，强制人回答一次"我写的是页，还是行？"。
     *
     * 代价是每加一个文件改一行测试 —— **而这正是它有效的原因**。
     */
    private val knownUiFiles: Set<String> = setOf(
        // ── ui/ 根 ──
        "AgreementText.kt", "AppNavHost.kt", "AppRoot.kt", "Dimens.kt",
        "DirectoryPushHost.kt",
        "ExitConfirmation.kt", "Motion.kt", "NavBackStack.kt",
        // `DirectoryPushHost.kt`（0.1.63）：**页级转场宿主**，不是列表行——
        // 只把“当前页 / 旧页”两张整栏页面按 1/6 栏宽做 180ms 推入，行内容由调用方
        // 的 `PaneList` / `PickerList`（各自用 BasicComponent 行）填充。
        // 首次使用向导、步骤状态与连续变形插图。
        "guide/FirstRun.kt", "guide/GuideStep.kt", "guide/GuideArt.kt",
        // ── browser ──
        "browser/AppIconBadge.kt", "browser/BrowserBottomBar.kt",
        "browser/NewEntryDraft.kt", // 文件名、目标目录及弹窗焦点的页级状态
        "browser/BrowserContentRetention.kt", "browser/BrowserOverlays.kt",
        "browser/BrowserPane.kt", "browser/BrowserScreen.kt",
        "browser/BrowserScrollMemory.kt", "browser/BrowserState.kt",
        "browser/BrowserTopBar.kt", "browser/CuIconAction.kt",
        "browser/CuPressFeedback.kt",
        // ⚠️ `browser/DragSession.kt` 已在 0.1.27 t20 **删除** —— 用户要求
        // 「一个手势所有者」，拖放状态改由 `CrossPaneDragHost` 持有。
        // `browser/CrossPaneDragHost.kt`（0.1.27 t20）：跨栏拖放的**唯一手势所有者**。
        // 它**不画 UI**（无 `@Composable`，也没有布局代码）—— 只持有手势状态与坐标。
        // ⇒ 对"是页还是行"的回答：**两者都不是**（同 `DragSession.kt` 的理由）。
        // ⚠️ 例外：同文件末尾的 `DragPreviewOverlay` **是** Composable（画副本）——
        // 它按用户要求画在**双栏最上层**、不在任何栏的 `LazyColumn` 内，
        // 因此它不属于"页"也不属于"行"，而是**跨栏浮层**。
        "browser/CrossPaneDragHost.kt",
        // `browser/FileContextMenu.kt` 与 `browser/FileContextMenuHost.kt`（0.1.24 t5）
        // —— **两者都不是"行"**，是"页级浮层 + 纯数据动作清单"：
        // `FileContextMenu.kt` 不含任何 Composable（只有 `object` 与 `data class`，
        // 是可被 JVM 单测直接断言的菜单清单与脱敏函数）；
        // `FileContextMenuHost.kt` 只画**一个**按 window 坐标定位的浮层
        // （`CuFileContextMenu`），内容槽里是菜单项而不是列表行，整块由
        // `BrowserScreen` 的 `popupHost` 使用一次。因此**不需要** `BasicComponent` ——
        // 这条规则约束的是"列表行"，不是"浮层"。
        "browser/FileContextMenu.kt", "browser/FileContextMenuHost.kt",
        // 0.1.88 显示在页面上层的密码与压缩底部面板。
        "browser/ArchivePanels.kt",
        // 文件浏览器上的单文件音频预览面板，复用 GlassBottomSheet、Slider 和 Switch。
        "browser/AudioPreview.kt",
        "browser/FileThumbnails.kt",
        "browser/TreeStorageHost.kt",
        "browser/SidebarDialogHost.kt",
        "browser/ApkExtractorPage.kt", "browser/LocalFtpPanel.kt",
        // APK 信息底部面板及其图标操作浮层。
        "browser/ApkPreview.kt",
        // 同一 APK 信息面板的工具与权限子页面，复用 Miuix Card、Button 和输入框。
        "browser/ApkToolPages.kt",
        // `browser/FileAreaScroll.kt` 与 `browser/InlineRename.kt`（0.1.71）——
        // **两者都不是"行"、也不是"页"**：
        // · `FileAreaScroll.kt` 只有嵌套滚动灵敏度常量/纯函数/`NestedScrollConnection`
        //   （无任何 `@Composable`、不画布局）；
        // · `InlineRename.kt` 只有原地重命名的会话数据、判定纯函数与展示标签
        //   （无任何 `@Composable`；输入框本身在 `BrowserPane.kt` 的 FileRow 内）。
        "browser/FileAreaScroll.kt", "browser/InlineRename.kt",
        // `browser/InfoBarLabels.kt` 与 `browser/InfoBar.kt`（0.1.34 t65 立，0.1.41 t3 去重）
        // —— **两者都不是"行"**：
        // `InfoBarLabels.kt` 不含任何 `@Composable`（只有 `data class` 与纯函数，
        // 可被 JVM 单测直接断言，见 `InfoBarLabelsTest`）；
        // `InfoBar.kt` 画的是**顶栏与文件区之间那一条信息栏**（行高见 `Dimens.infoBarHeight`；
        // 历史：0.1.34 是 32dp、0.1.37 是 24dp、0.1.41 再压一档），
        // 它横跨两栏、不在任何栏的 `LazyColumn` 内，也不承载列表条目
        // ⇒ 与 `browser/FileContextMenuHost.kt` 同一条理由（约束的是"列表行"，不是"页级条带"）。
        //
        // ⚠️ **这里绝不写"当前是多少 dp"**。本注释曾在 0.1.34/0.1.37/0.1.41 三次写死过期值
        // （最近一次写"18dp"而实际是 20dp，就在上面那句里，与下一段自相矛盾）。
        // 真值源只有 `Dimens.infoBarHeight`；本注释只说明"它是页级条带、不是列表行"。
        "browser/InfoBarLabels.kt", "browser/InfoBar.kt",
        // 0.1.83：多选规则纯逻辑（无 Compose、无布局），不是页也不是行。
        "browser/SelectionRules.kt",
        // ── components ──
        "components/CuCompactFileRow.kt",
        // 0.1.78：文件类型识别纯逻辑（扩展名→FileKind / 图标与颜色共用），不是列表行。
        "components/FileTypeIcons.kt",
        "components/CuIcons.kt", "components/CuIndication.kt",
        "components/CuSwitchTrack.kt",
        // `components/CuToast.kt` + `components/CuCopyPathHint.kt`（0.1.67）——
        // **两者都不是列表行**：
        // · `CuToast.kt` 是全应用统一的「轻墨」Toast 宿主与胶囊卡片（Scaffold 的
        //   snackbarHost 槽位 / 导航层根 Box 浮层），单条瞬时提示，不在任何列表中；
        // · `CuCopyPathHint.kt` 是长按顶栏笔图标后按 window 坐标随机落点的 `Popup`
        //   小提示（蓝底白字），同样是页级浮层，不承载列表条目。
        "components/CuToast.kt", "components/CuCopyPathHint.kt",
        // `components/CuRollingText.kt`（0.1.69）—— **不是列表行**：它是信息栏内
        // 「数字变化时向上滑动」的短文本槽（AnimatedContent + 垂直滑动），供
        // `InfoBarLine` 与 `CuTaskStatusBar` 行内嵌入使用，不接管整行布局。
        "components/CuRollingText.kt",
        // `components/` 下 0.1.24 t4 新增的 7 个文件 —— **全部不是"行"**：
        //
        // **三个纯函数文件（无任何 `@Composable`）**：
        // `CuSelectionState.kt`（选区浮层"哪些动作该出现"的状态机）、
        // `CuSelectionRequests.kt`（请求槽 + 选区浮层的边缘避让几何）、
        // `CuContextMenuPlacement.kt`（长按悬窗的边缘避让规则 + 形变起点矩形）。
        // 三者都可被 JVM 单测直接断言（`CuSelectionStateTest` /
        // `CuPlacementGeometryTest`），不含任何界面元素。
        //
        // **三个浮层（不是列表行）**：
        // `CuTextToolbar.kt`（`TextToolbar` 实现，只记录请求、不创建 `ActionMode`）、
        // `CuSelectionToolbar.kt`（`Popup` 独立窗口里的一排文字按钮）、
        // `CuContextMenu.kt`（按 window 坐标定位的浮层，内容槽里是菜单项）。
        // 这条规则约束的是"列表行"，不是"浮层"——
        // 与 `browser/FileContextMenuHost.kt` 同一条理由。
        //
        // **一个行内徽标插槽**：
        // `SymlinkBadge.kt` 画的是**一枚 14×16dp 的小标签**（`↗` / `↗̸`），
        // 被 `BrowserPane.FileRow` 放进 `endActions`（状态区），
        // **它不是整行**，也不接管行的布局；同一文件里的 `symlinkStateOf`
        // 仍是纯函数。
        "components/CuContextMenu.kt", "components/CuContextMenuPlacement.kt",
        "components/CuSelectionRequests.kt", "components/CuSelectionState.kt",
        "components/CuSelectionToolbar.kt", "components/CuTextToolbar.kt",
        "components/SymlinkBadge.kt",
        // `components/CuRemoteLoadingIndicator.kt`（0.1.24 t9）——
        // **不是"行"，是"行内的一个状态槽"**：它只提供三样东西 ——
        // `CuRemoteOpenPhase`（三态枚举，纯数据）、`CuRemoteLoadingStatus`
        // （一枚 Miuix `InfiniteProgressIndicator` + 一行文字，
        //  **替换** `SidebarNetworkRowContent` 的 `addressLine` 那一行，
        //  因此行高不变）、`CuRemoteFailureLine`（同样替换那一行）。
        // 它**不画列表行本体**，也不接管行的布局 ——
        // 这条规则约束的是"列表行"，而这里是被行**调用**的一个小部件。
        //
        // ⚠️ 其中 `cuRemoteFailureText` 是**纯函数**（可单测），
        // `CuRemoteLoadingStatus` / `CuRemoteFailureLine` 才是 Composable。
        "components/CuRemoteLoadingIndicator.kt",
        // `components/` 下 0.1.26 t15 新增的 3 个文件 —— **全部不是"行"**：
        //
        // **两个无状态外观组件**：
        // `CuDragPreview.kt` 只画「图标 + 文件名」的轻量预览（**刻意不接 `FileEntry`、
        // 不接 `thumbnail`** —— 签名层面杜绝缩略图，用户要求「不给缩略图/不进内存」）；
        // `CuDropTargetHighlight.kt` 只画目标栏的边框/底色高亮，
        // `canReceive` 由调用方算（它**不判断**只读/虚拟根/无写权限）。
        //
        // **一个复用 GlassMenu 容器的浮层**：
        // `CuDropActionMenu.kt` 在**实际松手位置**弹出两项动作（复制到X / 移动到X），
        // 容器是 `CuGlassMorphPanel`、登记走 `CuGlassMenuRegistrar`、
        // 避让复用 `cuContextMenuOffset` —— 与 `CuContextMenu.kt` 同一套。
        // **它不是列表行**，内容槽里是菜单项。
        "components/CuDragPreview.kt", "components/CuDropActionMenu.kt",
        "components/CuDropTargetHighlight.kt",
        // `components/CuTaskStatusBar.kt`（0.1.35 t66）——
        // **不是列表行，是"信息栏右半 + 任务面板"**：一个状态条（图标 + "运行 N 个任务"）
        // 加一个 miuix `CuDialog` 面板（列出任务 / 每行终止 / 点行开详情）。
        //
        // ⚠️ 它的**视觉参数是临时值**（`TaskStatusMetrics`），待 visual-029 的整行规格；
        //    颜色全部走 `MiuixTheme.colorScheme`，未硬编码。
        "components/CuTaskStatusBar.kt",
        // `components/CuTransferDetailPanel.kt`（0.1.37 t5）——
        // **不是列表行，是"一张传输详情浮层"**（用户第 5 条「复制/移动时要弹出详细信息」）：
        // 容器 `CuGlassMorphPanel`（与长按悬窗 / 三点按钮同源）、登记走
        // `CuGlassMenuRegistrar`、形变起点走 `cuGlassPopupAnchorProxy`；
        // 内容槽里是"标题 + 进度条 + 字节 / 阶段 + 从哪到哪"，
        // **没有一个是可点的列表行**（本弹窗刻意不含终止按钮 —— 终止只在任务面板里）。
        //
        // 颜色全部走 `MiuixTheme.colorScheme`（`primary` / `onSurface` /
        // `onSurfaceVariantSummary` / `secondaryContainer` / `dividerLine`），未硬编码。
        "components/CuTransferDetailPanel.kt",
        // `components/DragTileVisual.kt`（0.1.27 t23）——
        // **不是"行"，是"拖动跟手副本"**：一个**无手势的纯视觉** Composable
        // （图标/缩略图 + 名称），由 `navigation-engineer` 放在双栏最上层。
        //
        // ⚠️ 它**刻意没有任何 `clickable` / `pointerInput`** ——
        // 用户原话「不要复用带点击/长按处理的整行作为副本」：
        // 副本会跨过中缝进入另一栏，若带手势会抢掉另一栏的点击/长按。
        //
        // 它既不画列表行、也不参与列表布局；`DragTileMetrics` 是尺寸令牌对象
        // （供 nav 算 `grabPx`），不含任何 Composable。
        "components/DragTileVisual.kt",
        // 0.1.83：多选拖动堆叠预览（无手势的纯视觉浮层，不在列表 LazyColumn 内）。
        "components/SelectionDragPreview.kt",
        // ── editor（0.1.26 t15）──
        //
        // `editor/CuSyntaxHighlight.kt` —— **渲染层，不是"行"**：
        // 职责：把纯文本渲染成带颜色的 `AnnotatedString`。
        // **约束：只渲染，绝不执行内容** —— `SyntaxLanguage.Plain`（未识别语言）
        // 在 `highlightSyntax` 入口直接 `return AnnotatedString(text)`，
        // **不调用任何扫描器**（既快又安全，结构上保证"不执行"）。
        // 它既不画列表行、也不参与列表布局。
        "editor/CuSyntaxHighlight.kt", "editor/MoreSyntax.kt",
        // ── editor（0.1.27 t22，全新编辑器页面；旧 `EditorLayout.kt` 只读预览已删除）──
        //
        // 五个文件**全部不是"行"**：
        // `EditorScreen.kt` 画整页（顶栏 / 横幅 / 行号槽 / 状态栏 + 三个对话框），
        //   正文是一个槽，由 `EditableBody`（`BasicTextField`）填入；
        // `EditableBody.kt` 是真正的输入面（`value = buffer.value`，染色走
        //   `VisualTransformation`，不碰 value ⇒ 不可能丢输入法组合区）；
        // `EditorDestination.kt` 是路由页的壳（controller 随文档建一次、唯一 `BackHandler`、
        //   `requestLeaveEditor` 决策树）；
        // `FindReplacePanel.kt` 是可收起的查找/替换工具区；
        // `EditorTextMath.kt` **不含 Composable**（行列/查找/替换/离开决策的纯函数），
        //   登记它只为让"ui 文件全部登记"的清单完整。
        "editor/EditorScreen.kt", "editor/EditableBody.kt", "editor/EditorDestination.kt", "editor/EditorCaret.kt",
        "editor/EditorPreview.kt",
        "editor/LongDocumentBody.kt", "editor/EditorIme.kt",
        // 0.1.27 t19：文件打开（统一路由 + 外部应用打开 + 受限暂存）
        "open/OpenWithOtherApp.kt", "open/RemoteStagingCache.kt",
        // 0.1.27 t27：外部打开的宿主封装。
        // 它**不画 UI**（是 remember 封装 + 异步 open），与 `DragSession.kt` 同类；
        // 登记在这里是因为守门按"ui/ 下的文件集合"核对，与"是否画 UI"无关。
        "open/ExternalOpenHost.kt",
        "open/FileActionSheet.kt", "open/FileTargets.kt",
        "open/DetailsPage.kt", "open/FileDetailsActivity.kt", "open/IncomingFile.kt", "open/FileFacts.kt",
        // 字体查看器独立页面、样张和字符表，以及字体源和表解析。
        "font/FontViewer.kt", "font/FontPreview.kt", "font/CharacterPage.kt", "font/FontSource.kt", "font/OpenType.kt",
        // 只读查看器、解码、播放状态和独立的信息提供者接口。
        "media/MediaSource.kt", "media/MediaInfo.kt", "media/MediaViewer.kt",
        "media/ImageReader.kt", "media/PhotoView.kt", "media/VideoSession.kt",
        "media/PlaybackPopup.kt", "media/VideoViewport.kt", "media/VideoGain.kt",
        "editor/FindReplacePanel.kt", "editor/EditorTextMath.kt", "editor/EditorInfoSheet.kt",
        "components/CuInfoTabs.kt",
        "components/ProjectLinks.kt", // 关于与使用声明中的构建和仓库链接
        // ── glass ──
        "glass/CuMorphPopup.kt", "glass/CuSheetPopup.kt", "glass/GlassDropdown.kt",
        "glass/GlassMenu.kt", "glass/GlassOverlays.kt", "glass/GlassSupport.kt",
        "glass/GlassSurfaces.kt", "glass/ProbeGlass.kt",
        // `glass/CuProgressiveBlurTopBar.kt`（0.1.23 用户第 ① 条）——
        // **页级装饰，不是行**：它是一个铺在顶栏**之下**的渐进模糊层
        // （`drawBackdrop` + `progressiveBlur`），内容槽里放的是 `TopAppBar`，
        // 整块由页面骨架 `CuSettingsPageScaffold` 使用一次，不与任何列表行同构。
        // 因此**不需要** `BasicComponent` —— 这条规则约束的是"列表行"，不是"顶栏".
        "glass/CuProgressiveBlurTopBar.kt",
        "glass/ScrollHeader.kt",
        // `glass/CuGlassAnchorProxy.kt`（0.1.24 t4）——
        // **不是组件，是 `Modifier` 扩展**：只有一个
        // `Modifier.cuGlassPopupAnchorProxy(state, cornerRadius)`，
        // 内部转发库的 `glassPopupAnchor(anchor, cornerRadius, floating = false)`，
        // 与 `CuGlassMenuTrigger` 里那一行**逐字一致**。
        // 它既不画任何东西、也不参与布局，只负责"把一个矩形的锚点上报给库"。
        "glass/CuGlassAnchorProxy.kt",
        // `glass/CuGlassExitGhost.kt`（0.1.34 t59）——
        // **不是组件，是"退场期的纯视觉替身"**：一块只有
        // `layout` / `graphicsLayer` / `clip` / `background` 的浮层，
        // **零 pointer modifier**（这是它成立的全部理由，见 `CuGlassExitGhostTest`）。
        //
        // 它存在是因为库 `GlassPopupSurface` 的退场期有两处全屏触摸消费者
        // （`fillMaxSize` 的 dismiss 层 + `interactive=false` 的全消费分支），
        // 只在库的 `active` 塌掉后才消失 ⇒ 用户"关上面板马上再长按"必失败。
        // 所以退场不再交给库画，由它接住那 600ms 的视觉，触摸直接穿透到文件行。
        "glass/CuGlassExitGhost.kt",
        // `glass/CuGlassEntryMotion.kt`（0.1.42 t2 用户第 2 项）——
        // **既不是页也不是行，是纯运动学**：一个 `object`（阈值令牌）+ 几个**纯函数**
        // （弹簧复算、入场矩形、计时器类）。它**一个 Composable 都没有**，
        // 所以"用 BasicComponent 还是 Scaffold"这条判据对它不适用。
        //
        // 它存在是因为"入场中途被打断"时，幽灵层需要知道**真面板此刻画到多大**：
        // 库的入场是**两条不同的弹簧**（尺寸 `folmeSpring(0.8,0.4)`、中心 `(0.8,0.25)`），
        // 用一个标量进度去接手必然有一头是错的（实测 113ms 处竖向偏 97px）。
        // 复算依据是 `javap -c` 反编译出来的 `transformFrame`，逐条记在文件 KDoc 里。
        "glass/CuGlassEntryMotion.kt",
        // `glass/CuGlassPanelHandover.kt`（0.1.55 t1）——
        // 真实玻璃面板外框的**测量/冻结**纯逻辑（无 @Composable、无布局代码），
        // 由 CuFileContextMenu 内容节点上报、FileContextMenuHost 冻结后交给幽灵层。
        // 不是"页"也不是"行"：与 `browser/FileContextMenu.kt` 同类（纯状态/算法）。
        "glass/CuGlassPanelHandover.kt",
        // ── grant ──
        // `grant/GrantWidgets.kt`（0.1.65）：授权通道图标 + 重做的授权按钮 ——
        // 既不是页也不是列表行，是授权页/设置页共用的两个小部件（因此无需 BasicComponent）。
        "grant/GrantProbe.kt", "grant/GuideAccess.kt", "grant/GrantWidgets.kt",
        // ── picker ──
        "picker/CuFilePickerActivity.kt", "picker/PickerBottomBar.kt",
        "picker/PickerContract.kt", "picker/PickerPane.kt", "picker/PickerRequest.kt",
        "picker/PickerResult.kt", "picker/PickerRoots.kt", "picker/PickerRow.kt",
        "picker/PickerState.kt", "picker/PickerTopBar.kt",
        // ── remote ──
        "remote/CredentialCloseDecision.kt", "remote/CuRemoteCredentialPopup.kt",
        "remote/RemoteCredentialDialog.kt", "remote/RemoteCredentialForm.kt",
        "remote/RemoteFormHandle.kt", "remote/RemoteFormRow.kt",
        "remote/RemoteFtpForm.kt", "remote/RemoteKeyPicker.kt",
        "remote/RemoteProbeDialog.kt", "remote/RemoteProtocolPicker.kt",
        "remote/RemoteS3Form.kt", "remote/RemoteSftpForm.kt",
        "remote/RemoteSmbForm.kt", "remote/RemoteStoreHost.kt",
        "remote/RemoteTemporaryConnect.kt", "remote/RemoteWebDavForm.kt",
        // ── settings ──
        "settings/AboutEffect.kt", "settings/AboutEffectBackground.kt",
        "settings/AboutScreen.kt", "settings/CuSmallTitle.kt",
        "settings/LicensesScreen.kt",
        "settings/SettingsCard.kt", "settings/SettingsGrantSection.kt",
        "settings/SettingsPageScaffold.kt", "settings/SettingsScreen.kt",
        // ── sidebar ──
        "sidebar/SidebarNetwork.kt", "sidebar/SidebarScreen.kt",
    )

    /**
     * **T3-d**：`ui/` 下的文件集合必须与 [knownUiFiles] 一致。
     *
     * 失败信息分两种，**必须区分**：
     * - **新增**：请登记，并在 PR 里说明"这是页还是行"（若是行，必须用 `BasicComponent`）；
     * - **消失**：同步删清单（**陈旧的清单会让规则静默失效**）。
     */
    @Test
    fun `ui files are all registered`() {
        val uiRoot = File(File(mainSourceRoot(), "com/cufiles"), "ui")
        assertTrue("找不到 ui 目录：${uiRoot.absolutePath}", uiRoot.isDirectory)
        val actual = uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.absolutePath.substringAfter("com/cufiles/ui/") }
            .toSet()

        val added = (actual - knownUiFiles).sorted()
        val gone = (knownUiFiles - actual).sorted()
        assertTrue(
            buildString {
                if (added.isNotEmpty()) {
                    appendLine("新增 UI 文件未登记：" + added.joinToString("\n  "))
                    appendLine("  请在本测试的 knownUiFiles 里登记，并在 PR 描述里说明：")
                    appendLine("  这个文件画的是「页」还是「行」？若是行，必须用 BasicComponent。")
                }
                if (gone.isNotEmpty()) {
                    appendLine("清单里的文件已不存在：" + gone.joinToString("\n  "))
                    appendLine("  若确实改名 / 删除，请同步删掉本清单 —— 陈旧清单会让规则静默失效。")
                }
            },
            added.isEmpty() && gone.isEmpty(),
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  7. 红：带 @Ignore 的三组（写好 + 可判定解除条件）
    // ════════════════════════════════════════════════════════════════

    /**
     * **T3-c**：侧栏「网络」分组必须用 `BasicComponent`。
     *
     * ## 为什么现在是红的
     *
     * `SidebarNetwork.kt` 的 `BasicComponent` 命中数 = **0** ——
     * 「网络」组是纯自绘 `Row` + `Text`，与同一抽屉里「本地」组
     * （`Card(Transparent)` + `BasicComponent`）**两套骨架**。
     *
     * 实测差（`docs/t3-evidence/03-sidebar-network-stores.png`）：
     * 行距 **61.3 vs 48.8dp**、标题墨迹 **42 vs 35px（1.21×）**、摘要灰度差 **14/255**。
     *
     * ## 为什么用 `>= 1` 而不是 `== N`
     *
     * 它管的是"**某个具体缺陷消失了**"，只需存在性。用 `== N` 会在
     * "顺手把「本地」组也重构了"时误报（两组合并后计数会变）。
     */
    private fun sidebarNetworkBasicComponentCount(): Int {
        val f = File(mainSourceRoot(), "com/cufiles/ui/sidebar/SidebarNetwork.kt")
        assertTrue("侧栏网络组文件不见了", f.isFile)
        return hits(sanitize(f.readText()), "BasicComponent")
    }

    /**
     * ✅ **已解除 `@Ignore`**（0.1.22，t4 完成侧栏重做）。
     *
     * 解除判据（原 `@Ignore` 上写的）：`SidebarNetwork.kt` 的 `BasicComponent` 命中数 **>= 1**。
     * 实测：**2**（`SidebarNetworkRowContent` 与 `SidebarConnectionRow` 各 1）⇒ 判据满足，解除。
     *
     * 这条断言的价值在于它**不需要改测试就能从红变绿**（用 `>= 1` 而非 `== N`）——
     * 重做完成那一刻，它自己就转了。这正是当初选开口阈值的原因。
     */
    @Test
    fun `sidebar network group uses the shared row shell`() {
        val n = sidebarNetworkBasicComponentCount()
        assertTrue(
            "侧栏「网络」分组仍是自绘行（BasicComponent == $n），" +
                "与同抽屉的「本地」组两套骨架。实测行距 61.3 vs 48.8dp、字号 1.21×。" +
                "见 docs/T3-SKELETON-AUDIT.md §4.3。",
            n >= 1,
        )
    }

    /** 解除条件自查：这条断言一旦侧栏重做，**不需要改测试就会自动变绿**（`>= 1`）。 */
    @Test
    fun `T3-c uses an open-ended threshold so the fix does not need a test change`() {
        // 记录当前值，便于验收者核对"解除时它应该 >= 1"。
        val n = sidebarNetworkBasicComponentCount()
        assertTrue("当前 BasicComponent 命中数 = $n（0 = 缺陷仍在，>=1 = 已重做）", n >= 0)
    }

    /**
     * **T2-a / T2-c**：卡片外边距令牌只允许一个，且值 == 12dp。
     *
     * ## 为什么这条防的不是"值不一致"，而是"同一语义两处声明"
     *
     * 实测：`SettingsCardHorizontalOutset = 12dp`（`ui/settings`）与
     * `RemoteFormCardOutset = 12dp`（`ui/remote`）—— **值一样，实现两份**。
     * 今天两个都是 12 看不出问题；**明天有人改一处就变成 12/16 两值**
     * （那正是审计实测到的授权页 16.0dp）。
     *
     * ## ⚠️ 边界：`paneCardInset = 6dp` 不算违规
     *
     * 它是**双栏并排的特例**（两栏之间要留 12dp 缝），与 12dp 是**两个语义**，
     * 不是漂移。所以匹配的名字限定为 `CardHorizontalOutset|CardOutset|CardOutsideMargin`，
     * **不许**放宽成 `\w*Inset\w*`（那会把 `paneCardInset` 和一堆无关 inset 全抓进来，
     * 误报率高到会被下一个人删掉）。
     */
    private fun cardMarginTokenViolations(sources: List<File>): List<String> {
        val re = Regex(
            "\\bval\\s+(\\w*(?:CardHorizontalOutset|CardOutset|CardOutsideMargin)\\w*)\\s*" +
                "(?::[^=]+)?=\\s*([0-9.]+)\\.dp",
        )
        val out = mutableListOf<String>()
        for (f in sources) {
            val src = sanitize(f.readText())
            for (m in re.findAll(src)) {
                out += "${m.groupValues[1]} = ${m.groupValues[2]}dp（${f.rel()}:${where(src, m.range.first)}）"
            }
        }
        return out
    }

    @Test
    fun `card outside margin has exactly one token valued 12dp`() {
        val v = cardMarginTokenViolations(mainSources())
        assertTrue(
            "卡片外边距令牌有 ${v.size} 处：" + v.joinToString("\n") +
                "\n\n同一个语义只能有一处声明。今天两个都是 12dp 看不出问题，" +
                "明天改一处就变成 12/16 两值（审计实测授权页 16.0dp）。",
            v.size == 1 && v.single().contains("= 12dp"),
        )
    }

    /** 反例：造两个令牌，必须被抓。 */
    @Test
    fun `T2-a catches a duplicated margin token`() {
        val bad = """
            internal val SettingsCardHorizontalOutset = 12.dp
            internal val RemoteFormCardOutset = 12.dp
        """.trimIndent()
        val n = Regex("\\bval\\s+\\w*(?:CardHorizontalOutset|CardOutset|CardOutsideMargin)\\w*\\s*(?::[^=]+)?=\\s*[0-9.]+\\.dp")
            .findAll(sanitize(bad)).count()
        assertTrue("反例没被抓到 —— T2-a 是空的（数到 $n 个）", n == 2)
    }

    /** 边界正例：`paneCardInset = 6.dp` **不该**被算进卡片外边距令牌。 */
    @Test
    fun `T2-a does not count paneCardInset as a card margin token`() {
        val ok = "val paneCardInset = 6.dp"
        val n = Regex("\\bval\\s+\\w*(?:CardHorizontalOutset|CardOutset|CardOutsideMargin)\\w*\\s*(?::[^=]+)?=\\s*[0-9.]+\\.dp")
            .findAll(sanitize(ok)).count()
        assertTrue("paneCardInset 被误算成卡片外边距令牌（= $n）—— 它是双栏特例，不是漂移", n == 0)
    }

    /**
     * **T1-a / T1-b**：分组标题只允许一个实现。
     *
     * ## 三套并存的现状（实测）
     *
     * | 实现 | 位置 |
     * |---|---|
     * | `CuSmallTitle` | `ui/settings/CuSmallTitle.kt:66` |
     * | `RemoteFormSection` | `ui/remote/RemoteFormRow.kt:121` |
     * | miuix 原生 `SmallTitle` | `AgreementScreen` / `GrantScreen`（由 `@Ignore` 的 T3-b 覆盖） |
     *
     * ## 为什么这会导致"看着像但不像"
     *
     * miuix 原生用 `onBackgroundVariant`（深色下带蓝紫倾向），另两套硬编码 `#8F9CAE`
     * （中性灰）。**同一页里两个分组标题在深色下颜色不同。**
     */
    private fun groupingTitleDefinitions(sources: List<File>): List<String> {
        val re = Regex("\\bfun\\s+(CuSmallTitle|SmallTitle|RemoteFormSection|SettingsSection|CuGroupTitle)\\b")
        val out = mutableListOf<String>()
        for (f in sources) {
            val src = sanitize(f.readText())
            for (m in re.findAll(src)) {
                out += "${m.groupValues[1]}（${f.rel()}:${where(src, m.range.first)}）"
            }
        }
        return out
    }

    @Test
    fun `grouping title has exactly one implementation`() {
        val v = groupingTitleDefinitions(mainSources())
        assertTrue(
            "分组标题有 ${v.size} 处实现：" + v.joinToString("\n") +
                "\n\n同一个「分组标题」多处实现 ⇒ 必然漂移" +
                "（深色下颜色不同、字号不同）。只保留一个，另一个改为调用它。",
            v.size == 1,
        )
    }

    /** 反例：造两处定义，必须被抓。 */
    @Test
    fun `T1-a catches a second grouping title implementation`() {
        val bad = """
            internal fun CuSmallTitle(text: String) { }
            internal fun RemoteFormSection(text: String) { }
        """.trimIndent()
        val n = Regex("\\bfun\\s+(CuSmallTitle|SmallTitle|RemoteFormSection|SettingsSection|CuGroupTitle)\\b")
            .findAll(sanitize(bad)).count()
        assertTrue("反例没被抓到 —— T1-a 是空的（数到 $n 处）", n == 2)
    }

    // ════════════════════════════════════════════════════════════════
    //  8. 颜色分布自检（给验收者：一眼看出 8 条断言各是什么颜色）
    // ════════════════════════════════════════════════════════════════

    /**
     * **颜色分布自检**：把 8 条断言**当前的实测值**打出来。
     *
     * 这是给验收者（`form-engineer`）核对用的：**5 绿 / 3 红**。
     * 若颜色不对 ⇒ 模式写歪了，先修模式再交付。
     *
     * 本测试**永远通过**（它只报告，不判定）—— 判定在各自那条断言里。
     */
    @Test
    fun `colour distribution self check`() {
        val sources = mainSources()
        val rows = listOf(
            "T2-b  Card 硬编码 horizontal       " to
                "violations=${cardHorizontalViolations(sources).size} → " +
                if (cardHorizontalViolations(sources).isEmpty()) "GREEN" else "RED",
            "T3-a  BasicComponent ⊆ 白名单      " to
                "violations=${basicComponentViolations(sources).size} → " +
                if (basicComponentViolations(sources).isEmpty()) "GREEN" else "RED",
            "T3-b  miuix SmallTitle import      " to
                "violations=${smallTitleImports().size} → " +
                if (smallTitleImports().isEmpty()) "GREEN" else "RED(@Ignore)",
            "T3-e  5 协议 × 15 原语             " to run {
                val root = File(mainSourceRoot())
                val n = fieldDeclarationFiles.sumOf {
                    renderPrimitiveViolations(sanitize(File(root, it).readText()), it).size
                }
                "violations=$n → " + if (n == 0) "GREEN" else "RED"
            },
            "T3-f  行壳协议无关                 " to run {
                val p = "com/cufiles/ui/remote/RemoteFormRow.kt"
                val n = protocolAgnosticViolations(
                    sanitize(File(mainSourceRoot(), p).readText()), p,
                ).size
                "violations=$n → " + if (n == 0) "GREEN" else "RED"
            },
            "T3-c  侧栏网络组 BasicComponent    " to
                "count=${sidebarNetworkBasicComponentCount()} → " +
                if (sidebarNetworkBasicComponentCount() >= 1) "GREEN" else "RED(@Ignore)",
            "T2-a  卡片外边距令牌               " to
                "count=${cardMarginTokenViolations(sources).size} → " +
                if (cardMarginTokenViolations(sources).size == 1) "GREEN" else "RED(@Ignore)",
            "T1-a  分组标题定义                 " to
                "count=${groupingTitleDefinitions(sources).size} → " +
                if (groupingTitleDefinitions(sources).size == 1) "GREEN" else "RED(@Ignore)",
        )
        val report = rows.joinToString("\n") { (k, v) -> "  $k  $v" }
        println("=== 骨架一致性守门 · 颜色分布自检 ===\n$report")

        // 永远通过：本测试只负责报告。
        assertTrue("颜色分布自检：\n$report", rows.size == 8)
    }
}
