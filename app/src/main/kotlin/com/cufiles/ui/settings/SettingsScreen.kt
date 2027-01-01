package com.cufiles.ui.settings

import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.cufiles.R
import com.cufiles.data.AppSettings
import com.cufiles.data.LanguageMode
import com.cufiles.data.StyleMode
import com.cufiles.data.ThemeMode
import com.cufiles.data.coerceFileNameMaxLines
import com.cufiles.ui.Motion
import com.cufiles.ui.components.CuIcon
import com.cufiles.ui.components.CuSymbols
import com.cufiles.ui.components.CuSwitchTrack
import com.cufiles.ui.components.CuToastHost
import com.cufiles.ui.components.CuToastHostState
import com.cufiles.ui.glass.CuGlassDropdownPreference
import com.cufiles.ui.glass.cuGlassDropdownBackdrop
import com.cufiles.ui.glass.rememberCuGlassDropdownBackdrop
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * 设置页（1.3.0 用户第 ① 条：**参考 Melox 重做**）。
 *
 * ## 形态：`SmallTitle`（分组名）→ `SettingsCard`（一张卡片）→ 卡片内若干 preference 行
 *
 * 这是 Melox `ui/screen/settings/SettingsScreen.kt` 的骨架，1.3.0 逐字对齐：
 *
 * ```
 * SmallTitle("个性化")   ┌──────────────────────────┐
 *                        │ 语言         跟随系统  ⌄ │
 *                        │ 风格           Miuix  ⌄ │
 *                        │ 主题         跟随系统  ⌄ │
 *                        └──────────────────────────┘   ← 0.1.21：「使用纯黑背景」那一行已取消
 * SmallTitle("文件列表") ┌──────────────────────────┐
 *                        │ 文件名最大行数     2 行 ⌄ │
 *                        └──────────────────────────┘
 * SmallTitle("其他")     ┌──────────────────────────┐
 *                        │ 关于                   › │  ← 进独立子页
 *                        └──────────────────────────┘
 * ```
 *
 * ## 与 1.2.0 的三处**刻意**变化（都是"向 Melox 靠"的直接结果）
 *
 * | 变化 | 1.2.0 | 1.3.0 | 为什么 |
 * |---|---|---|---|
 * | 分组卡片 | `miuix-glass` 的 `GlassCard`（半透明薄玻璃） | `Card` + `CardDefaults`（实心 `surfaceContainer`，16dp 圆角） | Melox 的 `PageCard` 走的就是 `Card` + `CardDefaults`；玻璃面在白底上把层级糊成"一层雾"，正是用户说的"不满意" |
 * | 关于 | 卡片内嵌一段静态信息（图标 / 版本 / 许可 / 隐私） | 一行 `ArrowPreference("关于")` → 独立 `AboutScreen` 子页 | 用户第 ② 条「关于是要做**单独按钮进入**」；Melox 也把 About 做成 `ArrowPreference` → `AboutScreen` |
 * | 风格 | 3 行 `RadioButtonPreference` + 手插分隔线 | 1 行 `OverlayDropdownPreference`（选项文案自带"暂未开发"） | Melox 卡片里全是"一行一项"的紧凑形态；3 行单选把卡片撑成 3 倍高，而且分隔线是自己画的、与库不相干 |
 *
 * ## 每项是否**真实生效**
 *
 * | 项 | 生效情况 |
 * |---|---|
 * | 语言（跟随系统 / 简体中文） | **只保存 + 标注**：真正切 Locale 要动 `LocaleManager` / `AppCompatDelegate`（Activity 重建 + API 33 分叉）。用户当时说「后面补充」，口径不变，见 [LanguageMode] |
 * | 风格（Miuix / MD3E / MD2） | Miuix 可用；MD3E / MD2 选中后**不写存档、不改选中态**，弹「暂未开发」提示（见 [StyleMode.implemented]） |
 * | 主题（跟随系统 / 深色 / 浅色） | **真实生效**：`MainActivity` 用它覆盖 `isSystemInDarkTheme()` |
 * | 文件名最大行数（1–5，默认 2） | **真实生效**：`BrowserScreen` 经 `CompositionLocal` 注入两栏列表行 |
 * | 关于 | 独立子页 [AboutScreen]，本轮**不放任何可点按钮**（沿用 1.2.0 用户「先不加任何按钮」的口径） |
 *
 * ## 0.1.21 用户第 ③ 条：「使用纯黑背景」这一项**已取消**
 *
 * 用户原话：
 *
 * > 「**取消使用纯黑背景配置，深色直接用纯黑就行**」
 *
 * 所以本页从 0.1.21 起**没有**「使用纯黑背景」这一行（1.3.0 加的那一项整块删掉了：
 * `SwitchPreference` + 它的 `AnimatedVisibility` + `AppSettings.pureBlackBackground`）。
 * 「深色 = 纯黑」不再是用户可选项，而是深色配色的**定义本身** ——
 * 见 `theme/CuFilesColorSchemes.kt` 的 `cuFilesDarkColorScheme()`。
 *
 * ## 颜色
 *
 * 本文件**零字面色值**：一律 `MiuixTheme.colorScheme.*`。深色底是纯黑这件事
 * 由配色表的语义令牌表达（页面底 / 条状容器 / 卡片各一档），
 * 界面层不需要（也不允许）知道 `#000000` 这个字面量。
 *
 * @param onBack 返回**上一界面**（系统返回键与顶栏返回按钮共用）。
 *   ⚠️ 1.3.0 用户第 ④ 条：返回目标是"进入设置之前的那一页"，由导航层决定；
 *   本页只上报"用户要回去"，不自己拼路由。
 * @param onOpenAbout 进入「关于」子页。
 * @param scrollBehavior 顶栏折叠 driver。**默认 `null` = 本页自己 remember**
 *   （单测 / `@Preview` / 其他宿主照旧）；导航层会传一个**跨页存活**的实例，
 *   见下面 1.7.2 的说明。
 * @param listState 列表滚动状态。同上，默认 `null` = 本页自己 remember。
 */
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenNotices: () -> Unit,
    onOpenAbout: () -> Unit = {},
    modifier: Modifier = Modifier,
    scrollBehavior: ScrollBehavior? = null,
    listState: LazyListState? = null,
) {
    val colors = MiuixTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toastHostState = remember { CuToastHostState() }

    // 设置页的「按需录制层」：四个下拉共用一个 backdrop，谁展开谁登记（见 GlassDropdown.kt）。
    // 能力不足 / 用户关掉 glass 时返回 null，四个下拉自动退回 1.3.0 的普通弹层。
    //
    // ⚠️ 1.7.1（用户第 ② 条「点选项弹悬浮面板时背景不一致」）：`containerColor`
    // 必须传本页的 `Scaffold(containerColor = …)` —— 这里就是 `colors.background`。
    // 传错的后果是"展开浮层时整页底色被换成纯白"（实测 (242,243,245) → (255,255,255)）。
    // 完整推导（含为什么 Melox 传 `surface` 却没问题）见 `rememberCuGlassDropdownBackdrop` 的注释。
    val glassDropdownBackdrop = rememberCuGlassDropdownBackdrop(containerColor = colors.background)

    // 五项设置都以 StateFlow 暴露（不是普通字段），`collectAsState` 让本页
    // 在任意一处被改动后**只**重组读到的那一行，而不是整页。
    //
    // ⚠️ 必须 `collectAsState()`、**不能** `.value` 直读：
    // `guard/SettingsSubscriptionGuardTest` 会扫描全部 src/main 并把直读判为失败
    // （直读能拿到值但不驱动重组 —— 改设置后界面不变，退出重进才生效）。
    val language by AppSettings.languageMode.collectAsState()
    val style by AppSettings.styleMode.collectAsState()
    val theme by AppSettings.themeMode.collectAsState()
    val fileNameMaxLines by AppSettings.fileNameMaxLines.collectAsState()

    // ⚠️ 0.1.21 用户第 ③ 条：这里原来还有
    //   `val pureBlack by AppSettings.pureBlackBackground.collectAsState()`
    // 与 `val darkThemeInEffect = isPureBlackBackgroundAvailable(...)` —— 一并删除。
    // 本页不再需要知道"当前是不是深色"：没有任何一行会随深浅显隐了
    // （「使用纯黑背景」那一行整块没有了）。`isSystemInDarkTheme()` 在这里
    // 也再无用处，因此对应的 import 一并去掉。

    BackHandler(onBack = onBack)

    // 顶栏的折叠曲线 —— Melox `SettingsScreen` 的 `scrollBehavior` 由**页面**持有
    // （`MeloxApp.kt:1544-1549` 把它同时传给 `PlayerPage` 与 `SettingsScreen`），
    // 因为列表与顶栏必须是**同一个** driver：列表上滚 → `state.heightOffset` 变小 →
    // 顶栏高度跟着缩；两条各持一个就会各走各的（表现为"列表滚了、顶栏没动"）。
    //
    // ── 1.7.2（用户第 ② 条）：**改成可由导航层注入** ─────────────────────────
    //
    // 用户原话：「**关于页是观感不太对，不够丝滑**」。
    //
    // ## 改前的实测（同一台机、同一动作，uiautomator 读节点 bounds）
    //
    // 把设置页滚到顶栏收起，再进关于页、按返回：
    //
    // | 时刻 | 大标题「设置」bounds | 列表首项「个性化」y |
    // |---|---|---|
    // | ③ 进关于前（已滚动、顶栏已折叠） | **(488, 167, 592, 242)**（小标题，贴顶） | **103** |
    // | ④ 从关于返回后 | **(68, 273, 236, 394)**（大标题，展开了） | **426** |
    //
    // 也就是：**返回的那一帧，被揭开的设置页整页往下跳 323px，顶栏同时从折叠态弹回展开态。**
    //
    // ## 根因：`remember` 挂在 `AnimatedContent` 里，被整块回收
    //
    // `AppNavHost` 的 `AnimatedContent` 是**按路由整块回收**子树的。进关于页时
    // `Route.Settings` 那一支被移出组合，本函数里 `MiuixScrollBehavior()` 的
    // `remember` 与 `LazyColumn` 的列表状态**一起被丢掉**；返回时是**全新的实例**，
    // 于是 `heightOffset` 从 0（展开）重新开始、列表从第 0 项重新开始。
    //
    // 这与 1.4.0 的「返回被踢回内部存储」、1.5.0 的「返回侧栏是关着的」**是同一类缺陷**
    // （状态留在会被回收的那一层），修法也一样：**把状态搬出被回收的那一层**。
    // 那两次都验证过"提状态"是对的方向，这次是第三个受害者。
    //
    // ## 为什么这正好读成"不够丝滑"
    //
    // 转场本身（位移）是平滑的，但**被揭开的那一页内部还有一次瞬跳**：
    // 顶栏高度 + 列表位置在返回首帧同时变一次。用户看到的不是"一页平滑地露出来"，
    // 而是"露出来的那页自己抖了一下" —— 这正是"观感不对"与"不够丝滑"的区别：
    // 前者是曲线/几何，后者是**转场期间内容自己在跳**。
    //
    // 参数为 `null` 时行为与改前**逐字节相同**（自己 remember），
    // 因此 `@Preview` / 单测 / 未来别的宿主不需要改。
    val scrollBehavior = scrollBehavior ?: MiuixScrollBehavior()
    val listState = listState ?: rememberLazyListState()

    CuSettingsPageScaffold(
        title = stringResource(R.string.settings_title),
        scrollBehavior = scrollBehavior,
        modifier = modifier,
        navigationIcon = {
            IconButton(onClick = onBack) {
                CuIcon(
                    symbol = CuSymbols.back,
                    contentDescription = stringResource(R.string.action_back),
                )
            }
        },
        snackbarHost = { CuToastHost(toastHostState) },
    ) { padding ->
        // 录制层挂在**内容区**上（不是整屏）：浮层由 `PopupLayout(renderInRootScaffold = true)`
        // 画在 Scaffold 的 Popup 槽，绘制顺序在 content 之后，因此 content 先录、浮层后画 ——
        // 既采得到页面，也不会采到自己（采到自己会在边缘出现一圈鬼影）。
        // 收起状态下 `cuGlassDropdownBackdrop` 原样返回 `this`，稳态零开销。
        //
        // ⚠️ 1.7.1（用户第 ② 条「点选项弹悬浮面板时背景不一致」）：`padding` **不再**
        // 加在这个 Box 上，而是交给 `LazyColumn` 的 `contentPadding`（Melox 同构）。
        // 原因见下面 `LazyColumn` 那处的长注释 —— 这是本轮"背景不一致"的真正根因。
        Box(
            modifier = Modifier
                .fillMaxSize()
                .cuGlassDropdownBackdrop(glassDropdownBackdrop),
            contentAlignment = Alignment.TopCenter,
        ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .widthIn(max = 840.dp)
                .fillMaxSize()
                // 过卷联动顶栏：`cuOverScrollVertical` 是 Melox `TopBarScrollContent.kt`
                // 的同构 wrapper（库的 `overScrollVertical` 不认 `ScrollBehavior`，
                // 只留了 `onOffsetChanged` 口子，见该函数的注释）。
                .cuOverScrollVertical(scrollBehavior)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .scrollEndHaptic(),
            // **水平不加内边距**：卡片自己带 12dp（见 SettingsCard），
            // 这里再给 16dp 会让卡片离屏幕边 28dp —— Melox 的卡片是 12dp。
            // `CuSmallTitle` 的 insideMargin 是左右 **28dp**（不是参考项目的 12dp）——
            // 28 = 卡片外边 12dp + 行内 16dp，所以标题与行文字是同一条竖线。
            // ⚠️ 参考项目的 12dp 是**补偿值**（它假设调用方列表水平 padding 16dp）；
            // CUFiles 的列表水平 padding 是 **0**，照抄会让标题左移 16dp。
            // 完整推导见 `CuSmallTitle` 的文档。
            //
            // 垂直方向**用 Scaffold 给的 `padding`**（含顶栏高度），并且是
            // `contentPadding` 而不是外层 `Modifier.padding` —— 这是 1.7.1 顶栏改成
            // 可折叠之后必须的一步：顶栏高度随 `scrollBehavior` 每帧变化，`padding`
            // 里的 top 也随之每帧变；把它交给 `contentPadding`，列表内容才能
            // **从顶栏下面穿过**（Melox 的 `PageScaffold` 同样是 `contentPadding = innerPadding`）。
            // 若写成外层 `Modifier.padding(padding)`，列表的可视窗口会被顶栏高度裁一刀，
            // 折叠过程中那一刀的位置每帧都在变，且滚动条/过卷都从被裁后的窗口算。
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding() + SettingsListBottomPadding,
            ),
            verticalArrangement = Arrangement.Top,
            overscrollEffect = null,
        ) {
            // ───────────────────────── 个性化 ─────────────────────────
            item(key = "personalization-title") {
                CuSmallTitle(text = stringResource(R.string.settings_group_personalization))
            }

            item(key = "personalization") {
                SettingsCard {
                    // 语言 —— **玻璃浮层**（1.4.0 用户第 ① 条：照 Melox 的 GlassDropdownPreference）。
                    // 浮层从本行右侧的值文本位置长出，背后是设置页被实时模糊采样的样子；
                    // 触发项本身是普通 `BasicComponent` 列表行，没有按钮底、没有圆形遮罩。
                    CuGlassDropdownPreference(
                        items = LANGUAGE_LABELS.map { stringResource(it) },
                        selectedIndex = LanguageMode.entries.indexOf(language),
                        title = stringResource(R.string.settings_language),
                        // 0.1.65：去掉标题下面的灰色小字（语言 / 风格 / 主题统一）。
                        backdropHost = glassDropdownBackdrop,
                        onSelectedIndexChange = { index ->
                            val picked = LanguageMode.entries.getOrNull(index)
                                ?: return@CuGlassDropdownPreference
                            AppSettings.setLanguageMode(picked)
                        },
                    )

                    // 风格：下拉而不是 3 行单选（见文件头表格）。
                    // 未实现的选项**仍然可点**：点它是发现"为什么没反应"的唯一途径。
                    // 点完不写存档、不改选中态（下拉会自动回到当前值），只弹说明。
                    CuGlassDropdownPreference(
                        items = STYLE_LABELS.map { stringResource(it) },
                        selectedIndex = StyleMode.entries.indexOf(style),
                        title = stringResource(R.string.settings_style),
                        backdropHost = glassDropdownBackdrop,
                        onSelectedIndexChange = { index ->
                            val picked = StyleMode.entries.getOrNull(index)
                                ?: return@CuGlassDropdownPreference
                            if (picked.implemented) {
                                AppSettings.setStyleMode(picked)
                            } else {
                                scope.launch {
                                    toastHostState.showToast(
                                        message = context.getString(
                                            R.string.settings_style_not_implemented_toast,
                                            context.getString(styleLabel(picked)),
                                        ),
                                    )
                                }
                            }
                        },
                    )

                    // 主题 —— 同样是玻璃浮层。
                    CuGlassDropdownPreference(
                        items = THEME_LABELS.map { stringResource(it) },
                        selectedIndex = ThemeMode.entries.indexOf(theme),
                        title = stringResource(R.string.settings_theme),
                        backdropHost = glassDropdownBackdrop,
                        onSelectedIndexChange = { index ->
                            val picked = ThemeMode.entries.getOrNull(index)
                                ?: return@CuGlassDropdownPreference
                            AppSettings.setThemeMode(picked)
                        },
                    )

                    SwitchPreference(
                        title = stringResource(R.string.settings_light_rendering),
                        summary = stringResource(R.string.settings_light_rendering_summary),
                        checked = AppSettings.lightRendering,
                        onCheckedChange = AppSettings::updateLightRendering,
                        switchColors = CuSwitchTrack.colors(),
                    )
                }
            }

            // ───────────────────────── 文件列表 ─────────────────────────
            item(key = "file-list-title") {
                CuSmallTitle(text = stringResource(R.string.settings_group_file_list))
            }

            item(key = "file-name-lines") {
                SettingsCard {
                    // 1..5 用**下拉**而不是滑块。实测依据见 docs/T1-SETTINGS-REDO.md §3：
                    // 滑块在 1080px 上五档的档距只有 ~52px（21dp），且值文本在行末、
                    // 拇指正好挡住轨道，用户在拖动时看不到"当前是几行"；下拉一次点亮，
                    // 值文本直接就是结果。Melox 对同类"少数几个枚举值"也用下拉。
                    CuGlassDropdownPreference(
                        items = FILE_NAME_LINE_LABELS.map { stringResource(it) },
                        selectedIndex = fileNameMaxLines - AppSettings.MIN_FILE_NAME_MAX_LINES,
                        title = stringResource(R.string.settings_file_name_lines),
                        summary = stringResource(R.string.settings_file_name_lines_summary),
                        backdropHost = glassDropdownBackdrop,
                        onSelectedIndexChange = { index ->
                            // 写入口自己会 `coerceFileNameMaxLines`，这里只做索引 → 档位换算。
                            AppSettings.setFileNameMaxLines(
                                coerceFileNameMaxLines(
                                    index + AppSettings.MIN_FILE_NAME_MAX_LINES,
                                ),
                            )
                        },
                    )
                }
            }

            // ───────────────────────── 授权（1.5.0 第 ⑦ 条）─────────────────────────
            //
            // **位置是用户点名的**：「设置里新增授权分组**在其他分组上面**」。
            // 所以它必须紧贴「其他」之前（而不是放在「个性化」上面）——
            // 用户给的是相对位置，不是绝对位置。
            item(key = "grant-title") {
                CuSmallTitle(text = stringResource(R.string.settings_group_grant))
            }

            item(key = "grant") {
                // 整组交给 `SettingsGrantSection`：它自己负责
                // ① 「仅使用 Root 权限」开关（无 Root 时置灰 + 显示为关）
                // ② 系统原生 / Shizuku / Root 三张卡片
                // ③ 每次进入设置复探一遍授权状态（LaunchedEffect + ON_RESUME + binder 回调）
                // ④ 「绝不重复授权」的闸门（只有 NeedsRequest 才真的发起授权）
                //
                // 放在独立文件里而不是继续堆在本文件：本文件已经 380 行，
                // 再塞 400 行授权逻辑会让"设置页的骨架"与"某一组的细节"混在一起。
                SettingsGrantGroup(
                    onMessage = { message ->
                        // 复用本页的 `CuToastHostState`：同一页面里两套提示容器会互相遮挡。
                        scope.launch { toastHostState.showToast(message) }
                    },
                )
            }

            // ───────────────────────── 其他 ─────────────────────────
            item(key = "other-title") {
                CuSmallTitle(text = stringResource(R.string.settings_group_about))
            }

            item(key = "other") {
                SettingsCard {
                    ArrowPreference(title = "使用声明与隐私", onClick = onOpenNotices,
                        startAction = { CuIcon(CuSymbols.document, null, size = 22.dp) })
                    // 关于：一行带箭头 → 独立子页（用户第 ② 条「单独按钮进入」）。
                    // 这一行承载的只有"进入"，不显示版本号 —— 版本号在子页里、
                    // 且是更大的一级信息（Melox 的 About 入口同样不带 summary）。
                    ArrowPreference(
                        title = stringResource(R.string.settings_about_entry),
                        startAction = { CuIcon(CuSymbols.info, null, size = 22.dp) },
                        onClick = onOpenAbout,
                    )
                }
            }

            // 列表底部留白：最后一张卡片自己有 12dp，再补这一档让"滑到底"有落点
            // （纯黑模式下 `background` 是 `#000000`，没有这块留白时最后一行会贴住
            // 导航栏手势区，读起来像被切掉了）。
            item(key = "bottom-inset") {
                Spacer(Modifier.height(SettingsListBottomPadding))
            }
        }
        }
    }
}

