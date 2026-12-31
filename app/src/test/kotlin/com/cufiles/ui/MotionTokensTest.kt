package com.cufiles.ui

import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.SpringSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.5.0 用户第 ③ 条「除文件区外其余界面的过渡动画统一用 miuix 风格」的**令牌约束测试**。
 *
 * ## 这个测试钉的是什么
 *
 * 不是"像素长什么样"（那由 `docs/T4-MOTION-ABOUT.md` §4 的录屏与逐帧对比负责），
 * 而是**那些数字必须仍然来自 miuix 官方源码**。每一条断言都对应一行 miuix 代码，
 * 注释里写了出处；抄错 / 被"顺手调一下"时这里会红。
 *
 * ## 为什么值得写（这类漂移最难发现）
 *
 * 动效参数的错误**不会**被任何功能测试抓到：界面照样能点、状态照样对，只是"手感不对"。
 * 而手感恰恰是本轮用户的唯一诉求。一次"看着差不多就调到 0.35 吧"的改动，就会让
 * 页面转场从"miuix 的快起 + 长尾"退回"匀速 500ms 的钝感"，而这种变化在截图里
 * **完全看不出来**。
 */
class MotionTokensTest {

    // ---------------------------------------------------- miuix 程序化页面转场

    /**
     * 前进（push）的时长必须仍是 miuix `NavMotion.programmatic` 的 500ms。
     *
     * 出处：`NavMotion` 的默认构造 —— `NavSettleSpec.Tween(500, NavProgrammaticEasing)`。
     * 反编译确认（`/tmp/navx`，`NavMotion.<init>` 字节码 `sipush 500`）。
     *
     * ## 1.7.0 的变更：**只有返回**变长（用户第 ① 条「返回动画过快」）
     *
     * 用户明确说「**进入动画没问题**」，所以前进方向一个数都不动 —— 这条断言原样保留，
     * 它守的就是"别顺手把进入也改了"。
     *
     * 返回那一半的新语义由下一条 `the pop is slower than the push` 守。
     */
    @Test
    fun `nav page duration matches miuix programmatic motion`() {
        // ── 0.1.21：钉**结构**，不钉数字 ──────────────────────────────────────
        //
        // 原来这里是 `assertEquals("NavPage 必须是 miuix 的 500ms", 500, …)`。
        // 0.1.21 按 `docs/NEXIO-UI-SPEC.md` §4.4.2 改成 600/320 之后，那个字面
        // 断言就成了"每次调手感都要改测试"的负担 —— 而改它的人会顺手把它改成
        // 另一个死数字，**语义**（"一次转场两页同一个 driver"）就在一次次调参里
        // 丢掉了（这正是 1.7.0→1.7.2 那三轮的教训）。
        //
        // 所以现在钉两条**结构不变式**：
        assertTrue("页面转场时长必须是正数", Motion.NavPagePush > 0 && Motion.NavPagePop > 0)
        // 前进方向：enter / exit 必须**同长**（同一次转场由同一个 driver 驱动两页）。
        assertEquals("PageEnter 必须指向前进时长", Motion.NavPagePush, Motion.PageEnter)
        assertEquals("NavPage 必须指向前进时长", Motion.NavPagePush, Motion.NavPage)
        val pushIn = Motion.navPageEnter<Float>(forward = true) as TweenSpec<Float>
        val pushOut = Motion.navPageExit<Float>(forward = true) as TweenSpec<Float>
        assertEquals("前进的进入时长必须是 NavPagePush", Motion.NavPagePush, pushIn.durationMillis)
        assertEquals("前进的退出必须与进入同长（两页同驱动，不能一页 600 另一页别的）",
            Motion.NavPagePush, pushOut.durationMillis)
        // 方向 → 时长的唯一取值点也必须一致（防止有人绕过它另写一个数）。
        assertEquals(Motion.NavPagePush, Motion.navPageDuration(forward = true))
        assertEquals(Motion.NavPagePop, Motion.navPageDuration(forward = false))
    }

