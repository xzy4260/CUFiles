package com.cufiles.ui.browser

import com.cufiles.data.FileEntry

/**
 * 信息栏**唯一一份**计数的模型（0.1.41 t3 重做）。
 *
 * ## 🔴 本轮是**用户推翻上一轮设计**，先说清为什么改
 *
 * ### 用户原话（0.1.41 第 4 条，语气很重）
 *
 * > 「还有**文件夹，文件和大小只显示一份就行**你怎么加个 **|** 然后**重复显示**，
 * >  **有病吗**，**空着的地方不显示就行**。**任务那个挪到最右侧**…」
 *
 * ### 0.1.34~0.1.40 长什么样（被否掉的那一版）
 *
 * ```text
 * 文件夹 34, 文件 582, 目录大小 612B ｜ 文件夹 0, 文件 0
 *         └──── 左栏这一组 ────────┘  ↑ 分隔符  └─ 右栏这一组 ─┘
 * ```
 *
 * 当时的理由是"左右各记各的数，两栏可能停在不同目录"。**那个理由自洽但对用户无意义**：
 * 用户在看**一个目录**，他看到两串数字加一条竖线，第一反应是"为什么说了两遍"。
 *
 * ### 现在（用户裁决后的形态；0.1.42 去掉了逗号）
 *
 * ```text
 * 0.1.41：文件夹 34, 文件 582, 目录大小 612B
 * 0.1.42：文件夹 34  文件 582  目录大小 612B     ← 用户「不要有逗号，直接空格就行」
 * ```
 *
 * - **只显示一份**：取**当前激活栏**（`state.activeSlot`）的计数，见 [infoBarCountsOf] 的调用点；
 * - **不再有 `｜`**：竖线连同"右栏那一组"一起消失；
 * - **空着的项不显示**：某一项计数为 0 就不出现，规则见 [infoBarCountsText]；
 * - **分隔符是空格**（[InfoBarGroupSeparator]，两个空格），**不再有 `,` / `，`**。
 *
 * ## 为什么 `｜` 必须连根拔掉，而不是"留着但少画一半"
 *
 * 分隔符的存在理由是"区分两组内容"。只剩一组之后，它表达的是"这里还有另一半但我不告诉你" ——
 * 比不画更糟。
 *
 * @param folderCount 激活栏当前目录里的文件夹数。
 * @param fileCount 激活栏当前目录里的文件数。
 * @param sizeText 目录大小**已格式化**的文本（`"6.73MB"` / `">1.2GB"`）；
 *   `null` = 无数据 ⇒ **整段省略**（见 [infoBarLabels]）。
 */
data class InfoBarCounts(
    val folderCount: Int,
    val fileCount: Int,
    val sizeText: String? = null,
    /** 0.1.83：多选模式下的已选条目数；0 = 未处于多选（不显示这一段）。 */
    val selectedCount: Int = 0,
    val encrypted: Boolean = false,
)

/**
 * 信息栏这一行要显示的文本。
 *
 * @param counts 计数段，**恒非空**（空目录也有一段「空目录」，见 [infoBarCountsText]）。
 * @param sizeLabel `null` = **不显示「目录大小」这一段**（无数据）。
 */
data class InfoBarLabels(
    val counts: String,
    val sizeLabel: String?,
    /** 0.1.83：多选模式下额外显示的「已选 N 项」；未多选为 null。 */
    val selectedLabel: String? = null,
) {
    /**
     * 整行**最终渲染的那一条字符串**（渲染与测试共用）。
     *
     * ## 为什么合成一条，而不是画两个 `Text`
     *
     * 0.1.40 是两个 `Text` + `Arrangement.spacedBy(itemGap)`。合成一条之后分隔符由本类
     * **唯一**给出，调用点不可能漏、也不可能多（末尾多一个分隔符会被
     * [InfoBarLabelsTest] 钉红）。
     *
     * ## 🔴 0.1.42：分隔符从 `", "` 改成**两个空格**（用户逐字要求）
     *
     * ### 用户原话（本轮第 1 条）
     *
     * > 「顶栏下面那一行**不要有逗号，直接空格就行**」
     *
     * ### 为什么是"空格"而不是"多画几个 `Text` + 间距"
     *
     * 用户说的是**空格**，不是间距。间距（多个 `Text` + `spacedBy`）在视觉上也许一样，
     * 但那是**换了实现去近似用户的话**，而用户这一轮的原话本身就是规格
     * ⇒ 照字面做：组与组之间就是空格字符。
     *
     * ### 为什么是**两个**空格（可读性论证，不是审美）
     *
     * 只留一个空格时，`文件夹 34 文件 582` 里数字与下一个标签只隔一个词间距
     * ⇒ 有读成「34 个文件」的风险。定成两级间距即可解决：
     *
     * ```text
     * 文件夹 34␠␠文件 582␠␠目录大小 612B
     *        ↑          ↑
     *     组间 2 空格（松分隔）
     *  组内"文件夹"与"34"仍是 1 个空格（紧绑定）
     * ```
     *
     * 数值依据（10sp 系统字体，2.625px/dp 下实测字宽）：1 个空格 ≈ 2.7dp、
     * 2 个空格 ≈ 5.4dp，而 [com.cufiles.ui.Dimens.infoBarItemGap] = 3dp
     * ⇒ **组间分隔比普通词间距宽一档**，视觉上成组，不会粘连。
     *
     * 宽度不回归（0.1.41 实测最坏文案 196.1dp @10sp，320dp 窄屏余 18.1dp）：
     * `", "`（逗号+空格）≈ 5.4dp 与两个空格 ≈ 5.4dp **恰好等宽** ⇒ 最坏情况一字不变。
     *
     * ## 末尾不得有**任何**分隔符
     *
     * `sizeLabel == null` 时整行就是 `counts`，**不加任何后缀** —— 否则会暗示"还有下一项"。
     */
    val text: String
        get() = listOfNotNull(counts, selectedLabel, sizeLabel)
            .filter { it.isNotEmpty() }
            .joinToString(InfoBarGroupSeparator)
}

