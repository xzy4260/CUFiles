package com.cufiles.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.9.0 → 1.0.0 三条 UI 反馈的**令牌约束测试**（用户第 ③④⑤ 条）。
 *
 * 这里不测"像素长什么样"（那由 `docs/T2-UI-POLISH.md` 里的 60fps 逐帧证据负责），
 * 只把**改动的边界**钉住：防止后来的人（或下一次重构）悄悄把这些值改回去，
 * 让用户的反馈在本轮之后又复发一次。
 *
 * 每一条断言都对应一个**实测结论**，注释里写清了那个结论从哪来。
 */
class UiPolishTokensTest {

    // ---------------------------------------------------------- ③ 快速连点

    /**
     * 位移比例必须**明显大于** 0.9.0 的 `1/14`。
     *
     * 实测（`docs/T2-UI-POLISH.md` §3.2）：`1/14` 在 60fps 下每帧只走 4px，
     * 逐帧差分里相邻帧的 `diff` 稳定在 0.0~0.2（约等于静止），
     * 用户读不到"推入"，只读得到"闪了一下"。
     *
     * 1.0.0 取 1/6 ≈ 0.167 —— 这条断言的下界 0.12 就是"肉眼可见"的门槛：
     * 低于它，位移在 1080 宽的一栏里不到 130px，撑不满一次可辨识的转场。
     */
    @Test
    fun `directory push fraction is large enough to be readable`() {
        assertTrue(
            "DirectoryPushFraction=${Motion.DirectoryPushFraction} 太小，退回 0.9.0 的" +
                "「1/14 看不出来」问题",
            Motion.DirectoryPushFraction >= 0.12f,
        )
        // 也不能大到一个转场顶掉整栏（那就变成整页横飞，0.9.0 明确否决过）。
        assertTrue(
            "DirectoryPushFraction=${Motion.DirectoryPushFraction} 过大，接近整栏横飞",
            Motion.DirectoryPushFraction <= 0.25f,
        )
    }

    /**
     * 进 / 出必须取**同一个**位移比例。
     *
     * 0.9.0 是 `slideIn = full/14`、`slideOut = -full/18` —— 两块内容速度不同，
     * 推入过半时新旧之间会出现一条缝。实测旧内容宽度序列是
     * `65 → 40 → 35 → 22 → 17 → 12 → 7 → 5 → 2.5%`，到 2.5% 时整栏几乎只剩新内容，
     * 那一刻"两块内容在推"的读法就断了。
     *
     * 这条测试本身测不到代码里的两个除数，所以它测的是**令牌可用性**：
     * 只要 `DirectoryPushFraction` 存在且唯一，`BrowserPane` 就没有第二处硬编码比例
     * （那条由源码注释 + 代码评审保证，见 `BrowserPane` 的 transitionSpec）。
     */
    @Test
    fun `directory push uses one shared fraction instead of two magic divisors`() {
        // 1/6 的精确值：两条除法写成同一个常量，避免 1/14 与 1/18 那种分叉。
        assertEquals(1f / 6f, Motion.DirectoryPushFraction, 1e-6f)
    }

    /** 转场时长必须短于 `PageExit`，否则"连点两下"会被两段长动画叠成拖沓。 */
    @Test
    fun `directory push is shorter than a page exit`() {
        assertTrue(
            "DirectoryPush=${Motion.DirectoryPush}ms 不短于 PageExit=${Motion.PageExit}ms",
            Motion.DirectoryPush < Motion.PageExit,
        )
        // 也不短于一帧的 6 倍，否则在 60fps 下只剩 2~3 帧，仍是"闪"。
        assertTrue("DirectoryPush=${Motion.DirectoryPush}ms 太短，60fps 下读不出运动",
            Motion.DirectoryPush >= 100)
    }