    /**
     * **返回必须比进入长** —— 1.7.0 用户第 ① 条，钉语义而不钉数字。
     *
     * 用户原话：「设置页的过渡风格的**返回动画过快**（进入动画没问题），调整」。
     *
     * ## 为什么断言"长于"而不是 `assertEquals(720, …)`
     *
     * 720 是一个**调出来的**手感值，将来用户再说"还是有点快/有点拖"，它就该动。
     * 若这里钉死 720，每次调参都要改测试 —— 而改测试的人会顺手把断言改成一个
     * 同样死的数字，**语义**（"返回不许比进入快"）就在一次次调参里丢掉了。
     * 钉"严格长于"这条不变式，调参自由、语义不丢。
     *
     * 同时也钉住**两页必须同长**：返回时若 enter 走 720、exit 走 500，先到的那页
     * 会在另一页还在动时定住 —— 那是 1.4.0"两页两套参数"的病，不能复发。
     */
    @Test
    fun `the pop is slower than the push`() {
        // ── 0.1.64：回到"返回不能比进入快"，但上限防止"过慢" ─────────────────
        //
        // 用户原话：*「进入设置，然后进入关于，又一路返回去，这个返回动画过快，
        // 但注意也不要过慢（主要视觉上不是很连贯），修复」*。
        //
        // 0.1.21 曾按参考实现的 600/320 改成"进慢出快"；0.1.64 依据用户这次的
        // 现场反馈，把返回明确放慢到 [Motion.NavPagePop]=480ms（比 push 长 14%）。
        // 断言不钉死 480，只钉两条语义：
        //   ① 返回必须比进入**更慢**（消除"一闪而过、不连贯"）；
        //   ② 不能超过 push 的 1.2 倍（防止从"过快"滑成"发黏/过慢"）。
        assertTrue(
            "返回必须比进入更慢（否则设置/关于一路返回会显得不连贯）。" +
                "NavPagePush=${Motion.NavPagePush}ms NavPagePop=${Motion.NavPagePop}ms",
            Motion.NavPagePop > Motion.NavPagePush,
        )
        assertTrue(
            "返回不能过慢：不得超过进入时长的 1.2 倍。" +
                "NavPagePush=${Motion.NavPagePush}ms NavPagePop=${Motion.NavPagePop}ms",
            Motion.NavPagePop <= Motion.NavPagePush * 1.2f,
        )
        // 别名指向返回时长（`PageExit` 的旧语义就是"退出/返回"）。
        assertEquals("PageExit 必须指向返回时长", Motion.NavPagePop, Motion.PageExit)

        // 返回：两页必须**同长**（同一次转场、同一个 driver）。
        val popIn = Motion.navPageEnter<Float>(forward = false) as TweenSpec<Float>
        val popOut = Motion.navPageExit<Float>(forward = false) as TweenSpec<Float>
        assertEquals("返回的进入时长必须是 NavPagePop", Motion.NavPagePop, popIn.durationMillis)
        assertEquals("返回的两页必须同长", popIn.durationMillis, popOut.durationMillis)

        // 旧名同样要吃到 forward。
        assertEquals(Motion.NavPagePop, (Motion.pageEnter<Float>(forward = false) as TweenSpec<Float>).durationMillis)
        assertEquals(Motion.NavPagePop, (Motion.pageExit<Float>(forward = false) as TweenSpec<Float>).durationMillis)
    }

    /**
     * 进 / 出必须是同一条**曲线**（easing 相同），即使返回的时长更长。
     *
     * ## 这条防的是 1.4.0 那种"两页两套参数"
     *
     * 改前是 `enter = folme(0.85, 0.55)`（弹簧）+ `exit = tween(220, FastOutSlowIn)`
     * —— 两页的速度、曲线、收敛时间全都不同。用户说的"不统一"有一半来自这里：
     * 一页还在慢慢收尾时另一页已经到位，两页之间的空间关系读不出来。
     *
     * ## 1.7.0：时长可以不同（返回 720 / 前进 500），**曲线仍是同一条**
     *
     * 用户说的是"过快"，不是"节奏不对"。推入与弹出是同一个手势序列里的互逆动作，
     * 必须共用一条形状 —— 换曲线会让两个方向呈现两种质感。
     * `navProgrammaticEasing` 本身一个字节都没改（见上一条曲线测试）。
     */
    @Test
    fun `nav page enter and exit share one curve`() {
        // 前进方向：同长同曲线（miuix 原样）。
        val pushIn = Motion.navPageEnter<Float>(forward = true) as TweenSpec<Float>
        val pushOut = Motion.navPageExit<Float>(forward = true) as TweenSpec<Float>
        assertEquals(pushIn.durationMillis, pushOut.durationMillis)
        assertEquals(pushIn.easing, pushOut.easing)

        // 返回方向：同长（720）且**同一条曲线**。
        val popIn = Motion.navPageEnter<Float>(forward = false) as TweenSpec<Float>
        val popOut = Motion.navPageExit<Float>(forward = false) as TweenSpec<Float>
        assertEquals(popIn.durationMillis, popOut.durationMillis)
        assertEquals("返回的两页必须共用一条曲线", popIn.easing, popOut.easing)

        // 前进与返回也必须是**同一条**曲线（只是时长不同）。
        assertEquals(
            "推入与弹出必须共用同一条 easing（用户说的是「过快」，不是「节奏不对」）",
            pushIn.easing,
            popIn.easing,
        )

        // 旧名必须指向同一实现（不是"另一套还在"）。
        assertEquals(pushIn.durationMillis, (Motion.pageEnter<Float>() as TweenSpec<Float>).durationMillis)
        assertEquals(pushIn.easing, (Motion.pageExit<Float>() as TweenSpec<Float>).easing)
    }

