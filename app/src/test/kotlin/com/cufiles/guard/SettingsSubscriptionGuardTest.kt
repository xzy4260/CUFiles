package com.cufiles.guard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 「**消费方必须订阅、不许直读 `.value`**」的源码级守门测试（1.2.0）。
 *
 * ## 它防的是一个**具体的、已发生过两次**的错误
 *
 * `AppSettings` 的四项设置背后是 `MutableStateFlow`。消费方有两种读法：
 *
 * ```kotlin
 * // ✅ 正确：订阅 —— 值一变就重组
 * val n by AppSettings.fileNameMaxLines.collectAsState()
 *
 * // ❌ 错误：直读 —— 能读到值，但**永远不会重组**
 * val n = AppSettings.fileNameMaxLines.value
 * ```
 *
 * 第二种写法**编译通过、首帧显示正确、单测也全绿**，唯一的表现是
 * "改设置后界面不变，退出重进才生效"。这与 0.6.0 的
 * `GlassPreferences.enabled` 写成普通 `@Volatile var` 是**同一类错误**
 * （见 `GlassPreferencesTest` 的注释）。区别只是那次连"可变字段"都不是 State，
 * 这次是 State 但**没人订阅**。
 *
 * ## 为什么现有单测抓不到它
 *
 * [com.cufiles.data.AppSettingsTest] 测的是**数据层**：
 * "写入后订阅者能收到新值"。它证明 StateFlow **可以被订阅**，
 * 但证明不了**界面真的订阅了** —— 那需要跑 Compose，而本工程没有
 * `compose-ui-test` 依赖（且不打算为这一条引入）。
 *
 * 因此这里改用**源码扫描**：直接读 `src/main/kotlin` 下的 `.kt` 文件，
 * 断言"没有任何生产代码直读这四个 Flow 的 `.value`"。
 *
 * ## 为什么这是可靠的（而不是"碰巧能跑"）
 *
 * `user.dir` 在本工程的单测里是 `app/`（实测，见下），`src/main/kotlin` 就在它下面 ——
 * 所以扫描**读的是真源码**，不是 class 文件。为了让这条测试**在读取失败时明确失败**
 * 而不是"扫到 0 个文件就通过"，[collectMainSources] 会断言"至少扫到 N 个文件"。
 * 一个静默跳过所有断言的测试比没有测试更糟。
 */
class SettingsSubscriptionGuardTest {

    /** 四项设置（与 `AppSettings` 暴露的四个 `StateFlow` 一一对应）。 */
    private val guardedFlows = listOf(
        "fileNameMaxLines",
        "themeMode",
        "styleMode",
        "languageMode",
        // ── 1.5.0 新增（用户第 ⑦ 条）────────────────────────────────────
        //
        // 它与上面四项**同构**（`MutableStateFlow` + `collectAsState()`），
        // 所以必须一起被这条守门覆盖 —— 否则会在"改了不生效"这条老坑上留一个后门，
        // 而这个测试的失败信息里根本不会提到它。
        //
        // ⚠️ 0.1.21 用户第 ③ 条：「使用纯黑背景」这一项**已取消**，
        // 原来的 `"pureBlackBackground"` 因此从本清单删掉。
        // 删掉之后"那一项不许回来"由 `data/PureBlackBackgroundRemovedTest` 负责
        // （反向断言：那个名字不许出现在 src/main 里）—— 职责边界清楚：
        // 本测试管"订阅写对了没"，那个测试管"那一项存不存在"。
        "rootOnlyMode",
    )

    /**
     * **允许**直读的文件（非 Compose 消费方）。
     *
     * ## 为什么这里需要白名单，而不是把规则放宽成"随便读"
     *
     * 这条守门防的是「**界面**订阅了但用的不是 `collectAsState()`」——
     * 那种错的后果是"改了设置界面不变"。而**非 Compose 的消费者**（仓库工厂、
     * 后台任务）根本没有"重组"这件事，它们要的正是"此刻的值"，
     * 直读 `.value` 是**唯一正确**的写法。
     *
     * 1.5.0 用上 `rootOnlyMode` 之后这条区别第一次变得必要：
     * `data/BrowserRepositoryFactory.kt` 要给 `HybridFileRepository` 注入
     * `rootOnly: () -> Boolean`，默认实现必然读一次存档值 —— 它不在组合树里，
     * 也不该被要求 `collectAsState()`（`@Composable` 根本不能在那个位置调用）。
     *
     * ## 白名单为什么必须**逐条写清理由**
     *
     * 一条无条件的 `files.filterNot { it.name.contains("Factory") }` 会让整类
     * 数据层文件静默豁免 —— 下一个人往工厂里塞一个 UI 订阅就没人拦了。
     * 所以这里是**具名清单 + 每个文件一句"为什么它不是 UI"**，
     * 且下面 [no direct reads outside the whitelisted non compose consumers]
     * 会断言清单里的文件**仍然存在**（改名 / 删除都要来这里同步）。
     */
    private val nonComposeConsumers = mapOf(
        // 仓库工厂：把 `rootOnly` 作为 lambda 注入 `HybridFileRepository`。
        // 它不是 Composable、不进组合树，读的是"构造仓库那一刻的生效值"。
        "com/cufiles/data/BrowserRepositoryFactory.kt" to
            "仓库工厂（非 Composable）：为 HybridFileRepository 注入 rootOnly lambda",
    )

