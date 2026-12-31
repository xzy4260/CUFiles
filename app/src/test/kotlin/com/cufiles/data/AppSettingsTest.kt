package com.cufiles.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设置项真值源的不变式测试（1.2.0 用户第 ⑥ / ⑦ 条）。
 *
 * ## 这一组测试防的是哪几个**已经踩过 / 极易复发**的坑
 *
 * 1. **「普通字段不驱动重组」**（0.6.0 的 `GlassPreferences.enabled`）：
 *    当时它被写成普通 `@Volatile var`，改设置后界面毫无反应。这里用
 *    [observableFlowsNotifyCollectors] 钉死「订阅者**真的**收到新值」——
 *    这条断言在普通字段上必然失败，而只要它通过，`collectAsState()` 就一定能驱动重组。
 * 2. **主题挡不住系统夜间模式**：用户选「深色」而系统是浅色时，若实现里还有
 *    任何一处直接读 `isSystemInDarkTheme()` 而绕过 [ThemeMode.resolveDarkTheme]，
 *    主题就会"看着不生效"。这里穷举三档 × 系统两态 = 6 种组合。
 * 3. **`Text(maxLines = 0)` 会抛异常**：越界值一旦漏到渲染层就是**崩溃**，
 *    不是显示异常。`coerceFileNameMaxLines` 的边界因此必须穷举到
 *    `Int.MIN_VALUE` / `Int.MAX_VALUE`。
 * 4. **设置项与主题引擎漂移**：`StyleMode` 与 `ThemeKind` 是两份枚举，
 *    若有人只改一边，「暂未开发」的判定就会与真实实现不一致（用户点 MD2
 *    显示"暂未开发"，而引擎其实已经实现了 —— 或者反过来）。
 */
class AppSettingsTest {

    @After
    fun restoreDefaults() {
        // AppSettings 是全局单例：测试之间不能互相污染。
        AppSettings.reset()
    }

    // ------------------------------------------------------------ 默认值

    /**
     * 未安装 / 首次启动时的默认值。
     *
     * 「文件名最大行数默认 2」是用户第 ⑥ 条**明确写死**的，不是我们的选择；
     * 这条断言同时防止将来调默认值时顺手改坏用户已经确认过的口径。
     */
    @Test
    fun `defaults match the product spec`() {
        assertEquals(2, AppSettings.DEFAULT_FILE_NAME_MAX_LINES)
        assertEquals(2, AppSettings.fileNameMaxLines.value)
        assertEquals(LanguageMode.SYSTEM, AppSettings.languageMode.value)
        assertEquals(StyleMode.MIUIX, AppSettings.styleMode.value)
        assertEquals(ThemeMode.SYSTEM, AppSettings.themeMode.value)
    }

    /** 档位区间必须是 1..5（用户第 ⑥ 条：「1，2，3，4，5」）。 */
    @Test
    fun `file name line range is one to five`() {
        assertEquals(1, AppSettings.MIN_FILE_NAME_MAX_LINES)
        assertEquals(5, AppSettings.MAX_FILE_NAME_MAX_LINES)
    }

    // ------------------------------------------------- 越界值必须被夹住

    /**
     * `coerceFileNameMaxLines` 的边界穷举。
     *
     * 为什么值得单独测：这个值的**唯一消费方**是 `Text(maxLines = n)`。
     * Compose 的 `maxLines < 1` 直接抛 `IllegalArgumentException`，所以
     * `0` / 负数漏过去 = 一进设置页就崩。`6` / `Int.MAX_VALUE` 则会让每一行
     * 都能长到整屏，把「双栏紧凑」彻底破坏。
     */
    @Test
    fun `line count is clamped into range`() {
        assertEquals(1, coerceFileNameMaxLines(Int.MIN_VALUE))
        assertEquals(1, coerceFileNameMaxLines(-100))
        assertEquals(1, coerceFileNameMaxLines(0))
        assertEquals(1, coerceFileNameMaxLines(1))
        assertEquals(2, coerceFileNameMaxLines(2))
        assertEquals(5, coerceFileNameMaxLines(5))
        assertEquals(5, coerceFileNameMaxLines(6))
        assertEquals(5, coerceFileNameMaxLines(100))
        assertEquals(5, coerceFileNameMaxLines(Int.MAX_VALUE))
    }