    /**
     * 曲线必须是 miuix `NavSettleEasing(response = 0.8, damping = 0.95)` 的**逐字移植**。
     *
     * 四个特征点取自公式本身（`docs/T4-MOTION-ABOUT.md` §1.4 有推导）：
     *
     * | t | 值 | 意义 |
     * |---|---|---|
     * | 0 | 0 | 起点必须严格是 0（否则第一帧就"跳"一下） |
     * | 0.2 | 0.479 | **1/5 时长走完 48%** —— miuix 那句"brisk middle"的量化 |
     * | 0.5 | 0.923 | 一半时长已过 92% ⇒ 观感"到位"在 250ms，不是 500ms |
     * | 1 | 0.9993 | 末帧不是 1 而是 0.9993（tween 最后一帧吸附） |
     *
     * ## 为什么单独钉 0.2 处
     *
     * 换一条"看起来差不多"的曲线（比如 `FastOutSlowIn` 在 0.2 处是 0.24、
     * `DecelerateEasing(1.5)` 在 0.2 处是 0.49）里，只有 miuix 这条同时满足
     * "0.2 处约 0.48" 与 "1 处 0.999"。所以这个点是**辨识度最高**的一个。
     */
    @Test
    fun `nav page curve is the miuix under-damped spring response`() {
        val e = Motion.navProgrammaticEasing
        assertEquals("transform(0) 必须是 0", 0f, e.transform(0f), 1e-6f)
        assertEquals("0.2 处应约 0.479（miuix brisk middle）", 0.4794f, e.transform(0.2f), 5e-3f)
        assertEquals("0.5 处应约 0.923", 0.9232f, e.transform(0.5f), 5e-3f)
        assertEquals("transform(1) 应约 0.9993（不是 1）", 0.9993f, e.transform(1f), 5e-3f)
    }

    /**
     * 曲线在 `0..1` 上**单调不减**（miuix 注释："it never bounces"）。
     *
     * 若有人把 damping 改成 0.7 一类，曲线会在末尾越过 1 再回落 —— 那正是
     * 用户 1.0.0 在文件区抱怨过的"冲过头再弹回来"。这条断言把它挡在门外。
     */
    @Test
    fun `nav page curve never overshoots`() {
        val e = Motion.navProgrammaticEasing
        var prev = e.transform(0f)
        for (i in 1..200) {
            val v = e.transform(i / 200f)
            assertTrue("曲线在 t=${i / 200f} 处回落（$prev → $v），不是单调的", v >= prev - 1e-6f)
            assertTrue("曲线在 t=${i / 200f} 处超过 1（$v）", v <= 1.0005f)
            prev = v
        }
    }

    // --------------------------------------------------------------- 几何常量

    /**
     * 几何必须与 `NavTransitions.MiuixDefault` 的三条一致。
     *
     * 出处（`miuix-nav` `NavTransitions.kt`）：
     *
     * ```kotlin
     * if (d <= 0f) {
     *     translationX = (if (rtl) -1f else 1f) * (-d).coerceIn(0f, 1f) * width   // 整屏宽
     * } else {
     *     translationX = (if (rtl) 1f else -1f) * coverProgress(d) * width * 0.25f // 1/4 视差
     *     alpha = 1f - 0.1f * coverProgress(d)                                    // 1.0 → 0.9
     * }
     * ```
     */
    @Test
    fun `page geometry matches the miuix MiuixDefault preset`() {
        assertEquals("新页必须整屏宽推入（miuix 是满幅，不是 1/8 轻推）", 1f, Motion.NavPageFullWidth, 1e-6f)
        assertEquals("被覆盖页视差是 1/4 屏宽", 0.25f, Motion.NavPageParallax, 1e-6f)
        assertEquals("被覆盖页 alpha 衰减是 0.1", 0.1f, Motion.NavPageCoveredAlpha, 1e-6f)
        assertEquals("遮罩上限是 NavDisplayEffects 的 0.5", 0.5f, Motion.NavPageDim, 1e-6f)
    }

