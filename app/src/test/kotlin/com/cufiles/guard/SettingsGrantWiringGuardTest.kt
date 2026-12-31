package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 1.5.0 用户第 ②/⑤/⑦ 条在**设置页**上的接线守门测试。
 *
 * ## 为什么这一类改动必须用源码级断言
 *
 * 本轮的三个改动都**没有运行时单测能抓**：
 *
 * | 改动 | 为什么普通单测抓不到 |
 * |---|---|
 * | 「授权」分组插在「其他」**上方** | 位置是 `LazyColumn` 里 item 的**声明顺序**，只有跑 Compose 才看得见；而本工程没有 `compose-ui-test` 依赖 |
 * | 「使用纯黑背景」的出现/消失要有动画 | 裸 `if` 与 `AnimatedVisibility` 的**渲染结果一样**，区别只在中间那 200ms；单测看不出 |
 * | 设置页返回要回侧栏展开态 | 涉及两个文件的**参数传递**，状态机的单测对"谁持有它"不可见 |
 *
 * 而这三条恰好都是**用户点名要求过、且很容易在下次重构里被改回去**的。
 * 所以这里和 `NavHostWiringGuardTest` / `SettingsSubscriptionGuardTest` 用同一手段：
 * 直接读源码做断言，并**先剥离注释与字符串**（否则注释里的示例代码会造成误判）。
 *
 * 复用 [sanitize] / [lineOf] / [callsOf] / [balancedBlock] / [callbackBlocks]：
 * 那几个工具在 `NavHostWiringGuardTest` 里是 `internal`，同包可直接用。
 * 花括号配对另写一个 [braceBlock]（`balancedBlock` 只认圆括号）。
 */
class SettingsGrantWiringGuardTest {

    // ------------------------------------------------------ ⑦ 授权分组的位置

    /**
     * 「授权」分组必须**紧贴「其他」之前**。
     *
     * 用户原话：「设置里新增授权分组**在其他分组上面**」。
     *
     * ## 为什么断言的是"顺序"而不是"存在"
     *
     * 只断言 `settings_group_grant` 出现在文件里，无法区分它被放在
     * 「个性化」上面还是「文件列表」上面 —— 而用户给的是**相对位置**
     * （"在其他分组上面"），不是绝对位置。所以这里比较三个分组标题
     * 在**已剥离注释的源码**里的下标。
     */
    @Test
    fun `the grant group sits immediately above the other group`() {
        val source = readSanitized(Sources.SETTINGS_SCREEN)

        val personalization = source.indexOf("settings_group_personalization")
        val fileList = source.indexOf("settings_group_file_list")
        val grant = source.indexOf("settings_group_grant")
        val about = source.indexOf("settings_group_about")

        listOf(
            "settings_group_personalization" to personalization,
            "settings_group_file_list" to fileList,
            "settings_group_grant" to grant,
            "settings_group_about" to about,
        ).forEach { (name, index) ->
            assertTrue(
                "$name 在 ${Sources.SETTINGS_SCREEN} 里找不到了 —— 若确实改了分组名，请同步更新本测试",
                index >= 0,
            )
        }

        assertTrue(
            buildString {
                appendLine("「授权」分组的位置不对：")
                appendLine("  个性化 第 ${lineOf(source, personalization)} 行")
                appendLine("  文件列表 第 ${lineOf(source, fileList)} 行")
                appendLine("  授权    第 ${lineOf(source, grant)} 行")
                appendLine("  其他    第 ${lineOf(source, about)} 行")
                appendLine()
                appendLine("用户原话：「设置里新增授权分组**在其他分组上面**」。")
                appendLine("正确顺序：个性化 → 文件列表 → 授权 → 其他。")
            },
            personalization < fileList && fileList < grant && grant < about,
        )
    }

    /**
     * 「授权」分组必须**真的调用** `SettingsGrantGroup`，而不是只有标题。
     *
     * 一个只有 `SmallTitle("授权")` 而没有卡片的分组，看起来像加载失败。
     */
    @Test
    fun `the grant group renders the grant section composable`() {
        val source = readSanitized(Sources.SETTINGS_SCREEN)
        assertTrue(
            "${Sources.SETTINGS_SCREEN} 里没有调用 SettingsGrantGroup( —— " +
                "「授权」分组只有一个空标题",
            Regex("""\bSettingsGrantGroup\s*\(""").containsMatchIn(source),
        )
    }