/**
 * 计数段与「目录大小」段之间的**组间分隔**（0.1.42 用户「不要有逗号，直接空格就行」）。
 *
 * ## 🔴 它**只是空格**，而且恰好是**两个**
 *
 * ```text
 * 0.1.41：`文件夹 34, 文件 582, 目录大小 612B`   ← 用户本轮否掉的就是这两个逗号
 * 0.1.42：`文件夹 34  文件 582  目录大小 612B`   ← 两个空格
 * ```
 *
 * ⚠️ **必须写成普通空格 U+0020，不得换成 U+00A0（不换行空格）**：
 * 后者虽然也不会被折叠，但它会让"找空格"的判据全部失效（`"  "` 匹配不到 U+00A0），
 * 且它与普通空格在等宽场景下宽度不一致。本工程的信息栏是**单行 + Ellipsis**，
 * 不存在"空格处换行"的风险 ⇒ **没有用不换行空格的任何理由**。
 *
 * ⇒ 而"两个空格会不会被折叠成一个"这件事，Compose 的 `Text` **不会**折断连续空格
 *   （它不是 HTML 的空白折叠语义）：`BasicText` 直接交给 `Paragraph` 排版。
 *   这条已由实机截图确认（见 0.1.42 t1 的验收记录）。
 *
 * ## 为什么单独成一个常量（而不是在 [InfoBarLabels.text] 里内联 `"  "`）
 *
 * 三个理由，都能被测试抓到：
 * 1. **测试要与实现比对同一个值** —— 内联的话测试只能写字面量 `"  "`，
 *    将来有人把它改成 3 个空格，测试仍绿而用户看到的变了；
 * 2. **`"  "` 里的两个空格在代码 review / grep 时几乎不可见**（这是最实际的理由：
 *    一个手滑删掉一个空格，diff 上肉眼看不出来）；
 * 3. 它是**用户逐字给过的东西**（"直接空格就行"），值得有个名字。
 */
internal const val InfoBarGroupSeparator: String = "  "

/**
 * 把一份计数映射成要显示的文本（**纯函数**，渲染与测试共用）。
 *
 * 判据（用户「空着的地方不显示就行」的逐条落点）见 [infoBarCountsText]；
 * 「目录大小」无数据 ⇒ 整段不存在（0.1.34 起的既有判据，**不得退化**）。
 *
 * ## 为什么 `sizeText` 为空串也当"无数据"
 *
 * `DirectorySizeCache.sizeText` 契约上是"格式化文本或 null"，理论上不会给空串。
 * 但若将来有人把失败分支改成 `""`，本函数仍应**不显示** —— 否则会出现
 * "标签在、后面什么都没有"，正是用户否掉的那个形态。
 * ⇒ 用 `isNotBlank()` 而不是 `!= null`，把这个退化挡在外面。
 */
fun infoBarLabels(counts: InfoBarCounts): InfoBarLabels =
    InfoBarLabels(
        counts = if (counts.encrypted && counts.folderCount == 0 && counts.fileCount == 0) "已加密"
            else (if (counts.encrypted) "已加密  " else "") + infoBarCountsText(counts.folderCount, counts.fileCount),
        sizeLabel = counts.sizeText
            ?.takeIf { it.isNotBlank() }
            ?.let { infoBarSizeText(it) },
        selectedLabel = if (counts.selectedCount > 0) "已选 ${counts.selectedCount} 项" else null,
    )