    /** 写入越界值后，读回来的是夹过的合法值（而不是原样存进去）。 */
    @Test
    fun `setter clamps out of range writes`() {
        AppSettings.setFileNameMaxLines(0)
        assertEquals(1, AppSettings.fileNameMaxLines.value)

        AppSettings.setFileNameMaxLines(9)
        assertEquals(5, AppSettings.fileNameMaxLines.value)
    }

    // --------------------------------------------- 可观察性（防 0.6.0 的坑）

    /**
     * **核心断言**：四个设置项都是可观察的 —— 订阅者会收到写入后的新值。
     *
     * 这条测试在「普通字段」实现上**必然失败**（收集器只会拿到初值，
     * 之后再也不触发）。它通过就说明底层是 `MutableStateFlow`
     * （或等价的 State），`collectAsState()` 能驱动重组。
     *
     * 用 `Dispatchers.Unconfined` 而不是 `runBlocking`：Unconfined 的收集器
     * 在 `launch` 时立刻执行到第一个挂起点，于是「当前值」同步到手；
     * 之后每次 `set` 都在当前线程**同步**派发。全程无真实线程切换，
     * 测试不会 flaky，也不需要 `runTest`（本工程没有 coroutines-test 依赖）。
     */
    @Test
    fun observableFlowsNotifyCollectors() {
        val lines = mutableListOf<Int>()
        val themes = mutableListOf<ThemeMode>()
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val jobs = listOf<Job>(
            scope.launch { AppSettings.fileNameMaxLines.collect { lines += it } },
            scope.launch { AppSettings.themeMode.collect { themes += it } },
        )

        // launch 已同步跑到第一个 emit：初值必须在。
        assertEquals(listOf(2), lines)
        assertEquals(listOf<ThemeMode>(ThemeMode.SYSTEM), themes)

        AppSettings.setFileNameMaxLines(4)
        AppSettings.setThemeMode(ThemeMode.DARK)

        assertEquals("订阅者没收到新的行数 —— 底层不是可观察 State", listOf(2, 4), lines)
        assertEquals(
            "订阅者没收到新主题 —— 底层不是可观察 State",
            listOf(ThemeMode.SYSTEM, ThemeMode.DARK),
            themes,
        )

        jobs.forEach { it.cancel() }
    }

    /**
     * 写入**相同值**不应重复派发。
     *
     * `Slider` 拖拽期间 `onValueChange` 每帧都回调，而吸附到整数后相邻帧
     * 常常给出同一个档位。若每次都写 Flow，就会连带唤醒浏览器整个列表
     * （`BrowserScreen` 的 `LocalFileNameMaxLines` 订阅方）并多写一次盘 ——
     * 这正是 1.1.0 花力气清掉的那类"每帧无效工作"。
     */
    @Test
    fun `rewriting the same value does not emit twice`() {
        val seen = mutableListOf<Int>()
        val job = CoroutineScope(Dispatchers.Unconfined)
            .launch { AppSettings.fileNameMaxLines.collect { seen += it } }

        AppSettings.setFileNameMaxLines(3)
        AppSettings.setFileNameMaxLines(3)
        AppSettings.setFileNameMaxLines(3)

        assertEquals(listOf(2, 3), seen)
        job.cancel()
    }

    // ------------------------------------------------------- 主题真实生效

    /**
     * 「主题」三档对系统明暗的覆盖关系 —— **这一项必须真实生效**。
     *
     * | 设置 | 系统浅色 | 系统深色 |
     * |---|---|---|
     * | 跟随系统 | 浅 | 深 |
     * | 深色 | **深** | 深 |
     * | 浅色 | 浅 | **浅** |
     *
     * 加粗的两格是「覆盖」：它们证明用户选择能压过系统。若有人把
     * `MainActivity` 里的 `resolveDarkTheme(isSystemInDarkTheme())` 改回直接传
     * `isSystemInDarkTheme()`，这两格就会错，本测试立刻红。
     */
    @Test
    fun `theme mode overrides the system dark state`() {
        assertFalse(ThemeMode.SYSTEM.resolveDarkTheme(systemInDarkTheme = false))
        assertTrue(ThemeMode.SYSTEM.resolveDarkTheme(systemInDarkTheme = true))

        assertTrue(
            "选「深色」时系统浅色也必须渲染深色",
            ThemeMode.DARK.resolveDarkTheme(systemInDarkTheme = false),
        )
        assertTrue(ThemeMode.DARK.resolveDarkTheme(systemInDarkTheme = true))

        assertFalse(
            "选「浅色」时系统深色也必须渲染浅色",
            ThemeMode.LIGHT.resolveDarkTheme(systemInDarkTheme = true),
        )
        assertFalse(ThemeMode.LIGHT.resolveDarkTheme(systemInDarkTheme = false))
    }

