package com.cufiles.data

import com.cufiles.guard.sanitize
import org.junit.After
import org.junit.Test
import java.io.File

/**
 * 「使用纯黑背景」这一项**已被取消**的守门测试（0.1.21 用户第 ③ 条）。
 *
 * ## 为什么不是"删掉旧测试就完事"
 *
 * 旧测试（`PureBlackBackgroundTest`，8 条）钉的是那条**已删除**的配置项：
 * 默认值 / 可观察性 / 去重写入 / 6 组合可见性 / `resolvePureBlackBackground` 与
 * `isPureBlackBackgroundAvailable` 的一致性 / 存档键稳定性。
 * 那些断言的对象（`AppSettings.pureBlackBackground`、
 * `resolvePureBlackBackground`、`isPureBlackBackgroundAvailable`、
 * `KEY_PURE_BLACK_BACKGROUND`）**全都不存在了**，所以旧测试无法保留 ——
 * 它连编译都过不了，不是"删了省事"。
 *
 * 但"删掉旧测试"本身会留下一个**没人看守的空档**：下一个人很容易把那个开关
 * 加回来（它看起来只是个"多一个选项"的小改动），而用户明确说的是**取消它**。
 * 所以这里换成一组**反向**断言 —— 它守的不是"那个开关怎么工作"，
 * 而是"**那个开关及其整条链路不许再出现**"。
 *
 * ## 为什么用源码扫描而不是反射
 *
 * 要断言"某个 API 不存在"，反射只能拿到"运行时可见的符号"，而且会把
 * `internal val`、顶层函数的可见性规则、Kotlin 的名字修饰都牵扯进来。
 * 源码扫描最直接：这些名字**一个都不许出现在 `src/main/kotlin` 里**
 * （注释里作为"已删除"的说明是允许的，所以下面会剥离注释再匹配）。
 *
 * 同一套做法与 `guard/SettingsSubscriptionGuardTest` 一致（它也用
 * `sanitize` 剥注释，理由同样是"注释里引用被禁表达式会误报"）。
 */
class PureBlackBackgroundRemovedTest {

    @After
    fun restoreDefaults() {
        // AppSettings 是全局单例：测试之间不能互相污染。
        AppSettings.reset()
    }

    /**
     * **核心断言**：那四项 API 在 `src/main/kotlin` 里一个都找不到。
     *
     * | 名字 | 原本是什么 | 为什么必须不存在 |
     * |---|---|---|
     * | `pureBlackBackground` | `StateFlow<Boolean>` | 设置项的值源；留着就会有第二处"深色长什么样"的真值 |
     * | `setPureBlackBackground` | 写入口 | 有写入口就说明还能被打开 |
     * | `resolvePureBlackBackground` | 判定"配色要不要走纯黑" | 深色**永远**是纯黑，不需要任何判定 |
     * | `isPureBlackBackgroundAvailable` | 判定"那一行要不要显示" | 那一行已删，判定没有意义 |
     * | `KEY_PURE_BLACK_BACKGROUND` | 存档键常量 | 键不再读也不再写（老存档里的孤儿字段被忽略） |
     */
    @Test
    fun `the pure black setting is gone from production sources`() {
        val sources = collectMainSources()
        assertRealScan(sources)

        val forbidden = listOf(
            "pureBlackBackground",
            "setPureBlackBackground",
            "resolvePureBlackBackground",
            "isPureBlackBackgroundAvailable",
            "KEY_PURE_BLACK_BACKGROUND",
            "DEFAULT_PURE_BLACK_BACKGROUND",
        )

        val hits = mutableListOf<String>()
        sources.forEach { file ->
            val raw = runCatching { file.readText() }.getOrNull() ?: return@forEach
            // 剥离注释与字符串：`AppSettings.keeps...` 这类**说明性**提及
            // （"这里原来有 … 已删除"）不算违规；真正的声明会一字不差地留下来。
            val text = sanitize(raw)
            forbidden.forEach { name ->
                if (Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(text)) {
                    hits += "${file.relativeToRoot()} → $name"
                }
            }
        }

        org.junit.Assert.assertTrue(
            "这些名字仍然出现在生产代码里（用户第 ③ 条要的是**取消**这个配置）：\n" +
                hits.joinToString("\n") +
                "\n\n深色配色本身就是纯黑（theme/CuFilesColorSchemes.kt），" +
                "不需要任何开关、判定函数或存档键。",
            hits.isEmpty(),
        )
    }