    /** 面包屑高亮迁移必须跨帧可见（≥100ms ⇒ 60fps 下 ≥6 帧）。 */
    @Test
    fun `breadcrumb highlight transition spans several frames`() {
        assertTrue(
            "BreadcrumbHighlight=${Motion.BreadcrumbHighlight}ms 太短，仍是硬切",
            Motion.BreadcrumbHighlight >= 100,
        )
        // 也不能比路径栏形态切换更慢，否则点面包屑比进编辑还"重"。
        assertTrue(
            "BreadcrumbHighlight=${Motion.BreadcrumbHighlight}ms 比 PathBarMorph 还慢",
            Motion.BreadcrumbHighlight <= Motion.PathBarMorph,
        )
    }

    // ---------------------------------------------------------- ⑤ 双栏紧凑

    /**
     * 紧凑化的方向必须是「更小」，且**不能小到读不出层级**。
     *
     * 实测依据（1080×2400 @420dpi，1dp = 2.625px）：
     * - 改前行距 162px = 61.7dp，一栏可见行数 11.7；
     * - 收到 7dp 后（被 Miuix `BasicComponent` 的 56dp 下限顶住）行距 58.0dp，
     *   可见行数 12.4。
     *
     * 下界 5dp 的由来：再小就与 [Dimens.listItemSpacing] 的 1dp 加在一起都撑不出
     * 一条可见的行间缝，选中胶囊会连成一片（0.7.0 之前踩过）。
     */
    @Test
    fun `list row vertical padding is compact but still leaves a gutter`() {
        val p = Dimens.listItemVerticalPadding
        assertTrue("listItemVerticalPadding=$p 没有变紧凑（应 < 7dp）", p.value < 7f)
        assertTrue("listItemVerticalPadding=$p 太小，选中态会连成一片", p.value >= 4f)
    }

    /** 栏内左右内边距收窄，但必须留出圆角卡片的内缩。 */
    @Test
    fun `pane list horizontal padding is narrowed`() {
        val p = Dimens.paneListHorizontalPadding
        assertTrue("paneListHorizontalPadding=$p 没有收窄（应 < 6dp）", p.value < 6f)
        assertTrue("paneListHorizontalPadding=$p 收到贴边，卡片圆角会被切", p.value >= 2f)
    }

    /** 行内水平内边距收窄，但文件名可用宽度不能被压到频繁折行。 */
    @Test
    fun `list item horizontal padding is narrowed for dual pane width`() {
        val p = Dimens.listItemHorizontalPadding
        assertTrue("listItemHorizontalPadding=$p 没有收窄（应 < 10dp）", p.value < 10f)
        assertTrue("listItemHorizontalPadding=$p 太小，图标会贴住文字", p.value >= 8f)
    }

    /**
     * 行高下限必须与紧凑版行高一致，不能继续钉在 Miuix 的 56dp。
     *
     * Miuix `BasicComponent` 内部 `heightIn(min = 56.dp)`（`Component.kt:175`）是硬编码，
     * 我们的 `insideMargin` 只能往上加。所以这条值的作用是"记录意图"：
     * 一旦有人把它调回 56，说明他又把行高钉死了，紧凑化会静默失效。
     */
    @Test
    fun `list row min height tracks the compact row height`() {
        assertTrue(
            "listItemMinHeight=${Dimens.listItemMinHeight} 没有进一步紧凑（0.1.60 应 ≤ 44dp）",
            Dimens.listItemMinHeight.value <= 44f,
        )
        assertTrue(
            "listItemMinHeight 不能小于文字本身（14sp 标题 + 11sp 摘要 + 上下 4dp）",
            Dimens.listItemMinHeight.value >= 42f,
        )
        // 真正脱离 Miuix BasicComponent 的 56dp 硬编码下限：文件行必须走紧凑行壳。
        assertTrue(
            "listItemMinHeight 必须低于 BasicComponent 内建的 56dp 下限",
            Dimens.listItemMinHeight.value < 56f,
        )
    }