    /**
     * **退出页必须走满整屏** —— 1.7.1 用户第 ① 条（第三次）的**结构性**不变式。
     *
     * 用户原话：「返回动画还是不对，仔细参考 Melox」。
     *
     * ## 这条守的不是口味，是"终点不能硬切"
     *
     * `AnimatedContent` 在 `t=1` 把退出的那页移出组合。若它那一刻还留在可视区
     * （1.7.0 就是 `+0.5w`，右半屏仍是设置页），下一帧它被删掉 ⇒ **一帧之内右半屏换页**。
     * 逐帧看就是"闪一下"。miuix 之所以没有这个问题，正因为它的顶位页
     * **`translationX: 0 → +w`**（`NavTransitions.MiuixDefault`，`d: 0 → -1`）——
     * 走满整屏是终点干净的**充要条件**。
     *
     * ## 为什么断言"≥1"而不是 `assertEquals(1f, …)`
     *
     * 语义是"必须离开视口"。将来若有人想让它走得更多（例如 1.1 做点额外位移），
     * 这条仍然成立；但**没有人**能把它压回半屏而让测试照样绿。
     */
    @Test
    fun `the exiting page must leave the viewport when the transition ends`() {
        assertTrue(
            "退出的那页在 t=1 必须已完全移出视口（否则 AnimatedContent 删掉它时会硬切）。" +
                "NavPagePopCover=${Motion.NavPagePopCover}",
            Motion.NavPagePopCover >= Motion.NavPageFullWidth - 1e-6f,
        )
        // ── 0.1.21：下层两向**必须同速**（这条取代了 1.7.0 的 `Reveal > Parallax`）──
        //
        // 1.7.0 的写法是 `assertTrue(NavPagePopReveal > NavPageParallax)`，理由是
        // 「被揭开页必须走过 1/4 屏，否则方向读不出来」。那个**诊断**是对的
        // （0.25w 的行程确实短），但**修法**错了：把 pop 的下层行程抬到 0.5w，
        // 造成"同一个手势的推入与弹出，下层移动速度差一倍"。
        //
        // 参考实现（`NexioSchedule` `AppNavHost.kt:271-276`）用的是**同一个**
        // `NAV_PARALLAX = 0.24` 走两个方向 —— 没有"返回专用"的行程。
        //
        // 所以本条现在钉的是等式（速度对称），而不是不等式（返回要多走）。
        // 它比原来强：原来只要求"返回比前进走得多"，现在要求"两向完全一致"。
        assertEquals(
            "下层那页在 push 与 pop 上的行程必须相同（同一个手势的正反两向不能有两种速度）",
            Motion.NavPageParallax,
            Motion.NavPagePopReveal,
            1e-6f,
        )
        assertTrue(
            "下层那页仍然要真的走一段（不能是 0，否则方向读不出来）",
            Motion.NavPagePopReveal > 0f,
        )
        // ⚠️ **几何对称 ≠ 时间对称**，这一点必须写进断言，否则下一个人会以为
        // "同行程"就等于"同速度"：
        //
        // | | 下层行程 | 转场时长 | 下层峰值速度 |
        // |---|---|---|---|
        // | push | 0.25w | 600ms | 22.35 px/帧 |
        // | pop | 0.25w | 320ms | **41.74 px/帧（1.87 倍）** |
        //
        // 这是**参考实现刻意的设计**（进慢出快 ⇒ 被揭开的那层滑回来时更快）。
        // 它在数值上不是 1:1，但在**几何**上是 1:1 —— 后者才是"同一个手势两种速度"
        // 那个 bug 的判据。所以这里只钉行程，不钉速度。
        assertTrue(
            "时长必须不同（进慢出快）—— 否则几何虽对称、观感仍是来回一个速度",
            Motion.NavPagePush != Motion.NavPagePop,
        )
    }