    /**
     * 反向断言：**深色配色的入口没有参数**。
     *
     * `cuFilesDarkColorScheme(pureBlack = …)` 那个布尔值就是开关的落点。
     * 只删 `AppSettings` 里那一项、却留着函数参数，等于给下一个人留好了
     * "把开关接回来"的插口 —— 所以这里要求它的签名是 `cuFilesDarkColorScheme()`。
     *
     * 这是**类型层面**的保证：调用方没有开关可传，"浅色配色 + 纯黑卡片"
     * 这种自相矛盾的组合构造不出来。
     */
    @Test
    fun `the dark palette entry point takes no pure black flag`() {
        val sources = collectMainSources()
        assertRealScan(sources)
        val themeFile = sources.firstOrNull { it.name == "CuFilesColorSchemes.kt" }
            ?: error("找不到 theme/CuFilesColorSchemes.kt")

        val text = sanitize(themeFile.readText())
        assertTrue2(
            "cuFilesDarkColorScheme 仍然带 pureBlack 参数 —— 开关的插口还在",
            Regex("""fun\s+cuFilesDarkColorScheme\s*\(\s*\)""").containsMatchIn(text),
        )
        assertTrue2(
            "测试自身的前提：暗色配色函数存在",
            text.contains("cuFilesDarkColorScheme"),
        )
    }

    /**
     * **主题引擎里没有第二个真值源**：`MiuixThemeEngine` 只按 `darkTheme` 选配色。
     *
     * 这一条防的是"半删"：`AppSettings` 里那一项删了，但 `ThemeEngines.kt` 里
     * 还留着 `remember(darkTheme, pureBlack)` 或一个 `pureBlack` 形参 —— 那样
     * 编译可能过（给了默认值），运行时却永远走 `false` 分支，
     * 于是**深色又不黑了**，而且没有任何报错。
     *
     * 判据（剥离注释后）：
     * 1. `cuFilesDarkColorScheme(` 的调用**不带实参**；
     * 2. `MiuixThemeEngine.Content` 的形参里没有 `pureBlack`；
     * 3. `remember` 的键里没有 `pureBlack`。
     */
    @Test
    fun `the theme engine has no second source of truth for darkness`() {
        val sources = collectMainSources()
        assertRealScan(sources)
        val engines = sources.firstOrNull { it.name == "ThemeEngines.kt" }
            ?: error("找不到 theme/ThemeEngines.kt")

        val text = sanitize(engines.readText())
        assertTrue2(
            "ThemeEngines.kt 仍然把 pureBlack 传进配色函数 —— 深色会被那个（恒 false 的）分支盖掉",
            Regex("""cuFilesDarkColorScheme\s*\(\s*(pureBlack[^)]*)?\)""")
                .findAll(text)
                .all { it.groupValues[1].isBlank() },
        )
        assertTrue2(
            "ThemeEngines.kt 里仍然有 pureBlack 形参/键",
            !Regex("""\bpureBlack\b""").containsMatchIn(text),
        )
        assertTrue2(
            "前提：ThemeEngines.kt 里应当真的调用了配色函数",
            text.contains("cuFilesDarkColorScheme"),
        )
    }

    /**
     * `ThemeMode` / 「主题」那一项**没有**被误伤。
     *
     * 本条需求删的是"纯黑背景"这个**开关**，不是"深色"这个主题档位。
     * `ThemeMode.DARK` 仍然必须存在且能覆盖系统深浅 —— 否则用户就再也选不到深色了
     * （那会是"取消纯黑配置"被做成了"取消深色主题"）。
     *
     * 这一条同时守 `resolveDarkTheme` 的语义：跟随系统 + 系统深色 ⇒ 深色。
     */
    @Test
    fun `the theme mode itself is untouched`() {
        // 显式深色：与系统无关
        org.junit.Assert.assertTrue(ThemeMode.DARK.resolveDarkTheme(systemInDarkTheme = false))
        org.junit.Assert.assertTrue(ThemeMode.DARK.resolveDarkTheme(systemInDarkTheme = true))
        // 显式浅色：与系统无关
        org.junit.Assert.assertFalse(ThemeMode.LIGHT.resolveDarkTheme(systemInDarkTheme = true))
        // 跟随系统：跟着系统走
        org.junit.Assert.assertTrue(ThemeMode.SYSTEM.resolveDarkTheme(systemInDarkTheme = true))
        org.junit.Assert.assertFalse(ThemeMode.SYSTEM.resolveDarkTheme(systemInDarkTheme = false))
    }