/** 列表底部额外留白（不含最后一张卡片自带的 12dp）。 */
private val SettingsListBottomPadding = 8.dp

/** 语言选项的显示文案（索引与 [LanguageMode.entries] 一一对应）。 */
private val LANGUAGE_LABELS = listOf(
    R.string.settings_language_system,
    R.string.settings_language_zh_cn,
)

/**
 * 风格选项的显示文案（索引与 [StyleMode.entries] 一一对应）。
 *
 * 未实现的档位把「暂未开发」写进**选项文案本身**：下拉展开时就能看到，
 * 而不是"点完才知道"。这比 1.2.0 的"点完弹 toast"少一次无效点击。
 */
private val STYLE_LABELS = listOf(
    R.string.settings_style_miuix,
    R.string.settings_style_md3e_option,
    R.string.settings_style_md2_option,
)

/** 风格行的 summary 跟随当前选中值（已实现的给"当前使用的界面风格"）。 */
/** 下拉选项里的短标签（不含"暂未开发"后缀，用于提示文案）。 */
private fun styleLabel(mode: StyleMode): Int = when (mode) {
    StyleMode.MIUIX -> R.string.settings_style_miuix
    StyleMode.MD3E -> R.string.settings_style_md3e
    StyleMode.MD2 -> R.string.settings_style_md2
}

/** 主题选项的显示文案（索引与 [ThemeMode.entries] 一一对应）。 */
private val THEME_LABELS = listOf(
    R.string.settings_theme_system,
    R.string.settings_theme_dark,
    R.string.settings_theme_light,
)

/**
 * 「文件名最大行数」下拉的五个选项文案（1..5）。
 *
 * 直接展开成常量列表而不是 `(MIN..MAX).map { … }`：`stringResource` 是
 * `@Composable`，不能在顶层 lambda 里调用；这里让**顺序**显式写死，
 * 下标与档位的换算只看 [AppSettings.MIN_FILE_NAME_MAX_LINES] 一处。
 */
private val FILE_NAME_LINE_LABELS = listOf(
    R.string.settings_file_name_lines_1,
    R.string.settings_file_name_lines_2,
    R.string.settings_file_name_lines_3,
    R.string.settings_file_name_lines_4,
    R.string.settings_file_name_lines_5,
)