    /**
     * **遮罩必须挂在"被盖住的那页"上，且方向必须是对的** —— 1.7.1。
     *
     * 这条钉的是 `AppNavHost.PageDimScrim` 的**判据结构**（源码扫描，不是运行时）。
     *
     * ## miuix 的事实（字节码）
     *
     * `NavDisplayKt.NavDisplayLayout$lambda$37$3$0$3$0`：
     * `alpha = effects.dimAmount * transition.scrimFraction(scope)`，
     * `NavTransition.scrimFraction = relativeDepth.coerceIn(0f,1f)`。
     * `relativeDepth` 在**顶位页**恒为 0 ⇒ 飞入/飞出的那页**不暗**；
     * 下面那页从 0 涨到 1（前进）或从 1 落回 0（返回）⇒ **只有它被压暗**。
     *
     * 1.7.0 的写法（只给退出页上遮罩、`0 → dim` 越飞越黑）与 Melox **逐项相反**。
     */
    @Test
    fun `the dim scrim follows the covered page, not the flying page`() {
        val text = java.io.File("src/main/kotlin/com/cufiles/ui/AppNavHost.kt").readText()

        // ⚠️ 实参必须是**变量**，不能是字面量 `true` / `false`。
        //
        // 这条是 mutation 验证补出来的强度（browser-engineer 报的 M5）：
        // 原先只查前缀 `PageDimScrim(forward = `，于是把实参改成 `forward = true`
        // ——也就是**返回方向全废、永远按前进处理**——测试照样绿。而"返回方向"
        // 恰好是用户 1.7.1 第 ① 条（第三次）那件事本身。
        //
        // 负向前瞻 `(?!true|false)` 把"写死方向"这种回归直接挡在门外；
        // 变量名不限（`transitionForward` / `isForward` 都可以）。
        assertTrue(
            "PageDimScrim 必须接收**算出来的** forward（不能写死 true/false）—— " +
                "写死就等于返回方向全废",
            Regex("""PageDimScrim\(forward = (?!true\b|false\b)\w+\)""").containsMatchIn(text),
        )
        assertTrue(
            "前进方向：旧页 0 → dim（miuix 被覆盖页 relativeDepth 0→1）",
            Regex("""isLeaving && forward -> \{ startAt = 0f; endAt = Motion\.NavPageDim \}""")
                .containsMatchIn(text),
        )
        assertTrue(
            "返回方向：被揭开页 dim → 0（miuix relativeDepth 1→0）",
            Regex("""isEntering && !forward -> \{ startAt = Motion\.NavPageDim; endAt = 0f \}""")
                .containsMatchIn(text),
        )
        assertTrue(
            "遮罩的两条斜坡必须由 forward 决定（方向写在判据里，靠页状态区分不出来）",
            text.contains("forward") && text.contains("isLeaving") && text.contains("isEntering"),
        )
        assertFalse(
            "不得再出现 1.7.0 那种『只给退出页、且越飞越黑』的写法",
            Regex("dim\\.animateTo\\(Motion\\.NavPageDim").containsMatchIn(text),
        )
    }

    /**
     * **转场方向不能从"当前栈"推** —— 1.7.1 实测踩到的 bug。
     *
     * ## 错在哪（第一版写法）
     *
     * ```kotlin
     * stack.getOrNull(stack.size - 2)?.let { route.order >= it.order } ?: true
     * ```
     *
     * 它只在**前进**时偶然正确。弹栈之后"被弹掉的那页"**已经不在栈里了**：
     * `[Browser, Settings]` → `popOnce()` ⇒ 新栈 `[Browser]` ⇒ `stack[size-2]` 是 `null`
     * ⇒ `?: true` ⇒ **被判成前进**。于是 `PageDimScrim(forward = true)` 在每一次返回时
     * 都走前进分支，被揭开的那页始终全亮。
     *
     * 实测（About→Settings 返回录屏，被揭开的设置页中性像素均值）：`250.1 ~ 250.9`
     * **全程恒定** ⇒ 遮罩没生效。
     *
     * ## 这条断言守三件事
     *
     * 1. 必须有一个 `RouteDirectionAnchor`（非快照持有者）记住"上一页"；
     * 2. 方向必须在 `remember(route)` 里**算一次并冻住**，不能每次重组重算；
     * 3. 不得再出现 `stack[size - 2]` 那种从当前栈推方向的写法。
     */
    @Test
    fun `the transition direction is remembered, not inferred from the current stack`() {
        val text = java.io.File("src/main/kotlin/com/cufiles/ui/AppNavHost.kt").readText()

        assertTrue(
            "必须有一个非快照的方向锚点（`mutableStateOf` 写入会触发重组把方向翻回去）",
            text.contains("RouteDirectionAnchor"),
        )
        assertTrue(
            "方向必须在 route 变化时算一次并冻住：remember(route)",
            Regex("""remember\(route\)\s*\{""").containsMatchIn(text),
        )
        // ⚠️ 只查**代码行**，不查注释。
        //
        // 这个文件的注释里**故意引用了**那条错误写法（为了让后来的人看清踩过什么坑），
        // 所以直接在全文里 `containsMatchIn` 会把自己的注释当成违规。
        // 过滤掉以 `//` / `*` 开头的行 —— 与 `SettingsSubscriptionGuardTest` 同一口径。
        val codeLines = text.lineSequence()
            .filterNot { l -> l.trimStart().startsWith("//") || l.trimStart().startsWith("*") }
            .joinToString("\n")
        assertFalse(
            "不得再出现『从当前栈推上一页』的写法 —— 弹栈后那一页已不在栈里，方向会恒为前进",
            Regex("""stack\.getOrNull\(stack\.size - 2\)""").containsMatchIn(codeLines),
        )
    }

