package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **「默认值陷阱」守门测试**（0.1.23 用户第 ③ 条副产物）。
 *
 * ## 这个文件为什么存在（一次真实的静默失败）
 *
 * 用户 0.1.23 第 ③ 条说：*「向右滑动点击编辑图标后**直接弹出编辑网络存储**，去掉中间页」*。
 * 定位后发现"中间页"不是任何一张界面，而是 **`CuSidebar` 的一个参数从来没人接线**：
 *
 * ```kotlin
 * // SidebarScreen.kt（改前）
 * onEditRemoteStoreDirect: (RemoteConfig) -> Unit = onEditRemoteStore,
 * ```
 *
 * 它的默认值是**另一个回调**，作者写下它时的意图是好的
 * （"忘了接线的话至少退化到动作面板，总比点了没反应好"），但后果是：
 *
 * | 特征 | 后果 |
 * |---|---|
 * | **编译通过** | 少传一个参数不是错误 |
 * | **运行不报错** | 默认值是一个合法的、能干活的回调 |
 * | **点了行为不对** | 右滑「编辑」→ 弹动作面板 → 用户还要再点一次 |
 *
 * 这一条被用户当成 bug 报上来了（"去掉中间页"）。而同一轮修它时又发现**第二个**：
 *
 * ```kotlin
 * onDeleteRemoteStore: (RemoteConfig) -> Unit = {},   // 纯 no-op
 * ```
 *
 * 这个更糟 —— 它有默认值、也接得上，但**默认值是空实现**：右侧滑出「删除」、
 * 点下去**什么都不发生、也不报错**。如果这一轮只顾着按用户要求把编辑弹窗里的
 * 删除按钮删掉，而不补这条接线，**删除功能就整体消失了**（用户要的是
 * "编辑弹窗里不该有删除"，不是"不要删除"）。
 *
 * ## 所以本测试钉两件事
 *
 * | 断言 | 禁的是 | 失败时的用户症状 |
 * |---|---|---|
 * | [host parameters do not default to another parameter] | `f: T = g`（默认值是**另一个参数**） | 调用点少传一个参数 ⇒ 跑了另一个动作（"点了做了别的事"） |
 * | [nothing defaults to an empty callback] | `f: (…) -> Unit = {}`（默认值是**空实现**） | 调用点少传一个参数 ⇒ **点了没反应、不报错** |
 *
 * ## 为什么"空实现默认值"要单列（而不是并进第一条）
 *
 * 它们**不是**同一个坑：
 * - `= 另一个参数` 会让**错误的行为**发生（更难查：看起来"有反应"）；
 * - `= {}` 会让**没有任何行为**发生（相对好查，但一样是静默失败）。
 *
 * 两条分开报，失败信息才能指向正确的修法。
 *
 * ## 允许的例外（白名单，逐条给出理由）
 *
 * 不是所有 `= {}` 都是陷阱 —— 只有当"漏传"的后果**不可接受**时才是。
 * 白名单每一条都必须写清"为什么这里漏传是安全的"，否则下一个人会
 * 直接往白名单里加条目来过关（那样这个守门就废了）。
 *
 * 与 `SkeletonConsistencyGuardTest` / `NavHostWiringGuardTest` /
 * `SettingsSubscriptionGuardTest` 同一套路数：**读源码 + 正则 + `sanitize()`**，
 * 不组合、不渲染、不需要设备。
 */
class DefaultCallbackGuardTest {

    // ════════════════════════════════════════════════════════════════
    //  0. 公共工具（与其余三个 guard 同源）
    // ════════════════════════════════════════════════════════════════