    /**
     * 三张卡片必须是**系统原生 / Shizuku / Root**，且**没有 Dhizuku**。
     *
     * 与授权页 `GrantMethodsUiTest` 对 `GRANT_METHODS_IN_UI` 的断言同一口径：
     * 枚举里保留 `DHIZUKU`（代码留给将来的安装器），但**不在 UI 上展示**。
     * 设置页若遍历 `GrantMethod.entries`，将来往枚举里加一条通道就会
     * **自动**出现在用户面前 —— 那是个危险的默认值。
     */
    @Test
    fun `the settings cards are exactly native shizuku root in that order`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)
        val declaration = Regex(
            """val\s+GrantMethodsInSettings\s*:\s*List<GrantMethod>\s*=\s*listOf\s*\((.*?)\)""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(source)

        assertNotNull(
            "${Sources.SETTINGS_GRANT} 里找不到 GrantMethodsInSettings 清单 —— " +
                "若确实改名了，请同步更新本测试",
            declaration,
        )
        val body = declaration!!.groupValues[1]
        val methods = Regex("""GrantMethod\.(\w+)""").findAll(body).map { it.groupValues[1] }.toList()

        assertEquals(
            "设置页的授权卡片清单必须恰好是 NATIVE / SHIZUKU / ROOT（顺序即降级顺序）",
            listOf("NATIVE", "SHIZUKU", "ROOT"),
            methods,
        )
        assertTrue(
            "Dhizuku 不该出现在设置页的授权分组里（用户 0.8.0 明确要求从 UI 移除）",
            methods.none { it == "DHIZUKU" },
        )
    }

    // ---------------------------------------------- ⑦ 每次进设置刷新 + 不重复授权

    /**
     * 进入设置必须刷新授权状态，且**不止一条**触发路径。
     *
     * 用户原话：「**每次进入设置时刷新检测一遍授权状态**」。
     *
     * 两条触发都是必要的，缺一条就有一种"进设置看不到真实状态"的路径：
     * - `LaunchedEffect`：进入页面（含从关于页返回 —— 那时组合重建）；
     * - `LifecycleEventEffect(...ON_RESUME)`：从系统设置 / 权限弹窗 / Shizuku App 回来。
     */
    @Test
    fun `entering settings refreshes the grant probe on both paths`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        assertTrue(
            "${Sources.SETTINGS_GRANT} 里没有 LaunchedEffect 触发的 GrantProbe.refresh —— " +
                "进入设置不会刷新授权状态",
            Regex("""GrantProbe\s*\.\s*refresh\s*\(""").containsMatchIn(source) &&
                Regex("""LaunchedEffect\s*\(""").containsMatchIn(source),
        )
        assertTrue(
            "${Sources.SETTINGS_GRANT} 里没有 ON_RESUME 复探 —— " +
                "从系统设置 / Shizuku 返回后状态不会更新",
            Regex("""LifecycleEventEffect\s*\(\s*Lifecycle\.Event\.ON_RESUME""").containsMatchIn(source),
        )
        assertTrue(
            "必须复用 GrantProbe（授权页同一个探测入口），不许另写一套探测",
            Regex("""GrantProbe\s*\.\s*refresh\s*\(""").containsMatchIn(source),
        )
    }

    /**
     * 「绝不重复授权」的闸门：**已授权时不许走到 `requestGrant`**。
     *
     * ## 这条断言钉的是用户点名的那句话
     *
     * > 「**注意不要重复授权（尤其是Shizuku）**」
     *
     * 根因不是"少判一次"，而是把"问不出来"当成了"没授权"
     * （`ShizukuGrantPolicy` 的长注释里有字节码证据：`Shizuku.requestPermission()`
     * 在客户端和服务端都没有幂等短路，只要调到就一定弹窗）。
     *
     * # ⚠️ 1.6.1 本条断言的形状改过一次（不是放松，是跟着产品行为改）
     *
     * ## 改前（1.5.0）
     *
     * 断言 `requestGrant` 落在 `is GrantAvailability.NeedsRequest -> { … }` 的
     * **块体内** —— 那时的产品行为是"只有明确未授权才发授权"。
     *
     * ## 为什么必须改（1.6.1 用户原话）
     *
     * > 「**选项都不置灰，点击授权后尝试弹出授权就行，弹不出就弹不出不用管**」
     *
     * 于是产品行为变成了"除了已授权，其余三档都试一次"。旧断言钉的
     * "只有 NeedsRequest 才发授权"**直接与用户新要求冲突**——留着它，
     * 要么测试永远是红的，要么逼着实现把 `Connecting` / `Unavailable` 两条
     * 新分支改回去（= 违背用户）。
     *
     * ## 改后（1.6.1）：钉住**更窄但更要紧**的那条不变式
     *
     * 用户那句"不重复授权"所保护的具体场景只有一个：**已经授权了还去弹窗**。
     * 所以现在断言的是——
     *
     * 1. 闸门是 `if (state is GrantAvailability.Available) { … return }` 这种
     *    **前置返回**形态（而不是 `when` 里的一个分支）；
     * 2. 闸门块体里**没有** `requestGrant` / `requestNative` /
     *    `openNativePermissionScreen`（与下一条测试同口径）；
     * 3. 闸门块体**以 `return` 结尾** —— 这是 1.6.1 结构上最关键的一点：
     *    `Available` 从"`when` 的一个分支"提升成"前置返回"，因此**后面新增任何
     *    分支都不可能落到授权调用上**。旧写法靠分支互斥，新增一档时漏一个
     *    `return` 就会穿透；
     * 4. `onGrantAction` 的块体里，`attemptGrant(method)` 必须在闸门**之后**。
     *
     * 第 3、4 条是这条测试**比 1.5.0 更强**的地方：它不再依赖"种类枚举"，
     * 而依赖控制流（早退 + 顺序）。
     */
    @Test
    fun `requestGrant is unreachable once the channel is already available`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        val requestIndex = source.indexOf("GrantProbe.requestGrant(")
        assertTrue(
            "${Sources.SETTINGS_GRANT} 里找不到 GrantProbe.requestGrant( —— " +
                "若确实换了入口，请同步更新本测试",
            requestIndex >= 0,
        )

        // ── ① 闸门必须是**前置返回**（`if (state is Available) { … return }`）
        val guardPattern = Regex("""if\s*\(\s*state\s+is\s+GrantAvailability\.Available\s*\)\s*\{""")
        val guard = guardPattern.find(source)
        assertNotNull(
            "${Sources.SETTINGS_GRANT} 里找不到 `if (state is GrantAvailability.Available) { … }` 闸门 —— " +
                "「绝不重复授权」的闸门不见了",
            guard,
        )
        val guardBlock = braceBlock(source, guard!!.range.last) ?: run {
            assertTrue("已授权闸门的花括号不配对", false)
            ""
        }

        // ── ② 闸门块内不许有任何"再来一次"的动作
        listOf("requestGrant", "requestNative", "openNativePermissionScreen").forEach { forbidden ->
            assertTrue(
                "已授权闸门里出现了 `$forbidden` —— 已授权时点卡片会**再次授权**，\n" +
                    "而用户明确要求「注意不要重复授权（尤其是 Shizuku）」。",
                !guardBlock.contains(forbidden),
            )
        }
        assertTrue(
            buildString {
                appendLine("已授权闸门没有以 `return` 早退：")
                appendLine("  ${guardBlock.trim().replace(Regex("\\s+"), " ").take(160)}")
                appendLine()
                appendLine("1.5.0 靠 `when` 分支互斥来保证「已授权不弹窗」；")
                appendLine("1.6.1 起 NeedsRequest / Connecting / Unavailable 三档都要真的试一次，")
                appendLine("于是这条不变式**只能**靠「已授权早退」来守 ——")
                appendLine("否则将来新增一档时漏判，会直接穿透到 requestGrant。")
            },
            Regex("""\breturn\b""").containsMatchIn(guardBlock),
        )

        // ── ③ 授权发起必须落在闸门**之后**（早退之后的顺序语句 = 只有 guard 为 false 才执行）
        //
        // 这是本测试的核心：**不能**用"requestGrant 在文件里的下标 > 闸门的下标"来判，
        // 因为 `attemptGrant`（真正调 requestGrant 的那个私有函数）在文件里写在
        // `onGrantAction` **前面**，下标更小、却是"闸门之后才可达"的。
        // 源码下标证明不了控制流，所以这里改成钉**调用点**：
        // `onGrantAction` 的块体里，`attemptGrant(` 必须出现在闸门之后。
        val actionFun = source.indexOf("fun onGrantAction(")
        assertTrue(
            "${Sources.SETTINGS_GRANT} 里找不到 onGrantAction( —— 点击入口被重写了？",
            actionFun >= 0,
        )
        val openBrace = source.indexOf('{', actionFun)
        val actionBody = braceBlock(source, openBrace) ?: run {
            assertTrue("onGrantAction 的花括号不配对", false)
            ""
        }
        val guardInBody = guardPattern.find(actionBody)
        val attemptInBody = Regex("""\battemptGrant\s*\(\s*method\s*\)""").find(actionBody)
        assertNotNull(
            "onGrantAction 里没有 `attemptGrant(method)` —— 点击卡片不会尝试授权了？",
            attemptInBody,
        )
        assertNotNull(
            "onGrantAction 里没有已授权闸门 —— 「注意不要重复授权」失守",
            guardInBody,
        )
        assertTrue(
            buildString {
                appendLine("`attemptGrant(method)` 出现在已授权闸门**之前**：")
                appendLine("  闸门在第 ${lineOf(actionBody, guardInBody!!.range.first)} 行（onGrantAction 内）")
                appendLine("  尝试授权在第 ${lineOf(actionBody, attemptInBody!!.range.first)} 行（onGrantAction 内）")
                appendLine()
                appendLine("Kotlin 里 `if (…已授权…) { …; return }` 之后的语句只在**未授权**时执行。")
                appendLine("把尝试授权写在闸门之前，等于「已授权也会再弹一次窗」——")
                appendLine("正是用户点名的那条「注意不要重复授权（尤其是 Shizuku）」。")
            },
            guardInBody!!.range.first < attemptInBody!!.range.first,
        )
    }

    /**
     * 已授权时**不弹窗**，且要有「无需再次授权」的提示。
     *
     * 这是上一条的正面表述：闸门块里既不能有 `requestGrant`，
     * 也不能有 `requestNative` / `openNativePermissionScreen` 这类"再来一次"的动作，
     * 并且必须给出 `settings_grant_no_repeat` 的提示文案。
     */
    @Test
    fun `the available gate never asks for a grant again`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        val guard = Regex(
            """if\s*\(\s*state\s+is\s+GrantAvailability\.Available\s*\)\s*\{""",
        ).find(source)
        assertNotNull(
            "${Sources.SETTINGS_GRANT} 里找不到 `if (state is GrantAvailability.Available) { … }` 闸门",
            guard,
        )
        val block = braceBlock(source, guard!!.range.last) ?: run {
            assertTrue("已授权闸门的花括号不配对", false)
            ""
        }

        listOf("requestGrant", "requestNative", "openNativePermissionScreen").forEach { forbidden ->
            assertTrue(
                "已授权闸门里出现了 `$forbidden` —— 已授权时点卡片会**再次授权**，\n" +
                    "而用户明确要求「注意不要重复授权（尤其是 Shizuku）」。",
                !block.contains(forbidden),
            )
        }
        assertTrue(
            "已授权闸门里应当有「已授权，无需再次授权」的提示文案（settings_grant_no_repeat）",
            block.contains("settings_grant_no_repeat"),
        )
    }

    // ---------------------------------- 1.6.1 用户「不要显示说明」+「都不置灰」

    /**
     * 三张卡片**不能**再有副标题（1.6.1 用户原话：
     * 「不要显示说明，就是比如 *不可用 · 检测到…那里*，去掉」）。
     *
     * ## 为什么这条必须用源码断言
     *
     * 用户看到的"那行灰字"来自 `BasicComponent(summary = …)`。它**不是**
     * 一个可以被单测捕获的运行时行为（本工程没有 `compose-ui-test`），
     * 而"把 summary 传回去"是下一个人最可能做的"顺手恢复信息量"操作 ——
     * 那正好会把这个反馈再犯一遍。
     *
     * 断言写成"`GrantCard` 的 `BasicComponent` 调用里 `summary = null`"，
     * 而不是"文件里没有 settings_grant_status_unavailable"：
     * 后者会误伤 `settingsSummary` —— 那个函数被刻意保留，用来
     * （a）继续覆盖"状态 → 一句话"的映射，并（b）在文档里留一条
     * 可读原因的出口。产品界面上不再调用它，测试要钉的是**界面**。
     */
    @Test
    fun `the grant cards no longer render a summary line`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        val cardCall = callsOf(source, "BasicComponent(").firstOrNull()
        assertTrue(
            "${Sources.SETTINGS_GRANT} 里找不到 BasicComponent( 调用 —— 卡片被重写了？",
            cardCall != null,
        )
        assertTrue(
            buildString {
                appendLine("授权卡片的 BasicComponent 仍在渲染副标题（summary = …）：")
                appendLine("  ${cardCall!!.trim().replace(Regex("\\s+"), " ").take(200)}")
                appendLine()
                appendLine("1.6.1 用户原话：「设置的授权里的三个不要显示说明，")
                appendLine("就是比如『不可用 · 检测到…那里』，去掉」。")
                appendLine("正确写法：`summary = null`（null 而不是空串 —— 空串仍会占一行）。")
            },
            Regex("""\bsummary\s*=\s*null""").containsMatchIn(cardCall!!),
        )
        assertTrue(
            "GrantCard 的 BasicComponent 里又调用了 settingsSummary( —— 说明行回来了",
            !Regex("""\bsummary\s*=\s*method\.settingsSummary\(""").containsMatchIn(source),
        )
    }

    /**
     * 三张卡片**都不置灰**（1.6.1 用户原话：「选项都不置灰」）。
     *
     * 两处会"看起来置灰"的写法，各自钉一条：
     * 1. `Button(enabled = …)` —— Miuix 对 disabled 的按钮施加禁用色（灰）；
     * 2. 图标块/图标的 tint 走 `disabledOnSecondaryVariant` / `surfaceContainerHigh`
     *    —— 用户看到的 Root 卡就是这个形态（灰底 + 灰钥匙）。
     */
    @Test
    fun `the grant cards are never rendered as disabled`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        val cardStart = source.indexOf("private fun GrantCard(")
        assertTrue(
            "${Sources.SETTINGS_GRANT} 里找不到 GrantCard( —— 卡片被重命名了？",
            cardStart >= 0,
        )
        val cardBody = source.substring(cardStart)

        assertTrue(
            buildString {
                appendLine("GrantCard 里仍有 `enabled = …`：")
                Regex("""\benabled\s*=\s*(\w+)""").findAll(cardBody).forEach {
                    appendLine("  ${it.value}")
                }
                appendLine()
                appendLine("1.6.1 用户原话：「选项都不置灰，点击授权后尝试弹出授权就行，")
                appendLine("弹不出就弹不出不用管」。按钮必须是**恒可点**的。")
                appendLine("重入另有用 `busy` 闸门挡（onGrantAction 顶部），不靠视觉禁用。")
            },
            !Regex("""\benabled\s*=\s*(?!true\b)\w+""").containsMatchIn(cardBody),
        )
        assertTrue(
            buildString {
                appendLine("GrantCard 里仍有禁用色：")
                Regex("""\bdisabledOnSecondaryVariant\b|\bsurfaceContainerHigh\b""")
                    .findAll(cardBody)
                    .forEach { appendLine("  第 ${lineOf(source, cardStart + it.range.first)} 行 → ${it.value}") }
                appendLine()
                appendLine("「置灰」是**控件被禁用**的语义，而这三行现在是可点的；")
                appendLine("没通的那个通道由右端的锁图标（onSurfaceVariantSummary）表达。")
            },
            !Regex("""\bdisabledOnSecondaryVariant\b|\bsurfaceContainerHigh\b""")
                .containsMatchIn(cardBody),
        )
    }

    /**
     * 复探时**不许**把三张卡一起闪成「正在连接…」（1.6.1 实机抓到的回归）。
     *
     * ## 这条是"改完才发现的"问题，不是用户原话
     *
     * 用户要的是"点击就尝试授权"。改完之后点一次 Root 卡，**三张卡**的按钮
     * 同时闪一下「正在连接…」再跳回来 —— 录屏逐帧
     * （`docs/t2-grant-card-ui-evidence/05-root-tap-silent-4frames.png`）
     * 是 `frame36「授权」→ frame37「正在连接…」→ frame60「授权」`。
     *
     * 根因：`probing` 在**每一次**复探时为真，而点卡片之后会再复探一次。
     * 于是"我自己点了一下"读起来像"整页在重连"。修法是把"首次探测"
     * 与"复探"分开：只有还没有任何结论时才画「正在连接…」。
     *
     * ## 为什么断言源码而不是渲染结果
     *
     * 这是"某个状态值在什么条件下为真"的问题，没有 `compose-ui-test` 时
     * 只能钉住表达式本身。断言写成"传给状态文案的那个参数必须由
     * `availability.isEmpty()` 收窄"，这样下一个人把它改回裸 `probing`
     * 就会红 —— 而那个改动**看起来**完全无害（甚至还"更诚实"）。
     */
    @Test
    fun `re-probing does not flash all cards into the connecting state`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        assertTrue(
            buildString {
                appendLine("GrantCard 的 firstProbe 没有用 `availability.isEmpty()` 收窄：")
                Regex("""\bfirstProbe\s*=\s*([^,\n]+)""").findAll(source).forEach {
                    appendLine("  ${it.value}")
                }
                appendLine()
                appendLine("`probing` 每次复探都为真；点一张卡后父级会复探一次，")
                appendLine("于是三张卡同时闪「正在连接…」—— 用户点了一个 Root，")
                appendLine("另外两张状态根本没变的卡也跟着闪。")
                appendLine("正确写法：`firstProbe = probing && availability.isEmpty()`。")
            },
            Regex("""\bfirstProbe\s*=\s*probing\s*&&\s*availability\s*\.\s*isEmpty\s*\(\s*\)""")
                .containsMatchIn(source),
        )

        // 状态位与按钮文案都必须吃 firstProbe（而不是裸 probing）。
        listOf("settingsStatusKind", "actionLabel").forEach { fn ->
            val call = Regex("""\b$fn\s*\(([^)]*)\)""").find(source)
            assertNotNull("$fn 的调用点不见了", call)
            assertTrue(
                "$fn 的调用仍传了 `probing` —— 复探会再次让卡片闪「正在连接…」",
                !Regex("""\bprobing\b""").containsMatchIn(call!!.groupValues[1]),
            )
            assertTrue(
                "$fn 的调用没有传 `firstProbe` —— 首次探测时卡片不会显示「正在检测」",
                Regex("""\bfirstProbe\b""").containsMatchIn(call!!.groupValues[1]),
            )
        }
    }

    // ------------------------------- 对勾加粗 +「图标垂直居中」

    /**
     * 授权成功的对勾必须走**明显加粗**的字重，而不是库默认（Regular = 330）。
     *
     * 用户原话（1.6.1）：「**授权成功的对勾加粗**」
     * 用户原话（1.7.0）：「勾勾**进一步**加粗」 → 500 还不够，本轮提到 600。
     *
     * ## 为什么断言"来自令牌 + 下限"，而不是 `== 500` 或 `== 600`
     *
     * 字重轴是**库的契约**（`SymbolWeights` 的刻度在 0.9.5-rc03 是 150–700），
     * 下一版库可能重排；而且 600 是**当前**的手感取值，用户下一轮如果说"再粗点"
     * 它就该动。钉死数字会让每次调参都改测试，改的人还会顺手把它改回另一个死数字，
     * 「加粗」这个**语义**就在一次次调参里丢掉。
     *
     * 所以这里钉的是三件**语义**：
     * 1. 调用点传了 `weight =`，且来自 `CuSymbolWeights.CheckStrong`；
     * 2. `CheckStrong` **严格大于** `SymbolWeights.Demibold`（= 1.6.1 的 500）
     *    —— 这正是用户说的「**进一步**加粗」：相对上一轮还要更粗；
     * 3. `CheckStrong` **不超过** `SymbolWeights.Max`（700）—— 18dp 下 700 会把勾
     *    的内角糊成一团（`CuIcons.kt` 里有实机对比说明）。
     */
    @Test
    fun `the granted check mark is rendered with an emphasized weight`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        // 抓一次 `CuIcon(symbol = CuSymbols.check, …)` 调用的**实参窗口**。
        //
        // ⚠️ 不能用正则配对括号：`readSanitized` 把注释与字符串抹成空格后，
        // 实参里仍有 `MutableInteractionSource()` 这类自带 `()` 的表达式，
        // `[^)]*\)` 会在那里提前收口，于是看不到后面的 `weight =`。
        // 这里改成"从 `CuSymbols.check` 起截一个足够长的窗口"，并对窗口做断言 ——
        // 对"是否传了 weight"这个是非题已经足够，也不依赖任何排版。
        val checkAt = source.indexOf("CuSymbols.check")
        assertTrue(
            "${Sources.SETTINGS_GRANT} 里找不到 CuSymbols.check —— 已授权状态图标被换了？" +
                "若确实换了，请同步更新本测试",
            checkAt >= 0,
        )
        val checkCall = source.substring(checkAt, minOf(source.length, checkAt + 700))

        assertTrue(
            "已授权对勾没有传 `weight =` —— 画的仍是库默认 Regular(330)，即用户说的「没加粗」",
            Regex("""\bweight\s*=""").containsMatchIn(checkCall),
        )
        assertTrue(
            buildString {
                appendLine("对勾的字重必须来自令牌 `CuSymbolWeights.CheckStrong`")
                appendLine("（字重轴是库的契约，不许写魔法数）：")
                appendLine("  " + checkCall.trim().replace(Regex("\\s+"), " ").take(220))
                appendLine()
                appendLine("1.6.1 用户：「授权成功的对勾加粗」；")
                appendLine("1.7.0 用户：「勾勾进一步加粗」⇒ 相对 500 还要更粗。")
            },
            Regex("""\bweight\s*=\s*CuSymbolWeights\.CheckStrong\b""").containsMatchIn(checkCall),
        )

        // 令牌本身必须落在 (Demibold, Max] 区间 —— 语义是「比上一轮的 500 更粗，但不糊」。
        val icons = readSanitized(Sources.CU_ICONS)
        assertTrue(
            "${Sources.CU_ICONS} 里找不到 CuSymbolWeights.CheckStrong —— 字重令牌被删了？",
            Regex("""\bval\s+CheckStrong\s*:""").containsMatchIn(icons),
        )
        // ⚠️ 表达式允许**跨行**：`CheckStrong` 是
        // `(SymbolWeights.Demibold + 100f)\n    .coerceAtMost(SymbolWeights.Max)`，
        // 用 `[^\n]+` 会把 `.coerceAtMost(...)` 那一行丢掉，于是"上限"断言永远失败。
        val decl = Regex(
            """\bval\s+CheckStrong\s*:\s*Float\s*=\s*(.+?)\n\s*\n""",
            RegexOption.DOT_MATCHES_ALL,
        ).find(icons)
        assertNotNull("CheckStrong 的声明读不出来（格式变了？）", decl)
        val expr = decl!!.groupValues[1]
        assertTrue(
            buildString {
                appendLine("CheckStrong 必须建立在 `SymbolWeights.Demibold` 之上（相对语义，不是字面量）：")
                appendLine("  ${expr.trim()}")
                appendLine()
                appendLine("用户 1.7.0：「勾勾进一步加粗」—— 即相对 1.6.1 的 Demibold(500) 还要更粗。")
                appendLine("写成 `SymbolWeights.Demibold + N` 而不是 `600f`：刻度搬家时仍然正确。")
            },
            Regex("""SymbolWeights\.Demibold""").containsMatchIn(expr),
        )
        assertTrue(
            "CheckStrong 必须**不超过** SymbolWeights.Max(700) —— 18dp 下 700 会把勾的内角糊成一团",
            Regex("""\bcoerceAtMost\s*\(\s*SymbolWeights\.Max\s*\)""").containsMatchIn(expr),
        )
    }

    /**
     * 状态图标（勾 / 锁）必须与左侧图标块**同轴**：`endActions` 里要有
     * `Row(verticalAlignment = Alignment.CenterVertically)`。
     *
     * 用户原话：「**勾和锁图标的位置没有垂直居中，修复**」。
     *
     * ## 根因（按 0.9.5-rc03 字节码核实，不是猜）
     *
     * `BasicComponent` 的 `endActions` 是 `RowScope` 内容槽，而它所在的 Row 用的是
     * `Alignment.Top`（`ComponentKt` 的 measure policy 里
     * `Alignment$Companion.getTop()` 直接喂给 `RowKt.rowMeasurePolicy`）。
     * 槽内子项因此各自顶对齐：18dp 的状态图标贴着 30dp 按钮的上边缘。
     *
     * 实测（1080×2400 / 420dpi，`docs/T2-GRANT-CARD-UI.md` 的 before/after）：
     *
     * ```
     * 行1 图标块中心 y=1907.0   勾中心 y=1883.0   ← 偏上 24px（改前）
     * ```
     *
     * 授权页 `GrantScreen` 的 `endActions` 本来就写了这一层 `Row` —— 设置页当初漏了。
     * 这条测试钉的就是"别再漏一次"。
     */
    @Test
    fun `the status icon and the icon tile share one vertical axis`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        val endActions = Regex("""\bendActions\s*=\s*\{""").find(source)
        assertNotNull(
            "${Sources.SETTINGS_GRANT} 里找不到 endActions —— 卡片结构被重写了？",
            endActions,
        )
        val block = braceBlock(source, endActions!!.range.last) ?: run {
            assertTrue("endActions 的花括号不配对", false)
            ""
        }
        assertTrue(
            buildString {
                appendLine("endActions 里没有 `Row(verticalAlignment = Alignment.CenterVertically)`：")
                appendLine("  ${block.trim().replace(Regex("\\s+"), " ").take(180)}")
                appendLine()
                appendLine("BasicComponent 的 endActions 所在的 Row 是 `Alignment.Top`，")
                appendLine("所以槽内子项会各自顶对齐 —— 18dp 的勾贴着 30dp 按钮的上边缘，")
                appendLine("视觉上比左侧 40dp 图标块的中心高出约 24px（实机量到）。")
                appendLine("用户原话：「勾和锁图标的位置没有垂直居中，修复」。")
            },
            Regex("""\bRow\s*\(\s*verticalAlignment\s*=\s*Alignment\.CenterVertically""")
                .containsMatchIn(block),
        )
    }

    // ------------------------------------- ② 「使用纯黑背景」的出现/消失动画

    /**
     * 「使用纯黑背景」**这一项必须彻底不在设置页里**（0.1.21 用户第 ③ 条）。
     *
     * 用户原话：
     *
     * > 「**取消使用纯黑背景配置，深色直接用纯黑就行**」
     *
     * ## 这条测试的前身是「它必须有出现/消失动画」
     *
     * 1.5.0 用户第 ② 条曾经要求「主题切换深色与浅色时使用纯黑背景这个选项是瞬间
     * 出现的，没有动画，修复」—— 于是当时这里钉的是"它被 `AnimatedVisibility` 包着、
     * 不是裸 `if`、时长走 `Motion` 令牌"。
     *
     * 0.1.21 用户把**整项**取消了，所以那条断言的对象（那一行）已经不存在，
     * 硬留着会变成"断言一个不该存在的东西必须存在"—— 方向刚好相反。
     * 因此这里改成**反向**守门：**真正被渲染的代码里**不许再出现这些名字。
     *
     * ## 为什么用剥离了注释的源码，而不是原文
     *
     * 本次改动在 `SettingsScreen.kt` 里留下了大段说明性注释
     * （"这里原来有一行 `SwitchPreference`…整块删除"），原文里必然出现
     * `settings_pure_black` 这个字面量。`readSanitized` 会剥掉注释与字符串，
     * 于是"真正的代码里有没有它"才是判据 —— 这也正是本测试要问的问题。
     */
    @Test
    fun `the pure black row is gone from the settings screen`() {
        val source = readSanitized(Sources.SETTINGS_SCREEN)

        val leftovers = listOf(
            "settings_pure_black",
            "pureBlackBackground",
            "setPureBlackBackground",
            "isPureBlackBackgroundAvailable",
            "darkThemeInEffect",
        ).filter { name ->
            Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(source)
        }

        assertTrue(
            buildString {
                appendLine("${Sources.SETTINGS_SCREEN} 里仍然有「使用纯黑背景」的残留：")
                leftovers.forEach { appendLine("  · $it") }
                appendLine()
                appendLine("用户第 ③ 条要的是**取消**这个配置项（深色直接用纯黑），")
                appendLine("所以那一行、它的可见性判定、它的状态订阅都必须一起消失。")
                appendLine("只删一半的典型后果：`darkThemeInEffect` 还在但没人读 ——")
                appendLine("下一个人会以为「深色时还有一行会显隐」。")
            },
            leftovers.isEmpty(),
        )

        // 反向确认「主题」那一行**还在**：本条需求删的是纯黑开关，不是主题。
        assertTrue(
            "「主题」下拉不见了 —— 本条需求删的是纯黑开关，不是主题档位",
            source.contains("settings_theme") || source.contains("THEME_LABELS"),
        )
    }

    // ------------------------------- ⑤ 设置页返回要回侧栏展开态

    /**
     * `AppNavHost` 必须把侧栏展开态**传进** `BrowserScreen`，并**在弹栈前**恢复。
     *
     * 用户原话：
     * > 「从设置页返回回到的不是**侧边栏展开时**而是主界面，修复」
     *
     * 三条断言分别对应这条链路的三段：
     * 1. 导航层持有状态并传参（否则 `BrowserScreen` 重建时又回到 `false`）；
     * 2. 进设置时记下"当时是开着的"（否则导航层只知道"进设置前已经关掉了"）；
     * 3. 设置页 `onBack` 里**先**恢复、**再**弹栈（顺序决定返回的第一帧是否已展开）。
     */
    @Test
    fun `the nav host owns the sidebar state and restores it before popping`() {
        val navHost = readSanitized(Sources.NAV_HOST)

        // ① 传参：`BrowserScreen(... sidebarOpen = …, onSidebarOpenChange = … )`。
        val browserCalls = callsOf(navHost, "BrowserScreen(")
        assertTrue(
            "${Sources.NAV_HOST} 里找不到 BrowserScreen( 调用 —— 导航图被重写了？",
            browserCalls.isNotEmpty(),
        )
        val browserCall = browserCalls.first()
        assertTrue(
            "BrowserScreen(...) 没有传 `sidebarOpen =` —— 侧栏展开态仍留在页面内部，" +
                "路由切换时会丢（用户第 ⑤ 条的根因）",
            Regex("""\bsidebarOpen\s*=""").containsMatchIn(browserCall),
        )
        assertTrue(
            "BrowserScreen(...) 没有传 `onSidebarOpenChange =` —— 展开态变了导航层收不到",
            Regex("""\bonSidebarOpenChange\s*=""").containsMatchIn(browserCall),
        )

        // ② 进设置时记下意图。
        assertTrue(
            "${Sources.NAV_HOST} 里没有 `sidebarWasOpen = ` 的写入 —— " +
                "导航层无法区分「从侧栏齿轮进来」与「从别处进来」",
            Regex("""\bsidebarWasOpen\s*=""").containsMatchIn(navHost),
        )

        // ③ 设置页 onBack 里先恢复、再弹栈。
        val settingsBranch = navHost.indexOf("Route.Settings ->")
        assertTrue("Route.Settings 分支不见了", settingsBranch >= 0)
        val callStart = navHost.indexOf('(', settingsBranch)
        val callBlock = balancedBlock(navHost, callStart) ?: run {
            assertTrue("Route.Settings 分支的调用括号不配对", false)
            ""
        }
        val onBackBlocks = callbackBlocks(callBlock, "onBack")
        assertTrue(
            "Route.Settings 的调用里找不到 `onBack = { … }` 块",
            onBackBlocks.isNotEmpty(),
        )
        val body = onBackBlocks.first().second
        val restoreIndex = body.indexOf("restoreSidebarAfterSettings")
        val popIndex = body.indexOf("popOnce")
        assertTrue(
            buildString {
                appendLine("设置页的 onBack 没有调用 restoreSidebarAfterSettings()：")
                appendLine("  onBack = {${body.trim().replace(Regex("\\s+"), " ")} }")
                appendLine()
                appendLine("用户原话：「从设置页返回回到的不是侧边栏展开时而是主界面」。")
                appendLine("返回时必须先把侧栏展开态恢复回去（导航层持有它），再弹栈。")
            },
            restoreIndex >= 0,
        )
        assertTrue(
            "onBack 里必须**先** restoreSidebarAfterSettings()、**再** popOnce() —— " +
                "反过来写的话返回的第一帧仍是关着的抽屉，用户会看到它又滑入一次",
            restoreIndex < popIndex,
        )
    }

    /**
     * `BrowserScreen` 里侧栏展开态必须是**可注入**的，且写入统一走一个入口。
     *
     * 这条是上一条的另一半：导航层传了参数，页面内部必须真的用它。
     * 若有人写回 `var sidebarVisible by remember { mutableStateOf(false) }`，
     * 参数就在那儿躺着，功能却是错的（与 `NavHostWiringGuardTest` 断言 2 同一类）。
     */
    @Test
    fun `browser screen resolves the sidebar state from the injected value`() {
        val browser = readSanitized(Sources.BROWSER_SCREEN)

        assertTrue(
            "${Sources.BROWSER_SCREEN} 里没有 `sidebarOpen ?: ` 兜底 —— 传进来的展开态被忽略了",
            Regex("""\bsidebarOpen\s*:\s*""").containsMatchIn(browser) ||
                Regex("""sidebarOpen\s*\?:""").containsMatchIn(browser),
        )
        assertTrue(
            "侧栏的写入必须收敛到 `setSidebarOpen(` 这一个入口 —— " +
                "否则会有一条路径绕过导航层（例如遮罩点击关闭时状态没上报）",
            Regex("""\bsetSidebarOpen\s*\(""").containsMatchIn(browser),
        )
        // 旧写法必须彻底消失：`sidebarVisible = true/false` 的直接赋值会把状态钉在页面内部。
        assertTrue(
            buildString {
                appendLine("${Sources.BROWSER_SCREEN} 里仍有对 sidebarVisible 的直接赋值：")
                Regex("""\bsidebarVisible\s*=\s*(true|false)""").findAll(browser).forEach {
                    appendLine("  第 ${lineOf(browser, it.range.first)} 行 → ${it.value}")
                }
                appendLine()
                appendLine("直接赋值会绕过 onSidebarOpenChange，导航层收不到 —— ")
                appendLine("从设置页返回时侧栏又变回关着的（用户第 ⑤ 条）。")
            },
            !Regex("""\bsidebarVisible\s*=\s*(true|false)""").containsMatchIn(browser),
        )
    }

    // ------------------------- 1.7.1 用户「读取顺序灰色小字，去除」+「按钮颜色统一」

    /**
     * 授权分组里**不许**再出现那句「读取顺序…」的说明文字（1.7.1 用户第 ④ 条）。
     *
     * 用户原话：
     * > 「设置中授权分组还有个**读取顺序**灰色小字，去除」
     *
     * ## 这条为什么必须存在（用户已经说过**两次**了）
     *
     * 1.6.1 删了卡片上的状态说明，1.7.0 删了「仅使用 Root 权限」的副标题，
     * 但 1.5.0 留下的 `settings_grant_footer`（「读取顺序：原生 → Shizuku → Root。
     * 每一级在降级前都会先确认是否已授权…」）**一直在**。用户这一轮就是看到了它。
     *
     * 而这正是"顺手恢复信息量"最容易复发的位置：删掉一段看起来有用的说明后，
     * 下一个改这里的人会想"用户可能需要知道降级顺序"于是在分组底部又贴一句。
     * 那会第三次踩到同一个反馈。
     *
     * ## 断言口径：钉**渲染**，不钉**资源**
     *
     * `settings_grant_footer` 字符串**保留**在 `strings.xml`（与
     * `settings_root_only_summary_unavailable` 同一处理：留着是为了"原来那句
     * 去哪了"有答案可查）。所以这里断言的不是"文件里没有这个字符串名"，
     * 而是：
     * 1. 授权分组里**没有** `stringResource(R.string.settings_grant_footer)`；
     * 2. 授权分组里**没有** `Text(` 块 —— 整组只有 `SwitchPreference` +
     *    `BasicComponent`（卡片行）+ `HorizontalDivider`，任何裸 `Text` 都是
     *    "又贴了一段说明"的信号。
     *
     * 第 2 条是关键：它不依赖具体文案，将来换一句话贴上来也会红。
     */
    @Test
    fun `the grant group renders no explanatory footer text`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)

        assertTrue(
            buildString {
                appendLine("授权分组里仍在渲染 settings_grant_footer 那段说明文字：")
                Regex("""settings_grant_footer""").findAll(source).forEach {
                    appendLine("  第 ${lineOf(source, it.range.first)} 行")
                }
                appendLine()
                appendLine("用户 1.7.1 原话：「设置中授权分组还有**个读取顺序灰色小字，去除**」。")
                appendLine("分组形态必须是：SmallTitle(\"授权\") + 卡片（开关 + 三张卡），零说明文字。")
            },
            !Regex("""settings_grant_footer""").containsMatchIn(source),
        )

        // `Text(` 只允许出现在**按钮内容**里（`Button { Text(…actionLabel…) }`）。
        // 其余任何 `Text(` 都是分组里的说明文字。
        val strayTexts = Regex("""\bText\s*\(""").findAll(source).toList()
        assertTrue(
            buildString {
                appendLine("授权分组里出现了 ${strayTexts.size} 处 `Text(` —— 但只应有按钮文案那一处：")
                strayTexts.forEach { appendLine("  第 ${lineOf(source, it.range.first)} 行") }
                appendLine()
                appendLine("用户要的是「零说明文字」。卡片状态由右端的勾 / 锁图标表达（1.7.0 已定），")
                appendLine("分组底部也不该有任何 footnote 段落。")
            },
            strayTexts.size <= 1,
        )
    }

    /**
     * 三张卡的「授权」按钮**必须是同一个颜色令牌**（1.7.1 用户第 ④ 条）。
     *
     * 用户原话：
     * > 「还有**三个授权通道的授权按钮颜色统一**」
     *
     * ## 改前是什么样（实机取色，不是肉眼判断）
     *
     * 三通道同时置为未授权（`appops set … MANAGE_EXTERNAL_STORAGE deny` +
     * `kill shizuku_server`）时，1080×2400 上取按钮内部像素：
     *
     * | 卡片 | 按钮底色 | 令牌 |
     * |---|---|---|
     * | 系统原生 | `#3482FF` | `buttonColorsPrimary()` → `primary` |
     * | Shizuku | `#F0F1F3` | `buttonColors()` → `secondaryVariant` |
     * | Root | `#F0F1F3` | `buttonColors()` → `secondaryVariant` |
     *
     * 根因是 `if (needsRequest) buttonColorsPrimary() else buttonColors()`：
     * 原生通道只有 Available / NeedsRequest 两档（`NativePermissionPolicy`），
     * 所以它**永远**是主色；而 Shizuku / Root 只要不是 `NeedsRequest`
     * 就掉进次要色（中性灰），视觉上像"禁用"。
     *
     * ## 这条断言钉什么
     *
     * 1. `GrantCard` 里 `colors = ButtonDefaults.buttonColorsPrimary()`
     *    —— **没有三元分叉**；
     * 2. 文件里**没有** `ButtonDefaults.buttonColors()`（无参那次要色的那个）
     *    —— 防止将来给某一张卡单独调回次要色；
     * 3. `Button` 不传 `enabled = false` —— 不可用的 Root 卡必须**仍可点**，
     *    否则它会掉到 `disabledColor`，"统一"就成了"统一禁用"。
     */
    @Test
    fun `the three grant action buttons share one color token`() {
        val source = readSanitized(Sources.SETTINGS_GRANT)
        // 0.1.65：按钮本体抽到 ui/grant/GrantWidgets.kt（与授权页共用同一枚重做按钮），
        // 设置页只需使用共享的 GrantActionButton；颜色令牌在共享实现里统一。
        val widgets = readSanitized("com/cufiles/ui/grant/GrantWidgets.kt")

        assertTrue(
            buildString {
                appendLine("GrantCard 里没有调用共享的 `GrantActionButton(`：")
                appendLine("  ${source.lines().firstOrNull { "GrantActionButton(" in it }.orEmpty()}")
                appendLine()
                appendLine("0.1.65 起设置页与授权页必须共用同一个重做的授权按钮，")
                appendLine("三张卡的颜色 / 动画才不会各自漂移。")
            },
            Regex("""\bGrantActionButton\s*\(""").containsMatchIn(source),
        )

        assertTrue(
            buildString {
                appendLine("共享授权按钮没有用 `ButtonDefaults.buttonColorsPrimary()`：")
                Regex("""\bcolors\s*=\s*([^\n,]+)""").findAll(widgets).forEach {
                    appendLine("  ${it.value.trim()}")
                }
                appendLine()
                appendLine("用户 1.7.1：「三个授权通道的授权按钮颜色统一」。")
            },
            Regex("""ButtonDefaults\.buttonColorsPrimary\s*\(\s*\)""")
                .containsMatchIn(widgets),
        )

        assertTrue(
            buildString {
                appendLine("共享授权按钮里仍有**无参** `ButtonDefaults.buttonColors()`（次要色）：")
                Regex("""ButtonDefaults\.buttonColors\s*\(\s*\)""").findAll(widgets).forEach {
                    appendLine("  第 ${lineOf(widgets, it.range.first)} 行")
                }
                appendLine()
                appendLine("次要色（`secondaryVariant` 灰底）在一列三个同构按钮里读起来像「禁用」，")
                appendLine("与 1.6.1 已定的「选项都不置灰」自相矛盾。")
            },
            !Regex("""ButtonDefaults\.buttonColors\s*\(\s*\)""").containsMatchIn(widgets),
        )

        // 颜色统一**不许**靠"把不可用档画成禁用色"实现（见 1.6.1 的那条守卫）。
        assertTrue(
            "按钮颜色统一不能靠 disabled：GrantCard 里不许传 `enabled = false`",
            !Regex("""\benabled\s*=\s*false""").containsMatchIn(source),
        )
    }

    // ------------------------------------------------------------------ 工具

    private object Sources {
        const val SETTINGS_SCREEN = "com/cufiles/ui/settings/SettingsScreen.kt"
        const val SETTINGS_GRANT = "com/cufiles/ui/settings/SettingsGrantSection.kt"
        const val CU_ICONS = "com/cufiles/ui/components/CuIcons.kt"
        const val NAV_HOST = "com/cufiles/ui/AppNavHost.kt"
        const val BROWSER_SCREEN = "com/cufiles/ui/browser/BrowserScreen.kt"
    }

    /** 与 `NavHostWiringGuardTest` 同口径（`user.dir` 在单测里是 `app/`）。 */
    private fun mainSourceRoot(): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin"),
            File(cwd, "app/src/main/kotlin"),
        )
        val hit = candidates.firstOrNull { it.isDirectory }
        assertTrue(
            "找不到 src/main/kotlin；试过：" + candidates.joinToString { it.absolutePath },
            hit != null,
        )
        return hit!!.absolutePath
    }

    private fun readRaw(relative: String): String {
        val file = File(mainSourceRoot(), relative)
        assertTrue("找不到源文件：${file.absolutePath}", file.isFile)
        return file.readText()
    }

    private fun readSanitized(relative: String): String = sanitize(readRaw(relative))

    /**
     * 从 [openBraceIndex] 处的 `{` 开始，返回**含花括号本身**的配对块；不配对时返回 `null`。
     *
     * 为什么不复用 `NavHostWiringGuardTest.balancedBlock`：那个函数的参数名与语义都是
     * **圆括号**（`source[openParenIndex] != '('` 直接返回 null）。拿它来配花括号会
     * 永远返回 `null`，然后被 `?: run { assertTrue(...); "" }` 吞成一句"括号不配对"的
     * 假失败 —— 而失败信息会指向完全错误的行。所以这里另写一个只做花括号的版本。
     *
     * 前提同样是**已剥离**的源码：注释与字符串已被抹成空格，括号计数不会被干扰。
     */
    private fun braceBlock(source: String, openBraceIndex: Int): String? {
        if (openBraceIndex !in source.indices || source[openBraceIndex] != '{') return null
        var depth = 0
        for (k in openBraceIndex until source.length) {
            when (source[k]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(openBraceIndex, k + 1)
                }
            }
        }
        return null
    }
}