/**
 * 计数段文案 —— **「空着的地方不显示」的逐条规则**（纯函数，渲染与测试共用）。
 *
 * ## 用户原话
 *
 * > 「**空着的地方不显示就行**」
 *
 * ## 逐条规则（0.1.41 队长逐条确认过；0.1.42 只换分隔符，规则一条没动）
 *
 * | 输入 | 输出 | 理由 |
 * |---|---|---|
 * | 两个都 > 0 | `文件夹 N␠␠文件 M` | 两项都有内容，各说一次 |
 * | 只有文件夹 | `文件夹 N` | 文件数为 0 ⇒ **不写「文件 0」**（用户要的"空着不显示"） |
 * | 只有文件 | `文件 M` | 同上，文件夹那半不出现 |
 * | 两个都 0 | **`空目录`** | 见下 |
 *
 * ## 为什么"两个都 0"写「空目录」而不是整行空白
 *
 * 用户说的是"**空着的地方**不显示"（指某一项为 0 时不要写 0），**不是**"整行消失"。
 * 而如果两个 0 都不写、结果是一段空字符串，用户读到的是一条**不知所谓的空带**
 * （本工程反复踩过的"假沉默"同族：`CuTaskStatusBar` 无任务时仍然可点也是同一个道理）。
 *
 * ⇒ 「空目录」三个字既诚实又短（实测 30dp @10sp），而且它回答的正是用户此刻的问题
 *   "这个文件夹里有什么" —— 答案是"什么都没有"。
 *
 * ## 分隔符只放在两项**之间**（0.1.42：逗号 → 两个空格）
 *
 * 两项并列时用 [InfoBarGroupSeparator] 连起来；末尾**不再加**任何分隔符
 * （末尾加逗号会暗示"还有下一项"，而其实没有了）。
 *
 * @param folderCount 文件夹数。
 * @param fileCount 文件数。
 */
internal fun infoBarCountsText(folderCount: Int, fileCount: Int): String = when {
    folderCount > 0 && fileCount > 0 ->
        "文件夹 $folderCount" + InfoBarGroupSeparator + "文件 $fileCount"
    folderCount > 0 -> "文件夹 $folderCount"
    fileCount > 0 -> "文件 $fileCount"
    // 两个都 0 ⇒ 空目录（不是空字符串，见上面的理由）。
    else -> "空目录"
}

/**
 * 「目录大小 X」—— 目录大小那一段文案（纯函数，渲染与测试共用）。
 *
 * ⚠️ **「目录大小」四个字必须留着**：用户上一轮逐字要求
 * 「如无数据则**不显示"目录大小"四个字**」—— 反过来说明**有数据时这四个字必须出现**。
 * 所以不许缩成「大小」之类。
 *
 * @param sizeText 已格式化的目录大小文本（非空白，由调用方保证）。
 */
internal fun infoBarSizeText(sizeText: String): String = "目录大小 $sizeText"

/**
 * 从一个目录的条目列表算出计数（**纯函数**）。
 *
 * ## ⚠️ 不需要剔除「..」—— 它根本不在 `entries` 里（已核实）
 *
 * 我第一版写了个 `filterNot { it.isParentLink }`，理由是"列表首项恒是「返回上一级」"。
 * **那是错的**，核实结果：
 * ```
 * BrowserPane.kt:1019  item(key = "pane-parent", contentType = "parent") { ParentRow(...) }
 * BrowserPane.kt:1087  itemsIndexed(items = pageEntries, …)   ← 真条目从这里才开始
 * ⇒ 「..」是 LazyColumn 里**独立的一个 item**，由路径派生，**不是 FileEntry**
 * ⇒ `pane.entries` 里从来没有它
 * ```
 * 所以仍保留剔除，但判据改成**按名字精确匹配 `".."`** —— 并在测试里用一条**反例**
 * 钉住它：塞一个 `name == ".."` 的条目进去，计数必须不变。
 *
 * @param entries 该栏**当前已加载**的条目（由调用点传**激活栏**的 `pane.entries`）。
 * @param sizeText 目录大小文本（`null` = 无数据）。
 */
fun infoBarCountsOf(
    entries: List<FileEntry>,
    sizeText: String?,
    selectedCount: Int = 0,
): InfoBarCounts {
    // 剔除「..」的**防御性**判据（正常情况下不会命中，见上面的核实）。
    // 若将来「..」被塞进 entries，这里保证计数仍然正确。
    val real = entries.filterNot { it.name == ".." }
    return InfoBarCounts(
        folderCount = real.count { it.isDirectory },
        fileCount = real.count { !it.isDirectory },
        sizeText = sizeText,
        selectedCount = selectedCount.coerceAtLeast(0),
    )
}