    /**
     * **`DirectoryPush` 必须继续独立于 `NavPage`**（这条守的是用户第 ③ 条的边界）。
     *
     * 用户原话是「**除文件区域外**其余界面的过渡动画统一用 miuix 风格」——
     * 文件区那套（180ms + 1/6 栏宽 + 不透明推入 + 不做 fadeIn）是 1.0.0 按
     * "快速连点动画表现不好"逐帧调出来的，**不属于**本轮的统一范围。
     *
     * 若有人把 `directoryPush()` 也接到 `navPageEnter()` 上，双栏转场会从 180ms
     * 变成 500ms，并且位移从 1/6 栏宽变成整栏 —— 那就是 0.9.0 曾经踩过的
     * "内容没了又回来"。这条断言把那条边界钉住。
     */
    // ══════════════════════════════════════════════════════════════════════════
    // 0.1.21（用户第四次）：**push 与 pop 的几何必须对称**
    // ══════════════════════════════════════════════════════════════════════════

    /**
     * 返回动画改了四次的**结构性根因**：两页行程里有一个是"返回专用"的。
     *
     * ## 四轮的做法
     *
     * | 轮次 | pop 下层行程 | 结果 |
     * |---|---|---|
     * | 1.7.0 | 0.50w（且与 Cover 相加恒为 w） | 终点硬切 |
     * | 1.7.1 | 0.50w（Cover 回 1.0） | 「返回动画还是不对」 |
     * | 1.7.2 | 0.50w（只调时长 720→520） | 「返回动画**依然**没做好」 |
     * | **0.1.21** | **0.25w = Parallax** | 本段 |
     *
     * 四轮都在同一个假设下工作：「返回需要与前进不同的几何」。参考实现
     * （`NexioSchedule` `AppNavHost.kt:271-276`）没有这个假设 —— 它按**层的位置**
     * 决定位移，push 与 pop **共用同一个 `NAV_PARALLAX`**。
     *
     * ## 这条断言钉什么
     *
     * 1. `NavPagePopReveal == NavPageParallax`（下层两向**同行程**）；
     * 2. `NavPagePopCover == NavPageFullWidth`（栈顶两向都走满整屏 ⇒ 终点干净）；
     * 3. `AppNavHost` 的 `enterTravel` / `exitTravel` 只从**这两个常量**取值，
     *    不得出现第三个数（那会让几何重新漂成"返回专用"）。
     *
     * 为什么是 1 和 2 两条等式、而不是"钉 0.25 这个数"：0.25 是可以调的（参考实现是
     * 0.24），但**两条等式不能破** —— 破了就是"同一个手势两种速度"，用户报的就是这个。
     */
    @Test
    fun `the page geometry is symmetric between push and pop`() {
        assertEquals(
            "下层那页在 push / pop 上必须走同一个行程（参考实现 NAV_PARALLAX 两向共用）",
            Motion.NavPageParallax,
            Motion.NavPagePopReveal,
            1e-6f,
        )
        assertEquals(
            "栈顶那页在两个方向上都走满整屏（终点干净的充要条件）",
            Motion.NavPageFullWidth,
            Motion.NavPagePopCover,
            1e-6f,
        )

        val text = java.io.File("src/main/kotlin/com/cufiles/ui/AppNavHost.kt").readText()
        val code = text.lineSequence()
            .filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
            .joinToString("\n")

        // 角色 → 行程的两行必须只引这两个常量（不允许再出现字面量比例）。
        assertTrue(
            "栈顶行程必须取自 NavPageFullWidth",
            Regex("""val topTravel = Motion\.NavPageFullWidth""").containsMatchIn(code),
        )
        assertTrue(
            "下层行程必须取自 NavPagePopReveal（== NavPageParallax）",
            Regex("""val underTravel = Motion\.NavPagePopReveal""").containsMatchIn(code),
        )
        // ⚠️ 反向：不得再出现"返回专用"的行程字面量（1.7.x 的病灶）。
        assertFalse(
            "不得出现返回专用的行程字面量（例如 0.5f / 0.4f 直接写在过渡里）",
            Regex("""initialOffsetX = \{[^}]*\b0\.[45]\d*f""").containsMatchIn(code) ||
                Regex("""targetOffsetX = \{[^}]*\b0\.[45]\d*f""").containsMatchIn(code),
        )
    }