    /** 收集 `src/main/kotlin` 下所有 `.kt`。 */
    private fun mainSources(): List<File> {
        val cwd = File(System.getProperty("user.dir"))
        val root = listOf(File(cwd, "src/main/kotlin"), File(cwd, "app/src/main/kotlin"))
            .firstOrNull { it.isDirectory }
        assertTrue("找不到 src/main/kotlin（user.dir=${cwd.absolutePath}）", root != null)
        return root!!.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    /** 相对 `src/main/kotlin` 的路径（失败信息里好读）。 */
    private fun File.rel(): String = absolutePath.substringAfter("src/main/kotlin/", absolutePath)

    /**
     * 扫描必须**真的扫到文件**。
     *
     * 一条"扫到 0 个文件就通过"的守门比没有更糟 —— 它会让所有断言永久绿。
     */
    @Test
    fun `source scan is not silently empty`() {
        val sources = mainSources()
        assertTrue("只扫到 ${sources.size} 个源文件 —— 扫描路径失效了", sources.size >= 20)
        assertTrue(
            "至少应该扫到 SidebarScreen.kt（本次事故的现场）",
            sources.any { it.name == "SidebarScreen.kt" },
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  1. 禁：默认值是**另一个参数**
    // ════════════════════════════════════════════════════════════════

    /**
     * 参数的默认值**不许是另一个参数**（`onEditRemoteStoreDirect = onEditRemoteStore`）。
     *
     * ## 为什么这条是"硬禁"而不是"建议"
     *
     * 这种写法让"忘了接线"从**编译错误**降级成**静默的行为替换**。
     * 而它对调用点是**完全不可见**的：`BrowserScreen` 的代码里一个字符都不提
     * `onEditRemoteStore`，但右滑「编辑」实际跑的就是它。
     *
     * **用户报的正是这个**："点击编辑图标后弹出一个中间页" —— 他描述的是**行为**，
     * 而行为是在一个**没写在他点的那个参数上**的地方决定的。
     *
     * ## 正确的写法是"默认值 = 显式失败"
     *
     * 应当写成一个能立刻被发现的默认值（`= {}` 至少是"没反应"，
     * 或者干脆**不给默认值**，强制调用点表态）。
     * 但**更推荐：不给默认值** —— 让编译器来守这条线，比测试守更早、更便宜。
     */
    @Test
    fun `host parameters do not default to another parameter`() {
        val violations = mutableListOf<String>()
        mainSources().forEach { f ->
            violations += defaultsToAnotherParam(sanitize(f.readText()), f.rel())
        }
        assertTrue(
            buildString {
                appendLine("参数的默认值是**另一个参数** —— 这会让「忘了接线」变成静默的行为替换：")
                violations.forEach { appendLine("  $it") }
                appendLine()
                appendLine("  · 为什么危险：调用点少传这个参数时，编译通过、运行不报错，")
                appendLine("    但用户点下去会跑到**另一个动作**上（0.1.23「右滑编辑弹出中间页」就是这么来的）。")
                appendLine("  · 修法（优先级从高到低）：")
                appendLine("      1. **删掉默认值** —— 让编译器强制每个调用点表态（最好）；")
                appendLine("      2. 默认值改成 `{}` 并在 KDoc 里写明「未接线时该动作不可用」；")
                appendLine("      3. 确实需要「退化到另一个入口」时，给它一个**独立命名**的函数")
                appendLine("         （`fallbackToActionsPanel()`），让「这是退化」在调用点可读，")
                appendLine("         而不是直接绑定另一个参数名。")
                appendLine("  · 不允许：无条件加进本测试白名单 —— 白名单只收「漏传后果可接受」的条目。")
            },
            violations.isEmpty(),
        )
    }

    /**
     * 纯函数：找出"默认值是另一个参数"的参数声明。
     *
     * 匹配形态（跨行、容忍注解与可见性修饰）：
     * ```
     * onEditRemoteStoreDirect: (RemoteConfig) -> Unit = onEditRemoteStore,
     * ```
     */
    private fun defaultsToAnotherParam(src: String, path: String): List<String> {
        val pattern = Regex(
            """(?m)^[ \t]*(?:@\w+(?:\([^)]*\))?\s*)*""" +           // 可选注解
                """([a-zA-Z_]\w*)\s*:\s*""" +                        // 参数名
                """(\([^)]*\)|[A-Za-z_][\w.<>?]*)\s*""" +            // 类型
                """->\s*""" +                                        // 箭头（函数类型）
                """[A-Za-z_][\w.<>?]*\s*""" +                        // 返回类型
                """=\s*([a-zA-Z_]\w*)\s*,?\s*$""",                   // ★ 默认值是**一个标识符**
        )
        return pattern.findAll(src).mapNotNull { m ->
            val name = m.groupValues[1]
            val default = m.groupValues[3]   // 第 2 组是**类型**，第 3 组才是默认值
            // 排除"默认值是常量/对象"的情况（它们不是"另一个参数"）：
            // 只有当 default 与 signature 里出现过的另一个参数名相同才报。
            // 必须真的是**另一个参数的参数名**：即源码里存在 `(, default:` 或 `(default:` 的声明，
            // 而不是类型表达式里恰好出现的标识符（例如 `() -> Long` 里的 `Long`）。
            val isParamLike = Regex("""[(,]\s*$default\s*:""").find(src) != null
            if (!isParamLike || name == default) return@mapNotNull null
            val line = src.substring(0, m.range.first).count { it == '\n' } + 1
            "$path:$line  参数 `$name` 的默认值是另一个参数 `$default`"
        }.toList()
    }

    // ════════════════════════════════════════════════════════════════
    //  2. 禁：默认值是**空实现**（除白名单）
    // ════════════════════════════════════════════════════════════════

    /**
     * `(…) -> Unit = {}` 的默认值必须逐个登记在 [EmptyCallbackAllowlist]。
     *
     * ## 为什么这条不能一刀切禁掉
     *
     * `= {}` 在**组件库**里是完全合理的：一个纯展示组件不该强制调用方传
     * "点击时做什么"，`onClick: () -> Unit = {}` 让预览/单测不必写噪声。
     *
     * 但它在**业务宿主**里是陷阱：
     * `onDeleteRemoteStore = {}` 的后果是"右侧滑出删除、点下去世界不变化"。
     *
     * 所以本测试的规则是：**允许，但必须登记**。登记时被迫回答
     * "漏传的后果为什么可以接受" —— 这个问题就能把真正的坑筛出来。
     */
    @Test
    fun `nothing defaults to an empty callback without being registered`() {
        val found = mutableListOf<String>()
        mainSources().forEach { f ->
            found += emptyCallbackDefaults(sanitize(f.readText()), f.rel())
        }
        val unregistered = found.filterNot { hit ->
            EmptyCallbackAllowlist.entries.any { allowed ->
                // `hit` 形如 "com/cufiles/ui/xxx.kt:123  参数 `p` = {}" ——
                // 白名单里的 path 是相对 `com/cufiles/` 的（短、好读），这里对齐一下。
                val relHit = hit.removePrefix("com/cufiles/")
                relHit.startsWith(allowed.path) && hit.contains("`${allowed.param}`")
            }
        }
        assertTrue(
            buildString {
                appendLine("这些回调的默认值是**空实现**（`= {}`）。")
                appendLine("漏传的后果是：**点了没反应、不报错**（比崩溃更难查 —— 崩溃至少指得出位置）。")
                unregistered.forEach { appendLine("  $it") }
                appendLine()
                appendLine("  · 若这是**纯展示组件**（不该强制调用方表态）：在")
                appendLine("    `DefaultCallbackGuardTest.EmptyCallbackAllowlist` 里登记，并写明")
                appendLine("    「漏传后果为什么可接受」。")
                appendLine("  · 若是**业务宿主**（后果 = 某个功能静默失效）：**删掉默认值**，")
                appendLine("    让编译器强制每个调用点接线。0.1.23 的 `onDeleteRemoteStore = {}`")
                appendLine("    就是后者 —— 它让「删除」整条路径静默死了，而没人发现。")
            },
            unregistered.isEmpty(),
        )
    }

    /**
     * 纯函数：找出"默认值是空实现"的回调参数。
     *
     * 匹配形态：
     * ```
     * onDeleteRemoteStore: (RemoteConfig) -> Unit = {},
     * onToast: (String) -> Unit = {},
     * ```
     */
    private fun emptyCallbackDefaults(src: String, path: String): List<String> {
        val pattern = Regex(
            """(?m)^[ \t]*([a-zA-Z_]\w*)\s*:\s*""" +
                """\([^)]*\)\s*->\s*[\w.<>?]+\s*""" +
                """=\s*\{\s*\}\s*,?\s*$""",
        )
        return pattern.findAll(src).map { m ->
            val line = src.substring(0, m.range.first).count { it == '\n' } + 1
            "$path:$line  参数 `${m.groupValues[1]}` = {}"
        }.toList()
    }

    // ════════════════════════════════════════════════════════════════
    //  3. 反例：证明守门真的会拦
    // ════════════════════════════════════════════════════════════════

    /**
     * **反例测试**：喂一段违规字符串，断言它被拦下。
     *
     * 没有这一条，就无法证明上面的正则在**变了形状的违规**上也有效 ——
     * 而"守门测试自己悄悄失效"是这类文件最常见的失败方式。
     */
    @Test
    fun `guard catches the exact 0_1_23 regression shapes`() {
        // 形状 1：0.1.23 用户第 ③ 条现场（默认值是另一个参数）
        val actualRegression = """
            fun CuSidebar(
                onEditRemoteStore: (RemoteConfig) -> Unit = {},
                onEditRemoteStoreDirect: (RemoteConfig) -> Unit = onEditRemoteStore,
            ) { }
        """.trimIndent()
        assertTrue(
            "守门没能拦住 0.1.23 的真实回归形态（默认值=另一个参数）",
            defaultsToAnotherParam(actualRegression, "probe.kt").isNotEmpty(),
        )

        // 形状 2：同一轮发现的第二个坑（默认值是空实现）
        val noOpDelete = """
            fun CuSidebar(
                onDeleteRemoteStore: (RemoteConfig) -> Unit = {},
            ) { }
        """.trimIndent()
        assertTrue(
            "守门没能拦住 0.1.23 的第二个坑（删除回调默认空实现）",
            emptyCallbackDefaults(noOpDelete, "probe.kt").isNotEmpty(),
        )

        // 形状 3：换行 / 注解 / 可见性修饰包裹时的同一个坑
        val multiline = """
            fun CuSidebar(
                @Suppress("unused")
                onDeleteRemoteStore: (RemoteConfig) -> Unit =
                    {},
            ) { }
        """.trimIndent()
        assertTrue(
            "跨行的 `=` 换行形态漏过了",
            emptyCallbackDefaults(multiline, "probe.kt").isNotEmpty(),
        )

        // 形状 4（阴性对照）：默认值是**常量/对象**的，不该被误报
        val legitDefault = """
            suspend fun measure(
                clock: () -> Long = MonotonicClock,
            ): Result { }
        """.trimIndent()
        assertEquals(
            "把「默认值是常量」误报成了「默认值是另一个参数」",
            0,
            defaultsToAnotherParam(legitDefault, "probe.kt").size,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  4. 白名单（每条必须写清理由）
    // ════════════════════════════════════════════════════════════════

    /**
     * `= {}` 的白名单。**每一条都必须回答**：漏传这个参数，后果为什么可接受？
     *
     * ⚠️ 往这里加条目之前先自问：如果这个回调永远不被接线，用户会看到什么？
     * - "什么都看不到 / 少一个可选提示" ⇒ 可以登记；
     * - "某个功能点了没反应 / 某条路径永远走不到" ⇒ **不许登记**，去把默认值删掉。
     */
    private object EmptyCallbackAllowlist {
        data class Entry(val path: String, val param: String, val why: String)

        val entries: List<Entry> = listOf(
            // ── 侧栏（`CuSidebar`）的五个网络存储回调 ──────────────────────
            //
            // ⚠️ 这一组**不是**"纯展示组件"，按上面的自问本该去删默认值。
            // 之所以登记，是因为**它们的默认值有一个真实存在的合法用途**：
            // 侧栏可以在"还没有网络存储功能"的宿主里被复用（预览 / 单测 /
            // 未来的极简入口），那些宿主不该被强迫拼五个空 lambda。
            //
            // **但代价必须记在这里**：这五个参数里，`onDeleteRemoteStore` 与
            // `onEditRemoteStoreDirect` 这一轮**真的出过事故**（0.1.23 第 ③ 条）——
            // 它们当时都没接线，用户看到的是"右滑编辑弹中间页"与"点删除没反应"。
            // 现在唯一调用点 `BrowserScreen` 已**全部显式接线**，并有
            // `SidebarCallbackWiringTest` 钉住"15 个参数里 14 个必须显式传"。
            //
            // 结论：**保留默认值，但由接线测试兜底**（而不是由默认值兜底）。
            Entry(
                "ui/sidebar/SidebarScreen.kt",
                "onOpenRemoteStore",
                "侧栏可在无网络存储的宿主里复用；唯一调用点 BrowserScreen 已实传，" +
                    "并由 SidebarCallbackWiringTest 钉住「显式接线」。漏传后果=点行不导航。",
            ),
            Entry(
                "ui/sidebar/SidebarScreen.kt",
                "onEditRemoteStore",
                "长按走动作面板，是备用入口；唯一调用点已实传。" +
                    "⚠️ 0.1.23 曾因同类漏传导致「右滑编辑弹中间页」。",
            ),
            Entry(
                "ui/sidebar/SidebarScreen.kt",
                "onDeleteRemoteStore",
                "⚠️ **本轮事故现场**：漏传时右滑「删除」点了没反应、不报错。" +
                    "唯一调用点 BrowserScreen:968 已实传 remote.delete()，" +
                    "并由 SidebarCallbackWiringTest 钉住。",
            ),
            Entry(
                "ui/sidebar/SidebarScreen.kt",
                "onOpenBackgroundConnection",
                "后台连接组点行：唯一调用点已实传。",
            ),
            Entry(
                "ui/sidebar/SidebarScreen.kt",
                "onDisconnectRemoteStore",
                "取消连接：唯一调用点已实传。",
            ),
            Entry(
                "ui/settings/SettingsScreen.kt",
                "onOpenAbout",
                "可选导航：漏传时「关于」那一行点了不动。属于「少一个入口」，" +
                    "不会造成「做了但没效果」。且唯一调用点 AppNavHost 已实传。",
            ),
            Entry(
                "ui/browser/BrowserScreen.kt",
                "onOpenSettings",
                "同上，可选导航入口。唯一调用点 AppNavHost 已实传。",
            ),
            Entry(
                "ui/browser/BrowserPane.kt",
                "onRequestPermission",
                "可选提示通道：漏传时权限不足的行不弹申请按钮，用户仍可从设置里授权。" +
                    "不会伪造成功。",
            ),
            Entry(
                "ui/remote/CuRemoteCredentialPopup.kt",
                "onToast",
                "纯展示外壳：漏传时少一条 Snackbar 提示。**不影响表单数据落盘**" +
                    "（保存走 handle.save）。且唯一调用点 RemoteStoreHost 已实传 toastSink。",
            ),
            Entry(
                "ui/remote/RemoteCredentialForm.kt",
                "onDismiss",
                "表单的关闭回调：漏传时保存后浮窗不自收。**数据已落盘**，" +
                    "只是要用户再点一次关闭 —— 可接受。",
            ),
            Entry(
                "ui/remote/RemoteCredentialForm.kt",
                "onToast",
                "同 CuRemoteCredentialPopup 的 onToast。",
            ),
            Entry(
                "ui/remote/RemoteStoreHost.kt",
                "onOpened",
                "0.1.24 用户第 ① 条「成功且取得可展示的目标目录后才自动关栏」的收尾动作。" +
                    "漏传的后果是**侧栏不自动关**（用户要自己点一下遮罩）—— 不是数据错、" +
                    "不是假成功，也不是静默失效的某个功能：打开本身已经完成（已导航）。" +
                    "为什么必须有默认值：`RemoteStoreController` 是**跨宿主**的公共组件，" +
                    "设置页 / 未来的极简入口**根本没有侧栏**，强迫它们传一个空 lambda 是噪声。" +
                    "唯一有侧栏的调用点（`BrowserScreen`）已实传 `setSidebarOpen(false)`；" +
                    "漏接线的可发现性是「侧栏不关」—— 一眼能看出来，不会让人误判为成功。",
            ),
            Entry(
                "data/remote/RemoteProbeRunner.kt",
                "onFinished",
                "探针完成回调：漏传时结果不回调，但探针**本身已把步骤写进 state**" +
                    "（onUpdate 逐步骤上报），UI 仍能显示。不影响探测正确性。",
            ),
        )
    }
}