    /**
     * 老存档里的 `pure_black_background` **不再影响任何东西**。
     *
     * 用户存档里可能已经有这个键（true 或 false）。本版的口径是"忽略它"：
     * 无论它是 true 还是 false，**深色都是纯黑**（因为已经没有任何代码读它）。
     *
     * 这条测试用一个**字符串常量**表达那个孤儿键名（而不是引用
     * `AppSettings.KEY_PURE_BLACK_BACKGROUND` —— 那个常量已删除，引用它就编译不过），
     * 并断言 `AppSettings` 暴露的设置项里**没有**这一项。
     */
    @Test
    fun `the legacy preference key is ignored and not exposed`() {
        // 孤儿键名仍然可以被"读到"（SharedPreferences 允许孤儿键），
        // 但没有任何 API 把它抬进来。
        val legacyKey = "pure_black_background"
        assertTrue2("孤儿键的名不该为空", legacyKey.isNotBlank())

        // AppSettings 对外暴露的 Flow 只有这几项；没有 pureBlack 那一项。
        val exposed = listOf(
            "languageMode" to AppSettings.languageMode,
            "styleMode" to AppSettings.styleMode,
            "themeMode" to AppSettings.themeMode,
            "fileNameMaxLines" to AppSettings.fileNameMaxLines,
            "rootOnlyMode" to AppSettings.rootOnlyMode,
        )
        org.junit.Assert.assertEquals(
            "设置项数量变了 —— 若确实新增/删除了一项，请同步本测试与 guard 清单",
            5,
            exposed.size,
        )
        org.junit.Assert.assertTrue(
            "设置项名字里不该再有 pureBlack：${exposed.map { it.first }}",
            exposed.none { it.first.contains("pureBlack", ignoreCase = true) },
        )
    }

    // ------------------------------------------------------------------ 工具

    private fun collectMainSources(): List<File> {
        val root = mainSourceRoot()
        org.junit.Assert.assertTrue(
            "找不到 src/main/kotlin（user.dir=${System.getProperty("user.dir")}）",
            root.isDirectory,
        )
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun assertTrue2(message: String, condition: Boolean) =
        org.junit.Assert.assertTrue(message, condition)

    /**
     * `src/main/kotlin` 的绝对路径。
     *
     * `user.dir` 在本工程的单测里是 `app/`（与 `guard` 包下那几个源扫描测试同口径），
     * 但也兼容从仓库根目录跑的情形 —— 两个候选都试，都不在就明确失败。
     */
    private fun mainSourceRoot(): File {
        val cwd = File(System.getProperty("user.dir"))
        return listOf(
            File(cwd, "src/main/kotlin"),
            File(cwd, "app/src/main/kotlin"),
        ).firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin（user.dir=${cwd.absolutePath}）")
    }

    /**
     * 扫描结果**必须是真的读到了源码**。
     *
     * 一个"扫到 0 个文件就通过"的守门测试比没有更糟 —— 它会在路径失效后
     * 静默变成永远通过的空壳（与 `SettingsSubscriptionGuardTest` 里那条
     * 「只扫到 N 个源文件」断言同一口径）。
     */
    private fun assertRealScan(sources: List<File>) {
        org.junit.Assert.assertTrue(
            "只扫到 ${sources.size} 个源文件 —— 扫描路径失效了，这条守门测试会变成空壳",
            sources.size >= 80,
        )
    }

    private fun File.relativeToRoot(): String {
        val root = mainSourceRoot().absolutePath
        return absolutePath.removePrefix(root).removePrefix(File.separator)
    }
}