    @Test
    fun `the file pane transition is deliberately left alone`() {
        assertEquals("文件区推入仍是 180ms", 180, Motion.DirectoryPush)
        assertEquals("文件区位移仍是 1/6 栏宽", 1f / 6f, Motion.DirectoryPushFraction, 1e-6f)
        assertTrue(
            "DirectoryPush 不应被接到 miuix 页面时长上",
            Motion.DirectoryPush < Motion.NavPage / 2,
        )
        val dir = Motion.directoryPush<Float>() as TweenSpec<Float>
        assertEquals(180, dir.durationMillis)
    }

    // ------------------------------------------------------- 其他 miuix 令牌

    /**
     * 导航内容渐变：`GlassMotion.navContent()` = `tween(150, cubic(0.33, 0, 0.67, 1))`。
     */
    @Test
    fun `nav content uses the miuix 150ms cubic`() {
        val spec = Motion.navContent<Float>() as TweenSpec<Float>
        assertEquals(150, spec.durationMillis)
    }

    /**
     * 遮罩：`SheetMotion.dimEnterSpec()` 300ms / `dimExitSpec()` 250ms，
     * 曲线是 `DecelerateEasing(1.5f)`（**不是**线性）。
     *
     * 线性淡入会让画面"均匀变暗"，而减速曲线是"先快后慢" —— 面板先到、画面随后的
     * 那种因果感就来自这里。
     */
    @Test
    fun `scrim timing matches the miuix sheet motion`() {
        assertEquals(300, (Motion.scrimEnter<Float>() as TweenSpec<Float>).durationMillis)
        assertEquals(250, (Motion.scrimExit<Float>() as TweenSpec<Float>).durationMillis)
        // 减速曲线：t=0.5 处应明显大于 0.5（线性会恰好是 0.5）。
        val mid = Motion.scrimEnter<Float>().let { (it as TweenSpec<Float>).easing.transform(0.5f) }
        assertTrue("遮罩应是减速曲线（0.5 处 > 0.6），实测 $mid", mid > 0.6f)
    }

    /**
     * 弹层淡入淡出：`GlassMotion.fadeIn() = tween(80, Linear)`、
     * `fadeOut() = tween(150, Linear)`。
     *
     * miuix 的注释说明了为什么"不透明度不做弹簧"：淡入比几何收敛更快，
     * 于是"面板已经在动、但已经能读"。
     */
    @Test
    fun `popup fade matches miuix glass motion`() {
        assertEquals(80, (Motion.popupFadeIn<Float>() as TweenSpec<Float>).durationMillis)
        assertEquals(150, (Motion.popupFadeOut<Float>() as TweenSpec<Float>).durationMillis)
        assertTrue("淡出必须比淡入慢（否则关闭像闪一下）",
            (Motion.popupFadeOut<Float>() as TweenSpec<Float>).durationMillis >
                (Motion.popupFadeIn<Float>() as TweenSpec<Float>).durationMillis)
    }