    // ---------------------------------------------------------- 1.1.0 九条精修

    /**
     * ① 文件区文字必须**比 1.0.0 再小一档**，但不能小到与摘要行糊在一起。
     *
     * 1.0.0 是 16sp / 13sp；用户 1.1.0 第 ① 条说「**再**缩小一点点」。
     * 本轮取 15sp / 12sp：
     * - 上界 16sp：等于没改，用户会再提一次；
     * - 下界 14sp：与摘要的 12sp 只差 2sp，标题/摘要的层级糊掉
     *   （实机 420dpi 上 14sp 与 12sp 的字高只差 5px）。
     */
    @Test
    fun `list row title font is one more notch smaller than 1_0_0`() {
        val title = Dimens.listItemTitleFontSize.value
        assertTrue("listItemTitleFontSize=$title sp 没有比 1.1.0 的 15sp 再小一档", title <= 14f)
        assertTrue("listItemTitleFontSize=$title sp 太小，与摘要行糊成一层", title >= 13f)

        val summary = Dimens.listItemSummaryFontSize.value
        assertTrue("listItemSummaryFontSize=$summary sp 没有跟着收（0.1.60 应 ≤ 11sp）", summary <= 11f)
        assertTrue("listItemSummaryFontSize=$summary sp 太小，420dpi 上读不清", summary >= 10.5f)
        // 标题必须仍然明显大于摘要，否则"文件名 / 大小·日期"两层信息读不出来。
        assertTrue(
            "title($title) 与 summary($summary) 差值不足 2sp，两层信息层级糊了",
            title - summary >= 2f,
        )
    }

    /**
     * ② 路径区左侧必须留出**看得见**的缝，且不能把面包屑挤到影响长路径显示。
     *
     * 改前实测：L 徽标盒子右边界与输入框左边界**同为 x=178px**，0 间隙。
     * 6dp = 15.75px 是"有缝但不过分"的一档：≥2dp 才有一个物理像素以上的空白
     * 让输入框圆角与徽标直角分开；>10dp 时面包屑视口被压掉 26px 以上，
     * 长路径要多滚一次。
     */
    @Test
    fun `path bar keeps a visible gap from the slot badge`() {
        val gap = Dimens.pathBarLeadingGap.value
        assertTrue("pathBarLeadingGap=$gap dp 太小，输入框仍会贴住 L 徽标", gap >= 2f)
        assertTrue("pathBarLeadingGap=$gap dp 太大，面包屑可用宽度被压掉一档", gap <= 10f)
    }

    /**
     * ③ 底栏：高度真的降了，而**触控目标不能低于 48dp**（可访问性下限）。
     *
     * 这两条是同一个反馈的两半，但方向相反 —— 这条测试就是钉住"可以缩视觉、
     * 不能缩热区"这件事：1.0.0 是 高 56dp / 热区 44dp（本来就压在线下），
     * 1.1.0 是 高 50dp / 热区 48dp / 图标 22dp。
     */
    @Test
    fun `bottom bar is shorter while touch targets stay at least 48dp`() {
        assertTrue(
            "bottomBarHeight=${Dimens.bottomBarHeight} 没有降低（1.0.0 是 56dp）",
            Dimens.bottomBarHeight.value < 56f,
        )
        assertTrue(
            "bottomBarHeight=${Dimens.bottomBarHeight} 太低，48dp 热区放不进去",
            Dimens.bottomBarHeight.value >= 48f,
        )
        assertTrue(
            "bottomBarButtonSize=${Dimens.bottomBarButtonSize} 低于 48dp 可访问性下限",
            Dimens.bottomBarButtonSize.value >= 48f,
        )
        // 视觉上确实小了：图标与双箭头画布都要比 1.0.0 的 24dp / 26dp 小。
        assertTrue("bottomBarIconSize=${Dimens.bottomBarIconSize} 没有缩小", Dimens.bottomBarIconSize.value < 24f)
        assertTrue(
            "bottomBarSyncArrowsWidth=${Dimens.bottomBarSyncArrowsWidth} 没有缩小",
            Dimens.bottomBarSyncArrowsWidth.value < 26f,
        )
        // 图标不能小到读不出符号（20dp 是 `＋` 笔画仍清晰的下限）。
        assertTrue("bottomBarIconSize=${Dimens.bottomBarIconSize} 太小，符号笔画糊了", Dimens.bottomBarIconSize.value >= 20f)
    }

