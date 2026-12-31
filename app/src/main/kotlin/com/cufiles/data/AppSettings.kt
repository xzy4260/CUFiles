package com.cufiles.data

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 界面语言（1.2.0 用户第 ⑥ 条）。
 *
 * ## 本轮只做「保存 + 展示」，**不**切换真正的 Locale
 *
 * 用户原话：*「有语言（跟随系统和简体中文两个，后面补充）」* ——「后面补充」说明
 * 语言的实际切换是**后续**需求。真正切语言要动 `LocaleManager`（API 33+）或
 * `AppCompatDelegate.setApplicationLocales`（要引入 appcompat），两条路都会：
 * - 让 Activity 重建（`android:configChanges` 没声明 `locale`），组合树整体丢掉；
 * - 与 `rememberSaveable` 的路由、`BrowserState` 的仓库实例产生一次全量重建；
 * - 在 `minSdk 24` 上还得为 33 以下补一条完全不同的降级路径。
 *
 * 因此本轮的口径是：**选择被真实保存**（换进程、重启 App 都还在），界面在
 * 设置页用一行说明标注「切换将在后续版本生效」。这样后续接真实切换时，
 * 存档格式与 UI 都不用改，只需要在 `App.onCreate` / `MainActivity` 里读它。
 *
 * 枚举本身只存一个稳定 [key]，与显示用的中文文案解耦（文案在 `strings.xml`）。
 */
enum class LanguageMode(val key: String) {
    /** 跟随系统语言（默认）。 */
    SYSTEM("system"),

    /** 简体中文。 */
    SIMPLIFIED_CHINESE("zh_cn"),
    ;