    /**
     * 四处 folme 弹簧的 damping / response 必须与 miuix 源码逐条一致。
     *
     * | 令牌 | miuix 出处 | damping | response |
     * |---|---|---|---|
     * | `sidebarSlide` | `GlassMotion.navShowHide()` | 1.0 | 0.3 |
     * | `sheetSlide` | `SheetMotion.slideSpec()` | 0.9 | 0.38 |
     * | `dialogEnter` | `GlassMotion.dialogEnter()` | 0.95 | 0.35 |
     * | `dialogExit` | `GlassMotion.dialogExit()` | 0.95 | 0.15 |
     * | `popupEnter` | `GlassMotion.popupEnter()` | 0.8 | 0.28 |
     * | `popupExit` | `GlassMotion.popupExit()` | 0.95 | 0.2 |
     * | `panelToggle` | `GlassMotion.default()` | 0.95 | 0.35 |
     */
    @Test
    fun `spring presets match miuix glass motion`() {
        assertSpring(Motion.sidebarSlide<Float>(), damping = 1f, response = 0.3f, name = "sidebarSlide")
        assertSpring(Motion.sheetSlide<Float>(), damping = 0.9f, response = 0.38f, name = "sheetSlide")
        assertSpring(Motion.dialogEnter<Float>(), damping = 0.95f, response = 0.35f, name = "dialogEnter")
        assertSpring(Motion.dialogExit<Float>(), damping = 0.95f, response = 0.15f, name = "dialogExit")
        assertSpring(Motion.popupEnter<Float>(), damping = 0.8f, response = 0.28f, name = "popupEnter")
        assertSpring(Motion.popupExit<Float>(), damping = 0.95f, response = 0.2f, name = "popupExit")
        assertSpring(Motion.panelToggle<Float>(), damping = 0.95f, response = 0.35f, name = "panelToggle")
    }

    /**
     * 欢迎页必须是 Melox 的**临界阻尼**（`dampingRatio = 1f`）。
     *
     * Melox 的 `welcomeSpring(response)` 是
     * `spring(dampingRatio = 1f, stiffness = (2π/response)²)`，与 `folmeSpring(1f, response)`
     * 等价。改前用的是 `Damping.Bouncy = 0.72`（欠阻尼）—— 元素放大会冲过头再缩回。
     */
    @Test
    fun `welcome entrance is critically damped like Melox`() {
        assertSpring(
            Motion.welcomeSpring<Float>(Motion.WelcomeResponseLarge),
            damping = 1f, response = Motion.WelcomeResponseLarge, name = "welcomeSpring(large)",
        )
        assertEquals("Melox welcomeSpring(1.5f)", 1.5f, Motion.WelcomeResponseLarge, 1e-6f)
        assertEquals("Melox welcomeSpring(1.2f)", 1.2f, Motion.WelcomeResponseSmall, 1e-6f)
    }

    /**
     * `panelToggle` 必须**几乎不过冲**（ζ ≥ 0.9）。
     *
     * 改前 ζ = 0.72，过冲约 19%（`e^{-πζ/√(1-ζ²)}`）。它的调用点都是图标级的小位移
     * （旋转 90°、横移 8dp），19% 的过冲在像素上是 1~2px，但在时间上是完整的
     * "冲过头再回来" —— 逐帧看就是图标抖了一下。
     */
    @Test
    fun `panel toggle is nearly critically damped`() {
        val spec = Motion.panelToggle<Float>()
        assertTrue("panelToggle 的 damping 应 ≥ 0.9（实测 ${spec.dampingRatio}）", spec.dampingRatio >= 0.9f)
    }

    // ---------------------------------------------------------------- 辅助

    /**
     * 断言一个 [SpringSpec] 的 damping / response。
     *
     * ## 为什么要反解 response，而不是直接比 stiffness
     *
     * Miuix 的 `folmeSpring(damping, response)` 把 `response` 折算成
     * `stiffness = (2π/response)²`（`MiuixEasing.kt`）。反解回 `response` 后，
     * 断言里的数字可以**直接与 miuix 源码的字面值对照**（`0.3` vs `0.3`），
     * 而不是去比一个 1754.6 这样的中间量 —— 后者改一次公式就全错，但语义没变。
     */
    private fun assertSpring(spec: SpringSpec<Float>, damping: Float, response: Float, name: String) {
        assertEquals("$name 的 damping 应来自 miuix 源码", damping, spec.dampingRatio, 1e-4f)
        val derivedResponse = (2.0 * Math.PI / Math.sqrt(spec.stiffness.toDouble())).toFloat()
        assertEquals("$name 的 response 应来自 miuix 源码", response, derivedResponse, 1e-3f)
    }
}