    /**
     * ⑤ 顶栏图标按钮收小到 40dp —— 它决定三枚按钮的**中心距**。
     *
     * 同时钉住"不小于 WCAG 2.5.8 的 24dp 最小目标"，以及"必须小于 44dp
     * （默认档），否则这一条改动等于没做"。
     */
    @Test
    fun `top bar icon buttons are tighter but still tappable`() {
        val box = Dimens.topBarIconButtonSize.value
        assertTrue("topBarIconButtonSize=$box dp 没有收小（默认 44dp）", box < 44f)
        assertTrue("topBarIconButtonSize=$box dp 低于 24dp 可访问性下限", box >= 24f)
        assertTrue(
            "topBarIconSize=${Dimens.topBarIconSize} 必须小于盒子 ${box}dp",
            Dimens.topBarIconSize.value < box,
        )
    }

    /**
     * ⑥ 下拉刷新触发阈值必须**比 Miuix 默认的 0.25 更深**，但不能深到"以为没反应"。
     *
     * 本机（1080×2400）换算（`SpringMath.obtainDampingDistance`，满量程 1/3）：
     * ```
     * 0.25 → 手指 84dp    （Miuix 默认，容易误触）
     * 0.33 → 手指 116dp   （本轮）
     * 0.45 → 手指 165dp   （会读成"卡住了"）
     * ```
     * 上界取 0.40：再深时"圆环已长成、还要再拉一大截"的空档超过 200px。
     */
    @Test
    fun `pull refresh needs a deeper drag than the library default`() {
        val t = Motion.PullRefreshThreshold
        assertTrue("PullRefreshThreshold=$t 不比 Miuix 默认 0.25 深，误触没解决", t > 0.25f)
        assertTrue("PullRefreshThreshold=$t 太深，用户会以为没反应", t <= 0.40f)
    }

    /**
     * ⑦ 指示器下移量必须落在"看得出挪了、但不越出 header"的窗口内。
     *
     * header 满高 = `circleSize(20dp) + 36dp = 56dp`，内容（圆环 20dp + 6dp 间距 +
     * 文字约 19dp）约 45dp ⇒ 只有 ~11dp 的余量。超过它会把「下拉刷新」文字裁掉半截。
     */
    @Test
    fun `pull indicator is nudged down but stays inside its header`() {
        val inset = Motion.PullIndicatorTopInset.value
        assertTrue("PullIndicatorTopInset=$inset dp 太小，看不出下移", inset >= 4f)
        assertTrue("PullIndicatorTopInset=$inset dp 太深，会裁掉刷新文案", inset <= 11f)
    }

    /**
     * ⑧ 那条蓝色细进度条的时长曲线必须**已经没有调用点**。
     *
     * 1.0.0 里 `Motion.loadingBar()` 只被 `PaneHeader` 的 `LinearProgressIndicator` 用；
     * 用户要求"取消它、统一用下拉刷新动画"之后，这个令牌应当没有任何人再用。
     * 这条测试无法直接 grep 源码，因此钉的是**间接契约**：
     * `LoadingBarDelay` 仍然是"延迟窗口"的阈值（现在守的是下拉指示器），
     * 它必须比一帧长得多（否则短读取仍会闪），又比一次普通读取短（否则慢读取没有反馈）。
     */
    @Test
    fun `loading indicator delay still guards against flashing on fast reads`() {
        val delay = Motion.LoadingBarDelay
        assertTrue("LoadingBarDelay=${delay}ms 太短，短读取也会闪一下指示器", delay >= 120L)
        assertTrue("LoadingBarDelay=${delay}ms 太长，慢读取迟迟没有反馈", delay <= 400L)
    }