    companion object {
        /** 按存档键还原；无法识别（老版本 / 手工改坏）时退回 [SYSTEM]。 */
        fun fromKey(key: String?): LanguageMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * 界面风格（1.2.0 用户第 ⑥ 条）。
 *
 * | 值 | 状态 | 渲染 |
 * |---|---|---|
 * | [MIUIX] | **已实现** | 真实的 Miuix 组件树（`MiuixThemeEngine`） |
 * | [MD3E] | 未实现 | 点选时提示「暂未开发」，**不改变**当前风格 |
 * | [MD2] | 未实现 | 同上 |
 *
 * [implemented] 是**产品事实**（不是运行时探测），与 `theme/ThemeDispatch` 的
 * `ThemeEngine.isImplemented` 同源；设置页据此决定某个选项是可选还是"提示未开发"。
 * 注意它与 `ThemeDispatch.kindForSdk` 的**版本闸门**是两件不同的事：
 * - 版本闸门：SDK < 33 ⇒ 整个 App 只显示占位页（设备不具备渲染能力）；
 * - 本枚举：设备能渲染 Miuix，但**引擎实现**还没写（产品进度）。
 */
enum class StyleMode(val key: String, val implemented: Boolean) {
    /** Miuix（唯一已实现的视觉语言）。 */
    MIUIX("miuix", implemented = true),

    /** Material Design 3 Expressive —— 扩展点，尚未实现。 */
    MD3E("md3e", implemented = false),

    /** Material Design 2 —— 扩展点，尚未实现。 */
    MD2("md2", implemented = false),
    ;

    companion object {
        /** 按存档键还原；无法识别时退回 [MIUIX]（唯一可用的那个）。 */
        fun fromKey(key: String?): StyleMode =
            entries.firstOrNull { it.key == key } ?: MIUIX
    }
}

/**
 * 深浅主题（1.2.0 用户第 ⑥ 条）。**这一项真实生效**。
 *
 * [resolveDarkTheme] 是整条链路唯一的判定点：`CuFilesTheme` 收一个
 * `darkTheme: Boolean`，由它把「系统深浅」按本枚举覆盖掉。因此
 * `isSystemInDarkTheme()` 只在 [SYSTEM] 这一档被采用，其余两档完全由用户说了算。
 *
 * 为什么不用 `MiuixTheme` 的 `ColorSchemeMode`：那个枚举含 4 个 Monet 档，
 * 而本项目**有意不开** Monet（见 `theme/ThemeEngines.kt` 的长注释：壁纸取色会把
 * MIUI 品牌蓝冲成灰紫）。我们的三档语义比它窄，写自己的枚举才能表达
 * 「只有跟随系统 / 深 / 浅，没有动态取色」这个产品口径。
 */
enum class ThemeMode(val key: String) {
    /** 跟随系统（默认）。 */
    SYSTEM("system"),

    /** 强制深色。 */
    DARK("dark"),

    /** 强制浅色。 */
    LIGHT("light"),
    ;

    /**
     * 按本档覆盖系统深浅。
     *
     * @param systemInDarkTheme `isSystemInDarkTheme()` 的当前值 —— **只在 [SYSTEM]
     *   档被采用**，另外两档直接忽略它。这是「主题」这一项真实生效的唯一落点。
     */
    fun resolveDarkTheme(systemInDarkTheme: Boolean): Boolean = when (this) {
        SYSTEM -> systemInDarkTheme
        DARK -> true
        LIGHT -> false
    }

    companion object {
        /** 按存档键还原；无法识别时退回 [SYSTEM]。 */
        fun fromKey(key: String?): ThemeMode =
            entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/**
 * 应用设置的真值源（1.2.0）。
 *
 * ## 为什么是 `MutableStateFlow` 而不是普通字段
 *
 * 0.6.0 的 `GlassPreferences.enabled` 最初写成普通 `@Volatile var`，后果不是崩溃，
 * 而是更隐蔽的错：**改了设置界面毫无反应**（普通字段不登记组合依赖 ⇒ 不驱动重组）。
 * 那一轮为此专门补了 `GlassPreferencesTest` 钉死「底层必须是可观察的 State」。
 *
 * 本类用 [MutableStateFlow]：既驱动 Compose 重组（`collectAsState()`），
 * 又能在**纯 JVM 单测**里直接 `value` / 收集，不依赖 Compose 运行时。
 * 每个设置项都只暴露 `StateFlow`（只读）与一个 `setXxx()` 写入口 —— 界面拿不到
 * 可变引用，也就不可能绕过落盘。
 *
 * ## 落盘
 *
 * `SharedPreferences`（`cufiles_settings`）。[install] 在 `App.onCreate` 里同步调用：
 * 文件极小、系统有缓存，与 `GrantStateStore.restore` 同级开销；同步读是为了让
 * **首帧**就用上用户的主题选择（异步读会让深色用户先看到一帧浅色）。
 *
 * [install] 之前的读值是安全的：每个 Flow 的初值都是**默认值**，不会抛、不会是 0。
 * 这一点对 `AppSettingsTest` 与 Compose 预览都成立。
 */
object AppSettings {

    /** 设置存档文件名（与协议存档 / 授权存档分开，互不干扰）。 */
    const val PREFS_NAME = "cufiles_settings"

    const val KEY_LANGUAGE = "language_mode"
    const val KEY_STYLE = "style_mode"
    const val KEY_THEME = "theme_mode"
    const val KEY_FILE_NAME_MAX_LINES = "file_name_max_lines"
    private const val KEY_LIGHT_RENDERING = "light_rendering"
    private var lightByDefault = false
    var lightRendering by mutableStateOf(false)
        private set

    fun updateLightRendering(enabled: Boolean) {
        lightRendering = enabled
        prefs?.edit()?.putBoolean(KEY_LIGHT_RENDERING, enabled)?.apply()
    }

    /*
     * ⚠️ 0.1.21 用户第 ③ 条「取消使用纯黑背景配置，深色直接用纯黑就行」：
     * 原来这里还有一个 `KEY_PURE_BLACK_BACKGROUND = "pure_black_background"`
     * 与 `DEFAULT_PURE_BLACK_BACKGROUND` —— **已删除**。
     *
     * 老用户的 `SharedPreferences("cufiles_settings")` 里那个键**仍然存在**，
     * 但我们不再读它、也不再写它（"字段可保留但不再读"）。它既不会让 App 崩
     * （`SharedPreferences` 允许有孤儿键），也不会被 `reset()` 之外的东西清理；
     * 下次哪一轮真要清，写一行 `edit().remove("pure_black_background")` 即可，
     * 不需要恢复这个常量。
     */

    /**
     * 「仅使用 Root 权限」（1.5.0 用户第 ⑦ 条）。
     *
     * **键名一旦发布就不能再改**：改了老用户的选择会静默失效
     * （[install] 读不到 → 退回默认 `false`）。
     */
    const val KEY_ROOT_ONLY_MODE = "root_only_mode"

    /** 文件名最大行数默认值：用户第 ⑥ 条明确「默认 2」。 */
    const val DEFAULT_FILE_NAME_MAX_LINES: Int = 2

    /** 下限：1 行（等于回到旧版单行行为）。 */
    const val MIN_FILE_NAME_MAX_LINES: Int = 1

    /** 上限：5 行。 */
    const val MAX_FILE_NAME_MAX_LINES: Int = 5

    /** 存档句柄；`null` 表示尚未 [install]（或存档不可用）。 */
    @Volatile
    private var prefs: SharedPreferences? = null

    /**
     * 「仅使用 Root 权限」默认值：**关**。
     *
     * 默认关是硬要求：打开它意味着放弃「原生 → Shizuku → Root」的降级链，
     * 只在 Root 通道上读取。绝大多数用户没有 Root，默认打开会让所有人一进
     * 应用就读不出目录 —— 这不是一个可以"猜"的默认值。
     */
    const val DEFAULT_ROOT_ONLY_MODE: Boolean = false

    private val _languageMode = MutableStateFlow(LanguageMode.SYSTEM)
    private val _styleMode = MutableStateFlow(StyleMode.MIUIX)
    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    private val _fileNameMaxLines = MutableStateFlow(DEFAULT_FILE_NAME_MAX_LINES)
    private val _rootOnlyMode = MutableStateFlow(DEFAULT_ROOT_ONLY_MODE)

    /** 界面语言（当前只保存不生效，见 [LanguageMode] 的注释）。 */
    val languageMode: StateFlow<LanguageMode> = _languageMode.asStateFlow()

    /** 界面风格（MD3E / MD2 尚未实现，设置页会拦下并提示）。 */
    val styleMode: StateFlow<StyleMode> = _styleMode.asStateFlow()

    /** 深浅主题（**真实生效**）。 */
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    /**
     * 文件名 / 文件夹名在列表里最多显示几行（1..5，默认 2）。**真实生效**。
     *
     * `BrowserScreen` 把它经 `CompositionLocal` 注入到两栏列表行里
     * （`BrowserPane` 的两处 `maxLines`）。取 `StateFlow` 而不是 `State<Int>`
     * 是为了让 `data/` 层不依赖 Compose 运行时 —— 消费方用
     * `collectAsState().value` 拿到的就是同一份可观察状态。
     */
    val fileNameMaxLines: StateFlow<Int> = _fileNameMaxLines.asStateFlow()

    /*
     * 0.1.21 用户第 ③ 条「取消使用纯黑背景配置，深色直接用纯黑就行」：
     *
     * 这里原来有一个 `val pureBlackBackground: StateFlow<Boolean>`（1.3.0 加的）
     * 与写入函数 `fun setPureBlackBackground(…)`。两者**已删除**。
     *
     * 「深色是不是纯黑」不再是一个设置项：深色配色**本身就是纯黑**，
     * 不需要任何开关、不需要 `resolvePureBlackBackground` 之类的纯函数、
     * 也不需要 `MainActivity` 订阅一个布尔值。
     */

    /**
     * 「仅使用 Root 权限」（1.5.0 用户第 ⑦ 条）。**真实生效**（由仓库层消费）。
     *
     * ## 用户原话
     *
     * > 「里面第一个是**仅使用Root权限胶囊开关**（**当Root权限授予时可操作，
     * > 没有时此项置灰并且是关状态**）… 并采取混合读取架构（**开启仅Root除外**），
     * > 默认系统原生读取，读不到或未授权用Shizuku读，读不到或未授权用Root读」
     *
     * ## 「存档值 ≠ 生效值，中间隔一个纯函数」的职责切分
     *
     * 本字段**只**回答"用户勾没勾"（持久化）。"勾了算不算数"取决于
     * **此刻设备有没有 Root** —— 那是运行时事实，`data/` 层不该自己去探测
     * （`su` 要 fork 子进程，一次几百毫秒）。所以：
     *
     * - **存档值**：本字段（原样保留，切到没 Root 的设备上也不清空）；
     * - **生效值**：调用方把本值 + `rootAvailable` 一起交给
     *   [resolveRootOnlyMode]，那是**唯一的判定函数**；
     * - **可见的开关状态**：设置页用同一个 [resolveRootOnlyMode] —— 于是
     *   「没有 Root 时此项置灰**并且是关状态**」这条要求，与仓库层"是否只走 Root"
     *   必然一致，不会出现"UI 显示关、读取却只走 Root"。
     *
     * 存档值 ≠ 生效值，中间隔一个纯函数（[resolveRootOnlyMode]），
     * 两处（UI / 消费方）共用它。
     *
     * （1.3.0 的「使用纯黑背景」曾是这个模式的原型，但那项已在 0.1.21 取消 ——
     * 见本文件 `KEY_PURE_BLACK_BACKGROUND` 处的说明。）
     */
    val rootOnlyMode: StateFlow<Boolean> = _rootOnlyMode.asStateFlow()

    /**
     * 载入存档并填充所有 Flow。**幂等**：重复调用只会重新读一次盘。
     *
     * 存档不可用（`getSharedPreferences` 抛异常 / 返回 null —— JVM 单测里的
     * android.jar 桩就是这种情况）时**静默保留默认值**：设置页照常可用，
     * 只是重启后不保留。绝不因为"存不了"而让设置页崩掉。
     */
    fun install(context: Context) {
        val store = try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        } catch (t: Throwable) {
            PrivilegeLog.warn(TAG, "打开设置存档失败，本次运行使用默认值", t)
            null
        }
        prefs = store ?: return
        lightByDefault = defaultLightRendering(android.os.Build.MODEL, android.os.Build.DEVICE, android.os.Build.PRODUCT)
        lightRendering = readBoolean(store, KEY_LIGHT_RENDERING, lightByDefault)

        _languageMode.value = LanguageMode.fromKey(store.getString(KEY_LANGUAGE, null))
        _styleMode.value = StyleMode.fromKey(store.getString(KEY_STYLE, null))
        _themeMode.value = ThemeMode.fromKey(store.getString(KEY_THEME, null))
        _fileNameMaxLines.value = coerceFileNameMaxLines(
            store.getInt(KEY_FILE_NAME_MAX_LINES, DEFAULT_FILE_NAME_MAX_LINES),
        )
        // ⚠️ 0.1.21：这里原来还有一行 `readBoolean(store, KEY_PURE_BLACK_BACKGROUND, …)`。
        // **刻意删掉、且刻意不写迁移代码**：用户第 ③ 条要的是"取消这个配置"，
        // 老存档里的 `pure_black_background` 就是一条**被忽略的孤儿键**
        // （不读 = 它再也影响不到渲染；`reset()` 里的 `clear()` 会顺手清掉它）。
        // 不写"读到 true 就怎样"的迁移，是因为现在深色**永远**是纯黑 ——
        // 无论那个键是 true 还是 false，结果都相同，任何迁移都是多余的分支。
        //
        // 1.5.0 的 `readBoolean`（存档类型被改坏时退回默认值、绝不中断 install）
        // 仍然被下面的 `rootOnlyMode` 使用，所以这个辅助函数留着。
        _rootOnlyMode.value = readBoolean(store, KEY_ROOT_ONLY_MODE, DEFAULT_ROOT_ONLY_MODE)
    }

    /**
     * 从存档里读布尔值，**类型不符时退回默认值**（不抛、不中断 [install]）。
     *
     * `SharedPreferences.getBoolean` 在键存在但类型不是 Boolean 时会抛
     * `ClassCastException`。这个键是 1.3.0 新加的，理论上不可能撞上，但
     * `install` 是 `App.onCreate` 的同步路径 —— 那里抛一次就是**冷启动崩溃**，
     * 代价远大于这几行防御。
     */
    private fun readBoolean(
        store: SharedPreferences,
        key: String,
        default: Boolean,
    ): Boolean = try {
        store.getBoolean(key, default)
    } catch (t: Throwable) {
        PrivilegeLog.warn(TAG, "设置项 $key 存档类型不符，使用默认值", t)
        default
    }

    /** 清空内存态与存档（仅供测试 / 未来「恢复默认」使用）。 */
    fun reset() {
        prefs?.edit()?.clear()?.apply()
        _languageMode.value = LanguageMode.SYSTEM
        _styleMode.value = StyleMode.MIUIX
        _themeMode.value = ThemeMode.SYSTEM
        _fileNameMaxLines.value = DEFAULT_FILE_NAME_MAX_LINES
        _rootOnlyMode.value = DEFAULT_ROOT_ONLY_MODE
        lightRendering = lightByDefault
    }

    fun setLanguageMode(mode: LanguageMode) {
        _languageMode.value = mode
        prefs?.edit()?.putString(KEY_LANGUAGE, mode.key)?.apply()
    }

    fun setStyleMode(mode: StyleMode) {
        _styleMode.value = mode
        prefs?.edit()?.putString(KEY_STYLE, mode.key)?.apply()
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        prefs?.edit()?.putString(KEY_THEME, mode.key)?.apply()
    }

    /**
     * 写入文件名最大行数。入参先经 [coerceFileNameMaxLines] 夹到 1..5 ——
     * 滑杆的浮点取整、存档被改坏、未来的导入功能都可能送进越界值，
     * 在**唯一写入口**夹一次，比在每个消费方各夹一次可靠。
     *
     * **值没变就直接返回**：滑杆拖拽期间 `onValueChange` 每帧都会回调，
     * 而 `Slider` 吸附到整数后相邻两帧常常给出同一个档位 —— 那时再写
     * `StateFlow` 会白白唤醒所有订阅者（浏览器整个列表），再 `apply()` 一次盘。
     */
    fun setFileNameMaxLines(lines: Int) {
        val coerced = coerceFileNameMaxLines(lines)
        if (_fileNameMaxLines.value == coerced) return
        _fileNameMaxLines.value = coerced
        prefs?.edit()?.putInt(KEY_FILE_NAME_MAX_LINES, coerced)?.apply()
    }

    /**
     * 写入「仅使用 Root 权限」（1.5.0 用户第 ⑦ 条）。
     *
     * 与 [setFileNameMaxLines] 同一个口径：**值没变就直接返回**。
     * `SwitchPreference` 的行点击与开关本体是两个入口，同一次交互可能回调两次；
     * 重复写 `StateFlow` 会唤醒整棵订阅树（仓库层的降级链也订阅它）并再 `apply()` 一次盘。
     *
     * ## 这里**不**校验"此刻有没有 Root"
     *
     * 与 [setFileNameMaxLines] 的夹取同理，可见性 / 可操作性归 UI
     * （设置页在无 Root 时传 `enabled = false`，
     * 且显示成关状态），存档值必须原样留着 —— 用户在无 Root 的机器上短暂用过、
     * 换回有 Root 的机器时，偏好应该还在，而不是被悄悄清成 `false`。
     */
    fun setRootOnlyMode(enabled: Boolean) {
        if (_rootOnlyMode.value == enabled) return
        _rootOnlyMode.value = enabled
        prefs?.edit()?.putBoolean(KEY_ROOT_ONLY_MODE, enabled)?.apply()
    }

    private const val TAG = "AppSettings"
}

/**
 * 把任意整数夹进 `1..5`（文件名最大行数）。
 *
 * 纯函数，单独暴露是为了让 `AppSettingsTest` 能穷举边界：
 * `Int.MIN_VALUE` / `0` / `6` / `Int.MAX_VALUE` 都必须落在合法档位上，
 * 而不是让一个越界值一路传到 `Text(maxLines = …)`（Compose 里 `maxLines < 1`
 * 会抛 `IllegalArgumentException`，那是**崩溃**而不是显示异常）。
 */
fun coerceFileNameMaxLines(raw: Int): Int =
    raw.coerceIn(AppSettings.MIN_FILE_NAME_MAX_LINES, AppSettings.MAX_FILE_NAME_MAX_LINES)

/*
 * ⚠️ 0.1.21 用户第 ③ 条「取消使用纯黑背景配置，深色直接用纯黑就行」：
 *
 * 这里原来有两个纯函数：
 *   `fun isPureBlackBackgroundAvailable(themeMode, systemInDarkTheme): Boolean`
 *   `fun resolvePureBlackBackground(enabled, themeMode, systemInDarkTheme): Boolean`
 *
 * 前者回答"设置页那一行要不要显示"，后者回答"配色要不要真的换纯黑"。
 * 两者**都已删除**，因为：
 *
 * - **没有那一行了** —— 设置页的那一项整块删掉（用户要的就是取消这个配置）；
 * - **不需要判定配色** —— 深色配色**本身就是纯黑**，没有任何布尔值能影响它
 *   （`theme/CuFilesColorSchemes.kt` 的 `cuFilesDarkColorScheme()` 连参数都没有了）。
 *
 * 保留它们会是最糟的选择：一个没有调用方、却看起来"决定了深色长什么样"的函数，
 * 下一个人很可能把它接回去，于是"深色到底是不是纯黑"又变成运行期条件。
 *
 * 注意 `ThemeMode.resolveDarkTheme` **仍然保留**（它是「主题」那一项的落点，
 * 与本条需求无关），所以"跟随系统 + 系统深色 ⇒ 深色"这个行为一个都没变。
 */

/**
 * **生效的**「仅使用 Root 权限」= 用户勾了**且**此刻设备真的有 Root（1.5.0 第 ⑦ 条）。
 *
 * ## 为什么必须是一个纯函数，而不是"直接读 `AppSettings.rootOnlyMode.value`"
 *
 * 用户原话的后半句是「**当 Root 权限授予时可操作，没有时此项置灰并且是关状态**」。
 * 也就是说存档里完全可能是 `true`（用户上次在有 Root 的设备上勾的），而此刻
 * 设备没有 Root —— 那么：
 *
 * | 读法 | 无 Root 时得到 | 后果 |
 * |---|---|---|
 * | 直读存档值 | `true` | 仓库层只走 Root ⇒ **什么都读不出来**，而设置页明明显示"关" |
 * | 本函数 | `false` | 仓库层走正常降级链，与设置页显示一致 |
 *
 * 两者一旦漂移，用户看到的就是"开关是关的，文件列表却报 Root 不可用"——
 * 他分不清是哪个 Bug。所以：
 *
 * - **设置页**用本函数算**显示值**（无 Root 时强制显示为关 + 置灰）；
 * - **仓库层**（`HybridFileRepository`）用本函数算**是否只走 Root**；
 * - 两边传同一个 [rootAvailable]，结论必然一致。
 *
 * ## `rootAvailable` 从哪来
 *
 * 由调用方注入：设置页拿 `GrantProbe.refresh(context)[GrantMethod.ROOT]`
 * （`GrantAvailability.Available` ⇒ true），仓库层拿它自己缓存的 Root 探测结论。
 * **本函数不探测** —— 探测要 fork `su`（几百毫秒），不该藏在一个看起来像
 * getter 的函数里，更不该在每一帧重组时发生。
 *
 * @param enabled 存档里的开关值（用户勾没勾）。
 * @param rootAvailable 此刻 Root 通道是否真的可用。
 */
fun resolveRootOnlyMode(enabled: Boolean, rootAvailable: Boolean): Boolean =
    enabled && rootAvailable

/**
 * 应用自身的静态信息（版本号等）。
 *
 * ## 为什么版本号走 `PackageManager` 而不是 `buildConfigField`
 *
 * `BuildConfig` 需要在 `app/build.gradle.kts` 里加 `buildFeatures { buildConfig = true }`
 * 与一条 `buildConfigField`，多一份"版本号写两处"的漂移风险。`PackageManager`
 * 读的是**已安装包里的真值**，与侧栏 / 关于页显示的一定一致，且对单测友好
 * （[formatVersion] 是纯函数）。
 */
object AppInfo {

    /** 读不到版本时显示的占位文案。 */
    const val UNKNOWN_VERSION: String = "未知版本"

    /**
     * 读取 `versionName`。任何异常（包被卸、PM 返回 null）都折成 `null`，
     * 由调用方用 [UNKNOWN_VERSION] 兜底 —— 版本号是展示信息，不该让页面崩。
     */
    fun versionName(context: Context): String? = try {
        val pm = context.applicationContext.packageManager
        @Suppress("DEPRECATION")
        pm.getPackageInfo(context.applicationContext.packageName, 0).versionName
    } catch (t: Throwable) {
        PrivilegeLog.warn("AppInfo", "读取 versionName 失败", t)
        null
    }

    /**
     * 读取 `versionCode`。
     *
     * API 28+ 用 `longVersionCode`（`versionCode` 已被废弃且在新包里被截断），
     * 低版本退回 `versionCode`。
     */
    fun versionCode(context: Context): Long? = try {
        val pm = context.applicationContext.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageInfo(context.applicationContext.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
    } catch (t: Throwable) {
        PrivilegeLog.warn("AppInfo", "读取 versionCode 失败", t)
        null
    }

    /** 纯函数：把 `versionName` 规整成可显示的文案（`null` / 空白 → [UNKNOWN_VERSION]）。 */
    fun formatVersion(versionName: String?): String =
        versionName?.takeIf { it.isNotBlank() } ?: UNKNOWN_VERSION

    /** 纯函数：`1.2.0 (12)` 形式的完整版本标识；code 未知时只给名字。 */
    fun formatVersion(versionName: String?, versionCode: Long?): String {
        val name = formatVersion(versionName)
        return if (versionCode == null) name else "$name ($versionCode)"
    }
}