    // ------------------------------------------------------------ 存档键

    /**
     * 存档键 → 枚举的还原必须**稳**：这是"重启后设置还在"的唯一通道。
     *
     * 另外三条断言钉住"坏值不崩"：存档被手工改坏（`"xx"` / `null` / 老版本键名）
     * 时必须退回默认档，而不是抛 `valueOf` 异常 —— 那会让**每次冷启动**都崩，
     * 且用户没有任何界面可以自救。
     */
    @Test
    fun `enum keys round trip and unknown keys fall back`() {
        ThemeMode.entries.forEach { mode ->
            assertEquals(mode, ThemeMode.fromKey(mode.key))
        }
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey("xx"))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromKey(""))

        LanguageMode.entries.forEach { mode ->
            assertEquals(mode, LanguageMode.fromKey(mode.key))
        }
        assertEquals(LanguageMode.SYSTEM, LanguageMode.fromKey(null))
        assertEquals(LanguageMode.SYSTEM, LanguageMode.fromKey("xx"))

        StyleMode.entries.forEach { mode ->
            assertEquals(mode, StyleMode.fromKey(mode.key))
        }
        assertEquals(StyleMode.MIUIX, StyleMode.fromKey(null))
        assertEquals(StyleMode.MIUIX, StyleMode.fromKey("xx"))
    }

    /**
     * 存档键必须是**稳定的短字符串**，且每套枚举内部互不重复。
     *
     * 它们被写进 `SharedPreferences`，一旦改名，老用户的选择就会静默失效
     * （`fromKey` 退回默认）。所以键名与枚举常量名**刻意不同**：
     * 常量名可以随代码重构而改，落盘键不行。
     *
     * 注意「`system` 既是语言的一档、也是主题的一档」**不是冲突**：
     * 三者分别存在 `language_mode` / `style_mode` / `theme_mode` 三个不同的键下，
     * 命名空间由 prefs key 提供。这里只要求**同一套枚举内**不重复 ——
     * 真正危险的正是那种重复（同一 key 下两个常量互撞 ⇒ 一个永远读不回来）。
     */
    @Test
    fun `persisted keys are stable and distinct`() {
        assertEquals("system", ThemeMode.SYSTEM.key)
        assertEquals("dark", ThemeMode.DARK.key)
        assertEquals("light", ThemeMode.LIGHT.key)

        assertEquals("system", LanguageMode.SYSTEM.key)
        assertEquals("zh_cn", LanguageMode.SIMPLIFIED_CHINESE.key)

        assertEquals("miuix", StyleMode.MIUIX.key)
        assertEquals("md3e", StyleMode.MD3E.key)
        assertEquals("md2", StyleMode.MD2.key)

        // 每套枚举内部：键必须两两不同（否则同一 prefs key 下有一个档位永远读不回来）。
        assertEquals(ThemeMode.entries.size, ThemeMode.entries.map { it.key }.distinct().size)
        assertEquals(
            LanguageMode.entries.size,
            LanguageMode.entries.map { it.key }.distinct().size,
        )
        assertEquals(StyleMode.entries.size, StyleMode.entries.map { it.key }.distinct().size)
    }

    /**
     * 四个设置项各自落在**不同的** prefs key 上。
     *
     * 这条是上一条的前提：正因为三套枚举在各自的键下，"`system` 出现两次"
     * 才不会互相覆盖。如果哪天有人把它们塞进同一个 key，这条会立刻红。
     */
    @Test
    fun `each setting owns a distinct preference key`() {
        val keys = listOf(
            AppSettings.KEY_LANGUAGE,
            AppSettings.KEY_STYLE,
            AppSettings.KEY_THEME,
            AppSettings.KEY_FILE_NAME_MAX_LINES,
        )
        assertEquals(keys.size, keys.distinct().size)
        assertTrue(keys.none { it.isBlank() })
    }

    // -------------------------------------------------- 风格：谁能真的选

    /**
     * 只有 Miuix 是已实现的风格；MD3E / MD2 必须标成未实现。
     *
     * 用户第 ⑥ 条原文：「风格（Miuix，MD3E，MD2，MD3E 和 MD2 点击后显示暂未开发）」。
     * 设置页据 [StyleMode.implemented] 决定「写入存档」还是「弹提示且不改选中态」，
     * 所以这个标志位一旦写错，用户就会进入一个**没有实现任何界面**的风格。
     */
    @Test
    fun `only miuix style is implemented`() {
        assertTrue(StyleMode.MIUIX.implemented)
        assertFalse(StyleMode.MD3E.implemented)
        assertFalse(StyleMode.MD2.implemented)
    }

    /**
     * `StyleMode` 与 `ThemeKind` 必须**同名同步**，且 `implemented` 标志与
     * 对应 `ThemeEngine.isImplemented` 一致。
     *
     * 两份枚举存在的理由不同（一个是"用户能选什么"，一个是"SDK 映射到什么"），
     * 但它们描述的**是同一件事**。这条测试把漂移直接变成编译期之外的失败：
     * 将来若真的实现了 MD2，两个 `isImplemented` 必须同时变 true，
     * 设置页的"暂未开发"也会自动消失 —— 不需要记得去改第二处。
     */
    @Test
    fun `style mode stays in sync with theme engines`() {
        StyleMode.entries.forEach { mode ->
            val kind = com.cufiles.theme.ThemeKind.valueOf(mode.name)
            val engine = com.cufiles.theme.ThemeDispatch.engineFor(kind)
            assertEquals(
                "StyleMode.${mode.name}.implemented 与 ${engine::class.simpleName}.isImplemented 不一致",
                engine.isImplemented,
                mode.implemented,
            )
        }
    }

    // --------------------------------------------------------- 版本号文本

    /**
     * 版本号的显示规整（关于页 / 侧栏都用它）。
     *
     * 读不到版本是**真实会发生的**：包正在被卸载、PM 返回 null、
     * 极少数 ROM 的 `getPackageInfo` 抛异常。此时必须显示「未知版本」而不是
     * 空白或 `null` —— 关于页上有半行空白比写明"未知"更让人怀疑装错了包。
     */
    @Test
    fun `version formatting degrades gracefully`() {
        assertEquals("1.2.0", AppInfo.formatVersion("1.2.0"))
        assertEquals(AppInfo.UNKNOWN_VERSION, AppInfo.formatVersion(null))
        assertEquals(AppInfo.UNKNOWN_VERSION, AppInfo.formatVersion("   "))
        assertEquals("1.2.0 (12)", AppInfo.formatVersion("1.2.0", 12L))
        assertEquals(AppInfo.UNKNOWN_VERSION, AppInfo.formatVersion(null, null))
        // 有名字没 code（低版本读不到 longVersionCode 时的降级）只给名字。
        assertEquals("1.2.0", AppInfo.formatVersion("1.2.0", null))
    }

    /**
     * 设置存档文件名与协议 / 授权存档**必须分开**。
     *
     * 三份存档各自独立是刻意的：清协议（未来「重新阅读协议」）不能顺手清掉设置，
     * 清设置（「恢复默认」）也不能让用户重新滚一遍协议。
     */
    @Test
    fun `settings prefs name is distinct from other stores`() {
        assertEquals("cufiles_settings", AppSettings.PREFS_NAME)
        assertFalse(AppSettings.PREFS_NAME == OnboardingStore.PREFS_NAME)
        assertFalse(AppSettings.PREFS_NAME == GrantStateStore.PREFS_NAME)
        assertFalse(OnboardingStore.PREFS_NAME == GrantStateStore.PREFS_NAME)
    }
}