    /** 两栏之间的 gutter 与卡片间距保持原样 —— "紧凑"不等于"把两张卡粘在一起"。 */
    @Test
    fun `pane card inset is untouched so the two cards stay distinguishable`() {
        assertEquals("paneCardInset 不应被改动", 6f, Dimens.paneCardInset.value, 0.01f)
        assertEquals("paneDividerWidth 不应被改动", 1f, Dimens.paneDividerWidth.value, 0.01f)
    }

    // ---------------------------------------------------------- 0.1.60 进一步紧凑

    @Test
    fun `compact file row shell breaks the 56dp library floor`() {
        assertTrue("文件图标应进一步收小（≤17dp）", Dimens.listItemIconSize.value <= 17f)
        assertTrue("图标容器应进一步收小（≤24dp）", Dimens.listItemIconBoxSize.value <= 24f)
        assertTrue("图标与文字间距应紧凑（≤5dp）", Dimens.listItemIconGap.value <= 5f)

        val root = java.io.File("..").takeIf { java.io.File(it, "app/src/main").exists() }
            ?: java.io.File(".")
        fun read(rel: String) = java.io.File(root, "app/src/main/kotlin/com/cufiles/$rel").readText()
        val shell = read("ui/components/CuCompactFileRow.kt")
        assertTrue(
            "紧凑行壳必须用 Dimens.listItemMinHeight 作为高度下限（不能退回 56dp 字面量）",
            shell.contains("heightIn(min = Dimens.listItemMinHeight)"),
        )
        assertTrue(
            "主界面文件行必须复用 CuCompactFileRow（否则 BasicComponent 的 56dp 下限会顶回来）",
            read("ui/browser/BrowserPane.kt").contains("CuCompactFileRow("),
        )
        assertTrue(
            "选择器文件行必须复用同一个 CuCompactFileRow（保持主界面/选择器同一行高）",
            read("ui/picker/PickerRow.kt").contains("CuCompactFileRow("),
        )
    }

    @Test
    fun `directory transition is pure equal-speed slide without heavy full-page layers`() {
        val root = java.io.File("..").takeIf { java.io.File(it, "app/src/main").exists() }
            ?: java.io.File(".")
        fun read(rel: String) = java.io.File(root, "app/src/main/kotlin/com/cufiles/$rel").readText()
        val pane = read("ui/browser/BrowserPane.kt")
        assertTrue("BrowserPane 必须使用统一的 DirectoryPushHost", pane.contains("DirectoryPushHost("))
        val host = read("ui/DirectoryPushHost.kt")
        val spec = host
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
            .replace(Regex("""(?m)//.*$"""), "")
        assertTrue("目录转场必须只使用 Motion.directoryPush() 这一套时长", spec.contains("animationSpec = Motion.directoryPush()"))
        assertFalse("连续点击优化：不得在全页转场上叠 scaleIn（整栏缩放重采样会掉帧）", spec.contains("scaleIn("))
        assertFalse("连续点击优化：不得在全页转场上叠 fadeOut（多层 alpha 合成为纯开销）", spec.contains("fadeOut("))
        assertFalse("连续点击优化：不得用 SizeTransform 逐帧驱动整栏尺寸布局", spec.contains("SizeTransform"))
        assertTrue(
            "进出必须共用同一个位移比例令牌（保证接缝拼满整栏）",
            Regex("""val push = Motion\.DirectoryPushFraction""").containsMatchIn(spec) &&
                spec.contains("-dir * push *") &&
                spec.contains("dir * push *"),
        )
    }

}