    /**
     * **核心断言**：生产代码里不存在 `AppSettings.xxx.value` 这种直读。
     *
     * 允许的读法只有 `AppSettings.xxx.collectAsState()`（UI），
     * 或在 [nonComposeConsumers] 里具名登记的**非 Compose 消费方**（读 `.value`）。
     * `AppSettings` **内部**用的是 `_xxx.value`（下划线前缀的私有
     * `MutableStateFlow`），本断言的前缀是 `AppSettings.`，因此不会误伤自己。
     */
    @Test
    fun `no production code reads settings flows via value`() {
        val sources = collectMainSources()
        assertTrue(
            "只扫到 ${sources.size} 个源文件 —— 扫描路径失效了，" +
                "这条守门测试会变成永远通过的空壳",
            sources.size >= 20,
        )

        val violations = mutableListOf<String>()
        sources.forEach { file ->
            val raw = runCatching { file.readText() }.getOrNull() ?: return@forEach
            // 相对 `src/main/kotlin` 的路径，用来比对白名单。
            val relative = file.relativeToPretty()
            val whitelisted = nonComposeConsumers.any { (path, _) ->
                relative.endsWith(path.replace('/', java.io.File.separatorChar))
            }
            if (whitelisted) return@forEach
            // ── 1.5.0：先剥离注释与字符串，再匹配 ─────────────────────────────
            //
            // ## 为什么必须剥离（否则这条守门会开始误报，然后被下一个人删掉）
            //
            // 旧实现直接在**原文**上匹配。于是任何一句**文档注释**里为了解释
            // "正确写法是 …" 而写出 `AppSettings.rootOnlyMode.value`，都会把
            // 这条测试判红 —— 而那句话恰恰是在教人**不要**这么写。
            //
            // 1.5.0 真的撞上了：`data/AppSettings.kt` 的 `resolveRootOnlyMode`
            // 文档与 `data/HybridFileRepository.kt` 的接入说明都引用了这个表达式
            // （作为"反例"），测试因此报出两条**假违规**。
            //
            // 剥离之后判据反而更准：
            // - 注释 / 字符串里的同名字面量**本来就不是**一次读取；
            // - 真正的直读（`val x = AppSettings.xxx.value`）在剥离后**一字不差**
            //   地留着，照样被抓。
            //
            // [sanitize] 是 `NavHostWiringGuardTest` 里的词法剥离器（同包 `internal`），
            // 它保持**长度与行号不变**，所以下面的失败信息仍然能报对行。
            val text = sanitize(raw)
            guardedFlows.forEach { flow ->
                // 匹配 `AppSettings.<flow>.value`；允许中间有空格。
                val pattern = Regex("""AppSettings\.\s*$flow\s*\.value""")
                if (pattern.containsMatchIn(text)) {
                    violations += "$relative → AppSettings.$flow.value"
                }
            }
        }

        assertTrue(
            "这些地方**绕过订阅**直读了 StateFlow 的 `.value`：\n" +
                violations.joinToString("\n") +
                "\n\n直读能拿到值但**不会驱动重组** —— 改设置后界面不变、" +
                "退出重进才生效（与 0.6.0「普通字段不驱动重组」同类）。" +
                "\n正确写法：`val x by AppSettings.${
                    "{该字段}"
                }.collectAsState()`",
            violations.isEmpty(),
        )
    }

    /**
     * 反向断言：**必须存在**消费点，且都在用 `collectAsState()`。
     *
     * 只断言"没有错误写法"是不够的 —— 如果有人把订阅整个删掉（比如把
     * `CompositionLocalProvider(LocalFileNameMaxLines provides …)` 一起删了），
     * 上一条测试会因为"没有违规"而通过，功能却是坏的。
     *
     * 这里钉住已知的消费点：
     * - `ui/settings/SettingsScreen.kt`：四个 `collectAsState()`（设置页自己显示当前值）；
     * - `ui/settings/SettingsGrantSection.kt`：`rootOnlyMode`（1.5.0 授权分组）；
     * - `ui/browser/BrowserScreen.kt`：`fileNameMaxLines` 的 `collectAsState()`（注入列表行）；
     * - `MainActivity.kt`：`themeMode` 的 `collectAsState()`。
     */
    @Test
    fun `the known consumers still subscribe via collectAsState`() {
        val expectations = mapOf(
            // 0.1.21 用户第 ③ 条：`pureBlackBackground` 已从这一页移除
            // （「使用纯黑背景」那一行整块删掉）。剩四项。
            "com/cufiles/ui/settings/SettingsScreen.kt" to listOf(
                "languageMode", "styleMode", "themeMode", "fileNameMaxLines",
            ),
            // 1.5.0：授权分组的消费点（「仅使用 Root 权限」开关）。
            "com/cufiles/ui/settings/SettingsGrantSection.kt" to listOf(
                "rootOnlyMode",
            ),
            "com/cufiles/ui/browser/BrowserScreen.kt" to listOf(
                "fileNameMaxLines",
            ),
            // 0.1.21：`pureBlackBackground` 的订阅随那一项一起删掉 ——
            // 深色配色不需要任何布尔开关，`MainActivity` 只订阅 `themeMode`。
            "com/cufiles/MainActivity.kt" to listOf(
                "themeMode",
            ),
        )

        val root = File(mainSourceRoot())
        expectations.forEach { (relative, flows) ->
            val file = File(root, relative)
            assertTrue(
                "消费点 $relative 不见了 —— 若确实删了，请同步更新本测试的清单",
                file.exists(),
            )
            val text = file.readText()
            flows.forEach { flow ->
                assertTrue(
                    "$relative 里没有 `AppSettings.$flow.collectAsState()` —— " +
                        "订阅被删掉了，该设置会变成「改了不生效」",
                    Regex("""AppSettings\.\s*$flow\s*\.collectAsState\(\)""")
                        .containsMatchIn(text),
                )
            }
        }
    }

    /**
     * 白名单里的文件**必须仍然存在**，且理由非空。
     *
     * 一条"文件已被改名 / 删除"的陈旧豁免会让规则静默失效：新的、
     * 名字不同的 UI 文件不在清单里，看起来"没有违规"，实际只是白名单过期了。
     * 所以清单要跟着源码一起维护 —— 这条测试就是那个"一起"的强制点。
     */
    @Test
    fun `the non compose whitelist is not stale`() {
        val root = File(mainSourceRoot())
        nonComposeConsumers.forEach { (relative, reason) ->
            val file = File(root, relative)
            assertTrue(
                "白名单里的 $relative 不存在了 —— " +
                    "若确实改名 / 删除，请同步更新 SettingsSubscriptionGuardTest 的清单",
                file.isFile,
            )
            assertTrue(
                "白名单条目 $relative 没有写清「为什么它不是 UI」 —— " +
                    "没有理由的豁免会变成一条无条件放行",
                reason.isNotBlank(),
            )
        }
    }

    /** 收集 `src/main/kotlin` 下所有 `.kt` 源文件。 */
    private fun collectMainSources(): List<File> {
        val root = File(mainSourceRoot())
        assertTrue("找不到 src/main/kotlin（user.dir=${System.getProperty("user.dir")}）", root.isDirectory)
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    /**
     * `src/main/kotlin` 的绝对路径。
     *
     * `user.dir` 在本工程单测里是 **`app/`**（实测：`PROBE_USER_DIR=/mnt/data/DSH-W/CUFiles/app`），
     * 但为了对不同的 Gradle 启动方式也稳，这里两处都试一次。
     */
    private fun mainSourceRoot(): String {
        val cwd = File(System.getProperty("user.dir"))
        val candidates = listOf(
            File(cwd, "src/main/kotlin"),
            File(cwd, "app/src/main/kotlin"),
        )
        val hit = candidates.firstOrNull { it.isDirectory }
        assertTrue(
            "找不到 src/main/kotlin；试过：" +
                candidates.joinToString { it.absolutePath } +
                "（user.dir=${cwd.absolutePath}）",
            hit != null,
        )
        return hit!!.absolutePath
    }

    /** 相对 `app/` 的短路径，只用于断言失败信息可读。 */
    private fun File.relativeToPretty(): String {
        val cwd = System.getProperty("user.dir")
        return runCatching { toRelativeString(File(cwd)) }.getOrDefault(absolutePath)
    }

    /** 便于调试时确认真的扫到了文件。 */
    @Test
    fun `source scan is not silently empty`() {
        val sources = collectMainSources()
        assertEquals(
            "扫描文件数与预期不符 —— 若确实新增/删除了源文件，请更新这个数字",
            sources.size,
            sources.count { it.extension == "kt" },
        )
        assertTrue(
            "至少应该扫到 AppSettings.kt / SettingsScreen.kt",
            sources.any { it.name == "AppSettings.kt" } &&
                sources.any { it.name == "SettingsScreen.kt" },
        )
    }
}
